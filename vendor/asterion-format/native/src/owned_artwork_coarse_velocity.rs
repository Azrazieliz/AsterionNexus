//! Real hierarchical image generation: an independently learned coarse
//! velocity field captures global movement of the native latent lattice.
//! Its zero-initialized output is a block-constant correction, so the
//! retained incumbent's fine differences are untouched. The additional
//! teacher observes actual original velocity means, not pixels invented
//! by the generator or a heuristic quality score.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="exact-hierarchical-coarse-latent-velocity/1";
pub(crate) const ID:&str="artwork-coarse-velocity";
pub(crate) const SUPPORT:&str="coarse_velocity_support";
pub(crate) const TARGET:&str="coarse_velocity_target";
pub(crate) const VALIDITY:&str="coarse_velocity_valid";
const OUTPUT:&str="observed_coarse_velocity";
const PREFIX:&str="parameter/evolution.artwork-coarse-velocity.";
#[path="owned_artwork_fine_velocity.rs"] pub(crate) mod fine;
pub(crate) fn enabled(profile:&Value)->bool{profile["corpusFlowProjection"]["selfSupervision"]["hierarchicalCoarseVelocity"]==POLICY}
fn edge(i:usize)->String{format!("value/{i:08}")}
fn rows(g:&Value)->Result<&[Value]>{g["nodes"].as_array().map(Vec::as_slice).ok_or("E_MODEL: actual hierarchical velocity graph".into())}
fn producer(rows:&[Value],w:&Value)->Result<usize>{
    let i=w.as_str().and_then(|s|s.strip_prefix("value/")).and_then(|s|s.parse::<usize>().ok()).filter(|i|*i<rows.len()).ok_or("E_MODEL: exact hierarchical velocity producer")?;
    if rows[i]["id"]!=*w||*w!=edge(i){return Err("E_MODEL: canonical hierarchical velocity producer".into());}Ok(i)
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Layout{h:usize,w:usize,c:usize,l:usize,f:usize,gh:usize,gw:usize,r:usize,heads:usize}
impl Layout{fn cells(self)->usize{self.gh*self.gw}fn n(self)->usize{self.h*self.w}}
fn anchor(g:&Value,b:&mut Budget<'_>)->Result<(usize,usize,Layout)>{
    let a=rows(g)?;b.charge(a.len()as u64,0)?;
    let [one,l,h,w]:[usize;4]=serde_json::from_value(g["inputs"]["state"]["shape"].clone())?;
    let norm=a.iter().position(|r|r["op"]=="rms_norm"&&r["inputs"][1]=="parameter/output_norm.weight").ok_or("E_MODEL: actual inherited velocity feature")?;
    let conv=norm.checked_add(3).filter(|n|*n<a.len()).ok_or("E_MODEL: exact inherited velocity convolution")?;
    let [batch,n,c]:[usize;3]=serde_json::from_value(a[norm]["shape"].clone())?;
    if one!=1||batch!=1||h<2||w<2||n!=h.checked_mul(w).ok_or("E_LIMIT: actual latent grid")?||
        a[norm+1]["op"]!="transpose"||a[norm+1]["inputs"][0]!=a[norm]["id"]||a[norm+2]["op"]!="reshape"||
        a[norm+2]["inputs"][0]!=a[norm+1]["id"]||a[conv]["op"]!="conv"||a[conv]["inputs"][0]!=a[norm+2]["id"]||a[conv]["inputs"][1]!="parameter/output.weight"||
        a[conv]["shape"]!=json!([1,l,h,w]){
        return Err("E_MODEL: actual inherited velocity output must retain its original coordinate decoder".into());
    }
    let global=a.iter().rposition(|r|r["op"]=="linear"&&r["inputs"][1].as_str().is_some_and(|x|x.starts_with("parameter/blocks.")&&x.ends_with(".global_attention.out.weight"))).ok_or("E_MODEL: actual inherited global scene feature")?;
    let attn=producer(a,&a[global]["inputs"][0])?;let k=producer(a,&a[attn]["inputs"][1])?;let pool=producer(a,&a[k]["inputs"][0])?;
    let heads=usize::try_from(a[attn]["attrs"]["heads"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual coarse head partition")?)?;
    let prev=usize::try_from(a[pool]["attrs"]["length"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: inherited global context size")?)?;
    if c%heads!=0||a[pool]["op"]!="adaptive_avg_pool"{return Err("E_MODEL: actual inherited global scene dimensions".into());}
    // Use the largest dyadic level whose coarse spatial coverage still
    // has at least the inherited global-context population, where
    // physically available. This is a relative internal scale, not a
    // ceiling on either artwork resolution or model capacity.
    let mut f=2usize;while let Some(next)=f.checked_mul(2).filter(|v|*v<=h.min(w)){
        if h.div_ceil(next).checked_mul(w.div_ceil(next)).ok_or("E_LIMIT: actual coarse grid")?<prev{break;}f=next;
    }
    let gh=h.div_ceil(f);let gw=w.div_ceil(f);let sh=heads.min(2);let r=(c/heads).checked_mul(sh).ok_or("E_LIMIT: actual coarse hidden width")?;
    Ok((norm,conv,Layout{h,w,c,l,f,gh,gw,r,heads:sh}))
}
struct Builder{start:usize,nodes:Vec<Value>}
impl Builder{
    fn add(&mut self,op:&str,inputs:Vec<String>,shape:Value,attrs:Value)->String{
        let id=edge(self.start+self.nodes.len());self.nodes.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));id
    }
    fn reshape(&mut self,x:String,shape:Value)->String{self.add("reshape",vec![x],shape.clone(),json!({"shape":shape}))}
    fn permute(&mut self,x:String,shape:Value,axes:Value)->String{self.add("transpose",vec![x],shape,json!({"permutation":axes}))}
    fn linear(&mut self,x:String,g:Layout,d:usize,key:&str)->String{self.add("linear",vec![x,format!("{PREFIX}{key}")],json!([1,g.cells(),d]),json!({}))}
    fn pool(&mut self,x:String,g:Layout,d:usize)->String{
        let pad=self.add("pad",vec![x],json!([g.gh*g.f,g.gw*g.f,d]),json!({"shape":[g.gh*g.f,g.gw*g.f,d],"start":[0,0,0]}));
        let reshaped=self.reshape(pad,json!([g.gh,g.f,g.gw,g.f,d]));
        let perm=self.permute(reshaped,json!([g.gh,g.gw,g.f,g.f,d]),json!([0,2,1,3,4]));
        let packed=self.reshape(perm,json!([g.cells(),g.f*g.f,d]));
        let average=self.add("adaptive_avg_pool",vec![packed],json!([g.cells(),1,d]),json!({"length":1}));
        self.reshape(average,json!([1,g.cells(),d]))
    }
    fn lift(&mut self,x:String,g:Layout)->String{
        let blocks=self.reshape(x,json!([g.gh,g.gw,1,1,g.l]));
        let canvas=self.add("expand",vec![blocks],json!([g.gh,g.gw,g.f,g.f,g.l]),json!({"shape":[g.gh,g.gw,g.f,g.f,g.l]}));
        let perm=self.permute(canvas,json!([g.gh,g.f,g.gw,g.f,g.l]),json!([0,2,1,3,4]));
        let padded=self.reshape(perm,json!([g.gh*g.f,g.gw*g.f,g.l]));
        let exact=self.add("slice",vec![padded],json!([g.h,g.w,g.l]),json!({"shape":[g.h,g.w,g.l],"start":[0,0,0]}));
        let nchw=self.permute(exact,json!([g.l,g.h,g.w]),json!([2,0,1]));
        self.reshape(nchw,json!([1,g.l,g.h,g.w]))
    }
}
fn declarations(g:Layout)->BTreeMap<String,Value>{
    let mut names=BTreeMap::new();let mut put=|name:&str,shape:Value,fan:usize,zero:bool|{names.insert(format!("{PREFIX}{name}"),
        json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":if zero{json!({"kind":"constant","value":0.0})}else{json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(fan as f64)})}}));};
    put("in.weight",json!([g.r,g.c]),g.c,false);put("spatial.weight",json!([g.r,g.r,3,3]),g.r*9,false);
    for k in ["q.weight","k.weight","v.weight"]{put(k,json!([g.r,g.r]),g.r,false);}
    put("out.weight",json!([g.l,g.r]),g.r,true);names
}
fn branch(norm:usize,conv:usize,g:Layout,b:&mut Budget<'_>)->Result<Vec<Value>>{
    b.charge(g.cells()as u64*8+64,0)?;
    let mut a=Builder{start:conv+1,nodes:Vec::new()};
    let feature=a.reshape(edge(norm),json!([g.h,g.w,g.c]));let pooled=a.pool(feature,g,g.c);
    // Correct partial last blocks using only the actual native cells; no
    // zero-padded exterior is an acquired spatial observation.
    let mut mass=Vec::with_capacity(g.cells());
    for y in 0..g.gh{for x in 0..g.gw{
        mass.push((g.h-y*g.f).min(g.f)as f64*(g.w-x*g.f).min(g.f)as f64/(g.f*g.f)as f64);
    }}
    let count=a.add("constant",vec![],json!([1,g.cells(),1]),json!({"shape":[1,g.cells(),1],"values":mass}));
    let area=a.add("div",vec![pooled,count],json!([1,g.cells(),g.c]),json!({}));
    let lifted=a.linear(area,g,g.r,"in.weight");let lifted=a.add("silu",vec![lifted],json!([1,g.cells(),g.r]),json!({}));
    let plane=a.reshape(lifted.clone(),json!([g.gh,g.gw,g.r]));
    let plane=a.permute(plane,json!([g.r,g.gh,g.gw]),json!([2,0,1]));
    let plane=a.reshape(plane,json!([1,g.r,g.gh,g.gw]));
    let spatial=a.add("conv",vec![plane,format!("{PREFIX}spatial.weight")],json!([1,g.r,g.gh,g.gw]),json!({"stride":[1,1],"padding":[1,1]}));
    let spatial=a.add("silu",vec![spatial],json!([1,g.r,g.gh,g.gw]),json!({}));
    let spatial=a.reshape(spatial,json!([1,g.r,g.cells()]));
    let spatial=a.permute(spatial,json!([1,g.cells(),g.r]),json!([0,2,1]));
    let coarse=a.add("add",vec![lifted,spatial],json!([1,g.cells(),g.r]),json!({}));
    let q=a.linear(coarse.clone(),g,g.r,"q.weight");let k=a.linear(coarse.clone(),g,g.r,"k.weight");let v=a.linear(coarse.clone(),g,g.r,"v.weight");
    let global=a.add("attention",vec![q,k,v],json!([1,g.cells(),g.r]),json!({"heads":g.heads,"causal":false}));
    let combined=a.add("add",vec![coarse,global],json!([1,g.cells(),g.r]),json!({}));
    let learned=a.linear(combined,g,g.l,"out.weight");let correction=a.lift(learned,g);
    a.add("add",vec![edge(conv),correction],json!([1,g.l,g.h,g.w]),json!({"optionalSpecialist":ID}));Ok(a.nodes)
}
fn teacher(g:Layout,velocity:&str,start:usize)->(Vec<Value>,String){
    let mut a=Builder{start,nodes:Vec::new()};
    let weighted=a.add("mul",vec![velocity.to_owned(),SUPPORT.to_owned()],json!([1,g.l,g.h,g.w]),json!({}));
    let weighted=a.permute(weighted,json!([1,g.h,g.w,g.l]),json!([0,2,3,1]));let weighted=a.reshape(weighted,json!([g.h,g.w,g.l]));
    let numerator=a.pool(weighted,g,g.l);
    let support=a.reshape(SUPPORT.to_owned(),json!([g.h,g.w,1]));let denominator=a.pool(support,g,1);
    let denominator=a.add("clamp",vec![denominator],json!([1,g.cells(),1]),json!({"min":f32::MIN_POSITIVE,"max":1.}));
    let output=a.add("div",vec![numerator,denominator],json!([1,g.cells(),g.l]),json!({}));(a.nodes,output)
}
fn descriptor(g:Layout)->Value{json!({"shape":[1,1,g.h,g.w],"dtype":"f32le"})}
fn objective()->Value{json!({"kind":"mse","output":OUTPUT,"target":TARGET,"validity":VALIDITY,"weight":0.5})}
pub(crate) fn graph_has_branch(g:&Value)->bool{g["nodes"].as_array().is_some_and(|nodes|nodes.iter().any(|r|r["attrs"]["optionalSpecialist"]==ID))}
pub(crate) fn base_output(g:&Value,b:&mut Budget<'_>)->Result<usize>{let(_,conv,_)=anchor(g,b)?;Ok(conv)}
fn rewire(w:&mut Value,aliases:&BTreeMap<String,String>)->Result<()>{
    let s=w.as_str().ok_or("E_MODEL: actual retained velocity operand")?;
    if let Some(next)=aliases.get(s){*w=json!(next);}
    else if s.starts_with("value/"){return Err("E_MODEL: exact retained velocity edge".into());}Ok(())
}
fn extend(old:&Value,norm:usize,conv:usize,g:Layout,b:&mut Budget<'_>)->Result<Value>{
    let original=rows(old)?;let extra=branch(norm,conv,g,b)?;
    if old["outputs"]["velocity"]!=edge(conv){return Err("E_MODEL: actual predecessor velocity prior to coarse composition".into());}
    let mut new=old.clone();let mut all=original[..=conv].to_vec();all.extend(extra);
    let mut aliases=(0..=conv).map(|i|(edge(i),edge(i))).collect::<BTreeMap<_,_>>();
    aliases.insert(edge(conv),edge(all.len()-1));
    for (i,row) in original.iter().enumerate().skip(conv+1){
        b.branch()?;if row["id"]!=edge(i){return Err("E_MODEL: canonical retained velocity graph".into());}
        let mut node=row.clone();let id=edge(all.len());for w in node["inputs"].as_array_mut().ok_or("E_MODEL: exact retained velocity inputs")?{rewire(w,&aliases)?;}
        node["id"]=json!(id);aliases.insert(edge(i),id);all.push(node);
    }
    for w in new["outputs"].as_object_mut().ok_or("E_MODEL: exact retained velocity outputs")?.values_mut(){rewire(w,&aliases)?;}
    let (tail,output)=teacher(g,new["outputs"]["velocity"].as_str().ok_or("E_MODEL: actual composed velocity")?,all.len());all.extend(tail);
    new["nodes"]=json!(all);new["inputs"][SUPPORT]=descriptor(g);new["outputs"][OUTPUT]=json!(output);
    for(name,d)in declarations(g){if new["parameters"].get(&name).is_some(){return Err("E_CONFLICT: acquired coarse slot already exists".into());}new["parameters"][&name]=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()});}Ok(new)
}
pub(crate) fn verify_tail(profile:&Value,g:&Value,start:usize,b:&mut Budget<'_>)->Result<()>{
    let start=super::flow_detail::skip(profile,g,start)?;
    if !enabled(profile){
        if rows(g)?.len()!=start||g["inputs"].get(SUPPORT).is_some()||g["outputs"].get(OUTPUT).is_some(){return Err("E_MODEL: undeclared hierarchical velocity teacher".into());}return Ok(());
    }
    let(_,_,layout)=anchor(g,b)?;let (tail,output)=teacher(layout,g["outputs"]["velocity"].as_str().ok_or("E_MODEL: actual composed velocity")?,start);
    if rows(g)?.get(start..start+tail.len())!=Some(tail.as_slice())||g["inputs"][SUPPORT]!=descriptor(layout)||g["outputs"][OUTPUT]!=output{
        return Err("E_MODEL: exact original hierarchical velocity teacher".into());}
    fine::verify_tail(profile,g,start+tail.len(),b)
}
pub(crate) fn verify_objectives(profile:&Value,g:&Value,stage:&Value,b:&mut Budget<'_>)->Result<()>{
    let _=g;let _=b;let rows=stage["objectives"].as_array().ok_or("E_MODEL: exact coarse velocity objectives")?;
    let count=rows.iter().filter(|r|r["output"]==OUTPUT||r["target"]==format!("/{TARGET}")||r["validity"]==format!("/{VALIDITY}")).count();
    if !enabled(profile){if count!=0||stage["inputs"].get(SUPPORT).is_some(){return Err("E_MODEL: undeclared coarse velocity objective".into());}return Ok(());}
    let mut expect=objective();expect["target"]=json!(format!("/{TARGET}"));expect["validity"]=json!(format!("/{VALIDITY}"));
    if count!=1||!rows.contains(&expect)||stage["inputs"][SUPPORT]!=format!("/{SUPPORT}"){return Err("E_MODEL: actual original coarse velocity objective".into());}Ok(())
}
fn roles(a:&Value)->Option<[&'static str;2]>{Some([match a["profile"].as_str()?{"E01"=>"image-flow","E02"=>"realistic-image-flow",_=>return None},"native-conditioning"])}
pub(crate) fn verify(a:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(roles)=roles(a)else{return Ok(())};let p=&a["source"]["imageProfile"];
    if !enabled(p){if a["parameters"].as_object().is_some_and(|m|m.keys().any(|v|v.starts_with(PREFIX))){return Err("E_MODEL: undeclared acquired coarse velocity".into());}return Ok(());}
    let mut prior=None;
    for role in roles{
        let g=&a["programs"][role];let (norm,conv,layout)=anchor(g,b)?;
        if prior.is_some_and(|p|p!=layout){return Err("E_MODEL: same shared hierarchical velocity lattice".into());}prior=Some(layout);
        let expected=branch(norm,conv,layout,b)?;
        if rows(g)?.get(conv+1..conv+1+expected.len())!=Some(expected.as_slice())||
            (!fine::enabled(p)&&g["outputs"]["velocity"]!=edge(conv+expected.len()))||
            rows(g)?.iter().filter(|r|r["attrs"]["optionalSpecialist"]==ID).count()!=1{return Err("E_MODEL: actual exact composed hierarchical velocity".into());}
        let names=declarations(layout);
        for(name,d)in &names{
            if a["parameters"][name]!=*d||g["parameters"][name]!=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()})||
                a["source"]["parameterNames"][name]!=name.strip_prefix("parameter/").unwrap(){return Err("E_MODEL: exact shared coarse velocity learned slot".into());}
        }
        if g["parameters"].as_object().is_none_or(|v|v.keys().any(|k|k.starts_with(PREFIX)&&!names.contains_key(k))){return Err("E_MODEL: unbound coarse velocity learned slot".into());}
    }Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let Some(roles)=roles(a)else{return Ok(None)};let p=&a["source"]["imageProfile"];
    if !super::scene_grid::enabled(p)||!super::foundation::enabled(p)||!super::radiance::enabled(p)||p["corpusFlowProjection"]["selfSupervision"].get("hierarchicalCoarseVelocity").is_some(){return Ok(None);}
    verify(a,b)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let (n0,c0,g)=anchor(&a["programs"][roles[0]],b)?;let(n1,c1,other)=anchor(&a["programs"][roles[1]],b)?;
    if g!=other{return Err("E_MODEL: actual shared coarse velocity mirrors".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual hierarchical velocity metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];
    a["programs"][roles[0]]=extend(&a["programs"][roles[0]],n0,c0,g,b)?;
    a["programs"][roles[1]]=extend(&a["programs"][roles[1]],n1,c1,g,b)?;
    for (name,d) in declarations(g){a["parameters"][&name]=d;a["source"]["parameterNames"][&name]=json!(name.strip_prefix("parameter/").unwrap());}
    let id=a["profile"].as_str().ok_or("E_MODEL: actual coarse velocity profile")?.to_owned();
    for role in roles{
        let boundary=&mut a["boundaries"][role];
        let mut support=boundary["inputs"]["state"].clone();support["semantic_id"]=json!(format!("asterion:{id}/{SUPPORT}"));
        boundary["inputs"][SUPPORT]=support;
        let mut output=boundary["outputs"]["velocity"].clone();output["semantic_id"]=json!(format!("asterion:{id}/{OUTPUT}"));boundary["outputs"][OUTPUT]=output;
    }
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["hierarchicalCoarseVelocity"]=json!(POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    for role in roles{
        let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|row|row["entry"]==role)).ok_or("E_MODEL: actual coarse velocity curriculum")?;
        stage["inputs"][SUPPORT]=json!(SUPPORT);stage["objectives"].as_array_mut().ok_or("E_MODEL: actual coarse velocity objective list")?.push(objective());
    }
    verify(&next["architecture"],b)?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: actual hierarchical generation changed retained weights, other objectives or optimizer".into());}
    let a=&old["architecture"]["parameters"];let z=&new["architecture"]["parameters"];
    let names=z.as_object().ok_or("E_MODEL: coarse velocity learned catalog")?.keys().filter(|k|a.get(*k).is_none()).cloned().collect::<BTreeSet<_>>();
    if names.len()!=6||names.iter().any(|k|!k.starts_with(PREFIX)){return Err("E_MODEL: exact six coarse velocity learned slots".into());}Ok(names)
}
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=&old["architecture"];let roles=roles(a).ok_or("E_MODEL: actual hierarchical Artwork capacity")?;
    let(n,c,g)=anchor(&a["programs"][roles[0]],b)?;
    let elements=|shape:&Value|->Result<u64>{Ok(u64::try_from(crate::owned_inference::extent(&crate::owned_inference::integers(shape)?)?)?)};
    let learned=declarations(g).values().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(elements(&row["shape"])?).ok_or("E_LIMIT: actual coarse velocity parameters")?)})?;
    let nodes=branch(n,c,g,b)?;let total=nodes.iter().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(elements(&row["shape"])?).ok_or("E_LIMIT: actual coarse velocity activations")?)})?;
    let (cells,r,c,l)=(g.cells()as u128,g.r as u128,g.c as u128,g.l as u128);
    let macs=u64::try_from(cells*r*c+cells*12*r*r+2*cells*cells*r+cells*r*l)?;
    Ok(json!({"schema":POLICY,"identity":ID,"latentGrid":[g.h,g.w],"coarseGrid":[g.gh,g.gw],"factor":g.f,"rank":g.r,"heads":g.heads,"newParameters":learned,
        "masterAndAdamBytes":learned.checked_mul(20).ok_or("E_LIMIT: coarse durable bytes")?,"retainedAndRollbackBytes":learned.checked_mul(40).ok_or("E_LIMIT: coarse rollback bytes")?,
        "sumOfNewNodeF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: coarse activation bytes")?,"newForwardDenseMultiplyAccumulates":macs,"fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
/// Exact area support from the same original latent validity used by the
/// full-resolution objective. No padding or unseen source values are
/// introduced as learning supervision.
pub(crate) fn targets(graph:&Value,velocity:&Tensor,valid:&Tensor,b:&mut Budget<'_>)->Result<(Tensor,Tensor,Tensor)>{
    let(_,_,g)=anchor(graph,b)?;if velocity.shape!=vec![1,g.l,g.h,g.w]||velocity.shape!=valid.shape{return Err("E_SHAPE: actual hierarchical observed velocity target".into());}
    if valid.values[..g.n()].iter().any(|x|!x.is_finite()||!(0.0..=1.0).contains(x))||
        (1..g.l).any(|k|valid.values[k*g.n()..(k+1)*g.n()]!=valid.values[..g.n()]){return Err("E_EVIDENCE: exact shared native latent observation support".into());}
    b.charge((velocity.values.len()as u64).checked_mul(10).ok_or("E_LIMIT: actual coarse target work")?,0)?;
    let mut mass=vec![0f64;g.cells()];let mut sum=vec![0f64;g.cells()*g.l];
    for y in 0..g.h{b.check()?;for x in 0..g.w{
        let i=y*g.w+x;let cell=(y/g.f)*g.gw+x/g.f;let weight=valid.values[i];
        mass[cell]+=weight as f64;
        for c in 0..g.l{sum[cell*g.l+c]+=(velocity.values[c*g.n()+i]*weight)as f64;}
    }}
    let mut value=Vec::with_capacity(sum.len());let mut mask=Vec::with_capacity(sum.len());let area=(g.f*g.f)as f64;
    for k in 0..g.cells(){let denominator=(mass[k]/area)as f32;
        for c in 0..g.l{value.push(if denominator>0.{((sum[k*g.l+c]/area)as f32)/denominator}else{0.});mask.push(denominator);}
    }
    Ok((Tensor::new(vec![1,1,g.h,g.w],valid.values[..g.n()].to_vec())?,Tensor::new(vec![1,g.cells(),g.l],value)?,Tensor::new(vec![1,g.cells(),g.l],mask)?))
}
#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    use crate::owned_inference as ni;
    #[test]fn lifted_coarse_velocity_preserves_actual_local_differences_and_partial_grid()->Result<()>{
        let g=Layout{h:3,w:5,c:2,l:1,f:2,gh:2,gw:3,r:2,heads:1};
        let mut graph=Builder{start:0,nodes:Vec::new()};let output=graph.lift("coarse".into(),g);
        let cancel=AtomicBool::new(false);let mut b=ni::Budget::new(1<<20,10000);
        let mut saved=BTreeMap::from([("coarse".to_owned(),Tensor::new(vec![1,6,1],vec![1.,2.,3.,4.,5.,6.])?)]);
        for node in graph.nodes{
            let args=node["inputs"].as_array().unwrap().iter().map(|w|&saved[w.as_str().unwrap()]).collect::<Vec<_>>();
            let out=ni::primitive_reference(node["op"].as_str().unwrap(),&args,&node["attrs"],&mut b,&cancel)?;
            assert_eq!(json!(out.shape),node["shape"]);saved.insert(node["id"].as_str().unwrap().to_owned(),out);
        }
        let lifted=&saved[&output];assert_eq!(lifted.values,[1.,1.,2.,2.,3.,1.,1.,2.,2.,3.,4.,4.,5.,5.,6.]);
        let old=(0..15).map(|x|x as f32).collect::<Vec<_>>();
        let combined=old.iter().zip(&lifted.values).map(|(a,z)|a+z).collect::<Vec<_>>();
        for y in 0..3{for x in [0,2]{let i=y*5+x;assert_eq!(combined[i+1]-combined[i],old[i+1]-old[i]);}}
        Ok(())
    }
    #[test]fn source_free_and_conditioned_graphs_share_neutral_coarse_velocity_and_original_teacher()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for id in ["E01","E02"]{
            let mut old=super::super::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":super::super::typed_observation::RELATIONAL_POLICY,"reviewedSpatialFields":super::super::typed_observation::SPATIAL_POLICY});
            let old=super::super::radiance::construct(&old,&mut b)?.unwrap();
            let old=super::super::foundation::construct(&old,&mut b)?.unwrap();
            let old=super::super::foundation_context::construct(&old,&mut b)?.unwrap();
            let old=super::super::scene_grid::construct(&old,&mut b)?.unwrap();
            let next=construct(&old,&mut b)?.unwrap();
            let slots=exact_successor(&old,&next,&mut b)?;assert_eq!(slots.len(),6);
            let a=&old["architecture"];let z=&next["architecture"];
            assert!(a["parameters"].as_object().unwrap().iter().all(|(k,v)|z["parameters"][k]==*v));
            assert_eq!(z["parameters"][format!("{PREFIX}out.weight")]["initializer"],json!({"kind":"constant","value":0.0}));
            super::super::growth::anchors(&next,&mut b)?;
            for role in roles(a).unwrap(){
                let graph=&z["programs"][role];let(norm,conv,g)=anchor(graph,&mut b)?;
                assert_eq!(rows(graph)?[..=conv],rows(&a["programs"][role])?[..=conv]);
                let expected=branch(norm,conv,g,&mut b)?;
                assert_eq!(rows(graph)?[conv+1..conv+1+expected.len()],expected);
                let mut target=vec![0f32;g.n()*g.l];let mut valid=vec![1f32;g.n()*g.l];
                for k in 0..g.l{target[k*g.n()]=100.;valid[k*g.n()]=0.;target[k*g.n()+1]=15.;}
                let velocity=Tensor::new(vec![1,g.l,g.h,g.w],target)?;let valid=Tensor::new(velocity.shape.clone(),valid)?;
                let (_,coarse,coverage)=targets(graph,&velocity,&valid,&mut b)?;
                assert_eq!(coarse.values[0],15./(g.f*g.f-1) as f32);assert_eq!(coverage.values[0],(g.f*g.f-1)as f32/(g.f*g.f)as f32);
            }
        }Ok(())
    }
}
