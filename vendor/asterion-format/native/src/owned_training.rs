//! Bounded reverse-mode acquisition of the invoking file's own typed tensor
//! graphs. This is the numerical engine shared by Android and portable hosts;
//! it contains no domain topology, corpus, pretrained weights or authority.
//! Actual samples, objectives, initializers and optimization policy are owned
//! inputs. A returned checkpoint is unaccepted private state, never a release.
use crate::{owned_inference::{self as forward,Tensor,ParameterSource,Budget,extent,integers,integer,number},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::{Arc,atomic::{AtomicBool,Ordering}}};
use sha2::{Digest as HashDigest,Sha256};
#[path="owned_training_cadence.rs"]pub(crate) mod cadence;
#[path="owned_training_ordered.rs"]
pub(crate) mod ordered;
pub use ordered::OrderedInput;
#[path="owned_training_streamed.rs"]
mod streamed;
#[path="owned_training_paged.rs"]
pub(crate) mod paged;
#[path="owned_training_paged_objective.rs"]
mod paged_objective;
#[path="owned_ctc.rs"]
mod ctc;

/// A host capability bound to one private acquisition checkpoint directory.
/// Implementations must meter actual streaming I/O, verify complete immutable
/// spans and return no ambient filesystem paths to the invoking file.
/// Private, invocation-scoped writable adjoints. Only finalized immutable
/// records may enter the signed checkpoint. Contributions are accumulated in
/// the order supplied by the reference algebra, even for aliased graph edges.
pub trait AdjointWorkspace {
    fn add(&mut self,group:usize,index:usize,value:f64,b:&mut Budget,c:&AtomicBool)->Result<()>;
    fn finish(self:Box<Self>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>;
}
pub trait CheckpointStorage{
    /// Optional private inference cache budget, derived from actual remaining
    /// host disk/write/index grants. Other storage implementations retain
    /// their exact existing streaming path.
    fn inference_cache_budget(&self)->(u64,u64,u64){(0,0,0)}
    /// Optional complete forward scan. A None preserves the authenticated
    /// range path of existing storage implementations and tight grants.
    fn ordered_input<'a>(&'a self,_record:&'a Value,_shape:&[usize],_dtype:&str,_b:&mut Budget,_c:&AtomicBool)
        ->Result<Option<Box<dyn OrderedInput+'a>>>{Ok(None)}
    fn import_parameter(&self,source:&dyn ParameterSource,name:&str,descriptor:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn read_numeric_span(&self,record:&Value,index:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>;
    fn read_f32_range(&self,record:&Value,start:usize,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>;
    fn read_f64_range(&self,record:&Value,start:usize,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>;
    fn write_f32_blocks(&self,shape:&[usize],fill:&mut dyn FnMut(usize,usize,&mut Budget,&AtomicBool)->Result<Vec<f32>>,b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn write_f64_blocks(&self,shape:&[usize],fill:&mut dyn FnMut(usize,usize,&mut Budget,&AtomicBool)->Result<Vec<f64>>,b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn adjoint_workspace<'a>(&'a self,groups:&[(Vec<usize>,Option<&Value>)],b:&mut Budget,c:&AtomicBool)->Result<Box<dyn AdjointWorkspace+'a>>;
    fn save_f32(&self,tensor:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn save_f64(&self,values:&[f64],shape:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn load_f32(&self,record:&Value,b:&mut Budget,c:&AtomicBool)->Result<Tensor>;
    fn load_f64(&self,record:&Value,shape:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>;
    fn observed_result(&self,result:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>;
    fn generate_f32(&self,shape:&[usize],work_per_element:u64,generate:&mut dyn FnMut(usize)->Result<f32>,b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn validate_record(&self,record:&Value,variance:bool,b:&mut Budget,c:&AtomicBool)->Result<()>;
    /// An exact signed prior optimizer slot which is not read or updated
    /// in this focused course may be retained by immutable reference. Other
    /// storage implementations verify it fully as before. Return true only
    /// when numerical validation is deferred until the slot is actually used.
    fn retain_inactive_optimizer_record(&self,record:&Value,variance:bool,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        self.validate_record(record,variance,b,c)?;Ok(false)
    }
    fn zero_f64(&self,shape:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>;
    fn accumulate_squares(&self,record:&Value,sum:&mut f64,b:&mut Budget,c:&AtomicBool)->Result<()>;
    fn update_adamw(&self,row:&Value,gradient:&Value,coefficients:[f64;9],b:&mut Budget,c:&AtomicBool)->Result<[Value;3]>;
    /// Keep the signed input generation and explicitly live private records.
    /// The capability may reclaim only scratch spans it created itself.
    fn retain_live(&self,records:&[&Value],b:&mut Budget,c:&AtomicBool)->Result<()>;
}

/// A bounded admitted window of a larger immutable corpus. The host resolves
/// only the exact stage/ordinal pairs needed by this call, from the pinned
/// corpus and actual preparation receipts. The complete bank identity/counts
/// stay stable across windows; changing a page never changes sampler history.
pub struct SampleBatch{
    pub identity:Value,
    pub counts:BTreeMap<String,u64>,
    // The stage lives in the alias key, not in the prepared observation.
    // Different stages can own different objectives over the same source.
    pub rows:BTreeMap<(String,u64),Arc<Value>>,
}
/// A narrowing decision made by the admitted corpus host, outside the
/// immutable numerical recipe. It carries no path, source-selection or new
/// optimizer authority. A document cannot supply this capability through its
/// input object; the native router carries it with the verified sample bank.
pub(crate) struct AcquisitionSlice{start:u64,end:u64,receipt:Value}
impl AcquisitionSlice{
    pub(crate) fn admit(recipe:&Value,checkpoint:&Value,steps:u64,resources:Value)->Result<Self>{
        let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: resource-admitted acquisition start")?};
        let total=count(recipe,"steps")?;let maximum=count(recipe,"stepsPerCheckpoint")?;
        let declared_end=start.saturating_add(maximum).min(total);
        let end=start.checked_add(steps).filter(|end|steps>0&&*end<=declared_end)
            .ok_or("E_PERMISSION: a host acquisition slice may only narrow its exact recipe")?;
        Ok(Self{start,end,receipt:json!({"schema":"asterion.host-acquisition-slice/1","startStep":start,
            "endStep":end,"declaredEndStep":declared_end,"steps":steps,"resources":resources})})
    }
    pub(crate) fn end(&self,recipe:&Value,checkpoint:&Value)->Result<u64>{
        let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: continued acquisition slice start")?};
        let maximum=start.saturating_add(count(recipe,"stepsPerCheckpoint")?).min(count(recipe,"steps")?);
        if self.start!=start||self.end<=start||self.end>maximum{
            return Err("E_STALE: admitted acquisition prefix changed its sampler position or signed extent".into());
        }
        Ok(self.end)
    }
    pub(crate) fn steps(&self)->u64{self.end-self.start}
    pub(crate) fn receipt(&self)->&Value{&self.receipt}
    pub(crate) fn verify_result(&self,result:&Value)->Result<()>{
        if result["admittedSlice"]!=self.receipt||result["checkpoint"]["step"]!=self.end||result["acquisitionPerformed"]!=true{
            return Err("E_INTEGRITY: numerical acquisition did not commit the exact host-admitted prefix".into());
        }
        Ok(())
    }
}
pub(crate) struct AcquisitionContext{
    pub enrollment:String,
    pub program:Value,
    pub graphs:BTreeMap<String,Value>,
    pub recipe:Value,
    pub batch:SampleBatch,
    pub slice:AcquisitionSlice,
    // Authenticated sibling Artwork checkpoint, never caller-provided arrays.
    pub warm:Option<Value>,
}

// Only the freshly reconstructed migration can authorize response
// matching. The same graph in a later ordinary refinement has no teacher.
pub(crate) fn response_spec(migration:&Value)->Option<&Value>{
    let rows=migration["plan"]["components"].as_array()?;
    if rows.len()==1&&rows[0].get("matchResponse").is_some(){Some(&rows[0])}else{None}
}

pub(crate) fn objective_identity(stage:&Value,transfer:Option<&Value>)->Value{
    let mut id=json!({"graph":stage["graph"],"objectives":stage["objectives"]});
    if let Some(spec)=transfer.filter(|v|v["graph"]==stage["graph"]){
        id["responseTransfer"]=json!({"scheme":"detached-activation-mse/1","weight":0.1,
            "component":spec["id"],"oldEdge":spec["edge"],"operator":spec["matchResponse"],"depth":spec["depth"]});
    }
    id
}

fn field<'a>(v:&'a Value,key:&str)->Result<&'a str>{v[key].as_str().filter(|s|!s.is_empty()).ok_or_else(||format!("E_MODEL: acquisition {key}").into())}
fn count(v:&Value,key:&str)->Result<u64>{v[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_MODEL: positive acquisition {key}").into())}
fn bytes(n:usize,width:u64)->Result<u64>{u64::try_from(n)?.checked_mul(width).ok_or_else(||"E_LIMIT: acquisition storage extent".into())}
fn admit_tensor(t:&Tensor,b:&mut Budget)->Result<()>{b.reserve(t.bytes()?.checked_add(bytes(t.shape.len(),8)?+256).ok_or("E_LIMIT: tensor residency")?)}
fn hash_value(domain:&str,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let memory=crate::native_program::value_bytes(value,b.max_bytes,0)?;
    b.reserve(memory.checked_mul(4).ok_or("E_LIMIT: acquisition fingerprint working set")?)?;
    let result=(||{b.charge(memory.checked_mul(4).ok_or("E_LIMIT: fingerprint work")?,c)?;crate::operative::digest(domain,value)})();
    b.release(memory*4);result
}
fn tensor_record(t:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let raw=t.bytes()?;b.reserve(raw.checked_mul(48).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: native tensor checkpoint projection")?)?;
    b.charge(raw.checked_mul(3).ok_or("E_LIMIT: tensor checkpoint encoding")?,c)?;
    let mut output=Vec::new();output.try_reserve_exact(usize::try_from(raw)?)?;
    for block in t.values.chunks(16384){b.charge(1,c)?;for value in block{output.extend_from_slice(&value.to_le_bytes());}}
    Ok(json!({"dtype":"f32le","shape":t.shape,"bytes":{"nativeBytes":output}}))
}
fn slot_record(values:&[f64],shape:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let raw=bytes(values.len(),8)?;b.reserve(raw.checked_mul(48).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: optimizer checkpoint projection")?)?;
    b.charge(raw.checked_mul(3).ok_or("E_LIMIT: optimizer checkpoint work")?,c)?;
    let mut output=Vec::new();output.try_reserve_exact(usize::try_from(raw)?)?;
    for block in values.chunks(8192){b.charge(1,c)?;for value in block{output.extend_from_slice(&value.to_le_bytes());}}
    Ok(json!({"dtype":"f64le","shape":shape,"bytes":{"nativeBytes":output}}))
}
fn slot(value:&Value,shape:&[usize])->Result<Vec<f64>>{
    if value["dtype"]!="f64le"||integers(&value["shape"])?!=shape{return Err("E_INTEGRITY: exact native optimizer slot shape/dtype required".into());}
    let raw=value["bytes"]["nativeBytes"].as_array().ok_or("E_INTEGRITY: actual optimizer slot octets")?;
    if raw.len()!=extent(shape)?.checked_mul(8).ok_or("E_LIMIT: optimizer extent")?{return Err("E_INTEGRITY: optimizer byte coverage".into());}
    let mut result=Vec::with_capacity(raw.len()/8);
    for chunk in raw.chunks_exact(8){let mut word=[0u8;8];for(i,v)in chunk.iter().enumerate(){word[i]=u8::try_from(v.as_u64().ok_or("E_TYPE: optimizer octet")?)?;}
        let value=f64::from_le_bytes(word);if !value.is_finite(){return Err("E_NUMERIC: nonfinite retained optimizer".into());}result.push(value);}
    Ok(result)
}

/// Initial randomness is a named counter stream pinned by the file, parameter
/// identity and explicit acquisition seed. It is not a pretrained parameter.
struct Initializer{identity:String,prefix:Sha256,kind:String,low:f64,high:f64}
/// Exact deterministic conclusions from this process, never an externally
/// supplied shortcut. Capacity follows the live numerical memory grant;
/// evicting a memo merely recalculates the same initializer.
struct InitializerMemo{clock:u64,rows:BTreeMap<String,(String,u64)>}
fn initializer_memo()->&'static std::sync::Mutex<InitializerMemo>{
    static CACHE:std::sync::OnceLock<std::sync::Mutex<InitializerMemo>>=std::sync::OnceLock::new();
    CACHE.get_or_init(||std::sync::Mutex::new(InitializerMemo{clock:0,rows:BTreeMap::new()}))
}
fn memo_initializer(identity:&str,digest:Option<&str>,b:&mut Budget,c:&AtomicBool)->Result<Option<String>>{
    b.charge(1,c)?;
    let capacity=usize::try_from(b.max_bytes/64/256).unwrap_or(usize::MAX);
    if capacity==0{return Ok(None)}
    let Ok(mut memo)=initializer_memo().lock()else{return Ok(None)};
    memo.clock=memo.clock.saturating_add(1);let tick=memo.clock;
    if let Some((value,last))=memo.rows.get_mut(identity){
        if digest.is_some_and(|expected|expected!=value.as_str()){return Err("E_INTEGRITY: deterministic initializer changed within one runtime".into())}
        *last=tick;return Ok(Some(value.clone()))
    }
    if let Some(value)=digest{
        while memo.rows.len()>=capacity{
            let Some(old)=memo.rows.iter().min_by_key(|(_,(_,time))|*time).map(|(key,_)|key.clone())else{break};
            memo.rows.remove(&old);
        }
        memo.rows.insert(identity.to_owned(),(value.to_owned(),tick));
    }
    Ok(None)
}
impl Initializer{
    fn new(name:&str,descriptor:&Value,seed:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let shape=integers(&descriptor["shape"])?;
        if shape.len()>16||shape.contains(&0){return Err("E_MODEL: initialized parameter extent".into());}
        let initial=&descriptor["initializer"];let kind=field(initial,"kind")?;
        let seed=hash_value("native-acquisition-initializer",&json!({"name":name,"seed":seed,"initializer":initial,"shape":shape}),b,c)?;
        let(low,high)=match kind{
            "constant"=>(number(initial,"value",0.0)?,0.0),
            "uniform"=>{let low=number(initial,"low",0.0)?;let high=number(initial,"high",1.0)?;if low>=high{return Err("E_MODEL: initializer interval".into());}(low,high)},
            "normal"=>{let standard=number(initial,"standard_deviation",1.0)?;if standard<=0.0{return Err("E_MODEL: positive initializer scale".into());}(number(initial,"mean",0.0)?,standard)},
            _=>return Err("E_INCOMPLETE: inherited parameters require their actual independently owned byte descriptors".into()),
        };
        // The named digest is a full 64-byte ASCII SHA block. The old
        // per-value implementation recompressed this invariant block for
        // both Box-Muller lanes across every large tensor. Clone the exact
        // initialized digest state; random bytes and signed lineage do not
        // change.
        let mut prefix=Sha256::new();prefix.update(seed.as_bytes());
        Ok(Self{identity:seed,prefix,kind:kind.into(),low,high})
    }
    fn work(&self)->u64{match self.kind.as_str(){"constant"=>1,"uniform"=>128,_=>256}}
    fn value(&self,i:usize)->Result<f32>{
        if self.kind=="constant"{let result=self.low as f32;if !result.is_finite(){return Err("E_NUMERIC: initialized parameter is nonfinite".into());}return Ok(result);}
        let mut prefix=self.prefix.clone();prefix.update((i as u64).to_le_bytes());
        let uniform=|lane:u64|->f64{let mut h=prefix.clone();h.update(lane.to_le_bytes());
            let bytes=h.finalize();let word=u64::from_le_bytes(bytes[..8].try_into().expect("SHA-256 prefix"));((word>>11)as f64+0.5)/((1u64<<53)as f64)};
        let value=match self.kind.as_str(){"uniform"=>self.low+(self.high-self.low)*uniform(0),
            "normal"=>self.low+self.high*libm::sqrt(-2.0*libm::log(uniform(0)))*libm::cos(2.0*std::f64::consts::PI*uniform(1)),
            _=>return Err("E_INVARIANT: validated initializer".into())}as f32;
        if !value.is_finite(){return Err("E_NUMERIC: initialized parameter is nonfinite".into());}Ok(value)
    }
}
// The counter stream is independent at every index. Workers fill disjoint
// pieces of an ordered buffer; the signed bytes, seed and optimizer history
// are therefore independent of the number of available CPU cores.
fn initial_block(init:&Initializer,start:usize,n:usize,parallelism:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>{
    start.checked_add(n).ok_or("E_LIMIT: initializer block extent")?;
    b.charge((n as u64).checked_mul(init.work()).ok_or("E_LIMIT: initializer work")?,c)?;
    let mut values=Vec::new();values.try_reserve_exact(n)?;values.resize(n,0.0);
    const STACK:u64=512<<10;
    let workers=if init.work()==1{1}else{parallelism.min(n.div_ceil(8192))
        .min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes)/STACK).unwrap_or(usize::MAX)).max(1)};
    if workers==1{
        for (i,value) in values.iter_mut().enumerate(){if i%1024==0{b.charge(0,c)?;}*value=init.value(start+i)?;}
        return Ok(values);
    }
    let stacks=(workers as u64).checked_mul(STACK).ok_or("E_LIMIT: initializer thread stacks")?;
    b.reserve(stacks)?;
    let result=std::thread::scope(|scope|->Result<()>{
        let width=n.div_ceil(workers);
        let mut pending=Vec::new();
        for (part,values) in values.chunks_mut(width).enumerate(){
            let first=start+part*width;
            pending.push(std::thread::Builder::new().name("asterion-init".into()).stack_size(STACK as usize).spawn_scoped(scope,move||->std::result::Result<(),String>{
                for (i,value) in values.iter_mut().enumerate(){
                    if i%1024==0&&c.load(Ordering::Relaxed){return Err("E_CANCELLED".into());}
                    *value=init.value(first+i).map_err(|e|e.to_string())?;
                }Ok(())
            })?);
        }
        let mut failure=None;
        for worker in pending{
            let error=match worker.join(){Ok(Ok(()))=>None,Ok(Err(e))=>Some(e),Err(_)=>Some("E_INTERNAL: initializer worker failed".into())};
            if failure.is_none(){failure=error;}
        }
        if let Some(error)=failure{return Err(error.into());}b.charge(0,c)
    });
    b.release(stacks);result?;Ok(values)
}

pub(crate) fn initialize(name:&str,descriptor:&Value,seed:&Value,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    let shape=integers(&descriptor["shape"])?;let n=extent(&shape)?;let initializer=Initializer::new(name,descriptor,seed,b,c)?;
    let mut values=Vec::with_capacity(n);
    for i in 0..n{if i%1024==0{b.charge(((n-i).min(1024)as u64).checked_mul(initializer.work()).ok_or("E_LIMIT: initializer work")?,c)?;}values.push(initializer.value(i)?);}
    Tensor::new(shape,values)
}

/// The same named initializer, streamed into an immutable native record.
/// A newly allocated component receives no invented historical moments.
pub(crate) fn initialize_record(name:&str,descriptor:&Value,seed:&Value,store:&dyn CheckpointStorage,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let shape=integers(&descriptor["shape"])?;
    let init=Initializer::new(name,descriptor,seed,b,c)?;
    let parallelism=std::thread::available_parallelism().map(|n|n.get()).unwrap_or(1);
    let tensor=b.with_live_scope(|b|{
        if parallelism>1&&init.work()>1&&extent(&shape)?>8192&&b.max_bytes.saturating_sub(b.live_bytes)>=8<<20{
            store.write_f32_blocks(&shape,&mut |start,n,b,c|initial_block(&init,start,n,parallelism,b,c),b,c)
        }else{store.generate_f32(&shape,init.work(),&mut |i|init.value(i),b,c)}
    })?;
    // The stored initializer already streamed and hashed these exact
    // values. Retain its identity/digest rather than generate the entire
    // tensor a second time for the very first movement measurement.
    let digest=field(&tensor,"sha256")?;
    memo_initializer(&init.identity,Some(digest),b,c)?;
    let zero=b.with_live_scope(|b|store.zero_f64(&shape,b,c))?;
    Ok(json!({"step":0,"acquisition":{"updates":0,"evidence":[],"objectives":[]},"tensor":tensor,"first":zero,"second":zero}))
}

/// Initializer comparisons must not recreate a whole parameter in RAM after
/// the training engine has streamed that parameter successfully.
pub(crate) fn initializer_digest(name:&str,descriptor:&Value,seed:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let shape=integers(&descriptor["shape"])?;let n=extent(&shape)?;
    let init=Initializer::new(name,descriptor,seed,b,c)?;
    if let Some(digest)=memo_initializer(&init.identity,None,b,c)?{return Ok(digest)}
    let mut hash=Sha256::new();
    for start in (0..n).step_by(4096){
        let end=(start+4096).min(n);
        b.charge(((end-start)as u64).checked_mul(init.work()+4).ok_or("E_LIMIT: streamed initializer digest")?,c)?;
        for i in start..end{hash.update(init.value(i)?.to_le_bytes());}
    }
    let digest=format!("{:x}",hash.finalize());
    memo_initializer(&init.identity,Some(&digest),b,c)?;
    Ok(digest)
}

/// Collect only this call's successful updates. Fold them into the established
/// sorted checkpoint arrays once at publication, not once per optimizer step.
#[derive(Default)]
struct LineageBatch { rows:BTreeMap<String,LineageDelta>, held:u64 }
#[derive(Default)]
struct LineageDelta { roots:BTreeSet<String>, objectives:BTreeSet<String>, held:u64 }
fn lineage_work(key:&str,entries:usize,b:&mut Budget,c:&AtomicBool)->Result<()> {
    let levels=u64::from(usize::BITS-(entries|1).leading_zeros())+1;
    let work=(key.len()as u64).checked_add(1).and_then(|n|n.checked_mul(levels*16))
        .ok_or("E_LIMIT: acquisition lineage comparison work")?;
    b.charge(work,c)
}
fn add_lineage(set:&mut BTreeSet<String>,key:&str,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    lineage_work(key,set.len(),b,c)?;
    if set.contains(key){return Ok(0);}
    let growth=(key.len()as u64).checked_add(256).ok_or("E_LIMIT: acquisition lineage key")?;
    b.reserve(growth)?;
    set.insert(key.to_owned());Ok(growth)
}
impl LineageBatch{
    fn record(&mut self,name:&str,a:&mut Value,evidence:&Value,objective:&str,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let updates=a["updates"].as_u64().ok_or("E_INTEGRITY: acquisition update count")?.checked_add(1).ok_or("E_LIMIT: acquisition updates")?;
        lineage_work(name,self.rows.len(),b,c)?;
        if !self.rows.contains_key(name){
            let held=(name.len()as u64).checked_add(1024).ok_or("E_LIMIT: acquisition parameter lineage")?;
            b.reserve(held)?;
            self.held=self.held.checked_add(held).ok_or("E_LIMIT: acquisition lineage residency")?;
            self.rows.insert(name.to_owned(),LineageDelta{held,..LineageDelta::default()});
        }
        let row=self.rows.get_mut(name).ok_or("E_INVARIANT: acquisition parameter delta")?;
        let mut growth=0u64;
        for value in evidence.as_array().ok_or("E_EVIDENCE: actual evidence roots")?{
            let key=value.as_str().ok_or("E_EVIDENCE: evidence identity")?;
            growth=growth.checked_add(add_lineage(&mut row.roots,key,b,c)?).ok_or("E_LIMIT: acquisition lineage growth")?;
        }
        growth=growth.checked_add(add_lineage(&mut row.objectives,objective,b,c)?).ok_or("E_LIMIT: acquisition lineage growth")?;
        row.held=row.held.checked_add(growth).ok_or("E_LIMIT: acquisition parameter lineage residency")?;
        self.held=self.held.checked_add(growth).ok_or("E_LIMIT: acquisition lineage residency")?;
        a["updates"]=json!(updates);Ok(())
    }
    fn finish(&mut self,name:&str,a:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let Some(row)=self.rows.remove(name) else{return Ok(());};
        let LineageDelta{roots,objectives,held}=row;
        let old=crate::native_program::value_bytes(a,b.max_bytes,0)?;
        // The working generation owns these arrays; move their strings instead
        // of cloning prior hashes or touching the read-only input checkpoint.
        let retained=b.with_live_scope(|b|{
            for (key,mut joined) in [("evidence",roots),("objectives",objectives)]{
                let prior=a[key].as_array().ok_or("E_INTEGRITY: prior acquisition lineage")?;
                let count=prior.len().checked_add(joined.len()).ok_or("E_LIMIT: exact acquisition lineage extent")?;
                let mut ordered=true;let mut previous=None;
                for value in prior{
                    let current=value.as_str().ok_or("E_INTEGRITY: prior lineage identity")?;
                    b.charge((current.len()as u64).checked_add(1).ok_or("E_LIMIT: lineage validation work")?,c)?;
                    if previous.is_some_and(|p:&str|p>=current){ordered=false;}
                    previous=Some(current);
                }
                b.reserve(bytes(count,std::mem::size_of::<Value>()as u64)?.checked_add(1024)
                    .ok_or("E_LIMIT: checkpoint lineage join workspace")?)?;
                let Value::Array(prior)=a[key].take() else{return Err("E_INTEGRITY: prior acquisition lineage".into());};
                let mut values=Vec::with_capacity(count);
                if ordered{
                    // The normal checkpoint path is a linear sorted merge.
                    let mut advance=joined.into_iter().peekable();
                    for existing in prior{
                        let current=existing.as_str().ok_or("E_INTEGRITY: prior lineage identity")?;
                        while let Some(incoming)=advance.peek(){
                            b.charge((current.len().min(incoming.len())as u64).checked_add(1).ok_or("E_LIMIT: lineage merge work")?,c)?;
                            match incoming.as_str().cmp(current){
                                std::cmp::Ordering::Less=>values.push(Value::String(advance.next().ok_or("E_INVARIANT: lineage merge cursor")?)),
                                std::cmp::Ordering::Equal=>{advance.next();break;}
                                std::cmp::Ordering::Greater=>break,
                            }
                        }
                        b.charge(1,c)?;values.push(existing);
                    }
                    for value in advance{b.charge(1,c)?;values.push(Value::String(value));}
                }else{
                    // Legacy fixtures and imported predecessors can contain
                    // unordered or duplicate roots: preserve set semantics.
                    b.reserve(bytes(prior.len(),256)?)?;
                    for value in prior{
                        let Value::String(value)=value else{return Err("E_INTEGRITY: prior lineage identity".into());};
                        lineage_work(&value,joined.len(),b,c)?;
                        joined.insert(value);
                    }
                    for value in joined{b.charge(1,c)?;values.push(Value::String(value));}
                }
                a[key]=Value::Array(values);
            }
            crate::native_program::value_bytes(a,b.max_bytes,0)
        })?;
        b.release(old.checked_add(held).ok_or("E_LIMIT: retired acquisition lineage")?);
        b.reserve(retained)?;
        self.held=self.held.checked_sub(held).ok_or("E_INVARIANT: acquisition lineage settlement")?;Ok(())
    }
}

struct Parameter { tensor:Tensor, first:Vec<f64>, second:Vec<f64>, step:u64, acquisition:Value }
struct Tape { values:BTreeMap<String,Tensor>, gradients:BTreeMap<String,Vec<f64>>, reached:BTreeSet<String> }

fn tape(program:&Value,inputs:&BTreeMap<String,Tensor>,parameters:&BTreeMap<String,Parameter>,b:&mut Budget,c:&AtomicBool)->Result<Tape>{
    if program["version"]!=1||program["origin"]!="asterion-developed"{return Err("E_MODEL: owned typed graph required for native acquisition".into());}
    let signatures=program["inputs"].as_object().ok_or("E_MODEL: acquisition graph inputs")?;
    let declarations=program["parameters"].as_object().ok_or("E_MODEL: acquisition graph parameters")?;
    if inputs.len()!=signatures.len(){return Err("E_MODEL: exact acquisition graph input set".into());}
    let mut values=BTreeMap::new();
    for(name,value)in inputs{
        if integers(&signatures[name]["shape"])?!=value.shape{return Err("E_MODEL: acquisition graph input shape".into());}
        admit_tensor(value,b)?;values.insert(name.clone(),value.clone());
    }
    for node in program["nodes"].as_array().ok_or("E_MODEL: actual acquisition graph nodes")?{
        b.charge(1,c)?;let name=field(node,"id")?;
        if values.contains_key(name)||signatures.contains_key(name)||declarations.contains_key(name){return Err("E_MODEL: duplicate acquisition edge identity".into());}
        let names=node["inputs"].as_array().ok_or("E_MODEL: actual acquisition edges")?.iter().map(|name|name.as_str().ok_or("E_MODEL: edge identity")).collect::<std::result::Result<Vec<_>,_>>()?;
        for name in &names{if !values.contains_key(*name){let declaration=declarations.get(*name).ok_or("E_MODEL: unresolved/forward acquisition edge")?;
            let key=field(declaration,"acquisitionKey")?;let parameter=parameters.get(key).ok_or("E_MODEL: actual shared native parameter")?;
            if integers(&declaration["shape"])?!=parameter.tensor.shape{return Err("E_MODEL: shared parameter shape mismatch".into());}
            admit_tensor(&parameter.tensor,b)?;values.insert((*name).to_owned(),parameter.tensor.clone());
        }}
        let args=names.iter().map(|name|values.get(*name).ok_or("E_MODEL: acquired edge unavailable")).collect::<std::result::Result<Vec<_>,_>>()?;
        let shape=integers(&node["shape"])?;let op=field(node,"op")?;
        if forward::primitive_shape(op,&args,&node["attrs"])?!=shape{return Err("E_MODEL: acquisition primitive would allocate outside its typed shape".into());}
        b.reserve(bytes(extent(&shape)?,4)?.checked_add(bytes(shape.len(),8)?+256).ok_or("E_LIMIT: activation storage")?)?;
        let output=forward::primitive(op,&args,&node["attrs"],b,c)?;
        if output.shape!=shape{return Err("E_MODEL: actual acquisition activation shape".into());}
        b.charge(bytes(output.values.len(),4)?,c)?;values.insert(name.to_owned(),output);
    }
    for edge in program["outputs"].as_object().ok_or("E_MODEL: actual graph outputs")?.values(){
        let edge=edge.as_str().ok_or("E_MODEL: actual output edge")?;
        if !values.contains_key(edge){let descriptor=declarations.get(edge).ok_or("E_MODEL: unavailable actual acquisition output")?;
            let parameter=parameters.get(field(descriptor,"acquisitionKey")?).ok_or("E_MODEL: direct owned parameter output")?;
            admit_tensor(&parameter.tensor,b)?;values.insert(edge.to_owned(),parameter.tensor.clone());
        }
    }
    Ok(Tape{values,gradients:BTreeMap::new(),reached:BTreeSet::new()})
}

fn add_gradient(tape:&mut Tape,edge:&str,gradient:Vec<f64>,b:&mut Budget)->Result<()>{
    if gradient.iter().any(|x|!x.is_finite())||tape.values.get(edge).is_none_or(|value|value.values.len()!=gradient.len()){
        return Err("E_NUMERIC: finite correctly shaped objective adjoint required".into());
    }
    if let Some(old)=tape.gradients.get_mut(edge){for(a,z)in old.iter_mut().zip(gradient){*a+=z;if !a.is_finite(){return Err("E_NUMERIC: objective adjoint overflow".into());}}}
    else{b.reserve(bytes(gradient.len(),8)?.checked_add(256).ok_or("E_LIMIT: objective adjoint")?)?;tape.gradients.insert(edge.to_owned(),gradient);}Ok(())
}

// An explicit owned-recipe L1 objective over actual native image codes.
// Only the validity mask may be shared: the original evidence target must
// retain every NCHW code. This topology never broadcasts other objectives.
#[derive(Clone,Copy)]
struct ImageProtection {
    mask_shape:[usize;4],
    pixels:usize,
    image_codes:usize,
    channels:usize,
}
impl ImageProtection {
    fn index(self,code:usize)->usize{(code/self.image_codes)*self.pixels+code%self.pixels}
}
fn image_protection(shape:&[usize],objective:&Value)->Result<Option<ImageProtection>>{
    let Some(topology)=objective.get("validityTopology")else{return Ok(None);};
    let pointer=objective["validity"].as_str().filter(|s|s.starts_with('/')&&s.len()>1);
    let target=objective["target"].as_str().filter(|s|s.starts_with('/')&&s.len()>1);
    if topology!="image-protection-nchw"||objective["kind"]!="l1"||pointer.is_none()||target.is_none()||pointer==target{
        return Err("E_MODEL: image protection needs explicit L1 original and distinct validity evidence pointers".into());
    }
    let [batch,channels,height,width]=shape else{return Err("E_MODEL: image protection requires exact NCHW output".into());};
    if *batch==0||*height==0||*width==0||!matches!(*channels,3|4){
        return Err("E_MODEL: image protection requires nonempty RGB or RGBA NCHW output".into());
    }
    let pixels=extent(&shape[2..])?;let image_codes=extent(&shape[1..])?;extent(shape)?;
    Ok(Some(ImageProtection{mask_shape:[*batch,1,*height,*width],pixels,image_codes,channels:*channels}))
}
fn validate_image_protection_evidence(shape:&[usize],target:&Value,mask:Option<&Value>,objective:&Value)->Result<()>{
    let Some(layout)=image_protection(shape,objective)?else{return Ok(());};
    let exact=|value:&Value,expected:&[usize]|value["shape"].as_array().is_some_and(|axes|
        axes.len()==expected.len()&&axes.iter().zip(expected).all(|(axis,size)|axis.as_u64()==u64::try_from(*size).ok()));
    if !exact(target,shape)||!mask.is_some_and(|value|exact(value,&layout.mask_shape)){
        return Err("E_EVIDENCE: exact original NCHW and one-channel spatial protection must match before numerical allocation".into());
    }Ok(())
}

// A signed image-reconstruction objective can acquire matching spatial
// differences rather than reward arbitrary sharpness. Each pair uses only
// actual observed endpoints, within the same image/channel/row.
#[derive(Clone,Copy)]
struct SpatialGradient { height:usize,width:usize,pixels:usize,channels:usize,distance:usize }
impl SpatialGradient {
    fn new(shape:&[usize],objective:&Value)->Result<Self>{
        let [batch,channels,height,width]=shape else{return Err("E_MODEL: spatial gradient requires NCHW".into());};
        let distance=integer(objective,"distance")?;
        if *batch==0||*channels==0||*height==0||*width==0||distance==0||distance>=(*height).max(*width){return Err("E_MODEL: spatial gradient extent/distance".into());}
        Ok(Self{height:*height,width:*width,pixels:extent(&shape[2..])?,channels:*channels,distance})
    }
    fn mask_shape(self,shape:&[usize])->[usize;4]{[shape[0],1,self.height,self.width]}
    fn mask(self,code:usize)->usize{(code/(self.channels*self.pixels))*self.pixels+code%self.pixels}
    // All four incident differences, with orientation from the centre. The
    // forward pair traversal and per-element adjoint use exactly these edges.
    fn neighbours(self,i:usize)->[Option<usize>;4]{
        let x=i%self.width;let y=(i/self.width)%self.height;let d=self.distance;
        [if x+d<self.width{Some(i+d)}else{None},if y+d<self.height{Some(i+d*self.width)}else{None},
         if x>=d{Some(i-d)}else{None},if y>=d{Some(i-d*self.width)}else{None}]
    }
}
/// Objectives reduce only over actual valid elements; absent labels and empty
/// masks cannot manufacture a successful loss or count as acquired evidence.
pub(crate) fn objective(prediction:&Tensor,target:&Tensor,validity:Option<&Tensor>,objective:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<f64>)>{
    let kind=field(objective,"kind")?;let weight=number(objective,"weight",1.0)?;if weight<=0.0{return Err("E_MODEL: positive objective weight".into());}
    let protection=image_protection(&prediction.shape,objective)?;
    let size=prediction.values.len();b.reserve(bytes(size,8)?)?;b.charge(bytes(size,32)?,c)?;
    let mut gradient=vec![0.0;size];
    if kind=="ctc"{
        if validity.is_some(){return Err("E_MODEL: CTC lengths belong to the exact observed label rows".into());}
        let loss=ctc::loss(prediction,target,weight,&mut gradient,b,c)?;
        return Ok((loss,gradient));
    }
    if kind=="cross_entropy"{
        if validity.is_some(){return Err("E_MODEL: categorical acquisition validity uses its exact ignore_index".into());}
        let axis=integer(objective,"class_axis")?;if axis>=prediction.shape.len(){return Err("E_MODEL: class axis".into());}
        let mut shape=prediction.shape.clone();let classes=shape.remove(axis);
        if shape!=target.shape{return Err("E_MODEL: class label topology".into());}
        let outer=extent(&prediction.shape[..axis])?;let inner=extent(&prediction.shape[axis+1..])?;
        let ignore=objective["ignore_index"].as_i64().unwrap_or(-100);let mut valid=0u64;let mut loss=0.0;
        for row in 0..outer{for column in 0..inner{b.charge(classes as u64,c)?;
            let label=target.values[row*inner+column]as f64;
            if label.fract()!=0.0{return Err("E_TYPE: actual integer class label".into());}
            if label==ignore as f64{continue;}
            if label<0.0||label>=classes as f64{return Err("E_TYPE: actual class label outside the declared vocabulary".into());}
            let maximum=(0..classes).map(|i|prediction.values[(row*classes+i)*inner+column]as f64).fold(f64::NEG_INFINITY,f64::max);
            let sum=(0..classes).map(|i|libm::exp(prediction.values[(row*classes+i)*inner+column]as f64-maximum)).sum::<f64>();
            loss+=libm::log(sum)+maximum-prediction.values[(row*classes+label as usize)*inner+column]as f64;
            for class in 0..classes{let index=(row*classes+class)*inner+column;
                gradient[index]=libm::exp(prediction.values[index]as f64-maximum)/sum-if class==label as usize{1.0}else{0.0};}
            valid+=1;
        }}
        if valid==0{return Err("E_EVIDENCE: objective has no actual class labels".into());}
        for value in &mut gradient{*value*=weight/valid as f64;}return Ok((loss*weight/valid as f64,gradient));
    }
    if target.shape!=prediction.shape{return Err("E_MODEL: objective targets cannot silently broadcast".into());}
    if kind=="spatial_gradient" {
        let layout=SpatialGradient::new(&prediction.shape,objective)?;
        let per_channel=validity.is_some_and(|mask|mask.shape==prediction.shape);
        if validity.is_some_and(|mask|(!per_channel&&mask.shape.as_slice()!=layout.mask_shape(&prediction.shape))||mask.values.iter().any(|v|!v.is_finite()||*v<0.0||*v>1.0)){return Err("E_EVIDENCE: spatial gradient validity topology".into());}
        let valid=|i:usize|validity.map_or(1.0,|mask|mask.values[if per_channel{i}else{layout.mask(i)}]as f64);
        let residual=|i:usize|prediction.values[i]as f64-target.values[i]as f64;
        let(mut loss,mut divisor)=(0.0,0.0);
        for i in 0..size { if i%16384==0{b.charge(1,c)?;}
            for j in layout.neighbours(i)[..2].iter().flatten().copied(){let w=valid(i).min(valid(j));let delta=residual(i)-residual(j);
                loss+=w*delta*delta;divisor+=w; }
        }
        if divisor<=0.0||!divisor.is_finite(){return Err("E_EVIDENCE: spatial gradient has no observed pair".into());}
        let factor=weight/divisor;
        for i in 0..size{if i%16384==0{b.charge(1,c)?;}
            for j in layout.neighbours(i).iter().flatten().copied(){gradient[i]+=2.0*factor*valid(i).min(valid(j))*(residual(i)-residual(j));}
        }
        loss*=factor;if !loss.is_finite()||gradient.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: spatial gradient objective".into());}
        return Ok((loss,gradient));
    }
    let axis=if kind=="cosine"{let axis=integer(objective,"axis")?;if axis>=prediction.shape.len(){return Err("E_MODEL: cosine feature axis".into());}Some(axis)}else{None};
    let mut reduced=prediction.shape.clone();if let Some(axis)=axis{reduced.remove(axis);}
    let expected_mask=protection.as_ref().map(|layout|&layout.mask_shape[..]).unwrap_or(&reduced);
    if protection.is_some()&&validity.is_none()||validity.is_some_and(|mask|
        mask.shape.as_slice()!=expected_mask||mask.values.iter().any(|x|!x.is_finite()||*x<0.0||*x>1.0)){
        return Err("E_EVIDENCE: actual validity weights must cover the exact objective topology".into());
    }
    let divisor=validity.map(|mask|mask.values.iter().map(|x|*x as f64).sum::<f64>()).unwrap_or(extent(&reduced)?as f64)
        *protection.map_or(1.0,|layout|layout.channels as f64);
    if divisor<=0.0||!divisor.is_finite(){return Err("E_EVIDENCE: objective validity has no observed elements".into());}
    let mut loss=0.0;
    if let Some(axis)=axis{
        let outer=extent(&prediction.shape[..axis])?;let n=prediction.shape[axis];let inner=extent(&prediction.shape[axis+1..])?;
        let epsilon=number(objective,"epsilon",1e-8)?;if epsilon<=0.0{return Err("E_MODEL: positive cosine floor".into());}
        for row in 0..outer{for column in 0..inner{b.charge(bytes(n,24)?,c)?;
            let(mut aa,mut zz,mut az)=(0.0,0.0,0.0);for i in 0..n{let index=(row*n+i)*inner+column;let a=prediction.values[index]as f64;let z=target.values[index]as f64;aa+=a*a;zz+=z*z;az+=a*z;}
            let a=libm::sqrt(aa);let z=libm::sqrt(zz);let denominator=a.max(epsilon)*z.max(epsilon);let cosine=az/denominator;
            let factor=validity.map(|v|v.values[row*inner+column]as f64).unwrap_or(1.0)*weight/divisor;
            loss+=factor*(1.0-cosine);
            for i in 0..n{let index=(row*n+i)*inner+column;
                gradient[index]=factor*(-target.values[index]as f64/denominator+if a>=epsilon{cosine*prediction.values[index]as f64/aa}else{0.0});}
        }}
    }else{
        let delta=number(objective,"delta",1.0)?;if kind=="huber"&&delta<=0.0{return Err("E_MODEL: positive Huber delta".into());}
        for i in 0..size{
            if i%16384==0{b.charge(1,c)?;}
            let a=prediction.values[i]as f64;let z=target.values[i]as f64;let d=a-z;
            let(value,derivative)=match kind{
                "mse"=>(d*d,2.0*d),"l1"=>(d.abs(),if d>0.0{1.0}else if d<0.0{-1.0}else{0.0}),
                "huber"=>if d.abs()<=delta{(0.5*d*d,d)}else{(delta*(d.abs()-0.5*delta),delta*d.signum())},
                "binary_cross_entropy"=>{if !(0.0..=1.0).contains(&z){return Err("E_EVIDENCE: binary label outside its actual domain".into());}
                    (a.max(0.0)-a*z+libm::log1p(libm::exp(-a.abs())),1.0/(1.0+libm::exp(-a))-z)},
                _=>return Err("E_CAPABILITY: unsupported actual acquisition objective".into()),
            };
            let index=protection.map_or(i,|layout|layout.index(i));
            let factor=validity.map(|v|v.values[index]as f64).unwrap_or(1.0)*weight/divisor;loss+=value*factor;gradient[i]=derivative*factor;
        }
    }
    if !loss.is_finite()||gradient.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: nonfinite actual acquisition objective".into());}Ok((loss,gradient))
}

fn reverse(program:&Value,tape:&mut Tape,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for node in program["nodes"].as_array().ok_or("E_MODEL: reverse graph")?.iter().rev(){
        b.charge(1,c)?;let id=field(node,"id")?;let Some(gradient)=tape.gradients.remove(id)else{continue};
        let names=node["inputs"].as_array().ok_or("E_MODEL: reverse edges")?.iter().map(|v|v.as_str().ok_or("E_MODEL: reverse edge identity")).collect::<std::result::Result<Vec<_>,_>>()?;
        let args=names.iter().map(|name|tape.values.get(*name).ok_or("E_MODEL: retained reverse input")).collect::<std::result::Result<Vec<_>,_>>()?;
        // Allocate only genuinely differentiable edges. Index and mask inputs
        // never become trainable through a fabricated straight-through rule.
        let operation=field(node,"op")?;
        let differentiable=|i:usize|!matches!(operation,"constant"|"position_grid"|"not_equal"|"threshold_mask")&&
            !(operation=="embedding"&&i==0)&&!(operation=="attention"&&i==3);
        for(i,name)in names.iter().enumerate(){if differentiable(i)&&!tape.gradients.contains_key(*name){
            b.reserve(bytes(args[i].values.len(),8)?.checked_add(256).ok_or("E_LIMIT: retained adjoint")?)?;
            tape.gradients.insert((*name).to_owned(),vec![0.0;args[i].values.len()]);
        }}
        let output=tape.values.get(id).ok_or("E_MODEL: retained reverse output")?;
        let disjoint_bias=operation=="linear"&&names.len()==3&&names[2]!=names[0]&&names[2]!=names[1];
        if operation=="attention"&&names.len()>=3&&names[0]!=names[1]&&names[0]!=names[2]&&names[1]!=names[2]{
            let mut q=tape.gradients.remove(names[0]).ok_or("E_INVARIANT: attention query edge")?;
            let mut k=tape.gradients.remove(names[1]).ok_or("E_INVARIANT: attention key edge")?;
            let mut v=tape.gradients.remove(names[2]).ok_or("E_INVARIANT: attention value edge")?;
            crate::owned_backward::backward_attention_disjoint(&args,output,&gradient,&node["attrs"],b,c,
                [&mut q,&mut k,&mut v])?;
            tape.gradients.insert(names[0].to_owned(),q);tape.gradients.insert(names[1].to_owned(),k);
            tape.gradients.insert(names[2].to_owned(),v);
        }else{
            crate::owned_backward::backward_with_disjoint_bias(operation,&args,output,&gradient,&node["attrs"],disjoint_bias,b,c,|argument,index,value|{
                if !value.is_finite(){return Err("E_NUMERIC: nonfinite native derivative".into());}
                if !differentiable(argument){if value!=0.0{return Err("E_INVARIANT: discrete input derivative".into());}return Ok(());}
                let input=tape.gradients.get_mut(names[argument]).ok_or("E_INVARIANT: admitted adjoint storage")?;
                let element=input.get_mut(index).ok_or("E_INVARIANT: primitive adjoint index")?;*element+=value;
                if !element.is_finite(){return Err("E_NUMERIC: accumulated derivative overflow".into());}Ok(())
            })?;
        }
        b.release(bytes(gradient.len(),8)?.checked_add(256).ok_or("E_LIMIT: consumed adjoint")?);
    }
    for(name,descriptor)in program["parameters"].as_object().ok_or("E_MODEL: reverse parameter declarations")?{
        if tape.gradients.contains_key(name){tape.reached.insert(field(descriptor,"acquisitionKey")?.to_owned());}
    }Ok(())
}

/// Every invocation advances a bounded prefix. The exact returned parameter,
/// optimizer, sampler and evidence state is required on continuation; recomputing
/// moments from descriptive counters or accepting an unrelated cursor is refused.
pub fn acquire(program:&Value,graphs:&BTreeMap<String,Value>,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool,
    parse:&dyn Fn(&Value,&Value)->Result<Tensor>,storage:Option<&dyn CheckpointStorage>,batch:Option<&SampleBatch>)->Result<Value>{
    acquire_seeded(program,graphs,inputs,source,b,c,parse,storage,batch,None,None,None)
}

/// Only an authenticated host acquisition boundary may supply an inherited
/// parameter bank. A new evidence schedule starts at zero while each owned
/// parameter retains its exact tensor, optimizer moments, clock and lineage.
pub(crate) fn acquire_seeded(program:&Value,graphs:&BTreeMap<String,Value>,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool,
    parse:&dyn Fn(&Value,&Value)->Result<Tensor>,storage:Option<&dyn CheckpointStorage>,batch:Option<&SampleBatch>,warm:Option<&Value>,transfer:Option<&Value>,paired:Option<&str>)->Result<Value>{
    acquire_admitted(program,graphs,inputs,source,b,c,parse,storage,batch,warm,None,transfer,paired)
}

/// The generic corpus route may shorten a call when the current host grant
/// cannot retain its declared maximum window. The signed program/recipe,
/// bank digest and cumulative sampling history remain exactly the same.
pub(crate) fn acquire_windowed(program:&Value,graphs:&BTreeMap<String,Value>,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool,
    parse:&dyn Fn(&Value,&Value)->Result<Tensor>,storage:Option<&dyn CheckpointStorage>,batch:&SampleBatch,slice:&AcquisitionSlice,warm:Option<&Value>)->Result<Value>{
    if storage.is_none(){return Err("E_PERMISSION: adaptive acquisition requires authenticated checkpoint storage".into());}
    acquire_admitted(program,graphs,inputs,source,b,c,parse,storage,Some(batch),warm,Some(slice),None,None)
}

/// Exact data-dependency closure of the objectives of one acquisition
/// stage. This is not a lossy activation heuristic: unrelated output heads
/// cannot affect the selected objective, and therefore need not execute.
fn objective_ancestors<'a>(graph:&'a Value,stage:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<&'a str>>{
    let mut needed=BTreeSet::new();
    for spec in stage["objectives"].as_array().ok_or("E_MODEL: objective closure roster")?{
        b.charge(1,c)?;
        let edge=graph["outputs"][field(spec,"output")?].as_str().ok_or("E_MODEL: actual objective closure output")?;
        if needed.insert(edge){b.reserve(96+edge.len()as u64)?;}
    }
    for node in graph["nodes"].as_array().ok_or("E_MODEL: objective closure nodes")?.iter().rev(){
        b.charge(1,c)?;let id=field(node,"id")?;
        if !needed.contains(id){continue;}
        for input in node["inputs"].as_array().ok_or("E_MODEL: objective closure inputs")?{
            let edge=input.as_str().ok_or("E_MODEL: objective closure input identity")?;
            if needed.insert(edge){b.reserve(96+edge.len()as u64)?;}
        }
    }
    Ok(needed)
}
fn acquire_admitted(program:&Value,graphs:&BTreeMap<String,Value>,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool,
    parse:&dyn Fn(&Value,&Value)->Result<Tensor>,storage:Option<&dyn CheckpointStorage>,batch:Option<&SampleBatch>,warm:Option<&Value>,slice:Option<&AcquisitionSlice>,transfer:Option<&Value>,paired:Option<&str>)->Result<Value>{
    if program["schema"]!="asterion.native-acquisition/1"||program["origin"]!="asterion-developed"{
        return Err("E_MODEL: independently owned native acquisition program".into());
    }
    b.acceleration.configure(program)?;
    let baseline=b.live_bytes;
    let outcome=(||{
        let recipe=&inputs["recipe"];let samples=inputs["samples"].as_array().ok_or("E_EVIDENCE: actual numerical sample array required")?;
        if batch.is_none()&&samples.is_empty()||batch.is_some()&&!samples.is_empty(){return Err("E_PERMISSION: one exact actual acquisition sample source required".into());}
        let stages=recipe["stages"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual acquisition stages")?;
        let steps=count(recipe,"steps")?;let call_steps=count(recipe,"stepsPerCheckpoint")?;
        if call_steps>count(&program["policy"],"maximumStepsPerCall")?{return Err("E_RESOURCE: requested acquisition slice exceeds the owned policy".into());}
        let selected=recipe["trainable"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: explicit selected owned parameter identities")?;
        let trainable=selected.iter().map(|name|name.as_str().ok_or("E_MODEL: trainable identity").map(str::to_owned)).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if selected.len()!=trainable.len(){return Err("E_MODEL: duplicate selected parameter".into());}
        let declarations=program["parameters"].as_object().ok_or("E_MODEL: actual acquisition parameter catalog")?;
        for name in &trainable{if declarations.get(name).is_none_or(|descriptor|descriptor["trainable"]==false){return Err("E_PERMISSION: trainable parameter is outside its owned acquisition policy".into());}}
        let mut needed=BTreeSet::new();for stage in stages{
            let graph=graphs.get(field(stage,"graph")?).ok_or("E_MODEL: actual selected owned graph")?;
            for descriptor in graph["parameters"].as_object().ok_or("E_MODEL: selected parameter correspondence")?.values(){needed.insert(field(descriptor,"acquisitionKey")?.to_owned());}
        }
        let omitted=trainable.difference(&needed).cloned().collect::<BTreeSet<_>>();
        let retained_bank=recipe.get("retainedBankPolicy");
        if !omitted.is_empty()&&retained_bank.is_none(){return Err("E_MODEL: selected acquisition parameter has no selected native graph path".into());}
        let program_digest=hash_value("native-acquisition-program",program,b,c)?;
        let recipe_digest=hash_value("native-acquisition-recipe",recipe,b,c)?;
        let bank_identity=batch.map(|bank|json!({"corpus":bank.identity,"stageCounts":bank.counts}));
        let sample_digest=hash_value("native-acquisition-samples",bank_identity.as_ref().unwrap_or(&inputs["samples"]),b,c)?;
        let checkpoint=&inputs["checkpoint"];
        if !checkpoint.is_null()&&(checkpoint["schema"]!="asterion.native-acquisition-checkpoint/1"||checkpoint["program"]!=program_digest||
            checkpoint["recipe"]!=recipe_digest||checkpoint["samples"]!=sample_digest||checkpoint["sourceRevision"]!=inputs["revision"]){
            return Err("E_STALE: acquisition continuation changed graph, objective, actual evidence or source pin".into());
        }
        let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: actual acquisition step")?};
        if start>=steps{return Err("E_STALE: acquisition checkpoint already exhausted its exact recipe".into());}
        let end=if let Some(slice)=slice{slice.end(recipe,checkpoint)?}else{start.saturating_add(call_steps).min(steps)};
        if warm.is_some()&&!checkpoint.is_null(){return Err("E_STALE: inherited parameters cannot replace a continued checkpoint".into());}
        let parameter_checkpoint=warm.unwrap_or(checkpoint);
        let mut focused=BTreeSet::new();
        let updates=if let Some(roster)=recipe.get("exclusiveParameters"){
            if parameter_checkpoint.is_null(){return Err("E_PERMISSION: focused updates require actual previous state".into())}
            for item in roster.as_array().ok_or("E_TYPE: exclusive parameter roster")?{
                let key=item.as_str().ok_or("E_TYPE: exclusive parameter")?;
                if !trainable.contains(key)||!focused.insert(key.to_owned()){return Err("E_PERMISSION: unknown or repeated focus".into())}
            }
            if focused.is_empty()||recipe["refinementFocus"].as_str().is_none(){return Err("E_MODEL: empty component focus".into())}
            &focused
        }else{&trainable};
        if let Some(policy)=retained_bank{
            // The generic direct/initial acquisition APIs may never create
            // this mode. Only a host-authenticated, replayed E03 corpus
            // recipe can retain a complete already acquired bank while
            // omitting unavailable/unneeded teaching audiences.
            let material=policy==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY&&
                recipe["refinementFocus"]=="new-components-only/1"&&recipe["refinementGraphs"]==json!(["surface-flow"])&&
                stages.len()==1&&stages[0]["graph"]=="surface-flow"&&recipe["retainedSurfaceCodec"]["schema"]==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY;
            let defect=policy=="geometry-retained-bank-active-role-only/1"&&
                recipe["refinementFocus"]=="source-bound-local-geometry-defect/1";
            if !(material||defect)||slice.is_none()||storage.is_none()||
                program["source"]!="owned-architecture-corpus"||program["architecture"]["profile"]!="E03"||
                focused.is_empty()||!focused.is_subset(&needed)||omitted.is_empty()||transfer.is_some()||
                parameter_checkpoint["parameters"].as_object().is_none_or(|rows|
                    rows.keys().collect::<BTreeSet<_>>()!=trainable.iter().collect::<BTreeSet<_>>()||
                    rows.iter().any(|(name,row)|{
                        let acquired=row["step"].as_u64().unwrap_or(0)>0&&row["acquisition"]["updates"].as_u64().unwrap_or(0)>0;
                        // Fresh independently admitted material specialist
                        // slots are initialized at clock zero under the
                        // verified growth roster. No inactive row may be
                        // initialized or claimed as learned.
                        let newly_selected=material&&focused.contains(name)&&row["step"]==0&&row["acquisition"]["updates"]==0&&
                            row["acquisition"]["evidence"].as_array().is_some_and(Vec::is_empty)&&
                            row["acquisition"]["objectives"].as_array().is_some_and(Vec::is_empty);
                        !(acquired||newly_selected)||!["tensor","first","second"].iter().all(|key|row[*key]["nativeSpans"].as_array().is_some())
                    })){
                return Err("E_PERMISSION: omitted Geometry roles require exact complete previously acquired private bank".into());
            }
            // These are retained rows, not executable stage dependencies.
            // Parameters::open preserves signed descriptors and per-slot
            // moments; stage gradients cannot address them.
            needed.extend(omitted.iter().cloned());
        }
        let mut routed_graphs=BTreeMap::<String,Value>::new();let mut route_reports=serde_json::Map::new();
        if let Some(routes)=recipe.get("specialistTrainingRoutes"){
            if focused.is_empty()||storage.is_none()||transfer.is_some(){
                return Err("E_PERMISSION: sparse specialist acquisition requires an exact retained focused checkpoint".into());
            }
            let routes=routes.as_object().ok_or("E_TYPE: exact specialist teaching routes")?;
            let mut declared=BTreeSet::new();
            for stage in stages{
                let name=field(stage,"graph")?;let graph=graphs.get(name).ok_or("E_MODEL: specialist graph")?;
                if graph["nodes"].as_array().ok_or("E_MODEL: specialist graph nodes")?.iter().any(|row|row["attrs"].get("optionalSpecialist").is_some()){
                    declared.insert(name);
                }
            }
            if declared!=routes.keys().map(String::as_str).collect::<BTreeSet<_>>(){
                return Err("E_MODEL: exact route for every optional specialist teaching graph".into());
            }
            for (name,selection) in routes{
                let graph=graphs.get(name).ok_or("E_MODEL: specialist teaching graph is not owned")?;
                let (routed,report)=crate::owned_inference::route_specialists(graph,selection,b,c)?;
                routed_graphs.insert(name.clone(),routed);route_reports.insert(name.clone(),report);
            }
        }
        let mut parameters=BTreeMap::new();
        if let Some(spec)=transfer{
            if storage.is_none()||batch.is_none()||!focused.is_empty()||
                !stages.iter().any(|s|s["graph"]==spec["graph"]){
                return Err("E_PERMISSION: private whole migration with exact teaching graph required".into())
            }
            b.reserve(8192)?;
        }
        let defer_inactive_optimizer=(recipe.get("specialistTrainingRoutes").is_some()||retained_bank.is_some())&&!focused.is_empty()&&!parameter_checkpoint.is_null();
        let mut disk=if let Some(store)=storage{Some(streamed::Parameters::open(store,transfer,&needed,&trainable,updates,defer_inactive_optimizer,declarations,parameter_checkpoint,&recipe["seed"],source,parse,b,c)?)}else{None};
        if disk.is_none(){for name in &needed{
            let descriptor=declarations.get(name).ok_or("E_INCOMPLETE: actual selected parameter descriptor")?;
            b.charge(1,c)?;let shape=integers(&descriptor["shape"])?;let n=extent(&shape)?;
            let active=trainable.contains(name);b.reserve(bytes(n,if active{20}else{4})?.checked_add(2048).ok_or("E_LIMIT: parameters and optimizer residency")?)?;
            let saved=if active{parameter_checkpoint["parameters"].get(name)}else{None};
            let tensor=if let Some(saved)=saved{if saved["tensor"]["nativeSpans"].is_array(){storage.ok_or("E_PERMISSION: actual private acquisition span capability required")?.load_f32(&saved["tensor"],b,c)?}else{parse(&saved["tensor"],&Value::Null)?}}
                else if !parameter_checkpoint.is_null()&&active{return Err("E_INTEGRITY: acquisition checkpoint omitted an owned parameter".into());}
                else if descriptor["chunks"].is_array(){source.load(name,descriptor,b,c)?}
                else if active{initialize(name,descriptor,&recipe["seed"],b,c)?}
                else{return Err("E_INCOMPLETE: an unacquired parameter cannot be frozen as competence".into());};
            if tensor.shape!=shape{return Err("E_INTEGRITY: actual acquired parameter topology".into());}
            let(first,second,step)=if active{if let Some(saved)=saved{
                    let load=|record:&Value,b:&mut Budget|if record["nativeSpans"].is_array(){storage.ok_or("E_PERMISSION: actual private optimizer span capability required")?.load_f64(record,&shape,b,c)}else{slot(record,&shape)};
                    let first=load(&saved["first"],b)?;let second=load(&saved["second"],b)?;
                    if second.iter().any(|value|*value<0.0){return Err("E_INTEGRITY: nonnegative actual Adam second moments".into());}
                    (first,second,saved["step"].as_u64().ok_or("E_INTEGRITY: optimizer step")?)}else{(vec![0.0;n],vec![0.0;n],0)}}else{(Vec::new(),Vec::new(),0)};
            let empty=json!({"updates":0,"evidence":[],"objectives":[]});
            let a=saved.map(|row|&row["acquisition"]).or_else(||descriptor.get("acquisition")).unwrap_or(&empty);
            if a["updates"].as_u64().is_none()||!a["evidence"].is_array()||!a["objectives"].is_array(){return Err("E_INTEGRITY: actual parameter acquisition lineage".into());}
            let amount=crate::native_program::value_bytes(a,b.max_bytes,0)?;
            b.reserve(amount)?;b.charge(amount,c)?;
            let acquisition=a.clone();
            parameters.insert(name.clone(),Parameter{tensor,first,second,step,acquisition});
        }}
        if !parameter_checkpoint.is_null()&&parameter_checkpoint["parameters"].as_object().is_none_or(|rows|rows.len()!=trainable.len()){
            return Err("E_INTEGRITY: exact continued parameter identity set".into());
        }
        let optimizer=&program["policy"]["optimizer"];
        if optimizer["kind"]!="adamw"{return Err("E_CAPABILITY: actual native optimizer policy".into());}
        let rate=number(optimizer,"learningRate",1e-4)?;let decay=number(optimizer,"weightDecay",0.0)?;
        let beta1=number(optimizer,"beta1",0.9)?;let beta2=number(optimizer,"beta2",0.999)?;
        let epsilon=number(optimizer,"epsilon",1e-8)?;let clipping=number(optimizer,"gradientClip",1.0)?;
        if rate<=0.0||decay<0.0||rate*decay>=1.0||!(0.0..1.0).contains(&beta1)||!(0.0..1.0).contains(&beta2)||epsilon<=0.0||clipping<=0.0{
            return Err("E_MODEL: finite stable native AdamW policy".into());
        }
        let mut stage_names=BTreeSet::new();let mut stage_corpora=BTreeMap::new();let mut schedule=Vec::new();let mut total_weight=0u64;let mut cursors=BTreeMap::<String,u64>::new();
        for stage in stages{
            let name=field(stage,"name")?;if !stage_names.insert(name){return Err("E_MODEL: unique owned acquisition stages".into());}
            let entry=field(stage,"graph")?;
            let graph=routed_graphs.get(entry).or_else(||graphs.get(entry)).ok_or("E_MODEL: stage graph is not owned by this acquisition export")?;
            if stage["inputs"].as_object().is_none_or(|inputs|graph["inputs"].as_object().is_none_or(|actual|inputs.keys().collect::<BTreeSet<_>>()!=actual.keys().collect::<BTreeSet<_>>())){
                return Err("E_MODEL: acquisition stage binds every native graph input exactly once".into());
            }
            let objective=stage["objectives"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: nonempty actual acquisition objectives")?;
            if objective.iter().any(|row|row["output"].as_str().is_none_or(|name|graph["outputs"].get(name).is_none())){return Err("E_MODEL: objective must name an actual owned graph output".into());}
            b.reserve(bytes(samples.len(),8)?.checked_add(1024).ok_or("E_LIMIT: sampler state")?)?;
            let rows=samples.iter().enumerate().filter(|(_,sample)|sample["stage"]==name).map(|(i,_)|i).collect::<Vec<_>>();
            let sample_count=if let Some(bank)=batch{
                stage_corpora.insert(name,field(stage,"corpus")?);
                *bank.counts.get(name).filter(|n|**n>0).ok_or("E_EVIDENCE: actual immutable corpus stage extent")?
            }else{rows.len()as u64};
            if sample_count==0{return Err("E_EVIDENCE: a declared acquisition stage has no actual authorized sample".into());}
            let weight=count(stage,"weight")?;total_weight=total_weight.checked_add(weight).ok_or("E_LIMIT: stage schedule")?;
            cursors.insert(name.to_owned(),if checkpoint.is_null(){0}else{checkpoint["cursors"][name].as_u64().ok_or("E_INTEGRITY: actual stage sample cursor")?});
            schedule.push((total_weight,stage,graph,rows,sample_count));
        }
        if samples.iter().any(|sample|sample["stage"].as_str().is_none_or(|name|!stage_names.contains(name))||sample["evidence"].as_array().is_none_or(|items|items.is_empty()||items.iter().any(|item|item.as_str().is_none()))){
            return Err("E_EVIDENCE: every numerical sample must retain its admitted actual evidence and owned stage".into());
        }
        if let Some(bank)=batch{
            if bank.counts.keys().map(String::as_str).collect::<BTreeSet<_>>()!=stage_names||bank.rows.iter().any(|((stage,index),sample)|
                bank.counts.get(stage).is_none_or(|count|index>=count)
                ||stage_corpora.get(stage.as_str()).is_none_or(|corpus|sample["corpus"].as_str()!=Some(*corpus))
                ||sample["partition"]!="construction"||sample.get("stage").is_some()||sample["ordinal"]!=*index
                ||sample["evidence"].as_array().is_none_or(|items|items.is_empty()||items.iter().any(|item|item.as_str().is_none()))){
                return Err("E_INTEGRITY: actual bounded corpus window disagrees with its stable bank or observed sample identities".into());
            }
        }
        let actual=samples.iter().chain(batch.into_iter().flat_map(|bank|bank.rows.values().map(Arc::as_ref)));
        let last_memory=actual.map(|sample|crate::native_program::value_bytes(&sample["evidence"],b.max_bytes,0)).collect::<Result<Vec<_>>>()?.into_iter().max().unwrap_or(0);
        b.reserve(last_memory.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained actual acquisition observation")?)?;
        let mut experiment=Value::Null;let mut response_loss=0.0f64;let mut matched=0u64;
        let investigate=paired.is_some()&&batch.is_some()&&storage.is_some()&&recipe["refinementFocus"]!=crate::owned_artwork_corpus::replay::FOCUS;
        if investigate{b.reserve(8192)?;}
        // The schedule selects actual computational components, not every
        // tensor stored in the shared catalog. Compute the unique incidence
        // roster per stage before executing it; dormant siblings retain
        // their exact parameter values and optimizer clocks.
        let mut stage_update_rosters=BTreeMap::<String,BTreeSet<String>>::new();
        let mut capacity=Value::Null;
        if !route_reports.is_empty()||crate::native_acceleration::training_mode(&program["policy"]["trainingAcceleration"])||stages.iter().any(|stage|stage.get("frozenParameters").is_some()){
            let mut counts=BTreeMap::<String,u64>::new();
            for (key,descriptor) in declarations{
                b.charge(1,c)?;
                let n=extent(&integers(&descriptor["shape"])?)? as u64;
                b.reserve(key.len()as u64+128)?;
                counts.insert(key.clone(),n);
            }
            let sum=|keys:&BTreeSet<String>|->Result<u64>{
                keys.iter().try_fold(0u64,|total,key|total.checked_add(*counts.get(key).ok_or("E_MODEL: admitted specialist identity")?).ok_or_else(||"E_LIMIT: specialist capacity extent".into()))
            };
            let total=counts.values().try_fold(0u64,|a,n|a.checked_add(*n).ok_or("E_LIMIT: total specialist capacity"))?;
            let trainable_elements=sum(&trainable)?;let selected_elements=sum(updates)?;
            let mut stages_capacity=serde_json::Map::new();
            for (_,stage,graph,_,_) in &schedule{
                let name=field(stage,"name")?;
                let mut incident=BTreeSet::new();
                let objective_edges=if transfer.is_none(){Some(objective_ancestors(graph,stage,b,c)?)}else{None};
                for (local,descriptor) in graph["parameters"].as_object().ok_or("E_MODEL: actual specialist graph parameters")?{
                    if objective_edges.as_ref().is_some_and(|edges|!edges.contains(local.as_str())){continue;}
                    let key=field(descriptor,"acquisitionKey")?;
                    if incident.insert(key.to_owned()){b.reserve(key.len()as u64+96)?;}
                    b.charge(1,c)?;
                }
                let active=sum(&incident)?;
                let mut selected=incident.intersection(updates).cloned().collect::<BTreeSet<_>>();
                if let Some(frozen)=stage.get("frozenParameters"){
                    let mut unique=BTreeSet::new();
                    for key in frozen.as_array().ok_or("E_MODEL: actual stage frozen parameter roster")?{
                        let key=key.as_str().filter(|name|trainable.contains(*name)).ok_or("E_MODEL: frozen stage parameter identity")?;
                        if !unique.insert(key){return Err("E_MODEL: duplicate frozen stage parameter".into());}
                        // The weight may still be an essential forward or
                        // reverse operand. Only its own optimizer update is
                        // omitted, preserving the learned latent coordinate.
                        selected.remove(key);
                    }
                }
                let frozen=!focused.is_empty()&&if let Some(graphs)=recipe.get("refinementGraphs"){
                    !graphs.as_array().is_some_and(|rows|rows.contains(&stage["graph"]))
                }else{stage["corpus"]!=recipe["refinementFocus"]&&
                    !recipe["refinementGroup"].as_array().is_some_and(|group|group.contains(&stage["corpus"]))};
                let selected=if frozen{BTreeSet::new()}else{selected};
                for key in &selected{b.reserve(key.len()as u64+96)?;}
                let elements=sum(&selected)?;
                stage_update_rosters.insert(name.to_owned(),selected);
                stages_capacity.insert(name.to_owned(),json!({"activeElements":active,"trainableElements":elements,
                    "dormantElements":total.checked_sub(active).ok_or("E_MODEL: active specialist outside capacity")?}));
            }
            if !route_reports.is_empty()&&stage_update_rosters.values().flat_map(|keys|keys.iter()).collect::<BTreeSet<_>>()!=focused.iter().collect::<BTreeSet<_>>(){
                return Err("E_MODEL: sparse specialist route disconnected an actual selected gradient path".into());
            }
            // Parameter capacity is distinct from live allocator accounting
            // and is not evidence that the bank is learned or professional.
            capacity=json!({"schema":"asterion.specialist-capacity/1","declaredElements":total,
                "declaredTrainableElements":trainable_elements,"selectedTrainableElements":selected_elements,"stages":stages_capacity,
                "masterF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: logical master byte extent")?,
                "optimizerF64Bytes":trainable_elements.checked_mul(16).ok_or("E_LIMIT: logical optimizer extent")?,
                "selectedOptimizerF64Bytes":selected_elements.checked_mul(16).ok_or("E_LIMIT: selected logical optimizer extent")?,
                "learnedCompetenceEstablished":false});
            if !route_reports.is_empty(){capacity["actualTeachingRoutes"]=Value::Object(route_reports);}
        }
        let mut last=Value::Null;let mut changed=BTreeSet::new();let mut lineage=LineageBatch::default();
        let mut optimizer_element_steps=0u64;let mut optimizer_tensor_steps=0u64;let mut optimizer_steps_executed=0u64;
        let mut teaching=cadence::SliceCadence::default();
        let observe_teaching=crate::native_acceleration::teaching_observation(&program["policy"]["trainingAcceleration"]);
        let observe_cost=crate::native_acceleration::matched_teaching(&program["policy"]["trainingAcceleration"]);
        for step in start..end{
            let cost_started=observe_cost.then(||(b.work,std::time::Instant::now()));
            b.charge(1,c)?;let at=step%total_weight;let(_,stage,graph,rows,count)=schedule.iter().find(|(limit,_,_,_,_)|at<*limit).ok_or("E_INVARIANT: native acquisition schedule")?;
            let name=field(stage,"name")?;let cursor=*cursors.get(name).ok_or("E_INVARIANT: stage cursor")?;let ordinal=cursor%*count;
            let sample=if let Some(bank)=batch{bank.rows.get(&(name.to_owned(),ordinal)).map(Arc::as_ref).ok_or("E_PENDING: the exact next immutable corpus sample is not admitted in this bounded window")?}
                else{&samples[rows[usize::try_from(ordinal)?]]};
            let resized=crate::owned_decode::creator_windows::training_graph(graph,stage,sample,b,c)?;
            let graph=resized.as_ref().unwrap_or(graph);
            // Actual context-less native originals are valid base imagery,
            // but they do not teach the optional semantic residual. Removing
            // its exact suffix also avoids Adam decay/momentum on zero labels.
            use crate::owned_artwork_corpus::stochastic_detail as detail;
            let highband_absent=graph["inputs"].get(detail::STATE).is_some()&&!detail::visible_source(sample)?;
            let semantic_absent=!highband_absent&&graph["inputs"].get(detail::SEMANTIC_SUPPORT).is_some()&&detail::source_cells(sample)?==0;
            let pruned=if highband_absent{Some(detail::without_highband(graph,stage)?)}else if semantic_absent{
                Some((detail::base_detail_graph(graph)?,detail::base_detail_stage(stage)?))}else{None};
            let (graph,stage)=pruned.as_ref().map(|(g,s)|(g,s)).unwrap_or((graph,stage));
            let frozen=!focused.is_empty()&&if let Some(graphs)=recipe.get("refinementGraphs"){
                !graphs.as_array().is_some_and(|rows|rows.contains(&stage["graph"]))
            }else{stage["corpus"]!=recipe["refinementFocus"]&&
                !recipe["refinementGroup"].as_array().is_some_and(|group|group.contains(&stage["corpus"]))};
            let none=BTreeSet::new();
            let active=if frozen{&none}else{stage_update_rosters.get(name).unwrap_or(updates)};
            let filtered=if highband_absent{Some(active.iter().filter(|key|!detail::highband_slot(key)).cloned().collect::<BTreeSet<_>>())}
                else if semantic_absent{Some(active.iter().filter(|key|!detail::semantic_slot(key)).cloned().collect::<BTreeSet<_>>())}else{None};
            if (highband_absent||semantic_absent)&&((!active.is_empty()&&filtered.as_ref().is_some_and(BTreeSet::is_empty))||
                stage["objectives"].as_array().is_some_and(Vec::is_empty)){
                // A real consumed original, not a completed appearance
                // lesson. No forward, backward, decay, moment update or
                // acquired-root assertion for unsupported RGB or context.
                last=json!({"step":step+1,"stage":name,"sample":ordinal,"evidence":sample["evidence"],
                    "optimizerSkipped":true,"semanticDetailTeachingDeferred":semantic_absent,"highbandTeachingDeferred":highband_absent,
                    "loss":Value::Null,"gradientNorm":0.0,
                    "objective":hash_value("native-acquisition-objectives",&objective_identity(stage,transfer),b,c)?});
                cursors.insert(name.to_owned(),cursor.checked_add(1).ok_or("E_LIMIT: acquisition evidence cursor")?);continue;
            }
            let active=filtered.as_ref().unwrap_or(active);
            if let Some(disk)=disk.as_mut(){
                let mut policy=[rate,decay,beta1,beta2,epsilon,clipping];
                let mut consulted=None;
                let mut attenuate=None;
                if investigate&&experiment.is_null()&&!active.is_empty(){
                    // A second already admitted role sharing updated parameters
                    // is a guard against interference. Never widen the window.
                    let mut guard=None;
                    if let Some(bank)=batch{
                        for ((role,i),row) in &bank.rows{
                            b.charge(1,c)?;
                            // A cross-role decision changes every active tensor.
                            // The parameter-level lineage contract allows only
                            // roots assigned to its own teaching objective.
                            if role==name||row["evidence"]!=sample["evidence"]{continue}
                            let Some((_,s,g,_,_))=schedule.iter().find(|(_,s,_,_,_)|s["name"].as_str()==Some(role.as_str()))else{continue};
                            if g["parameters"].as_object().is_some_and(|map|map.values().any(|d|
                                d["acquisitionKey"].as_str().is_some_and(|key|active.contains(key)&&
                                graph["parameters"].as_object().is_some_and(|current|current.values().any(|v|v["acquisitionKey"]==key))))){
                                guard=Some((*g,*s,row.as_ref(),*i));break
                            }
                        }
                    }
                    let (factor,receipt)=disk.investigate(graph,stage,sample,step,ordinal,active,declarations,
                        source,parse,policy,guard,
                        (paired==Some("component-step/1")).then_some(start/call_steps),b,c)?;
                    consulted=guard.map(|(_,_,row,_)|&row["evidence"]);
                    policy[0]*=factor;
                    experiment=receipt;
                    if experiment["component"]["selected"]==true{
                        attenuate=Some(field(&experiment["component"],"parameter")?);
                    }
                }
                let mut updated=BTreeSet::new();
                last=disk.step(graph,stage,sample,step,ordinal,active,declarations,source,parse,policy,attenuate,&mut updated,&mut lineage,b,c)?;
                if let Some(value)=last.get("responseLoss"){
                    response_loss+=value.as_f64().ok_or("E_NUMERIC: matched activation loss")?;
                    matched+=1;
                }
                if let Some(roots)=consulted{
                    for name in &updated{
                        let delta=lineage.rows.get_mut(name).ok_or("E_INVARIANT: experiment lineage")?;
                        for root in roots.as_array().ok_or("E_EVIDENCE: construction guard roots")?{
                            let cost=add_lineage(&mut delta.roots,root.as_str().ok_or("E_EVIDENCE: guard identity")?,b,c)?;
                            delta.held=delta.held.checked_add(cost).ok_or("E_LIMIT: guard evidence")?;
                            lineage.held=lineage.held.checked_add(cost).ok_or("E_LIMIT: guard lineage")?;
                        }
                    }
                }
                if !updated.is_empty(){
                    optimizer_steps_executed=optimizer_steps_executed.checked_add(1).ok_or("E_LIMIT: actual optimizer step count")?;
                    optimizer_tensor_steps=optimizer_tensor_steps.checked_add(updated.len()as u64).ok_or("E_LIMIT: actual optimizer tensor steps")?;
                    for key in &updated{
                        let n=extent(&integers(&declarations[key]["shape"])?)? as u64;
                        optimizer_element_steps=optimizer_element_steps.checked_add(n).ok_or("E_LIMIT: actual optimizer element steps")?;
                    }
                }
                if observe_teaching{teaching.observe(stage,&last,!updated.is_empty(),b,c)?;}
                if let Some((before,clock))=cost_started{teaching.cost(step+1,b.work.saturating_sub(before),clock.elapsed().as_nanos().min(9_007_199_254_740_991)as u64,b,c)?;}
                changed.extend(updated);
                cursors.insert(name.to_owned(),cursor.checked_add(1).ok_or("E_LIMIT: acquisition evidence cursor")?);continue;
            }
            let frame=b.live_bytes;let before=lineage.held;
            let result=(||->Result<Value>{
                let mut data=BTreeMap::new();for(input,location)in stage["inputs"].as_object().ok_or("E_MODEL: stage input bindings")?{
                    let pointer=location.as_str().ok_or("E_MODEL: actual sample input pointer")?;let value=sample["fields"].pointer(pointer).ok_or("E_EVIDENCE: required actual native sample field missing")?;
                    let size=extent(&integers(&graph["inputs"][input]["shape"])?)?;b.reserve(bytes(size,4)?.checked_add(1024).ok_or("E_LIMIT: sample tensor allocation")?)?;
                    let tensor=parse(value,&graph["inputs"][input])?;if integers(&graph["inputs"][input]["shape"])?!=tensor.shape{return Err("E_TYPE: actual sample input shape".into());}data.insert(input.clone(),tensor);
                }
                let mut tape=tape(graph,&data,&parameters,b,c)?;let mut loss=0.0;
                for objective_spec in stage["objectives"].as_array().ok_or("E_MODEL: stage objectives")?{
                    let edge=graph["outputs"][field(objective_spec,"output")?].as_str().ok_or("E_MODEL: objective output edge")?;
                    let prediction=tape.values.get(edge).ok_or("E_MODEL: actual predicted output")?;
                    let target=sample["fields"].pointer(field(objective_spec,"target")?).ok_or("E_EVIDENCE: actual objective target absent")?;
                    let raw_validity=objective_spec["validity"].as_str().map(|pointer|sample["fields"].pointer(pointer).ok_or("E_EVIDENCE: validity evidence absent")).transpose()?;
                    validate_image_protection_evidence(&prediction.shape,target,raw_validity,objective_spec)?;
                    b.reserve(bytes(prediction.values.len(),8)?.checked_add(4096).ok_or("E_LIMIT: targets and validity residency")?)?;
                    let conversion=if matches!(objective_spec["kind"].as_str(),Some("cross_entropy"|"ctc"))&&!matches!(target["dtype"].as_str(),None|Some("float32"|"f32"|"<f4"|"f32le")){json!({"conversion":{"to":"f32","from":["int8","int16","int32","int64","uint8","uint16","uint32","uint64"],"rounding":"exact","purpose":"lossless-integer-index"}})}else{Value::Null};
                    let target=parse(target,&conversion)?;
                    let validity=raw_validity.map(|value|parse(value,&Value::Null)).transpose()?;
                    let(value,gradient)=objective(prediction,&target,validity.as_ref(),objective_spec,b,c)?;loss+=value;add_gradient(&mut tape,edge,gradient,b)?;
                }
                if !loss.is_finite(){return Err("E_NUMERIC: actual combined acquisition loss".into());}
                if frozen{
                    let digest=hash_value("native-acquisition-objectives",&json!({"graph":stage["graph"],"objectives":stage["objectives"]}),b,c)?;
                    return Ok(json!({"step":step+1,"stage":name,"sample":ordinal,"evidence":sample["evidence"],"loss":loss,
                        "gradientNorm":0.0,"objective":digest,"optimizerSkipped":true}))
                }
                reverse(graph,&mut tape,b,c)?;
                let mut gradients=BTreeMap::<String,Vec<f64>>::new();
                for(local,descriptor)in graph["parameters"].as_object().ok_or("E_MODEL: graph parameter map")?{
                    let name=field(descriptor,"acquisitionKey")?;if !active.contains(name){continue;}
                    if let Some(gradient)=tape.gradients.remove(local){
                        if let Some(existing)=gradients.get_mut(name){for(a,z)in existing.iter_mut().zip(gradient){*a+=z;}}
                        else{gradients.insert(name.to_owned(),gradient);}
                    }
                }
                if gradients.is_empty(){return Err("E_EVIDENCE: objective has no differentiable path to a selected owned parameter".into());}
                let norm=libm::sqrt(gradients.values().flat_map(|values|values.iter()).map(|x|x*x).sum::<f64>());
                if !norm.is_finite(){return Err("E_NUMERIC: finite observed gradient norm required".into());}
                let scale=(clipping/(norm+1e-6)).min(1.0);let objective_digest=hash_value("native-acquisition-objectives",&json!({"graph":stage["graph"],"objectives":stage["objectives"]}),b,c)?;
                optimizer_steps_executed=optimizer_steps_executed.checked_add(1).ok_or("E_LIMIT: actual optimizer step count")?;
                optimizer_tensor_steps=optimizer_tensor_steps.checked_add(gradients.len()as u64).ok_or("E_LIMIT: actual optimizer tensor steps")?;
                for(name,gradient)in gradients{
                    optimizer_element_steps=optimizer_element_steps.checked_add(gradient.len()as u64).ok_or("E_LIMIT: actual optimizer element steps")?;
                    let parameter=parameters.get_mut(&name).ok_or("E_INVARIANT: selected parameter state")?;
                    parameter.step=parameter.step.checked_add(1).ok_or("E_LIMIT: optimizer step")?;
                    let correction1=1.0-libm::pow(beta1,parameter.step as f64);let correction2=1.0-libm::pow(beta2,parameter.step as f64);
                    let accelerated=crate::native_acceleration::adamw(&mut parameter.tensor.values,&mut parameter.first,&mut parameter.second,&gradient,
                        [rate,decay,beta1,beta2,epsilon,0.0,scale,correction1,correction2],b,c)?;
                    let update_started=std::time::Instant::now();
                    if !accelerated{
                    let sparse=b.acceleration.consume_complete_paged_adjoint()&&crate::native_acceleration::exact_zero_controls([rate,decay,beta1,beta2,epsilon,0.0,scale,correction1,correction2]);
                    let mut simplified=0u64;let decay_multiplier=1.0-rate*decay;
                    for(i,gradient)in gradient.iter().copied().enumerate(){if i%16384==0{b.charge(1,c)?;}
                        if sparse{if let Some(next)=crate::native_acceleration::exact_zero_update(parameter.tensor.values[i],parameter.first[i],parameter.second[i],gradient,decay_multiplier){
                            parameter.tensor.values[i]=next;simplified+=1;continue;
                        }}
                        let gradient=gradient*scale;
                        parameter.first[i]=beta1*parameter.first[i]+(1.0-beta1)*gradient;
                        parameter.second[i]=beta2*parameter.second[i]+(1.0-beta2)*gradient*gradient;
                        let updated=parameter.tensor.values[i]as f64*(1.0-rate*decay)-rate*(parameter.first[i]/correction1)/(libm::sqrt(parameter.second[i]/correction2)+epsilon);
                        let value=updated as f32;if !value.is_finite(){return Err("E_NUMERIC: actual parameter update is nonfinite".into());}parameter.tensor.values[i]=value;
                    }
                    b.acceleration.record_zero_optimizer_scalars(simplified);
                    b.acceleration.record_reference("adamw","update",update_started.elapsed().as_nanos().min(u64::MAX as u128)as u64,bytes(gradient.len(),32)?);}
                    b.charge(bytes(gradient.len(),32)?,c)?;
                    lineage.record(&name,&mut parameter.acquisition,&sample["evidence"],&objective_digest,b,c)?;
                    changed.insert(name);
                }
                Ok(json!({"step":step+1,"stage":name,"sample":ordinal,"evidence":sample["evidence"],"loss":loss,"gradientNorm":norm,"objective":objective_digest}))
            })();b.live_bytes=frame;last=result?;
            if observe_teaching{teaching.observe(stage,&last,!frozen&&!active.is_empty(),b,c)?;}
            if let Some((before,clock))=cost_started{teaching.cost(step+1,b.work.saturating_sub(before),clock.elapsed().as_nanos().min(9_007_199_254_740_991)as u64,b,c)?;}
            b.reserve(lineage.held.checked_sub(before).ok_or("E_INVARIANT: retained lineage grew during update")?)?;
            cursors.insert(name.to_owned(),cursor.checked_add(1).ok_or("E_LIMIT: acquisition evidence cursor")?);
        }
        // A terminal checkpoint contains previously learned tensors too.
        // Keep the historical cumulative changed roster for compatibility
        // while reporting the actual optimizer writes in this slice.
        let slice_changed=changed.clone();
        let slice_elements=slice_changed.iter().try_fold(0u64,|sum,name|->Result<u64>{
            let shape=integers(&declarations[name]["shape"])?;
            sum.checked_add(extent(&shape)? as u64).ok_or_else(||"E_LIMIT: actual slice updated parameters".into())
        })?;
        let complete=end==steps;
        let exact_optional_semantic=schedule.iter().any(|(_,stage,graph,_,_)|stage["graph"]=="codec"&&
            graph["inputs"].get(crate::owned_artwork_corpus::stochastic_detail::SEMANTIC_SUPPORT).is_some()&&
            crate::owned_artwork_corpus::stochastic_detail::base_detail_graph(graph).is_ok());
        if complete&&trainable.iter().any(|name|!(exact_optional_semantic&&crate::owned_artwork_corpus::stochastic_detail::semantic_slot(name))&&
            if let Some(disk)=disk.as_ref(){disk.step_count(name)==0}else{parameters[name].step==0}){return Err("E_INCOMPLETE: declared acquisition never updated every required parameter".into());}
        if complete{changed=trainable.iter().filter(|name|if let Some(disk)=disk.as_ref(){disk.step_count(name)>0}else{parameters[*name].step>0}).cloned().collect();}
        let deferred_optimizer_records=disk.as_ref().map(|p|p.deferred_optimizer_records()).unwrap_or(0);
        let mut saved=if let Some(disk)=disk.take(){disk.into_rows()}else{serde_json::Map::new()};
        for (name,row) in &mut saved{lineage.finish(name,&mut row["acquisition"],b,c)?;}
        for(name,mut parameter)in parameters{
            if !trainable.contains(&name){continue;}
            lineage.finish(&name,&mut parameter.acquisition,b,c)?;
            let tensor=tensor_record(&parameter.tensor,b,c)?;
            let first=slot_record(&parameter.first,&parameter.tensor.shape,b,c)?;
            let second=slot_record(&parameter.second,&parameter.tensor.shape,b,c)?;
            b.reserve(4096)?;
            let mut row=json!({"step":parameter.step});row["acquisition"]=parameter.acquisition;row["tensor"]=tensor;row["first"]=first;row["second"]=second;
            saved.insert(name,row);
        }
        if retained_bank.is_some()&&trainable.iter().filter(|name|!focused.contains(*name)).any(|name|
            saved.get(name)!=parameter_checkpoint["parameters"].get(name)){
            return Err("E_INTEGRITY: inactive retained Geometry tensor or Adam history changed".into());
        }
        if lineage.held!=0||!lineage.rows.is_empty(){return Err("E_INVARIANT: unclaimed checkpoint lineage delta".into());}
        let mut checkpoint=json!({"schema":"asterion.native-acquisition-checkpoint/1","sourceRevision":inputs["revision"],"program":program_digest,
            "recipe":recipe_digest,"samples":sample_digest,"step":end,"cursors":cursors,
            "numericalPolicy":{"reference":"native-f32-edges-f64-adjoints-adamw-v1","acceleration":program.get("accelerationPolicy").or_else(||program["policy"].get("acceleration"))}});
        checkpoint["parameters"]=Value::Object(saved);
        let mut output=json!({"sourceRevision":inputs["revision"],"canonicalWrite":false,"acquisitionPerformed":end>start,"complete":complete,
            "changedParameters":changed,"last":last,"accepted":false,"qualityVerified":false,"sealedTruthConsumed":false,
            "actualOptimizerUpdates":{"schema":"asterion.optimizer-slice-observation/1","updatedParameters":slice_changed,
                "updatedDistinctParameterElements":slice_elements,"optimizerActuallyUpdated":!slice_changed.is_empty(),
                "optimizerStepsExecuted":optimizer_steps_executed,"optimizerTensorSteps":optimizer_tensor_steps,
                "optimizerElementSteps":optimizer_element_steps,"countsParticipatingElementsNotBitwiseChanged":true,
                "scheduledEvidenceSteps":end-start,"previouslyLearnedParametersNotCounted":true,
                "competenceVerified":false},
            "work":b.work,"peakBytes":b.peak_bytes,"dispatch":b.acceleration.receipt(),
            "residency":if storage.is_some(){"immutable-spill-paged-primitives-f64-adjoint-streamed-adamw-v2"}else{"bounded-in-memory-reference"}});
        if retained_bank.is_some(){
            output["retainedBankObservation"]=json!({"schema":"asterion.retained-bank-execution-observation/1",
                "inactiveTensorAndOptimizerRowsUnchanged":true,
                "omittedTeacherParameterRows":omitted,
                "selectedTrainableParameters":focused,
                "actualActiveStages":stages.iter().map(|stage|stage["graph"].clone()).collect::<Vec<_>>(),
                "allRetainedRowsReacquired":false,"independentQualityVerified":false});
        }
        if deferred_optimizer_records>0{
            output["inactiveOptimizerVerification"]=json!({"retainedExactSignedDescriptors":true,
                "numericalRecordsDeferredUntilActualUse":deferred_optimizer_records,
                "activeOptimizerRecordsVerified":true,"inactiveOptimizerBytesUpdated":false,
                "allRetainedNumericalBytesReverifiedThisSlice":false});
        }
        if observe_teaching{output["stageTeachingObservations"]=teaching.receipt();output["stepTeachingObservations"]=teaching.evidence_receipt();}
        if !capacity.is_null(){
            capacity["measuredNumericalPeakBytes"]=json!(b.peak_bytes);
            capacity["residentParameterElementsKnown"]=json!(false);
            output["specialistCapacity"]=capacity;
        }
        output["checkpoint"]=checkpoint;
        if let Some(spec)=transfer{
            if !response_loss.is_finite(){return Err("E_NUMERIC: activation transfer total".into())}
            output["responseTransfer"]=json!({"schema":"asterion.activation-replay/1","graph":spec["graph"],
                "component":spec["id"],"operator":spec["matchResponse"],"observations":matched,
                "sumWeightedLoss":response_loss,"preservationEstablished":false});
        }
        if investigate{
            output["optimizerObservation"]=if experiment.is_null(){json!({"outcome":"no-active-stage","independentQualification":false})}else{experiment};
        }
        if let Some(slice)=slice{output["admittedSlice"]=slice.receipt().clone();slice.verify_result(&output)?;}
        if let Some(storage)=storage{storage.observed_result(&output,b,c)?;}Ok(output)
    })();b.live_bytes=baseline;outcome
}

#[cfg(test)]
pub(crate) mod tests{
    use super::*;
    #[test]
    fn exact_lineage_batch_mixes_legacy_roots_and_isolates_updated_parameters(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let mut a=json!({"updates":7,"evidence":["z","c","z"],"objectives":["legacy"],"preserve":"authority"});
        let mut other=json!({"updates":2,"evidence":["untouched"],"objectives":["legacy"]});
        let mut lineage=LineageBatch::default();
        for row in [&a,&other]{b.reserve(crate::native_program::value_bytes(row,b.max_bytes,0).unwrap()).unwrap();}
        lineage.record("weight",&mut a,&json!(["c","a","a"]),"fresh",&mut b,&c).unwrap();
        let held=lineage.held;
        lineage.record("weight",&mut a,&json!(["c","a"]),"fresh",&mut b,&c).unwrap();
        assert_eq!(held,lineage.held);
        lineage.record("bias",&mut other,&json!(["touch","untouched"]),"fresh",&mut b,&c).unwrap();
        assert_eq!(a["evidence"],json!(["z","c","z"]));
        lineage.finish("weight",&mut a,&mut b,&c).unwrap();
        lineage.finish("bias",&mut other,&mut b,&c).unwrap();
        assert_eq!(a,json!({"updates":9,"evidence":["a","c","z"],"objectives":["fresh","legacy"],"preserve":"authority"}));
        assert_eq!(other,json!({"updates":3,"evidence":["touch","untouched"],"objectives":["fresh","legacy"]}));
        assert_eq!(lineage.held,0);
        assert!(lineage.rows.is_empty());
    }
    pub(crate) struct Parents;
    impl ParameterSource for Parents{
        fn load(&self,name:&str,descriptor:&Value,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
            b.charge(4,c)?;Tensor::new(integers(&descriptor["shape"])?,vec![if name=="weight"{0.25}else{0.1}])
        }
    }
    pub(crate) fn parse(value:&Value,_:&Value)->Result<Tensor>{
        let shape=integers(&value["shape"])?;
        let values=if let Some(values)=value["values"].as_array(){values.iter().map(|value|value.as_f64().map(|v|v as f32).ok_or_else(||"E_TYPE: fixture scalar".into())).collect::<Result<Vec<_>>>()?}
            else{let raw=value["bytes"]["nativeBytes"].as_array().ok_or("E_TYPE: fixture actual bytes")?;
                raw.chunks_exact(4).map(|word|{let bytes=word.iter().map(|value|u8::try_from(value.as_u64().ok_or("E_TYPE: actual octet")?).map_err(Into::into)).collect::<Result<Vec<_>>>()?;
                    Ok(f32::from_le_bytes(bytes.try_into().map_err(|_|"E_TYPE: fixture word")?))}).collect::<Result<Vec<_>>>()?};
        Tensor::new(shape,values)
    }
    pub(crate) fn acquisition_fixture(slice:u64)->(Value,BTreeMap<String,Value>,Value){
        let mut parameters=json!({"weight":{"dtype":"<f4","shape":[1,1],"bytes":4,"chunks":[]},"bias":{"dtype":"<f4","shape":[1],"bytes":4,"chunks":[]}});
        for (name,value) in parameters.as_object_mut().unwrap().iter_mut(){value["sha256"]=json!(format!("{:x}",Sha256::digest(if name=="weight"{0.25f32}else{0.1f32}.to_le_bytes())));value["acquisition"]=json!({"updates":2,"evidence":["actual-parent"],"objectives":["prior-owned-objective"]});}
        let program=json!({"schema":"asterion.native-acquisition/1","origin":"asterion-developed","parameters":parameters,
            "policy":{"maximumStepsPerCall":4,"optimizer":{"kind":"adamw","learningRate":0.01,"weightDecay":0.01,"beta1":0.9,"beta2":0.999,"epsilon":1e-8,"gradientClip":1.0}}});
        let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"input":{"shape":[1,1],"dtype":"f32le"}},
            "parameters":{"weight":{"shape":[1,1],"acquisitionKey":"weight"},"bias":{"shape":[1],"acquisitionKey":"bias"}},
            "nodes":[{"id":"output","op":"linear","inputs":["input","weight","bias"],"shape":[1,1],"attrs":{}}],"outputs":{"value":"output"}});
        let recipe=json!({"steps":4,"stepsPerCheckpoint":slice,"seed":[1,2,3],"trainable":["weight","bias"],"stages":[{
            "name":"actual-fit","corpus":"actual-corpus","weight":1,"graph":"graph","inputs":{"input":"/input"},
            "objectives":[{"kind":"mse","output":"value","target":"/target","weight":1.0}]}]});
        let input=json!({"revision":"pinned-parent","recipe":recipe,"samples":[{"stage":"actual-fit","evidence":["actual-sample-digest"],
            "fields":{"input":{"shape":[1,1],"dtype":"f32le","values":[2.0]},"target":{"shape":[1,1],"dtype":"f32le","values":[1.5]}}}],"checkpoint":null});
        (program,BTreeMap::from([("graph".to_owned(),graph)]),input)
    }
    #[test]
    fn cross_entropy_requires_actual_nonignored_labels(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let p=Tensor::new(vec![1,2],vec![1.0,2.0]).unwrap();let target=Tensor::new(vec![1],vec![-100.0]).unwrap();
        assert!(objective(&p,&target,None,&json!({"kind":"cross_entropy","class_axis":1,"ignore_index":-100,"weight":1.0}),&mut b,&c).is_err());
    }
    #[test]
    fn spatial_gradient_ignores_padding_and_preserves_oriented_detail(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let p=Tensor::new(vec![1,1,2,3],vec![0.0,2.0,99.0,1.0,3.0,99.0]).unwrap();
        let target=Tensor::new(p.shape.clone(),vec![0.0,1.0,0.0,1.0,2.0,0.0]).unwrap();
        let mask=Tensor::new(p.shape.clone(),vec![1.0,1.0,0.0,1.0,1.0,0.0]).unwrap();
        let attrs=json!({"kind":"spatial_gradient","distance":1,"weight":1.0});
        let(loss,g)=objective(&p,&target,Some(&mask),&attrs,&mut b,&c).unwrap();
        assert_eq!(loss,0.5);assert_eq!(g,vec![-0.5,0.5,0.0,-0.5,0.5,0.0]);
        let mut shifted=p.clone();for i in [0,1,3,4]{shifted.values[i]+=2.0;}
        let(other,_)=objective(&shifted,&target,Some(&mask),&attrs,&mut b,&c).unwrap();assert_eq!(other,loss);
    }
    #[test]
    fn objective_adjoints_follow_actual_reduced_validity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let p=Tensor::new(vec![2],vec![2.0,9.0]).unwrap();let target=Tensor::new(vec![2],vec![1.0,0.0]).unwrap();let mask=Tensor::new(vec![2],vec![1.0,0.0]).unwrap();
        let(loss,gradient)=objective(&p,&target,Some(&mask),&json!({"kind":"mse","weight":2.0}),&mut b,&c).unwrap();
        assert_eq!(loss,2.0);assert_eq!(gradient,vec![4.0,0.0]);
    }
    #[test]
    fn owned_image_protection_uses_exact_batch_local_regions_without_channel_copy()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let prediction=Tensor::new(vec![2,3,1,2],vec![1.0;12])?;
        let original=Tensor::new(vec![2,3,1,2],vec![0.0;12])?;
        let mask=Tensor::new(vec![2,1,1,2],vec![1.0,0.0,0.0,1.0])?;
        let declared=json!({"kind":"l1","validityTopology":"image-protection-nchw","target":"/original","validity":"/protected","weight":1.0});
        let (loss,adjoint)=objective(&prediction,&original,Some(&mask),&declared,&mut b,&cancel)?;
        assert!((loss-1.0).abs()<1e-12);
        for (i,value) in adjoint.iter().enumerate(){
            let expected=if i<6&&i%2==0||i>=6&&i%2==1{1.0/6.0}else{0.0};
            assert!((*value-expected).abs()<1e-12);
        }
        let ordinary=json!({"kind":"l1","weight":1.0});
        assert!(objective(&prediction,&original,Some(&mask),&ordinary,&mut b,&cancel).is_err());
        assert!(objective(&prediction,&original,None,&declared,&mut b,&cancel).is_err());
        assert!(validate_image_protection_evidence(&prediction.shape,&json!({"shape":[2,1,1,2]}),
            Some(&json!({"shape":[2,1,1,2]})),&declared).is_err());
        Ok(())
    }

    #[test]
    fn native_acquisition_continuation_preserves_actual_parameters_moments_and_sampling(){
        let c=AtomicBool::new(false);let(program,graphs,mut input)=acquisition_fixture(2);let original=input.clone();
        let mut b=Budget::new(1<<26,1<<28);let first=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,None).unwrap();
        assert_eq!(first["complete"],false);assert_eq!(first["checkpoint"]["step"],2);assert_eq!(first["accepted"],false);
        assert_eq!(input,original);input["checkpoint"]=first["checkpoint"].clone();
        let mut b=Budget::new(1<<26,1<<28);let continued=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,None).unwrap();
        let(program,graphs,input)=acquisition_fixture(4);let mut b=Budget::new(1<<26,1<<28);let uninterrupted=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,None).unwrap();
        assert_eq!(continued["checkpoint"]["parameters"],uninterrupted["checkpoint"]["parameters"]);
        assert_eq!(continued["checkpoint"]["cursors"],uninterrupted["checkpoint"]["cursors"]);
        assert_eq!(continued["complete"],true);assert_eq!(continued["canonicalWrite"],false);
        assert_eq!(continued["checkpoint"]["parameters"]["weight"]["acquisition"]["updates"],6);
        assert_ne!(parse(&continued["checkpoint"]["parameters"]["weight"]["tensor"],&Value::Null).unwrap().values,vec![0.25]);
    }
    #[test]
    fn new_evidence_warm_successor_keeps_previous_adam_moments_and_clocks(){
        let c=AtomicBool::new(false);let(program,graphs,mut old)=acquisition_fixture(4);
        old["recipe"]["steps"]=json!(4);
        let mut b=Budget::new(1<<26,1<<28);let prior=acquire(&program,&graphs,&old,&Parents,&mut b,&c,&parse,None,None).unwrap();
        assert_eq!(prior["complete"],true);let retained=prior["checkpoint"].clone();
        let mut next=old.clone();next["recipe"]["steps"]=json!(1);next["recipe"]["stepsPerCheckpoint"]=json!(1);
        next["samples"][0]["fields"]["target"]["values"][0]=json!(2.25);next["samples"][0]["evidence"]=json!(["new-observed-artwork"]);
        let mut b=Budget::new(1<<26,1<<28);
        let warm=acquire_seeded(&program,&graphs,&next,&Parents,&mut b,&c,&parse,None,None,Some(&retained),None,None).unwrap();
        let mut b=Budget::new(1<<26,1<<28);let cold=acquire(&program,&graphs,&next,&Parents,&mut b,&c,&parse,None,None).unwrap();
        let previous=&retained["parameters"]["weight"];let continued=&warm["checkpoint"]["parameters"]["weight"];
        assert_eq!(warm["checkpoint"]["step"],1);assert_eq!(continued["step"].as_u64().unwrap(),previous["step"].as_u64().unwrap()+1);
        assert_ne!(continued["first"],cold["checkpoint"]["parameters"]["weight"]["first"]);
        assert_ne!(continued["second"],cold["checkpoint"]["parameters"]["weight"]["second"]);
        assert_ne!(continued["tensor"],cold["checkpoint"]["parameters"]["weight"]["tensor"]);
        assert_eq!(retained,prior["checkpoint"]);
    }
    #[test]
    fn altered_evidence_cannot_resume_and_cancellation_releases_the_admitted_working_set(){
        let c=AtomicBool::new(false);let(program,graphs,mut input)=acquisition_fixture(2);let mut b=Budget::new(1<<26,1<<28);
        let first=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,None).unwrap();input["checkpoint"]=first["checkpoint"].clone();
        input["samples"][0]["fields"]["target"]["values"][0]=json!(9.0);
        assert!(acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,None).is_err());
        let cancelled=AtomicBool::new(true);let mut b=Budget::new(1<<26,1<<28);b.reserve(64).unwrap();
        assert!(acquire(&program,&graphs,&input,&Parents,&mut b,&cancelled,&parse,None,None).unwrap_err().to_string().starts_with("E_CANCELLED"));
        assert_eq!(b.live_bytes,64);
    }
    #[test]
    fn bounded_immutable_corpus_windows_match_full_evidence_and_pin_the_complete_sampler(){
        let c=AtomicBool::new(false);let(program,graphs,mut input)=acquisition_fixture(2);
        let mut samples=Vec::new();for ordinal in 0..3{let mut sample=input["samples"][0].clone();sample["ordinal"]=json!(ordinal);
            sample["fields"]["target"]["values"][0]=json!(1.5+ordinal as f64/4.0);sample["evidence"]=json!([format!("observed-{ordinal}")]);samples.push(sample);}
        input["samples"]=json!([]);
        let identity=json!({"namespace":"fixture-native-owner","revision":"immutable-source-corpus"});let counts=BTreeMap::from([("actual-fit".to_owned(),3)]);
        let observed=|i:usize|{
            let mut row=samples[i].clone();
            row.as_object_mut().unwrap().remove("stage");
            row["corpus"]=json!("actual-corpus");row["partition"]=json!("construction");
            Arc::new(row)
        };
        let first_bank=SampleBatch{identity:identity.clone(),counts:counts.clone(),rows:BTreeMap::from([
            (("actual-fit".into(),0),observed(0)),(("actual-fit".into(),1),observed(1))])};
        let mut b=Budget::new(1<<26,1<<28);let first=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,Some(&first_bank)).unwrap();
        input["checkpoint"]=first["checkpoint"].clone();
        let mut next=SampleBatch{identity,counts,rows:BTreeMap::from([(("actual-fit".into(),2),observed(2)),(("actual-fit".into(),0),observed(0))])};
        let mut b=Budget::new(1<<26,1<<28);let resumed=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,Some(&next)).unwrap();
        let(program,graphs,mut complete)=acquisition_fixture(4);complete["samples"]=json!(samples);
        let mut b=Budget::new(1<<26,1<<28);let full=acquire(&program,&graphs,&complete,&Parents,&mut b,&c,&parse,None,None).unwrap();
        assert_eq!(resumed["checkpoint"]["parameters"],full["checkpoint"]["parameters"]);assert_eq!(resumed["checkpoint"]["cursors"],full["checkpoint"]["cursors"]);
        next.counts.insert("actual-fit".into(),4);let mut b=Budget::new(1<<26,1<<28);
        assert!(acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,Some(&next)).unwrap_err().to_string().starts_with("E_STALE"));
        next.counts.insert("actual-fit".into(),3);next.rows.remove(&("actual-fit".into(),2));let mut b=Budget::new(1<<26,1<<28);
        assert!(acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,None,Some(&next)).unwrap_err().to_string().starts_with("E_PENDING"));
    }
    #[test]
    fn construction_window_resumes_over_twenty_one_exact_original_receipts()->Result<()>{
        const COUNT:u64=21;
        let cancelled=AtomicBool::new(false);
        let (program,graphs,mut input)=acquisition_fixture(4);
        input["recipe"]["steps"]=json!(COUNT);
        let rows=(0..COUNT).map(|ordinal|->Result<_>{
            let label=format!("approved-training-fixture-{ordinal}");
            let digest=format!("{:x}",Sha256::digest(label.as_bytes()));
            let field=json!({"shape":[1,1],"dtype":"f32le","values":[1.5+ordinal as f64/500.0]});
            let mut row=input["samples"][0].clone();
            row.as_object_mut().unwrap().remove("stage");
            row["ordinal"]=json!(ordinal);
            row["corpus"]=json!("actual-corpus");
            row["partition"]=json!("construction");
            row["evidence"]=json!([digest]);
            row["fields"]["target"]=field;
            Ok(Arc::new(row))
        }).collect::<Result<Vec<_>>>()?;
        input["samples"]=json!([]);
        // Holdout evidence is not part of this fixture's construction source.
        let identity=json!({"namespace":"fixture-native-owner","revision":"exact-21",
            "selection":"fixture-construction-only"});
        let make_window=|from:u64,to:u64|{
            SampleBatch{identity:identity.clone(),counts:BTreeMap::from([("actual-fit".to_owned(),COUNT)]),
                rows:(from..to).map(|ordinal|(("actual-fit".to_owned(),ordinal),rows[ordinal as usize].clone())).collect()}
        };
        let dir=tempfile::tempdir()?;
        let durable=dir.path().join("checkpoint.json");
        let run=|request:&Value,window:&SampleBatch,stop:&AtomicBool|{
            let mut budget=Budget::new(1<<26,1<<28);
            acquire(&program,&graphs,request,&Parents,&mut budget,stop,&parse,None,Some(window))
        };
        let mut final_report=Value::Null;
        let step=4usize;
        for first in (0..COUNT).step_by(step) {
            let last=(first+step as u64).min(COUNT);
            let mut request=input.clone();
            if first>0{
                request["checkpoint"]=serde_json::from_slice(&std::fs::read(&durable)?)?;
                assert_eq!(request["checkpoint"]["cursors"]["actual-fit"],first);
            }
            let window=make_window(first,last);
            if first==16{
                let before=std::fs::read(&durable)?;
                cancelled.store(true,std::sync::atomic::Ordering::Relaxed);
                assert!(run(&request,&window,&cancelled).unwrap_err().to_string().starts_with("E_CANCELLED"));
                assert_eq!(before,std::fs::read(&durable)?);
                cancelled.store(false,std::sync::atomic::Ordering::Relaxed);
                let mut changed=make_window(first,last);
                changed.identity["revision"]=json!("same-corpus-other-observation");
                assert!(run(&request,&changed,&cancelled).unwrap_err().to_string().starts_with("E_STALE"));
            }
            let report=run(&request,&window,&cancelled)?;
            assert_eq!(report["checkpoint"]["cursors"]["actual-fit"],last);
            assert_eq!(report["last"]["sample"],last-1);
            assert_eq!(report["last"]["evidence"],rows[(last-1)as usize]["evidence"]);
            assert_eq!(report["complete"],last==COUNT);
            std::fs::write(&durable,serde_json::to_vec(&report["checkpoint"])?)?;
            final_report=report;
        }
        let parameter=&final_report["checkpoint"]["parameters"]["weight"];
        assert_eq!(parameter["acquisition"]["updates"],COUNT+2);
        let evidence=parameter["acquisition"]["evidence"].as_array().unwrap();
        assert_eq!(evidence.len(),COUNT as usize+1);
        assert!(rows.iter().all(|row|evidence.contains(&row["evidence"][0])));
        assert!(evidence.contains(&json!("actual-parent")));
        let after=parse(&parameter["tensor"],&Value::Null)?.values[0];
        let bias=parse(&final_report["checkpoint"]["parameters"]["bias"]["tensor"],&Value::Null)?.values[0];
        let previous_error=((2.0*0.25f32+0.1)-1.5).abs();
        let trained_error=((2.0*after+bias)-1.5).abs();
        assert!(trained_error<previous_error);
        assert_ne!(after,0.25);
        eprintln!("21 original receipts, retained cursor at 21: weight 0.25 -> {after:.6}, fixture prediction error {previous_error:.6} -> {trained_error:.6}");
        assert_eq!(final_report["accepted"],false);
        assert_eq!(final_report["canonicalWrite"],false);
        Ok(())
    }

    #[test]
    fn exact_stage_aliases_can_share_bytes_but_not_retarget_their_corpus_or_partition(){
        let c=AtomicBool::new(false);let(program,graphs,mut input)=acquisition_fixture(4);
        let mut second=input["recipe"]["stages"][0].clone();second["name"]=json!("second-fit");
        input["recipe"]["stages"].as_array_mut().unwrap().push(second);
        let mut row=input["samples"][0].clone();row.as_object_mut().unwrap().remove("stage");
        row["ordinal"]=json!(0);row["corpus"]=json!("actual-corpus");row["partition"]=json!("construction");
        let row=Arc::new(row);
        let mut bank=SampleBatch{identity:json!({"actual":"immutable-bank"}),counts:BTreeMap::from([
            ("actual-fit".into(),1),("second-fit".into(),1)]),rows:BTreeMap::from([
            (("actual-fit".into(),0),Arc::clone(&row)),(("second-fit".into(),0),Arc::clone(&row))])};
        let explicit=input["samples"][0].clone();let mut sibling=explicit.clone();sibling["stage"]=json!("second-fit");
        input["samples"]=json!([explicit,sibling]);
        let result=|inputs:&Value,bank:Option<&SampleBatch>|{
            let mut b=Budget::new(1<<26,1<<28);
            acquire(&program,&graphs,inputs,&Parents,&mut b,&c,&parse,None,bank)
        };
        let compared=result(&input,None).unwrap();
        input["samples"]=json!([]);
        let shared=result(&input,Some(&bank)).unwrap();
        assert_eq!(shared["checkpoint"]["parameters"],compared["checkpoint"]["parameters"]);
        assert_eq!(shared["checkpoint"]["cursors"],json!({"actual-fit":2,"second-fit":2}));
        input["recipe"]["stages"][1]["corpus"]=json!("another-bank");
        assert!(result(&input,Some(&bank)).unwrap_err().to_string().starts_with("E_INTEGRITY"));
        input["recipe"]["stages"][1]["corpus"]=json!("actual-corpus");
        let mut metric=row.as_ref().clone();metric["partition"]=json!("character-metric");
        bank.rows.insert(("second-fit".into(),0),Arc::new(metric));
        assert!(result(&input,Some(&bank)).unwrap_err().to_string().starts_with("E_INTEGRITY"));
    }
}

#[cfg(test)]
pub(crate) fn paged_reference_fixture(store:&dyn CheckpointStorage,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let tensor=|shape:Vec<usize>|->Result<Tensor>{let n=extent(&shape)?;Tensor::new(shape,(0..n).map(|i|(i%7)as f32/8.0+0.125).collect())};
    let cases=vec![
        ("linear",vec![vec![3,4],vec![2,4],vec![2]],json!({})),
        ("batch_matmul",vec![vec![2,3,4],vec![2,4,5]],json!({})),
        ("conv",vec![vec![1,2,4],vec![3,2,3],vec![3]],json!({"stride":[1],"padding":[1]})),
        ("conv",vec![vec![2,3,7,13],vec![4,3,3,5],vec![4]],json!({"stride":[2,1],"padding":[1,2]})),
        ("conv",vec![vec![1,2,5,4,11],vec![3,2,3,2,3]],json!({"stride":[1,2,2],"padding":[2,0,1]})),
        ("conv_transpose",vec![vec![1,2,3],vec![2,3,3],vec![3]],json!({"stride":[2],"padding":[1]})),
        ("softmax",vec![vec![2,3]],json!({"axis":1})),
        ("rms_norm",vec![vec![2,3],vec![3]],json!({"epsilon":1e-6})),
        ("group_norm",vec![vec![1,4,3],vec![4],vec![4]],json!({"groups":2,"epsilon":1e-5})),
        ("attention",vec![vec![1,3,4],vec![1,3,4],vec![1,3,4]],json!({"heads":2,"causal":true})),
        ("attention",vec![vec![2,5,4],vec![2,7,4],vec![2,7,4],vec![1,1,1,7]],json!({"heads":2,"causal":true})),
        ("attention",vec![vec![2,5,4],vec![2,7,4],vec![2,7,4],vec![1,1,1,7]],json!({"heads":2,"causal":false})),
        ("attention",vec![vec![1,5,150],vec![1,7,150],vec![1,7,150],vec![1,1,1,7]],json!({"heads":2,"causal":false})),
        ("attention",vec![vec![1,2,4],vec![1,2,4],vec![1,2,4],vec![1,1,1,2]],json!({"heads":2,"causal":false})),
        ("mul",vec![vec![2,3],vec![3]],json!({})),
        ("bilinear",vec![vec![1,2,3,4]],json!({"height":5,"width":6})),
        ("reshape",vec![vec![2,3,4]],json!({"shape":[4,6]})),
        ("expand",vec![vec![1,3,1]],json!({"shape":[2,3,4]})),
        ("add",vec![vec![2,1,7],vec![3,1]],json!({})),
        ("sub",vec![vec![2,3,1],vec![1,7]],json!({})),
        ("sub",vec![vec![2,3,4]],json!({"scalar":0.125})),
        ("transpose",vec![vec![3,4,5]],json!({"permutation":[2,0,1]})),
        ("concat",vec![vec![2,3,5],vec![2,4,5],vec![2,1,5]],json!({"axis":1})),
        ("slice",vec![vec![3,7,9]],json!({"shape":[2,2,4],"start":[1,3,4]})),
        ("pad",vec![vec![3,5,7]],json!({"shape":[4,5,6],"start":[1,2,3]})),
    ];
    for (op,shapes,attrs) in cases{b.with_live_scope(|b|{
        let mut args=shapes.into_iter().map(&tensor).collect::<Result<Vec<_>>>()?;
        if op=="attention"&&args.len()==4{
            let mask=&mut args[3];let n=mask.values.len();
            for(i,value)in mask.values.iter_mut().enumerate(){*value=if n==7&&matches!(i,0|2|3){1.0}else{0.0};}
        }
        let refs=args.iter().collect::<Vec<_>>();
        let expected=forward::primitive_reference(op,&refs,&attrs,b,c)?;
        let records=args.iter().map(|t|b.with_live_scope(|b|store.save_f32(t,b,c))).collect::<Result<Vec<_>>>()?;
        if matches!(op,"add"|"sub"|"mul"|"rms_norm"|"group_norm"|"softmax"|"attention"|"conv"){
            let mode=json!(crate::native_acceleration::TRAINING_MODE);
            let mut selected=Budget::new(b.max_bytes,b.max_work.saturating_sub(b.work));
            selected.acceleration.configure(&json!({"policy":{"trainingAcceleration":mode,"acceleration":
                crate::native_acceleration::training_policy(&mode)?}}))?;
            paged::check_complete_reference(store,op,&records,&expected,&attrs,&mut selected,c)?;
            b.charge(selected.work,c)?;
        }
        let actual=b.with_live_scope(|b|paged::run_forward(store,op,&records,&expected.shape,&attrs,b,c))?;
        let actual=store.load_f32(&actual,b,c)?;
        assert_eq!(actual.shape,expected.shape,"{op}");
        assert!(actual.values.iter().zip(&expected.values).all(|(a,z)|a.to_bits()==z.to_bits()),"forward {op}");
        let upstream=(0..expected.values.len()).map(|i|(i%5)as f64/8.0-0.25).collect::<Vec<_>>();
        let grad=b.with_live_scope(|b|store.save_f64(&upstream,&expected.shape,b,c))?;
        let groups=args.iter().map(|t|(t.shape.clone(),None)).collect::<Vec<_>>();
        let mapping=(0..args.len()).map(Some).collect::<Vec<_>>();
        let mut oracle=args.iter().map(|t|vec![0.0f64;t.values.len()]).collect::<Vec<_>>();
        crate::owned_backward::backward_reference(op,&refs,&expected,&upstream,&attrs,b,c,|a,i,v|{oracle[a][i]+=v;Ok(())})?;
        let actual=b.with_live_scope(|b|paged::run_backward(store,op,&records,&expected.shape,&grad,&attrs,&groups,&mapping,b,c))?;
        for (i,record) in actual.iter().enumerate(){let observed=store.load_f64(record,&groups[i].0,b,c)?;
            assert!(observed.iter().zip(&oracle[i]).all(|(a,z)|a.to_bits()==z.to_bits()),"backward {op}/{i}");}
        if op=="attention"{
            // The ordinary selective-training path must reproduce precisely
            // the V adjoint when Q/K are outside the selected specialist.
            let mode=json!(crate::native_acceleration::TRAINING_MODE);
            let mut selected=Budget::new(b.max_bytes,b.max_work.saturating_sub(b.work));
            selected.acceleration.configure(&json!({"policy":{"trainingAcceleration":mode,"acceleration":
                crate::native_acceleration::training_policy(&mode)?}}))?;
            let mut mapping=vec![None;args.len()];mapping[2]=Some(0);
            let groups=vec![(args[2].shape.clone(),None)];
            let result=paged::run_backward(store,op,&records,&expected.shape,&grad,&attrs,&groups,&mapping,&mut selected,c)?;
            let got=store.load_f64(&result[0],&groups[0].0,&mut selected,c)?;
            assert!(got.iter().zip(&oracle[2]).all(|(a,z)|a.to_bits()==z.to_bits()),"selective attention V");
            b.charge(selected.work,c)?;
        }
        Ok(())
    })?;}
    b.with_live_scope(|b|{
        // Identity reshape shares physical bytes, unless +0 + -0 requires
        // normalization. A preexisting -0 in an unmapped slice must remain.
        let t=tensor(vec![2,3])?;let r=store.save_f32(&t,b,c)?;
        let out=[3,2];let attrs=json!({"shape":out});
        let values=[1.0,2.0,0.0,4.0,5.0,6.0];let g=store.save_f64(&values,&out,b,c)?;
        let result=b.with_live_scope(|b|paged::run_backward(store,"reshape",&[r.clone()],&out,&g,&attrs,&[(t.shape.clone(),None)],&[Some(0)],b,c))?;
        assert_eq!(result[0]["nativeSpans"],g["nativeSpans"]);assert_eq!(result[0]["shape"],json!(t.shape));
        let negative=[1.0,2.0,-0.0,4.0,5.0,6.0];let g=store.save_f64(&negative,&out,b,c)?;
        let result=b.with_live_scope(|b|paged::run_backward(store,"reshape",&[r.clone()],&out,&g,&attrs,&[(t.shape.clone(),None)],&[Some(0)],b,c))?;
        let actual=store.load_f64(&result[0],&t.shape,b,c)?;
        assert_eq!(actual[2].to_bits(),0.0f64.to_bits());
        let out=[1,2];let g=store.save_f64(&[-0.0,3.0],&out,b,c)?;
        let prior=store.save_f64(&[-0.0,0.0,-0.0,-0.0,4.0,-0.0],&t.shape,b,c)?;
        let result=b.with_live_scope(|b|paged::run_backward(store,"slice",&[r.clone()],&out,&g,&json!({"shape":out,"start":[1,1]}),&[(t.shape.clone(),Some(&prior))],&[Some(0)],b,c))?;
        let actual=store.load_f64(&result[0],&t.shape,b,c)?;
        let expected=[-0.0f64,0.0,-0.0,-0.0,4.0,3.0];assert!(actual.iter().zip(expected).all(|(a,z)|a.to_bits()==z.to_bits()));
        // Shared concat inputs still scatter in original forward order.
        let out=[2,6];let g=store.save_f64(&[1e30,2.,3.,1.,5.,6.,-1e30,8.,9.,10.,11.,12.],&out,b,c)?;
        let result=b.with_live_scope(|b|paged::run_backward(store,"concat",&[r.clone(),r],&out,&g,&json!({"axis":1}),&[(t.shape.clone(),None)],&[Some(0),Some(0)],b,c))?;
        let actual=store.load_f64(&result[0],&t.shape,b,c)?;assert_eq!(actual,vec![1e30+1.,7.,9.,-1e30+10.,19.,21.]);Ok(())
    })?;
    b.with_live_scope(|b|{
        // A separately accumulated dW would lose the final term entirely.
        // Each prior lane must participate before the very first product.
        let cols=257;
        let x=Tensor::new(vec![2,cols],vec![1.0;2*cols])?;
        let w=Tensor::new(vec![1,cols],vec![0.5;cols])?;
        let records=[&x,&w].into_iter().map(|t|b.with_live_scope(|b|store.save_f32(t,b,c))).collect::<Result<Vec<_>>>()?;
        let grad=b.with_live_scope(|b|store.save_f64(&[1.0e30,1.0],&[2,1],b,c))?;
        let prior=b.with_live_scope(|b|store.save_f64(&vec![-1.0e30;cols],&w.shape,b,c))?;
        let result=b.with_live_scope(|b|paged::run_backward(store,"linear",&records,&[2,1],&grad,&json!({}),
            &[(w.shape.clone(),Some(&prior))],&[None,Some(0)],b,c))?;
        assert!(store.load_f64(&result[0],&w.shape,b,c)?.iter().all(|x|x.to_bits()==1.0f64.to_bits()));
        let mut wrong=prior.clone();wrong["shape"]=json!([cols,1]);
        assert!(b.with_live_scope(|b|paged::run_backward(store,"linear",&records,&[2,1],&grad,&json!({}),
            &[(w.shape.clone(),Some(&wrong))],&[None,Some(0)],b,c)).is_err());
        Ok(())
    })?;
    b.with_live_scope(|b|{
        let t=tensor(vec![2,3])?;let g=vec![0.25f64;6];let attrs=json!({});
        let r=b.with_live_scope(|b|store.save_f32(&t,b,c))?;let upstream=b.with_live_scope(|b|store.save_f64(&g,&t.shape,b,c))?;
        let initial=vec![0.125f64;6];let prior=b.with_live_scope(|b|store.save_f64(&initial,&t.shape,b,c))?;
        let groups=vec![(t.shape.clone(),Some(&prior))];
        let result=b.with_live_scope(|b|paged::run_backward(store,"mul",&[r.clone(),r],&t.shape,&upstream,&attrs,&groups,&[Some(0),Some(0)],b,c))?;
        let actual=store.load_f64(&result[0],&t.shape,b,c)?;let mut expected=initial;
        for i in 0..6{expected[i]+=g[i]*t.values[i]as f64;expected[i]+=g[i]*t.values[i]as f64;}
        assert_eq!(actual,expected);Ok(())
    })?;
    for (kind,attrs,p,target,validity) in [
        ("image-protection-l1",json!({"kind":"l1","validityTopology":"image-protection-nchw","target":"/original","validity":"/protected","weight":2.0}),tensor(vec![2,3,1,2])?,
            Tensor::new(vec![2,3,1,2],vec![0.5;12])?,Some(Tensor::new(vec![2,1,1,2],vec![1.0,0.0,0.25,1.0])?)),
        ("spatial_gradient",json!({"kind":"spatial_gradient","distance":1,"weight":2.0}),tensor(vec![2,3,2,3])?,Tensor::new(vec![2,3,2,3],vec![0.5;36])?,Some(Tensor::new(vec![2,1,2,3],vec![1.0,0.0,0.5,1.0,1.0,0.0,0.0,1.0,1.0,0.0,1.0,1.0])?)),
        ("mse",json!({"kind":"mse","weight":2.0}),tensor(vec![2,3])?,tensor(vec![2,3])?,Some(Tensor::new(vec![2,3],vec![1.0,0.0,0.5,1.0,0.0,1.0])?)),
        ("cross_entropy",json!({"kind":"cross_entropy","class_axis":1,"ignore_index":-100,"weight":1.0}),tensor(vec![2,3])?,Tensor::new(vec![2],vec![2.0,-100.0])?,None),
        ("cosine",json!({"kind":"cosine","axis":1,"epsilon":1e-8,"weight":1.0}),tensor(vec![2,3])?,tensor(vec![2,3])?,Some(Tensor::new(vec![2],vec![1.0,0.5])?)),
    ]{b.with_live_scope(|b|{
        let (loss,grad)=objective(&p,&target,validity.as_ref(),&attrs,b,c)?;
        let pr=b.with_live_scope(|b|store.save_f32(&p,b,c))?;let tr=b.with_live_scope(|b|store.save_f32(&target,b,c))?;
        let vr=validity.as_ref().map(|v|b.with_live_scope(|b|store.save_f32(v,b,c))).transpose()?;
        let (actual,r)=b.with_live_scope(|b|paged_objective::run(store,&pr,&tr,vr.as_ref(),None,&attrs,b,c))?;
        assert!((actual-loss).abs()<1e-12,"objective {kind}");
        assert!(store.load_f64(&r,&p.shape,b,c)?.iter().zip(&grad).all(|(a,z)|(a-z).abs()<1e-12),"objective adjoint {kind}");Ok(())
    })?;}Ok(())
}

#[cfg(test)]
pub(crate) fn oversized_parameter_fixture(store:&dyn CheckpointStorage,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let rows=2_097_153usize;let shape=[rows,4];
    assert!(bytes(extent(&shape)?,4)?>b.max_bytes);
    let weights=b.with_live_scope(|b|store.generate_f32(&shape,1,&mut |i|Ok((i%13)as f32/16.0),b,c))?;
    let ids=Tensor::new(vec![2],vec![0.0,(rows-1)as f32])?;
    let indices=b.with_live_scope(|b|store.save_f32(&ids,b,c))?;
    let attrs=json!({});
    let output=b.with_live_scope(|b|paged::run_forward(store,"embedding",&[indices,weights],&[2,4],&attrs,b,c))?;
    let observed=store.load_f32(&output,b,c)?;
    let expected=(0..4).chain((rows-1)*4..rows*4).map(|i|(i%13)as f32/16.0).collect::<Vec<_>>();
    assert_eq!(observed.values,expected);assert!(b.peak_bytes<=b.max_bytes);Ok(())
}

#[cfg(test)]
mod initializer_prefix_fixtures{
    use super::*;
    #[test]
    fn parallel_initialization_retains_order_and_exact_counter_bytes(){
        let mut prefix=Sha256::new();prefix.update("5a".repeat(32).as_bytes());
        let init=Initializer{identity:"5a".repeat(32),prefix,kind:"normal".into(),low:-0.125,high:0.03125};
        let cancel=AtomicBool::new(false);let mut serial=Budget::new(32<<20,1<<30);
        let mut parallel=Budget::new(32<<20,1<<30);
        let a=initial_block(&init,8191,65_539,1,&mut serial,&cancel).unwrap();
        let z=initial_block(&init,8191,65_539,8,&mut parallel,&cancel).unwrap();
        assert_eq!(a.iter().map(|v|v.to_bits()).collect::<Vec<_>>(),z.iter().map(|v|v.to_bits()).collect::<Vec<_>>());
        assert_eq!(serial.work,parallel.work);
        assert_eq!(parallel.live_bytes,0);
        cancel.store(true,Ordering::Relaxed);
        assert!(initial_block(&init,0,65_539,8,&mut parallel,&cancel).is_err());
    }
    #[test]
    fn prehashed_named_initializers_preserve_every_tested_float_bit(){
        let seed="5a".repeat(32);
        let mut prefix=Sha256::new();prefix.update(seed.as_bytes());
        for kind in ["constant","uniform","normal"]{
            let init=Initializer{identity:seed.clone(),prefix:prefix.clone(),kind:kind.into(),low:-0.125,high:0.03125};
            for i in (0..100_000).chain([usize::MAX/2,usize::MAX]){
                let uniform=|lane:u64|->f64{
                    let mut h=Sha256::new();h.update(seed.as_bytes());h.update((i as u64).to_le_bytes());h.update(lane.to_le_bytes());
                    let bytes=h.finalize();let word=u64::from_le_bytes(bytes[..8].try_into().unwrap());
                    ((word>>11)as f64+0.5)/((1u64<<53)as f64)
                };
                let expected=match kind{"constant"=>init.low,"uniform"=>init.low+(init.high-init.low)*uniform(0),
                    "normal"=>init.low+init.high*libm::sqrt(-2.0*libm::log(uniform(0)))*libm::cos(2.0*std::f64::consts::PI*uniform(1)),_=>unreachable!()}as f32;
                assert_eq!(init.value(i).unwrap().to_bits(),expected.to_bits());
            }
        }
    }
}
