//! Held-out cap interior correspondences carried by original registered pose
//! evidence. Resolve the material point from decoded topology, never a face
//! index, an export receipt or the cap constructor.
use super::{array,number,positive,vector,Point,Budget,Result,Value};
use crate::{native_geometry::exact_triangle_weights,owned_mechanics::interval::Range};
use serde_json::json;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(super) const SCHEMA:&str="asterion.registered-trim-cap-interior-pose/1";
pub(super) fn observe(component:&Value,pose:&Value,source_faces:&[[Point;3]],posed_faces:&[[Point;3]],
    actual_triangles:&[[usize;3]],cap_faces:&[usize],face_labels:&[Value],required:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let mut matched=BTreeSet::<(&str,&str)>::new();
    let mut materials=BTreeSet::<[u64;3]>::new();
    let mut measured_labels=BTreeSet::new();
    let mut measured_anchors=BTreeSet::new();
    let mut reports=Vec::new();
    let mut maximum=0f64;
    let mut probes=0u64;
    for original in array(&pose["evidence"])?{
        b.charge(16,c)?;
        if original["schema"]!=SCHEMA||original["component"]!=component["id"]{continue;}
        let source=original["sourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)))
            .ok_or("E_EVIDENCE: exact registered trim cap original content digest")?;
        if original["pose"]!=pose["id"]||original["coordinateFrame"]!="component-local-metric"
            ||original["registration"]!="independent-metric-observation"{
            return Err("E_EVIDENCE: cap interior observation is not bound to the exact held-out pose and coordinate frame".into());
        }
        let rows=array(&original["samples"])?;
        if !(1..=1024).contains(&rows.len())||reports.len().checked_add(rows.len()).is_none_or(|n|n>4096){
            return Err("E_LIMIT: actual registered cap interior observation extent".into());
        }
        for row in rows{
            b.charge(256,c)?;b.reserve(2048)?;
            let id=row["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: persistent original cap sample identity")?;
            let role=row["faceLabel"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_BINDING: original cap sample needs its labeled material region")?;
            if !matched.insert((source,id)){return Err("E_EVIDENCE: duplicate original cap interior measurement".into());}
            let bind=vector::<3>(&row["bindPointMeters"])?;
            let bits=bind.map(|v|if v==0.{0}else{v.to_bits()});
            if !materials.insert(bits){return Err("E_EVIDENCE: repeated bind point cannot act as independent cap interior coverage".into());}
            let observed=vector::<3>(&row["measuredPointMeters"])?;
            let uncertainty=number(&row["registrationRadiusMeters"])?;
            let limit=positive(&row["maximumTotalErrorMeters"])?;
            if uncertainty<0.||uncertainty>=limit{return Err("E_EVIDENCE: cap registration uncertainty exhausts the admitted residual".into());}
            let mut found=None;
            let mut support=[usize::MAX;3];
            let mut support_len=0usize;
            let mut bound_faces=BTreeSet::new();
            for &face in cap_faces{
                b.charge(32,c)?;
                if face_labels[face]!=role{continue;}
                let tri=source_faces[face];
                if (0..3).any(|axis|bind[axis]<tri.iter().map(|p|p[axis]).fold(f64::INFINITY,f64::min)
                    ||bind[axis]>tri.iter().map(|p|p[axis]).fold(f64::NEG_INFINITY,f64::max)){continue;}
                probes=probes.checked_add(1).ok_or("E_LIMIT: original interior exact cap probes")?;
                if let Some(weights)=exact_triangle_weights(bind,tri,b,c)?{
                    let mut actual=[usize::MAX;3];let mut len=0usize;
                    for (corner,w) in weights.iter().enumerate(){
                        if w[1]==0.{continue;}
                        if w[0]<=0.{return Err("E_UNIDENTIFIED: unresolved strictly positive cap material coordinate".into());}
                        actual[len]=actual_triangles[face][corner];len+=1;
                    }
                    actual[..len].sort_unstable();
                    if len==0||found.is_some()&&(support!=actual||support_len!=len||len==3){
                        return Err("E_EVIDENCE: ambiguous overlapping material support for original cap interior measurement".into());
                    }
                    if found.is_none(){found=Some((face,weights));support=actual;support_len=len;}
                    b.reserve(64)?;bound_faces.insert(face);
                }
            }
            let (face,weights)=found.ok_or("E_EVIDENCE: original held-out material point does not lie on an actual decoded cap face")?;
            // A point on a triangulation edge or an interior inserted
            // vertex is still cap material. Prove complete active topology
            // incidence and reject any true cap/exterior material seam.
            if support_len<3{
                let domain=&support[..support_len];
                let mut incident=0usize;
                for (i,triangle) in actual_triangles.iter().enumerate(){
                    b.charge(16,c)?;
                    if !domain.iter().all(|index|triangle.contains(index)){continue;}
                    if face_labels[i]!=role||!bound_faces.contains(&i){
                        return Err("E_EVIDENCE: held-out material location lies on the outer cap seam or spans unrelated faces".into());
                    }
                    incident+=1;
                }
                if incident!=bound_faces.len()||support_len==2&&incident!=2||support_len==1&&incident<3{
                    return Err("E_TOPOLOGY: incomplete actual interior cap material fan".into());
                }
            }
            let mut l1=Range::exact(0.);
            let mut prediction=[[0.;2];3];
            for axis in 0..3{
                let coordinate=(0..3).fold(Range::exact(0.),|value,vertex|
                    value.add(Range::interval(weights[vertex][0],weights[vertex][1])
                        .mul(Range::exact(posed_faces[face][vertex][axis]))));
                let error=coordinate.sub(Range::exact(observed[axis]));
                if !error.defined{return Err("E_EXPORT: bounded decoded cap interior mismatch required".into());}
                prediction[axis]=[coordinate.low,coordinate.high];
                l1=l1.add(Range::exact(error.low.abs().max(error.high.abs())));
            }
            // L1 conservatively upper-bounds measured Euclidean residual.
            // Account for independent registration error without fitting to
            // these samples or allowing averaging to hide a failed sample.
            let total=l1.add(Range::exact(uncertainty));
            if !total.defined||total.high>limit{
                return Err("E_EXPORT: actual decoded cap interior misses a held-out registered posed sample".into());
            }
            maximum=maximum.max(total.high);measured_labels.insert(role);
            measured_anchors.insert((role,bits));
            reports.push(json!({"id":id,"originalSha256":source,"faceLabel":role,"actualDecodedFace":face,
                "bindPointMeters":bind,"materialSupportVertices":support_len,"actualIncidentCapFaces":bound_faces.len(),
                "evaluatedPredictionBoundsMeters":prediction,"maximumResidualIncludingRegistrationMeters":total.high}));
        }
    }
    for requirement in required{
        let role=requirement.as_str().or_else(||requirement["role"].as_str())
            .ok_or("E_BINDING: exact required held-out cap role")?;
        if !measured_labels.contains(role){
            return Err("E_EVIDENCE: missing required held-out interior measurements for a selected cap role".into());
        }
        if requirement.is_object(){
            for point in array(&requirement["points"])?{
                b.charge(16,c)?;
                let bits=vector::<3>(point)?.map(|v|if v==0.{0}else{v.to_bits()});
                if !measured_anchors.contains(&(role,bits)){
                    return Err("E_EVIDENCE: each actual fitted cap material point must be present in every admitted independent pose".into());
                }
            }
        }
    }
    if reports.is_empty(){return Ok(None);}
    Ok(Some(json!({"state":"independently-compared-measured-cap-interior","sampleCount":reports.len(),
        "maximumResidualIncludingRegistrationMeters":maximum,"exactMaterialIncidenceProbes":probes,
        "usedForFitting":false,"unsampledSurfaceAndBetweenPoseAgreementProved":false,"samples":reports})))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn exact_material_edge_and_interior_fan_do_not_mean_the_outer_seam(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let points=[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.],[0.5,0.5,0.]];
        let faces=[[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
        let bind=faces.map(|face|face.map(|i|points[i]));
        let measured=|bind:[f64;3]|json!({"id":"p","evidence":[{"schema":SCHEMA,"component":"cap-shell",
            "sourceSha256":"a".repeat(64),"pose":"p","coordinateFrame":"component-local-metric",
            "registration":"independent-metric-observation","samples":[{"id":"s","faceLabel":"cap",
                "bindPointMeters":bind,"measuredPointMeters":[bind[0],bind[1],0.25],
                "registrationRadiusMeters":0.001,"maximumTotalErrorMeters":0.01}]}]});
        let posed=bind.map(|face|face.map(|p|[p[0],p[1],0.25]));
        let component=json!({"id":"cap-shell"});let labels:[Value;4]=std::array::from_fn(|_|json!("cap"));
        for (sample,expected) in [([0.5,0.5,0.],1),([0.25,0.25,0.],2)]{
            let report=observe(&component,&measured(sample),&bind,&posed,&faces,&[0,1,2,3],&labels,&[],&mut b,&c).unwrap().unwrap();
            assert_eq!(report["samples"][0]["materialSupportVertices"],expected);
        }
        assert!(observe(&component,&measured([0.5,0.,0.]),&bind,&posed,&faces,&[0,1,2,3],&labels,&[],&mut b,&c).is_err());
    }
}
