//! Actual acquired event-order/dependency graphs from exact revalidated
//! manuscript passages. Narrative presentation order is not event order;
//! quoted/hypothetical or differently scoped events must not be fused.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

type EdgeKey=(String,String);
struct Scope{scope:String,parser:Value,temporal:BTreeMap<EdgeKey,Value>,causal:BTreeMap<EdgeKey,Value>}
fn graph(edges:&BTreeMap<EdgeKey,Value>,b:&mut Budget<'_>)->Result<Option<Value>>{
    if edges.is_empty(){return Ok(None)}
    let mut incoming=BTreeMap::<String,usize>::new();let mut outgoing=BTreeMap::<String,BTreeSet<String>>::new();
    for(a,z)in edges.keys(){
        b.charge(1,0)?;incoming.entry(a.clone()).or_default();incoming.entry(z.clone()).or_default();
        if outgoing.entry(a.clone()).or_default().insert(z.clone()){*incoming.get_mut(z).unwrap()+=1;}
    }
    let roots=incoming.iter().filter(|(_,n)|**n==0).map(|(v,_)|v.clone()).collect::<BTreeSet<_>>();
    let mut ready=roots.clone();let mut layers=Vec::new();let mut visited=0;
    while !ready.is_empty(){
        b.check()?;let frontier=std::mem::take(&mut ready);visited+=frontier.len();
        for start in &frontier{for dest in outgoing.get(start).into_iter().flatten(){
            b.charge(1,0)?;let n=incoming.get_mut(dest).unwrap();*n-=1;if *n==0{ready.insert(dest.clone());}
        }}
        layers.push(frontier);
    }
    let complete=visited==incoming.len();
    Ok(Some(json!({"state":if complete{"acyclic-acquired-order"}else{"cyclic-or-blocked-acquired-order"},
        "parallelFrontiers":if complete{json!(layers)}else{Value::Null},
        "sourceEdges":edges.iter().map(|((a,z),e)|json!({"fromEvent":a,"toEvent":z,"exactSourceAnchors":e})).collect::<Vec<_>>(),
        "roots":roots,"cycleOrBlockedEvents":incoming.into_iter().filter(|(_,n)|*n>0).map(|(id,_)|id).collect::<Vec<_>>(),
        "onlyExplicitEdgesEstablishRelativeOrder":true})))
}
fn event(v:&Value)->Option<&str>{
    if v["type"]!="event"{return None}
    v["entity"].as_str().filter(|v|!v.is_empty())
}
pub(super) fn questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    questions_policy(carriage,false,b)
}
pub(super) fn questions_policy(carriage:&Value,include_single:bool,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["independentAcceptance"]!=false||carriage["canonicalWrite"]!=false{return Ok(vec![])}
    let mut scopes=BTreeMap::<String,Scope>::new();let mut memory=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let Some(section)=source["section"].as_u64()else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            if claim["commitment"]!="asserted"||!claim["speaker"].is_null()||claim["atom"]["negative"]!=false{continue}
            let atom=&claim["atom"];let Some(scope)=atom["scope"].as_str().filter(|v|!v.is_empty())else{continue};
            let Some(arguments)=atom["arguments"].as_array().filter(|a|a.len()==2)else{continue};
            let(Some(a),Some(z))=(event(&arguments[0]),event(&arguments[1]))else{continue};
            if a==z{continue}
            // These are exact acquired typed predicates, never keywords
            // searched in prose. Do not infer chronology from causation.
            let (temporal,reverse)=match atom["predicate"].as_str(){
                Some("before")=>(true,false),Some("after")=>(true,true),
                Some("causes")=>(false,false),Some("caused-by")=>(false,true),_=>continue
            };
            let key=operative::digest_metered("writing-scoped-event-order/1",&json!({"scope":scope,"parser":source["parserProgramDigest"]}),&mut|n|b.charge(n,0))?;
            let graph=scopes.entry(key).or_insert_with(||Scope{scope:scope.into(),parser:source["parserProgramDigest"].clone(),temporal:BTreeMap::new(),causal:BTreeMap::new()});
            if graph.scope!=scope||graph.parser!=source["parserProgramDigest"]{return Err("E_INTEGRITY: narrative event scope digest changed".into())}
            let edges=if temporal{&mut graph.temporal}else{&mut graph.causal};
            let endpoints=if reverse{(z.to_owned(),a.to_owned())}else{(a.to_owned(),z.to_owned())};
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"],
                "acquiredPredicate":atom["predicate"]});
            if let Some(e)=edges.get_mut(&endpoints){
                // At most two exact anchors, earliest/latest; a repeated
                // relationship cannot inflate the graph or its importance.
                let list=e.as_array_mut().unwrap();if list.last()!=Some(&anchor){
                    if list.len()==1{list.push(anchor)}else{list[1]=anchor}
                }
            }else{
                memory=memory.checked_add((a.len()+z.len()+scope.len())as u64+1024).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual manuscript event graph")?;
                edges.insert(endpoints,json!([anchor]));
            }
        }
    }
    let mut result=Vec::new();
    for(key,scope)in scopes{
        let mut adjacency=BTreeMap::<String,BTreeSet<String>>::new();let mut incident=BTreeMap::<String,Vec<(bool,EdgeKey)>>::new();
        for(temporal,edges)in [(true,&scope.temporal),(false,&scope.causal)]{
            for(a,z)in edges.keys(){
                b.charge(1,0)?;adjacency.entry(a.clone()).or_default().insert(z.clone());adjacency.entry(z.clone()).or_default().insert(a.clone());
                incident.entry(a.clone()).or_default().push((temporal,(a.clone(),z.clone())));
                incident.entry(z.clone()).or_default().push((temporal,(a.clone(),z.clone())));
            }
        }
        // Distinct connected plot threads are independently admissible in
        // a bounded learned context; no arbitrary concatenation of unrelated
        // events forces all earlier causal information out of the prompt.
        let mut visited=BTreeSet::new();
        for first in adjacency.keys(){
            if visited.contains(first){continue}
            let mut members=BTreeSet::new();let mut pending=vec![first.clone()];let mut selected=BTreeSet::new();
            while let Some(at)=pending.pop(){
                b.charge(1,0)?;if !members.insert(at.clone()){continue}
                visited.insert(at.clone());pending.extend(adjacency[&at].iter().filter(|v|!members.contains(*v)).cloned());
                selected.extend(incident[&at].iter().cloned());
            }
            if !include_single&&selected.len()<2{continue}
            let(mut temporal,mut causal)=(BTreeMap::new(),BTreeMap::new());
            for(is_temporal,edge)in selected{
                let original=if is_temporal{&scope.temporal}else{&scope.causal};
                let dest=if is_temporal{&mut temporal}else{&mut causal};dest.insert(edge.clone(),original[&edge].clone());
            }
            let latest=temporal.values().chain(causal.values()).flat_map(|anchors|anchors.as_array().into_iter().flatten())
                .filter_map(|a|a["section"].as_u64()).max().unwrap_or(0);
            let digest=operative::digest_metered("writing-scoped-event-component/1",&json!({"scopeDigest":key,"events":members}),&mut|n|b.charge(n,0))?;
            let temporal=graph(&temporal,b)?;let causal=graph(&causal,b)?;
            result.push(json!({"questionDigest":digest,"scope":scope.scope,"parserProgramDigest":scope.parser,
                "state":"source-scoped-event-order-and-dependency","latestSection":latest,
                "temporalOrder":temporal,"causalDependencies":causal,
                "causalOrderDoesNotEstablishChronology":true,"intentionalNonlinearNarrativePossible":true,
                "sameEventIdentityEstablished":false,"canonicalContradictionEstablished":false}));
        }
    }
    result.sort_by(|a,z|z["latestSection"].as_u64().cmp(&a["latestSection"].as_u64()).then(a["questionDigest"].as_str().cmp(&z["questionDigest"].as_str())));
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_scoped_event_graph_recovers_chronology_across_nonchronological_passages()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let claim=|predicate:&str,a:&str,z:&str,scope:&str,kind:&str|json!({
            "atom":{"predicate":predicate,"arguments":[{"type":"event","entity":a},{"type":"event","entity":z}],"scope":scope,"negative":false},
            "commitment":kind,"speaker":if kind=="quoted"{json!("speaker")}else{Value::Null},"span":[0,8],"spanSha256":"span"});
        let source=|section:u64,claims:Vec<Value>|json!({"section":section,"literalSha256":format!("source{section}"),"parserProgramDigest":"same","claims":claims});
        let mut carriage=json!({"schema":"asterion.writing-narrative-carriage/1","independentAcceptance":false,"canonicalWrite":false,"sources":[
            source(1,vec![claim("after","arrival","departure","same","asserted"),claim("causes","arrival","reunion","same","asserted")]),
            source(2,vec![claim("before","preparation","departure","same","asserted"),claim("before","reunion","departure","other","asserted"),
                claim("before","reunion","preparation","same","quoted")]),
            source(3,vec![claim("before","rain","storm","same","asserted"),claim("before","storm","flood","same","asserted")])]});
        let rows=questions(&carriage,&mut b)?;assert_eq!(rows.len(),2);
        let plot=&rows[1];assert_eq!(plot["temporalOrder"]["parallelFrontiers"],json!([["preparation"],["departure"],["arrival"]]));
        assert_eq!(plot["causalDependencies"]["parallelFrontiers"],json!([["arrival"],["reunion"]]));
        assert_eq!(plot["causalOrderDoesNotEstablishChronology"],true);
        assert_eq!(plot["temporalOrder"]["sourceEdges"].as_array().unwrap().len(),2);
        let(capture,receipt)=super::super::condition("Owner scene".into(),&rows,&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("Earlier acquired event relationships"));
        assert_eq!(receipt["conditionedEventGraphs"].as_array().unwrap().len(),2);
        carriage["sources"][2]["claims"].as_array_mut().unwrap().push(claim("before","arrival","preparation","same","asserted"));
        let rows=questions(&carriage,&mut b)?;
        let plot=rows.iter().find(|r|r["temporalOrder"]["state"]=="cyclic-or-blocked-acquired-order").unwrap();
        assert!(plot["temporalOrder"]["parallelFrontiers"].is_null());assert_eq!(plot["canonicalContradictionEstablished"],false);Ok(())
    }
}
