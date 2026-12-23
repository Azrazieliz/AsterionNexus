//! Independently registered controlled highlights fit actual passive ideal
//! mirror RGB throughput. Actual world reflected rays select independently
//! calibrated emitted hemispheres, not a baked image or GGX-zero fallback.
use super::{directional_shadow,json,position,vector3,NativeAsset,NativeView,RenderBudget,Result,Value};
use crate::{native_geometry::{Bvh,Interval,Point,Ray},owned_inference::Budget,owned_mechanics::interval::Range};
use std::{cell::Cell,collections::BTreeSet,sync::atomic::AtomicBool};

fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: actual mirror measurements".into())}
fn point(v:&Value)->Result<Point>{Ok(vector3(v)?.map(f64::from))}
fn sub(v:Point,w:Point)->Point{std::array::from_fn(|i|v[i]-w[i])}
fn dot(v:Point,w:Point)->f64{v.into_iter().zip(w).map(|(v,w)|v*w).sum()}
fn norm(v:Point)->f64{v[0].hypot(v[1]).hypot(v[2])}
fn unit(v:Point)->Result<Point>{let length=norm(v);if length<=1e-9||!length.is_finite(){return Err("E_GEOMETRY: finite measured mirror ray".into());}Ok(v.map(|v|v/length))}
fn cross(v:Point,w:Point)->Point{[v[1]*w[2]-v[2]*w[1],v[2]*w[0]-v[0]*w[2],v[0]*w[1]-v[1]*w[0]]}
fn rgb(v:&Value)->Result<Point>{let v=point(v)?;if v.iter().any(|v|*v<0.||*v>1e6){return Err("E_RANGE: exact finite scene-linear optical meter channel".into());}Ok(v)}
fn name(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or_else(||"E_EVIDENCE: exact source mirror identity".into())}
const METER_FIELDS:[&str;15]=["schema","frame","component","measurementLaw","unclipped","calibrationSha256",
    "partition","surfaceProbeWorldMetres","cameraOriginWorldMetres","maximumProbeRegistrationErrorMetres",
    "registeredReflectedDirectionToMeteredEnvironment","maximumAngularRegistrationChordError","environmentPartitionAxis",
    "positiveHemisphereLinearRgb","negativeHemisphereLinearRgb"];
struct Capture{
    evidence:Value,witness:Value,fit:bool,direction:Point,receiver:usize,pane:usize,local_face:usize,
    point:Point,out:Point,normal:Point,
    incident:Point,metered:[Range;3],lighting:Value,
}
fn sha(v:&Value)->Result<&str>{
    let s=name(v)?;
    if s.len()!=64||!s.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)){
        return Err("E_EVIDENCE: original independently metered reflection SHA-256".into());
    }
    Ok(s)
}
fn read(raw:&Value,geometry:&Geometry<'_>,b:&mut Budget,c:&AtomicBool)->Result<Capture>{
    b.with_live_scope(|b|{
        if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual original mirror radiometry bytes".into());}
        let (v,sha)=super::volume_acquisition::parse_original(raw,b,c)?;
        b.reserve(crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let pin=&raw["resourcePin"];
        if raw["sha256"]!=sha.as_str()||pin["sha256"]!=sha.as_str(){
            return Err("E_EVIDENCE: exact original mirror radiometry bytes and resource digest".into());
        }
        observe(&v,pin,geometry,b,c)
    })
}
fn observe(v:&Value,pin:&Value,geometry:&Geometry<'_>,b:&mut Budget,c:&AtomicBool)->Result<Capture>{
    b.charge(96,c)?;
    if v["schema"]!="asterion.e03-isolated-ideal-mirror-radiance-original/1"||v["frame"]!=geometry.frame||
        v["measurementLaw"]!="absolute-linear-single-delta-reflection-no-other-radiance"||v["unclipped"]!=true{
        return Err("E_EVIDENCE: exact registered mirror original scope and calibration".into());
    }
    for key in ["namespace","revision","object"]{name(&pin[key])?;}
    sha(&pin["sha256"])?;
    let cal=sha(&v["calibrationSha256"])?;
    let fit=match v["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Err("E_EVIDENCE: separate original mirror meter strata".into())};
    let selected=point(&v["surfaceProbeWorldMetres"])?;let eye=point(&v["cameraOriginWorldMetres"])?;
    let ray=Ray{origin:eye,direction:unit(sub(selected,eye))?};
    let hit=geometry.tree.closest(ray,Interval::open(0.,f64::INFINITY),&[],b,c)?
        .ok_or("E_BINDING: actual mirror original does not see the selected native pane")?;
    let accuracy=v["maximumProbeRegistrationErrorMetres"].as_f64().filter(|v|*v>0.&&*v<=0.001)
        .ok_or("E_EVIDENCE: calibrated original mirror probe position uncertainty")?;
    let pane=geometry.face_ends.partition_point(|end|*end<=hit.index);
    let local_face=hit.index-if pane==0{0}else{geometry.face_ends[pane-1]};
    if geometry.parts.get(pane).is_none_or(|part|v["component"]!=part["id"])||
        norm(sub(hit.position,selected))>accuracy||hit.barycentric_bounds.iter().any(|v|v[0]<=0.005){
        return Err("E_BINDING: original mirror measurement must hit the exact interior face of the native surface".into());
    }
    let [a,z,q]=geometry.faces[hit.index];let n=unit(cross(sub(z,a),sub(q,a)))?;
    let out=ray.direction.map(|v|-v);
    let cosine=dot(n,out);
    if cosine<=0.05{return Err("E_EVIDENCE: actual reflective front face, not a grazing ambiguity".into());}
    let reflected=unit(std::array::from_fn(|k|2.*cosine*n[k]-out[k]))?;
    let known=point(&v["registeredReflectedDirectionToMeteredEnvironment"])?;
    let angular=v["maximumAngularRegistrationChordError"].as_f64().filter(|v|*v>0.&&*v<=0.02)
        .ok_or("E_EVIDENCE: calibrated original mirror directional uncertainty")?;
    if (norm(known)-1.).abs()>2e-6||norm(sub(reflected,known))>angular||
        geometry.tree.closest(Ray{origin:hit.position,direction:reflected},Interval::open(0.,f64::INFINITY),&[hit.index],b,c)?.is_some(){
        return Err("E_BINDING: actual reflected camera ray must see its separately measured illumination, not hidden surfaces".into());
    }
    let up=point(&v["environmentPartitionAxis"])?;
    if (norm(up)-1.).abs()>2e-6||dot(up,reflected).abs()<2.*angular+1e-6{
        return Err("E_UNIDENTIFIED: original optical direction does not resolve one independently metered environment side".into());
    }
    let sky=rgb(&v["positiveHemisphereLinearRgb"])?;let ground=rgb(&v["negativeHemisphereLinearRgb"])?;
    let positive=dot(up,reflected)>0.;
    let incident=if positive{sky}else{ground};
    let expected=rgb(&v["reflectedLinearRgb"])?;let error=rgb(&v["maximumReflectedLinearRgbError"])?;
    let mut metered=[Range::exact(0.);3];
    for k in 0..3{
        if incident[k]<=0.||error[k]<=0.||error[k]>incident[k]*0.02{
            return Err("E_EVIDENCE: independent nonzero incident channels and bounded mirror observation error".into());
        }
        metered[k]=Range::exact(expected[k]).add(Range::interval(-error[k],error[k]));
    }
    let light=json!({"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
        "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":2_000_000,
            "maximumIntersectionsPerRay":1,"surfaceBiasMetres":0,"allowIdealMirrorTransport":true,"maximumMirrorBounces":1,
            "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1",
                "worldUp":up,"skyRadiance":sky,"groundRadiance":ground,"samples":4}}});
    // Save only the measurements actually used, with their original
    // immutable resource identity. No original byte arrays or leases.
    let mut meter=serde_json::Map::new();
    for key in METER_FIELDS.into_iter().chain(["reflectedLinearRgb","maximumReflectedLinearRgbError"]){
        meter.insert(key.to_owned(),v[key].clone());
    }
    let resource=json!({"namespace":pin["namespace"],"revision":pin["revision"],"object":pin["object"],"sha256":pin["sha256"]});
    Ok(Capture{evidence:json!({"resource":resource,"calibrationSha256":cal,"reflectedDirection":reflected,
        "meteredEnvironmentSide":if positive{"positive"}else{"negative"}}),witness:json!({"resource":resource,"meter":meter}),
        fit,direction:reflected,receiver:hit.index,pane,local_face,point:hit.position,out,normal:n,incident,metered,lighting:light})
}
pub(super) struct Geometry<'a>{
    parts:&'a [Value],frame:&'a str,face_ends:Vec<usize>,faces:Vec<[Point;3]>,tree:Bvh,
}
impl<'a> Geometry<'a>{
    pub(super) fn new(asset:&'a Value,loaded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let parts=rows(&asset["components"])?;
        let frame=name(&asset["frame"])?;
        if parts.is_empty()||parts.len()!=loaded.asset.instances.len()||asset["lengthUnit"]!="m"||
            !asset["parts"].is_null()||!asset["timeline"].is_null()||loaded.asset.rig.is_some(){
            return Err("E_SCOPE: original mirror calibration needs actual retained static metric geometry".into());
        }
        let length=loaded.asset.instances.iter().try_fold(0usize,|sum,instance|{
            sum.checked_add(instance.geometry.triangles.len()).ok_or("E_LIMIT: entire mirror sightline and reflection scene")
        })?;
        b.reserve((length as u64).checked_mul(96).and_then(|n|n.checked_add((parts.len()as u64).checked_mul(128)?))
            .ok_or("E_LIMIT: independent mirror scene geometry and component incidence")?)?;
        let mut faces=Vec::new();faces.try_reserve_exact(length)?;
        let mut face_ends=Vec::new();face_ends.try_reserve_exact(parts.len())?;
        let mut names=BTreeSet::new();
        for (index,(part,instance)) in parts.iter().zip(&loaded.asset.instances).enumerate(){
            b.charge(96,c)?;
            if instance.mesh!=index||!names.insert(name(&part["id"])?){
                return Err("E_BINDING: original independently named mirror scene components must be unique".into());
            }
            for triangle in &instance.geometry.triangles{
                b.charge(64,c)?;
                faces.push(triangle.map(|v|position(instance.world,instance.geometry.positions[v as usize]).map(f64::from)));
            }
            face_ends.push(faces.len());
        }
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i]),b,c)?;
        Ok(Self{parts,frame,face_ends,faces,tree})
    }
    /// Independent first and last hit checks for source-calibrated effective
    /// optical sheets. Both endpoint meters occupy their actual world
    /// coordinates, so a nearby opaque occluder cannot look like absorption.
    pub(super) fn registered_slab_segment(&self,component:&str,origin:Point,probe:Point,detector:Point,tolerance:f64,
        b:&mut Budget,c:&AtomicBool)->Result<(usize,f64,Point,f64)>{
        let offset=sub(detector,origin);
        let distance=norm(offset);
        let direction=unit(offset)?;
        let ray=Ray{origin,direction};
        let interval=Interval::open(0.,distance);
        let hit=self.tree.closest(ray,interval,&[],b,c)?.ok_or("E_BINDING: original dielectric emitter and receiver do not intersect the native sheet")?;
        let pane=self.face_ends.partition_point(|end|*end<=hit.index);
        if self.parts.get(pane).is_none_or(|part|part["id"]!=component)||norm(sub(hit.position,probe))>tolerance||
            hit.barycentric_bounds.iter().any(|v|v[0]<=0.005){
            return Err("E_BINDING: original meter does not observe the selected dielectric interior face".into());
        }
        if self.tree.closest(ray,interval,&[hit.index],b,c)?.is_some(){
            return Err("E_BINDING: a separately hit surrounding surface prevents independent slab calibration".into());
        }
        let [a,z,q]=self.faces[hit.index];
        let normal=unit(cross(sub(z,a),sub(q,a)))?;
        Ok((pane,dot(normal,direction).abs().min(1.),direction,distance))
    }

}
pub(super) fn load(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<NativeAsset>{
    let mut render=RenderBudget::default();
    render.decoded_bytes=render.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
    render.fragment_work=render.fragment_work.min(b.max_work.saturating_sub(b.work));
    let spent=Cell::new(0);
    b.charge(render.fragment_work,c)?;
    let opened=NativeAsset::from_mesh_resources_observed(asset,json!({}),&render,
        &|_,_,_|Err("E_SCOPE: mirror calibration cannot rely on unscoped original textures".into()),c,&spent);
    b.settle_admitted_work(render.fragment_work,spent.get())?;
    let opened=opened?;b.reserve(opened.resident_bytes()?)?;Ok(opened)
}

pub(super) fn boundary_proof(asset:&Value,loaded:&NativeAsset,pane:usize,b:&mut Budget,c:&AtomicBool)->Result<(String,String)>{
    b.with_live_scope(|b|{
        let parts=rows(&asset["components"])?;
        let mut surfaces=Vec::new();surfaces.try_reserve_exact(parts.len())?;
        for (part,instance) in parts.iter().zip(&loaded.asset.instances){
            let id=name(&part["id"])?;
            b.reserve(1024+id.len()as u64)?;
            b.charge((instance.geometry.positions.len()as u64).checked_add(instance.geometry.triangles.len()as u64)
                .and_then(|n|n.checked_mul(80)).ok_or("E_LIMIT: original mirror scene boundary digest")?,c)?;
            let digest=super::volume_absorption::posed_boundary_digest(instance,c)?;
            surfaces.push(json!({"component":id,"boundary":digest}));
        }
        let surface=name(&surfaces.get(pane).ok_or("E_BINDING: actual calibrated mirror component boundary")?["boundary"])?;
        let surface=surface.to_owned();
        let original=json!({"frame":asset["frame"],"orderedComponentBoundaries":surfaces});
        let extent=crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: calibrated scene boundary serialization")?)?;
        b.charge(extent.div_ceil(8)+64,c)?;
        let scene=crate::operative::digest("e03-original-mirror-scene-boundaries/v1",&original)?;
        Ok((surface,scene))
    })
}

fn passive(a:Range,z:Range)->Result<Range>{
    let v=Range::interval(a.low.max(z.low),a.high.min(z.high));
    if !a.defined||!z.defined||!v.defined{return Err("E_UNACCEPTED: separately metered view rays do not support one passive ideal mirror law".into());}Ok(v)
}
fn fit_enclosures<'a>(captures:&'a [Capture],b:&mut Budget,c:&AtomicBool)->Result<([Range;3],&'a Value)>{
    b.charge((captures.len()as u64).checked_pow(2).and_then(|v|v.checked_mul(16))
        .ok_or("E_LIMIT: independent mirror direction comparison work")?,c)?;
    let fitting=captures.iter().filter(|v|v.fit).collect::<Vec<_>>();
    let withheld=captures.iter().filter(|v|!v.fit).collect::<Vec<_>>();
    if fitting.len()<2||withheld.is_empty()||!fitting.iter().any(|v|fitting.iter().any(|z|dot(v.direction,z.direction)<0.98))||
        withheld.iter().any(|v|fitting.iter().any(|z|dot(v.direction,z.direction)>=0.995)){
        return Err("E_EVIDENCE: actual separate held-out mirror light paths and independent fit orientations".into());
    }
    let mut constrained=[Range::interval(0.,1.);3];
    for fitted in fitting{
        b.charge(128,c)?;
        for (k,value) in constrained.iter_mut().enumerate(){*value=passive(*value,fitted.metered[k].div(Range::exact(fitted.incident[k])))?;}
    }
    if constrained.iter().any(|v|v.high-v.low>0.04){
        return Err("E_UNIDENTIFIED: independently calibrated reflected rays do not constrain actual RGB mirror throughput".into());
    }
    let preview=*withheld.first().ok_or("E_EVIDENCE: separate original mirror preview observation")?;
    Ok((constrained,&preview.lighting))
}

fn replay(live:&NativeAsset,original:&Capture,b:&mut Budget,c:&AtomicBool)->Result<[f32;3]>{
    let pane=live.asset.instances.get(original.pane).ok_or("E_BINDING: actual reopened native mirror")?;
    let actual=b.with_live_scope(|b|{
        let view=NativeView::from_value(&json!({"lighting":original.lighting}))?;
        let policy=view.directional_shadow.ok_or("E_BINDING: actual independent reflected-radiance source")?;
        let grant=b.max_work.saturating_sub(b.work);let mem=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
        let mut work=0;
        b.charge(grant,c)?;
        let observed=(||->Result<_>{
            let mut shadow=directional_shadow::Shadow::new(&live.asset,&view,policy,mem,&mut work,grant,c)?;
            let incident=shadow.mirror(&live.asset,u32::try_from(original.receiver)?,original.point.map(|v|v as f32),
                original.out.map(|v|v as f32),original.normal.map(|v|v as f32),&mut work,grant,c)?;
            let rgb=live.asset.materials[pane.face_material(original.local_face)].mirror_reflectance
                .ok_or("E_BINDING: actual independently reopened native ideal mirror law")?;
            Ok(std::array::from_fn::<_,3,_>(|k|incident[k]*rgb[k]))
        })();
        b.settle_admitted_work(grant,work)?;observed
    })?;
    if actual.into_iter().zip(original.metered).any(|(v,band)|!v.is_finite()||f64::from(v)<band.low||f64::from(v)>band.high){
        return Err("E_UNACCEPTED: actual native reflected-radiance renderer disagrees with a calibrated original".into());
    }
    Ok(actual)
}

fn replay_digest(proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let base=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(base.checked_mul(4).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained mirror metering seal")?)?;
        b.charge(base.div_ceil(8)+64,c)?;
        let mut bound=json!({"schema":proof["schema"],"frame":proof["frame"],"component":proof["component"],
            "surface":proof["worldSurfaceSha256"],"linearRgbMirrorReflectance":proof["linearRgbMirrorReflectance"],
            "compatibleReflectanceEnclosures":proof["compatibleReflectanceEnclosures"],"witnesses":proof["retainedMeteringWitnesses"],
            "preview":proof["renderLighting"]});
        if let Some(scene)=proof.get("sceneOpticalGeometrySha256"){bound["sceneGeometry"]=scene.clone();}
        crate::operative::digest("e03-measured-ideal-mirror-replay/v1",&bound)
    })
}

pub(crate) fn acquire(asset:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let proposed=b.with_live_scope(|b|{
        let inputs=rows(originals)?;
        if !(3..=64).contains(&inputs.len()){return Err("E_LIMIT: exact bounded ordinary original mirror capture inventory".into());}
        b.reserve((inputs.len()as u64).checked_mul(16384).ok_or("E_LIMIT: actual calibrated reflection observations")?)?;
        let captures=b.with_live_scope(|b|{
            let surveyed=load(asset,b,c)?;
            let geometry=Geometry::new(asset,&surveyed,b,c)?;
            let mut captures=Vec::new();let mut ids=BTreeSet::new();let mut cal=BTreeSet::new();
            for raw in inputs{
                let row=read(raw,&geometry,b,c)?;
                if !ids.insert(name(&row.evidence["resource"]["sha256"])?.to_owned())||
                    !cal.insert(name(&row.evidence["calibrationSha256"])?.to_owned()){
                    return Err("E_EVIDENCE: separate raw optical measurements and independently acquired calibration identity".into());
                }
                captures.push(row);
            }
            Ok(captures)
        })?;
        let selected=captures.first().ok_or("E_EVIDENCE: actual measured mirror identity")?.pane;
        if captures.iter().any(|o|o.pane!=selected){
            return Err("E_EVIDENCE: one material authority over the same exactly observed native pane".into());
        }
        let part=&asset["components"][selected];
        let frame=name(&asset["frame"])?;let component=name(&part["id"])?;
        let slot=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: measured native mirror material slot")?)?;
        if !part["faceMaterials"].is_null()||part.get("colors").is_some_and(|v|!v.is_null()&&!v.as_array().is_some_and(Vec::is_empty))||
            rows(&asset["materials"])?.get(slot).is_none_or(|m|m["id"]!="unmeasured-diagnostic-surface"){
            return Err("E_AUTHORITY: cannot replace an actual authored material or override a native mirror pane with competing laws".into());
        }
        let (constrained,preview)=fit_enclosures(&captures,b,c)?;
        let color=constrained.map(|v|(v.low+(v.high-v.low)*0.5)as f32);
        let extent=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_add(8192).ok_or("E_LIMIT: retained measured native mirror material")?)?;
        let mut result=asset.clone();
        let materials=result["materials"].as_array_mut().ok_or("E_TYPE: actual editable mirror material palette")?;
        let slot=materials.len();
        materials.push(json!({"id":"qualified-measured-ideal-mirror","nativeMirrorReflectance":{
            "schema":"asterion.native-ideal-mirror-reflectance/1","linearRGB":color}}));
        result["components"][selected]["material"]=json!(slot);
        let reopened=load(&result,b,c)?;
        let (boundary,scene_geometry)=boundary_proof(&result,&reopened,selected,b,c)?;
        let mut comparisons=Vec::new();
        for original in &captures{
            let actual=replay(&reopened,original,b,c)?;
            let proof_bytes=crate::native_program::value_bytes(&original.evidence,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(proof_bytes.checked_add(1536).ok_or("E_LIMIT: retained original reflection comparison")?)?;
            comparisons.push(json!({"original":original.evidence,"partition":if original.fit{"fit"}else{"heldout"},"actualReflectedLinearRgb":actual}));
        }
        let witness_bytes=captures.iter().try_fold(0u64,|sum,v|->Result<u64>{
            b.charge(96,c)?;
            let n=crate::native_program::value_bytes(&v.witness,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            sum.checked_add(n).ok_or_else(||"E_LIMIT: retained mirror original observation extent".into())
        })?;
        b.reserve(witness_bytes.checked_add(8192).ok_or("E_LIMIT: measured mirror proof")?)?;
        let mut proof=json!({"schema":"asterion.observed-native-ideal-mirror/1","component":component,"frame":frame,
            "linearRgbMirrorReflectance":color,"compatibleReflectanceEnclosures":constrained.map(|v|[v.low,v.high]),
            "actualReflectedRayUsedByRenderer":true,"heldoutUsedForFitting":false,"originalComparisons":comparisons,
            "worldSurfaceSha256":boundary,"sceneOpticalGeometrySha256":scene_geometry,"retainedMeteringWitnesses":captures.iter().map(|v|&v.witness).collect::<Vec<_>>(),
            "renderLighting":preview,"conventionalReadback":"not-claimed-for-native-delta-reflection"});
        proof["sealedReplayDigest"]=json!(replay_digest(&proof,b,c)?);
        b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        result["extras"]["asterionMeasuredIdealMirror"]=proof.clone();
        Ok(json!({"asset":result,"independentObservation":proof}))
    })?;
    b.reserve(crate::native_program::value_bytes(&proposed,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(proposed)
}

/// Fresh independent Save: verify the exact posed mesh and original meter
/// registrations, rebuild every actual reflection ray, and compare the true
/// renderer against original bands rather than cached acquisition samples.
pub(crate) fn verify_saved(asset:&Value,loaded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let proof=&asset["extras"]["asterionMeasuredIdealMirror"];
        let geometry=Geometry::new(asset,loaded,b,c)?;
        let selected=geometry.parts.iter().position(|v|v["id"]==proof["component"])
            .ok_or("E_BINDING: independently enrolled selected mirror absent from saved scene")?;
        let (boundary,scene_geometry)=boundary_proof(asset,loaded,selected,b,c)?;
        let digest=replay_digest(proof,b,c)?;
        if !loaded.asset.description["measuredNativeMirrorPreview"].is_object()||
            proof["schema"]!="asterion.observed-native-ideal-mirror/1"||proof["frame"]!=asset["frame"]||
            proof["worldSurfaceSha256"]!=boundary.as_str()||proof["sealedReplayDigest"]!=digest.as_str()||
            proof.get("sceneOpticalGeometrySha256").map_or(geometry.parts.len()!=1,|v|v!=scene_geometry.as_str())||
            proof["heldoutUsedForFitting"]!=false||proof["actualReflectedRayUsedByRenderer"]!=true||
            proof["conventionalReadback"]!="not-claimed-for-native-delta-reflection"{
            return Err("E_EVIDENCE: exact retained ideal-mirror seal, actual world geometry and native preview law".into());
        }
        let witnesses=rows(&proof["retainedMeteringWitnesses"])?;
        if !(3..=64).contains(&witnesses.len()){return Err("E_LIMIT: bounded retained original reflection witness inventory".into());}
        b.reserve((witnesses.len()as u64).checked_mul(16384).ok_or("E_LIMIT: retained original reflection replay")?)?;
        let mut captures=Vec::new();let mut original_ids=BTreeSet::new();let mut calibration_ids=BTreeSet::new();
        for witness in witnesses{
            if !original_ids.insert(sha(&witness["resource"]["sha256"])?)
                ||!calibration_ids.insert(sha(&witness["meter"]["calibrationSha256"])?){
                return Err("E_EVIDENCE: separate original and calibration identities in reopened mirror".into());
            }
            let original=observe(&witness["meter"],&witness["resource"],&geometry,b,c)?;
            if original.pane!=selected{return Err("E_EVIDENCE: reopened ray does not address the acquired native mirror pane".into());}
            captures.push(original);
        }
        let (bands,lighting)=fit_enclosures(&captures,b,c)?;
        let color=vector3(&proof["linearRgbMirrorReflectance"])?;
        if proof["compatibleReflectanceEnclosures"]!=json!(bands.map(|v|[v.low,v.high]))||proof["renderLighting"]!=*lighting||
            color.into_iter().zip(bands).any(|(v,r)|f64::from(v)<r.low||f64::from(v)>r.high){
            return Err("E_EVIDENCE: reopened native mirror no longer matches independent fit enclosures and held-out lighting".into());
        }
        let heldout=captures.iter().filter(|v|!v.fit).count();
        for row in &captures{replay(loaded,row,b,c)?;}
        Ok(json!({"schema":"asterion.e03-native-saved-ideal-mirror/1","state":"reopened-native-structure-and-original-radiance",
            "mechanism":"isolated-reopened-native-delta-reflection","sealedReplayDigest":digest,"worldSurfaceSha256":boundary,
            "sceneOpticalGeometrySha256":proof.get("sceneOpticalGeometrySha256"),"independentComponentCount":geometry.parts.len(),
            "heldoutOriginalsReopened":heldout,"fitOriginalsReopened":captures.len()-heldout,
            "heldoutUsedForFitting":false,"conventionalExportAvailable":false}))
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn separately_measured_reflected_hemispheres_fit_and_reopen_native_ideal_mirror()->Result<()>{
        let surface=json!({"frame":"world","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":"mirror-pane","material":0,"vertices":[[-2,-1,0],[2,-1,0],[0,3,0]],"triangles":[[0,1,2]]}]});
        let coating=[0.65,0.54,0.82];
        let source=|id:u8,eye:Point,bad:bool|->Result<Value>{
            let reflected=unit([-eye[0],-eye[1],eye[2]])?;
            let sky=[0.8,0.5,0.2];let ground=[0.3,0.7,0.5];
            let incident=if reflected[0]>0.{sky}else{ground};
            let signal=std::array::from_fn::<_,3,_>(|k|coating[k]*incident[k]+if bad{0.1}else{0.});
            let raw=serde_json::to_vec(&json!({"schema":"asterion.e03-isolated-ideal-mirror-radiance-original/1",
                "frame":"world","component":"mirror-pane","partition":if id<3{"fit"}else{"heldout"},
                "calibrationSha256":format!("{id:064x}"),"measurementLaw":"absolute-linear-single-delta-reflection-no-other-radiance",
                "unclipped":true,"surfaceProbeWorldMetres":[0,0,0],"cameraOriginWorldMetres":eye,"maximumProbeRegistrationErrorMetres":0.00001,
                "registeredReflectedDirectionToMeteredEnvironment":reflected,"maximumAngularRegistrationChordError":0.0001,
                "environmentPartitionAxis":[1,0,0],"positiveHemisphereLinearRgb":sky,"negativeHemisphereLinearRgb":ground,
                "reflectedLinearRgb":signal,"maximumReflectedLinearRgbError":vec![0.0001;3]}))?;
            let digest=super::super::hash(&raw);
            Ok(json!({"bytes":{"nativeBytes":raw},"sha256":digest,"resourcePin":{
                "namespace":"mirror-meter","revision":"pinned","object":format!("source-{id}"),"sha256":digest}}))
        };
        let a=source(1,[1.,0.,2.],false)?;let z=source(2,[-1.,0.,2.],false)?;
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,200_000_000);
        let original=source(3,[-0.25,1.2,2.],false)?;
        let fit=acquire(&surface,&json!([a,z,original]),&mut b,&c)?;
        let proof=&fit["independentObservation"];
        assert_eq!(proof["heldoutUsedForFitting"],false);
        let reflectance=point(&proof["linearRgbMirrorReflectance"])?;
        assert!(reflectance.into_iter().zip(coating).all(|(a,z)|(a-z).abs()<1e-5));
        assert_eq!(proof["originalComparisons"][2]["partition"],"heldout");
        let native=NativeAsset::from_mesh(&fit["asset"],Value::Null,&RenderBudget::default(),&c)?;
        assert!(native.describe()["measuredNativeMirrorPreview"].is_object());
        let mut replay_budget=Budget::new(64<<20,200_000_000);
        let receipt=verify_saved(&fit["asset"],&native,&mut replay_budget,&c)?;
        assert_eq!(receipt["heldoutOriginalsReopened"],1);
        assert_eq!(receipt["sealedReplayDigest"],proof["sealedReplayDigest"]);
        let mut wrong=fit["asset"].clone();
        let altered=&mut wrong["extras"]["asterionMeasuredIdealMirror"];
        altered["retainedMeteringWitnesses"][2]["meter"]["reflectedLinearRgb"][0]=json!(0.02);
        // Even a consistent seal cannot replace the held-out native replay.
        altered["sealedReplayDigest"]=json!(replay_digest(altered,&mut replay_budget,&c)?);
        assert!(verify_saved(&wrong,&native,&mut replay_budget,&c).is_err());
        let mut shifted=fit["asset"].clone();
        shifted["components"][0]["vertices"][0][1]=json!(-1.01);
        let changed=NativeAsset::from_mesh(&shifted,Value::Null,&RenderBudget::default(),&c)?;
        assert!(verify_saved(&shifted,&changed,&mut replay_budget,&c).is_err());
        // Original metering names the actual second component. The
        // surrounding geometry remains in the same authored mesh, not a crop.
        let mut room=surface.clone();
        room["materials"].as_array_mut().unwrap().push(json!({"id":"unaltered-diffuse-backdrop","base_color":[0.2,0.2,0.2,1.]}));
        let surround=json!({"id":"foreground-room-piece","material":1,"vertices":[[3.,-1.,1.],[4.,-1.,1.],[3.5,1.,1.]],"triangles":[[0,1,2]]});
        room["components"].as_array_mut().unwrap().insert(0,surround.clone());
        let originals=json!([a,z,original]);
        let mut room_budget=Budget::new(64<<20,200_000_000);
        let room_fit=acquire(&room,&originals,&mut room_budget,&c)?;
        assert_eq!(room_fit["asset"]["components"][0],surround);
        assert_eq!(room_fit["asset"]["components"][1]["material"],2);
        let room_native=NativeAsset::from_mesh(&room_fit["asset"],Value::Null,&RenderBudget::default(),&c)?;
        let room_receipt=verify_saved(&room_fit["asset"],&room_native,&mut room_budget,&c)?;
        assert_eq!(room_receipt["independentComponentCount"],2);
        assert_eq!(room_receipt["sceneOpticalGeometrySha256"],room_fit["independentObservation"]["sceneOpticalGeometrySha256"]);
        let occluder=|x:f32,y:f32|json!([[x-0.09,y-0.06,1.],[x+0.09,y-0.06,1.],[x,y+0.12,1.]]);
        let mut blocked=room.clone();blocked["components"][0]["vertices"]=occluder(-0.125,0.6);
        let err=acquire(&blocked,&originals,&mut room_budget,&c).err().ok_or("must detect actual camera blocker")?;
        assert!(err.to_string().contains("exact interior face"));
        blocked["components"][0]["vertices"]=occluder(0.125,-0.6);
        let err=acquire(&blocked,&originals,&mut room_budget,&c).err().ok_or("must detect actual reflection blocker")?;
        assert!(err.to_string().contains("must see its separately measured illumination"));
        let mut b=Budget::new(64<<20,200_000_000);
        assert!(acquire(&surface,&json!([a,z,source(3,[-0.25,1.2,2.],true)?]),&mut b,&c).is_err());
        Ok(())
    }
}
