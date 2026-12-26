//! Explicit optional E08 specialist activation for the uncalibrated private
//! Genesis producer. Each acquired head receives only the specialist IDs it
//! really owns. Existing calibrated identity mechanisms do not use this route:
//! their confidence cannot be transferred to a different active computation.
use super::*;

pub(super) fn declarations(graph:&Value)->Result<BTreeSet<String>>{
    let mut ids=BTreeSet::new();for row in graph["nodes"].as_array().ok_or("E_MODEL: actual E08 acquired graph")?{
        let Some(value)=row["attrs"].get("optionalSpecialist")else{continue;};
        let id=value.as_str().filter(|v|!v.is_empty()&&v.len()<=128&&v.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
            .ok_or("E_TYPE: actual acquired E08 specialist identity")?;
        if row["op"]!="add"||row["inputs"].as_array().is_none_or(|v|v.len()!=2){return Err("E_MODEL: E08 specialist is not an exact additive residual".into());}
        ids.insert(id.to_owned());
    }Ok(ids)
}
/// A nested tensor invocation accepts its historical flat ports or the
/// kernel's actual tensors/controls envelope. Never require both copies of
/// a large original image or hidden tensor just to route an optional branch.
pub(super) fn routed_boundary(boundary:&mut Value,ports:&[&str]){
    boundary["preconditions"]=json!(ports.iter().map(|name|json!({"op":"or","terms":[
        {"op":"present","value":{"path":format!("/{name}")}},
        {"op":"present","value":{"path":format!("/tensors/{name}")}}]})).collect::<Vec<_>>());
}
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn selection()->Value{json!({"op":"get","value":{"op":"input","path":""},"path":"/activeSpecialists","default":constant(Value::Null)})}
fn compare(op:&str,a:Value,z:Value)->Value{json!({"op":"compare","operator":op,"args":[a,z]})}
fn record(row:Value)->Value{json!({"op":"record","fields":row})}
fn filter_selected(declared:&Value)->Value{
    json!({"op":"filter","value":selection(),"itemName":"selectedSpecialist",
        "body":compare("in",json!({"op":"var","name":"selectedSpecialist"}),constant(declared.clone()))})
}
fn rewrite(value:&mut Value,heads:&BTreeMap<String,Value>,visited:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()> {
    b.charge(1,0)?;
    if value["op"]=="native.invoke"{
        if let Some(operation)=value.pointer("/request/fields/operation/value").and_then(Value::as_str){
            if let Some(declared)=heads.get(operation){
                let operation=operation.to_owned();
                let mut saved=value.pointer_mut("/request/fields/inputs").ok_or("E_MODEL: exact E08 specialist input envelope")?.take();
                rewrite(&mut saved,heads,visited,b)?;
                // The exact same tensor-producing expression is evaluated
                // once, only inside the selected branch. None preserves the
                // historic full route; an explicit [] bypasses all optional
                // residuals of the actual acquired head.
                let wrapped=json!({"op":"if","condition":compare("eq",selection(),constant(Value::Null)),"then":saved.clone(),
                    "else":record(json!({"tensors":saved,"controls":record(json!({"activeSpecialists":filter_selected(declared)}))}))});
                value["request"]["fields"]["inputs"]=wrapped;visited.insert(operation);
                return Ok(());
            }
        }
    }
    match value{Value::Array(rows)=>for row in rows{rewrite(row,heads,visited,b)?;},
        Value::Object(rows)=>for row in rows.values_mut(){rewrite(row,heads,visited,b)?;},_=>{}}
    Ok(())
}
pub(super) fn route(program:&mut Value,refs:&Value,b:&mut Budget<'_>)->Result<bool>{
    let Some(by_head)=refs["specialistDeclarations"].as_object()else{return Ok(false);};
    let mut heads=BTreeMap::new();let mut all=BTreeSet::<String>::new();
    for (name,declared) in by_head{
        let ids=declared.as_array().ok_or("E_MODEL: actual E08 head specialist roster")?;
        if ids.is_empty(){continue;}
        for id in ids{all.insert(id.as_str().ok_or("E_TYPE: acquired specialist identity")?.to_owned());}
        heads.insert(nonempty(refs,name)?.to_owned(),declared.clone());
    }
    if all.is_empty(){return Ok(false);}
    let mut visited=BTreeSet::new();rewrite(program,&heads,&mut visited,b)?;
    if visited.len()!=heads.len()||heads.keys().any(|name|!visited.contains(name)){
        return Err("E_MODEL: actual acquired specialist head is not reached by E08 production".into());
    }
    // Validate the requested set before any original decoding or learned
    // invocation. Each actual head sees only its intersected declarations.
    let chosen=selection();let valid=json!({"op":"and","items":[
        compare("eq",json!({"op":"length","value":chosen.clone()}),json!({"op":"length","value":{"op":"unique","value":chosen.clone()}})),
        compare("eq",json!({"op":"length","value":chosen.clone()}),json!({"op":"length","value":filter_selected(&json!(all))}))]});
    let selected=json!({"op":"if","condition":compare("eq",chosen.clone(),constant(Value::Null)),"then":constant(Value::Null),
        "else":{"op":"assert","code":"exact-E08-signed-optional-specialist-roster","condition":valid,"value":chosen}});
    let bindings=program.pointer_mut("/body/value/bindings").and_then(Value::as_array_mut).ok_or("E_MODEL: E08 route selection scope")?;
    bindings.insert(0,json!({"name":"verifiedSpecialistRoute","value":selected}));
    // The selection describes the actual graph calls in this uncalibrated
    // mechanism. It is not a calibrated identity decision or a claim that
    // omitting a trained branch preserves recognition quality.
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut)
        .ok_or("E_MODEL: E08 route evidence payload")?;
    fields.insert("specialistRoute".into(),record(json!({"selected":{"op":"var","name":"verifiedSpecialistRoute"},
        "declaredByHead":constant(refs["specialistDeclarations"].clone()),
        "identityCalibration":constant(json!("unavailable-until-exact-active-route-independently-qualified")),"canonicalWrite":constant(json!(false))})));
    Ok(true)
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn each_actual_tensor_head_receives_only_its_signed_optional_subset()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut template:Value=serde_json::from_slice(include_bytes!("bootstrap_recognition.json"))?;
        let program=&mut template["recognition"];
        let refs=json!({"perception":"@perception","native-construction":"@native-construction","native-evidence":"@native-evidence",
            "specialistDeclarations":{"perception":["subject","visual"],"native-construction":["taxonomy"],"native-evidence":["writing"]}});
        let original=program.clone();
        assert!(!route(program,&json!({}),&mut b)?);assert_eq!(*program,original);
        assert!(route(program,&refs,&mut b)?);
        let text=serde_json::to_string(program)?;
        assert!(text.contains("exact-E08-signed-optional-specialist-roster")&&text.contains("activeSpecialists")&&text.contains("unavailable-until-exact-active-route-independently-qualified"));
        assert_eq!(program.pointer("/body/value/bindings/0/name"),Some(&json!("verifiedSpecialistRoute")));
        fn verify(v:&Value,refs:&Value,visited:&mut BTreeSet<String>){
            if v["op"]=="native.invoke"{
                let operation=v.pointer("/request/fields/operation/value").and_then(Value::as_str).unwrap_or("");
                let key=operation.trim_start_matches('@');
                if let Some(declared)=refs["specialistDeclarations"].get(key){
                    let inputs=&v["request"]["fields"]["inputs"];
                    assert_eq!(inputs["op"],"if");
                    assert_eq!(inputs["else"]["fields"]["controls"]["fields"]["activeSpecialists"]["body"]["args"][1]["value"],*declared);
                    visited.insert(key.to_owned());
                }
            }
            match v{Value::Array(a)=>for z in a{verify(z,refs,visited);},Value::Object(a)=>for z in a.values(){verify(z,refs,visited);},_=>{}}
        }
        let mut visited=BTreeSet::new();verify(program,&refs,&mut visited);assert_eq!(visited.len(),3);
        let mut missing=original;
        let mut wrong=refs.clone();wrong["perception"]=json!("not-an-actual-head");
        assert!(route(&mut missing,&wrong,&mut b).is_err());
        let mut boundary=json!({});routed_boundary(&mut boundary,&["image","native"]);
        assert_eq!(boundary["preconditions"][0]["terms"][1]["value"]["path"],"/tensors/image");
        Ok(())
    }
}
