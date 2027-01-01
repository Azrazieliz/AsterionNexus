//! Measured performance supervision from a source-bound actual recording.
//! A signed compact annotation supplies phonetic intervals, voicing, score
//! centre, effort and register. Those semantic observations are not guessed
//! from a waveform. Numerical timing, periodicity and features are automatic.
use super::super::{json,Budget,Result,Value};

fn correlation(x:&[f64],lag:usize,mean:f64)->f64 {
    let(mut aa,mut zz,mut az)=(0.0,0.0,0.0);
    for i in lag..x.len(){let a=x[i-lag]-mean;let z=x[i]-mean;aa+=a*a;zz+=z*z;az+=a*z;}
    if aa>0.0&&zz>0.0{(az/(aa*zz).sqrt()).clamp(-1.0,1.0)}else{0.0}
}

/// A short-time difference function with equal comparison support at every
/// lag. Cumulative-mean normalization avoids the shrinking-overlap bias and
/// strong octave errors of picking the first autocorrelation over a threshold.
fn pitch_frame(x:&[f64],rate:f64,b:&mut Budget<'_>)->Result<(Option<f64>,f64)>{
    let low=(rate/1200.0).ceil().max(2.0) as usize;
    let high=((rate/45.0).floor() as usize).min(x.len()/2);
    if high<=low+1{return Ok((None,0.0))}
    let support=x.len()-high;
    let mean=x.iter().sum::<f64>()/x.len() as f64;
    let energy=x.iter().map(|z|(z-mean).powi(2)).sum::<f64>();
    if energy<=1e-14*x.len() as f64{return Ok((None,0.0))}
    // Constant support, cumulative mean normalized squared differences.
    // Charge all comparisons, check cancellation during each lag.
    let mut curve=vec![1.0;high+1];let mut sum=0.0;
    for lag in 1..=high{
        b.charge(support as u64*4,0)?;
        let d=x[..support].iter().zip(&x[lag..lag+support]).map(|(a,z)|(a-z).powi(2)).sum::<f64>();
        sum+=d;curve[lag]=if sum>1e-20{d*lag as f64/sum}else{1.0};
    }
    let mut selected=None;let mut best=1.0f64;
    for lag in low..high{
        best=best.min(curve[lag]);
        if curve[lag]<=0.18&&curve[lag]<=curve[lag-1]&&curve[lag]<curve[lag+1]{
            selected=Some(lag);break;
        }
    }
    if let Some(lag)=selected{
        let(a,m,z)=(curve[lag-1],curve[lag],curve[lag+1]);
        let denom=a-2.0*m+z;
        let delta=if denom>1e-12{(0.5*(a-z)/denom).clamp(-0.5,0.5)}else{0.0};
        return Ok((Some(rate/(lag as f64+delta)),(1.0-m).clamp(0.0,1.0)))
    }
    Ok((None,(1.0-best).clamp(0.0,1.0)))
}

/// Estimate representative pitch over multiple short-time views of the actual
/// annotated interval rather than averaging an entire glide or vibrato into
/// an invented fundamental. Confidence is discounted by disagreement and
/// by unresolvable frames; transient/unvoiced material stays unobserved.
fn periodicity(x:&[f64],rate:usize,b:&mut Budget<'_>)->Result<(Option<f64>,f64)> {
    let factor=(rate/12000).max(1);let rate=rate as f64/factor as f64;
    b.charge(x.len() as u64*3,0)?;
    let reduced=x.chunks_exact(factor).map(|row|row.iter().sum::<f64>()/factor as f64).collect::<Vec<_>>();
    // 60 ms supports the lowest search lag twice; long phones are scanned
    // with 50% overlap. All windows remain within the original phone clock.
    let size=((rate*0.06).round() as usize).min(reduced.len());
    if size<4{return Ok((None,0.0))}
    let step=(size/2).max(1);let end=reduced.len()-size;
    let mut start=0usize;let mut candidates=Vec::new();let mut strength=0.0;let mut total=0usize;
    loop{
        let(p,q)=pitch_frame(&reduced[start..start+size],rate,b)?;
        total+=1;strength+=q;
        if let Some(hz)=p{candidates.push((hz,q));}
        if start==end{break;}start=(start+step).min(end);
    }
    if candidates.is_empty()||candidates.len()*2<total{return Ok((None,strength/total as f64))}
    candidates.sort_by(|a,z|a.0.total_cmp(&z.0));
    let mass=candidates.iter().map(|c|c.1).sum::<f64>();
    let mut acc=0.0;let mut median=candidates[0].0;
    for &(hz,q) in &candidates{acc+=q;if acc>=mass*0.5{median=hz;break;}}
    // Resolve only observations agreeing within a broad pitch trajectory.
    // This allows expressive movement without accepting competing octaves.
    let agreement=candidates.iter().filter(|(hz,_)|(hz/median).log2().abs()<=0.35).map(|c|c.1).sum::<f64>()/mass;
    let confidence=(strength/total as f64)*agreement;
    if agreement<0.7{return Ok((None,confidence))}
    Ok((Some(median),confidence))
}

fn acoustic(x:&[f64],rate:usize,b:&mut Budget<'_>)->Result<([f64;8],Option<f64>)>{
    if x.is_empty()||x.iter().any(|v|!v.is_finite()||v.abs()>1.0){return Err("E_EVIDENCE: finite observed Voice PCM interval".into())}
    b.charge(x.len() as u64*12,0)?;
    let n=x.len() as f64;let mean=x.iter().sum::<f64>()/n;let rms=(x.iter().map(|z|z*z).sum::<f64>()/n).sqrt();
    let peak=x.iter().map(|z|z.abs()).fold(0.0,f64::max);
    let zcr=x.windows(2).filter(|v|(v[0]>=mean)!=(v[1]>=mean)).count() as f64/(n-1.0).max(1.0);
    let lag1=if x.len()>1{correlation(x,1,mean)}else{0.0};
    let (hz,strength)=periodicity(x,rate,b)?;
    let split=x.len()/2;
    let envelope=if split>0{
        let a=(x[..split].iter().map(|z|z*z).sum::<f64>()/split as f64).sqrt();
        let z=(x[split..].iter().map(|z|z*z).sum::<f64>()/(x.len()-split) as f64).sqrt();z-a
    }else{0.0};
    Ok(([rms,peak,mean,zcr,lag1,strength,envelope,hz.unwrap_or(0.0)/(rate as f64/2.0)],hz))
}

pub(in super::super) fn derive(request:&Value,sample:&mut Value,media:&Value,b:&mut Budget<'_>)->Result<()> {
    let source=&request["proposal"]["architecture"]["source"];
    if source["voiceProfile"]["id"]!="nexus.voice.library48k.v2"{return Err("E_MODEL: observed Voice performance feature profile".into())}
    // Eight measured acoustic meanings are stable. Additional acquired
    // specialist coordinates remain unobserved rather than fake labels.
    let width=source["ownedArchitecture"]["context_width"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v>=8)
        .ok_or("E_MODEL: observed Voice feature projection")?;
    let rate=48000usize;let frames=source["voiceProfile"]["extent"][0].as_u64().ok_or("E_MODEL: Voice observation extent")? as usize;
    let phones=source["voiceProfile"]["phone_capacity"].as_u64().ok_or("E_MODEL: Voice observation phone count")? as usize;
    let hop=source["ownedAssets"]["acoustic_hop_samples"].as_f64().filter(|x|*x>0.0).ok_or("E_MODEL: observed Voice hop")?;
    if frames==0||phones==0||media["shape"]!=json!([1,1,frames]){return Err("E_MODEL: exact observed mono Voice recording".into())}
    let feature_count=phones.checked_mul(width).ok_or("E_LIMIT: observed Voice feature projection")?;
    let memory=(feature_count as u64).checked_mul(16).and_then(|v|v.checked_add((phones as u64).checked_mul(56)?))
        .ok_or("E_LIMIT: observed Voice feature workspace")?;
    if memory>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: observed Voice feature workspace".into());}
    let data=media["values"].as_array().filter(|v|v.len()==frames).ok_or("E_EVIDENCE: actual Voice recording samples")?;
    let spoken=super::spoken_flow::selected_performance(request,sample);
    let options=if spoken{Some(super::spoken_flow::verify_performance(request,b)?.ok_or("E_EVIDENCE: exact spoken performance support")?)}else{None};
    if spoken{super::spoken_flow::actual_frames(&sample["fields"],frames,hop)?;}
    let fields=sample["fields"].as_object_mut().ok_or("E_EVIDENCE: compact performance fields")?;
    if spoken{fields.remove("media_valid");}
    let read=|k:&str,i:usize|fields.get(k).and_then(|v|v["values"][i].as_f64()).filter(|x|x.is_finite()).ok_or("E_EVIDENCE: signed performance scalar");
    let mut duration=vec![0.0;phones];let mut hz=vec![0.0;phones];let mut valid=vec![0.0;phones];
    let mut note=vec![0.0;phones];let mut notes=vec![0.0;phones];let mut pitch_valid=vec![0.0;phones];let mut features=vec![0.0;feature_count];let mut mask=vec![0.0;feature_count];
    for i in 0..phones{
        b.check()?;
        if read("phones",i)?==0.0{continue}
        let a=(read("start",i)?*hop).round() as usize;let z=(read("end",i)?*hop).round() as usize;
        if a>=z||z>frames{return Err("E_EVIDENCE: observed Voice interval outside original".into())}
        let span=((z-a) as u64).checked_mul(16).and_then(|v|v.checked_add((width as u64).checked_mul(16)?)).and_then(|v|v.checked_add(8192))
            .ok_or("E_LIMIT: voiced measurement workspace")?;
        let (values,pitch,extra,range_valid)=b.with_memory_cap(b.limits.memory_bytes.checked_sub(span).and_then(|v|v.checked_sub(memory)).ok_or("E_RESOURCE_EXHAUSTED: performance measure")?,|b|{
            let pcm=data[a..z].iter().map(|v|v.as_f64().ok_or("E_EVIDENCE: actual Voice scalar")).collect::<std::result::Result<Vec<_>,_>>()?;
            let (mut values,mut pitch)=acoustic(&pcm,rate,b)?;
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let charge=|work|{
                b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: acquired Voice prosody work")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: acquired Voice prosody".into());}used.set(next);Ok(())
            };
            use crate::native_session::voice_phrase::prosody;
            let relative=source["voicePitchContour"]==prosody::RELATIVE_PITCH_POLICY;
            let mut range_valid=true;
            let extra=if relative{
                let (features,center,range)=prosody::project_relative_pitch(&pcm,width,rate as u32,read("voiced",i)?==1.0,&charge)?;
                if center.is_some(){pitch=center;}
                values[7]=range.unwrap_or(0.);range_valid=range.is_some();Ok(features)
            }else if source["voicePitchContour"]==prosody::PITCH_POLICY{
                prosody::project_pitch(&pcm,width,rate as u32,read("voiced",i)?==1.0,&charge)
            }else{prosody::project(&pcm,width,&charge)};
            let mut features=extra?;
            if source["voiceSpectralEnvelope"]==prosody::SPECTRAL_POLICY{
                prosody::spectral_envelope(&mut features,&pcm,width,rate as u32,b.limits.memory_bytes,&charge)?;
            }
            b.charge(used.get(),0)?;Ok((values,pitch,features,range_valid))
        })?;
        valid[i]=1.0;duration[i]=((z-a) as f64/hop).ln();
        features[i*width..i*width+8].copy_from_slice(&values);mask[i*width..i*width+8].fill(1.0);
        if pitch.is_none()||!range_valid{mask[i*width+7]=0.0;}
        for(j,v)in extra.into_iter().enumerate(){if let Some(value)=v{features[i*width+8+j]=value;mask[i*width+8+j]=1.0;}}
        if read("voiced",i)?==1.0{
            // Very short articulated intervals need not contain enough
            // cycles to resolve pitch. Keep their genuine voicing annotation,
            // but do not penalize the model against an invented f0.
            if let Some(f)=pitch{
                pitch_valid[i]=1.0;hz[i]=f.ln();let center=read("note_hz",i)?;
                if center>0.0{note[i]=(f/center).ln();notes[i]=1.0;}
            }
        }
    }
    // These are actual derived fit targets, not independent review or
    // inferred identities. Voicing/effort/register retain signed originals.
    if let Some((pitch,_))=options{
        if notes.iter().any(|v|*v>0.){return Err("E_EVIDENCE: spoken performance cannot acquire a note target".into())}
        if pitch&&!pitch_valid.iter().any(|v|*v>0.){return Err("E_INCONCLUSIVE: selected voiced spoken source has no physically resolved pitch; retain the prior edition or use separately supported source intervals".into())}
    }else{
        if !pitch_valid.iter().any(|v|*v>0.0)||!notes.iter().any(|v|*v>0.0){return Err("E_EVIDENCE: selected sung source contains no resolved pitch aligned to an observed note".into())}
        crate::native_session::voice_phrase::score_condition::apply(source,fields)?;
    }
    fields.remove("start");fields.remove("end");fields.remove("note_hz");
    for (name,values) in [("log_duration",duration),("phone_valid",valid),("log_hz",hz),("pitch_valid",pitch_valid),("observed_log_note_ratio",note),("note_valid",notes)]{
        if spoken&&matches!(name,"observed_log_note_ratio"|"note_valid"){continue}
        if options.is_some_and(|(pitch,_)|!pitch)&&matches!(name,"log_hz"|"pitch_valid"){continue}
        fields.insert(name.into(),json!({"shape":[1,phones],"dtype":"f32le","values":values}));
    }
    if options.is_some_and(|(_,register)|!register){fields.remove("register");}
    for(name,values)in [("acoustic",features),("acoustic_valid",mask)]{fields.insert(name.into(),json!({"shape":[1,phones,width],"dtype":"f32le","values":values}));}
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn short_time_periodicity_uses_actual_fundamental_not_dominant_second_harmonic()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let rate=48000;
        // Generic numeric oscillator fixture, not speech or a musical work.
        let pcm=(0..rate/5).map(|i|{
            let p=std::f64::consts::TAU*180.0*i as f64/rate as f64;
            0.28*p.sin()+0.58*(2.0*p).sin()
        }).collect::<Vec<_>>();
        let(p,q)=periodicity(&pcm,rate,&mut b)?;
        assert!((p.unwrap()-180.0).abs()<2.0);assert!(q>0.8);
        let(p,_)=periodicity(&vec![0.1;rate/10],rate,&mut b)?;
        assert!(p.is_none());
        Ok(())
    }
}
