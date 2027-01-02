//! Independent reconstructed-signal measurement for a private acquired
//! Sound candidate. No original audio is returned or retained here.
use crate::Result;
use serde_json::{json,Value};

/// The comparison uses the same quantity of scalar observations as the
/// signed latent representation, not a potentially trivial silence baseline
/// alone. The simple baseline is block means on actual samples per channel.
/// Padding and unknown channel support remain excluded from both measures.
pub(super) fn measure(source:&[f32],output:&[f32],mask:&[f32],channels:usize,frames:usize,latent_values:usize,
    charge:&mut dyn FnMut(u64)->Result<()>)->Result<Value>{
    let total=channels.checked_mul(frames).ok_or("E_LIMIT: heldout Sound extent")?;
    if channels==0||frames==0||latent_values<channels||source.len()!=total||output.len()!=total||mask.len()!=total{
        return Err("E_SHAPE: heldout Sound measurement dimensions".into());
    }
    let segments=frames.min(latent_values/channels);
    let(mut count,mut square,mut energy,mut absolute,mut zero_absolute,mut dot,mut output_energy,mut baseline_square,mut baseline_absolute)=(0u64,0f64,0f64,0f64,0f64,0f64,0f64,0f64,0f64);
    for ch in 0..channels{for part in 0..segments{
        let a=ch*frames+((part as u128*frames as u128/segments as u128)as usize);
        let z=ch*frames+(((part as u128+1)*frames as u128/segments as u128)as usize);
        let(mut sum,mut observed)=(0f64,0usize);
        charge((z-a)as u64*24)?;
        for i in a..z{
            if !matches!(mask[i],0.|1.)||!source[i].is_finite()||!(-1.0..=1.0).contains(&source[i])||!output[i].is_finite(){return Err("E_RANGE: invalid Sound measurement values".into());}
            if mask[i]==1.{sum+=source[i]as f64;observed+=1;}
        }
        if observed==0{continue;}
        let average=sum/observed as f64;
        for i in a..z{if mask[i]==1.{
            let x=source[i]as f64;let y=output[i]as f64;let d=x-y;let base=x-average;
            count+=1;square+=d*d;energy+=x*x;absolute+=d.abs();zero_absolute+=x.abs();dot+=x*y;output_energy+=y*y;
            baseline_square+=base*base;baseline_absolute+=base.abs();
        }}
    }}
    if count==0||energy<=1e-12{return Err("E_EVIDENCE: heldout Sound window has no observed signal energy".into());}
    let correlation=if output_energy>1e-12{dot/(energy*output_energy).sqrt()}else{0.};
    let divisor=count as f64;
    let beats_silence=square<energy&&absolute<zero_absolute&&correlation>0.;
    let beats_block=baseline_square>0.&&square<baseline_square&&absolute<baseline_absolute&&correlation>0.;
    Ok(json!({"validSamples":count,"meanSquareError":square/divisor,"zeroMeanSquareError":energy/divisor,
        "meanAbsoluteError":absolute/divisor,"zeroMeanAbsoluteError":zero_absolute/divisor,"normalizedDot":correlation,
        "latentScalarValues":latent_values,"simpleCodecScalarValues":segments*channels,"simpleCodecMeanSquareError":baseline_square/divisor,
        "simpleCodecMeanAbsoluteError":baseline_absolute/divisor,"beatsSilence":beats_silence,"beatsEqualScalarBlockMeans":beats_block,
        "numericalContinuationEligible":beats_silence&&beats_block}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn equal_resource_baseline_and_masks_are_independent_of_candidate(){
        let source=[-0.8,-0.4,0.2,0.6,0.6,0.2,-0.4,-0.8];let valid=[1.;8];let damaged=source.map(|x|-x);
        let exact=measure(&source,&source,&valid,1,8,2,&mut |_|Ok(())).unwrap();assert_eq!(exact["numericalContinuationEligible"],true);
        let silence=measure(&source,&[0.;8],&valid,1,8,2,&mut |_|Ok(())).unwrap();assert_eq!(silence["beatsSilence"],false);
        let damaged=measure(&source,&damaged,&valid,1,8,2,&mut |_|Ok(())).unwrap();assert_eq!(damaged["numericalContinuationEligible"],false);
        assert_eq!(damaged["simpleCodecMeanSquareError"],exact["simpleCodecMeanSquareError"]);
        let muted=[0.,1.,1.,1.,1.,1.,1.,1.];let mut a=source;let mut z=source;a[0]=1.;z[0]=-1.;
        let first=measure(&a,&source,&muted,1,8,2,&mut |_|Ok(())).unwrap();let second=measure(&z,&source,&muted,1,8,2,&mut |_|Ok(())).unwrap();assert_eq!(first,second);
        assert!(measure(&source,&source,&valid,1,8,8,&mut |_|Ok(())).unwrap()["numericalContinuationEligible"]==false);
        assert!(measure(&source,&source,&[0.;8],1,8,2,&mut |_|Ok(())).is_err());
    }
}
