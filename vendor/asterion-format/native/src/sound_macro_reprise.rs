//! Non-invertible learned Sound reprise. Previous generated sections supply
//! a measured transition category, never waveform bytes or a musical score.
//! The current acquired forecast's actual logits still choose the category;
//! explicit recurrence supplies a soft, one-bit-per-axis observation prior.
use crate::Result;
use serde_json::{json,Value};
use super::future_plan;
pub(crate) const POLICY:&str="asterion.sound-acoustic-macro-reprise/1";
const VARIATION:&str="asterion.sound-original-varied-acoustic-return/1";
fn gesture(goal:&str)->Option<(&str,&str)>{
    let mut clauses=goal.split(", ");
    if clauses.next()!=Some("Sound"){return None}
    let _=clauses.next()?;
    let dynamics=clauses.next()?;
    if !matches!(dynamics,"rising dynamics"|"falling dynamics"|"steady dynamics"){return None}
    let mut accent=None;
    for clause in clauses{
        if matches!(clause,"frequent level rises"|"occasional level rises"){
            if accent.replace(clause).is_some(){return None}
        }
    }
    Some((dynamics,accent?))
}
const DOMAIN:&str="sound-acoustic-macro-reprise-observation";
fn sha(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
fn category(v:&Value)->Result<char>{v.as_str().filter(|s|s.len()==1&&future_plan::LABELS.contains(&s.as_bytes()[0])).map(|s|s.as_bytes()[0] as char).ok_or_else(||"E_TYPE: actual Sound reprise category".into())}

/// The host retains this compact receipt only for a completed macro in a
/// section reused by the owner's exact selected score. The source waveform
/// itself is never presented to the continuation codec as a recurrence hint.
pub(crate) fn witnessed(outcome:&Value,plan:&Value,root:&str,revision:&str,last_pcm:&str,digest:&dyn Fn(&str,&Value)->Result<String>)->Result<Value>{
    let body=json!({"policy":POLICY,"root":root,"revision":revision,"contextDigest":plan["contextDigest"],
        "actualCategory":outcome["actualCategory"],"plannedAt":outcome["plannedAt"],"measuredThrough":outcome["measuredThrough"],
        "priorPcmSha256":outcome["priorPcmSha256"],"lastPcmSha256":last_pcm,"independentMusicalQualityAccepted":false});
    Ok(json!({"body":body,"digest":digest(DOMAIN,&body)?}))
}
pub(crate) fn verify_witness(witness:&Value,outcome:&Value,root:&str,revision:&str,last_pcm:&str,digest:&dyn Fn(&str,&Value)->Result<String>)->Result<()>{
    let body=&witness["body"];
    if witness.as_object().is_none_or(|v|v.len()!=2)||body.as_object().is_none_or(|v|v.len()!=10)||
        body["policy"]!=POLICY||body["root"]!=root||body["revision"]!=revision||!sha(&body["contextDigest"])||
        body["actualCategory"]!=outcome["actualCategory"]||body["plannedAt"]!=outcome["plannedAt"]||
        body["measuredThrough"]!=outcome["measuredThrough"]||body["priorPcmSha256"]!=outcome["priorPcmSha256"]||
        body["lastPcmSha256"]!=last_pcm||body["independentMusicalQualityAccepted"]!=false||witness["digest"]!=digest(DOMAIN,body)?{
        return Err("E_INTEGRITY: restored actual Sound reprise witness".into())
    }
    Ok(())
}
/// Verify that the previous measured interval precedes the current position,
/// belongs to the exact same arrangement root/revision/brief/score and covers
/// the same phase of the earlier completed section. It may not assert actual
/// musical identity or contain future/current raw PCM.
pub(crate) fn verify(request:&Value,root:&str,revision:&str,context:&str,position:u64,rate:u64,digest:&dyn Fn(&str,&Value)->Result<String>)->Result<char>{
    let witness=&request["source"];let body=&witness["body"];
    let variation=request.get("variationPolicy").is_some();
    if variation{
        let source=request["sourcePhrase"].as_str().ok_or("E_TYPE: originating Sound direction")?;
        let target=request["targetPhrase"].as_str().ok_or("E_TYPE: current Sound direction")?;
        let instruction=request["instruction"].as_str().ok_or("E_TYPE: common original Sound instruction")?;
        if request["variationPolicy"]!=VARIATION||source==target||gesture(source).is_none()||gesture(source)!=gesture(target)||
            body["contextDigest"]!=digest("acoustic-macro-plan-context",&json!([instruction,source]))?||
            context!=digest("acoustic-macro-plan-context",&json!([instruction,target]))?{
            return Err("E_INTEGRITY: distinct compatible original Sound directions".into())
        }
    }
    if request.as_object().is_none_or(|v|v.len()!=if variation{10}else{6})||witness.as_object().is_none_or(|v|v.len()!=2)||body.as_object().is_none_or(|v|v.len()!=10)||
        request["policy"]!=POLICY||body["policy"]!=POLICY||body["root"]!=root||body["revision"]!=revision||(!variation&&body["contextDigest"]!=context)||
        body["independentMusicalQualityAccepted"]!=false||witness["digest"]!=digest(DOMAIN,body)?||
        !sha(&body["priorPcmSha256"])||!sha(&body["lastPcmSha256"]){return Err("E_INTEGRITY: exact previous Sound reprise observation".into())}
    let start=request["sourceSectionStart"].as_u64().ok_or("E_CLOCK: previous Sound reprise section")?;
    let end=request["sourceSectionEnd"].as_u64().ok_or("E_CLOCK: completed Sound reprise section")?;
    let phase=request["targetPhase"].as_u64().ok_or("E_CLOCK: target Sound reprise phase")?;
    let target_start=request["targetSectionStart"].as_u64().ok_or("E_CLOCK: target Sound reprise section")?;
    let at=body["plannedAt"].as_u64().ok_or("E_CLOCK: observed Sound reprise origin")?;
    let through=body["measuredThrough"].as_u64().ok_or("E_CLOCK: observed Sound reprise extent")?;
    let horizon=future_plan::macro_frames(rate)?;
    let equivalent=start.checked_add(phase).ok_or("E_LIMIT: actual Sound reprise phase")?;
    if start>=end||end>target_start||target_start.checked_add(phase)!=Some(position)||at<start||through>end||
        at.checked_add(horizon)!=Some(through)||equivalent<at||equivalent>=through{
        return Err("E_CLOCK: Sound reprise is not a completed corresponding section phase".into())}
    category(&body["actualCategory"])
}
pub(crate) fn verify_plan(row:&Value,root:&str,revision:&str,context:&str,position:u64,rate:u64,selected:&Value,digest:&dyn Fn(&str,&Value)->Result<String>)->Result<()> {
    let actual=verify(&row["request"],root,revision,context,position,rate,digest)?;
    let chosen=category(selected)?;
    if row.as_object().is_none_or(|v|v.len()!=7)||row["policy"]!=POLICY||row["actualCategory"]!=actual.to_string()||
        row["chosenCategory"]!=chosen.to_string()||row["axisDistance"]!=future_plan::distance(actual,chosen)?||
        row["rawAudioReused"]!=false||row["independentMusicalQualityAccepted"]!=false{
        return Err("E_INTEGRITY: actual Sound reprise decision receipt".into());
    }
    Ok(())
}
/// Maximize learned category logit minus one bit per differing measured axis.
/// The result's probability is still the actual learned category mass, not
/// the adjusted selection score or an asserted confidence of quality.
pub(crate) fn choose(rows:&[(char,f64)],reference:char)->Result<(char,f64)>{
    let (model_best,_)=future_plan::choose(rows)?;
    let top=rows.iter().find(|r|r.0==model_best).unwrap().1;
    let denominator=rows.iter().map(|(_,v)|libm::exp(v-top)).sum::<f64>();
    let mut best=None;
    for &(label,logit)in rows{
        let distance=future_plan::distance(label,reference)?;
        let adjusted=logit-std::f64::consts::LN_2*f64::from(distance);
        if best.as_ref().is_none_or(|(a,score,_)|adjusted>*score||(adjusted==*score&&label<*a)){best=Some((label,adjusted,logit));}
    }
    let (label,_,logit)=best.ok_or("E_MODEL: no acquired reprise categories")?;
    // Underflow means the relative learned mass is not representable; such
    // a category cannot be promoted by our bounded soft observation prior.
    let support=libm::exp(logit-top)/denominator;
    if !support.is_finite()||support<=0.{return Err("E_NUMERIC: learned Sound reprise support".into())}
    Ok((label,support))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn reprise_prior_keeps_actual_learned_forecast_authority()->Result<()>{
    let rows=future_plan::LABELS.iter().map(|c|(*c as char,if *c==b'e'{1.}else if *c==b'h'{0.8}else{-3.})).collect::<Vec<_>>();
    assert_eq!(future_plan::choose(&rows)?.0,'e');assert_eq!(choose(&rows,'h')?.0,'h');
    let mut decisive=rows;decisive[4].1=20.;assert_eq!(choose(&decisive,'h')?.0,'e');Ok(())
 }
}
