//! E03 surface flow uses the actual acquired E03 UV texture codec and the
//! original embedded atlas, never a caller-authored latent or E01 weights.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,
    owned_artwork_flow::{GeometryAcquired,geometry_encoder,coordinates},owned_inference::{self,Budget as Numeric},
    owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::collections::BTreeMap;
use std::sync::Arc;
pub(crate) const RETAINED_CODEC_POLICY:&str="geometry-retained-material-codec/1";
/// A topology or source-projection migration needs its actual codec course;
/// it must not silently reuse the predecessor's latent coordinate chart.
pub(crate) fn compatible_chart(architecture:&Value,proof:&Value,b:&mut Budget<'_>)->Result<bool>{
    if !enabled(architecture)||proof["schema"]!=RETAINED_CODEC_POLICY{return Ok(false);}
    let graph=operative::digest_metered("e03-retained-texture-codec-graph",&architecture["programs"]["surface-codec"],&mut |n|b.charge(n,0))?;
    let projection=operative::digest_metered("e03-retained-texture-codec-source-projection",
        &architecture["source"]["geometryCorpusPreparations"]["texture"],&mut |n|b.charge(n,0))?;
    Ok(proof["graphDigest"]==json!(graph)&&proof["projectionDigest"]==json!(projection))
}
/// Freeze the complete incumbent texture codec, not just its encoder.
/// The decoder defines the corresponding learned latent coordinate chart.
/// Every named numerical row is independently committed and must preserve
/// its tensor, Adam moments, clock and acquisition history byte identity.
pub(crate) fn codec_dependency(architecture:&Value,checkpoint:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !enabled(architecture){return Ok(None);}
    let codec=&architecture["programs"]["surface-codec"];
    let catalog=codec["parameters"].as_object().ok_or("E_MODEL: actual E03 surface codec parameter roster")?;
    let bank=checkpoint["parameters"].as_object().ok_or("E_INTEGRITY: retained E03 numeric bank")?;
    let mut rows=serde_json::Map::new();let mut encoder=0usize;let mut decoder=0usize;
    for(name,descriptor)in catalog{
        b.branch()?;
        let master=architecture["parameters"].get(name).ok_or("E_MODEL: actual surface codec master declaration")?;
        if master["trainable"]!=true||descriptor["shape"]!=master["shape"]||descriptor["dtype"]!=master["dtype"]{
            return Err("E_INTEGRITY: unsupported surface codec parameter declaration".into());
        }
        if name.starts_with("parameter/surface_texture.codec.encoder."){encoder+=1;}
        else if name.starts_with("parameter/surface_texture.codec.decoder."){decoder+=1;}
        else{return Err("E_MODEL: unsupported surface codec parameter namespace".into());}
        let Some(row)=bank.get(name)else{return Ok(None);};
        let step=row["step"].as_u64().unwrap_or(0);let updates=row["acquisition"]["updates"].as_u64().unwrap_or(0);
        if step==0||updates<step||row["acquisition"]["evidence"].as_array().is_none_or(Vec::is_empty)||
            row["acquisition"]["objectives"].as_array().is_none_or(Vec::is_empty){return Ok(None);}
        for(slot,dtype)in [("tensor","f32le"),("first","f64le"),("second","f64le")]{
            if row[slot]["shape"]!=descriptor["shape"]||row[slot]["dtype"]!=dtype||
                row[slot]["nativeSpans"].as_array().is_none_or(Vec::is_empty){
                return Err("E_INTEGRITY: exact retained texture codec tensor/Adam extent".into());
            }
        }
        let digest=operative::digest_metered("e03-retained-texture-codec-parameter",row,&mut |n|b.charge(n,0))?;
        rows.insert(name.clone(),json!(digest));
    }
    if encoder==0||decoder==0{return Ok(None);}
    let graph=operative::digest_metered("e03-retained-texture-codec-graph",codec,&mut |n|b.charge(n,0))?;
    let projection=operative::digest_metered("e03-retained-texture-codec-source-projection",
        &architecture["source"]["geometryCorpusPreparations"]["texture"],&mut |n|b.charge(n,0))?;
    let names=rows.keys().cloned().collect::<Vec<_>>();
    let digest=operative::digest_metered("e03-retained-texture-codec-rows",&Value::Object(rows),&mut |n|b.charge(n,0))?;
    Ok(Some(json!({"schema":RETAINED_CODEC_POLICY,"graphDigest":graph,"rowsDigest":digest,"projectionDigest":projection,
        "parameterNames":names,"encoderParameters":encoder,"decoderParameters":decoder})))
}
/// A progressive material-only course uses the actual independent
/// surface-flow bank only. Keep the complete positive-weight stage roster
/// for signed graph admission; prune inactive execution rows afterward.
pub(crate) fn material_course(proposal:&mut Value,course:&mut Value,observed:&Value,b:&mut Budget<'_>)->Result<()> {
    let count=observed["count"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: actual independent material source population")?;
    if course["activeRoles"]!=json!(["surface-flow"]){return Err("E_INTEGRITY: material-only actual graph incidence".into());}
    let mut found=false;let mut inactive=0u64;
    let stages=proposal["acquisition"]["stages"].as_array_mut().ok_or("E_MODEL: full E03 material admission roster")?;
    for row in stages{
        b.branch()?;let role=operative::field(row,"entry")?.to_owned();
        if role=="surface-flow"{
            if found{return Err("E_INTEGRITY: duplicate E03 material role".into());}found=true;
            row["weight"]=json!(count);course["roleVisits"][&role]=json!(count);
        }else{
            let n=row["weight"].as_u64().filter(|v|*v==1).ok_or("E_INTEGRITY: only dormant admission placeholder weights may be removed")?;
            inactive=inactive.checked_add(n).ok_or("E_LIMIT: dormant E03 material course")?;
        }
    }
    let original=course["originalSteps"].as_u64().ok_or("E_MODEL: actual authorized E03 course total")?;
    if !found||inactive==0||count.checked_add(inactive).is_none_or(|n|n>original){return Err("E_RESOURCE: actual material-only admission schedule".into());}
    proposal["acquisition"]["steps"]=json!(count);
    if let Some(old)=proposal["acquisition"]["checkpoint_every"].as_u64(){proposal["acquisition"]["checkpoint_every"]=json!(old.min(count));}
    course["scheduledSteps"]=json!(count);course["omittedRedundantVisits"]=json!(original-count);
    course["frozenAdmissionOnlyVisits"]=json!(inactive);course["executionPolicy"]=json!(RETAINED_CODEC_POLICY);
    Ok(())
}
pub(crate) fn material_recipe(recipe:&mut Value,course:&Value,proof:&Value,selected:&std::collections::BTreeSet<String>,observed:&Value,b:&mut Budget<'_>)->Result<()> {
    let count=observed["count"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: actual retained E03 material bank")?;
    let names=proof["parameterNames"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact acquired E03 codec dependencies")?;
    if proof["schema"]!=RETAINED_CODEC_POLICY||course["executionPolicy"]!=RETAINED_CODEC_POLICY||
        course["scheduledSteps"]!=json!(count)||recipe["steps"]!=json!(count)||
        names.iter().any(|name|name.as_str().is_none_or(|name|selected.contains(name))){
        return Err("E_INTEGRITY: material update would change frozen codec or actual source population".into());
    }
    let stages=recipe["stages"].as_array_mut().ok_or("E_MODEL: actual admitted E03 material roles")?;
    let mut active=0;let mut inactive=0u64;
    for row in stages.iter(){
        b.branch()?;let role=operative::field(row,"graph")?;let weight=row["weight"].as_u64().ok_or("E_MODEL: admitted focus weight")?;
        if course["roleVisits"][role]!=json!(weight){return Err("E_INTEGRITY: changed material course declaration".into());}
        if role=="surface-flow"{if weight!=count{return Err("E_INTEGRITY: actual material visit population".into());}active+=1;}
        else{inactive=inactive.checked_add(weight).ok_or("E_LIMIT: dormant geometry role weights")?;}
    }
    if active!=1||course["frozenAdmissionOnlyVisits"]!=json!(inactive){return Err("E_INTEGRITY: actual dormant material role roster".into());}
    stages.retain(|row|row["graph"]=="surface-flow");
    recipe["retainedBankPolicy"]=json!(RETAINED_CODEC_POLICY);
    recipe["retainedSurfaceCodec"]=proof.clone();
    Ok(())
}
pub(crate) fn enabled(architecture:&Value)->bool{
    architecture["profile"]=="E03"&&architecture["source"]["purpose"]=="owned-geometry-corpus-acquisition"&&
        architecture["source"]["geometryCorpusPreparations"]["texture"].is_object()
}
pub(crate) fn slice_ceiling(architecture:&Value,recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{
    if !enabled(architecture){return Ok(None);}
    let stages=recipe["stages"].as_array().ok_or("E_MODEL: actual geometry schedule")?;
    let mut total=0u64;let mut ordered=Vec::new();
    for stage in stages{b.branch()?;total=total.checked_add(stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: geometry stage weight")?)
        .ok_or("E_LIMIT: geometry curriculum schedule")?;ordered.push((total,stage));}
    if total==0{return Err("E_MODEL: empty geometry curriculum".into());}
    let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: geometry checkpoint step")?};
    let position=start%total;let (end,stage)=ordered.into_iter().find(|(end,_)|position<*end).ok_or("E_INVARIANT: actual geometry stage")?;
    let maximum=*counts.get(operative::field(stage,"name")?).filter(|n|**n>0).ok_or("E_EVIDENCE: geometry stage population")?;
    Ok(Some((end-position).min(maximum)))
}

/// Rebalance ordinary E03 visits by the independently admitted role's
/// actual population, not by the largest role's count. The current native
/// acquisition journal supplies exact counts for each signed corpus. This
/// changes no graph, objective, optimizer, or original source.
pub(crate) fn configure_role_coverage(request:&Value,observed:&Value,recipe:&mut Value,maximum:u64,b:&mut Budget<'_>)->Result<()>{
    let goals=&request["architectureObjective"]["goals"];
    let Some(policy)=goals.get("geometryRoleCoverage")else{return Ok(());};
    if request["derivative"]!="E03"||request["mode"]!="original"||goals["schema"]!="asterion.e03-native-corpus-objective/1"||
        policy!="exact-role-population-single-pass/1"||request.get("geometryLabFocus").is_some(){
        return Err("E_SCOPE: exact ordinary Geometry role coverage grant".into());}
    let actual=["geometry","reference-reconstruction","native-surface","solid-depth-construction",
        "reference-correspondence","native-conditioning","surface-codec","surface-flow"];
    let banks=observed.as_object().filter(|v|v.len()==actual.len()).ok_or("E_INTEGRITY: exact Geometry role populations")?;
    let stages=recipe["stages"].as_array_mut().filter(|v|v.len()==actual.len()).ok_or("E_MODEL: actual complete Geometry role roster")?;
    let mut total=0u64;let mut seen=std::collections::BTreeSet::new();
    for row in stages{
        b.branch()?;
        let corpus=operative::field(row,"corpus")?.to_owned();
        if !actual.contains(&corpus.as_str())||row["graph"]!=corpus||!seen.insert(corpus.clone()){
            return Err("E_INTEGRITY: actual distinct Geometry role binding".into());
        }
        let count=banks.get(&corpus).and_then(|v|v["count"].as_u64()).filter(|n|*n>0)
            .ok_or("E_INTEGRITY: actual independent original role count")?;
        total=total.checked_add(count).filter(|n|*n<=maximum).ok_or("E_RESOURCE: authorized original role coverage")?;
        row["weight"]=json!(count);
    }
    if goals["steps"].as_u64()!=Some(total)||recipe["steps"].as_u64()!=Some(total){
        return Err("E_INTEGRITY: ordinary Geometry course must match its actual admitted original populations".into());
    }
    Ok(())
}

fn record(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
pub(crate) fn derive(architecture:&Value,checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    if !enabled(architecture){return Ok(0);}
    let stages=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual geometry curriculum")?;
    let name=rows.keys().next().ok_or("E_EVIDENCE: actual geometry sample")?.0.clone();
    if rows.keys().any(|(s,_)|s!=&name){return Err("E_INTEGRITY: geometry slice crossed an actual curriculum stage".into());}
    let stage=stages.iter().find(|s|s["name"]==name).ok_or("E_MODEL: actual geometry stage")?;
    if stage["graph"]!="surface-flow"{return Ok(0);}
    if let Some(proof)=checked.recipe.get("retainedSurfaceCodec"){
        if checked.recipe["retainedBankPolicy"]!=RETAINED_CODEC_POLICY||stages.len()!=1||
            checked.recipe["refinementGraphs"]!=json!(["surface-flow"])||
            codec_dependency(architecture,checkpoint,b)?.as_ref()!=Some(proof){
            return Err("E_INTEGRITY: exact incumbent E03 texture codec coordinate dependency changed".into());
        }
    }else{
        let codec=stages.iter().find(|s|s["graph"]=="surface-codec").ok_or("E_MODEL: actual E03 surface codec stage")?;
        let codec_name=operative::field(codec,"name")?;
        if checkpoint.is_null()||checkpoint["cursors"][codec_name].as_u64().unwrap_or(0)==0||checkpoint["step"].as_u64().unwrap_or(0)==0{
            return Err("E_INCOMPLETE: actual committed E03 surface texture codec required for surface-flow".into());
        }
    }
    let graph=checked.graphs.get("surface-flow").ok_or("E_MODEL: actual E03 texture flow graph")?;
    let codec_graph=checked.graphs.get("surface-codec").ok_or("E_MODEL: actual E03 surface codec graph")?;
    let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
    let encoder=geometry_encoder(codec_graph,&graph["inputs"]["state"]["shape"])?;
    let mut held=0u64;
    for ((_,ordinal),shared) in rows.iter_mut(){
        b.check()?;
        let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased geometry source sample")?;
        let matches=row["preparation"].as_array().ok_or("E_EVIDENCE: original geometry preparation receipts")?.iter().filter(|r|
            r["fields"]["media"]=="/media"&&r["sourceObservation"]["modality"]=="geometry"&&
            r["sourceObservation"]["spatialObservation"]["schema"]=="asterion.e03-original-embedded-texture/1").collect::<Vec<_>>();
        if matches.len()!=1{return Err("E_EVIDENCE: E03 flow requires the original embedded texture atlas".into());}
        let observation=&matches[0]["sourceObservation"]["spatialObservation"];
        let original=operative::field(observation,"originalSha256")?;let hash=operative::field(observation,"textureSha256")?;
        if matches[0]["sourceObservation"]["sha256"]!=original||row["evidence"].as_array().is_none_or(|r|!r.iter().any(|v|v==original)){
            return Err("E_INTEGRITY: actual embedded texture original binding".into());
        }
        let media=tensor_for(&row["fields"]["media"],&codec_graph["inputs"]["media"])?;
        if media.values.iter().any(|x|!x.is_finite()||!(-1.0..=1.0).contains(x)){return Err("E_EVIDENCE: actual normalized E03 texture atlas".into());}
        let remaining=b.limits.memory_bytes.checked_sub(held).and_then(|n|n.checked_sub((media.values.len()as u64).checked_mul(16)?))
            .ok_or("E_RESOURCE_EXHAUSTED: actual E03 texture latent workspace")?;
        let c=b.cancellation();let mut numeric=Numeric::new(remaining,b.limits.work.saturating_sub(b.work));
        let source=GeometryAcquired{saved:checkpoint,store};
        let outcome=(||{
            let latent=crate::owned_artwork_flow::cached_encoder(&encoder,&media,&source,checkpoint,store,&mut numeric,c)?;
            if latent.shape!=shape{return Err("E_MODEL: acquired E03 texture latent extent".into());}
            let seed=json!({"schema":"asterion.e03-original-surface-flow-coordinate/1","checkpoint":checkpoint["step"],
                "source":checkpoint["sourceRevision"],"stage":name,"ordinal":ordinal,"original":original,"texture":hash,"seed":checked.recipe["seed"]});
            coordinates(latent,&seed,&mut numeric,c)
        })();b.record_observed(numeric.work,0,false)?;
        let(state,t,velocity)=outcome?;
        let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual geometry texture fields")?;
        fields.remove("media");
        for (k,v) in [("state",record(&shape,state.values)),("time",record(&[1],vec![t])),("target_velocity",record(&shape,velocity.values))]{
            if fields.insert(k.into(),v).is_some(){return Err("E_EVIDENCE: actual E03 texture latent supervision cannot be caller supplied".into());}
        }
        let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual E03 texture flow sample extent".into());}
        held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual geometry flow sample batch")?;
    }Ok(held)
}

#[cfg(test)]mod role_coverage_tests{
    use super::*;
    #[test]fn retained_material_chart_binds_both_codec_halves_and_projection_without_a_cursor()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let encoder="parameter/surface_texture.codec.encoder.0.weight";
        let decoder="parameter/surface_texture.codec.decoder.0.weight";
        let descriptor=json!({"shape":[1],"dtype":"f32le","trainable":true});
        let mut architecture=json!({"profile":"E03","source":{"purpose":"owned-geometry-corpus-acquisition","geometryCorpusPreparations":{"texture":{"projection":"actual"}}},
            "programs":{"surface-codec":{"parameters":{(encoder):descriptor,(decoder):descriptor}}},
            "parameters":{(encoder):descriptor,(decoder):descriptor}});
        let slot=|dtype:&str|json!({"shape":[1],"dtype":dtype,"nativeSpans":[{"sha256":"a".repeat(64)}]});
        let row=json!({"step":7,"acquisition":{"updates":7,"evidence":["a".repeat(64)],"objectives":["b".repeat(64)]},"tensor":slot("f32le"),"first":slot("f64le"),"second":slot("f64le")});
        let mut cp=json!({"step":0,"cursors":{"stage-7":0},"parameters":{(encoder):row,(decoder):row}});
        let proof=codec_dependency(&architecture,&cp,&mut b)?.unwrap();
        assert_eq!(proof["encoderParameters"],1);assert_eq!(proof["decoderParameters"],1);
        cp["parameters"][decoder]["second"]["nativeSpans"][0]["sha256"]=json!("b".repeat(64));
        assert_ne!(proof,codec_dependency(&architecture,&cp,&mut b)?.unwrap());
        cp["parameters"][decoder]=row;
        architecture["source"]["geometryCorpusPreparations"]["texture"]["projection"]=json!("changed");
        assert_ne!(proof,codec_dependency(&architecture,&cp,&mut b)?.unwrap());
        cp["parameters"][decoder]["step"]=json!(0);
        assert!(codec_dependency(&architecture,&cp,&mut b)?.is_none());
        Ok(())
    }
    #[test]fn material_course_never_schedules_a_frozen_codec_or_other_role()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut proposal=json!({"acquisition":{"steps":12,"stages":[{"entry":"surface-codec","weight":1},{"entry":"surface-flow","weight":11}]}});
        let mut course=json!({"originalSteps":20,"scheduledSteps":12,"activeRoles":["surface-flow"],"roleVisits":{"surface-codec":1,"surface-flow":11}});
        material_course(&mut proposal,&mut course,&json!({"count":5}),&mut b)?;
        let mut recipe=json!({"steps":5,"stages":[{"graph":"surface-codec","weight":1},{"graph":"surface-flow","weight":5}]});
        let proof=json!({"schema":RETAINED_CODEC_POLICY,"parameterNames":["parameter/codec"]});
        let selected=std::collections::BTreeSet::from(["parameter/material".to_owned()]);
        material_recipe(&mut recipe,&course,&proof,&selected,&json!({"count":5}),&mut b)?;
        assert_eq!(recipe["stages"].as_array().unwrap().len(),1);assert_eq!(recipe["stages"][0]["graph"],"surface-flow");
        let selected=std::collections::BTreeSet::from(["parameter/codec".to_owned()]);
        assert!(material_recipe(&mut recipe,&course,&proof,&selected,&json!({"count":5}),&mut b).is_err());
        Ok(())
    }
    #[test]fn ordinary_unequal_roles_receive_exact_population_not_repeated_maximum()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let roles=["geometry","reference-reconstruction","native-surface","solid-depth-construction",
            "reference-correspondence","native-conditioning","surface-codec","surface-flow"];
        let counts=[12u64,5,20,3,7,9,2,2];let total=counts.iter().sum::<u64>();
        let observed=Value::Object(roles.iter().zip(counts)
            .map(|(role,count)|(role.to_string(),json!({"count":count}))).collect());
        let request=json!({"derivative":"E03","mode":"original",
            "architectureObjective":{"goals":{"schema":"asterion.e03-native-corpus-objective/1",
                "geometryRoleCoverage":"exact-role-population-single-pass/1","steps":total}}});
        let mut recipe=json!({"steps":total,"stages":roles.iter().map(|role|json!({
            "name":role,"graph":role,"corpus":role,"weight":1})).collect::<Vec<_>>()});
        configure_role_coverage(&request,&observed,&mut recipe,total,&mut b)?;
        let actual=recipe["stages"].as_array().unwrap().iter().map(|s|s["weight"].as_u64().unwrap()).collect::<Vec<_>>();
        assert_eq!(actual,counts);
        assert!(configure_role_coverage(&request,&observed,&mut recipe,total-1,&mut b).is_err());
        Ok(())
    }
}
