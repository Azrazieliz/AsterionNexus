//! D29 Samsung binding for the existing independently granted physical
//! preflight. This attests only the retained adb-observed device/build;
//! actual screen evidence and owner usability judgments remain distinct.
use crate::{native_session::decode_hex,operative::{self,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest as _,Sha256};
use std::{io::Read,path::Path};

const TARGET:&str="SM-S948B-native";
const MAX:u64=64<<10;
const MAX_ARM64_LIBRARY:u64=256<<20;
const FIELDS:[&str;11]=["model","android","abi","package","installedApkSha256","declaredRuntimePin","deviceSerialSha256",
    "embeddedBuildReceiptSha256","sourceGitTree","nativeLibrarySha256","nativeLibraryBytes"];

pub(crate) fn applies(policy:&Value)->bool{
    policy["metric"].as_str().is_some_and(|metric|metric.starts_with("D29/owner-review/")&&metric.ends_with("/SM-S948B-native"))
}
fn token<'a>(value:&'a Value,key:&str,maximum:usize)->Result<&'a str>{
    value[key].as_str().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or_else(||"E_EVIDENCE: exact Samsung/native build field".into())
}
pub(crate) fn validate_policy(policy:&Value)->Result<()>{
    if !applies(policy){return Ok(());}
    let scope=&policy["deviceScope"];
    if scope["targetProfile"]!=TARGET||scope["model"]!="SM-S948B"||scope["abi"]!="arm64-v8a"||
        policy["requireNativeInspection"]!=true{
        return Err("E_EVIDENCE: D29 Samsung review must bind the physical SM-S948B native runtime".into());
    }
    token(scope,"android",64)?;token(scope,"package",256)?;
    decode_hex::<32>(token(scope,"installedApkSha256",64)?)?;
    decode_hex::<20>(token(scope,"declaredRuntimePin",40)?)?;
    decode_hex::<32>(token(scope,"deviceSerialSha256",64)?)?;
    decode_hex::<32>(token(scope,"embeddedBuildReceiptSha256",64)?)?;
    decode_hex::<20>(token(scope,"sourceGitTree",40)?)?;
    decode_hex::<32>(token(scope,"nativeLibrarySha256",64)?)?;
    if scope["nativeLibraryBytes"].as_u64().is_none_or(|n|n==0||n>MAX_ARM64_LIBRARY){
        return Err("E_EVIDENCE: exact bounded installed ARM64 runtime size is required".into());
    }
    let pin=&policy["d29PhysicalDevicePreflight"];
    if pin.as_object().is_none_or(|v|v.len()!=2)||pin["bytes"].as_u64().is_none_or(|n|n==0||n>MAX){
        return Err("E_EVIDENCE: D29 freezes the bounded physical preflight bytes before native inspection".into());
    }
    decode_hex::<32>(token(pin,"sha256",64)?)?;
    Ok(())
}
fn observed_fields(receipt:&Value,policy:&Value)->Result<Value>{
    let scope=&policy["deviceScope"];
    if receipt["schema"]!="asterion.authorized-physical-preflight/1"||receipt["status"]!="physical-preflight-passed"||
        receipt["physicalDeviceObserved"]!=true||receipt["embeddedBuildVerified"]!=true||
        receipt["nativeClosureVerified"]!=true||receipt["qualificationFixtures"]!=false||
        FIELDS.iter().any(|key|receipt[*key]!=scope[*key]){
        return Err("E_EVIDENCE: independently reopened physical device and installed APK differ from the D29 target".into());
    }
    let mut device=serde_json::Map::new();
    for key in FIELDS{device.insert(key.into(),receipt[key].clone());}
    Ok(Value::Object(device))
}
pub(crate) fn read(assigned:&Value,policy:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !applies(policy){return Ok(None);}
    validate_policy(policy)?;
    let pin=&policy["d29PhysicalDevicePreflight"];
    let path=Path::new(token(assigned,"d29PhysicalDevicePreflightFile",4096)?);
    let extent=pin["bytes"].as_u64().ok_or("E_EVIDENCE: physical preflight extent")?;
    let memory=extent.checked_mul(20).and_then(|n|n.checked_add(65536))
        .ok_or("E_LIMIT: actual D29 device evidence memory")?;
    if memory>b.limits.memory_bytes||!path.is_absolute()||path.canonicalize()?.as_path()!=path||
        !std::fs::symlink_metadata(path)?.file_type().is_file(){
        return Err("E_PERMISSION: actual D29 preflight must be its exact bound protected host file".into());
    }
    let mut source=std::fs::File::open(path)?;
    if source.metadata()?.len()!=extent{return Err("E_INTEGRITY: actual D29 physical preflight file extent".into());}
    b.charge(extent.checked_mul(48).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: actual physical device evidence work")?,extent+1)?;
    let mut bytes=vec![0;usize::try_from(extent)?];source.read_exact(&mut bytes)?;
    if source.read(&mut[0u8;1])?!=0||format!("{:x}",Sha256::digest(&bytes))!=pin["sha256"].as_str().unwrap_or(""){
        return Err("E_INTEGRITY: exact independently allocated D29 physical preflight bytes changed".into());
    }
    let actual:Value=serde_json::from_slice(&bytes)?;
    let observed=observed_fields(&actual,policy)?;
    Ok(Some(json!({"schema":"asterion.d29-reopened-physical-preflight/1","receipt":pin,
        "device":observed,"embeddedBuildVerified":true,"physicalPreflightOnly":true,
        "nativeClosureVerified":true,"qualificationFixtures":false})))
}
pub(crate) fn verify_presentation(policy:&Value,presentation:&Value)->Result<()>{
    if !applies(policy){return Ok(());}
    validate_policy(policy)?;
    let observed=&presentation["observedD29PhysicalPreflight"];
    if observed["schema"]!="asterion.d29-reopened-physical-preflight/1"||
        observed["receipt"]!=policy["d29PhysicalDevicePreflight"]||observed["physicalPreflightOnly"]!=true||
        observed["embeddedBuildVerified"]!=true||observed["nativeClosureVerified"]!=true||
        observed["qualificationFixtures"]!=false||
        FIELDS.iter().any(|key|observed["device"][*key]!=policy["deviceScope"][*key]){
        return Err("E_EVIDENCE: signed Samsung presentation lacks its independently reopened exact physical installed-build evidence".into());
    }
    Ok(())
}
