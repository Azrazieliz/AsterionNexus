//! Source-bound long-form E07 corrective reasoning. Keep temporal and
//! causal graphs separate; an explicit causal chain is not a claim of
//! direct causation or chronology. Attributed and hypothetical readings
//! remain untouched. No story fact is promoted to canonical truth.
use super::*;
use std::collections::{BTreeMap,BTreeSet,VecDeque};
type Edge=(String,String,String,String); // scope, relation family, from, to
type Graph=BTreeMap<(String,String),BTreeMap<String,BTreeMap<String,Value>>>;
fn edge(claim:&Value)->Option<Edge>{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){return None}
    let atom=&claim["atom"];if atom["negative"]!=false{return None}
    let scope=atom["scope"].as_str().filter(|v|!v.is_empty())?;
    let args=atom["arguments"].as_array().filter(|a|a.len()==2)?;
    if args.iter().any(|v|v["type"]!="event"){return None}
    let a=args[0]["entity"].as_str().filter(|v|!v.is_empty())?;
    let z=args[1]["entity"].as_str().filter(|v|!v.is_empty())?;if a==z{return None}
    let (kind,reversed)=match atom["predicate"].as_str()?{"before"=>("temporal",false),"after"=>("temporal",true),
        "causes"=>("causal",false),"caused-by"=>("causal",true),_=>return None};
    let (a,z)=if reversed{(z,a)}else{(a,z)};Some((scope.into(),kind.into(),a.into(),z.into()))
}
fn insert(graph:&mut Graph,e:&Edge,anchor:Value,b:&mut Budget<'_>)->Result<()>{
    let entries=graph.entry((e.0.clone(),e.1.clone())).or_default().entry(e.2.clone()).or_default();
    if !entries.contains_key(&e.3){
        b.charge((e.0.len()+e.1.len()+e.2.len()+e.3.len())as u64+128,0)?;
        entries.insert(e.3.clone(),anchor);
    }Ok(())
}
fn prior_graph(carriage:&Value,parser:&Value,b:&mut Budget<'_>)->Result<Graph>{
    let mut out=Graph::new();let mut extent=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        if source["parserProgramDigest"]!=*parser{continue}
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;let Some(e)=edge(claim)else{continue};
            let anchor=json!({"section":source["section"],"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],
                "spanSha256":claim["spanSha256"],"predicate":claim["atom"]["predicate"]});
            if !out.get(&(e.0.clone(),e.1.clone())).and_then(|v|v.get(&e.2)).is_some_and(|v|v.contains_key(&e.3)){
                extent=extent.checked_add(crate::native_program::value_bytes(&anchor,b.limits.memory_bytes,0)?.saturating_add((e.0.len()+e.1.len()+e.2.len()+e.3.len())as u64+512))
                    .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: actual causal narrative source graph")?;
                insert(&mut out,&e,anchor,b)?;
            }
        }
    }Ok(out)
}
fn path(graph:&Graph,e:&Edge,reverse:bool,b:&mut Budget<'_>)->Result<Option<Vec<String>>>{
    let Some(links)=graph.get(&(e.0.clone(),e.1.clone()))else{return Ok(None)};
    let (a,z)=if reverse{(&e.3,&e.2)}else{(&e.2,&e.3)};
    let mut previous=BTreeMap::<&str,Option<&str>>::from([(a.as_str(),None)]);
    let mut queue=VecDeque::from([a.as_str()]);
    while let Some(v)=queue.pop_front(){b.charge(1,0)?;
        if v==z.as_str(){
            let mut found=vec![];let mut at=Some(v);while let Some(p)=at{found.push(p.to_owned());at=previous[p];}
            found.reverse();return Ok(Some(found))
        }
        for next in links.get(v).into_iter().flat_map(|r|r.keys()){
            b.charge(1,0)?;if !previous.contains_key(next.as_str()){previous.insert(next,Some(v));queue.push_back(next);}
        }
    }Ok(None)
}
fn claim_key(claim:&Value,b:&mut Budget<'_>)->Result<String>{operative::digest_metered("writing-causal-retake-claim/1",
    &json!({"atom":claim["atom"],"speaker":claim["speaker"],"commitment":claim["commitment"]}),&mut|n|b.charge(n,0))}
struct Reading{edges:BTreeSet<Edge>,graph:Graph,claims:BTreeMap<String,Value>,conflicts:BTreeMap<Edge,Vec<String>>}
fn reading(obs:&Value,prior:&Graph,b:&mut Budget<'_>)->Result<Reading>{
    let mut out=Reading{edges:BTreeSet::new(),graph:Graph::new(),claims:BTreeMap::new(),conflicts:BTreeMap::new()};let mut extent=0u64;
    for claim in obs["claims"].as_array().into_iter().flatten(){
        b.branch()?;let normalized=json!({"atom":claim["atom"],"speaker":claim["speaker"],"commitment":claim["commitment"]});
        extent=extent.checked_add(crate::native_program::value_bytes(&normalized,b.limits.memory_bytes,0)?.saturating_add(256))
            .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: actual complete candidate narrative reading")?;
        out.claims.insert(claim_key(claim,b)?,normalized);
        if let Some(e)=edge(claim){
            if !out.edges.insert(e.clone()){continue}
            insert(&mut out.graph,&e,Value::Null,b)?;
            if let Some(reverse)=path(prior,&e,true,b)?{
                // Only exclusive contrary source paths. A prior cycle or
                // mutually asserted order is a real ambiguity, not a fix.
                if path(prior,&e,false,b)?.is_none(){out.conflicts.insert(e,reverse);}
            }
        }
    }Ok(out)
}
pub(super) struct Diagnosis{parser:Value,prior:Graph,current:Reading,pub feedback:Value}
pub(super) fn diagnose(row:&Value,carriage:&Value,b:&mut Budget<'_>)->Result<Option<Diagnosis>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["independentAcceptance"]!=false||carriage["canonicalWrite"]!=false{return Ok(None)}
    let literal=text(&row["value"],"text")?;
    let Some(observation)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Ok(None)};
    let parser=observation["parserProgramDigest"].clone();
    let prior=prior_graph(carriage,&parser,b)?;
    let current=reading(&observation,&prior,b)?;
    if current.conflicts.is_empty(){return Ok(None)}
    let mut conflicts=Vec::new();
    for(e,reverse)in &current.conflicts{
        let links=&prior[&(e.0.clone(),e.1.clone())];
        let anchors=reverse.windows(2).map(|p|json!({"from":p[0],"to":p[1],"source":links[&p[0]][&p[1]]})).collect::<Vec<_>>();
        conflicts.push(json!({"scope":e.0,"relationFamily":e.1,"candidateDirectedRelation":[e.2,e.3],
            "earlierAcquiredPath":anchors,"explicitCausalEdgesAreNotDirectTransitiveCause":true}));
    }
    let feedback=json!({"schema":"asterion.writing-scoped-causal-retake-diagnosis/1","currentLiteralSha256":sha_text(literal),
        "parserProgramDigest":parser,"opposingEarlierScopedRelations":conflicts,"intentionalPlotRevisionPossible":true,"canonicalContradictionEstablished":false});
    Ok(Some(Diagnosis{parser,prior,current,feedback}))
}
pub(super) fn compare(d:&Diagnosis,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let unchanged=||json!({"improved":false,"state":"no-comparable-exact-acquired-reading"});
    let literal=text(&row["value"],"text")?;
    let Some(obs)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Ok(unchanged())};
    if obs["parserProgramDigest"]!=d.parser{return Ok(unchanged())}
    compare_observation(d,&obs,b)
}
fn compare_observation(d:&Diagnosis,obs:&Value,b:&mut Budget<'_>)->Result<Value>{
    let next=reading(obs,&d.prior,b)?;
    let mut missing=Vec::new();let mut opposing_unrelated=Vec::new();
    for(key,claim)in &d.current.claims{
        b.branch()?;
        if let Some(e)=edge(claim){if d.current.conflicts.contains_key(&e){continue}}
        if let Some(negative)=claim["atom"]["negative"].as_bool(){
            let mut contrary=claim.clone();contrary["atom"]["negative"]=json!(!negative);
            let digest=claim_key(&contrary,b)?;
            if !d.current.claims.contains_key(&digest)&&next.claims.get(&digest)==Some(&contrary){opposing_unrelated.push(digest);}
        }
        if let Some(e)=edge(claim){if next.edges.contains(&e){continue}}
        if next.claims.get(key)!=Some(claim){missing.push(key.clone());}
    }
    let newly_opposing=next.conflicts.keys().filter(|e|!d.current.conflicts.contains_key(*e)).count();
    let(mut repaired,mut unsupported_removal)=(0usize,0usize);
    for(e,prior_path)in &d.current.conflicts{
        b.branch()?;if next.conflicts.contains_key(e){continue}
        // Temporal transitive precedence may be explicitly restated.
        // Causation is not assumed transitive as a direct relation: every
        // previously observed reverse causal path edge must be enacted.
        let explicit=if e.1=="temporal"{path(&next.graph,e,true,b)?.is_some()}
            else{prior_path.windows(2).all(|p|next.edges.contains(&(e.0.clone(),e.1.clone(),p[0].clone(),p[1].clone())))};
        if explicit{repaired+=1;}else{unsupported_removal+=1;}
    }
    Ok(json!({"improved":repaired>0&&newly_opposing==0&&missing.is_empty()&&opposing_unrelated.is_empty()&&unsupported_removal==0&&next.conflicts.len()<d.current.conflicts.len(),
        "initialOpposingRelations":d.current.conflicts.len(),"remainingOpposingRelations":next.conflicts.len(),"explicitlyRepaired":repaired,
        "unverifiedRemovedRelations":unsupported_removal,"newOpposingRelations":newly_opposing,"missingUnrelatedClaimDigests":missing,"newlyNegatedUnrelatedClaimDigests":opposing_unrelated,
        "causalOrderDoesNotEstablishChronology":true,"canonicalTruthEstablished":false,"qualityAccepted":false}))
}


#[cfg(test)]mod tests{
    use super::*;
    #[test]fn causal_chain_repair_requires_actual_path_not_indirect_direct_cause()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let claim=|predicate:&str,a:&str,z:&str,scope:&str|json!({"atom":{"predicate":predicate,"arguments":[{"type":"event","entity":a},{"type":"event","entity":z}],"scope":scope,"negative":false},"commitment":"asserted","speaker":null});
        let ab=claim("causes","arrival","meeting","city");let bc=claim("causes","meeting","farewell","city");
        let reverse=claim("causes","farewell","arrival","city");let temporal=claim("before","farewell","arrival","city");
        let mut quote=claim("causes","farewell","arrival","city");quote["speaker"]=json!("witness");quote["commitment"]=json!("quoted");
        let prior=json!({"sources":[{"section":1,"parserProgramDigest":"same","claims":[ab]},{"section":2,"parserProgramDigest":"same","claims":[bc]}]});
        let graph=prior_graph(&prior,&json!("same"),&mut b)?;
        let current=reading(&json!({"claims":[reverse,quote,temporal]}),&graph,&mut b)?;
        assert_eq!(current.conflicts.len(),1);
        let d=Diagnosis{parser:json!("same"),prior:graph,current,feedback:Value::Null};
        let direct=claim("causes","arrival","farewell","city");
        assert_eq!(compare_observation(&d,&json!({"claims":[direct,quote,temporal]}),&mut b)?["improved"],false);
        assert_eq!(compare_observation(&d,&json!({"claims":[quote,temporal]}),&mut b)?["improved"],false);
        assert_eq!(compare_observation(&d,&json!({"claims":[ab,bc,temporal]}),&mut b)?["improved"],false);
        let mut negated=quote.clone();negated["atom"]["negative"]=json!(true);
        assert_eq!(compare_observation(&d,&json!({"claims":[ab,bc,quote,temporal,negated]}),&mut b)?["improved"],false);
        let repaired=compare_observation(&d,&json!({"claims":[ab,bc,quote,temporal]}),&mut b)?;
        assert_eq!(repaired["improved"],true);assert_eq!(repaired["explicitlyRepaired"],1);Ok(())
    }
}
