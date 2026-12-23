//! Metric area of a verified, signed coplanar contact footprint, not an
//! estimate of pressure distribution. The caller has independently proved
//! the coincident moving plane and that this frame is in physical metres.
use super::{all_defined,cross,interval,subtract,Budget,Point,Range,Result};
use std::sync::atomic::AtomicBool;

const CAPACITY:usize=12;
const ZERO:Range=Range{low:0.,high:0.,defined:true};
type Projected=[Range;2];

#[derive(Clone,Copy)]
pub(super) struct Footprint{pub area:[f64;2],pub projection_axis:usize,pub method:&'static str,pub frame:&'static str}

fn sub(a:Projected,z:Projected)->Projected{
    std::array::from_fn(|i|if a[i].defined&&z[i].defined&&a[i].low==a[i].high&&
        a[i].low==z[i].low&&a[i].low==z[i].high{ZERO}else{a[i].sub(z[i])})
}
fn determinant(a:Projected,z:Projected)->Range{a[0].mul(z[1]).sub(a[1].mul(z[0]))}
fn signed(value:Range,positive:bool)->Range{if positive{value}else{value.neg()}}
fn orientation(t:[Projected;3])->Range{determinant(sub(t[1],t[0]),sub(t[2],t[0]))}
fn side(value:Range)->Option<bool>{
    if !value.defined{None}else if value.low>=0.{Some(true)}
    else if value.high<0.{Some(false)}else{None}
}

fn clipped_area(a:[Projected;3],z:[Projected;3],a_positive:bool,z_positive:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    let mut active=[[ZERO;2];CAPACITY];
    let mut output=[[ZERO;2];CAPACITY];
    active[..3].copy_from_slice(&a);
    let mut count=3usize;
    for i in 0..3{
        if count<3{return Ok(None);}
        let from=z[i];let edge=sub(z[(i+1)%3],from);
        let distance=|p|signed(determinant(edge,sub(p,from)),z_positive);
        let mut previous=active[count-1];let mut d=distance(previous);
        let Some(mut inside)=side(d)else{return Ok(None);};
        let mut next_count=0usize;
        for &point in &active[..count]{
            b.charge(96,c)?;
            let next=distance(point);
            let Some(next_inside)=side(next)else{return Ok(None);};
            if inside!=next_inside{
                let u=d.div(d.sub(next));
                if !u.defined{return Ok(None);}
                let u=Range::interval(u.low.max(0.),u.high.min(1.));
                if !u.defined||next_count==CAPACITY{return Ok(None);}
                output[next_count]=std::array::from_fn(|k|previous[k].add(sub(point,previous)[k].mul(u)));
                next_count+=1;
            }
            if next_inside{
                if next_count==CAPACITY{return Ok(None);}
                output[next_count]=point;
                next_count+=1;
            }
            previous=point;d=next;inside=next_inside;
        }
        count=next_count;
        std::mem::swap(&mut active,&mut output);
    }
    if count<3{return Ok(None);}
    let mut twice=ZERO;
    for i in 1..count-1{
        b.charge(32,c)?;
        twice=twice.add(determinant(sub(active[i],active[0]),sub(active[i+1],active[0])));
    }
    let area=signed(twice,a_positive).mul(Range::exact(0.5));
    Ok((area.defined&&area.low>0.).then_some(area))
}

/// Nominate centers at the midpoint projection. These numbers have no
/// authority; the original directed half-planes below decide each one.
fn midpoint_seeds(a:[Projected;3],z:[Projected;3],z_positive:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<[[f64;2];3]>>{
    let mid=|p:Projected|p.map(|v|v.low*0.5+v.high*0.5);
    let a=a.map(mid);let z=z.map(mid);
    let center=|p:[[f64;2];3]|std::array::from_fn(|k|p.iter().map(|r|r[k]/3.).sum::<f64>());
    let one=center(a);let two=center(z);
    let mut corners=[[0.;2];CAPACITY];
    corners[..3].copy_from_slice(&a);
    let mut count=3usize;
    for j in 0..3{
        if count<3{break;}
        let from=z[j];let end=z[(j+1)%3];
        let d=|p:[f64;2]|{
            let value=(end[0]-from[0])*(p[1]-from[1])-(end[1]-from[1])*(p[0]-from[0]);
            if z_positive{value}else{-value}
        };
        let mut next=[[0.;2];CAPACITY];let mut n=0usize;
        let mut old=corners[count-1];let mut left=d(old);
        for &p in &corners[..count]{
            b.charge(24,c)?;
            let right=d(p);
            if (left>=0.)!=(right>=0.)&&n<CAPACITY{
                let f=left/(left-right);next[n]=std::array::from_fn(|i|old[i]+(p[i]-old[i])*f);n+=1;
            }
            if right>=0.&&n<CAPACITY{next[n]=p;n+=1;}
            old=p;left=right;
        }
        count=n;corners=next;
    }
    let intersection=if count>=3{std::array::from_fn(|k|corners[..count].iter().map(|v|v[k]/count as f64).sum())}
        else{std::array::from_fn(|k|one[k]*0.5+two[k]*0.5)};
    Ok([one,two,intersection].iter().flatten().all(|v|v.is_finite()).then_some([one,two,intersection]))
}

fn conservative_inner_square(a:[Projected;3],z:[Projected;3],positive:[bool;2],upper:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    let Some(centers)=midpoint_seeds(a,z,positive[1],b,c)?else{return Ok(None);};
    let mut lower=0.0f64;
    for center in centers{
        let point=center.map(Range::exact);
        let mut radius=f64::INFINITY;
        for (tri,positive) in [(a,positive[0]),(z,positive[1])]{
            for i in 0..3{
                b.charge(64,c)?;
                let edge=sub(tri[(i+1)%3],tri[i]);
                let marker=signed(determinant(edge,sub(point,tri[i])),positive);
                let length=edge.into_iter().fold(ZERO,|sum,coord|
                    sum.add(Range::exact(coord.low.abs().max(coord.high.abs()))));
                let candidate=Range::exact(marker.low).div(Range::exact(length.high)).mul(Range::exact(0.5));
                if !marker.defined||marker.low<=0.||!length.defined||length.high<=0.||!candidate.defined{
                    radius=0.;break;
                }
                radius=radius.min(candidate.low.max(0.));
            }
        }
        if radius>0.&&radius.is_finite(){
            let area=Range::exact(radius).mul(Range::exact(2.)).square();
            if area.defined{lower=lower.max(area.low);}
        }
    }
    Ok((0.<lower&&lower<=upper&&upper.is_finite()).then_some(Range::interval(lower,upper)))
}

/// Independent intersection in the actual second face's barycentric
/// chart. The final world area is this fraction times the instantaneous
/// oriented support face area, including every retained deformation.
pub(super) fn support_chart_fraction(rows:[[f64;3];3],b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    b.charge(96,c)?;
    let a=rows.map(|point|[point[1],point[2]].map(Range::exact));
    let z=[[0.,0.],[1.,0.],[0.,1.]].map(|point|point.map(Range::exact));
    let signed_a=orientation(a);
    // Opposed chart winding is part of the certificate, not a way to
    // grant contact to two same-sided faces that happen to overlay.
    if !signed_a.defined||signed_a.high>=0.{return Ok(None);}
    let upper=Range::exact(-signed_a.low).mul(Range::exact(0.5)).high.min(0.5);
    let area=if let Some(clipped)=clipped_area(a,z,false,true,b,c)?{clipped}
        else if let Some(inner)=conservative_inner_square(a,z,[false,true],upper,b,c)?{inner}
        else{return Ok(None);};
    let fraction=Range::interval(area.low,area.high.min(upper)).mul(Range::exact(2.));
    if !fraction.defined{return Ok(None);}
    let fraction=Range::interval(fraction.low,fraction.high.min(1.));
    Ok((fraction.defined&&fraction.low>0.).then_some(fraction))
}

pub(super) fn observe(a:[Point;3],z:[Point;3],axis:usize,frame:&'static str,b:&mut Budget,c:&AtomicBool)->Result<Option<Footprint>>{
    b.charge(192,c)?;
    if axis>=3||!all_defined(&a)||!all_defined(&z){return Ok(None);}
    let p=(axis+1)%3;let q=(axis+2)%3;
    let project=|tri:[Point;3]|tri.map(|v|[v[p],v[q]]);
    let projected_a=project(a);let projected_z=project(z);
    let oa=orientation(projected_a);let oz=orientation(projected_z);
    let known=|v:Range|v.defined&&(v.low>0.||v.high<0.);
    if !known(oa)||!known(oz){return Ok(None);}
    let positive=[oa.low>0.,oz.low>0.];
    let total=signed(oa,positive[0]).high.min(signed(oz,positive[1]).high);
    let upper=Range::exact(total).mul(Range::exact(0.5));
    if !upper.defined||upper.high<=0.{return Ok(None);}
    let (area,method)=if let Some(clipped)=clipped_area(projected_a,projected_z,positive[0],positive[1],b,c)?{
        (Range::interval(clipped.low,clipped.high.min(upper.high)),"directed-moving-convex-clipping")
    }else if let Some(inner)=conservative_inner_square(projected_a,projected_z,positive,upper.high,b,c)?{
        (inner,"directed-inner-square-and-outer-face-areas")
    }else{return Ok(None);};
    if !area.defined{return Ok(None);}
    let normal=cross(subtract(a[1],a[0]),subtract(a[2],a[0]));
    let norm2=normal.into_iter().fold(ZERO,|sum,one|sum.add(one.square()));
    let norm=interval::sqrt_range(norm2,b,c)?;
    let proj=signed(oa,positive[0]);
    let ratio=norm.div(proj);
    if !ratio.defined{return Ok(None);}
    // The true length ratio is always at least one.
    let world=area.mul(Range::interval(ratio.low.max(1.),ratio.high));
    Ok((world.defined&&world.low>0.).then_some(Footprint{area:[world.low,world.high],projection_axis:axis,method,frame}))
}

#[cfg(test)]
mod future_area_tests {
    use super::*;
    #[test]
    fn coplanar_touch_disjoint_winding_and_positive_area_are_distinct_material_facts()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let point=|[x,y]:[f64;2]|[1.-x-y,x,y];
        let patch=[[0.25,0.25],[0.25,1.],[1.,0.25]].map(point);
        let clipped=support_chart_fraction(patch,&mut b,&cancel)?.unwrap();
        assert!(clipped.low<=0.25&&clipped.high>=0.25&&clipped.high<0.26);
        for non_bearing in [[[0.5,0.5],[1.,1.],[1.,0.5]],[[1.5,0.5],[1.5,1.],[2.,0.5]],
            [[0.25,0.25],[1.,0.25],[0.25,1.]]]{
            assert!(support_chart_fraction(non_bearing.map(point),&mut b,&cancel)?.is_none());
        }
        Ok(())
    }

    #[test]
    fn clipped_partial_oblique_patches_preserve_actual_square_metres(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let point=|[x,y]:[f64;2]|[x,y,x].map(Range::exact);
        let a=[[0.,0.],[2.,0.],[0.,2.]].map(point);
        let z=[[0.5,0.25],[2.5,0.25],[0.5,2.25]].map(point);
        let observed=observe(a,z,2,"original-world",&mut b,&c).unwrap().unwrap();
        let wanted=0.78125*std::f64::consts::SQRT_2;
        assert!(observed.area[0]<=wanted&&wanted<=observed.area[1]);
        assert!(observed.area[1]<1.11);
        assert!(observe(a,z,1,"original-world",&mut b,&c).unwrap().is_none());
    }
}
