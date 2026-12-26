//! Explicitly acquired long-form lexical context from actual preceding audio.
//! No pitch sequence, melody, title/artist, identifiable recording or score.
//! The native renderer learns to condition the next transition from the
//! preceding macro's actual broad acoustic relationships, with no raw replay.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Sha256,Digest};
use super::{arrangement_language,future_plan};
pub(crate) const POLICY:&str="asterion.sound-acoustic-macro-language/1";
fn valid_context(text:&str)->bool{
    const CLAUSES:&[&str]=&["very quiet","quiet","moderate level","high level","rising dynamics","falling dynamics","steady dynamics",
        "strong level contrast","frequent level rises","occasional level rises","rapid sample variation","smooth sample variation","narrow stereo difference","broad stereo difference"];
    let mut it=text.split(", ");text.len()<=96&&it.next()==Some("Sound")&&it.next().is_some_and(|s|CLAUSES[..4].contains(&s))&&it.next().is_some_and(|s|CLAUSES[4..7].contains(&s))&&it.all(|s|CLAUSES[7..].contains(&s))
}
pub(crate) fn prefix(history:&str,context:&str)->Result<String>{
    if !valid_context(context){return Err("E_EVIDENCE: actual previous Sound vocabulary".into())}
    Ok(format!("A:{context}\n{}",future_plan::macro_prefix(history)?))
}
pub(crate) fn condition(base:&str,context:&str)->Result<String>{
    if !valid_context(context){return Err("E_EVIDENCE: actual previous Sound vocabulary".into())}
    Ok(format!("A:{context}\n{base}"))
}
/// Exact actual previous macro PCM, aligned at the current stream clock.
/// All derived descriptors are non-invertible. PCM is used only for the
/// independent measurement and is not retained as model conditioning.
pub(crate) fn observed(raw:&[u8],rate:u64,channels:usize,position:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    let span=usize::try_from(future_plan::macro_frames(rate)?)?;let samples=span.checked_mul(channels).ok_or("E_LIMIT: preceding Sound macro span")?;
    if !(1..=2).contains(&channels)||position<span as u64||samples.checked_mul(3)!=Some(raw.len()){
        return Err("E_CLOCK: exact actual preceding Sound macro bytes".into());
    }
    let mut planar=vec![0f32;samples];
    for (i,p)in raw.chunks_exact(3).enumerate(){
        charge(8)?;let code=i32::from_le_bytes([p[0],p[1],p[2],if p[2]&0x80!=0{255}else{0}]);
        planar[(i%channels)*span+i/channels]=code as f32/8388608.;
    }
    let valid=vec![1.;samples];
    let context=arrangement_language::prior_context(&planar,&valid,channels,span,0,span,rate as usize,charge)?;
    if !valid_context(&context){return Err("E_INVARIANT: preceding Sound acoustic vocabulary".into())}
    Ok(json!({"policy":POLICY,"context":context,"pcmSha256":format!("{:x}",Sha256::digest(raw)),"observedFrames":span,"observedThrough":position,"usesFutureTarget":false,"rawAudioReused":false}))
}
pub(crate) fn verify(row:&Value,rate:u64,position:u64)->Result<()>{
    if row.as_object().is_none_or(|v|v.len()!=7)||row["policy"]!=POLICY||row["observedThrough"]!=position||row["observedFrames"]!=future_plan::macro_frames(rate)?||
        row["usesFutureTarget"]!=false||row["rawAudioReused"]!=false||!row["context"].as_str().is_some_and(valid_context)||
        row["pcmSha256"].as_str().is_none_or(|s|s.len()!=64||!s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))){
        return Err("E_INTEGRITY: exact preceding Sound lexical observation".into());
    }Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn exact_source_and_delivery_context_distinguish_prior_texture_without_raw_replay()->Result<()>{
    let rate=1000;let span=future_plan::macro_frames(rate)? as usize;let pcm=(0..span).map(|i|if i<span/2{838861}else{5033165}).collect::<Vec<i32>>();
    let bytes=pcm.iter().flat_map(|v|v.to_le_bytes()[..3].to_vec()).collect::<Vec<_>>();let source=pcm.iter().map(|v|*v as f32/8388608.).collect::<Vec<_>>();
    let witness=observed(&bytes,rate,1,span as u64,&|_|Ok(()))?;verify(&witness,rate,span as u64)?;
    let x=arrangement_language::prior_context(&source,&vec![1.;span],1,span,0,span,rate as usize,&|_|Ok(()))?;assert_eq!(witness["context"],x);
    let rev=pcm.iter().rev().flat_map(|v|v.to_le_bytes()[..3].to_vec()).collect::<Vec<_>>();let changed=observed(&rev,rate,1,span as u64,&|_|Ok(()))?;
    assert_ne!(witness["context"],changed["context"]);assert!(prefix("F2:f0?0#R??@f",&x)?.starts_with("A:Sound"));
    assert!(prefix("F2:f0?0#R??@f","Sound, named artist").is_err());Ok(())
 }
}
