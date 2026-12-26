//! Same causal acoustic observation law as E06 compact flow acquisition,
//! applied to actual PCM already produced in the first take. No current or
//! future phone contributes to its own conditioning row. This is a bounded
//! second-pass approximation, not speaker identity or listener judgement.
use crate::Result;
use serde_json::{json,Value};
use super::causal_moments::{VoiceMoments,VoiceTail,TAIL_POLICY};
pub(super) const POLICY:&str="asterion.voice-intra-phrase-causal-refinement/1";

pub(super) fn measure(take:&Value,capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Value>>{measure_tail(take,capacity,false,charge)}
pub(super) fn measure_tail(take:&Value,capacity:usize,tail_enabled:bool,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Value>>{
    let rate=u32::try_from(take["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: causal Voice take rate")?)?;
    let channels=usize::try_from(take["channels"].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: causal Voice take channels")?)?;
    let timeline=&take["timeline"];let frames=usize::try_from(timeline["end"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: causal Voice take frames")?)?;
    let count=frames.checked_mul(channels).ok_or("E_LIMIT: causal Voice take samples")?;
    let pcm=take["pcm24"].as_array().filter(|a|a.len()==count).ok_or("E_EVIDENCE: actual causal Voice take")?;
    let phones=timeline["segments"].as_array().filter(|a|!a.is_empty()&&a.len()<=capacity).ok_or("E_CLOCK: causal Voice take phones")?;
    if phones.len()<2{return Ok(None)}
    let mut observed=VoiceMoments::new(rate)?;let mut tail=if tail_enabled{Some(VoiceTail::new(rate)?)}else{None};let mut pos=0usize;let mut end=0usize;let mut rows=vec![Value::Null;capacity];let mut fitted=0usize;
    for (i,segment) in phones.iter().enumerate(){
        let at=usize::try_from(segment["start"].as_u64().ok_or("E_CLOCK: causal Voice phone start")?)?;
        let next=usize::try_from(segment["end"].as_u64().ok_or("E_CLOCK: causal Voice phone end")?)?;
        if at!=end||at<pos||next<=at||next>frames{return Err("E_CLOCK: causal Voice actual phone intervals".into())}
        for f in pos..at{
            let code=pcm[f*channels].as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_TYPE: causal Voice PCM24")?;
            // Same actual first channel and same native moment law as the
            // compact observed training example and prior-phrase state.
            let sample=code as f64/8388608.;observed.append(sample,charge)?;if let Some(state)=&mut tail{state.append(sample,&observed,charge)?;}
        }
        if let Some(value)=VoiceTail::combined(&observed,tail.as_ref()){rows[i]=json!(value);fitted+=1;}
        pos=at;end=next;
    }
    if end!=frames{return Err("E_CLOCK: causal Voice incomplete actual phone clock".into())}
    if fitted==0{return Ok(None)}
    let mut observation=json!({"policy":POLICY,"rows":rows,"observedRows":fitted,"usesFutureTarget":false,"claimsCanonicalIdentity":false});
    if tail_enabled{observation["tailPolicy"]=json!(TAIL_POLICY);}
    Ok(Some(observation))
}
/// Quantify the difference between the prefix rows used for refinement and
/// the corresponding actual prefix rows in its delivered candidate. This is
/// exact comparative closure evidence, not an absolute quality threshold.
pub(super) fn drift(a:&Value,z:&Value)->Result<f64>{
    if a["tailPolicy"]!=z["tailPolicy"]{return Err("E_INTEGRITY: causal Voice tail observation law".into())}
    let coordinates=if a["tailPolicy"]==TAIL_POLICY{16}else{8};
    let a=a["rows"].as_array().ok_or("E_TYPE: causal Voice reference rows")?;
    let z=z["rows"].as_array().filter(|v|v.len()==a.len()).ok_or("E_TYPE: causal Voice candidate rows")?;
    let(mut sum,mut count)=(0f64,0usize);
    for(x,y)in a.iter().zip(z){
        if x.is_null()&&y.is_null(){continue;}
        let x=x.as_array().filter(|v|v.len()==coordinates).ok_or("E_EVIDENCE: causal Voice observed row")?;
        let y=y.as_array().filter(|v|v.len()==coordinates).ok_or("E_EVIDENCE: causal Voice candidate observed row")?;
        for(i,(u,v))in x.iter().zip(y).enumerate(){let(u,v)=(u.as_f64().ok_or("E_NUMERIC: causal Voice reference")?,v.as_f64().ok_or("E_NUMERIC: causal Voice observation")?);
            let range=if i%8==2||i%8==7{2.}else{1.};sum+=(u-v).abs()/range;count+=1;}
    }
    if count==0{return Err("E_INCOMPLETE: observed Voice causal rows".into());}
    Ok(sum/count as f64)
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn real_prefix_rows_never_observe_current_or_future_phone()->Result<()>{
    let take=|last:i32|json!({"sampleRate":1000,"channels":1,"timeline":{"end":60,"segments":[{"phone":1,"start":0,"end":20},{"phone":2,"start":20,"end":40},{"phone":3,"start":40,"end":60}]},
        "pcm24":(0..60).map(|i|if i<20{838861}else if i<40{-1677722}else{last}).collect::<Vec<_>>()});
    let a=measure(&take(100),4,&|_|Ok(()))?.unwrap();let z=measure(&take(8000000),4,&|_|Ok(()))?.unwrap();
    assert_eq!(a,z);assert!(a["rows"][0].is_null());assert!(a["rows"][3].is_null());assert_eq!(a["observedRows"],2);assert_eq!(drift(&a,&z)?,0.);
    let mut modified=take(100);modified["pcm24"][19]=json!(7000000);
    let changed=measure(&modified,4,&|_|Ok(()))?.unwrap();assert_ne!(a["rows"][1],changed["rows"][1]);assert!(drift(&a,&changed)?>0.);
    let x=measure_tail(&take(100),4,true,&|_|Ok(()))?.unwrap();let y=measure_tail(&take(8000000),4,true,&|_|Ok(()))?.unwrap();
    assert_eq!(x,y);assert_eq!(x["rows"][1].as_array().unwrap().len(),16);assert_eq!(drift(&x,&y)?,0.);
    assert!(drift(&a,&x).is_err());Ok(())
 }
}
