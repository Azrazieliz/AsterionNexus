//! Bounded row-space minimum-norm projection for ordinary pure native algebra.
//! The caller supplies coefficients and RHS in the same declared units. Its
//! rank/consistency statements are numerical under the signed tolerances, not
//! claims about a larger physical system or exact symbolic inconsistency.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

const MAX_ROWS:usize=8;
const MAX_AXES:usize=12;
struct Row{axis:Vec<f64>,combination:Vec<f64>,rhs:f64,ordinal:usize}
pub(super) struct Scope{rows:usize,axes:usize,pub(super) memory:u64,pub(super) work:u64}

pub(super) fn scope(rows:&Value,right:&Value,rank:f64,residual:f64)->Result<Scope>{
    if !rank.is_finite()||!(1e-14..=1e-3).contains(&rank)||!residual.is_finite()||!(0.0..=1.0).contains(&residual){
        return Err("E_TYPE: finite guarded row projection tolerances".into());
    }
    let table=rows.as_array().filter(|v|!v.is_empty()&&v.len()<=MAX_ROWS)
        .ok_or("E_LIMIT: bounded row projection relation count")?;
    let axes=table[0].as_array().filter(|v|!v.is_empty()&&v.len()<=MAX_AXES)
        .ok_or("E_LIMIT: bounded row projection axis count")?.len();
    if table.iter().any(|row|row.as_array().is_none_or(|v|v.len()!=axes))||
        right.as_array().is_none_or(|v|v.len()!=table.len()){
        return Err("E_TYPE: complete matched row projection axes and right-hand scope".into());
    }
    let r=u64::try_from(table.len())?;let n=u64::try_from(axes)?;
    let memory=r.checked_mul(n+r).and_then(|v|v.checked_mul(96)).and_then(|v|v.checked_add(32768))
        .ok_or("E_LIMIT: bounded row projection workspace")?;
    let work=r.checked_mul(r).and_then(|v|v.checked_mul(n+r)).and_then(|v|v.checked_mul(160))
        .and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: guarded row projection work")?;
    Ok(Scope{rows:table.len(),axes,memory,work})
}
fn finite(value:f64)->Result<f64>{
    if !value.is_finite(){return Err("E_NUMERIC: non-finite row projection operation".into());}Ok(value)
}
fn norm(values:&[f64])->Result<f64>{
    finite(values.iter().fold(0.0f64,|acc,value|acc.hypot(*value)))
}
fn dot(a:&[f64],z:&[f64])->Result<f64>{
    finite(a.iter().zip(z).fold(0.0f64,|acc,(a,z)|a.mul_add(*z,acc)))
}
fn remove(row:&mut Row,normalized:&Row)->Result<()> {
    for _ in 0..2{
        let scale=dot(&row.axis,&normalized.axis)?;
        for (x,q) in row.axis.iter_mut().zip(&normalized.axis){*x=finite((-scale).mul_add(*q,*x))?;}
        for (x,q) in row.combination.iter_mut().zip(&normalized.combination){*x=finite((-scale).mul_add(*q,*x))?;}
        row.rhs=finite((-scale).mul_add(normalized.rhs,row.rhs))?;
    }
    Ok(())
}
pub(super) fn project(rows:&Value,right:&Value,rank_tol:f64,residual_tol:f64,s:&Scope,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let mut work=Vec::with_capacity(s.rows);
    let mut extent=0.0f64;
    let mut max_rhs=0.0f64;
    for i in 0..s.rows{
        b.check()?;
        let axis=(0..s.axes).map(|j|super::numeric(&rows[i][j])).collect::<Result<Vec<_>>>()?;
        let rhs=super::numeric(&right[i])?;
        extent=extent.max(norm(&axis)?);max_rhs=max_rhs.max(rhs.abs());
        let mut combination=vec![0.0;s.rows];combination[i]=1.0;
        work.push(Row{axis,combination,rhs,ordinal:i});
    }
    let cutoff=finite(extent*rank_tol)?;
    let bound=finite(residual_tol.max(max_rhs*rank_tol))?;
    let mut rank=0usize;
    while rank<s.rows{
        b.check()?;
        let mut pivot=rank;let mut magnitude=0.0;
        for i in rank..s.rows{
            let value=norm(&work[i].axis)?;
            if value>magnitude||(value==magnitude&&work[i].ordinal<work[pivot].ordinal){
                (pivot,magnitude)=(i,value);
            }
        }
        if magnitude<=cutoff||magnitude==0.0{break;}
        work.swap(rank,pivot);
        let (ready,remaining)=work.split_at_mut(rank+1);
        let q=&mut ready[rank];
        for v in q.axis.iter_mut().chain(q.combination.iter_mut()){*v=finite(*v/magnitude)?;}
        q.rhs=finite(q.rhs/magnitude)?;
        for residual in remaining{b.check()?;remove(residual,q)?;}
        rank+=1;
    }
    for row in &work[rank..]{
        b.check()?;
        let axes=norm(&row.axis)?;
        if row.rhs.abs()>bound{
            return Ok(json!({"state":"unresolved-inconsistent-at-guarded-rank","rank":rank,
                "solution":null,"multipliers":null,"witness":{"sourceRow":row.ordinal,
                    "rowCombination":row.combination,"combinedResidualRowNorm":axes,"combinedRightHand":row.rhs,
                    "rankTolerance":rank_tol,"absoluteResidualTolerance":bound,"numericalOnly":true}}));
        }
    }
    let mut solution=vec![0.0;s.axes];
    let mut dual=vec![0.0;s.rows];
    for q in &work[..rank]{
        b.check()?;
        for (x,v) in solution.iter_mut().zip(&q.axis){*x=finite(q.rhs.mul_add(*v,*x))?;}
        for (x,v) in dual.iter_mut().zip(&q.combination){*x=finite(q.rhs.mul_add(*v,*x))?;}
    }
    // Reopen the original coefficient rows instead of validating against
    // reduced equations, which could conceal an unstable rank decision.
    let mut maximum_residual=0.0f64;
    for i in 0..s.rows{
        b.check()?;
        let mut error=-super::numeric(&right[i])?;
        for (j,&x) in solution.iter().enumerate(){error=super::numeric(&rows[i][j])?.mul_add(x,error);}
        maximum_residual=maximum_residual.max(finite(error)?.abs());
    }
    if maximum_residual>bound{
        return Ok(json!({"state":"unresolved-original-equation-residual","rank":rank,
            "solution":null,"multipliers":null,"witness":{"maximumResidual":maximum_residual,
                "absoluteResidualTolerance":bound,"numericalOnly":true}}));
    }
    Ok(json!({"state":"solved","rank":rank,"redundant":rank<s.rows,
        "solution":solution,"multipliers":dual,"maximumResidual":maximum_residual,
        "absoluteResidualTolerance":bound,"rankTolerance":rank_tol}))
}

fn adjacent(value:f64,up:bool)->Option<f64>{
    if !value.is_finite(){return None;}
    if value==0.{return Some(f64::from_bits(if up{1}else{(1u64<<63)|1}));}
    let bits=value.to_bits();
    let shifted=f64::from_bits(if (value>0.)==up{bits+1}else{bits-1});
    shifted.is_finite().then_some(shifted)
}
fn gram_interval(left:&[f64],right:&[f64])->Option<(f64,f64)>{
    let (mut lo,mut hi)=(0.0,0.0);
    for (a,z) in left.iter().zip(right){
        let product=a*z;
        lo=adjacent(lo+adjacent(product,false)?,false)?;
        hi=adjacent(hi+adjacent(product,true)?,true)?;
    }
    Some((lo,hi))
}
fn guard(mat:&[Vec<f64>],b:&Budget<'_>)->Result<Option<(f64,f64)>>{
    // All row Gram products and off-diagonal magnitudes are enclosed before
    // comparison. Gershgorin's bounds on an actual symmetric Gram operator
    // are sufficient, not necessary: inconclusive rows always use the rank
    // revealing direct path instead of manufacturing a safe pivot.
    let mut lower=f64::INFINITY;let mut upper=0.0f64;
    for (i,row) in mat.iter().enumerate(){
        b.check()?;
        let Some((lo,hi))=gram_interval(row,row)else{return Ok(None);};
        let mut radius=0.0;
        for (j,other) in mat.iter().enumerate(){
            if i==j{continue;}
            let Some((a,z))=gram_interval(row,other)else{return Ok(None);};
            let Some(r)=adjacent(radius+a.abs().max(z.abs()),true)else{return Ok(None);};
            radius=r;
        }
        let Some(lo)=adjacent(lo-radius,false)else{return Ok(None);};
        let Some(hi)=adjacent(hi+radius,true)else{return Ok(None);};
        lower=lower.min(lo);upper=upper.max(hi);
    }
    let Some(required)=adjacent(upper*1e-3,true)else{return Ok(None);};
    Ok((lower>required&&required>0.).then_some((lower,upper)))
}
pub(super) fn adaptive_workspace(s:&Scope)->Result<(u64,u64)>{
    let r=u64::try_from(s.rows)?;let n=u64::try_from(s.axes)?;
    let memory=r.checked_mul(n+r).and_then(|v|v.checked_mul(96)).and_then(|v|v.checked_add(8192))
        .ok_or("E_LIMIT: guarded Schur working memory")?;
    let work=r.checked_mul(r).and_then(|v|v.checked_mul(n+r)).and_then(|v|v.checked_mul(96))
        .ok_or("E_LIMIT: guarded Schur working count")?;
    Ok((memory,work))
}
fn guarded_schur(rows:&Value,right:&Value,rank_tol:f64,residual_tol:f64,s:&Scope,b:&mut Budget<'_>)->Result<Option<Value>>{
    use super::numeric as real;
    let r=s.rows;
    let mat=(0..r).map(|i|(0..s.axes).map(|j|real(&rows[i][j])).collect::<Result<Vec<_>>>()).collect::<Result<Vec<_>>>()?;
    let Some((lower,upper))=guard(&mat,b)?else{return Ok(None);};
    let mut l=vec![0.0f64;r*r];
    for i in 0..r{
        b.check()?;
        for j in 0..=i{
            let mut z=dot(&mat[i],&mat[j])?;
            for k in 0..j{z=(-l[i*r+k]).mul_add(l[j*r+k],z);}
            let next=if i==j{if z<=0.{return Ok(None);}z.sqrt()}else{z/l[j*r+j]};
            if !next.is_finite(){return Ok(None);}
            l[i*r+j]=next;
        }
    }
    let mut lambda=(0..r).map(|i|real(&right[i])).collect::<Result<Vec<_>>>()?;
    let max_right=lambda.iter().fold(0.0f64,|acc,value|acc.max(value.abs()));
    for i in 0..r{
        b.check()?;
        let mut value=lambda[i];for j in 0..i{value=(-l[i*r+j]).mul_add(lambda[j],value);}
        value/=l[i*r+i];if !value.is_finite(){return Ok(None);}lambda[i]=value;
    }
    for i in (0..r).rev(){
        b.check()?;
        let mut value=lambda[i];for j in i+1..r{value=(-l[j*r+i]).mul_add(lambda[j],value);}
        value/=l[i*r+i];if !value.is_finite(){return Ok(None);}lambda[i]=value;
    }
    let mut answer=vec![0.0f64;s.axes];
    for (i,row) in mat.iter().enumerate(){
        for (slot,coefficient) in answer.iter_mut().zip(row){
            *slot=coefficient.mul_add(lambda[i],*slot);if !slot.is_finite(){return Ok(None);}
        }
    }
    let mut maximum=0.0f64;
    let tolerance=finite(residual_tol.max(max_right*rank_tol))?;
    for (i,row) in mat.iter().enumerate(){
        b.check()?;
        let delta=dot(row,&answer)?-real(&right[i])?;
        if !delta.is_finite()||delta.abs()>tolerance{return Ok(None);}
        maximum=maximum.max(delta.abs());
    }
    Ok(Some(json!({"state":"solved","rank":r,"redundant":false,"solution":answer,"multipliers":lambda,
        "branch":"guarded-schur-cholesky","maximumResidual":maximum,"absoluteResidualTolerance":tolerance,
        "rankTolerance":rank_tol,"conditionWitness":{"gramEigenLower":lower,"gramEigenUpper":upper,
            "minimumGramReciprocalCondition":1e-3,"method":"outward-gershgorin"}})))
}
pub(super) fn project_policy(rows:&Value,right:&Value,rank_tol:f64,residual_tol:f64,s:&Scope,b:&mut Budget<'_>,adaptive:bool)->Result<Value>{
    if adaptive{
        if let Some(result)=guarded_schur(rows,right,rank_tol,residual_tol,s,b)?{return Ok(result);}
    }
    let mut result=project(rows,right,rank_tol,residual_tol,s,b)?;
    result["branch"]=json!("rank-aware-row-basis");
    Ok(result)
}
pub(super) fn dense_workspace(weights:&Value,s:&Scope)->Result<(u64,u64)>{
    if weights.as_array().is_none_or(|rows|rows.len()!=s.axes||
        rows.iter().any(|row|row.as_array().is_none_or(|v|v.len()!=s.axes))){
        return Err("E_TYPE: exact dense projection weight axes".into());
    }
    let n=u64::try_from(s.axes)?;let r=u64::try_from(s.rows)?;
    let memory=n.checked_mul(n+r).and_then(|v|v.checked_mul(96)).and_then(|v|v.checked_add(8192))
        .ok_or("E_LIMIT: dense affine factorization memory")?;
    let work=n.checked_mul(n).and_then(|v|v.checked_mul(n+r)).and_then(|v|v.checked_mul(96))
        .ok_or("E_LIMIT: dense affine factorization work")?;
    Ok((memory,work))
}
#[cfg(test)]
fn project_weighted(rows:&Value,right:&Value,weights:&Value,rank_tol:f64,residual_tol:f64,
    s:&Scope,b:&mut Budget<'_>)->Result<Value>{
    project_weighted_policy(rows,right,weights,rank_tol,residual_tol,s,b,false)
}
pub(super) fn project_weighted_policy(rows:&Value,right:&Value,weights:&Value,rank_tol:f64,residual_tol:f64,
    s:&Scope,b:&mut Budget<'_>,adaptive:bool)->Result<Value>{
    use super::numeric as real;
    dense_workspace(weights,s)?;
    let n=s.axes;
    let mut lower=vec![0.0f64;n*n];
    let mut diagonal_scale=0.0f64;
    for i in 0..n{b.check()?;diagonal_scale=diagonal_scale.max(real(&weights[i][i])?.abs());}
    for i in 0..n{
        b.check()?;
        for j in 0..=i{
            let mut coefficient=real(&weights[i][j])?;
            if coefficient!=real(&weights[j][i])?{
                return Ok(json!({"state":"unresolved-weight-not-symmetric","solution":null,"multipliers":null,
                    "witness":{"row":i,"column":j,"numericalOnly":true}}));
            }
            for k in 0..j{coefficient=finite((-lower[i*n+k]).mul_add(lower[j*n+k],coefficient))?;}
            if i==j{
                if coefficient<=0.||coefficient<=diagonal_scale*1e-13{
                    return Ok(json!({"state":"unresolved-positive-weight-pivot","solution":null,"multipliers":null,
                        "witness":{"axis":i,"pivot":coefficient,"diagonalScale":diagonal_scale,"numericalOnly":true}}));
                }
                lower[i*n+j]=finite(coefficient.sqrt())?;
            }else{lower[i*n+j]=finite(coefficient/lower[j*n+j])?;}
        }
    }
    // W = L Lᵀ. The whitened row z satisfies L z = A_iᵀ,
    // so the existing Euclidean row projection acts on A L⁻ᵀ.
    let mut transformed=Vec::with_capacity(s.rows);
    for i in 0..s.rows{
        b.check()?;
        let mut row=vec![0.0f64;n];
        for j in 0..n{
            let mut cell=real(&rows[i][j])?;
            for k in 0..j{cell=(-lower[j*n+k]).mul_add(row[k],cell);}
            row[j]=finite(cell/lower[j*n+j])?;
        }
        transformed.push(row);
    }
    let mut result=project_policy(&json!(transformed),right,rank_tol,residual_tol,s,b,adaptive)?;
    if result["state"]!="solved"{return Ok(result);}
    let mut correction=(0..n).map(|j|real(&result["solution"][j])).collect::<Result<Vec<_>>>()?;
    for j in (0..n).rev(){
        b.check()?;
        let mut cell=correction[j];
        for k in j+1..n{cell=(-lower[k*n+j]).mul_add(correction[k],cell);}
        correction[j]=finite(cell/lower[j*n+j])?;
    }
    let mut maximum=0.0f64;
    for i in 0..s.rows{
        b.check()?;
        let mut error=-real(&right[i])?;
        for (j,&x) in correction.iter().enumerate(){error=real(&rows[i][j])?.mul_add(x,error);}
        maximum=maximum.max(finite(error)?.abs());
    }
    let bound=real(&result["absoluteResidualTolerance"])?;
    if maximum>bound{
        return Ok(json!({"state":"unresolved-original-equation-residual","rank":result["rank"],
            "solution":null,"multipliers":null,"witness":{"maximumResidual":maximum,"absoluteResidualTolerance":bound,"numericalOnly":true}}));
    }
    result["solution"]=json!(correction);
    result["maximumResidual"]=json!(maximum);
    result["weightMode"]=json!("dense-whitened-direct-rank");
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn guarded_adjacent_rank_fixture_uses_the_stable_direct_fallback(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let rows=json!([[1.0,0.0],[0.0,2.0]]);let rhs=json!([0.1,0.2]);
        let s=scope(&rows,&rhs,1e-10,1e-12).unwrap();
        let fast=project_policy(&rows,&rhs,1e-10,1e-12,&s,&mut budget,true).unwrap();
        assert_eq!(fast["branch"],"guarded-schur-cholesky");
        assert_eq!(fast["conditionWitness"]["method"],"outward-gershgorin");
        let near=json!([[1.0,-1.0],[1.0,-0.99999999]]);let small=json!([0.0,1e-9]);
        let retained=project_policy(&near,&small,1e-10,1e-12,&s,&mut budget,true).unwrap();
        assert_eq!(retained["state"],"solved");
        assert_eq!(retained["branch"],"rank-aware-row-basis");
        assert!((retained["solution"][0].as_f64().unwrap()-0.1).abs()<1e-4);
        assert!((retained["solution"][1].as_f64().unwrap()-0.1).abs()<1e-4);
    }

    #[test]
    fn correlated_weight_metric_changes_the_minimum_norm_correction(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let rows=json!([[1.0,-1.0]]);let rhs=json!([0.01]);let weights=json!([[4.,1.],[1.,2.]]);
        let s=scope(&rows,&rhs,1e-10,1e-12).unwrap();
        let measured=project_weighted(&rows,&rhs,&weights,1e-10,1e-12,&s,&mut budget).unwrap();
        assert_eq!(measured["state"],"solved");
        assert!((measured["solution"][0].as_f64().unwrap()-0.00375).abs()<1e-12);
        assert!((measured["solution"][1].as_f64().unwrap()+0.00625).abs()<1e-12);
        assert_eq!(project_weighted(&rows,&rhs,&json!([[1.,2.],[2.,1.]]),1e-10,1e-12,&s,&mut budget).unwrap()["state"],
            "unresolved-positive-weight-pivot");
    }

    #[test]
    fn exact_redundant_rows_reopen_and_conflicting_rows_are_not_fitted(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let rows=json!([[1.0,-1.0],[2.0,-2.0]]);
        let mut rhs=json!([0.01,0.02]);
        let s=scope(&rows,&rhs,1e-10,1e-12).unwrap();
        let same=project(&rows,&rhs,1e-10,1e-12,&s,&mut budget).unwrap();
        assert_eq!(same["state"],"solved");
        assert_eq!(same["rank"],1);
        assert!(same["maximumResidual"].as_f64().unwrap()<=1e-12);
        rhs[1]=json!(0.021);
        let conflict=project(&rows,&rhs,1e-10,1e-12,&s,&mut budget).unwrap();
        assert_eq!(conflict["state"],"unresolved-inconsistent-at-guarded-rank");
        assert_eq!(conflict["solution"],Value::Null);
        assert!(conflict["witness"]["combinedRightHand"].as_f64().unwrap().abs()>1e-5);
    }
}
