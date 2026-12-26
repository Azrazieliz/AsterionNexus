//! Shared E05 requested beat-clock / observed repeating-accent control.
//! No notes, melody, score transcription, or inferred musical meter. A source
//! contributes a period and phase only when a repeated acoustic pulse is
//! supported by actual contiguous observations.
use crate::Result;
pub(crate) const POLICY:&str="asterion.sound-accent-clock-conditioning/1";
#[derive(Clone,Debug,PartialEq,Eq)]pub(crate) struct Clock{pub tempo:u64,pub phase:u64}
impl Clock{pub(crate) fn token(&self)->String{format!("B:{:03}:{:02x}",self.tempo,self.phase)}}
fn clock(bpm:f64,phase:f64)->Result<Clock>{
    if !(30.0..=300.0).contains(&bpm)||!(0.0..1.0).contains(&phase){return Err("E_CLOCK: supported requested Sound pulse".into())}
    Ok(Clock{tempo:bpm.round()as u64,phase:((phase*64.).floor()as u64).min(63)})
}
/// Exact rational owner sample clock. Using absolute frame position rather
/// than repeated rounded beat boundaries prevents accumulation or resume drift.
pub(crate) fn requested(bpm:u64,rate:u64,position:u64)->Result<Clock>{
    if !(30..=300).contains(&bpm)||rate==0{return Err("E_CLOCK: requested Sound tempo".into())}
    let denominator=60u128*rate as u128;
    let phase=((position as u128*bpm as u128)%denominator)as f64/denominator as f64;
    clock(bpm as f64,phase)
}
#[derive(Debug)]pub(crate) struct Observed{pub clock:Clock,pub origin:usize,pub span:usize,pub intervals:usize}
pub(crate) fn observed(raw:&[f32],valid:&[f32],channels:usize,extent:usize,count:usize,rate:usize,position:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observed>>{
    if !(1..=2).contains(&channels)||extent<count||position>count||rate==0||extent.checked_mul(channels).is_none_or(|n|n>raw.len()||n>valid.len()){
        return Err("E_CLOCK: actual Sound pulse source support".into());
    }
    let cell=(rate/200).max(1);let mut levels=Vec::new();
    for start in (0..count).step_by(cell){let end=start.saturating_add(cell).min(count);let mut energy=0.;
        for ch in 0..channels{for t in start..end{let k=ch*extent+t;let v=raw[k]as f64;
            if valid[k]!=1.||!v.is_finite()||v.abs()>1.{return Err("E_EVIDENCE: exact rhythmic Sound original support".into())}energy+=v*v;}}
        charge((end-start)as u64*8)?;levels.push((energy/((end-start)*channels)as f64).sqrt());
    }
    let peak=levels.iter().copied().fold(0.,f64::max);if peak<=1e-8{return Ok(None)}
    let mut attacks:Vec<(usize,f64)>=Vec::new();
    for (i,p)in levels.windows(2).enumerate(){let rise=p[1]-p[0];let strength=rise/(p[0]+p[1]+1e-12);
        if rise<peak*0.06||strength<0.24{continue}
        let at=(i+1)*cell;
        if let Some(last)=attacks.last_mut(){if at-last.0<(rate/20).max(1){if rise>last.1{*last=(at,rise)}continue}}
        attacks.push((at,rise));
    }
    // Need at least three observed onsets, not just a pair. Evaluate actual
    // consecutive intervals; competing equally supported periods remain
    // unresolved rather than selecting a fictitious beat or meter.
    let mut best:Option<(usize,usize,usize,f64)>=None;let mut ambiguous=false;
    for first in 0..attacks.len().saturating_sub(2){
        let start=attacks[first].0;let interval=attacks[first+1].0-start;
        if interval<rate/5||interval>rate.saturating_mul(2){continue}
        let tolerance=(interval/12).max(2*cell);let mut end=first+2;
        while end<attacks.len(){charge(8)?;let delta=attacks[end].0-attacks[end-1].0;
            if delta.abs_diff(interval)>tolerance{break;}end+=1;
        }
        let intervals=end-first-1;if intervals<2{continue}
        let span=attacks[end-1].0-start;let mean=span as f64/intervals as f64;
        let bpm=60.*rate as f64/mean;if !(30.0..=300.0).contains(&bpm){continue}
        if let Some((_,_,prior,old))=best{
            if intervals<prior{continue}
            if intervals==prior{if (mean-old).abs()>old*0.1{ambiguous=true;}continue}
        }
        best=Some((start,span,intervals,mean));ambiguous=false;
    }
    let Some((origin,span,intervals,_))=best.filter(|_|!ambiguous)else{return Ok(None)};
    let bpm=60.*rate as f64*intervals as f64/span as f64;
    let numerator=(position as i128-origin as i128)*intervals as i128;
    let phase=numerator.rem_euclid(span as i128)as f64/span as f64;
    Ok(Some(Observed{clock:clock(bpm,phase)?,origin,span,intervals}))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn three_real_pulses_teach_exact_clock_and_irregular_evidence_does_not()->Result<()>{
    let rate=1000;let mut data=vec![0.01;1600];for p in [100,500,900,1300]{data[p..p+30].fill(0.7)}
    let mask=vec![1.;data.len()];let r=observed(&data,&mask,1,data.len(),data.len(),rate,700,&|_|Ok(()))?.unwrap();
    assert_eq!(r.clock,requested(150,rate as u64,600)?);assert_eq!(r.clock.phase,32);assert_eq!(r.intervals,3);
    let mut irregular=vec![0.01;1600];for p in [100,340,900]{irregular[p..p+20].fill(0.7)}
    assert!(observed(&irregular,&mask,1,data.len(),data.len(),rate,700,&|_|Ok(()))?.is_none());
    assert_eq!(requested(137,48000,12345)?,requested(137,48000,12345+60*48000)?);Ok(())
 }
}
