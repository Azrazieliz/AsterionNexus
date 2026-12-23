//! Host-only import of a separately encrypted portable optimizer capsule.
//! The Java boundary verifies P-256 signatures under the edition-pinned key;
//! native verification independently binds the raw historical bytes and every
//! master/moment span to the authenticated embedded acquisition catalogue.
use super::*;
use std::io::Read;

const IMMUTABLE:&str="private-readonly-copy-on-write/1";
pub(super) struct Grant{root:PathBuf,historical_signer:String,enrolled_signer:String,immutable:bool}
impl Grant{
    pub(super) fn new(value:&Value,target:&std::path::Path)->Result<Self>{
        let fields=["directory","historicalSignerSha256","enrolledSignerSha256","signaturesVerified","signatureAlgorithm"];
        let immutable=match value.get("spanPolicy"){
            None=>false,
            Some(v) if v==IMMUTABLE=>true,
            _=>return Err("E_PERMISSION: unsupported private recovery span policy".into()),
        };
        if value.as_object().is_none_or(|row|row.len()!=fields.len()+usize::from(immutable)||fields.iter().any(|key|!row.contains_key(*key)))||
            value["signaturesVerified"]!=true||value["signatureAlgorithm"]!="SHA256withECDSA-P256"{
            return Err("E_PERMISSION: independently verified historical P-256 journal required".into())
        }
        let root=PathBuf::from(operative::field(value,"directory")?);
        let expected=target.parent().ok_or("E_PERMISSION: portable recovery job")?.join("portable-import");
        if root!=expected||!root.is_absolute()||root.canonicalize()?!=root||!fs::symlink_metadata(&root)?.file_type().is_dir(){
            return Err("E_PERMISSION: isolated host-selected portable import directory required".into())
        }
        let pin=|key|->Result<String>{
            let raw=operative::field(value,key)?;let parsed=Digest::from_str(raw)?;
            if parsed==Digest::default()||parsed.to_string()!=raw{return Err("E_INTEGRITY: canonical portable signer fingerprint".into())}Ok(raw.to_owned())
        };
        Ok(Self{root,immutable,historical_signer:pin("historicalSignerSha256")?,enrolled_signer:pin("enrolledSignerSha256")?})
    }
}

fn read(root:&std::path::Path,name:&str,maximum:u64,optional:bool,b:&mut Budget<'_>)->Result<Option<Vec<u8>>>{
    let path=root.join(name);
    let metadata=match fs::symlink_metadata(&path){
        Ok(value)=>value,
        Err(error) if optional&&error.kind()==std::io::ErrorKind::NotFound=>return Ok(None),
        Err(error)=>return Err(error.into()),
    };
    if !metadata.file_type().is_file()||metadata.len()==0||metadata.len()>maximum||metadata.len()>b.limits.memory_bytes/8{
        return Err("E_RESOURCE_EXHAUSTED: bounded exact portable metadata file required".into())
    }
    let count=metadata.len();b.charge(count.checked_mul(4).ok_or("E_LIMIT: portable metadata read work")?,count+1)?;
    let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(count+1)?)?;
    fs::File::open(path)?.take(count+1).read_to_end(&mut bytes)?;
    if bytes.len()as u64!=count{return Err("E_INTEGRITY: portable metadata changed extent".into())}
    Ok(Some(bytes))
}

fn references(parameters:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,Value>>{
    let mut spans=BTreeMap::new();let mut metadata=0u64;
    for row in parameters.as_object().ok_or("E_TYPE: portable parameter rows")?.values(){
        for slot in ["tensor","first","second"]{
            for reference in row[slot]["nativeSpans"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: complete portable optimizer spans required")?{
                b.branch()?;let sha=operative::field(reference,"sha256")?;
                acquisition_storage::span_path(std::path::Path::new(""),reference)?;
                if let Some(prior)=spans.get(sha){
                    if prior!=reference{return Err("E_INTEGRITY: conflicting portable native span identity".into())}
                }else{
                    metadata=metadata.checked_add(crate::native_program::value_bytes(reference,b.limits.memory_bytes,0)?+512)
                        .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: portable span index")?;
                    spans.insert(sha.to_owned(),reference.clone());
                }
            }
        }
    }
    Ok(spans)
}

fn inventory(root:&std::path::Path,spans:&BTreeMap<String,Value>,approval:bool,maximum:u64,b:&mut Budget<'_>)->Result<()>{
    let mut remaining=spans.keys().cloned().collect::<BTreeSet<_>>();let mut seen=BTreeSet::new();let mut bytes=0u64;let mut files=0usize;
    let expected=spans.len().checked_add(if approval{3}else{2}).ok_or("E_LIMIT: portable import file count")?;
    for entry in fs::read_dir(root)?{
        b.branch()?;files=files.checked_add(1).filter(|n|*n<=expected).ok_or("E_PERMISSION: unrelated portable import files")?;
        let entry=entry?;let file=entry.file_name();let name=file.to_str().ok_or("E_ENCODING: portable import filename")?;
        let metadata=fs::symlink_metadata(entry.path())?;
        if !metadata.file_type().is_file(){return Err("E_PERMISSION: portable import cannot contain links, directories or special files".into())}
        bytes=bytes.checked_add(metadata.len()).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: portable import exceeds its host storage grant")?;
        if matches!(name,"request.json"|"progress.json")||(approval&&name=="approval.json"){
            if !seen.insert(name.to_owned()){return Err("E_INTEGRITY: repeated portable metadata file".into())}
        }else{
            let sha=name.strip_prefix("acquisition-span-").filter(|sha|remaining.remove(*sha)).ok_or("E_PERMISSION: unselected portable import span")?;
            if metadata.len()!=spans[sha]["bytes"].as_u64().ok_or("E_TYPE: portable span extent")?{
                return Err("E_INTEGRITY: imported span extent differs from the anchored checkpoint".into())
            }
        }
    }
    if files!=expected||!remaining.is_empty()||seen.len()!=(if approval{3}else{2}){
        return Err("E_INTEGRITY: incomplete exact portable import roster".into())
    }
    Ok(())
}

// The legacy grant always receives a separate copy. A new explicit host
// policy can share an already authenticated, private 0400 inode. Writers
// never modify a canonical span: all changes create new digest names or
// atomically replace a damaged entry. Retirement only removes a name.
#[cfg(unix)]
fn link_immutable(input:&std::path::Path,dest:&std::path::Path,count:u64)->Result<bool>{
    use std::os::unix::fs::MetadataExt;
    let before=fs::symlink_metadata(input)?;
    if !before.file_type().is_file()||before.len()!=count{return Err("E_INTEGRITY: verified recovery span changed".into())}
    if before.mode()&0o7777!=0o400{return Ok(false)}
    for path in [input,dest]{
        let parent=fs::symlink_metadata(path.parent().ok_or("E_PERMISSION: recovery span parent")?)?;
        if !parent.file_type().is_dir()||before.uid()!=parent.uid()||parent.mode()&0o022!=0{
            return Ok(false)
        }
    }
    if let Err(e)=fs::hard_link(input,dest){
        if e.kind()==std::io::ErrorKind::AlreadyExists{
            return Err("E_CONFLICT: unexpected portable destination appeared".into())
        }
        return Ok(false)
    }
    let linked=fs::symlink_metadata(dest)?;
    if !linked.file_type().is_file()||linked.dev()!=before.dev()||linked.ino()!=before.ino()||
        linked.uid()!=before.uid()||linked.mode()&0o7777!=0o400||linked.len()!=count{
        return Err("E_INTEGRITY: portable immutable adoption changed identity".into())
    }
    Ok(true)
}
#[cfg(not(unix))]
fn link_immutable(_: &std::path::Path,_:&std::path::Path,_:u64)->Result<bool>{Ok(false)}

fn reserve_phone(_dir:&std::path::Path,_bytes:u64)->Result<()>{
    #[cfg(target_os="android")]
    {
        let free=fs2::available_space(_dir)?;
        if _bytes>free.saturating_sub((64u64<<20).max(free/20)){
            return Err("E_RESOURCE_EXHAUSTED: phone recovery reserve reached during optimizer adoption".into())
        }
    }
    Ok(())
}

fn copy_spans(source:&Grant,target:&learning_cycle::Work,spans:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    let observed=target.storage_footprint(b)?;
    let mut footprint=observed.bytes;let mut entries=observed.files;let mut block=[0u8;65536];
    if footprint>target.storage{return Err("E_RESOURCE_EXHAUSTED: portable destination already exceeds its grant".into())}
    for reference in spans.values(){
        b.branch()?;let destination=acquisition_storage::span_path(&target.root,reference)?;
        let count=reference["bytes"].as_u64().ok_or("E_TYPE: portable span extent")?;
        let sha=operative::field(reference,"sha256")?;
        let replace=match fs::symlink_metadata(&destination){
            Ok(metadata)=>{
                if !metadata.file_type().is_file(){return Err("E_INTEGRITY: conflicting portable destination span".into())}
                if metadata.len()==count{
                    let mut old=fs::File::open(&destination)?;
                    let mut hash=Sha256::new();let mut remaining=count;
                    while remaining>0{
                        let n=usize::try_from(remaining.min(block.len()as u64))?;b.charge(n as u64*3,n as u64)?;
                        old.read_exact(&mut block[..n])?;hash.update(&block[..n]);remaining-=n as u64;
                    }
                    if format!("{:x}",hash.finalize())==sha{continue}
                }
                Some(metadata.len())
            },
            Err(e) if e.kind()==std::io::ErrorKind::NotFound=>None,
            Err(e)=>return Err(e.into())
        };
        footprint=footprint.checked_add(count).filter(|n|*n<=target.storage).ok_or("E_RESOURCE_EXHAUSTED: restored optimizer storage")?;
        let incoming=acquisition_storage::span_path(&source.root,reference)?;
        let next=entries.checked_add(1).filter(|v|*v<=learning_cycle::Work::entry_limit(target.storage))
            .ok_or("E_RESOURCE_EXHAUSTED: recovery staging entry limit")?;
        if replace.is_none(){entries=next;}
        reserve_phone(&target.root,16384)?;
        b.check()?;
        if source.immutable&&replace.is_none()&&link_immutable(&incoming,&destination,count)?{
            b.charge(1,0)?;
            continue
        }
        // Mutable, cross-device and legacy imports still get independent
        // freshly staged sparse copies. No damaged inode is edited in place.
        let mut input=fs::File::open(incoming)?;
        let mut copied=Sha256::new();let mut staged=tempfile::NamedTempFile::new_in(&target.root)?;let mut remaining=count;
        let mut written=0usize;
        while remaining>0{
            let n=usize::try_from(remaining.min(block.len()as u64))?;b.charge(n as u64*3,n as u64)?;
            input.read_exact(&mut block[..n])?;copied.update(&block[..n]);
            b.charge(n as u64,0)?;
            let literal=block[..n].chunks(4096).filter(|page|page.len()!=4096||page.iter().any(|&x|x!=0)).count();
            reserve_phone(&target.root,(literal as u64+1)*4096)?;
            acquisition_storage::append_fresh_pages(staged.as_file_mut(),&block[..n],&mut written)?;
            remaining-=n as u64;
        }
        if written as u64!=count{return Err("E_INTEGRITY: restored tensor extent".into())}
        staged.as_file().set_len(count)?;
        let mut extra=[0u8;1];b.charge(1,1)?;
        if input.read(&mut extra)?!=0{return Err("E_INTEGRITY: portable span changed while copying".into())}
        if format!("{:x}",copied.finalize())!=sha{return Err("E_INTEGRITY: portable span changed digest while copying".into())}
        staged.as_file().sync_all()?;
        if let Some(old)=replace{
            // The producer work lease excludes competing writers. Only a
            // damaged file at this exact authenticated name can be repaired.
            staged.persist(&destination).map_err(|error|error.error)?;
            footprint=footprint.checked_sub(old).ok_or("E_INTEGRITY: recovery footprint changed")?;
        }else{staged.persist_noclobber(&destination).map_err(|error|error.error)?;}
    }
    operative::durable::sync_directory(&target.root)
}

pub(super) fn restore(session:&NativeSession,grant:&RecoveryGrant,portable:&Grant,work:&learning_cycle::Work,
    origin:&Value,blueprint:Option<&Value>,b:&mut Budget<'_>)->Result<Value>{
    let (request_limit,progress_limit)=super::super::initial_acquisition::portable_metadata(b.limits.memory_bytes);
    let request=read(&portable.root,"request.json",request_limit,false,b)?.ok_or("E_INTEGRITY: portable request")?;
    let progress=read(&portable.root,"progress.json",progress_limit,false,b)?.ok_or("E_INTEGRITY: portable progress")?;
    let historical=super::super::initial_acquisition::verify_portable_journal(&request,&progress,origin,blueprint,
        &grant.profile,&portable.historical_signer,b)?;
    drop(request);drop(progress);
    if historical["historicalJob"]==grant.job{return Err("E_PERMISSION: portable recovery requires a fresh acquisition job".into())}
    let approval=read(&portable.root,"approval.json",1<<20,true,b)?;
    let approval=if let Some(raw)=approval{
        if format!("{:x}",Sha256::digest(&raw))!=operative::field(&historical,"approvalBinding")?{
            return Err("E_INTEGRITY: portable original approval scope differs from its authenticated binding".into())
        }
        Some(String::from_utf8(raw)?)
    }else{None};
    let rows=&historical["parameters"];let spans=references(rows,b)?;
    inventory(&portable.root,&spans,approval.is_some(),grant.maximum,b)?;
    let enrollment=json!({"schema":"asterion.historical-optimizer-reenrollment/1",
        "historicalSignerSha256":portable.historical_signer,"enrolledSignerSha256":portable.enrolled_signer,
        "requestSha256":historical["requestSha256"],"checkpointSha256":historical["checkpointSha256"],
        "historicalJob":historical["historicalJob"],"historicalSteps":historical["historicalSteps"],
        "approvalBinding":historical["approvalBinding"],"approvalScopeAvailable":approval.is_some(),
        "approvalScopeSha256":if approval.is_some(){historical["approvalBinding"].clone()}else{Value::Null},
        "historicalSourceAccessAuthorized":false,"historicalCompletionCopied":false});
    let receipt=json!({"schema":"asterion.embedded-learning-recovery/1","job":grant.job,"profile":grant.profile,
        "sourceNamespace":session.source.namespace(),"sourceRevision":session.source.revision(),"modelRevision":origin["modelRevision"],
        "sourceLineage":origin["lineage"],"sourceEvidence":origin["evidence_roots"],"sourceParameterAcquisition":origin["parameter_acquisition"],
        "proposal":historical["proposal"],"parameters":rows,"maximumStorageBytes":grant.maximum,
        "recoveryClass":"verified-embedded-weights-exact-optimizer","optimizerHistoryPreserved":true,
        "historicalParameterValuesPreserved":true,"empiricallyQualified":false,"accepted":false,"complete":false,
        "reenrollment":enrollment,"optimizer":historical["optimizer"],"historicalApprovalUtf8":approval});
    crate::native_program::value_bytes(&receipt,b.limits.memory_bytes/2,0)?;
    let length=crate::host::count_json(&receipt,b.limits.output_bytes.min(progress_limit),b.cancellation())?;
    b.charge(length as u64,0)?;
    let checkpoint=json!({"parameters":rows});
    acquisition_storage::verify_retained_checkpoint(&portable.root,&checkpoint,b)?;
    copy_spans(portable,work,&spans,b)?;
    // Independent destination verification covers every shared or copied full tensor,
    // both f64 moment arrays, aligned spans, finite masters and nonnegative
    // second moments. An interrupted or damaged import never becomes a seed.
    acquisition_storage::verify_retained_checkpoint(&work.root,&checkpoint,b)?;
    Ok(receipt)
}

#[cfg(all(test,unix))]
mod tests{
    use super::*;
    use std::os::unix::fs::{MetadataExt,PermissionsExt};

    #[test]
    fn immutable_alias_requires_exact_readonly_mode_and_survives_source_replacement()->Result<()>{
        let root=tempfile::tempdir()?;
        fs::set_permissions(root.path(),fs::Permissions::from_mode(0o700))?;
        let input=root.path().join("incoming");let output=root.path().join("adopted");
        fs::write(&input,b"master")?;
        fs::set_permissions(&input,fs::Permissions::from_mode(0o600))?;
        assert!(!link_immutable(&input,&output,6)?);
        assert!(!output.exists());
        fs::set_permissions(&input,fs::Permissions::from_mode(0o400))?;
        assert!(link_immutable(&input,&output,5).is_err());
        assert!(link_immutable(&input,&output,6)?);
        assert_eq!(fs::metadata(&input)?.ino(),fs::metadata(&output)?.ino());
        assert!(link_immutable(&input,&output,6).is_err());
        let replacement=root.path().join("replacement");fs::write(&replacement,b"change")?;
        fs::rename(&replacement,&input)?;
        assert_eq!(fs::read(&output)?,b"master");
        Ok(())
    }

    #[test]
    fn recovery_policy_is_an_explicit_opening_host_choice()->Result<()>{
        let root=tempfile::tempdir()?;
        let canonical=root.path().canonicalize()?;
        let incoming=canonical.join("portable-import");fs::create_dir(&incoming)?;
        let target=canonical.join("spans");
        let mut values=json!({"directory":incoming,"historicalSignerSha256":"a".repeat(64),
            "enrolledSignerSha256":"b".repeat(64),"signaturesVerified":true,"signatureAlgorithm":"SHA256withECDSA-P256"});
        assert!(!Grant::new(&values,&target)?.immutable);
        values["spanPolicy"]=json!(IMMUTABLE);
        assert!(Grant::new(&values,&target)?.immutable);
        values["spanPolicy"]=json!("unrestricted");
        assert!(Grant::new(&values,&target).is_err());
        Ok(())
    }
}
