//! Strict producer-side contradiction evidence from actual acquired atoms.
//! Opposing untimed claims may describe ordinary state change. Repeated
//! event names may be recollection or different occurrences. Neither is
//! scored as an error. This comparator only uses explicit typed time roles
//! and explicitly asserted one-time occurrence constraints in exact scope.
use super::*;
use std::collections::{BTreeMap,BTreeSet,VecDeque};

#[derive(Clone)]
struct Fact{claim:Value,anchor:Value}
#[derive(Default)]
struct Variants{positive:Option<Fact>,negative:Option<Fact>}
type Facts=BTreeMap<String,Variants>;
type Edge=(String,String,String);
#[derive(Default)]
struct TimeOrder{positive:BTreeMap<Edge,Value>,negative:BTreeSet<Edge>}
#[derive(Clone)]
pub(super) struct Conflict{current:Fact,required:Fact,kind:&'static str,extra:Value}
pub(super) type Conflicts=BTreeMap<String,Conflict>;
pub(super) struct Prior{facts:Facts,revision_anchor:Option<String>}
fn narrator(claim:&Value)->bool{
    claim["commitment"]=="asserted"&&claim["speaker"].is_null()&&
        claim["atom"]["scope"].as_str().is_some_and(|s|!s.is_empty())&&
        claim["atom"]["negative"].as_bool().is_some()
}
fn time(v:&Value)->bool{
    matches!(v["type"].as_str(),Some("time"|"instant"))&&
        (v["entity"].as_str().is_some_and(|s|!s.is_empty())||
         v.get("literal").is_some_and(|s|!s.is_null()&&!s.is_array()&&!s.is_object()))
}
fn event(v:&Value)->bool{v["type"]=="event"&&v["entity"].as_str().is_some_and(|s|!s.is_empty())}
fn exact_time(atom:&Value)->bool{
    // At least one actual typed time operand. A scope name, a section
    // number, an event's display label, and a word that looks like a date
    // are not temporal evidence.
    atom["arguments"].as_array().is_some_and(|a|a.iter().any(time))
}
fn uniqueness(atom:&Value)->bool{
    atom["predicate"]=="occurs-once"&&atom["arguments"].as_array().is_some_and(|a|a.len()==1&&event(&a[0]))
}
fn occurrence(atom:&Value)->Option<(&Value,&Value)>{
    if atom["predicate"]!="occurs-at"{return None}
    let args=atom["arguments"].as_array().filter(|a|a.len()==2&&event(&a[0])&&time(&a[1]))?;
    Some((&args[0],&args[1]))
}
fn neutral(claim:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut atom=claim["atom"].clone();atom["negative"]=json!(false);
    operative::digest_metered("writing-scoped-time-fact/1",&atom,&mut|n|b.charge(n,0))
}
fn anchor(source:&Value,claim:&Value)->Value{
    let mut anchor=json!({"section":source["section"],"sourceLiteralSha256":source["literalSha256"],
        "span":claim["span"],"spanSha256":claim["spanSha256"]});
    if let Some(text)=claim["literalAnchor"].as_str(){if claim["spanSha256"]==sha_text(text){anchor["exactSourceNarration"]=json!(text);}}
    anchor
}
fn gather<'a>(sources:impl IntoIterator<Item=&'a Value>,parser:Option<&Value>,b:&mut Budget<'_>)->Result<Facts>{
    let mut facts=Facts::new();let mut held=0u64;
    for source in sources{
        if parser.is_some_and(|p|source["parserProgramDigest"]!=*p){continue}
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;if !narrator(claim){continue}
            let atom=&claim["atom"];if !exact_time(atom)&&!uniqueness(atom){continue}
            let key=neutral(claim,b)?;
            let slot=facts.entry(key).or_default();
            let which=if atom["negative"]==true{&mut slot.negative}else{&mut slot.positive};
            if which.is_some(){continue}
            let source_anchor=anchor(source,claim);
            held=held.checked_add(crate::native_program::value_bytes(claim,b.limits.memory_bytes,0)?
                .saturating_add(crate::native_program::value_bytes(&source_anchor,b.limits.memory_bytes,0)?).saturating_add(384))
                .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: exact scoped time fact state")?;
            *which=Some(Fact{claim:claim.clone(),anchor:source_anchor});
        }
    }
    Ok(facts)
}
fn singleton(v:&Variants)->Option<&Fact>{match(&v.positive,&v.negative){(Some(p),None)=>Some(p),(None,Some(n))=>Some(n),_=>None}}
fn positive(v:&Variants)->Option<&Fact>{if v.negative.is_none(){v.positive.as_ref()}else{None}}
fn eligible(prior:&Prior,fact:&Fact)->bool{
    prior.revision_anchor.as_ref().is_none_or(|sha|fact.anchor["sourceLiteralSha256"]==*sha)
}
pub(super) fn prior(carriage:&Value,parser:&Value,revision_anchor:Option<String>,b:&mut Budget<'_>)->Result<Prior>{
    let sources=carriage["sources"].as_array().into_iter().flatten()
        .chain(carriage["characterStateSources"].as_array().into_iter().flatten());
    Ok(Prior{facts:gather(sources,Some(parser),b)?,revision_anchor})
}
fn time_edge(fact:&Fact,b:&mut Budget<'_>)->Result<Option<(Edge,bool)>>{
    let atom=&fact.claim["atom"];
    let Some(args)=atom["arguments"].as_array().filter(|a|a.len()==2&&a.iter().all(time))else{return Ok(None)};
    let reverse=match atom["predicate"].as_str(){Some("before")=>false,Some("after")=>true,_=>return Ok(None)};
    let a=operative::digest_metered("writing-exact-time-role/1",&args[0],&mut|n|b.charge(n,0))?;
    let z=operative::digest_metered("writing-exact-time-role/1",&args[1],&mut|n|b.charge(n,0))?;
    if a==z{return Ok(None)}
    let scope=atom["scope"].as_str().unwrap_or("").to_owned();
    Ok(Some((if reverse{(scope,z,a)}else{(scope,a,z)},atom["negative"]==true)))
}
fn order(prior:&Facts,current:&Facts,b:&mut Budget<'_>)->Result<TimeOrder>{
    let mut out=TimeOrder::default();let mut held=0u64;
    for values in prior.values().chain(current.values()){
        for fact in [values.positive.as_ref(),values.negative.as_ref()].into_iter().flatten(){
            b.branch()?;let Some((edge,negative))=time_edge(fact,b)?else{continue};
            held=held.checked_add(crate::native_program::value_bytes(&fact.anchor,b.limits.memory_bytes,0)?.saturating_add(512))
                .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: explicit time-order witnesses")?;
            if negative{out.negative.insert(edge);}else{out.positive.entry(edge).or_insert_with(||fact.anchor.clone());}
        }
    }
    let negative=&out.negative;out.positive.retain(|e,_|!negative.contains(e));Ok(out)
}
fn path(order:&TimeOrder,scope:&str,from:&str,to:&str,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    if from==to{return Ok(None)}
    let mut queue=VecDeque::from([from.to_owned()]);
    let mut prev=BTreeMap::<String,Option<(String,Value)>>::from([(from.to_owned(),None)]);
    let mut held=0u64;
    while let Some(at)=queue.pop_front(){
        b.branch()?;
        if at==to{
            let mut cursor=at;let mut links=Vec::new();
            while let Some((parent,anchor))=&prev[&cursor]{
                links.push(anchor.clone());cursor=parent.clone();
            }
            links.reverse();return Ok(Some(links))
        }
        // Scope and exact typed time identity, not display-time strings.
        for((s,a,z),anchor)in &order.positive{
            b.charge(1,0)?;if s!=scope||a!=&at||prev.contains_key(z){continue}
            held=held.checked_add(crate::native_program::value_bytes(anchor,b.limits.memory_bytes,0)?.saturating_add(384))
                .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: exact distinct-time path")?;
            prev.insert(z.clone(),Some((at.clone(),anchor.clone())));queue.push_back(z.clone());
        }
    }
    Ok(None)
}
fn distinct(order:&TimeOrder,scope:&str,a:&Value,z:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=operative::digest_metered("writing-exact-time-role/1",a,&mut|n|b.charge(n,0))?;
    let z=operative::digest_metered("writing-exact-time-role/1",z,&mut|n|b.charge(n,0))?;
    if a==z{return Ok(None)}
    let forward=path(order,scope,&a,&z,b)?;let reverse=path(order,scope,&z,&a,b)?;
    match(forward,reverse){(Some(v),None)|(None,Some(v))=>Ok(Some(json!(v))),_=>Ok(None)}
}
fn occurrence_in<'a>(facts:&'a Facts,scope:&Value,entity:&Value)->Vec<&'a Fact>{
    facts.values().filter_map(positive).filter(|fact|{
        let atom=&fact.claim["atom"];atom["scope"]==*scope&&occurrence(atom).is_some_and(|(e,_)|e==entity)
    }).collect()
}
fn unique_in(facts:&Facts,scope:&Value,entity:&Value)->Option<Fact>{
    facts.values().filter_map(positive).find(|fact|{
        let atom=&fact.claim["atom"];atom["scope"]==*scope&&uniqueness(atom)&&atom["arguments"][0]==*entity
    }).cloned()
}
fn explicitly_disputed_uniqueness(facts:&Facts,scope:&Value,entity:&Value)->bool{
    facts.values().filter_map(|v|v.negative.as_ref()).any(|fact|{
        let atom=&fact.claim["atom"];atom["scope"]==*scope&&uniqueness(atom)&&atom["arguments"][0]==*entity
    })
}
fn conflicts(prior:&Prior,current:&Facts,b:&mut Budget<'_>)->Result<Conflicts>{
    let mut result=Conflicts::new();let mut held=0u64;let time_order=order(&prior.facts,current,b)?;
    for(key,variants)in current{
        b.branch()?;let Some(now)=singleton(variants)else{continue};
        let atom=&now.claim["atom"];
        // An explicitly timestamped assertion and its exact negation are
        // opposing observations of the same scoped proposition. An untimed
        // polarity change may simply be an ordinary plot development.
        let opposing=if exact_time(atom){prior.facts.get(key).and_then(singleton).filter(|old|
            old.claim["atom"]["negative"]!=atom["negative"]&&eligible(prior,old))
            .map(|old|((*old).clone(),"opposing-explicit-same-time-atom",Value::Null))}else{None};
        let conflict=if opposing.is_some(){opposing}else if atom["negative"]==false{
            if let Some((entity,when))=occurrence(atom){
                let scope=&atom["scope"];
                if explicitly_disputed_uniqueness(current,scope,entity){None}else if let Some(once)=unique_in(&prior.facts,scope,entity){
                    let earlier=occurrence_in(&prior.facts,scope,entity);
                    // Previously ambiguous or already multiply occurred
                    // events cannot supply a one-time event contradiction.
                    if earlier.len()!=1{None}else{
                        let past=earlier[0];let (_,old_when)=occurrence(&past.claim["atom"]).unwrap();
                        let source_eligible=eligible(prior,past)||eligible(prior,&once);
                        if !source_eligible{None}else{
                            distinct(&time_order,scope.as_str().unwrap_or(""),old_when,when,b)?
                                .map(|path|((*past).clone(),"explicit-one-time-event-at-distinct-time",
                                    json!({"oneTimeEvent":once.claim["atom"],"oneTimeSource":once.anchor,"actualExclusiveTimeOrderPath":path})))
                        }
                    }
                }else{None}
            }else{None}
        }else{None};
        if let Some((required,kind,extra))=conflict{
            held=held.checked_add(crate::native_program::value_bytes(&required.claim,b.limits.memory_bytes,0)?
                .saturating_add(crate::native_program::value_bytes(&required.anchor,b.limits.memory_bytes,0)?)
                .saturating_add(crate::native_program::value_bytes(&now.claim,b.limits.memory_bytes,0)?)
                .saturating_add(crate::native_program::value_bytes(&extra,b.limits.memory_bytes,0)?).saturating_add(512))
                .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: actual scoped contradiction evidence")?;
            result.insert(super::claim_key(&now.claim,b)?,Conflict{current:now.clone(),required,kind,extra});
        }
    }
    Ok(result)
}
pub(super) fn diagnose(prior:&Prior,observation:&Value,b:&mut Budget<'_>)->Result<Conflicts>{
    conflicts(prior,&gather([observation],None,b)?,b)
}
pub(super) fn feedback(conflicts:&Conflicts)->Value{
    json!(conflicts.values().map(|c|json!({"kind":c.kind,"priorExactAtom":c.required.claim["atom"],
        "priorSource":c.required.anchor,"currentExactAtom":c.current.claim["atom"],"currentSource":c.current.anchor,
        "explicitOccurrenceEvidence":c.extra,"intentionalScopeOrPerspectiveChangePossible":true,
        "unknownStateOrRepeatedEventLabelIsNotContradiction":true})).collect::<Vec<_>>())
}
pub(super) struct Comparison{pub remaining:usize,pub repaired:usize,pub newly_opposing:usize,pub unsupported_removal:usize}
pub(super) fn compare(prior:&Prior,initial:&Conflicts,candidate:&Value,b:&mut Budget<'_>)->Result<Comparison>{
    let actual=gather([candidate],None,b)?;let next=conflicts(prior,&actual,b)?;
    let mut result=Comparison{remaining:next.len(),repaired:0,newly_opposing:next.keys()
        .filter(|key|!initial.contains_key(*key)).count(),unsupported_removal:0};
    for(key,conflict)in initial{
        b.branch()?;if next.contains_key(key){continue}
        let required=neutral(&conflict.required.claim,b)?;
        let current=neutral(&conflict.current.claim,b)?;
        // Actual replacement must explicitly assert the supported opposite
        // (or earlier single occurrence). Dropping an observation, making
        // it ambiguous, quoting it, or negating the unique event premise is
        // not an independently measured repair.
        let admitted=actual.get(&required).and_then(singleton).is_some_and(|fact|
            fact.claim["atom"]==conflict.required.claim["atom"]);
        let removed=!actual.get(&current).is_some_and(|variants|{
            [variants.positive.as_ref(),variants.negative.as_ref()].into_iter().flatten()
                .any(|fact|fact.claim["atom"]==conflict.current.claim["atom"])
        });
        let keeps_unique=if conflict.kind=="explicit-one-time-event-at-distinct-time"{
            let atom=&conflict.required.claim["atom"];let (event,when)=occurrence(atom).unwrap();
            !explicitly_disputed_uniqueness(&actual,&atom["scope"],event)&&
                occurrence_in(&actual,&atom["scope"],event).iter().all(|fact|
                    occurrence(&fact.claim["atom"]).is_some_and(|(_,time)|time==when))
        }else{true};
        if admitted&&removed&&keeps_unique{result.repaired+=1;}else{result.unsupported_removal+=1}
    }
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    fn term(kind:&str,entity:&str)->Value{json!({"type":kind,"entity":entity})}
    fn claim(predicate:&str,args:Vec<Value>,negative:bool,scope:&str)->Value{
        json!({"atom":{"predicate":predicate,"scope":scope,"negative":negative,"arguments":args},
            "commitment":"asserted","speaker":null,"span":[0,3],"spanSha256":"a".repeat(64)})
    }
    #[test]fn exact_time_polarity_and_explicit_one_time_event_repair_without_guessing_persistence()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let actor=term("character","Ada");let item=term("object","compass");
        let morning=term("time","morning");let noon=term("time","noon");let event=term("event","signal-actual-occurrence");
        let possess=claim("possesses",vec![actor.clone(),item.clone(),morning.clone()],false,"harbor");
        let opposite=claim("possesses",vec![actor.clone(),item.clone(),morning.clone()],true,"harbor");
        let once=claim("occurs-once",vec![event.clone()],false,"harbor");
        let old=claim("occurs-at",vec![event.clone(),morning.clone()],false,"harbor");
        let repeat=claim("occurs-at",vec![event.clone(),noon.clone()],false,"harbor");
        let untimed=claim("possesses",vec![actor,item],true,"harbor");
        let order_claim=claim("before",vec![morning,noon],false,"harbor");
        let parser=json!("b".repeat(64));let original=json!({"section":2,"parserProgramDigest":parser,"literalSha256":"source",
            "claims":[possess,once,old,order_claim]});
        let carried=json!({"sources":[],"characterStateSources":[original]});
        let history=prior(&carried,&parser,None,&mut b)?;
        let current=json!({"claims":[opposite,repeat,untimed]});
        let found=diagnose(&history,&current,&mut b)?;assert_eq!(found.len(),2);
        let actual=json!({"claims":[possess,old,untimed]});
        let repaired=compare(&history,&found,&actual,&mut b)?;assert_eq!(repaired.repaired,2);assert_eq!(repaired.remaining,0);
        let removed=json!({"claims":[untimed]});
        assert_eq!(compare(&history,&found,&removed,&mut b)?.unsupported_removal,2);
        let mut no_order=carried.clone();no_order["characterStateSources"][0]["claims"].as_array_mut().unwrap().pop();
        assert_eq!(diagnose(&prior(&no_order,&parser,None,&mut b)?,&current,&mut b)?.len(),1);
        assert!(diagnose(&prior(&carried,&parser,Some("different-revised-source".into()),&mut b)?,&current,&mut b)?.is_empty());
        Ok(())
    }
}
