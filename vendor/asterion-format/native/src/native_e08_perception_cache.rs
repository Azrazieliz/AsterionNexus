//! E08 disposable exact source computations. Current resource/owned program
//! authority is admitted by the caller before entering this helper. Cache
//! bytes are checked by ProjectionCache's private process-only attestation;
//! a changed file, lost attestation, restart or resource grant is a miss.
use super::*;
use sha2::{Digest as _,Sha256};

struct HashWriter<'a>(&'a mut Sha256);
impl std::io::Write for HashWriter<'_>{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{self.0.update(bytes);Ok(bytes.len())}
    fn flush(&mut self)->std::io::Result<()>{Ok(())}
}
fn field(h:&mut Sha256,name:&str,value:&Value,b:&mut Budget<'_>)->Result<()>{
    let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    b.charge(extent.div_ceil(8)+name.len()as u64+1,0)?;
    h.update((name.len()as u64).to_le_bytes());h.update(name.as_bytes());
    // Terminate with a delimiter that JSON cannot emit outside escaped
    // strings. Hash typed values exactly, never coerce numbers or pixels.
    serde_json::to_writer(HashWriter(h),value)?;h.update([0]);Ok(())
}
fn identity(h:&mut Sha256,namespace:&str,revision:&str){
    // Process-only attestations mean a binary replacement cannot reuse the
    // preceding process's results. Distinct kernels have separate domains.
    h.update(b"asterion-e08-exact-perception-cache/1\0");
    h.update(namespace.as_bytes());h.update([0]);h.update(revision.as_bytes());h.update([0]);
}
pub(super) fn resource_key(namespace:&str,revision:&str,q:&Value,info:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    if !matches!(q["operation"].as_str(),Some("conditionImage"|"measureImageRegions"))||
        info["sha256"].as_str().is_none_or(|s|s.len()!=64||!s.bytes().all(|v|v.is_ascii_hexdigit())){
        return Ok(None);}
    let mut h=Sha256::new();identity(&mut h,namespace,revision);
    for name in ["sha256","size","mime"]{field(&mut h,name,&info[name],b)?;}
    let Some(fields)=q.as_object()else{return Ok(None);};
    for (name,value) in fields{
        // Already checked for the actual current task/lease. These transport
        // handles do not enter the mathematical decoder/region measurement.
        if matches!(name.as_str(),"namespace"|"revision"|"id"|"lease"|"lease_epoch"|"generation"|"selector"|"binding"){continue;}
        field(&mut h,name,value,b)?;
    }
    Ok(Some(format!("{:x}",h.finalize())))
}
pub(super) fn verify_original(buffer:&NativeBuffer,info:&Value,b:&mut Budget<'_>)->Result<()>{
    if Some(buffer.len())!=info["size"].as_u64(){return Err("E_INTEGRITY: current retained E08 original extent".into());}
    let actual=match buffer{
        NativeBuffer::Inline(bytes)=>{
            b.charge((bytes.len()as u64).div_ceil(16)+1,0)?;
            format!("{:x}",Sha256::digest(bytes))
        }
        NativeBuffer::Checkpoint(buffer)=>{buffer.verify(b)?;buffer.sha256().to_owned()}
    };
    if info["sha256"].as_str()!=Some(actual.as_str()){return Err("E_INTEGRITY: current retained E08 original hash".into());}
    Ok(())
}
pub(super) fn verify_imported_original(info:&Value,b:&mut Budget<'_>,
    mut read:impl FnMut(u64,u64,&mut Budget<'_>)->Result<Vec<u8>>)->Result<()>{
    let size=info["size"].as_u64().ok_or("E_INTEGRITY: exact imported E08 resource extent")?;
    let block=(1u64<<20).min(b.limits.memory_bytes/8).min(b.limits.output_bytes);
    if block==0{return Err("E_RESOURCE_EXHAUSTED: exact original verification buffer".into());}
    let mut h=Sha256::new();let mut offset=0;
    while offset<size{
        b.check()?;let end=offset.saturating_add(block).min(size);
        let bytes=read(offset,end,b)?;
        if bytes.len()as u64!=end-offset{return Err("E_INTEGRITY: current imported original span".into());}
        b.charge((end-offset).div_ceil(16)+1,0)?;h.update(bytes);offset=end;
    }
    let digest=format!("{:x}",h.finalize());
    if info["sha256"].as_str()!=Some(digest.as_str()){return Err("E_INTEGRITY: current imported original content hash".into());}
    Ok(())
}
pub(super) fn valid_resource(q:&Value,info:&Value,result:&Value)->bool{
    result["sourceSha256"]==info["sha256"]&&match q["operation"].as_str(){
        Some("conditionImage")=>result["pixels"].is_object()&&result["native"]["mime"]==info["mime"],
        Some("measureImageRegions")=>result["completeOriginalCoverage"]==true&&result["sourceExtent"]==q["sourceExtent"]&&result["regions"].is_array(),
        _=>false,
    }
}
/// K01 alternate-view geometry has no random seed or source-handle
/// dependence: it consumes the fully observed original-region landmark
/// descriptors and the exact signed K01 atlas. Transport handles can change
/// without changing this evidence, while any numeric cue does invalidate it.
pub(super) fn affine_key(owner:&str,owner_revision:&str,source:&PackageSnapshot,export:&neutral::identity::Export,
    observed:&Value,b:&mut Budget<'_>)->Result<String>{
    affine_operand_key(owner,owner_revision,&json!({"namespace":source.namespace(),"revision":source.revision(),
        "object":export.object.to_string(),"contract":export.contract.to_string(),"closure":export.closure.to_string()}),observed,b)
}
fn affine_operand_key(owner:&str,owner_revision:&str,pin:&Value,observed:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut h=Sha256::new();identity(&mut h,owner,owner_revision);
    field(&mut h,"domain",&json!("character-alternate-view"),b)?;
    field(&mut h,"characterPin",pin,b)?;
    field(&mut h,"exact-original-region",observed,b)?;
    Ok(format!("{:x}",h.finalize()))
}
pub(super) fn valid_affine(value:&Value,source:&PackageSnapshot,observed:&Value)->bool{
    value["state"]=="positive-geometric-witness"&&value["identityClaim"]==false&&value["calibrated"]==false&&
        value["canonicalWrite"]==false&&value["pin"]["namespace"]==source.namespace()&&
        value["pin"]["revision"]==source.revision()&&value["original"]==observed["sha256"]&&value["region"]==observed["region"]&&
        value["witness"]["state"]=="positive-geometric-witness"
}
/// K01 graph correspondence contains exact source-handle framed quantities
/// and its articulated search seed uses that same handle. Unlike affine
/// evidence, never rewrite or normalize this input across an import.
pub(super) fn character_graph_key(owner:&str,owner_revision:&str,source:&PackageSnapshot,operation:&str,
    q:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    if source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
        !source.reader.manifest().manifest.dependencies.is_empty()||
        q["inputs"]["observed"]["source"]["sha256"].as_str().is_none_or(|s|s.len()!=64){return Ok(None);}
    let Some(export)=source.reader.manifest().manifest.exports.get(operation)else{return Ok(None);};
    let Some(canonical)=source.reader.manifest().manifest.exports.get("character.graph-match")else{return Ok(None);};
    // Export alias may differ but must name the exact actual graph operation.
    if export.object!=canonical.object||export.contract!=canonical.contract||export.closure!=canonical.closure{return Ok(None);}
    Ok(Some(character_graph_operand_key(owner,owner_revision,&json!({"namespace":source.namespace(),"revision":source.revision(),
        "object":export.object.to_string(),"contract":export.contract.to_string(),"closure":export.closure.to_string()}),operation,q,b)?))
}
fn character_graph_operand_key(owner:&str,owner_revision:&str,pin:&Value,operation:&str,q:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut h=Sha256::new();identity(&mut h,owner,owner_revision);
    field(&mut h,"domain",&json!("complete-character-graph"),b)?;
    field(&mut h,"characterPin",pin,b)?;
    field(&mut h,"operation",&json!(operation),b)?;
    field(&mut h,"exact-inputs",&q["inputs"],b)?;
    field(&mut h,"exact-seed",&q["seed"],b)?;
    Ok(format!("{:x}",h.finalize()))
}
pub(super) fn valid_character_graph(result:&Value,revision:&str)->bool{
    let projection=&result["source"]["projection"];
    result["globalOptimumWithinTolerance"]==true&&result["identityEstablished"]==false&&
        result["receiverModified"]==false&&result["unexpandedStates"]==0&&
        result["resourceLimit"].is_null()&&result["continuation"].is_null()&&
        result["source"]["revision"]==revision&&result["assignments"].is_array()&&result["relations"].is_array()&&
        result["bestCost"].as_f64().is_some_and(|v|v.is_finite()&&v>=0.)&&
        (projection.is_null()||
            (projection["state"]=="heldout-projection"&&projection["independentlyEvaluated"]==true&&
                projection["fitExcludedFromProjectionScore"]==true&&projection["heldoutUsedForSelection"]==false&&
                projection["canonicalWrite"]==false))
}
/// Compact numerical result and proof of original actual successful
/// execution; do not retain the old live lease/consumption/production log.
pub(super) fn retain_character_graph(invocation:&Value,revision:&str)->Result<Option<Value>>{
    if invocation["validatedPure"]!=true||invocation["acquisitionGranted"]!=false||
        !valid_character_graph(&invocation["result"],revision)||
        invocation["receipt"]["fuel"].as_u64().is_none()||invocation["receipt"]["hostWork"].as_u64().is_none(){return Ok(None);}
    let digest=operative::digest("native-e08-retained-character-execution/1",&invocation["receipt"])?;
    Ok(Some(json!({"result":invocation["result"],"mechanism":invocation["mechanism"],
        "namespace":invocation["namespace"],"revision":invocation["revision"],"priorExecutionDigest":digest})))
}
pub(super) fn reopen_character_graph(value:Value,namespace:&str,revision:&str,mechanism:&str,work:u64)->Option<Value>{
    if value["namespace"]!=namespace||value["revision"]!=revision||value["mechanism"]!=mechanism||
        value["priorExecutionDigest"].as_str().is_none_or(|v|v.len()!=64)||
        !valid_character_graph(&value["result"],revision){return None;}
    Some(json!({"namespace":namespace,"revision":revision,"mechanism":mechanism,"validatedPure":true,"acquisitionGranted":false,
        "result":value["result"],"receipt":{"kind":"retained-exact-character-graph","executedNow":false,"fuel":0,"hostWork":work,
            "priorExecutionDigest":value["priorExecutionDigest"],"canonicalWrite":false},
        "dependencies":[],"productions":[]}))
}
pub(super) fn graph_key(snapshot:&PackageSnapshot,mechanism_id:&str,q:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    if q["kernel"]!="tensor.program"{return Ok(None);}
    let Some(mechanism)=snapshot.record("mechanisms",mechanism_id,b)?else{return Ok(None);};
    let program_id=operative::field(&mechanism["payload"],"program")?;
    if q["program"]!=program_id{return Ok(None);}
    let Some(program)=snapshot.record("objects",program_id,b)?else{return Ok(None);};
    if program["payload"]["entry"]!="perception"{return Ok(None);}
    Ok(Some(graph_operands_key(snapshot.namespace(),snapshot.revision(),mechanism_id,program_id,q,b)?))
}
fn graph_operands_key(namespace:&str,revision:&str,mechanism_id:&str,program_id:&str,q:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut h=Sha256::new();identity(&mut h,namespace,revision);
    field(&mut h,"mechanism",&Value::String(mechanism_id.to_owned()),b)?;
    field(&mut h,"program",&Value::String(program_id.to_owned()),b)?;
    field(&mut h,"kernel",&q["kernel"],b)?;
    field(&mut h,"exact-inputs",&q["inputs"],b)?;
    Ok(format!("{:x}",h.finalize()))
}
pub(super) fn valid_graph(value:&Value)->bool{
    let Some(outputs)=value["outputs"].as_object()else{return false;};
    if !["class_logits","mask_logits","boxes","landmarks","knownness","variance","features","relative_inverse_depth","depth_variance"]
        .iter().all(|name|outputs.get(*name).is_some_and(|v|v["shape"].is_array()&&v["values"].is_array())){return false;}
    // Only actual strict CPU-reference computations currently qualify.
    // Qualified accelerator output has a separate route/evaluation context
    // and is intentionally not replayed by this conservative first version.
    value["dispatch"]["paths"].as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(|row|
        row["path"].as_str().is_some_and(|path|path.contains("/cpu-reference/"))))
}
pub(super) fn graph_replay(mut value:Value,work:u64)->Value{
    let previous=value["dispatch"].take();
    let previous_work=value["work"].take();let previous_peak=value["peakBytes"].take();
    let original_scratch=value["inferenceScratch"].take();
    value["work"]=json!(work);value["peakBytes"]=Value::Null;
    value["dispatch"]=json!({"schema":"asterion.retained-exact-perception/1","executedNow":false,
        "priorActualDispatch":previous,"priorWork":previous_work,"priorPeakBytes":previous_peak,"priorInferenceScratch":original_scratch,
        "numericalOutputsPreserved":true,"canonicalWrite":false});
    value
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn imported_resource_replay_reauthenticates_every_current_byte(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let source=b"actual original bytes";
        let info=json!({"sha256":format!("{:x}",Sha256::digest(source)),"size":source.len()});
        verify_imported_original(&info,&mut b,|start,end,_|Ok(source[start as usize..end as usize].to_vec())).unwrap();
        assert!(verify_imported_original(&info,&mut b,|start,end,_|Ok(vec![0;(end-start)as usize])).is_err());
    }
    #[test]fn graph_keeps_source_handle_seed_and_revision_while_affine_tracks_numeric_landmarks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let pin=json!({"namespace":"K01","revision":"one","object":"graph","contract":"c","closure":"r"});
        let q=json!({"inputs":{"observed":{"source":{"sha256":"a".repeat(64),"object":"original-A"},"nodes":{}}},"seed":[1]});
        let key=character_graph_operand_key("E08","r",&pin,"graph",&q,&mut b).unwrap();
        let mut next=q.clone();next["inputs"]["observed"]["source"]["object"]=json!("original-B");
        assert_ne!(character_graph_operand_key("E08","r",&pin,"graph",&next,&mut b).unwrap(),key);
        let mut next_pin=pin.clone();next_pin["revision"]=json!("two");
        assert_ne!(character_graph_operand_key("E08","r",&next_pin,"graph",&q,&mut b).unwrap(),key);
        let obs=json!({"sha256":"a".repeat(64),"region":2,"landmarks":[{"x":0.2,"y":0.3}]});
        let affine=affine_operand_key("E08","r",&pin,&obs,&mut b).unwrap();
        let mut altered=obs.clone();altered["landmarks"][0]["x"]=json!(0.21);
        assert_ne!(affine_operand_key("E08","r",&pin,&altered,&mut b).unwrap(),affine);
        assert_ne!(affine_operand_key("E08","r",&next_pin,&obs,&mut b).unwrap(),affine);
    }
    #[test]fn complete_graph_replay_does_not_inherit_historical_lease_or_partial_projection(){
        let result=json!({"globalOptimumWithinTolerance":true,"identityEstablished":false,"receiverModified":false,
            "unexpandedStates":0,"resourceLimit":null,"continuation":null,"source":{"revision":"r","projection":null},
            "assignments":[],"relations":[],"bestCost":0.5});
        let invocation=json!({"validatedPure":true,"acquisitionGranted":false,"namespace":"K01","revision":"r",
            "mechanism":"graph","result":result,"receipt":{"fuel":10,"hostWork":20},"dependencies":[{"lease":"old"}]});
        let retained=retain_character_graph(&invocation,"r").unwrap().unwrap();
        assert!(retained.get("dependencies").is_none());
        let replay=reopen_character_graph(retained.clone(),"K01","r","graph",7).unwrap();
        assert_eq!(replay["result"],result);assert_eq!(replay["receipt"]["executedNow"],false);
        assert_eq!(replay["dependencies"],json!([]));assert!(reopen_character_graph(retained,"K01","r2","graph",7).is_none());
        let mut partial=invocation.clone();partial["result"]["source"]["projection"]=json!({"state":"partial-articulated-fit"});
        assert!(retain_character_graph(&partial,"r").unwrap().is_none());
    }
    #[test]fn resource_key_reuses_transport_but_never_changed_original_or_projection(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let info=json!({"sha256":"a".repeat(64),"size":42,"mime":"image/png"});
        let q=json!({"operation":"conditionImage","id":"old-task","lease":"old-lease","namespace":"owner","revision":"r",
            "conditioningExtent":[32,64],"maximumPixels":9999,"codec":"png"});
        let key=resource_key("e08","r",&q,&info,&mut b).unwrap().unwrap();
        let mut next=q.clone();next["id"]=json!("new-task");next["lease"]=json!("new-lease");
        assert_eq!(resource_key("e08","r",&next,&info,&mut b).unwrap().unwrap(),key);
        next["conditioningExtent"]=json!([64,64]);assert_ne!(resource_key("e08","r",&next,&info,&mut b).unwrap().unwrap(),key);
        let mut changed=info.clone();changed["sha256"]=json!("b".repeat(64));
        assert_ne!(resource_key("e08","r",&q,&changed,&mut b).unwrap().unwrap(),key);
        assert_ne!(resource_key("e08","r2",&q,&info,&mut b).unwrap().unwrap(),key);
    }
    #[test]fn changed_encoded_context_or_owned_producer_never_reuses_graph(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let q=json!({"kernel":"tensor.program","inputs":{"image":{"shape":[1,1],"values":[0.5]},
            "native":{"shape":[1,1],"values":[0.1]}}});
        let key=graph_operands_key("e08","r","m","p",&q,&mut b).unwrap();
        let mut next=q.clone();next["inputs"]["native"]["values"]=json!([0.2]);
        assert_ne!(graph_operands_key("e08","r","m","p",&next,&mut b).unwrap(),key);
        assert_ne!(graph_operands_key("e08","r2","m","p",&q,&mut b).unwrap(),key);
        assert_ne!(graph_operands_key("e08","r","m","p2",&q,&mut b).unwrap(),key);
    }
    #[test]fn replay_retains_actual_tensor_bits_without_claiming_new_execution(){
        let outputs=["class_logits","mask_logits","boxes","landmarks","knownness","variance","features","relative_inverse_depth","depth_variance"]
            .into_iter().map(|name|(name.to_owned(),json!({"shape":[1],"values":[0.15]}))).collect::<serde_json::Map<_,_>>();
        let mut value=json!({"outputs":outputs,"work":100,"peakBytes":30,"dispatch":{"paths":[{"path":"linear/forward/cpu-reference/float32/0"}]}});
        assert!(valid_graph(&value));
        let replay=graph_replay(value.clone(),7);
        assert_eq!(replay["outputs"],value["outputs"]);assert_eq!(replay["work"],7);
        assert_eq!(replay["dispatch"]["executedNow"],false);assert_eq!(replay["dispatch"]["priorWork"],100);
        value["dispatch"]["paths"][0]["path"]=json!("linear/forward/qnn-htp/float32/0");
        assert!(!valid_graph(&value));
    }
    #[test]fn exact_region_core_changes_do_not_reuse_measurements(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let info=json!({"sha256":"a".repeat(64),"size":42,"mime":"image/png"});
        let q=json!({"operation":"measureImageRegions","sourceExtent":[8,8],"cores":[[1,2]],"sourceSha256":info["sha256"]});
        let mut changed=q.clone();changed["cores"]=json!([[1,3]]);
        assert_ne!(resource_key("e08","r",&q,&info,&mut b).unwrap(),resource_key("e08","r",&changed,&info,&mut b).unwrap());
    }
}
