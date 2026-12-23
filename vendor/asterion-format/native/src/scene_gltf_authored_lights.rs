//! Live standard glTF directional, point and spot sources. Catalogued from
//! the active original scene and posed by the same world transforms as its
//! indexed surfaces. The separate signed directional exporter proof is not
//! inferred from these ordinary authoring records.
use super::{M4,V3,NativeLighting};
use crate::{component::check,Result};
use gltf::khr_lights_punctual::{Kind,Light};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(super) fn validate_light_references(document:&Value,admit:&dyn Fn(u64)->Result<()>)->Result<()>{
    // gltf 1.4.1's typed Node::light/Light::kind assume that these
    // extension references and the Spot object are already well formed.
    // Validate the exact raw original before touching those accessors.
    let extension=document.pointer("/extensions/KHR_lights_punctual");
    let lights=match extension{
        Some(table)=>table["lights"].as_array().ok_or("E_SHAPE: actual original punctual light catalogue")?.as_slice(),
        None=>&[],
    };
    for light in lights{
        admit(128)?;
        let kind=light["type"].as_str().ok_or("E_TYPE: original punctual light kind")?;
        if !matches!(kind,"point"|"spot"|"directional")||kind=="spot"&&!light["spot"].is_object(){
            return Err("E_TYPE: actual original spotlight needs its ordinary cone document".into());
        }
    }
    for node in document["nodes"].as_array().into_iter().flatten(){
        admit(96)?;
        if let Some(connection)=node.pointer("/extensions/KHR_lights_punctual"){
            let index=connection["light"].as_u64().and_then(|v|usize::try_from(v).ok());
            if index.is_none_or(|index|index>=lights.len()){
                return Err("E_BINDING: original punctual node names a nonexistent light".into());
            }
        }
    }
    Ok(())
}

pub(super) fn signed_directional(document:&Value,scene:usize)->bool{
    let Some(nodes)=document["nodes"].as_array()else{return false;};
    let Some(roots)=document["scenes"][scene]["nodes"].as_array()else{return false;};
    roots.iter().filter_map(|root|root.as_u64().and_then(|id|usize::try_from(id).ok()).and_then(|i|nodes.get(i))).any(|node|
        node["extensions"]["KHR_lights_punctual"]["light"].is_u64()&&
            node["name"].as_str().is_some_and(|name|name.starts_with("Asterion authored directional light ")))
}
fn scalar(value:&Value)->Result<f64>{value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite original punctual light coefficient".into())}
fn vector(row:&Value)->Result<[f64;3]>{
    let a=row.as_array().filter(|a|a.len()==3).ok_or("E_TYPE: original light spectrum or vector")?;
    Ok([scalar(&a[0])?,scalar(&a[1])?,scalar(&a[2])?])
}
pub(super) fn catalogue(node:&gltf::Node<'_>,light:Light<'_>,world:M4)->Result<Value>{
    let (kind,cone)=match light.kind(){
        Kind::Directional=>("directional",None),Kind::Point=>("point",None),
        Kind::Spot{inner_cone_angle,outer_cone_angle}=>("spot",Some([inner_cone_angle,outer_cone_angle])),
    };
    let intensity=light.intensity();let color=light.color();let range=light.range();
    if !intensity.is_finite()||intensity<0.||color.iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v))||
        range.is_some_and(|r|!r.is_finite()||r<=0.||kind=="directional")||
        cone.is_some_and(|[inner,outer]|!inner.is_finite()||!outer.is_finite()||inner<0.||outer<=inner||outer>std::f32::consts::FRAC_PI_2){
        return Err("E_RANGE: nonnegative bounded physical coefficients and exact original positional cone/range".into());
    }
    Ok(json!({"node":node.index(),"light":light.index(),"name":node.name().or_else(||light.name()),
        "kind":kind,"color":color,"intensity":intensity,"range":range,"coneRadians":cone,"restWorld":world}))
}
pub(super) fn inspect(scene:gltf::Scene<'_>,node_count:usize,b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(u64::try_from(node_count)?.checked_mul(256).ok_or("E_LIMIT: original active light hierarchy")?)?;
    let mut pending=Vec::new();pending.try_reserve_exact(node_count)?;
    pending.extend(scene.nodes().map(|node|(node,super::IDENTITY,0usize)));
    let mut seen=BTreeSet::new();let mut result=Vec::new();
    while let Some((node,parent,depth))=pending.pop(){
        b.charge(256,c)?;
        if !seen.insert(node.index())||depth>=node_count{return Err("E_BINDING: actual punctual scene node cycle or repeated root".into());}
        let world=super::matmul(parent,node.transform().matrix());
        if world.iter().flatten().any(|v|!v.is_finite()){return Err("E_RANGE: finite actual original light ancestor world matrix".into());}
        if let Some(light)=node.light(){
            b.reserve(4096+u64::try_from(node.name().or_else(||light.name()).map_or(0,str::len))?)?;
            result.push(catalogue(&node,light,world)?);
        }
        for child in node.children(){
            b.charge(32,c)?;
            if pending.len()>=node_count{return Err("E_LIMIT: actual punctual active scene children".into());}
            pending.push((child,world,depth+1));
        }
    }
    result.sort_by_key(|row|row["node"].as_u64().unwrap_or(u64::MAX));
    Ok(Value::Array(result))
}
#[derive(Clone,Debug)]
pub(super) struct Positional{position:[f64;3],rgb:[f64;3],range:Option<f64>,cone:Option<([f64;3],f64,f64)>}
impl Positional{
    pub(super) fn value(&self)->Value{
        json!({"position":self.position,"candela":self.rgb,"range":self.range,
            "spot":self.cone.map(|(direction,inner,outer)|json!({"direction":direction,"cosInner":inner,"cosOuter":outer}))})
    }
    pub(super) fn from_value(row:&Value)->Result<Self>{
        let position=vector(&row["position"])?;let rgb=vector(&row["candela"])?;
        let range=row.get("range").filter(|v|!v.is_null()).map(scalar).transpose()?;
        let cone=row.get("spot").filter(|v|!v.is_null()).map(|spot|->Result<_>{
            let axis=vector(&spot["direction"])?;let inner=scalar(&spot["cosInner"])?;let outer=scalar(&spot["cosOuter"])?;
            if !(0.0..=1.0).contains(&inner)||!(0.0..inner).contains(&outer)||
                (axis.iter().map(|v|v*v).sum::<f64>()-1.).abs()>4e-6{
                return Err("E_RANGE: finite unit direction and ordered actual spot angle".into());
            }
            Ok((axis,inner,outer))
        }).transpose()?;
        if rgb.into_iter().any(|n|n<0.||n>f64::from(f32::MAX))||range.is_some_and(|v|v<=0.)||
            position.iter().any(|n|n.abs()>f64::from(f32::MAX)){
            return Err("E_RANGE: bounded actual positional light quantity".into());
        }
        Ok(Self{position,rgb,range,cone})
    }
    pub(super) fn incident(&self,world:V3)->Result<Option<(V3,[f64;3],f64)>>{
        if self.rgb==[0.;3]{return Ok(None);}
        let ray:[f64;3]=std::array::from_fn(|k|self.position[k]-f64::from(world[k]));
        let distance=ray[0].hypot(ray[1]).hypot(ray[2]);
        if !distance.is_finite()||distance==0.{return Err("E_NUMERIC: punctual source and surface share an undefined direction".into());}
        if self.range.is_some_and(|range|distance>=range){return Ok(None);}
        let direction=ray.map(|v|v/distance);
        let cone=self.cone.map_or(1.,|(axis,inner,outer)|{
            let cosine=axis.into_iter().zip(direction).map(|(a,b)|-a*b).sum::<f64>();
            ((cosine-outer)/(inner-outer)).clamp(0.,1.).powi(2)
        });
        if cone==0.{return Ok(None);}
        let attenuation=self.range.map_or(1.,|range|1.-(distance/range).powi(4))*cone/(distance*distance);
        let rgb=self.rgb.map(|v|v*attenuation);
        if rgb.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite actual positional irradiance".into());}
        Ok(Some((direction.map(|v|v as f32),rgb,distance)))
    }
}
#[derive(Clone,Copy,Default)]
pub(super) struct LightSample{pub color:Option<[f32;3]>,pub intensity:Option<f32>,pub range:Option<f32>}
pub(super) struct PosedLight{pub node:usize,pub slot:usize,pub world:M4,pub sample:LightSample}
pub(super) fn lighting(rows:&[Value],posed:&[PosedLight],c:&AtomicBool)->Result<NativeLighting>{
    let mut lighting=NativeLighting::dark();
    lighting.directional.try_reserve_exact(rows.len())?;
    lighting.positional.try_reserve_exact(rows.len())?;
    for row in rows{
        check(c)?;
        let id=usize::try_from(row["node"].as_u64().ok_or("E_BINDING: active authored light node")?)?;
        let (world,observed)=if posed.is_empty(){(serde_json::from_value::<M4>(row["restWorld"].clone())?,LightSample::default())}
            else{let location=posed.binary_search_by_key(&id,|pose|pose.node).ok()
                .ok_or("E_BINDING: original active light is absent from evaluated world hierarchy")?;
                (posed[location].world,posed[location].sample)};
        let spectrum=if let Some(color)=observed.color{color.map(f64::from)}else{vector(&row["color"])?};
        let intensity=if let Some(intensity)=observed.intensity{f64::from(intensity)}else{scalar(&row["intensity"])?};
        let rgb=spectrum.map(|n|n*intensity);
        let illumination=row["kind"].as_str().ok_or("E_TYPE: actual original light kind")?;
        let axis=if illumination=="point"{None}else{Some(super::authored_camera::axes(world)?[2])};
        if illumination=="directional"{
            let incoming=axis.ok_or("E_BINDING: actual original directional light basis")?.map(|v|-v);
            lighting.directional.push((incoming,rgb.map(|v|v as f32)));
        }else{
            let position:[f64;3]=std::array::from_fn(|i|f64::from(world[3][i]));
            let range=if let Some(range)=observed.range{Some(f64::from(range))}else{row.get("range").filter(|v|!v.is_null()).map(scalar).transpose()?};
            let cone=if illumination=="spot"{
                let angle=row["coneRadians"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: exact authored spot cone")?;
                Some((axis.ok_or("E_BINDING: actual original spot basis")?.map(f64::from),scalar(&angle[0])?.cos(),scalar(&angle[1])?.cos().max(0.)))
            }else{None};
            lighting.positional.push(Positional{position,rgb,range,cone});
        }
    }
    Ok(lighting)
}


#[cfg(test)]
mod tests{
    use super::*;
    use crate::scene_asset::{NativeAsset,NativeView,RenderBudget};

    fn original(animated_light:bool)->Vec<u8>{
        let mut bin=Vec::new();
        for value in [-3f32,-3.,0.,3.,-3.,0.,0.,3.,0.,0.,1.,0.,0.,1.,0.,0.,2.]{
            bin.extend_from_slice(&value.to_le_bytes());
        }
        let mut doc=json!({"asset":{"version":"2.0"},"scene":0,
            "extensionsUsed":["KHR_lights_punctual"],"extensionsRequired":["KHR_lights_punctual"],
            "extensions":{"KHR_lights_punctual":{"lights":[
                {"type":"point","intensity":0.25,"range":3,"color":[1,0,0]},
                {"type":"spot","intensity":0.25,"range":2,"color":[0,0,1],"spot":{"innerConeAngle":0.125,"outerConeAngle":0.25}},
                {"type":"directional","intensity":10,"color":[0,1,0]},
            ]}},
            "scenes":[{"nodes":[0,1,2,4]},{"nodes":[0,1,5]}],
            "nodes":[{"mesh":0},{"camera":0,"translation":[0,0,3]},{"name":"Moving light mount","children":[3],"translation":[0,0,1]},
                {"name":"Nested point","extensions":{"KHR_lights_punctual":{"light":0}}},
                {"name":"Narrow blue spot","translation":[0.75,0,1],"extensions":{"KHR_lights_punctual":{"light":1}}},
                {"name":"Different-scene directional","extensions":{"KHR_lights_punctual":{"light":2}}}],
            "cameras":[{"type":"perspective","perspective":{"yfov":1,"znear":0.1,"zfar":10}}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0}]}],
            "materials":[{"doubleSided":true,"pbrMetallicRoughness":{"metallicFactor":0,"roughnessFactor":0.75}}],
            "animations":[{"samplers":[{"input":1,"output":2,"interpolation":"LINEAR"}],
                "channels":[{"sampler":0,"target":{"node":2,"path":"translation"}}]}],
            "buffers":[{"byteLength":68}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36,"target":34962},
                {"buffer":0,"byteOffset":36,"byteLength":8},{"buffer":0,"byteOffset":44,"byteLength":24}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-3,-3,0],"max":[3,3,0]},
                {"bufferView":1,"componentType":5126,"count":2,"type":"SCALAR","min":[0],"max":[1]},
                {"bufferView":2,"componentType":5126,"count":2,"type":"VEC3"}]});
        if animated_light{
            doc["extensionsUsed"].as_array_mut().unwrap().push(json!("KHR_animation_pointer"));
            let channels=[("intensity","SCALAR",vec![0.25f32,0.5]),
                ("color","VEC3",vec![1f32,0.,0.,0.,1.,0.]),("range","SCALAR",vec![3f32,1.5])];
            for (i,(property,rank,values)) in channels.into_iter().enumerate(){
                let offset=bin.len();let bytes=values.len()*4;
                for value in values{bin.extend_from_slice(&value.to_le_bytes());}
                doc["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":bytes}));
                doc["accessors"].as_array_mut().unwrap().push(json!({"bufferView":3+i,"componentType":5126,"count":2,"type":rank}));
                doc["animations"][0]["samplers"].as_array_mut().unwrap().push(json!({"input":1,"output":3+i,"interpolation":"LINEAR"}));
                doc["animations"][0]["channels"].as_array_mut().unwrap().push(json!({"sampler":1+i,
                    "target":{"path":"pointer","extensions":{"KHR_animation_pointer":{
                        "pointer":format!("/extensions/KHR_lights_punctual/lights/0/{property}")}}}}));
            }
            doc["buffers"][0]["byteLength"]=json!(bin.len());
        }
        let mut document=serde_json::to_vec(&doc).unwrap();
        while document.len()%4!=0{document.push(b' ');}
        let mut out=b"glTF".to_vec();
        for value in [2,(28+document.len()+bin.len())as u32,document.len()as u32,0x4e4f534a]{
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend(document);
        for value in [bin.len()as u32,0x004e4942]{out.extend_from_slice(&value.to_le_bytes());}
        out.extend(bin);out
    }

    #[test]
    fn normal_original_nested_point_and_spot_change_actual_pixel_irradiance_and_preserve_scene_scope(){
        let c=AtomicBool::new(false);let raw=original(false);let b=RenderBudget::default();
        let source=NativeAsset::load(&raw,&Value::Null,json!({}),&b,&c).unwrap();
        assert_eq!(source.describe()["authoredPunctualNodes"].as_array().unwrap().len(),2);
        let draw=|time|source.render(9,9,&NativeView::from_value(&json!({
            "authoredCameraNode":1,"animation":0,"time":time,"loopAnimation":false,"background":[0,0,0,0]})).unwrap(),&b,&c).unwrap();
        let first=draw(0.);let last=draw(1.);
        assert_eq!(first.view()["lighting"]["positional"][0]["position"][2].as_f64(),Some(1.));
        assert_eq!(last.view()["lighting"]["positional"][0]["position"][2].as_f64(),Some(2.));
        assert_eq!(first.view()["lightingAuthority"],"original-glb-punctual");
        let center=(4*9+4)*4;let right=(4*9+6)*4;
        assert!(u16::from(first.rgba()[center])>u16::from(last.rgba()[center])+15);
        assert_eq!(first.rgba()[center+1],0,"inactive green directional light cannot contribute");
        assert_eq!(first.rgba()[center+2],0,"center pixel is outside the authored narrow blue cone");
        assert!(first.rgba()[right+2]>20,"original spot actually illuminates the pixel inside its cone");
        let core=gltf::binary::Glb::from_slice(&raw).unwrap();
        let mut numerical=crate::owned_inference::Budget::new(1<<20,1<<24);
        let (_,_,observation)=crate::scene_asset::reopen_editable_glb_document(&raw,&core.json,core.bin.as_deref().unwrap(),
            Some(&json!(0)),&mut numerical,&c).unwrap();
        assert_eq!(observation["originalPunctualLights"][0]["node"],3);
        assert_eq!(observation["originalPunctualLights"][1]["kind"],"spot");
    }
    #[test]
    fn malformed_spot_and_missing_light_incidence_do_not_reach_typed_semantics(){
        let missing=json!({"nodes":[{"extensions":{"KHR_lights_punctual":{"light":4}}}]});
        assert!(validate_light_references(&missing,&|_|Ok(())).unwrap_err().to_string().contains("nonexistent light"));
        let malformed=json!({"extensions":{"KHR_lights_punctual":{"lights":[{"type":"spot"}]}}});
        assert!(validate_light_references(&malformed,&|_|Ok(())).unwrap_err().to_string().contains("cone document"));
    }
    #[test]
    fn ordinary_timed_colour_intensity_and_range_drive_real_raster_and_independent_reopen(){
        let raw=original(true);let stop=AtomicBool::new(false);let budget=RenderBudget::default();
        let source=NativeAsset::load(&raw,&Value::Null,json!({}),&budget,&stop).unwrap();
        assert_eq!(source.describe()["animation"]["clips"][0]["conventionalPunctualLightChannels"],3);
        let draw=|time|source.render(9,9,&NativeView::from_value(&json!({"authoredCameraNode":1,"animation":0,"time":time,"loopAnimation":false})).unwrap(),
            &budget,&stop).unwrap();
        let middle=draw(0.5);let selected=middle.view();
        assert_eq!(selected["lighting"]["positional"][0]["candela"],json!([0.1875,0.1875,0.0]));
        assert_eq!(selected["lighting"]["positional"][0]["range"].as_f64(),Some(2.25));
        let center=(4*9+4)*4;
        assert!(middle.rgba()[center]>20);
        assert_eq!(middle.rgba()[center],middle.rgba()[center+1]);
        assert_eq!(draw(1.).rgba()[center+1],0,"accelerated green point has reached the actual authored distance cutoff");
        let core=gltf::binary::Glb::from_slice(&raw).unwrap();
        let mut b=crate::owned_inference::Budget::new(1<<23,1<<25);
        let (_,_,reopened)=crate::scene_asset::reopen_editable_glb_document(&raw,&core.json,core.bin.as_deref().unwrap(),
            Some(&json!(0)),&mut b,&stop).unwrap();
        let light=&reopened["materialPointerClips"][0]["punctualLightTracks"];
        assert_eq!(light.as_array().unwrap().len(),3);
        assert_eq!(light[2]["samples"],json!([[3.0],[1.5]]));
    }
}
