//! An exact fractional subdivision of an owned topology edge, not a local
//! remesh. Render seams are separate; both incident sides use one geometry ID.
use super::{id,push,rows,topology_edit,vertex};
use crate::{native_geometry::{EdgeFraction,orientation_2d},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Point=[f64;3];
fn exact_u64(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_TYPE: actual immutable topology or UV identity".into())}
fn pair(values:&Value)->Result<[u64;2]>{
    let values=values.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact topology-edge endpoints")?;
    let mut ids=[exact_u64(&values[0])?,exact_u64(&values[1])?];
    if ids[0]==ids[1]{return Err("E_SCOPE: an actual edge has two distinct topology identities".into());}
    ids.sort_unstable();Ok(ids)
}
fn triangle(v:&Value,n:usize)->Result<[usize;3]>{
    let v=v.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual retained triangle incidence")?;
    let ids=[vertex(&v[0],n)?,vertex(&v[1],n)?,vertex(&v[2],n)?];
    if ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]{return Err("E_TOPOLOGY: degenerate retained triangle".into());}
    Ok(ids)
}
fn finite<const N:usize>(v:&Value)->Result<[f64;N]>{
    let v=v.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: exact retained vertex attribute extent")?;
    let mut result=[0.;N];for k in 0..N{result[k]=v[k].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite retained vertex attribute")?;}
    Ok(result)
}
fn split_point(a:Point,z:Point,fraction:EdgeFraction,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let value=fraction.point(a,z,b,c)?.filter(|v|*v!=a&&*v!=z).ok_or("E_UNIDENTIFIED: exact native edge subdivision not representable")?;
    let encode=|p:Point|p.map(|x|f64::from(x as f32));
    let af=encode(a);let zf=encode(z);let mf=encode(value);
    if mf.iter().any(|v|!v.is_finite())||af==mf||zf==mf{return Err("E_UNIDENTIFIED: conventional split edge point collapsed or nonfinite".into());}
    if fraction.point(af,zf,b,c)?!=Some(mf){return Err("E_UNIDENTIFIED: conventional subdivision would change the retained straight field".into());}
    Ok(value)
}
fn blend<const N:usize>(a:[f64;N],z:[f64;N],fraction:EdgeFraction,b:&mut Budget,c:&AtomicBool)->Result<[f64;N]>{
    let mut result=[0.;N];
    for k in 0..N{
        if a[k]==z[k]{result[k]=a[k];continue;}
        let p=fraction.point([a[k],0.,0.],[z[k],0.,0.],b,c)?.ok_or("E_UNIDENTIFIED: exact native affine attribute is unavailable")?;
        let af=f64::from(a[k] as f32);let zf=f64::from(z[k] as f32);let pf=f64::from(p[0]as f32);
        if fraction.point([af,0.,0.],[zf,0.,0.],b,c)?!=Some([pf,0.,0.]){
            return Err("E_UNIDENTIFIED: exactly affine conventional interpolation unavailable".into());
        }
        result[k]=p[0];
    }
    Ok(result)
}
fn nonempty(v:&Value)->bool{!v.is_null()&&v.as_array().is_none_or(|a|!a.is_empty())}
fn ancestry(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    let row=row.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual original edge vertex ancestry")?;
    let mut result=BTreeMap::new();let mut sum=0.;
    for term in row{
        b.charge(16,c)?;b.reserve(64)?;
        let term=term.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact source vertex membership and weight")?;
        let id=exact_u64(&term[0])?;
        let measure=term[1].as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_TYPE: actual nonnegative ancestral weight")?;
        if result.insert(id,measure).is_some(){return Err("E_INTEGRITY: duplicate source origin within one vertex".into());}
        sum+=measure;
    }
    if (sum-1.).abs()>1e-8{return Err("E_INTEGRITY: actual ancestral weights are not a partition".into());}
    Ok(result)
}
fn skin(part:&Value,v:usize,joint_count:usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    let indices=part["joint_indices"][v].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: retained edge skin identities")?;
    let weights=part["weights"][v].as_array().filter(|z|z.len()==indices.len()).ok_or("E_EVIDENCE: retained aligned edge skin weights")?;
    let mut result=BTreeMap::new();let mut total=0.;
    for (id,weight) in indices.iter().zip(weights){
        b.charge(16,c)?;b.reserve(64)?;
        let id=exact_u64(id)?;let w=weight.as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_TYPE: actual edge skin weight")?;
        if usize::try_from(id)?>=joint_count{return Err("E_EVIDENCE: retained edge joint record is absent".into());}
        if w>0.&&result.insert(id,w).is_some(){return Err("E_INTEGRITY: repeated active joint in one edge vertex".into());}
        total+=w;
    }
    if (total-1.).abs()>1e-8{return Err("E_INTEGRITY: actual edge skin weights are not a partition".into());}
    Ok(result)
}
fn children_orientation(points:[Point;3],p:Point,b:&mut Budget,c:&AtomicBool)->Result<()>{
    // Prove both stored native triangles and conventional binary32 triangles
    // retain actual parent winding, rather than trusting interpolation alone.
    for native in [true,false]{
        let cast=|v:Point|if native{v}else{v.map(|x|f64::from(x as f32))};
        let [a,z,q]=points.map(cast);let m=cast(p);
        let mut verified=false;
        for axis in 0..3{
            let project=|v:Point|[v[(axis+1)%3],v[(axis+2)%3]];
            let parent=orientation_2d([a,z,q].map(project),b,c)?;
            if parent==Ordering::Equal{continue;}
            if orientation_2d([a,m,q].map(project),b,c)?!=parent||orientation_2d([m,z,q].map(project),b,c)?!=parent{
                return Err("E_TOPOLOGY: exact split child would reverse or collapse".into());
            }
            verified=true;break;
        }
        if !verified{return Err("E_TOPOLOGY: independently compared parent triangle is degenerate".into());}
    }
    Ok(())
}
pub(super) fn apply(source:&Value,scope:&Value,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let selection=rows(scope,"regions")?;
    let edits=rows(scope,"edgeSplits")?;
    if selection.len()!=1||edits.len()!=1{return Err("E_SCOPE: one explicit topology edge with all incident face roles required".into());}
    let target=id(&edits[0],"component")?;
    if selection[0]["component"]!=target{return Err("E_SCOPE: actual topology edge is not in the authorized region".into());}
    let selected=pair(&edits[0]["topologyEdge"])?;
    let fraction=EdgeFraction::read(&edits[0]["fraction"])?;
    // Owner offsets follow the supplied edge direction. All native and
    // portable receipts pin the same fraction from the canonical first ID.
    let fraction=if exact_u64(&edits[0]["topologyEdge"][0])?==selected[0]{fraction}else{fraction.reverse()};
    let preserve_chain=match edits[0].get("preserveFeatureChain"){
        None=>false,Some(v)=>v.as_bool().ok_or("E_SCOPE: explicit native retained feature refinement")?,
    };
    let preserve_morph=match edits[0].get("preservePositionMorphs"){
        None=>false,Some(v)=>v.as_bool().ok_or("E_SCOPE: explicit preserved affine position morph transfer")?,
    };
    let preserve_shading=match edits[0].get("preserveShadingMorphs"){
        None=>false,Some(v)=>v.as_bool().ok_or("E_SCOPE: explicit preservation of native directional morph coefficients")?,
    };
    let cap=usize::try_from(exact_u64(&scope["maximumInsertedVertices"])?)?;
    if !(1..=2).contains(&cap){return Err("E_LIMIT: a manifold split needs up to two admitted render aliases".into());}
    let labels=rows(&selection[0],"faceLabels")?;
    let mut allowed=BTreeSet::new();
    for label in labels{
        b.charge(1,c)?;
        let label=label.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact semantic role of every incident triangle")?;
        if !allowed.insert(label){return Err("E_SCOPE: repeated scope role on split edge".into());}
    }
    if allowed.is_empty(){return Err("E_SCOPE: explicitly authorize all actual incident face roles".into());}
    let parts=rows(source,"components")?;
    let mut found=None;
    for (i,p) in parts.iter().enumerate(){
        b.charge(1,c)?;
        if p["id"]==target&&found.replace((i,p)).is_some(){return Err("E_INTEGRITY: actual split component is ambiguous".into());}
    }
    let (part_index,part)=found.ok_or("E_SCOPE: pinned split component is absent")?;
    for (value,keys) in [(source,&["timeline","animations","motion","poseChannels"][..]),
        (part,&["poses","poseChannels","poseSamples","finalWorldDeformation","mechanicalTrajectory","vertexDeltas"][..])]{
        for key in keys{
            if nonempty(&value[*key]){return Err("E_CAPABILITY: current scoped split does not remap an authored dynamic vertex field".into());}
        }
    }
    // Component-local locator dialects are not native scene face selectors.
    if nonempty(&part["semanticBindings"]){
        return Err("E_CAPABILITY: use an explicit authority-preserving remap for component-local surface locators".into());
    }
    let positions=rows(part,"vertices")?;let n=positions.len();let faces=rows(part,"triangles")?;
    let morph_keys=["morphTargets","morph_targets"].into_iter().filter(|k|part.get(*k).is_some()).collect::<Vec<_>>();
    let morph_scope=part.get("morphTargets").or_else(||part.get("morph_targets"));
    let targets=morph_scope.map(|v|v.as_array().ok_or("E_SCOPE: exact original native morph catalog")).transpose()?
        .map(Vec::as_slice).unwrap_or(&[]);
    let weights=part.get("morphWeights").or_else(||part.get("morph_weights"));
    let declared_weights=weights.map(|v|v.as_array().filter(|v|v.len()==targets.len()).ok_or("E_BINDING: original position morph weights")).transpose()?;
    if targets.len()>256
        ||part.get("morphTargets").zip(part.get("morph_targets")).is_some_and(|(a,z)|a!=z)
        ||part.get("morphWeights").zip(part.get("morph_weights")).is_some_and(|(a,z)|a!=z){
        return Err("E_SCOPE: preserve an actually authorized and unambiguous original native position-morph basis".into());
    }
    for w in declared_weights.into_iter().flatten(){
        b.charge(12,c)?;
        if !w.as_f64().is_some_and(|v|v.is_finite()&&(v as f32).is_finite()){
            return Err("E_BINDING: finite portable weights of actual authored position morphs".into());
        }
    }
    let mut has_shading=false;let mut position_count=0usize;
    for target in targets{
        b.charge(32,c)?;
        if target.as_object().is_none_or(|m|m.keys().any(|key|!matches!(key.as_str(),"id"|"positions"|"normals"|"tangents")))||
            ["positions","normals","tangents"].iter().all(|&field|target.get(field).is_none()){
            return Err("E_SCOPE: actual affine position or exact directional morph domains".into());
        }
        if target.get("positions").is_some(){
            if !preserve_morph||rows(target,"positions")?.len()!=n{
                return Err("E_SCOPE: actual complete position morph requires explicit preservation authority".into());
            }
            position_count+=1;
        }
        for field in ["normals","tangents"]{
            if target.get(field).is_some(){
                if !preserve_shading||rows(target,field)?.len()!=n||rows(part,field)?.len()!=n{
                    return Err("E_SCOPE: actual complete direction morph requires explicit preservation authority".into());
                }
                has_shading=true;
            }
        }
    }
    if preserve_morph!=(position_count!=0)||preserve_shading!=has_shading{
        return Err("E_SCOPE: no actual authored morph of the requested position or shading kind".into());
    }
    let topology=rows(part,"topologyVertices")?;let uv_ids=rows(part,"uvVertices")?;let source_vertices=rows(part,"sourceVertexWeights")?;
    let vertex_normals=rows(part,"normals")?;let primary_uv=rows(part,"uv")?;
    if [topology,uv_ids,source_vertices,vertex_normals,primary_uv].iter().any(|row|row.len()!=n){
        return Err("E_INTEGRITY: complete retained geometric/attribute/atlas vertex incidence".into());
    }
    let topology_faces=rows(part,"topologyFaces")?;let face_labels=rows(part,"faceLabels")?;let source_faces=rows(part,"sourceFaces")?;
    if [topology_faces,face_labels,source_faces].iter().any(|row|row.len()!=faces.len()){
        return Err("E_INTEGRITY: complete retained face and ancestry incidence".into());
    }
    let mut topology_ids=Vec::new();let mut old_uv_ids=Vec::new();
    b.reserve(u64::try_from(n)?.checked_mul(96).ok_or("E_LIMIT: actual split vertex identity ledger")?)?;
    for i in 0..n{b.charge(8,c)?;topology_ids.push(exact_u64(&topology[i])?);old_uv_ids.push(exact_u64(&uv_ids[i])?);}
    let next_topology=topology_ids.iter().copied().max().and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: new actual topology identity")?;
    let mut next_uv=old_uv_ids.iter().copied().max().and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: new actual UV identity")?;
    let protected=part.get("surfaceFeatures");
    let mut feature_to_refine=None;
    if let Some(features)=protected{
        for (i,feature) in features.as_array().ok_or("E_INTEGRITY: retained exact feature edges")?.iter().enumerate(){
            b.charge(16,c)?;
            if pair(&feature["vertices"])?!=selected{continue;}
            let kinds=rows(feature,"kinds")?;
            if !preserve_chain||kinds.is_empty()||kinds.iter().any(|k|k=="attachment")||feature_to_refine.replace(i).is_some(){
                return Err("E_SCOPE: actual protected edge needs unique authorized feature refinement without an external attachment locator".into());
            }
        }
    }
    if preserve_chain&&feature_to_refine.is_none(){
        return Err("E_SCOPE: a requested protected refinement must select an actual retained feature edge".into());
    }
    let signed=rows(requirements,"components")?.iter().find(|row|row["component"]==target)
        .ok_or("E_SCOPE: exact prior component surface requirements")?;
    let contact=if signed["contactSurfaces"].is_null(){&[][..]}else{rows(signed,"contactSurfaces")?};
    for region in contact{
        for role in rows(region,"faceLabels")?{
            b.charge(8,c)?;
            if role.as_str().is_some_and(|value|allowed.contains(value)){
                return Err("E_SCOPE: an actual retained contact facet must separately authorize its indexed incidence remap".into());
            }
        }
    }
    b.reserve(u64::try_from(targets.len())?.checked_mul(1024).ok_or("E_LIMIT: actual retained split morph witnesses")?)?;
    let mut morph_witnesses=vec![None;targets.len()];
    let mut incidents=BTreeMap::<usize,([usize;3],usize,[usize;2])>::new();
    let mut edge_directions=BTreeSet::new();let mut seen_roles=BTreeSet::new();
    let mut canonical_positions=None;let mut canonical_sources=None;let mut canonical_skin=None;
    let skinned=nonempty(&part["weights"])||nonempty(&part["joint_indices"]);
    if skinned&&rows(part,"weights")?.len()!=n||skinned&&rows(part,"joint_indices")?.len()!=n{
        return Err("E_EVIDENCE: complete exact skinned vertex rows are required".into());
    }
    let joint_count=source["joints"].as_array().map_or(0,Vec::len);
    for (face,r) in faces.iter().enumerate(){
        b.charge(32,c)?;
        let tri=triangle(r,n)?;let top=tri.map(|k|topology_ids[k]);
        if top[0]==top[1]||top[1]==top[2]||top[0]==top[2]||topology_faces[face]!=json!(top){
            return Err("E_INTEGRITY: actual retained topological face mismatch".into());
        }
        for start in 0..3{
            let a=tri[start];let z=tri[(start+1)%3];let forward=topology_ids[a]==selected[0]&&topology_ids[z]==selected[1];
            let reverse=topology_ids[a]==selected[1]&&topology_ids[z]==selected[0];
            if !forward&&!reverse{continue;}
            if !edge_directions.insert(forward){return Err("E_TOPOLOGY: selected actual edge has repeated directed sheet incidence".into());}
            let label=face_labels[face].as_str().ok_or("E_TYPE: actual face label")?;
            if !allowed.contains(label){return Err("E_SCOPE: all faces incident to a topology edge including UV aliases must be selected".into());}
            seen_roles.insert(label);
            let supported=topology_edit::check_feature_edge(part,target,a,z,requirements,preserve_chain,b,c)?;
            if preserve_chain&&!supported{return Err("E_SCOPE: both retained incidences need the same signed protected-feature refinement authority".into());}
            let ordered=if forward{[a,z]}else{[z,a]};
            let xy=[finite::<3>(&positions[ordered[0]])?,finite::<3>(&positions[ordered[1]])?];
            let sources=[ancestry(&source_vertices[ordered[0]],b,c)?,ancestry(&source_vertices[ordered[1]],b,c)?];
            if canonical_positions.is_some_and(|p|p!=xy)||canonical_sources.as_ref().is_some_and(|p|p!=&sources){
                return Err("E_INTEGRITY: a topology edge alias changes exact prior geometry or source ancestry".into());
            }
            canonical_positions=Some(xy);canonical_sources=Some(sources);
            if skinned{
                let u=skin(part,ordered[0],joint_count,b,c)?;
                let v=skin(part,ordered[1],joint_count,b,c)?;
                if u!=v||canonical_skin.as_ref().is_some_and(|known|known!=&u){
                    return Err("E_CAPABILITY: different influencing palettes could move a split midpoint during articulation".into());
                }
                canonical_skin=Some(u);
            }
            incidents.insert(face,(tri,start,ordered));break;
        }
    }
    if incidents.is_empty()||seen_roles!=allowed{return Err("E_SCOPE: exact selected topology edge and face roles were not all observed".into());}
    let [a,z]=canonical_positions.ok_or("E_INVARIANT: actual split endpoints")?;
    let m=split_point(a,z,fraction,b,c)?;
    let [a,z]=canonical_sources.ok_or("E_INVARIANT: actual split source ancestry")?;
    let mut split_sources=BTreeMap::<u64,f64>::new();
    for origin in a.keys().chain(z.keys()){
        if split_sources.contains_key(origin){continue;}
        let left=a.get(origin).copied().unwrap_or(0.);let right=z.get(origin).copied().unwrap_or(0.);
        if left==0.&&right==0.{continue;}
        let split=fraction.point([left,0.,0.],[right,0.,0.],b,c)?.ok_or("E_NUMERIC: exact retained original ancestry is unavailable")?[0];
        if split<=0.{return Err("E_NUMERIC: original edge ancestry would vanish".into());}
        b.reserve(96)?;split_sources.insert(*origin,split);
    }
    let uv_sets=|name:&str|->Result<Option<&serde_json::Map<String,Value>>>{
        part.get(name).filter(|v|!v.is_null()).map(|v|v.as_object().ok_or_else(||"E_TYPE: actual named vertex attribute sets".into())).transpose()
    };
    let optional=|name:&str|->Result<Option<&[Value]>>{
        part.get(name).filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==n)
            .map(Vec::as_slice).ok_or_else(||"E_INTEGRITY: complete selected vertex attribute incidence".into())).transpose()
    };
    let tangents=optional("tangents")?;
    let colors=part.get("colors").filter(|v|!v.is_null());
    let texcoords=uv_sets("texcoords")?;let uv_sets=uv_sets("uvSets")?;
    if texcoords.zip(uv_sets).is_some_and(|(a,z)|a!=z){return Err("E_INTEGRITY: native UV map aliases disagree".into());}
    let mut result=source.clone();
    let output=&mut result["components"][part_index];
    let mut aliases=BTreeMap::<[usize;2],usize>::new();
    let mut uv_aliases=BTreeMap::<[u64;2],(u64,[f64;2])>::new();
    let mut new_topologies=topology_ids;
    let mut new_uvs=old_uv_ids;
    let mut vertex_receipts=Vec::new();
    let selected_samples=incidents.values().map(|(_,_,edge)|*edge).collect::<BTreeSet<_>>();
    if selected_samples.len()>cap{return Err("E_LIMIT: exact seam split exceeds its admitted render aliases".into());}
    for edge in selected_samples{
        let [a,z]=edge;
        b.charge(256,c)?;b.reserve(8192)?;
        let normal=finite::<3>(&vertex_normals[a])?;
        if normal!=finite::<3>(&vertex_normals[z])?{
            return Err("E_CAPABILITY: different endpoint normals cannot preserve their exact shaded affine field".into());
        }
        let uv=blend(finite::<2>(&primary_uv[a])?,finite::<2>(&primary_uv[z])?,fraction,b,c)?;
        let uv_key=[new_uvs[a],new_uvs[z]];
        let uv_id=if let Some((id,retained))=uv_aliases.get(&uv_key){if *retained!=uv{
            return Err("E_INTEGRITY: one authored UV edge has conflicting duplicate coordinates".into());
        } *id}else{
            let id=next_uv;next_uv=next_uv.checked_add(1).ok_or("E_LIMIT: actual new UV alias identity")?;
            uv_aliases.insert(uv_key,(id,uv));id
        };
        let index=rows(output,"vertices")?.len();
        push(output,"vertices",json!(m))?;push(output,"normals",vertex_normals[a].clone())?;push(output,"uv",json!(uv))?;
        push(output,"topologyVertices",json!(next_topology))?;push(output,"uvVertices",json!(uv_id))?;
        push(output,"sourceVertexWeights",json!(split_sources.iter().map(|(&id,&v)|(id,v)).collect::<Vec<_>>()))?;
        if let Some(tangents)=tangents{
            if finite::<4>(&tangents[a])?!=finite::<4>(&tangents[z])?{
                return Err("E_CAPABILITY: differing tangent frames are not silently re-fitted by an exact topology split".into());
            }
            push(output,"tangents",tangents[a].clone())?;
        }
        if let Some(weights)=canonical_skin.as_ref(){
            push(output,"joint_indices",json!(weights.keys().collect::<Vec<_>>()))?;
            push(output,"weights",json!(weights.values().collect::<Vec<_>>()))?;
        }
        let array_blend_2=|values:&Value,b:&mut Budget|->Result<Value>{
            let v=values.as_array().filter(|v|v.len()==n).ok_or("E_INTEGRITY: complete extra native UV incidence")?;
            Ok(json!(blend(finite::<2>(&v[a])?,finite::<2>(&v[z])?,fraction,b,c)?))
        };
        let array_blend_4=|values:&Value,b:&mut Budget|->Result<Value>{
            let v=values.as_array().filter(|v|v.len()==n).ok_or("E_INTEGRITY: complete native color incidence")?;
            let first=finite::<4>(&v[a])?;let second=finite::<4>(&v[z])?;
            if first.iter().chain(&second).any(|x|!(0. ..=1.).contains(x)){return Err("E_TYPE: valid linear color endpoint channels".into());}
            Ok(json!(blend(first,second,fraction,b,c)?))
        };
        for (name,sets) in [("texcoords",texcoords),("uvSets",uv_sets)]{
            if let Some(sets)=sets{for (key,values) in sets{
                let value=array_blend_2(values,b)?;
                if key=="0"&&value!=json!(uv){return Err("E_INTEGRITY: primary UV and explicit set zero disagree".into());}
                output[name][key].as_array_mut().ok_or("E_INTEGRITY: preserved named native UV set")?.push(value);
            }}
        }
        if let Some(colors)=colors{
            if let Some(sets)=colors.as_object(){
                for (key,values) in sets{
                    let value=array_blend_4(values,b)?;
                    output["colors"][key].as_array_mut().ok_or("E_INTEGRITY: preserved named native color set")?.push(value);
                }
            }else{push(output,"colors",array_blend_4(colors,b)?)?;}
        }
        for (slot,target) in targets.iter().enumerate(){
            b.charge(128,c)?;
            if target.get("positions").is_some(){
                let deltas=rows(target,"positions")?;
                let endpoints=[finite::<3>(&deltas[a])?,finite::<3>(&deltas[z])?];
                if morph_witnesses[slot].replace(endpoints).is_some_and(|prior|prior!=endpoints){
                    return Err("E_BINDING: original native morph disagrees at an actual seam alias of the selected edge".into());
                }
                let midpoint=blend(endpoints[0],endpoints[1],fraction,b,c)?;
                for &key in &morph_keys{
                    push(&mut output[key][slot],"positions",json!(midpoint))?;
                }
            }
            // The runtime normalizes transformed directional attributes at
            // their vertices. An arithmetic midpoint between two different
            // directions is not generally a midpoint of the posed field.
            // Copy only exactly identical authored endpoint coefficients,
            // separately for each real render alias and its own chart.
            for field in ["normals","tangents"]{
                if target.get(field).is_none(){continue;}
                b.charge(96,c)?;b.reserve(1024)?;
                let values=rows(target,field)?;
                let first=finite::<3>(&values[a])?;let last=finite::<3>(&values[z])?;
                if first!=last||first.iter().any(|v|!(*v as f32).is_finite()){
                    return Err("E_CAPABILITY: different directional morph coefficients would change the posed shading field".into());
                }
                for &key in &morph_keys{push(&mut output[key][slot],field,values[a].clone())?;}
            }
        }
        aliases.insert(edge,index);new_topologies.push(next_topology);new_uvs.push(uv_id);
        vertex_receipts.push(json!({"previousRenderEdge":edge,"renderVertex":index,"topologyVertex":next_topology,"uvVertex":uv_id}));
    }
    let per_face=|key:&str|->Result<Option<&[Value]>>{
        part.get(key).filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==faces.len())
            .map(Vec::as_slice).ok_or_else(||"E_INTEGRITY: complete retained face-index attribute incidence".into())).transpose()
    };
    let material=per_face("faceMaterials")?;
    let ownership=per_face("faceOwnership")?;
    let mut final_faces=Vec::<[usize;3]>::new();let mut final_sources=Vec::new();let mut final_labels=Vec::new();
    let mut final_materials=Vec::new();let mut final_owners=Vec::new();let mut final_charts=Vec::new();
    let mut retained_faces=Vec::new();let mut edited_faces=Vec::new();
    b.reserve(u64::try_from(faces.len())?.checked_mul(48).ok_or("E_LIMIT: retained native face selector map")?)?;
    let mut child_ranges=Vec::new();child_ranges.try_reserve_exact(faces.len())?;
    let mut expected_first=0usize;
    for chart in rows(part,"uvCharts")?{
        b.charge(8,c)?;
        let first=usize::try_from(exact_u64(&chart["firstFace"])?)?;
        let count=usize::try_from(exact_u64(&chart["faceCount"])?)?;
        let end=first.checked_add(count).filter(|z|*z<=faces.len()&&count>0&&first==expected_first).ok_or("E_INTEGRITY: actual sequential retained UV chart coverage")?;
        expected_first=end;
        let old_chart=rows(chart,"sourceFaces")?;
        if old_chart.len()!=count{return Err("E_INTEGRITY: exact retained chart source face lineage".into());}
        let mut new_chart=Vec::new();let emitted_first=final_faces.len();
        for index in first..end{
            b.charge(32,c)?;
            let child_first=final_faces.len();
            let copies=if let Some((triangle,start,edge))=incidents.get(&index){
                let a=triangle[*start];let z=triangle[(*start+1)%3];let q=triangle[(*start+2)%3];
                let mid=aliases[edge];
                children_orientation([finite::<3>(&positions[a])?,finite::<3>(&positions[z])?,finite::<3>(&positions[q])?],m,b,c)?;
                let a_uv=finite::<2>(&primary_uv[a])?;let z_uv=finite::<2>(&primary_uv[z])?;let q_uv=finite::<2>(&primary_uv[q])?;
                let m_uv=finite::<2>(&output["uv"][mid])?;
                let parent=orientation_2d([a_uv,z_uv,q_uv],b,c)?;
                if parent==Ordering::Equal||orientation_2d([a_uv,m_uv,q_uv],b,c)?!=parent||orientation_2d([m_uv,z_uv,q_uv],b,c)?!=parent{
                    return Err("E_UV: actual split invalidates the signed primary atlas orientation".into());
                }
                final_faces.extend([[a,mid,q],[mid,z,q]]);
                edited_faces.push(json!({"sourceFace":index,"childFaces":[child_first,child_first+1],"insertedRenderVertex":mid}));
                2
            }else{final_faces.push(triangle(&faces[index],n)?);retained_faces.push([index,child_first]);1};
            child_ranges.push(super::semantic_refinement::Children{first:child_first,count:copies,
                edge_offset:incidents.get(&index).map(|(_,start,_)|*start),
                fraction:incidents.get(&index).map(|(tri,start,_)|
                    if new_topologies[tri[*start]]==selected[0]{fraction}else{fraction.reverse()})});
            for _ in 0..copies{
                final_sources.push(source_faces[index].clone());final_labels.push(face_labels[index].clone());new_chart.push(old_chart[index-first].clone());
                if let Some(material)=material{final_materials.push(material[index].clone());}
                if let Some(ownership)=ownership{final_owners.push(ownership[index].clone());}
            }
        }
        let mut resized=chart.clone();resized["firstFace"]=json!(emitted_first);
        resized["faceCount"]=json!(final_faces.len()-emitted_first);resized["sourceFaces"]=Value::Array(new_chart);
        final_charts.push(resized);
    }
    if expected_first!=faces.len()||edited_faces.len()!=incidents.len(){return Err("E_UV: exact split incident faces lack full native chart coverage".into());}
    let mut final_topology=Vec::new();let mut left=0usize;let mut right=0usize;
    for face in &final_faces{
        b.charge(16,c)?;
        let ids=face.map(|i|new_topologies[i]);
        for i in 0..3{
            let mut edge=[ids[i],ids[(i+1)%3]];edge.sort_unstable();
            if edge==selected{return Err("E_INVARIANT: old topological edge survived an atomic split".into());}
            if edge==[selected[0],next_topology]{left+=1;}
            if edge==[selected[1],next_topology]{right+=1;}
        }
        final_topology.push(ids);
    }
    if left!=incidents.len()||right!=incidents.len(){
        return Err("E_INVARIANT: independent old/new topological edge incidence disagrees".into());
    }
    let mut refinement=Value::Null;
    if let Some(chosen)=feature_to_refine{
        let before=protected.and_then(Value::as_array).ok_or("E_INTEGRITY: selected exact feature preservation catalog")?;
        let parent=&before[chosen];
        let segments=[[selected[0],next_topology],[selected[1],next_topology]];
        let memory=crate::native_program::value_bytes(protected.ok_or("E_INTEGRITY: retained native protected feature catalog")?,
            b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(memory.checked_mul(3).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: native retained protected feature refinement history")?)?;
        b.charge(memory.div_ceil(8)+1,c)?;
        let mut revised=before.clone();
        revised.remove(chosen);
        for segment in segments{
            let mut current=parent.clone();current["vertices"]=json!(segment);
            revised.push(current);
        }
        output["surfaceFeatures"]=Value::Array(revised);
        refinement=json!({"schema":"asterion.surface-feature-refinement/1","original":parent,"priorEdge":selected,
            "orderedChain":[selected[0],next_topology,selected[1]],"childEdges":segments,"originalEndpointsPreserved":true,
            "unchangedOrientedIncidentAreas":true,"originalIncidentSides":incidents.len(),
            "coverage":"exact fractional point of each actual native and conventional segment","edgeFraction":fraction.value()});
        if output["surfaceFeatureRefinements"].is_null(){output["surfaceFeatureRefinements"]=json!([]);}
        push(output,"surfaceFeatureRefinements",refinement.clone())?;
    }
    output["triangles"]=json!(final_faces);output["topologyFaces"]=json!(final_topology);
    output["uvCharts"]=Value::Array(final_charts);output["faceLabels"]=Value::Array(final_labels);
    output["sourceFaces"]=Value::Array(final_sources);
    if material.is_some(){output["faceMaterials"]=Value::Array(final_materials);}
    if ownership.is_some(){output["faceOwnership"]=Value::Array(final_owners);}
    b.reserve(4096)?;
    if output["surfaceEdgeSubdivisions"].is_null(){output["surfaceEdgeSubdivisions"]=json!([]);}
    push(output,"surfaceEdgeSubdivisions",json!({"schema":"asterion.exact-surface-edge-subdivision/1",
        "priorTopologyEdge":selected,"insertedTopologyVertex":next_topology,"edgeFraction":fraction.value(),
        "actualRenderAliases":vertex_receipts}))?;
    if !targets.is_empty(){
        b.reserve(4096)?;
        if output["surfacePositionMorphRefinements"].is_null(){output["surfacePositionMorphRefinements"]=json!([]);}
        let record=json!({"schema":"asterion.native-affine-position-morph-refinement/1","priorTopologyEdge":selected,
            "insertedTopologyVertex":next_topology,"targetCount":targets.len(),"actualRenderAliases":vertex_receipts,
            "preservesExactDirectionalCoefficients":has_shading,"edgeFraction":fraction.value()});
        push(output,"surfacePositionMorphRefinements",record)?;
    }
    let (semantic,semantic_receipt)=super::semantic_refinement::triangle_bindings(source,part_index,&child_ranges,b,c)?;
    if !semantic.is_null(){result["semanticBindings"]=semantic;}
    if !result["extras"].is_null()&&!result["extras"].is_object(){return Err("E_TYPE: actual retained E03 export correspondence extension".into());}
    result["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":
        rows(&result,"components")?.iter().map(|part|{
            let mut row=json!({"id":part["id"],"topologyVertices":part["topologyVertices"],"uvVertices":part["uvVertices"],
                "sourceVertexWeights":part["sourceVertexWeights"],"sourceFaces":part["sourceFaces"],"charts":part["uvCharts"]});
            if !part["surfaceFeatureRefinements"].is_null(){
                row["refinedFeatures"]=part["surfaceFeatureRefinements"].clone();
            }
            if !part["surfacePositionMorphRefinements"].is_null(){
                row["positionMorphRefinements"]=part["surfacePositionMorphRefinements"].clone();
            }
            if !part["surfaceEdgeSubdivisions"].is_null(){row["edgeSubdivisions"]=part["surfaceEdgeSubdivisions"].clone();}
            row
        }).collect::<Vec<_>>()});
    Ok(json!({"asset":result,"changedVertices":0,"insertedVertices":aliases.len(),"topologyChanges":[
        {"component":target,"operation":if fraction.is_half(){"exact-topology-edge-midpoint-subdivision"}else{"exact-topology-edge-fractional-subdivision"},
            "edgeFraction":fraction.value(),"priorTopologyEdge":selected,"newTopologyVertex":next_topology,
            "renderAliases":vertex_receipts,"changedFaceIncidence":edited_faces,"retainedFaceIndicesBeforeAfter":retained_faces,
            "actualSplitEdgeIncidences":[left,right],"positionField":"unchanged in native and conventional coordinates",
            "protectedFeatureRefinement":refinement,"exactPreservedPositionMorphTargets":position_count,
            "preservedDirectionalMorphCoefficients":has_shading,"nativeTriangleSemanticRefinement":semantic_receipt,
            "scope":"original feature locus protected; static straight edge and same-palette articulation only"}],
        "untargetedState":"original vertices and unselected face fields retained without recomputation","authority":"pinned-prior-native-surface"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn request()->Value{
        let normals=vec![[0,0,1];6];let weights=vec![vec![1];6];let joints=vec![vec![0];6];
        json!({"source":{"components":[{"id":"torso","keep":"unaltered", "vertices":[[0,0,0]],"topologyVertices":[0]},
            {"id":"coat","vertices":[[0,0,0],[2,0,0],[0,2,0],[2,0,0],[0,0,0],[0,-2,0]],
                "triangles":[[0,1,2],[3,4,5]],"topologyVertices":[10,11,12,11,10,13],
                "topologyFaces":[[10,11,12],[11,10,13]],"uvVertices":[0,1,2,3,4,5],
                "sourceVertexWeights":[[[20,1]],[[21,1]],[[22,1]],[[21,1]],[[20,1]],[[23,1]]],
                "uv":[[0,0],[1,0],[0,1],[3,0],[2,0],[2,-1]],"normals":normals,"weights":weights,"joint_indices":joints,
                "colors":[[0,0,0,1],[1,0,0,1],[0,0,0,1],[0,1,0,1],[0,0,0,1],[0,0,0,1]],
                "sourceFaces":[[50,51],[60]],"faceLabels":["outer","lining"],"faceMaterials":[1,2],"faceOwnership":[["coat"],["lining"]],
                "uvCharts":[{"firstFace":0,"faceCount":1,"sourceFaces":[70],"priorAtlasProof":"a"},
                            {"firstFace":1,"faceCount":1,"sourceFaces":[80],"priorAtlasProof":"b"}]}],
            "joints":[{"id":"root"}],"materials":[{"id":"unused"},{"id":"wool"},{"id":"silk"}],"extras":{"retained":true}},
        "scope":{"schema":"asterion.surface-correction/1","mode":"split-edge","maximumInsertedVertices":2,
            "regions":[{"component":"coat","faceLabels":["outer","lining"]}],"edgeSplits":[{"component":"coat","topologyEdge":[11,10]}]},
        "proposal":null,"surfaceRequirements":{"components":[{"component":"coat","featureEdges":[]}]}})
    }
    #[test]
    fn rational_quarter_split_preserves_both_sheets_and_the_exact_original_pick_point(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let mut input=request();
        // The owner addressed the topology edge from 11 to 10. A 3/4
        // fraction on that oriented edge is 1/4 on the canonical edge.
        input["scope"]["edgeSplits"][0]["fraction"]=json!({"numerator":3,"denominator":4});
        input["source"]["semanticBindings"]=json!([{"component":"coat","triangle":0,"target":"left",
            "locator":{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.625,0.125,0.25]}},
            {"component":"coat","triangle":1,"target":"right",
            "locator":{"kind":"triangle-barycentric","triangle":1,"barycentric":[0.125,0.625,0.25]}}]);
        let result=super::super::apply(&input,&mut b,&c).unwrap();
        let part=&result["asset"]["components"][1];
        assert_eq!(result["topologyChanges"][0]["edgeFraction"],json!({"numerator":1,"denominator":4}));
        assert_eq!(part["vertices"][6],json!([0.5,0.,0.]));
        assert_eq!(part["vertices"][7],part["vertices"][6]);
        assert_eq!(part["uv"][6],json!([0.25,0.]));
        assert_eq!(part["uv"][7],json!([2.25,0.]));
        assert_eq!(part["sourceVertexWeights"][6],json!([[20,0.75],[21,0.25]]));
        let bindings=&result["asset"]["semanticBindings"];
        assert_eq!(bindings[0]["locator"]["barycentric"],json!([0.25,0.5,0.25]));
        assert_eq!(bindings[1]["triangle"],3);
        assert_eq!(bindings[1]["locator"]["barycentric"],json!([0.5,0.25,0.25]));
        input["scope"]["edgeSplits"][0]["fraction"]=json!({"numerator":2,"denominator":4});
        assert!(super::super::apply(&input,&mut b,&c).unwrap_err().to_string().contains("already be reduced"));
    }

    #[test]
    fn splits_all_actual_uv_aliases_and_keeps_scope_source_skin_and_materials(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=request();
        let reply=super::super::apply(&source,&mut b,&c).unwrap();
        let part=&reply["asset"]["components"][1];
        assert_eq!(reply["asset"]["components"][0],source["source"]["components"][0]);
        assert_eq!(reply["asset"]["joints"],source["source"]["joints"]);
        assert_eq!(reply["asset"]["materials"],source["source"]["materials"]);
        assert_eq!(part["triangles"],json!([[0,6,2],[6,1,2],[3,7,5],[7,4,5]]));
        assert_eq!(part["topologyFaces"],json!([[10,14,12],[14,11,12],[11,14,13],[14,10,13]]));
        assert_eq!(part["uvVertices"],json!([0,1,2,3,4,5,6,7]));
        assert_eq!(part["vertices"][6],json!([1.0,0.0,0.0]));
        assert_eq!(part["vertices"][6],part["vertices"][7]);
        assert_eq!(part["uv"][6],json!([0.5,0.0]));assert_eq!(part["uv"][7],json!([2.5,0.0]));
        assert_eq!(part["weights"][6],json!([1.0]));assert_eq!(part["joint_indices"][7],json!([0]));
        assert_eq!(part["colors"][7],json!([0.0,0.5,0.0,1.0]));
        assert_eq!(part["sourceVertexWeights"][6],json!([[20,0.5],[21,0.5]]));
        assert_eq!(part["sourceFaces"],json!([[50,51],[50,51],[60],[60]]));
        assert_eq!(part["faceMaterials"],json!([1,1,2,2]));
        assert_eq!(part["faceOwnership"],json!([["coat"],["coat"],["lining"],["lining"]]));
        assert_eq!(part["uvCharts"][1]["firstFace"],2);
        assert_eq!(part["uvCharts"][1]["sourceFaces"],json!([80,80]));
        assert_eq!(part["uvCharts"][1]["priorAtlasProof"],"b");
        assert_eq!(reply["topologyChanges"][0]["actualSplitEdgeIncidences"],json!([2,2]));
        let mut semantic=source;
        semantic["source"]["semanticBindings"]=json!([{"component":"coat","triangle":1,"target":"lining","authority":"owner"}]);
        let picked=super::super::apply(&semantic,&mut b,&c).unwrap();
        assert_eq!(picked["asset"]["semanticBindings"],json!([
            {"component":"coat","triangle":2,"target":"lining","authority":"owner"},
            {"component":"coat","triangle":3,"target":"lining","authority":"owner"}
        ]));
        semantic["source"]["semanticBindings"][0]["locator"]=json!({"kind":"triangle-barycentric","triangle":1,
            "component":"coat","barycentric":[0.125,0.75,0.125]});
        let bound=super::super::apply(&semantic,&mut b,&c).unwrap();
        assert_eq!(bound["asset"]["semanticBindings"][0]["triangle"],3);
        assert_eq!(bound["asset"]["semanticBindings"][0]["locator"]["barycentric"],json!([0.25,0.625,0.125]));


    }
    #[test]
    fn partial_seam_feature_ancestry_and_pose_changing_edits_fail_closed(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let mut partial=request();
        partial["scope"]["regions"][0]["faceLabels"]=json!(["outer"]);
        assert!(super::super::apply(&partial,&mut b,&c).unwrap_err().to_string().contains("all faces incident"));
        let mut feature=request();
        feature["surfaceRequirements"]["components"][0]["featureEdges"]=json!([{"vertices":[20,21]}]);
        assert!(super::super::apply(&feature,&mut b,&c).unwrap_err().to_string().contains("protected original"));
        let mut pose=request();
        pose["source"]["timeline"]=json!({"retained":[]});
        assert!(super::super::apply(&pose,&mut b,&c).unwrap_err().to_string().contains("dynamic vertex field"));
        let mut moving_joint=request();
        moving_joint["source"]["joints"].as_array_mut().unwrap().push(json!({"id":"movement","parent":0}));
        moving_joint["source"]["components"][1]["joint_indices"][1]=json!([1]);
        assert!(super::super::apply(&moving_joint,&mut b,&c).unwrap_err().to_string().contains("different influencing palettes"));
    }
    #[test]
    fn opted_in_native_protected_seam_retains_exact_edges_and_original_authority(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let mut req=request();
        req["source"]["components"][1]["surfaceFeatures"]=json!([{"vertices":[10,11],"kinds":["seam"],"identity":"coat-lining"}]);
        req["surfaceRequirements"]["components"][0]["featureEdges"]=json!([
            {"vertices":[20,21],"kind":"seam","allowExactEdgeSubdivision":true}
        ]);
        assert!(super::super::apply(&req,&mut b,&c).is_err());
        req["scope"]["edgeSplits"][0]["preserveFeatureChain"]=json!(true);
        let result=super::super::apply(&req,&mut b,&c).unwrap();
        let part=&result["asset"]["components"][1];
        assert_eq!(part["surfaceFeatures"][0]["vertices"],json!([10,14]));
        assert_eq!(part["surfaceFeatures"][1]["vertices"],json!([11,14]));
        assert_eq!(part["surfaceFeatureRefinements"][0]["orderedChain"],json!([10,14,11]));
        assert_eq!(part["surfaceFeatureRefinements"][0]["original"]["identity"],"coat-lining");
        let mut failed=req;
        failed["surfaceRequirements"]["components"][0]["featureEdges"][0]["allowExactEdgeSubdivision"]=json!(false);
        assert!(super::super::apply(&failed,&mut b,&c).is_err());
    }

    #[test]
    fn retained_position_morph_basis_is_affine_in_both_actual_seam_aliases(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let mut req=request();
        req["source"]["components"][1]["morphTargets"]=json!([{"id":"fold",
            "positions":[[0.,0.,0.],[0.,0.,0.5],[0.,0.,0.],[0.,0.,0.5],[0.,0.,0.],[0.,0.,0.]]}]);
        req["source"]["components"][1]["morphWeights"]=json!([0.25]);
        assert!(super::super::apply(&req,&mut b,&c).is_err());
        req["scope"]["edgeSplits"][0]["preservePositionMorphs"]=json!(true);
        let result=super::super::apply(&req,&mut b,&c).unwrap();
        let part=&result["asset"]["components"][1];
        assert_eq!(part["morphTargets"][0]["positions"][6],json!([0.,0.,0.25]));
        assert_eq!(part["morphTargets"][0]["positions"][7],json!([0.,0.,0.25]));
        assert_eq!(part["morphWeights"],json!([0.25]));
        assert_eq!(part["surfacePositionMorphRefinements"][0]["targetCount"],1);
        req["source"]["components"][1]["morphTargets"][0]["positions"][3][2]=json!(0.75);
        assert!(super::super::apply(&req,&mut b,&c).is_err());
    }

    #[test]
    fn authored_shading_morphs_are_preserved_per_actual_seam_alias_only_when_their_endpoints_agree(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let mut req=request();
        req["source"]["components"][1]["tangents"]=json!(vec![[1.,0.,0.,1.];6]);
        req["source"]["components"][1]["morphTargets"]=json!([{"id":"fold",
            "normals":[[0.,0.25,0.],[0.,0.25,0.],[0.,0.,0.],[0.5,0.,0.],[0.5,0.,0.],[0.,0.,0.]],
            "tangents":[[0.,0.125,0.],[0.,0.125,0.],[0.,0.,0.],[0.,-0.125,0.],[0.,-0.125,0.],[0.,0.,0.]]
        }]);
        assert!(super::super::apply(&req,&mut b,&c).is_err());
        req["scope"]["edgeSplits"][0]["preserveShadingMorphs"]=json!(true);
        let output=super::super::apply(&req,&mut b,&c).unwrap();
        let part=&output["asset"]["components"][1];
        assert_eq!(part["morphTargets"][0]["normals"][6],json!([0.,0.25,0.]));
        assert_eq!(part["morphTargets"][0]["normals"][7],json!([0.5,0.,0.]));
        assert_eq!(part["morphTargets"][0]["tangents"][7],json!([0.,-0.125,0.]));
        req["source"]["components"][1]["morphTargets"][0]["normals"][1][1]=json!(0.5);
        assert!(super::super::apply(&req,&mut b,&c).unwrap_err().to_string().contains("different directional morph coefficients"));
    }

}
