//! Optional independently measured registration collar. No snapping,
//! synthetic gap ramps, or substitution of caller geometry.
use super::{count,positive,size,tuple,Piece,Point,Range,RationalVertex};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(super) const FAMILY:&str="independently-measured-registration-collar";
fn key(v:&Value)->bool{v.as_str().is_some_and(|s|!s.is_empty()&&s.len()<=256)}
pub(super) fn read(grant:&Value,request:&Value,index:usize,vertices:&mut usize,faces:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(Piece,Value)>>{
    let policy=&grant["registrationCollar"];
    let pair=&request["retainedBodyAttachment"]["registrationCollar"];
    let fit=&pair["fit"];let heldout=&pair["heldout"];
    if policy["schema"]!="asterion.character-measured-registration-collar-policy/1"||fit["partition"]!="fit"||heldout["partition"]!="heldout"{
        return Err("E_SCOPE: separately enrolled independent metric collar fit and heldout originals".into());
    }
    let identity=["evidenceRoot","sourceMediaSha256","sourceWork","captureLineage"];
    for (record,pin,role,domain) in [(fit,&policy["fit"],"asterion.character-measured-registration-collar/1","K01-measured-registration-collar/v1"),
        (heldout,&policy["heldout"],"asterion.character-measured-registration-collar-holdout/1","K01-measured-registration-collar-holdout/v1")]{
        let _=super::super::digest_pin(&record["sourceMediaSha256"])?;
        if record["schema"]!=role||record["epistemic"]!="measured-metric-native-correspondence"||
            record["restCandidateDigest"]!=grant["candidateDigest"]||record["registeredTargetStateSha256"]!=grant["registeredTargetStateSha256"]||
            record["characterForm"]!=grant["characterForm"]||record["component"]!=grant["component"]||
            record["frame"]!=request["frame"]||record["units"]!="m"||!identity.iter().all(|v|key(&record[*v]))||
            record["evidenceRoot"]!=pin["evidenceRoot"]||record["sourceMediaSha256"]!=pin["sourceMediaSha256"]||
            record["evidenceRoot"]==grant["evidenceRoot"]||super::super::body_rig::digest(domain,record,b,c)?
                !=pin["recordDigest"].as_str().ok_or("E_SCOPE: exact collar source content digest")?{
            return Err("E_SCOPE: actual survey records must identify the same retained anatomy and registered target state".into());
        }
        let original_inputs=request["vertices"].as_array().into_iter().flatten()
            .chain(["occlusionCapture","shapeReference"].into_iter().filter_map(|key|request.get(key)))
            .chain(request["textureCaptures"].as_array().into_iter().flatten())
            .chain(super::prior_completion_captures(request)).filter(|v|!v.is_null());
        for measured in original_inputs{
            b.charge(32,c)?;
            if super::attached_rig::overlaps_capture(record,measured,b,c)?{
                return Err("E_EVIDENCE: collar survey overlaps hidden patch acquisition or checks".into());
            }
        }
        for pose in super::attached_pose::originals(&request["retainedBodyAttachment"]["poseObservation"]){
            if super::attached_rig::overlaps_capture(record,pose,b,c)?{
                return Err("E_EVIDENCE: collar survey overlaps the registered alternate pose".into());
            }
        }
    }
    if super::attached_rig::overlaps_capture(fit,heldout,b,c)?{
        return Err("E_EVIDENCE: distinct independently measured collar acquisition and check sources".into());
    }
    let measured=&fit["geometry"];
    let n=measured["triangles"].as_array().ok_or("E_BINDING: original measured collar triangle incidence")?.len();
    if n==0||n>*faces{return Err("E_LIMIT: admitted original measured collar faces".into());}
    b.reserve(u64::try_from(n)?.checked_mul(16).ok_or("E_LIMIT: measured collar original face addresses")?)?;
    let source=Piece::read(FAMILY,index,index,measured,None,(0..n).collect(),&request["frame"],vertices,faces,b,c)?;
    let min=count(&policy["minimumInteriorChecksPerFace"])?;
    let maximum=size(&policy["maximumCheckSamples"])?;
    let tolerance=positive(&policy["maximumHeldoutCoordinateErrorMetres"])?;
    if min==0||maximum>1_048_576||min.checked_mul(n).is_none_or(|required|required>maximum){
        return Err("E_LIMIT: admitted independent registration collar samples per face".into());
    }
    let rows=heldout["samples"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_LIMIT: actual independent collar sample count")?;
    let result=b.with_live_scope(|b|->Result<Option<(usize,f64)>>{
        b.reserve(u64::try_from(n)?.checked_mul(16).ok_or("E_LIMIT: measured collar check counters")?)?;
        let mut supported=vec![0usize;n];let mut locations=BTreeSet::new();let mut worst=0f64;
        for check in rows{
            b.charge(96,c)?;
            let face=count(&check["face"])?;
            let triangle=*source.faces.get(face).ok_or("E_BINDING: collar check must address an original oriented triangle")?;
            let weights=tuple::<3>(&check["barycentric"])?;
            if check["state"]!="observed-registered-metric"||weights.iter().any(|v|*v<=0.||*v>=1.)||
                check["sourceVertexIndices"]!=json!(triangle){
                return Err("E_BINDING: independent collar check must address the exact oriented original face interior".into());
            }
            b.reserve(128)?;
            if !locations.insert((face,weights.map(f64::to_bits))){
                return Err("E_EVIDENCE: duplicate check on one actual collar position".into());
            }
            let measured:Point=tuple(&check["position"])?;
            let allowance=positive(&check["maximumPositionErrorMetres"])?;
            let remaining=Range::exact(tolerance).sub(Range::exact(allowance));
            if !remaining.defined||remaining.low<=0.{return Ok(None);}
            let expected=RationalVertex::from_binary64_barycentric(triangle.map(|i|source.vertices[i]),weights,b,c)?;
            let observed=RationalVertex::from_binary64(measured,b,c)?;
            if !expected.within_coordinate_error(&observed,remaining.low,b,c)?{return Ok(None);}
            let (_,position)=expected.presentation(b,c)?;
            for k in 0..3{
                let displacement=Range::interval(position[k][0],position[k][1]).sub(Range::exact(measured[k]));
                if !displacement.defined{return Ok(None);}
                let bound=Range::exact(displacement.low.abs().max(displacement.high.abs())).add(Range::exact(allowance));
                if !bound.defined||bound.high>tolerance{return Ok(None);}
                worst=worst.max(bound.high);
            }
            supported[face]+=1;
        }
        Ok(supported.iter().all(|v|*v>=min).then_some((locations.len(),worst)))
    })?;
    let Some((verified,worst))=result else{return Ok(None);};
    b.reserve(2048)?;
    Ok(Some((source,json!({"schema":"asterion.character-verified-measured-registration-collar/1",
        "sourcePatchIndex":index,"fitOriginal":policy["fit"],"independentHeldoutOriginal":policy["heldout"],
        "actualOriginalFaceCount":n,"actualDistinctHeldoutInteriorChecks":verified,
        "maximumHeldoutCoordinateDifferenceWithMeasurementUncertaintyMetres":worst,
        "heldoutUsedForFitting":false,"bridgingGeometrySynthesized":false,"canonicalMutation":false}))))
}
