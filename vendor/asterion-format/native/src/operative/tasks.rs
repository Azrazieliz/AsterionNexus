//! Durable host task scheduling. The journal stores work, never domain meaning.
//! An execution lease covers one bounded file-owned stage. Only its immutable
//! checkpoint can survive a process restart; no Wasm stack serialization is
//! claimed. Canonical files are changed only by the publication machinery.
use super::{canonical,digest,Budget,Limits};
use crate::{neutral::{ChunkKind,identity::Digest},Result};
use fs2::FileExt;
use rusqlite::{params,Connection,OptionalExtension,OpenFlags,Transaction,TransactionBehavior};
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use sha2::{Digest as HashDigest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},fs::{File,OpenOptions},path::{Path,PathBuf},str::FromStr,
    sync::{Arc,Mutex,atomic::{AtomicBool,Ordering}},time::Instant};
#[path="tasks_vfs.rs"]mod bounded_store;
#[path="tasks_stream.rs"]mod stream;
#[path="tasks_collection.rs"]mod collection;
#[path="tasks_live_projection.rs"]mod live_projection;
#[path="tasks_projection_transition.rs"]mod projection_transition;
pub use stream::StreamedOutput;
pub(crate) use stream::{TaskOutputWriter,HistoricalBuffer};
pub(crate) use collection::{CollectionLock,HOST_COLLECTION_PROTOCOL};

const FORMAT:&str="asterion.task/1";
const CHECKPOINT:&str="asterion.task-checkpoint/1";
const BLOB_BYTES:usize=256<<10;
const DB_RESERVATION:u64=8<<20;

#[derive(Clone,Debug,Default,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Resources{pub work:u64,pub memory_bytes:u64,pub read_bytes:u64,pub output_bytes:u64,pub wall_nanos:u64,pub cpu_nanos:u64}
impl Resources{
    fn values(&self)->[u64;6]{[self.work,self.memory_bytes,self.read_bytes,self.output_bytes,self.wall_nanos,self.cpu_nanos]}
    fn validate(&self)->Result<()>{if self.values().iter().any(|v|*v==0||*v>i64::MAX as u64){return Err("E_RESOURCE: each task resource reservation must be positive and representable".into());}Ok(())}
    pub fn within(&self,maximum:&Self)->bool{self.values().iter().zip(maximum.values()).all(|(value,max)|*value<=max)}
    fn plus(&self,other:&Self)->Result<Self>{let mut out=[0;6];for(index,(a,b))in self.values().iter().zip(other.values()).enumerate(){out[index]=a.checked_add(b).ok_or("E_RESOURCE: task reservation overflow")?;}
        Ok(Self{work:out[0],memory_bytes:out[1],read_bytes:out[2],output_bytes:out[3],wall_nanos:out[4],cpu_nanos:out[5]})}
    pub fn limits(&self)->Limits{Limits{work:self.work,memory_bytes:self.memory_bytes,read_bytes:self.read_bytes,output_bytes:self.output_bytes,depth:128,branches:self.work}}
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Policy{
    pub max_tasks:u64,pub max_running:u64,pub queue_scan:u32,pub max_dependencies:u32,pub max_record_bytes:u64,
    pub max_store_bytes:u64,pub capacity:Resources,
}
impl Default for Policy{fn default()->Self{Self{max_tasks:100_000,max_running:16,queue_scan:128,max_dependencies:4096,max_record_bytes:16<<20,max_store_bytes:16<<30,
    capacity:Resources{work:1_000_000_000,memory_bytes:256<<20,read_bytes:1<<30,output_bytes:256<<20,wall_nanos:3_600_000_000_000,cpu_nanos:3_600_000_000_000}}}}
impl Policy{fn validate(&self)->Result<()>{self.capacity.validate()?;
    if self.max_tasks==0||self.max_tasks>i64::MAX as u64||self.max_running==0||self.max_running>self.max_tasks||self.queue_scan==0||self.queue_scan>100_000||
        self.max_dependencies==0||self.max_dependencies>100_000||self.max_record_bytes==0||self.max_record_bytes>self.max_store_bytes||
        self.max_record_bytes>i32::MAX as u64-65536||self.max_store_bytes<1<<20||self.max_store_bytes>i64::MAX as u64{return Err("E_RESOURCE: scheduler policy extent".into());}Ok(())}}

#[derive(Clone,Debug,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Pin{pub namespace:String,pub revision:String,pub manifest:String,pub roots:BTreeSet<String>}
#[derive(Clone,Debug,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Entry{pub namespace:String,pub revision:String,pub operation:String,pub mechanism:String,pub body:String,pub contract:String,pub closure:String}
#[derive(Clone,Debug,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SeedStream{pub seed:String,pub counter:u64}
#[derive(Clone,Debug,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Dependency{pub task:String,pub spec:String,pub stage:Option<u64>,pub checkpoint:Option<String>}
#[derive(Clone,Debug,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Rebase{pub task:String,pub spec:String,pub checkpoint:String,pub reason:String,pub authorization:Value}
#[derive(Clone,Debug,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TaskSpec{
    pub protocol:String,pub id:String,pub entry:Entry,pub request:Value,pub context:Value,pub pins:Vec<Pin>,
    pub streams:BTreeMap<String,SeedStream>,pub numeric_policy:Value,pub dependencies:Vec<Dependency>,
    pub priority:i32,pub resources:Resources,pub continuation_protocol:Option<String>,pub rebase:Option<Rebase>,
}
#[derive(Clone,Debug,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BlobRef{pub digest:String,pub bytes:u64,pub kind:u16}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Artifact{pub name:String,pub role:String,pub media_type:String,pub bytes:u64,pub sha256:String,pub chunks:Vec<BlobRef>,pub receipt:String}
impl Artifact{
    // All three journal producers (captured inputs, inline outputs and
    // streamed outputs) publish the same fixed-size chunk layout. Validate
    // that complete layout once when an immutable record is captured.
    fn validate_layout(&self,b:&mut Budget<'_>)->Result<()>{
        let unit=BLOB_BYTES as u64;
        b.charge(u64::try_from(self.chunks.len())?.saturating_mul(4).saturating_add(1),0)?;
        if self.chunks.len()as u64!=self.bytes.div_ceil(unit){
            return Err("E_INTEGRITY: retained artifact fixed chunk count".into());
        }
        let mut remaining=self.bytes;
        for chunk in &self.chunks{
            let expected=remaining.min(unit);
            if chunk.bytes!=expected||chunk.kind!=ChunkKind::NATIVE.0{
                return Err("E_INTEGRITY: retained artifact fixed chunk layout".into());
            }
            remaining-=expected;
        }
        if remaining!=0{return Err("E_INTEGRITY: retained artifact exact extent".into());}Ok(())
    }
}
#[derive(Clone,Debug,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Checkpoint{
    pub protocol:String,pub task_spec:String,pub stage:u64,pub previous:Option<String>,pub phase:String,
    pub native_state:Value,pub continuation:Value,pub streams:BTreeMap<String,SeedStream>,
    pub dependency_fingerprints:BTreeMap<String,String>,pub artifacts:Vec<String>,pub receipt:String,
    pub numeric_policy:String,pub execution_status:String,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TaskState{
    pub id:String,pub spec:String,pub ordinal:u64,pub priority:i32,pub status:String,pub checkpoint:String,
    pub stage:u64,pub fence:u64,pub worker:Option<String>,pub claim:Option<String>,pub reason:Option<String>,
}
#[derive(Clone,Debug)]
pub struct StageCall{
    pub spec:TaskSpec,pub spec_digest:String,pub prior:Checkpoint,pub checkpoint_digest:String,
    pub stage:u64,pub fence:u64,pub idempotence_key:String,pub dependency_fingerprints:BTreeMap<String,String>,
    pub artifacts:BTreeMap<String,Artifact>,pub resources:Resources,
}
/// Conservative owned-tree accounting for the actual captured task. B-tree
/// nodes include allocator/link slack. Blob payloads remain in the journal and
/// are read only through explicit range grants, not loaded with descriptors.
struct Retained(u64);
impl Retained{
    fn add(&mut self,n:u64)->Result<()>{self.0=self.0.checked_add(n).ok_or("E_RESOURCE_EXHAUSTED: retained task memory extent")?;Ok(())}
    fn text(&mut self,value:&String)->Result<()>{self.add((value.capacity()as u64).checked_add(64).ok_or("E_LIMIT: retained task text")?)}
    fn value(&mut self,value:&Value)->Result<()>{self.add(crate::native_program::value_bytes(value,u64::MAX,0)?)}
    fn streams(&mut self,values:&BTreeMap<String,SeedStream>)->Result<()>{for(name,stream)in values{self.add(256)?;self.text(name)?;self.text(&stream.seed)?;}Ok(())}
    fn strings(&mut self,values:&BTreeMap<String,String>)->Result<()>{for(key,value)in values{self.add(256)?;self.text(key)?;self.text(value)?;}Ok(())}
    fn artifact(&mut self,value:&Artifact)->Result<()>{self.add(std::mem::size_of::<Artifact>()as u64)?;
        for text in [&value.name,&value.role,&value.media_type,&value.sha256,&value.receipt]{self.text(text)?;}
        self.add((value.chunks.capacity()as u64).checked_mul(std::mem::size_of::<BlobRef>()as u64).ok_or("E_LIMIT: retained task blob references")?)?;
        for reference in &value.chunks{self.text(&reference.digest)?;}Ok(())
    }
}
impl TaskSpec{
    pub fn resident_bytes(&self)->Result<u64>{let mut r=Retained(std::mem::size_of::<Self>()as u64);
        for text in [&self.protocol,&self.id,&self.entry.namespace,&self.entry.revision,&self.entry.operation,&self.entry.mechanism,&self.entry.body,&self.entry.contract,&self.entry.closure]{r.text(text)?;}
        for value in [&self.request,&self.context,&self.numeric_policy]{r.value(value)?;}
        r.add((self.pins.capacity()as u64).checked_mul(std::mem::size_of::<Pin>()as u64).ok_or("E_LIMIT: retained task pins")?)?;
        for pin in &self.pins{for text in [&pin.namespace,&pin.revision,&pin.manifest]{r.text(text)?;}for root in &pin.roots{r.add(256)?;r.text(root)?;}}
        r.streams(&self.streams)?;r.add((self.dependencies.capacity()as u64).checked_mul(std::mem::size_of::<Dependency>()as u64).ok_or("E_LIMIT: retained task dependencies")?)?;
        for dependency in &self.dependencies{r.text(&dependency.task)?;r.text(&dependency.spec)?;if let Some(pin)=&dependency.checkpoint{r.text(pin)?;}}
        if let Some(protocol)=&self.continuation_protocol{r.text(protocol)?;}if let Some(rebase)=&self.rebase{for text in [&rebase.task,&rebase.spec,&rebase.checkpoint,&rebase.reason]{r.text(text)?;}r.value(&rebase.authorization)?;}Ok(r.0)
    }
}
impl Checkpoint{
    pub fn resident_bytes(&self)->Result<u64>{let mut r=Retained(std::mem::size_of::<Self>()as u64);
        for text in [&self.protocol,&self.task_spec,&self.phase,&self.receipt,&self.numeric_policy,&self.execution_status]{r.text(text)?;}if let Some(previous)=&self.previous{r.text(previous)?;}
        r.value(&self.native_state)?;r.value(&self.continuation)?;r.streams(&self.streams)?;r.strings(&self.dependency_fingerprints)?;
        r.add((self.artifacts.capacity()as u64).checked_mul(std::mem::size_of::<String>()as u64).ok_or("E_LIMIT: retained artifact identities")?)?;
        for artifact in &self.artifacts{r.text(artifact)?;}Ok(r.0)
    }
}
impl StageCall{
    pub fn resident_bytes(&self)->Result<u64>{let mut r=Retained(std::mem::size_of::<Self>()as u64);
        r.add(self.spec.resident_bytes()?)?;r.add(self.prior.resident_bytes()?)?;
        for text in [&self.spec_digest,&self.checkpoint_digest,&self.idempotence_key]{r.text(text)?;}r.strings(&self.dependency_fingerprints)?;
        for(id,artifact)in &self.artifacts{r.add(256)?;r.text(id)?;r.artifact(artifact)?;}Ok(r.0)
    }
    pub fn host_resident_bytes(&self)->Result<u64>{self.resident_bytes()?.checked_add(DB_RESERVATION).ok_or_else(||"E_RESOURCE_EXHAUSTED: task execution and journal retention".into())}
    /// One deterministic operation stream, independent of worker identity,
    /// process restart or reservation fence. The invocation receipt retains
    /// the Wasm import's own substream counters separately.
    pub fn operation_seed(&self,name:&str)->Result<[u8;32]>{
        let stream=self.prior.streams.get(name).ok_or("E_SCOPE: task named random stream")?;
        let seed=crate::native_session::decode_hex::<32>(&stream.seed)?;let mut h=Sha256::new();h.update(b"ASTERION/task-operation-seed/1\0");
        h.update(seed);h.update((name.len()as u64).to_le_bytes());h.update(name.as_bytes());h.update(stream.counter.to_le_bytes());h.update(self.idempotence_key.as_bytes());Ok(h.finalize().into())
    }
    pub fn advanced_streams(&self,name:&str)->Result<BTreeMap<String,SeedStream>>{
        let mut streams=self.prior.streams.clone();let stream=streams.get_mut(name).ok_or("E_SCOPE: task named random stream")?;
        stream.counter=stream.counter.checked_add(1).ok_or("E_LIMIT: task operation random counter")?;Ok(streams)
    }
}
pub struct OwnedBytes{pub name:String,pub role:String,pub media_type:String,pub bytes:Vec<u8>,pub stream:Option<Arc<StreamedOutput>>,pub receipt:Value}
impl OwnedBytes{
    pub(crate) fn extent(&self)->Result<u64>{if let Some(stream)=&self.stream{if !self.bytes.is_empty(){return Err("E_TYPE: competing inline and streamed task bytes".into());}Ok(stream.bytes())}else{Ok(self.bytes.len()as u64)}}
}
/// Host-selected immutable original input. The journal captures it in bounded
/// chunks during submission; no source path is exposed to file-owned code.
pub struct SourceFile{pub name:String,pub role:String,pub media_type:String,pub path:PathBuf,pub bytes:u64,pub receipt:Value}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum StageStatus{Yielded,Paused,Completed,Failed}
impl StageStatus{fn name(self)->&'static str{match self{Self::Yielded=>"yielded",Self::Paused=>"paused",Self::Completed=>"completed",Self::Failed=>"failed"}}}
pub struct StageOutcome{
    pub status:StageStatus,pub phase:String,pub native_state:Value,pub continuation:Value,
    pub streams:BTreeMap<String,SeedStream>,pub outputs:Vec<OwnedBytes>,pub retained_artifacts:BTreeSet<String>,pub receipt:Value,
    /// Only the trusted execution adapter can attest this. The owning
    /// mechanism's effect contract and all actual imports must permit replay.
    pub pure:bool,pub work:u64,pub read_bytes:u64,
}
impl StageOutcome{
    pub fn resident_bytes(&self)->Result<u64>{let mut r=Retained(std::mem::size_of::<Self>()as u64);r.text(&self.phase)?;
        for value in [&self.native_state,&self.continuation,&self.receipt]{r.value(value)?;}r.streams(&self.streams)?;
        for id in &self.retained_artifacts{r.add(256)?;r.text(id)?;}
        r.add((self.outputs.capacity()as u64).checked_mul(std::mem::size_of::<OwnedBytes>()as u64).ok_or("E_LIMIT: retained task outputs")?)?;
        for output in &self.outputs{for text in [&output.name,&output.role,&output.media_type]{r.text(text)?;}r.add(output.bytes.capacity()as u64)?;
            if let Some(stream)=&output.stream{r.add(stream.resident_bytes()?)?;}r.value(&output.receipt)?;}Ok(r.0)
    }
}
#[derive(Clone,Debug,Serialize,Deserialize)]
pub struct Timing{pub wall_nanos:u64,pub thread_cpu_nanos:u64,pub process_cpu_nanos:u64,pub process_cpu_is_shared:bool}
/// Trusted host observation for a failed attempt. Absence of a reading is
/// not a zero or an assertion that the whole reservation was consumed.
#[derive(Default)]
pub(crate) struct AttemptObservation{
    pub work:Option<u64>,pub read_bytes:Option<u64>,pub output_bytes:Option<u64>,
    pub timing:Option<Timing>,pub complete_execution:bool,
}
impl AttemptObservation{
    fn retention(&self,reservation:&Resources)->Value{
        let exceeds=self.work.is_some_and(|work|work>reservation.work)||
            self.read_bytes.is_some_and(|read|read>reservation.read_bytes)||
            self.output_bytes.is_some_and(|output|output>reservation.output_bytes)||
            self.timing.as_ref().is_some_and(|time|time.wall_nanos>reservation.wall_nanos||
                time.thread_cpu_nanos>reservation.cpu_nanos||time.process_cpu_nanos>reservation.cpu_nanos);
        let scope=if self.complete_execution{"complete-execution"}else if self.work.is_some()||self.read_bytes.is_some(){"observed-prefix"}else{"unobserved"};
        let exceeds=if self.complete_execution||exceeds{Some(exceeds)}else{None};
        json!({"scope":scope,"work":self.work,"readBytes":self.read_bytes,"producedBytes":self.output_bytes,
            "timing":self.timing,"reservation":reservation,"observedOverReservation":exceeds,"outputsPromoted":false})
    }
}
#[derive(Clone,Debug,Serialize,Deserialize)]
pub struct QueueCursor{pub priority:i32,pub ordinal:u64}
pub struct ClaimAttempt{pub lease:Option<RunLease>,pub after:Option<QueueCursor>,pub pending:Vec<Value>}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PureCallScope{
    pub entry:Entry,pub context_digest:String,pub pins:Vec<Pin>,pub numeric_policy:String,
    pub streams:BTreeMap<String,SeedStream>,pub dependency_fingerprints:BTreeMap<String,String>,pub receipt_version:String,
}

/// Admission is supplied by the actual native host. The scheduler cannot
/// interpret a model, verify a domain proposition or invent a source pin.
pub trait Admission{
    fn validate(&self,spec:&TaskSpec,prior:Option<&Checkpoint>,budget:&mut Budget<'_>)->Result<()>;
    fn rebase(&self,previous:&TaskSpec,checkpoint:&Checkpoint,next:&TaskSpec,budget:&mut Budget<'_>)->Result<()>;
    fn outcome(&self,call:&StageCall,outcome:&StageOutcome,budget:&mut Budget<'_>)->Result<()>;
}

fn identifier(value:&str)->Result<()>{if value.is_empty()||value.len()>160||!value.bytes().all(|v|v.is_ascii_alphanumeric()||matches!(v,b'-'|b'_')){return Err("E_IDENTITY: task journal identifier".into());}Ok(())}
fn hash(value:&str)->Result<()>{Digest::from_str(value)?;Ok(())}
fn active(status:&str)->bool{matches!(status,"running"|"pause_requested"|"cancel_requested"|"invalidate_requested")}
fn terminal(status:&str)->bool{matches!(status,"completed"|"failed"|"cancelled"|"invalidated")}
fn source_revoked(db:&Connection,task:&str)->Result<bool>{Ok(db.query_row(
    "SELECT EXISTS(SELECT 1 FROM pins p JOIN source_revocations r ON r.namespace=p.namespace AND r.revision=p.revision WHERE p.task=?1)",[task],|r|r.get(0))?)}
fn contended(error:&std::io::Error)->bool{error.kind()==std::io::ErrorKind::WouldBlock||error.raw_os_error()==fs2::lock_contended_error().raw_os_error()}
fn lease_file(root:&Path,id:&str)->Result<File>{identifier(id)?;let path=root.join("leases").join(format!("{id}.lock"));
    match std::fs::symlink_metadata(&path){Ok(metadata)if !metadata.file_type().is_file()||metadata.len()!=0=>return Err("E_INTEGRITY: task lease must be an empty regular file".into()),
        Err(error)if error.kind()!=std::io::ErrorKind::NotFound=>return Err(error.into()),_=>{}}
    Ok(OpenOptions::new().read(true).write(true).create(true).truncate(false).open(path)?)
}
fn storage_error(error:Box<dyn std::error::Error>)->Box<dyn std::error::Error>{
    if let Some(rusqlite::Error::SqliteFailure(code,_))=error.downcast_ref::<rusqlite::Error>(){match code.extended_code&0xff{
        rusqlite::ffi::SQLITE_FULL=>return format!("E_RESOURCE_EXHAUSTED: durable task file-extent grant or host disk capacity ({error})").into(),
        rusqlite::ffi::SQLITE_NOMEM=>return format!("E_RESOURCE_EXHAUSTED: bundled SQLite live heap grant ({error})").into(),
        rusqlite::ffi::SQLITE_BUSY|rusqlite::ffi::SQLITE_LOCKED=>return format!("E_PENDING: durable task store is in concurrent use ({error})").into(),_=>{}}}error
}
fn storage_busy(error:&(dyn std::error::Error+'static))->bool{
    error.downcast_ref::<std::io::Error>().is_some_and(contended)||error.downcast_ref::<rusqlite::Error>().is_some_and(|error|match error{
        rusqlite::Error::SqliteFailure(code,_)=>matches!(code.extended_code&0xff,rusqlite::ffi::SQLITE_BUSY|rusqlite::ffi::SQLITE_LOCKED),_=>false})
}
fn space(db:&Connection,additional:u64,policy:&Policy)->Result<()>{let current:u64=db.query_row("SELECT value FROM statistics WHERE key='bytes'",[],|r|r.get(0))?;
    if current.checked_add(additional).is_none_or(|next|next>policy.max_store_bytes){return Err("E_RESOURCE_EXHAUSTED: durable task storage grant".into());}Ok(())}
fn retain_output(bytes:u64,b:&mut Budget<'_>)->Result<()>{
    b.check()?;b.output_bytes=b.output_bytes.checked_add(bytes).filter(|used|*used<=b.limits.output_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: newly retained task payload bytes exceed the caller grant")?;Ok(())
}
fn record_size(value:&Value,b:&mut Budget<'_>,maximum:u64)->Result<Vec<u8>>{
    let owned=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;let(native,encoded)=crate::native_program::canonical_extent(value,b.limits.memory_bytes,0)?;
    if encoded>maximum||owned.checked_add(native.checked_mul(2).ok_or("E_LIMIT: task metadata")?).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: durable task metadata memory".into());}
    b.charge(encoded.div_ceil(32)+1,0)?;canonical(value)
}
fn state(db:&Connection,id:&str)->Result<Option<TaskState>>{
    identifier(id)?;Ok(db.query_row("SELECT id,spec,ordinal,priority,status,checkpoint,stage,fence,worker,claim,reason FROM tasks WHERE id=?1",[id],|row|Ok(TaskState{
        id:row.get(0)?,spec:row.get(1)?,ordinal:row.get(2)?,priority:row.get(3)?,status:row.get(4)?,checkpoint:row.get(5)?,stage:row.get(6)?,fence:row.get(7)?,worker:row.get(8)?,claim:row.get(9)?,reason:row.get(10)?,
    })).optional()?)
}
fn required_state(db:&Connection,id:&str)->Result<TaskState>{state(db,id)?.ok_or_else(||"E_UNAVAILABLE: task identity".into())}
fn read_blob(db:&Connection,reference:&BlobRef,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
    hash(&reference.digest)?;if start>end||end>reference.bytes||end-start>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: task blob range".into());}
    let(kind,size):(u16,u64)=db.query_row("SELECT kind,bytes FROM blobs WHERE digest=?1",[&reference.digest],|r|Ok((r.get(0)?,r.get(1)?)))?;
    if kind!=reference.kind||size!=reference.bytes||size>BLOB_BYTES as u64{return Err("E_INTEGRITY: task blob descriptor".into());}
    b.charge(size.div_ceil(32)+1,size)?;
    if size.checked_add(end-start).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: verified task blob memory".into());}
    let bytes:Vec<u8>=db.query_row("SELECT payload FROM blobs WHERE digest=?1",[&reference.digest],|r|r.get(0))?;
    if bytes.len()as u64!=size||Digest::chunk(ChunkKind(kind),&bytes).to_string()!=reference.digest{return Err("E_INTEGRITY: immutable task blob digest".into());}
    Ok(bytes[usize::try_from(start)?..usize::try_from(end)?].to_vec())
}
fn put_blob(db:&Connection,kind:u16,bytes:&[u8],policy:&Policy,b:&mut Budget<'_>)->Result<BlobRef>{
    if bytes.len()>BLOB_BYTES{return Err("E_LIMIT: task blob chunk extent".into());}b.charge((bytes.len()as u64).div_ceil(32)+1,0)?;
    let digest=Digest::chunk(ChunkKind(kind),bytes).to_string();let found:Option<(u16,u64)>=db.query_row("SELECT kind,bytes FROM blobs WHERE digest=?1",[&digest],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
    if let Some((old_kind,old_size))=found{if old_kind!=kind||old_size!=bytes.len()as u64{return Err("E_INTEGRITY: task blob identity".into());}
        b.charge(old_size.div_ceil(32)+1,old_size)?;let prior:Vec<u8>=db.query_row("SELECT payload FROM blobs WHERE digest=?1",[&digest],|r|r.get(0))?;
        if prior!=bytes{return Err("E_INTEGRITY: existing immutable task blob differs".into());}}
    else{space(db,bytes.len()as u64,policy)?;retain_output(bytes.len()as u64,b)?;
        db.execute("INSERT INTO blobs(digest,kind,bytes,payload) VALUES(?1,?2,?3,?4)",params![digest,kind,bytes.len()as u64,bytes])?;
        db.execute("UPDATE statistics SET value=value+?1 WHERE key='bytes'",[bytes.len()as u64])?;}
    Ok(BlobRef{digest,bytes:bytes.len()as u64,kind})
}
fn put_record(db:&Connection,value:&Value,policy:&Policy,b:&mut Budget<'_>)->Result<String>{
    let bytes=record_size(value,b,policy.max_record_bytes)?;let digest=Digest::chunk(ChunkKind::NATIVE,&bytes).to_string();
    let prior:Option<u64>=db.query_row("SELECT bytes FROM records WHERE digest=?1",[&digest],|r|r.get(0)).optional()?;
    if let Some(size)=prior{if size!=bytes.len()as u64{return Err("E_INTEGRITY: task record extent".into());}
        b.charge(size.div_ceil(32)+1,size)?;let prior:Vec<u8>=db.query_row("SELECT payload FROM records WHERE digest=?1",[&digest],|r|r.get(0))?;
        if prior!=bytes{return Err("E_INTEGRITY: existing immutable task record differs".into());}}
    else{space(db,bytes.len()as u64,policy)?;retain_output(bytes.len()as u64,b)?;
        db.execute("INSERT INTO records(digest,bytes,payload) VALUES(?1,?2,?3)",params![digest,bytes.len()as u64,bytes])?;
        db.execute("UPDATE statistics SET value=value+?1 WHERE key='bytes'",[bytes.len()as u64])?;}Ok(digest)
}
fn read_record(db:&Connection,id:&str,policy:&Policy,b:&mut Budget<'_>)->Result<Value>{
    hash(id)?;let size:u64=db.query_row("SELECT bytes FROM records WHERE digest=?1",[id],|r|r.get(0))?;
    if size>policy.max_record_bytes||size>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: retained task record memory".into());}b.charge(size.div_ceil(32)+1,size)?;
    let bytes:Vec<u8>=db.query_row("SELECT payload FROM records WHERE digest=?1",[id],|r|r.get(0))?;
    if bytes.len()as u64!=size||Digest::chunk(ChunkKind::NATIVE,&bytes).to_string()!=id{return Err("E_INTEGRITY: task record digest".into());}
    super::transactions::decode_json_bounded(&bytes,b)
}
fn spec(db:&Connection,record:&TaskState,p:&Policy,b:&mut Budget<'_>)->Result<TaskSpec>{let v:TaskSpec=serde_json::from_value(read_record(db,&record.spec,p,b)?)?;if v.id!=record.id{return Err("E_INTEGRITY: task specification identity".into());}Ok(v)}
fn checkpoint(db:&Connection,record:&TaskState,p:&Policy,b:&mut Budget<'_>)->Result<Checkpoint>{let v:Checkpoint=serde_json::from_value(read_record(db,&record.checkpoint,p,b)?)?;
    if v.protocol!=CHECKPOINT||v.task_spec!=record.spec||v.stage!=record.stage{return Err("E_INTEGRITY: task checkpoint scope".into());}Ok(v)}

fn validate_spec(spec:&TaskSpec,policy:&Policy,b:&mut Budget<'_>)->Result<()>{
    identifier(&spec.id)?;if spec.protocol!=FORMAT{return Err("E_PROTOCOL: durable task specification".into());}spec.resources.validate()?;
    if !spec.resources.within(&policy.capacity)||spec.resources.memory_bytes<=DB_RESERVATION{return Err("E_RESOURCE_EXHAUSTED: task reservation exceeds host capacity".into());}
    if spec.pins.is_empty()||spec.pins.len()>policy.max_dependencies as usize||spec.dependencies.len()>policy.max_dependencies as usize||spec.streams.is_empty()||spec.streams.len()>4096{return Err("E_RESOURCE_EXHAUSTED: task dependency/seed extent".into());}
    let mut pins=BTreeSet::new();for pin in &spec.pins{b.charge(1,0)?;crate::neutral::NamespaceId::from_str(&pin.namespace)?;hash(&pin.revision)?;hash(&pin.manifest)?;
        if pin.roots.is_empty()||pin.roots.len()>policy.max_dependencies as usize||!pins.insert((&pin.namespace,&pin.revision)){return Err("E_DEPENDENCY: exact unique task revision pins and closure roots".into());}for root in &pin.roots{b.charge(1,0)?;hash(root)?;}}
    if !spec.pins.iter().any(|pin|pin.namespace==spec.entry.namespace&&pin.revision==spec.entry.revision&&pin.roots.contains(&spec.entry.closure)){return Err("E_DEPENDENCY: task entry is not in its owned pinned closure".into());}
    crate::neutral::SemanticId::from_str(&spec.entry.mechanism)?;for value in [&spec.entry.body,&spec.entry.contract,&spec.entry.closure]{hash(value)?;}
    if spec.entry.operation.is_empty()||spec.entry.operation.len()>4096{return Err("E_TYPE: task exported operation".into());}
    let mut dependencies=BTreeSet::new();for dependency in &spec.dependencies{identifier(&dependency.task)?;hash(&dependency.spec)?;
        if dependency.task==spec.id||!dependencies.insert(&dependency.task){return Err("E_DEPENDENCY: repeated or reflexive task dependency".into());}if let Some(hash_value)=&dependency.checkpoint{hash(hash_value)?;}}
    for(name,stream)in &spec.streams{identifier(name)?;crate::native_session::decode_hex::<32>(&stream.seed)?;}
    if spec.numeric_policy.is_null(){return Err("E_TYPE: explicit task numerical policy".into());}
    if spec.continuation_protocol.as_deref().is_some_and(|s|s!="asterion.continuation/1"&&s!=HOST_COLLECTION_PROTOCOL){return Err("E_CAPABILITY: explicit file or host collection continuation protocol".into());}
    if let Some(rebase)=&spec.rebase{identifier(&rebase.task)?;hash(&rebase.spec)?;hash(&rebase.checkpoint)?;if rebase.reason.is_empty(){return Err("E_REBASE: explicit rebase reason".into());}}
    Ok(())
}

fn resolved_dependencies(db:&Connection,spec:&TaskSpec,previous:&Checkpoint,policy:&Policy,b:&mut Budget<'_>)->Result<Option<BTreeMap<String,String>>>{
    let mut result=BTreeMap::new();for dependency in &spec.dependencies{b.charge(1,0)?;let Some(record)=state(db,&dependency.task)? else{return Ok(None)};
        if record.spec!=dependency.spec{return Err("E_STALE: task dependency specification changed".into());}
        if matches!(record.status.as_str(),"cancelled"|"invalidated"|"cancel_requested"|"invalidate_requested"|"failed"){return Err("E_DEPENDENCY_INVALIDATED: upstream task cannot authorize promotion".into());}
        let pin=if let Some(stage)=dependency.stage{
            db.query_row("SELECT checkpoint FROM checkpoints WHERE task=?1 AND stage=?2",params![dependency.task,stage],|r|r.get::<_,String>(0)).optional()?
        }else if record.status=="completed"{Some(record.checkpoint.clone())}else{None};
        let Some(pin)=pin else{return Ok(None)};if dependency.checkpoint.as_ref().is_some_and(|expected|*expected!=pin){return Err("E_STALE: required dependency checkpoint differs".into());}
        if previous.dependency_fingerprints.get(&dependency.task).is_some_and(|old|*old!=pin){return Err("E_REBASE_REQUIRED: resumed dependency checkpoint changed".into());}
        // Verify bytes and scope, not merely a database key that names them.
        let checkpoint:Checkpoint=serde_json::from_value(read_record(db,&pin,policy,b)?)?;
        if checkpoint.task_spec!=dependency.spec||dependency.stage.is_some_and(|stage|checkpoint.stage!=stage){return Err("E_INTEGRITY: dependency checkpoint scope".into());}
        result.insert(dependency.task.clone(),pin);
    }Ok(Some(result))
}
fn dependency_health(db:&Connection,id:&str,policy:&Policy,b:&mut Budget<'_>)->Result<Option<String>>{
    let mut pending=std::collections::VecDeque::from([id.to_owned()]);let mut seen=BTreeSet::new();
    while let Some(id)=pending.pop_front(){b.charge(1,0)?;if !seen.insert(id.clone()){continue;}
        if seen.len()>policy.max_tasks as usize||(seen.len()+pending.len())as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: dependency cancellation frontier".into());}
        let current=required_state(db,&id)?;if matches!(current.status.as_str(),"failed"|"cancelled"|"invalidated"|"cancel_requested"|"invalidate_requested"){return Ok(Some(id));}
        if source_revoked(db,&id)?{return Ok(Some(id));}
        let mut statement=db.prepare("SELECT dependency,spec FROM dependencies WHERE task=?1 ORDER BY dependency")?;
        let rows=statement.query_map([&id],|row|Ok((row.get::<_,String>(0)?,row.get::<_,String>(1)?)))?;
        for row in rows{b.charge(1,0)?;let(dependency,pin)=row?;let parent=required_state(db,&dependency)?;
            if parent.ordinal>=current.ordinal||parent.spec!=pin{return Err("E_INTEGRITY: durable task dependency order or pin".into());}
            if (seen.len()+pending.len()+1)as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: dependency cancellation frontier".into());}
            if !seen.contains(&dependency){pending.push_back(dependency);}
        }
    }Ok(None)
}
fn event(db:&Connection,id:&str,kind:&str,body:Value,p:&Policy,b:&mut Budget<'_>)->Result<String>{
    let record=put_record(db,&json!({"task":id,"kind":kind,"body":body}),p,b)?;
    db.execute("INSERT INTO events(task,record) VALUES(?1,?2)",params![id,record])?;Ok(record)
}
fn stored_resources(db:&Connection)->Result<(u64,Resources)>{Ok(db.query_row(
    "SELECT COUNT(*),COALESCE(SUM(work),0),COALESCE(SUM(memory),0),COALESCE(SUM(read_bytes),0),COALESCE(SUM(output_bytes),0),COALESCE(SUM(wall),0),COALESCE(SUM(cpu),0) FROM tasks WHERE status IN ('running','pause_requested','cancel_requested','invalidate_requested')",[],|r|Ok((r.get(0)?,Resources{work:r.get(1)?,memory_bytes:r.get(2)?,read_bytes:r.get(3)?,output_bytes:r.get(4)?,wall_nanos:r.get(5)?,cpu_nanos:r.get(6)?})))?)}

pub struct Journal{root:PathBuf,db:Connection,storage:bounded_store::Registration,policy:Policy,writable:bool}
pub struct RunLease{lock:File,root:PathBuf,pub call:StageCall,worker:String}
impl Drop for RunLease{fn drop(&mut self){let _=FileExt::unlock(&self.lock);}}
impl Journal{
    pub fn open(root:impl AsRef<Path>,policy:Policy,writable:bool,b:&mut Budget<'_>)->Result<Self>{
        policy.validate()?;b.check()?;if b.limits.memory_bytes<=DB_RESERVATION{return Err("E_RESOURCE_EXHAUSTED: native scheduler connection reservation".into());}
        let root=root.as_ref();if writable{std::fs::create_dir_all(root)?;std::fs::create_dir_all(root.join("leases"))?;}
        let flags=if writable{OpenFlags::SQLITE_OPEN_READ_WRITE|OpenFlags::SQLITE_OPEN_CREATE}else{OpenFlags::SQLITE_OPEN_READ_ONLY};
        let storage=bounded_store::Registration::new(root,Some(policy.max_store_bytes),writable)?;
        let db=storage.connect(flags)?;db.busy_timeout(std::time::Duration::from_millis(0))?;
        use rusqlite::limits::Limit;
        // Bound both writable and recovery readers before any schema work.
        let row_max=i32::try_from(policy.max_record_bytes.max(BLOB_BYTES as u64)+65536)?;
        crate::restrict_sqlite(&db,Limit::SQLITE_LIMIT_LENGTH,row_max)?;
        crate::restrict_sqlite(&db,Limit::SQLITE_LIMIT_SQL_LENGTH,65536)?;
        crate::restrict_sqlite(&db,Limit::SQLITE_LIMIT_EXPR_DEPTH,64)?;
        db.pragma_update(None,"foreign_keys",true)?;db.pragma_update(None,"trusted_schema",false)?;db.pragma_update(None,"cache_size",-2048i64)?;db.pragma_update(None,"temp_store","FILE")?;
        db.pragma_update(None,"mmap_size",0i64)?;
        if writable{
            db.pragma_update(None,"journal_mode","WAL")?;db.pragma_update(None,"synchronous","FULL")?;
            db.pragma_update(None,"wal_autocheckpoint",128u64)?;db.pragma_update(None,"journal_size_limit",policy.max_store_bytes/8)?;
            let page:u64=db.pragma_query_value(None,"page_size",|r|r.get(0))?;let pages=storage.main_limit()/page;db.pragma_update(None,"max_page_count",pages)?;
            if db.pragma_query_value(None,"max_page_count",|r|r.get::<_,u64>(0))?>pages{return Err("E_RESOURCE_EXHAUSTED: retained SQLite pages exceed the admitted checkpoint reserve".into());}
            db.execute_batch("CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY,value TEXT NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS statistics(key TEXT PRIMARY KEY,value INTEGER NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS records(digest TEXT PRIMARY KEY CHECK(length(digest)=64),bytes INTEGER NOT NULL CHECK(bytes>=0 AND bytes=length(payload)),payload BLOB NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS blobs(digest TEXT PRIMARY KEY CHECK(length(digest)=64),kind INTEGER NOT NULL,bytes INTEGER NOT NULL CHECK(bytes>=0 AND bytes<=262144 AND bytes=length(payload)),payload BLOB NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY CHECK(length(id) BETWEEN 1 AND 160),spec TEXT NOT NULL CHECK(length(spec)=64),ordinal INTEGER UNIQUE NOT NULL CHECK(ordinal>=0),priority INTEGER NOT NULL,status TEXT NOT NULL CHECK(status IN ('queued','running','paused','completed','failed','cancelled','invalidated','pause_requested','cancel_requested','invalidate_requested')),checkpoint TEXT NOT NULL CHECK(length(checkpoint)=64),
                    stage INTEGER NOT NULL CHECK(stage>=0),fence INTEGER NOT NULL CHECK(fence>=0),worker TEXT CHECK(worker IS NULL OR length(worker) BETWEEN 1 AND 160),claim TEXT CHECK(claim IS NULL OR length(claim)=64),reason TEXT CHECK(reason IS NULL OR length(reason)=64),work INTEGER NOT NULL DEFAULT 0,memory INTEGER NOT NULL DEFAULT 0,read_bytes INTEGER NOT NULL DEFAULT 0,output_bytes INTEGER NOT NULL DEFAULT 0,wall INTEGER NOT NULL DEFAULT 0,cpu INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS queue ON tasks(status,priority DESC,ordinal,id);
                CREATE TABLE IF NOT EXISTS dependencies(task TEXT NOT NULL,dependency TEXT NOT NULL,spec TEXT NOT NULL,stage INTEGER,checkpoint TEXT,PRIMARY KEY(task,dependency)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS dependents ON dependencies(dependency,task);
                CREATE TABLE IF NOT EXISTS pins(task TEXT NOT NULL,namespace TEXT NOT NULL,revision TEXT NOT NULL,manifest TEXT NOT NULL,PRIMARY KEY(task,namespace,revision)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS pin_users ON pins(namespace,revision,task);
                CREATE TABLE IF NOT EXISTS source_revocations(namespace TEXT NOT NULL,revision TEXT NOT NULL,record TEXT NOT NULL,PRIMARY KEY(namespace,revision)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS checkpoints(task TEXT NOT NULL,stage INTEGER NOT NULL,checkpoint TEXT NOT NULL,claim TEXT,PRIMARY KEY(task,stage)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS calls(key TEXT PRIMARY KEY,scope TEXT NOT NULL,record TEXT NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS call_observations(key TEXT NOT NULL,record TEXT NOT NULL,PRIMARY KEY(key,record)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS call_conflicts(key TEXT NOT NULL,prior TEXT NOT NULL,record TEXT NOT NULL,PRIMARY KEY(key,prior,record)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS live_projection_calls(key TEXT PRIMARY KEY,owner_file TEXT NOT NULL,target TEXT NOT NULL,record TEXT NOT NULL) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS live_projection_targets ON live_projection_calls(owner_file,target,key);
                CREATE TABLE IF NOT EXISTS live_projection_observations(key TEXT PRIMARY KEY,record TEXT NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS live_projection_conflicts(key TEXT PRIMARY KEY,original TEXT NOT NULL,record TEXT NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS live_projection_transitions(transition TEXT PRIMARY KEY,record TEXT NOT NULL) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS events(sequence INTEGER PRIMARY KEY,task TEXT NOT NULL,record TEXT NOT NULL);
                INSERT OR IGNORE INTO meta(key,value) VALUES('schema','asterion.task-journal/1');
                INSERT OR IGNORE INTO statistics(key,value) VALUES('bytes',0),('tasks',0),('next_ordinal',0);")?;
        }
        let version:String=db.query_row("SELECT value FROM meta WHERE key='schema'",[],|r|r.get(0))?;if version!="asterion.task-journal/1"{return Err("E_PROTOCOL: durable scheduler journal".into());}
        b.charge(64,0)?;Ok(Self{root:storage.root().to_path_buf(),db,storage,policy,writable})
    }
    fn write<T>(&mut self,b:&mut Budget<'_>,action:impl FnOnce(&Transaction<'_>,&Policy,&Path,&mut Budget<'_>)->Result<T>)->Result<T>{
        if !self.writable{return Err("E_PERMISSION: scheduler journal write capability".into());}b.check()?;
        (||->Result<T>{let transaction=self.db.transaction_with_behavior(TransactionBehavior::Immediate)?;
            let result=action(&transaction,&self.policy,&self.root,b)?;b.check()?;
            let used:u64=transaction.query_row("SELECT value FROM statistics WHERE key='bytes'",[],|r|r.get(0))?;
            if used>self.policy.max_store_bytes{return Err("E_RESOURCE_EXHAUSTED: retained task bytes".into());}
            // This is the last reversible edge. Any observed cancellation
            // rolls back staged blobs, receipt, checkpoint and task head.
            b.check()?;transaction.commit()?;Ok(result)
        })().map_err(storage_error)
    }
    pub fn storage(&self,b:&mut Budget<'_>)->Result<Value>{b.charge(4096,0)?;let result=self.storage.describe()?;b.output(&result)?;Ok(result)}
    pub fn submit(&mut self,specification:TaskSpec,a:&dyn Admission,b:&mut Budget<'_>)->Result<TaskState>{
        self.submit_with_inputs(specification,&[],a,b)
    }
    pub fn submit_with_inputs(&mut self,specification:TaskSpec,inputs:&[SourceFile],a:&dyn Admission,b:&mut Budget<'_>)->Result<TaskState>{
        validate_spec(&specification,&self.policy,b)?;
        if specification.resident_bytes()?.checked_mul(4).and_then(|n|n.checked_add(DB_RESERVATION)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: submission and canonical task projection memory".into());}
        // An unavailable source is durable pending work, not a fictional
        // success and not a reason to lose an unattended collection entry.
        let admission_error=a.validate(&specification,None,b).err().map(|error|error.to_string());b.check()?;
        self.write(b,|db,policy,_,b|{
            let value=serde_json::to_value(&specification)?;let spec_hash=put_record(db,&value,policy,b)?;
            if let Some(old)=state(db,&specification.id)?{if old.spec!=spec_hash{return Err("E_CONFLICT: task idempotence key reused for different work".into());}return Ok(old);}
            let count:u64=db.query_row("SELECT value FROM statistics WHERE key='tasks'",[],|r|r.get(0))?;let ordinal:u64=db.query_row("SELECT value FROM statistics WHERE key='next_ordinal'",[],|r|r.get(0))?;
            b.charge(1,0)?;if count>=policy.max_tasks||ordinal>=i64::MAX as u64{return Err("E_RESOURCE_EXHAUSTED: task queue capacity".into());}
            // Dependencies must already exist. That gives every edge a smaller
            // immutable submission ordinal and makes cycles impossible.
            for dependency in &specification.dependencies{let prior=required_state(db,&dependency.task)?;if prior.spec!=dependency.spec{return Err("E_STALE: submitted dependency specification".into());}}
            if let Some(rebase)=&specification.rebase{let previous=required_state(db,&rebase.task)?;if previous.spec!=rebase.spec||previous.checkpoint!=rebase.checkpoint{return Err("E_REBASE: exact prior checkpoint required".into());}
                let old_spec=spec(db,&previous,policy,b)?;let old_checkpoint=checkpoint(db,&previous,policy,b)?;a.rebase(&old_spec,&old_checkpoint,&specification,b)?;}
            let mut input_records=Vec::new();let mut input_names=BTreeSet::new();
            if inputs.len()>policy.max_dependencies as usize{return Err("E_RESOURCE_EXHAUSTED: captured original source count".into());}
            for input in inputs{
                use std::io::Read;
                if input.name.is_empty()||input.name.len()>4096||!input_names.insert(&input.name)||input.role.is_empty()||input.media_type.is_empty(){return Err("E_IDENTITY: unique original input identities".into());}
                let mut file=File::open(&input.path)?;if !file.metadata()?.is_file()||file.metadata()?.len()!=input.bytes{return Err("E_STALE: captured source file changed extent".into());}
                let receipt=put_record(db,&input.receipt,policy,b)?;let mut chunks=Vec::new();let mut hash=Sha256::new();let mut count=0u64;let mut block=vec![0u8;BLOB_BYTES];
                while count<input.bytes{let length=usize::try_from((input.bytes-count).min(BLOB_BYTES as u64))?;b.charge(length as u64+1,length as u64)?;
                    file.read_exact(&mut block[..length])?;count=count.checked_add(length as u64).ok_or("E_LIMIT: actual input byte extent")?;
                    hash.update(&block[..length]);chunks.push(put_blob(db,ChunkKind::NATIVE.0,&block[..length],policy,b)?);
                    if chunks.len()as u64*256>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: original source chunk descriptors".into());}
                }
                if count!=input.bytes||file.metadata()?.len()!=count{return Err("E_STALE: original source extent changed during capture".into());}
                input_records.push(put_record(db,&serde_json::to_value(Artifact{name:input.name.clone(),role:input.role.clone(),media_type:input.media_type.clone(),
                    bytes:count,sha256:format!("{:x}",hash.finalize()),chunks,receipt})?,policy,b)?);
            }
            let receipt=put_record(db,&json!({"kind":"submitted","task":specification.id,"spec":spec_hash,"productAcceptance":false,"admissionError":admission_error,"capturedInputs":input_records}),policy,b)?;
            let cp=Checkpoint{protocol:CHECKPOINT.into(),task_spec:spec_hash.clone(),stage:0,previous:None,phase:if specification.rebase.is_some(){"revalidate"}else{"start"}.into(),
                native_state:Value::Null,continuation:Value::Null,streams:specification.streams.clone(),dependency_fingerprints:BTreeMap::new(),artifacts:input_records,receipt:receipt.clone(),
                numeric_policy:digest("task-numeric-policy",&specification.numeric_policy)?,execution_status:"pending".into()};
            let cp_hash=put_record(db,&serde_json::to_value(cp)?,policy,b)?;
            let status=if admission_error.is_some(){"paused"}else{"queued"};
            db.execute("INSERT INTO tasks(id,spec,ordinal,priority,status,checkpoint,stage,fence,reason) VALUES(?1,?2,?3,?4,?5,?6,0,0,?7)",params![specification.id,spec_hash,ordinal,specification.priority,status,cp_hash,admission_error.as_ref().map(|_|receipt.as_str())])?;
            db.execute("UPDATE statistics SET value=value+1 WHERE key IN ('tasks','next_ordinal')",[])?;
            db.execute("INSERT INTO checkpoints(task,stage,checkpoint) VALUES(?1,0,?2)",params![specification.id,cp_hash])?;
            for dependency in &specification.dependencies{db.execute("INSERT INTO dependencies(task,dependency,spec,stage,checkpoint) VALUES(?1,?2,?3,?4,?5)",params![specification.id,dependency.task,dependency.spec,dependency.stage,dependency.checkpoint])?;}
            for pin in &specification.pins{db.execute("INSERT INTO pins(task,namespace,revision,manifest) VALUES(?1,?2,?3,?4)",params![specification.id,pin.namespace,pin.revision,pin.manifest])?;}
            if source_revoked(db,&specification.id)?{let receipt=event(db,&specification.id,"source_invalidated",json!({"reason":"an exact source pin was already withdrawn for this journal"}),policy,b)?;
                db.execute("UPDATE tasks SET status='invalidated',reason=?2 WHERE id=?1",params![specification.id,receipt])?;}
            db.execute("INSERT INTO events(task,record) VALUES(?1,?2)",params![specification.id,receipt])?;required_state(db,&specification.id)
        })
    }
    pub fn state(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{b.charge(1,0)?;let record=required_state(&self.db,id)?;let specification=spec(&self.db,&record,&self.policy,b)?;let cp=checkpoint(&self.db,&record,&self.policy,b)?;
        let dependencies=resolved_dependencies(&self.db,&specification,&cp,&self.policy,b);
        let dependency_state=match dependencies{Ok(Some(pins))=>json!({"status":"available","fingerprints":pins}),Ok(None)=>json!({"status":"pending"}),Err(error)=>json!({"status":"invalidated","error":error.to_string()})};
        let boundary=if specification.continuation_protocol.as_deref()==Some(HOST_COLLECTION_PROTOCOL){"explicit authenticated host collection phase around the file-owned constructor; no serialized VM stack"}else{"explicit file-owned stage boundary; no serialized VM stack"};
        let value=json!({"task":record,"checkpoint":cp,"dependencies":dependency_state,"productAcceptance":"not established by the scheduler","continuationSemantics":boundary});b.output(&value)?;Ok(value)
    }
    pub fn specification(&self,id:&str,b:&mut Budget<'_>)->Result<TaskSpec>{b.charge(1,0)?;spec(&self.db,&required_state(&self.db,id)?,&self.policy,b)}
    /// Resolve absence separately from corrupt/unavailable durable state.
    /// The caller must enforce the actual receiver/caller authority.
    pub(crate) fn lookup_specification(&self,id:&str,b:&mut Budget<'_>)->Result<Option<TaskSpec>>{
        identifier(id)?;b.charge(1,0)?;
        state(&self.db,id)?.map(|record|spec(&self.db,&record,&self.policy,b)).transpose()
    }
    pub fn list(&self,after:Option<u64>,limit:u32,b:&mut Budget<'_>)->Result<Value>{
        if limit==0||limit>self.policy.queue_scan{return Err("E_RESOURCE_EXHAUSTED: scheduler page size".into());}b.charge(u64::from(limit)+1,0)?;
        let mut query=self.db.prepare("SELECT id,ordinal FROM tasks WHERE ordinal>?1 ORDER BY ordinal LIMIT ?2")?;
        let rows=query.query_map(params![after.map(i64::try_from).transpose()?.unwrap_or(-1),u64::from(limit)+1],|row|Ok((row.get::<_,String>(0)?,row.get::<_,u64>(1)?)))?;
        let mut values=Vec::new();let mut next=None;let mut held=0u64;for row in rows{let(id,ordinal)=row?;if values.len()==limit as usize{break;}
            let value=serde_json::to_value(required_state(&self.db,&id)?)?;held=held.checked_add(crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: task page memory")?;
            next=Some(ordinal);values.push(value);
        }let result=json!({"tasks":values,"after":next,"order":"immutable submission ordinal"});b.output(&result)?;Ok(result)
    }
    pub fn claim(&mut self,worker:&str,after:Option<QueueCursor>,a:&dyn Admission,b:&mut Budget<'_>)->Result<ClaimAttempt>{
        self.claim_selected(worker,after,None,a,b)
    }
    /// A selected user action may advance only its own task, even when a
    /// higher-priority unrelated task shares this authorized journal.
    pub fn claim_task(&mut self,worker:&str,id:&str,a:&dyn Admission,b:&mut Budget<'_>)->Result<ClaimAttempt>{
        identifier(id)?;self.claim_selected(worker,None,Some(id),a,b)
    }
    fn claim_selected(&mut self,worker:&str,after:Option<QueueCursor>,selected:Option<&str>,a:&dyn Admission,b:&mut Budget<'_>)->Result<ClaimAttempt>{
        identifier(worker)?;
        self.write(b,|db,policy,root,b|{
            let(running,reserved)=stored_resources(db)?;b.charge(running+1,0)?;
            if running>=policy.max_running{return Ok(ClaimAttempt{lease:None,after,pending:vec![json!({"reason":"running_capacity","running":running})]});}
            let mut query=db.prepare("SELECT id,priority,ordinal FROM tasks WHERE status='queued' AND (?5 IS NULL OR id=?5) AND (?1=1 OR priority<?2 OR (priority=?2 AND ordinal>?3)) ORDER BY priority DESC,ordinal,id LIMIT ?4")?;
            if u64::from(policy.queue_scan)*1024>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: task queue page reservation".into());}
            let entries=query.query_map(params![if after.is_none(){1i64}else{0},after.as_ref().map_or(i32::MAX,|v|v.priority),after.as_ref().map_or(0,|v|v.ordinal),policy.queue_scan,selected],|r|Ok((r.get::<_,String>(0)?,r.get::<_,i32>(1)?,r.get::<_,u64>(2)?)))?.collect::<std::result::Result<Vec<_>,_>>()?;
            drop(query);let mut pending=Vec::new();let mut cursor=after;
            for(id,priority,ordinal)in entries{
                b.charge(1,0)?;cursor=Some(QueueCursor{priority,ordinal});let current=required_state(db,&id)?;let specification=spec(db,&current,policy,b)?;let prior=checkpoint(db,&current,policy,b)?;
                if !reserved.plus(&specification.resources)?.within(&policy.capacity){pending.push(json!({"task":id,"reason":"resource_reservation"}));continue;}
                if let Some(invalidated)=dependency_health(db,&id,policy,b)?{
                    let reason=event(db,&id,"dependency_invalidated",json!({"upstream":invalidated}),policy,b)?;
                    db.execute("UPDATE tasks SET status='invalidated',reason=?2 WHERE id=?1",params![id,reason])?;pending.push(json!({"task":id,"reason":"dependency_invalidated"}));continue;
                }
                let Some(dependencies)=resolved_dependencies(db,&specification,&prior,policy,b)? else{pending.push(json!({"task":id,"reason":"dependency_pending"}));continue;};
                if let Err(error)=collection::live(db,&specification).and_then(|_|a.validate(&specification,Some(&prior),b)){
                    let reason=event(db,&id,"admission_pending",json!({"error":error.to_string()}),policy,b)?;
                    db.execute("UPDATE tasks SET status='paused',reason=?2 WHERE id=?1",params![id,reason])?;pending.push(json!({"task":id,"reason":"admission_pending","error":error.to_string()}));continue;
                }
                let lock=lease_file(root,&id)?;
                match FileExt::try_lock_exclusive(&lock){Ok(())=>{},Err(error)if contended(&error)=>{pending.push(json!({"task":id,"reason":"live_execution_lease"}));continue;},Err(error)=>return Err(error.into())}
                let stage=current.stage.checked_add(1).filter(|v|*v<=i64::MAX as u64).ok_or("E_LIMIT: durable task stage")?;
                let fence=current.fence.checked_add(1).filter(|v|*v<=i64::MAX as u64).ok_or("E_LIMIT: task execution fence")?;
                let key=digest("task-stage",&json!({"spec":current.spec,"checkpoint":current.checkpoint,"stage":stage,"dependencies":dependencies}))?;
                let mut artifacts=BTreeMap::new();let mut artifact_memory=0u64;for record in &prior.artifacts{let value=read_record(db,record,policy,b)?;
                    artifact_memory=artifact_memory.checked_add(crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: resumed artifact descriptors")?;
                    let artifact:Artifact=serde_json::from_value(value)?;
                    artifact.validate_layout(b)?;
                    artifacts.insert(record.clone(),artifact);}
                let resources=specification.resources.clone();
                db.execute("UPDATE tasks SET status='running',fence=?2,worker=?3,claim=?4,reason=NULL,work=?5,memory=?6,read_bytes=?7,output_bytes=?8,wall=?9,cpu=?10 WHERE id=?1 AND status='queued'",
                    params![id,fence,worker,key,resources.work,resources.memory_bytes,resources.read_bytes,resources.output_bytes,resources.wall_nanos,resources.cpu_nanos])?;
                event(db,&id,"claimed",json!({"worker":worker,"stage":stage,"fence":fence,"idempotenceKey":key,"checkpoint":current.checkpoint,"reservation":resources}),policy,b)?;
                let call=StageCall{spec:specification,spec_digest:current.spec,prior,checkpoint_digest:current.checkpoint,stage,fence,idempotence_key:key,dependency_fingerprints:dependencies,artifacts,resources};
                if call.host_resident_bytes()?.checked_mul(2).is_none_or(|n|n>call.resources.memory_bytes.min(b.limits.memory_bytes)){return Err("E_RESOURCE_EXHAUSTED: captured task leaves no bounded execution workspace".into());}
                return Ok(ClaimAttempt{lease:Some(RunLease{lock,root:root.to_path_buf(),call,worker:worker.into()}),after:cursor,pending});
            }
            Ok(ClaimAttempt{lease:None,after:cursor,pending})
        })
    }
    fn lease_state(db:&Connection,root:&Path,lease:&RunLease)->Result<TaskState>{
        if root!=lease.root{return Err("E_PERMISSION: run lease belongs to another journal".into());}
        let state=required_state(db,&lease.call.spec.id)?;
        if state.spec!=lease.call.spec_digest||state.fence!=lease.call.fence||state.worker.as_deref()!=Some(lease.worker.as_str())||state.claim.as_deref()!=Some(lease.call.idempotence_key.as_str())||state.checkpoint!=lease.call.checkpoint_digest||!active(&state.status){return Err("E_STALE: execution lease was replaced or completed".into());}Ok(state)
    }
    pub fn validate_claim(&self,call:&StageCall,b:&mut Budget<'_>)->Result<()>{
        Self::validate_claim_in(&self.db,&self.policy,call,b)
    }
    fn validate_claim_in(db:&Connection,policy:&Policy,call:&StageCall,b:&mut Budget<'_>)->Result<()>{
        b.check()?;let current=required_state(db,&call.spec.id)?;
        collection::live(db,&call.spec)?;
        if current.status!="running"||current.spec!=call.spec_digest||current.checkpoint!=call.checkpoint_digest||current.fence!=call.fence||current.claim.as_deref()!=Some(call.idempotence_key.as_str()){
            return Err("E_CANCELLED: current task stage authority was revoked".into());}
        if dependency_health(db,&current.id,policy,b)?.is_some(){return Err("E_DEPENDENCY_INVALIDATED: current task stage dependency".into());}
        if spec(db,&current,policy,b)?!=call.spec||checkpoint(db,&current,policy,b)?!=call.prior{return Err("E_INTEGRITY: captured task stage changed".into());}
        let dependencies=resolved_dependencies(db,&call.spec,&call.prior,policy,b)?.ok_or("E_PENDING: captured task dependencies unavailable")?;
        if dependencies!=call.dependency_fingerprints{return Err("E_REBASE_REQUIRED: current task dependency fingerprints".into());}Ok(())
    }
    pub fn complete(&mut self,lease:&RunLease,outcome:StageOutcome,timing:Timing,a:&dyn Admission,b:&mut Budget<'_>)->Result<TaskState>{
        let call=&lease.call;
        let retained=call.host_resident_bytes()?.checked_add(outcome.resident_bytes()?).ok_or("E_RESOURCE_EXHAUSTED: task completion retention")?;
        let memory=call.resources.memory_bytes.min(b.limits.memory_bytes);
        if retained>memory.saturating_sub(memory/4){return Err("E_RESOURCE_EXHAUSTED: task completion needs retained state plus persistence scratch".into());}
        if outcome.phase.is_empty()||outcome.phase.len()>4096{return Err("E_TYPE: checkpoint phase".into());}
        if outcome.work>call.resources.work||outcome.read_bytes>call.resources.read_bytes||timing.wall_nanos>call.resources.wall_nanos||timing.process_cpu_nanos>call.resources.cpu_nanos||timing.thread_cpu_nanos>call.resources.cpu_nanos{
            return Err("E_RESOURCE_EXHAUSTED: actual stage consumption exceeds its reservation".into());
        }
        if outcome.streams.len()!=call.prior.streams.len()||outcome.streams.iter().any(|(name,current)|call.prior.streams.get(name).is_none_or(|old|old.seed!=current.seed||old.counter>current.counter)){
            return Err("E_INTEGRITY: stage random streams changed identity or moved backwards".into());
        }
        if call.spec.continuation_protocol.is_none()&&(matches!(outcome.status,StageStatus::Yielded|StageStatus::Paused)||!outcome.continuation.is_null()){
            return Err("E_CAPABILITY: mechanism did not declare file-owned stage continuation".into());
        }
        if outcome.retained_artifacts.iter().any(|id|!call.artifacts.contains_key(id)){return Err("E_PERMISSION: checkpoint retains an undeclared artifact".into());}
        let output_bytes=outcome.outputs.iter().try_fold(0u64,|sum,value|->Result<u64>{sum.checked_add(value.extent()?).ok_or_else(||"E_LIMIT: task output extent".into())})?;
        let inline_bytes=outcome.outputs.iter().try_fold(0u64,|sum,value|sum.checked_add(value.bytes.len()as u64).ok_or("E_LIMIT: inline task output extent"))?;
        if output_bytes>call.resources.output_bytes||inline_bytes>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: stage output reservation".into());}
        for output in &outcome.outputs{if let Some(stream)=&output.stream{stream.authorize(call,&output.receipt)?;}}
        // Both actual captured states remain owned while source validation,
        // indexing, blob I/O and the checkpoint transaction are in flight.
        b.with_memory_cap(memory-retained,|b|{
        a.outcome(call,&outcome,b)?;
        self.write(b,|db,policy,root,b|{
            let current=Self::lease_state(db,root,lease)?;
            collection::live(db,&call.spec)?;
            if current.status!="running"{return Err("E_CANCELLED: stage output promotion was revoked".into());}
            if spec(db,&current,policy,b)?!=call.spec||checkpoint(db,&current,policy,b)?!=call.prior{return Err("E_INTEGRITY: execution lease's immutable specification or checkpoint changed".into());}
            if dependency_health(db,&current.id,policy,b)?.is_some(){return Err("E_DEPENDENCY_INVALIDATED: stage output promotion was revoked".into());}
            a.validate(&call.spec,Some(&call.prior),b)?;
            let resolved=resolved_dependencies(db,&call.spec,&call.prior,policy,b)?.ok_or("E_PENDING: checkpoint dependencies unavailable")?;
            if resolved!=call.dependency_fingerprints{return Err("E_REBASE_REQUIRED: stage dependency fingerprints changed".into());}
            let mut artifact_records=outcome.retained_artifacts.iter().cloned().collect::<Vec<_>>();let mut names=BTreeSet::new();
            for artifact in &outcome.outputs{
                if artifact.name.is_empty()||artifact.name.len()>4096||artifact.role.is_empty()||artifact.media_type.is_empty()||!names.insert(&artifact.name){return Err("E_TYPE: unique bounded stage output identities and roles".into());}
                let receipt=put_record(db,&artifact.receipt,policy,b)?;let mut chunks=Vec::new();
                let sha256=if let Some(stream)=&artifact.stream{
                    // Import only the authenticated codec's immutable spool.
                    // Every actual byte is hashed again inside this transaction;
                    // a failed check rolls back both references and publication.
                    stream.visit(b,|bytes,b|{chunks.push(put_blob(db,ChunkKind::NATIVE.0,bytes,policy,b)?);Ok(())})?;
                    stream.sha256().to_owned()
                }else{for bytes in artifact.bytes.chunks(BLOB_BYTES){chunks.push(put_blob(db,ChunkKind::NATIVE.0,bytes,policy,b)?);}
                    b.charge((artifact.bytes.len()as u64).div_ceil(32)+1,0)?;
                    format!("{:x}",Sha256::digest(&artifact.bytes))};
                let record=Artifact{name:artifact.name.clone(),role:artifact.role.clone(),media_type:artifact.media_type.clone(),bytes:artifact.extent()?,sha256,chunks,receipt};
                artifact_records.push(put_record(db,&serde_json::to_value(record)?,policy,b)?);
            }
            let receipt=put_record(db,&json!({"task":current.id,"spec":current.spec,"stage":call.stage,"idempotenceKey":call.idempotence_key,"fence":call.fence,
                "actual":outcome.receipt,"timing":timing,"work":outcome.work,"readBytes":outcome.read_bytes,"outputBytes":output_bytes,"pure":outcome.pure,
                "persistence":{"work":b.work,"readBytes":b.read_bytes,"streamedBytesRehashedBeforePublication":true},
                "nativeSourcePins":call.spec.pins,"dependencies":call.dependency_fingerprints,"acceptance":"owned operation receipts; scheduler does not certify product quality"}),policy,b)?;
            let cp=Checkpoint{protocol:CHECKPOINT.into(),task_spec:current.spec.clone(),stage:call.stage,previous:Some(current.checkpoint.clone()),phase:outcome.phase,
                native_state:outcome.native_state,continuation:outcome.continuation,streams:outcome.streams,dependency_fingerprints:resolved,artifacts:artifact_records,
                receipt:receipt.clone(),numeric_policy:call.prior.numeric_policy.clone(),execution_status:outcome.status.name().into()};
            let cp_hash=put_record(db,&serde_json::to_value(&cp)?,policy,b)?;
            db.execute("INSERT INTO checkpoints(task,stage,checkpoint,claim) VALUES(?1,?2,?3,?4)",params![current.id,call.stage,cp_hash,call.idempotence_key])?;
            let status=match outcome.status{StageStatus::Yielded=>"queued",StageStatus::Paused=>"paused",StageStatus::Completed=>"completed",StageStatus::Failed=>"failed"};
            db.execute("UPDATE tasks SET status=?2,checkpoint=?3,stage=?4,worker=NULL,claim=NULL,reason=NULL,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",
                params![current.id,status,cp_hash,call.stage])?;
            db.execute("INSERT INTO events(task,record) VALUES(?1,?2)",params![current.id,receipt])?;
            required_state(db,&current.id)
        })
        })
    }
    pub fn interrupt(&mut self,id:&str,action:&str,reason:&Value,cascade:bool,b:&mut Budget<'_>)->Result<Value>{
        identifier(id)?;if !matches!(action,"pause"|"cancel"|"invalidate"){return Err("E_TYPE: task interruption".into());}
        if action!="pause"&&!cascade{return Err("E_PERMISSION: cancellation and invalidation must revoke dependent promotion".into());}
        self.write(b,|db,policy,_,b|{
            required_state(db,id)?;let mut pending=std::collections::VecDeque::from([id.to_owned()]);let mut seen=BTreeSet::new();
            while let Some(task)=pending.pop_front(){b.charge(1,0)?;if !seen.insert(task.clone()){continue;}
                if seen.len()>policy.max_tasks as usize||(seen.len()+pending.len())as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: interruption dependency frontier".into());}
                let current=required_state(db,&task)?;
                let requested=if task==id{action}else{"invalidate"};
                if !terminal(&current.status)||requested!="pause"{
                    let status=match(requested,active(&current.status)){("pause",true)=>"pause_requested",("pause",false)=>"paused",("cancel",true)=>"cancel_requested",("cancel",false)=>"cancelled",(_,true)=>"invalidate_requested",(_,false)=>"invalidated"};
                    let reason_hash=event(db,&task,requested,json!({"origin":id,"reason":reason,"checkpoint":current.checkpoint,"fence":current.fence}),policy,b)?;
                    db.execute("UPDATE tasks SET status=?2,reason=?3 WHERE id=?1",params![task,status,reason_hash])?;
                }
                if cascade&&requested!="pause"{
                    let mut query=db.prepare("SELECT task FROM dependencies WHERE dependency=?1 ORDER BY task")?;let rows=query.query_map([&task],|r|r.get::<_,String>(0))?;
                    for row in rows{b.charge(1,0)?;let next=row?;if (seen.len()+pending.len()+1)as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: interruption frontier".into());}if !seen.contains(&next){pending.push_back(next);}}
                }
            }
            Ok(json!({"task":id,"action":action,"affected":seen.len(),"outputPromotionRevoked":action!="pause"||active(&required_state(db,id)?.status),"state":required_state(db,id)?}))
        })
    }
    /// Explicit host withdrawal of one immutable source pin. A new file head
    /// alone does not call this operation: historical authority stays separate.
    /// The common transaction revokes all current dependents before returning,
    /// and the durable pin record prevents later submissions from bypassing it.
    pub fn invalidate_source(&mut self,namespace:&str,revision:&str,reason:&Value,b:&mut Budget<'_>)->Result<Value>{
        crate::neutral::NamespaceId::from_str(namespace)?;hash(revision)?;
        self.write(b,|db,policy,_,b|{
            let record=put_record(db,&json!({"kind":"task-source-withdrawal","namespace":namespace,"revision":revision,"reason":reason}),policy,b)?;
            db.execute("INSERT INTO source_revocations(namespace,revision,record) VALUES(?1,?2,?3) ON CONFLICT(namespace,revision) DO UPDATE SET record=excluded.record",params![namespace,revision,record])?;
            let mut query=db.prepare("SELECT task FROM pins WHERE namespace=?1 AND revision=?2 ORDER BY task")?;
            let mut pending=std::collections::VecDeque::new();for row in query.query_map(params![namespace,revision],|r|r.get::<_,String>(0))?{
                b.charge(1,0)?;if (pending.len()as u64).checked_add(1).and_then(|n|n.checked_mul(512)).is_none_or(|n|n>b.limits.memory_bytes/8){return Err("E_RESOURCE_EXHAUSTED: exact source withdrawal frontier".into());}pending.push_back(row?);
            }drop(query);let mut seen=BTreeSet::new();
            while let Some(task)=pending.pop_front(){b.charge(1,0)?;if !seen.insert(task.clone()){continue;}
                if seen.len()>policy.max_tasks as usize||(seen.len()+pending.len())as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: source withdrawal dependency frontier".into());}
                let current=required_state(db,&task)?;let status=if active(&current.status){"invalidate_requested"}else{"invalidated"};
                let event=event(db,&task,"source_invalidated",json!({"sourceWithdrawal":record,"namespace":namespace,"revision":revision,"checkpoint":current.checkpoint,"reason":reason}),policy,b)?;
                db.execute("UPDATE tasks SET status=?2,reason=?3 WHERE id=?1",params![task,status,event])?;
                let mut dependents=db.prepare("SELECT task FROM dependencies WHERE dependency=?1 ORDER BY task")?;
                for row in dependents.query_map([&task],|r|r.get::<_,String>(0))?{b.charge(1,0)?;let next=row?;
                    if (seen.len()+pending.len()+1)as u64*512>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: source withdrawal dependency frontier".into());}if !seen.contains(&next){pending.push_back(next);}}
            }
            Ok(json!({"namespace":namespace,"revision":revision,"record":record,"affected":seen.len(),"outputPromotionRevoked":true,"futureSubmissionsBlocked":true,"historicalBytesRetained":true}))
        })
    }
    pub fn resume(&mut self,id:&str,a:&dyn Admission,b:&mut Budget<'_>)->Result<TaskState>{
        self.write(b,|db,policy,_,b|{let current=required_state(db,id)?;
            if current.status!="paused"{return Err("E_STATE: only a stopped task at a durable checkpoint can resume".into());}
            let specification=spec(db,&current,policy,b)?;let prior=checkpoint(db,&current,policy,b)?;a.validate(&specification,Some(&prior),b)?;
            if dependency_health(db,id,policy,b)?.is_some(){return Err("E_REBASE_REQUIRED: invalidated task dependency".into());}
            if let Some(resolved)=resolved_dependencies(db,&specification,&prior,policy,b)?{if !prior.dependency_fingerprints.is_empty()&&resolved!=prior.dependency_fingerprints{return Err("E_REBASE_REQUIRED: dependency pins changed".into());}}
            event(db,id,"resumed",json!({"checkpoint":current.checkpoint,"pins":specification.pins,"numericPolicy":prior.numeric_policy,"streams":prior.streams}),policy,b)?;
            db.execute("UPDATE tasks SET status='queued',worker=NULL,claim=NULL,reason=NULL,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",[id])?;required_state(db,id)
        })
    }
    pub fn abandon(&mut self,lease:&RunLease,reason:&Value,b:&mut Budget<'_>)->Result<TaskState>{
        self.abandon_observed(lease,reason,&AttemptObservation::default(),b)
    }
    pub(crate) fn abandon_observed(&mut self,lease:&RunLease,reason:&Value,observation:&AttemptObservation,b:&mut Budget<'_>)->Result<TaskState>{
        let retained=lease.call.host_resident_bytes()?.checked_add(crate::native_program::value_bytes(reason,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: retained interrupted task")?;
        let scratch=b.limits.memory_bytes.checked_sub(retained).filter(|n|*n>=64<<10)
            .ok_or("E_RESOURCE_EXHAUSTED: interrupted task cleanup workspace")?;
        b.with_memory_cap(scratch,|b|{
        self.write(b,|db,policy,root,b|{let current=Self::lease_state(db,root,lease)?;
            let status=match current.status.as_str(){"cancel_requested"=>"cancelled","invalidate_requested"=>"invalidated",_=>"paused"};
            // Keep the historical consumption independently of whether
            // this attempt could promote an output or update the checkpoint.
            // Releasing live capacity is not deleting this audit receipt.
            let reason_hash=event(db,&current.id,"stage_incomplete",json!({"reason":reason,"checkpoint":current.checkpoint,
                "idempotenceKey":lease.call.idempotence_key,"fence":current.fence,"partialOutputPromoted":false,
                "consumption":observation.retention(&lease.call.resources)}),policy,b)?;
            db.execute("UPDATE tasks SET status=?2,worker=NULL,claim=NULL,reason=?3,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",params![current.id,status,reason_hash])?;required_state(db,&current.id)
        })
        })
    }
    pub fn recover(&mut self,after:Option<u64>,limit:u32,a:&dyn Admission,b:&mut Budget<'_>)->Result<Value>{
        self.recover_selected(after,limit,None,a,b)
    }
    pub fn recover_task(&mut self,id:&str,a:&dyn Admission,b:&mut Budget<'_>)->Result<Value>{
        identifier(id)?;self.recover_selected(None,1,Some(id),a,b)
    }
    fn recover_selected(&mut self,after:Option<u64>,limit:u32,selected:Option<&str>,a:&dyn Admission,b:&mut Budget<'_>)->Result<Value>{
        if limit==0||limit>self.policy.queue_scan{return Err("E_RESOURCE_EXHAUSTED: recovery page size".into());}
        if u64::from(limit).checked_mul(4096).is_none_or(|n|n>b.limits.memory_bytes/8){return Err("E_RESOURCE_EXHAUSTED: task recovery page reservation".into());}
        if !self.writable{return Err("E_PERMISSION: task recovery write capability".into());}let removed=self.storage.recover_temporary(b)?;
        self.write(b,|db,policy,root,b|{
            let mut query=db.prepare("SELECT id,ordinal FROM tasks WHERE status IN ('running','pause_requested','cancel_requested','invalidate_requested') AND ordinal>?1 AND (?3 IS NULL OR id=?3) ORDER BY ordinal LIMIT ?2")?;
            let rows=query.query_map(params![after.map(i64::try_from).transpose()?.unwrap_or(-1),limit,selected],|r|Ok((r.get::<_,String>(0)?,r.get::<_,u64>(1)?)))?.collect::<std::result::Result<Vec<_>,_>>()?;drop(query);
            let mut outcomes=Vec::new();let mut next=after;
            for(id,ordinal)in rows{b.charge(1,0)?;next=Some(ordinal);let lock=lease_file(root,&id)?;
                match FileExt::try_lock_exclusive(&lock){Ok(())=>{},Err(error)if contended(&error)=>{outcomes.push(json!({"task":id,"status":"live","recovered":false}));continue;},Err(error)=>return Err(error.into())}
                let current=required_state(db,&id)?;let specification=spec(db,&current,policy,b)?;let prior=checkpoint(db,&current,policy,b)?;
                let mut reason=Value::Null;let mut status=match current.status.as_str(){"cancel_requested"=>"cancelled","invalidate_requested"=>"invalidated","pause_requested"=>"paused",_=>"queued"};
                if status=="queued"{if let Err(error)=a.validate(&specification,Some(&prior),b){status="paused";reason=json!({"admission":error.to_string()});}
                    else if dependency_health(db,&id,policy,b)?.is_some(){status="invalidated";reason=json!({"dependency":"invalidated"});}}
                let receipt=event(db,&id,"recovered",json!({"checkpoint":current.checkpoint,"lostFence":current.fence,"status":status,"reason":reason,"unpublishedOutputs":"not promoted",
                    "consumption":AttemptObservation::default().retention(&specification.resources),"vmStackRestored":false}),policy,b)?;
                db.execute("UPDATE tasks SET status=?2,worker=NULL,claim=NULL,reason=?3,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",params![id,status,receipt])?;
                FileExt::unlock(&lock)?;outcomes.push(json!({"task":id,"status":status,"checkpoint":current.checkpoint,"recovered":true}));
            }Ok(json!({"tasks":outcomes,"after":next,"removedOrphanTemporaryFiles":removed,"recovery":"only leases proven absent by the operating system"}))
        })
    }
    pub fn read_artifact(&self,task:&str,record:&str,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        self.read_artifact_at(task,None,record,start,end,b)
    }
    pub fn historical_checkpoint(&self,task:&str,stage:Option<u64>,b:&mut Budget<'_>)->Result<(String,Checkpoint)>{
        let current=required_state(&self.db,task)?;
        let pin=if let Some(stage)=stage{self.db.query_row("SELECT checkpoint FROM checkpoints WHERE task=?1 AND stage=?2",params![task,stage],|r|r.get::<_,String>(0))?}else{current.checkpoint};
        let cp:Checkpoint=serde_json::from_value(read_record(&self.db,&pin,&self.policy,b)?)?;
        if cp.task_spec!=current.spec||stage.is_some_and(|expected|cp.stage!=expected){return Err("E_INTEGRITY: historical task checkpoint scope".into());}Ok((pin,cp))
    }
    pub fn read_artifact_at(&self,task:&str,stage:Option<u64>,record:&str,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        let artifact=self.artifact_info(task,stage,record,b)?;
        self.read_captured_artifact(&artifact,start,end,b)
    }
    /// Only an already authenticated host capability may skip re-decoding the
    /// complete checkpoint for each bounded byte range. Raw blob reads still
    /// verify every touched immutable chunk against its captured digest.
    fn read_captured_artifact(&self,artifact:&Artifact,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        if start>end||end>artifact.bytes||end-start>b.limits.output_bytes||end-start>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: artifact range".into());}
        let unit=BLOB_BYTES as u64;
        b.charge(1,0)?;
        if artifact.chunks.len()as u64!=artifact.bytes.div_ceil(unit){
            return Err("E_INTEGRITY: retained artifact fixed chunk count".into());
        }
        if start==end{return Ok(Vec::new());}
        // The entire authenticated layout was validated when the host
        // captured this record. Address only the intersected fixed-size
        // chunks, charge the actual lookups, and rehash every touched blob.
        let first=start/unit;let last=(end-1)/unit;
        let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(end-start)?)?;
        for index in first..=last{
            b.charge(4,0)?;
            let chunk=artifact.chunks.get(usize::try_from(index)?).ok_or("E_INTEGRITY: retained artifact chunk index")?;
            let offset=index.checked_mul(unit).ok_or("E_LIMIT: artifact layout")?;
            let expected=(artifact.bytes-offset).min(unit);
            if chunk.bytes!=expected||chunk.kind!=ChunkKind::NATIVE.0{
                return Err("E_INTEGRITY: retained artifact fixed chunk layout".into());
            }
            let next=offset.checked_add(expected).ok_or("E_LIMIT: artifact layout")?;
            bytes.extend(read_blob(&self.db,chunk,start.saturating_sub(offset),end.min(next)-offset,b)?);
        }
        if bytes.len()as u64!=end-start{return Err("E_INTEGRITY: retained artifact exact extent".into());}Ok(bytes)
    }
    pub fn artifact_info(&self,task:&str,stage:Option<u64>,record:&str,b:&mut Budget<'_>)->Result<Artifact>{
        let(_,cp)=self.historical_checkpoint(task,stage,b)?;
        b.charge(u64::try_from(cp.artifacts.len())?.saturating_add(1),0)?;
        if !cp.artifacts.iter().any(|id|id==record){return Err("E_PERMISSION: artifact is not retained by this task checkpoint".into());}
        let artifact:Artifact=serde_json::from_value(read_record(&self.db,record,&self.policy,b)?)?;
        artifact.validate_layout(b)?;Ok(artifact)
    }
    /// Resolve a produced artifact's descriptive name and actual content
    /// digest within one authenticated historical checkpoint. The result is
    /// the immutable record identity, never an ambient filename or alias.
    pub fn resolve_artifact(&self,task:&str,stage:Option<u64>,name:&str,sha256:&str,b:&mut Budget<'_>)->Result<Value>{
        if name.is_empty()||name.len()>4096||sha256.len()!=64||
            !sha256.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){
            return Err("E_TYPE: exact retained artifact name and SHA-256 required".into());
        }
        let(pin,cp)=self.historical_checkpoint(task,stage,b)?;
        let scratch=b.limits.memory_bytes.checked_sub(cp.resident_bytes()?)
            .filter(|n|*n>=64<<10).ok_or("E_RESOURCE_EXHAUSTED: retained checkpoint artifact lookup")?;
        b.with_memory_cap(scratch,|b|{
            let mut selected=None;
            for record in &cp.artifacts{
                b.charge(u64::try_from(name.len())?.saturating_add(65),0)?;
                let actual:Artifact=serde_json::from_value(read_record(&self.db,record,&self.policy,b)?)?;
                if actual.name==name&&actual.sha256==sha256{
                    actual.validate_layout(b)?;
                    if selected.replace(record).is_some(){
                        return Err("E_INTEGRITY: ambiguous retained artifact name and digest".into());
                    }
                }
            }
            let record=selected.ok_or("E_PERMISSION: artifact name and digest absent from the pinned task checkpoint")?;
            let result=json!({"task":task,"stage":cp.stage,"checkpoint":pin,"artifact":record,
                "name":name,"sha256":sha256,"readOnly":true});
            b.output(&result)?;Ok(result)
        })
    }
    /// Evidence inspection is scoped to an actual checkpoint (or one of its
    /// retained artifacts), never an unrestricted journal record lookup.
    pub fn receipt(&self,task:&str,stage:Option<u64>,artifact:Option<&str>,b:&mut Budget<'_>)->Result<Value>{
        let(pin,checkpoint)=self.historical_checkpoint(task,stage,b)?;
        let receipt=if let Some(artifact)=artifact{self.artifact_info(task,Some(checkpoint.stage),artifact,b)?.receipt}else{checkpoint.receipt};
        let actual=read_record(&self.db,&receipt,&self.policy,b)?;
        let value=json!({"task":task,"checkpoint":pin,"stage":checkpoint.stage,"artifact":artifact,"receiptDigest":receipt,"receipt":actual,"historical":true});b.output(&value)?;Ok(value)
    }
    pub fn events(&self,task:&str,after:Option<u64>,limit:u32,b:&mut Budget<'_>)->Result<Value>{
        required_state(&self.db,task)?;
        if limit==0||limit>self.policy.queue_scan{return Err("E_RESOURCE_EXHAUSTED: task event page size".into());}
        b.charge(u64::from(limit)+1,0)?;let mut query=self.db.prepare("SELECT sequence,record FROM events WHERE task=?1 AND sequence>?2 ORDER BY sequence LIMIT ?3")?;
        let rows=query.query_map(params![task,after.map(i64::try_from).transpose()?.unwrap_or(-1),limit],|r|Ok((r.get::<_,u64>(0)?,r.get::<_,String>(1)?)))?;
        let mut events=Vec::new();let mut next=after;let mut retained=0u64;
        for row in rows{let(sequence,record)=row?;let value=read_record(&self.db,&record,&self.policy,b)?;
            if value["task"]!=task{return Err("E_INTEGRITY: durable event task scope".into());}
            retained=retained.checked_add(crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(1024)).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: task event page memory")?;
            events.push(json!({"sequence":sequence,"digest":record,"event":value}));next=Some(sequence);
        }let value=json!({"task":task,"events":events,"after":next});b.output(&value)?;Ok(value)
    }
    /// Host-only cache insertion after the native adapter has verified the
    /// owning contract is pure and its actual import/receipt trace conforms.
    /// Lookup never grants authority: the caller revalidates source leases and
    /// semantic preconditions before it exercises the retained native result.
    // Only the disposable index is removed. Immutable original executions and
    // conflicts are independently retained and checked on reconstruction.
    fn cache_state_db(db:&Connection,policy:&Policy,key:&str,b:&mut Budget<'_>)->Result<Value>{
        hash(key)?;b.charge(4,0)?;
        let current:Option<(String,String)>=db.query_row("SELECT scope,record FROM calls WHERE key=?1",[key],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
        let previous:Option<String>=db.query_row("SELECT record FROM call_observations WHERE key=?1 ORDER BY record LIMIT 1",[key],|r|r.get(0)).optional()?;
        let conflict:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM call_conflicts WHERE key=?1)",[key],|r|r.get(0))?;
        let mut state=json!({"cacheKey":key,"record":null,"scope":null,"semanticResultDigest":null,
            "historicalObservation":previous,"conflicted":conflict});
        if let Some((scope,record))=current{
            let value=read_record(db,&record,policy,b)?;
            read_record(db,&scope,policy,b)?;
            if value["scope"]!=scope{return Err("E_INTEGRITY: disposable cache scope record".into());}
            state["record"]=json!(record);state["scope"]=json!(scope);
            state["semanticResultDigest"]=json!(digest("pure-native-result",&json!({"result":value["result"],"semanticReceipt":value["semanticReceipt"]}))?);
        }
        Ok(state)
    }
    pub(crate) fn cache_state(&self,key:&str,b:&mut Budget<'_>)->Result<Value>{
        let value=Self::cache_state_db(&self.db,&self.policy,key,b)?;
        b.output(&value)?;Ok(value)
    }
    pub(crate) fn evict_cache(&mut self,key:&str,expected:&str,b:&mut Budget<'_>)->Result<Value>{
        hash(key)?;hash(expected)?;
        self.write(b,|db,policy,_,b|{
            let before=Self::cache_state_db(db,policy,key,b)?;
            if before["record"]!=expected{return Err("E_STALE: exact disposable cache record changed".into());}
            if before["historicalObservation"].is_null(){return Err("E_INTEGRITY: cache entry lacks retained execution evidence".into());}
            let deleted=db.execute("DELETE FROM calls WHERE key=?1 AND record=?2",params![key,expected])?;
            let after=Self::cache_state_db(db,policy,key,b)?;
            if deleted!=1||!after["record"].is_null()||before["historicalObservation"]!=after["historicalObservation"]
                ||before["conflicted"]!=after["conflicted"]{return Err("E_INTEGRITY: disposable cache eviction witness".into());}
            let receipt=json!({"operation":"evict-pure-call-index","cacheKey":key,"removedRows":deleted,"before":before,"after":after});
            b.output(&receipt)?;Ok(receipt)
        })
    }
    pub(crate) fn cache_call(&mut self,call:&StageCall,scope:&PureCallScope,input:&Value,result:&Value,receipt:&Value,
        semantic_receipt:&Value,b:&mut Budget<'_>)->Result<String>{
        if scope.entry!=call.spec.entry||scope.pins!=call.spec.pins||scope.streams!=call.prior.streams||
            scope.dependency_fingerprints!=call.dependency_fingerprints{
            return Err("E_INTEGRITY: retained pure result does not match the captured task scope".into());
        }
        self.cache_call_inner(scope,input,result,receipt,semantic_receipt,b,
            |db,policy,b|Self::validate_claim_in(db,policy,call,b))
    }
    fn cache_call_inner(&mut self,scope:&PureCallScope,input:&Value,result:&Value,receipt:&Value,semantic_receipt:&Value,
        b:&mut Budget<'_>,authorize:impl FnOnce(&Connection,&Policy,&mut Budget<'_>)->Result<()>)->Result<String>{
        let scope_value=serde_json::to_value(scope)?;let key=digest("pure-native-call",&json!({"scope":scope_value,"input":input}))?;
        let accepted=self.write(b,|db,policy,_,b|{
            // A scope receipt retained after a committed source withdrawal
            // would itself be an unauthorized output even if a later
            // lookup refused to reuse it. Check inside the same writer.
            authorize(db,policy,b)?;
            let scope_hash=put_record(db,&scope_value,policy,b)?;let value=json!({"scope":scope_hash,"input":digest("pure-native-input",input)?,"result":result,"receipt":receipt,"semanticReceipt":semantic_receipt});
            let record=put_record(db,&value,policy,b)?;
            let prior:Option<(String,String)>=db.query_row("SELECT scope,record FROM calls WHERE key=?1",[&key],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
            // A cold reconstruction after eviction must still agree with
            // an actual prior execution at the same exact scope.
            let prior=if prior.is_some(){prior}else{
                let historical:Option<String>=db.query_row("SELECT record FROM call_observations WHERE key=?1 ORDER BY record LIMIT 1",[&key],|r|r.get(0)).optional()?;
                if let Some(old)=historical{let previous=read_record(db,&old,policy,b)?;
                    Some((super::field(&previous,"scope")?.to_owned(),old))
                }else{None}
            };
            let conflicted:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM call_conflicts WHERE key=?1)",[&key],|r|r.get(0))?;
            let mut accepted=!conflicted;
            if let Some((old_scope,old_record))=prior{let previous=read_record(db,&old_record,policy,b)?;
                if old_scope!=scope_hash||previous["result"]!=*result||previous["semanticReceipt"]!=*semantic_receipt{
                    db.execute("INSERT OR IGNORE INTO call_conflicts(key,prior,record) VALUES(?1,?2,?3)",params![key,old_record,record])?;accepted=false;
                }}
            if accepted{db.execute("INSERT OR IGNORE INTO calls(key,scope,record) VALUES(?1,?2,?3)",params![key,scope_hash,record])?;}
            // Timing/work observations remain real immutable records. Only the
            // trusted adapter's separately defined semantic projection decides
            // whether repeated executions represent the same pure computation.
            db.execute("INSERT OR IGNORE INTO call_observations(key,record) VALUES(?1,?2)",params![key,record])?;Ok(accepted)})?;
        if !accepted{return Err("E_NONDETERMINISM: retained exact-scope disagreement; cache reuse disabled and both actual receipts preserved".into());}Ok(key)
    }
    pub(crate) fn cached_call(&self,scope:&PureCallScope,input:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
        let scope_value=serde_json::to_value(scope)?;let key=digest("pure-native-call",&json!({"scope":scope_value,"input":input}))?;
        let conflict:bool=self.db.query_row("SELECT EXISTS(SELECT 1 FROM call_conflicts WHERE key=?1)",[&key],|r|r.get(0))?;if conflict{return Ok(None);}
        let Some((scope_hash,record))=self.db.query_row("SELECT scope,record FROM calls WHERE key=?1",[&key],|r|Ok((r.get::<_,String>(0)?,r.get::<_,String>(1)?))).optional()? else{return Ok(None)};
        if read_record(&self.db,&scope_hash,&self.policy,b)?!=scope_value{return Err("E_INTEGRITY: retained pure-call scope".into());}
        let result=read_record(&self.db,&record,&self.policy,b)?;
        if result["scope"]!=scope_hash||result["input"]!=digest("pure-native-input",input)?{return Err("E_INTEGRITY: retained pure-call input".into());}
        Ok(Some(result))
    }
}

/// A task-local, read-only host capability for actual checkpoint buffers. The
/// file receives only `describe()`'s typed handles, never `root`. Clones retain
/// the same immutable checkpoint and execution fence; another stage cannot use
/// an old binding to read or promote buffers under a fresh task context.
#[derive(Clone)]
pub struct TaskReadBinding{root:PathBuf,policy:Policy,task:String,checkpoint:String,stage:u64,fence:u64,claim:String,artifacts:Arc<BTreeMap<String,Artifact>>,outputs:Arc<stream::OutputSet>}
fn spatial_liquid_matches_checkpoint(continuation:&Value,inputs:&Value)->bool{
    let spatial=&continuation["spatial"];
    continuation["schema"]=="asterion.spatial-render-continuation/1"&&
        spatial["schema"]=="asterion.spatial-solve-state/3"&&
        spatial["liquidSource"].is_object()&&inputs["source"]==spatial["liquidSource"]&&
        spatial.get("liquidFrontier").is_some_and(|prior|inputs.get("frontier")==Some(prior))
}

impl TaskReadBinding{
    /// A valid executing task alone does not grant authority to submit a
    /// caller-constructed mechanical frontier. The solver consumes the
    /// source and exact frontier admitted in the current owner's journal.
    pub(crate) fn require_spatial_liquid_input(&self,inputs:&Value,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<()>{
        if !self.owned_by(namespace,revision){return Err("E_PERMISSION: liquid restart requires the actual producing task owner".into());}
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;
        let current=self.live(&journal)?;
        let prior=checkpoint(&journal.db,&current,&self.policy,b)?;
        let retained=prior.resident_bytes()?.checked_add(DB_RESERVATION).filter(|n|*n<=b.limits.memory_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: exact retained liquid frontier binding workset")?;
        b.charge(retained.div_ceil(16)+1,0)?;
        if !spatial_liquid_matches_checkpoint(&prior.continuation,inputs){
            return Err("E_PERMISSION: liquid source or frontier differs from the current authenticated task checkpoint".into());
        }
        self.live(&journal)?;
        Ok(())
    }

    pub fn for_call(root:PathBuf,policy:Policy,call:&StageCall)->Self{
        Self::for_call_slice(root,policy,call,&call.resources.limits())
    }
    fn for_call_slice(root:PathBuf,policy:Policy,call:&StageCall,limits:&Limits)->Self{Self{root,policy,task:call.spec.id.clone(),checkpoint:call.checkpoint_digest.clone(),stage:call.prior.stage,
        fence:call.fence,claim:call.idempotence_key.clone(),artifacts:Arc::new(call.artifacts.clone()),outputs:Arc::new(stream::OutputSet::new(call,limits.memory_bytes,limits.output_bytes))}}
    pub fn for_call_bounded(root:PathBuf,policy:Policy,call:&StageCall,maximum:u64)->Result<Self>{
        Self::for_call_limited(root,policy,call,maximum,&call.resources.limits())
    }
    pub(crate) fn for_call_limited(root:PathBuf,policy:Policy,call:&StageCall,maximum:u64,limits:&Limits)->Result<Self>{
        let mut retained=Retained(std::mem::size_of::<Self>()as u64+4096);
        for text in [&call.spec.id,&call.checkpoint_digest,&call.idempotence_key]{retained.text(text)?;}
        for(id,artifact)in &call.artifacts{retained.add(256)?;retained.text(id)?;retained.artifact(artifact)?;}
        if retained.0>maximum{return Err("E_RESOURCE_EXHAUSTED: task-local read binding retention".into());}Ok(Self::for_call_slice(root,policy,call,limits))
    }
    pub fn resident_bytes(&self)->Result<u64>{let mut r=Retained(std::mem::size_of::<Self>()as u64+4096);
        r.add(self.root.as_os_str().as_encoded_bytes().len()as u64)?;for text in [&self.task,&self.checkpoint,&self.claim]{r.text(text)?;}
        for(id,artifact)in self.artifacts.iter(){r.add(256)?;r.text(id)?;r.artifact(artifact)?;}
        // The small host-only stream catalog can grow during a nested codec
        // invocation. Reserve its complete admitted ceiling before execution.
        r.add(self.outputs.reserved_bytes())?;Ok(r.0)
    }
    pub fn describe(&self)->Value{json!({"protocol":"asterion.task-read/1","task":self.task,"checkpoint":self.checkpoint,"stage":self.stage,
        "artifacts":self.artifacts.iter().map(|(id,artifact)|json!({"artifact":id,"task":self.task,"checkpoint":self.checkpoint,"stage":self.stage,
            "name":artifact.name,"role":artifact.role,"mediaType":artifact.media_type,"bytes":artifact.bytes,"sha256":artifact.sha256,"ephemeral":true,"readOnly":true})).collect::<Vec<_>>()})}
    pub fn authorize(&self,q:&Value)->Result<()>{
        if q["task"]!=self.task||q["checkpoint"]!=self.checkpoint||q.get("stage").is_some_and(|stage|stage.as_u64()!=Some(self.stage)){
            return Err("E_PERMISSION: task buffer handle belongs to another checkpoint".into());}Ok(())
    }
    fn live(&self,journal:&Journal)->Result<TaskState>{let current=required_state(&journal.db,&self.task)?;
        if current.status!="running"||current.fence!=self.fence||current.claim.as_deref()!=Some(self.claim.as_str())||current.checkpoint!=self.checkpoint{
            return Err("E_CANCELLED: task-local context expired or was revoked".into());}Ok(current)
    }
    pub fn context(&self,b:&mut Budget<'_>)->Result<Value>{
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;let current=self.live(&journal)?;
        let specification=spec(&journal.db,&current,&self.policy,b)?;let(pin,prior)=journal.historical_checkpoint(&self.task,Some(self.stage),b)?;
        if pin!=self.checkpoint{return Err("E_INTEGRITY: authenticated task checkpoint changed".into());}
        let memory=specification.resident_bytes()?.checked_add(prior.resident_bytes()?).and_then(|n|n.checked_add(self.resident_bytes().ok()?))
            .and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(DB_RESERVATION)).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: authenticated task context projection")?;
        b.charge(memory.div_ceil(32)+1,0)?;let stage=current.stage.checked_add(1).ok_or("E_LIMIT: authenticated task stage")?;
        if dependency_health(&journal.db,&self.task,&self.policy,b)?.is_some(){return Err("E_DEPENDENCY_INVALIDATED: task context dependency".into());}
        let dependencies=resolved_dependencies(&journal.db,&specification,&prior,&self.policy,b)?.ok_or("E_PENDING: task context dependencies")?;
        if digest("task-stage",&json!({"spec":current.spec,"checkpoint":current.checkpoint,"stage":stage,"dependencies":dependencies}))?!=self.claim{return Err("E_INTEGRITY: task context stage dependencies differ from its claim".into());}
        let value=json!({"protocol":"asterion.task-context/1","authenticated":true,
            "task":{"id":self.task,"stage":stage,"idempotenceKey":self.claim,"specDigest":current.spec},
            "checkpoint":{"digest":self.checkpoint,"stage":self.stage,"phase":prior.phase,"executionStatus":prior.execution_status},
            "entry":specification.entry,"request":specification.request,"context":specification.context,"pins":specification.pins,
            "numericPolicy":specification.numeric_policy,"nativeState":prior.native_state,"continuation":prior.continuation,
            "streams":prior.streams,"dependencyFingerprints":dependencies,"checkpointDependencyFingerprints":prior.dependency_fingerprints,"artifacts":self.describe(),
            "canonicalPublicationAuthorized":false});
        self.live(&journal)?;b.output(&value)?;Ok(value)
    }
    pub fn read(&self,artifact:&str,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        let captured=self.artifacts.get(artifact).ok_or("E_PERMISSION: task buffer not in retained continuation closure")?;
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;self.live(&journal)?;
        let bytes=journal.read_captured_artifact(captured,start,end,b)?;self.live(&journal)?;Ok(bytes)
    }
    pub fn request(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.authorize(q)?;let artifact=super::field(q,"artifact")?;
        let start=q["start"].as_u64().ok_or("E_TYPE: task buffer start")?;let end=q["end"].as_u64().ok_or("E_TYPE: task buffer end")?;
        if end.checked_sub(start).and_then(|n|n.checked_mul(96)).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: task buffer JSON projection".into());}
        let bytes=self.read(artifact,start,end,b)?;let value=json!({"bytes":bytes,"task":self.task,"checkpoint":self.checkpoint,"artifact":artifact,"start":start,"end":end,"readOnly":true});b.output(&value)?;Ok(value)
    }
}

/// A separate read connection observes durable revocation without holding the
/// publication lock or allowing file-owned code to access the host filesystem.
pub struct RevocationProbe{db:Connection,_storage:bounded_store::Registration,id:String,fence:u64,claim:String,collection:Option<(String,String)>}
impl RevocationProbe{
    fn with_scope(root:&Path,id:String,fence:u64,claim:String,collection:Option<(String,String)>)->Result<Self>{let storage=bounded_store::Registration::new(root,None,false)?;let db=storage.connect(OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        db.busy_timeout(std::time::Duration::from_millis(0))?;db.pragma_update(None,"cache_size",-256i64)?;
        Ok(Self{db,_storage:storage,id,fence,claim,collection})}
    fn collection(call:&StageCall)->Result<Option<(String,String)>>{if call.spec.continuation_protocol.as_deref()==Some(HOST_COLLECTION_PROTOCOL){
        Ok(Some((super::field(&call.spec.context["collection"],"run")?.into(),super::field(&call.spec.context["collection"],"scope")?.into())))
    }else{Ok(None)}}
    pub fn open(root:&Path,call:&StageCall)->Result<Self>{Self::with_scope(root,call.spec.id.clone(),call.fence,call.idempotence_key.clone(),Self::collection(call)?)}
    pub fn revoked(&self)->Result<bool>{let(status,fence,key):(String,u64,Option<String>)=self.db.query_row("SELECT status,fence,claim FROM tasks WHERE id=?1",[&self.id],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?)))?;
        if let Some((run,scope))=&self.collection{let active:bool=self.db.query_row("SELECT EXISTS(SELECT 1 FROM collection_runs WHERE id=?1 AND scope=?2 AND status='active')",params![run,scope],|r|r.get(0))?;if !active{return Ok(true);}}
        Ok(status!="running"||fence!=self.fence||key.as_deref()!=Some(self.claim.as_str()))}
}
pub struct StageClock{wall:Instant,thread:cpu_time::ThreadTime,process:cpu_time::ProcessTime}
impl StageClock{
    pub fn start()->Result<Self>{Ok(Self{wall:Instant::now(),thread:cpu_time::ThreadTime::try_now()?,process:cpu_time::ProcessTime::try_now()?})}
    pub fn elapsed(&self)->Result<Timing>{Ok(Timing{wall_nanos:u64::try_from(self.wall.elapsed().as_nanos())?,thread_cpu_nanos:u64::try_from(self.thread.try_elapsed()?.as_nanos())?,
        process_cpu_nanos:u64::try_from(self.process.try_elapsed()?.as_nanos())?,process_cpu_is_shared:true})}
}
pub struct Watchdog{stop:Arc<AtomicBool>,reason:Arc<Mutex<Option<String>>>,thread:Option<std::thread::JoinHandle<()>>}
impl Watchdog{
    pub fn start(root:PathBuf,call:&StageCall,outer:Arc<AtomicBool>,stage:Arc<AtomicBool>)->Result<Self>{
        // Failure to obtain a CPU clock prevents execution. A process clock is
        // a conservative shared bound, not an attribution of other tasks' CPU
        // use to this stage. Both actual measures are retained in the receipt.
        cpu_time::ProcessTime::try_now()?;let id=call.spec.id.clone();let fence=call.fence;let claim=call.idempotence_key.clone();let resources=call.resources.clone();let collection=RevocationProbe::collection(call)?;
        let stop=Arc::new(AtomicBool::new(false));let reason=Arc::new(Mutex::new(None));let stopped=stop.clone();let why=reason.clone();
        let thread=std::thread::Builder::new().name("asterion-task-budget".into()).spawn(move||{
            let start=Instant::now();let cpu=cpu_time::ProcessTime::try_now();
            let mut probe=RevocationProbe::with_scope(&root,id.clone(),fence,claim.clone(),collection.clone());let mut contention=0u32;
            while !stopped.load(Ordering::Acquire){
                if probe.as_ref().is_err_and(|error|storage_busy(error.as_ref()))&&contention<8{contention+=1;probe=RevocationProbe::with_scope(&root,id.clone(),fence,claim.clone(),collection.clone());}
                let failure=if outer.load(Ordering::Acquire){Some("E_CANCELLED: task host request cancelled".to_owned())}
                    else if start.elapsed().as_nanos()>u128::from(resources.wall_nanos){Some("E_RESOURCE_EXHAUSTED: task wall deadline".to_owned())}
                    else{match &cpu{Ok(clock)=>match clock.try_elapsed(){Ok(elapsed)if elapsed.as_nanos()<=u128::from(resources.cpu_nanos)=>None,Ok(_)=>Some("E_RESOURCE_EXHAUSTED: conservative shared process CPU bound".into()),Err(error)=>Some(format!("E_CAPABILITY: process CPU clock failed: {error}"))},Err(error)=>Some(format!("E_CAPABILITY: process CPU clock unavailable: {error}"))}};
                let failure=failure.or_else(||match &probe{Ok(probe)=>match probe.revoked(){Ok(false)=>{contention=0;None},Ok(true)=>Some("E_CANCELLED: durable task promotion revoked".into()),
                    Err(error)if storage_busy(error.as_ref())&&contention<8=>{contention+=1;None},Err(error)=>Some(format!("E_PENDING: cancellation journal unavailable: {error}"))},
                    Err(error)if storage_busy(error.as_ref())&&contention<8=>None,Err(error)=>Some(format!("E_PENDING: cancellation journal unavailable: {error}"))});
                if let Some(message)=failure{if let Ok(mut current)=why.lock(){*current=Some(message);}stage.store(true,Ordering::Release);break;}
                std::thread::park_timeout(std::time::Duration::from_millis(10));
            }
        })?;Ok(Self{stop,reason,thread:Some(thread)})
    }
    pub fn reason(&self)->Option<String>{self.reason.lock().ok().and_then(|v|v.clone())}
    pub fn stop(&mut self){self.stop.store(true,Ordering::Release);if let Some(thread)=self.thread.take(){thread.thread().unpark();let _=thread.join();}}
}
impl Drop for Watchdog{fn drop(&mut self){self.stop();}}

#[cfg(test)]
mod attempt_accounting_fixtures{
    use super::*;
    #[test]
    fn journal_installs_sqlite_ceilings_for_writers_and_recovery() -> Result<()> {
        use rusqlite::limits::Limit::*;
        let directory = tempfile::tempdir()?;
        let cancel = AtomicBool::new(false);
        let mut budget = Budget::new(Limits::default(), &cancel);
        let policy = Policy { max_record_bytes: 4096, ..Policy::default() };
        for writable in [true, false] {
            let journal = Journal::open(directory.path(), policy.clone(), writable, &mut budget)?;
            for (kind, ceiling) in [
                (SQLITE_LIMIT_LENGTH, BLOB_BYTES as i32 + 65536),
                (SQLITE_LIMIT_SQL_LENGTH, 65536),
                (SQLITE_LIMIT_EXPR_DEPTH, 64),
            ] {
                assert!((1..=ceiling).contains(&journal.db.limit(kind)?));
            }
        }
        Ok(())
    }

    #[test]
    fn sqlite_ceilings_never_relax_and_fail_closed_when_not_installable() -> Result<()> {
        use rusqlite::limits::Limit::*;
        let db = Connection::open_in_memory()?;
        let kind = SQLITE_LIMIT_SQL_LENGTH;
        crate::restrict_sqlite(&db, kind, 4096)?;
        let installed = db.limit(kind)?;
        assert!((1..=4096).contains(&installed));
        crate::restrict_sqlite(&db, kind, 65536)?;
        assert_eq!(db.limit(kind)?, installed);
        assert!(crate::restrict_sqlite(&db, kind, -1).is_err());
        // SQLite refuses an effective string bound smaller than its row header.
        assert!(crate::restrict_sqlite(&db, SQLITE_LIMIT_LENGTH, 1).is_err());
        Ok(())
    }

    struct Boundary;
    impl Admission for Boundary{
        fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
        fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,_:&mut Budget<'_>)->Result<()>{Err("test requires no rebase".into())}
        fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    }
    fn spec()->Result<TaskSpec>{
        let namespace=crate::neutral::NamespaceId::mint()?;
        let mechanism=crate::neutral::SemanticId::mint(namespace)?.to_string();
        let pin="ab".repeat(32);
        Ok(TaskSpec{protocol:FORMAT.into(),id:"observed-attempt".into(),
            entry:Entry{namespace:namespace.to_string(),revision:pin.clone(),operation:"future-accounting-unit".into(),mechanism,
                body:pin.clone(),contract:pin.clone(),closure:pin.clone()},
            request:json!({}),context:json!({}),
            pins:vec![Pin{namespace:namespace.to_string(),revision:pin.clone(),manifest:pin.clone(),roots:BTreeSet::from([pin])}],
            streams:BTreeMap::from([("entry".into(),SeedStream{seed:"12".repeat(32),counter:0})]),numeric_policy:json!("strict-reference-v1"),
            dependencies:vec![],priority:0,resources:Resources{work:1000,memory_bytes:64<<20,read_bytes:4096,output_bytes:4096,
                wall_nanos:1_000_000_000,cpu_nanos:1_000_000_000},continuation_protocol:None,rebase:None})
    }
    #[test]
    fn failed_attempt_history_survives_reopen_retry_and_unobserved_orphan()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let specification=spec()?;let initial=journal.submit(specification.clone(),&Boundary,&mut b)?;
        let lease=journal.claim_task("unit-worker",&initial.id,&Boundary,&mut b)?.lease.ok_or("fixture initial claim")?;
        let observed=AttemptObservation{work:Some(71),read_bytes:Some(253),..Default::default()};
        let stopped=journal.abandon_observed(&lease,&json!({"interrupt":"portable trap"}),&observed,&mut b)?;
        assert_eq!(stopped.status,"paused");assert_eq!(stopped.checkpoint,initial.checkpoint);
        drop(lease);drop(journal);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.resume(&initial.id,&Boundary,&mut b)?;
        let retry=journal.claim_task("second-worker",&initial.id,&Boundary,&mut b)?.lease.ok_or("fixture retry claim")?;
        assert_ne!(retry.call.fence,stopped.fence);drop(retry);
        journal.recover_task(&initial.id,&Boundary,&mut b)?;
        let events=journal.events(&initial.id,None,32,&mut b)?;
        let events=events["events"].as_array().ok_or("fixture event page")?;
        let interrupted=events.iter().find(|row|row["event"]["kind"]=="stage_incomplete").ok_or("retained failure event")?;
        let usage=&interrupted["event"]["body"]["consumption"];
        assert_eq!(usage["scope"],"observed-prefix");assert_eq!(usage["work"],71);assert_eq!(usage["readBytes"],253);
        assert!(usage["producedBytes"].is_null());assert_eq!(usage["outputsPromoted"],false);
        let recovered=events.iter().find(|row|row["event"]["kind"]=="recovered").ok_or("orphan recovery event")?;
        let unknown=&recovered["event"]["body"]["consumption"];
        assert_eq!(unknown["scope"],"unobserved");assert!(unknown["work"].is_null());assert_eq!(unknown["reservation"]["work"],1000);
        let(pin,checkpoint)=journal.historical_checkpoint(&initial.id,None,&mut b)?;
        assert_eq!(pin,initial.checkpoint);assert!(checkpoint.artifacts.is_empty());Ok(())
    }
    struct InterruptWhilePromoting<'a>(&'a AtomicBool);
    impl Admission for InterruptWhilePromoting<'_>{
        fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{
            b.charge(7,11)?;
            self.0.store(true,Ordering::Release);
            Ok(())
        }
        fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,_:&mut Budget<'_>)->Result<()>{Err("test requires no rebase".into())}
        fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    }
    #[test]
    fn stage_watchdog_cancels_checkpoint_promotion_without_refunding_work()->Result<()>{
        let directory=tempfile::tempdir()?;
        let outer=AtomicBool::new(false);let stage=AtomicBool::new(false);
        let meter=Arc::new(super::super::ReadMeter::new(Limits::default().read_bytes));
        let mut b=Budget::with_reads(Limits::default(),&outer,meter.clone());
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let initial=journal.submit(spec()?,&Boundary,&mut b)?;
        let lease=journal.claim_task("unit-worker",&initial.id,&Boundary,&mut b)?.lease.ok_or("fixture initial claim")?;
        let output=||StageOutcome{status:StageStatus::Completed,phase:"complete".into(),native_state:json!({"actual":42}),
            continuation:Value::Null,streams:lease.call.prior.streams.clone(),outputs:vec![OwnedBytes{name:"held".into(),role:"evidence".into(),
                media_type:"application/octet-stream".into(),bytes:vec![1,2,3],stream:None,receipt:json!({"source":"fixture"})}],
            retained_artifacts:BTreeSet::new(),receipt:json!({"producer":"future fixture"}),pure:false,work:1,read_bytes:0};
        let timing=||Timing{wall_nanos:1,thread_cpu_nanos:1,process_cpu_nanos:1,process_cpu_is_shared:true};
        let previous=(b.work,b.read_bytes,meter.used());
        let stopped=b.with_task_cancellation(&stage,|b|journal.complete(&lease,output(),timing(),&InterruptWhilePromoting(&stage),b));
        assert!(stopped.unwrap_err().to_string().contains("E_CANCELLED"));
        assert!(!outer.load(Ordering::Acquire));
        assert!(b.work>=previous.0+7&&b.read_bytes>=previous.1+11);
        assert_eq!(b.read_bytes-previous.1,meter.used()-previous.2);
        let (pin,checkpoint)=journal.historical_checkpoint(&initial.id,None,&mut b)?;
        assert_eq!(pin,initial.checkpoint);assert!(checkpoint.artifacts.is_empty());
        assert_eq!(journal.db.query_row("SELECT COUNT(*) FROM blobs",[],|row|row.get::<_,u64>(0))?,0);
        journal.abandon(&lease,&json!({"reason":"watchdog"}),&mut b)?;
        drop(lease);
        journal.resume(&initial.id,&Boundary,&mut b)?;
        let retry=journal.claim_task("retry-worker",&initial.id,&Boundary,&mut b)?.lease.ok_or("fixture retry claim")?;
        let fresh=AtomicBool::new(false);
        let outcome=StageOutcome{status:StageStatus::Completed,phase:"new completion".into(),native_state:Value::Null,
            continuation:Value::Null,streams:retry.call.prior.streams.clone(),outputs:vec![],retained_artifacts:BTreeSet::new(),
            receipt:Value::Null,pure:false,work:1,read_bytes:0};
        let completed=b.with_task_cancellation(&fresh,|b|journal.complete(&retry,outcome,timing(),&Boundary,b))?;
        assert_eq!(completed.status,"completed");
        Ok(())
    }

    #[test]
    fn withdrawal_before_cache_writer_keeps_no_result_observation_or_index()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut writer=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let task=spec()?;let initial=writer.submit(task,&Boundary,&mut b)?;
        let lease=writer.claim_task("unit-worker",&initial.id,&Boundary,&mut b)?.lease.ok_or("fixture initial claim")?;
        let call=&lease.call;
        let scope=PureCallScope{entry:call.spec.entry.clone(),context_digest:"ab".repeat(32),pins:call.spec.pins.clone(),
            numeric_policy:"cd".repeat(32),streams:call.prior.streams.clone(),
            dependency_fingerprints:call.dependency_fingerprints.clone(),receipt_version:"test".into()};
        let input=json!({"literal":12});let result=json!({"literal":24});let semantic=json!({"body":"actual"});
        writer.validate_claim(call,&mut b)?;
        // A separate writer commits between the adapter's initial live
        // validation and the first attempt to retain the computed result.
        let mut revoker=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let source=&call.spec.pins[0];
        let withdrawn=revoker.invalidate_source(&source.namespace,&source.revision,&json!({"reason":"withdrawn"}),&mut b)?;
        assert_eq!(withdrawn["outputPromotionRevoked"],true);
        let error=writer.cache_call(call,&scope,&input,&result,&json!({"actualExecution":1}),&semantic,&mut b)
            .expect_err("stale cache writer must be rejected");
        assert!(error.to_string().contains("E_CANCELLED:"));
        let key=digest("pure-native-call",&json!({"scope":serde_json::to_value(&scope)?,"input":input}))?;
        let absent=writer.cache_state(&key,&mut b)?;
        assert!(absent["record"].is_null());
        assert!(absent["scope"].is_null());
        assert!(absent["historicalObservation"].is_null());
        assert_eq!(absent["conflicted"],false);
        Ok(())
    }

    #[test]
    fn disposable_cache_eviction_preserves_history_and_reconstruction_authority()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let task=spec()?;let scope=PureCallScope{entry:task.entry,context_digest:"ab".repeat(32),pins:task.pins,
            numeric_policy:"cd".repeat(32),streams:task.streams,dependency_fingerprints:BTreeMap::new(),receipt_version:"test".into()};
        let input=json!({"literal":12});let result=json!({"literal":24});let semantic=json!({"body":"actual"});
        let key=journal.cache_call_inner(&scope,&input,&result,&json!({"actualExecution":1}),&semantic,&mut b,|_,_,_|Ok(()))?;
        let cold=journal.cache_state(&key,&mut b)?;let record=cold["record"].as_str().ok_or("actual retained record")?.to_owned();
        assert_eq!(journal.cached_call(&scope,&input,&mut b)?.unwrap()["result"],result);
        assert!(journal.evict_cache(&key,&"00".repeat(32),&mut b).is_err());
        let eviction=journal.evict_cache(&key,&record,&mut b)?;
        assert_eq!(eviction["removedRows"],1);assert!(eviction["after"]["record"].is_null());
        assert_eq!(eviction["before"]["historicalObservation"],eviction["after"]["historicalObservation"]);
        assert!(journal.cached_call(&scope,&input,&mut b)?.is_none());
        drop(journal);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        assert!(journal.cached_call(&scope,&input,&mut b)?.is_none());
        journal.cache_call_inner(&scope,&input,&result,&json!({"actualExecution":2}),&semantic,&mut b,|_,_,_|Ok(()))?;
        let reconstructed=journal.cache_state(&key,&mut b)?;
        assert_eq!(reconstructed["semanticResultDigest"],cold["semanticResultDigest"]);
        journal.evict_cache(&key,reconstructed["record"].as_str().unwrap(),&mut b)?;
        assert!(journal.cache_call_inner(&scope,&input,&json!({"literal":25}),&json!({"actualExecution":3}),&semantic,&mut b,|_,_,_|Ok(())).is_err());
        assert_eq!(journal.cache_state(&key,&mut b)?["conflicted"],true);
        assert!(journal.cached_call(&scope,&input,&mut b)?.is_none());
        Ok(())
    }

}


#[cfg(test)]
mod future_spatial_liquid_context_fixtures{
    use super::*;
    #[test]
    fn exact_current_liquid_source_and_frontier_are_both_required_even_for_an_active_task(){
        let source=json!({"channel":{"component":"water","immersedParticle":{"component":"measured-tracer"}}});
        let frontier=json!({"immersedParticle":{"velocityMetresPerSecond":0.1},"sourceStep":1});
        let continuation=json!({"schema":"asterion.spatial-render-continuation/1",
            "spatial":{"schema":"asterion.spatial-solve-state/3","liquidSource":source,"liquidFrontier":frontier}});
        let actual=json!({"source":source,"frontier":frontier});
        assert!(spatial_liquid_matches_checkpoint(&continuation,&actual));
        let mut substituted=actual.clone();substituted["frontier"]["immersedParticle"]["velocityMetresPerSecond"]=json!(2.);
        assert!(!spatial_liquid_matches_checkpoint(&continuation,&substituted));
        let mut substituted=actual.clone();substituted["source"]["channel"]["component"]=json!("replacement");
        assert!(!spatial_liquid_matches_checkpoint(&continuation,&substituted));
        let mut opening=continuation.clone();opening["spatial"]["liquidFrontier"]=Value::Null;
        assert!(!spatial_liquid_matches_checkpoint(&opening,&actual));
        assert!(spatial_liquid_matches_checkpoint(&opening,&json!({"source":source,"frontier":null})));
        assert!(!spatial_liquid_matches_checkpoint(&opening,&json!({"source":source})));
    }
}
