//! Source-authored glTF local translations in actual rest-skeleton scale.
//! Preserve original parent axes and transfer normalized displacement to
//! the target's own rest span; never infer metric depth from raster motion.
use crate::{Result,owned_inference::Budget,owned_spatial_corpus_surface::rig::{Matrix,identity,mul,inverse}};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
pub(crate) const MARKER:&str="actual-authored-local-metric-translation/3";
pub(crate) const SUFFIX:&str="-spatial-travel-v3";
pub(crate) type V=[f64;3];
fn point(m:Matrix,p:V)->V{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
fn origin(m:Matrix)->V{[m[0][3],m[1][3],m[2][3]]}
fn norm(v:V)->f64{v.iter().fold(0f64,|n,x|n.hypot(*x))}
pub(crate) fn metric_scales(doc:&gltf::Document,active:&BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<usize,f64>>{
    let n=doc.nodes().len();b.reserve((n as u64).checked_mul(400).ok_or("E_LIMIT: actual translation metric rest hierarchy")?)?;
    let mut parent=vec![None;n];let mut joints=BTreeSet::new();let mut local=vec![identity();n];
    for node in doc.nodes().filter(|n|active.contains(&n.index())){
        b.charge(96,c)?;let i=node.index();let m=node.transform().matrix();local[i]=std::array::from_fn(|r|std::array::from_fn(|c|f64::from(m[c][r])));
        for child in node.children(){if active.contains(&child.index()){parent[child.index()]=Some(i);}}
        if let Some(skin)=node.skin(){for joint in skin.joints(){if active.contains(&joint.index()){joints.insert(joint.index());}}}
    }
    let mut world=vec![identity();n];let mut done=vec![false;n];
    for &i in active{let mut path=Vec::new();let mut a=Some(i);
        while let Some(k)=a{if done[k]{break;}if path.len()>=active.len(){return Err("E_TOPOLOGY: actual source rig cycle".into());}
            path.push(k);a=parent[k];b.charge(8,c)?;}
        for k in path.into_iter().rev(){world[k]=parent[k].map_or(local[k],|p|mul(world[p],local[k]));done[k]=true;b.charge(128,c)?;}
    }
    let root=|mut k:usize|{let mut p=parent[k];while let Some(i)=p{if joints.contains(&i){k=i;}p=parent[i];}k};
    let mut branches=BTreeMap::<usize,Vec<usize>>::new();
    for &i in &joints{branches.entry(root(i)).or_default().push(i);}
    let mut out=BTreeMap::new();
    for &i in &joints{
        let members=&branches[&root(i)];if members.len()<2{continue;}
        let parent_inverse=inverse(parent[i].map_or(identity(),|p|world[p]))?;
        let anchor=point(parent_inverse,origin(world[root(i)]));
        let mut scale=0f64;for &j in members{
            b.charge(64,c)?;let p=point(parent_inverse,origin(world[j]));
            scale=scale.max(norm(std::array::from_fn(|k|p[k]-anchor[k])));
        }
        if scale.is_finite()&&scale>0.{out.insert(i,scale);}
    }
    Ok(out)
}
pub(crate) fn sample(times:&[f32],values:&[[f32;3]],scheme:&str,time:f64)->Result<V>{
    if times.is_empty()||times.iter().any(|v|!v.is_finite())||times.windows(2).any(|r|r[0]>=r[1])||
        values.iter().flatten().any(|v|!v.is_finite()){return Err("E_CLOCK: actual authored local translations".into());}
    let factor=if scheme=="CUBICSPLINE"{3}else if matches!(scheme,"STEP"|"LINEAR"){1}else{return Err("E_TYPE: translation interpolation".into());};
    if times.len().checked_mul(factor)!=Some(values.len()){return Err("E_SHAPE: actual translation keys".into());}
    sample_checked(times,values,scheme,time,factor)
}
/// Only call after confirming the immutable key ordering, finite values,
/// interpolation scheme and exact output incidence once.
pub(crate) fn sample_checked(times:&[f32],values:&[[f32;3]],scheme:&str,time:f64,factor:usize)->Result<V>{
    let at=|i:usize|values[i*factor+usize::from(factor==3)].map(f64::from);
    let upper=times.partition_point(|v|f64::from(*v)<=time);
    if upper==0{return Ok(at(0));}if upper==times.len(){return Ok(at(upper-1));}
    let i=upper-1;let dt=f64::from(times[upper])-f64::from(times[i]);let t=(time-f64::from(times[i]))/dt;
    let a=at(i);let z=at(upper);
    Ok(match scheme{"STEP"=>a,"LINEAR"=>std::array::from_fn(|k|a[k]*(1.-t)+z[k]*t),_=>{
        let m=values[i*3+2].map(f64::from);let n=values[upper*3].map(f64::from);let t2=t*t;let t3=t2*t;
        std::array::from_fn(|k|a[k]*(2.*t3-3.*t2+1.)+m[k]*dt*(t3-2.*t2+t)+z[k]*(-2.*t3+3.*t2)+n[k]*dt*(t3-t2))
    }})
}
pub(crate) fn prompt(subject:&str,name:&str)->String{format!("Animate local travel of {name}. {subject}")}
pub(crate) fn schema(samples:usize)->Value{json!({"type":"object","properties":{"keys":{"type":"array","minItems":2,"maxItems":samples,
    "items":{"type":"array","minItems":4,"maxItems":4,"items":{"type":"number","maxDigits":24}}}},"required":["keys"],"additionalProperties":false})}
pub(crate) fn source_target(rest:V,scale:f64,times:&[f32],values:&[[f32;3]],scheme:&str,start:f64,end:f64,requested:usize,capacity:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if !scale.is_finite()||scale<=0.||end<=start||requested<2{return Err("E_EVIDENCE: actual translation metric and clock required".into());}
    let mut count=requested;loop{let mut keys=Vec::new();for i in 0..count{
        b.charge(32,c)?;let phase=i as f64/(count-1)as f64;let v=sample(times,values,scheme,start+(end-start)*phase)?;
        let d=std::array::from_fn::<_,3,_>(|k|((v[k]-rest[k])/scale)as f32);
        if d.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: actual local travel projection".into());}
        keys.push(json!([phase as f32,d[0],d[1],d[2]]));
    }
    let record=json!({"keys":keys});if serde_json::to_string(&record)?.len()+1<=capacity{return Ok(record);}
    if count==2{return Err("E_EVIDENCE: actual travel keys exceed signed token context".into());}count-=1;}
}
pub(crate) fn read_keys(v:&Value)->Result<Vec<(f64,V)>>{
    let rows=v["keys"].as_array().filter(|r|r.len()>=2).ok_or("E_SHAPE: complete learned local translation keys")?;
    let mut keys=Vec::new();for r in rows{let row=r.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: learned local translation key")?;
        let num=|i:usize|row[i].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: learned translation coordinate");
        let phase=num(0)?;if !(0.0..=1.0).contains(&phase)||keys.last().is_some_and(|(p,_)|*p>=phase){return Err("E_CLOCK: learned translation phase".into());}
        keys.push((phase,[num(1)?,num(2)?,num(3)?]));
    }
    if keys.first().unwrap().0!=0.||keys.last().unwrap().0!=1.{return Err("E_CLOCK: complete learned translation extent".into());}Ok(keys)
}
pub(crate) fn interpolate(keys:&[(f64,V)],phase:f64)->V{
    let upper=keys.partition_point(|r|r.0<=phase);if upper==0{return keys[0].1;}if upper==keys.len(){return keys[upper-1].1;}
    let (a,x)=keys[upper-1];let(z,y)=keys[upper];let t=(phase-a)/(z-a);std::array::from_fn(|k|x[k]*(1.-t)+y[k]*t)
}
pub(crate) fn compose(rest:V,scale:f64,d:V)->Result<V>{
    let v=std::array::from_fn(|k|rest[k]+scale*d[k]);if v.iter().any(|n|!n.is_finite()||n.abs()>f32::MAX as f64){return Err("E_NUMERIC: actual portable learned translation".into());}Ok(v)
}
pub(crate) fn closed(keys:&[(f64,V)])->bool{let a=keys.first().unwrap().1;let z=keys.last().unwrap().1;norm(std::array::from_fn(|k|a[k]-z[k]))<=1e-5}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn actual_parent_coordinate_metric_is_invariant_to_world_scale()->Result<()>{
  let doc=gltf::Gltf::from_slice_without_validation(&serde_json::to_vec(&json!({"asset":{"version":"2.0"},
    "scene":0,"scenes":[{"nodes":[0,3]}],"nodes":[{"scale":[2,3,4],"children":[1]},{"name":"Root","children":[2]},
      {"name":"Child","translation":[2,0,0]},{"skin":0}],"skins":[{"joints":[1,2]}]}))?)?.document;
  let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
  let scales=metric_scales(&doc,&[0usize,1,2,3].into_iter().collect(),&mut b,&c)?;
  assert_eq!(scales[&1],2.);assert_eq!(scales[&2],2.);Ok(())
 }
 #[test]fn transfer_actual_authored_local_metric_curve()->Result<()>{
  let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
  let v=source_target([0.,1.,0.],2.,&[0.,2.],&[[0.,1.,0.],[0.,-1.,4.]],"LINEAR",0.,2.,8,512,&mut b,&c)?;
  let keys=read_keys(&v)?;let z=compose([3.,10.,-2.],5.,interpolate(&keys,1.))?;assert_eq!(z,[3.,5.,8.]);assert!(!closed(&keys));Ok(())
 }
}
