//! Reuse an independently enrolled detached original, never a guessed
//! completion of the worn silhouette. Exact per-plane clipping relates
//! nonmatching triangulations of folded surfaces in the registered state.
use super::{count,key,positive,size};
use super::super::{digest_pin,tuple,Point};
use crate::{native_geometry::{Bvh,RationalPlane,RationalVertex},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Triangle=[Point;3];
type Bank=BTreeMap<RationalPlane,Vec<(usize,Triangle)>>;

fn bound(value:&Value,maximum:usize)->Result<usize>{
    let n=size(value)?;
    if n>maximum{return Err("E_LIMIT: detached equipment proof bound".into());}Ok(n)
}
fn spend(used:&mut usize,n:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    *used=used.checked_add(n).filter(|v|*v<=maximum).ok_or("E_LIMIT: detached original correspondence pairs")?;
    b.charge(u64::try_from(n)?.checked_mul(64).ok_or("E_LIMIT: detached original correspondence work")?,c)
}
fn mesh(native:&Value,vmax:usize,fmax:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Point>,Vec<[usize;3]>)>{
    let vertices=native["vertices"].as_array().filter(|v|!v.is_empty()&&v.len()<=vmax)
        .ok_or("E_LIMIT: detached native vertex extent")?;
    let faces=native["triangles"].as_array().filter(|v|!v.is_empty()&&v.len()<=fmax)
        .ok_or("E_LIMIT: detached native triangle extent")?;
    b.reserve(u64::try_from(vertices.len())?.checked_mul(128).and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(128)?)).ok_or("E_LIMIT: detached native mesh workspace")?)?;
    let mut points=Vec::new();let mut triangles=Vec::new();let mut unique=BTreeSet::new();
    for row in vertices{b.charge(32,c)?;points.push(tuple::<3>(row)?);}
    for row in faces{
        b.charge(32,c)?;
        let ids=row.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: detached native triangular incidence")?;
        let ids=[count(&ids[0])?,count(&ids[1])?,count(&ids[2])?];
        let mut order=ids;order.sort_unstable();
        if order[0]==order[1]||order[1]==order[2]||order[2]>=points.len()||!unique.insert(order){
            return Err("E_EVIDENCE: detached native incidence is degenerate or duplicated".into());
        }
        triangles.push(ids);
    }
    Ok((points,triangles))
}
fn bank(points:&[Point],faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Bank>{
    let mut result=Bank::new();
    for (i,ids) in faces.iter().enumerate(){
        let triangle=ids.map(|j|points[j]);
        let plane=RationalPlane::from_triangle(triangle,b,c)?;
        b.reserve(plane.resident_bytes()?.checked_add(256).ok_or("E_LIMIT: detached supporting plane index")?)?;
        result.entry(plane).or_default().push((i,triangle));
    }Ok(result)
}
fn bounds(points:Triangle,axis:usize)->[f64;2]{
    points.into_iter().fold([f64::INFINITY,f64::NEG_INFINITY],|e,p|[e[0].min(p[axis]),e[1].max(p[axis])])
}
fn rational(triangle:Triangle,b:&mut Budget,c:&AtomicBool)->Result<[RationalVertex;3]>{
    Ok([RationalVertex::from_binary64(triangle[0],b,c)?,RationalVertex::from_binary64(triangle[1],b,c)?,RationalVertex::from_binary64(triangle[2],b,c)?])
}
fn retained(points:&[RationalVertex])->Result<u64>{
    points.iter().try_fold(0u64,|sum,p|sum.checked_add(p.resident_bytes()?).and_then(|n|n.checked_add(128)).ok_or_else(||"E_LIMIT: detached exact clipped vertices".into()))
}
/// Full area, not vertex coincidence or proximity. Each donor must lie on
/// the same exact supporting plane with the same directed surface normal.
/// Clipped cells must partition the target without gap or overlap.
fn cover(target:Triangle,donors:&Bank,used:&mut usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|->Result<Option<Value>>{
        let plane=RationalPlane::from_triangle(target,b,c)?;
        let Some(candidates)=donors.get(&plane)else{return Ok(None);};
        let axis=plane.dominant().0;
        let reference=rational(target,b,c)?;
        let sign=RationalVertex::orientation(&reference[0],&reference[1],&reference[2],axis,b,c)?;
        let mut cells=Vec::<[RationalVertex;3]>::new();let mut ids=Vec::new();
        let mut correspondence=Vec::new();
        for (index,triangle) in candidates{
            spend(used,1,maximum,b,c)?;
            if (0..3).any(|k|{let a=bounds(target,k);let z=bounds(*triangle,k);a[1]<z[0]||z[1]<a[0]}){continue;}
            let poly=b.with_live_scope(|b|->Result<Vec<RationalVertex>>{
                let donor=rational(*triangle,b,c)?;
                let mut zone=reference.to_vec();b.reserve(retained(&zone)?)?;
                for k in 0..3{
                    if zone.len()<3{break;}
                    let split=plane.edge_partition([triangle[k],triangle[(k+1)%3]],b,c)?;
                    let keep=split.side(&donor[(k+2)%3],b,c)?;
                    if keep==Ordering::Equal{return Err("E_EVIDENCE: detached donor has no oriented interior".into());}
                    let mut clipped=Vec::new();
                    for i in 0..zone.len(){
                        let a=&zone[i];let z=&zone[(i+1)%zone.len()];
                        let sa=split.side(a,b,c)?;let sz=split.side(z,b,c)?;
                        if (sa==Ordering::Equal||sa==keep)&&clipped.last()!=Some(a){
                            b.reserve(a.resident_bytes()?.checked_add(128).ok_or("E_LIMIT: detached clipped corner")?)?;
                            clipped.push(a.clone());
                        }
                        if sa!=Ordering::Equal&&sz!=Ordering::Equal&&sa!=sz{
                            let cross=RationalVertex::cut(a,z,&split,b,c)?;
                            if clipped.last()!=Some(&cross){
                                b.reserve(cross.resident_bytes()?.checked_add(128).ok_or("E_LIMIT: detached clipped edge")?)?;
                                clipped.push(cross);
                            }
                        }
                    }
                    if clipped.len()>1&&clipped.first()==clipped.last(){clipped.pop();}
                    zone=clipped;
                }
                Ok(zone)
            })?;
            if poly.len()<3{continue;}
            b.reserve(retained(&poly)?)?;
            let first=cells.len();
            let original=rational(*triangle,b,c)?;
            for i in 1..poly.len()-1{
                let orientation=RationalVertex::orientation(&poly[0],&poly[i],&poly[i+1],axis,b,c)?;
                if orientation==Ordering::Equal{continue;}
                if orientation!=sign{return Err("E_INTEGRITY: detached clipping reversed target incidence".into());}
                spend(used,1,maximum,b,c)?;
                if RationalVertex::orientation(&original[0],&original[1],&original[2],axis,b,c)?!=sign{
                    return Ok(None);
                }
                // Retain the actual overlap chart, not just a list of faces.
                // Exact world vertices are independently rebound to both
                // oriented original triangles with outward barycentric
                // enclosures. This is geometry correspondence only.
                let cell=[poly[0].clone(),poly[i].clone(),poly[i+1].clone()];
                b.reserve(retained(&cell)?)?;
                let mut mapped=Vec::new();
                for vertex in &cell{
                    let target=vertex.barycentric([&reference[0],&reference[1],&reference[2]],&plane,b,c)?
                        .ok_or("E_INTEGRITY: detached overlap escaped target triangle")?;
                    let donor=vertex.barycentric([&original[0],&original[1],&original[2]],&plane,b,c)?
                        .ok_or("E_INTEGRITY: detached overlap escaped original donor triangle")?;
                    b.reserve(1024)?;
                    mapped.push(json!({"exactWorldPoint":vertex.wire(b,c)?,
                        "targetBarycentricEnclosures":target,"donorBarycentricEnclosures":donor}));
                }
                b.reserve(256)?;
                correspondence.push(json!({"donorTriangle":index,"vertices":mapped}));
                cells.push(cell);
            }
            if cells.len()!=first{
                b.reserve(64)?;ids.push(*index);
            }
            let bytes=retained(&poly)?;drop(poly);b.release(bytes);
        }
        let count=cells.len();
        spend(used,count.checked_mul(count.saturating_sub(1)).ok_or("E_LIMIT: detached overlay pair extent")?/2,maximum,b,c)?;
        b.reserve(u64::try_from(count)?.checked_mul(64).ok_or("E_LIMIT: detached partition references")?)?;
        let tiles=cells.iter().map(|v|[&v[0],&v[1],&v[2]]).collect::<Vec<_>>();
        if !RationalVertex::exact_partition([&reference[0],&reference[1],&reference[2]],&tiles,&plane,b,c)?{return Ok(None);}
        Ok(Some(json!({"sourceTriangles":ids,"exactOrientedPartition":true,"clippedCells":count,
            "clippedCellCorrespondence":correspondence})))
    })?;
    if let Some(ref proof)=result{b.reserve(crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(result)
}
fn unresolved(reason:&str,details:Value)->Value{
    json!({"state":"unresolved","reason":reason,"details":details,"nativeEquipment":null,"canonicalMutation":false})
}

pub(super) fn reuse(observed:&Value,request:&Value,membership:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let original=&request["detachedEquipmentOriginal"];
    let policy=&membership["independentEquipment"];
    let grant=&policy["detachedOriginal"];
    let owner=&membership["existingEquipment"]["elementIdentity"];
    let result=b.with_live_scope(|b|->Result<Value>{
        if grant.is_null()||original["schema"]!="asterion.character-detached-element-original/1"
            ||original["characterForm"]!=membership["characterForm"]||original["elementIdentity"]!=*owner
            ||original["registeredPoseSha256"]!=membership["registeredPoseSha256"]
            ||original["frame"]!=request["frame"]||original["units"]!="m"
            ||original["evidenceRoot"]!=grant["evidenceRoot"]
            ||original["sourceMediaSha256"]!=grant["sourceMediaSha256"]
            ||original["nativeElementSha256"]!=grant["nativeElementSha256"]{
            return Err("E_SCOPE: independently enrolled detached original does not match registered Character element".into());
        }
        key(&original["sourceWork"])?;key(&original["acquisitionRevision"])?;
        digest_pin(&original["sourceMediaSha256"])?;
        let uncertainty=positive(&original["registrationUncertaintyMetres"])?;
        if uncertainty>positive(&grant["maximumRegistrationUncertaintyMetres"])?{
            return Err("E_EVIDENCE: detached original registration uncertainty exceeds enrolled scope".into());
        }
        let native=&original["nativeElement"];
        if super::body_rig::digest("K01-detached-element-native/1",native,b,c)?!=digest_pin(&grant["nativeElementSha256"])?{
            return Err("E_EVIDENCE: actual detached native original differs from enrolled content".into());
        }
        if native["frame"]!=original["frame"]||native["units"]!="m"||native["space"]!="world"||native["deformation"]!="final"||!native["transform"].is_null(){
            return Err("E_SCOPE: detached original requires actually registered world-space final geometry".into());
        }
        let measured=&observed["nativeEquipment"];
        if measured.is_null(){return Ok(unresolved("no-qualified-worn-equipment",Value::Null));}
        let vmax=bound(&policy["maximumSourceVertices"],524288)?;
        let fmax=bound(&policy["maximumSourceFaces"],1048576)?;
        let maximum=bound(&grant["maximumCorrespondencePairs"],16777216)?;
        let (points,faces)=mesh(native,vmax,fmax,b,c)?;
        let ownership=native["faceOwnership"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_EVIDENCE: detached original ownership roster")?;
        for entry in ownership{
            b.charge(32,c)?;
            if entry.as_array().is_none_or(|v|v.len()!=1||v[0]!=*owner){
                return Err("E_EVIDENCE: detached original contains foreign or ambiguous geometry".into());
            }
        }
        let Some(boundary)=super::independent_body::verify_attachment_topology(&faces,&points,b,c)?else{
            return Ok(unresolved("detached-original-nonmanifold",Value::Null));
        };
        let tree=Bvh::build(faces.len(),4,|i|Ok(faces[i].map(|v|points[v])),b,c)?;
        let (tested,hits)=tree.surface_intersections(&faces,bound(&policy["maximumCrossIntersectionPairs"],16777216)?,bound(&policy["maximumConflictPairs"],65536)?,b,c)?;
        if !hits.is_empty(){return Ok(unresolved("detached-original-intersections",json!(hits)));}
        let resident=tree.resident_bytes();drop(tree);b.release(resident);
        let reopened=crate::owned_element::isolate(native,owner,b,c)?;
        for field in ["vertices","triangles","faceOwnership"]{
            if reopened[field]!=native[field]{return Err("E_EVIDENCE: independent element consumer changed detached source geometry or authority".into());}
        }
        let (worn_points,worn_faces)=mesh(measured,vmax,fmax,b,c)?;
        let detached_bank=bank(&points,&faces,b,c)?;let worn_bank=bank(&worn_points,&worn_faces,b,c)?;
        let mut used=0;let mut forward=Vec::new();let mut reverse=Vec::new();let mut independently_observed=0usize;
        for (i,face) in worn_faces.iter().enumerate(){
            let Some(proof)=cover(face.map(|j|worn_points[j]),&detached_bank,&mut used,maximum,b,c)?else{
                return Ok(unresolved("detached-original-does-not-cover-qualified-worn-face",json!({"wornFace":i})));
            };
            b.reserve(256)?;forward.push(json!({"wornFace":i,"detachedCorrespondence":proof}));
        }
        for (i,face) in faces.iter().enumerate(){
            let proof=cover(face.map(|j|points[j]),&worn_bank,&mut used,maximum,b,c)?;
            if proof.is_some(){independently_observed+=1;}
            b.reserve(256)?;
            reverse.push(json!({"detachedFace":i,"wornState":if proof.is_some(){"fully-supported-by-qualified-worn-observation"}else{"detached-original-only-or-partially-supported"},
                "wornCorrespondence":proof,"registrationUncertaintyMetres":uncertainty}));
        }
        Ok(json!({"schema":"asterion.character-detached-element-reuse/1","state":"independent-original-with-registered-worn-correspondence",
            "elementIdentity":owner,"characterForm":membership["characterForm"],"registeredPoseSha256":membership["registeredPoseSha256"],
            "evidenceRoot":original["evidenceRoot"],"sourceMediaSha256":original["sourceMediaSha256"],
            "sourceWork":original["sourceWork"],"acquisitionRevision":original["acquisitionRevision"],
            "nativeElementSha256":original["nativeElementSha256"],"registrationUncertaintyMetres":uncertainty,
            "nativeEquipment":reopened,"wornToDetached":forward,"detachedToWorn":reverse,"actualCorrespondencePairs":used,
            "actualIntersectionPairs":tested,"remainingOpenBoundary":boundary,"fullySupportedDetachedFaces":independently_observed,
            "detachedOnlyOrPartiallySupportedFaces":faces.len()-independently_observed,
            "originalNativeAttributesRetained":true,"independentMaterialAndRigQualification":false,
            "independent2DUnchanged":true,"wholeElementCoverageCertified":false,"canonicalMutation":false}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(result)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn exact_nonmatching_folded_surface_partitions_and_rejects_missing_or_reversed_area(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let points=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[1.,1.,0.],[0.,0.,2.],[1.,0.,1.]];
        let faces=[[0,1,3],[0,3,2],[0,4,5],[0,5,1]];
        let both=bank(&points,&faces,&mut b,&c).unwrap();
        let mut used=0;
        let target=[points[0],points[1],points[2]];
        let proof=cover(target,&both,&mut used,1024,&mut b,&c).unwrap().unwrap();
        let plane=RationalPlane::from_triangle(target,&mut b,&c).unwrap();
        let reference=rational(target,&mut b,&c).unwrap();
        let mut midpoint=false;
        for cell in proof["clippedCellCorrespondence"].as_array().unwrap(){
            let index=count(&cell["donorTriangle"]).unwrap();
            let donor=rational(faces[index].map(|i|points[i]),&mut b,&c).unwrap();
            for mapped in cell["vertices"].as_array().unwrap(){
                let vertex=RationalVertex::read(&mapped["exactWorldPoint"],&mut b,&c).unwrap();
                let a=vertex.barycentric([&reference[0],&reference[1],&reference[2]],&plane,&mut b,&c).unwrap().unwrap();
                let z=vertex.barycentric([&donor[0],&donor[1],&donor[2]],&plane,&mut b,&c).unwrap().unwrap();
                assert_eq!(mapped["targetBarycentricEnclosures"],json!(a));
                assert_eq!(mapped["donorBarycentricEnclosures"],json!(z));
                if a==[[0.,0.],[0.5,0.5],[0.5,0.5]]{midpoint=true;}
            }
        }
        assert!(midpoint);
        assert_eq!(proof["clippedCells"],proof["clippedCellCorrespondence"].as_array().unwrap().len());
        assert!(cover([points[0],points[4],points[1]],&both,&mut used,1024,&mut b,&c).unwrap().is_some());
        assert!(cover([points[0],points[2],points[1]],&both,&mut used,1024,&mut b,&c).unwrap().is_none());
        let incomplete=bank(&points,&faces[1..],&mut b,&c).unwrap();
        assert!(cover([points[0],points[1],points[2]],&incomplete,&mut used,1024,&mut b,&c).unwrap().is_none());
    }
}
