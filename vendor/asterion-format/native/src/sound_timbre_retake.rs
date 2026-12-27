//! Correct a contradicted acquired spectral role by comparing an independent
//! original draw with the same signed E05 conditioning and output clock.
//! No audio from a companion/source is replayed or copied. The comparison
//! observes the actual quantized candidate using the acquisition vocabulary.
use crate::Result;
use serde_json::{json,Value};
use crate::owned_sound_corpus::{harmonic_language as harmonic,timbre_language as timbre};
pub(super) const POLICY:&str="asterion.sound-acquired-timbre-retake/1";

fn matches(phrase:&str,terms:&[&'static str])->Vec<&'static str>{
    terms.iter().copied().filter(|v|phrase.split(", ").any(|s|s==*v)).collect()
}
pub(super) fn wanted(phrase:&str)->bool{
    !matches(phrase,timbre::BANDS).is_empty()||!matches(phrase,timbre::DENSITY).is_empty()
}
#[derive(Debug)]
pub(super) struct Observation{
    timbre:Vec<&'static str>,harmonic:Vec<&'static str>,rms:f64,envelope:[f64;4],width:f64
}
/// Use exactly the acquisition spectral observation function rather than
/// introducing a second ad-hoc model or quantizing its classifications.
pub(super) fn observe(pcm:&[Vec<f64>],start:usize,end:usize,rate:usize,memory:u64,charge:&dyn Fn(u64)->Result<()>)
    ->Result<Option<Observation>>{
    if pcm.is_empty()||pcm.len()>2||start>=end||pcm.iter().any(|r|r.len()<end){return Err("E_CLOCK: exact Sound timbre comparison extent".into())}
    let ch=pcm.len();let n=end-start;let count=n.checked_mul(ch).ok_or("E_LIMIT: timbre comparison extent")?;
    let held=(count as u64).checked_mul(8).ok_or("E_LIMIT: timbre comparison planar memory")?;
    if held.saturating_add(harmonic::workspace(rate)?)>memory{return Ok(None)}
    let mut planar=Vec::with_capacity(count);let mut energy=[0.;4];let(mut mid,mut side)=(0.,0.);
    for row in pcm{for(i,&x)in row[start..end].iter().enumerate(){
        charge(12)?;
        if !x.is_finite(){return Err("E_NUMERIC: original timbre draw".into())}
        let v=(x*8388608.).round().clamp(-8388608.,8388607.)/8388608.;
        planar.push(v as f32);energy[((i as u128*4)/n as u128)as usize]+=v*v;
    }}
    let total=energy.iter().sum::<f64>();if total<=1e-8{return Ok(None)}
    if ch==2{for i in 0..n{charge(12)?;
        let l=f64::from(planar[i]);let r=f64::from(planar[n+i]);mid+=(l+r).powi(2);side+=(l-r).powi(2);
    }}
    let valid=vec![1f32;count];
    let (h,t)=harmonic::combined(&planar,&valid,ch,n,0,n,rate,memory-held,true,charge)?;
    if t.is_empty(){return Ok(None)}
    Ok(Some(Observation{timbre:t,harmonic:h,rms:libm::sqrt(total/count as f64),
        envelope:energy.map(|v|v/total),width:if ch==2{side/(mid+side).max(1e-20)}else{0.}}))
}
pub(super) fn needs_alternative(base:&Observation,phrase:&str)->bool{
    matches(phrase,timbre::BANDS).into_iter().chain(matches(phrase,timbre::DENSITY))
        .any(|v|!base.timbre.contains(&v))
}
pub(super) fn compare(base:&Observation,next:&Observation,phrase:&str)->(bool,Value){
    let target=matches(phrase,timbre::BANDS).into_iter().chain(matches(phrase,timbre::DENSITY)).collect::<Vec<_>>();
    let old=target.iter().filter(|x|base.timbre.contains(x)).count();
    let new=target.iter().filter(|x|next.timbre.contains(x)).count();
    let preserve=target.iter().all(|x|!base.timbre.contains(x)||next.timbre.contains(x));
    // Preserve matched acquired harmonic instructions without forcing a
    // percussion or diffuse role to be falsely identified as a pitched stem.
    let harmonic_targets=matches(phrase,harmonic::FOCUS).into_iter().chain(matches(phrase,harmonic::CHANGE)).collect::<Vec<_>>();
    let harmonic_ok=harmonic_targets.iter().all(|x|!base.harmonic.contains(x)||next.harmonic.contains(x))&&
        (base.harmonic.is_empty()||!next.harmonic.is_empty());
    let level=(next.rms/base.rms.max(1e-12)-1.).abs();
    let dynamics=base.envelope.iter().zip(next.envelope).map(|(a,z)|(a-z).abs()).sum::<f64>()*0.5;
    let width=(next.width-base.width).abs();
    let selected=new>old&&preserve&&harmonic_ok&&level<=0.20&&dynamics<=0.18&&width<=0.15;
    (selected,json!({"policy":POLICY,"wanted":target,"baselineObserved":base.timbre,"candidateObserved":next.timbre,
        "baselineMatched":old,"candidateMatched":new,"everyMatchedAxisPreserved":preserve,"harmonicGoalNonregressive":harmonic_ok,
        "relativeLevelChange":level,"relativeEnvelopeChange":dynamics,"stereoWidthChange":width,
        "selectedAlternative":selected,"sameLearnedContextAndClock":true,"rawAudioReused":false,"comparedQuantizedInterior":true,
        "claimsInstrumentIdentity":false,"independentMusicalQualityAccepted":false}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn original_role_candidate_corrects_contradicted_bands_without_level_or_clock_regression()->Result<()>{
        // Generic analytic original tones, no melody or actual recording.
        let rate=8192;let n=8192;
        let wave=|hz:f64,gain:f64|vec![(0..n).map(|i|gain*libm::sin(std::f64::consts::TAU*hz*i as f64/rate as f64)).collect()];
        let a=observe(&wave(128.,0.4),0,n,rate,1<<22,&|_|Ok(()))?.unwrap();
        let z=observe(&wave(384.,0.4),0,n,rate,1<<22,&|_|Ok(()))?.unwrap();
        let goal="mid-band energy, concentrated partial energy";
        assert!(needs_alternative(&a,goal));assert!(!needs_alternative(&z,goal));
        let (selected,proof)=compare(&a,&z,goal);assert!(selected,"{}",proof);
        let quiet=observe(&wave(384.,0.04),0,n,rate,1<<22,&|_|Ok(()))?.unwrap();
        assert!(!compare(&a,&quiet,goal).0);
        assert!(observe(&vec![vec![0.;n]],0,n,rate,1<<22,&|_|Ok(()))?.is_none());Ok(())
    }
}
