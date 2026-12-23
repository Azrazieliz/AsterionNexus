//! Independently calibrated spectral-envelope comparison. This does not
//! resolve identity and is never an enrollment or production mechanism.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: vocal evidence rows".into())}
fn integer(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact vocal evidence extent")?)?)}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: vocal evidence".into())}
fn label(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or_else(||"E_TYPE: independent vocal evidence label".into())}

pub(super) fn observe(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=&input["policy"];let signal=&input["signal"];let spans=rows(&input["spans"])?;
    let count=integer(&signal["shape"][2])?;let channels=integer(&signal["shape"][1])?;
    let pcm=rows(&signal["values"])?;let channel=integer(&input["channel"])?;let rate=integer(&input["sampleRate"])?;
    if integer(&signal["shape"][0])?!=1||channels==0||channels>64||channel>=channels||
        channels.checked_mul(count)!=Some(pcm.len())||count>integer(&policy["maximumSamples"])?||!(8000..=384000).contains(&rate)||
        spans.is_empty()||spans.len()>integer(&policy["maximumSpans"])?{
        return Err("E_LIMIT: bounded corresponding vocal observation".into());
    }
    let bands=rows(&policy["bands"])?;
    if !(4..=64).contains(&bands.len()){return Err("E_LIMIT: independent envelope band domain".into());}
    let frame_ns=integer(&policy["windowMicroseconds"])?;
    if !(10_000..=100_000).contains(&frame_ns){return Err("E_RANGE: bounded evidence window".into());}
    let width=rate.checked_mul(frame_ns).ok_or("E_LIMIT: spectral envelope frame")?/1_000_000;
    let minimum_energy=number(&policy["minimumRms"])?;
    if !(0.0..1.0).contains(&minimum_energy)||minimum_energy==0.{return Err("E_RANGE: positive evidence signal floor".into());}
    let retained=(spans.len() as u64).checked_mul((bands.len() as u64)*64+640).ok_or("E_LIMIT: envelope output")?;
    let scratch=(width as u64)*16+(bands.len() as u64)*256+(spans.len() as u64)*96;
    b.reserve(retained.checked_add(scratch).ok_or("E_LIMIT: independent envelope workspace")?)?;
    let mut previous_high=0.;
    let mut filters=Vec::with_capacity(bands.len());
    for band in bands{
        let low=number(&band["lowHz"])?;let high=number(&band["highHz"])?;
        if low<previous_high||low<80.||high<=low||high>=rate as f64/2.{
            return Err("E_RANGE: independently frozen envelope bands and shared Nyquist".into());
        }
        previous_high=high;
        filters.push([0.1,0.3,0.5,0.7,0.9].map(|fraction|{
            let frequency=low+(high-low)*fraction;
            2.*libm::cos(std::f64::consts::TAU*frequency/rate as f64)
        }));
        b.charge(32,c)?;
    }
    let mut taper=Vec::with_capacity(width);
    for n in 0..width{b.charge(12,c)?;taper.push(0.5-0.5*libm::cos(std::f64::consts::TAU*n as f64/(width-1)as f64));}
    let mut observed=Vec::with_capacity(spans.len());let mut previous_end=0;
    for span in spans{
        let start=integer(&span["startSample"])?;let end=integer(&span["endSample"])?;
        let phone=label(&span["phone"])?;let register=label(&span["register"])?;
        if start<previous_end||end>count||end<start.saturating_add(width){
            return Err("E_SCOPE: disjoint independently annotated stable vocal spans at the actual capture clock".into());
        }
        previous_end=end;
        let mut frame=vec![0.;width];let mut accum=vec![0.;bands.len()];let mut admitted=0;
        // Three independent positions within the exact supplied span. Never
        // repeat a short frame just to manufacture evidence count.
        let mut seen=None;
        for offset in [(end-start-width)/4,(end-start-width)/2,(end-start-width)*3/4]{
            if seen==Some(offset){continue;}seen=Some(offset);
            let mut average=0.;
            for (n,item) in frame.iter_mut().enumerate(){
                b.charge(4,c)?;
                *item=number(&pcm[channel*count+start+offset+n])?;
                if item.abs()>256.{return Err("E_NUMERIC: independently decoded PCM observation range".into());}
                average+=*item;
            }
            average/=width as f64;
            let mut square=0.;
            for (n,item) in frame.iter_mut().enumerate(){b.charge(6,c)?;*item=(*item-average)*taper[n];square += *item * *item;}
            if square/width as f64<=minimum_energy*minimum_energy{continue;}
            let mut powers=Vec::with_capacity(filters.len());
            for filter in &filters{
                let mut power=0.;
                for &coefficient in filter{
                    let (mut prior,mut older)=(0.,0.);
                    for &value in &frame{b.charge(5,c)?;let next=value+coefficient*prior-older;older=prior;prior=next;}
                    power+=(prior*prior+older*older-coefficient*older*prior).max(0.);
                }
                powers.push(power);
            }
            let sum=powers.iter().sum::<f64>();
            if !sum.is_finite()||sum<=0.{continue;}
            for (output,power) in accum.iter_mut().zip(powers){
                b.charge(12,c)?;*output+=libm::log((power/sum).max(1e-10));
            }
            admitted+=1;
        }
        if admitted>0{
            for value in &mut accum{*value/=admitted as f64;}
            observed.push(json!({"phone":phone,"register":register,"startSample":start,"endSample":end,"frames":admitted,"envelope":accum}));
        }
    }
    b.release(scratch);
    Ok(json!({"sampleRate":rate,"observations":observed}))
}

pub(super) fn compare(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=&input["policy"];let evidence=rows(&input["evidence"])?;let probe=&input["probe"];
    let band_count=rows(&policy["bands"])?.len();
    let minimum_contexts=integer(&policy["minimumContexts"])?;
    let minimum_captures=integer(&policy["minimumCapturesPerPartition"])?;
    let guard=number(&policy["minimumCalibrationGap"])?;
    let maximum=integer(&policy["maximumCaptures"])?;
    let max_spans=integer(&policy["maximumSpans"])?;
    if minimum_contexts==0||minimum_captures<2||evidence.len()>maximum||guard<=0.||!(4..=64).contains(&band_count){
        return Err("E_LIMIT: actual independent vocal calibration policy".into());
    }
    let bytes=(evidence.len() as u64+1).checked_mul(max_spans as u64).and_then(|n|n.checked_mul((band_count as u64)*24+640))
        .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: independent calibration workspace")?;
    b.reserve(bytes)?;
    let mut hashes=BTreeSet::new();let mut works=BTreeSet::new();let mut sessions=BTreeSet::new();
    let mut centroid:BTreeMap<(&str,&str),(Vec<f64>,usize)>=BTreeMap::new();
    let mut contexts=BTreeSet::new();
    let mut supported=0;
    let identity=label(&input["targetIdentity"])?;
    for (index,capture) in evidence.iter().chain(std::iter::once(probe)).enumerate(){
        b.charge(24,c)?;
        if !hashes.insert(label(&capture["sha256"])?)||!works.insert(label(&capture["work"])?)||!sessions.insert(label(&capture["session"])?){
            return Err("E_AUTHORITY: no duplicate recording, work or session in fit, genuine, impostor or probe".into());
        }
        let partition=label(&capture["partition"])?;
        if index==evidence.len(){
            if partition!="probe"{return Err("E_AUTHORITY: separate evaluated performance".into());}
        }else if !matches!(partition,"enrollment"|"genuine"|"impostor")||
            ((partition=="impostor")== (label(&capture["identity"])?==identity)){
            return Err("E_AUTHORITY: independently attributed genuine and negative vocal evidence".into());
        }
        let observations=rows(&capture["features"]["observations"])?;
        if observations.len()>max_spans{return Err("E_LIMIT: bounded extracted vocal contexts".into());}
        if partition=="enrollment"{
            let mut local:BTreeMap<(&str,&str),(Vec<f64>,usize)>=BTreeMap::new();
            for observation in observations{
                let key=(label(&observation["phone"])?,label(&observation["register"])?);
                let envelope=rows(&observation["envelope"])?;
                if envelope.len()!=band_count{return Err("E_INTEGRITY: same independent measurement feature domain".into());}
                let (sums,n)=local.entry(key).or_insert_with(||(vec![0.;band_count],0));
                for (sum,value) in sums.iter_mut().zip(envelope){b.charge(4,c)?;*sum+=number(value)?;}
                *n+=1;
            }
            if local.is_empty(){continue;}
            supported+=1;
            // Equal weight per independently captured work/context rather
            // than letting many spans from one recording dominate.
            for (key,(local_sums,n)) in local{
                let (sums,captures)=centroid.entry(key).or_insert_with(||(vec![0.;band_count],0));
                for (sum,local_sum) in sums.iter_mut().zip(local_sums){b.charge(4,c)?;*sum+=local_sum/n as f64;}
                *captures+=1;
            }
        }
    }
    if supported<minimum_captures{return Ok(json!({"state":"insufficient-independent-enrollment","identityAsserted":false}));}
    for (&key,(_,n)) in &centroid{if *n>=minimum_captures{contexts.insert(key);}}
    let context_policy=rows(&input["requiredContexts"])?;
    if context_policy.len()>max_spans{return Err("E_LIMIT: bounded independent required vocal contexts".into());}
    let mut required=BTreeSet::new();
    for row in context_policy{
        b.charge(20,c)?;
        if !required.insert((label(&row["phone"])?,label(&row["register"])?)){
            return Err("E_SCOPE: independent vocal contexts must be unique".into());
        }
    }
    if required.len()<minimum_contexts||required.len()>max_spans||!required.is_subset(&contexts){
        return Ok(json!({"state":"insufficient-independent-matched-contexts","identityAsserted":false}));
    }
    let distance=|capture:&Value,b:&mut Budget|->Result<Option<f64>>{
        let mut local:BTreeMap<(&str,&str),(f64,usize)>=BTreeMap::new();
        for row in rows(&capture["features"]["observations"])?{
            let key=(label(&row["phone"])?,label(&row["register"])?);
            b.charge(15,c)?;
            if !required.contains(&key){continue;}
            let (mean,n)=centroid.get(&key).ok_or("E_INTERNAL: independent context centroid")?;
            let envelope=rows(&row["envelope"])?;
            if envelope.len()!=band_count{return Err("E_INTEGRITY: same envelope feature dimension".into());}
            let mut square=0.;
            for (&reference,value) in mean.iter().zip(envelope){b.charge(8,c)?;square+=(number(value)?-reference / *n as f64).powi(2);}
            let (sum,n)=local.entry(key).or_insert((0.,0));*sum+=square/band_count as f64;*n+=1;
        }
        if local.len()!=required.len(){return Ok(None);}
        Ok(Some(libm::sqrt(local.values().map(|(sum,n)|sum/ *n as f64).sum::<f64>()/required.len() as f64)))
    };
    let mut pos=Vec::new();let mut neg=Vec::new();
    for capture in evidence{
        let partition=&capture["partition"];if partition=="enrollment"{continue;}
        if let Some(value)=distance(capture,b)?{
            if partition=="genuine"{pos.push(value);}else{neg.push(value);}
        }
    }
    if pos.len()<minimum_captures||neg.len()<minimum_captures{
        return Ok(json!({"state":"insufficient-comparable-held-out-captures","identityAsserted":false,"genuineCaptures":pos.len(),"impostorCaptures":neg.len()}));
    }
    let upper=pos.iter().copied().fold(0.,f64::max);let lower=neg.iter().copied().fold(f64::INFINITY,f64::min);
    let Some(measured)=distance(probe,b)? else{return Ok(json!({"state":"probe-missing-independent-matched-contexts","identityAsserted":false}));};
    let state=if lower-upper<guard{"indeterminate-calibration-overlap"}
        else if measured<=upper{"within-enrolled-spectral-evidence"}
        else if measured>=lower{"outside-enrolled-spectral-evidence"}
        else{"indeterminate-calibration-gap"};
    b.charge((evidence.len() as u64)*4,c)?;
    Ok(json!({"state":state,"identityAsserted":false,"probeDistance":measured,"genuineUpper":upper,"impostorLower":lower,
        "genuineCaptures":pos.len(),"impostorCaptures":neg.len(),"enrollmentCaptures":supported,"contexts":input["requiredContexts"],
        "sourceBlindToTranscript":true,"blindedListeningStillRequired":true}))
}

#[cfg(test)]
mod tests{
    use super::*;

    fn capture(id:usize,partition:&str,identity:&str,offset:f64)->Value{
        json!({"sha256":format!("{id:064x}"),"work":format!("work-{id}"),"session":format!("session-{id}"),
            "partition":partition,"identity":identity,
            "features":{"observations":[{"register":"low","phone":"a","envelope":[-1.+offset,-2.+offset,-3.+offset,-4.+offset]},
                {"register":"high","phone":"e","envelope":[-4.+offset,-1.+offset,-2.+offset,-3.+offset]}]}})
    }

    fn comparison()->Value{json!({"policy":{"minimumContexts":2,"minimumCapturesPerPartition":2,"maximumCaptures":7,
            "minimumCalibrationGap":0.1,"maximumSpans":4,"bands":[{},{},{},{}]},
        "targetIdentity":"enrolled","requiredContexts":[{"register":"low","phone":"a"},{"register":"high","phone":"e"}],
        "evidence":[capture(0,"enrollment","enrolled",0.),capture(1,"enrollment","enrolled",0.),
            capture(2,"genuine","enrolled",0.10),capture(3,"genuine","enrolled",0.20),
            capture(4,"impostor","unmatched-1",1.0),capture(5,"impostor","unmatched-2",-1.0)],
        "probe":capture(6,"probe","",0.15)})}

    #[test]
    fn separates_actual_held_out_partitions_without_asserting_identity(){
        let run=|value:&Value|compare(value,&mut Budget::new(1_000_000,100_000),&AtomicBool::new(false));
        let mut input=comparison();
        let result=run(&input).unwrap();
        assert_eq!(result["state"],"within-enrolled-spectral-evidence");
        assert_eq!(result["identityAsserted"],false);
        input["probe"]=capture(6,"probe","",0.5);
        assert_eq!(run(&input).unwrap()["state"],"indeterminate-calibration-gap");
        input["evidence"][4]=capture(4,"impostor","unmatched-1",0.08);
        assert_eq!(run(&input).unwrap()["state"],"indeterminate-calibration-overlap");
        input["probe"]["session"]=json!("session-2");
        assert!(run(&input).is_err());
    }

    #[test]
    fn spectral_observation_is_source_clocked_and_rejects_silence_as_evidence(){
        let mut input=json!({"policy":{"maximumSamples":1024,"maximumSpans":3,"windowMicroseconds":20_000,
                "minimumRms":0.0001,"bands":[{"lowHz":200,"highHz":400},{"lowHz":400,"highHz":700},
                    {"lowHz":700,"highHz":1100},{"lowHz":1100,"highHz":1600}]},
            "signal":{"shape":[1,1,640],"values":vec![0.0;640]},
            "sampleRate":16000,"channel":0,"spans":[{"phone":"a","register":"low","startSample":0,"endSample":640}]});
        let run=|value:&Value|observe(value,&mut Budget::new(1_000_000,1_000_000),&AtomicBool::new(false));
        assert!(run(&input).unwrap()["observations"].as_array().unwrap().is_empty());
        input["signal"]["values"]=json!((0..640).map(|i|(std::f64::consts::TAU*550.*i as f64/16000.).sin()*0.1).collect::<Vec<_>>());
        let measured=run(&input).unwrap();
        assert_eq!(measured["sampleRate"],16000);
        let bands=measured["observations"][0]["envelope"].as_array().unwrap();
        assert!(bands[1].as_f64().unwrap()>bands[0].as_f64().unwrap());
        assert!(bands[1].as_f64().unwrap()>bands[2].as_f64().unwrap());
    }
}
