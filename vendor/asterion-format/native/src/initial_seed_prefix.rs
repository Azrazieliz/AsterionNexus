//! Private direct large-model initialization is a signed, resumable
//! preparation, not a learned generation or an optimizer step. Existing
//! numerical artifacts, ordinary signed parents and older graph editions
//! retain their established acquisition path.
use super::*;
use crate::native_session::{acquisition_storage::Storage,learning_cycle::Work};
pub(super) const SCHEMA:&str="asterion.initial-native-seed-prefix/1";
pub(super) fn selected(request:&Value)->bool{
    let source=&request["proposal"]["architecture"]["source"];
    let spec=&source["ownedArchitecture"];
    request["schema"]==storage::DOMAIN&&source["purpose"]=="initial-owned-acquisition"&&
        source.get("nativeEvolution").is_none()&&
        (request["profile"]=="E09"&&matches!(source["creatorProfile"]["id"].as_str(),Some("nexus.creator.native-specialist-foundation.v9"|"nexus.creator.native-studio-construction.v10"))||
        request["profile"]=="E07"&&((spec["width"]==1536&&spec["depth"]==40)||(spec["width"]==2048&&spec["depth"]==44))&&spec["context_width"]==1024||
         request["profile"]=="E06"&&matches!(source["voiceCapacityEdition"].as_str(),Some("nexus.voice.orchestral48k.v1"|"nexus.voice.orchestral48k.v2"))||
         request["profile"]=="E08"&&source["recognitionCapacityTier"]=="studio")
}
fn roster(checked:&owned_graph::Checked)->Result<BTreeSet<String>>{
    let names=checked.recipe["trainable"].as_array().ok_or("E_MODEL: seed roster")?.iter()
        .map(|v|v.as_str().map(str::to_owned).ok_or("E_MODEL: seed parameter identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    let bank=checked.parameters.as_object().ok_or("E_MODEL: actual seed declarations")?;
    if names.is_empty()||names.len()!=bank.len()||bank.iter().any(|(name,desc)|!names.contains(name)||desc["trainable"]!=true||
        desc.get("chunks").is_some()||!desc["initializer"].is_object()){
        return Err("E_INTEGRITY: only independently initialized complete fresh parameter banks use seed preparation".into());
    }
    Ok(names)
}
fn pin(request:&Value,checked:&owned_graph::Checked,revision:&str,signer:&str,b:&mut Budget<'_>)->Result<Value>{
    Ok(json!({"job":request["job"],"profile":request["profile"],"requestSha256":revision,"signerSha256":signer,
        "programSha256":operative::digest_metered("native-acquisition-program",&checked.program,&mut |n|b.charge(n,0))?,
        "recipeSha256":operative::digest_metered("native-acquisition-recipe",&checked.recipe,&mut |n|b.charge(n,0))?}))
}
fn validate(prior:&Value,checked:&owned_graph::Checked,identity:&Value,names:&BTreeSet<String>)->Result<()>{
    let rows=prior["seed"]["parameters"].as_object().ok_or("E_INTEGRITY: signed seed prefix rows")?;
    if prior["schema"]!=SCHEMA||prior["identity"]!=*identity||prior["initialized"]!=rows.len()||
        prior["total"]!=names.len()||prior["complete"]!=(rows.len()==names.len())||
        prior["optimizerStep"]!=0||prior["acquisitionPerformed"]!=false||
        rows.len()>names.len()||names.iter().take(rows.len()).any(|name|!rows.contains_key(name)){
        return Err("E_INTEGRITY: exact signed fresh initializer prefix".into());
    }
    for(name,row)in rows{
        if !names.contains(name)||row["step"]!=0||row["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]})||
            ["tensor","first","second"].iter().any(|key|row[*key]["shape"]!=checked.parameters[name]["shape"]||
                row[*key]["nativeSpans"].as_array().is_none_or(Vec::is_empty)||
                row[*key]["sha256"].as_str().is_none_or(|v|v.parse::<Digest>().map_or(true,|d|d==Digest::default())))||
            row["tensor"]["dtype"]!="f32le"||row["first"]["dtype"]!="f64le"||row["first"]!=row["second"]{
            return Err("E_INTEGRITY: exact untrained seed row and zero moment identity".into());
        }
    }
    Ok(())
}
pub(super) enum Preparation{Pending(Value),Ready(Value,Value)}
pub(super) fn prepare(work:&Work,request:&Value,checked:&owned_graph::Checked,revision:&str,signer:&str,prior:Option<&Value>,
    b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Preparation>{
    let names=roster(checked)?;let identity=pin(request,checked,revision,signer,b)?;
    if let Some(prior)=prior{validate(prior,checked,&identity,&names)?;
        if prior["complete"]==true{
            // The real optimizer window reopens and authenticates all
            // stored numerical rows. Origin hashes come from the earlier
            // signed initialization receipt, not caller-proposed weights.
            let origins=prior["seed"]["parameters"].as_object().unwrap().iter().map(|(name,row)|(name.clone(),row["tensor"]["sha256"].clone())).collect::<serde_json::Map<_,_>>();
            return Ok(Preparation::Ready(prior["seed"].clone(),Value::Object(origins)));
        }
    }
    let mut next=prior.map(|p|p["seed"].clone()).unwrap_or_else(||json!({"parameters":{}}));
    let cursor=next["parameters"].as_object().unwrap().len();
    let store=Storage::open(&work.root,work.storage,Some(&next),b)?;
    let metadata=b.limits.memory_bytes/8;store.admit_metadata(metadata)?;
    let reads=b.nested_read_meter(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);store.grant(reads.clone(),work.storage)?;
    let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(metadata)/2,b.limits.work.saturating_sub(b.work));
    // Stream distinct parameters in substantial, independently recoverable
    // prefixes. Size follows both the actual storage and working grants;
    // a large individual tensor is never cut or resized.
    let target=(work.storage/32).max(b.limits.memory_bytes/2).min(b.limits.work.saturating_sub(b.work)/16);
    let mut selected=0u64;let mut rows=serde_json::Map::new();
    let result=(||->Result<()>{
        for name in names.iter().skip(cursor){
            let desc=&checked.parameters[name];
            let elements=crate::owned_inference::extent(&crate::owned_inference::integers(&desc["shape"])?)? as u64;
            let size=elements.checked_mul(20).ok_or("E_LIMIT: streamed seed parameter extent")?;
            let next=selected.checked_add(size).ok_or("E_LIMIT: private seed prefix extent")?;
            if !rows.is_empty()&&next>target{break;}
            let row=numeric.with_live_scope(|n|owned_training::initialize_record(name,desc,&checked.recipe["seed"],&store,n,cancel))?;
            rows.insert(name.clone(),row);selected=next;
        }
        store.persist_seed(&json!({"parameters":rows}),&mut numeric,cancel)?;
        Ok(())
    })();
    b.record_observed(numeric.work,reads.used(),true)?;result?;
    if rows.is_empty(){return Err("E_RESOURCE_EXHAUSTED: fresh native seed prefix".into());}
    for(name,row)in rows{next["parameters"][name]=row;}
    let initialized=next["parameters"].as_object().unwrap().len();
    let receipt=json!({"schema":SCHEMA,"identity":identity,"initialized":initialized,"total":names.len(),
        "complete":initialized==names.len(),"optimizerStep":0,"acquisitionPerformed":false,
        "seed":next,"bytesWritten":store.written()});
    validate(&receipt,checked,&identity,&names)?;
    Ok(Preparation::Pending(receipt))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn only_ordered_untrained_fresh_rows_can_continue()->Result<()>{
        let desc=json!({"shape":[1],"initializer":{"kind":"constant","value":0},"trainable":true});
        let checked=owned_graph::Checked{graphs:std::collections::BTreeMap::new(),
            program:Value::Null,recipe:json!({"trainable":["a","b"]}),
            parameters:json!({"a":desc,"b":desc})};
        let identity=json!({"job":"j"});let names=roster(&checked)?;
        let slot=|dtype:&str|json!({"dtype":dtype,"shape":[1],"sha256":"a".repeat(64),"nativeSpans":[{}]});
        let row=json!({"step":0,"acquisition":{"updates":0,"evidence":[],"objectives":[]},
            "tensor":slot("f32le"),"first":slot("f64le"),"second":slot("f64le")});
        let mut receipt=json!({"schema":SCHEMA,"identity":identity,"initialized":1,"total":2,
            "complete":false,"optimizerStep":0,"acquisitionPerformed":false,"seed":{"parameters":{"a":row}}});
        validate(&receipt,&checked,&identity,&names)?;
        receipt["seed"]["parameters"]["a"]["step"]=json!(1);
        assert!(validate(&receipt,&checked,&identity,&names).is_err());
        receipt["seed"]["parameters"]=json!({"b":row});
        assert!(validate(&receipt,&checked,&identity,&names).is_err());
        receipt["seed"]["parameters"]=json!({"a":row,"b":row});receipt["initialized"]=json!(2);receipt["complete"]=json!(true);
        validate(&receipt,&checked,&identity,&names)?;
        Ok(())
    }
}
