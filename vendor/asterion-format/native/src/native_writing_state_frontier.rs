//! Exact acquired character information states for an ordinary manuscript.
//! A sparse earlier recollection is an observation, not proof of persistence,
//! ignorance, identity in another scope, or chronology. History guides the
//! learned producer before the usual optional relationship agenda.
use super::*;
use std::collections::{BTreeMap,BTreeSet};

pub(super) const POLICY:&str="source-character-state/1";
fn actor(v:&Value)->bool{
    matches!(v["type"].as_str(),Some("character"|"person"|"agent"|"speaker"|"recipient"))&&
        v["entity"].as_str().is_some_and(|s|!s.is_empty())
}
fn matter(v:&Value)->bool{
    v["type"].as_str().is_some_and(|s|!s.is_empty())&&
        (v["entity"].as_str().is_some_and(|s|!s.is_empty())||pin(&v["claim"])||
            v.get("literal").is_some_and(|v|!v.is_null()&&!v.is_array()&&!v.is_object()))
}
fn event(claim:&Value)->Option<(&Value,&str,bool)>{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){return None}
    let atom=&claim["atom"];
    let predicate=atom["predicate"].as_str()?;
    let negative=atom["negative"].as_bool()?;
    let args=atom["arguments"].as_array().filter(|v|v.len()==2)?;
    if atom["scope"].as_str().is_none_or(str::is_empty)||!actor(&args[0])||!matter(&args[1]){return None}
    let effect=match predicate{"knows"=>negative,"learns"|"discovers" if !negative=>false,"forgets" if !negative=>true,_=>return None};
    Some((atom,predicate,effect))
}
/// Exact full original retained literal, parser identity and all carried
/// scalar spans are rebound before any older access observation can enter.
pub(super) fn history(q:&Value,ordinal:u64,selected:&BTreeMap<u64,&str>,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let Some(rows)=q.get("characterStateHistory")else{return Ok(vec![])};
    if q["characterStatePolicy"]!=POLICY||q["mode"]!="continue"{return Err("E_PERMISSION: manuscript-local state history only".into())}
    let mut last=0;let mut held=0u64;let mut output=Vec::new();
    for row in rows.as_array().ok_or("E_TYPE: actual retained character state history")?{
        b.branch()?;
        if row.as_object().map_or(0,|r|r.len())!=3{return Err("E_TYPE: exact history source fields".into())}
        let section=row["section"].as_u64().filter(|n|*n>last&&*n<ordinal&&!selected.contains_key(n)).ok_or("E_SCOPE: distinct earlier state source required")?;
        last=section;
        let literal=text(row,"literal")?;let obs=&row["observation"];
        b.charge(literal.len()as u64,0)?;
        if obs["schema"]!="asterion.writing-narrative-observation/1"||obs["literalSha256"]!=sha_text(literal)||
            !pin(&obs["parserProgramDigest"])||obs["canonicalWrite"]!=false||obs["independentAcceptance"]!=false{
            return Err("E_INTEGRITY: earlier state source changed".into())
        }
        let extent=(literal.chars().count()as u64).saturating_add(1).saturating_mul(std::mem::size_of::<usize>()as u64);
        if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact character state scalar bounds".into())}
        let bounds=literal.char_indices().map(|(i,_)|i).chain(std::iter::once(literal.len())).collect::<Vec<_>>();
        let mut checked=Vec::new();
        for claim in obs["claims"].as_array().ok_or("E_TYPE: retained state claims")?{
            b.branch()?;
            if event(claim).is_none(){continue}
            let span=claim["span"].as_array().filter(|r|r.len()==2).ok_or("E_TYPE: retained state claim span")?;
            let a=usize::try_from(span[0].as_u64().ok_or("E_SCOPE: actual state span start")?)?;
            let z=usize::try_from(span[1].as_u64().ok_or("E_SCOPE: actual state span end")?)?;
            let exact=literal_span(literal,&bounds,a,z)?;
            b.charge(exact.len()as u64,0)?;
            if claim["spanSha256"]!=sha_text(exact){return Err("E_INTEGRITY: actual retained state span changed".into())}
            held=held.checked_add(crate::native_program::value_bytes(claim,b.limits.memory_bytes,0)?.saturating_add(256))
                .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: exact retained state source history")?;
            checked.push(claim.clone());
        }
        if !checked.is_empty(){output.push(json!({"section":section,"literalSha256":obs["literalSha256"],
            "parserProgramDigest":obs["parserProgramDigest"],"claims":checked}));}
    }
    Ok(output)
}
#[derive(Default)]
struct Scene{observed:BTreeSet<(String,bool)>,effects:BTreeSet<bool>}
struct Track{identity:Value,actor:String,scenes:BTreeMap<u64,Scene>}
pub(super) fn condition(mut capture:String,carriage:&Value,first_only:bool,replay:Option<&Value>,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    if let Some(replay)=replay{
        if replay["schema"]!="asterion.writing-character-state-context/1"{return Err("E_INTEGRITY: retained character state context schema".into())}
        if replay["state"]=="resource-pending"{return Ok((capture,replay.clone()))}
    }
    let wanted=replay.and_then(|row|row["conditionedTracks"].as_array());
    if replay.is_some()&&wanted.is_none(){return Err("E_INTEGRITY: exact retained state context selection".into())}
    let mut tracks=BTreeMap::<String,Track>::new();let mut active=BTreeSet::<String>::new();
    let mut held=0u64;let current=carriage["currentSection"].as_u64().ok_or("E_SCOPE: current character state section")?;
    for source in carriage["sources"].as_array().into_iter().flatten().chain(carriage["characterStateSources"].as_array().into_iter().flatten()){
        let section=source["section"].as_u64().ok_or("E_SCOPE: actual character state history source")?;
        let parser=source["parserProgramDigest"].as_str().ok_or("E_SCOPE: exact character state parser")?;
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;let Some((atom,predicate,effect))=event(claim)else{continue};
            let identity=json!({"parser":parser,"scope":atom["scope"],"character":atom["arguments"][0],"matter":atom["arguments"][1]});
            let key=operative::digest_metered("writing-character-state-track/1",&identity,&mut|n|b.charge(n,0))?;
            let actor_key=operative::digest_metered("writing-character-state-actor/1",&json!([parser,atom["scope"],atom["arguments"][0]]),&mut|n|b.charge(n,0))?;
            if section+1==current{active.insert(actor_key.clone());}
            if !tracks.contains_key(&key){
                held=held.checked_add(crate::native_program::value_bytes(&identity,b.limits.memory_bytes,0)?.saturating_add(512))
                    .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual character state track")?;
                tracks.insert(key.clone(),Track{identity,actor:actor_key,scenes:BTreeMap::new()});
            }
            let track=tracks.get_mut(&key).unwrap();
            if !track.scenes.contains_key(&section){held=held.checked_add(384).filter(|n|*n<=b.limits.memory_bytes/2)
                .ok_or("E_RESOURCE_EXHAUSTED: actual character state evidence")?;}
            let scene=track.scenes.entry(section).or_default();
            if scene.observed.insert((predicate.to_owned(),atom["negative"].as_bool().unwrap())){scene.effects.insert(effect);}
        }
    }
    let mut ranked=tracks.into_iter().collect::<Vec<_>>();
    ranked.sort_by(|(ak,a),(zk,z)|{
        let latest_a=a.scenes.last_key_value().map(|(i,_)|*i).unwrap_or(0);
        let latest_z=z.scenes.last_key_value().map(|(i,_)|*i).unwrap_or(0);
        active.contains(&z.actor).cmp(&active.contains(&a.actor)).then(latest_z.cmp(&latest_a)).then(ak.cmp(zk))
    });
    let mut included=Vec::new();let mut omitted=0usize;
    for(key,track)in ranked{
        b.branch()?;
        if wanted.is_some_and(|rows|!rows.iter().any(|v|v==&key)){continue}
        let mut compact=track.identity;
        // Exact previous positive acquisition and loss events remain
        // distinct. A later source with both effects is deliberately
        // unresolved instead of inventing an ending state.
        let events=track.scenes.iter().map(|(section,scene)|json!([section,scene.observed])).collect::<Vec<_>>();
        let latest=track.scenes.last_key_value().map(|(number,scene)|{
            let last=if scene.effects.len()==1{Some(!*scene.effects.first().unwrap())}else{None};
            json!({"section":number,"observedKnowledgeEffect":last})
        }).unwrap_or(Value::Null);
        compact.as_object_mut().unwrap().remove("parser");
        compact["observedInSections"]=json!(events);compact["mostRecentObservedEffect"]=latest;
        let wire=serde_json::to_string(&compact)?;
        let header=if included.is_empty(){"\nPrior character knowledge evidence. Explicit learning/discovery, ignorance, remembering and forgetting may change a character's state. These are source-local observations in presentation order, not proof of persistence, actual chronology or missing disclosures. Preserve their distinctions and explain changes when appropriate.\n"}else{"\n"};
        if capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
            let next=format!("{capture}{header}{wire}");
            if fits(&next,b)?{capture=next;included.push(key);if first_only{break}continue}
        }
        omitted+=1;
    }
    if let Some(expected)=wanted{
        if &json!(included)!=&json!(expected){return Err("E_INTEGRITY: retained actual state context not recovered".into())}
        return Ok((capture,replay.unwrap().clone()))
    }
    Ok((capture,json!({"schema":"asterion.writing-character-state-context/1","conditionedTracks":included,
        "capacityPendingTracks":omitted,"unknownHistoryIsNotContradiction":true,"qualityAccepted":false,"canonicalWrite":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn nonadjacent_observed_states_are_actual_generation_context_not_assumed_persistence()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let claim=|predicate:&str,negative:bool,span:&str,quoted:bool|json!({
            "atom":{"predicate":predicate,"scope":"city","negative":negative,"arguments":[{"entity":"Mira","type":"character"},{"entity":"map","type":"object"}]},
            "commitment":if quoted{"quoted"}else{"asserted"},"speaker":if quoted{json!("other")}else{Value::Null},
            "span":[0,span.chars().count()],"spanSha256":sha_text(span)});
        let literal="Mira found the map.";
        let row=json!({"section":2,"literal":literal,"observation":{"schema":"asterion.writing-narrative-observation/1",
            "literalSha256":sha_text(literal),"parserProgramDigest":"a".repeat(64),"canonicalWrite":false,"independentAcceptance":false,
            "claims":[claim("discovers",false,literal,false)]}});
        let request=json!({"mode":"continue","characterStatePolicy":POLICY,"characterStateHistory":[row]});
        let records=history(&request,6,&BTreeMap::new(),&mut b)?;
        assert_eq!(records.len(),1);
        let latest=json!({"section":5,"parserProgramDigest":"a".repeat(64),"literalSha256":"source",
            "claims":[claim("forgets",false,"Mira forgot.",false),claim("knows",false,"Mira remembered.",true)]});
        let carried=json!({"currentSection":6,"characterStateSources":records,"sources":[latest]});
        let (actual,receipt)=condition("Owner scene".into(),&carried,false,None,&mut b,|_,_|Ok(true))?;
        assert!(actual.contains("discovers")&&actual.contains("forgets"));assert!(!actual.contains("remembered"));
        assert!(actual.contains("observedKnowledgeEffect\":false"));
        assert_eq!(receipt["conditionedTracks"].as_array().unwrap().len(),1);
        let (same,_)=condition("Owner scene".into(),&carried,false,None,&mut b,|_,_|Ok(false))?;
        assert_eq!(same,"Owner scene");
        let mut invalid=request;invalid["characterStateHistory"][0]["observation"]["claims"][0]["spanSha256"]=json!("f".repeat(64));
        assert!(history(&invalid,6,&BTreeMap::new(),&mut b).is_err());
        Ok(())
    }
}
