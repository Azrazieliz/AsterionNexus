//! Acquired manuscript-local information access. Keep character-specific
//! knowledge, communication, and attributed speech separate from narrator
//! assertions. An observation of telling is not an observation of knowing.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

fn actor(v:&Value)->Option<&str>{
    matches!(v["type"].as_str(),Some("character"|"person"|"agent"|"speaker"|"recipient"))
        .then(||v["entity"].as_str()).flatten().filter(|s|!s.is_empty())
}
fn matter(v:&Value)->bool{
    v["type"].as_str().is_some_and(|s|!s.is_empty())&&
        (v["entity"].as_str().is_some_and(|s|!s.is_empty())||
        v["claim"].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_hexdigit()))||
        v.get("literal").is_some_and(|v|!v.is_array()&&!v.is_object()))
}
#[derive(Clone)]
struct Variant{row:Value,first:Value,last:Value}
struct Thread{matter:Value,parser:Value,variants:BTreeMap<String,Variant>}
struct Group{key:String,compacted:Value,anchors:Value,active:bool,latest:u64}
fn groups(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Group>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["canonicalWrite"]!=false||carriage["independentAcceptance"]!=false{return Ok(vec![])}
    let mut threads=BTreeMap::<String,Thread>::new();let mut latest=0u64;let mut active=BTreeSet::<(String,String,String)>::new();
    let mut memory=0u64;let mut active_memory=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let (Some(section),Some(parser))=(source["section"].as_u64(),source["parserProgramDigest"].as_str())else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            let modality=&claim["commitment"];let speaker=&claim["speaker"];
            if !(modality=="asserted"&&speaker.is_null()||modality=="quoted"&&speaker.as_str().is_some_and(|s|!s.is_empty())||
                modality=="hypothetical"&&speaker.is_null()){continue}
            let atom=&claim["atom"];
            let (Some(scope),Some(predicate),Some(negative),Some(args))=(atom["scope"].as_str(),atom["predicate"].as_str(),atom["negative"].as_bool(),atom["arguments"].as_array())else{continue};
            if scope.is_empty()||predicate.is_empty(){continue}
            if section>=latest{
                if section>latest{active.clear();latest=section;active_memory=0;}
                for who in args.iter().filter_map(actor).chain(speaker.as_str()){
                    let key=(parser.to_owned(),scope.to_owned(),who.to_owned());
                    if active.insert(key){active_memory=active_memory.checked_add((parser.len()+scope.len()+who.len())as u64+128).ok_or("E_LIMIT: actual active narrative speakers")?;}
                }
                if memory.saturating_add(active_memory)>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: actual active narrative speakers".into())}
            }
            let access=if matches!(predicate,"knows"|"learns"|"believes"|"hears"|"witnesses"|"suspects"|"remembers"|"forgets"|"discovers")&&args.len()==2&&matter(&args[1]){
                actor(&args[0]).map(|who|(json!({"typedMatter":args[1]}),json!(who),Value::Null,predicate))
            }else if matches!(predicate,"tells"|"reveals"|"informs"|"withholds"|"conceals"|"asks"|"warns"|"promises")&&args.len()==3&&matter(&args[2]){
                actor(&args[0]).zip(actor(&args[1])).filter(|(a,z)|a!=z)
                    .map(|(who,recipient)|(json!({"typedMatter":args[2]}),json!(who),json!(recipient),predicate))
            }else{None};
            // A quoted proposition is evidence of that attributed utterance,
            // whether or not an opposing narrator or another speaker exists.
            let (topic,who,recipient,relation)=if let Some(access)=access{access}
                else if modality=="quoted"&&!args.is_empty()&&args.iter().all(matter){
                    (json!({"quotedProposition":{"predicate":predicate,"arguments":args}}),speaker.clone(),Value::Null,"attributed-assertion")
                }else{continue};
            let group=operative::digest_metered("writing-acquired-information-matter/1",&json!({"parser":parser,"matter":topic}),&mut|n|b.charge(n,0))?;
            let row=json!({"scope":scope,"character":who,"recipient":recipient,"relation":relation,
                "negative":negative,"commitment":modality,"speaker":speaker});
            let key=operative::digest_metered("writing-acquired-information-access/1",&row,&mut|n|b.charge(n,0))?;
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
            if !threads.contains_key(&group){
                memory=memory.checked_add(crate::native_program::value_bytes(&topic,b.limits.memory_bytes,0)?+384).ok_or("E_LIMIT: information matter")?;
            }
            let thread=threads.entry(group).or_insert_with(||Thread{matter:topic.clone(),parser:json!(parser),variants:BTreeMap::new()});
            if thread.matter!=topic||thread.parser!=parser{return Err("E_INTEGRITY: acquired information matter changed".into())}
            if let Some(old)=thread.variants.get_mut(&key){if old.row!=row{return Err("E_INTEGRITY: acquired information variant changed".into())}old.last=anchor}
            else{
                memory=memory.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?+1024).ok_or("E_LIMIT: information access")?;
                thread.variants.insert(key,Variant{row,first:anchor.clone(),last:anchor});
            }
            if memory.saturating_add(active_memory)>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: actual narrative information graph".into())}
        }
    }
    let active_labels=active.iter().map(|(parser,_,actor)|(parser.clone(),actor.clone())).collect::<BTreeSet<_>>();
    let mut result=Vec::new();
    for(thread_key,thread)in threads{
        // Keep all observed access/utterance variants within each exact
        // source scope. Cross-scope same-name associations remain retrieval
        // hypotheses; a different chapter or scene is never merged as fact.
        let parser=thread.parser.as_str().unwrap_or("");
        let mut scopes=BTreeMap::<String,Vec<Variant>>::new();
        for(_,v)in thread.variants{let scope=v.row["scope"].as_str().ok_or("E_INTEGRITY: information scope")?.to_owned();scopes.entry(scope).or_default().push(v);}
        for(scope,variants)in scopes{
            b.charge(variants.len()as u64+1,0)?;
            let participants=variants.iter().flat_map(|v|["character","recipient","speaker"].into_iter().filter_map(|k|v.row[k].as_str())).collect::<BTreeSet<_>>();
            let related=participants.iter().any(|who|active_labels.contains(&(parser.to_owned(),(*who).to_owned())));
            let same=participants.iter().any(|who|active.contains(&(parser.to_owned(),scope.clone(),(*who).to_owned())));
            let last=variants.iter().filter_map(|v|v.last["section"].as_u64()).max().unwrap_or(0);
            let compact=variants.iter().map(|v|json!({"character":v.row["character"],"recipient":v.row["recipient"],"relation":v.row["relation"],
                "negative":v.row["negative"],"commitment":v.row["commitment"],"speaker":v.row["speaker"],"firstSection":v.first["section"],"lastSection":v.last["section"]})).collect::<Vec<_>>();
            let anchors=variants.iter().map(|v|json!({"observed":v.row,"firstAnchor":v.first,"lastAnchor":v.last})).collect::<Vec<_>>();
            let key=operative::digest_metered("writing-acquired-access-scope/1",&json!({"thread":thread_key,"scope":scope,"anchors":anchors}),&mut|n|b.charge(n,0))?;
            let item=json!({"scope":scope,"matter":thread.matter,"observedAccessAndSpeech":compact,
                "activeScopeParticipant":same,"relatedLabelInAnotherScope":related&&!same,
                "communicationDoesNotEstablishRecipientKnowledge":true,"sameEntityAcrossScopesEstablished":false});
            let extent=crate::native_program::value_bytes(&item,b.limits.memory_bytes,0)?;
            memory=memory.checked_add(extent.checked_add(crate::native_program::value_bytes(&json!(anchors),b.limits.memory_bytes,0)?).ok_or("E_LIMIT: information graph context")?).ok_or("E_LIMIT: information graph context")?;
            if memory>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: source-scoped information graph".into())}
            result.push(Group{key,compacted:item,anchors:json!(anchors),active:same||related,latest:last});
        }
    }
    result.sort_by(|a,z|z.active.cmp(&a.active).then(z.compacted["activeScopeParticipant"].as_bool().cmp(&a.compacted["activeScopeParticipant"].as_bool()))
        .then(z.latest.cmp(&a.latest)).then(a.key.cmp(&z.key)));
    Ok(result)
}
pub(super) fn condition(mut capture:String,carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let mut used=Vec::new();let mut omitted=Vec::new();let mut anchor_count=0usize;
    for group in groups(carriage,b)?{
        b.branch()?;
        // Keep a whole source-scoped speaker/matter group together. Don't
        // silently select one speaker's positive account and omit another.
        let wire=serde_json::to_string(&group.compacted)?;
        let header=if used.is_empty(){"\nPrior manuscript information access and attributed speech. Characters may know different things; telling, hearing, belief and narrator truth are distinct. Continue from the owner's intent without assuming any unobserved transfer:\n"}else{"\n"};
        if capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
            let candidate=format!("{capture}{header}{wire}");
            if fits(&candidate,b)?{
                capture=candidate;anchor_count+=group.anchors.as_array().map_or(0,Vec::len);used.push(group.key);continue
            }
        }
        omitted.push(group.key);
    }
    Ok((capture,json!({"schema":"asterion.writing-information-access-context/1","conditionedScopedGroups":used,"capacityPendingGroups":omitted,
        "sourceVariantCount":anchor_count,"sourceMeaningIndependentlyAccepted":false,"canonicalWrite":false,"outputVetoed":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn communication_and_attributed_speech_retain_distinct_character_access()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(Default::default(),&stop);
        let actor=|s:&str|json!({"entity":s,"type":"character"});
        let topic=json!({"entity":"hidden gate","type":"event"});
        let claim=|predicate:&str,args:Value,scope:&str,negative:bool,commitment:&str,speaker:Value|
            json!({"atom":{"predicate":predicate,"arguments":args,"scope":scope,"negative":negative},
                "commitment":commitment,"speaker":speaker,"span":[1,7],"spanSha256":"literal-span"});
        let source=|section:u64,claims:Vec<Value>|json!({"section":section,"literalSha256":format!("source-{section}"),"parserProgramDigest":"same","claims":claims});
        let carriage=json!({"schema":"asterion.writing-narrative-carriage/1","canonicalWrite":false,"independentAcceptance":false,"sources":[
            source(1,vec![claim("knows",json!([actor("Mira"),topic]),"night",false,"asserted",Value::Null)]),
            source(2,vec![claim("tells",json!([actor("Mira"),actor("Ivo"),topic]),"night",false,"asserted",Value::Null),
                claim("knows",json!([actor("Ivo"),topic]),"night",true,"asserted",Value::Null)]),
            source(3,vec![claim("knows",json!([actor("Ivo"),topic]),"later",false,"quoted",json!("Mira")),
                claim("opened",json!([topic]),"later",false,"quoted",json!("Ivo"))])]});
        let rows=groups(&carriage,&mut b)?;
        let old=rows.iter().find(|r|r.compacted["scope"]=="night").unwrap();
        assert_eq!(old.compacted["relatedLabelInAnotherScope"],true);
        let observed=old.compacted["observedAccessAndSpeech"].as_array().unwrap();
        assert_eq!(observed.len(),3);
        assert!(!observed.iter().any(|r|r["character"]=="Ivo"&&r["relation"]=="knows"&&r["negative"]==false));
        assert!(observed.iter().any(|r|r["relation"]=="tells"&&r["recipient"]=="Ivo"));
        assert!(rows.iter().any(|r|r.compacted["scope"]=="later"&&r.compacted["matter"].get("quotedProposition").is_some()));
        let (actual,receipt)=condition("Owner scene".into(),&carriage,&mut b,|_,_|Ok(true))?;
        assert!(actual.starts_with("Owner scene"));assert!(actual.contains("communicationDoesNotEstablishRecipientKnowledge"));
        assert_eq!(receipt["conditionedScopedGroups"].as_array().unwrap().len(),3);
        let (preserved,pending)=condition("Owner scene".into(),&carriage,&mut b,|_,_|Ok(false))?;
        assert_eq!(preserved,"Owner scene");assert_eq!(pending["capacityPendingGroups"].as_array().unwrap().len(),3);
        Ok(())
    }
}
