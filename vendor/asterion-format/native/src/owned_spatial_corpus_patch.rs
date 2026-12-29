//! Bounded real GLB accessor patches for shared E09/E03 source curriculum.
//! This is an original geometry observation, not a reconstruction, authority
//! inference, posed-skin claim or an additional acquisition database.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeMap;
use std::sync::atomic::AtomicBool;

#[path="owned_spatial_corpus_motion_interp.rs"]mod interpolation;
type V3=[f64;3];
pub(crate) type M4=[[f64;4];4]; // column-major source convention
fn cap(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: exact spatial index/extent")?)?)}
fn finite(value:&Value)->Result<f64>{value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: valid original geometry coordinate".into())}
fn row<const N:usize>(v:&Value)->Result<[f64;N]>{
    let source=v.as_array().filter(|rows|rows.len()==N).ok_or("E_SHAPE: exact original geometry attribute width")?;
    let mut out=[0.;N];for (dest,value) in out.iter_mut().zip(source){*dest=finite(value)?;}
    Ok(out)
}
fn sub(a:V3,z:V3)->V3{std::array::from_fn(|i|a[i]-z[i])}
fn cross(a:V3,z:V3)->V3{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn dot(a:V3,z:V3)->f64{a.into_iter().zip(z).map(|(x,y)|x*y).sum()}
fn norm(a:V3)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn portable(x:f64)->Result<f32>{
    if !x.is_finite()||x.abs()>f64::from(f32::MAX){return Err("E_NUMERIC: actual selected spatial tensor exceeds binary32".into());}
    Ok(x as f32)
}
fn mul(a:M4,z:M4)->M4{
    std::array::from_fn(|column|std::array::from_fn(|axis|(0..4).map(|n|a[n][axis]*z[column][n]).sum()))
}
fn point(m:M4,p:V3)->V3{std::array::from_fn(|k|m[0][k]*p[0]+m[1][k]*p[1]+m[2][k]*p[2]+m[3][k])}
fn normal(m:M4,p:V3)->Result<V3>{
    let axis=m.map(|v|[v[0],v[1],v[2]]);
    let cof=[cross(axis[1],axis[2]),cross(axis[2],axis[0]),cross(axis[0],axis[1])];
    let det=dot(axis[0],cof[0]);
    if !det.is_finite()||det.abs()<=1.0e-12*norm(axis[0])*norm(axis[1])*norm(axis[2]){
        return Err("E_NUMERIC: decoded active spatial patch normal transform is singular".into());
    }
    let out:V3=std::array::from_fn(|k|(cof[0][k]*p[0]+cof[1][k]*p[1]+cof[2][k]*p[2])/det);
    let scale=norm(out);
    if scale<=0.||!scale.is_finite(){return Err("E_NUMERIC: decoded actual spatial source normal is unresolved".into());}
    Ok(out.map(|v|v/scale))
}

fn source_scene(decoded:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<M4>>>{
    let nodes=decoded["nodes"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_LIMIT: decoded active original spatial node roster")?;
    let doc=&decoded["document"];
    let scene=doc.get("scene").map(cap).transpose()?.unwrap_or(0);
    let active=doc["scenes"].as_array().and_then(|v|v.get(scene)).and_then(|v|v["nodes"].as_array())
        .filter(|v|!v.is_empty()&&v.len()<=nodes.len()).ok_or("E_SCOPE: original GLB active scene roots")?;
    b.reserve(u64::try_from(nodes.len())?.checked_mul(320).ok_or("E_LIMIT: original scene path workspace")?)?;
    let mut stack=Vec::with_capacity(nodes.len());let mut actual=vec![None;nodes.len()];
    let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
    for root in active{stack.push((cap(root)?,identity));}
    let mut supplied=stack.len();
    while let Some((id,parent))=stack.pop(){
        b.charge(192,c)?;
        let node=nodes.get(id).filter(|v|v["index"].as_u64()==Some(id as u64)&&v["matrixLayout"]=="column-major")
            .ok_or("E_BINDING: exact active source node coordinate order")?;
        if actual[id].is_some(){return Err("E_TOPOLOGY: decoded source graph reuses a single active node path".into());}
        let local=node["matrix"].as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: original node transformation")?;
        let local=[row::<4>(&local[0])?,row::<4>(&local[1])?,row::<4>(&local[2])?,row::<4>(&local[3])?];
        if local[0][3]!=0.||local[1][3]!=0.||local[2][3]!=0.||local[3][3]!=1.{
            return Err("E_EVIDENCE: original GLB active source node is not affine".into());
        }
        let world=mul(parent,local);
        if world.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: original active scene transform overflow".into());}
        actual[id]=Some(world);
        let children=node["children"].as_array().ok_or("E_SHAPE: decoded source node children")?;
        supplied=supplied.checked_add(children.len()).filter(|n|*n<=nodes.len()).ok_or("E_TOPOLOGY: complete exact active node path extent")?;
        for child in children{stack.push((cap(child)?,world));}
    }
    Ok(actual)
}

/// A UV-less original can teach geometry independently of texture. If
/// any actual material map is referenced but its chart is unavailable,
/// do not teach the surface as an apparently untextured source.
pub(super) fn no_material_maps(decoded:&Value,material:&Value)->bool{
    fn map_present(v:&Value)->bool{
        match v{
            Value::Object(m)=>m.iter().any(|(key,value)|key!="extras"&&((key.ends_with("Texture")&&!value.is_null())||map_present(value))),
            Value::Array(a)=>a.iter().any(map_present),_=>false,
        }
    }
    if material.is_null(){return true;}
    material.as_u64().and_then(|i|decoded["document"]["materials"].get(i as usize)).is_some_and(|m|m.is_object()&&!map_present(m))
}
pub(crate) struct AssemblyPart{pub node:usize,pub primitive:usize,pub faces:usize,pub reflected:bool}
pub(crate) struct AssemblyRoster{pub worlds:Vec<Option<M4>>,pub parts:Vec<AssemblyPart>}
/// One common actual world traversal for all static assembly parts. Each
/// eligible primitive keeps its original node instance and face ordinal.
/// Other source domains use their existing accessor/rig/morph teachers.
pub(crate) fn assembly_roster(decoded:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<AssemblyRoster>>{
    let worlds=source_scene(decoded,cap(&policy["maximumNodes"])?,b,c)?;
    let nodes=decoded["nodes"].as_array().ok_or("E_SHAPE: actual source assembly nodes")?;
    let mut meshes=BTreeMap::<usize,Vec<&Value>>::new();
    for part in decoded["parts"].as_array().ok_or("E_SHAPE: original assembly primitives")?{
        b.charge(8,c)?;b.reserve(96)?;meshes.entry(cap(&part["mesh"])?).or_default().push(part);
    }
    let mut parts=Vec::new();
    for (node,matrix)in worlds.iter().enumerate(){let Some(matrix)=matrix else{continue;};
        let source=&nodes[node];if source["mesh"].is_null(){continue;}
        if !source["skin"].is_null()||!source["weights"].is_null(){return Ok(None);}
        let mesh=cap(&source["mesh"])?;
        let Some(primitives)=meshes.get(&mesh)else{return Ok(None);};
        let axes=matrix.map(|v|[v[0],v[1],v[2]]);
        let determinant=dot(axes[0],cross(axes[1],axes[2]));
        if !determinant.is_finite()||determinant==0.{return Ok(None);}
        for part in primitives{
            b.charge(32,c)?;
            if part["mode"]!="Triangles"||!part["morphWeights"].is_null()||part["morphTargets"].as_array().is_none_or(|v|!v.is_empty()){return Ok(None);}
            let positions=part["vertices"].as_array().ok_or("E_SHAPE: original assembly vertices")?;
            if !(part["uv"].as_array().is_some_and(|v|v.len()==positions.len())||
                part["uv"].is_null()&&no_material_maps(decoded,&part["material"])){return Ok(None);}
            let extent=part["indices"].as_array().map_or(positions.len(),Vec::len);
            if extent==0||extent%3!=0{return Ok(None);}
            b.reserve(64)?;parts.push(AssemblyPart{node,primitive:cap(&part["primitive"])?,faces:extent/3,reflected:determinant<0.});
        }
    }
    Ok((parts.len()>1).then_some(AssemblyRoster{worlds,parts}))
}
/// A shared bind palette and actual common mesh bind chart are required.
/// Never attach a distinct original skin or differently transformed mesh
/// to a guessed shared rig. Original other domains remain available.
pub(crate) fn articulated_roster(decoded:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<AssemblyRoster>>{
    let worlds=source_scene(decoded,cap(&policy["maximumNodes"])?,b,c)?;
    let nodes=decoded["nodes"].as_array().ok_or("E_SHAPE: actual articulated source nodes")?;
    let mut meshes=BTreeMap::<usize,Vec<&Value>>::new();
    for part in decoded["parts"].as_array().ok_or("E_SHAPE: original articulated primitives")?{
        b.charge(8,c)?;b.reserve(96)?;meshes.entry(cap(&part["mesh"])?).or_default().push(part);
    }
    let mut parts=Vec::new();let mut shared_skin=None;let mut shared_matrix=None;
    for (node,matrix)in worlds.iter().enumerate(){let Some(matrix)=matrix else{continue};let source=&nodes[node];if source["mesh"].is_null(){continue;}
        let Some(skin)=source["skin"].as_u64()else{return Ok(None)};
        if shared_skin.is_some_and(|v|v!=skin)||shared_matrix.is_some_and(|v|v!=*matrix)||!source["weights"].is_null(){return Ok(None);}
        shared_skin=Some(skin);shared_matrix=Some(*matrix);
        let mesh=cap(&source["mesh"])?;let Some(primitives)=meshes.get(&mesh)else{return Ok(None);};
        for part in primitives{
            b.charge(32,c)?;
            if part["mode"]!="Triangles"||!part["morphWeights"].is_null()||part["morphTargets"].as_array().is_none_or(|v|!v.is_empty()){
                return Ok(None);}
            let positions=part["vertices"].as_array().ok_or("E_SHAPE: actual articulated vertex accessor")?;
            if !(part["uv"].as_array().is_some_and(|v|v.len()==positions.len())||part["uv"].is_null()&&no_material_maps(decoded,&part["material"])){
                return Ok(None);}
            let extent=part["indices"].as_array().map_or(positions.len(),Vec::len);
            if extent==0||extent%3!=0{return Ok(None);}
            b.reserve(64)?;parts.push(AssemblyPart{node,primitive:cap(&part["primitive"])?,faces:extent/3,reflected:false});
        }
    }
    Ok((parts.len()>1).then_some(AssemblyRoster{worlds,parts}))
}
/// Large original skins need not fit the active numerical palette. Study an
/// actual local face window together with every positively weighted joint
/// and its real skin ancestors, retaining complete weights and ancestry.
fn compact_skin_face_count(part:&Value,skin:&Value,nodes:&[Value],first:usize,maximum_faces:usize,
                           capacity:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let palette=skin["joints"].as_array().ok_or("E_EVIDENCE: original rig joint roster")?;
    let joint_nodes=palette.iter().map(cap).collect::<Result<std::collections::BTreeSet<_>>>()?;
    let mut parents=BTreeMap::<usize,usize>::new();
    b.reserve((nodes.len() as u64).checked_mul(96).ok_or("E_LIMIT: compact original rig parent workspace")?)?;
    for (i,node) in nodes.iter().enumerate(){for child in node["children"].as_array().ok_or("E_SHAPE: original rig source children")?{
        b.charge(4,c)?;let id=cap(child)?;
        if id>=nodes.len()||parents.insert(id,i).is_some(){return Err("E_TOPOLOGY: original rig source parent".into());}
    }}
    let indices=part["indices"].as_array();
    let sets=part["jointSets"].as_object().ok_or("E_EVIDENCE: original rig index accessors")?;
    let weights=part["weightSets"].as_object().ok_or("E_EVIDENCE: original rig weight accessors")?;
    if sets.is_empty()||!sets.keys().eq(weights.keys()){return Err("E_EVIDENCE: original rig palette accessors disagree".into());}
    let mut closure=BTreeMap::<usize,std::collections::BTreeSet<usize>>::new();
    let mut chosen=std::collections::BTreeSet::<usize>::new();
    let mut count=0usize;
    for face in first..first.checked_add(maximum_faces).ok_or("E_LIMIT: local rig face window")?{
        let mut next=chosen.clone();
        for corner in 0..3{
            let at=face.checked_mul(3).and_then(|v|v.checked_add(corner)).ok_or("E_LIMIT: original local rig face incidence")?;
            let vertex=if let Some(row)=indices{cap(row.get(at).ok_or("E_SCOPE: original local rig face index")?)?}else{at};
            let mut total=0f64;
            for (name,rows) in sets{
                let ids=rows[vertex].as_array().ok_or("E_EVIDENCE: original rig joint index row")?;
                let masses=weights[name][vertex].as_array().filter(|v|v.len()==ids.len()).ok_or("E_EVIDENCE: original rig weight row")?;
                for (id,mass) in ids.iter().zip(masses){
                    b.charge(16,c)?;
                    let mass=mass.as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_EVIDENCE: original rig weight value")?;
                    total+=mass;if mass==0.{continue;}
                    let node=cap(palette.get(cap(id)?).ok_or("E_EVIDENCE: original rig index outside palette")?)?;
                    if !closure.contains_key(&node){
                        let mut ancestry=std::collections::BTreeSet::from([node]);
                        let mut traversed=std::collections::BTreeSet::from([node]);let mut current=node;
                        while let Some(&parent)=parents.get(&current){
                            b.charge(8,c)?;
                            if !traversed.insert(parent){return Err("E_TOPOLOGY: original rig ancestor cycle".into());}
                            if joint_nodes.contains(&parent){ancestry.insert(parent);}
                            current=parent;
                            if ancestry.len()>capacity{break;}
                        }
                        b.reserve((ancestry.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual compact joint ancestry")?)?;
                        closure.insert(node,ancestry);
                    }
                    next.extend(closure[&node].iter().copied());
                }
            }
            if (total-1.).abs()>0.001{return Err("E_EVIDENCE: original skin weights do not establish normalized support".into());}
        }
        if next.len()>capacity{break;}
        chosen=next;count+=1;
    }
    if count==0{return Err("E_EVIDENCE: actual original rig ancestor palette cannot fit one complete face".into());}
    Ok(count)
}

/// Choose a repeatable, complete face window from a genuine decoded model.
/// The original active nodes and primitive topology supply the selection.
/// No manual mesh annotation, invented geometry or incomplete face is used.
fn automatic_patch(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,u64,u64)>{
    b.with_live_scope(|b|{
        if decoded["sourceSha256"].as_str().is_none_or(|v|v.len()!=64){return Err("E_EVIDENCE: actual pinned original geometry".into());}
        let (nv,nf,nn)=(cap(&policy["maximumVertices"])?,cap(&policy["maximumFaces"])?,cap(&policy["maximumNodes"])?);
        if nv<3||nf==0||nn==0||nv>16_777_216{return Err("E_LIMIT: actual spatial patch shape".into());}
        let requested=selection["window"].as_u64().ok_or("E_TYPE: automatic geometry source window")?;
        let role=selection["role"].as_str().unwrap_or("all");
        if !matches!(role,"all"|"rigged"|"static-uv"|"surface-uv"|"surface-geometry"|"surface-morph"){return Err("E_TYPE: signed geometry curriculum role".into());}
        let active=source_scene(decoded,nn,b,c)?;
        let nodes=decoded["nodes"].as_array().ok_or("E_SHAPE: decoded active source nodes")?;
        let parts=decoded["parts"].as_array().ok_or("E_SHAPE: decoded actual mesh primitives")?;
        b.reserve((nv as u64).checked_mul(96).and_then(|n|n.checked_add((parts.len() as u64).checked_mul(96)?))
            .ok_or("E_LIMIT: automatic geometry window scratch")?)?;
        let mut meshes=BTreeMap::<usize,Vec<&Value>>::new();
        for part in parts{
            b.charge(8,c)?;
            if part["mode"]=="Triangles" {meshes.entry(cap(&part["mesh"])?).or_default().push(part);}
        }
        // A span of at most floor(maxVertices/3) faces fits the signed
        // vertex capacity even when no vertices are shared. Counting spans
        // from actual accessor lengths is O(active primitives), not an entire
        // mesh traversal for each optimizer visit. The selected span is
        // subsequently decoded and checked with exact face incidence.
        let span=nf.min(nv/3);
        let mut frontier=Vec::<(u64,u64,usize,usize,usize,&str,usize,bool)>::new();
        let mut count=0u64;let mut compact_count=0u64;
        let mut oversized=Vec::<(u64,u64,usize,usize,usize,&str,usize,bool)>::new();
        for (node_id,matrix) in active.iter().enumerate(){
            b.charge(4,c)?;
            if matrix.is_none()||nodes[node_id]["mesh"].is_null(){continue;}
            let mesh=cap(&nodes[node_id]["mesh"])?;
            let Some(primitives)=meshes.get(&mesh) else{continue};
            for part in primitives{
                b.charge(16,c)?;
                let positions=part["vertices"].as_array().ok_or("E_SHAPE: original geometry positions")?;
                let extent=part["indices"].as_array().map_or(positions.len(),Vec::len);
                if extent%3!=0{return Err("E_SHAPE: original triangle incidence".into());}
                let faces=extent/3;
                if faces==0{continue;}
                let static_geometry=nodes[node_id]["skin"].is_null()&&nodes[node_id]["weights"].is_null()
                    &&part["morphWeights"].is_null()&&part["morphTargets"].as_array().is_some_and(Vec::is_empty);
                let uv=part["uv"].as_array().is_some_and(|v|v.len()==positions.len());
                if role=="static-uv"&&(!static_geometry||!uv){continue;}
                let mut actual_span=span;
                let mut actual_morph=false;
                if role=="surface-morph"{
                    let Some(extent)=crate::owned_spatial_corpus_surface::morph::extent(part,&nodes[node_id])else{continue;};
                    actual_morph=extent.targets>0;
                    if actual_morph{
                        let tokens=cap(&policy["maximumSurfaceTokenBytes"])?;
                        let Some(selected)=crate::owned_spatial_corpus_surface::morph::face_span(extent,tokens,span)else{continue;};
                        actual_span=selected;
                    }
                }
                if matches!(role,"surface-uv"|"surface-geometry"|"surface-morph"){
                    if !uv&&(role=="surface-uv"||!part["uv"].is_null()||!no_material_maps(decoded,&part["material"])){continue;}
                    // Direct bind teaching needs an actual skin and exact
                    // original bind matrices. Corrective morph targets have
                    // a separate source role until the editable surface
                    // sequence can preserve their full independent basis.
                    if !static_geometry&&!(role=="surface-morph"&&actual_morph&&nodes[node_id]["skin"].is_null()){
                        let Some(skin)=nodes[node_id]["skin"].as_u64().and_then(|i|decoded["skins"].get(i as usize))else{continue;};
                        if skin["inverseBindMatrices"].as_array().is_none_or(|v|v.is_empty())||
                            (!actual_morph&&part["morphTargets"].as_array().is_none_or(|v|!v.is_empty())){continue;}
                        let (Some(joint_sets),Some(weight_sets))=(part["jointSets"].as_object(),part["weightSets"].as_object())else{continue;};
                        if joint_sets.is_empty()||!joint_sets.keys().eq(weight_sets.keys())||
                            joint_sets.values().chain(weight_sets.values()).any(|v|v.as_array().is_none_or(|a|a.len()!=positions.len())){continue;}
                    }
                }
                let mut compact=false;
                if role=="rigged"{
                    let Some(skin)=nodes[node_id]["skin"].as_u64().and_then(|i|decoded["skins"].get(i as usize)) else{continue};
                    let maximum=cap(&policy["maximumJoints"])?;
                    let Some(joints)=skin["joints"].as_array().filter(|v|v.len()>=2) else{continue};
                    compact=joints.len()>maximum;
                    if compact&&skin["inverseBindMatrices"].as_array().is_none_or(|v|v.len()!=joints.len()){continue;}
                    let ids=joints.iter().map(cap).collect::<Result<std::collections::BTreeSet<_>>>()?;
                    if ids.len()!=joints.len()||ids.iter().any(|id|*id>=nodes.len()){return Err("E_INTEGRITY: original rig roster".into());}
                    if !uv||!part["normals"].as_array().is_some_and(|v|v.len()==positions.len())||
                        !ids.iter().any(|id|nodes[*id]["children"].as_array().is_some_and(|children|children.iter().any(|v|v.as_u64().is_some_and(|n|ids.contains(&(n as usize)))))){continue;}
                    let (Some(joint_sets),Some(weight_sets))=(part["jointSets"].as_object(),part["weightSets"].as_object()) else{continue};
                    if joint_sets.is_empty()||!joint_sets.keys().eq(weight_sets.keys())||joint_sets.values().chain(weight_sets.values()).any(|v|v.as_array().is_none_or(|a|a.len()!=positions.len())){continue;}
                }
                // Oversized palettes use every original face as a possible
                // start. An overlapping complete local window then grows as
                // far as its actual positive palette permits. This avoids
                // dropping the suffix of a large partition after compaction.
                let windows=u64::try_from(if compact{faces}else{faces.div_ceil(actual_span)})?;
                // Preserve previously eligible ordinary rig selection
                // exactly. If no conventional patch could be admitted,
                // open the formerly excluded oversized palette curriculum.
                let cursor=if compact{&mut compact_count}else{&mut count};
                let past=cursor.checked_add(windows).ok_or("E_LIMIT: original spatial windows")?;
                let frame=if static_geometry{"original-active-world-metres"}else{"original-accessor"};
                b.reserve(128)?;
                let target=if compact{&mut oversized}else{&mut frontier};
                target.push((*cursor,past,node_id,cap(&part["primitive"])?,faces,frame,actual_span,compact));
                *cursor=past;
            }
        }
        if count==0&&compact_count>0{frontier=oversized;count=compact_count;}
        if count==0{return Err(format!("E_EVIDENCE: original model has no active geometry window for {role}").into());}
        let index=requested%count;
        let found=frontier.iter().find(|r|r.0<=index&&index<r.1).ok_or("E_INTERNAL: original geometry window")?;
        let first=usize::try_from(index-found.0)?.checked_mul(if found.7{1}else{found.6}).ok_or("E_LIMIT: original face window offset")?;
        let mut amount=found.6.min(found.4-first);
        if found.7{
            let mesh=cap(&nodes[found.2]["mesh"])?;
            let part=meshes[&mesh].iter().find(|row|row["primitive"].as_u64()==Some(found.3 as u64))
                .ok_or("E_INTEGRITY: exact compact original rig primitive")?;
            let skin=&decoded["skins"][cap(&nodes[found.2]["skin"])?];
            amount=compact_skin_face_count(part,skin,nodes,first,amount,cap(&policy["maximumJoints"])?,b,c)?;
        }
        Ok((json!({"schema":"asterion.original-spatial-patch/1","node":found.2,
            "primitive":found.3,"firstFace":first,"faceCount":amount,"frame":found.5}),count,index))
    })
}

pub(crate) fn extract(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    extract_with_worlds(decoded,selection,policy,None,b,c)
}
pub(crate) fn extract_with_worlds(decoded:&Value,selection:&Value,policy:&Value,worlds:Option<&[Option<M4>]>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if selection["schema"]=="asterion.original-spatial-patch-auto/1"{
        let (selected,count,index)=automatic_patch(decoded,selection,policy,b,c)?;
        let mut result=extract(decoded,&selected,policy,b,c)?;
        result["source"]["automaticWindow"]=json!({"requested":selection["window"],"index":index,"count":count,
            "allActiveTriangleFacesPartitioned":selection["role"].as_str().unwrap_or("all")=="all","curriculumRole":selection["role"].as_str().unwrap_or("all"),"selected":selected});
        return Ok(result);
    }
    b.with_live_scope(|b|{
        if selection["schema"]!="asterion.original-spatial-patch/1"||decoded["sourceSha256"].as_str().is_none_or(|v|v.len()!=64){
            return Err("E_EVIDENCE: actual pinned original geometry patch selection".into());
        }
        let (nv,nf,nn)=(cap(&policy["maximumVertices"])?,cap(&policy["maximumFaces"])?,cap(&policy["maximumNodes"])?);
        if nv<3||nf==0||nn==0||nv>16_777_216{return Err("E_LIMIT: actual spatial patch tensor and exact index extents".into());}
        let (node_no,part_no,first,count)=(cap(&selection["node"])?,cap(&selection["primitive"])?,
            cap(&selection["firstFace"])?,cap(&selection["faceCount"])?);
        if count==0||count>nf{return Err("E_LIMIT: selected full genuine face window exceeds prepared shape".into());}
        let world=if let Some(worlds)=worlds{
            if worlds.len()!=decoded["nodes"].as_array().ok_or("E_SHAPE: actual original node roster")?.len()||worlds.len()>nn{
                return Err("E_BINDING: shared original assembly world roster".into());
            }
            worlds.get(node_no).copied().flatten()
        }else{source_scene(decoded,nn,b,c)?.get(node_no).copied().flatten()}
            .ok_or("E_EVIDENCE: selected geometry is not active in the actual primary GLB scene")?;
        let node=&decoded["nodes"][node_no];let mesh=cap(&node["mesh"])?;
        let parts=decoded["parts"].as_array().ok_or("E_SHAPE: decoded original GLB primitives")?;
        b.charge(u64::try_from(parts.len())?.saturating_mul(8),c)?;
        let mut candidates=parts.iter().filter(|p|p["primitive"].as_u64()==Some(part_no as u64)&&p["mesh"].as_u64()==Some(mesh as u64));
        let part=candidates.next().filter(|p|p["mode"]=="Triangles").ok_or("E_EVIDENCE: actual original indexed triangle primitive")?;
        if candidates.next().is_some(){return Err("E_EVIDENCE: ambiguous original primitive selection".into());}
        let positions=part["vertices"].as_array().ok_or("E_SHAPE: decoded original positions")?;
        let vectors=part["normals"].as_array();let tex=part["uv"].as_array();
        let indices=part["indices"].as_array();
        let source_size=indices.map_or(positions.len(),Vec::len);
        let mode=selection["frame"].as_str().ok_or("E_SCOPE: selected geometry acquisition frame")?;
        let world_metric=match mode{
            "original-accessor"=>false,
            "original-active-world-metres"=>{
                if !node["skin"].is_null()||!node["weights"].is_null()||!part["morphWeights"].is_null()||part["morphTargets"].as_array().is_none_or(|v|!v.is_empty()){
                    return Err("E_SCOPE: active metric acquisition cannot mislabel a raw bind accessor as a solved deformed pose".into());
                }
                true
            },
            _=>return Err("E_SCOPE: actual original world or accessor frame is required".into()),
        };
        let end=first.checked_add(count).filter(|n|*n<=source_size/3).ok_or("E_SCOPE: complete selected actual original face span")?;
        if source_size%3!=0||vectors.is_some_and(|v|v.len()!=positions.len())||tex.is_some_and(|v|v.len()!=positions.len()){
            return Err("E_SHAPE: exact original attribute and face incidence".into());
        }
        b.reserve(u64::try_from(nv)?.checked_mul(2560).and_then(|x|x.checked_add(u64::try_from(nf).ok()?.checked_mul(1280)?))
            .ok_or("E_LIMIT: actual spatial tensor, provenance and source incidence buffers")?)?;
        let mut mapped=BTreeMap::new();let mut original=Vec::new();
        let mut vertices=vec![0f32;3*nv];let mut normals=vec![0f32;3*nv];let mut uv=vec![0f32;2*nv];let mut raw_positions=Vec::<V3>::new();
        let mut faces=vec![-100i64;3*nf];let mut vertex_mask=vec![0f32;nv];let mut normal_mask=vec![0f32;nv];
        let mut texture_mask=vec![0f32;nv];let mut face_mask=vec![0f32;nf];let mut area=vec![0f32;nf];
        for (f,face) in (first..end).enumerate(){
            b.charge(224,c)?;
            let mut selected=[0usize;3];
            for k in 0..3{
                let location=3*face+k;
                let id=indices.map_or(Ok(location),|v|cap(&v[location]))?;
                let ordinal=if let Some(&v)=mapped.get(&id){v}else{
                    let ordinal=mapped.len();
                    if ordinal>=nv{return Err("E_LIMIT: actual complete face window cannot fit its requested vertex capacity".into());}
                    let p=row::<3>(positions.get(id).ok_or("E_BINDING: actual original face index escapes its accessor")?)?;
                    let p=if world_metric{point(world,p)}else{p};
                    raw_positions.push(p);
                    for i in 0..3{vertices[3*ordinal+i]=portable(p[i])?;}
                    vertex_mask[ordinal]=1.;
                    if let Some(v)=vectors{
                        let p=row::<3>(&v[id])?;let p=if world_metric{normal(world,p)?}else{p};
                        for i in 0..3{normals[3*ordinal+i]=portable(p[i])?;}
                        normal_mask[ordinal]=1.;
                    }
                    if let Some(values)=tex{
                        let sampled=row::<2>(&values[id])?;
                        for i in 0..2{uv[2*ordinal+i]=portable(sampled[i])?;}
                        texture_mask[ordinal]=1.;
                    }
                    mapped.insert(id,ordinal);original.push(id);ordinal
                };
                selected[k]=ordinal;faces[3*f+k]=i64::try_from(ordinal)?;
            }
            let [a,z,q]=selected.map(|i|raw_positions[i]);
            let resolved=norm(cross(sub(z,a),sub(q,a)))*0.5;
            if resolved <= 0.||!resolved.is_finite(){
                return Err("E_EVIDENCE: original face geometry is degenerate; choose an actual supported training observation".into());
            }
            area[f]=portable(resolved)?;face_mask[f]=1.;
        }
        let tensor=|shape:&[usize],values:Vec<f32>|json!({"shape":shape,"dtype":"f32","values":values});
        let data=json!({"positions":tensor(&[1,nv,3],vertices),"normals":tensor(&[1,nv,3],normals),
            "texcoords":tensor(&[1,nv,2],uv),"topology":{"shape":[1,nf,3],"dtype":"int64","values":faces},
            "faceArea":tensor(&[1,nf],area),"positionValid":tensor(&[1,nv],vertex_mask),"normalValid":tensor(&[1,nv],normal_mask),
            "texcoordValid":tensor(&[1,nv],texture_mask),"faceValid":tensor(&[1,nf],face_mask)});
        Ok(json!({"fields":data,"source":{"originalSha256":decoded["sourceSha256"],"node":node_no,"primitive":part_no,
            "firstOriginalFace":first,"pastLastOriginalFace":end,"originalVertexOrdinals":original,
            "frame":mode,"observedSourceMaterial":part["material"],"valuesPaddedOnlyUnderInvalidMask":true,
            "actualOriginalSkinPresent":!node["skin"].is_null(),"activeSourceNotReconstructed":true,"claimsCanonicalTruth":false}}))
    }).and_then(|out|{
        let size=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size)?;b.charge(size.div_ceil(16)+1,c)?;Ok(out)
    })
}

pub(crate) fn original_animation(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        if selection["schema"]!="asterion.original-spatial-key-windows/1"
            ||decoded["sourceSha256"].as_str().is_none_or(|v|v.len()!=64){
            return Err("E_EVIDENCE: actual pinned original conventional key observations".into());
        }
        let (nc,nk,nv,nn)=(cap(&policy["maximumChannels"])?,cap(&policy["maximumKeys"])?,
            cap(&policy["maximumWidth"])?,cap(&policy["maximumNodes"])?);
        if [nc,nk,nv,nn].contains(&0){return Err("E_LIMIT: actual signed temporal tensor dimensions".into());}
        let clock_extent=nc.checked_mul(nk).ok_or("E_LIMIT: original authored clocks")?;
        let amount=clock_extent.checked_mul(nv).ok_or("E_LIMIT: actual selected temporal channels and samples")?;
        let samples=selection["windows"].as_array().filter(|v|!v.is_empty()&&v.len()<=nc)
            .ok_or("E_EVIDENCE: actual original spatial key window selections")?;
        let clip=cap(&selection["clip"])?;
        let clips=decoded["animations"].as_array().ok_or("E_SHAPE: decoded actual conventional clips")?;
        b.charge(u64::try_from(clips.len())?.saturating_mul(16),c)?;
        let mut named=clips.iter().filter(|v|v["index"].as_u64()==Some(clip as u64));
        let animation=named.next().ok_or("E_SCOPE: the actual original conventional clip is absent")?;
        if named.next().is_some(){return Err("E_EVIDENCE: original authored clip identity is ambiguous".into());}
        let observed=animation["channels"].as_array().ok_or("E_EVIDENCE: actual original transform or morph tracks are absent")?;
        let active=source_scene(decoded,nn,b,c)?;
        let held=u64::try_from(amount)?.checked_mul(384).and_then(|n|n.checked_add(u64::try_from(clock_extent).ok()?.checked_mul(256)?))
            .and_then(|n|n.checked_add(u64::try_from(nc).ok()?.checked_mul(8192)?))
            .ok_or("E_LIMIT: exact temporal source projections, masks and associated samples")?;
        b.reserve(held)?;
        let phases=interpolation::requested(&selection["sampleTimes"],nk,b,c)?;
        let per_phase=if phases.is_empty(){0}else{amount};
        b.reserve(u64::try_from(per_phase)?.checked_mul(192).ok_or("E_LIMIT: requested actual phase observation output buffers")?)?;
        let (mut phase_values,mut phase_in,mut phase_out)=(vec![0f32;per_phase],vec![0f32;per_phase],vec![0f32;per_phase]);
        let (mut phase_valid,mut phase_in_valid,mut phase_out_valid)=(vec![0f32;per_phase],vec![0f32;per_phase],vec![0f32;per_phase]);
        let mut times=vec![0f32;clock_extent];
        let (mut value,mut in_rate,mut out_rate,mut value_valid,mut tangent_valid)=(vec![0f32;amount],vec![0f32;amount],
            vec![0f32;amount],vec![0f32;amount],vec![0f32;amount]);
        let mut clock_valid=vec![0f32;clock_extent];let mut path=vec![-100i64;nc];let mut interpolation=vec![-100i64;nc];
        let mut provenance=Vec::with_capacity(samples.len());let mut seen=std::collections::BTreeSet::new();
        for (i,pin) in samples.iter().enumerate(){
            let node=cap(&pin["node"])?;
            if active.get(node).is_none_or(Option::is_none){return Err("E_EVIDENCE: selected original animation target is not an active scene node".into());}
            let selector=pin["path"].as_str().ok_or("E_EVIDENCE: exact original local animation property")?;
            let key=match selector{"translation"=>0,"rotation"=>1,"scale"=>2,"weights"=>3,
                _=>return Err("E_SCOPE: actual core authored GLB motion lane selection".into())};
            if !seen.insert((node,key)){return Err("E_SCOPE: duplicate selected original temporal lane".into());}
            b.charge(u64::try_from(observed.len())?.saturating_mul(16).saturating_add(64),c)?;
            let mut rows=observed.iter().filter(|row|row["target"]["node"].as_u64()==Some(node as u64)&&row["target"]["path"]==selector);
            let row=rows.next().ok_or("E_EVIDENCE: actual named original animation samples are absent")?;
            if rows.next().is_some(){return Err("E_EVIDENCE: multiple original curves compete for the same selected lane".into());}
            let width=cap(&row["sampleWidth"])?;
            if width==0||width>nv||key<3&&width!=(if key==1{4}else{3}){
                return Err("E_LIMIT: exact original curve width exceeds its authored tensor shape".into());
            }
            let clocks=row["times"].as_array().ok_or("E_CLOCK: original authored keys")?;
            let values=row["samples"].as_array().ok_or("E_SHAPE: original authored sample rows")?;
            let from=cap(&pin["firstKey"])?;let take=cap(&pin["keyCount"])?;
            let end=from.checked_add(take).filter(|n|take>0&&take<=nk&&*n<=clocks.len())
                .ok_or("E_SCOPE: actual contiguous original key window exceeds its grant")?;
            let scheme=match row["interpolation"].as_str(){
                Some("STEP")=>0,Some("LINEAR")=>1,Some("CUBICSPLINE")=>2,
                _=>return Err("E_EVIDENCE: actual conventional interpolation type".into()),
            };
            let lanes=if scheme==2{3}else{1};
            if clocks.len().checked_mul(lanes)!=Some(values.len()){
                return Err("E_SHAPE: accessors must retain their exact authored key/tangent incidence".into());
            }
            path[i]=key;interpolation[i]=scheme;
            let mut previous=None;
            for (relative,k) in (from..end).enumerate(){
                b.charge(u64::try_from(width)?.saturating_mul(96).saturating_add(64),c)?;
                let t=portable(finite(&clocks[k])?)?;
                if t<0.||previous.is_some_and(|earlier|t<=earlier){return Err("E_CLOCK: actual source key times are not strictly increasing".into());}
                previous=Some(t);times[i*nk+relative]=t;clock_valid[i*nk+relative]=1.;
                let first=k*lanes;
                let scalar=|ordinal:usize,channel:usize|->Result<f32>{
                    let selected=values[ordinal].as_array().filter(|x|x.len()==width)
                        .ok_or("E_SHAPE: actual conventional sample vector width")?;
                    portable(finite(&selected[channel])?)
                };
                for j in 0..width{
                    let dest=(i*nk+relative)*nv+j;
                    value[dest]=scalar(if scheme==2{first+1}else{first},j)?;
                    value_valid[dest]=1.;
                    if scheme==2{in_rate[dest]=scalar(first,j)?;out_rate[dest]=scalar(first+2,j)?;tangent_valid[dest]=1.;}
                }
            }
            for (phase_index,&time) in phases.iter().enumerate(){
                if let Some(observation)=interpolation::sample(clocks,values,from,end,time,width,scheme,key==1,b,c)?{
                    for j in 0..width{
                        let index=(i*nk+phase_index)*nv+j;
                        phase_values[index]=portable(observation.value[j])?;phase_valid[index]=1.;
                        if let Some(v)=&observation.incoming{phase_in[index]=portable(v[j])?;phase_in_valid[index]=1.;}
                        if let Some(v)=&observation.outgoing{phase_out[index]=portable(v[j])?;phase_out_valid[index]=1.;}
                    }
                }
            }
            provenance.push(json!({"node":node,"property":selector,"firstOriginalKey":from,
                "pastLastOriginalKey":end,"originalInterpolation":row["interpolation"],"originalPropertyWidth":width}));
        }
        let tensor=|shape:&[usize],values:Vec<f32>|json!({"shape":shape,"dtype":"f32","values":values});
        let shape=[1,nc,nk,nv];let clocks=[1,nc,nk];
        let mut result=json!({"fields":{"timeSeconds":tensor(&clocks,times),"values":tensor(&shape,value),
            "incomingTangents":tensor(&shape,in_rate),"outgoingTangents":tensor(&shape,out_rate),
            "tangentValid":tensor(&shape,tangent_valid),"valueValid":tensor(&shape,value_valid),
            "clockValid":tensor(&clocks,clock_valid),"property":{"dtype":"int64","shape":[1,nc],"values":path},
            "interpolation":{"dtype":"int64","shape":[1,nc],"values":interpolation}},
            "source":{"originalSha256":decoded["sourceSha256"],"actualClip":clip,"windows":provenance,
                "coordinateFrame":"original authored node-local transform or morph accessor",
                "valuesPaddedOnlyUnderInvalidMask":true,"didNotInventTemporalSamples":true,"claimsCanonicalTruth":false}});
        if !phases.is_empty(){
            let mut phase_seconds=vec![0f32;nk];let mut sample_valid=vec![0f32;nk];
            for (i,clock) in phases.iter().enumerate(){
                phase_seconds[i]=portable(clock.numerator as f64/clock.denominator as f64)?;sample_valid[i]=1.;
            }
            let fields=result["fields"].as_object_mut().ok_or("E_INVARIANT: prepared native motion fields")?;
            for (name,data) in [("phaseSeconds",tensor(&[1,nk],phase_seconds)),("phaseClockValid",tensor(&[1,nk],sample_valid)),
                ("phaseValues",tensor(&shape,phase_values)),("phaseValueValid",tensor(&shape,phase_valid)),
                ("phaseIncomingRates",tensor(&shape,phase_in)),("phaseIncomingValid",tensor(&shape,phase_in_valid)),
                ("phaseOutgoingRates",tensor(&shape,phase_out)),("phaseOutgoingValid",tensor(&shape,phase_out_valid))]{
                fields.insert(name.into(),data);
            }
            result["source"]["phaseTimes"]=json!(phases);
            result["source"]["phaseSamplingProvenance"]=json!("derived from original authored channel interpolation and one-sided rates, not independent captured frames");
        }
        Ok(result)
    }).and_then(|out|{
        let size=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size)?;b.charge(size.div_ceil(16)+1,c)?;Ok(out)
    })
}

#[cfg(test)]
mod authored_fixture{
    use super::*;
    #[test]
    fn original_core_motion_preserves_cubic_tangents_and_step_validity_as_different_facts(){
        let decoded=json!({"sourceSha256":"a".repeat(64),"document":{"scenes":[{"nodes":[0]}]},
            "nodes":[{"index":0,"matrixLayout":"column-major","children":[],
                      "matrix":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]}],
            "animations":[{"index":0,"channels":[
                {"target":{"node":0,"path":"translation"},"times":[0.,1.],
                 "interpolation":"CUBICSPLINE","sampleWidth":3,
                 "samples":[[0.,0.,0.],[0.,0.,0.],[1.,0.,0.],[2.,0.,0.],[1.,0.,0.],[0.,0.,0.]]},
                {"target":{"node":0,"path":"scale"},"times":[0.,1.],
                 "interpolation":"STEP","sampleWidth":3,"samples":[[1.,1.,1.],[2.,2.,2.]]}]}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let selected=json!({"schema":"asterion.original-spatial-key-windows/1","clip":0,
            "sampleTimes":[{"numerator":1,"denominator":2},{"numerator":1,"denominator":1}],
            "windows":[{"node":0,"path":"translation","firstKey":0,"keyCount":2},
                       {"node":0,"path":"scale","firstKey":1,"keyCount":1}]});
        let policy=json!({"maximumChannels":2,"maximumKeys":2,"maximumWidth":3,"maximumNodes":8});
        let out=original_animation(&decoded,&selected,&policy,&mut b,&c).unwrap();
        assert_eq!(out["fields"]["incomingTangents"]["values"],json!([0.,0.,0.,2.,0.,0.,0.,0.,0.,0.,0.,0.]));
        assert_eq!(out["fields"]["tangentValid"]["values"],json!([1.,1.,1.,1.,1.,1.,0.,0.,0.,0.,0.,0.]));
        assert_eq!(out["fields"]["clockValid"]["values"],json!([1.,1.,1.,0.]));
        assert_eq!(out["fields"]["interpolation"]["values"],json!([2,0]));
        assert_eq!(out["source"]["didNotInventTemporalSamples"],true);
        assert_eq!(out["fields"]["phaseValues"]["values"][0],json!(0.375));
        assert_eq!(out["fields"]["phaseIncomingRates"]["values"][0],json!(0.75));
        assert_eq!(out["fields"]["phaseIncomingRates"]["values"][3],json!(2.0));
        assert_eq!(out["fields"]["phaseOutgoingValid"]["values"][3],json!(0.0));
        assert_eq!(out["fields"]["phaseValueValid"]["values"][6],json!(0.0));
        assert_eq!(out["source"]["phaseTimes"][0],json!({"numerator":1,"denominator":2}));
    }
    #[test]
    fn original_glb_children_publish_fixed_tensor_from_measured_accessors_only(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"components":[{
            "id":"a","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":0,
            "nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[1.,0.,0.]}},{
            "id":"b","vertices":[[0.,0.,0.],[0.,2.,0.],[0.,0.,2.]],"triangles":[[0,1,2]],"material":0,
            "parentComponent":"a","nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[0.,2.,0.]}}],
            "joints":[],"materials":[{"id":"neutral","base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":1.}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&c).unwrap();
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let policy=json!({"maximumVertices":4,"maximumFaces":2,"maximumNodes":8});
        let mut selected=json!({"schema":"asterion.original-spatial-patch/1","node":1,"primitive":0,
            "firstFace":0,"faceCount":1,"frame":"original-active-world-metres"});
        let observed=extract(&decoded,&selected,&policy,&mut b,&c).unwrap();
        assert_eq!(observed["source"]["originalSha256"],encoded["sha256"]);
        assert_eq!(observed["fields"]["faceValid"]["values"],json!([1.,0.]));
        assert_eq!(observed["fields"]["topology"]["values"],json!([0,1,2,-100,-100,-100]));
        assert_eq!(observed["fields"]["positions"]["values"],json!([1.,2.,0.,1.,4.,0.,1.,2.,2.,0.,0.,0.]));
        // Actual geometric normals emitted to the original wire are
        // observed accessors, even if the editable source omitted normals.
        assert_eq!(observed["fields"]["normalValid"]["values"],json!([1.,1.,1.,0.]));
        assert_eq!(observed["fields"]["normals"]["values"],json!([1.,0.,0.,1.,0.,0.,1.,0.,0.,0.,0.,0.]));
        assert_eq!(observed["fields"]["faceArea"]["values"],json!([2.,0.]));
        let automatic=extract(&decoded,&json!({"schema":"asterion.original-spatial-patch-auto/1","window":0}),&policy,&mut b,&c).unwrap();
        assert_eq!(automatic["source"]["automaticWindow"]["index"],0);
        assert_eq!(automatic["source"]["automaticWindow"]["count"],2);
        let next=extract(&decoded,&json!({"schema":"asterion.original-spatial-patch-auto/1","window":1}),&policy,&mut b,&c).unwrap();
        assert_eq!(next["fields"],observed["fields"]);
        assert_ne!(next["fields"]["positions"],automatic["fields"]["positions"]);
        let repeat=extract(&decoded,&json!({"schema":"asterion.original-spatial-patch-auto/1","window":2}),&policy,&mut b,&c).unwrap();
        assert_eq!(repeat["fields"],automatic["fields"]);
        selected["faceCount"]=json!(2);
        assert!(extract(&decoded,&selected,&policy,&mut b,&c).is_err());
    }
}
