//! Couple the actual learned subpixel decoder to the generative flow adjoint.
//! The decoder learned its own codec course; the ordinary codec pin keeps its
//! masters and optimizer fixed while the image fields learn to produce native
//! latent coordinates that this exact serving head can resolve. All targets
//! remain actual source-bound visible pixels and measured linear radiance.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use super::{latent_detail,foundation,refinement,radiance};
pub(crate) const POLICY:&str="exact-flow-original-latent-detail-endpoint/1";
pub(crate) const OUTPUT:&str="latent_detail_endpoint";
const RADIANCE_PREFIX:&str="latent_detail_";
const LIFT:&str="parameter/codec.latent_detail.lift.weight";
const PREFIX:&str="parameter/codec.latent_detail.";
pub(crate) fn enabled(profile:&Value)->bool{profile["corpusFlowProjection"]["selfSupervision"]["latentDetailEndpoint"]==POLICY}
pub(crate) fn is_port(row:&Value)->bool{row.as_str().is_some_and(|s|s==OUTPUT||s.starts_with("latent_detail_observed_radiance_"))}
fn rows(g:&Value)->Result<&Vec<Value>>{g["nodes"].as_array().ok_or("E_MODEL: actual flow detail teacher nodes".into())}
fn roles(a:&Value)->Option<[&'static str;2]>{Some([match a["profile"].as_str()?{"E01"=>"image-flow","E02"=>"realistic-image-flow",_=>return None},"native-conditioning"])}
fn prerequisites(p:&Value)->bool{latent_detail::enabled(p)&&foundation::enabled(p)&&radiance::enabled(p)&&
    p["corpusFlowProjection"]["selfSupervision"]["refinementSource"]==refinement::POLICY}
fn edge(i:usize)->String{format!("value/{i:08}")}
struct Teacher{nodes:Vec<Value>,parameters:BTreeMap<String,Value>,outputs:BTreeMap<String,Value>,objectives:Vec<Value>}
fn teacher(role:&str,g:&Value,codec:&Value,start:usize,b:&mut Budget<'_>)->Result<Teacher>{
    let (first,end,original_latent,original_base,original_output)=latent_detail::serving_cut(codec)?;
    let nodes=rows(g)?;
    let dec=nodes.iter().position(|r|r["op"]=="conv"&&r["inputs"][1]=="parameter/codec.decoder.0.weight").ok_or("E_MODEL: actual flow endpoint decoder cut")?;
    let latent=nodes[dec]["inputs"][0].as_str().ok_or("E_MODEL: actual predicted latent endpoint")?;
    let base_port=if foundation::role(role){"foundation_endpoint"}else if role=="native-conditioning"{"protected_endpoint"}else{return Err("E_MODEL: actual detail flow role".into());};
    let base=g["outputs"][base_port].as_str().ok_or("E_MODEL: inherited flow endpoint decoder")?;
    let valid=if foundation::role(role){foundation::VALIDITY}else{refinement::VALIDITY};
    let base_shape=&codec["inputs"]["media"]["shape"];
    if dec==0||nodes[dec-1]["id"]!=latent||nodes[dec-1]["shape"]!=g["inputs"]["state"]["shape"]||
        nodes.iter().position(|r|r["id"]==base&&r["shape"]==*base_shape).is_none_or(|i|i>=start)||dec>=start{
        return Err("E_MODEL: actual composed flow latent and raster must precede detail teacher".into());
    }
    let mut aliases=BTreeMap::from([(original_latent,latent.to_owned()),(original_base,base.to_owned())]);
    let mut added=Vec::new();let mut parameters=BTreeMap::new();
    for row in rows(codec)?.get(first..end).ok_or("E_MODEL: actual acquired detail codec cut")?{
        b.branch()?;let mut next=row.clone();let id=edge(start.checked_add(added.len()).ok_or("E_LIMIT: flow detail node ordinal")?);
        for wire in next["inputs"].as_array_mut().ok_or("E_MODEL: exact flow detail operands")?{
            let name=wire.as_str().ok_or("E_MODEL: actual flow detail operand")?;
            if let Some(mapped)=aliases.get(name){*wire=json!(mapped);}
            else{
                let desc=codec["parameters"].get(name).filter(|_|name.starts_with(PREFIX)).ok_or("E_MODEL: flow detail cannot consume any original, target or unrelated hidden state")?;
                parameters.insert(name.to_owned(),desc.clone());
            }
        }
        if aliases.insert(row["id"].as_str().ok_or("E_MODEL: actual detail producer")?.into(),id.clone()).is_some(){return Err("E_MODEL: repeated detail producer".into());}
        next["id"]=json!(id);added.push(next);
    }
    let output=aliases.get(&original_output).ok_or("E_MODEL: actual mirrored learned detail raster")?.clone();
    let mut outputs=BTreeMap::from([(OUTPUT.to_owned(),json!(output))]);
    // Reuse the *same* measured original premultiplied-linear radiance fields
    // and observed extent, rather than re-decoding/preparing another source.
    let view=json!({"inputs":{"source":codec["inputs"]["media"]},"outputs":{"protected_endpoint":output}});
    let (radiance_nodes,radiance_ports)=radiance::suffix(&view,start+added.len(),b)?;
    let mut objectives=vec![json!({"kind":"l1","output":OUTPUT,"target":"media","validity":valid,"weight":0.5}),
        json!({"kind":"spatial_gradient","output":OUTPUT,"target":"media","validity":valid,"distance":1,"weight":0.25}),
        json!({"kind":"spatial_gradient","output":OUTPUT,"target":"media","validity":valid,"distance":2,"weight":0.125})];
    if role=="native-conditioning"{objectives.push(json!({"kind":"l1","output":OUTPUT,"target":"media","validity":"protected","weight":0.25}));}
    for(port,wire)in radiance_ports{
        let name=format!("{RADIANCE_PREFIX}{port}");
        let mut objective=radiance::objective(&port);objective["output"]=json!(name);objectives.push(objective);
        outputs.insert(name,json!(wire));
    }
    added.extend(radiance_nodes);
    Ok(Teacher{nodes:added,parameters,outputs,objectives})
}
/// Previous teacher verification still proves every earlier contiguous
/// suffix. This exact branch can appear before a subsequently appended coarse
/// or fine teacher or after both, keeping all ordinary future growth legal.
pub(crate) fn skip(profile:&Value,g:&Value,start:usize)->Result<usize>{
    if !enabled(profile){return Ok(start);}
    let rs=rows(g)?;
    if rs.get(start).is_none_or(|r|r["inputs"][1]!=LIFT){return Ok(start);}
    let last=rs.iter().enumerate().skip(start).filter(|(_,row)|g["outputs"].as_object().is_some_and(|m|m.iter().any(|(port,wire)|is_port(&json!(port))&&wire==&row["id"])))
        .map(|(i,_)|i).max().ok_or("E_MODEL: exact flow detail output boundary")?;
    Ok(last.checked_add(1).ok_or("E_LIMIT: flow detail teacher boundary")?)
}
pub(crate) fn output_count(profile:&Value,g:&Value)->usize{
    if enabled(profile){g["outputs"].as_object().map(|m|m.keys().filter(|k|is_port(&json!(k))).count()).unwrap_or(0)}else{0}
}
pub(crate) fn verify(a:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(roles)=roles(a)else{return Ok(())};let p=&a["source"]["imageProfile"];let codec=&a["programs"]["codec"];
    if enabled(p)&&!prerequisites(p){return Err("E_MODEL: actual enrolled detail flow requires original Foundation/refinement and acquired latent detail".into());}
    for role in roles{
        let g=&a["programs"][role];let actual=rows(g)?;
        let starts=actual.iter().enumerate().filter(|(_,row)|row["inputs"][1]==LIFT).map(|(i,_)|i).collect::<Vec<_>>();
        let params=g["parameters"].as_object().ok_or("E_MODEL: exact flow detail parameter roster")?;
        let outputs=g["outputs"].as_object().ok_or("E_MODEL: exact flow detail output roster")?;
        if !enabled(p){
            if !starts.is_empty()||params.keys().any(|k|k.starts_with(PREFIX))||outputs.keys().any(|k|is_port(&json!(k))){return Err("E_MODEL: undeclared acquired flow detail objective".into());}
            continue;
        }
        if starts.len()!=1{return Err("E_MODEL: exact one mirrored acquired flow detail decoder".into());}
        let start=starts[0];let expected=teacher(role,g,codec,start,b)?;
        if actual.get(start..start+expected.nodes.len())!=Some(expected.nodes.as_slice())||
            outputs.keys().filter(|k|is_port(&json!(k))).count()!=expected.outputs.len()||
            expected.outputs.iter().any(|(k,v)|outputs.get(k)!=Some(v))||
            expected.parameters.iter().any(|(k,v)|params.get(k)!=Some(v))||
            params.keys().any(|k|k.starts_with(PREFIX)&&!expected.parameters.contains_key(k))||
            skip(p,g,start)?!=start+expected.nodes.len(){
            return Err("E_MODEL: exact actual learned flow detail/radiance teacher".into());
        }
    }Ok(())
}
pub(crate) fn verify_objectives(p:&Value,role:&str,g:&Value,codec:&Value,stage:&Value,b:&mut Budget<'_>)->Result<()>{
    let actual=stage["objectives"].as_array().ok_or("E_MODEL: actual flow detail objectives")?;
    let count=actual.iter().filter(|r|is_port(&r["output"])).count();
    if !enabled(p){if count!=0{return Err("E_MODEL: undeclared acquired flow detail supervision".into());}return Ok(());}
    let start=rows(g)?.iter().position(|row|row["inputs"][1]==LIFT).ok_or("E_MODEL: exact flow detail teacher start")?;
    let mut expected=teacher(role,g,codec,start,b)?.objectives;
    for o in &mut expected{for key in ["target","validity"]{o[key]=json!(format!("/{}",o[key].as_str().ok_or("E_MODEL: exact original detail target")?));}}
    if count!=expected.len()||expected.iter().any(|r|actual.iter().filter(|v|*v==r).count()!=1){return Err("E_MODEL: exact same-original flow detail target binding".into());}Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let Some(roles)=roles(a)else{return Ok(None)};
    let p=&a["source"]["imageProfile"];if !prerequisites(p)||p["corpusFlowProjection"]["selfSupervision"].get("latentDetailEndpoint").is_some(){return Ok(None);}
    verify(a,b)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let bytes=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if bytes.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact flow detail teacher metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];let id=a["profile"].as_str().ok_or("E_MODEL: actual flow detail profile")?.to_owned();
    let mut courses=BTreeMap::new();
    for role in roles{
        let source=&old["architecture"]["programs"][role];let t=teacher(role,source,&old["architecture"]["programs"]["codec"],rows(source)?.len(),b)?;
        let graph=&mut a["programs"][role];graph["nodes"].as_array_mut().ok_or("E_MODEL: actual flow detail graph")?.extend(t.nodes);
        for(k,v)in t.parameters{
            if graph["parameters"].get(&k).is_some_and(|d|d!=&v){return Err("E_MODEL: exact shared latent detail parameters".into());}
            graph["parameters"][&k]=v;
        }
        let mut output=a["boundaries"]["codec"]["outputs"]["reconstruction"].clone();
        for(k,v)in t.outputs{
            a["programs"][role]["outputs"][&k]=v;
            output["semantic_id"]=json!(format!("asterion:{id}/{k}"));
            a["boundaries"][role]["outputs"][&k]=output.clone();
        }
        courses.insert(role,t.objectives);
    }
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["latentDetailEndpoint"]=json!(POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    for(role,objectives)in courses{next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["entry"]==role))
        .and_then(|r|r["objectives"].as_array_mut()).ok_or("E_MODEL: exact detail field curriculum")?.extend(objectives);}
    verify(&next["architecture"],b)?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: exact original flow detail teacher changed acquired graph or optimizer".into());}
    if old["architecture"]["parameters"]!=new["architecture"]["parameters"]{return Err("E_INCOMPATIBLE: flow detail teacher introduced independent weights".into());}
    Ok(BTreeSet::new())
}
/// Actual appended activations/forward work lower witness, not a claim that
/// complete flow training fits; normal native grant admission still applies.
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=&old["architecture"];let roles=roles(a).ok_or("E_MODEL: actual flow detail capacity")?;let codec=&a["programs"]["codec"];
    let bytes=|shape:&Value|->Result<u64>{let n=crate::owned_inference::extent(&crate::owned_inference::integers(shape)?)?;Ok(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: appended detail activation")?)};
    let mut max=0u64;let mut largest=0u64;let mut macs=0u64;
    for role in roles{let g=&a["programs"][role];let t=teacher(role,g,codec,rows(g)?.len(),b)?;let mut total=0u64;let mut mul=0u64;
        for row in t.nodes{let n=bytes(&row["shape"])?;total=total.checked_add(n).ok_or("E_LIMIT: exact appended detail activation total")?;largest=largest.max(n);
            if row["op"]=="conv"{let name=row["inputs"][1].as_str().ok_or("E_MODEL: actual flow detail convolution")?;
                let d=&t.parameters[name]["shape"];let dims=crate::owned_inference::integers(d)?;let fan=dims[1..].iter().try_fold(1u64,|s,v|s.checked_mul(*v as u64).ok_or("E_LIMIT: actual flow detail convolution fan"))?;
                mul=mul.checked_add((n/4).checked_mul(fan).ok_or("E_LIMIT: flow detail actual MAC")?).ok_or("E_LIMIT: flow detail actual MAC")?;
            }
        }max=max.max(total);macs=macs.max(mul);
    }
    Ok(json!({"schema":POLICY,"newParameters":0,"masterAndAdamBytes":0,"retainedAndRollbackBytes":0,"sumOfNewNodeF32Bytes":max,"largestNewNodeF32Bytes":largest,"newForwardDenseMultiplyAccumulates":macs,"fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn exact_dual_flow_detail_teacher_preserves_old_codec_and_future_hierarchy()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,branches:2_000_000,..Default::default()},&cancel);
        use crate::owned_artwork_corpus as lesson;
        for id in ["E01","E02"]{
            let mut old=lesson::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":lesson::typed_observation::RELATIONAL_POLICY,"reviewedSpatialFields":lesson::typed_observation::SPATIAL_POLICY});
            let old=lesson::interior::construct(&old,&mut b)?.unwrap();
            let old=lesson::codec_radiance::construct(&old,&mut b)?.unwrap();
            let old=refinement::construct(&old,&mut b)?.unwrap();
            let old=radiance::construct(&old,&mut b)?.unwrap();
            let old=foundation::construct(&old,&mut b)?.unwrap();
            let old=lesson::foundation_context::construct(&old,&mut b)?.unwrap();
            let old=latent_detail::construct(&old,&mut b)?.unwrap();
            let next=construct(&old,&mut b)?.unwrap();assert!(exact_successor(&old,&next,&mut b)?.is_empty());
            let before=&old["architecture"];let after=&next["architecture"];
            assert_eq!(before["parameters"],after["parameters"]);assert_eq!(before["programs"]["codec"],after["programs"]["codec"]);
            let roles=roles(after).unwrap();let p=&after["source"]["imageProfile"];
            for role in roles{
                let g=&after["programs"][role];let prior=&before["programs"][role];
                assert_eq!(rows(g)?.get(..rows(prior)?.len()),Some(rows(prior)?.as_slice()));
                assert_eq!(g["inputs"],prior["inputs"]);assert!(prior["outputs"].as_object().unwrap().iter().all(|(k,v)|g["outputs"][k]==*v));
                let t=teacher(role,g,&after["programs"]["codec"],rows(prior)?.len(),&mut b)?;
                assert_eq!(t.parameters.len(),4);
                assert!(t.parameters.keys().all(|k|k.starts_with(PREFIX)));
                let mut stage=next["acquisition"]["stages"].as_array().unwrap().iter().find(|v|v["entry"]==role).unwrap().clone();
                for row in stage["objectives"].as_array_mut().unwrap(){for k in ["target","validity"]{if let Some(v)=row[k].as_str(){row[k]=json!(format!("/{v}"));}}}
                verify_objectives(p,role,g,&after["programs"]["codec"],&stage,&mut b)?;
                let o=stage["objectives"].as_array_mut().unwrap().iter_mut().find(|r|r["output"]==OUTPUT).unwrap();o["target"]=json!("/invented");
                assert!(verify_objectives(p,role,g,&after["programs"]["codec"],&stage,&mut b).is_err());
            }
            let mut tamper=next.clone();tamper["architecture"]["programs"][roles[0]]["nodes"][rows(&before["programs"][roles[0]])?.len()]["inputs"][0]=json!("state");
            assert!(crate::native_session::verify_artwork_corpus_heads(&tamper["architecture"],&mut b).is_err());
            let scene=lesson::scene_grid::construct(&next,&mut b)?.unwrap();
            let coarse=lesson::coarse_velocity::construct(&scene,&mut b)?.unwrap();
            let fine=lesson::fine_velocity::construct(&coarse,&mut b)?.unwrap();
            verify(&fine["architecture"],&mut b)?;crate::native_session::verify_artwork_corpus_heads(&fine["architecture"],&mut b)?;
            // Also admit the independently legal opposite order, with all
            // hierarchy teachers before the identical detail decoder.
            let scene=lesson::scene_grid::construct(&old,&mut b)?.unwrap();
            let coarse=lesson::coarse_velocity::construct(&scene,&mut b)?.unwrap();
            let fine=lesson::fine_velocity::construct(&coarse,&mut b)?.unwrap();
            let after=construct(&fine,&mut b)?.unwrap();
            assert!(exact_successor(&fine,&after,&mut b)?.is_empty());
            assert_eq!(capacity(&old,&mut b)?["newParameters"],0);
        }Ok(())
    }
}
