//! Exact source-authored local quaternion observations and direct E04
//! animation wire. Relative rotations are composed in the joint's own rest
//! axes, not interpreted as measured 3D from moving pixels.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
pub(crate) const MARKER:&str="actual-authored-local-quaternion-motion/2";
pub(crate) const SUFFIX:&str="-spatial-rotation-v2";
pub(crate) type Q=[f64;4];
pub(crate) fn normalize(q:Q)->Result<Q>{
    let n=q.iter().fold(0f64,|n,v|n.hypot(*v));
    if !n.is_finite()||n<=0.{return Err("E_NUMERIC: actual rotation quaternion".into());}
    Ok(q.map(|v|v/n))
}
pub(crate) fn mul(a:Q,z:Q)->Q{[
    a[3]*z[0]+a[0]*z[3]+a[1]*z[2]-a[2]*z[1],
    a[3]*z[1]-a[0]*z[2]+a[1]*z[3]+a[2]*z[0],
    a[3]*z[2]+a[0]*z[1]-a[1]*z[0]+a[2]*z[3],
    a[3]*z[3]-a[0]*z[0]-a[1]*z[1]-a[2]*z[2]]}
fn inverse(q:Q)->Q{[-q[0],-q[1],-q[2],q[3]]}
fn dot(a:Q,z:Q)->f64{(0..4).map(|i|a[i]*z[i]).sum()}
pub(crate) fn slerp(a:Q,mut z:Q,t:f64)->Result<Q>{
    let a=normalize(a)?;z=normalize(z)?;let mut d=dot(a,z);
    if d<0.{z=z.map(|x|-x);d=-d;}
    if d>0.9995{return normalize(std::array::from_fn(|i|a[i]+(z[i]-a[i])*t));}
    let angle=d.clamp(-1.,1.).acos();let sin=angle.sin();
    normalize(std::array::from_fn(|i|(a[i]*((1.-t)*angle).sin()+z[i]*(t*angle).sin())/sin))
}
pub(crate) fn sample(times:&[f32],values:&[[f32;4]],scheme:&str,time:f64)->Result<Q>{
    if times.is_empty()||times.iter().any(|v|!v.is_finite())||times.windows(2).any(|r|r[0]>=r[1]){return Err("E_CLOCK: actual authored quaternion keys".into());}
    let factor=if scheme=="CUBICSPLINE"{3}else if matches!(scheme,"STEP"|"LINEAR"){1}else{return Err("E_TYPE: actual quaternion interpolation".into());};
    if times.len().checked_mul(factor)!=Some(values.len()){return Err("E_SHAPE: actual quaternion channel sample incidence".into());}
    sample_checked(times,values,scheme,time,factor)
}
/// Only call after confirming the immutable key ordering, finite values,
/// interpolation scheme and exact output incidence once.
pub(crate) fn sample_checked(times:&[f32],values:&[[f32;4]],scheme:&str,time:f64,factor:usize)->Result<Q>{
    let at=|i:usize|values[i*factor+usize::from(factor==3)].map(f64::from);
    let upper=times.partition_point(|v|f64::from(*v)<=time);
    if upper==0{return normalize(at(0));}if upper==times.len(){return normalize(at(upper-1));}
    let i=upper-1;let dt=f64::from(times[upper])-f64::from(times[i]);let t=(time-f64::from(times[i]))/dt;
    match scheme{
        "STEP"=>normalize(at(i)),
        "LINEAR"=>slerp(at(i),at(upper),t),
        _=>{let a=at(i);let z=at(upper);let m=values[i*3+2].map(f64::from);let n=values[upper*3].map(f64::from);
            let t2=t*t;let t3=t2*t;normalize(std::array::from_fn(|k|a[k]*(2.*t3-3.*t2+1.)+m[k]*dt*(t3-2.*t2+t)+z[k]*(-2.*t3+3.*t2)+n[k]*dt*(t3-t2)))}
    }
}
pub(crate) fn relative(rest:Q,q:Q)->Result<Q>{normalize(mul(inverse(normalize(rest)?),normalize(q)?))}
pub(crate) fn compose(rest:Q,delta:Q)->Result<Q>{normalize(mul(normalize(rest)?,normalize(delta)?))}
pub(crate) fn joint_context(name:&str,parent:Option<&str>,translation:[f64;3],rotation:Q,scale:[f64;3])->Value{
    // A small exact typed record (same native construction graph for source
    // and destination); parent topology and local rest axes are not inferred.
    json!({"joint":name,"parent":parent,"restTranslation":translation,"restRotation":rotation,"restScale":scale})
}
pub(crate) fn prompt(subject:&str,name:&str)->String{format!("Animate local rotation of {name}. {subject}")}
pub(crate) fn schema(samples:usize)->Value{
    json!({"type":"object","properties":{"keys":{"type":"array","minItems":2,"maxItems":samples,"items":{"type":"array","minItems":5,"maxItems":5,
        "items":{"type":"number","minimum":-1,"maximum":1,"maxDigits":16}}}},"required":["keys"],"additionalProperties":false})
}
pub(crate) fn source_target(rest:Q,times:&[f32],values:&[[f32;4]],scheme:&str,start:f64,end:f64,requested:usize,capacity:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if end<=start||requested<2{return Err("E_CLOCK: exact authored complete motion extent".into());}
    let mut count=requested;loop{
        let mut keys=Vec::new();let mut previous=None;for i in 0..count{
            b.charge(32,c)?;let phase=i as f64/(count-1)as f64;
            let mut q=relative(rest,sample(times,values,scheme,start+(end-start)*phase)?)?;
            if previous.is_some_and(|p|dot(p,q)<0.){q=q.map(|v|-v);}previous=Some(q);
            // The signed model uses byte tokens. Exact source samples remain
            // in their original GLB, while shortest binary32 projections
            // provide portable numerical targets instead of long f64 strings.
            keys.push(json!([phase as f32,q[0]as f32,q[1]as f32,q[2]as f32,q[3]as f32]));
        }
        let record=json!({"keys":keys});if serde_json::to_string(&record)?.len()+1<=capacity{return Ok(record);}
        if count==2{return Err("E_EVIDENCE: actual two-key quaternion page exceeds signed token context".into());}count-=1;
    }
}
pub(crate) fn read_keys(v:&Value)->Result<Vec<(f64,Q)>>{
    let rows=v["keys"].as_array().filter(|r|r.len()>=2).ok_or("E_SHAPE: complete learned quaternion keys")?;
    let mut keys=Vec::new();let mut previous=None;
    for r in rows{
        let row=r.as_array().filter(|v|v.len()==5).ok_or("E_SHAPE: learned quaternion key")?;
        let number=|i:usize|row[i].as_f64().filter(|v|v.is_finite()&&(-1.0..=1.0).contains(v)).ok_or("E_NUMERIC: learned quaternion coordinate");
        let phase=number(0)?;if phase<0.||keys.last().is_some_and(|(t,_)|*t>=phase){return Err("E_CLOCK: learned quaternion phase order".into());}
        let raw=[number(1)?,number(2)?,number(3)?,number(4)?];
        let magnitude=raw.iter().fold(0f64,|n,x|n.hypot(*x));if (magnitude-1.).abs()>0.05{return Err("E_EVIDENCE: learned quaternion is not a coherent unit rotation".into());}
        let mut q=normalize(raw)?;if previous.is_some_and(|p|dot(p,q)<0.){q=q.map(|v|-v);}previous=Some(q);
        keys.push((phase,q));
    }
    if keys.first().unwrap().0!=0.||keys.last().unwrap().0!=1.{return Err("E_CLOCK: full learned normalized action extent".into());}
    Ok(keys)
}
pub(crate) fn interpolate(keys:&[(f64,Q)],phase:f64)->Result<Q>{
    let upper=keys.partition_point(|r|r.0<=phase);if upper==0{return Ok(keys[0].1);}if upper==keys.len(){return Ok(keys[upper-1].1);}
    let (ta,a)=keys[upper-1];let (tz,z)=keys[upper];slerp(a,z,(phase-ta)/(tz-ta))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_authored_depth_axis_and_rest_relative_rotation_transfer()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let rest=[0.,0.,0.5f64.sqrt(),0.5f64.sqrt()];
        let turn=[0.,0.5f64.sqrt(),0.,0.5f64.sqrt()];
        let z=compose(rest,turn)?;
        let values=[rest.map(|v|v as f32),z.map(|v|v as f32)];
        let target=source_target(rest,&[0.,1.],&values,"LINEAR",0.,1.,8,512,&mut b,&c)?;
        let keys=read_keys(&target)?;
        let q=interpolate(&keys,0.5)?;assert!(q[1]>0.3&&q[0].abs()<1e-6&&q[2].abs()<1e-6);
        let different=[0.5f64.sqrt(),0.,0.,0.5f64.sqrt()];let posed=compose(different,keys.last().unwrap().1)?;
        assert!(dot(posed,compose(different,turn)?).abs()>0.999999);
        Ok(())
    }
}
