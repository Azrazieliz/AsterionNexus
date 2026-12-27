//! Select an actually emitted, structurally complete acquired pronunciation.
//! No spelling-to-phone fabrication, source recordings, dictionary fallback,
//! external intelligence or claim of intelligibility. The old exact-one
//! decoder contract remains available to historical signed controllers.
use crate::{Result,operative};
use serde_json::{json,Value};
use std::collections::BTreeMap;
pub(crate) const POLICY:&str="asterion.voice-acquired-pronunciation-choice/1";

fn inventory(rows:&Value)->Result<BTreeMap<u64,&str>>{
    let mut result=BTreeMap::new();
    for row in rows.as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: signed Voice pronunciation inventory")?{
        let id=row["id"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: signed phone id")?;
        let language=row["language"].as_str().filter(|v|!v.is_empty()).ok_or("E_MODEL: signed phone language")?;
        if result.insert(id,language).is_some(){return Err("E_MODEL: duplicate signed phone id".into())}
    }Ok(result)
}
/// Literal coverage is over Unicode scalars, not UTF-8 byte offsets. Spaces
/// may be gaps between actual learned units. All other content must be
/// covered, including punctuation; overlapping grapheme-phone units are
/// permitted, but spans may not reorder.
fn validate(value:&Value,text:&str,locale:&str,phones:&BTreeMap<u64,&str>,capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Vec<u64>>>{
    let Some(language)=value["language"].as_str().filter(|v|!v.is_empty())else{return Ok(None)};
    if !locale.is_empty()&&locale!=language{return Ok(None)}
    if value.as_object().is_none_or(|v|v.len()!=2){return Ok(None)}
    let Some(units)=value["units"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity)else{return Ok(None)};
    let chars=text.chars().collect::<Vec<_>>();let mut furthest=0usize;let mut previous=0usize;let mut ids=Vec::with_capacity(units.len());
    for u in units{
        charge(32)?;
        if u.as_object().is_none_or(|v|v.len()!=5){return Ok(None)}
        let (Some(id),Some(start),Some(end))=(u["phone"].as_u64(),u["start"].as_u64().and_then(|n|usize::try_from(n).ok()),u["end"].as_u64().and_then(|n|usize::try_from(n).ok()))else{return Ok(None)};
        if phones.get(&id).copied()!=Some(language)||start<previous||end<start||end>chars.len()||
            !u["stress"].as_f64().is_some_and(|x|x.is_finite()&&(0.0..=1.0).contains(&x))||
            !matches!(u["boundary"].as_str(),Some("none"|"syllable"|"word"|"phrase"|"sentence")){
            return Ok(None)
        }
        if start>furthest{
            charge((start-furthest)as u64)?;
            if chars[furthest..start].iter().any(|c|!c.is_whitespace()){return Ok(None)}
        }
        furthest=furthest.max(end);previous=start;ids.push(id);
    }
    charge((chars.len()-furthest)as u64)?;
    if chars[furthest..].iter().any(|c|!c.is_whitespace())||!chars.iter().any(|c|!c.is_whitespace()){return Ok(None)}
    Ok(Some(ids))
}
pub(crate) fn choose(request:&Value,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    if request["policy"]!=POLICY{return Err("E_SCOPE: exact acquired Voice pronunciation choice".into())}
    let text=request["transcript"].as_str().filter(|v|!v.trim().is_empty()).ok_or("E_TYPE: literal Voice transcript")?;
    let locale=request["language"].as_str().ok_or("E_TYPE: requested Voice language")?;
    let capacity=usize::try_from(request["capacity"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: actual Voice pronunciation capacity")?)?;
    charge(request["inventory"].as_array().map_or(0,|v|v.len()as u64)*32)?;
    let phones=inventory(&request["inventory"])?;
    let decoded=&request["decoded"];let frontier=decoded["complete"].as_bool().ok_or("E_EVIDENCE: acquired Voice decoder completion")?;
    let rows=decoded["values"].as_array().ok_or("E_MODEL: acquired Voice pronunciation candidates")?;
    let mut selected:Option<(usize,f64,f64,usize)>=None;let mut accepted=0usize;
    for (index,row) in rows.iter().enumerate(){
        charge(text.len()as u64*2+64)?;
        let Some(ids)=validate(&row["value"],text,locale,&phones,capacity,charge)?else{continue};
        let Some(log)=row["log_probability"].as_f64().filter(|x|x.is_finite()&&*x<=0.)else{continue};
        let Some(tokens)=row["tokens"].as_array().filter(|v|!v.is_empty()&&v.iter().all(|x|x.as_u64().is_some()))else{continue};
        charge(tokens.len()as u64)?;
        let nll=-log/tokens.len()as f64;accepted+=1;
        let better=selected.is_none_or(|(_,old,old_log,_)|nll<old||nll==old&&log>old_log);
        if better{selected=Some((index,nll,log,ids.len()));}
    }
    let Some((index,nll,log,count))=selected else{return Err("E_INCONCLUSIVE: no fully covered acquired Voice pronunciation".into())};
    let value=&rows[index]["value"];
    Ok(json!({"pronunciation":value,"proof":{"policy":POLICY,"availableCandidates":rows.len(),"validCandidates":accepted,
        "selectedCandidate":index,"frontierComplete":frontier,"rankedAvailableOnly":true,"nativeMeanTokenNll":nll,"nativeLogProbability":log,
        "transcriptDigest":operative::digest("voice-selected-pronunciation-transcript",&json!(text))?,
        "pronunciationDigest":operative::digest("voice-selected-pronunciation",value)?,"literalScalarCount":text.chars().count(),
        "language":value["language"],"phoneCount":count,"claimsCanonicalPronunciation":false,"claimsIntelligibility":false}}))
}
pub(crate) fn verify(receipt:&Value,pronunciation:&Value,text:&str,locale:&str,inventory_rows:&Value,capacity:usize,segments:&[Value],charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    charge(inventory_rows.as_array().map_or(0,|v|v.len()as u64)*32)?;
    let phones=inventory(inventory_rows)?;
    let ids=validate(pronunciation,text,locale,&phones,capacity,charge)?.ok_or("E_INTEGRITY: selected acquired literal pronunciation")?;
    if receipt["policy"]!=POLICY||receipt["rankedAvailableOnly"]!=true||receipt["claimsCanonicalPronunciation"]!=false||
        receipt["claimsIntelligibility"]!=false||receipt["frontierComplete"].as_bool().is_none()||
        receipt["transcriptDigest"]!=operative::digest("voice-selected-pronunciation-transcript",&json!(text))?||
        receipt["pronunciationDigest"]!=operative::digest("voice-selected-pronunciation",pronunciation)?||
        receipt["literalScalarCount"]!=text.chars().count()||receipt["phoneCount"]!=ids.len()||receipt["language"]!=pronunciation["language"]||
        receipt["nativeMeanTokenNll"].as_f64().is_none_or(|x|!x.is_finite()||x<0.)||
        receipt["nativeLogProbability"].as_f64().is_none_or(|x|!x.is_finite()||x>0.)||
        receipt["availableCandidates"].as_u64().is_none_or(|n|n==0||receipt["validCandidates"].as_u64().is_none_or(|k|k==0||k>n)||receipt["selectedCandidate"].as_u64().is_none_or(|i|i>=n))||
        ids.len()!=segments.len()||ids.iter().zip(segments).any(|(id,row)|row["phone"]!=*id){
        return Err("E_INTEGRITY: actual acquired Voice pronunciation choice or timeline".into())
    }Ok(())
}
fn c(v:Value)->Value{json!({"op":"const","value":v})}
fn v(name:&str)->Value{json!({"op":"var","name":name})}
fn get(value:Value,path:&str)->Value{json!({"op":"get","value":value,"path":path})}
fn input(path:&str,default:Value)->Value{json!({"op":"get","value":{"op":"input","path":""},"path":path,"default":c(default)})}
fn active()->Value{json!({"op":"and","items":[{"op":"not","value":v("manual")},{"op":"compare","operator":"eq","args":[input("/voicePronunciationChoice",Value::Null),c(json!(POLICY))]}]})}
fn branch(predicate:Value,yes:Value,no:Value)->Value{json!({"op":"if","condition":predicate,"then":yes,"else":no})}
pub(crate) fn proof()->Value{branch(active(),get(v("pronunciationSelection"),"/proof"),c(Value::Null))}
/// One actual phonology invocation for both old and new branches; native
/// routing binds that same invocation. Old exact deterministic choose and
/// old strict transcript AST remain untouched when new port is absent.
pub(crate) fn bind(program:&mut Value,inventory:&Value,capacity:u64)->Result<()>{
    let rows=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: actual Voice pronunciation bindings")?;
    let at=rows.iter().position(|r|r["name"]=="pronunciation").ok_or("E_MODEL: acquired pronunciation binding")?;
    let old=rows[at].pointer_mut("/value/else").ok_or("E_MODEL: old actual pronunciation route")?;
    if old.pointer("/value/name")!=Some(&json!("choose")){return Err("E_MODEL: exact old acquired pronunciation choice".into())}
    let decoder=old.pointer_mut("/value/args/0").ok_or("E_MODEL: actual acquired pronunciation decoder")?.take();
    *old.pointer_mut("/value/args/0").unwrap()=v("phonologyDecoded");
    let prior=old.clone();
    *old=branch(active(),get(v("pronunciationSelection"),"/pronunciation"),prior);
    let selector=json!({"op":"voice.select-acquired-pronunciation","request":{"op":"record","fields":{
        "policy":c(json!(POLICY)),"decoded":v("phonologyDecoded"),"transcript":input("/instruction",Value::Null),
        "language":input("/voicePronunciationLanguage",json!("")),"inventory":c(inventory.clone()),"capacity":c(json!(capacity))
    }}});
    rows.insert(at,json!({"name":"phonologyDecoded","value":branch(v("manual"),c(Value::Null),decoder)}));
    rows.insert(at+1,json!({"name":"pronunciationSelection","value":branch(active(),selector,c(Value::Null))}));
    let ids=rows.iter_mut().find(|r|r["name"]=="ids").and_then(|r|r.pointer_mut("/value/else")).ok_or("E_MODEL: exact literal Voice phone route")?;
    let prior=ids.clone();
    *ids=branch(active(),json!({"op":"map","itemName":"selectedUnit","value":get(v("pronunciation"),"/units"),
        "body":get(v("selectedUnit"),"/phone")}),prior);
    Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 fn unit(phone:u64,start:usize,end:usize)->Value{json!({"phone":phone,"start":start,"end":end,"stress":0.5,"boundary":"word"})}
 fn candidate(language:&str,units:Vec<Value>,score:f64)->Value{json!({"value":{"language":language,"units":units},"log_probability":score,"tokens":vec![1;30]})}
 #[test]fn complete_literal_candidate_survives_incomplete_frontier_and_wrong_language()->Result<()>{
    let inventory=json!([{"id":1,"language":"en"},{"id":2,"language":"en"},{"id":3,"language":"fr"}]);
    let text="A 猫";let rows=vec![candidate("en",vec![unit(1,0,1)],-1.),candidate("fr",vec![unit(3,0,3)],-2.),
        candidate("en",vec![unit(1,0,1),unit(2,2,3)],-4.),candidate("en",vec![unit(2,0,3)],-9.)];
    let q=json!({"policy":POLICY,"decoded":{"complete":false,"values":rows},"transcript":text,"language":"en","capacity":8,"inventory":inventory});
    let selected=choose(&q,&|_|Ok(()))?;
    assert_eq!(selected["pronunciation"],q["decoded"]["values"][2]["value"]);
    let proof=&selected["proof"];assert_eq!(proof["literalScalarCount"],3);assert_eq!(proof["validCandidates"],2);assert_eq!(proof["frontierComplete"],false);
    let timeline=[json!({"phone":1}),json!({"phone":2})];
    verify(proof,&selected["pronunciation"],text,"en",&inventory,8,&timeline,&|_|Ok(()))?;
    assert!(verify(proof,&selected["pronunciation"],text,"en",&inventory,8,&[json!({"phone":2}),json!({"phone":1})],&|_|Ok(())).is_err());
    let mut missing=q.clone();missing["decoded"]["values"]=json!([candidate("en",vec![unit(1,0,1)],-1.)]);
    assert!(choose(&missing,&|_|Ok(())).is_err());Ok(())
 }
 #[test]fn ordinary_signed_controller_retains_single_actual_decoder_and_legacy_choice()->Result<()>{
    let source:Value=serde_json::from_str(include_str!("bootstrap_voice.json"))?;
    let mut program=source["window"].clone();bind(&mut program,&json!([{"id":1,"language":"en"}]),8)?;
    let rows=program["body"]["value"]["bindings"].as_array().unwrap();
    let names=rows.iter().map(|r|r["name"].as_str().unwrap()).collect::<Vec<_>>();
    assert!(names.windows(3).any(|v|v==["phonologyDecoded","pronunciationSelection","pronunciation"]));
    let new=rows.iter().find(|r|r["name"]=="pronunciationSelection").unwrap();
    assert_eq!(new["value"]["then"]["op"],"voice.select-acquired-pronunciation");
    let old=rows.iter().find(|r|r["name"]=="pronunciation").unwrap();
    assert_eq!(old.pointer("/value/else/else/value/name"),Some(&json!("choose")));
    assert_eq!(old.pointer("/value/else/else/value/args/0/name"),Some(&json!("phonologyDecoded")));
    Ok(())
 }
}
