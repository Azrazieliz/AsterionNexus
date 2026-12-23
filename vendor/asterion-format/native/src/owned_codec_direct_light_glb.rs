//! Preserve actual authored direct illumination in ordinary glTF lights.
//! An independent read of the final JSON checks active root incidence,
//! received quaternion directions and spectral radiance. Do not equate
//! this with ambient, tone-map, shadows, or pixel-level equivalence.
use super::{number,padded,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

const EXT:&str="KHR_lights_punctual";
fn row(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: conventional direct lighting array".into())}
fn tuple<const N:usize>(v:&Value)->Result<[f64;N]>{
    let values=row(v)?;
    if values.len()!=N{return Err("E_TYPE: exact conventional direct lighting tuple".into());}
    let mut result=[0.;N];
    for j in 0..N{result[j]=number(&values[j])?;}
    Ok(result)
}
fn normalize(d:[f64;3])->Result<[f64;3]>{
    let length=d[0].hypot(d[1]).hypot(d[2]);
    if !length.is_finite()||length<=1e-10{return Err("E_TYPE: actual nonzero direct light direction".into());}
    Ok(d.map(|v|v/length))
}
fn rotation(d:[f64;3])->[f64;4]{
    let [x,y,z]=d;
    let xy=x.hypot(y);
    let angle=libm::atan2(xy,z)*0.5;
    let sine=libm::sin(angle);
    if xy==0.{if z<0.{[1.,0.,0.,0.]}else{[0.,0.,0.,1.]}}
    else{[-y/xy*sine,x/xy*sine,0.,libm::cos(angle)]}
}
fn direction([x,y,z,w]:[f64;4])->Result<[f64;3]>{
    let mag=x.hypot(y).hypot(z).hypot(w);
    if !mag.is_finite()||(mag-1.).abs()>1e-5{return Err("E_EXPORT: actual conventional light node rotation is not unit".into());}
    let [x,y,z,w]=[x,y,z,w].map(|v|v/mag);
    normalize([2.*(x*z+w*y),2.*(y*z-w*x),1.-2.*(x*x+y*y)])
}
struct Light{direction:[f64;3],radiance:[f64;3]}
fn read_plan(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Light>>{
    let rows=row(&source["directional"])?;
    if rows.len()>64{return Err("E_LIMIT: actual owned direct light count".into());}
    b.reserve(u64::try_from(rows.len())?.checked_mul(192).ok_or("E_LIMIT: direct light program storage")?)?;
    let mut result=Vec::new();result.try_reserve_exact(rows.len())?;
    for entry in rows{
        b.charge(96,c)?;
        let direction=normalize(tuple::<3>(&entry["direction"])?.map(|v|f64::from(v as f32)))?;
        let radiance=tuple::<3>(&entry["radiance"])?.map(|v|f64::from(v as f32));
        if radiance.iter().any(|v|!v.is_finite()||*v<0.||*v>1e6){return Err("E_TYPE: physical bounded native directional radiance".into());}
        result.push(Light{direction,radiance});
    }
    Ok(result)
}
pub(super) fn section(bytes:&[u8])->Result<(&[u8],&[u8])>{
    if bytes.get(..4)!=Some(b"glTF".as_slice())||bytes.get(16..20)!=Some(b"JSON".as_slice()){
        return Err("E_EXPORT: original conventional GLB JSON section".into());
    }
    let size=usize::try_from(u32::from_le_bytes(bytes.get(12..16).ok_or("E_EXPORT: GLB JSON length")?.try_into()?))?;
    let end=20usize.checked_add(size).ok_or("E_LIMIT: actual GLB light section extent")?;
    Ok((bytes.get(20..end).ok_or("E_EXPORT: actual GLB JSON document is truncated")?,
        bytes.get(end..).ok_or("E_EXPORT: actual GLB binary section extent")?))
}
pub(super) fn document(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let (json,_)=section(bytes)?;
    let len=u64::try_from(json.len())?;
    b.reserve(len.checked_mul(96).ok_or("E_LIMIT: actual decoded light document storage")?)?;
    b.charge(len.checked_mul(2).ok_or("E_LIMIT: actual decoded GLB light parse work")?,c)?;
    Ok(serde_json::from_slice(json)?)
}
fn observe(source:&Value,base:&Value,encoded:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let plan=read_plan(source,b,c)?;
    let actual=document(encoded,b,c)?;
    b.reserve(crate::native_program::value_bytes(&actual,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    let mut observed=actual.clone();
    let nodes=row(&actual["nodes"])?;let original_nodes=row(&base["nodes"])?;
    let scene_index=usize::try_from(actual["scene"].as_u64().ok_or("E_EXPORT: directed light needs an active scene")?)?;
    let scene=row(&actual["scenes"])?.get(scene_index).ok_or("E_EXPORT: directed light active scene index")?;
    let roots=row(&scene["nodes"])?;let original_roots=row(&base["scenes"][scene_index]["nodes"])?;
    let lights=row(&actual["extensions"][EXT]["lights"])?;
    if nodes.len()!=original_nodes.len()+plan.len()||roots.len()!=original_roots.len()+plan.len()||lights.len()!=plan.len()||
        !actual["extensionsUsed"].as_array().is_some_and(|v|v.iter().filter(|x|*x==EXT).count()==1){
        return Err("E_EXPORT: complete original direct light incidence in the active GLB scene".into());
    }
    let mut angular=0f64;let mut radiance=0f64;
    for (i,p) in plan.iter().enumerate(){
        b.charge(192,c)?;
        let n=original_nodes.len()+i;let node=&nodes[n];let l=&lights[i];
        if roots[original_roots.len()+i].as_u64()!=Some(u64::try_from(n)?)||
            node["extensions"][EXT]["light"].as_u64()!=Some(u64::try_from(i)?)||
            node.as_object().is_none_or(|v|v.len()!=3)||l["type"]!="directional"||
            node["name"].as_str()!=Some(format!("Asterion authored directional light {}",i+1).as_str()){
            return Err("E_EXPORT: actual portable light was duplicated, displaced, or detached".into());
        }
        let d=direction(tuple(&node["rotation"])?)?;
        let err=(d[0]-p.direction[0]).hypot(d[1]-p.direction[1]).hypot(d[2]-p.direction[2]);
        if !err.is_finite()||err>1e-6{return Err("E_EXPORT: actual portable light changed direction".into());}
        angular=angular.max(err*2.+4.*f64::from(f32::EPSILON));
        let intensity=number(&l["intensity"])?;
        let color=tuple::<3>(&l["color"])?;
        if intensity<0.||color.iter().any(|x|!(0.0..=1.0).contains(x)){return Err("E_EXPORT: admissible conventional radiance components".into());}
        for (f,want) in color.into_iter().zip(p.radiance){
            let err=(f*intensity-want).abs();
            if err>1e-6+1e-6*want{return Err("E_EXPORT: actual portable light changed original spectral radiance".into());}
            radiance=radiance.max(err);
        }
    }
    observed["nodes"].as_array_mut().ok_or("E_EXPORT: received light nodes")?.truncate(original_nodes.len());
    observed["scenes"][scene_index]["nodes"].as_array_mut().ok_or("E_EXPORT: received active light roots")?.truncate(original_roots.len());
    observed["extensions"].as_object_mut().ok_or("E_EXPORT: received light extensions")?.remove(EXT);
    if base.get("extensions").is_none(){observed.as_object_mut().ok_or("E_EXPORT: GLB light document")?.remove("extensions");}
    observed["extensionsUsed"].as_array_mut().ok_or("E_EXPORT: received light extension use")?.retain(|v|v!=EXT);
    if base.get("extensionsUsed").is_none(){observed.as_object_mut().ok_or("E_EXPORT: GLB light document")?.remove("extensionsUsed");}
    if observed!=*base{return Err("E_EXPORT: direct lighting alternate rewrote original scene, materials or animation".into());}
    Ok(json!({"state":"independently-reopened-active-directional-light-field","activeOwnedLights":plan.len(),
        "maximumDirectionErrorRadians":angular,"maximumSpectralRadianceError":radiance,
        "viewerAmbientExposureAndToneMapEquivalence":false,"pixelEquivalence":false,
        "nativeHardShadowProfilePortable":false,"nativeHardShadowProfileWasAuthored":!source["directionalShadow"].is_null()}))
}
/// Native viewport playback for the same direct-only root-node subset.
/// It observes actual standard light nodes and never uses generated
/// exporter receipts or optional extras as the playback authority.
pub(crate) fn read_scene_lights(document:&Value,bytes:&[u8],index:usize,c:&AtomicBool)->Result<Option<Value>>{
    if document["extensions"][EXT].is_null(){return Ok(None);}
    let lights=row(&document["extensions"][EXT]["lights"])?;
    if lights.len()>64{return Err("E_LIMIT: actual GLB directional light catalog".into());}
    let scene=row(&document["scenes"])?.get(index).ok_or("E_EXPORT: native GLB light scene incidence")?;
    let roots=row(&scene["nodes"])?;
    let nodes=row(&document["nodes"])?;
    let mut found=std::collections::BTreeSet::new();let mut result=Vec::new();
    for root in roots{
        if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED: native direct light scene reopening".into());}
        let index=usize::try_from(root.as_u64().ok_or("E_TYPE: actual active GLB root index")?)?;
        let node=nodes.get(index).ok_or("E_BINDING: actual GLB light node index")?;
        if node["extensions"][EXT].is_null(){continue;}
        let light=usize::try_from(node["extensions"][EXT]["light"].as_u64().ok_or("E_TYPE: actual GLB light node binding")?)?;
        let props=lights.get(light).ok_or("E_BINDING: actual GLB directional light index")?;
        if props["type"]!="directional"||!node["children"].is_null()||!node["matrix"].is_null()||
            !node["scale"].is_null()||!node["mesh"].is_null()||!node["skin"].is_null()||
            !found.insert((index,light)){
            return Err("E_CAPABILITY: only independent directional root light nodes are supported by this native profile".into());
        }
        let intensity=if props["intensity"].is_null(){1.}else{number(&props["intensity"])?};
        let color=if props["color"].is_null(){[1.;3]}else{tuple::<3>(&props["color"])?};
        if !(0. ..=1e6).contains(&intensity)||color.into_iter().any(|v|!(0.0..=1.0).contains(&v)){
            return Err("E_TYPE: finite bounded GLB directional radiance".into());
        }
        let vector=if node["rotation"].is_null(){[0.,0.,1.]}else{direction(tuple(&node["rotation"])?)?};
        if result.len()==64{return Err("E_LIMIT: actual active GLB directional lights".into());}
        result.push(json!({"direction":vector,"radiance":color.map(|v|v*intensity),"portableLightSlot":light,"portableLightNode":index}));
    }
    let active_light_nodes=nodes.iter().filter(|v|!v["extensions"][EXT].is_null()).count();
    if active_light_nodes!=result.len(){return Err("E_CAPABILITY: directional light nodes are not all direct roots of the selected scene".into());}
    let channels=super::timed_light_glb::read_tracks(document,bytes,&result,c)?;
    Ok(Some(json!({"ambient":[0.,0.,0.],"hemisphere":[0.,0.,0.],"directional":result,"exposure":1.,"toneMap":"linear",
        "portableTimedRadiance":channels})))
}
pub(super) fn extend(source:&Value,base:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let plan=read_plan(source,b,c)?;
        if plan.is_empty(){
            b.reserve(u64::try_from(base.len())?)?;b.charge(u64::try_from(base.len())?,c)?;
            return Ok((base.to_vec(),json!({"state":"no-authored-direct-lights","pixelEquivalence":false})));
        }
        let original=document(base,b,c)?;
        if original["extensions"].get(EXT).is_some()||original["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|x|x==EXT)){
            return Err("E_BINDING: the conventional source already has a competing punctual light authority".into());
        }
        b.reserve(crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let mut next=original.clone();
        let size=row(&next["nodes"])?.len();
        let scene=usize::try_from(next["scene"].as_u64().ok_or("E_EXPORT: actual active scene needed to attach source illumination")?)?;
        let mut lights=Vec::new();
        for (i,p) in plan.iter().enumerate(){
            b.charge(192,c)?;b.reserve(4096)?;
            let maximum=p.radiance.into_iter().fold(0.,f64::max);
            let color=if maximum==0.{[0.;3]}else{p.radiance.map(|v|v/maximum)};
            lights.push(json!({"type":"directional","intensity":maximum,"color":color}));
            next["nodes"].as_array_mut().ok_or("E_EXPORT: actual light node catalog")?.push(json!({
                "name":format!("Asterion authored directional light {}",i+1),"rotation":rotation(p.direction),"extensions":{(EXT):{"light":i}}
            }));
            next["scenes"][scene]["nodes"].as_array_mut().ok_or("E_EXPORT: actual scene root light incidence")?.push(json!(size+i));
        }
        next["extensions"][EXT]=json!({"lights":lights});
        if next["extensionsUsed"].is_null(){next["extensionsUsed"]=json!([]);}
        next["extensionsUsed"].as_array_mut().ok_or("E_EXPORT: actual light extension declarations")?.push(json!(EXT));
        let (_,binary)=section(base)?;
        let (_,encoded)=crate::native_program::canonical_extent(&next,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(encoded.checked_mul(3).and_then(|v|v.checked_add(u64::try_from(binary.len()).ok()?)).ok_or("E_LIMIT: portable direct light and original animation buffer")?)?;
        let mut text=serde_json::to_vec(&next)?;padded(&mut text,b' ');
        let length=20usize.checked_add(text.len()).and_then(|v|v.checked_add(binary.len())).ok_or("E_LIMIT: actual lit GLB length")?;
        let mut out=Vec::new();out.try_reserve_exact(length)?;
        out.extend_from_slice(b"glTF");out.extend_from_slice(&2u32.to_le_bytes());out.extend_from_slice(&u32::try_from(length)?.to_le_bytes());
        out.extend_from_slice(&u32::try_from(text.len())?.to_le_bytes());out.extend_from_slice(b"JSON");out.extend(text);out.extend_from_slice(binary);
        if section(&out)?.1!=binary{return Err("E_EXPORT: direct lights rewrote actual conventional animation or texture bytes".into());}
        let proof=observe(source,&original,&out,b,c)?;
        Ok((out,proof))
    })();
    b.live_bytes=baseline;
    if let Ok((out,proof))=&result{
        b.reserve(u64::try_from(out.capacity())?.checked_add(crate::native_program::value_bytes(proof,b.max_bytes,0)?)
            .ok_or("E_LIMIT: retained portable lighting witness")?)?;
    }
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn bytes(mut document:Value)->Vec<u8>{
        document["asset"]=json!({"version":"2.0"});
        let mut text=serde_json::to_vec(&document).unwrap();padded(&mut text,b' ');
        let mut bytes=Vec::new();
        bytes.extend_from_slice(b"glTF");bytes.extend_from_slice(&2u32.to_le_bytes());
        bytes.extend_from_slice(&(u32::try_from(text.len()).unwrap()+20).to_le_bytes());
        bytes.extend_from_slice(&u32::try_from(text.len()).unwrap().to_le_bytes());
        bytes.extend_from_slice(b"JSON");bytes.extend(text);bytes
    }
    #[test]
    fn actual_conventional_direction_and_light_radiance_reopen_without_changing_original_root(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=json!({"directional":[{"direction":[0.2,0.3,-1.],"radiance":[2.,0.4,0.8]},
            {"direction":[0.,0.,-1.],"radiance":[0.,1.,0.5]}]});
        let original=json!({"asset":{"version":"2.0"},"scene":0,"nodes":[{"name":"original"}],"scenes":[{"nodes":[0]}]});
        let (encoded,observed)=extend(&source,&bytes(original.clone()),&mut b,&c).unwrap();
        assert_eq!(observed["activeOwnedLights"],2);
        assert_eq!(observed["pixelEquivalence"],false);
        let mut actual=document(&encoded,&mut b,&c).unwrap();
        let fallback=read_scene_lights(&actual,&encoded,0,&c).unwrap().unwrap();
        assert_eq!(fallback["directional"].as_array().unwrap().len(),2);
        assert_eq!(fallback["directional"][1]["direction"],json!([0.,0.,-1.]));
        actual["nodes"][1]["rotation"]=json!([0.,0.,0.,1.]);
        assert!(observe(&source,&original,&bytes(actual),&mut b,&c).is_err());
    }
}
