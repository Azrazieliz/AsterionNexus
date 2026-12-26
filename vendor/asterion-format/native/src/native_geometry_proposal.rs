//! E03 diagnosis and conservative orientation repair of *newly decoded* mesh proposals.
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
    pinched: u64,
    normal_supported: u64,
    normal_aligned_groups: u64,
    outward_repairs: u64,
    boundary: u64,
    winding: u64,
    unresolved: u64,
    unused: u64,
    flips: u64,
}
impl Counts {
    fn hard(&self) -> u64 { self.invalid + self.degenerate + self.duplicate + self.non_manifold + self.pinched + self.unresolved }
    fn json(&self)->Value {
        json!({"invalidTriangles":self.invalid,"degenerateTriangles":self.degenerate,
            "duplicateTriangles":self.duplicate,"nonManifoldEdges":self.non_manifold,"nonManifoldVertices":self.pinched,
            "normalSupportedTriangles":self.normal_supported,"normalAlignedGroups":self.normal_aligned_groups,
            "outwardSolidRepairs":self.outward_repairs,"boundaryEdges":self.boundary,"windingConflicts":self.winding,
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
fn unit(v:[f64;3])->Option<[f64;3]>{
    let scale=v.iter().map(|n|n.abs()).fold(0.,f64::max);
    if scale==0.||!scale.is_finite(){return None;}
    let v=v.map(|n|n/scale);let length=v[0].hypot(v[1]).hypot(v[2]);
    Some(v.map(|n|n/length))
}
fn surface_normal(a:[f64;3],z:[f64;3],c:[f64;3])->Option<[f64;3]>{
    // Subtract before scaling where subtraction is finite: the earlier
    // absolute-coordinate normalization could collapse a small valid face
    // translated far from the origin. Fall back only for extreme overflow.
    let mut u=std::array::from_fn::<_,3,_>(|i|z[i]-a[i]);
    let mut v=std::array::from_fn::<_,3,_>(|i|c[i]-a[i]);
    if u.iter().chain(&v).any(|n|!n.is_finite()){
        let scale=a.into_iter().chain(z).chain(c).map(f64::abs).fold(0.,f64::max);
        if scale==0.{return None;}
        u=std::array::from_fn(|i|z[i]/scale-a[i]/scale);
        v=std::array::from_fn(|i|c[i]/scale-a[i]/scale);
    }
    let u=unit(u)?;let v=unit(v)?;
    unit([u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]])
}
fn dot(a:[f64;3],z:[f64;3])->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn component(part:&Value,explicit_solid:bool,b:&mut Budget,c:&AtomicBool)->Result<(Counts,Vec<usize>)>{
    let vertices=part["vertices"].as_array().ok_or("E_TYPE: geometry proposal vertices")?;
    let triangles=part["triangles"].as_array().ok_or("E_TYPE: geometry proposal triangles")?;
    let scratch=(vertices.len() as u64).checked_mul(160)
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
        let mut face_ids=vec![None;triangles.len()];
        let mut incidence=vec![Vec::<usize>::new();vertices.len()];
        let mut boundary_degree=vec![0usize;vertices.len()];
        let normals=part["normals"].as_array().filter(|rows|rows.len()==vertices.len())
            .map(|rows|rows.iter().map(|v|vec3(v).and_then(unit)).collect::<Vec<_>>());
        let mut normal_votes=vec![0f64;triangles.len()];
        for (face,row) in triangles.iter().enumerate(){
            b.charge(96,c)?;
            let Some(ids)=triple(row,vertices.len()) else{counts.invalid+=1; continue};
            let [Some(a),Some(z),Some(p)]=ids.map(|i|points[i]) else{counts.invalid+=1;continue};
            let Some(normal)=surface_normal(a,z,p)else{counts.degenerate+=1;continue;};
            let mut key=ids;key.sort_unstable();
            if !distinct.insert(key){counts.duplicate+=1;continue;}
            valid[face]=true;face_ids[face]=Some(ids);
            if let Some(normals)=&normals{
                let observed=ids.into_iter().filter_map(|i|normals[i]).map(|v|dot(v,normal)).collect::<Vec<_>>();
                // Both the supplied orientation and geometric edges are
                // actual decoded evidence. Weak/tangent or contradictory
                // normal directions cannot establish a full winding.
                if observed.len()==3{
                    let vote=observed.iter().sum::<f64>()/3.;
                    if vote.abs()>0.5&&observed.iter().all(|v|*v*vote>0.){
                        normal_votes[face]=vote;counts.normal_supported+=1;
                    }
                }
            }
            for k in 0..3 {
                let (i,j)=(ids[k],ids[(k+1)%3]);
                used[i]=true;incidence[i].push(face);
                edges.entry((i.min(j),i.max(j))).or_default().push((face,i<j));
            }
        }
        // Every isolated/open boundary is preserved. Edges shared by exactly
        // two triangles determine a parity constraint between their windings.
        let mut adjacency=vec![Vec::<(usize,bool)>::new();triangles.len()];
        let mut blocked=vec![false;triangles.len()];
        for (&(a,z),rows) in &edges{
            b.charge(8+(rows.len() as u64)*2,c)?;
            match rows.as_slice(){
                [_]=>{counts.boundary+=1;boundary_degree[a]+=1;boundary_degree[z]+=1;},
                [(a,x),(z,y)]=>{
                    let flip=x==y;
                    if flip{counts.winding+=1;}
                    adjacency[*a].push((*z,flip));adjacency[*z].push((*a,flip));
                }
                _=>{counts.non_manifold+=1;for (f,_) in rows{blocked[*f]=true;}}
            }
        }
        // A pair of otherwise manifold fans touching at only one vertex
        // is not a disk/half-disk. Count it before candidate selection,
        // rather than choosing an unusable proposal and failing later.
        let mut visited=vec![0usize;triangles.len()];
        for (vertex,faces) in incidence.iter().enumerate(){
            if faces.is_empty(){continue;}
            if !matches!(boundary_degree[vertex],0|2){counts.pinched+=1;continue;}
            let stamp=vertex+1;let mut stack=vec![faces[0]];let mut reached=0usize;
            while let Some(face)=stack.pop(){
                b.charge(8,c)?;
                if visited[face]==stamp{continue;}
                visited[face]=stamp;reached+=1;
                for &(other,_) in &adjacency[face]{
                    if face_ids[other].is_some_and(|ids|ids.contains(&vertex))&&visited[other]!=stamp{stack.push(other);}
                }
            }
            if reached!=faces.len(){counts.pinched+=1;}
        }
        counts.unused=used.iter().filter(|v|!**v).count() as u64;
        let mut parity=vec![None;triangles.len()];
        let mut repairs=Vec::new();
        let valid_count=valid.iter().filter(|v|**v).count();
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
            let mut inverse=flipped>group.len()-flipped;
            // Relative parity alone cannot distinguish the two globally
            // reversed solutions. Use the actual decoded surface normals
            // where coherent; leave ambiguous/open intentional winding to
            // the original majority. No vertices, materials or UVs change.
            let (vote,mass)=group.iter().fold((0.,0.),|(score,mass),&i|{
                let v=normal_votes[i];(score+if parity[i]==Some(true){-v}else{v},mass+v.abs())
            });
            if mass>0.&&vote.abs()>mass*0.6&&mass>=group.len()as f64*0.5{
                inverse=vote<0.;counts.normal_aligned_groups+=1;
            }
            // An explicitly volumetric single closed shell has a stronger
            // material-side meaning than authored normal votes. Multiple
            // disconnected/nested shells can intentionally be inward, so
            // defer those to the existing exact nesting verifier.
            if explicit_solid&&counts.boundary==0&&counts.hard()==0&&group.len()==valid_count{
                b.reserve((group.len()as u64).checked_mul(72).ok_or("E_LIMIT: actual solid orientation workspace")?)?;
                let shell=group.iter().map(|&i|{
                    let mut triangle=face_ids[i].unwrap().map(|j|points[j].unwrap());
                    if parity[i]==Some(true){triangle.swap(1,2);}
                    triangle
                }).collect::<Vec<_>>();
                let sense=crate::native_geometry::shell_orientation(&shell,b,c);
                drop(shell);b.release(group.len()as u64*72);
                match sense?{
                    std::cmp::Ordering::Less=>{if !inverse{counts.outward_repairs+=1;}inverse=true;},
                    std::cmp::Ordering::Greater=>{if inverse{counts.outward_repairs+=1;}inverse=false;},
                    std::cmp::Ordering::Equal=>{},
                }
            }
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
/// perform only parity-preserving winding repairs (no vertex/skin/UV/face-label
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
        let solid=asset["surfaceConstruction"]["components"].as_array().is_some_and(|requirements|
            requirements.iter().any(|row|row["component"]==part["id"]&&row["solidBoundary"]=="alternating-material-nesting"));
        let (diagnosis,changes)=component(part,solid,b,c)?;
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
    #[test] fn preserves_an_open_surface_but_aligns_its_consistent_decoded_normals(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut input=asset(json!([[0,2,1],[0,3,2]]));
        input["components"][0]["normals"]=json!([[0,0,1],[0,0,1],[0,0,1],[0,0,1]]);
        let out=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(out["hardDefects"],0);
        assert_eq!(out["orientationRepairs"],2);
        assert_eq!(out["asset"]["components"][0]["triangles"],json!([[0,1,2],[0,2,3]]));
        assert_eq!(out["asset"]["components"][0]["normals"],input["components"][0]["normals"]);
        assert_eq!(out["components"][0]["diagnosis"]["boundaryEdges"],4);
        let again=diagnose(&out["asset"],false,&mut b,&c).unwrap();
        assert_eq!(again["orientationRepairs"],0);
    }
    #[test] fn identifies_pinched_vertex_before_a_generated_mesh_is_selected(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let input=json!({"components":[{"id":"pinch","vertices":[[0,0,0],[1,0,0],[0,1,0],[-1,0,0],[0,-1,0]],
            "triangles":[[0,1,2],[0,3,4]]}]});
        let out=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(out["components"][0]["diagnosis"]["nonManifoldEdges"],0);
        assert_eq!(out["components"][0]["diagnosis"]["nonManifoldVertices"],1);
        assert_eq!(out["hardDefects"],1);
        assert_eq!(out["asset"],input);
    }
    #[test] fn explicitly_solid_single_shell_repairs_inward_orientation_without_touching_vertices(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let input=json!({"components":[{"id":"tetra","vertices":[[0,0,0],[1,0,0],[0,1,0],[0,0,1]],
            "triangles":[[0,1,2],[0,3,1],[0,2,3],[1,3,2]]}],
            "surfaceConstruction":{"components":[{"component":"tetra","solidBoundary":"alternating-material-nesting"}]}});
        let out=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(out["hardDefects"],0);
        assert_eq!(out["orientationRepairs"],4);
        assert_eq!(out["components"][0]["diagnosis"]["outwardSolidRepairs"],1);
        assert_eq!(out["asset"]["components"][0]["vertices"],input["components"][0]["vertices"]);
        let next=diagnose(&out["asset"],false,&mut b,&c).unwrap();
        assert_eq!(next["orientationRepairs"],0);
    }
    #[test] fn revocation_and_memory_are_enforced(){
        let cancel=AtomicBool::new(true);let mut b=Budget::new(1<<20,100_000);
        assert!(diagnose(&asset(json!([[0,1,2]])),true,&mut b,&cancel).is_err());
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1,100_000);
        assert!(diagnose(&asset(json!([[0,1,2]])),true,&mut b,&cancel).is_err());
    }
}
