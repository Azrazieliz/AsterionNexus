//! Exact supervised Voice corrective course; delivery measurements choose
//! the scope but never replace the independently observed original teacher.
use crate::Result;
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
const FIELD:&str="voiceSupervisedCorrection";
const POLICY:&str="asterion.voice-supervised-corrective-course/1";
const ADAPTIVE:&str="asterion.voice-supervised-corrective-course/2";
const JOINT:&str="joint-performance-waveform";
const ROLES:[&str;9]=["phonology","singing-score","singing-alignment","vocal-identity-construction","speech-transcription","acoustic-alignment","performance","waveform-codec","waveform-flow"];
pub(super) fn selected(q:&Value)->bool{source(q).get(FIELD).is_some()}
fn source(q:&Value)->&Value{&q["proposal"]["architecture"]["source"]}
fn hash(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
fn teacher_groups(group:&str)->Result<&'static[&'static str]>{match group{"performance"=>Ok(&["performance"]),"waveform-flow"=>Ok(&["waveform-flow"]),JOINT=>Ok(&["performance","waveform-flow"]),_=>Err("E_EVIDENCE: exact Voice corrective role group".into())}}
fn schedule(group:&str,d:&Value,policy:&str)->Result<(Vec<usize>,Vec<u64>,u64)>{
    if d.as_object().is_none_or(|rows|rows.is_empty()||rows.values().any(|v|v.as_u64().is_none_or(|n|n==0))){return Err("E_EVIDENCE: exact positive delivery deficiencies".into());}
    let count=|name:&str|u64::from(d[name].as_u64().unwrap_or(0)>0);let p=count("relative-dynamics")+count("pitched-centre");let f=count("saturation");
    if policy==POLICY{
        let(active,distinct)=match group{ "performance" if p>f=>(vec![1,2,6],p),"waveform-flow" if f>p=>(vec![8],f),_=>return Err("E_EVIDENCE: no unique independently measured legacy Voice corrective role".into())};
        let steps=(9+active.len()as u64*distinct).div_ceil(4)*4;let mut weights=vec![1;9];for i in 0..steps-9{weights[active[i as usize%active.len()]]+=1;}return Ok((active,weights,steps))
    }
    if policy!=ADAPTIVE{return Err("E_PERMISSION: exact signed Voice corrective policy".into());}
    let active=match group{"performance" if p>0=>vec![1,2,6],"waveform-flow" if f>0=>vec![8],JOINT if p>0&&f>0=>vec![1,2,6,8],_=>return Err("E_EVIDENCE: no independently measured selected Voice corrective role".into())};
    let mut weights=vec![1;9];for i in &active{weights[*i]+=if *i==8{f}else{p};}
    let requested=weights.iter().sum::<u64>();let steps=requested.div_ceil(4)*4;
    for i in 0..steps-requested{weights[active[i as usize%active.len()]]+=1;}
    Ok((active,weights,steps))
}
fn roots(q:&Value)->Result<BTreeSet<&str>>{q["authority"]["originals"].as_array().ok_or("E_EVIDENCE: original Voice roots")?.iter().map(|v|v.as_str().filter(|_|hash(v)).ok_or_else(||"E_TYPE: Voice original root".into())).collect()}
fn teacher<'a>(q:&'a Value,group:&str)->Result<(&'a str,&'a str)>{
    let i=if group=="performance"{6}else{8};let evidence=q["samples"][i]["evidence"].as_array().filter(|v|v.len()==1).ok_or("E_EVIDENCE: exact independent Voice label")?;
    let label=evidence[0].as_str().filter(|_|hash(&evidence[0])).ok_or("E_TYPE: Voice label digest")?;
    let raw=source(q)["ownedAssets"]["initialVoice"]["observations"][label].as_str().ok_or("E_EVIDENCE: exact signed original Voice annotation")?;
    if format!("{:x}",Sha256::digest(raw.as_bytes()))!=label{return Err("E_INTEGRITY: actual Voice annotation digest changed".into())}
    let doc:Value=serde_json::from_str(raw)?;
    let expected=if group=="performance"{"asterion.voice-performance-source/1"}else{"asterion.voice-flow-source/1"};
    if doc["schema"]!=expected{return Err("E_EVIDENCE: native measured Voice source required".into());}
    let audio=doc["waveSha256"].as_str().filter(|_|hash(&doc["waveSha256"])).ok_or("E_EVIDENCE: source audio digest")?;
    // Return the identical digest borrowed from the actual original root
    // roster, not the ephemeral parsed annotation string.
    let originals=roots(q)?;let audio=originals.get(audio).copied().ok_or("E_EVIDENCE: independently observed Voice waveform not enrolled")?;
    if !originals.contains(label){return Err("E_EVIDENCE: actual Voice label not enrolled".into());}
    Ok((audio,label))
}
pub(super) fn validate(q:&Value)->Result<Option<(Vec<usize>,Vec<u64>,u64)>>{
    if !selected(q){return Ok(None)}
    let src=source(q);let marker=&src[FIELD];let plan=&q["proposal"]["acquisition"];
    if q["profile"]!="E06"||src["purpose"]!="initial-owned-acquisition"||src.get("acousticInitialization").is_some()||q["authority"].get("adapterFocus").is_some()||q["authority"].get("refinementFocus").is_some()||
        marker.as_object().is_none_or(|v|v.len()!=9)||!matches!(marker["policy"].as_str(),Some(POLICY|ADAPTIVE))||["parentRequest","parentCheckpoint","producer","witnessReceipt","witnessWave"].iter().any(|k|!hash(&marker[*k]))||
        marker["witnessId"].as_str().is_none_or(|id|id.len()!=36)||plan["checkpoint_every"]!=4{return Err("E_PERMISSION: exact signed supervised Voice corrective course".into());}
    let group=marker["group"].as_str().ok_or("E_TYPE: Voice correction group")?;let policy=marker["policy"].as_str().ok_or("E_TYPE: exact corrective policy")?;let (active,weights,steps)=schedule(group,&marker["deficiencies"],policy)?;
    if roots(q)?.contains(marker["witnessWave"].as_str().unwrap())||plan["steps"]!=steps{return Err("E_EVIDENCE: generated Voice output cannot become a corrective teacher".into());}
    let mut labels=BTreeSet::new();for role in teacher_groups(group)?{let(_,label)=teacher(q,role)?;if !labels.insert(label){return Err("E_EVIDENCE: independent Voice teacher annotation reused between roles".into());}}
    let stages=plan["stages"].as_array().filter(|v|v.len()==9).ok_or("E_MODEL: full Voice roles")?;
    for(i,stage)in stages.iter().enumerate(){if stage["entry"]!=ROLES[i]||stage["corpus"]!=ROLES[i]||stage["weight"]!=weights[i]{return Err("E_INTEGRITY: actual Voice corrective schedule changed".into());}}
    Ok(Some((active,weights,steps)))
}
pub(super) fn verify_parent(q:&Value,prior:&Value,request:&[u8],progress:&[u8])->Result<()> {
    let Some((active,_,_))=validate(q)?else{return Ok(())};let marker=&source(q)[FIELD];
    if marker["parentRequest"]!=format!("{:x}",Sha256::digest(request))||marker["parentCheckpoint"]!=format!("{:x}",Sha256::digest(progress))||
        ["parameters","programs","boundaries","limits"].iter().any(|k|q["proposal"]["architecture"][*k]!=prior["proposal"]["architecture"][*k]){
        return Err("E_INTEGRITY: actual corrective Voice predecessor changed".into());}
    let prior_roots=roots(prior)?;let current_roots=roots(q)?;
    for role in teacher_groups(marker["group"].as_str().unwrap())?{let(audio,label)=teacher(q,role)?;
        if prior_roots.contains(audio)||prior_roots.contains(label){return Err("E_EVIDENCE: corrective Voice lesson must retain independent original evidence".into());}}
    for i in active{let refs=q["samples"][i]["evidence"].as_array().ok_or("E_EVIDENCE: Voice corrective role evidence")?;
        if refs.iter().any(|v|v.as_str().is_none_or(|id|prior_roots.contains(id)||(marker["policy"]==ADAPTIVE&&!current_roots.contains(id)))){return Err("E_EVIDENCE: reused or unadmitted corrective Voice role evidence".into());}}
    Ok(())
}
pub(super) fn configure(q:&Value,recipe:&mut Value,graphs:&BTreeMap<String,Value>,charge:&dyn Fn(u64)->Result<()>)->Result<()> {
    let Some((active,_,_))=validate(q)?else{return Ok(())};
    if graphs.keys().map(String::as_str).collect::<BTreeSet<_>>()!=ROLES.into_iter().collect(){return Err("E_MODEL: exact nine Voice role graphs required".into());}
    let selected=active.iter().map(|i|ROLES[*i]).collect::<BTreeSet<_>>();let mut teach=BTreeSet::new();let mut protect=BTreeSet::new();
    for(name,graph)in graphs{for(key,p)in graph["parameters"].as_object().ok_or("E_MODEL: Voice role parameter bank")?{charge(1)?;
        if p["acquisitionKey"]!=key.as_str(){return Err("E_INTEGRITY: exact Voice acquisition key".into());}
        if selected.contains(name.as_str()){teach.insert(key.to_owned());}else{protect.insert(key.to_owned());}
    }}teach.retain(|key|!protect.contains(key));
    if teach.is_empty()||protect.is_empty(){return Err("E_INCOMPATIBLE: independently trainable Voice role scope unavailable".into());}
    recipe["exclusiveParameters"]=json!(teach);recipe["refinementFocus"]=json!(POLICY);recipe["refinementGraphs"]=json!(selected);Ok(())
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn combined_independent_role_training_preserves_exact_legacy_and_requires_measured_defects()->Result<()>{
        let p=json!({"pitched-centre":8});assert_eq!(schedule("performance",&p,POLICY)?.1,vec![1,2,2,1,1,1,2,1,1]);
        let both=json!({"pitched-centre":8,"relative-dynamics":2,"saturation":1});let(active,weights,steps)=schedule(JOINT,&both,ADAPTIVE)?;
        assert_eq!(active,vec![1,2,6,8]);assert_eq!(weights,vec![1,3,3,1,1,1,3,1,2]);assert_eq!(steps,16);assert_eq!(teacher_groups(JOINT)?,&["performance","waveform-flow"]);
        let tie=json!({"pitched-centre":8,"saturation":1});assert!(schedule("performance",&tie,POLICY).is_err());assert!(schedule(JOINT,&p,ADAPTIVE).is_err());assert_eq!(schedule("waveform-flow",&tie,ADAPTIVE)?.1[8],4);
        assert!(schedule(JOINT,&json!({"articulation-observer-disagreement":8,"spectral-observer-disagreement":3}),ADAPTIVE).is_err());Ok(())
    }
}
