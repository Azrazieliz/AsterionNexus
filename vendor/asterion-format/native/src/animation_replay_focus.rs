//! E04 development-only replay: independently observed paired error selects
//! a coupled role, and exact native graph incidence protects all other roles.
//! The shared temporal codec stays frozen; no claim of semantic diagnosis.
use crate::Result;
use serde_json::Value;
use std::collections::{BTreeMap,BTreeSet};
const POLICY:&str="asterion.animation-development-role-replay/1";
const ROLES:[&str;7]=["temporal-codec","temporal-flow","native-conditioning","spatial-motion","spatial-construction","artwork-correspondence","edit-localization"];
fn group(name:&str)->Result<&'static [&'static str]>{match name{
    "motion"=>Ok(&["temporal-flow","spatial-motion","artwork-correspondence"]),
    "appearance"=>Ok(&["native-conditioning","spatial-construction"]),
    _=>Err("E_PERMISSION: actual coupled Animation replay role".into())}}
fn digest(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
fn choose(comparison:&Value)->Result<Option<&'static str>>{
    if comparison["schema"]!="nexus.e04-matched-temporal-observation/1"||comparison["sealedEvidenceUsedForTeaching"]!=false||
        comparison["candidateAutomaticallyPromoted"]!=false||comparison["semanticQualityVerified"]!=false||
        comparison["sameOpeningSeedSourceClockAndCanvas"]!=true{return Err("E_INTEGRITY: independent matched Animation development observation".into());}
    let old=&comparison["incumbent"];let now=&comparison["candidate"];
    if old["observedIntervals"].as_u64().unwrap_or(0)==0||old["observedIntervals"]!=now["observedIntervals"]{return Err("E_EVIDENCE: exact paired Animation intervals".into());}
    fn error(row:&Value,a:&str,b:&str)->Result<f64>{
        let measure=|name:&str| -> Result<f64>{row[name].as_f64().filter(|n|n.is_finite()&&(0.0..=if name=="temporalDeltaMae"||name=="alphaTemporalDeltaMae"{2.0}else{1.0}).contains(n)).ok_or_else(||"E_TYPE: measured Animation error".into())};
        Ok(measure(a)?+measure(b)?)
    }
    let old_a=error(old,"appearanceMae","alphaMae")?;let old_m=error(old,"temporalDeltaMae","alphaTemporalDeltaMae")?;
    let a=error(now,"appearanceMae","alphaMae")?;let m=error(now,"temporalDeltaMae","alphaTemporalDeltaMae")?;
    Ok(if m>0.0&&m>=old_m&&a<=old_a&&(m>old_m||a<old_a){Some("motion")}
       else if a>0.0&&a>=old_a&&m<=old_m&&(a>old_a||m<old_m){Some("appearance")}else{None})
}
pub(super) fn validate(request:&Value)->Result<bool>{
    let Some(row)=request.get("animationReplayFocus")else{return Ok(false)};
    if request["derivative"]!="E04"||request["mode"]!="original"||!request["incrementalParent"].is_object()||request.get("specialistCapacityGrowth").is_some()||
        request["architectureObjective"]["goals"]["schema"]!="asterion.e04-native-corpus-objective/1"||
        row.as_object().is_none_or(|v|v.len()!=14)||row["policy"]!=POLICY||row["freshOriginals"]!=0||row["developmentOnly"]!=true||row["sealedEvidenceUsedForTeaching"]!=false||
        row["parentJob"]!=request["incrementalParent"]["job"]||row["parentRequestDigest"]!=request["incrementalParent"]["requestDigest"]||
        ["parentRequestDigest","developmentSelectionDigest","developmentOriginalSha256","developmentSampleSha256","candidateSha256","constructionSelectionDigest"].iter().any(|key|!digest(&row[*key]))||
        row["developmentSelectionDigest"]==row["constructionSelectionDigest"]||row["developmentComparison"]["referenceSampleSha256"]!=row["developmentSampleSha256"]{return Err("E_PERMISSION: exact signed replay-only Animation specialization".into());}
    let requested=row["group"].as_str().ok_or("E_TYPE: Animation replay group")?;
    if choose(&row["developmentComparison"])?!=Some(requested){return Err("E_EVIDENCE: Animation measured deficiency does not identify this replay group".into());}
    let roles=group(requested)?;
    let replay=row["replayOriginals"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: Animation replay original count")?;
    let selected=roles.len()as u64;let steps=replay.checked_mul(selected).and_then(|n|n.checked_add(7-selected)).ok_or("E_LIMIT: exact Animation replay count")?;
    if request["architectureObjective"]["goals"]["steps"]!=steps{return Err("E_INTEGRITY: Animation replay schedule changed".into());}
    Ok(true)
}
pub(super) fn bind_source(request:&Value,configuration:&Value)->Result<()> {
    if validate(request)?{
        let row=&request["animationReplayFocus"];let animation=&configuration["corpora"]["animation"];
        let selected=&animation["source"]["observedSelection"];
        if selected["digest"]!=row["constructionSelectionDigest"]||selected["count"]!=animation["count"]||
            animation["count"].as_u64().unwrap_or(0)<row["replayOriginals"].as_u64().unwrap_or(u64::MAX){
            return Err("E_INTEGRITY: Animation replay source population changed".into());
        }
    }Ok(())
}
pub(super) fn incidence(graphs:&BTreeMap<String,Value>,selected:&[&str],charge:&dyn Fn(u64)->Result<()>)->Result<BTreeSet<String>>{
    if graphs.keys().map(String::as_str).collect::<BTreeSet<_>>()!=ROLES.into_iter().collect(){return Err("E_MODEL: exact seven Animation role graphs required".into());}
    let mut teach=BTreeSet::new();let mut protect=BTreeSet::new();
    for (name,graph) in graphs{
        let bank=graph["parameters"].as_object().ok_or("E_MODEL: actual Animation parameter bank")?;
        for (local,d) in bank{charge(1)?;
            let key=d["acquisitionKey"].as_str().filter(|key|*key==local).ok_or("E_INTEGRITY: exact Animation acquisition key")?;
            if selected.contains(&name.as_str()){teach.insert(key.to_owned());}else{protect.insert(key.to_owned());}
        }
    }
    teach.retain(|key|!protect.contains(key));
    if teach.is_empty()||protect.is_empty(){return Err("E_INCOMPATIBLE: independently trainable coupled Animation roles unavailable".into());}Ok(teach)
}
pub(super) fn configure(request:&Value,recipe:&mut Value,graphs:&BTreeMap<String,Value>,maximum_weight:u64,charge:&dyn Fn(u64)->Result<()>)->Result<()> {
    if !validate(request)?{return Ok(());}
    let row=&request["animationReplayFocus"];let roles=group(row["group"].as_str().ok_or("E_TYPE: Animation replay group")?)?;
    let replay=row["replayOriginals"].as_u64().ok_or("E_TYPE: Animation replay count")?;
    let steps=recipe["steps"].as_u64().ok_or("E_MODEL: Animation replay steps")?;
    if steps!=request["architectureObjective"]["goals"]["steps"].as_u64().unwrap_or(0)||steps>maximum_weight{return Err("E_RESOURCE_EXHAUSTED: exact Animation replay schedule grant".into());}
    let mut roster=incidence(graphs,roles,charge)?;
    let trainable=recipe["trainable"].as_array().ok_or("E_MODEL: actual Animation trainable roster")?.iter()
        .map(|v|v.as_str().ok_or("E_TYPE: actual Animation learnable parameter"))
        .collect::<std::result::Result<BTreeSet<_>,_>>()?;
    roster.retain(|name|trainable.contains(name.as_str()));
    if roster.is_empty(){return Err("E_INCOMPATIBLE: no independently trainable Animation role parameters".into());}
    let stages=recipe["stages"].as_array_mut().ok_or("E_MODEL: native Animation stages")?;
    if stages.len()!=ROLES.len(){return Err("E_MODEL: exact Animation teaching stage count".into());}
    for (i,stage) in stages.iter_mut().enumerate(){
        charge(1)?;
        if stage["name"]!=format!("stage-{i}")||stage["graph"]!=ROLES[i]||stage["corpus"]!="animation"{return Err("E_MODEL: exact Animation teaching order changed".into());}
        stage["weight"]=serde_json::json!(if roles.contains(&ROLES[i]){replay}else{1});
    }
    // One forward-only witness per unaffected role keeps stage and codec
    // chronology valid. Numerical updates and optimizer slots are exact
    // exclusive roster only; no claimed improvement until independent review.
    recipe["exclusiveParameters"]=serde_json::json!(roster);
    recipe["refinementFocus"]=serde_json::json!(POLICY);
    recipe["refinementGraphs"]=serde_json::json!(roles);
    Ok(())
}
#[cfg(test)]
mod tests{
    use super::*;
    use serde_json::json;
    fn sha(ch:char)->String{std::iter::repeat(ch).take(64).collect()}
    fn comparison()->Value{
        let measure=|a:f64,m:f64|json!({"appearanceMae":a,"alphaMae":0.0,"temporalDeltaMae":m,"alphaTemporalDeltaMae":0.0,"observedIntervals":3});
        json!({"schema":"nexus.e04-matched-temporal-observation/1","incumbent":measure(0.4,0.2),"candidate":measure(0.3,0.5),
            "sealedEvidenceUsedForTeaching":false,"candidateAutomaticallyPromoted":false,"semanticQualityVerified":false,"sameOpeningSeedSourceClockAndCanvas":true,"referenceSampleSha256":sha('c')})
    }
    fn request()->Value{
        json!({"derivative":"E04","mode":"original","incrementalParent":{"job":"a","requestDigest":sha('a')},"architectureObjective":{"goals":{"schema":"asterion.e04-native-corpus-objective/1","steps":16}},
            "animationReplayFocus":{"policy":POLICY,"group":"motion","parentJob":"a","parentRequestDigest":sha('a'),"developmentSelectionDigest":sha('b'),"developmentOriginalSha256":sha('d'),"developmentSampleSha256":sha('c'),"candidateSha256":sha('e'),
                "developmentComparison":comparison(),"developmentOnly":true,"sealedEvidenceUsedForTeaching":false,"replayOriginals":4,"freshOriginals":0,"constructionSelectionDigest":sha('f')}})
    }
    #[test]fn exact_source_and_development_group(){
        let req=request();assert!(validate(&req).unwrap());
        let conf=json!({"corpora":{"animation":{"count":10,"source":{"observedSelection":{"count":10,"digest":sha('f')}}}}});assert!(bind_source(&req,&conf).is_ok());
        let mut bad=req.clone();bad["animationReplayFocus"]["group"]=json!("appearance");assert!(validate(&bad).is_err());
        bad=req.clone();bad["animationReplayFocus"]["developmentComparison"]["sealedEvidenceUsedForTeaching"]=json!(true);assert!(validate(&bad).is_err());
        bad=req.clone();bad["animationReplayFocus"]["developmentSelectionDigest"]=json!(sha('f'));assert!(validate(&bad).is_err());
        bad=req.clone();bad["animationReplayFocus"]["parentJob"]=json!("other");assert!(validate(&bad).is_err());
    }
    #[test]fn exact_role_incidence_and_forward_only_witnesses(){
        let mut graphs=BTreeMap::new();
        for role in ROLES{let name=format!("weight-{role}");graphs.insert(role.to_owned(),json!({"parameters":{(name.clone()):{"acquisitionKey":name},"shared":{"acquisitionKey":"shared"}}}));}
        let stages:Vec<_>=ROLES.iter().enumerate().map(|(i,r)|json!({"name":format!("stage-{i}"),"graph":r,"corpus":"animation","weight":1})).collect();
        let mut recipe=json!({"steps":16,"stages":stages,"trainable":ROLES.iter().map(|r|format!("weight-{r}")).collect::<Vec<_>>()});configure(&request(),&mut recipe,&graphs,16,&|_|Ok(())).unwrap();
        let roster=recipe["exclusiveParameters"].as_array().unwrap();assert_eq!(roster.len(),3);assert!(!roster.contains(&json!("shared")));assert!(!roster.contains(&json!("weight-temporal-codec")));
        assert_eq!(recipe["stages"][0]["weight"],1);assert_eq!(recipe["stages"][1]["weight"],4);assert_eq!(recipe["stages"][2]["weight"],1);assert_eq!(recipe["stages"][5]["weight"],4);
        assert_eq!(recipe["stages"].as_array().unwrap().iter().map(|v|v["weight"].as_u64().unwrap()).sum::<u64>(),16);
    }
}
