//! Validated optional model-backend contracts. Inspection is native and offline;
//! an opaque model is never executed or substituted by opening its package.
use crate::{component_binary::BinarySpan, executor::Environment, persistence::ident,
    session::{string,Session}, Result};
use serde_json::{json,Value};
use std::{io::Write, path::Path, sync::atomic::{AtomicBool,Ordering}};

fn ports(value:&Value)->Result<()> {
    let ports=value.as_object().filter(|p|!p.is_empty()&&p.len()<=256).ok_or("E_TYPE: external model ports")?;
    for(name,port) in ports {
        if name.is_empty()||name.len()>1024||name.contains('\0')||!port["interface"].as_str().is_some_and(|s|!s.is_empty()&&s.len()<=512) {
            return Err("E_TYPE: external model port identity or interface".into());
        }
        if !matches!(port["dtype"].as_str(),Some("f32le"|"f16le"|"i64le"|"i32le"|"u8"|"i8"|"bool")) {
            return Err("E_CAPABILITY: external tensor encoding".into());
        }
        for dim in port["shape"].as_array().filter(|a|a.len()<=32).ok_or("E_TYPE: external tensor rank")? {
            if !dim.as_u64().is_some_and(|n|(1..=9_007_199_254_740_991).contains(&n))
                && !dim.as_str().is_some_and(ident) {
                return Err("E_TYPE: dimension must be positive or an explicit symbolic identity".into());
            }
        }
    }
    Ok(())
}
pub(crate) fn describe(env:&Environment<'_>,address:&str,verify:bool,c:&AtomicBool)->Result<Value> {
    if c.load(Ordering::Relaxed) { return Err("E_CANCELLED".into()); }
    let object=env.resolve(env.root_id(),address)?;
    let value=&object["value"];
    if object["type"]!="model:external"||value["version"]!=1 {
        return Err("E_CAPABILITY: external model descriptor version".into());
    }
    if value["backend"]!="onnxruntime/onnx-v1" { return Err("E_CAPABILITY: external model backend contract".into()); }
    ports(&value["inputs"])?;ports(&value["outputs"])?;
    let(owner,id)=address.split_once('/').ok_or("E_SCOPE")?;
    let(_,revision,manifest)=env.snapshot(owner)?;
    let span=BinarySpan::open(env,owner,string(value,"model")?)?;
    if span.interface!="onnx/model-v1"||span.contract["schema"]!="onnx/1" {
        return Err("E_TYPE: ONNX model binary contract".into());
    }
    let binary=if verify { span.verify(c)? } else { span.describe() };
    Ok(json!({"address":address,"revision":revision,"objectHash":manifest["objects"][id],
        "backend":value["backend"],"inputs":value["inputs"],"outputs":value["outputs"],"binary":binary,
        "declaration":value,"execution":{"native":false,"optionalBackend":"ONNX Runtime",
            "requiresValidatedModelSignature":true,"requiresExplicitProvider":true},
        "qualification":"portable architecture and storage contract; backend execution is a separate observed gate"}))
}
pub(crate) fn request(s:&Session,q:&Value,c:&AtomicBool)->Result<Value> {
    let env=s.env()?;
    match string(q,"method")? {
        "externalModelDescribe"=>describe(&env,string(q,"address")?,q["verifyResources"]==true,c),
        "binaryExport"=>{
            let span=BinarySpan::open(&env,env.root_id(),string(q,"address")?)?;
            if span.revision!=string(q,"expected")?||span.sha256!=string(q,"sha256")? {
                return Err("E_CONFLICT: binary export pin".into());
            }
            if span.byte_length>q["maxBytes"].as_u64().ok_or("E_TYPE: explicit binary export byte grant")? {
                return Err("E_LIMIT: binary export byte grant".into());
            }
            let target=Path::new(string(q,"path")?);
            if target.exists() { return Err("E_COLLISION: binary export destination exists".into()); }
            let mut staged=tempfile::NamedTempFile::new_in(target.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new(".")))?;
            // Verify in a streamed first pass, then every chunk again while copying.
            // Immutable indexed resource chunks cannot change without detection.
            let verified=span.verify(c)?;
            span.range(0,span.byte_length,&mut staged,c)?;
            staged.flush()?;staged.as_file().sync_all()?;
            if c.load(Ordering::Relaxed) { return Err("E_CANCELLED".into()); }
            staged.persist_noclobber(target)?;
            Ok(json!({"exported":true,"bytes":span.byte_length,"binary":verified}))
        },
        _=>Err("E_CAPABILITY: external model request".into()),
    }
}
