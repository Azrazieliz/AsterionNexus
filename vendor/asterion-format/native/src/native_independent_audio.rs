//! Independent observations of retained decoded conventional audio. Never
//! substitutes renderer diagnostics for samples or labels a voice identity.
use super::*;

struct Signal { rate:u64, samples:Vec<f64> }
fn signal(value:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Signal>{
    let rate=value["sampleRate"].as_u64().filter(|n|(8000..=384000).contains(n)).ok_or("E_RANGE: confirmed independent audio clock")?;
    let frames=count(&value["frames"])?;let channels=count(&value["channels"])?;
    let channel=usize::try_from(spec["channel"].as_u64().ok_or("E_TYPE: frozen independent audio channel")?)?;
    let total=frames.checked_mul(channels).ok_or("E_LIMIT: decoded PCM extent")?;
    if total>count(&spec["maximumElements"])?||channel>=channels||channels>64{return Err("E_LIMIT: bounded independent PCM/channel extent".into());}
    let audio=&value["audio"];
    let mut samples=Vec::new();samples.try_reserve_exact(frames)?;
    let admitted_sample=|value:&Value|->Result<f64>{
        // Float PCM need not be normalized to unity. Preserve finite
        // actual overshoots, but bound the independent arithmetic domain.
        let x=number(value)?;
        if x.abs()>256.{return Err("E_NUMERIC: independent PCM outside observation domain".into());}
        Ok(x)
    };
    if audio.is_object(){
        let shape=list(&audio["shape"])?;
        let pcm=list(&audio["values"])?;
        if shape.len()!=2||shape[0].as_u64()!=Some(frames as u64)||shape[1].as_u64()!=Some(channels as u64)||
            audio["dtype"]!="float64"||pcm.len()!=total{return Err("E_INTEGRITY: independent typed PCM extent".into());}
        for frame in pcm.chunks_exact(channels){b.charge(channels as u64+1,0)?;samples.push(admitted_sample(&frame[channel])?);}
    }else{
        let rows=list(audio)?;
        if rows.len()!=frames{return Err("E_INTEGRITY: independent frame extent".into());}
        for row in rows{
            b.charge(channels as u64+1,0)?;
            let frame=list(row)?;
            if frame.len()!=channels{return Err("E_INTEGRITY: independent decoded channel extent".into());}
            samples.push(admitted_sample(&frame[channel])?);
        }
    }
    Ok(Signal{rate,samples})
}
fn decay_profile(signal:&Signal,band:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<(f64,f64,usize)>>{
    let low=positive(&band["lowHz"])?;let high=positive(&band["highHz"])?;
    if high<=low||high>=signal.rate as f64/2.{return Err("E_RANGE: independent acoustic band must fit below Nyquist".into());}
    let skip=usize::try_from(spec["excludeInitialFrames"].as_u64().ok_or("E_TYPE: frozen acoustic direct-arrival exclusion")?)?;
    if skip>=signal.samples.len(){return Ok(None);}
    let a=(-2.*std::f64::consts::PI*low/signal.rate as f64).exp();
    let z=(-2.*std::f64::consts::PI*high/signal.rate as f64).exp();
    // Two causal one-pole filters form an independently specified band.
    // Use the entire prefix to establish their state before the fit.
    let mut energy=Vec::new();energy.try_reserve_exact(signal.samples.len()-skip)?;
    let(mut slow,mut fast)=(0.,0.);
    for (i,&sample) in signal.samples.iter().enumerate(){
        b.charge(12,0)?;
        slow=a*slow+(1.-a)*sample;fast=z*fast+(1.-z)*sample;
        if i>=skip{energy.push((fast-slow).powi(2));}
    }
    let(mut sum,mut sx,mut sy,mut sxx,mut sxy,mut syy)=(0.,0.,0.,0.,0.,0.);
    for value in energy.iter_mut().rev(){b.charge(2,0)?;sum+=*value;*value=sum;}
    if sum<=positive(&spec["minimumEnergy"])?{return Ok(None);}
    let top=number(&spec["fitStartDb"])?;let end=number(&spec["fitEndDb"])?;
    if !(end<top&&top<0.&&end>=-90.){return Err("E_RANGE: frozen acoustic decay fit interval".into());}
    let mut n=0usize;
    for (i,&tail) in energy.iter().enumerate(){
        b.charge(12,0)?;if tail==0.{continue;}
        let y=10.*(tail/sum).log10();
        if y>end&&y<=top{
            let x=i as f64/signal.rate as f64;n+=1;sx+=x;sy+=y;sxx+=x*x;sxy+=x*y;syy+=y*y;
        }
    }
    // A clipped tail that never reaches the independently stated floor
    // provides incomplete evidence, not an extrapolated successful result.
    let last=*energy.last().ok_or("E_INTERNAL: actual acoustic tail")?;
    if last>0.&&10.*(last/sum).log10()>end{return Ok(None);}
    if n<count(&spec["minimumFitSamples"])?{return Ok(None);}
    let n64=n as f64;
    let dx=n64*sxx-sx*sx;let dy=n64*syy-sy*sy;let covariance=n64*sxy-sx*sy;
    if dx<=0.||dy<=0.||covariance>=0.{return Ok(None);}
    let slope=covariance/dx;
    let r2=(covariance*covariance/(dx*dy)).clamp(0.,1.);
    let minimum=positive(&spec["minimumFitR2"])?;
    if minimum>1.{return Err("E_RANGE: independent decay fit quality".into());}
    let estimate=-60./slope;
    Ok((estimate.is_finite()&&r2>=minimum).then_some((estimate,r2,n)))
}
pub(super) fn decay(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let actual=signal(actual,spec,b)?;let truth=signal(truth,spec,b)?;
    if actual.rate!=truth.rate{return Err("E_INCOMPATIBLE: independently decoded acoustic clocks".into());}
    let bands=list(&spec["bands"])?;
    if bands.is_empty()||bands.len()>count(&spec["maximumChecks"])?{return Err("E_LIMIT: bounded independent acoustic bands".into());}
    let scale=positive(&spec["scale"])?;let(mut measures,mut worst)=(Vec::new(),0f64);
    for band in bands{
        b.branch()?;
        let Some((a,ar,an))=decay_profile(&actual,band,spec,b)?else{return Ok(None)};
        let Some((t,tr,tn))=decay_profile(&truth,band,spec,b)?else{return Ok(None)};
        worst=worst.max((a-t).abs()/scale);
        measures.push(json!({"band":band,"actualEstimatedSeconds":a,"truthEstimatedSeconds":t,
            "actualFitR2":ar,"truthFitR2":tr,"actualFitSamples":an,"truthFitSamples":tn}));
    }
    measured(worst,measures.len(),json!({"bands":measures,"method":"independent-filtered-Schroeder-tail-fit",
        "scope":"observed decay only; does not establish room topology, listening quality or stability outside measured ranges"}))
}

pub(super) fn arrivals(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let a=&actual["response"];let t=&truth["response"];
    let Some(origin)=t["originFrame"].as_u64()else{return Ok(None);};
    if a["originFrame"].as_u64()!=Some(origin){return Err("E_INCOMPATIBLE: independently measured acoustic origins".into());}
    let a=signal(a,spec,b)?;let t=signal(t,spec,b)?;
    if a.rate!=t.rate{return Err("E_INCOMPATIBLE: independently measured acoustic clocks".into());}
    let windows=list(&truth["windows"])?;
    if windows.is_empty()||windows.len()>count(&spec["maximumChecks"])?{return Err("E_LIMIT: bounded independent arrival windows".into());}
    let shift=count(&spec["maximumLag"])?;
    let shift_signed=isize::try_from(shift)?;
    let lag_scale=positive(&spec["lagScaleFrames"])?;let level_scale=positive(&spec["levelScaleDb"])?;
    let correlation_scale=positive(&spec["correlationScale"])?;
    let floor=positive(&spec["minimumMeanSquare"])?;let missing=positive(&spec["missingArrivalLoss"])?;
    let mut next_start=0;let mut worst=0f64;let mut results=Vec::new();
    let moments=|samples:&[f64],b:&mut Budget<'_>|->Result<(f64,f64)>{
        b.charge((samples.len()as u64).checked_mul(5).ok_or("E_LIMIT: independent arrival window work")?,0)?;
        let n=samples.len()as f64;let mean=samples.iter().sum::<f64>()/n;
        Ok((mean,samples.iter().map(|x|(*x-mean).powi(2)).sum::<f64>()))
    };
    for window in windows{
        b.branch()?;
        let start=usize::try_from(window["startFrame"].as_u64().ok_or("E_TYPE: held-out arrival start")?)?;
        let end=usize::try_from(window["endFrame"].as_u64().ok_or("E_TYPE: held-out arrival end")?)?;
        if start<shift||start-shift<next_start||end.saturating_sub(start)<4||end>t.samples.len(){
            return Err("E_RANGE: disjoint held-out arrival windows and lead-in".into());
        }
        next_start=end.checked_add(shift).ok_or("E_LIMIT: expanded held-out acoustic arrival window")?;
        if next_start>a.samples.len(){return Ok(None);}
        let target=&t.samples[start..end];let n=target.len()as f64;
        let (mean,energy)=moments(target,b)?;if energy/n<floor{return Ok(None);}
        let mut best:Option<(f64,isize,f64)>=None;
        for lag in -shift_signed..=shift_signed{
            b.branch()?;
            let segment=&a.samples[start.checked_add_signed(lag).ok_or("E_LIMIT: acoustic shift")?..
                end.checked_add_signed(lag).ok_or("E_LIMIT: acoustic shift")?];
            let (other,observed)=moments(segment,b)?;if observed/n<floor{continue;}
            b.charge((segment.len()as u64).checked_mul(5).ok_or("E_LIMIT: independent arrival correlation")?,0)?;
            let correlation=(target.iter().zip(segment).map(|(x,y)|(*x-mean)*(*y-other)).sum::<f64>()/(energy*observed).sqrt()).clamp(-1.,1.);
            if best.is_none_or(|(c,old,_)|correlation>c||(correlation==c&&lag.abs()<old.abs())){
                best=Some((correlation,lag,10.*(observed/energy).log10()));
            }
        }
        match best{
            None=>{worst=worst.max(missing);results.push(json!({"window":window,"status":"expected-arrival-not-observed"}));}
            Some((corr,lag,level))=>{
                worst=worst.max((lag.unsigned_abs()as f64/lag_scale).max(level.abs()/level_scale).max((1.-corr)/correlation_scale));
                results.push(json!({"window":window,"lagFrames":lag,"levelErrorDb":level,"correlation":corr}));
            }
        }
    }
    measured(worst,results.len(),json!({"sampleRate":a.rate,"windows":results,
        "scope":"calibrated direct and reflected arrival windows only; no inferred mesh or listening-quality claim"}))
}


pub(super) fn period(samples:&[f64],rate:u64,spec:&Value,b:&mut Budget<'_>)->Result<Option<f64>>{
    let low=positive(&spec["minimumHz"])?;let high=positive(&spec["maximumHz"])?;
    if !(low<high&&high<(rate as f64)/2.){return Err("E_RANGE: frozen phonetic clock search".into());}
    let first=(rate as f64/high).ceil().max(2.)as usize;
    let last=(rate as f64/low).floor()as usize;
    if first>last||last>=samples.len()/2{return Err("E_RANGE: actual voice window cannot observe the frozen pitch search".into());}
    let span=samples.len()-last;
    let mut total_energy=0.;
    b.charge((samples.len()as u64).checked_mul(6).ok_or("E_LIMIT: voice energy work")?,0)?;
    let mean=samples.iter().sum::<f64>()/samples.len()as f64;
    for v in samples{total_energy+=(*v-mean).powi(2);}
    if total_energy/(samples.len()as f64)<positive(&spec["minimumVariance"])?{return Ok(None);}
    let threshold=positive(&spec["differenceThreshold"])?;
    if threshold>=1.{return Err("E_RANGE: frozen voice periodicity threshold".into());}
    let mut normalized=Vec::new();normalized.try_reserve_exact(last+1)?;normalized.push(1.);
    let mut accumulated=0.;
    for lag in 1..=last{
        b.charge((span as u64).checked_mul(4).and_then(|n|n.checked_add(8)).ok_or("E_LIMIT: voice period search")?,0)?;
        let mut difference=0.;
        for i in 0..span{difference+=(samples[i]-samples[i+lag]).powi(2);}
        accumulated+=difference;
        normalized.push(if accumulated==0.{1.}else{difference*lag as f64/accumulated});
    }
    let Some(mut lag)=(first..=last).find(|i|normalized[*i]<threshold)else{return Ok(None)};
    while lag<last&&normalized[lag+1]<normalized[lag]{b.charge(1,0)?;lag+=1;}
    // A lower/upper endpoint is still a valid discrete result. Only refine
    // when the measured curve has both neighbours inside the frozen range.
    let mut fitted=lag as f64;
    if lag>first&&lag<last{
        let(left,mid,right)=(normalized[lag-1],normalized[lag],normalized[lag+1]);
        let divisor=left-2.*mid+right;
        if divisor>1e-12{fitted+=(0.5*(left-right)/divisor).clamp(-0.5,0.5);}
    }
    Ok(Some(rate as f64/fitted))
}
pub(super) fn pitch(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let actual=signal(actual,spec,b)?;
    if truth["sampleRate"].as_u64()!=Some(actual.rate){return Err("E_INCOMPATIBLE: independently annotated and decoded pitch clocks".into());}
    let windows=list(&truth["windows"])?;
    if windows.len()>count(&spec["maximumChecks"])?{return Err("E_LIMIT: admitted voice windows".into());}
    let scale=positive(&spec["centsScale"])?;
    let mismatch=positive(&spec["voicingMismatchLoss"])?;
    // This worked equation is in samples, not a second copy of the cents score.
    let in_samples=spec["metric"]=="D12/singing_period_samples";
    let(mut worst,mut prior)=(0f64,0usize);let mut observations=Vec::new();
    for row in windows{
        b.branch()?;
        let start=usize::try_from(row["startFrame"].as_u64().ok_or("E_TYPE: independent pitch window start")?)?;
        let stop=count(&row["endFrame"])?;
        if start<prior||stop<=start||stop>actual.samples.len(){return Err("E_RANGE: ordered independent voice windows".into());}
        prior=stop;
        let expected=if row["voiced"]==true{
            let value=positive(&row["frequencyHz"])?;
            if value<positive(&spec["minimumHz"])?||value>positive(&spec["maximumHz"])?{return Err("E_RANGE: held-out F0 outside the observed regime".into());}
            Some(value)
        }else if row["voiced"]==false&&row.get("frequencyHz").is_some_and(Value::is_null){None}
        else{return Ok(None)};
        let got=period(&actual.samples[start..stop],actual.rate,spec,b)?;
        let cents=got.zip(expected).map(|(a,t)|1200.*(a/t).log2());
        let loss=match (got,expected){
            (Some(a),Some(t)) if in_samples=>(actual.rate as f64/a-actual.rate as f64/t).abs(),
            (Some(_),Some(_))=>cents.unwrap_or(0.).abs()/scale,(None,None)=>0.,_=>mismatch};
        worst=worst.max(loss);
        let mut observation=json!({"startFrame":start,"endFrame":stop,"observedHz":got,"annotatedHz":expected,"errorCents":cents,"loss":loss});
        if in_samples{
            observation["observedPeriodSamples"]=json!(got.map(|hz|actual.rate as f64/hz));
            observation["annotatedPeriodSamples"]=json!(expected.map(|hz|actual.rate as f64/hz));
        }
        observations.push(observation);
    }
    measured(worst,observations.len(),json!({"windows":observations,"method":"independent cumulative mean normalized difference",
        "scope":"observed periodicity and F0 only; does not establish intelligibility, lyric accuracy or speaker identity"}))
}

pub(super) fn stem_sum(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let Some(origin)=truth["commonOriginFrame"].as_u64().filter(|_|truth["linearMix"]==true)else{return Ok(None);};
    let mix_value=&actual["mix"];
    let Some(mix_origin)=mix_value["originFrame"].as_u64()else{return Ok(None);};
    if mix_origin!=origin{return Err("E_INCOMPATIBLE: independently decoded mix origin differs from the frozen selection".into());}
    let components=list(&actual["components"])?;let expected=list(&truth["components"])?;
    if expected.is_empty()||expected.len()>count(&spec["maximumChecks"])?||components.len()!=expected.len(){
        return Err("E_INTEGRITY: independently enumerated complete stem set required".into());
    }
    let frames=count(&mix_value["frames"])?;let channels=count(&mix_value["channels"])?;
    let total=frames.checked_mul(channels).and_then(|n|n.checked_mul(components.len()+1)).ok_or("E_LIMIT: aggregate stem PCM extent")?;
    if total>count(&spec["maximumElements"])?{return Err("E_RESOURCE_EXHAUSTED: aggregate mixed/stem PCM extent".into());}
    let mix=signal(mix_value,spec,b)?;
    let mut input:BTreeSet<&str>=BTreeSet::new();
    let mut sum=vec![0.;frames];
    for frozen in expected{
        b.branch()?;
        let id=operative::field(frozen,"id")?;
        if !input.insert(id){return Err("E_INTEGRITY: duplicate held-out stem identity".into());}
        let gain=number(&frozen["gain"])?;
        if gain.abs()>32.{return Err("E_RANGE: frozen independent stem gain domain".into());}
        b.charge(components.len()as u64,0)?;
        let mut matches=components.iter().filter(|row|row["id"]==id);
        let row=matches.next().ok_or("E_INTEGRITY: an independently required playable component is missing")?;
        if matches.next().is_some(){return Err("E_INTEGRITY: ambiguous independently selected stem".into());}
        let Some(stem_origin)=row["audio"]["originFrame"].as_u64()else{return Ok(None);};
        if stem_origin!=origin{return Err("E_INCOMPATIBLE: independently decoded stem origin differs from the frozen selection".into());}
        if row["audio"]["frames"].as_u64()!=Some(frames as u64)||row["audio"]["channels"].as_u64()!=Some(channels as u64){
            return Err("E_INCOMPATIBLE: independently decoded stem/mix frame or channel extent".into());
        }
        let track=signal(&row["audio"],spec,b)?;
        if track.rate!=mix.rate{return Err("E_INCOMPATIBLE: independently decoded stem/mix rates".into());}
        b.charge((frames as u64).checked_mul(4).ok_or("E_LIMIT: actual independent stem sum work")?,0)?;
        for (total,sample) in sum.iter_mut().zip(track.samples){*total+=sample*gain;}
    }
    let scale=positive(&spec["scale"])?;let(mut squared,mut peak)=(0.,0f64);
    for (a,t) in mix.samples.iter().zip(sum){b.charge(5,0)?;let difference=(a-t)/scale;squared+=difference*difference;peak=peak.max(difference.abs());}
    measured(peak,frames,json!({"normalizedPeakResidual":peak,"normalizedRmsResidual":(squared/frames as f64).sqrt(),"countedStems":expected.len(),
        "sampleRate":mix.rate,"channel":spec["channel"],"scope":"independently specified linear bus; nonlinear mastering and perceptual quality require separate evidence"}))
}

#[cfg(test)]
mod future_audio_observations{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn held_out_arrival_detects_a_shift_and_calibrated_level_change()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let track=|samples:Vec<f64>|json!({"originFrame":0,"sampleRate":16000,"channels":1,"frames":samples.len(),
            "audio":{"shape":[samples.len(),1],"dtype":"float64","values":samples}});
        let pulse=[0.6,-0.2,0.7,-0.3];
        let mut reference=vec![0.;28];reference[10..14].copy_from_slice(&pulse);
        let mut changed=vec![0.;28];for (dst,x) in changed[11..15].iter_mut().zip(pulse){*dst=x*0.5;}
        let actual=json!({"response":track(changed)});
        let truth=json!({"response":track(reference),"windows":[{"startFrame":8,"endFrame":16}]});
        let spec=json!({"channel":0,"maximumElements":28,"maximumChecks":2,"maximumLag":2,
            "lagScaleFrames":1.,"levelScaleDb":6.,"correlationScale":0.1,"minimumMeanSquare":1e-8,"missingArrivalLoss":3.});
        let observed=arrivals(&actual,&truth,&spec,&mut b)?.unwrap();
        assert!(observed.loss>1.0&&observed.loss<1.01);
        assert_eq!(arrivals(&json!({"response":track(vec![0.;28])}),&truth,&spec,&mut b)?.unwrap().loss,3.);
        Ok(())
    }

    #[test]
    fn linear_stems_need_an_observed_common_selection_origin()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let track=|samples:Vec<f64>|json!({"originFrame":0,"sampleRate":8000,"channels":1,"frames":3,"audio":
            {"shape":[3,1],"dtype":"float64","values":samples}});
        let mut actual=json!({"mix":track(vec![0.5,-0.5,0.]),"components":[{"id":"a","audio":track(vec![0.5,0.,0.])},
            {"id":"b","audio":track(vec![0.,-0.25,0.])}]});
        let truth=json!({"linearMix":true,"commonOriginFrame":0,"components":[{"id":"a","gain":1.},{"id":"b","gain":2.}]});
        let spec=json!({"channel":0,"maximumElements":9,"maximumChecks":2,"scale":1.});
        assert_eq!(stem_sum(&actual,&truth,&spec,&mut b)?.unwrap().loss,0.);
        actual["components"][1]["audio"]["originFrame"]=Value::Null;
        assert!(stem_sum(&actual,&truth,&spec,&mut b)?.is_none());
        actual["components"][1]["audio"]["originFrame"]=json!(1);
        assert!(stem_sum(&actual,&truth,&spec,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn pitch_is_measured_from_pcm_and_silence_cannot_certify_expected_voicing()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let spec=json!({"channel":0,"maximumElements":320,"maximumChecks":2,"minimumHz":200.,
            "maximumHz":500.,"differenceThreshold":0.12,"minimumVariance":0.00001,"voicingMismatchLoss":2.,"centsScale":50.});
        let wave=(0..320).map(|i|(2.*std::f64::consts::PI*i as f64/20.).sin()*0.5).collect::<Vec<_>>();
        let mut actual=json!({"sampleRate":8000,"frames":320,"channels":1,
            "audio":{"shape":[320,1],"dtype":"float64","values":wave}});
        let truth=json!({"sampleRate":8000,"windows":[{"startFrame":0,"endFrame":320,"voiced":true,"frequencyHz":400.}]});
        assert!(pitch(&actual,&truth,&spec,&mut b)?.unwrap().loss<0.1);
        actual["audio"]["values"]=json!(vec![0.;320]);
        assert_eq!(pitch(&actual,&truth,&spec,&mut b)?.unwrap().loss,2.);
        Ok(())
    }

    #[test]
    fn exact_audio_identity_does_not_make_silence_a_valid_room_observation()->Result<()>{
        let cancelled=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits::default(),&cancelled);
        let actual=json!({"sampleRate":16000,"frames":32,"channels":1,
            "audio":{"shape":[32,1],"dtype":"float64","values":vec![0.;32]}});
        let spec=json!({"channel":0,"maximumElements":32,"maximumChecks":2,"scale":1.,
            "excludeInitialFrames":0,"minimumFitSamples":8,"minimumEnergy":0.0001,
            "fitStartDb":-5.,"fitEndDb":-25.,"minimumFitR2":0.9,"bands":[{"lowHz":150.,"highHz":800.}]});
        assert!(decay(&actual,&actual,&spec,&mut budget)?.is_none());
        let mut wrong=actual.clone();wrong["audio"]["shape"]=json!([16,2]);
        assert!(decay(&wrong,&actual,&spec,&mut budget).is_err());
        Ok(())
    }
}
