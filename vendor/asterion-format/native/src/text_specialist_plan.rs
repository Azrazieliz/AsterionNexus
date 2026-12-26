//! Resource-admitted coherent learned text specialists. One global selected
//! roster is intersected with each real graph; mirrored parameters are never
//! silently omitted from a head. The existing numerical route is authoritative.
use super::*;
use super::sound_sequence::specialists;
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="asterion.text-specialist-route/1";
const WRITING_HEADS:[(&str,&str);3]=[("realization","/forward"),("context","/encoder"),("semantic-parser","/semanticProduction/parser/forward")];
pub(crate) fn graph(program:&Value)->&Value{specialists::graph(program)}
pub(crate) fn declared(graph:&Value)->Result<BTreeSet<String>>{specialists::declared(graph)}
fn writing_heads(program:&Value)->Result<BTreeMap<String,(Value,u64)>>{
    let mut heads=BTreeMap::new();
    let beam=program["policy"]["beam_width"].as_u64().unwrap_or(1).max(1);
    let alternatives=program["policy"]["max_interpretations"].as_u64().unwrap_or(1).max(1);
    for(name,path)in WRITING_HEADS{
        let Some(graph)=program.pointer(path).filter(|v|v["nodes"].is_array())else{continue};
        let multiplier=match name{
            "realization"=>beam.saturating_mul(2), // optional corrective decode
            "semantic-parser"=>beam.saturating_mul(alternatives).saturating_mul(2),
            _=>2,
        };heads.insert(name.to_owned(),(graph.clone(),multiplier));
    }
    if heads.get("realization").is_none(){return Err("E_MODEL: actual acquired Writing producer graph".into())}Ok(heads)
}
fn selected(route:&Value)->Result<BTreeSet<String>>{
    let rows=route["selected"].as_array().ok_or("E_TYPE: exact text specialist roster")?;
    let set=rows.iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: text specialist identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if set.len()!=rows.len(){return Err("E_INTEGRITY: duplicate text specialist identity".into())}Ok(set)
}
fn check_graph_roster(route:&Value,heads:&BTreeMap<String,(Value,u64)>)->Result<()> {
    let global=selected(route)?;let mut union=BTreeSet::new();let mut expected=BTreeSet::new();
    for (name,(program,_))in heads{
        let ids=specialists::declared(specialists::graph(program))?;
        if ids.is_empty(){continue;}
        union.extend(ids.iter().cloned());expected.insert(name.as_str());
        if route["heads"][name]["selected"]!=json!(ids.intersection(&global).cloned().collect::<BTreeSet<_>>()){
            return Err("E_INTEGRITY: mirrored text specialist route differs from actual graph".into());
        }
    }
    if !global.is_subset(&union)||route["heads"].as_object().is_none_or(|m|m.keys().map(String::as_str).collect::<BTreeSet<_>>()!=expected){
        return Err("E_INTEGRITY: exact acquired text specialist head roster changed".into());
    }Ok(())
}
fn validate_header(route:&Value,profile:&str,revision:&str)->Result<()> {
    if route["policy"]!=POLICY||route["profile"]!=profile||route["revision"]!=revision||route["competenceVerified"]!=false{
        return Err("E_INTEGRITY: exact acquired text specialist route revision and profile".into());
    }Ok(())
}
impl NativeSession{
    fn text_specialist_payload(&self,operation:&str,b:&mut Budget<'_>)->Result<(String,Value)>{
        let id=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_MODEL: actual acquired text operation")?.object.to_string();
        let mech=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: actual text specialist mechanism")?;
        if mech["payload"]["acquisitionState"]!="trained_candidate"{return Err("E_UNAVAILABLE: actual acquired text mechanism".into())}
        let p=self.source.record("objects",operative::field(&mech["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: actual text specialist program")?;
        Ok((id,p["payload"].clone()))
    }
    fn text_specialist_heads(&self,profile:&str,b:&mut Budget<'_>)->Result<BTreeMap<String,(Value,u64)>>{
        if profile=="E07"{let(_,p)=self.text_specialist_payload("produce/document",b)?;return writing_heads(&p)}
        let mut heads=BTreeMap::new();let manifest=&self.source.reader.manifest().manifest;
        let root=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Creator profile")?.object.to_string();
        let source=self.source.record("objects",&root,b)?.ok_or("E_INCOMPLETE: signed Creator profile")?;
        let Some(card)=source["payload"]["content"]["executable.production"].as_array().filter(|v|v.len()==1).and_then(|v|v[0].as_str())else{return Ok(heads)};
        let Some(card)=self.source.record("objects",card,b)?else{return Ok(heads)};
        // Historical expanded editions lack the inner routed controller;
        // do not send a route they cannot execute or claim its receipt.
        if card["payload"]["textSpecialistPolicy"]!=POLICY{return Ok(heads)}
        // These are actual acquired numerical head exports, not the public
        // wrappers. Mechanism identity keys are safe exact nested route pins.
        for (operation,_)in &manifest.exports{
            b.branch()?;
            if !(operation.starts_with("owned/")||matches!(operation.as_str(),"creator/context-record"|"creator/construction-window")){continue;}
            let (id,program)=self.text_specialist_payload(operation,b)?;
            let graph=specialists::graph(&program);
            if !graph["nodes"].is_array(){continue;}
            let multiplier=if program["forward"].is_object(){program["policy"]["beam_width"].as_u64().unwrap_or(1).max(1)}else{1};
            if !specialists::declared(graph)?.is_empty(){heads.insert(id,(program,multiplier));}
        }Ok(heads)
    }
    pub(crate) fn text_specialist_plan(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        let profile=match m.profile{Some(Profile::Executable(7))=>"E07",Some(Profile::Executable(9))=>"E09",_=>return Err("E_SCOPE: acquired text specialist planner profile".into())};
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||q["expected"]!=self.source.revision()||!m.dependencies.is_empty(){
            return Err("E_PERMISSION: current signed acquired text executable required".into());}
        let heads=self.text_specialist_heads(profile,b)?;let working=self.available_memory()?.min(b.limits.memory_bytes);
        let mut route=specialists::select(self.source.revision(),&heads,working,b)?.unwrap_or(Value::Null);
        if !route.is_null(){route["policy"]=json!(POLICY);route["profile"]=json!(profile);validate_header(&route,profile,self.source.revision())?;check_graph_roster(&route,&heads)?;}
        Ok(json!({"schema":"asterion.text-specialist-plan/1","revision":self.source.revision(),"namespace":self.source.namespace(),"profile":profile,"route":route}))
    }
    pub(crate) fn validate_text_specialist_route(&self,profile:&str,route:&Value,b:&mut Budget<'_>)->Result<()> {
        if route.is_null(){return Ok(())}validate_header(route,profile,self.source.revision())?;
        check_graph_roster(route,&self.text_specialist_heads(profile,b)?)
    }
}
/// Route every actual nested Writing graph before decode. The same parser
/// drives semantic readback and optional correction; no later code can
/// silently reload its all-active original graph.
pub(crate) fn writing_program(program:&Value,route:&Value,b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<(Value,Value)>{
    if route["policy"]!=POLICY||route["profile"]!="E07"||route["competenceVerified"]!=false{return Err("E_INTEGRITY: acquired Writing kernel route".into());}
    let global=selected(route)?;let mut actual_heads=serde_json::Map::new();let mut found=BTreeSet::new();let mut union=BTreeSet::new();
    let bytes=crate::native_program::value_bytes(program,b.max_bytes,0)?;b.reserve(bytes)?;
    let mut result=program.clone();
    for(name,path)in WRITING_HEADS{
        let Some(graph)=program.pointer(path).filter(|v|v["nodes"].is_array())else{continue};
        let declared=specialists::declared(graph)?;if declared.is_empty(){continue;}
        union.extend(declared.iter().cloned());found.insert(name);
        let expected=json!(declared.intersection(&global).cloned().collect::<BTreeSet<_>>());
        if expected!=route["heads"][name]["selected"]{return Err("E_INTEGRITY: actual Writing mirrored graph route".into());}
        let (routed,receipt)=crate::owned_inference::route_specialists(graph,&expected,b,c)?;
        specialists::receipt(route,name,&receipt)?;
        *result.pointer_mut(path).ok_or("E_MODEL: actual Writing nested graph")?=routed;
        actual_heads.insert(name.into(),receipt);
    }
    if !global.is_subset(&union)||route["heads"].as_object().is_none_or(|m|m.keys().map(String::as_str).collect::<BTreeSet<_>>()!=found){return Err("E_INTEGRITY: actual Writing nested route roster".into())}
    Ok((result,json!({"schema":"asterion.executed-text-specialist-route/1","profile":"E07","revision":route["revision"],"selected":route["selected"],
        "heads":actual_heads,"competenceVerified":false})))
}
pub(crate) fn writing_receipt(route:&Value,actual:&Value)->Result<()> {
    if actual["schema"]!="asterion.executed-text-specialist-route/1"||actual["profile"]!="E07"||actual["revision"]!=route["revision"]||
        actual["selected"]!=route["selected"]||actual["competenceVerified"]!=false{return Err("E_INTEGRITY: executed Writing specialist receipt".into())}
    let planned=route["heads"].as_object().ok_or("E_TYPE: actual Writing route heads")?;
    let observed=actual["heads"].as_object().ok_or("E_TYPE: executed Writing route heads")?;
    if planned.len()!=observed.len(){return Err("E_INTEGRITY: actual Writing head receipt count".into())}
    for name in planned.keys(){specialists::receipt(route,name,&observed[name])?;}
    Ok(())
}
pub(crate) fn creator_receipt(route:&Value,result:&Value)->Result<()> {
    if route.is_null(){return Ok(())}
    let actual=&result["textSpecialistExecution"];
    if actual["schema"]!="asterion.creator-text-specialist-execution/1"||actual["revision"]!=route["revision"]||actual["selected"]!=route["selected"]||
        actual["allInvokedReceiptsChecked"]!=true||actual["competenceVerified"]!=false{return Err("E_INTEGRITY: actual Creator text specialist execution receipt".into())}Ok(())
}
pub(crate) fn mark_writing_execution(receipt:&mut Value,result:&Value){
    // The acquired parser is conditional on selected semantic Knowledge.
    // A selected/pruned graph alone never proves it actually ran.
    let parser_ran=result["values"].as_array().into_iter().flatten().chain(result["semanticProduction"]["rejectedCandidates"].as_array().into_iter().flatten())
        .any(|v|v["semanticReadback"]["observerExecuted"]==true);
    let produced=result["values"].as_array().is_some_and(|v|!v.is_empty())||result["semanticProduction"]["rejectedCandidates"].as_array().is_some_and(|v|!v.is_empty());
    for (name,head)in receipt["heads"].as_object_mut().into_iter().flatten(){head["completedInvocationObserved"]=json!(if name=="semantic-parser"{parser_ran}else{produced});}
}
