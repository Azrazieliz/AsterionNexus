//! Signed replay-only specialization. The native source graph, not the
//! host's role names or parameter-name prefixes, determines trainable weights.
//! Codec is intentionally protected because its acquired coordinates feed
//! several acoustic roles even without an explicit graph edge between heads.
use crate::Result;
use serde_json::Value;
use std::collections::{BTreeMap,BTreeSet};
const POLICY:&str="asterion.sound-coupled-role-replay/1";
const ROLES:[&str;6]=["sound-structure","long-form-sound","audio-codec","audio-flow","audio-continuation","native-conditioning"];
fn group(name:&str)->Result<&'static [&'static str]>{match name{
    "structure-form"=>Ok(&["sound-structure","long-form-sound"]),
    "acoustic-render"=>Ok(&["audio-flow","audio-continuation","native-conditioning"]),
    _=>Err("E_PERMISSION: actual coupled Sound replay role".into())}}
fn digest(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
pub(super) fn validate(request:&Value)->Result<bool>{
    let Some(row)=request.get("soundReplayFocus")else{return Ok(false)};
    if request["derivative"]!="E05"||request["mode"]!="original"||!request["incrementalParent"].is_object()||request.get("specialistCapacityGrowth").is_some()||
        request["architectureObjective"]["goals"]["schema"]!="asterion.e05-native-corpus-objective/1"||
        row.as_object().is_none_or(|v|v.len()!=6)||row["policy"]!=POLICY||row["freshOriginals"]!=0||!digest(&row["evidenceDigest"])||!digest(&row["constructionSelectionDigest"]){return Err("E_PERMISSION: exact signed replay-only Sound specialization".into());}
    let roles=group(row["group"].as_str().ok_or("E_TYPE: Sound replay group")?)?;
    let replay=row["replayOriginals"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: Sound replay original count")?;
    let selected=roles.len()as u64;let steps=replay.checked_mul(selected).and_then(|n|n.checked_add(6-selected)).ok_or("E_LIMIT: exact Sound replay count")?;
    if request["architectureObjective"]["goals"]["steps"]!=steps{return Err("E_INTEGRITY: Sound replay schedule changed".into());}
    Ok(true)
}
pub(super) fn bind_source(request:&Value,configuration:&Value)->Result<()> {
    if validate(request)?{
        let row=&request["soundReplayFocus"];let sound=&configuration["corpora"]["sound"];
        let selected=&sound["source"]["observedSelection"];
        if selected["digest"]!=row["constructionSelectionDigest"]||selected["count"]!=sound["count"]||
            sound["count"].as_u64().unwrap_or(0)<row["replayOriginals"].as_u64().unwrap_or(u64::MAX){
            return Err("E_INTEGRITY: Sound replay source population changed".into());
        }
    }Ok(())
}
pub(super) fn incidence(graphs:&BTreeMap<String,Value>,selected:&[&str],charge:&dyn Fn(u64)->Result<()>)->Result<BTreeSet<String>>{
    if graphs.keys().map(String::as_str).collect::<BTreeSet<_>>()!=ROLES.into_iter().collect(){return Err("E_MODEL: exact six Sound role graphs required".into());}
    let mut teach=BTreeSet::new();let mut protect=BTreeSet::new();
    for (name,graph) in graphs{
        let bank=graph["parameters"].as_object().ok_or("E_MODEL: actual Sound parameter bank")?;
        for (local,d) in bank{charge(1)?;
            let key=d["acquisitionKey"].as_str().filter(|key|*key==local).ok_or("E_INTEGRITY: exact Sound acquisition key")?;
            if selected.contains(&name.as_str()){teach.insert(key.to_owned());}else{protect.insert(key.to_owned());}
        }
    }
    teach.retain(|key|!protect.contains(key));
    if teach.is_empty()||protect.is_empty(){return Err("E_INCOMPATIBLE: independently trainable coupled Sound roles unavailable".into());}Ok(teach)
}
pub(super) fn configure(request:&Value,recipe:&mut Value,graphs:&BTreeMap<String,Value>,maximum_weight:u64,charge:&dyn Fn(u64)->Result<()>)->Result<()> {
    if !validate(request)?{return Ok(());}
    let row=&request["soundReplayFocus"];let roles=group(row["group"].as_str().ok_or("E_TYPE: Sound replay group")?)?;
    let replay=row["replayOriginals"].as_u64().ok_or("E_TYPE: Sound replay count")?;
    let steps=recipe["steps"].as_u64().ok_or("E_MODEL: Sound replay steps")?;
    if steps!=request["architectureObjective"]["goals"]["steps"].as_u64().unwrap_or(0)||steps>maximum_weight{return Err("E_RESOURCE_EXHAUSTED: exact Sound replay schedule grant".into());}
    let roster=incidence(graphs,roles,charge)?;
    let stages=recipe["stages"].as_array_mut().ok_or("E_MODEL: native Sound stages")?;
    if stages.len()!=ROLES.len(){return Err("E_MODEL: exact Sound teaching stage count".into());}
    for (i,stage) in stages.iter_mut().enumerate(){
        charge(1)?;
        if stage["name"]!=format!("stage-{i}")||stage["graph"]!=ROLES[i]||stage["corpus"]!="sound"{return Err("E_MODEL: exact Sound teaching order changed".into());}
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
