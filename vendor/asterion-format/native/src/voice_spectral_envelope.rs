//! Phase-insensitive vocal spectral envelope acquired from independently
//! observed PCM. Broad bands deliberately do not identify a speaker, lyrics,
//! notes or a recording. The learned phone-relative spectral shape supplies
//! resonance and articulation evidence independently of total energy.
use crate::{Result,neutral_view::AcousticSpectrum};
pub(super) const BANDS:usize=8;
pub(super) const PARTS:usize=4;
const EDGES:[f64;7]=[250.,500.,900.,1500.,2500.,4000.,8000.];
/// All FFT subwindows remain inside their actual time span. Adapt transform
/// resolution to source support; short intervals or silent bands with no
/// spectral evidence are masked rather than interpreted as a vocal timbre.
pub(super) fn project(samples:&[f64],rate:u32,workspace:u64,charge:&dyn Fn(u64)->Result<()>)->Result<[Option<f64>;BANDS*PARTS]>{
    if rate==0||samples.is_empty()||samples.iter().any(|v|!v.is_finite()||v.abs()>1.){return Err("E_EVIDENCE: actual vocal spectrum source interval".into())}
    let mut result=[None;BANDS*PARTS];let mut planned=None::<(usize,AcousticSpectrum)>;
    // About 5 ms minimum actual support; at 48 kHz it admits a 256-point
    // window. No zero-padding is used as evidence for finer resolution.
    let minimum=(rate as usize/250).max(2).next_power_of_two();
    let preferred=(rate as usize/30).max(minimum).next_power_of_two()/2;
    for part in 0..PARTS{
        let a=(samples.len()as u128*part as u128/PARTS as u128)as usize;
        let z=(samples.len()as u128*(part+1)as u128/PARTS as u128)as usize;
        let n=z-a;if n<minimum{continue}
        let limit=n.min(preferred.max(minimum));let size=1usize<<(usize::BITS-1-limit.leading_zeros());
        if planned.as_ref().is_none_or(|(s,_)|*s!=size){
            // Drop old plan before another allocation; account actual FFT
            // workspace separately from the retained PCM and output bank.
            planned.take();
            if AcousticSpectrum::workspace_bytes(size)?>workspace{return Err("E_RESOURCE_EXHAUSTED: Voice spectral envelope workspace".into())}
            planned=Some((size,AcousticSpectrum::new(size,charge)?));
        }
        let plan=&mut planned.as_mut().unwrap().1;
        let mut powers=[0.;BANDS];let mut support=[false;BANDS];let mut total=0.;let step=(size/2).max(1);let end=z-size;let mut at=a;
        loop{
            let p=plan.powers(&samples[at..at+size],rate,charge)?;
            // Exclude DC; no mean/amplitude offset can masquerade as vocal
            // resonance. Normalize broad-band power after all actual windows.
            for (bin,value)in p.into_iter().enumerate().skip(1){
                charge(8)?;let hz=bin as f64*rate as f64/size as f64;
                let band=EDGES.partition_point(|edge|hz>=*edge);
                powers[band]+=value;total+=value;support[band]=true;
            }
            if at==end{break}at=(at+step).min(end);
        }
        if total>1e-20{
            for band in 0..BANDS{if support[band]{result[part*BANDS+band]=Some((powers[band]/total).max(0.).sqrt().clamp(0.,1.));}}
        }
    }
    Ok(result)
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn time_resolved_envelope_distinguishes_generic_resonances_without_gain_or_phase_identity()->Result<()>{
    let rate=48000;let source=|gain:f64,phase:f64|(0..9600).map(|i|{let hz=if i<4800{700.}else{3200.};gain*(std::f64::consts::TAU*hz*i as f64/rate as f64+phase).sin()}).collect::<Vec<_>>();
    let a=project(&source(0.5,0.),rate,1<<20,&|_|Ok(()))?;let g=project(&source(0.2,0.7),rate,1<<20,&|_|Ok(()))?;
    let strongest=|values:&[Option<f64>]|values.iter().enumerate().filter_map(|(i,v)|v.map(|x|(i,x))).max_by(|a,z|a.1.total_cmp(&z.1)).unwrap().0;
    assert_eq!(strongest(&a[..8]),2);assert_eq!(strongest(&a[24..]),5);
    assert!(a.iter().zip(g).filter_map(|(a,z)|a.zip(z)).all(|(a,z)|(a-z).abs()<0.015));
    let reverse=source(0.5,0.).into_iter().rev().collect::<Vec<_>>();let r=project(&reverse,rate,1<<20,&|_|Ok(()))?;
    assert_eq!(strongest(&r[..8]),5);assert_eq!(strongest(&r[24..]),2);
    assert!(project(&vec![0.;9600],rate,1<<20,&|_|Ok(()))?.iter().all(Option::is_none));
    assert!(project(&vec![0.3;400],rate,1<<20,&|_|Ok(()))?.iter().all(Option::is_none));Ok(())
 }
}
