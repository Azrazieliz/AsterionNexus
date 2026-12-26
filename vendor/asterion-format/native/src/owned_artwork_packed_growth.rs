//! Neutral independent deep texture specialists over the acquired packed
//! detail raster. The global encoder, flow coordinates, decoder and other
//! production heads never change. Optional terminal residuals allow exact
//! ancestor pruning before either parameter reads or numerical evaluation.
use crate::{Result,operative::Budget};
use serde_json::{json,Value,Map};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.artwork-packed-deep-growth/1";
const PREFIX:&str="parameter/codec.texture_detail.deep.";
#[derive(Clone)]
struct Spec{ id:String,f:usize,w:usize,d:usize }
fn specs(rows:&Value,h:usize,w:usize,b:&mut Budget<'_>)->Result<Vec<Spec>>{
    let rows=rows.as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual independent packed Artwork specialists")?;
    let mut ids=BTreeSet::new();let mut result=Vec::new();
    for row in rows{
        b.branch()?;
        if row.as_object().is_none_or(|m|m.len()!=4||m.keys().any(|k|!matches!(k.as_str(),"id"|"factor"|"width"|"depth"))){return Err("E_MODEL: exact packed Artwork deep specialist profile".into());}
        let id=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=128&&s.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
            .ok_or("E_MODEL: packed Artwork deep specialist identity")?.to_owned();
        let size=|k:&str|->Result<usize>{Ok(usize::try_from(row[k].as_u64().filter(|v|*v>0).ok_or("E_MODEL: packed Artwork deep specialist extent")?)?)};
        let spec=Spec{id:id.clone(),f:size("factor")?,w:size("width")?,d:size("depth")?};
        if !ids.insert(id)||spec.f<2||spec.f>h.min(w)||spec.d<2{return Err("E_MODEL: actual distinct packed scale and deep hidden transformations".into());}
        if (spec.d as u64).checked_mul(4096).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: packed deep topology metadata".into());}
        result.push(spec);
    }
    Ok(result)
}
fn extent(shape:&Value)->Result<u64>{
    shape.as_array().ok_or("E_SHAPE: actual packed deep extent")?.iter().try_fold(1u64,|size,axis|
        size.checked_mul(axis.as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual packed deep axis")?).ok_or_else(||"E_LIMIT: packed deep extent".into()))
}
fn raster(graph:&Value)->Result<(usize,usize,usize)>{
    let shape:Vec<usize>=serde_json::from_value(graph["inputs"]["texture_source"]["shape"].clone())?;
    match shape.as_slice(){[1,c,h,w] if matches!(c,3|4)&&*h>=2&&*w>=2=>Ok((*c,*h,*w)),_=>Err("E_SHAPE: actual packed Artwork raster".into())}
}
fn channels(c:usize,f:usize)->Result<usize>{c.checked_mul(f).and_then(|v|v.checked_mul(f)).ok_or_else(||"E_LIMIT: packed Artwork channels".into())}
fn descriptors(spec:&Spec,c:usize,b:&mut Budget<'_>)->Result<Map<String,Value>>{
    let p=channels(c,spec.f)?;let w=spec.w;let mut result=Map::new();let stem=format!("{PREFIX}{}.",spec.id);
    let mut add=|name:&str,shape:Value,init:Value|->Result<()>{
        b.branch()?;extent(&shape)?;let name=format!("{stem}{name}");
        if result.insert(name,json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":init})).is_some(){return Err("E_CONFLICT: repeated packed deep parameter".into());}Ok(())
    };
    add("base.norm",json!([p]),json!({"kind":"constant","value":1.0}))?;
    add("lift.weight",json!([w,p]),json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(p as f64)}))?;
    for layer in 0..spec.d-1{
        add(&format!("block.{layer}.norm"),json!([w]),json!({"kind":"constant","value":1.0}))?;
        add(&format!("block.{layer}.weight"),json!([w,w]),json!({"kind":"normal","mean":0.0,
            "standard_deviation":1.0/libm::sqrt(w as f64*spec.d as f64)}))?;
    }
    add("project.weight",json!([p,w]),json!({"kind":"constant","value":0.0}))?;
    Ok(result)
}
struct Branch{nodes:Vec<Value>,output:String,parameters:Map<String,Value>}
fn compile(spec:&Spec,media:&str,c:usize,h:usize,w:usize,start:usize,b:&mut Budget<'_>)->Result<Branch>{
    let f=spec.f;let p=channels(c,f)?;let hh=h.div_ceil(f);let ww=w.div_ceil(f);
    let hp=hh.checked_mul(f).ok_or("E_LIMIT: packed height")?;let wp=ww.checked_mul(f).ok_or("E_LIMIT: packed width")?;
    let cells=hh.checked_mul(ww).ok_or("E_LIMIT: packed cells")?;let width=spec.w;
    let shape=json!([1,c,h,w]);let packed=json!([1,c,f,f,hh,ww]);let tokens=json!([1,cells,p]);let hidden=json!([1,cells,width]);
    let params=descriptors(spec,c,b)?;let stem=format!("{PREFIX}{}.",spec.id);let parameter=|suffix:&str|format!("{stem}{suffix}");
    let mut nodes=Vec::new();
    let mut node=|op:&str,inputs:Vec<String>,shape:Value,attrs:Value,b:&mut Budget<'_>|->Result<String>{
        b.branch()?;extent(&shape)?;let pos=start.checked_add(nodes.len()).ok_or("E_LIMIT: deep packed node identity")?;
        let id=format!("value/{pos:08}");nodes.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let mut x=media.to_owned();
    if hp!=h||wp!=w{x=node("pad",vec![x],json!([1,c,hp,wp]),json!({"shape":[1,c,hp,wp],"start":[0,0,0,0]}),b)?;}
    x=node("reshape",vec![x],json!([1,c,hh,f,ww,f]),json!({"shape":[1,c,hh,f,ww,f]}),b)?;
    x=node("transpose",vec![x],packed.clone(),json!({"permutation":[0,1,3,5,2,4]}),b)?;
    x=node("reshape",vec![x],json!([1,p,cells]),json!({"shape":[1,p,cells]}),b)?;
    x=node("transpose",vec![x],tokens.clone(),json!({"permutation":[0,2,1]}),b)?;
    x=node("rms_norm",vec![x,parameter("base.norm")],tokens.clone(),json!({"epsilon":1e-6}),b)?;
    x=node("linear",vec![x,parameter("lift.weight")],hidden.clone(),json!({}),b)?;
    x=node("silu",vec![x],hidden.clone(),json!({}),b)?;
    for layer in 0..spec.d-1{
        let norm=node("rms_norm",vec![x.clone(),parameter(&format!("block.{layer}.norm"))],hidden.clone(),json!({"epsilon":1e-6}),b)?;
        let z=node("linear",vec![norm,parameter(&format!("block.{layer}.weight"))],hidden.clone(),json!({}),b)?;
        let z=node("silu",vec![z],hidden.clone(),json!({}),b)?;
        x=node("add",vec![x,z],hidden.clone(),json!({}),b)?;
    }
    x=node("linear",vec![x,parameter("project.weight")],tokens,json!({}),b)?;
    x=node("transpose",vec![x],json!([1,p,cells]),json!({"permutation":[0,2,1]}),b)?;
    x=node("reshape",vec![x],packed.clone(),json!({"shape":packed}),b)?;
    x=node("transpose",vec![x],json!([1,c,hh,f,ww,f]),json!({"permutation":[0,1,4,2,5,3]}),b)?;
    x=node("reshape",vec![x],json!([1,c,hp,wp]),json!({"shape":[1,c,hp,wp]}),b)?;
    if hp!=h||wp!=w{x=node("slice",vec![x],shape.clone(),json!({"shape":shape,"start":[0,0,0,0]}),b)?;}
    let output=node("add",vec![media.to_owned(),x],shape,json!({"optionalSpecialist":spec.id}),b)?;
    Ok(Branch{nodes,output,parameters:params})
}
fn graph_parameter(key:&str,row:&Value)->Value{json!({"shape":row["shape"],"dtype":"f32le","owned_name":key.strip_prefix("parameter/").unwrap_or(key)})}
fn parameter_keys(packing:&Value,graph:&Value,b:&mut Budget<'_>)->Result<Map<String,Value>>{
    let(c,h,w)=raster(graph)?;let Some(rows)=packing.get("deepSpecialists")else{return Ok(Map::new())};
    let mut params=Map::new();
    for spec in specs(rows,h,w,b)?{for(key,row)in descriptors(&spec,c,b)?{
        if params.insert(key,row).is_some(){return Err("E_CONFLICT: duplicate packed deep learned identity".into());}
    }}
    Ok(params)
}
/// Verify each real declared tensor's initializer, shape and identity. The
/// base packed profile and its independent previous slots remain intact.
pub(crate) fn parameter_layout(packing:&Value,graph:&Value,table:&Map<String,Value>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=parameter_keys(packing,graph,b)?;
    if expected.iter().any(|(key,row)|table.get(key)!=Some(row))||table.keys().filter(|k|k.starts_with(PREFIX)).any(|k|!expected.contains_key(k)){
        return Err("E_MODEL: actual signed packed deep specialist parameter roster".into());
    }
    Ok(expected.keys().cloned().collect())
}
fn ordinal(rows:&[Value],edge:&str)->Result<usize>{
    let i=edge.strip_prefix("value/").and_then(|s|s.parse::<usize>().ok()).filter(|i|*i<rows.len()).ok_or("E_MODEL: packed Artwork canonical edge")?;
    if rows[i]["id"]!=edge||edge!=format!("value/{i:08}"){return Err("E_MODEL: packed Artwork canonical graph identity".into());}Ok(i)
}
/// Signed image admission replays the exact deep branch compiler against
/// the actual original packed output, not against a caller's inferred head.
pub(crate) fn verify(packing:&Value,graph:&Value,b:&mut Budget<'_>)->Result<()>{
    let params=parameter_keys(packing,graph,b)?;let actual=graph["parameters"].as_object().ok_or("E_MODEL: packed Artwork parameters")?;
    if params.iter().any(|(key,row)|actual.get(key)!=Some(&graph_parameter(key,row)))||actual.keys().filter(|k|k.starts_with(PREFIX)).any(|k|!params.contains_key(k)){
        return Err("E_MODEL: exact actual packed deep graph parameters".into());
    }
    let Some(rows)=packing.get("deepSpecialists")else{return Ok(())};
    let(c,h,w)=raster(graph)?;let specs=specs(rows,h,w,b)?;
    let nodes=graph["nodes"].as_array().ok_or("E_MODEL: packed Artwork actual graph")?;
    let first=nodes.iter().find(|row|row["attrs"]["optionalSpecialist"]==specs[0].id).ok_or("E_MODEL: missing packed deep optional terminal")?;
    let mut media=first["inputs"][0].as_str().ok_or("E_MODEL: packed deep original raster")?.to_owned();
    let mut pos=ordinal(nodes,&media)?+1;
    for spec in specs{
        let branch=compile(&spec,&media,c,h,w,pos,b)?;let end=pos.checked_add(branch.nodes.len()).ok_or("E_LIMIT: packed deep branch extent")?;
        if nodes.get(pos..end)!=Some(branch.nodes.as_slice()){
            return Err("E_MODEL: exact actual packed deep reversible branch correspondence".into());
        }
        media=branch.output;pos=end;
    }
    if graph["outputs"]["packed_texture_reconstruction"]!=media||
        nodes.get(pos).is_none_or(|r|r["id"]!=graph["outputs"]["packed_texture_residual"]||r["inputs"][0]!=media){
        return Err("E_MODEL: actual packed deep raster does not reach original residual/teachers".into());
    }
    Ok(())
}
/// Actual expanded graph counts use the same algebra as neutral generic
/// growth. An immutable source offer is not an allocation or a claim that
/// every stored branch can be simultaneously resident.
pub(crate) fn exact_resource_limits(arch:&Value,base:&Value,b:&mut Budget<'_>)->Result<Value>{
    let (mut max_nodes,mut max_local,mut max_tensor,mut max_total)=(0u64,0u64,0u64,0u64);
    for graph in arch["programs"].as_object().ok_or("E_MODEL: actual Artwork program roster")?.values(){
        let nodes=graph["nodes"].as_array().ok_or("E_MODEL: actual Artwork graph nodes")?;
        let parameters=graph["parameters"].as_object().ok_or("E_MODEL: actual Artwork graph parameters")?;
        max_nodes=max_nodes.max(nodes.len()as u64);max_local=max_local.max(parameters.len()as u64);
        let mut total=0u64;
        for row in graph["inputs"].as_object().ok_or("E_MODEL: actual Artwork inputs")?.values().chain(parameters.values()).chain(nodes.iter()){
            b.branch()?;let n=extent(&row["shape"])?;max_tensor=max_tensor.max(n);total=total.checked_add(n).ok_or("E_LIMIT: actual Artwork graph elements")?;
        }max_total=max_total.max(total);
    }
    max_local=max_local.max(arch["parameters"].as_object().ok_or("E_MODEL: actual Artwork parameters")?.len()as u64);
    let mut limits=Map::new();
    for(key,n)in[("maximum_nodes",max_nodes),("maximum_parameters",max_local),("maximum_tensor_elements",max_tensor),("maximum_total_elements",max_total)]{
        let floor=base[key].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual signed Artwork base extent")?;
        limits.insert(key.into(),json!(n.max(floor)));
    }
    Ok(Value::Object(limits))
}
fn update_limits(arch:&mut Value,b:&mut Budget<'_>)->Result<()>{
    let limits=exact_resource_limits(arch,&arch["limits"],b)?;
    arch["limits"]=limits;Ok(())
}

/// Historical fixed sources remain exact; explicitly neutral accumulated
/// growth may exceed that source declaration only by the actual graph's
/// independently recomputed extents. Host/enrollment limits are still
/// checked by graph admission, and exact migration reconstructs every
/// changed component from authenticated predecessor parameters.
pub(crate) fn verify_resource_selection(arch:&Value,base:&Value,b:&mut Budget<'_>)->Result<()>{
    if arch["limits"]==*base{return Ok(())}
    let source=&arch["source"];
    let neutral=|r:&Value,schema:&str|r["schema"]==schema&&r["behaviorAtInitialization"]=="residual-identity-over-finite-operands"&&r["empiricallyQualified"]==false;
    if source["imageProfile"].get("corpusFlowProjection").is_none()||
        !(neutral(&source["nativeEvolution"],"asterion.native-component-expansion/1")||neutral(&source["packedTextureEvolution"],SCHEMA)||source["imageProfile"]["artworkDetailPacking"]["interiorWeight"].as_f64()==Some(super::interior::WEIGHT)||super::radiance::enabled(&source["imageProfile"])||super::foundation::enabled(&source["imageProfile"])||super::codec_radiance::enabled(&source["imageProfile"]))||
        exact_resource_limits(arch,base,b)?!=arch["limits"]{
        return Err("E_MODEL: actual Artwork growth extent differs from immutable signed base resource selection".into());
    }
    Ok(())
}
/// Pure source expansion over the exact retained, already packed proposal.
/// No parameter initialization, weight allocation or producer publication.
pub(crate) fn construct(old:&Value,added:&Value,b:&mut Budget<'_>)->Result<Value>{
    let existing=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    let extra=added.as_array().ok_or("E_MODEL: actual packed deep specialist plan")?.iter().try_fold(0u64,|sum,row|->Result<u64>{
        b.branch()?;let depth=row["depth"].as_u64().filter(|v|*v>=2).ok_or("E_MODEL: packed deep specialist depth")?;
        sum.checked_add(depth.checked_mul(4096).ok_or("E_LIMIT: packed deep topology metadata")?).ok_or_else(||"E_LIMIT: packed deep topology metadata".into())
    })?;
    let projected=existing.checked_mul(4).and_then(|v|v.checked_add(extra)).ok_or("E_LIMIT: actual packed deep topology metadata")?;
    if projected>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: actual packed deep topology metadata".into());}
    b.charge(projected.div_ceil(32),0)?;
    let mut result=old.clone();let arch=&mut result["architecture"];
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02"))||arch["source"]["imageProfile"].get("corpusFlowProjection").is_none(){
        return Err("E_MODEL: actual packed Artwork corpus growth only".into());
    }
    let profile=&arch["source"]["imageProfile"];
    let packing=profile.get("artworkDetailPacking").ok_or("E_MODEL: acquired packed Artwork base required")?;
    let mut graph=arch["programs"]["codec"].clone();let(c,h,w)=raster(&graph)?;verify(packing,&graph,b)?;
    let new_specs=specs(added,h,w,b)?;
    let prior=packing.get("deepSpecialists").and_then(Value::as_array).cloned().unwrap_or_default();
    if prior.iter().any(|row|new_specs.iter().any(|s|row["id"]==s.id)){return Err("E_CONFLICT: retained packed specialist identity".into());}
    let old_nodes=graph["nodes"].as_array().ok_or("E_MODEL: actual Artwork codec nodes")?;
    let original=graph["outputs"]["packed_texture_reconstruction"].as_str().ok_or("E_MODEL: acquired packed Artwork raster")?.to_owned();
    let residual=graph["outputs"]["packed_texture_residual"].as_str().ok_or("E_MODEL: acquired packed Artwork residual")?;
    let insertion=ordinal(old_nodes,residual)?;
    if ordinal(old_nodes,&original)?+1!=insertion{return Err("E_MODEL: exact acquired packed raster/residual boundary".into());}
    let mut rewritten=old_nodes[..insertion].to_vec();let mut media=original.clone();
    let mut fresh=Map::new();
    for spec in new_specs{
        let branch=compile(&spec,&media,c,h,w,rewritten.len(),b)?;
        rewritten.extend(branch.nodes);media=branch.output;
        for(key,row)in branch.parameters{
            if arch["parameters"].get(&key).is_some()||fresh.insert(key,row).is_some(){return Err("E_CONFLICT: retained packed deep parameter identity".into());}
        }
    }
    let mut aliases=BTreeMap::from([(original,media.clone())]);
    // The existing residual and all original structure teachers keep their
    // exact objective identities, but consume the new learned raster. Only
    // ordinal edge names and that single mathematical input are rebound.
    for row in &old_nodes[insertion..]{
        b.branch()?;let mut row=row.clone();let old_id=row["id"].as_str().ok_or("E_MODEL: actual retained packed graph edge")?.to_owned();
        let id=format!("value/{:08}",rewritten.len());
        row["id"]=json!(id);
        for input in row["inputs"].as_array_mut().ok_or("E_MODEL: retained packed graph operands")?{
            if let Some(value)=input.as_str().and_then(|v|aliases.get(v)){*input=json!(value);}
        }
        aliases.insert(old_id,id);rewritten.push(row);
    }
    for output in graph["outputs"].as_object_mut().ok_or("E_MODEL: retained packed graph outputs")?.values_mut(){
        if let Some(value)=output.as_str().and_then(|v|aliases.get(v)){*output=json!(value);}
    }
    graph["nodes"]=json!(rewritten);let mut total=0u64;let mut names=BTreeSet::new();
    for(key,row)in fresh{
        b.branch()?;total=total.checked_add(extent(&row["shape"])?).ok_or("E_LIMIT: actual packed deep capacity")?;
        arch["parameters"][&key]=row.clone();arch["source"]["parameterNames"][&key]=json!(key.strip_prefix("parameter/").unwrap());
        graph["parameters"][&key]=graph_parameter(&key,&row);names.insert(key);
    }
    let mut roster=prior;roster.extend(added.as_array().unwrap().iter().cloned());
    arch["source"]["imageProfile"]["artworkDetailPacking"]["deepSpecialists"]=json!(roster);
    arch["source"]["packedTextureEvolution"]=json!({"schema":SCHEMA,"added":added,"newParameters":names,
        "newLearnedParameters":total,"behaviorAtInitialization":"residual-identity-over-finite-operands","empiricallyQualified":false});
    arch["programs"]["codec"]=graph;update_limits(arch,b)?;
    verify(&arch["source"]["imageProfile"]["artworkDetailPacking"],&arch["programs"]["codec"],b)?;
    crate::native_session::verify_artwork_corpus_heads(arch,b)?;
    Ok(result)
}
fn equal_except(a:&Value,z:&Value,ignored:&[&str])->bool{
    let(Some(a),Some(z))=(a.as_object(),z.as_object())else{return false};
    a.iter().filter(|(k,_)|!ignored.contains(&k.as_str())).all(|(k,v)|z.get(k)==Some(v))&&
        z.keys().filter(|k|!ignored.contains(&k.as_str())).all(|k|a.contains_key(k))
}
/// Exact successor admits only the independently reconstructed packed branch
/// and unchanged optimizer/old objective semantics. Source evidence and role
/// visit weights may be freshly authorized by the ordinary corpus job.
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let z=&new["architecture"];let evolution=&z["source"]["packedTextureEvolution"];
    if evolution["schema"]!=SCHEMA||evolution==&old["architecture"]["source"]["packedTextureEvolution"]{
        return Err("E_INCOMPATIBLE: exact packed deep expansion required".into());
    }
    let reconstructed=construct(old,&evolution["added"],b)?;let r=&reconstructed["architecture"];
    if !equal_except(r,z,&["source"])||!equal_except(&r["source"],&z["source"],&["namespace","revision","seed","evidence","objective","imageProfile"])||
        !equal_except(&r["source"]["imageProfile"],&z["source"]["imageProfile"],&["corpusFlowProjection"])||
        !equal_except(&r["source"]["imageProfile"]["corpusFlowProjection"],&z["source"]["imageProfile"]["corpusFlowProjection"],&["stageWeights"]){
        return Err("E_INCOMPATIBLE: actual deep packed expansion changed inherited source or computational identity".into());
    }
    let(a,z)=(&old["acquisition"],&new["acquisition"]);
    let(before,after)=(a["stages"].as_array().ok_or("E_MODEL: retained packed acquisition stages")?,z["stages"].as_array().ok_or("E_MODEL: expanded packed acquisition stages")?);
    if !equal_except(a,z,&["steps","seed","checkpoint_every","maximum_sample_bytes","stages"])||before.len()!=after.len()||
        !before.iter().zip(after).all(|(a,z)|equal_except(a,z,&["weight"])){
        return Err("E_INCOMPATIBLE: packed deep expansion changed existing learning objectives or optimizer".into());
    }
    let names=evolution["newParameters"].as_array().ok_or("E_MODEL: actual packed deep migration roster")?;
    let names=names.iter().map(|name|name.as_str().map(str::to_owned).ok_or("E_MODEL: exact packed deep parameter identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if names.is_empty(){return Err("E_MODEL: actual packed deep learned additions required".into());}
    Ok(names)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn historical_limits_remain_exact_and_expansion_is_only_the_actual_extent()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let base=json!({"maximum_nodes":2,"maximum_parameters":2,"maximum_tensor_elements":4,"maximum_total_elements":8});
        let mut arch=json!({"limits":base,"source":{"imageProfile":{"corpusFlowProjection":{}}},
            "parameters":{"parameter/a":{"shape":[16]}},
            "programs":{"codec":{"inputs":{"x":{"shape":[1]}},"parameters":{"parameter/a":{"shape":[16]}},
             "nodes":[{"shape":[16]}]}}});
        verify_resource_selection(&arch,&base,&mut b)?;
        arch["limits"]=exact_resource_limits(&arch,&base,&mut b)?;
        assert!(verify_resource_selection(&arch,&base,&mut b).is_err());
        arch["source"]["packedTextureEvolution"]=json!({"schema":SCHEMA,"behaviorAtInitialization":"residual-identity-over-finite-operands","empiricallyQualified":false});
        verify_resource_selection(&arch,&base,&mut b)?;
        arch["limits"]["maximum_total_elements"]=json!(1000);
        assert!(verify_resource_selection(&arch,&base,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn exact_odd_packed_detail_branch_has_real_hidden_capacity_and_single_neutral_terminal()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let spec=Spec{id:"local".into(),f:4,w:128,d:3};
        let branch=compile(&spec,"value/00000000",3,17,19,1,&mut b)?;
        let p=3*4*4;let expected=p+2*p*128+2*(128*128+128);
        let actual=branch.parameters.values().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum+extent(&row["shape"])?)})?;
        assert_eq!(actual,expected);
        assert_eq!(branch.nodes[0]["op"],"pad");assert_eq!(branch.nodes[0]["shape"],json!([1,3,20,20]));
        let terminal=branch.nodes.last().unwrap();
        assert_eq!(terminal["shape"],json!([1,3,17,19]));assert_eq!(terminal["inputs"][0],"value/00000000");
        assert_eq!(terminal["attrs"],json!({"optionalSpecialist":"local"}));
        assert_eq!(branch.nodes[branch.nodes.len()-2]["op"],"slice");
        assert_eq!(branch.parameters["parameter/codec.texture_detail.deep.local.project.weight"]["initializer"]["value"],0.0);
        assert!(branch.nodes[..branch.nodes.len()-1].iter().all(|n|n["attrs"].get("optionalSpecialist").is_none()));
        Ok(())
    }
}
