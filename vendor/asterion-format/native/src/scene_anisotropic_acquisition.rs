//! Controlled directional original measurements recover the actual two-axis
//! native GGX conductor, in the UV tangent of its retained metric coupon.
//! Standard GLB equivalence is not implied.
use super::{directional_shadow,json,vector3,NativeAsset,NativeView,RenderBudget,Result,Value};
use crate::{native_geometry::{Bvh,Interval,Point,Ray},owned_inference::Budget,owned_mechanics::interval::{Range,sqrt_range}};
use std::{cell::Cell,collections::BTreeSet,sync::atomic::AtomicBool};

fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: conductor original array".into())}
fn point(v:&Value)->Result<Point>{Ok(vector3(v)?.map(f64::from))}
fn dot(a:Point,z:Point)->f64{a.into_iter().zip(z).map(|(a,z)|a*z).sum()}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn unit(v:Point)->Result<Point>{let m=v[0].hypot(v[1]).hypot(v[2]);if m<=1e-10||!m.is_finite(){return Err("E_GEOMETRY: actual conductor optical direction".into());}Ok(v.map(|v|v/m))}
fn scalar(v:&Value,min:f64,max:f64)->Result<f64>{v.as_f64().filter(|v|(*v>=min)&&(*v<=max)).ok_or_else(||"E_RANGE: signed optical bound or calibrated channel".into())}
fn uv(v:&Value)->Result<[f64;2]>{
    let a=list(v)?;if a.len()!=2{return Err("E_SHAPE: exact original coupon UV".into());}
    Ok([f64::from(scalar(&a[0],0.,1.)? as f32),f64::from(scalar(&a[1],0.,1.)? as f32)])
}
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)))
    .ok_or_else(||"E_EVIDENCE: exact conductor calibration digest".into())}
struct Capture{pin:Value,calibration:String,fit:bool,point:Point,sample:Point,origin:Point,n:Point,eye:Point,lamp:Point,power:Point,
    out:[f64;3],light:[f64;3],half:[f64;3],grazing:f64,observed:[Range;3]}
fn geometry(asset:&Value)->Result<([[f64;3];3],Point,Point)>{
    let components=list(&asset["components"])?;
    let part=components.first().ok_or("E_BINDING: actual native brushed-material coupon")?;
    if components.len()!=1||!asset["parts"].is_null()||asset["lengthUnit"]!="m"||!asset["frame"].is_string()||!asset["timeline"].is_null()||
        part.get("faces").is_some_and(|v|v!=&part["triangles"])||
        ["/uvSets/0","/texcoords/0","/uvs"].iter().any(|key|part.pointer(key).is_some_and(|v|v!=&part["uv"]))||
        ["parentComponent","transform","nodeTransform","localTransform","flatNodeMatrix","translation","rotation","scale","colors","skin","joint_indices","weights","morphTargets","morph_targets","faceMaterials"]
            .iter().any(|key|part.get(*key).is_some_and(|v|!v.is_null()&&!v.as_array().is_some_and(Vec::is_empty))){
        return Err("E_SCOPE: isolated native unlayered metric conductor coupon".into());
    }
    let faces=list(&part["triangles"])?;
    let vertices=list(&part["vertices"])?;
    let uv_map=list(&part["uv"])?;
    if faces.len()!=1||vertices.len()!=3||uv_map.len()!=3{return Err("E_SCOPE: exact three-corner optical coupon and source tangent chart".into());}
    let idx=serde_json::from_value::<[usize;3]>(faces[0].clone())?;
    if idx.iter().any(|i|*i>=vertices.len()){return Err("E_RANGE: measured optical coupon index".into());}
    let points=[point(&vertices[idx[0]])?,point(&vertices[idx[1]])?,point(&vertices[idx[2]])?];
    let coords=[uv(&uv_map[idx[0]])?,uv(&uv_map[idx[1]])?,uv(&uv_map[idx[2]])?];
    let a=sub(points[1],points[0]);let z=sub(points[2],points[0]);let n=unit(cross(a,z))?;
    let s=[coords[1][0]-coords[0][0],coords[1][1]-coords[0][1]];
    let f=[coords[2][0]-coords[0][0],coords[2][1]-coords[0][1]];
    let d=s[0]*f[1]-s[1]*f[0];
    if d.abs()<1e-9{return Err("E_UNIDENTIFIED: authored UV tangent cannot resolve direction".into());}
    let t=unit(std::array::from_fn(|i|(f[1]*a[i]-s[1]*z[i])/d))?;
    Ok((points,n,t))
}
fn read(v:&Value,pin:Value,n:Point,t:Point,tree:&Bvh,frame:&Value,component:&Value,b:&mut Budget,c:&AtomicBool)->Result<Capture>{
    if v["schema"]!="asterion.e03-calibrated-conductor-coupon-original/1"||v["frame"]!=*frame||v["component"]!=*component||
        v["scope"]!="isolated-single-calibrated-directional-emitter-no-ambient-or-interreflection"{
        return Err("E_EVIDENCE: exact original directional conductor calibration".into());
    }
    let calibration=sha(&v["calibrationSha256"])?.to_owned();
    let fit=match v["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Err("E_EVIDENCE: separate original directional conductor partition".into())};
    let sample=point(&v["surfaceSampleMetres"])?;let origin=point(&v["cameraOriginMetres"])?;
    let direction=unit(sub(sample,origin))?;
    let ray=Ray{origin,direction};
    let hit=tree.closest(ray,Interval::open(0.,f64::INFINITY),&[],b,c)?.ok_or("E_BINDING: original camera cannot see actual conductor coupon")?;
    let residual=sub(hit.position,sample);
    if dot(residual,residual).sqrt()>scalar(&v["maximumMetricRegistrationErrorMetres"],1e-8,0.001)?||
        hit.barycentric_bounds.iter().any(|v|v[0]<=0.005){
        return Err("E_BINDING: metered optical sample must be registered on the actual interior UV face".into());
    }
    let eye=direction.map(|v|-v);
    let lamp0=point(&v["directionToLight"])?;
    if (dot(lamp0,lamp0)-1.).abs()>2e-6{return Err("E_CALIBRATION: actual direction to metered lamp must have unit length".into());}
    let lamp=unit(lamp0)?;let power=point(&v["linearIncidentRgb"])?;
    if power.iter().any(|q|*q<=0.||*q>1e6){return Err("E_RANGE: exact nonzero controlled incident radiance".into());}
    let h=unit(std::array::from_fn(|i|eye[i]+lamp[i]))?;
    let bt=cross(n,t);let local=|d|[dot(d,t),dot(d,bt),dot(d,n)];
    let out=local(eye);let light=local(lamp);let half=local(h);
    if out[2]<=0.05||light[2]<=0.05||half[2]<=0.{
        return Err("E_EVIDENCE: independently illuminated actual front face; no backface or near grazing ambiguity".into());
    }
    let n=n.map(|v|f64::from(v as f32));
    let radiance=point(&v["observedLinearRgb"])?;let sigma=point(&v["maximumLinearRgbError"])?;
    let mut observed=[Range::exact(0.);3];
    for k in 0..3{
        if radiance[k]<0.||sigma[k]<=0.||sigma[k]>radiance[k].max(1.)*0.02{return Err("E_EVIDENCE: bounded independent optical meter uncertainty".into());}
        observed[k]=Range::exact(radiance[k]).add(Range::interval(-sigma[k],sigma[k]));
    }
    Ok(Capture{pin,calibration,fit,point:hit.position,sample,origin,n,eye,lamp,power,out,light,half,grazing:(1.-dot(eye,h).clamp(0.,1.)).powi(5),observed})
}
fn model(a:[Range;2],v:&Capture,f0:Point,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    let x=Range::exact(v.half[0]).div(a[0]).square();let y=Range::exact(v.half[1]).div(a[1]).square();
    let denominator=x.add(y).add(Range::exact(v.half[2]).square());
    let d=Range::exact(1.).div(Range::exact(std::f64::consts::PI).mul(a[0]).mul(a[1]).mul(denominator.square()));
    let g=|p:Point,b:&mut Budget|->Result<Range>{
        let z=Range::exact(p[2]);let x=Range::exact(p[0]).mul(a[0]);let y=Range::exact(p[1]).mul(a[1]);
        Ok(z.mul(Range::exact(2.)).div(z.add(sqrt_range(x.square().add(y.square()).add(z.square()),b,c)?)))
    };
    let weight=d.mul(g(v.out,b)?).mul(g(v.light,b)?).div(Range::exact(4.*v.out[2]));
    Ok(std::array::from_fn(|k|weight.mul(Range::exact(v.power[k]*(f0[k]+(1.-f0[k])*v.grazing)))))
}
fn span(a:Range)->f64{a.high-a.low}
fn middle(a:Range)->f64{a.low+span(a)*0.5}
fn intersects(a:Range,z:Range)->bool{!a.defined||a.low<=z.high&&z.low<=a.high}
fn subset(a:Range,z:Range)->bool{a.defined&&a.low>=z.low&&a.high<=z.high}
fn fit_widths(captures:&[Capture],f0:Point,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<([f32;2],[[f64;2];2],u64)>{
    let width=scalar(&policy["maximumCompatibleWidth"],0.00001,0.15)?;
    let leaf=scalar(&policy["leafResolution"],0.000001,width*0.25)?;
    let max=policy["maximumBoxes"].as_u64().filter(|v|(1..=1_000_000).contains(v)).ok_or("E_LIMIT: signed conductor inverse-space work")?;
    let lo=scalar(&policy["minimumAlpha"],0.01,0.99)?;let hi=scalar(&policy["maximumAlpha"],lo+width,1.)?;
    let fits=captures.iter().filter(|s|s.fit).collect::<Vec<_>>();
    if fits.len()<3||captures.len()==fits.len(){return Err("E_EVIDENCE: different measured azimuths and separate original conductor holdout".into());}
    if !fits.iter().any(|q|q.half[0].abs()>0.15&&q.half[0].abs()>2.*q.half[1].abs())||
        !fits.iter().any(|q|q.half[1].abs()>0.15&&q.half[1].abs()>2.*q.half[0].abs()){
        return Err("E_UNIDENTIFIED: actual original notices require separate tangential and cross-tangent optical response".into());
    }
    if !captures.iter().filter(|s|!s.fit).all(|q|fits.iter().all(|z|dot(q.lamp,z.lamp)<0.999)){
        return Err("E_EVIDENCE: independently measured held-out lamp direction must differ physically".into());
    }
    let empty=[Range::interval(lo,hi);2];
    let mut pending=vec![empty];b.reserve(128)?;
    let mut extent=[[f64::INFINITY,f64::NEG_INFINITY];2];let mut candidate=None;let mut best=f64::INFINITY;let mut tried=0u64;
    while let Some(state)=pending.pop(){
        b.release(128);b.charge(128,c)?;
        tried+=1;if tried>max{return Err("E_LIMIT: conductor inverse-width enclosure not resolved by its signed interval budget".into());}
        let mut viable=true;
        for &v in &fits{
            if !model(state,v,f0,b,c)?.into_iter().zip(v.observed).all(|(a,z)|intersects(a,z)){viable=false;break;}
        }
        if !viable{continue;}
        let axis=usize::from(span(state[1])>span(state[0]));
        if span(state[axis])<=leaf{
            for (v,range) in extent.iter_mut().zip(state){v[0]=v[0].min(range.low);v[1]=v[1].max(range.high);}
            let x=state.map(|v|middle(v)as f32);let exact=x.map(|x|Range::exact(f64::from(x)));
            let mut score=0.0f64;let mut admissible=true;
            for &row in &fits{
                let model=model(exact,row,f0,b,c)?;
                if !model.into_iter().zip(row.observed).all(|(a,z)|subset(a,z)){admissible=false;break;}
                for (m,z) in model.into_iter().zip(row.observed){
                    score=score.max((middle(m)-middle(z)).abs()/span(z).max(f64::MIN_POSITIVE));
                }
            }
            if admissible&&score<best{candidate=Some(x);best=score;}
        }else{
            let mut a=state;let mut z=state;let mid=middle(state[axis]);
            a[axis]=Range::interval(state[axis].low,mid);z[axis]=Range::interval(mid,state[axis].high);
            b.reserve(256)?;pending.try_reserve(2)?;pending.extend([a,z]);
        }
    }
    if extent.iter().any(|v|v[1]-v[0]>width)||extent[0][0]<=extent[1][1]&&extent[1][0]<=extent[0][1]{
        return Err("E_UNIDENTIFIED: measured native widths are not separately constrained or their uncertainty includes isotropic behavior".into());
    }
    Ok((candidate.ok_or("E_UNACCEPTED: no actual editable conductor width pair satisfies every fit original")?,extent,tried))
}
fn lighting(v:&Capture)->Value{
    json!({"ambient":[0,0,0],"exposure":1,"toneMap":"linear","directional":[{"direction":v.lamp,"radiance":v.power}],
        "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":2_000_000,
            "maximumIntersectionsPerRay":1,"surfaceBiasMetres":0,"roughReflectionSamples":1}})
}
pub(crate) fn acquire(asset:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let (points,n,t)=geometry(asset)?;
        let part=&asset["components"][0];
        let material=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: actual diagnostic coupon material")?)?;
        if list(&asset["materials"])?.get(material).is_none_or(|v|v["id"]!="unmeasured-diagnostic-surface"){
            return Err("E_AUTHORITY: do not overwrite an authoritative conductor/material law".into());
        }
        let tree=Bvh::build(1,1,|_|Ok(points),b,c)?;
        let sources=list(originals)?;
        if !(4..=32).contains(&sources.len()){return Err("E_LIMIT: bounded distinct original conductor conditions".into());}
        b.reserve((sources.len()as u64).checked_mul(4096).ok_or("E_LIMIT: original brushed material receipts")?)?;
        let mut seen=BTreeSet::new();let mut calibrations=BTreeSet::new();let mut captures=Vec::new();
        let mut authority=None;let mut f0=None;let mut f0_pin=None;
        for raw in sources{
            let row=b.with_live_scope(|b|{
                if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual original conductor byte stream".into());}
                let (v,hash)=super::volume_acquisition::parse_original(raw,b,c)?;
                b.reserve(crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                let pin=&raw["resourcePin"];
                if pin["sha256"]!=hash.as_str()||raw["sha256"]!=hash.as_str()||
                    ["namespace","revision","object"].iter().any(|key|pin.get(*key).and_then(Value::as_str).is_none_or(str::is_empty))||
                    !seen.insert(hash){
                    return Err("E_EVIDENCE: exact immutable original directional measurement pin".into());
                }
                let r=&v["policy"];let fresnel=point(&v["independentlyMeasuredNormalFresnelRGB"])?;
                let f0_sha=sha(&v["normalFresnelCalibrationSha256"])?;
                if v["calibrationSha256"]==f0_sha||f0_pin.as_deref().is_some_and(|p|p!=f0_sha){
                    return Err("E_EVIDENCE: F0 is a separately measured normal-reflectance calibration, not a fitted angular capture".into());
                }
                if r["schema"]!="asterion.e03-calibrated-directional-conductor-fit/1"||fresnel.iter().any(|x|!(0. ..=1.).contains(x))||
                    f0.is_some_and(|p|p!=fresnel)||authority.as_ref().is_some_and(|p|p!=r){
                    return Err("E_EVIDENCE: common independently measured F0 and signed reflectance width domain".into());
                }
                if authority.is_none(){
                    if crate::native_program::value_bytes(r,4096,0)?>4096{return Err("E_LIMIT: original conductor fit policy".into());}
                    authority=Some(r.clone());f0=Some(fresnel);f0_pin=Some(f0_sha.to_owned());
                }
                read(&v,pin.clone(),n,t,&tree,&asset["frame"],&part["id"],b,c)
            })?;
            if !calibrations.insert(row.calibration.clone()){return Err("E_EVIDENCE: same lamp calibration cannot stand in for separate original instrument records".into());}
            captures.push(row);
        }
        let f0=f0.ok_or("E_EVIDENCE: independently measured conductor Fresnel")?;
        let (alpha,enclosures,boxes)=fit_widths(&captures,f0,&authority.ok_or("E_EVIDENCE: conductor fit policy")?,b,c)?;
        let bytes=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(8192).ok_or("E_LIMIT: calibrated native conductor reconstruction")?)?;
        let mut native=asset.clone();
        let m=native["materials"].as_array_mut().ok_or("E_TYPE: native conductor material catalogue")?;
        let slot=m.len();
        m.push(json!({"id":"qualified-measured-uv-conductor","roughness":0.5,
            "nativeRoughConductorReflectance":{"schema":"asterion.native-ggx-conductor-reflectance/1","linearNormalFresnelRGB":f0,
                "anisotropy":{"schema":"asterion.native-world-tangent-ggx-axes/1","worldTangentReference":t,"alpha":alpha}}}));
        native["components"][0]["material"]=json!(slot);
        let mut render=RenderBudget::default();
        render.decoded_bytes=render.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
        render.fragment_work=render.fragment_work.min(b.max_work.saturating_sub(b.work));
        let work=Cell::new(0);
        b.charge(render.fragment_work,c)?;
        let loaded=NativeAsset::from_mesh_resources_observed(&native,json!({}),&render,&|_,_,_|Err("E_SCOPE: selected conductor coupon has unresolved texture".into()),c,&work);
        b.settle_admitted_work(render.fragment_work,work.get())?;
        let loaded=loaded?;b.reserve(loaded.resident_bytes()?)?;
        let mut observations=Vec::new();
        for raw in &captures{
            let light=lighting(raw);
            let actual_rgb=replay_native(&loaded,&light,raw.point,raw.eye,raw.n,b,c)?;
            if actual_rgb.iter().zip(raw.observed).any(|(v,b)|!subset(Range::exact(f64::from(*v)),b)){
                return Err("E_UNACCEPTED: reopened native conductor does not reproduce independently registered original radiance".into());
            }
            observations.push(json!({"resource":raw.pin,"calibrationSha256":raw.calibration,"renderedLinearRgb":actual_rgb,
                "partition":if raw.fit{"fit"}else{"heldout"},"meteredRanges":raw.observed.map(|v|[v.low,v.high]),
                "sampleWorld":raw.sample,"actualHitWorld":raw.point,"cameraOriginWorld":raw.origin,"renderLighting":light}));
        }
        let preview=lighting(captures.iter().find(|v|!v.fit).ok_or("E_EVIDENCE: actual independent native preview light")?);
        let mut proof=json!({"schema":"asterion.observed-native-directional-conductor/1","actualUvTangentWorld":t,
            "component":part["id"],"alpha":alpha,"normalFresnelLinearRgb":f0,"normalFresnelCalibrationSha256":f0_pin,"alphaEnclosures":enclosures,"fitBoxes":boxes,"observations":observations,
            "heldoutUsedForFitting":false,"nativeRenderedOriginalRadianceVerified":true,"renderLighting":preview,
            "conventionalReadback":"not-claimed-for-native-uv-conductor-law"});
        proof["sealedReplayDigest"]=json!(replay_digest(&native,&proof,b,c)?);
        native["extras"]["asterionMeasuredDirectionalConductor"]=proof.clone();
        Ok(json!({"asset":native,"independentObservation":proof}))
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(out)
}

fn replay_digest(asset:&Value,proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let base=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(base.checked_mul(4).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: exact conductor certificate serialization")?)?;
        b.charge(base.div_ceil(8)+64,c)?;
        let component=&asset["components"][0];
        crate::operative::digest("e03-measured-conductor-replay/v1",&json!({"schema":proof["schema"],"frame":asset["frame"],
            "component":component["id"],"vertices":component["vertices"],"triangles":component["triangles"],"uv":component["uv"],
            "worldTangent":proof["actualUvTangentWorld"],"alpha":proof["alpha"],"alphaEnclosures":proof["alphaEnclosures"],
            "normalFresnel":proof["normalFresnelLinearRgb"],"normalCalibration":proof["normalFresnelCalibrationSha256"],
            "measurements":proof["observations"],"preview":proof["renderLighting"]}))
    })
}

fn replay_native(loaded:&NativeAsset,lighting:&Value,point:Point,eye:Point,n:Point,b:&mut Budget,c:&AtomicBool)->Result<[f32;3]>{
    let sampled=loaded.asset.instances.first().ok_or("E_BINDING: actual reopened native conductor")?;
    let actual=&loaded.asset.materials[sampled.material];
    b.with_live_scope(|b|{
        let view=NativeView::from_value(&json!({"lighting":lighting}))?;
        let policy=view.directional_shadow.ok_or("E_BINDING: actual original directional metering profile")?;
        let available=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
        let max=b.max_work.saturating_sub(b.work);
        b.charge(max,c)?;
        let mut work=0;let actual_rgb=(||->Result<_>{
            let mut shadow=directional_shadow::Shadow::new(&loaded.asset,&view,policy,available,&mut work,max,c)?;
            shadow.rough_conductor(&loaded.asset,0,point.map(|v|v as f32),eye.map(|v|v as f32),n.map(|v|v as f32),
                actual.rough_conductor.ok_or("E_BINDING: actual conductor material law")?,actual.roughness,actual.rough_axes,&mut work,max,c)
        })();
        b.settle_admitted_work(max,work)?;actual_rgb
    })
}

/// Fresh independent admission for the native-only signed save path. Rebuild
/// the UV frame and camera rays from the exact loaded metric geometry. The
/// calibrated original bands themselves are the persisted measured evidence,
/// not producer samples accepted in lieu of those bands.
pub(crate) fn verify_saved(asset:&Value,loaded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let (points,n,t)=geometry(asset)?;
        let proof=&asset["extras"]["asterionMeasuredDirectionalConductor"];
        let actual_digest=replay_digest(asset,proof,b,c)?;
        if loaded.describe().get("measuredNativeConductorPreview").is_none()||
            proof["schema"]!="asterion.observed-native-directional-conductor/1"||
            proof["actualUvTangentWorld"]!=json!(t)||proof["sealedReplayDigest"]!=actual_digest.as_str()||
            proof["heldoutUsedForFitting"]!=false||proof["nativeRenderedOriginalRadianceVerified"]!=true||
            proof["component"]!=asset["components"][0]["id"]{
            return Err("E_EVIDENCE: exact observed conductor material, calibrated source seal, and actual original UV tangent".into());
        }
        let rows=list(&proof["observations"])?;
        if !(4..=32).contains(&rows.len()){return Err("E_LIMIT: bounded measured conductor Save evidence".into());}
        b.reserve((rows.len() as u64).checked_mul(768).ok_or("E_LIMIT: repeated native optical verification")?)?;
        let tree=Bvh::build(1,1,|_|Ok(points),b,c)?;
        let mut originals=BTreeSet::new();let mut calibrations=BTreeSet::new();let mut fit=0u64;let mut heldout=0u64;
        for row in rows{
            if !originals.insert(sha(&row["resource"]["sha256"])? )||!calibrations.insert(sha(&row["calibrationSha256"])?){
                return Err("E_EVIDENCE: duplicate source or calibration in saved conductor observations".into());
            }
            match row["partition"].as_str(){Some("fit")=>fit+=1,Some("heldout")=>heldout+=1,
                _=>return Err("E_EVIDENCE: exact calibrated conductor held-out source role".into())}
            let origin=point(&row["cameraOriginWorld"])?;let sample=point(&row["sampleWorld"])?;
            let dir=unit(sub(sample,origin))?;
            let hit=tree.closest(Ray{origin,direction:dir},Interval::open(0.,f64::INFINITY),&[],b,c)?
                .ok_or("E_BINDING: saved sampled conductor camera must still see the exact native UV face")?;
            if row["actualHitWorld"]!=json!(hit.position)||hit.barycentric_bounds.iter().any(|v|v[0]<=0.005){
                return Err("E_BINDING: reopened conductor original face/point incidence changed".into());
            }
            let rgb=replay_native(loaded,&row["renderLighting"],hit.position,dir.map(|v|-v),n,b,c)?;
            let bands=serde_json::from_value::<[[f64;2];3]>(row["meteredRanges"].clone())?;
            if rgb.iter().zip(bands).any(|(v,[a,z])|!subset(Range::exact(f64::from(*v)),Range::interval(a,z))){
                return Err("E_UNACCEPTED: reopened editable native conductor fails independently metered optical evidence".into());
            }
        }
        if fit<3||heldout==0{return Err("E_EVIDENCE: native conductor Save needs calibrated fit and separate held-out measurements".into());}
        Ok(json!({"schema":"asterion.e03-native-saved-uv-conductor/1","state":"reopened-native-structure-and-original-radiance",
            "mechanism":"isolated-resource-free-native-conductor-view-replay","sealedReplayDigest":actual_digest,
            "actualUvTangentWorld":t,"fitOriginalsReopened":fit,"heldoutOriginalsReopened":heldout,
            "heldoutUsedForFitting":false,"conventionalExportAvailable":false}))
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn registered_uv_coupon_recovers_distinct_widths_and_independent_native_radiance()->Result<()>{
        let c=AtomicBool::new(false);
        let asset=json!({"frame":"registered-studio","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":"coupon","material":0,"vertices":[[-2,-1,0],[2,-1,0],[0,2,0]],
                "triangles":[[0,1,2]],"uv":[[0,0],[1,0],[0.5,1]]}]});
        let f0=[0.65,0.52,0.38];let widths=[0.2f64,0.48f64];
        let original=|id:u8,lamp:Point,changed:bool|->Result<Value>{
            let v=[0.,0.,1.];let h=unit(std::array::from_fn(|i|v[i]+lamp[i]))?;
            let q=(h[0]/widths[0]).powi(2)+(h[1]/widths[1]).powi(2)+h[2]*h[2];
            let d=1./(std::f64::consts::PI*widths[0]*widths[1]*q*q);
            let g=2.*lamp[2]/(lamp[2]+(widths[0]*lamp[0]).hypot(widths[1]*lamp[1]).hypot(lamp[2]));
            let rgb=f0.map(|r|(r+(1.-r)*(1.-h[2]).powi(5))*d*g/4.+if changed{0.09}else{0.});
            let value=json!({"schema":"asterion.e03-calibrated-conductor-coupon-original/1","frame":"registered-studio","component":"coupon",
                "scope":"isolated-single-calibrated-directional-emitter-no-ambient-or-interreflection",
                "partition":if id<4{"fit"}else{"heldout"},"calibrationSha256":format!("{id:064x}"),"normalFresnelCalibrationSha256":"f".repeat(64),
                "surfaceSampleMetres":[0,0,0],"cameraOriginMetres":[0,0,4],"maximumMetricRegistrationErrorMetres":0.00001,
                "directionToLight":lamp,"linearIncidentRgb":[1,1,1],"observedLinearRgb":rgb,"maximumLinearRgbError":vec![0.0005;3],
                "independentlyMeasuredNormalFresnelRGB":f0,"policy":{"schema":"asterion.e03-calibrated-directional-conductor-fit/1",
                    "minimumAlpha":0.10,"maximumAlpha":0.7,"maximumCompatibleWidth":0.05,"leafResolution":0.001,"maximumBoxes":64000}});
            let raw=serde_json::to_vec(&value)?;let digest=super::super::hash(&raw);
            Ok(json!({"sha256":digest,"resourcePin":{"sha256":digest,"namespace":"meter","revision":"fixed","object":format!("angular-{id}")},
                "bytes":{"nativeBytes":raw}}))
        };
        let center=original(1,[0.,0.,1.],false)?;
        let along=original(2,[0.6,0.,0.8],false)?;
        let across=original(3,[0.,0.6,0.8],false)?;
        let hold=unit([0.3,0.5,0.8])?;
        let mut b=Budget::new(64<<20,200_000_000);
        let fit=acquire(&asset,&json!([center,along,across,original(4,hold,false)?]),&mut b,&c)?;
        assert_eq!(fit["independentObservation"]["heldoutUsedForFitting"],false);
        let axes=serde_json::from_value::<[f32;2]>(fit["independentObservation"]["alpha"].clone())?;
        assert!((axes[0]-0.2).abs()<0.02&&(axes[1]-0.48).abs()<0.02);
        let reopened=NativeAsset::from_mesh(&fit["asset"],Value::Null,&RenderBudget::default(),&c)?;
        assert!(reopened.describe()["measuredNativeConductorPreview"].is_object());
        let lighting=&fit["independentObservation"]["renderLighting"];
        let view=NativeView::from_value(&json!({"lighting":lighting}))?;
        let policy=view.directional_shadow.ok_or("fixture native conductor ray law")?;
        let mut shown=(*reopened.asset).clone();let mut work=0;
        assert!(directional_shadow::Shadow::new(&shown,&view,policy,64<<20,&mut work,1<<29,&c).is_ok());
        shown.instances[0].world[3][0]+=0.01;
        let error=directional_shadow::Shadow::new(&shown,&view,policy,64<<20,&mut work,1<<29,&c).err()
            .ok_or("must not silently move a calibrated world-UV surface")?;
        assert!(error.to_string().contains("original world-UV conductor"));
        let mut replay_budget=Budget::new(64<<20,200_000_000);
        let restored=verify_saved(&fit["asset"],&reopened,&mut replay_budget,&c)?;
        assert_eq!(restored["state"],"reopened-native-structure-and-original-radiance");
        assert_eq!(restored["heldoutOriginalsReopened"],1);
        let mut tampered=fit["asset"].clone();
        tampered["extras"]["asterionMeasuredDirectionalConductor"]["observations"][3]["meteredRanges"][0]=json!([0.0,0.0]);
        assert!(verify_saved(&tampered,&reopened,&mut replay_budget,&c).is_err());
        let mut tangent=fit["asset"].clone();tangent["components"][0]["uv"][2]=json!([0.5,0.1]);
        assert!(verify_saved(&tangent,&reopened,&mut replay_budget,&c).is_err());
        let mut b=Budget::new(64<<20,200_000_000);
        assert!(acquire(&asset,&json!([center,along,across,original(4,hold,true)?]),&mut b,&c).is_err());
        Ok(())
    }
}
