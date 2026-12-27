//! Optional actual authored Theme radiometric construction, used as an
//! independent source-conditioning hypothesis. It never infers geometry,
//! refractive index, materials, spectra or camera from an ordinary image.
use crate::{Result,owned_inference::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;
#[path="artwork_physical_instances.rs"]mod instances;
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
fn source(construction:&Value,wire:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,u64)>{
    let auth=authority(construction)?;let wrapper=instances::original_wire(wire,auth)?;
    let original=wrapper.as_ref().and_then(|v|v["authoredWire"].as_str()).unwrap_or(wire);
    let mut physical:Value=serde_json::from_str(original)?;
    if physical["schema"]!=SOURCE||physical["scene"]["lengthUnit"]!="m"||physical["scene"]["spectralUnit"]!="per-nm"||
        physical["transport"]["schema"]!="asterion.transport/1"||physical["transport"]["numericPolicy"]!="strict-reference-v1"||
        physical["display"]["encoding"]!="sRGB"||!matches!(physical["display"]["toneMapping"].as_str(),Some("linear"|"reinhard")){
        return Err("E_EVIDENCE: actual authored scene, spectral transport and display law required".into());}
    let materialized=if let Some(wrapper)=wrapper{instances::materialize(&mut physical,&wrapper,auth,construction,b,c)?}else{physical.as_object_mut().ok_or("E_TYPE: actual authored physical reference")?.remove("characterInstanceEvidence");0};
    Ok((physical,materialized))
}
const LIGHT_POLICIES:[(&str,&str,&str);5]=[
    ("physicalPointVisibility","pointLightVisibility",crate::owned_transport::POINT_NULL_VISIBILITY),
    ("physicalAreaVisibility","areaLightVisibility",crate::owned_transport::AREA_NULL_VISIBILITY),
    ("physicalPlanarRefraction","planarPointRefraction",crate::owned_transport::PLANAR_POINT_REFRACTION),
    ("physicalAnisotropicSurface","anisotropicSurface",crate::owned_transport::ANISOTROPIC_SURFACE),
    ("physicalThinFilm","thinFilm",crate::owned_transport::THIN_FILM),
];
fn light_policies(construction:&Value,program:&mut Value)->Result<[bool;5]>{
    let mut enabled=[false;5];
    for (i,(bridge,field,schema)) in LIGHT_POLICIES.iter().copied().enumerate(){
        let requested=construction.get(bridge);
        if requested.is_some()&&requested.and_then(Value::as_str)!=Some(schema){return Err("E_SCOPE: actual Artwork light visibility policy".into());}
        if requested.is_some(){
            if program.get(field).is_some()&&program[field]!=schema{return Err("E_EVIDENCE: authored light visibility policy differs".into());}
            program[field]=json!(schema);
        }
        enabled[i]=program[field]==schema;
    }
    Ok(enabled)
}
fn bridge_light_policies(construction:&Value)->Result<[bool;5]>{
    let mut enabled=[false;5];
    for (i,(bridge,_,schema)) in LIGHT_POLICIES.iter().copied().enumerate(){
        if construction.get(bridge).is_some()&&construction[bridge]!=schema{return Err("E_SCOPE: actual Artwork light visibility policy".into());}
        enabled[i]=construction[bridge]==schema;
    }
    Ok(enabled)
}
fn light_receipt(receipt:&mut Value,observed:Option<&Value>,enabled:[bool;5])->Result<()>{
    for (i,(_,field,schema)) in LIGHT_POLICIES.iter().copied().enumerate(){
        if enabled[i]{
            if observed.is_some_and(|o|o["transport"][field]!=schema){return Err("E_INTEGRITY: actual light visibility not executed".into());}
            receipt[field]=json!(schema);
            if field=="planarPointRefraction"{if let Some(o)=observed{
                let evidence=&o["transport"]["planarPointRefractionEvidence"];
                if evidence["verifiedConnectionsThisStage"].as_u64().zip(evidence["nonzeroContributionsThisStage"].as_u64()).is_none_or(|(verified,lit)|lit>verified)||evidence["generalCausticsEstablished"]!=false{
                    return Err("E_EVIDENCE: actual planar refraction connection counts".into());
                }
                receipt["planarPointRefractionEvidence"]=evidence.clone();
            }}
            if field=="anisotropicSurface"{if let Some(o)=observed{
                let evidence=&o["transport"]["anisotropicSurfaceEvidence"];
                if ["actualDirectionalMaterials","actualDirectionalTriangles","surfaceEvaluationsThisStage"].iter().any(|k|evidence[*k].as_u64().is_none())||
                    evidence["actualUvTangentFrame"]!=true||evidence["countsIncludeExecutedPilotAndProduction"]!=true||evidence["materialIdentityInferred"]!=false{
                    return Err("E_EVIDENCE: actual anisotropic material observations".into());
                }
                receipt["anisotropicSurfaceEvidence"]=evidence.clone();
            }}
            if field=="thinFilm"{if let Some(o)=observed{
                let evidence=&o["transport"]["thinFilmEvidence"];
                if ["actualCoatedMaterials","actualCoatedTriangles","surfaceEvaluationsThisStage"].iter().any(|k|evidence[*k].as_u64().is_none())||
                    evidence["actualSpectralInterference"]!=true||evidence["countsIncludeExecutedPilotAndProduction"]!=true||evidence["materialIdentityInferred"]!=false{
                    return Err("E_EVIDENCE: actual coherent film observations".into());
                }
                receipt["thinFilmEvidence"]=evidence.clone();
            }}
        }
    }
    Ok(())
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
    let (physical,_materialized)=source(construction,wire,b,c)?;
    let auth=authority(construction)?;
    if seed.len()!=32||[cw,ch,w,h].contains(&0){return Err("E_SHAPE: actual physical observation frame".into());}
    let mut program=physical["transport"].clone();
    if physical.get("characterInstanceEvidence").is_some(){program["characterInstanceNormals"]=json!(instances::COMPOUND);}
    let light_visibility=light_policies(construction,&mut program)?;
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
    let mut receipt=json!({"schema":RECEIPT,"source":auth,"producerRevision":revision,"artworkHead":head,"projectionSha256":projection,"projectionResolution":[u,v],
        "canvas":[cw,ch],"fitted":fitted,"cameraRaster":[x,y,rw,rh],"seed":hex(seed),
        "sampleCountRange":[minimum,maximum],"paths":observation["transport"]["paths"],"bounces":observation["transport"]["bounces"],
        "samplingComplete":true,"finiteDepthBiasPresent":observation["transport"]["finiteDepthBiasPresent"],
        "geometry":"actual-authored-triangles","display":physical["display"],"empiricalAcceptance":"pending","artisticAcceptance":"unreviewed"});
    light_receipt(&mut receipt,Some(&observation),light_visibility)?;
    if let Some(evidence)=physical.get("characterInstanceEvidence"){receipt["characterInstances"]=evidence.clone();}
    // The host retains this exact wire with the private work receipt; every
    // production window revalidates its digest and original Theme authority.
    let wire=serde_json::to_string(&receipt)?;
    Ok(json!({"schema":VIEW,"width":u,"height":v,"frame":[0,0,cw,ch],"fitted":fitted,"projectionSha256":projection,
        "physicalSourceSha256":auth["physicalSourceSha256"],"physicalReceiptWire":wire,"physicalReceiptSha256":sha(wire.as_bytes()),"rgba":hex(&rgba)}))
}
pub(super) const DETAIL:&str="asterion.artwork-authored-physical-detail/1";
pub(super) struct Detail{pub rgba:Vec<u8>,pub support:Vec<f32>,pub subject_blocked:Option<Vec<bool>>,pub receipt:Value}
/// A single immutable, independently authored static physical source. The
/// exact source digest/pin and selected acquired producer are its cache key;
/// camera/spectral/material/geometry values cannot be overridden by window
/// requests. Numeric memory admission is retained by the owning session.
pub(super) struct PreparedDetail{
    authority:Value,revision:String,head:String,canvas:[usize;2],fit:[usize;4],maximum:[usize;2],exposure:f64,tone:String,
    owned:crate::owned_transport::PreparedWindow,bytes:u64,work:u64,light_visibility:[bool;5],bridge_light_visibility:[bool;5],character_instances:Value,character_objects:Vec<(usize,String)>,
}
impl PreparedDetail{
    pub(super) fn matches(&self,construction:&Value,wire:&str,canvas:[usize;2],revision:&str,head:&str)->Result<bool>{
        let authority=authority(construction)?;
        let bridge_visibility=bridge_light_policies(construction)?;
        if !authority.get("physicalGeometryWireSha256").unwrap_or(&authority["physicalSourceSha256"]).as_str().is_some_and(|s|s==sha(wire.as_bytes())){return Err("E_INTEGRITY: exact authored physical construction changed".into());}
        Ok(self.authority==*authority&&self.canvas==canvas&&self.revision==revision&&self.head==head&&self.bridge_light_visibility==bridge_visibility)
    }
    pub(super) fn retained_bytes(&self)->u64{self.bytes}
    pub(super) fn cacheable(&self)->bool{self.owned.cacheable()}
}
pub(super) fn prepare_detail(construction:&Value,wire:&str,canvas:[usize;2],revision:&str,head:&str,b:&mut Budget,c:&AtomicBool)->Result<PreparedDetail>{
    let source_bytes=(wire.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual physical reference detail source")?;
    b.reserve(source_bytes)?;
    let start=b.work;let (mut physical,materialized)=source(construction,wire,b,c)?;let auth=authority(construction)?;
    let [cw,ch]=canvas;let fit=camera_fit(positive(&physical["camera"]["sensorWidth"])?,positive(&physical["camera"]["sensorHeight"])?,cw,ch)?;
    let mut policy=physical["transport"].take();
    if physical.get("characterInstanceEvidence").is_some(){policy["characterInstanceNormals"]=json!(instances::COMPOUND);}
    let light_visibility=light_policies(construction,&mut policy)?;
    let max_w=integer(&policy["maximumExtent"][0])?;let max_h=integer(&policy["maximumExtent"][1])?;
    let sensor=fit[2].checked_mul(fit[3]).ok_or("E_LIMIT: actual physical full sensor area")?;
    let grant=if let Some(value)=policy.get("maximumRasterPixels"){integer(value)?}else{
        if fit[2]>max_w||fit[3]>max_h{return Err("E_UNAVAILABLE: authored physical source has no larger full-sensor aperture grant".into());}
        max_w.checked_mul(max_h).ok_or("E_LIMIT: authored physical sensor extent")?
    };
    if sensor>grant{return Err("E_UNAVAILABLE: actual authored physical sensor grant".into());}
    let map=policy.as_object_mut().ok_or("E_TYPE: authored physical detail transport")?;
    for field in ["checkpointInput","maximumSamplesPerStage","rasterWindowInput"]{map.remove(field);}
    map.insert("sceneInput".into(),json!("scene"));map.insert("cameraInput".into(),json!("camera"));map.insert("extentInput".into(),json!("extent"));
    map.insert("rasterWindowInput".into(),json!("detailWindow"));map.insert("maximumRasterPixels".into(),json!(grant));
    let exposure=positive(&physical["display"]["exposure"])?;let tone=physical["display"]["toneMapping"].as_str().ok_or("E_TYPE: display policy")?.to_owned();
    let camera=physical["camera"].take();let owned=crate::owned_transport::PreparedWindow::new(policy,&physical["scene"],camera,b,c)?;
    let character_instances=physical["characterInstanceEvidence"].take();
    let character_objects=if character_instances.is_object(){
        physical["characterInstances"].as_array().ok_or("E_EVIDENCE: actual materialized Character instances")?.iter().map(|row|{
            let object=usize::try_from(row["object"].as_u64().ok_or("E_TYPE: actual materialized Character object")?)?;
            let identity=row["characterIdentity"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual materialized Character identity")?;
            Ok((object,identity.to_owned()))
        }).collect::<Result<Vec<_>>>()?
    }else{Vec::new()};
    let character_bytes=character_objects.iter().try_fold(0u64,|n,(_,id)|n.checked_add(std::mem::size_of::<(usize,String)>()as u64+id.len()as u64)).ok_or("E_LIMIT: retained actual Character object roster")?;
    let metadata=crate::native_program::value_bytes(auth,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&character_instances,b.max_bytes,0)?).ok_or("E_LIMIT: retained Character scene evidence")?.checked_add(character_bytes).and_then(|n|n.checked_add((revision.len()+head.len()+tone.len()+std::mem::size_of::<PreparedDetail>())as u64)).ok_or("E_LIMIT: physical detail source authority retention")?;
    b.reserve(metadata)?;
    let bytes=owned.retained_bytes().checked_add(metadata).ok_or("E_LIMIT: actual retained physical detail source")?;
    // The full authored JSON scene is not part of the retained native bank;
    // the actual validated numeric arrays, camera and BVH are retained.
    drop(physical);b.release(source_bytes);b.release(materialized);
    Ok(PreparedDetail{authority:auth.clone(),revision:revision.into(),head:head.into(),canvas,fit,maximum:[max_w,max_h],exposure,tone,owned,bytes,work:b.work-start,light_visibility,bridge_light_visibility:bridge_light_policies(construction)?,character_instances,character_objects})
}
/// Render the actual authored camera at the final canvas's sensor lattice,
/// limited only by the independently signed optical source grant and the
/// current physical workspace. Overlapping windows have the same camera
/// sample coordinate and random stream. No scene radiation is guessed.
pub(super) const VISIBILITY:&str="asterion.transport-first-surface-agreement/1";
pub(super) fn render_detail_prepared(prepared:&mut PreparedDetail,window:[usize;4],seed:&[u8],reused:bool,b:&mut Budget,c:&AtomicBool)->Result<Detail>{
    render_detail_prepared_mode(prepared,window,seed,reused,false,b,c)
}
pub(super) fn render_detail_prepared_mode(prepared:&mut PreparedDetail,window:[usize;4],seed:&[u8],reused:bool,visibility:bool,b:&mut Budget,c:&AtomicBool)->Result<Detail>{
    render_detail_subjects(prepared,window,seed,reused,visibility,None,b,c)
}
pub(super) const SUBJECT_GEOMETRY:&str="asterion.artwork-physical-subject-geometry/1";
/// An actual scene-owned object is not a Character identity classifier.
/// Match its authored identity to one registered subject aperture only.
fn subject_compatible(subjects:&[(String,[f64;4])],objects:&[(usize,String)],point:[f64;2],first:Option<(usize,bool)>)->bool{
    let containing=subjects.iter().filter(|(_,r)|point[0]>=r[0]&&point[0]<r[2]&&point[1]>=r[1]&&point[1]<r[3]);
    let mut containing=containing;let single=containing.next();
    if containing.next().is_some(){return false;}
    let first_identity=first.and_then(|(object,_)|objects.iter().find(|(id,_)|*id==object).map(|(_,id)|id));
    match single{
        Some((identity,_))=>first.is_some_and(|(_,opaque)|opaque)&&first_identity==Some(identity),
        None=>first_identity.is_none(),
    }
}
pub(super) fn render_detail_subjects(prepared:&mut PreparedDetail,window:[usize;4],seed:&[u8],reused:bool,visibility:bool,subjects:Option<&[(String,[f64;4])]>,b:&mut Budget,c:&AtomicBool)->Result<Detail>{
    let [cw,ch]=prepared.canvas;let [x,y,w,h]=window;let fit=prepared.fit;
    if seed.len()!=32||[cw,ch,w,h].contains(&0)||x>=cw||y>=ch||reused&&!prepared.cacheable(){return Err("E_SHAPE: actual physical detail window or static reuse".into());}
    let count=w.checked_mul(h).ok_or("E_LIMIT: actual physical detail area")?;
    b.reserve((count as u64).checked_mul(8).ok_or("E_LIMIT: actual physical detail support")?)?;
    let mut rgba=vec![0u8;count.checked_mul(4).ok_or("E_LIMIT: actual physical detail raster")?];let mut support=vec![0f32;count];
    let mut subject_blocked=if let Some(subjects)=subjects{
        b.reserve(count as u64)?;let mut blocked=vec![false;count];
        for yy in 0..h{b.charge((w as u64).checked_mul((subjects.len()as u64).checked_mul(12).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: actual subject geometry bound work")?).ok_or("E_LIMIT: actual subject geometry bound work")?,c)?;
            for xx in 0..w{let point=[(x as f64+xx as f64+0.5)/cw as f64,(y as f64+yy as f64+0.5)/ch as f64];blocked[yy*w+xx]=!subject_compatible(subjects,&[],point,None);}
        }
        Some(blocked)
    }else{None};
    let ox=x.max(fit[0]);let oy=y.max(fit[1]);
    let rx=x.checked_add(w).ok_or("E_LIMIT: actual physical detail window")?.min(fit[0]+fit[2]).min(cw);
    let ry=y.checked_add(h).ok_or("E_LIMIT: actual physical detail window")?.min(fit[1]+fit[3]).min(ch);
    let mut receipt=json!({"schema":DETAIL,"source":prepared.authority,"producerRevision":prepared.revision,"artworkHead":prepared.head,"canvas":prepared.canvas,"window":window,
        "fittedSensor":fit,"seed":hex(seed),"sourceProjectionSha256":Value::Null,"coveredPixels":0,"samplingComplete":false,
        "actualPreparedSceneReuse":reused,"preparedSceneBytes":prepared.bytes,"scenePreparationWork":if reused{0}else{prepared.work},
        "establishedMaterialIdentity":false,"artisticAcceptance":"unreviewed"});
    light_receipt(&mut receipt,None,prepared.light_visibility)?;
    if !prepared.character_instances.is_null(){receipt["characterInstances"]=prepared.character_instances.clone();}
    if rx>ox&&ry>oy{
        let rw=rx-ox;let rh=ry-oy;let pixels=rw.checked_mul(rh).ok_or("E_LIMIT: actual fitted physical detail area")?;
        if rw>prepared.maximum[0]||rh>prepared.maximum[1]{return Err("E_UNAVAILABLE: authored physical source tile extent grant".into());}
        let actual=if subjects.is_some(){prepared.owned.render_ownership([rw,rh],[fit[2],fit[3]],[ox-fit[0],oy-fit[1]],seed,b,c)?}
            else if visibility{prepared.owned.render_visible([rw,rh],[fit[2],fit[3]],[ox-fit[0],oy-fit[1]],seed,b,c)?}
            else{prepared.owned.render([rw,rh],[fit[2],fit[3]],[ox-fit[0],oy-fit[1]],seed,b,c)?};
        light_receipt(&mut receipt,Some(&actual),prepared.light_visibility)?;
        if actual["transport"]["samplingComplete"]!=true||actual["radiance"]["shape"]!=json!([1,3,rh,rw])||actual["varianceOfMean"]["shape"]!=json!([1,3,rh,rw])||
            actual["clock"]["sensorWindow"]["fullExtent"]!=json!([fit[2],fit[3]])||actual["clock"]["sensorWindow"]["origin"]!=json!([ox-fit[0],oy-fit[1]]){return Err("E_INCOMPLETE: actual complete registered physical source tile".into());}
        let values=actual["radiance"]["values"].as_array().filter(|v|pixels.checked_mul(3)==Some(v.len())).ok_or("E_SHAPE: actual physical detail pixels")?;
        let variance=actual["varianceOfMean"]["values"].as_array().filter(|v|pixels.checked_mul(3)==Some(v.len())).ok_or("E_SHAPE: actual physical detail variance")?;
        let counts=actual["sampleCounts"]["values"].as_array().filter(|v|v.len()==pixels).ok_or("E_SHAPE: physical detail sample counts")?;
        let visibility_values=if visibility{
            let evidence=&actual["firstSurfaceVisibility"];
            if evidence["schema"]!=VISIBILITY||evidence["shape"]!=json!([rh,rw])||evidence["productionSamplesOnly"]!=true||evidence["additionalRays"]!=0||evidence["opaqueIdentityEstablished"]!=false{
                return Err("E_EVIDENCE: actual first optical surface observation".into());}
            Some(evidence["values"].as_array().filter(|a|a.len()==pixels).ok_or("E_SHAPE: actual physical visibility grid")?)
        }else{None};
        let geometry=if subjects.is_some(){
            let evidence=&actual["firstObjectGeometry"];
            if evidence["schema"]!="asterion.transport-first-object-geometry/1"||evidence["shape"]!=json!([rh,rw])||evidence["productionSamplesOnly"]!=true||evidence["additionalRays"]!=0||evidence["semanticIdentityEstablished"]!=false{
                return Err("E_EVIDENCE: actual first object geometry observation".into());
            }
            Some(evidence["objects"].as_array().filter(|a|a.len()==pixels).ok_or("E_SHAPE: actual object geometry observations")?)
        }else{None};
        let mut object_digest=Sha256::new();let(mut unanimous,mut opaque,mut retained,mut admitted)=(0usize,0usize,0usize,0usize);
        let mut visibility_digest=Sha256::new();let mut mixed=0usize;
        let exposure=prepared.exposure;let tone=prepared.tone.as_str();
        let(mut minimum,mut maximum)=(u64::MAX,0u64);
        for yy in 0..rh{b.charge(rw as u64*40+1,c)?;for xx in 0..rw{
            let at=yy*rw+xx;let dst=(oy-y+yy)*w+ox-x+xx;
            let samples=counts[at].as_u64().filter(|v|*v>=2).ok_or("E_INCOMPLETE: actual physical detail support")?;minimum=minimum.min(samples);maximum=maximum.max(samples);
            let(mut signal,mut error)=(0f64,0f64);
            for k in 0..3{let value=finite(&values[k*pixels+at])?;let var=finite(&variance[k*pixels+at])?;
                if var<0.{return Err("E_NUMERIC: actual physical radiance variance".into());}rgba[dst*4+k]=display(value,exposure,tone)?;
                signal+=value*value;error+=var;}
            if !signal.is_finite()||!error.is_finite(){return Err("E_NUMERIC: actual physical detail confidence".into());}
            rgba[dst*4+3]=255;
            // Partial candidate influence based on actual observed uncertainty,
            // not a calibration claim. An uncertain radiance sample contributes
            // less; never overwrite the existing learned source representation.
            let total=signal+error;
            support[dst]=if total==0.{1.}else if total.is_finite(){(signal/total)as f32}else{0.};
            if let Some(values)=visibility_values{
                let agreement=finite(&values[at])?;
                if !(0.0..=1.0).contains(&agreement){return Err("E_NUMERIC: physical first-surface agreement".into());}
                // A mixed first optical surface is a valid radiometric pixel;
                // leave its actual color intact, but do not teach the current
                // learned local features that it is one coherent material.
                // Independent pairs and variance are distinct evidence.
                support[dst]*=agreement as f32;visibility_digest.update(agreement.to_le_bytes());
                mixed+=usize::from(agreement<1.);
            }
            if let Some((subjects,geometry))=subjects.zip(geometry){
                let first=if geometry[at].is_null(){None}else{
                    let row=geometry[at].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual first object record")?;
                    Some((usize::try_from(row[0].as_u64().ok_or("E_TYPE: actual first object identity")?)?,row[1].as_bool().ok_or("E_TYPE: actual opaque first geometry")?))
                };
                let point=[(ox as f64+xx as f64+0.5)/cw as f64,(oy as f64+yy as f64+0.5)/ch as f64];
                b.charge((subjects.len()as u64).checked_mul(12).and_then(|v|v.checked_add(prepared.character_objects.len()as u64*3+8)).ok_or("E_LIMIT: actual subject geometry incidence")?,c)?;
                let compatible=subject_compatible(subjects,&prepared.character_objects,point,first);
                if let Some((id,is_opaque))=first{unanimous+=1;opaque+=usize::from(is_opaque);object_digest.update([1,u8::from(is_opaque)]);object_digest.update((id as u64).to_le_bytes());}
                else{object_digest.update([0]);}
                object_digest.update([u8::from(compatible)]);
                if let Some(blocked)=subject_blocked.as_mut(){blocked[dst]=!compatible;}
                if compatible{admitted+=1}else{support[dst]=0.;retained+=1;}
            }
        }}
        receipt["coveredPixels"]=json!(pixels);receipt["sampleCountRange"]=json!([minimum,maximum]);receipt["samplingComplete"]=json!(true);
        receipt["clip"]=json!([ox,oy,rw,rh]);receipt["actualSensorOrigin"]=json!([ox-fit[0],oy-fit[1]]);
        receipt["paths"]=actual["transport"]["paths"].clone();receipt["finiteDepthBiasPresent"]=actual["transport"]["finiteDepthBiasPresent"].clone();
        if let Some(subjects)=subjects{
            let proof=&actual["firstObjectGeometry"];
            if proof["unanimousPixels"]!=unanimous||proof["opaquePixels"]!=opaque{return Err("E_INTEGRITY: exact first object observations".into());}
            receipt["subjectGeometry"]=json!({"schema":SUBJECT_GEOMETRY,"geometrySha256":format!("{:x}",object_digest.finalize()),"registeredSubjects":subjects.len(),
                "materializedCharacterObjects":prepared.character_objects.len(),"unanimousPixels":unanimous,"opaquePixels":opaque,"admittedPixels":admitted,"retainedParentPixels":retained,
                "additionalRays":0,"semanticIdentityEstablished":false});
        }
        if visibility{
            let native_mixed=actual["firstSurfaceVisibility"]["mixedPixels"].as_u64().ok_or("E_EVIDENCE: actual mixed optical observations")?;
            if native_mixed!=mixed as u64{return Err("E_INTEGRITY: first optical surface observation count".into());}
            receipt["firstSurfaceVisibility"]=json!({"schema":VISIBILITY,"agreementSha256":format!("{:x}",visibility_digest.finalize()),
                "observedPixels":pixels,"mixedPixels":mixed,"productionSamplesOnly":true,"additionalRays":0,"opaqueIdentityEstablished":false});
        }
    }else{receipt["samplingComplete"]=json!(true);receipt["state"]=json!("outside-authored-camera-aperture");}
    if visibility&&receipt.get("firstSurfaceVisibility").is_none(){
        receipt["firstSurfaceVisibility"]=json!({"schema":VISIBILITY,"agreementSha256":sha(&[]),"observedPixels":0,"mixedPixels":0,
            "productionSamplesOnly":true,"additionalRays":0,"opaqueIdentityEstablished":false});
    }
    if let Some(subjects)=subjects{if receipt.get("subjectGeometry").is_none(){receipt["subjectGeometry"]=json!({"schema":SUBJECT_GEOMETRY,"geometrySha256":sha(&[]),"registeredSubjects":subjects.len(),"materializedCharacterObjects":prepared.character_objects.len(),"unanimousPixels":0,"opaquePixels":0,"admittedPixels":0,"retainedParentPixels":0,"additionalRays":0,"semanticIdentityEstablished":false});}}
    receipt["sourceProjectionSha256"]=json!(sha(&rgba));
    Ok(Detail{rgba,support,subject_blocked,receipt})
}
#[cfg(test)]
fn render_detail(construction:&Value,wire:&str,canvas:[usize;2],window:[usize;4],revision:&str,head:&str,seed:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Detail>{
    let mut prepared=prepare_detail(construction,wire,canvas,revision,head,b,c)?;
    render_detail_prepared(&mut prepared,window,seed,false,b,c)
}
/// Both encoded tensors belong to the same actual acquired source head and
/// exact local canvas aperture. Blend only the physical observation's visible
/// support into the existing parent source, never paste physical pixels into
/// the artwork. Full scene composition remains in the previous winner.
pub(super) const PARTITION:&str="asterion.artwork-character-material-partition/1";
/// The same exact pooling aperture as Character latent conditioning. An
/// intersection with any authored subject reserves the whole latent cell,
/// including straddling boundary cells, rather than averaging over its
/// background pixels and thereby overwriting Character-specific codes.
pub(super) fn subject_partition(shape:&Value,window:[usize;4],canvas:[usize;2],subjects:&[[f64;4]],b:&mut crate::operative::Budget<'_>)->Result<(Vec<bool>,u64)>{
    let [1,_,lh,lw]:[usize;4]=serde_json::from_value(shape.clone())? else{return Err("E_SHAPE: physical partition latent".into())};
    let [x,y,w,h]=window;let [cw,ch]=canvas;
    if [lh,lw,w,h,cw,ch].contains(&0)||subjects.is_empty()||x.checked_add(w).is_none()||y.checked_add(h).is_none()||
        subjects.iter().any(|a|a.iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v))||a[0]>=a[2]||a[1]>=a[3]){
        return Err("E_INCONCLUSIVE: actual authored Character apertures unavailable".into())
    }
    let extent=lh.checked_mul(lw).ok_or("E_LIMIT: physical partition extent")?;
    if lw.checked_mul(w).is_none()||lh.checked_mul(h).is_none(){return Err("E_LIMIT: physical partition aperture".into())}
    b.charge((extent as u64).checked_mul((subjects.len()as u64).checked_mul(8).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: partition work")?).ok_or("E_LIMIT: partition work")?,0)?;
    let mut reserved=Vec::with_capacity(extent);let mut count=0;
    for j in 0..lh{b.check()?;for i in 0..lw{
        let l=x+i*w/lw;let r=(x+((i+1)*w).div_ceil(lw).min(w)).min(cw);
        let t=y+j*h/lh;let bot=(y+((j+1)*h).div_ceil(lh).min(h)).min(ch);
        let overlap=l<r&&t<bot&&subjects.iter().any(|a| (l as f64)/(cw as f64)<a[2]&&(r as f64)/(cw as f64)>a[0]&&(t as f64)/(ch as f64)<a[3]&&(bot as f64)/(ch as f64)>a[1]);
        reserved.push(overlap);if overlap{count+=1}
    }}
    Ok((reserved,count))
}
/// The acquired encoder uses a spatial receptive field, so suppressing
/// a latent cell after encoding an independent zero-padded camera image is
/// not sufficient. Register a separate acquisition raster against the actual
/// current parent. Outside optical support, and in every reserved Character
/// aperture, encoder input is exactly the parent. Observation remains intact
/// for independent evaluation; this raster is never itself a final image.
pub(super) const CONTEXT:&str="asterion.artwork-physical-parent-context/1";
pub(super) fn contextual_source(parent:&[u8],physical:&[u8],support:&[f32],w:usize,h:usize,shape:&Value,reserved:Option<&[bool]>,b:&mut crate::operative::Budget<'_>)->Result<(Vec<u8>,Value)>{
    let [1,_,lh,lw]:[usize;4]=serde_json::from_value(shape.clone())? else{return Err("E_SHAPE: registered physical context latent".into())};
    let n=w.checked_mul(h).ok_or("E_LIMIT: registered physical context extent")?;
    if [w,h,lw,lh].contains(&0)||n.checked_mul(4)!=Some(parent.len())||parent.len()!=physical.len()||support.len()!=n||
        lw.checked_mul(w).is_none()||lh.checked_mul(h).is_none()||reserved.is_some_and(|v|lh.checked_mul(lw)!=Some(v.len())){
        return Err("E_SHAPE: registered physical context support".into())
    }
    let mut protected=vec![false;n];
    if let Some(reserved)=reserved{
        for j in 0..lh{b.check()?;for i in 0..lw{
            if !reserved[j*lw+i]{continue}
            let l=i*w/lw;let r=((i+1)*w).div_ceil(lw).min(w);
            let t=j*h/lh;let bot=((j+1)*h).div_ceil(lh).min(h);
            b.charge(((r-l)*(bot-t))as u64+1,0)?;
            for yy in t..bot{protected[yy*w+l..yy*w+r].fill(true);}
        }}
    }
    let mut out=parent.to_vec();let(mut observed,mut retained,mut changed)=(0u64,0u64,0u64);
    for y in 0..h{b.check()?;b.charge(w as u64*24+1,0)?;for x in 0..w{
        let i=y*w+x;let a=support[i];
        if !a.is_finite()||!(0.0..=1.0).contains(&a){return Err("E_NUMERIC: registered physical context support".into())}
        if protected[i]||a==0.||physical[4*i+3]==0{retained+=1;continue}
        observed+=1;
        // Straight RGBA input is conditioned in premultiplied form; hidden
        // parent RGB cannot contaminate a newly observed visible sample.
        let p=&parent[4*i..4*i+4];let q=&physical[4*i..4*i+4];
        let a=a as f64;let left=(1.-a)*p[3]as f64;let right=a*q[3]as f64;let alpha=left+right;
        let dst=&mut out[4*i..4*i+4];
        if alpha>0.{for k in 0..3{dst[k]=((left*p[k]as f64+right*q[k]as f64)/alpha).round().clamp(0.,255.)as u8;}dst[3]=alpha.round().clamp(0.,255.)as u8;}
        changed+=u64::from(&*dst!=p);
    }}
    let receipt=json!({"schema":CONTEXT,"parentSha256":sha(parent),"sourceSha256":sha(physical),"encoderInputSha256":sha(&out),
        "physicalObservedPixels":observed,"parentRetainedPixels":retained,"changedPixels":changed,"rawSourcePixelsPastedIntoOutput":false});Ok((out,receipt))
}
/// A mixed or incompatible subject pixel reserves the complete acquired
/// latent aperture, not only its own sample in the source raster.
pub(super) fn geometry_partition(shape:&Value,blocked:&[bool],w:usize,h:usize,b:&mut crate::operative::Budget<'_>)->Result<Vec<bool>>{
    let [1,_,lh,lw]:[usize;4]=serde_json::from_value(shape.clone())? else{return Err("E_SHAPE: subject geometry latent".into())};
    if [lh,lw,w,h].contains(&0)||w.checked_mul(h)!=Some(blocked.len())||lw.checked_mul(w).is_none()||lh.checked_mul(h).is_none(){return Err("E_SHAPE: actual subject geometry incidence".into());}
    let mut reserved=vec![false;lh.checked_mul(lw).ok_or("E_LIMIT: actual subject geometry partition")?];
    for y in 0..lh{b.check()?;for x in 0..lw{
        let l=x*w/lw;let r=((x+1)*w).div_ceil(lw).min(w);let t=y*h/lh;let bot=((y+1)*h).div_ceil(lh).min(h);
        b.charge(((r-l)*(bot-t))as u64+1,0)?;
        reserved[y*lw+x]=(t..bot).any(|yy|blocked[yy*w+l..yy*w+r].iter().any(|v|*v));
    }}
    Ok(reserved)
}
pub(super) fn blend_detail(parent:&mut Value,physical:&Value,support:&[f32],w:usize,h:usize,b:&mut crate::operative::Budget<'_>)->Result<(u64,u64)>{
    blend_detail_partitioned(parent,physical,support,w,h,None,b)
}
pub(super) fn blend_detail_partitioned(parent:&mut Value,physical:&Value,support:&[f32],w:usize,h:usize,reserved:Option<&[bool]>,b:&mut crate::operative::Budget<'_>)->Result<(u64,u64)>{
    let [1,c,lh,lw]:[usize;4]=serde_json::from_value(parent["shape"].clone())? else{return Err("E_SHAPE: actual physical detail latent".into())};
    if parent["shape"]!=physical["shape"]||[c,lh,lw,w,h].contains(&0)||w.checked_mul(h)!=Some(support.len()){return Err("E_SHAPE: actual physical local latent and support".into());}
    let extent=lh.checked_mul(lw).ok_or("E_LIMIT: physical latent area")?;
    if reserved.is_some_and(|r|r.len()!=extent){return Err("E_SHAPE: actual physical cell partition".into());}
    let source=physical["values"].as_array().filter(|v|extent.checked_mul(c)==Some(v.len())).ok_or("E_SHAPE: actual acquired physical latent codes")?;
    let target=parent["values"].as_array_mut().filter(|v|extent.checked_mul(c)==Some(v.len())).ok_or("E_SHAPE: actual acquired parent latent codes")?;
    let mut cells=0u64;let mut codes=0u64;
    for y in 0..lh{b.check()?;for x in 0..lw{let l=x*w/lw;let r=((x+1)*w).div_ceil(lw).min(w);let t=y*h/lh;let bot=((y+1)*h).div_ceil(lh).min(h);
        let mut sum=0f64;for yy in t..bot{for xx in l..r{let mass=support[yy*w+xx];if !mass.is_finite()||!(0.0..=1.0).contains(&mass){return Err("E_NUMERIC: actual physical detail support".into());}sum+=mass as f64;}}
        b.charge(((r-l)*(bot-t))as u64+c as u64*8+1,0)?;
        if sum==0.||reserved.is_some_and(|r|r[y*lw+x]){continue;}let weight=0.5*sum/((r-l)*(bot-t))as f64;let mut changed=0;
        for k in 0..c{let at=k*extent+y*lw+x;let p=finite(&target[at])?;let s=finite(&source[at])?;let z=(p+(s-p)*weight)as f32;
            if !z.is_finite(){return Err("E_NUMERIC: physical detail latent blend".into());}if z!=p as f32{target[at]=json!(z);changed+=1;}}
        if changed>0{cells+=1;codes+=changed;}
    }}Ok((cells,codes))
}
pub(super) fn verify(construction:&Value,overview:&Value,revision:&str,head:&str,cw:usize,ch:usize)->Result<Value>{
    let auth=authority(construction)?;
    if overview["schema"]!=VIEW||overview["physicalSourceSha256"]!=auth["physicalSourceSha256"]{return Err("E_STALE: authored physical source changed".into());}
    let wire=overview["physicalReceiptWire"].as_str().ok_or("E_EVIDENCE: actual authored transport receipt")?;
    if overview["physicalReceiptSha256"]!=sha(wire.as_bytes()){return Err("E_INTEGRITY: exact authored transport receipt changed".into());}
    let receipt:Value=serde_json::from_str(wire)?;
    if let Some(expected)=auth.get("physicalGeometryWireSha256"){
        let actual=&receipt["characterInstances"];
        if actual["schema"]!=instances::COMPOUND||actual["geometryWireSha256"]!=*expected||actual["exactSourceGeometry"]!=true||actual["canonicalMutation"]!=false||
            actual["instances"].as_u64()!=auth["geometrySources"].as_array().map(|v|v.len()as u64)||actual["materializedTriangles"].as_u64().is_none_or(|v|v==0){
            return Err("E_EVIDENCE: actual rendered Character scene geometry source".into());
        }
    }
    for (bridge,field,_) in LIGHT_POLICIES{if construction.get(bridge).is_some()&&receipt[field]!=construction[bridge]{return Err("E_INTEGRITY: actual physical light policy changed".into());}}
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
#[test]fn actual_authored_object_scope_never_replaces_unrepresented_or_overlapping_subjects()->Result<()>{
    let c=AtomicBool::new(false);let mut b=crate::operative::Budget::new(Default::default(),&c);
    let subjects=vec![("A".to_owned(),[0.1,0.1,0.65,0.9]),("B".to_owned(),[0.5,0.1,0.8,0.9])];
    let objects=vec![(7,"A".to_owned()),(8,"B".to_owned())];
    assert!(subject_compatible(&subjects,&objects,[0.2,0.3],Some((7,true))));
    assert!(!subject_compatible(&subjects,&objects,[0.2,0.3],Some((8,true))));
    assert!(!subject_compatible(&subjects,&objects,[0.2,0.3],Some((7,false))));
    assert!(!subject_compatible(&subjects,&objects,[0.2,0.3],None));
    assert!(!subject_compatible(&subjects,&objects,[0.6,0.3],Some((7,true))));
    assert!(!subject_compatible(&subjects,&objects,[0.9,0.3],Some((8,false))));
    assert!(subject_compatible(&subjects,&objects,[0.9,0.3],Some((99,true))));
    assert!(subject_compatible(&subjects,&objects,[0.9,0.3],None));
    // A blocked fractional pixel intersects two acquired latent apertures.
    let reserved=geometry_partition(&json!([1,2,1,2]),&[false,false,true,false,false],5,1,&mut b)?;
    assert_eq!(reserved,[true,true]);
    Ok(())
}

#[test]fn registered_physical_encoder_context_retains_parent_and_character_apertures()->Result<()>{
    let cancel=AtomicBool::new(false);let mut b=crate::operative::Budget::new(Default::default(),&cancel);
    // Pixel 2 straddles the 5-pixel/2-latent boundary. Even though
    // optically visible it belongs to the protected Character receptive area.
    let parent=vec![30,60,90,255, 30,60,90,255, 30,60,90,255, 200,0,100,0, 30,60,90,255];
    let physical=vec![0,0,0,0, 90,30,60,255, 90,30,60,255, 90,30,60,255, 90,30,60,255];
    let support=[0.,1.,1.,0.5,1.];
    let (actual,proof)=contextual_source(&parent,&physical,&support,5,1,&json!([1,3,1,2]),Some(&[true,false]),&mut b)?;
    assert_eq!(&actual[..12],&parent[..12]);
    assert_eq!(&actual[12..16],&[90,30,60,128]);
    assert_eq!(&actual[16..20],&physical[16..20]);
    assert_eq!(proof["parentRetainedPixels"],3);assert_eq!(proof["physicalObservedPixels"],2);assert_eq!(proof["changedPixels"],2);
    assert_eq!(proof["parentSha256"],sha(&parent));assert_eq!(proof["sourceSha256"],sha(&physical));
    assert_eq!(proof["encoderInputSha256"],sha(&actual));
    let (none,_)=contextual_source(&parent,&physical,&[0.;5],5,1,&json!([1,3,1,2]),None,&mut b)?;
    assert_eq!(none,parent);
    Ok(())
}

#[test]fn exact_overlapping_physical_source_detail_uses_one_global_sensor_and_learned_support()->Result<()>{
    let c=AtomicBool::new(false);
    let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.05],"media":[],"pointLights":[],
        "materials":[{"kind":"diffuse","roughness":0.0,"refractiveIndex":[1.0],"interiorMedium":null,"albedo":[0.0],"extinctionCoefficient":[0.0],"emissionRadiance":[0.5],"twoSidedEmission":true}],
        "triangles":[{"vertices":[[-1.0,-1.0,-2.0],[1.0,-1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0},{"vertices":[[1.0,-1.0,-2.0],[1.0,1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0}]});
    let camera=json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],"focalLength":1.0,"sensorWidth":1.0,"sensorHeight":1.0,"focusDistance":2.0,"apertureRadius":0.0,"principalPoint":[0.5,0.5],"radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-10,"inverseDistortionIterations":2,"containingMedia":[]});
    let transport=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","wavelengthsNm":[550.0],"quadratureWeightsNm":[1.0],"sensorResponse":[[1.,1.,1.]],"maximumExtent":[16,16],"samplesPerPixel":2,"maximumBounces":3,"rouletteStart":2,"leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":2,"maximumMaterials":1,"maximumMedia":0,"maximumPointLights":0});
    let source=json!({"schema":SOURCE,"scene":scene,"camera":camera,"transport":transport,"display":{"encoding":"sRGB","toneMapping":"linear","exposure":1.0}});
    let mut source=source;source["transport"]["maximumRasterPixels"]=json!(64);
    let wire=serde_json::to_string(&source)?;let pin=json!({"profile":"K03","namespace":"asterion:K03/material","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),"version":"1","constructionDigest":"d".repeat(64)});
    let mut actual=pin.clone();actual["physicalSourceSha256"]=json!(sha(wire.as_bytes()));let construction=json!({"themeAuthority":pin,"themePhysicalAuthority":actual});
    let render=|window|render_detail(&construction,&wire,[12,8],window,"r","E02",&[19;32],&mut Budget::new(1<<28,1_000_000_000),&c);
    let a=render([0,0,6,6])?;let z=render([4,2,6,6])?;let whole=render([0,0,12,8])?;
    assert_eq!(a.receipt["fittedSensor"],json!([2,0,8,8]));assert_eq!(a.receipt["clip"],json!([2,0,4,6]));
    assert_eq!(z.receipt["actualSensorOrigin"],json!([2,2]));assert!(a.rgba.chunks_exact(4).any(|p|p[3]==0));
    for (tile,x,y,w,h) in [(&a,0,0,6,6),(&z,4,2,6,6)]{for yy in 0..h{for xx in 0..w{
        let local=yy*w+xx;let global=(y+yy)*12+x+xx;
        assert_eq!(&tile.rgba[local*4..local*4+4],&whole.rgba[global*4..global*4+4]);
        assert_eq!(tile.support[local].to_bits(),whole.support[global].to_bits());
    }}}
    // Same already traced physical samples, no additional ray or changed
    // radiance. Actual visibility support shares the sensor coordinate
    // and may only reduce an ambiguous local material contribution.
    let mut pb=Budget::new(1<<28,1_000_000_000);
    let mut prepared=prepare_detail(&construction,&wire,[12,8],"r","E02",&mut pb,&c)?;
    let observed=render_detail_prepared_mode(&mut prepared,[0,0,6,6],&[19;32],false,true,&mut pb,&c)?;
    assert_eq!(observed.rgba,a.rgba);assert_eq!(observed.receipt["paths"],a.receipt["paths"]);
    assert_eq!(observed.receipt["firstSurfaceVisibility"]["additionalRays"],0);
    for (new,old) in observed.support.iter().zip(&a.support){assert!(*new<=*old);}
    let mut qb=Budget::new(1<<28,1_000_000_000);
    let overlapping=render_detail_prepared_mode(&mut prepared,[4,2,6,6],&[19;32],true,true,&mut qb,&c)?;
    assert_eq!(overlapping.rgba,z.rgba);
    for yy in 2..6{for xx in 4..6{assert_eq!(observed.support[yy*6+xx].to_bits(),overlapping.support[(yy-2)*6+xx-4].to_bits());}}
    // Actual many-triangle source: cold and session-retained preparation
    // must return identical physical observations for any window, not simply
    // a similar rendered image. Account scene preparation separately.
    let mut dense=source.clone();let triangles=dense["scene"]["triangles"].as_array_mut().unwrap();
    for i in 0..96{let x=10.+i as f64*2.;triangles.push(json!({"vertices":[[x,0.,-2.],[x+1.,0.,-2.],[x,1.,-2.]],"material":0,"object":i+1}));}
    dense["transport"]["maximumTriangles"]=json!(98);
    let dense_wire=serde_json::to_string(&dense)?;let mut dense_authority=construction.clone();dense_authority["themePhysicalAuthority"]["physicalSourceSha256"]=json!(sha(dense_wire.as_bytes()));
    let mut cold_budget=Budget::new(1<<28,1_000_000_000);
    let cold=render_detail(&dense_authority,&dense_wire,[12,8],[4,2,6,6],"r","E02",&[19;32],&mut cold_budget,&c)?;
    let mut prep_budget=Budget::new(1<<28,1_000_000_000);let mut prepared=prepare_detail(&dense_authority,&dense_wire,[12,8],"r","E02",&mut prep_budget,&c)?;
    assert!(prepared.cacheable()&&prepared.retained_bytes()>0&&prepared.matches(&dense_authority,&dense_wire,[12,8],"r","E02")?);
    assert!(!prepared.matches(&dense_authority,&dense_wire,[12,8],"other-producer","E02")?);
    assert!(!prepared.matches(&dense_authority,&dense_wire,[8,12],"r","E02")?);
    assert!(prepared.matches(&dense_authority,&wire,[12,8],"r","E02").is_err());
    let mut cached_budget=Budget::new(1<<28,1_000_000_000);
    let cached=render_detail_prepared(&mut prepared,[4,2,6,6],&[19;32],true,&mut cached_budget,&c)?;
    assert_eq!(cold.rgba,cached.rgba);assert_eq!(cold.support.iter().map(|n|n.to_bits()).collect::<Vec<_>>(),cached.support.iter().map(|n|n.to_bits()).collect::<Vec<_>>());
    for key in ["sourceProjectionSha256","paths","sampleCountRange","finiteDepthBiasPresent","actualSensorOrigin"]{assert_eq!(cold.receipt[key],cached.receipt[key]);}
    assert_eq!(cached.receipt["scenePreparationWork"],0);assert_eq!(cold.receipt["scenePreparationWork"].as_u64().unwrap(),cold_budget.work-cached_budget.work);
    assert!(cached_budget.work<cold_budget.work);
    eprintln!("actual 98-triangle same-window work: cold {}, retained {} (prepared bytes {})",cold_budget.work,cached_budget.work,prepared.retained_bytes());
    // Moving geometry/camera cannot enter the static scene cache.
    let mut motion_source=source.clone();motion_source["transport"]["maximumMotionKeys"]=json!(2);
    motion_source["camera"]["shutterSeconds"]=json!([0.,1.]);motion_source["camera"]["motion"]=json!({"timeUnit":"s","interpolation":"linear","timesSeconds":[0.,1.],"poses":[
        {"position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.]},{"position":[0.1,0.,0.],"target":[0.1,0.,-1.],"up":[0.,1.,0.]}]});
    let moving_wire=serde_json::to_string(&motion_source)?;let mut moving_authority=construction.clone();moving_authority["themePhysicalAuthority"]["physicalSourceSha256"]=json!(sha(moving_wire.as_bytes()));
    let mut mb=Budget::new(1<<28,1_000_000_000);let mut moving=prepare_detail(&moving_authority,&moving_wire,[12,8],"r","E02",&mut mb,&c)?;
    assert!(!moving.cacheable());assert!(render_detail_prepared(&mut moving,[4,2,6,6],&[19;32],true,&mut mb,&c).is_err());
    let mut cap=source.clone();cap["transport"]["maximumRasterPixels"]=json!(63);
    let restricted=serde_json::to_string(&cap)?;let mut authority=construction.clone();authority["themePhysicalAuthority"]["physicalSourceSha256"]=json!(sha(restricted.as_bytes()));
    assert!(render_detail(&authority,&restricted,[12,8],[0,0,6,6],"r","E02",&[19;32],&mut Budget::new(1<<28,1_000_000_000),&c).is_err());
    let mut p=json!({"shape":[1,1,1,2],"values":[10.,10.]});let encoded=json!({"shape":[1,1,1,2],"values":[20.,20.]});
    let mut ob=crate::operative::Budget::new(Default::default(),&c);
    let changed=blend_detail(&mut p,&encoded,&[0.,0.,1.,1.],4,1,&mut ob)?;
    assert_eq!(changed,(1,1));assert_eq!(p["values"][0],10.);assert_eq!(p["values"][1],15.);
    Ok(())
}
#[test]fn joint_character_material_conditioning_keeps_whole_straddling_cells_exact()->Result<()>{
    let cancel=AtomicBool::new(false);let mut b=crate::operative::Budget::new(Default::default(),&cancel);
    // Non-square, off-origin, fractional subject aperture intersects the
    // first two cells in the middle row. The entire straddling cells are
    // reserved even when less than one physical pixel belongs to a subject.
    let mut parent=json!({"shape":[1,2,2,3],"values":[1.,2.,3.,4.,5.,6.,11.,12.,13.,14.,15.,16.]});
    let physical=json!({"shape":[1,2,2,3],"values":[31.,32.,33.,34.,35.,36.,41.,42.,43.,44.,45.,46.]});
    let (reserved,count)=subject_partition(&parent["shape"],[2,1,6,4],[10,10],&[[0.39,0.29,0.41,0.31]],&mut b)?;
    assert_eq!(reserved,vec![true,true,false,true,true,false]);assert_eq!(count,4);
    let original=parent.clone();
    assert_eq!(blend_detail_partitioned(&mut parent,&physical,&[1.;24],6,4,Some(&reserved),&mut b)?,(2,4));
    for ch in 0..2{for i in 0..6{
        if reserved[i]{assert_eq!(parent["values"][ch*6+i],original["values"][ch*6+i]);}
        else{assert_eq!(finite(&parent["values"][ch*6+i])?,finite(&original["values"][ch*6+i])?+15.);}
    }}
    let mut old=original;
    assert_eq!(blend_detail(&mut old,&physical,&[1.;24],6,4,&mut b)?,(6,12));
    assert!(subject_partition(&parent["shape"],[2,1,6,4],[10,10],&[],&mut b).is_err());
    Ok(())
}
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
