//! Actual delivered Sound macro realization. Retain only exact integer
//! energy moments of 20 ms cells, not historical recordings. Prior PCM is
//! supplied once from verified durable journal bytes; generated future PCM
//! is measured incrementally after delivery, never used to predict itself.
use crate::Result;
use serde_json::{json,Value};
use super::future_plan;
pub(crate) const POLICY:&str="asterion.sound-macro-realization/1";
pub(crate) const ARTIST_LINK_POLICY:&str="asterion.sound-realized-artist-macro/1";
const SCALE:f64=8388608.0;

#[derive(Clone,Debug)]
pub(crate) struct Measure{rate:u64,channels:usize,frames:u64,span:u64,cell:u64,powers:Vec<u128>}
impl Measure{
 pub(crate) fn new(rate:u64,channels:usize)->Result<Self>{
    if !(1..=2).contains(&channels){return Err("E_CLOCK: macro realization channel clock".into())}
    let span=future_plan::macro_frames(rate)?;let cell=(rate/50).max(1);
    Ok(Self{rate,channels,frames:0,span,cell,powers:vec![0;usize::try_from(span.div_ceil(cell))?]})
 }
 pub(crate) fn frames(&self)->u64{self.frames}
 pub(crate) fn span(&self)->u64{self.span}
 pub(crate) fn full(&self)->bool{self.frames==self.span}
 pub(crate) fn append(&mut self,codes:&[i32])->Result<()> {
    if self.full()||codes.len()!=self.channels||codes.iter().any(|n|!(-8388608..8388608).contains(n)){
        return Err("E_CLOCK: exact observed macro frame".into())
    }
    let cell=usize::try_from(self.frames/self.cell)?;
    for &v in codes{let v=i128::from(v);self.powers[cell]=self.powers[cell].checked_add((v*v)as u128).ok_or("E_LIMIT: macro integer energy")?;}
    self.frames+=1;Ok(())
 }
 pub(crate) fn read(&self)->Value{json!({"rate":self.rate,"channels":self.channels,"frames":self.frames,
    "powers":self.powers.iter().map(|n|format!("{:032x}",n)).collect::<Vec<_>>()})}
 pub(crate) fn restore(row:&Value,rate:u64,channels:usize)->Result<Self>{
    let mut m=Self::new(rate,channels)?;
    if row["rate"]!=rate||row["channels"]!=channels{return Err("E_CLOCK: macro realization retained layout".into())}
    m.frames=row["frames"].as_u64().filter(|n|*n<=m.span).ok_or("E_CLOCK: macro realization frames")?;
    let raw=row["powers"].as_array().filter(|rows|rows.len()==m.powers.len()).ok_or("E_INTEGRITY: macro power cells")?;
    for (i,v) in raw.iter().enumerate(){
        let n=v.as_str().filter(|s|s.len()==32&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))).ok_or("E_TYPE: exact macro energy")?;
        let frames=m.frames.saturating_sub(i as u64*m.cell).min(m.cell);
        let power=u128::from_str_radix(n,16)?;
        if power>u128::from(frames)*channels as u128*(1u128<<46){return Err("E_EVIDENCE: macro energy outside observed sample support".into())}
        m.powers[i]=power;
    }
    Ok(m)
 }
 pub(crate) fn features(&self)->Result<(f64,f64)>{
    if !self.full(){return Err("E_INCOMPLETE: macro equal-span readback".into())}
    let mut previous=None;let mut rises=0u64;let mut boundaries=0u64;let mut total=0u128;
    for(i,&power)in self.powers.iter().enumerate(){
        let frames=(self.span-i as u64*self.cell).min(self.cell);
        let rms=(power as f64/(frames as f64*self.channels as f64)).sqrt()/SCALE;
        if let Some(last)=previous{if rms+last>1e-8&&(rms-last)/(rms+last)>0.20{rises+=1;}boundaries+=1;}
        previous=Some(rms);total+=power;
    }
    if boundaries<2{return Err("E_INCOMPLETE: macro accent clock".into())}
    Ok(((total as f64/(self.frames as f64*self.channels as f64)).sqrt()/SCALE,rises as f64/boundaries as f64))
 }
}

#[derive(Clone)]pub(crate) struct Progress{pub prior:Measure,pub future:Measure,pub prior_sha:String}
impl Progress{
 pub(crate) fn new(rate:u64,channels:usize,prior:&[u8],sha:String)->Result<Self>{
    let mut observed=Measure::new(rate,channels)?;
    let stride=3*channels;
    if prior.len()!=usize::try_from(observed.span())?.checked_mul(stride).ok_or("E_LIMIT: macro prior extent")?{
        return Err("E_EVIDENCE: exact prior macro PCM24 extent".into())}
    for frame in prior.chunks_exact(stride){
        let mut codes=[0i32;2];for(i,p)in frame.chunks_exact(3).enumerate(){codes[i]=i32::from_le_bytes([p[0],p[1],p[2],if p[2]&0x80!=0{255}else{0}]);}
        observed.append(&codes[..channels])?;
    }
    Ok(Self{prior:observed,future:Measure::new(rate,channels)?,prior_sha:sha})
 }
 pub(crate) fn wire(&self)->Value{json!({"policy":POLICY,"prior":self.prior.read(),"future":self.future.read(),"priorPcmSha256":self.prior_sha})}
 pub(crate) fn restore(row:&Value,rate:u64,channels:usize,elapsed:u64)->Result<Self>{
    let prior=Measure::restore(&row["prior"],rate,channels)?;let future=Measure::restore(&row["future"],rate,channels)?;
    let sha=row["priorPcmSha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))).ok_or("E_TYPE: macro prior digest")?;
    if row["policy"]!=POLICY||!prior.full()||future.full()||future.frames()!=elapsed{return Err("E_INTEGRITY: exact macro realization horizon".into())}
    Ok(Self{prior,future,prior_sha:sha.into()})
 }
 pub(crate) fn outcome(&self,plan:&Value)->Result<Value>{
    let a=self.prior.features()?;let z=self.future.features()?;
    let predicted=plan["category"].as_str().and_then(|s|s.chars().next()).ok_or("E_TYPE: macro predicted category")?;
    let actual=future_plan::macro_category(a,z);let distance=future_plan::distance(predicted,actual)?;
    let mut result=json!({"policy":POLICY,"plannedAt":plan["plannedAt"],"measuredThrough":plan["expiresAt"],
        "predictedCategory":predicted.to_string(),"actualCategory":actual.to_string(),"axisDistance":distance,
        "measuredPrefixFrames":self.prior.span(),"measuredDeliveredFrames":self.future.frames(),"priorPcmSha256":self.prior_sha,
        "replanLocally":distance>=2,"independentMusicalQualityAccepted":false});
    if plan["transitionDraw"]["policy"]==future_plan::ORIGINAL_DRAW_POLICY{
        if let Some(artist)=plan.get("artistMacro"){
            let digest=artist["knowledgeDigest"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c))).ok_or("E_TYPE: realized Artist Knowledge digest")?;
            let grammar=artist["policy"].as_str().filter(|v|matches!(*v,"asterion.artist-macro-accent-relation/1"|"asterion.artist-acoustic-transition-grammar/1"))
                .ok_or("E_SCOPE: realized Artist grammar")?;
            let mut link=json!({"policy":ARTIST_LINK_POLICY,"knowledgeDigest":digest,"grammarPolicy":grammar});
            if grammar=="asterion.artist-acoustic-transition-grammar/1"{
                let previous=artist["previousActualCategory"].as_str().filter(|v|v.len()==1&&future_plan::LABELS.contains(&v.as_bytes()[0])).ok_or("E_TYPE: realized previous Artist category")?;
                link["previousActualCategory"]=json!(previous);
            }
            result["artistMacro"]=link;
        }
    }
    Ok(result)
 }
}

#[cfg(test)]mod tests{
 use super::*;
 #[test]fn macro_readback_matches_training_and_interruption_is_exact()->Result<()>{
    let rate=1000;let span=future_plan::macro_frames(rate)?as usize;
    let source=(0..span*2).map(|i|if i<span{838861}else if (i/20)%3==0{6710886}else{1258291}).collect::<Vec<i32>>();
    let bytes=source[..span].iter().flat_map(|v|v.to_le_bytes()[..3].to_vec()).collect::<Vec<_>>();
    let mut progress=Progress::new(rate,1,&bytes,"0".repeat(64))?;
    for &v in &source[span..span+173]{progress.future.append(&[v])?;}
    let mut resumed=Progress::restore(&progress.wire(),rate,1,173)?;
    for &v in &source[span+173..]{progress.future.append(&[v])?;resumed.future.append(&[v])?;}
    assert_eq!(progress.wire(),resumed.wire());
    let data=source.iter().map(|v|*v as f32/8388608.).collect::<Vec<_>>();
    let actual=future_plan::macro_observed(&data,&vec![1.;data.len()],1,data.len(),span,rate,&|_|Ok(()))?.unwrap();
    let plan=json!({"category":"a","plannedAt":span,"expiresAt":2*span});
    let outcome=resumed.outcome(&plan)?;assert_eq!(outcome["actualCategory"],actual.to_string());
    assert_eq!(outcome["replanLocally"],true);assert_eq!(outcome["axisDistance"],4);
    let mut linked=plan;linked["artistMacro"]=json!({"policy":"asterion.artist-acoustic-transition-grammar/1","knowledgeDigest":"a".repeat(64),"previousActualCategory":"h"});
    assert!(resumed.outcome(&linked)?.get("artistMacro").is_none());
    linked["transitionDraw"]=json!({"policy":future_plan::ORIGINAL_DRAW_POLICY});
    let realized=resumed.outcome(&linked)?;
    assert_eq!(realized["artistMacro"]["policy"],ARTIST_LINK_POLICY);assert_eq!(realized["artistMacro"]["knowledgeDigest"],"a".repeat(64));
    assert_eq!(realized["artistMacro"]["previousActualCategory"],"h");assert_eq!(realized["actualCategory"],actual.to_string());Ok(())
 }
}
