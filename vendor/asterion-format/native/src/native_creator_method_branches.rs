//! Lazy, recoverable search of authored positive Boolean alternatives.
//! A synthetic witness is accepted only after the original unmodified
//! native policy evaluator accepts it. Never treat one impossible branch,
//! a resource limit or an unsupported condition as an impossible policy.
use super::*;

struct Frame{path:String,rule:String,original:Value,ordinal:usize,memory:u64}
fn branch_in(condition:&Value,path:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<String>>{
    b.charge(1,c)?;
    if condition["any"].as_array().is_some_and(|a|!a.is_empty()){return Ok(Some(path.into()))}
    if let Some(children)=condition["all"].as_array(){
        for(i,row)in children.iter().enumerate(){
            if let Some(found)=branch_in(row,&format!("{path}/all/{i}"),b,c)?{return Ok(Some(found))}
        }
    }
    // Deliberately do not descend into negated predicates/exceptions:
    // selecting an alternative there would change the Boolean meaning.
    Ok(None)
}
fn find(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(String,String)>>{
    let rules=candidate["data"]["methodology"]["writtenPolicy"]["rules"].as_array().ok_or("E_TYPE: exact authored disjunctive rules")?;
    for(i,rule)in rules.iter().enumerate(){
        b.charge(1,c)?;
        if rule["kind"]!="constraint"||rule.get("exceptions").is_some(){continue}
        let path=format!("/data/methodology/writtenPolicy/rules/{i}/condition");
        if let Some(path)=branch_in(&rule["condition"],&path,b,c)?{
            let id=rule["id"].as_str().ok_or("E_INTEGRITY: exact disjunctive rule identity")?;
            return Ok(Some((path,id.into())))
        }
    }Ok(None)
}
/// Run actual witness construction inside each temporarily narrowed Boolean
/// branch, not a modified stored Methodology. Keep the original policy and
/// explicitly re-execute it against the resulting concrete observations.
pub(super) fn construct(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    construct_policy(candidate,false,b,c)
}
pub(super) fn construct_proportional(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    construct_policy(candidate,true,b,c)
}
fn construct_policy(candidate:&Value,proportional:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if find(candidate,b,c)?.is_none(){return Ok(None)}
    let extent=crate::native_program::value_bytes(candidate,b.max_bytes,0)?;
    b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: authored disjunctive working tree")?)?;
    let mut work=candidate.clone();let mut frames=Vec::<Frame>::new();let(mut tested,mut partial_failures)=(0u64,0u64);
    loop{
        if let Some((path,rule))=find(&work,b,c)?{
            let slot=work.pointer_mut(&path).ok_or("E_INTEGRITY: acquired alternative path shifted")?;
            let size=crate::native_program::value_bytes(slot,b.max_bytes,0)?;
            let memory=size.checked_add(path.len()as u64+rule.len()as u64+256).ok_or("E_LIMIT: authored alternate branch state")?;
            b.reserve(memory)?;
            let original=slot.take();
            *slot=original["any"][0].clone();
            frames.push(Frame{path,rule,original,ordinal:0,memory});continue
        }
        tested=tested.checked_add(1).ok_or("E_LIMIT: authored alternate trial count")?;
        let attempt=b.with_live_scope(|b|->Result<Option<Value>>{
            let Some(report)=diagnose_policy_internal(&work,true,true,b,c)?else{return Ok(None)};
            let initial=&report["observations"][0]["actual"]["positiveSyntheticWitness"];
            let ratio=if proportional&&initial["actualEvaluatorResult"]["constraintsSatisfied"]!=true{
                ratios::construct(&work,initial,b,c)?
            }else{None};
            let observed=ratio.as_ref().map(|r|&r["positiveSyntheticWitness"]).unwrap_or(initial);
            if !observed["case"].is_object()||!observed["native"].is_object(){return Ok(None)}
            let original=&candidate["data"]["methodology"]["writtenPolicy"];
            let actual=evaluate(original,&observed["case"],&observed["native"],b,c)?;
            if actual["constraintsSatisfied"]!=true{return Ok(None)}
            let branch=frames.iter().map(|f|json!({"rule":f.rule,"conditionPathInSelectedBranchState":f.path,"choiceOrdinal":f.ordinal})).collect::<Vec<_>>();
            let answer=json!({"positiveSyntheticWitness":{"case":observed["case"],"native":observed["native"],"actualEvaluatorResult":actual},
                "selectedBranches":branch,"actualBranchesExercised":tested,"priorUnsatisfiedBranches":partial_failures,
                "originalPolicyUnmodified":true,"syntheticWitnessNotTrainingLabel":true});
            let mut answer=answer; if let Some(ratio)=ratio{answer["proportionalConstruction"]=ratio;}
            let size=crate::native_program::value_bytes(&answer,b.max_bytes,0)?;
            b.reserve(size.checked_add(256).ok_or("E_LIMIT: authored alternative witness result")?)?;
            Ok(Some(answer))
        })?;
        if let Some(witness)=attempt{return Ok(Some(witness))}
        partial_failures=partial_failures.checked_add(1).ok_or("E_LIMIT: authored alternate unsatisfied count")?;
        let mut advanced=false;
        while let Some(frame)=frames.last_mut(){
            b.charge(1,c)?;
            let slot=work.pointer_mut(&frame.path).ok_or("E_INTEGRITY: acquired alternate rollback path shifted")?;
            frame.ordinal+=1;
            if let Some(next)=frame.original["any"].as_array().and_then(|a|a.get(frame.ordinal)){
                *slot=next.clone();advanced=true;break
            }
            let frame=frames.pop().unwrap();*slot=frame.original;b.release(frame.memory);
        }
        if !advanced{return Ok(None)}
    }
}
