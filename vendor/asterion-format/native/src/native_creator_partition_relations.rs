//! Resource-aware source composition preserves actual local dependency
//! context rather than arbitrarily cutting adjacent input positions.
//! Exact acquired bridges are affinity evidence, never identity/truth.
use super::*;
type Link=Vec<usize>;
fn projected(task:&Value,roots:&BTreeSet<&str>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut patch=json!({});
    let bridge=&task["crossOriginalRelationHypotheses"];
    if bridge["schema"]=="asterion.creator-cross-original-relations/1"{
        let mut rows=Vec::new();
        for row in bridge["bridgeGroups"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let Some(originals)=row["originals"].as_object()else{continue};
            let local=originals.iter().filter(|(root,_)|roots.contains(root.as_str())).map(|(k,v)|(k.clone(),v.clone())).collect::<serde_json::Map<_,_>>();
            if local.len()<2{continue}
            let mut copy=row.clone();copy["originals"]=Value::Object(local);rows.push(copy);
        }
        let mut graph=bridge.clone();graph["bridgeGroups"]=json!(rows);
        patch["crossOriginalRelationHypotheses"]=graph;
    }
    let analogy=&task["crossOriginalAnalogicalHypotheses"];
    if analogy["schema"]=="asterion.creator-cross-original-role-analogies/1"{
        let mut rows=Vec::new();
        for row in analogy["analogyGroups"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let local=row["examples"].as_array().into_iter().flatten().filter(|v|v["sourceRoot"].as_str().is_some_and(|r|roots.contains(r)))
                .cloned().collect::<Vec<_>>();
            if local.len()<2{continue}
            let mut copy=row.clone();copy["examples"]=json!(local);rows.push(copy);
        }
        let mut graph=analogy.clone();graph["analogyGroups"]=json!(rows);
        patch["crossOriginalAnalogicalHypotheses"]=graph;
    }
    let acoustic=&task["crossModalAcousticHypotheses"];
    if acoustic["schema"]=="asterion.creator-conditional-acoustic-relations/1"{
        let mut rows=Vec::new();
        for row in acoustic["comparisons"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if row["textSourceRoot"].as_str().is_none_or(|root|!roots.contains(root)){continue}
            let observations=row["observations"].as_array().into_iter().flatten().filter(|v|v["audioSourceRoot"].as_str().is_some_and(|root|roots.contains(root))).cloned().collect::<Vec<_>>();
            if observations.is_empty(){continue}
            let compatible=observations.iter().any(|r|r["comparison"]=="compatible-measured-relation");
            let opposite=observations.iter().any(|r|r["comparison"]=="opposite-measured-relation");
            let mut copy=row.clone();copy["observations"]=json!(observations);
            copy["state"]=json!(if compatible&&opposite{"conflicting-conditional-recordings"}else if compatible{"some-compatible-recordings"}
                else if opposite{"some-opposite-recordings"}else{"arithmetic-unresolved"});
            rows.push(copy);
        }
        let mut graph=acoustic.clone();graph["comparisons"]=json!(rows);
        patch["crossModalAcousticHypotheses"]=graph;
    }
    let spatial=&task["multimodalSpatialHypotheses"];
    if spatial["schema"]=="asterion.creator-multimodal-spatial-synthesis/1"{
        let mut rows=Vec::new();
        for row in spatial["relations"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if row["textSourceRoot"].as_str().is_none_or(|root|!roots.contains(root)){continue}
            let comparisons=row["imageComparisons"].as_array().into_iter().flatten().filter(|r|r["imageSourceRoot"].as_str().is_some_and(|root|roots.contains(root))).cloned().collect::<Vec<_>>();
            if comparisons.is_empty(){continue}
            let compatible=comparisons.iter().any(|r|r["comparison"]=="compatible-projection");
            let opposite=comparisons.iter().any(|r|r["comparison"]=="opposite-projection");
            let mut copy=row.clone();copy["imageComparisons"]=json!(comparisons);
            copy["state"]=json!(if compatible&&opposite{"conflicting-projections"}else if compatible{"some-compatible-projections"}else if opposite{"some-opposite-projections"}else{"unresolved-projections"});
            rows.push(copy);
        }
        let mut graph=spatial.clone();graph["relations"]=json!(rows);
        patch["multimodalSpatialHypotheses"]=graph;
    }
    Ok(patch)
}
fn affinity(task:&Value,index:&BTreeMap<&str,usize>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Link>>{
    let mut links=BTreeSet::new();
    if task["crossOriginalRelationHypotheses"]["schema"]=="asterion.creator-cross-original-relations/1"{
        for bridge in task["crossOriginalRelationHypotheses"]["bridgeGroups"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let Some(originals)=bridge["originals"].as_object()else{continue};
            let members=originals.keys().filter_map(|k|index.get(k.as_str()).copied()).collect::<BTreeSet<_>>();
            if members.len()>1{b.reserve(members.len()as u64*16+128)?;links.insert(members.into_iter().collect::<Vec<_>>());}
        }
    }
    if task["crossOriginalAnalogicalHypotheses"]["schema"]=="asterion.creator-cross-original-role-analogies/1"{
        for analogy in task["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let members=analogy["examples"].as_array().into_iter().flatten().filter_map(|row|row["sourceRoot"].as_str().and_then(|r|index.get(r)).copied()).collect::<BTreeSet<_>>();
            if members.len()>1{b.reserve(members.len()as u64*16+128)?;links.insert(members.into_iter().collect::<Vec<_>>());}
        }
    }
    if task["crossModalAcousticHypotheses"]["schema"]=="asterion.creator-conditional-acoustic-relations/1"{
        for relation in task["crossModalAcousticHypotheses"]["comparisons"].as_array().into_iter().flatten(){
            let Some(root)=relation["textSourceRoot"].as_str().and_then(|r|index.get(r)).copied()else{continue};
            for comparison in relation["observations"].as_array().into_iter().flatten(){
                b.charge(1,c)?;
                let Some(audio)=comparison["audioSourceRoot"].as_str().and_then(|r|index.get(r)).copied()else{continue};
                if root!=audio{b.reserve(160)?;links.insert(vec![root.min(audio),root.max(audio)]);}
            }
        }
    }
    if task["multimodalSpatialHypotheses"]["schema"]=="asterion.creator-multimodal-spatial-synthesis/1"{
        for relation in task["multimodalSpatialHypotheses"]["relations"].as_array().into_iter().flatten(){
            let Some(root)=relation["textSourceRoot"].as_str().and_then(|r|index.get(r)).copied()else{continue};
            for comparison in relation["imageComparisons"].as_array().into_iter().flatten(){
                b.charge(1,c)?;
                let Some(image)=comparison["imageSourceRoot"].as_str().and_then(|r|index.get(r)).copied()else{continue};
                if root!=image{b.reserve(160)?;links.insert(vec![root.min(image),root.max(image)]);}
            }
        }
    }
    Ok(links.into_iter().collect())
}
fn patch_task(base:&mut Value,patch:&Value){
    if let(Some(task),Some(fields))=(base["task"].as_object_mut(),patch.as_object()){
        for(k,v)in fields{task.insert(k.clone(),v.clone());}
    }
}
/// The retained group plan covers every original exactly once. Related
/// sources receive the same learned construction window where possible.
/// Actual group context is measured against the trained tokenizer, including
/// projected relation evidence. No literal or local source graph is elided.
pub(super) fn partition_relations(context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if trained==0{return Err("E_MODEL: actual acquired Creator context extent".into())}
    let Some(evidence)=context["task"]["evidence"].as_array()else{return partition(context,tokenizer,trained,b,c)};
    let mut index=BTreeMap::new();let mut ordered=Vec::new();
    for(i,row)in evidence.iter().enumerate(){
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|s|!s.is_empty())else{return partition(context,tokenizer,trained,b,c)};
        if index.insert(root,i).is_some(){return partition(context,tokenizer,trained,b,c)}
        ordered.push(root);
    }
    if evidence.len()<2{return partition(context,tokenizer,trained,b,c)}
    let links=affinity(&context["task"],&index,b,c)?;
    if links.is_empty(){return partition(context,tokenizer,trained,b,c)}
    let(full,counts)=full_measure(context,evidence,tokenizer,trained,b,c)?;
    let whole=||json!({"groups":[],"sourceRoots":ordered,"partitioned":false});
    if full<=trained{return Ok(whole())}
    let extent=crate::native_program::value_bytes(context,b.max_bytes,0)?;
    b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: relation-aware Creator partition")?)?;
    let mut base=context.clone();
    base["task"]["evidence"]=json!([]);
    patch_task(&mut base,&projected(&context["task"],&BTreeSet::new(),b,c)?);
    let common=token_count(&base,tokenizer,b,c)?;
    if common>=trained{return Ok(whole())}
    let available=trained-common;
    let mut membership=vec![Vec::new();evidence.len()];
    for(i,link)in links.iter().enumerate(){for &root in link{membership[root].push(i);}}
    let mut remaining=(0..evidence.len()).collect::<BTreeSet<_>>();
    let mut packed=Vec::<Vec<usize>>::new();
    while let Some(first)=remaining.pop_first(){
        b.charge(1,c)?;
        let mut group=vec![first];
        let mut used=counts[first].saturating_add(2);
        let mut visited_links=BTreeSet::new();
        let mut preferred=BTreeMap::<usize,usize>::new();
        let mut expand=vec![first];
        loop{
            // Hyperedge incidence avoids expanding every pair of a common
            // shared literal. The link is visited at most once per group.
            for root in expand.drain(..){
                for &id in &membership[root]{
                    b.charge(1,c)?;
                    if !visited_links.insert(id){continue}
                    for &peer in &links[id]{b.charge(1,c)?;if remaining.contains(&peer){let count=preferred.entry(peer).or_default();*count=count.saturating_add(1);}}
                }
            }
            let fits=|i:usize|used.saturating_add(counts[i]).saturating_add(2)<=available;
            b.charge(preferred.len()as u64+1,c)?;
            let next=preferred.iter().filter(|(i,_)|remaining.contains(*i)&&fits(**i)).max_by(|(a,p),(z,q)|p.cmp(q).then(z.cmp(a))).map(|(i,_)|*i)
                .or_else(||remaining.first().copied().filter(|i|fits(*i)));
            let Some(next)=next else{break};
            remaining.remove(&next);preferred.remove(&next);group.push(next);expand.push(next);used=used.saturating_add(counts[next]).saturating_add(2);
        }
        packed.push(group);
    }
    // Include exact graph token costs. If an otherwise promising group
    // overflows, split the last (least-preferred) source, not its literal.
    let mut groups=Vec::new();let mut pending=std::collections::VecDeque::from(packed);
    while let Some(mut group)=pending.pop_front(){
        b.charge(1,c)?;
        let members=group.iter().map(|i|ordered[*i]).collect::<BTreeSet<_>>();
        let mut patch=projected(&context["task"],&members,b,c)?;
        let mut sorted=group.clone();sorted.sort_unstable();
        let actual=sorted.iter().map(|i|evidence[*i].clone()).collect::<Vec<_>>();
        patch["evidence"]=json!(actual);
        let mut count=b.with_live_scope(|b|{
            let mut candidate=base.clone();patch_task(&mut candidate,&patch);
            token_count(&candidate,tokenizer,b,c)
        })?;
        if count>trained{
            // Optional derived relationships must never displace a complete source group.
            let mut optional=Vec::new();
            for (field,key) in [("crossOriginalAnalogicalHypotheses","analogyGroups"),("crossModalAcousticHypotheses","comparisons")]{
                if patch[field][key].as_array().is_some_and(|rows|!rows.is_empty()){
                    let rows=match patch[field][key].take(){Value::Array(rows)=>rows,_=>Vec::new()};
                    patch[field][key]=json!([]);
                    optional.push((field,key,rows));
                }
            }
            if !optional.is_empty(){
                count=b.with_live_scope(|b|{
                    let mut candidate=base.clone();patch_task(&mut candidate,&patch);token_count(&candidate,tokenizer,b,c)
                })?;
                if count<=trained{
                    for (field,key,rows) in optional{
                        for row in rows{
                            b.charge(1,c)?;patch[field][key].as_array_mut().unwrap().push(row);
                            let next=b.with_live_scope(|b|{
                                let mut candidate=base.clone();patch_task(&mut candidate,&patch);token_count(&candidate,tokenizer,b,c)
                            })?;
                            if next<=trained{count=next}else{patch[field][key].as_array_mut().unwrap().pop();}
                        }
                    }
                }
            }
        }
        if count>trained&&group.len()>1{
            let last=group.pop().unwrap();pending.push_front(vec![last]);pending.push_front(group);continue
        }
        groups.push(json!({"roots":sorted.iter().map(|i|ordered[*i]).collect::<Vec<_>>(),
            "taskPatch":patch,"actualContextTokenCount":count}));
    }
    if groups.len()<2{return Ok(whole())}
    Ok(json!({"groups":groups,"sourceRoots":ordered,"partitioned":true,"fullTokenCount":full,"trainedContextSlots":trained,
        "commonTokenCount":common,"exactObservationsPreserved":true,"relationAwarePartition":true,"crossPartitionEvidenceRetainedInFullGroundingContext":true}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn analogical_affinity_retains_only_actual_local_original_pairs()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let analogy=json!({"shapeDigest":"actual-shape","examples":[{"sourceRoot":"one"},{"sourceRoot":"three"},{"sourceRoot":"four"}]});
        let task=json!({"crossOriginalAnalogicalHypotheses":{"schema":"asterion.creator-cross-original-role-analogies/1","analogyGroups":[analogy]}});
        let index=BTreeMap::from([("one",0usize),("unrelated",1),("three",2),("four",3)]);
        assert_eq!(affinity(&task,&index,&mut b,&cancel)?,vec![vec![0,2,3]]);
        let local=projected(&task,&BTreeSet::from(["one","three"]),&mut b,&cancel)?;
        assert_eq!(local["crossOriginalAnalogicalHypotheses"]["analogyGroups"][0]["examples"],
            json!([{"sourceRoot":"one"},{"sourceRoot":"three"}]));
        let alone=projected(&task,&BTreeSet::from(["one","unrelated"]),&mut b,&cancel)?;
        assert_eq!(alone["crossOriginalAnalogicalHypotheses"]["analogyGroups"],json!([]));
        Ok(())
    }

    #[test]fn related_nonadjacent_originals_share_actual_learned_context_without_fabrication()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]});
        let a=json!({"root":"first","observation":"A".repeat(240)});
        let z=json!({"root":"last","observation":"Z".repeat(240)});
        let other=json!({"root":"other","observation":"B".repeat(240)});
        let item=json!({"literal":"anchor","originals":{"first":[{"exact":"a"}],"last":[{"exact":"z"}]},"sameEntityEstablished":false});
        let context=json!({"task":{"objective":{"identity":"unfamiliar world"},"evidence":[a,other,z],
            "crossOriginalRelationHypotheses":{"schema":"asterion.creator-cross-original-relations/1","bridgeGroups":[item]}}});
        let mut pair=context.clone();pair["task"]["evidence"]=json!([context["task"]["evidence"][0],context["task"]["evidence"][2]]);
        let trained=token_count(&pair,&tokenizer,&mut b,&c)?+4;
        let actual=partition_relations(&context,&tokenizer,trained,&mut b,&c)?;
        assert_eq!(actual["partitioned"],true);
        let groups=actual["groups"].as_array().unwrap();
        let related=groups.iter().find(|g|g["roots"]==json!(["first","last"])).unwrap();
        assert_eq!(related["taskPatch"]["crossOriginalRelationHypotheses"]["bridgeGroups"][0],item);
        let unrelated=groups.iter().find(|g|g["roots"]==json!(["other"])).unwrap();
        assert_eq!(unrelated["taskPatch"]["crossOriginalRelationHypotheses"]["bridgeGroups"],json!([]));
        assert_eq!(related["taskPatch"]["evidence"],pair["task"]["evidence"]);
        assert_eq!(actual["crossPartitionEvidenceRetainedInFullGroundingContext"],true);Ok(())
    }
}
