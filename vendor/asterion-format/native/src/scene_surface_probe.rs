//! Link an authored semantic material point to the actual posed renderer,
//! real viewport winner, depth and RGBA. These are sampled observations,
//! not a continuous occlusion proof from an interpolated image.
use super::{position,Camera,NativeMode,NativeRendered,V3};
use crate::{owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn label(v:&Value)->Result<&str>{v.as_str().filter(|x|!x.is_empty()).ok_or_else(||"E_BINDING: exact semantic surface probe string".into())}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite surface probe scalar".into())}
fn ordinal(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_BINDING: exact native source triangle ordinal")?)?)}

// Use the original posed triangle and the exact binary32 camera basis
// promoted to a directed evaluator. A valid pixel ray can meet the interior
// of a triangle even when one original vertex lies behind the camera. Do
// not infer coverage from the clipped renderer's triangle fan.
fn pixel_depth(corners:[V3;3],xy:[usize;2],camera:&Camera)->Option<Range>{
    let exact=Range::exact;
    let u=exact(xy[0] as f64+0.5).sub(exact(f64::from(camera.width)*0.5)).div(exact(f64::from(camera.scale)));
    let v=exact(f64::from(camera.height)*0.5).sub(exact(xy[1] as f64+0.5)).div(exact(f64::from(camera.scale)));
    let axes=[camera.right,camera.up,camera.forward];
    let projected=corners.map(|vertex|{
        let relative:[Range;3]=std::array::from_fn(|k|exact(f64::from(vertex[k])).sub(exact(f64::from(camera.eye[k]))));
        let [x,y,z]=axes.map(|axis|(0..3).fold(exact(0.),|value,k|value.add(relative[k].mul(exact(f64::from(axis[k]))))));
        let factor=if camera.orthographic{exact(1.)}else{z};
        ([x.sub(u.mul(factor)),y.sub(v.mul(factor))],z)
    });
    let wedge=|a:[Range;2],z:[Range;2]|a[0].mul(z[1]).sub(a[1].mul(z[0]));
    let numerators:[Range;3]=std::array::from_fn(|i|wedge(projected[(i+1)%3].0,projected[(i+2)%3].0));
    let denominator=numerators[0].add(numerators[1]).add(numerators[2]);
    let weights=numerators.map(|n|n.div(denominator));
    if weights.iter().any(|w|!w.defined||w.low<=16.*f64::from(f32::EPSILON)){return None;}
    let depth=(0..3).fold(exact(0.),|depth,i|depth.add(weights[i].mul(projected[i].1)));
    (depth.defined&&depth.low>=f64::from(camera.near)&&depth.high<=f64::from(camera.far)).then_some(depth)
}

pub(super) fn observe(native:&Value,probes:&Value,frame:&NativeRendered,material_coordinates:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    if probes.is_null(){return Ok(Value::Null);}
    if frame.view.mode!=NativeMode::Surface||!frame.view.isolation.is_empty()||frame.view.legacy{
        return Err("E_SCOPE: sample persistent material anchors only in the actual whole-scene surface viewport".into());
    }
    let rows=probes.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact nonempty source-bound material probes")?;
    let parts=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: actual native probe parts")?;
    let semantic=frame.evaluated.bindings.as_array().ok_or("E_BINDING: complete actual semantic surface bindings")?;
    let camera=Camera::configured(frame.evaluated.bounds,frame.rendered.width,frame.rendered.height,&frame.view)?;
    let mut ids=BTreeSet::new();
    let mut result=Vec::new();result.try_reserve_exact(rows.len())?;
    for row in rows{
        b.charge(256,c)?;
        let identity=label(&row["id"])?;
        let component=label(&row["component"])?;
        let role=label(&row["role"])?;
        let triangle=ordinal(&row["triangle"])?;
        let tolerance=number(&row["maximumPixelDepthErrorMetres"])?;
        if row["schema"]!="asterion.native-semantic-surface-raster-probe/1"
            ||row.as_object().is_none_or(|v|v.len()!=7)||!ids.insert(identity)||tolerance<=0.{
            return Err("E_SCOPE: exact distinct named actual native semantic surface sample".into());
        }
        let raw=row["barycentric"].as_array().filter(|q|q.len()==3).ok_or("E_BINDING: actual persistent material point")?;
        let w=[number(&raw[0])?,number(&raw[1])?,number(&raw[2])?];
        if w.iter().any(|x|*x<=0.||*x>=1.)||(w.iter().sum::<f64>()-1.).abs()>1e-12{
            return Err("E_BINDING: normalized interior material-point correspondence".into());
        }
        b.reserve(u64::try_from(identity.len()+component.len()+role.len())?.checked_mul(4).and_then(|n|n.checked_add(4096))
            .ok_or("E_LIMIT: retained actual semantic material-point record")?)?;
        let mut selected=None;
        for (index,instance) in frame.evaluated.instances.iter().enumerate(){
            b.charge(16,c)?;
            if parts.get(instance.mesh).is_some_and(|p|p["id"]==component)&&selected.replace(index).is_some(){
                return Err("E_BINDING: exact singular actual native component at the probe".into());
            }
        }
        let i=selected.ok_or("E_BINDING: missing actual posed probe component")?;
        let instance=&frame.evaluated.instances[i];
        let mut role_matches=parts[instance.mesh]["faceLabels"].as_array().and_then(|v|v.get(triangle)).is_some_and(|v|v==role);
        for binding in semantic{
            b.charge(16,c)?;
            role_matches|=binding["node"]==instance.node&&(binding["primitive"].is_null()||binding["primitive"]==instance.primitive)
                &&binding["triangle"]==triangle&&binding["target"]==role;
        }
        if !role_matches{return Err("E_BINDING: unobserved semantic role cannot be inferred merely from a physical material or triangle".into());}
        let mut receipt=measure(frame,&camera,i,triangle,w,tolerance,material_coordinates,Some(parts),b,c)?;
        receipt["id"]=json!(identity);receipt["component"]=json!(component);receipt["role"]=json!(role);
        result.push(receipt);
    }
    Ok(json!({"schema":"asterion.native-posed-semantic-raster-observation/1","points":result,
        "clockSeconds":frame.view.time,"continuousOcclusionProved":false,
        "scope":"pixel-centre observation of the actual rendered depth and indexed source role"}))
}

fn measure(frame:&NativeRendered,camera:&Camera,i:usize,triangle:usize,w:[f64;3],tolerance:f64,material_coordinates:bool,source_parts:Option<&[Value]>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(256,c)?;
    let instance=&frame.evaluated.instances[i];
    let bound=instance.geometry.triangles.get(triangle).ok_or("E_BINDING: retained actual source material face")?;
    let corners=bound.map(|v|position(instance.world,instance.geometry.positions[v as usize]));
    let p:V3=std::array::from_fn(|k|(0..3).map(|j|w[j]*f64::from(corners[j][k])).sum::<f64>() as f32);
    let material=instance.face_material(triangle);
    let material=frame.evaluated.materials.get(material).ok_or("E_BINDING: actual posed probe material")?;
    let mut receipt=json!({"triangle":triangle,"orientedVertexIndices":bound,"barycentric":w,
        "worldPositionMetres":p,"evaluatedLinearBaseColor":material.base,
        "state":"outside-camera","pixel":null,"actualRgba":null,"actualDepthMetres":null,
        "targetDepthAtPixelCentreMetres":null,"targetDepthAtPixelCentreBoundsMetres":null,"winningFace":null,"winningFragmentOpacity8Bit":null});
    if material_coordinates{
        let weave=|coordinates:&[[f32;2]]|->Result<[f64;2]>{
            let [a,z,q]=bound.map(|v|coordinates.get(v as usize));
            let (a,z,q)=(a.ok_or("E_BINDING: actual UV anchor corner")?,z.ok_or("E_BINDING: actual UV anchor corner")?,q.ok_or("E_BINDING: actual UV anchor corner")?);
            Ok(std::array::from_fn(|k|w[0]*f64::from(a[k])+w[1]*f64::from(z[k])+w[2]*f64::from(q[k])))
        };
        let mut uv=serde_json::Map::new();
        for (index,coordinates) in &instance.geometry.uvs{
            b.charge(80,c)?;b.reserve(256)?;
            uv.insert(index.to_string(),json!(weave(coordinates)?));
        }
        let mut mapped=serde_json::Map::new();
        for (name,texture) in [
            ("baseColor",material.base_texture.as_ref()),("metallicRoughness",material.metal_texture.as_ref()),
            ("surfaceNormal",material.normal_texture.as_ref().map(|(texture,_)|texture)),
            ("occlusion",material.occlusion_texture.as_ref().map(|(texture,_)|texture)),("emission",material.emissive_texture.as_ref())]{
            if let Some(texture)=texture{
                b.charge(160,c)?;b.reserve(384)?;
                let q=weave(instance.geometry.uvs.get(&texture.texcoord).ok_or("E_BINDING: actual bound material texture coordinate lane")?)?;
                let transformed=texture.transform.map(|v|f64::from(v[0])*q[0]+f64::from(v[1])*q[1]+f64::from(v[2]));
                mapped.insert(name.to_string(),json!({"textureCoordinateSet":texture.texcoord,"atEvaluatedSamplerMap":transformed}));
            }
        }
        receipt["orientedPosedWorldCornersMetres"]=json!(corners);
        receipt["actualUvSets"]=json!(uv);
        receipt["actualEvaluatedSamplerCoordinates"]=json!(mapped);
        receipt["actualEvaluatedMaterialFactors"]=json!({"linearBaseColor":material.base,
            "metallicity":material.metallic,"roughness":material.roughness,"emissiveLinearRgb":material.emissive,
            "normalMapScale":material.normal_texture.as_ref().map(|(_,value)|value),
            "occlusionStrength":material.occlusion_texture.as_ref().map(|(_,value)|value),
            "opaqueOrMaskCutoff":material.mask,"blended":material.blend,"unlit":material.unlit,"doubleSided":material.double_sided});
    }
    let rendered=&frame.rendered;
    if let Some(projected)=camera.project(p,[0.;3]){
        if projected.camera_depth>=camera.near&&projected.camera_depth<=camera.far
            &&projected.xy[0]>=0.&&projected.xy[0]<rendered.width as f32
            &&projected.xy[1]>=0.&&projected.xy[1]<rendered.height as f32{
            let [x,y]=projected.xy.map(|z|z.floor() as usize);
            let pixel=y*rendered.width as usize+x;
            let id=rendered.ids[pixel];
            let actual=rendered.depth[pixel];
            receipt["pixel"]=json!([x,y]);
            receipt["actualRgba"]=json!(&rendered.rgba[pixel*4..pixel*4+4]);
            receipt["actualDepthMetres"]=json!(actual.is_finite().then_some(actual));
            receipt["state"]=json!("unresolved-raster-footprint");
            b.charge(1024,c)?;
            if let Some(expected)=pixel_depth(corners,[x,y],camera){
                    receipt["targetDepthAtPixelCentreMetres"]=json!(expected.low*0.5+expected.high*0.5);
                    receipt["targetDepthAtPixelCentreBoundsMetres"]=json!([expected.low,expected.high]);
                    if id!=u32::MAX{
                        let mut winner=None;
                        for &(begin,instance_index) in rendered.faces.iter().rev(){
                            b.charge(8,c)?;
                            if begin<=id{winner=Some((instance_index,(id-begin)as usize));break;}
                        }
                        let (other,face)=winner.ok_or("E_INTEGRITY: actual raster winner has no native face")?;
                        let hit=&frame.evaluated.instances[other];
                        if face>=hit.geometry.triangles.len(){return Err("E_INTEGRITY: actual raster face index".into());}
                        let component=if let Some(parts)=source_parts{
                            parts.get(hit.mesh).and_then(|part|part["id"].as_str())
                                .ok_or("E_INTEGRITY: actual winner lacks an authored native component")?
                        }else{hit.node_name.as_str()};
                        let indices=hit.geometry.triangles[face];
                        receipt["winningFace"]=json!({"component":component,"triangle":face,"orientedVertexIndices":indices});
                        if material_coordinates{
                            receipt["winningFace"]["orientedPosedWorldCornersMetres"]=json!(
                                indices.map(|i|position(hit.world,hit.geometry.positions[i as usize])));
                        }
                        // Report the actual oriented draw rather than
                        // assuming partition-local primitive ordinals
                        // match the authored native face ordinal.
                        let opacity=rendered.front_opacity[pixel];
                        receipt["winningFragmentOpacity8Bit"]=json!(opacity);
                        let actual=Range::exact(f64::from(actual));
                        let difference=actual.sub(expected);
                        if i==other&&face==triangle&&difference.defined&&difference.low>=-tolerance&&difference.high<=tolerance{
                            receipt["state"]=json!("observed-target-raster-fragment");
                        }else if difference.defined&&difference.high< -tolerance{
                            let cover=&frame.evaluated.materials[hit.face_material(face)];
                            receipt["state"]=json!(if opacity<255||cover.ray_transmission.is_some(){
                                "foreground-transmission-unresolved"
                            }else{"observed-opaque-foreground-raster-occlusion"});
                        }
                    }
            }
        }
    }
    Ok(receipt)
}

pub(crate) struct ConventionalProbe<'a>{
    pub component:&'a str,
    pub oriented_indices:[u32;3],
    pub posed_corners:[[f64;3];3],
    pub barycentric:[f64;3],
    pub pixel_depth_tolerance:f64,
}
fn canonical(face:[u32;3])->[u32;3]{
    face.min([face[1],face[2],face[0]]).min([face[2],face[0],face[1]])
}
type BoundDraw=(usize,usize,usize);
fn indexed_draws(frame:&NativeRendered,requests:&[ConventionalProbe<'_>],b:&mut Budget,c:&AtomicBool)->Result<Vec<BoundDraw>>{
    type Hit=Option<(usize,usize,[u32;3])>;
    let mut selected=BTreeMap::<&str,BTreeMap<[u32;3],Hit>>::new();
    b.reserve(u64::try_from(requests.len())?.checked_mul(384).ok_or("E_LIMIT: reopened semantic material point index")?)?;
    for request in requests{
        b.charge(96,c)?;
        selected.entry(request.component).or_default().insert(canonical(request.oriented_indices),None);
    }
    for &(_,i) in &frame.rendered.faces{
        b.charge(48,c)?;
        let draw=&frame.evaluated.instances[i];
        let Some(faces)=selected.get_mut(draw.node_name.as_str())else{continue;};
        let work=u64::from(usize::BITS-faces.len().leading_zeros()).checked_mul(16).and_then(|n|n.checked_add(48))
            .ok_or("E_LIMIT: actual oriented draw association work")?;
        for (face,&candidate) in draw.geometry.triangles.iter().enumerate(){
            b.charge(work,c)?;
            if let Some(hit)=faces.get_mut(&canonical(candidate)){
                if hit.replace((i,face,candidate)).is_some(){
                    return Err("E_BINDING: multiple actual reopened draws alias the source material point".into());
                }
            }
        }
    }
    let mut result=Vec::new();result.try_reserve_exact(requests.len())?;
    for request in requests{
        b.charge(160,c)?;
        let (i,triangle,actual)=selected.get(request.component).and_then(|faces|faces.get(&canonical(request.oriented_indices)))
            .and_then(|hit|*hit).ok_or("E_BINDING: actual reopened conventional draw omitted the exact oriented material point")?;
        let first=(0..3).find(|&j|(0..3).all(|k|actual[k]==request.oriented_indices[(j+k)%3]))
            .ok_or("E_INTEGRITY: reopened face index orientation selection")?;
        result.push((i,triangle,first));
    }
    Ok(result)
}

pub(crate) fn same_world_orientation(original:[[f64;3];3],actual:[[f64;3];3],tolerance:f64)->Option<usize>{
    let mut matches=None;
    for start in 0..3{
        if (0..3).all(|k|(0..3).all(|axis|(actual[k][axis]-original[(start+k)%3][axis]).abs()<=tolerance)){
            if matches.replace(start).is_some(){return None;}
        }
    }
    matches
}
fn bucket(corners:[[f64;3];3],tolerance:f64)->Option<[i64;3]>{
    let scaled:[f64;3]=std::array::from_fn(|axis|corners.iter().map(|p|p[axis]).sum::<f64>()/(3.*tolerance));
    // Keep quantization error below a small fraction of a cell so
    // adjacent-centroid lookup cannot discard a tolerance-bound face.
    if scaled.iter().any(|v|!v.is_finite()||v.abs()>4_398_046_511_104.){return None;}
    Some(scaled.map(|v|v.floor()as i64))
}
fn world_draws(frame:&NativeRendered,requests:&[ConventionalProbe<'_>],tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<BoundDraw>>{
    let mut selected=BTreeMap::<&str,BTreeMap<[i64;3],Vec<usize>>>::new();
    b.reserve(u64::try_from(requests.len())?.checked_mul(640).ok_or("E_LIMIT: source bounded spatial draw candidates")?)?;
    let mut hits=Vec::new();hits.try_reserve_exact(requests.len())?;
    for (i,p) in requests.iter().enumerate(){
        b.charge(384,c)?;
        if !(0..3).all(|j|(0..3).any(|axis|(p.posed_corners[j][axis]-p.posed_corners[(j+1)%3][axis]).abs()>2.*tolerance)){
            return Err("E_EVIDENCE: reindexed face corners are not distinguishable at the signed geometric binding tolerance".into());
        }
        let cell=bucket(p.posed_corners,tolerance).ok_or("E_SCOPE: source semantic point outside the certified spatial quantization domain")?;
        selected.entry(p.component).or_default().entry(cell).or_default().push(i);
        hits.push(None);
    }
    for &(_,i) in &frame.rendered.faces{
        b.charge(48,c)?;
        let draw=&frame.evaluated.instances[i];
        let Some(candidate_cells)=selected.get(draw.node_name.as_str())else{continue;};
        let work=u64::from(usize::BITS-candidate_cells.len().leading_zeros()).checked_mul(48).and_then(|v|v.checked_add(384))
            .ok_or("E_LIMIT: bounded spatial association lookup work")?;
        for (face,&vertices) in draw.geometry.triangles.iter().enumerate(){
            b.charge(work,c)?;
            let corners=vertices.map(|v|position(draw.world,draw.geometry.positions[v as usize]).map(f64::from));
            let Some([x,y,z])=bucket(corners,tolerance)else{continue;};
            // Each coordinate can move by at most one bucket width
            // under the requested vertex error. The second bucket also
            // encloses floating rounding at exactly separated boundaries.
            for (cell,indices) in candidate_cells.range([x-2,i64::MIN,i64::MIN]..=[x+2,i64::MAX,i64::MAX]){
                b.charge(32,c)?;
                if cell[1].abs_diff(y)>2||cell[2].abs_diff(z)>2{continue;}
                for &probe in indices{
                    b.charge(192,c)?;
                    if let Some(first)=same_world_orientation(requests[probe].posed_corners,corners,tolerance){
                        if hits[probe].replace((i,face,first)).is_some(){
                            return Err("E_BINDING: multiple active conventional faces fit the source geometric footprint".into());
                        }
                    }
                }
            }
        }
    }
    let mut result=Vec::new();result.try_reserve_exact(hits.len())?;
    for hit in hits{
        b.charge(80,c)?;
        result.push(hit.ok_or("E_BINDING: no independently posed oriented GLB face matched the requested source geometry")?);
    }
    Ok(result)
}

/// Rebind the signed points in one scan of active material partitions.
/// Cyclic index changes carry barycentric weights with them. Reversed,
/// duplicated or missing incidence cannot claim correspondence.
pub(crate) fn observe_reopened_points(frame:&NativeRendered,requests:&[ConventionalProbe<'_>],world_binding:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if frame.view.mode!=NativeMode::Surface||!frame.view.isolation.is_empty()||frame.view.legacy{
        return Err("E_SCOPE: reopen material points only in the actual whole-scene surface viewport".into());
    }
    let matches=if let Some(tolerance)=world_binding{world_draws(frame,requests,tolerance,b,c)?}
        else{indexed_draws(frame,requests,b,c)?};
    let camera=Camera::configured(frame.evaluated.bounds,frame.rendered.width,frame.rendered.height,&frame.view)?;
    let mut result=Vec::new();result.try_reserve_exact(requests.len())?;
    for (request,(i,triangle,first)) in requests.iter().zip(matches){
        b.charge(256,c)?;
        b.reserve(4096)?;
        let mut observed=measure(frame,&camera,i,triangle,std::array::from_fn(|k|request.barycentric[(first+k)%3]),
            request.pixel_depth_tolerance,true,None,b,c)?;
        observed["correspondenceAuthority"]=json!(if world_binding.is_some(){"unique-oriented-posed-world-triangle"}else{"oriented-indexed-output-triangle"});
        let draw=&frame.evaluated.instances[i];
        observed["actualReopenedDraw"]=json!({"node":draw.node,"mesh":draw.mesh,"primitive":draw.primitive,
            "triangle":triangle,"orientedVertexIndices":observed["orientedVertexIndices"],"barycentricCornerRotation":first});
        result.push(observed);
    }
    Ok(result)
}

#[cfg(test)]
mod future_semantic_point_raster_fixtures{
    use super::*;
    use crate::scene_asset::{rasterize_native_scene,RenderBudget};

    #[test]
    fn geometric_rebinding_rejects_reversed_order_and_ambiguous_near_collision(){
        let a=[[0.,0.,0.],[1.,0.,0.],[0.2,0.8,0.]];
        assert_eq!(same_world_orientation(a,[a[2],a[0],a[1]],0.00001),Some(2));
        assert_eq!(same_world_orientation(a,[a[0],a[2],a[1]],0.00001),None);
        let b=[[0.,0.,0.],[0.000001,0.,0.],[0.000004,0.000005,0.]];
        assert_eq!(same_world_orientation(b,b,0.00001),None);
    }

    #[test]
    fn independently_reopens_visible_mark_after_source_triangle_crosses_camera_plane()->Result<()>{
        let cancel=AtomicBool::new(false);
        let budget=RenderBudget::default();
        let scene=json!({"components":[{
            "id":"cloth","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,3.5]],"triangles":[[0,1,2]],
            "faceLabels":["painted-highlight"]
        }]});
        let view=json!({"mode":"surface","background":[0,0,0,0],"camera":{"position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"perspective","verticalFovDegrees":60.,"near":0.1,"far":10.},
            "lighting":{"ambient":[1.,1.,1.],"exposure":1.,"toneMap":"linear","directional":[]},
            "nativeSurfacePointProbes":[{"schema":"asterion.native-semantic-surface-raster-probe/1","id":"highlight:cloth",
                "component":"cloth","triangle":0,"role":"painted-highlight",
                "barycentric":[0.25,0.25,0.5],"maximumPixelDepthErrorMetres":1e-4}]});
        let denied=|_:&str,_:usize,_:&AtomicBool|Err("E_EVIDENCE: unexpected texture read in native fixture".into());
        let shown=rasterize_native_scene(&scene,&view,64,64,&budget,&denied,&cancel)?;
        let p=&shown.metadata["sampledSurfacePointObservation"]["points"][0];
        assert_eq!(p["state"],"observed-target-raster-fragment");
        assert_eq!(p["pixel"],json!([32,32]));
        // At that pixel the sampled ray is slightly below the anchor.
        // The source plane satisfies z_world=1.75*(y_world+1).
        let viewport=super::super::NativeView::from_value(&view)?;
        let camera=Camera::configured([[0.;3];2],64,64,&viewport)?;
        let depth=1.25/(1.-1.75*0.5/f64::from(camera.scale));
        let witnessed=&p["targetDepthAtPixelCentreBoundsMetres"];
        assert!(witnessed[0].as_f64().unwrap()<=depth&&witnessed[1].as_f64().unwrap()>=depth);
        let mut hidden=view.clone();hidden["camera"]["near"]=json!(1.5);
        let clipped=rasterize_native_scene(&scene,&hidden,64,64,&budget,&denied,&cancel)?;
        assert_eq!(clipped.metadata["sampledSurfacePointObservation"]["points"][0]["state"],"outside-camera");
        Ok(())
    }

    #[test]
    fn actual_raster_changes_visibility_without_reassigning_the_original_material_role()->Result<()>{
        let cancel=AtomicBool::new(false);
        let budget=RenderBudget::default();
        let mut scene=json!({"components":[{
            "id":"cloth","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "faceLabels":["painted-highlight"]
        }]});
        let mut view=json!({"mode":"surface","background":[0,0,0,0],"camera":{"position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"orthographic","height":3.,"near":0.1,"far":10.},
            "lighting":{"ambient":[1.,1.,1.],"exposure":1.,"toneMap":"linear","directional":[]},
            "nativeSurfacePointProbes":[{"schema":"asterion.native-semantic-surface-raster-probe/1","id":"highlight:cloth",
                "component":"cloth","triangle":0,"role":"painted-highlight",
                "barycentric":[0.25,0.25,0.5],"maximumPixelDepthErrorMetres":1e-5}]});
        let denied=|_:&str,_:usize,_:&AtomicBool|Err("E_EVIDENCE: unexpected external texture read in native fixture".into());
        let shown=rasterize_native_scene(&scene,&view,64,64,&budget,&denied,&cancel)?;
        let p=&shown.metadata["sampledSurfacePointObservation"]["points"][0];
        assert_eq!(p["state"],"observed-target-raster-fragment");
        assert_eq!(p["winningFace"]["component"],"cloth");
        assert_eq!(p["pixel"],json!([32,32]));
        scene["components"].as_array_mut().unwrap().push(json!({
            "id":"hair","vertices":[[-1.,-1.,0.5],[1.,-1.,0.5],[0.,1.,0.5]],"triangles":[[0,1,2]]
        }));
        let covered=rasterize_native_scene(&scene,&view,64,64,&budget,&denied,&cancel)?;
        let blocked=&covered.metadata["sampledSurfacePointObservation"]["points"][0];
        assert_eq!(blocked["state"],"observed-opaque-foreground-raster-occlusion");
        assert_eq!(blocked["winningFace"]["component"],"hair");
        assert_eq!(blocked["worldPositionMetres"],p["worldPositionMetres"]);
        assert_eq!(blocked["role"],p["role"]);
        assert_eq!(blocked["winningFragmentOpacity8Bit"],255);
        scene["materials"]=json!([{"id":"translucent-hair","base_color":[1.,1.,1.,0.5],"alphaMode":"BLEND"}]);
        scene["components"][1]["material"]=json!(0);
        // Keep the original target independently opaque.
        scene["materials"].as_array_mut().unwrap().push(json!({"id":"opaque-cloth","base_color":[1.,1.,1.,1.]}));
        scene["components"][0]["material"]=json!(1);
        let mixed=rasterize_native_scene(&scene,&view,64,64,&budget,&denied,&cancel)?;
        let mixed=&mixed.metadata["sampledSurfacePointObservation"]["points"][0];
        assert_eq!(mixed["state"],"foreground-transmission-unresolved");
        assert_eq!(mixed["winningFragmentOpacity8Bit"],128);
        assert_eq!(mixed["actualRgba"][3],255);
        view["nativeSurfacePointProbes"][0]["role"]=json!("unbound-role");
        assert!(rasterize_native_scene(&scene,&view,64,64,&budget,&denied,&cancel).is_err());
        Ok(())
    }
}
