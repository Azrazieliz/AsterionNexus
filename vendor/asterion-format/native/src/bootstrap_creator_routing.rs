//! Keep one resource-selected Creator route across actual nested context,
//! construction and interpretation invocations. Every routed numeric call
//! verifies the returned pruning receipt before its result can be consumed.
use super::*;
use crate::native_session::text_specialists as specialists;
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn route()->Value{json!({"op":"get","value":{"op":"input","path":""},"path":"/textSpecialistRoute","default":constant(Value::Null)})}
fn get(v:Value,path:&str)->Value{json!({"op":"get","value":v,"path":path})}
fn equal(a:Value,z:Value)->Value{json!({"op":"compare","operator":"eq","args":[a,z]})}
fn record(v:Value)->Value{json!({"op":"record","fields":v})}
fn variable(name:&str)->Value{json!({"op":"var","name":name})}
fn requested(id:&str,field:&str)->Value{get(route(),&format!("/heads/{id}/{field}"))}
fn merge(a:Value,z:Value)->Value{json!({"op":"merge","replace":true,"args":[a,z]})}
/// Discover exact optional residuals in the actual emitted signed programs.
/// No placeholder role, invented mechanism or raw graph count is authority.
pub(super) fn declarations(em:&Emitter<'_>,ids:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=serde_json::Map::new();
    for id in ids.as_object().into_iter().flatten().filter_map(|(_,v)|v.as_str()){
        b.branch()?;let mech=&em.records["mechanisms"][id];let Some(program)=mech["payload"]["program"].as_str()else{continue};
        let program=&em.records["objects"][program]["payload"];let graph=specialists::graph(program);
        if !graph["nodes"].is_array(){continue;}
        let declared=specialists::declared(graph)?;if declared.is_empty(){continue;}
        result.insert(id.to_owned(),json!({"declared":declared,"sequence":program["encoder"].is_object()||program["forward"].is_object()}));
    }Ok(Value::Object(result))
}
fn rewrite(v:&mut Value,heads:&Value,forward:&BTreeSet<&str>,visited:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;
    if v["op"]=="native.invoke"{
        let operation=v.pointer("/request/fields/operation/value").and_then(Value::as_str).map(str::to_owned);
        if let Some(id)=operation{
            let descriptor=heads.get(&id);
            let forwards=forward.contains(id.as_str());
            if descriptor.is_some()||forwards{
                let mut original=v.clone();
                // Any nested expression in the original branch still needs
                // its own conditional routing if it has an actual head.
                let original_args=original.pointer_mut("/request/fields/inputs").ok_or("E_MODEL: actual Creator routed invocation")?;
                rewrite(original_args,heads,forward,visited,b)?;
                let mut routed=original.clone();let args=routed.pointer_mut("/request/fields/inputs").unwrap().take();
                if forwards{
                    routed["request"]["fields"]["inputs"]=merge(args,record(json!({"textSpecialistRoute":route()})));
                    let name="actualCreatorDecoderRoute";let result=variable(name);let execution=get(result.clone(),"/result/textSpecialistExecution");
                    let check=json!({"op":"and","items":[equal(get(execution.clone(),"/schema"),constant(json!("asterion.creator-text-specialist-execution/1"))),
                        equal(get(execution.clone(),"/revision"),get(route(),"/revision")),equal(get(execution.clone(),"/selected"),get(route(),"/selected")),
                        equal(get(execution,"/allInvokedReceiptsChecked"),constant(json!(true)))]});
                    *v=json!({"op":"if","condition":equal(route(),constant(Value::Null)),"then":original,
                        "else":{"op":"let","bindings":[{"name":name,"value":routed}],"body":{"op":"assert","code":"actual-acquired-Creator-decoder-route-receipt","condition":check,"value":result}}});
                    visited.insert(id);return Ok(())
                }
                let desc=descriptor.unwrap();let controls=record(json!({"activeSpecialists":requested(&id,"selected")}));
                let args=if desc["sequence"]==true{merge(args,record(json!({"controls":controls})))}else{record(json!({"tensors":args,"controls":controls}))};
                routed["request"]["fields"]["inputs"]=args;
                let name=format!("actualCreatorRoute_{}",id.replace([':', '-'],"_"));let result=variable(&name);
                let receipt=get(result.clone(),"/result/specialistRouting");
                let matching=json!({"op":"filter","value":constant(desc["declared"].clone()),"itemName":"specialty",
                    "body":{"op":"compare","operator":"in","args":[variable("specialty"),get(route(),"/selected")]}});
                let check=json!({"op":"and","items":[
                    equal(get(route(),"/policy"),constant(json!(crate::native_session::text_specialists::POLICY))),
                    equal(get(route(),"/profile"),constant(json!("E09"))),
                    equal(get(route(),"/revision"),get(result.clone(),"/revision")),
                    equal(requested(&id,"selected"),matching),
                    equal(get(receipt.clone(),"/schema"),constant(json!("asterion.explicit-specialist-route/1"))),
                    equal(get(receipt.clone(),"/active"),requested(&id,"selected")),
                    equal(get(receipt.clone(),"/activeParameterElements"),requested(&id,"activeParameterElements")),
                    equal(get(receipt.clone(),"/totalParameterElements"),requested(&id,"totalParameterElements")),
                    equal(get(receipt,"/competenceVerified"),constant(json!(false)))
                ]});
                *v=json!({"op":"if","condition":equal(route(),constant(Value::Null)),"then":original,
                    "else":{"op":"let","bindings":[{"name":name,"value":routed}],
                        "body":{"op":"assert","code":"actual-acquired-Creator-specialist-receipt","condition":check,"value":result}}});
                visited.insert(id);return Ok(())
            }
        }
    }
    match v{Value::Array(a)=>for item in a{rewrite(item,heads,forward,visited,b)?;},Value::Object(m)=>for value in m.values_mut(){rewrite(value,heads,forward,visited,b)?;},_=>{}}Ok(())
}
pub(super) fn bind(program:&mut Value,heads:&Value,forward:Option<&str>,b:&mut Budget<'_>)->Result<()>{
    bind_proposal(program,heads,&forward.into_iter().collect(),b)
}
pub(super) fn bind_proposal(program:&mut Value,heads:&Value,forward:&BTreeSet<&str>,b:&mut Budget<'_>)->Result<()>{
    if heads.as_object().is_some_and(|m|!m.is_empty()){
        let mut visited=BTreeSet::new();rewrite(program,heads,forward,&mut visited,b)?;
        // A wrapper may execute only a subset of its possible calls. Report
        // that all invoked routed calls were checked, never all plan heads
        // executed. Each nested assertion used the returned numeric receipt.
        let body=program["body"].take();let result=variable("actualCreatorRoutedOutput");
        let execution=record(json!({"schema":constant(json!("asterion.creator-text-specialist-execution/1")),"revision":get(route(),"/revision"),
            "selected":get(route(),"/selected"),"possibleCheckedMechanisms":constant(json!(visited)),"allInvokedReceiptsChecked":constant(json!(true)),
            "competenceVerified":constant(json!(false))}));
        program["body"]=json!({"op":"let","bindings":[{"name":"actualCreatorRoutedOutput","value":body}],
            "body":{"op":"if","condition":equal(route(),constant(Value::Null)),"then":result,"else":merge(result,record(json!({"textSpecialistExecution":execution})))}});
    }
    Ok(())
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn routed_creator_calls_verify_actual_receipt_before_forwarding()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&stop);
        let heads=json!({"fixture:context":{"declared":["focus"],"sequence":true}});
        let mut program=json!({"body":{"op":"native.invoke","request":{"fields":{"operation":{"op":"const","value":"fixture:context"},"inputs":{"op":"record","fields":{}}}}}});
        bind(&mut program,&heads,None,&mut b)?;
        let text=program.to_string();assert!(text.contains("actual-acquired-Creator-specialist-receipt")&&text.contains("activeParameterElements")&&
            text.contains("totalParameterElements")&&text.contains("allInvokedReceiptsChecked"));
        Ok(())
    }
}
