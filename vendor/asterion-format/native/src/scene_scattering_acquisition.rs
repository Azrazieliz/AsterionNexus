//! E03 inverse single scattering on independently metered original rays.
//! Ballistic extinction and phase are separately calibrated. For fixed
//! extinction and phase, only the event coefficient sigma_s varies in the
//! linear single-scatter renderer. We fit that coefficient against actual
//! native camera/light paths, then reopen disjoint angular observations.
use super::{directional_shadow,json,measured_mirror::{boundary_proof,load},vector3,NativeAsset,NativeView,Result,Value};
use crate::{native_geometry::Point,owned_inference::Budget};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

const ORIGINAL:&str="asterion.e03-calibrated-homogeneous-scattering-original/1";
pub(super) const PROOF:&str="asterion.observed-native-homogeneous-single-scattering/1";
pub(super) const MATERIAL:&str="asterion.native-homogeneous-participating-medium/1";
pub(super) const REASON:&str="not-claimed-for-native-participating-medium-source-radiance";
const ORIGIN_LAW:&str="absolute-differential-single-scatter-with-independent-ballistic-and-phase-calibration";
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_EVIDENCE: actual pinned native scattering originals".into())}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()&&v.len()<=1024).ok_or_else(||"E_BINDING: exact scattering specimen or original identity".into())}
fn sha(v:&Value)->Result<&str>{
    let s=text(v)?;
    if s.len()!=64||!s.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)){
        return Err("E_EVIDENCE: exact original native scattering digest".into());
    }
    Ok(s)
}
fn norm(v:Point)->f64{v[0].hypot(v[1]).hypot(v[2])}
fn signed_unit(v:&Value)->Result<Point>{
    let direction=vector3(v)?.map(f64::from);
    let extent=norm(direction);
    if extent==0.||(extent-1.).abs()>2e-6{return Err("E_EVIDENCE: exact original unit scattering raster or emitter direction".into());}
    Ok(direction.map(|v|v/extent))
}
fn nonnegative(v:&Value)->Result<Point>{
    let rgb=vector3(v)?.map(f64::from);
    if rgb.iter().any(|v|*v<0.){return Err("E_EVIDENCE: passive calibrated linear band measurement".into());}
    Ok(rgb)
}
fn material(extinction:Point,scatter:Point,g:f64)->Value{
    let absorption=std::array::from_fn::<_,3,_>(|k|(extinction[k]-scatter[k]).max(0.) as f32);
    json!({"id":"measured-native-participating-medium","base_color":[1,1,1,0],"alphaMode":"BLEND",
        "nativeVolumeAbsorption":{"schema":MATERIAL,"inverseMetresLinearRGB":absorption,
            "scatteringInverseMetresLinearRGB":scatter.map(|v|v as f32),"phaseAnisotropy":g as f32}})
}
fn lighting(meter:&Value,samples:usize,ray_limit:u64,volume_policy:&Value)->Value{
    let mut volume=volume_policy.clone();
    volume["singleScatteringSamplesPerChord"]=json!(samples);
    json!({"ambient":[0,0,0],"directional":[{"direction":meter["lightDirectionWorld"],"radiance":meter["incidentLinearRgb"]}],
        "exposure":1,"toneMap":"linear",
        "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":ray_limit,
            "maximumIntersectionsPerRay":32,"surfaceBiasMetres":0,"volumeAbsorption":volume}})
}
struct Capture{
    witness:Value,fit:bool,camera:Point,direction:Point,distance:f64,light:Point,angle_error:f64,
    extinction:Point,phase:f64,accept:[[f64;2];3],width:Point,
    samples:usize,ray_limit:u64,
}
fn capture(meter:&Value,pin:&Value,asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Capture>{
    b.charge(320,c)?;
    if meter["schema"]!=ORIGINAL||meter["measurementLaw"]!=ORIGIN_LAW||meter["unclipped"]!=true||
        meter["frame"]!=asset["frame"]||meter.as_object().is_none_or(|v|v.len()!=23){
        return Err("E_EVIDENCE: actual separate ballistic, phase, and absolute scattering original in the retained metric frame".into());
    }
    for field in ["namespace","revision","object"]{text(&pin[field])?;}
    let source=sha(&pin["sha256"])?;
    let normal=sha(&meter["meterCalibrationSha256"])?;
    let independent=sha(&meter["specimenPhaseAndExtinctionCalibrationSha256"])?;
    if source==normal||source==independent||normal==independent{
        return Err("E_EVIDENCE: the original measurement and separate physical calibrations cannot substitute for each other".into());
    }
    let fit=match meter["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Err("E_EVIDENCE: immutable fit and heldout original role".into())};
    let camera=vector3(&meter["cameraOriginWorldMetres"])?.map(f64::from);
    let direction=signed_unit(&meter["cameraDirectionWorld"])?;
    let light=signed_unit(&meter["lightDirectionWorld"])?;
    let angle_error=meter["maximumRelativeDirectionCosineError"].as_f64().filter(|v|*v>0.&&*v<1.)
        .ok_or("E_EVIDENCE: independently calibrated signed relative scattering angle uncertainty")?;
    let distance=meter["cameraExtentMetres"].as_f64().filter(|v|v.is_finite()&&*v>0.)
        .ok_or("E_EVIDENCE: finite camera probe to the independently metered backdrop")?;
    let incident=nonnegative(&meter["incidentLinearRgb"])?;
    let signal=nonnegative(&meter["scatteredLinearRgb"])?;
    let error=nonnegative(&meter["maximumScatteredLinearRgbError"])?;
    let extinction=nonnegative(&meter["extinctionInverseMetresLinearRGB"])?;
    let width=nonnegative(&meter["maximumCompatibleScatteringWidthInverseMetresLinearRGB"])?;
    let phase=f64::from(meter["phaseAnisotropy"].as_f64().filter(|v|v.abs()<1.).ok_or("E_EVIDENCE: original independently calibrated phase")? as f32);
    if phase.abs()>=1.||extinction==[0.;3]||
        (0..3).any(|k|incident[k]<=0.||error[k]<=0.||width[k]<=0.){
        return Err("E_EVIDENCE: actual independent source radiance, uncertainty and passive calibrated material".into());
    }
    let volume_policy=&meter["nativeVolumePolicy"];
    if volume_policy["schema"]!="asterion.native-posed-homogeneous-absorption/1"||volume_policy.get("singleScatteringSamplesPerChord").is_some(){
        return Err("E_AUTHORITY: measured closure authorizes the exact homogeneous shell and separately controlled quadrature".into());
    }
    super::volume_absorption::Policy::read(volume_policy)?;
    let samples=usize::try_from(meter["baseSamplesPerChord"].as_u64().filter(|v|(2..=128).contains(v))
        .ok_or("E_LIMIT: explicit radiometry convergence quadrature grant")?)?;
    let ray_limit=meter["maximumNativeRays"].as_u64().filter(|n|(1..=8_000_000).contains(n))
        .ok_or("E_LIMIT: signed native original radiometry ray grant")?;
    if meter["component"].as_str().is_none()||meter["qualifiedBlackBackdrop"]!=true{
        return Err("E_EVIDENCE: actual original black-backdrop camera radiometry, not recovered background albedo".into());
    }
    let accept=std::array::from_fn(|k|[(signal[k]-error[k]).max(0.),signal[k]+error[k]]);
    let tracked=crate::native_program::value_bytes(meter,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(tracked.checked_mul(2).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: retained original scattering witness")?)?;
    let witness=json!({"resource":{"namespace":pin["namespace"],"revision":pin["revision"],"object":pin["object"],"sha256":pin["sha256"]},
        "meter":meter});
    Ok(Capture{witness,fit,camera,direction,distance,light,angle_error,extinction,phase,accept,width,samples,ray_limit})
}
fn inventory(captures:&[Capture],asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let first=captures.first().ok_or("E_EVIDENCE: distinct source scatter views")?;
    let source=&first.witness["meter"];
    let mut used=BTreeSet::new();let mut calibrations=BTreeSet::new();
    for row in captures{
        b.charge(384,c)?;
        let meter=&row.witness["meter"];
        if row.extinction!=first.extinction||row.phase!=first.phase||row.width!=first.width||
            row.samples!=first.samples||row.ray_limit!=first.ray_limit||
            ["component","specimenPhaseAndExtinctionCalibrationSha256","nativeVolumePolicy"].into_iter().any(|k|meter[k]!=source[k])||
            !used.insert(sha(&row.witness["resource"]["sha256"])?)||!calibrations.insert(sha(&meter["meterCalibrationSha256"])?){
            return Err("E_EVIDENCE: distinct immutable scattering originals and meter calibrations for exactly one physical specimen".into());
        }
    }
    // A genuinely different relative direction, not merely another ID for
    // the same camera/light observation. Do not select the fit using heldout.
    let cosine=|row:&Capture|row.direction.into_iter().zip(row.light).map(|(a,z)|a*z).sum::<f64>();
    if captures.iter().filter(|x|x.fit).count()<2||captures.iter().all(|x|x.fit){
        return Err("E_EVIDENCE: at least two fit and one withheld original scattering observation".into());
    }
    for (i,row) in captures.iter().enumerate(){
        let mut distinct_fit=false;
        for (j,prior) in captures.iter().enumerate().filter(|(_,r)|r.fit){
            b.charge(48,c)?;
            let separation=(cosine(row)-cosine(prior)).abs();
            let resolved=separation>row.angle_error+prior.angle_error;
            if !row.fit&&!resolved{return Err("E_EVIDENCE: withheld radiometry must resolve a separate relative scattering angle".into());}
            distinct_fit|=i!=j&&resolved;
        }
        if row.fit&&!distinct_fit{return Err("E_EVIDENCE: fit needs independently distinguishable emitter/camera angles".into());}
    }
    let target=text(&source["component"])?;
    let components=rows(&asset["components"])?;
    let mut candidate=components.iter().enumerate().filter(|(_,part)|part["id"]==target);
    let (index,selected)=candidate.next().ok_or("E_BINDING: actual selected original scattering shell")?;
    if candidate.next().is_some()||asset["lengthUnit"]!="m"||!asset["timeline"].is_null()||!asset["parts"].is_null()||
        !selected["faceMaterials"].is_null()||!selected["parentComponent"].is_null()||!selected["colors"].is_null()||
        selected["joint_indices"].as_array().is_some_and(|v|!v.is_empty()){
        return Err("E_SCOPE: static independently owned homogeneous specimen at its actual calibration pose".into());
    }
    let slot=selected["material"].as_u64().ok_or("E_BINDING: exact specimen material slot")?;
    for (i,material) in rows(&asset["materials"])?.iter().enumerate(){
        b.charge(96,c)?;
        if (!material["nativeVolumeAbsorption"].is_null()&&i as u64!=slot)||
            !material["nativeDielectricSlabTransmission"].is_null()||!material["nativeRayTransmission"].is_null(){
            return Err("E_EVIDENCE: isolated scatter calibration does not decompose a second transmitting material".into());
        }
    }
    if !asset["materials"][usize::try_from(slot)?]["nativeVolumeAbsorption"].is_null(){
        for (i,component) in components.iter().enumerate(){
            b.charge(96,c)?;
            if i==index{continue;}
            if component["material"].as_u64()==Some(slot)||component["faceMaterials"].as_array().into_iter().flatten().any(|v|v.as_u64()==Some(slot)){
                return Err("E_EVIDENCE: isolated scatter calibration cannot silently assign the selected law to a second component".into());
            }
        }
    }
    Ok(index)
}
fn render(loaded:&NativeAsset,row:&Capture,samples:usize,b:&mut Budget,c:&AtomicBool)->Result<Point>{b.with_live_scope(|b|{
    let meter=&row.witness["meter"];
    let view=NativeView::from_value(&json!({"lighting":lighting(meter,samples,row.ray_limit,&meter["nativeVolumePolicy"])}))?;
    let policy=view.directional_shadow.ok_or("E_SCOPE: actual calibrated native participating medium view")?;
    let allowance=b.max_work.saturating_sub(b.work);
    let available=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
    let mut work=0;
    b.charge(allowance,c)?;
    let actual=(||->Result<_>{
        let mut shadow=directional_shadow::Shadow::new(&loaded.asset,&view,policy,available,&mut work,allowance,c)?;
        shadow.probe_scattering(&loaded.asset,&view.lighting,row.camera,row.direction,row.distance,&mut work,allowance,c)
    })();
    b.settle_admitted_work(allowance,work)?;
    actual
})}
fn fit(loaded:&NativeAsset,captures:&[Capture],b:&mut Budget,c:&AtomicBool)->Result<([[f64;2];3],Point)>{
    let first=&captures[0];
    let mut enclosure=first.extinction.map(|v|[0.,v]);
    for row in captures.iter().filter(|v|v.fit){
        let coarse=render(loaded,row,row.samples,b,c)?;
        let fine=render(loaded,row,row.samples*2,b,c)?;
        for k in 0..3{
            let error=(coarse[k]-fine[k]).abs();
            let [lower,upper]=row.accept[k];
            if error>(upper-lower)*0.25{
                return Err("E_UNIDENTIFIED: native scatter integration has not converged below the original meter uncertainty".into());
            }
            if fine[k]<=error{
                if lower>0.||first.extinction[k]>0.{return Err("E_UNIDENTIFIED: distinct original illumination cannot resolve a scatter coefficient in this band".into());}
                continue;
            }
            let scale=first.extinction[k];
            let [lo,hi]=[scale*(lower/(fine[k]+error)),scale*(upper/(fine[k]-error))];
            enclosure[k]=[enclosure[k][0].max(lo),enclosure[k][1].min(hi)];
            if enclosure[k][0]>enclosure[k][1]{return Err("E_UNACCEPTED: calibrated scattering originals disagree under one passive native material".into());}
        }
    }
    if (0..3).any(|k|enclosure[k][1]-enclosure[k][0]>first.width[k]){
        return Err("E_UNIDENTIFIED: original radiometry does not separate enough absorption from scattering".into());
    }
    let estimate=enclosure.map(|[a,z]|f64::from((a+(z-a)*0.5)as f32));
    if estimate==[0.;3]||(0..3).any(|k|estimate[k]<enclosure[k][0]||estimate[k]>enclosure[k][1]){
        return Err("E_UNIDENTIFIED: no positive passive native scattering estimate inside the original uncertainty".into());
    }
    Ok((enclosure,estimate))
}
fn validate(loaded:&NativeAsset,captures:&[Capture],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for row in captures{
        let coarse=render(loaded,row,row.samples,b,c)?;
        let fine=render(loaded,row,row.samples*2,b,c)?;
        for k in 0..3{
            let [lower,upper]=row.accept[k];let convergence=(fine[k]-coarse[k]).abs();
            if convergence>(upper-lower)*0.25||(coarse[k]<lower||coarse[k]>upper)||(fine[k]<lower||fine[k]>upper){
                return Err("E_UNACCEPTED: actual native camera scattering fails independent absolute original radiometry".into());
            }
        }
    }
    Ok(())
}
fn seal(proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{b.with_live_scope(|b|{
    let bytes=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_mul(4).ok_or("E_LIMIT: exact measured source scatter proof")?)?;
    b.charge(bytes.div_ceil(8)+64,c)?;
    crate::operative::digest("e03-native-participating-medium-original-replay/v1",&json!({
        "frame":proof["frame"],"component":proof["component"],"boundary":proof["worldSurfaceSha256"],
        "scene":proof["sceneOpticalGeometrySha256"],"nativeMaterialLaw":proof["nativeMaterialLaw"],
        "originalWitnesses":proof["originalWitnesses"],"enclosures":proof["compatibleScatteringEnclosures"],
        "renderLighting":proof["renderLighting"]}))
})}
fn read_raw(raw:&Value,asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Capture>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual pinned original scatter radiometer bytes".into());}
        let (meter,sha)=super::volume_acquisition::parse_original(raw,b,c)?;
        let pin=&raw["resourcePin"];
        if raw["sha256"]!=sha.as_str()||pin["sha256"]!=sha.as_str(){return Err("E_EVIDENCE: exact original scatter radiometer content changed".into());}
        let live=crate::native_program::value_bytes(&meter,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(live)?;
        capture(&meter,pin,asset,b,c)
    })();
    b.release(b.live_bytes.saturating_sub(baseline));
    let capture=result?;
    let size=crate::native_program::value_bytes(&capture.witness,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size.checked_add(512).ok_or("E_LIMIT: retained scatter measurement inventory")?)?;
    Ok(capture)
}
pub(crate) fn acquire(asset:&Value,sources:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let value=b.with_live_scope(|b|{
        let sources=rows(sources)?;
        if !(3..=64).contains(&sources.len()){return Err("E_LIMIT: bounded original scattering radiometer roster".into());}
        b.reserve((sources.len()as u64).checked_mul(512).ok_or("E_LIMIT: actual tracked original scatter views")?)?;
        let captures=sources.iter().map(|row|read_raw(row,asset,b,c)).collect::<Result<Vec<_>>>()?;
        let selected=inventory(&captures,asset,b,c)?;
        let part=&asset["components"][selected];
        let base=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: selected diagnostic native material")?)?;
        if rows(&asset["materials"])?.get(base).is_none_or(|row|row["id"]!="unmeasured-diagnostic-surface")||
            asset.pointer("/extras/asterionMeasuredScattering").is_some(){
            return Err("E_AUTHORITY: scattering acquisition does not replace an already owned material law".into());
        }
        let bytes=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(16384).ok_or("E_LIMIT: editable participating material candidate")?)?;
        b.charge(bytes.div_ceil(8)+64,c)?;
        let mut candidate=asset.clone();
        let palette=candidate["materials"].as_array_mut().ok_or("E_BINDING: actual native material palette")?;
        let slot=palette.len();
        let first=&captures[0];
        palette.push(material(first.extinction,first.extinction,first.phase));
        candidate["components"][selected]["material"]=json!(slot);
        let (bounds,estimate)=b.with_live_scope(|b|{
            let unit=load(&candidate,b,c)?;
            fit(&unit,&captures,b,c)
        })?;
        candidate["materials"][slot]=material(first.extinction,estimate,first.phase);
        let (boundary,scene)=b.with_live_scope(|b|{
            let actual=load(&candidate,b,c)?;
            let proofs=boundary_proof(&candidate,&actual,selected,b,c)?;
            validate(&actual,&captures,b,c)?;
            Ok(proofs)
        })?;
        let copy=captures.iter().try_fold(8192u64,|sum,row|->Result<u64>{
            let bytes=crate::native_program::value_bytes(&row.witness,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            sum.checked_add(bytes.checked_mul(2).ok_or("E_LIMIT: retained original and sealed scatter copy")?)
                .ok_or_else(||"E_LIMIT: retained native scatter proof, independent observations and editable result".into())
        })?;
        b.reserve(copy)?;
        let held=captures.iter().filter(|r|!r.fit).count();
        let preview=&captures.iter().find(|row|row.fit).ok_or("E_EVIDENCE: actual calibration preview fit source")?.witness["meter"];
        let mut proof=json!({"schema":PROOF,"frame":asset["frame"],"component":part["id"],
            "worldSurfaceSha256":boundary,"sceneOpticalGeometrySha256":scene,
            "originalWitnesses":captures.iter().map(|row|&row.witness).collect::<Vec<_>>(),
            "nativeMaterialLaw":candidate["materials"][slot]["nativeVolumeAbsorption"],"compatibleScatteringEnclosures":bounds,
            "heldoutUsedForFitting":false,"actualCameraTransportVerified":true,"fitOriginalObservations":captures.len()-held,
            "heldoutOriginalObservations":held,"renderLighting":lighting(preview,first.samples*2,first.ray_limit,&preview["nativeVolumePolicy"]),
            "conventionalReadback":REASON});
        proof["sealedReplayDigest"]=json!(seal(&proof,b,c)?);
        b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        candidate["extras"]["asterionMeasuredScattering"]=proof.clone();
        Ok(json!({"asset":candidate,"independentObservation":proof}))
    })?;
    b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(value)
}
pub(crate) fn verify_saved(asset:&Value,loaded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Value>{b.with_live_scope(|b|{
    let proof=&asset["extras"]["asterionMeasuredScattering"];
    let witnesses=rows(&proof["originalWitnesses"])?;
    if !(3..=64).contains(&witnesses.len())||proof["schema"]!=PROOF||proof["frame"]!=asset["frame"]||
        proof["heldoutUsedForFitting"]!=false||proof["actualCameraTransportVerified"]!=true||proof["conventionalReadback"]!=REASON{
        return Err("E_EVIDENCE: exact measured scattering authority and original radiometer closure".into());
    }
    b.reserve((witnesses.len()as u64).checked_mul(512).ok_or("E_LIMIT: reopened original scatter inventory")?)?;
    let captures=witnesses.iter().map(|row|capture(&row["meter"],&row["resource"],asset,b,c)).collect::<Result<Vec<_>>>()?;
    let target=inventory(&captures,asset,b,c)?;
    let slot=usize::try_from(asset["components"][target]["material"].as_u64().ok_or("E_BINDING: original scattering material identity")?)?;
    let first=&captures[0];
    let extent=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let (bounds,estimate)=b.with_live_scope(|b|{
        b.reserve(extent.checked_add(8192).ok_or("E_LIMIT: replayed actual participating scene calibration basis")?)?;
        let mut basis=asset.clone();
        basis["extras"].as_object_mut().ok_or("E_TYPE: actual original native optical proof store")?.remove("asterionMeasuredScattering");
        basis["materials"][slot]=material(first.extinction,first.extinction,first.phase);
        let unit=load(&basis,b,c)?;
        fit(&unit,&captures,b,c)
    })?;
    let (boundary,scene)=boundary_proof(asset,loaded,target,b,c)?;
    let expected=material(first.extinction,estimate,first.phase);
    let preview=&captures.iter().find(|row|row.fit).ok_or("E_EVIDENCE: actual original scattering preview source")?.witness["meter"];
    let replay=seal(proof,b,c)?;
    if proof["worldSurfaceSha256"]!=boundary.as_str()||proof["sceneOpticalGeometrySha256"]!=scene.as_str()||
        proof["component"]!=asset["components"][target]["id"]||proof["nativeMaterialLaw"]!=expected["nativeVolumeAbsorption"]||
        asset["materials"][slot]!=expected||proof["compatibleScatteringEnclosures"]!=json!(bounds)||
        proof["renderLighting"]!=lighting(preview,first.samples*2,first.ray_limit,&preview["nativeVolumePolicy"])||
        proof["sealedReplayDigest"]!=replay.as_str(){
        return Err("E_EVIDENCE: actual source scatter scene, material and separate metering authority must exactly reopen".into());
    }
    validate(loaded,&captures,b,c)?;
    let held=captures.iter().filter(|r|!r.fit).count();
    Ok(json!({"schema":"asterion.e03-native-saved-participating-medium/1",
        "state":"reopened-native-structure-and-original-radiance","mechanism":"isolated-reopened-native-single-scatter-radiometry",
        "worldSurfaceSha256":boundary,"sceneOpticalGeometrySha256":scene,"sealedReplayDigest":replay,
        "heldoutOriginalsReopened":held,"fitOriginalsReopened":captures.len()-held,"heldoutUsedForFitting":false,
        "conventionalExportAvailable":false}))
})}

#[cfg(test)]
mod future_original_radiometry{
    use super::*;
    use sha2::{Digest,Sha256};

    fn sha(bytes:&[u8])->String{format!("{:x}",Sha256::digest(bytes))}

    fn original(label:&str,partition:&str,to_light:Point,damage:f64)->Result<Value>{
        let extinction=[0.6f64,0.8,1.1];
        let scattering=[0.18,0.26,0.36];
        let g=0.25;
        // Independent homogeneous box analytic solution. The two camera
        // endpoints are outside; the signed directional lamp can arrive
        // from the far face, the near face, or the +X side. Neither the
        // renderer nor the inverse fit constructs these radiometer values.
        let cosine=to_light[2];
        let denominator:f64=1.+g*g-2.*g*cosine;
        let phase=(1.-g*g)/(4.*std::f64::consts::PI*denominator.powf(1.5));
        let answer=std::array::from_fn::<_,3,_>(|k|{
            let e=extinction[k];
            let integral=if cosine==1.{2.*(-2.*e).exp()}else if cosine== -1.{-(-4.*e).exp_m1()/(2.*e)}
                else{(-0.75*e).exp()*-(-2.*e).exp_m1()/e};
            scattering[k]*phase*integral+damage
        });
        let meter=json!({"schema":ORIGINAL,"measurementLaw":ORIGIN_LAW,"frame":"metered","component":"specimen",
            "partition":partition,"unclipped":true,"qualifiedBlackBackdrop":true,
            "meterCalibrationSha256":sha(label.as_bytes()),
            "specimenPhaseAndExtinctionCalibrationSha256":sha(b"independent ballistic and phase bench"),
            "cameraOriginWorldMetres":[0.25,0.125,0.],"cameraDirectionWorld":[0,0,1.],"cameraExtentMetres":4.,
            "lightDirectionWorld":to_light,"incidentLinearRgb":[1.,1.,1.],"scatteredLinearRgb":answer,
            "maximumScatteredLinearRgbError":([0.0003;3]),"extinctionInverseMetresLinearRGB":extinction,
            "maximumRelativeDirectionCosineError":0.001,"phaseAnisotropy":g,
            "maximumCompatibleScatteringWidthInverseMetresLinearRGB":([0.05;3]),
            "nativeVolumePolicy":{"schema":"asterion.native-posed-homogeneous-absorption/1",
                "maximumIndependentShellPairs":1000,"maximumCrossingsPerRay":32,"maximumPathLengthUncertaintyMetres":1e-7},
            "baseSamplesPerChord":24,"maximumNativeRays":1024});
        let bytes=serde_json::to_vec(&meter)?;
        let digest=sha(&bytes);
        Ok(json!({"sha256":digest,"resourcePin":{"namespace":"meter-catalogue","revision":sha(label.as_bytes()),
            "object":label,"sha256":digest},"bytes":{"nativeBytes":bytes}}))
    }

    #[test]
    fn native_scatter_acquisition_refits_only_fit_rays_and_replays_untouched_originals()->Result<()>{
        let scene=json!({"frame":"metered","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":"specimen","material":0,
                "vertices":[[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.],
                    [-1.,-1.,3.],[1.,-1.,3.],[1.,1.,3.],[-1.,1.,3.]],
                "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],[1,2,6],[1,6,5],
                    [2,3,7],[2,7,6],[3,0,4],[3,4,7]]}]});
        let a=original("forward","fit",[0.,0.,1.],0.)?;
        let z=original("reverse","fit",[0.,0.,-1.],0.)?;
        let held=original("perpendicular","heldout",[1.,0.,0.],0.)?;
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<28,1<<33);
        let result=acquire(&scene,&json!([a,z,held]),&mut b,&c)?;
        let recovered=vector3(&result["independentObservation"]["nativeMaterialLaw"]["scatteringInverseMetresLinearRGB"])?;
        assert!(recovered.into_iter().zip([0.18,0.26,0.36]).all(|(got,actual)|((got-actual)as f32).abs()<0.015));
        let exact=load(&result["asset"],&mut b,&c)?;
        let replay=verify_saved(&result["asset"],&exact,&mut b,&c)?;
        assert_eq!(replay["heldoutOriginalsReopened"],1);
        assert_eq!(replay["fitOriginalsReopened"],2);
        let mut reassigned=result["asset"].clone();
        let authored_slot=reassigned["components"][0]["material"].as_u64().unwrap();
        assert_ne!(authored_slot,0);
        let mut assignments=vec![authored_slot;12];
        assignments[0]=0;
        reassigned["components"][0]["faceMaterials"]=json!(assignments);
        let failure=load(&reassigned,&mut b,&c).err().expect("face must retain the measured medium");
        assert!(failure.to_string().contains("actual measured participating medium must retain"));
        let damaged=original("invalid perpendicular","heldout",[1.,0.,0.],0.01)?;
        let aliased=original("invalid repeated angle","heldout",[0.,0.,1.],0.)?;
        for replacement in [damaged,aliased]{
            let mut independent=Budget::new(1<<28,1<<33);
            assert!(acquire(&scene,&json!([a,z,replacement]),&mut independent,&c).is_err());
        }
        Ok(())
    }
}
