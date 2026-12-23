//! An ordinary material/light/camera-only scene owns a real timed clip
//! even without geometry deformation. Extensions append their first real
//! channel to an in-memory clip; no artificial joint, no-op weights or
//! structurally empty emitted GLB animation is involved.
use super::{Budget,Result,Value,glb_times,json,mechanical_glb};
use std::sync::atomic::AtomicBool;

pub(super) fn stage(document:&mut Value,timeline:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if let Some(clips)=document.get("animations"){
        if clips.as_array().is_none_or(|v|v.len()!=1||v[0]["channels"].as_array().is_none_or(Vec::is_empty)||
            v[0]["samplers"].as_array().is_none_or(Vec::is_empty)){
            return Err("E_BINDING: a timed appearance scene needs one real admitted primary animation".into());
        }
        return Ok(None);
    }
    let times=timeline["times"].as_array().filter(|v|v.len()>=2)
        .ok_or("E_CLOCK: real appearance-only clip needs a complete exact native timeline")?;
    let extent=crate::native_program::value_bytes(&timeline["times"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent.checked_mul(3).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: appearance-only primary clock staging")?)?;
    b.charge(extent.div_ceil(8)+1,c)?;
    let observed=glb_times(&timeline["times"])?;
    if observed[0]!=0.||!mechanical_glb::exact_clock_key(&timeline["duration"],*observed.last()
        .ok_or("E_CLOCK: actual terminal active appearance clock")?,b,c)?{
        return Err("E_CLOCK: exact ordinary appearance-only clip origin and duration".into());
    }
    for (key,t) in times.iter().zip(observed){
        b.charge(32,c)?;
        if !mechanical_glb::exact_clock_key(key,t,b,c)?{
            return Err(mechanical_glb::Unavailable("appearance-only clip clock is not exactly portable binary32").into());
        }
    }
    let clip=json!({"name":"Asterion authored appearance","samplers":[],"channels":[],
        "extras":{"nativeClock":timeline["times"],"duration":timeline["duration"],"sourcePins":timeline["sourcePins"]}});
    document["animations"]=json!([clip]);
    Ok(Some(clip))
}
pub(super) fn prefix<'a>(original:&'a Value,seed:&'a Option<Value>,field:&str)->Result<&'a [Value]>{
    let clip=seed.as_ref().unwrap_or(&original["animations"][0]);
    clip[field].as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: complete actual primary appearance clip prefix".into())
}
pub(super) fn check(document:&Value,original:&Value,seed:&Option<Value>,channels:usize)->Result<()>{
    let clips=document["animations"].as_array().filter(|v|v.len()==1).ok_or("E_EXPORT: exactly one actual authored appearance clip")?;
    let actual=&clips[0];
    let expected=seed.as_ref().unwrap_or(&original["animations"][0]);
    for field in ["channels","samplers"]{
        let prefix=prefix(original,seed,field)?;
        let rows=actual[field].as_array().ok_or("E_EXPORT: actual authored appearance clip arrays")?;
        if !rows.starts_with(prefix)||rows.len()!=prefix.len().checked_add(channels).ok_or("E_LIMIT: actual combined animation extent")?{
            return Err("E_EXPORT: actual appearance append changed existing animation or omitted owned channels".into());
        }
    }
    let actual=actual.as_object().ok_or("E_EXPORT: actual owned appearance clip header")?;
    let expected=expected.as_object().ok_or("E_EXPORT: verified base appearance clip header")?;
    if actual.len()!=expected.len()||expected.iter().any(|(field,value)|field!="channels"&&field!="samplers"&&actual.get(field)!=Some(value)){
        return Err("E_EXPORT: actual native authored appearance clock metadata or clip identity changed".into());
    }
    Ok(())
}
pub(super) fn restore(document:&mut Value,original:&Value,seed:&Option<Value>)->Result<()>{
    if seed.is_some(){
        document.as_object_mut().ok_or("E_EXPORT: actual portable appearance document")?.remove("animations");
    }else{
        for field in ["channels","samplers"]{
            let keep=prefix(original,seed,field)?.len();
            document["animations"][0][field].as_array_mut().ok_or("E_EXPORT: actual base appearance clip prefix")?.truncate(keep);
        }
    }
    Ok(())
}
