//! An explicitly authorized bounded preservation law for smooth mesh
//! normals during an exact geometric half-space edit. This does not claim
//! final lighting or any unmeasured surface property.
use super::{count,f32d,rows,vector,vertex,Plane,Point};
use crate::{native_geometry::exact_triangle_weights,owned_inference::Budget,owned_mechanics::interval::{sqrt_range,Range},Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};
const SCHEMA:&str="asterion.native-trim-normal-preservation/1";
pub(super) fn allowed(cut:&Value)->Result<Option<f64>>{
    let Some(scope)=cut.get("normalPreservation").filter(|v|!v.is_null())else{return Ok(None);};
    let limit=scope["maximumUnitVectorError"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=2.)
        .ok_or("E_SCOPE: explicit positive maximum physical normal direction discrepancy")?;
    if scope["schema"]!=SCHEMA||scope.as_object().is_none_or(|v|v.len()!=2){
        return Err("E_TYPE: actual bounded smooth trim normal preservation".into());
    }
    Ok(Some(limit))
}
pub(super) fn interpolated(raw:[Point;2],weights:[f64;3])->Result<Point>{
    let mixed=std::array::from_fn::<_,3,_>(|i|weights[0]*raw[0][i]+weights[1]*raw[1][i]);
    let length=libm::sqrt(mixed.iter().map(|x|x*x).sum());
    if !length.is_finite()||length<=1e-12{return Err("E_UNIDENTIFIED: trim cannot qualify a singular old shading direction".into());}
    Ok(mixed.map(|v|v/length))
}
fn norm_bound(a:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    // Squares are computed by mul with a nonnegative tightening for a
    // component interval straddling zero; it still encloses exact squares.
    let squared=a.into_iter().fold(Range::exact(0.),|value,axis|{
        if !axis.defined{return axis;}
        let minimum=if axis.low<=0.&&axis.high>=0.{0.}else{axis.low.abs().min(axis.high.abs())};
        let maximum=axis.low.abs().max(axis.high.abs());
        let lo=Range::exact(minimum).mul(Range::exact(minimum)).low.max(0.);
        let hi=Range::exact(maximum).mul(Range::exact(maximum)).high;
        value.add(Range::interval(lo,hi))
    });
    sqrt_range(squared,b,c)
}
fn dot(a:Point,z:Point)->Range{
    (0..3).fold(Range::exact(0.),|r,k|r.add(Range::exact(a[k]).mul(Range::exact(z[k]))))
}
fn direction_lower(original:[Point;3],proposed:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut lower=0f64;
    for pivot in original{
        b.charge(32,c)?;
        let scale=norm_bound(pivot.map(Range::exact),b,c)?;
        if !scale.defined||scale.low<=0.{continue;}
        let mut support=f64::INFINITY;
        for v in original.into_iter().chain(proposed){
            let t=dot(pivot,v).div(scale);
            if !t.defined{support=f64::NEG_INFINITY;break;}
            support=support.min(t.low);
        }
        lower=lower.max(support);
    }
    Ok(lower)
}
fn error_bound(source_positions:[Point;3],source_normals:[Point;3],child_positions:[Point;3],child_normals:[Point;3],
    b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let lower=direction_lower(source_normals,child_normals,b,c)?;
    if lower<=0.{return Err("E_UNIDENTIFIED: actual cut shading lacks a common nonsingular normal hemisphere".into());}
    let mut error=0f64;
    for (p,actual) in child_positions.into_iter().zip(child_normals){
        let Some(weight)=exact_triangle_weights(p,source_positions,b,c)?else{
            return Err("E_BINDING: actual cut vertex is not in its pinned original shade triangle".into());
        };
        let delta=std::array::from_fn(|k|(0..3).fold(Range::exact(0.),|n,i|
            n.add(Range::interval(weight[i][0],weight[i][1]).mul(Range::exact(source_normals[i][k]))))
            .sub(Range::exact(actual[k])));
        let e=norm_bound(delta,b,c)?;
        if !e.defined{return Err("E_NUMERIC: cut shading discrepancy is unbounded".into());}
        error=error.max(e.high);
    }
    // Before normalization both fields are affine in every actual child
    // triangle. The maximum difference is witnessed at a corner and both
    // material vectors stay above the directed lower norm bound.
    let bound=Range::exact(2.).mul(Range::exact(error)).div(Range::exact(lower));
    if !bound.defined{return Err("E_NUMERIC: actual normalized cut shading bound".into());}
    Ok(bound.high)
}
pub(super) fn observe(old:&Value,part:&Value,cut:&Value,mapping:&[Value],positions:&[Value],normals:&[Value],indices:&[Value],
    portable:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let limit=allowed(cut)?.ok_or("E_SCOPE: require explicit actual normal preservation authority")?;
    let plane=Plane::parse(cut)?;
    let before=rows(old,"vertices")?;let old_normals=rows(old,"normals")?;let old_triangles=rows(old,"triangles")?;
    let current_faces=rows(part,"triangles")?;
    let labels=rows(part,"faceLabels")?;
    let old_labels=rows(old,"faceLabels")?;
    let latest_lineage=rows(part,"sourceFaces")?;let old_lineage=rows(old,"sourceFaces")?;
    let cap=cut.pointer("/cap/faceLabel");
    if positions.len()!=normals.len()||before.len()!=old_normals.len()||indices.len()!=current_faces.len()*3
        ||labels.len()!=current_faces.len()||latest_lineage.len()!=labels.len()||old_labels.len()!=old_triangles.len()
        ||old_lineage.len()!=old_triangles.len(){return Err("E_BINDING: actual clipped normal domains and original normal arrays".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        b.reserve(u64::try_from(current_faces.len())?.checked_mul(96).ok_or("E_LIMIT: exact normal field cover ledger")?)?;
        let mut checked=BTreeSet::new();let mut maximum=0f64;
        for entry in mapping{
            b.charge(64,c)?;
            let original=count(&entry["sourceFace"])?;
            let old_row=old_triangles.get(original).and_then(Value::as_array).filter(|v|v.len()==3).ok_or("E_BINDING: immutable shade triangle")?;
            let mut original_pos=[[0.;3];3];let mut original_n=original_pos;
            for k in 0..3{
                let i=vertex(&old_row[k],before.len())?;
                original_pos[k]=vector(&before[i])?;original_n[k]=vector(&old_normals[i])?;
                if portable{original_pos[k]=f32d(original_pos[k]);original_n[k]=f32d(original_n[k]);}
            }
            for child in rows(entry,"derivedFaces")?{
                let child=count(child)?;
                if !checked.insert(child)||child>=labels.len()||labels[child]!=old_labels[original]
                    ||latest_lineage[child]!=old_lineage[original]||cap==Some(&labels[child]){
                    return Err("E_BINDING: actual clipped shade triangle has unrelated source identity".into());
                }
                let mut child_pos=[[0.;3];3];let mut child_n=child_pos;
                let mut seam=false;
                for k in 0..3{
                    let i=vertex(&indices[child*3+k],positions.len())?;
                    child_pos[k]=vector(&positions[i])?;child_n[k]=vector(&normals[i])?;
                    seam|=plane.side(child_pos[k],0.,b,c)?.0==Ordering::Equal;
                }
                if !seam{return Err("E_BINDING: selected child shading triangle is not an actual intersected surface".into());}
                maximum=maximum.max(error_bound(original_pos,original_n,child_pos,child_n,b,c)?);
            }
        }
        for (face,row) in indices.chunks_exact(3).enumerate(){
            b.charge(20,c)?;
            if cap==Some(&labels[face]){continue;}
            let mut affected=false;
            for index in row{let p=vector::<3>(&positions[vertex(index,positions.len())?])?;
                affected|=plane.side(p,0.,b,c)?.0==Ordering::Equal;}
            if affected!=checked.contains(&face){return Err("E_BINDING: actual clipped surface normal witness has a missing or surplus child triangle".into());}
        }
        if maximum>limit{return Err("E_CONSTRAINT: actual cut changes the existing smooth normal field beyond the signed bound".into());}
        Ok(json!({"checkedChildTriangles":checked.len(),"maximumContinuousUnitVectorErrorBound":maximum,
            "signedLimit":limit,"method":"actual exact barycentric containment and common-hemisphere full-surface normalized bounds",
            "decodedPortableSourceDomain":portable,"finalLightingOrPixelsVerified":false}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}
