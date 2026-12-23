//! Exact source-chart continuity along one native raster sampling step.
//! A nonempty gap, a point-only join or an unverified overlapping material
//! cannot be crossed merely because two samples share a semantic label.
use super::{Arithmetic,Budget,EXACT_SCRATCH,Result,exponent};
use num_bigint::{BigInt,Sign};
use std::{cmp::Ordering,sync::atomic::AtomicBool};

type Point=[f64;2];
type Triangle=[Point;3];
type Ratio=(BigInt,BigInt);
const MAX_CHART_STEP_FACETS:usize=64;

fn determinant(dx:&[BigInt;3],dy:&[BigInt;3],ar:&mut Arithmetic<'_>)->Result<BigInt>{
    let p=ar.mul(&dx[0],&dy[1])?;let q=ar.mul(&dx[1],&dy[0])?;
    ar.sub(&p,&q)
}

fn order(a:&Ratio,z:&Ratio,ar:&mut Arithmetic<'_>)->Result<Ordering>{
    ar.ratio_compare(&a.0,&a.1,&z.0,&z.1)
}

/// Clip the whole segment against three oriented half-planes of the
/// triangle using exact positive-denominator parameter ratios in [0,1].
fn clip(facet:&[[BigInt;3];3],ends:&[[BigInt;3];2],ar:&mut Arithmetic<'_>)
    ->Result<Option<[Ratio;2]>>{
    let ab=ar.vector_sub(&facet[1],&facet[0])?;let ac=ar.vector_sub(&facet[2],&facet[0])?;
    let winding=determinant(&ab,&ac,ar)?.sign();
    if winding==Sign::NoSign{return Ok(None);}
    let mut lo=(BigInt::from(0u8),BigInt::from(1u8));
    let mut hi=(BigInt::from(1u8),BigInt::from(1u8));
    for i in 0..3{
        let at=&facet[i];let edge=ar.vector_sub(&facet[(i+1)%3],at)?;
        let u=ar.vector_sub(&ends[0],at)?;let v=ar.vector_sub(&ends[1],at)?;
        let mut a=determinant(&edge,&u,ar)?;let mut z=determinant(&edge,&v,ar)?;
        if winding==Sign::Minus{a=-a;z=-z;}
        match (a.sign(),z.sign()){
            (Sign::Minus,Sign::Minus)=>return Ok(None),
            (Sign::Minus,_)=>{
                let d=ar.sub(&z,&a)?;let t=(-a,d);
                if order(&t,&lo,ar)?==Ordering::Greater{lo=t;}
            }
            (_,Sign::Minus)=>{
                let d=ar.sub(&a,&z)?;let t=(a,d);
                if order(&t,&hi,ar)?==Ordering::Less{hi=t;}
            }
            _=>{},
        }
        if order(&lo,&hi,ar)?==Ordering::Greater{return Ok(None);}
    }
    Ok(Some([lo,hi]))
}

fn opposite(a:Sign,z:Sign)->bool{matches!((a,z),(Sign::Minus,Sign::Plus)|(Sign::Plus,Sign::Minus))}

fn strictly_between(q:&BigInt,a:&BigInt,z:&BigInt,d:&BigInt,ar:&mut Arithmetic<'_>)->Result<bool>{
    let aa=ar.mul(a,d)?;let zz=ar.mul(z,d)?;
    Ok(matches!((ar.compare(q,&aa)?,ar.compare(q,&zz)?),
        (Ordering::Less,Ordering::Greater)|(Ordering::Greater,Ordering::Less)))
}

fn crosses_common_edge(left:Triangle,right:Triangle,p:&Ratio,ends:&[[BigInt;3];2],
    e:i32,ar:&mut Arithmetic<'_>)->Result<bool>{
    let exact=|v:Point,ar:&mut Arithmetic<'_>|ar.vector([v[0],v[1],0.],e);
    let [a,z,q]=[exact(left[0],ar)?,exact(left[1],ar)?,exact(left[2],ar)?];
    let lhs=[a,z,q];
    let [a,z,q]=[exact(right[0],ar)?,exact(right[1],ar)?,exact(right[2],ar)?];
    let rhs=[a,z,q];
    let remaining=ar.sub(&p.1,&p.0)?;
    for i in 0..3{
        let u=&lhs[i];let v=&lhs[(i+1)%3];let edge=ar.vector_sub(v,u)?;
        let w=|p:&[BigInt;3],ar:&mut Arithmetic<'_>|->Result<BigInt>{
            let shift=ar.vector_sub(p,u)?;
            determinant(&edge,&shift,ar)
        };
        let x=w(&ends[0],ar)?;let z=w(&ends[1],ar)?;
        // An actual transverse crossing excludes following an unsupported
        // collinear edge or turning through just a vertex.
        if !opposite(x.sign(),z.sign()){continue;}
        let above=ar.mul(&x,&remaining)?;let below=ar.mul(&z,&p.0)?;
        if ar.add(&above,&below)?.sign()!=Sign::NoSign{continue;}
        let k=if edge[0].sign()!=Sign::NoSign{0}else{1};
        let aa=ar.mul(&ends[0][k],&remaining)?;let zz=ar.mul(&ends[1][k],&p.0)?;
        let q=ar.add(&aa,&zz)?;
        if !strictly_between(&q,&u[k],&v[k],&p.1,ar)?{continue;}
        let side=w(&lhs[(i+2)%3],ar)?.sign();
        for j in 0..3{
            let l=&rhs[j];let r=&rhs[(j+1)%3];
            if w(l,ar)?.sign()!=Sign::NoSign||w(r,ar)?.sign()!=Sign::NoSign{continue;}
            if opposite(side,w(&rhs[(j+2)%3],ar)?.sign())
                &&strictly_between(&q,&l[k],&r[k],&p.1,ar)?{
                // Exact nonconforming seams are allowed, but only where
                // the chord crosses the interior of both overlapping edges.
                return Ok(true);
            }
        }
    }
    Ok(false)
}

/// Admit a finite directed walk through actual overlap of incident facet edges, with
/// positive-length source coverage at every advance. The caller supplies
/// the complete same-depth candidate tile subset and separate incident
/// conflicting material. This does not estimate colour or claim visibility.
pub(crate) fn exact_planar_chart_segment(ends:[Point;2],candidates:&[Triangle],blockers:&[Triangle],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if candidates.is_empty()||candidates.len().saturating_add(blockers.len())>MAX_CHART_STEP_FACETS
        ||ends.iter().chain(candidates.iter().flatten()).chain(blockers.iter().flatten()).flatten().any(|v|!v.is_finite()){
        return Ok(false);
    }
    b.with_live_scope(|b|{
        // Four retained bounded integers per admitted candidate plus the
        // reusable exact clipping and common-edge expression workspace.
        b.reserve(EXACT_SCRATCH+u64::try_from(candidates.len())?*8704)?;
        let mut ar=Arithmetic{budget:b,cancel:c};
        let e=exponent(ends.iter().chain(candidates.iter().flatten()).chain(blockers.iter().flatten()).flatten().copied());
        let exact=|p:Point,ar:&mut Arithmetic<'_>|ar.vector([p[0],p[1],0.],e);
        let segment=[exact(ends[0],&mut ar)?,exact(ends[1],&mut ar)?];
        let incident=|tri:&Triangle,ar:&mut Arithmetic<'_>|->Result<Option<[Ratio;2]>>{
            let points=[exact(tri[0],ar)?,exact(tri[1],ar)?,exact(tri[2],ar)?];
            clip(&points,&segment,ar)
        };
        for tri in blockers{
            ar.work(16)?;
            if incident(tri,&mut ar)?.is_some(){return Ok(false);}
        }
        let mut spans=Vec::new();spans.try_reserve_exact(candidates.len())?;
        let mut queue=Vec::new();queue.try_reserve_exact(candidates.len())?;
        for tri in candidates{
            ar.work(16)?;
            let Some([lo,hi])=incident(tri,&mut ar)?else{continue;};
            if order(&lo,&hi,&mut ar)?!=Ordering::Less{continue;}
            let starts=lo.0.sign()==Sign::NoSign;
            let finishes=ar.compare(&hi.0,&hi.1)?==Ordering::Equal;
            if starts{queue.push(spans.len());}
            spans.push((tri,lo,hi,starts,finishes));
        }
        let mut at=0;
        while at<queue.len(){
            let i=queue[at];at+=1;
            if spans[i].4{return Ok(true);}
            for j in 0..spans.len(){
                ar.work(16)?;
                if spans[j].3||order(&spans[i].2,&spans[j].1,&mut ar)?!=Ordering::Equal{continue;}
                if crosses_common_edge(*spans[i].0,*spans[j].0,&spans[i].2,&segment,e,&mut ar)?{
                    spans[j].3=true;
                    queue.push(j);
                }
            }
        }
        Ok(false)
    })
}

#[cfg(test)]
mod future_exact_planar_chart_fixtures{
    use super::*;
    #[test]
    fn exact_nonconforming_positive_seam_is_not_a_point_contact_or_subpixel_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let ray=[[0.75,1.],[1.25,1.]];
        let left=[[0.,0.],[1.,0.],[1.,2.]];
        let right=[[1.,0.5],[2.,0.5],[1.,1.5]];
        let tip=[[1.,1.],[2.,0.],[2.,2.]];
        let separated_right=right.map(|[x,y]|[x+2f64.powi(-50),y]);
        let blocker=[[1.125,0.875],[1.1875,0.875],[1.125,1.125]];
        assert!(exact_planar_chart_segment(ray,&[left,right],&[],&mut b,&c).unwrap());
        assert!(!exact_planar_chart_segment(ray,&[left,tip],&[],&mut b,&c).unwrap());
        assert!(!exact_planar_chart_segment(ray,&[left,separated_right],&[],&mut b,&c).unwrap());
        assert!(!exact_planar_chart_segment(ray,&[left,right],&[blocker],&mut b,&c).unwrap());
    }
}
