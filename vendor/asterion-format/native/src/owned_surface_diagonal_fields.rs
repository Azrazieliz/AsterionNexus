//! Independently observe the actual conventional coefficients over the
//! original material quadrilateral of every retained native diagonal edit.
//! An affine field in native precision need not stay affine after binary32
//! projection, so accessors and exact projected interpolation are both checked.
use super::{array,count,Point};
use crate::{native_geometry::{orientation_2d,orientation_3d},owned_inference::Budget,Result};
use crate::owned_surface_edit::topology_edit::{diagonal_skin,exact_scalar,morph_path,morph_pose};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

fn vector<const N:usize>(value:&Value)->Result<[f64;N]>{
    let source=array(value)?;
    if source.len()!=N{return Err("E_EXPORT: exact decoded diagonal coordinate extent".into());}
    let mut result=[0.;N];
    for (out,value) in result.iter_mut().zip(source){*out=exact_scalar(value)?;}
    Ok(result)
}
fn rows_equal<const N:usize>(source:&Value,actual:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let (a,z)=(array(source)?,array(actual)?);
    if a.len()!=n||z.len()!=n{return Err("E_EXPORT: exact decoded diagonal field extent".into());}
    for (a,z) in a.iter().zip(z){
        b.charge(u64::try_from(N)?*16,c)?;
        let a=vector::<N>(a)?.map(|v|f64::from(v as f32));
        let z=vector::<N>(z)?;
        if a.iter().any(|v|!v.is_finite())||a!=z{return Err("E_EXPORT: actual decoded diagonal field coefficient changed".into());}
    }
    Ok(())
}
fn affine<const N:usize>(value:&Value,quad:[usize;4],plane:[[f64;2];4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let rows=array(value)?;
    let mut field=[[0.;N];4];
    for (i,id) in quad.into_iter().enumerate(){
        field[i]=vector::<N>(rows.get(id).ok_or("E_EXPORT: diagonal field vertex incidence")?)?;
    }
    for channel in 0..N{
        let graph=std::array::from_fn(|i|[plane[i][0],plane[i][1],field[i][channel]]);
        if orientation_3d(graph,b,c)?!=Ordering::Equal{
            return Err("E_EXPORT: actual portable diagonal changes a continuous affine field".into());
        }
    }
    Ok(())
}
fn projection(points:[Point;4],b:&mut Budget,c:&AtomicBool)->Result<[[f64;2];4]>{
    if orientation_3d(points,b,c)?!=Ordering::Equal{
        return Err("E_EXPORT: conventional projection introduced a diagonal-dependent fold".into());
    }
    for omitted in 0..3{
        let plane=points.map(|p|[p[(omitted+1)%3],p[(omitted+2)%3]]);
        let direction=orientation_2d([plane[0],plane[1],plane[2]],b,c)?;
        if direction==Ordering::Equal{continue;}
        for i in 1..4{
            if orientation_2d([plane[i],plane[(i+1)%4],plane[(i+2)%4]],b,c)?!=direction{
                return Err("E_EXPORT: conventional diagonal domain is no longer strictly convex".into());
            }
        }
        return Ok(plane);
    }
    Err("E_EXPORT: conventional diagonal domain is degenerate".into())
}
fn complete_fields(component:&Value,decoded:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for field in ["normals","uv","tangents"]{
        if component[field].is_null(){
            if field!="normals"&&!decoded[field].is_null(){return Err("E_EXPORT: added diagonal attribute field".into());}
            continue;
        }
        match field{
            "normals"=>rows_equal::<3>(&component[field],&decoded[field],extent,b,c)?,
            "uv"=>rows_equal::<2>(&component[field],&decoded[field],extent,b,c)?,
            _=>rows_equal::<4>(&component[field],&decoded[field],extent,b,c)?,
        }
    }
    let uv_sets=component.get("texcoords").filter(|v|!v.is_null()).or_else(||component.get("uvSets").filter(|v|!v.is_null()));
    let actual=decoded["texcoords"].as_object().ok_or("E_EXPORT: actual decoded UV sets")?;
    let mut expected=BTreeSet::new();
    if let Some(sets)=uv_sets{
        for (key,value) in sets.as_object().ok_or("E_TYPE: original diagonal UV sets")?{
            b.charge(16,c)?;b.reserve(96)?;expected.insert(key.as_str());
            rows_equal::<2>(value,actual.get(key).ok_or("E_EXPORT: omitted diagonal UV set")?,extent,b,c)?;
        }
    }
    if !component["uv"].is_null(){
        expected.insert("0");
        rows_equal::<2>(&component["uv"],actual.get("0").ok_or("E_EXPORT: omitted direct UV set")?,extent,b,c)?;
    }
    if actual.len()!=expected.len(){return Err("E_EXPORT: introduced native UV set".into());}
    let actual=decoded["colors"].as_object().ok_or("E_EXPORT: actual decoded color sets")?;
    if component["colors"].is_array(){
        if actual.len()!=1{return Err("E_EXPORT: actual single native color set".into());}
        rows_equal::<4>(&component["colors"],actual.get("0").ok_or("E_EXPORT: omitted native color set")?,extent,b,c)?;
    }else if let Some(sets)=component["colors"].as_object(){
        if sets.len()!=actual.len(){return Err("E_EXPORT: actual color set extent".into());}
        for (key,value) in sets{b.charge(16,c)?;rows_equal::<4>(value,actual.get(key).ok_or("E_EXPORT: omitted native color set")?,extent,b,c)?;}
    }else if !actual.is_empty(){return Err("E_EXPORT: introduced native color field".into());}
    let targets=component.get("morphTargets").or_else(||component.get("morph_targets"));
    let actual=array(&decoded["morphTargets"])?;
    if let Some(targets)=targets{
        let targets=array(targets)?;
        if targets.len()!=actual.len(){return Err("E_EXPORT: actual diagonal morph target order and extent".into());}
        if targets.is_empty(){
            if !decoded["morphWeights"].is_null()&&!array(&decoded["morphWeights"])?.is_empty(){
                return Err("E_EXPORT: weights introduced without native morphs".into());
            }
        }else{
            let native=component.get("morphWeights").or_else(||component.get("morph_weights")).map(array).transpose()?;
            let weights=array(&decoded["morphWeights"])?;
            if weights.len()!=targets.len()||native.is_some_and(|v|v.len()!=targets.len()){
                return Err("E_EXPORT: actual diagonal morph weights extent".into());
            }
            for (i,(a,z)) in targets.iter().zip(actual).enumerate(){
                b.charge(32,c)?;
                let w=if let Some(native)=native{exact_scalar(&native[i])?}else{0.};
                if f64::from(w as f32)!=exact_scalar(&weights[i])?{return Err("E_EXPORT: changed decoded morph weight".into());}
                for field in ["positions","normals","tangents"]{
                    if a[field].is_null(){
                        if !z[field].is_null(){return Err("E_EXPORT: introduced diagonal morph coefficient field".into());}
                    }else{rows_equal::<3>(&a[field],&z[field],extent,b,c)?;}
                }
            }
        }
    }else if !actual.is_empty()||!decoded["morphWeights"].is_null(){
        return Err("E_EXPORT: introduced native morph target or weights".into());
    }
    Ok(())
}

pub(super) fn observe(envelope:&Value,component:&Value,decoded:&Value,requirements:&Value,track:Option<&morph_path::Track<'_>>,scene:Option<(&Value,&Value)>,
    skin_ids:&[Vec<usize>],skin_weights:&[Vec<f64>],
    b:&mut Budget,c:&AtomicBool)->Result<(Value,usize)>{
    if envelope.is_null(){return Ok((Value::Null,0));}
    if envelope["schema"]!="asterion.diagonal-fields/1"{return Err("E_BINDING: actual original diagonal field domains".into());}
    let records=array(&envelope["domains"])?;
    if records.len()>65_536{return Err("E_LIMIT: actual retained diagonal field history".into());}
    let mut domains=0usize;
    let mut finite_poses=0usize;
    let mut curve_spans=0usize;
    let mut step_holds=0usize;
    let mut morph_cells=0usize;
    let mut common_skins=0usize;
    let mut uniform_skins=0usize;
    let mut uniform_skin_cells=0usize;
    let mut relative_skins=0usize;
    let mut relative_spans=0usize;
    let mut composed_tracks=0usize;
    let mut verified_direction_morph_domains=0usize;
    let mut rotating_domains=0usize;
    let mut rotating_groups=0usize;
    let mut cone_domains=0usize;
    let mut cone_groups=0usize;
    let mut shared_cone_domains=0usize;
    let mut shared_cone_groups=0usize;
    let mut hinge_rail_domains=0usize;
    let mut hinge_rail_groups=0usize;
    let native=array(&component["vertices"])?;let actual=array(&decoded["vertices"])?;
    for record in records{
        b.charge(24,c)?;
        if record["component"]!=component["id"]{continue;}
        if domains==0{b.with_live_scope(|b|complete_fields(component,decoded,native.len(),b,c))?;}
        let q=array(&record["quadRenderVertices"])?;
        if q.len()!=4{return Err("E_BINDING: original diagonal vertex incidence".into());}
        let quad=[count(&q[0])?,count(&q[1])?,count(&q[2])?,count(&q[3])?];
        if quad.iter().any(|&v|v>=native.len()||v>=actual.len()){
            return Err("E_BINDING: stale original diagonal vertex identity".into());
        }
        if !skin_ids.is_empty()||!skin_weights.is_empty()||
            decoded["jointSets"].as_object().is_some_and(|v|!v.is_empty())||
            decoded["weightSets"].as_object().is_some_and(|v|!v.is_empty()){
            diagonal_skin::bind_wire_palette(component,decoded,quad,b,c)?;
        }
        let mut points=[[0.;3];4];
        let original=array(&record["originalPointsMetres"])?;
        let ancestry=array(&record["originalVertexAncestry"])?;
        let topology=array(&record["originalTopologyVertices"])?;
        if original.len()!=4||ancestry.len()!=4||topology.len()!=4{return Err("E_BINDING: exact prior diagonal authority".into());}
        for (i,v) in quad.into_iter().enumerate(){
            b.charge(48,c)?;
            if component["sourceVertexWeights"].get(v)!=Some(&ancestry[i])||component["topologyVertices"].get(v)!=Some(&topology[i])||
                vector::<3>(&native[v])?!=vector::<3>(&original[i])?{
                return Err("E_BINDING: actual diagonal source geometry or ancestry changed".into());
            }
            // The generic scene coordinate tolerance is insufficient here:
            // a coherent planar translation or shear can preserve every
            // affine/rank predicate but change the protected posed domain.
            // Compare against the actual binary32 POSITION representation
            // of each original retained render vertex, just as for fields.
            let expected=vector::<3>(&original[i])?.map(|value|f64::from(value as f32));
            points[i]=vector::<3>(&actual[v])?;
            if expected.iter().any(|value|!value.is_finite())||points[i]!=expected{
                return Err("E_EXPORT: actual decoded diagonal position differs from retained binary32 projection".into());
            }
        }
        let plane=projection(points,b,c)?;
        // Compare the actual decoded field law, not the native coefficients
        // rounded in memory or a copied report from the edit producer.
        for (field,width) in [("normals",3),("uv",2),("tangents",4)]{
            if decoded[field].is_null(){continue;}
            match width{2=>affine::<2>(&decoded[field],quad,plane,b,c)?,3=>affine::<3>(&decoded[field],quad,plane,b,c)?,_=>affine::<4>(&decoded[field],quad,plane,b,c)?}
        }
        for (field,width) in [("texcoords",2),("colors",4)]{
            for rows in decoded[field].as_object().ok_or("E_EXPORT: decoded diagonal attribute sets")?.values(){
                if width==2{affine::<2>(rows,quad,plane,b,c)?;}else{affine::<4>(rows,quad,plane,b,c)?;}
            }
        }
        for target in array(&decoded["morphTargets"])?{
            for field in ["positions","normals","tangents"]{
                if !target[field].is_null(){affine::<3>(&target[field],quad,plane,b,c)?;}
            }
        }
        let authority=morph_pose::authority(requirements,&component["id"],b,c)?;
        if record["finiteMorphAuthority"]!=*authority{
            return Err("E_BINDING: retained diagonal pose bank differs from signed surface requirements".into());
        }
        let certified=morph_pose::certify(decoded,quad,authority,b,c)?;
        finite_poses=finite_poses.checked_add(certified).ok_or("E_LIMIT: decoded diagonal finite morph certifications")?;
        let (spans,holds,cells)=morph_path::certify(decoded,quad,track,b,c)?;
        curve_spans=curve_spans.checked_add(spans).ok_or("E_LIMIT: actual decoded diagonal morph spans")?;
        step_holds=step_holds.checked_add(holds).ok_or("E_LIMIT: actual decoded diagonal morph holds")?;
        morph_cells=morph_cells.checked_add(cells).ok_or("E_LIMIT: actual decoded diagonal morph cells")?;
        use diagonal_skin::RotationWitness;
        let mut witness=None;
        for kind in [RotationWitness::Dominant,RotationWitness::PrincipalCone,RotationWitness::SharedCone,RotationWitness::HingeRails]{
            let field=&record[kind.field()];
            if field.is_null(){continue;}
            if field!=true||witness.replace(kind).is_some(){
                return Err("E_BINDING: invalid retained diagonal rotation witness".into());
            }
        }
        let no_rotation=witness.is_none();
        if let Some(expected)=witness{
            if !record["relativeAffineLinearSkin"].is_null()||!record["commonAffineLinearSkin"].is_null(){
                return Err("E_BINDING: competing retained diagonal skin authority".into());
            }
            let (native,glb)=scene.ok_or("E_BINDING: independent active scene required for rotating diagonal skin proof")?;
            let (groups,observed)=diagonal_skin::reopen_rotating(native,glb,decoded,quad,track,authority,b,c)?;
            if observed!=expected{return Err("E_EXPORT: actual relative rotation certificate class changed after reopening".into());}
            let (domain_count,group_count)=match observed{
                RotationWitness::Dominant=>(&mut rotating_domains,&mut rotating_groups),
                RotationWitness::PrincipalCone=>(&mut cone_domains,&mut cone_groups),
                RotationWitness::SharedCone=>(&mut shared_cone_domains,&mut shared_cone_groups),
                RotationWitness::HingeRails=>(&mut hinge_rail_domains,&mut hinge_rail_groups),
            };
            *domain_count=domain_count.checked_add(1).ok_or("E_LIMIT: decoded rotating diagonal domains")?;
            *group_count=group_count.checked_add(groups).ok_or("E_LIMIT: decoded rotating diagonal groups")?;
        }else if record["relativeAffineLinearSkin"]==true&&record["commonAffineLinearSkin"].is_null()&&no_rotation{
            let (native,glb)=scene.ok_or("E_BINDING: independent active scene required for relative diagonal skin proof")?;
            let spans=diagonal_skin::reopen_relative(native,glb,decoded,quad,track,authority,b,c)?;
            relative_skins=relative_skins.checked_add(1).ok_or("E_LIMIT: decoded relative diagonal skin domains")?;
            relative_spans=relative_spans.checked_add(spans).ok_or("E_LIMIT: decoded relative diagonal skin spans")?;
            let modes=array(&decoded["morphTargets"])?;
            if modes.iter().any(|mode|!mode["positions"].is_null()){
                composed_tracks=composed_tracks.checked_add(1).ok_or("E_LIMIT: decoded relative skin and morph compositions")?;
            }
            if modes.iter().any(|mode|!mode["normals"].is_null()||!mode["tangents"].is_null()){
                verified_direction_morph_domains=verified_direction_morph_domains.checked_add(1)
                    .ok_or("E_LIMIT: decoded relative diagonal shading domains")?;
            }
        }else if record["commonAffineLinearSkin"]==true&&record["relativeAffineLinearSkin"].is_null()&&no_rotation{
            let (native,glb)=scene.ok_or("E_BINDING: independent active scene required for common-affine diagonal skin proof")?;
            diagonal_skin::reopen(native,glb,decoded,quad,b,c)?;
            common_skins=common_skins.checked_add(1).ok_or("E_LIMIT: decoded common-affine diagonal skin domains")?;
        }else if !record["commonAffineLinearSkin"].is_null()||!record["relativeAffineLinearSkin"].is_null()||!no_rotation{
            return Err("E_BINDING: invalid retained diagonal skin authority record".into());
        }else if !skin_ids.is_empty()||!skin_weights.is_empty()||
            decoded["jointSets"].as_object().is_some_and(|v|!v.is_empty())||
            decoded["weightSets"].as_object().is_some_and(|v|!v.is_empty()){
            if (!skin_ids.is_empty()||!skin_weights.is_empty())&&
                (skin_ids.len()!=actual.len()||skin_weights.len()!=actual.len()){
                return Err("E_EXPORT: incomplete decoded uniform skin incidence".into());
            }
            let (native,glb)=scene.ok_or("E_BINDING: independent active scene required for uniform skin rank proof")?;
            let cells=diagonal_skin::reopen_uniform(native,glb,decoded,quad,b,c)?;
            uniform_skins=uniform_skins.checked_add(1).ok_or("E_LIMIT: decoded uniform skin domains")?;
            uniform_skin_cells=uniform_skin_cells.checked_add(cells).ok_or("E_LIMIT: decoded uniform skin clock cells")?;
        }
        domains+=1;
    }
    if domains==0{return Ok((Value::Null,0));}
    b.reserve(512)?;
    Ok((json!({"actualDecodedDiagonalDomains":domains,"actualAffineFieldCoefficientsChecked":true,"actualProtectedSkinCoefficientsBoundToWire":true,
        "decodedMorphTargetCount":array(&decoded["morphTargets"])?.len(),
        "actualDecodedFiniteNondegenerateBindSpaceMorphPoses":finite_poses,
        "actualDecodedContinuousBindSpaceMorphSpans":curve_spans,"actualDecodedProtectedStepMorphHolds":step_holds,
        "actualDecodedDirectedBindSpaceMorphSubdivisionCells":morph_cells,
        "actualDecodedCommonAffineLinearSkinDomains":common_skins,
        "actualDecodedUniformSpatialSkinDomains":uniform_skins,"actualDecodedUniformSkinRankCells":uniform_skin_cells,
        "actualDecodedRelativeAffineLinearSkinDomains":relative_skins,"actualDecodedRelativeLinearSkinContinuousSpans":relative_spans,
        "actualDecodedRelativeSkinAndPositionMorphCompositions":composed_tracks,
        "actualDecodedRelativeSkinAndDirectionMorphDomains":verified_direction_morph_domains,
        "actualDecodedDominantRelativeRotationDomains":rotating_domains,"actualDecodedDominantRelativeRotationGroups":rotating_groups,
        "actualDecodedPrincipalAxisRelativeRotationDomains":cone_domains,"actualDecodedPrincipalAxisRelativeRotationGroups":cone_groups,
        "actualDecodedSharedQuaternionConeRotationDomains":shared_cone_domains,"actualDecodedSharedQuaternionConeRotationGroups":shared_cone_groups,
        "actualDecodedHingeRailRotationDomains":hinge_rail_domains,"actualDecodedHingeRailRotationGroups":hinge_rail_groups,
        "scope":"actual bind-space morphs, independently nondegenerate uniform spatial skin maps, common affine skin, and exact weighted affine geometry and independently bounded spatially constant directions for admitted shared-clock relative translations and morphs, plus independently rotating constant group mixtures with strict dominance or a shared positive-cosine cone, including distinct rotation axes, or actual spatial variation across exact principal-axis hinge rails"}),domains))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_reopened_relative_rotation_needs_equal_group_weights_and_strict_dominance(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let joint=|name:&str,x:f64|json!({"id":name,"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"translation":[x,0.,0.]});
        let inverse=|x:f64|[[1.,0.,0.,x],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let flat=|m:[[f64;4];4]|(0..4).flat_map(|j|(0..4).map(move|i|m[i][j])).collect::<Vec<_>>();
        let mut native=json!({"joints":[joint("A",0.),joint("B",0.),joint("rotor",2.)],
            "inverse_bind_matrices":[inverse(0.),inverse(0.),inverse(-2.)],
            "timeline":{"times":[0.,1.],"channels":[{"target":{"kind":"joint","id":"rotor"},"path":"rotation",
                "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]}]}});
        let node=|idx:usize,name:&str,x:f64|json!({"index":idx,"name":name,"rotation":[0.,0.,0.,1.],
            "scale":[1.,1.,1.],"translation":[x,0.,0.],"children":[]});
        let mut glb=json!({"nodes":[{"index":0,"mesh":0,"children":[]},node(1,"A",0.),node(2,"B",0.),node(3,"rotor",2.)],
            "document":{"nodes":[{},{},{},{}]},
            "skins":[{"joints":[1,2,3],"inverseBindMatrices":[flat(inverse(0.)),flat(inverse(0.)),flat(inverse(-2.))]}],
            "animations":[{"channels":[{"target":{"node":3,"path":"rotation"},"times":[0.,1.],"sampleWidth":4,
                "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]}]}]});
        let part=json!({"id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "topologyVertices":[10,11,12,13],"sourceVertexWeights":[[[10,1]],[[11,1]],[[12,1]],[[13,1]]],
            "normals":vec![[0.,0.,1.];4],"joint_indices":[[0,2],[1,2],[0,2],[1,2]],"weights":vec![[0.75,0.25];4]});
        let mut decoded=part.clone();decoded["texcoords"]=json!({});decoded["colors"]=json!({});decoded["morphTargets"]=json!([]);
        decoded["jointSets"]=json!({"0":[[0,2,0,0],[1,2,0,0],[0,2,0,0],[1,2,0,0]]});
        decoded["weightSets"]=json!({"0":vec![[0.75,0.25,0.,0.];4]});
        let envelope=json!({"schema":"asterion.diagonal-fields/1","domains":[{"component":"panel",
            "quadRenderVertices":[0,1,2,3],"originalPointsMetres":part["vertices"],
            "originalVertexAncestry":part["sourceVertexWeights"],"originalTopologyVertices":part["topologyVertices"],
            "dominantRelativeRotationSkin":true}]});
        let requirements=json!({"components":[{"component":"panel"}]});
        let read=|d:&Value,n:&Value,g:&Value,b:&mut Budget|observe(&envelope,&part,d,&requirements,None,Some((n,g)),&[],&[],b,&c);
        assert_eq!(read(&decoded,&native,&glb,&mut b).unwrap().0["actualDecodedDominantRelativeRotationGroups"],2);
        decoded["weightSets"]["0"][3]=json!([0.875,0.125,0.,0.]);
        assert!(read(&decoded,&native,&glb,&mut b).is_err());
        // Equal group totals are not enough: two half-weight opposing
        // rotations collapse the patch at the terminal half-turn.
        let mut balanced=part.clone();balanced["weights"]=json!(vec![[0.5,0.5];4]);
        decoded["weightSets"]=json!({"0":vec![[0.5,0.5,0.,0.];4]});
        assert!(observe(&envelope,&balanced,&decoded,&requirements,None,Some((&native,&glb)),&[],&[],&mut b,&c).is_err());
        decoded["weightSets"]=json!({"0":vec![[0.75,0.25,0.,0.];4]});
        glb["animations"][0]["channels"][0]["samples"][1]=json!([0.,1.,0.,0.]);
        assert!(read(&decoded,&native,&glb,&mut b).is_err());
        native["timeline"]["channels"][0]["samples"][1]=json!([0.,1.,0.,0.]);
        assert!(read(&decoded,&native,&glb,&mut b).is_ok());

        let mut cone=envelope.clone();
        let domain=&mut cone["domains"][0];
        domain.as_object_mut().unwrap().remove("dominantRelativeRotationSkin");
        domain["principalAxisRelativeRotationSkin"]=json!(true);
        decoded["weightSets"]=json!({"0":vec![[0.5,0.5,0.,0.];4]});
        let q=json!([0.,0.,0.25,0.9682458639144897]);
        native["timeline"]["channels"][0]["samples"][1]=q.clone();
        glb["animations"][0]["channels"][0]["samples"][1]=q;
        assert!(observe(&envelope,&balanced,&decoded,&requirements,None,Some((&native,&glb)),&[],&[],&mut b,&c).is_err()); // wrong proof class cannot be claimed
        let cone_read=|n:&Value,g:&Value,b:&mut Budget|observe(&cone,&balanced,&decoded,&requirements,None,Some((n,g)),&[],&[],b,&c);
        assert_eq!(cone_read(&native,&glb,&mut b).unwrap().0["actualDecodedPrincipalAxisRelativeRotationGroups"],2);
        // Both actual retained keys lie in the cone. The cubic z tangent
        // controls leave it between the keys, without ever losing quaternion norm.
        native["timeline"]["channels"][0]["interpolation"]=json!("CUBICSPLINE");
        native["timeline"]["channels"][0]["samples"]=json!([[[0.,0.,0.,0.],[0.,0.,0.,1.],[0.,0.,6.,0.]],
            [[0.,0.,-6.,0.],[0.,0.,0.,1.],[0.,0.,0.,0.]]]);
        glb["animations"][0]["channels"][0]["interpolation"]=json!("CUBICSPLINE");
        glb["animations"][0]["channels"][0]["samples"]=json!([[0.,0.,0.,0.],[0.,0.,0.,1.],[0.,0.,6.,0.],
            [0.,0.,-6.,0.],[0.,0.,0.,1.],[0.,0.,0.,0.]]);
        assert!(cone_read(&native,&glb,&mut b).is_err());

        let mut shared=cone.clone();
        let domain=&mut shared["domains"][0];
        domain.as_object_mut().unwrap().remove("principalAxisRelativeRotationSkin");
        domain["sharedQuaternionConeRelativeRotationSkin"]=json!(true);
        let shared_read=|n:&Value,g:&Value,b:&mut Budget|observe(&shared,&balanced,&decoded,&requirements,None,Some((n,g)),&[],&[],b,&c);
        // Different authored x and y quaternion tangent directions create
        // varying non-principal angular motion inside the shared cone.
        native["timeline"]["channels"][0]["samples"]=json!([[[0.,0.,0.,0.],[0.,0.,0.,1.],[0.25,0.,0.,0.]],
            [[0.,-0.25,0.,0.],[0.,0.,0.,1.],[0.,0.,0.,0.]]]);
        glb["animations"][0]["channels"][0]["samples"]=json!([[0.,0.,0.,0.],[0.,0.,0.,1.],[0.25,0.,0.,0.],
            [0.,-0.25,0.,0.],[0.,0.,0.,1.],[0.,0.,0.,0.]]);
        assert_eq!(shared_read(&native,&glb,&mut b).unwrap().0["actualDecodedSharedQuaternionConeRotationGroups"],2);
        // Same benign retained keys, no quaternion zero, but dot-based
        // relative cosine becomes negative inside the actual cubic span.
        native["timeline"]["channels"][0]["samples"][0][2][0]=json!(6.);
        native["timeline"]["channels"][0]["samples"][1][0][1]=json!(-6.);
        glb["animations"][0]["channels"][0]["samples"][2][0]=json!(6.);
        glb["animations"][0]["channels"][0]["samples"][3][1]=json!(-6.);
        assert!(shared_read(&native,&glb,&mut b).is_err());

        let mut hinge=shared.clone();
        let domain=&mut hinge["domains"][0];
        domain.as_object_mut().unwrap().remove("sharedQuaternionConeRelativeRotationSkin");
        domain["principalAxisHingeRailRotationSkin"]=json!(true);
        native["joints"][2]["translation"]=json!([0.,0.,0.]);
        native["inverse_bind_matrices"][2]=json!(inverse(0.));
        glb["nodes"][3]["translation"]=json!([0.,0.,0.]);
        glb["skins"][0]["inverseBindMatrices"][2]=json!(flat(inverse(0.)));
        let keys=json!([[0.,0.,0.,1.],[0.,0.25,0.,0.9682458639144897]]);
        native["timeline"]["channels"][0]["interpolation"]=json!("LINEAR");
        native["timeline"]["channels"][0]["samples"]=keys.clone();
        glb["animations"][0]["channels"][0]["interpolation"]=json!("LINEAR");
        glb["animations"][0]["channels"][0]["samples"]=keys;
        decoded["weightSets"]=json!({"0":[[0.875,0.125,0.,0.],[0.25,0.75,0.,0.],[0.25,0.75,0.,0.],[0.875,0.125,0.,0.]]});
        let mut rail=part.clone();rail["weights"]=json!([[0.875,0.125],[0.25,0.75],[0.25,0.75],[0.875,0.125]]);
        let hinge_read=|d:&Value,n:&Value,g:&Value,b:&mut Budget|observe(&hinge,&rail,d,&requirements,None,Some((n,g)),&[],&[],b,&c);
        assert_eq!(hinge_read(&decoded,&native,&glb,&mut b).unwrap().0["actualDecodedHingeRailRotationGroups"],2);
        decoded["weightSets"]["0"][3]=json!([0.75,0.25,0.,0.]);
        assert!(hinge_read(&decoded,&native,&glb,&mut b).is_err());
        decoded["weightSets"]["0"][3]=json!([0.875,0.125,0.,0.]);
        // Sibling bind frames still agree, but their altered pivot no longer
        // runs through the actual authored hinge rail.
        for i in 0..3{
            native["inverse_bind_matrices"][i]=json!(inverse(0.125));
            glb["skins"][0]["inverseBindMatrices"][i]=json!(flat(inverse(0.125)));
        }
        assert!(hinge_read(&decoded,&native,&glb,&mut b).is_err());
    }
    #[test]
    fn actual_affine_morph_diagonal_observation_rejects_replaced_and_nonaffine_deltas(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut part=json!({"id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "topologyVertices":[10,11,12,13],"sourceVertexWeights":[[[10,1]],[[11,1]],[[12,1]],[[13,1]]],
            "uv":[[0.,0.],[1.,0.],[1.,1.],[0.,1.]],"normals":vec![[0.,0.,1.];4],
            "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,0.25],[0.,0.,0.5],[0.,0.,0.25]]}],"morphWeights":[0.125]});
        let envelope=json!({"schema":"asterion.diagonal-fields/1","domains":[{"component":"panel",
            "quadRenderVertices":[0,1,2,3],"originalPointsMetres":part["vertices"],
            "originalVertexAncestry":part["sourceVertexWeights"],"originalTopologyVertices":part["topologyVertices"]}]});
        let mut decoded=part.clone();decoded["texcoords"]=json!({"0":part["uv"]});decoded["colors"]=json!({});
        let requirements=json!({"components":[{"component":"panel"}]});
        let result=observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).unwrap();
        assert_eq!(result.0["actualDecodedDiagonalDomains"],1);
        decoded["morphTargets"][0]["positions"][3][2]=json!(0.375);
        assert!(observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).is_err());
        // Consistent forged native and decoded coefficient values are still
        // not an affine field on the actual original quadrilateral.
        part["morphTargets"][0]["positions"][3][2]=json!(0.375);
        assert!(observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).is_err());
        part["morphTargets"][0]["positions"][3][2]=json!(0.25);
        decoded["morphTargets"][0]["positions"][3][2]=json!(0.25);
        decoded["vertices"][3][2]=json!(0.00001);
        assert!(observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).is_err());
        decoded["vertices"][3][2]=json!(0.);
        // Uniform planar translation preserves convexity and all affine
        // coefficients, but is not the encoded original protected domain.
        for point in decoded["vertices"].as_array_mut().unwrap(){
            point[0]=json!(point[0].as_f64().unwrap()+0.125);
        }
        let error=observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("retained binary32 projection"));
    }
    #[test]
    fn actual_binary32_projection_of_diagonal_coefficients_cannot_hide_default_morph_collapse(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let coefficient=-1.+2f64.powi(-26);
        let part=json!({"id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "topologyVertices":[10,11,12,13],"sourceVertexWeights":[[[10,1]],[[11,1]],[[12,1]],[[13,1]]],
            "uv":[[0.,0.],[1.,0.],[1.,1.],[0.,1.]],"normals":vec![[0.,0.,1.];4],
            "morphTargets":[{"positions":[[0.,0.,0.],[coefficient,0.,0.],[coefficient,0.,0.],[0.,0.,0.]]}],"morphWeights":[1.]});
        assert_eq!(morph_pose::certify(&part,[0,1,2,3],&Value::Null,&mut b,&c).unwrap(),1);
        let envelope=json!({"schema":"asterion.diagonal-fields/1","domains":[{"component":"panel",
            "quadRenderVertices":[0,1,2,3],"originalPointsMetres":part["vertices"],
            "originalVertexAncestry":part["sourceVertexWeights"],"originalTopologyVertices":part["topologyVertices"]}]});
        let mut decoded=part.clone();decoded["texcoords"]=json!({"0":part["uv"]});decoded["colors"]=json!({});
        decoded["morphTargets"][0]["positions"][1][0]=json!(f64::from(coefficient as f32));
        decoded["morphTargets"][0]["positions"][2][0]=json!(f64::from(coefficient as f32));
        let requirements=json!({"components":[{"component":"panel"}]});
        let error=observe(&envelope,&part,&decoded,&requirements,None,None,&[],&[],&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("collapsed or rank"));
    }
}
