//! Native Creator readback of measured temporal energy recurrence. The
//! host's original-byte custody and decoded observation are retained; this
//! is a conditional acoustic statistic, not a reconstruction, score, genre,
//! established musical tempo, voice identity, or independent model grade.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn finite(v:&Value,maximum:f64)->Option<f64>{v.as_f64().filter(|n|n.is_finite()&&*n>=0.0&&*n<=maximum)}
fn stats(v:&Value,blocks:u64,lag:u64)->Option<(f64,u64,bool)>{
    let pairs=v["pairs"].as_u64()?;
    if pairs!=blocks.saturating_sub(lag){return None}
    let active=v["activePairs"].as_u64().filter(|n|*n<=pairs)?;
    // ln(1001)^2 bounds each observed normalized onset squared.
    let max_power=pairs as f64*48.0;
    let dot=finite(&v["crossProduct"],max_power)?;
    let left=finite(&v["priorPower"],max_power)?;
    let right=finite(&v["currentPower"],max_power)?;
    let scale=(left*right).sqrt();
    if dot>scale*(1.0+1e-10)||active==0&&dot!=0.0{return None}
    Some((if scale>0.0{(dot/scale).clamp(0.0,1.0)}else{0.0},active,scale>0.0&&pairs>0))
}
fn half(v:&Value,blocks:u64)->Option<(f64,f64,u64)>{
    if v["completeBlocks"]!=blocks{return None}
    let active=v["positiveFluxBlocks"].as_u64().filter(|n|*n<=blocks)?;
    let sum=finite(&v["energySum"],blocks as f64)?;
    let square=finite(&v["energySquareSum"],sum+1e-10)?;
    if blocks==0{return (sum==0.0&&square==0.0).then_some((0.0,0.0,active))}
    let mean=sum/blocks as f64;
    let variance=(square/blocks as f64-mean*mean).max(0.0);
    Some((mean.sqrt(),variance.sqrt(),active))
}
fn read(observation:&Value,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let temporal=&observation["temporalRecurrence"];
    if observation["schema"]!="asterion.creator-acoustic-observation/1"||temporal["schema"]!="asterion.creator-acoustic-pulse-observation/1"||
        temporal["crossSplitPairs"]!=0||temporal["wholeFrameCoverage"]!=true{return Ok(None)}
    let(Some(rate),Some(frames),Some(hop),Some(split),Some(tail),Some(horizon))=(
        temporal["sampleRate"].as_u64(),temporal["frames"].as_u64(),temporal["hopFrames"].as_u64(),temporal["fitEndFrame"].as_u64(),
        temporal["partialTailFrames"].as_u64(),temporal["searchedLagBlocks"].as_u64())else{return Ok(None)};
    if rate==0||frames==0||observation["sampleRate"]!=rate||observation["frames"]!=frames||hop==0||
        hop!=rate.checked_add(50).unwrap_or(0).checked_div(100).unwrap_or(0).max(1)||
        split!=frames/2/hop*hop||tail!=(frames-split)%hop{return Ok(None)}
    let Some(max_lag)=rate.checked_mul(4).map(|r|(r/hop).min(split/hop/3).min((frames-split)/hop/3))else{return Ok(None)};
    if horizon!=max_lag||tail>=hop||tail>0&&finite(&temporal["partialTailMeanEnergy"],1.0).is_none()||
        tail==0&&!temporal["partialTailMeanEnergy"].is_null(){return Ok(None)}
    let fit_blocks=split/hop;let withheld_blocks=(frames-split)/hop;
    let(Some((fit_rms,fit_spread,fit_active)),Some((held_rms,held_spread,held_active)))=(
        half(&temporal["fit"],fit_blocks),half(&temporal["withheld"],withheld_blocks))else{return Ok(None)};
    let Some(rows)=temporal["fitSelectedLocalPeaks"].as_array()else{return Ok(None)};
    let mut peaks=Vec::new();let mut last=0;
    for row in rows{
        b.charge(1,c)?;
        let Some(lag)=row["lagBlocks"].as_u64().filter(|n|*n>last&&*n<=horizon)else{return Ok(None)};
        let(Some((fit,fit_pairs,fit_evaluable)),Some((held,held_pairs,held_evaluable)))=(stats(&row["fit"],fit_blocks,lag),stats(&row["withheld"],withheld_blocks,lag))else{return Ok(None)};
        if !fit_evaluable||fit_pairs==0||fit<=0.0||fit_pairs>fit_active||held_pairs>held_active{return Ok(None)}
        last=lag;
        let interval=lag as f64*hop as f64/rate as f64;
        let peak=json!({"lagBlocks":lag,"intervalSeconds":interval,"pulsePerMinuteEquivalent":60.0/interval,
            "fitNormalizedRecurrence":fit,"withheldNormalizedRecurrence":held,
            "fitActivePairs":fit_pairs,"withheldActivePairs":held_pairs,"withheldEvaluable":held_evaluable,"withheldRecurrentPairsObserved":held_pairs>0,
            "differenceFromFit":held-fit,"musicalTempoEstablished":false});
        let extent=crate::native_program::value_bytes(&peak,b.max_bytes,0)?;
        b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Artist temporal peak")?)?;peaks.push(peak);
    }
    // Never use held-out agreement to select the fitted pulse.
    let best=peaks.iter().max_by(|a,z|a["fitNormalizedRecurrence"].as_f64().unwrap().total_cmp(&z["fitNormalizedRecurrence"].as_f64().unwrap())
        .then_with(||z["lagBlocks"].as_u64().cmp(&a["lagBlocks"].as_u64())));
    Ok(Some(json!({"schema":"asterion.creator-artist-temporal-evidence/1","sourceRoot":source["root"],
        "sourceFrames":frames,"sampleRate":rate,"analysisHopFrames":hop,"fitFrameRange":[0,split],"withheldFrameRange":[split,frames],
        "partialTailFrames":tail,"searchedLagBlocks":horizon,"fitRms":fit_rms,"withheldRms":held_rms,
        "fitMeanSquareEnergyStdDev":fit_spread,"withheldMeanSquareEnergyStdDev":held_spread,
        "fitPreferredPulse":best,"fitSelectedPulseHypotheses":peaks,
        "pairedStatisticsAreSourceMeasurements":true,"withheldSelectedFit":false,
        "sourceAudioPreserved":true,"musicalTempoEstablished":false,"artistIdentityEstablished":false})))
}
pub(crate) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["referenceConstruction"]!=true||goals["artistVoiceRequired"]!=true{return Ok(None)}
    let Some(roots)=goals["referenceRoots"].as_array()else{return Ok(None)};
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(None)};
    let mut reports=Vec::new();let mut seen=std::collections::BTreeSet::new();
    let mut allowed=std::collections::BTreeSet::new();
    for root in roots{
        b.charge(1,c)?;let Some(root)=root.as_str()else{continue};
        b.reserve(root.len()as u64+128)?;allowed.insert(root);
    }
    for row in rows{
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|r|allowed.contains(r))else{continue};
        if row["sha256"]!=root||!row["mime"].as_str().is_some_and(|s|s.starts_with("audio/"))||
            root.len()!=64||!root.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f'))||!seen.insert(root){continue}
        let native=&row["native"];let custody=&native["referenceCustody"];
        if custody["schema"]!="asterion.creator-reference-custody/1"||custody["sha256"]!=root||
            custody["size"]!=row["bytes"]||custody["mime"]!=row["mime"]||row["bytes"].as_u64().unwrap_or(0)==0{continue}
        let mut audio=native["observations"].as_array().into_iter().flatten().filter(|o|o["schema"]=="asterion.creator-acoustic-observation/1");
        let Some(observation)=audio.next()else{continue};
        if audio.next().is_some(){continue}
        if let Some(report)=read(observation,row,b,c)?{reports.push(report);}
    }
    if reports.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":"asterion.creator-artist-acquired-temporal-synthesis/1","originals":reports,
        "scope":"measured-temporal-energy-recurrence-not-musical-transcription",
        "independentLearnedConstructionVerified":false,"canonicalTruth":false})))
}

/// Explicit source-imputed pulse assertions only. The learned candidate is
/// free to author other timing, tempos and styles. An explicit reproduction
/// of a measured pulse interval remains independently checkable and can be
/// corrected through the existing acquired decoder's exact source feedback.
pub(crate) fn claims(candidate:&Value,measured:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if candidate["derivative"]!="K05"{return Ok(Vec::new())}
    fn visit<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]=="measured-original-energy-pulse"&&v["sourceRoot"].is_string()&&v["lagBlocks"].is_u64(){
            b.reserve(path.len()as u64+128)?;out.push((path.to_owned(),v));return Ok(())
        }
        match v{
            Value::Object(m)=>for(key,value)in m{visit(value,&format!("{path}/{}",key.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,value)in a.iter().enumerate(){visit(value,&format!("{path}/{i}"),out,b,c)?;},_=>{}
        }Ok(())
    }
    let mut stated=Vec::new();visit(&candidate["data"]["artist"],"/data/artist",&mut stated,b,c)?;
    let mut output=Vec::new();
    for(path,claim)in stated{
        let mut actual=None;
        for original in measured["originals"].as_array().into_iter().flatten().filter(|v|v["sourceRoot"]==claim["sourceRoot"]){
            for peak in original["fitSelectedPulseHypotheses"].as_array().into_iter().flatten(){
                b.charge(1,c)?;if peak["lagBlocks"]==claim["lagBlocks"]{actual=Some(peak);break}
            }
        }
        let same=|key:&str,actual:&Value|claim[key].as_f64().zip(actual[key].as_f64()).is_some_and(|(a,z)|a.is_finite()&&z.is_finite()&&(a-z).abs()<=1e-12);
        let state=if let Some(peak)=actual{
            if same("intervalSeconds",peak)&&(!claim.get("withheldNormalizedRecurrence").is_some()||same("withheldNormalizedRecurrence",peak)){"supported"}else{"contradicted"}
        }else{"unresolved"};
        let row=json!({"path":path,"sourceRoot":claim["sourceRoot"],"left":format!("lag/{}",claim["lagBlocks"]),
            "right":"measured-original-energy-pulse","predicate":"reproduce-original-energy-pulse","metric":"interval-seconds",
            "state":state,"exactSourceContradiction":state=="contradicted","observations":[{
                "association":"exact-acquired-artist-pulse-representation","requestedLag":claim["lagBlocks"],"actual":actual,
                "musicalTempoEstablished":false,"artistIdentityEstablished":false}],"canonicalTruth":false});
        let extent=crate::native_program::value_bytes(&row,b.max_bytes,0)?;
        b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Artist temporal assertion receipt")?)?;output.push(row);
    }Ok(output)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_source_pulse_holdout_and_attribution_are_not_tempo_or_identity()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let half=json!({"completeBlocks":1000,"positiveFluxBlocks":20,"energySum":16.2,"energySquareSum":13.122});
        let stats=|products:f64,active:u64|json!({"pairs":950,"crossProduct":products,"priorPower":19.0,"currentPower":19.0,"activePairs":active});
        let root="a".repeat(64);
        let row=json!({"root":root,"sha256":root,"mime":"audio/wav","bytes":42,"native":{
            "referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"mime":"audio/wav","size":42},
            "observations":[{"schema":"asterion.creator-acoustic-observation/1","sampleRate":1000,"frames":20000,"temporalRecurrence":{
                "schema":"asterion.creator-acoustic-pulse-observation/1","sampleRate":1000,"frames":20000,"hopFrames":10,"fitEndFrame":10000,
                "partialTailFrames":0,"partialTailMeanEnergy":null,"searchedLagBlocks":333,"crossSplitPairs":0,"wholeFrameCoverage":true,
                "fit":half,"withheld":half,"fitSelectedLocalPeaks":[{"lagBlocks":50,"fit":stats(19.0,19),"withheld":stats(0.0,0)}]}}]}});
        let context=json!({"task":{"objective":{"goals":{"referenceConstruction":true,"artistVoiceRequired":true,"referenceRoots":[root]}},"evidence":[row]}});
        let report=summarize(&context,&mut b,&cancel)?.unwrap();
        let peak=&report["originals"][0]["fitPreferredPulse"];
        assert_eq!(peak["intervalSeconds"],0.5);assert_eq!(peak["fitNormalizedRecurrence"],1.0);assert_eq!(peak["withheldNormalizedRecurrence"],0.0);
        assert_eq!(peak["musicalTempoEstablished"],false);assert_eq!(peak["withheldEvaluable"],true);
        let claim=|seconds:f64|json!({"derivative":"K05","data":{"artist":{"grammar":{"pulse":{"basis":"measured-original-energy-pulse","sourceRoot":root,"lagBlocks":50,"intervalSeconds":seconds}}}}});
        assert_eq!(claims(&claim(0.5),&report,&mut b,&cancel)?[0]["state"],"supported");
        assert_eq!(claims(&claim(0.75),&report,&mut b,&cancel)?[0]["state"],"contradicted");
        let generic=json!({"derivative":"K05","data":{"artist":{"grammar":{"tempo":200}}}});
        assert!(claims(&generic,&report,&mut b,&cancel)?.is_empty());
        let mut malformed=context;malformed["task"]["evidence"][0]["native"]["observations"][0]["temporalRecurrence"]["fitSelectedLocalPeaks"][0]["withheld"]["pairs"]=json!(951);
        assert!(summarize(&malformed,&mut b,&cancel)?.is_none());
        Ok(())
    }
}
