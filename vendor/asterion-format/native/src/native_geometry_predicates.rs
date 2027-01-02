//! Exact finite-input orientation and surface intersection predicates.
//! Incidence is supplied by the actual mesh. Equal coordinates do not silently
//! weld different vertices or authorize contact between independent surfaces.
use super::{Arithmetic,Budget,Bvh,Point,Triangle,Result,EXACT_SCRATCH,exponent,next_up};
use num_bigint::{BigInt,Sign};
use serde_json::{json,Value};
use std::{cmp::Ordering,sync::atomic::AtomicBool};
#[path="native_geometry_distance.rs"]mod distance;
pub(crate) use distance::{exact_point_radius_order,exact_radius_distance_order,exact_triangle_envelopes};

fn opposite(a:Sign,b:Sign)->bool{matches!((a,b),(Sign::Plus,Sign::Minus)|(Sign::Minus,Sign::Plus))}
fn orient2(points:[[f64;2];3],a:&mut Arithmetic<'_>)->Result<BigInt>{
    let e=exponent(points.into_iter().flatten());let p=points.map(|v|[v[0],v[1],0.]);
    let p0=a.vector(p[0],e)?;let p1=a.vector(p[1],e)?;let p2=a.vector(p[2],e)?;
    let x=a.vector_sub(&p1,&p0)?;let y=a.vector_sub(&p2,&p0)?;let u=a.mul(&x[0],&y[1])?;let v=a.mul(&x[1],&y[0])?;a.sub(&u,&v)
}
fn orient3(points:[Point;4],a:&mut Arithmetic<'_>)->Result<BigInt>{
    let e=exponent(points.into_iter().flatten());let p0=a.vector(points[0],e)?;let p1=a.vector(points[1],e)?;
    let p2=a.vector(points[2],e)?;let p3=a.vector(points[3],e)?;
    let x=a.vector_sub(&p1,&p0)?;let y=a.vector_sub(&p2,&p0)?;let z=a.vector_sub(&p3,&p0)?;let cross=a.cross(&x,&y)?;a.dot(&cross,&z)
}
fn sign_order(sign:Sign)->Ordering{match sign{Sign::Minus=>Ordering::Less,Sign::NoSign=>Ordering::Equal,Sign::Plus=>Ordering::Greater}}
pub fn orientation_2d(points:[[f64;2];3],b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    if points.iter().flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite exact planar coordinates".into());}
    b.reserve(EXACT_SCRATCH)?;let result=orient2(points,&mut Arithmetic{budget:b,cancel:c}).map(|v|sign_order(v.sign()));b.release(EXACT_SCRATCH);result
}
pub fn orientation_3d(points:[Point;4],b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    if points.iter().flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite exact spatial coordinates".into());}
    b.reserve(EXACT_SCRATCH)?;let result=orient3(points,&mut Arithmetic{budget:b,cancel:c}).map(|v|sign_order(v.sign()));b.release(EXACT_SCRATCH);result
}
/// A directed membership filter with exact binary64 boundary admission.
/// The returned weights are sampling coordinates, not incidence evidence:
/// the admission itself uses outward intervals or exact dyadic rationals.
pub(crate) fn planar_material_weights(point:[f64;2],placed:[[f64;2];3],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<[f64;3]>>{
    use crate::owned_mechanics::interval::Range;
    if point.into_iter().chain(placed.into_iter().flatten()).any(|x|!x.is_finite()){
        return Err("E_TYPE: finite actual planar material incidence".into());
    }
    b.charge(96,c)?;
    if (0..2).any(|axis|{
        let lo=placed.iter().map(|q|q[axis]).fold(f64::INFINITY,f64::min);
        let hi=placed.iter().map(|q|q[axis]).fold(f64::NEG_INFINITY,f64::max);
        point[axis]<lo||point[axis]>hi
    }){return Ok(None);}
    let sub=|a:[f64;2],z:[f64;2]|[0,1].map(|i|Range::exact(a[i]).sub(Range::exact(z[i])));
    let det=|u:[Range;2],v:[Range;2]|u[0].mul(v[1]).sub(u[1].mul(v[0]));
    let [a,z,q]=placed;
    let u=sub(z,a);let v=sub(q,a);let d=sub(point,a);
    let area=det(u,v);
    if area.defined&&(area.low>0.||area.high<0.){
        if let Some(vertex)=placed.iter().position(|q|*q==point){
            let mut weights=[0.;3];weights[vertex]=1.;return Ok(Some(weights));
        }
    }
    let t=det(d,v).div(area);let u=det(u,d).div(area);
    let ranges=[Range::exact(1.).sub(t).sub(u),t,u];
    if ranges.iter().any(|r|r.defined&&(r.high<0.||r.low>1.)){return Ok(None);}
    if ranges.iter().all(|r|r.defined&&r.low>0.&&r.high<1.){
        let diff=|a:[f64;2],z:[f64;2]|[a[0]-z[0],a[1]-z[1]];
        let det=|u:[f64;2],v:[f64;2]|u[0]*v[1]-u[1]*v[0];
        let u=diff(z,a);let v=diff(q,a);let d=diff(point,a);let area=det(u,v);
        let x=det(d,v)/area;let y=det(u,d)/area;
        return Ok(Some([(1.-x)-y,x,y]));
    }
    // A real shared edge can round to a negative weight, e.g.
    // 1 - 0.9 - 0.1. Exact dyadic incidence cannot lose that layer.
    let lift=|p:[f64;2]|[p[0],p[1],0.];
    Ok(exact_triangle_weights(lift(point),placed.map(lift),b,c)?.map(|w|
        w.map(|[lo,hi]|lo+(hi-lo)*0.5)))
}

/// Compare two actual inverse affine material addresses at the same planar
/// ray. The source position is a rational combination of the original
/// triangle and signed flow, not a rounded barycentric interpolation.
pub(crate) fn planar_inverse_maps_agree(
    point:[f64;2], placed:[[[f64;2];3];2], original:[[[f64;2];3];2],
    flow:[[f64;2];2], b:&mut Budget, c:&AtomicBool,
)->Result<bool>{
    if point.into_iter().chain(placed.into_iter().flatten().flatten())
        .chain(original.into_iter().flatten().flatten()).chain(flow.into_iter().flatten())
        .any(|v|!v.is_finite()){
        return Err("E_TYPE: finite planar material chart coordinates".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<bool>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let posed_exp=exponent(placed.into_iter().flatten().flatten().chain(point));
        let source_exp=exponent(original.into_iter().flatten().flatten().chain(flow.into_iter().flatten()));
        let p=a.vector([point[0],point[1],0.],posed_exp)?;
        let mut addresses=Vec::with_capacity(2);
        for side in 0..2{
            let [u,v,w]=placed[side];
            let u=a.vector([u[0],u[1],0.],posed_exp)?;
            let v=a.vector([v[0],v[1],0.],posed_exp)?;
            let w=a.vector([w[0],w[1],0.],posed_exp)?;
            let pu=a.vector_sub(&u,&p)?;let pv=a.vector_sub(&v,&p)?;let pw=a.vector_sub(&w,&p)?;
            let [_,_,a0]=a.cross(&pv,&pw)?;
            let [_,_,a1]=a.cross(&pw,&pu)?;
            let [_,_,a2]=a.cross(&pu,&pv)?;
            let first=a.add(&a0,&a1)?;let denominator=a.add(&first,&a2)?;
            if denominator.sign()==Sign::NoSign{return Err("E_EVIDENCE: inverse material chart collapsed".into());}
            let weights=[a0,a1,a2];
            let mut numerator=[BigInt::from(0u8),BigInt::from(0u8)];
            for axis in 0..2{
                let [u,v,w]=original[side].map(|p|p[axis]);
                let coordinates=a.vector([u,v,w],source_exp)?;
                let sum=a.dot(&weights,&coordinates)?;
                let displacement=a.scaled(flow[side][axis],source_exp)?;
                let offset=a.mul(&denominator,&displacement)?;
                numerator[axis]=a.add(&sum,&offset)?;
            }
            addresses.push((numerator,denominator));
        }
        let [(na,da),(nz,dz)]=addresses.as_slice()else{return Err("E_INVARIANT: paired material charts".into());};
        for axis in 0..2{
            let lhs=a.mul(&na[axis],dz)?;let rhs=a.mul(&nz[axis],da)?;
            if a.compare(&lhs,&rhs)?!=Ordering::Equal{return Ok(false);}
        }
        Ok(true)
    })();
    b.release(EXACT_SCRATCH);result
}

/// An exact oriented partition of one retained triangle. The caller
/// separately proves that these are distinct nonintersecting facets of
/// the selected arrangement. This check proves containment in every
/// original half-plane and equality of the complete projected area.
pub(crate) fn exact_planar_partition(source:Triangle,parts:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if parts.is_empty()||source.iter().chain(parts.iter().flatten()).flatten().any(|v|!v.is_finite()){
        return Ok(false);
    }
    b.charge(u64::try_from(parts.len())?.checked_mul(96).ok_or("E_LIMIT: exact protected partition extent")?,c)?;
    let exponent=exponent(source.into_iter().chain(parts.iter().flatten().copied()).flatten());
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<bool>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let [x,y,z]=source;
        let old=[a.vector(x,exponent)?,a.vector(y,exponent)?,a.vector(z,exponent)?];
        let y=a.vector_sub(&old[1],&old[0])?;let z=a.vector_sub(&old[2],&old[0])?;
        let normal=a.cross(&y,&z)?;
        let Some(axis)=normal.iter().position(|v|v.sign()!=Sign::NoSign)else{return Ok(false);};
        let sign=normal[axis].sign();let mut area=BigInt::from(0u8);
        for tri in parts{
            let points=[a.vector(tri[0],exponent)?,a.vector(tri[1],exponent)?,a.vector(tri[2],exponent)?];
            for point in &points{
                let delta=a.vector_sub(point,&old[0])?;
                if a.dot(&normal,&delta)?.sign()!=Sign::NoSign{return Ok(false);}
                for i in 0..3{
                    let edge=a.vector_sub(&old[(i+1)%3],&old[i])?;
                    let v=a.vector_sub(point,&old[i])?;
                    let oriented=a.cross(&edge,&v)?;
                    if opposite(oriented[axis].sign(),sign){return Ok(false);}
                }
            }
            let y=a.vector_sub(&points[1],&points[0])?;let z=a.vector_sub(&points[2],&points[0])?;
            let cross=a.cross(&y,&z)?;
            if cross[axis].sign()!=sign{return Ok(false);}
            area=a.add(&area,&cross[axis])?;
            if (sign==Sign::Plus&&area>normal[axis])||(sign==Sign::Minus&&area<normal[axis]){return Ok(false);}
        }
        Ok(area==normal[axis])
    })();
    b.release(EXACT_SCRATCH);result
}

/// Compare the complete exact first-hit parameter interval to the measured
/// displacement limit, without sqrt/division or rounded uncertainty margins.
pub(crate) fn exact_measured_ray_enclosure(direction:Point,bounds:[f64;2],sigma:f64,limit:f64,
    b:&mut Budget,c:&AtomicBool)->Result<(bool,bool)>{
    if direction.iter().chain(bounds.iter()).chain([&sigma,&limit]).any(|v|!v.is_finite())
        ||bounds[0]>bounds[1]||sigma<=0.||limit<=0.{return Err("E_EVIDENCE: exact measured ray and tolerance bounds".into());}
    b.with_live_scope(|b|{
        b.reserve(EXACT_SCRATCH)?;
        let power=exponent(direction.into_iter().chain(bounds).chain([1.,sigma,limit]));
        let mut a=Arithmetic{budget:b,cancel:c};
        let d=a.vector(direction,power)?;
        let square=a.dot(&d,&d)?;
        let centre=a.scaled(1.,power)?;
        let s=a.scaled(sigma,power)?;
        let l=a.scaled(limit,power)?;
        let tolerance=a.mul(&s,&l)?;
        let threshold=a.mul(&tolerance,&tolerance)?;
        let mut order=|t:f64|->Result<Ordering>{
            let scalar=a.scaled(t,power)?;
            let delta=a.sub(&scalar,&centre)?;
            let squared=a.mul(&delta,&delta)?;
            let distance=a.mul(&square,&squared)?;
            a.compare(&distance,&threshold)
        };
        let within=order(bounds[0])?!=Ordering::Greater&&order(bounds[1])?!=Ordering::Greater;
        let outside=order(1.0_f64.clamp(bounds[0],bounds[1]))?==Ordering::Greater;
        Ok((within,outside))
    })
}

/// Exact sign of the dot product between two actual oriented face normals.
pub(crate) fn exact_normal_alignment(first:Triangle,second:Triangle,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    if first.into_iter().chain(second).flatten().any(|v|!v.is_finite()){
        return Err("E_TYPE: finite actual oriented face coordinates".into());
    }
    use crate::owned_mechanics::interval::Range;
    let directed=|t:Triangle|{
        let u=[0,1,2].map(|i|Range::exact(t[1][i]).sub(Range::exact(t[0][i])));
        let v=[0,1,2].map(|i|Range::exact(t[2][i]).sub(Range::exact(t[0][i])));
        [0,1,2].map(|i|{let a=(i+1)%3;let z=(i+2)%3;u[a].mul(v[z]).sub(u[z].mul(v[a]))})
    };
    b.charge(192,c)?;
    let left=directed(first);let right=directed(second);
    let dot=(0..3).fold(Range::exact(0.),|value,i|value.add(left[i].mul(right[i])));
    if dot.defined{
        if dot.low>0.{return Ok(Ordering::Greater);}
        if dot.high<0.{return Ok(Ordering::Less);}
    }
    b.with_live_scope(|b|{
        b.reserve(EXACT_SCRATCH)?;
        let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(first.into_iter().chain(second).flatten());
        let mut normal=|t:Triangle|->Result<[BigInt;3]>{
            let p=a.vector(t[0],e)?;let z=a.vector(t[1],e)?;let q=a.vector(t[2],e)?;
            let u=a.vector_sub(&z,&p)?;let v=a.vector_sub(&q,&p)?;
            a.cross(&u,&v)
        };
        let left=normal(first)?;let right=normal(second)?;
        Ok(sign_order(a.dot(&left,&right)?.sign()))
    })
}

/// Sign of the exact signed volume sum from actual oriented triangles.
pub(crate) fn shell_orientation(triangles:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    if triangles.is_empty()||triangles.iter().flatten().flatten().any(|v|!v.is_finite()){
        return Err("E_TYPE: actual exact shell orientation domain".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Ordering>{
        let power=exponent(triangles.iter().flatten().flatten().copied());
        let mut a=Arithmetic{budget:b,cancel:c};let mut sum=BigInt::from(0u8);
        for triangle in triangles{
            let p=a.vector(triangle[0],power)?;let z=a.vector(triangle[1],power)?;let q=a.vector(triangle[2],power)?;
            let cross=a.cross(&z,&q)?;let volume=a.dot(&p,&cross)?;
            sum=a.add(&sum,&volume)?;
        }
        Ok(sign_order(sum.sign()))
    })();
    b.release(EXACT_SCRATCH);result
}
/// The oriented base plane and each affine time coefficient are finite dyadic
/// data. All points stay coplanar modulo one common normal translation.
pub(crate) fn affine_common_plane(base:[Point;6],slope:[Point;6],b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    if base.iter().chain(&slope).flatten().any(|v|!v.is_finite()){return Ok(None);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Option<usize>>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let exponent=exponent(base.into_iter().chain(slope).flatten());
        let origin=a.vector(base[0],exponent)?;
        let second=a.vector(base[1],exponent)?;let third=a.vector(base[2],exponent)?;
        let ab=a.vector_sub(&second,&origin)?;let ac=a.vector_sub(&third,&origin)?;
        let normal=a.cross(&ab,&ac)?;
        let Some(axis)=normal.iter().position(|v|v.sign()!=Sign::NoSign)else{return Ok(None);};
        let reference=a.vector(slope[0],exponent)?;
        for (p,s) in base.into_iter().zip(slope){
            let point=a.vector(p,exponent)?;let direction=a.vector(s,exponent)?;
            let offset=a.vector_sub(&point,&origin)?;let slope_delta=a.vector_sub(&direction,&reference)?;
            if a.dot(&normal,&offset)?.sign()!=Sign::NoSign||a.dot(&normal,&slope_delta)?.sign()!=Sign::NoSign{
                return Ok(None);
            }
        }
        Ok(Some(axis))
    })();
    b.release(EXACT_SCRATCH);result
}

/// Prove all four actual endpoints remain on one common line under
/// one independent basis field. The line may translate, while all
/// relative offsets stay along the exact baseline direction.
pub(crate) fn common_line_axis(base:[Point;4],slope:[Point;4],b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    if base.iter().chain(&slope).flatten().any(|v|!v.is_finite()){return Ok(None);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Option<usize>>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let exponent=exponent(base.into_iter().chain(slope).flatten());
        let origin=a.vector(base[0],exponent)?;let end=a.vector(base[1],exponent)?;
        let direction=a.vector_sub(&end,&origin)?;
        let Some(axis)=direction.iter().position(|v|v.sign()!=Sign::NoSign)else{return Ok(None);};
        let displacement=a.vector(slope[0],exponent)?;
        for (point,slope) in base.into_iter().zip(slope){
            let next=a.vector(point,exponent)?;let offset=a.vector_sub(&next,&origin)?;
            let rate=a.vector(slope,exponent)?;let relative=a.vector_sub(&rate,&displacement)?;
            if a.cross(&direction,&offset)?.iter().any(|v|v.sign()!=Sign::NoSign)||
                a.cross(&direction,&relative)?.iter().any(|v|v.sign()!=Sign::NoSign){
                return Ok(None);
            }
        }
        Ok(Some(axis))
    })();
    b.release(EXACT_SCRATCH);result
}

/// Every per-vertex coefficient stays tangent to the independently fixed
/// base normal, apart from one common normal translation across both sheets.
pub(crate) fn common_plane_shift(base:[Point;6],slope:[Point;6],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if base.iter().chain(&slope).flatten().any(|v|!v.is_finite()){return Ok(false);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<bool>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let exponent=exponent(base.into_iter().chain(slope).flatten());
        let origin=a.vector(base[0],exponent)?;
        let second=a.vector(base[1],exponent)?;let third=a.vector(base[2],exponent)?;
        let ab=a.vector_sub(&second,&origin)?;let ac=a.vector_sub(&third,&origin)?;
        let normal=a.cross(&ab,&ac)?;
        if normal.iter().all(|v|v.sign()==Sign::NoSign){return Ok(false);}
        let reference=a.vector(slope[0],exponent)?;
        for vector in slope{
            let v=a.vector(vector,exponent)?;
            let difference=a.vector_sub(&v,&reference)?;
            if a.dot(&normal,&difference)?.sign()!=Sign::NoSign{return Ok(false);}
        }
        Ok(true)
    })();
    b.release(EXACT_SCRATCH);result
}

/// Outward interval for a dot product of actual binary64 coefficients
/// and endpoint state with an exact binary64 offset. Cancellation is
/// performed before rounding, which preserves exact affine contact.
pub(crate) fn exact_affine_enclosure(coefficients:&[f64],state:&[f64],offset:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    if coefficients.len()!=state.len()||!offset.is_finite()||coefficients.iter().chain(state).any(|v|!v.is_finite()){
        return Err("E_TYPE: finite corresponding affine state coordinates".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<_>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let ce=exponent(coefficients.iter().copied().chain([1.]));
        let xe=exponent(state.iter().copied().chain([offset]));
        let one=a.scaled(1.,ce)?;let constant=a.scaled(offset,xe)?;
        let mut sum=a.mul(&one,&constant)?;
        for (&coefficient,&value) in coefficients.iter().zip(state){
            a.work(1)?;
            if coefficient==0.||value==0.{continue;}
            let x=a.scaled(value,xe)?;let k=a.scaled(coefficient,ce)?;
            let product=a.mul(&k,&x)?;sum=a.add(&sum,&product)?;
        }
        let power=ce.checked_add(xe).ok_or("E_LIMIT: exact affine combined exponent")?;
        let one=BigInt::from(1u8);
        let (numerator,denominator)=if power>=0{(a.shift(&sum,power as usize)?,one)}
            else{(sum,a.shift(&one,power.unsigned_abs()as usize)?)};
        Ok(a.display(&numerator,&denominator)?.bounds())
    })();
    b.release(EXACT_SCRATCH);result
}

/// Exact even/odd planar domain membership at the midpoint of the
/// proposed chord, without requiring that midpoint be representable as
/// binary64. A boundary hit stays separate from interior/exterior.
pub(crate) fn planar_midpoint_domain(points:&[[f64;2]],boundary:&[[usize;2]],chord:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Option<bool>>{
    if chord.into_iter().any(|i|i>=points.len())||points.iter().flatten().any(|v|!v.is_finite()){
        return Err("E_TYPE: finite planar domain and exact chord incidence".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<_>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(points.iter().flatten().copied());
        let [first,last]=chord.map(|i|points[i]);
        let px0=a.scaled(first[0],e)?;let px1=a.scaled(last[0],e)?;
        let py0=a.scaled(first[1],e)?;let py1=a.scaled(last[1],e)?;
        let px=a.add(&px0,&px1)?;let py=a.add(&py0,&py1)?;
        let mut inside=false;
        for &[start,end] in boundary{
            a.work(1)?;
            let one=points.get(start).ok_or("E_BINDING: exact planar boundary start")?;
            let two=points.get(end).ok_or("E_BINDING: exact planar boundary end")?;
            let x0=a.scaled(one[0],e)?;let y0=a.scaled(one[1],e)?;
            let x1=a.scaled(two[0],e)?;let y1=a.scaled(two[1],e)?;
            let x0=a.shift(&x0,1)?;let y0=a.shift(&y0,1)?;
            let x1=a.shift(&x1,1)?;let y1=a.shift(&y1,1)?;
            let dx=a.sub(&x1,&x0)?;let dy=a.sub(&y1,&y0)?;
            let qx=a.sub(&px,&x0)?;let qy=a.sub(&py,&y0)?;
            let p=a.mul(&dx,&qy)?;let q=a.mul(&dy,&qx)?;let side=a.sub(&p,&q)?;
            let x_min=if x0<=x1{&x0}else{&x1};let x_max=if x0<=x1{&x1}else{&x0};
            let y_min=if y0<=y1{&y0}else{&y1};let y_max=if y0<=y1{&y1}else{&y0};
            if side.sign()==Sign::NoSign && &px>=x_min && &px<=x_max && &py>=y_min && &py<=y_max{return Ok(None);}
            if (y0>py)!=(y1>py)&&side.sign()==dy.sign(){inside=!inside;}
        }
        Ok(Some(inside))
    })();
    b.release(EXACT_SCRATCH);result
}

fn plane_fields(normal:Point,offset:f64,points:&[Point],band:f64,a:&mut Arithmetic<'_>)->Result<([BigInt;3],BigInt,i32)>{
    if normal.iter().all(|v|*v==0.)||normal.iter().chain([&offset,&band]).chain(points.iter().flatten()).any(|v|!v.is_finite())||band<0.{
        return Err("E_TYPE: finite nonzero metric plane and nonnegative distance band".into());
    }
    let ne=exponent(normal.into_iter().chain([1.]));
    let pe=exponent(points.iter().flatten().copied().chain([offset,band]));
    let n=a.vector(normal,ne)?;let one=a.scaled(1.,ne)?;let offset=a.scaled(offset,pe)?;
    Ok((n,a.mul(&one,&offset)?,pe))
}

/// Classify actual finite metric points against an exact authored oblique
/// plane, including a Euclidean distance ambiguity band without a sqrt.
pub(crate) fn metric_plane_side(normal:Point,offset:f64,p:Point,band:f64,b:&mut Budget,c:&AtomicBool)->Result<(Ordering,bool)>{
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<_>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let (n,o,e)=plane_fields(normal,offset,&[p],band,&mut a)?;
        let p=a.vector(p,e)?;let d=a.dot(&n,&p)?;let d=a.sub(&d,&o)?;
        if band==0. {return Ok((sign_order(d.sign()),d.sign()==Sign::NoSign));}
        let band=a.scaled(band,e)?;let band2=a.mul(&band,&band)?;let norm2=a.dot(&n,&n)?;
        let lhs=a.mul(&d,&d)?;let rhs=a.mul(&band2,&norm2)?;
        Ok((sign_order(d.sign()),a.compare(&lhs,&rhs)?!=Ordering::Greater))
    })();
    b.release(EXACT_SCRATCH);result
}

/// Solve the source edge-plane crossing in exact arithmetic. Only a
/// binary64-exact fraction is returned; the caller checks each actual
/// retained attribute and both conventional edge and plane incidence.
pub(crate) fn exact_metric_plane_crossing(normal:Point,offset:f64,edge:[Point;2],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<_>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let (n,o,e)=plane_fields(normal,offset,&edge,0.,&mut a)?;
        let p=a.vector(edge[0],e)?;let z=a.vector(edge[1],e)?;
        let pd=a.dot(&n,&p)?;let zd=a.dot(&n,&z)?;
        let pd=a.sub(&pd,&o)?;let zd=a.sub(&zd,&o)?;
        if !opposite(pd.sign(),zd.sign()){return Ok(None);}
        let (numerator,denominator)=if pd.sign()==Sign::Plus{(pd.clone(),a.sub(&pd,&zd)?)}else{(-&pd,a.sub(&zd,&pd)?)};
        let result=a.display(&numerator,&denominator)?;
        Ok((result.lower==result.upper&&result.value>0.&&result.value<1.).then_some(result.value))
    })();
    b.release(EXACT_SCRATCH);result
}

/// Exact coplanar nonnegative barycentric coordinates, projected only
/// after proving the actual finite input has a nonzero signed area.
pub(crate) fn exact_triangle_weights(point:Point,triangle:Triangle,b:&mut Budget,c:&AtomicBool)->Result<Option<[[f64;2];3]>>{
    if point.iter().chain(triangle.iter().flatten()).any(|x|!x.is_finite()){
        return Err("E_TYPE: finite actual material interpolation domain".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Option<[[f64;2];3]>>{
        let mut a=Arithmetic{budget:b,cancel:c};
        if orient3([triangle[0],triangle[1],triangle[2],point],&mut a)?.sign()!=Sign::NoSign{return Ok(None);}
        let power=exponent(triangle.into_iter().flatten().chain(point));
        let p=a.vector(point,power)?;let x=a.vector(triangle[0],power)?;
        let y=a.vector(triangle[1],power)?;let z=a.vector(triangle[2],power)?;
        let e=a.vector_sub(&y,&x)?;let f=a.vector_sub(&z,&x)?;let n=a.cross(&e,&f)?;
        let Some(axis)=(0..3).filter(|i|n[*i].sign()!=Sign::NoSign).max_by_key(|i|n[*i].bits())else{return Ok(None);};
        let deltas=[a.vector_sub(&x,&p)?,a.vector_sub(&y,&p)?,a.vector_sub(&z,&p)?];
        let sign=n[axis].sign();let positive=sign==Sign::Plus;
        let divisor=if positive{n[axis].clone()}else{-n[axis].clone()};
        let mut weights=[[0.;2];3];
        for i in 0..3{
            let area=a.cross(&deltas[(i+1)%3],&deltas[(i+2)%3])?;
            let value=&area[axis];
            if value.sign()!=Sign::NoSign&&value.sign()!=sign{return Ok(None);}
            let numerator=if positive{value.clone()}else{-value.clone()};
            weights[i]=a.display(&numerator,&divisor)?.bounds();
        }
        Ok(Some(weights))
    })();
    b.release(EXACT_SCRATCH);result
}

/// Exact affine incidence for the admitted nonnegative binary64 barycentric
/// law. A near-one weight sum, or a rounded point sum, is not exact incidence.
pub(crate) fn exact_barycentric_point(actual:Point,targets:Triangle,weights:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if actual.iter().chain(targets.iter().flatten()).any(|x|!x.is_finite())
        ||weights.iter().any(|w|!w.is_finite()||*w<0.){return Ok(false);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<bool>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let weight_exp=exponent(weights.into_iter().chain([1.]));
        let weights=a.vector(weights,weight_exp)?;
        let one=a.scaled(1.,weight_exp)?;
        let first=a.add(&weights[0],&weights[1])?;
        if a.add(&first,&weights[2])?!=one{return Ok(false);}
        let coord_exp=exponent(actual.into_iter().chain(targets.into_iter().flatten()));
        let actual=a.vector(actual,coord_exp)?;
        let [x,y,z]=targets;
        let x=a.vector(x,coord_exp)?;let y=a.vector(y,coord_exp)?;let z=a.vector(z,coord_exp)?;
        for axis in 0..3{
            let target=a.dot(&weights,&[x[axis].clone(),y[axis].clone(),z[axis].clone()])?;
            if a.mul(&one,&actual[axis])?!=target{return Ok(false);}
        }
        Ok(true)
    })();
    b.release(EXACT_SCRATCH);result
}

/// Compare two strictly outward-facing parallel triangle planes under a
/// spherical thickness envelope. Strict inclusion of an orthogonally
/// projected centroid establishes positive projected area and that the
/// perpendicular plane gap is attained by these finite triangles.
pub(crate) struct ParallelEnvelope{
    pub thickness:Ordering,
    pub projected_open_area:bool,
    pub metric_threshold:Option<Ordering>,
    plane_threshold:Option<Ordering>,
}
impl ParallelEnvelope{
    /// Separation of the planes suffices for a finite distance lower
    /// bound. A near result needs independently attained projected
    /// overlap at the actual evaluated pose or over the actual cell.
    pub(crate) fn set_projected_overlap(&mut self,open:bool){
        self.projected_open_area=open;
        self.metric_threshold=self.plane_threshold.filter(|relation|open||*relation==Ordering::Greater);
    }
}
pub(crate) fn parallel_envelope(first:Triangle,second:Triangle,radii:[f64;2],threshold:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<ParallelEnvelope>>{
    if first.iter().chain(&second).flatten().any(|v|!v.is_finite())||
        radii.into_iter().chain(threshold).any(|v|!v.is_finite()||v<0.){return Ok(None);}
    if radii==[0.;2]{return Ok(None);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Option<ParallelEnvelope>>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(first.into_iter().chain(second).flatten().chain(radii).chain(threshold));
        let p=[a.vector(first[0],e)?,a.vector(first[1],e)?,a.vector(first[2],e)?];
        let q=[a.vector(second[0],e)?,a.vector(second[1],e)?,a.vector(second[2],e)?];
        let p1=a.vector_sub(&p[1],&p[0])?;let p2=a.vector_sub(&p[2],&p[0])?;let n=a.cross(&p1,&p2)?;
        let q1=a.vector_sub(&q[1],&q[0])?;let q2=a.vector_sub(&q[2],&q[0])?;let m=a.cross(&q1,&q2)?;
        if a.dot(&n,&m)?.sign()!=Sign::Minus||a.cross(&n,&m)?.iter().any(|x|x.sign()!=Sign::NoSign){
            return Ok(None);
        }
        let displacement=a.vector_sub(&q[0],&p[0])?;
        let gap=a.dot(&n,&displacement)?;
        if gap.sign()!=Sign::Plus{return Ok(None);}
        let normal_squared=a.dot(&n,&n)?;
        let gap_squared=a.mul(&gap,&gap)?;
        let compare_threshold=|sum:BigInt,a:&mut Arithmetic<'_>|->Result<Ordering>{
            let square=a.mul(&sum,&sum)?;let expected=a.mul(&normal_squared,&square)?;
            a.compare(&gap_squared,&expected)
        };
        let r0=a.scaled(radii[0],e)?;let r1=a.scaled(radii[1],e)?;
        let radius=a.add(&r0,&r1)?;
        let thickness=compare_threshold(radius,&mut a)?;
        let in_projection=|source:&[[BigInt;3];3],target:&[[BigInt;3];3],normal:&[BigInt;3],a:&mut Arithmetic<'_>|->Result<bool>{
            for edge in 0..3{
                let direction=a.vector_sub(&target[(edge+1)%3],&target[edge])?;
                let x=a.vector_sub(&source[0],&target[edge])?;let y=a.vector_sub(&source[1],&target[edge])?;
                let z=a.vector_sub(&source[2],&target[edge])?;
                let mut relative=[BigInt::from(0u8),BigInt::from(0u8),BigInt::from(0u8)];
                for k in 0..3{let partial=a.add(&x[k],&y[k])?;relative[k]=a.add(&partial,&z[k])?;}
                // Adding or subtracting the normal component cannot change
                // the signed in-plane edge function. A positive factor of
                // three avoids rounding the actual centroid.
                let side=a.cross(&direction,&relative)?;
                if a.dot(normal,&side)?.sign()!=Sign::Plus{return Ok(false);}
            }
            Ok(true)
        };
        let projected_open_area=in_projection(&p,&q,&m,&mut a)?||in_projection(&q,&p,&n,&mut a)?;
        let plane_threshold=if let Some(value)=threshold{Some(compare_threshold(a.scaled(value,e)?,&mut a)?)}else{None};
        let mut result=ParallelEnvelope{thickness,projected_open_area,metric_threshold:None,plane_threshold};
        result.set_projected_overlap(projected_open_area);
        Ok(Some(result))
    })();
    b.release(EXACT_SCRATCH);result
}

/// A conservative Euclidean-distance bound uses the enclosing L1 norm. The
/// exact finite coordinate difference is enclosed before each positive sum.
pub fn distance_upper_add(mut total:f64,a:Point,z:Point)->Result<f64>{
    if !total.is_finite()||total<0.||a.iter().chain(&z).any(|v|!v.is_finite()){return Err("E_TYPE: finite nonnegative geometric error bound".into());}
    for axis in 0..3{if a[axis]==z[axis]{continue;}let difference=next_up((a[axis]-z[axis]).abs());total=next_up(total+difference);}
    if !total.is_finite(){return Err("E_NUMERIC: finite geometric bound exhausted".into());}Ok(total)
}
pub fn midpoint_with_error(first:Point,second:Point,b:&mut Budget,c:&AtomicBool)->Result<(Point,f64)>{
    if first.iter().chain(&second).any(|v|!v.is_finite()){return Err("E_TYPE: finite actual split edge".into());}
    b.reserve(EXACT_SCRATCH)?;let result=(||->Result<(Point,f64)>{let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(first.into_iter().chain(second));let mut position=[0.;3];let mut error=0.;
        for axis in 0..3{let x=a.scaled(first[axis],e)?;let z=a.scaled(second[axis],e)?;let sum=a.add(&x,&z)?;
            let two=BigInt::from(2u8);let(n,d)=if e<0{(sum,a.shift(&two,e.unsigned_abs()as usize)?)}else{(a.shift(&sum,e as usize)?,two)};
            let display=a.display(&n,&d)?;position[axis]=display.value;
            if display.lower!=display.upper{let extent=next_up((display.value-display.lower).abs().max((display.upper-display.value).abs()));error=next_up(error+extent);}
        }if !error.is_finite(){return Err("E_NUMERIC: midpoint error bound".into());}Ok((position,error))
    })();b.release(EXACT_SCRATCH);result
}
/// Verify an existing (not proposed/rounded) interior segment vertex
/// and optional corresponding affine field point. The actual binary64
/// coordinates determine an arbitrary exact rational parameter; no
/// conversion to a bounded numerator/denominator or guessed tolerance.
pub(crate) fn exact_edge_interpolant(first:Point,second:Point,middle:Point,
    attribute:Option<[Point;3]>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if first.iter().chain(&second).chain(&middle).any(|v|!v.is_finite())||
        attribute.is_some_and(|r|r.iter().flatten().any(|v|!v.is_finite())){return Ok(false);}
    let Some(axis)=(0..3).find(|&k|first[k]!=second[k])else{return Ok(false)};
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<bool>{
        let mut ar=Arithmetic{budget:b,cancel:c};
        let e=exponent(first.into_iter().chain(second).chain(middle));
        let [a,z,m]=[ar.vector(first,e)?,ar.vector(second,e)?,ar.vector(middle,e)?];
        let delta=ar.vector_sub(&z,&a)?;let displacement=ar.vector_sub(&m,&a)?;
        let mut den=delta[axis].clone();let mut num=displacement[axis].clone();
        if den.sign()==Sign::Minus{den=-den;num=-num;}
        if num.sign()!=Sign::Plus||ar.compare(&num,&den)?!=Ordering::Less{return Ok(false);}
        let agrees=|delta:[BigInt;3],displacement:[BigInt;3],ar:&mut Arithmetic<'_>|->Result<bool>{
            for k in 0..3{let lhs=ar.mul(&displacement[k],&den)?;let rhs=ar.mul(&delta[k],&num)?;
                if ar.compare(&lhs,&rhs)?!=Ordering::Equal{return Ok(false);}}
            Ok(true)
        };
        if !agrees(delta,displacement,&mut ar)?{return Ok(false);}
        if let Some([a,z,m])=attribute{
            let e=exponent(a.into_iter().chain(z).chain(m));
            let [a,z,m]=[ar.vector(a,e)?,ar.vector(z,e)?,ar.vector(m,e)?];
            let delta=ar.vector_sub(&z,&a)?;let displacement=ar.vector_sub(&m,&a)?;
            if !agrees(delta,displacement,&mut ar)?{return Ok(false);}
        }Ok(true)
    })();
    b.release(EXACT_SCRATCH);result
}
/// Exact authored interior edge fraction; both geometry and independent
/// conventional reopening consume the same canonical oriented wire value.
#[derive(Clone,Copy)]
pub(crate) struct EdgeFraction{numerator:u64,denominator:u64}
impl EdgeFraction{
    pub(crate) fn read(value:&Value)->Result<Self>{
        if value.is_null(){return Ok(Self{numerator:1,denominator:2});}
        if value.as_object().is_none_or(|v|v.len()!=2){return Err("E_SCOPE: typed exact interior edge fraction".into());}
        let numerator=value["numerator"].as_u64().ok_or("E_TYPE: exact interior edge numerator")?;
        let denominator=value["denominator"].as_u64().ok_or("E_TYPE: exact interior edge denominator")?;
        if numerator==0||numerator>=denominator{return Err("E_RANGE: original edge fraction must be strictly interior".into());}
        let (mut x,mut z)=(numerator,denominator);
        while z!=0{(x,z)=(z,x%z);}
        if x!=1{return Err("E_BINDING: exact edge fraction must already be reduced".into());}
        Ok(Self{numerator,denominator})
    }
    pub(crate) fn reverse(self)->Self{Self{numerator:self.denominator-self.numerator,denominator:self.denominator}}
    pub(crate) fn value(self)->Value{json!({"numerator":self.numerator,"denominator":self.denominator})}
    pub(crate) fn is_half(self)->bool{self.denominator==2&&self.numerator==1}
    pub(crate) fn point(self,first:Point,second:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<Point>>{
        if first.iter().chain(&second).any(|v|!v.is_finite()){return Err("E_TYPE: finite actual fractional split edge".into());}
        if self.is_half(){
            let (mid,error)=midpoint_with_error(first,second,b,c)?;
            return Ok((error==0.).then_some(mid));
        }
        b.reserve(EXACT_SCRATCH)?;
        let result=(||->Result<Option<Point>>{
            let mut a=Arithmetic{budget:b,cancel:c};
            let e=exponent(first.into_iter().chain(second));
            let left=BigInt::from(self.denominator-self.numerator);let right=BigInt::from(self.numerator);
            let mut result=[0.;3];
            for k in 0..3{
                let x=a.scaled(first[k],e)?;let z=a.scaled(second[k],e)?;
                let x=a.mul(&x,&left)?;let z=a.mul(&z,&right)?;
                let weighted=a.add(&x,&z)?;let divisor=BigInt::from(self.denominator);
                let (n,d)=if e<0{(weighted,a.shift(&divisor,e.unsigned_abs()as usize)?)}else{(a.shift(&weighted,e as usize)?,divisor)};
                let bounds=a.display(&n,&d)?;
                if bounds.lower!=bounds.upper{return Ok(None);}
                result[k]=bounds.value;
            }
            Ok(Some(result))
        })();
        b.release(EXACT_SCRATCH);result
    }
    pub(crate) fn child_barycentric(self,weights:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<(bool,Point)>>{
        if weights.iter().any(|v|!v.is_finite()||*v<0.||*v>1.){return Ok(None);}
        b.reserve(EXACT_SCRATCH)?;
        let result=(||->Result<Option<(bool,Point)>>{
            let mut a=Arithmetic{budget:b,cancel:c};let e=exponent(weights.into_iter().chain([1.]));
            let values=a.vector(weights,e)?;let one=a.scaled(1.,e)?;let edge=a.add(&values[0],&values[1])?;
            if a.add(&edge,&values[2])?!=one{return Ok(None);}
            let denominator=BigInt::from(self.denominator);let numerator=BigInt::from(self.numerator);
            let before=BigInt::from(self.denominator-self.numerator);
            let z=a.mul(&values[1],&denominator)?;
            let t=a.mul(&edge,&numerator)?;
            let lower=a.compare(&z,&t)?!=Ordering::Greater;
            let (child_a,child_z,divisor)=if lower{
                let left=a.mul(&values[0],&numerator)?;
                let right=a.mul(&values[1],&before)?;
                (a.sub(&left,&right)?,z,numerator)
            }else{
                let left=a.mul(&values[1],&before)?;
                let right=a.mul(&values[0],&numerator)?;
                (a.mul(&values[0],&denominator)?,a.sub(&left,&right)?,before)
            };
            let divisor=a.shift(&divisor,e.unsigned_abs()as usize)?;
            let left=a.display(&child_a,&divisor)?;let right=a.display(&child_z,&divisor)?;
            if left.lower!=left.upper||right.lower!=right.upper{return Ok(None);}
            let local=[left.value,right.value,weights[2]];
            // Independently reopen the proposed exact coordinates in the
            // original simplex before moving its semantic attachment.
            let e=exponent(weights.into_iter().chain(local).chain([1.]));
            let [x,y,w]=a.vector(local,e)?;let original=a.vector(weights,e)?;
            let one=a.scaled(1.,e)?;let sum=a.add(&x,&y)?;
            if a.add(&sum,&w)?!=one||w!=original[2]{return Ok(None);}
            let d=BigInt::from(self.denominator);let n=BigInt::from(self.numerator);
            let l=BigInt::from(self.denominator-self.numerator);
            let (aw,zw)=if lower{
                let initial=a.mul(&x,&d)?;let arm=a.mul(&y,&l)?;
                (a.add(&initial,&arm)?,a.mul(&y,&n)?)
            }else{
                let terminal=a.mul(&y,&d)?;let arm=a.mul(&x,&n)?;
                (a.mul(&x,&l)?,a.add(&terminal,&arm)?)
            };
            if aw!=a.mul(&original[0],&d)?||zw!=a.mul(&original[1],&d)?{return Ok(None);}
            Ok(Some((lower,local)))
        })();
        b.release(EXACT_SCRATCH);result
    }
}
fn project(points:Triangle,a:&mut Arithmetic<'_>)->Result<usize>{
    let e=exponent(points.into_iter().flatten());let p0=a.vector(points[0],e)?;let p1=a.vector(points[1],e)?;let p2=a.vector(points[2],e)?;
    let u=a.vector_sub(&p1,&p0)?;let v=a.vector_sub(&p2,&p0)?;
    a.cross(&u,&v)?.iter().position(|v|v.sign()!=Sign::NoSign).ok_or_else(||"E_GEOMETRY: exact degenerate surface".into())
}
fn planar(p:Point,axis:usize)->[f64;2]{[p[(axis+1)%3],p[(axis+2)%3]]}
fn on_segment(p:[f64;2],x:[f64;2],y:[f64;2])->bool{(0..2).all(|k|p[k]>=x[k].min(y[k])&&p[k]<=x[k].max(y[k]))}
fn inside(point:[f64;2],triangle:[[f64;2];3],a:&mut Arithmetic<'_>)->Result<bool>{
    let mut positive=false;let mut negative=false;
    for i in 0..3{match orient2([triangle[i],triangle[(i+1)%3],point],a)?.sign(){Sign::Plus=>positive=true,Sign::Minus=>negative=true,Sign::NoSign=>{}}}
    Ok(!(positive&&negative))
}
fn segment_overlap(x:[[f64;2];2],xi:[usize;2],y:[[f64;2];2],yi:[usize;2],a:&mut Arithmetic<'_>)->Result<bool>{
    let first=[orient2([x[0],x[1],y[0]],a)?.sign(),orient2([x[0],x[1],y[1]],a)?.sign()];
    let second=[orient2([y[0],y[1],x[0]],a)?.sign(),orient2([y[0],y[1],x[1]],a)?.sign()];
    if opposite(first[0],first[1])&&opposite(second[0],second[1]){return Ok(true);}
    // A shared vertex is the sole allowed endpoint contact. Collinear overlap
    // beyond that vertex has an unshared endpoint on the other segment. The
    // identical, explicitly shared edge is admitted by the same rule.
    for i in 0..2{
        if first[i]==Sign::NoSign&&on_segment(y[i],x[0],x[1])&&!xi.contains(&yi[i]){return Ok(true);}
        if second[i]==Sign::NoSign&&on_segment(x[i],y[0],y[1])&&!yi.contains(&xi[i]){return Ok(true);}
    }Ok(false)
}
fn planar_segment(segment:[Point;2],ids:[usize;2],triangle:Triangle,vertices:[usize;3],a:&mut Arithmetic<'_>)->Result<bool>{
    let axis=project(triangle,a)?;let line=segment.map(|p|planar(p,axis));let tri=triangle.map(|p|planar(p,axis));
    for i in 0..2{if !vertices.contains(&ids[i])&&inside(line[i],tri,a)?{return Ok(true);}}
    for i in 0..3{if segment_overlap(line,ids,[tri[i],tri[(i+1)%3]],[vertices[i],vertices[(i+1)%3]],a)?{return Ok(true);}}Ok(false)
}
fn segment_triangle(segment:[Point;2],ids:[usize;2],triangle:Triangle,vertices:[usize;3],a:&mut Arithmetic<'_>)->Result<bool>{
    let e=exponent(triangle.into_iter().flatten().chain(segment.into_iter().flatten()));
    let p0=a.vector(triangle[0],e)?;let p1=a.vector(triangle[1],e)?;let p2=a.vector(triangle[2],e)?;
    let origin=a.vector(segment[0],e)?;let end=a.vector(segment[1],e)?;let direction=a.vector_sub(&end,&origin)?;
    let e1=a.vector_sub(&p1,&p0)?;let e2=a.vector_sub(&p2,&p0)?;let cross=a.cross(&direction,&e2)?;let mut d=a.dot(&e1,&cross)?;
    if d.sign()==Sign::NoSign{
        if orient3([triangle[0],triangle[1],triangle[2],segment[0]],a)?.sign()==Sign::NoSign{return planar_segment(segment,ids,triangle,vertices,a);}return Ok(false);
    }
    let s=a.vector_sub(&origin,&p0)?;let mut u=a.dot(&s,&cross)?;let q=a.cross(&s,&e1)?;let mut v=a.dot(&direction,&q)?;let mut n=a.dot(&e2,&q)?;
    if d.sign()==Sign::Minus{d=-d;u=-u;v=-v;n=-n;}
    let sum=a.add(&u,&v)?;
    if u.sign()==Sign::Minus||v.sign()==Sign::Minus||n.sign()==Sign::Minus||a.compare(&sum,&d)?==Ordering::Greater||a.compare(&n,&d)?==Ordering::Greater{return Ok(false);}
    if n.sign()==Sign::NoSign&&vertices.contains(&ids[0]){return Ok(false);}
    if a.compare(&n,&d)?==Ordering::Equal&&vertices.contains(&ids[1]){return Ok(false);}Ok(true)
}
/// An original free-space interval has no shared geometry incidence,
/// including at endpoints or along a completely coplanar portion.
pub(super) fn disjoint_segment_hits_triangle(segment:[Point;2],triangle:Triangle,a:&mut Arithmetic<'_>)->Result<bool>{
    segment_triangle(segment,[0,1],triangle,[2,3,4],a)
}
fn intersects(first:Triangle,fi:[usize;3],second:Triangle,si:[usize;3],a:&mut Arithmetic<'_>)->Result<bool>{
    for i in 0..3{for j in 0..3{if fi[i]==si[j]&&first[i]!=second[j]{return Err("E_IDENTITY: one surface vertex has different coordinates".into());}}}
    let mut signs=[Sign::NoSign;3];for i in 0..3{signs[i]=orient3([first[0],first[1],first[2],second[i]],a)?.sign();}
    if signs.iter().all(|v|*v==Sign::Plus)||signs.iter().all(|v|*v==Sign::Minus){return Ok(false);}
    if signs.iter().all(|v|*v==Sign::NoSign){
        let axis=project(first,a)?;let p=first.map(|p|planar(p,axis));let q=second.map(|p|planar(p,axis));
        for i in 0..3{if !si.contains(&fi[i])&&inside(p[i],q,a)?||!fi.contains(&si[i])&&inside(q[i],p,a)?{return Ok(true);}}
        for i in 0..3{for j in 0..3{if segment_overlap([p[i],p[(i+1)%3]],[fi[i],fi[(i+1)%3]],
            [q[j],q[(j+1)%3]],[si[j],si[(j+1)%3]],a)?{return Ok(true);}}}
        // Duplicated incidence is invalid even when its three IDs coincide.
        return Ok(fi.iter().all(|i|si.contains(i)));
    }
    for i in 0..3{
        if segment_triangle([first[i],first[(i+1)%3]],[fi[i],fi[(i+1)%3]],second,si,a)?
            ||segment_triangle([second[i],second[(i+1)%3]],[si[i],si[(i+1)%3]],first,fi,a)?{return Ok(true);}
    }Ok(false)
}

// A transverse crossing requires each open triangle to straddle the
// other's supporting plane, plus actual finite intersection. Coplanar
// contact, tangential vertex/edge contact and ordinary face seating are
// not rejected. This is a discrete geometric observation, not a complete
// closed-solid penetration or swept collision law.
fn transverse(first:Triangle,_fi:[usize;3],second:Triangle,_si:[usize;3],a:&mut Arithmetic<'_>)->Result<bool>{
    for (p,q) in [(first,second),(second,first)]{
        let (mut pos,mut neg)=(false,false);
        for v in q{match orient3([p[0],p[1],p[2],v],a)?.sign(){Sign::Plus=>pos=true,Sign::Minus=>neg=true,Sign::NoSign=>{}}}
        if !pos||!neg{return Ok(false);}
    }
    // Require an actual edge sample strictly inside the other triangle,
    // not merely intersecting at two edge endpoints. Equal intersection
    // intervals without an interior edge sample are left unclassified.
    for (p,q) in [(first,second),(second,first)]{for i in 0..3{
        let segment=[p[i],p[(i+1)%3]];
        let e=exponent(q.into_iter().flatten().chain(segment.into_iter().flatten()));
        let p0=a.vector(q[0],e)?;let p1=a.vector(q[1],e)?;let p2=a.vector(q[2],e)?;
        let origin=a.vector(segment[0],e)?;let end=a.vector(segment[1],e)?;let direction=a.vector_sub(&end,&origin)?;
        let e1=a.vector_sub(&p1,&p0)?;let e2=a.vector_sub(&p2,&p0)?;
        let cross=a.cross(&direction,&e2)?;let mut d=a.dot(&e1,&cross)?;
        if d.sign()==Sign::NoSign{continue;}
        let s=a.vector_sub(&origin,&p0)?;let mut u=a.dot(&s,&cross)?;let x=a.cross(&s,&e1)?;
        let mut v=a.dot(&direction,&x)?;let mut n=a.dot(&e2,&x)?;
        if d.sign()==Sign::Minus{d=-d;u=-u;v=-v;n=-n;}
        let sum=a.add(&u,&v)?;
        if u.sign()==Sign::Plus&&v.sign()==Sign::Plus&&n.sign()!=Sign::Minus&&
            a.compare(&sum,&d)?==Ordering::Less&&a.compare(&n,&d)?!=Ordering::Greater{return Ok(true);}
    }}Ok(false)
}

/// Exact transverse incidence only, using the same dyadic predicate as
/// complete source-scene BVH comparison. Useful for geometric event
/// nomination without representing coplanar contact as penetration.
pub(crate) fn singleton_transverse_contact(first:Triangle,second:Triangle,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if first.iter().chain(&second).flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite actual transverse pair coordinates".into());}
    b.reserve(EXACT_SCRATCH)?;let result=transverse(first,[0,1,2],second,[3,4,5],&mut Arithmetic{budget:b,cancel:c});b.release(EXACT_SCRATCH);result
}

/// Reuse exact dyadic predicates for a retained singleton surface state.
/// This is an intersection/contact observation, not a penetration conclusion.
pub(crate) fn singleton_boundary_contact(first:Triangle,fi:[usize;3],second:Triangle,si:[usize;3],b:&mut Budget,c:&AtomicBool)->Result<Option<&'static str>>{
    if first.iter().chain(&second).flatten().any(|v|!v.is_finite()){return Ok(None);}
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Option<&'static str>>{
        let mut a=Arithmetic{budget:b,cancel:c};
        for face in [first,second]{
            let mut area=false;
            for k in 0..3{
                if orient2(face.map(|point|planar(point,k)),&mut a)?.sign()!=Sign::NoSign{area=true;break;}
            }
            if !area{return Ok(None);}
        }
        let mut coplanar=true;
        for q in second{
            coplanar &= orient3([first[0],first[1],first[2],q],&mut a)?.sign()==Sign::NoSign;
        }
        if intersects(first,fi,second,si,&mut a)?{
            Ok(Some(if coplanar{"exact-oblique-or-planar-boundary-contact"}else{"exact-noncoincident-boundary-intersection"}))
        }else{Ok(None)}
    })();
    b.release(EXACT_SCRATCH);result
}

impl Bvh{
    /// Enumerate actual overlapping leaf bounds, then evaluate exact triangle
    /// predicates. Only explicitly shared mesh vertices/edges may touch.
    /// The count bounds *tested* pairs, never an arbitrarily sampled subset.
    pub fn surface_intersections(&self,vertices:&[[usize;3]],maximum_pairs:usize,maximum_findings:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<[usize;2]>)>{
        self.surface_intersections_scoped(vertices,None,maximum_pairs,maximum_findings,b,c)
    }
    /// Cross-domain pass over the very same triangle universe. Domain
    /// ownership may filter same-component pairs, never authorize welding.
    pub(crate) fn cross_surface_intersections(&self,vertices:&[[usize;3]],domains:&[usize],maximum_pairs:usize,maximum_findings:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<[usize;2]>)>{
        if domains.len()!=vertices.len(){return Err("E_TYPE: complete triangle ownership for cross-component checking".into());}
        self.surface_intersections_scoped(vertices,Some(domains),maximum_pairs,maximum_findings,b,c)
    }
    /// Stream exact old/new cross-component contact incidence by original
    /// face ordinal. This is intentionally not an inferred collision law:
    /// existing clothing/material overlaps are distinguished from newly
    /// introduced/lost contacts, and neither is classified as penetration.
    /// Two bounded traversals avoid retaining a quadratic set of face pairs.
    pub(crate) fn cross_contact_delta(&self,other:&Self,vertices:&[[usize;3]],domains:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        self.cross_contact_delta_visit(other,vertices,domains,&mut |_,_,_|Ok(()),b,c)
    }
    /// Stream every changed face pair to the actual corrective solver.
    /// No quadratic conflict collection or repeated pair-map construction.
    pub(crate) fn cross_contact_delta_visit(&self,other:&Self,vertices:&[[usize;3]],domains:&[usize],
        visit:&mut impl FnMut([usize;2],bool,&mut Budget)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        self.cross_incidence_delta(other,vertices,domains,false,visit,b,c)
    }
    pub(crate) fn cross_transverse_delta(&self,other:&Self,vertices:&[[usize;3]],domains:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        self.cross_incidence_delta(other,vertices,domains,true,&mut|_,_,_|Ok(()),b,c)
    }
    fn cross_incidence_delta(&self,other:&Self,vertices:&[[usize;3]],domains:&[usize],strict:bool,
        visit:&mut impl FnMut([usize;2],bool,&mut Budget)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let predicate:fn(Triangle,[usize;3],Triangle,[usize;3],&mut Arithmetic<'_>)->Result<bool>=if strict{transverse}else{intersects};
        if self.triangles.len()!=other.triangles.len()||vertices.len()!=self.triangles.len()||domains.len()!=vertices.len(){
            return Err("E_SCOPE: identical original face and component roster for contact comparison".into());
        }
        let mut scan=|source:&Self,comparison:&Self,introduced:bool,b:&mut Budget|->Result<(usize,usize,usize,Option<[usize;2]>)>{
            b.with_live_scope(|b|{
                b.reserve(EXACT_SCRATCH+32768)?;
                let mut queue=Vec::new();queue.try_reserve_exact(256)?;
                if let Some(root)=source.root{queue.push((root,root));}
                let mut tested=0usize;let mut contacts=0usize;let mut changed=0usize;let mut first_change=None;
                while let Some((left,right))=queue.pop(){b.charge(12,c)?;
                    let a=&source.nodes[left];let z=&source.nodes[right];
                    if (0..3).any(|axis|a.bounds.upper[axis]<z.bounds.lower[axis]||z.bounds.upper[axis]<a.bounds.lower[axis]){continue;}
                    // DFS depth is bounded by the two balanced BVH trees.
                    // Meter any queue growth against live actual allocation.
                    if queue.len()+3>queue.capacity(){b.reserve(4096)?;queue.try_reserve_exact(256)?;}
                    if left==right{if let Some([l,r])=a.children{queue.push((r,r));queue.push((l,r));queue.push((l,l));continue;}}
                    else if let Some(children)=a.children.filter(|_|z.children.is_none()||a.end-a.start>=z.end-z.start){for child in children{queue.push((child,right));}continue;}
                    else if let Some(children)=z.children{for child in children{queue.push((left,child));}continue;}
                    for first in a.start..a.end{for second in z.start..z.end{
                        if left==right&&first>=second{continue;}b.charge(12,c)?;
                        let i=source.order[first];let j=source.order[second];if domains[i]==domains[j]{continue;}
                        let p=&source.triangles[i];let q=&source.triangles[j];
                        if (0..3).any(|axis|p.bounds.upper[axis]<q.bounds.lower[axis]||q.bounds.upper[axis]<p.bounds.lower[axis]){continue;}
                        tested=tested.checked_add(1).ok_or("E_LIMIT: actual contact checks")?;
                        let mut ar=Arithmetic{budget:b,cancel:c};
                        if !predicate(p.points,vertices[i],q.points,vertices[j],&mut ar)?{continue;}
                        contacts=contacts.checked_add(1).ok_or("E_LIMIT: actual contact count")?;
                        let x=&comparison.triangles[i];let y=&comparison.triangles[j];
                        // Unchanged triangle bytes retain exactly the same
                        // predicate result, even if BVH traversal order changed.
                        if (p.points==x.points&&q.points==y.points)||
                           predicate(x.points,vertices[i],y.points,vertices[j],&mut ar)?{continue;}
                        changed=changed.checked_add(1).ok_or("E_LIMIT: actual contact changes")?;
                        let pair=[i.min(j),i.max(j)];if first_change.is_none_or(|old|pair<old){first_change=Some(pair);}
                        visit(pair,introduced,ar.budget)?;
                    }}
                }Ok((tested,contacts,changed,first_change))
            })
        };
        let (old_checks,old_contacts,lost,first_lost)=scan(self,other,false,b)?;
        let (new_checks,new_contacts,added,first_added)=scan(other,self,true,b)?;
        Ok(json!({"oldExactCrossFaceContacts":old_contacts,"newExactCrossFaceContacts":new_contacts,
            "lostExactCrossFaceContacts":lost,"introducedExactCrossFaceContacts":added,"firstLost":first_lost,"firstIntroduced":first_added,
            "oldCrossFaceChecks":old_checks,"newCrossFaceChecks":new_checks,"sameExactFaceContactIncidence":lost==0&&added==0,
            "physicalContactLawEstablished":false,"penetrationClassified":false,"continuousSweptContactEstablished":false}))
    }
    /// Stream complete cross-domain transverse incidence into a sparse
    /// part-pair relation graph. No retained quadratic face-pair array.
    /// The relation is geometric evidence only, not physical penetration.
    pub(crate) fn cross_transverse_relation_counts(&self,vertices:&[[usize;3]],domains:&[usize],maximum_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        use std::collections::BTreeMap;
        if vertices.len()!=self.triangles.len()||domains.len()!=vertices.len()||maximum_pairs==0{return Err("E_TYPE: actual complete cross relation roster".into());}
        let result=b.with_live_scope(|b|->Result<Value>{
            b.reserve(EXACT_SCRATCH+32768)?;
            let mut queue=Vec::new();queue.try_reserve_exact(256)?;
            if let Some(root)=self.root{queue.push((root,root));}
            let mut tested=0usize;let mut total=0usize;let mut relations=BTreeMap::<[usize;2],usize>::new();
            while let Some((left,right))=queue.pop(){
                b.charge(12,c)?;let a=&self.nodes[left];let z=&self.nodes[right];
                if (0..3).any(|axis|a.bounds.upper[axis]<z.bounds.lower[axis]||z.bounds.upper[axis]<a.bounds.lower[axis]){continue;}
                if queue.len()+3>queue.capacity(){b.reserve(4096)?;queue.try_reserve_exact(256)?;}
                if left==right{if let Some([l,r])=a.children{queue.push((r,r));queue.push((l,r));queue.push((l,l));continue;}}
                else if let Some(children)=a.children.filter(|_|z.children.is_none()||a.end-a.start>=z.end-z.start){for child in children{queue.push((child,right));}continue;}
                else if let Some(children)=z.children{for child in children{queue.push((left,child));}continue;}
                for first in a.start..a.end{for second in z.start..z.end{
                    if left==right&&first>=second{continue;}
                    b.charge(12,c)?;let i=self.order[first];let j=self.order[second];
                    if domains[i]==domains[j]{continue;}
                    let p=&self.triangles[i];let q=&self.triangles[j];
                    if (0..3).any(|axis|p.bounds.upper[axis]<q.bounds.lower[axis]||q.bounds.upper[axis]<p.bounds.lower[axis]){continue;}
                    if tested==maximum_pairs{return Err("E_LIMIT: actual cross relation exceeds signed pair grant".into());}
                    tested=tested.checked_add(1).ok_or("E_LIMIT: actual cross relation checks")?;
                    if transverse(p.points,vertices[i],q.points,vertices[j],&mut Arithmetic{budget:b,cancel:c})?{
                        let relation=[domains[i].min(domains[j]),domains[i].max(domains[j])];
                        if !relations.contains_key(&relation){b.reserve(96)?;}
                        let count=relations.entry(relation).or_default();
                        *count=count.checked_add(1).ok_or("E_LIMIT: actual cross relation incidence")?;
                        total=total.checked_add(1).ok_or("E_LIMIT: complete cross relation incidence")?;
                    }
                }}
            }
            Ok(json!({"complete":true,"testedPairs":tested,"transverseFacePairs":total,
                "relations":relations.iter().map(|(parts,faces)|json!({"domains":parts,"actualFacePairs":faces})).collect::<Vec<_>>(),
                "tangentialOrCoplanarContactUnclassified":true,"penetrationClassified":false}))
        })?;
        b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(result)
    }
    fn surface_intersections_scoped(&self,vertices:&[[usize;3]],domains:Option<&[usize]>,maximum_pairs:usize,maximum_findings:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<[usize;2]>)>{
        if vertices.len()!=self.triangles.len()||maximum_pairs==0||maximum_findings==0{return Err("E_TYPE: complete bounded surface incidence check".into());}
        let workspace=(self.nodes.len()as u64).checked_mul(64).and_then(|n|n.checked_add((maximum_findings as u64).checked_mul(32)?))
            .and_then(|n|n.checked_add(EXACT_SCRATCH+4096)).ok_or("E_LIMIT: exact surface pair workspace")?;b.reserve(workspace)?;
        let result=(||->Result<(usize,Vec<[usize;2]>)>{
            let mut queue=Vec::new();queue.try_reserve_exact(self.nodes.len().saturating_mul(4))?;
            if let Some(root)=self.root{queue.push((root,root));}let mut tested=0usize;let mut findings=Vec::new();
            findings.try_reserve_exact(maximum_findings)?;
            while let Some((left,right))=queue.pop(){b.charge(12,c)?;let a=&self.nodes[left];let z=&self.nodes[right];
                if (0..3).any(|axis|a.bounds.upper[axis]<z.bounds.lower[axis]||z.bounds.upper[axis]<a.bounds.lower[axis]){continue;}
                if left==right{if let Some([l,r])=a.children{queue.push((r,r));queue.push((l,r));queue.push((l,l));continue;}}
                else if let Some(children)=a.children.filter(|_|z.children.is_none()||a.end-a.start>=z.end-z.start){for child in children{queue.push((child,right));}continue;}
                else if let Some(children)=z.children{for child in children{queue.push((left,child));}continue;}
                for first in a.start..a.end{for second in z.start..z.end{
                    if left==right&&first>=second{continue;}b.charge(12,c)?;
                    let i=self.order[first];let j=self.order[second];if domains.is_some_and(|ids|ids[i]==ids[j]){continue;}
                    let p=&self.triangles[i];let q=&self.triangles[j];
                    if (0..3).any(|axis|p.bounds.upper[axis]<q.bounds.lower[axis]||q.bounds.upper[axis]<p.bounds.lower[axis]){continue;}
                    if tested==maximum_pairs{return Err("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound".into());}tested+=1;
                    if intersects(p.points,vertices[i],q.points,vertices[j],&mut Arithmetic{budget:b,cancel:c})?{
                        findings.push([i,j]);if findings.len()==maximum_findings{return Ok((tested,findings));}
                    }
                }}
            }Ok((tested,findings))
        })();b.release(workspace);result
    }
}

#[cfg(test)]
mod wp04_cross_domain_source_tests{
    use super::*;
    #[test]
    fn coincident_independent_components_are_not_welded_or_omitted(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<21);
        let triangle=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let tree=Bvh::build(2,1,|_|Ok(triangle),&mut b,&c).unwrap();
        let indices=[[0,1,2],[3,4,5]];
        let (tested,found)=tree.cross_surface_intersections(&indices,&[0,1],16,1,&mut b,&c).unwrap();
        assert_eq!(tested,1);
        assert_eq!(found.len(),1);
        let (tested,found)=tree.cross_surface_intersections(&indices,&[0,0],16,1,&mut b,&c).unwrap();
        assert_eq!(tested,0);
        assert!(found.is_empty());
    }
}

#[cfg(test)]
mod singleton_motion_contacts{
    use super::*;
    #[test]
    fn exact_oblique_contact_is_not_a_near_plane_contact_or_shared_mesh_incidence(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<22);
        let f=[[0.,0.,0.],[2.,0.,2.],[0.,2.,2.]];
        let z=[[0.5,0.5,1.],[1.,0.5,1.5],[0.5,1.,1.5]];
        assert_eq!(singleton_boundary_contact(f,[0,1,2],z,[3,4,5],&mut b,&cancel).unwrap(),
            Some("exact-oblique-or-planar-boundary-contact"));
        let near=z.map(|[x,y,z]|[x,y,z+1e-8]);
        assert_eq!(singleton_boundary_contact(f,[0,1,2],near,[3,4,5],&mut b,&cancel).unwrap(),None);
        let joined=[[2.,0.,2.],[0.,0.,0.],[0.,-2.,-2.]];
        assert_eq!(singleton_boundary_contact(f,[0,1,2],joined,[1,0,3],&mut b,&cancel).unwrap(),None);
    }
}
