//! E03 independent sampled readback of a certified refined material patch.
//! Actual rendered triangle IDs, not matching scene or material names,
//! distinguish the selected source face from any unrelated visible geometry.
use super::{Budget,Cell,Clock,Limits,NativeAsset,NativeView,Result,SceneRaster,SurfaceOwners,Value,clock_shift,compare,json,time};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

const FRAME_LAW:&str="certified-varying-rotation-moments-with-mirror-balanced-lit-frame";

fn rows(value:&Value)->Result<&[Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: actual protected raster array".into())
}
fn extent(value:&Value)->Result<usize>{
    Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: actual protected raster ordinal")?)?)
}
fn face(value:&[Value])->Result<[usize;3]>{
    let [a,z,q]=value else{return Err("E_BINDING: actual protected raster triangle extent".into());};
    Ok([extent(a)?,extent(z)?,extent(q)?])
}

#[derive(Clone,Copy)]
struct DrawFace{primitive:usize,face:usize,count:usize,vertices:[usize;3]}
struct Target<'a>{name:&'a str,source_mesh:usize,source_face:usize,source_count:usize,mesh:usize,material_slot:usize,children:[DrawFace;3]}
fn target<'a>(original:&Value,revised:&Value,decoded:&Value,structure:&Value,request:&'a Value,
    b:&mut Budget,c:&AtomicBool)->Result<Target<'a>>{
    if original["lengthUnit"]!="m"||revised["lengthUnit"]!="m"{
        return Err("E_BINDING: protected raster depth tolerance requires actual metre units".into());
    }
    for field in ["timeline","joints","inverse_bind_matrices","materials"]{
        let first=crate::native_program::value_bytes(&original[field],b.max_bytes,0)?;
        let second=crate::native_program::value_bytes(&revised[field],b.max_bytes,0)?;
        b.charge(first.checked_add(second).ok_or("E_LIMIT: exact retained original scene binding")?.div_ceil(8)+1,c)?;
        if original[field]!=revised[field]{
            return Err("E_BINDING: protected raster requires the actual pinned prior rig, clock and materials".into());
        }
    }
    let name=request["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: named protected raster component")?;
    let source_face=extent(&request["sourceFace"])?;
    let find=|scene:&Value,b:&mut Budget|->Result<usize>{
        let mut matched=None;
        for (i,p) in rows(&scene["components"])?.iter().enumerate(){
            b.charge(32,c)?;
            if p["id"]==name&&matched.replace(i).is_some(){
                return Err("E_BINDING: ambiguous protected raster component".into());
            }
        }
        Ok(matched.ok_or("E_BINDING: protected raster component is absent")?)
    };
    let source_mesh=find(original,b)?;let mesh=find(revised,b)?;
    if structure["state"]!="verified-structure"||structure["components"][mesh]["component"]!=name||
        structure["components"][mesh]["interiorSubdivisionVerification"]["actualVaryingRotationalMomentLitTangentFrameDomains"]
            .as_u64().is_none_or(|v|v==0){
        return Err("E_EVIDENCE: selected protected raster requires an independently reopened lit-frame certificate".into());
    }
    let original=&original["components"][source_mesh];
    let revised=&revised["components"][mesh];
    let source=rows(&original["triangles"])?;
    let triangle=source.get(source_face).ok_or("E_BINDING: actual original protected triangle")?;
    let corners=face(rows(triangle)?)?;
    let material=if original["faceMaterials"].is_null(){&original["material"]}else{&original["faceMaterials"][source_face]};
    let material_slot=extent(material)?;
    let old_len=rows(&original["vertices"])?.len();
    let mut center=None;
    for row in rows(&revised["surfaceInteriorSubdivisions"])?{
        b.charge(64,c)?;
        if row["originalRenderTriangle"]!=*triangle||row["skinLaw"]!=FRAME_LAW{continue;}
        let m=extent(&row["insertedRenderVertex"])?;
        if m>=old_len&&center.replace(m).is_some(){
            return Err("E_BINDING: multiple new lit subdivisions of the same original triangle".into());
        }
    }
    let m=center.ok_or("E_BINDING: selected original face did not receive an actual new certified lit subdivision")?;
    let triangles:[[usize;3];3]=std::array::from_fn(|i|[corners[i],corners[(i+1)%3],m]);
    let mut found=[None;3];
    for part in rows(&decoded["parts"])?{
        b.charge(24,c)?;
        if extent(&part["mesh"])?!=mesh{continue;}
        let primitive=extent(&part["primitive"])?;
        let indices=rows(&part["indices"])?;
        if indices.len()%3!=0{return Err("E_BINDING: complete protected GLB draw triangles".into());}
        for (local,row) in indices.chunks_exact(3).enumerate(){
            b.charge(32,c)?;
            let wire=face(row)?;
            if let Some(i)=triangles.iter().position(|v|*v==wire){
                if &part["material"]!=material{return Err("E_BINDING: protected GLB child draw changed the actual original material".into());}
                if found[i].replace(DrawFace{primitive,face:local,count:indices.len()/3,vertices:wire}).is_some(){
                    return Err("E_BINDING: duplicate active GLB child of the protected source triangle".into());
                }
            }
        }
    }
    let [Some(a),Some(z),Some(q)]=found else{return Err("E_BINDING: all actual oriented GLB children are required".into());};
    Ok(Target{name,source_mesh,source_face,source_count:source.len(),mesh,material_slot,children:[a,z,q]})
}

fn source_id(target:&Target<'_>,raster:&SceneRaster,b:&mut Budget,c:&AtomicBool)->Result<u32>{
    let mut matched=None;
    for row in rows(&raster.metadata["faces"])?{
        b.charge(32,c)?;
        if extent(&row["mesh"])?!=target.source_mesh{continue;}
        if row["component"]!=target.name||extent(&row["count"])?!=target.source_count||
            matched.replace(extent(&row["first"])?.checked_add(target.source_face).ok_or("E_LIMIT: actual source face ID")?).is_some(){
            return Err("E_BINDING: actual original draw does not match the protected triangle order".into());
        }
    }
    Ok(u32::try_from(matched.ok_or("E_EVIDENCE: original renderer did not enumerate the protected triangle")?)?)
}
fn child_ids(target:&Target<'_>,raster:&crate::scene_asset::NativeRendered,b:&mut Budget,c:&AtomicBool)->Result<[u32;3]>{
    let mut ids=[None;3];
    for i in 0..raster.rendered_surface_count(){
        b.charge(32,c)?;
        let (first,count,mesh,primitive)=raster.rendered_surface_primitive(i).ok_or("E_BINDING: actual rendered GLB primitive range")?;
        if mesh!=target.mesh{continue;}
        for (out,child) in ids.iter_mut().zip(target.children){
            if primitive!=child.primitive{continue;}
            let tri=raster.rendered_surface_triangle(i,child.face)
                .ok_or("E_BINDING: actual posed renderer omitted protected GLB triangle indices")?;
            if count!=child.count||tri.map(|v|v as usize)!=child.vertices||
                out.replace(first.checked_add(u32::try_from(child.face)?).ok_or("E_LIMIT: actual GLB face ID")?).is_some(){
                return Err("E_BINDING: rendered GLB child primitive does not match the actual decoded oriented incidence".into());
            }
        }
    }
    let [Some(a),Some(z),Some(q)]=ids else{return Err("E_EVIDENCE: independently posed renderer omitted an actual child draw".into());};
    if a==z||a==q||z==q{return Err("E_BINDING: protected GLB child face IDs alias".into());}
    Ok([a,z,q])
}

#[derive(Clone,Copy)]
struct Probe{color:[u8;3],depth:f32,inside:bool}
fn probe(sample:&SceneRaster,id:u32,i:usize)->Probe{
    Probe{color:[sample.rgba[i*4],sample.rgba[i*4+1],sample.rgba[i*4+2]],
        depth:sample.depth[i],inside:sample.face_ids[i]==id}
}
fn color_delta(a:Probe,z:Probe)->u8{
    a.color.into_iter().zip(z.color).map(|(x,y)|x.abs_diff(y)).max().unwrap_or(0)
}

#[derive(Clone,Copy)]
struct LitWireProbe { face:u32,depth:f32,opacity:u8,color:[u8;3],original_response:[i16;3] }
// Native lit values remain bounded, and do not hold another evaluated scene
// while the full native and conventional material-control frames are live.
#[derive(Clone,Copy)]
struct OriginalLitProbe{geometry:Probe,opacity:u8}
#[derive(Clone,Copy)]
struct MaterialResponseLimits{minimum:usize,maximum_signed_error:u16}
impl LitWireProbe{
    fn new(frame:&crate::scene_asset::NativeRendered,i:usize,face:u32,protected:bool)->Self{
        Self{face:if protected{face}else{u32::MAX},depth:frame.depth()[i],
            opacity:frame.front_fragment_opacity()[i],
            color:std::array::from_fn(|channel|frame.rgba()[i*4+channel]),original_response:[0;3]}
    }
    fn same_light_intervention(self,dark:&[u8],limit:u8)->bool{
        self.original_response.into_iter().zip(self.color).zip(dark).any(|((source,lit),&unlit)|{
            let decoded=i16::from(lit)-i16::from(unlit);
            source.unsigned_abs()>u16::from(limit)&&decoded.unsigned_abs()>u16::from(limit)&&source.signum()==decoded.signum()
        })
    }
}

// A compact, replayable witness of actual target samples, not their metric
// summary. A canonical row-major stream commits pixel address, oriented
// draw face, RGBA, the renderer's exact camera-forward depth and nearest
// contributing fragment opacity. The sparse stream includes its extent
// and is domain-separated for source, conventional and dark-control data.
struct PixelWitness(Sha256);
impl PixelWitness{
    fn new(lane:&[u8],width:u32,height:u32)->Self{
        let mut h=Sha256::new();
        h.update(b"ASTERION/E03/protected-pose-pixels/v1\0");
        h.update(lane);
        h.update([0]);
        h.update(width.to_le_bytes());h.update(height.to_le_bytes());
        Self(h)
    }
    fn observe(&mut self,ordinal:usize,face:u32,rgba:&[u8],depth:f32,opacity:u8,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(32,c)?;
        let mut sample=[0u8;21];
        sample[..8].copy_from_slice(&u64::try_from(ordinal)?.to_le_bytes());
        sample[8..12].copy_from_slice(&face.to_le_bytes());
        sample[12..16].copy_from_slice(rgba.get(..4).ok_or("E_INTEGRITY: complete protected RGBA sample")?);
        sample[16..20].copy_from_slice(&depth.to_bits().to_le_bytes());
        sample[20]=opacity;
        if !depth.is_finite()||opacity==0{return Err("E_INTEGRITY: actual protected raster witness depth and opacity".into());}
        self.0.update(sample);
        Ok(())
    }
    fn finish(self)->String{format!("{:x}",self.0.finalize())}
}

#[derive(Clone,Copy)]
struct Inspection<'a>{camera:&'a Value,lighting:&'a Value,background:&'a Value}
impl<'a> Inspection<'a>{
    fn read(row:&'a Value)->Result<Self>{
        let out=Self{camera:&row["camera"],lighting:&row["lighting"],background:&row["background"]};
        if !out.camera.is_object()||!out.background.is_array()||!out.lighting["directionalShadow"].is_null()||
            !out.lighting["portableTimedRadiance"].is_null()||
            out.lighting["directional"].as_array().is_none_or(Vec::is_empty)||
            out.lighting["directional"].as_array().into_iter().flatten().any(|light|
                !light["radianceTrack"].is_null()||!light["orientationTrack"].is_null()){
            return Err("E_SCOPE: explicit shared inspection camera, sampled lights and background are required".into());
        }
        Ok(out)
    }
    fn settings(self,time:f64)->Value{
        json!({"camera":self.camera,"lighting":self.lighting,"background":self.background,"time":time,
            "mode":"surface","animation":0,"loopAnimation":false,"lightingAuthority":"viewer-override"})
    }
    fn bytes(self,b:&Budget)->Result<u64>{
        [self.camera,self.lighting,self.background].into_iter().try_fold(0u64,|sum,value|->Result<u64>{
            let allocated=crate::native_program::value_bytes(value,b.max_bytes,0)?;
            Ok(sum.checked_add(allocated).ok_or("E_LIMIT: retained calibrated raster settings")?)
        })
    }
}
fn same_rendered_inspection(source:&Value,wire:&Value,expected:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for key in ["camera","lighting","background","lightingAuthority"]{
        let left=crate::native_program::value_bytes(&source[key],b.max_bytes,0)?;
        let right=crate::native_program::value_bytes(&wire[key],b.max_bytes,0)?;
        b.charge(left.checked_add(right).ok_or("E_LIMIT: exact replayed inspection settings")?.div_ceil(8)+1,c)?;
        if source[key]!=expected[key]||wire[key]!=expected[key]{
            return Err("E_BINDING: actual original and reopened renderers did not share the selected inspection settings".into());
        }
    }
    Ok(())
}
fn pair(source:&SceneRaster,portable:&crate::scene_asset::NativeRendered,profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let face_rows=rows(&source.metadata["faces"])?;
        let a=SurfaceOwners::read(face_rows.len(),|i|{
            let row=&face_rows[i];
            Ok((u32::try_from(extent(&row["first"])?)?,extent(&row["count"])?,extent(&row["node"])?,
                row["component"].as_str().ok_or("E_BINDING: actual original rendered component identity")?))
        },b,c)?;
        let z=SurfaceOwners::read(portable.rendered_surface_count(),|i|portable.rendered_surface(i)
            .ok_or_else(||"E_BINDING: actual decoded rendered component identity".into()),b,c)?;
        compare(source,portable.rgba(),portable.depth(),portable.face_ids(),portable.front_fragment_opacity(),profile,Some((&a,&z)),b,c)
    })
}

fn material_response(target:&Target<'_>,original:&SceneRaster,decoded:&crate::scene_asset::NativeRendered,
    original_lit:&[OriginalLitProbe],wire_lit:&[LitWireProbe],profile:&Limits,minimum:usize,maximum_mask:usize,
    limits:MaterialResponseLimits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let area=usize::try_from(u64::from(profile.width)*u64::from(profile.height))?;
    if original_lit.len()!=area||wire_lit.len()!=area||original.face_ids.len()!=area||decoded.face_ids().len()!=area{
        return Err("E_INTEGRITY: complete retained material-intervention probe extent".into());
    }
    let original_face=source_id(target,original,b,c)?;
    let wire_faces=child_ids(target,decoded,b,c)?;
    let mut native_hash=PixelWitness::new(b"original-with-target-normal-map-bypassed",profile.width,profile.height);
    let mut wire_hash=PixelWitness::new(b"reopened-glb-with-target-normal-map-bypassed",profile.width,profile.height);
    let(mut coverage,mut mask_mismatch,mut common,mut worst)=(0usize,0usize,0usize,0u16);
    for (i,(a,z)) in original_lit.iter().zip(wire_lit).enumerate(){
        b.charge(48,c)?;
        let x=probe(original,original_face,i);
        let wire_face=decoded.face_ids()[i];let y=wire_faces.contains(&wire_face);
        let original_opacity=original.front_fragment_opacity[i];let wire_opacity=decoded.front_fragment_opacity()[i];
        if a.geometry.inside!=x.inside||x.inside&&(a.geometry.depth.to_bits()!=x.depth.to_bits()||a.opacity!=original_opacity)||
            (z.face!=u32::MAX)!=y||y&&(z.face!=wire_face||z.depth.to_bits()!=decoded.depth()[i].to_bits()||z.opacity!=wire_opacity){
            return Err("E_EVIDENCE: isolated normal-map bypass changed a protected draw, coverage, depth or opacity".into());
        }
        let source=&original.rgba[i*4..i*4+4];let wire=&decoded.rgba()[i*4..i*4+4];
        if x.inside{native_hash.observe(i,original_face,source,x.depth,original_opacity,b,c)?;}
        if y{wire_hash.observe(i,wire_face,wire,decoded.depth()[i],wire_opacity,b,c)?;}
        mask_mismatch+=usize::from(x.inside!=y);
        if x.inside&&y{
            coverage+=1;
            let mut meaningful=false;
            for k in 0..3{
                let first=i16::from(a.geometry.color[k])-i16::from(source[k]);
                let second=i16::from(z.color[k])-i16::from(wire[k]);
                worst=worst.max(first.abs_diff(second));
                meaningful|=first.unsigned_abs()>u16::from(profile.maximum_color)&&
                    second.unsigned_abs()>u16::from(profile.maximum_color)&&first.signum()==second.signum();
            }
            // The protected fragment itself must account for the response,
            // not a second map-bearing layer visible through a translucent one.
            common+=usize::from(meaningful&&original_opacity==255&&wire_opacity==255);
        }
    }
    let mut parity=pair(original,decoded,profile,b,c)?;
    if parity["matched"]!=true||coverage<minimum||mask_mismatch>maximum_mask||common<limits.minimum||worst>limits.maximum_signed_error{
        return Err(format!("E_EVIDENCE: isolated normal-map bypass disagrees or leaves too little observed tangent response: joint {coverage}, mask {mask_mismatch}, common {common}, response delta {worst}").into());
    }
    parity["jointProtectedPixels"]=json!(coverage);
    parity["protectedMaskMismatchPixels"]=json!(mask_mismatch);
    Ok(json!({"materialSlot":target.material_slot,
        "originalWithoutTargetNormalMapPixelsSha256":native_hash.finish(),
        "reopenedWithoutTargetNormalMapPixelsSha256":wire_hash.finish(),
        "commonNormalMapResponsePixels":common,"maximumObservedSignedRgbResponseDelta8Bit":worst,
        "bypassParity":parity}))
}

fn motion_witness(source:&SceneRaster,face:u32,baseline:&mut Vec<Probe>,profile:&Limits,
    b:&mut Budget,c:&AtomicBool)->Result<(usize,String)>{
    let count=usize::try_from(u64::from(profile.width)*u64::from(profile.height))?;
    let seed=baseline.is_empty();
    if source.face_ids.len()!=count||source.depth.len()!=count||source.front_fragment_opacity.len()!=count||
        source.rgba.len()!=count.checked_mul(4).ok_or("E_LIMIT: exact fixed inspection RGBA extent")?||
        (!seed&&baseline.len()!=count){
        return Err("E_INTEGRITY: original fixed inspection motion witness extent".into());
    }
    let mut id=PixelWitness::new(b"original-at-fixed-inspection",profile.width,profile.height);let mut changed=0;
    for i in 0..source.face_ids.len(){
        b.charge(16,c)?;
        let here=probe(source,face,i);
        if here.inside{id.observe(i,face,&source.rgba[i*4..i*4+4],here.depth,source.front_fragment_opacity[i],b,c)?;}
        if seed{baseline.push(here);}else{
            let then=baseline[i];
            // Neither animated pigment nor a time-changing inspection
            // can stand in for observed change in the protected geometry.
            changed+=usize::from(here.inside!=then.inside||here.inside&&then.inside&&
                (f64::from(here.depth)-f64::from(then.depth)).abs()>profile.maximum_depth);
        }
    }
    Ok((changed,id.finish()))
}

pub(crate) fn observe_surface(original:&Value,revised:&Value,decoded:&Value,structure:&Value,request:&Value,
    archive:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let rechecking=!archive.is_null();
    if rechecking&&!matches!(archive["schema"].as_str(),Some("asterion.native-protected-lit-refinement-witness/1"|
        "asterion.native-protected-lit-refinement-witness/2"|"asterion.native-protected-lit-refinement-witness/3")){
        return Err("E_TYPE: typed archived protected raster witness".into());
    }
    let request=if request.is_null()&&rechecking{&archive["probeRequest"]}else{request};
    let (trajectory,material_probe)=match request["schema"].as_str(){
        Some("asterion.native-protected-lit-refinement-raster/1")=>(false,false),
        Some("asterion.native-protected-lit-refinement-raster/2")=>(true,false),
        Some("asterion.native-protected-lit-refinement-raster/3")=>(true,true),
        _=>return Err("E_TYPE: typed protected lit E03 raster observation".into()),
    };
    let witness_schema=if material_probe{"asterion.native-protected-lit-refinement-witness/3"}
        else if trajectory{"asterion.native-protected-lit-refinement-witness/2"}
        else{"asterion.native-protected-lit-refinement-witness/1"};
    if rechecking&&archive["schema"]!=witness_schema{
        return Err("E_TYPE: probe request and archived protected witness version differ".into());
    }
    let profile=Limits::from(&request["pairLimits"])?;
    let minimum=extent(&request["minimumProtectedPixelsPerSample"])?;
    let maximum_mask=extent(&request["maximumProtectedMaskMismatchPixels"])?;
    let minimum_change=extent(&request["minimumChangedProtectedPixels"])?;
    let minimum_light=extent(&request["minimumDirectionalResponsePixels"])?;
    let area=usize::try_from(u64::from(profile.width)*u64::from(profile.height))?;
    if !profile.require_all||!profile.require_component||minimum==0||minimum>area||maximum_mask>profile.maximum_mismatch||
        minimum_change==0||minimum_change>area||minimum_light==0||minimum_light>area{
        return Err("E_SCOPE: explicit verified protected coverage, motion, and lighting tolerances".into());
    }
    let material_limits=if material_probe{
        let minimum=extent(&request["minimumNormalMapResponsePixels"])?;
        let maximum_signed_error=u16::try_from(extent(&request["maximumNormalMapResponseDelta8Bit"])?)?;
        if minimum==0||minimum>area||maximum_signed_error>u16::from(profile.maximum_color)*2{
            return Err("E_SCOPE: explicit meaningful protected normal response and signed per-channel difference bounds".into());
        }
        Some(MaterialResponseLimits{minimum,maximum_signed_error})
    }else{
        if request.get("minimumNormalMapResponsePixels").is_some()||request.get("maximumNormalMapResponseDelta8Bit").is_some(){
            return Err("E_SCOPE: material response requires its typed raster v3 rather than an ignored tolerance".into());
        }
        None
    };
    let samples=rows(&request["samples"])?;
    if !(3..=16).contains(&samples.len()){
        return Err("E_SCOPE: three through sixteen exact protected raster probe times".into());
    }
    if trajectory&&(request.get("camera").is_some()||request.get("lighting").is_some()||request.get("background").is_some()){
        return Err("E_SCOPE: a signed inspection path cannot also supply ambiguous fixed settings".into());
    }
    let fixed=Inspection::read(if trajectory{&samples[0]}else{request})?;
    if trajectory&&(Clock(time(&samples[0]["time"])?)!=Clock((0,1))||
        Clock(time(&samples[samples.len()-1]["time"])?)!=Clock(time(&original["timeline"]["duration"])?)){
        return Err("E_CLOCK: signed inspection trajectory requires actual origin and complete duration probes".into());
    }
    let result=b.with_live_scope(|b|->Result<Value>{
        let (request_memory,request_bytes)=crate::native_program::canonical_extent(request,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(request_bytes.checked_mul(2).ok_or("E_LIMIT: exact replayable protected raster request work")?,c)?;
        b.reserve(request_memory.checked_add(8192).ok_or("E_LIMIT: retained protected raster proof request and format")?)?;
        let request_digest=crate::operative::digest("E03/protected-lit-refinement-probe-request",request)?;
        if rechecking{
            let archive_bytes=crate::native_program::value_bytes(archive,b.max_bytes,0)?;
            b.charge(archive_bytes.div_ceil(8)+1,c)?;
            if archive["probeRequestDigest"].as_str()!=Some(request_digest.as_str())||archive["probeRequest"]!=*request||
                archive["actualPortableSha256"]!=decoded["sourceSha256"]||
                archive["poseWitnesses"].as_array().is_none_or(|poses|poses.len()!=samples.len()){
                return Err("E_BINDING: archived protected witness has a different request or conventional artifact".into());
            }
        }
        let target=target(original,revised,decoded,structure,&request["target"],b,c)?;
        let raw=rows(&decoded["nativeBytes"]["nativeBytes"])?;
        b.reserve(u64::try_from(raw.len())?)?;let mut glb=Vec::new();glb.try_reserve_exact(raw.len())?;
        for item in raw{b.charge(1,c)?;glb.push(u8::try_from(extent(item)?)?);}
        let mut view_bytes=fixed.bytes(b)?;
        if trajectory{for sample in samples{
            b.charge(64,c)?;
            if sample.as_object().is_none_or(|row|row.len()!=4||!row.contains_key("time")){
                return Err("E_SCOPE: each inspection probe owns exactly one time, camera, lighting and background".into());
            }
            view_bytes=view_bytes.max(Inspection::read(sample)?.bytes(b)?);
        }}
        if trajectory{
            let retained=view_bytes.checked_mul(4).and_then(|n|n.checked_add(if material_probe{12288}else{8192}))
                .and_then(|n|n.checked_mul(u64::try_from(samples.len()).ok()?))
                .ok_or("E_LIMIT: retained actual inspection and counterfactual evidence per pose")?;
            b.reserve(retained)?;
        }
        let settings_scratch=view_bytes.checked_mul(if trajectory{9}else{4})
            .ok_or("E_LIMIT: simultaneously live calibrated raster settings")?;
        let paired_control_memory=if trajectory{
            u64::try_from(area)?.checked_mul(u64::try_from(std::mem::size_of::<LitWireProbe>())?)
                .ok_or("E_LIMIT: retained lit GLB samples before reopening unlit intervention")?
        }else{0};
        let original_control_memory=if material_probe{u64::try_from(area)?
            .checked_mul(u64::try_from(std::mem::size_of::<OriginalLitProbe>())?)
            .ok_or("E_LIMIT: retained original protected normal-map response samples")?}else{0};
        let base_memory=u64::try_from(area)?.checked_mul(32).and_then(|v|v.checked_add(65536))
            .and_then(|v|v.checked_add(settings_scratch)).and_then(|v|v.checked_add(paired_control_memory))
            .and_then(|v|v.checked_add(original_control_memory))
            .ok_or("E_LIMIT: simultaneously live protected raster, baseline and observations")?;
        let source_parts=u64::try_from(rows(&original["components"])?.len())?;
        let wire_parts=u64::try_from(rows(&decoded["parts"])?.len())?;
        let observers=source_parts.checked_add(wire_parts).and_then(|v|v.checked_mul(192))
            .ok_or("E_LIMIT: component observer workspace outside render pool")?;
        let pool=u64::try_from(profile.budget.decoded_bytes)?.min(b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(observers));
        let per_renderer=usize::try_from(pool.checked_sub(base_memory).ok_or("E_RESOURCE_EXHAUSTED: protected raster live peak")?/2)?;
        if per_renderer==0{return Err("E_RESOURCE_EXHAUSTED: both source and GLB render workspaces".into());}
        b.reserve(pool)?;
        let rendering=|b:&Budget|->crate::scene_asset::RenderBudget{
            let mut limits=profile.budget.clone();limits.decoded_bytes=per_renderer;
            limits.fragment_work=limits.fragment_work.min(b.max_work.saturating_sub(b.work));limits
        };
        let preparation=Cell::new(0);
        let conventional=NativeAsset::load_observed(&glb,&Value::Null,json!({"source":"reopened actual lit refinement"}),
            &rendering(b),c,&preparation);
        b.charge(preparation.get(),c)?;let conventional=conventional?;
        if conventional.describe()["binary"]["sha256"]!=decoded["sourceSha256"]||
            conventional.describe()["animation"]["clips"].as_array().is_none_or(|clips|clips.len()!=1){
            return Err("E_BINDING: exact structurally verified GLB bytes and its actual single animated clip".into());
        }
        let start=conventional.describe()["animation"]["clips"][0]["start"].as_f64().ok_or("E_CLOCK: decoded clip start")?;
        let end=conventional.describe()["animation"]["clips"][0]["end"].as_f64().ok_or("E_CLOCK: decoded clip end")?;
        let resolve=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_DEPENDENCY: visual proof needs admitted inline original texture bytes".into())};
        let native_render=|view:&Value,normal_control:bool,b:&mut Budget|->Result<SceneRaster>{
            let mut work=0;
            let source=if normal_control{
                crate::scene_asset::rasterize_native_scene_normal_control(original,view,profile.width,profile.height,
                    &rendering(b),&resolve,c,&mut work,target.material_slot)
            }else{
                crate::scene_asset::rasterize_native_scene_observed(original,view,profile.width,profile.height,
                    &rendering(b),&resolve,c,&mut work)
            };
            b.charge(work,c)?;source
        };
        let mut baseline=Vec::new();baseline.try_reserve_exact(area)?;
        let mut lit_source=Vec::new();if material_probe{lit_source.try_reserve_exact(area)?;}
        let mut lit_wire=Vec::new();if trajectory{lit_wire.try_reserve_exact(area)?;}
        let mut receipts=Vec::new();receipts.try_reserve_exact(samples.len())?;
        let mut poses=Vec::new();poses.try_reserve_exact(samples.len())?;
        let (mut previous,mut previous_wire)=(None,None);
        let (mut most_changed,mut most_responded)=(0usize,0usize);
        let mut interior=false;
        let mut source_digest=Value::Null;
        let mut fixed_effective:Option<Value>=None;
        let(mut camera_changed,mut light_changed)=(false,false);
        for (pose_index,sample) in samples.iter().enumerate(){
            b.charge(view_bytes.div_ceil(4).checked_add(128).ok_or("E_LIMIT: calibrated raster work")?,c)?;
            let clock=if trajectory{&sample["time"]}else{sample};
            let inspection=if trajectory{Inspection::read(sample)?}else{fixed};
            let exact=time(clock)?;let key=Clock(exact);
            if previous.is_some_and(|p|p>=key){return Err("E_CLOCK: strictly increasing exact protected raster samples".into());}
            let seconds=exact.0 as f64/exact.1 as f64;let wire=seconds as f32;
            let shift=clock_shift(clock,exact,wire,b,c)?.ok_or("E_CLOCK: bounded protected source clock projection")?;
            if previous_wire.is_some_and(|p|p>=wire)||shift>profile.maximum_clock_shift||f64::from(wire)<start||f64::from(wire)>end{
                return Err("E_CLOCK: a protected probe lies outside the actual clip or exceeds its signed clock projection bound".into());
            }
            previous=Some(key);previous_wire=Some(wire);interior|=f64::from(wire)>start&&f64::from(wire)<end;
            let settings=inspection.settings(seconds);
            let source=native_render(&settings,false,b)?;
            let old=source_id(&target,&source,b,c)?;
            if source_digest.is_null(){
                source_digest=source.metadata["source"].clone();
                if !source_digest.is_string(){return Err("E_BINDING: actual pinned native raster source digest".into());}
                if rechecking&&archive["actualOriginalRasterSourceDigest"]!=source_digest{
                    return Err("E_BINDING: archived protected witness has a different actual original raster source".into());
                }
            }else if source.metadata["source"]!=source_digest{
                return Err("E_BINDING: actual native raster comparison source changed".into());
            }
            let mut wire_settings=settings.clone();wire_settings["time"]=json!(wire);
            let config=NativeView::from_value(&wire_settings)?;
            let mut work=0;
            let portable_fragment_budget=if trajectory{
                u64::try_from(config.lighting.directional.len())?.checked_mul(128).and_then(|n|n.checked_add(512))
                    .ok_or("E_LIMIT: per-fragment reopened inspection light work")?
            }else{512};
            let portable=conventional.render_observed(profile.width,profile.height,&config,&rendering(b),c,portable_fragment_budget,&mut work);
            b.charge(work,c)?;let portable=portable?;
            let children=child_ids(&target,&portable,b,c)?;
            let mut paired=pair(&source,&portable,&profile,b,c)?;
            let effective=if trajectory{Some(config.value())}else{None};
            let mut same_as_control=true;
            if let Some(view)=&effective{
                same_rendered_inspection(&source.metadata["view"],&portable.view(),view,b,c)?;
                if let Some(first)=&fixed_effective{
                    camera_changed|=view["camera"]!=first["camera"];
                    light_changed|=view["lighting"]!=first["lighting"];
                    same_as_control=view["camera"]==first["camera"]&&view["lighting"]==first["lighting"]&&view["background"]==first["background"];
                }else{fixed_effective=Some(view.clone());}
            }
            let (mut joint,mut wrong,mut changed)=(0,0,0);
            let seed=baseline.is_empty();
            lit_wire.clear();lit_source.clear();
            let mut original_pixels=PixelWitness::new(b"original",profile.width,profile.height);
            let mut conventional_pixels=PixelWitness::new(b"reopened-glb",profile.width,profile.height);
            for i in 0..area{
                b.charge(16,c)?;
                let here=probe(&source,old,i);let actual=portable.face_ids()[i];let there=children.contains(&actual);
                if here.inside{
                    original_pixels.observe(i,old,&source.rgba[i*4..i*4+4],here.depth,source.front_fragment_opacity[i],b,c)?;
                }
                if there{
                    conventional_pixels.observe(i,actual,&portable.rgba()[i*4..i*4+4],portable.depth()[i],
                        portable.front_fragment_opacity()[i],b,c)?;
                }
                wrong+=usize::from(here.inside!=there);joint+=usize::from(here.inside&&there);
                if trajectory{lit_wire.push(LitWireProbe::new(&portable,i,actual,there));}
                if material_probe{lit_source.push(OriginalLitProbe{geometry:here,opacity:source.front_fragment_opacity[i]});}
                if !trajectory{
                    if seed{baseline.push(here);}else{
                        let then=baseline[i];
                        changed+=usize::from(here.inside!=then.inside||here.inside&&then.inside&&(
                            color_delta(here,then)>profile.maximum_color||
                            (f64::from(here.depth)-f64::from(then.depth)).abs()>profile.maximum_depth));
                    }
                }
            }
            if paired["matched"]!=true||joint<minimum||wrong>maximum_mask{
                return Err(format!("E_EVIDENCE: lit protected raster differs or lacks target coverage at {seconds}s (target {joint}, mismatched {wrong}): {paired}").into());
            }
            drop(portable); // the dark control shares the second renderer allowance
            let mut dark_settings=settings;dark_settings["lighting"]["directional"]=json!([]);
            let dark=native_render(&dark_settings,false,b)?;let dark_id=source_id(&target,&dark,b,c)?;
            let mut responded=0;
            let mut dark_pixels=PixelWitness::new(b"original-without-directional",profile.width,profile.height);
            for i in 0..area{
                b.charge(12,c)?;
                let a=probe(&source,old,i);let z=probe(&dark,dark_id,i);
                if z.inside{
                    dark_pixels.observe(i,dark_id,&dark.rgba[i*4..i*4+4],z.depth,dark.front_fragment_opacity[i],b,c)?;
                }
                if trajectory{
                    if a.inside!=z.inside||a.inside&&(a.depth.to_bits()!=z.depth.to_bits()||
                        source.front_fragment_opacity[i]!=dark.front_fragment_opacity[i]){
                        return Err("E_EVIDENCE: directional intervention changed original protected coverage, depth or opacity".into());
                    }
                    if a.inside{
                        lit_wire[i].original_response=std::array::from_fn(|channel|i16::from(a.color[channel])-i16::from(z.color[channel]));
                    }
                }
                if a.inside&&z.inside&&color_delta(a,z)>profile.maximum_color{responded+=1;}
            }
            most_responded=most_responded.max(responded);
            let mut observed=json!({"exactSourceTime":clock,"actualGlbTimeSeconds":wire,"originalFaceId":old,
                "actualChildFaceIds":children,"originalProtectedPixelsSha256":original_pixels.finish(),
                "reopenedProtectedPixelsSha256":conventional_pixels.finish(),
                "originalNoDirectionalPixelsSha256":dark_pixels.finish(),"directionalResponsePixels":responded});
            if let Some(effective)=effective{
                if responded<minimum_light{
                    return Err("E_EVIDENCE: each changing inspection probe needs an actual original directional-light intervention".into());
                }
                // Compare native/GLB without the directional lights at the
                // very same exact pose. Matching the lit frame alone could
                // conceal distinct pigment/emission or light response.
                let can_reuse=if same_as_control{
                    Some(motion_witness(&source,old,&mut baseline,&profile,b,c)?)
                }else{None};
                drop(source);
                dark_settings["time"]=json!(wire);
                let dark_config=NativeView::from_value(&dark_settings)?;
                let mut work=0;
                let decoded_dark=conventional.render_observed(profile.width,profile.height,&dark_config,&rendering(b),c,512,&mut work);
                b.charge(work,c)?;let decoded_dark=decoded_dark?;
                let dark_children=child_ids(&target,&decoded_dark,b,c)?;
                same_rendered_inspection(&dark.metadata["view"],&decoded_dark.view(),&dark_config.value(),b,c)?;
                let mut dark_pair=pair(&dark,&decoded_dark,&profile,b,c)?;
                let(mut dark_joint,mut dark_mismatch,mut shared_response)=(0usize,0usize,0usize);
                let mut decoded_dark_pixels=PixelWitness::new(b"reopened-glb-without-directional",profile.width,profile.height);
                for i in 0..area{
                    b.charge(16,c)?;
                    let first=dark.face_ids[i]==dark_id;
                    let face=decoded_dark.face_ids()[i];let second=dark_children.contains(&face);
                    dark_joint+=usize::from(first&&second);dark_mismatch+=usize::from(first!=second);
                    let lit=lit_wire[i];
                    if (lit.face!=u32::MAX)!=second||second&&(lit.face!=face||
                        lit.depth.to_bits()!=decoded_dark.depth()[i].to_bits()||lit.opacity!=decoded_dark.front_fragment_opacity()[i]){
                        return Err("E_EVIDENCE: directional intervention changed reopened GLB protected face, depth or opacity".into());
                    }
                    if second{
                        let channels=&decoded_dark.rgba()[i*4..i*4+4];
                        decoded_dark_pixels.observe(i,face,channels,decoded_dark.depth()[i],
                            decoded_dark.front_fragment_opacity()[i],b,c)?;
                        if first&&lit.same_light_intervention(&channels[..3],profile.maximum_color){shared_response+=1;}
                    }
                }
                if dark_pair["matched"]!=true||dark_joint<minimum||dark_mismatch>maximum_mask{
                    return Err("E_EVIDENCE: protected GLB disagrees in the actual no-directional control".into());
                }
                if shared_response<minimum_light{
                    return Err("E_EVIDENCE: the original and reopened GLB need a common actual directional response on the same protected samples".into());
                }
                drop(decoded_dark);drop(dark);
                let (fixed_change,fixed_hash)=if let Some(cached)=can_reuse{cached}else{
                    let fixed_pose=native_render(&fixed.settings(seconds),false,b)?;
                    let fixed_face=source_id(&target,&fixed_pose,b,c)?;
                    motion_witness(&fixed_pose,fixed_face,&mut baseline,&profile,b,c)?
                };
                changed=fixed_change;
                dark_pair["jointProtectedPixels"]=json!(dark_joint);
                dark_pair["protectedMaskMismatchPixels"]=json!(dark_mismatch);
                observed["actualCamera"]=effective["camera"].clone();
                observed["actualLighting"]=effective["lighting"].clone();
                observed["actualBackground"]=effective["background"].clone();
                observed["originalFixedInspectionPixelsSha256"]=json!(fixed_hash);
                observed["fixedInspectionChangedProtectedPixels"]=json!(fixed_change);
                observed["reopenedNoDirectionalPixelsSha256"]=json!(decoded_dark_pixels.finish());
                observed["commonDirectionalResponsePixels"]=json!(shared_response);
                observed["noDirectionalParity"]=dark_pair;
                if let Some(limits)=material_limits{
                    // Change the real posed tangent-map lookup, not any
                    // camera, clock, authored material bytes or illumination.
                    let original_control=native_render(&inspection.settings(seconds),true,b)?;
                    let view=config.clone().without_observed_normal_map(target.material_slot);
                    let mut work=0;
                    let wire_control=conventional.render_observed(profile.width,profile.height,&view,&rendering(b),c,
                        portable_fragment_budget,&mut work);
                    b.charge(work,c)?;let wire_control=wire_control?;
                    same_rendered_inspection(&original_control.metadata["view"],&wire_control.view(),&view.value(),b,c)?;
                    if original_control.metadata["source"]!=source_digest||
                        original_control.metadata["view"]["observerDisabledNormalMapSlot"]!=target.material_slot||
                        wire_control.view()["observerDisabledNormalMapSlot"]!=target.material_slot{
                        return Err("E_BINDING: both independently posed controls must isolate the actual target material slot".into());
                    }
                    observed["normalMapIntervention"]=material_response(&target,&original_control,&wire_control,&lit_source,&lit_wire,
                        &profile,minimum,maximum_mask,limits,b,c)?;
                }
            }
            most_changed=most_changed.max(changed);
            if rechecking&&archive["poseWitnesses"][pose_index]!=observed{
                return Err(format!("E_EVIDENCE: re-rendered protected pose differs from the archived witness at {seconds}s").into());
            }
            poses.push(observed);
            paired["exactSourceTime"]=clock.clone();paired["actualGlbTimeSeconds"]=json!(wire);
            paired["clockProjectionUpperSeconds"]=json!(shift);
            paired["jointProtectedPixels"]=json!(joint);paired["protectedMaskMismatchPixels"]=json!(wrong);
            receipts.push(paired);
        }
        if trajectory&&!camera_changed&&!light_changed{
            return Err("E_EVIDENCE: signed path did not actually change the admitted camera or lighting".into());
        }
        if !interior||most_changed<minimum_change||most_responded<minimum_light{
            return Err("E_EVIDENCE: actual time-changing, visibly lit protected interior patch was not observed".into());
        }
        let witness=json!({"schema":witness_schema,
            "requestedComponent":target.name,"requestedSourceFace":target.source_face,
            "probeRequest":request,"probeRequestDigest":request_digest,"actualOriginalRasterSourceDigest":source_digest,
            "actualPortableSha256":decoded["sourceSha256"],"poseWitnesses":poses,
            "sampleOrder":"row-major sparse records: ordinal u64, face u32, RGBA8, depth f32 bits, opacity u8; little endian",
            "guarantee":"exact replay comparison on the same renderer semantics; not perceptual or cross-viewer qualification"});
        if rechecking&&*archive!=witness{
            return Err("E_EVIDENCE: re-rendered protected poses differ from the actual archived witness".into());
        }
        let mut report=json!({"state":"sampled-lit-decoded-refinement-agreement","sourceFace":target.source_face,"component":target.name,
            "actualOriginalRasterSourceDigest":source_digest,
            "actualPortableSha256":decoded["sourceSha256"],"samples":receipts,"maximumObservedChangedProtectedPixels":most_changed,
            "maximumObservedDirectionalResponsePixels":most_responded,"sameExplicitInspectionView":true,
            "replayWitness":witness,"verifiedAgainstArchivedWitness":rechecking,
            "continuousPixelEquivalence":false,"crossViewerEquivalence":false,"empiricalAcceptance":"deferred"});
        if trajectory{
            report["actualCameraVariedAcrossProbes"]=json!(camera_changed);
            report["actualLightingVariedAcrossProbes"]=json!(light_changed);
            report["motionObservedUnderFixedInspection"]=json!(true);
            report["sampledNoDirectionalParity"]=json!(true);
            if material_probe{report["sampledProtectedNormalMapIntervention"]=json!(true);}
        }
        Ok(report)
    })?;
    let size=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(size.div_ceil(16)+1,c)?;b.reserve(size)?;Ok(result)
}
