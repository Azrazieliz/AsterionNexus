//! Android's actual MediaExtractor/MediaCodec decoding for conventional
//! compressed originals. JS/Wasm input cannot select filesystem paths.
//! The calling native query has already authorized the immutable resource.
use crate::{Result,operative::Budget};
use jni::{objects::{GlobalRef,JByteArray,JClass,JObject,JValue,JString},JavaVM,JNIEnv,sys::jboolean};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{cell::Cell,io::{Cursor,Read,Write},path::Path,sync::{OnceLock,atomic::{AtomicBool,Ordering}}};

static BRIDGE:OnceLock<(JavaVM,GlobalRef)>=OnceLock::new();
thread_local!{static ACTIVE_CANCEL:Cell<*const AtomicBool>=const{Cell::new(std::ptr::null())};}
pub(crate) fn install(env:&mut JNIEnv)->Result<()>{
    if BRIDGE.get().is_none(){
        let class=env.find_class("org/asterion/runtime/NativeVideoDecode")?;
        let vm=env.get_java_vm()?;let class=env.new_global_ref(class)?;
        let _=BRIDGE.set((vm,class));
    }Ok(())
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_NativeVideoDecode_cancelled0(_:JNIEnv,_:JClass)->jboolean{
    // Only the synchronous host decoder call on this thread installs this
    // pointer. RAII clears it before the native Budget/cancellation dies.
    ACTIVE_CANCEL.with(|slot|{let p=slot.get();if p.is_null(){1}else{(unsafe{(*p).load(Ordering::Acquire)}) as jboolean}})
}
struct CancelScope;
impl Drop for CancelScope{fn drop(&mut self){ACTIVE_CANCEL.with(|p|p.set(std::ptr::null()));}}
fn rational(n:i64)->(i128,u128){
    let mut a=n.unsigned_abs();let mut b=1_000_000u64;while b!=0{let r=a%b;a=b;b=r;}
    let divisor=a.max(1);(i128::from(n)/i128::from(divisor),u128::from(1_000_000/divisor))
}
fn clock_value(n:i64)->Value{let(n,d)=rational(n);json!({"numerator":n as i64,"denominator":d as u64})}
fn read_u32(r:&mut Cursor<&[u8]>)->Result<usize>{let mut b=[0;4];r.read_exact(&mut b)?;Ok(u32::from_be_bytes(b)as usize)}
fn read_i64(r:&mut Cursor<&[u8]>)->Result<i64>{let mut b=[0;8];r.read_exact(&mut b)?;Ok(i64::from_be_bytes(b))}
fn parse(raw:&[u8],q:&Value,sha:&str,mime:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut r=Cursor::new(raw);if read_u32(&mut r)?!=0x41563431{return Err("E_INTEGRITY: platform video receipt".into());}
    let width=read_u32(&mut r)?;let height=read_u32(&mut r)?;let track=read_u32(&mut r)?;let rotation=read_u32(&mut r)?;let count=read_u32(&mut r)?;let end=read_i64(&mut r)?;let work=u64::try_from(read_i64(&mut r)?)?;b.charge(work,0)?;
    let limit=|k:&str|q[k].as_u64().ok_or("E_RESOURCE: platform source limit");
    if width==0||height==0||count==0||count as u64>limit("maximumFrames")?||
        (width as u64).checked_mul(height as u64).is_none_or(|n|n>limit("maximumFramePixels").unwrap_or(0)||n.checked_mul(count as u64).is_none_or(|v|v>limit("maximumPixels").unwrap_or(0)))||
        !matches!(rotation,0|90|180|270){return Err("E_RESOURCE: actual platform video dimensions".into());}
    let mut utf=[0;2];r.read_exact(&mut utf)?;let length=u16::from_be_bytes(utf)as usize;
    if length==0||length>128{return Err("E_TYPE: actual platform codec MIME".into());}
    let mut codec=vec![0;length];r.read_exact(&mut codec)?;let codec=String::from_utf8(codec)?;
    if !codec.starts_with("video/"){return Err("E_TYPE: actual selected platform video codec".into());}
    let mut times=Vec::with_capacity(count);
    if (count as u64)*64>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: actual platform clock".into());}
    for _ in 0..count{b.branch()?;let value=read_i64(&mut r)?;if value<0||times.last().is_some_and(|t|*t>=value){return Err("E_CLOCK: platform original display order".into());}times.push(value);}
    if end<=*times.last().unwrap(){return Err("E_CLOCK: actual terminal frame extent".into());}
    let first=read_u32(&mut r)?;let frames=read_u32(&mut r)?;let rows=read_u32(&mut r)?;let columns=read_u32(&mut r)?;
    let selected=q["mode"]=="window";
    let span=if selected{first..first.checked_add(frames).filter(|n|*n<=count).ok_or("E_CLOCK: original platform window")?}else{0..count};
    let mut clock=Sha256::new();clock.update(b"asterion.original-video-clock/1\0");
    let mut positions=Vec::new();let mut durations=Vec::new();let mut declared=Vec::new();
    for(i,time)in times.iter().copied().enumerate(){b.branch()?;let delta=times.get(i+1).copied().unwrap_or(end)-time;
        for v in [time,delta]{let(n,d)=rational(v);clock.update(n.to_le_bytes());clock.update(d.to_le_bytes());}
        // The extractor presents a track end and actual timestamps, not a
        // per-packet declared duration. Preserve that distinction.
        clock.update([0]);if span.contains(&i){positions.push(clock_value(time));durations.push(clock_value(delta));declared.push(Value::Null);}
    }
    let clock_digest=format!("{:x}",clock.finalize());
    if let Some(pin)=q.get("observedWindowSource"){
        if pin["sourceSha256"]!=sha||pin["frameCount"]!=count||pin["frameClockDigest"]!=clock_digest{return Err("E_CLOCK: platform source clock differs from retained original".into());}
    }
    let container=if mime.contains("webm"){"webm"}else if mime.contains("matroska"){"matroska"}else{"quicktime"};
    let source_shape=json!([1,4,count,height,width]);
    let source=json!({"container":container,"codec":codec,"track":track,"sampleExtent":[width,height],"sourceOrientation":rotation,
        "orientationApplied":true,"pixelSpace":"platform-presented-sdr-rgba8","presentation":"actual-extractor-sample-presentation-microseconds","declaredEnd":clock_value(end)});
    let mut native=json!({"source":source,"width":width,"height":height,"frameCount":count,"declaredDurations":declared,
        "pixelRepresentation":"straight-alpha-rgba8-derived-from-actual-codec","conversion":"android-mediacodec-yuv420-sdr",
        "originalResourcePreserved":true,"canonicalRepresentationReplaced":false,"sourceShape":source_shape,
        "frameClockDigest":clock_digest,"implementation":"android-platform-video-presentation-window"});
    let raster=if selected{
        let axes=|name:&str|->Result<Vec<usize>>{q[name].as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: platform video axes")?.iter().map(|v|Ok(usize::try_from(v.as_u64().ok_or("E_SHAPE: platform video axis")?)?)).collect()};
        let origin=axes("origin")?;let extent=axes("conditioningExtent")?;
        let overview=q["spatialProjection"]=="whole-canvas";
        let(ow,oh)=(extent[3],extent[2]);
        let(fit_w,fit_h)=if overview&&width*oh>=height*ow{(ow,(height*ow/width).max(1))}else if overview{((width*oh/height).max(1),oh)}else{(ow.min(width.saturating_sub(origin[3])),oh.min(height.saturating_sub(origin[2])))};
        if overview&&(origin[2]!=0||origin[3]!=0){return Err("E_SCOPE: whole platform canvas".into());}
        if origin[0]!=0||extent[0]!=4||origin[1]!=first||first>=count||origin[2]>=height||origin[3]>=width||
            frames!=extent[1].min(count-first)||rows!=fit_h||columns!=fit_w||
            frames==0||rows==0||columns==0{return Err("E_INTEGRITY: actual returned platform window extent".into());}
        let n=extent.iter().try_fold(1usize,|n,a|n.checked_mul(*a).ok_or("E_LIMIT: platform projection"))?;
        let size=frames.checked_mul(rows).and_then(|n|n.checked_mul(columns)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: platform raster extent")?;
        let start=usize::try_from(r.position())?;
        if raw.len().checked_sub(start)!=Some(size)||n as u64*96>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: actual platform raster projection".into());}
        let mut values=vec![0f32;n];
        for t in 0..frames{for y in 0..rows{b.charge(columns as u64*8+1,0)?;for x in 0..columns{for c in 0..4{
            let i=((t*rows+y)*columns+x)*4+c;
            let at=((c*extent[1]+t)*extent[2]+y)*extent[3]+x;
            values[at]=f32::from(raw[start+i])/127.5-1.0;
        }}}}
        native["clockWindow"]=json!({"firstFrame":first,"frameCount":frames,"clockDigest":clock_digest,"digestCoversFullSource":true});
        native["conditioning"]=json!({"origin":origin,"validExtent":[4,frames,rows,columns],"viewExtent":extent,
            "paddingIsObserved":false,"coordinateSystem":if overview{"original-full-canvas-fit"}else{"original-presented-frame-rgba-index"}});
        native["packetRasterObservation"]=json!({"firstFrame":first,"frameCount":frames,"completeClockVerified":true,"decodedWholeSource":frames==count});
        json!({"shape":[1,extent[0],extent[1],extent[2],extent[3]],"dtype":"f32","values":values})
    }else{
        if frames!=0||rows!=0||columns!=0||r.position()as usize!=raw.len(){return Err("E_INTEGRITY: platform description contains unused raster".into());}
        json!({"shape":source_shape,"dtype":"f32"})
    };
    Ok(json!({"frames":raster,"positions":positions,"durations":durations,"sourceSha256":sha,"native":native}))
}
pub(crate) fn decode(q:&Value,info:&Value,scratch:&Path,b:&mut Budget<'_>,mut read:impl FnMut(u64,u64,&mut Budget<'_>)->Result<Vec<u8>>)->Result<Value>{
    let (vm,class)=BRIDGE.get().ok_or("E_UNAVAILABLE: Android platform video codec bridge")?;
    let size=info["size"].as_u64().filter(|n|*n>0&&*n<=q["maximumSourceBytes"].as_u64().unwrap_or(0)).ok_or("E_RESOURCE: actual original video extent")?;
    let sha=info["sha256"].as_str().ok_or("E_INTEGRITY: original video SHA")?;
    let mime=info["mime"].as_str().ok_or("E_TYPE: original video MIME")?;
    // Private parent from the active native package host; never supplied by
    // a file program. Temporary bytes are released on cancellation/failure.
    if !scratch.is_dir()||scratch.canonicalize()?!=scratch.to_path_buf(){return Err("E_PERMISSION: private video decode directory".into());}
    let remaining=b.limits.output_bytes.saturating_sub(b.output_bytes);
    if size>remaining{return Err("E_RESOURCE_EXHAUSTED: original video needs temporary private decoding space".into());}
    let mut file=tempfile::Builder::new().prefix("native-video-").tempfile_in(scratch)?;
    let mut hasher=Sha256::new();let mut at=0;
    while at<size{b.check()?;let z=(at+(1<<20)).min(size);let bytes=read(at,z,b)?;if bytes.len()as u64!=z-at{return Err("E_INTEGRITY: actual source video bytes".into());}
        b.charge(bytes.len()as u64/8+1,0)?;file.write_all(&bytes)?;hasher.update(&bytes);at=z;}
    if format!("{:x}",hasher.finalize())!=sha{return Err("E_INTEGRITY: platform video source hash changed".into());}
    file.as_file_mut().flush()?;b.output_bytes=b.output_bytes.checked_add(size).ok_or("E_LIMIT: platform decode spool")?;
    let memory=b.limits.memory_bytes/3;
    #[cfg(target_os="android")] let admission=crate::host::admit_foreign_memory(memory)?;
    #[cfg(not(target_os="android"))] let admission=();
    let mut request_value=q.clone();request_value["platformWorkLimit"]=json!(b.limits.work.saturating_sub(b.work));
    let cancel=b.cancellation();ACTIVE_CANCEL.with(|p|p.set(cancel as *const AtomicBool));let _scope=CancelScope;
    let raw:Vec<u8>={
        let mut env=vm.attach_current_thread()?;
        env.with_local_frame(16,|env|->Result<Vec<u8>>{
            let path=JObject::from(env.new_string(file.path().to_str().ok_or("E_TYPE: private platform video path")?)?);
            let request=JObject::from(env.new_string(serde_json::to_string(&request_value)?)?);
            let c:&JClass=class.as_obj().into();
            let result=env.call_static_method(c,"decode","(Ljava/lang/String;Ljava/lang/String;J)[B",
                &[JValue::Object(&path),JValue::Object(&request),JValue::Long(i64::try_from(memory)?)]);
            let array=match result{Ok(v)=>JByteArray::from(v.l()?),Err(e)=>{
                if env.exception_check()?{let exception=env.exception_occurred()?;env.exception_clear()?;
                    let msg=env.call_method(&exception,"getMessage","()Ljava/lang/String;",&[])?.l()?;
                    if !msg.is_null(){let s:JString=JString::from(msg);let text:String=env.get_string(&s)?.into();return Err(format!("E_MEDIA: platform video: {text}").into());}
                }return Err(e.into());
            }};
            let bytes=env.get_array_length(&array)?as u64;
            if bytes>memory/3{return Err("E_RESOURCE_EXHAUSTED: platform video reply".into());}
            Ok(env.convert_byte_array(&array)?)
        })?
    };
    drop(admission);b.check()?;parse(&raw,q,sha,mime,b)
}
