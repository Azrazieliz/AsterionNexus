//! Teach the actual shared visual representation, not an auxiliary texture
//! head, to preserve observable premultiplied-linear light across scales.
//! All sibling flows can then use its frozen decoder without separately
//! relearning the same original radiance. No new parameter or material label.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use super::{radiance,interior};
pub(crate) const POLICY:&str="exact-shared-codec-radiance-pyramid/1";
pub(crate) fn enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["codecRadiance"]==POLICY
}
fn view(g:&Value)->Value{
    json!({"inputs":{"source":g["inputs"]["media"]},"outputs":{"protected_endpoint":g["outputs"]["reconstruction"]}})
}
fn rows(g:&Value)->Result<&Vec<Value>>{g["nodes"].as_array().ok_or_else(||"E_MODEL: actual shared codec nodes".into())}
fn base_end(profile:&Value,g:&Value)->Result<usize>{
    let f=interior::factor(&profile["artworkDetailPacking"])?.ok_or("E_MODEL: actual preceding interior teacher")?;
    let port=interior::port(f);let wire=g["outputs"][port].as_str().ok_or("E_MODEL: actual interior teacher output")?;
    rows(g)?.iter().position(|v|v["id"]==wire).map(|i|i+1).ok_or_else(||"E_MODEL: actual preceding interior teacher edge".into())
}
pub(crate) fn verify_tail(profile:&Value,g:&Value,start:usize,b:&mut Budget<'_>)->Result<()>{
    let rows=rows(g)?;
    let outputs=g["outputs"].as_object().ok_or("E_MODEL: actual codec outputs")?;
    let count=outputs.keys().filter(|k|k.starts_with("observed_radiance_")).count();
    if !enabled(profile){
        if start!=rows.len()||count!=0||g["inputs"].get(radiance::EXTENT).is_some(){return Err("E_MODEL: undeclared shared codec radiance teacher".into());}
        return Ok(());
    }
    let source=view(g);let (expected,ports)=radiance::suffix(&source,start,b)?;
    if rows.get(start..start+expected.len())!=Some(expected.as_slice())||count!=ports.len()||g["inputs"][radiance::EXTENT]!=radiance::extent_descriptor(&source)?||
        ports.iter().any(|(port,wire)|g["outputs"][port]!=*wire){
        return Err("E_MODEL: actual shared codec radiance teacher graph".into());}
    super::latent_detail::verify_tail(profile,g,start+expected.len(),b)
}
pub(crate) fn verify_graph(profile:&Value,g:&Value,b:&mut Budget<'_>)->Result<()>{
    if enabled(profile){return verify_tail(profile,g,base_end(profile,g)?,b)}
    if g["outputs"].as_object().is_none_or(|m|m.keys().any(|k|k.starts_with("observed_radiance_")))||g["inputs"].get(radiance::EXTENT).is_some(){
        return Err("E_MODEL: undeclared shared codec radiance output".into());
    }Ok(())
}
pub(crate) fn verify_objectives(profile:&Value,g:&Value,stage:&Value,b:&mut Budget<'_>)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual shared codec objectives")?;
    let count=rows.iter().filter(|r|r["output"].as_str().is_some_and(|s|s.starts_with("observed_radiance_"))||r["target"].as_str().is_some_and(|s|s.starts_with("/observed_radiance_"))).count();
    if !enabled(profile){if count!=0||stage["inputs"].get(radiance::EXTENT).is_some(){return Err("E_MODEL: undeclared codec radiance loss".into());}return Ok(());}
    let (_,ports)=radiance::suffix(&view(g),base_end(profile,g)?,b)?;
    if count!=ports.len()||stage["inputs"][radiance::EXTENT]!=format!("/{}",radiance::EXTENT){return Err("E_MODEL: exact shared codec radiance objective roster".into());}
    for (port,_)in ports{let mut o=radiance::objective(&port);o["target"]=json!(format!("/{port}"));o["validity"]=json!(format!("/{port}_valid"));
        if rows.iter().filter(|v|**v==o).count()!=1{return Err("E_MODEL: exact same-original shared codec radiance target".into());}}
    Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02")){return Ok(None)}
    let profile=&a["source"]["imageProfile"];
    if profile["corpusFlowProjection"]["selfSupervision"]["regions"]!=true||profile["corpusFlowProjection"]["selfSupervision"].get("codecRadiance").is_some()||
        profile["artworkDetailPacking"].get("interiorWeight").is_none(){return Ok(None)}
    let g=&a["programs"]["codec"];verify_graph(profile,g,b)?;let end=base_end(profile,g)?;
    if end!=rows(g)?.len(){return Err("E_MODEL: exact prior shared codec teacher tail".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|v|v.checked_add(1<<20)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact shared codec teacher metadata".into());}
    let source=view(g);let (nodes,ports)=radiance::suffix(&source,end,b)?;
    let extent=radiance::extent_descriptor(&source)?;
    let mut next=old.clone();let arch=&mut next["architecture"];
    arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["codecRadiance"]=json!(POLICY);
    let g=&mut arch["programs"]["codec"];g["inputs"][radiance::EXTENT]=extent;
    g["nodes"].as_array_mut().ok_or("E_MODEL: actual codec teacher graph")?.extend(nodes);
    for (port,wire)in &ports{g["outputs"][port]=json!(wire);}
    let id=arch["profile"].as_str().ok_or("E_MODEL: actual codec profile")?.to_owned();
    let boundary=&mut arch["boundaries"]["codec"];let mut input=boundary["inputs"]["media"].clone();input["semantic_id"]=json!(format!("asterion:{id}/{}",radiance::EXTENT));boundary["inputs"][radiance::EXTENT]=input;
    let mut output=boundary["outputs"]["reconstruction"].clone();
    for(port,_)in &ports{output["semantic_id"]=json!(format!("asterion:{id}/{port}"));boundary["outputs"][port]=output.clone();}
    arch["limits"]=super::packed_growth::exact_resource_limits(arch,&arch["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|r|r.iter_mut().find(|row|row["entry"]=="codec")).ok_or("E_MODEL: actual shared codec curriculum")?;
    stage["inputs"][radiance::EXTENT]=json!(radiance::EXTENT);
    for (port,_)in ports{stage["objectives"].as_array_mut().ok_or("E_MODEL: actual shared codec acquisition objectives")?.push(radiance::objective(&port));}
    Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: shared codec radiance changed prior graph, objectives or optimizer".into());}
    crate::native_session::verify_artwork_corpus_heads(&new["architecture"],b)?;
    Ok(BTreeSet::new())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn stage(p:&Value)->Value{
        let mut s=p["acquisition"]["stages"].as_array().unwrap().iter().find(|r|r["entry"]=="codec").unwrap().clone();
        for v in s["inputs"].as_object_mut().unwrap().values_mut(){*v=json!(format!("/{}",v.as_str().unwrap()));}
        for row in s["objectives"].as_array_mut().unwrap(){for k in ["target","validity"]{if let Some(v)=row[k].as_str(){row[k]=json!(format!("/{v}"));}}}
        s
    }
    #[test]fn codec_radiance_is_shared_base_supervision_and_remains_exact_after_packed_growth()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&stop);
        for id in ["E01","E02"]{
            let mut original=super::super::growth::seed_fixture(id)?;
            original["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let original=interior::construct(&original,&mut b)?.unwrap();
            let original=radiance::construct(&original,&mut b)?.unwrap();
            let original=super::super::foundation::construct(&original,&mut b)?.unwrap();
            let next=construct(&original,&mut b)?.unwrap();assert!(exact_successor(&original,&next,&mut b)?.is_empty());
            let a=&original["architecture"];let z=&next["architecture"];
            assert_eq!(a["parameters"],z["parameters"]);
            let old=&a["programs"]["codec"];let new=&z["programs"]["codec"];
            assert_eq!(new["nodes"][rows(old)?.len()]["inputs"][0],new["outputs"]["reconstruction"]);
            assert_ne!(new["outputs"]["reconstruction"],new["outputs"]["packed_texture_reconstruction"]);
            let profile=&z["source"]["imageProfile"];let s=stage(&next);
            crate::native_session::verify_artwork_corpus_texture(profile,new,&s,&mut b)?;
            verify_objectives(profile,new,&s,&mut b)?;
            let edited=super::super::packed_growth::construct(&next,&json!([{"id":"local-material","factor":16,"width":4096,"depth":13}]),&mut b)?;
            let az=&edited["architecture"];let g=&az["programs"]["codec"];let profile=&az["source"]["imageProfile"];
            assert_eq!(g["nodes"][base_end(profile,g)?]["inputs"][0],g["outputs"]["reconstruction"]);
            let s=stage(&edited);
            crate::native_session::verify_artwork_corpus_texture(profile,g,&s,&mut b)?;
            verify_objectives(profile,g,&s,&mut b)?;
            let mut tamper=edited.clone();tamper["architecture"]["programs"]["codec"]["nodes"][base_end(profile,g)?]["inputs"][0]=g["outputs"]["packed_texture_reconstruction"].clone();
            assert!(crate::native_session::verify_artwork_corpus_heads(&tamper["architecture"],&mut b).is_err());
        }Ok(())
    }
}
