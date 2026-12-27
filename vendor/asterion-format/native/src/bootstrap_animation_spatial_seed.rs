//! Versioned E04 native original animated GLB acquisition plus direct local
//! rotation curriculum. No changes to prior video samples or signed banks.
use super::*;
use crate::owned_spatial_rotation as motion;
fn con(v:Value)->Value{json!({"op":"const","value":v})}
fn var(v:&str)->Value{json!({"op":"var","name":v})}
fn optional(v:Value,path:&str)->Value{json!({"op":"get","value":v,"path":path,"default":con(Value::Null)})}
pub(crate) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=tier.strip_suffix(motion::SUFFIX).filter(|v|matches!(*v,"professional"|"large"|"studio")).ok_or("E_TYPE: actual E04 spatial source edition")?;
    let previous=format!("{base}-appearance-memory-v1");
    if definition["profile"]!="E04"||definition["sourceTier"]["id"]!=previous{return Err("E_INTEGRITY: exact prior E04 appearance edition".into());}
    let profile=&mut definition["animationProfile"];let extent=profile["extent"].clone();let frames=extent[0].as_u64().ok_or("E_MODEL: actual spatial frame extent")?;
    let tokens=profile["token_capacity"].as_u64().ok_or("E_MODEL: actual spatial motion token extent")?;
    let family=nonempty(profile,"id")?.to_owned();
    profile["id"]=json!(format!("{family}{}",motion::SUFFIX));profile["nativeSpatialMotion"]=json!(motion::MARKER);
    let architecture=nonempty(definition,"architecture")?.to_owned();let preparation=nonempty(definition,"preparation")?.to_owned();
    let programs=definition["programs"].as_array_mut().ok_or("E_MODEL: actual E04 source programs")?;
    let source=programs.iter_mut().find(|r|r["operation"]==architecture)
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|r|r.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact source profile")?;
    if source["animationProfile"]["id"]!=family{return Err("E_INTEGRITY: actual animation profile source mismatch".into());}
    source["animationProfile"]["id"]=json!(format!("{family}{}",motion::SUFFIX));
    source["animationProfile"]["nativeSpatialMotion"]=json!(motion::MARKER);
    let prep=programs.iter_mut().find(|r|r["operation"]==preparation).map(|r|&mut r["program"]).ok_or("E_MODEL: signed spatial source preparation")?;
    for name in ["video.describe","video.window"]{
        prep["functions"][name]["parameters"].as_array_mut().ok_or("E_MODEL: actual video preparation parameters")?.push(json!("spatialVisit"));
    }
    fn patch(v:&mut Value,extent:&Value,frames:u64,tokens:u64){
        if v["op"]=="call"&&matches!(v["name"].as_str(),Some("video.describe"|"video.window")){
            if let Some(args)=v["args"].as_array_mut(){
                args.push(json!({"op":"get","value":{"op":"get","value":{"op":"input","path":""},"path":"/selection"},
                    "path":"/animationVisit","default":con(json!(0))}));
            }
        }
        if v["op"]=="native.query"{
            if let Some(fields)=v.pointer_mut("/request/args/1/fields").and_then(Value::as_object_mut){
                if fields.get("operation").and_then(|v|v["value"].as_str())==Some("conditionVideo"){
                    for (k,x) in [("nativeSpatialGlb",con(json!(motion::MARKER))),("nativeSpatialCanvas",con(json!([extent[1],extent[2]]))),
                        ("nativeSpatialMotionTokens",con(json!(tokens))),("nativeSpatialMotionFrames",con(json!(frames))),("nativeSpatialVisit",var("spatialVisit"))]{
                        fields.insert(k.into(),x);
                    }
                }
            }
        }
        if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){
            if fields.contains_key("interpretation")&&fields.contains_key("mime")&&fields.get("modality")==Some(&con(json!("video"))){
                let mime=fields["mime"].clone();
                fields.insert("interpretation".into(),json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[mime,con(json!("model/gltf-binary"))]},
                    "then":con(json!("source-derived-authored-spatial-render")),"else":con(json!("actual-decoded-source"))}));
            }
        }
        match v{Value::Array(r)=>for v in r{patch(v,extent,frames,tokens);},Value::Object(r)=>for v in r.values_mut(){patch(v,extent,frames,tokens);},_=>{}}
    }
    patch(prep,&extent,frames,tokens);
    let end=prep.pointer_mut("/functions/video.window/body/body/value/fields").and_then(Value::as_object_mut).ok_or("E_MODEL: actual spatial window proof")?;
    let old=end["native"].clone();
    end.insert("native".into(),json!({"op":"merge","replace":true,"args":[old,{"op":"record","fields":{
        "nativeSpatialMotion":optional(var("tileNative"),"/nativeSpatialMotion"),"authoredRotation":optional(var("tileNative"),"/authoredRotation"),
        "actualRenderCamera":optional(var("tileNative"),"/actualRenderCamera")}}]}));
    let coord=&mut end.get_mut("selection").ok_or("E_MODEL: actual spatial window selection")?["fields"]["coordinateSystem"];
    let old=coord.clone();*coord=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[optional(var("tileNative"),"/nativeSpatialMotion"),con(json!(motion::MARKER))]},
        "then":con(json!("source-derived-native-glb-raster")),"else":old});
    definition["animationSourcePolicy"]["nativeSpatialMotion"]=json!(motion::MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    definition["sourceTier"]["nativeSpatialMotionCurriculum"]=json!(motion::MARKER);
    b.charge(8192,0)?;Ok(())
}

/// V3 adds an independently consumable actual authored metric-local travel
/// teacher without changing any V2 numerical graph or video acquisition.
pub(crate) fn derive_translation(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    use crate::owned_spatial_translation as travel;
    let base=tier.strip_suffix(travel::SUFFIX).filter(|v|matches!(*v,"professional"|"large"|"studio")).ok_or("E_TYPE: actual E04 travel edition")?;
    let previous=format!("{base}{}",motion::SUFFIX);
    if definition["profile"]!="E04"||definition["sourceTier"]["id"]!=previous||definition["animationProfile"]["nativeSpatialMotion"]!=motion::MARKER{
        return Err("E_INTEGRITY: exact V2 motion source required".into());
    }
    let profile=&mut definition["animationProfile"];let family=nonempty(profile,"id")?.to_owned();
    profile["id"]=json!(format!("{family}{}",travel::SUFFIX));profile["nativeSpatialTranslation"]=json!(travel::MARKER);
    let architecture=nonempty(definition,"architecture")?.to_owned();let preparation=nonempty(definition,"preparation")?.to_owned();
    let programs=definition["programs"].as_array_mut().ok_or("E_MODEL: actual E04 source programs")?;
    let source=programs.iter_mut().find(|r|r["operation"]==architecture)
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|r|r.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual V2 source profile")?;
    if source["animationProfile"]["id"]!=family||source["animationProfile"]["nativeSpatialMotion"]!=motion::MARKER{
        return Err("E_INTEGRITY: retained V2 source profile changed".into());
    }
    source["animationProfile"]["id"]=json!(format!("{family}{}",travel::SUFFIX));
    source["animationProfile"]["nativeSpatialTranslation"]=json!(travel::MARKER);
    let prep=programs.iter_mut().find(|r|r["operation"]==preparation).map(|r|&mut r["program"]).ok_or("E_MODEL: actual V2 preparation")?;
    for name in ["video.describe","video.window"]{prep["functions"][name]["parameters"].as_array_mut().ok_or("E_MODEL: actual V2 video parameters")?.push(json!("spatialTravelCourse"));}
    fn patch(v:&mut Value){
        if v["op"]=="call"&&matches!(v["name"].as_str(),Some("video.describe"|"video.window")){
            if let Some(args)=v["args"].as_array_mut(){args.push(json!({"op":"get","value":{"op":"get","value":{"op":"input","path":""},"path":"/selection"},"path":"/animationTravelCourse","default":con(json!(false))}));}
        }
        if v["op"]=="native.query"{
            if let Some(fields)=v.pointer_mut("/request/args/1/fields").and_then(Value::as_object_mut){
                if fields.get("nativeSpatialGlb").and_then(|v|v["value"].as_str())==Some(motion::MARKER){
                    fields.insert("nativeSpatialTranslation".into(),con(json!(crate::owned_spatial_translation::MARKER)));
                    fields.insert("nativeSpatialTravelCourse".into(),var("spatialTravelCourse"));
                }
            }
        }
        match v{Value::Array(r)=>for v in r{patch(v)},Value::Object(r)=>for v in r.values_mut(){patch(v)},_=>{}}
    }
    patch(prep);
    let metadata=prep.pointer_mut("/functions/video.window/body/body/value/fields/native/args/1/fields").and_then(Value::as_object_mut)
        .ok_or("E_MODEL: actual retained V2 spatial metadata")?;
    metadata.insert("nativeSpatialTranslation".into(),optional(var("tileNative"),"/nativeSpatialTranslation"));
    metadata.insert("authoredTranslation".into(),optional(var("tileNative"),"/authoredTranslation"));
    metadata.insert("preferAuthoredTranslation".into(),optional(var("tileNative"),"/preferAuthoredTranslation"));
    definition["animationSourcePolicy"]["nativeSpatialTranslation"]=json!(travel::MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    definition["sourceTier"]["nativeSpatialTranslationCurriculum"]=json!(travel::MARKER);b.charge(4096,0)?;Ok(())
}
