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

// General relational closure is independent of the predicates selected by
// the acquired parser. A proposition reference is opaque unless its actual
// target has been observed under the exact parser and scope. We can prefer
// a finished native alternative that explicitly realizes additional exact
// referenced propositions, without deleting/changing any original claims.
// No unknown reference on its own is a contradiction or an output veto.
type Address=(String,String);
struct ReferenceReading{
    claims:BTreeMap<String,Value>,
    atoms:BTreeMap<Address,Value>,
    references:BTreeSet<Address>,
}
fn reference_reading<'a>(sources:impl IntoIterator<Item=&'a Value>,parser:&Value,b:&mut Budget<'_>)->Result<ReferenceReading>{
    let mut out=ReferenceReading{claims:BTreeMap::new(),atoms:BTreeMap::new(),references:BTreeSet::new()};
    let mut held=0u64;
    for source in sources{
        if source["parserProgramDigest"]!=*parser{continue}
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            let atom=&claim["atom"];
            let Some(scope)=atom["scope"].as_str().filter(|s|!s.is_empty())else{continue};
            let record=comparable(claim);
            let digest=operative::digest_metered("writing-open-reference-claim/1",&record,&mut|n|b.charge(n,0))?;
            if !out.claims.contains_key(&digest){
                held=held.checked_add(crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?.saturating_mul(2).saturating_add(384))
                    .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: exact manuscript reference reading")?;
                out.claims.insert(digest,record);
            }
            // Only mutually agreed asserted narrator atoms can furnish
            // this independent local closure. A quoted or hypothetical
            // target is not interchangeable with an asserted proposition.
            if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){continue}
            let digest=operative::digest_metered("semantic-ground-atom/1",atom,&mut|n|b.charge(n,0))?;
            out.atoms.insert((scope.to_owned(),digest),atom.clone());
            for term in atom["arguments"].as_array().into_iter().flatten(){
                b.branch()?;
                if let Some(target)=term["claim"].as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit())){
                    if out.references.insert((scope.to_owned(),target.to_owned())){
                        held=held.checked_add(scope.len()as u64+256).filter(|n|*n<=b.limits.memory_bytes/3)
                            .ok_or("E_RESOURCE_EXHAUSTED: exact manuscript reference addresses")?;
                    }
                }
            }
        }
    }
    Ok(out)
}
fn missing_references(prior:&ReferenceReading,current:&ReferenceReading)->BTreeSet<Address>{
    current.references.iter().filter(|key|!prior.atoms.contains_key(*key)&&!current.atoms.contains_key(*key)).cloned().collect()
}
fn reference_gain(prior:&ReferenceReading,baseline:&ReferenceReading,next:&ReferenceReading,b:&mut Budget<'_>)->Result<Option<Vec<Address>>>{
    if baseline.claims.iter().any(|(key,value)|next.claims.get(key)!=Some(value)){return Ok(None)}
    let before=missing_references(prior,baseline);let after=missing_references(prior,next);
    if before.is_empty()||!after.is_subset(&before){return Ok(None)}
    let eliminated=before.difference(&after).cloned().collect::<Vec<_>>();
    if eliminated.is_empty()||!eliminated.iter().all(|key|next.atoms.contains_key(key)){return Ok(None)}
    // A reference-closed alternative must not add an opposite polarity
    // under the exact same scope/predicate/argument tuple. Do not remove
    // or resolve an already deliberate conflict in the incumbent reading.
    for(key,atom)in &next.atoms{
        b.branch()?;if baseline.atoms.contains_key(key){continue}
        let mut opposite=atom.clone();opposite["negative"]=json!(atom["negative"]==false);
        let pin=operative::digest_metered("semantic-ground-atom/1",&opposite,&mut|n|b.charge(n,0))?;
        let contrary=(key.0.clone(),pin);
        if prior.atoms.contains_key(&contrary)||next.atoms.contains_key(&contrary){return Ok(None)}
    }
    Ok(Some(eliminated))
}
/// Versioned actual existing frontier selection. Continue respecting the
/// earlier temporal repair first, then compare scoped open references
/// only when no measured causal/temporal/access discrepancy already needs
/// separate treatment. This is measured structural closure, not literary
/// quality or a claim that the acquired parser understands all references.
pub(super) fn choose_relational(result:&Value,carriage:Option<&Value>,b:&mut Budget<'_>)->Result<(usize,Value)>{
    let (selected,prior_receipt)=choose(result,carriage,b)?;
    let mut receipt=json!({"schema":"asterion.writing-temporal-frontier/2","selectedOrdinal":selected,
        "temporalSelection":prior_receipt,"state":"retained-temporal-decision","qualityAccepted":false,"canonicalWrite":false});
    if selected>0{return Ok((selected,receipt))}
    let Some(carriage)=carriage else{return Ok((0,receipt))};
    let Some(rows)=result["values"].as_array().filter(|r|r.len()>1&&result["complete"]==true)else{return Ok((0,receipt))};
    let literal=text(&rows[0]["value"],"text")?;
    let Some(first)=compact_narrative_observation(literal,&rows[0]["semanticReadback"],b)?else{return Ok((0,receipt))};
    let parser=&first["parserProgramDigest"];
    if super::causal_retake::diagnose(&rows[0],carriage,true,true,b)?.is_some(){return Ok((0,receipt))}
    let prior=reference_reading(carriage["sources"].as_array().into_iter().flatten(),parser,b)?;
    let baseline=reference_reading([&first],parser,b)?;
    let outstanding=missing_references(&prior,&baseline);
    receipt["outstandingExactReferences"]=json!(outstanding);
    receipt["state"]=json!(if outstanding.is_empty(){"no-open-reference-closure-observed"}else{"native-incumbent-reference-state-retained"});
    if outstanding.is_empty(){return Ok((0,receipt))}
    let mut measured=Vec::new();let mut best:Option<(usize,usize)>=None;
    for(i,row)in rows.iter().enumerate().skip(1){
        b.branch()?;let literal=text(&row["value"],"text")?;
        let mut gain=None;
        if let Some(obs)=compact_narrative_observation(literal,&row["semanticReadback"],b)?{
            if obs["parserProgramDigest"]==*parser{
                let next=reference_reading([&obs],parser,b)?;
                gain=reference_gain(&prior,&baseline,&next,b)?;
                if gain.is_some()&&super::causal_retake::diagnose(row,carriage,true,true,b)?.is_some(){gain=None;}
            }
        }
        if let Some(gained)=&gain{if best.is_none_or(|(_,count)|gained.len()>count){best=Some((i,gained.len()));}}
        measured.push(json!({"ordinal":i,"actualLiteralSha256":sha_text(literal),"exactNewTargets":gain}));
    }
    let chosen=best.map_or(0,|(i,_)|i);
    receipt["selectedOrdinal"]=json!(chosen);
    receipt["state"]=json!(if chosen>0{"existing-complete-alternative-explicitly-closes-more-scoped-proposition-references"}else{"native-incumbent-reference-state-retained"});
    receipt["actualCandidateReadbacks"]=json!(measured);
    receipt["allOriginalCandidateClaimsPreserved"]=json!(chosen>0);
    receipt["unknownReferenceIsContradiction"]=json!(false);
    receipt["canonicalMeaningEstablished"]=json!(false);
    Ok((chosen,receipt))
}

#[cfg(test)]mod reference_tests{
    use super::*;
    #[test]fn arbitrary_open_proposition_target_requires_actual_asserted_closure_without_losing_claims()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let parser=json!("same");
        let target=json!({"predicate":"unfamiliar-ritual","scope":"city","arguments":[{"type":"new-role","entity":"vessel"}],"negative":false});
        let digest=operative::digest("semantic-ground-atom/1",&target)?;
        let reference=json!({"predicate":"new-dependency","scope":"city","arguments":[{"type":"proposition","claim":digest}],"negative":false});
        let claim=|atom:Value,kind:&str|json!({"atom":atom,"commitment":kind,"speaker":if kind=="quoted"{json!("a")}else{Value::Null}});
        let source=|claims:Vec<Value>|json!({"parserProgramDigest":"same","claims":claims});
        let baseline=source(vec![claim(reference.clone(),"asserted")]);let prior=reference_reading([&source(vec![])],&parser,&mut b)?;
        let initial=reference_reading([&baseline],&parser,&mut b)?;
        let good=source(vec![claim(reference.clone(),"asserted"),claim(target.clone(),"asserted")]);
        assert_eq!(reference_gain(&prior,&initial,&reference_reading([&good],&parser,&mut b)?,&mut b)?.unwrap().len(),1);
        let removed=source(vec![claim(target.clone(),"asserted")]);
        let quoted=source(vec![claim(reference.clone(),"asserted"),claim(target,"quoted")]);
        for bad in [removed,quoted]{assert!(reference_gain(&prior,&initial,&reference_reading([&bad],&parser,&mut b)?,&mut b)?.is_none());}
        Ok(())
    }
}
