//! Noninvertible harmonic-spectrum language for E05. Observations describe
//! broad concentration and temporal change of pitch-class energy, never a
//! note, chord, motif, key, transcription or order of pitch classes. Temporary
//! spectral cells are discarded; only aggregate generic labels are returned.
use crate::{Result,neutral_view::AcousticSpectrum};
pub(crate) const POLICY:&str="asterion.sound-observed-harmonic-language/1";
pub(crate) const GOAL_POLICY:&str="asterion.sound-acquired-harmonic-goal/1";
pub(crate) const FOCUS:&[&str]=&["focused pitch-class energy","distributed pitch-class energy"];
pub(crate) const CHANGE:&[&str]=&["stable pitch-class energy","changing pitch-class energy"];

pub(crate) fn workspace(rate:usize)->Result<u64>{
    let size=(rate/8).max(2).checked_next_power_of_two().ok_or("E_LIMIT: harmonic observation clock")?;
    AcousticSpectrum::workspace_bytes(size)?.checked_add((size as u64).saturating_mul(8)).ok_or_else(||"E_LIMIT: harmonic observation workspace".into())
}
pub(crate) fn work_bound(rate:usize,frames:usize,channels:usize)->Result<u64>{
    let n=(rate/8).max(2).checked_next_power_of_two().ok_or("E_LIMIT: harmonic observation clock")?;
    let per=(n as u64).saturating_mul(64+12*u64::from(n.ilog2()));
    // Planning once per observed span plus the actual whole windows.
    Ok(per.saturating_mul(1+(frames/n).saturating_mul(channels)as u64))
}
pub(crate) fn spectrum(power:&[f64],rate:usize,size:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<[f64;12]>>{
    // Restricted analysis range reflects pitch resolution and actual
    // audible spectral evidence. No note or pitch center is extracted.
    let first=((80usize as u128*size as u128).div_ceil(rate as u128)as usize).max(2);
    let end=((3500usize as u128*size as u128/rate as u128)as usize).min(power.len().saturating_sub(2));
    if end<=first{return Ok(None)}
    let total=power[first-1..=end+1].iter().sum::<f64>();
    if total<=1e-20{return Ok(None)}
    let mut bins=[0.;12];let mut selected=0.;
    for k in first..=end{
        charge(24)?;
        let (a,p,z)=(power[k-1],power[k],power[k+1]);
        if p<a||p<=z||p<total*0.015{continue}
        // Local, bandlimited interpolation: a small FFT-bin shift must
        // not abruptly change the aggregate chromatic evidence.
        let (la,lp,lz)=(libm::log(a.max(1e-30)),libm::log(p.max(1e-30)),libm::log(z.max(1e-30)));
        let denom=la-2.*lp+lz;let delta=if denom< -1e-10{(0.5*(la-lz)/denom).clamp(-0.5,0.5)}else{0.};
        let hz=(k as f64+delta)*rate as f64/size as f64;
        let class=(12.*libm::log2(hz/440.)).rem_euclid(12.);
        let floor=class.floor();let i=(floor as usize)%12;let fraction=class-floor;
        let weight=libm::sqrt(p);
        bins[i]+=weight*(1.-fraction);bins[(i+1)%12]+=weight*fraction;
        selected+=a+p+z;
    }
    // Weak/broad spectral peaks do not establish harmonic support. Noise
    // (even if loud) is not assigned a fictional tonal category.
    if selected<total*0.25{return Ok(None)}
    let mass=bins.iter().sum::<f64>();
    if mass<=0.{return Ok(None)}
    for x in &mut bins{*x/=mass;}
    Ok(Some(bins))
}
pub(crate) fn clauses(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,memory:u64,
    charge:&dyn Fn(u64)->Result<()>)->Result<Vec<&'static str>>{
    combined(raw,valid,channels,extent,start,end,rate,memory,false,charge).map(|v|v.0)
}
/// New edition shares the same actual transform with harmonic evidence.
pub(crate) fn combined(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,memory:u64,timbre:bool,
    charge:&dyn Fn(u64)->Result<()>)->Result<(Vec<&'static str>,Vec<&'static str>)>{
    if !(1..=2).contains(&channels)||rate==0||start>=end||end>extent||extent.checked_mul(channels).is_none_or(|n|n>raw.len()||n>valid.len()){
        return Err("E_CLOCK: observed harmonic distribution extent".into());
    }
    let size=(rate/8).max(2).checked_next_power_of_two().ok_or("E_LIMIT: harmonic FFT extent")?;
    if end-start<size||workspace(rate)?>memory{return Ok((vec![],vec![]))}
    let mut plan=AcousticSpectrum::new(size,charge)?;
    let mut timbral=crate::owned_sound_corpus::timbre_language::Accumulator::default();
    let mut focus=0.;let mut changes=0.;let mut observed=0usize;let mut pairs=0usize;let mut prior:Option<[f64;12]>=None;
    let mut possible=0usize;
    for at in (start..=end-size).step_by(size){
        let mut aggregate=[0.;12];let mut contributing=0usize;
        for ch in 0..channels{
            let range=ch*extent+at..ch*extent+at+size;
            let source=&raw[range.clone()];let mask=&valid[range];
            charge(size as u64*4)?;
            if source.iter().zip(mask).any(|(x,m)|*m!=1.||!x.is_finite()||x.abs()>1.){return Err("E_EVIDENCE: actual harmonic language support".into())}
            let values=source.iter().map(|x|*x as f64).collect::<Vec<_>>();
            let power=plan.powers(&values,u32::try_from(rate)?,charge)?;
            if timbre{timbral.push(&power,rate,size,charge)?;}
            if let Some(hist)=spectrum(&power,rate,size,charge)?{
                for(i,x)in hist.iter().enumerate(){aggregate[i]+=x;}
                contributing+=1;
            }
        }
        possible+=1;
        if contributing==0{prior=None;continue}
        for v in &mut aggregate{*v/=contributing as f64;}
        let entropy=aggregate.iter().filter(|x|**x>0.).map(|x|-x*libm::log2(*x)).sum::<f64>()/libm::log2(12.);
        focus+=1.-entropy;observed+=1;
        if let Some(old)=prior{changes+=aggregate.iter().zip(old).map(|(a,z)|(a-z).abs()).sum::<f64>()*0.5;pairs+=1;}
        prior=Some(aggregate);
    }
    if observed==0||observed*2<possible{return Ok((vec![],timbral.clauses()))}
    let mut result=Vec::new();let concentration=focus/observed as f64;
    if concentration>0.45{result.push(FOCUS[0]);}else if concentration<0.25{result.push(FOCUS[1]);}
    if pairs>0{let movement=changes/pairs as f64;
        if movement>0.40{result.push(CHANGE[1]);}else if movement<0.18{result.push(CHANGE[0]);}
    }
    Ok((result,timbral.clauses()))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn source_harmonic_categories_measure_generic_stationary_and_changing_wave_without_notes()->Result<()>{
    let rate=8192;let size=1024;let count=size*6;
    let make=|changing:bool|{(0..count).map(|i|{
        let hz=if changing&&i/size%2==1{320.}else{180.};
        (0.45*libm::sin(std::f64::consts::TAU*hz*i as f64/rate as f64))as f32
    }).collect::<Vec<_>>()};
    let a=make(false);let z=make(true);let valid=vec![1.;count];
    assert_eq!(clauses(&a,&valid,1,count,0,count,rate,1<<20,&|_|Ok(()))?,vec![FOCUS[0],CHANGE[0]]);
    assert_eq!(clauses(&z,&valid,1,count,0,count,rate,1<<20,&|_|Ok(()))?,vec![FOCUS[0],CHANGE[1]]);
    let mut rng=1u32;let noise=(0..count).map(|_|{rng=rng.wrapping_mul(1664525).wrapping_add(1013904223);(rng as f64/u32::MAX as f64-0.5)as f32}).collect::<Vec<_>>();
    assert!(clauses(&noise,&valid,1,count,0,count,rate,1<<20,&|_|Ok(()))?.is_empty());
    assert!(clauses(&z,&valid,1,count,0,count,rate,10,&|_|Ok(()))?.is_empty());Ok(())
 }
}
