//! E03 diagnosis and conservative repair of *newly decoded* mesh proposals.
//! Boundary edges are not defects: fabric, hair cards and other open surfaces
//! are valid. No measured or previously retained surface is modified here.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::{collections::{BTreeMap, BTreeSet, VecDeque}, sync::atomic::AtomicBool};

#[derive(Default)]
struct Counts {
    invalid: u64,
    degenerate: u64,
    duplicate: u64,
    non_manifold: u64,
    boundary: u64,
    winding: u64,
    unresolved: u64,
    unused: u64,
    flips: u64,
}
impl Counts {
    fn hard(&self) -> u64 { self.invalid + self.degenerate + self.duplicate + self.non_manifold + self.unresolved }
    fn json(&self)->Value {
        json!({"invalidTriangles":self.invalid,"degenerateTriangles":self.degenerate,
            "duplicateTriangles":self.duplicate,"nonManifoldEdges":self.non_manifold,
            "boundaryEdges":self.boundary,"windingConflicts":self.winding,
            "unresolvedWindingConflicts":self.unresolved,"unusedVertices":self.unused,
            "orientationRepairs":self.flips,"hardDefects":self.hard()})
    }
}
fn vec3(v:&Value)->Option<[f64;3]> {
    let a=v.as_array()?;
    if a.len()!=3{return None;}
    Some([a[0].as_f64()?,a[1].as_f64()?,a[2].as_f64()?]).filter(|p|p.iter().all(|n|n.is_finite()))
}
fn triple(v:&Value,n:usize)->Option<[usize;3]> {
    let a=v.as_array()?;
    if a.len()!=3{return None;}
    let ids=[usize::try_from(a[0].as_u64()?).ok()?,usize::try_from(a[1].as_u64()?).ok()?,usize::try_from(a[2].as_u64()?).ok()?];
    Some(ids).filter(|ids|ids.iter().all(|&i|i<n))
}
fn degenerate(a:[f64;3],z:[f64;3],c:[f64;3])->bool {
    // Scale before subtracting extreme finite coordinates. This is diagnostic,
    // not the later exact surface/independent evidence proof.
    let scale=a.into_iter().chain(z).chain(c).map(f64::abs).fold(0.,f64::max);
    if scale==0.{return true;}
    let u=std::array::from_fn::<_,3,_>(|i|z[i]/scale-a[i]/scale);
    let v=std::array::from_fn::<_,3,_>(|i|c[i]/scale-a[i]/scale);
    let cross=[u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]];
    cross.iter().all(|n|*n==0.)
}
fn component(part:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Counts,Vec<usize>)>{
    let vertices=part["vertices"].as_array().ok_or("E_TYPE: geometry proposal vertices")?;
    let triangles=part["triangles"].as_array().ok_or("E_TYPE: geometry proposal triangles")?;
    let scratch=(vertices.len() as u64).checked_mul(64)
        .and_then(|v|v.checked_add((triangles.len() as u64).checked_mul(768)?))
        .ok_or("E_LIMIT: geometry proposal diagnostic workspace")?;
    b.reserve(scratch)?;
    let result=(||->Result<(Counts,Vec<usize>)>{
        let mut counts=Counts::default();
        let points:Vec<_>=vertices.iter().map(vec3).collect();
        let mut used=vec![false;vertices.len()];
        let mut edges=BTreeMap::<(usize,usize),Vec<(usize,bool)>>::new();
        let mut distinct=BTreeSet::<[usize;3]>::new();
        let mut valid=vec![false;triangles.len()];
        for (face,row) in triangles.iter().enumerate(){
            b.charge(96,c)?;
            let Some(ids)=triple(row,vertices.len()) else{counts.invalid+=1; continue};
            let [Some(a),Some(z),Some(p)]=ids.map(|i|points[i]) else{counts.invalid+=1;continue};
            if ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]||degenerate(a,z,p){
                counts.degenerate+=1;continue;
            }
            let mut key=ids;key.sort_unstable();
            if !distinct.insert(key){counts.duplicate+=1;continue;}
            valid[face]=true;
            for k in 0..3 {
                let (i,j)=(ids[k],ids[(k+1)%3]);
                used[i]=true;
                edges.entry((i.min(j),i.max(j))).or_default().push((face,i<j));
            }
        }
        // Every isolated/open boundary is preserved. Edges shared by exactly
        // two triangles determine a parity constraint between their windings.
        let mut adjacency=vec![Vec::<(usize,bool)>::new();triangles.len()];
        let mut blocked=vec![false;triangles.len()];
        for rows in edges.values(){
            b.charge(8+(rows.len() as u64)*2,c)?;
            match rows.as_slice(){
                [_]=>counts.boundary+=1,
                [(a,x),(z,y)]=>{
                    let flip=x==y;
                    if flip{counts.winding+=1;}
                    adjacency[*a].push((*z,flip));adjacency[*z].push((*a,flip));
                }
                _=>{counts.non_manifold+=1;for (f,_) in rows{blocked[*f]=true;}}
            }
        }
        counts.unused=used.iter().filter(|v|!**v).count() as u64;
        let mut parity=vec![None;triangles.len()];
        let mut repairs=Vec::new();
        for start in 0..triangles.len(){
            b.charge(4,c)?;
            if !valid[start]||parity[start].is_some(){continue;}
            parity[start]=Some(false);
            let mut queue=VecDeque::from([start]);let mut group=Vec::new();
            let mut conflict=false;let mut non_manifold=false;
            while let Some(face)=queue.pop_front(){
                b.charge(16+adjacency[face].len() as u64*4,c)?;
                group.push(face);
                non_manifold|=blocked[face];
                let here=parity[face].ok_or("E_INTERNAL: geometry proposal parity")?;
                for &(other,relative) in &adjacency[face] {
                    let expected=here^relative;
                    match parity[other]{
                        None=>{parity[other]=Some(expected);queue.push_back(other);}
                        Some(actual)=>{conflict|=actual!=expected;}
                    }
                }
            }
            if conflict||non_manifold{
                // Never invent a topology change to repair a non-orientable
                // or non-manifold group. Candidate selection and the actual
                // topology preparation must resolve it instead.
                let local=group.iter().map(|&i|adjacency[i].iter().filter(|(j,flip)|*j>i&&*flip).count() as u64).sum::<u64>();
                counts.unresolved+=if conflict{local.max(1)}else{local};
                continue;
            }
            let flipped=group.iter().filter(|&&i|parity[i]==Some(true)).count();
            // The globally reversed solution is equivalent in consistency.
            // Retain the majority of the originally authored orientation.
            let inverse=flipped>group.len()-flipped;
            repairs.extend(group.into_iter().filter(|&i|parity[i]==Some(!inverse)));
        }
        repairs.sort_unstable();
        counts.flips=repairs.len() as u64;
        if triangles.is_empty()||vertices.is_empty(){counts.invalid+=1;}
        Ok((counts,repairs))
    })();
    b.release(scratch);
    result
}

/// Assess candidates without changing them. For the selected new proposal,
/// perform only parity-proven winding repairs (no vertex/skin/UV/face-label
/// mutation, no fabricated closure, no inferred symmetry or new geometry).
pub(super) fn diagnose(asset:&Value,repair:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let components=asset["components"].as_array().ok_or("E_TYPE: geometry proposal components")?;
    let original_bytes=crate::native_program::value_bytes(asset,b.max_bytes,0)?;
    let retained=if repair{original_bytes}else{0};
    b.reserve(retained.checked_add((components.len() as u64).checked_mul(2048).ok_or("E_LIMIT: geometry diagnosis report")?)
        .ok_or("E_LIMIT: geometry diagnosis report")?)?;
    let mut repaired=if repair{asset.clone()}else{Value::Null};
    let mut reports=Vec::new();let mut hard=0u64;let mut unused=0u64;let mut flips=0u64;
    for (index,part) in components.iter().enumerate(){
        b.charge(8,c)?;
        let (diagnosis,changes)=component(part,b,c)?;
        hard=hard.checked_add(diagnosis.hard()).ok_or("E_LIMIT: geometry defects")?;
        unused=unused.checked_add(diagnosis.unused).ok_or("E_LIMIT: geometry vertices")?;
        flips=flips.checked_add(diagnosis.flips).ok_or("E_LIMIT: geometry winding")?;
        if repair{
            let triangles=repaired["components"][index]["triangles"].as_array_mut().ok_or("E_INTERNAL: diagnosed triangles")?;
            for face in changes{
                b.charge(4,c)?;
                triangles[face].as_array_mut().ok_or("E_INTERNAL: diagnosed face")?.swap(1,2);
            }
        }
        reports.push(json!({"component":part["id"],"diagnosis":diagnosis.json()}));
    }
    if components.is_empty(){hard+=1;}
    Ok(json!({"schema":"asterion.e03-proposal-diagnosis/1","hardDefects":hard,
        "unusedVertices":unused,"orientationRepairs":flips,"components":reports,
        "boundaryEdgesAreDefects":false,"asset":repaired,"independentQualityVerified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn asset(faces:Value)->Value{
        json!({"components":[{"id":"cloth","vertices":[[0,0,0],[1,0,0],[1,1,0],[0,1,0]],
            "triangles":faces,"uv":[[0,0],[1,0],[1,1],[0,1]],"material":0}],"materials":[{"id":"cloth"}]})
    }
    #[test] fn repairs_winding_without_closing_open_surface_or_changing_attributes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let source=asset(json!([[0,1,2],[0,3,2]]));
        let out=diagnose(&source,true,&mut b,&c).unwrap();
        assert_eq!(out["hardDefects"],0);assert_eq!(out["orientationRepairs"],1);
        assert_eq!(out["components"][0]["diagnosis"]["boundaryEdges"],4);
        assert_eq!(out["asset"]["components"][0]["uv"],source["components"][0]["uv"]);
        assert_eq!(out["asset"]["components"][0]["vertices"],source["components"][0]["vertices"]);
        let next=diagnose(&out["asset"],false,&mut b,&c).unwrap();
        assert_eq!(next["orientationRepairs"],0);assert_eq!(next["hardDefects"],0);
        assert_eq!(next["asset"],Value::Null);
    }
    #[test] fn reports_duplicate_degenerate_invalid_triangles_without_discarding_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let input=asset(json!([[0,1,2],[0,1,2],[0,0,2],[0,1,8]]));
        let out=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(out["hardDefects"],3);
        assert_eq!(out["asset"]["components"][0]["triangles"],input["components"][0]["triangles"]);
        assert_eq!(out["independentQualityVerified"],false);
    }
    #[test] fn revocation_and_memory_are_enforced(){
        let cancel=AtomicBool::new(true);let mut b=Budget::new(1<<20,100_000);
        assert!(diagnose(&asset(json!([[0,1,2]])),true,&mut b,&cancel).is_err());
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1,100_000);
        assert!(diagnose(&asset(json!([[0,1,2]])),true,&mut b,&cancel).is_err());
    }
}
