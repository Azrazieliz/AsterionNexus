//! Portable Wasm Core mechanism execution with a finite native handle ABI.
//! Generic imports expose bytes, scoped calls, bounded math and named seeded
//! randomness. Filesystem, network, process, clock and WASI imports are absent.
use crate::Result;
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},fmt::{self,Write}};
use std::sync::{Arc,atomic::{AtomicBool,Ordering}};
use wasmi::{Caller,Config,Engine,EnforcedLimits,Linker,Module,ResumableCall,
    Store,StoreLimits,StoreLimitsBuilder,Val};

pub const ABI:&str="asterion.native/1";
pub const IMPORTS:[&str;7]=["length","read","allocate","write","request","random","yield"];
#[derive(Clone,Debug)]
pub struct Policy {
    pub module_bytes:usize,pub wasm_memory:usize,pub handle_bytes:usize,
    pub handles:usize,pub output_bytes:usize,pub fuel:u64,pub host_work:u64,
    pub request_work:u64,pub allowed_imports:BTreeSet<String>,pub seed:[u8;32],
    pub total_memory:usize,pub runtime_reservation:usize,
}
pub trait NativeCalls:Send {
    /// kind 0=query, 1=invoke, 2=generic numeric/geometry/DSP/codec operation.
    /// The caller validates typed contracts, lease scope and native postconditions.
    /// The implementation must interrupt before exceeding `maximum_work`.
    fn call(&mut self,kind:u32,input:&[u8],maximum_work:u64,cancel:&AtomicBool)->Result<(Vec<u8>,u64)>;
    fn call_bounded(&mut self,kind:u32,input:&[u8],maximum_work:u64,maximum_memory:u64,cancel:&AtomicBool)->Result<(Vec<u8>,u64)>;
}
/// Resource settlement is host-only. A trap cannot manufacture a result or
/// erase already observed work just because the ordinary receipt is absent.
#[derive(Debug)]
struct FailedWork {cause:Box<dyn std::error::Error>,work:u64,reads:u64}
impl std::fmt::Display for FailedWork {
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{std::fmt::Display::fmt(&self.cause,f)}
}
impl std::error::Error for FailedWork {
    fn source(&self)->Option<&(dyn std::error::Error+'static)>{Some(self.cause.as_ref())}
}
pub(crate) fn failed_work(error:&(dyn std::error::Error+'static))->Option<(u64,u64)>{
    error.downcast_ref::<FailedWork>().map(|failure|(failure.work,failure.reads))
}
pub(crate) fn with_failed_work(error:Box<dyn std::error::Error>,work:u64,reads:u64)->Box<dyn std::error::Error>{
    Box::new(FailedWork{cause:error,work,reads})
}

struct Buffer {bytes:Vec<u8>,writable:bool}
const MAX_ABI_FAULT_BYTES:usize=4096;

enum AbiFault { Typed(String), OwnedPredicate(String), Unavailable }

/// Error formatting is a native output projection too. Stop at a UTF-8
/// boundary without constructing an unbounded intermediate error string.
struct FaultText { text:String, maximum:usize }
impl Write for FaultText {
    fn write_str(&mut self,source:&str)->fmt::Result{
        let remaining=self.maximum-self.text.len();
        let mut end=source.len().min(remaining);
        while !source.is_char_boundary(end){end-=1;}
        self.text.push_str(&source[..end]);
        if end!=source.len(){return Err(fmt::Error);}
        Ok(())
    }
}

struct State {
    limits:StoreLimits,policy:Policy,buffers:BTreeMap<i32,Buffer>,next:i32,
    bytes:usize,metadata:usize,work:u64,random:BTreeMap<u32,u64>,calls:Box<dyn NativeCalls>,
    cancel:Arc<AtomicBool>,fault:Option<AbiFault>,fault_workspace:Option<String>,receipts:Vec<serde_json::Value>,
}
impl State {
    fn valid(&self)->Result<()> {
        if self.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native mechanism".into());}
        if self.fault.is_some(){return Err("E_COMPONENT: earlier ABI fault".into());}Ok(())
    }
    fn charge(&mut self,cost:u64)->Result<()> {
        self.valid()?;
        self.work=self.work.checked_add(cost).filter(|x|*x<=self.policy.host_work).ok_or("E_RESOURCE_EXHAUSTED: host work")?;
        Ok(())
    }
    fn settle_request(&mut self,reserved:u64,observed:u64)->Result<()> {
        let unused=reserved.checked_sub(observed).ok_or("E_RESOURCE_EXHAUSTED: foreign work exceeded reservation")?;
        self.work=self.work.checked_sub(unused).ok_or("E_INVARIANT: native request reservation")?;
        Ok(())
    }
    fn scratch(&self,length:usize)->Result<()> {
        self.bytes.checked_add(self.metadata).and_then(|n|n.checked_add(self.policy.wasm_memory)).and_then(|n|n.checked_add(self.policy.runtime_reservation))
            .and_then(|n|n.checked_add(length)).filter(|n|*n<=self.policy.total_memory).ok_or("E_RESOURCE_EXHAUSTED: aggregate native invocation memory")?;Ok(())
    }
    fn retain_metadata(&mut self,bytes:usize)->Result<()>{
        self.valid()?;self.scratch(bytes)?;
        self.metadata=self.metadata.checked_add(bytes).ok_or("E_LIMIT: retained sandbox metadata")?;Ok(())
    }
    fn check_buffer(&self,length:usize)->Result<usize> {
        self.valid()?;
        if self.buffers.len()>=self.policy.handles {return Err("E_RESOURCE_EXHAUSTED: handle count".into());}
        // Even a zero-length handle retains its BTree node, typed descriptor
        // and eventual input/result identity. Bytes alone are not its extent.
        self.scratch(length.checked_add(256).ok_or("E_LIMIT: handle allocation")?)?;
        self.bytes.checked_add(length).filter(|n|*n<=self.policy.handle_bytes)
            .ok_or_else(||"E_RESOURCE_EXHAUSTED: handle bytes".into())
    }
    fn reserve(&mut self,length:usize,writable:bool)->Result<i32> {
        self.check_buffer(length)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;
        // An allocator may grant more capacity than requested. Check that
        // actual extent before mutating counters or initializing the buffer.
        self.check_buffer(bytes.capacity())?;
        bytes.resize(length,0);
        self.insert(bytes,writable)
    }
    fn insert(&mut self,bytes:Vec<u8>,writable:bool)->Result<i32> {
        let total=self.check_buffer(bytes.capacity())?;
        let next=self.next.checked_add(1).ok_or("E_RESOURCE_EXHAUSTED: handle IDs")?;
        let metadata=self.metadata.checked_add(256).ok_or("E_LIMIT: native handle metadata")?;
        let id=self.next;self.buffers.insert(id,Buffer{bytes,writable});
        self.next=next;self.bytes=total;self.metadata=metadata;Ok(id)
    }
    fn reserve_fault_workspace(&mut self)->Result<()> {
        self.scratch(MAX_ABI_FAULT_BYTES+256)?;
        let mut text=String::new();
        text.try_reserve_exact(MAX_ABI_FAULT_BYTES)?;
        let cost=text.capacity().checked_add(256).ok_or("E_LIMIT: bounded ABI fault workspace")?;
        self.retain_metadata(cost)?;
        self.fault_workspace=Some(text);
        Ok(())
    }
    fn fail(&mut self,error:impl fmt::Display)->i32 {
        if self.fault.is_none(){
            let typed=(||->Option<String>{
                // Admission normally reserves the first-fault channel before
                // any guest allocations or nested requests. Never let a
                // saturated workset erase the first authoritative rejection.
                if self.fault_workspace.is_none(){self.reserve_fault_workspace().ok()?;}
                let mut text=FaultText{text:self.fault_workspace.take()?,maximum:MAX_ABI_FAULT_BYTES};
                let _=write!(&mut text,"{error}");
                let typed=text.text.split_once(':').is_some_and(|(name,_)|
                    name.len()>=3&&name.len()<=64&&name.starts_with("E_")&&
                    name.bytes().all(|b|b.is_ascii_uppercase()||b.is_ascii_digit()||b==b'_'));
                if !typed{
                    // A non-Asterion error is not silently discarded and is
                    // not misrepresented as a typed permission or evidence
                    // failure. Prefix it within the existing allocation.
                    const PREFIX:&str="E_COMPONENT: ";
                    let mut end=text.text.len().min(MAX_ABI_FAULT_BYTES-PREFIX.len());
                    while !text.text.is_char_boundary(end){end-=1;}
                    text.text.truncate(end);
                    text.text.insert_str(0,PREFIX);
                }
                Some(text.text)
            })();
            self.fault=Some(typed.map_or(AbiFault::Unavailable,AbiFault::Typed));
        }
        -1
    }
    fn fail_native(&mut self,error:Box<dyn std::error::Error>)->i32{
        if self.fault.is_some(){return -1;}
        const PREFIX:&str="E_PREDICATE: ";
        let authentic=crate::native_program::owned_predicate_marker(error.as_ref());
        let result=self.fail(error.as_ref());
        if let Some(marker)=authentic{
            let retained=self.fault.take();
            self.fault=match retained{
                Some(AbiFault::Typed(mut detail)) if detail.strip_prefix(PREFIX)==Some(marker)=>{
                    // Move the existing bounded ABI buffer; never allocate a
                    // second marker or retype a truncated or prefixed error.
                    drop(detail.drain(..PREFIX.len()));
                    Some(AbiFault::OwnedPredicate(detail))
                }
                other=>other
            };
        }
        result
    }
}
fn bounds(offset:i64,length:i32)->Result<(usize,usize)> {
    let start=usize::try_from(offset)?;let length=usize::try_from(length)?;
    let end=start.checked_add(length).ok_or("E_LIMIT: handle extent")?;Ok((start,end))
}
fn memory(caller:&Caller<'_,State>)->Result<wasmi::Memory> {
    caller.get_export("memory").and_then(|e|e.into_memory()).ok_or_else(||"E_COMPONENT: exported memory required".into())
}
fn length(mut caller:Caller<'_,State>,id:i32)->i64 {
    let result=(||{caller.data_mut().charge(1)?;
        Ok::<i64,Box<dyn std::error::Error>>(i64::try_from(caller.data().buffers.get(&id).ok_or("E_HANDLE: unknown buffer")?.bytes.len())?)})();
    match result{Ok(n)=>n,Err(e)=>{caller.data_mut().fail(e);-1}}
}
fn read(mut caller:Caller<'_,State>,id:i32,offset:i64,destination:i32,length:i32)->i32 {
    let result=(||{
        let (start,end)=bounds(offset,length)?;let destination=usize::try_from(destination)?;
        caller.data_mut().charge((end-start) as u64+1)?;
        caller.data().scratch(end-start)?;
        let bytes=caller.data().buffers.get(&id).ok_or("E_HANDLE: unknown read")?.bytes.get(start..end)
            .ok_or("E_RANGE: buffer read")?.to_vec();
        let memory=memory(&caller)?;memory.write(&mut caller,destination,&bytes)?;
        Ok::<_,Box<dyn std::error::Error>>(length)
    })();match result{Ok(n)=>n,Err(e)=>caller.data_mut().fail(e)}
}
fn allocate(mut caller:Caller<'_,State>,length:i64)->i32 {
    let result=(||{let length=usize::try_from(length)?;caller.data_mut().charge(length as u64+1)?;
        caller.data_mut().reserve(length,true)})();
    match result{Ok(n)=>n,Err(e)=>caller.data_mut().fail(e)}
}
fn write(mut caller:Caller<'_,State>,id:i32,offset:i64,source:i32,length:i32)->i32 {
    let result=(||{
        let (start,end)=bounds(offset,length)?;let source=usize::try_from(source)?;
        caller.data_mut().charge((end-start) as u64+1)?;
        caller.data().scratch(end-start)?;
        let buffer=caller.data().buffers.get(&id).ok_or("E_HANDLE: unknown write")?;
        if !buffer.writable||end>buffer.bytes.len(){return Err("E_PERMISSION: immutable or out-of-range buffer".into());}
        let mut bytes=vec![0;end-start];memory(&caller)?.read(&caller,source,&mut bytes)?;
        caller.data_mut().buffers.get_mut(&id).ok_or("E_HANDLE: write buffer")?.bytes[start..end].copy_from_slice(&bytes);
        Ok::<_,Box<dyn std::error::Error>>(length)
    })();match result{Ok(n)=>n,Err(e)=>caller.data_mut().fail(e)}
}
fn request(mut caller:Caller<'_,State>,kind:i32,input:i32)->i32 {
    let result=(||{
        if !(0..=2).contains(&kind){return Err("E_PERMISSION: unknown native effect".into());}
        let state=caller.data_mut();state.valid()?;
        let input_length=state.buffers.get(&input).ok_or("E_HANDLE: request")?.bytes.len();state.scratch(input_length)?;
        state.charge((input_length as u64).checked_add(1).ok_or("E_LIMIT: native request copy work")?)?;
        let input=state.buffers.get(&input).ok_or("E_HANDLE: request")?.bytes.clone();
        let held=state.bytes.checked_add(state.metadata).and_then(|n|n.checked_add(state.policy.wasm_memory)).and_then(|n|n.checked_add(state.policy.runtime_reservation))
            .and_then(|n|n.checked_add(input.capacity())).ok_or("E_RESOURCE_EXHAUSTED: native call reservation")?;
        let available=state.policy.total_memory.checked_sub(held).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: nested native memory grant")?;
        let cap=state.policy.request_work.min(state.policy.host_work.saturating_sub(state.work));
        if cap==0{return Err("E_RESOURCE_EXHAUSTED: foreign call".into());}
        // Reserve before passing control to a child. This host's typed error
        // settles exact observed work even when no output survived. A foreign
        // implementation without accounting retains the entire reservation.
        state.charge(cap)?;
        let outcome=state.calls.call_bounded(kind as u32,&input,cap,available as u64,&state.cancel);
        let observed=match &outcome{
            Ok((_,work))=>Some(*work),
            Err(error)=>failed_work(error.as_ref()).map(|(work,_)|work),
        };
        if let Some(work)=observed{state.settle_request(cap,work)?;}
        let (output,spent)=outcome?;
        state.valid()?;
        if output.len()>state.policy.output_bytes{return Err("E_RESOURCE_EXHAUSTED: native return bytes".into());}
        let scratch=input.capacity().checked_add(output.capacity()).and_then(|n|n.checked_add(8192)).ok_or("E_RESOURCE_EXHAUSTED: call result extent")?;
        state.scratch(scratch)?;
        state.charge((input.len()as u64).checked_add(output.len()as u64).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: actual call receipt work")?)?;
        state.retain_metadata(4096)?;
        // Reserve the replacement Vec capacity while the old allocation and
        // actual foreign result are still live. The returned receipt remains
        // owned by this invocation until its final host result is transferred.
        if state.receipts.len()==state.receipts.capacity(){
            let old=state.receipts.capacity();let next=old.checked_add(1).ok_or("E_LIMIT: callback receipt count")?;
            state.scratch(next.checked_mul(std::mem::size_of::<serde_json::Value>()).and_then(|n|n.checked_add(input.capacity())).and_then(|n|n.checked_add(output.capacity()))
                .ok_or("E_LIMIT: callback receipt capacity")?)?;
            state.receipts.try_reserve_exact(1)?;
            state.retain_metadata((state.receipts.capacity()-old).checked_mul(std::mem::size_of::<serde_json::Value>()).ok_or("E_LIMIT: retained callback receipt capacity")?)?;
        }
        state.receipts.push(serde_json::json!({"kind":kind,"inputSha256":format!("{:x}",Sha256::digest(&input)),
            "outputSha256":format!("{:x}",Sha256::digest(&output)),"work":spent}));
        state.scratch(input.capacity().checked_add(output.capacity()).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: returned native handle and request scratch")?)?;
        state.insert(output,false)
    })();match result{Ok(n)=>n,Err(e)=>caller.data_mut().fail_native(e)}
}
fn random(mut caller:Caller<'_,State>,stream:i32,destination:i32,length:i32)->i32 {
    let result=(||{
        let length=usize::try_from(length)?;let destination=usize::try_from(destination)?;
        if length>caller.data().policy.output_bytes{return Err("E_RESOURCE_EXHAUSTED: random output".into());}
        caller.data_mut().charge(length as u64+1)?;
        let fresh=!caller.data().random.contains_key(&(stream as u32));
        caller.data().scratch(length.checked_add(if fresh{256}else{0}).ok_or("E_LIMIT: named random stream memory")?)?;
        if fresh{
            caller.data_mut().retain_metadata(256)?;
            caller.data_mut().random.insert(stream as u32,0);
        }
        let mut bytes=Vec::with_capacity(length);
        while bytes.len()<length {
            let state=caller.data_mut();let counter=state.random.entry(stream as u32).or_default();
            let mut h=Sha256::new();h.update(b"ASTERION/named-random/1\0");h.update(state.policy.seed);
            h.update(stream.to_le_bytes());h.update(counter.to_le_bytes());
            *counter=counter.checked_add(1).ok_or("E_LIMIT: random counter")?;
            let block=h.finalize();let n=(length-bytes.len()).min(32);bytes.extend_from_slice(&block[..n]);
        }
        memory(&caller)?.write(&mut caller,destination,&bytes)?;Ok::<_,Box<dyn std::error::Error>>(length as i32)
    })();match result{Ok(n)=>n,Err(e)=>caller.data_mut().fail(e)}
}
fn cooperative_yield(mut caller:Caller<'_,State>)->i32 {
    match caller.data_mut().charge(1){Ok(())=>0,Err(e)=>caller.data_mut().fail(e)}
}
pub struct Outcome {pub bytes:Vec<u8>,pub receipt:serde_json::Value}
pub fn invoke(body:&[u8],body_sha256:&str,entry:&str,inputs:Vec<Vec<u8>>,policy:Policy,
              calls:Box<dyn NativeCalls>,cancel:Arc<AtomicBool>)->Result<Outcome> {
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native mechanism admission".into());}
    if body.len()>policy.module_bytes || policy.fuel==0 || policy.handles==0 ||
        format!("{:x}",Sha256::digest(body))!=body_sha256 {return Err("E_INTEGRITY: portable body or budget".into());}
    if inputs.len()>policy.handles {return Err("E_RESOURCE_EXHAUSTED: native inputs".into());}
    if policy.wasm_memory.checked_add(policy.runtime_reservation).and_then(|n|n.checked_add(policy.handle_bytes)).is_none_or(|n|n>policy.total_memory)||
        body.len()>policy.runtime_reservation{return Err("E_RESOURCE_EXHAUSTED: invalid aggregate sandbox reservation".into());}
    if policy.allowed_imports.iter().any(|x|!IMPORTS.contains(&x.as_str())) {return Err("E_PERMISSION: undeclared ABI import".into());}
    let mut config=Config::default();config.consume_fuel(true).enforced_limits(EnforcedLimits::strict());
    let engine=Engine::new(&config);let module=Module::new(&engine,body)?;
    for import in module.imports() {
        if import.module()!=ABI || !policy.allowed_imports.contains(import.name()) {
            return Err("E_PERMISSION: portable mechanism import".into());
        }
    }
    let limits=StoreLimitsBuilder::new().memory_size(policy.wasm_memory).table_elements(4096)
        .instances(1).memories(1).tables(1).build();
    let mut state=State{limits,policy,buffers:BTreeMap::new(),next:1,bytes:0,metadata:0,work:0,
        random:BTreeMap::new(),calls,cancel,fault:None,fault_workspace:None,receipts:Vec::new()};
    state.reserve_fault_workspace()?;
    state.retain_metadata(inputs.len().checked_mul(192).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: input identity vector and CBOR arguments")?)?;
    let mut ids=Vec::new();for input in inputs{ids.push(state.insert(input,false)?);}
    // Handle zero is deliberately never valid. The invocation receives a CBOR
    // vector of input handle IDs through another immutable native handle.
    let args=crate::neutral::cbor::Value::Array(ids.iter().map(|x|crate::neutral::cbor::Value::Unsigned(*x as u64)).collect());
    let args=crate::neutral::cbor::encode(&args,Default::default())?;let argument=state.insert(args,false)?;
    let mut granted=0;let total=state.policy.fuel;
    let mut store=Store::new(&engine,state);store.limiter(|s|&mut s.limits);
    let outcome=(||->Result<Outcome>{
        store.set_fuel(total.min(16384))?;granted=total.min(16384);
        let mut linker=Linker::new(&engine);
        linker.func_wrap(ABI,"length",length)?;linker.func_wrap(ABI,"read",read)?;
        linker.func_wrap(ABI,"allocate",allocate)?;linker.func_wrap(ABI,"write",write)?;
        linker.func_wrap(ABI,"request",request)?;linker.func_wrap(ABI,"random",random)?;
        linker.func_wrap(ABI,"yield",cooperative_yield)?;
        let instance=linker.instantiate(&mut store,&module)?.ensure_no_start(&mut store)?;
        let function=instance.get_func(&store,entry).ok_or("E_COMPONENT: missing mechanism export")?;
        let mut result=[Val::I32(0)];let mut status=function.call_resumable(&mut store,&[Val::I32(argument)],&mut result)?;
        loop {
            store.data().valid()?;
            match status {
                ResumableCall::Finished=>break,
                ResumableCall::HostTrap(_)=>return Err("E_COMPONENT: native host trap".into()),
                ResumableCall::OutOfFuel(call)=>{
                    let remaining=store.get_fuel()?;
                    let amount=16384.max(call.required_fuel().saturating_sub(remaining)).min(total-granted);
                    if amount==0{return Err("E_RESOURCE_EXHAUSTED: portable fuel".into());}
                    store.set_fuel(remaining+amount)?;granted+=amount;status=call.resume(&mut store,&mut result)?;
                }
            }
        }
        let result=result[0].i32().ok_or("E_COMPONENT: native result handle")?;
        let length=store.data().buffers.get(&result).ok_or("E_HANDLE: returned native object")?.bytes.len();
        let counter_bytes=store.data().random.len().checked_mul(512).and_then(|n|n.checked_add(ids.len().checked_mul(64)?))
            .and_then(|n|n.checked_add(entry.len().checked_mul(2)?)).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: output receipt projection")?;
        store.data().scratch(length.checked_add(counter_bytes).ok_or("E_LIMIT: result and receipt projection")?)?;
        let bytes=store.data().buffers.get(&result).ok_or("E_HANDLE: returned native object")?.bytes.clone();
        if bytes.len()>store.data().policy.output_bytes{return Err("E_RESOURCE_EXHAUSTED: result bytes".into());}
        store.data().valid()?;
        let fuel=granted.checked_sub(store.get_fuel()?).ok_or("E_INVARIANT: native fuel observation")?;
        let calls=std::mem::take(&mut store.data_mut().receipts);let state=store.data();
        let mut receipt=serde_json::json!({"abi":ABI,"body":body_sha256,"entry":entry,
            "fuel":fuel,"hostWork":state.work,"seedCounters":state.random,
            "immutableInputHandles":ids,"outputPromotionAuthorized":false,
            "retainedBufferBytes":state.bytes,"retainedMetadataBytes":state.metadata});
        receipt["calls"]=serde_json::Value::Array(calls);
        Ok(Outcome{bytes,receipt})
    })();
    outcome.map_err(|error|{
        // Fuel granted but not executed is not charged, including when a
        // trap, an invalid handle or a cancellation prevents output.
        let fuel=store.get_fuel().ok().and_then(|left|granted.checked_sub(left)).unwrap_or(granted);
        let error=if store.data().cancel.load(Ordering::Acquire){
            "E_CANCELLED: native mechanism".into()
        }else{match store.data_mut().fault.take(){
            Some(AbiFault::Typed(first))=>first.into(),
            Some(AbiFault::OwnedPredicate(marker))=>crate::native_program::retained_owned_predicate(marker),
            Some(AbiFault::Unavailable)=>"E_COMPONENT: native ABI error details unavailable within the admitted fault scope".into(),
            None=>error,
        }};
        with_failed_work(error,fuel.saturating_add(store.data().work),0)
    })
}

#[cfg(test)]
mod retained_metadata_tests{
    use super::*;
    struct NoCalls;
    impl NativeCalls for NoCalls{
        fn call(&mut self,_:u32,_:&[u8],_:u64,_:&AtomicBool)->Result<(Vec<u8>,u64)>{Err("unused test capability".into())}
        fn call_bounded(&mut self,_:u32,_:&[u8],_:u64,_:u64,_:&AtomicBool)->Result<(Vec<u8>,u64)>{Err("unused test capability".into())}
    }
    fn state(total:usize)->State{
        State{limits:StoreLimitsBuilder::new().build(),policy:Policy{module_bytes:64,wasm_memory:0,handle_bytes:total,handles:65536,
            output_bytes:total,fuel:1000,host_work:1000,request_work:1000,allowed_imports:BTreeSet::new(),seed:[0;32],total_memory:total,runtime_reservation:0},
            buffers:BTreeMap::new(),next:1,bytes:0,metadata:0,work:0,random:BTreeMap::new(),calls:Box::new(NoCalls),cancel:Arc::new(AtomicBool::new(false)),
            fault:None,fault_workspace:None,receipts:Vec::new()}
    }
    #[test]
    fn only_a_real_untruncated_native_predicate_survives_as_typed_evidence(){
        let mut authentic=state(16384);
        authentic.fail_native(with_failed_work(crate::native_program::retained_owned_predicate("safe-guard".into()),27,5));
        assert!(matches!(authentic.fault,Some(AbiFault::OwnedPredicate(value)) if value=="safe-guard"));
        let mut textual=state(16384);
        textual.fail_native(with_failed_work("E_PREDICATE: safe-guard".into(),27,5));
        assert!(matches!(textual.fault,Some(AbiFault::Typed(value)) if value=="E_PREDICATE: safe-guard"));
        let mut long=state(16384);
        long.fail_native(crate::native_program::retained_owned_predicate("x".repeat(MAX_ABI_FAULT_BYTES)));
        assert!(matches!(long.fault,Some(AbiFault::Typed(_))));
    }
    #[test]
    fn zero_length_handles_exhaust_their_real_metadata_grant(){
        let mut state=state(1024);
        for _ in 0..4{state.reserve(0,false).unwrap();}
        let before=(state.buffers.len(),state.bytes,state.metadata,state.next);
        assert!(state.reserve(0,false).is_err());
        assert_eq!((state.buffers.len(),state.bytes,state.metadata,state.next),before);
        assert_eq!(state.bytes,0);assert_eq!(state.metadata,1024);
    }
    #[test]
    fn imported_vector_capacity_is_live_even_when_length_is_small(){
        let mut state=state(1024);let mut bytes=Vec::with_capacity(512);bytes.push(1);
        let capacity=bytes.capacity();let handle=state.insert(bytes,false).unwrap();
        assert_eq!(state.buffers[&handle].bytes.len(),1);assert_eq!(state.bytes,capacity);
        assert!(state.scratch(1024-capacity-256+1).is_err());
    }
    #[test]
    fn cancelled_metadata_admission_keeps_no_new_handle(){
        let mut state=state(1024);state.cancel.store(true,Ordering::Release);
        assert!(state.retain_metadata(1).is_err());assert!(state.reserve(0,false).is_err());
        assert_eq!(state.metadata,0);assert!(state.buffers.is_empty());
    }
    #[test]
    fn actual_portable_trap_still_reports_fuel_and_no_output() {
        // Wasm (func (export "invoke") (param i32) (result i32)
        //   i32.const 5 drop unreachable)
        const MODULE:&[u8]=b"\0asm\x01\0\0\0\x01\x06\x01\x60\x01\x7f\x01\x7f\x03\x02\x01\0\x07\x0a\x01\x06invoke\0\0\x0a\x08\x01\x06\0\x41\x05\x1a\0\x0b";
        let mut policy=state(2<<20).policy;
        policy.runtime_reservation=1<<20;policy.handle_bytes=1<<20;
        let digest=format!("{:x}",Sha256::digest(MODULE));
        let error=invoke(MODULE,&digest,"invoke",Vec::new(),policy,Box::new(NoCalls),Arc::new(AtomicBool::new(false)))
            .err().expect("explicit guest trap");
        let (work,reads)=failed_work(error.as_ref()).expect("store exists during guest trap");
        assert!(work>0&&work<1000);assert_eq!(reads,0);
    }
    #[test]
    fn actual_portable_nested_authority_failure_keeps_first_typed_rejection() {
        struct Denied;
        impl NativeCalls for Denied {
            fn call(&mut self,_:u32,_:&[u8],_:u64,_:&AtomicBool)->Result<(Vec<u8>,u64)>{
                Err(with_failed_work("E_PERMISSION: native selector outside lease".into(),31,0))
            }
            fn call_bounded(&mut self,kind:u32,input:&[u8],maximum:u64,_:u64,cancel:&AtomicBool)->Result<(Vec<u8>,u64)>{
                self.call(kind,input,maximum,cancel)
            }
        }
        // Genuine guest imports request and passes its argument buffer to
        // an actual host callback instead of hardcoding a guest error code.
        const MODULE:&[u8]=b"\0asm\x01\0\0\0\x01\x0c\x02\x60\x02\x7f\x7f\x01\x7f\x60\x01\x7f\x01\x7f\x02\x1d\x01\x11asterion.native/1\x07request\0\0\x03\x02\x01\x01\x07\x0a\x01\x06invoke\0\x01\x0a\x0a\x01\x08\0\x41\0\x20\0\x10\0\x0b";
        let mut policy=state(2<<20).policy;
        policy.runtime_reservation=1<<20;policy.handle_bytes=1<<20;
        policy.module_bytes=MODULE.len();
        policy.allowed_imports.insert("request".into());
        let digest=format!("{:x}",Sha256::digest(MODULE));
        let error=invoke(MODULE,&digest,"invoke",Vec::new(),policy,Box::new(Denied),Arc::new(AtomicBool::new(false)))
            .err().expect("actual host rejection");
        assert_eq!(error.to_string(),"E_PERMISSION: native selector outside lease");
        assert!(failed_work(error.as_ref()).unwrap().0>=31);
    }
    #[test]
    fn first_typed_fault_is_bounded_and_preserves_utf8() {
        let mut full=state(8192);
        let long=format!("E_PERMISSION: {}", "é".repeat(5000));
        full.fail(&long);full.fail("E_SCOPE: later unrelated diagnostic");
        let Some(AbiFault::Typed(actual))=full.fault else {panic!("expected bounded typed first failure");};
        assert!(actual.starts_with("E_PERMISSION: "));
        assert!(actual.len()<=MAX_ABI_FAULT_BYTES&&actual.ends_with('é'));
        let mut small=state(1024);
        small.fail("E_PERMISSION: not enough admitted memory to retain detail");
        assert!(matches!(small.fault,Some(AbiFault::Unavailable)));
    }
    #[test]
    fn admitted_fault_workspace_preserves_first_rejection_at_full_residency(){
        let mut actual=state(16384);
        actual.reserve_fault_workspace().unwrap();
        let remaining=actual.policy.total_memory-actual.metadata;
        actual.retain_metadata(remaining).unwrap();
        actual.fail("E_PERMISSION: original scoped request denied");
        actual.fail("E_SCOPE: later failure must not replace the first");
        let Some(AbiFault::Typed(first))=actual.fault else{panic!("reserved fault lost");};
        assert_eq!(first,"E_PERMISSION: original scoped request denied");
        assert_eq!(actual.metadata,actual.policy.total_memory);

        let mut foreign=state(8192);foreign.reserve_fault_workspace().unwrap();
        foreign.fail("underlying runtime conversion error");
        let Some(AbiFault::Typed(detail))=foreign.fault else{panic!("foreign fault lost");};
        assert_eq!(detail,"E_COMPONENT: underlying runtime conversion error");
    }
    #[test]
    fn cancelled_callback_can_settle_only_the_work_consumed() {
        let mut state=state(1024);
        state.charge(5).unwrap();state.charge(200).unwrap();
        state.cancel.store(true,Ordering::Release);
        state.settle_request(200,19).unwrap();
        assert_eq!(state.work,24);
        assert!(state.charge(1).is_err());
        assert!(state.settle_request(100,101).is_err());
        assert_eq!(state.work,24);
    }

}
