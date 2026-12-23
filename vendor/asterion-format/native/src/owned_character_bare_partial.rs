//! Compose independently measured overlapping open charts without averaging
//! or inventing geometry. Exact shared oriented faces have one output and two
//! original witnesses; independently verified extensions are copied exactly.
use super::{canonical_triangle,ExactPatch,MetricPosition};
use super::super::chart_links::ChartLinks;
use crate::{native_geometry::Bvh,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

use crate::owned_poisson::registered_overlay as overlay;

pub(super) fn stitch_overlay(first:&ExactPatch<'_>,second:&ExactPatch<'_>,p:&Value,q:&Value,
    maximum:usize,projection_tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if first.root==second.root||first.media==second.media||first.frame!=second.frame||
        first.region!=second.region||first.region_seed!=second.region_seed{return Ok(None);}
    let result=b.with_live_scope(|b|{
        let Some(mesh)=overlay::refine(&[&first.oriented,&second.oriented],maximum,projection_tolerance,true,64,b,c)?
            else{return Ok(None);};
        let Some(boundary)=shell(&mesh.faces,mesh.points.len(),b,c)?else{return Ok(None);};
        let mut provenance=Vec::new();
        for entries in mesh.provenance{
            let mut independent=Vec::new();
            for (side,face,direct) in entries{
                let chart=[p,q][side];let proof=&chart["actualFaceEvidence"][face];
                let measured=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(measured.checked_add(768).ok_or("E_LIMIT: original measured overlay facet provenance")?)?;
                independent.push(json!({"inputChart":side,"actualPatchFace":face,"sourceFitPair":chart["sourceFitPair"],
                    "sourceFitBareSha256":chart["sourceFitBareSha256"],"actualFaceEvidence":proof,
                    "relation":if direct{"exact-original-triangle"}else{"exact-oriented-partition-of-original"}}));
            }
            provenance.push(independent);
        }
        let state=if mesh.rational.is_null(){"exact-dyadic-planar-common-refinement"}else{"exact-rational-planar-common-refinement"};
        Ok(Some(json!({"state":"exact-partially-overlapping-measured-surface","commonRefinement":state,
            "rationalRefinement":mesh.rational,"geometry":{"vertices":mesh.points,"triangles":mesh.faces,"frame":first.frame,"units":"m","closed":false},
            "originalRegionSeed":first.region_seed,"originalRegionKey":first.region,"actualIndependentFaceSources":provenance,"exactSharedOrientedFaces":mesh.shared,
            "actualUniqueExtensionFaces":mesh.extension,"actualSupportingPlanes":mesh.planes,"actualCommonSupportingPlanes":mesh.common_planes,
            "actualSurfacePairsInspected":mesh.pairs,"boundaryEdges":boundary,
            "actualCombinedProofPairWork":mesh.work,"averagedCount":0,"inventedFaces":0,
            "addsExactlySupportedPlanarIncidence":true,"retainsBothOriginalCharts":true})))
    })?;
    if let Some(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(result)
}

fn exact_point(point:MetricPosition)->[f64;3]{point.map(f64::from_bits)}
pub(super) fn shell(faces:&[[usize;3]],vertices:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    shell_support(faces,vertices,false,b,c)
}
fn shell_support(faces:&[[usize;3]],vertices:usize,allow_closed:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let mut edges=BTreeMap::<[usize;2],Vec<(usize,bool)>>::new();
    let mut links=vec![Vec::<[usize;2]>::new();vertices];
    for (fi,tri) in faces.iter().enumerate(){
        for j in 0..3{
            b.charge(96,c)?;b.reserve(128)?;
            let [a,z,q]=[tri[j],tri[(j+1)%3],tri[(j+2)%3]];
            edges.entry([a.min(z),a.max(z)]).or_default().push((fi,a<z));
            links[a].push([z,q]);
        }
    }
    let mut adjacent=vec![Vec::new();faces.len()];
    let mut boundaries=0usize;
    for uses in edges.values(){
        b.charge(24,c)?;
        match uses.as_slice(){
            [(a,one),(z,two)] if one!=two=>{
                adjacent[*a].push(*z);adjacent[*z].push(*a);
            },
            [_]=>boundaries+=1,
            _=>return Ok(None),
        }
    }
    if boundaries<3&&(!allow_closed||boundaries!=0){return Ok(None);}
    let mut visited=BTreeSet::new();let mut queue=vec![0];
    while let Some(at)=queue.pop(){
        b.charge(24,c)?;
        if visited.insert(at){queue.extend(adjacent[at].iter().copied());}
    }
    if visited.len()!=faces.len(){return Ok(None);}
    // Each vertex link must be a single path (boundary) or cycle
    // (interior). Incidental touching point fans are never joined.
    for link in &links{
        let degree=b.with_live_scope(|b|->Result<Option<usize>>{
            let mut adjacency=BTreeMap::<usize,Vec<usize>>::new();
            for [a,z] in link{
                b.charge(32,c)?;b.reserve(256)?;
                adjacency.entry(*a).or_default().push(*z);adjacency.entry(*z).or_default().push(*a);
            }
            if adjacency.is_empty()||adjacency.values().any(|edges|edges.len()>2){return Ok(None);}
            let ends=adjacency.values().filter(|edges|edges.len()==1).count();
            if ends!=0&&ends!=2{return Ok(None);}
            let mut visited=BTreeSet::new();let mut queue=vec![*adjacency.keys().next().ok_or("E_INTEGRITY: actual linked cap junction")?];
            while let Some(at)=queue.pop(){
                b.charge(24,c)?;
                if visited.insert(at){queue.extend(adjacency[&at].iter().copied());}
            }
            Ok((visited.len()==adjacency.len()).then_some(ends))
        })?;
        if degree.is_none(){return Ok(None);}
    }
    Ok(Some(boundaries))
}
type FaceSource=(usize,usize,bool);

#[derive(Clone,Copy)]
struct MeasuredEdge{face:usize,edge:usize,points:[MetricPosition;2]}

fn original_boundary(proof:&ExactPatch<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<MeasuredEdge>>>{
    let mut edges=BTreeMap::<[MetricPosition;2],(MeasuredEdge,bool)>::new();
    for (face,&tri) in proof.oriented.iter().enumerate(){for edge in 0..3{
        b.charge(32,c)?;
        let a=tri[edge];let z=tri[(edge+1)%3];let key=[a.min(z),a.max(z)];
        if let Some((prior,paired))=edges.get_mut(&key){
            if *paired||prior.points!=[z,a]{return Ok(None);}
            *paired=true;
        }else{b.reserve(192)?;edges.insert(key,(MeasuredEdge{face,edge,points:[a,z]},false));}
    }}
    let mut result=Vec::new();
    for (edge,paired) in edges.into_values(){if !paired{b.reserve(112)?;result.push(edge);}}
    Ok(Some(result))
}

fn boundary_refinement(first:&ExactPatch<'_>,second:&ExactPatch<'_>,grant:usize,spent:&mut usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Vec<[MetricPosition;3]>,Vec<Vec<FaceSource>>,usize)>>{
    if grant==0{return Ok(None);}
    let result=b.with_live_scope(|b|->Result<_>{
        let Some(left)=original_boundary(first,b,c)?else{return Ok(None);};
        let Some(right)=original_boundary(second,b,c)?else{return Ok(None);};
        let mut cuts=BTreeMap::<(usize,usize,usize),BTreeSet<MetricPosition>>::new();
        for a in left{for &z in &right{
            if *spent==grant{return Ok(None);}
            *spent+=1;b.charge(112,c)?;
            let [p,q]=a.points.map(exact_point);let [u,v]=z.points.map(exact_point);
            // Reject disjoint oriented spans before spending exact predicates.
            if (0..3).any(|k|p[k].max(q[k])<u[k].min(v[k])||u[k].max(v[k])<p[k].min(q[k])){continue;}
            let Some(axis)=(0..3).find(|&k|p[k]!=q[k])else{return Ok(None);};
            let opposite=p[axis]<q[axis]&&u[axis]>v[axis]||p[axis]>q[axis]&&u[axis]<v[axis];
            if !opposite||p[axis].max(q[axis]).min(u[axis].max(v[axis]))<=p[axis].min(q[axis]).max(u[axis].min(v[axis])){
                continue;
            }
            let mut collinear=true;
            for k in 0..3{
                let project=|x:[f64;3]|[x[k],x[(k+1)%3]];
                for point in [u,v]{
                    if crate::native_geometry::orientation_2d([project(p),project(q),project(point)],b,c)?!=std::cmp::Ordering::Equal{
                        collinear=false;break;
                    }
                }
                if !collinear{break;}
            }
            if !collinear{continue;}
            for (chart,edge,other,lo,hi) in [(0,a,z,p[axis].min(q[axis]),p[axis].max(q[axis])),
                (1,z,a,u[axis].min(v[axis]),u[axis].max(v[axis]))]{
                for original in other.points{
                    let x=exact_point(original)[axis];
                    if lo<x&&x<hi{b.reserve(192)?;cuts.entry((chart,edge.face,edge.edge)).or_default().insert(original);}
                }
            }
        }}
        if cuts.is_empty(){return Ok(None);}
        let mut triangles=Vec::new();let mut source_map=Vec::new();let mut refined=0usize;
        for (chart,proof) in [first,second].into_iter().enumerate(){for (face,&original) in proof.oriented.iter().enumerate(){
            let mut children=vec![original];
            for edge in 0..3{
                let Some(points)=cuts.remove(&(chart,face,edge))else{continue;};
                let start=original[edge];let end=original[(edge+1)%3];
                let axis=(0..3).find(|&k|exact_point(start)[k]!=exact_point(end)[k]).ok_or("E_EVIDENCE: exact nondegenerate source seam")?;
                let forward=exact_point(start)[axis]<exact_point(end)[axis];
                let mut ordered=points.into_iter().collect::<Vec<_>>();
                let n=u64::try_from(ordered.len())?;
                b.charge(n.checked_mul(u64::from(u64::BITS-n.leading_zeros())+1).ok_or("E_LIMIT: actual boundary ordering")?,c)?;
                ordered.sort_by(|x,y|{
                    let order=exact_point(*x)[axis].total_cmp(&exact_point(*y)[axis]);
                    if forward{order}else{order.reverse()}
                });
                let mut from=start;
                for mid in ordered{
                    b.charge(u64::try_from(children.len())?.checked_mul(48).ok_or("E_LIMIT: actual split-edge incidence search")?,c)?;
                    let (current,side)=children.iter().enumerate().find_map(|(i,tri)|
                        (0..3).find(|&j|tri[j]==from&&tri[(j+1)%3]==end).map(|j|(i,j)))
                        .ok_or("E_EVIDENCE: complete original oriented seam splitter")?;
                    let interior=children[current][(side+2)%3];
                    children[current]=[from,mid,interior];
                    b.reserve(144)?;children.push([mid,end,interior]);from=mid;
                }
            }
            let split=children.len()!=1;
            if split{
                let output=children.iter().map(|tri|tri.map(exact_point)).collect::<Vec<_>>();
                b.reserve(u64::try_from(output.len())?.checked_mul(96).ok_or("E_LIMIT: native seam source partition")?)?;
                if !crate::native_geometry::exact_planar_partition(original.map(exact_point),&output,b,c)?{return Ok(None);}
                refined+=1;
            }
            for child in children{
                b.reserve(224)?;triangles.push(child);source_map.push(vec![(chart,face,split)]);
            }
        }}
        if !cuts.is_empty(){return Err("E_INTEGRITY: unsupported exact seam edit locator".into());}
        Ok(Some((triangles,source_map,refined)))
    })?;
    if let Some((triangles,_,_))=&result{
        b.reserve(u64::try_from(triangles.len())?.checked_mul(224).ok_or("E_LIMIT: retained original-only seam subdivision")?)?;
    }
    Ok(result)
}

pub(super) fn stitch(first:&ExactPatch<'_>,second:&ExactPatch<'_>,p:&Value,q:&Value,
    threshold:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if threshold==0||first.root==second.root||first.media==second.media||first.frame!=second.frame||(first.region!=second.region||first.region_seed!=second.region_seed){
        return Ok(None);
    }
    let Some(extent)=first.oriented.len().checked_add(second.oriented.len()).filter(|n|*n<=65536)else{return Ok(None);};
    let result=b.with_live_scope(|b|->Result<Option<Value>>{
        b.reserve(u64::try_from(extent)?.checked_mul(3072).ok_or("E_LIMIT: exact partial measured chart storage")?)?;
        let mut probes=0usize;
        let mut extensions=0usize;
        let mut exact_shared=0usize;
        let mut refinements=0usize;
        let mut owners=vec![None;second.oriented.len()];
        let mut covers=vec![Vec::<usize>::new();first.oriented.len()];
        let mut complete=0usize;
        let mut parent_tree:Option<Bvh>=None;
        for (z,&tri) in second.oriented.iter().enumerate(){
            b.charge(96,c)?;
            let key=canonical_triangle(tri);
            if first.face_ids.contains_key(&canonical_triangle([tri[0],tri[2],tri[1]])){return Ok(None);}
            if let Some(&j)=first.face_ids.get(&key){
                owners[z]=Some(j);covers[j].push(z);continue;
            }
            let child=tri.map(exact_point);
            if parent_tree.is_none(){
                parent_tree=Some(Bvh::build(first.oriented.len(),8,|i|Ok(first.oriented[i].map(exact_point)),b,c)?);
            }
            let parents=parent_tree.as_ref().ok_or("E_INVARIANT: actual measured parent BVH")?;
            let complete=parents.visit_containing(child,|a,b|{
                if probes==threshold{return Ok(false);}
                probes+=1;
                let parent=first.oriented[a].map(exact_point);
                for point in child{
                    if crate::native_geometry::exact_triangle_weights(point,parent,b,c)?.is_none(){return Ok(true);}
                }
                // Whole membership in more than one oriented parent is
                // ambiguous, not an invitation to choose the first hit.
                Ok(owners[z].replace(a).is_none())
            },b,c)?;
            if !complete{return Ok(None);}
            if let Some(owner)=owners[z]{covers[owner].push(z);}else{extensions+=1;}
        }
        if let Some(tree)=parent_tree{
            let held=tree.resident_bytes();drop(tree);b.release(held);
        }
        let mut oriented=Vec::new();
        // third component records whether the output is a genuine
        // subdivision of this particular retained original source face.
        let mut origins=Vec::<Vec<(usize,usize,bool)>>::new();
        for (a,children) in covers.iter().enumerate(){
            b.charge(48,c)?;
            if children.is_empty(){oriented.push(first.oriented[a]);origins.push(vec![(0,a,false)]);continue;}
            if probes==threshold{return Ok(None);}
            probes+=1;
            let source=first.oriented[a].map(exact_point);
            let coverage=children.iter().map(|&z|second.oriented[z].map(exact_point)).collect::<Vec<_>>();
            if !crate::native_geometry::exact_planar_partition(source,&coverage,b,c)?{return Ok(None);}
            complete+=1;
            let subdivided=children.len()!=1||canonical_triangle(first.oriented[a])!=canonical_triangle(second.oriented[children[0]]);
            if subdivided{refinements+=1;}else{exact_shared+=1;}
            for &z in children{
                oriented.push(second.oriented[z]);origins.push(vec![(0,a,subdivided),(1,z,false)]);
            }
        }
        if extensions==0{return Ok(None);}
        for (z,owner) in owners.into_iter().enumerate(){
            b.charge(32,c)?;
            if owner.is_none(){
                oriented.push(second.oriented[z]);origins.push(vec![(1,z,false)]);
            }
        }
        let mut original_seam_refinements=0;
        if complete==0{
            // The optional seam refinement cannot consume the whole
            // original proof budget. If it cannot finish, the unchanged
            // raw charts may still supply a conventional exact seam.
            let mut spent=0;
            let grant=threshold.saturating_sub(probes)/2;
            if let Some((split,source_map,refinements))=boundary_refinement(first,second,grant,&mut spent,b,c)?{
                oriented=split;origins=source_map;original_seam_refinements=refinements;
            }
            probes=probes.checked_add(spent).ok_or("E_LIMIT: measured seam proof population")?;
        }
        let mut indices=BTreeMap::new();let mut vertices=Vec::new();let mut faces=Vec::new();
        for tri in &oriented{
            let mut face=[0;3];
            for (i,point) in tri.iter().enumerate(){
                b.charge(32,c)?;
                face[i]=*indices.entry(*point).or_insert_with(||{let i=vertices.len();vertices.push(exact_point(*point));i});
            }
            faces.push(face);
        }
        let mut chart_links=ChartLinks::new(2,b,c)?;
        let seam_count=if complete==0{
            let owners=origins.iter().map(|rows|rows.iter().map(|row|row.0).collect()).collect::<Vec<Vec<usize>>>();
            let Some(seams)=chart_links.link_exact_boundaries(&faces,&owners,b,c)?else{return Ok(None);};
            if !chart_links.connected(){return Ok(None);}
            seams
        }else{0};
        let Some(boundary)=shell_support(&faces,vertices.len(),true,b,c)?else{return Ok(None);};
        let metric=faces.iter().map(|f|f.map(|i|vertices[i])).collect::<Vec<_>>();
        if boundary==0&&crate::native_geometry::shell_orientation(&metric,b,c)?!=std::cmp::Ordering::Greater{
            return Ok(None);
        }
        let tree=Bvh::build(metric.len(),8,|i|Ok(metric[i]),b,c)?;
        let remaining=threshold.checked_sub(probes).ok_or("E_LIMIT: exact partial chart proof pair trace")?;
        if remaining==0{return Ok(None);}
        let observed_intersections=match tree.surface_intersections(&faces,remaining,1,b,c){
            Ok(v)=>v,
            Err(error) if error.to_string().starts_with("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound")=>return Ok(None),
            Err(error)=>return Err(error),
        };
        let (tested,hits)=observed_intersections;
        if !hits.is_empty(){return Ok(None);}
        let mut face_provenance=Vec::new();
        for witnesses in origins{
            let mut actual=Vec::new();
            for (which,face,subdivided) in witnesses{
                b.charge(64,c)?;
                let input=[p,q][which];
                let evidence=&input["actualFaceEvidence"][face];
                let part=crate::native_program::value_bytes(evidence,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(part.checked_add(1024).ok_or("E_LIMIT: exact merged chart face source incidence")?)?;
                actual.push(json!({"inputChart":which,"actualPatchFace":face,"sourceFitPair":input["sourceFitPair"],
                    "sourceFitBareSha256":input["sourceFitBareSha256"],"actualFaceEvidence":evidence,
                    "relation":if subdivided{"exact-oriented-partition-of-original"}else{"exact-original-triangle"}}));
            }
            face_provenance.push(json!(actual));
        }
        Ok(Some(json!({"state":"exact-partially-overlapping-measured-surface","geometry":{"vertices":vertices,"triangles":faces,
            "frame":first.frame,"units":"m","closed":boundary==0},"originalRegionSeed":first.region_seed,"originalRegionKey":first.region,"actualIndependentFaceSources":face_provenance,
            "exactSharedOrientedFaces":exact_shared,"independentlyRetessellatedPrimaryFaces":refinements,
            "exactJoinedBoundaryEdges":seam_count,
            "originalBoundaryFacesRetessellated":original_seam_refinements,
            "actualUniqueExtensionFaces":extensions,"boundaryEdges":boundary,
            "actualSurfacePairsInspected":tested,"actualOrientedSupportProbes":probes,
            "allOrientedSupportCandidatesSpatiallyEnumerated":true,
            "closedByComplementaryOriginalsWithoutSynthesis":boundary==0,
            "actualCombinedProofPairWork":probes.checked_add(tested).ok_or("E_LIMIT: actual partial chart total work")?,
            "averagedCount":0,"inventedFaces":0,"retainsBothOriginalCharts":true})))
    })?;
    if let Some(result)=&result{
        b.reserve(crate::native_program::value_bytes(result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    }
    Ok(result)
}

/// The entire competing envelope must bind to one connected exact support
/// graph. Agreeing faces are coalesced; every other face remains measured.
pub(super) fn stitch_multi(charts:&[(&ExactPatch<'_>,&Value)],threshold:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if charts.len()<3||threshold==0{return Ok(None);}
    let first=charts[0].0;
    let mut roots=BTreeSet::new();let mut originals=BTreeSet::new();
    if charts.iter().any(|(p,_)|p.frame!=first.frame||p.region!=first.region||p.region_seed!=first.region_seed||!roots.insert(p.root)||!originals.insert(p.media)){
        return Ok(None);
    }
    let Some(extent)=charts.iter().try_fold(0usize,|sum,(p,_)|sum.checked_add(p.oriented.len())).filter(|&n|n<=65536)
        else{return Ok(None)};
    let result=b.with_live_scope(|b|->Result<Option<Value>>{
        b.reserve(u64::try_from(extent)?.checked_mul(3072).ok_or("E_LIMIT: actual multi-chart measured support")?)?;
        let mut faces_by_key=BTreeMap::<[MetricPosition;3],usize>::new();
        let mut support=Vec::<Vec<(usize,usize)>>::new();
        let mut oriented=Vec::new();
        let mut probes=0usize;
        for (which,(proof,_)) in charts.iter().enumerate(){
            for (face,&tri) in proof.oriented.iter().enumerate(){
                if probes==threshold{return Ok(None);}
                probes+=1;b.charge(112,c)?;
                let exact=canonical_triangle(tri);
                if faces_by_key.contains_key(&canonical_triangle([tri[0],tri[2],tri[1]])){return Ok(None);}
                if let Some(&owner)=faces_by_key.get(&exact){
                    if support[owner].iter().any(|&(side,_)|side==which){return Ok(None);}
                    support[owner].push((which,face));
                }else{
                    faces_by_key.insert(exact,oriented.len());oriented.push(tri);
                    support.push(vec![(which,face)]);
                }
            }
        }
        // Recognize exact nested triangulations without manufacturing a
        // polygon intersection or averaging data. A retained leaf must be
        // present, oriented, in an original chart. Every removed parent must
        // be tiled completely by the actual final leaves, not merely touched
        // by a third source or covered by an intermediate subdivision.
        let metric=oriented.iter().map(|v|v.map(exact_point)).collect::<Vec<_>>();
        let parent_tree=Bvh::build(metric.len(),8,|i|Ok(metric[i]),b,c)?;
        let mut contains=vec![Vec::<usize>::new();metric.len()];
        for (z,&child) in metric.iter().enumerate(){
            let covered=parent_tree.visit_containing(child,|a,b|{
                if a==z{return Ok(true);}
                if probes==threshold{return Ok(false);}
                probes+=1;
                for point in child{
                    if crate::native_geometry::exact_triangle_weights(point,metric[a],b,c)?.is_none(){return Ok(true);}
                }
                b.reserve(24)?;contains[a].push(z);
                Ok(true)
            },b,c)?;
            if !covered{return Ok(None);}
        }
        let held=parent_tree.resident_bytes();drop(parent_tree);b.release(held);
        let mut ancestry=vec![Vec::<(usize,usize,bool)>::new();metric.len()];
        let mut refinements=0usize;
        for (a,children) in contains.iter().enumerate(){
            b.charge(u64::try_from(children.len())?.saturating_add(1),c)?;
            if children.is_empty(){continue;}
            let leaves=children.iter().copied().filter(|&z|contains[z].is_empty()).collect::<Vec<_>>();
            if leaves.is_empty()||probes==threshold{return Ok(None);}
            probes+=1;
            let coverage=leaves.iter().map(|&z|metric[z]).collect::<Vec<_>>();
            if !crate::native_geometry::exact_planar_partition(metric[a],&coverage,b,c)?{return Ok(None);}
            refinements+=1;
            for z in leaves{
                for &(which,face) in &support[a]{b.reserve(32)?;ancestry[z].push((which,face,true));}
            }
        }
        let mut chart_links=ChartLinks::new(charts.len(),b,c)?;
        let mut selected=Vec::new();let mut references=Vec::new();
        let mut extension=0usize;let mut shared=0usize;
        for (slot,mut sources) in ancestry.into_iter().enumerate(){
            if !contains[slot].is_empty(){continue;}
            for &(which,face) in &support[slot]{b.reserve(32)?;sources.push((which,face,false));}
            sources.sort_unstable();
            if sources.windows(2).any(|v|v[0].0==v[1].0){return Ok(None);}
            let (root,_,_)=sources.first().copied().ok_or("E_INVARIANT: retained exact chart face without original")?;
            for &(which,_,_) in &sources[1..]{chart_links.link(root,which,b,c)?;}
            if root!=0{extension+=1;}
            if support[slot].len()>1{shared+=1;}
            selected.push(oriented[slot]);references.push(sources);
        }
        if extension==0{return Ok(None);}
        let mut indices=BTreeMap::new();let mut vertices=Vec::new();let mut faces=Vec::new();
        for tri in selected{
            let mut face=[0;3];
            for (i,key) in tri.into_iter().enumerate(){
                b.charge(32,c)?;
                face[i]=*indices.entry(key).or_insert_with(||{let i=vertices.len();vertices.push(exact_point(key));i});
            }
            faces.push(face);
        }
        let seam_count=if !chart_links.connected(){
            let owners=references.iter().map(|rows|rows.iter().map(|row|row.0).collect()).collect::<Vec<Vec<usize>>>();
            let Some(seams)=chart_links.link_exact_boundaries(&faces,&owners,b,c)?else{return Ok(None);};
            if !chart_links.connected(){return Ok(None);}
            seams
        }else{0};
        let Some(boundary)=shell_support(&faces,vertices.len(),true,b,c)?else{return Ok(None)};
        let remaining=threshold-probes;
        if remaining==0{return Ok(None);}
        let metric=faces.iter().map(|f|f.map(|v|vertices[v])).collect::<Vec<_>>();
        if boundary==0&&crate::native_geometry::shell_orientation(&metric,b,c)?!=std::cmp::Ordering::Greater{
            return Ok(None);
        }
        let tree=Bvh::build(metric.len(),8,|i|Ok(metric[i]),b,c)?;
        let (tested,hits)=match tree.surface_intersections(&faces,remaining,1,b,c){
            Ok(v)=>v,
            Err(e) if e.to_string().starts_with("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound")=>return Ok(None),
            Err(e)=>return Err(e),
        };
        if !hits.is_empty(){return Ok(None);}
        let mut provenance=Vec::new();
        for rows in references{
            let mut actual=Vec::new();
            for (which,face,subdivided) in rows{
                b.charge(64,c)?;
                let input=charts[which].1;
                let evidence=&input["actualFaceEvidence"][face];
                let bytes=crate::native_program::value_bytes(evidence,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes.checked_add(1024).ok_or("E_LIMIT: original multiway measured face proof")?)?;
                actual.push(json!({"inputChart":which,"actualPatchFace":face,"sourceFitPair":input["sourceFitPair"],
                    "sourceFitBareSha256":input["sourceFitBareSha256"],"actualFaceEvidence":evidence,
                    "relation":if subdivided{"exact-oriented-partition-of-original"}else{"exact-original-triangle"}}));
            }
            provenance.push(actual);
        }
        Ok(Some(json!({"state":"exact-partially-overlapping-measured-surface",
            "geometry":{"vertices":vertices,"triangles":faces,"frame":first.frame,"units":"m","closed":boundary==0},
            "originalRegionSeed":first.region_seed,"originalRegionKey":first.region,"actualIndependentFaceSources":provenance,
            "exactSharedOrientedFaces":shared,"independentlyRetessellatedSourceDomains":refinements,"actualUniqueExtensionFaces":extension,
            "exactJoinedBoundaryEdges":seam_count,
            "boundaryEdges":boundary,"actualSurfacePairsInspected":tested,"actualOrientedSupportProbes":probes,
            "allOrientedSupportCandidatesSpatiallyEnumerated":true,
            "closedByComplementaryOriginalsWithoutSynthesis":boundary==0,
            "actualCombinedProofPairWork":probes.checked_add(tested).ok_or("E_LIMIT: multi-chart total geometric proof")?,
            "averagedCount":0,"inventedFaces":0,"retainsAllOriginalCharts":true,"originalChartCount":charts.len()})))
    })?;
    if let Some(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(result)
}

/// Preserve one real surface on reciprocally witnessed overlapping faces.
/// Never weld a merely close vertex: an extension must meet its retained
/// neighbor at the exact common measured seam. Full manifold and crossing
/// checks cover the actual final shape, not the source projections.
pub(super) fn stitch_near(first:&ExactPatch<'_>,second:&ExactPatch<'_>,p:&Value,q:&Value,witness:&Value,
    threshold:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if threshold==0||witness["everyMatchedFaceVerifiedInBothOriginals"]!=true{return Ok(None);}
    let result=b.with_live_scope(|b|->Result<Option<Value>>{
        let length=first.oriented.len().checked_add(second.oriented.len()).filter(|n|*n<=65536)
            .ok_or("E_LIMIT: actual partial measured surfaces")?;
        b.reserve(u64::try_from(length)?.checked_mul(3072).ok_or("E_LIMIT: near partial mesh bookkeeping")?)?;
        let pairs=witness["pairs"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual near measured source face incidence")?;
        let mut representative=BTreeMap::new();let mut consumed=BTreeSet::new();
        let mut substituted=BTreeSet::new();
        for pair in pairs{
            b.charge(64,c)?;
            let a=super::count(&pair["primaryFace"])?;let z=super::count(&pair["alternateFace"])?;
            let k=super::count(&pair["primaryCornerRotation"])?;
            if k>=3||a>=first.oriented.len()||z>=second.oriented.len()||
                representative.insert(a,(z,k)).is_some()||!consumed.insert(z){return Ok(None);}
            for i in 0..3{
                if second.oriented[z][i]!=first.oriented[a][(i+k)%3]{substituted.insert(second.oriented[z][i]);}
            }
        }
        let rebind=&witness["seamRebinding"];
        let mut remap=BTreeMap::new();let mut affected=BTreeSet::new();
        if !rebind.is_null(){
            let rows=rebind["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual bounded measured seam vertices")?;
            for row in rows{
                b.charge(64,c)?;
                let alternate=super::count(&row["alternateVertex"])?;let primary=super::count(&row["primaryVertex"])?;
                let (Some(&a),Some(&z))=(second.positions.get(alternate),first.positions.get(primary))else{return Ok(None)};
                if witness["sourceAlternateVertexToPrimaryVertex"].get(alternate).and_then(Value::as_u64)!=Some(primary as u64)||
                    !substituted.contains(&a)||a==z||row["originalAlternatePointMeters"]!=json!(exact_point(a))||
                    row["actualRetainedPrimaryPointMeters"]!=json!(exact_point(z))||remap.insert(a,z).is_some(){
                    return Ok(None);
                }
            }
            for row in rebind["affectedOriginalFaces"].as_array().ok_or("E_BINDING: reobserved changed donor faces")?{
                b.charge(24,c)?;
                if row["actualOriginalFitComparisons"].as_u64().unwrap_or(0)==0||row["independentHeldoutPairs"].as_u64().unwrap_or(0)==0||
                    !affected.insert(super::count(&row["alternateFace"])?) {return Ok(None);}
            }
        }
        let mut occupied=Vec::new();let mut used_changes=BTreeSet::new();
        for (index,tri) in second.oriented.iter().copied().enumerate(){
            if consumed.contains(&index){continue;}
            b.charge(32,c)?;
            let mut tri=tri;
            let mut altered=false;
            for point in &mut tri{
                if !substituted.contains(point){continue;}
                let Some(&destination)=remap.get(point)else{return Ok(None)};
                used_changes.insert(*point);*point=destination;altered=true;
            }
            if altered!=affected.contains(&index){return Ok(None);}
            if altered{
                let original=second.oriented[index].map(exact_point);let corrected=tri.map(exact_point);
                let mut stable=false;
                for axis in 0..3{
                    let project=|p:[f64;3]|[p[(axis+1)%3],p[(axis+2)%3]];
                    let a=crate::native_geometry::orientation_2d(original.map(project),b,c)?;
                    let z=crate::native_geometry::orientation_2d(corrected.map(project),b,c)?;
                    if a!=std::cmp::Ordering::Equal&&z!=std::cmp::Ordering::Equal{
                        if a!=z{return Ok(None);}
                        stable=true;
                    }
                }
                if !stable{return Ok(None);}
            }
            occupied.push((index,tri,altered));
        }
        if occupied.is_empty()||used_changes.len()!=remap.len(){return Ok(None);}
        let mut indices=BTreeMap::new();let mut vertices=Vec::new();let mut faces=Vec::new();
        for tri in first.oriented.iter().chain(occupied.iter().map(|(_,p,_)|p)){
            let mut face=[0;3];
            for (i,key) in tri.iter().enumerate(){
                b.charge(32,c)?;
                face[i]=*indices.entry(*key).or_insert_with(||{let i=vertices.len();vertices.push(exact_point(*key));i});
            }
            faces.push(face);
        }
        let Some(boundary)=shell(&faces,vertices.len(),b,c)?else{return Ok(None)};
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|vertices[v])),b,c)?;
        let (tested,hits)=match tree.surface_intersections(&faces,threshold,1,b,c){
            Ok(v)=>v,
            Err(e) if e.to_string().starts_with("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound")=>return Ok(None),
            Err(e)=>return Err(e),
        };
        if !hits.is_empty(){return Ok(None);}
        let mut map=Vec::new();
        let origin=|side:usize,face:usize,relation:&str,rotation:Option<usize>,b:&mut Budget|->Result<Value>{
            b.charge(64,c)?;
            let input=[p,q][side];let evidence=&input["actualFaceEvidence"][face];
            let size=crate::native_program::value_bytes(evidence,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(size.checked_add(1024).ok_or("E_LIMIT: original reciprocal near support")?)?;
            Ok(json!({"inputChart":side,"actualPatchFace":face,"sourceFitPair":input["sourceFitPair"],"sourceFitBareSha256":input["sourceFitBareSha256"],
                "actualFaceEvidence":evidence,"relation":relation,"actualPrimaryCornerRotation":rotation}))
        };
        for a in 0..first.oriented.len(){
            let mut rows=vec![origin(0,a,"exact-original-triangle",None,b)?];
            if let Some(&(z,k))=representative.get(&a){
                rows.push(origin(1,z,"reciprocal-registered-original-triangle",Some(k),b)?);
            }
            map.push(rows);
        }
        for (face,_,altered) in &occupied{
            let relation=if *altered{"reciprocal-registered-seam-rebound-triangle"}else{"exact-original-triangle"};
            map.push(vec![origin(1,*face,relation,None,b)?]);
        }
        b.reserve(crate::native_program::value_bytes(witness,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        Ok(Some(json!({"state":"exact-partially-overlapping-measured-surface",
            "geometry":{"vertices":vertices,"triangles":faces,"frame":first.frame,"units":"m","closed":false},
            "originalRegionSeed":first.region_seed,"originalRegionKey":first.region,"actualIndependentFaceSources":map,
            "independentlyNearSupportedReplacementFaces":representative.len(),"actualUniqueExtensionFaces":occupied.len(),
            "registeredReobservedDonorFaces":affected.len(),
            "reciprocalPartialMatch":witness,"boundaryEdges":boundary,"actualSurfacePairsInspected":tested,
            "actualCombinedProofPairWork":tested,"averagedCount":0,"inventedFaces":0,"retainsBothOriginalCharts":true})))
    })?;
    if let Some(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(result)
}

/// A planar material region with the same exact oriented boundary has
/// the same enclosed support even when its interior diagonals cross
/// differently. Keep one actual triangulation; never match index numbers
/// or invent intersection vertices to make equivalent originals agree.
pub(super) fn same_planar_domain(first:&ExactPatch<'_>,second:&ExactPatch<'_>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if maximum<2||first.frame!=second.frame||(first.region!=second.region||first.region_seed!=second.region_seed)||first.root==second.root||first.media==second.media||
        first.face_ids==second.face_ids{return Ok(None);}
    let outcome=b.with_live_scope(|b|->Result<Option<Value>>{
        use std::cmp::Ordering;
        let reference=first.oriented[0].map(exact_point);
        let mut axis=None;let mut sign=Ordering::Equal;
        for k in 0..3{
            let project=|p:[f64;3]|[p[(k+1)%3],p[(k+2)%3]];
            let observed=crate::native_geometry::orientation_2d(reference.map(project),b,c)?;
            if observed!=Ordering::Equal{axis=Some(k);sign=observed;break;}
        }
        let Some(axis)=axis else{return Ok(None)};
        let project=|p:[f64;3]|[p[(axis+1)%3],p[(axis+2)%3]];
        let mut spent=0usize;
        let mut boundaries=Vec::new();
        for source in [first,second]{
            let n=source.oriented.len();
            b.reserve(u64::try_from(n)?.checked_mul(1536).ok_or("E_LIMIT: actual coplanar coverage incidence")?)?;
            let mut indices=BTreeMap::new();let mut current=Vec::new();let mut faces=Vec::new();
            let mut edge_counts=BTreeMap::<[MetricPosition;2],(usize,bool)>::new();
            for tri in &source.oriented{
                b.charge(96,c)?;
                if crate::native_geometry::orientation_2d(tri.map(exact_point).map(project),b,c)?!=sign{return Ok(None);}
                let mut f=[0;3];
                for (i,key) in tri.iter().enumerate(){
                    if let Some(&known)=indices.get(key){f[i]=known;}else{
                        let point=exact_point(*key);
                        if crate::native_geometry::orientation_3d([reference[0],reference[1],reference[2],point],b,c)?!=Ordering::Equal{
                            return Ok(None);
                        }
                        f[i]=current.len();indices.insert(*key,f[i]);current.push(point);
                    }
                    let end=tri[(i+1)%3];let direction=*key<end;
                    let edge=[(*key).min(end),(*key).max(end)];
                    if let Some((count,first))=edge_counts.get_mut(&edge){
                        if *count!=1||*first==direction{return Ok(None);}
                        *count=2;
                    }else{edge_counts.insert(edge,(1,direction));}
                }
                faces.push(f);
            }
            let Some(_)=shell(&faces,current.len(),b,c)?else{return Ok(None)};
            let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|p|current[p])),b,c)?;
            let allowance=maximum.checked_sub(spent).filter(|v|*v>0).ok_or("E_LIMIT: complete independent planar face-pair budget")?;
            let (tested,hits)=match tree.surface_intersections(&faces,allowance,1,b,c){
                Ok(v)=>v,
                Err(e) if e.to_string().starts_with("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound")=>return Ok(None),
                Err(e)=>return Err(e),
            };
            if !hits.is_empty(){return Ok(None);}
            spent=spent.checked_add(tested).ok_or("E_LIMIT: actual complete planar support enumeration")?;
            let boundary=edge_counts.into_iter().filter_map(|([a,z],(count,direction))|
                (count==1).then_some(if direction{[a,z]}else{[z,a]})).collect::<BTreeSet<_>>();
            boundaries.push(boundary);
        }
        if boundaries[0].is_empty()||boundaries[0]!=boundaries[1]{return Ok(None);}
        Ok(Some(json!({"state":"same-exact-oriented-planar-domain-different-triangulation",
            "exactOrientedBoundaryEdges":boundaries[0].len(),"independentOriginalSurfacePairTests":spent,
            "projectedPlaneAxis":axis,"retainedOriginalChart":0,"bothOriginalMeasuredSurfacesRetained":true,
            "newIntersectionsOrAveragedVertices":false})))
    })?;
    if let Some(value)=&outcome{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(outcome)
}
