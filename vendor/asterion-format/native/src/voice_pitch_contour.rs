//! Short-time voiced trajectory evidence for acquired E06 expression. No
//! notes, melody, performer identity or missing pitch are synthesized here.
//! Each populated coordinate is supported by an actual observed PCM window;
//! insufficient evidence remains masked, never a zero-frequency observation.
use crate::Result;
pub(super) const SLOTS:usize=16;
const MIN_HZ:f64=45.;const MAX_HZ:f64=1200.;

fn estimate(x:&[f64],rate:f64,charge:&dyn Fn(u64)->Result<()>)->Result<Option<(Option<f64>,f64)>>{
    let low=(rate/MAX_HZ).ceil().max(2.)as usize;
    let high=((rate/MIN_HZ).floor()as usize).min(x.len()/2);
    if high<=low+1{return Ok(None)}
    let support=x.len()-high;
    let mean=x.iter().sum::<f64>()/x.len()as f64;
    if x.iter().map(|z|(z-mean).powi(2)).sum::<f64>()<=1e-14*x.len()as f64{return Ok(Some((None,0.)))}
    let mut curve=vec![1.;high+1];let mut sum=0.;
    for lag in 1..=high{
        charge(support as u64*4)?;
        let d=x[..support].iter().zip(&x[lag..lag+support]).map(|(a,z)|(a-z).powi(2)).sum::<f64>();
        sum+=d;curve[lag]=if sum>1e-20{d*lag as f64/sum}else{1.};
    }
    let mut best=1.0f64;
    for lag in low..high{
        best=best.min(curve[lag]);
        if curve[lag]<=0.18&&curve[lag]<=curve[lag-1]&&curve[lag]<curve[lag+1]{
            let(a,m,z)=(curve[lag-1],curve[lag],curve[lag+1]);let denom=a-2.*m+z;
            let delta=if denom>1e-12{(0.5*(a-z)/denom).clamp(-0.5,0.5)}else{0.};
            return Ok(Some((Some(rate/(lag as f64+delta)),(1.-m).clamp(0.,1.))))
        }
    }
    Ok(Some((None,(1.-best).clamp(0.,1.))))
}
/// A measured center is assigned to its normalized temporal bin. If multiple
/// real windows occupy the bin, choose the center closest to the bin center.
/// Do not repeat a single short phone pitch across a fictitious contour.
pub(super) fn project(samples:&[f64],rate:u32,include_pitch:bool,charge:&dyn Fn(u64)->Result<()>)->Result<[Option<f64>;SLOTS*2]>{
    if samples.is_empty()||rate==0||samples.iter().any(|v|!v.is_finite()||v.abs()>1.){return Err("E_EVIDENCE: actual Voice pitch trajectory PCM".into())}
    let factor=(rate as usize/12000).max(1);let rate=rate as f64/factor as f64;
    charge(samples.len()as u64*3)?;
    let reduced=samples.chunks_exact(factor).map(|p|p.iter().sum::<f64>()/factor as f64).collect::<Vec<_>>();
    let size=((rate*0.06).round()as usize).min(reduced.len());
    let mut out=[None;SLOTS*2];if size<4{return Ok(out)}
    let step=(size/2).max(1);let end=reduced.len()-size;let mut at=0;let mut choice=[f64::INFINITY;SLOTS];
    // Bound repeated work to the actual requested coordinate resolution:
    // collect one closest *observed* window per occupied temporal bin.
    let mut windows=[None;SLOTS];
    loop{
        let center=(at as f64+size as f64*0.5)/reduced.len()as f64;
        let k=((center*SLOTS as f64).floor()as usize).min(SLOTS-1);
        let distance=(center-(k as f64+0.5)/SLOTS as f64).abs();
        if distance<choice[k]{choice[k]=distance;windows[k]=Some(at);}
        if at==end{break;}at=(at+step).min(end);charge(8)?;
    }
    for (k,at) in windows.into_iter().enumerate(){if let Some(at)=at{
        let Some((hz,confidence))=estimate(&reduced[at..at+size],rate,charge)? else{continue};
        out[SLOTS+k]=Some(confidence);
        if include_pitch{out[k]=hz.filter(|f|(MIN_HZ..=MAX_HZ).contains(f)).map(|f|((f/MIN_HZ).ln()/(MAX_HZ/MIN_HZ).ln()).clamp(0.,1.));}
    }}
    Ok(out)
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn expressive_pitch_trajectory_reverses_and_missing_evidence_stays_masked()->Result<()>{
    let rate=48000u32;let mut phase=0.;let data=(0..rate/2).map(|i|{let hz=160.+180.*i as f64/(rate/2)as f64;phase+=std::f64::consts::TAU*hz/rate as f64;0.5*phase.sin()}).collect::<Vec<_>>();
    let a=project(&data,rate,true,&|_|Ok(()))?;let reversed=data.iter().copied().rev().collect::<Vec<_>>();let z=project(&reversed,rate,true,&|_|Ok(()))?;
    let first=a[..SLOTS].iter().flatten().next().unwrap();let last=a[..SLOTS].iter().flatten().last().unwrap();assert!(last>first);
    assert!(z[..SLOTS].iter().flatten().last().unwrap()<z[..SLOTS].iter().flatten().next().unwrap());
    let silence=project(&vec![0.;4800],rate,true,&|_|Ok(()))?;assert!(silence[..SLOTS].iter().all(Option::is_none));
    let short=project(&data[..2400],rate,true,&|_|Ok(()))?;assert!(short[..SLOTS].iter().filter(|v|v.is_some()).count()<=1);
    let excluded=project(&data,rate,false,&|_|Ok(()))?;assert!(excluded[..SLOTS].iter().all(Option::is_none));
    assert_eq!(&excluded[SLOTS..],&a[SLOTS..]);Ok(())
 }
}
