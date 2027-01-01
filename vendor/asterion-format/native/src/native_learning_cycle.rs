//! Native, restartable learning orchestration over existing owned mechanisms,
//! independent evaluator authority and ordinary candidate publication. Private
//! host state is a work checkpoint; accepted knowledge remains in .asterion.
use super::*;
use ed25519_dalek::Signer;
use fs2::FileExt;
use std::{fs::{File,OpenOptions},io::{BufWriter,Read,Seek,SeekFrom,Write}};

#[path="native_learning_d17.rs"]mod worked_d17;
#[path="native_learning_projector.rs"]mod learned_projector;
#[path="native_learning_rollback.rs"]mod publication_rollback;
#[path="native_nexus_index_history.rs"]mod nexus_history;
pub(super) use nexus_history::{Roster as NexusIndexRoster,Traversal as NexusIndexTraversal};
#[path="native_learning_d18_read.rs"]mod worked_d18;
#[path="native_learning_governance.rs"]mod governance;
#[path="native_learning_observation.rs"]mod observation;
#[path="native_learning_candidate.rs"]mod candidate;
#[path="native_acquisition_history_cache.rs"]mod history_cache;

fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}
fn proof(key:&ed25519_dalek::SigningKey,domain:&str,body:&Value,b:&mut Budget<'_>)->Result<(Value,u64)>{
    let extent=operative::canonical_count_metered(body,&mut |work|b.charge(work,0))?;
    let digest=operative::digest_write_metered(domain,body,extent,std::io::sink(),&mut |work|b.charge(work,0))?;
    Ok((json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}),extent))
}
/// Exact additive envelope layout before the large body moves into it.
fn work_envelope_plan(placeholder:&Value,body_extent:u64,body_held:u64,body_scratch:u64,b:&mut Budget<'_>)
    ->Result<(u64,u64,u64)>{
    if placeholder.as_object().is_none_or(|fields|fields.len()!=2)||placeholder.get("body")!=Some(&Value::Null)||!placeholder["proof"].is_object(){
        return Err("E_INVARIANT: fixed signed checkpoint envelope skeleton".into());
    }
    let extent=operative::canonical_count_metered(placeholder,&mut |work|b.charge(work,0))?
        .checked_sub(4).and_then(|n|n.checked_add(body_extent)).ok_or("E_LIMIT: exact signed checkpoint envelope extent")?;
    let null_bytes=crate::native_program::value_bytes(&Value::Null,b.limits.memory_bytes,1)?;
    let resident=crate::native_program::value_bytes(placeholder,b.limits.memory_bytes,0)?
        .checked_sub(null_bytes).and_then(|n|n.checked_add(body_held)).ok_or("E_LIMIT: signed checkpoint envelope residency")?;
    let null_scratch=operative::canonical_scratch_at_depth(&Value::Null,1,&mut |work|b.charge(work,0))?;
    let wrapper=operative::canonical_scratch(&json!({"body":null,"proof":null}),&mut |work|b.charge(work,0))?
        .checked_sub(null_scratch).ok_or("E_INVARIANT: checkpoint canonical wrapper workspace")?;
    let proof_scratch=operative::canonical_scratch_at_depth(&placeholder["proof"],1,&mut |work|b.charge(work,0))?;
    let scratch=wrapper.checked_add(body_scratch.max(proof_scratch)).ok_or("E_LIMIT: exact signed checkpoint envelope workspace")?;
    Ok((extent,resident,scratch))
}
fn verify_work_body(trust:&TrustedKeys,owner:&str,envelope:&Value,other_resident:u64,b:&mut Budget<'_>)->Result<()>{
    let extent=crate::native_program::value_bytes(envelope,b.limits.memory_bytes,0)?;
    let scratch=operative::canonical_scratch(&envelope["body"],&mut |work|b.charge(work,0))?;
    if extent.checked_add(other_resident).and_then(|n|n.checked_add(scratch)).and_then(|n|n.checked_add(8192))
        .is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: signed checkpoint verification workspace".into());
    }
    b.charge(6_400_000,0)?;
    verify_statement_with(trust,owner,&envelope["proof"],
        ||operative::digest_metered("learning-cycle-state",&envelope["body"],&mut |work|b.charge(work,0)))?;
    Ok(())
}
fn identifier(text:&str)->Result<()> {
    if text.is_empty()||text.len()>128||!text.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'-'|b'_')){
        return Err("E_IDENTITY: bounded learning cycle identity".into());
    }Ok(())
}
fn finite(value:&Value)->Result<f64>{value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite frozen learning measure".into())}

// The complete canonical signed checkpoint may be many MiB. A retry
// against the same immutable name compares exact bytes in bounded blocks,
// without loading either file into a second owned buffer.
pub(super) fn persist_work_envelope(mut pending:tempfile::NamedTempFile,path:&Path,bytes:u64,b:&mut Budget<'_>)->Result<bool>{
    // Canonically addressed state envelopes are immutable, unlike CURRENT.
    // Read-only private inode protection enables exact stat-bound summaries.
    #[cfg(unix)]{
        use std::os::unix::fs::PermissionsExt;
        let mode=pending.as_file().metadata()?.permissions().mode();
        pending.as_file().set_permissions(std::fs::Permissions::from_mode(mode&!0o222))?;
    }
    pending.as_file_mut().sync_all()?;
    b.check()?;
    let parent=path.parent().ok_or("E_INVARIANT: learning journal parent")?;
    let staging_name=pending.path().to_owned();
    match pending.persist_noclobber(path){
        Ok(_)=>{
            // Some filesystems install by linking the stage and then
            // unlinking it. Do not report an exact delta until that owned
            // temporary name is confirmed absent.
            match std::fs::remove_file(&staging_name){
                Ok(())=>{},
                Err(error)if error.kind()==std::io::ErrorKind::NotFound=>{},
                Err(error)=>return Err(error.into()),
            }
            operative::durable::sync_directory(parent)?;Ok(true)
        },
        Err(mut conflict)if conflict.error.kind()==std::io::ErrorKind::AlreadyExists=>{
            let metadata=std::fs::symlink_metadata(path)?;
            if !metadata.file_type().is_file()||metadata.len()!=bytes{
                return Err("E_CONFLICT: immutable signed journal extent or type changed".into());
            }
            let mut retained=File::open(path)?;
            let staged=conflict.file.as_file_mut();
            staged.seek(SeekFrom::Start(0))?;
            let mut a=[0u8;8192];let mut z=[0u8;8192];let mut remaining=bytes;
            while remaining!=0{
                let n=remaining.min(a.len() as u64);
                b.charge(n*3,n*2)?;
                let k=n as usize;
                retained.read_exact(&mut a[..k])?;staged.read_exact(&mut z[..k])?;
                if a[..k]!=z[..k]{return Err("E_CONFLICT: immutable signed journal bytes changed".into());}
                remaining-=n;
            }
            if retained.metadata()?.len()!=bytes||staged.metadata()?.len()!=bytes{
                return Err("E_CONFLICT: immutable signed journal extent changed during retry".into());
            }
            b.check()?;
            conflict.file.close()?;
            operative::durable::sync_directory(parent)?;Ok(false)
        }
        Err(error)=>Err(error.error.into()),
    }
}

#[derive(Clone,Copy)]
pub(super) struct WorkFootprint{pub(super) bytes:u64,pub(super) files:u64}
pub(super) struct Work{pub(super) root:PathBuf,_lock:File,maximum:u64,pub(super) storage:u64,exclusive:bool}
/// Observed only while the same exclusive Work guard remains live. This is
/// not persisted and cannot authorize a different directory or later lock.
pub(super) struct WorkGrowth<'a>{work:&'a Work,footprint:WorkFootprint}
impl WorkGrowth<'_>{
    pub(super) fn admit_stage(&self,bytes:u64,entries:u64)->Result<()>{
        if self.footprint.bytes.checked_add(bytes).is_none_or(|n|n>self.work.storage)||
            self.footprint.files.checked_add(entries).is_none_or(|n|n>Work::entry_limit(self.work.storage)){
            return Err("E_RESOURCE_EXHAUSTED: exact learning work staging footprint".into());
        }
        Ok(())
    }
    pub(super) fn installed_page(&mut self,bytes:u64,created:bool)->Result<()>{
        if created{
            self.admit_stage(bytes,1)?;
            self.footprint.bytes+=bytes;self.footprint.files+=1;
        }
        Ok(())
    }
}
// Only a fully verified history under this Work lock can authorize the
// Storage opening pass to retire an unprotected numerical payload.
pub(super) struct VerifiedHistory<'a>{work:&'a Work,protected:BTreeSet<String>}
impl VerifiedHistory<'_>{
    pub(super) fn root(&self)->&Path{&self.work.root}
    pub(super) fn protects(&self,sha:&str)->bool{self.protected.contains(sha)}
}
fn acquisition_state_pins(value:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if value.is_null(){return Ok(BTreeSet::new());}
    let rows=value.as_array().ok_or("E_TYPE: host-protected acquisition state digests")?;
    if (rows.len()as u64).checked_mul(512).is_none_or(|n|n>b.limits.memory_bytes/8){
        return Err("E_RESOURCE_EXHAUSTED: protected acquisition-state index".into());
    }
    let mut pins=BTreeSet::new();
    for row in rows{
        b.branch()?;let pin=row.as_str().ok_or("E_TYPE: exact protected signed state digest")?;
        if Digest::from_str(pin)?.to_string()!=pin||!pins.insert(pin.to_owned()){
            return Err("E_INTEGRITY: canonical unique protected acquisition states required".into());
        }
    }
    Ok(pins)
}
impl Work{
    // One streaming directory visit per 64 KiB of authorized journal
    // storage, preserving the legacy census for small grants. This does
    // not allocate an entry array or relax per-entry work and RAM charges.
    pub(super) fn entry_limit(bytes:u64)->u64{100_000u64.max(bytes>>16)}
    pub(super) fn open(configuration:&Value,id:&str,write:bool)->Result<Self>{
        identifier(id)?;let root=PathBuf::from(operative::field(configuration,"journal")?).join(id);
        if write{std::fs::create_dir_all(&root)?;}
        let lock=OpenOptions::new().read(true).write(write).create(write).truncate(false).open(root.join("LOCK"))?;
        if write{FileExt::try_lock_exclusive(&lock)?;}else{FileExt::try_lock_shared(&lock)?;}
        let maximum=configuration["maximumStateBytes"].as_u64().filter(|v|*v>0&&usize::try_from(*v).is_ok()).ok_or("E_RESOURCE: actual learning checkpoint extent")?;
        let storage=configuration["maximumJournalBytes"].as_u64().filter(|n|*n>=maximum).ok_or("E_RESOURCE: complete learning journal storage grant")?;
        Ok(Self{root,_lock:lock,maximum,storage,exclusive:write})
    }
    pub(super) fn storage_footprint(&self,b:&mut Budget<'_>)->Result<WorkFootprint> {
        let mut size=0u64;let mut files=0u64;
        for entry in std::fs::read_dir(&self.root)?{
            b.charge(1,0)?;files+=1;if files>Self::entry_limit(self.storage){return Err("E_RESOURCE_EXHAUSTED: learning work directory entries".into());}
            let entry=entry?;if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected learning work subdirectory, symlink or special file".into());}
            size=size.checked_add(entry.metadata()?.len()).ok_or("E_LIMIT: learning work storage")?;
        }
        Ok(WorkFootprint{bytes:size,files})
    }
    pub(super) fn observe_growth(&self,b:&mut Budget<'_>)->Result<WorkGrowth<'_>>{
        if !self.exclusive{return Err("E_PERMISSION: current growth census requires exclusive learning work".into());}
        Ok(WorkGrowth{work:self,footprint:self.storage_footprint(b)?})
    }
    pub(super) fn admit_growth(&self,additional:u64,b:&mut Budget<'_>)->Result<()> {
        if self.storage_footprint(b)?.bytes.checked_add(additional).is_none_or(|n|n>self.storage){return Err("E_RESOURCE_EXHAUSTED: actual retained learning work exceeds storage grant".into());}Ok(())
    }
    fn current_pin(&self,b:&mut Budget<'_>)->Result<Option<String>>{
        let pointer=self.root.join("CURRENT");if !pointer.exists(){return Ok(None);}
        let pointer=operative::transactions::read_json_bounded(&pointer,4096,b)?;let pin=operative::field(&pointer,"state")?;
        if Digest::from_str(pin)?.to_string()!=pin{return Err("E_ENCODING: exact learning state pointer".into());}Ok(Some(pin.to_owned()))
    }
    pub(super) fn load(&self,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Option<Value>>{
        self.current_pin(b)?.map(|pin|self.load_pin(&pin,owner,trust,b)).transpose()
    }
    /// Host-authorized selection of a previous signed numerical checkpoint.
    /// This does not publish: CURRENT changes only through save() after all
    /// historical tensor and optimizer digests have been independently read.
    fn restore_acquisition(&self,state:&mut Value,configuration:&Value,q:&Value,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<()>{
        if configuration["acquisitionRollbackAuthorized"]!=true||state["phase"]!="owned-acquisition"||q["expectedSequence"]!=state["sequence"]{
            return Err("E_PERMISSION: guarded numerical rollback requires an explicit host grant and exact current sequence".into());
        }
        let pin=operative::field(q,"stateDigest")?;
        let current_extent=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
        let remaining=b.limits.memory_bytes.checked_sub(current_extent).ok_or("E_RESOURCE_EXHAUSTED: rollback CURRENT and historical state")?
            .min(b.limits.memory_bytes/2);
        let mut historical=b.with_memory_cap(remaining,|b|self.load_pin(pin,owner,trust,b))?;
        let previous=historical["sequence"].as_u64().ok_or("E_INTEGRITY: rollback state sequence")?;
        let current=state["sequence"].as_u64().ok_or("E_INTEGRITY: current state sequence")?;
        if previous>=current||historical["phase"]!="owned-acquisition"||!historical["acquisitionCheckpoint"].is_object()||
            historical["owner"]!=state["owner"]||historical["id"]!=state["id"]||historical["baseline"]!=state["baseline"]||
            historical["requestDigest"]!=state["requestDigest"]||historical["planDigest"]!=state["planDigest"]||
            historical["acquisitionRollbackGenerations"]!=state["acquisitionRollbackGenerations"]{
            return Err("E_CONFLICT: target is not an earlier exact signed numerical generation of this cycle".into());
        }
        let memory=crate::native_program::value_bytes(&historical,b.limits.memory_bytes,0)?;
        if memory>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact rollback checkpoint workspace".into());}
        acquisition_storage::verify_retained_checkpoint(&self.root,&historical["acquisitionCheckpoint"],b)?;
        b.check()?;
        // The signed envelope has already been checked. Transfer its
        // permitted body fields without another full parameter tree.
        state["acquisitionCheckpoint"]=historical["acquisitionCheckpoint"].take();
        state["acquisitionProgress"]=historical["acquisitionProgress"].take();
        state["pending"]=json!("Exact authenticated numerical checkpoint restored; no model executed or canonical revision changed.");
        state["numericalRollback"]=json!({"stateDigest":pin,"fromSequence":current,"restoredSequence":previous,"restoredStep":state["acquisitionCheckpoint"]["step"]});
        Ok(())
    }
    pub(super) fn load_nexus_index(&self,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Option<(Value,Option<NexusIndexRoster>)>>{
        if nexus_history::work_id(self).is_none(){return Err("E_PERMISSION: exact Nexus index journal identity".into());}
        self.current_pin(b)?.map(|pin|self.load_pin_with_roster(&pin,owner,trust,b)).transpose()
    }
    /// Current read-only Nexus traversal authenticates the same logical
    /// checkpoint and owner statement without retaining its array of pins.
    /// Legacy envelopes retain strict precedence just as in normal reopen.
    pub(super) fn load_nexus_traversal(&self,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)
        ->Result<Option<(Value,Option<(NexusIndexTraversal,String)>)>>{
        if nexus_history::work_id(self).is_none(){return Err("E_PERMISSION: exact Nexus index journal identity".into());}
        let Some(pin)=self.current_pin(b)?else{return Ok(None)};
        let legacy=self.root.join(format!("state-{pin}.json"));
        match std::fs::symlink_metadata(&legacy){
            Ok(metadata)if metadata.file_type().is_file()=>{
                let mut envelope=operative::transactions::read_pinned_json_bounded(&legacy,self.maximum,"learning-cycle-envelope",&pin,b)?;
                if envelope["body"]["owner"]!=owner{return Err("E_INTEGRITY: learning checkpoint owner changed".into());}
                verify_work_body(trust,owner,&envelope,0,b)?;
                Ok(Some((envelope["body"].take(),None)))
            }
            Ok(_)=>Err("E_PERMISSION: historic Nexus state must be its regular immutable file".into()),
            Err(error)if error.kind()==std::io::ErrorKind::NotFound=>{
                let (body,roster,digest)=nexus_history::read_traversal(self,&pin,owner,trust,b)?;
                Ok(Some((body,Some((roster,digest)))))
            }
            Err(error)=>Err(error.into()),
        }
    }
    fn load_pin(&self,pin:&str,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Value>{
        self.load_pin_with_roster(pin,owner,trust,b).map(|(body,_)|body)
    }
    fn load_pin_with_roster(&self,pin:&str,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)
        ->Result<(Value,Option<NexusIndexRoster>)>{
        if Digest::from_str(pin)?.to_string()!=pin{return Err("E_ENCODING: exact learning state digest".into());}
        let legacy=self.root.join(format!("state-{pin}.json"));
        let (mut envelope,roster)=if nexus_history::work_id(self).is_some(){
            match std::fs::symlink_metadata(&legacy){
                Ok(metadata)if metadata.file_type().is_file()=>(operative::transactions::read_pinned_json_bounded(&legacy,self.maximum,"learning-cycle-envelope",pin,b)?,None),
                Ok(_)=>return Err("E_PERMISSION: historic Nexus state must be its regular immutable file".into()),
                Err(error)if error.kind()==std::io::ErrorKind::NotFound=>{
                    let (envelope,roster)=nexus_history::read(self,pin,b)?;(envelope,Some(roster))
                }
                Err(error)=>return Err(error.into()),
            }
        }else{(operative::transactions::read_pinned_json_bounded(&legacy,self.maximum,"learning-cycle-envelope",pin,b)?,None)};
        if envelope["body"]["owner"]!=owner{return Err("E_INTEGRITY: learning checkpoint owner changed".into());}
        verify_work_body(trust,owner,&envelope,0,b)?;
        Ok((envelope["body"].take(),roster))
    }
    /// Adding a qualification/regression baseline only narrows retirement
    /// authority. Once signed into the job it cannot be removed by omitting
    /// it from a later opening grant. Callers publish this change before any
    /// destructive numerical retention sweep.
    pub(super) fn protect_acquisition_states(&self,state:&mut Value,configuration:&Value,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<bool>{
        if !self.exclusive{return Err("E_PERMISSION: protected checkpoint admission requires the exclusive work lock".into());}
        let requested=acquisition_state_pins(&configuration["acquisitionProtectedStates"],b)?;
        let mut protected=acquisition_state_pins(&state["acquisitionProtectedStates"],b)?;
        let mut changed=false;
        let resident=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
        let workspace=b.limits.memory_bytes.checked_sub(resident).ok_or("E_RESOURCE_EXHAUSTED: current and protected acquisition states")?.min(b.limits.memory_bytes/2);
        for pin in requested{
            if protected.contains(&pin){continue;}
            let historical=b.with_memory_cap(workspace,|b|self.load_pin(&pin,operative::field(state,"owner")?,trust,b))?;
            if ["schema","owner","id","baseline","requestDigest","planDigest","scope"].into_iter().any(|key|historical[key]!=state[key])||
                historical["acquisitionCheckpoint"].as_object().is_none(){
                return Err("E_PERMISSION: a protected baseline must be an authenticated numerical state of this exact work".into());
            }
            // A missing generation cannot be represented as retained merely
            // because its old signature and tensor descriptors still exist.
            acquisition_storage::verify_retained_checkpoint(&self.root,&historical["acquisitionCheckpoint"],b)?;
            protected.insert(pin);changed=true;
        }
        if changed{state["acquisitionProtectedStates"]=json!(protected);}
        Ok(changed)
    }
    /// An explicitly granted host retention policy may retire old numerical
    /// checkpoint payloads, not signed state envelopes or accepted revisions.
    /// No implicit history deletion: absent policy preserves all generations.
    /// Called only under the existing exclusive Work lock after CURRENT was
    /// independently verified. Prove the complete live set before deleting
    /// any canonical span. Always preserve CURRENT and at least one previous
    /// numerical generation, including equal-sequence signed snapshots and
    /// explicitly retained qualification/regression state pins.
    pub(super) fn verify_acquisition_history(&self,current:&Value,configuration:&Value,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Option<VerifiedHistory<'_>>> {
        let Some(policy)=configuration.get("acquisitionRollbackGenerations")else{return Ok(None)};
        if !self.exclusive{return Err("E_PERMISSION: numerical retention requires the exclusive work lock".into());}
        if current["acquisitionRollbackGenerations"]!=*policy{return Err("E_PERMISSION: numerical history policy must match signed cycle creation".into());}
        let generations=usize::try_from(policy.as_u64().filter(|n|*n>=2).ok_or("E_RESOURCE: explicit retention of at least two numerical generations")?)?;
        if !current["acquisitionCheckpoint"].is_object(){return Ok(None);}
        let owner=operative::field(current,"owner")?;let sequence=current["sequence"].as_u64().ok_or("E_INTEGRITY: signed learning sequence")?;
        let mut protected=BTreeSet::<String>::new();
        let wanted=acquisition_state_pins(&current["acquisitionProtectedStates"],b)?;let mut found=BTreeSet::new();
        let mut history=BTreeMap::<String,(u64,String)>::new();let mut required_checkpoints=BTreeSet::<String>::new();let mut scanned=0u64;let mut index_bytes=0u64;let mut selection_bytes=0u64;
        let index_limit=b.limits.memory_bytes/8;let selection_limit=b.limits.memory_bytes/32;let memo_limit=b.limits.memory_bytes/16;
        let current_extent=crate::native_program::value_bytes(current,b.limits.memory_bytes,0)?;
        let resident=current_extent.checked_add(index_limit).and_then(|n|n.checked_add(selection_limit)).and_then(|n|n.checked_add(memo_limit)).ok_or("E_LIMIT: historical state and reference index")?;
        let historical_workspace=b.limits.memory_bytes.checked_sub(resident)
            .ok_or("E_RESOURCE_EXHAUSTED: CURRENT and protected history index leave no verification workspace")?;
        fn collect(root:&Path,value:&Value,out:&mut BTreeSet<String>,index:&mut u64,limit:u64,b:&mut Budget<'_>,depth:usize)->Result<()>{
            b.branch()?;if depth>128{return Err("E_LIMIT: historical acquisition reference depth".into());}
            if let Some(fields)=value.as_object(){
                if fields.contains_key("sha256")&&fields.contains_key("nativeDigest")&&fields.contains_key("bytes"){
                    acquisition_storage::span_path(root,value)?;
                    let sha=operative::field(value,"sha256")?;
                    if !out.contains(sha){
                        *index=index.checked_add(256).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: bounded history reference index")?;
                        out.insert(sha.to_owned());
                    }
                    return Ok(());
                }
                for v in fields.values(){collect(root,v,out,index,limit,b,depth+1)?;}
            }else if let Some(rows)=value.as_array(){for v in rows{collect(root,v,out,index,limit,b,depth+1)?;}}
            Ok(())
        }
        let cohort=|state:&Value|json!({"owner":state["owner"],"id":state["id"],"schema":state["schema"],
            "baseline":state["baseline"],"scope":state["scope"],"requestDigest":state["requestDigest"],
            "planDigest":state["planDigest"],"acquisitionRollbackGenerations":state["acquisitionRollbackGenerations"]});
        let exact_cohort=cohort(current);
        // Keep CURRENT regardless of any duplicate or interrupted publication.
        collect(&self.root,current,&mut protected,&mut index_bytes,index_limit,b,0)?;
        for entry in std::fs::read_dir(&self.root)?{
            b.branch()?;scanned+=1;if scanned>Self::entry_limit(self.storage){return Err("E_RESOURCE_EXHAUSTED: historical learning-work entries".into());}
            let entry=entry?;if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected learning work entry".into());}
            let name=entry.file_name();let name=name.to_str().ok_or("E_ENCODING: learning history file name")?;
            let Some(pin)=name.strip_prefix("state-").and_then(|n|n.strip_suffix(".json"))else{continue};
            Digest::from_str(pin)?;
            let path=entry.path();let stamp=history_cache::stamp(&path)?;
            let meta=if let Some(meta)=history_cache::get(&path,stamp,&exact_cohort,owner,trust,memo_limit)?{
                meta
            }else{
                let envelope=b.with_memory_cap(historical_workspace,|b|
                    operative::transactions::read_pinned_json_bounded(&path,self.maximum,"learning-cycle-envelope",pin,b))?;
                let body=&envelope["body"];
                if cohort(body)!=exact_cohort{return Err("E_INTEGRITY: history changed; no numerical spans may be retired".into());}
                verify_work_body(trust,owner,&envelope,resident,b)?;
                let signer=decode_hex::<32>(operative::field(&envelope["proof"],"publicKey")?)?;
                let old_sequence=body["sequence"].as_u64().ok_or("E_INTEGRITY: historical sequence")?;
                let mut general=BTreeSet::new();let mut temporary=0u64;
                // Any independent candidate, materialization, source or
                // authority reference remains protected across all generations.
                for (field,v) in body.as_object().ok_or("E_INTEGRITY: historical body")?{
                    if field!="acquisitionCheckpoint"{collect(&self.root,v,&mut general,&mut temporary,index_limit,b,0)?;}
                }
                let cp=&body["acquisitionCheckpoint"];
                let generation=if cp.is_object(){Some(operative::digest_metered("native-acquisition-retention-generation",cp,&mut |work|b.charge(work,0))?)}else{None};
                let meta=history_cache::Summary{cohort:exact_cohort.clone(),signer,sequence:old_sequence,generation,general:Arc::new(general)};
                history_cache::put(&path,stamp,meta.clone(),memo_limit,b)?;meta
            };
            for sha in meta.general.iter(){b.branch()?;if !protected.contains(sha){
                index_bytes=index_bytes.checked_add(256).filter(|n|*n<=index_limit).ok_or("E_RESOURCE_EXHAUSTED: merged historical evidence index")?;
                protected.insert(sha.clone());
            }}
            if wanted.contains(pin){
                found.insert(pin.to_owned());
                if required_checkpoints.insert(pin.to_owned()){
                    selection_bytes=selection_bytes.checked_add(256).filter(|n|*n<=selection_limit).ok_or("E_RESOURCE_EXHAUSTED: protected history pin index")?;
                }
            }
            let Some(generation)=meta.generation else{continue};
            if meta.sequence>sequence{
                if required_checkpoints.insert(pin.to_owned()){
                    selection_bytes=selection_bytes.checked_add(256).filter(|n|*n<=selection_limit).ok_or("E_RESOURCE_EXHAUSTED: interrupted history pin index")?;
                }
                continue;
            }
            if let Some((latest,selected))=history.get_mut(&generation){
                if meta.sequence>*latest{*latest=meta.sequence;*selected=pin.to_owned();}
                continue;
            }
            let oldest=history.values().map(|(sequence,_)|*sequence).min();
            if history.len()>=generations&&oldest.is_some_and(|n|meta.sequence<n){continue;}
            selection_bytes=selection_bytes.checked_add(512).filter(|n|*n<=selection_limit).ok_or("E_RESOURCE_EXHAUSTED: numerical generation selection index")?;
            history.insert(generation,(meta.sequence,pin.to_owned()));
            if history.len()>generations{
                let key=history.iter().min_by_key(|(_,entry)|entry.0).map(|(key,_)|key.clone()).ok_or("E_INVARIANT: rollback generation index")?;
                history.remove(&key);selection_bytes=selection_bytes.checked_sub(512).ok_or("E_INVARIANT: rollback generation selection accounting")?;
            }
        }
        if found!=wanted{return Err("E_UNAVAILABLE: a protected qualification or regression checkpoint envelope is missing".into());}
        // Select distinct numerical generations BEFORE loading any large
        // parameter-roster. Directory iteration order cannot trigger an
        // exhaustive second pass through older discarded checkpoints.
        for (_,pin) in history.values(){if required_checkpoints.insert(pin.clone()){
            selection_bytes=selection_bytes.checked_add(256).filter(|n|*n<=selection_limit).ok_or("E_RESOURCE_EXHAUSTED: selected numerical history pins")?;
        }}
        drop(history);
        for pin in required_checkpoints{
            let historical=b.with_memory_cap(historical_workspace,|b|self.load_pin(&pin,owner,trust,b))?;
            if cohort(&historical)!=exact_cohort{return Err("E_INTEGRITY: selected rollback history changed".into());}
            collect(&self.root,&historical["acquisitionCheckpoint"],&mut protected,&mut index_bytes,index_limit,b,0)?;
        }
        // Keep this authority tied to this lock. The storage opening pass
        // already inventories every regular entry, cleans scratch and
        // accounts retained bytes, so it can also retire excluded spans.
        Ok(Some(VerifiedHistory{work:self,protected}))
    }
    pub(super) fn save(&self,state:&mut Value,key:&ed25519_dalek::SigningKey,_configuration:&Value,b:&mut Budget<'_>)->Result<()> {
        self.save_with_growth(state,key,None,b)
    }
    pub(super) fn save_with_growth(&self,state:&mut Value,key:&ed25519_dalek::SigningKey,
        growth:Option<WorkGrowth<'_>>,b:&mut Budget<'_>)->Result<()> {
        self.save_layout(state,key,growth,None,b)
    }
    pub(super) fn save_nexus_index(&self,state:&mut Value,key:&ed25519_dalek::SigningKey,
        growth:Option<WorkGrowth<'_>>,previous:Option<&NexusIndexRoster>,b:&mut Budget<'_>)->Result<()> {
        if !self.exclusive||nexus_history::work_id(self).is_none(){return Err("E_PERMISSION: exact exclusive Nexus index journal".into());}
        self.save_layout(state,key,growth,Some(previous),b)
    }
    fn save_layout(&self,state:&mut Value,key:&ed25519_dalek::SigningKey,
        growth:Option<WorkGrowth<'_>>,nexus:Option<Option<&NexusIndexRoster>>,b:&mut Budget<'_>)->Result<()> {
        if growth.as_ref().is_some_and(|census|!std::ptr::eq(self,census.work)){
            return Err("E_PERMISSION: learning checkpoint growth census belongs to another Work lock".into());
        }
        b.check()?;
        let held=crate::native_program::value_bytes(state,b.limits.memory_bytes,1)?;
        if held>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: full learning checkpoint and signed encoding workspace".into());}
        let sequence=state["sequence"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: learning checkpoint sequence")?;
        state["sequence"]=json!(sequence);state["lastResources"]=b.receipt();
        b.charge(6_400_000,0)?;
        let body_scratch=operative::canonical_scratch_at_depth(state,1,&mut |work|b.charge(work,0))?;
        // sequence and resource receipt were added above; measure the
        // actual signed tree before accounting its envelope.
        let body_held=crate::native_program::value_bytes(state,b.limits.memory_bytes,1)?;
        if body_scratch.checked_add(body_held).and_then(|n|n.checked_add(32768)).is_none_or(|n|n>b.limits.memory_bytes/4){
            return Err("E_RESOURCE_EXHAUSTED: signed checkpoint canonical scratch".into());
        }
        let (signature,body_extent)=proof(key,"learning-cycle-state",state,b)?;
        let mut records=serde_json::Map::new();
        records.insert("body".into(),Value::Null);records.insert("proof".into(),signature);
        let mut envelope=Value::Object(records);
        let (extent,resident,scratch)=work_envelope_plan(&envelope,body_extent,body_held,body_scratch,b)?;
        if scratch.checked_add(resident).and_then(|n|n.checked_add(32768)).is_none_or(|n|n>b.limits.memory_bytes/4){
            return Err("E_RESOURCE_EXHAUSTED: signed checkpoint streaming workspace".into());
        }
        if extent==0||extent>self.maximum{return Err("E_RESOURCE_EXHAUSTED: signed learning checkpoint size".into());}
        // Retain the exact previous two-field encoding and return its
        // authoritative body to the caller after the streaming write.
        envelope["body"]=state.take();
        let result=(||->Result<()>{
            if let Some(previous)=nexus{
                return nexus_history::publish(self,&mut envelope,extent,sequence,previous,growth,b);
            }
            // A private staged write is installed with no-clobber; the
            // envelope itself is never accumulated in a second byte buffer.
            let staged_extent=extent.checked_add(8192).ok_or("E_LIMIT: immutable checkpoint staging extent")?;
            if let Some(census)=&growth{
                // Committed page delta includes its actual no-clobber outcome.
                // The checkpoint envelope and pointer then need at most three
                // additional directory names during installation.
                census.admit_stage(staged_extent,3)?;
            }else{self.admit_growth(staged_extent,b)?;}
            let mut staged=tempfile::NamedTempFile::new_in(&self.root)?;
            let digest={
                let mut writer=BufWriter::with_capacity(8192,staged.as_file_mut());
                let digest=operative::digest_write_metered("learning-cycle-envelope",&envelope,extent,&mut writer,&mut |work|b.charge(work,0))?;
                writer.flush()?;digest
            };
            let pointer=operative::canonical(&json!({"state":digest}))?;
            input_store::retain_output(b,extent.checked_add(pointer.len()as u64).ok_or("E_LIMIT: actual retained signed checkpoint bytes")?)?;
            persist_work_envelope(staged,&self.root.join(format!("state-{digest}.json")),extent,b)?;
            b.check()?;
            let temporary=self.root.join(format!("pointer-{sequence}-{digest}.pending"));
            operative::durable::create_immutable(&temporary,&pointer)?;
            operative::durable::replace(&temporary,&self.root.join("CURRENT"))?;Ok(())
        })();
        *state=envelope["body"].take();result
    }
}

fn matched_baseline_revision(state:&Value)->&Value{
    if state["initialExperiment"].is_object(){&state["initialComparisonBaseline"]["revision"]}else{&state["baseline"]}
}

fn verify_initial_package_pair(state:&Value,record:&Value)->Result<()>{
    let expected=if state["initialExperiment"].is_object(){
        serde_json::to_value(crate::native_evolution::InitialComparison::bind(
            operative::field(state,"requestDigest")?,operative::field(state,"planDigest")?,
            operative::field(&state["initialComparisonBaseline"],"sha256")?,
            operative::field(&state["candidate"],"candidateSha256")?)?)?
    }else{Value::Null};
    if record["initialComparison"]!=expected{
        return Err("E_INTEGRITY: comparison belongs to a different request, plan, package pair or release purpose".into());
    }
    Ok(())
}

// A limited initial grant authorizes one retained comparison, not every
// request that can name this evaluator. Check before opening a writable
// journal: neither ordinary start nor a new cycle ID can reset the limits.
fn initial_cycle_access(configuration:&Value,id:&str,operation:&str)->Result<()>{
    let grant=&configuration["initialMatchedExperiment"];
    if grant.is_null()&&configuration["initialBenchmarkBaseline"].is_null()&&operation!="startExperiment"{
        return Ok(());
    }
    if grant["authorized"]!=true||grant["cycle"]!=id||
        !matches!(operation,"startExperiment"|"advance"|"inspect"|"cancel"){
        return Err("E_PERMISSION: this opening authorizes only the selected nonpromoting initial comparison".into());
    }
    identifier(id)
}
fn retained_cycle_scope(configuration:&Value,id:&str,state:&Value)->Result<()>{
    if state["schema"]!="asterion.learning-cycle/1"||state["id"]!=id{
        return Err("E_INTEGRITY: signed learning checkpoint belongs to another cycle".into());
    }
    let grant=&configuration["initialMatchedExperiment"];
    if !grant.is_null()&&state["initialExperiment"]!=*grant{
        return Err("E_PERMISSION: ordinary learning or another experiment cannot use this limited grant".into());
    }
    Ok(())
}
fn initial_baseline_grant<'a>(configuration:&'a Value,working:&Path)->Result<(&'a Path,&'a str,&'a str)>{
    let grant=&configuration["initialBenchmarkBaseline"];
    if grant.as_object().is_none_or(|fields|fields.len()!=3||
        fields.keys().any(|key|!matches!(key.as_str(),"path"|"revision"|"sha256"))){
        return Err("E_PERMISSION: a separate exact preserved first-baseline observation grant is required".into());
    }
    let path=Path::new(operative::field(grant,"path")?);
    if !path.is_absolute()||path.as_os_str().len()>4096||!std::fs::symlink_metadata(path)?.file_type().is_file(){
        return Err("E_PERMISSION: initial experiment baseline must be a host-selected ordinary physical file".into());
    }
    if path.canonicalize()?==working.canonicalize()?{
        return Err("E_PERMISSION: preserve a separate immutable baseline outside the editable work file".into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        let original=std::fs::metadata(path)?;let current=std::fs::metadata(working)?;
        if original.dev()==current.dev()&&original.ino()==current.ino(){
            return Err("E_PERMISSION: the editable work file cannot hard-link the preserved original".into());
        }
    }
    let revision=operative::field(grant,"revision")?;Digest::from_str(revision)?;
    let hash=operative::field(grant,"sha256")?;Digest::from_str(hash)?;
    Ok((path,revision,hash))
}

fn initial_experiment_policy(configuration:&Value,plan:&Value,episodes:&[Value])->Result<Value>{
    let limits=&configuration["initialMatchedExperiment"];
    if limits["authorized"]!=true||limits.as_object().is_none_or(|fields|fields.len()!=6||
        fields.keys().any(|key|!matches!(key.as_str(),"authorized"|"cycle"|"maximumEpisodes"|"maximumDevelopmentCases"|"maximumProtectedCases"|"maximumOwnedSteps"))){
        return Err("E_PERMISSION: a separate exact owner grant is required for an initial matched learning experiment".into());
    }
    identifier(operative::field(limits,"cycle")?)?;
    let bound=|key:&str,cap:u64|limits[key].as_u64().filter(|n|*n>0&&*n<=cap)
        .ok_or("E_RESOURCE: exact finite initial matched experiment limits");
    if episodes.len() as u64>bound("maximumEpisodes",64)?||
        plan["development"]["cases"].as_array().is_none_or(|rows|rows.is_empty()||rows.len() as u64>limits["maximumDevelopmentCases"].as_u64().unwrap_or(0))||
        plan["sealed"]["cases"].as_array().is_none_or(|rows|rows.is_empty()||rows.len() as u64>limits["maximumProtectedCases"].as_u64().unwrap_or(0)){
        return Err("E_RESOURCE: frozen evidence or independent matched-case plan exceeds this initial experiment".into());
    }
    bound("maximumDevelopmentCases",64)?;bound("maximumProtectedCases",64)?;bound("maximumOwnedSteps",1_000_000)?;
    let mut exact=BTreeSet::new();
    if episodes.iter().any(|episode|episode.as_str().is_none_or(|id|!exact.insert(id))){
        return Err("E_EVIDENCE: initial experiment requires distinct actual retained episodes".into());
    }
    Ok(limits.clone())
}
fn initial_experiment_steps(state:&Value,inputs:&Value)->Result<()>{
    if let Some(maximum)=state["initialExperiment"]["maximumOwnedSteps"].as_u64(){
        if inputs["recipe"]["steps"].as_u64().is_none_or(|steps|steps==0||steps>maximum)||
            state["acquisitionCheckpoint"]["step"].as_u64().is_some_and(|step|step>maximum){
            return Err("E_RESOURCE: owned acquisition would exceed the frozen initial experiment step limit".into());
        }
    }
    Ok(())
}
fn initial_review_phase(state:&Value,review:&Value,ordinary:&'static str)->Result<&'static str>{
    if !state["initialExperiment"].is_object()||ordinary=="deferred-evidence"{return Ok(ordinary);}
    if review["review"]["proof"].is_null()||!review["review"]["body"]["decision"].is_object(){
        return Err("E_EVALUATION: matched experiment requires its actual signed independent review".into());
    }
    // A passing result is a measurement, never permission to replace the
    // baseline in this deliberately nonpromoting run.
    Ok("experiment-complete")
}
fn summary(state:&Value)->Value{
    let published=state["phase"]=="published"&&state["publication"]["published"]==true;
    let rolled=state["phase"]=="rolled-back"&&state["rollback"]["published"]==true;
    json!({"protocol":"asterion.learning-cycle/1","cycle":state["id"],"owner":state["owner"],"baseline":state["baseline"],
        "namespace":if published{&state["publication"]["namespace"]}else{&state["owner"]},
        "revision":if rolled{&state["rollback"]["revision"]}else if published{&state["publication"]["revision"]}else{&state["baseline"]},"published":published,
        "sessionState":if rolled{&state["rollback"]["sessionState"]}else{&state["publication"]["sessionState"]},
        "phase":state["phase"],"sequence":state["sequence"],"candidate":state["candidate"]["revision"],
        "developmentCases":state["developmentResults"].as_array().map(Vec::len).unwrap_or(0),
        "sealedCases":state["sealedResults"].as_array().map(Vec::len).unwrap_or(0),"developmentDecision":state["developmentDecision"],
        "independentReview":state["review"],"publication":state["publication"],"rollback":state["rollback"],"pending":state["pending"],
        "diagnosticAction":state["diagnosticAction"],
        "sealedDetailsExposed":false,"competencePromoted":published,"initialMatchedExperiment":state["initialExperiment"].is_object(),
        "promotionProhibited":state["initialExperiment"].is_object(),"matchedExperimentCompleted":state["phase"]=="experiment-complete"})
}
fn summary_bounded(work:&Work,state:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=summary(state);
    if state["initialExperiment"].is_object(){result["comparisonBaseline"]=state["initialComparisonBaseline"].clone();}
    // The verified CURRENT pin is the exact rollback selector; hosts may
    // retain it with each observed sequence without accessing the journal.
    result["stateDigest"]=json!(work.current_pin(b)?.ok_or("E_INVARIANT: missing signed CURRENT")?);
    if state.get("numericalRollback").is_some(){result["numericalRollback"]=state["numericalRollback"].clone();}
    b.output(&result)?;result["budget"]=b.receipt();Ok(result)
}

/// Bind only exact observed values in a frozen native plan. This is data
/// selection, not generated prose or a request for candidate-supplied scores.
fn bind(value:&Value,observed:&Value,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: learning input binding depth".into());}
    if let Some(fields)=value.as_object(){
        if fields.len()==1&&fields.contains_key("$observed"){
            let pointer=operative::field(value,"$observed")?;
            let actual=observed.pointer(pointer).ok_or("E_EVIDENCE: frozen learning input refers to an absent actual observation")?;
            let size=crate::native_program::value_bytes(actual,b.limits.memory_bytes,0)?;b.charge(size.div_ceil(16)+1,0)?;return Ok(actual.clone());
        }
        return Ok(Value::Object(fields.iter().map(|(key,value)|Ok((key.clone(),bind(value,observed,b,depth+1)?))).collect::<Result<_>>()?));
    }
    if let Some(values)=value.as_array(){return Ok(Value::Array(values.iter().map(|value|bind(value,observed,b,depth+1)).collect::<Result<_>>()?));}
    Ok(value.clone())
}

// A display is not a new evaluation. Only a host-pinned checkpoint and its
// separate independent signature can provide measured changes. Keep private
// cases, allocation contents, grader inputs and proof material out of the UI.
fn matched_measure(row:&Value)->Result<Value>{
    let delta=finite(&row["pairedMean"])?;
    let upper=finite(&row["upperBound"])?;
    let count=row["groups"].as_u64().filter(|n|*n>0).ok_or("E_EVALUATION: actual independent groups")?;
    let pass=row["pass"].as_bool().ok_or("E_EVALUATION: signed metric decision")?;
    let (metric,stratum)=(operative::field(row,"metric")?,operative::field(row,"stratum")?);
    if metric.is_empty()||stratum.is_empty()||upper<delta{return Err("E_EVALUATION: incomplete signed matched measure".into());}
    Ok(json!({"metric":metric,"stratum":stratum,"groups":count,"pairedMean":delta,"upperBound":upper,"pass":pass,
        "direction":if delta<0.{"lower loss"}else if delta>0.{"higher loss"}else{"unchanged loss"}}))
}

impl NativeSession{
    pub(crate) fn matched_evolution_study(&self,b:&mut Budget<'_>)->Result<Option<Value>>{
        let Some(config)=self.task_runtime.as_ref().and_then(|v|v.get("evolution"))else{return Ok(None);};
        let Some(selection)=config.get("matchedReviewStudy")else{return Ok(None);};
        if self.output_only||!matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Executable(3|4))){
            return Ok(None);
        }
        if config["evolutionGrant"]!=true||self.source.reader.authority()!=AuthorityState::Authorized||
            selection.as_object().is_none_or(|fields|fields.len()!=2){
            return Err("E_PERMISSION: owner-granted exact matched study required".into());
        }
        let cycle=operative::field(selection,"cycle")?;
        initial_cycle_access(config,cycle,"inspect")?;
        let work=Work::open(config,cycle,false)?;
        let owner=self.source.namespace();
        let state=work.load_pin(operative::field(selection,"stateDigest")?,owner,&self.trust,b)?;
        retained_cycle_scope(config,cycle,&state)?;
        let held=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
        let _held=self.reserve_external(held)?;
        let remaining=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: matched review state")?;
        b.with_memory_cap(remaining,|b|{
            let plan=&state["plan"];let holder=&state["review"];let envelope=&holder["review"];
            let body=&envelope["body"];let decision=&body["decision"];
            verify_initial_package_pair(&state,body)?;
            let baseline=matched_baseline_revision(&state).as_str().ok_or("E_EVIDENCE: exact matched baseline")?;
            let candidate=operative::field(&state["candidate"],"revision")?;
            let issuer=operative::field(&config["evaluator"],"namespace")?;
            let evaluator=operative::field(&config["evaluator"],"revision")?;
            if Digest::from_str(baseline)?==Digest::from_str(candidate)?||
                (self.source.revision()!=baseline&&self.source.revision()!=candidate&&state["baseline"]!=self.source.revision())||
                state["planDigest"]!=config["approvedPlanDigest"]||plan["ownerNamespace"]!=owner||
                plan["evaluatorNamespace"]!=issuer||plan["scope"]!=config["authorizedScope"]||
                plan["releasePolicy"]["evaluator_revision"]!=evaluator||issuer==owner||
                envelope["issuer"]!=issuer||envelope["domain"]!="independent-review"||
                body["namespace"]!=owner||body["scope"]!=plan["scope"]||body["evaluatorRevision"]!=evaluator||
                body["truthRevision"]!=plan["releasePolicy"]["truth_revision"]||body["retiredToDevelopment"]!=true||
                body["policyDigest"]!=plan["partition"]["policy_revision"]||decision["policy"]!=plan["releasePolicy"]["id"]||
                [body,decision].iter().any(|r|r["baseline"]!=baseline||r["candidate"]!=candidate||r["allocation"]!=cycle){
                return Err("E_INTEGRITY: matched study is outside the actual owner, pair, evaluator or frozen policy".into());
            }
            for (domain,input,expected) in [("owned-learning-plan",plan,&state["planDigest"]),
                ("evidence-partition",&plan["partition"],&body["partitionDigest"]),
                ("evaluator-record",envelope,&holder["reviewDigest"]),("independent-review",body,&envelope["digest"])]{
                let scratch=operative::canonical_scratch(input,&mut |n|b.charge(n,0))?;
                if scratch.checked_add(8192).is_none_or(|n|n>b.limits.memory_bytes){
                    return Err("E_RESOURCE_EXHAUSTED: matched review verification".into());
                }
                let digest=operative::digest_metered(domain,input,&mut |n|b.charge(n,0))?;
                if expected.as_str()!=Some(digest.as_str()){return Err("E_INTEGRITY: matched review digest".into());}
                if domain=="independent-review"{
                    b.charge(6_400_000,0)?;
                    verify_statement_with(&self.trust,issuer,&envelope["proof"],||Ok(digest))?;
                }
            }
            let rows=decision["metrics"].as_array().ok_or("E_EVALUATION: signed paired measures")?;
            let coverage=finite(&decision["coverage"])?;
            if !(0.0..=1.0).contains(&coverage)||!matches!(decision["disposition"].as_str(),
                Some("eligible"|"deferred_for_insufficient_independent_evidence"|"failed_or_unverified_requirement")){
                return Err("E_EVALUATION: independent coverage and disposition".into());
            }
            let extent=crate::native_program::value_bytes(decision,b.limits.memory_bytes,0)?
                .checked_mul(3).and_then(|n|n.checked_add(32768)).filter(|n|*n<=b.limits.memory_bytes)
                .ok_or("E_RESOURCE_EXHAUSTED: matched metric projection")?;
            let _output=self.reserve_external(extent)?;b.charge(extent.div_ceil(16),0)?;
            let mut measures=Vec::new();measures.try_reserve_exact(rows.len())?;
            for row in rows{b.charge(1,0)?;measures.push(matched_measure(row)?);}
            let mut view=json!({"baseline":baseline,"candidate":candidate,"reviewDigest":holder["reviewDigest"],
                "coverage":coverage,"disposition":decision["disposition"],"initialExperiment":state["initialExperiment"].is_object()});
            view["metrics"]=Value::Array(measures);
            Ok(Some(view))
        })
    }

    fn cycle_configuration(&self)->Result<Value>{
        let configuration=self.task_runtime.as_ref().and_then(|v|v.get("evolution")).ok_or("E_PERMISSION: no host-granted native evolution runtime")?;
        if configuration["executionAuthorized"]!=true||configuration["evolutionGrant"]!=true||!self.compute||!self.edit||self.signing.is_none()||self.output_only{
            return Err("E_PERMISSION: separately authorized native learning execution and owner capability required".into());
        }
        Ok(configuration.clone())
    }
    fn cycle_limits(&self,configuration:&Value,b:&Budget<'_>)->Result<Limits>{
        let mut limits:Limits=serde_json::from_value(configuration["perCallBudget"].clone())?;
        limits=limits.intersection(&b.limits);
        limits.work=limits.work.min(b.limits.work.saturating_sub(b.work)/2);
        limits.read_bytes=limits.read_bytes.min(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);
        limits.output_bytes=limits.output_bytes.min(b.limits.output_bytes.saturating_sub(b.output_bytes)/2);
        limits.memory_bytes=limits.memory_bytes.min(self.available_memory()?/2).min(b.limits.memory_bytes/3);
        limits.branches=limits.branches.min(b.limits.branches.saturating_sub(b.branches)/2);
        if limits.work==0||limits.read_bytes==0||limits.output_bytes==0||limits.memory_bytes<1<<20{return Err("E_RESOURCE_EXHAUSTED: next learning phase has no admitted slice".into());}
        Ok(limits)
    }
    fn cycle_child(&self,path:&Path,revision:&str,configuration:&Value,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation)>{
        self.cycle_child_with_bytes(path,revision,None,configuration,b)
    }
    fn cycle_child_with_bytes(&self,path:&Path,revision:&str,whole_file_sha:Option<&str>,configuration:&Value,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation)>{
        let limits=self.cycle_limits(configuration,b)?;let reservation=self.reserve_external(limits.memory_bytes)?;
        let mut options=json!({"compute":true,"edit":false,"caller":"asterion-independent-learning-observer","revision":revision,"budget":limits,"accelerationQualifications":*self.acceleration_qualifications,
            "trustedKeys":self.trust.keys.iter().map(|(namespace,keys)|(namespace.to_string(),keys.iter().map(|key|hex(key)).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>(),
            "revokedKeys":self.trust.revoked.iter().map(|key|hex(key)).collect::<Vec<_>>(),
            "minimumEpochs":self.trust.minimum_epoch.iter().map(|(namespace,epoch)|(namespace.to_string(),*epoch)).collect::<BTreeMap<_,_>>()});
        if let Some(hash)=whole_file_sha{options["preservedBaselineSha256"]=json!(hash);}
        let previous=b.limits.clone();
        b.limits=Limits{work:b.work.saturating_add(limits.work).min(previous.work),
            read_bytes:b.read_bytes.saturating_add(limits.read_bytes).min(previous.read_bytes),
            output_bytes:b.output_bytes.saturating_add(limits.output_bytes).min(previous.output_bytes),
            branches:b.branches.saturating_add(limits.branches).min(previous.branches),
            memory_bytes:limits.memory_bytes,depth:limits.depth};
        let opened=NativeSession::open_metered(path,&options,b);b.limits=previous;let session=opened?;b.check()?;
        if session.source.revision()!=revision||whole_file_sha.is_some_and(|hash|
            session.source.reader.preserved_sha256().is_none_or(|actual|actual.to_string()!=hash)){
            return Err("E_STALE: learning child opened another pinned revision or physical artifact".into());
        }
        Ok((session,reservation))
    }
    fn cycle_first_baseline(&self,configuration:&Value,b:&mut Budget<'_>)->Result<Value>{
        let(path,revision,hash)=initial_baseline_grant(configuration,&self.path)?;
        let (first,_memory)=self.cycle_child_with_bytes(path,revision,Some(hash),configuration,b)?;
        let reader=&first.source.reader;let manifest=&reader.manifest().manifest;
        if first.source.namespace()!=self.source.namespace()||
            manifest.profile!=self.source.reader.manifest().manifest.profile||
            !manifest.parents.is_empty()||reader.commit().previous_trailer.is_some()||reader.recovery().retained_logical_revision{
            return Err("E_EVIDENCE: initial experiment needs this owner's first signed logical and physical operative file".into());
        }
        // The current producer may retain newly consented episodes, but may
        // not substitute changed mechanisms or parameters for the first file.
        super::creator::experience::memory_only_between(&first.source,&self.source,b)?;
        Ok(json!({"revision":revision,"sha256":hash,"manifestChunk":reader.manifest().chunk_digest()?.to_string(),
            "comparedToMemoryRevision":self.source.revision(),"memoryOnlyOperativeEquivalent":true}))
    }
    fn cycle_comparison_baseline_path<'a>(&'a self,configuration:&'a Value,state:&Value)->Result<&'a Path>{
        if !state["initialExperiment"].is_object(){return Ok(&self.path);}
        let (path,revision,hash)=initial_baseline_grant(configuration,&self.path)?;
        let retained=&state["initialComparisonBaseline"];
        if retained["revision"]!=revision||retained["sha256"]!=hash||retained["memoryOnlyOperativeEquivalent"]!=true||
            retained["comparedToMemoryRevision"]!=state["baseline"]{
            return Err("E_STALE: original initial comparison baseline grant differs from its signed checkpoint".into());
        }
        Ok(path)
    }
    fn cycle_plan(&self,configuration:&Value,b:&mut Budget<'_>)->Result<(Value,String,Option<Value>)>{
        let evaluator=&configuration["evaluator"];
        // The scorer is sealed first. An immutable plan which includes that
        // revision and its signed policy cannot live inside its own digest.
        // Append the signed plan under the same evaluator authority; reopen
        // both pins, but execute and verify release policy only at revision.
        let path=Path::new(operative::field(evaluator,"file")?);
        let scorer_pin=operative::field(evaluator,"revision")?;
        let plan_pin=match evaluator.get("planRevision"){
            None=>scorer_pin,
            Some(_)=>operative::field(evaluator,"planRevision")?,
        };
        if plan_pin!=scorer_pin{
            let (scorer,_memory)=self.cycle_child(path,scorer_pin,configuration,b)?;
            if scorer.source.namespace()!=operative::field(evaluator,"namespace")?||scorer.source.namespace()==self.source.namespace(){
                return Err("E_EVALUATION: separately pinned scorer is not the independent plan authority".into());
            }
        }
        let(session,_memory)=self.cycle_child(path,plan_pin,configuration,b)?;
        if session.source.namespace()==self.source.namespace()||session.source.namespace()!=operative::field(evaluator,"namespace")?{
            return Err("E_EVALUATION: learning plan must be independently owned".into());
        }
        let row=session.source.record("objects",operative::field(evaluator,"planObject")?,b)?.ok_or("E_UNAVAILABLE: actual frozen learning plan")?;
        if row["type"]!="evolution:plan"||row["payload"]["schema"]!="asterion.learning-plan/1"||row["payload"]["ownerNamespace"]!=self.source.namespace(){
            return Err("E_EVALUATION: frozen learning plan scope or native type".into());
        }
        let plan=row["payload"].clone();let digest=operative::digest("owned-learning-plan",&plan)?;
        if configuration["approvedPlanDigest"]!=digest{return Err("E_PERMISSION: owner has not granted this exact independent learning policy".into());}
        if plan["evaluatorNamespace"]!=evaluator["namespace"]||plan["development"]["cases"].as_array().is_none_or(Vec::is_empty)||plan["sealed"]["cases"].as_array().is_none_or(Vec::is_empty)||
            plan["releasePolicy"]["evaluator_revision"]!=evaluator["revision"]||plan["scope"]!=configuration["authorizedScope"]{
            return Err("E_EVALUATION: complete development/protected plan and exact owner scope required".into());
        }
        let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;partition.validate_bounded(b)?;
        let release:operative::evolution::ReleasePolicy=serde_json::from_value(plan["releasePolicy"].clone())?;
        let scope:BTreeSet<String>=serde_json::from_value(plan["scope"].clone())?;
        if serde_json::to_value(&release)?!=plan["releasePolicy"]||serde_json::to_value(&partition)?!=plan["partition"]||serde_json::to_value(&scope)?!=plan["scope"]||
            partition.evaluator_revision!=operative::field(evaluator,"revision")?||partition.policy_revision!=operative::digest("release-policy",&plan["releasePolicy"])?||scope.is_empty()||!scope.is_subset(&release.authorized_scope){
            return Err("E_EVALUATION: frozen policy, partition and owner scope must use their exact canonical representations".into());
        }
        verify_statement(&self.trust,session.source.namespace(),"release-policy",&plan["releasePolicy"],&plan["policyProof"])?;
        verify_statement(&self.trust,session.source.namespace(),"evidence-partition",&plan["partition"],&plan["partitionProof"])?;
        let mut cases=BTreeSet::new();
        for(group,allowed)in [("development",&partition.development),("sealed",&partition.sealed)]{
            for case in plan[group]["cases"].as_array().ok_or("E_TYPE: actual independent cases")?{
                b.charge(1,0)?;
                if !cases.insert(operative::field(case,"id")?.to_owned())||!allowed.contains(operative::field(case,"evidenceId")?)||
                    case["independentGroup"].as_str().is_none_or(str::is_empty)||case["scorerOperation"].as_str().is_none_or(str::is_empty)||
                    case["family"].as_str().is_none_or(str::is_empty)||case["metrics"].as_array().is_none_or(Vec::is_empty){
                    return Err("E_EVIDENCE: actual non-overlapping case allocation and scorer binding required".into());
                }
                observation::metrics(case,&case["metrics"],false)?;
                for metric in case["metrics"].as_array().ok_or("E_TYPE: frozen case metrics")?{
                    if !release.metrics.iter().any(|rule|Some(rule.id.as_str())==metric["metric"].as_str()&&metric["stratum"].as_str().is_some_and(|stratum|rule.strata.contains(stratum))){
                        return Err("E_EVALUATION: frozen case metric escapes the independent release policy".into());
                    }
                }
            }
        }
        worked_d17::validate_plan(&plan,b)?;
        observation::check_native_exact_coverage(&plan)?;
        observation::check_runtime_pair_coverage(&plan,&release,b)?;
        learned_projector::check_plan(&plan)?;
        for key in ["descriptionWeight","workWeight","lossWeight","minimumGain","minimumLossGain"]{
            if finite(&plan["development"][key])?<0.0{return Err("E_EVALUATION: negative frozen development criterion".into());}
        }
        let diagnostic_action=if let Some(selection)=plan.get("diagnosisSelection"){
            if learned_projector::requires_d18(&plan)||plan.get("workedD17").is_some(){
                return Err("E_SCOPE: numerical diagnostic refinement cannot select a structural induction benchmark plan".into());
            }
            let diagnosis=&selection["diagnosis"];
            let owner:NamespaceId=self.source.namespace().parse()?;
            for envelope in [diagnosis,&diagnosis["body"]["review"]]{
                let key=decode_hex::<32>(operative::field(&envelope["proof"],"publicKey")?)?;
                if self.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&key)){
                    return Err("E_AUTHORITY: producer key cannot admit its own diagnostic retry".into());
                }
            }
            let sha=crate::native_evolution::diagnosis::file_sha256(&self.path,b)?;
            let verified=crate::native_evolution::diagnosis::verify(diagnosis,self.source.namespace(),self.source.revision(),&sha,true,
                self.competence_authorities.as_deref().unwrap_or(&self.trust),b)?;
            Some(crate::native_evolution::diagnosis::admit_cycle(&plan,&verified,b)?)
        }else{None};
        Ok((plan,digest,diagnostic_action))
    }
    fn cycle_authority(&self,configuration:&Value,plan:&Value,state:&Value,operation:&str,b:&mut Budget<'_>,extra:Value)->Result<Value>{
        let mut request=configuration["evaluationAuthority"].clone();
        if !request.is_object(){return Err("E_PERMISSION: actual independent evaluation capability absent".into());}
        let limits=self.cycle_limits(configuration,b)?;let _memory=self.reserve_external(limits.memory_bytes)?;
        request["operation"]=json!(operation);request["evaluationGrant"]=json!(true);request["executionAuthorized"]=json!(true);
        request["evaluatorNamespace"]=configuration["evaluator"]["namespace"].clone();request["evaluatorFile"]=configuration["evaluator"]["file"].clone();
        request["policy"]=plan["releasePolicy"].clone();request["policyProof"]=plan["policyProof"].clone();request["partition"]=plan["partition"].clone();
        request["partitionProof"]=plan["partitionProof"].clone();request["scope"]=plan["scope"].clone();request["allocation"]=state["id"].clone();
        request["target"]=json!({"namespace":state["owner"],"candidate":state["candidate"]["revision"],"baseline":matched_baseline_revision(state),
            "candidateFile":state["candidate"]["candidateFile"],"baselineFile":self.cycle_comparison_baseline_path(configuration,state)?});
        if state["initialExperiment"].is_object(){
            request["target"]["initialRequestDigest"]=state["requestDigest"].clone();
            request["target"]["initialPlanDigest"]=state["planDigest"].clone();
            request["target"]["baselineSha256"]=state["initialComparisonBaseline"]["sha256"].clone();
            request["target"]["candidateSha256"]=state["candidate"]["candidateSha256"].clone();
        }
        request["trustedKeys"]=json!(self.trust.keys.iter().map(|(namespace,keys)|(namespace.to_string(),keys.iter().map(|key|hex(key)).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>());
        request["revokedKeys"]=json!(self.trust.revoked.iter().map(|key|hex(key)).collect::<Vec<_>>());
        request["minimumEpochs"]=json!(self.trust.minimum_epoch.iter().map(|(namespace,epoch)|(namespace.to_string(),*epoch)).collect::<BTreeMap<_,_>>());
        request["budget"]=serde_json::to_value(&limits)?;
        for(key,value)in extra.as_object().ok_or("E_TYPE: exact evaluator request additions")?{request[key]=value.clone();}
        // Existing authority handlers do not all issue total operation receipts.
        // Reserve their complete admitted slice rather than inventing zero work.
        b.charge(limits.work,limits.read_bytes)?;
        let result=crate::native_evolution::request_attached(&request,b.cancellation())?;b.output(&result)?;Ok(result)
    }
    pub(super) fn learning_cycle(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let operation=operative::field(q,"operation")?;
        if operation=="verifyG12Governance"{
            let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("evolution"))
                .ok_or("E_PERMISSION: actual independent G12 review configuration")?;
            if configuration["executionAuthorized"]!=true||configuration["evolutionGrant"]!=true||
                configuration["governanceReplayAuthorized"]!=true||!self.compute||self.output_only||self.edit{
                return Err("E_PERMISSION: G12 requires an independently authorized read-only protected replay".into());
            }
            return governance::replay(self,configuration,q,b);
        }
        if operation=="verifyWorkedD18Rollback"{
            let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("evolution"))
                .ok_or("E_PERMISSION: actual read-only D18 evolution review configuration")?;
            if configuration["executionAuthorized"]!=true||configuration["evolutionGrant"]!=true||
                configuration["workedD18RollbackReplayAuthorized"]!=true||!self.compute||self.output_only{
                return Err("E_PERMISSION: exact host authorization for read-only released and rolled-back D18 replay required".into());
            }
            let work=Work::open(configuration,operative::field(q,"cycle")?,false)?;
            return worked_d18::inspect(self,&work,configuration,q,b,cancel);
        }
        if operation=="verifyWorkedD17Reuse"{
            let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("evolution"))
                .ok_or("E_PERMISSION: actual read-only D17 learning review configuration")?;
            if configuration["executionAuthorized"]!=true||configuration["evolutionGrant"]!=true||
                configuration["workedD17ReuseAuthorized"]!=true||!self.compute||self.output_only{
                return Err("E_PERMISSION: exact host authorization for read-only released D17 invocation required".into());
            }
            let work=Work::open(configuration,operative::field(q,"cycle")?,false)?;
            return worked_d17::reuse(self,&work,configuration,q,b,cancel);
        }
        let configuration=self.cycle_configuration()?;
        if !matches!(operation,"start"|"startExperiment"|"advance"|"inspect"|"cancel"|"rollback-acquisition"|"rollback-publication"){return Err("E_UNSUPPORTED: native learning cycle operation".into());}
        let id=operative::field(q,"cycle")?;
        initial_cycle_access(&configuration,id,operation)?;
        let work=Work::open(&configuration,id,operation!="inspect")?;
        let current=work.load(self.source.namespace(),&self.trust,b)?;
        if let Some(active)=current.as_ref(){retained_cycle_scope(&configuration,id,active)?;}
        if operation=="inspect"{let state=current.ok_or("E_UNAVAILABLE: actual learning cycle")?;return summary_bounded(&work,&state,b);}
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: owner learning signature")?.clone();
        let mut state=if matches!(operation,"start"|"startExperiment"){
            let(plan,plan_digest,diagnostic_action)=self.cycle_plan(&configuration,b)?;
            if diagnostic_action.is_some()&&operation=="startExperiment"{
                return Err("E_SCOPE: a baseline-bound diagnostic retry cannot substitute an initial benchmark baseline".into());
            }
            let episodes=q["episodes"].as_array().filter(|v|!v.is_empty()&&v.len()<=64).ok_or("E_LIMIT: exact bounded episode input set")?;
            let experiment=if operation=="startExperiment"{Some(initial_experiment_policy(&configuration,&plan,episodes)?)}else{None};
            let mut request=json!({"owner":self.source.namespace(),"baseline":self.source.revision(),"episodes":episodes,"plan":plan_digest});
            let first=if let Some(policy)=experiment.as_ref(){
                request["initialExperiment"]=policy.clone();
                let first=self.cycle_first_baseline(&configuration,b)?;
                request["initialComparisonBaseline"]=first.clone();Some(first)
            }else{None};
            if let Some(current)=current{
                if current["requestDigest"]!=operative::digest("learning-cycle-request",&request)?{return Err("E_CONFLICT: learning cycle identity reused for another trial".into());}
                return summary_bounded(&work,&current,b);
            }
            let mut families=BTreeSet::new();let mut groups=BTreeSet::new();
            for episode in episodes{
                let exact=experience::query(&self.source.reader,&json!({"revision":self.source.revision(),"mode":"get","episode":episode}),&self.lease(),self.now,b)?;
                let rows=exact["episodes"].as_array().filter(|v|v.len()==1).ok_or("E_UNAVAILABLE: actual remembered episode")?;
                let statistics=&rows[0]["payload"]["statistics"];
                if statistics["learningAllowed"]!=true||statistics["sealedTruth"]!=false{return Err("E_PERMISSION: this operational memory is not granted for learning".into());}
                if statistics["creatorEvent"].is_null(){
                    families.insert(operative::field(&statistics["taskSpecification"]["context"]["learning"],"family")?.to_owned());
                    for group in statistics["groups"].as_array().ok_or("E_EVIDENCE: actual episode provenance groups")?{groups.insert(group.as_str().ok_or("E_TYPE: episode group")?.to_owned());}
                }else{
                    let (family,cohorts)=self.creator_learning_episode_scope(&rows[0],b)?;
                    families.insert(family);groups.extend(cohorts);
                }
            }
            worked_d17::validate_episodes(&plan,&families)?;
            let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
            for id in &partition.sealed{
                if !observation::source_groups(&partition,id,b)?.is_disjoint(&groups){return Err("E_EVIDENCE: remembered operational experience overlaps protected evaluation sources or subjects".into());}
            }
            let mut initial=json!({"schema":"asterion.learning-cycle/1","id":id,"owner":self.source.namespace(),"baseline":self.source.revision(),
                "requestDigest":operative::digest("learning-cycle-request",&request)?,"planDigest":plan_digest,"plan":plan,"episodes":episodes,
                "episodeFamilies":families,"episodeGroups":groups,"phase":"induction","sequence":0,"developmentResults":[],"sealedResults":[],
                "publicationParent":self.publication.as_ref().map(|publication|&publication.vector),
                "protectedTruth":"independent evaluator only","canonicalPublication":false,
                "acquisitionRollbackGenerations":configuration["acquisitionRollbackGenerations"]});
            if let Some(policy)=experiment{initial["initialExperiment"]=policy;}
            if let Some(first)=first{initial["initialComparisonBaseline"]=first;}
            if let Some(action)=diagnostic_action{initial["diagnosticAction"]=action;}
            initial
        }else{current.ok_or("E_UNAVAILABLE: actual learning cycle")?};
        let retained=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: retained native learning cycle state")?;
        let _state=self.reserve_external(retained)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(retained).filter(|n|*n>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: learning state and phase working set")?;
        if state["acquisitionRollbackGenerations"]!=configuration["acquisitionRollbackGenerations"]{
            return Err("E_PERMISSION: change of signed numerical history policy requires a new owner-authorized cycle".into());
        }
        if matches!(operation,"advance"|"rollback-acquisition")&&state["initialExperiment"].is_object()&&
            state["initialExperiment"]!=configuration["initialMatchedExperiment"]{
            return Err("E_PERMISSION: this initial experiment's exact owner-bounded grant changed".into());
        }
        if operation=="advance"&&work.protect_acquisition_states(&mut state,&configuration,&self.trust,b)?{
            // A crash cannot forget a newly protected qualification baseline
            // after the subsequent numerical sweep has begun.
            work.save(&mut state,&key,&configuration,b)?;
        }
        if operation=="rollback-acquisition"{
            if state["initialExperiment"].is_object(){
                return Err("E_PERMISSION: a bounded initial comparison cannot rewind and spend its numerical grant again".into());
            }
            // Reserve the entire admitted historical workspace externally;
            // it cannot compete with another session for unaccounted RAM.
            let historical_grant=b.limits.memory_bytes/2;
            let _historical=self.reserve_external(historical_grant)?;
            work.restore_acquisition(&mut state,&configuration,q,self.source.namespace(),&self.trust,b)?;
        }else if operation=="rollback-publication"{
            if state["phase"]=="rolled-back"{
                publication_rollback::restore(self,&work,&configuration,&mut state,q,&key,b)?;
                return summary_bounded(&work,&state,b);
            }
            publication_rollback::restore(self,&work,&configuration,&mut state,q,&key,b)?;
        }else if operation=="cancel"{
            if matches!(state["phase"].as_str(),Some("published"|"experiment-complete"|"rolled-back")){
                return Err("E_STATE: a completed experiment or published learning outcome is retained, not cancelled".into());
            }
            state["phase"]=json!("cancelled");state["pending"]=json!("retained previous operational revision");
        }else if operation=="advance"{
            if matches!(state["phase"].as_str(),Some("published"|"rejected"|"deferred-evidence"|"cancelled"|"experiment-complete"|"rolled-back")){return summary_bounded(&work,&state,b);}
            if state["baseline"]!=self.source.revision()&&state["candidate"]["revision"]!=self.source.revision(){return Err("E_REBASE_REQUIRED: learning owner revision changed".into());}
            // Reject a revoked or substituted baseline grant before another
            // induction/acquisition step, not just at the next paired case.
            self.cycle_comparison_baseline_path(&configuration,&state)?;
            let(plan,pin,diagnostic_action)=self.cycle_plan(&configuration,b)?;if pin!=state["planDigest"]||plan!=state["plan"]{return Err("E_REBASE_REQUIRED: frozen independent plan changed".into());}
            if &state["diagnosticAction"]!=diagnostic_action.as_ref().unwrap_or(&Value::Null){
                return Err("E_INTEGRITY: retained cycle changed its independently admitted action".into());
            }
            self.advance_learning(&work,&configuration,&plan,&mut state,diagnostic_action.as_ref(),b,cancel)?;
        }
        work.save(&mut state,&key,&configuration,b)?;
        summary_bounded(&work,&state,b)
    }
    fn advance_learning(&mut self,work:&Work,configuration:&Value,plan:&Value,state:&mut Value,diagnostic_action:Option<&Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<()> {
        state["pending"]=Value::Null;
        match operative::field(state,"phase")?{
            "induction"=>{
                if let Some(proposal)=learned_projector::propose_d18(self,plan,b)?{
                    if diagnostic_action.is_some(){return Err("E_SCOPE: parameter-refinement diagnosis cannot substitute a structural projector".into());}
                    // D18 replaces one already operative file-owned helper;
                    // acquisition cannot stand in for the original signed law.
                    state["proposal"]=proposal;
                    state["routes"]=json!({"selected":"same-owned-projector-substitution","sourceEpisodes":state["episodes"],"outcome":"candidate-only"});
                    state["phase"]=json!("materialization");
                    return Ok(());
                }
                let provider=&plan["provider"];
                let retained=worked_d17::retained_sources(self,plan,b,&cancel)?;
                let reservation=retained.as_ref().map(|value|self.reserve_external(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)).transpose()?;
                let proposed=self.experience_learning_with_sources(&json!({"operation":"learn","expected":state["baseline"],"episodes":state["episodes"],
                    "providerOperation":provider["operation"],"derivative":provider["derivative"],"route":provider["route"],"objective":provider["objective"],"seed":provider["seed"]}),retained.as_ref(),b,cancel)?;
                drop(reservation);drop(retained);
                worked_d17::verify_induction(plan,&proposed["proposal"]["result"],b)?;
                state["proposal"]=proposed["proposal"].clone();
                if diagnostic_action.is_some()&&state["proposal"]["result"]["nativeCandidate"].is_object(){
                    return Err("E_SCOPE: parameter-refinement diagnosis cannot materialize an unrestricted provider candidate".into());
                }
                state["routes"]=json!({"selected":provider["route"],"sourceEpisodes":state["episodes"],"outcome":"candidate-only"});
                if state["proposal"]["result"]["nativeCandidate"].is_object(){state["phase"]=json!("materialization");}
                else if provider["route"]=="variable-discovery"{
                    state["phase"]=json!("rejected");
                    state["pending"]=json!({"reason":"actual independent operational work does not yet support a changed reusable search allocation",
                        "observed":state["proposal"]["result"]["observation"],"baselinePreserved":true});
                }else{state["phase"]=json!("owned-acquisition");}
            }
            "owned-acquisition"=>{
                let acquisition=&plan["acquisition"];
                let Some(operation)=acquisition["operation"].as_str()else{state["pending"]=json!("Actual owned acquisition operation is required for this proposed architecture; initialized parameters cannot advance.");return Ok(())};
                let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: actual owned acquisition export")?;
                let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: owned acquisition mechanism")?;
                if mechanism["payload"]["acquisitionGrantRequired"]!=true{return Err("E_PERMISSION: explicit acquisition capability boundary required".into());}
                if configuration["acquisitionAuthorized"]!=true{state["pending"]=json!("Future acquisition requires its separately granted execution authority.");return Ok(())}
                let public=json!({"proposal":state["proposal"],"owner":state["owner"],"baseline":state["baseline"],"episodes":state["episodes"]});
                let inputs=bind(&acquisition["inputs"],&public,b,0)?;
                if let Some(action)=diagnostic_action{crate::native_evolution::diagnosis::admit_recipe(plan,&inputs,action,b)?;}
                initial_experiment_steps(state,&inputs)?;
                drop(public);
                let history=if configuration.get("acquisitionRollbackGenerations").is_some(){
                    let arguments=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?;
                    let history_cap=b.limits.memory_bytes.checked_sub(arguments).ok_or("E_RESOURCE_EXHAUSTED: acquisition inputs and history")?;
                    b.with_memory_cap(history_cap,|b|work.verify_acquisition_history(state,configuration,&self.trust,b))?
                }else{None};
                let checkpoint=state.get("acquisitionCheckpoint").filter(|value|!value.is_null());
                let storage=Arc::new(acquisition_storage::Storage::open_with_retention(&work.root,work.storage,checkpoint,history,b)?);
                let mut outcome=self.invoke_owned_acquisition(&json!({"operation":operation,"revision":state["baseline"],"inputs":inputs,"seed":acquisition["seed"]}),
                    &state["episodes"],checkpoint,storage,b,cancel)?;
                if outcome["result"]["complete"]==false{
                    let step=outcome["result"]["checkpoint"]["step"].clone();
                    state["acquisitionCheckpoint"]=outcome["result"]["checkpoint"].take();
                    state["acquisitionProgress"]=json!({"step":step,"last":outcome["result"]["last"],"receipt":outcome["receipt"],
                        "numericalRollbackGenerations":configuration["acquisitionRollbackGenerations"],"retiredPayloadPolicy":if configuration.get("acquisitionRollbackGenerations").is_some(){"explicit-host-retention; signed envelopes preserved"}else{"preserve-all-generations"}});
                    state["pending"]=json!("Actual owned parameter acquisition has a durable bounded continuation.");return Ok(());
                }
                if outcome["result"]["sourceRevision"]!=state["baseline"]||outcome["result"]["canonicalWrite"]!=false||
                    outcome["result"]["acquisitionPerformed"]!=true||!outcome["result"]["nativeCandidate"].is_object(){
                    return Err("E_INCOMPLETE: actual acquisition did not materialize an owned callable candidate".into());
                }
                state["acquisitionCheckpoint"]=Value::Null;
                state["acquisitionProgress"]=json!({"step":outcome["result"]["steps"],"last":outcome["result"]["last"],"receipt":outcome["receipt"]});
                state["proposal"]=outcome;state["phase"]=json!("materialization");
            }
            "materialization"=>{
                self.learning_materialize(work,configuration,plan,state,b,&cancel)?;
                learned_projector::d18_candidate(self,configuration,plan,state,b)?;
                state["phase"]=json!("development");
            }
            "development"=>{
                let index=state["developmentResults"].as_array().ok_or("E_TYPE: development observations")?.len();
                let cases=plan["development"]["cases"].as_array().ok_or("E_TYPE: frozen development cases")?;
                if let Some(case)=cases.get(index){let observed=self.learning_case(configuration,plan,state,case,false,b,cancel)?;
                    state["developmentResults"].as_array_mut().ok_or("E_TYPE")?.push(observed);
                }else{let decision=self.learning_development(configuration,plan,state,b)?;
                    // A fixed nonpromoting comparison still needs an honest
                    // held-out estimate when development did not show a gain.
                    // Incomplete or unverified production cannot move on.
                    let comparable=state["initialExperiment"].is_object()&&decision["exactPredicates"]==true&&
                        decision["untouchedRelatedTask"]==true;
                    state["phase"]=json!(if decision["accepted"]==true||comparable{"protected-allocation"}else{"rejected"});
                    state["developmentDecision"]=decision;}
            }
            "protected-allocation"=>{
                let existing=self.cycle_authority(configuration,plan,state,"allocation",b,json!({}))?;
                if existing["found"]==true{
                    if existing["allocation"]["candidate"]!=state["candidate"]["revision"]||&existing["allocation"]["baseline"]!=matched_baseline_revision(state){
                        return Err("E_EVALUATION: retained allocation belongs to another adaptive candidate".into());}
                    verify_initial_package_pair(state,&existing["allocation"])?;
                    state["allocation"]=existing;
                }else{
                    let mut groups=serde_json::Map::new();let mut ids=BTreeSet::new();
                    for case in plan["sealed"]["cases"].as_array().ok_or("E_TYPE: protected cases")?{
                        let evidence=operative::field(case,"evidenceId")?;let group=operative::field(case,"independentGroup")?;
                        if groups.insert(evidence.into(),json!(group)).is_some_and(|old|old!=group){return Err("E_EVIDENCE: one protected source cannot be split into independent groups".into());}ids.insert(evidence);
                    }
                    let allocated=self.cycle_authority(configuration,plan,state,"allocate",b,json!({"evidenceIds":ids,"independentGroups":groups}))?;
                    verify_initial_package_pair(state,&allocated["body"])?;
                    state["allocation"]=allocated;
                }
                state["phase"]=json!("protected-evaluation");
            }
            "protected-evaluation"=>{
                let index=state["sealedResults"].as_array().ok_or("E_TYPE: protected observations")?.len();
                let cases=plan["sealed"]["cases"].as_array().ok_or("E_TYPE: protected cases")?;
                if let Some(case)=cases.get(index){let observed=self.learning_case(configuration,plan,state,case,true,b,cancel)?;
                    state["sealedResults"].as_array_mut().ok_or("E_TYPE")?.push(observed);
                }else{state["phase"]=json!("independent-review");}
            }
            "independent-review"=>{
                let batch=observation::batch(plan,state,b)?;
                let signed=self.cycle_authority(configuration,plan,state,"signBatch",b,json!({"batch":batch}))?;
                let mut batch=batch;batch["signature"]=signed["proof"].clone();
                let review=self.cycle_authority(configuration,plan,state,"evaluate",b,json!({"batch":batch}))?;
                verify_initial_package_pair(state,&review["review"]["body"])?;
                let decision=&review["review"]["body"]["decision"];
                let phase=if decision["status"]=="eligible_for_authorized_atomic_promotion"{"promotion"}
                    else if decision["status"]=="retain_previous_revision"&&
                        decision["disposition"]=="deferred_for_insufficient_independent_evidence"&&
                        review["review"]["body"]["retiredToDevelopment"]==true{
                        state["pending"]=json!({"reason":"insufficient independent evidence without a measured release failure",
                            "baselinePreserved":true,"allocationRetired":true,"requiresNewIndependentlyAuthorizedAllocation":true});
                        "deferred-evidence"
                    }else{"rejected"};
                let outcome=initial_review_phase(state,&review,phase)?;
                if outcome=="experiment-complete"{
                    state["pending"]=json!({"reason":"matched review retained; this initial experiment cannot promote or replace its baseline",
                        "baselinePreserved":true,"promotionProhibited":true});
                }
                // Retain the actual batch signature only in the protected
                // signed work checkpoint, never the candidate-facing summary.
                state["batchProof"]=signed["proof"].clone();
                state["phase"]=json!(outcome);state["review"]=review;
            }
            "promotion"=>{
                if state["initialExperiment"].is_object(){return Err("E_PERMISSION: initial matched experiments cannot promote".into());}
                self.learning_promote(work,configuration,plan,state,b,&cancel)?;
            }
            other=>return Err(format!("E_STATE: unknown retained learning phase {other}").into()),
        }Ok(())
    }
}

#[cfg(test)]
mod numerical_rollback_fixture{
    use super::*;

    #[test]
    fn observed_loss_direction_is_neither_a_release_nor_a_statistical_verdict()->Result<()>{
        let mut row=json!({"metric":"continuity","stratum":"turn","groups":2,"pairedMean":-0.25,
            "upperBound":0.12,"pass":false,"privateCases":["not for display"]});
        let view=matched_measure(&row)?;
        assert_eq!(view["direction"],"lower loss");assert_eq!(view["pass"],false);
        assert!(view.get("privateCases").is_none());
        row["pairedMean"]=json!(0.1);assert_eq!(matched_measure(&row)?["direction"],"higher loss");
        row["groups"]=json!(0);assert!(matched_measure(&row).is_err());
        Ok(())
    }

    #[test]
    fn compact_nexus_history_reopens_exact_legacy_and_compact_prefixes()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:200_000_000,memory_bytes:64<<20,read_bytes:64<<20,output_bytes:64<<20,..Limits::default()},&cancel);
        let temporary=tempfile::tempdir()?;
        let configuration=json!({"journal":temporary.path(),"maximumStateBytes":2<<20,"maximumJournalBytes":64<<20});
        let id=format!("nexus-{:064x}",3);let mut work=Work::open(&configuration,&id,true)?;
        let key=ed25519_dalek::SigningKey::from_bytes(&[39u8;32]);
        let namespace=crate::neutral::identity::NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x45,0x66,0x77,0x88,0x99]);
        let owner=namespace.to_string();let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let mut state=json!({"schema":"asterion.nexus-acquisition-index-state/1","id":id,"owner":owner,
            "sequence":0,"count":130,"pageSize":1,"nextOrdinal":127,"complete":false,
            "identity":{"source":{"path":"canonical-index-fixture/é and \"pages\":null"}},
            "pages":(0..127).map(|i|format!("{i:064x}")).collect::<Vec<_>>()});
        work.save(&mut state,&key,&configuration,&mut b)?;
        let legacy=work.current_pin(&mut b)?.ok_or("fixture legacy CURRENT")?;
        let legacy_bytes=std::fs::read(work.root.join(format!("state-{legacy}.json")))?;
        let (mut state,none)=work.load_nexus_index(&owner,&trust,&mut b)?.ok_or("fixture signed legacy index")?;
        assert!(none.is_none());
        let (legacy_projection,none)=work.load_nexus_traversal(&owner,&trust,&mut b)?.ok_or("fixture legacy read-only view")?;
        assert_eq!(legacy_projection,state);assert!(none.is_none());
        let push=|state:&mut Value,next:u64|{
            state["pages"].as_array_mut().unwrap().push(json!(format!("{:064x}",next-1)));
            state["nextOrdinal"]=json!(next);
        };
        push(&mut state,128);
        work.save_nexus_index(&mut state,&key,None,None,&mut b)?;
        let first=work.current_pin(&mut b)?.ok_or("fixture compact CURRENT")?;
        let first_body=state.clone();
        let (mut state,previous)=work.load_nexus_index(&owner,&trust,&mut b)?.ok_or("fixture compact frontier")?;
        assert_eq!(state,first_body);assert!(previous.is_some());
        push(&mut state,129);
        work.save_nexus_index(&mut state,&key,None,previous.as_ref(),&mut b)?;
        let second=work.current_pin(&mut b)?.ok_or("fixture second compact CURRENT")?;
        assert_eq!(work.load_pin(&second,&owner,&trust,&mut b)?,state);
        let (projected,view)=work.load_nexus_traversal(&owner,&trust,&mut b)?.ok_or("fixture compact read-only view")?;
        let (view,observed)=view.ok_or("fixture actually uses compact blocks")?;
        let expected=operative::digest("native-nexus-corpus-index",&json!({
            "schema":"asterion.nexus-acquisition-index/1","claimsCanonicalTruth":false,
            "identity":state["identity"],"count":state["count"],"pageSize":state["pageSize"],
            "complete":state["complete"],"pages":state["pages"]
        }))?;
        assert_eq!(observed,expected);
        let mut scalar=state.clone();scalar["pages"]=Value::Null;assert_eq!(projected,scalar);
        for at in [0,127,128]{assert_eq!(view.page_pin(&work,at,&mut b)?,state["pages"][at].as_str().unwrap());}
        assert!(view.page_pin(&work,129,&mut b).is_err());
        assert!(view.memory()?<crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?);
        assert_eq!(work.load_pin(&first,&owner,&trust,&mut b)?,first_body);
        assert_eq!(std::fs::read(work.root.join(format!("state-{legacy}.json")))?,legacy_bytes);
        let legacy_envelope:Value=serde_json::from_slice(&legacy_bytes)?;
        assert_eq!(work.load_pin(&legacy,&owner,&trust,&mut b)?,legacy_envelope["body"]);

        for logical in [&first,&second]{
            let path=work.root.join(format!("index-state-{logical}.json"));
            let raw=std::fs::read(&path)?;assert!(raw.len()<legacy_bytes.len());
            let mut stored:Value=serde_json::from_slice(&raw)?;
            assert!(stored["envelope"]["body"]["pages"].is_null());
            stored["envelope"]["body"]=work.load_pin(logical,&owner,&trust,&mut b)?;
            assert_eq!(operative::digest("learning-cycle-envelope",&stored["envelope"])?,*logical);
        }
        let (_,previous)=work.load_nexus_index(&owner,&trust,&mut b)?.ok_or("fixture final compact frontier")?;
        work.storage=work.storage_footprint(&mut b)?.bytes;
        push(&mut state,130);
        assert!(work.save_nexus_index(&mut state,&key,None,previous.as_ref(),&mut b).is_err());
        assert_eq!(work.current_pin(&mut b)?.as_deref(),Some(second.as_str()));
        let stored:Value=serde_json::from_slice(&std::fs::read(work.root.join(format!("index-state-{second}.json")))?)?;
        let root=operative::field(&stored,"rosterHead")?;
        let path=work.root.join(format!("index-roster-{root}.json"));
        let mut damaged=std::fs::read(&path)?;damaged[0]^=1;acquisition_storage::fixture_replace_immutable(&path,&damaged)?;
        assert!(work.load_pin(&second,&owner,&trust,&mut b).is_err());
        assert!(work.load_nexus_traversal(&owner,&trust,&mut b).is_err());
        assert!(view.page_pin(&work,128,&mut b).is_err());
        std::fs::remove_file(&path)?;std::fs::create_dir(&path)?;
        let error=work.load_pin(&second,&owner,&trust,&mut b).unwrap_err();
        assert!(error.to_string().contains("regular immutable file"));
        assert_eq!(work.load_pin(&first,&owner,&trust,&mut b)?,first_body);
        Ok(())
    }

    #[test]
    fn exact_checkpoint_envelope_reuses_the_counted_signed_roster()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let pages=(0..1024).map(|id|format!("{id:064x}")).collect::<Vec<_>>();
        let mut body=json!({"owner":"fixture","pages":pages,"notes":["e\u{301}","north\nwall"]});
        let signature=json!({"publicKey":"0".repeat(64),"signature":"1".repeat(128)});
        let mut envelope=json!({"body":null,"proof":signature});
        let body_extent=operative::canonical_count_metered(&body,&mut |work|budget.charge(work,0))?;
        let body_held=crate::native_program::value_bytes(&body,budget.limits.memory_bytes,1)?;
        let body_scratch=operative::canonical_scratch_at_depth(&body,1,&mut |work|budget.charge(work,0))?;
        let (extent,resident,scratch)=work_envelope_plan(&envelope,body_extent,body_held,body_scratch,&mut budget)?;
        envelope["body"]=body.take();
        assert_eq!(extent,operative::canonical(&envelope)?.len()as u64);
        assert_eq!(resident,crate::native_program::value_bytes(&envelope,budget.limits.memory_bytes,0)?);
        assert_eq!(scratch,operative::canonical_scratch(&envelope,&mut |_|Ok(()))?);
        let mut deep=Value::Null;for _ in 0..128{deep=Value::Array(vec![deep]);}
        assert!(operative::canonical_scratch(&deep,&mut |_|Ok(())).is_ok());
        assert!(operative::canonical_scratch_at_depth(&deep,1,&mut |_|Ok(())).is_err());
        Ok(())
    }
    use crate::owned_training::{acquire,tests::{Parents,parse,acquisition_fixture}};
    use crate::owned_inference::Budget as NumericBudget;
    #[test]
    fn initial_matched_learning_is_bounded_and_never_promotes(){
        let cfg=json!({"initialMatchedExperiment":{"authorized":true,"cycle":"bounded-a","maximumEpisodes":2,"maximumDevelopmentCases":1,
            "maximumProtectedCases":1,"maximumOwnedSteps":4}});
        let plan=json!({"development":{"cases":["actual-case"]},"sealed":{"cases":["independent-case"]}});
        let limits=initial_experiment_policy(&cfg,&plan,&[json!("real-episode")]).unwrap();
        for operation in ["startExperiment","advance","inspect","cancel"]{
            assert!(initial_cycle_access(&cfg,"bounded-a",operation).is_ok());
            assert!(initial_cycle_access(&cfg,"bounded-b",operation).is_err());
        }
        for operation in ["start","rollback-acquisition","rollback-publication"]{
            assert!(initial_cycle_access(&cfg,"bounded-a",operation).is_err());
        }
        assert!(initial_cycle_access(&json!({}),"ordinary","start").is_ok());
        assert!(initial_cycle_access(&json!({}),"ordinary","startExperiment").is_err());
        let mut previous=json!({"schema":"asterion.learning-cycle/1","id":"bounded-a"});
        assert!(retained_cycle_scope(&cfg,"bounded-a",&previous).is_err());
        previous["initialExperiment"]=limits.clone();
        assert!(retained_cycle_scope(&cfg,"bounded-a",&previous).is_ok());
        assert!(retained_cycle_scope(&cfg,"bounded-b",&previous).is_err());
        assert!(initial_experiment_policy(&cfg,&plan,&[json!("same"),json!("same")]).is_err());
        let mut expanded=plan.clone();expanded["sealed"]["cases"]=json!(["one","two"]);
        assert!(initial_experiment_policy(&cfg,&expanded,&[json!("real")]).is_err());
        let state=json!({"initialExperiment":limits});
        assert!(initial_experiment_steps(&state,&json!({"recipe":{"steps":4}})).is_ok());
        assert!(initial_experiment_steps(&state,&json!({"recipe":{"steps":5}})).is_err());
        let eligible=json!({"review":{"proof":{"signature":"separate-authority"},"body":{"decision":{"status":"eligible_for_authorized_atomic_promotion"}}}});
        assert_eq!(initial_review_phase(&state,&eligible,"promotion").unwrap(),"experiment-complete");
        assert_eq!(initial_review_phase(&state,&eligible,"deferred-evidence").unwrap(),"deferred-evidence");
        assert!(initial_review_phase(&state,&json!({}),"promotion").is_err());
        assert_eq!(initial_review_phase(&json!({}),&eligible,"promotion").unwrap(),"promotion");
    }
    #[test]
    fn same_revisions_do_not_authorize_a_different_benchmark_or_ordinary_release()->Result<()>{
        let mut state=json!({"initialExperiment":{},"requestDigest":"1".repeat(64),"planDigest":"2".repeat(64),
            "initialComparisonBaseline":{"sha256":"3".repeat(64)},"candidate":{"candidateSha256":"4".repeat(64)}});
        let record=json!({"initialComparison":{"requestDigest":"1".repeat(64),"planDigest":"2".repeat(64),
            "baselineSha256":"3".repeat(64),"candidateSha256":"4".repeat(64),"promotionProhibited":true}});
        verify_initial_package_pair(&state,&record)?;
        assert!(verify_initial_package_pair(&state,&json!({})).is_err());
        assert!(verify_initial_package_pair(&json!({}),&record).is_err());
        verify_initial_package_pair(&json!({}),&json!({}))?;
        state["candidate"]["candidateSha256"]=json!("5".repeat(64));
        assert!(verify_initial_package_pair(&state,&record).is_err());
        state["candidate"]["candidateSha256"]=json!("4".repeat(64));
        state["requestDigest"]=json!("6".repeat(64));
        assert!(verify_initial_package_pair(&state,&record).is_err());
        Ok(())
    }
    #[test]
    fn initial_experiment_requires_a_separate_baseline()->Result<()>{
        let root=tempfile::tempdir()?;
        let baseline=root.path().join("initial.asterion");
        let working=root.path().join("working.asterion");
        std::fs::write(&baseline,b"scope only")?;std::fs::copy(&baseline,&working)?;
        let cfg=json!({"initialBenchmarkBaseline":{"path":baseline,"revision":"1".repeat(64),"sha256":"2".repeat(64)}});
        assert!(initial_baseline_grant(&cfg,&working).is_ok());
        assert!(initial_baseline_grant(&cfg,&baseline).is_err());
        #[cfg(unix)]
        {
            let alias=root.path().join("alias.asterion");std::fs::hard_link(&baseline,&alias)?;
            assert!(initial_baseline_grant(&cfg,&alias).is_err());
        }
        Ok(())
    }
    #[test]
    fn streamed_signed_checkpoint_keeps_exact_legacy_bytes_and_domain(){
        use sha2::{Digest as HashDigest,Sha256};
        let root=tempfile::tempdir().unwrap();
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{memory_bytes:64<<20,read_bytes:32<<20,work:200_000_000,output_bytes:32<<20,..Limits::default()},&c);
        let cfg=json!({"journal":root.path(),"maximumStateBytes":2<<20,"maximumJournalBytes":64<<20});
        let work=Work::open(&cfg,"streaming-journal-fixture",true).unwrap();
        let key=ed25519_dalek::SigningKey::from_bytes(&[39u8;32]);
        let namespace=crate::neutral::identity::NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x45,0x66,0x77,0x88,0x99]);
        let owner=namespace.to_string();let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let mut state=json!({"owner":owner,"sequence":0,"acquisitionCheckpoint":{
            "label":"a\u{301}","evidence":(0..4096).map(|i|format!("{i:064x}")).collect::<Vec<_>>()}});
        work.save(&mut state,&key,&cfg,&mut b).unwrap();
        let pin=work.current_pin(&mut b).unwrap().unwrap();
        let path=work.root.join(format!("state-{pin}.json"));
        let actual=std::fs::read(&path).unwrap();
        let envelope:Value=serde_json::from_slice(&actual).unwrap();
        assert_eq!(operative::canonical(&envelope).unwrap(),actual);
        let mut digest=Sha256::new();
        let domain=b"learning-cycle-envelope";
        digest.update(b"ASTERION/request/v1\0");digest.update((domain.len()as u64).to_le_bytes());digest.update(domain);
        digest.update((actual.len()as u64).to_le_bytes());digest.update(&actual);
        assert_eq!(format!("{:x}",digest.finalize()),pin);
        let reopened=work.load(&owner,&trust,&mut b).unwrap().unwrap();
        assert_eq!(operative::canonical(&reopened).unwrap(),operative::canonical(&state).unwrap());

        let write_staging=|bytes:&[u8]|{
            let mut staged=tempfile::NamedTempFile::new_in(&work.root).unwrap();
            staged.write_all(bytes).unwrap();staged
        };
        persist_work_envelope(write_staging(&actual),&path,actual.len()as u64,&mut b).unwrap();
        let mut different=actual.clone();different[8193]^=1;
        assert!(persist_work_envelope(write_staging(&different),&path,actual.len()as u64,&mut b).is_err());
        assert_eq!(std::fs::read(&path).unwrap(),actual);
        assert_eq!(work.current_pin(&mut b).unwrap().unwrap(),pin);
        // Even a well-formed file cannot take the immutable filename of a
        // different signed generation. The original source reopens intact.
        let alternate="0".repeat(64);
        std::fs::write(work.root.join(format!("state-{alternate}.json")),&actual).unwrap();
        assert!(work.load_pin(&alternate,&owner,&trust,&mut b).is_err());
        assert!(work.load_pin(&pin,&owner,&trust,&mut b).is_ok());
    }
    #[test]
    fn one_storage_sweep_applies_verified_retention_and_retains_all_signed_envelopes()->Result<()>{
        let root=tempfile::tempdir()?;
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{memory_bytes:64<<20,read_bytes:32<<20,work:200_000_000,output_bytes:32<<20,..Limits::default()},&c);
        let cfg=json!({"journal":root.path(),"maximumStateBytes":2<<20,"maximumJournalBytes":64<<20,"acquisitionRollbackGenerations":2});
        let work=Work::open(&cfg,"linked-retention",true)?;
        let key=ed25519_dalek::SigningKey::from_bytes(&[39u8;32]);
        let namespace=crate::neutral::identity::NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x44,0x55,0x66,0x77,0x88]);
        let owner=namespace.to_string();let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let span=|n:u64|json!({"sha256":format!("{n:064x}"),"nativeDigest":format!("{n:064x}"),"bytes":1});
        let path=|n|acquisition_storage::span_path(&work.root,&span(n));
        for n in 1..=5{std::fs::write(path(n)?,[n as u8])?;}
        let scratch=work.root.join(format!("acquisition-scratch-{:064x}",7));
        std::fs::write(&scratch,b"abandoned")?;
        let mut state=json!({"id":"linked-retention","owner":owner,"sequence":0,
            "requestDigest":"frozen-request","planDigest":"frozen-plan","acquisitionRollbackGenerations":2,
            "retainedObservation":span(5)});
        let mut pins=Vec::new();
        for n in 1..=4{
            state["acquisitionCheckpoint"]=json!({"parameters":{"weight":{"tensor":{"nativeSpans":[span(n)]}}}});
            if n>1{state["retainedObservation"]=Value::Null;}
            work.save(&mut state,&key,&cfg,&mut b)?;
            pins.push(work.current_pin(&mut b)?.ok_or("fixture CURRENT")?);
        }
        // The newest signed envelope can exist while CURRENT still names
        // the prior complete generation after an interrupted pointer update.
        std::fs::write(work.root.join("CURRENT"),operative::canonical(&json!({"state":pins[2]}))?)?;
        let current=work.load(&owner,&trust,&mut b)?.ok_or("fixture current root")?;
        let before=b.read_bytes;
        let authority=work.verify_acquisition_history(&current,&cfg,&trust,&mut b)?;
        let first_read=b.read_bytes-before;
        assert!(authority.is_some());assert!(path(1)?.exists());
        #[cfg(unix)]{
            let before=b.read_bytes;
            let repeated=work.verify_acquisition_history(&current,&cfg,&trust,&mut b)?.unwrap();
            assert!(b.read_bytes-before<first_read,"unchanged signed history metadata must not be reread");
            assert!(repeated.protects(&format!("{:064x}",5)));
        }
        let inventory=std::fs::read_dir(&work.root)?.try_fold(0u64,|sum,entry|->Result<u64>{Ok(sum+entry?.metadata()?.len())})?;
        let exact_retained_limit=inventory-std::fs::metadata(path(1)?)?.len()-std::fs::metadata(&scratch)?.len();
        let _storage=acquisition_storage::Storage::open_with_retention(
            &work.root,exact_retained_limit,Some(&current["acquisitionCheckpoint"]),authority,&mut b)?;
        assert!(!path(1)?.exists());assert!(!scratch.exists());
        for n in 2..=5{assert!(path(n)?.exists());}
        for pin in &pins{assert!(work.load_pin(pin,&owner,&trust,&mut b).is_ok());}
        assert_eq!(work.current_pin(&mut b)?.as_deref(),Some(pins[2].as_str()));
        Ok(())
    }
    #[test]
    fn signed_current_rollback_restores_actual_optimizer_and_sampler_then_resumes(){
        let root=tempfile::tempdir().unwrap();
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{memory_bytes:128<<20,read_bytes:128<<20,work:2_000_000_000,output_bytes:128<<20,..Limits::default()},&c);
        // Fixture authority only; never a production signing identity.
        let key=ed25519_dalek::SigningKey::from_bytes(&[39u8;32]);
        let namespace=crate::neutral::identity::NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x45,0x66,0x77,0x88,0x99]);
        let owner=namespace.to_string();let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let cfg=json!({"journal":root.path(),"maximumStateBytes":2<<20,"maximumJournalBytes":64<<20,"acquisitionRollbackAuthorized":true});
        let work=Work::open(&cfg,"actual-rollback",true).unwrap();
        let (program,graphs,mut input)=acquisition_fixture(1);
        let run=|checkpoint:Option<&Value>,input:&Value,b:&mut Budget<'_>|->Result<Value>{
            let storage=acquisition_storage::Storage::open(&work.root,work.storage,checkpoint,b)?;
            storage.admit_metadata(2<<20)?;storage.grant(Arc::new(operative::ReadMeter::new(32<<20)),32<<20)?;
            let mut n=NumericBudget::new(32<<20,1<<29);
            acquire(&program,&graphs,input,&Parents,&mut n,&c,&parse,Some(&storage),None)
        };
        let first=run(None,&input,&mut b).unwrap();assert_eq!(first["checkpoint"]["step"],1);
        let mut state=json!({"id":"actual-rollback","owner":owner,"baseline":"pinned-parent","requestDigest":"fixture-request","planDigest":"fixture-plan",
            "phase":"owned-acquisition","sequence":0,"acquisitionCheckpoint":first["checkpoint"],"acquisitionProgress":{"step":1},"acquisitionRollbackGenerations":null});
        work.save(&mut state,&key,&cfg,&mut b).unwrap();let first_pin=work.current_pin(&mut b).unwrap().unwrap();
        input["checkpoint"]=first["checkpoint"].clone();let second=run(Some(&input["checkpoint"]),&input,&mut b).unwrap();
        assert_eq!(second["checkpoint"]["step"],2);state["acquisitionCheckpoint"]=second["checkpoint"].clone();state["acquisitionProgress"]=json!({"step":2});
        work.save(&mut state,&key,&cfg,&mut b).unwrap();let second_pin=work.current_pin(&mut b).unwrap().unwrap();
        let request=json!({"stateDigest":first_pin,"expectedSequence":2});let unchanged=state.clone();
        let mut ungranted=cfg.clone();ungranted["acquisitionRollbackAuthorized"]=json!(false);
        assert!(work.restore_acquisition(&mut state,&ungranted,&request,&owner,&trust,&mut b).is_err());
        let mut stale=request.clone();stale["expectedSequence"]=json!(1);
        assert!(work.restore_acquisition(&mut state,&cfg,&stale,&owner,&trust,&mut b).is_err());
        assert_eq!(state,unchanged);
        let reference=&first["checkpoint"]["parameters"]["weight"]["tensor"]["nativeSpans"][0];
        let path=acquisition_storage::span_path(&work.root,reference).unwrap();let original=std::fs::read(&path).unwrap();
        let mut bad=original.clone();bad[0]^=1;acquisition_storage::fixture_replace_immutable(&path,&bad).unwrap();
        assert!(work.restore_acquisition(&mut state,&cfg,&request,&owner,&trust,&mut b).is_err());
        assert_eq!(state,unchanged);assert_eq!(work.current_pin(&mut b).unwrap().unwrap(),second_pin);
        acquisition_storage::fixture_replace_immutable(&path,&original).unwrap();
        work.restore_acquisition(&mut state,&cfg,&request,&owner,&trust,&mut b).unwrap();
        assert_eq!(state["acquisitionCheckpoint"],first["checkpoint"]);assert_eq!(state["sequence"],2);
        work.save(&mut state,&key,&cfg,&mut b).unwrap();
        let restored=work.load(&owner,&trust,&mut b).unwrap().unwrap();
        assert_eq!(restored["sequence"],3);assert_eq!(restored["numericalRollback"]["restoredStep"],1);
        input["checkpoint"]=restored["acquisitionCheckpoint"].clone();
        let resumed=run(Some(&input["checkpoint"]),&input,&mut b).unwrap();
        assert_eq!(resumed["checkpoint"]["parameters"],second["checkpoint"]["parameters"]);
        assert_eq!(resumed["checkpoint"]["cursors"],second["checkpoint"]["cursors"]);
        assert_eq!(work.load_pin(&second_pin,&owner,&trust,&mut b).unwrap()["acquisitionCheckpoint"],second["checkpoint"]);
    }
}
