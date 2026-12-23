//! Metered E03 native slab acquisition. Fit only Beer coefficients against
//! independent original through-path measurements. Relative indices,
//! normal thickness and angular gauge come from a separate calibration.
use super::{dielectric_slab::{transmission_channel,Law},directional_shadow,json,measured_mirror::{boundary_proof,load,Geometry},
    vector3,NativeAsset,NativeView,Result,Value};
use crate::{native_geometry::Point,owned_inference::Budget};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

const ORIGINAL:&str="asterion.e03-calibrated-parallel-dielectric-slab-original/1";
pub(super) const PROOF:&str="asterion.observed-native-parallel-dielectric-slab/1";
pub(super) const REASON:&str="not-claimed-for-native-angular-dielectric-transmission";
const FIELDS:[&str;15]=["schema","frame","component","partition","cameraOriginWorldMetres",
    "emitterWorldMetres","surfaceProbeWorldMetres","maximumProbeRegistrationErrorMetres","maximumIncidentCosineError",
    "meterCalibrationSha256","specimenCalibrationSha256","normalThicknessMetres","relativeRefractiveIndexLinearRGB",
    "incidentLinearRgb","transmittedLinearRgb"];
fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: actual dielectric original collection".into())}
fn name(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or_else(||"E_EVIDENCE: exact named original dielectric scope".into())}
fn sha(v:&Value)->Result<&str>{name(v).and_then(|s|if s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)){
    Ok(s)}else{Err("E_EVIDENCE: exact original dielectric calibration digest".into())})}
fn point(value:&Value)->Result<Point>{Ok(vector3(value)?.map(f64::from))}
fn calibration(thickness:f64,index:Point,absorption:Point)->Value{
    json!({"schema":"asterion.native-parallel-dielectric-slab-transmission/1","relativeRefractiveIndexLinearRGB":index,
        "normalThicknessMetres":thickness,"inverseMetresLinearRGB":absorption})
}
struct Original{
    witness:Value,pane:usize,fit:bool,cosine:f64,error:f64,
    emitter_distance:f64,camera:[f32;3],direction:Point,accept:[[f64;2];3],
    thickness:f64,index:Point,
}
fn observe(v:&Value,pin:&Value,asset:&Value,geometry:&Geometry<'_>,b:&mut Budget,c:&AtomicBool)->Result<Original>{
    b.charge(192,c)?;
    if v["schema"]!=ORIGINAL||v["frame"]!=asset["frame"]{
        return Err("E_EVIDENCE: calibrated original dielectric radiometer frame".into());
    }
    for key in ["namespace","revision","object"]{name(&pin[key])?;}
    sha(&pin["sha256"])?;sha(&v["meterCalibrationSha256"])?;sha(&v["specimenCalibrationSha256"])?;
    if v["meterCalibrationSha256"]==v["specimenCalibrationSha256"]{
        return Err("E_EVIDENCE: independent slab thickness/index versus transmitted radiance calibration".into());
    }
    let fit=match v["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Err("E_EVIDENCE: actual dielectric original partition".into())};
    let tolerance=v["maximumProbeRegistrationErrorMetres"].as_f64().filter(|x|*x>0.&&*x<=0.001)
        .ok_or("E_EVIDENCE: registered native optical probe position uncertainty")?;
    let error=v["maximumIncidentCosineError"].as_f64().filter(|x|*x>0.&&*x<=0.02)
        .ok_or("E_EVIDENCE: actual normalized incidence calibration uncertainty")?;
    let camera=vector3(&v["cameraOriginWorldMetres"])?;
    let (pane,cosine,direction,emitter_distance)=geometry.registered_slab_segment(name(&v["component"])?,camera.map(f64::from),
        point(&v["surfaceProbeWorldMetres"])?,point(&v["emitterWorldMetres"])?,tolerance,b,c)?;
    if cosine-error<=0.{return Err("E_UNIDENTIFIED: near-tangent original does not resolve dielectric incidence".into());}
    let thickness=v["normalThicknessMetres"].as_f64().filter(|x|*x>0.&&*x<=f64::from(f32::MAX)).ok_or("E_RANGE: original normal thickness")?;
    let thickness=f64::from(thickness as f32);
    let index=point(&v["relativeRefractiveIndexLinearRGB"])?;
    Law::read(&calibration(thickness,index,[0.;3]))?;
    let incident=point(&v["incidentLinearRgb"])?;
    let measured=point(&v["transmittedLinearRgb"])?;
    let uncertainty=point(&v["maximumTransmittedLinearRgbError"])?;
    let mut accept=[[0.;2];3];
    for k in 0..3{
        if incident[k]<=0.||measured[k]<=uncertainty[k]||uncertainty[k]<=0.||uncertainty[k]>incident[k]*0.05||
            measured[k]-uncertainty[k]>incident[k]{
            return Err("E_EVIDENCE: positive independently separated signal above the absolute calibration noise floor".into());
        }
        accept[k]=[(measured[k]-uncertainty[k])/incident[k],((measured[k]+uncertainty[k])/incident[k]).min(1.)];
    }
    let mut meter=serde_json::Map::new();
    for key in FIELDS.into_iter().chain(["maximumTransmittedLinearRgbError"]){meter.insert(key.to_owned(),v[key].clone());}
    let resource=json!({"namespace":pin["namespace"],"revision":pin["revision"],"object":pin["object"],"sha256":pin["sha256"]});
    Ok(Original{witness:json!({"resource":resource,"meter":meter}),pane,fit,cosine,error,camera,direction,emitter_distance,accept,
        thickness,index})
}
fn read(raw:&Value,asset:&Value,geometry:&Geometry<'_>,b:&mut Budget,c:&AtomicBool)->Result<Original>{
    b.with_live_scope(|b|{
        if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual original metering bytes".into());}
        let (meter,sha)=super::volume_acquisition::parse_original(raw,b,c)?;
        b.reserve(crate::native_program::value_bytes(&meter,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let pin=&raw["resourcePin"];
        if raw["sha256"]!=sha.as_str()||pin["sha256"]!=sha.as_str(){return Err("E_EVIDENCE: native dielectric original pin changed".into());}
        observe(&meter,pin,asset,geometry,b,c)
    })
}
fn inverse(cosine:f64,index:f64,thickness:f64,target:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    // At an admissible observed positive endpoint the branch is monotone
    // decreasing. Exponential underflow is below that endpoint, not
    // evidence of an infinite extinction coefficient.
    let f=|depth|transmission_channel(cosine,index,depth*thickness);
    let maximum=f64::from(f32::MAX);
    let mut lo=0.;let mut hi=(1./thickness).min(maximum);
    while f(hi)>target{
        b.charge(192,c)?;
        if hi>=maximum{return Err("E_UNIDENTIFIED: metered dielectric extinction bound outside native coefficient range".into());}
        hi=(hi*2.).min(maximum);
    }
    for _ in 0..64{
        b.charge(192,c)?;
        let mid=lo+(hi-lo)*0.5;
        if f(mid)>target{lo=mid;}else{hi=mid;}
    }
    Ok([lo,hi])
}
fn fit(rows:&[Original],b:&mut Budget,c:&AtomicBool)->Result<([[f64;2];3],Point)>{
    let first=rows.first().ok_or("E_EVIDENCE: actual separate dielectric originals")?;
    let mut raw_ids=BTreeSet::new();let mut calibrations=BTreeSet::new();
    let mut fitting=Vec::new();let mut withheld=Vec::new();
    for original in rows{
        b.charge(256,c)?;
        if original.pane!=first.pane||original.index!=first.index||original.thickness!=first.thickness||
            original.witness["meter"]["specimenCalibrationSha256"]!=first.witness["meter"]["specimenCalibrationSha256"]||
            !raw_ids.insert(sha(&original.witness["resource"]["sha256"])?)
            ||!calibrations.insert(sha(&original.witness["meter"]["meterCalibrationSha256"])?){
            return Err("E_EVIDENCE: distinct raw meter originals for one separately calibrated physical dielectric".into());
        }
        if original.fit{fitting.push(original);}else{withheld.push(original);}
    }
    b.charge((rows.len()as u64).checked_pow(2).and_then(|v|v.checked_mul(32)).ok_or("E_LIMIT: dielectric angular partition comparisons")?,c)?;
    let distinct=|a:&Original,z:&Original|(a.cosine-z.cosine).abs()>a.error+z.error;
    if fitting.len()<2||withheld.is_empty()||!fitting.iter().any(|a|fitting.iter().any(|z|distinct(a,z)))||
        withheld.iter().any(|z|fitting.iter().any(|a|!distinct(a,z))){
        return Err("E_EVIDENCE: resolved independent fit and held-out incidence angles".into());
    }
    let mut range=[[0.,f64::from(f32::MAX)];3];
    for original in fitting{
        for (k,result) in range.iter_mut().enumerate(){
            let index=first.index[k];let cos=original.cosine;let [low,high]=original.accept[k];
            let clear=transmission_channel(cos,index,0.);
            if clear<low{return Err("E_UNACCEPTED: original slab meter exceeds passive unabsorbed throughput".into());}
            let minimum=if high<clear{inverse(cos,index,first.thickness,high,b,c)?[0]}else{0.};
            let maximum=inverse(cos,index,first.thickness,low,b,c)?[1];
            *result=[result[0].max(minimum),result[1].min(maximum)];
            if result[0]>result[1]{return Err("E_UNACCEPTED: separate original rays do not admit one native absorption profile".into());}
        }
    }
    Ok((range,range.map(|[a,z]|a+(z-a)*0.5)))
}
pub(super) fn lighting()->Value{json!({"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
    "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":2_000_000,
        "maximumIntersectionsPerRay":32,"surfaceBiasMetres":0,"allowDielectricSlabTransmission":true}})}
fn replay(loaded:&NativeAsset,row:&Original,b:&mut Budget,c:&AtomicBool)->Result<[f32;3]>{
    b.with_live_scope(|b|{
        let view=NativeView::from_value(&json!({"lighting":lighting()}))?;
        let policy=view.directional_shadow.ok_or("E_BINDING: actual calibrated dielectric view")?;
        let grant=b.max_work.saturating_sub(b.work);let memory=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
        let mut work=0;
        b.charge(grant,c)?;
        let actual=(||->Result<_>{
            let mut shadow=directional_shadow::Shadow::new(&loaded.asset,&view,policy,memory,&mut work,grant,c)?;
            shadow.camera_transmission(row.camera,row.direction,row.emitter_distance,&mut work,grant,c)
        })();
        b.settle_admitted_work(grant,work)?;
        let actual=actual?;
        if actual.into_iter().zip(row.accept).any(|(x,[lo,hi])|!x.is_finite()||f64::from(x)<lo||f64::from(x)>hi){
            return Err("E_UNACCEPTED: freshly reopened actual dielectric ray fails independently metered original transmission".into());
        }
        Ok(actual)
    })
}
fn seal(proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{b.with_live_scope(|b|{
    let extent=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: independently enrolled dielectric seal")?)?;b.charge(extent.div_ceil(8)+64,c)?;
    crate::operative::digest("e03-native-parallel-dielectric-original-replay/v1",&json!({
        "frame":proof["frame"],"component":proof["component"],"worldSurface":proof["worldSurfaceSha256"],
        "worldScene":proof["sceneOpticalGeometrySha256"],"law":proof["nativeMaterialLaw"],
        "observations":proof["originalWitnesses"],"fitEnclosures":proof["compatibleAbsorptionEnclosures"],
        "light":proof["renderLighting"]}))
})}
pub(crate) fn acquire(asset:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let inputs=list(originals)?;
        if !(3..=64).contains(&inputs.len()){return Err("E_LIMIT: actual original dielectric metering inventory".into());}
        b.reserve((inputs.len()as u64).checked_mul(16384).ok_or("E_LIMIT: actual tracked original dielectric evidence")?)?;
        let captures=b.with_live_scope(|b|{
            let loaded=load(asset,b,c)?;let geometry=Geometry::new(asset,&loaded,b,c)?;
            inputs.iter().map(|input|read(input,asset,&geometry,b,c)).collect::<Result<Vec<_>>>()
        })?;
        let first=captures.first().ok_or("E_EVIDENCE: actual dielectric clip specimen")?;
        let part=&asset["components"][first.pane];
        let slot=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: actual dielectric material authority")?)?;
        if !part["faceMaterials"].is_null()||list(&asset["materials"])?.get(slot).is_none_or(|m|m["id"]!="unmeasured-diagnostic-surface"){
            return Err("E_AUTHORITY: no overwrite of authored material region for measured dielectric acquisition".into());
        }
        let (enclosures,absorption)=fit(&captures,b,c)?;
        let law=calibration(first.thickness,first.index,absorption.map(|v|f64::from(v as f32)));
        Law::read(&law)?;
        let extent=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_add(8192).ok_or("E_LIMIT: native measured dielectric editable result")?)?;
        let mut result=asset.clone();
        let materials=result["materials"].as_array_mut().ok_or("E_TYPE: native editable material palette")?;
        let next=materials.len();
        materials.push(json!({"id":"qualified-measured-native-parallel-dielectric","base_color":[1,1,1,0],
            "alphaMode":"BLEND","nativeDielectricSlabTransmission":law}));
        result["components"][first.pane]["material"]=json!(next);
        let reopened=load(&result,b,c)?;
        let (boundary,geometry)=boundary_proof(&result,&reopened,first.pane,b,c)?;
        for original in &captures{replay(&reopened,original,b,c)?;}
        b.reserve((captures.len()as u64).checked_mul(16384).ok_or("E_LIMIT: retained calibrated dielectric observation field")?)?;
        let heldout=captures.iter().filter(|v|!v.fit).count();
        let mut proof=json!({"schema":PROOF,"component":part["id"],"frame":asset["frame"],
            "nativeMaterialLaw":law,"worldSurfaceSha256":boundary,"sceneOpticalGeometrySha256":geometry,
            "originalWitnesses":captures.iter().map(|v|&v.witness).collect::<Vec<_>>(),
            "compatibleAbsorptionEnclosures":enclosures,"fitOriginalObservations":captures.len()-heldout,
            "heldoutOriginalObservations":heldout,"heldoutUsedForFitting":false,"actualCameraTransportVerified":true,
            "renderLighting":lighting(),"conventionalReadback":REASON});
        proof["sealedReplayDigest"]=json!(seal(&proof,b,c)?);
        b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        result["extras"]["asterionMeasuredDielectricSlab"]=proof.clone();
        Ok(json!({"asset":result,"independentObservation":proof}))
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(out)
}
pub(crate) fn verify_saved(asset:&Value,loaded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Value>{b.with_live_scope(|b|{
    let proof=&asset["extras"]["asterionMeasuredDielectricSlab"];
    let rows=list(&proof["originalWitnesses"])?;
    if !(3..=64).contains(&rows.len())||proof["schema"]!=PROOF||proof["frame"]!=asset["frame"]||proof["heldoutUsedForFitting"]!=false||
        proof["actualCameraTransportVerified"]!=true||proof["renderLighting"]!=lighting(){
        return Err("E_EVIDENCE: actual retained metered dielectric scope and original witness roster".into());
    }
    let geometry=Geometry::new(asset,loaded,b,c)?;
    b.reserve((rows.len()as u64).checked_mul(16384).ok_or("E_LIMIT: independent dielectric re-open metering")?)?;
    let captures=rows.iter().map(|row|observe(&row["meter"],&row["resource"],asset,&geometry,b,c)).collect::<Result<Vec<_>>>()?;
    let first=captures.first().ok_or("E_EVIDENCE: actual dielectric original evidence")?;
    let (enclosures,absorption)=fit(&captures,b,c)?;
    let (boundary,scene)=boundary_proof(asset,loaded,first.pane,b,c)?;
    let digest=seal(proof,b,c)?;
    if proof["sealedReplayDigest"]!=digest.as_str()||proof["worldSurfaceSha256"]!=boundary.as_str()||
        proof["sceneOpticalGeometrySha256"]!=scene.as_str()||asset["components"][first.pane]["id"]!=proof["component"]||
        proof["compatibleAbsorptionEnclosures"]!=json!(enclosures)||
        proof["nativeMaterialLaw"]!=calibration(first.thickness,first.index,absorption.map(|v|f64::from(v as f32))){
        return Err("E_EVIDENCE: exact physical pane, scene, angular extinction and original seal must re-open".into());
    }
    for original in &captures{replay(loaded,original,b,c)?;}
    let held=captures.iter().filter(|v|!v.fit).count();
    Ok(json!({"schema":"asterion.e03-native-saved-parallel-dielectric-slab/1",
        "state":"reopened-native-structure-and-original-radiance","mechanism":"isolated-reopened-native-angular-through-rays",
        "worldSurfaceSha256":boundary,"sceneOpticalGeometrySha256":scene,"sealedReplayDigest":digest,
        "heldoutOriginalsReopened":held,"fitOriginalsReopened":captures.len()-held,"heldoutUsedForFitting":false,
        "conventionalExportAvailable":false}))
})}

#[cfg(test)]
mod fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn actual_bounded_dielectric_originals_fit_native_extinction_but_refuse_bad_heldout_and_scene(){
        let c=AtomicBool::new(false);
        let mesh=json!({"frame":"lab","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":"pane","material":0,"vertices":[[-2,-1,0],[2,-1,0],[0,2,0]],"triangles":[[0,1,2]]}]});
        let thickness=0.25f64;let eta=[1.25,1.5,2.];let attenuation=[0.6,1.2,2.4];
        let raw=|order:u8,slope:f64,offset:f64|->Result<Value>{
            let c=1./1f64.hypot(slope);
            // Independently predicted transmitted radiometer via explicit
            // finite incoherent summation, not the producer's inverse law.
            let expected=std::array::from_fn::<_,3,_>(|k|{
                let ct=libm::cos(libm::asin(libm::sqrt(1.-c*c)/eta[k]));
                let reflect=[((c-eta[k]*ct)/(c+eta[k]*ct)).powi(2),((eta[k]*c-ct)/(eta[k]*c+ct)).powi(2)];
                let through=libm::exp(-attenuation[k]*thickness/ct);
                0.5*reflect.into_iter().map(|r|(0..128).map(|bounce|
                    (1.-r).powi(2)*through.powi(1+2*bounce)*r.powi(2*bounce)).sum::<f64>()).sum::<f64>()+offset
            });
            let data=serde_json::to_vec(&json!({"schema":ORIGINAL,"frame":"lab","component":"pane",
                "partition":if order<=2{"fit"}else{"heldout"},"cameraOriginWorldMetres":[-slope,0,1],
                "emitterWorldMetres":[slope,0,-1],"surfaceProbeWorldMetres":[0,0,0],
                "maximumProbeRegistrationErrorMetres":0.00001,"maximumIncidentCosineError":0.001,
                "meterCalibrationSha256":format!("{order:064x}"),"specimenCalibrationSha256":"a".repeat(64),
                "normalThicknessMetres":thickness,"relativeRefractiveIndexLinearRGB":eta,"incidentLinearRgb":[1,1,1],
                "transmittedLinearRgb":expected,"maximumTransmittedLinearRgbError":[0.0001,0.0001,0.0001]}))?;
            let digest=super::super::hash(&data);
            Ok(json!({"bytes":{"nativeBytes":data},"sha256":digest,"resourcePin":{
                "namespace":"optical-meter","revision":"enrolled-independent","object":format!("scope-{order}"),"sha256":digest}}))
        };
        let fit1=raw(1,0.,0.).unwrap();let fit2=raw(2,0.75,0.).unwrap();let hold=raw(3,1.4,0.).unwrap();
        let mut b=Budget::new(64<<20,200_000_000);
        let candidate=acquire(&mesh,&json!([fit1,fit2,hold]),&mut b,&c).unwrap();
        let proof=&candidate["independentObservation"];
        let fit=point(&proof["nativeMaterialLaw"]["inverseMetresLinearRGB"]).unwrap();
        assert!(fit.into_iter().zip(attenuation).all(|(a,z)|(a-z).abs()<0.005));
        assert_eq!(proof["heldoutUsedForFitting"],false);
        let native=load(&candidate["asset"],&mut b,&c).unwrap();
        let reopened=verify_saved(&candidate["asset"],&native,&mut b,&c).unwrap();
        assert_eq!(reopened["heldoutOriginalsReopened"],1);
        assert!(native.describe()["measuredNativeDielectricSlabPreview"].is_object());
        let bad=raw(3,1.4,0.03).unwrap();
        assert!(acquire(&mesh,&json!([fit1,fit2,bad]),&mut b,&c).is_err());
        let mut failed=candidate["asset"].clone();
        let altered=&mut failed["extras"]["asterionMeasuredDielectricSlab"];
        altered["originalWitnesses"][2]["meter"]["transmittedLinearRgb"][1]=json!(0.1);
        altered["sealedReplayDigest"]=json!(seal(altered,&mut b,&c).unwrap());
        assert!(verify_saved(&failed,&native,&mut b,&c).is_err());
    }
}
