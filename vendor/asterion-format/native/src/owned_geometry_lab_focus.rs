//! E03-only source-bound observed development defect -> exact existing
//! geometry mechanism consumers. No held-out target, invented diagnosis,
//! parameter growth or global training scope is introduced.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(super) const ACTIVE_ONLY:&str="geometry-retained-bank-active-role-only/1";
pub(super) fn active_only(request:&Value)->Result<bool>{
    let Some(policy)=request["architectureObjective"]["goals"].get("geometryFocusedCourse")else{return Ok(false);};
    if policy!=ACTIVE_ONLY||validate(request)?.is_none(){
        return Err("E_PERMISSION: active-role-only Geometry course requires exact retained defect authority".into());
    }
    Ok(true)
}
/// The only supported reduced local source course retains its exact
/// independent reference-correspondence comparison bank in addition to
/// the actual diagnosed teacher families. No omitted corpus is declared.
pub(super) fn bind_sources(request:&Value,configuration:&Value,actual:Option<&BTreeSet<String>>)->Result<()> {
    let Some(subset)=request["architectureObjective"]["goals"].get("geometryFocusedSourceRoles")else{return Ok(());};
    if !active_only(request)?{return Err("E_PERMISSION: reduced Geometry source population requires active-only retained course".into());}
    let focus=validate(request)?.ok_or("E_PERMISSION: exact measured Geometry correction")?;
    let teachers=match focus["localDefect"]["family"].as_str(){
        Some("geometry-reconstruction")=>BTreeSet::from(["geometry".to_owned(),"reference-reconstruction".to_owned()]),
        Some("surface-construction")=>BTreeSet::from(["native-conditioning".to_owned(),"native-surface".to_owned(),"solid-depth-construction".to_owned()]),
        _=>return Err("E_MODEL: reduced Geometry role family".into()),
    };
    if actual.is_some_and(|roles|roles!=&teachers){return Err("E_INTEGRITY: reduced source roles disagree with actual selected parameter consumers".into());}
    let mut admitted=teachers;admitted.insert("reference-correspondence".to_owned());
    let configured=configuration["corpora"].as_object().ok_or("E_PERMISSION: actual admitted Geometry role sources")?;
    let evidence=request["evidence"].as_array().ok_or("E_EVIDENCE: exact initial Geometry source rows")?;
    let mut observed=BTreeSet::new();
    for row in evidence{
        if row["ordinal"]!=0||!observed.insert(operative::field(row,"corpus")?.to_owned()){
            return Err("E_EVIDENCE: exact distinct initial reduced Geometry role observations".into());
        }
    }
    if subset!=&json!(admitted)||configured.keys().cloned().collect::<BTreeSet<_>>()!=admitted||observed!=admitted{
        return Err("E_INTEGRITY: exact reduced Geometry source and comparison population".into());
    }
    Ok(())
}
/// The proposal retains every original signed graph/objective and a positive
/// admission weight. Only the authenticated execution recipe omits the
/// frozen roles. Full bootstrap and historical focus jobs are unchanged.
pub(super) fn reduce(proposal:&mut Value,course:&mut Value,roles:&BTreeSet<String>,observed:Option<&serde_json::Map<String,Value>>,b:&mut Budget<'_>)->Result<()> {
    let stages=proposal["acquisition"]["stages"].as_array_mut().ok_or("E_MODEL: exact focused Geometry stages")?;
    let mut total=0u64;let mut frozen=0u64;let mut old_total=0u64;
    for stage in stages{
        b.branch()?;let role=operative::field(stage,"entry")?.to_owned();
        let n=stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: actual focused Geometry weight")?;
        old_total=old_total.checked_add(n).ok_or("E_LIMIT: original focused course allocation")?;
        if roles.contains(&role){
            // Exact newly observed role population, not the largest bank's
            // size. Each original is visited once per selected teacher.
            let weight=if let Some(banks)=observed{banks.get(&role).and_then(|v|v["count"].as_u64()).filter(|n|*n>0)
                .ok_or("E_EVIDENCE: exact admitted focused Geometry role population")?}else{n};
            stage["weight"]=json!(weight);course["roleVisits"][&role]=json!(weight);
            total=total.checked_add(weight).ok_or("E_LIMIT: selected Geometry visits")?;
        }else{frozen=frozen.checked_add(n).ok_or("E_LIMIT: dormant Geometry visits")?;}
    }
    let previous=course["scheduledSteps"].as_u64().ok_or("E_MODEL: original sparse course visits")?;
    let original=course["originalSteps"].as_u64().ok_or("E_MODEL: authorized ordinary course visits")?;
    if total==0||frozen==0||old_total!=previous||total.checked_add(frozen).is_none_or(|n|n>original){
        return Err("E_INTEGRITY: actual selected and dormant prior role visits".into());}
    if observed.is_some(){course["populationPolicy"]=json!("exact-active-original-population/1");}
    proposal["acquisition"]["steps"]=json!(total);
    if let Some(old)=proposal["acquisition"]["checkpoint_every"].as_u64(){proposal["acquisition"]["checkpoint_every"]=json!(old.min(total));}
    course["scheduledSteps"]=json!(total);course["omittedRedundantVisits"]=json!(original-total);
    course["frozenAdmissionOnlyVisits"]=json!(frozen);
    course["executionPolicy"]=json!(ACTIVE_ONLY);
    Ok(())
}
pub(super) fn retained_recipe(recipe:&mut Value,roles:&BTreeSet<String>,course:&Value,observed:Option<&Value>,b:&mut Budget<'_>)->Result<()> {
    if course["executionPolicy"]!=ACTIVE_ONLY||roles.contains("surface-flow")||roles.contains("surface-codec"){
        // The omitted-stage path is currently established for measured
        // geometry/surface defects, not texture latent re-teaching. Flow
        // needs a separate verified frozen-codec dependency contract.
        return Err("E_INTEGRITY: exact supported Geometry focused execution policy".into());
    }
    let mut total=0u64;let mut frozen=0u64;let mut actual=BTreeSet::new();
    let stages=recipe["stages"].as_array_mut().ok_or("E_MODEL: actual admitted focused Geometry stages")?;
    for stage in stages.iter(){
        b.branch()?;let role=operative::field(stage,"graph")?;
        let n=stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: actual admitted Geometry visits")?;
        if course["roleVisits"][role]!=json!(n){return Err("E_INTEGRITY: exact retained focused role visits".into());}
        if roles.contains(role){
            if let Some(bank)=observed{
                if course["populationPolicy"]!="exact-active-original-population/1"||bank[role]["count"]!=json!(n){return Err("E_INTEGRITY: active Geometry population changed after exact admission".into());}
            }
            if !actual.insert(role.to_owned()){return Err("E_INTEGRITY: duplicate active Geometry role".into());}
            total=total.checked_add(n).ok_or("E_LIMIT: active Geometry visits")?;
        }else{frozen=frozen.checked_add(n).ok_or("E_LIMIT: dormant Geometry visits")?;}
    }
    if &actual!=roles||course["scheduledSteps"]!=json!(total)||course["frozenAdmissionOnlyVisits"]!=json!(frozen)||
        total==0||frozen==0{return Err("E_INTEGRITY: retained Geometry execution course differs from actual admission".into());}
    stages.retain(|row|row["graph"].as_str().is_some_and(|role|roles.contains(role)));
    recipe["retainedBankPolicy"]=json!(ACTIVE_ONLY);
    Ok(())
}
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
    #[test]fn only_active_role_steps_execute_but_signed_full_stage_roster_survives()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let roles=BTreeSet::from(["geometry".to_owned(),"reference-reconstruction".to_owned()]);
        let original=json!([{"entry":"geometry","weight":8},{"entry":"reference-reconstruction","weight":8},
            {"entry":"surface-codec","weight":1}]);
        let mut proposal=json!({"acquisition":{"stages":original,"steps":17}});
        let mut course=json!({"originalSteps":24,"scheduledSteps":17,"roleVisits":{"geometry":8,"reference-reconstruction":8,"surface-codec":1}});
        reduce(&mut proposal,&mut course,&roles,None,&mut b)?;
        assert_eq!(proposal["acquisition"]["stages"],original);
        assert_eq!(proposal["acquisition"]["steps"],16);
        let mut recipe=json!({"steps":16,"stages":[{"graph":"geometry","weight":8},{"graph":"reference-reconstruction","weight":8},{"graph":"surface-codec","weight":1}]});
        retained_recipe(&mut recipe,&roles,&course,None,&mut b)?;
        assert_eq!(recipe["stages"].as_array().unwrap().len(),2);
        assert_eq!(recipe["retainedBankPolicy"],ACTIVE_ONLY);
        let mut forged=course.clone();forged["frozenAdmissionOnlyVisits"]=json!(2);
        assert!(retained_recipe(&mut recipe,&roles,&forged,None,&mut b).is_err());
        Ok(())
    }
    #[test]fn reduced_source_grant_keeps_actual_comparison_and_exact_teachers()->Result<()>{
        let mut r=request();r["architectureObjective"]["goals"]=json!({"geometryFocusedCourse":ACTIVE_ONLY,
            "geometryFocusedSourceRoles":["native-conditioning","native-surface","reference-correspondence","solid-depth-construction"]});
        let names=["native-conditioning","native-surface","reference-correspondence","solid-depth-construction"];
        r["evidence"]=json!(names.iter().map(|corpus|json!({"corpus":corpus,"ordinal":0})).collect::<Vec<_>>());
        let mut configuration=json!({"corpora":names.iter().map(|v|(v.to_string(),json!({}))).collect::<serde_json::Map<_,_>>()});
        let teaching=BTreeSet::from(["native-conditioning".to_owned(),"native-surface".to_owned(),"solid-depth-construction".to_owned()]);
        bind_sources(&r,&configuration,Some(&teaching))?;
        configuration["corpora"].as_object_mut().unwrap().remove("reference-correspondence");
        assert!(bind_sources(&r,&configuration,Some(&teaching)).is_err());
        Ok(())
    }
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
