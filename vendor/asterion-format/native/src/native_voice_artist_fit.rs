//! Coarse, non-invertible K05 actual final own-Voice envelope readback.
//! It observes only the selected delivered PCM, never an artist recording,
//! melody, voice identity, or original source bytes.
use crate::{Result,operative::{self,Budget}};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) const POLICY:&str="asterion.voice-artist-envelope-readback/1";
const LIMIT:f64=std::f64::consts::LN_2;
fn distance(target:&Value,observed:[f64;4])->Result<Option<Value>>{
    let targets=target.as_array().filter(|v|v.len()==4).ok_or("E_TYPE: acquired periodic vocal target")?;
    let(mut fit,mut outside)=(0usize,0usize);let mut axes=Vec::new();
    for i in 0..4{
        if targets[i].is_null(){continue}
        let expected=targets[i].as_f64().filter(|v|v.is_finite()&&*v<=0.).ok_or("E_NUMERIC: actual periodic vocal target energy")?;
        if !observed[i].is_finite()||observed[i]>0.{return Err("E_NUMERIC: actual delivered periodic energy".into())}
        let error=(observed[i]-expected).abs();
        if error<=LIMIT{fit+=1}else{outside+=1;}
        axes.push(json!({"band":i,"absoluteLogAmplitudeError":error}));
    }
    if axes.len()<2{return Ok(None)}
    Ok(Some(json!({"supportedBands":axes.len(),"withinSourceStabilityTolerance":fit,"outsideSourceStabilityTolerance":outside,
        "axes":axes,"sourceStabilityToleranceLogAmplitude":LIMIT,"verifiedPositiveUse":outside==0,"diagnosticFailure":outside>0})))
}
pub(super) fn observe(output:&Value,pin:&Value,knowledge:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let selected=super::condition_proof::selected(pin,knowledge)?;
    if pin["profile"]!="K05"||selected["model"]["periodicLaw"]!=crate::knowledge_audio::PERIODIC_VOCAL_LAW||
        output["vocalConditionReadback"]["source"]!=*pin||output["vocalConditionReadback"]["evidence"]!=selected["evidence"]{
        return Ok(None)
    }
    let frames=usize::try_from(output["timeline"]["end"].as_u64().ok_or("E_CLOCK: artist Voice phrase extent")?)?;
    let channels=usize::try_from(output["channels"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: artist Voice channels")?)?;
    let rate=u32::try_from(output["sampleRate"].as_u64().ok_or("E_CLOCK: artist Voice rate")?)?;
    let pcm=output["pcm24"].as_array().filter(|v|frames.checked_mul(channels)==Some(v.len())).ok_or("E_SHAPE: selected own Voice PCM")?;
    let code=|i:usize|->Result<i32>{Ok(i32::try_from(pcm[i].as_i64().filter(|v|(-8388608..=8388607).contains(v)).ok_or("E_RANGE: exact selected Voice PCM")?)?)};
    let observed=crate::knowledge_audio::periodic_voice_bands(frames,rate,|i|{
        let mut total=0.;for c in 0..channels{total+=code(i*channels+c)? as f64/8388608.;}Ok(total/channels as f64)
    },b)?;
    let Some(observed)=observed else{return Ok(None)};
    let Some(mut fit)=distance(&selected["model"]["periodicTarget"],observed)?else{return Ok(None)};
    b.charge(pcm.len()as u64*12,0)?;
    let mut hash=Sha256::new();
    for i in 0..pcm.len(){if i%4096==0{b.check()?};hash.update(&code(i)?.to_le_bytes()[..3]);}
    fit["policy"]=json!(POLICY);fit["source"]=pin.clone();fit["wavSha256"]=output["wavSha256"].clone();
    fit["pcmSha256"]=json!(format!("{:x}",hash.finalize()));
    fit["modelDigest"]=json!(operative::digest("artist-voice-periodic-envelope",&selected["model"])?);
    fit["frames"]=json!(frames);fit["sampleRate"]=json!(rate);fit["channels"]=json!(channels);
    fit["sourceAudioReused"]=json!(false);fit["claimsIdentity"]=json!(false);fit["productionQualityAccepted"]=json!(false);
    fit["causalUtilityEstablished"]=json!(false);Ok(Some(fit))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn measured_periodic_own_signal_distinguishes_acoustic_colour_without_voice_identity()->Result<()>{
    use std::sync::atomic::AtomicBool;
    let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:500_000_000,..Default::default()},&stop);
    // Independent generic numerical periodic signals. No real voice,
    // artist source, musical melody or recording appears in this fixture.
    let rate=16000u32;let frames=6400usize;
    let observe=|low:f64,high:f64,b:&mut Budget<'_>|->Result<[f64;4]>{
        Ok(crate::knowledge_audio::periodic_voice_bands(frames,rate,|i|{
            let phase=std::f64::consts::TAU*180.*i as f64/rate as f64;
            Ok(low*libm::sin(phase)+high*libm::sin(phase*15.))
        },b)?.ok_or("E_EVIDENCE: fixture actual periodic support")?)
    };
    let first=observe(0.35,0.02,&mut b)?;
    let target=json!(first);let matched=distance(&target,observe(0.30,0.018,&mut b)?)?.unwrap();
    let failed=distance(&target,observe(0.15,0.20,&mut b)?)?.unwrap();
    assert_eq!(matched["verifiedPositiveUse"],true);assert_eq!(failed["diagnosticFailure"],true);
    Ok(())
 }
 #[test]fn actual_coarse_voice_fit_ignores_unsupported_source_bands_and_keeps_failure()->Result<()>{
    let target=json!([-0.4,null,-1.2,-2.]);let good=distance(&target,[-0.5,-9.,-1.3,-2.2])?.unwrap();
    assert_eq!(good["supportedBands"],3);assert_eq!(good["verifiedPositiveUse"],true);
    let bad=distance(&target,[-0.5,-9.,-2.2,-2.2])?.unwrap();
    assert_eq!(bad["diagnosticFailure"],true);assert_eq!(bad["verifiedPositiveUse"],false);
    assert!(distance(&json!([null,null,null,-1.]),[-1.;4])?.is_none());Ok(())
 }
}
