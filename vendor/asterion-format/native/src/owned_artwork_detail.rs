//! Source-derived local information acquisition, independent of generator
//! topology and evaluated only on actual same-original native observations.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
pub(super) const LOCAL_DETAIL:&str="observed-texture-residual-priority/1";

/// Actual information lost at the same-original degradation scale and
/// nearby multiscale visible color/alpha structure. Every observed pixel
/// retains positive support; unknown padding and fully hidden color retain
/// zero support. These are source-derived objective weights, not claimed
/// semantic anatomy/material labels and not a learned quality verdict.
pub(super) fn local_detail_weights(media:&Tensor,mask:&[f32],texture_residual:&Tensor,texture_valid:&Tensor,b:&mut Budget<'_>)->Result<(Vec<f32>,Value)>{
    let(c,h,w)=match media.shape.as_slice(){[1,c,h,w] if matches!(c,3|4)&&*h>=2&&*w>=2=>(*c,*h,*w),_=>return Err("E_SHAPE: actual Artwork detail raster".into())};let area=h*w;let n=media.values.len();
    if texture_residual.shape!=media.shape||texture_valid.shape!=media.shape||mask.len()!=n||
        texture_valid.values!=mask||texture_residual.values.iter().zip(mask).any(|(v,m)|!v.is_finite()||v.abs()>2.||(*m==0.&&*v!=0.)){
        return Err("E_EVIDENCE: exact same-original texture residual and observed support required for local detail weights".into());
    }
    let required=(area as u64).checked_mul(12).and_then(|v|v.checked_add(n as u64*4)).ok_or("E_LIMIT: local Artwork information workspace")?;
    if required>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: local Artwork information workspace".into());}
    b.charge((n as u64).checked_mul(96).ok_or("E_LIMIT: observed local Artwork detail work")?,0)?;
    let alpha=|at:usize|if c==4{(media.values[3*area+at]+1.)*0.5}else{1.};
    let observed=|at:usize|mask[(c-1)*area+at]>0.;
    let difference=|a:usize,z:usize|->f32{
        let visibility=alpha(a).min(alpha(z));let mut contrast=0.0f32;
        for k in 0..c{let i=k*area+a;let j=k*area+z;
            if mask[i]>0.&&mask[j]>0.{contrast=contrast.max((media.values[i]-media.values[j]).abs()*if k==3{1.}else{visibility});}
        }contrast
    };
    let neighbour=|at:usize,x:usize,y:usize,step:usize|[if x>=step{Some(at-step)}else{None},if step<w-x{Some(at+step)}else{None},
        if y>=step{Some(at-step*w)}else{None},if step<h-y{Some(at+step*w)}else{None}];
    let mut information=vec![0.0f32;area];
    for y in 0..h{b.check()?;for x in 0..w{
        let at=y*w+x;if !observed(at){continue;}
        let a=alpha(at);let mut lost=0.0f32;
        for k in 0..c{let index=k*area+at;
            if mask[index]>0.{lost=lost.max(texture_residual.values[index].abs()*if k==3{1.}else{a});}
        }
        // Both actual scales remain in the native original coordinate system.
        // Fine contours/texture and wider light/material transitions share
        // the acquisition objective, instead of selecting only strong edges.
        let near=neighbour(at,x,y,1).into_iter().flatten().map(|z|difference(at,z)).fold(0.0f32,f32::max);
        let wider=neighbour(at,x,y,2).into_iter().flatten().map(|z|difference(at,z)).fold(0.0f32,f32::max);
        information[at]=0.5*lost+0.25*near+0.25*wider;
    }}
    let mut focused=vec![0.0f32;area];let mut sum=0.0f64;let mut observed_pixels=0u64;let mut peak=0.0f32;
    for y in 0..h{b.check()?;for x in 0..w{
        let at=y*w+x;if !observed(at){continue;}
        // Support a local structure over isolated single-pixel noise without
        // identifying any color or edge as a particular physical material.
        let mut neighbours=0u32;let mut regional=0.0f32;
        for z in neighbour(at,x,y,1).into_iter().flatten().filter(|z|observed(*z)){regional+=information[z];neighbours+=1;}
        let value=if neighbours==0{information[at]}else{0.5*information[at]+0.5*regional/neighbours as f32};
        focused[at]=value;sum+=f64::from(value);observed_pixels+=1;peak=peak.max(value);
    }}
    let mean=if observed_pixels==0{0.}else{sum/observed_pixels as f64};
    let mut weights=mask.to_vec();let mut weight_sum=0.0f64;let mut support=0u64;let mut lo=1.0f32;let mut hi=0.0f32;
    for y in 0..h{b.check()?;for x in 0..w{
        let at=y*w+x;if !observed(at){continue;}
        // Positive baseline guarantees every actually observed code learns.
        // Per-source mean scaling also preserves subtle, low-contrast detail.
        let v=f64::from(focused[at]);let weight=if mean>0.{(0.5+0.5*v/(v+mean))as f32}else{1.};
        for k in 0..c{let index=k*area+at;if mask[index]>0.{weights[index]=weight;support+=1;weight_sum+=f64::from(weight);lo=lo.min(weight);hi=hi.max(weight);}}
    }}
    Ok((weights,json!({"schema":"asterion.observed-local-artwork-detail/1","policy":LOCAL_DETAIL,
        "observedPixels":observed_pixels,"observedChannels":support,"meanInformation":mean,"peakInformation":peak,
        "minimumPositiveWeight":if support>0{json!(lo)}else{Value::Null},"maximumWeight":hi,
        "weightSum":weight_sum,"allObservedCodesRetained":true,"sourceDerived":true,"claimsCanonicalTruth":false})))
}
#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn original_fine_structure_gets_priority_without_losing_visible_support()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let(c,h,w)=(4,9,13);let area=h*w;let mut image=vec![0.0;4*area];
        let mut residual=vec![0.0;4*area];let mut mask=vec![1.0;4*area];
        for y in 0..h{for x in 0..w{
            let at=y*w+x;image[3*area+at]=1.;
            // Low-luminance chromatic fine structures, whose actual detail
            // is missing in the degraded source image. Blank regions remain
            // actual data rather than disappearing from the loss.
            if (5..8).contains(&x)&&y>=2&&y<=6{
                let sign=if (x+y)%2==0{1.}else{-1.};
                image[at]=0.22*sign;image[area+at]=-0.06*sign;image[2*area+at]=0.11*sign;residual[at]=0.18*sign;
            }
            // Transparent hidden RGB remains zero support, not high detail.
            if x==0{image[3*area+at]=-1.;image[at]=1.;for k in 0..3{mask[k*area+at]=0.;}}
            // Actual absent padding on the right, independently of RGB.
            if x==w-1{for k in 0..4{mask[k*area+at]=0.;}}
        }}
        let shape=vec![1,c,h,w];let input=Tensor::new(shape.clone(),image)?;
        let texture_residual=Tensor::new(shape.clone(),residual)?;let validity=Tensor::new(shape,mask.clone())?;
        let (weights,proof)=local_detail_weights(&input,&mask,&texture_residual,&validity,&mut b)?;
        assert_eq!(proof["allObservedCodesRetained"],true);assert_eq!(proof["claimsCanonicalTruth"],false);
        assert!(weights[4*w+6]>weights[4*w+10]);
        assert!(weights.iter().zip(&mask).all(|(v,m)|if *m==0.{*v==0.}else{*v>=0.5&&*v<=1.}));
        assert_eq!(proof["observedChannels"].as_u64(),Some(mask.iter().filter(|v|**v>0.).count()as u64));
        let mut false_support=validity.clone();false_support.values[0]=1.;
        assert!(local_detail_weights(&input,&mask,&texture_residual,&false_support,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn equal_original_codes_keep_equal_observed_support()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,3,7,9];let n=3*7*9;
        let input=Tensor::new(shape.clone(),vec![0.1;n])?;let residual=Tensor::new(shape.clone(),vec![0.;n])?;
        let mask=vec![1.;n];let support=Tensor::new(shape,mask.clone())?;
        let (weighted,proof)=local_detail_weights(&input,&mask,&residual,&support,&mut b)?;
        assert_eq!(weighted,mask);assert_eq!(proof["meanInformation"],json!(0.0));Ok(())
    }
}
