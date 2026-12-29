//! Exact historical optimizer state re-enrolled beneath a new host signer.
//! An independently authenticated embedded edition pins the old bytes. The
//! original complete receipt stays historical; the next curriculum is fresh.
use super::*;
use crate::native_session::{acquisition_storage,learning_cycle::Work};

pub(super) const CLASS:&str="verified-embedded-weights-exact-optimizer";
pub(super) const VOICE_COMPOSITE_CLASS:&str="verified-composite-voice-exact-optimizer";
pub(super) const BASE:&str="asterion.native-portable-recovery-base/1";
pub(super) const REENROLLMENT:&str="asterion.historical-optimizer-reenrollment/1";

fn pin(v:&Value,key:&str)->Result<()>{
    let value=operative::field(v,key)?;let parsed:Digest=value.parse()?;
    if parsed==Digest::default()||parsed.to_string()!=value{return Err("E_INTEGRITY: canonical portable origin pin".into())}Ok(())
}
fn proposal(request:&Value)->Value{
    let mut proposal=request["proposal"].clone();
    let tokenizer=proposal["architecture"]["source"]["ownedAssets"]["tokenizer"].clone();
    proposal["architecture"]["source"]["ownedAssets"]=if tokenizer.is_null(){json!({})}else{json!({"tokenizer":tokenizer})};
    proposal
}

/// Reconstruct the historical model catalogue and lineage from the actual
/// pinned journal, without reopening original sample pages or granting their
/// former authority. A package's materialized weights provide a second exact
/// check of every master tensor and its acquired identity.
pub(super) fn authenticate(raw_request:&[u8],raw_progress:&[u8],origin:&Value,
    blueprint:Option<&Value>,profile:&str,historical_signer:&str,journal:JournalBudget,b:&mut Budget<'_>)->Result<Value>{
    if raw_request.is_empty()||raw_request.len()>journal.request||raw_progress.is_empty()||raw_progress.len()>journal.progress||
        origin["lineage"].as_array().is_none_or(|rows|rows.len()!=1){
        return Err("E_LIMIT: exact edition-anchored portable journal".into())
    }
    let anchor=&origin["lineage"][0];
    let request_sha=format!("{:x}",Sha256::digest(raw_request));
    let progress_sha=format!("{:x}",Sha256::digest(raw_progress));
    if anchor["schema"]!="asterion.initial-native-owned-lineage/1"||anchor["requestSha256"]!=request_sha||
        anchor["checkpointSha256"]!=progress_sha||anchor["signerSha256"]!=historical_signer{
        return Err("E_PERMISSION: imported journal or historical signer differs from the selected embedded edition".into())
    }
    for key in ["requestSha256","checkpointSha256","signerSha256","approvalBinding"]{pin(anchor,key)?;}
    pin(origin,"modelRevision")?;
    let source=parse(raw_request,b)?;let mut proof=parse(raw_progress,b)?;
    let maximum=source["authority"]["maximumStorageBytes"].as_u64().filter(|n|(4<<20..=9_007_199_254_740_991u64).contains(n))
        .ok_or("E_INTEGRITY: historical storage declaration")?;
    // This descriptor is used only for signed schema/catalogue admission.
    // It is never opened and conveys no filesystem capability or old grant.
    let historical=Grant{root:std::path::PathBuf::new(),maximum,verify:true};
    authorize(&source,Some(&historical),b)?;
    let saved=checkpoint(&mut proof,&source,&request_sha,historical_signer,Some(&historical))?;
    proof["checkpoint"]=saved;
    if source["profile"]!=profile||proof["complete"]!=true||source["job"]!=anchor["job"]{
        return Err("E_PERMISSION: the exact completed historical profile is required".into())
    }
    let checked=admit(&source,b)?;
    let mut held=0u64;
    for value in checked.graphs.values().chain([&checked.program,&checked.parameters,&checked.recipe]){
        held=held.checked_add(value_bytes(value,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: portable historical topology workspace")?;
    }
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: portable catalogue verification after topology")?;
    bootstrap_component_admission::admit_checked(&source,&proof,b,&checked.recipe)?;
    let mapping=source["proposal"]["architecture"]["source"]["parameterNames"].as_object().ok_or("E_MODEL: historical canonical slot map")?;
    let rows=proof["checkpoint"]["parameters"].as_object().ok_or("E_MODEL: historical optimizer bank")?;
    let embedded=origin["parameters"].as_object().ok_or("E_MODEL: embedded master catalogue")?;
    if mapping.len()!=rows.len()||rows.len()!=embedded.len(){return Err("E_INTEGRITY: portable master catalogue coverage".into())}
    let mut parameters=json!({});let mut history=json!({});
    for (wire,row) in rows{
        b.branch()?;let owned=mapping.get(wire).and_then(Value::as_str).ok_or("E_MODEL: historical owned parameter identity")?;
        let tensor=&row["tensor"];
        let descriptor=json!({"dtype":"f32le","shape":tensor["shape"],"sha256":tensor["sha256"],"bytes":tensor["bytes"]});
        if wire!=&format!("parameter/{owned}")||parameters.get(owned).is_some()||embedded.get(owned)!=Some(&descriptor)||
            row["acquisition"]!=origin["parameter_acquisition"][owned]||row["step"]!=row["acquisition"]["updates"]{
            return Err("E_INTEGRITY: historical master, clock or provenance differs from the embedded edition".into())
        }
        parameters[owned]=descriptor;history[owned]=row["acquisition"].clone();
    }
    let mut evidence=roots(&source["authority"]["originals"])?;evidence.extend(inherited_roots(&proof)?);
    let evidence=Value::Array(evidence.into_iter().map(|pin|json!(pin.to_string())).collect());
    let source_fields=&source["proposal"]["architecture"]["source"];
    let components=bootstrap_component_admission::required(profile)?;
    let mut lineage=json!({"schema":"asterion.initial-native-owned-lineage/1","job":source["job"],
        "requestSha256":request_sha,"checkpointSha256":progress_sha,"signerSha256":historical_signer,
        "approvalBinding":source_fields["approvalBinding"],"components":components,"stages":source_fields["acquisitionComponents"],
        "cursors":proof["checkpoint"]["cursors"],"movedParameters":proof["movedParameters"]});
    if let Some(change)=proof["refinementBase"].get("capacityMigration"){lineage["capacityMigration"]=change.clone();}
    if let Some(recovered)=proof.get("recoveryBase"){lineage["recoveryOrigin"]=recovered.clone();}
    if let Some(focus)=source["authority"].get("refinementFocus"){lineage["refinementFocus"]=focus.clone();}
    if lineage!=*anchor||evidence!=origin["evidence_roots"]{
        return Err("E_INTEGRITY: portable journal does not reconstruct the selected model lineage".into())
    }
    let manifest=json!({"schema":"asterion.initial-native-owned-model/1","version":1,"origin":"asterion-developed",
        "architecture":source_fields["ownedArchitecture"],"state":"trained_candidate","steps":proof["checkpoint"]["step"],
        "parameters":parameters,"parameter_acquisition":history,"lineage":[lineage],"evidence_roots":evidence,
        "acquisition_components":components,"acceptance":[]});
    let length=host::count_json(&manifest,journal.progress as u64,b.cancellation())?;b.charge(length as u64*3,0)?;
    let revision=format!("{:x}",Sha256::digest(host::encode_json(&manifest,length,b.cancellation())?));
    if origin["modelRevision"]!=revision{return Err("E_INTEGRITY: portable model revision differs from the embedded master catalogue".into())}
    let proposal=proposal(&source);
    if blueprint.is_some_and(|blueprint|blueprint["proposal"]!=proposal){
        return Err("E_INTEGRITY: historical request differs from the embedded learning blueprint".into())
    }
    Ok(json!({"proposal":proposal,"parameters":proof["checkpoint"]["parameters"],
        "optimizer":checked.program["policy"]["optimizer"],"historicalJob":source["job"],
        "historicalSteps":proof["checkpoint"]["step"],"requestSha256":request_sha,"checkpointSha256":progress_sha,
        "historicalSignerSha256":historical_signer,"approvalBinding":source_fields["approvalBinding"]}))
}

fn reenrollment(value:&Value,lineage:&Value,signer:&Value,job:&Value)->Result<()>{
    exact(value,&["schema","historicalSignerSha256","enrolledSignerSha256","requestSha256","checkpointSha256",
        "historicalJob","historicalSteps","approvalBinding","approvalScopeAvailable","approvalScopeSha256",
        "historicalSourceAccessAuthorized","historicalCompletionCopied"])?;
    if value["schema"]!=REENROLLMENT||value["enrolledSignerSha256"]!=*signer||
        value["historicalJob"]==*job||value["historicalSteps"].as_u64().is_none_or(|n|n==0)||
        value["historicalSourceAccessAuthorized"]!=false||value["historicalCompletionCopied"]!=false||
        !value["approvalScopeAvailable"].is_boolean()||lineage.as_array().is_none_or(|rows|rows.len()!=1){
        return Err("E_PERMISSION: explicit historical-to-current optimizer re-enrollment required".into())
    }
    for key in ["historicalSignerSha256","enrolledSignerSha256","requestSha256","checkpointSha256","approvalBinding"]{pin(value,key)?;}
    operative::field(value,"historicalJob")?.parse::<NamespaceId>()?;
    let origin=&lineage[0];
    if origin["schema"]!="asterion.initial-native-owned-lineage/1"{
        return Err("E_INTEGRITY: unsupported portable historical lineage".into())
    }
    let visits=origin["cursors"].as_object().ok_or("E_INTEGRITY: historical stage cursors")?.values().try_fold(0u64,|sum,value|
        sum.checked_add(value.as_u64().ok_or("E_INTEGRITY: historical stage cursor")?).ok_or("E_LIMIT: historical stage visits"))?;
    if value["historicalSteps"]!=visits{return Err("E_INTEGRITY: historical completion clock differs from its stage cursors".into())}
    for (historical,source) in [("historicalSignerSha256","signerSha256"),("requestSha256","requestSha256"),
        ("checkpointSha256","checkpointSha256"),("approvalBinding","approvalBinding"),("historicalJob","job")]{
        if value[historical]!=origin[source]{return Err("E_INTEGRITY: re-enrollment does not belong to the authenticated embedded lineage".into())}
    }
    if value["approvalScopeAvailable"]==true{
        if value["approvalScopeSha256"]!=value["approvalBinding"]{return Err("E_INTEGRITY: historical approval scope pin".into())}
    }else if !value["approvalScopeSha256"].is_null(){return Err("E_INTEGRITY: unavailable historical approval cannot be reconstructed".into())}
    Ok(())
}

pub(super) fn check_base(base:&Value,request:&Value,signer:&Value)->Result<()>{
    exact(base,&["schema","receiptSha256","signerSha256","sourceNamespace","sourceRevision","modelRevision",
        "sourceLineage","sourceEvidence","sourceParameterAcquisition","parameters","representationPreserved",
        "optimizerHistoryPreserved","qualificationRequired","reenrollment","optimizer"])?;
    if base["schema"]!=BASE||base["signerSha256"]!=*signer||base["optimizerHistoryPreserved"]!=true||
        base["representationPreserved"]!=true||base["qualificationRequired"]!=true||base["optimizer"]["kind"]!="adamw"||
        ["beta1","beta2"].iter().any(|key|base["optimizer"][*key].as_f64().is_none_or(|value|!(0.0..1.0).contains(&value))){
        return Err("E_INTEGRITY: exact portable optimizer origin required".into())
    }
    for key in ["receiptSha256","signerSha256","sourceRevision","modelRevision"]{pin(base,key)?;}
    operative::field(base,"sourceNamespace")?.parse::<NamespaceId>()?;lineage_roots(&base["sourceEvidence"])?;
    reenrollment(&base["reenrollment"],&base["sourceLineage"],signer,&request["job"])?;
    let catalog=request["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: portable successor catalogue")?;
    let rows=base["parameters"].as_object().ok_or("E_TYPE: portable parameter origins")?;
    let history=base["sourceParameterAcquisition"].as_object().ok_or("E_TYPE: portable acquired history")?;
    if rows.len()!=catalog.len()||history.len()!=rows.len(){return Err("E_INTEGRITY: portable parameter origin coverage".into())}
    let acoustic=base["sourceLineage"][0].get("voiceAcousticSuccessor");
    if let Some(lineage)=acoustic{
        let selected=lineage["replacedRows"].as_object().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: composite Voice selected parameter origins")?;
        if request["profile"]!="E06"||lineage["schema"]!="asterion.e06-acoustic-successor/1"||
            lineage["allOtherRows"]!="exact-full-incumbent"||lineage["mergedCheckpointCreated"]!=false||
            lineage["fullIndependentComparisonRequired"]!=true||lineage["qualityAccepted"]!=false||
            lineage["incumbent"]["requestSha256"]!=base["sourceLineage"][0]["requestSha256"]||
            lineage["incumbent"]["checkpointSha256"]!=base["sourceLineage"][0]["checkpointSha256"]||
            selected.iter().any(|(wire,pin)|rows.get(wire).is_none_or(|row|
                row["tensorSha256"]!=pin["tensor"]||row["firstSha256"]!=pin["first"]||row["secondSha256"]!=pin["second"]||row["step"]!=pin["updates"])){
            return Err("E_INTEGRITY: exact composite Voice optimizer row provenance".into());
        }
    }
    for (wire,row) in rows{
        exact(row,&["origin","step","acquisition","tensorSha256","firstSha256","secondSha256"])?;
        let owned=wire.strip_prefix("parameter/").ok_or("E_MODEL: portable canonical parameter")?;
        if !catalog.contains_key(wire)||row["origin"]!="portable-parameter"||row["step"].as_u64().is_none_or(|n|n==0)||
            row["acquisition"]["updates"]!=row["step"]||history.get(owned)!=Some(&row["acquisition"]){
            return Err("E_INTEGRITY: exact inherited optimizer clock and history".into())
        }
        for field in ["tensorSha256","firstSha256","secondSha256"]{pin(row,field)?;}
        lineage_roots(&row["acquisition"]["evidence"])?;lineage_roots(&row["acquisition"]["objectives"])?;
    }
    Ok(())
}

pub(super) fn prepare(receipt:&Value,raw:&[u8],request:&Value,checked:&owned_graph::Checked,signer:&str,
    work:&Work,initial:bool,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if receipt["schema"]!="asterion.embedded-learning-recovery/1"||!matches!(receipt["recoveryClass"].as_str(),Some(CLASS|VOICE_COMPOSITE_CLASS))||
        receipt["job"]!=request["job"]||receipt["profile"]!=request["profile"]||
        receipt["maximumStorageBytes"]!=request["authority"]["maximumStorageBytes"]||receipt["maximumStorageBytes"]!=work.storage||
        receipt["optimizerHistoryPreserved"]!=true||receipt["historicalParameterValuesPreserved"]!=true||
        receipt["accepted"]!=false||receipt["complete"]!=false||receipt["empiricallyQualified"]!=false{
        return Err("E_PERMISSION: separately verified exact portable optimizer receipt required".into())
    }
    if (receipt["recoveryClass"]==VOICE_COMPOSITE_CLASS)!=receipt["sourceLineage"][0].get("voiceAcousticSuccessor").is_some(){
        return Err("E_INTEGRITY: exact dual-journal Voice recovery class required".into())
    }
    if !super::recovery::same_representation(&receipt["proposal"]["architecture"],&request["proposal"]["architecture"])||
        !refinement::same_moment_dynamics(&receipt["optimizer"],&checked.program["policy"]["optimizer"]){
        return Err("E_INCOMPATIBLE: portable optimizer continuity requires the exact computational representation and compatible moment dynamics".into())
    }
    let enrollment=&receipt["reenrollment"];
    if enrollment["approvalScopeAvailable"]==true{
        let approval=operative::field(receipt,"historicalApprovalUtf8")?;
        if approval.len()>REQUEST||format!("{:x}",Sha256::digest(approval.as_bytes()))!=operative::field(enrollment,"approvalBinding")?{
            return Err("E_INTEGRITY: portable historical approval scope bytes changed".into())
        }
    }else if !receipt["historicalApprovalUtf8"].is_null(){return Err("E_INTEGRITY: unbound historical approval scope".into())}
    let catalog=checked.parameters.as_object().ok_or("E_MODEL: portable admitted parameters")?;
    let rows=receipt["parameters"].as_object().ok_or("E_TYPE: portable restored parameters")?;
    if catalog.len()!=rows.len(){return Err("E_INTEGRITY: portable continuation cannot discard or invent components".into())}
    let mut baseline=json!({});
    for (wire,descriptor) in catalog{
        b.branch()?;let row=rows.get(wire).ok_or("E_INTEGRITY: missing portable parameter")?;
        let shape=crate::owned_inference::integers(&descriptor["shape"])?;
        let bytes=(crate::owned_inference::extent(&shape)?as u64).checked_mul(8).ok_or("E_LIMIT: portable moment extent")?;
        if row["tensor"]["shape"]!=descriptor["shape"]||row["tensor"]["dtype"]!="f32le"{
            return Err("E_INTEGRITY: portable master representation".into())
        }
        for slot in ["first","second"]{
            if row[slot]["shape"]!=descriptor["shape"]||row[slot]["dtype"]!="f64le"||row[slot]["bytes"]!=bytes{
                return Err("E_INTEGRITY: complete exact portable optimizer slots required".into())
            }
        }
        baseline[wire]=json!({"origin":"portable-parameter","step":row["step"],"acquisition":row["acquisition"],
            "tensorSha256":row["tensor"]["sha256"],"firstSha256":row["first"]["sha256"],"secondSha256":row["second"]["sha256"]});
    }
    let base=json!({"schema":BASE,"receiptSha256":format!("{:x}",Sha256::digest(raw)),"signerSha256":signer,
        "sourceNamespace":receipt["sourceNamespace"],"sourceRevision":receipt["sourceRevision"],"modelRevision":receipt["modelRevision"],
        "sourceLineage":receipt["sourceLineage"],"sourceEvidence":receipt["sourceEvidence"],"sourceParameterAcquisition":receipt["sourceParameterAcquisition"],
        "parameters":baseline,"representationPreserved":true,"optimizerHistoryPreserved":true,"qualificationRequired":true,
        "reenrollment":enrollment,"optimizer":receipt["optimizer"]});
    check_base(&base,request,&json!(signer))?;
    if !initial{return Ok((Value::Null,base))}
    let warm=json!({"parameters":rows});
    acquisition_storage::verify_retained_checkpoint(&work.root,&warm,b)?;
    Ok((warm,base))
}
