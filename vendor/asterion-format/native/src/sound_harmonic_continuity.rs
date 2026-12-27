//! Original learned-wave continuity comparison. Temporary chromatic energy
//! is reduced to overlap/difference scalars; no pitch sequence, chord, score,
//! source recording or class vector is retained or synthesized from it.
use crate::{Result,neutral_view::AcousticSpectrum};
use serde_json::{json,Value};
pub(super) const POLICY:&str="asterion.sound-acquired-harmonic-continuity/1";
fn quantized(x:f64)->f64{(x*8388608.).round().clamp(-8388608.,8388607.)/8388608.}
pub(super) struct Observer{plan:AcousticSpectrum,size:usize,rate:usize}
pub(super) struct Observation{bins:[f64;12],focus:f64,rms:f64,envelope:[f64;4],coverage:f64}
impl Observer{
    pub(super) fn new(rate:usize,prior:usize,interior:usize,memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Self>>{
        if rate==0{return Err("E_CLOCK: original Sound harmonic continuity".into())}
        let extent=prior.min(interior);if extent<2{return Ok(None)}
        let max=1usize<<(usize::BITS-1-extent.leading_zeros());
        let desired=(rate/8).max(2).checked_next_power_of_two().ok_or("E_LIMIT: Sound continuity spectrum")?;
        let size=max.min(desired);
        // Require adequate physical resolution; no invented tonal evidence
        // on a transient-only or excessively short native window.
        if size<rate/16||AcousticSpectrum::workspace_bytes(size)?.saturating_add(size as u64*16)>memory{return Ok(None)}
        Ok(Some(Self{plan:AcousticSpectrum::new(size,charge)?,size,rate}))
    }
    pub(super) fn observe(&mut self,pcm:&[Vec<f64>],a:usize,z:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observation>>{
        if pcm.is_empty()||a>=z||pcm.iter().any(|r|z>r.len()){return Err("E_SHAPE: actual Sound continuity extent".into())}
        if z-a<self.size{return Ok(None)}
        let mut agg=[0.;12];let(mut count,mut supported)=(0usize,0usize);
        for at in (a..=z-self.size).step_by(self.size){
            let mut window=[0.;12];let mut used=0usize;
            for channel in pcm{
                let quantified=channel[at..at+self.size].iter().map(|v|quantized(*v)).collect::<Vec<_>>();
                let p=self.plan.powers(&quantified,self.rate as u32,charge)?;
                if let Some(bins)=crate::owned_sound_corpus::harmonic_language::spectrum(&p,self.rate,self.size,charge)?{
                    for i in 0..12{window[i]+=bins[i]}used+=1;
                }
            }
            count+=1;if used>0{supported+=1;for i in 0..12{agg[i]+=window[i]/used as f64;}}
        }
        if supported==0||supported*2<count{return Ok(None)}
        for x in &mut agg{*x/=supported as f64;}
        let focus=1.-agg.iter().filter(|v|**v>0.).map(|v|-v*libm::log2(*v)).sum::<f64>()/libm::log2(12.);
        let mut energy=[0.;4];let mut mass=[0usize;4];
        charge(((z-a)*pcm.len())as u64*8)?;
        for row in pcm{for(i,&x)in row[a..z].iter().enumerate(){
            let k=((i as u128*4)/(z-a)as u128)as usize;
            let actual=quantized(x);energy[k]+=actual*actual;mass[k]+=1;
        }}
        let total=energy.iter().sum::<f64>();if total<=1e-8{return Ok(None)}
        let rms=libm::sqrt(total/mass.iter().sum::<usize>()as f64);
        let envelope=energy.map(|x|x/total);
        Ok(Some(Observation{bins:agg,focus,rms,envelope,coverage:supported as f64/count as f64}))
    }
}
pub(super) fn difference(a:&Observation,z:&Observation)->f64{
    a.bins.iter().zip(z.bins).map(|(a,z)|(a-z).abs()).sum::<f64>()*0.5
}
pub(super) fn needs_alternative(prior:&Observation,baseline:&Observation)->bool{
    // The acquired stable-energy vocabulary uses <0.18 as genuinely stable.
    // Only a material contradiction warrants another expensive native draw.
    difference(prior,baseline)>0.30
}
pub(super) fn compare(prior:&Observation,baseline:&Observation,candidate:&Observation,phrase:&str)->(bool,Value){
    let before=difference(prior,baseline);let after=difference(prior,candidate);
    let level=(candidate.rms/baseline.rms.max(1e-12)-1.).abs();
    let focus=(candidate.focus-baseline.focus).abs();
    let rhythm=baseline.envelope.iter().zip(candidate.envelope).map(|(a,z)|(a-z).abs()).sum::<f64>()*0.5;
    // Do not win by collapsing polyphonic content, replacing dynamics, or
    // turning a tonal window into silence/noise.
    let focus_goal_preserved=(!phrase.split(", ").any(|v|v=="focused pitch-class energy")||baseline.focus<=0.45||candidate.focus>0.45)&&
        (!phrase.split(", ").any(|v|v=="distributed pitch-class energy")||baseline.focus>=0.25||candidate.focus<0.25);
    let selected=before>0.30&&before-after>0.08&&level<=0.20&&focus<=0.12&&rhythm<=0.18&&candidate.coverage+1e-9>=baseline.coverage&&focus_goal_preserved;
    (selected,json!({"policy":POLICY,"baselineDistance":before,"candidateDistance":after,
        "relativeLevelChange":level,"concentrationChange":focus,"relativeEnvelopeChange":rhythm,
        "baselineHarmonicCoverage":baseline.coverage,"candidateHarmonicCoverage":candidate.coverage,"focusGoalNonregressive":focus_goal_preserved,
        "selectedAlternative":selected,"sourceOwnGeneratedPrefix":true,"sameLearnedContextAndClock":true,
        "rawAudioReused":false,"comparedQuantizedInterior":true,"independentMusicalQualityAccepted":false}))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn actual_generic_cross_window_harmonic_compatibility_retains_concurrent_spectrum_and_level()->Result<()>{
    let rate=16000;let n=4096;let sample=|hz:f64,gain:f64|{
        vec![(0..n).map(|i|{let t=i as f64/rate as f64;gain*(0.24*libm::sin(std::f64::consts::TAU*hz*t)+0.18*libm::sin(std::f64::consts::TAU*(hz*1.5)*t))}).collect::<Vec<_>>()]
    };
    let prior=sample(180.,1.);let discordant=sample(240.,1.);let related=sample(180.,1.);let collapsed=sample(180.,0.25);
    let mut observer=Observer::new(rate,n,n,1<<20,&|_|Ok(()))?.unwrap();
    let a=observer.observe(&prior,0,n,&|_|Ok(()))?.unwrap();let b=observer.observe(&discordant,0,n,&|_|Ok(()))?.unwrap();
    let z=observer.observe(&related,0,n,&|_|Ok(()))?.unwrap();let quiet=observer.observe(&collapsed,0,n,&|_|Ok(()))?.unwrap();
    assert!(needs_alternative(&a,&b));let(changed,proof)=compare(&a,&b,&z,"stable pitch-class energy");assert!(changed,"{proof}");
    assert!(!compare(&a,&b,&quiet,"stable pitch-class energy").0);println!("{proof}");Ok(())
 }
}
