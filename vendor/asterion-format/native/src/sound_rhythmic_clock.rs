//! Shared E05 requested beat-clock / observed repeating-accent control.
//! No notes, melody, score transcription, or inferred musical meter. A source
//! contributes a period and phase only when a repeated acoustic pulse is
//! supported by actual contiguous observations.
use crate::Result;
use serde_json::{json,Value};
use std::collections::VecDeque;
pub(crate) const EMERGENT_POLICY:&str="asterion.sound-emergent-accent-conditioning/1";
pub(crate) const POLICY:&str="asterion.sound-accent-clock-conditioning/1";
pub(crate) const SHARED_POLICY:&str="asterion.sound-shared-master-rhythm/1";
#[derive(Clone,Debug,PartialEq,Eq)]pub(crate) struct Clock{pub tempo:u64,pub phase:u64}
impl Clock{pub(crate) fn token(&self)->String{format!("B:{:03}:{:02x}",self.tempo,self.phase)}}
fn clock(bpm:f64,phase:f64)->Result<Clock>{
    if !(30.0..=300.0).contains(&bpm)||!(0.0..1.0).contains(&phase){return Err("E_CLOCK: supported requested Sound pulse".into())}
    Ok(Clock{tempo:bpm.round()as u64,phase:((phase*64.).floor()as u64).min(63)})
}
/// Exact rational owner sample clock. Using absolute frame position rather
/// than repeated rounded beat boundaries prevents accumulation or resume drift.
pub(crate) fn requested(bpm:u64,rate:u64,position:u64)->Result<Clock>{
    if bpm==0||rate==0{return Err("E_CLOCK: requested Sound tempo".into())}
    let denominator=60u128*rate as u128;
    // Observed-pulse limits belong to the acquisition observer, not to an
    // exact authored input. Preserve any finite positive requested tempo and
    // its integer rational phase without claiming delivered beat accuracy.
    let phase=(((position as u128*bpm as u128)%denominator)*64/denominator)as u64;
    Ok(Clock{tempo:bpm,phase})
}
/// A layer retains its local production extent and owner placement. Only
/// the phase condition uses the common master sample-clock coordinate.
pub(crate) fn layer_request(row:&Value,rate:u64,position:u64)->Result<(Clock,Value)>{
    let shared=row.get("phaseOriginFrames").is_some();
    if row["policy"]!=POLICY||row.as_object().is_none_or(|v|v.len()!=if shared{4}else{2})||
        shared&&row["sharedPolicy"]!=SHARED_POLICY{
        return Err("E_SCOPE: exact requested Sound layer pulse".into())
    }
    let bpm=row["bpm"].as_u64().ok_or("E_CLOCK: selected Sound tempo")?;
    let origin=if shared{row["phaseOriginFrames"].as_u64().ok_or("E_CLOCK: shared Sound phase origin")?}else{0};
    let global=position.checked_add(origin).ok_or("E_LIMIT: shared Sound sample position")?;
    let clock=requested(bpm,rate,global)?;
    let mut proof=json!({"policy":POLICY,"bpm":bpm,"position":position,"tempoBin":clock.tempo,"phaseBin":clock.phase,
        "claimsDeliveredBeatAccuracy":false,"independentMusicalQualityAccepted":false});
    if shared{proof["sharedPolicy"]=json!(SHARED_POLICY);proof["phaseOriginFrames"]=json!(origin);proof["globalPosition"]=json!(global);}
    Ok((clock,proof))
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
    observed_levels(&levels,cell,rate,position,false,charge)
}
fn observed_levels(levels:&[f64],cell:usize,rate:usize,position:usize,fresh:bool,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observed>>{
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
        // A previously coherent pulse is not continuing evidence once its
        // most recent actual accent is no longer temporally plausible.
        if fresh&&position.saturating_sub(attacks[end-1].0) as f64>1.5*mean{continue}
        if let Some((old_start,_,prior,old))=best{
            if intervals<prior{continue}
            if intervals==prior{
                if (mean-old).abs()>old*0.1{ambiguous=true;}
                if fresh{
                    let phase=(start.abs_diff(old_start)as f64/old).fract();
                    if phase.min(1.-phase)>0.15{ambiguous=true;}
                }
                continue
            }
        }
        best=Some((start,span,intervals,mean));ambiguous=false;
    }
    let Some((origin,span,intervals,_))=best.filter(|_|!ambiguous)else{return Ok(None)};
    let bpm=60.*rate as f64*intervals as f64/span as f64;
    let numerator=(position as i128-origin as i128)*intervals as i128;
    let phase=numerator.rem_euclid(span as i128)as f64/span as f64;
    Ok(Some(Observed{clock:clock(bpm,phase)?,origin,span,intervals}))
}
/// A rolling source of actual delivered 5 ms energy cells. Eight seconds
/// covers four periods at the lowest admitted 30 BPM; it bounds analysis
/// memory, never the length of the user's Sound. No PCM or pitch is retained.
#[derive(Clone)]pub(crate) struct Tracker{rate:usize,channels:usize,frames:u64,power:f64,partial:usize,levels:VecDeque<f64>}
impl Tracker{
    pub(crate) fn new(rate:usize,channels:usize)->Result<Self>{
        if rate==0||!(1..=2).contains(&channels){return Err("E_CLOCK: emergent Sound pulse shape".into())}
        Ok(Self{rate,channels,frames:0,power:0.,partial:0,levels:VecDeque::new()})
    }
    fn cell(&self)->usize{(self.rate/200).max(1)}
    fn capacity(&self)->usize{self.rate.saturating_mul(8).div_ceil(self.cell())}
    pub(crate) fn append(&mut self,frame:&[f64])->Result<()>{
        if frame.len()!=self.channels||frame.iter().any(|v|!v.is_finite()||v.abs()>1.){return Err("E_EVIDENCE: actual emergent Sound frame".into())}
        // Same energy/channel law as source rhythmic acquisition.
        self.power+=frame.iter().map(|v|v*v).sum::<f64>();self.partial+=1;
        self.frames=self.frames.checked_add(1).ok_or("E_LIMIT: emergent Sound position")?;
        if self.partial==self.cell(){
            let value=(self.power/(self.partial*self.channels)as f64).sqrt();
            if self.levels.len()==self.capacity(){self.levels.pop_front();}
            self.levels.push_back(value);self.partial=0;self.power=0.;
        }
        Ok(())
    }
    pub(crate) fn wire(&self)->Value{
        json!({"policy":EMERGENT_POLICY,"through":self.frames,"rate":self.rate,"channels":self.channels,"partial":self.partial,
            "power":format!("{:016x}",self.power.to_bits()),"levels":self.levels.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>()})
    }
    pub(crate) fn restore(row:&Value,rate:usize,channels:usize,position:u64)->Result<Self>{
        let mut s=Self::new(rate,channels)?;
        let read=|v:&Value|->Result<f64>{
            let hex=v.as_str().filter(|x|x.len()==16&&x.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))).ok_or("E_TYPE: exact emergent Sound moment")?;
            let n=f64::from_bits(u64::from_str_radix(hex,16)?);
            if !n.is_finite()||n<0.{return Err("E_EVIDENCE: emergent Sound moment".into())}Ok(n)
        };
        if row.as_object().is_none_or(|v|v.len()!=7)||row["policy"]!=EMERGENT_POLICY||row["through"]!=position||row["rate"]!=rate||row["channels"]!=channels{
            return Err("E_INTEGRITY: retained emergent Sound clock".into())
        }
        let cells=position/s.cell()as u64;let length=cells.min(s.capacity()as u64)as usize;
        s.partial=usize::try_from(row["partial"].as_u64().ok_or("E_CLOCK: retained emergent partial cell")?)?;
        s.power=read(&row["power"])?;
        if s.partial as u64!=position%s.cell()as u64||s.power>(s.partial*channels)as f64+1e-10{
            return Err("E_EVIDENCE: retained emergent Sound partial energy".into())
        }
        let levels=row["levels"].as_array().filter(|v|v.len()==length).ok_or("E_CLOCK: retained emergent Sound coverage")?;
        for level in levels{let v=read(level)?;if v>1.+1e-10{return Err("E_EVIDENCE: retained emergent Sound RMS".into())}s.levels.push_back(v);}
        s.frames=position;Ok(s)
    }
    pub(crate) fn condition(&self,charge:&dyn Fn(u64)->Result<()>)->Result<Option<(String,Value)>>{
        if self.levels.len()<3{return Ok(None)}
        let extent=self.levels.len().checked_mul(self.cell()).ok_or("E_LIMIT: emergent Sound observation span")?;
        let position=extent.checked_add(self.partial).ok_or("E_LIMIT: emergent Sound observation position")?;
        charge(self.levels.len()as u64*16)?;
        let contiguous=self.levels.iter().copied().collect::<Vec<_>>();
        let Some(observed)=observed_levels(&contiguous,self.cell(),self.rate,position,true,charge)?else{return Ok(None)};
        let offset=self.frames.checked_sub(position as u64).ok_or("E_CLOCK: emergent Sound history extent")?;
        let origin=offset.checked_add(observed.origin as u64).ok_or("E_LIMIT: emergent Sound origin")?;
        let token=observed.clock.token();
        Ok(Some((token,json!({"policy":EMERGENT_POLICY,"observedThrough":self.frames,"observedOrigin":origin,"span":observed.span,
            "intervals":observed.intervals,"tempoBin":observed.clock.tempo,"phaseBin":observed.clock.phase,
            "usesFutureTarget":false,"claimsDeliveredBeatAccuracy":false,"independentMusicalQualityAccepted":false}))))
    }
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn emergent_actual_pulse_is_causal_exact_on_resume_and_expires_in_silence()->Result<()>{
    let rate=1000;let mut tracker=Tracker::new(rate,2)?;
    for i in 0..1600{let x=if [100,500,900,1300].iter().any(|&p|i>=p&&i<p+30){0.7}else{0.01};tracker.append(&[x,-x])?;}
    let (token,proof)=tracker.condition(&|_|Ok(()))?.unwrap();assert_eq!(proof["tempoBin"],150);assert_eq!(proof["observedThrough"],1600);
    let mut resumed=Tracker::restore(&tracker.wire(),rate,2,1600)?;
    assert_eq!(resumed.condition(&|_|Ok(()))?,Some((token,proof)));
    for _ in 0..1000{tracker.append(&[0.,0.])?;resumed.append(&[0.,0.])?;}
    assert_eq!(tracker.wire(),resumed.wire());assert!(tracker.condition(&|_|Ok(())).unwrap().is_none());
    let mut detached=tracker.wire();detached["partial"]=json!(4);assert!(Tracker::restore(&detached,rate,2,2600).is_err());Ok(())
 }
 #[test]fn same_master_clock_aligns_non_whole_beat_layer_placement_without_moving_source_clock()->Result<()>{
    let bpm=120;let rate=48000;
    let base=json!({"policy":POLICY,"bpm":bpm});
    let layer=json!({"policy":POLICY,"bpm":bpm,"sharedPolicy":SHARED_POLICY,"phaseOriginFrames":6000});
    let (master,_)=layer_request(&base,rate,6000)?;
    let (placed,proof)=layer_request(&layer,rate,0)?;
    assert_eq!(master,placed);assert_eq!(placed.phase,16);assert_eq!(proof["position"],0);assert_eq!(proof["globalPosition"],6000);
    assert_eq!(layer_request(&layer,rate,231123)?.0,layer_request(&base,rate,237123)?.0);
    assert_ne!(layer_request(&base,rate,0)?.0,placed);
    let mut broken=layer;broken["sharedPolicy"]=json!("wrong");assert!(layer_request(&broken,rate,0).is_err());Ok(())
 }
 #[test]fn authored_tempo_is_not_limited_to_the_observed_pulse_training_band()->Result<()>{
    let slow=json!({"policy":POLICY,"bpm":20});
    let fast=json!({"policy":POLICY,"bpm":480,"sharedPolicy":SHARED_POLICY,"phaseOriginFrames":400});
    let (_,a)=layer_request(&slow,48000,36000)?;assert_eq!(a["tempoBin"],20);assert_eq!(a["phaseBin"],16);
    let (_,b)=layer_request(&fast,48000,1100)?;assert_eq!(b["tempoBin"],480);assert_eq!(b["phaseBin"],16);
    assert_eq!(b["globalPosition"],1500);assert_eq!(b["claimsDeliveredBeatAccuracy"],false);
    assert!(requested(0,48000,0).is_err());Ok(())
 }
 #[test]fn three_real_pulses_teach_exact_clock_and_irregular_evidence_does_not()->Result<()>{
    let rate=1000;let mut data=vec![0.01;1600];for p in [100,500,900,1300]{data[p..p+30].fill(0.7)}
    let mask=vec![1.;data.len()];let r=observed(&data,&mask,1,data.len(),data.len(),rate,700,&|_|Ok(()))?.unwrap();
    assert_eq!(r.clock,requested(150,rate as u64,600)?);assert_eq!(r.clock.phase,32);assert_eq!(r.intervals,3);
    let mut irregular=vec![0.01;1600];for p in [100,340,900]{irregular[p..p+20].fill(0.7)}
    assert!(observed(&irregular,&mask,1,data.len(),data.len(),rate,700,&|_|Ok(()))?.is_none());
    assert_eq!(requested(137,48000,12345)?,requested(137,48000,12345+60*48000)?);Ok(())
 }
}
