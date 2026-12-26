//! Real embedded original material texture atlas observations for E03.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeSet,BTreeMap};
use std::sync::atomic::AtomicBool;
#[path="owned_spatial_texture_chart_tiles.rs"] mod chart;
fn size(v:&Value,k:&str)->Result<usize>{Ok(usize::try_from(v[k].as_u64().ok_or("E_TYPE: signed geometry texture extent")?)?)}
fn idx(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: original model index")?)?)}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_SHAPE: actual decoded geometry row".into())}
fn number(v:&Value)->Result<f32>{Ok(v.as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_NUMERIC: original GLB base color factor")? as f32)}
fn tensor(shape:&[usize],v:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":v})}

pub(super) const MAPS:[&str;5]=["baseColorTexture","normalTexture","metallicRoughnessTexture","occlusionTexture","emissiveTexture"];
fn map_info(m:&Value,role:usize)->&Value{match role{0|2=>&m["pbrMetallicRoughness"][MAPS[role]],_=>&m[MAPS[role]]}}
fn portable_map(info:&Value,role:usize)->bool{
    info["index"].as_u64().is_some()&&info["texCoord"].as_u64().unwrap_or(0)==0&&info["extensions"].is_null()&&
        (role!=1||info["scale"].as_f64().unwrap_or(1.)==1.)&&(role!=3||info["strength"].as_f64().unwrap_or(1.)==1.)
}
/// Exact independently present map roles for the native surface decoder.
pub(crate) fn material_map_flags(decoded:&Value,mat:&Value)->[u8;6]{
    let mut flags=[0u8;6];
    for role in 1..5{let info=map_info(mat,role);if !portable_map(info,role){continue;}
        let tex=&decoded["document"]["textures"][info["index"].as_u64().unwrap() as usize];
        if let Some(i)=tex["source"].as_u64(){let image=&decoded["images"][i as usize];
            if image["state"]=="materialized"&&matches!(image["mime"].as_str(),Some("image/png"|"image/jpeg"|"image/webp")){flags[role-1]=1;}}
    }flags
}

pub(crate) fn prepare(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let visit=selection["window"].as_u64().ok_or("E_TYPE: actual original texture visit")?;
        let w=size(policy,"width")?;let h=size(policy,"height")?;let brief=size(policy,"briefCapacity")?;
        let maximum=size(policy,"maximumOriginalBytes")?;let pixels=size(policy,"maximumOriginalPixels")?;
        if w==0||h==0||brief<2||maximum==0||pixels==0{return Err("E_LIMIT: actual texture graph extent".into());}
        let doc=&decoded["document"];let nodes=rows(&decoded["nodes"])?;
        let scene=doc["scene"].as_u64().unwrap_or(0) as usize;
        let mut stack=rows(&doc["scenes"][scene]["nodes"])?.iter().map(idx).collect::<Result<Vec<_>>>()?;
        let mut active=BTreeSet::new();let mut mesh_roster=BTreeSet::new();
        while let Some(node)=stack.pop(){
            b.charge(8,c)?;
            if !active.insert(node){continue;}
            let n=nodes.get(node).ok_or("E_INTEGRITY: active original GLB node")?;
            if !n["mesh"].is_null(){mesh_roster.insert(idx(&n["mesh"])?);}
            for child in rows(&n["children"])?{stack.push(idx(child)?);}
        }
        let mut materials=BTreeSet::new();
        for part in rows(&decoded["parts"])?{b.charge(8,c)?;
            if mesh_roster.contains(&idx(&part["mesh"])?)&&!part["material"].is_null(){materials.insert(idx(&part["material"])?);}
        }
        let pbr=selection["materialMapCurriculum"]=="glTF-PBR-map-role/3";
        if selection.get("materialMapCurriculum").is_some()&&!pbr{return Err("E_TYPE: signed PBR map curriculum".into());}
        let mut eligible=BTreeMap::new();
        for mat in materials{
            for role in 0..if pbr{5}else{1}{
                let m=&doc["materials"][mat];let info=map_info(m,role);
                if pbr&&!portable_map(info,role){continue;}
                if let Some(texture)=info["index"].as_u64(){
                    let texture=&doc["textures"][usize::try_from(texture)?];
                    if let Some(index)=texture["source"].as_u64(){
                        let image=&decoded["images"][usize::try_from(index)?];
                        if image["state"]=="materialized"&&matches!(image["mime"].as_str(),Some("image/png"|"image/jpeg"|"image/webp")){
                            eligible.insert((mat,role),usize::try_from(index)?);
                        }
                    }
                }
            }
        }
        if eligible.is_empty(){return Err(if pbr{"E_EVIDENCE: original active model has no supported embedded base-color texture or eligible PBR map; retain it for geometry-only roles"}else{"E_EVIDENCE: original active model has no supported embedded base-color texture; retain it for geometry-only roles"}.into());}
        let count=eligible.len() as u64;let ((mat,role),image)=eligible.iter().nth((visit%count)as usize).ok_or("E_INTERNAL: original texture selection")?;
        let original=&decoded["images"][*image];
        let encoded=&original["bytes"];let raw=rows(encoded.get("nativeBytes").unwrap_or(encoded))?;
        if raw.is_empty()||raw.len()>maximum{return Err("E_LIMIT: actual original embedded texture bytes".into());}
        b.reserve(raw.len()as u64)?;let mut bytes=Vec::with_capacity(raw.len());
        for (i,v) in raw.iter().enumerate(){if i%4096==0{b.charge(1,c)?;}bytes.push(u8::try_from(v.as_u64().ok_or("E_TYPE: original texture octet")?)?);}
        let (codec,format)=match original["mime"].as_str(){Some("image/png")=>("png",image::ImageFormat::Png),
            Some("image/jpeg")=>("jpeg",image::ImageFormat::Jpeg),Some("image/webp")=>("webp",image::ImageFormat::WebP),
            _=>return Err("E_TYPE: actual embedded texture codec".into())};
        let extent=image::ImageReader::with_format(std::io::Cursor::new(&bytes),format).into_dimensions()?;
        if extent.0==0||extent.1==0||(extent.0 as u64)*(extent.1 as u64)>pixels as u64{return Err("E_LIMIT: actual original texture raster".into());}
        let ow=u32::try_from(w)?;let oh=u32::try_from(h)?;
        let cols=extent.0.div_ceil(ow);let rows_=extent.1.div_ceil(oh);
        let tiles=(cols as u64).checked_mul(rows_ as u64).ok_or("E_LIMIT: texture tile extent")?;
        let phase=(visit/count)%(tiles+1);
        let chart_priority=policy["chartPriority"]=="active-uv-first/1";
        if policy.get("chartPriority").is_some()&&!chart_priority{return Err("E_TYPE: signed active material chart priority".into());}
        let chart_order=if chart_priority&&phase>0{if pbr{chart::select_map(decoded,&mesh_roster,*mat,map_info(&doc["materials"][*mat],*role),[extent.0,extent.1],[ow,oh],usize::try_from(phase-1)?,b,c)?}else{chart::select(decoded,&mesh_roster,*mat,[extent.0,extent.1],[ow,oh],usize::try_from(phase-1)?,b,c)?}}else{None};
        let selected=if phase==0{None}else{let tile=chart_order.map(|v|v.0 as u64).unwrap_or(phase-1);
            let x=u32::try_from(tile%(cols as u64))?*ow;let y=u32::try_from(tile/(cols as u64))?*oh;
            Some([x,y,ow.min(extent.0-x),oh.min(extent.1-y)])};
        b.reserve((w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(4*64)).ok_or("E_LIMIT: actual texture target tensor")?)?;
        let (raster,reopened,window,digest,icc,color)=if pbr&&matches!(*role,1|2|3){
            // glTF normal, metallic-roughness and occlusion maps are linear data,
            // not display colours: preserve ordinary component codes.
            let mut source=crate::owned_video::SliceSource(&bytes);
            let (r,e,w,d)=match codec{
                "png"=>crate::owned_video::decode_png_projection(&mut source,pixels,selected,[ow,oh],None,b,c)?,
                "jpeg"=>crate::owned_video::decode_jpeg_projection(&mut source,pixels,selected,[ow,oh],None,b,c)?,
                "webp"=>crate::owned_video::decode_webp_projection(&mut source,pixels,selected,[ow,oh],None,b,c)?,
                _=>return Err("E_TYPE: actual original data texture codec".into())};
            (r,e,w,d,None,None)
        }else{crate::owned_video::image_color::condition_slice(&bytes,codec,pixels,selected,[ow,oh],b,c)?};
        if digest!=original["sha256"].as_str().ok_or("E_INTEGRITY: original texture digest")?||reopened!=extent{
            return Err("E_INTEGRITY: embedded texture projection source differs".into());
        }
        let mut values=Vec::with_capacity(w*h*4);
        for channel in 0..4{for (i,pixel) in raster.pixels().enumerate(){if i%4096==0{b.charge(1,c)?;}values.push(pixel[channel]as f32/127.5-1.);}}
        let material=&doc["materials"][*mat];let p=&material["pbrMetallicRoughness"];
        let mut factor=if p["baseColorFactor"].is_null(){vec![1.;4]}else{rows(&p["baseColorFactor"])?.iter().map(number).collect::<Result<Vec<_>>>()?};
        if factor.len()!=4{return Err("E_SHAPE: actual texture material RGBA factor".into());}
        factor.push(if p["metallicFactor"].is_null(){1.}else{number(&p["metallicFactor"])?});
        factor.push(if p["roughnessFactor"].is_null(){1.}else{number(&p["roughnessFactor"])?});
        factor.resize(12,0.);
        if pbr&&*role>0{factor[5+*role]=1.;}
        let mut literal=vec![0i64;brief];literal[0]=1;let mut at=1;
        for ch in material["name"].as_str().unwrap_or("").chars(){let mut utf=[0;4];let bytes=ch.encode_utf8(&mut utf).as_bytes();
            if at+bytes.len()>=brief{break;}for byte in bytes{literal[at]=8+*byte as i64;at+=1;}}
        literal[at]=2;
        let mut result=json!({"fields":{"media":tensor(&[1,4,h,w],values),"material":tensor(&[1,1,12],factor),
            "brief_tokens":{"shape":[1,brief],"dtype":"int64","values":literal}},
            "source":{"schema":"asterion.e03-original-embedded-texture/1","originalSha256":decoded["sourceSha256"],
                "textureSha256":digest,"material":mat,"image":image,"originalExtent":[extent.0,extent.1],"window":window,
                "textureCount":count,"visit":visit,"sourceIccSha256":icc,"sourcePngColorDigest":color,"nativeControlsUnobserved":true,
                "detailWindow":phase!=0,"sourceUnmodified":true,"claimsCanonicalTruth":false,"independentEvaluation":false}});
        if pbr{result["source"]["materialMapRole"]=json!(MAPS[*role]);result["source"]["linearDataCodes"]=json!(matches!(*role,1|2|3));result["source"]["nativeControlsUnobserved"]=json!(false);}
        if chart_priority{result["source"]["actualChartPriority"]=chart_order.map(|(tile,chart_tiles,possibly_used)|json!({"tile":tile,"conservativeSampledChartTiles":chart_tiles,"possiblyUsed":possibly_used,"completeAtlasTiles":tiles})).unwrap_or(Value::Null);}
        Ok(result)
    }).and_then(|out|{let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(out)})
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_pbr_maps_teach_distinct_exact_linear_data_targets()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let texture=|rgba:[u8;4]|json!({"shape":[1,1,4],"values":rgba});
        let model=json!({"components":[{"id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":0}],"joints":[],
            "materials":[{"id":"paint","base_color":[1.,1.,1.,1.],"metallic":0.7,"roughness":0.8,"emissive":[1.,1.,1.],
                "texture_rgba":texture([200,10,20,255]),"normalTexture":texture([128,128,255,255]),
                "metallicRoughnessTexture":texture([0,47,193,255]),"occlusionTexture":texture([79,0,0,255]),"emissiveTexture":texture([23,91,170,255])}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let original=crate::owned_codec::encode(&program,&json!({"media":model}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":original["bytes"]}),&mut b,&c)?;
        assert_eq!(material_map_flags(&decoded,&decoded["document"]["materials"][0]),[1,1,1,1,0,0]);
        let policy=json!({"width":1,"height":1,"briefCapacity":16,"maximumOriginalBytes":1<<20,"maximumOriginalPixels":1024});
        for (role,rgba) in [[200,10,20,255],[128,128,255,255],[0,47,193,255],[79,0,0,255],[23,91,170,255]].into_iter().enumerate(){
            let observed=prepare(&decoded,&json!({"window":role,"materialMapCurriculum":"glTF-PBR-map-role/3"}),&policy,&mut b,&c)?;
            assert_eq!(observed["source"]["materialMapRole"],MAPS[role]);
            let mut expected=[0.;6];if role>0{expected[role-1]=1.;}
            assert_eq!(observed["fields"]["material"]["values"].as_array().unwrap()[6..].iter().map(|n|n.as_f64().unwrap()).collect::<Vec<_>>(),expected);
            let actual=&observed["fields"]["media"]["values"];
            for k in 0..4{assert!((actual[k].as_f64().unwrap()-(f64::from(rgba[k])/127.5-1.)).abs()<2e-7);}
        }
        Ok(())
    }
    #[test]
    fn actual_embedded_texture_of_reopened_glb_supplies_geometry_texture_targets()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let model=json!({"components":[{"id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":0}],"joints":[],
            "materials":[{"id":"paint","name":"Original material","base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":0.8,
                "texture_rgba":{"shape":[2,2,4],"values":[255,0,0,255,0,255,0,255,0,0,255,255,255,255,255,255]}}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":model}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        assert_eq!(decoded["images"].as_array().unwrap().len(),1,"actual native texture must be embedded by the real GLB codec");
        assert_eq!(decoded["document"]["materials"][0]["pbrMetallicRoughness"]["baseColorTexture"]["index"],0);
        let texture_sha=decoded["images"][0]["sha256"].clone();
        let observed=prepare(&decoded,&json!({"window":0}),&json!({"width":2,"height":2,"briefCapacity":16,"maximumOriginalBytes":1<<20,"maximumOriginalPixels":1024}),&mut b,&c)?;
        assert_eq!(observed["source"]["originalSha256"],encoded["sha256"]);
        assert_eq!(observed["source"]["textureSha256"],texture_sha);assert_eq!(observed["fields"]["media"]["shape"],json!([1,4,2,2]));
        assert_eq!(observed["source"]["independentEvaluation"],false);Ok(())
    }
}
