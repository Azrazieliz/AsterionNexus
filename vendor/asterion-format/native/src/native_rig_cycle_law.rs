//! Signed local rig motion sampler. Only the exact retained, measured
//! source-period law can be evaluated; no receiver or contact is inferred.
use crate::{owned_inference::Budget,owned_spatial_rotation as rotation,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(crate) const SCHEMA:&str="asterion.measured-local-rig-cycle/1";
fn integer(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_CLOCK: exact measured source phase".into())}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: actual local cycle sample".into())}
fn coords(v:&Value,width:usize)->Result<Vec<f64>>{let rows=v.as_array().filter(|a|a.len()==width).ok_or("E_SHAPE: actual measured rig cycle coordinates")?;rows.iter().map(number).collect()}
fn phases(law:&Value)->Result<(u64,u64)>{
    let digest=|key:&str|law[key].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()));
    if law["schema"]!=SCHEMA||law["independentlyAccepted"]!=false||law["contactEstablished"]!=false||law["scaleMotionEstablished"]!=false||
        law["skinDeformationClosureEstablished"]!=false||law["crossBodyApplicabilityEstablished"]!=false||
        !digest("sourceSha256")||!digest("sourceRigDigest")||law["sourceBytes"].as_u64().is_none_or(|n|n==0){
        return Err("E_TYPE: exact measured local rig cycle".into());
    }
    let period=integer(&law["periodFrames"])?;let fps=integer(&law["sourceFps"])?;
    if period<2||fps==0{return Err("E_CLOCK: actual measured nonstationary cycle support".into());}Ok((period,fps))
}
pub(crate) fn validate(track:&Value,period:u64)->Result<()>{
    let rotation_track=track["kind"]=="rotation";
    let width=if rotation_track{4}else if track["kind"]=="translation"{3}else{return Err("E_TYPE: unsupported local motion channel".into());};
    let keys=track["keys"].as_array().filter(|v|v.len()>=2).ok_or("E_SHAPE: complete measured local cycle keys")?;
    let time=|v:&Value|integer(&v["frame"]);
    let first=coords(&keys[0]["value"],width)?;let last=coords(&keys.last().unwrap()["value"],width)?;
    if time(&keys[0])?!=0||time(keys.last().unwrap())?!=period||
        (!rotation_track&&first!=last)||(rotation_track&&first!=last&&first.iter().zip(&last).any(|(a,z)|*a!= -*z)){
        return Err("E_EVIDENCE: exact measured cycle seam not supported".into());
    }
    let mut previous=None;
    for key in keys{
        let t=time(key)?;let values=coords(&key["value"],width)?;
        if previous.is_some_and(|p|p>=t)||t>period||rotation_track&&(values.iter().map(|x|x*x).sum::<f64>()-1.).abs()>1e-10{
            return Err("E_CLOCK: invalid measured local cycle key order or quaternion".into());
        }previous=Some(t);
    }
    Ok(())
}
/// Only use after validating the exact immutable signed key roster.
pub(crate) fn interpolate_checked(track:&Value,phase:f64,period:u64)->Result<Vec<f64>>{
    let rotation_track=track["kind"]=="rotation";let width=if rotation_track{4}else{3};
    let keys=track["keys"].as_array().ok_or("E_SHAPE: actual measured rig cycle keys")?;
    let time=|v:&Value|integer(&v["frame"]);
    let first=coords(&keys[0]["value"],width)?;let last=coords(&keys.last().unwrap()["value"],width)?;
    if !phase.is_finite()||phase<0.||phase>period as f64{return Err("E_CLOCK: outside measured cycle phase".into());}
    let upper=keys.partition_point(|r|r["frame"].as_u64().is_some_and(|t|t as f64<=phase));
    if upper==0{return Ok(first);}if upper==keys.len(){return Ok(last);}
    let a=&keys[upper-1];let z=&keys[upper];
    let start=time(a)? as f64;let end=time(z)? as f64;let u=(phase-start)/(end-start);
    let av=coords(&a["value"],width)?;let zv=coords(&z["value"],width)?;
    if rotation_track{
        Ok(rotation::slerp(av.try_into().map_err(|_|"E_SHAPE: rotation")?,zv.try_into().map_err(|_|"E_SHAPE: rotation")?,u)?.to_vec())
    }else{Ok(av.iter().zip(zv).map(|(a,z)|a*(1.-u)+z*u).collect())}
}
pub(crate) fn sample(law:&Value,times:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let(period,fps)=phases(law)?;
    let tracks=law["tracks"].as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: actual measured joint roster")?;
    let times=times.as_array().ok_or("E_CLOCK: rational local Motion samples")?;
    let mut seen=std::collections::BTreeSet::new();let mut out=Vec::new();
    for row in tracks{
        let id=row["system"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: retained local Motion identity")?;
        if !seen.insert(id){return Err("E_BINDING: duplicate local Motion identity".into());}
        let domain=&row["domain"];if domain["joint"].as_str().is_none_or(str::is_empty)||domain.get("parent").is_none(){return Err("E_BINDING: retained local joint domain".into());}
        let keys=row["keys"].as_array().ok_or("E_SHAPE: actual measured source keys")?;
        b.charge((keys.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual local cycle validation work")?,c)?;
        validate(row,period)?;
        let mut values=Vec::new();
        for t in times{
            b.charge(128+(keys.len().ilog2() as u64)*32,c)?;b.reserve(512)?;
            let n=integer(&t["numerator"])? as u128;let d=integer(&t["denominator"])? as u128;
            if d==0{return Err("E_CLOCK: positive exact local sample denominator".into());}
            let extent=(period as u128).checked_mul(d).ok_or("E_LIMIT: exact local cycle modulus")?;
            let phase=n.checked_mul(fps as u128).ok_or("E_LIMIT: exact local phase projection")?%extent;
            let sample=interpolate_checked(row,phase as f64/d as f64,period)?;
            values.push(json!({"time":t,"value":sample}));
        }
        out.push(json!({"system":id,"kind":row["kind"],"domain":domain,"frame":row["frame"],"units":row["units"],"samples":values}));
    }
    Ok(json!({"schema":SCHEMA,"state":"measured-local-periodic-sample","periodFrames":period,"sourceFps":fps,
        "sourceSha256":law["sourceSha256"],"receiverModified":false,"independentlyAccepted":false,"tracks":out}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_rational_phase_repeats_translation_without_extrapolation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<25);
        let mut law=json!({"schema":SCHEMA,"periodFrames":4,"sourceFps":4,"sourceSha256":"a".repeat(64),"sourceRigDigest":"b".repeat(64),"sourceBytes":128,
            "independentlyAccepted":false,"contactEstablished":false,"scaleMotionEstablished":false,"skinDeformationClosureEstablished":false,"crossBodyApplicabilityEstablished":false,
            "tracks":[{"system":"test","kind":"translation","domain":{"joint":"Root","parent":null},"frame":"parent-local-xyz","units":"m",
                "keys":[{"frame":0,"value":[0.,0.,0.]},{"frame":2,"value":[2.,0.,0.]},{"frame":4,"value":[0.,0.,0.]}]}]});
        let times=json!([{"numerator":1,"denominator":4},{"numerator":5,"denominator":4},{"numerator":9,"denominator":4}]);
        let result=sample(&law,&times,&mut b,&cancel)?;
        for row in result["tracks"][0]["samples"].as_array().unwrap(){assert_eq!(row["value"],json!([1.,0.,0.]));}
        law["tracks"][0]["keys"][2]["value"]=json!([0.1,0.,0.]);
        assert!(sample(&law,&times,&mut b,&cancel).is_err());Ok(())
    }
}
