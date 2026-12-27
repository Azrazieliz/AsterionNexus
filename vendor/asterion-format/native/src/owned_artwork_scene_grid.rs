//! Actual learned two-dimensional global scene attention. Historic flow
//! averages a flattened raster before attention, collapsing horizontal
//! information in row-aligned pools. Preserve that entire learned course,
//! while adding one independently selectable neutral residual with honest
//! 2-D receptive cells and separately represented horizontal/vertical
//! coordinates. Native training uses its existing observed velocity and
//! decoder objectives, with no semantic target manufactured by this branch.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="exact-neutral-2d-scene-attention/1";
pub(crate) const ID:&str="artwork-scene-grid";
const PREFIX:&str="parameter/evolution.artwork-scene-grid.";
pub(crate) fn enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["globalSceneGrid"]==POLICY
}
fn edge(i:usize)->String{format!("value/{i:08}")}
fn rows(g:&Value)->Result<&[Value]>{g["nodes"].as_array().map(Vec::as_slice).ok_or("E_MODEL: actual Artwork scene grid graph".into())}
fn producer(g:&[Value],w:&Value)->Result<usize>{
    let i=w.as_str().and_then(|s|s.strip_prefix("value/")).and_then(|s|s.parse::<usize>().ok()).filter(|i|*i<g.len()).ok_or("E_MODEL: actual learned scene grid edge")?;
    if g[i]["id"]!=*w||*w!=edge(i){return Err("E_MODEL: canonical actual scene grid edge".into());}Ok(i)
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Layout{h:usize,w:usize,c:usize,ph:usize,pw:usize,r:usize,heads:usize}
fn pooled_grid(h:usize,w:usize,previous:usize)->Result<[usize;2]>{
    if h<2||w<2||previous<4{return Err("E_MODEL: actual 2D scene pooling requires two axes".into());}
    // Balance normalized receptive extents. Keep the inherited global
    // attention's key count as a computational budget (not a resolution
    // limit); future wider courses can grow independently. Prefer exact
    // equal area cells, then similar x/y scale, then more distinct cells.
    let mut best:Option<(f64,usize,usize)>=None;
    for y in 2..=h.min(previous/2){
        let max_x=w.min(previous/y);
        if max_x<2{continue}
        for x in 2..=max_x{
            let exact=h%y==0&&w%x==0;
            let balance=(y as f64/h as f64-x as f64/w as f64).abs()/(y as f64/h as f64+x as f64/w as f64);
            let occupancy=(y*x)as f64/previous as f64;
            // The aggregate score avoids selecting a tiny square merely
            // because its aspect is exact. A small fractional-cell penalty
            // favors stable native interval boundaries when alternatives tie.
            let quality=occupancy*(1.0-balance)*(if exact{1.0}else{0.98});
            if best.as_ref().is_none_or(|(q,_,_)|quality>*q){best=Some((quality,y,x));}
        }
    }
    let (_,y,x)=best.ok_or("E_MODEL: actual balanced scene grid support")?;Ok([y,x])
}
fn anchor(g:&Value,b:&mut Budget<'_>)->Result<(usize,Layout)>{
    let all=rows(g)?;
    let shape:[usize;4]=serde_json::from_value(g["inputs"]["state"]["shape"].clone())?;
    let [batch,_,h,w]=shape;if batch!=1{return Err("E_MODEL: actual scene grid native image batch".into());}
    let n=h.checked_mul(w).ok_or("E_LIMIT: actual image latent grid")?;
    b.charge(all.len()as u64,0)?;
    // Anchor the latest existing global-attention residual, before its
    // following learned native-conditioning and feed-forward blocks.
    let i=all.iter().rposition(|r|r["op"]=="linear"&&r["inputs"][1].as_str().is_some_and(|x|x.starts_with("parameter/blocks.")&&x.ends_with(".global_attention.out.weight"))).ok_or("E_MODEL: actual Artwork global continuation")?;
    if i+1>=all.len()||all[i+1]["op"]!="add"||all[i+1]["inputs"][1]!=all[i]["id"]{
        return Err("E_MODEL: exact existing Artwork global residual".into());}
    let residual=&all[i+1];let [one,cells,c]:[usize;3]=serde_json::from_value(residual["shape"].clone())?;
    let attn=producer(all,&all[i]["inputs"][0])?;
    if one!=1||cells!=n||c==0||attn>=i||all[attn]["op"]!="attention"{return Err("E_MODEL: actual learned global attention shape".into());}
    let a=&all[attn];let k=producer(all,&a["inputs"][1])?;let v=producer(all,&a["inputs"][2])?;
    let pool=producer(all,&all[k]["inputs"][0])?;
    if all[k]["op"]!="linear"||all[v]["op"]!="linear"||all[k]["inputs"][0]!=all[v]["inputs"][0]||
        all[pool]["op"]!="adaptive_avg_pool"||all[pool]["shape"][0]!=1||all[pool]["shape"][2]!=c{
        return Err("E_MODEL: historic global attention must use the actual shared flattened pool".into());}
    let previous=usize::try_from(all[pool]["attrs"]["length"].as_u64().ok_or("E_MODEL: actual learned global key count")?)?;
    let heads=usize::try_from(a["attrs"]["heads"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual learned global attention heads")?)?;
    let width=a["shape"][2].as_u64().ok_or("E_MODEL: actual global learned head width")? as usize;
    if width==0||width%heads!=0||width!=c{return Err("E_MODEL: actual learned global head partition".into());}
    b.charge((h.min(previous/2)as u64).checked_mul(w.min(previous/2)as u64).ok_or("E_LIMIT: actual scene pooling plan")?,0)?;
    let [ph,pw]=pooled_grid(h,w,previous)?;
    // One existing per-head feature width for each spatial axis. Unlike
    // a dense extra C×C attention, this independently learnable subspace
    // focuses its physical capacity on layout; no architectural ceiling.
    let specialized_heads=heads.min(2);let r=(width/heads).checked_mul(specialized_heads).ok_or("E_LIMIT: learned scene grid width")?;
    Ok((i+1,Layout{h,w,c,ph,pw,r,heads:specialized_heads}))
}
struct Builder{first:usize,nodes:Vec<Value>}
impl Builder{
    fn add(&mut self,op:&str,inputs:Vec<String>,shape:Value,attrs:Value)->String{
        let id=edge(self.first+self.nodes.len());self.nodes.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));id
    }
    fn reshape(&mut self,input:String,shape:Value)->String{self.add("reshape",vec![input],shape.clone(),json!({"shape":shape}))}
    fn transpose(&mut self,input:String,shape:Value,axes:Value)->String{self.add("transpose",vec![input],shape,json!({"permutation":axes}))}
    fn avg(&mut self,input:String,shape:Value,length:usize)->String{self.add("adaptive_avg_pool",vec![input],shape,json!({"length":length}))}
    fn linear(&mut self,input:String,slots:usize,width:usize,name:&str)->String{self.add("linear",vec![input,format!("{PREFIX}{name}")],json!([1,slots,width]),json!({}))}
    fn pooled(&mut self,input:String,g:Layout,d:usize)->String{
        let grid=self.reshape(input,json!([g.h,g.w,d]));
        let horizontal=self.avg(grid,json!([g.h,g.pw,d]),g.pw);
        let transposed=self.transpose(horizontal,json!([g.pw,g.h,d]),json!([1,0,2]));
        let vertical=self.avg(transposed,json!([g.pw,g.ph,d]),g.ph);
        let rect=self.transpose(vertical,json!([g.ph,g.pw,d]),json!([1,0,2]));
        self.reshape(rect,json!([1,g.ph*g.pw,d]))
    }
}
fn declarations(g:Layout)->BTreeMap<String,Value>{
    let mut out=BTreeMap::new();
    let mut add=|name:&str,shape:Value,init:Value|{out.insert(format!("{PREFIX}{name}"),json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":init}));};
    add("norm",json!([g.c]),json!({"kind":"constant","value":1.0}));
    for name in ["q.weight","k.weight","v.weight"]{add(name,json!([g.r,g.c]),json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(g.c as f64)}));}
    add("position.weight",json!([g.r,4]),json!({"kind":"normal","mean":0.0,"standard_deviation":0.5}));
    add("out.weight",json!([g.c,g.r]),json!({"kind":"constant","value":0.0}));
    out
}
fn branch(g:Layout,at:usize,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let n=g.h.checked_mul(g.w).ok_or("E_LIMIT: actual 2D scene cells")?;
    let keys=g.ph.checked_mul(g.pw).ok_or("E_LIMIT: actual pooled scene cells")?;
    b.charge((g.h as u64+g.w as u64).checked_mul(8).ok_or("E_LIMIT: explicit scene coordinate rows")?+64,0)?;
    let parent=edge(at);let mut z=Builder{first:at+1,nodes:Vec::new()};
    let normalized=z.add("rms_norm",vec![parent.clone(),format!("{PREFIX}norm")],json!([1,n,g.c]),json!({"epsilon":1e-6}));
    let pooled=z.pooled(normalized.clone(),g,g.c);
    // Existing position_grid sums sinusoids along all axes, making (x,y)
    // and (y,x) position contributions indistinguishable. Keep physically
    // separate normalized horizontal/vertical coordinates, including their
    // quadratic basis. This is spatial representation, not artistic data.
    let axis=|len:usize| (0..len).flat_map(|i|{let v=(2.0*(i as f64+0.5)/len as f64)-1.0;[v,v*v]}).collect::<Vec<_>>();
    let gy=z.add("constant",vec![],json!([g.h,1,2]),json!({"shape":[g.h,1,2],"values":axis(g.h)}));
    let gx=z.add("constant",vec![],json!([1,g.w,2]),json!({"shape":[1,g.w,2],"values":axis(g.w)}));
    let gy=z.add("expand",vec![gy],json!([g.h,g.w,2]),json!({"shape":[g.h,g.w,2]}));
    let gx=z.add("expand",vec![gx],json!([g.h,g.w,2]),json!({"shape":[g.h,g.w,2]}));
    let coords=z.add("concat",vec![gy,gx],json!([g.h,g.w,4]),json!({"axis":2}));
    let coords=z.reshape(coords,json!([1,n,4]));
    let coarse=z.pooled(coords.clone(),g,4);
    let q=z.linear(normalized,n,g.r,"q.weight");let k=z.linear(pooled.clone(),keys,g.r,"k.weight");let v=z.linear(pooled,keys,g.r,"v.weight");
    let qp=z.linear(coords,n,g.r,"position.weight");let kp=z.linear(coarse,keys,g.r,"position.weight");
    let q=z.add("add",vec![q,qp],json!([1,n,g.r]),json!({}));let k=z.add("add",vec![k,kp],json!([1,keys,g.r]),json!({}));
    let attention=z.add("attention",vec![q,k,v],json!([1,n,g.r]),json!({"heads":g.heads,"causal":false}));
    let projected=z.linear(attention,n,g.c,"out.weight");
    z.add("add",vec![parent,projected],json!([1,n,g.c]),json!({"optionalSpecialist":ID}));
    Ok(z.nodes)
}
fn rewire(w:&mut Value,aliases:&BTreeMap<String,String>)->Result<()>{
    let s=w.as_str().ok_or("E_MODEL: actual retained scene operand")?;
    if let Some(next)=aliases.get(s){*w=json!(next);}
    else if s.starts_with("value/"){return Err("E_MODEL: unbound retained scene edge".into());}Ok(())
}
fn graft(old:&Value,at:usize,g:Layout,b:&mut Budget<'_>)->Result<Value>{
    let original=rows(old)?;let add=branch(g,at,b)?;let n=add.len();let mut next=old.clone();
    let mut all=original[..=at].to_vec();all.extend(add);
    let mut aliases=(0..=at).map(|i|(edge(i),edge(i))).collect::<BTreeMap<_,_>>();
    aliases.insert(edge(at),edge(at+n));
    for (i,row) in original.iter().enumerate().skip(at+1){b.branch()?;if row["id"]!=edge(i){return Err("E_MODEL: canonical retained scene graph".into());}
        let mut node=row.clone();let id=edge(all.len());for w in node["inputs"].as_array_mut().ok_or("E_MODEL: retained scene operands")?{rewire(w,&aliases)?;}
        node["id"]=json!(id);aliases.insert(edge(i),id);all.push(node);
    }
    next["nodes"]=json!(all);
    for w in next["outputs"].as_object_mut().ok_or("E_MODEL: exact scene graph outputs")?.values_mut(){rewire(w,&aliases)?;}
    for (name,d) in declarations(g){if next["parameters"].get(&name).is_some(){return Err("E_CONFLICT: actual scene learned parameter already exists".into());}
        next["parameters"][&name]=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()});}
    Ok(next)
}
fn roles(a:&Value)->Option<[&'static str;2]>{
    Some([match a["profile"].as_str()?{"E01"=>"image-flow","E02"=>"realistic-image-flow",_=>return None},"native-conditioning"])
}
pub(crate) fn verify(a:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(roles)=roles(a)else{return Ok(())};let profile=&a["source"]["imageProfile"];
    if !enabled(profile){
        if a["parameters"].as_object().is_some_and(|m|m.keys().any(|k|k.starts_with(PREFIX))){return Err("E_MODEL: undeclared acquired Artwork scene grid".into());}
        return Ok(());
    }
    let mut mirror=None;
    for role in roles{
        let g=&a["programs"][role];let (at,layout)=anchor(g,b)?;
        if mirror.is_some_and(|x|x!=layout){return Err("E_MODEL: same shared scene grid mirrors".into());}mirror=Some(layout);
        let expected=branch(layout,at,b)?;let rows=rows(g)?;
        if rows.get(at+1..at+1+expected.len())!=Some(expected.as_slice())||
            rows.iter().filter(|r|r["attrs"]["optionalSpecialist"]==ID).count()!=1{
            return Err("E_MODEL: exact learned 2D scene grid branch".into());}
        let names=declarations(layout);
        for (name,d) in &names{
            if a["parameters"][name]!=*d||g["parameters"][name]!=json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()})||
                a["source"]["parameterNames"][name]!=name.strip_prefix("parameter/").unwrap(){
                return Err("E_MODEL: exact shared scene learned slots".into());}
        }
        if g["parameters"].as_object().is_none_or(|p|p.keys().any(|k|k.starts_with(PREFIX)&&!names.contains_key(k))){return Err("E_MODEL: unbound scene learned slots".into());}
    }
    Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let Some(roles)=roles(a)else{return Ok(None)};let profile=&a["source"]["imageProfile"];
    if !super::foundation_context::enabled(profile)||profile["corpusFlowProjection"]["selfSupervision"].get("globalSceneGrid").is_some(){return Ok(None);}
    verify(a,b)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let (i,g)=anchor(&a["programs"][roles[0]],b)?;let (j,z)=anchor(&a["programs"][roles[1]],b)?;
    if g!=z{return Err("E_MODEL: source-free/source-conditioned learned scene geometry differs".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual scene grid migration metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];
    a["programs"][roles[0]]=graft(&a["programs"][roles[0]],i,g,b)?;
    a["programs"][roles[1]]=graft(&a["programs"][roles[1]],j,g,b)?;
    for (name,d) in declarations(g){a["parameters"][&name]=d;a["source"]["parameterNames"][&name]=json!(name.strip_prefix("parameter/").unwrap());}
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["globalSceneGrid"]=json!(POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    verify(a,b)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: actual neutral 2D scene grid changed the retained graph, policy or optimizer".into());}
    let old=&old["architecture"]["parameters"];let new=&new["architecture"]["parameters"];
    let names=new.as_object().ok_or("E_MODEL: exact new scene slots")?.keys().filter(|name|old.get(*name).is_none()).cloned().collect::<BTreeSet<_>>();
    if names.len()!=6||names.iter().any(|k|!k.starts_with(PREFIX)){return Err("E_MODEL: exact six independent scene learned slots".into());}Ok(names)
}
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=&old["architecture"];let roles=roles(a).ok_or("E_MODEL: actual Artwork scene capability")?;
    let (at,g)=anchor(&a["programs"][roles[0]],b)?;
    let elements=|shape:&Value|->Result<u64>{
        let d=crate::owned_inference::integers(shape)?;
        Ok(u64::try_from(crate::owned_inference::extent(&d)?)?)
    };
    let count=declarations(g).values().try_fold(0u64,|sum,row|->Result<u64>{sum.checked_add(elements(&row["shape"])?).ok_or_else(||"E_LIMIT: exact new scene capacity".into())})?;
    let actual=branch(g,at,b)?;let mut total=0u64;let mut largest=0u64;
    for row in &actual{
        let n=elements(&row["shape"])?;total=total.checked_add(n).ok_or("E_LIMIT: scene intermediate elements")?;largest=largest.max(n);
    }
    let n=(g.h as u128)*(g.w as u128);let k=(g.ph as u128)*(g.pw as u128);let c=g.c as u128;let r=g.r as u128;
    // Dense linear/attention MACs from actual declared shapes. Other
    // elementwise/pooling/normalization operations, backward, optimizer
    // and kernel workspace are not included in this forward measure.
    let macs=u64::try_from(2*(n+k)*c*r+4*(n+k)*r+2*n*k*r)?;
    Ok(json!({"schema":POLICY,"identity":ID,"latentGrid":[g.h,g.w],"pooledSceneGrid":[g.ph,g.pw],"rank":g.r,"heads":g.heads,"newParameters":count,
        "masterAndAdamBytes":count.checked_mul(20).ok_or("E_LIMIT: scene acquired durable state")?,"retainedAndRollbackBytes":count.checked_mul(40).ok_or("E_LIMIT: scene retained and rollback state")?,
        "newForwardNodeCount":actual.len(),"sumOfNewNodeF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: scene actual activation bytes")?,
        "largestNewNodeF32Bytes":largest.checked_mul(4).ok_or("E_LIMIT: scene actual individual activation")?,"newForwardDenseMultiplyAccumulates":macs,
        "fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    use crate::owned_inference::{self as ni,Tensor};
    fn run(nodes:&[Value],input:&Tensor)->Result<Tensor>{
        let stop=AtomicBool::new(false);let mut b=ni::Budget::new(1<<24,10_000_000);let mut values=BTreeMap::from([("input".to_owned(),input.clone())]);
        for node in nodes{
            let args=node["inputs"].as_array().unwrap().iter().map(|w|&values[w.as_str().unwrap()]).collect::<Vec<_>>();
            let output=ni::primitive_reference(node["op"].as_str().unwrap(),&args,&node["attrs"],&mut b,&stop)?;
            assert_eq!(json!(output.shape),node["shape"]);values.insert(node["id"].as_str().unwrap().to_owned(),output);
        }Ok(values.remove(nodes.last().unwrap()["id"].as_str().unwrap()).unwrap())
    }
    #[test]fn actual_two_axis_pool_retains_horizontal_information_lost_by_old_row_pool()->Result<()>{
        let g=Layout{h:4,w:4,c:1,ph:2,pw:2,r:2,heads:1};
        let left=Tensor::new(vec![1,16,1],vec![1.,1.,0.,0.].repeat(4))?;
        let right=Tensor::new(vec![1,16,1],vec![0.,0.,1.,1.].repeat(4))?;
        let cancel=AtomicBool::new(false);let mut b=ni::Budget::new(1<<20,1000);
        let a=ni::primitive_reference("adaptive_avg_pool",&[&left],&json!({"length":4}),&mut b,&cancel)?;
        let z=ni::primitive_reference("adaptive_avg_pool",&[&right],&json!({"length":4}),&mut b,&cancel)?;
        assert_eq!(a.values,z.values);
        let mut graph=Builder{first:0,nodes:Vec::new()};graph.pooled("input".into(),g,1);
        let a=run(&graph.nodes,&left)?;let z=run(&graph.nodes,&right)?;
        assert_eq!(a.values,vec![1.,0.,1.,0.]);assert_eq!(z.values,vec![0.,1.,0.,1.]);
        Ok(())
    }
    #[test]fn enrolled_actual_scene_branch_is_neutral_independent_and_preserves_old_flow()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for id in ["E01","E02"]{
            let mut old=super::super::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":super::super::typed_observation::RELATIONAL_POLICY,"reviewedSpatialFields":super::super::typed_observation::SPATIAL_POLICY});
            let old=super::super::foundation::construct(&old,&mut b)?.unwrap();
            let old=super::super::foundation_context::construct(&old,&mut b)?.unwrap();
            let cap=capacity(&old,&mut b)?;
            let next=construct(&old,&mut b)?.unwrap();let names=exact_successor(&old,&next,&mut b)?;
            assert_eq!(names.len(),6);assert_eq!(cap["newParameters"],148224);
            let a=&old["architecture"];let z=&next["architecture"];
            assert!(a["parameters"].as_object().unwrap().iter().all(|(k,v)|z["parameters"][k]==*v));
            assert_eq!(z["parameters"][format!("{PREFIX}out.weight")]["initializer"],json!({"kind":"constant","value":0.0}));
            assert_eq!(old["acquisition"],next["acquisition"]);
            for role in roles(a).unwrap(){
                let before=&a["programs"][role];let after=&z["programs"][role];
                let (index,layout)=anchor(before,&mut b)?;assert_eq!(rows(before)?[..=index],rows(after)?[..=index]);
                let generated=branch(layout,index,&mut b)?;assert_eq!(rows(after)?[index+1..index+1+generated.len()],generated);
                let mut numeric=ni::Budget::new(1<<28,100_000_000);
                let route=ni::route_specialists(after,&json!([]),&mut numeric,&cancel)?.0;
                assert!(route["parameters"].as_object().unwrap().keys().all(|k|!k.starts_with(PREFIX)));
                assert_eq!(route["nodes"].as_array().unwrap().len(),rows(before)?.len());
            }
            let mut tampered=next.clone();tampered["architecture"]["parameters"][format!("{PREFIX}out.weight")]["initializer"]["value"]=json!(0.1);
            assert!(exact_successor(&old,&tampered,&mut b).is_err());assert!(verify(&tampered["architecture"],&mut b).is_err());
        }Ok(())
    }
}
