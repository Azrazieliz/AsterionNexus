//! E03 diagnosis and conservative orientation repair of *newly decoded* mesh proposals.
//! Boundary edges are not defects: fabric, hair cards and other open surfaces
//! are valid. No measured or previously retained surface is modified here.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::{collections::{BTreeMap, BTreeSet, VecDeque}, sync::atomic::AtomicBool};
#[path="native_geometry_rig_proposal.rs"]mod rig_proposal;
#[path="native_geometry_seam_proposal.rs"]mod seam_proposal;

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

/// A decoded triangle can be an exact redundant token-level repetition.
/// Remove only the same *oriented* physical triangle with identical
/// declared face role and material, and only when every companion face
/// lane is known. Opposite winding, distinct labels, authored face-indexed
/// structures and invalid geometry are not equivalent repetitions.
fn redundant_faces(asset:&Value,part:&Value,diagnosis:&Counts,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    if diagnosis.duplicate==0||diagnosis.hard()!=diagnosis.duplicate||!asset["solidReconstruction"].is_null(){return Ok(vec![]);}
    if part.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
        "id"|"vertices"|"triangles"|"normals"|"uv"|"uvs"|"material"|"weights"|"joint_indices"|"faceMaterials"))){
        return Ok(vec![]);
    }
    let Some(requirements)=asset["surfaceConstruction"]["components"].as_array()else{return Ok(vec![])};
    let mut matching=requirements.iter().filter(|row|row["component"]==part["id"]);
    let Some(requirement)=matching.next()else{return Ok(vec![])};
    if matching.next().is_some()||requirement.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
        "component"|"faceLabels"|"protectedVertices"|"featureEdges"|"targetEdgeLength"|"connectedComponents"|"boundaryLoops"|"genusSum"|"uvMode"|"solidBoundary"))){
        return Ok(vec![]);
    }
    let faces=part["triangles"].as_array().ok_or("E_TYPE: actual redundant proposal faces")?;
    let labels=requirement["faceLabels"].as_array().filter(|rows|rows.len()==faces.len());
    let Some(labels)=labels else{return Ok(vec![])};
    let materials=part.get("faceMaterials").filter(|row|!row.is_null()).and_then(Value::as_array);
    if part.get("faceMaterials").is_some_and(|row|!row.is_null())&&materials.is_none_or(|rows|rows.len()!=faces.len()){return Ok(vec![]);}
    let n=part["vertices"].as_array().ok_or("E_TYPE: proposal positions")?.len();
    b.reserve((faces.len()as u64).checked_mul(112).ok_or("E_LIMIT: actual duplicate face map")?)?;
    let result=(||->Result<Vec<usize>>{
        let mut canonical=BTreeMap::<[usize;3],(usize,[usize;3])>::new();
        let mut remove=Vec::new();
        for(i,row)in faces.iter().enumerate(){
            b.charge(96,c)?;
            let Some(ids)=triple(row,n)else{return Ok(vec![])};
            let mut sorted=ids;sorted.sort_unstable();
            let start=ids.iter().position(|v|*v==sorted[0]).ok_or("E_INTERNAL: actual face cycle")?;
            let oriented=[ids[start],ids[(start+1)%3],ids[(start+2)%3]];
            if let Some((old,cycle))=canonical.get(&sorted){
                if *cycle!=oriented||labels[*old]!=labels[i]||materials.is_some_and(|r|r[*old]!=r[i]){return Ok(vec![]);}
                remove.push(i);
            }else{canonical.insert(sorted,(i,oriented));}
        }
        if remove.len()as u64!=diagnosis.duplicate{return Ok(vec![]);}
        Ok(remove)
    })();
    b.release((faces.len()as u64)*112);
    result
}
fn remove_rows(rows:&mut Value,removed:&BTreeSet<usize>)->Result<()>{
    let rows=rows.as_array_mut().ok_or("E_TYPE: actual face companion lane")?;
    let mut ordinal=0usize;
    rows.retain(|_|{let keep=!removed.contains(&ordinal);ordinal+=1;keep});
    Ok(())
}

/// Compact an exclusively unreferenced decoded vertex lane. This cannot
/// change any actual triangle coordinates or interpolation: the retained
/// per-vertex attributes and all known requirement indices move together.
fn compact_orphans(part:&mut Value,requirements:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    if part.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
        "id"|"vertices"|"triangles"|"normals"|"uv"|"uvs"|"material"|"weights"|"joint_indices"|"faceMaterials"))){
        return Ok(vec![]);
    }
    if requirements.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
        "component"|"faceLabels"|"protectedVertices"|"featureEdges"|"targetEdgeLength"|"connectedComponents"|"boundaryLoops"|"genusSum"|"uvMode"|"solidBoundary"))){
        return Ok(vec![]);
    }
    let n=part["vertices"].as_array().ok_or("E_TYPE: actual orphan positions")?.len();
    b.reserve((n as u64).checked_mul(80).ok_or("E_LIMIT: decoded vertex correspondence")?)?;
    let result=(||->Result<Vec<usize>>{
        let mut used=vec![false;n];
        for row in part["triangles"].as_array().ok_or("E_TYPE: actual orphan triangles")?{
            b.charge(12,c)?;
            let Some(ids)=triple(row,n)else{return Ok(vec![])};
            for i in ids{used[i]=true;}
        }
        let removed:BTreeSet<_>=used.iter().enumerate().filter_map(|(i,v)|(!v).then_some(i)).collect();
        if removed.is_empty()||n-removed.len()<3{return Ok(vec![]);}
        let mut next=0usize;
        let mapping=used.iter().map(|&valid|if valid{let i=next;next+=1;Some(i)}else{None}).collect::<Vec<_>>();
        let index=|v:&Value|v.as_u64().and_then(|i|usize::try_from(i).ok()).and_then(|i|mapping.get(i)).copied().flatten();
        let Some(protected)=requirements["protectedVertices"].as_array()else{return Ok(vec![])};
        if protected.iter().any(|v|index(v).is_none()){return Ok(vec![]);}
        let Some(features)=requirements["featureEdges"].as_array()else{return Ok(vec![])};
        if features.iter().any(|r|r["vertices"].as_array().is_none_or(|ids|ids.len()!=2||ids.iter().any(|v|index(v).is_none()))){return Ok(vec![]);}
        for key in ["vertices","normals","uv","uvs","weights","joint_indices"]{
            if let Some(value)=part.get(key).filter(|v|!v.is_null()){
                if value.as_array().is_none_or(|rows|rows.len()!=n&&!(matches!(key,"weights"|"joint_indices")&&rows.is_empty())){return Ok(vec![]);}
            }
        }
        for key in ["vertices","normals","uv","uvs","weights","joint_indices"]{
            b.charge(n as u64,c)?;
            if let Some(value)=part.get_mut(key).filter(|v|v.as_array().is_some_and(|r|!r.is_empty())){remove_rows(value,&removed)?;}
        }
        for face in part["triangles"].as_array_mut().unwrap(){
            b.charge(12,c)?;
            for v in face.as_array_mut().unwrap(){*v=json!(index(v).ok_or("E_INTERNAL: retained vertex remap")?);}
        }
        for v in requirements["protectedVertices"].as_array_mut().unwrap(){*v=json!(index(v).unwrap());}
        for feature in requirements["featureEdges"].as_array_mut().unwrap(){
            for v in feature["vertices"].as_array_mut().unwrap(){*v=json!(index(v).unwrap());}
        }
        Ok(removed.into_iter().collect())
    })();
    b.release((n as u64)*80);
    result
}

/// Assess candidates without changing them. For the selected new proposal,
/// perform parity-preserving winding, exact redundant-face/unused vertex
/// compaction, and mathematically determined generated rig-field closure. No
/// new geometry, physical joint/skin support, or shape is invented.
pub(super) fn diagnose(asset:&Value,repair:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let components=asset["components"].as_array().ok_or("E_TYPE: geometry proposal components")?;
    let original_bytes=crate::native_program::value_bytes(asset,b.max_bytes,0)?;
    let retained=if repair{original_bytes}else{0};
    b.reserve(retained.checked_add((components.len() as u64).checked_mul(2048).ok_or("E_LIMIT: geometry diagnosis report")?)
        .ok_or("E_LIMIT: geometry diagnosis report")?)?;
    let mut repaired=if repair{asset.clone()}else{Value::Null};
    let mut reports=Vec::new();let mut hard=0u64;let mut unused=0u64;let mut flips=0u64;let mut redundant=0u64;let mut orphan_count=0u64;
    for (index,part) in components.iter().enumerate(){
        b.charge(8,c)?;
        let solid=asset["surfaceConstruction"]["components"].as_array().is_some_and(|requirements|
            requirements.iter().any(|row|row["component"]==part["id"]&&row["solidBoundary"]=="alternating-material-nesting"));
        let (diagnosis,original_changes)=component(part,solid,b,c)?;
        let mut seam=None;
        if diagnosis.hard()==0&&diagnosis.unused==0&&asset["solidReconstruction"].is_null(){
            if let Some(rows)=asset["surfaceConstruction"]["components"].as_array(){let mut matching=rows.iter().filter(|row|row["component"]==part["id"]);
                if let Some(requirements)=matching.next(){if matching.next().is_none(){seam=seam_proposal::plan(part,requirements,solid,b,c)?;}}
            }
        }
        let duplicates=redundant_faces(asset,part,&diagnosis,b,c)?;
        redundant=redundant.checked_add(duplicates.len()as u64).ok_or("E_LIMIT: redundant geometry faces")?;
        hard=hard.checked_add(diagnosis.hard()-duplicates.len()as u64).ok_or("E_LIMIT: geometry defects")?;
        unused=unused.checked_add(diagnosis.unused).ok_or("E_LIMIT: geometry vertices")?;
        let mut seam_evidence=Value::Null;
        let (effective_flips,changes)=if let Some(weld)=seam{
            let (after,changes)=component(&weld.part,solid,b,c)?;
            seam_evidence=weld.evidence;let evidence_bytes=crate::native_program::value_bytes(&seam_evidence,b.max_bytes,0)?;
            if repair{
                repaired["components"][index]=weld.part;
                let requirements=repaired["surfaceConstruction"]["components"].as_array_mut().ok_or("E_INTERNAL: actual seam owner")?;
                *requirements.iter_mut().find(|row|row["component"]==part["id"]).ok_or("E_INTERNAL: actual seam requirement")?=weld.requirements;
            }
            // Output remains separately accounted below. A dry candidate
            // never retains its duplicate JSON mesh after the topology proof.
            b.release(weld.memory);b.reserve(evidence_bytes)?;(after.flips,changes)
        }else{(diagnosis.flips,original_changes)};
        flips=flips.checked_add(effective_flips).ok_or("E_LIMIT: geometry winding")?;
        let mut orphans=Vec::new();
        if repair{
            let triangles=repaired["components"][index]["triangles"].as_array_mut().ok_or("E_INTERNAL: diagnosed triangles")?;
            for face in changes{
                b.charge(4,c)?;
                triangles[face].as_array_mut().ok_or("E_INTERNAL: diagnosed face")?.swap(1,2);
            }
            if !duplicates.is_empty(){
                let removed=duplicates.iter().copied().collect::<BTreeSet<_>>();
                let comp=&mut repaired["components"][index];
                remove_rows(&mut comp["triangles"],&removed)?;
                if let Some(materials)=comp.get_mut("faceMaterials").filter(|v|!v.is_null()){remove_rows(materials,&removed)?;}
                let requirements=repaired["surfaceConstruction"]["components"].as_array_mut().ok_or("E_INTERNAL: actual redundant face requirement")?;
                let row=requirements.iter_mut().find(|row|row["component"]==part["id"]).ok_or("E_INTERNAL: actual redundant owner")?;
                remove_rows(&mut row["faceLabels"],&removed)?;
            }
            if diagnosis.unused>0&&diagnosis.hard()==duplicates.len()as u64&&asset["solidReconstruction"].is_null(){
                let Some(root)=repaired.as_object_mut()else{return Err("E_TYPE: actual proposal record".into())};
                // Separate temporary ownership avoids holding two mutable
                // JSON map borrows at once; no output is returned on error.
                let mut requirements=root.remove("surfaceConstruction");
                if let Some(fields)=requirements.as_mut().and_then(|r|r["components"].as_array_mut()){
                    let mut matching=fields.iter_mut().filter(|row|row["component"]==part["id"]);
                    if let Some(row)=matching.next(){if matching.next().is_none(){
                        orphans=compact_orphans(&mut root.get_mut("components").unwrap()[index],row,b,c)?;
                    }}
                }
                if let Some(value)=requirements{root.insert("surfaceConstruction".into(),value);}
                orphan_count=orphan_count.checked_add(orphans.len()as u64).ok_or("E_LIMIT: compacted proposal vertices")?;
            }
        }
        reports.push(json!({"component":part["id"],"diagnosis":diagnosis.json(),"exactRedundantFaceOrdinals":duplicates,"unreferencedVertexOrdinalsRemoved":orphans,"exactSeamAliases":seam_evidence}));
    }
    if components.is_empty(){hard+=1;}
    // Derived bind/skin fields are corrected only after exact orphan/face
    // compaction, so every retained row still names its actual vertex.
    let rig=if repair{rig_proposal::repair(&mut repaired,b,c)?}else{rig_proposal::diagnose(asset,b,c)?};
    hard=hard.checked_add(rig["hardDefects"].as_u64().unwrap_or(0)).ok_or("E_LIMIT: actual proposal rig defects")?;
    // Existing signed controller retains the component before/after review.
    if !rig.is_null(){if let Some(first)=reports.first_mut(){first["rigClosure"]=rig.clone();}}
    if repair{let actual_bytes=crate::native_program::value_bytes(&repaired,b.max_bytes,0)?;if actual_bytes>original_bytes{b.reserve(actual_bytes-original_bytes)?;}}
    Ok(json!({"schema":"asterion.e03-proposal-diagnosis/1","hardDefects":hard,"rigClosure":rig,
        "unusedVertices":unused,"orientationRepairs":flips,"components":reports,
        "unreferencedVerticesRemoved":orphan_count,"exactRedundantFacesCorrectable":redundant,"exactRedundantFacesRemoved":if repair{redundant}else{0},"boundaryEdgesAreDefects":false,"asset":repaired,"independentQualityVerified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn asset(faces:Value)->Value{
        json!({"components":[{"id":"cloth","vertices":[[0,0,0],[1,0,0],[1,1,0],[0,1,0]],
            "triangles":faces,"uv":[[0,0],[1,0],[1,1],[0,1]],"material":0}],"materials":[{"id":"cloth"}]})
    }
    #[test] fn exact_generated_chart_aliases_restore_declared_surface_without_changing_corners()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=json!({"components":[{"id":"panel","vertices":[[0,0,0],[1,0,0],[1,1,0],[0,0,0],[1,1,0],[0,1,0]],
            "triangles":[[0,1,2],[3,4,5]],"normals":vec![[0,0,1];6],"uv":[[0,0],[1,0],[1,1],[0,0],[1,1],[0,1]],
            "weights":vec![[0.6,0.4];6],"joint_indices":vec![[0,1];6],"material":0,"faceMaterials":[0,1]}],
            "materials":[{"id":"panel"},{"id":"trim"}],"surfaceConstruction":{"components":[{"component":"panel","connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "faceLabels":["panel","trim"],"protectedVertices":[],"featureEdges":[],"targetEdgeLength":1.,"uvMode":"preserve"}]}});
        let trial=diagnose(&source,false,&mut b,&c)?;assert_eq!(trial["components"][0]["exactSeamAliases"]["pairedBoundaryEdges"],1);
        let result=diagnose(&source,true,&mut b,&c)?;let target=&result["asset"]["components"][0];
        assert_eq!(target["vertices"].as_array().unwrap().len(),4);assert_eq!(target["triangles"],json!([[0,1,2],[0,2,3]]));
        assert_eq!(target["faceMaterials"],source["components"][0]["faceMaterials"]);
        assert_eq!(result["asset"]["surfaceConstruction"],source["surfaceConstruction"]);
        assert_eq!(result["components"][0]["exactSeamAliases"]["allSourceCornerAttributesUnchanged"],true);
        assert_eq!(diagnose(&result["asset"],false,&mut b,&c)?["hardDefects"],0);
        let mut distinct=source.clone();distinct["components"][0]["uv"][3]=json!([0.25,0.25]);
        assert!(diagnose(&distinct,true,&mut b,&c)?["components"][0]["exactSeamAliases"].is_null());
        let mut protected=source.clone();protected["surfaceConstruction"]["components"][0]["protectedVertices"]=json!([0]);
        assert!(diagnose(&protected,true,&mut b,&c)?["components"][0]["exactSeamAliases"].is_null());
        let mut authored=source.clone();authored["surfaceConstruction"]["components"][0]["connectedComponents"]=json!(2);authored["surfaceConstruction"]["components"][0]["boundaryLoops"]=json!(2);
        assert!(diagnose(&authored,true,&mut b,&c)?["components"][0]["exactSeamAliases"].is_null());Ok(())
    }
    #[test] fn corrected_chart_aliases_pass_independent_native_open_topology()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=json!({"components":[{"id":"panel","vertices":[[0,0,0],[1,0,0],[1,1,0],[0,0,0],[1,1,0],[0,1,0]],
            "triangles":[[0,1,2],[3,4,5]],"normals":vec![[0,0,1];6],"uv":[[0,0],[1,0],[1,1],[0,0],[1,1],[0,1]],"material":0}],
            "materials":[{"id":"panel"}],"surfaceConstruction":{"components":[{"component":"panel","connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "faceLabels":["panel","panel"],"protectedVertices":[],"featureEdges":[],"targetEdgeLength":1.,"uvMode":"preserve"}]}});
        let result=diagnose(&source,true,&mut b,&c)?;let target=&result["asset"]["components"][0];
        let points=target["vertices"].as_array().unwrap().iter().map(|v|vec3(v).unwrap()).collect::<Vec<_>>();
        let triangles=target["triangles"].as_array().unwrap().iter().map(|v|triple(v,points.len()).unwrap()).collect::<Vec<_>>();
        assert_eq!(crate::owned_surface::inspect_measured_open_topology(&points,&triangles,&mut b,&c)?,[1,1,0]);
        let tree=crate::native_geometry::Bvh::build(triangles.len(),8,|i|Ok(triangles[i].map(|v|points[v])),&mut b,&c)?;
        let (_,findings)=tree.surface_intersections(&triangles,64,1,&mut b,&c)?;assert!(findings.is_empty());Ok(())
    }
    #[test] fn actual_decoded_proposal_corrects_bind_world_rig_before_surface_preparation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let mut input=asset(json!([[0,1,2],[0,2,3]]));
        input["componentCoordinates"]=json!("bind-world");input["skinConvention"]=json!("world-joint-times-inverse-bind");input["matrixConvention"]=json!("row-major");
        input["joints"]=json!([{"id":"root","parent":null,"translation":[2.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}]);
        input["inverse_bind_matrices"]=json!([[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]);
        input["components"][0]["joint_indices"]=json!([[0],[0],[0],[0]]);input["components"][0]["weights"]=json!([[0.7],[1.],[1.],[1.]]);
        let before=diagnose(&input,false,&mut b,&c)?;assert_eq!(before["hardDefects"],0);assert_eq!(before["rigClosure"]["inverseBindRowsCorrectable"],1);
        let out=diagnose(&input,true,&mut b,&c)?;assert_eq!(out["asset"]["inverse_bind_matrices"][0][0][3],json!(-2.));assert_eq!(out["asset"]["components"][0]["weights"][0],json!([1.]));
        assert_eq!(out["asset"]["components"][0]["vertices"],input["components"][0]["vertices"]);
        let after=diagnose(&out["asset"],false,&mut b,&c)?;assert_eq!(after["hardDefects"],0);assert_eq!(after["rigClosure"]["inverseBindRowsCorrectable"],0);Ok(())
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
    #[test] fn exact_repeated_learned_face_is_removed_with_its_material_and_role_not_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut input=asset(json!([[0,1,2],[0,2,3],[2,0,1]]));
        input["components"][0]["faceMaterials"]=json!([0,1,0]);
        input["surfaceConstruction"]=json!({"components":[{"component":"cloth","faceLabels":["front","trim","front"],"connectedComponents":1,"boundaryLoops":1,"genusSum":0}]});
        let before=diagnose(&input,false,&mut b,&c).unwrap();
        assert_eq!(before["hardDefects"],0);assert_eq!(before["exactRedundantFacesCorrectable"],1);assert_eq!(before["exactRedundantFacesRemoved"],0);
        let fixed=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(fixed["asset"]["components"][0]["triangles"],json!([[0,1,2],[0,2,3]]));
        assert_eq!(fixed["asset"]["components"][0]["faceMaterials"],json!([0,1]));
        assert_eq!(fixed["asset"]["surfaceConstruction"]["components"][0]["faceLabels"],json!(["front","trim"]));
        assert_eq!(fixed["asset"]["components"][0]["vertices"],input["components"][0]["vertices"]);
        assert_eq!(fixed["asset"]["components"][0]["uv"],input["components"][0]["uv"]);
        let next=diagnose(&fixed["asset"],false,&mut b,&c).unwrap();
        assert_eq!(next["hardDefects"],0);assert_eq!(next["exactRedundantFacesCorrectable"],0);
        input["surfaceConstruction"]["components"][0]["faceLabels"][2]=json!("independent");
        let conflict=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(conflict["hardDefects"],1);assert_eq!(conflict["asset"],input);
    }
    #[test] fn compacts_orphan_vertices_and_preserves_every_actual_triangle_and_constraint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut input=asset(json!([[0,2,3],[0,3,4]]));
        input["components"][0]["vertices"]=json!([[0,0,0],[90,90,90],[1,0,0],[1,1,0],[0,1,0]]);
        input["components"][0]["uv"]=json!([[0,0],[0.2,0.2],[1,0],[1,1],[0,1]]);
        input["components"][0]["weights"]=json!([[1.],[1.],[1.],[1.],[1.]]);
        input["components"][0]["joint_indices"]=json!([[0],[1],[2],[3],[4]]);
        input["surfaceConstruction"]=json!({"components":[{"component":"cloth","faceLabels":["front","trim"],"protectedVertices":[4],"featureEdges":[{"vertices":[2,3],"kind":"hard-edge"}],"connectedComponents":1,"boundaryLoops":1,"genusSum":0}]});
        let got=diagnose(&input,true,&mut b,&c).unwrap();
        assert_eq!(got["unreferencedVerticesRemoved"],1);
        assert_eq!(got["asset"]["components"][0]["vertices"],json!([[0,0,0],[1,0,0],[1,1,0],[0,1,0]]));
        assert_eq!(got["asset"]["components"][0]["triangles"],json!([[0,1,2],[0,2,3]]));
        assert_eq!(got["asset"]["components"][0]["joint_indices"],json!([[0],[2],[3],[4]]));
        assert_eq!(got["asset"]["surfaceConstruction"]["components"][0]["protectedVertices"],json!([3]));
        assert_eq!(got["asset"]["surfaceConstruction"]["components"][0]["featureEdges"][0]["vertices"],json!([1,2]));
        let next=diagnose(&got["asset"],false,&mut b,&c).unwrap();assert_eq!(next["unusedVertices"],0);
        input["surfaceConstruction"]["components"][0]["protectedVertices"][0]=json!(1);
        let protected=diagnose(&input,true,&mut b,&c).unwrap();assert_eq!(protected["asset"],input);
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
