//! Directed metric lower bounds on the distance of two actual triangle sets.
//! Candidate axes are numerical proposals; the separating projections and
//! axis magnitude are independently enclosed over the original binary64
//! vertices. A failure is unresolved/below grant, not proof of penetration.
use super::{Bounds,Bvh,Point,Triangle};
use crate::{owned_inference::Budget,owned_mechanics::interval::{sqrt_range,Range},Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn dot(a:Point,z:Point)->f64{a.into_iter().zip(z).map(|(v,w)|v*w).sum()}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn box_gap(a:Bounds,z:Bounds)->Result<f64>{
    let square=(0..3).fold(Range::exact(0.),|sum,k|{
        let gap=if a.upper[k]<z.lower[k]{Range::exact(z.lower[k]).sub(Range::exact(a.upper[k]))}
            else if z.upper[k]<a.lower[k]{Range::exact(a.lower[k]).sub(Range::exact(z.upper[k]))}
            else{Range::exact(0.)};
        sum.add(gap.square())
    });
    if !square.defined{return Err("E_UNIDENTIFIED: finite geometry volume-clearance boxes".into());}
    Ok(square.low)
}
fn segment_axis(p:Point,a:Point,z:Point)->Point{
    let d=sub(z,a);let v=sub(p,a);let length=dot(d,d);
    if length<=0.||!length.is_finite(){return v;}
    let project=(dot(v,d)/length).clamp(0.,1.);
    std::array::from_fn(|i|v[i]-d[i]*project)
}
fn project_gap(first:Triangle,second:Triangle,direction:Point,need:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let scale=direction.into_iter().map(f64::abs).fold(0.,f64::max);
    if scale<=0.||!scale.is_finite()||direction.iter().any(|v|!v.is_finite()){return Ok(None);}
    let n=direction.map(|v|Range::exact(v/scale));
    let (mut low,mut high)=(f64::INFINITY,f64::NEG_INFINITY);
    b.charge(544,c)?;
    for a in first{for z in second{
        let value=(0..3).fold(Range::exact(0.),|sum,k|sum.add(
            Range::exact(z[k]).sub(Range::exact(a[k])).mul(n[k])));
        if !value.defined{return Ok(None);}
        low=low.min(value.low);high=high.max(value.high);
    }}
    let gap=low.max(-high);
    if gap<=0.{return Ok(None);}
    let square=n.into_iter().fold(Range::exact(0.),|s,v|s.add(v.square()));
    let magnitude=sqrt_range(square,b,c)?;
    if !magnitude.defined||magnitude.low<=0.{return Ok(None);}
    let bounded=Range::exact(gap).div(Range::exact(magnitude.high));
    Ok((bounded.defined&&bounded.low>=need).then_some(bounded.low))
}
fn face_gap(a:Triangle,z:Triangle,need:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let ends=|p:Triangle|[(p[0],p[1]),(p[1],p[2]),(p[2],p[0])];
    let ae=ends(a);let ze=ends(z);
    let an=cross(sub(a[1],a[0]),sub(a[2],a[0]));
    let zn=cross(sub(z[1],z[0]),sub(z[2],z[0]));
    for axis in [an,zn]{
        if let Some(v)=project_gap(a,z,axis,need,b,c)?{return Ok(Some(v));}
    }
    for (begin,end) in ae{
        let ad=sub(end,begin);
        // Normal crossed with an in-plane edge also admits two coplanar
        // separated finite triangles without a guessed shared normal axis.
        if let Some(v)=project_gap(a,z,cross(an,ad),need,b,c)?{return Ok(Some(v));}
        for (origin,last) in ze{
            if let Some(v)=project_gap(a,z,cross(ad,sub(last,origin)),need,b,c)?{return Ok(Some(v));}
        }
        for point in z{
            if let Some(v)=project_gap(a,z,segment_axis(point,begin,end),need,b,c)?{return Ok(Some(v));}
        }
    }
    for (begin,end) in ze{
        if let Some(v)=project_gap(a,z,cross(zn,sub(end,begin)),need,b,c)?{return Ok(Some(v));}
        for point in a{
            if let Some(v)=project_gap(a,z,segment_axis(point,begin,end),need,b,c)?{return Ok(Some(v));}
        }
    }
    for p in a{for q in z{
        if let Some(v)=project_gap(a,z,sub(q,p),need,b,c)?{return Ok(Some(v));}
    }}
    Ok(None)
}
impl Bvh{
    pub(crate) fn prove_boundary_clearance(&self,other:&Self,need:f64,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let a=self.root.ok_or("E_EVIDENCE: actual first boundary is empty")?;
        let z=other.root.ok_or("E_EVIDENCE: actual second boundary is empty")?;
        let threshold=Range::exact(need).square();
        if !need.is_finite()||need<=0.||!threshold.defined||threshold.low==0.{
            return Err("E_SCOPE: actual requested positive metric geometry clearance".into());
        }
        b.with_live_scope(|b|{
            // Split just one tree at each step, so a deterministic stack only
            // needs the sum of the two balanced build depths, not pair count.
            b.reserve(32*1024)?;
            let mut stack=[(0usize,0usize);256];stack[0]=(a,z);let mut length=1;
            let (mut cells,mut pairs,mut rejected)=(0usize,0usize,0usize);
            let mut lower=f64::INFINITY;
            while length!=0{
                length-=1;
                *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: actual independent clearance traversal grant")?;
                b.charge(144,c)?;cells+=1;
                let (a,z)=stack[length];let x=&self.nodes[a];let y=&other.nodes[z];
                let box_=box_gap(x.bounds,y.bounds)?;
                if box_>=threshold.high{
                    rejected+=1;
                    let metric=sqrt_range(Range::exact(box_),b,c)?;
                    if !metric.defined{return Err("E_UNIDENTIFIED: actual metric box clearance length".into());}
                    lower=lower.min(metric.low.max(need));
                    continue;
                }
                let partition=match (x.children,y.children){
                    (None,None)=>None,
                    (Some([u,v]),None)=>Some([(u,z),(v,z)]),
                    (None,Some([u,v]))=>Some([(a,u),(a,v)]),
                    (Some([u,v]),Some([q,w]))=>if x.end-x.start>=y.end-y.start{
                        Some([(u,z),(v,z)])}else{Some([(a,q),(a,w)])},
                };
                if let Some(pair)=partition{
                    if length+2>stack.len(){return Err("E_LIMIT: actual two-boundary traversal stack".into());}
                    stack[length..length+2].copy_from_slice(&pair);length+=2;continue;
                }
                for i in x.start..x.end{for j in y.start..y.end{
                    *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: actual independent clearance primitive-pair grant")?;
                    b.charge(64,c)?;pairs+=1;
                    let p=&self.triangles[self.order[i]];let q=&other.triangles[other.order[j]];
                    let box_=box_gap(p.bounds,q.bounds)?;
                    if box_>=threshold.high{
                        let metric=sqrt_range(Range::exact(box_),b,c)?;
                        if !metric.defined{return Err("E_UNIDENTIFIED: actual metric primitive box clearance".into());}
                        lower=lower.min(metric.low.max(need));continue;
                    }
                    let Some(bound)=face_gap(p.points,q.points,need,b,c)?else{
                        return Err(format!("E_EVIDENCE: actual boundary clearance at least {need} m is not established for decoded triangle pair {} and {}",self.order[i],other.order[j]).into());
                    };
                    lower=lower.min(bound);
                }}
            }
            if !lower.is_finite()||lower<need{
                return Err("E_INVARIANT: missing actual independent boundary clearance coverage".into());
            }
            Ok(json!({"requiredDistanceMetres":need,"provedBoundarySeparationLowerMetres":lower,"visitedSupportNodes":cells,
                "boxSeparatedSupportNodes":rejected,"actualLeafPairChecks":pairs,
                "continuousBetweenPoseClaimed":false,"solidContainmentClaimed":false}))
        })
    }
}

#[cfg(test)]
mod authored_fixture{
    use super::*;
    #[test]
    fn coplanar_overlapping_boxes_need_actual_finite_boundary_spacing(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<26);
        let p=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let q=[[1.3,1.3,0.],[2.0,1.3,0.],[1.3,2.0,0.]];
        let first=Bvh::build(1,1,|_|Ok(p),&mut b,&c).unwrap();
        let second=Bvh::build(1,1,|_|Ok(q),&mut b,&c).unwrap();
        let proof=first.prove_boundary_clearance(&second,0.40,&mut 100,&mut b,&c).unwrap();
        let lower=proof["provedBoundarySeparationLowerMetres"].as_f64().unwrap();
        assert!((0.40..=0.425).contains(&lower));
        assert_eq!(proof["actualLeafPairChecks"],1);
        let bad=first.prove_boundary_clearance(&second,0.45,&mut 100,&mut b,&c).unwrap_err();
        assert!(bad.to_string().contains("actual boundary clearance"));
    }
}
