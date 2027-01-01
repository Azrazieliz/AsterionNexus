//! Shared exact authored musical sample clock, independent of model or codec.
use crate::Result;

/// Absolute independently rounded musical clock. The actual frame extent
/// and finite positive clock, not a conventional tempo/meter band, determine
/// whether an authored arrangement is representable.
pub(crate) fn musical_frame(bar:u64,bpm:u64,beats:u64,rate:u32)->Result<u64>{
    if bpm==0||beats==0||rate==0{return Err("E_TYPE: arrangement clock".into())}
    let ticks=bar.checked_mul(beats).and_then(|n|n.checked_mul(60*u64::from(rate)))
        .and_then(|n|n.checked_add(bpm/2)).ok_or("E_LIMIT: arrangement sample clock")?/bpm;
    Ok(ticks)
}
pub(crate) fn ends(bpm:usize,beats:usize,bars:usize,count:usize,rate:u32)->Result<Vec<usize>>{
    if bpm==0||beats==0||bars==0||count==0||rate==0{return Err("E_TYPE: arrangement clock and section count".into())}
    let frame=|i:usize|->Result<usize>{
        let bar=(i as u64).checked_mul(bars as u64).ok_or("E_LIMIT: arrangement bars")?;
        Ok(usize::try_from(musical_frame(bar,bpm as u64,beats as u64,rate)?)?)
    };
    let last=frame(count)?;
    if last>u32::MAX as usize||last<count{return Err("E_LIMIT: WAV sample clock".into())}
    let mut previous=0usize;let mut result=Vec::new();result.try_reserve_exact(count)?;
    for i in 1..=count{let now=frame(i)?;if now<=previous{return Err("E_CLOCK: empty musical section".into())}previous=now;result.push(now);}
    Ok(result)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn musical_clock_respects_authored_meter_and_tempo(){
        assert_eq!(ends(20,19,1,2,16_000).unwrap(),vec![912_000,1_824_000]);
        assert_eq!(ends(480,21,2,2,48_000).unwrap(),vec![252_000,504_000]);
        assert!(ends(i32::MAX as usize,1,1,2,16_000).is_err());
        assert!(ends(0,21,1,1,16_000).is_err());
        assert!(ends(480,0,1,1,16_000).is_err());
    }
}
