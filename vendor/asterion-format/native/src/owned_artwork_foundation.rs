//! Observe original spatial composition through the very same acquired
//! decoder used by production. The existing rectified-flow velocity remains
//! the primary target; gradients of this auxiliary endpoint reach the flow
//! through the frozen shared decoder. No new parameter or material label.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use super::radiance;
pub(crate) const POLICY:&str="exact-observed-foundation-decoder/1";
pub(crate) const VALIDITY:&str="foundation_original_valid";
const ENDPOINT:&str="foundation_endpoint";
pub(crate) fn enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["foundationEndpoint"]==POLICY
}
pub(crate) fn role(role:&str)->bool{matches!(role,"image-flow"|"realistic-image-flow")}
fn edge(i:usize)->String{format!("value/{i:08}")}
fn rows(g:&Value)->Result<&Vec<Value>>{g["nodes"].as_array().ok_or_else(||"E_MODEL: actual foundation graph".into())}
fn output_end(g:&Value,port:&str)->Result<usize>{rows(g)?.iter().position(|v|v["id"]==g["outputs"][port]&&v["id"].is_string()).map(|i|i+1).ok_or_else(||"E_MODEL: actual foundation edge".into())}
fn view(g:&Value,codec:&Value,endpoint:&str)->Value{
    json!({"inputs":{"source":codec["inputs"]["media"]},"outputs":{"protected_endpoint":endpoint},"version":g["version"]})
}
struct Suffix{nodes:Vec<Value>,parameters:BTreeMap<String,Value>,outputs:BTreeMap<String,Value>,extent:Value}
fn suffix(g:&Value,codec:&Value,b:&mut Budget<'_>)->Result<Suffix>{
    let end=output_end(g,"velocity")?;
    let velocity=g["outputs"]["velocity"].as_str().ok_or("E_MODEL: foundation velocity")?;
    let state=&g["inputs"]["state"]["shape"];
    let mut nodes=vec![
        json!({"id":edge(end),"op":"constant","inputs":[],"shape":[1],"attrs":{"shape":[1],"values":[1]}}),
        json!({"id":edge(end+1),"op":"sub","inputs":[edge(end),"time"],"shape":[1],"attrs":{}}),
        json!({"id":edge(end+2),"op":"reshape","inputs":[edge(end+1)],"shape":[1,1,1,1],"attrs":{"shape":[1,1,1,1]}}),
        json!({"id":edge(end+3),"op":"mul","inputs":[edge(end+2),velocity],"shape":state,"attrs":{}}),
        json!({"id":edge(end+4),"op":"add","inputs":["state",edge(end+3)],"shape":state,"attrs":{}})];
    let codec_rows=rows(codec)?;
    let cut=codec_rows.iter().position(|r|r["op"]=="conv"&&r["inputs"][1]=="parameter/codec.decoder.0.weight").ok_or("E_MODEL: actual shared production decoder")?;
    let finish=output_end(codec,"reconstruction")?;
    if cut>=finish{return Err("E_MODEL: actual shared production decoder cut".into());}
    let first=codec_rows[cut]["inputs"][0].as_str().ok_or("E_MODEL: decoder latent")?;
    if cut==0||codec_rows[cut-1]["id"]!=first||codec_rows[cut-1]["shape"]!=*state{return Err("E_MODEL: foundation latent and actual decoder disagree".into());}
    let mut map=BTreeMap::from([(first.to_owned(),edge(end+4))]);
    let mut parameters=BTreeMap::new();
    for row in &codec_rows[cut..finish]{
        b.branch()?;let mut next=row.clone();let id=edge(end+nodes.len());
        let wires=next["inputs"].as_array_mut().ok_or("E_MODEL: exact shared decoder inputs")?;
        for entry in wires{
            let wire=entry.as_str().ok_or("E_MODEL: shared decoder wire")?;
            if let Some(x)=map.get(wire){*entry=json!(x);}else{
                let desc=codec["parameters"].get(wire).filter(|_|wire.starts_with("parameter/codec.decoder.")).ok_or("E_MODEL: decoder cannot consume unrelated acquired values")?;
                parameters.insert(wire.to_owned(),desc.clone());
            }
        }
        let old=row["id"].as_str().ok_or("E_MODEL: actual decoder producer")?;
        if map.insert(old.to_owned(),id.clone()).is_some(){return Err("E_MODEL: repeated shared decoder producer".into());}
        next["id"]=json!(id);nodes.push(next);
    }
    let endpoint=map.get(codec["outputs"]["reconstruction"].as_str().ok_or("E_MODEL: decoder raster")?).ok_or("E_MODEL: actual decoder output")?;
    let teacher=view(g,codec,endpoint);
    let extent=radiance::extent_descriptor(&teacher)?;
    let (radiance_rows,ports)=radiance::suffix(&teacher,end+nodes.len(),b)?;
    let mut outputs=BTreeMap::from([(ENDPOINT.to_owned(),json!(endpoint))]);
    for(port,wire)in ports{outputs.insert(port,json!(wire));}
    nodes.extend(radiance_rows);
    Ok(Suffix{nodes,parameters,outputs,extent})
}
fn objectives(s:&Suffix)->Vec<Value>{
    let mut a=vec![json!({"kind":"l1","output":ENDPOINT,"target":"media","validity":VALIDITY,"weight":0.5})];
    for port in s.outputs.keys().filter(|v|v.as_str()!=ENDPOINT){a.push(radiance::objective(port));}a
}
pub(crate) fn verify_graph(profile:&Value,g:&Value,codec:&Value,b:&mut Budget<'_>)->Result<()>{
    let end=output_end(g,"velocity")?;
    if !enabled(profile){
        if rows(g)?.len()!=end||g["outputs"].as_object().is_none_or(|v|v.len()!=1)||g["inputs"].get(radiance::EXTENT).is_some(){return Err("E_MODEL: undeclared foundation endpoint".into());}
        return Ok(());
    }
    let s=suffix(g,codec,b)?;
    let coarse=super::coarse_velocity::enabled(profile);
    if rows(g)?.get(end..end+s.nodes.len())!=Some(s.nodes.as_slice())||g["inputs"][radiance::EXTENT]!=s.extent||
        g["outputs"].as_object().is_none_or(|v|v.len()!=s.outputs.len()+1+usize::from(coarse)+usize::from(super::fine_velocity::enabled(profile))+super::flow_detail::output_count(profile,g))||
        s.outputs.iter().any(|(k,v)|g["outputs"][k]!=*v)||
        s.parameters.iter().any(|(k,v)|g["parameters"][k]!=*v){
        return Err("E_MODEL: actual exact shared foundation decoder teacher".into());
    }
    super::coarse_velocity::verify_tail(profile,g,end+s.nodes.len(),b)
}
pub(crate) fn verify_objectives(profile:&Value,g:&Value,codec:&Value,stage:&Value,b:&mut Budget<'_>)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: foundation objectives")?;
    let actual=rows.iter().filter(|r|r["output"]==ENDPOINT||r["output"].as_str().is_some_and(|v|v.starts_with("observed_radiance_")));
    if !enabled(profile){if actual.count()!=0||stage["inputs"].get(radiance::EXTENT).is_some(){return Err("E_MODEL: undeclared foundation curriculum".into());}return Ok(());}
    let s=suffix(g,codec,b)?;
    let mut expected=objectives(&s);
    for o in &mut expected{for k in ["target","validity"]{o[k]=json!(format!("/{}",o[k].as_str().ok_or("E_MODEL: foundation field")?));}}
    if stage["inputs"][radiance::EXTENT]!=format!("/{}",radiance::EXTENT)||actual.count()!=expected.len()||
        expected.iter().any(|o|rows.iter().filter(|r|*r==o).count()!=1){
        return Err("E_MODEL: exact foundation original objective binding".into());
    }
    Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    let role=match a["profile"].as_str(){Some("E01")=>"image-flow",Some("E02")=>"realistic-image-flow",_=>return Ok(None)};
    let profile=&a["source"]["imageProfile"];
    if profile["corpusFlowProjection"]["selfSupervision"]["regions"]!=true||profile["corpusFlowProjection"]["selfSupervision"].get("foundationEndpoint").is_some(){return Ok(None);}
    let g=&a["programs"][role];let codec=&a["programs"]["codec"];
    verify_graph(profile,g,codec,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|v|v.checked_add(1<<20)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact foundation teacher metadata".into());}
    let s=suffix(g,codec,b)?;let mut next=old.clone();let arch=&mut next["architecture"];
    arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["foundationEndpoint"]=json!(POLICY);
    let graph=&mut arch["programs"][role];
    graph["inputs"][radiance::EXTENT]=s.extent.clone();
    graph["nodes"].as_array_mut().ok_or("E_MODEL: foundation teacher graph")?.extend(s.nodes.clone());
    for (k,v)in &s.parameters{if graph["parameters"].get(k).is_some_and(|d|d!=v){return Err("E_MODEL: incompatible shared decoder parameter".into());}graph["parameters"][k]=v.clone();}
    for(k,v)in &s.outputs{graph["outputs"][k]=v.clone();}
    let profile_id=arch["profile"].as_str().ok_or("E_MODEL: foundation profile")?.to_owned();
    let mut input=arch["boundaries"]["codec"]["inputs"]["media"].clone();input["semantic_id"]=json!(format!("asterion:{profile_id}/{}",radiance::EXTENT));
    let mut output=arch["boundaries"]["codec"]["outputs"]["reconstruction"].clone();
    let boundary=&mut arch["boundaries"][role];boundary["inputs"][radiance::EXTENT]=input;
    for k in s.outputs.keys(){output["semantic_id"]=json!(format!("asterion:{profile_id}/{k}"));boundary["outputs"][k]=output.clone();}
    arch["limits"]=super::packed_growth::exact_resource_limits(arch,&arch["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|r|r.iter_mut().find(|row|row["entry"]==role)).ok_or("E_MODEL: actual foundation curriculum")?;
    stage["inputs"][radiance::EXTENT]=json!(radiance::EXTENT);
    stage["objectives"].as_array_mut().ok_or("E_MODEL: actual foundation acquisition objectives")?.extend(objectives(&s));
    Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: foundation original curriculum changed prior graph, objectives or optimizer".into());}
    crate::native_session::verify_artwork_corpus_heads(&new["architecture"],b)?;
    Ok(BTreeSet::new())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn exact_source_foundation_adds_only_existing_decoder_and_observed_teachers()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&stop);
        for id in ["E01","E02"]{
            let mut original=super::super::growth::seed_fixture(id)?;
            original["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let original=radiance::construct(&original,&mut b)?.unwrap();
            let next=construct(&original,&mut b)?.unwrap();
            assert!(exact_successor(&original,&next,&mut b)?.is_empty());
            let role=if id=="E01"{"image-flow"}else{"realistic-image-flow"};
            let a=&original["architecture"];let z=&next["architecture"];
            assert_eq!(a["parameters"],z["parameters"]);
            let old=&a["programs"][role];let new=&z["programs"][role];
            assert_eq!(rows(new)?.get(..rows(old)?.len()),Some(rows(old)?.as_slice()));
            assert_eq!(old["outputs"]["velocity"],new["outputs"]["velocity"]);
            for(k,v)in new["parameters"].as_object().unwrap(){
                assert!(old["parameters"].get(k).is_some_and(|p|p==v)||k.starts_with("parameter/codec.decoder.")&&a["programs"]["codec"]["parameters"][k]==*v);
            }
            let mut changed=next.clone();
            changed["architecture"]["programs"][role]["nodes"][rows(old)?.len()+3]["op"]=json!("add");
            assert!(exact_successor(&original,&changed,&mut b).is_err());
            assert!(crate::native_session::verify_artwork_corpus_heads(&changed["architecture"],&mut b).is_err());
        }Ok(())
    }
}

#[cfg(test)]
mod deep_specialist_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn actual_deep_specialist_preserves_foundation_and_conditioned_teacher_dependencies()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&stop);
        for id in ["E01","E02"]{
            let mut original=super::super::growth::seed_fixture(id)?;
            original["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let original=radiance::construct(&original,&mut b)?.unwrap();
            let original=construct(&original,&mut b)?.unwrap();
            let plan=super::super::growth::plan(&original,&json!([{"id":"global-local","width":4096,"depth":13}]),&mut b)?;
            let expanded=crate::native_session::rebuild_neutral_architecture(&original,&plan,&mut b)?;
            let fresh=super::super::growth::exact_successor(&original,&expanded,&expanded,&mut b)?;
            assert!(!fresh.is_empty());crate::native_session::verify_artwork_corpus_heads(&expanded["architecture"],&mut b)?;
            assert_eq!(original["acquisition"],expanded["acquisition"]);
            let role=if id=="E01"{"image-flow"}else{"realistic-image-flow"};
            let a=&expanded["architecture"];let g=&a["programs"][role];let end=output_end(g,"velocity")?;
            assert!(rows(g)?[..end].iter().any(|r|r["attrs"]["optionalSpecialist"]=="global-local"));
            assert!(rows(g)?[end..].iter().all(|r|r["attrs"].get("optionalSpecialist").is_none()));
            assert_eq!(rows(g)?[end+3]["inputs"][1],g["outputs"]["velocity"]);
            assert!(fresh.iter().all(|k|g["parameters"].get(k).is_some()));
        }Ok(())
    }
}
