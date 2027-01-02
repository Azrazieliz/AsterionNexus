//! Bounded native playback of the KHR_animation_pointer material subset
//! emitted by the owned mechanical exporter. The unmodified input is
//! still the asset authority. The ordinary typed glTF parser receives
//! core channels only; the real pointer accessors never become extras
//! or ignored decorative metadata.
use super::*;
const EXT:&str="KHR_animation_pointer";
#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
enum Property{Base,Metallic,Roughness,Ior,SpecularStrength,SpecularColor,CoatWeight,CoatRoughness,Emission,AlphaCutoff,BaseUvOffset,NormalMapScale,OcclusionMapStrength,LensYfov,
    LightColor,LightIntensity,LightRange}
impl Property{
    fn parse(name:&str)->Result<Self>{match name{
        "pbrMetallicRoughness/baseColorFactor"=>Ok(Self::Base),
        "pbrMetallicRoughness/metallicFactor"=>Ok(Self::Metallic),
        "pbrMetallicRoughness/roughnessFactor"=>Ok(Self::Roughness),
        "extensions/KHR_materials_ior/ior"=>Ok(Self::Ior),
        "extensions/KHR_materials_specular/specularFactor"=>Ok(Self::SpecularStrength),
        "extensions/KHR_materials_specular/specularColorFactor"=>Ok(Self::SpecularColor),
        "extensions/KHR_materials_clearcoat/clearcoatFactor"=>Ok(Self::CoatWeight),
        "extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor"=>Ok(Self::CoatRoughness),
        "emissiveFactor"=>Ok(Self::Emission),
        "alphaCutoff"=>Ok(Self::AlphaCutoff),
        "normalTexture/scale"=>Ok(Self::NormalMapScale),
        "occlusionTexture/strength"=>Ok(Self::OcclusionMapStrength),
        "pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset"=>Ok(Self::BaseUvOffset),
        _=>Err("E_UNSUPPORTED: native GLB material pointer target".into()),
    }}
    fn field(self)->&'static str{match self{
        Self::Base=>"pbrMetallicRoughness/baseColorFactor",Self::Metallic=>"pbrMetallicRoughness/metallicFactor",
        Self::Roughness=>"pbrMetallicRoughness/roughnessFactor",Self::Ior=>"extensions/KHR_materials_ior/ior",Self::Emission=>"emissiveFactor",
        Self::SpecularStrength=>"extensions/KHR_materials_specular/specularFactor",
        Self::SpecularColor=>"extensions/KHR_materials_specular/specularColorFactor",
        Self::CoatWeight=>"extensions/KHR_materials_clearcoat/clearcoatFactor",
        Self::CoatRoughness=>"extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor",
        Self::AlphaCutoff=>"alphaCutoff",Self::NormalMapScale=>"normalTexture/scale",Self::OcclusionMapStrength=>"occlusionTexture/strength",
        Self::BaseUvOffset=>"pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset",
        Self::LensYfov=>"perspective/yfov",
        Self::LightColor=>"color",Self::LightIntensity=>"intensity",Self::LightRange=>"range",
    }}
    fn width(self)->usize{match self{Self::Base=>4,Self::Emission|Self::LightColor|Self::SpecularColor=>3,Self::BaseUvOffset=>2,_=>1}}
    fn is_specular(self)->bool{matches!(self,Self::SpecularStrength|Self::SpecularColor)}
    fn is_clearcoat(self)->bool{matches!(self,Self::CoatWeight|Self::CoatRoughness)}
    fn is_light(self)->bool{matches!(self,Self::LightColor|Self::LightIntensity|Self::LightRange)}
    fn is_material(self)->bool{self!=Self::LensYfov&&!self.is_light()}
    fn range(self)->[f64;2]{if matches!(self,Self::BaseUvOffset|Self::NormalMapScale){[-f64::from(f32::MAX),f64::from(f32::MAX)]}else if matches!(self,Self::AlphaCutoff|Self::SpecularColor){[0.,f64::from(f32::MAX)]}else if self==Self::Ior{[1.,f64::from(f32::MAX)]}else if self==Self::LensYfov{
        [f64::from(f32::from_bits(1)),f64::from(f32::from_bits(std::f32::consts::PI.to_bits()-1))]
    }else if self==Self::LightIntensity{[0.,f64::from(f32::MAX)]}
    else if self==Self::LightRange{[f64::from(f32::from_bits(1)),f64::from(f32::MAX)]}
    else{[0.,1.]}}
}
#[derive(Clone,Copy)]
enum Mode{Step,Linear,Cubic}
struct Pointer{slot:usize,property:Property,input:usize,output:usize,mode:Mode}
pub(super) struct Clip{
    pub name:String,pub core:Option<usize>,pub clock:Option<Value>,channels:Vec<Pointer>,
}
pub(super) struct Imported{pub core_json:Vec<u8>,pub clips:Vec<Clip>,pub has_production_lens:bool,pub has_direct_light_track:bool}
fn idx(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual GLB pointer accessor index")?)?)}
fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: actual GLB pointer array".into())}
pub(super) fn might_have_pointers(json:&[u8])->bool{
    json.windows(EXT.len()).any(|window|window==EXT.as_bytes())||json.windows(2).any(|p|p==b"\\u")
}
pub(super) fn prepare(raw_json:&[u8],c:&AtomicBool)->Result<Option<Imported>>{
    if !might_have_pointers(raw_json){return Ok(None);}
    check(c)?;
    let mut document:Value=serde_json::from_slice(raw_json)?;
    let declarations=|name:&str|document[name].as_array().is_some_and(|v|v.iter().any(|v|v==EXT));
    if !declarations("extensionsUsed"){
        if declarations("extensionsRequired"){return Err("E_TYPE: required material pointer extension was not declared used".into());}
        return Ok(None);
    }
    let mut enrolled_production_slots=BTreeSet::new();let mut signed_light_slots=BTreeSet::new();
    if let Some(nodes)=document["nodes"].as_array(){
        for n in nodes{
            check(c)?;
            if n["name"].as_str().is_some_and(|name|name.starts_with("Asterion authored directional light ")){
                if let Some(slot)=n.pointer("/extensions/KHR_lights_punctual/light").and_then(Value::as_u64){
                    signed_light_slots.insert(usize::try_from(slot)?);
                }
            }
            if n["name"]!=crate::owned_codec::view_camera_glb::DOLLY_ROOT{continue;}
            if let Some(child)=n["children"].as_array().filter(|v|v.len()==1).and_then(|v|v[0].as_u64()).and_then(|n|usize::try_from(n).ok()).and_then(|i|nodes.get(i)){
                if let Some(slot)=child["camera"].as_u64().filter(|_|child["name"]==crate::owned_codec::view_camera_glb::NAME){
                    enrolled_production_slots.insert(slot);
                }
            }
        }
    }
    let raw_clips=document["animations"].as_array_mut().filter(|v|!v.is_empty()&&v.len()<=1024)
        .ok_or("E_LIMIT: actual GLB material pointer clips")?;
    let mut clips=Vec::new();let mut core=Vec::new();
    clips.try_reserve_exact(raw_clips.len())?;core.try_reserve_exact(raw_clips.len())?;
    let mut used=false;let mut has_production_lens=false;let mut has_direct_light_track=false;
    for mut scene in std::mem::take(raw_clips){
        check(c)?;
        let name=scene["name"].as_str().unwrap_or("Animation").to_string();
        let clock=scene.pointer("/extras/nativeClock").map(|time|json!({"times":time,"duration":scene["extras"]["duration"],"encoding":"rational","units":"s","authority":"declared source reference; binary32 sampler times control playback"}));
        let raw_channels=scene["channels"].as_array_mut().filter(|v|!v.is_empty()&&v.len()<=65536)
            .ok_or("E_LIMIT: complete actual GLB material pointer channels")?;
        let original_channels=std::mem::take(raw_channels);
        let mut standard=Vec::new();let mut channels=Vec::new();let mut bindings=BTreeSet::new();
        standard.try_reserve_exact(original_channels.len())?;channels.try_reserve_exact(original_channels.len())?;
        let samplers=list(&scene["samplers"])?;
        for channel in original_channels{
            check(c)?;
            let target=&channel["target"];
            if target["path"]!="pointer"{
                if !target["extensions"][EXT].is_null(){return Err("E_TYPE: pointer animation on a mismatched GLB target kind".into());}
                standard.push(channel);continue;
            }
            if target.get("node").is_some()||target["extensions"].as_object().is_none_or(|m|m.len()!=1)
                ||target["extensions"][EXT].as_object().is_none_or(|m|m.len()!=1){
                return Err("E_TYPE: actual GLB material pointer cannot also animate a node or another extension".into());
            }
            let pointer=target["extensions"][EXT]["pointer"].as_str().ok_or("E_TYPE: actual GLB material JSON pointer")?;
            let camera_target=if let Some((slot,field))=pointer.strip_prefix("/cameras/").and_then(|v|v.split_once('/')){
                let index=slot.parse::<u64>()?;
                if index.to_string()!=slot||field!="perspective/yfov"{
                    return Err("E_CAPABILITY: actual conventional camera lens pointer needs standard perspective/yfov".into());
                }
                if enrolled_production_slots.contains(&index){
                    if has_production_lens{return Err("E_BINDING: more than one pointer owns the calibrated production lens".into());}
                    // Keep the independent signed production optical adapter.
                    has_production_lens=true;used=true;continue;
                }
                Some(usize::try_from(index)?)
            }else{None};
            let ordinary_light=if let Some((slot,field))=pointer.strip_prefix("/extensions/KHR_lights_punctual/lights/").and_then(|v|v.split_once('/')){
                let light=slot.parse::<usize>()?;
                if light.to_string()!=slot{return Err("E_TYPE: canonical original light pointer slot".into());}
                if signed_light_slots.contains(&light){
                    // The signed production adapter independently verifies
                    // its exact calibrated root and companion colour curves.
                    if crate::owned_codec::timed_light_glb::pointer_slot(pointer)?.is_none(){
                        return Err("E_SCOPE: actual calibrated light animation was not independently rebound".into());
                    }
                    has_direct_light_track=true;used=true;continue;
                }
                let property=match field{"color"=>Property::LightColor,"intensity"=>Property::LightIntensity,"range"=>Property::LightRange,
                    _=>return Err("E_CAPABILITY: ordinary original light pointer needs a supported colour, intensity or distance lane".into())};
                Some((light,property))
            }else{None};
            let (material,property)=if let Some((light,property))=ordinary_light{(light,property)}
                else if let Some(camera)=camera_target{(camera,Property::LensYfov)}else{
                let (slot,field)=pointer.strip_prefix("/materials/").and_then(|v|v.split_once('/')).ok_or("E_UNSUPPORTED: native GLB pointer is not an owned material or camera target")?;
                let material=slot.parse::<usize>()?;
                if material.to_string()!=slot{return Err("E_TYPE: canonical GLB material pointer index".into());}
                (material,Property::parse(field)?)
            };
            if !bindings.insert((material,property)){return Err("E_CONFLICT: more than one pointer controls the same actual material property".into());}
            let sample=samplers.get(idx(&channel["sampler"])?).ok_or("E_BINDING: actual pointer sampler is absent")?;
            let mode=match sample["interpolation"].as_str().unwrap_or("LINEAR"){
                "STEP"=>Mode::Step,"LINEAR"=>Mode::Linear,"CUBICSPLINE"=>Mode::Cubic,
                _=>return Err("E_UNSUPPORTED: actual material pointer interpolation".into()),
            };
            channels.push(Pointer{slot:material,property,input:idx(&sample["input"])?,output:idx(&sample["output"])?,mode});
            used=true;
        }
        let typed=if standard.is_empty(){None}else{
            let i=core.len();scene["channels"]=Value::Array(standard);core.push(scene);Some(i)
        };
        clips.push(Clip{name,core:typed,clock,channels});
    }
    if !used{return Err("E_TYPE: declared material pointer extension has no actual pointer channel".into());}
    if core.is_empty(){
        document.as_object_mut().ok_or("E_INTEGRITY: admitted core GLB document")?.remove("animations");
    }else{document["animations"]=Value::Array(core);}
    for key in ["extensionsUsed","extensionsRequired"]{
        // Mutable indexing inserts JSON null for an absent optional field.
        // Such a null is not a valid glTF extension registry. Preserve absence
        // and reject an explicitly malformed registry rather than normalizing it.
        if let Some(value)=document.get_mut(key){
            let registered=value.as_array_mut().ok_or("E_TYPE: actual GLB extension registry must be an array")?;
            registered.retain(|v|v!=EXT);
        }
    }
    Ok(Some(Imported{core_json:serde_json::to_vec(&document)?,clips,has_production_lens,has_direct_light_track}))
}

#[derive(Clone)]
struct Track{slot:usize,property:Property,mode:Mode,times:Vec<f64>,values:Vec<f32>,gain:f64}
#[derive(Clone)]
pub(super) struct Tracks{tracks:Vec<Track>,lights:Vec<(usize,usize)>}
fn array<'a>(doc:&gltf::Document,index:usize,width:usize,bin:&'a[u8])->Result<(usize,&'a[u8])>{
    let accessor=doc.accessors().nth(index).ok_or("E_BINDING: actual material pointer accessor is absent")?;
    let dimensions=match width{1=>gltf::accessor::Dimensions::Scalar,2=>gltf::accessor::Dimensions::Vec2,
        3=>gltf::accessor::Dimensions::Vec3,4=>gltf::accessor::Dimensions::Vec4,_=>return Err("E_SHAPE: actual GLB pointer sample rank".into())};
    let size=width.checked_mul(4).ok_or("E_LIMIT: actual material pointer element size")?;
    if accessor.dimensions()!=dimensions||accessor.data_type()!=gltf::accessor::DataType::F32
        ||accessor.normalized()||accessor.sparse().is_some()||accessor.count()==0{
        return Err("E_TYPE: exact GLB material pointer needs a nonempty native float accessor".into());
    }
    let view=accessor.view().ok_or("E_BINDING: actual material pointer buffer view is absent")?;
    if view.buffer().index()!=0||view.stride().is_some_and(|v|v!=size){return Err("E_UNSUPPORTED: actual material pointer requires contiguous embedded float samples".into());}
    let length=accessor.count().checked_mul(size).ok_or("E_LIMIT: actual material pointer sample extent")?;
    if accessor.offset()%4!=0||accessor.offset().checked_add(length).is_none_or(|n|n>view.length()){
        return Err("E_RANGE: actual material pointer accessor extends outside its declared storage".into());
    }
    let start=view.offset().checked_add(accessor.offset()).ok_or("E_LIMIT: exact GLB pointer buffer offset")?;
    if start%4!=0{return Err("E_TYPE: aligned actual GLB pointer float storage".into());}
    let end=start.checked_add(length).ok_or("E_LIMIT: actual material pointer storage extent")?;
    Ok((accessor.count(),bin.get(start..end).ok_or("E_INTEGRITY: actual GLB pointer samples are truncated")?))
}
fn float_values(values:&[u8])->impl Iterator<Item=f32>+'_{
    values.chunks_exact(4).map(|p|f32::from_le_bytes([p[0],p[1],p[2],p[3]]))
}
fn check_camera(doc:&gltf::Document,slot:usize)->Result<()>{
    let camera=doc.cameras().nth(slot).ok_or("E_BINDING: original animated camera is absent")?;
    if !matches!(camera.projection(),gltf::camera::Projection::Perspective(_)){
        return Err("E_BINDING: ordinary animated lens pointer does not target its actual perspective camera".into());
    }
    Ok(())
}
fn check_light(doc:&gltf::Document,slot:usize,property:Property)->Result<()>{
    if !doc.extensions_used().any(|name|name=="KHR_lights_punctual"){
        return Err("E_BINDING: animated original light must declare the standard punctual extension".into());
    }
    let light=doc.lights().and_then(|mut lights|lights.nth(slot)).ok_or("E_BINDING: original animated punctual light is absent")?;
    if property==Property::LightRange&&(matches!(light.kind(),gltf::khr_lights_punctual::Kind::Directional)||light.range().is_none()){
        return Err("E_BINDING: timed light range requires its actual finite positional source field".into());
    }
    Ok(())
}
fn admit(work:&Cell<u64>,limit:u64,c:&AtomicBool,steps:u64)->Result<()>{
    check(c)?;
    work.set(work.get().checked_add(steps).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native GLB pointer work")?);
    Ok(())
}
fn read_track(pointer:&Pointer,doc:&gltf::Document,blob:&[u8],strength:f64,remaining:usize,
    work:&Cell<u64>,work_limit:u64,c:&AtomicBool)->Result<(Track,usize)>{
    let (count,timing)=array(doc,pointer.input,1,blob)?;
    let width=pointer.property.width();let multiplicity=if matches!(pointer.mode,Mode::Cubic){3}else{1};
    let (value_count,raw)=array(doc,pointer.output,width,blob)?;
    if count.checked_mul(multiplicity)!=Some(value_count){return Err("E_SHAPE: actual material pointer samples disagree with their clock or tangents".into());}
    let extent=count.checked_mul(8).and_then(|v|v.checked_add(raw.len())).ok_or("E_LIMIT: actual material pointer sample storage")?;
    if extent>remaining{return Err("E_RESOURCE_EXHAUSTED: actual GLB material clocks and samples".into());}
    let mut times=Vec::new();times.try_reserve_exact(count)?;
    for v in float_values(timing){
        admit(work,work_limit,c,12)?;
        if !v.is_finite()||v<0.||times.last().is_some_and(|last|*last>=f64::from(v)){
            return Err("E_CLOCK: increasing nonnegative native material pointer times".into());
        }
        times.push(f64::from(v));
    }
    let mut values=Vec::new();values.try_reserve_exact(raw.len()/4)?;
    for v in float_values(raw){
        admit(work,work_limit,c,8)?;
        if !v.is_finite(){return Err("E_RANGE: finite actual material pointer key or tangent".into());}
        values.push(v);
    }
    let [lo,hi]=pointer.property.range();
    let at=|i:usize,slot:usize,k:usize|f64::from(values[(i*multiplicity+slot)*width+k]);
    for i in 0..count{for k in 0..width{
        admit(work,work_limit,c,48)?;
        let slot=if multiplicity==3{1}else{0};
        let value=at(i,slot,k);
        if value<lo||value>hi{return Err("E_RANGE: actual native material pointer key exceeds its property domain".into());}
        if multiplicity==3&&i+1<count{
            let dt=times[i+1]-times[i];
            let controls=[value+dt*at(i,2,k)/3.,at(i+1,1,k)-dt*at(i+1,0,k)/3.];
            if controls.iter().any(|v|!v.is_finite()||*v<lo||*v>hi){
                return Err("E_SCOPE: actual material cubic cannot bound itself within its portable property domain".into());
            }
        }
    }}
    Ok((Track{slot:pointer.slot,property:pointer.property,mode:pointer.mode,times,values,gain:strength},extent))
}

/// Decode the operative scalar lanes that an editable conventional
/// consumer cannot recover from stripped typed glTF channels alone.
pub(super) fn inspection(import:&Imported,doc:&gltf::Document,bin:&[u8],scene:usize,
    b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    let node_count=doc.nodes().len();
    let uses_lights=doc.extensions_used().any(|name|name=="KHR_lights_punctual");
    b.reserve(u64::try_from(node_count)?.checked_mul(192).ok_or("E_LIMIT: active material pointer readback incidence")?)?;
    let scene=doc.scenes().nth(scene).ok_or("E_BINDING: active conventional material evidence scene")?;
    let mut stack=Vec::new();stack.try_reserve_exact(node_count)?;stack.extend(scene.nodes());
    let mut seen=BTreeSet::new();let mut active=BTreeSet::new();let mut active_cameras=BTreeSet::new();let mut active_lights=BTreeSet::new();
    while let Some(node)=stack.pop(){
        b.charge(96,c)?;
        if !seen.insert(node.index())||seen.len()>node_count{return Err("E_BINDING: cyclic or multiply parented active material scene".into());}
        if let Some(mesh)=node.mesh(){for primitive in mesh.primitives(){
            b.charge(64,c)?;
            if let Some(material)=primitive.material().index(){active.insert(material);}
        }}
        if let Some(camera)=node.camera(){b.charge(48,c)?;active_cameras.insert(camera.index());}
        if uses_lights{if let Some(light)=node.light(){b.charge(48,c)?;active_lights.insert(light.index());}}
        for child in node.children(){
            b.charge(32,c)?;
            if stack.len()>=node_count{return Err("E_LIMIT: active conventional node incidence".into());}
            stack.push(child);
        }
    }
    let mut clips=Vec::new();clips.try_reserve_exact(import.clips.len())?;
    for (index,clip) in import.clips.iter().enumerate(){
        let clock_extent=clip.clock.as_ref().map(|value|crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0))
            .transpose()?.unwrap_or(0);
        b.reserve(clock_extent.checked_add(u64::try_from(clip.name.len())?).and_then(|n|n.checked_add(1024))
            .ok_or("E_LIMIT: retained ordinary appearance edit clip")?)?;
        let mut records=Vec::new();records.try_reserve_exact(clip.channels.len())?;
        let mut camera_records=Vec::new();let mut light_records=Vec::new();
        for pointer in &clip.channels{
            b.charge(128,c)?;
            let strength=if pointer.property==Property::LensYfov{
                check_camera(doc,pointer.slot)?;
                if !active_cameras.contains(&pointer.slot){continue;}
                1.
            }else if pointer.property.is_light(){
                check_light(doc,pointer.slot,pointer.property)?;
                if !active_lights.contains(&pointer.slot){continue;}
                1.
            }else{
            if !active.contains(&pointer.slot){return Err("E_BINDING: conventional material edit target outside active scene".into());}
            let material=doc.materials().nth(pointer.slot).ok_or("E_BINDING: actual edited conventional material catalog")?;
            let pbr=material.pbr_metallic_roughness();
            if pointer.property==Property::BaseUvOffset&&pbr.base_color_texture().is_none_or(|v|v.texture_transform().is_none())||
                pointer.property==Property::AlphaCutoff&&material.alpha_mode()!=gltf::material::AlphaMode::Mask||
                pointer.property==Property::NormalMapScale&&material.normal_texture().is_none()||
                pointer.property==Property::OcclusionMapStrength&&material.occlusion_texture().is_none()||
                pointer.property==Property::Ior&&(material.ior().is_none_or(|n|!n.is_finite()||n<1.)||
                    !doc.extensions_used().any(|name|name=="KHR_materials_ior"))||
                pointer.property.is_specular()&&(material.specular().is_none()||!doc.extensions_used().any(|name|name=="KHR_materials_specular"))||
                pointer.property.is_clearcoat()&&(material.unlit()||material.extension_value(CLEARCOAT).is_none()||
                    !doc.extensions_used().any(|name|name==CLEARCOAT))||
                material.unlit()&&matches!(pointer.property,Property::Metallic|Property::Roughness|Property::Ior|Property::SpecularStrength|Property::SpecularColor|Property::Emission|Property::NormalMapScale|Property::OcclusionMapStrength){
                return Err("E_BINDING: actual editable GLB pointer has no matching operative material lane".into());
            }
            if pointer.property==Property::Emission{f64::from(material.emissive_strength().unwrap_or(1.))}else{1.}
            };
            if !strength.is_finite()||strength<0.{return Err("E_RANGE: actual conventional edit emission gain".into());}
            let memory=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
            let work=Cell::new(0);
            let accepted=read_track(pointer,doc,bin,strength,memory,&work,b.max_work.saturating_sub(b.work),c);
            b.charge(work.get(),c)?;let (track,live)=accepted?;
            let rows=track.values.len()/track.property.width();
            let held=u64::try_from(track.values.len().checked_add(track.times.len()).and_then(|n|n.checked_add(rows.checked_mul(4)?))
                .ok_or("E_LIMIT: editable pointer dense output extent")?)?.checked_mul(96).and_then(|n|n.checked_add(2048))
                .ok_or("E_LIMIT: editable material sample JSON allocations")?;
            b.reserve(u64::try_from(live)?.checked_add(held).ok_or("E_LIMIT: concurrent editable pointer samples")?)?;
            let mode=match track.mode{Mode::Step=>"STEP",Mode::Linear=>"LINEAR",Mode::Cubic=>"CUBICSPLINE"};
            let values=track.values.chunks_exact(track.property.width()).map(|slice|json!(slice)).collect::<Vec<_>>();
            let domain=if track.property==Property::LensYfov{"cameras"}else if track.property.is_light(){"extensions/KHR_lights_punctual/lights"}else{"materials"};
            let mut output=json!({"path":format!("/{}/{}/{}",domain,track.slot,track.property.field()),
                "interpolation":mode,"times":track.times,"samples":values,"sampleWidth":track.property.width(),
                "emissiveGain":if track.property==Property::Emission{Some(track.gain)}else{None},
                "cubicTripletOrder":if mode=="CUBICSPLINE"{Some(["inTangent","value","outTangent"])}else{None}});
            if track.property==Property::LensYfov{output["camera"]=json!(track.slot);output["unit"]=json!("radians");camera_records.push(output);}
            else if track.property.is_light(){output["light"]=json!(track.slot);light_records.push(output);}
            else{output["material"]=json!(track.slot);records.push(output);}
            b.release(u64::try_from(live)?);
        }
        clips.push(json!({"index":index,"coreIndex":clip.core,"name":clip.name,"nativeClock":clip.clock,
            "materialTracks":records,"cameraTracks":camera_records,"punctualLightTracks":light_records}));
    }
    Ok(json!(clips))
}
fn sample_values<T:Copy+Into<f64>>(times:&[T],values:&[f32],property:Property,mode:Mode,gain:f64,time:f64,admit:&dyn Fn(u64)->Result<()>)->Result<[f32;4]>{
            admit(192+u64::from(usize::BITS-times.len().leading_zeros())*24)?;
            let i=times.partition_point(|t|(*t).into()<=time).saturating_sub(1);
            let j=(i+1).min(times.len()-1);let width=property.width();
            let cubic=matches!(mode,Mode::Cubic);let slots=if cubic{3}else{1};
            let dt=times[j].into()-times[i].into();
            let u=if dt>0.{((time-times[i].into())/dt).clamp(0.,1.)}else{0.};
            let sample=|i:usize,slot:usize,k:usize|f64::from(values[(i*slots+slot)*width+k]);
            let mut v=[0.;4];let [lo,hi]=property.range();
            for (k,result) in v[..width].iter_mut().enumerate(){
                let a=sample(i,if cubic{1}else{0},k);let z=sample(j,if cubic{1}else{0},k);
                let value=if u==0.||matches!(mode,Mode::Step){a}
                    else if u==1.{z}
                    else if cubic{
                        let p=1.-u;
                        a*p*p*p+3.*(a+dt*sample(i,2,k)/3.)*p*p*u
                            +3.*(z-dt*sample(j,0,k)/3.)*p*u*u+z*u*u*u
                    }else{a*(1.-u)+z*u};
                let f=value.clamp(lo,hi)*gain;
                if !f.is_finite()||f.abs()>f64::from(f32::MAX){return Err("E_RANGE: actual posed material pointer sample".into());}
                *result=f as f32;
            }
            Ok(v)
    }
/// Retimed ordinary scene qualification samples the same property-domain and
/// actual native render interpolation, including emissive gain.
pub(super) fn sample_retained_pointer(path:&str,times:&[f32],values:&[f32],width:usize,cubic:bool,linear:bool,gain:f64,time:f64)->Result<Vec<f32>>{
    let property=if path.starts_with("/materials/"){let (_,field)=path["/materials/".len()..].split_once('/').ok_or("E_BINDING: exact admitted material field")?;Property::parse(field)?}
        else if path.starts_with("/cameras/")&&path.ends_with("/perspective/yfov"){Property::LensYfov}
        else if path.starts_with("/extensions/KHR_lights_punctual/lights/"){match path.rsplit('/').next(){Some("color")=>Property::LightColor,Some("intensity")=>Property::LightIntensity,Some("range")=>Property::LightRange,_=>return Err("E_BINDING: exact admitted light field".into())}}
        else{return Err("E_BINDING: native original pointer field".into())};
    let mode=if cubic{Mode::Cubic}else if linear{Mode::Linear}else{Mode::Step};
    if width!=property.width()||times.is_empty()||times.len().checked_mul(width).and_then(|n|n.checked_mul(if cubic{3}else{1}))!=Some(values.len())||!gain.is_finite()||gain<0.{return Err("E_BINDING: complete native pointer sample".into())}
    Ok(sample_values(times,values,property,mode,gain,time,&|_|Ok(()))?[..width].to_vec())
}
impl Tracks{
    pub(super) fn load(clip:&Clip,doc:&gltf::Document,blob:&[u8],materials:&[Material],instances:&[Instance],remaining:usize,
        work:&Cell<u64>,work_limit:u64,c:&AtomicBool)->Result<(Option<Self>,f64,f64,usize)>{
        if clip.channels.is_empty(){return Ok((None,f64::INFINITY,0.,0));}
        let mut retained=clip.channels.len().checked_mul(192).ok_or("E_LIMIT: native portable material tracks")?;
        if retained>remaining{return Err("E_RESOURCE_EXHAUSTED: actual GLB material pointer track metadata".into());}
        let mut tracks=Vec::new();tracks.try_reserve_exact(clip.channels.len())?;
        let mut first=f64::INFINITY;let mut last=0f64;
        for pointer in &clip.channels{
            admit(work,work_limit,c,128)?;
            if !pointer.property.is_material(){
                if pointer.property==Property::LensYfov{check_camera(doc,pointer.slot)?;}else{check_light(doc,pointer.slot,pointer.property)?;}
                let (track,extent)=read_track(pointer,doc,blob,1.,remaining-retained,work,work_limit,c)?;
                retained=retained.checked_add(extent).ok_or("E_LIMIT: original timed camera lens chart extent")?;
                first=first.min(track.times[0]);last=last.max(track.times[track.times.len()-1]);tracks.push(track);continue;
            }
            let material=materials.get(pointer.slot).ok_or("E_BINDING: material pointer's renderer slot is absent")?;
            let original=doc.materials().nth(pointer.slot).ok_or("E_BINDING: actual authored GLB material index")?;
            admit(work,work_limit,c,u64::try_from(instances.len())?.checked_mul(8).ok_or("E_LIMIT: actual pointer instance lookup work")?)?;
            if !instances.iter().any(|entry|entry.material==pointer.slot){
                return Err("E_BINDING: GLB pointer targets material outside the selected actual scene".into());
            }
            if pointer.property==Property::BaseUvOffset&&(material.base_texture.is_none()
                ||original.pbr_metallic_roughness().base_color_texture().is_none_or(|v|v.texture_transform().is_none())){
                return Err("E_BINDING: material pointer has no actual portable UV transform".into());
            }
            if pointer.property==Property::AlphaCutoff&&material.mask.is_none(){
                return Err("E_BINDING: portable alpha cutoff animation requires the active MASK material path".into());
            }
            if pointer.property==Property::Ior&&(original.ior().is_none_or(|n|!n.is_finite()||n<1.)||
                !doc.extensions_used().any(|name|name=="KHR_materials_ior")){
                return Err("E_BINDING: active ordinary IOR curve needs its actual non-legacy conventional material extension".into());
            }
            if pointer.property.is_specular()&&(material.specular.is_none()||original.specular().is_none()||
                !doc.extensions_used().any(|name|name=="KHR_materials_specular")){
                return Err("E_BINDING: active conventional specular curve needs its operative material extension".into());
            }
            if pointer.property.is_clearcoat()&&(material.unlit||material.clearcoat.is_none()||
                original.extension_value(CLEARCOAT).is_none()||!doc.extensions_used().any(|name|name==CLEARCOAT)){
                return Err("E_BINDING: original timed coating needs its actual declared lit clearcoat lane".into());
            }
            if material.unlit&&matches!(pointer.property,Property::Metallic|Property::Roughness|Property::Ior|Property::SpecularStrength|Property::SpecularColor|Property::Emission|Property::NormalMapScale|Property::OcclusionMapStrength){
                return Err("E_BINDING: actual pointer requires its lit material property".into());
            }
            if pointer.property==Property::NormalMapScale&&(material.normal_texture.is_none()||original.normal_texture().is_none())
                ||pointer.property==Property::OcclusionMapStrength&&(material.occlusion_texture.is_none()||original.occlusion_texture().is_none()){
                return Err("E_BINDING: actual conventional animated factor must resolve to its real normal or occlusion texture".into());
            }
            let strength=if pointer.property==Property::Emission{f64::from(original.emissive_strength().unwrap_or(1.))}else{1.};
            if !strength.is_finite()||strength<0.{return Err("E_RANGE: actual animated emissive factor intensity".into());}
            let (track,extent)=read_track(pointer,doc,blob,strength,remaining-retained,work,work_limit,c)?;
            retained=retained.checked_add(extent).ok_or("E_LIMIT: retained portable material chart extent")?;
            first=first.min(track.times[0]);last=last.max(track.times[track.times.len()-1]);
            tracks.push(track);
        }
        let mut lights=Vec::new();lights.try_reserve_exact(tracks.iter().filter(|track|track.property.is_light()).count())?;
        for (i,track) in tracks.iter().enumerate(){admit(work,work_limit,c,32)?;if track.property.is_light(){lights.push((track.slot,i));}}
        admit(work,work_limit,c,u64::try_from(lights.len())?.checked_mul(u64::from(usize::BITS-lights.len().leading_zeros())*16)
            .ok_or("E_LIMIT: original bound punctual track index work")?)?;
        lights.sort_unstable();
        Ok((Some(Self{tracks,lights}),first,last,retained))
    }
    pub(super) fn len(&self)->usize{self.tracks.iter().filter(|track|track.property.is_material()).count()}
    pub(super) fn lens_count(&self)->usize{self.tracks.iter().filter(|track|track.property==Property::LensYfov).count()}
    pub(super) fn punctual_count(&self)->usize{self.lights.len()}
    pub(super) fn resident(&self,memory:&mut RetainedScene)->Result<()>{
        memory.vec(&self.tracks)?;memory.vec(&self.lights)?;
        for t in &self.tracks{memory.vec(&t.times)?;memory.vec(&t.values)?;}
        Ok(())
    }
    fn sample(track:&Track,time:f64,admit:&dyn Fn(u64)->Result<()>)->Result<[f32;4]>{
        sample_values(&track.times,&track.values,track.property,track.mode,track.gain,time,admit)
    }
    pub(super) fn lens(&self,slot:usize,time:f64,admit:&dyn Fn(u64)->Result<()>)->Result<Option<f32>>{
        for track in &self.tracks{
            admit(16)?;
            if track.property==Property::LensYfov&&track.slot==slot{return Ok(Some(Self::sample(track,time,admit)?[0]));}
        }
        Ok(None)
    }
    pub(super) fn punctual(&self,slot:usize,time:f64,admit:&dyn Fn(u64)->Result<()>)->Result<authored_lights::LightSample>{
        admit(u64::from(usize::BITS-self.lights.len().leading_zeros())*24+32)?;
        let first=self.lights.partition_point(|(light,_)|*light<slot);
        let end=self.lights.partition_point(|(light,_)|*light<=slot);
        let mut result=authored_lights::LightSample::default();
        for (_,i) in &self.lights[first..end]{
            let track=&self.tracks[*i];let sample=Self::sample(track,time,admit)?;
            match track.property{
                Property::LightColor=>result.color=Some([sample[0],sample[1],sample[2]]),
                Property::LightIntensity=>result.intensity=Some(sample[0]),Property::LightRange=>result.range=Some(sample[0]),
                _=>return Err("E_INTERNAL: original punctual light track index is not a calibrated light quantity".into()),
            }
        }Ok(result)
    }
    pub(super) fn apply(&self,time:f64,materials:&mut[Material],admit:&dyn Fn(u64)->Result<()>)->Result<()>{
        for track in &self.tracks{
            admit(16)?;
            if !track.property.is_material(){continue;}
            let material=materials.get_mut(track.slot).ok_or("E_BINDING: posed conventional animated material")?;
            let v=Self::sample(track,time,admit)?;
            match track.property{
                Property::Base=>material.base=v,
                Property::Metallic=>material.metallic=v[0],
                Property::Roughness=>material.roughness=v[0],
                Property::Ior=>{material.dielectric_ior=v[0];material.dielectric_f0=super::dielectric_fresnel(v[0])?;},
                Property::SpecularStrength=>material.specular.as_mut().ok_or("E_BINDING: portable specular weight lost its source material")?.strength=v[0],
                Property::SpecularColor=>material.specular.as_mut().ok_or("E_BINDING: portable specular color lost its source material")?.color=[v[0],v[1],v[2]],
                Property::CoatWeight=>material.clearcoat.as_mut().ok_or("E_BINDING: portable clearcoat weight lost its source layer")?.weight=v[0],
                Property::CoatRoughness=>material.clearcoat.as_mut().ok_or("E_BINDING: portable clearcoat roughness lost its source layer")?.roughness=v[0],
                Property::Emission=>material.emissive=[v[0],v[1],v[2]],
                Property::AlphaCutoff=>material.mask=Some(v[0]),
                Property::NormalMapScale=>material.normal_texture.as_mut().ok_or("E_BINDING: portable normal pointer lost its source map")?.1=v[0],
                Property::OcclusionMapStrength=>material.occlusion_texture.as_mut().ok_or("E_BINDING: portable occlusion pointer lost its source map")?.1=v[0],
                Property::BaseUvOffset=>{
                    let transform=&mut material.base_texture.as_mut().ok_or("E_BINDING: actual posed pointer texture transform")?.transform;
                    transform[0][2]=v[0];transform[1][2]=v[1];
                }
                _=>return Err("E_INTERNAL: original camera or light cannot mutate a material".into()),
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn asset(path:&str)->Vec<u8>{
        let vertices=[-1f32,-1.,0.,1.,-1.,0.,0.,1.,0.];
        let time=[0f32,1.];
        // Red->blue smoothstep and an independent linear alpha in the
        // actual standard cubic sampler.
        let rgba=[
            [0f32,0.,0.,0.],[1.,0.,0.,1.],[0.,0.,0.,-0.5],
            [0.,0.,0.,-0.5],[0.,0.,1.,0.5],[0.,0.,0.,0.],
        ];
        let bytes=vertices.into_iter().chain(time).chain(rgba.into_iter().flatten()).flat_map(f32::to_le_bytes).collect::<Vec<_>>();
        let mut json=serde_json::to_vec(&json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
            "nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0}]}],
            "materials":[{"alphaMode":"BLEND","extensions":{"KHR_materials_unlit":{}},"pbrMetallicRoughness":{"baseColorFactor":[1.,0.,0.,1.]}}],
            "extensionsUsed":[EXT,"KHR_materials_unlit"],"extensionsRequired":[EXT],
            "buffers":[{"byteLength":bytes.len()}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},
                {"buffer":0,"byteOffset":36,"byteLength":8},{"buffer":0,"byteOffset":44,"byteLength":96}],
            "accessors":[{"bufferView":0,"count":3,"componentType":5126,"type":"VEC3","min":[-1.,-1.,0.],"max":[1.,1.,0.]},
                {"bufferView":1,"count":2,"componentType":5126,"type":"SCALAR","min":[0.],"max":[1.]},
                {"bufferView":2,"count":6,"componentType":5126,"type":"VEC4"}],
            "animations":[{"name":"Cubic material only","samplers":[{"input":1,"output":2,"interpolation":"CUBICSPLINE"}],
                "channels":[{"sampler":0,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":path}}}}]}]})).unwrap();
        while json.len()%4!=0{json.push(b' ');}
        let mut output=b"glTF".to_vec();
        for n in [2,(28+json.len()+bytes.len())as u32,json.len()as u32,0x4e4f534a]{output.extend_from_slice(&n.to_le_bytes());}
        output.extend(json);
        for n in [bytes.len()as u32,0x004e4942]{output.extend_from_slice(&n.to_le_bytes());}
        output.extend(bytes);
        output
    }
    #[test]
    fn actual_embedded_pointer_sampler_drives_the_native_material_and_viewport()->Result<()>{
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let data=asset("/materials/0/pbrMetallicRoughness/baseColorFactor");
        let source=NativeAsset::load(&data,&json!({}),json!({}),&budget,&c)?;
        assert_eq!(source.describe()["animation"]["clips"][0]["conventionalMaterialPointer"],true);
        assert_eq!(source.describe()["animation"]["clips"][0]["materialChannels"],1);
        assert_eq!(source.describe()["nativeMaterialPointerPlayback"]["supported"],true);
        let mut view=NativeView::default();view.animation=Some(0);view.loop_animation=false;
        let unset=dynamic::evaluate(&source.asset,&view,&budget,&c,&Cell::new(0))?;
        assert_eq!(unset.materials[0].base,[1.,0.,0.,1.]);
        let before=source.render(64,64,&view,&budget,&c)?;
        view.time=0.5;
        let posed=dynamic::evaluate(&source.asset,&view,&budget,&c,&Cell::new(0))?;
        assert_eq!(posed.materials[0].base,[0.5,0.,0.5,0.75]);
        let middle=source.render(64,64,&view,&budget,&c)?;
        assert_ne!(before.rgba(),middle.rgba());
        assert_eq!(source.asset.materials[0].base,[1.,0.,0.,1.]);
        view.time=1.;
        let final_frame=dynamic::evaluate(&source.asset,&view,&budget,&c,&Cell::new(0))?;
        assert_eq!(final_frame.materials[0].base,[0.,0.,1.,0.5]);
        let invalid=asset("/materials/0/pbrMetallicRoughness/baseColorFactor/3");
        assert!(NativeAsset::load(&invalid,&json!({}),json!({}),&budget,&c).is_err());
        Ok(())
    }
    #[test]
    fn exact_original_animate_gloss_changes_lit_pixels_and_leaves_bind_values_immutable()->Result<()>{
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let seed=asset("/materials/0/pbrMetallicRoughness/baseColorFactor");
        let binary=gltf::binary::Glb::from_slice(&seed)?;
        let mut doc:Value=serde_json::from_slice(&binary.json)?;
        let mut bytes=binary.bin.as_deref().ok_or("fixture original BIN")?[..44].to_vec();
        bytes.extend([0f32,1.].into_iter().flat_map(f32::to_le_bytes));
        doc["materials"][0]=json!({"doubleSided":true,"extensions":{"KHR_materials_specular":{
            "specularFactor":0,"specularColorFactor":[1,0,0]}},"pbrMetallicRoughness":{
            "baseColorFactor":[0,0,0,1],"metallicFactor":0,"roughnessFactor":0.6}});
        doc["extensionsUsed"]=json!([EXT,"KHR_materials_specular"]);
        doc["buffers"][0]["byteLength"]=json!(bytes.len());
        doc["bufferViews"][2]["byteLength"]=json!(8);
        doc["accessors"][2]["count"]=json!(2);
        doc["accessors"][2]["type"]=json!("SCALAR");
        doc["animations"][0]["samplers"][0]["interpolation"]=json!("LINEAR");
        doc["animations"][0]["channels"][0]["target"]["extensions"][EXT]["pointer"]=
            json!("/materials/0/extensions/KHR_materials_specular/specularFactor");
        let mut json=serde_json::to_vec(&doc)?;while json.len()%4!=0{json.push(b' ');}
        let mut actual=b"glTF".to_vec();
        for n in [2,(28+json.len()+bytes.len())as u32,json.len()as u32,0x4e4f534a]{actual.extend_from_slice(&n.to_le_bytes());}
        actual.extend(json);
        for n in [bytes.len()as u32,0x004e4942]{actual.extend_from_slice(&n.to_le_bytes());}
        actual.extend(bytes);
        let original=NativeAsset::load(&actual,&Value::Null,json!({}),&budget,&c)?;
        let mut view=NativeView::default();view.animation=Some(0);view.loop_animation=false;
        let before=original.render(64,64,&view,&budget,&c)?;
        view.time=0.5;
        let posed=dynamic::evaluate(&original.asset,&view,&budget,&c,&Cell::new(0))?;
        assert_eq!(posed.materials[0].specular.as_ref().ok_or("actual posed original material")?.strength,0.5);
        let after=original.render(64,64,&view,&budget,&c)?;
        assert!(before.rgba().chunks_exact(4).zip(after.rgba().chunks_exact(4)).any(|(a,b)|b[0]>a[0]));
        assert_eq!(before.face_ids(),after.face_ids());
        assert_eq!(original.asset.materials[0].specular.as_ref().ok_or("actual original material")?.strength,0.);
        Ok(())
    }
}
