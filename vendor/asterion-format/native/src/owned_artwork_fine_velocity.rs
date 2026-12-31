//! Complementary learned high-frequency native image field. The actual
//! inherited globally contextualized feature and current coarse velocity
//! guide directional full-detail convolutions. Arithmetic projects the
//! learned correction into the complementary block-mean-free subspace;
//! it cannot replace the already constructed macro composition. The
//! independent original teacher observes high-pass latent velocity.
use super::*;
pub(crate) const POLICY:&str="exact-hierarchical-fine-latent-velocity/1";
pub(crate) const ID:&str="artwork-fine-velocity";
pub(crate) const TARGET:&str="fine_velocity_target";
const OUTPUT:&str="observed_fine_velocity";
const PREFIX:&str="parameter/evolution.artwork-fine-velocity.";
pub(crate) fn enabled(profile:&Value)->bool{profile["corpusFlowProjection"]["selfSupervision"]["hierarchicalFineVelocity"]==POLICY}
fn declarations(g:Layout)->BTreeMap<String,Value>{
    let mut names=BTreeMap::new();let mut put=|name:&str,shape:Value,fan:usize,zero:bool|{names.insert(format!("{PREFIX}{name}"),
        json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":if zero{json!({"kind":"constant","value":0.0})}else{json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(fan as f64)})}}));};
    put("in.weight",json!([g.r,g.c+g.l]),g.c+g.l,false);
    put("horizontal.weight",json!([g.r,g.r,1,3]),g.r*3,false);
    put("vertical.weight",json!([g.r,g.r,3,1]),g.r*3,false);
    put("out.weight",json!([g.l,g.r,1,1]),g.r,true);names
}
/// Exact mean of actual NCHW lattice cells in each native coarse block,
/// including odd last partial blocks. No exterior padding is generated or
/// included in the actual high-frequency correction.
fn mean(a:&mut Builder,x:String,g:Layout)->String{
    let x=a.permute(x,json!([1,g.h,g.w,g.l]),json!([0,2,3,1]));
    let x=a.reshape(x,json!([g.h,g.w,g.l]));let pooled=a.pool(x,g,g.l);
    let mut mass=Vec::with_capacity(g.cells());
    for y in 0..g.gh{for x in 0..g.gw{
        mass.push((g.h-y*g.f).min(g.f)as f64*(g.w-x*g.f).min(g.f)as f64/(g.f*g.f)as f64);
    }}
    let count=a.add("constant",vec![],json!([1,g.cells(),1]),json!({"shape":[1,g.cells(),1],"values":mass}));
    a.add("div",vec![pooled,count],json!([1,g.cells(),g.l]),json!({}))
}
fn split_anchor(g:&Value,b:&mut Budget<'_>)->Result<(usize,usize,Layout)>{
    let(norm,conv,layout)=super::anchor(g,b)?;
    let end=conv.checked_add(super::branch(norm,conv,layout,b)?.len()).ok_or("E_LIMIT: native coarse velocity end")?;
    if !super::graph_has_branch(g)||super::rows(g)?.get(end).is_none_or(|r|r["attrs"]["optionalSpecialist"]!=super::ID){
        return Err("E_MODEL: exact complementary coarse velocity source".into());}
    Ok((norm,end,layout))
}
fn branch(norm:usize,base:usize,g:Layout,b:&mut Budget<'_>)->Result<Vec<Value>>{
    b.charge(g.cells()as u64*16+64,0)?;
    let mut a=Builder{start:base.checked_add(1).ok_or("E_LIMIT: actual fine velocity start")?,nodes:Vec::new()};
    // Context includes the already constructed macro velocity, not raw
    // source/reference media. If the optional coarse specialist is
    // bypassed, the same graph receives the inherited base velocity.
    let pooled=mean(&mut a,edge(base),g);let lift=a.lift(pooled,g);
    let spatial=a.permute(lift,json!([1,g.h,g.w,g.l]),json!([0,2,3,1]));
    let spatial=a.reshape(spatial,json!([1,g.n(),g.l]));
    let input=a.add("concat",vec![edge(norm),spatial],json!([1,g.n(),g.c+g.l]),json!({"axis":2}));
    let input=a.add("linear",vec![input,format!("{PREFIX}in.weight")],json!([1,g.n(),g.r]),json!({}));
    let input=a.add("silu",vec![input],json!([1,g.n(),g.r]),json!({}));
    let input=a.permute(input,json!([1,g.r,g.n()]),json!([0,2,1]));
    let input=a.reshape(input,json!([1,g.r,g.h,g.w]));
    let x=a.add("conv",vec![input.clone(),format!("{PREFIX}horizontal.weight")],json!([1,g.r,g.h,g.w]),json!({"stride":[1,1],"padding":[0,1]}));
    let x=a.add("silu",vec![x],json!([1,g.r,g.h,g.w]),json!({}));
    let y=a.add("conv",vec![x,format!("{PREFIX}vertical.weight")],json!([1,g.r,g.h,g.w]),json!({"stride":[1,1],"padding":[1,0]}));
    let y=a.add("silu",vec![y],json!([1,g.r,g.h,g.w]),json!({}));
    let features=a.add("add",vec![input,y],json!([1,g.r,g.h,g.w]),json!({}));
    let raw=a.add("conv",vec![features,format!("{PREFIX}out.weight")],json!([1,g.l,g.h,g.w]),json!({"stride":[1,1],"padding":[0,0]}));
    // Orthogonal full-lattice band projection. Floating-point evaluation
    // has the native f32 rounding of the existing graph; mathematically
    // every actual complete/partial block has zero mean correction.
    let low=mean(&mut a,raw.clone(),g);let low=a.lift(low,g);
    let high=a.add("sub",vec![raw,low],json!([1,g.l,g.h,g.w]),json!({}));
    a.add("add",vec![edge(base),high],json!([1,g.l,g.h,g.w]),json!({"optionalSpecialist":ID}));Ok(a.nodes)
}
fn teacher(g:Layout,velocity:&str,coarse:&str,start:usize)->(Vec<Value>,String){
    let mut a=Builder{start,nodes:Vec::new()};
    // The coarse observed teacher already computed the exact source
    // support-weighted macro velocity; use the very same actual graph
    // result, so the complementary original high-pass teacher cannot
    // train a conflicting decomposition.
    let low=a.lift(coarse.to_owned(),g);
    let output=a.add("sub",vec![velocity.to_owned(),low],json!([1,g.l,g.h,g.w]),json!({}));(a.nodes,output)
}
fn objective()->Value{json!({"kind":"mse","output":OUTPUT,"target":TARGET,"validity":"latent_valid","weight":0.5})}
fn extend(old:&Value,norm:usize,base:usize,g:Layout,b:&mut Budget<'_>)->Result<Value>{
    let original=super::rows(old)?;let additional=branch(norm,base,g,b)?;
    if old["outputs"]["velocity"]!=edge(base){return Err("E_MODEL: exact prior hierarchical composed velocity".into());}
    let mut next=old.clone();let mut all=original[..=base].to_vec();all.extend(additional);
    let mut aliases=(0..=base).map(|i|(edge(i),edge(i))).collect::<BTreeMap<_,_>>();
    aliases.insert(edge(base),edge(all.len()-1));
    for(i,row)in original.iter().enumerate().skip(base+1){
        b.branch()?;if row["id"]!=edge(i){return Err("E_MODEL: canonical retained fine velocity graph".into());}
        let mut node=row.clone();let id=edge(all.len());for w in node["inputs"].as_array_mut().ok_or("E_MODEL: retained fine velocity inputs")?{super::rewire(w,&aliases)?;}
        node["id"]=json!(id);aliases.insert(edge(i),id);all.push(node);
    }
    for w in next["outputs"].as_object_mut().ok_or("E_MODEL: retained fine velocity outputs")?.values_mut(){super::rewire(w,&aliases)?;}
    let (tail,output)=teacher(g,next["outputs"]["velocity"].as_str().ok_or("E_MODEL: actual fine velocity")?,
        next["outputs"][super::OUTPUT].as_str().ok_or("E_MODEL: actual retained original coarse velocity objective")?,all.len());
    all.extend(tail);next["nodes"]=json!(all);next["outputs"][OUTPUT]=json!(output);
    for(name,d)in declarations(g){if next["parameters"].get(&name).is_some(){return Err("E_CONFLICT: actual fine velocity slot already exists".into());}
        next["parameters"][&name]=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()});}Ok(next)
}
pub(crate) fn verify_tail(profile:&Value,g:&Value,start:usize,b:&mut Budget<'_>)->Result<()>{
    let start=super::super::flow_detail::skip(profile,g,start)?;
    if !enabled(profile){
        if super::rows(g)?.len()!=start||g["outputs"].get(OUTPUT).is_some(){return Err("E_MODEL: undeclared fine velocity teacher".into());}return Ok(());
    }
    let(_,_,layout)=split_anchor(g,b)?;
    let (tail,output)=teacher(layout,g["outputs"]["velocity"].as_str().ok_or("E_MODEL: actual composed fine velocity")?,
        g["outputs"][super::OUTPUT].as_str().ok_or("E_MODEL: actual original coarse velocity teacher")?,start);
    if super::rows(g)?.get(start..start+tail.len())!=Some(tail.as_slice())||g["outputs"][OUTPUT]!=output||super::super::flow_detail::skip(profile,g,start+tail.len())?!=super::rows(g)?.len(){return Err("E_MODEL: exact original complementary high-frequency teacher".into());}Ok(())
}
pub(crate) fn verify_objectives(profile:&Value,stage:&Value)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual fine velocity objective list")?;
    let count=rows.iter().filter(|r|r["output"]==OUTPUT||r["target"]==format!("/{TARGET}")).count();
    if !enabled(profile){if count!=0{return Err("E_MODEL: undeclared fine velocity objective".into());}return Ok(());}
    let mut expect=objective();expect["target"]=json!(format!("/{TARGET}"));expect["validity"]=json!("/latent_valid");
    if count!=1||!rows.contains(&expect){return Err("E_MODEL: exact original complementary fine objective".into());}Ok(())
}
pub(crate) fn verify(a:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(roles)=super::roles(a)else{return Ok(())};let p=&a["source"]["imageProfile"];
    if !enabled(p){if a["parameters"].as_object().is_some_and(|m|m.keys().any(|v|v.starts_with(PREFIX))){return Err("E_MODEL: undeclared acquired fine velocity".into());}return Ok(());}
    let mut previous=None;
    for role in roles{
        let g=&a["programs"][role];let(norm,base,layout)=split_anchor(g,b)?;
        if previous.is_some_and(|v|v!=layout){return Err("E_MODEL: actual shared fine velocity lattice".into());}previous=Some(layout);
        let expected=branch(norm,base,layout,b)?;
        if super::rows(g)?.get(base+1..base+1+expected.len())!=Some(expected.as_slice())||
            g["outputs"]["velocity"]!=edge(base+expected.len())||super::rows(g)?.iter().filter(|r|r["attrs"]["optionalSpecialist"]==ID).count()!=1{
            return Err("E_MODEL: actual exact complementary fine velocity graph".into());}
        let names=declarations(layout);
        for(name,d)in &names{
            if a["parameters"][name]!=*d||g["parameters"][name]!=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()})||
                a["source"]["parameterNames"][name]!=name.strip_prefix("parameter/").unwrap(){return Err("E_MODEL: exact shared fine velocity learned slot".into());}
        }
        if g["parameters"].as_object().is_none_or(|v|v.keys().any(|k|k.starts_with(PREFIX)&&!names.contains_key(k))){return Err("E_MODEL: unbound fine velocity learned slot".into());}
    }
    Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let Some(roles)=super::roles(a)else{return Ok(None)};let p=&a["source"]["imageProfile"];
    if !super::enabled(p)||p["corpusFlowProjection"]["selfSupervision"].get("hierarchicalFineVelocity").is_some(){return Ok(None);}
    verify(a,b)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let(n0,c0,g)=split_anchor(&a["programs"][roles[0]],b)?;let(n1,c1,other)=split_anchor(&a["programs"][roles[1]],b)?;
    if g!=other{return Err("E_MODEL: actual shared fine velocity branches".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual fine velocity metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];
    a["programs"][roles[0]]=extend(&a["programs"][roles[0]],n0,c0,g,b)?;
    a["programs"][roles[1]]=extend(&a["programs"][roles[1]],n1,c1,g,b)?;
    for(name,d)in declarations(g){a["parameters"][&name]=d;a["source"]["parameterNames"][&name]=json!(name.strip_prefix("parameter/").unwrap());}
    let id=a["profile"].as_str().ok_or("E_MODEL: actual fine velocity profile")?.to_owned();
    for role in roles{
        let boundary=&mut a["boundaries"][role];let mut output=boundary["outputs"]["velocity"].clone();output["semantic_id"]=json!(format!("asterion:{id}/{OUTPUT}"));boundary["outputs"][OUTPUT]=output;
    }
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["hierarchicalFineVelocity"]=json!(POLICY);
    a["limits"]=super::super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    for role in roles{
        let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|row|row["entry"]==role)).ok_or("E_MODEL: actual fine velocity curriculum")?;
        stage["objectives"].as_array_mut().ok_or("E_MODEL: actual fine velocity objective list")?.push(objective());
    }
    verify(&next["architecture"],b)?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: actual fine velocity changed prior acquired graph, objectives or optimizer".into());}
    let a=&old["architecture"]["parameters"];let z=&new["architecture"]["parameters"];
    let names=z.as_object().ok_or("E_MODEL: exact fine velocity learned catalog")?.keys().filter(|name|a.get(*name).is_none()).cloned().collect::<BTreeSet<_>>();
    if names.len()!=4||names.iter().any(|k|!k.starts_with(PREFIX)){return Err("E_MODEL: exact four fine velocity learned slots".into());}Ok(names)
}
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=&old["architecture"];let roles=super::roles(a).ok_or("E_MODEL: actual fine Artwork capacity")?;
    let(n,c,g)=split_anchor(&a["programs"][roles[0]],b)?;
    let elements=|shape:&Value|->Result<u64>{Ok(u64::try_from(crate::owned_inference::extent(&crate::owned_inference::integers(shape)?)?)?)};
    let learned=declarations(g).values().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(elements(&row["shape"])?).ok_or("E_LIMIT: actual fine learned capacity")?)})?;
    let nodes=branch(n,c,g,b)?;let total=nodes.iter().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(elements(&row["shape"])?).ok_or("E_LIMIT: actual fine activation extent")?)})?;
    let (n,r,c,l)=(g.n()as u128,g.r as u128,g.c as u128,g.l as u128);let macs=u64::try_from(n*(r*(c+l)+6*r*r+l*r))?;
    Ok(json!({"schema":POLICY,"identity":ID,"latentGrid":[g.h,g.w],"coarseGrid":[g.gh,g.gw],"factor":g.f,"rank":g.r,"newParameters":learned,
        "masterAndAdamBytes":learned.checked_mul(20).ok_or("E_LIMIT: fine durable bytes")?,"retainedAndRollbackBytes":learned.checked_mul(40).ok_or("E_LIMIT: fine rollback bytes")?,
        "sumOfNewNodeF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: fine activation bytes")?,"newForwardDenseMultiplyAccumulates":macs,"fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
/// The high band of the same original, not an independently generated
/// target. Exactly shares the measured coarse teacher support and actual
/// decoded latent coordinate system.
pub(crate) fn targets(graph:&Value,velocity:&Tensor,coarse:&Tensor,b:&mut Budget<'_>)->Result<Tensor>{
    let(_,_,g)=split_anchor(graph,b)?;
    if velocity.shape!=vec![1,g.l,g.h,g.w]||coarse.shape!=vec![1,g.cells(),g.l]{return Err("E_SHAPE: exact same-original complementary velocity target".into());}
    b.charge(velocity.values.len()as u64*4,0)?;
    let mut high=velocity.values.clone();
    for c in 0..g.l{for y in 0..g.h{b.check()?;for x in 0..g.w{
        let k=(y/g.f)*g.gw+x/g.f;high[c*g.n()+y*g.w+x]-=coarse.values[k*g.l+c];
    }}}
    Tensor::new(velocity.shape.clone(),high)
}
#[cfg(test)]mod tests{
    use super::*;use crate::owned_inference as ni;use std::sync::atomic::AtomicBool;
    #[test]fn complementary_native_band_has_zero_mean_on_actual_odd_grid()->Result<()>{
        let g=Layout{h:3,w:5,c:2,l:1,f:2,gh:2,gw:3,r:2,heads:1};
        let input=Tensor::new(vec![1,1,3,5],(0..15).map(|x|x as f32*0.25).collect())?;
        let mut a=Builder{start:0,nodes:Vec::new()};
        let pooled=mean(&mut a,"raw".into(),g);let lifted=a.lift(pooled,g);
        let output=a.add("sub",vec!["raw".into(),lifted],json!([1,1,3,5]),json!({}));
        let cancel=AtomicBool::new(false);let mut budget=ni::Budget::new(1<<20,100000);
        let mut states=BTreeMap::from([("raw".to_owned(),input)]);
        for node in a.nodes{
            let args=node["inputs"].as_array().unwrap().iter().map(|w|&states[w.as_str().unwrap()]).collect::<Vec<_>>();
            let result=ni::primitive_reference(node["op"].as_str().unwrap(),&args,&node["attrs"],&mut budget,&cancel)?;
            assert_eq!(json!(result.shape),node["shape"]);states.insert(node["id"].as_str().unwrap().to_owned(),result);
        }
        let high=&states[&output].values;let mut sums=vec![0.;g.cells()];
        for y in 0..g.h{for x in 0..g.w{sums[(y/g.f)*g.gw+x/g.f]+=high[y*g.w+x];}}
        assert!(sums.iter().all(|x|x.abs()<1e-6));assert!(high.iter().any(|x|x.abs()>0.));
        Ok(())
    }
    #[test]fn exact_original_high_pass_pair_preserves_coarse_and_retained_graph()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for id in ["E01","E02"]{
            use crate::owned_artwork_corpus as lesson;
            let mut old=lesson::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":lesson::typed_observation::RELATIONAL_POLICY,"reviewedSpatialFields":lesson::typed_observation::SPATIAL_POLICY});
            let old=lesson::radiance::construct(&old,&mut b)?.unwrap();let old=lesson::foundation::construct(&old,&mut b)?.unwrap();
            let old=lesson::foundation_context::construct(&old,&mut b)?.unwrap();let old=lesson::scene_grid::construct(&old,&mut b)?.unwrap();
            let old=super::super::construct(&old,&mut b)?.unwrap();let next=construct(&old,&mut b)?.unwrap();
            assert_eq!(exact_successor(&old,&next,&mut b)?.len(),4);assert_eq!(capacity(&old,&mut b)?["newParameters"],95232);
            let a=&old["architecture"];let z=&next["architecture"];
            assert!(a["parameters"].as_object().unwrap().iter().all(|(k,v)|z["parameters"][k]==*v));assert_eq!(z["parameters"][format!("{PREFIX}out.weight")]["initializer"],json!({"kind":"constant","value":0.0}));
            for role in super::super::roles(a).unwrap(){
                let graph=&z["programs"][role];let(_,base,g)=split_anchor(graph,&mut b)?;
                assert_eq!(super::super::rows(graph)?[..=base],super::super::rows(&a["programs"][role])?[..=base]);
                let mut values=vec![0f32;g.n()*g.l];let mut mask=vec![1f32;values.len()];
                for c in 0..g.l{values[c*g.n()]=100.;mask[c*g.n()]=0.;mask[c*g.n()+1]=0.5;values[c*g.n()+1]=29.;}
                let velocity=Tensor::new(vec![1,g.l,g.h,g.w],values)?;let valid=Tensor::new(velocity.shape.clone(),mask)?;
                let (_,coarse,_)=super::super::targets(graph,&velocity,&valid,&mut b)?;
                let high=targets(graph,&velocity,&coarse,&mut b)?;
                assert_eq!(coarse.values[0],1.);assert_eq!(high.values[1],28.);
                let mut sum=0f32;for y in 0..g.f{for x in 0..g.f{let i=y*g.w+x;sum+=high.values[i]*valid.values[i];}}
                assert!(sum.abs()<1e-6);
                let mut n=ni::Budget::new(1<<28,100_000_000);
                let routed=ni::route_specialists(graph,&json!([super::super::ID]),&mut n,&cancel)?.0;
                assert!(routed["parameters"].as_object().unwrap().keys().all(|k|!k.starts_with(PREFIX)));
                assert!(routed["parameters"].as_object().unwrap().keys().any(|k|k.starts_with(super::super::PREFIX)));
            }
        }Ok(())
    }
}
