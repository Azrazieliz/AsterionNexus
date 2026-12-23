//! Recover native local joint rotation/translation directly from independent
//! calibrated bone-local fiducials. Spare landmarks and the surface bank are
//! validators, never inputs to the rigid optimization.
use super::*;
use crate::owned_character_completion::{independent_metric_captures,register_original_metric_frame};
use std::collections::BTreeMap;

type Rotation=[[f64;3];3];
const SCHEMA:&str="asterion.character-measured-alternate-observed-joint-pose/1";
const DOMAIN:&str="K01-measured-body-alternate-joint-marker-pose/v1";

fn rotation(value:&Value)->Result<Rotation>{
    let rows=value.as_array().filter(|v|v.len()==3).ok_or("E_RIG: emitted proper original joint rotation")?;
    Ok([tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?])
}
fn rotate(r:Rotation,v:Point)->Point{r.map(|row|dot(row,v))}
fn transpose(a:Rotation)->Rotation{std::array::from_fn(|i|std::array::from_fn(|j|a[j][i]))}
fn product(a:Rotation,z:Rotation)->Rotation{let z=transpose(z);a.map(|row|z.map(|column|dot(row,column)))}

fn spherical_residual(r:Rotation,t:Point,local:Point,observed:Point,sigma:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    use crate::owned_mechanics::interval::{sqrt_range,Range};
    let r=r.map(|row|row.map(Range::exact));let p=local.map(Range::exact);let z=observed.map(Range::exact);
    let mut squared=Range::exact(0.);
    for axis in 0..3{b.charge(96,c)?;let mut norm=Range::exact(t[axis]).sub(z[axis]);
        for k in 0..3{norm=norm.add(r[axis][k].mul(p[k]));}squared=squared.add(norm.square());}
    let norm=sqrt_range(squared,b,c)?.add(Range::exact(sigma));
    if !norm.defined{return Err("E_NUMERIC: original joint-marker position residual must stay finite".into());}Ok(norm.high)
}

pub(super) fn schema()->&'static str{SCHEMA}

pub(super) fn recover(rig:&Value,pose:&Value,policy:&Value,outer_seen:&mut BTreeSet<String>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let reg=&policy["markerPoseRecovery"];
    if pose["schema"]!=SCHEMA||reg["schema"]!="asterion.character-observed-joint-pose-recovery-policy/1"||!pose["joints"].is_null(){
        return Err("E_EVIDENCE: directly observed joint recovery must not substitute caller-supplied pose controls".into());
    }
    let markers=&rig["jointMarkerCatalog"];
    if digest("K01-rest-rig-local-joint-marker-catalog/v1",markers,b,c)?!=digest_pin(&reg["restMarkerCatalogDigest"])?
        ||digest(DOMAIN,&pose["jointMarkerObservations"],b,c)?!=digest_pin(&pose["registeredPoseSha256"])?{
        return Err("E_INTEGRITY: exact signed original joint-marker coordinates and acquisition digest".into());
    }
    let joints=rig["joints"].as_array().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_RIG: actual registered Character joint roster")?;
    let catalog=markers.as_object().filter(|v|v.len()==joints.len()).ok_or("E_RIG: complete independently calibrated local marker catalog")?;
    let observed=pose["jointMarkerObservations"].as_object().filter(|v|v.len()==joints.len()).ok_or("E_RIG: signed observations for the complete Character pose")?;
    let maximum=size(&reg["maximumMarkersPerJoint"])?;let aggregate=size(&reg["maximumMarkersPerPose"])?;
    let sigma_limit=positive(&reg["maximumMarkerErrorMetres"])?;
    if maximum>1024||aggregate>65536{return Err("E_LIMIT: actual Character marker recovery admission".into());}
    let alignment=&reg["registration"];
    if alignment["schema"]!="asterion.character-proper-rigid-differential-registration/1"{
        return Err("E_SCOPE: require explicit proper rigid capture attachment and independent check policy".into());
    }
    let mut poses=Vec::<(Rotation,Point)>::new();let mut controls=Vec::new();let mut proofs=Vec::new();let mut used=0usize;
    let mut ancestry=[BTreeSet::<&str>::new(),BTreeSet::new()];
    for (i,joint) in joints.iter().enumerate(){
        let id=key(&joint["id"])?;
        if tuple::<3>(&joint["scale"])?!=[1.;3]{return Err("E_SCOPE: marker pose recovery does not claim nonrigid joint scale".into());}
        let parent=if joint["parent"].is_null(){None}else{Some(count(&joint["parent"])?)};
        if parent.is_some_and(|p|p>=i){return Err("E_RIG: actual parent-before-child hierarchy for observed articulated pose".into());}
        let local=catalog.get(id).and_then(Value::as_object).filter(|v|v.len()>=3&&v.len()<=maximum)
            .ok_or("E_RIG: actual calibrated joint's fixed local marker positions")?;
        let observations=observed.get(id).and_then(Value::as_array).filter(|v|(4..=maximum).contains(&v.len()))
            .ok_or("E_EVIDENCE: each changing joint needs a unique supported pose in independent actual captures")?;
        used=used.checked_add(observations.len()).filter(|n|*n<=aggregate).ok_or("E_LIMIT: aggregate original markers per Character pose")?;
        b.reserve(u64::try_from(observations.len())?.checked_mul(1920).ok_or("E_LIMIT: native marker pose fitting and evidence")?)?;
        let mut xyz=Vec::new();let mut world=Vec::new();let mut mask=Vec::new();let mut independent=BTreeMap::new();
        let mut heldout=Vec::new();let mut measurement=Vec::new();let mut uniqueness=BTreeSet::new();let mut evidence_rows=Vec::new();
        for row in observations{
            b.charge(160,c)?;
            let marker=key(&row["marker"])?;let fixed=tuple::<3>(local.get(marker).ok_or("E_SCOPE: marker lies outside the signed native joint catalog")?)?;
            let source=digest_pin(&row["sourceMediaSha256"])?;
            let role=match row["partition"].as_str(){Some("fit")=>0,Some("heldout")=>1,_=>return Err("E_EVIDENCE: exact original marker fit/holdout roles".into())};
            if !uniqueness.insert((marker,role)){return Err("E_EVIDENCE: original marker contributes at most once to each independent role".into());}
            let line=row["captureLineage"].as_array().filter(|v|!v.is_empty()&&v.len()<=64).ok_or("E_EVIDENCE: actual marker source ancestry")?;
            for id in [&row["evidence"],&row["sourceWork"],&row["sourceMediaSha256"]].into_iter().chain(line){
                b.charge(32,c)?;let id=key(id)?;
                if outer_seen.contains(id)||ancestry[1-role].contains(id){return Err("E_EVIDENCE: original joint calibration sources reused across pose cohorts or other body originals".into());}
                ancestry[role].insert(id);
            }
            let error=positive(&row["maximumPositionErrorMetres"])?;
            if error>sigma_limit{return Err("E_EVIDENCE: actual marker metric uncertainty exceeds signed sensor bounds".into());}
            let measured=tuple::<3>(&row["worldPositionMetres"])?;
            if role==1{independent.insert(xyz.len(),(measured,source));heldout.push(row);}
            xyz.push(fixed);world.push(measured);mask.push(role==0);measurement.push(error);
            evidence_rows.push(json!({"marker":marker,"role":row["partition"],"source":row["evidence"],"sourceWork":row["sourceWork"],
                "sourceMediaSha256":source,"captureLineage":line,"maximumPositionErrorMetres":error}));
        }
        let count=independent_metric_captures(heldout.into_iter(),b,c)?;
        b.reserve(u64::try_from(xyz.len())?.checked_mul(32).ok_or("E_LIMIT: independently rechecked metric joint markers")?)?;
        let rest=xyz.clone();
        let Some(fit)=register_original_metric_frame(alignment,&mut xyz,&world,&mask,&independent,count,b,c)?else{
            return Err("E_EVIDENCE: independent original markers do not identify a unique proper bone pose".into());
        };
        let r=rotation(&fit["rotation"])?;let t=tuple::<3>(&fit["translationMetres"])?;
        let mut residuals=[0f64;2];
        for (k,(&source,&target)) in rest.iter().zip(&world).enumerate(){
            let role=usize::from(!mask[k]);let actual=spherical_residual(r,t,source,target,measurement[k],b,c)?;
            if actual>positive(&alignment[if role==0{"maximumFitErrorMetres"}else{"maximumHeldoutErrorMetres"}])?{
                return Err("E_EVIDENCE: independent joint marker and calibrated metric uncertainty exceed enrolled limits".into());
            }residuals[role]=residuals[role].max(actual);
        }
        let (local_r,local_t)=if let Some(parent)=parent{let (pr,pt)=poses[parent];let inverse=transpose(pr);
            (product(inverse,r),rotate(inverse,subtract(t,pt)))}else{(r,t)};
        let q=owned_skin::native_proper_rotation_quaternion(local_r,1e-12)?;
        if local_t.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual measured local articulated coordinates".into());}
        controls.push(json!({"id":id,"parent":joint["parent"],"rotation":q,"translation":local_t,"scale":[1.,1.,1.]}));
        poses.push((r,t));
        proofs.push(json!({"joint":id,"captureMarkerSources":evidence_rows,"independentCheckCaptures":count,
            "maximumFitResidualWithUncertaintyMetres":residuals[0],"maximumHeldoutResidualWithUncertaintyMetres":residuals[1],
            "heldoutUsedForPoseFit":false,"exactCoordinateWorldFromLocal":true}));
    }
    let controls=Value::Array(controls);
    // Use the ordinary stored quaternion/local hierarchy, not the fitted
    // world rotation intermediates, to reproduce the original comparisons.
    b.reserve(u64::try_from(joints.len())?.checked_mul(192).ok_or("E_LIMIT: reopened native local pose transform bank")?)?;
    let reopened=owned_skin::native_reopen_joint_worlds(rig,&controls,&policy["skinPolicy"],b,c)?;
    for (ordinal,(joint,m)) in joints.iter().zip(reopened).enumerate(){
        let id=key(&joint["id"])?;
        let matrix=m[..3].iter().map(|row|[row[0],row[1],row[2]]).collect::<Vec<_>>();
        let r=[matrix[0],matrix[1],matrix[2]];
        let t=[m[0][3],m[1][3],m[2][3]];
        let mut maximum=0f64;
        for row in observed[id].as_array().ok_or("E_INVARIANT: reopened original marker array")?{
            let local=tuple::<3>(&catalog[id][key(&row["marker"])?])?;
            let actual=spherical_residual(r,t,local,tuple::<3>(&row["worldPositionMetres"])?,
                positive(&row["maximumPositionErrorMetres"])?,b,c)?;
            let limit=if row["partition"]=="heldout"{"maximumHeldoutErrorMetres"}else{"maximumFitErrorMetres"};
            if actual>positive(&alignment[limit])?{return Err("E_EVIDENCE: actual serialized articulated pose hierarchy failed original marker readback".into());}
            maximum=maximum.max(actual);
        }
        proofs[ordinal]["maximumReopenedOriginalResidualWithUncertaintyMetres"]=json!(maximum);
    }
    outer_seen.extend(ancestry.into_iter().flatten().map(str::to_owned));
    Ok(json!({"joints":controls,"actualJointMarkerObservations":proofs,"state":"recovered-from-independent-original-joint-fiducials",
        "ordinaryLocalQuaternionHierarchyReopened":true}))
}
