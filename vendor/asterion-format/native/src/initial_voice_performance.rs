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

/// The observation grid is not a voice pitch constraint. A poorly resolved
/// interval remains unresolved rather than becoming an invented frequency.
fn periodicity(x:&[f64],rate:usize,b:&mut Budget<'_>)->Result<(Option<f64>,f64)> {
    let factor=(rate/12000).max(1);let rate=rate as f64/factor as f64;
    let reduced=x.chunks_exact(factor).map(|row|row.iter().sum::<f64>()/factor as f64).collect::<Vec<_>>();
    let lo=(rate/1200.0).ceil() as usize;let hi=((rate/45.0) as usize).min(reduced.len()/2);
    if reduced.is_empty()||lo.max(1)>=hi{return Ok((None,0.0))}
    let mean=reduced.iter().sum::<f64>()/reduced.len() as f64;
    let lo=lo.max(1);
    b.charge((hi-lo+2) as u64*reduced.len() as u64*8,0)?;
    let mut previous=correlation(&reduced,lo,mean);let mut current=correlation(&reduced,lo+1,mean);
    let mut best=0.0f64;
    for lag in lo+1..hi{
        let next=correlation(&reduced,lag+1,mean);best=best.max(current);
        if current>=0.82&&current>=previous&&current>next{
            // Parabolic refinement is limited to the actually observed local
            // correlation peak. No interpolation outside the sample clock.
            let denom=previous-2.0*current+next;let delta=if denom.abs()>1e-12{(0.5*(previous-next)/denom).clamp(-0.5,0.5)}else{0.0};
            return Ok((Some(rate/(lag as f64+delta)),current));
        }
        previous=current;current=next;
    }
    Ok((None,best.max(0.0)))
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
    if source["voiceProfile"]["id"]!="nexus.voice.library48k.v2"||source["ownedArchitecture"]["context_width"]!=8{return Err("E_MODEL: observed Voice performance feature profile".into())}
    let rate=48000usize;let frames=source["voiceProfile"]["extent"][0].as_u64().ok_or("E_MODEL: Voice observation extent")? as usize;
    let phones=source["voiceProfile"]["phone_capacity"].as_u64().ok_or("E_MODEL: Voice observation phone count")? as usize;
    let hop=source["ownedAssets"]["acoustic_hop_samples"].as_f64().filter(|x|*x>0.0).ok_or("E_MODEL: observed Voice hop")?;
    if frames!=rate||phones!=32||media["shape"]!=json!([1,1,frames]){return Err("E_MODEL: exact observed mono Voice recording".into())}
    let data=media["values"].as_array().filter(|v|v.len()==frames).ok_or("E_EVIDENCE: actual Voice recording samples")?;
    let fields=sample["fields"].as_object_mut().ok_or("E_EVIDENCE: compact performance fields")?;
    let read=|k:&str,i:usize|fields.get(k).and_then(|v|v["values"][i].as_f64()).filter(|x|x.is_finite()).ok_or("E_EVIDENCE: signed performance scalar");
    let mut duration=vec![0.0;phones];let mut hz=vec![0.0;phones];let mut valid=vec![0.0;phones];
    let mut note=vec![0.0;phones];let mut notes=vec![0.0;phones];let mut pitch_valid=vec![0.0;phones];let mut features=vec![0.0;phones*8];let mut mask=vec![0.0;phones*8];
    for i in 0..phones{
        b.check()?;
        if read("phones",i)?==0.0{continue}
        let a=(read("start",i)?*hop).round() as usize;let z=(read("end",i)?*hop).round() as usize;
        if a>=z||z>frames{return Err("E_EVIDENCE: observed Voice interval outside original".into())}
        let span=(z-a) as u64*16+8192;
        let (values,pitch)=b.with_memory_cap(b.limits.memory_bytes.checked_sub(span).ok_or("E_RESOURCE_EXHAUSTED: performance measure")?,|b|{
            let pcm=data[a..z].iter().map(|v|v.as_f64().ok_or("E_EVIDENCE: actual Voice scalar")).collect::<std::result::Result<Vec<_>,_>>()?;
            acoustic(&pcm,rate,b)
        })?;
        valid[i]=1.0;duration[i]=((z-a) as f64/hop).ln();
        features[i*8..i*8+8].copy_from_slice(&values);mask[i*8..i*8+8].fill(1.0);
        if pitch.is_none(){mask[i*8+7]=0.0;}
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
    if !pitch_valid.iter().any(|v|*v>0.0)||!notes.iter().any(|v|*v>0.0){return Err("E_EVIDENCE: selected sung source contains no resolved pitch aligned to an observed note".into())}
    fields.remove("start");fields.remove("end");fields.remove("note_hz");
    for (name,values) in [("log_duration",duration),("phone_valid",valid),("log_hz",hz),("pitch_valid",pitch_valid),("observed_log_note_ratio",note),("note_valid",notes)]{
        fields.insert(name.into(),json!({"shape":[1,phones],"dtype":"f32le","values":values}));
    }
    for(name,values)in [("acoustic",features),("acoustic_valid",mask)]{fields.insert(name.into(),json!({"shape":[1,phones,8],"dtype":"f32le","values":values}));}
    Ok(())
}
