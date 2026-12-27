//! Exact chart alias normalization for newly decoded E03 proposals. A seam
//! may be sewn only when opposite boundary edges have identical complete
//! surface attributes, and the resulting native topology closes the actual
//! generated construction's declared connectedness/boundaries/genus.
use super::*;

const LANES:[&str;6]=["vertices","normals","uv","uvs","weights","joint_indices"];
#[derive(Clone,Copy,Debug,PartialEq,Eq)]struct Shape{components:usize,boundaries:usize,genus:usize}
struct Edges{faces:Vec<[usize;3]>,uses:BTreeMap<[usize;2],Vec<[usize;2]>>}
fn scan(faces:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Edges>>{
    let rows=faces.as_array().ok_or("E_TYPE: actual proposal seam triangles")?;let mut set=BTreeSet::new();let mut uses=BTreeMap::new();let mut decoded=Vec::new();
    for row in rows{b.charge(96,c)?;let Some(ids)=triple(row,n)else{return Ok(None)};let mut key=ids;key.sort_unstable();if key[0]==key[1]||key[1]==key[2]||!set.insert(key){return Ok(None);}
        for k in 0..3{let directed=[ids[k],ids[(k+1)%3]];let mut edge=directed;edge.sort_unstable();let list=uses.entry(edge).or_insert_with(Vec::new);list.push(directed);if list.len()>2{return Ok(None);}}
        decoded.push(ids);
    }Ok(Some(Edges{faces:decoded,uses}))
}
fn shape(edges:&Edges,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Shape>>{
    let mut links=vec![Vec::<usize>::new();n];let mut border=vec![Vec::<usize>::new();n];
    for (&[a,z],uses) in &edges.uses{b.charge(16,c)?;links[a].push(z);links[z].push(a);if uses.len()==1{border[a].push(z);border[z].push(a);}}
    if border.iter().any(|neighbors|!matches!(neighbors.len(),0|2)){return Ok(None);}
    fn count(links:&[Vec<usize>],b:&mut Budget,c:&AtomicBool)->Result<usize>{let mut seen=vec![false;links.len()];let mut n=0;
        for i in 0..links.len(){if links[i].is_empty()||seen[i]{continue;}n+=1;let mut pending=vec![i];while let Some(v)=pending.pop(){b.charge(8,c)?;if seen[v]{continue;}seen[v]=true;pending.extend_from_slice(&links[v]);}}Ok(n)}
    let components=count(&links,b,c)?;let boundaries=count(&border,b,c)?;let active=links.iter().filter(|v|!v.is_empty()).count();
    let chi=active as i128-edges.uses.len()as i128+edges.faces.len()as i128;
    let twice=2*components as i128-boundaries as i128-chi;if twice<0||twice%2!=0{return Ok(None);}
    Ok(Some(Shape{components,boundaries,genus:usize::try_from(twice/2)?}))
}
fn matches(shape:Shape,requirements:&Value)->bool{
    requirements["connectedComponents"].as_u64()==Some(shape.components as u64)&&
    (requirements["boundaryLoops"].is_null()||requirements["boundaryLoops"].as_u64()==Some(shape.boundaries as u64))&&
    (requirements["genusSum"].is_null()||requirements["genusSum"].as_u64()==Some(shape.genus as u64))
}
fn shape_value(s:Shape)->Value{json!({"connectedComponents":s.components,"boundaryLoops":s.boundaries,"genusSum":s.genus})}
fn root(parent:&mut[usize],mut i:usize)->usize{while parent[i]!=i{parent[i]=parent[parent[i]];i=parent[i];}i}
fn join(parent:&mut[usize],a:usize,z:usize){let a=root(parent,a);let z=root(parent,z);if a!=z{parent[a.max(z)]=a.min(z);}}
pub(super) struct Weld{pub part:Value,pub requirements:Value,pub evidence:Value,pub memory:u64}
/// A point-only coincidence is never a seam. Each coincident edge pair must
/// be unambiguous (two distinct boundary sides in opposite orientation).
/// All faces preserve their original positions, normals, UVs and influences;
/// topology aliases change only when actual declared topology is recovered.
fn exact_plan(part:&Value,requirements:&Value,solid:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Weld>>{
    if solid||part.as_object().is_none_or(|fields|fields.keys().any(|k|!matches!(k.as_str(),"id"|"vertices"|"triangles"|"normals"|"uv"|"uvs"|"material"|"weights"|"joint_indices"|"faceMaterials")))||
        requirements.as_object().is_none_or(|fields|fields.keys().any(|k|!matches!(k.as_str(),"component"|"faceLabels"|"protectedVertices"|"featureEdges"|"targetEdgeLength"|"connectedComponents"|"boundaryLoops"|"genusSum"|"uvMode"|"solidBoundary"))){return Ok(None);}
    let n=part["vertices"].as_array().ok_or("E_TYPE: proposed seam positions")?.len();let f=part["triangles"].as_array().ok_or("E_TYPE: proposed seam triangles")?.len();
    if requirements["connectedComponents"].as_u64().is_none()||n<3||f<2{return Ok(None);}
    let coincident=b.with_live_scope(|b|->Result<bool>{b.reserve((n as u64).checked_mul(96).ok_or("E_LIMIT: generated seam position index")?)?;let mut points=BTreeSet::new();
        for row in part["vertices"].as_array().unwrap(){b.charge(16,c)?;let Some(point)=vec3(row)else{return Ok(false)};
            if !points.insert(point.map(|v|if v==0.{0}else{v.to_bits()})){return Ok(true);}}Ok(false)})?;
    if !coincident{return Ok(None);}
    let memory=crate::native_program::value_bytes(part,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(requirements,b.max_bytes,0)?).ok_or("E_LIMIT: generated seam candidate")?;
    let answer=b.with_live_scope(|b|->Result<Option<Weld>>{
        b.reserve(memory.checked_mul(3).and_then(|v|v.checked_add((n as u64).checked_mul(384)?)).and_then(|v|v.checked_add((f as u64).checked_mul(768)?)).ok_or("E_LIMIT: generated seam reconciliation workspace")?)?;
        let Some(edges)=scan(&part["triangles"],n,b,c)?else{return Ok(None)};
        let Some(before)=shape(&edges,n,b,c)?else{return Ok(None)};if matches(before,requirements){return Ok(None);}
        let lanes=LANES.iter().filter_map(|&key|part.get(key).filter(|v|!v.is_null()).map(|v|(key,v))).collect::<Vec<_>>();
        if lanes.iter().any(|(key,v)|v.as_array().is_none_or(|rows|rows.len()!=n&&!(matches!(*key,"weights"|"joint_indices")&&rows.is_empty()))){return Ok(None);}
        // Serialize exact values, not rounded distances. Material partition
        // and face ordinal/labels never change; no coordinate averaging.
        let mut attributes=BTreeMap::<Vec<u8>,usize>::new();let mut canonical=Vec::with_capacity(n);
        let mut boundary=BTreeSet::new();for (&[a,z],uses) in &edges.uses{if uses.len()==1{boundary.insert(a);boundary.insert(z);}}
        let mut protected=BTreeSet::new();
        let Some(p)=requirements["protectedVertices"].as_array()else{return Ok(None)};
        for v in p{let Some(i)=v.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<n)else{return Ok(None)};protected.insert(i);}
        let Some(features)=requirements["featureEdges"].as_array()else{return Ok(None)};
        for f in features{let Some(pair)=f["vertices"].as_array().filter(|r|r.len()==2)else{return Ok(None)};for v in pair{let Some(i)=v.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<n)else{return Ok(None)};protected.insert(i);}}
        for i in 0..n{b.charge(48,c)?;if !boundary.contains(&i)||protected.contains(&i){canonical.push(i);continue;}
            let tuple=lanes.iter().filter_map(|(_,v)|v.as_array().filter(|r|!r.is_empty()).map(|r|&r[i])).collect::<Vec<_>>();
            let encoded=serde_json::to_vec(&tuple)?;b.charge(encoded.len()as u64,c)?;
            canonical.push(*attributes.entry(encoded).or_insert(i));
        }
        if canonical.iter().enumerate().all(|(i,&v)|i==v){return Ok(None);}
        let mut seams=BTreeMap::<[usize;2],Vec<[usize;2]>>::new();
        for uses in edges.uses.values(){if let [direction]=uses.as_slice(){let mut key=direction.map(|i|canonical[i]);key.sort_unstable();if key[0]!=key[1]{seams.entry(key).or_default().push(*direction);}}}
        let mut parent=(0..n).collect::<Vec<_>>();let mut paired=0usize;
        for sides in seams.values(){b.charge(32,c)?;let [a,z]=sides.as_slice()else{continue};
            if canonical[a[0]]!=canonical[z[1]]||canonical[a[1]]!=canonical[z[0]]||a[0]==z[1]&&a[1]==z[0]{continue;}
            if protected.contains(&a[0])||protected.contains(&a[1])||protected.contains(&z[0])||protected.contains(&z[1]){continue;}
            join(&mut parent,a[0],z[1]);join(&mut parent,a[1],z[0]);paired+=1;
        }
        if paired==0{return Ok(None);}
        let representative=(0..n).map(|i|root(&mut parent,i)).collect::<Vec<_>>();
        let mut ordinal=vec![0usize;n];let mut count=0usize;let mut aliases=Vec::new();
        for (i,&r) in representative.iter().enumerate(){if i==r{ordinal[i]=count;count+=1;}else{aliases.push([i,r]);}}
        let mapping=representative.iter().map(|&r|ordinal[r]).collect::<Vec<_>>();let mut target=part.clone();let mut req=requirements.clone();
        let mut new_faces=Vec::with_capacity(f);
        for face in &edges.faces{b.charge(24,c)?;new_faces.push(json!(face.map(|i|mapping[i])));}
        target["triangles"]=json!(new_faces);
        for (key,value) in lanes{let rows=value.as_array().unwrap();if !rows.is_empty(){target[key]=json!(rows.iter().enumerate().filter(|(i,_)|representative[*i]==*i).map(|(_,v)|v).collect::<Vec<_>>());}}
        for v in req["protectedVertices"].as_array_mut().unwrap(){*v=json!(mapping[v.as_u64().unwrap()as usize]);}
        for feature in req["featureEdges"].as_array_mut().unwrap(){for v in feature["vertices"].as_array_mut().unwrap(){*v=json!(mapping[v.as_u64().unwrap()as usize]);}}
        let Some(new_edges)=scan(&target["triangles"],count,b,c)?else{return Ok(None)};
        let Some(after)=shape(&new_edges,count,b,c)?else{return Ok(None)};
        if !matches(after,&req){return Ok(None);}
        let (diagnosis,_)=component(&target,false,b,c)?;if diagnosis.hard()!=0{return Ok(None);}
        // Independent source corner comparison verifies exact physical and
        // attribute interpolation rather than trusting the remap itself.
        for (source,target_face) in edges.faces.iter().zip(&new_edges.faces){for k in 0..3{b.charge(24,c)?;for key in LANES{
            if let Some(rows)=part.get(key).and_then(Value::as_array).filter(|r|!r.is_empty()){
                if rows[source[k]]!=target[key][target_face[k]]{return Err("E_INVARIANT: exact seam correction changed physical source corner".into());}
            }
        }}}
        let evidence=json!({"schema":"asterion.e03-exact-seam-alias/1","pairedBoundaryEdges":paired,"mergedVertexAliases":aliases,"topologyBefore":shape_value(before),"topologyAfter":shape_value(after),"allSourceCornerAttributesUnchanged":true,"faceMaterialsAndLabelsUnchanged":true,"pointOnlyContactsWelded":false,"independentQualityVerified":false});
        let memory=crate::native_program::value_bytes(&target,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&req,b.max_bytes,0)?).and_then(|v|v.checked_add(crate::native_program::value_bytes(&evidence,b.max_bytes,0).ok()?)).ok_or("E_LIMIT: retained exact seam candidate")?;
        Ok(Some(Weld{part:target,requirements:req,evidence,memory}))
    })?;if let Some(weld)=&answer{b.reserve(weld.memory)?;}Ok(answer)
}

// A decoded coarse edge and a finer opposite boundary chain can describe
// the same exact physical surface. Reconcile nonconforming chains only when all
// retained interpolants are proven identical and declared topology closes.
pub(super) fn plan(part:&Value,requirements:&Value,solid:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Weld>>{
    if let Some(weld)=exact_plan(part,requirements,solid,b,c)?{return Ok(Some(weld));}
    if solid||part.as_object().is_none_or(|fields|fields.keys().any(|k|!matches!(k.as_str(),"id"|"vertices"|"triangles"|"normals"|"uv"|"uvs"|"material"|"weights"|"joint_indices"|"faceMaterials")))||
        requirements.as_object().is_none_or(|fields|fields.keys().any(|k|!matches!(k.as_str(),"component"|"faceLabels"|"protectedVertices"|"featureEdges"|"targetEdgeLength"|"connectedComponents"|"boundaryLoops"|"genusSum"|"uvMode"|"solidBoundary"))){return Ok(None);}
    let n=part["vertices"].as_array().ok_or("E_TYPE: generated T seam positions")?.len();
    let f=part["triangles"].as_array().ok_or("E_TYPE: generated T seam faces")?.len();
    let memory=crate::native_program::value_bytes(part,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(requirements,b.max_bytes,0)?).ok_or("E_LIMIT: generated T seam copy")?;
    let answer=b.with_live_scope(|b|->Result<Option<Weld>>{
        b.reserve(memory.checked_mul(3).and_then(|v|v.checked_add((n as u64).checked_mul(256)?)).and_then(|v|v.checked_add((f as u64).checked_mul(512)?)).ok_or("E_LIMIT: generated T seam workspace")?)?;
        let Some(edges)=scan(&part["triangles"],n,b,c)?else{return Ok(None)};
        let Some(before)=shape(&edges,n,b,c)?else{return Ok(None)};
        if matches(before,requirements)||requirements["connectedComponents"].as_u64().is_none(){return Ok(None);}
        let Some(labels)=requirements["faceLabels"].as_array().filter(|r|r.len()==f)else{return Ok(None)};
        let face_materials=part.get("faceMaterials").filter(|v|!v.is_null());
        if face_materials.is_some_and(|v|v.as_array().is_none_or(|r|r.len()!=f)){return Ok(None);}
        let lanes=LANES.iter().filter_map(|&key|part.get(key).filter(|v|!v.is_null()).map(|v|(key,v))).collect::<Vec<_>>();
        if lanes.iter().any(|(key,v)|v.as_array().is_none_or(|rows|rows.len()!=n&&!(matches!(*key,"weights"|"joint_indices")&&rows.is_empty()))){return Ok(None);}
        let mut protected=BTreeSet::new();
        let Some(fixed)=requirements["protectedVertices"].as_array()else{return Ok(None)};
        let Some(features)=requirements["featureEdges"].as_array()else{return Ok(None)};
        for v in fixed.iter().chain(features.iter().flat_map(|f|f["vertices"].as_array().into_iter().flatten())){
            let Some(i)=v.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<n)else{return Ok(None)};protected.insert(i);
        }
        let points=part["vertices"].as_array().unwrap().iter().map(vec3).collect::<Option<Vec<_>>>();
        let Some(points)=points else{return Ok(None)};
        let key=|p:[f64;3]|p.map(|x|if x==0.{0}else{x.to_bits()});
        let mut outgoing=BTreeMap::<[u64;3],Vec<[usize;2]>>::new();
        let mut owners=BTreeMap::<[usize;2],usize>::new();
        for (i,face) in edges.faces.iter().enumerate(){for k in 0..3{b.charge(16,c)?;
            let mut index=[face[k],face[(k+1)%3]];index.sort_unstable();
            if edges.uses[&index].len()==1{let directed=[face[k],face[(k+1)%3]];owners.insert(directed,i);outgoing.entry(key(points[directed[0]])).or_default().push(directed);}
        }}
        let mut selected=Vec::<(usize,usize,usize,Vec<usize>,usize)>::new();let mut touched=BTreeSet::new();
        let mut subdivisions=0usize;let mut all_midpoints=true;
        for (&[a,z],&face) in &owners{b.charge(32,c)?;
            if touched.contains(&face)||protected.contains(&a)||protected.contains(&z){continue;}
            let Some(start)=outgoing.get(&key(points[z]))else{continue};
            let Some(axis)=(0..3).find(|&k|points[a][k]!=points[z][k])else{continue;};
            let forward=points[z][axis]>points[a][axis];
            // Walk actual opposite directed fine boundary edges monotonically
            // from z back toward a. Ambiguous coincident starts or alternate
            // chains cannot select one arbitrarily; no point-only welding.
            let mut chain=Vec::<usize>::new();let mut fine_faces=BTreeSet::new();let mut previous=z;let mut begin=true;
            let mut valid=true;
            loop{
                let Some(edges)=outgoing.get(&key(points[previous]))else{valid=false;break};
                let mut choices=Vec::new();
                for edge in edges{b.charge(32,c)?;let [from,to]=*edge;
                    if (begin&&from==z)||(!begin&&from!=previous)||owners[edge]==face||touched.contains(&owners[edge])||
                        protected.contains(&from)||protected.contains(&to){continue;}
                    let advances=if forward{points[to][axis]<points[previous][axis]&&points[to][axis]>=points[a][axis]}
                        else{points[to][axis]>points[previous][axis]&&points[to][axis]<=points[a][axis]};
                    if !advances{continue;}
                    if points[to]!=points[a]&&!crate::native_geometry::exact_edge_interpolant(points[a],points[z],points[to],None,b,c)?{continue;}
                    choices.push(*edge);
                }
                let [edge]=choices.as_slice()else{valid=false;break};
                let [from,to]=*edge;if begin{chain.push(from);begin=false;}
                chain.push(to);fine_faces.insert(owners[edge]);previous=to;
                if points[to]==points[a]{break;}
            }
            if !valid||chain.len()<3||chain.last().is_none_or(|i|points[*i]!=points[a]){continue;}
            let first=chain[0];let last=*chain.last().unwrap();let interior=&chain[1..chain.len()-1];
            if interior.iter().any(|i|[a,z].contains(i)){continue;}
            // Actual coarse/fine endpoint fields agree exactly. On every
            // existing fine knot the UV vector has the same exact rational
            // affine parameter as geometry, and authored unit frame/skin
            // support is constant over the full subdivided edge.
            let mut compatible=true;
            for (k,v) in &lanes{let rows=v.as_array().unwrap();if rows.is_empty(){continue;}
                if rows[a]!=rows[last]||rows[z]!=rows[first]{compatible=false;break;}
                if matches!(*k,"uv"|"uvs"){
                    let uv=|v:&Value|->Option<[f64;3]>{let r=v.as_array().filter(|r|r.len()==2)?;Some([r[0].as_f64()?,r[1].as_f64()?,0.])};
                    let (Some(ua),Some(uz))=(uv(&rows[a]),uv(&rows[z]))else{compatible=false;break};
                    for &i in interior{let Some(um)=uv(&rows[i])else{compatible=false;break};
                        if !crate::native_geometry::exact_edge_interpolant(points[a],points[z],points[i],Some([ua,uz,um]),b,c)?{compatible=false;break;}
                    }
                }else if *k!="vertices"&&(rows[a]!=rows[z]||interior.iter().any(|i|rows[a]!=rows[*i])){compatible=false;}
                if !compatible{break;}
            }
            if !compatible{continue;}
            let Some(other)=edges.faces[face].iter().find(|i|**i!=a&&**i!=z).copied()else{continue};
            touched.insert(face);touched.extend(fine_faces);
            subdivisions=subdivisions.checked_add(interior.len()).ok_or("E_LIMIT: actual nonconforming source subdivisions")?;
            if interior.len()!=1{all_midpoints=false;}else if all_midpoints{let(mid,error)=crate::native_geometry::midpoint_with_error(points[a],points[z],b,c)?;all_midpoints=error==0.&&mid==points[interior[0]];}
            selected.push((face,a,z,interior.iter().rev().copied().collect(),other));
        }
        if selected.is_empty(){return Ok(None);}
        // Each new coarse chart row is copied from one actual fine source
        // vertex after the exact interpolation proof. Reserve its actual
        // full attribute and companion-face bytes before producing anything.
        let added=selected.iter().try_fold(0u64,|sum,(face,_,_,knots,_)|->Result<u64>{
            knots.iter().try_fold(sum,|sum,&i|->Result<u64>{let material_bytes=face_materials.map(|r|crate::native_program::value_bytes(&r[*face],b.max_bytes,0)).transpose()?.unwrap_or(0);
                let mut bytes=512u64.checked_add(crate::native_program::value_bytes(&labels[*face],b.max_bytes,0)?).and_then(|v|v.checked_add(material_bytes)).ok_or("E_LIMIT: actual copied face labels")?;
                for(_,lane)in &lanes{let rows=lane.as_array().unwrap();if !rows.is_empty(){bytes=bytes.checked_add(crate::native_program::value_bytes(&rows[i],b.max_bytes,0)?).ok_or("E_LIMIT: actual fine chart interpolant")?;}}
                sum.checked_add(bytes).ok_or_else(||"E_LIMIT: actual fine chart copy".into())
            })
        })?;
        b.reserve(added.checked_mul(2).ok_or("E_LIMIT: actual fine chart temporary output")?)?;
        let mut target=part.clone();let mut req=requirements.clone();let mut next_index=n;
        for (face,a,z,knots,other) in &selected{
            let mut coarse=vec![*a];
            for &m in knots{b.charge(64,c)?;coarse.push(next_index);next_index=next_index.checked_add(1).ok_or("E_LIMIT: coarse chart new vertex")?;
                for (key,value) in &lanes{let rows=value.as_array().unwrap();if !rows.is_empty(){target[*key].as_array_mut().unwrap().push(rows[m].clone());}}
            }
            coarse.push(*z);
            target["triangles"].as_array_mut().unwrap()[*face]=json!([coarse[0],coarse[1],other]);
            for pair in coarse.windows(2).skip(1){b.charge(32,c)?;target["triangles"].as_array_mut().unwrap().push(json!([pair[0],pair[1],other]));
                req["faceLabels"].as_array_mut().unwrap().push(labels[*face].clone());
                if let Some(rows)=face_materials{target["faceMaterials"].as_array_mut().unwrap().push(rows[*face].clone());}
            }
        }
        let Some(mut weld)=exact_plan(&target,&req,false,b,c)?else{return Ok(None)};
        let Some(points)=weld.part["vertices"].as_array().unwrap().iter().map(vec3).collect::<Option<Vec<_>>>()else{return Ok(None)};
        let Some(faces)=weld.part["triangles"].as_array().unwrap().iter().map(|v|triple(v,points.len())).collect::<Option<Vec<_>>>()else{return Ok(None)};
        let topology=crate::owned_surface::inspect_measured_open_topology(&points,&faces,b,c)?;
        if topology[0]as u64!=req["connectedComponents"].as_u64().unwrap()||req["boundaryLoops"].as_u64().is_some_and(|v|v!=topology[1]as u64)||req["genusSum"].as_u64().is_some_and(|v|v!=topology[2]as u64){return Ok(None);}
        let tree=crate::native_geometry::Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|points[v])),b,c)?;
        let pair_bound=faces.len().checked_mul(faces.len().saturating_sub(1)).ok_or("E_LIMIT: actual T seam pair count")?/2;
        let (_,findings)=tree.surface_intersections(&faces,pair_bound.max(1),1,b,c)?;
        if !findings.is_empty(){return Ok(None);}
        weld.evidence["independentExactSurfaceIntersectionCheck"]=json!(true);
        weld.evidence["nonconformingSourceEdges"]=json!(selected.iter().map(|(face,a,z,knots,_)|json!({"sourceFace":face,"coarseEdge":[a,z],"fineInteriorVertices":knots})).collect::<Vec<_>>());
        weld.evidence["topologyBefore"]=shape_value(before);
        weld.evidence["exactMidpointSubdivision"]=json!(all_midpoints);
        weld.evidence["exactNonconformingSubdivision"]=json!(true);weld.evidence["actualFineKnots"]=json!(subdivisions);
        weld.memory=crate::native_program::value_bytes(&weld.part,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&weld.requirements,b.max_bytes,0)?).and_then(|v|v.checked_add(crate::native_program::value_bytes(&weld.evidence,b.max_bytes,0).ok()?)).ok_or("E_LIMIT: retained T seam correction")?;
        Ok(Some(weld))
    })?;
    if let Some(weld)=&answer{b.reserve(weld.memory)?;}Ok(answer)
}

#[cfg(test)]
mod nonconforming_test{
    use super::*;
    #[test]fn arbitrary_actual_fine_chain_conforms_without_rounding_or_losing_interpolants()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<30);
        let part=json!({"id":"panel","vertices":[[0,0,0],[4,0,0],[0,2,0],[4,0,0],[3,0,0],[1,0,0],[0,0,0],[2,-2,0]],
            "triangles":[[0,1,2],[3,4,7],[4,5,7],[5,6,7]],"normals":vec![[0,0,1];8],
            "uv":[[0,0],[1,0],[0,1],[1,0],[0.75,0],[0.25,0],[0,0],[0.5,1]],"weights":vec![[0.6,0.4];8],"joint_indices":vec![[0,1];8],
            "faceMaterials":[0,1,1,1],"material":0});
        let req=json!({"component":"panel","connectedComponents":1,"boundaryLoops":1,"genusSum":0,"faceLabels":["panel","trim","trim","trim"],"protectedVertices":[],"featureEdges":[],"targetEdgeLength":1.,"uvMode":"preserve"});
        let result=plan(&part,&req,false,&mut b,&c)?.expect("exact arbitrary nonconforming chart chain");
        assert_eq!(result.part["triangles"].as_array().unwrap().len(),6);
        assert_eq!(result.part["vertices"].as_array().unwrap().len(),6);
        assert_eq!(result.part["faceMaterials"],json!([0,1,1,1,0,0]));
        assert_eq!(result.requirements["faceLabels"],json!(["panel","trim","trim","trim","panel","panel"]));
        assert_eq!(result.evidence["actualFineKnots"],2);assert_eq!(result.evidence["exactMidpointSubdivision"],false);
        assert_eq!(result.evidence["independentExactSurfaceIntersectionCheck"],true);
        let mut invalid=part.clone();invalid["uv"][4]=json!([0.8,0]);
        assert!(plan(&invalid,&req,false,&mut b,&c)?.is_none());
        let mut invalid=part.clone();invalid["vertices"][4]=json!([3,0.0001,0]);
        assert!(plan(&invalid,&req,false,&mut b,&c)?.is_none());Ok(())
    }
    #[test]fn actual_coarse_fine_chart_seam_preserves_surface_and_skin()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let part=json!({"id":"panel","vertices":[[0,0,0],[2,0,0],[0,1,0],[2,0,0],[1,0,0],[0,0,0],[1,-1,0]],
            "triangles":[[0,1,2],[3,4,6],[4,5,6]],"normals":vec![[0,0,1];7],
            "uv":[[0,0],[1,0],[0,1],[1,0],[0.5,0],[0,0],[0.5,1]],"weights":vec![[0.6,0.4];7],"joint_indices":vec![[0,1];7],
            "faceMaterials":[0,1,1],"material":0});
        let req=json!({"component":"panel","connectedComponents":1,"boundaryLoops":1,"genusSum":0,"faceLabels":["panel","trim","trim"],"protectedVertices":[],"featureEdges":[],"targetEdgeLength":1.,"uvMode":"preserve"});
        let result=plan(&part,&req,false,&mut b,&c)?.expect("exactly conforming coarse and fine boundary");
        assert_eq!(result.part["triangles"].as_array().unwrap().len(),4);
        assert_eq!(result.part["vertices"].as_array().unwrap().len(),5);
        assert_eq!(result.part["faceMaterials"],json!([0,1,1,0]));
        assert_eq!(result.requirements["faceLabels"],json!(["panel","trim","trim","panel"]));
        assert_eq!(result.evidence["topologyBefore"]["connectedComponents"],2);
        assert_eq!(result.evidence["topologyAfter"]["connectedComponents"],1);
        assert_eq!(result.evidence["exactMidpointSubdivision"],true);
        assert!(result.part["weights"].as_array().unwrap().iter().all(|v|v==&json!([0.6,0.4])));
        let mut invalid=part.clone();invalid["weights"][4]=json!([0.7,0.3]);
        assert!(plan(&invalid,&req,false,&mut b,&c)?.is_none());
        let mut invalid=part.clone();invalid["uv"][4]=json!([0.25,0]);
        assert!(plan(&invalid,&req,false,&mut b,&c)?.is_none());
        Ok(())
    }
}
