//! Versioned direct E03 source curriculum. Acquire material map semantics
//! on the already owned numerical texture graph, not another dense model.
use super::*;
const MARKER:&str="glTF-PBR-map-role/3";
const CHANNELS:[&str;4]=["normalTexture","metallicRoughnessTexture","occlusionTexture","emissiveTexture"];
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn var(name:&str)->Value{json!({"op":"var","name":name})}
fn get(name:&str,path:&str)->Value{json!({"op":"get","value":var(name),"path":path})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn merge(value:Value,fields:Value)->Value{json!({"op":"merge","replace":true,"args":[value,record(fields)]})}
fn binding(name:&str,value:Value)->Value{json!({"name":name,"value":value})}
fn invoke(material:Value,channel:&str)->Value{json!({"op":"call","name":"surface.texture-channel","args":[material,var("index"),var("context"),var("mask"),var("seed"),constant(json!(channel))]})}
fn role_controls(role:Option<usize>)->Value{let mut controls=[0u8;6];if let Some(role)=role{controls[role]=1;}
    merge(var("material"),json!({"native_controls":constant(json!(controls))}))}
fn rewrite(program:&mut Value)->Result<()>{
    let functions=program["functions"].as_object_mut().ok_or("E_MODEL: actual E03 surface functions")?;
    if functions.contains_key("surface.texture-channel"){return Err("E_INTEGRITY: duplicate E03 texture-map role decoder".into());}
    let mut channel=functions.get("surface.texture").cloned().ok_or("E_MODEL: actual E03 learned surface texture function")?;
    let parameters=channel["parameters"].as_array_mut().ok_or("E_MODEL: actual texture function parameter list")?;
    if *parameters!=vec![json!("material"),json!("index"),json!("context"),json!("mask"),json!("seed")]{return Err("E_INTEGRITY: exact prior surface texture parameters".into());}
    parameters.push(json!("channel"));
    let rows=channel["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual texture channel bindings")?;
    let key=rows.iter_mut().find(|row|row["name"]=="sample_key").ok_or("E_MODEL: actual texture sampling key")?;
    let fields=key["value"]["fields"].as_object_mut().ok_or("E_MODEL: actual sample key fields")?;
    fields.insert("channel".into(),var("channel"));
    let output=channel["body"]["body"]["fields"].as_object_mut().ok_or("E_MODEL: actual E03 texture output")?;
    let construction=output.get_mut("construction").ok_or("E_MODEL: actual E03 texture receipt")?;
    construction["fields"]["channel"]=var("channel");
    output.remove("material");output.insert("rgba".into(),var("rgba"));
    let mut rows=vec![binding("base",invoke(role_controls(None),"baseColorTexture")),
        binding("painted",merge(var("material"),json!({"texture_rgba":get("base","/rgba")})))];
    let mut receipts=vec![get("base","/construction")];
    for (i,key) in CHANNELS.iter().enumerate(){
        let name=format!("map{i}");
        // Flags are exact binary values taught by the source surface target.
        // An unsupported or unobserved role does not create an invented map.
        let active=json!({"op":"compare","operator":"eq","args":[get("material",&format!("/native_controls/{i}")),constant(json!(1))]});
        rows.push(binding(&name,json!({"op":"if","condition":active,"then":invoke(role_controls(Some(i)),key),"else":constant(Value::Null)})));
        let present=json!({"op":"compare","operator":"ne","args":[var(&name),constant(Value::Null)]});
        let mut map=serde_json::Map::new();map.insert((*key).to_owned(),get(&name,"/rgba"));
        rows.push(binding("painted",json!({"op":"if","condition":present.clone(),"then":merge(var("painted"),Value::Object(map)),"else":var("painted")})));
        receipts.push(json!({"op":"if","condition":present,"then":get(&name,"/construction"),"else":constant(Value::Null)}));
    }
    let list=json!({"op":"array","items":receipts});
    let construction=merge(get("base","/construction"),json!({"materialMapCurriculum":constant(json!(MARKER)),
        "maps":json!({"op":"filter","value":list,"itemName":"mapReceipt","body":{"op":"compare","operator":"ne","args":[var("mapReceipt"),constant(Value::Null)]}})}));
    let wrapper=json!({"parameters":["material","index","context","mask","seed"],"body":{"op":"let","bindings":rows,"body":record(json!({"material":var("painted"),"construction":construction}))}});
    functions.insert("surface.texture-channel".into(),channel);functions.insert("surface.texture".into(),wrapper);
    Ok(())
}

pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{"professional-pbr-rig-reference-v3"=>"professional-rig-reference-v2", "large-pbr-rig-reference-v3"=>"large-rig-reference-v2","studio-pbr-rig-reference-v3"=>"studio-rig-reference-v2",_=>return Err("E_TYPE: actual PBR source edition".into())};
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact rigged E03 V2 acquisition source".into());}
    for (role,key) in [("native-surface","geometryViewStudy"),("surface-codec","geometryTextureStudy"),("surface-flow","geometryTextureStudy")]{
        let rows=definition["geometryRolePreparations"][role].as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: exact E03 role acquisition recipe")?;
        let selection=&mut rows[0]["selection"][key];
        if !selection.is_object(){return Err("E_MODEL: actual E03 geometry preparation selector".into());}
        selection["materialMapCurriculum"]=json!(MARKER);
    }
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: actual E03 architecture provider")?.to_owned();
    let row=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture)).ok_or("E_MODEL: actual E03 architecture provider")?;
    let source=row["program"]["body"]["bindings"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source")).and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual E03 signed source")?;
    if source["nativeRiggedSurfaceTraining"]!="actual-original-bind-palette/2"{return Err("E_INTEGRITY: exact V2 E03 rig-trained source".into());}
    let material=&mut source["geometryProduction"]["schema"]["properties"]["materials"]["items"]["properties"]["native_controls"];
    if material["minItems"]!=6||material["maxItems"]!=6{return Err("E_MODEL: actual twelve-field material tensor contract changed".into());}
    // Existing six control slots gain measured role semantics, without adding
    // numerical capacity. Binary source targets supervise exact map presence.
    material["items"]=json!({"enum":[0,1]});
    rewrite(&mut source["geometryProduction"]["program"])?;
    source["nativeMaterialMapTraining"]=json!(MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeMaterialMapCurriculum"]=json!(MARKER);
    b.charge(16384,0)?;Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn ordinary_material_wrapper_routes_only_independently_declared_maps()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&c);
        let raw=super::super::geometry_seed_bundle::load("professional-reference-v1",20<<20,&mut b)?;
        let mut d:Value=serde_json::from_slice(&raw)?;
        super::super::geometry_rig_seed::derive(&mut d,"professional-rig-reference-v2",&mut b)?;
        derive(&mut d,"professional-pbr-rig-reference-v3",&mut b)?;
        let source=&d["programs"].as_array().unwrap().iter().find(|r|r["operation"]==d["architecture"]).unwrap()["program"]["body"]["bindings"].as_array().unwrap().iter().find(|r|r["name"]=="source").unwrap()["value"]["args"][0]["value"];
        let functions=&source["geometryProduction"]["program"]["functions"];
        // Execute actual signed controller wrapper but replace the numerical
        // head with a pure observation fixture. No weights or quality claim.
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "functions":{"surface.texture":functions["surface.texture"],"surface.texture-channel":{
                "parameters":functions["surface.texture-channel"]["parameters"],"body":record(json!({
                    "rgba":get("material","/native_controls"),"construction":record(json!({"channel":var("channel")}))}))}},
            "body":{"op":"call","name":"surface.texture","args":[{"op":"input","path":"/material"},constant(json!(0)),constant(Value::Null),constant(Value::Null),constant(json!(99))]}});
        let input=json!({"material":{"id":"sample","native_controls":[1,0,1,0,0,0]}});
        let mut no_call=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("unused native callback".into())};
        let out=crate::native_program::execute(&program,&input,&mut b,&mut no_call)?;
        assert_eq!(out["material"]["texture_rgba"],json!([0,0,0,0,0,0]));
        assert_eq!(out["material"]["normalTexture"],json!([1,0,0,0,0,0]));
        assert_eq!(out["material"]["occlusionTexture"],json!([0,0,1,0,0,0]));
        assert!(out["material"].get("metallicRoughnessTexture").is_none());
        assert!(out["material"].get("emissiveTexture").is_none());
        assert_eq!(out["construction"]["maps"].as_array().unwrap().len(),3);
        Ok(())
    }
}
