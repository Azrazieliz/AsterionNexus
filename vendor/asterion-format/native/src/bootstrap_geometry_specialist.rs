//! E03 ordinary acquired controller routes only the optional residual IDs
//! owned by each actual production head. Legacy source programs remain
//! identical when there are no optional acquired branches.
use super::*;

pub(super) fn declarations(graph:&Value)->Result<Vec<String>>{
    let mut ids=BTreeSet::new();
    for row in graph["nodes"].as_array().ok_or("E_MODEL: actual E03 specialist graph")?{
        if let Some(value)=row["attrs"].get("optionalSpecialist"){
            if row["op"]!="add"||row["inputs"].as_array().is_none_or(|v|v.len()!=2){
                return Err("E_MODEL: E03 specialist must be additive".into());
            }
            ids.insert(value.as_str().ok_or("E_TYPE: actual E03 specialist identity")?.to_owned());
        }
    }
    Ok(ids.into_iter().collect())
}
pub(super) fn tensor_boundary(boundary:&mut Value,graph:&Value)->Result<()>{
    if declarations(graph)?.is_empty(){return Ok(());}
    let ports=graph["inputs"].as_object().ok_or("E_MODEL: actual spatial specialist inputs")?;
    boundary["preconditions"]=json!(ports.keys().map(|name|json!({"op":"or","terms":[
        {"op":"present","value":{"path":format!("/{name}")}},
        {"op":"present","value":{"path":format!("/tensors/{name}")}}]})).collect::<Vec<_>>());
    Ok(())
}
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn selection()->Value{json!({"op":"get","value":{"op":"input","path":""},"path":"/activeSpecialists","default":constant(Value::Null)})}
fn selected()->Value{json!({"op":"var","name":"verifiedSpatialSpecialistRoute"})}
fn contains(declared:&Value)->Value{json!({"op":"compare","operator":"in",
    "args":[{"op":"var","name":"selectedSpatialSpecialist"},constant(declared.clone())]})}
fn intersect(declared:&Value)->Value{
    json!({"op":"filter","value":selected(),"itemName":"selectedSpatialSpecialist","body":contains(declared)})
}
fn rewrite(v:&mut Value,by_role:&BTreeMap<&str,Value>,visited:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;
    if v["op"]=="native.invoke"{
        let prefix="geometry-acquired:geometry-production/";
        let role=v.pointer("/request/fields/operation/value/nativeRef").and_then(Value::as_str)
            .and_then(|op|op.strip_prefix(prefix)).map(str::to_owned);
        if let Some(role)=role{
            if let Some(ids)=by_role.get(role.as_str()){
                let mut input=v.pointer_mut("/request/fields/inputs").ok_or("E_MODEL: E03 acquired head invocation inputs")?.take();
                rewrite(&mut input,by_role,visited,b)?;
                let active=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[selected(),constant(Value::Null)]},
                    "then":constant(ids.clone()),"else":intersect(ids)});
                let controls=record(json!({"activeSpecialists":active}));
                v["request"]["fields"]["inputs"]=if matches!(role.as_str(),"context"|"surface"|"assembly-layout"|"assembly-page"|"articulated-layout"|"articulated-page"|"rig-construction"|"reference-correspondence"){
                    json!({"op":"merge","args":[input,record(json!({"controls":controls}))],"replace":true})
                }else{record(json!({"tensors":input,"controls":controls}))};
                visited.insert(role);return Ok(());
            }
        }
    }
    match v{
        Value::Array(rows)=>for row in rows{rewrite(row,by_role,visited,b)?;},
        Value::Object(rows)=>for row in rows.values_mut(){rewrite(row,by_role,visited,b)?;},
        _=>()
    }
    Ok(())
}
fn bind_evidence(v:&mut Value,receipt:&Value)->bool{
    if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){
        if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
            fields.insert("spatialSpecialistRoute".into(),receipt.clone());return true;
        }
    }
    match v{
        Value::Array(rows)=>rows.iter_mut().any(|row|bind_evidence(row,receipt)),
        Value::Object(rows)=>rows.values_mut().any(|row|bind_evidence(row,receipt)),
        _=>false
    }
}
pub(super) fn route(program:&mut Value,heads:&BTreeMap<&'static str,Value>,boundary:&mut Value,b:&mut Budget<'_>)->Result<bool>{
    let mut by_role=BTreeMap::new();
    for(&role,graph)in heads{
        let ids=declarations(graph)?;
        if !ids.is_empty(){by_role.insert(role,json!(ids));}
    }
    if let Some(ids)=by_role.get("surface").cloned(){by_role.insert("assembly-layout",ids.clone());by_role.insert("assembly-page",ids.clone());by_role.insert("articulated-layout",ids.clone());by_role.insert("articulated-page",ids);}
    if by_role.is_empty(){return Ok(false);}
    let mut visited=BTreeSet::new();
    rewrite(program,&by_role,&mut visited,b)?;
    if visited.is_empty(){return Ok(false);}
    let mut actual=BTreeMap::<String,Value>::new();let mut all=BTreeSet::new();
    for role in &visited{
        let ids=&by_role[role.as_str()];
        for item in ids.as_array().unwrap(){all.insert(item.as_str().unwrap().to_owned());}
        actual.insert(role.clone(),ids.clone());
    }
    let chosen=selection();
    let subset=json!({"op":"filter","value":chosen.clone(),"itemName":"selectedSpatialSpecialist","body":contains(&json!(all))});
    let valid=json!({"op":"and","items":[
        {"op":"compare","operator":"eq","args":[{"op":"length","value":chosen.clone()},{"op":"length","value":{"op":"unique","value":chosen.clone()}}]},
        {"op":"compare","operator":"eq","args":[{"op":"length","value":chosen.clone()},{"op":"length","value":subset}]}
    ]});
    let value=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[chosen.clone(),constant(Value::Null)]},
        "then":constant(Value::Null),"else":{"op":"assert","condition":valid,"value":chosen,"code":"exact-E03-available-specialist-roster"}});
    program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: E03 source controller bindings")?
        .insert(0,json!({"name":"verifiedSpatialSpecialistRoute","value":value}));
    if !bind_evidence(program,&record(json!({"requested":selected(),"declaredByInvokedHead":constant(json!(actual)),
        "mode":constant(json!("actual-role-local-residual-route")),"competenceVerified":constant(json!(false))}))){
        return Err("E_MODEL: E03 original construction cannot retain actual route".into());
    }
    boundary["inputs"]["activeSpecialists"]=super::super::finish::contract("e03","spatial-specialists",&["activeSpecialists"],&[])["inputs"]["activeSpecialists"].clone();
    Ok(true)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_controller_routes_only_invoked_optional_heads()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let graph=|key:&str|json!({"nodes":[{"op":"add","inputs":["base","branch"],"attrs":{"optionalSpecialist":key}}]});
        let invocation=|role:&str|json!({"op":"native.invoke","request":{"fields":{"operation":{"op":"const","value":{"nativeRef":format!("geometry-acquired:geometry-production/{role}")}},"inputs":{"op":"record","fields":{"sample":{"op":"const","value":1}}}}}});
        let original=json!({"body":{"bindings":[{"name":"a","value":invocation("surface")},{"name":"b","value":invocation("texture-flow")}],"body":{"op":"record","fields":{"surfaceProducer":{"op":"const","value":"A"},"surfacePreparation":{"op":"const","value":"A"}}}},"functions":{}});
        let mut program=original.clone();let mut boundary=json!({"inputs":{}});
        assert!(!route(&mut program,&BTreeMap::new(),&mut boundary,&mut b)?);
        assert_eq!(program,original);
        let heads=BTreeMap::from([("surface",graph("surface-only")),("texture-flow",graph("material")),("reference-fields",graph("dormant"))]);
        assert!(route(&mut program,&heads,&mut boundary,&mut b)?);
        let receipt=&program["body"]["body"]["fields"]["spatialSpecialistRoute"];
        assert_eq!(receipt["fields"]["declaredByInvokedHead"]["value"],json!({"surface":["surface-only"],"texture-flow":["material"]}));
        assert_eq!(program.pointer("/body/bindings/1/value/request/fields/inputs/op"),Some(&json!("merge")));
        assert_eq!(program.pointer("/body/bindings/2/value/request/fields/inputs/op"),Some(&json!("record")));
        assert!(boundary["inputs"].get("activeSpecialists").is_some());
        assert!(!program.to_string().contains("dormant"));
        Ok(())
    }
}
