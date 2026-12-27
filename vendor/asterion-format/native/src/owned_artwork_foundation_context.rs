//! Foundation production consumes actual native construction pages, but the
//! historical acquisition graph masked every native construction slot.
//! Elect this exact retained-weight successor to teach the same production
//! graph on observed source-bound identity, scene and spatial relations
//! without any image-source input to the flow.
use crate::{Result,operative::Budget,owned_inference};
use serde_json::{json,Value};
use std::collections::{BTreeSet,BTreeMap};
use super::typed_observation;
pub(crate) const POLICY:&str="exact-observed-foundation-native-context/1";
pub(crate) const PORTS:[&str;4]=["labels","fields","adjacency","valid"];
pub(crate) fn enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["foundationNativeContext"]==POLICY
}
fn edge(i:usize)->String{format!("value/{i:08}")}
fn rows(g:&Value)->Result<&[Value]>{g["nodes"].as_array().map(Vec::as_slice).ok_or("E_MODEL: actual foundation construction graph".into())}
fn old_cut(g:&Value)->Result<usize>{rows(g)?.iter().position(|r|r["op"]=="conv"&&r["inputs"][1]=="parameter/input.weight").ok_or("E_MODEL: actual source-free foundation flow".into())}
fn typed_cut(g:&Value)->Result<usize>{rows(g)?.iter().position(|r|r["inputs"][0]=="source").ok_or("E_MODEL: actual native construction before source encoder".into())}
fn remap(w:&mut Value,aliases:&BTreeMap<String,String>)->Result<()>{
    let s=w.as_str().ok_or("E_MODEL: actual foundation operand")?;
    if let Some(v)=aliases.get(s){*w=json!(v);}
    else if s.starts_with("value/"){return Err("E_MODEL: unbound foundation construction wire".into());}Ok(())
}
fn graft(old:&Value,typed:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=rows(old)?;let z=rows(typed)?;let cut=old_cut(old)?;let native=typed_cut(typed)?;
    if cut<4||native<=cut||a[..cut-2]!=z[..cut-2]||old["inputs"].get("source").is_some()||
        a[cut-2]["op"]!="pad"||a[cut-1]["op"]!="pad"||z[native-2]["op"]!="concat"||z[native-1]["op"]!="concat"||
        a[cut-2]["shape"]!=z[native-2]["shape"]||a[cut-1]["shape"]!=z[native-1]["shape"]||
        a[cut-2]["inputs"][0]!=z[native-2]["inputs"][0]||a[cut-1]["inputs"][0]!=z[native-1]["inputs"][0]{
        return Err("E_MODEL: native foundation context requires the identical literal direction and context extent".into());
    }
    let mut next=old.clone();let mut result=z[..native].to_vec();
    for port in PORTS{
        if old["inputs"].get(port).is_some()||typed["inputs"].get(port).is_none(){return Err("E_MODEL: exact foundation typed input roster".into());}
        next["inputs"][port]=typed["inputs"][port].clone();
    }
    for (i,row) in result.iter().enumerate(){
        b.branch()?;if row["id"]!=edge(i){return Err("E_MODEL: canonical construction prefix".into());}
        for wire in row["inputs"].as_array().ok_or("E_MODEL: exact native context inputs")?{
            let name=wire.as_str().ok_or("E_MODEL: actual native context operand")?;
            if let Some(d)=typed["parameters"].get(name){
                if next["parameters"].get(name).is_some_and(|v|v!=d){return Err("E_MODEL: same acquired native context parameter".into());}
                next["parameters"][name]=d.clone();
            }else if name.starts_with("value/"){
                let index=name.strip_prefix("value/").and_then(|v|v.parse::<usize>().ok()).ok_or("E_MODEL: native context producer")?;
                if index>=i||name!=edge(index){return Err("E_MODEL: exact native context producer order".into());}
            }else if next["inputs"].get(name).is_none(){return Err("E_MODEL: native context cannot depend on original source pixels".into());}
        }
    }
    let mut aliases=BTreeMap::new();
    for i in 0..cut-2{aliases.insert(edge(i),edge(i));}
    aliases.insert(edge(cut-2),edge(native-2));aliases.insert(edge(cut-1),edge(native-1));
    for (i,row) in a.iter().enumerate().skip(cut){
        b.branch()?;if row["id"]!=edge(i){return Err("E_MODEL: canonical retained foundation body".into());}
        let mut node=row.clone();let id=edge(result.len());
        for wire in node["inputs"].as_array_mut().ok_or("E_MODEL: retained foundation body inputs")?{remap(wire,&aliases)?;}
        node["id"]=json!(id);aliases.insert(edge(i),id);result.push(node);
    }
    next["nodes"]=json!(result);
    for wire in next["outputs"].as_object_mut().ok_or("E_MODEL: exact foundation outputs")?.values_mut(){remap(wire,&aliases)?;}
    Ok(next)
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&old["architecture"];
    let role=match arch["profile"].as_str(){Some("E01")=>"image-flow",Some("E02")=>"realistic-image-flow",_=>return Ok(None)};
    let profile=&arch["source"]["imageProfile"];
    let policy=&profile["corpusFlowProjection"]["selfSupervision"];
    if policy["reviewedSpatialFields"]!=typed_observation::SPATIAL_POLICY||!super::foundation::enabled(profile)||policy.get("foundationNativeContext").is_some(){return Ok(None);}
    crate::native_session::verify_artwork_corpus_heads(arch,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual Foundation native context migration".into());}
    let graph=graft(&arch["programs"][role],&arch["programs"]["native-conditioning"],b)?;
    let mut next=old.clone();let a=&mut next["architecture"];
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["foundationNativeContext"]=json!(POLICY);
    a["programs"][role]=graph;
    for port in PORTS{
        let input=a["boundaries"]["native-conditioning"]["inputs"][port].clone();
        if input.is_null(){return Err("E_MODEL: acquired native context input boundary".into());}
        a["boundaries"][role]["inputs"][port]=input;
    }
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|r|r.iter_mut().find(|r|r["entry"]==role)).ok_or("E_MODEL: same foundation acquisition role")?;
    for port in PORTS{stage["inputs"][port]=json!(port);}
    crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;
    Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: native Foundation context changed existing learned body, objectives or optimizer".into());}
    Ok(BTreeSet::new())
}
/// No valid source observation means no native context, not a synthetic
/// unknown label or an inferred scene. Use the original signed graph's
/// zero mask and zero inputs, including adjacency.
pub(crate) fn blank(graph:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut out=json!({});for port in PORTS{
        let d=&graph["inputs"][port];let shape=owned_inference::integers(&d["shape"])?;
        let n=owned_inference::extent(&shape)?;b.charge(n as u64,0)?;
        if (n as u64).checked_mul(std::mem::size_of::<Value>()as u64).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual empty Foundation context".into());}
        out[port]=json!({"dtype":if port=="labels"{"int32"}else{"f32le"},"shape":shape,"values":vec![0;n]});
    }Ok(out)
}
#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn same_native_context_and_source_free_foundation_serving_body_survive_exact_successor()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for id in ["E01","E02"]{
            let mut old=super::super::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":typed_observation::RELATIONAL_POLICY,"reviewedSpatialFields":typed_observation::SPATIAL_POLICY});
            let old=super::super::foundation::construct(&old,&mut b)?.unwrap();
            let next=construct(&old,&mut b)?.unwrap();
            assert!(exact_successor(&old,&next,&mut b)?.is_empty());
            assert_eq!(old["architecture"]["parameters"],next["architecture"]["parameters"]);
            let role=if id=="E01"{"image-flow"}else{"realistic-image-flow"};
            let original=&old["architecture"]["programs"][role];let graph=&next["architecture"]["programs"][role];
            let typed=&next["architecture"]["programs"]["native-conditioning"];
            let cut=old_cut(graph)?;assert_eq!(rows(graph)?[..cut],rows(typed)?[..typed_cut(typed)?]);
            assert_eq!(rows(original)?[old_cut(original)?..].len(),rows(graph)?[cut..].len());
            assert!(graph["inputs"].get("source").is_none());
            assert!(rows(graph)?[cut..].iter().all(|n|n["inputs"].as_array().unwrap().iter().all(|v|v!="source")));
            let empty=blank(graph,&mut b)?;assert!(empty["valid"]["values"].as_array().unwrap().iter().all(|v|v==0));
            let mut changed=next.clone();
            changed["architecture"]["programs"][role]["nodes"][cut-2]["attrs"]["axis"]=json!(0);
            assert!(exact_successor(&old,&changed,&mut b).is_err());
            assert!(crate::native_session::verify_artwork_corpus_heads(&changed["architecture"],&mut b).is_err());
        }Ok(())
    }
}
