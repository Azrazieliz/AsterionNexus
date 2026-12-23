//! Bounded deterministic candidate solve for simultaneous frictionless
//! normal impulses. The caller independently observes momentum and
//! restitution on the actual resulting state before publication.
use super::{bytes,Budget,Result};
use std::sync::atomic::AtomicBool;

pub(super) fn solve(matrix:&[f64],demand:&[f64],tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let n=demand.len();
    if !(1..=8).contains(&n)||matrix.len()!=n*n||matrix.iter().chain(demand).any(|v|!v.is_finite())
        ||!tolerance.is_finite()||tolerance<=0.{
        return Err("E_TYPE: actual bounded simultaneous contact impulse data".into());
    }
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        b.reserve(8192)?;
        let mut candidate=None::<Vec<f64>>;
        for mask in 1usize..(1<<n){
            b.charge(96,c)?;
            let active=(0..n).filter(|i|mask&(1usize<<*i)!=0).collect::<Vec<_>>();
            let m=active.len();
            let mut rows=[[0.;9];8];
            let mut scale=0f64;
            for (i,&one) in active.iter().enumerate(){
                rows[i][8]=demand[one];
                for (j,&two) in active.iter().enumerate(){
                    b.charge(4,c)?;
                    rows[i][j]=matrix[one*n+two];
                    scale=scale.max(rows[i][j].abs());
                }
            }
            if scale<=0.{continue;}
            let mut full_rank=true;
            for k in 0..m{
                b.charge(96,c)?;
                let pivot=(k..m).max_by(|a,z|rows[*a][k].abs().total_cmp(&rows[*z][k].abs())).unwrap_or(k);
                if rows[pivot][k].abs()<=scale*1e-12{full_rank=false;break;}
                rows.swap(k,pivot);
                let d=rows[k][k];for j in 0..9{rows[k][j]/=d;}
                let pivot_row=rows[k];
                for i in 0..m{
                    if i==k{continue;}
                    let factor=rows[i][k];for j in 0..9{rows[i][j]-=factor*pivot_row[j];}
                }
            }
            if !full_rank{continue;}
            let mut load=vec![0.;n];
            for (i,&slot) in active.iter().enumerate(){load[slot]=rows[i][8];}
            if load.iter().any(|v|!v.is_finite()||*v<0.){continue;}
            let mut admissible=true;
            for i in 0..n{
                b.charge(32,c)?;
                let residual=(0..n).map(|j|matrix[i*n+j]*load[j]).sum::<f64>()-demand[i];
                if !residual.is_finite()||residual< -tolerance||load[i]>0.&&residual.abs()>tolerance{admissible=false;break;}
            }
            if !admissible{continue;}
            if let Some(prior)=&candidate{
                if prior.iter().zip(load).any(|(a,z)|(a-z).abs()>1e-10*(1.+a.abs().max(z.abs()))){
                    return Err("E_UNIDENTIFIED: simultaneous normal impulses are not uniquely resolved by the admitted active sets".into());
                }
            }else{candidate=Some(load);}
        }
        candidate.ok_or_else(||"E_EVIDENCE: no admissible simultaneously resolved normal impulse set".into())
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(bytes(value.capacity(),8)?)?;}
    result
}

fn symmetric_entry(matrix:&[f64],n:usize,i:usize,j:usize)->super::interval::Range{
    use super::interval::Range;
    let a=matrix[i*n+j];let z=matrix[j*n+i];
    if a==z{Range::exact(a)}else{Range::exact(a).mul(Range::exact(0.5)).add(Range::exact(z).mul(Range::exact(0.5)))}
}

/// Verify positive definiteness of the actual matrix's symmetric part.
/// This establishes uniqueness of an exact complementarity solution where
/// it exists; it does not itself accept the numerically proposed impulses.
pub(super) fn strongly_monotone(matrix:&[f64],n:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    use super::interval::Range;
    let mut dominant=true;
    for i in 0..n{
        let mut radius=Range::exact(0.);
        for j in 0..n{
            b.charge(32,c)?;
            if i==j{continue;}
            let bound=symmetric_entry(matrix,n,i,j);
            if !bound.defined{return Ok(false);}
            radius=radius.add(Range::exact(bound.low.abs().max(bound.high.abs())));
        }
        dominant&=radius.defined&&matrix[i*n+i]>radius.high;
    }
    if dominant{return Ok(true);}
    b.with_live_scope(|b|{
        let cells=n.checked_mul(n).ok_or("E_LIMIT: actual coupled normal pivot order")?;
        b.reserve(bytes(cells,std::mem::size_of::<Range>())?)?;
        let mut schur=Vec::new();schur.try_reserve_exact(cells)?;
        for i in 0..n{for j in 0..n{b.charge(32,c)?;schur.push(symmetric_entry(matrix,n,i,j));}}
        super::interval::positive_definite_enclosure(&mut schur,n,b,c)
    })
}

pub(super) fn solve_admitted(matrix:&[f64],demand:&[f64],tolerance:f64,iterations:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    use super::interval::Range;
    let n=demand.len();
    if n<=8{return solve(matrix,demand,tolerance,b,c);}
    if iterations==0||matrix.len()!=n.checked_mul(n).ok_or("E_LIMIT: actual coupled impact matrix")?
        ||tolerance<=0.||!tolerance.is_finite(){
        return Err("E_TYPE: complete admitted large simultaneous impact system".into());
    }
    for values in matrix.chunks(1024){
        b.charge(u64::try_from(values.len())?,c)?;
        if values.iter().any(|v|!v.is_finite()){return Err("E_TYPE: actual finite coupled normal matrix".into());}
    }
    b.charge(u64::try_from(n)?,c)?;
    if demand.iter().any(|v|!v.is_finite()){return Err("E_TYPE: actual finite coupled normal demand".into());}
    let result=b.with_live_scope(|b|->Result<Vec<f64>>{
        if !strongly_monotone(matrix,n,b,c)?{
            return Err("E_UNIDENTIFIED: large simultaneous contact loads lack a directed uniqueness certificate".into());
        }
        b.reserve(bytes(n,64)?)?;
        let mut loads=vec![0.;n];
        for _ in 0..iterations{
            for i in 0..n{
                let mut other=0.;
                b.charge(u64::try_from(n)?.checked_mul(12).ok_or("E_LIMIT: numerical coupled impact sweep")?,c)?;
                for j in 0..n{if j!=i{other+=matrix[i*n+j]*loads[j];}}
                let proposed=(demand[i]-other)/matrix[i*n+i];
                if !proposed.is_finite(){return Err("E_NUMERIC: unresolved projected coupled normal load".into());}
                loads[i]=proposed.max(0.);
            }
            // Do not accept a small iterate change. Independently enclose
            // every residual on the actual matrix and authored tolerance.
            let mut ok=true;
            for i in 0..n{
                b.charge(u64::try_from(n)?.checked_mul(64).ok_or("E_LIMIT: directed coupled impact residual work")?,c)?;
                let mut residual=Range::exact(-demand[i]);
                for j in 0..n{residual=residual.add(Range::exact(matrix[i*n+j]).mul(Range::exact(loads[j])));}
                ok&=residual.defined&&residual.low>=-tolerance&&
                    (loads[i]==0.||residual.high<=tolerance);
            }
            if ok{return Ok(loads);}
        }
        Err("E_UNIDENTIFIED: simultaneous normal impact did not certify within its signed sweep grant".into())
    })?;
    b.reserve(bytes(result.capacity(),8)?)?;
    Ok(result)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn coupled_nonorthogonal_normals_do_not_use_independent_pairwise_bounces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let full=solve(&[2.,1.,1.,2.],&[3.,3.],1e-10,&mut b,&c).unwrap();
        assert_eq!(full,vec![1.,1.]);
        let partial=solve(&[2.,1.,1.,2.],&[3.,1.],1e-10,&mut b,&c).unwrap();
        assert_eq!(partial,vec![1.5,0.]);
        assert!(solve(&[1.,1.,1.,1.],&[1.,1.],1e-10,&mut b,&c).is_err());
    }
    #[test]
    fn more_than_eight_nonorthogonal_normal_loads_resolve_without_enumerating_partitions()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let n=12usize;
        let mut tridiagonal=vec![0.;n*n];
        for i in 0..n{
            tridiagonal[i*n+i]=4.;
            if i>=1{tridiagonal[i*n+i-1]=1.;}
            if i+1<n{tridiagonal[i*n+i+1]=1.;}
        }
        let expected=(0..n).map(|i|if i%2==0{1.}else{0.}).collect::<Vec<_>>();
        let rhs=(0..n).map(|i|if i%2==0{4.}else if i+1==n{0.}else{1.}).collect::<Vec<_>>();
        assert_eq!(solve_admitted(&tridiagonal,&rhs,1e-10,32,&mut b,&c)?,expected);
        // I + all-ones is strictly positive although every row fails
        // diagonal dominance. Its only all-positive analytic load is 1.
        let mut coupled=vec![1.;n*n];
        for i in 0..n{coupled[i*n+i]=2.;}
        let result=solve_admitted(&coupled,&vec![(n+1)as f64;n],1e-9,4096,&mut b,&c)?;
        assert!(result.iter().all(|v|(v-1.).abs()<1e-8));
        assert!(solve_admitted(&vec![1.;n*n],&vec![1.;n],1e-9,4096,&mut b,&c).is_err());
        assert!(solve_admitted(&coupled,&vec![(n+1)as f64;n],1e-9,1,&mut b,&c).is_err());
        Ok(())
    }

}
