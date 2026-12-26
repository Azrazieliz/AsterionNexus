//! Revisit the actual original native tile where the codec's reconstruction
//! objective was difficult. This is teaching evidence, not independent quality.
use crate::Result;
use serde_json::{json,Value};

pub(crate) const POLICY:&str="asterion.artwork-localized-reconstruction-replay/1";
fn sha(v:&Value)->Option<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
pub(crate) fn observation(sample:&Value,stage:&Value,loss:f64,view:Option<&str>)->Option<Value>{
    if stage["graph"]!="codec"||sample["partition"]!="construction"||!loss.is_finite()||loss<0.0{return None}
    let view=view.filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))?;
    let source=sample["preparation"].as_array()?.iter().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["nativeWindowPreserved"]==true&&r["sourceObservation"]["artworkScale"]=="detail")?;
    let observed=&source["sourceObservation"];let selection=&observed["selection"];
    if selection["artworkResolvedSchedule"]!="role-scale-rotation/3"||selection["artworkVisitSchedule"]!="role-scale-rotation/1"||selection["artworkTextureRequired"]!=true||observed["textureConditioning"]["targetIsOriginal"]!=true{return None}
    let original=sha(&observed["sha256"])?;
    if !sample["evidence"].as_array()?.contains(&json!(original)){return None}
    let revision=sha(&sample["sourceRevision"])?;
    let mut result=json!({"schema":POLICY,"sourceSha256":original,"sourceRevision":revision,"operation":source["operation"].as_str()?,
        "visitSeed":selection["artworkVisitSeed"].as_u64()?,"detailEpoch":selection["artworkVisitEpoch"].as_u64()?,
        "selectedWindow":observed["selectedWindow"].as_u64()?,"preparedViewDigest":view,"reconstructionLoss":loss});
    if let Some(prior)=sample.get("artworkLocalizedReplay"){
        if prior["preparedViewDigest"]==view&&prior["sourceSha256"]==original&&prior["sourceRevision"]==revision&&
            prior["reconstructionLoss"].as_f64().is_some_and(|v|v.is_finite()&&v>=0.0){
            result["pairedPriorReconstructionLoss"]=prior["reconstructionLoss"].clone();
        }
    }
    Some(result)
}
/// Current construction authority and actual original media are checked by
/// the caller before resolution. No stale evidence, caller pixels or changed
/// preparation operation can replace the existing source teacher.
pub(crate) fn select(plan:&Value,source:&Value,revision:&str,operation:&str,selection:&Value,role:&str,ordinal:u64)->Result<Option<(u64,Value)>>{
    if plan.is_null()||role!="codec"||selection["artworkVisitSchedule"]!="role-scale-rotation/3"{return Ok(None)}
    if plan["schema"]!=POLICY||plan["sourceRevision"]!=revision{return Ok(None)}
    let Some(original)=sha(&source["sha256"])else{return Ok(None)};
    let Some(row)=plan["views"].get(original)else{return Ok(None)};
    if row["schema"]!=POLICY||row["sourceSha256"]!=original||row["sourceRevision"]!=revision||
        row["operation"]!=operation||row["visitSeed"]!=selection["artworkVisitSeed"]||sha(&row["preparedViewDigest"]).is_none()||
        row["reconstructionLoss"].as_f64().is_none_or(|v|!v.is_finite()||v<0.)||row["selectedWindow"].as_u64().is_none(){return Err("E_INTEGRITY: localized Artwork replay source".into())}
    let epoch=row["detailEpoch"].as_u64().and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(ordinal&1))
        .ok_or("E_LIMIT: exact localized Artwork replay epoch")?;
    Ok(Some((epoch,row.clone())))
}
pub(crate) fn verify(row:&Value,receipts:&[Value])->Result<()>{
    let observed=receipts.iter().find(|r|r["operation"]==row["operation"]&&r["sourceObservation"]["sha256"]==row["sourceSha256"]&&r["fields"]["media"]=="/media")
        .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: localized Artwork replay teacher")?;
    if observed["selectedWindow"]!=row["selectedWindow"]||observed["nativeWindowPreserved"]!=true||observed["artworkScale"]!="detail"||
        observed["selection"]["artworkVisitEpoch"]!=row["detailEpoch"]||observed["selection"]["artworkVisitSeed"]!=row["visitSeed"]{
        return Err("E_INTEGRITY: localized prior original window did not reopen".into());
    }Ok(())
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn source_bound_exact_local_replay(){
        let sha="a".repeat(64);let revision="b".repeat(64);let view="c".repeat(64);
        let source=json!({"sha256":sha,"nativeWindowPreserved":true,"artworkScale":"detail","selectedWindow":17,
            "textureConditioning":{"targetIsOriginal":true},"selection":{"artworkResolvedSchedule":"role-scale-rotation/3","artworkVisitSchedule":"role-scale-rotation/1",
            "artworkTextureRequired":true,"artworkVisitSeed":42,"artworkVisitEpoch":5}});
        let receipt=json!({"operation":"prepare","fields":{"media":"/media"},"sourceObservation":source});
        let sample=json!({"partition":"construction","sourceRevision":revision,"evidence":[sha],"preparation":[receipt]});
        let row=observation(&sample,&json!({"graph":"codec"}),0.7,Some(&view)).unwrap();
        let plan=json!({"schema":POLICY,"sourceRevision":revision,"views":{(sha.clone()):row}});
        let selection=json!({"artworkVisitSchedule":"role-scale-rotation/3","artworkVisitSeed":42});
        for ordinal in [0,1,123,456]{
            let (epoch,r)=select(&plan,&source,&revision,"prepare",&selection,"codec",ordinal).unwrap().unwrap();
            assert_eq!(epoch/2,5);assert_eq!((epoch^ordinal)&1,0);verify(&r,&[receipt.clone()]).unwrap();
        }
        assert!(select(&plan,&json!({"sha256":"d".repeat(64)}),&revision,"prepare",&selection,"codec",0).unwrap().is_none());
        assert!(select(&plan,&source,&revision,"other",&selection,"codec",0).is_err());
        assert!(select(&plan,&source,&revision,"prepare",&selection,"native-conditioning",0).unwrap().is_none());
        let mut paired=sample.clone();paired["artworkLocalizedReplay"]=row.clone();
        let same=observation(&paired,&json!({"graph":"codec"}),0.4,Some(&view)).unwrap();
        assert_eq!(same["pairedPriorReconstructionLoss"],0.7);
        assert!(observation(&paired,&json!({"graph":"codec"}),0.4,Some(&"d".repeat(64))).unwrap().get("pairedPriorReconstructionLoss").is_none());
        let mut wrong=receipt.clone();wrong["sourceObservation"]["selectedWindow"]=json!(18);
        assert!(verify(&row,&[wrong]).is_err());
        let mut test=sample.clone();test["partition"]=json!("sealed");assert!(observation(&test,&json!({"graph":"codec"}),0.7,Some(&view)).is_none());
    }
}

pub(crate) const FOCUS:&str="asterion.independent-packed-artwork-correction/1";
use std::collections::{BTreeMap,BTreeSet};
use crate::operative::{self,Budget};
fn packed_output(name:&str)->bool{name.starts_with("packed_texture_")}
/// A packed correction may compare only the same actual prepared endpoint,
/// not a full-route baseline with a reduced specialist route.
pub(crate) fn packed_observation(sample:&Value,stage:&Value,graph:&Value,loss:f64,full_view:Option<&str>,local_view:&str)->Option<Value>{
    let mut row=observation(sample,stage,loss,full_view)?;
    row.as_object_mut()?.remove("pairedPriorReconstructionLoss");
    row["objectiveOutput"]=json!("packed_texture_reconstruction");
    row["localObjectiveDigest"]=json!(local_view);
    let route=graph["nodes"].as_array()?.iter().filter_map(|row|row["attrs"]["optionalSpecialist"].as_str()).collect::<BTreeSet<_>>();
    row["codecRoute"]=json!(route);
    if let Some(prior)=sample.get("artworkLocalizedReplay"){
        if prior["objectiveOutput"]==row["objectiveOutput"]&&prior["localObjectiveDigest"]==local_view&&prior["codecRoute"]==row["codecRoute"]&&
            prior["sourceSha256"]==row["sourceSha256"]&&prior["sourceRevision"]==row["sourceRevision"]&&
            prior["reconstructionLoss"].as_f64().is_some_and(|v|v.is_finite()&&v>=0.0){
            row["pairedPriorReconstructionLoss"]=prior["reconstructionLoss"].clone();
        }
    }
    Some(row)
}
pub(crate) fn focused(configuration:&Value)->bool{configuration["artworkLocalizedReplay"]["focus"]==FOCUS}
fn edges<'a>(graph:&'a Value,roots:impl IntoIterator<Item=&'a str>,b:&mut Budget<'_>)->Result<BTreeSet<&'a str>>{
    let mut reached=roots.into_iter().collect::<BTreeSet<_>>();
    for row in graph["nodes"].as_array().ok_or("E_MODEL: packed Artwork graph nodes")?.iter().rev(){
        b.branch()?;let id=operative::field(row,"id")?;
        if reached.contains(id){for input in row["inputs"].as_array().ok_or("E_MODEL: actual packed edge inputs")?{
            reached.insert(input.as_str().ok_or("E_MODEL: actual packed edge identity")?);
        }}
    }Ok(reached)
}
fn keys(graph:&Value,ancestors:&BTreeSet<&str>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let mut selected=BTreeSet::new();
    for(local,row)in graph["parameters"].as_object().ok_or("E_MODEL: packed Artwork parameter incidence")?{
        b.branch()?;if ancestors.contains(local.as_str()){selected.insert(operative::field(row,"acquisitionKey")?.to_owned());}
    }Ok(selected)
}
fn extent(graph:&Value,selected:&BTreeSet<String>,b:&mut Budget<'_>)->Result<u64>{
    let mut total=0u64;for row in graph["parameters"].as_object().ok_or("E_MODEL: packed Artwork parameter extent")?.values(){
        b.branch()?;if selected.contains(operative::field(row,"acquisitionKey")?){
            let size=row["shape"].as_array().ok_or("E_MODEL: actual packed parameter shape")?.iter().try_fold(1u64,|p,n|
                p.checked_mul(n.as_u64().filter(|v|*v>0)?)).ok_or("E_LIMIT: actual packed parameter extent")?;
            total=total.checked_add(size).ok_or("E_LIMIT: exact packed parameter extent")?;
        }
    }Ok(total)
}
/// The exact signed packed graph was independently verified before this
/// incidence calculation. Protect every other graph and every non-packed
/// output, even if a future design shares parameters under different names.
pub(crate) fn incidence(graphs:&BTreeMap<String,Value>,recipe:&Value,preferred:Option<&str>,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let codec=graphs.get("codec").ok_or("E_MODEL: exact Artwork codec")?;
    let outputs=codec["outputs"].as_object().ok_or("E_MODEL: exact Artwork codec outputs")?;
    let packed=outputs.get("packed_texture_reconstruction").and_then(Value::as_str).ok_or("E_INCOMPATIBLE: retained Artwork has no acquired packed reconstruction")?;
    let other=outputs.iter().filter(|(k,_)|!packed_output(k)).map(|(_,v)|v.as_str().ok_or("E_MODEL: codec output identity")).collect::<std::result::Result<Vec<_>,_>>()?;
    let mut protected=keys(codec,&edges(codec,other,b)?,b)?;
    for (name,graph) in graphs{if name!="codec"{
        for row in graph["parameters"].as_object().ok_or("E_MODEL: exact sibling Artwork graph")?.values(){
            b.branch()?;protected.insert(operative::field(row,"acquisitionKey")?.to_owned());
        }
    }}
    let trainable=recipe["trainable"].as_array().ok_or("E_MODEL: actual Artwork trainable roster")?.iter()
        .map(|v|v.as_str().ok_or("E_MODEL: trainable Artwork identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    let reached=edges(codec,[packed],b)?;
    let own=|mut roster:BTreeSet<String>|{roster.retain(|name|name.starts_with("parameter/codec.texture_detail.")&&trainable.contains(name.as_str())&&!protected.contains(name));roster};
    let mut candidates=Vec::new();
    for row in codec["nodes"].as_array().ok_or("E_MODEL: actual packed graph")?{
        b.branch()?;let Some(id)=row["attrs"]["optionalSpecialist"].as_str()else{continue};
        if !reached.contains(operative::field(row,"id")?){continue}
        let args=row["inputs"].as_array().filter(|v|v.len()==2).ok_or("E_MODEL: actual packed residual operands")?;
        let base=keys(codec,&edges(codec,[args[0].as_str().ok_or("E_MODEL: packed residual base")?],b)?,b)?;
        let local=keys(codec,&edges(codec,[args[1].as_str().ok_or("E_MODEL: packed residual response")?],b)?,b)?;
        let independent=own(local.difference(&base).cloned().collect());
        if !independent.is_empty()&&independent.iter().all(|key|key.starts_with(&format!("parameter/codec.texture_detail.deep.{id}."))){
            candidates.push((extent(codec,&independent,b)?,id.to_owned(),independent));
        }
    }
    candidates.sort_by(|a,b|(Some(a.1.as_str())!=preferred).cmp(&(Some(b.1.as_str())!=preferred)).then_with(||a.0.cmp(&b.0)).then_with(||a.1.cmp(&b.1)));
    if let Some((_,id,roster))=candidates.into_iter().next(){return Ok((roster,BTreeSet::from([id])))}
    // An edition with the independent base packed head but no deep branch
    // remains trainable; no intermediate expansion is a prerequisite.
    let mut base=own(keys(codec,&reached,b)?);base.retain(|name|!name.starts_with("parameter/codec.texture_detail.deep."));
    if base.is_empty(){return Err("E_INCOMPATIBLE: no independently trainable packed Artwork path".into());}
    Ok((base,BTreeSet::new()))
}
pub(crate) fn configure(configuration:&Value,request:&Value,recipe:&mut Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    if !focused(configuration){return Ok(())}
    let plan=&configuration["artworkLocalizedReplay"];
    if plan["parent"]!=request["incrementalParent"]||!plan["parent"].is_object()||request.get("specialistCapacityGrowth").is_some()||
        !matches!(request["derivative"].as_str(),Some("E01"|"E02"))||
        plan["views"].as_object().is_none_or(|rows|rows.is_empty()||rows.values().any(|r|r["objectiveOutput"]!="packed_texture_reconstruction")){
        return Err("E_PERMISSION: exact source-bound packed Artwork correction".into());
    }
    let mut prior_routes=plan["views"].as_object().unwrap().values().map(|row|row["codecRoute"].as_array().filter(|v|v.len()==1).and_then(|v|v[0].as_str()));
    let first=prior_routes.next().flatten();
    let preferred=first.filter(|id|prior_routes.all(|route|route==Some(*id)));
    let(study,active)=incidence(graphs,recipe,preferred,b)?;
    let maximum=configuration["graphAcquisition"]["maximumScheduleWeight"].as_u64().ok_or("E_RESOURCE: authorized local Artwork study schedule")?;
    let stages=recipe["stages"].as_array_mut().ok_or("E_MODEL: exact Artwork correction schedule")?;
    let mut weight=0u64;
    let mut routes=serde_json::Map::new();
    for stage in stages{
        b.branch()?;let name=operative::field(stage,"graph")?.to_owned();
        let n=stage["weight"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual Artwork correction step count")?;
        if name!="codec"&&n!=1{return Err("E_INTEGRITY: unrelated Artwork role must retain just its forward witness".into())}
        weight=weight.checked_add(n).ok_or("E_LIMIT: exact Artwork correction schedule")?;
        let graph=graphs.get(&name).ok_or("E_MODEL: actual Artwork correction graph")?;
        if graph["nodes"].as_array().is_some_and(|rows|rows.iter().any(|r|r["attrs"].get("optionalSpecialist").is_some())){
            routes.insert(name.clone(),if name=="codec"{json!(active)}else{json!([])});
        }
        if name=="codec"{stage["artworkPackedCorrection"]=json!(FOCUS);}
    }
    if recipe["steps"]!=weight||weight>maximum{return Err("E_RESOURCE: exact packed Artwork correction schedule".into())}
    recipe["exclusiveParameters"]=json!(study);
    recipe["refinementFocus"]=json!(FOCUS);
    recipe["refinementGraphs"]=json!(["codec"]);
    if !routes.is_empty(){recipe["specialistTrainingRoutes"]=Value::Object(routes);}
    Ok(())
}
/// The authenticated recipe retains all declared teachers. Only the exact
/// selected packed endpoint and associated observed structure teachers have
/// gradient incidence in this corrective invocation. The streamed graph
/// closure can omit unrelated codec reconstruction/teacher branches.
pub(crate) fn active_stage(stage:&Value)->Result<Option<Value>>{
    if stage["artworkPackedCorrection"]!=FOCUS{return Ok(None)}
    if stage["graph"]!="codec"{return Err("E_INTEGRITY: packed correction must be the actual codec role".into());}
    let objectives=stage["objectives"].as_array().ok_or("E_MODEL: exact packed objective roster")?.iter()
        .filter(|o|o["output"].as_str().is_some_and(packed_output)).cloned().collect::<Vec<_>>();
    if !objectives.iter().any(|o|o["output"]=="packed_texture_reconstruction"&&o["target"]=="/media"&&o["kind"]=="l1")||
        !objectives.iter().any(|o|o["output"]=="packed_texture_residual"&&o["target"]=="/texture_residual"&&o["kind"]=="l1"){
        return Err("E_MODEL: original packed reconstruction and residual teachers required".into());
    }
    let mut active=stage.clone();active["objectives"]=json!(objectives);Ok(Some(active))
}
#[cfg(test)]
mod incidence_tests{
    use super::*;
    #[test]fn exact_source_route_protects_other_heads_and_retains_independent_branch(){
        let base="parameter/codec.texture_detail.base.weight";
        let a="parameter/codec.texture_detail.deep.a.weight";
        let z="parameter/codec.texture_detail.deep.z.weight";
        let shared="parameter/codec.encoder.shared";
        let sibling="parameter/sibling";
        let graph=json!({"parameters":{
            (base):{"acquisitionKey":base,"shape":[4]},(a):{"acquisitionKey":a,"shape":[2]},(z):{"acquisitionKey":z,"shape":[3]},(shared):{"acquisitionKey":shared,"shape":[2]}},
            "nodes":[{"id":"base","inputs":[shared,base]},
                {"id":"a-local","inputs":["base",a]},{"id":"a-out","inputs":["base","a-local"],"attrs":{"optionalSpecialist":"a"}},
                {"id":"z-local","inputs":["a-out",z]},{"id":"z-out","inputs":["a-out","z-local"],"attrs":{"optionalSpecialist":"z"}}],
            "outputs":{"reconstruction":shared,"packed_texture_reconstruction":"z-out","packed_texture_residual":"z-out"}});
        let graphs=BTreeMap::from([("codec".into(),graph),("image-flow".into(),json!({"parameters":{(shared):{"acquisitionKey":shared},(sibling):{"acquisitionKey":sibling}}}))]);
        let recipe=json!({"trainable":[base,a,z,shared,sibling]});
        let cancellation=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancellation);
        let(keys,route)=incidence(&graphs,&recipe,None,&mut b).unwrap();assert_eq!(keys,BTreeSet::from([a.to_owned()]));assert_eq!(route,BTreeSet::from(["a".into()]));
        let(keys,route)=incidence(&graphs,&recipe,Some("z"),&mut b).unwrap();assert_eq!(keys,BTreeSet::from([z.to_owned()]));assert_eq!(route,BTreeSet::from(["z".into()]));
        let mut cross=graphs.clone();cross.get_mut("image-flow").unwrap()["parameters"][z]=json!({"acquisitionKey":z});
        let(keys,route)=incidence(&cross,&recipe,Some("z"),&mut b).unwrap();assert_eq!(keys,BTreeSet::from([a.to_owned()]));assert_eq!(route,BTreeSet::from(["a".into()]));
    }
}
