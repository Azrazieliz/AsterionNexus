//! E01's signed full-corpus curriculum can learn actual image texture and
//! rectified flow directly from independently admitted original pixels.
//! Targets are derived by the live acquired codec, never supplied by a
//! caller or described as observed semantic labels.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,owned_artwork_flow::{Acquired,encoder,coordinates},
    owned_inference::{self,Budget as Numeric,Tensor},owned_training::CheckpointStorage,native_kernels::{tensor_for,compact_f32_record}};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};

const PROJECTION:&str="asterion.e01-native-corpus-codec-flow/1";
const REALISTIC_PROJECTION:&str="asterion.e02-native-corpus-codec-flow/1";
#[path="owned_artwork_detail.rs"] mod detail;
#[path="owned_artwork_replay.rs"] pub(crate) mod replay;
#[path="owned_artwork_orientation.rs"] mod orientation;
#[path="owned_artwork_structure.rs"] pub(crate) mod structure;
#[path="owned_artwork_interior.rs"] pub(crate) mod interior;
#[path="owned_artwork_refinement.rs"] pub(crate) mod refinement;
#[path="owned_artwork_typed_observation.rs"] pub(crate) mod typed_observation;
#[path="owned_artwork_codec_radiance.rs"] pub(crate) mod codec_radiance;
#[path="owned_artwork_latent_detail.rs"] pub(crate) mod latent_detail;
#[path="owned_artwork_stochastic_detail.rs"] pub(crate) mod stochastic_detail;
#[path="owned_artwork_flow_detail.rs"] pub(crate) mod flow_detail;
#[path="owned_artwork_foundation.rs"] pub(crate) mod foundation;
#[path="owned_artwork_foundation_context.rs"] pub(crate) mod foundation_context;
#[path="owned_artwork_composition.rs"] pub(crate) mod composition;
#[path="owned_artwork_scene_grid.rs"] pub(crate) mod scene_grid;
#[path="owned_artwork_coarse_velocity.rs"] pub(crate) mod coarse_velocity;
pub(crate) use coarse_velocity::fine as fine_velocity;
#[path="owned_artwork_radiance.rs"] pub(crate) mod radiance;
#[path="owned_artwork_growth.rs"] pub(crate) mod growth;
#[path="owned_artwork_packed_growth.rs"] pub(crate) mod packed_growth;
#[path="owned_artwork_enrollment.rs"] pub(crate) mod enrollment;
#[path="owned_artwork_reviewed_regions.rs"] pub(crate) mod reviewed_regions;
#[path="owned_artwork_subject_localizer.rs"] pub(crate) mod subject_localizer;
#[path="owned_artwork_packed_migration.rs"] mod packed_migration;
use detail::{LOCAL_DETAIL,local_detail_weights};
fn roles(profile:&Value)->Result<&'static [&'static str]>{
    match profile.as_str(){
        Some("E01")=>Ok(&["codec","image-flow","analytic-drawing","native-conditioning","edit-localization"]),
        Some("E02")=>Ok(&["codec","realistic-image-flow","native-conditioning","edit-localization"]),
        _=>Err("E_MODEL: actual image corpus profile".into()),
    }
}

fn marker<'a>(architecture:&'a Value)->Result<Option<&'a Value>>{
    let Some(value)=architecture["source"]["imageProfile"].get("corpusFlowProjection")else{return Ok(None)};
    let role_count=roles(&architecture["profile"])?.len();
    let projection=if architecture["profile"]=="E02"{REALISTIC_PROJECTION}else{PROJECTION};
    if value["schema"]!=projection||value["allowUnlabeled"].as_bool().is_none()||
        value.as_object().is_none_or(|v|!(3..=5).contains(&v.len())||v.keys().any(|k|!matches!(k.as_str(),"schema"|"allowUnlabeled"|"corpora"|"stageWeights"|"selfSupervision")))||value["corpora"].as_object().is_none_or(|v|v.len()!=role_count||roles(&architecture["profile"]).is_err()||roles(&architecture["profile"]).is_ok_and(|r|r.iter().any(|name|!v.contains_key(*name)))){
        return Err("E_MODEL: explicit E01 full-corpus source-derived flow curriculum".into());
    }
    if let Some(weights)=value.get("stageWeights"){
        let rows=weights.as_object().filter(|v|v.len()==role_count).ok_or("E_MODEL: actual Artwork stage weights")?;
        if rows.keys().any(|name|value["corpora"].get(name).is_none())||rows.values().any(|v|v.as_u64().is_none_or(|n|n==0)){
            return Err("E_MODEL: actual positive Artwork stage allocation".into());
        }
    }
    if let Some(policy)=value.get("selfSupervision"){
        let schema=if architecture["profile"]=="E02"{"asterion.e02-same-original-interventions/1"}else{"asterion.e01-same-original-interventions/1"};
        if policy["schema"]!=schema||policy.as_object().is_none_or(|v|!(3..=27).contains(&v.len())||v.keys().any(|k|!matches!(k.as_str(),"schema"|"regions"|"contours"|"localDetail"|"reviewedRegions"|"orientedDetail"|"refinementSource"|"typedObservedFields"|"radiancePyramid"|"foundationEndpoint"|"codecRadiance"|"reviewedSpatialFields"|"foundationNativeContext"|"globalSceneGrid"|"preciseNumericFields"|"hierarchicalCoarseVelocity"|"hierarchicalFineVelocity"|"subjectPartitionFields"|"latentSubpixelDecoder"|"latentDetailEndpoint"|"independentDetailFlow"|"detailConditionCourse"|"detailSemanticCondition"|"detailRadianceEndpoint"|"ordinaryCompositionControls"|"spatialRefinementCourse"|"detailGlobalCoordinates"))) ||
            policy["regions"].as_bool().is_none()||policy["contours"].as_bool().is_none()||
            policy.get("localDetail").is_some_and(|v|v!=LOCAL_DETAIL||architecture["source"]["imageProfile"].get("artworkTextureCurriculum").is_none())||
            policy.get("reviewedRegions").is_some_and(|v|v!=reviewed_regions::POLICY||policy["localDetail"]!=LOCAL_DETAIL)||
            policy.get("orientedDetail").is_some_and(|v|v!=orientation::POLICY||policy["localDetail"]!=LOCAL_DETAIL)||
            policy.get("refinementSource").is_some_and(|v|v!=refinement::POLICY||policy["regions"]!=true)||
            policy.get("spatialRefinementCourse").is_some_and(|v|v!=refinement::SPATIAL_POLICY||policy["refinementSource"]!=refinement::POLICY)||
            policy.get("typedObservedFields").is_some_and(|v|(v!=typed_observation::POLICY&&v!=typed_observation::RELATIONAL_POLICY)||policy["regions"]!=true)||
            policy.get("reviewedSpatialFields").is_some_and(|v|v!=typed_observation::SPATIAL_POLICY||policy["typedObservedFields"]!=typed_observation::RELATIONAL_POLICY||policy["regions"]!=true)||
            policy.get("foundationNativeContext").is_some_and(|v|v!=foundation_context::POLICY||policy["reviewedSpatialFields"]!=typed_observation::SPATIAL_POLICY||policy["foundationEndpoint"]!=foundation::POLICY)||
            policy.get("globalSceneGrid").is_some_and(|v|v!=scene_grid::POLICY||policy["foundationNativeContext"]!=foundation_context::POLICY)||
            policy.get("ordinaryCompositionControls").is_some_and(|v|v!=composition::POLICY||
                policy["foundationNativeContext"]!=foundation_context::POLICY||policy["preciseNumericFields"]!=typed_observation::NUMERIC_POLICY)||
            policy.get("preciseNumericFields").is_some_and(|v|v!=typed_observation::NUMERIC_POLICY||policy["reviewedSpatialFields"]!=typed_observation::SPATIAL_POLICY||policy["foundationNativeContext"]!=foundation_context::POLICY)||
            policy.get("hierarchicalCoarseVelocity").is_some_and(|v|v!=coarse_velocity::POLICY||policy["globalSceneGrid"]!=scene_grid::POLICY||policy["foundationEndpoint"]!=foundation::POLICY||policy["radiancePyramid"]!=radiance::POLICY)||
            policy.get("hierarchicalFineVelocity").is_some_and(|v|v!=fine_velocity::POLICY||policy["hierarchicalCoarseVelocity"]!=coarse_velocity::POLICY)||
            policy.get("subjectPartitionFields").is_some_and(|v|v!=typed_observation::SUBJECT_POLICY||policy["preciseNumericFields"]!=typed_observation::NUMERIC_POLICY||policy["reviewedSpatialFields"]!=typed_observation::SPATIAL_POLICY||policy["foundationNativeContext"]!=foundation_context::POLICY)||
            policy.get("radiancePyramid").is_some_and(|v|v!=radiance::POLICY||policy["regions"]!=true)||
            policy.get("foundationEndpoint").is_some_and(|v|v!=foundation::POLICY||policy["regions"]!=true)||
            policy.get("detailRadianceEndpoint").is_some_and(|v|v!=stochastic_detail::RADIANCE_POLICY||policy["detailConditionCourse"]!=stochastic_detail::CONDITION_POLICY)||
            policy.get("detailSemanticCondition").is_some_and(|v|v!=stochastic_detail::SEMANTIC_POLICY||policy["detailConditionCourse"]!=stochastic_detail::CONDITION_POLICY)||
            policy.get("detailGlobalCoordinates").is_some_and(|v|v!=stochastic_detail::POSITION_POLICY||policy["detailSemanticCondition"]!=stochastic_detail::SEMANTIC_POLICY)||
            policy.get("detailConditionCourse").is_some_and(|v|v!=stochastic_detail::CONDITION_POLICY||policy["independentDetailFlow"]!=stochastic_detail::POLICY)||
            policy.get("independentDetailFlow").is_some_and(|v|v!=stochastic_detail::POLICY||policy["latentSubpixelDecoder"]!=latent_detail::POLICY)||
            policy.get("latentDetailEndpoint").is_some_and(|v|v!=flow_detail::POLICY||policy["latentSubpixelDecoder"]!=latent_detail::POLICY||policy["foundationEndpoint"]!=foundation::POLICY||policy["radiancePyramid"]!=radiance::POLICY||policy["refinementSource"]!=refinement::POLICY)||
            policy.get("latentSubpixelDecoder").is_some_and(|v|v!=latent_detail::POLICY||policy["codecRadiance"]!=codec_radiance::POLICY)||
            policy.get("codecRadiance").is_some_and(|v|v!=codec_radiance::POLICY||policy["regions"]!=true||architecture["source"]["imageProfile"]["artworkDetailPacking"].get("interiorWeight").is_none()){
            return Err("E_MODEL: explicit same-original Artwork intervention policy".into());
        }
        if policy["contours"]==true&&(architecture["profile"]=="E02"||architecture["source"]["imageProfile"].get("drawingFrame").is_some()){
            return Err("E_MODEL: observed planar commands do not teach a complete drawing document".into());
        }
    }
    Ok(Some(value))
}
pub(crate) fn enabled(architecture:&Value)->Result<bool>{Ok(marker(architecture)?.is_some())}
fn packed_parameter_layout(architecture:&Value,b:&mut Budget<'_>)->Result<()>{
    let profile=&architecture["source"]["imageProfile"];
    let prefix="parameter/codec.texture_detail.";
    let table=architecture["parameters"].as_object().ok_or("E_MODEL: actual Artwork acquisition parameter table")?;
    let Some(packing)=profile.get("artworkDetailPacking")else{
        if table.keys().any(|k|k.starts_with(prefix)){return Err("E_MODEL: undeclared packed Artwork parameters".into());}return Ok(())
    };
    let channels=architecture["source"]["ownedArchitecture"]["input_channels"].as_u64().filter(|v|matches!(*v,3|4)).ok_or("E_MODEL: packed Artwork channels")?;
    let mut names=std::collections::BTreeSet::new();
    let mut conv=|stem:&str,outputs:u64,inputs:u64,kernel:u64,neutral:bool,b:&mut Budget<'_>|->Result<()>{
        for (suffix,shape) in [("weight",json!([outputs,inputs,kernel,kernel])),("bias",json!([outputs]))]{
            b.branch()?;let name=format!("{stem}.{suffix}");let descriptor=table.get(&name).ok_or("E_MODEL: missing packed Artwork parameter")?;
            if descriptor["shape"]!=shape||descriptor["dtype"]!="f32le"||descriptor["trainable"]!=true||
                (neutral&&descriptor["initializer"]!=json!({"kind":"constant","value":0}))||!names.insert(name){
                return Err("E_MODEL: packed Artwork must retain its exact independent, neutral-output learned capacity".into());
            }
        }Ok(())
    };
    for level in packing["levels"].as_array().ok_or("E_MODEL: actual packed Artwork level roster")?{
        let factor=level["factor"].as_u64().filter(|v|*v>=2).ok_or("E_MODEL: actual packed Artwork factor")?;
        let width=level["width"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual packed Artwork width")?;
        let depth=level["depth"].as_u64().filter(|v|*v>0&&*v<=table.len()as u64).ok_or("E_MODEL: actual packed Artwork depth")?;
        let packed=channels.checked_mul(factor).and_then(|v|v.checked_mul(factor)).ok_or("E_LIMIT: packed Artwork channels")?;
        let stem=format!("{prefix}{factor}");
        conv(&format!("{stem}.in"),width,packed,1,false,b)?;
        for k in 0..depth{conv(&format!("{stem}.local.{k}"),width,width,3,false,b)?;}
        conv(&format!("{stem}.out"),packed,width,1,true,b)?;
    }
    names.extend(packed_growth::parameter_layout(packing,&architecture["programs"]["codec"],table,b)?);
    if table.keys().filter(|k|k.starts_with(prefix)).any(|k|!names.contains(k)){return Err("E_MODEL: unbound packed Artwork specialist slot".into());}
    Ok(())
}
/// Exact neutral packed-detail migration compatibility; storage and source
/// authority remain with the native corpus orchestrator. Returns only the new
/// independent specialist identities. Existing tensors and Adam moments must
/// be inherited byte-for-byte, never regenerated by this structural proof.
pub(crate) fn exact_packed_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<std::collections::BTreeSet<String>>{
    let names=packed_migration::structural(old,new,b)?;
    let arch=&new["architecture"];
    if marker(arch)?.is_none(){return Err("E_MODEL: actual migrated Artwork corpus profile".into());}
    packed_parameter_layout(arch,b)?;
    crate::native_session::verify_artwork_corpus_heads(arch,b)?;
    let profile=&arch["source"]["imageProfile"];
    // The raw acquired proposal uses unqualified field names; actual native
    // graph admission normalizes these to JSON pointers. Reopen the same
    // codec objectives for the exact publication/texture verification.
    let mut stage=new["acquisition"]["stages"].as_array().into_iter().flatten().find(|r|r["entry"]=="codec").ok_or("E_MODEL: migrated packed Artwork codec objectives")?.clone();
    for objective in stage["objectives"].as_array_mut().ok_or("E_MODEL: migrated Artwork objectives")?{
        for key in ["target","validity"]{if let Some(value)=objective[key].as_str().filter(|v|!v.starts_with('/')){objective[key]=json!(format!("/{value}"));}}
    }
    crate::native_session::verify_artwork_corpus_texture(profile,&arch["programs"]["codec"],&stage,b)?;
    Ok(names)
}
pub(crate) fn admit(architecture:&Value,recipe:&Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    let Some(config)=marker(architecture)?else{return Ok(())};
    let role_list=roles(&architecture["profile"])?;
    let stages=recipe["stages"].as_array().filter(|v|v.len()==role_list.len()).ok_or("E_MODEL: full Artwork acquisition role roster")?;
    let total=stages.iter().try_fold(0u64,|sum,stage|sum.checked_add(stage["weight"].as_u64().unwrap_or(0)).ok_or("E_LIMIT: actual Artwork role schedule"))?;
    if recipe["steps"].as_u64().is_none_or(|steps|steps<total){return Err("E_MODEL: actual Artwork curriculum cannot visit all its acquired roles".into());}
    if recipe["stepsPerCheckpoint"].as_u64().is_none_or(|n|n==0)||stages[0]["graph"]!="codec"{
        return Err("E_MODEL: detach actual Artwork targets from a committed codec generation".into());
    }
    // The full production cuts and actual parameter correspondence must
    // be recoverable BEFORE spending any owner's numerical training grant.
    crate::native_session::verify_artwork_corpus_heads(architecture,b)?;
    packed_parameter_layout(architecture,b)?;
    let codec=graphs.get("codec").ok_or("E_MODEL: actual Artwork codec graph")?;
    crate::native_session::verify_artwork_corpus_texture(
        &architecture["source"]["imageProfile"],&architecture["programs"]["codec"],&stages[0],b)?;
    for (index,&role) in role_list.iter().enumerate(){
        b.branch()?;let stage=&stages[index];
        if stage["graph"]!=role||stage["corpus"]!=config["corpora"][role]||
            config.get("stageWeights").is_some_and(|weights|stage["weight"]!=weights[role])||
            stage["corpus"].as_str().is_none_or(|v|v.trim().is_empty()){
            return Err("E_MODEL: exact Artwork corpus role and admitted bank".into());
        }
        let matched=stage["inputs"].as_object().ok_or("E_MODEL: exact Artwork graph input map")?;
        if matched.iter().any(|(key,value)|value.as_str().and_then(|v|v.strip_prefix('/'))!=Some(key.as_str())){
            return Err("E_MODEL: detached Artwork curriculum field alias".into());
        }
        let objectives=stage["objectives"].as_array().ok_or("E_MODEL: actual Artwork objectives")?;
        let has=|kind:&str,output:&str,target:&str,valid:&str|objectives.iter().any(|row|row["kind"]==kind&&row["output"]==output&&row["target"]==target&&row["validity"]==valid);
        if role=="codec"{
            codec_radiance::verify_objectives(&architecture["source"]["imageProfile"],codec,stage,b)?;
            latent_detail::verify_objectives(&architecture["source"]["imageProfile"],stage)?;
            stochastic_detail::verify_objectives(&architecture["source"]["imageProfile"],stage)?;
            if !has("l1","reconstruction","/media","/media_valid")||!has("l1","row_delta","/row_delta","/row_delta_valid")||
                !has("l1","column_delta","/column_delta","/column_delta_valid")||
                objectives.iter().any(|v|v["output"]=="reconstruction"&&(v["target"]!="/media"||v["validity"]!="/media_valid")){
                return Err("E_MODEL: exact observed Artwork image and adjacent differences with native validity".into());
            }
        }
        if matches!(role,"image-flow"|"realistic-image-flow"|"native-conditioning"){
            let graph=graphs.get(role).ok_or("E_MODEL: actual Artwork vector field")?;
            let shape=&graph["inputs"]["state"]["shape"];
            if !has("mse","velocity","/target_velocity","/latent_valid")||
                objectives.iter().any(|v|v["output"]=="velocity"&&(v["target"]!="/target_velocity"||v["validity"]!="/latent_valid"))||
                graph["inputs"]["time"]["shape"]!=json!([1]){
                return Err("E_MODEL: actual detached rectified-flow target and observed latent support".into());
            }
            if role=="native-conditioning"&&!has("l1","protected_endpoint","/media","/protected"){
                return Err("E_MODEL: native edit endpoint must preserve its actual protected original".into());
            }
            if role=="native-conditioning"{
                radiance::verify_objectives(&architecture["source"]["imageProfile"],graph,stage)?;
                if config["selfSupervision"]["refinementSource"]==refinement::POLICY{refinement::verify_objective(stage,flow_detail::enabled(&architecture["source"]["imageProfile"]))?;}
                else if objectives.iter().any(|r|r["validity"]==format!("/{}",refinement::VALIDITY)){
                    return Err("E_MODEL: undeclared Artwork refinement endpoint objective".into());
                }
            }
            if foundation::role(role){
                foundation::verify_objectives(&architecture["source"]["imageProfile"],graph,codec,stage,b)?;
                if foundation_context::enabled(&architecture["source"]["imageProfile"])&&foundation_context::PORTS.iter().any(|port|
                    graph["inputs"].get(*port)!=graphs["native-conditioning"]["inputs"].get(*port)||stage["inputs"][*port]!=format!("/{port}")){
                    return Err("E_MODEL: exact source-free Foundation construction input binding".into());
                }
            }
            coarse_velocity::verify_objectives(&architecture["source"]["imageProfile"],graph,stage,b)?;
            fine_velocity::verify_objectives(&architecture["source"]["imageProfile"],stage)?;
            flow_detail::verify_objectives(&architecture["source"]["imageProfile"],role,graph,codec,stage,b)?;
            let _=encoder(codec,shape)?;
        }
    }
    Ok(())
}
/// A live codec target is detached from the signed generation at the
/// beginning of a slice. Admit the entire contiguous native role wherever
/// that codec cannot change; a source-conditioned step may update it and
/// therefore publishes its own generation. Resource scheduling remains
/// independently authoritative and may narrow further.
pub(crate) fn slice_ceiling(architecture:&Value,recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{
    if marker(architecture)?.is_none(){return Ok(None);}
    let stages=recipe["stages"].as_array().ok_or("E_MODEL: actual Artwork schedule")?;
    let mut total=0u64;let mut ordered=Vec::new();
    for stage in stages{
        b.branch()?;total=total.checked_add(stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: actual Artwork stage extent")?)
            .ok_or("E_LIMIT: actual Artwork curriculum schedule")?;
        ordered.push((total,stage));
    }
    if total==0{return Err("E_MODEL: empty Artwork curriculum".into());}
    let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: Artwork curriculum checkpoint")?};
    let position=start%total;
    let (end,stage)=ordered.into_iter().find(|(end,_)|position<*end).ok_or("E_INVARIANT: actual Artwork schedule")?;
    let role=operative::field(stage,"graph")?;let mut count=end-position;
    if role=="native-conditioning"{count=1;}
    // Every actual Artwork role uses one distinct occurrence per ordinal
    // within a detached slice. Across epochs the explicit multiscale
    // recipe may revisit a different authenticated original window.
    count=count.min(*counts.get(operative::field(stage,"name")?).filter(|n|**n>0).ok_or("E_EVIDENCE: actual Artwork role population")?);
    Ok(Some(count))
}
fn actual_image(row:&Value,field:&str,valid:Option<&str>)->Result<String>{
    let mut matched=None;
    for r in row["preparation"].as_array().ok_or("E_EVIDENCE: actual Artwork preparation receipts")?{
        if r["fields"][field]!="/media"{continue;}
        let observation=&r["sourceObservation"];
        let hash=observation["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))
            .ok_or("E_INTEGRITY: Artwork image source identity")?;
        if observation["modality"]!="image"||observation["interpretation"]!="actual-decoded-source"||
            observation["claimsCanonicalTruth"]!=false||row["evidence"].as_array().is_none_or(|v|!v.iter().any(|n|n==hash))||
            valid.is_some_and(|v|r["fields"][v]!="/valid")||
            r["operation"].as_str().is_none_or(|v|!v.starts_with("acquire/prepare/observe/image/"))||matched.is_some(){
            return Err("E_EVIDENCE: exactly one actual original image preparation and its own validity".into());
        }
        matched=Some(hash.to_owned());
    }
    matched.ok_or_else(||"E_EVIDENCE: actual original image field was not prepared from the Library".into())
}
/// A role-specific schedule has operational meaning only when the actual
/// decoded original proves that the requested scale was observed. Older
/// signed mixed curricula remain valid and are not retroactively relabeled.
pub(crate) fn scheduled_role_scale(selection:&Value,role:&str,ordinal:u64,epoch:u64)->Result<Option<&'static str>>{
    let version=selection["artworkResolvedSchedule"].as_str().or_else(||selection["artworkVisitSchedule"].as_str());
    if !matches!(version,Some("role-scale-rotation/1"|"role-scale-rotation/2"|"role-scale-rotation/3")){return Ok(None);}
    match selection["artworkRoleScales"][role].as_str(){
        Some("overview")=>Ok(Some("overview")),Some("detail")=>Ok(Some("detail")),
        Some("mixed") if version==Some("role-scale-rotation/2")&&role=="native-conditioning"=>
            Ok(Some(if (ordinal^epoch)&1==0{"overview"}else{"detail"})),
        Some("mixed") if version==Some("role-scale-rotation/3")&&matches!(role,"codec"|"native-conditioning")=>
            Ok(Some(if ((ordinal^epoch)&1==0)==(role=="native-conditioning"){"overview"}else{"detail"})),
        _=>Err("E_EVIDENCE: exact declared Artwork teaching scale".into())
    }
}
/// Resolve an authenticated course into the exact legacy source-program
/// preparation ABI, retaining the new course's identity in the receipt.
pub(crate) fn resolve_role_visit(selection:&mut Value,role:&str,ordinal:u64,epoch:u64)->Result<()> {
    let scale=scheduled_role_scale(selection,role,ordinal,epoch)?.ok_or("E_EVIDENCE: exact declared Artwork teaching scale")?;
    let mixed=selection["artworkRoleScales"][role]=="mixed";
    if mixed{selection["artworkVisitOrdinal"]=json!(ordinal);selection["artworkVisitParity"]=json!(epoch&1);}
    let cross_scale=selection["artworkVisitSchedule"]=="role-scale-rotation/3";
    selection["artworkScale"]=json!(scale);
    selection["artworkVisitEpoch"]=json!(if scale=="overview"{0}else if cross_scale&&mixed{epoch/2}else{epoch});
    if cross_scale{
        selection["artworkResolvedSchedule"]=json!("role-scale-rotation/3");
        selection["artworkVisitSchedule"]=json!("role-scale-rotation/1");
    }
    Ok(())
}
fn verify_role_scale(row:&Value,role:&str,hash:&str,ordinal:u64)->Result<()> {
    for r in row["preparation"].as_array().into_iter().flatten(){
        if r["fields"]["media"]!="/media"||r["sourceObservation"]["sha256"]!=hash{continue;}
        let observed=&r["sourceObservation"];
        let chosen=&observed["selection"];
        let v3=chosen["artworkResolvedSchedule"]=="role-scale-rotation/3";
        // Preserve the actual legacy source program: the host resolves the
        // versioned course into its signed rotation/1 preparation ABI.
        if v3&&chosen["artworkVisitSchedule"]!="role-scale-rotation/1"{return Err("E_INTEGRITY: exact cross-scale preparation ABI".into());}
        let mixed=(chosen["artworkVisitSchedule"]=="role-scale-rotation/2"||v3)&&chosen["artworkRoleScales"][role]=="mixed";
        let parity=if mixed{
            if chosen["artworkVisitOrdinal"]!=ordinal{return Err("E_INTEGRITY: exact mixed Artwork visit ordinal".into());}
            chosen["artworkVisitParity"].as_u64().filter(|n|*n<=1).ok_or("E_INTEGRITY: exact mixed Artwork visit parity")?
        }else{0};
        let Some(expected)=scheduled_role_scale(chosen,role,ordinal,parity)?else{return Ok(())};
        if chosen["artworkScale"]!=expected||observed["artworkScale"]!=expected||
            observed["nativeWindowPreserved"]!=(expected=="detail")||
            (expected=="overview"&&observed["selectedWindow"]!=0){
            return Err("E_INTEGRITY: Artwork role did not observe its declared original scale".into());
        }
        return Ok(());
    }
    Err("E_EVIDENCE: Artwork role did not retain its original preparation".into())
}
fn record(shape:&[usize],values:Vec<f32>)->Result<Value>{compact_f32_record(shape,values)}
fn raster(t:&Tensor)->Result<(usize,usize,usize)>{
    match t.shape.as_slice(){[1,c,h,w] if matches!(c,3|4)&&*h>=2&&*w>=2=>Ok((*c,*h,*w)),_=>Err("E_SHAPE: actual Artwork source image grid".into())}
}
fn actual_valid(media:&Tensor,valid:&Tensor)->Result<Vec<f32>>{
    let(c,h,w)=raster(media)?;let area=h*w;
    if valid.shape!=media.shape||media.values.iter().any(|x|!x.is_finite()||!(-1.0..=1.0).contains(x))||
        valid.values.iter().any(|x|*x!=0.&&*x!=1.){return Err("E_EVIDENCE: actual signed-unit image and original extent mask".into());}
    let mut mask=valid.values.clone();
    for at in 0..area{
        let flag=valid.values[at];
        if (1..c).any(|k|valid.values[k*area+at]!=flag){return Err("E_INTEGRITY: original image extent differs across channels".into());}
        if c==4&&media.values[3*area+at]==-1.{for k in 0..3{mask[k*area+at]=0.;}}
    }
    Ok(mask)
}
fn adjacent(media:&Tensor,mask:&[f32],axis:usize,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let(c,h,w)=raster(media)?;let mut shape=media.shape.clone();shape[axis]-=1;
    let count=shape.iter().product::<usize>();let mut values=Vec::with_capacity(count);let mut valid=Vec::with_capacity(count);
    let stride=if axis==2{w}else{1};let gh=shape[2];let gw=shape[3];
    b.charge(count as u64*8+1,0)?;
    for channel in 0..c{for y in 0..gh{b.check()?;for x in 0..gw{
        let at=(channel*h+y)*w+x;values.push(media.values[at+stride]-media.values[at]);valid.push(mask[at].min(mask[at+stride]));
    }}}
    Ok((record(&shape,values)?,record(&shape,valid)?))
}
fn latent_mask(media:&Tensor,valid:&Tensor,shape:&[usize],b:&mut Budget<'_>)->Result<Value>{
    let(_,h,w)=raster(media)?;
    let [1,c,lh,lw]=shape else{return Err("E_SHAPE: actual Artwork latent NCHW grid".into())};
    let n=owned_inference::extent(shape)?;b.charge((h*w+n)as u64*4+1,0)?;
    let mut plane=Vec::with_capacity(lh*lw);
    for y in 0..*lh{b.check()?;for x in 0..*lw{
        let y0=y*h/lh;let y1=((y+1)*h).div_ceil(*lh).min(h);let x0=x*w/lw;let x1=((x+1)*w).div_ceil(*lw).min(w);
        let mut sum=0.;for j in y0..y1{for i in x0..x1{sum+=valid.values[j*w+i];}}
        plane.push(sum/((y1-y0)*(x1-x0))as f32);
    }}
    let mut values=Vec::with_capacity(n);for _ in 0..*c{values.extend_from_slice(&plane);}
    record(shape,values)
}
fn exact_texture(row:&Value,hash:&str,architecture:&Value)->Result<()>{
    let Some(config)=architecture["source"]["imageProfile"].get("artworkTextureCurriculum")else{return Ok(())};
    let found=row["preparation"].as_array().into_iter().flatten().filter(|r|
        r["fields"]["media"]=="/media"&&r["fields"]["texture_source"]=="/textureSource"&&
        r["fields"]["texture_residual"]=="/textureResidual"&&r["fields"]["texture_valid"]=="/textureValid"&&
        r["sourceObservation"]["sha256"]==hash&&r["sourceObservation"]["textureConditioning"]["schema"]=="asterion.artwork-same-original-texture-conditioning/1"&&
        r["sourceObservation"]["textureConditioning"]["sourceSha256"]==hash&&r["sourceObservation"]["textureConditioning"]["scale"]==config["scale"]).count();
    if found!=1{return Err("E_EVIDENCE: same-original Artwork texture conditioning needs its exact signed preparation".into());}
    Ok(())
}
pub(crate) fn observed_terms(source:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut terms=Vec::new();
    let mut seen=std::collections::BTreeSet::new();
    // Real Fusion/Nexus source facts remain observations. Prefer literal
    // character/series identities and the existing observed tag names.
    // No filename guesses, new tag labels or canonical truth are asserted.
    let mut add=|category:&str,value:&Value,b:&mut Budget<'_>|->Result<()>{
        let Some(text)=value.as_str().filter(|v|!v.trim().is_empty()&&!v.chars().any(char::is_control))else{return Ok(())};
        let item=format!("{category} {}",text.trim());
        b.charge(item.len()as u64+1,0)?;
        if seen.insert(item.clone()){terms.push(item);}
        Ok(())
    };
    for (table,field,category) in [("fusion_image_characters","character_id","character"),
        ("fusion_image_series","series_code","series"),("fusion_image_outfits","outfit_id","outfit"),
        ("fusion_image_artists","artist_id","artist"),("fusion_image_weapons","weapon_id","object")]{
        for row in source["canonicalAssociations"].as_array().into_iter().flatten(){
            b.branch()?;if row["scope"]=="image"&&row["sourceTable"]==table{add(category,&row["record"][field],b)?;}
        }
    }
    for row in source["observations"].as_array().into_iter().flatten(){
        b.branch()?;if row["scope"]!="image"{continue;}
        if row["sourceTable"]=="fusion_image_canonical_tags"{
            add("observed tag",&row["record"]["tag_name"],b)?;
        }else if row["sourceTable"]=="fusion_image_subjects"&&matches!(row["record"]["status"].as_str(),Some("resolved"|"confirmed")){
            add("character",&row["record"]["resolved_character_id"],b)?;
        }
    }
    Ok(terms)
}
pub(crate) fn fit_literal(terms:&[String],tokenizer:&Value,capacity:usize,b:&mut Budget<'_>)->Result<Option<(String,Vec<usize>)>>{
    if capacity<2{return Err("E_MODEL: actual Artwork context tokenizer extent".into());}
    let mut text=String::new();let mut selected=None;
    let c=b.cancellation();let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let outcome=(||->Result<()>{
        for term in terms{
            let trial=if text.is_empty(){term.clone()}else{format!("{text}; {term}")};
            let tokens=crate::owned_decode::literal_observed_tokens(trial.as_bytes(),tokenizer,&mut numeric,c)?;
            if tokens.len()<=capacity{text=trial;selected=Some(tokens);}
        }
        Ok(())
    })();
    b.record_observed(numeric.work,0,false)?;
    outcome?;
    Ok(selected.map(|mut tokens|{tokens.resize(capacity,0);(text,tokens)}))
}
fn source_metadata<'a>(row:&'a Value,hash:&str)->Result<Option<&'a Value>>{
    let Some(actual)=row["fields"].get("artwork_metadata")else{return Ok(None)};
    let receipt=row["preparation"].as_array().into_iter().flatten().filter(|r|r["operation"]=="acquire/prepare/native-record"&&
        r["fields"]["artwork_metadata"]=="/native").count();
    let source=&actual["payload"]["source"];
    if receipt!=1||actual["type"]!="acquisition:source-metadata"||actual["payload"]["schema"]!="asterion.nexus-source-metadata/1"||
        actual["payload"]["epistemic"]!="observed"||actual["payload"]["claimsCanonicalTruth"]!=false||
        source["contract"]!="asterion.nexus-corpus/1"||source["originalSha256"]!=hash{
        return Err("E_EVIDENCE: Artwork source labels must come from the actual same-original Nexus metadata record".into());
    }
    Ok(Some(source))
}
fn metadata_direction(row:&Value,hash:&str,architecture:&Value,graph:&Value,b:&mut Budget<'_>)->Result<Option<(Value,Value)>>{
    let Some(source)=source_metadata(row,hash)?else{return Ok(None)};
    let terms=observed_terms(source,b)?;
    if terms.is_empty(){return Ok(None);}
    let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
    let capacity=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual Artwork brief capacity")? as usize;
    let Some((text,ids))=fit_literal(&terms,&tokenizer,capacity,b)?else{return Ok(None)};
    let proof=operative::digest_metered("artwork-observed-literal-direction",&json!({"original":hash,"literal":text,"metadata":source["metadataRevision"]}),&mut |n|b.charge(n,0))?;
    Ok(Some((json!({"shape":[1,capacity],"dtype":"int32","values":ids}),json!({"schema":"asterion.observed-artwork-direction/1",
        "originalSha256":hash,"metadataRevision":source["metadataRevision"],"literalDigest":proof,"claimsCanonicalTruth":false}))))
}
/// Literal conditioning shares the observed metadata vocabulary used by
/// learned flow; actual selected Knowledge labels guide its proposal, while
/// all geometry, relationships and numerical values remain typed native
/// construction. No free-text user prompt or inferred tag is introduced.
fn ordinary_terms(context:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut terms=Vec::new();let mut seen=std::collections::BTreeSet::new();
    let mut add=|category:&str,value:&Value,b:&mut Budget<'_>|->Result<()>{
        let Some(text)=value.as_str().filter(|v|!v.trim().is_empty()&&!v.chars().any(char::is_control))else{return Ok(())};
        let item=format!("{category} {}",text.trim());b.charge(item.len()as u64+1,0)?;
        if seen.insert(item.clone()){terms.push(item);}Ok(())
    };
    for row in context["characters"].as_array().into_iter().flatten(){
        b.branch()?;add("character",&row["id"],b)?;
    }
    // These are requested labels from signed Knowledge, not claims that a
    // selected artwork actually depicts any of them. Use the same literal
    // token convention as Library-tag learning so the acquired context
    // operates in a shared vocabulary, rather than a separate prompt dialect.
    for field in ["themeStudy","themeVersionLabel","styleStudy"]{
        b.branch()?;add("observed tag",&context[field],b)?;
    }
    // Authored scene tags are explicitly supplied semantic directions; do
    // not mine arbitrary scene strings, file names, or internal identifiers.
    for tag in context["scene"]["tags"].as_array().into_iter().flatten(){
        b.branch()?;add("observed tag",tag,b)?;
    }
    Ok(terms)
}
/// Versioned ordinary continuation retains every exact selected label;
/// it does not use the historical single-window fitting/truncation policy.
/// The serving page course measures it against the actual signed tokenizer.
pub(crate) fn ordinary_full_direction(context:&Value,program:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    let marker=&program["artworkCorpusFlowProjection"];
    if marker["schema"]!=PROJECTION&&marker["schema"]!=REALISTIC_PROJECTION{return Ok(None);}
    let terms=ordinary_terms(context,b)?;
    if terms.is_empty(){return Ok(if marker["allowUnlabeled"]==true{Some(String::new())}else{None});}
    let bytes=terms.iter().try_fold(0u64,|sum,v|sum.checked_add(v.len()as u64+2).ok_or("E_LIMIT: complete literal direction"))?;
    if bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete literal direction labels".into())}
    b.charge(bytes,0)?;Ok(Some(terms.join("; ")))
}
pub(crate) fn ordinary_direction(context:&Value,program:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    let marker=&program["artworkCorpusFlowProjection"];
    if marker["schema"]!=PROJECTION&&marker["schema"]!=REALISTIC_PROJECTION{return Ok(None);}
    let terms=ordinary_terms(context,b)?;
    let capacity=program["encoder"]["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: acquired Artwork context capacity")? as usize;
    if let Some((text,_))=fit_literal(&terms,&program["tokenizer"],capacity,b)?{return Ok(Some(text));}
    if marker["allowUnlabeled"]==true{return Ok(Some(String::new()));}
    Ok(None)
}
/// Modify only the one actual admitted sample after its transport cache is
/// closed, before the native optimizer receives the exact signed checkpoint.
pub(crate) fn derive(architecture:&Value,checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    let Some(config)=marker(architecture)?else{return Ok(0)};
    let stages=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual Artwork stages")?;
    let first=rows.keys().next().ok_or("E_EVIDENCE: actual Artwork sample")?.0.clone();
    if rows.keys().any(|(name,_)|name!=&first){return Err("E_INTEGRITY: detached Artwork batch crossed a native role boundary".into());}
    let stage=stages.iter().find(|r|r["name"]==first).ok_or("E_MODEL: actual Artwork stage")?;
    let role=operative::field(stage,"graph")?;
    if !matches!(role,"codec"|"image-flow"|"realistic-image-flow"|"native-conditioning")&&!(role=="analytic-drawing"&&config["selfSupervision"]["contours"]==true)&&!(role=="edit-localization"&&config["selfSupervision"]["regions"]==true){return Ok(0);}
    if role=="native-conditioning"&&rows.len()!=1{return Err("E_INTEGRITY: source-conditioned codec update needs its own generation".into());}
    let mut held=0u64;
    for ((name,ordinal),shared) in rows.iter_mut(){
        b.check()?;
        let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: completed Artwork sample batch")?;
        let taken=b.with_memory_cap(available,|b|derive_one(architecture,checked,checkpoint,store,name,*ordinal,shared,stage,config,maximum,b))?;
        held=held.checked_add(taken).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual detached Artwork sample batch")?;
    }
    Ok(held)
}
fn blank_brief(graph:&Value)->Result<Value>{
    let shape=owned_inference::integers(&graph["inputs"]["brief_tokens"]["shape"])?;
    let [1,capacity]=shape.as_slice()else{return Err("E_MODEL: literal blank Artwork brief extent".into());};
    if *capacity<2{return Err("E_MODEL: actual byte tokenizer BOS/EOS extent".into());}
    let mut labels=vec![0i32;*capacity];labels[0]=1;labels[1]=2;
    Ok(json!({"shape":shape,"dtype":"int32","values":labels}))
}
/// Query-only evaluator original has already been decoded by the
/// authorized native input reader and encoded by its actual signed accepted
/// codec. Independent heldout labels are not returned to the optimizer.
pub(crate) fn subject_localizer_review_course(codec:&str,original:&str,meta:&Value,observation:&Value,admission:&Value,media:&Tensor,valid:&Tensor,latent:&Tensor,b:&mut Budget<'_>)->Result<Option<Value>>{
    let identities=typed_observation::identities(meta,b)?;
    if identities.is_empty(){return Ok(None);}
    let visibility=actual_valid(media,valid)?;
    let Some(target)=reviewed_regions::localization_cells(meta,original,observation,&media.shape,&visibility,&latent.shape,&identities,b)?else{return Ok(None)};
    subject_localizer::course(codec,original,meta,observation,admission,latent,&identities,&target,b).map(Some)
}

/// Same frozen codec extraction for a separate authenticated construction
/// query. No active native acquisition window is opened or resurrected
/// when the ordinary numerical journal has already completed.
pub(crate) fn subject_localizer_imported_course(checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    original:&str,meta:&Value,observation:&Value,admission:&Value,media:&Tensor,valid:&Tensor,b:&mut Budget<'_>)->Result<Option<Value>>{
    let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual localizer image codec")?;
    let role=if checked.graphs.contains_key("image-flow"){"image-flow"}else{"realistic-image-flow"};
    let graph=checked.graphs.get(role).ok_or("E_MODEL: actual localizer flow")?;
    let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
    if media.shape!=owned_inference::integers(&codec["inputs"]["media"]["shape"])?{return Err("E_SHAPE: actual imported construction codec image".into());}
    let identities=typed_observation::identities(meta,b)?;
    if identities.is_empty(){return Ok(None);}
    let visibility=actual_valid(media,valid)?;
    let Some(target)=reviewed_regions::localization_cells(meta,original,observation,&media.shape,&visibility,&shape,&identities,b)?else{return Ok(None)};
    let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
    let identity=subject_localizer::checkpoint_codec(&program,checkpoint,b)?;
    let scratch=media.bytes()?.checked_mul(12).and_then(|v|v.checked_add(owned_inference::extent(&shape).ok()? as u64*32))
        .and_then(|v|v.checked_add(crate::native_program::value_bytes(&program,b.limits.memory_bytes,0).ok()?)).ok_or("E_LIMIT: actual imported localizer working extent")?;
    let remaining=b.limits.memory_bytes.checked_sub(scratch).ok_or("E_RESOURCE_EXHAUSTED: actual imported localizer workspace")?;
    let cancel=b.cancellation();let mut numeric=Numeric::new(remaining,b.limits.work.saturating_sub(b.work));let source=Acquired{saved:checkpoint,store};
    let result=crate::owned_artwork_flow::cached_encoder(&program,media,&source,checkpoint,store,&mut numeric,cancel);
    b.record_observed(numeric.work,0,false)?;
    subject_localizer::course(&identity,original,meta,observation,admission,&result?,&identities,&target,b).map(Some)
}

/// An independently authorized subject-localizer course consumes the
/// exact same prepared original and frozen acquired encoder used by ordinary
/// image-flow learning. Only full native-cell reviewed source support is
/// transported. The host retains this private course under its signed job
/// partition; it is not itself an accepted acquired image edition.
pub(crate) fn subject_localizer_course(checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,row:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let extent_field=if row["fields"].get("media_extent_valid").is_some(){"media_extent_valid"}else{"valid"};
    let hash=actual_image(row,"media",Some(extent_field))?;
    let Some(meta)=source_metadata(row,&hash)?else{return Ok(None)};
    let identities=typed_observation::identities(meta,b)?;
    if identities.is_empty(){return Ok(None);}
    let observed=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
        .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: exact localizer source observation")?;
    if observed["nativeWindowPreserved"]!=true{return Ok(None);}
    let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual localizer image codec")?;
    let role=if checked.graphs.contains_key("image-flow"){"image-flow"}else{"realistic-image-flow"};
    let graph=checked.graphs.get(role).ok_or("E_MODEL: actual localizer flow")?;
    let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
    let media=tensor_for(&row["fields"]["media"],&codec["inputs"]["media"])?;
    let valid=tensor_for(&row["fields"][extent_field],&Value::Null)?;
    let visibility=actual_valid(&media,&valid)?;
    let Some(target)=reviewed_regions::localization_cells(meta,&hash,observed,&media.shape,&visibility,&shape,&identities,b)?else{return Ok(None)};
    let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
    let identity=subject_localizer::checkpoint_codec(&program,checkpoint,b)?;
    let scratch=(media.bytes()?).checked_mul(12).and_then(|v|v.checked_add(owned_inference::extent(&shape).ok()? as u64*32))
        .and_then(|v|v.checked_add(crate::native_program::value_bytes(&program,b.limits.memory_bytes,0).ok()?)).ok_or("E_LIMIT: actual localizer course working extent")?;
    let remaining=b.limits.memory_bytes.checked_sub(scratch).ok_or("E_RESOURCE_EXHAUSTED: actual localizer course workspace")?;
    let cancel=b.cancellation();let mut numeric=Numeric::new(remaining,b.limits.work.saturating_sub(b.work));let source=Acquired{saved:checkpoint,store};
    let result=crate::owned_artwork_flow::cached_encoder(&program,&media,&source,checkpoint,store,&mut numeric,cancel);
    b.record_observed(numeric.work,0,false)?;
    let latent=result?;
    subject_localizer::course(&identity,&hash,meta,observed,row,&latent,&identities,&target,b).map(Some)
}

fn derive_one(architecture:&Value,checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    name:&str,ordinal:u64,shared:&mut Arc<Value>,stage:&Value,config:&Value,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    let role=operative::field(stage,"graph")?;
    if !matches!(role,"codec"|"image-flow"|"realistic-image-flow"|"native-conditioning")&&!(role=="analytic-drawing"&&config["selfSupervision"]["contours"]==true)&&!(role=="edit-localization"&&config["selfSupervision"]["regions"]==true){return Ok(0);}
    let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased acquired Artwork sample")?;
    // Retain already supplied genuine paired and analytic banks. Only
    // explicitly requested, otherwise unprovided roles derive observations.
    if (role=="analytic-drawing"&&row["fields"].get("tokens").is_some()&&row["fields"].get("targets").is_some())||
        (role=="edit-localization"&&row["fields"].get("image").is_some()&&row["fields"].get("editable").is_some()&&row["fields"].get("editable_valid").is_some()){
        return Ok(0);
    }
    let extent_field=if row["fields"].get("media_extent_valid").is_some(){"media_extent_valid"}else{"valid"};
    let hash=actual_image(row,"media",Some(extent_field))?;
    verify_role_scale(row,role,&hash,ordinal)?;
    if role=="codec"{exact_texture(row,&hash,architecture)?;}
    let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual Artwork codec")?;
    let shape=owned_inference::integers(&codec["inputs"]["media"]["shape"])?;
    let n=owned_inference::extent(&shape)?as u64;
    let scratch=n.checked_mul(if role=="codec"{96}else{40}).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: actual Artwork original and validity work")?;
    if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual Artwork source observations".into());}
    let mut media=tensor_for(&row["fields"]["media"],&codec["inputs"]["media"])?;
    let mut valid=tensor_for(&row["fields"][extent_field],&Value::Null)?;
    b.charge(n*8+1,0)?;
    let mut mask=actual_valid(&media,&valid)?;
    let mut additions=BTreeMap::new();let mut structure_additions=BTreeMap::<String,Value>::new();
    if role=="codec"{
        let detail_only=stage["objectives"].as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(|r|r["output"].as_str().is_some_and(stochastic_detail::detail_objective)));
        if config["selfSupervision"]["localDetail"]==LOCAL_DETAIL{
            let native=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
                .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: local Artwork detail original receipt")?;
            if native["nativeWindowPreserved"]==true&&native["textureConditioning"]["targetIsOriginal"]==true{
                let mut residual=tensor_for(&row["fields"]["texture_residual"],&Value::Null)?;
                let observed_texture_valid=tensor_for(&row["fields"]["texture_valid"],&Value::Null)?;
                let (mut weighted,mut proof)=local_detail_weights(&media,&mask,&residual,&observed_texture_valid,b)?;
                proof["originalSha256"]=json!(hash);proof["selectedWindow"]=native["selectedWindow"].clone();
                if config["selfSupervision"]["reviewedRegions"]==reviewed_regions::POLICY{
                    if let Some(metadata)=source_metadata(row,&hash)?{
                        if let Some(review)=reviewed_regions::prioritize(metadata,&hash,native,&media.shape,&mut weighted,b)?{proof["reviewedLocalSupport"]=review;}
                    }
                }
                // The raw prepared mask has already been authenticated and
                // checked against actual visibility. The live recipe now
                // derives soft support for the same signed objectives; no
                // caller can supply a replacement target or unseen pixel.
                // Transform only an actual local native tile, after resolving
                // original reviewed coordinates. Conditioning, text, overview
                // composition and source selection stay in original coordinates.
                if config["selfSupervision"]["orientedDetail"]==orientation::POLICY{
                    let epoch=native["selection"]["artworkVisitEpoch"].as_u64().unwrap_or(0);
                    let transform=orientation::Orientation::select(&media.shape,&hash,epoch)?;
                    let mut receipt=transform.receipt(&hash,epoch);
                    receipt["selectedWindow"]=native["selectedWindow"].clone();
                    if !transform.is_identity(){
                        let mut source=tensor_for(&row["fields"]["texture_source"],&Value::Null)?;
                        if source.shape!=media.shape{return Err("E_EVIDENCE: aligned oriented Artwork texture source".into());}
                        for values in [&mut media.values,&mut source.values,&mut residual.values,&mut weighted]{transform.apply(values,b)?;}
                        if config["selfSupervision"]["codecRadiance"]==codec_radiance::POLICY{transform.apply(&mut valid.values,b)?;}
                        row["fields"]["media"]=record(&media.shape,media.values.clone())?;
                        row["fields"]["texture_source"]=record(&media.shape,source.values)?;
                        row["fields"]["texture_residual"]=record(&media.shape,residual.values)?;
                    }
                    proof["orientedTrainingGrid"]=receipt;
                }
                row["fields"]["texture_valid"]=record(&media.shape,weighted.clone())?;
                row["artworkLocalDetail"]=proof;mask=weighted;
            }
        }
        if !detail_only{
        if let Some(packing)=architecture["source"]["imageProfile"].get("artworkDetailPacking").filter(|p|p.get("structureWeight").is_some()){
            for level in packing["levels"].as_array().ok_or("E_MODEL: actual Artwork structure scales")?{
                let f=level["factor"].as_u64().ok_or("E_MODEL: actual Artwork structure scale")? as usize;
                let (target,valid)=structure::targets(&media,&mask,f,b)?;
                let port=structure::port(f);
                structure_additions.insert(port.clone(),record(&target.shape,target.values)?);
                structure_additions.insert(format!("{port}_valid"),record(&valid.shape,valid.values)?);
            }
        }
        if let Some(packing)=architecture["source"]["imageProfile"].get("artworkDetailPacking").filter(|p|p.get("interiorWeight").is_some()){
            let f=interior::factor(packing)?.ok_or("E_MODEL: actual packed Artwork interior cell scale")?;
            let (target,valid)=interior::targets(&media,&mask,f,b)?;
            let port=interior::port(f);
            structure_additions.insert(port.clone(),record(&target.shape,target.values)?);
            structure_additions.insert(format!("{port}_valid"),record(&valid.shape,valid.values)?);
        }
        if config["selfSupervision"]["codecRadiance"]==codec_radiance::POLICY{
            let observed=radiance::targets(&media,&valid,b)?;
            additions.insert(radiance::EXTENT,record(&observed.extent.shape,observed.extent.values)?);
            for (port,target,coverage) in observed.outputs{structure_additions.insert(port.clone(),record(&target.shape,target.values)?);structure_additions.insert(format!("{port}_valid"),record(&coverage.shape,coverage.values)?);}
        }
        }
        if stochastic_detail::enabled(&architecture["source"]["imageProfile"]){
            let seed=json!({"schema":stochastic_detail::POLICY,"step":checkpoint["step"],"source":checkpoint["sourceRevision"],"stage":name,
                "original":hash,"ordinal":ordinal,"seed":checked.recipe["seed"]});
            let(state,t,velocity,support,radiance)=stochastic_detail::targets(codec,&media,&valid,&mask,&seed,b)?;
            additions.insert(stochastic_detail::STATE,record(&state.shape,state.values)?);
            additions.insert(stochastic_detail::TIME,record(&[1],vec![t])?);
            additions.insert(stochastic_detail::TARGET,record(&velocity.shape,velocity.values)?);

            let visible_samples=support.values.iter().filter(|v|**v>0.).count();
            row["artworkIndependentDetailObservation"]=json!({"schema":stochastic_detail::POLICY,"originalSha256":hash,
                "stateIsIndependentOriginalHighbandBridge":true,"allObservedSubcellPixelsUsed":true,"generatedTeacher":false,"actualVisibleHighbandSamples":visible_samples});
            if !radiance.is_empty(){
                for (name,values) in radiance{additions.insert(name,record(&values.shape,values.values)?);}
                row["artworkIndependentDetailObservation"]["radianceEndpoint"]=json!({"schema":stochastic_detail::RADIANCE_POLICY,
                    "actualOriginalLinearLightSubcellContrast":true,"alphaAndObservedExtentPreserved":true,"materialIdentityInferred":false});
            }
            if stochastic_detail::semantic(&architecture["source"]["imageProfile"]){
                let original=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
                    .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: actual semantic detail source")?;
                let (construction,whole,local)=if let Some(metadata)=source_metadata(row,&hash)?{
                    let (construction,proof)=typed_observation::construction_spatial(json!({}),metadata,&hash,original,&media.shape,&mask,b)?;
                    let local=if config["selfSupervision"]["orientedDetail"]==orientation::POLICY&&original["nativeWindowPreserved"]==true{
                        orientation::Orientation::select(&media.shape,&hash,original["selection"]["artworkVisitEpoch"].as_u64().unwrap_or(0))?.is_identity()
                    }else{true};
                    (construction,proof["wholeOriginal"]==true,local)
                }else{(json!({}),false,false)};
                // Ordinary untagged full source images can teach the
                // conditional fine field, without requiring independent
                // localized semantic labels. Partial native detail retains
                // its previous precise local context and ordinary highband.
                let ordinary_controls=if composition::enabled(&architecture["source"]["imageProfile"])&&typed_observation::whole(original)&&
                    (original["nativeWindowPreserved"]!=true||config["selfSupervision"]["orientedDetail"]!=orientation::POLICY||
                     orientation::Orientation::select(&media.shape,&hash,original["selection"]["artworkVisitEpoch"].as_u64().unwrap_or(0))?.is_identity()){
                        composition::observe(&media,&valid,b)?.map(|v|v.terms).unwrap_or_default()
                }else{Vec::new()};
                let position=if stochastic_detail::positioned(&architecture["source"]["imageProfile"])&&stochastic_detail::position_course(&seed)?{
                    // The RGB/validity transformation is exact. Transport
                    // its absolute cell footprint by the same permutation.
                    let oriented=if row["artworkLocalDetail"]["orientedTrainingGrid"].is_object(){
                        Some(orientation::Orientation::select(&media.shape,&hash,original["selection"]["artworkVisitEpoch"].as_u64().unwrap_or(0))?)
                    }else{None};
                    Some(stochastic_detail::training_position(codec,original,oriented)?)
                }else{None};
                let (features,semantic_support,_,position_support)=stochastic_detail::training_semantics_positioned(codec,&construction,whole,local,&ordinary_controls,position,b)?;
                let mut semantic_support=tensor_for(&semantic_support,&Value::Null)?;
                let area=semantic_support.values.len();
                if area==0||support.values.len()%area!=0||position.is_some()&&position_support.len()!=area{return Err("E_SHAPE: semantic detail exact target support".into());}
                let (mut active,mut positioned_cells)=(0usize,0usize);
                for i in 0..area{b.check()?;if semantic_support.values[i]>0.&&support.values.iter().skip(i).step_by(area).any(|v|*v>0.){active+=1;
                        if position_support.get(i)==Some(&true){positioned_cells+=1;}}
                    else{semantic_support.values[i]=0.;}}
                additions.insert(stochastic_detail::SEMANTIC,features);additions.insert(stochastic_detail::SEMANTIC_SUPPORT,record(&semantic_support.shape,semantic_support.values)?);
                let global_position=(positioned_cells>0).then(||json!({"schema":stochastic_detail::POSITION_POLICY,
                    "actualObservedPositionCells":positioned_cells,"sourceScale":original["artworkScale"],"originalSha256":hash,
                    "sourceWindow":original["window"],"exactOriginalPlane":true,"claimsCanonicalTruth":false}));
                row["artworkIndependentDetailObservation"]["semanticCondition"]=json!({"schema":stochastic_detail::SEMANTIC_POLICY,
                    "actualSourceCellsWithContext":active,"wholeOriginalContext":whole||!ordinary_controls.is_empty(),"unalignedLocalContextExcluded":!local,"originalTargetUnchanged":true});
                if let Some(position)=global_position{
                    row["artworkIndependentDetailObservation"]["semanticCondition"]["globalDetailPosition"]=position;
                }
                if !ordinary_controls.is_empty(){
                    row["artworkIndependentDetailObservation"]["ordinaryCompositionControls"]=json!({"schema":composition::POLICY,
                        "originalSha256":hash,"literalControls":ordinary_controls,"actualSupportedCells":active,
                        "claimsCanonicalTruth":false,"qualityAccepted":false});
                }
            }
            additions.insert(stochastic_detail::VALIDITY,record(&support.shape,support.values)?);
            if stochastic_detail::robust(&architecture["source"]["imageProfile"]){
                let gain=stochastic_detail::conditioning_gain(&seed)?;
                additions.insert(stochastic_detail::CONDITION_GAIN,record(&[1],vec![gain])?);
                row["artworkIndependentDetailObservation"]["conditioningCourse"]=json!({"schema":stochastic_detail::CONDITION_POLICY,
                    "conditionOnlyCoarseMix":gain,"actualOriginalTargetUnchanged":true,"generatedConditionMeasured":false});
            }
        }
        if !detail_only{
        additions.insert("media_valid",record(&media.shape,mask.clone())?);
        for (axis,port,vport) in [(2,"row_delta","row_delta_valid"),(3,"column_delta","column_delta_valid")]{
            let (delta,mask)=adjacent(&media,&mask,axis,b)?;
            additions.insert(port,delta);additions.insert(vport,mask);
        }
        }
    }else if matches!(role,"analytic-drawing"|"edit-localization"){
        let graph=checked.graphs.get(role).ok_or("E_MODEL: actual Artwork supervised graph")?;
        let seed=json!({"schema":PROJECTION,"step":checkpoint["step"],"stage":name,"ordinal":ordinal,"original":hash,"seed":checked.recipe["seed"]});
        let literal;
        if role=="edit-localization"{
            let intervention=crate::owned_artwork_intervention::region(&media,&valid,&seed,b)?;
            additions.insert("image",record(&intervention.source.shape,intervention.source.values)?);
            additions.insert("editable",record(&intervention.editable.shape,intervention.editable.values)?);
            additions.insert("editable_valid",record(&intervention.editable_valid.shape,intervention.editable_valid.values)?);
            literal=Some(format!("reconstruct observed region {} {}",intervention.observation["normalizedCenter"],intervention.observation["normalizedExtent"]));
            row["artworkIntervention"]=intervention.observation;
        }else{
            let observed=crate::owned_artwork_intervention::contour(&media,&valid,&seed,b)?;
            let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
            let cap=graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual drawing token capacity")?as usize;
            let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
            let c=b.cancellation();
            let tokens=crate::owned_decode::literal_observed_tokens(&serde_json::to_vec(&observed.command)?,&tokenizer,&mut numeric,c);
            b.record_observed(numeric.work,0,false)?;
            let ids=tokens?;
            if ids.len()<2||ids[0]!=1||*ids.last().unwrap()!=2||ids.len()-1>cap{return Err("E_MODEL: observed planar command needs its real signed token capacity".into());}
            let mut input=ids[..ids.len()-1].iter().map(|n|*n as i64).collect::<Vec<_>>();
            let mut targets=ids[1..].iter().map(|n|*n as i64).collect::<Vec<_>>();
            input.resize(cap,0);targets.resize(cap,-100);
            additions.insert("tokens",json!({"shape":[1,cap],"dtype":"int32","values":input}));
            additions.insert("targets",json!({"shape":[1,cap],"dtype":"int32","values":targets}));
            literal=Some(format!("observed stroke start {}",observed.observation["start"]));
            row["artworkContour"]=observed.observation;
        }
        if row["fields"].get("brief_tokens").is_none(){
            let terms=literal.into_iter().collect::<Vec<_>>();
            let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
            let capacity=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: original Artwork intervention context")? as usize;
            if let Some((_,ids))=fit_literal(&terms,&tokenizer,capacity,b)?{
                additions.insert("brief_tokens",json!({"shape":[1,capacity],"dtype":"int32","values":ids}));
            }else if let Some((brief,proof))=metadata_direction(row,&hash,architecture,graph,b)?{
                additions.insert("brief_tokens",brief);row["artworkDirection"]=proof;
            }else if config["allowUnlabeled"]==true{additions.insert("brief_tokens",blank_brief(graph)?);}
            else{return Err("E_EVIDENCE: actual observed Artwork intervention direction does not fit its signed context".into());}
        }
    }else{
        if checkpoint.is_null()||checkpoint["cursors"]["stage-0"].as_u64().unwrap_or(0)==0||checkpoint["step"].as_u64().unwrap_or(0)==0{
            return Err("E_INCOMPLETE: actual committed acquired codec required before Artwork flow targets".into());
        }
        let graph=checked.graphs.get(role).ok_or("E_MODEL: actual Artwork vector field")?;
        // Use the ordinary original's prepared whole frame, never a partial
        // detail crop incorrectly labeled as global composition. This also
        // works with no source metadata (unclassified Library artwork).
        let comp_course=if composition::enabled(&architecture["source"]["imageProfile"])&&
            row["fields"].get("brief_tokens").is_none(){
            let native=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
                .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: exact ordinary composition original")?;
            let observed=if typed_observation::whole(native){composition::observe(&media,&valid,b)?}else{None};
            let tags=if let Some(source)=source_metadata(row,&hash)?{observed_terms(source,b)?}else{Vec::new()};
            // The seeded course changes both across the actual source
            // population and across incremental visits; it never relies on
            // a learned prediction as an independent target.
            let seed=json!({"schema":composition::POLICY,"checkpoint":checkpoint["step"],"stage":name,"ordinal":ordinal,"original":hash,"seed":checked.recipe["seed"]});
            let visit=typed_observation::ordinal(&seed)?;
            let course=composition::course(&tags,observed.as_ref(),visit,config["allowUnlabeled"]==true);
            Some((observed,course,visit))
        }else{None};
        let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
        let elements=owned_inference::extent(&shape)?as u64;
        let remaining=scratch.checked_add(elements.checked_mul(160).ok_or("E_LIMIT: actual Artwork coordinate allocation")?)
            .and_then(|v|v.checked_add(crate::native_program::value_bytes(codec,b.limits.memory_bytes,0).ok()?))
            .ok_or("E_LIMIT: actual Artwork codec and detached coordinate workspace")?;
        let numeric_bytes=b.limits.memory_bytes.checked_sub(remaining).ok_or("E_RESOURCE_EXHAUSTED: actual Artwork codec and detached coordinates")?;
        // Acquired parameters only; a signed graph cannot introduce a
        // latent target by providing caller-authored numeric supervision.
        let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
        let c=b.cancellation();let mut numeric=Numeric::new(numeric_bytes,b.limits.work.saturating_sub(b.work));
        let source=Acquired{saved:checkpoint,store};
        let outcome=(||{
            let latent=crate::owned_artwork_flow::cached_encoder(&program,&media,&source,checkpoint,store,&mut numeric,c)?;
            if latent.shape!=shape{return Err("E_MODEL: acquired Artwork target latent shape".into());}
            let seed=json!({"schema":PROJECTION,"source":checkpoint["sourceRevision"],"step":checkpoint["step"],"stage":name,"ordinal":ordinal,
                "original":hash,"seed":checked.recipe["seed"]});
            coordinates(latent,&seed,&mut numeric,c)
        })();
        b.record_observed(numeric.work,0,false)?;
        let(state,t,velocity)=outcome?;
        let latent_valid=latent_mask(&media,&valid,&shape,b)?;
        if coarse_velocity::enabled(&architecture["source"]["imageProfile"]){
            let support=tensor_for(&latent_valid,&Value::Null)?;
            let (support,target,coverage)=coarse_velocity::targets(graph,&velocity,&support,b)?;
            if fine_velocity::enabled(&architecture["source"]["imageProfile"]){
                let high=fine_velocity::targets(graph,&velocity,&target,b)?;
                additions.insert(fine_velocity::TARGET,record(&high.shape,high.values)?);
                row["artworkFineVelocityObservation"]=json!({"schema":fine_velocity::POLICY,"originalSha256":hash,"sharesActualCoarseOriginalSupport":true,"targetIsActualDetachedOriginalVelocity":true,"claimsCanonicalTruth":false});
            }
            additions.insert(coarse_velocity::SUPPORT,record(&support.shape,support.values)?);
            additions.insert(coarse_velocity::TARGET,record(&target.shape,target.values)?);
            additions.insert(coarse_velocity::VALIDITY,record(&coverage.shape,coverage.values)?);
            row["artworkCoarseVelocityObservation"]=json!({"schema":coarse_velocity::POLICY,"originalSha256":hash,"targetIsActualDetachedOriginalVelocity":true,"coarseExtent":target.shape,"claimsCanonicalTruth":false});
        }
        additions.insert("state",record(&shape,state.values)?);
        additions.insert("target_velocity",record(&shape,velocity.values)?);
        additions.insert("time",record(&[1],vec![t])?);
        additions.insert("latent_valid",latent_valid);
        if role=="native-conditioning"{
            if row["fields"].get("source").is_none()&&row["fields"].get("protected").is_none()&&config["selfSupervision"]["regions"]==true{
                let seed=json!({"schema":PROJECTION,"step":checkpoint["step"],"stage":name,"ordinal":ordinal,"original":hash,"seed":checked.recipe["seed"]});
                let scale=if config["selfSupervision"]["refinementSource"]==refinement::POLICY{refinement::select(&seed)?}else{None};
                let (source,protected,observation,construction)=if let Some(factor)=scale{
                    let intervention=if config["selfSupervision"]["spatialRefinementCourse"]==refinement::SPATIAL_POLICY&&refinement::spatial_selected(&seed)?{
                        refinement::spatial(&media,&valid,&mask,factor,&hash,&seed,b)?
                    }else{refinement::coarse(&media,&valid,&mask,factor,&hash,&seed,b)?};
                    let observed=&intervention.observation;
                    let construction=json!({"refinement":{"center":observed["normalizedCenter"],"extent":observed["normalizedExtent"],"originalObservedPixels":observed["observedPixels"],"originalReduction":factor},"operation":"same original coarse parent refinement"});
                    (intervention.source,intervention.protected,intervention.observation,construction)
                }else{
                    let intervention=crate::owned_artwork_intervention::region(&media,&valid,&seed,b)?;
                    let observed=&intervention.observation;
                    let construction=json!({"region":{"center":observed["normalizedCenter"],"extent":observed["normalizedExtent"],"selectedPixels":observed["selectedPixels"],"retainedPixels":observed["retainedPixels"]},"operation":"same original observed region reconstruction"});
                    (intervention.source,intervention.protected,intervention.observation,construction)
                };
                let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
                let mut typed=json!({});
                if matches!(config["selfSupervision"]["typedObservedFields"].as_str(),Some(typed_observation::POLICY|typed_observation::RELATIONAL_POLICY)){
                    let native=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
                        .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: exact typed Artwork original receipt")?;
                    let mut proof=json!({"schema":"asterion.artwork-observed-production-typed-fields/1","originalSha256":hash,"claimsCanonicalTruth":false,"state":"intervention-only"});
                    let mut construction=if let Some(source)=source_metadata(row,&hash)?{
                        let (observed,receipt)=if config["selfSupervision"]["reviewedSpatialFields"]==typed_observation::SPATIAL_POLICY{
                            typed_observation::construction_spatial(construction,source,&hash,native,&media.shape,&mask,b)?
                        }else{typed_observation::construction(construction,source,&hash,native,&media.shape,&mask,b)?};proof=receipt;observed
                    }else{construction};
                    if let Some((Some(measurement),course,_))=&comp_course{if course.observe_structure{
                        construction["scene"]["rasterComposition"]=measurement.fields.clone();
                        proof["ordinaryCompositionControls"]=json!(composition::POLICY);
                    }}
                    let profile=&architecture["source"]["imageProfile"];let ordinal=typed_observation::ordinal(&seed)?;
                    let(page,index,count)=if config["selfSupervision"]["typedObservedFields"]==typed_observation::RELATIONAL_POLICY{
                        let (page,index,count,bridges)=if config["selfSupervision"]["reviewedSpatialFields"]==typed_observation::SPATIAL_POLICY{
                            let (page,index,count,bridges,spatial)=crate::native_session::visual_spatial_selected_page(&construction,profile,&tokenizer["merges"],b,ordinal)?;
                            proof["reviewedSpatialFields"]=json!(typed_observation::SPATIAL_POLICY);proof["actualSpatialPages"]=json!(spatial);
                            proof["selectedSpatialCourse"]=json!(spatial>0&&ordinal&1==1);(page,index,count,bridges)
                        }else{crate::native_session::visual_relational_selected_page(&construction,profile,&tokenizer["merges"],ordinal,b)?};
                        proof["relationalPagePolicy"]=json!(typed_observation::RELATIONAL_POLICY);proof["actualBridgePages"]=json!(bridges);
                        proof["selectedBridgePage"]=json!(index>=count-bridges);(page,index,count)
                    }else{crate::native_session::visual_selected_page(&construction,profile,&tokenizer["merges"],ordinal,b)?};
                    if typed_observation::numeric_enabled(profile){proof["numericProjection"]=json!(typed_observation::NUMERIC_POLICY);}
                    if typed_observation::subject_enabled(profile){proof["subjectPartition"]=json!(typed_observation::SUBJECT_POLICY);}
                    typed=page;proof["selectedProductionPage"]=json!(index);proof["productionPages"]=json!(count);row["artworkTypedObservation"]=proof;
                }else{crate::native_session::visual_fields(&construction,&architecture["source"]["imageProfile"],&tokenizer["merges"],&mut typed,b)?;}
                for (key,value) in typed.as_object_mut().ok_or("E_INVARIANT: actual typed Artwork intervention")?.iter_mut(){
                    let key=match key.as_str(){"labels"=>"labels","fields"=>"fields","adjacency"=>"adjacency","valid"=>"valid",_=>return Err("E_INVARIANT: actual Artwork typed field".into())};
                    additions.insert(key,value.take());
                }
                additions.insert("source",record(&source.shape,source.values)?);
                additions.insert("protected",record(&protected.shape,protected.values)?);
                row["artworkIntervention"]=observation;
            }else{
                actual_image(row,"source",None)?;
                let original=tensor_for(&row["fields"]["source"],&codec["inputs"]["media"])?;
                let protected=tensor_for(&row["fields"]["protected"],&Value::Null)?;
                if original.shape!=media.shape||protected.shape!=media.shape||!protected.values.iter().any(|v|*v>0.)||
                    protected.values.iter().zip(original.values.iter().zip(&media.values)).any(|(m,(a,z))|!(0.0..=1.).contains(m)||(*m>0.&&a!=z)){
                    return Err("E_EVIDENCE: actual paired Artwork originals do not preserve their declared protected observations".into());
                }
            }
        }
        if foundation::role(role)&&foundation_context::enabled(&architecture["source"]["imageProfile"]){
            let native=row["preparation"].as_array().into_iter().flatten().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["sha256"]==hash)
                .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: exact Foundation typed original receipt")?;
            let mut proof=json!({"schema":foundation_context::POLICY,"originalSha256":hash,"claimsCanonicalTruth":false,"sourcePixelsFedToFlow":false});
            if typed_observation::numeric_enabled(&architecture["source"]["imageProfile"]){proof["numericProjection"]=json!(typed_observation::NUMERIC_POLICY);}
            if typed_observation::subject_enabled(&architecture["source"]["imageProfile"]){proof["subjectPartition"]=json!(typed_observation::SUBJECT_POLICY);}
            let mut construction=if comp_course.as_ref().is_some_and(|(_,course,_)|matches!(course.mode,"unconditioned"|"observed-composition")){
                json!({})
            }else if let Some(metadata)=source_metadata(row,&hash)?{
                let (observed,receipt)=typed_observation::construction_spatial(json!({}),metadata,&hash,native,&media.shape,&mask,b)?;
                proof["actualObservation"]=receipt;observed
            }else{json!({})};
            if let Some((Some(measurement),course,_))=&comp_course{if course.observe_structure{
                construction["scene"]["rasterComposition"]=measurement.fields.clone();
                proof["ordinaryCompositionControls"]=json!(composition::POLICY);
            }}
            let mut page=if construction.as_object().is_some_and(|m|!m.is_empty()){
                let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
                let seed=json!({"schema":foundation_context::POLICY,"step":checkpoint["step"],"stage":name,"ordinal":ordinal,"original":hash,"seed":checked.recipe["seed"]});
                let (page,index,count,bridges,spatial)=crate::native_session::visual_spatial_selected_page(&construction,&architecture["source"]["imageProfile"],&tokenizer["merges"],b,typed_observation::ordinal(&seed)?)?;
                proof["selectedProductionPage"]=json!(index);proof["productionPages"]=json!(count);proof["bridgePages"]=json!(bridges);proof["spatialPages"]=json!(spatial);page
            }else{proof["state"]=json!("no-observed-native-context");foundation_context::blank(graph,b)?};
            for port in foundation_context::PORTS{
                let value=page.get_mut(port).ok_or("E_INVARIANT: exact Foundation native context field")?.take();
                additions.insert(port,value);
            }
            row["artworkFoundationContext"]=proof;
        }
        if (role=="native-conditioning"&&config["selfSupervision"]["radiancePyramid"]==radiance::POLICY)||(foundation::role(role)&&config["selfSupervision"]["foundationEndpoint"]==foundation::POLICY){
            let observed=radiance::targets(&media,&valid,b)?;
            additions.insert(radiance::EXTENT,record(&observed.extent.shape,observed.extent.values)?);
            for (port,target,coverage) in observed.outputs{structure_additions.insert(port.clone(),record(&target.shape,target.values)?);structure_additions.insert(format!("{port}_valid"),record(&coverage.shape,coverage.values)?);}
        }
        if role=="native-conditioning"&&config["selfSupervision"]["refinementSource"]==refinement::POLICY{
            additions.insert(refinement::VALIDITY,record(&media.shape,mask)?);
        }else if foundation::role(role)&&config["selfSupervision"]["foundationEndpoint"]==foundation::POLICY{
            additions.insert(foundation::VALIDITY,record(&media.shape,mask)?);
        }
        if row["fields"].get("brief_tokens").is_none(){
            if let Some((measurement,course,visit))=comp_course{
                if course.terms.is_empty()&&(config["allowUnlabeled"]!=true||
                    (!foundation::role(role)&&row.get("artworkIntervention").is_none())){
                    return Err("E_EVIDENCE: actual composition course lacks authorized literal direction".into())
                }
                let tokenizer=crate::native_session::artwork_corpus_tokenizer(architecture,b)?;
                let capacity=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual composition literal capacity")?as usize;
                let literal=course.terms.join("; ");
                let (brief,selected)=crate::native_session::artwork_literal_training_page(&literal,&tokenizer,capacity,visit,b)?;
                additions.insert("brief_tokens",brief);
                let controls=if let Some(measured)=&measurement{composition::complete_controls(&literal,&selected,measured)?}else{Vec::new()};
                row["artworkDirection"]=json!({"schema":composition::POLICY,"mode":course.mode,"originalSha256":hash,
                    "actualMeasuredComposition":measurement.map(|v|v.fields),"completeObservedControlClauses":controls,"contextSelection":selected,
                    "sourcePixelTargetUnchanged":true,"claimsCanonicalTruth":false,"qualityAccepted":false});
            }else if let Some((brief,proof))=metadata_direction(row,&hash,architecture,graph,b)?{
                additions.insert("brief_tokens",brief);row["artworkDirection"]=proof;
            }else{
            if config["allowUnlabeled"]!=true||(!matches!(role,"image-flow"|"realistic-image-flow")&&row.get("artworkIntervention").is_none()){
                return Err("E_EVIDENCE: this Artwork conditioning role needs its actual source-bound observed direction".into());
            }
            additions.insert("brief_tokens",blank_brief(graph)?);
            }
        }
    }
    let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual prepared Artwork fields")?;
    fields.remove(extent_field);
    fields.remove("artwork_metadata");
    if matches!(role,"analytic-drawing"|"edit-localization")||(foundation::role(role)&&config["selfSupervision"]["foundationEndpoint"]!=foundation::POLICY){fields.remove("media");}
    for (key,value) in additions.into_iter().map(|(key,value)|(key.to_owned(),value)).chain(structure_additions){
        if fields.insert(key,value).is_some(){return Err("E_EVIDENCE: source-derived Artwork objective cannot be supplied by a corpus label".into());}
    }
    let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
    if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual completed Artwork curriculum sample exceeds its signed grant".into());}
    Ok(bytes)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn selected_theme_and_style_labels_reach_acquired_literal_context()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let selected=json!({"characters":[{"id":"actual-character"}],"themeStudy":"Tea", "themeVersionLabel":"Tea",
            "styleStudy":"Ink wash", "scene":{"tags":["garden","warm light"], "internal":"ignored"}});
        assert_eq!(ordinary_terms(&selected,&mut b)?,vec!["character actual-character","observed tag Tea","observed tag Ink wash","observed tag garden","observed tag warm light"]);
        Ok(())
    }
    #[test]
    fn native_conditioning_observes_overview_and_native_detail_by_original_and_epoch()->Result<()>{
        let policy=json!({"artworkVisitSchedule":"role-scale-rotation/2",
            "artworkRoleScales":{"native-conditioning":"mixed","image-flow":"overview","codec":"detail"}});
        assert_eq!(scheduled_role_scale(&policy,"native-conditioning",0,0)?,Some("overview"));
        assert_eq!(scheduled_role_scale(&policy,"native-conditioning",1,0)?,Some("detail"));
        assert_eq!(scheduled_role_scale(&policy,"native-conditioning",0,1)?,Some("detail"));
        assert_eq!(scheduled_role_scale(&policy,"native-conditioning",1,1)?,Some("overview"));
        assert_eq!(scheduled_role_scale(&policy,"image-flow",1,1)?,Some("overview"));
        assert_eq!(scheduled_role_scale(&policy,"codec",0,0)?,Some("detail"));
        let mut old=policy.clone();old["artworkVisitSchedule"]=json!("role-scale-rotation/1");
        assert!(scheduled_role_scale(&old,"native-conditioning",0,0).is_err());
        Ok(())
    }
    #[test]
    fn exact_cross_scale_codec_and_conditioning_share_both_views_without_extra_visits()->Result<()>{
        let policy=json!({"artworkVisitSchedule":"role-scale-rotation/3",
            "artworkRoleScales":{"native-conditioning":"mixed","image-flow":"overview","codec":"mixed","edit-localization":"detail"}});
        let hash="a".repeat(64);
        for ordinal in 0..24u64{for epoch in 0..10u64{
            let a=scheduled_role_scale(&policy,"codec",ordinal,epoch)?;
            let z=scheduled_role_scale(&policy,"native-conditioning",ordinal,epoch)?;
            assert_ne!(a,z);assert_ne!(a,scheduled_role_scale(&policy,"codec",ordinal,epoch+1)?);
            for role in ["codec","native-conditioning","image-flow","edit-localization"]{
                let mut selected=policy.clone();resolve_role_visit(&mut selected,role,ordinal,epoch)?;
                let expected=scheduled_role_scale(&policy,role,ordinal,epoch)?.unwrap();
                assert_eq!(selected["artworkScale"],expected);
                assert_eq!(selected["artworkVisitSchedule"],"role-scale-rotation/1");
                assert_eq!(selected["artworkResolvedSchedule"],"role-scale-rotation/3");
                if expected=="detail"&&matches!(role,"codec"|"native-conditioning"){assert_eq!(selected["artworkVisitEpoch"],epoch/2);}
                let mut row=json!({"preparation":[{"fields":{"media":"/media"},"sourceObservation":{
                    "sha256":hash,"selection":selected,"artworkScale":expected,
                    "nativeWindowPreserved":expected=="detail","selectedWindow":if expected=="overview"{0}else{2}}}]});
                verify_role_scale(&row,role,&hash,ordinal)?;
                row["preparation"][0]["sourceObservation"]["selection"]["artworkVisitSchedule"]=json!("role-scale-rotation/3");
                assert!(verify_role_scale(&row,role,&hash,ordinal).is_err());
            }
        }}Ok(())
    }
    #[test]
    fn role_scale_requires_actual_matching_decoded_original()->Result<()>{
        let hash="a".repeat(64);
        let mut row=json!({"preparation":[{"fields":{"media":"/media"},"sourceObservation":{
            "sha256":hash,"selection":{"artworkVisitSchedule":"role-scale-rotation/1",
                "artworkScale":"overview","artworkRoleScales":{"image-flow":"overview","codec":"detail"}},
            "artworkScale":"overview","nativeWindowPreserved":false,"selectedWindow":0}}]});
        verify_role_scale(&row,"image-flow",&hash,0)?;
        assert!(verify_role_scale(&row,"codec",&hash,0).is_err());
        row["preparation"][0]["sourceObservation"]["selectedWindow"]=json!(2);
        assert!(verify_role_scale(&row,"image-flow",&hash,0).is_err());
        row["preparation"][0]["sourceObservation"]["selection"]["artworkVisitSchedule"]=json!("per-corpus-epoch");
        verify_role_scale(&row,"image-flow",&hash,0)?; // previously signed mixed curriculum
        Ok(())
    }
    #[test]
    fn actual_source_support_excludes_padding_hidden_color_and_adjacent_missing_pixels()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut pixels=vec![0.;16];pixels[12]=1.;pixels[13]=-1.;pixels[14]=1.;pixels[15]=-1.;
        let media=Tensor::new(vec![1,4,2,2],pixels)?;
        let extent=Tensor::new(vec![1,4,2,2],vec![1.,1.,1.,0.].repeat(4))?;
        let valid=actual_valid(&media,&extent)?;
        assert_eq!(&valid[..4],&[1.,0.,1.,0.]);assert_eq!(&valid[12..],&[1.,1.,1.,0.]);
        let(_,horizontal)=adjacent(&media,&valid,3,&mut b)?;
        assert_eq!(horizontal["values"][0].as_f64(),Some(0.));
        assert_eq!(horizontal["values"][6].as_f64(),Some(1.));
        let mask=latent_mask(&media,&extent,&[1,2,1,1],&mut b)?;
        assert_eq!(mask["values"][0].as_f64(),Some(0.75));
        assert_eq!(mask["values"][1].as_f64(),Some(0.75));
        Ok(())
    }
}
