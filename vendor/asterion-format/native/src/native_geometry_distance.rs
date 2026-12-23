//! Exact distance between complete fixed-relative triangle domains, for
//! finite-radius isotropic centre-sheet envelopes. Nearest feature
//! enumeration is independent of the contact law or its candidate anchor.
use super::{intersects,Arithmetic,Budget,Point,Triangle,Result,EXACT_SCRATCH,exponent};
use num_bigint::{BigInt,Sign};
use std::{cmp::Ordering,sync::atomic::AtomicBool};
type ExactPoint=[BigInt;3];
type ExactTriangle=[ExactPoint;3];

struct Minimum{square:BigInt,denominator:BigInt,feature:&'static str,indices:[usize;3]}
impl Minimum{
    fn candidate(&mut self,n:BigInt,d:BigInt,feature:&'static str,indices:[usize;3],a:&mut Arithmetic<'_>)->Result<()>{
        if d.sign()!=Sign::Plus||n.sign()==Sign::Minus{
            return Err("E_INVARIANT: nonnegative exact geometric minimum-distance candidate".into());
        }
        if a.ratio_compare(&n,&d,&self.square,&self.denominator)?==Ordering::Less{
            self.square=n;self.denominator=d;self.feature=feature;self.indices=indices;
        }
        Ok(())
    }
}
fn product_sub(a:&mut Arithmetic<'_>,x:&BigInt,y:&BigInt,z:&BigInt,w:&BigInt)->Result<BigInt>{
    let p=a.mul(x,y)?;let q=a.mul(z,w)?;a.sub(&p,&q)
}
fn square_length(v:&ExactPoint,a:&mut Arithmetic<'_>)->Result<BigInt>{a.dot(v,v)}
fn point_point(p:&ExactPoint,z:&ExactPoint,a:&mut Arithmetic<'_>)->Result<BigInt>{
    let v=a.vector_sub(p,z)?;square_length(&v,a)
}
fn point_edges(point:&ExactPoint,face:&ExactTriangle,side:usize,vertex:usize,m:&mut Minimum,a:&mut Arithmetic<'_>)->Result<()>{
    for i in 0..3{
        let d=a.vector_sub(&face[(i+1)%3],&face[i])?;
        let p=a.vector_sub(point,&face[i])?;
        let length=square_length(&d,a)?;
        if length.sign()!=Sign::Plus{continue;}
        let t=a.dot(&p,&d)?;
        if t.sign()!=Sign::Plus||t>=length{continue;}
        let pp=square_length(&p,a)?;
        let squared=product_sub(a,&pp,&length,&t,&t)?;
        m.candidate(squared,length,"vertex-edge",[side,vertex,i],a)?;
    }
    Ok(())
}
fn point_face(point:&ExactPoint,face:&ExactTriangle,side:usize,vertex:usize,m:&mut Minimum,a:&mut Arithmetic<'_>)->Result<()>{
    let p=a.vector_sub(point,&face[0])?;
    let u=a.vector_sub(&face[1],&face[0])?;let v=a.vector_sub(&face[2],&face[0])?;
    let uu=square_length(&u,a)?;let vv=square_length(&v,a)?;let uv=a.dot(&u,&v)?;
    let determinant=product_sub(a,&uu,&vv,&uv,&uv)?;
    if determinant.sign()!=Sign::Plus{return Ok(());}
    let pu=a.dot(&p,&u)?;let pv=a.dot(&p,&v)?;
    let x=product_sub(a,&pu,&vv,&pv,&uv)?;let y=product_sub(a,&pv,&uu,&pu,&uv)?;
    if x.sign()==Sign::Minus||y.sign()==Sign::Minus||a.add(&x,&y)?>determinant{return Ok(());}
    let p2=square_length(&p,a)?;let start=a.mul(&p2,&determinant)?;
    let xpart=a.mul(&x,&pu)?;let ypart=a.mul(&y,&pv)?;
    let projected=a.add(&xpart,&ypart)?;let squared=a.sub(&start,&projected)?;
    m.candidate(squared,determinant,"vertex-face",[side,vertex,0],a)
}
fn segment_pair(one:&ExactTriangle,two:&ExactTriangle,first:usize,second:usize,m:&mut Minimum,a:&mut Arithmetic<'_>)->Result<()>{
    let u=a.vector_sub(&one[(first+1)%3],&one[first])?;
    let v=a.vector_sub(&two[(second+1)%3],&two[second])?;
    let w=a.vector_sub(&one[first],&two[second])?;
    let uu=square_length(&u,a)?;let vv=square_length(&v,a)?;let uv=a.dot(&u,&v)?;
    let determinant=product_sub(a,&uu,&vv,&uv,&uv)?;
    if determinant.sign()!=Sign::Plus{return Ok(());}
    let uw=a.dot(&u,&w)?;let vw=a.dot(&v,&w)?;
    let x=product_sub(a,&uv,&vw,&vv,&uw)?;let y=product_sub(a,&uu,&vw,&uv,&uw)?;
    if x.sign()!=Sign::Plus||y.sign()!=Sign::Plus||x>=determinant||y>=determinant{return Ok(());}
    let ww=square_length(&w,a)?;
    let start=a.mul(&ww,&determinant)?;
    let xpart=a.mul(&x,&uw)?;let ypart=a.mul(&y,&vw)?;
    let next=a.add(&start,&xpart)?;let squared=a.sub(&next,&ypart)?;
    m.candidate(squared,determinant,"edge-edge",[first,second,0],a)
}
fn anchor_square(first:&ExactTriangle,second:&ExactTriangle,weights:[[f64;3];2],a:&mut Arithmetic<'_>)->Result<Option<(BigInt,BigInt)>>{
    if weights.iter().flatten().any(|v|!v.is_finite()||*v<0.){return Ok(None);}
    let scale=exponent(weights.into_iter().flatten().chain([1.]));
    let one=a.scaled(1.,scale)?;let w=a.vector(weights[0],scale)?;let v=a.vector(weights[1],scale)?;
    for weights in [&w,&v]{let sum=a.add(&weights[0],&weights[1])?;if a.add(&sum,&weights[2])?!=one{return Ok(None);}}
    let mut distance=BigInt::from(0u8);
    for axis in 0..3{
        let left=a.dot(&w,&[first[0][axis].clone(),first[1][axis].clone(),first[2][axis].clone()])?;
        let right=a.dot(&v,&[second[0][axis].clone(),second[1][axis].clone(),second[2][axis].clone()])?;
        let delta=a.sub(&left,&right)?;let square=a.mul(&delta,&delta)?;
        distance=a.add(&distance,&square)?;
    }
    Ok(Some((distance,a.mul(&one,&one)?)))
}

pub(crate) fn exact_radius_distance_order(distance:Point,radii:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    if distance.into_iter().any(|v|!v.is_finite())||radii.into_iter().any(|v|!v.is_finite()||v<0.){
        return Err("E_TYPE: actual finite material difference and isotropic radii".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<Ordering>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(distance.into_iter().chain(radii));
        let p=a.vector(distance,e)?;let squared=a.dot(&p,&p)?;
        let r=a.scaled(radii[0],e)?;let z=a.scaled(radii[1],e)?;
        let sum=a.add(&r,&z)?;let threshold=a.mul(&sum,&sum)?;
        a.compare(&squared,&threshold)
    })();
    b.release(EXACT_SCRATCH);result
}

/// Distance measured between two actual binary64 positions. Use outward
/// intervals for most comparisons and exact dyadic subtraction/squaring at
/// the boundary, rather than silently accepting a rounded length.
pub(crate) fn exact_point_radius_order(first:Point,second:Point,radius:f64,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    use crate::owned_mechanics::interval::Range;
    if first.into_iter().chain(second).any(|x|!x.is_finite())||!radius.is_finite()||radius<0.{
        return Err("E_TYPE: finite actual endpoints and nonnegative metric radius".into());
    }
    b.charge(96,c)?;
    let enclosure=(0..3).map(|k|Range::exact(first[k]).sub(Range::exact(second[k])).square())
        .fold(Range::exact(0.),Range::add);
    let allowed=Range::exact(radius).square();
    if enclosure.defined&&allowed.defined{
        if enclosure.high<allowed.low{return Ok(Ordering::Less);}
        if enclosure.low>allowed.high{return Ok(Ordering::Greater);}
    }
    b.with_live_scope(|b|{
        b.reserve(EXACT_SCRATCH)?;
        let e=exponent(first.into_iter().chain(second).chain([radius]));
        let mut a=Arithmetic{budget:b,cancel:c};
        let first=a.vector(first,e)?;let second=a.vector(second,e)?;
        let displacement=a.vector_sub(&first,&second)?;
        let actual=a.dot(&displacement,&displacement)?;
        let radius=a.scaled(radius,e)?;
        let allowed=a.mul(&radius,&radius)?;
        a.compare(&actual,&allowed)
    })
}

pub(crate) struct EnvelopeMetric{
    pub thickness:Ordering,pub observation:Option<Ordering>,pub square_metres:[f64;2],
    pub feature:&'static str,pub indices:[usize;3],pub author_anchors_at_minimum:bool,
}
pub(crate) fn exact_triangle_envelopes(first:Triangle,second:Triangle,radii:[f64;2],observe:Option<f64>,anchors:Option<[[f64;3];2]>,
    b:&mut Budget,c:&AtomicBool)->Result<EnvelopeMetric>{
    if first.iter().chain(&second).flatten().any(|v|!v.is_finite())||
        radii.into_iter().chain(observe).any(|v|!v.is_finite()||v<0.){
        return Err("E_TYPE: finite actual fixed-distance triangles and nonnegative metric envelopes".into());
    }
    b.reserve(EXACT_SCRATCH)?;
    let result=(||->Result<_>{
        let mut a=Arithmetic{budget:b,cancel:c};
        let e=exponent(first.into_iter().chain(second).flatten().chain(radii).chain(observe));
        let one=[a.vector(first[0],e)?,a.vector(first[1],e)?,a.vector(first[2],e)?];
        let two=[a.vector(second[0],e)?,a.vector(second[1],e)?,a.vector(second[2],e)?];
        let mut m=Minimum{square:point_point(&one[0],&two[0],&mut a)?,denominator:BigInt::from(1u8),feature:"vertex-vertex",indices:[0,0,0]};
        if intersects(first,[0,1,2],second,[3,4,5],&mut a)?{
            m=Minimum{square:BigInt::from(0u8),denominator:BigInt::from(1u8),feature:"intersecting-centre-sheets",indices:[0;3]};
        }else{
            for i in 0..3{for j in 0..3{
                let d=point_point(&one[i],&two[j],&mut a)?;
                m.candidate(d,BigInt::from(1u8),"vertex-vertex",[i,j,0],&mut a)?;
                segment_pair(&one,&two,i,j,&mut m,&mut a)?;
            }}
            for (side,(points,face)) in [(&one,&two),(&two,&one)].into_iter().enumerate(){
                for (vertex,point) in points.iter().enumerate(){
                    point_edges(point,face,side,vertex,&mut m,&mut a)?;
                    point_face(point,face,side,vertex,&mut m,&mut a)?;
                }
            }
        }
        let r1=a.scaled(radii[0],e)?;let r2=a.scaled(radii[1],e)?;
        let sum=a.add(&r1,&r2)?;let radii2=a.mul(&sum,&sum)?;let bound=a.mul(&radii2,&m.denominator)?;
        let thickness=a.compare(&m.square,&bound)?;
        let observation=if let Some(limit)=observe{
            let limit=a.scaled(limit,e)?;let square=a.mul(&limit,&limit)?;let bound=a.mul(&square,&m.denominator)?;
            Some(a.compare(&m.square,&bound)?)
        }else{None};
        let author_anchors_at_minimum=if let Some(weights)=anchors{
            if thickness==Ordering::Equal{
                if let Some((point_distance,denominator))=anchor_square(&one,&two,weights,&mut a)?{
                    a.ratio_compare(&point_distance,&denominator,&m.square,&m.denominator)?==Ordering::Equal
                }else{false}
            }else{false}
        }else{false};
        let power=e.checked_mul(2).ok_or("E_LIMIT: exact distance-unit exponent")?;
        let (p,q)=if power>=0{(a.shift(&m.square,power as usize)?,m.denominator)}else{
            (m.square,a.shift(&m.denominator,power.unsigned_abs()as usize)?)};
        let square_metres=a.display(&p,&q)?.bounds();
        Ok(EnvelopeMetric{thickness,observation,square_metres,feature:m.feature,indices:m.indices,author_anchors_at_minimum})
    })();
    b.release(EXACT_SCRATCH);result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_skew_edge_pair_rebinds_threshold_and_the_authorized_material_anchor(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[-1.,0.,0.],[1.,0.,0.],[0.,0.,-1.]];
        let z=[[0.,-1.,0.25],[0.,1.,0.25],[0.,0.,1.]];
        let law=Some([[0.5,0.5,0.];2]);
        let proof=exact_triangle_envelopes(a,z,[0.125,0.125],Some(0.125),law,&mut b,&c).unwrap();
        assert_eq!(proof.feature,"edge-edge");assert_eq!(proof.square_metres,[0.0625,0.0625]);
        assert_eq!(proof.thickness,Ordering::Equal);assert_eq!(proof.observation,Some(Ordering::Greater));
        assert!(proof.author_anchors_at_minimum);
        let wrong=exact_triangle_envelopes(a,z,[0.125,0.125],None,Some([[1.,0.,0.],[0.5,0.5,0.]]),&mut b,&c).unwrap();
        assert!(!wrong.author_anchors_at_minimum);
        let overlap=exact_triangle_envelopes(a,z,[0.25,0.125],None,None,&mut b,&c).unwrap();
        assert_eq!(overlap.thickness,Ordering::Less);
    }
}
