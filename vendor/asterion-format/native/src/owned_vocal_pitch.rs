//! Source-independent waveform observation for scoped E06 pitch acceptance.
//! The admitted Hz interval comes from a calibration profile, not the desired
//! note. The desired note is read only after the actual lag estimate.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::sync::atomic::AtomicBool;

fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact vocal observation extent")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite vocal observation parameter".into())}
fn positive(v:&Value)->Result<f64>{let v=finite(v)?;if v<=0.{return Err("E_RANGE: positive vocal observation parameter".into());}Ok(v)}
fn array(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: vocal observation rows".into())}
fn allocate(n:usize,each:u64,b:&mut Budget)->Result<()>{
    b.reserve((n as u64).checked_mul(each).ok_or("E_LIMIT: vocal observation storage")?)
}
fn clock(v:&Value,n:usize,value:&str,domain:impl Fn(f64)->bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<(usize,f64)>>{
    let points=array(v)?;
    allocate(points.len(),16,b)?;
    let mut result=Vec::with_capacity(points.len());
    for x in points {
        b.charge(6,c)?;
        let sample=count(&x["sample"])?;let value=finite(&x[value])?;
        if sample>=n||!domain(value)||result.last().is_some_and(|(previous,_)|*previous>=sample){
            return Err("E_SCOPE: admitted and strictly ordered vocal observation clock".into());
        }
        result.push((sample,value));
    }
    if result.is_empty(){return Err("E_SCOPE: complete vocal trajectory required".into());}
    Ok(result)
}
fn at(points:&[(usize,f64)],sample:usize)->f64{
    let endpoint=points.partition_point(|(s,_)|*s<=sample);
    if endpoint==0{return points[0].1;}
    if endpoint==points.len(){return points[endpoint-1].1;}
    let (a,lo)=points[endpoint-1];let (b,hi)=points[endpoint];
    let t=(sample-a)as f64/(b-a)as f64;
    lo*(1.-t)+hi*t
}
pub(super) fn estimate(samples:&[f64], minimum_lag:usize, maximum_lag:usize, minimum_rms:f64, trough:f64,
            curve:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
    if samples.len()<=maximum_lag||curve.len()<=maximum_lag||minimum_lag<2{return Err("E_RANGE: lag measurement support".into());}
    let overlap=samples.len()-maximum_lag;
    b.charge((samples.len()as u64).saturating_mul(4),c)?;
    let mean=samples.iter().sum::<f64>()/samples.len()as f64;
    let rms=libm::sqrt(samples.iter().map(|value|(value-mean).powi(2)).sum::<f64>()/samples.len()as f64);
    if rms<minimum_rms{return Ok(None);}
    let mut cumulative=0.0;
    curve[0]=1.0;
    // Fixed support prevents long lags from winning merely because the
    // comparison contained fewer samples. Cumulative normalization removes
    // amplitude dependence; the first sufficiently deep trough avoids using
    // an arbitrary multiple of the fundamental period.
    for lag in 1..=maximum_lag{
        b.charge((overlap as u64).saturating_mul(4).saturating_add(5),c)?;
        let raw=(0..overlap).map(|p|(samples[p]-samples[p+lag]).powi(2)).sum::<f64>();
        cumulative+=raw;
        curve[lag]=if cumulative>0.{raw*lag as f64/cumulative}else{1.};
    }
    let Some(lag)=(minimum_lag..maximum_lag).find(|&lag|
        curve[lag]<=trough&&curve[lag]<=curve[lag-1]&&curve[lag]<curve[lag+1])else{return Ok(None);};
    let (a,y,z)=(curve[lag-1],curve[lag],curve[lag+1]);
    let denominator=a-2.*y+z;
    let fractional=if denominator>0.{(0.5*(a-z)/denominator).clamp(-0.5,0.5)}else{0.};
    Ok(Some((lag as f64+fractional,1.-y)))
}
pub(super) fn measure(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rate=count(&inputs["sampleRate"])?;
    let shape=array(&inputs["audio"]["shape"])?;
    if shape.len()!=3||count(&shape[0])?!=1||rate==0{return Err("E_SHAPE: actual decoded NCT vocal waveform and clock".into());}
    let channels=count(&shape[1])?;let samples=count(&shape[2])?;let channel=count(&program["analysisChannel"])?;
    let raw=array(&inputs["audio"]["values"])?;
    if channel>=channels||samples==0||channels.checked_mul(samples)!=Some(raw.len()){
        return Err("E_SHAPE: vocal waveform or selected analysis channel extent".into());
    }
    let calibration=&program["calibration"];
    if calibration["independent"]!=true||calibration["revision"].as_str().is_none_or(str::is_empty)||
        array(&calibration["evidence"])?.is_empty(){
        return Err("E_SCOPE: actual independent pitch measurement calibration".into());
    }
    let radius=count(&program["windowRadiusSamples"])?;let stride=count(&program["observationStrideSamples"])?;
    let maximum_checks=count(&program["maximumChecks"])?;
    let min_hz=positive(&program["minimumFrequencyHz"])?;let max_hz=positive(&program["maximumFrequencyHz"])?;
    let minimum_rms=positive(&program["minimumRms"])?;let trough=positive(&program["maximumNormalizedTrough"])?;
    let minimum_voicing=positive(&program["minimumExpectedVoicing"])?;
    let minimum_coverage=positive(&program["minimumMeasurementCoverage"])?;
    let max_cents=positive(&program["maximumAbsoluteErrorCents"])?;
    let max_rms_cents=positive(&program["maximumRmsErrorCents"])?;
    if radius==0||stride==0||maximum_checks==0||!(min_hz<max_hz&&max_hz<rate as f64/4.)||
        trough>=1.||minimum_voicing>1.||minimum_coverage>1.{
        return Err("E_RANGE: bounded and calibrated independent pitch measurement policy".into());
    }
    let lower=libm::floor(rate as f64/max_hz).max(2.) as usize;
    let upper=(libm::ceil(rate as f64/min_hz) as usize).checked_add(1).ok_or("E_LIMIT: vocal lag endpoint")?;
    let window=radius.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: vocal measurement window")?;
    let lag_cells=upper.checked_add(2).ok_or("E_LIMIT: vocal lag frontier")?;
    if upper>=window/2||upper<=lower{return Err("E_SCOPE: analysis window cannot support the complete admitted lag interval".into());}
    allocate(samples,8,b)?;
    let source=raw[channel*samples..(channel+1)*samples].iter().map(|value|{
        b.charge(1,c)?;let value=finite(value)?;
        if value.abs()>1.{return Err("E_RANGE: vocal observation requires signed-unit waveform samples".into());}
        Ok(value)
    }).collect::<Result<Vec<_>>>()?;
    let targets=clock(&inputs["pitch"],samples,"valueHz",|hz|hz>0.&&hz<rate as f64/2.,b,c)?;
    let voiced=clock(&inputs["voicing"],samples,"value",|v|(0. ..=1.).contains(&v),b,c)?;
    let units=array(&inputs["units"])?;
    let mut previous_end=0;let mut measured=0usize;let mut applicable=0usize;let mut total=0.;let mut largest=0.0f64;
    let mut observations=Vec::new();allocate(lag_cells,8,b)?;let mut curve=vec![0.0;lag_cells];
    let comparison_work=(voiced.len().ilog2() as u64+targets.len().ilog2() as u64+2)*8;
    for unit in units{
        let start=count(&unit["startSample"])?;let end=count(&unit["endSample"])?;
        if start<previous_end||start>=end||end>samples{return Err("E_SCOPE: actual ordered phonetic alignment spans".into());}
        previous_end=end;
        // The global clock is shared by all units; do not move the observation
        // grid to make a local syllable or abrupt requested glide easier.
        let first=start.checked_add(stride-1).ok_or("E_LIMIT: observation grid")?/stride*stride;
        for sample in (first..end).step_by(stride){
            b.charge(comparison_work,c)?;
            if at(&voiced,sample)<minimum_voicing{continue;}
            if applicable>=maximum_checks{return Err("E_BUDGET: complete pitch observation grid exceeds file-owned policy".into());}
            applicable+=1;allocate(1,2304,b)?;
            let target=at(&targets,sample);
            let stop=sample.checked_add(radius).and_then(|x|x.checked_add(1));
            if sample<radius||stop.is_none_or(|stop|stop>samples){
                observations.push(json!({"sample":sample,"targetHz":target,"state":"insufficient-waveform-boundary-support"}));continue;
            }
            if target<min_hz||target>max_hz{
                observations.push(json!({"sample":sample,"targetHz":target,"state":"target-outside-calibrated-range"}));continue;
            }
            let support=&source[sample-radius..stop.ok_or("E_LIMIT: waveform observation support")?];
            let Some((lag,periodicity))=estimate(support,lower,upper,minimum_rms,trough,&mut curve,b,c)?else{
                observations.push(json!({"sample":sample,"targetHz":target,"state":"insufficient-spoken-periodicity"}));continue;
            };
            let hz=rate as f64/lag;
            if hz<min_hz||hz>max_hz{
                observations.push(json!({"sample":sample,"targetHz":target,"observedHz":hz,"state":"measured-frequency-outside-calibration"}));continue;
            }
            let cents=1200.*libm::log2(hz/target);
            measured+=1;total+=cents*cents;largest=largest.max(cents.abs());
            observations.push(json!({"sample":sample,"targetHz":target,"observedHz":hz,"errorCents":cents,"periodicity":periodicity,
                "state":if cents.abs()<=max_cents{"within-calibrated-tolerance"}else{"different-from-target"}}));
        }
    }
    let coverage=if applicable>0{measured as f64/applicable as f64}else{0.};
    let rms=(measured>0).then(||libm::sqrt(total/measured as f64));
    let state=if coverage<minimum_coverage{"insufficient-independent-periodic-observation"}else if
        largest>max_cents||rms.is_none_or(|value|value>max_rms_cents){"observed-pitch-conflicts-with-request"}else{"within-calibrated-pitch-tolerance"};
    Ok(json!({"measurement":{"schema":"asterion.vocal-pitch-observations/1","state":state,
        "method":"bounded-cumulative-mean-normalized-difference","calibration":calibration,
        "authoritativeIdentityAcceptance":false,"perceptualAcceptance":false,"waveformSampleRate":rate,
        "applicable":applicable,"measured":measured,"coverage":coverage,"rmsErrorCents":rms,
        "maximumAbsoluteErrorCents":(measured>0).then_some(largest),"observations":observations}}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    fn setup(hz:f64,target:f64)->(Value,Value){
        let rate=8000;let samples=4000;
        let signal=(0..samples).map(|p|{
            let phase=std::f64::consts::TAU*hz*p as f64/rate as f64;
            0.3*libm::sin(phase)+0.05*libm::sin(phase*2.)
        }).collect::<Vec<_>>();
        (json!({"sampleRate":rate,"audio":{"shape":[1,1,samples],"values":signal},
            "pitch":[{"sample":0,"valueHz":target}],"voicing":[{"sample":0,"value":1.}],
            "units":[{"startSample":0,"endSample":samples}]}),
        json!({"analysisChannel":0,"windowRadiusSamples":401,"observationStrideSamples":500,"maximumChecks":10,
            "minimumFrequencyHz":60.,"maximumFrequencyHz":600.,"minimumRms":0.001,"maximumNormalizedTrough":0.2,
            "minimumExpectedVoicing":0.8,"minimumMeasurementCoverage":0.8,"maximumAbsoluteErrorCents":8.,
            "maximumRmsErrorCents":5.,"calibration":{"independent":true,"revision":"fixture:0","evidence":["analytic-oracle"]}}))
    }

    #[test]
    fn observed_frequency_does_not_move_to_fit_the_score(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,100_000_000);
        let(inputs,policy)=setup(220.,220.);
        let match_=measure(&policy,&inputs,&mut b,&cancel).unwrap();
        assert_eq!(match_["measurement"]["state"],"within-calibrated-pitch-tolerance");
        let(other_target,other_policy)=setup(220.,330.);
        let miss=measure(&other_policy,&other_target,&mut b,&cancel).unwrap();
        assert_eq!(miss["measurement"]["state"],"observed-pitch-conflicts-with-request");
        let observed=|record:&Value|record["measurement"]["observations"][1]["observedHz"].as_f64().unwrap();
        assert_eq!(observed(&match_),observed(&miss));
        assert!((observed(&miss)-220.).abs()<1.);
    }

    #[test]
    fn unobservable_pitch_and_exhausted_grid_are_not_certified(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,100_000_000);
        let(mut inputs,mut policy)=setup(220.,220.);
        inputs["audio"]["values"]=json!(vec![0.;4000]);
        let absent=measure(&policy,&inputs,&mut b,&cancel).unwrap();
        assert_eq!(absent["measurement"]["state"],"insufficient-independent-periodic-observation");
        policy["maximumChecks"]=json!(1);
        assert!(measure(&policy,&inputs,&mut b,&cancel).is_err());
    }
}
