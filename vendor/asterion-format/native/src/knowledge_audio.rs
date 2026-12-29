//! Attributed observations and matched controls. The crossover frequencies
//! are defined in Hz so the program remains meaningful at a different rate.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

#[path="knowledge_audio_colour.rs"] mod colour;
#[path="knowledge_audio_space.rs"] pub(super) mod space;
#[path="knowledge_audio_calibration.rs"] mod calibration;
#[path="knowledge_voice_resonance.rs"] mod resonance;
#[path="knowledge_voice_register.rs"] pub(crate) mod register;
#[path="knowledge_artist_macro.rs"] pub(crate) mod macro_grammar;
#[path="knowledge_audio_stream.rs"] pub(crate) mod stream;
#[path="knowledge_artist_ordinary_expression.rs"] pub(crate) mod ordinary_expression;
type Bands=[f64;4];
pub(crate) struct Recording{pub samples:Vec<f64>,pub rate:u32}
pub(crate) fn read(raw:&[u8],b:&mut Budget<'_>)->Result<Recording>{
    let mut wav=hound::WavReader::new(std::io::Cursor::new(raw))?;
    let spec=wav.spec();
    let rate=spec.sample_rate;
    if !(8000..=192000).contains(&rate)||!(1..=2).contains(&spec.channels)||
        !(8..=32).contains(&spec.bits_per_sample)||wav.len() as usize>raw.len(){
        return Err("E_TYPE: mono or stereo WAV at 8–192 kHz required".into())
    }
    let channels=spec.channels as usize;
    b.charge(raw.len()as u64*24,0)?;
    let mut samples=Vec::new();
    let mut push=|i:usize,x:f64|{
        if i%channels==0{samples.push(0.)}
        samples[i/channels]+=x/channels as f64;
    };
    if spec.sample_format==hound::SampleFormat::Float{
        for (i,s) in wav.samples::<f32>().enumerate(){push(i,s? as f64);}
    }else{
        let scale=(1u64<<(spec.bits_per_sample-1))as f64;
        for (i,s) in wav.samples::<i32>().enumerate(){push(i,s? as f64/scale);}
    }
    if samples.len()<rate as usize/10||samples.iter().any(|v|!v.is_finite()||v.abs()>8.){
        return Err("E_INCOMPLETE: need at least 100 ms of finite audio".into())
    }
    Ok(Recording{samples,rate})
}
/// Exact decoded mono PCM fingerprint for independent acoustic evidence.
/// WAV metadata/container differences cannot create a new held source.
/// This is optional and never changes the legacy broad vocal acquisition.
pub(crate) fn decoded_vocal_witness(record:&Recording,b:&mut Budget<'_>)->Result<Option<String>>{
    use sha2::{Digest,Sha256};
    let work=(record.samples.len()as u64).saturating_mul(24).saturating_add(128);
    if work>b.limits.work.saturating_sub(b.work){return Ok(None)}
    b.charge(work,0)?;let mut h=Sha256::new();h.update(b"asterion.decoded-vocal-original/1");
    h.update(record.rate.to_le_bytes());h.update((record.samples.len()as u64).to_le_bytes());
    for(i,&x)in record.samples.iter().enumerate(){if i%4096==0{b.check()?}h.update(if x==0.{0f64}else{x}.to_le_bytes());}
    Ok(Some(format!("{:x}",h.finalize())))
}
fn split(rate:u32)->impl FnMut(f64)->Bands{
    let response=[200.,900.,3000.].map(|hz|1.-libm::exp(-std::f64::consts::TAU*hz/rate as f64));
    let mut y=[0.;3];
    move|x|{
        for k in 0..3{y[k]+=response[k]*(x-y[k]);}
        [y[0],y[1]-y[0],y[2]-y[1],x-y[2]]
    }
}
pub(crate) fn measure(samples:&[f64],rate:u32,b:&mut Budget<'_>)->Result<Bands>{
    b.charge(samples.len()as u64*70,0)?;
    let mut energy=[0.;4];let mut filter=split(rate);
    for chunk in samples.chunks(4096){
        b.check()?;
        for &x in chunk{let y=filter(x);for j in 0..4{energy[j]+=y[j]*y[j];}}
    }
    let total=energy.iter().sum::<f64>();
    if !total.is_finite()||total<1e-10{return Err("E_INCONCLUSIVE: no measurable audio".into())}
    Ok(energy.map(|v|0.5*libm::log((v/total).max(1e-8))))
}
fn fit(pairs:&[Bands])->Result<(Bands,Value)>{
    let (check,train)=pairs.split_last().ok_or("E_INCOMPLETE: matched recordings")?;
    let mut unsupported=Vec::new();let mut offset=[0.;4];let mut ranges=Vec::new();
    for k in 0..4{
        let mut v=train.iter().map(|x|x[k]).collect::<Vec<_>>();v.sort_by(f64::total_cmp);
        let median=0.5*(v[v.len()/2]+v[(v.len()-1)/2]);
        ranges.push([v[0],v[v.len()-1]]);
        let shift=median.clamp(-0.69,0.69);
        if v.iter().any(|x|x*median<=0.)||(check[k]-shift).abs()>=check[k].abs(){
            unsupported.push(k);
        }else{offset[k]=shift;}
    }
    Ok((offset,json!({"offset":offset,"unsupported":unsupported,"trainingRange":ranges,
        "selectionDifference":check,"quantity":"log relative RMS amplitude","crossoversHz":[200,900,3000]})))
}
// Estimate local level relative to the whole work in physical time.
// A shared control signal avoids changing the stereo image. No event
// locations from an attributed work are replayed in the generated sound.
fn contour(samples:&[f64],rate:u32)->Vec<f64>{
    let step=(rate as usize/100).max(1);
    let rms=samples.iter().map(|x|x*x).sum::<f64>()/samples.len()as f64;
    let floor=(rms*1e-4).max(1e-15);
    samples.chunks_exact(step).map(|part|{
        let mean=part.iter().map(|x|x*x).sum::<f64>()/step as f64;
        0.5*libm::log((mean+floor)/(rms+floor))
    }).collect()
}
pub(crate) fn dynamics(samples:&[f64],rate:u32)->Option<f64>{
    let mut e=contour(samples,rate);
    e.retain(|v|*v> -4.);
    if e.len()<8{return None}
    e.sort_by(f64::total_cmp);
    Some(e[(e.len()-1)*9/10]-e[(e.len()-1)/10])
}
fn dynamics_gain(pairs:&[[Option<f64>;2]])->f64{
    let mut shifts=Vec::new();
    for pair in pairs{
        let [Some(a),Some(z)]=*pair else{return 0.};
        if a<0.05||z<0.05{return 0.}
        shifts.push(z/a-1.);
    }
    let Some(check)=shifts.pop()else{return 0.};
    if shifts.len()<2||shifts.iter().any(|d|d*check<=0.){return 0.}
    shifts.sort_by(f64::total_cmp);
    let fitted=0.5*(shifts[shifts.len()/2]+shifts[(shifts.len()-1)/2]);
    if (fitted-check).abs()>=check.abs(){0.}else{fitted.clamp(-0.5,0.5)}
}
pub(crate) fn select(pairs:&[Bands],levels:&[[Option<f64>;2]],control:&Recording,goal:Bands,prior:&Value,
    b:&mut Budget<'_>)->Result<(Value,Value)>{
    if colour::active(prior){
        return Err("E_INCOMPATIBLE: use the full Artist recording path to review preceding articulation".into())
    }
    let reference=levels.last().ok_or("E_INCOMPLETE: audio selection pair")?[1];
    let evaluate=|model:&Value,b:&mut Budget<'_>|->Result<Errors>{
        b.charge(control.samples.len() as u64*256,0)?;
        let tensor=json!({"shape":[1,1,control.samples.len()],"values":control.samples});
        let t=apply(tensor,&json!([{"model":model,"strength":1.}]),control.rate,false,b)?;
        let samples=t["values"].as_array().ok_or("E_TYPE: transferred audio")?.iter()
            .map(|x|x.as_f64().unwrap_or(f64::NAN).clamp(-1.,1.)).collect::<Vec<_>>();
        let current=measure(&samples,control.rate,b)?;
        let error=(0..4).map(|c|(goal[c]-current[c]).abs()).sum::<f64>()/4.;
        Ok((error,reference.zip(dynamics(&samples,control.rate)).map(|(r,v)|(r-v).abs()),None,None))
    };
    let (models,report)=proposals(pairs,levels,None,None,prior)?;
    let errors=models.iter().map(|model|evaluate(&model.1,b)).collect::<Result<Vec<_>>>()?;
    choose(models,errors,report,levels,prior.is_object(),false,None)
}

// Shared prospective model set and loss policy for the historical inline
// and the streamed, full-recording route. The final pair is never a fit pair.
type Errors=(f64,Option<f64>,Option<f64>,Option<f64>);
type Proposal=(f64,Value);
fn proposals(pairs:&[Bands],levels:&[[Option<f64>;2]],attacks:Option<&[[Option<f64>;2]]>,
    releases:Option<&[[Option<f64>;2]]>,prior:&Value)->Result<(Vec<Proposal>,Value)>{
    if pairs.len()<3||levels.len()!=pairs.len(){return Err("E_INCOMPLETE: matched training and selection pairs".into())}
    let (offset,report)=fit(pairs)?;
    let exponent=dynamics_gain(levels);
    let mut models=Vec::new();
    for (weight,level) in [(0.,0.),(0.5,0.),(1.,0.),(0.,exponent),(0.5,exponent),(1.,exponent)]{
        if exponent==0.&&models.len()>=3{break}
        models.push((weight,json!({"kind":"ArtistContrast","offset":offset.map(|v|v*weight),"levelExponent":level,"spectralPolicy":calibration::ENERGY_POLICY})));
    }
    // Evaluate both isolated temporal responses and the corresponding
    // joint interventions. The last pair can veto a shift, but never
    // participates in fitting the coefficient.
    for (field,data) in [("attackExponent",attacks),("releaseExponent",releases)]{
        let Some(rows)=data else{continue};
        if rows.len()!=levels.len(){return Err("E_INTEGRITY: Artist temporal comparisons".into())}
        let gain=dynamics_gain(rows);
        if gain!=0.{
            for i in 0..models.len(){
                let mut candidate=models[i].clone();
                candidate.1[field]=json!(gain);
                models.push(candidate);
            }
        }
    }
    if prior.is_object(){models.push((0.,prior.clone()));}
    Ok((models,report))
}

fn comparison(new:Errors,old:Errors)->(bool,bool){
    let pairs=[(new.1,old.1),(new.2,old.2),(new.3,old.3)];
    let better=new.0+1e-6<old.0||pairs.iter().any(|&(a,z)|matches!((a,z),(Some(x),Some(y)) if x+1e-6<y));
    let safe=new.0<=old.0+1e-6&&pairs.iter().all(|&(a,z)|match(a,z){
        (Some(x),Some(y))=>x<=y+1e-6,(None,Some(_))=>false,(_,None)=>true,
    });
    (safe,safe&&better)
}
fn rank(errors:Errors)->(f64,f64,f64,f64){
    // Missing observations are never numerically better than measured ones.
    (errors.0,errors.1.unwrap_or(f64::INFINITY),errors.2.unwrap_or(f64::INFINITY),errors.3.unwrap_or(f64::INFINITY))
}
fn choose(mut models:Vec<Proposal>,mut evaluated:Vec<Errors>,mut report:Value,
    levels:&[[Option<f64>;2]],prior:bool,measured_temporal:bool,
    articulation:Option<Vec<colour::Errors>>)->Result<(Value,Value)>{
    if models.len()!=evaluated.len()||articulation.as_ref().is_some_and(|v|v.len()!=models.len()){
        return Err("E_INTEGRITY: incomplete audio comparison".into())
    }
    let timbre=|index:usize|articulation.as_ref().map(|v|v[index]).unwrap_or_default();
    let compare=|new:Errors,old:Errors,i:usize,j:usize|{
        let (safe,better)=comparison(new,old);
        let (stable,improved)=colour::comparison(timbre(i),timbre(j));
        (safe&&stable,safe&&stable&&(better||improved))
    };
    let previous=if prior{
        let prior_model=models.pop().ok_or("E_INCOMPLETE: previous Artist response")?;
        let errors=evaluated.pop().ok_or("E_INCOMPLETE: previous artist comparison")?;
        report["previous"]=json!({"bandMAE":errors.0,"levelSpreadError":errors.1});
        if measured_temporal{
            report["previous"]["attackError"]=json!(errors.2);
            report["previous"]["releaseError"]=json!(errors.3);
        }
        if colour::active(&prior_model.1)&&!timbre(models.len()).complete_for(&prior_model.1){
            return Err("E_INCONCLUSIVE: lost preceding Artist timbre evidence".into())
        }
        if articulation.is_some(){report["previous"]["articulationMAE"]=json!(timbre(models.len()).linear);
            report["previous"]["extendedArticulationMAE"]=json!(timbre(models.len()).extended);}
        Some(errors)
    }else{None};
    let mut alternatives=Vec::new();
    let mut best=None;
    let base=*evaluated.first().ok_or("E_INCOMPLETE: missing Artist baseline")?;
    let ranking=|i:usize|(rank(evaluated[i]),timbre(i).rank());
    for (index,((weight,model),&errors)) in models.iter().zip(&evaluated).enumerate(){
        let level=&model["levelExponent"];
        let (_,benefit)=compare(errors,base,index,0);
        let vs_previous=previous.map(|old|compare(errors,old,index,models.len()));
        // In addition to preserving every measured predecessor and baseline
        // dimension, a new articulation must improve its own held-out axes
        // over exactly the same intervention without that response.
        let control=if colour::active(model){
            Some(colour::ablation(model,&models[..index])?)
        }else{None};
        let contribution=control.is_none_or(|j|{
            comparison(errors,evaluated[j]).0&&colour::own_benefit(model,timbre(index),timbre(j))
        });
        let admissible=benefit&&contribution&&vs_previous.is_none_or(|(safe,_)|safe);
        let mut entry=json!({"spectralStrength":weight,"levelExponent":level,"bandMAE":errors.0,
            "levelSpreadError":errors.1,"admissible":admissible});
        if let Some((safe,improved))=vs_previous{
            entry["preservesPrevious"]=json!(safe);
            entry["improvesPrevious"]=json!(improved);
        }
        if articulation.is_some(){
            entry["articulationMAE"]=json!(timbre(index).linear);
            entry["extendedArticulationMAE"]=json!(timbre(index).extended);
            if let Some(j)=control{
                entry["withoutArticulation"]=json!(j);
                entry["articulationBenefit"]=json!(contribution);
            }
        }
        if measured_temporal{
            entry["attackError"]=json!(errors.2);
            entry["releaseError"]=json!(errors.3);
            for field in ["attackExponent","releaseExponent"]{
                if let Some(gain)=model.get(field){entry[field]=gain.clone();}
            }
        }
        alternatives.push(entry);
        if admissible&&best.is_none_or(|j|ranking(index)<ranking(j)){
            best=Some(index);
        }
    }
    let choice=best.ok_or("E_INCONCLUSIVE: no rendered correction improved the paired control while preserving all measured comparisons")?;
    let (_,model)=models.swap_remove(choice);
    report["offset"]=model["offset"].clone();
    if let Some(policy)=model.get("spectralPolicy"){report["spectralPolicy"]=policy.clone();}
    report["levelExponent"]=model["levelExponent"].clone();
    if articulation.is_some(){report["articulation"]["selected"]=json!(colour::active(&model));
        if report["articulation"].get("extended").is_some(){report["articulation"]["extended"]["selected"]=json!(model.get("articulationV2").is_some());}}
    for field in ["attackExponent","releaseExponent"]{
        if let Some(gain)=model.get(field){report[field]=gain.clone();}
    }
    report["levelRanges"]=json!(levels);
    report["alternatives"]=Value::Array(alternatives);
    report["selected"]=json!(choice);
    Ok((model,report))
}
pub(crate) const PERIODIC_VOCAL_LAW:&str="asterion.knowledge-vocal-periodic-envelope/1";
/// Same nonlinear support law in observation and application. A voice's
/// resonant vowels must not be inferred from unrelated noise or silence.
fn support_at(support:&[f64],i:usize,rate:u32)->f64{
    let t=((i as f64+0.5)/(rate/100) as f64-0.5).clamp(0.,(support.len()-1)as f64);
    let j=t as usize;let u=t-j as f64;support[j]*(1.-u)+support[(j+1).min(support.len()-1)]*u
}
fn supported_bands(frames:usize,rate:u32,support:&[f64],mut sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Option<Bands>>{
    if support.is_empty(){return Ok(None)}
    let mut filter=split(rate);let mut energy=[0.;4];let mut coverage=0.;
    b.charge((frames as u64).checked_mul(80).ok_or("E_LIMIT: vocal support work")?,0)?;
    for i in 0..frames{if i%4096==0{b.check()?;}
        let x=sample(i)?;let parts=filter(x);let w=support_at(support,i,rate);
        if w>0.5{coverage+=w;for k in 0..4{energy[k]+=w*parts[k]*parts[k];}}
    }
    let total=energy.iter().sum::<f64>();
    if coverage<(rate as f64)*0.03||!total.is_finite()||total<1e-10{return Ok(None)}
    Ok(Some(energy.map(|v|0.5*libm::log((v/total).max(1e-8)))))
}
pub(crate) const VOCAL_EFFORT_LAW:&str="asterion.knowledge-vocal-relative-effort/1";
#[derive(Clone,Copy)]
pub(crate) struct EffortObservation{targets:[Bands;2]}
#[derive(Clone,Copy)]
struct EffortHop{power:f64,bands:Bands,weight:f64}
/// The softer and stronger *periodic* portions of each independent take,
/// measured relative to that take. No timing, melody, absolute loudness or
/// waveform is retained. A source without genuine dynamic contrast supplies
/// no law. The same observation is made on the new vocal performance.
fn effort_observation(frames:usize,rate:u32,support:&[f64],mut sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Option<(EffortObservation,Vec<f64>)>>{
    let hop=rate as usize/100;
    let count=frames.div_ceil(hop);
    if (count as u64).saturating_mul(96)>b.limits.memory_bytes/4||
        (frames as u64).saturating_mul(96).saturating_add((count as u64).saturating_mul(256))>b.limits.work.saturating_sub(b.work){return Ok(None)}
    b.charge((frames as u64)*96+(count as u64)*256,0)?;
    let mut rows=Vec::new();rows.try_reserve_exact(count)?;
    let mut filter=split(rate);
    let mut power=0.;let mut bands=[0.;4];let mut weight=0.;
    for i in 0..frames{
        if i%4096==0{b.check()?;}
        let x=sample(i)?;let p=filter(x);let w=support_at(support,i,rate);
        if w>0.5{power+=w*x*x;weight+=w;for k in 0..4{bands[k]+=w*p[k]*p[k];}}
        if (i+1)%hop==0||i+1==frames{
            rows.push(EffortHop{power:if weight>=hop as f64*0.5{power/weight}else{0.},bands,weight});
            power=0.;bands=[0.;4];weight=0.;
        }
    }
    let mut levels=rows.iter().filter(|r|r.power>1e-8).map(|r|0.5*libm::log(r.power)).collect::<Vec<_>>();
    if levels.len()<12{return Ok(None)}
    levels.sort_by(f64::total_cmp);
    let low=levels[(levels.len()-1)/4];let high=levels[(levels.len()-1)*3/4];
    if high-low<0.35{return Ok(None)}
    let mut sums=[[0.;4];2];let mut weights=[0.;2];
    let mut location=Vec::new();location.try_reserve_exact(count)?;
    for row in rows{
        if row.power<=1e-8{location.push(0.5);continue}
        let level=0.5*libm::log(row.power);
        location.push(((level-low)/(high-low)).clamp(0.,1.));
        let bucket=if level<=low{Some(0)}else if level>=high{Some(1)}else{None};
        if let Some(k)=bucket{
            let total=row.bands.iter().sum::<f64>();
            if total>1e-10{weights[k]+=row.weight;for j in 0..4{sums[k][j]+=row.weight*row.bands[j]/total;}}
        }
    }
    if weights.iter().any(|w|*w<rate as f64*0.03){return Ok(None)}
    let targets=std::array::from_fn(|k|sums[k].map(|v|0.5*libm::log((v/weights[k]).max(1e-8))));
    Ok(Some((EffortObservation{targets},location)))
}
/// Coarse readback of the *actual produced* PCM using exactly the source
/// law's periodic support and four-band relative energy. No effort/register
/// search, no source decode and no claimed speech/identity acceptance.
pub(crate) fn periodic_voice_bands(frames:usize,rate:u32,mut sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Option<Bands>>{
    if frames==0||!(8000..=192000).contains(&rate){return Err("E_CLOCK: actual periodic vocal observation".into())}
    let hop=(rate as usize/100).max(1);
    let work=(frames.div_ceil(hop)as u64).saturating_mul(850_000).saturating_add((frames as u64).saturating_mul(80));
    if work>b.limits.work.saturating_sub(b.work)/2||(frames.div_ceil(hop)as u64).saturating_mul(16)>b.limits.memory_bytes/4{return Ok(None)}
    let support=voicing_with(frames,rate,&mut sample,b)?;
    supported_bands(frames,rate,&support,sample,b)
}

pub(crate) fn periodic_voice_observation(samples:&[f64],rate:u32,b:&mut Budget<'_>)->Result<(Option<Bands>,Option<EffortObservation>,Option<[Option<f64>;12]>,Option<register::Observation>)>{
    let hop=(rate as usize/100).max(1);
    let work=(samples.len().div_ceil(hop)as u64).saturating_mul(850_000).saturating_add((samples.len()as u64).saturating_mul(80));
    // This additional evidence is optional. Preserve the ordinary broad
    // acoustic acquisition when the current physical grant cannot fit it.
    if work>b.limits.work.saturating_sub(b.work)/2{return Ok((None,None,None,None))}
    let register_enabled=(samples.len().div_ceil(hop)as u64).saturating_mul(240)<=b.limits.memory_bytes/4;
    let (support,pitch)=voicing_measure(samples.len(),rate,|i|Ok(samples[i]),register_enabled,b)?;
    let bands=supported_bands(samples.len(),rate,&support,|i|Ok(samples[i]),b)?;
    let effort=effort_observation(samples.len(),rate,&support,|i|Ok(samples[i]),b)?.map(|(observation,_)|observation);
    let fine=if bands.is_some()&&(samples.len()as u64).saturating_mul(160)<=b.limits.work.saturating_sub(b.work)/4{
        resonance::observe(samples.len(),rate,&support,|i|Ok(samples[i]),b)?
    }else{None};
    let register=if bands.is_some(){register::observe(samples.len(),rate,&support,&pitch,|i|Ok(samples[i]),b)?.map(|v|v.0)}else{None};
    Ok((bands,effort,fine,register))
}
pub(crate) fn voice_with_periodic(rows:&[Bands],periodic:&[(Option<Bands>,Option<EffortObservation>,Option<[Option<f64>;12]>,Option<register::Observation>)])->Result<Value>{
    let mut model=voice(rows)?;
    if periodic.len()!=rows.len(){return Err("E_INTEGRITY: matched vocal support observations".into())}
    // Every independent recording must actually support the region. Leave
    // the historical broad target intact when the evidence does not agree.
    if let Some(supported)=periodic.iter().map(|v|v.0).collect::<Option<Vec<_>>>(){
        if let Ok(fitted)=voice(&supported){
            model["periodicLaw"]=json!(PERIODIC_VOCAL_LAW);
            model["periodicTarget"]=fitted["target"].clone();
            if let Some(fine)=periodic.iter().map(|v|v.2).collect::<Option<Vec<_>>>(){resonance::fit(&fine,&mut model);}
            if let Some(rows)=periodic.iter().map(|v|v.3).collect::<Option<Vec<_>>>(){register::fit(&rows,&mut model);}

            if let Some(efforts)=periodic.iter().map(|v|v.1).collect::<Option<Vec<_>>>(){
                // Transfer only a consistently observed direction across
                // independent takes. Preserve unlearned bands unchanged.
                let mut offsets=[None;4];
                for k in 0..4{
                    let rows=efforts.iter().map(|v|v.targets[1][k]-v.targets[0][k]).collect::<Vec<_>>();
                    let min=rows.iter().copied().fold(f64::INFINITY,f64::min);
                    let max=rows.iter().copied().fold(f64::NEG_INFINITY,f64::max);
                    if max-min<=0.69&&(min>0.05||max< -0.05){offsets[k]=Some(rows.iter().sum::<f64>()/rows.len() as f64);}
                }
                if offsets.iter().any(Option::is_some){
                    model["effortLaw"]=json!(VOCAL_EFFORT_LAW);
                    model["effortOffsets"]=json!(offsets);
                }
            }
        }
    }Ok(model)
}
pub(crate) fn voice(rows:&[Bands])->Result<Value>{
    if rows.len()<2{return Err("E_INCOMPLETE: need multiple attributed samples".into())}
    let mut targets=[None;4];
    for k in 0..4{
        let mut v=rows.iter().map(|x|x[k]).collect::<Vec<_>>();v.sort_by(f64::total_cmp);
        // Keep only ranges with less than a factor of two amplitude spread.
        if v[v.len()-1]-v[0]<=std::f64::consts::LN_2{
            targets[k]=Some(0.5*(v[v.len()/2]+v[(v.len()-1)/2]));
        }
    }
    if targets.iter().all(Option::is_none){return Err("E_CONFLICT: vocal spectral ranges disagree".into())}
    Ok(json!({"kind":"VocalEnvelope","target":targets}))
}
// Caller owns and accounts for the planar tensor. Borrow it rather
// than cloning a sample per frame. Fold channels in their original order
// so each hop, the last partial hop and the global denominator retain the
// semantics of contour()/measure() on a materialized mono recording.
struct Planar<'a>{values:&'a [Value],frames:usize,channels:usize}
impl Planar<'_>{
    fn mono(&self,index:usize)->Result<f64>{
        let mut sum=0.;
        for channel in 0..self.channels{
            let v=self.values[channel*self.frames+index].as_f64()
                .filter(|v|v.is_finite()&&v.abs()<1e12).ok_or("E_NUMERIC: audio")?;
            sum+=v/self.channels as f64;
        }
        Ok(sum)
    }
    fn survey(&self,rate:u32,vocal:bool,dynamic:bool,b:&mut Budget<'_>)->Result<(Bands,Vec<f64>)>{
        self.survey_with_history(rate,vocal,dynamic,None,b)
    }
    fn survey_with_history(&self,rate:u32,vocal:bool,dynamic:bool,past:Option<(f64,u64)>,b:&mut Budget<'_>)->Result<(Bands,Vec<f64>)>{
        let step=rate as usize/100;
        let mut levels=Vec::new();let mut local=0.;let mut total=0.;
        if dynamic{levels.try_reserve_exact(self.frames/step)?;}
        let mut filter=split(rate);let mut bands=[0.;4];
        for i in 0..self.frames{
            if i%4096==0{b.check()?}
            let x=self.mono(i)?;
            if vocal{
                let y=filter(x);
                for j in 0..4{bands[j]+=y[j]*y[j];}
            }
            if dynamic{
                let energy=x*x;
                total+=energy;local+=energy;
                if (i+1)%step==0{levels.push(local/step as f64);local=0.;}
            }
        }
        if vocal{
            let power=bands.iter().sum::<f64>();
            if !power.is_finite()||power<1e-10{return Err("E_INCONCLUSIVE: no measurable audio".into())}
            bands=bands.map(|v|0.5*libm::log((v/power).max(1e-8)));
        }
        if dynamic{
            let local=total/self.frames as f64;
            // The original Artist teacher uses whole-work relative RMS.
            // A generated window must not independently become its own
            // reference when we already observed the previous performance.
            // Use the exact folded delivered history as a causal anchor,
            // not a claim that it is the future or a pre-effect recording.
            let rms=relative_reference(local,self.frames,past);
            let floor=(rms*1e-4).max(1e-15);
            for (i,v) in levels.iter_mut().enumerate(){
                if i%4096==0{b.check()?}
                *v=0.5*libm::log((*v+floor)/(rms+floor));
            }
        }
        Ok((bands,levels))
    }
}
fn scratch(frames:usize,rate:u32,vocal:bool,dynamic:bool)->Result<u64>{
    let hop=rate as usize/100;
    let observations=if vocal{frames.div_ceil(hop)}else if dynamic{frames/hop}else{0};
    let window=if vocal{frames.min(3*hop)}else{0};
    (observations as u64).checked_add(window as u64).and_then(|n|n.checked_mul(8))
        .and_then(|n|n.checked_add(65536)).ok_or_else(||"E_LIMIT: acoustic scratch".into())
}

// Estimate periodic support on exactly the same preceding, active and
// following hops as the full-source algorithm. Reuse the overlap; each
// frame is folded once in this pass, including the final partial hop.
fn voicing(source:&Planar<'_>,rate:u32,b:&mut Budget<'_>)->Result<Vec<f64>>{
    voicing_with(source.frames,rate,|i|source.mono(i),b)
}
fn voicing_with(frames:usize,rate:u32,sample:impl FnMut(usize)->Result<f64>,b:&mut Budget<'_>)->Result<Vec<f64>>{
    voicing_measure(frames,rate,sample,false,b).map(|v|v.0)
}
fn voicing_measure(frames:usize,rate:u32,mut sample:impl FnMut(usize)->Result<f64>,register:bool,b:&mut Budget<'_>)->Result<(Vec<f64>,Vec<Option<f64>>)>{

    let hop=rate as usize/100;
    let stride=(rate as usize/8000).max(1);
    let mut support=Vec::new();support.try_reserve_exact(frames.div_ceil(hop))?;
    let mut pitch=Vec::new();if register{pitch.try_reserve_exact(frames.div_ceil(hop))?;}
    let mut peaks=Vec::<(usize,f64)>::new();
    let mut span=Vec::new();span.try_reserve_exact(frames.min(3*hop))?;
    let mut origin=0;
    for start in (0..frames).step_by(hop){
        let end=(start+hop).min(frames);
        let lo=start.saturating_sub(hop);let hi=(end+hop).min(frames);
        let mut best=0f64;
        b.charge(850000+if register{512}else{0},0)?;
        if lo>origin{
            let skip=lo-origin;
            span.copy_within(skip..,0);span.truncate(span.len()-skip);
            origin=lo;
        }
        for i in lo+span.len()..hi{span.push(sample(i)?);}
        let mut rise=0.;let mut before=0.;
        for i in start-lo..end-lo{
            rise+=span[i]*span[i];
            if i>=hop{before+=span[i-hop]*span[i-hop];}
        }
        let attack=if start==0{1.}else{libm::sqrt((before+1e-9)/(rise+1e-9)).min(1.)};
        peaks.clear();
        for lag in (rate as usize/650..=rate as usize/70).step_by(stride){
            if span.len()<lag+hop{break}
            let (mut aa,mut zz,mut az)=(0.,0.,0.);
            for i in (lag+1..span.len()).step_by(stride){
                let a=span[i]-span[i-1];let z=span[i-lag]-span[i-lag-1];
                aa+=a*a;zz+=z*z;az+=a*z;
            }
            let score=2.*az/(aa+zz+1e-10);best=best.max(score);if register{peaks.push((lag,score));}
        }
        let voiced=attack*((best-0.18)/0.55).clamp(0.,1.);support.push(voiced);
        if register{
            // First near-maximal local periodic peak avoids always choosing
            // a multiple of the period. Weak/ambiguous support stays unknown.
            let selected=if voiced>0.5&&best>0.65{peaks.windows(3).find(|p|p[1].1>=best-0.06&&p[1].1>p[0].1&&p[1].1>=p[2].1).map(|p|libm::log(rate as f64/p[1].0 as f64))}else{None};
            pitch.push(selected);
        }
    }
    Ok((support,pitch))
}

// Level-independent transient articulation. Only a rising edge on
// audible material acts: a louder steady passage is not an attack. This
// transfers a response to new onsets, never times from the artist's work.
fn onset(levels:&[f64],i:usize)->f64{
    if i==0||levels[i]<= -4.{return 0.}
    (levels[i]-levels[i-1]).clamp(0.,1.5)
}
fn attack_spread(levels:&[f64])->Option<f64>{
    let mut rises=Vec::with_capacity(levels.len());
    for i in 1..levels.len(){let d=onset(levels,i);if d>0.02{rises.push(d);}}
    if rises.len()<8{return None}
    let i=(rises.len()-1)*9/10;
    Some(*rises.select_nth_unstable_by(i,f64::total_cmp).1)
}
fn attack_exponent(model:&Value)->Result<f64>{
    match model.get("attackExponent"){
        None=>Ok(0.),
        Some(value)=>value.as_f64().filter(|v|(-0.5..=0.5).contains(v))
            .ok_or_else(||"E_RANGE: Artist transient gain".into())
    }
}
// After a peak, compare the new signal with a relaxing envelope of
// *its own* log level. This is independent of both absolute loudness
// and the previous onset detector. Silence flushes the detector so a
// fresh phrase never inherits the old tail or lifts the noise floor.
fn releases(levels:&[f64],rate:u32)->impl Iterator<Item=f64>+'_{
    let retain=libm::exp(-((rate/100) as f64)/(0.18*rate as f64));
    let mut peak=levels.first().copied().unwrap_or(-4.);
    levels.iter().map(move|&level|{
        if level<= -4.{peak=level;return 0.}
        peak=level+(peak-level).max(0.)*retain;
        (peak-level).clamp(0.,1.5)
    })
}
fn release_spread(levels:&[f64],rate:u32,b:&mut Budget<'_>)->Result<Option<f64>>{
    // One observation per separated, sustained tail, not one per
    // adjacent frame. Discard one- and two-hop fluctuations.
    b.charge((levels.len()as u64).checked_mul(64).ok_or("E_LIMIT: Artist release work")?,0)?;
    let mut peaks=Vec::new();
    peaks.try_reserve_exact(levels.len()/3)?;
    let mut age=0usize;let mut drop=0f64;
    for (i,x) in releases(levels,rate).chain(std::iter::once(0.)).enumerate(){
        if i%4096==0{b.check()?}
        if x>0.02{drop=drop.max(x);age+=1;}
        else{
            if age>=3{peaks.push(drop);}
            drop=0.;age=0;
        }
    }
    if peaks.len()<4{return Ok(None)}
    let i=(peaks.len()-1)*3/4;
    Ok(Some(*peaks.select_nth_unstable_by(i,f64::total_cmp).1))
}
fn release_exponent(model:&Value)->Result<f64>{
    match model.get("releaseExponent"){
        None=>Ok(0.),
        Some(value)=>value.as_f64().filter(|v|(-0.5..=0.5).contains(v))
            .ok_or_else(||"E_RANGE: Artist release contrast".into())
    }
}
// A two-hop streaming cursor. Consumers visit sample offsets in order.
// Same interpolation for full-control comparisons and production PCM;
// no additional whole-song contour allocation per intervention.
fn tail_clock(levels:&[f64],rate:u32)->impl FnMut(usize)->f64+'_{
    let mut tails=releases(levels,rate);
    let mut a=tails.next().unwrap_or(0.);
    let mut z=tails.next().unwrap_or(0.);
    let mut at=0usize;
    move|i|{
        if levels.len()<2{return 0.}
        let p=((i as f64+0.5)/(rate/100)as f64-0.5).clamp(0.,(levels.len()-1)as f64);
        let j=(p as usize).min(levels.len()-2);
        while at<j{a=z;z=tails.next().unwrap_or(0.);at+=1;}
        let f=p-j as f64;
        (1.-f)*a+f*z
    }
}
fn transfer_scale(i:usize,rate:u32,levels:&[f64],exponent:f64,attack:f64,tail:f64)->f64{
    if exponent==0.&&attack==0.&&tail==0.||levels.len()<2{return 1.}
    let step=(rate/100) as f64;
    let p=((i as f64+0.5)/step-0.5).clamp(0.,(levels.len()-1)as f64);
    let j=(p as usize).min(levels.len()-2);let f=p-j as f64;
    let local=(1.-f)*levels[j]+f*levels[j+1];
    let rise=if attack==0.{0.}else{(1.-f)*onset(levels,j)+f*onset(levels,j+1)};
    // A larger observed release contrast means deeper attenuation.
    libm::exp((exponent*local+attack*rise-tail).clamp(-0.69,0.69))
}

pub(crate) const CAUSAL_ARTIST_DYNAMICS:&str="asterion.sound-artist-causal-dynamics/1";
fn relative_reference(local:f64,frames:usize,past:Option<(f64,u64)>)->f64{
    let Some((power,count))=past else{return local};
    if count==0||local<=1e-15||power<=1e-15||!power.is_finite(){return local}
    let combined=(power+local*frames as f64)/(count as f64+frames as f64);
    // The anchor observes delivered, potentially already processed audio.
    // Keep feedback bounded rather than treating its gain as a dry source.
    combined.clamp(local*0.25,local*4.)
}
pub(crate) fn apply(tensor:Value,models:&Value,rate:u32,vocal:bool,b:&mut Budget<'_>)->Result<Value>{
    apply_causal_artist(tensor,models,rate,vocal,None,b)
}
pub(crate) fn apply_causal_artist(mut tensor:Value,models:&Value,rate:u32,vocal:bool,past:Option<(f64,u64)>,b:&mut Budget<'_>)->Result<Value>{
    if models.is_null(){return Ok(tensor)}
    let ops=models.as_array().filter(|v|v.len()<=1).ok_or("E_CONFLICT: one auditory role required")?;
    let Some(row)=ops.first()else{return Ok(tensor)};
    let model=&row["model"];
    let gain=row["strength"].as_f64().filter(|x|(0.0..=1.0).contains(x)).ok_or("E_RANGE: acoustic strength")?;
    if !(8000..=192000).contains(&rate)||model["kind"]!=if vocal{"VocalEnvelope"}else{"ArtistContrast"}{
        return Err("E_TYPE: incompatible acoustic operator".into())
    }
    let shape=tensor["shape"].as_array().filter(|s|s.len()==3&&s[0]==1).ok_or("E_SHAPE: audio tensor")?;
    let channels=shape[1].as_u64().filter(|n|(1..=32).contains(n)).ok_or("E_SHAPE: channels")? as usize;
    let n=usize::try_from(shape[2].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: samples")?)?;
    let extent=channels.checked_mul(n).ok_or("E_LIMIT: planar sample extent")?;
    let values=tensor["values"].as_array_mut().filter(|v|v.len()==extent).ok_or("E_TYPE: audio extent")?;
    let exponent=if !vocal&&model.get("levelExponent").is_some(){
        model["levelExponent"].as_f64().filter(|v|(-0.5..=0.5).contains(v)).ok_or("E_RANGE: acoustic dynamics")?*gain
    }else{0.};
    let attack=if vocal{0.}else{attack_exponent(model)?*gain};
    let release=if vocal{0.}else{release_exponent(model)?*gain};
    let colour=if vocal{None}else{colour::Clock::new(model,rate,gain)?};
    let dynamic=exponent!=0.||attack!=0.||release!=0.;
    if dynamic&&n/(rate as usize/100)<2{return Err("E_CAPACITY: auditory dynamics need two 10 ms windows".into())}
    if scratch(n,rate,vocal&&gain!=0.,dynamic)? > b.limits.memory_bytes{
        return Err("E_RESOURCE_EXHAUSTED: acoustic observations and rolling window".into())
    }
    let per_sample=96u64+(if colour.is_some(){96}else{0})+(if release!=0.{32}else{0})+(if attack!=0.{16}else{0});
    let per_frame=if dynamic{120}else if vocal{70}else{0};
    let work=(extent as u64).checked_mul(per_sample)
        .and_then(|w|w.checked_add((n as u64).checked_mul(per_frame)?)).ok_or("E_LIMIT: acoustic work")?;
    b.charge(work,0)?;
    let source=Planar{values:values.as_slice(),frames:n,channels};
    let (mut current,levels)=source.survey_with_history(rate,vocal,dynamic,if !vocal&&exponent!=0.{past}else{None},b)?;
    let conditional=vocal&&model["periodicLaw"]==PERIODIC_VOCAL_LAW;
    if vocal&&model.get("periodicLaw").is_some()&&!conditional{return Err("E_TYPE: exact vocal support law".into())}
    let register_enabled=conditional&&gain!=0.&&model.get("registerResonancePolicy").is_some();
    if register_enabled&&model["registerResonancePolicy"]!=register::POLICY{return Err("E_TYPE: exact register resonance law".into())}
    let register_supported=register_enabled&&(n.div_ceil((rate as usize/100).max(1))as u64).saturating_mul(240)<=b.limits.memory_bytes/4;
    let (periodic,pitch)=if vocal&&gain!=0.{
        voicing_measure(source.frames,rate,|i|source.mono(i),register_supported,b)?
    }else{(Vec::new(),Vec::new())};
    if conditional&&gain!=0.{
        let Some(observed)=supported_bands(n,rate,&periodic,|i|source.mono(i),b)?else{return Ok(tensor)};
        current=observed;
    }
    let mut fine_gain=None;
    if conditional&&gain!=0.&&model.get("fineResonancePolicy").is_some(){
        if model["fineResonancePolicy"]!=resonance::POLICY{return Err("E_TYPE: exact fine vocal resonance law".into())}
        let render=(extent as u64).saturating_mul(120);
        if render.saturating_add((n as u64).saturating_mul(160))<=b.limits.work.saturating_sub(b.work)/2{
            if let Some(observed)=resonance::observe(n,rate,&periodic,|i|source.mono(i),b)?{
                let chosen=resonance::gains(model,observed,gain)?;
                if chosen.iter().any(|v|*v!=1.){
                    b.charge(render,0)?;fine_gain=Some(chosen);
                }
            }
        }
    }
    let mut register_gains=Vec::new();
    if register_supported{
        let render=(extent as u64).saturating_mul(180);
        if render.saturating_add((n as u64).saturating_mul(200))<=b.limits.work.saturating_sub(b.work)/2{
            if let Some((observed,location))=register::observe(n,rate,&periodic,&pitch,|i|source.mono(i),b)?{
                register_gains=register::modulation(model,observed,&location,gain)?;
                if register_gains.iter().flatten().all(|v|*v==1.){register_gains.clear();}
                else{b.charge(render,0)?;}
            }
        }
    }
    let mut effort_delta=[0.;4];
    let mut effort_location=Vec::new();
    if conditional&&gain!=0.&&model.get("effortLaw").is_some(){
        if model["effortLaw"]!=VOCAL_EFFORT_LAW{return Err("E_TYPE: exact relative vocal effort law".into())}
        let offsets=model["effortOffsets"].as_array().filter(|v|v.len()==4).ok_or("E_TYPE: vocal effort offsets")?;
        if (extent as u64).saturating_mul(48)<b.limits.work.saturating_sub(b.work)/2 {
        if let Some((observed,location))=effort_observation(n,rate,&periodic,|i|source.mono(i),b)?{
            b.charge((extent as u64).checked_mul(48).ok_or("E_LIMIT: vocal effort application")?,0)?;
            for k in 0..4{
                if offsets[k].is_null(){continue}
                let target=offsets[k].as_f64().filter(|v|v.is_finite()&&v.abs()<=20.).ok_or("E_NUMERIC: vocal effort offset")?;
                effort_delta[k]=(target-(observed.targets[1][k]-observed.targets[0][k])).clamp(-0.69,0.69);
            }
            effort_location=location;
        }
        }
    }
    let params=model[if conditional{"periodicTarget"}else if vocal{"target"}else{"offset"}].as_array().filter(|a|a.len()==4).ok_or("E_TYPE: four band law")?;
    let mut gains=[1.;4];
    for k in 0..4{
        if vocal&&params[k].is_null(){continue}
        let delta=params[k].as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: acoustic parameter")?-current[k];
        gains[k]=libm::exp(gain*delta.clamp(-0.69,0.69));
    }
    if !vocal&&calibration::enabled(model)?&&gain!=0.&&params.iter().any(|v|v.as_f64().is_some_and(|x|x!=0.)){
        // Observe the *new* instrument mixture before its gains are altered.
        // No original recording, phase, or melody participates in this law.
        let separate=model["spectralPolicy"]==calibration::ENERGY_POLICY&&channels>1;
        let extra=if separate{(channels as u64).checked_mul(calibration::EXTRA_STEREO_WORK).ok_or("E_LIMIT: separate channel energy")?}else{0};
        let amount=(n as u64).checked_mul(calibration::WORK_PER_FRAME+extra).and_then(|x|x.checked_add(calibration::SOLVE_WORK)).ok_or("E_LIMIT: relative spectral calibration")?;
        {
            b.charge(amount,0)?;
            let source=Planar{values:values.as_slice(),frames:n,channels};
            let mut observed=calibration::Observer::new(rate);
            let mut individual=calibration::WavePower::default();
            let mut filters=if separate{(0..channels).map(|_|split(rate)).collect::<Vec<_>>()}else{Vec::new()};
            for i in 0..n{
                if i%4096==0{b.check()?}observed.push(source.mono(i)?);
                for(ch,filter)in filters.iter_mut().enumerate(){
                    individual.add(filter(source.values[ch*n+i].as_f64().ok_or("E_TYPE: separate channel energy")?));
                }
            }
            gains=observed.finish().choose_owned(params,gain,model,separate.then_some(&individual))?;
        }
    }
    if gain==0.{return Ok(tensor)}
    if let Some(mut response)=colour{
        // Frame-major only for the new law. The exact mono observation is
        // made before any channel changes, without caching a second take.
        let mut filters=(0..channels).map(|_|split(rate)).collect::<Vec<_>>();
        let mut clock=tail_clock(&levels,rate);
        for i in 0..n{
            if i%2048==0{b.check()?}
            let mono=Planar{values:values.as_slice(),frames:n,channels}.mono(i)?;
            let modulation=response.sample(mono);
            let scale=transfer_scale(i,rate,&levels,exponent,attack,if release==0.{0.}else{release*clock(i)});
            for (ch,filter) in filters.iter_mut().enumerate(){
                let x=&mut values[ch*n+i];
                let bands=filter(x.as_f64().ok_or("E_TYPE: audio")?);
                let result=scale*(0..4).map(|k|bands[k]*gains[k]*modulation[k]).sum::<f64>();
                *x=json!(result as f32);
            }
        }
        if !vocal{space::apply(values,n,channels,model,gain,b)?;}
        return Ok(tensor)
    }
    let effort_gains=effort_location.iter().map(|&q|std::array::from_fn::<_,4,_>(|k|
        libm::exp(gain*(q-0.5)*effort_delta[k]))).collect::<Vec<_>>();
    let step=(rate/100) as f64;
    for channel in values.chunks_exact_mut(n){
        let mut filter=split(rate);
        let mut fine_filter=(fine_gain.is_some()||!register_gains.is_empty()).then(||resonance::filter(rate));
        let mut clock=tail_clock(&levels,rate);
        for (i,x) in channel.iter_mut().enumerate(){
            if i%4096==0{b.check()?}
            let dry=x.as_f64().ok_or("E_TYPE: audio")?;
            let mut y=filter(dry);
            if let Some(response)=fine_filter.as_mut(){
                let sub=response(dry);
                let register=if register_gains.is_empty(){None}else{
                    let t=((i as f64+0.5)/step-0.5).clamp(0.,(register_gains.len()-1)as f64);
                    let j=t as usize;let u=t-j as f64;
                    Some(std::array::from_fn::<_,12,_>(|k|register_gains[j][k]*(1.-u)+register_gains[(j+1).min(register_gains.len()-1)][k]*u))
                };
                for k in 0..12{let gain=fine_gain.as_ref().map_or(1.,|v|v[k])*register.as_ref().map_or(1.,|v|v[k]);y[k/3]+=sub[k]*(gain-1.);}
            }
            let scale=transfer_scale(i,rate,&levels,exponent,attack,if release==0.{0.}else{release*clock(i)});
            let wet=if effort_gains.is_empty(){
                scale*y.iter().zip(gains).map(|(a,g)|a*g).sum::<f64>()
            }else{
                let t=((i as f64+0.5)/step-0.5).clamp(0.,(effort_gains.len()-1)as f64);
                let j=t as usize;let u=t-j as f64;
                let a=effort_gains[j];let z=effort_gains[(j+1).min(effort_gains.len()-1)];
                // Geometric-centred gain: only the difference between
                // quieter and stronger voiced timbres is corrected. The
                // original timing and pitch path are not resynthesized.
                scale*(0..4).map(|k|y[k]*gains[k]*(a[k]*(1.-u)+z[k]*u)).sum::<f64>()
            };
            let result=if vocal{
                let t=((i as f64+0.5)/step-0.5).clamp(0.,(periodic.len()-1)as f64);
                let j=t as usize;let u=t-j as f64;
                let voiced=periodic[j]*(1.-u)+periodic[(j+1).min(periodic.len()-1)]*u;
                let dry=x.as_f64().ok_or("E_TYPE: vocal sample")?;
                let shift=(wet-dry)*if conditional{((voiced-0.5)*2.).clamp(0.,1.)}else{0.12+0.88*voiced};
                let room=if shift>0.{1.-dry}else{1.+dry};
                let fraction=if shift.abs()>room.max(0.)*0.75{
                    let cap=room.max(0.);
                    (cap*0.75+0.25*cap*libm::tanh((shift.abs()-0.75*cap)/(0.25*cap+1e-12)))/(shift.abs()+1e-14)
                }else{1.};
                dry+shift*fraction
            }else{wet};
            *x=json!(result as f32);
        }
    }
    if !vocal{space::apply(values,n,channels,model,gain,b)?;}
    Ok(tensor)
}

#[cfg(test)]
mod transient_tests{
    use super::*;

    #[test]
    fn relative_artist_reference_keeps_long_form_contrast(){
        // Two stationary independently generated sections. Local-only
        // contour normalization would make both 0 dB relative to themselves.
        let quiet=0.01;let strong=0.09;
        let combined=relative_reference(strong,100,Some((quiet*100.,100)));
        assert!((combined-0.05).abs()<1e-12);
        assert!(0.5*libm::log(strong/combined)>0.2);
        assert_eq!(relative_reference(strong,100,None),strong);
        assert_eq!(relative_reference(0.,100,Some((9.,100))),0.);
    }
    #[test]
    fn bounded_planar_observations_preserve_fold_order_and_partial_hops(){
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:300_000_000,..Default::default()},&cancel);
        let frames=1_823;
        let signal=(0..frames*2).map(|i|json!((i as f64*0.032).sin()*0.71)).collect::<Vec<_>>();
        let mono=(0..frames).map(|i|signal[i].as_f64().unwrap()/2.+signal[i+frames].as_f64().unwrap()/2.).collect::<Vec<_>>();
        let source=Planar{values:&signal,frames,channels:2};
        for rate in [8_000,11_025,16_000,44_100,192_000]{
            let hop=rate as usize/100;
            let (bands,_)=source.survey(rate,true,false,&mut b).unwrap();
            assert_eq!(bands,measure(&mono,rate,&mut b).unwrap());
            assert_eq!(source.survey(rate,false,true,&mut b).unwrap().1,contour(&mono,rate));
            let support=voicing(&source,rate,&mut b).unwrap();
            assert_eq!(support.len(),frames.div_ceil(hop));
            for (k,&value) in support.iter().enumerate(){
                // An independently cut three-hop neighbourhood must yield
                // the same middle support as the corresponding full stream.
                if k==0{continue}
                let lo=(k-1)*hop;let hi=((k+2)*hop).min(frames);
                let clip=mono[lo..hi].iter().map(|v|json!(v)).collect::<Vec<_>>();
                let local=Planar{values:&clip,frames:hi-lo,channels:1};
                assert_eq!(value,voicing(&local,rate,&mut b).unwrap()[1]);
            }
        }
    }
    #[test]
    fn acoustic_admission_charges_a_full_clock_and_only_live_frame_context(){
        let frames=(1usize<<24)+1;
        assert_eq!(scratch(frames,16_000,false,false).unwrap(),65536);
        assert_eq!(scratch(frames,16_000,false,true).unwrap(),65536+8*(frames/160)as u64);
        assert_eq!(scratch(frames,16_000,true,false).unwrap(),65536+8*(480+frames.div_ceil(160))as u64);
    }

    #[test]
    fn release_detector_observes_new_tails_and_resets_on_silence(){
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let shape=[0.,-0.25,-0.5,-0.75,-1.,-5.,-2.].repeat(4);
        assert!(release_spread(&shape,16_000,&mut b).unwrap().unwrap()>0.5);
        assert_eq!(release_spread(&shape[..14],16_000,&mut b).unwrap(),None);
        assert_eq!(release_spread(&[0.,-0.5,0.].repeat(12),16_000,&mut b).unwrap(),None);
        let mut cursor=tail_clock(&shape,16_000);
        for (k,drop) in releases(&shape,16_000).enumerate(){
            // The two adjacent samples straddle the centre of hop k.
            let expected=cursor(k*160+79)*0.5+cursor(k*160+80)*0.5;
            assert!((drop-expected).abs()<0.01);
            if matches!(k%7,0|5|6){assert_eq!(drop,0.);}
        }
        assert_eq!(release_exponent(&json!({})).unwrap(),0.);
        assert!(release_exponent(&json!({"releaseExponent":-0.51})).is_err());
        assert!(transfer_scale(640,16_000,&shape,0.,0.,0.2)<1.);
    }
    #[test]
    fn a_release_gain_requires_common_pair_direction_and_preserved_observations(){
        let mut evidence=[[Some(0.25),Some(0.3125)];3];
        let candidates=|tails:&[[Option<f64>;2]]|
            proposals(&[[0.;4];3],&[[None;2];3],None,Some(tails),&Value::Null).unwrap().0;
        evidence[2][1]=Some(0.375);
        assert_eq!(candidates(&evidence)[3].1["releaseExponent"],json!(0.25));
        evidence[1][1]=Some(0.125);
        assert_eq!(candidates(&evidence).len(),3);
        assert!(!comparison((0.01,None,None,None),(0.02,None,None,Some(0.2))).0);
        assert!(!comparison((0.01,None,None,Some(0.3)),(0.02,None,None,Some(0.2))).0);
    }

    #[test]
    fn previously_measured_response_is_a_gate_not_a_caption(){
        let make=||(0..4).map(|_|(0.,json!({"offset":[0,0,0,0],"levelExponent":0}))).collect();
        let old=(0.08,Some(0.12),Some(0.15),None);
        let base=(0.15,Some(0.18),Some(0.25),None);
        let partial=(0.03,Some(0.13),Some(0.14),None);
        let lost=(0.01,Some(0.10),None,None);
        assert!(choose(make(),vec![base,partial,lost,old],json!({}),&[],true,true,None).is_err());
        let (_,report)=choose(make(),vec![base,partial,old,old],json!({}),&[],true,true,None).unwrap();
        assert_eq!(report["selected"],2);
        assert_eq!(report["alternatives"][1]["preservesPrevious"],false);
        assert_eq!(report["alternatives"][2]["preservesPrevious"],true);
        assert_eq!(report["alternatives"][2]["improvesPrevious"],false);
        assert!(rank((1.,Some(0.5),None,None))<rank((1.,None,None,None)));
    }

    #[test]
    fn onset_is_a_transfer_law_not_a_fixed_timeline(){
        let levels=[-2.,0.,0.,0.];
        assert_eq!(onset(&levels,0),0.);
        assert_eq!(onset(&levels,1),1.5);
        assert_eq!(onset(&[0.,-1.],1),0.);
        assert_eq!(onset(&[-6.,-5.],1),0.);
        assert_eq!(attack_spread(&[0.;32]),None);
        assert_eq!(attack_spread(&[-0.25,0.].repeat(8)),Some(0.25));
        assert_eq!(transfer_scale(240,16000,&levels,0.,0.,0.),1.);
        assert!(transfer_scale(240,16000,&levels,0.,0.3,0.)>1.);
        assert_eq!(transfer_scale(561,16000,&levels,0.,0.3,0.),1.);
        assert!(transfer_scale(561,16000,&[0.,0.,-2.,0.],0.,0.3,0.)>1.);
        assert_eq!(attack_exponent(&json!({})).unwrap(),0.);
        assert!(attack_exponent(&json!({"attackExponent":0.51})).is_err());
    }

    #[test]
    fn attack_is_fit_from_teaching_pairs_only_and_requires_agreement(){
        let mut attacks=[[Some(0.25),Some(0.3125)];3];
        let propose=|rows:&[[Option<f64>;2]]|{
            proposals(&[[0.;4];3],&[[None;2];3],Some(rows),None,&Value::Null).unwrap().0
        };
        attacks[2][1]=Some(0.375);
        let variants=propose(&attacks);
        assert_eq!(variants.len(),6);
        assert_eq!(variants[3].1["attackExponent"],json!(0.25));
        attacks[2][1]=Some(0.125);
        assert_eq!(propose(&attacks).len(),3);
        attacks[2][1]=None;
        assert_eq!(propose(&attacks).len(),3);
    }

    #[test]
    fn spectral_wins_cannot_hide_measured_onset_regressions_or_loss_of_evidence(){
        let proposals=(0..4).map(|_|(0.,json!({"offset":[0,0,0,0],"levelExponent":0}))).collect();
        let errors=vec![(0.1,Some(0.25),Some(0.2),None),(0.01,Some(0.24),Some(0.3),None),
            (0.02,Some(0.2),None,None),(0.1,Some(0.25),Some(0.15),None)];
        let (_,report)=choose(proposals,errors,json!({}),&[],false,true,None).unwrap();
        assert_eq!(report["selected"],3);
        assert_eq!(report["alternatives"][1]["admissible"],false);
        assert_eq!(report["alternatives"][2]["admissible"],false);
    }
}
