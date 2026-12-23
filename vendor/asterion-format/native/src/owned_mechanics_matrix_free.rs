//! Restarted, bounded Newton--Krylov correction of the *actual* native
//! periodic residual. No full phase Jacobian is materialized. A linear
//! estimate merely proposes a candidate to the existing measured line
//! search and independent final physical replay.
use super::{bytes,dot,real,size,Budget,Result,Value};
use std::sync::atomic::AtomicBool;

pub(super) struct Policy{vectors:usize,restarts:usize,relative:f64}
impl Policy{
    pub(super) fn read(settings:&Value)->Result<Option<Self>>{
        let Some(value)=settings.get("matrixFreeNewton")else{return Ok(None);};
        let policy=Self{vectors:size(&value["maximumKrylovVectors"])?,restarts:size(&value["maximumKrylovRestarts"])?,
            relative:real(&value["maximumRelativeLinearResidual"])?};
        if value["schema"]!="asterion.native-periodic-matrix-free-newton/1"||
            value.as_object().is_none_or(|row|row.len()!=4)||policy.vectors==0||policy.restarts==0||
            !(0.<policy.relative&&policy.relative<1.){
            return Err("E_SCOPE: actual signed bounded periodic Krylov work and residual allowance".into());
        }
        Ok(Some(policy))
    }
}

fn norm(values:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    b.charge(u64::try_from(values.len())?.checked_mul(8).ok_or("E_LIMIT: actual Krylov norm work")?,c)?;
    let result=values.iter().fold(0f64,|a,x|a.hypot(*x));
    if !result.is_finite(){return Err("E_NUMERIC: finite native Krylov norm".into());}
    Ok(result)
}

pub(super) fn solve(policy:&Policy,right:&[f64],pivot:f64,
    mut apply:impl FnMut(&[f64],&mut Budget)->Result<Option<Vec<f64>>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    if right.is_empty()||right.iter().any(|x|!x.is_finite()){
        return Err("E_TYPE: actual nonempty finite signed periodic residual".into());
    }
    let n=right.len();let columns=policy.vectors.min(n);
    let stride=columns.checked_add(1).ok_or("E_LIMIT: admitted Krylov rows")?;
    let matrix=columns.checked_mul(stride).ok_or("E_LIMIT: actual small Krylov projected matrix")?;
    let capacity=stride.checked_add(8).and_then(|k|k.checked_mul(n)).and_then(|k|k.checked_add(matrix))
        .and_then(|k|k.checked_add(stride.checked_mul(16)?)).ok_or("E_LIMIT: simultaneous Krylov basis, work and residual vectors")?;
    let answer=b.with_live_scope(|b|->Result<Option<Vec<f64>>>{
        b.reserve(bytes(capacity,8)?.checked_add(8192).ok_or("E_LIMIT: actual matrix-free phase iteration workspace")?)?;
        let initial=norm(right,b,c)?;
        if initial==0.{return Ok(Some(vec![0.;n]));}
        let tolerance=initial*policy.relative;
        let mut solution=vec![0.;n];let mut residual=right.to_vec();
        let mut standard=Vec::<Vec<f64>>::new();standard.try_reserve_exact(stride)?;
        let mut h=vec![0.;matrix];let mut cosine=vec![0.;columns];let mut sine=cosine.clone();
        let mut rhs=vec![0.;stride];let mut vector_norm=vec![0.;columns];
        let mut weights=vec![0.;columns];
        for _ in 0..policy.restarts{
            standard.clear();h.fill(0.);rhs.fill(0.);
            let length=norm(&residual,b,c)?;
            if length<=tolerance{return Ok(Some(solution));}
            rhs[0]=length;
            standard.push(residual.iter().map(|v|v/length).collect());
            let mut used=0;
            for j in 0..columns{
                b.charge(u64::try_from(n)?,c)?;
                let Some(mut candidate)=apply(&standard[j],b)?else{return Ok(None);};
                if candidate.len()!=n{return Err("E_BINDING: actual directional residual extent".into());}
                vector_norm[j]=norm(&candidate,b,c)?;
                // Reorthogonalization is bounded and avoids quietly
                // solving a spurious nearly dependent direction bank.
                for _ in 0..2{
                    for i in 0..=j{
                        b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: actual Krylov projection work")?,c)?;
                        let k=dot(&candidate,&standard[i])?;h[i*columns+j]+=k;
                        for (value,known) in candidate.iter_mut().zip(&standard[i]){*value-=k*known;}
                    }
                }
                let remaining=norm(&candidate,b,c)?;
                h[(j+1)*columns+j]=remaining;
                for i in 0..j{
                    b.charge(16,c)?;
                    let a=h[i*columns+j];let z=h[(i+1)*columns+j];
                    h[i*columns+j]=cosine[i]*a+sine[i]*z;
                    h[(i+1)*columns+j]=-sine[i]*a+cosine[i]*z;
                }
                let a=h[j*columns+j];let z=h[(j+1)*columns+j];let diagonal=a.hypot(z);
                if !diagonal.is_finite()||diagonal<=pivot*vector_norm[j]{break;}
                cosine[j]=a/diagonal;sine[j]=z/diagonal;
                h[j*columns+j]=diagonal;h[(j+1)*columns+j]=0.;
                rhs[j+1]=-sine[j]*rhs[j];rhs[j]*=cosine[j];
                used=j+1;
                if rhs[j+1].abs()<=tolerance||remaining<=pivot*vector_norm[j]{break;}
                for value in &mut candidate{*value/=remaining;}
                standard.push(candidate);
            }
            if used==0{return Ok(None);}
            for i in (0..used).rev(){
                b.charge(u64::try_from(used-i+1)?.checked_mul(4).ok_or("E_LIMIT: bounded Krylov back substitution")?,c)?;
                let mut value=rhs[i];
                for j in i+1..used{value-=h[i*columns+j]*weights[j];}
                weights[i]=value/h[i*columns+i];
                if !weights[i].is_finite(){return Ok(None);}
            }
            for i in 0..used{
                b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: actual full Krylov candidate update")?,c)?;
                for (to,basis) in solution.iter_mut().zip(&standard[i]){*to+=basis*weights[i];}
            }
            // Reapply the actual directional operator to the full step.
            // A projected/linearized internal residual alone cannot
            // authorize either the correction direction or phase closure.
            let Some(independent)=apply(&solution,b)?else{return Ok(None);};
            if independent.len()!=n{return Err("E_BINDING: actual full signed Krylov residual extent".into());}
            for ((r,x),actual) in residual.iter_mut().zip(right).zip(independent){*r=*x-actual;}
            let accepted=norm(&residual,b,c)?;
            if accepted<=tolerance{return Ok(Some(solution));}
            if accepted>=length{return Ok(None);}
        }
        Ok(None)
    })?;
    if let Some(candidate)=&answer{b.reserve(bytes(candidate.capacity(),8)?)?;}
    Ok(answer)
}

pub(super) fn correction(policy:&Policy,initial:&[f64],scales:&[f64],error:&[f64],difference:f64,pivot:f64,
    mut evaluate:impl FnMut(&[f64],&mut Budget)->Result<Option<Vec<f64>>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let n=initial.len();
    if scales.len()!=n||error.len()!=n{return Err("E_BINDING: actual matrix-free phase state and signed dimensionless scales".into());}
    let answer=b.with_live_scope(|b|->Result<Option<Vec<f64>>>{
        b.reserve(bytes(n,32)?)?;
        let target=error.iter().map(|v|-v).collect::<Vec<_>>();
        let typical=initial.iter().zip(scales).fold(1f64,|a,(x,s)|a.max((x/s).abs()));
        let apply=|direction:&[f64],b:&mut Budget|->Result<Option<Vec<f64>>>{
            let magnitude=norm(direction,b,c)?;
            if magnitude==0.{return Ok(Some(vec![0.;n]));}
            let step=difference*typical/magnitude;
            if !step.is_finite()||step<=0.{return Ok(None);}
            // The returned vector is part of solve's admitted working
            // bank; both perturbed phase evaluations are temporary.
            b.with_live_scope(|b|->Result<_>{
                b.reserve(bytes(n,32)?)?;
                let mut high=Vec::new();let mut low=Vec::new();
                high.try_reserve_exact(n)?;low.try_reserve_exact(n)?;
                let mut changed=false;
                for ((x,scale),d) in initial.iter().zip(scales).zip(direction){
                    b.charge(12,c)?;
                    let delta=step*scale*d;let a=x+delta;let z=x-delta;
                    if !a.is_finite()||!z.is_finite(){return Ok(None);}
                    changed|=a!=z;high.push(a);low.push(z);
                }
                if !changed{return Ok(None);}
                let Some(mut plus)=evaluate(&high,b)?else{return Ok(None);};
                let Some(minus)=evaluate(&low,b)?else{return Ok(None);};
                if plus.len()!=n||minus.len()!=n{return Err("E_BINDING: signed whole native phase evaluation extent changed".into());}
                for (value,other) in plus.iter_mut().zip(minus){
                    b.charge(8,c)?;*value=(*value-other)/(2.*step);
                    if !value.is_finite(){return Ok(None);}
                }
                Ok(Some(plus))
            })
        };
        let Some(mut update)=solve(policy,&target,pivot,apply,b,c)?else{return Ok(None);};
        for (delta,scale) in update.iter_mut().zip(scales){
            b.charge(2,c)?;*delta*=scale;
            if !delta.is_finite(){return Ok(None);}
        }
        Ok(Some(update))
    })?;
    if let Some(candidate)=&answer{b.reserve(bytes(candidate.capacity(),8)?)?;}
    Ok(answer)
}

#[cfg(test)]
mod future_source{
    use super::*;
    #[test]
    fn a_small_krylov_bank_corrects_the_actual_coupled_residual_and_rejects_rank_loss()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let policy=Policy{vectors:6,restarts:6,relative:1e-8};
        let size=32usize;
        let original=(0..size).map(|i|i as f64/32.-0.5).collect::<Vec<_>>();
        let operator=|x:&[f64]|(0..x.len()).map(|i|2.*x[i]+0.25*x[(i+1)%x.len()]).collect::<Vec<_>>();
        let right=operator(&original);
        let corrected=solve(&policy,&right,1e-12,|x,_|Ok(Some(operator(x))),&mut b,&c)?.unwrap();
        assert!(corrected.iter().zip(&original).all(|(a,z)|(*a-*z).abs()<1e-7));
        let singular=solve(&policy,&right,1e-12,|x,_|Ok(Some(vec![0.;x.len()])),&mut b,&c)?;
        assert!(singular.is_none());
        Ok(())
    }
}
