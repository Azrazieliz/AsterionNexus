//! Source-bound long-form E07 corrective reasoning. Keep temporal and
//! causal graphs separate; an explicit causal chain is not a claim of
//! direct causation or chronology. Attributed and hypothetical readings
//! remain untouched. No story fact is promoted to canonical truth.
use super::*;
#[path="native_writing_access_retake.rs"]mod access_retake;
#[path="native_writing_scoped_fact_retake.rs"]mod scoped_fact;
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
// A cycle may require two or more new relations before it contradicts
// an earlier event order. A per-edge prior-only check cannot discover
// it. Search the exact scoped union, remembering whether the path used
// both retained and current-only edges; leave prior-only/candidate-only
// loops to their own interpretation. Causation is deliberately excluded:
// a causal feedback loop does not itself imply impossible chronology.
fn mixed_reverse(prior:&Graph,current:&Graph,e:&Edge,b:&mut Budget<'_>)->Result<Option<Vec<(String,String,bool,Value)>>>{
    if e.1!="temporal"{return Ok(None)}
    let key=(e.0.clone(),e.1.clone());
    let old=prior.get(&key);let new=current.get(&key);
    if old.is_none()||new.is_none(){return Ok(None)}
    type Node=(String,u8);
    let start=(e.3.clone(),0u8);
    let mut previous=BTreeMap::<Node,Option<(Node,bool,Value)>>::from([(start.clone(),None)]);
    let mut queue=VecDeque::from([start]);let mut extent=0u64;
    while let Some(node)=queue.pop_front(){
        b.charge(1,0)?;
        if node.0==e.2&&node.1==3{
            let mut out=Vec::new();let mut at=node;
            while let Some((from,retained,anchor))=&previous[&at]{
                out.push((from.0.clone(),at.0.clone(),*retained,anchor.clone()));at=from.clone();
            }
            out.reverse();return Ok(Some(out));
        }
        // Once the reverse endpoint is reached, extra loops do not furnish
        // new evidence for that path.
        if node.0==e.2{continue}
        let mut next=BTreeMap::<&str,(bool,&Value)>::new();
        for (z,anchor) in old.and_then(|m|m.get(&node.0)).into_iter().flatten(){b.charge(1,0)?;next.insert(z,(true,anchor));}
        for (z,anchor) in new.and_then(|m|m.get(&node.0)).into_iter().flatten(){
            b.charge(1,0)?;
            if node.0==e.2&&z==&e.3{continue}
            // A repeated exact earlier relationship is prior evidence,
            // not two independent observations or a new edge.
            next.entry(z).or_insert((false,anchor));
        }
        for(z,(retained,anchor))in next{
            let target=(z.to_owned(),node.1|if retained{1}else{2});
            if previous.contains_key(&target){continue}
            extent=extent.checked_add(crate::native_program::value_bytes(anchor,b.limits.memory_bytes,0)?
                .saturating_add((node.0.len()+z.len())as u64+384)).filter(|n|*n<=b.limits.memory_bytes/3)
                .ok_or("E_RESOURCE_EXHAUSTED: exact mixed chronological path")?;
            previous.insert(target.clone(),Some((node.clone(),retained,anchor.clone())));queue.push_back(target);
        }
    }
    Ok(None)
}
fn claim_key(claim:&Value,b:&mut Budget<'_>)->Result<String>{operative::digest_metered("writing-causal-retake-claim/1",
    &json!({"atom":claim["atom"],"speaker":claim["speaker"],"commitment":claim["commitment"]}),&mut|n|b.charge(n,0))}
struct Reading{edges:BTreeSet<Edge>,graph:Graph,claims:BTreeMap<String,Value>,conflicts:BTreeMap<Edge,Vec<String>>,
    joint:BTreeMap<Edge,Vec<(String,String,bool,Value)>>}
fn reading(obs:&Value,prior:&Graph,b:&mut Budget<'_>)->Result<Reading>{reading_policy(obs,prior,false,b)}
fn reading_policy(obs:&Value,prior:&Graph,joint:bool,b:&mut Budget<'_>)->Result<Reading>{
    let mut out=Reading{edges:BTreeSet::new(),graph:Graph::new(),claims:BTreeMap::new(),conflicts:BTreeMap::new(),joint:BTreeMap::new()};let mut extent=0u64;
    for claim in obs["claims"].as_array().into_iter().flatten(){
        b.branch()?;let normalized=json!({"atom":claim["atom"],"speaker":claim["speaker"],"commitment":claim["commitment"]});
        extent=extent.checked_add(crate::native_program::value_bytes(&normalized,b.limits.memory_bytes,0)?.saturating_add(256))
            .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: actual complete candidate narrative reading")?;
        out.claims.insert(claim_key(claim,b)?,normalized);
        if let Some(e)=edge(claim){
            if !out.edges.insert(e.clone()){continue}
            let anchor=if joint{json!({"sourceLiteralSha256":obs["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"],"predicate":claim["atom"]["predicate"]})}else{Value::Null};
            insert(&mut out.graph,&e,anchor,b)?;
            if let Some(reverse)=path(prior,&e,true,b)?{
                // Only exclusive contrary source paths. A prior cycle or
                // mutually asserted order is a real ambiguity, not a fix.
                if path(prior,&e,false,b)?.is_none(){out.conflicts.insert(e,reverse);}
            }
        }
    }
    if joint{
        let mut retained=0u64;
        for e in &out.edges{
            if out.conflicts.contains_key(e)||path(prior,e,false,b)?.is_some()||path(prior,e,true,b)?.is_some(){continue}
            if let Some(reverse)=mixed_reverse(prior,&out.graph,e,b)?{
                for(a,z,_,anchor)in &reverse{
                    retained=retained.checked_add(crate::native_program::value_bytes(anchor,b.limits.memory_bytes,0)?
                        .saturating_add((a.len()+z.len())as u64+256)).filter(|n|*n<=b.limits.memory_bytes/3)
                        .ok_or("E_RESOURCE_EXHAUSTED: joint chronological conflict witnesses")?;
                }
                out.joint.insert(e.clone(),reverse);
            }
        }
    }
    Ok(out)
}
pub(super) struct Diagnosis{parser:Value,prior:Graph,current:Reading,pub feedback:Value,joint:bool,access:Option<(access_retake::Prior,access_retake::Conflicts)>,
    scoped:Option<(scoped_fact::Prior,scoped_fact::Conflicts)>}
pub(super) fn diagnose(row:&Value,carriage:&Value,joint:bool,access_enabled:bool,b:&mut Budget<'_>)->Result<Option<Diagnosis>>{
    diagnose_version(row,carriage,joint,access_enabled,false,None,b)
}
pub(super) fn diagnose_version(row:&Value,carriage:&Value,joint:bool,access_enabled:bool,scoped_enabled:bool,
    revised_source:Option<String>,b:&mut Budget<'_>)->Result<Option<Diagnosis>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["independentAcceptance"]!=false||carriage["canonicalWrite"]!=false{return Ok(None)}
    let literal=text(&row["value"],"text")?;
    let Some(observation)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Ok(None)};
    let parser=observation["parserProgramDigest"].clone();
    // A contextual owner revision uses the explicitly revised source as
    // the authority for the scoped comparator. Do not repair unrelated
    // causal paths against older narration merely because it was retained.
    let prior=if revised_source.is_some(){Graph::new()}else{prior_graph(carriage,&parser,b)?};
    let current=reading_policy(&observation,&prior,joint,b)?;
    let access=if access_enabled{
        let prior=access_retake::prior(carriage,&parser,b)?;
        let conflicts=access_retake::diagnose(&prior,&observation,b)?;
        Some((prior,conflicts))
    }else{None};
    let scoped=if scoped_enabled{
        let prior=scoped_fact::prior(carriage,&parser,revised_source,b)?;
        let conflicts=scoped_fact::diagnose(&prior,&observation,b)?;
        Some((prior,conflicts))
    }else{None};
    if current.conflicts.is_empty()&&current.joint.is_empty()&&access.as_ref().is_none_or(|(_,c)|c.is_empty())&&
        scoped.as_ref().is_none_or(|(_,c)|c.is_empty()){return Ok(None)}
    let mut conflicts=Vec::new();
    for(e,reverse)in &current.conflicts{
        let links=&prior[&(e.0.clone(),e.1.clone())];
        let anchors=reverse.windows(2).map(|p|json!({"from":p[0],"to":p[1],"source":links[&p[0]][&p[1]]})).collect::<Vec<_>>();
        conflicts.push(json!({"scope":e.0,"relationFamily":e.1,"candidateDirectedRelation":[e.2,e.3],
            "earlierAcquiredPath":anchors,"explicitCausalEdgesAreNotDirectTransitiveCause":true}));
    }
    let mut feedback=json!({"schema":"asterion.writing-scoped-causal-retake-diagnosis/1","currentLiteralSha256":sha_text(literal),
        "parserProgramDigest":parser,"opposingEarlierScopedRelations":conflicts,"intentionalPlotRevisionPossible":true,"canonicalContradictionEstablished":false});
    if joint{
        feedback["schema"]=json!("asterion.writing-scoped-causal-retake-diagnosis/2");
        feedback["jointTemporalConflicts"]=json!(current.joint.iter().map(|(e,reverse)|json!({
            "scope":e.0,"candidateDirectedRelation":[e.2,e.3],
            "opposingPath":reverse.iter().map(|(from,to,earlier,source)|json!({"from":from,"to":to,"earlierSource":earlier,"source":source})).collect::<Vec<_>>(),
            "atLeastOneEarlierAndOneNewEdge":true,"whichNewRelationIsIncorrectEstablished":false
        })).collect::<Vec<_>>());
    }
    if let Some((_,conflicts))=&access{
        feedback["schema"]=json!("asterion.writing-scoped-causal-retake-diagnosis/3");
        feedback["unexplainedCharacterAccessChanges"]=access_retake::feedback(conflicts);
    }
    if let Some((_,conflicts))=&scoped{
        feedback["schema"]=json!("asterion.writing-scoped-causal-retake-diagnosis/4");
        feedback["explicitSameTimeOrUniqueOccurrenceContradictions"]=scoped_fact::feedback(conflicts);
    }
    Ok(Some(Diagnosis{parser,prior,current,feedback,joint,access,scoped}))
}
/// Independent actual selected literal recheck; unavailable parser or
/// resource evidence is not a measured zero. Prior effective source
/// custody remains the same as the comparator used for actual selection.
pub(super) fn remaining_scoped(row:&Value,carriage:&Value,revision_anchor:Option<String>,b:&mut Budget<'_>)->Result<Option<usize>>{
    let literal=text(&row["value"],"text")?;
    let Some(observation)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Ok(None)};
    let prior=scoped_fact::prior(carriage,&observation["parserProgramDigest"],revision_anchor,b)?;
    Ok(Some(scoped_fact::diagnose(&prior,&observation,b)?.len()))
}
/// Keep the *complete* diagnosed invariants as the actual comparator; only
/// the acquired Writer's corrective context is focused on one exact witness.
pub(super) fn focused_feedback(d:&Diagnosis)->Value{
    let mut feedback=d.feedback.clone();
    let mut selected=false;
    // The existing v3 diagnosis order is deterministic. A focused procedure
    // addresses an exact access discrepancy before event order, then repeats
    // diagnosis on the selected actual draft. This is a strategy, not an
    // additional artistic or narrative score.
    let keys:&[&str]=if d.scoped.is_some(){&["explicitSameTimeOrUniqueOccurrenceContradictions","unexplainedCharacterAccessChanges","opposingEarlierScopedRelations","jointTemporalConflicts"]}
        else{&["unexplainedCharacterAccessChanges","opposingEarlierScopedRelations","jointTemporalConflicts"]};
    for &key in keys{
        if let Some(rows)=feedback[key].as_array_mut(){
            if selected{rows.clear();}
            else if !rows.is_empty(){rows.truncate(1);selected=true;}
        }
    }
    feedback["contextSelection"]=json!("single-exact-conflict/1");
    feedback["completeComparatorRetained"]=json!(true);
    feedback
}
/// Measure actual full final literal against the complete original v3
/// diagnosis and independently authored repaired control. The control's
/// new, acquired literal-backed claims are obligations only for this
/// enrolled case, not a generic story style or aesthetic evaluation.
pub(super) fn compare_control(d:&Diagnosis,row:&Value,control:&Value,b:&mut Budget<'_>)->Result<Value>{
    let literal=text(&row["value"],"text")?;
    let Some(obs)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Err("E_EVIDENCE: complete acquired retake reading unavailable".into())};
    let control_literal=text(&control["value"],"text")?;
    let Some(target)=compact_narrative_observation(control_literal,&control["semanticReadback"],b)?else{return Err("E_EVIDENCE: complete independent control reading unavailable".into())};
    if obs["parserProgramDigest"]!=d.parser||target["parserProgramDigest"]!=d.parser||obs["crossWindowSemanticContinuityUnverified"]==true||
        target["crossWindowSemanticContinuityUnverified"]==true{return Err("E_EVIDENCE: same full-literal acquired parser required".into())}
    let control_measurement=compare_observation(d,&target,b)?;
    if control_measurement["improved"]!=true{return Err("E_EVIDENCE: independent control does not retain the fixed causal/access invariants".into())}
    let actual=reading_policy(&obs,&d.prior,true,b)?;let desired=reading_policy(&target,&d.prior,true,b)?;
    let mut missing=Vec::new();
    for(key,claim) in desired.claims{
        b.branch()?;
        if d.current.claims.contains_key(&key){continue}
        let present=if let Some(e)=edge(&claim){
            if e.1=="temporal"{path(&actual.graph,&e,false,b)?.is_some()}else{actual.edges.contains(&e)}
        }else{actual.claims.get(&key)==Some(&claim)};
        if !present{missing.push(key);}
    }
    let mut report=compare_observation(d,&obs,b)?;
    report["missingControlClaims"]=json!(missing.len());
    report["controlObligationDigests"]=json!(missing);
    Ok(report)
}
pub(super) fn compare(d:&Diagnosis,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let unchanged=||json!({"improved":false,"state":"no-comparable-exact-acquired-reading"});
    let literal=text(&row["value"],"text")?;
    let Some(obs)=compact_narrative_observation(literal,&row["semanticReadback"],b)?else{return Ok(unchanged())};
    if obs["parserProgramDigest"]!=d.parser{return Ok(unchanged())}
    compare_observation(d,&obs,b)
}
fn compare_observation(d:&Diagnosis,obs:&Value,b:&mut Budget<'_>)->Result<Value>{
    let next=reading_policy(obs,&d.prior,d.joint,b)?;
    let mut missing=Vec::new();let mut opposing_unrelated=Vec::new();
    for(key,claim)in &d.current.claims{
        b.branch()?;
        if d.scoped.as_ref().is_some_and(|(_,c)|c.contains_key(key)){continue}
        if let Some(e)=edge(claim){if d.current.conflicts.contains_key(&e)||d.current.joint.contains_key(&e){continue}}
        if let Some(negative)=claim["atom"]["negative"].as_bool(){
            let mut contrary=claim.clone();contrary["atom"]["negative"]=json!(!negative);
            let digest=claim_key(&contrary,b)?;
            if !d.current.claims.contains_key(&digest)&&next.claims.get(&digest)==Some(&contrary){opposing_unrelated.push(digest);}
        }
        if let Some(e)=edge(claim){if next.edges.contains(&e){continue}}
        if next.claims.get(key)!=Some(claim){missing.push(key.clone());}
    }
    let newly_opposing=next.conflicts.keys().filter(|e|!d.current.conflicts.contains_key(*e)).count();
    let newly_joint=next.joint.keys().filter(|e|!d.current.joint.contains_key(*e)).count();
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
    // If a joint path disappears because a different implicated edge was
    // corrected, the remaining exact claim need not itself be reversed.
    // Every removed implicated claim must have an explicit contrary temporal
    // path in the actual revised prose. Merely deleting one cycle edge is
    // not demonstrated improvement.
    for e in d.current.joint.keys(){
        if next.edges.contains(e){continue}
        if path(&next.graph,e,true,b)?.is_some()&&!next.joint.contains_key(e){repaired+=1}
        else{unsupported_removal+=1}
    }
    let mut initial_count=d.current.conflicts.len()+d.current.joint.len();
    let mut next_count=next.conflicts.len()+next.joint.len();
    let mut newly_access=0;let mut unsupported_access=0;
    let access_comparison=if let Some((prior,initial))=&d.access{
        let comparison=access_retake::compare(prior,initial,obs,b)?;
        initial_count+=initial.len();next_count+=comparison.remaining;
        repaired+=comparison.repaired;unsupported_access=comparison.unsupported_removal;
        newly_access=comparison.newly_unexplained;
        Some((initial.len(),comparison))
    }else{None};
    let mut newly_scoped=0;let mut unsupported_scoped=0;
    let scoped_comparison=if let Some((prior,initial))=&d.scoped{
        let comparison=scoped_fact::compare(prior,initial,obs,b)?;
        initial_count+=initial.len();next_count+=comparison.remaining;repaired+=comparison.repaired;
        newly_scoped=comparison.newly_opposing;unsupported_scoped=comparison.unsupported_removal;
        Some((initial.len(),comparison))
    }else{None};
    let mut result=json!({"improved":repaired>0&&newly_opposing==0&&newly_joint==0&&newly_access==0&&newly_scoped==0&&missing.is_empty()&&opposing_unrelated.is_empty()&&unsupported_removal==0&&unsupported_access==0&&unsupported_scoped==0&&next_count<initial_count,
        "initialOpposingRelations":d.current.conflicts.len(),"remainingOpposingRelations":next.conflicts.len(),"explicitlyRepaired":repaired,
        "unverifiedRemovedRelations":unsupported_removal,"newOpposingRelations":newly_opposing,"missingUnrelatedClaimDigests":missing,"newlyNegatedUnrelatedClaimDigests":opposing_unrelated,
        "causalOrderDoesNotEstablishChronology":true,"canonicalTruthEstablished":false,"qualityAccepted":false});
    if d.joint{
        result["initialJointTemporalRelations"]=json!(d.current.joint.len());
        result["remainingJointTemporalRelations"]=json!(next.joint.len());
        result["newJointTemporalRelations"]=json!(newly_joint);
    }
    if let Some((initial,comparison))=access_comparison{
        result["initialUnexplainedAccessChanges"]=json!(initial);
        result["remainingUnexplainedAccessChanges"]=json!(comparison.remaining);
        result["newUnexplainedAccessChanges"]=json!(comparison.newly_unexplained);
        result["explicitlyExplainedAccessChanges"]=json!(comparison.repaired);
        result["unverifiedRemovedAccessChanges"]=json!(comparison.unsupported_removal);
        result["characterAccessChangeReversalAccepted"]=json!(false);
    }
    if let Some((initial,comparison))=scoped_comparison{
        result["initialExplicitScopedContradictions"]=json!(initial);
        result["remainingExplicitScopedContradictions"]=json!(comparison.remaining);
        result["newExplicitScopedContradictions"]=json!(comparison.newly_opposing);
        result["explicitlyRepairedScopedContradictions"]=json!(comparison.repaired);
        result["unverifiedRemovedScopedContradictions"]=json!(comparison.unsupported_removal);
        result["untimedStatePersistenceOrEventUniquenessAssumed"]=json!(false);
    }
    Ok(result)
}


#[cfg(test)]mod tests{
    use super::*;
    #[test]fn ordinary_v3_retake_uses_exact_readback_to_preserve_plot_and_explain_access()->Result<()>{
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let parser="a".repeat(64);
        let atom=|predicate:&str,negative:bool|json!({"predicate":predicate,"scope":"observatory","negative":negative,
            "arguments":[{"entity":"Ila","type":"character"},{"entity":"the hidden stair","type":"object"}]});
        let before="Ila did not know of the hidden stair.";
        let prior_claim=json!({"atom":atom("knows",true),"commitment":"asserted","speaker":null,
            "span":[0,before.chars().count()],"spanSha256":format!("{:x}",Sha256::digest(before.as_bytes()))});
        let q=json!({"mode":"continue","sectionOrdinal":2,"opening":before,"previous":before,"manuscriptSemantic":[
            {"section":1,"observation":{"schema":"asterion.writing-narrative-observation/1","literalSha256":sha_text(before),
                "parserProgramDigest":parser,"canonicalWrite":false,"independentAcceptance":false,"claims":[prior_claim]}}]});
        let carriage=narrative_carriage(&q,&mut b)?.unwrap();
        let draft="Ila knew the hidden stair. Dawn approached.";
        let build_row=|literal:&str,clauses:Vec<(Value,&str,&str,Value)>|{
            let claims=clauses.into_iter().map(|(a,part,commitment,speaker)|{
                let byte=literal.find(part).unwrap();
                let start=literal[..byte].chars().count();
                json!({"claim":a,"literal":{"commitment":commitment,"speaker":speaker,
                    "span":{"start":start,"end":start+part.chars().count(),"text":part}}})
            }).collect::<Vec<_>>();
            json!({"value":{"text":literal},"semanticReadback":{"observerExecuted":true,"boundedSearch":{"truncated":false},
                "literalSha256":sha_text(literal),"parserProgramDigest":parser,"readings":[{"check":{"completeLiteralCoverage":true,"claims":claims}}]}})
        };
        let dawn=json!({"predicate":"approaches","scope":"observatory","negative":false,
            "arguments":[{"type":"event","entity":"dawn"}]});
        let first=build_row(draft,vec![(atom("knows",false),"Ila knew the hidden stair.","asserted",Value::Null),
            (dawn.clone(),"Dawn approached.","asserted",Value::Null)]);
        assert!(diagnose(&first,&carriage,true,false,&mut b)?.is_none()); // exact old replay behavior
        let diagnosis=diagnose(&first,&carriage,true,true,&mut b)?.unwrap();
        assert_eq!(diagnosis.feedback["schema"],"asterion.writing-scoped-causal-retake-diagnosis/3");
        assert_eq!(diagnosis.feedback["unexplainedCharacterAccessChanges"][0]["earlierSource"]["sourceLiteralSha256"],sha_text(before));
        let next="Ila discovered the hidden stair. Ila knew the hidden stair. Dawn approached.";
        let preserved=vec![(atom("discovers",false),"Ila discovered the hidden stair.","asserted",Value::Null),
            (atom("knows",false),"Ila knew the hidden stair.","asserted",Value::Null),
            (dawn,"Dawn approached.","asserted",Value::Null)];
        assert_eq!(compare(&diagnosis,&build_row(next,preserved.clone()),&mut b)?["improved"],true);
        assert_eq!(compare(&diagnosis,&build_row(next,preserved[..2].to_vec()),&mut b)?["improved"],false);
        let mut quote=preserved;quote[0].2="quoted";quote[0].3=json!("the guard");
        assert_eq!(compare(&diagnosis,&build_row(next,quote),&mut b)?["improved"],false);
        Ok(())
    }
    #[test]fn jointly_opposing_temporal_path_requires_explicit_correction_and_preserves_other_edges()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let claim=|predicate:&str,a:&str,z:&str,scope:&str|json!({"atom":{"predicate":predicate,"arguments":[
            {"type":"event","entity":a},{"type":"event","entity":z}],"scope":scope,"negative":false},
            "commitment":"asserted","speaker":null,"span":[0,8],"spanSha256":"exact-span"});
        let ab=claim("before","A","B","city");let bc=claim("before","B","C","city");
        let ca=claim("before","C","A","city");let ba_causal=claim("causes","B","A","city");
        let quote=claim("before","B","A","dream");
        let current=json!({"literalSha256":"draft","claims":[bc,ca,ba_causal,quote]});
        let prior=json!({"sources":[{"section":1,"parserProgramDigest":"same","literalSha256":"earlier","claims":[ab]}]});
        let graph=prior_graph(&prior,&json!("same"),&mut b)?;
        let legacy=reading_policy(&current,&graph,false,&mut b)?;
        assert!(legacy.conflicts.is_empty()&&legacy.joint.is_empty());
        let next=reading_policy(&current,&graph,true,&mut b)?;
        assert!(next.conflicts.is_empty());
        assert_eq!(next.joint.len(),2);
        for path in next.joint.values(){assert!(path.iter().any(|(_,_,earlier,a)|*earlier&&a["sourceLiteralSha256"]=="earlier"));
            assert!(path.iter().any(|(_,_,earlier,a)|!*earlier&&a["sourceLiteralSha256"]=="draft"));}
        let d=Diagnosis{parser:json!("same"),prior:graph,current:next,feedback:Value::Null,joint:true,access:None,scoped:None};
        let corrected=claim("before","A","C","city");
        assert_eq!(compare_observation(&d,&json!({"claims":[bc,ba_causal,quote]}),&mut b)?["improved"],false);
        assert_eq!(compare_observation(&d,&json!({"claims":[corrected,bc,quote]}),&mut b)?["improved"],false);
        let obs=json!({"claims":[corrected,bc,quote,ba_causal]});
        let repaired=compare_observation(&d,&obs,&mut b)?;
        assert_eq!(repaired["improved"],true);
        assert_eq!(repaired["remainingJointTemporalRelations"],0);
        assert_eq!(repaired["explicitlyRepaired"],1);
        Ok(())
    }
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
        let d=Diagnosis{parser:json!("same"),prior:graph,current,feedback:Value::Null,joint:false,access:None,scoped:None};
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
