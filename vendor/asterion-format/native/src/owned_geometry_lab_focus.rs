//! E03-only source-bound observed development defect -> exact existing
//! geometry mechanism consumers. No held-out target, invented diagnosis,
//! parameter growth or global training scope is introduced.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
fn hash(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()))}
pub(super) fn validate(request:&Value)->Result<Option<&Value>>{
    let Some(focus)=request.get("geometryLabFocus")else{return Ok(None);};
    let names=["schema","parentJob","parentRequest","developmentOriginalSha256","developmentObservationSha256","candidateSha256","candidateObservationSha256","developmentComparisonSha256","localDefect","developmentOnly","sealedUsedForTraining","independentQualityVerified"];
    if request["derivative"]!="E03"||request["mode"]!="original"||request.get("specialistCapacityGrowth").is_some()||
        focus.as_object().is_none_or(|m|m.len()!=names.len()||names.iter().any(|k|!m.contains_key(*k)))||
        focus["schema"]!="e03.source-bound-local-defect-focus/1"||focus["developmentOnly"]!=true||
        focus["sealedUsedForTraining"]!=false||focus["independentQualityVerified"]!=false||
        focus["parentJob"]!=request["incrementalParent"]["job"]||focus["parentRequest"]!=request["incrementalParent"]["requestDigest"]||
        focus["parentJob"].as_str().is_none_or(str::is_empty)||
        ["parentRequest","developmentOriginalSha256","developmentObservationSha256","candidateSha256","candidateObservationSha256","developmentComparisonSha256"].iter().any(|k|!hash(&focus[*k])){
        return Err("E_BINDING: exact E03 development-only local defect and incumbent acquisition identity".into());
    }
    let defect=&focus["localDefect"];let local=["node","mesh","primitive","defect","family","count","opportunities"];
    if defect.as_object().is_none_or(|m|m.len()!=local.len()||local.iter().any(|k|!m.contains_key(*k)))||
        ["node","mesh","primitive"].iter().any(|k|defect[*k].as_u64().is_none()){
        return Err("E_TYPE: actual measured geometry primitive defect".into());
    }
    let family=match defect["defect"].as_str(){
        Some("zero-area-face"|"unreferenced-vertex"|"nonmanifold-edge-incidence")=>"surface-construction",
        Some("unweighted-skinned-vertex"|"out-of-palette-weighted-joint")=>"geometry-reconstruction",
        _=>return Err("E_EVIDENCE: measured E03 defect has no exact known corrective mechanism".into()),
    };
    let count=defect["count"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: actual nonzero local defect count")?;
    if defect["family"]!=family||defect["opportunities"].as_u64().is_none_or(|v|v<count){return Err("E_EVIDENCE: exact measured local defect extent and mechanism family".into());}
    Ok(Some(focus))
}
pub(super) fn selection(proposal:&Value,focus:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let family=operative::field(&focus["localDefect"],"family")?;
    let anchor=super::domain_growth::anchors(proposal,Some(family),b)?;
    let roles=anchor["targets"].as_array().ok_or("E_MODEL: actual geometry teaching role targets")?.iter()
        .map(|r|operative::field(r,"graph").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
    let catalog=proposal["architecture"]["parameters"].as_object().ok_or("E_MODEL: exact learned parameter declarations")?;
    let graphs=proposal["architecture"]["programs"].as_object().ok_or("E_MODEL: exact learned geometry graph roster")?;
    let mut consumers=BTreeMap::<String,BTreeSet<&str>>::new();
    for(name,graph) in graphs{b.branch()?;for key in graph["parameters"].as_object().ok_or("E_MODEL: exact geometry graph parameters")?.keys(){
        b.branch()?;if catalog.get(key).is_some_and(|v|v["trainable"]==true){consumers.entry(key.clone()).or_default().insert(name);}
    }}
    let selected=consumers.into_iter().filter(|(_,names)|!names.is_empty()&&names.iter().all(|name|roles.contains(*name))).map(|(key,_)|key).collect::<BTreeSet<_>>();
    if selected.is_empty()||!selected.contains(operative::field(&anchor,"parameter")?){
        return Err("E_MODEL: actual diagnosed geometry family has no independently teachable retained parameters".into());
    }
    Ok((selected,roles))
}
pub(super) fn receipt(focus:&Value,selected:&BTreeSet<String>,roles:&BTreeSet<String>,course:&Value,b:&mut Budget<'_>)->Result<Value>{
    let digest=operative::digest_metered("e03-source-bound-local-defect-focus",focus,&mut |n|b.charge(n,0))?;
    Ok(json!({"schema":"asterion.e03-local-defect-focused-course/1","focusDigest":digest,"family":focus["localDefect"]["family"],
        "selectedExistingParameters":selected,"activeRoles":roles,"sparseCourse":course,"existingParametersOnly":true,
        "otherLearnedParametersFrozen":true,"developmentEvidenceOnly":true,"sealedTruthConsumed":false,
        "sourceMeasurementIndependentlyVerifiedByNative":false,"qualityVerified":false}))
}

#[cfg(test)]mod tests{
    use super::*;
    fn request()->Value{json!({"derivative":"E03","mode":"original","incrementalParent":{"job":"old","requestDigest":"a".repeat(64)},
      "geometryLabFocus":{"schema":"e03.source-bound-local-defect-focus/1","parentJob":"old","parentRequest":"a".repeat(64),
       "developmentOriginalSha256":"b".repeat(64),"developmentObservationSha256":"c".repeat(64),"candidateSha256":"d".repeat(64),
       "candidateObservationSha256":"e".repeat(64),"developmentComparisonSha256":"f".repeat(64),
       "localDefect":{"node":1,"mesh":2,"primitive":0,"defect":"zero-area-face","family":"surface-construction","count":2,"opportunities":12},
       "developmentOnly":true,"sealedUsedForTraining":false,"independentQualityVerified":false}})}
    #[test]fn source_bound_focus_rejects_sealed_mismatched_family_and_wrong_predecessor(){
        let mut r=request();assert!(validate(&r).unwrap().is_some());
        r["geometryLabFocus"]["sealedUsedForTraining"]=json!(true);assert!(validate(&r).is_err());
        r=request();r["geometryLabFocus"]["localDefect"]["family"]=json!("geometry-reconstruction");assert!(validate(&r).is_err());
        r=request();r["geometryLabFocus"]["parentRequest"]=json!("b".repeat(64));assert!(validate(&r).is_err());
        r=request();r["geometryLabFocus"]["localDefect"]["count"]=json!(13);assert!(validate(&r).is_err());
    }
    #[test]fn actual_geometry_family_consumers_preserve_other_shared_parameters(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let anchor="parameter/native_structure.blocks.0.ff.down.weight";let shared="parameter/shared";
        let local="parameter/surface-only";let other="parameter/geometry-only";
        let field=json!({"shape":[8,8],"trainable":true,"dtype":"f32le"});
        let graph=|private:bool|{let mut params=serde_json::Map::new();params.insert(anchor.into(),field.clone());params.insert(shared.into(),field.clone());
            if private{params.insert(local.into(),field.clone());}
            json!({"parameters":params,"nodes":[{"id":"value/00000000","op":"linear","inputs":["x",anchor],"shape":[1,4,8]},
                {"id":"value/00000001","op":"add","inputs":["x","value/00000000"],"shape":[1,4,8]}]})};
        let proposal=json!({"architecture":{"profile":"E03","parameters":{(anchor):field,(shared):field,(local):field,(other):field},
            "programs":{"native-conditioning":graph(false),"native-surface":graph(true),"solid-depth-construction":graph(false),
                "geometry":{"parameters":{(shared):field,(other):field},"nodes":[]}}},
            "acquisition":{"stages":[{"entry":"native-conditioning"},{"entry":"native-surface"},{"entry":"solid-depth-construction"},{"entry":"geometry"}]}});
        let r=request();let focus=validate(&r).unwrap().unwrap();
        let (actual,roles)=selection(&proposal,focus,&mut b).unwrap();
        assert_eq!(roles,["native-conditioning","native-surface","solid-depth-construction"].map(str::to_owned).into_iter().collect());
        assert_eq!(actual,[anchor,local].map(str::to_owned).into_iter().collect());
        assert!(!actual.contains(shared));assert!(!actual.contains(other));
    }
}
