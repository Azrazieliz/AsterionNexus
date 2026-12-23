//! Durable serializable revision-head transactions. Native content is immutable;
//! only an authorized complete head vector is published. Prepared remote work
//! stays blocked until a signed durable coordinator decision is available.
use super::{canonical,digest,Budget,Limits};
use super::contracts;
use crate::Result;
use fs2::FileExt;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::fs::{File,OpenOptions};
use std::io::{Read,Write};
use std::path::{Path,PathBuf};
use std::sync::{Mutex,TryLockError,atomic::AtomicBool};

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct HeadVector {pub epoch:u64,pub heads:BTreeMap<String,String>,pub transaction:Option<String>}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ReadGuard {
    pub namespace:String,pub revision:String,pub records:BTreeMap<String,String>,
    pub ranges:BTreeMap<String,String>,pub constraints:BTreeSet<String>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Proposal {
    pub id:String,pub parent:HeadVector,pub heads:BTreeMap<String,String>,
    pub reads:Vec<ReadGuard>,pub writes:BTreeMap<String,BTreeSet<String>>,
    pub obligations:Vec<Value>,pub witnesses:BTreeSet<String>,
    pub authority:Value,pub retention_roots:BTreeSet<String>,pub coordinator:Option<String>,
}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(rename_all="snake_case")]
pub enum Decision {Commit,Abort}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DecisionReceipt {
    pub transaction:String,pub proposal_digest:String,pub coordinator:String,
    pub decision:Decision,pub participants:BTreeMap<String,String>,pub signature:Value,
}
pub trait Admission {
    fn authorize(&self,proposal:&Proposal,budget:&mut Budget<'_>)->Result<()>;
    fn validate_read(&self,guard:&ReadGuard,current:&HeadVector,budget:&mut Budget<'_>)->Result<()>;
    fn verify_closure(&self,namespace:&str,revision:&str,roots:&BTreeSet<String>,budget:&mut Budget<'_>)->Result<()>;
    fn witness_state(&self,proposal:&Proposal,budget:&mut Budget<'_>)->Result<Value>;
    fn verify_decision(&self,receipt:&DecisionReceipt,budget:&mut Budget<'_>)->Result<()>;
    /// Verify that a locally retained delivery is licensed by the actual
    /// signed common decision before creating a participant decision record.
    fn verify_common_delivery(&self,_common:&Value,_receipt:&DecisionReceipt,_budget:&mut Budget<'_>)->Result<()>{
        Err("E_PERMISSION: no authenticated common-decision recovery capability".into())
    }
    /// A separately trusted participant attested the exact admitted outcome.
    /// This does not make former coordinator keys valid for any other use.
    fn verify_acceptance(&self,_proposal:&Proposal,_common:&Value,_receipt:&DecisionReceipt,_journal_scope:&str,
        _acceptance:&Value,_budget:&mut Budget<'_>)->Result<()>{
        Err("E_PERMISSION: no independent decision-acceptance recovery capability".into())
    }

}
pub(crate) fn identifier(id:&str)->Result<()> {
    if id.is_empty()||id.len()>160||!id.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'-'|b'_')) {
        return Err("E_TYPE: journal identifier".into());
    }Ok(())
}
/// A first, nonmaterializing parse measures the owned JSON shape. Serialized
/// length alone is not a memory bound for arrays of numbers or tiny map fields.
struct JsonSize<'a,'b>{budget:&'a mut Budget<'b>,limit:u64,depth:u32}
struct SizeSeed<'a,'b,'c>(&'a mut JsonSize<'b,'c>);
impl JsonSize<'_,'_>{
    fn add<E:serde::de::Error>(&self,a:u64,b:u64)->std::result::Result<u64,E>{a.checked_add(b).filter(|n|*n<=self.limit).ok_or_else(||E::custom("E_RESOURCE_EXHAUSTED: journal decoded memory"))}
}
impl<'de> serde::de::DeserializeSeed<'de> for SizeSeed<'_,'_,'_>{
    type Value=u64;
    fn deserialize<D:serde::Deserializer<'de>>(self,deserializer:D)->std::result::Result<u64,D::Error>{
        self.0.budget.charge(2,0).map_err(serde::de::Error::custom)?;
        if self.0.depth>=self.0.budget.limits.depth.min(128){return Err(serde::de::Error::custom("E_RESOURCE_EXHAUSTED: journal JSON depth"));}
        self.0.depth+=1;let result=deserializer.deserialize_any(SizeVisitor(&mut *self.0));self.0.depth-=1;result
    }
}
struct SizeVisitor<'a,'b,'c>(&'a mut JsonSize<'b,'c>);
impl<'de> serde::de::Visitor<'de> for SizeVisitor<'_,'_,'_>{
    type Value=u64;
    fn expecting(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{f.write_str("bounded native journal JSON")}
    fn visit_bool<E:serde::de::Error>(self,_:bool)->std::result::Result<u64,E>{self.visit_unit()}
    fn visit_i64<E:serde::de::Error>(self,_:i64)->std::result::Result<u64,E>{self.visit_unit()}
    fn visit_u64<E:serde::de::Error>(self,_:u64)->std::result::Result<u64,E>{self.visit_unit()}
    fn visit_f64<E:serde::de::Error>(self,_:f64)->std::result::Result<u64,E>{self.visit_unit()}
    fn visit_unit<E:serde::de::Error>(self)->std::result::Result<u64,E>{self.0.add(0,std::mem::size_of::<Value>()as u64)}
    fn visit_none<E:serde::de::Error>(self)->std::result::Result<u64,E>{self.visit_unit()}
    fn visit_str<E:serde::de::Error>(self,value:&str)->std::result::Result<u64,E>{
        self.0.budget.charge((value.len()as u64).div_ceil(32),0).map_err(E::custom)?;
        self.0.add(std::mem::size_of::<Value>()as u64,(value.len()as u64).saturating_mul(2))
    }
    fn visit_string<E:serde::de::Error>(self,value:String)->std::result::Result<u64,E>{self.visit_str(&value)}
    fn visit_seq<A:serde::de::SeqAccess<'de>>(self,mut sequence:A)->std::result::Result<u64,A::Error>{
        let unit=std::mem::size_of::<Value>()as u64;let mut total=unit*5;
        while let Some(value)=sequence.next_element_seed(SizeSeed(&mut *self.0))?{
            // serde_json's generic array collector may double its capacity.
            total=self.0.add(total,self.0.add(value,unit)?)?;
        }Ok(total)
    }
    fn visit_map<A:serde::de::MapAccess<'de>>(self,mut map:A)->std::result::Result<u64,A::Error>{
        let mut total=std::mem::size_of::<Value>()as u64+1024;
        while let Some(key)=map.next_key::<String>()?{
            self.0.budget.charge((key.len()as u64).div_ceil(32)+1,0).map_err(serde::de::Error::custom)?;
            let value=map.next_value_seed(SizeSeed(&mut *self.0))?;
            total=self.0.add(total,self.0.add(256+key.len()as u64,value)?)?;
        }Ok(total)
    }
}
pub(crate) fn read_json_bounded(path:&Path,cap:u64,b:&mut Budget<'_>)->Result<Value>{
    let (bytes,_)=read_journal_bytes(path,cap,None,b)?;
    decode_json_bounded(&bytes,b)
}

/// Verify the immutable filename against the very bytes read under the
/// caller's journal allowance. The ordinary canonical comparison still
/// validates those bytes before making the decoded envelope available.
pub(crate) fn read_pinned_json_bounded(path:&Path,cap:u64,domain:&str,pin:&str,b:&mut Budget<'_>)->Result<Value>{
    let (bytes,observed)=read_journal_bytes(path,cap,Some(domain),b)?;
    if observed.as_deref()!=Some(pin){return Err("E_INTEGRITY: immutable journal content changed".into());}
    decode_json_bounded(&bytes,b)
}

fn read_journal_bytes(path:&Path,cap:u64,domain:Option<&str>,b:&mut Budget<'_>)->Result<(Vec<u8>,Option<String>)>{
    use sha2::Digest;
    b.check()?;let mut file=File::open(path)?;let metadata=file.metadata()?;let size=metadata.len();
    if !metadata.is_file()||size>cap||size>b.limits.read_bytes.saturating_sub(b.read_bytes)||size.checked_mul(2).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: journal read/memory grant".into());
    }
    let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;
    let mut fingerprint=domain.map(|name|super::request_digest_prefix(name,size));
    let mut block=[0u8;8192];
    while (bytes.len() as u64)<size{
        let remaining=usize::try_from(size-bytes.len() as u64)?;let part=remaining.min(block.len());
        // Reserve the attempted read before it can consume I/O; cancellation
        // or a short record does not turn attempted input into free work.
        b.charge((part as u64).div_ceil(64)+1,part as u64)?;
        file.read_exact(&mut block[..part])?;
        if let Some(hash)=&mut fingerprint{
            b.charge((part as u64).div_ceil(32)+1,0)?;
            hash.update(&block[..part]);
        }
        bytes.extend_from_slice(&block[..part]);
    }
    if file.metadata()?.len()!=size{return Err("E_CONFLICT: immutable journal extent changed during read".into());}
    Ok((bytes,fingerprint.map(|hash|format!("{:x}",hash.finalize()))))
}
/// A nonmaterializing JSON shape admission. The result conservatively covers
/// owned scalar/string/container slots; the parse scratch is admitted against
/// the same caller grant. It does not impose canonical journal spelling, so
/// native conventional-format readers can share the bounded parser.
pub(crate) fn json_extent(bytes:&[u8],b:&mut Budget<'_>)->Result<u64>{
    use serde::de::DeserializeSeed;
    let reservation=(bytes.len()as u64).checked_mul(2).ok_or("E_LIMIT: journal input extent")?;
    let limit=b.limits.memory_bytes.checked_sub(reservation).ok_or("E_RESOURCE_EXHAUSTED: journal input memory")?;
    let mut sizer=JsonSize{budget:b,limit,depth:0};let mut parser=serde_json::Deserializer::from_slice(bytes);
    let extent=SizeSeed(&mut sizer).deserialize(&mut parser)?;parser.end()?;Ok(extent)
}
pub(crate) fn decode_json_bounded(bytes:&[u8],b:&mut Budget<'_>)->Result<Value>{
    json_extent(bytes,b)?;
    b.check()?;let value:Value=serde_json::from_slice(bytes)?;
    let owned=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
    let scratch=super::canonical_scratch(&value,&mut |work|b.charge(work,0))?;
    if owned.checked_add(scratch).and_then(|n|n.checked_add(bytes.len()as u64)).and_then(|n|n.checked_add(8192))
        .is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: journal canonical memory".into());
    }
    // A verified journal still requires byte-exact canonical JSON, but the
    // raw input and decoded tree already coexist. Compare the canonical
    // writer's bounded blocks directly; never retain a second raw encoding.
    struct Exact<'a>{bytes:&'a [u8],offset:usize}
    impl Write for Exact<'_>{
        fn write(&mut self,part:&[u8])->std::io::Result<usize>{
            let next=self.offset.checked_add(part.len()).ok_or_else(||std::io::Error::other("E_LIMIT: journal exact comparison extent"))?;
            if self.bytes.get(self.offset..next)!=Some(part){
                return Err(std::io::Error::other("E_INTEGRITY: journal canonical bytes"));
            }
            self.offset=next;
            Ok(part.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut exact=Exact{bytes,offset:0};
    super::canonical_write_metered(&value,&mut exact,&mut |work|b.charge(work.div_ceil(32)+1,0))?;
    if exact.offset!=bytes.len(){return Err("E_INTEGRITY: journal canonical bytes".into());}
    Ok(value)
}
fn journal_bytes(value:&Value,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let limit=b.limits.memory_bytes;
    let owned=crate::native_program::value_bytes(value,limit,0)?;
    b.charge(owned.div_ceil(16)+1,0)?;
    let (scratch,encoded)=crate::native_program::canonical_extent(value,limit,0)?;
    if owned.checked_add(scratch.checked_mul(2).ok_or("E_LIMIT: journal encoding scratch")?)
        .and_then(|n|n.checked_add(encoded)).and_then(|n|n.checked_add(8192))
        .is_none_or(|n|n>limit)||encoded>64<<20{
        return Err("E_RESOURCE_EXHAUSTED: simultaneous journal record and encoding workspace".into());
    }
    b.charge(encoded.div_ceil(32)+1,0)?;
    struct Capped{bytes:Vec<u8>,maximum:usize}
    impl Write for Capped{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            if self.bytes.len().checked_add(bytes.len()).is_none_or(|n|n>self.maximum){
                return Err(std::io::Error::other("E_INTEGRITY: journal encoding exceeded its measured extent"));
            }
            self.bytes.extend_from_slice(bytes);Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut encoded=Capped{bytes:Vec::new(),maximum:usize::try_from(encoded)?};
    encoded.bytes.try_reserve_exact(encoded.maximum)?;
    super::write_canonical(value,&mut encoded)?;
    if encoded.bytes.len()!=encoded.maximum{return Err("E_INTEGRITY: measured canonical journal encoding extent".into());}
    Ok(encoded.bytes)
}
fn immutable_existing(path:&Path,bytes:&[u8],b:&mut Budget<'_>)->Result<bool>{
    let mut file=match File::open(path){
        Ok(file)=>file,Err(error) if error.kind()==std::io::ErrorKind::NotFound=>return Ok(false),Err(error)=>return Err(error.into()),
    };
    let metadata=file.metadata()?;
    if !metadata.is_file()||metadata.len()!=bytes.len() as u64{return Err("E_CONFLICT: immutable journal identity reused".into());}
    let mut buffer=[0;8192];
    for part in bytes.chunks(buffer.len()){
        b.charge((part.len() as u64).div_ceil(64)+1,part.len() as u64)?;
        file.read_exact(&mut buffer[..part.len()])?;
        if &buffer[..part.len()]!=part{return Err("E_CONFLICT: immutable journal identity reused".into());}
    }
    if file.metadata()?.len()!=metadata.len(){return Err("E_CONFLICT: immutable journal extent changed during comparison".into());}
    Ok(true)
}
fn durable_new(path:&Path,value:&Value,b:&mut Budget<'_>)->Result<()> {
    let bytes=journal_bytes(value,b)?;
    if immutable_existing(path,&bytes,b)?{return Ok(());}
    let parent=path.parent().ok_or("E_PATH: journal record parent")?;
    crate::native_storage::retain(b,bytes.len() as u64)?;
    let mut temporary=tempfile::NamedTempFile::new_in(parent)?;
    for part in bytes.chunks(65536){b.check()?;temporary.write_all(part)?;}
    temporary.as_file().sync_all()?;b.check()?;
    match temporary.persist_noclobber(path){
        Ok(_)=>super::durable::sync_directory(parent),
        Err(error) if error.error.kind()==std::io::ErrorKind::AlreadyExists=>{
            if immutable_existing(path,&bytes,b)?{Ok(())}else{Err("E_CONFLICT: immutable journal record disappeared".into())}
        },
        Err(error)=>Err(error.error.into()),
    }
}
enum RecoveryStep { Report(Value), ReportDeferred{durable_completion:bool} }

fn coherent_retained_free(memory:u64,retained:u64)->Result<u64>{
    memory.checked_sub(retained).filter(|n|*n>=8192)
        .ok_or_else(||"E_RESOURCE_EXHAUSTED: simultaneous journal recovery state".into())
}
fn recovery_free(b:&Budget<'_>,retained:u64)->Result<u64>{coherent_retained_free(b.limits.memory_bytes,retained)}
fn recovery_value_bytes(value:&Value,b:&Budget<'_>)->Result<u64>{
    crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?
        .checked_add(512).ok_or_else(||"E_LIMIT: recovery representation extent".into())
}
fn vector_memory(vector:&HeadVector)->Result<u64>{
    vector.heads.iter().try_fold(1024u64+vector.transaction.as_ref().map_or(0,|t|t.capacity() as u64),
        |total,(key,value)|total.checked_add(256+key.capacity() as u64+value.capacity() as u64)
            .ok_or_else(||"E_LIMIT: recovery vector extent".into()))
}
fn admit_recovery_report(value:Value,durable_completion:bool,b:&mut Budget<'_>)->Result<RecoveryStep>{
    let defer=||Ok(RecoveryStep::ReportDeferred{durable_completion});
    let size=match recovery_value_bytes(&value,b){
        Ok(bytes)=>bytes,
        Err(error) if error.to_string().starts_with("E_RESOURCE_EXHAUSTED:")=>return defer(),
        Err(error)=>return Err(error),
    };
    if size.checked_mul(2).is_none_or(|bytes|bytes>b.limits.memory_bytes){return defer();}
    match b.output(&value){
        Ok(())=>Ok(RecoveryStep::Report(value)),
        Err(error) if error.to_string().starts_with("E_RESOURCE_EXHAUSTED:")=>defer(),
        Err(error)=>Err(error),
    }
}
/// Keep the OS lock on a dedicated lifetime, even if a host boundary catches
/// an unwind. Never leave a live Journal holding a file lock after such exit.
struct JournalFileLock<'a>{file:&'a File,held:bool}
impl JournalFileLock<'_>{
    fn unlock(mut self)->Result<()>{
        FileExt::unlock(self.file)?;self.held=false;Ok(())
    }
}
impl Drop for JournalFileLock<'_>{
    fn drop(&mut self){if self.held{let _=FileExt::unlock(self.file);}}
}
fn lock_contended(error:&std::io::Error)->bool{
    error.kind()==std::io::ErrorKind::WouldBlock||error.raw_os_error()==fs2::lock_contended_error().raw_os_error()
}

pub struct Journal {root:PathBuf,lock:File,same_handle:Mutex<()>}
impl Journal {
    pub fn open(root:impl AsRef<Path>)->Result<Self> {
        let root=root.as_ref();std::fs::create_dir_all(root)?;
        let lock=OpenOptions::new().read(true).write(true).create(true).truncate(false).open(root.join("LOCK"))?;
        Ok(Self{root:root.to_path_buf(),lock,same_handle:Mutex::new(())})
    }
    pub fn open_readonly(root:impl AsRef<Path>)->Result<Self>{
        let root=root.as_ref();let lock=OpenOptions::new().read(true).open(root.join("LOCK"))?;
        Ok(Self{root:root.to_path_buf(),lock,same_handle:Mutex::new(())})
    }
    fn exclusive<T>(&self,b:&mut Budget<'_>,f:impl FnOnce(&mut Budget<'_>)->Result<T>)->Result<T> {
        b.charge(1,0)?;
        // An OS lock can be attached to the open file description, not this
        // method call. Two threads sharing the same Journal must not borrow
        // one another's acquisition or unlock the other thread's transaction.
        let _same_handle=match self.same_handle.try_lock(){
            Ok(lock)=>lock,
            Err(TryLockError::WouldBlock)=>return Err("E_PENDING: transaction journal already has a live reservation".into()),
            Err(TryLockError::Poisoned(_))=>return Err("E_INTERNAL: transaction journal lock interrupted; reopen for recovery".into()),
        };
        match FileExt::try_lock_exclusive(&self.lock){
            Ok(())=>{},
            Err(error)if lock_contended(&error)=>return Err("E_PENDING: transaction journal already has a live reservation".into()),
            Err(error)=>return Err(error.into()),
        }
        let held=JournalFileLock{file:&self.lock,held:true};
        b.check()?;
        let result=f(b);let unlocked=held.unlock();
        match result {Ok(v)=>{unlocked?;Ok(v)},Err(e)=>Err(e)}
    }
    fn current_budgeted(&self,b:&mut Budget<'_>)->Result<HeadVector>{
        let pointer=read_json_bounded(&self.root.join("CURRENT"),4096,b)?;
        let hash=pointer["vector"].as_str().ok_or("E_INTEGRITY: vector pointer")?;
        self.vector_budgeted(hash,b)
    }
    fn vector_budgeted(&self,hash:&str,b:&mut Budget<'_>)->Result<HeadVector>{
        identifier(hash)?;
        let raw=read_json_bounded(&self.root.join(format!("vector-{hash}.json")),64<<20,b)?;
        if digest("head-vector",&raw)?!=hash {return Err("E_INTEGRITY: head vector".into());}
        Ok(serde_json::from_value(raw)?)
    }
    fn publish_unlocked(&self,vector:&HeadVector,id:&str,b:&mut Budget<'_>)->Result<()> {
        identifier(id)?;let value=serde_json::to_value(vector)?;let hash=digest("head-vector",&value)?;
        durable_new(&self.root.join(format!("vector-{hash}.json")),&value,b)?;
        // This is temporary intent, not the durable decision. Do not bind a
        // transaction ID to a pre-rename pointer: a disjoint transaction may
        // publish before recovery, which then must merge its actual new head.
        let mut pending=tempfile::Builder::new().prefix("native-head-").tempfile_in(&self.root)?;
        let pointer=journal_bytes(&json!({"vector":hash}),b)?;
        crate::native_storage::retain(b,pointer.len() as u64)?;
        pending.write_all(&pointer)?;
        pending.as_file().sync_all()?;b.check()?;
        let path=pending.into_temp_path();
        super::durable::replace(path.as_ref(),&self.root.join("CURRENT"))
    }
    fn retain_unlocked(&self,p:&Proposal,b:&mut Budget<'_>)->Result<()>{
        durable_new(&self.root.join(format!("retain-{}.json",p.id)),&json!({"roots":p.retention_roots}),b)
    }
    fn require_retention(&self,raw:&Value,id:&str,b:&mut Budget<'_>)->Result<()>{
        let lease=self.root.join(format!("retain-{id}.json"));
        match std::fs::metadata(&lease){
            Ok(_)=>{},
            Err(error) if error.kind()==std::io::ErrorKind::NotFound=>
                return Err("E_PENDING: interrupted prepare has no durable retention record; replay its exact prepare".into()),
            Err(error)=>return Err(error.into()),
        }
        let retained=read_json_bounded(&lease,64<<20,b)?;
        if retained["roots"]!=raw["retention_roots"]{
            return Err("E_INTEGRITY: prepared transaction retention differs from authorized roots".into());
        }
        Ok(())
    }
    fn require_decision_matches(raw:&Value,id:&str,r:&DecisionReceipt)->Result<()>{
        if raw["id"]!=id||r.transaction!=id||digest("prepared-proposal",raw)?!=r.proposal_digest{
            return Err("E_INTEGRITY: decision transaction or prepared proposal".into());
        }
        if raw["coordinator"].as_str().is_some_and(|coordinator|coordinator!=r.coordinator){
            return Err("E_PERMISSION: coordinator mismatch".into());
        }
        Ok(())
    }
    fn record_done(&self,r:&DecisionReceipt,vector:&HeadVector,b:&mut Budget<'_>)->Result<()>{
        let hash=digest("head-vector",&serde_json::to_value(vector)?)?;
        durable_new(&self.root.join(format!("done-{}.json",r.transaction)),
            &json!({"decision":r.decision,"proposal":r.proposal_digest,"vector":hash}),b)
    }
    /// If CURRENT identifies a commit that crashed after replacement but
    /// before the completion write, record its exact evidence before it can
    /// disappear behind an unrelated transaction's new CURRENT.
    fn finish_visible_predecessor(&self,current:&HeadVector,b:&mut Budget<'_>)->Result<()>{
        let Some(id)=current.transaction.as_deref() else{return Ok(());};
        identifier(id)?;
        if self.root.join(format!("done-{id}.json")).try_exists()?{return Ok(());}
        let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
        let receipt:DecisionReceipt=serde_json::from_value(read_json_bounded(
            &self.root.join(format!("decision-{id}.json")),64<<20,b)?)?;
        Self::require_decision_matches(&raw,id,&receipt)?;
        let proposal:Proposal=serde_json::from_value(raw)?;
        if receipt.decision!=Decision::Commit||current.epoch<=proposal.parent.epoch||
            proposal.heads.iter().any(|(namespace,revision)|current.heads.get(namespace)!=Some(revision)){
            return Err("E_INTEGRITY: visible interrupted transaction does not identify a committed vector".into());
        }
        self.record_done(&receipt,current,b)
    }
    pub fn initialize(&self,heads:BTreeMap<String,String>,authorize:impl FnOnce(&HeadVector)->Result<()>)->Result<()> {
        let cancel=AtomicBool::new(false);
        self.initialize_bounded(heads,|vector,_|authorize(vector),&mut Budget::new(Limits::default(),&cancel))
    }
    pub fn initialize_bounded(&self,heads:BTreeMap<String,String>,authorize:impl FnOnce(&HeadVector,&mut Budget<'_>)->Result<()>,b:&mut Budget<'_>)->Result<()> {
        let vector=HeadVector{epoch:0,heads,transaction:None};authorize(&vector,b)?;
        self.exclusive(b,|b|{
            if self.root.join("CURRENT").try_exists()?{
                if self.current_budgeted(b)?!=vector {return Err("E_CONFLICT: journal already initialized".into());}
                return Ok(());
            }
            self.publish_unlocked(&vector,"genesis",b)
        })
    }
    pub fn current(&self)->Result<HeadVector> {
        let cancel=AtomicBool::new(false);self.current_bounded(&mut Budget::new(Limits::default(),&cancel))
    }
    pub fn current_bounded(&self,b:&mut Budget<'_>)->Result<HeadVector>{self.exclusive(b,|b|self.current_budgeted(b))}
    fn reservations(&self,except:&str,b:&mut Budget<'_>)->Result<BTreeSet<String>> {
        let mut reserved=BTreeSet::new();
        for item in std::fs::read_dir(&self.root)? {
            b.charge(1,0)?;
            let item=item?;let name=item.file_name();let Some(name)=name.to_str() else{continue;};
            let Some(id)=name.strip_prefix("prepare-").and_then(|s|s.strip_suffix(".json")) else{continue;};
            if id==except||self.root.join(format!("done-{id}.json")).exists(){continue;}
            let proposal:Proposal=serde_json::from_value(read_json_bounded(&item.path(),64<<20,b)?)?;
            reserved.extend(proposal.heads.keys().cloned());
            reserved.extend(proposal.reads.iter().map(|r|r.namespace.clone()));
            if (reserved.len()as u64).checked_mul(256).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: transaction reservations memory".into());}
        }Ok(reserved)
    }
    fn validate(&self,p:&Proposal,a:&dyn Admission,b:&mut Budget<'_>)->Result<()> {
        identifier(&p.id)?;a.authorize(p,b)?;
        if p.heads.is_empty()||p.heads.iter().all(|(namespace,revision)|p.parent.heads.get(namespace)==Some(revision)){
            return Err("E_TYPE: transaction must declare an actual changed head".into());
        }
        let current=self.current_budgeted(b)?;
        // Full read epoch is guarded to prevent write skew, including empty
        // ranges and constraint reads. Compatible retries use the same ID.
        if current!=p.parent {return Err("E_CONFLICT: serializable head vector moved".into());}
        let reserved=self.reservations(&p.id,b)?;
        if p.heads.keys().chain(p.reads.iter().map(|r|&r.namespace)).any(|x|reserved.contains(x)) {
            return Err("E_PENDING: participant reserved by prepared transaction".into());
        }
        for r in &p.reads {b.charge(1,0)?;a.validate_read(r,&current,b)?;}
        for (namespace,revision) in &p.heads {
            b.charge(1,0)?;
            if !p.writes.contains_key(namespace){return Err("E_PERMISSION: undeclared write footprint".into());}
            a.verify_closure(namespace,revision,&p.retention_roots,b)?;
        }
        let witnesses=a.witness_state(p,b)?;contracts::require_all(&p.obligations,&witnesses,b)?;Ok(())
    }
    pub fn prepare(&self,p:&Proposal,a:&dyn Admission,b:&mut Budget<'_>)->Result<String> {
        self.exclusive(b,|b|{
            let value=serde_json::to_value(p)?;
            identifier(&p.id)?;
            let path=self.root.join(format!("prepare-{}.json",p.id));
            if path.exists(){
                if read_json_bounded(&path,64<<20,b)?!=value{return Err("E_CONFLICT: prepared transaction identity reused".into());}
                a.authorize(p,b)?;
                // Earlier builds wrote the prepare before the retention file.
                // Repair only the same authorized proposal, and do not vote if
                // its required native closure can no longer be retained.
                let retention=self.root.join(format!("retain-{}.json",p.id));
                if !retention.try_exists()?{
                    for(namespace,revision)in &p.heads{a.verify_closure(namespace,revision,&p.retention_roots,b)?;}
                    b.check()?;
                    self.retain_unlocked(p,b)?;
                }
                self.require_retention(&value,&p.id,b)?;
                return digest("prepared-proposal",&value);
            }
            self.validate(p,a,b)?;
            b.check()?;
            // The prepare is the visibility boundary for reservations and
            // votes. It must not be visible without its retained roots.
            self.retain_unlocked(p,b)?;
            b.check()?;
            durable_new(&path,&value,b)?;
            digest("prepared-proposal",&value)
        })
    }
    /// Recheck authority at the last reversible edge. Earlier prepare pins
    /// establish what was voted on, not permission to promote newly revoked
    /// owners/evaluators or unavailable bytes. Never rerun this admission to
    /// invalidate an already durable local participant decision.
    fn admit_first_commit(p:&Proposal,a:&dyn Admission,b:&mut Budget<'_>)->Result<()>{
        a.authorize(p,b)?;
        for(namespace,revision)in &p.heads{a.verify_closure(namespace,revision,&p.retention_roots,b)?;}
        let witnesses=a.witness_state(p,b)?;
        contracts::require_all(&p.obligations,&witnesses,b)
    }
    pub fn decide(&self,receipt:&DecisionReceipt,a:&dyn Admission)->Result<HeadVector> {
        let cancel=AtomicBool::new(false);self.decide_bounded(receipt,a,&mut Budget::new(Limits::signed_construction(),&cancel))
    }
    pub fn decide_bounded(&self,receipt:&DecisionReceipt,a:&dyn Admission,b:&mut Budget<'_>)->Result<HeadVector>{
        a.verify_decision(receipt,b)?;identifier(&receipt.transaction)?;
        self.exclusive(b,|b|{
            let id=&receipt.transaction;
            let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
            Self::require_decision_matches(&raw,id,receipt)?;
            if receipt.decision==Decision::Commit{self.require_retention(&raw,id,b)?;}
            let p:Proposal=serde_json::from_value(raw)?;
            let decision=self.root.join(format!("decision-{id}.json"));
            if self.acceptance_path(id).try_exists()?{
                self.verify_accepted_unlocked(&p,receipt,a,b)?;
            }
            if !decision.try_exists()?{
                let common=self.root.join(format!("coordinator-{id}.json"));
                if common.try_exists()?{a.verify_common_delivery(&read_json_bounded(&common,64<<20,b)?,receipt,b)?;}
                if receipt.decision==Decision::Commit{Self::admit_first_commit(&p,a,b)?;}
            }
            b.check()?;
            durable_new(&decision,&serde_json::to_value(receipt)?,b)?;
            self.finish_unlocked(&p,receipt,|_|Ok(()),b)
        })
    }
    /// Recovery can repair a completion marker for an already visible commit
    /// after a trust change. That write only describes the exact CURRENT;
    /// moving CURRENT or releasing an unpublished abort still needs authority.
    fn finish_unlocked(&self,p:&Proposal,r:&DecisionReceipt,verify_unpublished:impl FnOnce(&mut Budget<'_>)->Result<()>,b:&mut Budget<'_>)->Result<HeadVector> {
        b.check()?;
        let done=self.root.join(format!("done-{}.json",p.id));
        if done.try_exists()?{
            let receipt=read_json_bounded(&done,4096,b)?;
            if receipt["proposal"]!=r.proposal_digest||receipt["decision"]!=serde_json::to_value(&r.decision)?{return Err("E_INTEGRITY: conflicting finished transaction".into());}
            // Existing mutation callers consume the current vector, not a
            // resumed historical one. Historical replay is separately named.
            return self.current_budgeted(b);
        }
        let current=self.current_budgeted(b)?;
        if current.transaction.as_deref()==Some(p.id.as_str()){
            if r.decision!=Decision::Commit||current.epoch<=p.parent.epoch||
                p.heads.iter().any(|(namespace,revision)|current.heads.get(namespace)!=Some(revision)){
                return Err("E_INTEGRITY: interrupted commit does not match the actual current vector".into());
            }
            self.record_done(r,&current,b)?;
            return Ok(current);
        }
        verify_unpublished(b)?;
        if r.decision==Decision::Abort{
            self.record_done(r,&current,b)?;
            return Ok(current);
        }
        // Unrelated commits can advance only outside the reserved footprint.
        // Equal desired heads without this transaction's ID do not prove that
        // it was applied; preserve the reservation instead of claiming success.
        for namespace in p.heads.keys().chain(p.reads.iter().map(|read|&read.namespace)){
            b.charge(1,0)?;
            if current.heads.get(namespace)!=p.parent.heads.get(namespace){return Err("E_CONFLICT: reserved transaction dependency diverged".into());}
        }
        let mut next=current.clone();
        next.epoch=next.epoch.checked_add(1).ok_or("E_LIMIT: commit epoch")?;
        next.heads.extend(p.heads.clone());next.transaction=Some(p.id.clone());
        self.finish_visible_predecessor(&current,b)?;
        b.check()?;
        self.publish_unlocked(&next,&p.id,b)?;
        self.record_done(r,&next,b)?;
        Ok(next)
    }
    pub fn recover(&self,a:&dyn Admission)->Result<Vec<Value>> {
        let cancel=AtomicBool::new(false);self.recover_bounded(a,&mut Budget::new(Limits::signed_construction(),&cancel))
    }
    pub fn recover_bounded(&self,a:&dyn Admission,b:&mut Budget<'_>)->Result<Vec<Value>>{
        self.recover_selected_bounded(None,a,b)
    }
    /// An exact host retry may touch its own anchored decision only. A
    /// missing anchor is pending and never retries other preparations.
    pub(crate) fn recover_accepted_bounded(&self,id:&str,a:&dyn Admission,b:&mut Budget<'_>)->Result<Vec<Value>>{
        identifier(id)?;
        self.recover_selected_bounded(Some(id),a,b)
    }
    fn recover_selected_bounded(&self,selected:Option<&str>,a:&dyn Admission,b:&mut Budget<'_>)->Result<Vec<Value>>{
        self.exclusive(b,|b|{
            let mut paths=Vec::new();let mut path_bytes=0u64;
            if let Some(id)=selected{
                if !self.acceptance_path(id).try_exists()?{
                    let pending=json!({"transaction":id,"status":"participant_acceptance_pending","durableCompletion":false});
                    b.output(&pending)?;return Ok(vec![pending]);
                }
                let path=self.root.join(format!("prepare-{id}.json"));
                if !path.try_exists()?{return Err("E_INTEGRITY: accepted decision has no retained prepare".into());}
                path_bytes=(path.as_os_str().len() as u64).checked_mul(2).and_then(|n|n.checked_add(128))
                    .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: exact recovery path")?;
                paths.push(path);
            }else{
            for entry in std::fs::read_dir(&self.root)?{
                b.charge(1,0)?;let path=entry?.path();
                if path.file_name().and_then(|x|x.to_str()).and_then(Self::prepare_id).is_none(){continue;}
                let bytes=path.as_os_str().len() as u64;
                // Include vector growth and the path backing allocation.
                path_bytes=path_bytes.checked_add(bytes.checked_mul(2).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: recovery path extent")?)
                    .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: recovery path inventory")?;
                paths.try_reserve(1)?;paths.push(path);
            }
            paths.sort();
            }
            let mut reports=Vec::new();let mut report_bytes=0u64;
            for path in paths{
                let id=path.file_name().and_then(|x|x.to_str()).and_then(Self::prepare_id).ok_or("E_INTEGRITY: recovery path")?;
                identifier(id)?;
                let done=self.root.join(format!("done-{id}.json"));
                if done.try_exists()?{
                    if selected.is_some(){
                        let report=self.report_accepted_completion(&path,id,&done,a,b)?;
                        return Ok(vec![report]);
                    }
                    continue;
                }
                let free=recovery_free(b,path_bytes.checked_add(report_bytes).ok_or("E_LIMIT: recovery retained state")?)?;
                // Reserve one small deferred-report notice across the attempt;
                // a full observational response cannot consume this margin.
                let saved_work=b.limits.work;let saved_output=b.limits.output_bytes;
                let minimum_work=b.work.checked_add(16).ok_or("E_LIMIT: recovery notice work")?;
                let minimum_output=b.output_bytes.checked_add(512).ok_or("E_LIMIT: recovery notice output")?;
                if saved_work<minimum_work||saved_output<minimum_output{
                    return Err("E_RESOURCE_EXHAUSTED: recovery report reservation".into());
                }
                let attempt=free.checked_sub(4096).filter(|bytes|*bytes>=8192)
                    .ok_or("E_RESOURCE_EXHAUSTED: recovery notice and live transaction state")?;
                reports.try_reserve(1)?;
                b.limits.work=saved_work-16;b.limits.output_bytes=saved_output-512;
                let step=b.with_memory_cap(attempt,|b|{
                    b.charge(1,0)?;
                    self.recover_one_unlocked(&path,id,a,b)
                });
                b.limits.work=saved_work;b.limits.output_bytes=saved_output;
                match step?{
                    RecoveryStep::Report(report)=>{
                        let extent=recovery_value_bytes(&report,b)?;
                        report_bytes=report_bytes.checked_add(extent).ok_or("E_LIMIT: recovery retained reports")?;
                        reports.push(report);
                    },
                    RecoveryStep::ReportDeferred{durable_completion}=>{
                        let notice=json!({"transaction":id,"status":"recovery_report_deferred",
                            "durableCompletion":durable_completion,"resumable":true});
                        b.with_memory_cap(free,|b|b.output(&notice))?;
                        reports.push(notice);break;
                    }
                }
            }
            Ok(reports)
        })
    }
    fn report_accepted_completion(&self,path:&Path,id:&str,done:&Path,a:&dyn Admission,b:&mut Budget<'_>)->Result<Value>{
        let raw=read_json_bounded(path,64<<20,b)?;
        let raw_bytes=recovery_value_bytes(&raw,b)?;
        let free=recovery_free(b,raw_bytes)?;
        let (r,r_bytes)=b.with_memory_cap(free,|b|->Result<(DecisionReceipt,u64)>{
            let value=read_json_bounded(&self.root.join(format!("decision-{id}.json")),64<<20,b)?;
            let typed=recovery_value_bytes(&value,b)?.checked_mul(2).ok_or("E_LIMIT: exact completion receipt")?;
            recovery_free(b,typed.checked_mul(2).ok_or("E_LIMIT: exact completion parse")?)?;
            Ok((serde_json::from_value(value)?,typed))
        })?;
        let typed=raw_bytes.checked_mul(2).ok_or("E_LIMIT: exact completion prepare")?;
        let required=typed.checked_add(r_bytes).ok_or("E_LIMIT: exact completion workset")?;
        recovery_free(b,required.checked_add(raw_bytes).ok_or("E_LIMIT: exact completion parsing")?)?;
        Self::require_decision_matches(&raw,id,&r)?;
        let p:Proposal=serde_json::from_value(raw)?;
        let free=recovery_free(b,required)?;
        b.with_memory_cap(free,|b|{
            self.verify_accepted_unlocked(&p,&r,a,b)?;
            let completion=read_json_bounded(done,4096,b)?;
            if completion["proposal"]!=r.proposal_digest||completion["decision"]!=serde_json::to_value(&r.decision)?{
                return Err("E_INTEGRITY: accepted completion differs from exact durable decision".into());
            }
            let pin=completion["vector"].as_str().ok_or("E_INTEGRITY: accepted completion has no exact vector pin")?;
            let saved=self.vector_budgeted(pin,b)?;
            drop(completion);
            if r.decision==Decision::Commit&&(saved.transaction.as_deref()!=Some(id)||saved.epoch<=p.parent.epoch||
                p.heads.iter().any(|(namespace,revision)|saved.heads.get(namespace)!=Some(revision))){
                return Err("E_INTEGRITY: accepted completion vector does not identify this published commit".into());
            }
            let free=recovery_free(b,vector_memory(&saved)?)?;
            let current=b.with_memory_cap(free,|b|self.current_budgeted(b))?;
            if current.epoch<saved.epoch||(current.epoch==saved.epoch&&current!=saved){
                return Err("E_INTEGRITY: accepted completion vector is not in the visible journal epoch history".into());
            }
            drop((saved,current));
            // Report the outcome under the participant's acceptance grant,
            // not historical content or a claim that the head is still current.
            let result=json!({"transaction":id,"decision":r.decision,"status":"participant_completion_already_durable",
                "durableCompletion":true,"claimsCurrent":false});
            b.output(&result)?;Ok(result)
        })
    }
    fn prepare_id(name:&str)->Option<&str>{
        name.strip_prefix("prepare-").and_then(|id|id.strip_suffix(".json"))
    }
    fn recover_one_unlocked(&self,path:&Path,id:&str,a:&dyn Admission,b:&mut Budget<'_>)->Result<RecoveryStep>{
        let raw=read_json_bounded(path,64<<20,b)?;
        if raw["id"]!=id{return Err("E_INTEGRITY: retained prepare transaction ID".into());}
        let raw_bytes=recovery_value_bytes(&raw,b)?;
        let decision=self.root.join(format!("decision-{id}.json"));
        let retained_delivery=self.root.join(format!("delivery-{id}.json"));
        let common=self.root.join(format!("coordinator-{id}.json"));
        let pending_delivery=!decision.try_exists()?;
        let anchored=self.acceptance_path(id).try_exists()?;
        let source=if !pending_delivery{&decision}else if common.try_exists()?&&retained_delivery.try_exists()?{&retained_delivery}else{
            if anchored{return Err("E_INTEGRITY: accepted participant decision has no exact retained delivery".into());}
            let free=recovery_free(b,raw_bytes)?;
            let retained=self.root.join(format!("retain-{id}.json")).try_exists()?;
            if retained{b.with_memory_cap(free,|b|self.require_retention(&raw,id,b))?;}
            let status=if !retained{"prepare_retention_pending"}else if common.try_exists()?{
                "coordinator_decision_awaiting_participant_delivery"
            }else{"prepared_pending_decision"};
            let historical=recovery_value_bytes(&raw["parent"],b)?;
            if historical.checked_mul(2).is_none_or(|bytes|bytes>free){
                return Ok(RecoveryStep::ReportDeferred{durable_completion:false});
            }
            return b.with_memory_cap(free,|b|admit_recovery_report(
                json!({"transaction":id,"status":status,"historical":raw["parent"]}),false,b));
        };
        let free=recovery_free(b,raw_bytes)?;
        // Decode the decision with the prepare shape reserved, then consume
        // that JSON tree into its typed receipt exactly once.
        let (receipt,receipt_bytes)=b.with_memory_cap(free,|b|->Result<(DecisionReceipt,u64)>{
            let stored=read_json_bounded(source,64<<20,b)?;
            let bytes=recovery_value_bytes(&stored,b)?.checked_mul(2).ok_or("E_LIMIT: typed recovery receipt")?;
            recovery_free(b,bytes.checked_mul(2).ok_or("E_LIMIT: raw and typed recovery receipt")?)?;
            Ok((serde_json::from_value(stored)?,bytes))
        })?;
        let phase=recovery_free(b,raw_bytes.checked_add(receipt_bytes).ok_or("E_LIMIT: retained decision and prepare")?)?;
        b.with_memory_cap(phase,|b|{
            Self::require_decision_matches(&raw,id,&receipt)?;
            if receipt.decision==Decision::Commit{self.require_retention(&raw,id,b)?;}
            if pending_delivery&&!anchored{
                let recorded=read_json_bounded(&common,64<<20,b)?;
                let free=recovery_free(b,recovery_value_bytes(&recorded,b)?)?;
                b.with_memory_cap(free,|b|a.verify_common_delivery(&recorded,&receipt,b))?;
            }
            Ok(())
        })?;
        let proposal_bytes=raw_bytes.checked_mul(2).ok_or("E_LIMIT: typed recovery proposal")?;
        recovery_free(b,raw_bytes.checked_add(proposal_bytes).and_then(|bytes|bytes.checked_add(receipt_bytes))
            .ok_or("E_LIMIT: raw and typed recovery proposal")?)?;
        let proposal:Proposal=serde_json::from_value(raw)?;
        let phase=recovery_free(b,proposal_bytes.checked_add(receipt_bytes).ok_or("E_LIMIT: recovery commit representations")?)?;
        let vector=b.with_memory_cap(phase,|b|{
            if pending_delivery{
                if anchored{self.verify_accepted_unlocked(&proposal,&receipt,a,b)?;}
                else if receipt.decision==Decision::Commit{Self::admit_first_commit(&proposal,a,b)?;}
                // Regenerate the already verified typed receipt under the
                // scoped writer budget; no cloned raw envelope is retained.
                b.check()?;
                durable_new(&decision,&serde_json::to_value(&receipt)?,b)?;
            }
            self.finish_unlocked(&proposal,&receipt,|b|{
                if pending_delivery{Ok(())}
                else if anchored{self.verify_accepted_unlocked(&proposal,&receipt,a,b)}
                else{a.verify_decision(&receipt,b)}
            },b)
        })?;
        drop(proposal);
        let decision=receipt.decision.clone();drop(receipt);
        let vector_bytes=vector_memory(&vector)?;
        let free=match recovery_free(b,vector_bytes){
            Ok(free)=>free,
            Err(_)=>return Ok(RecoveryStep::ReportDeferred{durable_completion:true}),
        };
        if vector_bytes.checked_mul(2).is_none_or(|bytes|bytes>free){
            return Ok(RecoveryStep::ReportDeferred{durable_completion:true});
        }
        // This is observation of an already durable outcome. A report that
        // cannot fit never retries, rolls back, or mislabels that outcome.
        b.with_memory_cap(free,|b|admit_recovery_report(
            json!({"transaction":id,"decision":decision,"vector":vector}),true,b))
    }
    fn acceptance_path(&self,id:&str)->PathBuf{self.root.join(format!("accepted-{id}.json"))}
    fn acceptance_scope(&self,b:&mut Budget<'_>)->Result<String>{
        use sha2::{Digest as _,Sha256};
        let root=self.root.canonicalize()?;
        let path=root.as_os_str().as_encoded_bytes();
        b.charge((path.len() as u64).div_ceil(32)+1,0)?;
        let mut h=Sha256::new();
        h.update(b"asterion.transaction-journal-acceptance/1\0");
        h.update(path);
        Ok(format!("{:x}",h.finalize()))
    }
    fn verify_accepted_unlocked(&self,p:&Proposal,r:&DecisionReceipt,a:&dyn Admission,b:&mut Budget<'_>)->Result<()>{
        let accepted=read_json_bounded(&self.acceptance_path(&p.id),8192,b)?;
        let free=recovery_free(b,recovery_value_bytes(&accepted,b)?)?;
        let common=b.with_memory_cap(free,|b|read_json_bounded(&self.root.join(format!("coordinator-{}.json",p.id)),64<<20,b))?;
        let free=coherent_retained_free(free,recovery_value_bytes(&common,b)?)?;
        let scope=self.acceptance_scope(b)?;
        b.with_memory_cap(free,|b|a.verify_acceptance(p,&common,r,&scope,&accepted,b))
    }
    /// The caller imports a separately granted participant signer. Only an
    /// exact LIVE-authorized delivery can be sealed, under the same journal
    /// lock as all durable decision transitions, before any head is advanced.
    pub(crate) fn accept_delivery_bounded(&self,id:&str,a:&dyn Admission,b:&mut Budget<'_>,
        sign:impl FnOnce(&Proposal,&Value,&DecisionReceipt,&str,&mut Budget<'_>)->Result<Value>)->Result<Value>{
        identifier(id)?;
        self.exclusive(b,|b|{
            if self.root.join(format!("decision-{id}.json")).try_exists()?{
                return Err("E_CONFLICT: participant decision is already recorded; no post-hoc acceptance".into());
            }
            let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
            let raw_bytes=recovery_value_bytes(&raw,b)?;
            let free=recovery_free(b,raw_bytes)?;
            let (r,r_bytes)=b.with_memory_cap(free,|b|->Result<(DecisionReceipt,u64)>{
                let receipt=read_json_bounded(&self.root.join(format!("delivery-{id}.json")),64<<20,b)?;
                let extent=recovery_value_bytes(&receipt,b)?;
                let typed=extent.checked_mul(2).ok_or("E_LIMIT: retained acceptance receipt")?;
                recovery_free(b,typed.checked_add(extent).ok_or("E_LIMIT: acceptance receipt parse")?)?;
                Ok((serde_json::from_value(receipt)?,typed))
            })?;
            let free=coherent_retained_free(free,r_bytes)?;
            b.with_memory_cap(free,|b|{
                Self::require_decision_matches(&raw,id,&r)?;
                if r.decision==Decision::Commit{self.require_retention(&raw,id,b)?;}
                Ok(())
            })?;
            let typed=raw_bytes.checked_mul(2).ok_or("E_LIMIT: retained acceptance proposal")?;
            coherent_retained_free(free,typed)?;
            let p:Proposal=serde_json::from_value(raw)?;
            let resident=typed.checked_add(r_bytes).ok_or("E_LIMIT: retained acceptance tuple")?;
            let free=recovery_free(b,resident)?;
            let common=b.with_memory_cap(free,|b|read_json_bounded(&self.root.join(format!("coordinator-{id}.json")),64<<20,b))?;
            let free=coherent_retained_free(free,recovery_value_bytes(&common,b)?)?;
            let scope=self.acceptance_scope(b)?;
            let accepted=b.with_memory_cap(free,|b|{
                a.verify_common_delivery(&common,&r,b)?;
                if r.decision==Decision::Commit{Self::admit_first_commit(&p,a,b)?;}
                let accepted=sign(&p,&common,&r,&scope,b)?;
                a.verify_acceptance(&p,&common,&r,&scope,&accepted,b)?;
                Ok(accepted)
            })?;
            drop((p,r,common));
            let out=json!({"transaction":id,"status":"participant_decision_accepted","published":false});
            b.output(&out)?;
            b.check()?;
            durable_new(&self.acceptance_path(id),&accepted,b)?;
            Ok(out)
        })
    }
    pub(crate) fn retain_attested_prepare_vote(&self,id:&str,participant:&str,vote:&Value,b:&mut Budget<'_>)->Result<()>{
        identifier(id)?;identifier(participant)?;
        self.exclusive(b,|b|{
            let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
            self.require_retention(&raw,id,b)?;
            let body=&vote["body"];
            if raw["id"]!=id||body["transaction"]!=id||body["participant"]!=participant||
                body["coordinator"]!=raw["coordinator"]||body["proposalDigest"]!=digest("prepared-proposal",&raw)?{
                return Err("E_INTEGRITY: attested vote differs from durable participant prepare".into());
            }
            let key=digest("transaction-prepare-attestation-entry/v1",&json!([id,participant]))?;
            durable_new(&self.root.join(format!("vote-{key}.json")),vote,b)
        })
    }
    fn outbox_path(&self,id:&str,participant:&str)->Result<PathBuf>{
        identifier(id)?;identifier(participant)?;
        // Hash the framed pair instead of joining untrusted labels with a
        // delimiter (a-b/c and a/b-c must not share a durable pathname).
        let digest=digest("transaction-outbox-entry/v1",&json!([id,participant]))?;
        Ok(self.root.join(format!("outbox-{digest}.json")))
    }
    /// Called only after the package adapter authenticated the entire receipt
    /// set. Keep all exact deliveries before the common decision is visible.
    /// Any interruption before that point leaves private, non-deliverable intent.
    pub(crate) fn record_coordinator_outbox(&self,id:&str,decision:&Value,receipts:&serde_json::Map<String,Value>,
        b:&mut Budget<'_>)->Result<()>{
        identifier(id)?;
        self.exclusive(b,|b|{
            let common=self.root.join(format!("coordinator-{id}.json"));
            if common.try_exists()?{durable_new(&common,decision,b)?;}
            for(participant,receipt)in receipts{
                b.charge(1,0)?;
                durable_new(&self.outbox_path(id,participant)?,receipt,b)?;
            }
            b.check()?;
            durable_new(&common,decision,b)
        })
    }
    pub(crate) fn coordinator_delivery_bounded(&self,id:&str,participant:&str,b:&mut Budget<'_>)->Result<Option<(Value,Value)>>{
        let path=self.outbox_path(id,participant)?;
        self.exclusive(b,|b|{
            let common=self.root.join(format!("coordinator-{id}.json"));
            if !common.try_exists()?||!path.try_exists()?{return Ok(None);}
            let common=read_json_bounded(&common,64<<20,b)?;
            let free=recovery_free(b,recovery_value_bytes(&common,b)?)?;
            let receipt=b.with_memory_cap(free,|b|read_json_bounded(&path,64<<20,b))?;
            Ok(Some((common,receipt)))
        })
    }
    /// The coordinator's signed common decision precedes every delivery. A
    /// retry may replay these exact bytes but cannot change a COMMIT to ABORT.
    pub(crate) fn record_coordinator_delivery(&self,id:&str,decision:&Value,receipt:&DecisionReceipt,
        a:&dyn Admission,b:&mut Budget<'_>)->Result<()>{
        identifier(id)?;
        self.exclusive(b,|b|{
            let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
            Self::require_decision_matches(&raw,id,receipt)?;
            if receipt.decision==Decision::Commit{self.require_retention(&raw,id,b)?;}
            a.verify_common_delivery(decision,receipt,b)?;
            let common=self.root.join(format!("coordinator-{id}.json"));
            let published=self.root.join(format!("decision-{id}.json"));
            let receipt=serde_json::to_value(receipt)?;
            // Reject conflicting durable history before staging new intent.
            if common.try_exists()?{durable_new(&common,decision,b)?;}
            if published.try_exists()?{durable_new(&published,&receipt,b)?;}
            b.check()?;
            // Retain the already signed local receipt first. If interrupted
            // here, recovery cannot apply it until the common record exists.
            durable_new(&self.root.join(format!("delivery-{id}.json")),&receipt,b)?;
            b.check()?;
            durable_new(&common,decision,b)
        })
    }
    pub fn record_coordinator(&self,id:&str,decision:&Value)->Result<()> {
        let cancel=AtomicBool::new(false);
        self.record_coordinator_bounded(id,decision,&mut Budget::new(Limits::default(),&cancel))
    }
    pub fn record_coordinator_bounded(&self,id:&str,decision:&Value,b:&mut Budget<'_>)->Result<()> {
        identifier(id)?;
        self.exclusive(b,|b|durable_new(&self.root.join(format!("coordinator-{id}.json")),decision,b))
    }
    pub fn coordinator_decision(&self,id:&str)->Result<Value> {
        let cancel=AtomicBool::new(false);
        self.coordinator_decision_bounded(id,&mut Budget::new(Limits::default(),&cancel))
    }
    pub fn coordinator_decision_bounded(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{
        identifier(id)?;self.exclusive(b,|b|read_json_bounded(&self.root.join(format!("coordinator-{id}.json")),64<<20,b))
    }
    /// Observe availability and read the actual immutable record under one
    /// lock. Contention is pending, never confused with a missing decision.
    pub(crate) fn coordinator_record_bounded(&self,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        identifier(id)?;
        self.exclusive(b,|b|{
            let path=self.root.join(format!("coordinator-{id}.json"));
            if path.try_exists()?{Ok(Some(read_json_bounded(&path,64<<20,b)?))}else{Ok(None)}
        })
    }
    pub fn prepared_bounded(&self,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        identifier(id)?;self.exclusive(b,|b|{let path=self.root.join(format!("prepare-{id}.json"));
            match std::fs::metadata(&path){
                Ok(_)=>{let raw=read_json_bounded(&path,64<<20,b)?;
                    if raw["id"]!=id{return Err("E_INTEGRITY: retained prepare transaction ID".into());}
                    self.require_retention(&raw,id,b)?;Ok(Some(raw))},
                Err(error)if error.kind()==std::io::ErrorKind::NotFound=>Ok(None),Err(error)=>Err(error.into())
            }
        })
    }
    /// A signed decision is not evidence that the participant's durable
    /// publication completed. Retain the exact completion record across later
    /// disjoint local transactions, rather than relying on CURRENT's last ID.
    pub fn finished_bounded(&self,receipt:&DecisionReceipt,b:&mut Budget<'_>)->Result<bool>{
        identifier(&receipt.transaction)?;
        self.exclusive(b,|b|{
            let path=self.root.join(format!("done-{}.json",receipt.transaction));
            match std::fs::metadata(&path){
                Ok(_)=>{
                    let done=read_json_bounded(&path,4096,b)?;
                    if done["proposal"]!=receipt.proposal_digest||done["decision"]!=serde_json::to_value(&receipt.decision)?{
                        return Err("E_INTEGRITY: participant completion differs from exact durable decision".into());
                    }
                    Ok(true)
                },
                Err(error)if error.kind()==std::io::ErrorKind::NotFound=>Ok(false),
                Err(error)=>Err(error.into()),
            }
        })
    }
    pub fn completion_vector_bounded(&self,receipt:&DecisionReceipt,a:&dyn Admission,b:&mut Budget<'_>)->Result<Option<HeadVector>>{
        a.verify_decision(receipt,b)?;identifier(&receipt.transaction)?;
        self.exclusive(b,|b|{
            let id=&receipt.transaction;
            let stored:DecisionReceipt=serde_json::from_value(read_json_bounded(
                &self.root.join(format!("decision-{id}.json")),64<<20,b)?)?;
            if serde_json::to_value(&stored)?!=serde_json::to_value(receipt)?{
                return Err("E_INTEGRITY: requested decision is not the local durable decision".into());
            }
            let raw=read_json_bounded(&self.root.join(format!("prepare-{id}.json")),64<<20,b)?;
            Self::require_decision_matches(&raw,id,receipt)?;
            let path=self.root.join(format!("done-{id}.json"));
            if !path.try_exists()?{return Ok(None);}
            let done=read_json_bounded(&path,4096,b)?;
            if done["proposal"]!=receipt.proposal_digest||done["decision"]!=serde_json::to_value(&receipt.decision)?{
                return Err("E_INTEGRITY: participant completion differs from exact durable decision".into());
            }
            let Some(hash)=done["vector"].as_str() else{return Ok(None);};
            let vector=self.vector_budgeted(hash,b)?;
            if receipt.decision==Decision::Commit{
                let p:Proposal=serde_json::from_value(raw)?;
                if vector.transaction.as_deref()!=Some(id.as_str())||vector.epoch<=p.parent.epoch||
                    p.heads.iter().any(|(namespace,revision)|vector.heads.get(namespace)!=Some(revision)){
                    return Err("E_INTEGRITY: historical vector does not identify this commit".into());
                }
            }
            Ok(Some(vector))
        })
    }
    pub fn recorded_decision_bounded(&self,id:&str,b:&mut Budget<'_>)->Result<Option<DecisionReceipt>>{
        identifier(id)?;self.exclusive(b,|b|{let path=self.root.join(format!("decision-{id}.json"));
            match std::fs::metadata(&path){Ok(_)=>Ok(Some(serde_json::from_value(read_json_bounded(&path,64<<20,b)?)?)),Err(error)if error.kind()==std::io::ErrorKind::NotFound=>Ok(None),Err(error)=>Err(error.into())}
        })
    }
    pub fn prepared(&self,id:&str)->Result<Option<Value>>{
        let cancel=AtomicBool::new(false);
        self.prepared_bounded(id,&mut Budget::new(Limits::default(),&cancel))
    }
    pub fn has_coordinator_decision(&self,id:&str)->Result<bool>{
        identifier(id)?;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        self.exclusive(&mut b,|_|Ok(self.root.join(format!("coordinator-{id}.json")).try_exists()?))
    }
}

pub trait Participant {
    fn identity(&self)->&str;
    fn prepare(&mut self,proposal:&Proposal)->Result<String>;
    fn apply_decision(&mut self,receipt:&DecisionReceipt)->Result<()>;
}
/// Decision persistence is supplied by the existing host's authorized journal,
/// not an ambient service. A failed delivery is pending roll-forward, never a
/// reason to reverse a durable COMMIT or claim all stores are current.
pub fn coordinate(proposals:&BTreeMap<String,Proposal>,participants:&mut [&mut dyn Participant],
                  persist:impl FnOnce(Decision,&BTreeMap<String,String>)->Result<BTreeMap<String,DecisionReceipt>>)->Result<Value> {
    participants.sort_by(|a,b|a.identity().cmp(b.identity()));
    let mut votes=BTreeMap::new();let mut decision=Decision::Commit;let mut failures=Vec::new();
    for participant in participants.iter_mut() {
        let id=participant.identity().to_owned();
        let p=proposals.get(&id).ok_or("E_DEPENDENCY: participant proposal")?;
        match participant.prepare(p){Ok(v)=>{votes.insert(id,v);},Err(e)=>{decision=Decision::Abort;failures.push(json!({"participant":id,"reason":e.to_string()}));break;}}
    }
    let receipts=persist(decision.clone(),&votes)?;
    for participant in participants.iter_mut() {
        if !votes.contains_key(participant.identity()){continue;}
        let r=receipts.get(participant.identity()).ok_or("E_INTEGRITY: missing durable participant decision")?;
        if r.decision!=decision{return Err("E_INTEGRITY: conflicting coordinator decisions".into());}
        if let Err(e)=participant.apply_decision(r){failures.push(json!({"participant":participant.identity(),"reason":e.to_string(),"status":"decision_delivery_pending"}));}
    }
    Ok(json!({"decision":decision,"votes":votes,"pending":failures,"complete":failures.is_empty()}))
}

#[cfg(test)]
mod lock_fixtures{
    use super::*;
    use std::sync::atomic::Ordering;

    #[test]
    fn exact_journal_decode_does_not_need_a_second_canonical_buffer()->Result<()>{
        let cancel=AtomicBool::new(false);
        let value=json!({"name":"e\u{301}","roots":(0..4096).map(|row|format!("{row:064x}")).collect::<Vec<_>>()});
        let exact=canonical(&value)?;
        let mut room=Budget::new(Limits{memory_bytes:64<<20,work:32<<20,..Limits::default()},&cancel);
        let parsed=json_extent(&exact,&mut room)?;
        let normalized:Value=serde_json::from_slice(&exact)?;
        let owned=crate::native_program::value_bytes(&normalized,room.limits.memory_bytes,0)?;
        let scratch=super::super::canonical_scratch(&normalized,&mut |_|Ok(()))?;
        let limit=(parsed+2*exact.len()as u64).max(owned+scratch+exact.len()as u64)+8192;
        let (old_native,old_wire)=crate::native_program::canonical_extent(&normalized,room.limits.memory_bytes,0)?;
        assert!(limit<owned+2*old_native+2*old_wire+exact.len()as u64);
        let mut bounded=Budget::new(Limits{memory_bytes:limit,work:32<<20,..Limits::default()},&cancel);
        assert_eq!(decode_json_bounded(&exact,&mut bounded)?,normalized);
        assert!(decode_json_bounded(br#"{"a":1,"a":1}"#,&mut room).is_err());
        assert!(decode_json_bounded(br#"{"b":2,"a":1}"#,&mut room).is_err());
        assert!(decode_json_bounded(b"{\"a\":1} ",&mut room).is_err());
        assert!(decode_json_bounded(br#"{"name":"e\u0301"}"#,&mut room).is_err());
        Ok(())
    }

    #[test]
    fn same_handle_and_separate_handles_cannot_borrow_a_live_journal_reservation()->Result<()>{
        let root=tempfile::tempdir()?;
        let journal=Journal::open(root.path())?;
        let other=Journal::open(root.path())?;
        let reader=Journal::open_readonly(root.path())?;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let mut contender=Budget::new(Limits::default(),&cancel);
        let decision=json!({"body":{"transaction":"owned-commit","decision":"commit"}});
        journal.exclusive(&mut b,|_|{
            for outcome in [journal.record_coordinator_bounded("owned-commit",&decision,&mut contender),
                other.record_coordinator_bounded("owned-commit",&decision,&mut contender)]{
                assert!(outcome.unwrap_err().to_string().starts_with("E_PENDING:"));
            }
            assert!(reader.coordinator_record_bounded("owned-commit",&mut contender).unwrap_err()
                .to_string().starts_with("E_PENDING:"));
            assert!(!root.path().join("coordinator-owned-commit.json").exists());
            cancel.store(true,Ordering::Release);
            assert!(journal.record_coordinator_bounded("owned-commit",&decision,&mut contender).unwrap_err()
                .to_string().starts_with("E_CANCELLED:"));
            cancel.store(false,Ordering::Release);
            Ok(())
        })?;
        assert_eq!(reader.coordinator_record_bounded("owned-commit",&mut contender)?,None);
        other.record_coordinator_bounded("owned-commit",&decision,&mut contender)?;
        assert_eq!(reader.coordinator_record_bounded("owned-commit",&mut contender)?,Some(decision));
        Ok(())
    }

    #[test]
    fn caught_unwind_releases_the_os_lock_for_a_verified_reopen()->Result<()>{
        let root=tempfile::tempdir()?;
        let journal=Journal::open(root.path())?;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let failed=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
            let _:Result<()>=journal.exclusive(&mut b,|_|panic!("interrupted transaction fixture"));
        }));
        assert!(failed.is_err());
        let reopened=Journal::open(root.path())?;
        assert_eq!(reopened.coordinator_record_bounded("after-unwind",&mut b)?,None);
        Ok(())
    }
}
