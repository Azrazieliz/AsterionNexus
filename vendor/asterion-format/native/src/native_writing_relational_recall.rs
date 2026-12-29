//! Open-vocabulary narrative relational recall from the already executed
//! acquired parser. Connections are between actual typed proposition roles,
//! not whole passages, and depend on the exact parser and source scope.
//! This is an evidence graph for the producer, never an entity-resolution,
//! chronology or causal entailment authority.
use super::*;
use std::cmp::Reverse;
use std::collections::{BTreeMap,BTreeSet,BinaryHeap};

#[derive(Default)]
struct RoleVariant{first:Option<Value>,last:Option<Value>,count:u64}
struct Group{
    key:String,atom:Value,parser:String,scope:String,links:BTreeSet<String>,
    variants:BTreeMap<(bool,String,Option<String>),RoleVariant>,latest:u64
}
fn pin(domain:&str,v:&Value,b:&mut Budget<'_>)->Result<String>{operative::digest_metered(domain,v,&mut|n|b.charge(n,0))}
fn link(parser:&str,scope:&str,value:Value,b:&mut Budget<'_>)->Result<String>{
    pin("writing-relational-scope-node/1",&json!([parser,scope,value]),b)
}
fn account(held:&mut u64,n:u64,b:&mut Budget<'_>)->Result<()>{
    *held=held.checked_add(n).filter(|v|*v<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual open narrative relationship graph")?;
    b.charge(n.div_ceil(16)+1,0)
}
fn groups(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Group>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["canonicalWrite"]!=false||
        carriage["independentAcceptance"]!=false{return Ok(vec![])}
    let mut groups=BTreeMap::<String,Group>::new();let mut held=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let(Some(parser),Some(section))=(source["parserProgramDigest"].as_str(),source["section"].as_u64())else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            let actual=&claim["atom"];
            let(Some(scope),Some(predicate),Some(negative),Some(args),Some(kind))=(actual["scope"].as_str(),actual["predicate"].as_str(),actual["negative"].as_bool(),
                actual["arguments"].as_array(),claim["commitment"].as_str())else{continue};
            if scope.is_empty()||predicate.is_empty()||args.is_empty()||!(kind=="asserted"&&claim["speaker"].is_null()||
                kind=="hypothetical"&&claim["speaker"].is_null()||kind=="quoted"&&claim["speaker"].as_str().is_some_and(|s|!s.is_empty())){continue}
            // All variants of the same scoped proposition are admitted as
            // one group. An opposing or attributed statement is not lost
            // when only one earlier family can fit the learned context.
            let neutral=json!({"predicate":predicate,"scope":scope,"arguments":args});
            let key=pin("writing-open-scoped-proposition/1",&json!([parser,neutral]),b)?;
            if !groups.contains_key(&key){
                account(&mut held,crate::native_program::value_bytes(&neutral,b.limits.memory_bytes,0)?.saturating_add(640),b)?;
                groups.insert(key.clone(),Group{key:key.clone(),atom:neutral,parser:parser.into(),scope:scope.into(),links:BTreeSet::new(),variants:BTreeMap::new(),latest:0});
            }
            let g=groups.get_mut(&key).unwrap();
            let mut candidates=Vec::new();
            for term in args{
                b.branch()?;
                if term["type"].as_str().is_none_or(str::is_empty){continue}
                if term["entity"].as_str().is_some_and(|s|!s.is_empty()){
                    // No name normalization or untyped/scope-free joins.
                    candidates.push(link(parser,scope,json!(["typed-entity",term["type"],term["entity"]]),b)?);
                }else if term["claim"].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit())){
                    candidates.push(link(parser,scope,json!(["exact-proposition-digest",term["claim"]]),b)?);
                }
            }
            // The semantic kernel's actual ground atom identity is the
            // reference target. Do not equate references to source literal,
            // speaker, or a guessed name. Explicit polarity remains part
            // of this address.
            let digest=pin("semantic-ground-atom/1",actual,b)?;
            candidates.push(link(parser,scope,json!(["exact-proposition-digest",digest]),b)?);
            for k in candidates{if g.links.insert(k){account(&mut held,192,b)?;}}
            let variant=(negative,kind.to_owned(),claim["speaker"].as_str().map(str::to_owned));
            if !g.variants.contains_key(&variant){account(&mut held,1100,b)?;}
            let obs=g.variants.entry(variant).or_default();
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
            if obs.first.as_ref()!=Some(&anchor)&&obs.last.as_ref()!=Some(&anchor){
                if obs.first.as_ref().is_none_or(|v|v["section"].as_u64().unwrap_or(0)>section){obs.first=Some(anchor.clone());}
                if obs.last.as_ref().is_none_or(|v|v["section"].as_u64().unwrap_or(0)<=section){obs.last=Some(anchor);}
                obs.count=obs.count.saturating_add(1);
            }
            g.latest=g.latest.max(section);
        }
    }
    Ok(groups.into_values().collect())
}
/// Dijkstra on the proposition/typed-role incidence graph. A role occurring
/// in thousands of facts is a weak connection compared with a specific
/// uncommon shared entity. It is expanded once; no quadratic edge list or
/// chapter-wide bridge through unrelated co-occurrence is materialized.
fn distances(rows:&[Group],active:u64,b:&mut Budget<'_>)->Result<Vec<(u64,Option<usize>)>>{
    let mut index=BTreeMap::<&str,Vec<usize>>::new();let mut held=0u64;
    for(i,row)in rows.iter().enumerate(){for node in &row.links{
        account(&mut held,112,b)?;index.entry(node).or_default().push(i);
    }}
    let mut out=vec![(u64::MAX,None);rows.len()];let mut heap=BinaryHeap::<Reverse<(u64,usize)>>::new();
    for(i,row)in rows.iter().enumerate(){if row.latest==active{
        out[i]=(0,None);heap.push(Reverse((0,i)));
    }}
    let mut expanded=BTreeSet::<&str>::new();
    while let Some(Reverse((cost,i)))=heap.pop(){
        b.branch()?;if out[i].0!=cost{continue}
        for node in &rows[i].links{
            b.charge(1,0)?;if !expanded.insert(node){continue}
            let peers=&index[node.as_str()];
            let next=cost.saturating_add(peers.len()as u64);
            for &peer in peers{
                b.charge(1,0)?;if next<out[peer].0{out[peer]=(next,Some(i));heap.push(Reverse((next,peer))); }
            }
        }
    }
    Ok(out)
}
pub(super) fn condition(mut capture:String,carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let rows=groups(carriage,b)?;
    let active=carriage["currentSection"].as_u64().and_then(|v|v.checked_sub(1)).filter(|n|rows.iter().any(|r|r.latest==*n));
    let mut included=Vec::new();let mut pending=Vec::new();let mut disconnected=0usize;
    if let Some(active)=active{
        let distance=distances(&rows,active,b)?;
        let mut order=(0..rows.len()).collect::<Vec<_>>();
        let count=order.len()as u64;b.charge(count.saturating_mul(count.checked_ilog2().unwrap_or(0)as u64+1),0)?;
        order.sort_by(|&a,&z|distance[a].0.cmp(&distance[z].0).then(rows[z].variants.len().cmp(&rows[a].variants.len()))
            .then(rows[z].latest.cmp(&rows[a].latest)).then(rows[a].key.cmp(&rows[z].key)));
        for i in order{
            b.branch()?;
            if distance[i].0==u64::MAX{disconnected+=1;continue}
            let g=&rows[i];
            // Exact source anchors remain in the custody receipt. Within
            // each scope the producer sees *every* retained observed
            // polarity/speaker variant, never a preferred fabricated truth.
            let variants=g.variants.iter().map(|((neg,kind,speaker),v)|json!({
                "negative":neg,"commitment":kind,"speaker":speaker,
                "firstSection":v.first.as_ref().map(|a|&a["section"]),
                "lastSection":v.last.as_ref().map(|a|&a["section"])
            })).collect::<Vec<_>>();
            let row=json!({"scopedRelation":g.atom,"observedVariants":variants});
            let wire=serde_json::to_string(&row)?;
            let header=if included.is_empty(){"\nEarlier acquired open-vocabulary manuscript relations connected to the active scoped propositions. Preserve exact role and perspective distinctions; a repeated label or reference is only an evidence link, not proven identity, chronology, causation or truth. Follow the author's intended continuation:\n"}else{"\n"};
            if capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
                let candidate=format!("{capture}{header}{wire}");
                if fits(&candidate,b)?{
                    capture=candidate;
                    let anchors=g.variants.iter().map(|((neg,kind,speaker),v)|json!({"negative":neg,"commitment":kind,"speaker":speaker,
                        "firstSourceAnchor":v.first,"lastSourceAnchor":v.last})).collect::<Vec<_>>();
                    included.push(json!({"propositionDigest":g.key,"parserProgramDigest":g.parser,"scope":g.scope,
                        "adjacentTowardActive":distance[i].1.map(|j|&rows[j].key),
                        "sourceAnchorRosterDigest":pin("writing-open-relational-anchors/1",&json!(anchors),b)?}));
                    continue
                }
            }
            pending.push(g.key.clone());
        }
    }
    Ok((capture,json!({"schema":"asterion.writing-open-relational-recall/1","activeSection":active,
        "conditioned":included,"capacityPending":pending,"disconnectedExactGroups":disconnected,
        "graphGroups":rows.len(),"unknownPredicateVocabularySupported":true,"sameEntityEstablished":false,
        "temporalOrderInferred":false,"causationInferred":false,"canonicalWrite":false,"qualityAccepted":false})))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn arbitrary_roles_and_exact_claim_reference_are_not_passage_or_cross_scope_links()->Result<()>{
        let cancelled=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancelled);
        let entity=|n:&str|json!({"type":"unknown-role","entity":n});
        let atom=|p:&str,s:&str,args:Value,neg:bool|json!({"predicate":p,"scope":s,"arguments":args,"negative":neg});
        let wrap=|a:Value,kind:&str|json!({"atom":a,"commitment":kind,"speaker":if kind=="quoted"{json!("speaker")}else{Value::Null},"span":[0,3],"spanSha256":"exact"});
        let src=|i:u64,claims:Vec<Value>|json!({"section":i,"parserProgramDigest":"parser","literalSha256":format!("source-{i}"),"claims":claims});
        let target=atom("invented-ritual","city",json!([entity("glyph"),entity("vessel")]),false);
        let digest=pin("semantic-ground-atom/1",&target,&mut b)?;
        let source=json!({"schema":"asterion.writing-narrative-carriage/1","currentSection":5,"canonicalWrite":false,"independentAcceptance":false,"sources":[
            src(1,vec![wrap(target.clone(),"asserted"),wrap(atom("unrelated","city",json!([entity("fish")]),false),"asserted")]),
            src(2,vec![wrap(atom("invented-ritual","city",json!([entity("glyph"),entity("vessel")]),true),"quoted")]),
            src(3,vec![wrap(atom("other-scope","dream",json!([entity("glyph")]),false),"asserted")]),
            src(4,vec![wrap(atom("new-ritual","city",json!([{"type":"proposition","claim":digest},entity("storm")]),false),"asserted")])
        ]});
        let (capture,receipt)=condition("Owner direction".into(),&source,&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("invented-ritual"));assert!(capture.contains("new-ritual"));assert!(capture.contains("quoted"));
        assert!(!capture.contains("unrelated"));assert!(!capture.contains("other-scope"));
        assert_eq!(receipt["disconnectedExactGroups"],2);assert_eq!(receipt["conditioned"].as_array().unwrap().len(),2);
        let (same,pending)=condition("Owner direction".into(),&source,&mut b,|_,_|Ok(false))?;
        assert_eq!(same,"Owner direction");assert_eq!(pending["capacityPending"].as_array().unwrap().len(),2);
        Ok(())
    }
}
