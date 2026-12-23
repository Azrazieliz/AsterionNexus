//! Actual task-local codec output without retaining the complete byte stream
//! in a Wasm reply or JSON tree. Only this host module can mint a spool handle;
//! the existing journal transaction admits its bytes and final hash later.
use super::*;
use std::sync::atomic::AtomicU64;

/// A completed checkpoint's immutable byte source. Its private journal path
/// is supplied only by the opening host. A serialized descriptor grants no
/// access by itself; reopening requires that same authorized journal.
#[derive(Clone,Debug)]
pub(crate) struct HistoricalBuffer{root:PathBuf,policy:Policy,task:String,stage:u64,checkpoint:String,id:String,artifact:Artifact}
impl HistoricalBuffer{
    pub(crate) fn capture(journal:&Journal,task:&str,stage:u64,id:&str,b:&mut Budget<'_>)->Result<Self>{
        let(checkpoint,_)=journal.historical_checkpoint(task,Some(stage),b)?;let artifact=journal.artifact_info(task,Some(stage),id,b)?;
        Ok(Self{root:journal.root.clone(),policy:journal.policy.clone(),task:task.into(),stage,checkpoint,id:id.into(),artifact})
    }
    pub(crate) fn descriptor(&self)->Value{json!({"taskCheckpointBuffer":{"task":self.task,"stage":self.stage,"checkpoint":self.checkpoint,
        "artifact":self.id,"name":self.artifact.name,"bytes":self.artifact.bytes,"sha256":self.artifact.sha256,"mediaType":self.artifact.media_type}})}
    pub(crate) fn reopen(journal:&Journal,value:&Value,b:&mut Budget<'_>)->Result<Self>{
        let q=&value["taskCheckpointBuffer"];let buffer=Self::capture(journal,super::super::field(q,"task")?,q["stage"].as_u64().ok_or("E_TYPE: captured artifact stage")?,super::super::field(q,"artifact")?,b)?;
        if buffer.descriptor()!=*value{return Err("E_INTEGRITY: captured byte source differs from the authorized immutable checkpoint".into());}Ok(buffer)
    }
    pub(crate) fn bytes(&self)->u64{self.artifact.bytes}
    pub(crate) fn sha256(&self)->&str{&self.artifact.sha256}
    pub(crate) fn resident_bytes(&self)->Result<u64>{let mut count=Retained(4096+self.root.as_os_str().as_encoded_bytes().len()as u64);
        for value in [&self.task,&self.checkpoint,&self.id]{count.text(value)?;}count.artifact(&self.artifact)?;Ok(count.0)
    }
    pub(crate) fn read(&self,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;
        b.charge(1,0)?;let pin:String=journal.db.query_row("SELECT checkpoint FROM checkpoints WHERE task=?1 AND stage=?2",params![self.task,self.stage],|row|row.get(0))?;
        if pin!=self.checkpoint{return Err("E_INTEGRITY: retained production checkpoint changed".into());}
        journal.read_captured_artifact(&self.artifact,start,end,b)
    }
    pub(crate) fn verify(&self,b:&mut Budget<'_>)->Result<()>{let mut hash=Sha256::new();let mut offset=0;
        while offset<self.bytes(){let end=offset.saturating_add(BLOB_BYTES as u64).min(self.bytes());let bytes=self.read(offset,end,b)?;b.charge(bytes.len()as u64/16+1,0)?;hash.update(&bytes);offset=end;}
        if format!("{:x}",hash.finalize())!=self.sha256(){return Err("E_INTEGRITY: actual recovered production content hash".into());}Ok(())
    }
}

pub(super) struct OutputSet{
    namespace:String,revision:String,maximum:u64,metadata_limit:u64,written:AtomicU64,
    values:Mutex<BTreeMap<String,Arc<StreamedOutput>>>,
}
impl OutputSet{
    pub(super) fn new(call:&StageCall,memory:u64,output:u64)->Self{Self{namespace:call.spec.entry.namespace.clone(),revision:call.spec.entry.revision.clone(),
        maximum:call.resources.output_bytes.min(output),metadata_limit:call.resources.memory_bytes.min(memory)/32,written:AtomicU64::new(0),values:Mutex::new(BTreeMap::new())}}
    pub(super) fn resident_bytes(&self)->Result<u64>{let values=self.values.lock().map_err(|_|"E_INTERNAL: actual task stream registry")?;
        let mut bytes=4096u64;for(key,value)in values.iter(){bytes=bytes.checked_add(value.resident_bytes()?+key.len()as u64+256).ok_or("E_LIMIT: streamed output metadata")?;}Ok(bytes)
    }
    pub(super) fn reserved_bytes(&self)->u64{self.metadata_limit}
    fn charge(&self,bytes:u64)->Result<()>{self.written.fetch_update(Ordering::AcqRel,Ordering::Acquire,|used|used.checked_add(bytes).filter(|sum|*sum<=self.maximum))
        .map_err(|_|"E_RESOURCE_EXHAUSTED: aggregate actual task output bytes")?;Ok(())}
}

/// No public constructor or filesystem accessor is provided. A caller cannot
/// substitute a descriptor, path or receipt for the actual host-produced file.
pub struct StreamedOutput{
    file:Mutex<bounded_store::StageFile>,reference:Value,task:String,checkpoint:String,claim:String,fence:u64,
    namespace:String,revision:String,bytes:u64,sha256:String,
}
impl std::fmt::Debug for StreamedOutput{fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{
    f.debug_struct("StreamedOutput").field("bytes",&self.bytes).field("sha256",&self.sha256).finish()}}
impl StreamedOutput{
    pub(crate) fn bytes(&self)->u64{self.bytes}
    pub(crate) fn sha256(&self)->&str{&self.sha256}
    pub(super) fn resident_bytes(&self)->Result<u64>{Ok(self.file.lock().map_err(|_|"E_INTERNAL: actual codec output")?.resident_bytes()+
        crate::native_program::value_bytes(&self.reference,u64::MAX,0)?+self.task.len()as u64+self.checkpoint.len()as u64+self.claim.len()as u64+
        self.namespace.len()as u64+self.revision.len()as u64+self.sha256.len()as u64+1024)}
    pub(super) fn authorize(&self,call:&StageCall,receipt:&Value)->Result<()>{
        if self.task!=call.spec.id||self.checkpoint!=call.checkpoint_digest||self.claim!=call.idempotence_key||self.fence!=call.fence||
            self.namespace!=call.spec.entry.namespace||self.revision!=call.spec.entry.revision||receipt["namespace"]!=self.namespace||
            receipt["revision"]!=self.revision||receipt["sha256"]!=self.sha256{return Err("E_PERMISSION: codec bytes belong to another live task, owner or execution fence".into());}Ok(())
    }
    pub(super) fn visit(&self,b:&mut Budget<'_>,mut accept:impl FnMut(&[u8],&mut Budget<'_>)->Result<()>)->Result<()>{
        if (BLOB_BYTES as u64).checked_mul(4).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: streamed persistence buffer".into());}
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: immutable codec spool")?;
        if file.len()?!=self.bytes{return Err("E_INTEGRITY: actual streamed output extent changed".into());}
        let mut buffer=vec![0u8;BLOB_BYTES];let mut offset=0;let mut digest=Sha256::new();
        while offset<self.bytes{let count=usize::try_from((self.bytes-offset).min(BLOB_BYTES as u64))?;
            b.charge(count as u64/16+1,count as u64)?;file.read_at(offset,&mut buffer[..count])?;digest.update(&buffer[..count]);accept(&buffer[..count],b)?;offset+=count as u64;
        }
        if file.len()?!=self.bytes||format!("{:x}",digest.finalize())!=self.sha256{return Err("E_INTEGRITY: actual codec output hash changed before task publication".into());}Ok(())
    }
}

pub(crate) struct TaskOutputWriter{binding:TaskReadBinding,file:bounded_store::StageFile,position:u64,length:u64}
impl TaskOutputWriter{
    /// The byte debit is growth, while every overwrite still spends work.
    /// Holes are forbidden; incomplete headers stay private until finish.
    pub(crate) fn write_at(&mut self,offset:u64,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{
        if offset>self.length{return Err("E_RANGE: sparse task output is not an actual codec stream".into());}
        let next=offset.checked_add(bytes.len()as u64).ok_or("E_LIMIT: codec output extent")?;
        // The filesystem quota inventory has an explicit 4096-entry ceiling.
        // Admit that host work as well as every actual encoded byte write.
        b.charge((bytes.len()as u64).div_ceil(16)+4097,0)?;self.binding.outputs.charge(next.saturating_sub(self.length))?;
        self.file.write_at(offset,bytes)?;self.length=self.length.max(next);self.position=next;Ok(())
    }
    pub(crate) fn write(&mut self,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{self.write_at(self.position,bytes,b)}
    /// Reopen bounded ranges of this owner's private, not-yet-published
    /// output. Independent codec observers cannot read gaps or another spool.
    pub(crate) fn observe_range(&mut self,offset:u64,bytes:&mut[u8],b:&mut Budget<'_>)->Result<()>{
        let count=u64::try_from(bytes.len())?;
        if count>64<<10||offset.checked_add(count).is_none_or(|end|end>self.length){
            return Err("E_RANGE: bounded actual private codec observation range".into());
        }
        b.charge(count.div_ceil(16)+1,count)?;
        self.file.read_at(offset,bytes)
    }
    pub(crate) fn written_extent(&self)->u64{self.length}
    pub(crate) fn finish(mut self,b:&mut Budget<'_>)->Result<Value>{
        let journal=Journal::open(&self.binding.root,self.binding.policy.clone(),false,b)?;self.binding.live(&journal)?;
        if self.length==0||self.file.len()?!=self.length{return Err("E_INTEGRITY: complete nonempty actual codec output required".into());}
        self.file.sync()?;
        if BLOB_BYTES as u64>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: streamed codec hash buffer".into());}
        let mut hash=Sha256::new();let mut offset=0u64;let mut buffer=vec![0u8;BLOB_BYTES];
        while offset<self.length{let count=usize::try_from((self.length-offset).min(BLOB_BYTES as u64))?;b.charge(count as u64/16+1,count as u64)?;
            self.file.read_at(offset,&mut buffer[..count])?;hash.update(&buffer[..count]);offset+=count as u64;}
        let sha256=format!("{:x}",hash.finalize());let namespace=self.binding.outputs.namespace.clone();let revision=self.binding.outputs.revision.clone();
        let scope=json!({"task":self.binding.task,"checkpoint":self.binding.checkpoint,"claim":self.binding.claim,"fence":self.binding.fence,
            "namespace":namespace,"revision":revision,"bytes":self.length,"sha256":sha256});
        let token=digest("actual-task-native-stream",&scope)?;let mut reference=scope;reference["taskStream"]=json!(token);
        let output=Arc::new(StreamedOutput{file:Mutex::new(self.file),reference:reference.clone(),task:self.binding.task.clone(),checkpoint:self.binding.checkpoint.clone(),
            claim:self.binding.claim.clone(),fence:self.binding.fence,namespace,revision,bytes:self.length,sha256});
        let extra=output.resident_bytes()?.checked_add(token.len()as u64+256).ok_or("E_LIMIT: task codec index")?;
        let current=self.binding.outputs.resident_bytes()?;
        if current.checked_add(extra).is_none_or(|bytes|bytes>self.binding.outputs.metadata_limit){return Err("E_RESOURCE_EXHAUSTED: retained codec result index".into());}
        self.binding.live(&journal)?;
        let mut values=self.binding.outputs.values.lock().map_err(|_|"E_INTERNAL: task codec result registry")?;
        if let Some(prior)=values.get(&token){if prior.reference!=reference{return Err("E_INTEGRITY: actual task output identity collision".into());}}
        else{values.insert(token,output);}Ok(reference)
    }
}

impl TaskReadBinding{
    pub(crate) fn owned_by(&self,namespace:&str,revision:&str)->bool{namespace==self.outputs.namespace&&revision==self.outputs.revision}
    pub(crate) fn actual_handle(&self,q:&Value)->Result<&Artifact>{
        self.authorize(q)?;let artifact=super::super::field(q,"artifact")?;
        let actual=self.artifacts.get(artifact).ok_or("E_PERMISSION: retained codec source outside captured task closure")?;
        if q["name"]!=actual.name||q["role"]!=actual.role||q["mediaType"]!=actual.media_type||q["bytes"].as_u64()!=Some(actual.bytes)||q["sha256"]!=actual.sha256||q["readOnly"]!=true{
            return Err("E_INTEGRITY: codec source descriptor differs from actual captured artifact".into());}Ok(actual)
    }
    /// Match a complete ordered frame manifest against the live task's
    /// already authenticated artifact roster once, with bounded metadata only.
    /// No caller descriptor can insert bytes into this index.
    pub(crate) fn indexed_frame_sources<'a>(&'a self,frames:&[Value],b:&mut Budget<'_>)
        ->Result<Option<Vec<(&'a str,&'a Artifact)>>>{
        if frames.iter().all(|row|row["journal"].is_null()){return Ok(None);}
        let mut requested=BTreeMap::new();
        let mut result=Vec::new();result.try_reserve_exact(frames.len())?;result.resize(frames.len(),None);
        let work=u64::from(frames.len().max(1).ilog2()+1).checked_mul(12).ok_or("E_LIMIT: journal index work")?;
        for (index,row) in frames.iter().enumerate(){
            let q=&row["journal"];
            let name=super::super::field(q,"name")?;
            let hash=super::super::field(q,"sha256")?;
            b.charge(work.saturating_add(u64::try_from(name.len())?).saturating_add(64),0)?;
            if row["index"].as_u64()!=Some(u64::try_from(index)?)||!row["retained"].is_null()||
                hash.len()!=64||!hash.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))||
                requested.insert((name,hash),index).is_some(){
                return Err("E_INTEGRITY: ordered uniquely identified retained animation frames".into());
            }
        }
        for (id,artifact) in self.artifacts.iter(){
            b.charge(work.saturating_add(u64::try_from(artifact.name.len())?),0)?;
            let Some(&index)=requested.get(&(artifact.name.as_str(),artifact.sha256.as_str())) else{continue};
            if result[index].replace((id.as_str(),artifact)).is_some(){
                return Err("E_INTEGRITY: multiple captured frame artifacts claim the same exact journal identity".into());
            }
        }
        let mut matches=Vec::new();matches.try_reserve_exact(frames.len())?;
        for entry in result{matches.push(entry.ok_or("E_EVIDENCE: exact frame absent from the authenticated current checkpoint")?);}
        Ok(Some(matches))
    }
    pub(crate) fn output_writer(&self,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<TaskOutputWriter>{
        if !self.owned_by(namespace,revision){return Err("E_PERMISSION: streamed codec output needs the actual task owner".into());}
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;self.live(&journal)?;
        b.charge(4097,0)?;let file=journal.storage.stage_output()?;Ok(TaskOutputWriter{binding:self.clone(),file,position:0,length:0})
    }
    pub(crate) fn produced(&self,reference:&Value,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Arc<StreamedOutput>>{
        let key=super::super::field(reference,"taskStream")?;
        let values=self.outputs.values.lock().map_err(|_|"E_INTERNAL: actual codec output registry")?;
        let output=values.get(key).filter(|value|value.reference==*reference&&value.namespace==namespace&&value.revision==revision)
            .ok_or("E_EVIDENCE: output handle is not an actual codec stream from this live task owner")?.clone();drop(values);
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;self.live(&journal)?;Ok(output)
    }
    pub(crate) fn streamed_bytes(&self)->u64{self.outputs.written.load(Ordering::Acquire)}
}

#[cfg(test)]
mod future_stream_regressions{
    use super::*;
    use crate::neutral::{NamespaceId,SemanticId};
    struct Boundary;
    impl Admission for Boundary{
        fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
        fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
        fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    }
    fn limits()->Limits{Limits{work:100_000_000,read_bytes:256<<20,output_bytes:32<<20,memory_bytes:64<<20,depth:128,branches:1_000_000}}
    fn specification(id:&str)->TaskSpec{
        let namespace=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);let semantic=SemanticId{namespace,local:[0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,2]};
        let pin=Digest::chunk(ChunkKind::NATIVE,b"future streaming arithmetic fixture").to_string();
        TaskSpec{protocol:FORMAT.into(),id:id.into(),entry:Entry{namespace:namespace.to_string(),revision:pin.clone(),operation:"owned-unit".into(),mechanism:semantic.to_string(),body:pin.clone(),contract:pin.clone(),closure:pin.clone()},
            request:json!({"purpose":"future actual byte streaming regression"}),context:json!({}),pins:vec![Pin{namespace:namespace.to_string(),revision:pin.clone(),manifest:pin.clone(),roots:BTreeSet::from([pin])}],
            streams:BTreeMap::from([("root".into(),SeedStream{seed:"11".repeat(32),counter:0})]),numeric_policy:json!("strict-reference-v1"),dependencies:vec![],priority:0,
            resources:Resources{work:100_000_000,memory_bytes:32<<20,read_bytes:128<<20,output_bytes:32<<20,wall_nanos:60_000_000_000,cpu_nanos:60_000_000_000},continuation_protocol:Some("asterion.continuation/1".into()),rebase:None}
    }
    fn outcome(call:&StageCall,stream:Arc<StreamedOutput>)->Result<StageOutcome>{
        let receipt=json!({"namespace":call.spec.entry.namespace,"revision":call.spec.entry.revision,"sha256":stream.sha256()});
        Ok(StageOutcome{status:StageStatus::Completed,phase:"complete authored stream".into(),native_state:json!({"actual":"future bytes"}),continuation:Value::Null,
            streams:call.advanced_streams("root")?,outputs:vec![OwnedBytes{name:"authored-stream".into(),role:"native-export".into(),media_type:"application/octet-stream".into(),bytes:Vec::new(),stream:Some(stream),receipt}],
            retained_artifacts:BTreeSet::new(),receipt:json!({"unitBoundary":"actual storage only; no native product quality claim"}),pure:true,work:32,read_bytes:0})
    }
    fn timing()->Timing{Timing{wall_nanos:1,thread_cpu_nanos:1,process_cpu_nanos:1,process_cpu_is_shared:true}}
    #[test]
    fn new_journal_payloads_spend_output_before_write_and_dedup_spends_reads_only()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;let payload=b"authored future journal quota counterexample";
        let mut denied=Budget::new(limits(),&cancel);denied.limits.output_bytes=0;
        assert!(journal.write(&mut denied,|db,policy,_,b|put_blob(db,ChunkKind::NATIVE.0,payload,policy,b)).is_err());
        let empty:u64=journal.db.query_row("SELECT COUNT(*) FROM blobs",[],|row|row.get(0))?;assert_eq!(empty,0);
        let before=b.output_bytes;journal.write(&mut b,|db,policy,_,b|put_blob(db,ChunkKind::NATIVE.0,payload,policy,b))?;
        assert_eq!(b.output_bytes-before,payload.len()as u64);let output=b.output_bytes;let reads=b.read_bytes;
        journal.write(&mut b,|db,policy,_,b|put_blob(db,ChunkKind::NATIVE.0,payload,policy,b))?;
        assert_eq!(b.output_bytes,output);assert!(b.read_bytes>=reads+payload.len()as u64);Ok(())
    }
    #[test]
    fn actual_stream_larger_than_inline_allowance_is_published_in_verified_chunks()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.submit(specification("large-stream"),&Boundary,&mut b)?;
        let lease=journal.claim_task("unit","large-stream",&Boundary,&mut b)?.lease.ok_or("actual claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&lease.call);
        let mut writer=binding.output_writer(&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
        let bytes=vec![0x6du8;64<<10];for _ in 0..272{writer.write(&bytes,&mut b)?;}
        let reference=writer.finish(&mut b)?;let stream=binding.produced(&reference,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
        let mut outcome=outcome(&lease.call,stream)?;outcome.work=b.work;outcome.read_bytes=b.read_bytes;
        let mut persistence=Budget::new(limits(),&cancel);persistence.limits.memory_bytes=32<<20;
        journal.complete(&lease,outcome,timing(),&Boundary,&mut persistence)?;
        let(_,checkpoint)=journal.historical_checkpoint("large-stream",None,&mut persistence)?;
        let actual=journal.artifact_info("large-stream",None,&checkpoint.artifacts[0],&mut persistence)?;
        assert_eq!(actual.bytes,17<<20);assert!(actual.chunks.len()>1);assert!(binding.outputs.resident_bytes()?<64<<10);
        assert_eq!(journal.read_artifact("large-stream",&checkpoint.artifacts[0],(17<<20)-16,17<<20,&mut persistence)?,vec![0x6d;16]);
        assert!(binding.produced(&reference,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut persistence).is_err());Ok(())
    }
    #[test]
    fn recovered_artifact_ranges_address_only_real_intersected_chunks_and_reject_bad_layout()->Result<()>{
        let directory=tempfile::tempdir()?;let inputs=tempfile::tempdir()?;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let unit=BLOB_BYTES;let mut original=vec![0x16;unit];
        original.extend(vec![0x29;unit]);original.extend(vec![0x3c;unit]);original.extend([0x4d;17]);
        let path=inputs.path().join("original");std::fs::write(&path,&original)?;
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        journal.submit_with_inputs(specification("fixed-chunk-range"),&[SourceFile{name:"original".into(),
            role:"authored-original".into(),media_type:"application/octet-stream".into(),path,
            bytes:original.len()as u64,receipt:json!({"actualFixture":"exact retained chunk addressing"})}],&Boundary,&mut b)?;
        let (_,cp)=journal.historical_checkpoint("fixed-chunk-range",Some(0),&mut b)?;
        let id=&cp.artifacts[0];let buffer=HistoricalBuffer::capture(&journal,"fixed-chunk-range",0,id,&mut b)?;
        let mut range=Budget::new(limits(),&cancel);
        let start=(2*unit-3)as u64;let end=(2*unit+4)as u64;
        assert_eq!(buffer.read(start,end,&mut range)?,[0x29,0x29,0x29,0x3c,0x3c,0x3c,0x3c]);
        assert_eq!(range.read_bytes,2*unit as u64);
        let before=range.read_bytes;
        assert_eq!(buffer.read((3*unit+14)as u64,(3*unit+17)as u64,&mut range)?,[0x4d;3]);
        assert_eq!(range.read_bytes-before,17);
        let before=range.read_bytes;
        assert!(buffer.read(unit as u64,unit as u64,&mut range)?.is_empty());
        assert_eq!(range.read_bytes,before);
        assert!(buffer.read(0,original.len()as u64+1,&mut range).is_err());
        let mut wrong=journal.artifact_info("fixed-chunk-range",Some(0),id,&mut b)?;
        wrong.chunks[0].bytes-=1;wrong.chunks[1].bytes+=1;
        assert!(wrong.validate_layout(&mut b).unwrap_err().to_string().contains("fixed chunk layout"));
        buffer.verify(&mut b)?;
        Ok(())
    }
    #[test]
    fn altered_bytes_forged_handle_and_wrong_owner_never_publish()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.submit(specification("tampered-stream"),&Boundary,&mut b)?;
        let lease=journal.claim_task("unit","tampered-stream",&Boundary,&mut b)?.lease.ok_or("actual claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&lease.call);
        assert!(binding.output_writer("another-owner",&lease.call.spec.entry.revision,&mut b).is_err());
        let mut writer=binding.output_writer(&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;writer.write(b"actual future byte fixture",&mut b)?;
        let reference=writer.finish(&mut b)?;let mut forged=reference.clone();forged["sha256"]=json!("0".repeat(64));
        assert!(binding.produced(&forged,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b).is_err());
        let stream=binding.produced(&reference,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
        stream.file.lock().unwrap().write_at(0,b"z")?;
        assert!(journal.complete(&lease,outcome(&lease.call,stream)?,timing(),&Boundary,&mut b).is_err());
        let(_,unchanged)=journal.historical_checkpoint("tampered-stream",None,&mut b)?;assert_eq!(unchanged.stage,0);assert!(unchanged.artifacts.is_empty());Ok(())
    }
    #[test]
    fn real_audio_blocks_are_mastered_and_encoded_through_captured_handles()->Result<()>{
        let directory=tempfile::tempdir()?;let inputs=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let mut originals=Vec::new();for(index,values)in[vec![0.25,-0.5],vec![1.,-0.75]].into_iter().enumerate(){
            let bytes=crate::owned_signal::blocks::float_wav(&json!({"layout":"NCT","sampleRate":48000,"bitDepth":64}),&json!({"shape":[1,1,2],"values":values}),
                &mut crate::owned_inference::Budget::new(1<<20,100_000),&cancel)?;
            let path=inputs.path().join(format!("original-{index}"));std::fs::write(&path,&bytes)?;
            originals.push(SourceFile{name:format!("block-{index}"),role:"authored-audio".into(),media_type:"audio/wav".into(),path,bytes:bytes.len()as u64,receipt:json!({"actualFixture":"math only"})});
        }
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.submit_with_inputs(specification("audio-stream"),&originals,&Boundary,&mut b)?;drop(inputs);
        let lease=journal.claim_task("unit","audio-stream",&Boundary,&mut b)?.lease.ok_or("actual claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&lease.call);let description=binding.describe();
        let mut blocks=Vec::new();for index in 0..2{let handle=description["artifacts"].as_array().unwrap().iter().find(|row|row["name"]==format!("block-{index}")).ok_or("retained source")?;
            blocks.push(json!({"startSample":index*2,"retained":handle}));}
        let profile=json!({"schema":"asterion.signal/1","operation":"master-blocks","numericPolicy":"strict-reference-v1","maximumBlocks":8,"maximumSamples":32,"maximumSources":4,"oversampling":4,"support":8});
        let actual=crate::owned_signal::stream::master(&profile,&json!({"blocks":blocks,"references":[],"sampleRate":48000,"ceiling":0.9}),&binding,&mut b)?;
        let encoded=crate::owned_signal::stream::encode(&json!({"schema":"asterion.codec/1","layout":"audio-blocks","input":"media","format":"wav","sampleRate":48000,"bitDepth":24,"maximumBlocks":8,"maximumSamples":32}),
            &json!({"media":actual["signal"]}),&binding,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
        assert!(encoded["bytes"].get("nativeBytes").is_none());let stream=binding.produced(&encoded["bytes"],&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
        let mut bytes=Vec::new();stream.visit(&mut b,|part,_|{bytes.extend_from_slice(part);Ok(())})?;
        let mut reader=hound::WavReader::new(std::io::Cursor::new(bytes))?;assert_eq!(reader.duration(),4);assert_eq!(reader.spec().sample_rate,48000);
        let decoded=reader.samples::<i32>().collect::<std::result::Result<Vec<_>,_>>()?;let gain=actual["measurement"]["masterGain"].as_f64().unwrap();
        let expected=[0.25,-0.5,1.0,-0.75].into_iter().map(|value|crate::owned_signal::blocks::quantize(value*gain,24)).collect::<Result<Vec<_>>>()?;assert_eq!(decoded,expected);Ok(())
    }
    #[test]
    fn native_animation_windows_resume_without_replacing_frames_and_stream_the_complete_apng()->Result<()>{
        let directory=tempfile::tempdir()?;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(limits(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        journal.submit(specification("animation-stream"),&Boundary,&mut b)?;
        let program=json!({"layout":"animation-window","windowFrames":2,"width":1,"height":1,"maximumFrames":3,
            "overlapFrames":1,"maximumOverlapRms":0,"maximumOverlapAbsolute":0,"maximumEncodedFrameBytes":4096,
            "latentShape":[1,1,2,1,1],"codecFactor":1});
        let tensor=|values:[i32;6]|json!({"shape":[1,3,2,1,1],"values":values});
        let retain=|binding:&TaskReadBinding,call:&StageCall,offset:usize,prior:&Value,values:[i32;6],b:&mut Budget<'_>|{
            crate::owned_animation_windows::retain(&program,&json!({"media":{"proposal":tensor(values),"priorTail":prior,
                "offset":offset,"totalFrames":3,
                "latent":{"shape":[1,1,2,1,1],"values":[offset as f64+0.125,offset as f64-0.25]}}}),binding,&call.spec.entry.namespace,&call.spec.entry.revision,b)
        };
        let outcome_for=|actual:&Value,binding:&TaskReadBinding,call:&StageCall,b:&mut Budget<'_>|->Result<StageOutcome>{
            let ns=&call.spec.entry.namespace;let rev=&call.spec.entry.revision;
            let make=|row:&Value,name:String,b:&mut Budget<'_>|->Result<OwnedBytes>{
                let stream=binding.produced(&row["bytes"],ns,rev,b)?;
                Ok(OwnedBytes{name,role:"native-export".into(),media_type:crate::operative::field(row,"mime")?.into(),
                    bytes:Vec::new(),receipt:json!({"namespace":ns,"revision":rev,"sha256":stream.sha256()}),stream:Some(stream)})
            };
            let mut outputs=Vec::new();
            for frame in actual["retained"].as_array().ok_or("actual fixture frame outputs")?{
                outputs.push(make(frame,format!("planar-frame-{}",frame["index"]),b)?);
            }
            outputs.push(make(&actual["nativeWindow"],format!("planar-window-{}",actual["nativeWindow"]["firstFrame"]),b)?);
            Ok(StageOutcome{status:StageStatus::Yielded,phase:"retained owned planar window".into(),
                native_state:json!({"nextIndex":actual["nextIndex"]}),
                continuation:json!({"nativeTail":actual["nativeTail"],"offset":actual["nextIndex"]}),
                streams:call.advanced_streams("root")?,outputs,retained_artifacts:call.prior.artifacts.iter().cloned().collect(),
                receipt:json!({"observedScope":"authored window storage and APNG re-opening"}),pure:true,work:b.work,read_bytes:b.read_bytes})
        };
        let first=journal.claim_task("unit","animation-stream",&Boundary,&mut b)?.lease.ok_or("first actual window claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&first.call);
        let actual=retain(&binding,&first.call,0,&Value::Null,[1,-1,-1,1,-1,-1],&mut b)?;
        let outcome=outcome_for(&actual,&binding,&first.call,&mut b)?;
        let mut persistence=Budget::new(limits(),&cancel);
        journal.complete(&first,outcome,timing(),&Boundary,&mut persistence)?;
        let(_,checkpoint)=journal.historical_checkpoint("animation-stream",None,&mut persistence)?;
        assert_eq!(checkpoint.artifacts.len(),3);
        drop(journal);
        // Recreate the storage reader and run the next claim only from the
        // actual durable checkpoint. A wrong overlap must not spend any frame output.
        let mut b=Budget::new(limits(),&cancel);
        // A read-only reopen can inspect the durable checkpoint, but
        // only the authorized scheduler writer may claim its next stage.
        let mut reader=Journal::open(directory.path(),Policy::default(),false,&mut b)?;
        let (_,readback)=reader.historical_checkpoint("animation-stream",None,&mut b)?;
        assert_eq!(readback.stage,checkpoint.stage);
        assert!(reader.claim_task("unit","animation-stream",&Boundary,&mut b).is_err());
        drop(reader);
        let mut b=Budget::new(limits(),&cancel);
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        // A committed stage has no authority to publish again, but its
        // live operating-system lease still excludes another executor.
        let blocked=journal.claim_task("unit","animation-stream",&Boundary,&mut b)?;
        assert!(blocked.lease.is_none());
        assert!(blocked.pending.iter().any(|entry|entry["reason"]=="live_execution_lease"));
        assert!(journal.validate_claim(&first.call,&mut b).is_err());
        drop(first);
        let next=journal.claim_task("unit","animation-stream",&Boundary,&mut b)?.lease.ok_or("resumed actual window claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&next.call);
        let tail=&next.call.prior.continuation["nativeTail"];
        assert!(retain(&binding,&next.call,2,tail,[1,-1,-1,-1,-1,1],&mut b).is_err());
        assert_eq!(binding.streamed_bytes(),0);
        let actual=retain(&binding,&next.call,2,tail,[-1,-1,1,-1,-1,1],&mut b)?;
        assert_eq!(actual["retained"].as_array().unwrap().len(),1);
        assert_eq!(actual["retained"][0]["index"],2);
        let outcome=outcome_for(&actual,&binding,&next.call,&mut b)?;
        let mut persistence=Budget::new(limits(),&cancel);
        journal.complete(&next,outcome,timing(),&Boundary,&mut persistence)?;
        drop(next);
        let mut b=Budget::new(limits(),&cancel);
        let final_claim=journal.claim_task("unit","animation-stream",&Boundary,&mut b)?.lease.ok_or("actual final animation claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&final_claim.call);
        let inventory=binding.describe();
        assert!(checkpoint.artifacts.iter().all(|id|final_claim.call.prior.artifacts.contains(id)));
        for (start,origin,expected) in [(0,0,[0.125,-0.25]),(2,1,[2.125,1.75])]{
            let name=format!("planar-window-{start}");
            let mut matching=inventory["artifacts"].as_array().ok_or("actual authenticated artifact inventory")?
                .iter().filter(|row|row["name"]==name);
            let handle=matching.next().ok_or("actual retained native window")?;
            assert!(matching.next().is_none());
            let record=crate::operative::field(handle,"artifact")?;
            // Names are descriptive labels, not immutable record identities.
            let stage=Some(final_claim.call.prior.stage);
            assert!(journal.artifact_info("animation-stream",stage,&name,&mut b).is_err());
            let info=journal.artifact_info("animation-stream",stage,record,&mut b)?;
            assert_eq!(handle["sha256"],info.sha256);
            let resolved=journal.resolve_artifact("animation-stream",stage,&name,&info.sha256,&mut b)?;
            assert_eq!(resolved["artifact"],record);
            assert_eq!(resolved["stage"],final_claim.call.prior.stage);
            assert!(journal.resolve_artifact("animation-stream",stage,&name,&"0".repeat(64),&mut b).is_err());
            if start==0{
                assert_eq!(journal.artifact_info("animation-stream",Some(checkpoint.stage),record,&mut b)?.sha256,info.sha256);
            }else{
                assert!(journal.artifact_info("animation-stream",Some(checkpoint.stage),record,&mut b).is_err());
                assert!(journal.resolve_artifact("animation-stream",Some(checkpoint.stage),&name,&info.sha256,&mut b).is_err());
            }
            let bytes=journal.read_artifact_at("animation-stream",stage,record,0,info.bytes,&mut b)?;
            let native:Value=serde_json::from_slice(&bytes)?;
            assert_eq!(native["productionLatent"]["originFrame"],origin);
            assert_eq!(native["productionLatent"]["values"],json!(expected));
            assert_eq!(native["firstFrame"],start);
        }
        let mut frames=Vec::new();
        for index in 0..3{
            let handle=inventory["artifacts"].as_array().unwrap().iter().find(|row|row["name"]==format!("planar-frame-{index}"))
                .ok_or("actual retained animation frame")?;
            frames.push(json!({"index":index,"duration":{"numerator":7,"denominator":100},"retained":handle}));
        }
        let encoded=crate::owned_animation_stream::encode(&json!({"format":"apng","maximumFrames":3,"maximumFramePixels":1,
            "maximumEncodedFrameBytes":4096}),&json!({"media":{"schema":"asterion.native-animation-frames/1","width":1,"height":1,"plays":1,"frames":frames}}),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        assert_eq!(encoded["metadata"]["byteObservation"]["frames"],3);
        let stream=binding.produced(&encoded["bytes"],&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        let mut bytes=Vec::new();stream.visit(&mut b,|part,_|{bytes.extend_from_slice(part);Ok(())})?;
        let decoded=crate::owned_video::decode(&json!({"maximumFrames":3,"maximumPixels":3,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":4096}),&json!({}),&bytes,
            &mut crate::owned_inference::Budget::new(1<<24,1<<21),&cancel)?;
        assert_eq!(decoded["frames"]["shape"],json!([1,4,3,1,1]));
        let expected=[1.,-1.,-1.,-1.,1.,-1.,-1.,-1.,1.,1.,1.,1.];
        assert_eq!(decoded["frames"]["values"].as_array().unwrap().iter().map(|v|v.as_f64().unwrap()).collect::<Vec<_>>(),expected);
        assert_eq!(decoded["durations"],json!(vec![json!({"numerator":7,"denominator":100});3]));
        let movie_frames=frames.iter().cloned().map(|mut row|{row["duration"]=json!({"numerator":1,"denominator":100003});row}).collect::<Vec<_>>();
        let movie=crate::owned_animation_stream::encode(&json!({"format":"mov","maximumFrames":3,"maximumFramePixels":1,
            "maximumEncodedFrameBytes":4096}),&json!({"media":{"schema":"asterion.native-animation-frames/1","width":1,"height":1,"plays":1,"frames":movie_frames}}),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        assert_eq!(movie["metadata"]["byteObservation"]["frames"],3);
        assert_eq!(movie["metadata"]["byteObservation"]["exactClock"],true);
        assert_eq!(movie["metadata"]["byteObservation"]["originalFrameDigestMatch"],true);
        assert_eq!(movie["metadata"]["byteObservation"]["completePayloadCoverage"],true);
        let journal_frames=frames.iter().map(|row|json!({
            "index":row["index"],"duration":row["duration"],
            "journal":{"name":row["retained"]["name"],"sha256":row["retained"]["sha256"]}})).collect::<Vec<_>>();
        let mut wrong=journal_frames.clone();
        wrong[0]["journal"]["sha256"]=json!("0".repeat(64));
        assert!(binding.indexed_frame_sources(&wrong,&mut b).is_err());
        let mut repeated=journal_frames.clone();
        let other=repeated[1]["journal"].clone();
        repeated[0]["journal"]=other;
        assert!(binding.indexed_frame_sources(&repeated,&mut b).is_err());
        let verified=crate::owned_animation_stream::encode(&json!({"format":"apng","maximumFrames":3,"maximumFramePixels":1,
            "maximumEncodedFrameBytes":4096}),&json!({"media":{"schema":"asterion.native-animation-frames/1",
                "width":1,"height":1,"plays":1,"frames":journal_frames}}),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        assert_eq!(verified["sha256"],encoded["sha256"]);
        // All conventional formats must consume the same authenticated
        // compact journal roster without repeated whole-inventory scans.
        let ugoira_program=json!({"format":"ugoira","maximumFrames":3,"maximumFramePixels":1,"maximumEncodedFrameBytes":4096});
        let ugoira_input=|rows:&[Value]|json!({"media":{"schema":"asterion.native-animation-frames/1",
            "width":1,"height":1,"plays":1,"frames":rows}});
        let archive=crate::owned_animation_stream::encode(&ugoira_program,&ugoira_input(&frames),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        let indexed_archive=crate::owned_animation_stream::encode(&ugoira_program,&ugoira_input(&journal_frames),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b)?;
        assert_eq!(indexed_archive["sha256"],archive["sha256"]);
        assert_eq!(indexed_archive["metadata"]["frameCount"],3);
        assert_eq!(indexed_archive["metadata"]["exactRationalDelays"],true);
        assert_eq!(indexed_archive["metadata"]["sourceFramesReopened"],true);
        assert!(crate::owned_animation_stream::encode(&ugoira_program,&ugoira_input(&wrong),
            &binding,&final_claim.call.spec.entry.namespace,&final_claim.call.spec.entry.revision,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn sample_reuse_crosses_authenticated_audio_artifact_boundaries()->Result<()>{
        let directory=tempfile::tempdir()?;let inputs=tempfile::tempdir()?;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
        let actual=[0.2,-0.2,0.2,-0.2,0.3,0.3,-0.3,-0.3,-0.5,0.5,0.5,-0.5];
        let mut originals=Vec::new();
        for(index,values)in[&actual[..5],&actual[5..9],&actual[9..]].into_iter().enumerate(){
            let bytes=crate::owned_signal::blocks::float_wav(&json!({"layout":"NCT","sampleRate":48000,"bitDepth":64}),
                &json!({"shape":[1,1,values.len()],"values":values}),&mut crate::owned_inference::Budget::new(1<<20,100_000),&cancel)?;
            let path=inputs.path().join(format!("fingerprint-block-{index}"));std::fs::write(&path,&bytes)?;
            originals.push(SourceFile{name:format!("fingerprint-block-{index}"),role:"authored-audio".into(),media_type:"audio/wav".into(),
                path,bytes:bytes.len()as u64,receipt:json!({"actualFixture":"exact cross-boundary sample shapes"})});
        }
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        journal.submit_with_inputs(specification("fingerprint-stream"),&originals,&Boundary,&mut b)?;drop(inputs);
        let lease=journal.claim_task("unit","fingerprint-stream",&Boundary,&mut b)?.lease.ok_or("actual sample fingerprint claim")?;
        let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&lease.call);let description=binding.describe();
        let mut blocks=Vec::new();
        for (index,start) in [0,5,9].into_iter().enumerate(){
            let handle=description["artifacts"].as_array().unwrap().iter().find(|row|row["name"]==format!("fingerprint-block-{index}")).ok_or("actual retained source")?;
            blocks.push(json!({"startSample":start,"retained":handle}));
        }
        // Independent, normalized vectors for each four-sample shape, rather
        // than invoking the production observer to create the oracle.
        let references=json!([{"id":"known-exact","source":"native-source-fixture","kind":"sample-fingerprint",
            "calibration":"independent-frame-law","minimumCorrelation":0.99,"minimumConsecutiveWindows":3,
            "fingerprint":{"schema":"asterion.native-sample-fingerprint/1","startSample":0,"samples":12,"amplitudeFloor":0.001,
                "geometry":{"sampleRate":48000,"windowSamples":4,"hopSamples":4,"bins":4},
                "channels":[[[0.5,-0.5,0.5,-0.5],[0.5,0.5,-0.5,-0.5],[-0.5,0.5,0.5,-0.5]]]}}]);
        let policy=json!({"schema":"asterion.signal/1","operation":"music-fingerprint-verify-stream","numericPolicy":"strict-reference-v1",
            "maximumBlocks":4,"maximumSamples":32,"maximumFingerprints":2,"maximumFingerprintWindows":8,
            "maximumFingerprintBins":8,"maximumFingerprintChannels":1});
        let request=json!({"signal":{"schema":"asterion.audio-blocks/1","sampleRate":48000,"channels":1,"samples":12,
            "gain":0.75,"blocks":blocks},"sampleRate":48000,"references":references});
        let match_=crate::owned_signal::stream::fingerprint(&policy,&request,&binding,&mut b)?;
        assert_eq!(match_["measurement"]["veto"],true);
        assert_eq!(match_["measurement"]["matches"][0]["consecutiveWindows"],3);
        assert_eq!(match_["measurement"]["matches"][0]["sampleSpan"],12);
        let mut discontinuous=request;discontinuous["signal"]["blocks"][1]["startSample"]=json!(6);
        let before=b.limits.memory_bytes;
        assert!(crate::owned_signal::stream::fingerprint(&policy,&discontinuous,&binding,&mut b).is_err());
        assert_eq!(b.limits.memory_bytes,before);
        Ok(())
    }
}
