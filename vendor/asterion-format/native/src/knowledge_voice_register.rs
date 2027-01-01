//! Source-disjoint relative register resonance. No melody, note sequence,
//! absolute pitch path or source waveform is retained; the new performance
//! supplies its own periodic pitch and effort context.
use super::{Budget,Result,Value,json,resonance};
pub(super) const POLICY:&str="asterion.knowledge-vocal-register-resonance/1";
#[derive(Clone,Copy)]
pub(crate) struct Observation{offset:[Option<f64>;12]}
#[derive(Clone,Copy)]
struct Hop{pitch:Option<f64>,power:f64,energy:[f64;12],weight:f64}
pub(super) fn observe(frames:usize,rate:u32,support:&[f64],register:&[Option<f64>],
    mut sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Option<(Observation,Vec<f64>)>>{
    let hop=(rate as usize/100).max(1);let count=frames.div_ceil(hop);
    if support.len()!=count||register.len()!=count{return Ok(None)}
    let memory=(count as u64).saturating_mul(224);
    let work=(frames as u64).saturating_mul(200).saturating_add((count as u64).saturating_mul(512));
    if memory>b.limits.memory_bytes/4||work>b.limits.work.saturating_sub(b.work){return Ok(None)}
    b.charge(work,0)?;
    let mut rows=Vec::new();rows.try_reserve_exact(count)?;
    let mut filter=resonance::filter(rate);
    let(mut energy,mut power,mut weight)=([0.;12],0.,0.);
    for i in 0..frames{
        if i%4096==0{b.check()?}
        let x=sample(i)?;let bands=filter(x);let w=super::support_at(support,i,rate);
        if w>0.5{power+=w*x*x;weight+=w;for k in 0..12{energy[k]+=w*bands[k]*bands[k];}}
        if (i+1)%hop==0||i+1==frames{
            let pitch=register[rows.len()].filter(|v|v.is_finite()).filter(|_|weight>=hop as f64*0.5&&power>1e-8);
            rows.push(Hop{pitch,power:if weight>0.{power/weight}else{0.},energy,weight});
            energy=[0.;12];power=0.;weight=0.;
        }
    }
    let mut pitches=rows.iter().filter_map(|r|r.pitch).collect::<Vec<_>>();
    if pitches.len()<12{return Ok(None)}
    pitches.sort_by(f64::total_cmp);let lo=pitches[(pitches.len()-1)/4];let hi=pitches[(pitches.len()-1)*3/4];
    // The measured spread must resolve a relative register difference.
    // Narrow or uncertain takes retain their historical neutral law.
    if hi-lo<libm::log(1.25){return Ok(None)}
    let mut levels=rows.iter().filter(|r|r.pitch.is_some()).map(|r|r.power).collect::<Vec<_>>();
    levels.sort_by(f64::total_cmp);let effort=levels[(levels.len()-1)/2];
    // Stratify by effort so a consistent high-note/strong-voice correlation
    // cannot by itself become a register-dependent timbre mechanism.
    let mut sums=[[[0.;12];2];2];let mut mass=[[[0.;4];2];2];let mut location=Vec::with_capacity(count);
    for r in rows{
        let Some(p)=r.pitch else{location.push(0.5);continue};
        location.push(((p-lo)/(hi-lo)).clamp(0.,1.));
        let reg=if p<=lo{0}else if p>=hi{1}else{continue};
        let stratum=usize::from(r.power>effort);
        let total=r.energy.iter().sum::<f64>();
        if total<=1e-10{continue}
        for g in 0..4{
            if g==3&&rate<16000{continue}
            let group=r.energy[g*3..g*3+3].iter().sum::<f64>();
            if group<=total*1e-5{continue}
            mass[stratum][reg][g]+=r.weight;
            for k in g*3..g*3+3{sums[stratum][reg][k]+=r.weight*r.energy[k]/group;}
        }
    }
    let mut offsets=[None;12];
    for g in 0..4{
        let valid=(0..2).filter(|&s|mass[s][0][g]>=rate as f64*0.03&&mass[s][1][g]>=rate as f64*0.03).collect::<Vec<_>>();
        if valid.is_empty(){continue}
        for k in g*3..g*3+3{
            let mut contrast=Vec::new();
            for &s in &valid{
                let a=sums[s][0][k]/mass[s][0][g];let z=sums[s][1][k]/mass[s][1][g];
                if a>1e-5&&z>1e-5{contrast.push(0.5*libm::log(z/a));}
            }
            if contrast.len()==valid.len()&&contrast.iter().all(|v|v.is_finite()){
                let min=contrast.iter().copied().fold(f64::INFINITY,f64::min);let max=contrast.iter().copied().fold(f64::NEG_INFINITY,f64::max);
                // Opposed effort strata are not interpreted as register.
                if max-min<=0.69&&(min>=0.||max<=0.){offsets[k]=Some(contrast.iter().sum::<f64>()/contrast.len()as f64);}
            }
        }
        let supported=offsets[g*3..g*3+3].iter().flatten().count();
        if supported<2{offsets[g*3..g*3+3].fill(None);continue}
        let mean=offsets[g*3..g*3+3].iter().flatten().sum::<f64>()/supported as f64;
        for v in offsets[g*3..g*3+3].iter_mut().flatten(){*v-=mean;}
    }
    Ok(offsets.iter().any(Option::is_some).then_some((Observation{offset:offsets},location)))
}
pub(super) fn fit(rows:&[Observation],model:&mut Value){
    let Some((held,fit))=rows.split_last()else{return};
    if fit.len()<2{return}
    let mut targets=[None;12];let mut before=0.;let mut after=0.;
    for g in 0..4{
        let mut proposed=[None;3];
        for i in 0..3{
            let k=g*3+i;let Some(values)=fit.iter().map(|r|r.offset[k]).collect::<Option<Vec<_>>>()else{continue};
            if held.offset[k].is_none(){continue}
            let lo=values.iter().copied().fold(f64::INFINITY,f64::min);let hi=values.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            if hi-lo<=0.69&&(lo>0.05||hi< -0.05){proposed[i]=Some(values.iter().sum::<f64>()/values.len()as f64);}
        }
        let n=proposed.iter().flatten().count();if n<2{continue}
        let mean=proposed.iter().flatten().sum::<f64>()/n as f64;
        let(mut old,mut new)=(0.,0.);let mut stable=true;
        for(i,value)in proposed.iter_mut().enumerate(){if let Some(x)=value{
            *x-=mean;let actual=held.offset[g*3+i].unwrap();old+=actual.abs();new+=(actual-*x).abs();
            stable&=(actual-*x).abs()<=actual.abs()+1e-10;
        }}
        if stable&&new+1e-6<old{targets[g*3..g*3+3].copy_from_slice(&proposed);before+=old;after+=new;}
    }
    if targets.iter().any(Option::is_some){
        model["registerResonancePolicy"]=json!(POLICY);model["registerResonanceOffsets"]=json!(targets);
        model["registerResonanceAssessment"]=json!({"fitOriginals":fit.len(),"heldOriginals":1,"contrastErrorBefore":before,"contrastErrorAfter":after,
            "retainedPitchTrajectory":false,"heldContrastNotVoiceIdentityAcceptance":true});
    }
}
pub(super) fn modulation(model:&Value,observed:Observation,location:&[f64],strength:f64)->Result<Vec<[f64;12]>>{
    let expected=model["registerResonanceOffsets"].as_array().filter(|v|v.len()==12).ok_or("E_SHAPE: register resonance offsets")?;
    let mut delta=[0.;12];
    for g in 0..4{
        let mut group=[None;3];
        for i in 0..3{let k=g*3+i;if expected[k].is_null(){continue}
            let target=expected[k].as_f64().filter(|v|v.is_finite()&&v.abs()<=20.).ok_or("E_NUMERIC: register resonance offset")?;
            if let Some(actual)=observed.offset[k]{group[i]=Some(target-actual);}
        }
        let count=group.iter().flatten().count();if count<2{continue}
        let mean=group.iter().flatten().sum::<f64>()/count as f64;
        for i in 0..3{if let Some(x)=group[i]{delta[g*3+i]=(x-mean).clamp(-0.5,0.5);}}
    }
    Ok(location.iter().map(|&q|std::array::from_fn(|i|libm::exp(strength*(q-0.5)*delta[i]))).collect())
}

#[cfg(test)]
mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn take(rate:u32,phase:f64,bright:bool)->Vec<f64>{
        let step=rate as usize/4;
        // Independent synthetic acoustic exercises, no acquired melody or
        // recorded artist performance. Both registers have both efforts.
        let mut output=Vec::new();
        for (pitch,effort) in [(120.,0.12),(240.,0.12),(120.,0.24),(240.,0.24),
            (240.,0.12),(120.,0.12),(240.,0.24),(120.,0.24)]{
            for i in 0..step{
                let a=std::f64::consts::TAU*pitch*i as f64/rate as f64+phase;
                let upper=if bright&&pitch>200.{0.55}else{0.08};
                output.push(effort*(libm::sin(a)+0.15*libm::sin(2.*a)+upper*libm::sin(5.*a)+upper*0.5*libm::sin(7.*a)));
            }
        }
        output
    }
    fn actual(rows:&[f64],rate:u32,b:&mut Budget<'_>)->(Observation,Vec<f64>){
        let (support,pitch)=super::super::voicing_measure(rows.len(),rate,|i|Ok(rows[i]),true,b).unwrap();
        observe(rows.len(),rate,&support,&pitch,|i|Ok(rows[i]),b).unwrap().expect("actual two-register support")
    }
    #[test]fn independent_register_resonance_acquisition_changes_new_performance_without_replacing_pitch(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:2_000_000_000,..Default::default()},&cancel);let rate=16000;
        let sources=[0.1,0.45,0.8].map(|phase|actual(&take(rate,phase,true),rate,&mut b).0);
        let mut model=json!({"kind":"VocalEnvelope","target":[null,null,null,null],"periodicLaw":super::super::PERIODIC_VOCAL_LAW,
            "periodicTarget":[null,null,null,null]});
        fit(&sources,&mut model);
        assert_eq!(model["registerResonancePolicy"],POLICY,"{model}");
        assert!(model["registerResonanceAssessment"]["contrastErrorAfter"].as_f64().unwrap()<model["registerResonanceAssessment"]["contrastErrorBefore"].as_f64().unwrap());
        let dry=take(rate,1.2,false);let(before,_)=actual(&dry,rate,&mut b);
        let output=super::super::apply(json!({"shape":[1,1,dry.len()],"values":dry}),&json!([{"model":model,"strength":1.}]),rate,true,&mut b).unwrap();
        let wet=output["values"].as_array().unwrap().iter().map(|v|v.as_f64().unwrap()).collect::<Vec<_>>();
        let(after,_)=actual(&wet,rate,&mut b);let target=model["registerResonanceOffsets"].as_array().unwrap();
        let error=|obs:Observation|target.iter().enumerate().filter_map(|(i,v)|Some((v.as_f64()?-obs.offset[i]?).abs())).sum::<f64>();
        assert_eq!(wet.len(),dry.len());assert!(error(after)<error(before),"{} -> {}",error(before),error(after));
        let (_,a)=super::super::voicing_measure(dry.len(),rate,|i|Ok(dry[i]),true,&mut b).unwrap();
        let (_,z)=super::super::voicing_measure(wet.len(),rate,|i|Ok(wet[i]),true,&mut b).unwrap();
        let pairs=a.iter().zip(z).filter_map(|(a,z)|Some(((*a)?-z?).abs())).collect::<Vec<_>>();
        assert!(pairs.len()>100&&pairs.iter().filter(|v|**v<libm::log(1.05)).count()*10>=pairs.len()*9);
        let witness=super::super::decoded_vocal_witness(&super::super::Recording{samples:dry.clone(),rate},&mut b).unwrap();
        assert_eq!(witness,super::super::decoded_vocal_witness(&super::super::Recording{samples:dry,rate},&mut b).unwrap());
        assert_ne!(witness,super::super::decoded_vocal_witness(&super::super::Recording{samples:wet,rate},&mut b).unwrap());

        let mut rejected=json!({});let contrary=Observation{offset:sources[2].offset.map(|v|v.map(|x|-x))};
        fit(&[sources[0],sources[1],contrary],&mut rejected);assert!(rejected.get("registerResonancePolicy").is_none());
    }
}
