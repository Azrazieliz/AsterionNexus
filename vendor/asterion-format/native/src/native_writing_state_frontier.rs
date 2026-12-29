//! Exact acquired character information states for an ordinary manuscript.
//! A sparse earlier recollection is an observation, not proof of persistence,
//! ignorance, identity in another scope, or chronology. History guides the
//! learned producer before the usual optional relationship agenda.
use super::*;
use std::collections::{BTreeMap,BTreeSet};

pub(super) const POLICY:&str="source-character-state/1";
pub(super) const RELATIONAL_POLICY:&str="source-character-relations/2";
pub(super) const SCOPED_EVENT_POLICY:&str="source-character-event-relations/3";
pub(super) fn supports(v:&Value)->bool{v.as_str().is_some_and(|s|s==POLICY||s==RELATIONAL_POLICY||s==SCOPED_EVENT_POLICY)}
pub(super) fn open(v:&Value)->bool{v.as_str().is_some_and(|s|s==RELATIONAL_POLICY||s==SCOPED_EVENT_POLICY)}
pub(super) fn mode(q:&Value)->bool{q["mode"]=="continue"||open(&q["characterStatePolicy"])&&q["mode"]=="revise-context"}
pub(super) fn schema(policy:&Value)->&'static str{match policy.as_str(){Some(SCOPED_EVENT_POLICY)=>"asterion.writing-character-state-context/3",Some(RELATIONAL_POLICY)=>"asterion.writing-character-state-context/2",_=>"asterion.writing-character-state-context/1"}}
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
/// Open typed actor relation, independent of fixed knowledge predicates.
 /// Neither prediction nor absence of a later claim is a state transition.
pub(super) fn relational(claim:&Value)->bool{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){return false}
    let atom=&claim["atom"];
    atom["predicate"].as_str().is_some_and(|s|!s.is_empty())&&atom["negative"].as_bool().is_some()&&
        atom["scope"].as_str().is_some_and(|s|!s.is_empty())&&
        atom["arguments"].as_array().is_some_and(|args|!args.is_empty()&&args.iter().all(matter)&&args.iter().any(actor))
}
pub(super) fn temporal_term(v:&Value)->bool{matches!(v["type"].as_str(),Some("time"|"instant"))&&matter(v)}
pub(super) fn event_term(v:&Value)->bool{v["type"]=="event"&&v["entity"].as_str().is_some_and(|s|!s.is_empty())}
pub(super) fn scoped_event(claim:&Value)->bool{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){return false}
    let atom=&claim["atom"];
    atom["predicate"].as_str().is_some_and(|s|!s.is_empty())&&atom["negative"].as_bool().is_some()&&
        atom["scope"].as_str().is_some_and(|s|!s.is_empty())&&atom["arguments"].as_array().is_some_and(|args|
            !args.is_empty()&&args.iter().all(matter)&&(args.iter().any(temporal_term)||
                atom["predicate"]=="occurs-once"&&args.len()==1&&event_term(&args[0])))
}
pub(super) fn anchored(policy:&Value,claim:&Value)->bool{
    open(policy)&&(relational(claim)||policy==SCOPED_EVENT_POLICY&&scoped_event(claim))
}
/// Exact full original retained literal, parser identity and all carried
/// scalar spans are rebound before any older access observation can enter.
pub(super) fn history(q:&Value,ordinal:u64,selected:&BTreeMap<u64,&str>,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let Some(rows)=q.get("characterStateHistory")else{return Ok(vec![])};
    if !supports(&q["characterStatePolicy"])||!mode(q){return Err("E_PERMISSION: manuscript-local state history only".into())}
    let policy=&q["characterStatePolicy"];let open=open(policy);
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
            let eligible=if open{anchored(policy,claim)}else{event(claim).is_some()};
            if !eligible{continue}
            let span=claim["span"].as_array().filter(|r|r.len()==2).ok_or("E_TYPE: retained state claim span")?;
            let a=usize::try_from(span[0].as_u64().ok_or("E_SCOPE: actual state span start")?)?;
            let z=usize::try_from(span[1].as_u64().ok_or("E_SCOPE: actual state span end")?)?;
            let exact=literal_span(literal,&bounds,a,z)?;
            b.charge(exact.len()as u64,0)?;
            if claim["spanSha256"]!=sha_text(exact){return Err("E_INTEGRITY: actual retained state span changed".into())}
            held=held.checked_add(crate::native_program::value_bytes(claim,b.limits.memory_bytes,0)?.saturating_add(256))
                .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: exact retained state source history")?;
            let mut retained=claim.clone();
            if open{
                held=held.checked_add(exact.len()as u64).filter(|n|*n<=b.limits.memory_bytes/2)
                    .ok_or("E_RESOURCE_EXHAUSTED: exact actor relation anchor custody")?;
                retained["literalAnchor"]=json!(exact);
            }
            checked.push(retained);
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
    if open(&carriage["characterStatePolicy"]){
        return condition_relations(capture,carriage,first_only,replay,b,fits);
    }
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

/// Native generation sees the actual earlier narrated wording under a
/// bounded tokenizer-admitted context, rather than only a machine JSON
/// representation that the byte-language course did not acquire as prose.
/// Preserve exact competing predicates/polarity in a group; presentation
/// order is explicitly not persisted world state or canonical chronology.
fn condition_relations(mut capture:String,carriage:&Value,first_only:bool,replay:Option<&Value>,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let policy=&carriage["characterStatePolicy"];let receipt_schema=schema(policy);
    if let Some(replay)=replay{
        if replay["schema"]!=receipt_schema{return Err("E_INTEGRITY: retained open actor relation schema".into())}
        if replay["state"]=="resource-pending"{return Ok((capture,replay.clone()))}
    }
    let wanted=replay.and_then(|row|row["conditionedTracks"].as_array());
    if replay.is_some()&&wanted.is_none(){return Err("E_INTEGRITY: retained actor relation selection".into())}
    #[derive(Clone)]struct Anchor{section:u64,start:u64,sha:String,literal:String}
    struct Relations{actors:BTreeSet<String>,variants:BTreeMap<String,(Anchor,Anchor)>}
    let mut tracks=BTreeMap::<String,Relations>::new();
    let mut active=BTreeSet::<String>::new();let mut recalled=BTreeSet::<String>::new();
    let mut held=0u64;let mut unavailable=0usize;let current=carriage["currentSection"].as_u64().ok_or("E_SCOPE: current actor relation section")?;
    for (selected,source) in carriage["sources"].as_array().into_iter().flatten().map(|s|(true,s))
        .chain(carriage["characterStateSources"].as_array().into_iter().flatten().map(|s|(false,s))){
        let section=source["section"].as_u64().ok_or("E_SCOPE: actual earlier actor relation source")?;
        let parser=source["parserProgramDigest"].as_str().ok_or("E_SCOPE: actual actor relation parser")?;
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;if !anchored(policy,claim){continue}
            let atom=&claim["atom"];let args=atom["arguments"].as_array().unwrap();
            let identity=json!({"parser":parser,"scope":atom["scope"],"typedArguments":args});
            let key=operative::digest_metered("writing-open-actor-relation/2",&identity,&mut|n|b.charge(n,0))?;
            let predicate=operative::digest_metered("writing-open-actor-relation-variant/2",
                &json!({"predicate":atom["predicate"],"negative":atom["negative"]}),&mut|n|b.charge(n,0))?;
            let mut actors=BTreeSet::new();
            for a in args.iter().filter(|v|actor(v)||policy==SCOPED_EVENT_POLICY&&(event_term(v)||temporal_term(v))){
                let actor_key=operative::digest_metered("writing-open-actor-relation-person/2",
                    &json!([parser,atom["scope"],a]),&mut|n|b.charge(n,0))?;
                if section+1==current{active.insert(actor_key.clone());}
                if selected{recalled.insert(actor_key.clone());}
                actors.insert(actor_key);
            }
            let Some(literal)=claim["literalAnchor"].as_str().filter(|s|!s.is_empty())else{unavailable+=1;continue};
            if claim["spanSha256"]!=sha_text(literal){return Err("E_INTEGRITY: actor relation literal anchor changed".into())}
            let start=claim["span"].as_array().and_then(|r|r.first()).and_then(Value::as_u64).ok_or("E_SCOPE: actor relation anchor start")?;
            let anchor=Anchor{section,start,sha:claim["spanSha256"].as_str().unwrap().into(),literal:literal.into()};
            if !tracks.contains_key(&key){
                held=held.checked_add(crate::native_program::value_bytes(&identity,b.limits.memory_bytes,0)?.saturating_add(512))
                    .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: open actor relation history")?;
                tracks.insert(key.clone(),Relations{actors,variants:BTreeMap::new()});
            }
            let track=tracks.get_mut(&key).unwrap();
            if let Some((first,last))=track.variants.get_mut(&predicate){
                // Actual presentation range, not a resulting fact.
                if (section,start)<(first.section,first.start){
                    held=held.saturating_sub(first.literal.len()as u64).checked_add(literal.len()as u64)
                        .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: first actor relation anchor")?;*first=anchor.clone();
                }
                if (section,start)>(last.section,last.start){
                    held=held.saturating_sub(last.literal.len()as u64).checked_add(literal.len()as u64)
                        .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: last actor relation anchor")?;*last=anchor;
                }
            }else{
                held=held.checked_add((literal.len()as u64).saturating_mul(2).saturating_add(384))
                    .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: open actor relation variants")?;
                track.variants.insert(predicate,(anchor.clone(),anchor));
            }
        }
    }
    let mut ranked=tracks.into_iter().collect::<Vec<_>>();
    ranked.sort_by(|(ak,a),(zk,z)|{
        let relevant=|r:&Relations,set:&BTreeSet<String>|r.actors.iter().any(|id|set.contains(id));
        let latest=|r:&Relations|r.variants.values().map(|(_,a)|a.section).max().unwrap_or(0);
        relevant(z,&active).cmp(&relevant(a,&active)).then(relevant(z,&recalled).cmp(&relevant(a,&recalled)))
            .then(latest(z).cmp(&latest(a))).then(ak.cmp(zk))
    });
    let mut included=Vec::new();let mut omitted=0usize;let mut evidence=Vec::new();
    let mut carried=BTreeSet::<(u64,u64,String)>::new();
    for(key,track)in ranked{
        b.branch()?;if wanted.is_some_and(|r|!r.iter().any(|v|v==&key)){continue}
        let mut anchors=BTreeMap::new();let mut group=BTreeSet::new();
        for(a,z)in track.variants.values(){for anchor in [a,z]{
            let address=(anchor.section,anchor.start,anchor.sha.clone());
            group.insert(address.clone());
            if !carried.contains(&address){anchors.insert(address,anchor);}
        }}
        // Each candidate group preserves observed opposing variants; a
        // tokenizer-constrained group may abstain, never pick a convenient
        // single polarity as if it were the character's current state.
        let mut fragment=String::new();
        if included.is_empty(){fragment.push_str("
Earlier exact character-related narration. Use these actual observations when relevant; the order shown is presentation order, not an assumed current state. Preserve distinctions and explain real changes.
");}
        for(anchor,source)in &anchors{
            use std::fmt::Write as _;
            write!(&mut fragment,"Earlier section {}: {}
",anchor.0,source.literal)?;
        }
        if capture.len().checked_add(fragment.len()).is_some_and(|n|n as u64<=b.limits.memory_bytes){
            let next=format!("{capture}{fragment}");
            if fits(&next,b)?{
                for(address,_)in anchors{carried.insert(address);}
                evidence.push(json!({"track":key,"sourceAnchors":group.iter().map(|(section,start,sha)|json!([section,start,sha])).collect::<Vec<_>>() }));
                capture=next;included.push(key);if first_only{break}continue
            }
        }
        omitted+=1;
    }
    if let Some(expected)=wanted{
        if &json!(included)!=&json!(expected)||replay.unwrap()["actualLiteralAnchors"]!=json!(evidence){
            return Err("E_INTEGRITY: retained actor relation context not recovered".into())}
        return Ok((capture,replay.unwrap().clone()))
    }
    Ok((capture,json!({"schema":receipt_schema,"conditionedTracks":included,"actualLiteralAnchors":evidence,
        "capacityPendingTracks":omitted,"unavailableLiteralAnchorClaims":unavailable,"unknownHistoryIsNotContradiction":true,
        "exclusiveStateOrChronologyInferred":false,"qualityAccepted":false,"canonicalWrite":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn open_actor_relations_supply_exact_competing_narration_not_an_inferred_state()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let claim=|predicate:&str,negative:bool,span:&str,quoted:bool|json!({
            "atom":{"predicate":predicate,"scope":"harbor","negative":negative,
              "arguments":[{"entity":"Ada","type":"character"},{"entity":"compass","type":"object"}]},
            "commitment":if quoted{"quoted"}else{"asserted"},"speaker":if quoted{json!("other")}else{Value::Null},
            "span":[0,span.chars().count()],"spanSha256":sha_text(span)});
        let earlier="Ada carried the compass.";
        let later="Ada no longer carried the compass.";
        let row=|section:u64,literal:&str,claims:Vec<Value>|json!({"section":section,"literal":literal,"observation":{
            "schema":"asterion.writing-narrative-observation/1","literalSha256":sha_text(literal),
            "parserProgramDigest":"b".repeat(64),"canonicalWrite":false,"independentAcceptance":false,"claims":claims}});
        let request=json!({"mode":"revise-context","characterStatePolicy":RELATIONAL_POLICY,"characterStateHistory":[
            row(2,earlier,vec![claim("carries",false,earlier,false)]),
            row(6,later,vec![claim("carries",true,later,false),claim("owns",true,later,true)])]});
        let history=history(&request,9,&BTreeMap::new(),&mut b)?;
        let carriage=json!({"characterStatePolicy":RELATIONAL_POLICY,"currentSection":9,"sources":[],"characterStateSources":history});
        let(captured,proof)=condition("Owner direction".into(),&carriage,false,None,&mut b,|_,_|Ok(true))?;
        assert!(captured.contains(earlier)&&captured.contains(later));
        assert_eq!(proof["exclusiveStateOrChronologyInferred"],false);
        assert_eq!(proof["conditionedTracks"].as_array().unwrap().len(),1);
        assert_eq!(proof["actualLiteralAnchors"][0]["sourceAnchors"].as_array().unwrap().len(),2);
        Ok(())
    }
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
