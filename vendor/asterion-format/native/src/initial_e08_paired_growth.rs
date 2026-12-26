//! Exact neutral E08 visual-pyramid growth mirrored in private raw teaching
//! and actual semantic production. The old projection/consumer identities,
//! semantic output ports, learned slots and optimizer provenance are retained.
use super::{json,Value,Budget,Result,exact};
use std::collections::{BTreeMap,BTreeSet};
use serde_json::Map;
pub(super) const PLAN:&str="asterion.e08-paired-visual-growth-plan/1";
pub(super) const RECORD:&str="asterion.e08-paired-visual-growth/1";
pub(super) const FIELD:&str="pairedVisualGrowth";
pub(super) const PREFIX:&str="parameter/visual_evolution.";
const RAW:&str="recognition.masked-visual";
const FULL:[&str;4]=["perception","native-observation","native-conditioning","observation-correction"];
#[derive(Clone)]struct Spec{id:String,f:usize,w:usize,d:usize}
fn spec(row:&Value)->Result<Spec>{
    exact(row,&["id","factor","width","depth"])?;
    let id=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=128&&s.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'-'|b'_'))).ok_or("E_MODEL: actual paired visual specialist identity")?.to_owned();
    let size=|k:&str|->Result<usize>{Ok(usize::try_from(row[k].as_u64().filter(|v|*v>0).ok_or("E_MODEL: positive paired visual specialist extent")?)?)};
    let r=Spec{id,f:size("factor")?,w:size("width")?,d:size("depth")?};if r.f<2||r.d<2{return Err("E_MODEL: actual paired spatial and deep specialization".into());}Ok(r)
}
fn elements(shape:&Value)->Result<u64>{shape.as_array().ok_or("E_MODEL: paired visual shape")?.iter().try_fold(1u64,|n,v|n.checked_mul(v.as_u64().filter(|v|*v>0).ok_or("E_MODEL: paired visual dimension")?).ok_or_else(||"E_LIMIT: actual paired visual extent".into()))}
fn roster(arch:&Value)->Result<Vec<Value>>{
    let Some(record)=arch["source"].get(FIELD)else{return Ok(vec![])};
    exact(record,&["schema","components","sharedParameterElements","behaviorAtInitialization","empiricallyQualified"])?;
    if record["schema"]!=RECORD||record["behaviorAtInitialization"]!="residual-identity-over-finite-operands"||record["empiricallyQualified"]!=false{return Err("E_MODEL: exact paired visual source growth".into());}
    let rows=record["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual paired visual specialist roster")?;
    let mut ids=BTreeSet::new();for row in rows{if !ids.insert(spec(row)?.id){return Err("E_MODEL: repeated paired visual specialist".into());}}Ok(rows.clone())
}
struct Branch{nodes:Vec<Value>,parameters:Map<String,Value>,output:String}
fn branch(s:&Spec,input:&str,c:usize,h:usize,w:usize,start:usize,b:&mut Budget<'_>)->Result<Branch>{
    if s.f>h.min(w){return Err("E_SHAPE: paired visual packed grid beyond actual feature".into())}
    let f=s.f;let width=s.w;let (hh,ww)=(h.div_ceil(f),w.div_ceil(f));
    let hp=hh.checked_mul(f).ok_or("E_LIMIT: paired visual padded height")?;let wp=ww.checked_mul(f).ok_or("E_LIMIT: paired visual padded width")?;
    let cells=hh.checked_mul(ww).ok_or("E_LIMIT: paired visual token count")?;
    let p=c.checked_mul(f).and_then(|n|n.checked_mul(f)).ok_or("E_LIMIT: paired visual packed channels")?;
    let prefix=format!("{PREFIX}{}.",s.id);let parameter=|suffix:&str|format!("{prefix}{suffix}");
    let mut parameters=Map::new();let mut add=|name:&str,shape:Value,init:Value|->Result<()>{b.branch()?;elements(&shape)?;
        if parameters.insert(parameter(name),json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":init})).is_some(){return Err("E_CONFLICT: repeated paired visual parameter".into());}Ok(())};
    add("base.norm",json!([p]),json!({"kind":"constant","value":1.0}))?;
    add("lift.weight",json!([width,p]),json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(p as f64)}))?;
    for i in 0..s.d-1{add(&format!("block.{i}.norm"),json!([width]),json!({"kind":"constant","value":1.0}))?;
        add(&format!("block.{i}.weight"),json!([width,width]),json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(width as f64*s.d as f64)}))?;}
    add("project.weight",json!([p,width]),json!({"kind":"constant","value":0.0}))?;
    let shape=json!([1,c,h,w]);let packed=json!([1,c,f,f,hh,ww]);let tokens=json!([1,cells,p]);let hidden=json!([1,cells,width]);
    let mut nodes=Vec::new();let mut node=|op:&str,inputs:Vec<String>,shape:Value,attrs:Value,b:&mut Budget<'_>|->Result<String>{b.branch()?;elements(&shape)?;
        let id=format!("value/{:08}",start.checked_add(nodes.len()).ok_or("E_LIMIT: paired visual graph ordinal")?);nodes.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));Ok(id)};
    let mut x=input.to_owned();
    if hp!=h||wp!=w{x=node("pad",vec![x],json!([1,c,hp,wp]),json!({"shape":[1,c,hp,wp],"start":[0,0,0,0]}),b)?;}
    x=node("reshape",vec![x],json!([1,c,hh,f,ww,f]),json!({"shape":[1,c,hh,f,ww,f]}),b)?;
    x=node("transpose",vec![x],packed.clone(),json!({"permutation":[0,1,3,5,2,4]}),b)?;
    x=node("reshape",vec![x],json!([1,p,cells]),json!({"shape":[1,p,cells]}),b)?;
    x=node("transpose",vec![x],tokens.clone(),json!({"permutation":[0,2,1]}),b)?;
    x=node("rms_norm",vec![x,parameter("base.norm")],tokens.clone(),json!({"epsilon":1e-6}),b)?;
    x=node("linear",vec![x,parameter("lift.weight")],hidden.clone(),json!({}),b)?;
    x=node("silu",vec![x],hidden.clone(),json!({}),b)?;
    for i in 0..s.d-1{let n=node("rms_norm",vec![x.clone(),parameter(&format!("block.{i}.norm"))],hidden.clone(),json!({"epsilon":1e-6}),b)?;
        let z=node("linear",vec![n,parameter(&format!("block.{i}.weight"))],hidden.clone(),json!({}),b)?;
        let z=node("silu",vec![z],hidden.clone(),json!({}),b)?;x=node("add",vec![x,z],hidden.clone(),json!({}),b)?;}
    x=node("linear",vec![x,parameter("project.weight")],tokens,json!({}),b)?;
    x=node("transpose",vec![x],json!([1,p,cells]),json!({"permutation":[0,2,1]}),b)?;
    x=node("reshape",vec![x],packed.clone(),json!({"shape":packed}),b)?;
    x=node("transpose",vec![x],json!([1,c,hh,f,ww,f]),json!({"permutation":[0,1,4,2,5,3]}),b)?;
    x=node("reshape",vec![x],json!([1,c,hp,wp]),json!({"shape":[1,c,hp,wp]}),b)?;
    if hp!=h||wp!=w{x=node("slice",vec![x],shape.clone(),json!({"shape":shape,"start":[0,0,0,0]}),b)?;}
    let output=node("add",vec![input.to_owned(),x],shape,json!({"optionalSpecialist":s.id}),b)?;
    Ok(Branch{nodes,parameters,output})
}
fn projection(arch:&Value)->Result<String>{
    let levels=arch["source"]["ownedArchitecture"]["codec_widths"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual E08 paired pyramid levels")?;
    Ok(format!("parameter/projections.{}.weight",levels.len()-1))
}
fn graphs(arch:&Value)->Result<Vec<&'static str>>{
    if arch["profile"]!="E08"{return Err("E_SCOPE: paired E08 visual growth".into());}
    let rows=arch["programs"].as_object().ok_or("E_MODEL: actual E08 graph roster")?;
    if rows.len()==1&&rows.contains_key(RAW){Ok(vec![RAW])}
    else if rows.len()==FULL.len()&&FULL.iter().all(|k|rows.contains_key(*k)){Ok(FULL.to_vec())}
    else{Err("E_MODEL: actual raw or full E08 shared pyramid".into())}
}
fn append_graph(graph:&mut Value,projection:&str,prior:Option<&str>,s:&Spec,b:&mut Budget<'_>)->Result<Map<String,Value>>{
    let rows=graph["nodes"].as_array().ok_or("E_MODEL: actual E08 paired graph nodes")?;
    if rows.iter().any(|r|r["attrs"]["optionalSpecialist"]==s.id){return Err("E_CONFLICT: existing actual visual specialty identity".into());}
    let mut candidates=rows.iter().enumerate().filter(|(_,r)|if let Some(id)=prior{r["attrs"]["optionalSpecialist"]==id}else{r["op"]=="conv"&&r["inputs"][1]==projection});
    let(index,anchor)=candidates.next().ok_or("E_MODEL: actual paired projection in every teaching graph")?;
    if candidates.next().is_some(){return Err("E_MODEL: ambiguous actual shared E08 projection or previous specialist".into())}
    let source=anchor["id"].as_str().ok_or("E_MODEL: paired visual feature identity")?.to_owned();
    let [1,c,h,w]:[usize;4]=serde_json::from_value(anchor["shape"].clone())? else{return Err("E_SHAPE: paired visual native pyramid feature".into())};
    let pos=index+1;let branch=branch(s,&source,c,h,w,pos,b)?;
    // Rewrite every old edge by canonical ordinal, never by approximate
    // equal shape. The old projection remains the base of the new residual.
    let mut rewritten=rows[..pos].to_vec();rewritten.extend(branch.nodes);
    let mut aliases=BTreeMap::from([(source,branch.output)]);
    for row in &rows[pos..]{let mut row=row.clone();let old=row["id"].as_str().ok_or("E_MODEL: previous visual graph edge")?.to_owned();
        let id=format!("value/{:08}",rewritten.len());row["id"]=json!(id);
        for input in row["inputs"].as_array_mut().ok_or("E_MODEL: previous visual graph operands")?{if let Some(z)=input.as_str().and_then(|k|aliases.get(k)){*input=json!(z);}}
        aliases.insert(old,id);rewritten.push(row);b.branch()?;
    }
    for output in graph["outputs"].as_object_mut().ok_or("E_MODEL: original E08 output roster")?.values_mut(){if let Some(z)=output.as_str().and_then(|k|aliases.get(k)){*output=json!(z);}}
    for(key,row)in &branch.parameters{graph["parameters"][key]=json!({"shape":row["shape"],"dtype":"f32le","owned_name":key.strip_prefix("parameter/").unwrap()});}
    graph["nodes"]=json!(rewritten);Ok(branch.parameters)
}
fn resource_limits(arch:&mut Value,b:&mut Budget<'_>)->Result<()>{
    let(mut nodes,mut local,mut tensor,mut total)=(0u64,0u64,0u64,0u64);
    for g in arch["programs"].as_object().ok_or("E_MODEL: actual paired visual graphs")?.values(){
        let rows=g["nodes"].as_array().ok_or("E_MODEL: actual paired visual nodes")?;let params=g["parameters"].as_object().ok_or("E_MODEL: actual paired visual parameters")?;
        nodes=nodes.max(rows.len()as u64);local=local.max(params.len()as u64);let mut sum=0u64;
        for row in g["inputs"].as_object().ok_or("E_MODEL: paired visual inputs")?.values().chain(params.values()).chain(rows){
            b.branch()?;let n=elements(&row["shape"])?;tensor=tensor.max(n);sum=sum.checked_add(n).ok_or("E_LIMIT: actual paired visual graph extent")?;
        }total=total.max(sum);
    }
    local=local.max(arch["parameters"].as_object().ok_or("E_MODEL: actual paired visual parameter bank")?.len()as u64);
    for(k,v)in[("maximum_nodes",nodes),("maximum_parameters",local),("maximum_tensor_elements",tensor),("maximum_total_elements",total)]{
        arch["limits"][k]=json!(v.max(arch["limits"][k].as_u64().ok_or("E_MODEL: actual previous E08 graph extent")?));
    }Ok(())
}
pub(super) fn construct(proposal:&Value,plan:&Value,b:&mut Budget<'_>)->Result<Value>{
    exact(plan,&["schema","components"])?;if plan["schema"]!=PLAN{return Err("E_MODEL: actual paired visual growth plan".into());}
    let added=plan["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual paired visual growth components")?;
    let bytes=crate::native_program::value_bytes(proposal,b.limits.memory_bytes,0)?;
    let estimated=added.iter().try_fold(bytes.checked_mul(4).ok_or("E_LIMIT: paired visual proposal metadata")?,|n,row|->Result<u64>{
        let s=spec(row)?;n.checked_add((s.d as u64).checked_mul(8192).ok_or("E_LIMIT: paired visual component metadata")?).ok_or_else(||"E_LIMIT: paired visual topology extent".into())})?;
    if estimated>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: actual paired visual proposal metadata".into());}
    let mut result=proposal.clone();let arch=&mut result["architecture"];
    let roles=graphs(arch)?;let projection=projection(arch)?;let mut existing=roster(arch)?;let mut ids=existing.iter().map(|r|r["id"].as_str().unwrap_or_default().to_owned()).collect::<BTreeSet<_>>();
    for row in added{let s=spec(row)?;if !ids.insert(s.id.clone()){return Err("E_CONFLICT: existing paired visual specialist identity".into());}
        let prior=existing.last().and_then(|r|r["id"].as_str());let mut shared=None;
        for role in &roles{let generated=append_graph(&mut arch["programs"][*role],&projection,prior,&s,b)?;
            if shared.as_ref().is_some_and(|old|old!=&generated){return Err("E_INCOMPATIBLE: actual raw and semantic shared visual feature dimensions".into());}
            shared=Some(generated);
        }
        for(key,value)in shared.ok_or("E_MODEL: actual paired visual parameter declarations")?{
            if arch["parameters"].get(&key).is_some(){return Err("E_CONFLICT: retained paired visual parameter identity".into());}
            arch["parameters"][&key]=value;arch["source"]["parameterNames"][&key]=json!(key.strip_prefix("parameter/").unwrap());
        }
        existing.push(row.clone());
    }
    let count=arch["parameters"].as_object().ok_or("E_MODEL: actual paired visual bank")?.iter().filter(|(k,_)|k.starts_with(PREFIX))
        .try_fold(0u64,|n,(_,row)|->Result<u64>{n.checked_add(elements(&row["shape"])?).ok_or_else(||"E_LIMIT: total paired visual capacity".into())})?;
    arch["source"][FIELD]=json!({"schema":RECORD,"components":existing,"sharedParameterElements":count,"behaviorAtInitialization":"residual-identity-over-finite-operands","empiricallyQualified":false});
    resource_limits(arch,b)?;
    if roles.len()>1{super::bootstrap_lower::validate_spatial_expansion(arch,b)?;}
    Ok(result)
}
pub(super) fn rebuilt_template(template:&Value,source:&Value,b:&mut Budget<'_>)->Result<Value>{
    if source.get(FIELD).is_none(){return Ok(template.clone())}
    let mut p=json!({"architecture":template["architecture"],"acquisition":{"stages":template["stages"]}});
    let components=source[FIELD]["components"].clone();p=construct(&p,&json!({"schema":PLAN,"components":components}),b)?;
    if p["architecture"]["source"][FIELD]!=source[FIELD]{return Err("E_MODEL: independently replayed complete paired visual source roster".into());}
    Ok(json!({"architecture":p["architecture"],"stages":p["acquisition"]["stages"]}))
}
/// A same-domain successor must be rebuilt from the authenticated predecessor;
/// new evidence, approval pins and job seed stay with the new request.
pub(super) fn transition(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<Option<(Value,BTreeSet<String>)>>{
    let a=&old["proposal"]["architecture"];let z=&new["proposal"]["architecture"];
    if a["source"].get(FIELD)==z["source"].get(FIELD){return Ok(None)}
    if a["profile"]!="E08"||z["profile"]!="E08"||graphs(a)?!=graphs(z)?{return Err("E_INCOMPATIBLE: paired visual growth must preserve raw or full source domain".into());}
    let before=roster(a)?;let after=roster(z)?;
    if !after.starts_with(&before)||after.len()<=before.len(){return Err("E_INCOMPATIBLE: retained paired visual specialist roster changed".into());}
    let plan=json!({"schema":PLAN,"components":&after[before.len()..]});let rebuilt=construct(&old["proposal"],&plan,b)?;
    let r=&rebuilt["architecture"];
    for field in ["programs","parameters","boundaries","limits","profile","kind","version"]{if r[field]!=z[field]{return Err("E_INCOMPATIBLE: independently rebuilt paired visual graph differs".into());}}
    for field in ["ownedArchitecture","parameterNames","recognitionCapacityTier","recognitionProfile","recognitionSupervision","acquisitionComponents","nativeEvolution",FIELD]{if r["source"][field]!=z["source"][field]{return Err("E_INCOMPATIBLE: actual paired visual source identity changed".into());}}
    if old["proposal"]["acquisition"]["stages"]!=new["proposal"]["acquisition"]["stages"]{return Err("E_INCOMPATIBLE: actual E08 paired growth teaching objectives changed".into());}
    let prior=a["parameters"].as_object().ok_or("E_MODEL: retained E08 parameters")?;let next=z["parameters"].as_object().ok_or("E_MODEL: evolved E08 parameters")?;
    let fresh=next.keys().filter(|k|!prior.contains_key(*k)).cloned().collect::<BTreeSet<_>>();
    if fresh.is_empty()||fresh.iter().any(|k|!k.starts_with(PREFIX))||prior.iter().any(|(k,v)|next.get(k)!=Some(v)){return Err("E_INCOMPATIBLE: existing E08 parameter identities changed".into());}
    let count=fresh.iter().try_fold(0u64,|n,k|->Result<u64>{n.checked_add(elements(&next[k]["shape"])?).ok_or_else(||"E_LIMIT: actual newly acquired paired visual capacity".into())})?;
    Ok(Some((json!({"schema":RECORD,"plan":plan,"newParameters":fresh,"newLearnedParameters":count,"qualityEvaluated":false}),fresh)))
}

/// Verify exact source roster and declared actual paired tensor count without
/// rebuilding the large signed proposal on every checkpoint inspection.
fn slot_names(row:&Spec)->BTreeSet<String>{
    let prefix=format!("{PREFIX}{}.",row.id);
    let mut keys=BTreeSet::from([format!("{prefix}base.norm"),format!("{prefix}lift.weight"),format!("{prefix}project.weight")]);
    for i in 0..row.d-1{keys.insert(format!("{prefix}block.{i}.norm"));keys.insert(format!("{prefix}block.{i}.weight"));}keys
}
pub(super) fn validate_record_roster(arch:&Value)->Result<()>{
    let rows=roster(arch)?;let params=arch["parameters"].as_object().ok_or("E_MODEL: actual paired visual source bank")?;
    let names=params.keys().filter(|k|k.starts_with(PREFIX)).cloned().collect::<BTreeSet<_>>();
    let expected=rows.iter().map(spec).collect::<Result<Vec<_>>>()?;
    let mut matched=BTreeSet::new();for row in expected{
        let prefix=format!("{PREFIX}{}.",row.id);
        let terminal=format!("{prefix}project.weight");
        if params.get(&terminal).ok_or("E_INTEGRITY: missing paired visual terminal")?["initializer"]!=json!({"kind":"constant","value":0.0}){return Err("E_INTEGRITY: neutral paired visual terminal declaration".into());}
        let actual=slot_names(&row);
        if actual.iter().any(|k|!names.contains(k)||!matched.insert(k.clone())){return Err("E_INTEGRITY: actual paired visual specialist slot roster".into());}
    }
    let count=matched.iter().try_fold(0u64,|n,k|->Result<u64>{n.checked_add(elements(&params[k]["shape"])?).ok_or_else(||"E_LIMIT: actual paired visual source count".into())})?;
    if names!=matched||(!rows.is_empty()&&arch["source"][FIELD]["sharedParameterElements"]!=count){return Err("E_INTEGRITY: actual paired visual source parameter count".into());}Ok(())
}
pub(super) fn check_record(record:&Value,request:&Value)->Result<BTreeSet<String>>{
    exact(record,&["schema","plan","newParameters","newLearnedParameters","qualityEvaluated"])?;
    let arch=&request["proposal"]["architecture"];validate_record_roster(arch)?;
    if request["profile"]!="E08"||record["schema"]!=RECORD||record["qualityEvaluated"]!=false||record["plan"]["schema"]!=PLAN{return Err("E_INTEGRITY: actual paired visual growth receipt".into());}
    let full=roster(arch)?;let added=record["plan"]["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: new paired visual source roster")?;
    if !full.ends_with(added){return Err("E_INTEGRITY: exact paired visual appended source roster".into());}
    let params=arch["parameters"].as_object().ok_or("E_MODEL: actual paired visual source bank")?;
    let mut fresh=BTreeSet::new();for row in added{fresh.extend(slot_names(&spec(row)?));}
    if fresh.iter().any(|k|!params.contains_key(k)){return Err("E_INTEGRITY: missing actual paired visual growth slot".into());}
    let count=fresh.iter().try_fold(0u64,|n,k|->Result<u64>{n.checked_add(elements(&params[k]["shape"])?).ok_or_else(||"E_LIMIT: actual newly acquired paired visual count".into())})?;
    if fresh.is_empty()||record["newParameters"]!=json!(fresh)||record["newLearnedParameters"]!=count{return Err("E_INTEGRITY: actual newly acquired paired visual parameter roster".into());}Ok(fresh)
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn historical_exact_pair_gains_real_shared_neutral_capacity_without_changing_old_slots()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let raw:Value=serde_json::from_str(include_str!("initial_visual_pretraining.json"))?;
        let full:Value=serde_json::from_str(include_str!("initial_recognition_historic.json"))?;
        let proposal=|a:&Value|json!({"architecture":a["architecture"],"acquisition":{"stages":a["stages"]}});
        let plan=json!({"schema":PLAN,"components":[{"id":"shared-0","factor":8,"width":4096,"depth":5}]});
        let raw_base=proposal(&raw);let full_base=proposal(&full);let raw_new=construct(&raw_base,&plan,&mut b)?;let full_new=construct(&full_base,&plan,&mut b)?;
        let prior=json!({"profile":"E08","proposal":raw_base});let next=json!({"profile":"E08","proposal":raw_new});
        let (migration,added)=transition(&prior,&next,&mut b)?.unwrap();assert_eq!(check_record(&migration,&next)?,added);
        let a=&next["proposal"]["architecture"];let z=&full_new["architecture"];
        assert_eq!(a["source"][FIELD],z["source"][FIELD]);assert_eq!(a["source"][FIELD]["sharedParameterElements"],75_514_880u64);
        assert_eq!(added.len(),11);for n in &added{assert_eq!(a["parameters"][n],z["parameters"][n]);}
        assert_eq!(a["parameters"]["parameter/visual_evolution.shared-0.project.weight"]["initializer"]["value"],0.0);
        for (k,v) in raw["architecture"]["parameters"].as_object().unwrap(){assert_eq!(a["parameters"][k],*v);}
        for (k,v) in full["architecture"]["parameters"].as_object().unwrap(){assert_eq!(z["parameters"][k],*v);}
        super::super::bootstrap_lower::validate_spatial_expansion(z,&mut b)?;
        let plan2=json!({"schema":PLAN,"components":[{"id":"shared-1","factor":4,"width":2048,"depth":3}]});
        let later=construct(&next["proposal"],&plan2,&mut b)?;let later=json!({"profile":"E08","proposal":later});
        assert!(transition(&next,&later,&mut b)?.is_some());
        let rebuilt=rebuilt_template(&raw,&later["proposal"]["architecture"]["source"],&mut b)?;
        assert_eq!(rebuilt["architecture"],later["proposal"]["architecture"]);
        let mut tampered=next.clone();tampered["proposal"]["architecture"]["programs"][RAW]["outputs"]["prediction"]=json!("bad");assert!(transition(&prior,&tampered,&mut b).is_err());
        Ok(())
    }
}
