//! Independently measured intra-phone temporal dynamics. The first eight
//! acoustic features retain their existing contract. Extra coordinates are
//! progressively obtained from the same exact observation, never from proxy
//! labels or a copied waveform. Unresolvable coordinates stay masked.
use crate::Result;
#[path="voice_pitch_contour.rs"]mod pitch;
#[path="voice_spectral_envelope.rs"]mod spectrum;
pub(crate) const PITCH_POLICY:&str="asterion.voice-observed-pitch-contour/1";
pub(crate) const RELATIVE_PITCH_POLICY:&str="asterion.voice-observed-relative-pitch-contour/1";
pub(crate) fn pitch_policy(value:&str)->bool{matches!(value,PITCH_POLICY|RELATIVE_PITCH_POLICY)}
pub(crate) const SPECTRAL_POLICY:&str="asterion.voice-observed-spectral-envelope/1";
pub(crate) const PITCH_START:usize=64;
pub(crate) const PERIODICITY_START:usize=PITCH_START+pitch::SLOTS;
pub(crate) const PITCH_END:usize=PERIODICITY_START+pitch::SLOTS;
pub(crate) const SPECTRAL_START:usize=PITCH_END;
pub(crate) const SPECTRAL_END:usize=SPECTRAL_START+spectrum::PARTS*spectrum::BANDS;
pub(crate) fn spectral_envelope(features:&mut [Option<f64>],samples:&[f64],width:usize,rate:u32,workspace:u64,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    if width<SPECTRAL_END||features.len()!=width-8{return Err("E_MODEL: acquired Voice spectral envelope width".into())}
    features[SPECTRAL_START-8..SPECTRAL_END-8].copy_from_slice(&spectrum::project(samples,rate,workspace,charge)?);Ok(())
}
/// Explicit new source edition preserves all prior coordinate meanings
/// outside the dedicated pitch/periodicity bank. Widening old signed
/// sources never reinterprets their dyadic envelope values.
pub(crate) fn project_pitch(samples:&[f64],width:usize,rate:u32,voiced:bool,charge:&dyn Fn(u64)->Result<()>)->Result<Vec<Option<f64>>>{
    if width<PITCH_END{return Err("E_MODEL: acquired Voice pitch bank width".into())}
    let mut result=project(samples,width,charge)?;
    let observed=pitch::project(samples,rate,voiced,charge)?;
    result[PITCH_START-8..PITCH_END-8].copy_from_slice(&observed);
    Ok(result)
}

/// Relative expression is independent of the selected pitch center. Use only a
/// genuinely resolved center selected from actual time-resolved windows; a
/// single supported sample cannot establish a trajectory. Nonlinear bounded
/// encoding keeps subtle semitone-scale deviations visible without a fixed
/// pitch-excursion cutoff. The learned scalar Hz head owns the center.
pub(crate) fn project_relative_pitch(samples:&[f64],width:usize,rate:u32,voiced:bool,charge:&dyn Fn(u64)->Result<()>)->Result<(Vec<Option<f64>>,Option<f64>,Option<f64>)>{
    let mut features=project_pitch(samples,width,rate,voiced,charge)?;
    let a=PITCH_START-8;let z=PERIODICITY_START-8;
    let mut points=features[a..z].iter().flatten().copied().collect::<Vec<_>>();
    let observed=features[z..PITCH_END-8].iter().flatten().count();
    if points.len()<2||points.len()*2<observed{
        features[a..z].fill(None);return Ok((features,None,None));
    }
    points.sort_by(f64::total_cmp);
    // Pick an actual observed center, never interpolate a fabricated pitch.
    let center=points[(points.len()-1)/2];
    let log_range=(1200.0f64/45.).ln();
    let center_hz=45.*libm::exp(center*log_range);
    let semitones=12.*log_range/std::f64::consts::LN_2;
    let encode=|delta:f64|libm::atan(delta*semitones)/std::f64::consts::PI+0.5;
    for value in features[a..z].iter_mut().flatten(){*value=encode(*value-center);}
    let span=encode(points.last().unwrap()-points[0]);
    Ok((features,Some(center_hz),Some((span-0.5)*2.)))
}

pub(crate) fn project(samples:&[f64],width:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Vec<Option<f64>>>{
    let extra=width.saturating_sub(8);
    if extra==0{return Ok(Vec::new());}
    if samples.is_empty()||samples.iter().any(|v|!v.is_finite()||v.abs()>1.){
        return Err("E_EVIDENCE: actual Voice prosody interval".into());
    }
    let n=samples.len();
    let mut prefix=Vec::with_capacity(n+1);prefix.push(0.);
    let(mut energy,mut moment)=(0f64,0f64);
    for(i,&sample)in samples.iter().enumerate(){
        charge(8)?;
        let p=sample*sample;energy+=p;moment+=p*(i as f64+0.5);
        prefix.push(energy);
    }
    let rms=|a:usize,z:usize|if z>a{Some(((prefix[z]-prefix[a]).max(0.)/(z-a) as f64).sqrt().clamp(0.,1.))}else{None};
    let boundary=|i:usize,parts:usize|(n as u128*i as u128/parts as u128) as usize;
    let quarters=(0..4).map(|i|rms(boundary(i,4),boundary(i+1,4))).collect::<Vec<_>>();
    let mut out=vec![None;extra];let mut k=0;
    let push=|v:Option<f64>,out:&mut[Option<f64>],k:&mut usize|{
        if *k<out.len(){out[*k]=v;*k+=1;}
    };
    // 8..11: four ordered absolute envelope measurements.
    for q in &quarters{push(*q,&mut out,&mut k);}
    // 12: normalized temporal energy centroid. Silence has no centroid.
    push(if energy>1e-20{Some((moment/(energy*n as f64)).clamp(0.,1.))}else{None},&mut out,&mut k);
    // 13..15: movement magnitude, strongest actual attack/release location.
    let transitions=quarters.windows(2).enumerate().filter_map(|(i,v)|v[0].zip(v[1]).map(|(a,z)|(i+1,z-a))).collect::<Vec<_>>();
    push(if transitions.is_empty(){None}else{Some(transitions.iter().map(|(_,d)|d.abs()).sum::<f64>()/transitions.len()as f64)},&mut out,&mut k);
    push(transitions.iter().filter(|(_,d)|*d>1e-12).max_by(|a,z|a.1.total_cmp(&z.1)).map(|(i,_)|*i as f64/4.),&mut out,&mut k);
    push(transitions.iter().filter(|(_,d)|*d< -1e-12).min_by(|a,z|a.1.total_cmp(&z.1)).map(|(i,_)|*i as f64/4.),&mut out,&mut k);
    // 16+: ordered dyadic envelope coefficients. Coordinates are prefix
    // stable under architecture growth; each additional scale resolves the
    // same interval at higher resolution. Never invent sub-sample evidence.
    let mut parts=2usize;
    while k<out.len()&&parts<=n{
        charge(parts.min(out.len()-k)as u64*8)?;
        for i in 0..parts{
            if k>=out.len(){break;}
            push(rms(boundary(i,parts),boundary(i+1,parts)),&mut out,&mut k);
        }
        let Some(next)=parts.checked_mul(2)else{break;};parts=next;
    }
    Ok(out)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn spectral_upgrade_preserves_relative_pitch_and_preceding_acoustic_bank()->Result<()>{
        let source=(0..9600).map(|i|0.4*libm::sin(std::f64::consts::TAU*700.*i as f64/48000.)).collect::<Vec<_>>();
        let (old,_,_)=project_relative_pitch(&source,144,48000,true,&|_|Ok(()))?;
        let mut current=old.clone();spectral_envelope(&mut current,&source,144,48000,1<<20,&|_|Ok(()))?;
        assert_eq!(&old[..SPECTRAL_START-8],&current[..SPECTRAL_START-8]);assert_eq!(&old[SPECTRAL_END-8..],&current[SPECTRAL_END-8..]);
        assert!(current[SPECTRAL_START-8..SPECTRAL_END-8].iter().all(Option::is_some));
        assert!(spectral_envelope(&mut current,&source,144,48000,16,&|_|Ok(())).is_err());Ok(())
    }
    #[test]fn relative_pitch_retains_expression_across_independent_transposition()->Result<()>{
        let source=|base:f64|{let mut phase=0.;(0..24000).map(|i|{let t=i as f64/48000.;
            phase+=std::f64::consts::TAU*base*libm::exp(0.055*(std::f64::consts::TAU*4.*t).sin())/48000.;0.45*phase.sin()}).collect::<Vec<_>>()};
        let a=project_relative_pitch(&source(180.),128,48000,true,&|_|Ok(()))?;
        let z=project_relative_pitch(&source(270.),128,48000,true,&|_|Ok(()))?;
        assert!((z.1.unwrap()/a.1.unwrap()-1.5).abs()<0.03);
        let pairs=a.0[PITCH_START-8..PERIODICITY_START-8].iter().zip(&z.0[PITCH_START-8..PERIODICITY_START-8]).filter_map(|(a,z)|a.zip(*z)).collect::<Vec<_>>();
        assert!(pairs.len()>6&&pairs.iter().map(|(a,z)|(a-z).abs()).sum::<f64>()/(pairs.len() as f64)<0.08);
        assert!(a.2.unwrap()>0.0&&z.2.unwrap()>0.0);
        let short=project_relative_pitch(&source(180.)[..2400],128,48000,true,&|_|Ok(()))?;
        assert!(short.1.is_none()&&short.2.is_none());assert!(short.0[PITCH_START-8..PERIODICITY_START-8].iter().all(Option::is_none));Ok(())
    }
    #[test]fn versioned_pitch_bank_does_not_reinterpret_existing_envelope_coordinates()->Result<()>{
        let source=(0..4800).map(|i|0.4*(std::f64::consts::TAU*200.*i as f64/48000.).sin()).collect::<Vec<_>>();
        let old=project(&source,128,&|_|Ok(()))?;let current=project_pitch(&source,128,48000,true,&|_|Ok(()))?;
        assert_eq!(&old[..PITCH_START-8],&current[..PITCH_START-8]);assert_eq!(&old[PITCH_END-8..],&current[PITCH_END-8..]);
        assert!(current[PITCH_START-8..PERIODICITY_START-8].iter().any(Option::is_some));Ok(())
    }
    #[test]fn expressive_centroid_and_attack_reverse_while_existing_coordinates_survive_growth()->Result<()>{
        let charge=|_|Ok(());
        let forward=(0..64).map(|i|if i<32{0.1}else{0.8}).collect::<Vec<_>>();
        let reverse=forward.iter().copied().rev().collect::<Vec<_>>();
        let a=project(&forward,16,&charge)?;let z=project(&reverse,16,&charge)?;
        assert!(a[4].unwrap()>z[4].unwrap());assert_eq!(a[6],Some(0.5));assert_eq!(z[7],Some(0.5));
        assert_ne!(a,z);
        let expanded=project(&forward,70,&charge)?;
        assert_eq!(&expanded[..8],a.as_slice());
        let tiny=project(&[0.1,0.2],64,&charge)?;
        assert!(tiny.iter().any(Option::is_none));assert!(tiny[10..].iter().all(Option::is_none));
        Ok(())
    }
}
