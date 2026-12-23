//! Standard glTF projection of signed frozen K01 constant/affine diffuse.
//! Operates on a private wire copy; the canvas and owner remain native.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(crate) const REQUEST:&str="asterionFrozenCharacterWireDiffuse";
pub(crate) const OUTPUT:&str="asterionFrozenCharacterConventionalDiffuse";
const FORMAT:&str="asterion.K01-frozen-linear-diffuse-glb/1";

type Color=[f64;4];
const WHITE:Color=[1.;4];

fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: exact frozen K01 diffuse incidence".into())}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: frozen K01 material/geometry index")?)?)}
fn color(row:&Value)->Result<Color>{
    let a=array(row)?;
    if a.len()!=3{return Err("E_TYPE: native diffuse linear RGB rows".into());}
    let mut result=WHITE;
    for i in 0..3{
        let x=a[i].as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_SCOPE: passive finite native albedo")?;
        result[i]=f64::from(x as f32);
    }
    Ok(result)
}
fn chart(v:&Value)->Result<[Color;3]>{
    match v["schema"].as_str(){
        Some("asterion.native-lambertian-reflectance/1") if v.as_object().is_some_and(|v|v.len()==2)=>
            Ok([color(&v["linearRGB"])?;3]),
        Some("asterion.native-triangular-bernstein-diffuse/1") if v["degree"]==1&&v.as_object().is_some_and(|v|v.len()==3)=>{
            let controls=array(&v["controlsLinearRGB"])?;
            if controls.len()!=3{return Err("E_INTEGRITY: complete affine native triangle diffuse coefficients".into());}
            // Triangular Bernstein order is (0,0,1), (0,1,0), (1,0,0).
            Ok([color(&controls[2])?,color(&controls[1])?,color(&controls[0])?])
        }
        Some("asterion.native-triangular-bernstein-diffuse/1")=>
            Err("E_UNSUPPORTED: higher-order frozen K01 diffuse needs an independently bounded conventional projection; no exact GLB appearance declared".into()),
        _=>Err("E_TYPE: signed frozen K01 diffuse law".into()),
    }
}

pub(crate) fn project(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if asset["extras"][REQUEST]!="exact-constant-or-affine-native-triangle-diffuse"{return Ok(None);}
    let origin=&asset["nativeCharacterSource"];
    if origin["receiverTrainingRequired"]!=false||origin["measuredWholeBodyClaim"]!=false||
        origin["affectsPose"]!=false||!origin["rigCatalogDigest"].is_null()||
        asset["joints"]!=json!([])||asset["deformation"]!="final"||asset["space"]!="world"{
        return Err("E_SCOPE: exact conventional diffuse projection is restricted to the retained frozen K01 body".into());
    }
    let source_size=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let materials=array(&asset["materials"])?;
    let components=array(&asset["components"])?;
    let vertices=components.iter().try_fold(0u64,|held,part|->Result<u64>{
        let n=array(&part["vertices"])?.len() as u64;held.checked_add(n).ok_or_else(||"E_LIMIT: conventional diffuse wire vertices".into())
    })?;
    b.reserve(source_size.checked_add(vertices.checked_mul(448).ok_or("E_LIMIT: projected frozen color vectors")?)
        .and_then(|n|n.checked_add((materials.len() as u64).checked_mul(512)?)).and_then(|n|n.checked_add(8192))
        .ok_or("E_LIMIT: simultaneous native asset and derived conventional diffuse copy")?)?;
    let mut result=asset.clone();
    let mut used_materials=BTreeSet::new();
    let mut constant=0usize;let mut affine=0usize;
    // A material can belong to many disjoint original faces. Build exact
    // wire color constraints per vertex and never average a conflicting edge.
    for (part,output) in components.iter().zip(result["components"].as_array_mut().ok_or("E_TYPE: frozen K01 wire parts")?){
        let faces=array(&part["triangles"])?;
        let assignment=part["faceMaterials"].as_array();
        let count=array(&part["vertices"])?.len();
        if assignment.is_some_and(|rows|rows.len()!=faces.len()){
            return Err("E_BINDING: exact diffuse material on every original frozen face".into());
        }
        let mut colors=Vec::<Option<Color>>::new();colors.try_reserve_exact(count)?;colors.resize(count,None);
        let mut owned_faces=0usize;
        for (face,row) in faces.iter().enumerate(){
            b.charge(64,c)?;
            let material_index=index(assignment.map_or(&part["material"],|values|&values[face]))?;
            let material=materials.get(material_index).ok_or("E_BINDING: actual frozen component material")?;
            let law=&material["nativeDiffuseReflectance"];
            let triangle=array(row)?;
            if triangle.len()!=3{return Err("E_TYPE: exact oriented native triangle for GLB diffuse".into());}
            let values=if law.is_null(){[WHITE;3]}else{
                if material.get("gltf").is_some_and(|v|!v.is_null())||
                    ["baseTexture","texture_rgba","normalTexture","base_color","baseColor","alphaMode","metallic","ior",
                     "nativeRayTransmission","nativeMirrorReflectance","nativeRoughConductorReflectance","nativeVolumeAbsorption"]
                        .iter().any(|key|!material[*key].is_null()){
                    return Err("E_SCOPE: no proof for composing another ordinary material authority with the frozen native diffuse law".into());
                }
                let projected=chart(law)?;
                if law["schema"]=="asterion.native-lambertian-reflectance/1"{constant+=1;}else{affine+=1;}
                owned_faces+=1;used_materials.insert(material_index);projected
            };
            for i in 0..3{
                let id=index(&triangle[i])?;
                let slot=colors.get_mut(id).ok_or("E_BINDING: actual diffuse triangle vertex")?;
                if slot.is_some_and(|old|old!=values[i]){
                    return Err("E_EXPORT: native color discontinuity needs an explicit UV/material seam; no averaging is authorized".into());
                }
                *slot=Some(values[i]);
            }
        }
        if owned_faces>0{
            if !part["colors"].is_null()&&part["colors"].as_array().is_none_or(|v|!v.is_empty()){
                return Err("E_SCOPE: frozen K01 projection cannot overwrite an owned conventional color lane".into());
            }
            output["colors"]=json!({"0":colors.into_iter().map(|row|row.unwrap_or(WHITE)).collect::<Vec<_>>()});
        }
    }
    if used_materials.is_empty(){return Err("E_INCOMPLETE: frozen diffuse export requested without actual native color fields".into());}
    for id in used_materials{
        result["materials"][id]["base_color"]=json!(WHITE);
        result["materials"][id]["metallic"]=json!(0.);
    }
    result["extras"][OUTPUT]=json!({"schema":FORMAT,"constantFaces":constant,"affineFaces":affine,
        "conventionalRole":"standard GLTF linear COLOR_0 RGB plus white diffuse base",
        "maximumVertexChannelQuantizationError":f64::from(f32::EPSILON)*0.5,
        "geometryAndNativeOwnerUnchanged":true,"nativeLightingTransportEquivalence":false});
    Ok(Some(result))
}

#[cfg(test)]
mod future_conventional_diffuse{
    use super::*;
    #[test]
    fn exact_frozen_native_affine_coefficients_reopen_as_actual_glb_colors()->Result<()>{
        let mut mesh=json!({"space":"world","deformation":"final","joints":[],"nativeCharacterSource":{
            "receiverTrainingRequired":false,"measuredWholeBodyClaim":false,"affectsPose":false,"rigCatalogDigest":null},
            "materials":[{"nativeDiffuseReflectance":{"schema":"asterion.native-triangular-bernstein-diffuse/1","degree":1,
                "controlsLinearRGB":[[0.,0.,1.],[0.,1.,0.],[1.,0.,0.]]}}],
            "components":[{"id":"body","material":0,"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],
                "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]]}],
            "extras":{}});
        mesh["extras"][REQUEST]=json!("exact-constant-or-affine-native-triangle-diffuse");
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);
        let (bytes,_)=super::super::glb(&mesh,&mut b,&c)?;
        let decoded=gltf::Gltf::from_slice(&bytes)?;
        let mesh_primitive=decoded.meshes().next().unwrap().primitives().next().unwrap();
        let read=mesh_primitive.reader(|_|decoded.blob.as_deref());
        let actual=read.read_colors(0).unwrap().into_rgba_f32().collect::<Vec<_>>();
        assert_eq!(actual,vec![[1.,0.,0.,1.],[0.,1.,0.,1.],[0.,0.,1.,1.]]);
        assert_eq!(mesh_primitive.material().pbr_metallic_roughness().base_color_factor(),[1.;4]);
        assert!(mesh["components"][0]["colors"].is_null());
        assert!(mesh["materials"][0]["base_color"].is_null());
        mesh["materials"][0]["nativeDiffuseReflectance"]["degree"]=json!(2);
        mesh["materials"][0]["nativeDiffuseReflectance"]["controlsLinearRGB"]=json!(vec![[0.5;3];6]);
        assert!(super::super::glb(&mesh,&mut b,&c).err().unwrap().to_string().contains("higher-order frozen K01 diffuse"));
        Ok(())
    }
}
