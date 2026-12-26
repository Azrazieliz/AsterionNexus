//! Optional actual authored Theme radiometric construction, used as an
//! independent source-conditioning hypothesis. It never infers geometry,
//! refractive index, materials, spectra or camera from an ordinary image.
use crate::{Result,owned_inference::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;
pub(super) const SOURCE:&str="asterion.theme-radiometric-scene/1";
pub(super) const VIEW:&str="asterion.artwork-physical-reference/1";
pub(super) const RECEIPT:&str="asterion.artwork-authored-radiometric-observation/1";
fn sha(raw:&[u8])->String{format!("{:x}",Sha256::digest(raw))}
fn hex(raw:&[u8])->String{raw.iter().map(|v|format!("{v:02x}")).collect()}
fn is_sha(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: authored Artwork radiometry".into())}
fn positive(v:&Value)->Result<f64>{finite(v).and_then(|v|if v>0.{Ok(v)}else{Err("E_RANGE: positive authored optical/display extent".into())})}
fn integer(v:&Value)->Result<usize>{v.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v>0).ok_or_else(||"E_SHAPE: actual physical observation extent".into())}
fn authority(construction:&Value)->Result<&Value>{
    let p=&construction["themePhysicalAuthority"];let a=&construction["themeAuthority"];
    if p["profile"]!="K03"||a["profile"]!="K03"||p["namespace"].as_str().is_none_or(str::is_empty)||p["version"].as_str().is_none_or(str::is_empty)||
        ["namespace","revision","sha256","manifestChunk","version","constructionDigest"].iter().any(|k|p[*k]!=a[*k])||
        ["revision","sha256","manifestChunk","constructionDigest","physicalSourceSha256"].iter().any(|k|!is_sha(&p[*k])){
        return Err("E_EVIDENCE: exact selected Theme physical scene authority".into());}
    Ok(p)
}
fn source(construction:&Value,wire:&str)->Result<Value>{
    let auth=authority(construction)?;if auth["physicalSourceSha256"]!=sha(wire.as_bytes()){return Err("E_INTEGRITY: exact authored physical construction changed".into());}
    let physical:Value=serde_json::from_str(wire)?;
    if physical["schema"]!=SOURCE||physical["scene"]["lengthUnit"]!="m"||physical["scene"]["spectralUnit"]!="per-nm"||
        physical["transport"]["schema"]!="asterion.transport/1"||physical["transport"]["numericPolicy"]!="strict-reference-v1"||
        physical["display"]["encoding"]!="sRGB"||!matches!(physical["display"]["toneMapping"].as_str(),Some("linear"|"reinhard")){
        return Err("E_EVIDENCE: actual authored scene, spectral transport and display law required".into());}
    Ok(physical)
}
fn camera_fit(sensor_w:f64,sensor_h:f64,w:usize,h:usize)->Result<[usize;4]>{
    let ratio=sensor_w/sensor_h;if !ratio.is_finite()||ratio<=0.||w==0||h==0{return Err("E_SHAPE: authored physical camera aspect".into());}
    let fw=if w as f64/h as f64>ratio{(h as f64*ratio).floor().clamp(1.,w as f64)as usize}else{w};
    let fh=if (w as f64/h as f64)<ratio{(w as f64/ratio).floor().clamp(1.,h as f64)as usize}else{h};
    Ok([(w-fw)/2,(h-fh)/2,fw,fh])
}
fn display(sample:f64,exposure:f64,tone:&str)->Result<u8>{
    let light=(sample*exposure).max(0.);if !light.is_finite(){return Err("E_NUMERIC: authored physical exposure overflow".into());}
    let v=if tone=="reinhard"{light/(1.+light)}else{light}.clamp(0.,1.);
    let s=if v<=0.0031308{12.92*v}else{1.055*libm::pow(v,1./2.4)-0.055};
    Ok((s*255.).round().clamp(0.,255.)as u8)
}
/// The renderer consumes exactly the independently authored scene and
/// spectral sensor policy. Only operational role names and the whole-view
/// conditioning resolution are resolved; no physical material is supplied
/// by this bridge. All original sampling and bounce policy remains exact.
pub(super) fn render(construction:&Value,wire:&str,cw:usize,ch:usize,w:usize,h:usize,revision:&str,head:&str,seed:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // The complete authored source and the actual transport input clone
    // coexist. Account for their bounded JSON structure before parsing.
    b.reserve((wire.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual physical reference source representation")?)?;
    let physical=source(construction,wire)?;
    let auth=authority(construction)?;
    if seed.len()!=32||[cw,ch,w,h].contains(&0){return Err("E_SHAPE: actual physical observation frame".into());}
    let mut program=physical["transport"].clone();
    let max_w=integer(&program["maximumExtent"][0])?;let max_h=integer(&program["maximumExtent"][1])?;
    // Use the ordinary global-conditioning overview resolution (not a final
    // output resolution), further reduced only by the actual authored grant.
    let scale=0.25f64.min(max_w as f64/w as f64).min(max_h as f64/h as f64);
    let u=(w as f64*scale).floor().max(1.)as usize;let v=(h as f64*scale).floor().max(1.)as usize;
    let fitted=super::global_reference::fit(cw,ch,u,v)?;
    let f=camera_fit(positive(&physical["camera"]["sensorWidth"])?,positive(&physical["camera"]["sensorHeight"])?,fitted[2],fitted[3])?;
    let (rw,rh)=(f[2],f[3]);let n=rw.checked_mul(rh).ok_or("E_LIMIT: physical reference raster length")?;
    let extent=u.checked_mul(v).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: exact physical source projection memory")?;
    b.reserve(extent as u64)?;
    let p=program.as_object_mut().ok_or("E_TYPE: actual authored transport policy")?;
    // Execute a complete independent observation; a private continuation
    // cannot be used as evidence in a new source-conditioning candidate.
    for field in ["checkpointInput","maximumSamplesPerStage","rasterWindowInput"]{p.remove(field);}
    program["sceneInput"]=json!("scene");program["cameraInput"]=json!("camera");program["extentInput"]=json!("extent");
    let inputs=json!({"scene":physical["scene"],"camera":physical["camera"],"extent":[rw,rh],"seed":seed});
    let observation=crate::owned_transport::execute(&program,&inputs,b,c)?;
    if observation["transport"]["samplingComplete"]!=true||observation["radiance"]["shape"]!=json!([1,3,rh,rw]){
        return Err("E_INCOMPLETE: actual complete authored physical source observation".into());}
    let counts=observation["sampleCounts"]["values"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: actual physical sample records")?;
    let mut minimum=u64::MAX;let mut maximum=0u64;for x in counts{let x=x.as_u64().filter(|v|*v>=2).ok_or("E_INCOMPLETE: actual physical reference sample support")?;minimum=minimum.min(x);maximum=maximum.max(x);}
    let values=observation["radiance"]["values"].as_array().filter(|v|n.checked_mul(3)==Some(v.len())).ok_or("E_SHAPE: actual spectral source pixels")?;
    let exposure=positive(&physical["display"]["exposure"])?;let tone=physical["display"]["toneMapping"].as_str().ok_or("E_TYPE: actual display policy")?;
    let mut rgba=vec![0u8;extent];let(x,y)=(fitted[0]+f[0],fitted[1]+f[1]);
    for yy in 0..rh{b.charge(rw as u64*24+1,c)?;for xx in 0..rw{
        let at=yy*rw+xx;let dst=((y+yy)*u+x+xx)*4;
        for k in 0..3{rgba[dst+k]=display(finite(&values[k*n+at])?,exposure,tone)?;}rgba[dst+3]=255;
    }}
    let projection=sha(&rgba);
    let receipt=json!({"schema":RECEIPT,"source":auth,"producerRevision":revision,"artworkHead":head,"projectionSha256":projection,"projectionResolution":[u,v],
        "canvas":[cw,ch],"fitted":fitted,"cameraRaster":[x,y,rw,rh],"seed":hex(seed),
        "sampleCountRange":[minimum,maximum],"paths":observation["transport"]["paths"],"bounces":observation["transport"]["bounces"],
        "samplingComplete":true,"finiteDepthBiasPresent":observation["transport"]["finiteDepthBiasPresent"],
        "geometry":"actual-authored-triangles","display":physical["display"],"empiricalAcceptance":"pending","artisticAcceptance":"unreviewed"});
    // The host retains this exact wire with the private work receipt; every
    // production window revalidates its digest and original Theme authority.
    let wire=serde_json::to_string(&receipt)?;
    Ok(json!({"schema":VIEW,"width":u,"height":v,"frame":[0,0,cw,ch],"fitted":fitted,"projectionSha256":projection,
        "physicalSourceSha256":auth["physicalSourceSha256"],"physicalReceiptWire":wire,"physicalReceiptSha256":sha(wire.as_bytes()),"rgba":hex(&rgba)}))
}
pub(super) fn verify(construction:&Value,overview:&Value,revision:&str,head:&str,cw:usize,ch:usize)->Result<Value>{
    let auth=authority(construction)?;
    if overview["schema"]!=VIEW||overview["physicalSourceSha256"]!=auth["physicalSourceSha256"]{return Err("E_STALE: authored physical source changed".into());}
    let wire=overview["physicalReceiptWire"].as_str().ok_or("E_EVIDENCE: actual authored transport receipt")?;
    if overview["physicalReceiptSha256"]!=sha(wire.as_bytes()){return Err("E_INTEGRITY: exact authored transport receipt changed".into());}
    let receipt:Value=serde_json::from_str(wire)?;
    if receipt["schema"]!=RECEIPT||receipt["source"]!=*auth||receipt["producerRevision"]!=revision||receipt["artworkHead"]!=head||
        receipt["projectionSha256"]!=overview["projectionSha256"]||receipt["projectionResolution"]!=json!([overview["width"],overview["height"]])||
        receipt["fitted"]!=overview["fitted"]||receipt["canvas"]!=json!([cw,ch])||
        receipt["samplingComplete"]!=true||receipt["empiricalAcceptance"]!="pending"||receipt["artisticAcceptance"]!="unreviewed"{
        return Err("E_INTEGRITY: exact authored physical observation binding".into());}
    Ok(receipt)
}

#[cfg(test)]
mod tests{
use super::*;
#[test]fn actual_authored_physical_geometry_material_and_camera_reach_display_projection()->Result<()>{
    use serde_json::json;use std::sync::atomic::AtomicBool;use sha2::{Sha256,Digest};
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1_000_000_000);
    let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.05],"media":[],"pointLights":[],
        "materials":[{"kind":"diffuse","roughness":0.0,"refractiveIndex":[1.0],"interiorMedium":null,"albedo":[0.0],"extinctionCoefficient":[0.0],"emissionRadiance":[0.5],"twoSidedEmission":true}],
        "triangles":[{"vertices":[[-1.0,-1.0,-2.0],[1.0,-1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0},{"vertices":[[1.0,-1.0,-2.0],[1.0,1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0}]});
    let camera=json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],"focalLength":1.0,"sensorWidth":1.0,"sensorHeight":1.0,"focusDistance":2.0,"apertureRadius":0.0,"principalPoint":[0.5,0.5],"radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-10,"inverseDistortionIterations":2,"containingMedia":[]});
    let transport=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","wavelengthsNm":[550.0],"quadratureWeightsNm":[1.0],"sensorResponse":[[1.,1.,1.]],"maximumExtent":[16,16],"samplesPerPixel":2,"maximumBounces":3,"rouletteStart":2,"leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":2,"maximumMaterials":1,"maximumMedia":0,"maximumPointLights":0});
    let mut source=json!({"schema":SOURCE,"scene":scene,"camera":camera,"transport":transport,"display":{"encoding":"sRGB","toneMapping":"linear","exposure":1.0}});
    let prepare=|source:&serde_json::Value|->Result<(serde_json::Value,String)>{
        let wire=serde_json::to_string(source)?;let pin=json!({"profile":"K03","namespace":"asterion:K03/material","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),"version":"1","constructionDigest":"d".repeat(64)});
        let mut physical=pin.clone();physical["physicalSourceSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
        Ok((json!({"themeAuthority":pin,"themePhysicalAuthority":physical}),wire))
    };
    let (a,wire)=prepare(&source)?;
    let result=render(&a,&wire,8,4,16,16,"r","E02",&[7;32],&mut b,&c)?;
    let rec=verify(&a,&result,"r","E02",8,4)?;
    assert_eq!(rec["sampleCountRange"],json!([2,2]));assert_eq!(rec["cameraRaster"],json!([1,1,2,2]));
    let raw=result["rgba"].as_str().unwrap().as_bytes();
    assert!(raw.windows(8).any(|p|p==b"bcbcbcff"));
    // Same exact camera and scene: an authored material emission change must
    // change the actual projected radiant observation, not just metadata.
    source["scene"]["materials"][0]["emissionRadiance"]=json!([0.1]);
    let (a2,wire2)=prepare(&source)?;let mut b=Budget::new(1<<28,1_000_000_000);
    let z=render(&a2,&wire2,8,4,16,16,"r","E02",&[7;32],&mut b,&c)?;
    assert_ne!(result["projectionSha256"],z["projectionSha256"]);
    assert!(verify(&a2,&result,"r","E02",8,4).is_err());
    // Move the actual authored facets out of the signed camera frame.
    for triangle in source["scene"]["triangles"].as_array_mut().unwrap(){
        for vertex in triangle["vertices"].as_array_mut().unwrap(){vertex[0]=json!(vertex[0].as_f64().unwrap()+100.);}
    }
    let(a3,wire3)=prepare(&source)?;let mut b=crate::owned_inference::Budget::new(1<<28,1_000_000_000);
    let z3=render(&a3,&wire3,8,4,16,16,"r","E02",&[7;32],&mut b,&c)?;
    assert_ne!(z["projectionSha256"],z3["projectionSha256"]);
    Ok(())
}

}
