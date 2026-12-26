//! Structural comparison for explicit packed-detail migration of an already
//! acquired E01/E02 corpus edition. It is not authorization and does not
//! allocate, copy or initialize a parameter. The caller separately admits the
//! exact old checkpoint, new source profile and operative numerical grant.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::BTreeSet;

const PREFIX:&str="parameter/codec.texture_detail.";
const PACKED_OUTPUTS:[&str;2]=["packed_texture_reconstruction","packed_texture_residual"];
fn equal_except(old:&Value,new:&Value,ignored:&[&str])->bool{
    let (Some(a),Some(z))=(old.as_object(),new.as_object())else{return false};
    a.iter().filter(|(k,_)|!ignored.contains(&k.as_str())).all(|(k,v)|z.get(k)==Some(v))&&
        z.keys().filter(|k|!ignored.contains(&k.as_str())).all(|k|a.contains_key(k))
}
fn optional_policy(old:&Value,new:&Value,key:&str,exact:&str)->bool{
    match old.get(key){Some(value)=>new.get(key)==Some(value),None=>new.get(key).is_none_or(|v|v==exact)}
}
fn image_profile_compatible(old:&Value,new:&Value)->bool{
    if new["artworkDetailPacking"]["schema"]!="asterion.artwork-packed-detail/1"||
        !equal_except(old,new,&["artworkDetailPacking","corpusFlowProjection"]){return false;}
    if let Some(before)=old.get("artworkDetailPacking"){
        let after=&new["artworkDetailPacking"];
        if before.get("structureWeight").is_some()||after["structureWeight"].as_f64().is_none_or(|v|!v.is_finite()||v<=0.)||
            !equal_except(before,after,&["structureWeight"]){return false;}
    }
    let a=&old["corpusFlowProjection"];let z=&new["corpusFlowProjection"];
    if !equal_except(a,z,&["stageWeights","selfSupervision"]){return false;}
    let a=&a["selfSupervision"];let z=&z["selfSupervision"];
    a==z||(equal_except(a,z,&["localDetail","reviewedRegions","orientedDetail"])&&
        optional_policy(a,z,"localDetail","observed-texture-residual-priority/1")&&
        optional_policy(a,z,"reviewedRegions","exact-owner-reviewed-region-priority/1")&&
        optional_policy(a,z,"orientedDetail","exact-observed-grid-dihedral/1")&&
        (z.get("reviewedRegions").is_none()&&z.get("orientedDetail").is_none()||z["localDetail"]=="observed-texture-residual-priority/1"))
}
fn additions(old:&Value,new:&Value,teacher_only:bool)->Result<BTreeSet<String>>{
    let a=old.as_object().ok_or("E_MODEL: previous packed migration parameter roster")?;
    let z=new.as_object().ok_or("E_MODEL: expanded packed migration parameter roster")?;
    if !a.iter().all(|(key,value)|z.get(key)==Some(value)){return Err("E_INCOMPATIBLE: an acquired image parameter changed identity, shape, initialization or policy".into());}
    let extra=z.keys().filter(|key|!a.contains_key(*key)).cloned().collect::<BTreeSet<_>>();
    if if teacher_only{!extra.is_empty()}else{extra.is_empty()||extra.iter().any(|key|!key.starts_with(PREFIX))||a.keys().any(|key|key.starts_with(PREFIX))}{
        return Err("E_INCOMPATIBLE: exact append-only packed Artwork specialist parameters".into());
    }
    Ok(extra)
}
fn extend_outputs(old:&Value,new:&Value,ports:&[String])->bool{
    let (Some(a),Some(z))=(old.as_object(),new.as_object())else{return false};
    a.iter().all(|(k,v)|z.get(k)==Some(v))&&z.len()==a.len()+ports.len()&&ports.iter().all(|k|!a.contains_key(k)&&z.contains_key(k))
}
fn teacher_ports(packing:&Value)->Result<Vec<String>>{
    if packing.get("structureWeight").is_none(){return Ok(vec![])}
    let levels=packing["levels"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual Artwork structure scales")?;
    levels.iter().map(|l|l["factor"].as_u64().filter(|v|*v>=2).map(|f|format!("packed_texture_structure_{f}")).ok_or_else(||"E_MODEL: Artwork structure scale".into())).collect()
}
fn stage_compatible(old:&Value,new:&Value,packing:&Value,teacher_only:bool,teachers:&[String])->bool{
    let (Some(a),Some(z))=(old.as_array(),new.as_array())else{return false};
    if a.len()!=z.len(){return false;}
    let mut codec=0;
    for (before,after) in a.iter().zip(z){
        if !equal_except(before,after,&["weight","objectives"]){return false;}
        if before["entry"]=="codec"{
            codec+=1;let (Some(before),Some(after))=(before["objectives"].as_array(),after["objectives"].as_array())else{return false};
            let mut expected=if teacher_only{vec![]}else{vec![json!({"kind":"l1","output":"packed_texture_reconstruction","target":"media","validity":"texture_valid","weight":packing["reconstructionWeight"]}),
                json!({"kind":"l1","output":"packed_texture_residual","target":"texture_residual","validity":"texture_valid","weight":packing["residualWeight"]})]};
            expected.extend(teachers.iter().map(|port|json!({"kind":"l1","output":port,"target":port,"validity":format!("{port}_valid"),"weight":packing["structureWeight"]})));
            if after.len()!=before.len()+expected.len()||!after.starts_with(before)||after[before.len()..]!=expected{return false;}
        }else if before["objectives"]!=after["objectives"]{return false;}
    }
    codec==1
}

/// Proof of append-only compatibility independent of optimizer/storage. Exact
/// learned slots, global graphs, native role boundaries, and source tokenizer
/// survive unchanged. The only new program suffix is subsequently validated
/// by the actual packed publication and same-original corpus admission.
pub(super) fn structural(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let a=&old["architecture"];let z=&new["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02"))||!equal_except(a,z,&["programs","parameters","boundaries","source"]){
        return Err("E_INCOMPATIBLE: packed Artwork migration preserves exact base profile and architecture limits".into());
    }
    let (before,after)=(&a["source"],&z["source"]);
    // New signed source/evidence routing and job seed are separate authority
    // decisions. Compare every remaining lineage field, including the actual
    // byte tokenizer/owned architecture and acquisition component identities.
    if !equal_except(before,after,&["namespace","revision","seed","evidence","objective","parameterNames","imageProfile"])||
        !image_profile_compatible(&before["imageProfile"],&after["imageProfile"]){
        return Err("E_INCOMPATIBLE: packed Artwork migration altered existing image or semantic lineage".into());
    }
    let teacher_only=before["imageProfile"].get("artworkDetailPacking").is_some();
    let packing=&after["imageProfile"]["artworkDetailPacking"];let teachers=teacher_ports(packing)?;
    let mut ports=if teacher_only{vec![]}else{PACKED_OUTPUTS.iter().map(|v|v.to_string()).collect::<Vec<_>>()};
    ports.extend(teachers.iter().cloned());
    let extra=additions(&a["parameters"],&z["parameters"],teacher_only)?;
    let (old_names,new_names)=(&before["parameterNames"],&after["parameterNames"]);
    if additions(old_names,new_names,teacher_only)?!=extra||extra.iter().any(|k|new_names[k].as_str()!=k.strip_prefix("parameter/")){
        return Err("E_INCOMPATIBLE: exact packed Artwork parameter identities".into());
    }
    for key in &extra{b.branch()?;b.charge(key.len()as u64,0)?;}
    let (old_programs,new_programs)=(&a["programs"],&z["programs"]);
    if !equal_except(old_programs,new_programs,&["codec"]){return Err("E_INCOMPATIBLE: packed migration altered global image, edit, or conditioning graphs".into());}
    let (old_codec,new_codec)=(&old_programs["codec"],&new_programs["codec"]);
    if !equal_except(old_codec,new_codec,&["nodes","parameters","outputs"])||additions(&old_codec["parameters"],&new_codec["parameters"],teacher_only)?!=extra||
        !extend_outputs(&old_codec["outputs"],&new_codec["outputs"],&ports){return Err("E_INCOMPATIBLE: packed migration altered original codec ports or parameters".into());}
    let (Some(old_nodes),Some(new_nodes))=(old_codec["nodes"].as_array(),new_codec["nodes"].as_array())else{return Err("E_MODEL: actual packed migration native graphs".into())};
    b.charge((old_nodes.len()+new_nodes.len())as u64,0)?;
    if new_nodes.len()<=old_nodes.len()||!new_nodes.starts_with(old_nodes){return Err("E_INCOMPATIBLE: packed specialist is not an exact appended codec graph".into());}
    // Existing output boundaries are immutable; the two new output roles
    // correspond exactly to the new learned reconstruction/residual outputs.
    let (old_bounds,new_bounds)=(&a["boundaries"],&z["boundaries"]);
    let (old_codec_bound,new_codec_bound)=(&old_bounds["codec"],&new_bounds["codec"]);
    if !equal_except(old_bounds,new_bounds,&["codec"])||!equal_except(old_codec_bound,new_codec_bound,&["outputs"])||
        !extend_outputs(&old_codec_bound["outputs"],&new_codec_bound["outputs"],&ports){return Err("E_INCOMPATIBLE: packed migration altered existing operative boundaries".into());}
    for port in ports{
        let contract=&new_codec_bound["outputs"][&port];
        if contract["native_type"]!="native:tensor"||contract["semantic_id"]!=format!("asterion:{}/{port}",a["profile"].as_str().unwrap_or("")){
            return Err("E_MODEL: exact newly admitted packed Artwork output role".into());
        }
    }
    let (before_plan,after_plan)=(&old["acquisition"],&new["acquisition"]);
    if !equal_except(before_plan,after_plan,&["steps","seed","checkpoint_every","maximum_sample_bytes","stages"])||
        !stage_compatible(&before_plan["stages"],&after_plan["stages"],packing,teacher_only,&teachers){
        return Err("E_INCOMPATIBLE: packed migration changed existing learning objectives or optimizer policy".into());
    }
    Ok(extra)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn proposals()->(Value,Value){
        let old=json!({"architecture":{"profile":"E01","version":1,"limits":{"maximum_nodes":400},"parameters":{"parameter/base":{"shape":[1]}},
            "programs":{"codec":{"inputs":{"media":{},"texture_source":{}},"parameters":{"parameter/base":{"shape":[1]}},"nodes":[{"id":"base"}],"outputs":{"reconstruction":"base"}},"image-flow":{"nodes":[{"id":"existing-flow"}]}},
            "boundaries":{"codec":{"inputs":{"media":{}},"outputs":{"reconstruction":{"native_type":"native:tensor"}}},"image-flow":{}},
            "source":{"namespace":"old","revision":"old","operation":"image","ownedArchitecture":{"profile":"E01"},"ownedAssets":{"tokenizer":{"merges":[]}},"parameterNames":{"parameter/base":"base"},
                "imageProfile":{"extent":[512,512],"artworkTextureCurriculum":{"scale":2},"corpusFlowProjection":{"selfSupervision":{"schema":"base","regions":true,"contours":true},"stageWeights":{"codec":1}}}}},
            "acquisition":{"steps":10,"seed":1,"device":"native","learning_rate":0.01,"stages":[{"entry":"codec","corpus":"artwork","weight":1,"inputs":{"media":"media"},"objectives":[{"kind":"l1","output":"reconstruction","target":"media"}]},{"entry":"image-flow","corpus":"artwork","weight":1,"objectives":[]}]}});
        let mut new=old.clone();let key="parameter/codec.texture_detail.2.out.weight";
        let arch=&mut new["architecture"];arch["parameters"][key]=json!({"shape":[1]});arch["programs"]["codec"]["parameters"][key]=json!({"shape":[1]});
        arch["source"]["parameterNames"][key]=json!(key.strip_prefix("parameter/").unwrap());arch["source"]["revision"]=json!("new");
        arch["source"]["imageProfile"]["artworkDetailPacking"]=json!({"schema":"asterion.artwork-packed-detail/1","reconstructionWeight":1.0,"residualWeight":0.5});
        arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["localDetail"]=json!("observed-texture-residual-priority/1");
        arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["reviewedRegions"]=json!("exact-owner-reviewed-region-priority/1");
        arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["orientedDetail"]=json!("exact-observed-grid-dihedral/1");
        for port in PACKED_OUTPUTS{arch["programs"]["codec"]["nodes"].as_array_mut().unwrap().push(json!({"id":port}));arch["programs"]["codec"]["outputs"][port]=json!(port);
            arch["boundaries"]["codec"]["outputs"][port]=json!({"semantic_id":format!("asterion:E01/{port}"),"native_type":"native:tensor"});}
        new["acquisition"]["steps"]=json!(20);new["acquisition"]["stages"][0]["weight"]=json!(5);
        for (port,target,weight) in [(PACKED_OUTPUTS[0],"media",1.0),(PACKED_OUTPUTS[1],"texture_residual",0.5)]{
            new["acquisition"]["stages"][0]["objectives"].as_array_mut().unwrap().push(json!({"kind":"l1","output":port,"target":target,"validity":"texture_valid","weight":weight}));
        }(old,new)
    }
    #[test]
    fn append_only_proof_never_mistakes_changed_base_or_objective_for_neutral_growth()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let (old,new)=proposals();let extra=structural(&old,&new,&mut b)?;assert_eq!(extra.len(),1);
        for pointer in ["/architecture/parameters/parameter~1base/shape/0","/architecture/programs/codec/nodes/0/id",
            "/architecture/programs/image-flow/nodes/0/id","/architecture/source/ownedAssets/tokenizer/merges",
            "/architecture/source/imageProfile/corpusFlowProjection/selfSupervision/regions","/architecture/source/imageProfile/corpusFlowProjection/selfSupervision/orientedDetail","/acquisition/stages/0/objectives/0/target",
            "/acquisition/stages/0/objectives/2/validity","/acquisition/learning_rate"]{
            let mut altered=new.clone();*altered.pointer_mut(pointer).unwrap()=json!("changed");assert!(structural(&old,&altered,&mut b).is_err(),"{pointer}");
        }
        Ok(())
    }
}
