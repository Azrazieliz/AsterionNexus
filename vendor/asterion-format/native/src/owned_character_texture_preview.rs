//! Native, budgeted display projection of independently checked diffuse charts.
//! This is an unlit derived view, not a reconstruction of roughness, paint
//! shading, or the real Character mesh stored at the authoritative revision.
use super::{count,positive,tuple,Point};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn extent(level:usize)->Result<usize>{level.checked_add(1).and_then(|v|v.checked_mul(level.checked_add(2)?))
    .map(|n|n/2).ok_or_else(||"E_LIMIT: actual triangular native draw domain".into())}
fn index(level:usize,i:usize,j:usize)->usize{i*(level+1)-i*i.saturating_sub(1)/2+j}
pub(super) fn evaluate(controls:&[Point],degree:usize,weights:Point,current:&mut [Point],next:&mut [Point],
    b:&mut Budget,c:&AtomicBool)->Result<Point>{
    b.charge(u64::try_from(controls.len())?.checked_mul(12).ok_or("E_LIMIT: actual preview chart copies")?,c)?;
    current[..controls.len()].copy_from_slice(controls);
    // Triangular de Casteljau is separate from the fitted design-matrix basis
    // evaluator; all existing coefficient limits are respected at the edges.
    for level in (1..=degree).rev(){
        let n=extent(level-1)?;
        b.charge(u64::try_from(n)?.checked_mul(36).ok_or("E_LIMIT: actual texture preview de Casteljau work")?,c)?;
        for i in 0..level{for j in 0..level-i{
            let ids=[index(level,i+1,j),index(level,i,j+1),index(level,i,j)];
            next[index(level-1,i,j)]=std::array::from_fn(|k|(0..3).map(|p|weights[p]*current[ids[p]][k]).sum());
        }}
        current[..n].copy_from_slice(&next[..n]);
    }
    let rgb=current[0];
    if rgb.iter().any(|v|!v.is_finite()||*v< -64.*f64::EPSILON||*v>1.+64.*f64::EPSILON){
        return Err("E_NUMERIC: valid bounded linear diffuse preview shader input".into());
    }
    Ok(rgb.map(|v|v.clamp(0.,1.)))
}
pub(super) fn build(texture:&Value,vertices:&[Point],triangles:&[[usize;3]],component:&str,subdivisions:usize,policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if subdivisions==0||subdivisions>count(&policy["maximumSubdivisions"])?{
        return Err("E_LIMIT: actual owner-admitted texture preview subdivisions".into());
    }
    let degree=count(&texture["degree"])?;
    if degree==0||u64::try_from(degree)?>9_007_199_254_740_992||u64::try_from(subdivisions)?>9_007_199_254_740_992{
        return Err("E_RANGE: exactly representable triangular preview parameters".into());
    }
    let controls_count=extent(degree)?;
    let charts=texture["charts"].as_array().filter(|v|v.len()==triangles.len())
        .ok_or("E_INTEGRITY: native texture preview requires exact chart-to-surface incidence")?;
    let max_error=positive(&policy["maximumLinearColorError"])?;
    let coordinate_limit=positive(&policy["maximumCoordinateErrorMetres"])?;
    if max_error>1.{return Err("E_TYPE: normalized native texture preview error".into());}
    // Along the triangular grid, the maximum barycentric L1 distance from
    // an interior point to any one of its subtriangle vertices is 2/n.
    // Because all coefficients lie in [0,1], every barycentric second
    // partial derivative is bounded by d(d−1); first-order interpolation
    // errors cancel. The last terms cover projection arithmetic and vertex
    // color conversion to the native renderer's binary32 color values.
    let diameter=2./(subdivisions as f64);let degree_real=degree as f64;
    let analytic=0.5*degree_real*(degree_real-1.)*diameter*diameter;
    let arithmetic=(controls_count as f64+1.)*(degree_real+1.)*128.*f64::EPSILON;
    let color_bound=(analytic+arithmetic+2.*f64::from(f32::EPSILON))*(1.+32.*f64::EPSILON);
    if !color_bound.is_finite()||color_bound>max_error{
        return Ok(json!({"state":"unavailable-preview-accuracy-exceeds-grant","maximumLinearChannelErrorBound":if color_bound.is_finite(){Some(color_bound)}else{None},
            "subdivisions":subdivisions,"nativeMesh":null,"canonicalMutation":false}));
    }
    let mut supported=0usize;
    for (face,row) in charts.iter().enumerate(){
        b.charge(2,c)?;
        if row["face"].as_u64()!=Some(u64::try_from(face)?){return Err("E_INTEGRITY: exact native retained texture face locators".into());}
        if row["controls"].is_null(){continue;}
        if !matches!(row["state"].as_str(),Some("independently-supported-nonuniform-diffuse-chart"|
            "independently-checked-inferred-diffuse-texture-from-verified-boundaries")){
            return Err("E_EVIDENCE: preview cannot claim an unqualified texture chart".into());
        }
        supported+=1;
    }
    if supported==0{return Ok(json!({"state":"unavailable-no-independently-supported-charts","nativeMesh":null,"canonicalMutation":false}));}
    let per_face_triangles=subdivisions.checked_mul(subdivisions).ok_or("E_LIMIT: per-chart actual preview triangles")?;
    let per_face_vertices=extent(subdivisions)?;
    let n_triangles=per_face_triangles.checked_mul(supported).ok_or("E_LIMIT: aggregate texture preview triangles")?;
    let n_vertices=per_face_vertices.checked_mul(supported).ok_or("E_LIMIT: aggregate texture preview vertices")?;
    if n_triangles>count(&policy["maximumTriangles"])?||n_vertices>count(&policy["maximumVertices"])?||n_vertices>u32::MAX as usize{
        return Err("E_LIMIT: actual retained native texture preview geometry exceeds grant".into());
    }
    let memory=u64::try_from(n_triangles)?.checked_mul(384)
        .and_then(|n|n.checked_add(u64::try_from(n_vertices).ok()?.checked_mul(768)?))
        .and_then(|n|n.checked_add(u64::try_from(controls_count).ok()?.checked_mul(128)?))
        .and_then(|n|n.checked_add(u64::try_from(supported).ok()?.checked_mul(384)?))
        .ok_or("E_LIMIT: retained native texture preview geometry and color buffers")?;
    let baseline=b.live_bytes;b.reserve(memory)?;
    let result=(||->Result<Value>{
    let mut positions=Vec::with_capacity(n_vertices);let mut colors=Vec::with_capacity(n_vertices);
    let mut maximum_coordinate_error=0f64;
    let mut faces=Vec::<[usize;3]>::with_capacity(n_triangles);let mut provenance=Vec::with_capacity(supported);
    let mut current=vec![[0.;3];controls_count];let mut next=vec![[0.;3];controls_count];
    for (face,row) in charts.iter().enumerate(){
        b.charge(16,c)?;
        if row["controls"].is_null(){continue;}
        let controls=row["controls"].as_array().filter(|v|v.len()==controls_count).ok_or("E_INTEGRITY: actual preview control extent")?;
        b.charge(u64::try_from(controls.len())?.checked_mul(32).ok_or("E_LIMIT: actual texture preview control admission work")?,c)?;
        let controls=controls.iter().map(|value|{
            let rgb=tuple::<3>(value)?;
            if rgb.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_NUMERIC: actual calibrated diffuse controls outside gamut".into());}
            Ok(rgb)
        }).collect::<Result<Vec<_>>>()?;
        let base=positions.len();let source_triangle=triangles[face].map(|i|vertices[i]);
        let mut orientation=None;
        for axis in 0..3{
            let sign=crate::native_geometry::orientation_2d(source_triangle.map(|p|[p[(axis+1)%3],p[(axis+2)%3]]),b,c)?;
            if sign!=std::cmp::Ordering::Equal{orientation=Some((axis,sign));break;}
        }
        let (axis,expected_orientation)=orientation.ok_or("E_INTEGRITY: valid native source face for texture preview")?;
        for i in 0..=subdivisions{for j in 0..=subdivisions-i{
            b.charge(32,c)?;
            let integer=[i,j,subdivisions-i-j];let weights=integer.map(|v|v as f64/subdivisions as f64);
            let sum=weights.iter().copied().sum::<f64>();let weights=weights.map(|v|v/sum);
            let point:Point=std::array::from_fn(|k|(0..3).map(|p|weights[p]*source_triangle[p][k]).sum());
            if point.iter().any(|v|!v.is_finite()||v.abs()>f64::from(f32::MAX)){
                return Err("E_NUMERIC: actual bounded texture preview vertex coordinates".into());
            }
            let quantized=point.map(|v|f64::from(v as f32));
            let displacement=(0..3).map(|k|(point[k]-quantized[k]).abs()).sum::<f64>()*(1.+8.*f64::EPSILON);
            maximum_coordinate_error=maximum_coordinate_error.max(displacement);
            if maximum_coordinate_error>coordinate_limit{
                return Ok(json!({"state":"unavailable-native-preview-coordinate-error","nativeMesh":null,
                    "maximumCoordinateConversionErrorMetres":maximum_coordinate_error,"canonicalMutation":false}));
            }
            positions.push(quantized);
            let [r,g,z]=evaluate(&controls,degree,weights,&mut current,&mut next,b,c)?;
            colors.push([r,g,z,1.]);
        }}
        let start=faces.len();
        for i in 0..subdivisions{for j in 0..subdivisions-i{
            b.charge(32,c)?;
            let a=base+index(subdivisions,i,j);let z=base+index(subdivisions,i+1,j);let q=base+index(subdivisions,i,j+1);
            faces.push([a,z,q]);
            if i+j+2<=subdivisions{faces.push([z,base+index(subdivisions,i+1,j+1),q]);}
        }}
        if faces.len()-start!=per_face_triangles{return Err("E_INVARIANT: native texture subtriangle incidence".into());}
        for indices in &faces[start..]{
            let projected=indices.map(|id|{
                let p=positions[id];[p[(axis+1)%3],p[(axis+2)%3]]
            });
            if crate::native_geometry::orientation_2d(projected,b,c)?!=expected_orientation{
                return Ok(json!({"state":"unavailable-preview-native-conversion-collapses-face","sourceFace":face,
                    "nativeMesh":null,"canonicalMutation":false}));
            }
        }
        provenance.push(json!({"sourceFace":face,"renderedFaceStart":start,"renderedFaceCount":per_face_triangles,
            "textureAuthority":row["state"]}));
    }
    if faces.len()!=n_triangles||positions.len()!=n_vertices{return Err("E_INVARIANT: complete texture preview extent".into());}
    Ok(json!({"state":"available-derived-unlit-texture-view","subdivisions":subdivisions,
        "maximumLinearChannelErrorBound":color_bound,"maximumCoordinateConversionErrorMetres":maximum_coordinate_error,
        "actualTriangles":n_triangles,"actualVertices":n_vertices,
        "omittedUnresolvedSourceFaces":triangles.len()-supported,"sourceFaceRanges":provenance,
        "nativeMesh":{"materials":[{"baseColor":[1.,1.,1.,1.],"unlit":true}],
            "components":[{"id":component,"vertices":positions,"triangles":faces,"material":0,"colors":{"0":colors}}]},
        "scope":"analytic parameter-space chart interpolation, native vertex color conversion and independently checked native geometry conversion; excludes renderer pixels and acquisition uncertainty",
        "canonicalMutation":false}))
    })();
    b.live_bytes=baseline;
    let value=result?;
    let retained=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
    Ok(value)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn native_texture_preview_is_bounded_and_never_renders_unknown_chart_color(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let texture=json!({"degree":2,"charts":[{"face":0,"state":"independently-supported-nonuniform-diffuse-chart",
            "controls":[[0.15,0.2,0.4],[0.2,0.2,0.4],[0.4,0.2,0.4],[0.2,0.2,0.4],[0.3,0.2,0.4],[0.4,0.2,0.4]]},
            {"face":1,"state":"unresolved","controls":null}]});
        let vertices=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[1.,1.,0.]];
        let faces=[[0,1,2],[2,1,3]];
        let policy=json!({"maximumSubdivisions":8,"maximumTriangles":64,"maximumVertices":45,"maximumLinearColorError":0.07,
            "maximumCoordinateErrorMetres":1e-6});
        let result=build(&texture,&vertices,&faces,"cloak",8,&policy,&mut b,&c).unwrap();
        assert_eq!(result["actualTriangles"],64);
        assert_eq!(result["actualVertices"],45);
        assert_eq!(result["omittedUnresolvedSourceFaces"],1);
        assert_eq!(result["nativeMesh"]["components"][0]["colors"]["0"][0],json!([0.15,0.2,0.4,1.]));
        assert_eq!(build(&texture,&vertices,&faces,"cloak",4,&policy,&mut b,&c).unwrap()["state"],
            "unavailable-preview-accuracy-exceeds-grant");
        let translated=vertices.map(|[x,y,z]|[x+16_777_216.,y,z]);
        let mut loose=policy;loose["maximumCoordinateErrorMetres"]=json!(4.);
        assert_eq!(build(&texture,&translated,&faces,"cloak",8,&loose,&mut b,&c).unwrap()["state"],
            "unavailable-preview-native-conversion-collapses-face");
    }
}
