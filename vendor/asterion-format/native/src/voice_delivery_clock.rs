//! Rebalance native learned phone durations on the exact generated sample
//! clock. Stress expresses *relative* timing while the selected speaking
//! pace determines the total. No waveform retiming or invented phones.
use crate::Result;
use serde_json::{json,Value};
pub(super) fn balance(q:&Value,check:&dyn Fn()->Result<()>)->Result<Value>{
    let values=q["durations"].as_array().ok_or("E_SHAPE: acquired Voice duration tensor")?;
    let stress=q["stress"].as_array().filter(|v|!v.is_empty()&&v.len()<=values.len()).ok_or("E_SHAPE: actual acquired phone stress rows")?;
    let pace=q["pace"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_RANGE: selected Voice pace")?;
    let emphasis=q["emphasis"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_RANGE: selected Voice stress emphasis")?;
    let hop=q["hop"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: acquired Voice hop")?;
    let maximum=q["maximum"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: acquired Voice maximum")?;
    let mut weights=Vec::with_capacity(stress.len());
    let mut total=0u64;
    for(i,s)in stress.iter().enumerate(){
        check()?;
        let stress=s.as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_EVIDENCE: acquired Voice stress support")?;
        let duration=values[i].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_CLOCK: actual learned positive phone duration")?;
        let frames=(duration*hop as f64).ceil();
        if !frames.is_finite()||frames<1.||frames>=u64::MAX as f64{return Err("E_CLOCK: learned Voice duration exceeds exact clock".into())}
        let frames=frames as u64;
        total=total.checked_add(frames).ok_or("E_LIMIT: acquired Voice phrase duration")?;
        weights.push((frames-1)as f64*(1.+emphasis*(stress-0.5)));
    }
    // Identity: retain exact preexisting representation, including any
    // fractional durations and untouched padded values.
    if pace==1.&&emphasis==0.{return Ok(q["durations"].clone())}
    if total>(1u64<<52){return Err("E_NUMERIC: acquired Voice reference clock exceeds exact floating sample support".into())}
    let target=(total as f64/pace).ceil();
    let minimum=stress.len() as u64;
    if !target.is_finite()||target<minimum as f64||target>maximum as f64||target>(1u64<<52) as f64{
        return Err("E_CAPACITY: exact acquired Voice pacing exceeds supported phrase clock".into())
    }
    let target=target as u64;
    let remaining=target-minimum;
    let mut sum=weights.iter().sum::<f64>();
    if sum<=0.&&remaining>0{
        // Every phone originally occupied one sample. There is no free
        // baseline duration to redistribute; allocate the requested longer
        // clock proportionally to actual acquired stress instead.
        for(i,w)in weights.iter_mut().enumerate(){*w=1.+emphasis*(stress[i].as_f64().unwrap()-0.5);}
        sum=weights.iter().sum();
    }
    if !sum.is_finite(){return Err("E_NUMERIC: Voice duration distribution".into())}
    let mut out=values.clone();let(mut consumed,mut prefix)=(0u64,0.);
    for(i,w)in weights.into_iter().enumerate(){
        check()?;
        prefix+=w;
        // One exact cumulative rounding boundary distributes the free
        // frames while guaranteeing a positive interval for every phone.
        // Last boundary is the selected total, not a floating estimate.
        let through=if i+1==stress.len(){remaining}else if remaining==0{0}else{
            (remaining as f64*(prefix/sum)).round().clamp(consumed as f64,remaining as f64)as u64
        };
        let count=1+through.checked_sub(consumed).ok_or("E_CLOCK: ordered Voice stress allocation")?;
        consumed=through;
        // The existing signed timeline takes ceil(duration*hop). Encode at
        // the centre of its exact sample cell to avoid floating boundary
        // error; its downstream performance context uses the committed
        // timeline's exact duration rather than this transport coordinate.
        let coordinate=(count as f64-0.5)/hop as f64;
        if (coordinate*hop as f64).ceil()!=count as f64{return Err("E_NUMERIC: exact Voice phone clock representation".into())}
        out[i]=json!(coordinate);
    }
    if consumed!=remaining{return Err("E_CLOCK: exact Voice pace distribution".into())}
    Ok(json!(out))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn acquired_stress_redistributes_exact_sample_clock_without_changing_pace_or_padding()->Result<()>{
        let mut q=json!({"durations":[1.51,2.35,0.77,8.], "stress":[1.,0.,0.5],"pace":1.,"emphasis":1.,"hop":160,"maximum":10000});
        let original=q["durations"].clone();let out=balance(&q,&||Ok(()))?;
        let ticks=|v:&Value|v.as_array().unwrap()[..3].iter().map(|n|(n.as_f64().unwrap()*160.).ceil()as u64).collect::<Vec<_>>();
        let old=ticks(&original);let new=ticks(&out);
        assert!(new[0]>old[0]&&new[1]<old[1]);assert_eq!(new.iter().sum::<u64>(),old.iter().sum::<u64>());
        assert_eq!(out[3],8.);
        q["pace"]=json!(1.25);let faster=ticks(&balance(&q,&||Ok(()))?);
        assert_eq!(faster.iter().sum::<u64>(),(old.iter().sum::<u64>()as f64/1.25).ceil()as u64);
        q["pace"]=json!(1.);q["emphasis"]=json!(0.);assert_eq!(balance(&q,&||Ok(()))?,original);
        q["pace"]=json!(1000000.);assert!(balance(&q,&||Ok(())).is_err());Ok(())
    }
    #[test]fn one_sample_phones_survive_extreme_but_feasible_selected_pace()->Result<()>{
        let q=json!({"durations":[0.001,0.001,0.001],"stress":[0.,1.,0.5],"pace":0.1,"emphasis":1.,"hop":160,"maximum":100});
        let v=balance(&q,&||Ok(()))?;
        let ticks=v.as_array().unwrap().iter().map(|x|(x.as_f64().unwrap()*160.).ceil()as u64).collect::<Vec<_>>();
        assert_eq!(ticks.iter().sum::<u64>(),30);assert!(ticks.iter().all(|&v|v>=1));assert!(ticks[1]>ticks[0]);Ok(())
    }
}
