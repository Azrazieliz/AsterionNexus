//! Face-interior refinement of an actual pinned surface. Original corners,
//! their chart and semantic identity remain authoritative. New fields derive
//! from the same material coordinates, not from a new unobserved fit.
use super::{id,push,rows,vertex,semantic_refinement::{self,Children},topology_edit::{diagonal_skin,exact_scalar,morph_path}};
use crate::{native_geometry::{Point,RationalVertex,exact_barycentric_point,orientation_2d},
    owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn exact_id(value:&Value)->Result<u64>{value.as_u64().ok_or_else(||"E_BINDING: exact retained vertex identity".into())}
fn tuple<const N:usize>(value:&Value)->Result<[f64;N]>{
    let values=value.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: actual interior field width")?;
    let mut out=[0.;N];for (dst,src) in out.iter_mut().zip(values){*dst=exact_scalar(src)?;}
    Ok(out)
}
fn weights(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let w=if value.is_null(){[0.5,0.25,0.25]}else{tuple(value)?};
    if w.iter().any(|v|*v<=0.||*v>=1.)||
        !exact_barycentric_point(w,[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],w,b,c)?{
        return Err("E_BINDING: actual strictly interior binary64 barycentric partition".into());
    }
    Ok(w)
}
fn encoded(x:f64)->Result<f64>{
    let q=f64::from(x as f32);
    if !q.is_finite(){return Err("E_UNIDENTIFIED: conventional interior coefficient is not finite".into());}
    Ok(q)
}
fn scalar_point(v:[f64;3],w:Point,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let source=v.map(|x|[x,0.,0.]);
    let exact=RationalVertex::from_binary64_barycentric(source,w,b,c)?;
    let (p,bounds)=exact.presentation(b,c)?;
    if bounds[0][0]!=bounds[0][1]||!exact_barycentric_point(p,source,w,b,c)?{
        return Err("E_UNIDENTIFIED: exact native interior coefficient is not representable".into());
    }
    let source=[encoded(v[0])?,encoded(v[1])?,encoded(v[2])?].map(|x|[x,0.,0.]);
    if !exact_barycentric_point([encoded(p[0])?,0.,0.],source,w,b,c)?{
        return Err("E_UNIDENTIFIED: conventional interior coefficient would change the original affine field".into());
    }
    Ok(p[0])
}
fn field<const N:usize>(value:&Value,indices:[usize;3],extent:usize,w:Point,constant:bool,b:&mut Budget,c:&AtomicBool)->Result<[f64;N]>{
    let rows=value.as_array().filter(|v|v.len()==extent).ok_or("E_BINDING: complete original native interior attribute incidence")?;
    let [a,z,q]=[tuple::<N>(&rows[indices[0]])?,tuple::<N>(&rows[indices[1]])?,tuple::<N>(&rows[indices[2]])?];
    if constant{
        if a!=z||a!=q{return Err("E_UNIDENTIFIED: exact refinement cannot silently refit differing normalized directional fields".into());}
        for v in a{encoded(v)?;}
        return Ok(a)
    }
    let mut out=[0.;N];
    for i in 0..N{out[i]=scalar_point([a[i],z[i],q[i]],w,b,c)?;}
    Ok(out)
}
fn field_append<const N:usize>(original:&Value,output:&mut Value,indices:[usize;3],extent:usize,w:Point,constant:bool,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let value=field::<N>(original,indices,extent,w,constant,b,c)?;
    output.as_array_mut().ok_or("E_BINDING: exact writable retained vertex field")?.push(json!(value.as_slice()));Ok(())
}
fn canonical_influence(part:&Value,v:usize,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    let ids=part["joint_indices"][v].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual skin support")?;
    let values=part["weights"][v].as_array().filter(|w|w.len()==ids.len()).ok_or("E_BINDING: actual skin weights")?;
    let mut map=BTreeMap::new();let mut total=0.;
    for (id,value) in ids.iter().zip(values){
        b.charge(16,c)?;let id=exact_id(id)?;let value=exact_scalar(value)?;
        if usize::try_from(id)?>=joints||!(0. ..=1.).contains(&value){return Err("E_BINDING: actual finite skin influence".into());}
        if value!=0.{b.reserve(96)?;if map.insert(id,value).is_some(){return Err("E_BINDING: duplicate active skin influence".into());}}
        total+=value;
    }
    if map.is_empty()||(total-1.).abs()>1e-8{return Err("E_BINDING: actual normalized skin support".into());}
    Ok(map)
}
// If every support has one common linear part L but independent
// offset T_j(t), the exact posed corner is L p_i + sum_j W_ij T_j.
// Interpolate the coefficient of each actual T_j, not the result of a
// sampled pose and not one arbitrarily chosen corner palette.
fn interpolated_palette(source:&[BTreeMap<u64,f64>;3],w:Point,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    b.with_live_scope(|b|{
        let mut terms=BTreeMap::<u64,[f64;3]>::new();
        for (corner,palette) in source.iter().enumerate(){for (&id,&weight) in palette{
            b.charge(32,c)?;
            if !terms.contains_key(&id){b.reserve(128)?;}
            terms.entry(id).or_insert([0.;3])[corner]=weight;
        }}
        let mut output=BTreeMap::new();
        for (id,values) in terms{
            b.charge(32,c)?;b.reserve(96)?;
            let weight=scalar_point(values,w,b,c)?;
            if weight<=0.||encoded(weight)?<=0.{
                return Err("E_UNIDENTIFIED: an original moving skin support disappeared in the exact refinement".into());
            }
            output.insert(id,weight);
        }
        Ok(output)
    }).and_then(|output|{b.reserve(u64::try_from(output.len())?.checked_mul(96).ok_or("E_LIMIT: exact moving-interior coefficients")?)?;Ok(output)})
}
fn actual_palette(ids:&[usize],weights:&[f64],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    if ids.len()!=weights.len()||ids.is_empty(){return Err("E_EXPORT: exact actual moving-interior skin influence extent".into());}
    let mut result=BTreeMap::new();
    for (&id,&weight) in ids.iter().zip(weights){
        b.charge(32,c)?;b.reserve(96)?;
        if !(0.<weight&&weight<=1.)||result.insert(u64::try_from(id)?,weight).is_some(){
            return Err("E_EXPORT: actual positive moving-interior joint coefficients".into());
        }
    }
    Ok(result)
}
fn orientation(parent:[Point;3],middle:Point,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for conventional in [false,true]{
        let cast=|p:Point|if conventional{p.map(|x|f64::from(x as f32))}else{p};
        let parent=parent.map(cast);let middle=cast(middle);
        let mut valid=false;
        for axis in 0..3{
            let project=|v:Point|[v[(axis+1)%3],v[(axis+2)%3]];
            let parent_sign=orientation_2d(parent.map(project),b,c)?;
            if parent_sign==Ordering::Equal{continue;}
            for k in 0..3{
                if orientation_2d([parent[k],parent[(k+1)%3],middle].map(project),b,c)?!=parent_sign{
                    return Err("E_TOPOLOGY: interior subdivision collapsed or reversed an actual child".into());
                }
            }
            valid=true;break;
        }
        if !valid{return Err("E_TOPOLOGY: actual original face is degenerate".into());}
    }
    Ok(())
}
fn uv_orientation(parent:[[f64;2];3],middle:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for conventional in [false,true]{
        let cast=|p:[f64;2]|if conventional{p.map(|x|f64::from(x as f32))}else{p};
        let parent=parent.map(cast);let middle=cast(middle);
        let sign=orientation_2d(parent,b,c)?;
        if sign==Ordering::Equal{return Err("E_UV: actual primary source chart is degenerate".into());}
        for k in 0..3{
            if orientation_2d([parent[k],parent[(k+1)%3],middle],b,c)?!=sign{
                return Err("E_UV: exact interior subdivision changed the primary atlas orientation".into());
            }
        }
    }
    Ok(())
}
fn next_id(values:&[Value])->Result<u64>{
    values.iter().try_fold(0u64,|m,v|->Result<u64>{Ok(m.max(exact_id(v)?))})?
        .checked_add(1).ok_or_else(||"E_LIMIT: actual new correspondence identity".into())
}
fn ancestry(part:&Value,indices:[usize;3],w:Point,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut terms=BTreeMap::<u64,[f64;3]>::new();
    for (side,index) in indices.into_iter().enumerate(){
        let values=part["sourceVertexWeights"][index].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original ancestry")?;
        let mut seen=BTreeSet::new();let mut total=0.;
        for term in values{
            b.charge(24,c)?;b.reserve(96)?;
            let pair=term.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual ancestral coefficient")?;
            let origin=exact_id(&pair[0])?;let value=exact_scalar(&pair[1])?;
            if !seen.insert(origin)||!(0. ..=1.).contains(&value){return Err("E_BINDING: unique nonnegative original ancestry".into());}
            terms.entry(origin).or_default()[side]=value;total+=value;
        }
        if (total-1.).abs()>1e-8{return Err("E_BINDING: actual original ancestry is not normalized".into());}
    }
    let mut result=Vec::new();let mut total=0.;
    for (origin,values) in terms{
        let exact=RationalVertex::from_binary64_barycentric(values.map(|x|[x,0.,0.]),w,b,c)?;
        let value=exact.presentation(b,c)?.0[0];
        if value>0.{result.push(json!([origin,value]));total+=value;}
    }
    if (total-1.).abs()>1e-8{return Err("E_BINDING: actual new ancestry is not normalized".into());}
    Ok(Value::Array(result))
}
// A positional moment proof does not by itself protect a normalized shading
// direction. Classify real material slots and, for lit surfaces, independently
// prove the actual normal survives every weighted rotating palette.
#[derive(Clone,Copy,PartialEq,Eq)]
enum RotatingAppearance{Unlit,AxialNormal}
fn rotating_appearance(asset:&Value,part:&Value,reopened:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<RotatingAppearance>{
    let materials=rows(asset,"materials")?;
    let faces=rows(part,"triangles")?;
    let per_face=part.get("faceMaterials").filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==faces.len())
        .ok_or("E_BINDING: exact source rotating face/material incidence")).transpose()?;
    let classify=|material:&Value,wire_schema:bool|->Result<RotatingAppearance>{
        if !material.is_object(){return Err("E_BINDING: actual rotating interior material".into());}
        if wire_schema&&material.pointer("/extensions/KHR_materials_unlit").is_some_and(Value::is_object){
            return Ok(RotatingAppearance::Unlit);
        }
        // A core normal map may use the protected authored tangent frame.
        // Generated bind-space tangents, and unknown material extensions,
        // are not equivalent merely because the surface normal survived.
        if !material["extensions"].is_null()&&material["extensions"].as_object().is_none_or(|v|!v.is_empty()){
            return Err("E_UNIDENTIFIED: lit rotating interior material extension needs a separate shading proof".into());
        }
        if !material["normalTexture"].is_null()&&
            (!material["normalTexture"].is_object()||part["tangents"].is_null()){
            return Err("E_UNIDENTIFIED: lit rotating interior normal map needs an actual authored tangent frame".into());
        }
        Ok(RotatingAppearance::AxialNormal)
    };
    let mut verified=BTreeSet::new();
    let mut appearance=RotatingAppearance::Unlit;
    for face in 0..faces.len(){
        b.charge(16,c)?;
        let slot=usize::try_from(exact_id(per_face.map_or(&part["material"],|v|&v[face]))?)?;
        if verified.contains(&slot){continue;}
        b.reserve(64)?;
        verified.insert(slot);
        let source=materials.get(slot).ok_or("E_BINDING: actual original surface material slot")?;
        // Owned authored rows use the ordinary native material port;
        // imported GLB rows instead carry an explicit preserved object.
        let native=match source.get("gltf"){
            Some(material)=>classify(material,true)?,
            None=>classify(source,false)?,
        };
        if let Some(decoded)=reopened{
            if classify(&decoded["document"]["materials"][slot],true)?!=native{
                return Err("E_EXPORT: actual rotating interior draw material changed shading class".into());
            }
        }
        if native==RotatingAppearance::AxialNormal{appearance=native;}
    }
    if verified.is_empty(){return Err("E_BINDING: actual nonempty rotating interior surface".into());}
    Ok(appearance)
}
fn grouped_or_axis_skin(source:&Value,part:&Value,support:[usize;4],bary:Point,b:&mut Budget,c:&AtomicBool)
    ->Result<(&'static str,Option<usize>,Option<usize>)>{
    match diagonal_skin::native_interior_grouped(source,part,support,b,c){
        Ok(_)=>Ok(("certified-grouped-linear-over-independent-articulated-hierarchies",None,None)),
        Err(error) if diagonal_skin::interior_axis_moment_possible(&error.to_string())=>{
            let appearance=b.with_live_scope(|b|rotating_appearance(source,part,None,b,c))?;
            if appearance==RotatingAppearance::AxialNormal{
                let track=morph_path::native_track(&source["timeline"],part,b,c)?;
                let count=diagonal_skin::native_interior_independent_moments(source,part,support,bary,Some(track.as_ref()),b,c)?;
                let law=if part["tangents"].is_null(){"certified-varying-rotation-moments-with-axial-lit-normal"}
                    else{"certified-varying-rotation-moments-with-mirror-balanced-lit-frame"};
                return Ok((law,None,Some(count)));
            }
            match diagonal_skin::native_interior_axis_moments(source,part,support,bary,b,c){
                Ok(axis)=>Ok(("certified-varying-rotation-axial-moments-unlit",Some(axis),None)),
                Err(error) if diagonal_skin::interior_independent_axis_moment_possible(&error.to_string())=>{
                    let count=diagonal_skin::native_interior_independent_moments(source,part,support,bary,None,b,c)?;
                    Ok(("certified-varying-rotation-independent-moments-unlit",None,Some(count)))
                },
                Err(error)=>Err(error),
            }
        },
        Err(error)=>Err(error),
    }
}
fn refine_vertex(source:&Value,part:&Value,output:&mut Value,indices:[usize;3],n:usize,w:Point,
    topology:u64,uv_id:u64,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let index=rows(output,"vertices")?.len();
    b.reserve(8192)?;
    let pos=field::<3>(&part["vertices"],indices,n,w,false,b,c)?;
    let uv=field::<2>(&part["uv"],indices,n,w,false,b,c)?;
    orientation([tuple(&part["vertices"][indices[0]])?,tuple(&part["vertices"][indices[1]])?,
        tuple(&part["vertices"][indices[2]])?],pos,b,c)?;
    uv_orientation([tuple(&part["uv"][indices[0]])?,tuple(&part["uv"][indices[1]])?,
        tuple(&part["uv"][indices[2]])?],uv,b,c)?;
    push(output,"vertices",json!(pos))?;push(output,"uv",json!(uv))?;
    if !part["normals"].is_null(){field_append::<3>(&part["normals"],&mut output["normals"],indices,n,w,true,b,c)?;}
    if !part["tangents"].is_null(){field_append::<4>(&part["tangents"],&mut output["tangents"],indices,n,w,true,b,c)?;}
    push(output,"topologyVertices",json!(topology))?;push(output,"uvVertices",json!(uv_id))?;
    push(output,"sourceVertexWeights",ancestry(part,indices,w,b,c)?)?;
    let ids=rows(part,"joint_indices")?;let values=rows(part,"weights")?;
    let mut skin_law=None;let mut skin_axis=None;let mut skin_axis_domains=None;
    if !ids.is_empty()||!values.is_empty(){
        if ids.len()!=n||values.len()!=n{return Err("E_BINDING: complete original skin incidence".into());}
        let joints=source["joints"].as_array().ok_or("E_BINDING: actual original rig catalog")?.len();
        let palettes=[canonical_influence(part,indices[0],joints,b,c)?,
            canonical_influence(part,indices[1],joints,b,c)?,canonical_influence(part,indices[2],joints,b,c)?];
        b.reserve(u64::try_from(palettes[0].len())?.checked_mul(96).ok_or("E_LIMIT: original interior skin coefficients")?)?;
        let mut palette=palettes[0].clone();
        if palettes[1]!=palette||palettes[2]!=palette{
            // Varying corner weights must be proved against the actual bind
            // transforms; an absent bank cannot authorize any synthesized weight.
            if !source["inverse_bind_matrices"].is_array(){
                return Err("E_BINDING: nonuniform skin palette requires the original inverse-bind matrix bank for exact refinement".into());
            }
            let support=[indices[0],indices[1],indices[2],indices[0]];
            match diagonal_skin::native(source,part,support,b,c){
                Ok(true)=>{
                    skin_law=Some("certified-common-affine-across-original-influences");
                }
                Ok(false)=>return Err("E_INVARIANT: varying original interior supports were treated as uniform".into()),
                Err(error) if diagonal_skin::interior_relative_translation_possible(&error.to_string())=>{
                    let (law,axis,domains)=match diagonal_skin::native_interior_relative_translation(source,part,support,b,c){
                        Ok(())=>("certified-common-linear-with-independent-translations",None,None),
                        Err(error) if diagonal_skin::interior_grouped_possible(&error.to_string())=>
                            grouped_or_axis_skin(source,part,support,w,b,c)?,
                        Err(error)=>return Err(error),
                    };
                    palette=interpolated_palette(&palettes,w,b,c)?;
                    skin_law=Some(law);skin_axis=axis;skin_axis_domains=domains;
                }
                Err(error) if diagonal_skin::interior_grouped_possible(&error.to_string())=>{
                    let (law,axis,domains)=grouped_or_axis_skin(source,part,support,w,b,c)?;
                    palette=interpolated_palette(&palettes,w,b,c)?;
                    skin_law=Some(law);skin_axis=axis;skin_axis_domains=domains;
                }
                Err(error)=>return Err(error),
            }
        }else if source["inverse_bind_matrices"].is_array(){
            // Equal weight rows preserve affine interpolation, but a blend of
            // independently invertible joints can still collapse the face.
            // For an actual bound rig, certify the common map over its clock.
            let support=[indices[0],indices[1],indices[2],indices[0]];
            if diagonal_skin::native(source,part,support,b,c)?{
                return Err("E_INVARIANT: uniform interior interpolation changed its original palette law".into());
            }
        }
        push(output,"joint_indices",json!(palette.keys().collect::<Vec<_>>()))?;
        push(output,"weights",json!(palette.values().collect::<Vec<_>>()))?;
    }
    if part.get("texcoords").zip(part.get("uvSets")).is_some_and(|(a,z)|!a.is_null()&&!z.is_null()&&a!=z){
        return Err("E_BINDING: original named UV aliases disagree".into());
    }
    for key in ["texcoords","uvSets"]{
        if part[key].is_null(){continue;}
        for (name,values) in part[key].as_object().ok_or("E_BINDING: actual UV catalogue")?{
            field_append::<2>(values,&mut output[key][name],indices,n,w,false,b,c)?;
            if name=="0"&&output[key][name][index]!=json!(uv){return Err("E_BINDING: primary native UV aliases disagree".into());}
        }
    }
    if !part["colors"].is_null(){
        if let Some(sets)=part["colors"].as_object(){
            for (name,values) in sets{field_append::<4>(values,&mut output["colors"][name],indices,n,w,false,b,c)?;}
        }else{field_append::<4>(&part["colors"],&mut output["colors"],indices,n,w,false,b,c)?;}
    }
    if part.get("morphTargets").zip(part.get("morph_targets")).is_some_and(|(a,z)|a!=z){
        return Err("E_BINDING: original morph aliases disagree".into());
    }
    for key in ["morphTargets","morph_targets"]{
        if part[key].is_null(){continue;}
        let targets=part[key].as_array().ok_or("E_BINDING: original native morph target bank")?;
        for (i,target) in targets.iter().enumerate(){
            if target.as_object().is_none_or(|o|o.is_empty()||o.keys().any(|k|!matches!(k.as_str(),"positions"|"normals"|"tangents"))){
                return Err("E_SCOPE: unknown source morph field".into());
            }
            for field in ["positions","normals","tangents"]{
                if target[field].is_null(){continue;}
                if field!="positions"&&part[field].is_null(){return Err("E_BINDING: direction morph lacks its native base".into());}
                field_append::<3>(&target[field],&mut output[key][i][field],indices,n,w,field!="positions",b,c)?;
            }
        }
    }
    if output["surfaceInteriorSubdivisions"].is_null(){output["surfaceInteriorSubdivisions"]=json!([]);}
    let mut proof=json!({"schema":"asterion.surface-interior-subdivision/1",
        "originalRenderTriangle":indices,"insertedRenderVertex":index,"insertedTopologyVertex":topology,"insertedUvVertex":uv_id,
        "sourceBarycentric":w});
    if let Some(law)=skin_law{proof["skinLaw"]=json!(law);}
    if let Some(axis)=skin_axis{proof["actualPrincipalMomentAxis"]=json!(axis);}
    if let Some(count)=skin_axis_domains{proof["actualIndependentJointMomentDomains"]=json!(count);}
    push(output,"surfaceInteriorSubdivisions",proof)?;
    Ok(index)
}

pub(super) fn apply(source:&Value,scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=usize::try_from(scope["maximumInsertedVertices"].as_u64().filter(|v|*v>0).ok_or("E_LIMIT: bounded interior refinement")?)?;
    let w=weights(&scope["interiorBarycentric"],b,c)?;
    let mut selected=BTreeMap::<&str,Option<BTreeSet<&str>>>::new();
    for row in rows(scope,"regions")?{
        let name=id(row,"component")?;
        let labels=if row["faceLabels"].is_null(){None}else{
            let mut labels=BTreeSet::new();
            for label in rows(row,"faceLabels")?{
                b.charge(8,c)?;b.reserve(96)?;
                let label=label.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: selected native face role")?;
                if !labels.insert(label){return Err("E_SCOPE: duplicate selected native role".into());}
            }
            if labels.is_empty(){return Err("E_SCOPE: empty refinement region".into());}Some(labels)
        };
        if selected.insert(name,labels).is_some(){return Err("E_SCOPE: repeated component".into());}
    }
    let parts=rows(source,"components")?;let mut result=source.clone();
    let mut inserted=0usize;let mut reports=Vec::new();
    for (part_index,part) in parts.iter().enumerate(){
        let name=id(part,"id")?;let Some(labels)=selected.remove(name)else{continue;};
        let n=rows(part,"vertices")?.len();let faces=rows(part,"triangles")?;
        let face_labels=rows(part,"faceLabels")?;let lineage=rows(part,"sourceFaces")?;
        let topology=rows(part,"topologyVertices")?;let uv_ids=rows(part,"uvVertices")?;
        if topology.len()!=n||uv_ids.len()!=n||face_labels.len()!=faces.len()||lineage.len()!=faces.len(){
            return Err("E_BINDING: actual original face, vertex and atlas incidence".into());
        }
        let material=part.get("faceMaterials").filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==faces.len())
            .ok_or("E_BINDING: original face material incidence")).transpose()?;
        let ownership=part.get("faceOwnership").filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==faces.len())
            .ok_or("E_BINDING: original face ownership incidence")).transpose()?;
        let mut nt=next_id(topology)?;let mut nu=next_id(uv_ids)?;
        let mut out_faces=Vec::<[usize;3]>::new();let mut out_labels=Vec::new();let mut out_lineage=Vec::new();
        let mut out_materials=Vec::new();let mut out_owners=Vec::new();let mut out_charts=Vec::new();
        let mut child_ranges=Vec::new();let mut interiors=BTreeMap::new();let mut observed=BTreeSet::new();
        let mut edits=Vec::new();let mut retained=Vec::new();let mut next_face=0usize;
        b.reserve(u64::try_from(faces.len())?.checked_mul(384).ok_or("E_LIMIT: interior face selector and topology workspace")?)?;
        {
            let output=&mut result["components"][part_index];
            for chart in rows(part,"uvCharts")?{
                let first=usize::try_from(exact_id(&chart["firstFace"])?)?;
                let count=usize::try_from(exact_id(&chart["faceCount"])?)?;
                let end=first.checked_add(count).filter(|z|*z<=faces.len()&&count>0&&first==next_face)
                    .ok_or("E_UV: complete actual original chart partition")?;
                next_face=end;
                let chart_sources=rows(chart,"sourceFaces")?;
                if chart_sources.len()!=count{return Err("E_BINDING: exact original chart source lineage".into());}
                let start=out_faces.len();let mut out_chart_sources=Vec::new();
                for face in first..end{
                    b.charge(64,c)?;
                    let label=face_labels[face].as_str().ok_or("E_BINDING: actual original role")?;
                    let raw=faces[face].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual native triangle")?;
                    let tri=[vertex(&raw[0],n)?,vertex(&raw[1],n)?,vertex(&raw[2],n)?];
                    let child_first=out_faces.len();
                    let copies=if labels.as_ref().is_some_and(|set|!set.contains(label)){
                        out_faces.push(tri);retained.push([face,child_first]);1
                    }else{
                        observed.insert(label);
                        inserted=inserted.checked_add(1).filter(|v|*v<=maximum).ok_or("E_LIMIT: selected refinement vertex budget")?;
                        let m=refine_vertex(source,part,output,tri,n,w,nt,nu,b,c)?;
                        nt=nt.checked_add(1).ok_or("E_LIMIT: actual topology identity")?;
                        nu=nu.checked_add(1).ok_or("E_LIMIT: actual chart identity")?;
                        for side in 0..3{out_faces.push([tri[side],tri[(side+1)%3],m]);}
                        interiors.insert(face,w);
                        edits.push(json!({"sourceFace":face,"faces":[child_first,child_first+1,child_first+2],
                            "insertedVertex":m,"sourceBarycentric":w}));3
                    };
                    child_ranges.push(Children{first:child_first,count:copies,edge_offset:None,fraction:None});
                    for _ in 0..copies{
                        out_labels.push(face_labels[face].clone());out_lineage.push(lineage[face].clone());
                        out_chart_sources.push(chart_sources[face-first].clone());
                        if let Some(material)=material{out_materials.push(material[face].clone());}
                        if let Some(ownership)=ownership{out_owners.push(ownership[face].clone());}
                    }
                }
                let mut revised=chart.clone();revised["firstFace"]=json!(start);
                revised["faceCount"]=json!(out_faces.len()-start);revised["sourceFaces"]=Value::Array(out_chart_sources);out_charts.push(revised);
            }
            if next_face!=faces.len()||labels.as_ref().is_some_and(|v|v!=&observed)||edits.is_empty(){
                return Err("E_SCOPE: selected actual regions require complete source chart coverage".into());
            }
            output["topologyFaces"]=json!(out_faces.iter().map(|f|f.map(|i|output["topologyVertices"][i].clone())).collect::<Vec<_>>());
            output["triangles"]=json!(out_faces);output["faceLabels"]=Value::Array(out_labels);
            output["sourceFaces"]=Value::Array(out_lineage);output["uvCharts"]=Value::Array(out_charts);
            if material.is_some(){output["faceMaterials"]=Value::Array(out_materials);}
            if ownership.is_some(){output["faceOwnership"]=Value::Array(out_owners);}
        }
        let (bindings,semantic)=semantic_refinement::triangle_bindings_with_interiors(&result,part_index,&child_ranges,&interiors,b,c)?;
        if !bindings.is_null(){result["semanticBindings"]=bindings;}
        reports.push(json!({"component":name,"operation":"interior-face-star-subdivision","edits":edits,
            "retainedFaceIndicesBeforeAfter":retained,"nativeTriangleSemanticRefinement":semantic,
            "positionField":"exact original affine domain","sourceAuthority":"pinned original faces and material coordinates"}));
    }
    if !selected.is_empty()||inserted==0{return Err("E_SCOPE: no actual native faces selected for refinement".into());}
    let updated=rows(&result,"components")?.iter().map(|part|{
        let mut row=json!({"id":part["id"],"topologyVertices":part["topologyVertices"],"uvVertices":part["uvVertices"],
            "sourceVertexWeights":part["sourceVertexWeights"],"sourceFaces":part["sourceFaces"],"charts":part["uvCharts"]});
        for (native,export) in [("surfaceFeatureRefinements","refinedFeatures"),("surfacePositionMorphRefinements","positionMorphRefinements"),
            ("surfaceEdgeSubdivisions","edgeSubdivisions"),("surfaceInteriorSubdivisions","interiorSubdivisions")]{
            if !part[native].is_null(){row[export]=part[native].clone();}
        }row
    }).collect::<Vec<_>>();
    result["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":updated});
    Ok(json!({"asset":result,"changedVertices":0,"topologyChanges":reports,"insertedVertices":inserted,
        "untargetedState":"original vertices and unselected face fields retained without recomputation","authority":"pinned-prior-native-surface"}))
}

/// Independent actual decoded fields, not the editor's emitted success
/// flag. All authored morph coefficient fields use the same parent domain.
fn compare_encoded<const N:usize>(expected:&Value,actual:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original=expected.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: complete pinned original vertex field")?;
    let reopened=actual.as_array().filter(|v|v.len()==n).ok_or("E_EXPORT: complete independently reopened vertex field")?;
    for (a,z) in original.iter().zip(reopened){
        b.charge(u64::try_from(N)?*24,c)?;
        let a=tuple::<N>(a)?;let z=tuple::<N>(z)?;
        for k in 0..N{if encoded(a[k])?!=z[k]{return Err("E_EXPORT: original interior refinement source field changed".into());}}
    }
    Ok(())
}
fn verify_field<const N:usize>(actual:&Value,ids:[usize;3],m:usize,n:usize,w:Point,constant:bool,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let out=field::<N>(actual,ids,n,w,constant,b,c)?;
    let mid=tuple::<N>(&actual[m])?;
    if out!=mid||mid.iter().any(|v|f64::from(*v as f32)!=*v){
        return Err("E_EXPORT: independently reopened interior attribute changed its original material coordinates".into());
    }
    Ok(())
}
/// Bind exact active playback, in addition to the static morph accessors
/// checked by observe. The owned E03 mesh instance has no translation/scale/
/// rotation channels; arbitrary independent motion belongs to its real rig.
pub(crate) fn verify_active_component_program<'a>(asset:&Value,glb:&'a Value,component:&Value,mesh:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<morph_path::Track<'a>>>{
    let Some(_)=component.get("surfaceInteriorSubdivisions").filter(|v|!v.is_null())else{return Ok(None);};
    b.with_live_scope(|b|{
        let mut found=None;
        for node in rows(glb,"nodes")?{
            b.charge(16,c)?;
            if node["mesh"].as_u64()==Some(u64::try_from(mesh)?)&&found.replace(exact_id(&node["index"])?).is_some(){
                return Err("E_EXPORT: independent protected interior mesh is multiply instanced".into());
            }
        }
        let node=found.ok_or("E_EXPORT: actual protected interior instance cannot be located")?;
        for clip in glb["animations"].as_array().into_iter().flatten(){
            for channel in rows(clip,"channels")?{
                b.charge(16,c)?;
                if channel["target"]["node"].as_u64()==Some(node)&&channel["target"]["path"]!="weights"{
                    return Err("E_EXPORT: independently reopened protected surface moved outside its authorized rig or morph".into());
                }
            }
        }
        let authored=morph_path::native_track(&asset["timeline"],component,b,c)?;
        morph_path::reopened_track(glb,mesh,component,authored.as_ref(),b,c)
    })
}

pub(crate) fn observe(component:&Value,decoded:&Value,joints:&[Vec<usize>],skin:&[Vec<f64>],scene:Option<(&Value,&Value)>,track:Option<&morph_path::Track<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(history)=component.get("surfaceInteriorSubdivisions").filter(|v|!v.is_null())else{return Ok(Value::Null);};
    let history=history.as_array().ok_or("E_BINDING: actual retained interior subdivision history")?;
    let n=rows(decoded,"vertices")?.len();let topology=rows(component,"topologyVertices")?;let uv=rows(component,"uvVertices")?;
    if topology.len()!=n||uv.len()!=n||history.len()>n||joints.len()!=skin.len()||!joints.is_empty()&&joints.len()!=n{
        return Err("E_EXPORT: complete actual interior refinement incidence".into());
    }
    let tex=decoded["texcoords"].as_object().ok_or("E_EXPORT: independently decoded UV catalogue")?;
    let colors=decoded["colors"].as_object().ok_or("E_EXPORT: independently decoded color catalogue")?;
    let targets=decoded["morphTargets"].as_array().ok_or("E_EXPORT: independently decoded morph catalogue")?;
    let expected=component.get("morphTargets").or_else(||component.get("morph_targets")).and_then(Value::as_array);
    if targets.len()!=expected.map_or(0,Vec::len)||!tex.contains_key("0"){return Err("E_EXPORT: actual interior morph or primary UV catalogue changed".into());}
    let native_uv=component["texcoords"].as_object().or_else(||component["uvSets"].as_object());
    let native_colors=component["colors"].as_object();
    let expected_uv=native_uv.map_or(1,|v|v.len()+usize::from(!v.contains_key("0")));
    let expected_colors=native_colors.map_or(usize::from(component["colors"].is_array()),|v|v.len());
    if tex.len()!=expected_uv||colors.len()!=expected_colors||(component["tangents"].is_null()!=decoded["tangents"].is_null()){
        return Err("E_EXPORT: actual reopened interior attribute catalogue changed".into());
    }
    compare_encoded::<2>(&component["uv"],tex.get("0").ok_or("E_EXPORT: primary UV disappeared")?,n,b,c)?;
    if let Some(sets)=native_uv{for (key,values) in sets{
        compare_encoded::<2>(values,tex.get(key).ok_or("E_EXPORT: actual retained named UV set disappeared")?,n,b,c)?;
    }}
    if let Some(sets)=native_colors{for (key,values) in sets{
        compare_encoded::<4>(values,colors.get(key).ok_or("E_EXPORT: actual retained named color set disappeared")?,n,b,c)?;
    }}else if component["colors"].is_array(){compare_encoded::<4>(&component["colors"],colors.get("0").ok_or("E_EXPORT: primary color disappeared")?,n,b,c)?;}
    if !component["normals"].is_null(){compare_encoded::<3>(&component["normals"],&decoded["normals"],n,b,c)?;}
    if !component["tangents"].is_null(){compare_encoded::<4>(&component["tangents"],&decoded["tangents"],n,b,c)?;}
    if let Some(original)=expected{
        let defaults=decoded["morphWeights"].as_array().filter(|v|v.len()==targets.len()).ok_or("E_EXPORT: actual default morph weights")?;
        let planned=component.get("morphWeights").or_else(||component.get("morph_weights")).filter(|v|!v.is_null())
            .map(|v|v.as_array().filter(|v|v.len()==targets.len()).ok_or("E_BINDING: original default morph weight incidence")).transpose()?;
        for (i,(a,z)) in original.iter().zip(targets).enumerate(){
            let weight=if let Some(values)=planned{exact_scalar(&values[i])?}else{0.};
            if encoded(weight)?!=exact_scalar(&defaults[i])?{return Err("E_EXPORT: actual default morph weight changed".into());}
            for field in ["positions","normals","tangents"]{
                if a[field].is_null()!=z[field].is_null(){return Err("E_EXPORT: actual morph coefficient field changed".into());}
                if !a[field].is_null(){compare_encoded::<3>(&a[field],&z[field],n,b,c)?;}
            }
        }
    }
    let mut seen=BTreeSet::new();let mut common_skin_domains=0usize;let mut moving_skin_domains=0usize;let mut grouped_skin_domains=0usize;let mut grouped_cells=0usize;let mut axial_domains=0usize;let mut independent_axis_domains=0usize;let mut lit_axis_domains=0usize;let mut lit_frame_domains=0usize;
    for row in history{
        b.charge(128,c)?;b.reserve(96)?;
        if row["schema"]!="asterion.surface-interior-subdivision/1"{return Err("E_BINDING: actual interior history schema".into());}
        let m=usize::try_from(exact_id(&row["insertedRenderVertex"])?)?;
        let a=row["originalRenderTriangle"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual original triangle identity")?;
        let ids=[usize::try_from(exact_id(&a[0])?)?,usize::try_from(exact_id(&a[1])?)?,usize::try_from(exact_id(&a[2])?)?];
        if m>=n||ids.iter().any(|v|*v>=m)||ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]||!seen.insert(m)
            ||topology[m]!=row["insertedTopologyVertex"]||uv[m]!=row["insertedUvVertex"]{
            return Err("E_BINDING: actual retained interior source and inserted vertex identities".into());
        }
        let w=weights(&row["sourceBarycentric"],b,c)?;
        verify_field::<3>(&decoded["vertices"],ids,m,n,w,false,b,c)?;
        if !component["normals"].is_null(){verify_field::<3>(&decoded["normals"],ids,m,n,w,true,b,c)?;}
        if !component["tangents"].is_null(){verify_field::<4>(&decoded["tangents"],ids,m,n,w,true,b,c)?;}
        orientation([tuple(&decoded["vertices"][ids[0]])?,tuple(&decoded["vertices"][ids[1]])?,
            tuple(&decoded["vertices"][ids[2]])?],tuple(&decoded["vertices"][m])?,b,c)?;
        uv_orientation([tuple(&tex.get("0").ok_or("E_EXPORT: primary UV disappeared")?[ids[0]])?,tuple(&tex.get("0").ok_or("E_EXPORT: primary UV disappeared")?[ids[1]])?,tuple(&tex.get("0").ok_or("E_EXPORT: primary UV disappeared")?[ids[2]])?],
            tuple(&tex.get("0").ok_or("E_EXPORT: primary UV disappeared")?[m])?,b,c)?;
        for uv in tex.values(){verify_field::<2>(uv,ids,m,n,w,false,b,c)?;}
        for color in colors.values(){verify_field::<4>(color,ids,m,n,w,false,b,c)?;}
        for target in targets{
            for field in ["positions","normals","tangents"]{
                if !target[field].is_null(){verify_field::<3>(&target[field],ids,m,n,w,field!="positions",b,c)?;}
            }
        }
        match row["skinLaw"].as_str(){
            Some("certified-common-affine-across-original-influences")=>{
                let (asset,glb)=scene.ok_or("E_EXPORT: common-affine interior refinement requires the actual reopened scene")?;
                if joints.is_empty()||joints[ids[0]]!=joints[m]||skin[ids[0]]!=skin[m]||
                    !ids.iter().any(|&j|joints[j]!=joints[m]||skin[j]!=skin[m]){
                    return Err("E_EXPORT: common-affine interior subdivision lost the elected original palette or its independent supports".into());
                }
                let corners=[ids[0],ids[1],ids[2],m];
                diagonal_skin::bind_wire_palette(component,decoded,corners,b,c)?;
                diagonal_skin::reopen(asset,glb,decoded,corners,b,c)?;
                common_skin_domains=common_skin_domains.checked_add(1).ok_or("E_LIMIT: reopened interior common-affine domains")?;
            },
            Some(law @ ("certified-common-linear-with-independent-translations"|
                "certified-grouped-linear-over-independent-articulated-hierarchies"|
                "certified-varying-rotation-axial-moments-unlit"|
                "certified-varying-rotation-independent-moments-unlit"|
                "certified-varying-rotation-moments-with-axial-lit-normal"|
                "certified-varying-rotation-moments-with-mirror-balanced-lit-frame"))=>{
                let (asset,glb)=scene.ok_or("E_EXPORT: moving interior refinement requires the actual reopened scene")?;
                if joints.is_empty(){return Err("E_EXPORT: independently reopened moving-interior lost original supports".into());}
                let corners=[ids[0],ids[1],ids[2],m];
                diagonal_skin::bind_wire_palette(component,decoded,corners,b,c)?;
                let grouped=law=="certified-grouped-linear-over-independent-articulated-hierarchies";
                let axial=law=="certified-varying-rotation-axial-moments-unlit";
                let independent_axes=law=="certified-varying-rotation-independent-moments-unlit";
                let frame=law=="certified-varying-rotation-moments-with-mirror-balanced-lit-frame";
                let lit=frame||law=="certified-varying-rotation-moments-with-axial-lit-normal";
                if lit&&frame==decoded["tangents"].is_null(){
                    return Err("E_EXPORT: active tangent frame does not match the retained lit rotating proof class".into());
                }
                if independent_axes||lit{
                    let expected=if lit{RotatingAppearance::AxialNormal}else{RotatingAppearance::Unlit};
                    if b.with_live_scope(|b|rotating_appearance(asset,component,Some(glb),b,c))?!=expected{
                        return Err("E_EXPORT: actual rotating interior material class differs from the original proof".into());
                    }
                    let count=diagonal_skin::reopen_interior_independent_moments(asset,glb,decoded,corners,w,lit.then_some(track),b,c)?;
                    if row["actualIndependentJointMomentDomains"].as_u64()!=Some(u64::try_from(count)?){
                        return Err("E_EXPORT: independently recovered fixed-axis support roster differs from protected source".into());
                    }
                    if lit{
                        lit_axis_domains=lit_axis_domains.checked_add(1)
                            .ok_or("E_LIMIT: reopened lit rotating interior moment domains")?;
                        if frame{lit_frame_domains=lit_frame_domains.checked_add(1)
                            .ok_or("E_LIMIT: reopened lit rotating tangent frame domains")?;}
                    }
                    else{independent_axis_domains=independent_axis_domains.checked_add(1)
                        .ok_or("E_LIMIT: reopened independent axes interior moment domains")?;}
                }else if axial{
                    if b.with_live_scope(|b|rotating_appearance(asset,component,Some(glb),b,c))?!=RotatingAppearance::Unlit{
                        return Err("E_EXPORT: actual axial interior positional proof requires unlit material".into());
                    }
                    let axis=diagonal_skin::reopen_interior_axis_moments(asset,glb,decoded,corners,w,b,c)?;
                    if row["actualPrincipalMomentAxis"].as_u64()!=Some(u64::try_from(axis)?){
                        return Err("E_EXPORT: independently recovered rotation axis differs from protected interior source".into());
                    }
                    axial_domains=axial_domains.checked_add(1).ok_or("E_LIMIT: reopened rotating interior moment domains")?;
                }else if grouped{
                    let cells=diagonal_skin::reopen_interior_grouped(asset,glb,decoded,corners,b,c)?;
                    grouped_skin_domains=grouped_skin_domains.checked_add(1).ok_or("E_LIMIT: reopened grouped interior domains")?;
                    grouped_cells=grouped_cells.checked_add(cells).ok_or("E_LIMIT: reopened grouped interior rank cells")?;
                }else{diagonal_skin::reopen_interior_relative_translation(asset,glb,decoded,corners,b,c)?;}
                b.with_live_scope(|b|{
                    let source=[actual_palette(&joints[ids[0]],&skin[ids[0]],b,c)?,
                        actual_palette(&joints[ids[1]],&skin[ids[1]],b,c)?,actual_palette(&joints[ids[2]],&skin[ids[2]],b,c)?];
                    let inserted=actual_palette(&joints[m],&skin[m],b,c)?;
                    if interpolated_palette(&source,w,b,c)?!=inserted{
                        return Err("E_EXPORT: the independently decoded moving joint offset field changed inside the original face".into());
                    }
                    Ok(())
                })?;
                if !grouped&&!axial&&!independent_axes&&!lit{moving_skin_domains=moving_skin_domains.checked_add(1).ok_or("E_LIMIT: reopened translating interior domains")?;}
            },
            None if row["skinLaw"].is_null()=>{
                if !joints.is_empty()&&ids.iter().any(|&v|joints[v]!=joints[m]||skin[v]!=skin[m]){
                    return Err("E_EXPORT: independently reopened interior skin palette changed the articulated material domain".into());
                }
                if let Some((asset,glb))=scene.filter(|(asset,_)|asset["inverse_bind_matrices"].is_array()){
                    if component["joint_indices"].as_array().is_some_and(|rows|!rows.is_empty()){
                        if joints.is_empty(){return Err("E_EXPORT: independently reopened uniform interior lost its original skin".into());}
                        let corners=[ids[0],ids[1],ids[2],m];
                        diagonal_skin::bind_wire_palette(component,decoded,corners,b,c)?;
                        diagonal_skin::reopen_uniform(asset,glb,decoded,corners,b,c)?;
                    }
                }
            },
            _=>return Err("E_EXPORT: unknown retained interior skin law".into()),
        }
    }
    b.reserve(512)?;
    Ok(json!({"schema":"asterion.reopened-interior-subdivision-observation/1","actualSubdivisions":history.len(),
        "decodedUvSets":tex.len(),"decodedColorSets":colors.len(),"decodedMorphTargets":targets.len(),
        "effectiveSkinCompared":!joints.is_empty(),"actualCommonAffineInteriorDomains":common_skin_domains,
        "actualCommonLinearIndependentTranslationInteriorDomains":moving_skin_domains,
        "actualGroupedIndependentArticulationInteriorDomains":grouped_skin_domains,"actualGroupedInteriorRankCells":grouped_cells,
        "actualVaryingRotationalMomentUnlitDomains":axial_domains,
        "actualVaryingIndependentAxisMomentUnlitDomains":independent_axis_domains,
        "actualVaryingRotationalMomentLitNormalDomains":lit_axis_domains,
        "actualVaryingRotationalMomentLitTangentFrameDomains":lit_frame_domains}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn fixture()->Value{
        json!({"joints":[{"id":"root"},{"id":"child"}],"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[0.,-2.,0.]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "tangents":[[1.,0.,0.,1.],[1.,0.,0.,1.],[1.,0.,0.,1.],[1.,0.,0.,1.]],
            "uv":[[0.,0.],[1.,0.],[0.,1.],[0.,-1.]],"texcoords":{"1":[[0.,0.],[2.,0.],[0.,2.],[0.,-2.]]},
            "colors":{"0":[[0.,0.,0.,1.],[1.,0.,0.,1.],[0.,1.,0.,1.],[0.,0.,1.,1.]]},
            "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,2.],[0.,0.,4.],[0.,0.,8.]],
                "normals":[[0.,0.5,0.],[0.,0.5,0.],[0.,0.5,0.],[0.,0.5,0.]]}],"morphWeights":[0.5],
            "joint_indices":[[0,1],[0,1],[0,1],[0]],"weights":[[0.75,0.25],[0.75,0.25],[0.75,0.25],[1.]],
            "triangles":[[0,1,2],[1,0,3]],"topologyFaces":[[0,1,2],[1,0,3]],
            "faceLabels":["selected","unselected"],"faceOwnership":["cloth","body"],"faceMaterials":[1,2],
            "topologyVertices":[0,1,2,3],"uvVertices":[0,1,2,3],"sourceVertexWeights":[[[0,1.]],[[1,1.]],[[2,1.]],[[3,1.]]],
            "sourceFaces":[[0],[1]],"uvCharts":[{"firstFace":0,"faceCount":2,"sourceFaces":[0,1]}]}],
            "semanticBindings":[{"component":"surface","triangle":0,"target":"identity-mark",
                "locator":{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.5,0.25,0.25]}},
                {"component":"surface","triangle":1,"target":"unselected"}],"extras":{}})
    }
    fn scope()->Value{json!({"maximumInsertedVertices":1,"regions":[{"component":"surface","faceLabels":["selected"]}]})}
    #[test]
    fn interior_vertex_reuses_an_original_palette_only_for_actual_equivalent_joint_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut source=fixture();
        let joint=|name:&str,parent:Value,x:f64|json!({"id":name,"parent":parent,"translation":[x,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let inverse=|x:f64|[[1.,0.,0.,x],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let flat=|m:[[f64;4];4]|(0..4).flat_map(|j|(0..4).map(move|i|m[i][j])).collect::<Vec<_>>();
        let authored=|id:&str,x:f64|json!({"target":{"kind":"joint","id":id},"path":"translation","interpolation":"LINEAR",
            "samples":[[x,0.,0.],[x+1.,0.,0.]]});
        source["joints"]=json!([joint("root",Value::Null,0.),joint("a",json!(0),1.),joint("z",json!(0),2.)]);
        source["inverse_bind_matrices"]=json!([inverse(0.),inverse(-1.),inverse(-2.)]);
        source["timeline"]=json!({"times":[0.,1.],"channels":[authored("a",1.),authored("z",2.)]});
        source["components"][0]["joint_indices"]=json!([[1],[2],[1,2],[0]]);
        source["components"][0]["weights"]=json!([[1.],[1.],[0.25,0.75],[1.]]);
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let part=&edited["asset"]["components"][0];
        assert_eq!(part["joint_indices"][4],json!([1]));
        assert_eq!(part["weights"][4],json!([1.]));
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["skinLaw"],"certified-common-affine-across-original-influences");
        let mut decoded=part.clone();decoded["texcoords"]["0"]=part["uv"].clone();
        decoded["jointSets"]=json!({"0":[[1,0,0,0],[2,0,0,0],[1,2,0,0],[0,0,0,0],[1,0,0,0]]});
        decoded["weightSets"]=json!({"0":[[1.,0.,0.,0.],[1.,0.,0.,0.],[0.25,0.75,0.,0.],[1.,0.,0.,0.],[1.,0.,0.,0.]]});
        let node=|idx:usize,id:&str,x:f64,children:Value|json!({"name":id,"index":idx,"children":children,
            "translation":[x,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let channel=|node:usize,x:f64|json!({"target":{"node":node,"path":"translation"},"times":[0.,1.],
            "sampleWidth":3,"interpolation":"LINEAR","samples":[[x,0.,0.],[x+1.,0.,0.]]});
        let mut glb=json!({"nodes":[node(0,"root",0.,json!([1,2])),node(1,"a",1.,json!([])),node(2,"z",2.,json!([]))],
            "document":{"nodes":[{},{},{}]},
            "skins":[{"joints":[0,1,2],"inverseBindMatrices":[flat(inverse(0.)),flat(inverse(-1.)),flat(inverse(-2.))]}],
            "animations":[{"channels":[channel(1,1.),channel(2,2.)]}]});
        let ids=vec![vec![1],vec![2],vec![1,2],vec![0],vec![1]];
        let weights=vec![vec![1.],vec![1.],vec![0.25,0.75],vec![1.],vec![1.]];
        let read=observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualCommonAffineInteriorDomains"],1);
        glb["animations"][0]["channels"][1]["samples"][1][0]=json!(3.125);
        assert!(observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).is_err());
        source["timeline"]["channels"][1]["samples"][1][0]=json!(3.125);
        source["timeline"]["channels"][1]["times"]=json!([0.,2.]);
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let part=&edited["asset"]["components"][0];
        assert_eq!(part["joint_indices"][4],json!([1,2]));
        assert_eq!(part["weights"][4],json!([0.5625,0.4375]));
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["skinLaw"],"certified-common-linear-with-independent-translations");
        let mut decoded=part.clone();decoded["texcoords"]["0"]=part["uv"].clone();
        decoded["jointSets"]=json!({"0":[[1,0,0,0],[2,0,0,0],[1,2,0,0],[0,0,0,0],[1,2,0,0]]});
        decoded["weightSets"]=json!({"0":[[1.,0.,0.,0.],[1.,0.,0.,0.],[0.25,0.75,0.,0.],[1.,0.,0.,0.],[0.5625,0.4375,0.,0.]]});
        glb["animations"][0]["channels"][1]["times"]=json!([0.,2.]);
        let ids=vec![vec![1],vec![2],vec![1,2],vec![0],vec![1,2]];
        let mut weights=vec![vec![1.],vec![1.],vec![0.25,0.75],vec![1.],vec![0.5625,0.4375]];
        let read=observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualCommonLinearIndependentTranslationInteriorDomains"],1);
        let mut substituted=part.clone();
        substituted["weights"][4]=json!([0.5,0.5]);
        decoded["weightSets"]["0"][4]=json!([0.5,0.5,0.,0.]);
        weights[4]=vec![0.5,0.5];
        assert!(observe(&substituted,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).is_err());
        decoded["weightSets"]["0"][4]=json!([0.5625,0.4375,0.,0.]);
        weights[4]=vec![0.5625,0.4375];
        let angular=|sign:f64|json!([[0.,0.,0.,sign],[0.,0.,sign,0.]]);
        for (index,id,sign) in [(1,"a",1.),(2,"z",-1.)]{
            source["timeline"]["channels"].as_array_mut().unwrap().push(json!({
                "target":{"kind":"joint","id":id},"path":"rotation","times":[0.,2.],
                "interpolation":"LINEAR","samples":angular(sign)}));
            glb["animations"][0]["channels"].as_array_mut().unwrap().push(json!({
                "target":{"node":index,"path":"rotation"},"times":[0.,2.],"sampleWidth":4,
                "interpolation":"LINEAR","samples":angular(sign)}));
        }
        let rotating=apply(&source,&scope(),&mut b,&c).unwrap();
        let rotating_part=&rotating["asset"]["components"][0];
        let read=observe(rotating_part,&decoded,&ids,&weights,Some((&rotating["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualCommonLinearIndependentTranslationInteriorDomains"],1);
        source["timeline"]["channels"][3]["samples"][1]=json!([-1.,0.,0.,0.]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
        source["timeline"]["channels"][3]["samples"]=angular(-1.);
        source["joints"][2]["scale"]=json!([1.125,1.,1.]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
        let z_inverse=[[0.5,0.,0.,-1.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["joints"][2]["scale"]=json!([2.,1.,1.]);
        source["inverse_bind_matrices"][2]=json!(z_inverse);
        glb["nodes"][2]["scale"]=json!([2.,1.,1.]);
        glb["skins"][0]["inverseBindMatrices"][2]=json!(flat(z_inverse));
        for (index,id,multiplier) in [(1,"a",1.),(2,"z",2.)]{
            let samples=[[multiplier,1.,1.],[1.25*multiplier,0.875,1.]];
            source["timeline"]["channels"].as_array_mut().unwrap().push(json!({
                "target":{"kind":"joint","id":id},"path":"scale","times":[0.,1.],
                "interpolation":"LINEAR","samples":samples}));
            glb["animations"][0]["channels"].as_array_mut().unwrap().push(json!({
                "target":{"node":index,"path":"scale"},"times":[0.,1.],"sampleWidth":3,
                "interpolation":"LINEAR","samples":samples}));
        }
        let stretching=apply(&source,&scope(),&mut b,&c).unwrap();
        let stretching_part=&stretching["asset"]["components"][0];
        let read=observe(stretching_part,&decoded,&ids,&weights,Some((&stretching["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualCommonLinearIndependentTranslationInteriorDomains"],1);
        source["timeline"]["channels"][5]["samples"][1][0]=json!(2.625);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
    }

    #[test]
    fn actual_uniform_interior_skin_must_reopen_a_nonsingular_blend_over_the_authored_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let mut source=fixture();
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        source["joints"]=json!([joint("root",Value::Null),joint("child",json!(0))]);
        let bind=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["inverse_bind_matrices"]=json!([bind,bind]);
        source["lengthUnit"]=json!("m");
        source["matrixConvention"]=json!("row-major");
        source["skinConvention"]=json!("world-joint-times-inverse-bind");
        source["componentCoordinates"]=json!("bind-world");
        source["materials"]=json!([{"id":"surface-matte","base_color":[1.,1.,1.,1.]}]);
        source["components"][0]["material"]=json!(0);
        source["components"][0]["faceMaterials"]=json!([0,0]);
        source["components"][0]["weights"]=json!([[0.5,0.5],[0.5,0.5],[0.5,0.5],[1.]]);
        let ticks=|n:u64|json!({"numerator":n,"denominator":1});
        let z=f64::from(0.38268343f32);let w=f64::from(0.9238795f32);
        source["timeline"]=json!({"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "times":[ticks(0),ticks(1)],"duration":ticks(1),"channels":[
                {"target":{"kind":"joint","id":"child"},"path":"rotation",
                    "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,z,w]]}]});
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let reopen=|asset:&Value,b:&mut Budget|->Result<Value>{
            let encoded=crate::owned_codec::encode(&codec,&json!({"media":asset}),b,&c)?;
            crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),b,&c)
        };
        let ids=vec![vec![0,1],vec![0,1],vec![0,1],vec![0],vec![0,1]];
        let weights=vec![vec![0.5,0.5],vec![0.5,0.5],vec![0.5,0.5],vec![1.],vec![0.5,0.5]];
        let observe_actual=|asset:&Value,glb:&Value,b:&mut Budget|->Result<Value>{
            observe(&asset["components"][0],&glb["parts"][0],&ids,&weights,Some((asset,glb)),None,b,&c)
        };
        let asset=&edited["asset"];
        let glb=reopen(asset,&mut b).unwrap();
        assert_eq!(observe_actual(asset,&glb,&mut b).unwrap()["actualSubdivisions"],1);

        // Both actual joint matrices stay invertible. At the final key the
        // equal blend of identity and a 180-degree Z rotation collapses XY.
        let collapse=json!([0.,0.,1.,0.]);
        source["timeline"]["channels"][0]["samples"][1]=collapse.clone();
        let failed_source=apply(&source,&scope(),&mut b,&c).unwrap_err();
        assert!(failed_source.to_string().contains("uniform skin collapses"));
        // Reopen genuine bytes with the same exact bad key and all unchanged
        // subdivisions/weights. Reject the collapse independently, not merely
        // because a key differs from the native asset being compared.
        let mut altered=asset.clone();
        altered["timeline"]["channels"][0]["samples"][1]=collapse;
        let glb=reopen(&altered,&mut b).unwrap();
        let failed_reopen=observe_actual(&altered,&glb,&mut b).unwrap_err();
        assert!(failed_reopen.to_string().contains("uniform skin collapses"));
    }

    #[test]
    fn protected_interior_checks_actual_active_morph_clock_and_component_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut source=fixture();
        source["timeline"]["channels"]=json!([{"target":{"kind":"component","id":"surface"},"path":"weights",
            "times":[0.,1.],"samples":[[0.],[0.5]],"interpolation":"LINEAR"}]);
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let asset=&edited["asset"];let part=&asset["components"][0];
        let mut reopened=json!({"nodes":[{"index":0,"mesh":0}],"animations":[{"channels":[
            {"target":{"node":0,"path":"weights"},"times":[0.,1.],"samples":[[0.],[0.5]],"sampleWidth":1,"interpolation":"LINEAR"}
        ]}]});
        verify_active_component_program(asset,&reopened,part,0,&mut b,&c).unwrap();
        reopened["animations"][0]["channels"][0]["samples"][1][0]=json!(0.75);
        assert!(verify_active_component_program(asset,&reopened,part,0,&mut b,&c).is_err());
        reopened["animations"][0]["channels"][0]["samples"][1][0]=json!(0.5);
        reopened["animations"][0]["channels"].as_array_mut().unwrap().push(json!({
            "target":{"node":0,"path":"translation"},"times":[0.,1.],
            "samples":[[0.,0.,0.],[0.5,0.,0.]],"sampleWidth":3,"interpolation":"LINEAR"}));
        assert!(verify_active_component_program(asset,&reopened,part,0,&mut b,&c).is_err());
    }

    #[test]
    fn varying_interior_rotation_weights_preserve_exact_axial_moments_but_not_lit_appearance(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut source=fixture();
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        source["joints"]=json!([joint("root",Value::Null),joint("a",json!(0)),joint("b",json!(0))]);
        let bind=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["inverse_bind_matrices"]=json!(vec![bind;3]);
        source["components"][0]["vertices"]=json!([[0.,0.,0.],[0.,0.,2.],[2.,0.,0.],[0.,-2.,0.]]);
        source["components"][0]["joint_indices"]=json!([[1,2],[1],[1,2],[0]]);
        source["components"][0]["weights"]=json!([[0.25,0.75],[1.],[0.5,0.5],[1.]]);
        source["components"][0]["faceMaterials"]=json!([0,0]);
        let unlit=json!({"name":"authored-unlit","extensions":{"KHR_materials_unlit":{}}});
        source["materials"]=json!([{"id":"authored-unlit","gltf":unlit}]);
        let sz=f64::from(0.38268343f32);let cz=f64::from(0.9238795f32);
        let angular=|id:&str,sign:f64,end:f64|json!({"target":{"kind":"joint","id":id},"path":"rotation",
            "times":[0.,end],"interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,sign*sz,cz]]});
        source["timeline"]["channels"]=json!([angular("a",1.,1.),angular("b",-1.,2.)]);

        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let part=&edited["asset"]["components"][0];
        assert_eq!(part["joint_indices"][4],json!([1,2]));
        assert_eq!(part["weights"][4],json!([0.5,0.5]));
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["actualPrincipalMomentAxis"],2);
        let mut decoded=part.clone();decoded["texcoords"]["0"]=part["uv"].clone();
        decoded["jointSets"]=json!({"0":[[1,2,0,0],[1,0,0,0],[1,2,0,0],[0,0,0,0],[1,2,0,0]]});
        decoded["weightSets"]=json!({"0":[[0.25,0.75,0.,0.],[1.,0.,0.,0.],[0.5,0.5,0.,0.],[1.,0.,0.,0.],[0.5,0.5,0.,0.]]});
        let ids=vec![vec![1,2],vec![1],vec![1,2],vec![0],vec![1,2]];
        let weights=vec![vec![0.25,0.75],vec![1.],vec![0.5,0.5],vec![1.],vec![0.5,0.5]];
        let node=|idx:usize,id:&str,children:Value|json!({"name":id,"index":idx,"children":children,
            "translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let tracks=source["timeline"]["channels"].as_array().unwrap().iter().enumerate().map(|(i,row)|{
            json!({"target":{"node":i+1,"path":row["path"]},"times":row["times"],"interpolation":row["interpolation"],
                "sampleWidth":4,"samples":row["samples"]})
        }).collect::<Vec<_>>();
        let flat=(0..4).flat_map(|j|(0..4).map(move|i|bind[i][j])).collect::<Vec<_>>();
        let mut glb=json!({"nodes":[node(0,"root",json!([1,2])),node(1,"a",json!([])),node(2,"b",json!([]))],
            "document":{"nodes":[{},{},{}],"materials":[unlit]},
            "skins":[{"joints":[0,1,2],"inverseBindMatrices":vec![flat;3]}],
            "animations":[{"channels":tracks}]});
        let read=observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualVaryingRotationalMomentUnlitDomains"],1);
        glb["document"]["materials"][0]["extensions"]=Value::Null;
        assert!(observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).is_err());

        // The same positional law now preserves the actual lit normal:
        // each independently rotating joint fixes z, despite different
        // clocks and weight palettes. A material that consumes tangent
        // space, or a differently oriented normal, is not equivalent.
        source["materials"][0]=json!({"id":"authored-lit","base_color":[1.,1.,1.,1.],"metallic":0.});
        glb["document"]["materials"][0]=json!({"name":"authored-lit","pbrMetallicRoughness":{
            "metallicFactor":0.,"baseColorFactor":[1.,1.,1.,1.]}});
        source["components"][0].as_object_mut().unwrap().remove("tangents");
        source["components"][0]["morphTargets"][0].as_object_mut().unwrap().remove("normals");
        let lit=apply(&source,&scope(),&mut b,&c).unwrap();
        let lit_part=&lit["asset"]["components"][0];
        let mut lit_decoded=lit_part.clone();
        for field in ["texcoords","jointSets","weightSets"]{lit_decoded[field]=decoded[field].clone();}
        let lit_read=observe(lit_part,&lit_decoded,&ids,&weights,Some((&lit["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(lit_read["actualVaryingRotationalMomentLitNormalDomains"],1);
        glb["document"]["materials"][0]["normalTexture"]=json!({"index":0});
        assert!(observe(lit_part,&lit_decoded,&ids,&weights,Some((&lit["asset"],&glb)),None,&mut b,&c).is_err());
        glb["document"]["materials"][0].as_object_mut().unwrap().remove("normalTexture");
        glb["animations"][0]["channels"][0]["samples"][1]=json!([sz,0.,0.,cz]);
        assert!(observe(lit_part,&lit_decoded,&ids,&weights,Some((&lit["asset"],&glb)),None,&mut b,&c).is_err());
        glb["animations"][0]["channels"][0]["samples"][1]=json!([0.,0.,sz,cz]);

        // Reopened active CUBICSPLINE weights must preserve a nonzero
        // normal across the exact interior of each certified span.
        glb["nodes"].as_array_mut().unwrap().push(json!({"index":3,"mesh":0,"children":[]}));
        glb["document"]["nodes"].as_array_mut().unwrap().push(json!({"mesh":0}));
        source["components"][0]["morphTargets"][0]["normals"]=json!(vec![[0.,0.,-1.];4]);
        source["timeline"]["channels"].as_array_mut().unwrap().push(json!({"target":{"kind":"component","id":"surface"},
            "path":"weights","times":[0.,1.],"interpolation":"CUBICSPLINE",
            "samples":[[[0.],[0.],[1.]],[[-1.],[0.],[0.]]]}));
        glb["animations"][0]["channels"].as_array_mut().unwrap().push(json!({"target":{"node":3,"path":"weights"},
            "times":[0.,1.],"interpolation":"CUBICSPLINE","sampleWidth":1,
            "samples":[[0.],[0.],[1.],[-1.],[0.],[0.]]}));
        let curved=apply(&source,&scope(),&mut b,&c).unwrap();
        let curved_part=&curved["asset"]["components"][0];
        let mut curved_decoded=curved_part.clone();
        for field in ["texcoords","jointSets","weightSets"]{curved_decoded[field]=decoded[field].clone();}
        let actual=verify_active_component_program(&curved["asset"],&glb,curved_part,0,&mut b,&c).unwrap();
        assert_eq!(observe(curved_part,&curved_decoded,&ids,&weights,Some((&curved["asset"],&glb)),actual.as_ref(),&mut b,&c)
            .unwrap()["actualVaryingRotationalMomentLitNormalDomains"],1);
        glb["animations"][0]["channels"][2]["samples"][2]=json!([4.]);
        assert!(verify_active_component_program(&curved["asset"],&glb,curved_part,0,&mut b,&c).is_err());
        source["timeline"]["channels"][2]["samples"][0][2]=json!([4.]);
        source["timeline"]["channels"][2]["samples"][1][0]=json!([-4.]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err()); // keys pass; midpoint collapses
        source["timeline"]["channels"][2]["samples"][0][2]=json!([1.]);
        source["timeline"]["channels"][2]["samples"][1][0]=json!([-1.]);
        source["components"][0]["normals"]=json!(vec![[1.,0.,0.];4]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
        source["components"][0]["normals"]=json!(vec![[0.,0.,1.];4]);
        source["components"][0]["morphTargets"][0]["positions"][1][0]=json!(2.);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
    }

    #[test]
    fn actual_normal_mapped_glb_preserves_a_mirror_balanced_varying_tangent_frame(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let mut source=fixture();
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        source["joints"]=json!([joint("root",Value::Null),joint("forward",json!(0)),joint("mirror",json!(0))]);
        let bind=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["inverse_bind_matrices"]=json!(vec![bind;3]);
        source["lengthUnit"]=json!("m");
        source["matrixConvention"]=json!("row-major");
        source["skinConvention"]=json!("world-joint-times-inverse-bind");
        source["componentCoordinates"]=json!("bind-world");
        let part=&mut source["components"][0];
        part["vertices"]=json!([[0.,0.,0.],[0.,0.,2.],[2.,0.,0.],[0.,-2.,0.]]);
        part["joint_indices"]=json!([[0,1,2],[0,1,2],[0,1,2],[0]]);
        part["weights"]=json!([[0.75,0.125,0.125],[0.375,0.3125,0.3125],[0.625,0.1875,0.1875],[1.]]);
        part["material"]=json!(0);part["faceMaterials"]=json!([0,0]);
        part["morphTargets"][0]["normals"]=json!(vec![[0.,0.,0.25];4]);
        part["morphTargets"][0]["tangents"]=json!(vec![[0.25,0.,0.];4]);
        source["materials"]=json!([{"id":"normal-mapped","base_color":[1.,0.8,0.6,1.],"metallic":0.0,"roughness":0.8,
            "normalTexture":{"shape":[1,1,3],"values":[150,110,251],"uvSet":1,
                "strength":0.75,"sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"mirror"}}}]);
        let z=f64::from(0.38268343f32);let w=f64::from(0.9238795f32);
        let angular=|id:&str,sign:f64|json!({"target":{"kind":"joint","id":id},"path":"rotation",
            "interpolation":"CUBICSPLINE","samples":[
                [[0.,0.,0.,0.],[0.,0.,0.,1.],[0.,0.,0.25*sign,0.]],
                [[0.,0.,0.125*sign,0.],[0.,0.,z*sign,w],[0.,0.,0.,0.]] ]});
        let ticks=|n:u64,d:u64|json!({"numerator":n,"denominator":d});
        source["timeline"]=json!({"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "times":[ticks(0,1),ticks(1,1)],"duration":ticks(1,1),"channels":[angular("forward",1.),angular("mirror",-1.),
            {"target":{"kind":"component","id":"surface"},"path":"weights","interpolation":"LINEAR","samples":[[0.],[1.]]}]});
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let asset=&edited["asset"];let part=&asset["components"][0];
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["skinLaw"],"certified-varying-rotation-moments-with-mirror-balanced-lit-frame");
        assert_eq!(part["weights"][4],json!([0.625,0.1875,0.1875]));
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":asset}),&mut b,&c).unwrap();
        let mut reopened=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let materials=crate::owned_surface::verify_export_materials(asset,&reopened,&mut b,&c).unwrap();
        assert_eq!(materials["nativeTexturesDecodedAndCompared"],1);
        assert_eq!(materials["authoredMapObservations"][0]["uvSet"],1);
        let ids=vec![vec![0,1,2],vec![0,1,2],vec![0,1,2],vec![0],vec![0,1,2]];
        let weights=vec![vec![0.75,0.125,0.125],vec![0.375,0.3125,0.3125],vec![0.625,0.1875,0.1875],
            vec![1.],vec![0.625,0.1875,0.1875]];
        let read=|glb:&Value,b:&mut Budget|->Result<Value>{
            let track=verify_active_component_program(asset,glb,part,0,b,&c)?;
            observe(part,&glb["parts"][0],&ids,&weights,Some((asset,glb)),track.as_ref(),b,&c)
        };
        assert_eq!(read(&reopened,&mut b).unwrap()["actualVaryingRotationalMomentLitTangentFrameDomains"],1);
        let requirements=json!({"components":[{
            "component":"surface","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,
            "genusSum":0,"protectedVertices":[],"featureEdges":[],"uvMode":"preserve"}]});
        let bounds=json!({"maximumVertices":32,"maximumFaces":32,"maximumComponents":4,"maximumOperations":32,
            "maximumSweeps":8,"maximumCharts":8,"maximumChartFaces":32,"maximumPairChecks":128,
            "maximumConstraintEdges":64,"maximumVertexSources":8,"maximumFaceSources":8,
            "maximumSkinInfluences":8,"maximumSolverIterations":64,"maximumOutputVertices":64,"maximumLabelBytes":64,
            "minimumDoubleArea":1e-8,"splitRatio":1.4,"collapseRatio":0.55,"maximumSurfaceDeviation":0.05,
            "minimumFaceNormalCosine":0.5,"creaseCosine":0.7,"maximumSkinWeightChange":0.25,"minimumFlipImprovement":0.0,
            "uvTolerance":1e-6,"uvSolverTolerance":1e-6,"maximumConformalStretch":10.,"maximumAreaRatio":10.,
            "maximumSeamLength":100.,"maximumSeamEdges":32,"atlasPadding":0.01,"requireTargetBand":false,
            "requireUniqueUV":false,"requirePositiveUV":false,"maximumExportCoordinateError":1e-6,
            "maximumExportNormalError":1e-6,"maximumExportUVError":1e-6,"maximumExportWeightError":1e-6,
            "exportEditRatio":0.01,"maximumEditTrials":32});
        let verified=crate::owned_surface::verify_export(asset,&reopened,&requirements,&bounds,&mut b,&c).unwrap();
        let mut raster=json!({"schema":"asterion.native-protected-lit-refinement-raster/1",
            "target":{"component":"surface","sourceFace":0},"samples":[ticks(0,1),ticks(1,2),ticks(1,1)],
            "minimumProtectedPixelsPerSample":16,"maximumProtectedMaskMismatchPixels":0,
            "minimumChangedProtectedPixels":8,"minimumDirectionalResponsePixels":8,
            "camera":{"projection":"orthographic","position":[2.,5.,4.],"target":[0.7,0.,0.7],"up":[0.,0.,1.],
                "near":0.01,"far":20.,"height":3.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.1,0.,1.],"radiance":[1.,1.,1.]}]},"background":[0,0,0,0],
            "pairLimits":{"schema":"asterion.native-conventional-scene-sample-parity/1","width":40,"height":40,
                "maximumChannelError8Bit":4,"maximumDepthDisplacementMetres":0.0001,"maximumCoverageMismatchPixels":0,
                "minimumJointForegroundPixels":16,"requireParityForAlternate":true,"requireForegroundComponentAgreement":true,
                "maximumVisibleFragmentOpacityError8Bit":0,
                "renderBudget":{"decodedBytes":33554432,"fragmentWork":100000000}}});
        let checked=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,&raster,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(checked["state"],"sampled-lit-decoded-refinement-agreement");
        let archive=&checked["replayWitness"];
        assert_eq!(archive["poseWitnesses"].as_array().unwrap().len(),3);
        assert!(archive["poseWitnesses"][1]["originalNoDirectionalPixelsSha256"].is_string());
        assert_ne!(archive["poseWitnesses"][0]["originalProtectedPixelsSha256"],archive["poseWitnesses"][2]["originalProtectedPixelsSha256"]);
        let replay=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,archive,&mut b,&c).unwrap();
        assert_eq!(replay["verifiedAgainstArchivedWitness"],true);
        let mut tampered=archive.clone();
        let other_pose=tampered["poseWitnesses"][0]["reopenedProtectedPixelsSha256"].clone();
        tampered["poseWitnesses"][2]["reopenedProtectedPixelsSha256"]=other_pose;
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,&tampered,&mut b,&c).is_err());
        // A signed changing inspection path is independent of evidence of
        // motion: v2 also renders the original at the locked first inspection,
        // and rereads the GLB with the directional rather than just trusting a
        // lit match or a producer-declared flag.
        let mut trajectory=raster.clone();
        let base=trajectory.as_object_mut().unwrap();
        let camera=base.remove("camera").unwrap();
        let lights=base.remove("lighting").unwrap();
        let background=base.remove("background").unwrap();
        trajectory["schema"]=json!("asterion.native-protected-lit-refinement-raster/2");
        trajectory["samples"]=json!([ticks(0,1),ticks(1,2),ticks(1,1)].into_iter().map(|clock|
            json!({"time":clock,"camera":camera,"lighting":lights,"background":background})).collect::<Vec<_>>());
        trajectory["samples"][1]["camera"]["position"][0]=json!(2.125);
        trajectory["samples"][2]["lighting"]["directional"][0]["radiance"]=json!([0.7,0.8,0.9]);
        let observed=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &trajectory,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(observed["actualCameraVariedAcrossProbes"],true);
        assert_eq!(observed["actualLightingVariedAcrossProbes"],true);
        assert_eq!(observed["motionObservedUnderFixedInspection"],true);
        let trajectory_archive=&observed["replayWitness"];
        assert_eq!(trajectory_archive["schema"],"asterion.native-protected-lit-refinement-witness/2");
        let poses=&trajectory_archive["poseWitnesses"];
        assert!(poses[2]["reopenedNoDirectionalPixelsSha256"].is_string());
        assert!(poses.as_array().unwrap().iter().all(|pose|pose["commonDirectionalResponsePixels"].as_u64().is_some_and(|count|count>=8)));
        assert_ne!(poses[0]["actualCamera"],poses[1]["actualCamera"]);
        assert_ne!(poses[0]["originalFixedInspectionPixelsSha256"],poses[2]["originalFixedInspectionPixelsSha256"]);
        let replay=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,trajectory_archive,&mut b,&c).unwrap();
        assert_eq!(replay["verifiedAgainstArchivedWitness"],true);
        let mut substituted=trajectory_archive.clone();
        substituted["poseWitnesses"][1]["reopenedNoDirectionalPixelsSha256"]=poses[0]["reopenedNoDirectionalPixelsSha256"].clone();
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,&substituted,&mut b,&c).is_err());
        let mut dark_endpoint=trajectory.clone();
        dark_endpoint["samples"][2]["lighting"]["directional"][0]["radiance"]=json!([0.,0.,0.]);
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &dark_endpoint,&Value::Null,&mut b,&c).is_err());
        let mut incomplete=trajectory.clone();incomplete["samples"][2]["time"]=ticks(3,4);
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &incomplete,&Value::Null,&mut b,&c).is_err());
        let mut material_probe=trajectory;
        material_probe["schema"]=json!("asterion.native-protected-lit-refinement-raster/3");
        material_probe["minimumNormalMapResponsePixels"]=json!(8);
        material_probe["maximumNormalMapResponseDelta8Bit"]=json!(8);
        for pose in material_probe["samples"].as_array_mut().unwrap(){
            // The tilted, non-neutral tangent map has distinct work to do
            // under this deliberately oblique illumination at each pose.
            pose["lighting"]["directional"][0]["direction"]=json!([0.85,-0.45,0.65]);
        }
        let material_observed=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &material_probe,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(material_observed["sampledProtectedNormalMapIntervention"],true);
        let material_witness=&material_observed["replayWitness"];
        assert_eq!(material_witness["schema"],"asterion.native-protected-lit-refinement-witness/3");
        let material_poses=material_witness["poseWitnesses"].as_array().unwrap();
        assert!(material_poses.iter().all(|pose|pose["normalMapIntervention"]["commonNormalMapResponsePixels"]
            .as_u64().is_some_and(|count|count>=8)));
        assert_eq!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,material_witness,&mut b,&c).unwrap()["verifiedAgainstArchivedWitness"],true);
        let mut mislabeled=material_witness.clone();
        mislabeled["poseWitnesses"][1]["normalMapIntervention"]["reopenedWithoutTargetNormalMapPixelsSha256"]=
            material_poses[1]["reopenedProtectedPixelsSha256"].clone();
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &Value::Null,&mislabeled,&mut b,&c).is_err());
        let mut minimum_every_pixel=material_probe;
        minimum_every_pixel["minimumNormalMapResponsePixels"]=json!(1600);
        let failure=crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,
            &minimum_every_pixel,&Value::Null,&mut b,&c).unwrap_err();
        assert!(failure.to_string().contains("isolated normal-map bypass disagrees"));
        raster["target"]["sourceFace"]=json!(1); // unrelated visible geometry is insufficient
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,&raster,&Value::Null,&mut b,&c).is_err());
        raster["target"]["sourceFace"]=json!(0);
        raster["lighting"]["directional"][0]["radiance"]=json!([0.,0.,0.]); // matched darkness is insufficient
        assert!(crate::owned_codec::observe_protected_surface_raster(&source,asset,&reopened,&verified,&raster,&Value::Null,&mut b,&c).is_err());
        reopened["parts"][0]["tangents"][4][3]=json!(-1.);
        assert!(read(&reopened,&mut b).is_err());
        source["timeline"]["channels"][1]["samples"][0][2][2]=json!(-0.125);
        assert!(apply(&source,&scope(),&mut b,&c).is_err()); // same endpoints and exact position moments are insufficient
        source["timeline"]["channels"][1]=angular("mirror",-1.);
        source["components"][0]["weights"][0]=json!([0.75,0.1875,0.0625]);
        source["components"][0]["weights"][1]=json!([0.375,0.1875,0.4375]);
        // Both moving joints still have their exact off-axis position
        // moment (the barycentric means are unchanged), but not balance.
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
    }

    #[test]
    fn varying_interior_palettes_can_have_three_independent_exact_rotational_moments(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut source=fixture();
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        source["joints"]=json!([joint("root",Value::Null),joint("a",json!(0)),joint("b",json!(0)),joint("c",json!(0))]);
        let bind=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["inverse_bind_matrices"]=json!(vec![bind;4]);
        let body=&mut source["components"][0];
        body["vertices"]=json!([[0.,0.,0.],[2.,0.,0.],[0.,0.,2.],[0.,-2.,0.]]);
        body["joint_indices"]=json!([[1,2,3],[1,2],[1,2],[0]]);
        body["weights"]=json!([[0.25,0.25,0.5],[0.625,0.375],[0.375,0.625],[1.]]);
        body["faceMaterials"]=json!([0,0]);
        body.as_object_mut().unwrap().remove("morphTargets");body.as_object_mut().unwrap().remove("morphWeights");
        let unlit=json!({"name":"authored-unlit","extensions":{"KHR_materials_unlit":{}}});
        source["materials"]=json!([{"id":"authored-unlit","gltf":unlit}]);

        // Exact x, z, and diagonal (x+z) moments respectively. Each actual
        // quaternion track fixes its own moment on its own independent clock.
        let s=f64::from(0.38268343f32);let w=f64::from(0.9238795f32);
        let angular=|id:&str,end:f64,last:[f64;4]|json!({"target":{"kind":"joint","id":id},"path":"rotation",
            "times":[0.,end],"interpolation":"LINEAR","samples":[[0.,0.,0.,1.],last]});
        source["timeline"]["channels"]=json!([
            angular("a",1.,[s,0.,0.,w]),angular("b",2.,[0.,0.,s,w]),
            angular("c",0.5,[0.25,0.,0.25,f64::from(0.93541435f32)])]);
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let part=&edited["asset"]["components"][0];
        assert_eq!(part["joint_indices"][4],json!([1,2,3]));
        assert_eq!(part["weights"][4],json!([0.375,0.375,0.25]));
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["actualIndependentJointMomentDomains"],3);

        let mut decoded=part.clone();decoded["texcoords"]["0"]=part["uv"].clone();
        decoded["morphTargets"]=json!([]);
        decoded["jointSets"]=json!({"0":[[1,2,3,0],[1,2,0,0],[1,2,0,0],[0,0,0,0],[1,2,3,0]]});
        decoded["weightSets"]=json!({"0":[[0.25,0.25,0.5,0.],[0.625,0.375,0.,0.],[0.375,0.625,0.,0.],
            [1.,0.,0.,0.],[0.375,0.375,0.25,0.]]});
        let ids=vec![vec![1,2,3],vec![1,2],vec![1,2],vec![0],vec![1,2,3]];
        let weights=vec![vec![0.25,0.25,0.5],vec![0.625,0.375],vec![0.375,0.625],vec![1.],vec![0.375,0.375,0.25]];
        let node=|idx:usize,id:&str,children:Value|json!({"name":id,"index":idx,"children":children,
            "translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let actual_tracks=source["timeline"]["channels"].as_array().unwrap().iter().enumerate().map(|(i,row)|{
            json!({"target":{"node":i+1,"path":row["path"]},"times":row["times"],"interpolation":row["interpolation"],
                "sampleWidth":4,"samples":row["samples"]})
        }).collect::<Vec<_>>();
        let flat=(0..4).flat_map(|j|(0..4).map(move|i|bind[i][j])).collect::<Vec<_>>();
        let glb=json!({"nodes":[node(0,"root",json!([1,2,3])),node(1,"a",json!([])),node(2,"b",json!([])),node(3,"c",json!([]))],
            "document":{"nodes":[{},{},{},{}],"materials":[unlit]},
            "skins":[{"joints":[0,1,2,3],"inverseBindMatrices":vec![flat;4]}],
            "animations":[{"channels":actual_tracks}]});
        let read=observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualVaryingIndependentAxisMomentUnlitDomains"],1);
        source["timeline"]["channels"][2]["samples"][1]=json!([0.,0.,s,w]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
    }

    #[test]
    fn protected_interior_keeps_actual_independent_rotating_hierarchies_and_checks_grouped_rank(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
        let mut source=fixture();
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        source["joints"]=json!([joint("left",Value::Null),joint("right",Value::Null),joint("a",json!(0)),
            joint("a-lateral",json!(0)),joint("b",json!(1))]);
        let bind=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        source["inverse_bind_matrices"]=json!(vec![bind;5]);
        source["components"][0]["joint_indices"]=json!([[2,4],[3,4],[2,3,4],[0]]);
        source["components"][0]["weights"]=json!([[0.875,0.125],[0.875,0.125],[0.5,0.375,0.125],[1.]]);
        let control=|id:&str,path:&str,end:f64,samples:Value|
            json!({"target":{"kind":"joint","id":id},"path":path,"times":[0.,end],"interpolation":"LINEAR","samples":samples});
        source["timeline"]["channels"]=json!([
            control("left","rotation",1.,json!([[0.,0.,0.,1.],[0.,0.,1.,0.]])),
            control("b","rotation",2.,json!([[0.,0.,0.,1.],[1.,0.,0.,0.]])),
            control("a-lateral","translation",0.5,json!([[0.,0.,0.],[0.,0.125,0.]]))
        ]);
        let edited=apply(&source,&scope(),&mut b,&c).unwrap();
        let part=&edited["asset"]["components"][0];
        assert_eq!(part["joint_indices"][4],json!([2,3,4]));
        assert_eq!(part["weights"][4],json!([0.5625,0.3125,0.125]));
        assert_eq!(part["surfaceInteriorSubdivisions"][0]["skinLaw"],"certified-grouped-linear-over-independent-articulated-hierarchies");

        let mut decoded=part.clone();decoded["texcoords"]["0"]=part["uv"].clone();
        decoded["jointSets"]=json!({"0":[[2,4,0,0],[3,4,0,0],[2,3,4,0],[0,0,0,0],[2,3,4,0]]});
        decoded["weightSets"]=json!({"0":[[0.875,0.125,0.,0.],[0.875,0.125,0.,0.],
            [0.5,0.375,0.125,0.],[1.,0.,0.,0.],[0.5625,0.3125,0.125,0.]]});
        let ids=vec![vec![2,4],vec![3,4],vec![2,3,4],vec![0],vec![2,3,4]];
        let weights=vec![vec![0.875,0.125],vec![0.875,0.125],vec![0.5,0.375,0.125],vec![1.],vec![0.5625,0.3125,0.125]];
        let node=|idx:usize,id:&str,children:Value|json!({"name":id,"index":idx,"children":children,
            "translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let ids_by_name=[0usize,4,3];
        let tracks=source["timeline"]["channels"].as_array().unwrap().iter().zip(ids_by_name).map(|(row,n)|{
            json!({"target":{"node":n,"path":row["path"]},"times":row["times"],"interpolation":row["interpolation"],
                "sampleWidth":if row["path"]=="rotation"{4}else{3},"samples":row["samples"]})
        }).collect::<Vec<_>>();
        let flat=(0..4).flat_map(|j|(0..4).map(move|i|bind[i][j])).collect::<Vec<_>>();
        let mut glb=json!({"nodes":[node(0,"left",json!([2,3])),node(1,"right",json!([4])),
            node(2,"a",json!([])),node(3,"a-lateral",json!([])),node(4,"b",json!([]))],
            "document":{"nodes":[{},{},{},{},{}]},
            "skins":[{"joints":[0,1,2,3,4],"inverseBindMatrices":vec![flat;5]}],
            "animations":[{"channels":tracks}]});
        let read=observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).unwrap();
        assert_eq!(read["actualGroupedIndependentArticulationInteriorDomains"],1);
        assert!(read["actualGroupedInteriorRankCells"].as_u64().unwrap()>1);
        glb["animations"][0]["channels"][1]["times"][1]=json!(2.25);
        assert!(observe(part,&decoded,&ids,&weights,Some((&edited["asset"],&glb)),None,&mut b,&c).is_err());
        source["components"][0]["weights"][0]=json!([0.75,0.25]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
        source["components"][0]["weights"]=json!([[0.5,0.5],[0.5,0.5],[0.25,0.25,0.5],[1.]]);
        source["joints"][4]["rotation"]=json!([0.,0.,1.,0.]);
        assert!(apply(&source,&scope(),&mut b,&c).is_err());
    }

    #[test]
    fn actual_refinement_retains_all_supported_domains_and_material_location(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let source=fixture();let result=apply(&source,&scope(),&mut b,&c).unwrap();
        let p=&result["asset"]["components"][0];
        assert_eq!(p["vertices"][4],json!([0.5,0.5,0.]));
        assert_eq!(p["morphTargets"][0]["positions"][4],json!([0.,0.,1.5]));
        assert_eq!(p["faceOwnership"],json!(["cloth","cloth","cloth","body"]));
        assert_eq!(p["faceMaterials"],json!([1,1,1,2]));
        assert_eq!(p["colors"]["0"][4],json!([0.25,0.25,0.,1.]));
        assert_eq!(p["texcoords"]["1"][4],json!([0.5,0.5]));
        assert_eq!(result["asset"]["semanticBindings"][0]["locator"]["barycentric"],json!([0.,0.,1.]));
        assert_eq!(result["asset"]["semanticBindings"][1]["triangle"],json!(3));
        let mut actual=p.clone();actual["texcoords"]["0"]=p["uv"].clone();
        let ids=vec![vec![0,1],vec![0,1],vec![0,1],vec![0],vec![0,1]];
        let weights=vec![vec![0.75,0.25],vec![0.75,0.25],vec![0.75,0.25],vec![1.],vec![0.75,0.25]];
        assert_eq!(observe(p,&actual,&ids,&weights,None,None,&mut b,&c).unwrap()["actualSubdivisions"],1);
        actual["morphTargets"][0]["positions"][4][2]=json!(2.);
        assert!(observe(p,&actual,&ids,&weights,None,None,&mut b,&c).is_err());
    }
    #[test]
    fn nonuniform_palette_is_not_silently_averaged_and_original_state_is_unchanged(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let mut source=fixture();source["components"][0]["weights"][1]=json!([0.25,0.75]);
        let original=source.clone();
        assert!(apply(&source,&scope(),&mut b,&c).unwrap_err().to_string().contains("nonuniform skin"));
        assert_eq!(source,original);
    }
}
