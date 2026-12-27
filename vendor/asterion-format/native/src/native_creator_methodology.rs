//! Independent executable witness construction for an E09-proposed written
//! Methodology. This reasons over the actual authored native policy, never
//! infers what the author's prose means. Preferences, exceptions and
//! unsupported Boolean/relational expressions are not treated as mandatory.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[derive(Clone,Debug)]
enum Requirement { Scalar{value:Value,op:String,unit:Option<String>}, Order{before:String,after:String} }
#[derive(Clone,Debug)]
struct Bound{rule:String,span:Value,value:Requirement}
type Groups=BTreeMap<(String,String),Vec<Bound>>;

fn collect(condition:&Value,rule:&Value,groups:&mut Groups,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    if let Some(rows)=condition["all"].as_array(){
        for child in rows{collect(child,rule,groups,b,c)?;}
        return Ok(())
    }
    let (address,value)=if let Some(row)=condition.get("procedure"){
        let(Some(before),Some(after))=(row["before"].as_str(),row["after"].as_str())else{return Ok(())};
        (&row["trace"],Requirement::Order{before:before.into(),after:after.into()})
    }else if let(Some(op),Some(value))=(condition["op"].as_str(),condition.get("value")){
        (condition,Requirement::Scalar{value:value.clone(),op:op.into(),unit:condition["unit"].as_str().map(str::to_owned)})
    }else{return Ok(())};
    let(Some(side),Some(path),Some(id))=(address["from"].as_str(),address["path"].as_str(),rule["id"].as_str())else{return Ok(())};
    let n=crate::native_program::value_bytes(condition,b.max_bytes,0)?;
    b.reserve(n.checked_add(path.len()as u64+id.len()as u64+256).ok_or("E_LIMIT: methodology witness atom")?)?;
    groups.entry((side.into(),path.into())).or_default().push(Bound{rule:id.into(),span:rule["span"].clone(),value});
    Ok(())
}
#[path="native_creator_method_relations.rs"]mod relations;
fn exact_constraints(rows:&[Bound])->Vec<Value>{
    rows.iter().map(|r|json!({"rule":r.rule,"sourceSpan":r.span,"requirement":match &r.value{
        Requirement::Scalar{value,op,unit}=>json!({"value":value,"op":op,"unit":unit}),
        Requirement::Order{before,after}=>json!({"before":before,"after":after})
    }})).collect()
}
fn scalar(rows:&[Bound],b:&mut Budget,c:&AtomicBool)->Result<(Option<Value>,Option<Value>)>{
    let mut kind=None;let mut common_unit=None::<Option<String>>;
    let mut lo=i64::MIN as i128;let mut hi=i64::MAX as i128;let mut excluded_int=BTreeSet::<i64>::new();
    let mut equal=None::<Value>;let mut excluded=BTreeSet::<String>::new();
    for row in rows{
        b.charge(1,c)?;
        let Requirement::Scalar{value,op,unit}=&row.value else{return Ok((None,Some(json!({"reason":"scalar-and-procedure-require-incompatible-state-types"}))))};
        let shape=if value.is_i64()||value.as_i64().is_some(){"integer"}else if value.is_boolean(){"boolean"}else{"string"};
        if kind.is_some_and(|k|k!=shape)||common_unit.as_ref().is_some_and(|u|u!=unit){
            return Ok((None,Some(json!({"reason":"incompatible-exact-operand-type-or-unit"}))))
        }
        kind=Some(shape);common_unit=Some(unit.clone());
        if let Some(i)=value.as_i64(){
            let n=i as i128;
            match op.as_str(){"eq"=>{lo=lo.max(n);hi=hi.min(n);},"ne"=>{excluded_int.insert(i);},"lt"=>hi=hi.min(n-1),"le"=>hi=hi.min(n),"gt"=>lo=lo.max(n+1),"ge"=>lo=lo.max(n),_=>return Ok((None,None))}
        }else{
            match op.as_str(){
                "eq"=>{if equal.as_ref().is_some_and(|e|e!=value){return Ok((None,Some(json!({"reason":"different-required-exact-values"}))))}equal=Some(value.clone());},
                "ne"=>{excluded.insert(serde_json::to_string(value)?);},
                _=>return Ok((None,None))
            }
        }
    }
    let value=match kind{
        Some("integer")=>{
            // Prefer a small actual witness but respect the full signed-i64
            // domain. Scan at most the distinct excluded exact integers.
            if lo>hi{return Ok((None,Some(json!({"reason":"empty-exact-integer-interval","lowerInclusive":lo.to_string(),"upperInclusive":hi.to_string()}))))}
            let start=0i128.clamp(lo,hi);let mut n=start;
            while n<=hi&&excluded_int.contains(&(n as i64)){b.charge(1,c)?;n+=1;}
            if n>hi{n=start-1;while n>=lo&&excluded_int.contains(&(n as i64)){b.charge(1,c)?;n-=1;}}
            if n<lo||n>hi{return Ok((None,Some(json!({"reason":"every-admissible-integer-excluded","lowerInclusive":lo.to_string(),"upperInclusive":hi.to_string()}))))}
            json!(n as i64)
        },
        Some("boolean")|Some("string")=>{
            if let Some(value)=equal{
                if excluded.contains(&serde_json::to_string(&value)?){return Ok((None,Some(json!({"reason":"required-exact-value-also-excluded","required":value}))))}
                value
            }else if kind==Some("boolean"){
                let Some(v)=[false,true].into_iter().find(|v|!excluded.contains(&v.to_string()))else{return Ok((None,Some(json!({"reason":"both-boolean-values-excluded"}))))};json!(v)
            }else{
                let mut i=0u64;loop{let v=Value::String(format!("synthetic-probe-{i}"));if !excluded.contains(&serde_json::to_string(&v)?){break v}b.charge(1,c)?;i=i.checked_add(1).ok_or("E_LIMIT: methodology string witness")?;}
            }
        },
        _=>return Ok((None,None))
    };
    Ok((Some(if let Some(Some(unit))=common_unit{json!({"unit":unit,"value":value})}else{value}),None))
}
fn procedure(rows:&[Bound],b:&mut Budget,c:&AtomicBool)->Result<(Option<Value>,Option<Value>,Option<Value>)>{
    let mut nodes=BTreeSet::<String>::new();let mut outgoing=BTreeMap::<String,BTreeSet<String>>::new();let mut incoming=BTreeMap::<String,BTreeSet<String>>::new();
    let mut witness=BTreeMap::<(String,String),Vec<String>>::new();
    for row in rows{
        b.charge(1,c)?;
        let Requirement::Order{before,after}=&row.value else{return Ok((None,Some(json!({"reason":"procedure-and-scalar-require-incompatible-state-types"})),None))};
        b.reserve((before.len()as u64+after.len()as u64).checked_mul(6).and_then(|n|n.checked_add(row.rule.len()as u64+512)).ok_or("E_LIMIT: procedure witness graph")?)?;
        nodes.insert(before.clone());nodes.insert(after.clone());outgoing.entry(before.clone()).or_default().insert(after.clone());
        incoming.entry(after.clone()).or_default().insert(before.clone());witness.entry((before.clone(),after.clone())).or_default().push(row.rule.clone());
    }
    let mut indegree=nodes.iter().map(|n|(n.clone(),incoming.get(n).map_or(0,BTreeSet::len))).collect::<BTreeMap<_,_>>();
    let mut frontier=indegree.iter().filter_map(|(n,d)|(*d==0).then_some(n.clone())).collect::<BTreeSet<_>>();
    let mut order=Vec::new();
    while let Some(node)=frontier.pop_first(){
        b.charge(1,c)?;order.push(node.clone());
        for after in outgoing.get(&node).into_iter().flatten(){b.charge(1,c)?;let d=indegree.get_mut(after).unwrap();*d-=1;if *d==0{frontier.insert(after.clone());}}
    }
    if order.len()!=nodes.len(){
        // Every remaining node has an incoming residual edge. Following
        // predecessors therefore produces an exact finite cyclic witness.
        let mut cursor=indegree.iter().find(|(_,d)|**d>0).unwrap().0.clone();
        let mut sequence=Vec::new();let mut seen=BTreeMap::<String,usize>::new();
        let cycle=loop{
            b.charge(1,c)?;
            if let Some(at)=seen.get(&cursor){break sequence[*at..].to_vec()}
            seen.insert(cursor.clone(),sequence.len());sequence.push(cursor.clone());
            cursor=incoming[&cursor].iter().find(|n|indegree[*n]>0).ok_or("E_INTERNAL: residual procedure predecessor")?.clone();
        };
        let mut edges=Vec::new();
        for i in 0..cycle.len(){let after=cycle[i].clone();let before=cycle[(i+1)%cycle.len()].clone();
            edges.push(json!({"before":before,"after":after,"rules":witness[&(before,after)]}));}
        return Ok((None,Some(json!({"reason":"strict-procedure-order-cycle","cycle":edges,
            "allStepsMustOccurExactlyOnceForNativeRuleToResolve":true})),Some(json!(nodes))))
    }
    // A concrete deliberately inverted trace is a negative exercise for the
    // real native evaluator. It is not retained as successful teaching.
    let mut inverted=order.clone();
    if let Some(((a,z),_))=witness.first_key_value(){let i=inverted.iter().position(|v|v==a).unwrap();let j=inverted.iter().position(|v|v==z).unwrap();inverted.swap(i,j);}
    Ok((Some(json!(order)),None,Some(json!(inverted))))
}
fn insert(root:&mut Value,path:&str,value:Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut current=root;
    for raw in path.strip_prefix('/').unwrap_or("").split('/'){
        b.charge(raw.len()as u64+1,c)?;
        let key=raw.replace("~1","/").replace("~0","~");
        if current.is_null(){*current=json!({});}
        let Some(map)=current.as_object_mut()else{return Ok(false)};
        current=map.entry(key).or_insert(Value::Null);
    }
    if !current.is_null()&&*current!=value{return Ok(false)}
    *current=value;Ok(true)
}
fn evaluate(policy:&Value,case:&Value,native:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    crate::knowledge_native::written_rules::evaluate(policy,case,native,|cost|b.charge(cost,c))
}
pub(super) fn diagnose_budgeted(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    diagnose_budgeted_policy(candidate,false,b,c)
}
pub(super) fn diagnose_relational_budgeted(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    diagnose_budgeted_policy(candidate,true,b,c)
}
#[path="native_creator_method_branches.rs"]mod branches;
#[path="native_creator_method_ratios.rs"]mod ratios;
pub(super) fn diagnose_branching_budgeted(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    diagnose_branching_policy(candidate,false,b,c)
}
pub(super) fn diagnose_proportional_budgeted(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    diagnose_branching_policy(candidate,true,b,c)
}
fn diagnose_branching_policy(candidate:&Value,proportional:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    // Obtain the original policy's exact rule digests and already useful
    // scalar/relative witness. Only unresolved alternatives invite search.
    let mut baseline=match b.with_live_scope(|b|diagnose_policy_internal(candidate,true,true,b,c)){
        Ok(Some(report))=>report,Ok(None)=>return Ok(None),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>{
            return Ok(Some(json!({"path":"/data/methodology/writtenPolicy","sourceRoot":Value::Null,"left":"written-policy-native-witness","right":"resource-pending",
                "predicate":"construct-executable-methodology-witness","metric":Value::Null,"state":"unresolved","exactSourceContradiction":false,
                "observations":[{"association":"methodology-witness-resource-pending","actual":{"reason":error.to_string(),"authorMeaningEstablished":false}}],"canonicalTruth":false})))
        },
        Err(error)=>return Err(error)
    };
    let mut retained_size=crate::native_program::value_bytes(&baseline,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: actual authored witness memory")?;
    b.reserve(retained_size)?;
    if baseline["state"]=="unresolved"{
        let old=b.max_work;b.max_work=b.work.saturating_add(old.saturating_sub(b.work)/2);
        let alternative=b.with_live_scope(|b|{
            if proportional{
                let prior=&baseline["observations"][0]["actual"]["positiveSyntheticWitness"];
                if let Some(witness)=ratios::construct(candidate,prior,b,c)?{return Ok(Some(witness))}
                branches::construct_proportional(candidate,b,c)
            }else{branches::construct(candidate,b,c)}
        });b.max_work=old;
        match alternative{
            Ok(Some(witness))=>{
                let added=crate::native_program::value_bytes(&witness,b.max_bytes,0)?.checked_mul(2).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: actual alternative witness receipt")?;
                if b.reserve(added).is_ok(){
                    retained_size=retained_size.checked_add(added).ok_or("E_LIMIT: retained method witness")?;
                    baseline["state"]=json!("supported");
                    let detail=&mut baseline["observations"][0]["actual"];
                    let initial=detail["positiveSyntheticWitness"].take();detail["initialUnresolvedWitness"]=initial;
                    detail["positiveSyntheticWitness"]=witness["positiveSyntheticWitness"].clone();
                    detail["positiveAlternativeWitness"]=witness;
                    detail["negativeExercisesReferToInitialWitness"]=json!(true);
                }else{baseline["observations"][0]["actual"]["alternativeWitnessState"]=json!("resource-pending");}
            },
            Ok(None)=>{},
            Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>{
                baseline["observations"][0]["actual"]["alternativeWitnessState"]=json!("resource-pending");
            },
            Err(error)=>return Err(error)
        }
    }
    let extent=crate::native_program::value_bytes(&baseline,b.max_bytes,0)?;
    let final_size=extent.checked_add(256).ok_or("E_LIMIT: retained authored alternative witness")?;
    if final_size>retained_size{b.reserve(final_size-retained_size)?}else{b.release(retained_size-final_size)}
    Ok(Some(baseline))
}

fn diagnose_budgeted_policy(candidate:&Value,relational:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|diagnose_policy(candidate,relational,b,c));
    let report=match result{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
            Some(json!({"path":"/data/methodology/writtenPolicy","sourceRoot":Value::Null,"left":"written-policy-native-witness","right":"resource-pending",
                "predicate":"construct-executable-methodology-witness","metric":Value::Null,"state":"unresolved","exactSourceContradiction":false,
                "observations":[{"association":"methodology-witness-resource-pending","actual":{"reason":error.to_string(),"authorMeaningEstablished":false}}],"canonicalTruth":false}))
        },
        Err(error)=>return Err(error)
    };
    if let Some(report)=&report{
        let n=crate::native_program::value_bytes(report,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: methodology diagnostic retained receipt")?)?;
    }
    Ok(report)
}
pub(super) fn diagnose(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{diagnose_policy(candidate,false,b,c)}
fn diagnose_policy(candidate:&Value,relational:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    diagnose_policy_internal(candidate,relational,false,b,c)
}
fn diagnose_policy_internal(candidate:&Value,relational:bool,allow_empty:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if candidate["derivative"]!="K02"{return Ok(None)}
    let policy=&candidate["data"]["methodology"]["writtenPolicy"];
    let(Some(source),Some(rules))=(policy["source"].as_str(),policy["rules"].as_array())else{return Ok(None)};
    // Validate with the exact native rule interpreter first. If unavailable
    // or malformed, the existing owner-source admission path still decides.
    let mut metering_fault=false;
    if let Err(error)=crate::knowledge_native::written_rules::evaluate(policy,&Value::Null,&Value::Null,|cost|{
        let result=b.charge(cost,c);metering_fault|=result.is_err();result}){
        if metering_fault||c.load(std::sync::atomic::Ordering::Relaxed)||error.to_string().starts_with("E_RESOURCE"){return Err(error)}
        return Ok(None)
    }
    let mut groups=Groups::new();
    for rule in rules{
        b.charge(1,c)?;
        if rule["kind"]=="constraint"&&rule.get("exceptions").is_none(){collect(&rule["condition"],rule,&mut groups,b,c)?;}
    }
    let joint=if relational{Some(relations::construct(rules,&groups,b,c)?)}else{None};
    if !allow_empty&&groups.is_empty()&&joint.as_ref().is_none_or(|j|j.covered.is_empty()){return Ok(None)}
    let roster=rules.iter().map(|rule|json!({"id":rule["id"],"kind":rule["kind"],"span":rule["span"]})).collect::<Vec<_>>();
    let mut roster=roster;roster.sort_by(|a,z|a["id"].as_str().cmp(&z["id"].as_str()));
    let roster_digest=crate::operative::digest_metered("creator-written-methodology-rule-roster/1",&json!(roster),&mut|n|b.charge(n,c))?;
    let source_root=format!("{:x}",Sha256::digest(source.as_bytes()));
    let mut case=json!({});let mut native=json!({});let mut failures=Vec::new();let mut negative=BTreeMap::new();let mut collision=false;
    if let Some(joint)=&joint{
        for((side,path),value)in &joint.assignments{
            b.charge(1,c)?;collision|=!insert(if side=="case"{&mut case}else{&mut native},path,value.clone(),b,c)?;
        }
        failures.extend(joint.failures.iter().cloned());
        for((side,path),value)in &joint.exercised{negative.insert((side,path),value.clone());}
    }
    for((side,path),rows)in &groups{
        b.charge(1,c)?;
        if joint.as_ref().is_some_and(|j|j.covered.contains(&(side.clone(),path.clone()))){continue}
        let (value,contradiction,exercise)=if matches!(rows[0].value,Requirement::Order{..}){procedure(rows,b,c)?}else{let(v,e)=scalar(rows,b,c)?;(v,e,None)};
        if let Some(contradiction)=contradiction{
            failures.push(json!({"from":side,"path":path,"proof":contradiction,"requirements":exact_constraints(rows)}));
        }
        if let Some(v)=value{
            collision|=!insert(if side=="case"{&mut case}else{&mut native},path,v,b,c)?;
        }
        if let Some(v)=exercise{negative.insert((side,path),v);}
    }
    let positive=evaluate(policy,&case,&native,b,c)?;
    let mut trials=Vec::new();
    for((side,path),value)in negative{
        b.charge(1,c)?;
        let evaluation=b.with_live_scope(|b|{
            let n=crate::native_program::value_bytes(&case,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&native,b.max_bytes,0)?)
                .ok_or("E_LIMIT: methodology trial state")?;
            b.reserve(n.checked_mul(2).ok_or("E_LIMIT: methodology trial state")?)?;
            let mut probe_case=case.clone();let mut probe_native=native.clone();
            let root=if side=="case"{&mut probe_case}else{&mut probe_native};
            if let Some(slot)=root.pointer_mut(path){*slot=value.clone();}else if !insert(root,path,value.clone(),b,c)?{return Ok(None)}
            Ok(Some(evaluate(policy,&probe_case,&probe_native,b,c)?))
        })?;
        let Some(evaluation)=evaluation else{continue};
        let item=json!({"mutatedAddress":{"from":side,"path":path},"replacement":value,"actualEvaluatorResult":evaluation});
        let n=crate::native_program::value_bytes(&item,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: methodology negative exercise")?)?;trials.push(item);
    }
    let state=if !failures.is_empty(){"contradicted"}else if !collision&&positive["constraintsSatisfied"]==true{"supported"}else{"unresolved"};
    let mut implicated=BTreeSet::<String>::new();
    for failure in &failures{
        if let Some(edges)=failure["proof"]["cycle"].as_array(){
            for edge in edges{for rule in edge["rules"].as_array().into_iter().flatten(){if let Some(id)=rule.as_str(){implicated.insert(id.into());}}}
        }else{for requirement in failure["requirements"].as_array().into_iter().flatten(){if let Some(id)=requirement["rule"].as_str(){implicated.insert(id.into());}}}
    }
    let mut rule_digests=BTreeMap::new();let mut protected=BTreeMap::new();
    for rule in rules{
        let id=rule["id"].as_str().ok_or("E_INTEGRITY: validated methodology rule ID")?;
        let digest=crate::operative::digest_metered("creator-written-methodology-exact-rule/1",rule,&mut|n|b.charge(n,c))?;
        rule_digests.insert(id,digest.clone());
        if !implicated.contains(id){protected.insert(id,digest);}
    }
    let policy_digest=crate::operative::digest_metered("creator-written-methodology-exact-policy/1",policy,&mut|n|b.charge(n,c))?;
    let mut detail=json!({"sourceSha256":source_root,"policyDigest":policy_digest,"ruleRosterDigest":roster_digest,"exactRuleRoster":roster,
        "ruleDigests":rule_digests,"protectedNonimplicatedRules":protected,"impossibleNecessaryConstraints":failures,
        "positiveSyntheticWitness":{"case":case,"native":native,"actualEvaluatorResult":positive},"negativeProcedureExercises":trials,
        "stateAddressCollision":collision,"authorMeaningEstablished":false,"actualProductionQualityEstablished":false,
        "syntheticWitnessNotTrainingLabel":true});
    if let Some(joint)=&joint{
        detail["jointExactIntegerComparisonAddresses"]=json!(joint.covered);
        detail["jointRelationalNegativeExerciseAddresses"]=json!(joint.exercised.keys().collect::<Vec<_>>());
        let mut procedure=Vec::new();let mut relative=Vec::new();
        for trial in detail["negativeProcedureExercises"].take().as_array().into_iter().flatten(){
            let address=&trial["mutatedAddress"];
            let key=address["from"].as_str().zip(address["path"].as_str()).map(|(side,path)|(side.to_owned(),path.to_owned()));
            if key.is_some_and(|k|joint.exercised.contains_key(&k)){relative.push(trial.clone());}else{procedure.push(trial.clone());}
        }
        detail["negativeProcedureExercises"]=json!(procedure);
        detail["negativeRelationalExercises"]=json!(relative);
    }
    let row=json!({"path":"/data/methodology/writtenPolicy","sourceRoot":source_root,"left":"written-policy-native-witness","right":roster_digest,
        "predicate":"construct-executable-methodology-witness","metric":Value::Null,"state":state,"exactSourceContradiction":state=="contradicted",
        "observations":[{"association":"exact-native-written-methodology-witness","actual":detail}],"canonicalTruth":false});
    let n=crate::native_program::value_bytes(&row,b.max_bytes,0)?;b.reserve(n.checked_add(512).ok_or("E_LIMIT: methodology validation receipt")?)?;
    Ok(Some(row))
}

#[cfg(test)]mod tests{
    use super::*;
    fn candidate(order:&[(&str,&str,&str)],metrics:&[(&str,&str,i64)])->Value{
        let source="Draft the outline. Establish scene. Resolve conflict. Preserve a clear ending.";
        let mut rules=Vec::new();
        for(id,a,z)in order{
            rules.push(json!({"id":id,"kind":"constraint","span":{"startByte":0,"endByte":source.len()},
                "condition":{"procedure":{"trace":{"from":"native","path":"/writing/steps"},"before":a,"after":z}}}));
        }
        for(id,op,value)in metrics{
            rules.push(json!({"id":id,"kind":"constraint","span":{"startByte":0,"endByte":source.len()},
                "condition":{"from":"native","path":"/writing/sceneCount","op":op,"value":value}}));
        }
        json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":{"schema":"asterion.written-method-rules/6","source":source,"rules":rules}}}})
    }
    #[test]fn procedural_and_numeric_witnesses_are_actual_policy_evaluations()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64*1024*1024,10_000_000);
        let valid=candidate(&[("a","outline","scene"),("b","scene","conflict"),("c","conflict","ending")],
            &[("min","ge",3),("max","le",4),("except-three","ne",3)]);
        let proof=diagnose(&valid,&mut b,&c)?.unwrap();assert_eq!(proof["state"],"supported");
        let actual=&proof["observations"][0]["actual"];
        assert_eq!(actual["positiveSyntheticWitness"]["native"]["writing"]["steps"],json!(["outline","scene","conflict","ending"]));
        assert_eq!(actual["positiveSyntheticWitness"]["native"]["writing"]["sceneCount"],4);
        assert_eq!(actual["positiveSyntheticWitness"]["actualEvaluatorResult"]["constraintsSatisfied"],true);
        assert_eq!(actual["negativeProcedureExercises"][0]["actualEvaluatorResult"]["constraintsSatisfied"],false);
        assert_eq!(actual["authorMeaningEstablished"],false);
        Ok(())
    }
    #[test]fn contradictions_are_mathematical_not_failed_random_sampling()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64*1024*1024,10_000_000);
        let invalid=candidate(&[("a","outline","scene"),("b","scene","conflict"),("c","conflict","outline"),("end","conflict","ending")],
            &[("low","gt",5),("high","lt",6)]);
        let proof=diagnose(&invalid,&mut b,&c)?.unwrap();assert_eq!(proof["state"],"contradicted");
        let detail=&proof["observations"][0]["actual"];
        let failures=detail["impossibleNecessaryConstraints"].as_array().unwrap();assert_eq!(failures.len(),2);
        let cycle=failures.iter().find(|f|f["proof"]["reason"]=="strict-procedure-order-cycle").unwrap();
        assert_eq!(cycle["proof"]["cycle"].as_array().unwrap().len(),3);
        assert!(detail["protectedNonimplicatedRules"].get("end").is_some());
        assert!(failures.iter().any(|f|f["proof"]["reason"]=="empty-exact-integer-interval"));
        Ok(())
    }
    #[test]fn exceptions_and_preferences_do_not_become_unconditional_obligations()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64*1024*1024,10_000_000);
        let mut policy=candidate(&[("a","outline","scene"),("b","scene","outline")],&[("p","ge",3),("q","lt",3)]);
        let rules=policy["data"]["methodology"]["writtenPolicy"]["rules"].as_array_mut().unwrap();
        rules[1]["exceptions"]=json!([{"from":"case","path":"/writing/exception","op":"eq","value":true}]);
        rules[3]["kind"]=json!("preference");
        let report=diagnose(&policy,&mut b,&c)?.unwrap();assert_eq!(report["state"],"unresolved");
        assert_eq!(report["observations"][0]["actual"]["impossibleNecessaryConstraints"],json!([]));
        Ok(())
    }
    #[test]fn native_corrective_selection_preserves_author_source_and_nonimplicated_rules()->Result<()>{
        use crate::owned_decode::creator_tree;
        let c=AtomicBool::new(false);let mut b=Budget::new(64*1024*1024,10_000_000);
        let invalid=candidate(&[("a","outline","scene"),("b","scene","conflict"),("c","conflict","outline"),("end","conflict","ending")],&[("count","ge",3)]);
        let fixed=candidate(&[("a","outline","scene"),("b","scene","conflict"),("c","outline","conflict"),("end","conflict","ending")],&[("count","ge",3)]);
        let altered=candidate(&[("a","outline","scene"),("b","scene","conflict"),("c","outline","conflict"),("end","outline","ending")],&[("count","ge",3)]);
        let wrap=|mut candidate:Value|->Result<Value>{
            for key in ["objects","relations","assertions","mechanisms","uncertainty"]{candidate[key]=json!([]);}
            for key in ["content","discovery","exports","operations"]{candidate[key]=json!({});}
            Ok(json!({"complete":true,"values":[{"value":creator_tree::type_proposal(&candidate)?}]}))
        };
        let context=json!({"task":{"objective":{"goals":{"writtenMethodology":true}},"evidence":[]}});
        let original=super::super::ground_methodology(&wrap(invalid)?,&context,&mut b,&c)?;
        let revised=super::super::ground_methodology(&wrap(fixed)?,&context,&mut b,&c)?;
        let unrelated=super::super::ground_methodology(&wrap(altered)?,&context,&mut b,&c)?;
        assert_eq!(original["bounded_search"]["sourceGrounding"]["recoverableContradicted"],1);
        assert_eq!(revised["bounded_search"]["sourceGrounding"]["supported"],1);
        assert_eq!(super::super::choose(&original,&unrelated,&mut b,&c)?,original);
        assert_eq!(super::super::choose(&original,&revised,&mut b,&c)?["values"][0]["composition"]["repairedClaims"],1);
        Ok(())
    }

    #[test]fn joint_relative_operands_construct_actual_witness_and_exact_impossible_cycle()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="Measure setup and payoff; preserve ordering and exact minimum.";
        let rule=|id:&str,condition:Value|json!({"id":id,"kind":"constraint","span":{"startByte":0,"endByte":source.len()},"condition":condition});
        let compare=|left:&str,right:&str,op:&str|json!({"compare":{
            "left":{"from":"native","path":left},"right":{"from":"native","path":right},"op":op}});
        let mut q=json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":{"schema":"asterion.written-method-rules/6","source":source,
            "rules":[rule("a",compare("/setup","/payoff","lt")),rule("b",compare("/payoff","/ending","le")),
                rule("minimum",json!({"from":"native","path":"/setup","op":"ge","value":5}))]}}}});
        let old=diagnose(&q,&mut b,&c)?.unwrap();assert_eq!(old["state"],"unresolved");
        let actual=diagnose_relational_budgeted(&q,&mut b,&c)?.unwrap();
        assert_eq!(actual["state"],"supported");
        let witness=&actual["observations"][0]["actual"]["positiveSyntheticWitness"];
        assert_eq!(witness["actualEvaluatorResult"]["constraintsSatisfied"],true);
        assert!(witness["native"]["setup"].as_i64().unwrap()>=5);
        assert!(witness["native"]["payoff"].as_i64()>witness["native"]["setup"].as_i64());
        let rows=&actual["observations"][0]["actual"]["negativeRelationalExercises"];
        assert!(!rows.as_array().unwrap().is_empty());assert_eq!(rows[0]["actualEvaluatorResult"]["constraintsSatisfied"],false);
        q["data"]["methodology"]["writtenPolicy"]["rules"].as_array_mut().unwrap().push(rule("impossible",compare("/ending","/setup","le")));
        let impossible=diagnose_relational_budgeted(&q,&mut b,&c)?.unwrap();
        assert_eq!(impossible["state"],"contradicted");assert_eq!(impossible["exactSourceContradiction"],true);
        let proof=&impossible["observations"][0]["actual"];
        assert_eq!(proof["impossibleNecessaryConstraints"][0]["proof"]["reason"],"strict-integer-relational-positive-cycle");
        assert!(proof["protectedNonimplicatedRules"].get("minimum").is_some());
        Ok(())
    }

    #[test]fn alternate_source_rule_witness_rechecks_original_nested_boolean_policy()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,50_000_000);
        let source="Either choose a short setup or establish the full scene and one of two ending modes.";
        let term=|path:&str,op:&str,value:i64|json!({"from":"native","path":path,"op":op,"value":value});
        let rule=|id:&str,condition:Value|json!({"id":id,"kind":"constraint","span":{"startByte":0,"endByte":source.len()},"condition":condition});
        let mut q=json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":{"schema":"asterion.written-method-rules/6","source":source,
            "rules":[rule("minimum",term("/setup","ge",5)),rule("alternatives",json!({"any":[term("/setup","le",3),
                {"all":[term("/scene","ge",4),{"any":[term("/ending","eq",2),term("/ending","eq",3)]}]}]}))]}}}});
        let prior=diagnose_relational_budgeted(&q,&mut b,&c)?.unwrap();assert_eq!(prior["state"],"unresolved");
        let actual=diagnose_branching_budgeted(&q,&mut b,&c)?.unwrap();assert_eq!(actual["state"],"supported");
        let old=&prior["observations"][0]["actual"];let new=&actual["observations"][0]["actual"];
        assert_eq!(new["policyDigest"],old["policyDigest"]);assert_eq!(new["ruleDigests"],old["ruleDigests"]);
        let witness=&new["positiveAlternativeWitness"];assert_eq!(witness["actualBranchesExercised"],2);
        assert_eq!(witness["selectedBranches"][0]["choiceOrdinal"],1);
        assert_eq!(witness["originalPolicyUnmodified"],true);
        let positive=&new["positiveSyntheticWitness"];
        assert_eq!(positive["actualEvaluatorResult"]["constraintsSatisfied"],true);
        assert_eq!(positive["native"]["scene"],4);assert_eq!(positive["native"]["ending"],2);
        q["data"]["methodology"]["writtenPolicy"]["rules"][1]["condition"]=json!({"any":[term("/setup","lt",0),term("/setup","le",3)]});
        let unresolved=diagnose_branching_budgeted(&q,&mut b,&c)?.unwrap();
        assert_eq!(unresolved["state"],"unresolved");assert_eq!(unresolved["exactSourceContradiction"],false);Ok(())
    }

}
