//! Exact support-limited repair of an actual pre-master source.
use super::{amount,size,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(super) fn splice(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut source=Signal::read(&inputs["signal"],b,c)?;
    let candidate=Signal::read(&inputs["candidate"],b,c)?;
    let start=size(&inputs["startSample"])?;let end=size(&inputs["endSample"])?;
    let clock=size(&inputs["sampleRate"])?;
    let fade=size(&inputs["fadeSamples"])?;
    let count=end.checked_sub(start).ok_or("E_RANGE: ordered Sound region")?;
    if source.channels!=candidate.channels||source.samples!=candidate.samples||end>source.samples||
        clock!=size(&program["sampleRate"])?||source.samples>size(&program["maximumSamples"])?||count==0||
        fade==0||fade>size(&program["maximumFadeSamples"])?||fade.checked_mul(2).is_none_or(|n|n>=count){
        return Err("E_SCOPE: exact corresponding pre-master source with nonoverlapping internal fades".into());
    }
    b.reserve(amount(fade,8)?)?;
    let mut ramps=Vec::with_capacity(fade);
    for i in 0..fade{
        b.charge(12,c)?;
        ramps.push(0.5-0.5*libm::cos(std::f64::consts::PI*i as f64/fade as f64));
    }
    let(mut delta,mut changed)=(0f64,0usize);
    for ch in 0..source.channels{
        for i in start..end{
            b.charge(16,c)?;
            let j=i-start;
            let weight=if j<fade{ramps[j]}else if end-i<=fade{ramps[end-i-1]}else{1.};
            let at=ch*source.samples+i;
            let old=source.values[at];
            let new=if weight==0.{old}else if weight==1.{candidate.values[at]}
                else{(1.-weight)*old+weight*candidate.values[at]};
            if !new.is_finite(){return Err("E_NUMERIC: finite local Sound result".into());}
            let difference=(new-old).abs();
            if !difference.is_finite(){return Err("E_NUMERIC: finite local Sound correction delta".into());}
            delta=delta.max(difference);changed+=usize::from(new.to_bits()!=old.to_bits());source.values[at]=new;
        }
    }
    candidate.release(b);drop(candidate);b.release(amount(fade,8)?);drop(ramps);
    let signal=source.output(b)?;source.release(b);
    Ok(json!({"signal":signal,"sampleRate":clock,"clock":{"start":0,"rate":clock,"samples":source.samples},
        "state":null,"measurement":{"startSample":start,"endSample":end,"fadeSamples":fade,
        "sampleRate":clock,"changedChannelSamples":changed,"maximumAbsoluteChange":delta,
        "outsideSelectedPreMasterSamplesIdentical":true,"mixMasterTailMayChange":true}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn both_outer_boundaries_and_all_unselected_source_values_survive(){
        let flags=AtomicBool::new(false);
        let program=json!({"sampleRate":48000,"maximumSamples":16,"maximumFadeSamples":3});
        let original=vec![0.25,0.5,0.75,0.5,0.25,0.,-0.25,-0.5,0.,0.5,0.75,1.];
        let input=json!({"signal":{"shape":[1,1,12],"values":original},
            "candidate":{"shape":[1,1,12],"values":vec![-0.625;12]},
            "startSample":2,"endSample":10,"fadeSamples":2,"sampleRate":48000});
        let result=splice(&program,&input,&mut Budget::new(1_000_000,100_000),&flags).unwrap();
        let data=result["signal"]["values"].as_array().unwrap();
        for i in [0,1,2,9,10,11]{assert_eq!(data[i],input["signal"]["values"][i]);}
        assert_eq!(data[5],-0.625);
        assert!(result["measurement"]["changedChannelSamples"].as_u64().unwrap()>0);
    }
}
