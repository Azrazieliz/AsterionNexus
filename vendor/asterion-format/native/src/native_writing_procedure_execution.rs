//! Execute source-bound K02 procedures in the real Writing producer.
//! Only known native operations have handlers. An arbitrary semantic step
//! cannot be treated as an operation or asserted complete by the decoder.
use super::*;

fn has_explicit_bindings(intent:&Value)->bool{
    intent["procedures"].as_array().into_iter().flatten().any(|r|r["operationBindings"].as_array().is_some_and(|v|!v.is_empty()))
}
pub(super) fn prepare_bound(session:&NativeSession,q:&Value,mut capture:String,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(String,Value)>{
    let mut facts=methodology::case(q)?["writing"].clone();
    if let Some(genres)=facts.get("genres").cloned(){facts["genre"]=genres;}
    let mut rows=Vec::new();
    for row in q["knowledge"].as_array().into_iter().flatten(){
        let intent=&row["authoredProcedureIntent"];
        if !has_explicit_bindings(intent){continue}
        let source=row["writtenPolicy"]["source"].as_str().ok_or("E_INTEGRITY: procedure source")?;
        if row["writtenSourceSha256"]!=sha_text(source){return Err("E_INTEGRITY: procedure source pin changed".into())}
        let result=session.methodology_bound_execution(&json!({"source":source,"intent":intent,"facts":facts,"completed":[],"procedureAlternatives":row["procedureAlternatives"]}),b,cancel)?;
        let changed=result["facts"]!=facts;
        let mut conditioned=!changed;
        if changed{
            let proposed=format!("{capture}\nActual selected Methodology operation observations (not independent quality judgments):\n{}",serde_json::to_string(&result["facts"])?);
            let slots=session.probe_input_slots("produce/document","tokens",b)?;
            match session.probe_text("produce/document",&serde_json::to_string(&proposed)?,slots,true,b){
                Ok(_)=>{capture=proposed;conditioned=true;},
                Err(error)if error.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>{},
                Err(error)=>return Err(error)
            }
        }
        rows.push(json!({"namespace":row["namespace"],"revision":row["revision"],"sha256":row["sha256"],
            "result":result,"conditioned":conditioned}));
    }
    Ok((capture,json!(rows)))
}
pub(super) fn execute(session:&NativeSession,q:&Value,request:&Value,observed:&Value,prepared:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Option<(Value,String)>,Value)>{
    let mut facts=methodology::case(q)?["writing"].clone();
    if let Some(genres)=facts.get("genres").cloned(){facts["genre"]=genres;}
    let mut replacement:Option<(Value,String)>=None;
    let mut receipts=Vec::new();
    for row in q["knowledge"].as_array().into_iter().flatten(){
        let intent=&row["authoredProcedureIntent"];
        if intent["schema"]!="asterion.creator-authored-procedure-synthesis/3"{continue}
        let source=row["writtenPolicy"]["source"].as_str().ok_or("E_INTEGRITY: procedure source")?;
        if row["writtenSourceSha256"]!=sha_text(source){return Err("E_INTEGRITY: procedure source pin changed".into())}
        // Completion is scoped to the exact selected source and procedure.
        let mut completed=Vec::<Value>::new();
        let mut steps=Vec::<Value>::new();
        let mut task=facts.clone();
        let mut roles=json!({});
        let mut bound_steps=Vec::new();
        if let Some(prior)=prepared.as_array().into_iter().flatten().find(|r|r["namespace"]==row["namespace"]&&r["revision"]==row["revision"]&&r["sha256"]==row["sha256"]){
            let result=&prior["result"];
            task=result["facts"].clone();
            roles=result["factRoles"].clone();
            completed=result["completed"].as_array().cloned().ok_or("E_INTEGRITY: prepared procedure completion")?;
            bound_steps=result["steps"].as_array().cloned().ok_or("E_INTEGRITY: prepared procedure evidence")?;
        }
        let mut stop="no-supported-ready-operation";
        let initial=crate::native_program::methodology_procedure::plan(source,intent,&task,&json!(completed),b)?;
        let final_plan=loop{
            b.check()?;
            let plan=if has_explicit_bindings(intent){
                let result=session.methodology_bound_execution(&json!({"source":source,"intent":intent,"facts":task,"completed":completed,"factRoles":roles,"procedureAlternatives":row["procedureAlternatives"]}),b,cancel)?;
                task=result["facts"].clone();roles=result["factRoles"].clone();
                completed=result["completed"].as_array().cloned().ok_or("E_INTEGRITY: observed bound procedure completion")?;
                bound_steps.extend(result["steps"].as_array().cloned().ok_or("E_INTEGRITY: bound procedure step evidence")?);
                result["plan"].clone()
            }else{crate::native_program::methodology_procedure::plan(source,intent,&task,&json!(completed),b)?};
            let roster=plan["procedures"].as_array().ok_or("E_INTEGRITY: procedure roster")?;
            if roster.iter().any(|r|r["reportedCompletionConflicts"].as_array().is_some_and(|a|!a.is_empty())){
                stop="newly-observed-predecessor-conflict";break plan
            }
            let ready=roster.iter().flat_map(|p|p["readyUnderKnownFacts"].as_array().into_iter().flatten().map(move |s|(p,s)))
                .find(|(p,s)|p["cycleOrDependentSteps"].as_array().is_some_and(|a|a.is_empty())&&
                    !intent["procedures"].as_array().into_iter().flatten().any(|r|r["procedureSourceSpan"]==p["procedureSourceSpan"]&&
                        r["operationBindings"].as_array().into_iter().flatten().any(|binding|binding["step"].as_str()==s.as_str()))&&
                    match s.as_str(){Some("draft"|"write")=>replacement.is_none()&&initial["procedures"].as_array().into_iter().flatten().any(|r|
                        r["procedureSourceSpan"]==p["procedureSourceSpan"]&&r["readyUnderKnownFacts"].as_array().is_some_and(|a|a.contains(s))),
                    Some("review"|"measure"|"evaluate")=>task["draftAvailable"]==true,
                    Some("revise")=>task["draftAvailable"]==true,_=>false});
            let Some((procedure,step))=ready else{break plan};
            let name=step.as_str().unwrap();
            let current=replacement.as_ref().map(|(v,_)|v).unwrap_or(observed);
            let first=current["result"]["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: Writing procedure draft")?;
            let literal=text(&first["value"],"text")?;
            if current["result"]["complete"]!=true{stop="incomplete-native-draft";break plan}
            let prior_sha=sha_text(literal);
            let pre=operative::digest_metered("writing-procedure-plan/1",&plan,&mut|n|b.charge(n,0))?;
            let actual=match name{
                "draft"|"write"=>{
                    // Claim the actual generation only when it was the
                    // first ready step; it cannot retrospectively complete
                    // a draft ordered after another procedure operation.
                    task["draftAvailable"]=json!(true);
                    json!({"operation":"produce/document","literalSha256":prior_sha})
                },
                "review"|"measure"|"evaluate"=>{
                    let measured=methodology::evaluate_candidate(q,literal,&first["semanticReadback"],Value::Null,b)?;
                    let metrics=methodology::metrics(literal,b)?;
                    for (key,value) in metrics.as_object().unwrap(){task[key]=value.clone();}
                    task["reviewed"]=json!(true);
                    json!({"operation":"native-written-policy-evaluation","literalSha256":prior_sha,
                        "evaluationDigest":operative::digest_metered("writing-procedure-evaluation/1",&measured,&mut|n|b.charge(n,0))?})
                },
                "revise"=>{
                    let old=methodology::evaluate_candidate(q,literal,&first["semanticReadback"],Value::Null,b)?;
                    let base=request["inputs"]["captured_context"].as_str().ok_or("E_INTEGRITY: Writing procedure capture")?;
                    let feedback=methodology::revision_feedback(q,literal,&old,b)?;
                    let instruction=if has_explicit_bindings(intent){
                        format!("{base}\nExecute the selected authored procedure step: {name}. Revise the complete draft while retaining its meaning and satisfied constraints.\nObserved feedback: {}\nActual task observations: {}\nDraft:\n{literal}",serde_json::to_string(&feedback)?,serde_json::to_string(&task)?)
                    }else{
                        format!("{base}\nExecute the selected authored procedure step: {name}. Revise the complete draft while retaining its meaning and satisfied constraints.\nObserved feedback: {}\nDraft:\n{literal}",serde_json::to_string(&feedback)?)
                    };
                    let slots=session.probe_input_slots("produce/document","tokens",b)?;
                    session.probe_text("produce/document",&serde_json::to_string(&instruction)?,slots,true,b)?;
                    let mut next=request.clone();next["inputs"]["captured_context"]=json!(instruction);
                    let candidate=session.invoke_metered(&next,b,cancel.clone())?;
                    if candidate["namespace"]!=session.source.namespace()||candidate["revision"]!=session.source.revision(){return Err("E_STALE: Writing procedure revision".into())}
                    session.check_output_retention(&candidate["dependencies"],"local",cancel)?;
                    let next_row=candidate["result"]["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: revised procedure draft")?;
                    let next_literal=text(&next_row["value"],"text")?;
                    let after=methodology::evaluate_candidate(q,next_literal,&next_row["semanticReadback"],Value::Null,b)?;
                    let comparison=methodology::compare_revision_version(&old,&after,true,b)?;
                    let before_observation=compact_narrative_observation(literal,&first["semanticReadback"],b)?;
                    let after_observation=compact_narrative_observation(next_literal,&next_row["semanticReadback"],b)?;
                    let preservation=methodology_semantic::preserve(q,literal,next_literal,before_observation.as_ref(),after_observation.as_ref(),&old,&after,b)?;
                    let next_sha=sha_text(next_literal);
                    if candidate["result"]["complete"]!=true||next_sha==prior_sha||comparison["improved"]!=true||preservation["preserved"]!=true{
                        stop="revision-not-independently-improved";break plan
                    }
                    let metrics=methodology::metrics(next_literal,b)?;
                    for (key,value) in metrics.as_object().unwrap(){task[key]=value.clone();}
                    task["revised"]=json!(true);
                    // The preceding review refers to the previous literal.
                    task.as_object_mut().unwrap().remove("reviewed");
                    let actual=json!({"operation":"produce/document","priorLiteralSha256":prior_sha,"literalSha256":next_sha,
                        "comparison":comparison,"preservation":preservation});
                    replacement=Some((candidate,instruction));actual
                },
                _=>unreachable!()
            };
            let completion=json!({"procedureSourceSpan":procedure["procedureSourceSpan"],"step":name});
            completed.push(completion.clone());
            steps.push(json!({"completion":completion,"priorPlanDigest":pre,"actualOperation":actual,"observedFacts":task}));
        };
        let mut receipt=json!({"namespace":row["namespace"],"revision":row["revision"],"sha256":row["sha256"],
            "sourceSha256":row["writtenSourceSha256"],"steps":steps,"finalPlan":final_plan,"stop":stop,
            "executionEstablished":false,"independentlyAccepted":false});
        if has_explicit_bindings(intent){receipt["boundOperations"]=json!(bound_steps);}
        receipts.push(receipt);
    }
    Ok((replacement,json!({"schema":"asterion.writing-source-procedure-execution/1","procedures":receipts,
        "qualityAccepted":false,"canonicalWrite":false})))
}
