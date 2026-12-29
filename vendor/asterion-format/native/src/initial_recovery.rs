//! Fresh learning origins reconstructed from a separately authenticated
//! embedded-recovery receipt. This is not a historical completed checkpoint.
use super::*;
use crate::native_session::{acquisition_storage,learning_cycle::Work};

const SCHEMA:&str="asterion.native-recovery-base/1";

pub(super) fn same_representation(before:&Value,after:&Value)->bool{
    !before.is_null()&&["profile","programs","boundaries","parameters"].iter().all(|key|before[*key]==after[*key])&&
        ["ownedArchitecture","parameterNames","nativeEvolution"].iter().all(|key|before["source"][*key]==after["source"][*key])&&
        architecture_growth::same_profile_contracts(&before["source"],&after["source"])&&
        before["source"]["ownedAssets"]["tokenizer"]==after["source"]["ownedAssets"]["tokenizer"]
}

/// Both same-host refinement and verified portable re-enrollment preserve
/// historical parameter clocks. Fresh-optimizer recovery deliberately does
/// not contribute inherited numerical updates to the next curriculum.
pub(super) fn optimizer_origin(proof:&Value)->&Value{
    if proof["recoveryBase"]["schema"]==super::portable_recovery::BASE{&proof["recoveryBase"]}
    else{&proof["refinementBase"]}
}

fn pin(v:&Value,key:&str)->Result<()>{
    if operative::field(v,key)?.parse::<Digest>()?==Digest::default(){return Err("E_INTEGRITY: recovery origin pin".into())}Ok(())
}
fn zero_digest(size:u64,b:&mut Budget<'_>)->Result<String>{
    let zero=[0u8;65536];let mut left=size;let mut hash=Sha256::new();
    while left>0{let n=left.min(zero.len()as u64)as usize;b.charge(n as u64+1,0)?;hash.update(&zero[..n]);left-=n as u64;}
    Ok(format!("{:x}",hash.finalize()))
}

pub(super) fn check_base(base:&Value,request:&Value,signer:&Value)->Result<()>{
    if base["schema"]==super::portable_recovery::BASE{return super::portable_recovery::check_base(base,request,signer)}
    exact(base,&["schema","receiptSha256","signerSha256","sourceNamespace","sourceRevision","modelRevision",
        "sourceLineage","sourceEvidence","sourceParameterAcquisition","parameters","representationPreserved","optimizerHistoryPreserved","qualificationRequired"])?;
    if base["schema"]!=SCHEMA||base["signerSha256"]!=*signer||base["optimizerHistoryPreserved"]!=false||
        base["qualificationRequired"]!=true||!base["representationPreserved"].is_boolean(){return Err("E_INTEGRITY: recovery does not confer historical or qualification authority".into())}
    for key in ["receiptSha256","signerSha256","sourceRevision","modelRevision"]{pin(base,key)?;}
    operative::field(base,"sourceNamespace")?.parse::<NamespaceId>()?;
    lineage_roots(&base["sourceEvidence"])?;
    let rows=base["parameters"].as_object().ok_or("E_TYPE: recovered parameter origins")?;
    let catalog=request["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: recovered catalog")?;
    if rows.len()!=catalog.len()||rows.iter().any(|(name,row)|!catalog.contains_key(name)||
        !matches!(row["origin"].as_str(),Some("embedded-parameter"|"new-parameter"))||row["step"]!=0){
        return Err("E_INTEGRITY: complete explicit recovered parameter origins".into())
    }
    for row in rows.values(){exact(row,&["origin","step","tensorSha256"])?;pin(row,"tensorSha256")?;}
    Ok(())
}

pub(super) fn prepare(raw:&[u8],request:&Value,checked:&owned_graph::Checked,signer:&str,work:&Work,initial:bool,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let receipt=parse(raw,b)?;
    if matches!(receipt["recoveryClass"].as_str(),Some(super::portable_recovery::CLASS|super::portable_recovery::VOICE_COMPOSITE_CLASS)){
        return super::portable_recovery::prepare(&receipt,raw,request,checked,signer,work,initial,b)
    }
    if receipt["schema"]!="asterion.embedded-learning-recovery/1"||receipt["job"]!=request["job"]||
        receipt["profile"]!=request["profile"]||receipt["maximumStorageBytes"]!=request["authority"]["maximumStorageBytes"]||
        receipt["maximumStorageBytes"]!=work.storage||receipt["recoveryClass"]!="verified-embedded-weights-new-optimizer"||
        receipt["optimizerHistoryPreserved"]!=false||receipt["historicalParameterValuesPreserved"]!=true||
        receipt["accepted"]!=false||receipt["complete"]!=false||receipt["empiricallyQualified"]!=false{
        return Err("E_PERMISSION: separately verified embedded recovery for this new acquisition job required".into())
    }
    for key in ["sourceRevision","modelRevision"]{pin(&receipt,key)?;}
    operative::field(&receipt,"sourceNamespace")?.parse::<NamespaceId>()?;
    lineage_roots(&receipt["sourceEvidence"])?;
    if receipt["sourceLineage"].as_array().is_none_or(|v|v.is_empty())||!receipt["sourceParameterAcquisition"].is_object(){
        return Err("E_INTEGRITY: source acquisition provenance is missing".into())
    }
    let recovered=receipt["parameters"].as_object().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: recovered parameter bank")?;
    let catalog=checked.parameters.as_object().ok_or("E_MODEL: admitted new learning representation")?;
    if recovered.keys().any(|key|!catalog.contains_key(key)){return Err("E_INCOMPATIBLE: recovery cannot silently discard surviving components".into())}
    let mut baseline=json!({});let mut fresh=Vec::new();
    for (name,d) in catalog{
        b.branch()?;
        if let Some(row)=recovered.get(name){
            if row["step"]!=0||row["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]})||
                row["tensor"]["shape"]!=d["shape"]||row["tensor"]["dtype"]!="f32le"{
                return Err("E_INTEGRITY: recovered weights require their exact admitted parameter shape and a new learning clock".into())
            }
            let shape=crate::owned_inference::integers(&d["shape"])?;
            let bytes=(crate::owned_inference::extent(&shape)?as u64).checked_mul(8).ok_or("E_LIMIT: restored optimizer extent")?;
            let zero=zero_digest(bytes,b)?;
            for key in ["first","second"]{
                if row[key]["shape"]!=d["shape"]||row[key]["dtype"]!="f64le"||row[key]["bytes"]!=bytes||row[key]["sha256"]!=zero{
                    return Err("E_INTEGRITY: a fresh optimizer may not invent historical moments".into())
                }
            }
            pin(&row["tensor"],"sha256")?;
            baseline[name]=json!({"origin":"embedded-parameter","step":0,"tensorSha256":row["tensor"]["sha256"]});
        }else{
            let mut numeric=Numeric::new(b.limits.memory_bytes/2,b.limits.work-b.work);
            let hash=owned_training::initializer_digest(name,d,&checked.recipe["seed"],&mut numeric,b.cancellation())?;
            b.charge(numeric.work,0)?;
            baseline[name]=json!({"origin":"new-parameter","step":0,"tensorSha256":hash});fresh.push(name.clone());
        }
    }
    let representation=fresh.is_empty()&&same_representation(&receipt["proposal"]["architecture"],&request["proposal"]["architecture"]);
    let base=json!({"schema":SCHEMA,"receiptSha256":format!("{:x}",Sha256::digest(raw)),"signerSha256":signer,
        "sourceNamespace":receipt["sourceNamespace"],"sourceRevision":receipt["sourceRevision"],"modelRevision":receipt["modelRevision"],
        "sourceLineage":receipt["sourceLineage"],"sourceEvidence":receipt["sourceEvidence"],"sourceParameterAcquisition":receipt["sourceParameterAcquisition"],
        "parameters":baseline,"representationPreserved":representation,"optimizerHistoryPreserved":false,"qualificationRequired":true});
    check_base(&base,request,&json!(signer))?;
    if !initial{return Ok((Value::Null,base))}
    let mut warm=json!({"parameters":recovered});
    acquisition_storage::verify_retained_checkpoint(&work.root,&warm,b)?;
    if !fresh.is_empty(){
        let store=acquisition_storage::Storage::open(&work.root,work.storage,Some(&warm),b)?;
        store.admit_metadata(b.limits.memory_bytes/8)?;
        let reads=b.nested_read_meter((b.limits.read_bytes-b.read_bytes)/2);
        store.grant(reads.clone(),work.storage)?;
        let mut numeric=Numeric::new(b.limits.memory_bytes/2,b.limits.work-b.work);
        for name in fresh{
            let row=owned_training::initialize_record(&name,&catalog[&name],&checked.recipe["seed"],&store,&mut numeric,b.cancellation())?;
            if row["tensor"]["sha256"]!=base["parameters"][&name]["tensorSha256"]{return Err("E_INTEGRITY: new component initialization".into())}
            warm["parameters"][&name]=row;
        }
        store.persist_seed(&warm,&mut numeric,b.cancellation())?;
        b.charge(numeric.work,0)?;
        b.observed_precharged_reads(reads.used())?;
    }
    Ok((warm,base))
}
