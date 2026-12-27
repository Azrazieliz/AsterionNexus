//! Local spectral resonance within each existing broad vocal band. The
//! sub-band sum is exactly the legacy crossover topology when neutral.
//! It stores no source waveform, phone sequence or fundamental trajectory.
use super::{Budget,Result,Value,json,support_at};
pub(super) const POLICY:&str="asterion.knowledge-vocal-fine-resonance/1";
pub(super) type Fine=[Option<f64>;12];
const CUTOFF:[f64;11]=[50.,100.,200.,350.,600.,900.,1300.,2100.,3000.,4200.,6000.];
pub(super) fn filter(rate:u32)->impl FnMut(f64)->[f64;12]{
    let response=CUTOFF.map(|hz|1.-libm::exp(-std::f64::consts::TAU*hz/rate as f64));
    let mut y=[0.;11];
    move|x|{
        for i in 0..11{y[i]+=response[i]*(x-y[i]);}
        std::array::from_fn(|i|if i==0{y[0]}else if i==11{x-y[10]}else{y[i]-y[i-1]})
    }
}
pub(super) fn observe(frames:usize,rate:u32,support:&[f64],mut sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Option<Fine>>{
    let work=(frames as u64).checked_mul(160).ok_or("E_LIMIT: vocal resonance work")?;
    if support.is_empty()||work>b.limits.work.saturating_sub(b.work){return Ok(None)}
    b.charge(work,0)?;
    let mut response=filter(rate);let mut energy=[0.;12];let mut voiced=0.;
    for i in 0..frames{
        if i%4096==0{b.check()?}
        let v=response(sample(i)?);let w=support_at(support,i,rate);
        if w>0.5{voiced+=w;for k in 0..12{energy[k]+=w*v[k]*v[k];}}
    }
    if voiced<rate as f64*0.03{return Ok(None)}
    let total=energy.iter().sum::<f64>();if total<1e-10||!total.is_finite(){return Ok(None)}
    let mut fine=[None;12];
    for g in 0..4{
        // The final band includes >6 kHz; a rate below 16 kHz cannot
        // independently support the full three-way distribution.
        if g==3&&rate<16_000{continue}
        let group=energy[g*3..g*3+3].iter().sum::<f64>();
        if group<total*1e-5{continue}
        for i in g*3..g*3+3{
            if energy[i]>group*1e-5{fine[i]=Some(0.5*libm::log(energy[i]/group));}
        }
    }
    Ok(fine.iter().any(Option::is_some).then_some(fine))
}
pub(super) fn fit(rows:&[Fine],model:&mut Value){
    if rows.len()<2{return}
    let mut targets=[None;12];
    for k in 0..12{
        let Some(mut samples)=rows.iter().map(|v|v[k]).collect::<Option<Vec<_>>>()else{continue};
        if samples.iter().any(|v|!v.is_finite()){continue}
        samples.sort_by(f64::total_cmp);
        if samples[samples.len()-1]-samples[0]<=std::f64::consts::LN_2{
            targets[k]=Some(0.5*(samples[samples.len()/2]+samples[(samples.len()-1)/2]));
        }
    }
    // At least two coordinates inside a broad region are needed for a
    // relative fine-resonance law rather than broad loudness correction.
    for group in targets.chunks_exact_mut(3){if group.iter().filter(|v|v.is_some()).count()<2{group.fill(None);}}
    if targets.iter().any(Option::is_some){
        model["fineResonancePolicy"]=json!(POLICY);
        model["fineResonanceTarget"]=json!(targets);
    }
}
pub(super) fn gains(model:&Value,observed:Fine,strength:f64)->Result<[f64;12]>{
    let target=model["fineResonanceTarget"].as_array().filter(|v|v.len()==12).ok_or("E_SHAPE: exact fine vocal resonance targets")?;
    let mut out=[1.;12];
    for g in 0..4{
        let mut delta=[None;3];
        for i in 0..3{
            let k=g*3+i;
            if target[k].is_null(){continue}
            let expected=target[k].as_f64().filter(|v|v.is_finite()&&*v<=0.&&*v>= -10.).ok_or("E_NUMERIC: fine resonance target")?;
            if let Some(actual)=observed[k]{delta[i]=Some(expected-actual);}
        }
        let n=delta.iter().filter(|v|v.is_some()).count();if n<2{continue}
        let mean=delta.iter().flatten().sum::<f64>()/n as f64;
        for i in 0..3{if let Some(v)=delta[i]{out[g*3+i]=libm::exp(strength*(v-mean).clamp(-0.5,0.5));}}
    }
    Ok(out)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn neutral_fine_bands_reconstruct_each_broad_crossover(){
        let mut fine=filter(24000);let mut coarse=super::super::split(24000);
        for i in 0..2000{
            let x=libm::sin(i as f64*0.1)+0.2*libm::sin(i as f64*0.6);
            let a=fine(x);let z=coarse(x);
            for k in 0..4{assert!((a[k*3..k*3+3].iter().sum::<f64>()-z[k]).abs()<1e-14);}
        }
    }
}
