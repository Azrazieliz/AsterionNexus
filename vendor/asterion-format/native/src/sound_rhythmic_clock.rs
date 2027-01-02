//! Shared E05 requested beat-clock / observed repeating-accent control.
//! No notes, melody, score transcription, or inferred musical meter. A source
//! contributes a period and phase only when a repeated acoustic pulse is
//! supported by actual contiguous observations.
use crate::Result;
use serde_json::{json,Value};
use std::collections::{VecDeque,BTreeMap};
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
#[derive(Debug)]pub(crate) struct Observed{pub clock:Clock,pub origin:usize,pub span:usize,pub intervals:usize,pub inferred_cycles:usize}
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
    let Some((origin,span,intervals,_))=best.filter(|_|!ambiguous)else{
        // An equally supported local run may merely be offbeat subdivisions.
        // A separated global hypothesis must resolve those actual accents
        // without relying on the local run's selected moment.
        return separated_pulse(&attacks,cell,rate,position,fresh,charge)
    };
    // A short incidental run inside a longer syncopated phrase must not
    // dominate the actual whole observed window. Retain the proven regular
    // path byte-for-byte, but challenge a locally narrow run independently.
    let total_span=attacks.last().unwrap().0-attacks[0].0;
    if (intervals+1)*2<attacks.len()||span.saturating_mul(2)<total_span{
        if let Some(global)=separated_pulse(&attacks,cell,rate,position,fresh,charge)?{return Ok(Some(global))}
        return Ok(None)
    }
    let bpm=60.*rate as f64*intervals as f64/span as f64;
    let numerator=(position as i128-origin as i128)*intervals as i128;
    let phase=numerator.rem_euclid(span as i128)as f64/span as f64;
    Ok(Some(Observed{clock:clock(bpm,phase)?,origin,span,intervals,inferred_cycles:intervals}))
}
/// Discover a repeated accent grid from actual PCM onset evidence without
/// requiring every adjacent attack to be a beat. This is a conservative
/// shared training/production observation, not a score or meter inference.
fn separated_pulse(attacks:&[(usize,f64)],cell:usize,rate:usize,position:usize,fresh:bool,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observed>>{
    if attacks.len()<4{return Ok(None)}
    let minimum=(rate/5).max(cell);let maximum=rate.saturating_mul(2);
    let mut candidates=BTreeMap::<usize,f64>::new();
    for (i,&(first,first_mass)) in attacks.iter().enumerate(){
        for &(last,last_mass) in attacks.iter().skip(i+1){
            charge(12)?;let span=last-first;
            if span>maximum.saturating_mul(2){break}
            // Every proposed period is supported by a pair of recorded
            // onsets and a possible integer number of intervening cycles.
            let start=span.div_ceil(maximum).max(1);let end=span/minimum;
            for k in start..=end{charge(16)?;let period=(span as f64/k as f64/cell as f64).round()as usize;
                if period>0{*candidates.entry(period).or_insert(0.)+=first_mass.min(last_mass);}}
        }
    }
    let total=attacks.iter().map(|(_,mass)|*mass).sum::<f64>();
    if total<=0.{return Ok(None)}
    #[derive(Clone,Copy)]struct Candidate{origin:usize,span:usize,actual:usize,cycles:usize,period:f64,score:f64}
    let mut accepted=Vec::<Candidate>::new();
    for (bins,_) in candidates{
        let period=bins.checked_mul(cell).ok_or("E_LIMIT: separated observed pulse period")?;
        if period<minimum||period>maximum||bins<2{continue}
        let tolerance=(period/14).max(2*cell);let tolerance_bins=tolerance.div_ceil(cell).min((bins-1)/2);
        let mut phases=vec![0.;bins];
        for &(at,mass) in attacks{charge(8)?;phases[(at%period)/cell]+=mass;}
        // Circular phase vote over the measured time resolution. Only the
        // actually supported strongest phase is investigated, not a freely
        // invented beat offset or an arbitrary tempo template.
        let mut best_phase=0usize;let mut best_mass=0f64;
        let mut mass=(0..=2*tolerance_bins).map(|k|phases[(bins+k-tolerance_bins)%bins]).sum::<f64>();
        for i in 0..bins{charge(12)?;
            if mass>best_mass{best_mass=mass;best_phase=i;}
            mass+=phases[(i+tolerance_bins+1)%bins]-phases[(i+bins-tolerance_bins)%bins];
        }
        let center=(best_phase*cell)as i128;let mut correction=0.;let mut weight=0.;
        for &(at,mass) in attacks{charge(12)?;let mut delta=(at as i128-center).rem_euclid(period as i128);if delta>period as i128/2{delta-=period as i128;}
            if delta.unsigned_abs()<=tolerance as u128{correction+=delta as f64*mass;weight+=mass;}}
        let phase=if weight>0.{(center+(correction/weight).round()as i128).rem_euclid(period as i128)as usize}else{best_phase*cell};
        let mut matched=BTreeMap::<i128,(usize,f64)>::new();
        for &(at,mass) in attacks{charge(24)?;
            let cycle=((at as i128-phase as i128)as f64/period as f64).round()as i128;
            let residual=(at as i128-phase as i128-cycle*period as i128).unsigned_abs();
            if residual>tolerance as u128{continue}
            if matched.get(&cycle).is_none_or(|(_,old)|mass>*old){matched.insert(cycle,(at,mass));}
        }
        if matched.len()<4{continue}
        let (&first,&(origin,_))=matched.first_key_value().unwrap();let (&last,&(finish,_))=matched.last_key_value().unwrap();
        let cycles=usize::try_from(last-first)?;if cycles<3||finish<=origin{continue}let span=finish-origin;let refined=span as f64/cycles as f64;
        if refined<minimum as f64||refined>maximum as f64||fresh&&position.saturating_sub(finish)as f64>1.5*refined{continue}
        let mut support=0.;let mut actual=0;
        // Refined exact endpoint clock must remain compatible with each
        // intervening actual onset. Do not count absent/unmatched pulses.
        for (&cycle,&(at,mass)) in &matched{charge(16)?;let expected=origin as f64+(cycle-first)as f64*refined;
            if (at as f64-expected).abs()<=tolerance as f64{support+=mass;actual+=1;}}
        let occupancy=actual as f64/(cycles+1)as f64;let fraction=support/total;
        if actual<4||occupancy<0.7||fraction<0.65{continue}
        // Subdivision aliases that explain weak in-between fills but imply
        // many absent grid locations cannot win just by matching all attacks.
        let score=fraction*occupancy*occupancy;
        accepted.push(Candidate{origin,span,actual,cycles,period:refined,score});
    }
    accepted.sort_by(|a,z|z.score.total_cmp(&a.score).then(z.actual.cmp(&a.actual)));
    let Some(best)=accepted.first()else{return Ok(None)};
    if accepted.iter().skip(1).any(|x|{
        let phase=(x.origin.abs_diff(best.origin)as f64/best.period).fract();
        ((x.period-best.period).abs()>best.period*0.1||phase.min(1.-phase)>0.15)&&best.score-x.score<0.055
    }){return Ok(None)}
    let bpm=60.*rate as f64*best.cycles as f64/best.span as f64;
    let numerator=(position as i128-best.origin as i128)*best.cycles as i128;
    let phase=numerator.rem_euclid(best.span as i128)as f64/best.span as f64;
    Ok(Some(Observed{clock:clock(bpm,phase)?,origin:best.origin,span:best.span,intervals:best.actual-1,inferred_cycles:best.cycles}))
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
        let mut receipt=json!({"policy":EMERGENT_POLICY,"observedThrough":self.frames,"observedOrigin":origin,"span":observed.span,
            "intervals":observed.intervals,"tempoBin":observed.clock.tempo,"phaseBin":observed.clock.phase,
            "usesFutureTarget":false,"claimsDeliveredBeatAccuracy":false,"independentMusicalQualityAccepted":false});
        if observed.inferred_cycles!=observed.intervals{receipt["inferredGridCycles"]=json!(observed.inferred_cycles);}
        Ok(Some((token,receipt)))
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
 #[test]fn nonconsecutive_actual_pulse_survives_offbeats_missing_attack_and_exact_recovery()->Result<()>{
    let rate=1000;let mut tracker=Tracker::new(rate,1)?;let mut pcm=vec![0.01f64;4000];
    // Independently generated percussive PCM, no melody or source recording.
    let primary=[150,550,950,1750,2150,2550,2950,3350,3750];
    let fills=[290,810,1080,1925,2390,2705,3210,3570];
    for (i,&at) in primary.iter().enumerate(){for n in 0..22{pcm[at+n]=(0.77-0.03*(i%3)as f64)*(1.-n as f64/30.)}}
    for &at in &fills{for n in 0..12{pcm[at+n]=0.14*(1.-n as f64/20.)}}
    // The sample clock never inserts a missing physical pulse; its inferred
    // grid spans ten pulses, but only nine distinct onsets support it.
    for &v in &pcm{tracker.append(&[v])?;}
    let (token,proof)=tracker.condition(&|_|Ok(()))?.ok_or("E_TEST: separated acoustic pulse")?;
    assert_eq!(proof["tempoBin"],150);assert_eq!(proof["intervals"],8);assert_eq!(proof["inferredGridCycles"],9);
    assert_eq!(tracker.condition(&|_|Ok(()))?,Tracker::restore(&tracker.wire(),rate,1,4000)?.condition(&|_|Ok(()))?);
    assert_eq!(token,requested(150,rate as u64,3850)?.token());
    for _ in 0..1300{tracker.append(&[0.])?;}
    assert!(tracker.condition(&|_|Ok(())).unwrap().is_none());Ok(())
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

// Independent original percussive PCM, distinct from the fixed regression
// above. No external recording, melody, score, or artistic-quality proxy.
#[cfg(test)]mod fresh_pcm_rhythm{
 use super::*;
 fn next(s:&mut u64)->u64{*s=s.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);*s>>32}
 #[test]fn separate_unseen_rhythmic_and_irregular_recorded_patterns()->Result<()>{
 let mut hit=0;let mut wrong=0;let mut absent=0;let mut negatives=0;let work=std::cell::Cell::new(0u64);let rate=2000usize;
 for i in 0..40{let mut seed=0x75ee6c9a212d405u64+i*19;let p=rate*60/(87+(next(&mut seed)%137)as usize);let n=if i%3==0{16}else{12};let at=120+(next(&mut seed)%50)as usize;let total=at+p*n+100;let mut data=vec![0.004f32;total];let skip1=3+(next(&mut seed)%3)as usize;let skip2=8+(next(&mut seed)%2)as usize;
 for beat in 0..n{if beat!=skip1&&beat!=skip2{let t=at+beat*p+next(&mut seed)as usize%9;let gain=0.63+next(&mut seed)as f32%110./1000.;for k in 0..30{data[t+k]=gain*(1.-k as f32/50.)}}if beat+1<n{let fill=p/5+next(&mut seed)as usize%(p*3/5);if fill>=rate/18&&p-fill>=rate/18{let t=at+beat*p+fill;for k in 0..18{data[t+k]=0.11+next(&mut seed)as f32%30./1000.;}}}}
 let mask=vec![1.;total];let cand=observed(&data,&mask,1,total,total,rate,total,&|w|{work.set(work.get()+w);Ok(())})?.map(|v|v.clock.tempo);let expected=(60.*rate as f64/p as f64).round()as u64;if cand.is_some_and(|v|v.abs_diff(expected)<=2){hit+=1}else if cand.is_some(){wrong+=1}else{absent+=1}

 let mut random=vec![0.005f32;total];let mut t=100;while t+45<total{for k in 0..22{random[t+k]=0.4+next(&mut seed)as f32%100./1000.;}t+=rate/12+next(&mut seed)as usize%(rate*3/5);}
 negatives+=usize::from(observed(&random,&mask,1,total,total,rate,total,&|_|Ok(()))?.is_some());
 }
 println!("Fresh original PCM 40 syncopated/omission: correct {hit}, wrong {wrong}, unresolved {absent}; nominally irregular random attack observations {negatives}/40; metered work {}",work.get());assert!(hit>=38);assert_eq!(wrong,0);assert_eq!(negatives,0);Ok(())}
}
