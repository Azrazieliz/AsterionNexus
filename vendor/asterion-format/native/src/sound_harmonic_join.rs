//! A continuity decision over already generated PCM, not a transcription
//! or a harmonic model. Never change pitches or add samples from a source.
//! A genuinely periodic retained tail supplies a longer phase-alignment
//! observation; an attack, silence or aperiodic tail retains the native
//! short-waveform splice. The new section keeps its independent PCM.
use crate::Result;
pub(super) const POLICY:&str="asterion.sound-periodic-join/1";

#[derive(Clone, Copy, Debug)]
pub(super) struct Join {pub start:usize,pub period:usize,pub correlation:f64}
fn correlation(a:&[Vec<f64>],z:&[Vec<f64>],ae:usize,ze:usize,n:usize,stride:usize,charge:&mut impl FnMut(u64)->Result<()>)->Result<(f64,f64)> {
    let mut aa=0.;let mut zz=0.;let mut az=0.;let mut pairs=0usize;
    for (u,v) in a.iter().zip(z){
        for j in (1..=n).step_by(stride){
            let x=u[ae-j];let y=v[ze-j];aa+=x*x;zz+=y*y;az+=x*y;pairs+=1;
        }
    }
    charge((pairs as u64).saturating_mul(12))?;
    if pairs==0||aa.min(zz)<1e-8*pairs as f64{return Ok((0.,0.))}
    Ok((az/(aa*zz).sqrt(),aa.min(zz)/aa.max(zz)))
}
pub(super) fn select(prior:&[Vec<f64>],next:&[Vec<f64>],rate:usize,prefix:usize,legacy:usize,
    errors:&[(usize,f64)],local_energy:f64,mut charge:impl FnMut(u64)->Result<()>)->Result<Option<Join>>{
    if prior.is_empty()||prior.len()!=next.len()||prefix<4||rate==0||errors.is_empty()||
        prior.iter().any(|v|v.len()<prefix)||next.iter().any(|v|errors.iter().any(|(k,_)|*k>v.len())){return Ok(None)}
    let stride=(rate/8000).max(1);
    let min_lag=(rate/800).max(stride);
    let max_lag=(rate/55).min(prefix/3);
    if max_lag<=min_lag||prefix<3*min_lag{return Ok(None)}
    // Use both channels in their original orientation. No mono cancellation
    // and no pitch class estimation across polyphonic or noisy sources.
    let mut best=(0usize,0f64);
    let span=(rate*25/1000).min(prefix-max_lag);
    for lag in (min_lag..=max_lag).step_by(stride){
        let (corr,ratio)=correlation(prior,prior,prefix,prefix-lag,span,stride,&mut charge)?;
        if ratio>=0.5&&corr>best.1+0.02{best=(lag,corr);}
    }
    if best.0==0||best.1<0.72{return Ok(None)}
    let period=best.0;
    let n=(2*period).max(rate*12/1000).min(prefix).min(errors[0].0);
    if n<period{return Ok(None)}
    let legacy_error=errors.iter().find(|(k,_)|*k==legacy).map(|(_,v)|*v).ok_or("E_INTEGRITY: actual native splice baseline")?;
    let (legacy_corr,_)=correlation(prior,next,prefix,legacy,n,stride,&mut charge)?;
    let mut selected=Join{start:legacy,period,correlation:legacy_corr};
    // Local waveform continuity remains a constraint, not a tradeoff
    // traded away for stronger harmonic correlation. Require a material
    // improvement and comparable overlap energy; otherwise no intervention.
    let tolerance=local_energy*0.10+1e-12;
    for &(k,error) in errors{
        if error>legacy_error+tolerance||k<n{continue;}
        let (corr,ratio)=correlation(prior,next,prefix,k,n,stride,&mut charge)?;
        if ratio>=0.5&&corr>selected.correlation+0.04{selected=Join{start:k,period,correlation:corr};}
    }
    Ok((selected.start!=legacy&&selected.correlation>=0.70).then_some(selected))
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_periodic_tail_can_choose_longer_phase_alignment_but_noise_does_not()->Result<()>{
        let rate=8000;let prefix=320;
        // Generic original nonmusical sinusoidal test signal.
        let wave=|i:usize|libm::sin(2.*std::f64::consts::PI*i as f64/40.);
        let prior=vec![(0..prefix).map(wave).collect::<Vec<_>>()];
        let next=vec![(0..500).map(|i|wave(i+10)).collect::<Vec<_>>()];
        let errors=(310..=330).map(|k|(k,if k==320{0.}else{0.01})).collect::<Vec<_>>();
        let found=select(&prior,&next,rate,prefix,320,&errors,1.,|_|Ok(()))?.unwrap();
        assert_eq!(found.start,310);assert!(found.correlation>0.99);
        let silence=vec![vec![0.;prefix]];
        assert!(select(&silence,&next,rate,prefix,320,&errors,1.,|_|Ok(()))?.is_none());
        Ok(())
    }
}
