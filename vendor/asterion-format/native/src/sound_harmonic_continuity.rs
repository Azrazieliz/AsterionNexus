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
// Original song only: the performed voice has an independently measured
// periodic center. This is a relative consonance comparison, not a copied
// melodic target, synthesized accompaniment score or musical-quality claim.
pub(super) const SONG_POLICY:&str="asterion.original-song-measured-harmonic-retake/1";
#[derive(Clone,Debug)]
struct Note{start:u64,end:u64,center:u64,class:usize}
pub(super) struct SongWitness{pub source:String,pub digest:String,pub through:u64,notes:Vec<Note>}
fn sha(v:&Value)->Result<String>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c))).map(str::to_owned).ok_or_else(||"E_INTEGRITY: original song witness digest".into())}
impl SongWitness{
 pub(super) fn open(q:&Value,origin:u64,remaining:usize,frames:usize)->Result<Option<Self>>{
    let Some(row)=q.get("songHarmonyWitness")else{return Ok(None)};
    let through=row["through"].as_u64().ok_or("E_CLOCK: original song witness extent")?;
    if row.as_object().is_none_or(|o|o.len()!=6)||row["policy"]!=SONG_POLICY||row["origin"]!=origin||through<=origin||
        through-origin>remaining.min(frames)as u64{return Err("E_CLOCK: exact original song note aperture".into())}
    let mut notes=Vec::new();let mut end=0;
    for v in row["notes"].as_array().ok_or("E_TYPE: original song periodic evidence")?{
        let start=v["start"].as_u64().ok_or("E_CLOCK: performed original note start")?;
        let z=v["end"].as_u64().ok_or("E_CLOCK: performed original note end")?;
        let center=v["center"].as_u64().ok_or("E_CLOCK: measured original note center")?;
        let class=v["pitchClass"].as_u64().filter(|n|*n<12).ok_or("E_RANGE: original note chromatic class")? as usize;
        if v.as_object().is_none_or(|o|o.len()!=5)||start<end||start>center||center>=z||center<origin||center>=through{
            return Err("E_INTEGRITY: ordered independently measured original note aperture".into())}
        let _=sha(&v["observationDigest"])?;end=z;notes.push(Note{start,end:z,center,class});
    }
    Ok((!notes.is_empty()).then_some(Self{source:sha(&row["sourceDigest"])?,digest:sha(&row["evidenceDigest"])?,through,notes}))
 }
}
#[derive(Clone,Debug)]pub(super) struct SongFit{cells:Vec<(usize,f64)>,loss:f64}
impl Observer{
 /// Only analyze a cell that remains within the same supported sung note even
 /// at either end of the actual native splice search. Quantized PCM interior
 /// is not altered by the boundary bridge. The vocal center chooses the cell
 /// location, not the waveform or note of the independently generated part.
 pub(super) fn song_fit(&mut self,pcm:&[Vec<f64>],start:usize,end:usize,origin:u64,prefix:usize,radius:usize,
    witness:&SongWitness,charge:&dyn Fn(u64)->Result<()>)->Result<Option<SongFit>>{
    let mut cells=Vec::new();
    for(i,n)in witness.notes.iter().enumerate(){
        let Some(local)=n.center.checked_sub(origin).and_then(|v|usize::try_from(v).ok()).and_then(|v|v.checked_add(prefix))else{continue};
        let Some(a)=local.checked_sub(self.size/2)else{continue};
        let Some(z)=a.checked_add(self.size)else{continue};
        if a<start||z>end{continue}
        let Some(first)=a.checked_sub(prefix.saturating_add(radius)).and_then(|v|origin.checked_add(v as u64))else{continue};
        let Some(last)=z.checked_sub(prefix.saturating_sub(radius)).and_then(|v|origin.checked_add(v as u64))else{continue};
        if first<n.start||last>n.end{continue}
        let Some(obs)=self.observe(pcm,a,z,charge)?else{continue};
        // Broad ordinary tonal interval compatibility, octaves collapsed.
        // Do not reward simply mirroring the voice over an independent
        // third/fifth/sixth. Retain the native acquired waveform unchanged.
        let tension=[0.20,1.0,0.65,0.05,0.05,0.12,0.95,0.03,0.12,0.10,0.60,1.0];
        let loss=obs.bins.iter().enumerate().map(|(k,w)|w*tension[(k+12-n.class)%12]).sum::<f64>();
        cells.push((i,loss));
    }
    if cells.is_empty(){return Ok(None)}
    let loss=cells.iter().map(|r|r.1).sum::<f64>()/cells.len()as f64;
    Ok(Some(SongFit{cells,loss}))
 }
}
pub(super) fn song_needs_alternative(fit:&SongFit)->bool{fit.loss>0.25}
pub(super) fn compare_song(base:&Observation,candidate:&Observation,a:&SongFit,z:&SongFit,own:Option<&Observation>,
    witness:&SongWitness,phrase:&str)->(bool,Value){
    let level=(candidate.rms/base.rms.max(1e-12)-1.).abs();
    let focus=(candidate.focus-base.focus).abs();
    let rhythm=base.envelope.iter().zip(candidate.envelope).map(|(a,z)|(a-z).abs()).sum::<f64>()*0.5;
    let support=a.cells.len()==z.cells.len()&&a.cells.iter().zip(&z.cells).all(|(a,z)|a.0==z.0);
    let note_nonregressive=support&&a.cells.iter().zip(&z.cells).all(|(a,z)|z.1<=a.1+1e-8);
    let own_distances=own.map(|p|(difference(p,base),difference(p,candidate)));
    let own_nonregressive=own_distances.is_none_or(|(a,z)|z<=a+1e-8);
    let own_improved=own_distances.is_some_and(|(a,z)|a>0.30&&a-z>0.08);
    let goal=(!phrase.split(", ").any(|v|v=="focused pitch-class energy")||base.focus<=0.45||candidate.focus>0.45)&&
        (!phrase.split(", ").any(|v|v=="distributed pitch-class energy")||base.focus>=0.25||candidate.focus<0.25);
    let selected=((song_needs_alternative(a)&&a.loss-z.loss>0.08)||own_improved)&&note_nonregressive&&own_nonregressive&&
        level<=0.20&&focus<=0.12&&rhythm<=0.18&&candidate.coverage+1e-9>=base.coverage&&goal;
    (selected,json!({"policy":SONG_POLICY,"sourceDigest":witness.source,"evidenceDigest":witness.digest,
        "witnessThrough":witness.through,"baselineTension":a.loss,"candidateTension":z.loss,"supportedBaselineNotes":a.cells.len(),"supportedCandidateNotes":z.cells.len(),
        "sameNoteSupport":support,"everyNoteNonregressive":note_nonregressive,"ownContinuityNonregressive":own_nonregressive,"ownBaselineDistance":own_distances.map(|v|v.0),"ownCandidateDistance":own_distances.map(|v|v.1),
        "relativeLevelChange":level,"concentrationChange":focus,"relativeEnvelopeChange":rhythm,
        "baselineHarmonicCoverage":base.coverage,"candidateHarmonicCoverage":candidate.coverage,"focusGoalNonregressive":goal,
        "selectedAlternative":selected,"sameLearnedContextAndClock":true,"independentMusicalQualityAccepted":false,
        "rawAudioReused":false,"comparedQuantizedInterior":true}))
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
 #[test]fn original_song_independent_actual_spectral_note_agreement_and_clock()->Result<()>{
    let rate=16000;let n=8192;let sample=|hz:f64,gain:f64|{
        vec![(0..n).map(|i|gain*0.24*libm::sin(std::f64::consts::TAU*hz*i as f64/rate as f64)).collect::<Vec<_>>()]
    };
    let request=json!({"songHarmonyWitness":{"policy":SONG_POLICY,"origin":1000,"through":8000,
        "sourceDigest":"a".repeat(64),"evidenceDigest":"b".repeat(64),"notes":[
            {"start":1800,"end":5000,"center":3400,"pitchClass":0,"observationDigest":"c".repeat(64)}]}});
    let witness=SongWitness::open(&request,1000,7000,n)?.unwrap();
    assert!(SongWitness::open(&request,1001,7000,n).is_err());
    let mut observer=Observer::new(rate,1024,1024,1<<20,&|_|Ok(()))?.unwrap();
    let bad=sample(466.1638,1.);let good=sample(659.2551,1.);let collapsed=sample(659.2551,0.2);
    let b=observer.song_fit(&bad,336,7000,1000,256,16,&witness,&|_|Ok(()))?.unwrap();
    let z=observer.song_fit(&good,336,7000,1000,256,16,&witness,&|_|Ok(()))?.unwrap();
    assert!(song_needs_alternative(&b)&&b.loss-z.loss>0.08);
    let base=observer.observe(&bad,336,7000,&|_|Ok(()))?.unwrap();
    let candidate=observer.observe(&good,336,7000,&|_|Ok(()))?.unwrap();
    let quiet=observer.observe(&collapsed,336,7000,&|_|Ok(()))?.unwrap();
    let (selected,proof)=compare_song(&base,&candidate,&b,&z,None,&witness,"");assert!(selected,"{proof}");
    assert!(!compare_song(&base,&quiet,&b,&z,None,&witness,"").0);
    // A window whose actual voice note cannot enclose both splice outcomes
    // remains unsupported rather than matching a future/adjacent note.
    let mut short=request.clone();short["songHarmonyWitness"]["notes"][0]["start"]=json!(3300);
    short["songHarmonyWitness"]["notes"][0]["end"]=json!(3500);
    let short=SongWitness::open(&short,1000,7000,n)?.unwrap();
    assert!(observer.song_fit(&good,336,7000,1000,256,16,&short,&|_|Ok(()))?.is_none());Ok(())
 }

}
