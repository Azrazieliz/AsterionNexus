//! E03 semantic-cut retriangulation without changing the continuous surface.
//! The edit exchanges an interior diagonal; exact predicates reject a fold,
//! concavity, seam crossing, appearance interpolation change or altered rig.
use super::{id,rows,vertex,Budget,Result};
use crate::native_geometry::{orientation_2d,orientation_3d};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_surface_diagonal_morph_pose.rs"]pub(crate) mod morph_pose;
#[path="owned_surface_diagonal_morph_path.rs"]pub(crate) mod morph_path;
#[path="owned_surface_diagonal_skin.rs"]pub(crate) mod diagonal_skin;

fn exact_ids(entries:&Value,n:usize)->Result<[usize;2]>{
    let edge=entries.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual diagonal endpoints")?;
    let ids=[vertex(&edge[0],n)?,vertex(&edge[1],n)?];
    if ids[0]==ids[1]{return Err("E_TYPE: actual diagonal has two different endpoints".into());}
    Ok(ids)
}
fn face(value:&Value,n:usize)->Result<[usize;3]>{
    let row=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual local triangle")?;
    Ok([vertex(&row[0],n)?,vertex(&row[1],n)?,vertex(&row[2],n)?])
}
pub(crate) fn exact_scalar(value:&Value)->Result<f64>{
    let n=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite actual diagonal coefficient")?;
    // The certificate is in the exact binary64 domain. Do not silently
    // collapse two distinct authored integer controls onto one operand.
    if value.as_i64().is_some_and(|v|n as i128!=v as i128)||
        value.as_u64().is_some_and(|v|n as i128!=v as i128){
        return Err("E_NUMERIC: diagonal coefficient is not exactly representable in binary64".into());
    }
    Ok(n)
}
fn finite(row:&Value,column:usize)->Result<f64>{
    exact_scalar(row.get(column).ok_or("E_TYPE: complete finite native vertex projection")?)
}
fn triangle_fields(part:&Value,quad:[usize;4],plane:[[f64;2];4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let fields=|values:&Value,width:usize,b:&mut Budget|->Result<()>{
        if values.is_null(){return Ok(());}
        let values=values.as_array().filter(|v|v.len()==part["vertices"].as_array().map_or(0,Vec::len))
            .ok_or("E_TYPE: complete retained attribute domain before retriangulation")?;
        for channel in 0..width{
            let lifted=[[plane[0][0],plane[0][1],finite(&values[quad[0]],channel)?],
                [plane[1][0],plane[1][1],finite(&values[quad[1]],channel)?],
                [plane[2][0],plane[2][1],finite(&values[quad[2]],channel)?],
                [plane[3][0],plane[3][1],finite(&values[quad[3]],channel)?]];
            if orientation_3d(lifted,b,c)?!=Ordering::Equal{
                return Err("E_SCOPE: the new diagonal would change actual surface attribute interpolation".into());
            }
        }
        Ok(())
    };
    fields(&part["uv"],2,b)?;fields(&part["normals"],3,b)?;fields(&part["tangents"],4,b)?;
    if part["texcoords"].is_object()&&part["uvSets"].is_object()&&part["texcoords"]!=part["uvSets"]{
        return Err("E_CONFLICT: explicit topology patch has disagreeing native UV aliases".into());
    }
    for (name,width) in [("texcoords",2),("uvSets",2),("colors",4)]{
        if !part[name].is_null(){
            if name=="colors"&&part[name].is_array(){fields(&part[name],width,b)?;}
            else{
                let sets=part[name].as_object().ok_or("E_TYPE: named native surface attribute sets")?;
                for value in sets.values(){fields(value,width,b)?;}
            }
        }
    }
    // All coefficients of each independently selectable morph must be
    // affine over the same original plane. Thus every linear combination,
    // not merely the currently displayed weight, has identical interpolation
    // under either diagonal. Non-affine deltas remain unresolved.
    if part.get("morphTargets").zip(part.get("morph_targets")).is_some_and(|(a,z)|a!=z)||
        part.get("morphWeights").zip(part.get("morph_weights")).is_some_and(|(a,z)|a!=z){
        return Err("E_CONFLICT: explicit diagonal morph authority aliases".into());
    }
    let morphs=part.get("morphTargets").or_else(||part.get("morph_targets"));
    let weights=part.get("morphWeights").or_else(||part.get("morph_weights"));
    if let Some(targets)=morphs{
        let targets=targets.as_array().filter(|v|v.len()<=256).ok_or("E_TYPE: complete native morph catalog")?;
        if weights.is_some_and(|w|w.as_array().is_none_or(|rows|rows.len()!=targets.len()||
            rows.iter().any(|v|v.as_f64().is_none_or(|x|!x.is_finite())))){
            return Err("E_TYPE: actual native morph weight extent".into());
        }
        for target in targets{
            b.charge(32,c)?;
            if target.as_object().is_none_or(|v|v.is_empty()||v.keys().any(|k|!matches!(k.as_str(),"positions"|"normals"|"tangents"))){
                return Err("E_SCOPE: unknown native morph coefficient field".into());
            }
            if ["positions","normals","tangents"].into_iter().all(|field|target[field].is_null()){
                return Err("E_TYPE: actual nonempty morph target".into());
            }
            for field in ["positions","normals","tangents"]{
                if target[field].is_null(){continue;}
                if field!="positions"&&part[field].is_null(){return Err("E_BINDING: native direction morph has no base field".into());}
                fields(&target[field],3,b)?;
            }
        }
    }else if weights.is_some_and(|w|w.as_array().is_none_or(|rows|!rows.is_empty())){
        return Err("E_BINDING: native morph weights without actual target coefficients".into());
    }
    Ok(())
}
fn points(part:&Value,quad:[usize;4])->Result<[[f64;3];4]>{
    let vertices=rows(part,"vertices")?;
    let mut result=[[0.;3];4];
    for (i,&id) in quad.iter().enumerate(){for axis in 0..3{result[i][axis]=finite(&vertices[id],axis)?;}}
    Ok(result)
}
fn chart(part:&Value,face_a:usize,face_z:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    let mut found=None;
    for (i,row) in rows(part,"uvCharts")?.iter().enumerate(){
        b.charge(8,c)?;
        let start=usize::try_from(row["firstFace"].as_u64().ok_or("E_TYPE: exact original UV chart offset")?)?;
        let count=usize::try_from(row["faceCount"].as_u64().ok_or("E_TYPE: actual UV chart extent")?)?;
        let end=start.checked_add(count).ok_or("E_LIMIT: original UV chart extent")?;
        if (start..end).contains(&face_a)&&(start..end).contains(&face_z){
            if found.replace((i,start)).is_some()||rows(row,"sourceFaces")?.len()!=count{
                return Err("E_INTEGRITY: ambiguous native atlas incidence".into());
            }
        }
    }
    found.ok_or_else(||"E_SCOPE: cannot replace a diagonal that crosses an actual UV chart cut".into())
}
fn lineage(first:&Value,second:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut sources=BTreeSet::<u64>::new();
    for row in [first,second]{
        if let Some(array)=row.as_array(){
            for value in array{b.charge(1,c)?;b.reserve(64)?;
                sources.insert(value.as_u64().ok_or("E_TYPE: exact prior native source-face identities")?);}
        }else{sources.insert(row.as_u64().ok_or("E_TYPE: exact prior native source-face identity")?);}
    }
    if sources.is_empty(){return Err("E_INTEGRITY: changed triangles must preserve their actual source-face lineage".into());}
    Ok(json!(sources))
}
pub(super) fn check_feature_edge(part:&Value,name:&str,a:usize,z:usize,requirements:&Value,allow_exact_split:bool,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut matched=None;
    for row in rows(requirements,"components")?{
        b.charge(1,c)?;
        if row["component"]==name&&matched.replace(row).is_some(){
            return Err("E_INTEGRITY: ambiguous pinned component feature protection".into());
        }
    }
    let protected=rows(matched.ok_or("E_SCOPE: signed prior surface feature protection is required")?,"featureEdges")?;
    let weights=rows(part,"sourceVertexWeights")?;
    let extent=weights.len();
    let from=|vertex:usize,b:&mut Budget|->Result<BTreeSet<u64>>{
        let row=weights.get(vertex).and_then(Value::as_array).filter(|v|!v.is_empty()).ok_or("E_SCOPE: signed prior vertex feature ancestry unavailable")?;
        let mut origins=BTreeSet::new();
        for entry in row{
            b.charge(8,c)?;b.reserve(64)?;
            let entry=entry.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual source feature vertex weight")?;
            let id=entry[0].as_u64().ok_or("E_TYPE: original feature ancestry")?;
            let weight=entry[1].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_TYPE: nonnegative actual source feature weight")?;
            if weight>0.{origins.insert(id);}
        }
        if origins.is_empty(){return Err("E_SCOPE: one selected endpoint has no actual feature ancestry".into());}
        Ok(origins)
    };
    if extent!=rows(part,"vertices")?.len(){return Err("E_SCOPE: actual retained feature ancestry is incomplete".into());}
    let first=from(a,b)?;let second=from(z,b)?;
    let mut covered=false;
    for edge in protected{
        b.charge(16,c)?;
        let ids=rows(edge,"vertices")?;
        if ids.len()!=2{return Err("E_TYPE: protected source feature incidence".into());}
        let [u,v]=[ids[0].as_u64().ok_or("E_TYPE: original feature endpoint")?,ids[1].as_u64().ok_or("E_TYPE: original feature endpoint")?];
        if first.contains(&u)&&second.contains(&v)||first.contains(&v)&&second.contains(&u){
            if !allow_exact_split||edge["allowExactEdgeSubdivision"]!=true||edge["kind"]=="attachment"{
                return Err("E_SCOPE: selected edge carries a protected original native feature without scoped refinement authority".into());
            }
            covered=true;
        }
    }
    Ok(covered)
}
pub(super) fn protect_feature_edge(part:&Value,name:&str,a:usize,z:usize,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    check_feature_edge(part,name,a,z,requirements,false,b,c).map(|_|())
}
pub(super) fn flip(source:&Value,scope:&Value,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut selected=BTreeMap::new();
    for row in rows(scope,"regions")?{
        let mut labels=BTreeSet::new();
        for entry in rows(row,"faceLabels")?{
            b.charge(1,c)?;
            if !labels.insert(entry.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact selected face role")?){
                return Err("E_SCOPE: duplicate selected diagonal face role".into());
            }
        }
        if labels.is_empty()||selected.insert(id(row,"component")?,labels).is_some(){
            return Err("E_SCOPE: unique explicit semantic face roles are required for retriangulation".into());
        }
    }
    let edits=rows(scope,"edgeFlips")?;
    if edits.is_empty()||selected.is_empty(){return Err("E_SCOPE: no actual native diagonals selected".into());}
    let mut usage=BTreeSet::new();let mut result=source.clone();let mut receipts=Vec::new();
    let parts=rows(source,"components")?;
    for edit in edits{
        b.charge(u64::try_from(parts.len())?,c)?;
        let name=id(edit,"component")?;
        let labels=selected.get(name).ok_or("E_SCOPE: diagonal not in an authorized component")?;
        let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==name);
        let (part_index,_)=matching.next().ok_or("E_SCOPE: actual diagonal component unavailable")?;
        if matching.next().is_some(){return Err("E_INTEGRITY: actual diagonal component is ambiguous".into());}
        let part=&mut result["components"][part_index];
        let count=rows(part,"vertices")?.len();let [start,end]=exact_ids(&edit["edge"],count)?;
        protect_feature_edge(part,name,start,end,requirements,b,c)?;
        let topology=rows(part,"topologyVertices")?;
        if topology.len()!=count{return Err("E_INTEGRITY: complete native topology identity".into());}
        let original=[topology[start].as_u64().ok_or("E_TYPE: topological vertex ID")?,topology[end].as_u64().ok_or("E_TYPE: topological vertex ID")?];
        if let Some(features)=part.get("surfaceFeatures"){
            for feature in features.as_array().ok_or("E_TYPE: current retained native surface features")?{
                b.charge(8,c)?;
                let edge=rows(feature,"vertices")?;
                if edge.len()!=2{return Err("E_TYPE: actual retained feature edge endpoints".into());}
                let pair=[edge[0].as_u64().ok_or("E_TYPE: exact retained feature endpoint")?,edge[1].as_u64().ok_or("E_TYPE: exact retained feature endpoint")?];
                if pair==original||pair==[original[1],original[0]]{return Err("E_SCOPE: cannot replace a current protected topology edge".into());}
            }
        }
        let faces=rows(part,"triangles")?;
        let face_labels=rows(part,"faceLabels")?;
        let all_lineage=rows(part,"sourceFaces")?;
        if faces.len()!=face_labels.len()||faces.len()!=all_lineage.len()||faces.len()!=rows(part,"topologyFaces")?.len(){
            return Err("E_INTEGRITY: complete original face and provenance incidence".into());
        }
        let mut forward=None;let mut reverse=None;
        for (i,stored) in faces.iter().enumerate(){
            b.charge(24,c)?;
            let corners=face(stored,count)?;
            let found=original.map(|id|corners.iter().any(|&j|topology[j].as_u64()==Some(id)));
            if !found.into_iter().all(|v|v){continue;}
            if !corners.contains(&start)||!corners.contains(&end){
                return Err("E_SCOPE: cannot replace a diagonal shared through different seam vertices".into());
            }
            let at=corners.iter().position(|v|*v==start).ok_or("E_INVARIANT: actual selected diagonal")?;
            let entry=if corners[(at+1)%3]==end{&mut forward}else{&mut reverse};
            if entry.replace((i,*corners.iter().find(|&&id|id!=start&&id!=end).ok_or("E_TYPE: nondegenerate original triangle")?)).is_some(){
                return Err("E_TOPOLOGY: diagonal does not have exactly two opposed incident faces".into());
            }
        }
        let (f,one)=forward.ok_or("E_SCOPE: diagonal must be an interior native edge")?;
        let (g,two)=reverse.ok_or("E_SCOPE: diagonal must be an interior native edge")?;
        let role=face_labels[f].as_str().ok_or("E_TYPE: actual original face label")?;
        if !labels.contains(role)||face_labels[g]!=role{
            return Err("E_SCOPE: selected diagonal crosses a protected semantic boundary".into());
        }
        if !part["faceMaterials"].is_null(){
            let materials=part["faceMaterials"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_INTEGRITY: native face material incidence")?;
            if !materials[f].is_u64()||materials[f]!=materials[g]{
                return Err("E_SCOPE: selected diagonal crosses a protected material boundary".into());
            }
        }
        // A face-wide ownership claim is a semantic boundary even when
        // both sides happen to share the same face label and material.
        if let Some(ownership)=part.get("faceOwnership").filter(|v|!v.is_null()){
            let ownership=ownership.as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual native face ownership")?;
            if ownership[f]!=ownership[g]{return Err("E_SCOPE: selected diagonal crosses an original element ownership boundary".into());}
        }
        let role=role.to_owned();
        let (chart_index,chart_start)=chart(part,f,g,b,c)?;
        let distinct=[start,end,one,two].map(|i|topology[i].as_u64().ok_or("E_TYPE: exact topological vertex ID")).into_iter()
            .collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if distinct.len()!=4{return Err("E_TOPOLOGY: native quadrilateral has four independent topological vertices".into());}
        let opposite=[topology[one].as_u64(),topology[two].as_u64()];
        for stored in faces{
            b.charge(16,c)?;
            let corners=face(stored,count)?;
            if opposite.into_iter().all(|id|corners.iter().any(|&j|topology[j].as_u64()==id)){
                return Err("E_TOPOLOGY: replacement diagonal already exists in actual native topology".into());
            }
        }
        // The original boundary in positive winding is a -> two -> b -> one.
        let quad=[start,two,end,one];let geometry=points(part,quad)?;
        if orientation_3d(geometry,b,c)?!=Ordering::Equal{
            return Err("E_GEOMETRY: independent diagonal changes a nonplanar native surface".into());
        }
        let mut planar=None;
        for omitted in 0..3{
            let projected=geometry.map(|p|[p[(omitted+1)%3],p[(omitted+2)%3]]);
            let sign=orientation_2d([projected[0],projected[1],projected[2]],b,c)?;
            if sign!=Ordering::Equal{
                for i in 1..4{
                    let triplet=[projected[i],projected[(i+1)%4],projected[(i+2)%4]];
                    if orientation_2d(triplet,b,c)?!=sign{
                        return Err("E_GEOMETRY: replacement diagonal needs a strictly convex native quadrilateral".into());
                    }
                }
                planar=Some(projected);break;
            }
        }
        let planar=planar.ok_or("E_GEOMETRY: actual quadrilateral is degenerate")?;
        triangle_fields(part,quad,planar,b,c)?;
        let track=morph_path::native_track(&source["timeline"],part,b,c)?;
        let posed_authority=morph_pose::authority(requirements,&part["id"],b,c)?;
        let (common_skin,relative_skin,rotating_skin)=match diagonal_skin::native(source,part,quad,b,c){
            Ok(common)=>(common,None,None),
            Err(error)if diagonal_skin::relative_can_resolve(&error.to_string())=>{
                match diagonal_skin::native_relative(source,part,quad,track.as_ref(),posed_authority,b,c){
                    Ok(spans)=>(false,Some(spans),None),
                    Err(error)if diagonal_skin::rotation_can_resolve(&error.to_string())=>
                        (false,None,Some(diagonal_skin::native_rotating(source,part,quad,track.as_ref(),posed_authority,b,c)?)),
                    Err(error)=>return Err(error),
                }
            },
            Err(error)if diagonal_skin::rotation_can_resolve(&error.to_string())=>
                (false,None,Some(diagonal_skin::native_rotating(source,part,quad,track.as_ref(),posed_authority,b,c)?)),
            Err(error)=>return Err(error),
        };
        let certified_poses=morph_pose::certify(part,quad,posed_authority,b,c)?;
        let (curve_spans,step_holds,morph_cells)=morph_path::certify(part,quad,track.as_ref(),b,c)?;
        let modes=part.get("morphTargets").or_else(||part.get("morph_targets")).and_then(Value::as_array);
        let relative_morph=relative_skin.is_some()&&modes.is_some_and(|v|v.iter().any(|mode|!mode["positions"].is_null()));
        let relative_shading=relative_skin.is_some()&&modes.is_some_and(|v|v.iter().any(|mode|!mode["normals"].is_null()||!mode["tangents"].is_null()));
        let a=[one,start,two];let z=[two,end,one];
        let origins=quad.map(|v|part["sourceVertexWeights"][v].clone());
        let mut record=json!({"component":name,"quadRenderVertices":quad,"originalPointsMetres":geometry,
            "originalVertexAncestry":origins,"originalTopologyVertices":quad.map(|v|topology[v].clone())});
        let available=b.max_bytes.saturating_sub(b.live_bytes);
        let record_bytes=crate::native_program::value_bytes(&record,available,0)?;
        let authority_bytes=if posed_authority.is_null(){0}else{crate::native_program::value_bytes(posed_authority,available,0)?};
        b.reserve(record_bytes.checked_add(authority_bytes).and_then(|v|v.checked_add(256))
            .ok_or("E_LIMIT: retained original diagonal field domain")?)?;
        if !posed_authority.is_null(){record["finiteMorphAuthority"]=posed_authority.clone();}
        if common_skin{record["commonAffineLinearSkin"]=json!(true);}
        if relative_skin.is_some(){record["relativeAffineLinearSkin"]=json!(true);}
        if let Some((_,witness))=rotating_skin{record[witness.field()]=json!(true);}
        let material_triangle=|ids:[usize;3]|->Result<[[f64;3];3]>{
            let mut out=[[0.;3];3];for (i,id) in ids.into_iter().enumerate(){
                out[i]=geometry[quad.iter().position(|&v|v==id).ok_or("E_INVARIANT: actual diagonal corner")?];
            }Ok(out)
        };
        let prior_material=[material_triangle(face(&faces[f],count)?)?,material_triangle(face(&faces[g],count)?)?];
        let replacement_material=[material_triangle(a)?,material_triangle(z)?];
        let ta=a.map(|j|topology[j].clone());let tz=z.map(|j|topology[j].clone());
        let parents=lineage(&all_lineage[f],&all_lineage[g],b,c)?;
        let chart_parents=lineage(&part["uvCharts"][chart_index]["sourceFaces"][f-chart_start],
            &part["uvCharts"][chart_index]["sourceFaces"][g-chart_start],b,c)?;
        part["triangles"][f]=json!(a);part["triangles"][g]=json!(z);
        part["topologyFaces"][f]=json!(ta);part["topologyFaces"][g]=json!(tz);
        part["sourceFaces"][f]=parents.clone();part["sourceFaces"][g]=parents.clone();
        part["uvCharts"][chart_index]["sourceFaces"][f-chart_start]=chart_parents.clone();
        part["uvCharts"][chart_index]["sourceFaces"][g-chart_start]=chart_parents;
        let (bindings,semantic)=super::semantic_refinement::flip_bindings(
            &result,part_index,[f,g],prior_material,replacement_material,b,c)?;
        if result["extras"]["asterionDiagonalFields"].is_null(){
            result["extras"]["asterionDiagonalFields"]=json!({"schema":"asterion.diagonal-fields/1","domains":[]});
        }
        let envelope=&mut result["extras"]["asterionDiagonalFields"];
        if envelope["schema"]!="asterion.diagonal-fields/1"{return Err("E_BINDING: retained original diagonal field scope".into());}
        let domains=envelope["domains"].as_array_mut().filter(|v|v.len()<65_536).ok_or("E_LIMIT: actual diagonal field history")?;
        domains.push(record);
        if !bindings.is_null(){
            // The order of the catalog is unchanged by a diagonal flip.
            // Retain original authority, not a series of rounded points.
            // An earlier binding must be exactly the input to this edit.
            let new_records=semantic["pointWitnesses"].as_array().ok_or("E_INVARIANT: actual native material point rebindings")?;
            if !new_records.is_empty(){
                if result["extras"]["asterionDiagonalMaterialPoints"].is_null(){
                    result["extras"]["asterionDiagonalMaterialPoints"]=json!({"schema":"asterion.diagonal-material-points/1","points":[]});
                }
                let envelope=&mut result["extras"]["asterionDiagonalMaterialPoints"];
                if envelope["schema"]!="asterion.diagonal-material-points/1"{return Err("E_BINDING: exact prior diagonal material authority schema".into());}
                let existing=envelope["points"].as_array_mut().ok_or("E_BINDING: actual prior diagonal material authority")?;
                let mut index=BTreeMap::new();
                for (i,row) in existing.iter().enumerate(){
                    b.charge(32,c)?;b.reserve(96)?;
                    let key=row["bindingOrdinal"].as_u64().ok_or("E_BINDING: prior binding ordinal")?;
                    if index.insert(key,i).is_some(){return Err("E_BINDING: duplicate prior material point authority".into());}
                }
                for row in new_records{
                    b.charge(32,c)?;
                    let key=row["bindingOrdinal"].as_u64().ok_or("E_INVARIANT: actual binding ordinal")?;
                    let bytes=crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                    b.reserve(bytes.checked_add(128).ok_or("E_LIMIT: persistent exact diagonal authority")?)?;
                    if let Some(&i)=index.get(&key){
                        let prior=&mut existing[i];
                        if prior["component"]!=row["component"]||prior["currentBinding"]!=row["originalBinding"]||
                            prior["exactOriginalPoint"]!=row["exactOriginalPoint"]{
                            return Err("E_BINDING: stale or conflicting prior diagonal material point authority".into());
                        }
                        prior["currentBinding"]=row["currentBinding"].clone();
                    }else{
                        if existing.len()>=65_536{return Err("E_LIMIT: retained exact material point catalog".into());}
                        index.insert(key,existing.len());existing.push(row.clone());
                    }
                }
            }
            result["semanticBindings"]=bindings;
        }
        b.reserve(1024)?;usage.insert((name,role));
        receipts.push(json!({"component":name,"operation":"replace-exact-interior-diagonal",
            "previous":[start,end],"replacement":[one,two],"orientedFaceSlots":[f,g],"sourceFaces":parents,
            "finiteNondegenerateBindSpaceMorphPoses":certified_poses,
            "commonAffineLinearSkinVerified":common_skin,
            "relativeAffineLinearSkinContinuousSpans":relative_skin,
            "dominantRelativeRotationGroupsVerified":rotating_skin.filter(|(_,w)|*w==diagonal_skin::RotationWitness::Dominant).map(|(n,_)|n),
            "principalAxisRelativeRotationGroupsVerified":rotating_skin.filter(|(_,w)|*w==diagonal_skin::RotationWitness::PrincipalCone).map(|(n,_)|n),
            "sharedQuaternionConeRelativeRotationGroupsVerified":rotating_skin.filter(|(_,w)|*w==diagonal_skin::RotationWitness::SharedCone).map(|(n,_)|n),
            "principalAxisHingeRailRotationGroupsVerified":rotating_skin.filter(|(_,w)|*w==diagonal_skin::RotationWitness::HingeRails).map(|(n,_)|n),
            "relativeSkinAndPositionMorphComposed":relative_morph,
            "relativeSkinAndDirectionMorphVerified":relative_shading,
            "continuousBindSpaceMorphSpans":curve_spans,"protectedStepMorphHolds":step_holds,"directedBindSpaceMorphSubdivisionCells":morph_cells,
            "geometryAndInterpolatedAttributes":"exact-unchanged-on-the-open-quadrilateral","semanticCorrespondence":semantic}));
    }
    for (component,labels) in selected{
        for label in labels{
            b.charge(1,c)?;
            b.charge(u64::try_from(usage.len())?,c)?;
            if !usage.iter().any(|(i,j)|*i==component&&j.as_str()==label){
                return Err("E_SCOPE: a declared semantic edit region was not actually retriangulated".into());
            }
        }
    }
    let updated=rows(&result,"components")?.iter().map(|component|json!({"id":component["id"],
        "topologyVertices":component["topologyVertices"],"uvVertices":component["uvVertices"],
        "sourceVertexWeights":component["sourceVertexWeights"],"sourceFaces":component["sourceFaces"],"charts":component["uvCharts"]})).collect::<Vec<_>>();
    result["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":updated});
    Ok(json!({"asset":result,"changedVertices":0,"topologyChanges":receipts,"insertedVertices":0,
        "untargetedState":"exactly-retained","authority":"pinned-prior-native-surface"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_diagonal_replacement_preserves_native_patch_coordinates_and_source_lineage(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=json!({"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[1.,1.,0.],[0.,1.,0.],[1.,0.,0.],[3.,0.,0.],[4.,0.,0.],[3.,1.,0.]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "uv":[[0.,0.],[1.,1.],[0.,1.],[1.,0.],[3.,0.],[4.,0.],[3.,1.]],
            "weights":[],"joint_indices":[],"triangles":[[0,1,2],[1,0,3],[4,5,6]],
            "topologyVertices":[10,11,12,13,14,15,16],"topologyFaces":[[10,11,12],[11,10,13],[14,15,16]],
            "uvVertices":[0,1,2,3,4,5,6],"sourceVertexWeights":[[[0,1]],[[1,1]],[[2,1]],[[3,1]],[[4,1]],[[5,1]],[[6,1]]],
            "uvCharts":[{"firstFace":0,"faceCount":2,"sourceFaces":[1,2]},{"firstFace":2,"faceCount":1,"sourceFaces":[3]}],
            "sourceFaces":[[1],[2],[3]],"faceLabels":["panel","panel","other"],"faceMaterials":[1,1,3]
        }],"extras":{}});
        let scope=json!({"schema":"asterion.surface-correction/1","mode":"retriangulate",
            "regions":[{"component":"surface","faceLabels":["panel"]}],"edgeFlips":[{"component":"surface","edge":[0,1]}]});
        let requirements=json!({"components":[{"component":"surface","featureEdges":[]}]});
        let protected=json!({"components":[{"component":"surface","featureEdges":[{"vertices":[1,0],"kind":"hard-edge"}]}]});
        assert!(flip(&source,&scope,&protected,&mut b,&c).is_err());
        let output=flip(&source,&scope,&requirements,&mut b,&c).unwrap();
        let part=&output["asset"]["components"][0];
        assert_eq!(part["triangles"],json!([[2,0,3],[3,1,2],[4,5,6]]));
        assert_eq!(part["topologyFaces"],json!([[12,10,13],[13,11,12],[14,15,16]]));
        assert_eq!(part["sourceFaces"],json!([[1,2],[1,2],[3]]));
        for key in ["vertices","uv","normals","faceLabels","faceMaterials","sourceVertexWeights"]{
            assert_eq!(part[key],source["components"][0][key]);
        }
        let mut semantic=source.clone();
        semantic["semanticBindings"]=json!([
            {"component":"surface","triangle":0,"target":"material-contact","authority":"pinned","locator":{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.125,0.75,0.125]}},
            {"component":"surface","triangle":0,"target":"painted-region","authority":"pinned"},
            {"component":"surface","triangle":1,"target":"painted-region","authority":"pinned"},
            {"component":"surface","triangle":2,"target":"untouched"}
        ]);
        let rebound=flip(&semantic,&scope,&requirements,&mut b,&c).unwrap();
        let bindings=&rebound["asset"]["semanticBindings"];
        assert_eq!(bindings[0]["triangle"],1);
        assert_eq!(bindings[0]["locator"]["barycentric"],json!([0.125,0.625,0.25]));
        assert_eq!(bindings[0]["authority"],"pinned");
        assert_eq!(bindings[1],semantic["semanticBindings"][1]);
        assert_eq!(bindings[2],semantic["semanticBindings"][2]);
        assert_eq!(bindings[3],semantic["semanticBindings"][3]);
        let records=&rebound["asset"]["extras"]["asterionDiagonalMaterialPoints"]["points"];
        assert_eq!(records.as_array().unwrap().len(),1);
        assert_eq!(records[0]["originalBinding"],semantic["semanticBindings"][0]);
        assert_eq!(records[0]["currentBinding"],bindings[0]);
        let inverse_scope=json!({"schema":"asterion.surface-correction/1","mode":"retriangulate",
            "regions":[{"component":"surface","faceLabels":["panel"]}],"edgeFlips":[{"component":"surface","edge":[2,3]}]});
        let restored=flip(&rebound["asset"],&inverse_scope,&requirements,&mut b,&c).unwrap();
        let restored_points=&restored["asset"]["extras"]["asterionDiagonalMaterialPoints"]["points"];
        assert_eq!(restored_points.as_array().unwrap().len(),1);
        assert_eq!(restored_points[0]["originalBinding"],records[0]["originalBinding"]);
        assert_eq!(restored_points[0]["exactOriginalPoint"],records[0]["exactOriginalPoint"]);
        assert_eq!(restored_points[0]["currentBinding"],restored["asset"]["semanticBindings"][0]);
        semantic["semanticBindings"][2]["authority"]=json!("different-source");
        assert!(flip(&semantic,&scope,&requirements,&mut b,&c).is_err());
        semantic["semanticBindings"][2]["authority"]=json!("pinned");
        semantic["semanticBindings"][0]["locator"]["barycentric"]=json!([0.125,0.75,0.126]);
        assert!(flip(&semantic,&scope,&requirements,&mut b,&c).is_err());
        let mut morphed=source.clone();
        let part=&mut morphed["components"][0];
        part["morphTargets"]=json!([{"positions":[[0.,0.,0.],[0.,0.,0.5],[0.,0.,0.25],[0.,0.,0.25],[0.,0.,0.],[0.,0.,0.],[0.,0.,0.]],
            "normals":vec![[0.,0.125,0.];7]}]);
        part["morphWeights"]=json!([0.25]);
        let edited=flip(&morphed,&scope,&requirements,&mut b,&c).unwrap();
        assert_eq!(edited["asset"]["components"][0]["morphTargets"],morphed["components"][0]["morphTargets"]);
        assert_eq!(edited["asset"]["extras"]["asterionDiagonalFields"]["domains"].as_array().unwrap().len(),1);
        assert_eq!(edited["topologyChanges"][0]["finiteNondegenerateBindSpaceMorphPoses"],1);
        let mut collapse=morphed.clone();
        collapse["components"][0]["morphTargets"][0]["positions"]=json!([[0.,0.,0.],[-1.,0.,0.],[0.,0.,0.],[-1.,0.,0.],
            [0.,0.,0.],[0.,0.,0.],[0.,0.,0.]]);
        let mut authorized=requirements.clone();
        authorized["components"][0]["diagonalMorphPoseChecks"]=json!({"schema":"asterion.diagonal-finite-morph-poses/1",
            "poses":[{"id":"quarter","weights":[0.25]},{"id":"three-quarters","weights":[0.75]}]});
        let finite=flip(&collapse,&scope,&authorized,&mut b,&c).unwrap();
        assert_eq!(finite["topologyChanges"][0]["finiteNondegenerateBindSpaceMorphPoses"],3);
        assert_eq!(finite["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["finiteMorphAuthority"],
            authorized["components"][0]["diagonalMorphPoseChecks"]);
        authorized["components"][0]["diagonalMorphPoseChecks"]["poses"][1]["weights"][0]=json!(1.);
        assert!(flip(&collapse,&scope,&authorized,&mut b,&c).is_err());
        collapse["timeline"]=json!({"times":[0.,1.],"channels":[{"target":{"kind":"component","id":"surface"},
            "path":"weights","interpolation":"CUBICSPLINE","samples":[[[0.],[0.],[4.]],[[-4.],[0.],[0.]]]}]});
        assert!(flip(&collapse,&scope,&requirements,&mut b,&c).is_err());
        collapse["timeline"]["channels"][0]["samples"][0][2][0]=json!(2.);
        collapse["timeline"]["channels"][0]["samples"][1][0][0]=json!(-2.);
        let animated=flip(&collapse,&scope,&requirements,&mut b,&c).unwrap();
        assert_eq!(animated["topologyChanges"][0]["continuousBindSpaceMorphSpans"],1);
        assert_eq!(animated["asset"]["timeline"],collapse["timeline"]);
        morphed["components"][0]["morphTargets"][0]["positions"][3][2]=json!(0.375);
        assert!(flip(&morphed,&scope,&requirements,&mut b,&c).is_err());
        let mut co_travel=source.clone();
        let joint=|id:&str,x:f64|json!({"id":id,"parent":null,"translation":[x,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        co_travel["joints"]=json!([joint("left",1.),joint("right",2.)]);
        let inverse=|x:f64|[[1.,0.,0.,x],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        co_travel["inverse_bind_matrices"]=json!([inverse(-1.),inverse(-2.)]);
        co_travel["components"][0]["joint_indices"]=json!([[0],[1],[0,1],[0,1],[0],[0],[0]]);
        co_travel["components"][0]["weights"]=json!([[1.],[1.],[0.25,0.75],[0.75,0.25],[1.],[1.],[1.]]);
        let mut isolated=Budget::new(1<<24,1<<25);
        let rebound=flip(&co_travel,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(rebound["topologyChanges"][0]["commonAffineLinearSkinVerified"],true);
        assert_eq!(rebound["asset"]["components"][0]["weights"],co_travel["components"][0]["weights"]);
        assert_eq!(rebound["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["commonAffineLinearSkin"],true);
        co_travel["inverse_bind_matrices"][1][0][3]=json!(-1.875);
        co_travel["components"][0]["weights"][3]=json!([0.625,0.375]);
        assert!(flip(&co_travel,&scope,&requirements,&mut isolated,&c).is_err());
        co_travel["inverse_bind_matrices"][1][0][3]=json!(-2.);
        co_travel["components"][0]["joint_indices"]=json!([[0],[1],[0],[1],[0],[0],[0]]);
        co_travel["components"][0]["weights"]=json!(vec![[1.];7]);
        co_travel["timeline"]=json!({"times":[0.,1.],"channels":[{"target":{"kind":"joint","id":"right"},
            "path":"translation","interpolation":"LINEAR","samples":[[2.,0.,0.],[2.5,0.,0.]]}]});
        let relative=flip(&co_travel,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(relative["topologyChanges"][0]["relativeAffineLinearSkinContinuousSpans"],1);
        assert_eq!(relative["asset"]["timeline"],co_travel["timeline"]);
        assert_eq!(relative["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["relativeAffineLinearSkin"],true);
        let mut rotated=source.clone();
        rotated["joints"]=json!([joint("left",0.),joint("right",0.),joint("wing",2.)]);
        rotated["inverse_bind_matrices"]=json!([inverse(0.),inverse(0.),inverse(-2.)]);
        rotated["timeline"]=json!({"times":[0.,1.],"channels":[{"target":{"kind":"joint","id":"wing"},
            "path":"rotation","interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]}]});
        rotated["components"][0]["joint_indices"]=json!([[0,2],[1,2],[0,2],[1,2],[0],[0],[0]]);
        rotated["components"][0]["weights"]=json!([[0.75,0.25],[0.75,0.25],[0.75,0.25],[0.75,0.25],[1.],[1.],[1.]]);
        let edited=flip(&rotated,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(edited["topologyChanges"][0]["dominantRelativeRotationGroupsVerified"],2);
        assert_eq!(edited["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["dominantRelativeRotationSkin"],true);
        assert_eq!(edited["asset"]["timeline"],rotated["timeline"]);
        rotated["components"][0]["weights"][3]=json!([0.875,0.125]);
        assert!(flip(&rotated,&scope,&requirements,&mut isolated,&c).is_err());
        rotated["components"][0]["weights"]=json!([[0.5,0.5],[0.5,0.5],[0.5,0.5],[0.5,0.5],[1.],[1.],[1.]]);
        assert!(flip(&rotated,&scope,&requirements,&mut isolated,&c).is_err());
        rotated["timeline"]["channels"][0]["samples"][1]=json!([0.,0.,0.25,0.9682458639144897]);
        let edited=flip(&rotated,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(edited["topologyChanges"][0]["principalAxisRelativeRotationGroupsVerified"],2);
        assert_eq!(edited["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["principalAxisRelativeRotationSkin"],true);
        let w=f64::from(0.98425096f32);
        rotated["timeline"]["channels"][0]["samples"][1]=json!([0.125,0.125,0.,w]);
        let edited=flip(&rotated,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(edited["topologyChanges"][0]["sharedQuaternionConeRelativeRotationGroupsVerified"],2);
        assert_eq!(edited["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["sharedQuaternionConeRelativeRotationSkin"],true);
        rotated["joints"][2]["translation"]=json!([0.,0.,0.]);
        rotated["inverse_bind_matrices"][2]=json!(inverse(0.));
        rotated["timeline"]["channels"][0]["samples"][1]=json!([0.,0.25,0.,0.9682458639144897]);
        // Original XY quad has left and right rails parallel to Y, with
        // genuinely distinct articulation weights from hinge to free edge.
        rotated["components"][0]["weights"]=json!([[0.875,0.125],[0.25,0.75],[0.875,0.125],[0.25,0.75],[1.],[1.],[1.]]);
        let edited=flip(&rotated,&scope,&requirements,&mut isolated,&c).unwrap();
        assert_eq!(edited["topologyChanges"][0]["principalAxisHingeRailRotationGroupsVerified"],2);
        assert_eq!(edited["asset"]["extras"]["asterionDiagonalFields"]["domains"][0]["principalAxisHingeRailRotationSkin"],true);
        rotated["components"][0]["weights"][0]=json!([0.75,0.25]);
        assert!(flip(&rotated,&scope,&requirements,&mut isolated,&c).is_err());
        let mut ownership=source.clone();
        ownership["components"][0]["faceOwnership"]=json!([["coat"],["body"],["other"]]);
        assert!(flip(&ownership,&scope,&requirements,&mut b,&c).is_err());
        let mut bad=source;
        bad["components"][0]["uv"][3][0]=json!(0.875);
        assert!(flip(&bad,&scope,&requirements,&mut b,&c).is_err());
        bad["components"][0]["uv"][3][0]=json!(1.);
        bad["components"][0]["faceMaterials"][0]=json!(2);
        assert!(flip(&bad,&scope,&requirements,&mut b,&c).is_err());
    }
}
