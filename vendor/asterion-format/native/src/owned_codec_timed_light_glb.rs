//! Conventional KHR_animation_pointer directional spectral radiance.
//! Khronos glTF Object Model §5.2 defines the mutable punctual light color.
//! Use a single constant nonnegative intensity to retain each authored
//! linear or stepped RGB law, rather than interpolating two factors.
use super::{direct_light_glb,material_glb,mechanical_glb,number,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeSet,sync::atomic::{AtomicBool,Ordering}};

const POINTER:&str="KHR_animation_pointer";
const LIGHTS:&str="KHR_lights_punctual";
const PREFIX:&str="/extensions/KHR_lights_punctual/lights/";
fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_SHAPE: conventional light array".into())}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_BINDING: conventional light index")?)?)}
fn key_values<const N:usize>(row:&Value,maximum:f64)->Result<[f64;N]>{
    let values=list(row)?;if values.len()!=N{return Err("E_SHAPE: complete light color key".into());}
    let mut result=[0.;N];
    for (out,src) in result.iter_mut().zip(values){
        *out=number(src)?;if *out<0.||*out>maximum{return Err("E_RANGE: portable light color domain".into());}
    }
    Ok(result)
}
fn cancel_now(c:&AtomicBool)->Result<()>{if c.load(Ordering::Relaxed){return Err("E_CANCELLED: native timed directional light".into());}Ok(())}
pub(super) fn requested(source:&Value)->bool{
    source["directional"].as_array().is_some_and(|v|v.iter().any(|light|light.get("radianceTrack").is_some()||light.get("orientationTrack").is_some()))
}
pub(crate) fn pointer_slot(pointer:&str)->Result<Option<usize>>{
    let Some(value)=pointer.strip_prefix(PREFIX)else{return Ok(None)};
    let (slot,field)=value.split_once('/').ok_or("E_TYPE: actual light color pointer")?;
    let parsed=slot.parse::<usize>()?;
    if field!="color"||parsed.to_string()!=slot{return Err("E_SCOPE: only canonical direct light color pointers are supported".into());}
    Ok(Some(parsed))
}
fn field(path:&Value)->Option<&str>{path["target"]["extensions"][POINTER]["pointer"].as_str()}

fn kind(width:usize)->&'static str{match width{1=>"SCALAR",3=>"VEC3",4=>"VEC4",_=>""}}
fn light_rotation_target(document:&Value,channel:&Value)->Result<Option<usize>>{
    if channel["target"]["path"]!="rotation"{return Ok(None);}
    let node=index(&channel["target"]["node"])?;
    let node_row=list(&document["nodes"])?.get(node).ok_or("E_BINDING: actual light rotation node")?;
    Ok((!node_row["extensions"][LIGHTS].is_null()).then_some(node))
}
/// Preflight actual light output extents before retaining decoded JSON
/// curve banks. The full reader still verifies every sampler and buffer.
pub(crate) fn declared_key_extent(document:&Value,c:&AtomicBool)->Result<usize>{
    let mut total=0usize;
    let animations=document["animations"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    for clip in animations{
        for channel in list(&clip["channels"])?{
            cancel_now(c)?;
            let pointer=field(channel).map(pointer_slot).transpose()?.flatten();
            if pointer.is_none()&&light_rotation_target(document,channel)?.is_none(){continue;}
            let sample=list(&clip["samplers"])?.get(index(&channel["sampler"])?).ok_or("E_BINDING: admitted direct light sampler")?;
            let count=index(&list(&document["accessors"])?.get(index(&sample["output"])?)
                .ok_or("E_BINDING: admitted time-varying light accessor")?["count"])?;
            if !(2..=4096).contains(&count){return Err("E_LIMIT: admitted direct light curve size".into());}
            total=total.checked_add(count).filter(|v|*v<=32768).ok_or("E_LIMIT: admitted aggregate direct light key size")?;
        }
    }
    Ok(total)
}
fn samples<'a>(doc:&Value,bin:&'a[u8],access:&Value,width:usize)->Result<(usize,&'a[u8])>{
    let a=list(&doc["accessors"])?.get(index(access)?).ok_or("E_BINDING: actual light key accessor")?;
    let count=index(&a["count"])?;
    if !(2..=4096).contains(&count)||a["componentType"]!=5126||a["type"]!=kind(width)||
        a.get("sparse").is_some()||a["normalized"]==true||a.get("byteOffset").is_some_and(|v|v.as_u64()!=Some(0)){
        return Err("E_SCOPE: actual dense binary32 conventional light accessor".into());
    }
    let view=list(&doc["bufferViews"])?.get(index(&a["bufferView"])?).ok_or("E_BINDING: actual light buffer view")?;
    let offset=view.get("byteOffset").map(index).transpose()?.unwrap_or(0);
    let length=count.checked_mul(width*4).ok_or("E_LIMIT: light sample extent")?;
    if offset%4!=0||view["buffer"]!=0||view.get("byteStride").is_some()||index(&view["byteLength"])?!=length{
        return Err("E_BINDING: exact conventional light key byte range".into());
    }
    let end=offset.checked_add(length).ok_or("E_LIMIT: light key byte end")?;
    Ok((count,bin.get(offset..end).ok_or("E_BINDING: actual embedded light key range")?))
}
fn f32_samples(bytes:&[u8])->impl Iterator<Item=f32>+'_{
    bytes.chunks_exact(4).map(|r|f32::from_le_bytes([r[0],r[1],r[2],r[3]]))
}
pub(super) fn read_tracks(document:&Value,bytes:&[u8],lights:&[Value],c:&AtomicBool)->Result<Vec<Value>>{
    let animations=document["animations"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    if declared_key_extent(document,c)?==0{return Ok(Vec::new());}
    let mut slots=BTreeSet::new();let mut tracks=Vec::new();let mut total=0usize;
    let glb=gltf::binary::Glb::from_slice(bytes)?;
    let bin=glb.bin.as_deref().ok_or("E_BINDING: embedded light sample buffer")?;
    for (animation,clip) in animations.iter().enumerate(){
        for channel in list(&clip["channels"])?{
            cancel_now(c)?;
            if let Some(node)=light_rotation_target(document,channel)?{
                let slot=lights.iter().position(|l|l["portableLightNode"].as_u64()==Some(node as u64))
                    .ok_or("E_BINDING: animated direction targets a nonactive punctual light")?;
                if animation!=0||!slots.insert((slot,true)){return Err("E_SCOPE: exact one active directional orientation curve".into());}
                let source=list(&clip["samplers"])?.get(index(&channel["sampler"])?).ok_or("E_BINDING: actual directional orientation sampler")?;
                let mode=match source["interpolation"].as_str(){Some("STEP")=>"step",Some("LINEAR")=>"linear",
                    _=>return Err("E_SCOPE: actual directional light uses step or shortest-arc quaternion interpolation".into())};
                let (count,times)=samples(document,bin,&source["input"],1)?;
                let (values,quaternions)=samples(document,bin,&source["output"],4)?;
                if values!=count{return Err("E_SHAPE: actual light orientation key clock extent".into());}
                total=total.checked_add(count).filter(|n|*n<=32768).ok_or("E_LIMIT: aggregate portable light keys")?;
                let mut clocks=Vec::new();let mut keys=Vec::new();
                clocks.try_reserve_exact(count)?;keys.try_reserve_exact(count)?;
                for (time,data) in f32_samples(times).zip(quaternions.chunks_exact(16)){
                    cancel_now(c)?;
                    if !time.is_finite()||time<0.||clocks.last().is_some_and(|v|*v>=time){
                        return Err("E_CLOCK: actual portable orientation key clock".into());
                    }
                    let mut rotation=[0.;4];
                    for (out,value) in rotation.iter_mut().zip(f32_samples(data)){*out=value;}
                    crate::scene_camera_dolly::normalized(rotation)?;
                    clocks.push(time);keys.push(rotation);
                }
                let initial=crate::scene_camera_dolly::camera_basis(crate::scene_camera_dolly::normalized(keys[0])?)[2];
                let rest=&lights[slot]["direction"];
                if clocks[0]!=0.||!(0..3).all(|k|rest[k].as_f64().is_some_and(|v|(v-initial[k]).abs()<=2e-6)){
                    return Err("E_BINDING: actual first decoded direction must equal the active original light".into());
                }
                tracks.push(json!({"kind":"orientation","lightSlot":slot,"times":clocks,"orientations":keys,"interpolation":mode}));
                continue;
            }
            let Some(pointer)=field(channel)else{continue};
            let Some(slot)=pointer_slot(pointer)?else{continue};
            let mut matching=lights.iter().enumerate().filter(|(_,l)|l["portableLightSlot"].as_u64()==Some(slot as u64));
            let (slot_display,_)=matching.next().ok_or("E_BINDING: light pointer must target an actual active scene-root light")?;
            if matching.next().is_some()||animation!=0||channel["target"]["path"]!="pointer"||channel["target"].get("node").is_some()||!slots.insert((slot_display,false)){
                return Err("E_SCOPE: exactly one active direct light curve per portable production clip".into());
            }
            let sampler=list(&clip["samplers"])?.get(index(&channel["sampler"])?).ok_or("E_BINDING: actual light sampler")?;
            let mode=match sampler["interpolation"].as_str(){Some("STEP")=>"step",Some("LINEAR")=>"linear",
                _=>return Err("E_SCOPE: actual linear or step light interpolation".into())};
            let (count,times)=samples(document,bin,&sampler["input"],1)?;
            let (colors,values)=samples(document,bin,&sampler["output"],3)?;
            total=total.checked_add(count).filter(|x|*x<=32768).ok_or("E_LIMIT: retained aggregate light curve storage")?;
            if colors!=count{return Err("E_SHAPE: exact direct-light key and clock incidence".into());}
            let intensity=number(&document["extensions"][LIGHTS]["lights"][slot]["intensity"])?;
            if intensity<0.||intensity>1e6{return Err("E_RANGE: exact portable light intensity".into());}
            let mut times_out=Vec::new();let mut values_out=Vec::new();
            times_out.try_reserve_exact(count)?;values_out.try_reserve_exact(count)?;
            for (time,row) in f32_samples(times).zip(values.chunks_exact(12)){
                cancel_now(c)?;
                if !time.is_finite()||time<0.||times_out.last().is_some_and(|t|*t>=time){
                    return Err("E_CLOCK: actual distinct conventional radiance key times".into());
                }
                let mut color=[0.;3];
                for (out,component) in color.iter_mut().zip(f32_samples(row)){
                    if !(0.0..=1.0).contains(&component){return Err("E_RANGE: portable spectral light sample".into());}
                    *out=f64::from(component)*intensity;
                }
                times_out.push(time);values_out.push(color);
            }
            if times_out[0]!=0.||key_values::<3>(&lights[slot_display]["radiance"],1e6)?.into_iter().zip(values_out[0])
                .any(|(a,z)|(a-z).abs()>1e-6+1e-6*a){
                return Err("E_BINDING: first portable light key changed the actual rest light".into());
            }
            tracks.push(json!({"kind":"radiance","lightSlot":slot_display,"times":times_out,"radiances":values_out,"interpolation":mode}));
        }
    }
    Ok(tracks)
}

struct Track{slot:usize,times:Vec<f32>,radiances:Vec<[f64;3]>,step:bool}
fn plan(source:&Value,timeline:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Track>>{
    let mut result=Vec::new();let mut total=0usize;
    let actual=list(&timeline["times"])?;
    if actual.len()<2||actual.last()!=Some(&timeline["duration"]){return Err("E_BINDING: original timed light clip extent".into());}
    for (slot,light) in list(&source["directional"])?.iter().enumerate(){
        let Some(track)=light.get("radianceTrack")else{continue};
        let step=match track["interpolation"].as_str(){Some("step")=>true,Some("linear")=>false,_=>return Err("E_SCOPE: native radiance interpolation".into())};
        let clock=list(&track["times"])?;let keys=list(&track["radiances"])?;
        if track["schema"]!="asterion.native-directional-radiance-track/1"||track.as_object().is_none_or(|v|v.len()!=4)||
            !(2..=4096).contains(&clock.len())||clock.len()!=keys.len()||clock.first()!=actual.first()||clock.last()!=actual.last(){
            return Err("E_BINDING: conventional light must retain the exact native clip start and end".into());
        }
        total=total.checked_add(clock.len()).filter(|n|*n<=32768).ok_or("E_LIMIT: aggregate authored light keys")?;
        b.reserve(u64::try_from(clock.len())?.checked_mul(256).ok_or("E_LIMIT: actual conventional light plan")?)?;
        let mut times=Vec::new();let mut radiances=Vec::new();
        for (raw,value) in clock.iter().zip(keys){
            b.charge(96,c)?;
            let [n,d]=crate::scene_camera_dolly::exact_time(raw)?;
            let t=(n as f64/d as f64)as f32;
            if !mechanical_glb::exact_conventional_clock(raw,t,b,c)?||times.last().is_some_and(|z|*z>=t){
                return Err(mechanical_glb::Unavailable("directional light authored clocks are not exact distinct conventional keys").into());
            }
            times.push(t);
            radiances.push(key_values::<3>(value,1e6)?.map(|v|f64::from(v as f32)));
        }
        if times[0]!=0.||radiances[0]!=key_values::<3>(&light["radiance"],1e6)?.map(|v|f64::from(v as f32)){
            return Err("E_BINDING: first timed light key must equal its authored original".into());
        }
        result.push(Track{slot,times,radiances,step});
    }
    Ok(result)
}
struct RotationTrack{slot:usize,times:Vec<f32>,keys:Vec<[f32;4]>,step:bool}
fn rotations(source:&Value,timeline:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<RotationTrack>>{
    let mut result=Vec::new();let mut total=0usize;
    let actual=list(&timeline["times"])?;
    for (slot,light) in list(&source["directional"])?.iter().enumerate(){
        let Some(track)=light.get("orientationTrack")else{continue};
        let clock=list(&track["times"])?;let q=list(&track["orientations"])?;
        if track["schema"]!="asterion.native-directional-orientation-track/1"||track.as_object().is_none_or(|v|v.len()!=4)||
            !(2..=4096).contains(&clock.len())||q.len()!=clock.len()||clock.first()!=actual.first()||clock.last()!=actual.last(){
            return Err("E_BINDING: retained native light orientation and full clip clock".into());
        }
        let step=match track["interpolation"].as_str(){Some("step")=>true,Some("linear")=>false,
            _=>return Err("E_SCOPE: actual native direction interpolation".into())};
        total=total.checked_add(clock.len()).filter(|n|*n<=32768).ok_or("E_LIMIT: aggregate authored light rotations")?;
        b.reserve(u64::try_from(clock.len())?.checked_mul(192).ok_or("E_LIMIT: actual light rotation plan extent")?)?;
        let mut times=Vec::new();let mut keys=Vec::new();
        for (time,orientation) in clock.iter().zip(q){
            b.charge(96,c)?;
            let [n,d]=crate::scene_camera_dolly::exact_time(time)?;
            let t=(n as f64/d as f64)as f32;
            if !mechanical_glb::exact_conventional_clock(time,t,b,c)?||times.last().is_some_and(|z|*z>=t){
                return Err(mechanical_glb::Unavailable("directional orientation clock is not conventionally exact").into());
            }
            times.push(t);keys.push(crate::scene_asset::light_timeline::orientation(orientation)?);
        }
        if times[0]!=0.{return Err("E_CLOCK: actual directional orientation playback starts at zero".into());}
        result.push(RotationTrack{slot,times,keys,step});
    }
    Ok(result)
}

fn add_samples(doc:&mut Value,tail:&mut Vec<u8>,offset:usize,data:impl Iterator<Item=f32>,count:usize,width:usize,min_max:Option<[f32;2]>)->Result<usize>{
    let absolute=offset.checked_add(tail.len()).ok_or("E_LIMIT: actual light append offset")?;
    let length=count.checked_mul(width*4).ok_or("E_LIMIT: actual light append bytes")?;
    tail.try_reserve_exact(length)?;
    for value in data{tail.extend_from_slice(&value.to_le_bytes());}
    if offset.checked_add(tail.len())!=absolute.checked_add(length){return Err("E_SHAPE: actual light float append incidence".into());}
    let views=doc["bufferViews"].as_array_mut().ok_or("E_BINDING: retained light append buffer views")?;
    let view=views.len();views.push(json!({"buffer":0,"byteOffset":absolute,"byteLength":length}));
    let accessors=doc["accessors"].as_array_mut().ok_or("E_BINDING: retained light append accessors")?;
    let index=accessors.len();
    let mut record=json!({"bufferView":view,"componentType":5126,"type":kind(width),"count":count});
    if let Some([low,high])=min_max{record["min"]=json!([low]);record["max"]=json!([high]);}
    accessors.push(record);Ok(index)
}

pub(super) fn extend(source:&Value,timeline:&Value,core:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let tracks=plan(source,timeline,b,c)?;
        let rotation_tracks=rotations(source,timeline,b,c)?;
        let original=direct_light_glb::document(core,b,c)?;
        b.reserve(crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let mut doc=original.clone();
        let core_glb=gltf::binary::Glb::from_slice(core)?;
        let bin=core_glb.bin.as_deref().ok_or("E_BINDING: actual conventional scene buffer")?;
        let seed=super::primary_glb_clip::stage(&mut doc,timeline,b,c)?;
        let mut tail=Vec::new();
        for track in &tracks{
            b.charge(128,c)?;b.reserve(u64::try_from(track.times.len())?.checked_mul(128).ok_or("E_LIMIT: conventional radiance binary workspace")?)?;
            let scale=track.radiances.iter().flatten().copied().fold(1.,f64::max);
            let light=&mut doc["extensions"][LIGHTS]["lights"][track.slot];
            if light["type"]!="directional"{return Err("E_BINDING: actual unchanged light node must be directional".into());}
            light["intensity"]=json!(scale);light["color"]=json!(track.radiances[0].map(|v|(v/scale)as f32));
            let count=track.times.len();
            let input=add_samples(&mut doc,&mut tail,bin.len(),track.times.iter().copied(),count,1,Some([track.times[0],track.times[count-1]]))?;
            let output=add_samples(&mut doc,&mut tail,bin.len(),track.radiances.iter().flat_map(|v|v.map(|a|(a/scale)as f32)),count,3,None)?;
            let clip=&mut doc["animations"][0];
            let samplers=clip["samplers"].as_array_mut().ok_or("E_BINDING: existing owned mechanical conventional clip")?;
            let sampler=samplers.len();
            samplers.push(json!({"input":input,"output":output,"interpolation":if track.step{"STEP"}else{"LINEAR"}}));
            clip["channels"].as_array_mut().ok_or("E_BINDING: existing mechanical clip channels")?.push(json!({"sampler":sampler,
                "target":{"path":"pointer","extensions":{(POINTER):{"pointer":format!("{PREFIX}{}/color",track.slot)}}}}));
        }
        let original_scene=index(&original["scene"])?;
        let base_lights=direct_light_glb::read_scene_lights(&original,core,original_scene,c)?
            .ok_or("E_BINDING: actual active light layout for authored directions")?;
        let directional=list(&base_lights["directional"])?;
        let mut touched_nodes=BTreeSet::new();
        for track in &rotation_tracks{
            b.charge(128,c)?;b.reserve(u64::try_from(track.times.len())?.checked_mul(128).ok_or("E_LIMIT: conventional light orientation workspace")?)?;
            let light=directional.get(track.slot).ok_or("E_BINDING: authored light slot")?;
            let node=index(&light["portableLightNode"])?;
            let initial=crate::scene_camera_dolly::camera_basis(crate::scene_camera_dolly::normalized(track.keys[0])?)[2];
            if !(0..3).all(|k|light["direction"][k].as_f64().is_some_and(|v|(v-initial[k]).abs()<=2e-6)){
                return Err("E_BINDING: authored light rotation does not start from actual original direction".into());
            }
            doc["nodes"][node]["rotation"]=json!(track.keys[0]);touched_nodes.insert(node);
            let count=track.times.len();
            let input=add_samples(&mut doc,&mut tail,bin.len(),track.times.iter().copied(),count,1,Some([0.,track.times[count-1]]))?;
            let output=add_samples(&mut doc,&mut tail,bin.len(),track.keys.iter().flatten().copied(),count,4,None)?;
            let clip=&mut doc["animations"][0];
            let samplers=clip["samplers"].as_array_mut().ok_or("E_BINDING: existing owned light rotation clip")?;
            let sampler=samplers.len();
            samplers.push(json!({"input":input,"output":output,"interpolation":if track.step{"STEP"}else{"LINEAR"}}));
            clip["channels"].as_array_mut().ok_or("E_BINDING: existing mechanical clip rotation channels")?
                .push(json!({"sampler":sampler,"target":{"path":"rotation","node":node}}));
        }
        for key in ["extensionsUsed","extensionsRequired"]{
            if tracks.is_empty(){break;}
            if doc[key].is_null(){doc[key]=json!([]);}
            let ext=doc[key].as_array_mut().ok_or("E_BINDING: conventional radiance extension declarations")?;
            if !ext.iter().any(|v|v==POINTER){ext.push(json!(POINTER));}
        }
        doc["buffers"][0]["byteLength"]=json!(bin.len().checked_add(tail.len()).ok_or("E_LIMIT: light appended bytes")?);
        let out=material_glb::serialize(&doc,bin,&tail,b,c)?;
        let actual=direct_light_glb::document(&out,b,c)?;
        let observed=direct_light_glb::read_scene_lights(&actual,&out,index(&original["scene"])?,c)?
            .ok_or("E_EXPORT: active conventional direct lights were lost")?;
        let nodes=list(&actual["nodes"])?;let expected_nodes=list(&original["nodes"])?;
        if nodes.len()!=expected_nodes.len(){return Err("E_EXPORT: direct illumination rewrote the active node domain".into());}
        for (i,(new,old)) in nodes.iter().zip(expected_nodes).enumerate(){
            if touched_nodes.contains(&i){
                let old=old.as_object().ok_or("E_EXPORT: original directional node")?;
                let new=new.as_object().ok_or("E_EXPORT: actual animated directional node")?;
                if old.len()!=new.len()||old.iter().any(|(key,value)|key!="rotation"&&new.get(key)!=Some(value)){
                    return Err("E_EXPORT: directional pose altered unrelated active node fields".into());
                }
            }else if new!=old{return Err("E_EXPORT: directional pose altered an unrelated node".into());}
        }
        for key in ["meshes","scenes","materials","images","textures","skins"]{
            if actual[key]!=original[key]{return Err("E_EXPORT: conventional radiance changed underlying scene authority".into());}
        }
        super::primary_glb_clip::check(&actual,&original,&seed,tracks.len().checked_add(rotation_tracks.len())
            .ok_or("E_LIMIT: actual timed light channel append count")?)?;
        let reopened=gltf::binary::Glb::from_slice(&out)?;
        if reopened.bin.as_deref().and_then(|v|v.get(..bin.len()))!=Some(bin){
            return Err("E_EXPORT: conventional light rewrite changed retained binary geometry or material clocks".into());
        }
        let rows=list(&observed["portableTimedRadiance"])?;
        if rows.len()!=tracks.len()+rotation_tracks.len(){return Err("E_EXPORT: exact reopened directional light channel incidence".into());}
        let mut error=0f64;
        for (track,seen) in tracks.iter().zip(rows.iter().filter(|row|row["kind"]=="radiance")){
            if index(&seen["lightSlot"])?!=track.slot||seen["interpolation"]!=if track.step{"step"}else{"linear"}||
                seen["times"]!=json!(track.times){return Err("E_EXPORT: actual conventional direct radiance clock or law changed".into());}
            let values=list(&seen["radiances"])?;
            if values.len()!=track.radiances.len(){return Err("E_EXPORT: actual conventional radiance key extent changed".into());}
            for (key,desired) in values.iter().zip(&track.radiances){
                b.charge(32,c)?;
                for (seen,want) in key_values::<3>(key,1e6)?.into_iter().zip(desired){
                    let diff=(seen-*want).abs();
                    if diff>1e-6+1e-6 * *want{return Err("E_EXPORT: actual conventional spectral radiance changed its source key".into());}
                    error=error.max(diff);
                }
            }
        }
        for (expected,actual) in rotation_tracks.iter().zip(rows.iter().filter(|row|row["kind"]=="orientation")){
            b.charge(u64::try_from(expected.times.len())?.saturating_mul(32),c)?;
            if index(&actual["lightSlot"])?!=expected.slot||actual["times"]!=json!(expected.times)||
                actual["orientations"]!=json!(expected.keys)||actual["interpolation"]!=if expected.step{"step"}else{"linear"}{
                return Err("E_EXPORT: decoded owned direction did not retain actual quaternion keys and continuous interpolation".into());
            }
        }
        Ok((out,json!({"state":"independently-reopened-actual-directional-light-curves","portableChannels":rows.len(),
            "exactConventionalOrientationCurves":rotation_tracks.len(),"formedActualAppearanceOnlyClip":seed.is_some(),
            "maximumSpectralKeyError":error,"fullStepOrLinearSegmentBoundedByKeyError":true,"pixelEquivalence":false})))
    })();
    b.live_bytes=baseline;
    if let Ok((out,proof))=&result{
        b.reserve(u64::try_from(out.capacity())?.checked_add(crate::native_program::value_bytes(proof,b.max_bytes,0)?)
            .ok_or("E_LIMIT: retained conventional light animation")?)?;
    }
    result
}

#[cfg(test)]
mod future_roundtrip_fixtures{
    use super::*;
    #[test]
    fn independently_reopens_actual_spectral_light_keys_with_existing_clip_intact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<28);
        let first=json!({"numerator":0,"denominator":1});let last=json!({"numerator":1,"denominator":1});
        let source=json!({"directional":[{"direction":[0,0,-1],"radiance":[0.5,0.25,0.],
            "radianceTrack":{"schema":"asterion.native-directional-radiance-track/1","times":[first,last],
                "radiances":[[0.5,0.25,0.],[0.,1.,0.5]],"interpolation":"linear"},
            "orientationTrack":{"schema":"asterion.native-directional-orientation-track/1","times":[first,last],
                "orientations":[[1.,0.,0.,0.],[0.,0.,0.,1.]],"interpolation":"step"}}]});
        let timeline=json!({"times":[first,last],"duration":last});
        let doc=json!({"asset":{"version":"2.0"},"scene":0,"nodes":[{"translation":[0,0,0]}],"scenes":[{"nodes":[0]}],
            "buffers":[{"byteLength":32}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":8},{"buffer":0,"byteOffset":8,"byteLength":24}],
            "accessors":[{"bufferView":0,"componentType":5126,"type":"SCALAR","count":2,"min":[0],"max":[1]},
                         {"bufferView":1,"componentType":5126,"type":"VEC3","count":2}],
            "animations":[{"samplers":[{"input":0,"output":1,"interpolation":"LINEAR"}],
                "channels":[{"sampler":0,"target":{"node":0,"path":"translation"}}]}]});
        let bytes=[0f32,1.,0.,0.,0.,1.,0.,0.].into_iter().flat_map(f32::to_le_bytes).collect::<Vec<_>>();
        let core=material_glb::serialize(&doc,&bytes,&[],&mut b,&c).unwrap();
        let lit=direct_light_glb::extend(&source,&core,&mut b,&c).unwrap().0;
        let (timed,proof)=extend(&source,&timeline,&lit,&mut b,&c).unwrap();
        assert_eq!(proof["portableChannels"],2);
        assert_eq!(proof["exactConventionalOrientationCurves"],1);
        let mut actual=direct_light_glb::document(&timed,&mut b,&c).unwrap();
        let reopened=direct_light_glb::read_scene_lights(&actual,&timed,0,&c).unwrap().unwrap();
        assert_eq!(reopened["portableTimedRadiance"][0]["radiances"][1],json!([0.,1.,0.5]));
        assert_eq!(reopened["portableTimedRadiance"][1]["orientations"][1],json!([0.,0.,0.,1.]));
        assert_eq!(actual["animations"][0]["channels"][0],doc["animations"][0]["channels"][0]);
        actual["animations"][0]["channels"][1]["target"]["extensions"][POINTER]["pointer"]=json!(format!("{PREFIX}4/color"));
        assert!(direct_light_glb::read_scene_lights(&actual,&timed,0,&c).is_err());
    }
}
