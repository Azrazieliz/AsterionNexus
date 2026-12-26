//! Actual conforming split/collapse/flip operations on the editable surface.
//! Protected edges and articulation loops are retained as explicit chains.
//! Collapses satisfy the link condition and a conservative cumulative source
//! displacement bound; flips are restricted to exactly coplanar convex quads.
use super::*;

fn locked(mesh:&Mesh,vertex:usize)->bool{mesh.fixed.contains(&vertex)||mesh.features.keys().any(|e|e.contains(&vertex))}
fn merge_sources(a:&[(usize,f64)],z:&[(usize,f64)],p:&Policy)->Result<Vec<(usize,f64)>>{
    let mut result=BTreeMap::new();for &(i,w)in a.iter().chain(z){*result.entry(i).or_insert(0.)+=w*0.5;}
    if result.len()>p.origins{return Err("E_LIMIT: actual interpolation source stencil".into());}Ok(result.into_iter().collect())
}
fn merge_weights(a:&BTreeMap<usize,f64>,z:&BTreeMap<usize,f64>,p:&Policy)->Result<BTreeMap<usize,f64>>{
    if a.is_empty()!=z.is_empty(){return Err("E_TYPE: interpolated surface has inconsistent skin authority".into());}
    let mut result=BTreeMap::new();for(&i,&w)in a.iter().chain(z){*result.entry(i).or_insert(0.)+=w*0.5;}
    if result.len()>p.influences{return Err("E_LIMIT: actual retained skin influences after interpolation".into());}
    let sum=result.values().sum::<f64>();if !result.is_empty(){if !sum.is_finite()||sum<=0.{return Err("E_TYPE: actual interpolated skin partition".into());}for w in result.values_mut(){*w/=sum;}}Ok(result)
}
fn split(mesh:&mut Mesh,e:Edge,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let uses=&t.edges[&e];if mesh.vertices.len()==p.vertices||mesh.faces.len().checked_add(uses.len()).is_none_or(|n|n>p.faces)
        ||mesh.features.contains_key(&e)&&mesh.features.len()>=p.constraint_edges{return Ok(false);}
    b.charge((p.origins+p.influences+uses.len()*p.face_sources+32)as u64,c)?;
    let a=&mesh.vertices[e[0]];let z=&mesh.vertices[e[1]];
    // A unit-vector tangent accessor cannot in general encode the
    // unnormalized affine midpoint of different authored frames. Rechart
    // untouched geometry, but only subdivide a truly constant basis edge.
    if a.basis!=z.basis||mesh.morph_scope==MorphScope::Directions||
        mesh.morph_scope==MorphScope::Positions&&a.weights!=z.weights{return Ok(false);}
    let(position,midpoint_error)=crate::native_geometry::midpoint_with_error(a.position,z.position,b,c)?;
    if position==a.position||position==z.position{return Ok(false);}
    // A real midpoint can still exceed the enrolled skin/source stencil.
    // This particular split is then unresolved, not grounds for losing the
    // entire generated component. Never truncate source or joint influence.
    if a.sources.iter().chain(&z.sources).map(|(i,_)|*i).collect::<BTreeSet<_>>().len()>p.origins
        ||a.weights.keys().chain(z.weights.keys()).collect::<BTreeSet<_>>().len()>p.influences{return Ok(false);}
    // Check both actual new triangles before mutating any incidence. At
    // extreme local precision or near a thin tip, a nominally interior
    // midpoint may produce a collapsed or reversed face.
    for u in uses{
        let from=mesh.vertices[u.from].position;let to=mesh.vertices[u.to].position;
        let other=mesh.vertices[u.opposite].position;
        let prior=cross(sub(to,from),sub(other,from));let prior_length=finite(length(prior))?;
        for next in [cross(sub(position,from),sub(other,from)),cross(sub(to,position),sub(other,position))]{
            b.charge(96,c)?;let size=finite(length(next))?;
            if size<=p.area||prior_length<=p.area||dot(scale(next,1./size),scale(prior,1./prior_length))<p.normal_cosine{return Ok(false);}
        }
    }
    let vertex=Vertex{position,uv:std::array::from_fn(|i|a.uv[i]*0.5+z.uv[i]*0.5),weights:merge_weights(&a.weights,&z.weights,p)?,
        sources:merge_sources(&a.sources,&z.sources,p)?,active:true,basis:a.basis};let id=mesh.vertices.len();
    let mut replacements=Vec::new();for u in uses{let source=&mesh.faces[u.face];let first=Face{vertices:[u.from,id,u.opposite],label:source.label.clone(),material:source.material,sources:source.sources.clone()};
        let second=Face{vertices:[id,u.to,u.opposite],label:source.label.clone(),material:source.material,sources:source.sources.clone()};replacements.push((u.face,first,second));}
    // The midpoint is exact up to a declared finite binary64 construction.
    // Any rounding departure from the line is included in the conservative
    // cumulative bound before the candidate can be published.
    let total=crate::native_geometry::distance_upper_add(mesh.deviation,[midpoint_error,0.,0.],[0.;3])?;
    if total>p.deviation{return Ok(false);}
    mesh.vertices.push(vertex);for(index,first,second)in replacements{mesh.faces[index]=first;mesh.faces.push(second);}
    if let Some(roles)=mesh.features.remove(&e){mesh.features.insert(edge(e[0],id),roles.clone());mesh.features.insert(edge(id,e[1]),roles);}
    if mesh.features.len()>p.constraint_edges{return Err("E_LIMIT: actual subdivided feature chains".into());}
    mesh.deviation=total;mesh.history.push(json!({"operation":"split","edge":e,"vertex":id,"sourceWeights":mesh.vertices[id].sources,"deviationBound":midpoint_error}));Ok(true)
}
fn same_topology(a:&Topology,z:&Topology)->bool{a.components==z.components&&a.boundaries.len()==z.boundaries.len()&&a.genus==z.genus}
fn valid_faces(mesh:&Mesh,changed:&[(usize,Face)],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for(index,face)in changed{b.charge(96,c)?;let n=normal(mesh,face);let m=normal(mesh,&mesh.faces[*index]);let n_length=finite(length(n))?;let m_length=finite(length(m))?;
        if n_length<=p.area||m_length<=p.area||dot(scale(n,1./n_length),scale(m,1./m_length))<p.normal_cosine{return Ok(false);}}
    Ok(true)
}
fn collapse(mesh:&mut Mesh,e:Edge,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if mesh.exact_appearance||t.edges[&e].len()!=2||locked(mesh,e[0])||locked(mesh,e[1]){return Ok(false);}
    let common=t.neighbors[e[0]].intersection(&t.neighbors[e[1]]).copied().collect::<BTreeSet<_>>();
    let expected=t.edges[&e].iter().map(|u|u.opposite).collect::<BTreeSet<_>>();if common!=expected||common.len()!=2{return Ok(false);}
    let distance=crate::native_geometry::distance_upper_add(0.,mesh.vertices[e[0]].position,mesh.vertices[e[1]].position)?;
    let total=crate::native_geometry::distance_upper_add(mesh.deviation,[distance,0.,0.],[0.;3])?;
    if total>p.deviation{return Ok(false);}
    let a=&mesh.vertices[e[0]].weights;let z=&mesh.vertices[e[1]].weights;let joints=a.keys().chain(z.keys()).copied().collect::<BTreeSet<_>>();
    let change=joints.iter().map(|i|(a.get(i).copied().unwrap_or(0.)-z.get(i).copied().unwrap_or(0.)).abs()).sum::<f64>();
    if change>p.skin_change{return Ok(false);}
    for &neighbor in &t.neighbors[e[1]]{b.charge(16,c)?;if neighbor!=e[0]&&length(sub(mesh.vertices[e[0]].position,mesh.vertices[neighbor].position))>mesh.target*p.split{return Ok(false);}}
    let label=&mesh.faces[t.incident[e[0]][0]].label;
    if t.incident[e[0]].iter().chain(&t.incident[e[1]]).any(|i|&mesh.faces[*i].label!=label){return Ok(false);}
    let removed=t.edges[&e].iter().map(|u|u.face).collect::<BTreeSet<_>>();let mut changed=Vec::new();
    for &i in &t.incident[e[1]]{if removed.contains(&i){continue;}let mut face=mesh.faces[i].clone();for vertex in &mut face.vertices{if *vertex==e[1]{*vertex=e[0];}}changed.push((i,face));}
    if !valid_faces(mesh,&changed,p,b,c)?{return Ok(false);}
    b.charge(bytes(mesh.vertices.len(),64+p.origins*16+p.influences*24)?.checked_add(bytes(mesh.faces.len(),32+p.face_sources*8+p.label_bytes)?).ok_or("E_LIMIT: actual collapse copy work")?,c)?;
    let mut candidate=mesh.clone();for(i,face)in changed{candidate.faces[i]=face;}candidate.vertices[e[1]].active=false;
    candidate.faces=candidate.faces.into_iter().enumerate().filter_map(|(i,f)|if removed.contains(&i){None}else{Some(f)}).collect();
    let next=match topology(&candidate,p,b,c){Ok(value)=>value,Err(error)if error.to_string().starts_with("E_TOPOLOGY")=>return Ok(false),Err(error)=>return Err(error)};
    if !same_topology(t,&next){return Ok(false);}
    let proof=intersections(&candidate,p,b,c)?;if proof["complete"]!=true{return Ok(false);}
    candidate.deviation=total;candidate.history.push(json!({"operation":"collapse","edge":e,"retainedVertex":e[0],
        "removedVertex":e[1],"removedSourceWeights":mesh.vertices[e[1]].sources,
        "removedFaces":removed.iter().map(|i|json!({"index":i,"sources":mesh.faces[*i].sources})).collect::<Vec<_>>(),"deviationBound":distance,"skinWeightL1Change":change,
        "linkCondition":true,"intersectionCheck":proof}));*mesh=candidate;Ok(true)
}
fn quality(mesh:&Mesh,face:&Face)->f64{
    let p=face.vertices.map(|i|mesh.vertices[i].position);let lengths=[length(sub(p[1],p[0])),length(sub(p[2],p[1])),length(sub(p[0],p[2]))];
    let scale=lengths.into_iter().fold(0.,f64::max);if scale==0.{return 0.;}
    let x=sub(p[1],p[0]).map(|v|v/scale);let y=sub(p[2],p[0]).map(|v|v/scale);
    2.*libm::sqrt(3.)*length(cross(x,y))/lengths.iter().map(|v|(v/scale)*(v/scale)).sum::<f64>()
}
fn flip(mesh:&mut Mesh,e:Edge,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let uses=&t.edges[&e];if mesh.exact_appearance||uses.len()!=2||mesh.features.contains_key(&e){return Ok(false);}
    let a=uses[0];let z=uses[1];if a.opposite==z.opposite||t.edges.contains_key(&edge(a.opposite,z.opposite)){return Ok(false);}
    let first=&mesh.faces[a.face];let second=&mesh.faces[z.face];if first.label!=second.label||first.material!=second.material{return Ok(false);}
    let points=[a.from,a.to,a.opposite,z.opposite].map(|i|mesh.vertices[i].position);
    if crate::native_geometry::orientation_3d(points,b,c)?!=std::cmp::Ordering::Equal{return Ok(false);}
    let source=first.sources.iter().chain(&second.sources).copied().collect::<BTreeSet<_>>().into_iter().collect::<Vec<_>>();if source.len()>p.face_sources{return Ok(false);}
    let left=Face{vertices:[a.opposite,z.opposite,a.to],label:first.label.clone(),material:first.material,sources:source.clone()};
    let right=Face{vertices:[z.opposite,a.opposite,a.from],label:second.label.clone(),material:second.material,sources:source};
    if !valid_faces(mesh,&[(a.face,left.clone()),(z.face,right.clone())],p,b,c)?{return Ok(false);}
    let old=quality(mesh,first).min(quality(mesh,second));let new=quality(mesh,&left).min(quality(mesh,&right));
    if !new.is_finite()||new<=old+p.flip_gain{return Ok(false);}
    mesh.faces[a.face]=left;mesh.faces[z.face]=right;mesh.history.push(json!({"operation":"flip","edge":e,"replacement":edge(a.opposite,z.opposite),
        "faces":[a.face,z.face],"oldMinimumQuality":old,"newMinimumQuality":new,"exactlyCoplanar":true}));Ok(true)
}

// Rank by actual measured edge length, rather than GLB accessor IDs.
fn defects(mesh:&Mesh,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<(f64,Edge)>,Vec<(f64,Edge)>)>{
    let mut long=Vec::new();let mut short=Vec::new();
    for &e in t.edges.keys(){b.charge(16,c)?;let l=finite(length(sub(mesh.vertices[e[0]].position,mesh.vertices[e[1]].position)))?;
        if l>mesh.target*p.split{long.push((l,e));}
        else if l<mesh.target*p.collapse{short.push((l,e));}}
    let work=|n:usize|->u64{(n as u64).saturating_mul(n.max(1).ilog2()as u64).saturating_mul(8)};
    b.charge(work(long.len()).saturating_add(work(short.len())),c)?;
    // Already-bound appearance/morph lanes retain their established
    // canonical edge-order subdivision (known source-weight lineage).
    // For unconstrained generated meshes, resolve largest defects first.
    if !mesh.exact_appearance{long.sort_unstable_by(|a,z|z.0.total_cmp(&a.0).then_with(||a.1.cmp(&z.1)));}
    short.sort_unstable_by(|a,z|a.0.total_cmp(&z.0).then_with(||a.1.cmp(&z.1)));
    Ok((long,short))
}
pub(super) fn execute(mesh:&mut Mesh,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut sweeps=0usize;let mut blocked=0usize;let mut split_batches=0usize;let mut flip_batches=0usize;
    let mut maximum_batch=0usize;let mut original_topology=None;
    while sweeps<p.sweeps&&mesh.history.len()<p.operations{
        let t=topology(mesh,p,b,c)?;sweeps+=1;
        let signature=[t.components,t.boundaries.len(),t.genus];
        if original_topology.is_some_and(|from|from!=signature){return Err("E_TOPOLOGY: independent remediation changed original topology".into());}
        original_topology=Some(signature);
        let (long,short)=defects(mesh,&t,p,b,c)?;
        // A conforming subdivision changes only its own incident faces,
        // new vertex and exact protected chain. Select a deterministic
        // independent set of old faces and apply them using one topology
        // snapshot. Appended faces never enter the old snapshot. Thus large
        // generated meshes no longer rebuild all incidence once per edge.
        let mut touched=BTreeSet::new();let mut batch=0usize;
        for (_,e) in long{
            if mesh.history.len()>=p.operations{break;}
            b.charge(12,c)?;
            if t.edges[&e].iter().any(|u|touched.contains(&u.face)){continue;}
            if split(mesh,e,&t,p,b,c)?{
                for u in &t.edges[&e]{touched.insert(u.face);}
                batch+=1;
            }else{blocked+=1;}
        }
        if batch>0{split_batches+=1;maximum_batch=maximum_batch.max(batch);continue;}
        // Collapses remove/reindex faces and check global intersections;
        // never reuse a stale topology snapshot for a second collapse.
        let mut changed=false;
        for (_,e) in short{
            if collapse(mesh,e,&t,p,b,c)?{changed=true;break;}blocked+=1;
        }
        if changed{continue;}
        // Prioritize triangles with the worst actual geometric quality.
        // Independent four-vertex neighbourhoods can each flip once without
        // changing another candidate's diagonal incidence or normal fan.
        let mut flips=Vec::new();
        if !mesh.exact_appearance{
            for (&e,uses) in &t.edges{b.charge(32,c)?;
                if uses.len()!=2||mesh.features.contains_key(&e){continue;}
                let q=finite(quality(mesh,&mesh.faces[uses[0].face]).min(quality(mesh,&mesh.faces[uses[1].face])))?;
                flips.push((q,e));
            }
        }
        b.charge((flips.len()as u64).saturating_mul(flips.len().max(1).ilog2()as u64).saturating_mul(8),c)?;
        flips.sort_unstable_by(|a,z|a.0.total_cmp(&z.0).then_with(||a.1.cmp(&z.1)));
        let mut touched=BTreeSet::new();let mut batch=0usize;
        for (_,e) in flips{
            if mesh.history.len()>=p.operations{break;}
            b.charge(16,c)?;
            let uses=&t.edges[&e];
            let affected=[e[0],e[1],uses[0].opposite,uses[1].opposite];
            if affected.iter().any(|i|touched.contains(i)){continue;}
            if flip(mesh,e,&t,p,b,c)?{touched.extend(affected);batch+=1;}
        }
        if batch>0{flip_batches+=1;maximum_batch=maximum_batch.max(batch);}else{break;}
    }
    let t=topology(mesh,p,b,c)?;
    if original_topology.is_some_and(|from|from!=[t.components,t.boundaries.len(),t.genus]){
        return Err("E_TOPOLOGY: final independent remediation changed original topology".into());}
    let mut short=0usize;let mut long=0usize;let mut protected_short=0usize;
    for &e in t.edges.keys(){b.charge(16,c)?;let l=finite(length(sub(mesh.vertices[e[0]].position,mesh.vertices[e[1]].position)))?;
        if l<mesh.target*p.collapse{if locked(mesh,e[0])||locked(mesh,e[1]){protected_short+=1;}else{short+=1;}}
        if l>mesh.target*p.split{long+=1;}}
    if p.require_target&&(short!=0||long!=0){return Err(format!("E_INCOMPLETE: actual retopology target remains unresolved ({short} short, {long} long edges)").into());}
    Ok(json!({"operations":mesh.history.len(),"sweeps":sweeps,"blockedTrials":blocked,"remainingShortEdges":short,"remainingLongEdges":long,
        "splitBatches":split_batches,"flipBatches":flip_batches,"maximumIndependentBatch":maximum_batch,
        "protectedShortEdges":protected_short,"targetEdgeLength":mesh.target,"targetBandRequired":p.require_target,"targetBandSatisfied":short==0&&long==0,
        "sourceDeviationBound":mesh.deviation,"method":"independent conforming feature-chain splits (worst-defect-first on unbound surfaces); verified link-condition collapse; independent exact-coplanar quality flips"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn one_topology_sweep_splits_multiple_disjoint_longest_edges()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let mut mesh=Mesh{vertices:vec![],faces:vec![],fixed:BTreeSet::new(),features:BTreeMap::new(),
            target:1.,expected_components:2,expected_boundaries:Some(2),expected_genus:Some(0),recover_uv:false,
            exact_appearance:false,morph_scope:MorphScope::None,history:vec![],deviation:0.};
        // Accessor order starts with the shorter edge on each component.
        for point in [[0.,0.,0.],[1.,0.,0.],[0.,3.,0.],[10.,0.,0.],[11.,0.,0.],[10.,4.,0.]]{
            let i=mesh.vertices.len();
            mesh.vertices.push(Vertex{position:point,uv:[0.,0.],weights:BTreeMap::new(),sources:vec![(i,1.)],active:true,basis:None});
        }
        for vertices in [[0,1,2],[3,4,5]]{mesh.faces.push(Face{vertices,label:"surface".into(),material:None,sources:vec![mesh.faces.len()]});}
        let p=Policy{vertices:32,faces:32,components:4,operations:2,sweeps:1,charts:8,chart_faces:32,pairs:128,
            constraint_edges:64,origins:8,face_sources:8,influences:8,iterations:64,output_vertices:64,label_bytes:64,
            area:1e-8,split:1.4,collapse:0.55,deviation:0.01,normal_cosine:0.5,crease_cosine:0.7,
            skin_change:0.25,flip_gain:0.,uv_tolerance:1e-6,solve_tolerance:1e-6,stretch:10.,area_ratio:10.,
            seam_length:100.,seam_edges:32,padding:0.01,require_target:false,unique_uv:false,positive_uv:false};
        let before=topology(&mesh,&p,&mut b,&cancel)?;
        let receipt=execute(&mut mesh,&p,&mut b,&cancel)?;
        let actual=topology(&mesh,&p,&mut b,&cancel)?;
        assert!(same_topology(&before,&actual));
        assert_eq!(receipt["maximumIndependentBatch"],2);
        assert_eq!(receipt["operations"],2);assert_eq!(receipt["sweeps"],1);
        assert_eq!(mesh.history[0]["edge"],json!([4,5]));
        assert_eq!(mesh.history[1]["edge"],json!([1,2]));
        assert_eq!(mesh.vertices.len(),8);assert_eq!(mesh.faces.len(),4);
        Ok(())
    }
}
