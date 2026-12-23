//! Android host binding for generic accelerator configuration and disposable
//! compiled cache bytes. No file-owned program can call this ambient host API.
use crate::{native_acceleration as acceleration,Result};
use jni::{objects::{JByteArray,JClass,JObject,JString},sys::{jbyteArray,jint,jlong,jstring},JNIEnv};
use std::panic::{catch_unwind,AssertUnwindSafe};
fn boundary<T:Default>(mut env:JNIEnv,f:impl FnOnce(&mut JNIEnv)->Result<T>)->T{
    match catch_unwind(AssertUnwindSafe(||f(&mut env))){
        Ok(Ok(value))=>value,
        Ok(Err(error))=>{crate::android::report_diagnostic(&mut env,&error);T::default()},
        Err(_)=>{crate::android::report_diagnostic(&mut env,&"E_INTERNAL: accelerator host boundary");T::default()},
    }
}
const CACHE_PAYLOAD_LIMIT:u64=64<<20;
const CACHE_TRANSFER_LIMIT:u64=192<<20;
const CACHE_TRANSFER_FIXED:u64=64<<10;
static CACHE_TRANSFER:std::sync::Mutex<()>=std::sync::Mutex::new(());
fn admitted_cache_payload(maximum:u64,workspace:u64)->Result<u64>{
    if maximum>CACHE_PAYLOAD_LIMIT||workspace>CACHE_TRANSFER_LIMIT||workspace<CACHE_TRANSFER_FIXED{
        return Err("E_RESOURCE_EXHAUSTED: compiled cache host transfer workspace".into());
    }
    // Java bytes, Rust transfer and a prospective backend cache/snapshot
    // are separately live. Existing retained backend state is also guarded
    // by the device client's independent visible-residency budget.
    Ok(maximum.min((workspace-CACHE_TRANSFER_FIXED)/3))
}
fn backend_name(env:&mut JNIEnv<'_>,backend:&JString<'_>)->Result<String>{
    crate::android::string_extent(env,backend,64)?;
    Ok(env.get_string(backend)?.into())
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_cacheTransfer0(
    env:JNIEnv,_:JClass,bytes:jlong,operation:JObject,
){
    boundary(env,|env|{
        let bytes=u64::try_from(bytes)?;
        if bytes>CACHE_TRANSFER_LIMIT{return Err("E_RESOURCE_EXHAUSTED: Java cache transfer grant".into());}
        let _foreign=crate::host::admit_foreign_memory(bytes)?;
        match env.call_method(operation,"run","()V",&[]){
            Ok(_)=>Ok(()),
            // Preserve the Java detail; it differentiates damage from a
            // rejected admission which must not invalidate an existing cache.
            Err(jni::errors::Error::JavaException)=>Ok(()),
            Err(error)=>Err(error.into()),
        }
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_initialize0(env:JNIEnv,_:JClass,path:JString){boundary(env,|env|{let (live,_)=crate::android::string_extent(env,&path,64<<10)?;
    // Initialization may precede process-grant configuration. The directory
    // conversion is still bounded locally and retains no JNI string copy.
    if live>1<<20{return Err("E_RESOURCE_EXHAUSTED: Android native library path".into());}
    let path:String=env.get_string(&path)?.into();acceleration::configure_android_library_directory(&path)})}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_import0(env:JNIEnv,_:JClass,backend:JString,bytes:JByteArray,workspace:jlong){boundary(env,|env|{
    let _transfer=CACHE_TRANSFER.lock().map_err(|_|"E_INTERNAL: accelerator cache transfer")?;
    let limit=admitted_cache_payload(CACHE_PAYLOAD_LIMIT,u64::try_from(workspace)?)?;
    let length=u64::try_from(env.get_array_length(&bytes)?)?;
    if length>limit{return Err("E_RESOURCE_EXHAUSTED: simultaneous compiled-cache copies".into());}
    let name=backend_name(env,&backend)?;
    let bytes=env.convert_byte_array(&bytes)?;
    if bytes.len()as u64!=length{return Err("E_INTEGRITY: accelerator cache transfer extent changed".into());}
    acceleration::import_cache(&name,&bytes)
})}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_export0(env:JNIEnv,_:JClass,backend:JString,maximum:jlong,workspace:jlong)->jbyteArray{boundary(env,|env|{
    let _transfer=CACHE_TRANSFER.lock().map_err(|_|"E_INTERNAL: accelerator cache transfer")?;
    let cap=admitted_cache_payload(u64::try_from(maximum)?,u64::try_from(workspace)?)?;
    if cap==0{return Err("E_RESOURCE_EXHAUSTED: no compiled cache export workspace".into());}
    let name=backend_name(env,&backend)?;
    let bytes=acceleration::export_cache(&name,cap)?;
    if bytes.len()as u64>cap{return Err("E_INTEGRITY: accelerator cache exceeded its transfer grant".into());}
    Ok(env.byte_array_from_slice(&bytes)?.into_raw())
})}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_thermal0(env:JNIEnv,_:JClass,status:jint){boundary(env,|_|acceleration::set_thermal_status(u32::try_from(status)?))}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_trim0(_:JNIEnv,_:JClass){acceleration::trim();}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeAcceleration_assemble0(env:JNIEnv,_:JClass,plan:JString,observations:JString,options:JString,now:jlong,maximum:jlong)->jstring{boundary(env,|env|{
    let maximum=usize::try_from(maximum)?;if maximum==0{return Err("E_RESOURCE: independent qualification assembly memory grant".into());}
    let _foreign=crate::host::admit_foreign_memory(maximum as u64)?;
    let incoming=[&plan,&observations,&options].into_iter().try_fold(0u64,|sum,value|->Result<u64>{
        let (live,_)=crate::android::string_extent(env,value,maximum as u64)?;
        Ok(sum.checked_add(live).ok_or("E_LIMIT: qualification input conversion workspace")?)
    })?;
    if incoming>maximum as u64/2{return Err("E_RESOURCE_EXHAUSTED: aggregate qualification input conversion".into());}
    let plan:String=env.get_string(&plan)?.into();let observations:String=env.get_string(&observations)?.into();let options:String=env.get_string(&options)?.into();
    if plan.len().checked_add(observations.len()).and_then(|v|v.checked_add(options.len())).and_then(|v|v.checked_mul(8)).is_none_or(|v|v>maximum){return Err("E_RESOURCE_EXHAUSTED: bounded independent qualification source data".into());}
    let plan:serde_json::Value=serde_json::from_str(&plan)?;let observations:Vec<serde_json::Value>=serde_json::from_str(&observations)?;let options:serde_json::Value=serde_json::from_str(&options)?;
    let trust=crate::native_construct::trust(&options)?;let result=acceleration::assemble_qualification_candidate(&plan,&observations,&trust,u64::try_from(now)?)?;
    let encoded=serde_json::to_string(&result)?;if encoded.len()>maximum/4{return Err("E_RESOURCE_EXHAUSTED: numerical qualification candidate output".into());}Ok(env.new_string(encoded)?.into_raw())
})}

#[cfg(feature="phone-qualification-fixtures")]
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_D26LearnedColdCacheQualification_accepted0(
    env:JNIEnv,_:JClass,slot:jint,
)->jlong{boundary(env,|_|{
    let counter=acceleration::D26_DEVICE_COUNTS.get(usize::try_from(slot)?)
        .ok_or("E_RANGE: private D26 device counter")?;
    Ok(i64::try_from(counter.load(std::sync::atomic::Ordering::Relaxed))?)
})}

#[cfg(feature="phone-qualification-fixtures")]
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_D26LearnedColdCacheQualification_discardIdle0(
    env:JNIEnv,_:JClass,
)->jint{boundary(env,|_|{
    extern "C"{fn asterion_accel_fixture_discard_caches_v1()->jint;}
    let _transfer=CACHE_TRANSFER.try_lock().map_err(|_|"E_UNAVAILABLE: accelerator cache transfer in progress")?;
    if unsafe{asterion_accel_fixture_discard_caches_v1()}!=0{
        return Err("E_UNAVAILABLE: private D26 cache state is not idle".into());
    }
    Ok(1)
})}

#[cfg(feature="phone-qualification-fixtures")]
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_PhoneNativeAccelerationFixture_run0(
    env:JNIEnv,_:JClass,mode:JString,maximum:jlong,work:jlong,root:JString,
)->jstring{boundary(env,|env|{
    let maximum=u64::try_from(maximum)?;if maximum<32<<20||maximum>512<<20{return Err("E_RESOURCE: bounded fixture workspace".into());}
    crate::android::string_extent(env,&mode,128)?;
    // Reserve the Rust numerical workspace, not a second fictitious GPU/HTP
    // grant. The existing process allocator charges backend memory separately.
    let _lease=crate::host::admit_foreign_memory(maximum)?;
    let mode:String=env.get_string(&mode)?.into();
    crate::android::string_extent(env,&root,4096)?;let root:String=env.get_string(&root)?.into();let root=std::path::Path::new(&root);
    if !root.is_absolute()||root.canonicalize()?!=root||!root.is_dir(){return Err("E_PERMISSION: trusted private fixture root".into());}
    let observed=acceleration::run_phone_fixtures(&mode,maximum,u64::try_from(work)?,root)?;
    let encoded=serde_json::to_string(&observed)?;if encoded.len()>1<<20{return Err("E_RESOURCE: fixture observation extent".into());}
    Ok(env.new_string(encoded)?.into_raw())
})}

#[cfg(test)]
mod future_cache_workspace_fixtures{
    use super::*;
    #[test]fn aggregate_transfer_caps_all_cache_copies_before_jni(){
        assert_eq!(admitted_cache_payload(64<<20,(12<<20)+(64<<10)).unwrap(),4<<20);
        assert!(admitted_cache_payload(64<<20,32).is_err());
        assert!(admitted_cache_payload(65<<20,192<<20).is_err());
    }
}
