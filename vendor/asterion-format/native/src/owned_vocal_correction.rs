//! Bounded phase-synchronous pitch correction on one actual voiced interval.
use super::{amount,number,size,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(super) fn pitch(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let calibration=&program["calibration"];
    if calibration["independent"]!=true||calibration["revision"].as_str().is_none_or(str::is_empty)||
        calibration["evidence"].as_array().is_none_or(Vec::is_empty){
        return Err("E_EVIDENCE: local vocal repair requires its independent calibration scope".into());
    }
    let mut signal=Signal::read(&inputs["signal"],b,c)?;
    let sample_rate=size(&inputs["sampleRate"])?;
    let start=size(&inputs["startSample"])?;let end=size(&inputs["endSample"])?;
    let target=number(&inputs["targetHz"])?;
    let edits=end.checked_sub(start).ok_or("E_RANGE: exact vocal edit order")?;
    let minimum=number(&program["minimumFrequencyHz"])?;let maximum=number(&program["maximumFrequencyHz"])?;
    let minimum_rms=number(&program["minimumRms"])?;let trough=number(&program["maximumNormalizedTrough"])?;
    let max_cents=number(&program["maximumCorrectionCents"])?;let verification_cents=number(&program["maximumErrorCents"])?;
    let drift_cents=number(&program["maximumSourceDriftCents"])?;
    if edits>size(&program["maximumEditSamples"])?||end>signal.samples||edits==0||sample_rate==0||
        !(minimum>0.&&minimum<=target&&target<=maximum&&maximum<sample_rate as f64/4.)||
        !(trough>0.&&trough<1.&&minimum_rms>0.&&max_cents>0.&&verification_cents>0.&&drift_cents>0.){
        return Err("E_SCOPE: admitted voiced correction range and real performance clock".into());
    }
    let sr=sample_rate as f64;let lag_min=(sr/maximum).floor().max(2.)as usize;
    let lag_max=((sr/minimum).ceil()as usize).checked_add(1).ok_or("E_LIMIT: vocal lag maximum")?;
    let channel=size(&program["analysisChannel"])?;
    if channel>=signal.channels||start<lag_max||end.checked_add(lag_max).is_none_or(|right|right>signal.samples){
        return Err("E_SCOPE: actual lead-in and release support for one voiced edit".into());
    }
    let fade=size(&program["edgeFadeSamples"])?.max(lag_max);
    let radius=lag_max.checked_mul(2).ok_or("E_LIMIT: voiced analysis support")?;
    if edits<=fade.checked_mul(2).and_then(|n|n.checked_add(radius.checked_mul(4)?)).ok_or("E_LIMIT: exact voiced edit extent")?{
        return Err("E_SCOPE: selected interval cannot independently observe a stable voiced interior".into());
    }
    let curve_len=lag_max.checked_add(1).ok_or("E_LIMIT: voiced difference curve")?;
    b.reserve(amount(curve_len,8)?)?;
    let mut curve=vec![0.;curve_len];
    let center=start+edits/2;
    let inspection=[start+fade+radius,center,end-fade-radius];
    let analyze=|data:&[f64],sample:usize,curve:&mut [f64],b:&mut Budget,c:&AtomicBool|->Result<f64>{
        let channel_start=channel*signal.samples;
        super::vocal_pitch::estimate(&data[channel_start+sample-radius..=channel_start+sample+radius],
            lag_min,lag_max,minimum_rms,trough,curve,b,c)?.map(|(period,_)|sr/period)
            .ok_or_else(||"E_EVIDENCE: no reliable voiced period in the selected actual waveform".into())
    };
    let mut prior=[0.;3];
    for (out,at) in prior.iter_mut().zip(inspection){*out=analyze(&signal.values,at,&mut curve,b,c)?;}
    let cents=|a:f64,z:f64|1200.*libm::log2(a/z);
    let measured=prior[1];
    if prior.iter().any(|hz|cents(*hz,measured).abs()>drift_cents)||cents(target,measured).abs()>max_cents{
        return Err("E_SCOPE: existing voiced region or requested correction exceeds the calibrated stable register".into());
    }
    let old_period=sr/measured;let new_period=sr/target;
    // Locate a reproducible waveform phase on the original analysis channel.
    // Map each synthesized pulse to the closest actual pulse, keeping track of
    // the same absolute phase across all channels. No speaker fit is performed.
    let phase_span=old_period.ceil()as usize;
    b.charge((phase_span as u64).checked_mul(5).ok_or("E_LIMIT: voiced phase search")?,c)?;
    let anchor=(center..center+phase_span).max_by(|a,z|signal.value(channel,*a).abs().total_cmp(&signal.value(channel,*z).abs()))
        .ok_or("E_EVIDENCE: measured voiced phase")?as f64;
    let count=edits.checked_mul(signal.channels).ok_or("E_LIMIT: vocal correction buffer")?;
    b.reserve(amount(count,8)?)?;
    let mut corrected=vec![0.;count];
    let channel_stride=signal.samples;
    for i in start..end{
        b.charge((signal.channels as u64).checked_mul(98).and_then(|n|n.checked_add(96)).ok_or("E_LIMIT: phase overlap work")?,c)?;
        let time=i as f64;
        let cycle=((time-anchor)/new_period).floor()as i64;
        let mut weight=0f64;
        for pulse in cycle-2..=cycle+2{
            let delay=time-(anchor+pulse as f64*new_period);
            if delay.abs()>=old_period{continue;}
            let target_time=anchor+pulse as f64*new_period;
            let source_center=anchor+((target_time-anchor)/old_period).round()*old_period;
            let source_time=source_center+delay;
            if source_time<0.||source_time>=signal.samples.saturating_sub(1)as f64{continue;}
            let left=source_time.floor()as usize;let unit=source_time-left as f64;
            let window=0.5+0.5*libm::cos(std::f64::consts::PI*delay/old_period);
            weight+=window;
            for ch in 0..signal.channels{
                corrected[ch*edits+i-start]+=window*(signal.value(ch,left)*(1.-unit)+signal.value(ch,left+1)*unit);
            }
        }
        if weight<=1e-12{return Err("E_EVIDENCE: pitch-synchronous grains do not cover the requested target".into());}
        let distance=(i-start).min(end-1-i);
        let x=(distance as f64/fade as f64).min(1.);let x=x*x*(3.-2.*x);
        for ch in 0..signal.channels{
            let sample=ch*edits+i-start;corrected[sample]=signal.value(ch,i)*(1.-x)+corrected[sample]/weight*x;
        }
    }
    let samples=signal.samples; // end the immutable closure borrow before modifying the signal
    for ch in 0..signal.channels{
        b.charge(edits as u64,c)?;
        signal.values[ch*channel_stride+start..ch*channel_stride+end].copy_from_slice(&corrected[ch*edits..(ch+1)*edits]);
    }
    b.release(amount(count,8)?);drop(corrected);
    let mut after=[0.;3];
    for (i,sample) in inspection.into_iter().enumerate(){
        let anchor=channel*samples+sample;
        let period=super::vocal_pitch::estimate(&signal.values[anchor-radius..=anchor+radius],
            lag_min,lag_max,minimum_rms,trough,&mut curve,b,c)?.ok_or("E_EVIDENCE: repaired waveform has no observed voiced period")?.0;
        after[i]=sr/period;
    }
    if after.iter().any(|hz|cents(*hz,target).abs()>verification_cents){
        return Err("E_EVIDENCE: repaired waveform does not meet the calibrated target at all observed anchors".into());
    }
    b.release(amount(curve_len,8)?);drop(curve);
    let output=signal.output(b)?;signal.release(b);
    Ok(json!({"signal":output,"sampleRate":sample_rate,"clock":{"samples":samples,"rate":sample_rate},
        "state":null,"measurement":{"startSample":start,"endSample":end,"edgeFadeSamples":fade,"requestedHz":target,
            "beforeHz":prior,"afterHz":after,"anchors":inspection,"calibrationRevision":calibration["revision"],
            "untouchedOutsideInterval":true,"speakerIdentityReestimated":false,"perceptualAcceptance":"pending"}}))
}

#[cfg(test)]
mod deferred{
    use super::*;
    #[test]
    fn voiced_pitch_repair_preserves_every_unselected_pcm_sample()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,10_000_000);
        let original=(0..2400).map(|i|0.2*libm::sin(std::f64::consts::TAU*i as f64/40.)).collect::<Vec<_>>();
        let program=json!({"calibration":{"independent":true,"revision":"analytic-fixture","evidence":["not-a-speaker"]},
            "minimumFrequencyHz":250.,"maximumFrequencyHz":650.,"minimumRms":0.001,"maximumNormalizedTrough":0.18,
            "maximumCorrectionCents":700.,"maximumErrorCents":75.,"maximumSourceDriftCents":30.,
            "maximumEditSamples":2000,"edgeFadeSamples":80,"analysisChannel":0});
        let request=json!({"signal":{"shape":[1,1,original.len()],"values":original},"sampleRate":16000,
            "startSample":500,"endSample":2000,"targetHz":480.});
        let repaired=pitch(&program,&request,&mut b,&c)?;
        assert_eq!(repaired["clock"]["samples"],2400);
        for i in (0..500).chain(2000..2400){assert_eq!(repaired["signal"]["values"][i],request["signal"]["values"][i]);}
        assert_ne!(repaired["signal"]["values"][1200],request["signal"]["values"][1200]);
        Ok(())
    }
}
