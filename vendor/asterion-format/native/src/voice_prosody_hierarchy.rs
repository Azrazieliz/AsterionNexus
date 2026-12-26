//! Independently measured intra-phone temporal dynamics. The first eight
//! acoustic features retain their existing contract. Extra coordinates are
//! progressively obtained from the same exact observation, never from proxy
//! labels or a copied waveform. Unresolvable coordinates stay masked.
use crate::Result;
#[path="voice_pitch_contour.rs"]mod pitch;
pub(crate) const PITCH_POLICY:&str="asterion.voice-observed-pitch-contour/1";
pub(crate) const PITCH_START:usize=64;
pub(crate) const PERIODICITY_START:usize=PITCH_START+pitch::SLOTS;
pub(crate) const PITCH_END:usize=PERIODICITY_START+pitch::SLOTS;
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
