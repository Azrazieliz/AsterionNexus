//! Corrective production evidence for character information access. A
//! polarity change in two successive observed manuscript passages may be a
//! deliberate plot advance. Never reverse it or infer a disclosure from a
//! quotation, hearsay, a promise, a different character, or a lexical match.
//! A candidate can improve this local continuity check only by retaining the
//! original state and explicitly furnishing its matching learned transition.
use super::*;
use std::collections::{BTreeMap,BTreeSet};

type Key=String;
#[derive(Clone)]
struct State{negative:bool,atom:Value,anchor:Value}
struct Local{states:BTreeMap<Key,State>,ambiguous:BTreeSet<Key>,transitions:BTreeMap<Key,BTreeSet<bool>>,
    transition_states:BTreeMap<Key,State>}
pub(super) struct Prior{states:BTreeMap<Key,State>}
pub(super) struct Conflict{prior:State,current:State}
pub(super) type Conflicts=BTreeMap<Key,Conflict>;

fn actor(term:&Value)->bool{
    matches!(term["type"].as_str(),Some("character"|"person"|"agent"|"speaker"|"recipient"))&&
        term["entity"].as_str().is_some_and(|s|!s.is_empty())
}
fn matter(term:&Value)->bool{
    term["type"].as_str().is_some_and(|s|!s.is_empty())&&
        (term["entity"].as_str().is_some_and(|s|!s.is_empty())||
         term["claim"].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))||
         term.get("literal").is_some_and(|v|!v.is_null()&&!v.is_array()&&!v.is_object()))
}
fn key(atom:&Value,b:&mut Budget<'_>)->Result<Option<Key>>{
    let Some(scope)=atom["scope"].as_str().filter(|s|!s.is_empty())else{return Ok(None)};
    let Some(args)=atom["arguments"].as_array().filter(|v|v.len()==2)else{return Ok(None)};
    if !actor(&args[0])||!matter(&args[1]){return Ok(None)}
    Ok(Some(operative::digest_metered("writing-exact-character-access-key/1",
        &json!({"scope":scope,"typedArguments":args}),&mut|n|b.charge(n,0))?))
}
fn local(source:&Value,effects:bool,b:&mut Budget<'_>)->Result<Local>{
    let mut result=Local{states:BTreeMap::new(),ambiguous:BTreeSet::new(),transitions:BTreeMap::new(),transition_states:BTreeMap::new()};
    let mut retained=0u64;
    for claim in source["claims"].as_array().into_iter().flatten(){
        b.branch()?;
        // Information in a quote or hypothetical reading is not narrator
        // access. Intentional alternative scopes stay entirely independent.
        if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){continue}
        let atom=&claim["atom"];
        let Some(negative)=atom["negative"].as_bool()else{continue};
        let Some(predicate)=atom["predicate"].as_str()else{continue};
        if !matches!(predicate,"knows"|"learns"|"discovers"|"forgets"){continue}
        let Some(key)=key(atom,b)?else{continue};
        if predicate=="knows"{
            if let Some(old)=result.states.get(&key){
                if old.negative!=negative{result.ambiguous.insert(key);}
                continue
            }
            let anchor=json!({"section":source["section"],"sourceLiteralSha256":source["literalSha256"],
                "span":claim["span"],"spanSha256":claim["spanSha256"]});
            let extent=crate::native_program::value_bytes(atom,b.limits.memory_bytes,0)?
                .saturating_add(crate::native_program::value_bytes(&anchor,b.limits.memory_bytes,0)?)
                .saturating_add(384);
            retained=retained.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/3)
                .ok_or("E_RESOURCE_EXHAUSTED: exact acquired character access states")?;
            result.states.insert(key,State{negative,atom:atom.clone(),anchor});
        }else if !negative{
            // Learning/discovery can explain newly knowing, forgetting can
            // explain no longer knowing. A communication event alone cannot.
            retained=retained.checked_add(160).filter(|n|*n<=b.limits.memory_bytes/3)
                .ok_or("E_RESOURCE_EXHAUSTED: acquired character access transitions")?;
            let effect=predicate=="forgets";
            if effects&&!result.transition_states.contains_key(&key){
                let anchor=json!({"section":source["section"],"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
                retained=retained.checked_add(crate::native_program::value_bytes(atom,b.limits.memory_bytes,0)?
                    .saturating_add(crate::native_program::value_bytes(&anchor,b.limits.memory_bytes,0)?).saturating_add(384))
                    .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: exact acquired character transition effect")?;
                result.transition_states.insert(key.clone(),State{negative:effect,atom:atom.clone(),anchor});
            }
            result.transitions.entry(key).or_default().insert(effect);
        }
    }
    for key in &result.ambiguous{result.states.remove(key);}
    Ok(result)
}
pub(super) fn prior(carriage:&Value,parser:&Value,b:&mut Budget<'_>)->Result<Prior>{
    // Retrieval may omit intervening sections. Use the actual immediately
    // preceding passage, rather than inventing a persistent state from an
    // older isolated recollection or equating presentation with chronology.
    let last=carriage["currentSection"].as_u64().and_then(|n|n.checked_sub(1));
    let source=carriage["sources"].as_array().into_iter().flatten().find(|row|
        row["section"].as_u64()==last&&last.is_some()&&row["parserProgramDigest"]==*parser);
    let Some(source)=source else{return Ok(Prior{states:BTreeMap::new()})};
    let effects=carriage["characterStatePolicy"]=="source-character-state/1"||carriage["characterStatePolicy"]=="source-character-event-relations/3";
    let mut observations=local(source,effects,b)?;
    if effects{
        // A directly preceding, explicitly asserted acquisition/loss is a
        // meaningful transition even without another "knows" statement.
        // Never elect a resulting state when the source has conflicting
        // effects or asserted states; source presentation is not chronology.
        for(key,effect)in observations.transition_states{
            let unique=observations.transitions.get(&key).is_some_and(|v|v.len()==1);
            if !unique||observations.ambiguous.contains(&key)||observations.states.get(&key).is_some_and(|s|s.negative!=effect.negative){
                observations.states.remove(&key);continue
            }
            observations.states.entry(key).or_insert(effect);
        }
    }
    Ok(Prior{states:observations.states})
}
fn conflicts_from(prior:&Prior,current:&Local,b:&mut Budget<'_>)->Result<Conflicts>{
    let mut conflicts=Conflicts::new();let mut retained=0u64;
    for(key,state)in &current.states{
        b.branch()?;
        let Some(earlier)=prior.states.get(key)else{continue};
        if earlier.negative==state.negative||current.transitions.get(key).is_some_and(|v|v.contains(&state.negative)){continue}
        retained=retained.checked_add(crate::native_program::value_bytes(&earlier.atom,b.limits.memory_bytes,0)?
            .saturating_add(crate::native_program::value_bytes(&state.atom,b.limits.memory_bytes,0)?)
            .saturating_add(crate::native_program::value_bytes(&earlier.anchor,b.limits.memory_bytes,0)?)
            .saturating_add(crate::native_program::value_bytes(&state.anchor,b.limits.memory_bytes,0)?)
            .saturating_add(512)).filter(|n|*n<=b.limits.memory_bytes/3)
            .ok_or("E_RESOURCE_EXHAUSTED: actual scoped access repair witnesses")?;
        conflicts.insert(key.clone(),Conflict{prior:earlier.clone(),current:state.clone()});
    }
    Ok(conflicts)
}
pub(super) fn diagnose(prior:&Prior,observation:&Value,b:&mut Budget<'_>)->Result<Conflicts>{
    conflicts_from(prior,&local(observation,false,b)?,b)
}
pub(super) fn feedback(conflicts:&Conflicts)->Value{
    json!(conflicts.values().map(|c|{
        let mut row=json!({
            "earlierAssertedAccess":c.prior.atom,"earlierSource":c.prior.anchor,
            "currentAssertedAccess":c.current.atom,"currentSource":c.current.anchor,
            "matchingTransition":if c.current.negative{"asserted-forgets"}else{"asserted-learns-or-discovers"},
            "mustPreserveCurrentState":true,"unobservedAccessIsNotIgnorance":true,
            "communicationDoesNotEstablishRecipientKnowledge":true,
            "intentionalPlotChangePossible":true});
        if c.prior.atom["predicate"]!="knows"{
            row.as_object_mut().unwrap().remove("earlierAssertedAccess");
            row["earlierObservedTransition"]=c.prior.atom.clone();
            row["earlierTransitionKnowledgeEffect"]=json!(!c.prior.negative);
        }
        row
    }).collect::<Vec<_>>())
}
pub(super) struct Comparison{pub remaining:usize,pub repaired:usize,pub newly_unexplained:usize,pub unsupported_removal:usize}
pub(super) fn compare(prior:&Prior,initial:&Conflicts,candidate:&Value,b:&mut Budget<'_>)->Result<Comparison>{
    let candidate=local(candidate,false,b)?;
    let next=conflicts_from(prior,&candidate,b)?;
    let mut result=Comparison{remaining:next.len(),repaired:0,newly_unexplained:next.keys()
        .filter(|key|!initial.contains_key(*key)).count(),unsupported_removal:0};
    for(key,conflict)in initial{
        b.branch()?;
        if next.contains_key(key){continue}
        // Preserve the actual reversal (including its actor, matter and
        // polarity). Merely dropping it, reversing it, attributing it to a
        // speaker, or manufacturing ambiguous assertions does not qualify.
        if candidate.states.get(key).is_some_and(|state|state.atom==conflict.current.atom)&&
            candidate.transitions.get(key).is_some_and(|v|v.contains(&conflict.current.negative)){
            result.repaired+=1;
        }else{result.unsupported_removal+=1;}
    }
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn claim(predicate:&str,who:&str,scope:&str,negative:bool,commitment:&str)->Value{
        json!({"atom":{"predicate":predicate,"scope":scope,"negative":negative,
            "arguments":[{"entity":who,"type":"character"},{"entity":"the sealed map","type":"object"}]},
            "commitment":commitment,"speaker":if commitment=="quoted"{json!("a witness")}else{Value::Null},
            "span":[0,8],"spanSha256":"exact-span"})
    }
    #[test]fn explicit_previous_acquisition_is_a_state_effect_only_under_new_policy()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source=json!({"section":3,"parserProgramDigest":"same","literalSha256":"prior",
            "claims":[claim("discovers","Mira","city",false,"asserted")]});
        let mut carried=json!({"currentSection":4,"sources":[source]});
        let current=json!({"literalSha256":"draft","claims":[claim("knows","Mira","city",true,"asserted")]});
        assert!(diagnose(&prior(&carried,&json!("same"),&mut b)?,&current,&mut b)?.is_empty());
        carried["characterStatePolicy"]=json!("source-character-state/1");
        let p=prior(&carried,&json!("same"),&mut b)?;
        let conflicts=diagnose(&p,&current,&mut b)?;
        assert_eq!(conflicts.len(),1);
        assert_eq!(feedback(&conflicts)[0]["earlierObservedTransition"]["predicate"],"discovers");
        assert!(feedback(&conflicts)[0].get("earlierAssertedAccess").is_none());
        let candidate=json!({"claims":[claim("knows","Mira","city",true,"asserted"),claim("forgets","Mira","city",false,"asserted")]});
        assert_eq!(compare(&p,&conflicts,&candidate,&mut b)?.repaired,1);
        // Ambiguous multiple effects in the same scope do not establish an
        // ending state, and an older isolated event cannot establish a gap.
        carried["sources"][0]["claims"].as_array_mut().unwrap().push(claim("forgets","Mira","city",false,"asserted"));
        assert!(diagnose(&prior(&carried,&json!("same"),&mut b)?,&current,&mut b)?.is_empty());
        carried["sources"][0]["section"]=json!(2);
        assert!(diagnose(&prior(&carried,&json!("same"),&mut b)?,&current,&mut b)?.is_empty());
        Ok(())
    }
    #[test]fn retains_changed_access_but_requires_actual_acquisition_or_forgetting()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let old=claim("knows","Mira","city",true,"asserted");
        let knew=claim("knows","Tovan","city",false,"asserted");
        let carried=json!({"currentSection":3,"sources":[{"section":1,"parserProgramDigest":"same",
            "claims":[claim("knows","Rho","city",true,"asserted")]},{"section":2,"parserProgramDigest":"same",
            "literalSha256":"prior","claims":[old,knew]}]});
        let prior=prior(&carried,&json!("same"),&mut b)?;
        let reversal=claim("knows","Mira","city",false,"asserted");
        let loss=claim("knows","Tovan","city",true,"asserted");
        let note=claim("knows","Rho","city",false,"asserted");
        let initial=diagnose(&prior,&json!({"literalSha256":"draft","claims":[reversal,loss,note]}),&mut b)?;
        assert_eq!(initial.len(),2); // older isolated state not inferred
        let decoys=json!({"claims":[reversal,loss,note,claim("learns","Tovan","city",false,"asserted"),
            claim("discovers","Mira","dream",false,"asserted"),claim("learns","Mira","city",false,"quoted")]});
        assert_eq!(compare(&prior,&initial,&decoys,&mut b)?.repaired,0);
        let removed=json!({"claims":[loss,claim("learns","Mira","city",false,"asserted")]});
        assert_eq!(compare(&prior,&initial,&removed,&mut b)?.unsupported_removal,1);
        let actual=json!({"claims":[reversal,loss,note,claim("discovers","Mira","city",false,"asserted"),
            claim("forgets","Tovan","city",false,"asserted")]});
        let repaired=compare(&prior,&initial,&actual,&mut b)?;
        assert_eq!((repaired.repaired,repaired.remaining,repaired.newly_unexplained,repaired.unsupported_removal),(2,0,0,0));
        Ok(())
    }
}
