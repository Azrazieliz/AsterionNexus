//! Enact exact reopened written K02 policies during ordinary E07 writing.
//! Only observed textual facts and owner-selected creative context are
//! measured. A rule with unobserved meaning remains unknown, and a draft is
//! never automatically vetoed or assigned artistic quality.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use unicode_segmentation::UnicodeSegmentation;

struct Policy<'a>{row:&'a Value,policy:&'a Value,source:&'a str}
fn digest(s:&str)->String{format!("{:x}",Sha256::digest(s.as_bytes()))}
fn policies<'a>(q:&'a Value,b:&mut Budget<'_>)->Result<Vec<Policy<'a>>>{
    let Some(rows)=q.get("knowledge")else{return Ok(Vec::new());};
    let rows=rows.as_array().ok_or("E_TYPE: exact Writing Knowledge roster")?;
    let mut ids=BTreeSet::new();let mut result=Vec::new();
    for row in rows{
        b.branch()?;let Some(policy)=row.get("writtenPolicy")else{continue;};
        let namespace=operative::field(row,"namespace")?;
        if row["profile"]!="K02"||!ids.insert(namespace){return Err("E_SCOPE: exact independent written Methodology".into());}
        for key in ["revision","sha256","manifestChunk","writtenSourceSha256"]{
            let value=operative::field(row,key)?;
            if value.len()!=64||!value.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)){
                return Err("E_INTEGRITY: exact written Methodology source pin".into());
            }
        }
        let source=operative::field(policy,"source")?;b.charge(source.len()as u64,0)?;
        if row["writtenSourceSha256"]!=digest(source){return Err("E_INTEGRITY: actual written Methodology source changed".into());}
        result.push(Policy{row,policy,source});
    }Ok(result)
}
pub(super) fn case(q:&Value)->Result<Value>{
    let mut actual=json!({"mode":q["mode"]});
    if let Some(context)=q.get("writingContext"){
        if !context.is_object(){return Err("E_TYPE: actual Writing context".into());}
        for key in ["kind","phase"]{if let Some(value)=context.get(key){
            let text=value.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: observed Writing context label")?;
            actual[key]=json!(text);
        }}
        for key in ["sectionOrdinal","sections"]{if let Some(value)=context.get(key){
            actual[key]=json!(value.as_u64().filter(|v|*v>0).ok_or("E_RANGE: actual Writing section context")?);
        }}
        if actual["sectionOrdinal"].as_u64().zip(actual["sections"].as_u64()).is_some_and(|(i,n)|i>n){return Err("E_RANGE: Writing section exceeds its plan".into());}
        if let Some(genres)=context.get("genres"){
            let rows=genres.as_array().ok_or("E_TYPE: owner-selected Writing genres")?;
            let mut selected=BTreeMap::new();for row in rows{
                let name=row.as_str().filter(|v|!v.trim().is_empty()).ok_or("E_TYPE: owner genre")?;
                selected.insert(name,true);
            }
            actual["genres"]=genres.clone();actual["genreFlags"]=json!(selected);actual["genreCount"]=json!(rows.len());
        }
    }
    Ok(json!({"writing":actual}))
}
pub(super) fn metrics(text:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge((text.len()as u64).checked_mul(12).ok_or("E_LIMIT: actual Writing observation work")?,0)?;
    let mut lines=0usize;let mut nonempty=0usize;let mut paragraphs=0usize;let mut inside=false;
    for line in text.lines(){
        b.check()?;lines+=1;
        if line.trim().is_empty(){inside=false;}else{nonempty+=1;if !inside{paragraphs+=1;inside=true;}}
    }
    let count= text.unicode_words().count();
    Ok(json!({"utf8Bytes":text.len(),"unicodeScalars":text.chars().count(),"graphemes":text.graphemes(true).count(),
        "wordCount":count,"lineCount":lines,"nonemptyLines":nonempty,"paragraphCount":paragraphs,
        "lineBreakCount":text.bytes().filter(|&v|v==b'\n').count()}))
}
/// Reconstruct the consumer's independently observable literal facts from
/// its exact retained UTF-8 bytes. The separately opened K02 evaluator
/// receives these actual metrics instead of the generator's own claims.
pub(super) fn retained_literal_arguments(q:&Value,literal:&str,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if !matches!(q["mode"].as_str(),Some("open"|"continue"|"revise"|"revise-context")){return Err("E_TYPE: actual retained Writing mode".into())}
    let case=case(q)?;
    if !matches!(case["writing"]["phase"].as_str(),Some("production"|"revision")){return Err("E_EVIDENCE: actual production section required".into())}
    let resident=(literal.len()as u64).checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained literal observation workspace")?;
    if resident>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact retained literal bytes".into())}
    let facts=metrics(literal,b)?;
    let native=json!({"writing":{"text":literal,"metrics":facts},"text":literal,"wordCount":facts["wordCount"],
        "lineCount":facts["lineCount"],"paragraphCount":facts["paragraphCount"]});
    Ok((json!({"native":native,"context":case}),facts))
}
fn known_native(path:&str)->bool{
    matches!(path,"/writing/text"|"/text"|"/writing/metrics/utf8Bytes"|"/writing/metrics/unicodeScalars"|
        "/writing/metrics/graphemes"|"/writing/metrics/wordCount"|"/writing/metrics/lineCount"|
        "/writing/metrics/nonemptyLines"|"/writing/metrics/paragraphCount"|"/writing/metrics/lineBreakCount"|
        "/wordCount"|"/lineCount"|"/paragraphCount")
}
fn known_case(path:&str)->bool{
    matches!(path,"/writing/mode"|"/writing/kind"|"/writing/phase"|"/writing/sectionOrdinal"|"/writing/sections"|"/writing/genreCount")||
        path.starts_with("/writing/genreFlags/")||path.starts_with("/writing/genres/")
}
fn relevant(value:&Value,b:&mut Budget<'_>)->Result<bool>{
    b.charge(1,0)?;
    match value{
        Value::Object(rows)=>{
            if let Some(path)=value["path"].as_str(){
                if match value["from"].as_str(){Some("native")=>known_native(path),Some("case")=>known_case(path),_=>false}{return Ok(true);}
            }
            for child in rows.values(){if relevant(child,b)?{return Ok(true);}}Ok(false)
        },
        Value::Array(rows)=>{for child in rows{if relevant(child,b)?{return Ok(true);}}Ok(false)},
        _=>Ok(false)
    }
}
// Explicitly authored writing facts are useful creative intentions even
// when neither the literal evaluator nor the acquired parser can measure
// them. Do not infer their truth or count them as verified constraints.
fn authored_writing_operand(value:&Value,b:&mut Budget<'_>)->Result<bool>{
    b.charge(1,0)?;
    match value{
        Value::Object(rows)=>{
            if value["from"]=="native"&&value["path"].as_str().is_some_and(|p|p.starts_with("/writing/")){return Ok(true)}
            for child in rows.values(){if authored_writing_operand(child,b)?{return Ok(true)}}Ok(false)
        },
        Value::Array(rows)=>{for child in rows{if authored_writing_operand(child,b)?{return Ok(true)}}Ok(false)},
        _=>Ok(false)
    }
}
fn procedure_edges(condition:&Value,rule:&str,edges:&mut BTreeMap<String,BTreeSet<(String,String,String)>>,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;
    if let Some(children)=condition["all"].as_array(){for child in children{procedure_edges(child,rule,edges,b)?;}return Ok(())}
    let Some(procedure)=condition.get("procedure")else{return Ok(())};
    if procedure["trace"]["from"]!="native"{return Ok(())}
    let(Some(path),Some(before),Some(after))=(procedure["trace"]["path"].as_str(),procedure["before"].as_str(),procedure["after"].as_str())else{return Ok(())};
    if path.starts_with("/writing/")&&!before.is_empty()&&!after.is_empty(){
        b.charge((path.len()+before.len()+after.len()+rule.len())as u64,0)?;
        edges.entry(path.to_owned()).or_default().insert((before.to_owned(),after.to_owned(),rule.to_owned()));
    }Ok(())
}
fn procedure_plan(edges:BTreeMap<String,BTreeSet<(String,String,String)>>,composition:bool,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut plans=Vec::new();
    for(path,rows)in edges{
        let mut incoming=BTreeMap::<String,usize>::new();let mut outgoing=BTreeMap::<String,BTreeSet<String>>::new();
        for(a,z,_)in &rows{
            b.charge(1,0)?;incoming.entry(a.clone()).or_default();incoming.entry(z.clone()).or_default();
            if outgoing.entry(a.clone()).or_default().insert(z.clone()){*incoming.get_mut(z).unwrap()+=1;}
        }
        let mut ready=incoming.iter().filter(|(_,n)|**n==0).map(|(id,_)|id.clone()).collect::<BTreeSet<_>>();
        let mut layers=Vec::new();let mut covered=0;
        while !ready.is_empty(){
            let stage=std::mem::take(&mut ready);covered+=stage.len();
            for node in &stage{for dest in outgoing.get(node).into_iter().flatten(){
                b.charge(1,0)?;let n=incoming.get_mut(dest).unwrap();*n-=1;if *n==0{ready.insert(dest.clone());}
            }}
            layers.push(stage);
        }
        // A cyclic or contradictory author graph does not establish order.
        let coherent=covered==incoming.len();
        if coherent||composition{
            let mut result=json!({"tracePath":path,"parallelFrontiers":if coherent{json!(layers)}else{Value::Null},
                "strictEdges":rows.into_iter().map(|(a,z,r)|json!({"before":a,"after":z,"rule":r})).collect::<Vec<_>>(),
                "independentAcceptance":false});
            if composition{
                result["state"]=json!(if coherent{"coherent-composed-authored-order"}else{"unresolved-composed-authored-order"});
                result["cycleOrBlockedSteps"]=json!(incoming.into_iter().filter(|(_,n)|*n>0).map(|(id,_)|id).collect::<Vec<_>>());
                result["noPolicyPrecedenceInferred"]=json!(true);
            }
            plans.push(result);
        }
    }Ok(plans)
}
fn exact_intent_span(source:&str,span:&Value,expected:&str)->bool{
    let Some(pair)=span.as_array().filter(|a|a.len()==2)else{return false};
    let(Some(start),Some(end))=(pair[0].as_u64().and_then(|n|usize::try_from(n).ok()),pair[1].as_u64().and_then(|n|usize::try_from(n).ok()))else{return false};
    start<end&&source.get(start..end)==Some(expected)
}
/// Reconstruct source-derived procedure guidance from exact authored byte
/// spans, not from an accepted model assertion or a guessed rule. A direct
/// source interpretation remains provisional even with exact source bytes.
fn acquired_procedure_intent(policy:&Policy<'_>,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let report=&policy.row["authoredProcedureIntent"];
    if report["schema"]!="asterion.creator-authored-procedure-synthesis/2"||report["sourceRoot"]!=policy.row["writtenSourceSha256"]||
        report["canonicalTruth"]!=false||report["independentlyAccepted"]!=false{return Ok(vec![])}
    let mut result=Vec::new();
    for procedure in report["procedures"].as_array().into_iter().flatten(){
        b.branch()?;
        let Some(name)=procedure["procedure"].as_str()else{continue};
        let anchor=&procedure["procedureSourceSpan"];
        if !exact_intent_span(policy.source,anchor,name){continue}
        let read=|ordering:&Value,guard:Option<(&str,&Value)>,b:&mut Budget<'_>|->Result<Option<Value>>{
            let Some(edges)=ordering["strictEdges"].as_array()else{return Ok(None)};
            let mut proof=BTreeSet::new();
            for edge in edges{
                b.branch()?;
                let(Some(before),Some(after))=(edge["before"].as_str(),edge["after"].as_str())else{return Ok(None)};
                let witness=&edge["sourceWitness"];
                if witness["sourceRoot"]!=report["sourceRoot"]||witness["procedureSpan"]!=*anchor||
                    !exact_intent_span(policy.source,&witness["beforeSpan"],before)||!exact_intent_span(policy.source,&witness["afterSpan"],after){
                    return Ok(None)
                }
                if let Some(span)=witness.get("conditionSpan"){
                    if guard.is_none_or(|(condition,expected)|span!=expected||!exact_intent_span(policy.source,span,condition)){return Ok(None)}
                }
                let provenance=serde_json::to_string(&json!({"sourceRoot":report["sourceRoot"],"beforeSpan":witness["beforeSpan"],"afterSpan":witness["afterSpan"]}))?;
                proof.insert((before.to_owned(),after.to_owned(),provenance));
            }
            if proof.is_empty(){return Ok(None)}
            let path=format!("acquired-source-procedure/{name}");
            let mut plan=procedure_plan(BTreeMap::from([(path,proof)]),true,b)?;
            Ok(plan.pop())
        };
        let unconditional=read(&procedure["ordering"],None,b)?;
        let mut conditional=Vec::new();
        for case in procedure["conditionalOrdering"].as_array().into_iter().flatten(){
            b.branch()?;
            let Some(condition)=case["condition"].as_str()else{continue};
            let span=&case["conditionSourceSpan"];
            if !exact_intent_span(policy.source,span,condition){continue}
            if let Some(plan)=read(&case["orderingIfApplicable"],Some((condition,span)),b)?{
                conditional.push(json!({"condition":condition,"caseSourceSpan":span,"ifApplicable":plan,"applicabilityEstablished":false}));
            }
        }
        if unconditional.is_some()||!conditional.is_empty(){
            result.push(json!({"procedure":name,"procedureSourceSpan":anchor,"sourceRoot":report["sourceRoot"],
                "unconditionalOrder":unconditional,"conditionalOrders":conditional,"conditionsExhaustive":false,
                "conditionsMutuallyExclusive":false,"independentAcceptance":false}));
        }
    }
    Ok(result)
}
/// Actual complete source spans only. Preserve the owner's full brief and
/// selected continuity before trying Methodology guidance; never chop a
/// rule or assume an unrelated technical policy is a writing instruction.
pub(super) fn condition_capture(q:&Value,base:String,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let policies=policies(q,b)?;if policies.is_empty(){return Ok((base,Value::Null));}
    let case=case(q)?;
    let mut capture=base;let mut receipts=Vec::new();let mut added=BTreeSet::<(&str,usize,usize)>::new();
    let outline=case["writing"]["phase"]=="outline";
    let source_intent=matches!(q["methodologyAdaptiveRevision"].as_str(),Some("native-verified/5"|"native-verified/6"|"native-verified/7"));
    let compose=source_intent||q["methodologyAdaptiveRevision"]=="native-verified/4";
    let intent=compose||q["methodologyAdaptiveRevision"]=="native-verified/3";
    let mut shared_edges=BTreeMap::new();
    for policy in &policies{
        // Re-use the exact authored byte-span evaluator with only known
        // case observations. Case exemptions are not instructions.
        let prior=crate::knowledge_native::evaluate_written_policy(policy.policy,&case,&Value::Null,b)?;
        let rows=policy.policy["rules"].as_array().ok_or("E_TYPE: exact written rules")?;
        let statuses=prior["trace"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_INTEGRITY: written Methodology trace")?;
        let mut ordered=rows.iter().zip(statuses).collect::<Vec<_>>();
        if intent{ordered.sort_by_key(|(row,_)|if row["kind"]=="constraint"{0}else{1});}
        let mut edges=BTreeMap::new();
        for (row,status) in ordered{
            b.branch()?;
            let rule=operative::field(row,"id")?;
            if status["rule"]!=rule{return Err("E_INTEGRITY: written Methodology rule trace shifted".into());}
            let mut state="no-observed-writing-operand";
            let relevant=relevant(&row["condition"],b)?;
            let qualitative=intent&&!relevant&&authored_writing_operand(&row["condition"],b)?;
            let start=usize::try_from(row["span"]["startByte"].as_u64().ok_or("E_EVIDENCE: exact Methodology rule byte start")?)?;
            let end=usize::try_from(row["span"]["endByte"].as_u64().ok_or("E_EVIDENCE: exact Methodology rule byte end")?)?;
            let span=policy.source.get(start..end).ok_or("E_EVIDENCE: exact Methodology rule source span")?;
            if outline{state="deferred-to-actual-manuscript";}
            else if status["status"]=="exempt"{state="authored-case-exemption";}
            else if relevant||qualitative{
                let source=operative::field(policy.row,"writtenSourceSha256")?;
                if added.contains(&(source,start,end)){state=if qualitative{"already-conditioned-authored-intent-unmeasured"}else{"already-conditioned-exact-span"};}
                else{
                    let separator="\nSelected authored Methodology:\n";
                    let extent=capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(span.len())).ok_or("E_LIMIT: exact writing guidance bytes")?;
                    if extent as u64>b.limits.memory_bytes{state="actual-context-capacity-pending";}
                    else{
                        let mut candidate=String::with_capacity(extent);candidate.push_str(&capture);candidate.push_str(separator);candidate.push_str(span);
                        if fits(&candidate,b)?{capture=candidate;added.insert((source,start,end));state=if qualitative{"conditioned-authored-intent-unmeasured"}else{"conditioned-exact-source-span"};}
                        else{state="actual-context-capacity-pending";}
                    }
                }
            }
            if intent&&state.contains("conditioned")&&row["kind"]=="constraint"&&row.get("exceptions").is_none(){
                if compose{
                    // The exact native trace path is the common operative
                    // interface. Retain distinct signed law owners even when
                    // independently authored steps share the same names.
                    let source=serde_json::to_string(&json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"rule":rule}))?;
                    procedure_edges(&row["condition"],&source,&mut shared_edges,b)?;
                }else{procedure_edges(&row["condition"],rule,&mut edges,b)?;}
            }
            receipts.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"sha256":policy.row["sha256"],
                "sourceSha256":policy.row["writtenSourceSha256"],"rule":rule,"span":row["span"],"spanSha256":digest(span),"state":state}));
        }
        if intent&&!compose{
            let plan=procedure_plan(edges,false,b)?;
            if !plan.is_empty(){
                let wire=serde_json::to_string(&plan)?;
                let separator="\nAuthored writing procedure (only strictEdges prescribe order; frontiers are scheduling groups):\n";
                if capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
                    let candidate=format!("{capture}{separator}{wire}");
                    if fits(&candidate,b)?{capture=candidate;}
                }
            }
        }
    }
    if compose{
        let plan=procedure_plan(shared_edges,true,b)?;
        if !plan.is_empty(){
            let wire=serde_json::to_string(&plan)?;
            let separator="\nCombined selected Methodology procedures on the same exact native trace path. Only strictEdges prescribe order; unresolved-composed-authored-order is a conflict to clarify or handle narratively, never an invented priority or mandatory sequence:\n";
            if capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
                let candidate=format!("{capture}{separator}{wire}");
                if fits(&candidate,b)?{capture=candidate;}
            }
        }
    }
    if source_intent&&!outline{
        for policy in &policies{
            if policy.row["authoredProcedureIntent"]["schema"]=="asterion.creator-authored-procedure-synthesis/3"{
                // Actual task facts come from ordinary Writing, not a
                // guessed branch label. Reuse the same native K02 scheduler
                // as its file-owned operation. Nothing marks a step complete.
                let mut facts=case["writing"].clone();
                if let Some(genres)=facts.get("genres").cloned(){facts["genre"]=genres;}
                let result=crate::native_program::methodology_procedure::plan(policy.source,&policy.row["authoredProcedureIntent"],
                    &facts,&json!([]),b)?;
                let plans=result["procedures"].as_array().ok_or("E_INTEGRITY: actual Methodology procedure plan")?;
                for plan in plans{
                    b.branch()?;
                    // The active graph and unresolved conditions are
                    // actual task guidance; no requirement is inferred
                    // from document order and no score is fabricated.
                    let guidance=json!({"procedure":plan["procedure"],"strictEdges":plan["strictEdges"],
                        "scheduleFrontiers":plan["scheduleFrontiers"],"readyUnderKnownFacts":plan["readyUnderKnownFacts"],
                        "blockedByUnconfirmedPredecessors":plan["blockedByUnconfirmedPredecessors"],
                        "conditionStates":plan["conditionStates"],"unresolvedConditions":plan["unresolvedConditions"],
                        "cycleOrDependentSteps":plan["cycleOrDependentSteps"],"executionEstablished":false});
                    let wire=serde_json::to_string(&guidance)?;
                    let separator="\nSelected Methodology procedure planned from this actual task context. Respect active edges where relevant; unknown conditions and unconfirmed execution remain open:\n";
                    let extent=capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(wire.len()))
                        .ok_or("E_LIMIT: actual Methodology procedure guidance")?;
                    let mut conditioned=false;
                    if extent as u64<=b.limits.memory_bytes{
                        let candidate=format!("{capture}{separator}{wire}");
                        if fits(&candidate,b)?{capture=candidate;conditioned=true;}
                    }
                    receipts.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"sha256":policy.row["sha256"],
                        "sourceSha256":policy.row["writtenSourceSha256"],"procedureSourceSpan":plan["procedureSourceSpan"],
                        "procedurePlanDigest":operative::digest_metered("writing-actual-methodology-procedure/1",plan,&mut|n|b.charge(n,0))?,
                        "state":if conditioned{"conditioned-actual-context-procedure"}else{"actual-context-capacity-pending"},
                        "executionEstablished":false}));
                }
                continue;
            }
            let plans=acquired_procedure_intent(policy,b)?;
            if !plans.is_empty(){
                let wire=serde_json::to_string(&plans)?;
                let separator="\nSelected Methodology's acquired conditional procedure interpretation, provisional and source-bound. Apply only a relevant condition; the owner direction and authored rule law remain primary. No case exclusivity or compulsory inferred order:\n";
                if capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(wire.len())).is_some_and(|n|n as u64<=b.limits.memory_bytes){
                    let candidate=format!("{capture}{separator}{wire}");
                    if fits(&candidate,b)?{capture=candidate;}
                }
            }
        }
    }
    Ok((capture,json!(receipts)))
}
/// Native actual-output measurements and exact source-anchored rule trace.
/// The source policy itself was reopened from the selected signed K02 by
/// the host. This is the same native evaluator used by its ordinary
/// written Laboratory operation, not a second learned interpretation.
pub(super) fn evaluate_output(q:&Value,literal:&str,guidance:Value,b:&mut Budget<'_>)->Result<Value>{
    evaluate_with_semantic(q,literal,guidance,None,b)
}
pub(super) fn evaluate_candidate(q:&Value,literal:&str,readback:&Value,guidance:Value,b:&mut Budget<'_>)->Result<Value>{
    let scopes=super::methodology_semantic::requested(q,b)?;
    if scopes.is_empty(){return evaluate_output(q,literal,guidance,b)}
    let semantic=super::compact_narrative_observation(literal,readback,b)?.map(|obs|super::methodology_semantic::project(&obs,&scopes,b)).transpose()?;
    evaluate_with_semantic(q,literal,guidance,semantic,b)
}
fn evaluate_with_semantic(q:&Value,literal:&str,guidance:Value,semantic:Option<Value>,b:&mut Budget<'_>)->Result<Value>{
    let policies=policies(q,b)?;if policies.is_empty(){return Ok(Value::Null);}
    let case=case(q)?;
    if case["writing"]["phase"]=="outline"{return Ok(json!({"schema":"asterion.writing-methodology-observation/1",
        "state":"deferred-to-actual-manuscript","literalSha256":digest(literal),"qualityAccepted":false,"canonicalWrite":false}));}
    let resident=(literal.len()as u64).checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: written observation workspace")?;
    if resident>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact written observation workspace".into());}
    let facts=metrics(literal,b)?;
    let native=json!({"writing":{"text":literal,"metrics":facts},"text":literal,
        "wordCount":facts["wordCount"],"lineCount":facts["lineCount"],"paragraphCount":facts["paragraphCount"]});
    let mut native=native;
    if let Some(value)=&semantic{native["writing"]["semantic"]=value.clone();}
    let mut results=Vec::new();
    for policy in policies{
        b.branch()?;
        let evaluated=crate::knowledge_native::evaluate_written_policy(policy.policy,&case,&native,b)?;
        results.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"sha256":policy.row["sha256"],
            "manifestChunk":policy.row["manifestChunk"],"writtenSourceSha256":policy.row["writtenSourceSha256"],
            "policyDigest":operative::digest_metered("writing-authored-methodology-policy/1",policy.policy,&mut|n|b.charge(n,0))?,
            "evaluation":evaluated}));
    }
    let mut evidence=json!({"schema":"asterion.writing-methodology-observation/1","literalSha256":digest(literal),"case":case,
        "observedFacts":facts,"wordBoundary":"unicode-segmentation","scope":"actual literal and selected owner context, not inferred narrative semantics",
        "guidance":guidance,"policies":results,"qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false});
    if let Some(value)=semantic{evidence["actualAcquiredSemanticOperands"]=value;}
    Ok(evidence)
}

#[cfg(test)]mod tests{
    use super::*;
    fn request()->Value{
        let text="Use exactly two lines. Prefer a short passage. Preserve the narrative meaning.";
        let lines="Use exactly two lines.";
        let preference="Prefer a short passage.";
        let narrative="Preserve the narrative meaning.";
        let span=|s:&str|{let start=text.find(s).unwrap();json!({"startByte":start,"endByte":start+s.len()})};
        let policy=json!({"schema":"asterion.written-method-rules/6","source":text,"rules":[
            {"id":"line-rule","kind":"constraint","span":span(lines),"condition":{"from":"native","path":"/writing/metrics/lineCount","op":"eq","value":2}},
            {"id":"short","kind":"preference","span":span(preference),"condition":{"from":"native","path":"/writing/metrics/wordCount","op":"le","value":2}},
            {"id":"meaning","kind":"constraint","span":span(narrative),"condition":{"from":"native","path":"/writing/facts/preservedMeaning","op":"eq","value":true}}
        ]});
        json!({"mode":"open","writingContext":{"kind":"light-novel","genres":["Fantasy"],"sectionOrdinal":1,"sections":1,"phase":"production"},
            "knowledge":[{"profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
                "writtenSourceSha256":digest(text),"writtenPolicy":policy}]})
    }
    #[test]fn fresh_intent_guides_qualitative_rules_and_only_authored_partial_order()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut q=request();q["methodologyAdaptiveRevision"]=json!("native-verified/3");
        let source="Preserve narrative meaning. Reveal the cause before the reckoning. Establish the setting before the reckoning.";
        q["knowledge"][0]["writtenSourceSha256"]=json!(digest(source));q["knowledge"][0]["writtenPolicy"]["source"]=json!(source);
        let rule=|id:&str,fragment:&str,condition:Value|{let a=source.find(fragment).unwrap();json!({"id":id,"kind":"constraint",
            "span":{"startByte":a,"endByte":a+fragment.len()},"condition":condition})};
        let edge=|before:&str,after:&str|json!({"procedure":{"trace":{"from":"native","path":"/writing/steps"},"before":before,"after":after}});
        q["knowledge"][0]["writtenPolicy"]["rules"]=json!([
            rule("meaning","Preserve narrative meaning.",json!({"from":"native","path":"/writing/facts/preservedMeaning","op":"eq","value":true})),
            rule("cause","Reveal the cause before the reckoning.",edge("cause","reckoning")),
            rule("setting","Establish the setting before the reckoning.",edge("setting","reckoning"))]);
        let (capture,guidance)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("Preserve narrative meaning."));assert!(capture.contains("strictEdges"));
        assert!(capture.contains(r#"["cause","setting"]"#));assert_eq!(guidance[0]["state"],"conditioned-authored-intent-unmeasured");
        let actual=evaluate_output(&q,"Draft",guidance,&mut b)?;
        assert_eq!(actual["policies"][0]["evaluation"]["trace"][0]["status"],"insufficient-observation");
        q["knowledge"][0]["writtenPolicy"]["rules"][2]["condition"]=edge("reckoning","cause");
        let (conflict,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(!conflict.contains("strictEdges"));Ok(())
    }
    #[test]fn selected_distinct_methodologies_compose_real_steps_and_localize_conflict()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut q=request();q["methodologyAdaptiveRevision"]=json!("native-verified/4");
        let row=|namespace:&str,before:&str,after:&str|{
            let source=format!("{before} precedes {after}.");
            let mut r=request()["knowledge"][0].clone();r["namespace"]=json!(namespace);r["writtenSourceSha256"]=json!(digest(&source));
            r["writtenPolicy"]=json!({"schema":"asterion.written-method-rules/6","source":source,"rules":[{
                "id":"shared-name","kind":"constraint","span":{"startByte":0,"endByte":source.len()},
                "condition":{"procedure":{"trace":{"from":"native","path":"/writing/steps"},"before":before,"after":after}}}]});r
        };
        q["knowledge"]=json!([row("method-A","setup","action"),row("method-B","action","consequence")]);
        let(capture,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(capture.contains(r#"[["setup"],["action"],["consequence"]]"#));
        assert!(capture.contains("coherent-composed-authored-order"));
        assert!(capture.contains("method-A")&&capture.contains("method-B"));
        q["knowledge"].as_array_mut().unwrap().push(row("method-C","consequence","setup"));
        let(capture,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("unresolved-composed-authored-order"));
        assert!(capture.contains(r#""parallelFrontiers":null"#));assert!(capture.contains("noPolicyPrecedenceInferred"));
        Ok(())
    }
    #[test]fn exact_acquired_conditional_order_is_used_advisory_only_in_new_production()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut q=request();q["methodologyAdaptiveRevision"]=json!("native-verified/5");
        let source="Method setup action consequence rain. Preserve the scene.";let root=digest(source);
        let span=|text:&str|{let a=source.find(text).unwrap();json!([a,a+text.len()])};
        q["knowledge"][0]["writtenSourceSha256"]=json!(root);
        let a=source.find("Preserve the scene.").unwrap();
        q["knowledge"][0]["writtenPolicy"]=json!({"schema":"asterion.written-method-rules/6","source":source,"rules":[{
            "id":"meaning","kind":"preference","span":{"startByte":a,"endByte":source.len()},
            "condition":{"from":"native","path":"/writing/facts/preservedScene","op":"eq","value":true}}]});
        let edge=|before:&str,after:&str,guard:bool|{
            let mut witness=json!({"sourceRoot":root,"procedureSpan":span("Method"),"beforeSpan":span(before),"afterSpan":span(after)});
            if guard{witness["conditionSpan"]=span("rain")}
            json!({"before":before,"after":after,"sourceWitness":witness})
        };
        q["knowledge"][0]["authoredProcedureIntent"]=json!({"schema":"asterion.creator-authored-procedure-synthesis/2",
            "sourceRoot":root,"canonicalTruth":false,"independentlyAccepted":false,"procedures":[{
            "procedure":"Method","procedureSourceSpan":span("Method"),"ordering":{"strictEdges":[edge("setup","action",false)]},
            "conditionalOrdering":[{"condition":"rain","conditionSourceSpan":span("rain"),
                "orderingIfApplicable":{"strictEdges":[edge("setup","action",false),edge("action","consequence",true)]}}]}]});
        let (capture,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("provisional and source-bound"));
        assert!(capture.contains(r#"[["setup"],["action"],["consequence"]]"#));
        assert!(capture.contains(r#""applicabilityEstablished":false"#));
        q["knowledge"][0]["authoredProcedureIntent"]["procedures"][0]["conditionalOrdering"][0]["orderingIfApplicable"]["strictEdges"][1]["after"]=json!("invented");
        let(capture,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(!capture.contains("invented"));assert!(!capture.contains("consequence"));
        q["methodologyAdaptiveRevision"]=json!("native-verified/4");
        let(capture,_)=condition_capture(&q,"Owner brief".into(),&mut b,|_,_|Ok(true))?;
        assert!(!capture.contains("provisional and source-bound"));Ok(())
    }
    #[test]fn retained_literal_arguments_recompute_exact_unicode_facts_and_writer_context()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);let q=request();
        let text="雪の夜。\nWind turns.";
        let (args,metrics)=retained_literal_arguments(&q,text,&mut b)?;
        let observed=evaluate_output(&q,text,Value::Null,&mut b)?;
        assert_eq!(args["context"],observed["case"]);
        assert_eq!(metrics,observed["observedFacts"]);
        assert_eq!(args["native"]["writing"]["text"],text);
        let independently=crate::knowledge_native::evaluate_written_policy(&q["knowledge"][0]["writtenPolicy"],&args["context"],&args["native"],&mut b)?;
        assert_eq!(independently,observed["policies"][0]["evaluation"]);
        let mut outline=q.clone();outline["writingContext"]["phase"]=json!("outline");
        assert!(retained_literal_arguments(&outline,text,&mut b).is_err());
        Ok(())
    }
    #[test]fn authored_methodology_conditions_actual_output_and_never_guesses_or_vetoes()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);let q=request();
        let base="Write an original fantasy scene.".to_owned();
        let (capture,guide)=condition_capture(&q,base.clone(),&mut b,|s,_|Ok(s.len()<90))?;
        assert!(capture.starts_with(&base));assert!(capture.contains("Use exactly two lines."));
        assert!(!capture.contains("Preserve the narrative meaning."));
        assert_eq!(guide[0]["state"],"conditioned-exact-source-span");
        assert_eq!(guide[1]["state"],"actual-context-capacity-pending");assert_eq!(guide[2]["state"],"no-observed-writing-operand");
        let text="Moon rises.\nWind turns.";
        let actual=evaluate_output(&q,text,guide,&mut b)?;
        let trace=&actual["policies"][0]["evaluation"]["trace"];
        assert_eq!(trace[0]["status"],"satisfied");assert_eq!(trace[1]["status"],"not-satisfied");
        assert_eq!(trace[2]["status"],"insufficient-observation");
        assert_eq!(actual["literalSha256"],digest(text));assert_eq!(actual["observedFacts"]["wordCount"],4);
        assert_eq!(actual["policies"][0]["evaluation"]["constraintsSatisfied"],false);
        assert_eq!(actual["outputVetoed"],false);assert_eq!(actual["qualityAccepted"],false);
        let mut outline=q.clone();outline["writingContext"]["phase"]=json!("outline");
        let (_,guide)=condition_capture(&outline,base.clone(),&mut b,|_,_|Ok(true))?;
        assert_eq!(guide[0]["state"],"deferred-to-actual-manuscript");
        assert_eq!(evaluate_output(&outline,"plan",guide,&mut b)?["state"],"deferred-to-actual-manuscript");
        let mut invalid=q;invalid["knowledge"][0]["writtenPolicy"]["source"]=json!("different bytes");
        assert!(condition_capture(&invalid,base,&mut b,|_,_|Ok(true)).is_err());
        Ok(())
    }
}

/// Only actual failed author-owned binding rules can motivate a corrective
/// retake. Unknown semantic observations and preferences alone never veto
/// a passage or modify the owner's intended creative scope.
pub(super) fn revision_feedback(q:&Value,literal:&str,evidence:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if evidence["schema"]!="asterion.writing-methodology-observation/1"||evidence["literalSha256"]!=digest(literal){return Ok(None)}
    let policies=policies(q,b)?;let mut failed=Vec::new();
    for policy in policies{
        b.branch()?;
        let Some(observed)=evidence["policies"].as_array().and_then(|rows|rows.iter().find(|r|r["namespace"]==policy.row["namespace"]&&r["revision"]==policy.row["revision"]))else{continue};
        if observed["policyDigest"]!=operative::digest_metered("writing-authored-methodology-policy/1",policy.policy,&mut|n|b.charge(n,0))?{return Err("E_INTEGRITY: revised Writing policy digest".into())}
        let Some(trace)=observed["evaluation"]["trace"].as_array()else{continue};
        for row in trace{
            b.branch()?;
            if row["kind"]!="constraint"||row["status"]!="not-satisfied"{continue}
            let rule=policy.policy["rules"].as_array().and_then(|rows|rows.iter().find(|r|r["id"]==row["rule"])).ok_or("E_INTEGRITY: actual failed Methodology rule")?;
            if rule["span"]!=row["span"]{return Err("E_INTEGRITY: failed Methodology source span changed".into())}
            let start=usize::try_from(rule["span"]["startByte"].as_u64().ok_or("E_SCOPE: failed Methodology byte start")?)?;
            let end=usize::try_from(rule["span"]["endByte"].as_u64().ok_or("E_SCOPE: failed Methodology byte end")?)?;
            let source=policy.source.get(start..end).ok_or("E_EVIDENCE: exact failed Methodology source")?;
            b.charge(source.len()as u64,0)?;
            failed.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"rule":rule["id"],"authorSourceSpan":source,
                "spanSha256":digest(source),"condition":rule["condition"]}));
        }
    }
    if failed.is_empty(){return Ok(None)}
    let mut feedback=json!({"failedConstraints":failed,"actualLiteralFacts":evidence["observedFacts"],
        "ownerContext":evidence["case"],"meaningOrQualityIndependentlyEstablished":false});
    if let Some(semantic)=evidence.get("actualAcquiredSemanticOperands"){feedback["actualAcquiredSemanticOperands"]=semantic.clone();}
    Ok(Some(feedback))
}
/// Strict partial order over independently observed immutable policy traces.
/// No aggregate numerical quality score; no newly failed/unresolved
/// previously satisfied binding or preference may buy an apparent repair.
pub(super) fn compare_revision(before:&Value,after:&Value,b:&mut Budget<'_>)->Result<Value>{
    compare_revision_version(before,after,false,b)
}
pub(super) fn compare_revision_version(before:&Value,after:&Value,strict:bool,b:&mut Budget<'_>)->Result<Value>{
    let mut repaired=Vec::new();let mut newly_exempt=Vec::new();let mut losses=Vec::new();
    let (Some(a),Some(z))=(before["policies"].as_array(),after["policies"].as_array())else{return Ok(json!({"improved":false,"state":"unobserved-policy"}))};
    if a.len()!=z.len(){return Ok(json!({"improved":false,"state":"policy-roster-changed"}))}
    for (old,new)in a.iter().zip(z){
        b.branch()?;
        if ["namespace","revision","sha256","policyDigest"].iter().any(|key|old[*key]!=new[*key]){
            return Ok(json!({"improved":false,"state":"policy-authority-changed"}))
        }
        let (Some(left),Some(right))=(old["evaluation"]["trace"].as_array(),new["evaluation"]["trace"].as_array())else{return Ok(json!({"improved":false,"state":"unobserved-trace"}))};
        if left.len()!=right.len(){return Ok(json!({"improved":false,"state":"rule-roster-changed"}))}
        let observed=|v:&Value|matches!(v["status"].as_str(),Some("satisfied"|"exempt"));
        for (x,y)in left.iter().zip(right){
            b.branch()?;
            if ["rule","kind","span"].iter().any(|key|x[*key]!=y[*key]){return Ok(json!({"improved":false,"state":"rule-scope-changed"}))}
            let pin=json!({"namespace":old["namespace"],"rule":x["rule"]});
            if x["kind"]=="constraint"&&x["status"]=="not-satisfied"&&observed(y){
                // An authored output-dependent exemption stays legitimate,
                // but producing an exemption is not satisfying a failed rule.
                if strict&&y["status"]=="exempt"{newly_exempt.push(pin.clone());}
                else{repaired.push(pin.clone());}
            }
            if (observed(x)&&!observed(y))||(x["kind"]=="constraint"&&x["status"]!="not-satisfied"&&y["status"]=="not-satisfied")||
                (x["kind"]=="constraint"&&x["status"]=="not-satisfied"&&y["status"]=="insufficient-observation"){
                losses.push(pin);
            }
        }
    }
    let mut result=json!({"improved":!repaired.is_empty()&&losses.is_empty(),"repairedExactConstraints":repaired,"lostOrObscuredRules":losses});
    if strict{result["newlyExemptExactConstraints"]=json!(newly_exempt);}
    Ok(result)
}
#[cfg(test)]mod revision_tests{
    use super::*;
    #[test]fn feedback_and_admission_use_actual_failed_owner_binding_not_unknown_quality()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="Two lines. Keep two words. Unknown meaning.";
        let rule=|id:&str,span:&str,path:&str,value:Value|{let a=source.find(span).unwrap();json!({"id":id,"kind":"constraint","span":{"startByte":a,"endByte":a+span.len()},
            "condition":{"from":"native","path":path,"op":"eq","value":value}})};
        let policy=json!({"schema":"asterion.written-method-rules/6","source":source,"rules":[
            rule("lines","Two lines.","/writing/metrics/lineCount",json!(2)),rule("words","Keep two words.","/writing/metrics/wordCount",json!(2)),
            rule("meaning","Unknown meaning.","/writing/meaning",json!(true))]});
        let q=json!({"mode":"open","writingContext":{"kind":"light-novel","phase":"production"},
            "knowledge":[{"profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
                "writtenSourceSha256":digest(source),"writtenPolicy":policy}]});
        let before=evaluate_output(&q,"雪 gate",Value::Null,&mut b)?;
        let feedback=revision_feedback(&q,"雪 gate",&before,&mut b)?.unwrap();
        assert_eq!(feedback["failedConstraints"].as_array().unwrap().len(),1);assert_eq!(feedback["failedConstraints"][0]["authorSourceSpan"],"Two lines.");
        let good=evaluate_output(&q,"雪\ngate",Value::Null,&mut b)?;
        assert_eq!(compare_revision(&before,&good,&mut b)?["improved"],true);
        let bad=evaluate_output(&q,"雪\ngate dawn",Value::Null,&mut b)?;
        assert_eq!(compare_revision(&before,&bad,&mut b)?["improved"],false);
        assert!(revision_feedback(&q,"雪\ngate",&good,&mut b)?.is_none());
        Ok(())
    }
    #[test]fn authored_case_exemption_is_legal_but_not_a_repaired_constraint()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="Two lines, except three.";
        let policy=json!({"schema":"asterion.written-method-rules/6","source":source,"rules":[{
            "id":"lines","kind":"constraint","span":{"startByte":0,"endByte":source.len()},
            "condition":{"from":"native","path":"/writing/metrics/lineCount","op":"eq","value":2},
            "exceptions":[{"from":"native","path":"/writing/metrics/lineCount","op":"ge","value":3}]
        }]});
        let q=json!({"mode":"open","writingContext":{"kind":"light-novel","phase":"production"},
            "knowledge":[{"profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
                "writtenSourceSha256":digest(source),"writtenPolicy":policy}]});
        let original=evaluate_output(&q,"one two three",Value::Null,&mut b)?;
        let repaired=evaluate_output(&q,"one two\nthree",Value::Null,&mut b)?;
        let exempt=evaluate_output(&q,"one\ntwo\nthree",Value::Null,&mut b)?;
        assert_eq!(compare_revision_version(&original,&repaired,true,&mut b)?["improved"],true);
        let comparison=compare_revision_version(&original,&exempt,true,&mut b)?;
        assert_eq!(comparison["improved"],false);
        assert_eq!(comparison["repairedExactConstraints"],json!([]));
        assert_eq!(comparison["newlyExemptExactConstraints"].as_array().unwrap().len(),1);
        assert_eq!(compare_revision(&original,&exempt,&mut b)?["improved"],true);
        Ok(())
    }
}
