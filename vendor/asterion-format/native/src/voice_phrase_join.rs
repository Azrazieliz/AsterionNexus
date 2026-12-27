//! Actual PCM boundary continuity. Compare discontinuities against the
//! neighbouring short-time derivative scale, not the pitch, emotional
//! intensity or lexical content of the prior speaker. Only two endpoints
//! and aggregate derivative energy survive each delivered phrase; no raw
//! audio is replayed and no time, notes or generated samples are edited.
use super::{json,Value,Result,Budget};
pub(super) const POLICY:&str="asterion.voice-measured-phrase-join/1";
const SCALE:f64=8388608.;
#[derive(Clone)]pub(super) struct Tail{channels:usize,frames:usize,pcm:String,rows:Vec<[i64;3]>}
fn code(x:i64)->Result<i64>{if !(-8388608..8388608).contains(&x){return Err("E_RANGE: actual Voice join PCM24".into())}Ok(x)}
fn window(rate:u32,frames:usize)->usize{(rate as usize/100).max(2).min(frames)}
fn moments(frames:usize,channels:usize,start:usize,count:usize,mut sample:impl FnMut(usize)->Result<i64>,b:&mut Budget<'_>)->Result<Vec<[i64;3]>>{
    if !(1..=8).contains(&channels)||count==0||start.checked_add(count).is_none_or(|n|n>frames){return Err("E_CLOCK: actual Voice join support".into())}
    b.charge((count as u64).checked_mul(channels as u64*12).ok_or("E_LIMIT: Voice join observation")?,0)?;
    let mut rows=Vec::with_capacity(channels);
    for ch in 0..channels{
        let mut prior=code(sample(start*channels+ch)?)?;let mut previous=prior;let mut sum=0i64;
        for i in start+1..start+count{
            let value=code(sample(i*channels+ch)?)?;let delta=value-prior;
            sum=sum.checked_add(delta.checked_mul(delta).ok_or("E_LIMIT: Voice join derivative")?).ok_or("E_LIMIT: Voice join derivative energy")?;
            previous=prior;prior=value;
        }
        rows.push([prior,previous,sum]);
    }
    Ok(rows)
}
pub(super) fn tail(rate:u32,frames:usize,channels:usize,pcm:&str,sample:impl FnMut(usize)->Result<i64>,b:&mut Budget<'_>)->Result<Value>{
    let count=window(rate,frames);
    let rows=moments(frames,channels,frames-count,count,sample,b)?;
    Ok(json!({"policy":POLICY,"channels":channels,"windowFrames":count,"pcmSha256":pcm,"moments":rows}))
}
pub(super) fn restore(value:&Value,rate:u32,frames:u64,pcm:&str)->Result<Tail>{
    let channels=usize::try_from(value["channels"].as_u64().filter(|n|(1..=8).contains(n)).ok_or("E_SHAPE: retained Voice join channels")?)?;
    let frames=window(rate,usize::try_from(frames)?);
    if frames==0||value["policy"]!=POLICY||value["windowFrames"]!=frames||value["pcmSha256"]!=pcm||value.as_object().is_none_or(|v|v.len()!=5){
        return Err("E_INTEGRITY: exact retained Voice join endpoint".into())
    }
    let array=value["moments"].as_array().filter(|v|v.len()==channels).ok_or("E_SHAPE: retained Voice join rows")?;
    let mut rows=Vec::new();
    for row in array{
        if row.as_array().is_none_or(|v|v.len()!=3){return Err("E_SHAPE: retained Voice join moment".into())}
        let last=code(row[0].as_i64().ok_or("E_TYPE: retained Voice endpoint")?)?;
        let prior=code(row[1].as_i64().ok_or("E_TYPE: retained Voice previous sample")?)?;
        let max=(frames.saturating_sub(1)as u64).checked_mul(16777215u64.pow(2)).ok_or("E_LIMIT: retained Voice derivative support")?;
        let power=row[2].as_u64().filter(|v|*v<=max).ok_or("E_RANGE: retained Voice derivative energy")?;
        if frames==1&&(last!=prior||power!=0)||frames>1&&((last-prior)*(last-prior))as u64>power{return Err("E_EVIDENCE: retained Voice endpoint derivative".into())}
        rows.push([last,prior,i64::try_from(power)?]);
    }
    Ok(Tail{channels,frames,pcm:pcm.into(),rows})
}
pub(super) fn score(previous:Option<&Tail>,pause:u64,rate:u32,frames:usize,channels:usize,wav:&str,mut sample:impl FnMut(usize)->Result<i64>,b:&mut Budget<'_>)->Result<Value>{
    if previous.is_some_and(|p|p.channels!=channels){return Err("E_INTEGRITY: previous Voice join channel layout changed".into())}
    let count=window(rate,frames);
    let rows=moments(frames,channels,0,count,&mut sample,b)?;
    let direct=previous.is_some()&&pause==0;
    let mut errors=Vec::with_capacity(channels);let mut jumps=Vec::with_capacity(channels);
    for (ch,row) in rows.iter().enumerate(){
        let first=code(sample(ch)?)? as f64;
        let (last,old_power,old_pairs)=if direct{
            let prior=previous.unwrap();(prior.rows[ch][0]as f64,prior.rows[ch][2]as f64,prior.frames.saturating_sub(1))
        }else{(0.,0.,0)};
        let pairs=old_pairs+count.saturating_sub(1);
        let derivative=libm::sqrt((old_power+row[2]as f64)/(pairs.max(1)as f64));
        // Four local RMS derivatives represent a short transient genuinely
        // present on either side. A click is the *excess* sample jump beyond
        // that observed scale, with a small absolute PCM noise floor.
        let jump=(first-last).abs()/SCALE;
        let excess=((first-last).abs()-(4.*derivative).max(SCALE*0.005)).max(0.)/SCALE;
        errors.push(excess*excess);jumps.push(jump);
    }
    let error=errors.iter().sum::<f64>()/channels as f64;
    Ok(json!({"policy":POLICY,"mode":if direct{"direct"}else if previous.is_some(){"after-pause"}else{"start"},
        "priorPcmSha256":previous.map(|v|&v.pcm),"pauseFrames":pause,"sampleRate":rate,"channels":channels,
        "windowFrames":count,"wavSha256":wav,"channelErrors":errors,"channelJumps":jumps,"error":error,
        "claimsIntelligibility":false,"claimsIdentity":false}))
}
pub(super) fn comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
    let (Some(a),Some(z))=(a,z)else{return(a.is_none(),false)};
    if a["policy"]!=POLICY||z["policy"]!=POLICY||["mode","priorPcmSha256","pauseFrames","sampleRate","channels","windowFrames"].iter().any(|k|a[*k]!=z[*k]){
        return(false,false)
    }
    let Some((before,after))=a["channelErrors"].as_array().zip(z["channelErrors"].as_array())else{return(false,false)};
    let Some((jumps,next_jumps))=a["channelJumps"].as_array().zip(z["channelJumps"].as_array())else{return(false,false)};
    if before.len()!=after.len()||before.len()!=jumps.len()||before.len()!=next_jumps.len(){return(false,false)}
    // Increasing the new phrase's derivative scale alone may hide a click
    // numerically. Require the actual step to also remain nonregressive
    // on every abnormal channel; do not police already-normal transients.
    let mut safe=true;let mut raw_improved=false;
    for i in 0..before.len(){
        let (Some(x),Some(y),Some(j),Some(k))=(before[i].as_f64(),after[i].as_f64(),jumps[i].as_f64(),next_jumps[i].as_f64())else{return(false,false)};
        safe&=y<=x+1e-10&&((x<=1e-10&&y<=1e-10)||k<=j+1e-9);
        raw_improved|=x>1e-10&&k+1e-9<j;
    }
    let better=safe&&raw_improved&&a["error"].as_f64().zip(z["error"].as_f64()).is_some_and(|(a,z)|z+1e-9<a);
    (safe,better)
}

#[cfg(test)]mod tests{
 use super::*;
 #[test]fn actual_prior_boundary_changes_candidate_preference_without_replaying_or_editing_audio()->Result<()>{
    let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
    let prior=vec![2_000_000i64;120];let pcm="a".repeat(64);
    let state=tail(16000,prior.len(),1,&pcm,|i|Ok(prior[i]),&mut b)?;
    let state=restore(&state,16000,prior.len()as u64,&pcm)?;
    let bad=vec![0i64;120];let good=vec![2_000_000i64;120];
    let a=score(Some(&state),0,16000,120,1,&"b".repeat(64),|i|Ok(bad[i]),&mut b)?;
    let z=score(Some(&state),0,16000,120,1,&"c".repeat(64),|i|Ok(good[i]),&mut b)?;
    assert_eq!(comparison(Some(&a),Some(&z)),(true,true));
    assert_eq!(z["error"],0.);assert!(a["error"].as_f64().unwrap()>0.04);
    let paused_a=score(Some(&state),200,16000,120,1,&"b".repeat(64),|i|Ok(bad[i]),&mut b)?;
    let paused_z=score(Some(&state),200,16000,120,1,&"c".repeat(64),|i|Ok(good[i]),&mut b)?;
    assert_eq!(comparison(Some(&paused_z),Some(&paused_a)),(true,true));
    let mut gamed=a.clone();gamed["channelErrors"][0]=json!(0.);gamed["error"]=json!(0.);
    assert_eq!(comparison(Some(&a),Some(&gamed)),(true,false));
    assert_eq!(comparison(Some(&paused_a),Some(&z)),(false,false));
    Ok(())
 }
}
