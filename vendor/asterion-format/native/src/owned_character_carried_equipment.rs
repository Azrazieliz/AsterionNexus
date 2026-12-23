//! Reopen a separately retained native element and its fitted body-joint mount
//! against an actual second paired Character pose. Never weld or ingest element
//! vertices into intrinsic body authority.
use super::{array,compare,count,independent,positive,scoped,shared_identity,identities,size,
    tuple,Box3,Matrix,Point,Range,ArticulatedBody,DirectedMatrix,directed_transform,endpoint_agreement,sweep::Sweep};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn pending(reason:&str)->Value{
    json!({"state":reason,"independentlyPlacedEquipment":null,"intrinsicBodyAuthorityUnchanged":true,
        "independentEquipmentAuthorityUnchanged":true,"continuousEquippedMotionVerified":false,"canonicalMutation":false})
}
fn m4(row:&Value)->Result<Matrix>{
    let rows=array(row)?;
    if rows.len()!=4{return Err("E_TYPE: complete row-major native element mounting transform".into());}
    let matrix=[tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?,tuple(&rows[3])?];
    if matrix[3]!=[0.,0.,0.,1.]{return Err("E_TYPE: affine native element mounting transform".into());}
    Ok(matrix)
}
fn proper(matrix:Matrix,tolerance:f64)->bool{
    let safe=|r:Range,reference:f64|{
        let d=r.sub(Range::exact(reference));d.defined&&d.low>=-tolerance&&d.high<=tolerance
    };
    let m=matrix.map(|row|row.map(Range::exact));
    for i in 0..3{for j in 0..3{
        let dot=(0..3).fold(Range::exact(0.),|dot,k|dot.add(m[i][k].mul(m[j][k])));
        if !safe(dot,if i==j{1.}else{0.}){return false;}
    }}
    let det=(0..3).fold(Range::exact(0.),|det,i|{
        let j=(i+1)%3;let k=(i+2)%3;
        det.add(m[0][i].mul(m[1][j].mul(m[2][k]).sub(m[1][k].mul(m[2][j]))))
    });
    safe(det,1.)
}
fn proper_bounds(matrix:&DirectedMatrix,tolerance:f64)->bool{
    let safe=|r:Range,reference:f64|{
        let d=r.sub(Range::exact(reference));d.defined&&d.low>=-tolerance&&d.high<=tolerance
    };
    for i in 0..3{for j in 0..3{
        let dot=(0..3).fold(Range::exact(0.),|dot,k|dot.add(matrix[i][k].mul(matrix[j][k])));
        if !safe(dot,if i==j{1.}else{0.}){return false;}
    }}
    let det=(0..3).fold(Range::exact(0.),|det,i|{
        let j=(i+1)%3;let k=(i+2)%3;
        det.add(matrix[0][i].mul(matrix[1][j].mul(matrix[2][k]).sub(matrix[1][k].mul(matrix[2][j]))))
    });
    safe(det,1.)
}
// The column Gram matrix is constant along a fixed-scale similarity
// chain. Its Frobenius error also bounds every entry of the row Gram
// matrix after any proper rotation; an endpoint entry-wise tolerance
// alone is not invariant under a change of axes.
fn rotation_invariant_proper(matrix:&DirectedMatrix,tolerance:f64)->bool{
    if !proper_bounds(matrix,tolerance){return false;}
    let mut error=Range::exact(0.);
    for i in 0..3{for j in 0..3{
        let dot=(0..3).fold(Range::exact(0.),|dot,k|dot.add(matrix[k][i].mul(matrix[k][j])));
        error=error.add(dot.sub(Range::exact(if i==j{1.}else{0.})).square());
    }}
    let limit=Range::exact(tolerance).square();
    error.defined&&limit.defined&&error.high<=limit.low
}
fn transform(matrix:Matrix,p:Box3)->Box3{
    std::array::from_fn(|i|(0..3).fold(Range::exact(matrix[i][3]),|a,k|
        a.add(Range::exact(matrix[i][k]).mul(p[k]))))
}
fn digest(domain:&str,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    super::super::super::body_rig::digest(domain,v,b,c)
}

#[allow(clippy::too_many_arguments)]
pub(super) fn verify(request:&Value,grant:&Value,native_rig:&Value,poses:&[Vec<Matrix>],
    rest_geometry:&str,rest_source:&str,body_start:&[Box3],body_end:&[Box3],body_faces:&[[usize;3]],
    sweep:Option<&Sweep<'_>>,articulated:Option<&ArticulatedBody>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let readback=&grant["rigPoseReadback"];
    let records=&request["retainedBodyAttachment"]["rigPoseReadback"];
    if !readback["carriedEquipmentRoster"].is_null(){
        if !readback["carriedEquipment"].is_null()||!records["carriedEquipment"].is_null(){
            return Err("E_CONFLICT: single element and independent equipment roster authorities cannot compete".into());
        }
        return verify_roster(request,grant,native_rig,poses,rest_geometry,rest_source,body_start,body_end,body_faces,
            sweep,articulated,&readback["carriedEquipmentRoster"],&records["carriedEquipmentRoster"],b,c);
    }
    if !records["carriedEquipmentRoster"].is_null(){
        return Err("E_SCOPE: carried element roster lacks separately enrolled authority".into());
    }
    verify_one(request,grant,native_rig,poses,rest_geometry,rest_source,body_start,body_end,body_faces,
        sweep,articulated,readback,&records["carriedEquipment"],b,c)
}

#[allow(clippy::too_many_arguments)]
fn verify_one(request:&Value,grant:&Value,native_rig:&Value,poses:&[Vec<Matrix>],
    rest_geometry:&str,rest_source:&str,body_start:&[Box3],body_end:&[Box3],body_faces:&[[usize;3]],
    sweep:Option<&Sweep<'_>>,articulated:Option<&ArticulatedBody>,readback:&Value,equipment:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let attachment=&request["retainedBodyAttachment"];
        let records=&attachment["rigPoseReadback"];
        let local=&equipment["local"];let fit=&equipment["fit"];let heldout=&equipment["heldout"];
        let fit_body=&records["fit"];let heldout_body=&records["heldout"];let timed_body=&records["sweep"];
        let limits=&readback["carriedEquipment"];
        if poses.len()!=2||body_start.len()!=body_end.len()||body_start.is_empty(){
            return Err("E_INTEGRITY: exact reopened intrinsic body rig for carried equipment".into());
        }
        let element=&limits["elementIdentity"];
        if element.as_str().is_none_or(str::is_empty)||!matches!(limits["kind"].as_str(),Some("clothing"|"equipment"|"weapons")){
            return Err("E_SCOPE: original retained independent canonical equipment identity".into());
        }
        for (row,key,domain) in [
            (local,"equipmentGeometry","K01-independent-carried-equipment-geometry/v1"),
            (fit,"equipmentFit","K01-original-carried-equipment-fit/v1"),
            (heldout,"equipmentHeldout","K01-independent-carried-equipment-posed-original/v1"),
        ]{
            scoped(row,&readback[key],grant,request,rest_geometry,rest_source,domain,b,c)?;
            if row["elementIdentity"]!=*element||row["elementKind"]!=limits["kind"]{
                return Err("E_SCOPE: actual separate original asset and matching canonical equipment identity".into());
            }
            independent(row,request,attachment,b,c)?;
            b.with_live_scope(|b|{
                let own=identities(row,b,c)?;
                for prior in [local,fit,heldout,fit_body,heldout_body,timed_body]{
                    if std::ptr::eq(row,prior)||prior.is_null(){continue;}
                    if b.with_live_scope(|b|{
                        let ids=identities(prior,b,c)?;
                        shared_identity(&own,&ids,b,c)
                    })?{return Err("E_EVIDENCE: independent equipment geometry, fit and heldout must not reuse body or equipment original capture ancestry".into());}
                }
                Ok(())
            })?;
        }
        if local["schema"]!="asterion.character-retained-independent-carried-element/1"||local["partition"]!="geometry"||
            fit["schema"]!="asterion.character-retained-carried-element-mount/1"||fit["partition"]!="fit"||
            fit["heldoutUsedForFitting"]!=false||
            heldout["schema"]!="asterion.character-observed-carried-element-pose/1"||heldout["partition"]!="heldout"||
            heldout["epistemic"]!="measured-registered-equipment-geometry"{
            return Err("E_EVIDENCE: separately retained local equipment and actually measured original fit/heldout mount states".into());
        }
        let fit_pose=&fit_body["observedFitPose"]["registeredPoseSha256"];
        let held_pose=&heldout_body["observedHeldoutPose"]["registeredPoseSha256"];
        let source=&local["nativeLocalElement"];
        let source_digest=digest("K01-independent-carried-element-local-native-geometry/v1",source,b,c)?;
        let mount=&fit["retainedMount"];
        let mount_digest=digest("K01-combined-character-rig-native-element-mount/v1",mount,b,c)?;
        if fit["originalElementGeometryDigest"]!=source_digest||heldout["originalElementGeometryDigest"]!=source_digest||
            heldout["retainedMountDigest"]!=mount_digest||fit["registeredObservedBodyPoseSha256"]!=*fit_pose||
            heldout["registeredObservedBodyPoseSha256"]!=*held_pose||source["id"]!=*element||
            source["units"]!="m"||source["space"]!="element-local"||source["frame"].as_str().is_none_or(str::is_empty)||
            mount["localFrame"]!=source["frame"]||mount["worldFrame"]!=request["frame"]||mount["units"]!="m"||
            mount["matrixConvention"]!="row-major"||mount["schema"]!="asterion.character-retained-rigid-bind-state-mount/1"||
            ["joints","joint_indices","skin","weights","morphTargets","morph_targets"].iter().any(|k|!source[*k].is_null()){
            return Err("E_BINDING: exact unchanged local object, fitted proper mount and same independently posed intrinsic body".into());
        }
        let joint_id=mount["jointId"].as_str().filter(|v|!v.is_empty()).ok_or("E_RIG: stable actual equipment support joint identity")?;
        let mut joint=None;
        for (i,node) in array(&native_rig["joints"])?.iter().enumerate(){
            b.charge(32,c)?;
            if node["id"]==joint_id&&joint.replace(i).is_some(){
                return Err("E_RIG: ambiguous equipment body joint".into());
            }
        }
        let joint=joint.ok_or("E_BINDING: equipment mount joint is not in the actual retained articulated body")?;
        let mut supported=false;
        for part in array(&native_rig["components"])?{
            for (ids,weights) in array(&part["joint_indices"])?.iter().zip(array(&part["weights"])?){
                for (id,weight) in array(ids)?.iter().zip(array(weights)?){
                    b.charge(64,c)?;
                    if count(id)?==joint&&weight.as_f64().is_some_and(|v|v>0.){supported=true;break;}
                }
                if supported{break;}
            }
            if supported{break;}
        }
        if !supported{return Err("E_BINDING: equipment mount joint has no intrinsic native mesh influence".into());}
        let start=poses[0].get(joint).copied().ok_or("E_BINDING: actual fitted equipment joint transform")?;
        let end=poses[1].get(joint).copied().ok_or("E_BINDING: actual independently heldout equipment joint transform")?;
        let local_to_bind=m4(&mount["matrix"])?;
        let matrix_error=positive(&limits["maximumOrthogonalityError"])?;
        if matrix_error>1e-5||![local_to_bind,start,end].into_iter().all(|m|proper(m,matrix_error)){
            return Ok(pending("unresolved-carried-equipment-no-proper-rigid-mount-or-joint-motion"));
        }

        let positions=array(&source["vertices"])?;let triangles=array(&source["triangles"])?;
        let f=&fit["observedElementPose"];let h=&heldout["observedElementPose"];
        let a=array(&f["vertices"])?;let z=array(&h["vertices"])?;
        let n=positions.len();let max_pairs=size(&limits["maximumPairs"])?;
        if n<3||n>size(&limits["maximumVertices"])?.min(524288)||triangles.is_empty()||
            triangles.len()>size(&limits["maximumFaces"])?.min(1048576)||max_pairs>16_777_216||
            a.len()!=n||z.len()!=n||f["triangles"]!=source["triangles"]||h["triangles"]!=source["triangles"]{
            return Err("E_BINDING: complete bounded independent native element geometry and oriented actual pose incidence".into());
        }
        let maximum=positive(&limits["maximumCoordinateErrorMetres"])?;
        let mut points=[Vec::new(),Vec::new()];let mut displayed:[Vec<Point>;2]=[Vec::new(),Vec::new()];
        let body_n=body_start.len();
        b.reserve(u64::try_from(n)?.checked_mul(1120).and_then(|bytes|
            bytes.checked_add(u64::try_from(body_n).ok()?.checked_mul(192)?)).ok_or("E_LIMIT: retained equipment and two independent body worksets")?)?;
        for (bank,body) in points.iter_mut().zip([body_start,body_end]){
            bank.try_reserve_exact(body_n.checked_add(n).ok_or("E_LIMIT: actual equipped native positions")?)?;
            bank.extend_from_slice(body);
        }
        for vertices in &mut displayed{vertices.try_reserve_exact(n)?;}
        let mut worst=[0.,0.];
        let mut actual_change=false;
        for k in 0..n{
            b.charge(768,c)?;
            let p=tuple::<3>(&positions[k])?;
            let in_bind=transform(local_to_bind,p.map(Range::exact));
            let bounds=[transform(start,in_bind),transform(end,in_bind)];
            for (i,original) in [a,z].into_iter().enumerate(){
                if !compare(bounds[i],&original[k],maximum,&mut worst[i])?{
                    return Ok(pending("unresolved-carried-equipment-independent-original-does-not-match-mount"));
                }
                points[i].push(bounds[i]);
                displayed[i].push(bounds[i].map(|r|r.low*0.5+r.high*0.5));
            }
            actual_change|=(0..3).any(|axis|{
                let delta=bounds[1][axis].sub(bounds[0][axis]);
                delta.defined&&(delta.low>maximum||delta.high< -maximum)
            });
        }
        // A valid element may be fixed on a joint that does not move in
        // this particular observed segment. Distinct body poses and the
        // independent held-out original still check its actual attachment;
        // the absence of measurable movement is not loss of its identity.
        let total=body_faces.len().checked_add(triangles.len()).ok_or("E_LIMIT: exact equipped surface faces")?;
        b.reserve(u64::try_from(total)?.checked_mul(144).ok_or("E_LIMIT: original and equipped face incidence")?)?;
        let mut faces=Vec::new();faces.try_reserve_exact(total)?;
        faces.extend_from_slice(body_faces);
        let mut seen=std::collections::BTreeSet::new();
        for row in triangles{
            b.charge(192,c)?;
            let row=array(row)?;
            if row.len()!=3{return Err("E_BINDING: exact carried surface triangle incidence".into());}
            let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            let mut key=ids;key.sort_unstable();
            if key[0]==key[1]||key[1]==key[2]||key[2]>=n||!seen.insert(key){
                return Err("E_EVIDENCE: unique valid independent oriented equipment triangles".into());
            }
            faces.push(ids.map(|i|body_n+i));
        }
        let mut remaining=max_pairs;
        for points in &points{
            if !crate::owned_mechanics::verify_directed_shell_cell(points,&faces,max_pairs,&mut remaining,b,c)?{
                return Ok(pending("unresolved-carried-equipment-fit-or-heldout-surface-contact"));
            }
        }
        let continuous=if request["verifyAttachedBodyEquipmentSweep"]!=true{Value::Null}
            else if let Some(sweep)=sweep{
                let timed=&equipment["sweep"];
                scoped(timed,&readback["equipmentSweep"],grant,request,rest_geometry,rest_source,
                    "K01-independent-carried-equipment-time-series/v1",b,c)?;
                independent(timed,request,attachment,b,c)?;
                if timed["schema"]!="asterion.character-observed-carried-element-motion/1"||timed["partition"]!="heldout"||
                    timed["epistemic"]!="measured-registered-equipment-time-series"||timed["elementIdentity"]!=*element||
                    timed["elementKind"]!=limits["kind"]||timed["originalElementGeometryDigest"]!=source_digest||
                    timed["retainedMountDigest"]!=mount_digest{
                    return Err("E_EVIDENCE: original time-resolved equipment metrology scoped to unchanged independent geometry and fitted joint mount".into());
                }
                b.with_live_scope(|b|{
                    let own=identities(timed,b,c)?;
                    for prior in [local,fit,heldout,fit_body,heldout_body,timed_body]{
                        if b.with_live_scope(|b|{
                            let ids=identities(prior,b,c)?;
                            shared_identity(&own,&ids,b,c)
                        })?{return Err("E_EVIDENCE: timed equipment heldout originals cannot reuse either body or prior element captures".into());}
                    }
                    Ok(())
                })?;
                let remaining_pairs=remaining; // shared grant includes both discrete equipped checks.
                let articulated=if sweep.is_articulated(){
                    Some((articulated.ok_or("E_INTEGRITY: actual independently verified body articulation path for equipment")?,joint,local_to_bind,matrix_error))
                }else{None};
                verify_equipment_sweep(sweep,timed,&points,&faces,source,&source_digest,body_n,remaining_pairs,maximum,articulated,b,c)?
            }else{
                pending("unresolved-carried-equipment-needs-verified-intrinsic-body-sweep")
            };
        b.reserve(crate::native_program::value_bytes(&continuous,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let continuous_verified=continuous["continuousShellProof"]==true;
        Ok(json!({"schema":"asterion.character-independently-checked-carried-equipment/1",
            "state":"retained-joint-carriage-replayed-and-independently-observed",
            "independentlyPlacedEquipment":{"id":element,"frame":request["frame"],"localFrame":source["frame"],"units":"m",
                "triangles":source["triangles"],"fit":{"registeredBodyPoseSha256":fit_pose,"vertices":displayed[0]},
                "heldout":{"registeredBodyPoseSha256":held_pose,"vertices":displayed[1]}},
            "nativeElementGeometryDigest":source_digest,"originalComponentEvidenceRoot":local["evidenceRoot"],
            "fittedMountDigest":mount_digest,"nativeJointId":joint_id,"actualMeasuredCoordinateErrorUpperMetres":worst,
            "independentlyResolvableMovement":actual_change,
            "actualDirectedCombinedSurfacePairsChecked":max_pairs-remaining,"surfaceNonintersectionVerifiedAtBothPoses":true,
            "continuousEquippedMotionVerified":continuous_verified,"continuousEquippedMotionVerification":continuous,
            "solidContainmentVerified":false,"intentionalContactVerified":false,
            "fitEvidenceRoot":fit["evidenceRoot"],"heldoutEvidenceRoot":heldout["evidenceRoot"],
            "intrinsicBodyAuthorityUnchanged":true,"independentEquipmentAuthorityUnchanged":true,
            "heldoutUsedForFitting":false,"receiverTrainingRequired":false,"canonicalMutation":false}))
    })
}

// The per-element verification remains the authoritative source of every
// independently observed asset and mount. A roster then recomputes their
// simultaneous actual geometry from those original records; the union of
// pairwise successful body/element checks is not an equipped-scene proof.
struct MountedElement{joint:usize,bind:Vec<Box3>}
#[allow(clippy::too_many_arguments)]
fn verify_roster(request:&Value,grant:&Value,native_rig:&Value,poses:&[Vec<Matrix>],
    rest_geometry:&str,rest_source:&str,body_start:&[Box3],body_end:&[Box3],body_faces:&[[usize;3]],
    sweep:Option<&Sweep<'_>>,articulated:Option<&ArticulatedBody>,policy:&Value,records:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let items=array(&policy["elements"])?;let records=array(records)?;
        let mut vertices_left=size(&policy["maximumVertices"])?;
        let mut faces_left=size(&policy["maximumFaces"])?;
        let maximum_pairs=size(&policy["maximumPairs"])?;
        if policy["schema"]!="asterion.character-separately-enrolled-carried-equipment-roster/1"||
            items.is_empty()||items.len()!=records.len()||vertices_left==0||vertices_left>524288||
            faces_left==0||faces_left>1048576||maximum_pairs==0||maximum_pairs>16777216||
            poses.len()!=2||body_start.is_empty()||body_start.len()!=body_end.len(){
            return Err("E_SCOPE: complete bounded independent equipped Character roster".into());
        }
        let body_n=body_start.len();
        b.reserve(u64::try_from(body_n)?.checked_mul(192).and_then(|v|
            v.checked_add(u64::try_from(body_faces.len()).ok()?.checked_mul(48)?))
            .ok_or("E_LIMIT: combined independently equipped body endpoint storage")?)?;
        let mut start=body_start.to_vec();let mut end=body_end.to_vec();let mut faces=body_faces.to_vec();
        let mut results=Vec::new();let mut parts=Vec::new();let mut mounts=Vec::new();
        let mut unique=std::collections::BTreeSet::new();
        let mut original_records:Vec<&Value>=Vec::new();
        b.reserve(u64::try_from(items.len())?.checked_mul(2048).ok_or("E_LIMIT: independent equipment roster and provenance")?)?;
        results.try_reserve_exact(items.len())?;parts.try_reserve_exact(items.len())?;mounts.try_reserve_exact(items.len())?;
        let sweep_requested=request["verifyAttachedBodyEquipmentSweep"]==true;
        let mut observed_vertices=0usize;let mut worst=0f64;let mut endpoint_error=0f64;
        let mut all_timed=sweep_requested;
        for (item,equipment) in items.iter().zip(records){
            b.charge(192,c)?;
            let limits=&item["carriedEquipment"];
            let id=limits["elementIdentity"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: original independently owned equipped element")?;
            if !unique.insert(id){return Err("E_CONFLICT: duplicate independent equipment identity in complete roster".into());}
            let source=&equipment["local"]["nativeLocalElement"];
            let vertices=array(&source["vertices"])?;let triangles=array(&source["triangles"])?;
            vertices_left=vertices_left.checked_sub(vertices.len()).ok_or("E_LIMIT: aggregate independently mounted equipment vertices")?;
            faces_left=faces_left.checked_sub(triangles.len()).ok_or("E_LIMIT: aggregate independently mounted equipment faces")?;
            if sweep_requested!=!equipment["sweep"].is_null()||
                sweep_requested&&item["equipmentSweep"].is_null(){
                return Err("E_SCOPE: each selected equipped element needs the enrolled original timed record for the shared sweep".into());
            }
            // Cross-element capture separation is checked across all roles,
            // not merely against the preceding element's matching role.
            for row in [&equipment["local"],&equipment["fit"],&equipment["heldout"],&equipment["sweep"]]{
                if row.is_null(){continue;}
                b.with_live_scope(|b|{
                    let own=identities(row,b,c)?;
                    if own.iter().any(std::collections::BTreeSet::is_empty){return Err("E_EVIDENCE: complete independent roster capture lineage".into());}
                    for prior in &original_records{
                        if b.with_live_scope(|b|{
                            let ids=identities(prior,b,c)?;
                            shared_identity(&own,&ids,b,c)
                        })?{
                            return Err("E_EVIDENCE: independently enrolled equipment roster reuses original capture ancestry".into());
                        }
                    }
                    Ok(())
                })?;
                original_records.push(row);
            }
            let result=verify_one(request,grant,native_rig,poses,rest_geometry,rest_source,body_start,body_end,body_faces,
                sweep,articulated,item,equipment,b,c)?;
            b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let verified=result["state"]=="retained-joint-carriage-replayed-and-independently-observed";
            if !verified{
                results.push(result);
                let mut receipt=pending("unresolved-independently-enrolled-equipment-roster-member");
                receipt["elementResults"]=Value::Array(results);
                receipt["combinedRosterVerified"]=json!(false);
                return Ok(receipt);
            }
            if sweep_requested{
                all_timed&=result["continuousEquippedMotionVerified"]==true;
                if result["continuousEquippedMotionVerified"]==true{
                    let timed=&result["continuousEquippedMotionVerification"];
                    observed_vertices=observed_vertices.checked_add(size(&timed["independentlyObservedEquipmentVertexChecks"])?)
                        .ok_or("E_LIMIT: aggregate independent timed equipment observations")?;
                    worst=worst.max(timed["maximumObservedCoordinateErrorMetres"].as_f64().filter(|v|v.is_finite()&&*v>=0.)
                        .ok_or("E_INTEGRITY: actual timed equipment coordinate residual")?);
                    endpoint_error=endpoint_error.max(timed["actualEnrolledRigEndpointAgreementUpperMetres"].as_f64()
                        .filter(|v|v.is_finite()&&*v>=0.).ok_or("E_INTEGRITY: actual timed equipment endpoint residual")?);
                }
            }
            let joint=array(&native_rig["joints"])?.iter().position(|row|row["id"]==result["nativeJointId"])
                .ok_or("E_INTEGRITY: independently verified equipped joint incidence")?;
            let matrix=m4(&equipment["fit"]["retainedMount"]["matrix"])?;
            let offset=start.len();
            b.reserve(u64::try_from(vertices.len())?.checked_mul(384).and_then(|v|
                v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(48)?))
                .ok_or("E_LIMIT: actual simultaneous equipped native shell")?)?;
            start.try_reserve_exact(vertices.len())?;end.try_reserve_exact(vertices.len())?;
            faces.try_reserve_exact(triangles.len())?;
            let mut bind=Vec::new();bind.try_reserve_exact(vertices.len())?;
            for row in vertices{
                b.charge(384,c)?;
                let position=transform(matrix,tuple::<3>(row)?.map(Range::exact));
                start.push(transform(poses[0][joint],position));end.push(transform(poses[1][joint],position));bind.push(position);
            }
            for row in triangles{
                b.charge(64,c)?;
                let row=array(row)?;
                if row.len()!=3{return Err("E_INTEGRITY: independently verified equipment triangle width".into());}
                let mut face=[0usize;3];
                for k in 0..3{
                    let vertex=count(&row[k])?;
                    if vertex>=vertices.len(){return Err("E_INTEGRITY: independently verified equipment vertex incidence".into());}
                    face[k]=offset.checked_add(vertex).ok_or("E_LIMIT: aggregate equipped triangle ordinal")?;
                }
                faces.push(face);
            }
            let value=json!({"id":source["id"],"vertices":source["vertices"]});
            b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            parts.push(value);
            mounts.push(MountedElement{joint,bind});
            results.push(result);
        }
        let mut remaining=maximum_pairs;
        for points in [&start,&end]{
            if !crate::owned_mechanics::verify_directed_shell_cell(points,&faces,maximum_pairs,&mut remaining,b,c)?{
                let mut receipt=pending("unresolved-cross-element-or-body-equipped-surface-contact");
                receipt["elementResults"]=Value::Array(results);
                receipt["combinedRosterVerified"]=json!(false);
                return Ok(receipt);
            }
        }
        let checked=maximum_pairs-remaining;
        let continuous=if !sweep_requested{Value::Null}else if !all_timed{
            pending("unresolved-complete-roster-timed-originals")
        }else if let Some(sweep)=sweep{
            if sweep.is_articulated(){
                let body=articulated.ok_or("E_INTEGRITY: actual retained articulated path for complete equipped roster")?;
                sweep.finish_projected(start.len(),&faces,&parts,body_n,remaining,worst,observed_vertices,endpoint_error,
                    |u,b|{
                        let bank=body.path.bank(u,b,c)?;
                        let mut output=body.project_bank(&bank,b,c)?;
                        if output.len()!=body_n{return Err("E_INTEGRITY: complete equipped roster intrinsic projection".into());}
                        b.reserve(u64::try_from(start.len()-body_n)?.checked_mul(192).ok_or("E_LIMIT: actual equipped interval projections")?)?;
                        output.try_reserve_exact(start.len()-body_n)?;
                        for mount in &mounts{
                            let matrix=bank.get(mount.joint).ok_or("E_BINDING: actual mounted roster joint")?;
                            // Every individual mount already proved its
                            // proper physical transform over this same
                            // interval. The simultaneous test checks
                            // inter-element as well as body intersections.
                            for point in &mount.bind{b.charge(192,c)?;output.push(directed_transform(matrix,*point));}
                        }
                        Ok(output)
                    },b,c)?
            }else{
                sweep.finish_from(&start,&end,&faces,&parts,body_n,remaining,worst,observed_vertices,endpoint_error,b,c)?
            }
        }else{pending("unresolved-complete-roster-needs-verified-intrinsic-body-sweep")};
        let verified=continuous["continuousShellProof"]==true;
        let mut continuous=continuous;
        if verified{
            continuous["schema"]=json!("asterion.character-verified-carried-element-roster-sweep/1");
            continuous["state"]=json!("independently-observed-equipped-roster-on-verified-combined-body-path");
            continuous["allElementPairsInOneDirectedShell"]=json!(true);
            continuous["independentlyObservedEquipmentVertexChecks"]=json!(observed_vertices);
        }
        Ok(json!({"schema":"asterion.character-independently-checked-carried-equipment-roster/1",
            "state":"retained-joint-carriage-roster-replayed-and-independently-observed",
            "elementResults":results,"completeElementCount":items.len(),
            "combinedRosterVerified":true,"surfaceNonintersectionVerifiedAtBothPoses":true,
            "actualDirectedCombinedSurfacePairsChecked":checked,"continuousEquippedMotionVerified":verified,
            "continuousEquippedMotionVerification":continuous,"independentEquipmentAuthorityUnchanged":true,
            "intrinsicBodyAuthorityUnchanged":true,"solidContainmentVerified":false,"intentionalContactVerified":false,
            "heldoutUsedForFitting":false,"receiverTrainingRequired":false,"canonicalMutation":false}))
    })
}

#[allow(clippy::too_many_arguments)]
fn verify_equipment_sweep(sweep:&Sweep<'_>,timed:&Value,points:&[Vec<Box3>;2],faces:&[[usize;3]],source:&Value,
    source_digest:&str,body_offset:usize,maximum_pairs:usize,maximum:f64,
    articulated:Option<(&ArticulatedBody,usize,Matrix,f64)>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        if maximum_pairs==0{return Ok(pending("unresolved-carried-equipment-swept-pair-budget-exhausted"));}
        sweep.validate_parallel_original(timed,b,c)?;
        let local=array(&source["vertices"])?;
        let n=local.len();
        let a=&points[0];let z=&points[1];
        let mut observed_count=0usize;let mut worst=0.;let mut endpoint_error=0.;
        if sweep.is_articulated()!=articulated.is_some()||a.len()!=z.len()||a.len().checked_sub(body_offset)!=Some(n){
            return Err("E_INTEGRITY: exact articulated body and independently mounted equipment roster".into());
        }
        let mut bind_points=Vec::new();let mut invariant_rigidity=false;
        if let Some((body,joint,mount,tolerance))=articulated{
            b.reserve(u64::try_from(n)?.checked_mul(96).ok_or("E_LIMIT: retained mounted equipment bind coordinates")?)?;
            bind_points.try_reserve_exact(n)?;
            for row in local{
                b.charge(192,c)?;
                bind_points.push(transform(mount,tuple::<3>(row)?.map(Range::exact)));
            }
            invariant_rigidity=body.path.fixed_similarity_chain(joint,b,c)?;
            for (u,expected) in [(0.,a),(1.,z)]{
                let coherent=b.with_live_scope(|b|{
                    let bank=body.path.bank(Range::exact(u),b,c)?;
                    let matrix=bank.get(joint).ok_or("E_BINDING: actual mounted joint transform")?;
                    if !proper_bounds(matrix,tolerance){return Ok(false);}
                    if u==0.{invariant_rigidity&=rotation_invariant_proper(matrix,tolerance);}
                    for (bind,target) in bind_points.iter().zip(&expected[body_offset..]){
                        b.charge(192,c)?;
                        if !endpoint_agreement(directed_transform(matrix,*bind),*target,maximum,&mut endpoint_error){return Ok(false);}
                    }
                    Ok(true)
                })?;
                if !coherent{return Ok(pending("unresolved-articulated-equipment-endpoint-or-rigid-mount"));}
            }
        }else{
            for (&left,&right) in a[body_offset..].iter().zip(&z[body_offset..]){
                b.charge(768,c)?;
                if !sweep.equivalent_endpoint(left,right,maximum,&mut endpoint_error){
                    return Ok(pending("unresolved-carried-equipment-does-not-follow-verified-rigid-body-law"));
                }
            }
        }
        for sample in array(&timed["observations"])?{
            b.charge(128,c)?;
            let mesh=&sample["observedElementPose"];
            let observations=array(&mesh["vertices"])?;
            if observations.len()!=n||mesh["triangles"]!=source["triangles"]{
                return Err("E_BINDING: exact independently observed local equipment incidence at every timed measurement".into());
            }
            let t=sweep.parameter(sample)?;
            let coherent=b.with_live_scope(|b|{
                let matrix=if let Some((body,joint,_,tolerance))=articulated{
                    let bank=body.path.bank(t,b,c)?;
                    let matrix=*bank.get(joint).ok_or("E_BINDING: actual timed mounted joint")?;
                    if !invariant_rigidity&&!proper_bounds(&matrix,tolerance){return Ok(false);}
                    Some(matrix)
                }else{None};
                for k in 0..n{
                    b.charge(850,c)?;
                    let position=if let Some(matrix)=&matrix{directed_transform(matrix,bind_points[k])}
                        else{sweep.pose(a[body_offset+k],z[body_offset+k],t)};
                    if !compare(position,&observations[k],maximum,&mut worst)?{return Ok(false);}
                    observed_count=observed_count.checked_add(1).ok_or("E_LIMIT: actual timed equipment vertex checks")?;
                }
                Ok(true)
            })?;
            if !coherent{return Ok(pending("unresolved-carried-equipment-timed-original-disagrees"));}
        }
        let bytes=crate::native_program::value_bytes(&source["vertices"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(1024).ok_or("E_LIMIT: timed native element descriptions")?)?;
        let parts=[json!({"id":source["id"],"vertices":source["vertices"]})];
        let mut proof=if let Some((body,joint,_,tolerance))=articulated{
            sweep.finish_projected(a.len(),faces,&parts,body_offset,maximum_pairs,worst,observed_count,endpoint_error,
                |u,b|{
                    let bank=body.path.bank(u,b,c)?;
                    let matrix=bank.get(joint).ok_or("E_BINDING: actual interval mounted joint")?;
                    let mut output=body.project_bank(&bank,b,c)?;
                    if output.len()!=body_offset{return Err("E_INTEGRITY: mounted element and intrinsic articulation vertex domain".into());}
                    b.reserve(u64::try_from(n)?.checked_mul(192).ok_or("E_LIMIT: actual interval mounted element coordinates")?)?;
                    output.try_reserve_exact(n)?;
                    // Uniform fixed scale along the ancestry preserves the
                    // independently admitted endpoint Gram matrix. Otherwise
                    // require the actual interval matrix to prove proper;
                    // a broad inconclusive cell must subdivide, not pass.
                    let proper=invariant_rigidity||proper_bounds(matrix,tolerance);
                    for bind in &bind_points{
                        b.charge(192,c)?;
                        output.push(if proper{directed_transform(matrix,*bind)}else{[Range::interval(f64::NAN,f64::NAN);3]});
                    }
                    Ok(output)
                },b,c)?
        }else{sweep.finish_from(a,z,faces,&parts,body_offset,maximum_pairs,worst,observed_count,endpoint_error,b,c)?};
        if proof["continuousShellProof"]==true{
            let _=proof.as_object_mut().ok_or("E_INTEGRITY: bounded native carried equipment sweep receipt")?.remove("sourceSideSeamChecks");
            proof["schema"]=json!("asterion.character-verified-carried-element-sweep/1");
            proof["state"]=json!("independently-observed-carried-element-on-verified-combined-body-path");
            proof["topologyAndFrame"]=json!("independentlyPlacedEquipment");
            proof["independentTimedEquipmentEvidenceRoot"]=timed["evidenceRoot"].clone();
            proof["nativeElementGeometryDigest"]=json!(source_digest);
            proof["independentlyObservedEquipmentVertexChecks"]=json!(observed_count);
            proof["intermediateObservedSamples"]=json!(array(&timed["observations"])?.len());
            proof["surfaceNonintersectionVerifiedAcrossAdmittedInterval"]=json!(true);
            proof["intentionalContactVerified"]=json!(false);
            proof["solidContainmentVerified"]=json!(false);
        }
        Ok(proof)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn swept_equipment_cannot_pass_through_a_body_between_safe_pose_endpoints(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let start=Value::String("1".repeat(64));let end=Value::String("2".repeat(64));
        let body=json!({"startPoseSha256":start,"endPoseSha256":end,"clockUnit":"microseconds",
            "startMicroseconds":0,"endMicroseconds":100,"partition":"heldout","epistemic":"measured-registered-time-series",
            "pathLaw":"retained-affine-joint-translation","schema":"asterion.character-observed-combined-body-rig-segment/1",
            "observations":[{"timeMicroseconds":25,"maximumTimeErrorMicroseconds":0}]});
        let policy=json!({"maximumObservationSamples":4,"maximumRequestedSamples":3,"maximumSubdivisionDepth":7,
            "maximumCells":512,"maximumPairs":512,"maximumSampleGapMicroseconds":100});
        let times=json!([75]);
        let sweep=Sweep::read(&body,&times,&policy,&Value::Null,&json!({"registeredPoseSha256":start}),
            &json!({"registeredPoseSha256":end}),&mut b,&c).unwrap();
        let base=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let tri=[[0,1,2]];
        let local=json!({"id":"satchel","vertices":base,"triangles":tri});
        let a=base.map(|p|p.map(Range::exact));
        let mesh=|z:f64|a.into_iter().chain(base.map(|[x,y,_]|[x,y,z].map(Range::exact))).collect::<Vec<_>>();
        let mut timed=body.clone();
        let original=|z:f64|json!({"triangles":tri,"vertices":base.map(|[x,y,_]|json!({
            "state":"observed-registered-metric","position":[x,y,z],"maximumPositionErrorMetres":0.00001}))});
        timed["observations"][0]["observedElementPose"]=original(1.25);
        let surfaces=[[0,1,2],[3,4,5]];
        let result=verify_equipment_sweep(&sweep,&timed,&[mesh(1.),mesh(2.)],&surfaces,&local,&"b".repeat(64),3,256,0.001,None,&mut b,&c).unwrap();
        assert_eq!(result["state"],"independently-observed-carried-element-on-verified-combined-body-path");
        assert_eq!(result["independentlyObservedEquipmentVertexChecks"],3);
        assert!(result["samples"][0]["components"].as_array().is_some_and(|v|v.len()==1&&v[0]["id"]=="satchel"));
        timed["observations"][0]["observedElementPose"]=original(0.5);
        let result=verify_equipment_sweep(&sweep,&timed,&[mesh(1.),mesh(-1.)],&surfaces,&local,&"b".repeat(64),3,256,0.001,None,&mut b,&c).unwrap();
        assert_eq!(result["state"],"unresolved-combined-rig-sweep-interior-shell");
        assert!(result["samples"].is_null());
    }

    #[test]
    fn separate_equipment_replays_the_child_joint_and_does_not_inherit_its_parent_rotation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=(0..4).map(|i|format!("{i:x}").repeat(64)).collect::<Vec<_>>();
        let opaque="a".repeat(64);let cfg="b".repeat(64);let state="c".repeat(64);
        let rest_geo="d".repeat(64);let rest_source="e".repeat(64);
        let local_points=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let tri=[[0,1,2]];
        let base=|i:usize,role:&str|json!({"evidenceRoot":format!("actual-{role}"),"sourceWork":format!("work-{role}"),
            "sourceMediaSha256":source[i],"captureLineage":[format!("ancestor-{role}")],
            "registeredRestPoseSha256":opaque,"registeredTargetStateSha256":state,"characterForm":"form","component":"body",
            "bareConfigurationSha256":cfg,"frame":"world","units":"m","attachedRestGeometryDigest":rest_geo,
            "attachedSourceCorrespondenceDigest":rest_source});
        let mut local=base(0,"local");
        local["schema"]=json!("asterion.character-retained-independent-carried-element/1");local["partition"]=json!("geometry");
        local["nativeLocalElement"]=json!({"id":"satchel","frame":"satchel-local","units":"m","space":"element-local",
            "vertices":local_points,"triangles":tri,"materials":[{"id":"retained-local-fibre"}]});
        let model=digest("K01-independent-carried-element-local-native-geometry/v1",&local["nativeLocalElement"],&mut b,&c).unwrap();
        let mut fit=base(1,"mount-fit");let mut heldout=base(2,"mount-heldout");
        for v in [&mut local,&mut fit,&mut heldout]{v["elementIdentity"]=json!("satchel");v["elementKind"]=json!("equipment");}
        fit["schema"]=json!("asterion.character-retained-carried-element-mount/1");fit["partition"]=json!("fit");
        fit["heldoutUsedForFitting"]=json!(false);
        fit["retainedMount"]=json!({"schema":"asterion.character-retained-rigid-bind-state-mount/1","jointId":"righthand",
            "localFrame":"satchel-local","worldFrame":"world","units":"m","matrixConvention":"row-major",
            "matrix":[[1.,0.,0.,3.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]});
        heldout["schema"]=json!("asterion.character-observed-carried-element-pose/1");heldout["partition"]=json!("heldout");
        heldout["epistemic"]=json!("measured-registered-equipment-geometry");
        heldout["retainedMountDigest"]=json!(digest("K01-combined-character-rig-native-element-mount/v1",&fit["retainedMount"],&mut b,&c).unwrap());
        for v in [&mut fit,&mut heldout]{v["originalElementGeometryDigest"]=json!(model);}
        let start_pose="6".repeat(64);let end_pose="7".repeat(64);
        fit["registeredObservedBodyPoseSha256"]=json!(start_pose);heldout["registeredObservedBodyPoseSha256"]=json!(end_pose);
        let obs=|p:Point|json!({"state":"observed-registered-metric","position":p,"maximumPositionErrorMetres":0.00001});
        fit["observedElementPose"]=json!({"vertices":local_points.map(|[x,y,z]|obs([x+3.,y,z+0.25])),"triangles":tri});
        heldout["observedElementPose"]=json!({"vertices":local_points.map(|[x,y,z]|obs([-y,x+3.,z+0.5])),"triangles":tri});
        let body_fit=json!({"observedFitPose":{"registeredPoseSha256":start_pose}});
        let body_heldout=json!({"observedHeldoutPose":{"registeredPoseSha256":end_pose}});
        let pin=|domain:&str,v:&Value,b:&mut Budget|json!({"evidenceRoot":v["evidenceRoot"],"sourceMediaSha256":v["sourceMediaSha256"],
            "recordDigest":digest(domain,v,b,&c).unwrap()});
        let mut grant=json!({"evidenceRoot":"original-intrinsic-body","registeredPoseSha256":opaque,"registeredTargetStateSha256":state,
            "characterForm":"form","component":"body","bareConfigurationSha256":cfg,
            "rigPoseReadback":{"equipmentGeometry":pin("K01-independent-carried-equipment-geometry/v1",&local,&mut b),
                "equipmentFit":pin("K01-original-carried-equipment-fit/v1",&fit,&mut b),
                "equipmentHeldout":pin("K01-independent-carried-equipment-posed-original/v1",&heldout,&mut b),
                "carriedEquipment":{"elementIdentity":"satchel","kind":"equipment","maximumVertices":24,"maximumFaces":24,"maximumPairs":64,
                    "maximumCoordinateErrorMetres":0.001,"maximumOrthogonalityError":1e-8}}});
        let mut req=json!({"frame":"world","retainedBodyAttachment":{"rigPoseReadback":{"fit":body_fit,"heldout":body_heldout,
            "carriedEquipment":{"local":local,"fit":fit,"heldout":heldout}}}});
        let q=std::f64::consts::FRAC_1_SQRT_2;
        let joint=|name:&str,parent:Value,t:Point,r:[f64;4]|json!({"id":name,"parent":parent,"translation":t,"rotation":r,"scale":[1.,1.,1.]});
        let root=|z:f64|joint("root",Value::Null,[0.,0.,z],[0.,0.,0.,1.]);
        let hand=|r:[f64;4]|joint("righthand",json!(0),[0.,0.,0.],r);
        let rest_hand=hand([0.,0.,0.,1.]);
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let rig=json!({"matrixConvention":"row-major","joints":[root(0.),rest_hand],"inverse_bind_matrices":[identity,identity],
            "components":[{"joint_indices":[[1],[0],[0]],"weights":[[1.],[1.],[1.]]}]});
        let skin=json!({"maximumVertices":16,"maximumFaces":32,"maximumJoints":2,"maximumInfluences":2,
            "maximumComponents":4,"maximumPoses":3,"maximumIterations":64,"maximumPairChecks":128,"maximumPolarIterations":32,
            "minimumEdgeLength":0.0001,"minimumDoubleArea":0.0001,"minimumScale":0.1,"maximumScale":2.,
            "weightTolerance":1e-8,"quaternionTolerance":1e-8,"matrixTolerance":1e-8,"inverseTolerance":1e-12,
            "polarTolerance":1e-10,"solverTolerance":1e-10,"minimumEdgeRatio":0.8,"maximumEdgeRatio":1.2,
            "minimumAreaRatio":0.8,"maximumAreaRatio":1.2,"maximumDualLinearDifference":0.0001});
        let poses=crate::owned_skin::retained_skin_transform_bank(&rig,&[json!({"joints":[root(0.25),rest_hand]}),
            json!({"joints":[root(0.5),hand([0.,0.,q,q])]})],&skin,&mut b,&c).unwrap();
        let body_a=local_points.map(|[x,y,z]|[x,y,z+0.25].map(Range::exact));
        let body_z=local_points.map(|[x,y,z]|[x,y,z+0.5].map(Range::exact));
        let read=|req:&Value,grant:&Value,b:&mut Budget|verify(req,grant,&rig,&poses,&rest_geo,&rest_source,&body_a,&body_z,&tri,None,None,b,&c);
        let result=read(&req,&grant,&mut b).unwrap();
        assert_eq!(result["state"],"retained-joint-carriage-replayed-and-independently-observed");
        assert_eq!(result["continuousEquippedMotionVerified"],false);
        let p=&result["independentlyPlacedEquipment"]["heldout"]["vertices"][0];
        assert!((p[1].as_f64().unwrap()-3.).abs()<1e-9);
        // Exercise the real general hierarchy instead of replacing its
        // motion with an affine interpolation of the two placed meshes.
        let first_pose=json!({"joints":[root(0.25),rest_hand]});
        let last_pose=json!({"joints":[root(0.5),hand([0.,0.,q,q])]});
        let path=crate::owned_skin::RetainedJointPath::read(&rig,&first_pose,&last_pose,&skin,&mut b,&c).unwrap();
        let body=ArticulatedBody{path,points:local_points.into_iter().enumerate().map(|(i,p)|
            super::super::SkinPoint::read(p.map(Range::exact),&rig["components"][0]["joint_indices"][i],
                &rig["components"][0]["weights"][i],2,1e-8,2,&mut b,&c).unwrap()).collect()};
        let body_capture=json!({"schema":"asterion.character-observed-combined-body-rig-segment/1",
            "partition":"heldout","epistemic":"measured-registered-time-series","clockUnit":"microseconds",
            "startPoseSha256":start_pose,"endPoseSha256":end_pose,"startMicroseconds":0,"endMicroseconds":100,
            "pathLaw":"retained-articulated-local-trs","evidenceRoot":"independent-body-segment",
            "sourceWork":"independent-body-film","captureLineage":["independent-body-film"],
            "sourceMediaSha256":"8".repeat(64),"observations":[{"timeMicroseconds":50,"maximumTimeErrorMicroseconds":0}]});
        let policy=json!({"maximumObservationSamples":4,"maximumRequestedSamples":3,"maximumSubdivisionDepth":14,
            "maximumCells":8192,"maximumPairs":8192,"maximumSampleGapMicroseconds":100});
        let sample_times=json!([25,75]);
        let sweep=Sweep::read(&body_capture,&sample_times,&policy,&Value::Null,&body_fit["observedFitPose"],
            &body_heldout["observedHeldoutPose"],&mut b,&c).unwrap();
        let mut timed=base(3,"equipment-film");
        timed["schema"]=json!("asterion.character-observed-carried-element-motion/1");
        timed["partition"]=json!("heldout");timed["epistemic"]=json!("measured-registered-equipment-time-series");
        timed["elementIdentity"]=json!("satchel");timed["elementKind"]=json!("equipment");
        timed["originalElementGeometryDigest"]=json!(model);timed["retainedMountDigest"]=heldout["retainedMountDigest"].clone();
        for key in ["clockUnit","startPoseSha256","endPoseSha256","startMicroseconds","endMicroseconds","pathLaw"]{
            timed[key]=body_capture[key].clone();
        }
        let analytic=|u:f64,p:Point|->Point{
            let a=std::f64::consts::FRAC_PI_2*u;
            let (s,c)=(libm::sin(a),libm::cos(a));
            [c*(p[0]+3.)-s*p[1],s*(p[0]+3.)+c*p[1],p[2]+0.25+0.25*u]
        };
        timed["observations"]=json!([{"timeMicroseconds":50,"maximumTimeErrorMicroseconds":0,
            "observedElementPose":{"triangles":tri,"vertices":local_points.map(|p|obs(analytic(0.5,p)))}}]);
        let mut timed_req=req.clone();let mut timed_grant=grant.clone();
        timed_req["verifyAttachedBodyEquipmentSweep"]=json!(true);
        timed_req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=body_capture.clone();
        timed_req["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipment"]["sweep"]=timed.clone();
        timed_grant["rigPoseReadback"]["equipmentSweep"]=pin("K01-independent-carried-equipment-time-series/v1",&timed,&mut b);
        timed_grant["rigPoseReadback"]["carriedEquipment"]["maximumPairs"]=json!(8192);
        let result=verify(&timed_req,&timed_grant,&rig,&poses,&rest_geo,&rest_source,&body_a,&body_z,&tri,
            Some(&sweep),Some(&body),&mut b,&c).unwrap();
        assert_eq!(result["continuousEquippedMotionVerified"],true);
        let receipt=&result["continuousEquippedMotionVerification"];
        assert_eq!(receipt["independentlyObservedEquipmentVertexChecks"],3);
        assert!(receipt["samples"][0]["components"].as_array().is_some_and(|v|v.len()==1&&v[0]["id"]=="satchel"));
        for (index,u) in [0.25,0.75].into_iter().enumerate(){
            let observed=&receipt["samples"][index]["components"][0]["vertexCentreLowerUpperMetres"];
            for (i,p) in local_points.into_iter().enumerate(){
                for (k,want) in analytic(u,p).into_iter().enumerate(){
                    assert!(observed[i][k][1].as_f64().unwrap()<=want+1e-10&&
                        observed[i][k][2].as_f64().unwrap()>=want-1e-10);
                }
            }
        }
        // Two independent local assets can be simultaneously consumed on
        // different actual joints; each is separately pinned and observed.
        // Individually safe carriage is insufficient if their moving
        // surfaces cross in the same scene.
        let make_roster=|x:f64,y:f64,b:&mut Budget|{
            let mut other_local=local.clone();let mut other_fit=fit.clone();let mut other_held=heldout.clone();let mut other_timed=timed.clone();
            for (record,digit,role) in [(&mut other_local,"4","local"),(&mut other_fit,"5","fit"),
                (&mut other_held,"9","heldout"),(&mut other_timed,"f","timed")]{
                record["elementIdentity"]=json!("separate-pouch");
                record["evidenceRoot"]=json!(format!("other-{role}"));
                record["sourceWork"]=json!(format!("other-work-{role}"));
                record["captureLineage"]=json!([format!("other-ancestor-{role}")]);
                record["sourceMediaSha256"]=json!(digit.repeat(64));
            }
            other_local["nativeLocalElement"]["id"]=json!("separate-pouch");
            other_local["nativeLocalElement"]["frame"]=json!("pouch-local");
            other_fit["retainedMount"]["localFrame"]=json!("pouch-local");
            other_fit["retainedMount"]["jointId"]=json!("root");
            other_fit["retainedMount"]["matrix"]=json!([[1.,0.,0.,x],[0.,1.,0.,y],[0.,0.,1.,0.],[0.,0.,0.,1.]]);
            let geom=digest("K01-independent-carried-element-local-native-geometry/v1",&other_local["nativeLocalElement"],b,&c).unwrap();
            let mount=digest("K01-combined-character-rig-native-element-mount/v1",&other_fit["retainedMount"],b,&c).unwrap();
            for row in [&mut other_fit,&mut other_held,&mut other_timed]{row["originalElementGeometryDigest"]=json!(geom);}
            for row in [&mut other_held,&mut other_timed]{row["retainedMountDigest"]=json!(mount);}
            let placed=|u:f64|json!({"triangles":tri,"vertices":local_points.map(|[a,z,w]|obs([a+x,z+y,w+0.25+0.25*u]))});
            other_fit["observedElementPose"]=placed(0.);
            other_held["observedElementPose"]=placed(1.);
            other_timed["observations"][0]["observedElementPose"]=placed(0.5);
            let mut roster_req=timed_req.clone();let mut roster_grant=timed_grant.clone();
            let mut first=timed_grant["rigPoseReadback"].clone();
            for field in ["fit","heldout","sweep"]{first.as_object_mut().unwrap().remove(field);}
            let mut second=first.clone();second["carriedEquipment"]["elementIdentity"]=json!("separate-pouch");
            second["equipmentGeometry"]=pin("K01-independent-carried-equipment-geometry/v1",&other_local,b);
            second["equipmentFit"]=pin("K01-original-carried-equipment-fit/v1",&other_fit,b);
            second["equipmentHeldout"]=pin("K01-independent-carried-equipment-posed-original/v1",&other_held,b);
            second["equipmentSweep"]=pin("K01-independent-carried-equipment-time-series/v1",&other_timed,b);
            let original=roster_req["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipment"].take();
            roster_req["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipmentRoster"]=json!([original,
                {"local":other_local,"fit":other_fit,"heldout":other_held,"sweep":other_timed}]);
            for field in ["carriedEquipment","equipmentGeometry","equipmentFit","equipmentHeldout","equipmentSweep"]{
                roster_grant["rigPoseReadback"].as_object_mut().unwrap().remove(field);
            }
            roster_grant["rigPoseReadback"]["carriedEquipmentRoster"]=json!({
                "schema":"asterion.character-separately-enrolled-carried-equipment-roster/1",
                "maximumVertices":6,"maximumFaces":2,"maximumPairs":8192,"elements":[first,second]});
            (roster_req,roster_grant)
        };
        let check_roster=|request:&Value,grant:&Value,b:&mut Budget|verify(request,grant,&rig,&poses,&rest_geo,&rest_source,
            &body_a,&body_z,&tri,Some(&sweep),Some(&body),b,&c);
        let (roster_req,roster_grant)=make_roster(-4.,-4.,&mut b);
        let equipped=check_roster(&roster_req,&roster_grant,&mut b).unwrap();
        assert_eq!(equipped["combinedRosterVerified"],true);
        assert_eq!(equipped["completeElementCount"],2);
        assert_eq!(equipped["continuousEquippedMotionVerified"],true);
        assert_eq!(equipped["continuousEquippedMotionVerification"]["allElementPairsInOneDirectedShell"],true);
        assert_eq!(equipped["continuousEquippedMotionVerification"]["samples"][0]["components"].as_array().unwrap().len(),2);
        let (crossing,grant_crossing)=make_roster(2.,2.,&mut b);
        let collision=check_roster(&crossing,&grant_crossing,&mut b).unwrap();
        assert_eq!(collision["combinedRosterVerified"],true);
        assert_eq!(collision["continuousEquippedMotionVerified"],false);
        assert!(collision["elementResults"].as_array().unwrap().iter().all(|v|v["continuousEquippedMotionVerified"]==true));
        let (overlap,grant_overlap)=make_roster(3.,0.,&mut b);
        let collision=check_roster(&overlap,&grant_overlap,&mut b).unwrap();
        assert_eq!(collision["combinedRosterVerified"],false);
        assert_eq!(collision["state"],"unresolved-cross-element-or-body-equipped-surface-contact");
        let mut too_small=roster_grant.clone();
        too_small["rigPoseReadback"]["carriedEquipmentRoster"]["maximumVertices"]=json!(5);
        assert!(check_roster(&roster_req,&too_small,&mut b).is_err());
        let mut forged=roster_req.clone();
        forged["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipmentRoster"][1]["heldout"]["sourceWork"]=fit["sourceWork"].clone();
        assert!(check_roster(&forged,&roster_grant,&mut b).is_err());

        timed["observations"][0]["observedElementPose"]["vertices"][0]["position"][0]=json!(1.5);
        timed_grant["rigPoseReadback"]["equipmentSweep"]=pin("K01-independent-carried-equipment-time-series/v1",&timed,&mut b);
        timed_req["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipment"]["sweep"]=timed;
        let result=verify(&timed_req,&timed_grant,&rig,&poses,&rest_geo,&rest_source,&body_a,&body_z,&tri,
            Some(&sweep),Some(&body),&mut b,&c).unwrap();
        assert_eq!(result["continuousEquippedMotionVerified"],false);
        assert_eq!(result["continuousEquippedMotionVerification"]["state"],"unresolved-carried-equipment-timed-original-disagrees");

        let mut contradicted=heldout.clone();
        contradicted["observedElementPose"]["vertices"][0]["position"][1]=json!(2.9);
        grant["rigPoseReadback"]["equipmentHeldout"]=pin("K01-independent-carried-equipment-posed-original/v1",&contradicted,&mut b);
        req["retainedBodyAttachment"]["rigPoseReadback"]["carriedEquipment"]["heldout"]=contradicted;
        assert_eq!(read(&req,&grant,&mut b).unwrap()["state"],"unresolved-carried-equipment-independent-original-does-not-match-mount");
    }
}
