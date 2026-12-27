//! An independent whole-work clock, shared by observed-source acquisition
//! and new original production. It conveys progress and duration scale, not
//! musical section semantics, notes, artist identifiers, or future PCM.
use crate::Result;
use serde_json::{json,Value};
pub(crate) const POLICY:&str="asterion.sound-whole-form-clock/1";
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(crate) struct Clock{position:u64,total:u64,rate:u64,phase:u8,duration:i32}
impl Clock{
    pub(crate) fn new(position:u64,total:u64,rate:u64)->Result<Self>{
        if total==0||rate==0||position>=total{return Err("E_CLOCK: positive bounded whole Sound form clock".into())}
        let phase=((position as u128*16)/total as u128)as u8;
        // Exact floor(log2(totalSeconds)), including sub-second effects and
        // multi-hour works. No duration ceiling or float phase drift.
        let duration=if total>=rate{(total/rate).ilog2() as i32}
            else{let ratio=(rate as u128).div_ceil(total as u128);-(((ratio-1).ilog2()+1)as i32)};
        Ok(Self{position,total,rate,phase,duration})
    }
    pub(crate) fn token(self)->String{format!("G:{:x}:{}",self.phase,self.duration)}
    pub(crate) fn context(self,brief:&str)->String{format!("{brief}\n{}",self.token())}
    pub(crate) fn receipt(self,applied:bool)->Value{json!({"policy":POLICY,"position":self.position,"totalFrames":self.total,"sampleRate":self.rate,
        "phaseBin":self.phase,"durationOctave":self.duration,"clockContextApplied":applied,"usesFutureTarget":false,"claimsObservedMusicalSection":false})}
    pub(crate) fn request(row:&Value,rate:u64,expected:Option<u64>)->Result<Self>{
        if row["policy"]!=POLICY||row.as_object().is_none_or(|o|o.len()!=3){return Err("E_SCOPE: exact whole Sound form clock control".into())}
        let at=row["position"].as_u64().ok_or("E_CLOCK: whole Sound form position")?;
        let total=row["totalFrames"].as_u64().ok_or("E_CLOCK: whole Sound form total")?;
        if expected.is_some_and(|x|x!=at){return Err("E_CLOCK: whole Sound form differs from actual delivery origin".into())}
        Self::new(at,total,rate)
    }
}
/// Use only verified original geometry and sample clock. For forecast
/// curriculum the actual novel boundary is independently known, not its
/// acoustic target; for long-form observed spans use the raw window origin.
pub(crate) fn observed(source:&Value,projection:&Value,observation:&Value,role:&str,target_rate:usize,prefix:usize)->Result<Option<Clock>>{
    let total=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: whole original Sound extent")?;
    let first=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: whole original Sound start")?;
    let extent=source["window"]["validExtent"][1].as_u64().ok_or("E_CLOCK: actual Sound window extent")?;
    let rate=source["clock"]["sampleRate"].as_u64().ok_or("E_CLOCK: whole original Sound rate")?;
    let end=first.checked_add(extent).filter(|x|*x<=total).ok_or("E_CLOCK: exact whole original Sound window")?;
    let at=if role=="long-form-sound"{
        observation["acousticMacroForecast"]["history"]["novelTargetStart"].as_u64()
            .or_else(||observation["acousticForecast"]["history"]["novelTargetStart"].as_u64()).unwrap_or(first)
    }else{
        let local=projection["sourceStart"].as_u64().ok_or("E_CLOCK: whole original projection origin")?;
        if target_rate==0{return Err("E_CLOCK: original Sound target rate".into())}
        let offset=if role=="audio-continuation"{u64::try_from(prefix as u128*rate as u128/target_rate as u128)?}else{0};
        first.checked_add(local).and_then(|x|x.checked_add(offset)).ok_or("E_LIMIT: whole original Sound target")?
    };
    if at<first||at>=end{return Ok(None)}
    Ok(Some(Clock::new(at,total,rate)?))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn normalized_clock_is_exact_across_rates_and_durations_without_future_data()->Result<()>{
    let a=Clock::new(12000,48000,48000)?;let b=Clock::new(4000,16000,16000)?;
    assert_eq!(a.token(),b.token());assert_eq!(a.token(),"G:4:0");
    assert_eq!(Clock::new(0,3,8)?.token(),"G:0:-2");
    assert_eq!(Clock::new(4,5,1)?.token(),"G:c:2");
    assert_eq!(Clock::new(u64::MAX-1,u64::MAX,1)?.phase,15);
    assert!(Clock::new(10,10,1).is_err());assert!(Clock::request(&json!({"policy":POLICY,"position":2,"totalFrames":8}),8,Some(1)).is_err());
    Ok(())
 }
 #[test]fn source_and_original_generation_share_exact_absolute_phase_and_forecast_origin()->Result<()>{
    let source=json!({"window":{"start":[0,4000],"validExtent":[1,8000],"sourceShape":[1,1,48000]},"clock":{"sampleRate":48000}});
    let projection=json!({"sourceStart":2000});
    let causal=observed(&source,&projection,&json!({}),"audio-continuation",24000,500)?.unwrap();
    assert_eq!(causal.position,7000);
    let request=Clock::request(&json!({"policy":POLICY,"position":7000,"totalFrames":48000}),48000,Some(7000))?;
    assert_eq!(causal,request);
    let forecast=observed(&source,&projection,&json!({"acousticMacroForecast":{"history":{"novelTargetStart":8000}}}),"long-form-sound",24000,500)?.unwrap();
    assert_eq!(forecast.position,8000);
    assert_eq!(observed(&source,&projection,&json!({"acousticMacroForecast":{"history":{"novelTargetStart":12000}}}),"long-form-sound",24000,500)?,None);
    assert!(!forecast.receipt(true)["usesFutureTarget"].as_bool().unwrap());Ok(())
 }
}
