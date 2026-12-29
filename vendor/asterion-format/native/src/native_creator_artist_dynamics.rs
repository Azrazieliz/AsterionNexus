//! Reusable acoustic dynamic-range hypotheses from complete, already decoded
//! original recordings. No recording or score reconstruction: only coarse
//! distributional descriptors, fit on disjoint originals and checked blindly.
use crate::{owned_inference::Budget,Result};
use serde_json::{Value,json};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const METRICS:[&str;3]=["quietRelativeRms","medianRelativeRms","strongRelativeRms"];
fn weighted_quantile(values:&[(f64,u64)],total:u64,numerator:u64)->f64{
    let rank=((total as u128)*numerator as u128).div_ceil(100).max(1);
    let mut covered=0u128;
    for &(value,count)in values{
        covered+=count as u128;if covered>=rank{return value}
    }
    values.last().unwrap().0
}
fn finite(v:&Value)->Option<f64>{v.as_f64().filter(|n|n.is_finite()&&(0.0..=1.0).contains(n))}
fn descriptor(original:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;3]>>{
    let(Some(total),Some(rate),Some(intervals))=(original["frames"].as_u64(),original["sampleRate"].as_u64(),original["intervals"].as_array())else{return Ok(None)};
    if total==0||rate==0||intervals.is_empty(){return Ok(None)}
    let memory=(intervals.len()as u64).checked_mul(64).ok_or("E_LIMIT: Artist interval distribution")?;
    b.reserve(memory)?;
    let mut values=Vec::with_capacity(intervals.len());let mut count=0u64;let mut strongest=0.0f64;
    for interval in intervals{
        b.charge(1,c)?;
        let(Some(n),Some(rms))=(interval["frames"].as_u64().filter(|n|*n>0),finite(&interval["rms"]))else{return Ok(None)};
        let Some(next)=count.checked_add(n).filter(|n|*n<=total)else{return Ok(None)};
        count=next;strongest=strongest.max(rms);values.push((rms,n));
    }
    if count!=total||strongest==0.0{return Ok(None)}
    // Relative to strongest measured interval RMS; a uniform gain does not
    // masquerade as new style. Preserve complete source coverage, including
    // quiet intervals; silence-only recordings are uninformative here.
    let n=values.len()as u64;
    b.charge(n.checked_mul(u64::from(n.ilog2())+1).ok_or("E_LIMIT: Artist quantile sort")?,c)?;
    values.sort_by(|a,z|a.0.total_cmp(&z.0));
    Ok(Some([10,50,90].map(|q|(weighted_quantile(&values,total,q)/strongest).clamp(0.0,1.0))))
}
fn digest(v:&Value)->Option<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))
}
// The host's existing Library recording attribution reconciles exact
// recording ID and file-tag credit. This is custody of that observation,
// not proof of a singer's identity or learned vocal replication.
fn attributed_roster<'a>(goals:&'a Value,allowed:&BTreeSet<&str>)->Option<(&'a str,BTreeMap<&'a str,&'a Value>)>{
    let source=&goals["artistRecordingRoster"];
    let identity=digest(&source["artistIdentity"])?;
    if source["schema"]!="nexus.attributed-recording-fit-roster/1"||source["independentlyAccepted"]!=false||
        goals["selectedIdentity"]!=identity||goals["referenceSelectionOrigin"]!="autonomous-verified-recording-attribution"{return None}
    let mut roster=BTreeMap::new();let mut works=BTreeSet::new();let mut recordings=BTreeSet::new();
    for row in source["recordings"].as_array()?{
        let root=digest(&row["sourceSha256"])?;let work=digest(&row["work"])?;
        let recording=row["recording"].as_str().filter(|v|!v.is_empty())?;
        if row["identity"]!=identity||digest(&row["attributionProof"]).is_none()||
            row["publisherScope"].as_str().is_none_or(str::is_empty)||!allowed.contains(root)||
            !works.insert(work)||!recordings.insert(recording)||roster.insert(root,row).is_some(){return None}
    }
    (roster.len()>=3&&roster.len()==allowed.len()).then_some((identity,roster))
}
fn groups(row:&Value,root:&str)->Option<BTreeSet<String>>{
    let entries=row["groups"].as_array()?;
    let groups=entries.iter().map(|g|g.as_str().map(str::to_owned)).collect::<Option<BTreeSet<_>>>()?;
    (groups.contains(root)&&groups.len()==entries.len()).then_some(groups)
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["referenceConstruction"]!=true||goals["artistVoiceRequired"]!=true{return Ok(None)}
    let Some(roots)=goals["referenceRoots"].as_array()else{return Ok(None)};
    let allowed=roots.iter().map(Value::as_str).collect::<Option<BTreeSet<_>>>();
    let Some(allowed)=allowed.filter(|a|a.len()==roots.len())else{return Ok(None)};
    let attribution=attributed_roster(goals,&allowed);
    let mut originals=BTreeMap::new();let mut repeated=BTreeSet::new();let mut attributed=BTreeMap::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|r|allowed.contains(r)&&r.len()==64&&r.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))else{continue};
        let native=&row["native"];let custody=&native["referenceCustody"];
        if row["sha256"]!=root||!row["mime"].as_str().is_some_and(|s|s.starts_with("audio/"))||
            custody["schema"]!="asterion.creator-reference-custody/1"||custody["sha256"]!=root||
            custody["mime"]!=row["mime"]||custody["size"]!=row["bytes"]||row["bytes"].as_u64().unwrap_or(0)==0{continue}
        let Some(groups)=groups(row,root)else{continue};
        if let Some((_,roster))=&attribution{
            if let Some(record)=roster.get(root){
                let witness=&native["attributedRecording"];
                if witness==*record&&row["provenance"]["attributedRecordingProof"]==record["attributionProof"]&&
                    record["work"].as_str().is_some_and(|work|groups.contains(work)){
                    attributed.insert(root,*record);
                }
            }
        }
        let mut audio=native["observations"].as_array().into_iter().flatten().filter(|v|v["schema"]=="asterion.creator-acoustic-observation/1");
        let Some(original)=audio.next()else{continue};if audio.next().is_some(){continue}
        if originals.insert(root,(groups,original)).is_some(){repeated.insert(root);}
    }
    originals.retain(|root,_|!repeated.contains(root));
    let Some((&held,(held_groups,held_original)))=originals.last_key_value()else{return Ok(None)};
    let mut used=held_groups.clone();let mut fit=Vec::new();
    // Freeze the disjoint original roster before inspecting any descriptors.
    for(&root,(groups,original))in &originals{
        b.charge(groups.len()as u64+1,c)?;if root==held||!used.is_disjoint(groups){continue}
        used.extend(groups.iter().cloned());fit.push((root,*original));
    }
    if fit.len()<2{return Ok(None)}
    let mut measured=Vec::new();let mut fit_roots=Vec::new();
    for(root,original)in fit{
        if let Some(value)=b.with_live_scope(|b|descriptor(original,b,c))?{measured.push(value);fit_roots.push(root);}
    }
    if measured.len()<2{return Ok(None)}
    let held_value=b.with_live_scope(|b|descriptor(held_original,b,c))?;
    let mut metrics=Vec::new();
    for(i,name)in METRICS.iter().enumerate(){
        let mut fit=measured.iter().map(|v|v[i]).collect::<Vec<_>>();
        let n=fit.len()as u64;b.charge(n*(u64::from(n.ilog2())+1),c)?;
        fit.sort_by(f64::total_cmp);
        let mid=fit.len()/2;
        let center=if fit.len()%2==0{(fit[mid-1]+fit[mid])*0.5}else{fit[mid]};
        let(min,max)=(*fit.first().unwrap(),*fit.last().unwrap());
        let holdout=held_value.map(|v|v[i]);
        metrics.push(json!({"metric":name,"fitMedian":center,"fitObservedRange":[min,max],"heldValue":holdout,
            "heldAbsoluteError":holdout.map(|v|(v-center).abs()),"heldOutsideFitRange":holdout.map(|v|v<min||v>max)}));
    }
    let enrollment=attribution.and_then(|(identity,_)|{
        let held_value=held_value?;
        let held_record=attributed.get(held)?;
        let rows=fit_roots.iter().zip(&measured).map(|(root,value)|{
            let record=attributed.get(root)?;
            Some(json!({"source":root,"recording":record["recording"],"recordingWork":record["work"],
                "attributionProof":record["attributionProof"],"relativeRms":value}))
        }).collect::<Option<Vec<_>>>()?;
        Some(json!({"schema":"asterion.creator-artist-ordinary-acoustic-enrollment/1","artistIdentity":identity,
            "fitMeasurements":rows,"heldMeasurement":{"source":held,"recording":held_record["recording"],
                "recordingWork":held_record["work"],"attributionProof":held_record["attributionProof"],"relativeRms":held_value},
            "sourceScope":"distinct verified recording attribution and complete original-level aggregate observations",
            "fitExcludedHoldout":true,"artistIdentityEstablished":false,"independentlyAccepted":false}))
    });
    let expression=if goals["artistOrdinaryExpressionPolicy"]==crate::knowledge_audio::ordinary_expression::POLICY{
        use crate::knowledge_audio::ordinary_expression as expression;
        let fit=fit_roots.iter().filter_map(|root|expression::source(originals.get(root)?.1).map(|point|(*root,point))).collect::<Vec<_>>();
        let work=(fit.len()as u64).saturating_mul(fit.len()as u64).saturating_mul(64);
        if work<=b.max_work.saturating_sub(b.work)/4{b.charge(work,c)?;
            expression::source(held_original).and_then(|point|expression::report(fit,(held,point)))
        }else{None}
    }else{None};
    let mut result=json!({"schema":"asterion.creator-artist-dynamics-synthesis/1","fitSources":fit_roots,"withheldSource":held,
        "metrics":metrics,"fitOriginalsEquallyWeighted":true,"intervalWeights":"decoded-frame-count",
        "gainNormalization":"original-strongest-interval-rms","fitExcludedHoldout":true,"holdoutSelection":"source-root-order-before-descriptors",
        "sourceAudioPreserved":true,"artistIdentityEstablished":false,"musicalTempoEstablished":false,
        "independentLearnedConstructionVerified":false,"canonicalTruth":false,"recordingFitEvidence":enrollment});
    if let Some(value)=expression{result["ordinaryExpressionRelation"]=value;}
    Ok(Some(result))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn typed_recording_enrollment_requires_disjoint_actual_attribution_and_holdout()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,1_000_000);
        let identity="d".repeat(64);
        let mut roster=Vec::new();let mut rows=Vec::new();
        for (i,key) in ["a","b","c"].iter().enumerate(){
            let root=key.repeat(64);let work=format!("{:x}",i+4).repeat(64);
            let attribution=json!({"sourceSha256":root,"recording":format!("recording-{i}"),"identity":identity,
                "publisherScope":"fixture-scope","work":work,"attributionProof":"e".repeat(64)});
            roster.push(attribution.clone());
            rows.push(json!({"root":root,"sha256":root,"mime":"audio/wav","bytes":100,
                "groups":[root,work],"provenance":{"attributedRecordingProof":"e".repeat(64)},"native":{
                    "referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"size":100,"mime":"audio/wav"},
                    "attributedRecording":attribution,"observations":[{"schema":"asterion.creator-acoustic-observation/1",
                        "sampleRate":1000,"frames":1000,"intervals":[{"frames":700,"rms":0.2+i as f64*0.1},{"frames":300,"rms":0.8}]}]}}));
        }
        let mut q=json!({"task":{"objective":{"goals":{"referenceConstruction":true,"artistVoiceRequired":true,
            "referenceRoots":rows.iter().map(|r|r["root"].clone()).collect::<Vec<_>>(),
            "selectedIdentity":identity,"referenceSelectionOrigin":"autonomous-verified-recording-attribution",
            "artistRecordingRoster":{"schema":"nexus.attributed-recording-fit-roster/1","artistIdentity":identity,
                "independentlyAccepted":false,"recordings":roster}}},"evidence":rows}});
        let report=summarize(&q,&mut b,&cancel)?.unwrap();
        let fit=&report["recordingFitEvidence"];
        assert_eq!(fit["fitMeasurements"].as_array().unwrap().len(),2);
        assert_eq!(fit["heldMeasurement"]["source"],"c".repeat(64));
        assert_eq!(fit["independentlyAccepted"],false);
        q["task"]["evidence"][1]["native"]["attributedRecording"]["recording"]=json!("recording-0");
        assert!(summarize(&q,&mut b,&cancel)?.unwrap()["recordingFitEvidence"].is_null());
        Ok(())
    }
    #[test]fn gain_invariance_frame_weighting_and_disjoint_heldout()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,1_000_000);
        let row=|id:&str,gain:f64,quiet:f64|{
            let root=id.repeat(64);json!({"root":root,"sha256":root,"mime":"audio/wav","bytes":100,"groups":[root],"native":{
                "referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"size":100,"mime":"audio/wav"},
                "observations":[{"schema":"asterion.creator-acoustic-observation/1","sampleRate":1000,"frames":1000,
                    "intervals":[{"frames":600,"rms":quiet*gain},{"frames":100,"rms":0.5*gain},{"frames":300,"rms":gain}]}]}})
        };
        let rows=vec![row("a",0.5,0.25),row("b",1.0,0.25),row("c",0.5,0.75)];
        let mut q=json!({"task":{"objective":{"goals":{"referenceConstruction":true,"artistVoiceRequired":true,
            "referenceRoots":rows.iter().map(|r|r["root"].clone()).collect::<Vec<_>>()}},"evidence":rows}});
        let report=summarize(&q,&mut b,&c)?.unwrap();
        assert_eq!(report["metrics"][1]["fitMedian"],0.25);
        assert_eq!(report["metrics"][1]["heldValue"],0.75);
        assert_eq!(report["metrics"][1]["heldOutsideFitRange"],true);
        assert_eq!(report["fitSources"].as_array().unwrap().len(),2);
        assert_eq!(report["artistIdentityEstablished"],false);
        q["task"]["evidence"][1]["groups"].as_array_mut().unwrap().push(json!("c".repeat(64)));
        assert!(summarize(&q,&mut b,&c)?.is_none());Ok(())
    }
}
