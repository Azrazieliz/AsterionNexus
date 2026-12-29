//! An actual full Voice candidate from an exact completed full journal and
//! its independently acquired acoustic extraction. Only weights that moved
//! on an exclusively waveform-flow production path may be substituted.
//! No full recipe, cursor, original, or role is fabricated; this is a
//! separate candidate derivation, not another completed full acquisition.
use super::*;
use super::super::{refinement,acoustic_correction,inherited_roots};
use std::collections::{BTreeMap,BTreeSet};

fn bank(graph:&Value)->Result<BTreeSet<String>>{
    graph["parameters"].as_object().ok_or("E_MODEL: admitted Voice graph parameter bank")?
        .values().map(|d|operative::field(d,"acquisitionKey").map(str::to_owned)).collect()
}
fn exclusive_flow(full:&owned_graph::Checked)->Result<BTreeSet<String>>{
    let mut flows=BTreeSet::new();let mut protected=BTreeSet::new();
    let stages=full.recipe["stages"].as_array().ok_or("E_MODEL: exact full Voice roles")?;
    for (name,graph) in &full.graphs{
        let is_flow=stages.iter().any(|s|s["graph"]==name.as_str()&&s["corpus"]=="waveform-flow");
        let other=stages.iter().any(|s|s["graph"]==name.as_str()&&s["corpus"]!="waveform-flow");
        let keys=bank(graph)?;
        if is_flow&&!other{flows.extend(keys);}else{protected.extend(keys);}
    }
    flows.retain(|name|!protected.contains(name));
    if flows.is_empty()||protected.is_empty(){return Err("E_INCOMPATIBLE: no separable full Voice waveform-flow bank".into())}
    Ok(flows)
}
fn pin(full:&Value)->Value{
    json!({"job":full["job"],"requestSha256":full["requestSha256"],"checkpointSha256":full["checkpointSha256"]})
}
fn set(value:&Value)->Result<BTreeSet<String>>{
    let rows=value.as_array().ok_or("E_TYPE: exact acoustic moved roster")?;
    let result=rows.iter().map(|v|v.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: parameter key".into())).collect::<Result<BTreeSet<_>>>()?;
    if result.len()!=rows.len(){return Err("E_INTEGRITY: duplicate moved parameter".into())}
    Ok(result)
}
struct Acoustic{
    request:Value,proof:Value,checked:owned_graph::Checked,work:Work,raw_pin:Value,
}
fn raw_reopen(raw:&[u8],progress:&[u8],key:Digest,grant:&Grant,portable:bool,b:&mut Budget<'_>)->Result<Acoustic>{
    let request=parse(raw,b)?;
    authorize(&request,Some(grant),b)?;
    let mut proof=parse(progress,b)?;
    let saved=checkpoint(&mut proof,&request,&sha(raw),&key.to_string(),Some(grant))?;
    proof["checkpoint"]=saved;
    refinement::admit_raw_voice_proof(&request,&proof)?;
    if proof["complete"]!=true||!refinement::spectral_voice_component(&request)||
        proof["refinementBase"]["capacityMigration"]["schema"]!=refinement::VOICE_EXTRACT||
        proof["refinementBase"].get("optimizerRestart").is_some(){
        return Err("E_INCOMPLETE: complete exact acoustic extraction from a full Voice required".into());
    }
    refinement::check_voice_extract_record(&proof["refinementBase"]["capacityMigration"],&request)?;
    let checked=admit(&request,b)?;
    let work=grant.open(&request,b)?;
    if portable{crate::native_session::acquisition_storage::verify_retained_checkpoint(&work.root,&proof["checkpoint"],b)?;}
    else{storage::verify(&work,&request,&proof["checkpoint"],b)?;}
    for v in checked.graphs.values().chain([&checked.program,&checked.recipe,&checked.parameters,&request,&proof]){
        let n=value_bytes(v,b.limits.memory_bytes,0)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(n).ok_or("E_RESOURCE_EXHAUSTED: retained acoustic donor")?;
    }
    let raw_pin=json!({"job":request["job"],"requestSha256":sha(raw),"checkpointSha256":sha(progress),
        "signerSha256":proof["signerSha256"]});
    Ok(Acoustic{request,proof,checked,work,raw_pin})
}
/// Derive production registry and actual span selection, preserving the
/// full acquisition lineage as *historical* role evidence. Acoustic
/// validation of the unmerged component is not inherited: even a
/// successful component might depend on a protected linguistic change.
fn derive(full:&mut Reopened,donor:&Acoustic,journal:JournalBudget,b:&mut Budget<'_>,c:&AtomicBool)->Result<BTreeSet<String>>{
    if !refinement::full_voice_target(&full.request)||!refinement::studio_target(&full.request)||
        full.row["productionSourceBound"]!=true||full.row["signerSha256"]!=donor.raw_pin["signerSha256"]{
        return Err("E_INCOMPATIBLE: complete compatible source-bound full Voice incumbent".into())
    }
    let expected=pin(&full.row);
    let source=&donor.request["proposal"]["architecture"]["source"];
    let base=&donor.proof["refinementBase"];
    if source["componentAcousticParent"]!=expected||source["voiceIncumbentAcoustic"]!=expected||
        base["capacityMigration"]["source"]!=expected||
        base["requestSha256"]!=expected["requestSha256"]||base["checkpointSha256"]!=expected["checkpointSha256"]{
        return Err("E_STALE: acoustic donor does not descend from this exact full incumbent".into())
    }
    let safe=exclusive_flow(&full.checked)?;
    let graph=donor.checked.graphs.get("voice.waveform-continuation").ok_or("E_MODEL: actual donor acoustic graph")?;
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let future=acoustic_correction::select(graph,&|n|{
        b.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: acoustic successor incidence")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: acoustic successor incidence".into());}
        used.set(next);Ok(())
    })?.iter().map(|local|operative::field(&graph["parameters"][*local],"acquisitionKey").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
    b.charge(used.get(),0)?;
    let original=full.proof["checkpoint"]["parameters"].as_object().ok_or("E_MODEL: incumbent tensor bank")?;
    let revised=donor.proof["checkpoint"]["parameters"].as_object().ok_or("E_MODEL: donor tensor bank")?;
    let old_declarations=full.checked.parameters.as_object().ok_or("E_MODEL: incumbent declarations")?;
    let new_declarations=donor.checked.parameters.as_object().ok_or("E_MODEL: donor declarations")?;
    if revised.len()!=new_declarations.len()||revised.len()!=base["parameters"].as_object().map_or(0,|v|v.len()){
        return Err("E_INTEGRITY: extracted parameter bank differs from exact ancestry".into())
    }
    let mut changed=BTreeSet::new();let mut selected=BTreeSet::new();let mut provenance=BTreeMap::new();
    for(name,after) in revised{
        b.branch()?;
        let before=original.get(name).ok_or("E_INTEGRITY: donor parameter absent from incumbent")?;
        let ancestor=&base["parameters"][name];
        if old_declarations.get(name)!=new_declarations.get(name)||ancestor["step"]!=before["step"]||
            ancestor["acquisition"]!=before["acquisition"]||ancestor["tensorSha256"]!=before["tensor"]["sha256"]||
            ancestor["firstSha256"]!=before["first"]["sha256"]||ancestor["secondSha256"]!=before["second"]["sha256"]{
            return Err("E_INTEGRITY: donor did not inherit exact incumbent tensor, optimizer and source history".into())
        }
        let moved=before["tensor"]["sha256"]!=after["tensor"]["sha256"];
        if !future.contains(name)&&before!=after{return Err("E_INTEGRITY: frozen acoustic reconstruction tensor or moment changed".into())}
        if moved{changed.insert(name.clone());}
        if !moved||!safe.contains(name){continue}
        let old_step=before["step"].as_u64().ok_or("E_INTEGRITY: incumbent learning clock")?;
        let step=after["step"].as_u64().filter(|v|*v>old_step).ok_or("E_INTEGRITY: donor actual moved row learning clock")?;
        for field in ["evidence","objectives"]{
            let old=set(&before["acquisition"][field])?;
            let next=set(&after["acquisition"][field])?;
            if !old.is_subset(&next){return Err("E_INTEGRITY: erased predecessor acquisition history".into())}
        }
        if after["acquisition"]["updates"]!=after["step"]{
            return Err("E_INTEGRITY: donor optimizer evidence clock".into())
        }
        selected.insert(name.clone());
        provenance.insert(name.clone(),json!({"origin":"verified-acoustic-extraction","beforeTensor":before["tensor"]["sha256"],
            "tensor":after["tensor"]["sha256"],"first":after["first"]["sha256"],"second":after["second"]["sha256"],
            "priorUpdates":old_step,"updates":step}));
    }
    if changed!=set(&donor.proof["refinementMovedParameters"])?||selected.is_empty(){
        return Err("E_EVIDENCE: exact actual numerical movement in separable full Voice flow required".into());
    }
    let old_model=full.row["modelRevision"].clone();
    let kept=changed.difference(&selected).cloned().collect::<BTreeSet<_>>();
    // Candidate registry is not a forged combined full checkpoint: only
    // selected parameter table/history and explicit composite lineage change.
    let successor=json!({"schema":"asterion.e06-acoustic-successor/1","incumbent":expected,
        "incumbentModelRevision":old_model,"component":donor.raw_pin,"replacedRows":provenance,
        "excludedMovedRows":kept,"allOtherRows":"exact-full-incumbent","originalFullRolesRetained":true,
        "optimizerRowsRetainedInTheirExactJournals":true,"mergedCheckpointCreated":false,
        "componentComparisonInherited":false,"fullIndependentComparisonRequired":true,
        "qualityAccepted":false,"canonicalWrite":false});
    for name in &selected{
        let owned=operative::field(&full.request["proposal"]["architecture"]["source"]["parameterNames"],name)?;
        let row=&revised[name];let tensor=&row["tensor"];
        full.row["manifest"]["parameters"][owned]=json!({"dtype":"f32le","shape":tensor["shape"],"sha256":tensor["sha256"],"bytes":tensor["bytes"]});
        full.row["manifest"]["parameter_acquisition"][owned]=row["acquisition"].clone();
    }
    let mut roots=full.row["manifest"]["evidence_roots"].as_array().ok_or("E_INTEGRITY: incumbent evidence")?.iter()
        .map(|r|r.as_str().map(str::to_owned).ok_or_else(||"E_INTEGRITY: incumbent evidence root".into())).collect::<Result<BTreeSet<_>>>()?;
    roots.extend(super::super::roots(&donor.request["authority"]["originals"])?.iter().map(ToString::to_string));
    roots.extend(inherited_roots(&donor.proof)?.iter().map(ToString::to_string));
    full.row["manifest"]["evidence_roots"]=json!(roots);
    full.row["manifest"]["lineage"][0]["voiceAcousticSuccessor"]=successor.clone();
    let revision=sha(&document(&full.row["manifest"],journal.progress,b,c)?);
    let selector=json!({"model":full.row["job"],"revision":revision});
    let digest=sha(&document(&selector,256,b,c)?);
    full.row["modelRevision"]=json!(revision);
    full.row["selectorDigest"]=json!(digest);
    full.row["selector"]=selector;
    full.row["voiceAcousticSuccessor"]=successor;
    Ok(selected)
}

/// A distinct warm bank in a new private learning job. The exact source
/// rows are shared by content address; fallback copies are bounded and
/// independently verified. No full cursor or new supervision is copied.
fn materialize(full:&Reopened,donor:&Acoustic,selected:&BTreeSet<String>,target:&Grant,job:&str,
    namespace:&str,revision:&str,model:&str,enrolled:Digest,portable:bool,journal:JournalBudget,b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    use std::io::Write;
    use crate::native_session::acquisition_storage;
    let namespace:crate::neutral::NamespaceId=namespace.parse()?;
    let revision:Digest=revision.parse()?;
    let model:Digest=model.parse()?;
    let _:crate::neutral::NamespaceId=job.parse()?;
    let portable_stage=full.work.root.parent().and_then(|p|p.parent()).and_then(|p|p.parent());
    let isolated_import=portable_stage.is_some_and(|p|p.parent()==target.root.parent()&&
        p.file_name().and_then(|n|n.to_str()).and_then(|n|n.strip_prefix("private-stage-v2-"))
            .is_some_and(|id|id.parse::<crate::neutral::NamespaceId>().is_ok()));
    if model.to_string()!=full.row["modelRevision"]||revision==Digest::default()||target.verify||
        job==full.request["job"]||job==donor.request["job"]||namespace.to_string()==job||
        (!portable&&target.root.parent().and_then(|p|p.parent())!=full.work.root.parent().and_then(|p|p.parent()))||
        (portable&&!isolated_import){
        return Err("E_SCOPE: exact separately signed candidate and distinct private continuation work".into())
    }
    let work=target.open(&json!({"job":job}),b)?;
    let full_rows=full.proof["checkpoint"]["parameters"].as_object().ok_or("E_MODEL: full Voice source rows")?;
    let donor_rows=donor.proof["checkpoint"]["parameters"].as_object().ok_or("E_MODEL: acoustic source rows")?;
    let mut rows=serde_json::Map::new();
    let mut refs=BTreeMap::<String,(&Work,&Value)>::new();
    for(name,original) in full_rows{
        b.branch()?;
        let (source,row)=if selected.contains(name){(&donor.work,donor_rows.get(name).ok_or("E_MODEL: selected acoustic row")?)}else{(&full.work,original)};
        for slot in ["tensor","first","second"]{
            for reference in row[slot]["nativeSpans"].as_array().ok_or("E_INTEGRITY: complete merged numerical slot")?{
                b.branch()?;
                let key=operative::field(reference,"sha256")?.to_owned();
                if let Some((_,other))=refs.get(&key){if *other!=reference{return Err("E_INTEGRITY: composite native page alias".into());}}
                else{refs.insert(key,(source,reference));}
            }
        }
        rows.insert(name.clone(),row.clone());
    }
    let mut footprint=work.storage_footprint(b)?.bytes;
    // The logical grant covers all pages even if they can share one inode.
    for (source,reference) in refs.values(){
        b.branch()?;
        let destination=span_path(&work.root,reference)?;
        let count=reference["bytes"].as_u64().ok_or("E_TYPE: composite page extent")?;
        if destination.exists(){
            let info=fs::symlink_metadata(&destination)?;
            if !info.file_type().is_file()||info.len()!=count{return Err("E_INTEGRITY: existing composite page extent".into())}
            continue;
        }
        footprint=footprint.checked_add(count).filter(|n|*n<=work.storage).ok_or("E_RESOURCE_EXHAUSTED: exact composite work storage")?;
        let path=span_path(&source.root,reference)?;
        if acquisition_storage::shareable_span(&path,count)?&&fs::hard_link(&path,&destination).is_ok(){continue}
        #[cfg(target_os="android")]
        {let free=fs2::available_space(&work.root)?;
            if count>free.saturating_sub((64u64<<20).max(free/20)){return Err("E_RESOURCE_EXHAUSTED: composite fallback reaches phone reserve".into());}}
        let mut input=File::open(&path)?;
        let mut stage=tempfile::NamedTempFile::new_in(&work.root)?;
        let mut buffer=[0u8;65536];let mut left=count;
        while left>0{
            let n=left.min(buffer.len()as u64)as usize;
            b.charge(n as u64*2,n as u64)?;
            input.read_exact(&mut buffer[..n])?;
            stage.write_all(&buffer[..n])?;left-=n as u64;
        }
        if input.read(&mut buffer[..1])?!=0{return Err("E_INTEGRITY: composite fallback source extent changed".into())}
        stage.as_file().sync_all()?;
        stage.persist_noclobber(&destination).map_err(|e|e.error)?;
        // Immutable host-private acquisition page; later verification
        // does not rely on its name or permissions alone.
        let mut permissions=fs::metadata(&destination)?.permissions();permissions.set_readonly(true);
        fs::set_permissions(&destination,permissions)?;
    }
    let warm=json!({"parameters":rows});
    acquisition_storage::verify_retained_checkpoint(&work.root,&warm,b)?;
    File::open(&work.root)?.sync_all()?;
    let lineage=&full.row["manifest"]["lineage"];
    let anchor=&lineage[0];
    let mut proposal=full.request["proposal"].clone();
    let tokenizer=proposal["architecture"]["source"]["ownedAssets"]["tokenizer"].clone();
    proposal["architecture"]["source"]["ownedAssets"]=if tokenizer.is_null(){json!({})}else{json!({"tokenizer":tokenizer})};
    let receipt=json!({"schema":"asterion.embedded-learning-recovery/1","job":job,"profile":"E06","sourceNamespace":namespace.to_string(),
        "sourceRevision":revision.to_string(),"modelRevision":model.to_string(),"sourceLineage":lineage,
        "sourceEvidence":full.row["manifest"]["evidence_roots"],"sourceParameterAcquisition":full.row["manifest"]["parameter_acquisition"],
        "proposal":proposal,"parameters":warm["parameters"],"maximumStorageBytes":target.maximum,
        "recoveryClass":super::super::portable_recovery::VOICE_COMPOSITE_CLASS,
        "optimizerHistoryPreserved":true,"historicalParameterValuesPreserved":true,
        "optimizer":full.checked.program["policy"]["optimizer"],"historicalApprovalUtf8":null,
        "reenrollment":{"schema":super::super::portable_recovery::REENROLLMENT,"historicalSignerSha256":anchor["signerSha256"],
            "enrolledSignerSha256":enrolled.to_string(),"requestSha256":anchor["requestSha256"],"checkpointSha256":anchor["checkpointSha256"],
            "historicalJob":anchor["job"],"historicalSteps":full.proof["checkpoint"]["step"],"approvalBinding":anchor["approvalBinding"],
            "approvalScopeAvailable":false,"approvalScopeSha256":null,"historicalSourceAccessAuthorized":false,"historicalCompletionCopied":false},
        "empiricallyQualified":false,"accepted":false,"complete":false});
    document(&receipt,journal.progress,b,c)
}

enum Action{Inspect,Lower{namespace:String,epoch:u64,maximum:u64},Verify{namespace:String,epoch:u64,plan:Vec<u8>},
    Recover{target:Grant,job:String,namespace:String,revision:String,model:String,enrolled:Digest,portable:bool}}
fn run(full_raw:&[u8],full_progress:&[u8],full_grant:&Grant,donor_raw:&[u8],donor_progress:&[u8],donor_grant:&Grant,key:Digest,
    memory:u64,journal:JournalBudget,action:Action,sink:&mut dyn FnMut(&[u8])->Result<()>)->Result<Vec<u8>>{
    if full_grant.root==donor_grant.root||full_grant.root.parent().and_then(|p|p.parent())!=donor_grant.root.parent().and_then(|p|p.parent()){
        return Err("E_PERMISSION: distinct private Voice journals from same enrolled workspace".into())
    }
    let c=AtomicBool::new(false);
    let mut b=budget(memory,journal.plan(),&c)?;
    b.limits.read_bytes=storage::read_window(full_grant.maximum)?.checked_add(storage::read_window(donor_grant.maximum)?).ok_or("E_LIMIT: Voice successor read budget")?;
    let portable=matches!(&action,Action::Recover{portable:true,..});
    let mut full=reopen_with_mode(full_raw,full_progress,key,full_grant,true,true,portable,&mut b,&c)?;
    // The full independent grant remains the work ceiling; the donor does
    // not silently increase residency or grant unlimited execution.
    let donor=raw_reopen(donor_raw,donor_progress,key,donor_grant,portable,&mut b)?;
    let selected=derive(&mut full,&donor,journal,&mut b,&c)?;
    match action{
        Action::Inspect=>document(&full.row,journal.progress,&mut b,&c),
        Action::Recover{target,job,namespace,revision,model,enrolled,portable}=>materialize(&full,&donor,&selected,&target,&job,&namespace,&revision,&model,enrolled,portable,journal,&mut b,&c),
        Action::Lower{namespace,epoch,maximum}=>bootstrap_lower::compile_voice_successor(
            bootstrap_lower::Acquired{request:&full.request,proof:&full.proof,registry:&full.row,work:&full.work},
            bootstrap_lower::VoiceOverlay{proof:&donor.proof,work:&donor.work,selected:&selected},&namespace,epoch,maximum,sink,&mut b,&c),
        Action::Verify{namespace,epoch,plan}=>{
            let generated=bootstrap_lower::compile_voice_successor(
                bootstrap_lower::Acquired{request:&full.request,proof:&full.proof,registry:&full.row,work:&full.work},
                bootstrap_lower::VoiceOverlay{proof:&donor.proof,work:&donor.work,selected:&selected},&namespace,epoch,u64::MAX,
                &mut |_|Ok(()),&mut b,&c)?;
            if generated!=plan{return Err("E_INTEGRITY: candidate differs from independently reopened dual-parent Voice lowering".into())}
            document(&json!({"schema":"asterion.e06-acoustic-successor-verification/1",
                "modelRevision":full.row["modelRevision"],"selectorDigest":full.row["selectorDigest"],"planSha256":sha(&plan),
                "voiceAcousticSuccessor":full.row["voiceAcousticSuccessor"],"qualityAccepted":false,"canonicalWrite":false}),journal.progress,&mut b,&c)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_voiceSuccessor0(
    mut env:JNIEnv,_:JClass,full:JByteArray,full_progress:JByteArray,full_path:JByteArray,full_max:jlong,
    donor:JByteArray,donor_progress:JByteArray,donor_path:JByteArray,donor_max:jlong,key:JByteArray,
    namespace:JByteArray,epoch:jlong,maximum:jlong,pack:JObject,verify:JByteArray)->jbyteArray{
    let result=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        let bytes=|a:&JByteArray,lo:usize,hi:usize|->Result<Vec<u8>>{
            if !(lo..=hi).contains(&(env.get_array_length(a)? as usize)){return Err("E_LIMIT: Voice successor journal envelope".into())}
            Ok(env.convert_byte_array(a)?)
        };
        let full=bytes(&full,1,journal.request)?;let full_progress=bytes(&full_progress,1,journal.progress)?;
        let donor=bytes(&donor,1,journal.request)?;let donor_progress=bytes(&donor_progress,1,journal.progress)?;
        let key=Digest(bytes(&key,32,32)?.try_into().map_err(|_|"E_TYPE: enrolled key digest")?);
        let full_grant=Grant{root:String::from_utf8(bytes(&full_path,1,4096)?)?.into(),maximum:u64::try_from(full_max)?,verify:true};
        let donor_grant=Grant{root:String::from_utf8(bytes(&donor_path,1,4096)?)?.into(),maximum:u64::try_from(donor_max)?,verify:true};
        let namespace=String::from_utf8(bytes(&namespace,0,36)?)?;
        let plan=bytes(&verify,0,journal.plan())?;
        let action=if !plan.is_empty(){
            if !pack.is_null()||maximum!=0||namespace.is_empty(){return Err("E_PERMISSION: read-only successor regeneration".into())}
            Action::Verify{namespace,epoch:u64::try_from(epoch)?,plan}
        }else if pack.is_null(){
            if !namespace.is_empty()||epoch!=0||maximum!=0{return Err("E_PERMISSION: read-only successor inspection".into())}
            Action::Inspect
        }else{
            Action::Lower{namespace,epoch:u64::try_from(epoch)?,maximum:u64::try_from(maximum)?}
        };
        let memory=journal.available(learning_memory(admission.memory_limit()),&[full.len(),full_progress.len(),donor.len(),donor_progress.len(),
            match &action{Action::Verify{plan,..}=>plan.len(),_=>0}],0)?;
        let reply=run(&full,&full_progress,&full_grant,&donor,&donor_progress,&donor_grant,key,memory,journal,action,&mut |block|{
            if !pack.is_null(){let raw=env.auto_local(env.byte_array_from_slice(block)?);env.call_method(&pack,"write","([B)V",&[JValue::Object(&raw)])?;}
            Ok(())
        })?;
        JournalBudget::admit_reply(&mut env,reply.len())?;
        Ok(env.byte_array_from_slice(&reply)?.into_raw())
    }));
    match result{
        Ok(Ok(reply))=>reply,
        failed=>{
            let message=match failed{Ok(Err(e))=>e.to_string(),_=>"E_INTERNAL: Voice successor failed".into()};
            if !env.exception_check().unwrap_or(true){
                #[cfg(target_os="android")]
                crate::android::report_diagnostic(&mut env,&message);
                #[cfg(not(target_os="android"))]
                {let _=env.throw_new("java/io/IOException",message);}
            }
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_voiceSuccessorRecovery0(
    mut env:JNIEnv,_:JClass,full:JByteArray,full_progress:JByteArray,full_path:JByteArray,full_max:jlong,
    donor:JByteArray,donor_progress:JByteArray,donor_path:JByteArray,donor_max:jlong,key:JByteArray,
    target:JByteArray,target_max:jlong,job:JByteArray,namespace:JByteArray,revision:JByteArray,model:JByteArray,enrolled:JByteArray,portable:jni::sys::jboolean)->jbyteArray{
    let result=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        let bytes=|a:&JByteArray,lo:usize,hi:usize|->Result<Vec<u8>>{
            if !(lo..=hi).contains(&(env.get_array_length(a)? as usize)){return Err("E_LIMIT: exact Voice recovery envelope".into())}
            Ok(env.convert_byte_array(a)?)
        };
        let full=bytes(&full,1,journal.request)?;let full_progress=bytes(&full_progress,1,journal.progress)?;
        let donor=bytes(&donor,1,journal.request)?;let donor_progress=bytes(&donor_progress,1,journal.progress)?;
        let key=Digest(bytes(&key,32,32)?.try_into().map_err(|_|"E_TYPE: enrolled host key digest")?);
        let full_grant=Grant{root:String::from_utf8(bytes(&full_path,1,4096)?)?.into(),maximum:u64::try_from(full_max)?,verify:true};
        let donor_grant=Grant{root:String::from_utf8(bytes(&donor_path,1,4096)?)?.into(),maximum:u64::try_from(donor_max)?,verify:true};
        let action=Action::Recover{target:Grant{root:String::from_utf8(bytes(&target,1,4096)?)?.into(),maximum:u64::try_from(target_max)?,verify:false},
            job:String::from_utf8(bytes(&job,36,36)?)?,namespace:String::from_utf8(bytes(&namespace,36,36)?)?,
            revision:String::from_utf8(bytes(&revision,64,64)?)?,model:String::from_utf8(bytes(&model,64,64)?)?,
            enrolled:Digest(bytes(&enrolled,32,32)?.try_into().map_err(|_|"E_TYPE: current host key digest")?),portable:portable!=0};
        let memory=journal.available(learning_memory(admission.memory_limit()),&[full.len(),full_progress.len(),donor.len(),donor_progress.len()],0)?;
        let reply=run(&full,&full_progress,&full_grant,&donor,&donor_progress,&donor_grant,key,memory,journal,action,&mut |_|Ok(()))?;
        JournalBudget::admit_reply(&mut env,reply.len())?;
        Ok(env.byte_array_from_slice(&reply)?.into_raw())
    }));
    match result{
        Ok(Ok(reply))=>reply,
        failed=>{
            let message=match failed{Ok(Err(e))=>e.to_string(),_=>"E_INTERNAL: composite Voice recovery failed".into()};
            if !env.exception_check().unwrap_or(true){
                #[cfg(target_os="android")]
                crate::android::report_diagnostic(&mut env,&message);
                #[cfg(not(target_os="android"))]
                {let _=env.throw_new("java/io/IOException",message);}
            }
            std::ptr::null_mut()
        }
    }
}
