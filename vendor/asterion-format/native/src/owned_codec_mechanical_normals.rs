//! Independent angular enclosure of decoded conventional world-surface
//! normals against the continuous area-weighted native geometric normal.
use super::{Budget,Result};
use crate::owned_mechanics::interval::Range;
use std::sync::atomic::AtomicBool;

pub(super) type V=[Range;3];
const ZERO:Range=Range{low:0.,high:0.,defined:true};
const N:usize=10;

fn sub(a:V,z:V)->V{std::array::from_fn(|k|a[k].sub(z[k]))}
fn cross(a:V,z:V)->V{[a[1].mul(z[2]).sub(a[2].mul(z[1])),a[2].mul(z[0]).sub(a[0].mul(z[2])),a[0].mul(z[1]).sub(a[1].mul(z[0]))]}
fn dot(a:V,z:V)->Range{(0..3).fold(ZERO,|sum,k|sum.add(a[k].mul(z[k])))}
fn choose(n:usize,k:usize)->usize{(0..k).fold(1,|a,i|a*(n-i)/(i+1))}
fn coefficient(n:usize,i:usize,m:usize,j:usize)->Range{
    Range::exact((choose(n,i)*choose(m,j))as f64).div(Range::exact(choose(n+m,i+j)as f64))
}
fn indexed(states:&serde_json::Value,field:&str,axes:[usize;3])->Result<V>{
    let values=super::row(&states[field])?;let mut output=[ZERO;3];
    for (i,key) in axes.into_iter().enumerate(){
        output[i]=Range::exact(super::number(values.get(key).ok_or("E_SHAPE: actual native normal path coordinate")?)?);
    }
    Ok(output)
}
fn controls(start:&serde_json::Value,end:&serde_json::Value,axes:[usize;3],dt:f64,cubic:bool)->Result<[V;4]>{
    let first=indexed(start,"coordinates",axes)?;let last=indexed(end,"coordinates",axes)?;
    if !cubic{return Ok([first,last,[ZERO;3],[ZERO;3]]);}
    let right_field=if start.get("outgoingVelocity").is_some(){"outgoingVelocity"}else{"velocity"};
    let left=indexed(start,right_field,axes)?;let right=indexed(end,"velocity",axes)?;
    let dt=Range::exact(dt).div(Range::exact(3.));
    Ok([first,std::array::from_fn(|k|first[k].add(left[k].mul(dt))),
        std::array::from_fn(|k|last[k].sub(right[k].mul(dt))),last])
}
type Alignment=[Range;N];
type Difference=[V;N];

fn split_dot(mut curve:Alignment,degree:usize)->(Alignment,Alignment){
    let mut left=[ZERO;N];let mut right=[ZERO;N];left[0]=curve[0];right[degree]=curve[degree];
    for tier in 1..=degree{
        for i in 0..=degree-tier{curve[i]=curve[i].mul(Range::exact(0.5)).add(curve[i+1].mul(Range::exact(0.5)));}
        left[tier]=curve[0];right[degree-tier]=curve[degree-tier];
    }
    (left,right)
}
fn split_cross(mut curve:Difference,degree:usize)->(Difference,Difference){
    let mut left=[[ZERO;3];N];let mut right=[[ZERO;3];N];left[0]=curve[0];right[degree]=curve[degree];
    for tier in 1..=degree{
        for i in 0..=degree-tier{
            for axis in 0..3{curve[i][axis]=curve[i][axis].mul(Range::exact(0.5)).add(curve[i+1][axis].mul(Range::exact(0.5)));}
        }
        left[tier]=curve[0];right[degree-tier]=curve[degree-tier];
    }
    (left,right)
}
#[derive(Debug,PartialEq)]
enum Orientation{Bound(f64),Unresolved,NotAcute}
fn enclose(positive:Alignment,perpendicular:Difference,degree:usize,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Orientation>{
    b.charge(u64::try_from(degree+1)?.checked_mul(16).ok_or("E_LIMIT: decoded normal curve proof work")?,c)?;
    let bad=|v:Range|v.defined&&v.high<=0.;
    if bad(positive[0])||bad(positive[degree]){return Ok(Orientation::NotAcute);}
    let mut lower=f64::INFINITY;let mut best=f64::NEG_INFINITY;let mut upper=0f64;
    for (alignment,cross) in positive[..=degree].iter().zip(&perpendicular[..=degree]){
        if !alignment.defined||cross.iter().any(|a|!a.defined){return Ok(Orientation::Unresolved);}
        lower=lower.min(alignment.low);best=best.max(alignment.high);
        let one_norm=cross.iter().fold(ZERO,|sum,x|sum.add(Range::exact(x.low.abs().max(x.high.abs()))));
        if !one_norm.defined{return Ok(Orientation::Unresolved);}
        upper=upper.max(one_norm.high);
    }
    if best<=0.{return Ok(Orientation::NotAcute);}
    if lower>0.{
        let ratio=Range::exact(upper).div(Range::exact(lower));
        return Ok(if ratio.defined{Orientation::Bound(ratio.high)}else{Orientation::Unresolved});
    }
    // A nonpositive interior Bernstein coefficient is NOT a witness of a
    // folded or opposing actual surface. After subdivision, however, the
    // shared terminal control is an enclosed value at a real temporal point.
    if depth==0{return Ok(Orientation::Unresolved);}
    b.charge(u64::try_from(degree*degree*12)?,c)?;
    let(left,right)=split_dot(positive,degree);let(a,z)=split_cross(perpendicular,degree);
    if bad(left[degree]){return Ok(Orientation::NotAcute);}
    let left=enclose(left,a,degree,depth-1,b,c)?;
    if left==Orientation::NotAcute{return Ok(left);}
    let right=enclose(right,z,degree,depth-1,b,c)?;
    Ok(match (left,right){
        (_,Orientation::NotAcute)=>Orientation::NotAcute,
        (Orientation::Bound(x),Orientation::Bound(y))=>Orientation::Bound(x.max(y)),
        _=>Orientation::Unresolved,
    })
}
fn tangent(area:&[V],encoded:&[V],b:&mut Budget,c:&AtomicBool)->Result<Orientation>{
    let mut positive=[ZERO;N];let mut perpendicular=[[ZERO;3];N];
    let d=area.len()-1;let e=encoded.len()-1;
    for (i,&area) in area.iter().enumerate(){for (j,&normal) in encoded.iter().enumerate(){
        b.charge(42,c)?;let k=i+j;let weight=coefficient(d,i,e,j);
        positive[k]=positive[k].add(dot(area,normal).mul(weight));
        let difference=cross(area,normal);
        for axis in 0..3{perpendicular[k][axis]=perpendicular[k][axis].add(difference[axis].mul(weight));}
    }}
    enclose(positive,perpendicular,d+e,5,b,c)
}
pub(super) enum Geometry<'a>{
    Retained{start:&'a serde_json::Value,end:&'a serde_json::Value,duration:f64},
    Reopened{first:&'a [V],last:&'a [V],rates:Option<(&'a [V],&'a [V],Range)>},
}
pub(super) fn observe(part:&serde_json::Value,indices:&[[usize;3]],geometry:Geometry<'_>,
    first:&[V],last:&[V],encoded_rates:Option<(&[V],&[V],Range)>,cubic:bool,b:&mut Budget,c:&AtomicBool)->Result<(Option<f64>,usize,usize)>{
    let n=indices.len();let bytes=u64::try_from(n)?.checked_mul(2048).and_then(|v|v.checked_add(4096))
        .ok_or("E_LIMIT: decoded continuous normal bounds")?;
    if first.len()!=n||last.len()!=n{return Err("E_EXPORT: exact continuous shading key incidence".into());}
    b.reserve(bytes)?;
    let result=(||->Result<_>{
        let degree=if cubic{3}else{1};let area_degree=2*degree;
        let mut path=Vec::new();path.try_reserve_exact(n)?;
        match geometry{
            Geometry::Retained{start,end,duration}=>for axes in indices{
                b.charge(48,c)?;path.push(controls(start,end,*axes,duration,cubic)?);
            },
            Geometry::Reopened{first,last,rates}=>{
                if first.len()!=n||last.len()!=n{return Err("E_EXPORT: exact reopened world position key incidence".into());}
                let scale=if cubic{
                    let (left,right,scale)=rates.ok_or("E_EXPORT: actual decoded world position derivative controls are absent")?;
                    if left.len()!=n||right.len()!=n{return Err("E_EXPORT: exact reopened world position rate incidence".into());}
                    Some((left,right,scale.div(Range::exact(3.))))
                }else{None};
                for i in 0..n{
                    b.charge(48,c)?;
                    path.push(if let Some((left,right,scale))=scale{
                        [first[i],std::array::from_fn(|k|first[i][k].add(left[i][k].mul(scale))),
                            std::array::from_fn(|k|last[i][k].sub(right[i][k].mul(scale))),last[i]]
                    }else{[first[i],last[i],[ZERO;3],[ZERO;3]]});
                }
            },
        }
        let mut area=vec![[[ZERO;3];7];n];
        for face in super::row(&part["triangles"])?{
            let face=super::row(face)?;
            if face.len()!=3{return Err("E_SHAPE: actual normal face topology".into());}
            let ids=[super::index(&face[0])?,super::index(&face[1])?,super::index(&face[2])?];
            if ids.iter().any(|i|*i>=n){return Err("E_SHAPE: actual continuous normal face topology".into());}
            for i in 0..=degree{for j in 0..=degree{
                b.charge(50,c)?;
                let a=sub(path[ids[1]][i],path[ids[0]][i]);let z=sub(path[ids[2]][j],path[ids[0]][j]);
                let candidate=cross(a,z);let weight=coefficient(degree,i,degree,j);
                for id in ids{for axis in 0..3{area[id][i+j][axis]=area[id][i+j][axis].add(candidate[axis].mul(weight));}}
            }}
        }
        let mut upper=0f64;let mut unknown=0usize;let mut non_acute=0usize;
        for i in 0..n{
            let shading=if cubic{
                let (left,right,scale)=encoded_rates.ok_or("E_EXPORT: actual decoded normal derivative controls are absent")?;
                if left.len()!=n||right.len()!=n{return Err("E_EXPORT: actual decoded normal derivative incidence".into());}
                let scale=scale.div(Range::exact(3.));
                [first[i],std::array::from_fn(|k|first[i][k].add(left[i][k].mul(scale))),
                    std::array::from_fn(|k|last[i][k].sub(right[i][k].mul(scale))),last[i]]
            }else{[first[i],last[i],[ZERO;3],[ZERO;3]]};
            match tangent(&area[i][..=area_degree],&shading[..=degree],b,c)?{
                Orientation::Bound(bound)=>upper=upper.max(bound),
                Orientation::Unresolved=>unknown+=1,
                Orientation::NotAcute=>non_acute+=1,
            }
        }
        Ok(((unknown+non_acute<n).then_some(upper),unknown,non_acute))
    })();
    b.release(bytes);result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn small_reopened_positions_can_fold_despite_perfect_normal_keys_and_retained_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let part=serde_json::json!({"triangles":[[0,1,2]]});
        let native=serde_json::json!({"coordinates":[0.,0.,0.,1.,0.,0.,0.,0.0000001,0.],"velocity":[0.,0.,0.,0.,0.,0.,0.,0.,0.]});
        let xyz=[[0,1,2],[3,4,5],[6,7,8]];
        let v=|p:[f64;3]|p.map(Range::exact);
        let positions=[v([0.,0.,0.]),v([1.,0.,0.]),v([0.,0.0000001,0.])];
        let rates_start=[v([0.;3]),v([0.;3]),v([0.,-0.000001,0.])];
        let rates_end=[v([0.;3]),v([0.;3]),v([0.,0.000001,0.])];
        let shade=[v([0.,0.,1.]);3];let zero=[v([0.;3]);3];let clock=Range::exact(1.);
        let normal_rates=Some((zero.as_slice(),zero.as_slice(),clock));
        let retained=observe(&part,&xyz,Geometry::Retained{start:&native,end:&native,duration:1.},
            &shade,&shade,normal_rates,true,&mut b,&c).unwrap();
        let reopened=observe(&part,&xyz,Geometry::Reopened{first:&positions,last:&positions,
            rates:Some((rates_start.as_slice(),rates_end.as_slice(),clock))},&shade,&shade,normal_rates,true,&mut b,&c).unwrap();
        assert_eq!(retained.1,0);
        assert_eq!(reopened,(None,0,3));
    }

    #[test]
    fn coefficient_observer_encloses_the_continuous_angle_without_trusting_safe_endpoints(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let point=|v:[f64;3]|v.map(Range::exact);
        let shading=[point([0.,0.,1.]),point([0.,0.,1.])];
        let flat=[point([0.,0.,1.]),point([0.,0.,2.]),point([0.,0.,1.])];
        assert!(matches!(tangent(&flat,&shading,&mut b,&c).unwrap(),Orientation::Bound(bound) if bound<1e-10));
        let actual=[point([0.,0.,1.]),point([0.,0.,-2.]),point([0.,0.,1.])];
        assert_eq!(tangent(&actual,&shading,&mut b,&c).unwrap(),Orientation::NotAcute);
        let positive_with_loose_controls=[point([0.,0.,1.]),point([0.,0.,-0.1]),point([0.,0.,1.])];
        assert!(matches!(tangent(&positive_with_loose_controls,&shading,&mut b,&c).unwrap(),Orientation::Bound(bound) if bound<1e-10));
    }
}
