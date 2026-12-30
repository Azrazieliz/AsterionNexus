//! Signed local rig motion sampler. Only the exact retained, measured
//! source-period law can be evaluated; no receiver or contact is inferred.
use crate::{owned_inference::Budget,owned_spatial_rotation as rotation,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(crate) const SCHEMA:&str="asterion.measured-local-rig-cycle/1";
pub(crate) const FINITE_SCHEMA:&str="asterion.measured-local-rig-finite/1";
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
enum FiniteValues{Rotation(Vec<[f32;4]>),Translation(Vec<[f32;3]>)}
pub(crate) struct FiniteTrack{times:Vec<f32>,frames:Vec<u64>,keys:FiniteValues,rest:[f64;3],step:bool}
impl FiniteTrack{
    pub(crate) fn parse(row:&Value,frames:u64,fps:u64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let domain=&row["domain"];
        let rotation=row["kind"]=="rotation";
        let expected=if rotation{("body","unit-quaternion-xyzw","joint-local-quaternion")}else{("parent-local-xyz","m","translation-displacement")};
        if frames<2||fps==0||(!rotation&&row["kind"]!="translation")||
            row["frame"]!=expected.0||row["units"]!=expected.1||domain["quantity"]!=expected.2||
            domain["joint"].as_str().is_none_or(str::is_empty)||domain.get("parent").is_none()||
            !matches!(row["interpolation"].as_str(),Some("LINEAR"|"STEP")){
            return Err("E_TYPE: exact retained finite local motion chart".into());
        }
        let rest:[f64;3]=coords(&domain["restTranslation"],3)?.try_into().map_err(|_|"E_SHAPE: local motion rest")?;
        let q=coords(&domain["restQuaternion"],4)?;
        if (q.iter().map(|v|v*v).sum::<f64>()-1.).abs()>1e-5{return Err("E_NUMERIC: finite source rest quaternion".into());}
        let rows=row["keys"].as_array().filter(|a|a.len()>=2).ok_or("E_SHAPE: complete finite motion accessor roster")?;
        b.reserve((rows.len()as u64).checked_mul(96).ok_or("E_LIMIT: finite retained motion readback workspace")?)?;
        let mut times=Vec::new();let mut ordinals=Vec::new();let mut turns=Vec::new();let mut travel=Vec::new();
        let bits=|v:&Value|->Result<f32>{
            let bits=u32::try_from(v.as_u64().ok_or("E_TYPE: exact binary32 key bits")?)?;
            let n=f32::from_bits(bits);if !n.is_finite(){return Err("E_NUMERIC: finite original accessor bits".into());}Ok(n)
        };
        for row in rows{
            b.charge(96,c)?;
            let t=bits(&row["timeBits"])?;let frame=integer(&row["frame"])?;
            if t<0.||frame>frames||times.last().is_some_and(|v|*v>=t)||ordinals.last().is_some_and(|v|*v>frame){
                return Err("E_CLOCK: finite original key order".into());
            }
            let exact=frame as f64/fps as f64;let rounded=exact as f32;
            let lo=if f64::from(rounded)>exact{f32::from_bits(rounded.to_bits()-1)}else{rounded};
            let hi=if f64::from(rounded)<exact{f32::from_bits(rounded.to_bits()+1)}else{rounded};
            if t!=lo&&t!=hi{return Err("E_CLOCK: original key outside exact portable source frame".into());}
            let values=row["valueBits"].as_array().filter(|r|r.len()==(if rotation{4}else{3})).ok_or("E_SHAPE: finite source channel coordinates")?;
            if rotation{
                let q=[bits(&values[0])?,bits(&values[1])?,bits(&values[2])?,bits(&values[3])?];
                if (q.iter().map(|&x|f64::from(x).powi(2)).sum::<f64>()-1.).abs()>32.*f64::from(f32::EPSILON){return Err("E_NUMERIC: actual source unit quaternion".into());}
                if (ordinals.last()==Some(&frame)||frame==frames)&&turns.last().is_some_and(|prior:&[f32;4]|*prior!=q&&prior.iter().zip(q).any(|(a,z)|*a!= -z)){
                    return Err("E_EVIDENCE: conflicting finite portable quaternion bracket or tail".into());
                }
                turns.push(q);
            }else{
                let pos=[bits(&values[0])?,bits(&values[1])?,bits(&values[2])?];
                if (ordinals.last()==Some(&frame)||frame==frames)&&travel.last().is_some_and(|prior|*prior!=pos){
                    return Err("E_EVIDENCE: conflicting finite portable displacement bracket or tail".into());
                }
                travel.push(pos);
            }
            times.push(t);ordinals.push(frame);
        }
        if ordinals.first()!=Some(&0)||!ordinals.contains(&(frames-1)){return Err("E_CLOCK: incomplete finite source presentation interval".into());}
        Ok(Self{times,frames:ordinals,keys:if rotation{FiniteValues::Rotation(turns)}else{FiniteValues::Translation(travel)},rest,step:row["interpolation"]=="STEP"})
    }
    fn at_time(&self,time:f64)->Result<Vec<f64>>{
        let scheme=if self.step{"STEP"}else{"LINEAR"};
        match &self.keys{
            FiniteValues::Rotation(v)=>Ok(rotation::sample_checked(&self.times,v,scheme,time,1)?.to_vec()),
            FiniteValues::Translation(v)=>Ok(crate::owned_spatial_translation::sample_checked(&self.times,v,scheme,time,1)?
                .iter().zip(self.rest).map(|(v,r)|v-r).collect()),
        }
    }
    pub(crate) fn at_frame(&self,frame:f64,fps:u64)->Result<Vec<f64>>{
        let time=if frame.fract()==0.{self.frames.binary_search(&(frame as u64)).ok().map_or(frame/fps as f64,|i|f64::from(self.times[i]))}else{frame/fps as f64};
        self.at_time(time)
    }
    fn at_rational(&self,n:u64,d:u64,frames:u64,fps:u64)->Result<Vec<f64>>{
        if d==0{return Err("E_CLOCK: positive finite source denominator".into());}
        let scaled=(n as u128)*(fps as u128);let extent=((frames-1)as u128)*(d as u128);
        if scaled>extent{return Err("E_CLOCK: requested time outside retained finite motion".into());}
        if scaled%(d as u128)==0{
            let frame=u64::try_from(scaled/(d as u128))?;
            if let Ok(i)=self.frames.binary_search(&frame){return self.at_time(f64::from(self.times[i]));}
        }
        self.at_time(n as f64/d as f64)
    }
}

fn sample_finite(law:&Value,times:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let digest=|key:&str|law[key].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()));
    if law["schema"]!=FINITE_SCHEMA||law["independentlyAccepted"]!=false||law["contactEstablished"]!=false||law["scaleMotionEstablished"]!=false||
        law["skinDeformationClosureEstablished"]!=false||law["crossBodyApplicabilityEstablished"]!=false||law["wrap"]!=false||
        !digest("sourceSha256")||!digest("sourceRigDigest")||law["sourceBytes"].as_u64().is_none_or(|n|n==0){
        return Err("E_TYPE: exact measured finite local rig motion".into())}
    let frames=integer(&law["sourceFrames"])?;let fps=integer(&law["sourceFps"])?;
    if frames<2||fps==0{return Err("E_CLOCK: complete retained finite local rig clock".into());}
    let rows=law["tracks"].as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: complete finite source joint roster")?;
    let times=times.as_array().ok_or("E_CLOCK: exact finite local rational sample times")?;
    let mut seen=std::collections::BTreeSet::new();let mut out=Vec::new();
    for row in rows{
        let id=row["system"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual local finite motion identity")?;
        if !seen.insert(id){return Err("E_BINDING: duplicate finite local channels".into());}
        let track=FiniteTrack::parse(row,frames,fps,b,c)?;
        let mut values=Vec::new();
        for t in times{b.charge(192+(track.times.len().ilog2()as u64)*32,c)?;b.reserve(512)?;
            values.push(json!({"time":t,"value":track.at_rational(integer(&t["numerator"])?,integer(&t["denominator"])?,frames,fps)?}));
        }
        out.push(json!({"system":id,"kind":row["kind"],"domain":row["domain"],"frame":row["frame"],"units":row["units"],"interpolation":row["interpolation"],"samples":values}));
    }
    Ok(json!({"schema":FINITE_SCHEMA,"state":"measured-local-finite-sample","sourceFrames":frames,"sourceFps":fps,
        "sourceSha256":law["sourceSha256"],"receiverModified":false,"independentlyAccepted":false,"wrap":false,"tracks":out}))
}
pub(crate) fn sample(law:&Value,times:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if law["schema"]==FINITE_SCHEMA{return sample_finite(law,times,b,c);}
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
