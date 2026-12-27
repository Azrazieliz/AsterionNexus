//! Select a real completed learned continuation when it explicitly repairs
//! an opposing event order relative to the manuscript's retained evidence.
//! No new inference, generic writing score or forced story outcome. A
//! non-linear presentation or attributed speech does not establish chronology.
use super::*;
use std::collections::{BTreeMap,BTreeSet};
type Ordering=(String,String,String);
type Graph=BTreeMap<String,BTreeMap<String,BTreeSet<String>>>;
fn edge(claim:&Value)->Option<Ordering>{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){return None}
    let atom=&claim["atom"];if atom["negative"]!=false{return None}
    let scope=atom["scope"].as_str().filter(|s|!s.is_empty())?;
    let args=atom["arguments"].as_array().filter(|a|a.len()==2)?;
    if args.iter().any(|v|v["type"]!="event"){return None}
    let a=args[0]["entity"].as_str().filter(|s|!s.is_empty())?;
    let z=args[1]["entity"].as_str().filter(|s|!s.is_empty())?;
    if a==z{return None}
    match atom["predicate"].as_str(){
        Some("before")=>Some((scope.into(),a.into(),z.into())),
        Some("after")=>Some((scope.into(),z.into(),a.into())),
        _=>None,
    }
}
fn graph(carriage:&Value,parser:&Value,b:&mut Budget<'_>)->Result<Graph>{
    let mut graph=Graph::new();let mut retained=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        if source["parserProgramDigest"]!=*parser{continue}
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;let Some((scope,a,z))=edge(claim)else{continue};
            retained=retained.checked_add((scope.len()+a.len()+z.len())as u64+256).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained prior temporal graph")?;
            graph.entry(scope).or_default().entry(a).or_default().insert(z);
        }
    }Ok(graph)
}
fn path(graph:&Graph,scope:&str,a:&str,z:&str,b:&mut Budget<'_>)->Result<Option<Vec<String>>>{
    let Some(edges)=graph.get(scope)else{return Ok(None)};
    let mut predecessor=BTreeMap::<&str,Option<&str>>::from([(a,None)]);let mut queue=std::collections::VecDeque::from([a]);
    while let Some(at)=queue.pop_front(){
        b.charge(1,0)?;
        if at==z{
            let mut prior=Some(at);let mut result=Vec::new();
            while let Some(p)=prior{result.push(p.to_owned());prior=predecessor[p];}
            result.reverse();return Ok(Some(result))
        }
        for other in edges.get(at).into_iter().flatten(){
            b.charge(1,0)?;if !predecessor.contains_key(other.as_str()){predecessor.insert(other,Some(at));queue.push_back(other);}
        }
    }Ok(None)
}
fn comparable(claim:&Value)->Value{json!({"atom":claim["atom"],"commitment":claim["commitment"],"speaker":claim["speaker"]})}
struct Reading{edges:BTreeSet<Ordering>,claims:BTreeMap<String,Value>,conflicts:BTreeMap<Ordering,Vec<String>>}
fn reading(obs:&Value,prior:&Graph,b:&mut Budget<'_>)->Result<Reading>{
    let mut retained=0u64;let mut result=Reading{edges:BTreeSet::new(),claims:BTreeMap::new(),conflicts:BTreeMap::new()};
    for claim in obs["claims"].as_array().into_iter().flatten(){
        b.branch()?;
        let record=comparable(claim);
        let key=operative::digest_metered("writing-temporal-frontier-claim/1",&record,&mut|n|b.charge(n,0))?;
        retained=retained.checked_add(crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?.saturating_add(256)).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained temporal frontier reading")?;
        result.claims.insert(key,record);
        if let Some((scope,a,z))=edge(claim){
            let e=(scope,a,z);if !result.edges.insert(e.clone()){continue}
            // Existing cyclic/ambiguous prior scopes do not qualify. A
            // reverse transitive path is needed, not just a lexical mismatch.
            if let Some(path)=path(prior,&e.0,&e.2,&e.1,b)?{
                if self::path(prior,&e.0,&e.1,&e.2,b)?.is_none(){result.conflicts.insert(e,path);}
            }
        }
    }Ok(result)
}
fn repair(first:&Reading,next:&Reading,b:&mut Budget<'_>)->Result<bool>{
    if first.conflicts.is_empty()||!next.conflicts.is_empty(){return Ok(false)}
    // Keep every unaffected acquired narrative fact. Merely deleting an
    // event relation is not a repair; explicitly assert its supported reverse.
    for record in first.claims.values(){
        b.branch()?;
        if let Some(e)=edge(record){
            if first.conflicts.contains_key(&e){continue}
            if next.edges.contains(&e){continue}
        }
        let key=operative::digest_metered("writing-temporal-frontier-claim/1",record,&mut|n|b.charge(n,0))?;
        if next.claims.get(&key)!=Some(record){return Ok(false)}
    }
    for (scope,a,z) in first.conflicts.keys(){
        b.branch()?;
        if !next.edges.contains(&(scope.clone(),z.clone(),a.clone())){return Ok(false)}
    }
    Ok(true)
}
pub(super) fn choose(result:&Value,carriage:Option<&Value>,b:&mut Budget<'_>)->Result<(usize,Value)>{
    let unchanged=||json!({"schema":"asterion.writing-temporal-frontier/1","state":"not-applicable","selectedOrdinal":0,
        "qualityAccepted":false,"canonicalWrite":false});
    let Some(carriage)=carriage else{return Ok((0,unchanged()))};
    let Some(rows)=result["values"].as_array().filter(|r|r.len()>1&&result["complete"]==true)else{return Ok((0,unchanged()))};
    let literal=text(&rows[0]["value"],"text")?;
    let Some(initial)=compact_narrative_observation(literal,&rows[0]["semanticReadback"],b)?else{return Ok((0,unchanged()))};
    let parser=&initial["parserProgramDigest"];let prior=graph(carriage,parser,b)?;
    let first=reading(&initial,&prior,b)?;
    if first.conflicts.is_empty(){return Ok((0,unchanged()))}
    let observations=first.conflicts.iter().map(|((scope,a,z),path)|json!({"scope":scope,"proposedBefore":[a,z],"retainedReversePath":path})).collect::<Vec<_>>();
    let mut checked=Vec::new();let mut selected=0;
    for(i,row)in rows.iter().enumerate().skip(1){
        b.branch()?;let literal=text(&row["value"],"text")?;
        let mut improved=false;
        if let Some(obs)=compact_narrative_observation(literal,&row["semanticReadback"],b)?{
            if obs["parserProgramDigest"]==*parser{improved=repair(&first,&reading(&obs,&prior,b)?,b)?;}
        }
        checked.push(json!({"ordinal":i,"literalSha256":sha_text(literal),"strictExplicitTemporalRepair":improved}));
        if improved{selected=i;break}
    }
    Ok((selected,json!({"schema":"asterion.writing-temporal-frontier/1","state":if selected>0{"existing-complete-alternative-repairs-temporal-order"}else{"original-native-alternative-retained"},
        "selectedOrdinal":selected,"initialLiteralSha256":sha_text(literal),"parserProgramDigest":parser,"actualPriorCarriageDigest":operative::digest_metered(
            "writing-temporal-frontier-prior/1",carriage,&mut|n|b.charge(n,0))?,
        "opposingAcquiredOrders":observations,"examined":checked,"otherObservedNarrativeClaimsPreserved":selected>0,
        "narrativePresentationOrderIsNotEventOrder":true,"canonicalContradictionEstablished":false,"qualityAccepted":false,"canonicalWrite":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_transitive_prior_event_order_requires_explicit_repair_and_preserves_plot()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let claim=|predicate:&str,a:&str,z:&str,scope:&str|json!({"atom":{"predicate":predicate,"arguments":[{"type":"event","entity":a},{"type":"event","entity":z}],"scope":scope,"negative":false},"commitment":"asserted","speaker":null});
        let prior=json!({"sources":[{"parserProgramDigest":"same","claims":[claim("before","arrival","meeting","city"),claim("before","meeting","farewell","city")]}]});
        let graph=graph(&prior,&json!("same"),&mut b)?;
        let other=claim("causes","meeting","decision","city");
        let first=reading(&json!({"claims":[claim("before","farewell","arrival","city"),other]}),&graph,&mut b)?;
        let good=reading(&json!({"claims":[claim("after","farewell","arrival","city"),other]}),&graph,&mut b)?;
        assert!(repair(&first,&good,&mut b)?);
        let dropped=reading(&json!({"claims":[other]}),&graph,&mut b)?;
        assert!(!repair(&first,&dropped,&mut b)?);
        let lost=reading(&json!({"claims":[claim("after","farewell","arrival","city")]}),&graph,&mut b)?;
        assert!(!repair(&first,&lost,&mut b)?);
        let other_scope=reading(&json!({"claims":[claim("before","farewell","arrival","dream")]}),&graph,&mut b)?;
        assert!(other_scope.conflicts.is_empty());Ok(())
    }
}
