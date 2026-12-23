//! Replay an independently enrolled retained combined skin against separate
//! actual fit and held-out metric poses. No weights or hidden support fitted here.
use super::{count,positive,size,tuple,Point,Range,RationalVertex};
use crate::{owned_inference::Budget,owned_skin,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_attached_rig_sweep.rs"]mod sweep;
#[path="owned_character_carried_equipment.rs"]mod carried_equipment;
type Matrix=[[f64;4];4];
type Box3=[Range;3];
fn array(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or("E_BINDING: combined rig observed incidence array".into())}
fn unresolved(state:&str)->Value{json!({"state":state,"nativePosedBody":null,
    "originalUnposedBodyRetained":true,"heldoutUsedForFitting":false,"canonicalMutation":false})}
fn identities<'a>(v:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<[BTreeSet<&'a str>;4]>{
    let mut ids:[BTreeSet<&str>;4]=std::array::from_fn(|_|BTreeSet::new());
    for (i,key) in ["evidenceRoot","sourceMediaSha256","sourceWork","captureLineage"].into_iter().enumerate(){
        let value=&v[key];
        if let Some(rows)=value.as_array(){
            if i!=3{return Err("E_EVIDENCE: exact original combined-rig source identity".into());}
            for row in rows{
                let pin=row.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: actual capture ancestor pin")?;
                b.charge(u64::try_from(pin.len())?+32,c)?;b.reserve(128)?;
                if !ids[i].insert(pin){return Err("E_EVIDENCE: duplicate combined pose capture ancestor".into());}
            }
        }else if let Some(pin)=value.as_str().filter(|v|!v.is_empty()&&v.len()<=256){
            b.charge(u64::try_from(pin.len())?+32,c)?;b.reserve(128)?;
            ids[i].insert(pin);
        }else if !value.is_null(){
            return Err("E_EVIDENCE: actual combined-rig source identity".into());
        }
    }
    Ok(ids)
}
fn shared_identity(left:&[BTreeSet<&str>;4],right:&[BTreeSet<&str>;4],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for a in left{for z in right{
        b.charge(u64::try_from(a.len().checked_add(z.len()).ok_or("E_LIMIT: exact source identity comparisons")?)?
            .checked_mul(64).ok_or("E_LIMIT: exact source identity comparison work")?,c)?;
        if !a.is_disjoint(z){return Ok(true);}
    }}
    Ok(false)
}

fn original_source_pin(v:&Value,ids:&[BTreeSet<&str>;4],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for pin in std::iter::once(&v["evidence"]).chain(
        ["nativeDepth","nativeColor","nativeMask"].into_iter().flat_map(|key|[&v[key]["sourceRoot"],&v[key]["sha256"]])){
        if let Some(pin)=pin.as_str(){
            b.charge(u64::try_from(pin.len())?+32,c)?;
            if ids.iter().any(|rows|rows.contains(pin)){return Ok(true);}
        }
    }
    Ok(false)
}

pub(super) fn original_attachment_digest(assembled:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let _=super::super::digest_pin(&assembled["retainedMeasuredBodySource"]["candidateDigest"])?;
        let _=super::super::digest_pin(&assembled["inferredPatchSource"]["sourceChartDigest"])?;
        let fields=["sourceMaps","retainedMeasuredBodySource","inferredPatchSource","registeredMeasuredCollar","inferredPatchSources"];
        for key in fields{
            let bytes=crate::native_program::value_bytes(&assembled[key],b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(256).ok_or("E_LIMIT: exact retained attachment correspondence extent")?)?;
            b.charge(bytes.div_ceil(16)+1,c)?;
        }
        let mut source=json!({"faceSources":assembled["sourceMaps"],"retainedMeasuredBodySource":assembled["retainedMeasuredBodySource"],
            "inferredPatchSource":assembled["inferredPatchSource"],"registeredMeasuredCollar":assembled["registeredMeasuredCollar"]});
        if let Some(roster)=assembled["inferredPatchSources"].as_array(){
            if roster.len()<2{return Err("E_INTEGRITY: complete multiple inference provenance roster".into());}
            for row in roster{
                let _=super::super::digest_pin(&row["sourceChartDigest"])?;
            }
            source["inferredPatchSources"]=assembled["inferredPatchSources"].clone();
        }
        if let Some(uncertainty)=assembled.get("unresolvedOriginalGeometry"){
            let extent=crate::native_program::value_bytes(uncertainty,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_add(256).ok_or("E_LIMIT: retained disputed original coverage in attachment identity")?)?;
            b.charge(extent.div_ceil(16)+1,c)?;
            source["unresolvedOriginalGeometry"]=uncertainty.clone();
        }
        super::super::body_rig::digest("K01-measured-inferred-attached-body-source-correspondence/v1",&source,b,c)
    })
}

pub(super) fn overlaps_capture(source:&Value,prior:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.with_live_scope(|b|{
        let own=identities(source,b,c)?;
        let other=identities(prior,b,c)?;
        Ok(shared_identity(&own,&other,b,c)?||original_source_pin(prior,&own,b,c)?)
    })
}
fn independent(source:&Value,request:&Value,attached:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let ids=identities(source,b,c)?;
    if ids.iter().any(BTreeSet::is_empty){return Err("E_EVIDENCE: complete independent source work and capture ancestry".into());}
    let collar=&attached["registrationCollar"];
    let earlier=request["vertices"].as_array().into_iter().flatten()
        .chain(["occlusionCapture","shapeReference"].into_iter().filter_map(|k|request.get(k)))
        .chain(request["textureCaptures"].as_array().into_iter().flatten())
        .chain(super::prior_completion_captures(request))
        .chain(super::attached_pose::originals(&attached["poseObservation"]))
        .chain([&collar["fit"],&collar["heldout"]]).filter(|v|!v.is_null());
    for prior in earlier{
        b.charge(64,c)?;
        let shares=b.with_live_scope(|b|{
            let prior_ids=identities(prior,b,c)?;
            Ok(shared_identity(&ids,&prior_ids,b,c)?||original_source_pin(prior,&ids,b,c)?)
        })?;
        if shares{
            return Err("E_EVIDENCE: combined rig or pose reuses an original reconstruction source or ancestor".into());
        }
    }
    Ok(())
}
pub(super) fn check_extension_originals(source:&Value,request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let p=&grant["rigPoseReadback"]["measuredRigExtension"];
        let prior=array(&source["sourceRigCapturePins"])?;
        if prior.is_empty(){return Err("E_EVIDENCE: exact original measured rig fit and heldout ancestry must be retained".into());}
        let mut identities_seen=BTreeSet::new();
        for row in prior{
            b.charge(32,c)?;
            let id=row.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact retained measured rig ancestor root")?;
            if !identities_seen.insert(id){return Err("E_EVIDENCE: repeated measured rig ancestor root".into());}
            b.reserve(96)?;
        }
        let root=p["evidenceRoot"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: independently enrolled measured rig result source root")?;
        identities_seen.insert(root);
        let source=&request["retainedBodyAttachment"]["rigPoseReadback"];
        for record in [&source["fit"],&source["heldout"],&source["sweep"]].into_iter().filter(|v|!v.is_null()){
            let independent=identities(record,b,c)?;
            if independent.iter().any(|ids|!ids.is_disjoint(&identities_seen)){
                return Err("E_EVIDENCE: combined original-pose fit or heldout shares measured-rig capture ancestry".into());
            }
        }
        Ok(())
    })
}

fn scoped(record:&Value,pin:&Value,grant:&Value,request:&Value,geometry_digest:&str,authority_digest:&str,domain:&str,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let _=super::super::digest_pin(&record["sourceMediaSha256"])?;
    if record["evidenceRoot"]!=pin["evidenceRoot"]||record["evidenceRoot"]==grant["evidenceRoot"]||
        record["sourceMediaSha256"]!=pin["sourceMediaSha256"]||record["registeredRestPoseSha256"]!=grant["registeredPoseSha256"]||
        record["registeredTargetStateSha256"]!=grant["registeredTargetStateSha256"]||record["characterForm"]!=grant["characterForm"]||
        record["component"]!=grant["component"]||record["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]||
        record["frame"]!=request["frame"]||record["units"]!="m"||record["attachedRestGeometryDigest"]!=geometry_digest||
        record["attachedSourceCorrespondenceDigest"]!=authority_digest||
        super::super::body_rig::digest(domain,record,b,c)?!=super::super::digest_pin(&pin["recordDigest"])?{
        return Err("E_SCOPE: separately signed same-form combined rig, exact native rest geometry and measurement scope".into());
    }
    Ok(())
}
fn compare(predicted:Box3,row:&Value,tolerance:f64,worst:&mut f64)->Result<bool>{
    if row.is_null(){return Ok(false);}
    if row["state"]!="observed-registered-metric"{return Err("E_EVIDENCE: actual registered combined-surface measurement".into());}
    let actual=tuple::<3>(&row["position"])?;
    let error=positive(&row["maximumPositionErrorMetres"])?;
    for i in 0..3{
        let d=predicted[i].sub(Range::exact(actual[i]));
        let upper=Range::exact(d.low.abs().max(d.high.abs())).add(Range::exact(error));
        if !d.defined||!upper.defined||upper.high>tolerance{return Ok(false);}
        *worst=worst.max(upper.high);
    }
    Ok(true)
}
fn measured_bounds(row:&Value)->Result<Box3>{
    let point=tuple::<3>(&row["position"])?;
    let error=positive(&row["maximumPositionErrorMetres"])?;
    Ok(point.map(|v|Range::exact(v).add(Range::interval(-error,error))))
}
fn seam_check(seam:&BTreeMap<usize,BTreeSet<usize>>,samples:Option<&Value>,primary:&Value,posed:Box3,
    max_error:f64,worst:&mut f64,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    if seam.len()<2{return Ok(Some(0));}
    let Some(rows)=samples.and_then(Value::as_array).filter(|v|v.len()==seam.len())else{return Ok(None);};
    b.with_live_scope(|b|{
        let mut owners=BTreeSet::new();
        let mut common=measured_bounds(primary)?;
        for sample in rows{
            b.charge(96,c)?;b.reserve(96)?;
            let patch=count(&sample["sourcePatchIndex"])?;
            let face=count(&sample["sourceFace"])?;
            if !owners.insert(patch)||!seam.get(&patch).is_some_and(|v|v.contains(&face))||
                !compare(posed,sample,max_error,worst)?{return Ok(None);}
            let next=measured_bounds(sample)?;
            for axis in 0..3{
                if !common[axis].defined||!next[axis].defined{return Ok(None);}
                common[axis]=Range::interval(common[axis].low.max(next[axis].low),common[axis].high.min(next[axis].high));
                if !common[axis].defined{return Ok(None);}
            }
        }
        Ok(Some(rows.len()))
    })
}
fn pose_vertex(rest:Box3,ids:&Value,weights:&Value,bank:&[Matrix],maximum:usize,tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Box3>{
    let ids=array(ids)?;let weights=array(weights)?;
    if ids.is_empty()||ids.len()!=weights.len()||ids.len()>maximum{return Err("E_RIG: bounded exact retained vertex joint support".into());}
    b.reserve(u64::try_from(ids.len())?.checked_mul(112).ok_or("E_LIMIT: retained vertex pose joint incidence")?)?;
    let mut unique=BTreeSet::new();let mut result=[Range::exact(0.);3];let mut sum=Range::exact(0.);
    for (id,weight) in ids.iter().zip(weights){
        b.charge(192,c)?;
        let id=count(id)?;
        let w=weight.as_f64().filter(|x|x.is_finite()&&(0. ..=1.).contains(x)).ok_or("E_RIG: nonnegative measured skin weight")?;
        if !unique.insert(id){return Err("E_RIG: retained vertex repeats its joint".into());}
        let matrix=bank.get(id).ok_or("E_RIG: actual retained joint index")?;
        sum=sum.add(Range::exact(w));
        for axis in 0..3{
            let transform=(0..3).fold(Range::exact(matrix[axis][3]),|a,k|
                a.add(Range::exact(matrix[axis][k]).mul(rest[k])));
            result[axis]=result[axis].add(Range::exact(w).mul(transform));
        }
    }
    if !sum.defined||sum.low<1.-tolerance||sum.high>1.+tolerance||result.iter().any(|v|!v.defined){
        return Err("E_RIG: retained influence partition or directed posed arithmetic failed".into());
    }
    Ok(result)
}
type DirectedMatrix=[[Range;4];4];
pub(super) fn directed_transform(matrix:&DirectedMatrix,point:Box3)->Box3{
    std::array::from_fn(|i|(0..3).fold(matrix[i][3],|a,k|a.add(matrix[i][k].mul(point[k]))))
}
struct SkinPoint{rest:Box3,support:Vec<(usize,f64)>}
impl SkinPoint{
    fn read(rest:Box3,ids:&Value,weights:&Value,maximum:usize,tolerance:f64,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let ids=array(ids)?;let weights=array(weights)?;
        if ids.is_empty()||ids.len()!=weights.len()||ids.len()>maximum{return Err("E_RIG: bounded retained articulated vertex influence extent".into());}
        b.reserve(u64::try_from(ids.len())?.checked_mul(32).and_then(|n|n.checked_add(160)).ok_or("E_LIMIT: retained articulated skin incidence")?)?;
        let mut support=Vec::new();support.try_reserve_exact(ids.len())?;
        let mut total=Range::exact(0.);
        for (id,weight) in ids.iter().zip(weights){
            b.charge(64,c)?;
            let id=count(id)?;
            let w=weight.as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_RIG: actual retained articulated skin weight")?;
            if id>=joints||support.iter().any(|&(i,_)|i==id){return Err("E_RIG: unique actual articulated vertex joint incidence".into());}
            total=total.add(Range::exact(w));support.push((id,w));
        }
        if !total.defined||total.low<1.-tolerance||total.high>1.+tolerance{
            return Err("E_RIG: retained articulated skin partition".into());
        }
        Ok(Self{rest,support})
    }
    fn project(&self,bank:&[DirectedMatrix],b:&mut Budget,c:&AtomicBool)->Result<Box3>{
        let mut point=[Range::exact(0.);3];
        for &(id,w) in &self.support{
            b.charge(192,c)?;
            let matrix=bank.get(id).ok_or("E_RIG: actual articulated skin matrix incidence")?;
            let transformed=directed_transform(matrix,self.rest);
            for k in 0..3{point[k]=point[k].add(transformed[k].mul(Range::exact(w)));}
        }
        Ok(point)
    }
}
/// Retain the actual rest-geometry enclosures, not the two posed meshes.
/// Independently verified timed measurements and all interval cells reuse
/// the same original native joint hierarchy and skin influence roster.
pub(super) struct ArticulatedBody{
    pub(super) path:owned_skin::RetainedJointPath,
    points:Vec<SkinPoint>,
}
impl ArticulatedBody{
    pub(super) fn project_bank(&self,bank:&[DirectedMatrix],b:&mut Budget,c:&AtomicBool)->Result<Vec<Box3>>{
        b.reserve(u64::try_from(self.points.len())?.checked_mul(96).ok_or("E_LIMIT: actual articulated body vertex projection")?)?;
        let mut output=Vec::new();output.try_reserve_exact(self.points.len())?;
        for vertex in &self.points{output.push(vertex.project(bank,b,c)?);}
        Ok(output)
    }
    pub(super) fn project(&self,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Vec<Box3>>{
        let output=b.with_live_scope(|b|{
            let bank=self.path.bank(u,b,c)?;
            self.project_bank(&bank,b,c)
        })?;
        b.reserve(u64::try_from(output.len())?.checked_mul(96).ok_or("E_LIMIT: retained articulated body projection")?)?;
        Ok(output)
    }
}
fn endpoint_agreement(first:Box3,last:Box3,tolerance:f64,worst:&mut f64)->bool{
    first.into_iter().zip(last).all(|(a,z)|{
        let difference=a.sub(z);
        let upper=difference.low.abs().max(difference.high.abs());
        if !difference.defined||upper>tolerance{return false;}
        *worst=worst.max(upper);true
    })
}
pub(super) fn verify(assembled:&Value,request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_with_extension(assembled,request,grant,None,b,c)
}

pub(super) fn verify_with_extension(assembled:&Value,request:&Value,grant:&Value,derived:Option<(&Value,&Value)>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let p=&grant["rigPoseReadback"];
        let attached=&request["retainedBodyAttachment"];
        let fit=&attached["rigPoseReadback"]["fit"];let heldout=&attached["rigPoseReadback"]["heldout"];
        if p["schema"]!="asterion.character-separately-enrolled-combined-rig-pose-policy/1"||
            fit["schema"]!="asterion.character-retained-combined-body-rig-fit/1"||fit["partition"]!="fit"||
            heldout["schema"]!="asterion.character-observed-combined-body-pose/1"||heldout["partition"]!="heldout"||
            heldout["epistemic"]!="measured-metric-native-correspondence"||fit["heldoutUsedForFitting"]!=false{
            return Err("E_SCOPE: combined skin replay requires actual retained rig fitting and independent withheld measurement".into());
        }
        let rest=&assembled["nativeBody"];let maps=array(&assembled["sourceMaps"])?;
        let geometry=super::super::body_rig::body_geometry_digest(rest,b,c)?;
        let source_authority=original_attachment_digest(assembled,b,c)?;
        scoped(fit,&p["fit"],grant,request,&geometry,&source_authority,"K01-retained-combined-rig-fit/v1",b,c)?;
        scoped(heldout,&p["heldout"],grant,request,&geometry,&source_authority,"K01-independent-combined-posed-original/v1",b,c)?;
        independent(fit,request,attached,b,c)?;independent(heldout,request,attached,b,c)?;
        if b.with_live_scope(|b|{
            let a=identities(fit,b,c)?;let z=identities(heldout,b,c)?;
            shared_identity(&a,&z,b,c)
        })?{
            return Err("E_EVIDENCE: fit and withheld rig measurements share original ancestry".into());
        }
        let fit_pose=&fit["observedFitPose"];let held_pose=&heldout["observedHeldoutPose"];
        for pose in [fit_pose,held_pose]{
            if pose["registeredPoseSha256"]==grant["registeredPoseSha256"]||
                super::super::body_rig::digest("K01-measured-body-alternate-local-pose/v1",&pose["joints"],b,c)?
                !=super::super::digest_pin(&pose["registeredPoseSha256"])?{
                return Err("E_BINDING: exact independent original combined joint pose digest".into());
            }
        }
        let segment_record=&attached["rigPoseReadback"]["sweep"];
        let segment=if request["verifyAttachedBodyRigSweep"]==true{
            scoped(segment_record,&p["sweep"],grant,request,&geometry,&source_authority,"K01-independent-combined-posed-segment/v1",b,c)?;
            independent(segment_record,request,attached,b,c)?;
            if b.with_live_scope(|b|{
                let own=identities(segment_record,b,c)?;
                for original in [fit,heldout]{
                    let shares=b.with_live_scope(|b|{
                        let ids=identities(original,b,c)?;
                        shared_identity(&own,&ids,b,c)
                    })?;
                    if shares{return Ok(true);}
                }
                Ok(false)
            })?{return Err("E_EVIDENCE: withheld timed pose record shares endpoint registration or reconstruction ancestry".into());}
            Some(sweep::Sweep::read(segment_record,&request["attachedRigSampleTimesMicroseconds"],&p["sweep"],fit,fit_pose,held_pose,b,c)?)
        }else{None};
        if derived.is_some()!=!p["measuredRigExtension"].is_null()||derived.is_some()&&!fit["nativeRiggedBody"].is_null(){
            return Err("E_SCOPE: choose the bound measured-origin extension or a separately retained complete original fit, never both".into());
        }
        let rig=derived.map(|(rig,_)|rig).unwrap_or(&fit["nativeRiggedBody"]);
        if rig["space"]!="rig-bind-world"||rig["frame"]!=rest["frame"]||rig["units"]!="m"||rig["characterForm"]!=rest["characterForm"]||
            rig["restPoseSha256"]!=grant["registeredPoseSha256"]||
            super::super::body_rig::body_geometry_digest(rig,b,c)?!=geometry{
            return Err("E_BINDING: retained rig must own the complete exact composed geometry and bind frame".into());
        }
        let policy=&p["skinPolicy"];
        // Only the actual owned hierarchy and inverse-bind evaluator supplies
        // skin matrices; no substitute arithmetic or inferred influences.
        let poses=b.with_live_scope(|b|{
            let poses=json!([{"joints":fit_pose["joints"]},{"joints":held_pose["joints"]}]);
            b.reserve(crate::native_program::value_bytes(&poses,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            owned_skin::retained_skin_transform_bank(rig,array(&poses)?,policy,b,c)
        })?;
        let matrix_bytes=u64::try_from(poses.iter().try_fold(0usize,|s,v|s.checked_add(v.len()).ok_or("E_LIMIT: retained skin matrices"))?)?
            .checked_mul(160).ok_or("E_LIMIT: retained combined pose transform storage")?;
        b.reserve(matrix_bytes)?;
        if fit_pose["registeredPoseSha256"]==held_pose["registeredPoseSha256"]||poses[0]==poses[1]{
            return Err("E_EVIDENCE: combined rig fit and heldout must be distinct actual posed transforms".into());
        }
        let max_error=positive(&p["maximumCoordinateErrorMetres"])?;
        let mut articulated=None;
        let supported=if let Some(segment)=&segment{
            if segment.is_articulated(){
                let path=owned_skin::RetainedJointPath::read(rig,fit_pose,held_pose,policy,b,c)?;
                let matched=path.matches_endpoints(&poses[0],&poses[1],positive(&policy["matrixTolerance"])?,b,c)?;
                if matched{articulated=Some(ArticulatedBody{path,points:Vec::new()});}
                matched
            }else{
                segment.admit_native_bank(&fit_pose["joints"],&held_pose["joints"],&poses[0],&poses[1],max_error,
                    positive(&policy["matrixTolerance"])?,b,c)?
            }
        }else{false};
        let segment_readback=segment.as_ref().filter(|_|supported);
        let mut timed_banks=Vec::new();
        let mut endpoint_banks=None;
        if let (Some(body),Some(segment))=(&articulated,segment_readback){
            b.reserve(u64::try_from(segment.samples.len())?.checked_mul(96).ok_or("E_LIMIT: actual articulated timed bank roster")?)?;
            timed_banks.try_reserve_exact(segment.samples.len())?;
            for sample in segment.samples{
                timed_banks.push(body.path.bank(segment.parameter(sample)?,b,c)?);
            }
            endpoint_banks=Some([body.path.bank(Range::exact(0.),b,c)?,body.path.bank(Range::exact(1.),b,c)?]);
        }
        let equipment=request["verifyAttachedBodyEquipment"]==true;
        if let Some(segment)=segment_readback{
            for sample in segment.samples{
                b.charge(96,c)?;
                if array(&sample["components"])?.len()!=array(&rest["components"])?.len(){
                    return Err("E_BINDING: complete time-resolved signed native body components".into());
                }
            }
        }
        let maximum=size(&policy["maximumInfluences"])?;let unity=positive(&policy["weightTolerance"])?;
        let max_pairs=size(&p["maximumPosePairs"])?;
        if max_pairs>16_777_216{return Err("E_LIMIT: directed combined body pair checks".into());}
        let parts=array(&rest["components"])?;let rig_parts=array(&rig["components"])?;
        let fit_parts=array(&fit_pose["components"])?;let observed_parts=array(&held_pose["components"])?;
        if [maps.len(),rig_parts.len(),fit_parts.len(),observed_parts.len()].iter().any(|v|*v!=parts.len())||
            parts.len()>size(&policy["maximumComponents"])?{
            return Err("E_BINDING: complete same-ordered combined body part catalogs".into());
        }
        let mut vertices_left=size(&policy["maximumVertices"])?;
        let mut faces_left=size(&policy["maximumFaces"])?;
        let mut output=Vec::new();let mut all=Vec::new();let mut all_faces=Vec::new();
        let mut worst=0f64;let mut heldout_worst=0f64;let mut seam_checks=0usize;
        let mut timed_worst=0f64;let mut timed_seams=0usize;let mut starts=Vec::new();let mut endpoint_error=0.;
        let mut timed_disagreement=None;
        for i in 0..parts.len(){
            let part=&parts[i];let bound=&rig_parts[i];let fitted=&fit_parts[i];let observed=&observed_parts[i];
            let faces=array(&part["triangles"])?;let vertices=array(&part["vertices"])?;
            let n=vertices.len();
            vertices_left=vertices_left.checked_sub(n).ok_or("E_LIMIT: combined rig vertex extent")?;
            faces_left=faces_left.checked_sub(faces.len()).ok_or("E_LIMIT: combined rig face extent")?;
            if [bound,fitted,observed,&maps[i]].iter().any(|v|v.get("id").or_else(||v.get("component"))!=part.get("id"))||
                fitted["triangles"]!=part["triangles"]||observed["triangles"]!=part["triangles"]||
                !bound["capCorrective"].is_null(){
                return Err("E_BINDING: actual ordered authored pose triangles and independent source maps".into());
            }
            let weights=array(&bound["weights"])?;let joints=array(&bound["joint_indices"])?;
            let a=array(&fitted["vertices"])?;let z=array(&observed["vertices"])?;
            if [weights.len(),joints.len(),a.len(),z.len()].iter().any(|v|*v!=n){
                return Err("E_BINDING: complete actual signed combined skin and pose vertex incidence".into());
            }
            let sources=array(&maps[i]["faceSources"])?;
            if faces.len()!=sources.len(){return Err("E_INTEGRITY: actual combined seam source extent".into());}
            b.reserve(u64::try_from(n)?.checked_mul(448).ok_or("E_LIMIT: actual directed combined rig readback vertex storage")?)?;
            let mut seam=vec![BTreeMap::<usize,BTreeSet<usize>>::new();n];
            let offset=all.len();
            for (face,source) in faces.iter().zip(sources){
                let row=array(face)?;
                if row.len()!=3{return Err("E_BINDING: actual combined posed face incidence".into());}
                let src=count(&source["sourcePatchIndex"])?;let original=count(&source["sourceFace"])?;
                let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                for v in ids{
                    let owners=seam.get_mut(v).ok_or("E_INTEGRITY: actual combined pose vertex index")?;
                    b.charge(32,c)?;b.reserve(120)?;
                    owners.entry(src).or_default().insert(original);
                }
                b.reserve(64)?;
                all_faces.push(ids.map(|v|offset+v));
            }
            let observed_seams=observed["seamVertices"].as_object().ok_or("E_BINDING: actual source-side welded pose checks")?;
            if observed_seams.len()!=seam.iter().filter(|v|v.len()>=2).count(){
                return Ok(unresolved("unresolved-incomplete-independent-combined-posed-seam-observations"));
            }
            let mut timed=Vec::new();
            if let Some(segment)=segment_readback{
                b.reserve(u64::try_from(segment.samples.len())?.checked_mul(112).ok_or("E_LIMIT: retained timed probe references")?)?;
                timed.try_reserve_exact(segment.samples.len())?;
                for sample in segment.samples{
                    b.charge(128,c)?;
                    let row=&sample["components"][i];
                    let sample_vertices=array(&row["vertices"])?;
                    if row.get("id").or_else(||row.get("component"))!=part.get("id")||
                        row["triangles"]!=part["triangles"]||sample_vertices.len()!=n{
                        return Err("E_BINDING: measured timed segment must reopen each same ordered native face and vertex".into());
                    }
                    let side_rows=row["seamVertices"].as_object().ok_or("E_BINDING: measured timed seam side incidence")?;
                    if side_rows.len()!=observed_seams.len(){
                        timed_disagreement=Some("unresolved-incomplete-timed-combined-rig-seam");
                    }
                    timed.push((segment.parameter(sample)?,sample_vertices,side_rows));
                }
            }
            if segment_readback.is_some()||equipment{
                b.reserve(u64::try_from(n)?.checked_mul(96).ok_or("E_LIMIT: fit directed vertex endpoints retained for future use")?)?;
                starts.try_reserve_exact(n)?;
            }
            let mut emitted=Vec::new();emitted.try_reserve_exact(n)?;
            let original=&part["sourceAuthority"]["rationalRefinement"];
            for k in 0..n{
                let display=tuple::<3>(&vertices[k])?;
                let rest_vertex=if original.is_null(){display.map(Range::exact)}else{
                    let exact=array(&original["exactVertices"])?.get(k).ok_or("E_INTEGRITY: actual rational rest vertex authority")?;
                    let (_,enclosure)=RationalVertex::read(exact,b,c)?.presentation(b,c)?;
                    std::array::from_fn(|axis|Range::interval(enclosure[axis][0].min(display[axis]),enclosure[axis][1].max(display[axis])))
                };
                let (fit_position,posed)=b.with_live_scope(|b|->Result<_>{
                    Ok((pose_vertex(rest_vertex,&joints[k],&weights[k],&poses[0],maximum,unity,b,c)?,
                        pose_vertex(rest_vertex,&joints[k],&weights[k],&poses[1],maximum,unity,b,c)?))
                })?;
                if !compare(fit_position,&a[k],max_error,&mut worst)?||!compare(posed,&z[k],max_error,&mut heldout_worst)?{
                    return Ok(unresolved("unresolved-combined-rig-has-unsupported-or-conflicting-posed-vertex"));
                }
                let vertex_key=k.to_string();
                let side=observed_seams.get(&vertex_key);
                if seam[k].len()>=2&&side.and_then(Value::as_array).is_none_or(|rows|rows.len()!=seam[k].len()){
                    return Ok(unresolved("unresolved-incomplete-independent-combined-posed-seam-observations"));
                }
                let Some(checked)=seam_check(&seam[k],side,&z[k],posed,max_error,&mut heldout_worst,b,c)?else{
                    return Ok(unresolved("unresolved-independent-posed-seam-source-side-conflict"));
                };
                seam_checks=seam_checks.checked_add(checked).ok_or("E_LIMIT: actual independent seam check count")?;
                if segment_readback.is_some()||equipment{starts.push(fit_position);}
                if let Some(segment)=segment_readback{
                    b.charge(640,c)?;
                    let vertex=if let Some(body)=articulated.as_mut(){
                        let point=SkinPoint::read(rest_vertex,&joints[k],&weights[k],maximum,unity,poses[0].len(),b,c)?;
                        let banks=endpoint_banks.as_ref().ok_or("E_INTEGRITY: independently rebound articulated endpoint banks")?;
                        let first=point.project(&banks[0],b,c)?;
                        let last=point.project(&banks[1],b,c)?;
                        if !endpoint_agreement(first,fit_position,max_error,&mut endpoint_error)||
                            !endpoint_agreement(last,posed,max_error,&mut endpoint_error){
                            timed_disagreement=Some("unresolved-articulated-sweep-differs-from-retained-skinned-endpoint");
                        }
                        body.points.push(point);
                        body.points.last()
                    }else{
                        if !segment.equivalent_endpoint(fit_position,posed,max_error,&mut endpoint_error){
                            timed_disagreement=Some("unresolved-rigid-sweep-differs-from-retained-skinned-endpoint");
                        }
                        None
                    };
                    for (probe,&(alpha,observations,seams)) in timed.iter().enumerate(){
                        b.charge(if segment.is_rigid(){768}else{160},c)?;
                        if timed_disagreement.is_some(){break;}
                        let predicted=if let Some(vertex)=vertex{
                            let bank=timed_banks.get(probe).ok_or("E_INTEGRITY: actual timed articulated bank incidence")?;
                            vertex.project(bank,b,c)?
                        }else{segment.pose(fit_position,posed,alpha)};
                        if !compare(predicted,&observations[k],max_error,&mut timed_worst)?{
                            timed_disagreement=Some("unresolved-withheld-timed-combined-rig-vertex");break;
                        }
                        let Some(checked)=seam_check(&seam[k],seams.get(&vertex_key),&observations[k],predicted,max_error,&mut timed_worst,b,c)?else{
                            timed_disagreement=Some("unresolved-incomplete-or-conflicting-timed-combined-rig-seam");break;
                        };
                        timed_seams=timed_seams.checked_add(checked).ok_or("E_LIMIT: timed source-side correspondence count")?;
                    }
                }
                let point:Point=posed.map(|v|(v.low*0.5+v.high*0.5).clamp(v.low,v.high));
                emitted.push(point);all.push(posed);
            }
            if maps[i]["nativeOpenBoundaryEdges"].as_array().is_some_and(Vec::is_empty){
                let oriented=b.with_live_scope(|b|{
                    b.reserve(u64::try_from(faces.len())?.checked_mul(96).ok_or("E_LIMIT: reopened closed posed body triangles")?)?;
                    let triangles=all_faces[all_faces.len()-faces.len()..].iter()
                        .map(|&f|f.map(|v|emitted[v-offset])).collect::<Vec<_>>();
                    crate::native_geometry::shell_orientation(&triangles,b,c)
                })?;
                if oriented!=std::cmp::Ordering::Greater{return Ok(unresolved("unresolved-combined-posed-closed-shell-orientation"));}
                if segment_readback.is_some_and(|segment|segment.is_rigid()){
                    let fit_oriented=b.with_live_scope(|b|{
                        b.reserve(u64::try_from(faces.len())?.checked_mul(96).ok_or("E_LIMIT: original rigid start orientation triangles")?)?;
                        let triangles=all_faces[all_faces.len()-faces.len()..].iter().map(|&face|face.map(|v|
                            starts[v].map(|r|r.low*0.5+r.high*0.5))).collect::<Vec<_>>();
                        crate::native_geometry::shell_orientation(&triangles,b,c)
                    })?;
                    if fit_oriented!=std::cmp::Ordering::Greater{timed_disagreement=Some("unresolved-rigid-start-closed-shell-orientation");}
                }
            }
            b.reserve(crate::native_program::value_bytes(&part["triangles"],b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            output.push(json!({"id":part["id"],"vertices":emitted,"triangles":part["triangles"]}));
        }
        let mut remaining=max_pairs;
        if seam_checks==0||!crate::owned_mechanics::verify_directed_shell_cell(&all,&all_faces,max_pairs,&mut remaining,b,c)?{
            return Ok(unresolved("unresolved-combined-posed-body-directed-shell"));
        }
        let sweep=match &segment{
            None=>Value::Null,
            Some(_) if !supported=>unresolved("unresolved-enrolled-path-incompatible-with-retained-joint-matrices"),
            Some(segment)=>match timed_disagreement{
                Some(reason)=>unresolved(reason),
                None=>if let Some(body)=&articulated{
                    segment.finish_projected(all.len(),&all_faces,&output,0,usize::MAX,timed_worst,timed_seams,endpoint_error,
                        |u,b|body.project(u,b,c),b,c)?
                }else{segment.finish(&starts,&all,&all_faces,&output,timed_worst,timed_seams,endpoint_error,b,c)?},
            },
        };
        let equipment_verification=if equipment{
            let supported_sweep=segment_readback.filter(|_|sweep["continuousShellProof"]==true);
            let result=carried_equipment::verify(request,grant,rig,&poses,&geometry,&source_authority,&starts,&all,&all_faces,
                supported_sweep,articulated.as_ref(),b,c)?;
            b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            result
        }else{Value::Null};
        let rig_extent=crate::native_program::value_bytes(rig,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(rig_extent.checked_add(2048).ok_or("E_LIMIT: retained independently posed combined rig authority")?)?;
        Ok(json!({"schema":"asterion.character-verified-combined-body-pose/1","state":"retained-combined-rig-replayed-and-independently-measured",
            "nativeRiggedBody":rig,"measuredRigExtension":derived.map(|(_,proof)|proof),
            "nativePosedBody":{"frame":rest["frame"],"units":"m","space":"world","deformation":"final","components":output},
            "continuousPoseVerification":sweep,"carriedEquipmentVerification":equipment_verification,
            "actualOriginalSourceSideSeamChecks":seam_checks,"actualDirectedShellPairsChecked":max_pairs-remaining,
            "originalRestGeometryDigest":geometry,"originalAttachmentCorrespondenceDigest":source_authority,
            "sourceRecordDigests":{"fit":p["fit"]["recordDigest"],"heldout":p["heldout"]["recordDigest"],
                "sweep":if request["verifyAttachedBodyRigSweep"]==true{&p["sweep"]["recordDigest"]}else{&Value::Null}},
            "registeredPoseSha256":held_pose["registeredPoseSha256"],
            "actualFitCoordinateErrorUpperMetres":worst,"actualHeldoutCoordinateErrorUpperMetres":heldout_worst,
            "fitEvidenceRoot":fit["evidenceRoot"],"heldoutEvidenceRoot":heldout["evidenceRoot"],
            "retainedRigReplayedWithoutRefitting":derived.is_none(),"originalJointCatalogRefitted":false,"heldoutUsedForFitting":false,
            "poseLaw":"retained-linear-blend-actual-native-joint-transforms",
            "materialOrFuturePoseCoverageCertified":false,"canonicalMutation":false}))
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_combined_skin_refuses_unobserved_inferred_vertex_or_missing_seam_side(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let rest_pose="a".repeat(64);let cfg="b".repeat(64);let target="c".repeat(64);
        let points=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let faces=[[0,1,2],[1,0,3]];
        let joint=|z:f64|json!({"id":"root","parent":null,"translation":[0.,0.,z],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let native=json!({"frame":"world","units":"m","characterForm":"form","components":[
            {"id":"seam","vertices":points,"triangles":faces}]});
        let assembly=json!({"nativeBody":native,
            "retainedMeasuredBodySource":{"candidateDigest":"a".repeat(64),"evidenceRoot":"prior"},
            "inferredPatchSource":{"sourceChartDigest":"b".repeat(64)},
            "sourceMaps":[{"component":"seam","nativeOpenBoundaryEdges":[[0,2],[2,1],[1,3],[3,0]],
            "faceSources":[{"sourcePatchIndex":0,"sourceFace":0},{"sourcePatchIndex":1,"sourceFace":0}]}]});
        let geometry=super::super::super::body_rig::body_geometry_digest(&assembly["nativeBody"],&mut b,&cancel).unwrap();
        let authority=original_attachment_digest(&assembly,&mut b,&cancel).unwrap();
        let digest=|domain:&str,v:&Value,b:&mut Budget|super::super::super::body_rig::digest(domain,v,b,&cancel).unwrap();
        let measurement=|point:Point,z:f64|json!({"state":"observed-registered-metric","position":[point[0],point[1],point[2]+z],
            "maximumPositionErrorMetres":0.00001});
        let observed_pose=|z:f64,b:&mut Budget|{
            let joints=json!([joint(z)]);
            let pose_pin=digest("K01-measured-body-alternate-local-pose/v1",&joints,b);
            let observed=points.map(|v|measurement(v,z));
            json!({"registeredPoseSha256":pose_pin,"joints":joints,"components":[{"component":"seam","triangles":faces,"vertices":observed}]})
        };
        let mut rig=assembly["nativeBody"].clone();
        rig["space"]=json!("rig-bind-world");rig["matrixConvention"]=json!("row-major");rig["restPoseSha256"]=json!(rest_pose);
        rig["joints"]=json!([joint(0.)]);
        rig["inverse_bind_matrices"]=json!([[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]);
        rig["components"][0]["weights"]=json!([[1.],[1.],[1.],[1.]]);
        rig["components"][0]["joint_indices"]=json!([[0],[0],[0],[0]]);
        let signed=|root:&str,work:&str,media:&str|json!({"evidenceRoot":root,"sourceWork":work,"sourceMediaSha256":media,
            "captureLineage":[work],"registeredRestPoseSha256":rest_pose,"registeredTargetStateSha256":target,
            "characterForm":"form","component":"body","frame":"world","units":"m","bareConfigurationSha256":cfg,
            "attachedRestGeometryDigest":geometry,"attachedSourceCorrespondenceDigest":authority});
        let mut fit=signed("rig-fit","rig-fit-work",&"d".repeat(64));
        fit["schema"]=json!("asterion.character-retained-combined-body-rig-fit/1");
        fit["partition"]=json!("fit");fit["heldoutUsedForFitting"]=json!(false);
        fit["nativeRiggedBody"]=rig;fit["observedFitPose"]=observed_pose(0.25,&mut b);
        let mut heldout=signed("rig-withheld","rig-withheld-work",&"e".repeat(64));
        heldout["schema"]=json!("asterion.character-observed-combined-body-pose/1");
        heldout["partition"]=json!("heldout");heldout["epistemic"]=json!("measured-metric-native-correspondence");
        heldout["observedHeldoutPose"]=observed_pose(0.5,&mut b);
        let side=|vertex:usize,patch:usize|{
            let mut observed=measurement(points[vertex],0.5);
            observed["sourceFace"]=json!(0);observed["sourcePatchIndex"]=json!(patch);observed
        };
        heldout["observedHeldoutPose"]["components"][0]["seamVertices"]=json!({
            "0":[side(0,0),side(0,1)],"1":[side(1,0),side(1,1)]});
        let fit_pin=digest("K01-retained-combined-rig-fit/v1",&fit,&mut b);
        let held_pin=|v:&Value,b:&mut Budget|digest("K01-independent-combined-posed-original/v1",v,b);
        let skin=json!({"maximumVertices":16,"maximumFaces":32,"maximumJoints":2,"maximumInfluences":2,
            "maximumComponents":4,"maximumPoses":3,"maximumIterations":64,"maximumPairChecks":128,"maximumPolarIterations":32,
            "minimumEdgeLength":0.0001,"minimumDoubleArea":0.0001,"minimumScale":0.1,"maximumScale":2.,
            "weightTolerance":1e-8,"quaternionTolerance":1e-8,"matrixTolerance":1e-8,"inverseTolerance":1e-12,
            "polarTolerance":1e-10,"solverTolerance":1e-10,"minimumEdgeRatio":0.8,"maximumEdgeRatio":1.2,
            "minimumAreaRatio":0.8,"maximumAreaRatio":1.2,"maximumDualLinearDifference":0.0001});
        let mut grant=json!({"evidenceRoot":"original-rest-body","registeredPoseSha256":rest_pose,
            "registeredTargetStateSha256":target,"characterForm":"form","bareConfigurationSha256":cfg,"component":"body",
            "rigPoseReadback":{"schema":"asterion.character-separately-enrolled-combined-rig-pose-policy/1",
                "maximumCoordinateErrorMetres":0.001,"maximumPosePairs":128,"skinPolicy":skin,
                "fit":{"evidenceRoot":fit["evidenceRoot"],"sourceMediaSha256":fit["sourceMediaSha256"],"recordDigest":fit_pin},
                "heldout":{"evidenceRoot":heldout["evidenceRoot"],"sourceMediaSha256":heldout["sourceMediaSha256"],
                    "recordDigest":held_pin(&heldout,&mut b)}}});
        let mut req=json!({"frame":"world","retainedBodyAttachment":{"rigPoseReadback":{"fit":fit,"heldout":heldout}}});
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert_eq!(result["state"],"retained-combined-rig-replayed-and-independently-measured");
        assert_eq!(result["actualOriginalSourceSideSeamChecks"],4);
        let mut reattributed=assembly.clone();
        reattributed["inferredPatchSource"]["sourceChartDigest"]=json!("c".repeat(64));
        assert!(verify(&reattributed,&req,&grant,&mut b,&cancel).is_err());
        req["occlusionCapture"]=json!({"nativeDepth":{"sourceRoot":"different-alias","sha256":"d".repeat(64)}});
        assert!(verify(&assembly,&req,&grant,&mut b,&cancel).is_err());
        req["occlusionCapture"]=Value::Null;
        assert_eq!(result["nativePosedBody"]["components"][0]["vertices"][3],json!([0.,0.,1.5]));
        // A separate withheld camera sequence observes the same actual
        // source-side mesh at 375 ms. The caller asks for a different time.
        let mut probe=observed_pose(0.375,&mut b)["components"].clone();
        for vertex in 0..2{
            let sides=(0..2).map(|patch|{
                let mut sample=measurement(points[vertex],0.375);
                sample["sourcePatchIndex"]=json!(patch);sample["sourceFace"]=json!(0);sample
            }).collect::<Vec<_>>();
            if probe[0]["seamVertices"].is_null(){probe[0]["seamVertices"]=json!({});}
            probe[0]["seamVertices"].as_object_mut().unwrap().insert(vertex.to_string(),json!(sides));
        }
        let mut segment=signed("rig-timed-withheld","rig-timed-work",&"f".repeat(64));
        segment["schema"]=json!("asterion.character-observed-combined-body-rig-segment/1");
        segment["partition"]=json!("heldout");
        segment["epistemic"]=json!("measured-registered-time-series");
        segment["clockUnit"]=json!("microseconds");
        segment["pathLaw"]=json!("retained-affine-joint-translation");
        segment["startPoseSha256"]=fit["observedFitPose"]["registeredPoseSha256"].clone();
        segment["endPoseSha256"]=heldout["observedHeldoutPose"]["registeredPoseSha256"].clone();
        segment["startMicroseconds"]=json!(0);
        segment["endMicroseconds"]=json!(750000);
        segment["observations"]=json!([{"timeMicroseconds":375000,"maximumTimeErrorMicroseconds":5,"components":probe}]);
        let segment_pin=|v:&Value,b:&mut Budget|digest("K01-independent-combined-posed-segment/v1",v,b);
        grant["rigPoseReadback"]["sweep"]=json!({"evidenceRoot":segment["evidenceRoot"],"sourceMediaSha256":segment["sourceMediaSha256"],
            "recordDigest":segment_pin(&segment,&mut b),"maximumObservationSamples":3,"maximumRequestedSamples":4,
            "maximumSubdivisionDepth":7,"maximumCells":64,"maximumPairs":128,"maximumSampleGapMicroseconds":400000});
        req["verifyAttachedBodyRigSweep"]=json!(true);
        req["attachedRigSampleTimesMicroseconds"]=json!([187500]);
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=segment.clone();
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        let swept=&result["continuousPoseVerification"];
        assert_eq!(swept["state"],"native-affine-skin-segment-with-independent-observations-and-directed-shell");
        assert_eq!(swept["sourceSideSeamChecks"],4);
        let point=&swept["samples"][0]["components"][0]["vertexCentreLowerUpperMetres"][3][2];
        assert!(point[1].as_f64().unwrap()<=1.3125&&point[2].as_f64().unwrap()>=1.3125);

        req["attachedRigSampleTimesMicroseconds"]=json!([750001]);
        assert!(verify(&assembly,&req,&grant,&mut b,&cancel).is_err());
        req["attachedRigSampleTimesMicroseconds"]=json!([187500]);

        let mut reuse=segment.clone();
        reuse["captureLineage"]=json!(["rig-fit"]);
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&reuse,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=reuse;
        assert!(verify(&assembly,&req,&grant,&mut b,&cancel).is_err());

        let mut contradict=segment.clone();
        contradict["observations"][0]["components"][0]["vertices"][3]["position"][2]=json!(1.355);
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&contradict,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=contradict;
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert_eq!(result["continuousPoseVerification"]["state"],"unresolved-withheld-timed-combined-rig-vertex");
        assert!(!result["nativePosedBody"].is_null());
        // A separate physical case: independent withheld originals observe a
        // real horizontal turn. The fit model, not the heldout measurements,
        // prescribes the arc. Halfway in Cayley time the analytic cosine/sine
        // are exactly 3/5 and 4/5, unlike an affine chord or a 45-degree slerp.
        let mut rotated_fit=fit.clone();
        let model=json!({"schema":"asterion.character-retained-rigid-cayley-motion/1","rotationAxis":2,
            "rotationPivotMetres":[0.,0.,0.],"translationMetres":[0.,0.,0.25],"endTangentHalfAngle":1.});
        rotated_fit["continuousPoseModel"]=model.clone();
        let angled=|cos:f64,sin:f64,s:f64|->Value{
            let transform=|v:Point|[cos*v[0]-sin*v[1],sin*v[0]+cos*v[1],v[2]];
            let seam=|k:usize|{
                [0,1].map(|patch|{
                    let mut row=measurement(transform(points[k]),s);
                    row["sourceFace"]=json!(0);row["sourcePatchIndex"]=json!(patch);row
                })
            };
            json!([{"id":"seam","triangles":faces,"vertices":points.map(|v|measurement(transform(v),s)),
                "seamVertices":{"0":seam(0),"1":seam(1)}}])
        };
        let mut rotated_end=heldout.clone();
        let half=std::f64::consts::FRAC_1_SQRT_2;
        rotated_end["observedHeldoutPose"]["joints"][0]["rotation"]=json!([0.,0.,half,half]);
        let turn_pin=digest("K01-measured-body-alternate-local-pose/v1",&rotated_end["observedHeldoutPose"]["joints"],&mut b);
        rotated_end["observedHeldoutPose"]["registeredPoseSha256"]=json!(turn_pin);
        rotated_end["observedHeldoutPose"]["components"]=angled(0.,1.,0.5);
        let mut turned=segment;
        turned["pathLaw"]=json!("retained-rigid-principal-axis-cayley");
        turned["pathModelSha256"]=json!(digest("K01-retained-combined-rig-rigid-motion-model/v1",&model,&mut b));
        turned["endPoseSha256"]=json!(turn_pin);
        turned["observations"][0]["components"]=angled(0.6,0.8,0.375);
        let old_policy=grant["rigPoseReadback"].clone();
        grant["rigPoseReadback"]["fit"]["recordDigest"]=json!(digest("K01-retained-combined-rig-fit/v1",&rotated_fit,&mut b));
        grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(held_pin(&rotated_end,&mut b));
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&turned,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]=json!({"fit":rotated_fit,"heldout":rotated_end,"sweep":turned});
        req["attachedRigSampleTimesMicroseconds"]=json!([375000]);
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        let swept=&result["continuousPoseVerification"];
        assert_eq!(swept["state"],"native-rigid-rotation-segment-with-independent-observations-and-directed-shell");
        assert_eq!(swept["shellProofMethod"],"directed-start-shell-and-analytic-proper-isometry");
        let p=&swept["samples"][0]["components"][0]["vertexCentreLowerUpperMetres"][1];
        for (axis,want) in [0.6,0.8,0.375].into_iter().enumerate(){
            assert!(p[axis][1].as_f64().unwrap()<=want&&p[axis][2].as_f64().unwrap()>=want);
        }

        // Re-signing the observations with a different fit model digest
        // cannot turn the withheld capture into an authority for a new law.
        turned["pathModelSha256"]=json!("a".repeat(64));
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&turned,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=turned;
        assert!(verify(&assembly,&req,&grant,&mut b,&cancel).is_err());
        // General retained articulation: independently changing root and
        // child rotation axes, with a genuinely nonrigid mixed influence at
        // the tip. Timed observations are constructed analytically from
        // the signed original geometry, not by calling the native solver.
        let mut art_fit=fit.clone();let mut art_end=heldout.clone();
        let child=|rotation:[f64;4]|json!({"id":"child","parent":0,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":rotation});
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        art_fit["nativeRiggedBody"]["joints"]=json!([joint(0.),child([0.,0.,0.,1.])]);
        art_fit["nativeRiggedBody"]["inverse_bind_matrices"]=json!([identity,identity]);
        art_fit["nativeRiggedBody"]["components"][0]["weights"][3]=json!([0.25,0.75]);
        art_fit["nativeRiggedBody"]["components"][0]["joint_indices"][3]=json!([0,1]);
        art_fit["observedFitPose"]["joints"]=json!([joint(0.25),child([0.,0.,0.,1.])]);
        let angle_a=std::f64::consts::FRAC_PI_4;
        let angle_b=std::f64::consts::FRAC_PI_6;
        let mut root=joint(0.5);
        root["rotation"]=json!([0.,0.,libm::sin(angle_a*0.5),libm::cos(angle_a*0.5)]);
        art_end["observedHeldoutPose"]["joints"]=json!([root,
            child([libm::sin(angle_b*0.5),0.,0.,libm::cos(angle_b*0.5)])]);
        let observed_at=|u:f64|{
            let (ca,sa)=(libm::cos(angle_a*u),libm::sin(angle_a*u));
            let (cb,sb)=(libm::cos(angle_b*u),libm::sin(angle_b*u));
            let t=0.25+0.25*u;
            let posed=[[0.,0.,t],[ca,sa,t],[-sa,ca,t],
                [0.75*sa*sb,-0.75*ca*sb,t+0.25+0.75*cb]];
            let rows=posed.map(|p|json!({"state":"observed-registered-metric","position":p,"maximumPositionErrorMetres":0.00001}));
            let sides=|k:usize|[0,1].map(|patch|{
                let mut row=rows[k].clone();row["sourcePatchIndex"]=json!(patch);row["sourceFace"]=json!(0);row
            });
            (json!([{"id":"seam","triangles":faces,"vertices":rows,
                "seamVertices":{"0":sides(0),"1":sides(1)}}]),posed)
        };
        let start_pin=digest("K01-measured-body-alternate-local-pose/v1",&art_fit["observedFitPose"]["joints"],&mut b);
        let end_pin=digest("K01-measured-body-alternate-local-pose/v1",&art_end["observedHeldoutPose"]["joints"],&mut b);
        art_fit["observedFitPose"]["registeredPoseSha256"]=json!(start_pin);
        art_end["observedHeldoutPose"]["registeredPoseSha256"]=json!(end_pin);
        art_fit["observedFitPose"]["components"]=observed_at(0.).0;
        art_end["observedHeldoutPose"]["components"]=observed_at(1.).0;
        let mut art_segment=req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"].clone();
        art_segment["pathLaw"]=json!("retained-articulated-local-trs");
        art_segment.as_object_mut().unwrap().remove("pathModelSha256");
        art_segment["startPoseSha256"]=json!(start_pin);art_segment["endPoseSha256"]=json!(end_pin);
        art_segment["observations"][0]["components"]=observed_at(0.5).0;
        grant["rigPoseReadback"]=old_policy.clone();
        grant["rigPoseReadback"]["fit"]["recordDigest"]=json!(digest("K01-retained-combined-rig-fit/v1",&art_fit,&mut b));
        grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(held_pin(&art_end,&mut b));
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&art_segment,&mut b));
        grant["rigPoseReadback"]["sweep"]["maximumSubdivisionDepth"]=json!(14);
        grant["rigPoseReadback"]["sweep"]["maximumCells"]=json!(8192);
        grant["rigPoseReadback"]["sweep"]["maximumPairs"]=json!(8192);
        req["retainedBodyAttachment"]["rigPoseReadback"]=json!({"fit":art_fit,"heldout":art_end,"sweep":art_segment});
        req["attachedRigSampleTimesMicroseconds"]=json!([187500]);
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        let swept=&result["continuousPoseVerification"];
        assert_eq!(swept["state"],"native-articulated-trs-segment-with-independent-observations-and-directed-shell");
        assert_eq!(swept["sourceSideSeamChecks"],4);
        assert!(swept["actualIntervalShellCells"].as_u64().unwrap()>0);
        let actual=&swept["samples"][0]["components"][0]["vertexCentreLowerUpperMetres"];
        for (i,expected) in observed_at(0.25).1.into_iter().enumerate(){for k in 0..3{
            let range=&actual[i][k];
            assert!(range[1].as_f64().unwrap()<=expected[k]+1e-11&&range[2].as_f64().unwrap()>=expected[k]-1e-11);
            assert!(range[2].as_f64().unwrap()-range[1].as_f64().unwrap()<1e-7);
        }}
        art_segment["observations"][0]["components"][0]["vertices"][3]["position"][1]=json!(0.);
        grant["rigPoseReadback"]["sweep"]["recordDigest"]=json!(segment_pin(&art_segment,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=art_segment;
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert_eq!(result["continuousPoseVerification"]["state"],"unresolved-withheld-timed-combined-rig-vertex");
        assert!(!result["nativePosedBody"].is_null());

        grant["rigPoseReadback"]=old_policy;
        req["retainedBodyAttachment"]["rigPoseReadback"]["fit"]=fit;
        req["retainedBodyAttachment"]["rigPoseReadback"]["heldout"]=heldout.clone();
        req["verifyAttachedBodyRigSweep"]=json!(false);
        req["attachedRigSampleTimesMicroseconds"]=Value::Null;
        req["retainedBodyAttachment"]["rigPoseReadback"]["sweep"]=Value::Null;
        let mut bad=heldout.clone();
        bad["observedHeldoutPose"]["components"][0]["vertices"][3]=Value::Null;
        grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(held_pin(&bad,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["heldout"]=bad;
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert!(result["nativePosedBody"].is_null());
        assert_eq!(result["state"],"unresolved-combined-rig-has-unsupported-or-conflicting-posed-vertex");
        let mut reprojected=heldout.clone();
        reprojected["observedHeldoutPose"]["components"][0]["seamVertices"]["0"][1]["position"][2]=json!(0.5004);
        grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(held_pin(&reprojected,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["heldout"]=reprojected;
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert_eq!(result["state"],"unresolved-independent-posed-seam-source-side-conflict");
        heldout["observedHeldoutPose"]["components"][0]["seamVertices"]["0"][1]["sourcePatchIndex"]=json!(0);
        grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(held_pin(&heldout,&mut b));
        req["retainedBodyAttachment"]["rigPoseReadback"]["heldout"]=heldout;
        let result=verify(&assembly,&req,&grant,&mut b,&cancel).unwrap();
        assert!(result["nativePosedBody"].is_null());
        assert_eq!(result["state"],"unresolved-independent-posed-seam-source-side-conflict");
    }
}
