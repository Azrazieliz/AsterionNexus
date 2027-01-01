//! An acquired score head may learn from already authored, independently
//! supplied ensemble events on the same clock. These are CONTEXT, not the
//! target score, not a harmonizer, and not an independent quality certificate.
//! The field is only invoked on future editions actually acquired with this
//! typed, owner-approved supervision. Prior monophonic editions stay intact.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(crate) const POLICY:&str="asterion.voice-acquired-ensemble-context/1";

fn exact(v:&Value,keys:&[&str])->bool{v.as_object().is_some_and(|o|o.len()==keys.len()&&keys.iter().all(|k|o.contains_key(*k)))}
fn uint(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_EVIDENCE: integral ensemble time")?)?)}
fn time(v:&Value,rate:usize)->Result<usize>{
    if !exact(v,&["numerator","denominator"]){return Err("E_EVIDENCE: exact ensemble score clock".into())}
    let n=uint(&v["numerator"])? as u128*rate as u128;let d=uint(&v["denominator"])? as u128;
    if d==0||n%d!=0{return Err("E_CLOCK: ensemble sub-sample event".into())}Ok(usize::try_from(n/d)?)
}
fn hz(v:&Value,rate:usize)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&*v>=1.&&*v<rate as f64/2.).ok_or_else(||"E_EVIDENCE: ensemble event frequency".into())}
fn unit(v:&Value)->bool{v.as_f64().is_some_and(|v|v.is_finite()&&(0.0..=1.0).contains(&v))}
/// Lossless relevant projection of an independently authored score. No
/// transposition, quantization, inferred beat grid or invented accompaniment.
pub(crate) fn project_score(score:&Value,rate:usize,cap:usize,maximum:usize)->Result<Value>{
    if score["kind"]!="singing"{return Err("E_EVIDENCE: ensemble source must be a score".into())}
    let rows=score["notes"].as_array().filter(|r|!r.is_empty()&&r.len()<=cap).ok_or("E_EVIDENCE: ensemble source notes")?;
    let mut events=Vec::new();let mut end=0;
    for n in rows {
        let start=time(&n["start"],rate)?;let frames=time(&n["duration"],rate)?;let pitch=hz(&n["frequency_hz"],rate)?;
        let last=start.checked_add(frames).ok_or("E_LIMIT: ensemble source clock")?;
        if frames==0||start<end||last>maximum||!unit(&n["effort"])||!unit(&n["dynamics"]){return Err("E_EVIDENCE: ensemble source interval".into())}
        end=last;events.push(json!([start,end,pitch,n["effort"],n["dynamics"]]));
    }
    Ok(json!({"sampleRate":rate,"frames":end,"tracks":[{"role":"vocal","events":events}]}))
}
fn event_pitch_clock(v:&Value)->Result<(usize,usize,f64)>{
    let e=v.as_array().filter(|r|r.len()==5).ok_or("E_EVIDENCE: exact ensemble event fields")?;
    Ok((uint(&e[0])?,uint(&e[1])?,e[2].as_f64().ok_or("E_EVIDENCE: ensemble event pitch")?))
}
/// Validates future supervision / production conditioning. Multiple vocal or
/// instrumental parts are allowed; polyphonic instrumental events may
/// overlap. The signed encoder byte capacity remains the only memory limit.
pub(crate) fn context(v:&Value,rate:usize,cap:usize,maximum:usize)->Result<usize>{
    if !exact(v,&["sampleRate","frames","tracks"])||uint(&v["sampleRate"])?!=rate||rate==0{return Err("E_EVIDENCE: ensemble context clock".into())}
    let frames=uint(&v["frames"])?;if frames==0||frames>maximum{return Err("E_CAPACITY: ensemble context extent".into())}
    let tracks=v["tracks"].as_array().filter(|v|!v.is_empty()&&v.len()<=cap).ok_or("E_EVIDENCE: ensemble context tracks")?;
    let mut total=0usize;
    for track in tracks{
        if !exact(track,&["role","events"])||!matches!(track["role"].as_str(),Some("vocal"|"instrumental")){return Err("E_EVIDENCE: ensemble track role".into())}
        let events=track["events"].as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: ensemble context events")?;
        total=total.checked_add(events.len()).ok_or("E_LIMIT: ensemble source events")?;if total>cap{return Err("E_CAPACITY: ensemble context event extent".into())}
        let(mut previous,mut end)=(0,0);
        for event in events{
            let(a,z,_)=event_pitch_clock(event)?;let e=event.as_array().unwrap();hz(&e[2],rate)?;
            if a<previous||a>=z||z>frames||track["role"]=="vocal"&&a<end||!unit(&e[3])||!unit(&e[4]){return Err("E_EVIDENCE: invalid ensemble context event".into())}
            previous=a;end=z;
        }
    }
    Ok(frames)
}
/// The target must cover the same actual clock with an independently
/// authored part. Reject a coincident identical trajectory even if dynamics
/// differ; require some simultaneous differently pitched evidence. No
/// constraint on semitone classes, register transitions or style is imposed.
pub(crate) fn independent_target(peer:&Value,score:&Value,rate:usize,cap:usize,maximum:usize)->Result<()> {
    let frames=context(peer,rate,cap,maximum)?;
    let target=project_score(score,rate,cap,maximum)?;
    if uint(&target["frames"])?!=frames{return Err("E_CLOCK: independently authored ensemble target extent".into())}
    let target=target["tracks"][0]["events"].as_array().unwrap().iter().map(event_pitch_clock).collect::<Result<Vec<_>>>()?;
    let mut distinct=false;
    for track in peer["tracks"].as_array().unwrap(){
        let events=track["events"].as_array().unwrap().iter().map(event_pitch_clock).collect::<Result<Vec<_>>>()?;
        if target==events{return Err("E_EVIDENCE: projected ensemble context leaks the target".into())}
        // Count actual overlapping intervals, not a frequency histogram.
        for &(a,z,h) in &target{for &(u,v,p) in &events{
            distinct|=a.max(u)<z.min(v)&&(libm::log2(h/p)).abs()>1e-8;
        }}
    }
    if !distinct{return Err("E_EVIDENCE: ensemble target lacks independent overlapping pitch material".into())}Ok(())
}
/// Exact signed supervision controls capability advertisement. Source
/// acquisition already validates the same literal score/context bytes;
/// revalidate here and retain the actual enrolled annotation digest.
pub(crate) fn admitted(src:&Value)->Result<Option<String>>{
    if src["voiceSingingPlanner"]!="asterion.voice-acquired-original-singing-plan/1"{return Ok(None)}
    let Some(rows)=src["ownedAssets"]["initialVoice"]["observations"].as_object()else{return Ok(None)};
    let mut selected=Vec::<String>::new();
    for (digest,raw) in rows.iter().filter_map(|(k,v)|v.as_str().map(|s|(k,s))){
        if !raw.contains("\"component\":\"singing-score\""){continue}
        let row:Value=serde_json::from_str(raw)?;
        if row["component"]!="singing-score"||row["captured_context"].get("ensembleContext").is_none(){continue}
        if format!("{:x}",Sha256::digest(raw.as_bytes()))!=*digest{return Err("E_INTEGRITY: exact acquired ensemble annotation".into())}
        let rate=uint(&src["ownedArchitecture"]["sample_rate"])?;let cap=uint(&src["voiceProfile"]["phone_capacity"])?;let maximum=uint(&src["voiceProfile"]["extent"][0])?;
        independent_target(&row["captured_context"]["ensembleContext"],&row["value"],rate,cap,maximum)?;
        selected.push(digest.clone());
    }
    // Retain the previous exact single-observation identity. Further
    // independent validated training observations contribute to a stable
    // set commitment, rather than being rejected as a second annotation.
    selected.sort_unstable();
    Ok(match selected.len(){
        0=>None,1=>selected.pop(),_=>{
            let mut h=Sha256::new();h.update(b"asterion.voice-ensemble-annotation-set/1");
            h.update((selected.len()as u64).to_le_bytes());
            for digest in selected{h.update(digest.as_bytes());}
            Some(format!("{:x}",h.finalize()))
        }
    })
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn cumulative_ensemble_admission_keeps_single_receipts_and_rejects_leaked_targets()->Result<()>{
        let score=|f:f64|json!({"kind":"singing","notes":[{"start":{"numerator":0,"denominator":1},"duration":{"numerator":1,"denominator":100},"frequency_hz":f,"effort":0.2,"dynamics":0.3}]});
        let record=|a:f64,b:f64|->Result<(String,String)>{
            let raw=serde_json::to_string(&json!({"component":"singing-score","captured_context":{"ensembleContext":project_score(&score(a),48000,8,48000)?},"value":score(b)}))?;
            Ok((format!("{:x}",Sha256::digest(raw.as_bytes())),raw))
        };
        let(a,raw)=record(177.3,219.8)?;let(b,second)=record(188.4,238.1)?;
        let mut source=json!({"voiceSingingPlanner":"asterion.voice-acquired-original-singing-plan/1","ownedArchitecture":{"sample_rate":48000},"voiceProfile":{"phone_capacity":8,"extent":[48000]},"ownedAssets":{"initialVoice":{"observations":{}}}});
        let path=&mut source["ownedAssets"]["initialVoice"]["observations"];path[&a]=json!(raw);
        assert_eq!(admitted(&source)?,Some(a.clone()));
        source["ownedAssets"]["initialVoice"]["observations"][&b]=json!(second);
        let committed=admitted(&source)?.unwrap();assert_ne!(committed,a);assert_ne!(committed,b);assert_eq!(committed,admitted(&source)?.unwrap());
        let(c,leaked)=record(219.8,219.8)?;source["ownedAssets"]["initialVoice"]["observations"][&c]=json!(leaked);
        assert!(admitted(&source).is_err());Ok(())
    }
    #[test]fn arbitrary_continuous_pitch_and_exact_clock_context_is_not_target() -> Result<()>{
        // Scalar structural fixtures only. No audio or composition.
        let score=|f:f64|json!({"kind":"singing","notes":[{"start":{"numerator":0,"denominator":1},"duration":{"numerator":1,"denominator":100},"frequency_hz":f,"effort":0.2,"dynamics":0.3}]});
        let p=project_score(&score(182.21),48000,8,48000)?;
        independent_target(&p,&score(211.19),48000,8,48000)?;
        assert!(independent_target(&p,&score(182.21),48000,8,48000).is_err());
        let mut bad=p.clone();bad["tracks"][0]["events"][0][1]=json!(481);assert!(context(&bad,48000,8,48000).is_err());
        Ok(())
    }
}
