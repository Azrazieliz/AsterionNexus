//! Independent delivery check of relative requested score dynamics. Compare
//! actual PCM RMS only for repeated articulated, periodically resolved
//! phones with matching register/effort and sufficiently close pitch.
//! Neither requested register nor effort is asserted from this measurement.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Sha256,Digest};
pub(crate) const POLICY:&str="asterion.voice-relative-score-dynamics-readback/1";
pub(crate) fn evaluate(score:&Value,source:&Value,segments:&[Value],rms:&[f64],pitches:&[Value],wav:&Value,
    charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    let a=source["segmentStart"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_EVIDENCE: scored dynamics run begin")?;
    let z=source["segmentEnd"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_EVIDENCE: scored dynamics run end")?;
    let alignment=source["plan"]["alignment"]["segments"].as_array().and_then(|v|v.get(a..z)).ok_or("E_EVIDENCE: actual scored dynamics alignment")?;
    if alignment.len()!=segments.len()||rms.len()!=segments.len()||pitches.len()!=segments.len(){return Err("E_SHAPE: scored dynamics readback clock".into())}
    let notes=score["notes"].as_array().ok_or("E_EVIDENCE: scored dynamics notes")?;
    let attached=alignment.iter().map(|r|notes.iter().find(|n|n["id"]==r["note_id"]).ok_or("E_EVIDENCE: attached scored dynamics note")).collect::<std::result::Result<Vec<_>,_>>()?;
    let value=|n:&Value,k:&str|n[k].as_f64().filter(|v|v.is_finite()).ok_or("E_EVIDENCE: score dynamics control");
    let mut wanted=Vec::new();let mut observed=Vec::new();let mut error=0.;
    for i in 0..segments.len(){for j in i+1..segments.len(){
        charge(24)?;
        let(x,y)=(attached[i],attached[j]);
        if segments[i]["phone"]!=segments[j]["phone"]||x["id"]==y["id"]||x["register"]!=y["register"]||x["effort"]!=y["effort"]{continue}
        let (hz,qz)=(value(x,"frequency_hz")?,value(y,"frequency_hz")?);
        if hz<=0.||qz<=0.||(qz/hz).log2().abs()>1./12.{continue}
        let delta=value(y,"dynamics")?-value(x,"dynamics")?;
        if delta.abs()<=1e-6{continue}
        let key=json!([i,j]);wanted.push(json!({"segments":key,"requestedDelta":delta}));
        // Actual periodic support and nonzero PCM energy, not predicted
        // voicing or a model's own assertion about its performance.
        if pitches[i]["state"]!="periodic"||pitches[j]["state"]!="periodic"||
            !rms[i].is_finite()||!rms[j].is_finite()||rms[i]<=1e-7||rms[j]<=1e-7{continue}
        let relative=(rms[j]-rms[i])/(rms[j]+rms[i]);
        let loss=if relative.abs()<=1e-4{0.5}else if relative.signum()==delta.signum(){0.}else{1.};
        error+=loss;
        observed.push(json!({"segments":key,"requestedDelta":delta,"relativeRms":relative,"measuredDbDifference":20.*(rms[j]/rms[i]).log10(),"rankError":loss}));
    }}
    let mut digest=Sha256::new();digest.update(POLICY.as_bytes());digest.update(serde_json::to_vec(&wanted)?);
    let loss=(!observed.is_empty()).then(||error/observed.len()as f64);
    Ok(json!({"policy":POLICY,"targetDigest":format!("{:x}",digest.finalize()),"wavSha256":wav,
        "requestedComparisons":wanted.len(),"observed":observed,"error":loss,"claimsAbsoluteDynamics":false,
        "claimsRegister":false,"claimsEffort":false,"claimsMusicalQuality":false}))
}
/// Candidate cannot improve the aggregate by losing actual supported pairs.
pub(crate) fn comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
    match(a,z){
        (None,_) => (true,false),
        (Some(a),None) if a["policy"]==POLICY&&a["requestedComparisons"]==0&&a["observed"].as_array().is_some_and(Vec::is_empty)=>(true,false),
        (Some(a),Some(z)) if a["policy"]==POLICY&&z["policy"]==POLICY&&a["targetDigest"]==z["targetDigest"]&&a["requestedComparisons"]==z["requestedComparisons"]=>{
            let Some(x)=a["observed"].as_array()else{return(false,false)};let Some(y)=z["observed"].as_array()else{return(false,false)};
            let mut improved=false;
            for row in x{
                let Some(next)=y.iter().find(|r|r["segments"]==row["segments"]&&r["requestedDelta"]==row["requestedDelta"])else{return(false,false)};
                let(Some(old),Some(new))=(row["rankError"].as_f64(),next["rankError"].as_f64())else{return(false,false)};
                if new>old{return(false,false)}if new<old{improved=true}
            }
            // Newly resolved support means improved observability, not
            // necessarily dynamics. No selection justification by count alone.
            (true,improved)
        },_ => (false,false)
    }
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn exact_relative_dynamics_readback_does_not_reward_erased_support()->Result<()>{
    let score=json!({"notes":[{"id":"a","register":"generic","effort":0.5,"frequency_hz":200.,"dynamics":0.2},{"id":"b","register":"generic","effort":0.5,"frequency_hz":200.,"dynamics":0.8}]});
    let source=json!({"segmentStart":0,"segmentEnd":2,"plan":{"alignment":{"segments":[{"note_id":"a"},{"note_id":"b"}]}}});
    let segments=vec![json!({"phone":7}),json!({"phone":7})];
    let pitch=vec![json!({"state":"periodic"}),json!({"state":"periodic"})];
    let run=|rms:&[f64],pitch:&[Value]|evaluate(&score,&source,&segments,rms,pitch,&json!("source"),&|_|Ok(()));
    let wrong=run(&[0.4,0.1],&pitch)?;let correct=run(&[0.1,0.4],&pitch)?;assert_eq!(wrong["error"],1.);assert_eq!(correct["error"],0.);
    assert_eq!(comparison(Some(&wrong),Some(&correct)),(true,true));
    let unresolved=run(&[0.1,0.4],&[pitch[0].clone(),json!({"state":"no-clear-period"})])?;
    assert_eq!(comparison(Some(&wrong),Some(&unresolved)),(false,false));
    let mut changed=segments.clone();changed[1]["phone"]=json!(8);
    assert_eq!(evaluate(&score,&source,&changed,&[0.1,0.4],&pitch,&json!("source"),&|_|Ok(()))?["requestedComparisons"],0);
    Ok(())
 }
}
