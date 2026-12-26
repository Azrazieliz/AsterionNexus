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
pub(super) fn plan(part:&Value,requirements:&Value,solid:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Weld>>{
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
