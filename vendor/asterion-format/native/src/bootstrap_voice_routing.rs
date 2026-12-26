//! Route the acquired Voice producer's actual nested head invocations.
//! Every invoked head validates the numeric kernel's returned receipt;
//! a declared selection alone is never reported as actual activation.
use super::*;
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn input()->Value{json!({"op":"get","value":{"op":"input","path":""},"path":"/audioSpecialistRoute","default":constant(Value::Null)})}
fn get(value:Value,path:&str)->Value{json!({"op":"get","value":value,"path":path})}
fn equal(a:Value,z:Value)->Value{json!({"op":"compare","operator":"eq","args":[a,z]})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn variable(name:&str)->Value{json!({"op":"var","name":name})}
fn choice(head:&str,field:&str)->Value{get(input(),&format!("/heads/{head}/{field}"))}
fn rewrite(v:&mut Value,heads:&Value,visited:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;
    if v["op"]=="native.invoke"{
        let operation=v.pointer("/request/fields/operation/value").and_then(Value::as_str);
        let head=heads.as_object().and_then(|rows|rows.iter().find(|(_,row)|row["mechanism"].as_str()==operation))
            .map(|(key,row)|(key.clone(),row.clone()));
        if let Some((head,descriptor))=head{
            let original=v.clone();
            let mut routed=v.clone();
            let mut args=routed.pointer_mut("/request/fields/inputs").ok_or("E_MODEL: exact Voice routed invocation")?.take();
            rewrite(&mut args,heads,visited,b)?;
            let controls=record(json!({"activeSpecialists":choice(&head,"selected")}));
            let args=if descriptor["sequence"]==true{
                json!({"op":"merge","replace":true,"args":[args,record(json!({"controls":controls}))]})
            }else{record(json!({"tensors":args,"controls":controls}))};
            routed["request"]["fields"]["inputs"]=args;
            let name=format!("actualAudioRoute_{}",head.replace('-',"_"));
            let result=variable(&name);
            let receipt=get(result.clone(),"/result/specialistRouting");
            let check=json!({"op":"and","items":[
                equal(get(receipt.clone(),"/schema"),constant(json!("asterion.explicit-specialist-route/1"))),
                equal(get(receipt.clone(),"/active"),choice(&head,"selected")),
                equal(get(receipt.clone(),"/activeParameterElements"),choice(&head,"activeParameterElements")),
                equal(get(receipt.clone(),"/totalParameterElements"),choice(&head,"totalParameterElements")),
                equal(get(receipt,"/competenceVerified"),constant(json!(false)))
            ]});
            *v=json!({"op":"if","condition":equal(input(),constant(Value::Null)),"then":original,
                "else":{"op":"let","bindings":[{"name":name,"value":routed}],
                    "body":{"op":"assert","code":"actual-acquired-Voice-specialist-receipt","condition":check,"value":result}}});
            visited.insert(head);
            return Ok(())
        }
    }
    match v{
        Value::Array(rows)=>for row in rows{rewrite(row,heads,visited,b)?;},
        Value::Object(rows)=>for row in rows.values_mut(){rewrite(row,heads,visited,b)?;},
        _=>{}
    }Ok(())
}
pub(super) fn bind(program:&mut Value,heads:&Value,planning:bool,b:&mut Budget<'_>)->Result<bool>{
    if heads.as_object().is_none_or(|rows|rows.is_empty()){return Ok(false)}
    let mut visited=BTreeSet::new();rewrite(program,heads,&mut visited,b)?;
    let required=if planning{["context","phonology","performance","singing-performance"].as_slice()}
        else{["context","phonology","performance","singing-performance","performance-context","flow","decode"].as_slice()};
    for key in required{if heads.get(key).is_some()&&!visited.contains(*key){return Err("E_MODEL: optional acquired Voice head did not reach actual controller".into())}}
    // No false aggregate actual activation: this is the requested route
    // whose individual invoked kernels independently asserted their proof.
    if planning{
        program["body"]["value"]["body"]["fields"]["audioSpecialistSelection"]=input();
    }else{
        let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut)
            .ok_or("E_MODEL: Voice specialist selection provenance")?;
        fields.insert("audioSpecialistSelection".into(),input());
    }
    Ok(true)
}
