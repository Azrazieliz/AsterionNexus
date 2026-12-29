//! JNI transport for the shared native library. Exceptions retain the native diagnostic.
use crate::{host, Result};
use jni::{
    objects::{JClass, JObject, JString, JValue},
    sys::{jbyteArray, jint, jintArray, jlong, jlongArray, jstring},
    JNIEnv,
};
use std::panic::{catch_unwind, AssertUnwindSafe};
pub(crate) fn report_diagnostic(env:&mut JNIEnv<'_>,message:&dyn std::fmt::Display){
    // Fixed emergency error when no room remains; never expand an unbounded
    // backend diagnostic just to create its Java representation.
    const WORKSPACE:u64=32<<10;
    let result=(||->Result<()>{
        let _foreign=host::admit_foreign_diagnostic(WORKSPACE)?;
        let bytes=host::bounded_wire_error(message,4096)?;
        let text=String::from_utf8(bytes)?;
        env.throw_new("java/io/IOException",text)?;
        Ok(())
    })();
    if result.is_err()&&!env.exception_check().unwrap_or(true){
        let _=env.throw_new("java/io/IOException","E_RESOURCE_EXHAUSTED: native diagnostic budget");
    }
}
fn boundary<T: Default>(mut env: JNIEnv, f: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    match catch_unwind(AssertUnwindSafe(|| f(&mut env))) {
        Ok(Ok(value)) => value,
        Ok(Err(error))=>{report_diagnostic(&mut env,&error);T::default()},
        Err(_)=>{report_diagnostic(&mut env,&"E_INTERNAL: panic");T::default()},
    }
}
/// JNI string conversion can hold the Java UTF-16 input, a distinct
/// modified UTF-8 view and a Rust UTF-8 String at the same time. Query sizes
/// without copying first; the host admits this aggregate before conversion.
pub(crate) fn string_extent(env:&JNIEnv<'_>,value:&JString<'_>,maximum:u64)->Result<(u64,u64)>{
    if value.is_null(){return Err("E_TYPE: null JNI string".into());}
    let raw=env.get_native_interface();
    // The JNIEnv and JString are live references supplied by this JNI call.
    let utf16=unsafe{((&**raw).GetStringLength.ok_or("E_INTERNAL: JNI string length")?)(raw,value.as_raw())};
    let utf16=u64::try_from(utf16)?;
    if utf16>maximum{return Err("E_LIMIT: JNI string input".into());}
    let modified=unsafe{((&**raw).GetStringUTFLength.ok_or("E_INTERNAL: JNI string UTF length")?)(raw,value.as_raw())};
    let modified=u64::try_from(modified)?;
    // Modified UTF-8 may require more bytes than ordinary UTF-8; the gate
    // on actual decoded bytes is checked separately by the host.
    if modified>maximum.checked_mul(3).ok_or("E_LIMIT: JNI conversion bound")?{return Err("E_LIMIT: JNI string conversion".into());}
    let memory=utf16.checked_mul(2).and_then(|n|n.checked_add(modified.checked_mul(3)?))
        .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: JNI simultaneous string representations")?;
    let work=utf16.checked_add(modified).ok_or("E_LIMIT: JNI input conversion work")?.div_ceil(16)+1;
    Ok((memory,work))
}
fn bounded_string(env:&mut JNIEnv<'_>,value:&JString<'_>,maximum:u64)->Result<String>{
    string_extent(env,value,maximum)?;
    let value:String=env.get_string(value)?.into();
    if value.len()as u64>maximum{return Err("E_LIMIT: actual JNI UTF-8 input".into());}
    Ok(value)
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_ForeignMemory_retain0(env:JNIEnv,_:JClass,bytes:jlong)->jlong{
    boundary(env,|_|Ok(jlong::try_from(host::retain_foreign_memory(u64::try_from(bytes)?)?)?))
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_ForeignMemory_release0(_:JNIEnv,_:JClass,id:jlong){
    if id>0{host::release_foreign_memory(id as u64);}
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_configureProcessMemory0(
    env:JNIEnv,_:JClass,maximum_bytes:jlong,
){
    boundary(env,|_|host::configure_process_memory(u64::try_from(maximum_bytes)?))
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_processMemoryUsage0(env:JNIEnv,_:JClass)->jlongArray{
    boundary(env,|env|{
        let values=host::process_memory_usage()?.ok_or("E_STATE: no active native process grant")?;
        let values=values.map(|value|i64::try_from(value).unwrap_or(i64::MAX));
        let result=env.new_long_array(3)?;
        env.set_long_array_region(&result,0,&values)?;
        Ok(result.into_raw())
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_open0(
    env: JNIEnv,
    _: JClass,
    path: JString,
    opts: JString,
) -> jlong {
    boundary(env, |e| {
        let(path_memory,path_work)=string_extent(e,&path,64<<10)?;
        let(opts_memory,opts_work)=string_extent(e,&opts,4<<20)?;
        let memory=path_memory.checked_add(opts_memory).ok_or("E_LIMIT: JNI open inputs")?;
        let work=path_work.checked_add(opts_work).ok_or("E_LIMIT: JNI open input conversion")?;
        let opening=crate::operative::Limits::default();
        let admission=host::begin_abi_admission()?;
        if memory>opening.memory_bytes.min(admission.memory_limit())||work>opening.work{
            return Err("E_RESOURCE_EXHAUSTED: JNI open conversion".into());
        }
        let path=bounded_string(e,&path,64<<10)?;
        let opts=bounded_string(e,&opts,4<<20)?;
        Ok(host::open_wire(Some(&path),opts.as_bytes(),memory,work,admission)?.deliver() as jlong)
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_bindEmbeddedLibrary0(
    env:JNIEnv,_:JClass,id:jlong,library:JObject,
) {
    boundary(env,|env|{
        let vm=env.get_java_vm()?;let endpoint=env.new_global_ref(library)?;
        let port:crate::native_session::library_port::EmbeddedLibrary=std::sync::Arc::new(move |request,maximum|{
            let mut env=vm.attach_current_thread()?;
            env.with_local_frame(16,|env|{
                let raw=JObject::from(env.new_string(request)?);
                let result=env.call_method(endpoint.as_obj(),"dispatchLibraryRead","(Ljava/lang/String;I)Ljava/lang/String;",
                    &[JValue::Object(&raw),JValue::Int(i32::try_from(maximum)?)]);
                let value=match result{
                    Ok(reply)=>reply.l()?,
                    Err(error)=>{if env.exception_check()?{env.exception_clear()?;}return Err(error.into());}
                };
                if value.is_null(){return Err("E_UNAVAILABLE: local Nexus Library read".into());}
                let value=JString::from(value);
                bounded_string(env,&value,u64::from(maximum))
            })
        });
        host::bind_embedded_library(id as u64,port)?;Ok(())
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_request0(
    env: JNIEnv,
    _: JClass,
    id: jlong,
    q: JString,
) -> jstring {
    boundary(env, |e| {
        if crate::android_video_decode::install(e).is_err()&&e.exception_check()?{e.exception_clear()?;}
        let(memory,work)=string_extent(e,&q,4<<20)?;
        let encoded=host::request_encoded_transfer(id as u64,memory,work,||{
            let value:String=e.get_string(&q)?.into();
            if value.len()>4<<20{return Err("E_LIMIT: JNI request envelope".into());}
            Ok(value)
        })?;
        // Borrow instead of taking the Vec out: keep the actual JNI copy's
        // live grant until new_string returns, on success or exception.
        let result=e.new_string(std::str::from_utf8(&encoded.bytes)?)?.into_raw();
        Ok(result)
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_verifyReviewRecord0(
    env:JNIEnv,_:JClass,id:jlong,pages:jni::objects::JObjectArray,length:jint,digest:JString,
)->jstring{
    use crate::host::review_wire;
    use jni::objects::JByteArray;
    boundary(env,|e|{
        if pages.is_null(){return Err("E_TYPE: missing independent review pages".into())}
        let count=usize::try_from(e.get_array_length(&pages)?)?;
        let digest=bounded_string(e,&digest,64)?;
        let response=review_wire::verify(u64::try_from(id)?,usize::try_from(length)?,count,&digest,|index,scratch|{
            e.with_local_frame(4,|env|->Result<()>{
                let page=JByteArray::from(env.get_object_array_element(&pages,jint::try_from(index)?)?);
                if page.is_null()||usize::try_from(env.get_array_length(&page)?)?!=review_wire::PAGE{
                    return Err("E_TYPE: independent review page extent changed".into())
                }
                env.get_byte_array_region(&page,0,scratch)?;
                Ok(())
            })
        })?;
        Ok(e.new_string(std::str::from_utf8(&response.bytes)?)?.into_raw())
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_range0(
    env: JNIEnv,
    _: JClass,
    id: jlong,
    name: JString,
    start: jlong,
    end: jlong,
) -> jbyteArray {
    boundary(env, |e| {
        let(name_memory,_)=string_extent(e,&name,64<<10)?;
        // Both callbacks need the same JNIEnv on the same thread.
        let env=std::cell::RefCell::new(e);
        host::range_transfer(id as u64,name_memory,start.try_into()?,end.try_into()?,
            ||bounded_string(&mut env.borrow_mut(),&name,64<<10),
            |bytes|Ok(env.borrow_mut().byte_array_from_slice(bytes)?.into_raw()))
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_frame0(
    env: JNIEnv,
    _: JClass,
    id: jlong,
    w: jint,
    h: jint,
) -> jintArray {
    boundary(env, |e| {
        host::frame_transfer(id as u64,w.try_into()?,h.try_into()?,|bytes,cancel|{
            let length=i32::try_from(bytes.len()/4)?;
            let out=e.new_int_array(length)?;
            // A fixed stack block replaces the previous second full frame
            // allocation. The raw pixels and Java array coexist under one
            // admitted transfer reservation, including all partial copies.
            let mut pixels=[0i32;4096];let mut offset=0i32;
            for block in bytes.chunks(pixels.len()*4){
                if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: JNI viewport copy".into());}
                let count=block.len()/4;
                for (pixel,p) in pixels.iter_mut().zip(block.chunks_exact(4)){
                    *pixel=i32::from_be_bytes([p[3],p[0],p[1],p[2]]);
                }
                e.set_int_array_region(&out,offset,&pixels[..count])?;
                offset=offset.checked_add(i32::try_from(count)?).ok_or("E_LIMIT: JNI viewport copy offset")?;
            }
            if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: JNI viewport copy".into());}
            Ok(out.into_raw())
        })
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_objectFrame0(
    env: JNIEnv, _: JClass, id:jlong, request:JString, w:jint, h:jint,
) -> jintArray {
    boundary(env, |e| {
        let (memory,_)=string_extent(e,&request,4<<20)?;
        let request=bounded_string(e,&request,4<<20)?;
        host::object_frame_transfer(id as u64,request.as_bytes(),w.try_into()?,h.try_into()?,memory,|bytes,cancel|{
            let length=i32::try_from(bytes.len()/4)?;
            let out=e.new_int_array(length)?;
            // A fixed stack block replaces the previous second full frame
            // allocation. The raw pixels and Java array coexist under one
            // admitted transfer reservation, including all partial copies.
            let mut pixels=[0i32;4096];let mut offset=0i32;
            for block in bytes.chunks(pixels.len()*4){
                if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: JNI viewport copy".into());}
                let count=block.len()/4;
                for (pixel,p) in pixels.iter_mut().zip(block.chunks_exact(4)){
                    *pixel=i32::from_be_bytes([p[3],p[0],p[1],p[2]]);
                }
                e.set_int_array_region(&out,offset,&pixels[..count])?;
                offset=offset.checked_add(i32::try_from(count)?).ok_or("E_LIMIT: JNI viewport copy offset")?;
            }
            if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: JNI viewport copy".into());}
            Ok(out.into_raw())
        })
    })
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_close0(
    _: JNIEnv,
    _: JClass,
    id: jlong,
) {
    host::close(id as u64)
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativePackage_cancel0(
    _: JNIEnv,
    _: JClass,
    id: jlong,
) {
    host::cancel(id as u64)
}


#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeVideoDecode_beginObservation0(env:JNIEnv,_:JClass)->jlong{
    boundary(env,|_|Ok(crate::android_video_decode::begin_observation()? as jlong))
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeVideoDecode_cancelObservation0(_:JNIEnv,_:JClass,token:jlong){
    crate::android_video_decode::cancel_observation(token as u64);
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeVideoDecode_endObservation0(_:JNIEnv,_:JClass,token:jlong){
    crate::android_video_decode::end_observation(token as u64);
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeVideoDecode_observeOriginal0(env:JNIEnv,_:JClass,token:jlong,path:JString,sha:JString,mime:JString,q:JString,limits:JString)->jstring{
    boundary(env,|e|{
        crate::android_video_decode::install(e)?;
        let path=bounded_string(e,&path,64<<10)?;let sha=bounded_string(e,&sha,1024)?;let mime=bounded_string(e,&mime,1024)?;
        let q:serde_json::Value=serde_json::from_str(&bounded_string(e,&q,1<<20)?)?;
        let limits:crate::operative::Limits=serde_json::from_str(&bounded_string(e,&limits,64<<10)?)?;
        let maximum=limits.memory_bytes;
        let platform=matches!(mime.as_str(),"video/mp4"|"video/quicktime"|"video/webm"|"video/x-matroska"|"video/matroska"|"application/mp4");
        let _owned=host::admit_foreign_memory(if platform{maximum-maximum/3}else{maximum})?;
        let result=crate::android_video_decode::observe_original(token as u64,std::path::Path::new(&path),&sha,&mime,&q,limits)?;
        let raw=serde_json::to_string(&result)?;
        if raw.len()as u64>maximum/4{return Err("E_RESOURCE_EXHAUSTED: private video observation result".into());}
        Ok(e.new_string(raw)?.into_raw())
    })
}

/// Private Nexus owner Knowledge is a host-owned neutral package, not an
/// Executable session. Its typed page cannot call arbitrary native methods.
#[no_mangle]
pub extern "system" fn Java_com_asterion_nexus_NexusOwnerKnowledgeNative_request0(
    env:JNIEnv,_:JClass,path:JString,key:JString,public:JString,request:JString,
)->jstring{
    boundary(env,|e|{
        let mut input=0u64;
        for (value,bound) in [(&path,64<<10),(&key,64<<10),(&public,64),(&request,4<<20)]{
            input=input.checked_add(string_extent(e,value,bound)?.0).ok_or("E_LIMIT: personal Knowledge inputs")?;
        }
        let admission=host::begin_abi_admission()?;
        let memory=admission.memory_limit().min(crate::operative::Limits::default().memory_bytes).checked_sub(input)
            .filter(|n|*n>=16<<20).ok_or("E_RESOURCE_EXHAUSTED: personal Knowledge native admission")?;
        let path=bounded_string(e,&path,64<<10)?;let key=bounded_string(e,&key,64<<10)?;
        let public:crate::neutral::identity::Digest=bounded_string(e,&public,64)?.parse()?;
        let q:serde_json::Value=serde_json::from_str(&bounded_string(e,&request,4<<20)?)?;
        let key=if key.is_empty(){None}else{Some(std::path::Path::new(&key))};
        let input_value=crate::native_program::value_bytes(&q,memory/4,0)?;
        let result=crate::native_owner_knowledge::request(std::path::Path::new(&path),key,public.0,&q,memory-input_value)?;
        crate::native_program::value_bytes(&result,memory/4,0)?;
        let encoded=serde_json::to_string(&result)?;
        if encoded.len()as u64>memory/8{return Err("E_RESOURCE_EXHAUSTED: personal Knowledge response") .into();}
        Ok(e.new_string(encoded)?.into_raw())
    })
}
