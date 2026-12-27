//! Source-scoped causal/temporal recall for long manuscripts. Compress
//! independently useful actual edges rather than trying to admit an entire
//! potentially enormous plot graph. Earlier consequences are recovered via
//! typed active event identities, not lexical matching against the prompt.
use super::*;
type Node=(String,String,String);
struct Edge{key:String,scope:String,parser:String,a:Node,z:Node,kind:&'static str,latest:u64,wire:String}
fn node(scope:&str,parser:&str,event:&str)->Node{(scope.into(),parser.into(),event.into())}
fn edge_wire(row:&Value,scope:&str,parser:&str,kind:&str)->Option<(Node,Node,String,u64)>{
    let(a,z)=(row["fromEvent"].as_str()?,row["toEvent"].as_str()?);
    let anchors=row["exactSourceAnchors"].as_array()?;
    let first=anchors.first()?;let last=anchors.last()?;
    let first_section=first["section"].as_u64()?;let latest=last["section"].as_u64()?;
    // Compact evidence pointers remain in the ordinary retained source
    // ledger; exact event labels are serialized rather than interpolated.
    let literal=json!({"scope":scope,"from":a,"relation":kind,"to":z,
        "sourceSections":if first_section==latest{vec![latest]}else{vec![first_section,latest]}});
    Some((node(scope,parser,a),node(scope,parser,z),literal.to_string(),latest))
}
pub(super) fn condition(mut capture:String,rows:&[Value],carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let mut edges=Vec::<Edge>::new();
    let mut adjacency=BTreeMap::<Node,Vec<usize>>::new();
    let mut active=BTreeSet::<Node>::new();
    let mut newest=0;
    let mut memory=0u64;
    // The immediate manuscript's latest acquired asserted event references
    // select relevant earlier threads, without treating a character's quoted
    // claim, hypothetical event or different narrative scope as actual.
    for source in carriage["sources"].as_array().into_iter().flatten(){
        b.branch()?;
        let Some(section)=source["section"].as_u64()else{continue};
        let Some(parser)=source["parserProgramDigest"].as_str()else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            if claim["commitment"]!="asserted"||!claim["speaker"].is_null()||claim["atom"]["negative"]!=false{continue}
            let Some(scope)=claim["atom"]["scope"].as_str().filter(|s|!s.is_empty())else{continue};
            for arg in claim["atom"]["arguments"].as_array().into_iter().flatten(){
                if arg["type"]!="event"{continue}
                let Some(id)=arg["entity"].as_str().filter(|s|!s.is_empty())else{continue};
                if section<newest{continue}
                if section>newest{active.clear();newest=section;memory=0;}
                let identity=node(scope,parser,id);
                if active.insert(identity){
                    memory=memory.checked_add((scope.len()+parser.len()+id.len())as u64+128).ok_or("E_LIMIT: narrative active event identities")?;
                    if memory>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: narrative active event identities".into())}
                }
            }
        }
    }
    for graph in rows.iter().filter(|r|r["state"]=="source-scoped-event-order-and-dependency"){
        let(Some(scope),Some(parser))=(graph["scope"].as_str(),graph["parserProgramDigest"].as_str())else{continue};
        for (object,kind) in [("causalDependencies","causes"),("temporalOrder","before")]{
            for row in graph[object]["sourceEdges"].as_array().into_iter().flatten(){
                b.branch()?;
                let Some((a,z,wire,latest))=edge_wire(row,scope,parser,kind)else{continue};
                let key=operative::digest_metered("writing-exact-recalled-edge/1",&json!({"parser":parser,"scope":scope,"kind":kind,"edge":row}),&mut|n|b.charge(n,0))?;
                memory=memory.checked_add((wire.len()+a.0.len()+a.1.len()+a.2.len()+z.0.len()+z.1.len()+z.2.len())as u64+512).ok_or("E_LIMIT: narrative edge recall")?;
                if memory>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: narrative edge recall".into())}
                let index=edges.len();adjacency.entry(a.clone()).or_default().push(index);adjacency.entry(z.clone()).or_default().push(index);
                edges.push(Edge{key,scope:scope.into(),parser:parser.into(),a,z,kind,latest,wire});
            }
        }
    }
    // Breadth-first closure of the actual active plot thread, independent
    // of presentation order. Distance is computed once across all scopes.
    let mut distance=BTreeMap::<Node,u64>::new();
    let mut queue=std::collections::VecDeque::new();
    for n in active{if adjacency.contains_key(&n){distance.insert(n.clone(),0);queue.push_back(n);}}
    while let Some(n)=queue.pop_front(){
        b.branch()?;let d=distance[&n];
        for i in &adjacency[&n]{
            b.charge(1,0)?;
            let e=&edges[*i];let peer=if e.a==n{&e.z}else{&e.a};
            if !distance.contains_key(peer){distance.insert(peer.clone(),d+1);queue.push_back(peer.clone());}
        }
    }
    let mut order=(0..edges.len()).collect::<Vec<_>>();
    order.sort_by(|&a,&z|{
        let rank=|e:&Edge| (distance.get(&e.a).copied().unwrap_or(u64::MAX).min(distance.get(&e.z).copied().unwrap_or(u64::MAX)),e.kind!="causes",std::cmp::Reverse(e.latest));
        rank(&edges[a]).cmp(&rank(&edges[z])).then(edges[a].key.cmp(&edges[z].key))
    });
    let mut admitted=Vec::new();let mut pending=Vec::new();
    let mut scopes=BTreeSet::new();
    let mut recalled=0usize;
    let header="\nEarlier source-bound event edges (provisional; preserve distinctions between causes and chronology; reconcile with the owner's direction):\n";
    // Admit useful edges independently; a long disconnected or recent plot
    // cannot evict a compact older dependency solely by having more nodes.
    for index in order{
        b.branch()?;let edge=&edges[index];
        let prefix=if admitted.is_empty(){header}else{"\n"};
        let size=capture.len().checked_add(prefix.len()).and_then(|n|n.checked_add(edge.wire.len())).ok_or("E_LIMIT: exact recall capture")?;
        if size as u64<=b.limits.memory_bytes{
            let candidate=format!("{}{}{}",capture,prefix,edge.wire);
            if fits(&candidate,b)?{
                capture=candidate;
                let connected=distance.contains_key(&edge.a)||distance.contains_key(&edge.z);
                if connected{recalled+=1;}
                scopes.insert((edge.scope.clone(),edge.parser.clone()));
                admitted.push(edge.key.clone());continue
            }
        }
        pending.push(edge.key.clone());
    }
    let others=rows.iter().filter(|r|r["state"]!="source-scoped-event-order-and-dependency").cloned().collect::<Vec<_>>();
    let (capture,mut receipt)=super::condition(capture,&others,b,&mut fits)?;
    receipt["eventRecallPolicy"]=json!("focused-source-edges/1");
    receipt["conditionedEventEdges"]=json!(admitted);receipt["capacityPendingEventEdges"]=json!(pending);
    receipt["activeThreadEdgesConditioned"]=json!(recalled);receipt["latestAcquiredEventSection"]=json!(newest);
    receipt["conditionedExactScopes"]=json!(scopes);
    receipt["narratorTruthInferred"]=json!(false);
    Ok((capture,receipt))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn compact_connected_recall_admits_old_cause_before_unrelated_new_story()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let claim=|predicate:&str,a:&str,z:&str,scope:&str|json!({"atom":{"predicate":predicate,"scope":scope,"negative":false,
            "arguments":[{"type":"event","entity":a},{"type":"event","entity":z}]},"commitment":"asserted","speaker":null,
            "span":[0,3],"spanSha256":"literal"});
        let source=|section:u64,claims:Vec<Value>|json!({"section":section,"literalSha256":format!("source{section}"),"parserProgramDigest":"parser","claims":claims});
        let carry=json!({"schema":"asterion.writing-narrative-carriage/1","independentAcceptance":false,"canonicalWrite":false,"sources":[
            source(1,vec![claim("causes","lost map","detour","expedition")]),
            source(6,vec![claim("before","music","applause","other")]),
            source(7,vec![claim("mentions","detour","arrival","expedition")])]});
        let rows=super::super::focused_questions(&carry,&mut b)?;
        let (capture,report)=condition("Continue the owner scene".into(),&rows,&carry,&mut b,|s,_|Ok(s.len()<315))?;
        assert!(capture.contains("lost map"));assert!(capture.contains("causes"));
        assert!(!capture.contains("applause"));assert_eq!(report["activeThreadEdgesConditioned"],1);
        assert_eq!(report["conditionedEventEdges"].as_array().unwrap().len(),1);
        assert_eq!(report["capacityPendingEventEdges"].as_array().unwrap().len(),1);
        assert!(capture.starts_with("Continue the owner scene"));Ok(())
    }
}
