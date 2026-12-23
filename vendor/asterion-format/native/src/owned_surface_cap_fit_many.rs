//! Further actual authorized skin influences are admitted by independent
//! metric excitation and fitted registration envelopes, not a four-slot
//! interchange convenience. Source held-outs enter neither solver.
use super::{Budget,Point,Result};
use crate::owned_mechanics::interval::{positive_definite_enclosure, sqrt_range, Range};
use std::sync::atomic::AtomicBool;

pub(super) struct Measurement{
    pub columns:Vec<[Range;3]>,pub target:Point,pub radius:f64,pub limit:f64,
}
fn centre(v:Range)->f64{v.low*0.5+v.high*0.5}
pub(super) fn direction(m:&[[f64;4];4],p:Point)->[Range;3]{
    std::array::from_fn(|axis|(0..3).fold(Range::exact(m[axis][3]),|a,k|
        a.add(Range::exact(m[axis][k]).mul(Range::exact(p[k])))))
}

fn validate(rows:&[Measurement],weights:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if weights.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){return Ok(None);}
    let partition=weights.iter().fold(Range::exact(-1.),|sum,&v|sum.add(Range::exact(v)));
    let limits=f64::EPSILON*(weights.len() as f64)*4.;
    if !partition.defined||partition.low< -limits||partition.high>limits{return Ok(None);}
    let mut worst=0f64;
    for row in rows{
        b.charge(u64::try_from(weights.len())?.checked_mul(192).ok_or("E_LIMIT: directed actual cap registration residuals")?,c)?;
        let output:[Range;3]=std::array::from_fn(|k|row.columns.iter().zip(weights).fold(Range::exact(-row.target[k]),
            |sum,(a,w)|sum.add(a[k].mul(Range::exact(*w)))));
        let squared=output.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square()));
        if !squared.defined{return Ok(None);}
        let total=sqrt_range(Range::interval(squared.low.max(0.),squared.high),b,c)?.add(Range::exact(row.radius));
        if !total.defined||total.high>row.limit{return Ok(None);}
        worst=worst.max(total.high);
    }
    Ok(Some(worst))
}

fn nominal(mut matrix:Vec<f64>,mut rhs:Vec<f64>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let n=rhs.len();
    for i in 0..n{
        let charge=u64::try_from(n)?.checked_mul(u64::try_from(n)?).and_then(|v|v.checked_mul(48))
            .ok_or("E_LIMIT: actual nominal multi-influence fit factorization")?;
        b.charge(charge,c)?;
        let pivot=(i..n).max_by(|a,z|matrix[*a*n+i].abs().total_cmp(&matrix[*z*n+i].abs())).unwrap_or(i);
        for at in 0..n{matrix.swap(i*n+at,pivot*n+at);}
        rhs.swap(i,pivot);
        let diagonal=matrix[i*n+i];
        if !diagonal.is_finite()||diagonal==0.{return Ok(None);}
        for at in i..n{matrix[i*n+at]/=diagonal;}
        rhs[i]/=diagonal;
        for row in 0..n{
            if row==i{continue;}
            let delta=matrix[row*n+i];
            for at in i..n{let term=matrix[i*n+at];matrix[row*n+at]-=delta*term;}
            let y=rhs[i];rhs[row]-=delta*y;
        }
    }
    Ok(rhs.iter().all(|v|v.is_finite()).then_some(rhs))
}

pub(super) fn solve(rows:&[Measurement],dimension:usize,sweeps:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,f64)>{
    let n=dimension.checked_sub(1).ok_or("E_EVIDENCE: actual cap-weight affine domain")?;
    let observable=rows.len().checked_mul(3).ok_or("E_LIMIT: actual independent pose excitation extent")?;
    if n==0||n>observable||sweeps==0||rows.iter().any(|r|r.columns.len()!=dimension){
        return Err("E_UNIDENTIFIED: actual registered poses do not span every admitted cap influence".into());
    }
    let valid=b.with_live_scope(|b|->Result<(Vec<f64>,f64)>{
        let cells=n.checked_mul(n).ok_or("E_LIMIT: actual multi-influence cap Gram domain")?;
        b.reserve(u64::try_from(cells)?.checked_mul(64).and_then(|v|v.checked_add(u64::try_from(dimension).ok()?.checked_mul(768)?))
            .ok_or("E_LIMIT: actual cap fit and independent rank workspace")?)?;
        let mut gram=vec![Range::exact(0.);cells];
        let mut diff=vec![Range::exact(0.);n];
        let mut right=vec![0.;n];
        for row in rows{for k in 0..3{
            b.charge(u64::try_from(cells)?.checked_mul(64).ok_or("E_LIMIT: actual directed cap decomposition")?,c)?;
            for i in 0..n{diff[i]=row.columns[i+1][k].sub(row.columns[0][k]);}
            let target=row.target[k]-centre(row.columns[0][k]);
            for i in 0..n{
                right[i]+=centre(diff[i])*target;
                for j in 0..=i{
                    let cell=gram[i*n+j].add(if i==j{diff[i].square()}else{diff[i].mul(diff[j])});
                    gram[i*n+j]=cell;gram[j*n+i]=cell;
                }
            }
        }}
        let approx=gram.iter().copied().map(centre).collect::<Vec<_>>();
        if !positive_definite_enclosure(&mut gram,n,b,c)?{
            return Err("E_UNIDENTIFIED: independently measured cap influences lack a directed full-rank certificate".into());
        }
        let allowed=(0..dimension).collect::<Vec<_>>();
        let mut w=vec![1./dimension as f64;dimension];
        let mut leverage=vec![0.;dimension];
        let mut next=vec![0.;dimension];
        let mut candidate=vec![0.;dimension];
        if let Some(weight)=nominal(approx,right,b,c)?{
            candidate[1..].copy_from_slice(&weight);
            candidate[0]=1.-weight.iter().sum::<f64>();
            crate::owned_skin::simplex(&candidate,&allowed,&mut w,b,c)?;
        }
        for _ in 0..sweeps{
            if let Some(error)=validate(rows,&w,b,c)?{return Ok((w,error));}
            let mut moved=false;
            for row in rows{
                let points:Point=std::array::from_fn(|k|row.columns.iter().zip(&w).map(|(x,w)|centre(x[k])*w).sum());
                let d:Point=std::array::from_fn(|k|points[k]-row.target[k]);
                let distance=d[0].hypot(d[1]).hypot(d[2]);
                let envelope=points.iter().chain(&row.target).map(|x|x.abs()).fold(1.,f64::max);
                let safe=row.limit-row.radius-128.*f64::EPSILON*envelope*dimension as f64;
                b.charge(u64::try_from(dimension)?.checked_mul(204).ok_or("E_LIMIT: actual cap feasibility iteration")?,c)?;
                if !distance.is_finite()||safe<=0.{return Err("E_EVIDENCE: missing positive independent measured cap fit allowance".into());}
                if distance<=safe{continue;}
                for (i,column) in row.columns.iter().enumerate(){
                    leverage[i]=(0..3).map(|k|(centre(column[k])-centre(row.columns[0][k]))*(d[k]/distance)).sum();
                }
                let mean=leverage.iter().sum::<f64>()/dimension as f64;
                for value in &mut leverage{*value-=mean;}
                let scale=leverage.iter().map(|x|x*x).sum::<f64>();
                if !scale.is_finite()||scale<=0.{break;}
                let update=(distance-safe)/scale;
                for i in 0..dimension{candidate[i]=w[i]-update*leverage[i];}
                crate::owned_skin::simplex(&candidate,&allowed,&mut next,b,c)?;
                moved|=w!=next;std::mem::swap(&mut w,&mut next);
            }
            if !moved{break;}
        }
        if let Some(error)=validate(rows,&w,b,c)?{return Ok((w,error));}
        Err("E_UNIDENTIFIED: admitted multi-influence cap fit did not resolve within the actual measured envelopes".into())
    })?;
    b.reserve(u64::try_from(valid.0.capacity())?.checked_mul(8).ok_or("E_LIMIT: retained measured cap weight vector")?)?;
    Ok(valid)
}

#[cfg(test)]
mod future_measured_wide_cap_fit{
    use super::*;
    #[test]
    fn actual_six_influences_are_recovered_and_a_missing_excitation_is_rejected()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let expected=[0.125,0.125,0.25,0.125,0.25,0.125];
        let build=|points:[Point;6],target:Point|Measurement{
            columns:points.map(|v|v.map(Range::exact)).to_vec(),target,radius:1e-9,limit:1e-7,
        };
        let mut fit=vec![
            build([[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.,0.,0.],[0.,0.,0.]], [0.125,0.25,0.125]),
            build([[0.,0.,0.],[0.,0.,0.],[0.,0.,0.],[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]], [0.25,0.125,0.]),
        ];
        let (actual,error)=solve(&fit,6,32,&mut b,&c)?;
        assert!(actual.iter().zip(expected).all(|(a,z)| (a-z).abs()<2e-7));
        assert!(error<1e-7);
        // Original second metric capture no longer resolves influence 5.
        fit[1].columns[5]=[Range::exact(0.);3];
        assert!(solve(&fit,6,32,&mut b,&c).is_err());
        Ok(())
    }
}
