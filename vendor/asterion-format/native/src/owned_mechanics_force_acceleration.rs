//! Safeguarded multisecant correction of the existing actual coupled force,
//! kinetic metric and XPBD projection map. This proposes iterates only;
//! accepted physical states still pass the original independent residual,
//! constraint, contact, continuous and journal checks.
//! All history is bounded, scaled by the original physical state units,
//! and recoverable bit for bit at an interrupted solver iteration.
use super::{bytes,Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const MAX_HISTORY:usize=7;
struct Sample{state:Vec<f64>,defect:Vec<f64>}
struct Pending{fallback:Vec<f64>,merit:f64}
pub(super) struct History{extent:usize,maximum:usize,rows:Vec<Sample>,pending:Option<Pending>,proposals:usize,rejected:usize}
fn finite(v:f64)->bool{v.is_finite()}
fn norm(v:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(bytes(v.len(),8)?,c)?;
    let value=v.iter().fold(0f64,|acc,&x|acc.hypot(x));
    Ok(finite(value).then_some(value))
}
fn inner(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(bytes(a.len(),4)?,c)?;
    let value=a.iter().zip(z).fold(0f64,|v,(a,z)|v+a*z);
    Ok(finite(value).then_some(value))
}
fn decode(value:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let rows=value.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: exact nonlinear correction vector extent")?;
    let mut out=Vec::new();out.try_reserve_exact(n)?;
    for v in rows{b.charge(16,c)?;out.push(super::super::cycle::exact_float(v)?);}
    Ok(out)
}
fn bits(values:&[f64])->Vec<String>{values.iter().map(|v|format!("{:016x}",v.to_bits())).collect()}
impl History{
    pub(super) fn new(n:usize,coupled:bool,iterations:usize,b:&mut Budget)->Result<Self>{
        let extent=n.checked_mul(2).ok_or("E_LIMIT: nonlinear phase-space extent")?;
        let maximum=if coupled{MAX_HISTORY.min(iterations).min(extent.checked_add(1).ok_or("E_LIMIT: multisecant rank")?)}else{0};
        if maximum>0{
            // Resident accepted trial history, one pending rollback state
            // and one incoming sample. Temporary QR buffers are separate.
            let count=maximum.checked_mul(2).and_then(|v|v.checked_add(5)).and_then(|v|v.checked_mul(extent))
                .ok_or("E_LIMIT: retained nonlinear phase corrections")?;
            b.reserve(bytes(count,8)?.checked_add(4096).ok_or("E_LIMIT: actual nonlinear history")?)?;
        }
        let mut rows=Vec::new();rows.try_reserve_exact(maximum)?;
        Ok(Self{extent,maximum,rows,pending:None,proposals:0,rejected:0})
    }
    pub(super) fn restore(&mut self,raw:&Value,iterations:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.maximum==0{
            if !raw.is_null(){return Err("E_BINDING: nonlinear correction cannot enter an uncoupled solve".into());}return Ok(());
        }
        // Older checkpoints without this numerical accelerator still carry
        // an actual guess and exact solver digest; restart the acceleration
        // history, never infer a previously evaluated sample.
        if raw.is_null(){return Ok(());}
        if raw["schema"]!="asterion.native-force-multisecant-frontier/1"{return Err("E_BINDING: exact coupled force correction checkpoint".into());}
        let extent=super::super::size(&raw["extent"])?;
        self.proposals=super::super::size(&raw["proposals"])?;
        self.rejected=super::super::size(&raw["rejected"])?;
        let rows=raw["samples"].as_array().filter(|v|v.len()<=self.maximum&&v.len()<=iterations)
            .ok_or("E_BINDING: bounded retained nonlinear phase samples")?;
        if extent!=self.extent||self.proposals>iterations||self.rejected>self.proposals{
            return Err("E_BINDING: actual correction checkpoint counters".into());
        }
        for row in rows{
            self.rows.push(Sample{state:decode(&row["stateBits"],self.extent,b,c)?,defect:decode(&row["defectBits"],self.extent,b,c)?});
        }
        if !raw["pending"].is_null(){
            let merit=super::super::cycle::exact_float(&raw["pending"]["meritBits"])?;
            if self.rows.len()<2||self.proposals<=self.rejected||merit<0.{
                return Err("E_BINDING: pending correction needs an actual prior proposal and signed residual".into());
            }
            self.pending=Some(Pending{fallback:decode(&raw["pending"]["fallbackBits"],self.extent,b,c)?,merit});
        }
        Ok(())
    }
    pub(super) fn checkpoint(&self,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
        if self.maximum==0{return Ok(None);}
        let count=self.rows.len().checked_mul(2).and_then(|v|v.checked_add(1)).and_then(|v|v.checked_mul(self.extent))
            .ok_or("E_LIMIT: exact multisecant checkpoint vectors")?;
        b.reserve(bytes(count,96)?.checked_add(8192).ok_or("E_LIMIT: actual multisecant checkpoint")?)?;
        b.charge(bytes(count,16)?,c)?;
        Ok(Some(json!({"schema":"asterion.native-force-multisecant-frontier/1","extent":self.extent,
            "proposals":self.proposals,"rejected":self.rejected,
            "samples":self.rows.iter().map(|row|json!({"stateBits":bits(&row.state),"defectBits":bits(&row.defect)})).collect::<Vec<_>>(),
            "pending":self.pending.as_ref().map(|p|json!({"fallbackBits":bits(&p.fallback),"meritBits":format!("{:016x}",p.merit.to_bits())}))})))
    }
    pub(super) fn receipt(&self)->Value{
        json!({"method":"rank-revealing-scaled-multisecant-with-actual-projection-rollback",
            "proposals":self.proposals,"rejectedProposals":self.rejected,"historyCapacity":self.maximum,
            "proposalIsNotPhysicalEvidence":true,"independentFinalBalanceRequired":true})
    }
    fn proposal(&self,scale:&[f64],relaxation:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
        if self.rows.len()<2{return Ok(None);}
        let current=self.rows.last().ok_or("E_INVARIANT: actual nonlinear current trial")?;
        let count=self.rows.len()-1;let n=self.extent;
        b.with_live_scope(|b|->Result<Option<Vec<f64>>>{
            let extent=count.checked_mul(n).and_then(|v|v.checked_mul(3)).and_then(|v|v.checked_add(count.checked_mul(count)?))
                .and_then(|v|v.checked_add(n.checked_mul(4)?)).ok_or("E_LIMIT: nonlinear correction workspace")?;
            b.reserve(bytes(extent,8)?.checked_add(8192).ok_or("E_LIMIT: actual scaled rank-revealing solve")?)?;
            let Some(current_norm)=norm(&current.defect,b,c)?else{return Ok(None);};
            if current_norm==0.{return Ok(None);}
            let mut orthogonal=Vec::<Vec<f64>>::new();
            let mut originals=Vec::<usize>::new();
            let mut triangular=vec![0.;count*count];let mut rhs=vec![0.;count];
            // Use current-relative secants, newest first. Reject an
            // unresolvable numerical direction rather than regularizing a
            // physical constraint or changing its signed weight.
            for index in (0..count).rev(){
                let old=&self.rows[index];
                let mut column=current.defect.iter().zip(&old.defect).map(|(a,z)|a-z).collect::<Vec<_>>();
                let Some(length)=norm(&column,b,c)?else{continue;};
                if length==0.{continue;}
                let j=orthogonal.len();
                for _ in 0..2{
                    for (i,q) in orthogonal.iter().enumerate(){
                        let Some(value)=inner(q,&column,b,c)?else{return Ok(None);};
                        triangular[i*count+j]+=value;
                        b.charge(bytes(n,4)?,c)?;
                        for (x,q) in column.iter_mut().zip(q){*x-=value*q;}
                    }
                }
                let Some(remainder)=norm(&column,b,c)?else{return Ok(None);};
                if remainder<=length*f64::EPSILON.sqrt()*16.{
                    for i in 0..j{triangular[i*count+j]=0.;}
                    continue;
                }
                triangular[j*count+j]=remainder;
                for value in &mut column{*value/=remainder;}
                let Some(projected)=inner(&column,&current.defect,b,c)?else{return Ok(None);};
                rhs[j]=projected;orthogonal.push(column);originals.push(index);
            }
            let rank=orthogonal.len();if rank==0{return Ok(None);}
            for i in (0..rank).rev(){
                b.charge(bytes(rank-i,8)?,c)?;
                for j in i+1..rank{rhs[i]-=triangular[i*count+j]*rhs[j];}
                rhs[i]/=triangular[i*count+i];
                if !finite(rhs[i]){return Ok(None);}
            }
            let mut model=current.defect.clone();
            let mut step=current.defect.iter().map(|r|relaxation*r).collect::<Vec<_>>();
            let mut trust=norm(&step,b,c)?.unwrap_or(0.);
            for (&index,&coefficient) in originals.iter().zip(&rhs[..rank]){
                let old=&self.rows[index];
                let mut extent=0f64;
                for k in 0..n{
                    b.charge(16,c)?;
                    let dr=current.defect[k]-old.defect[k];
                    let dx=(current.state[k]-old.state[k])/scale[k];
                    model[k]-=coefficient*dr;step[k]-=coefficient*(dx+relaxation*dr);
                    extent=extent.hypot(dx);
                }
                if !finite(extent){return Ok(None);}
                trust=trust.max(extent);
            }
            let Some(model_norm)=norm(&model,b,c)?else{return Ok(None);};
            let Some(step_norm)=norm(&step,b,c)?else{return Ok(None);};
            if model_norm>=current_norm*(1.-64.*f64::EPSILON)||step_norm==0.||step_norm>8.*trust{return Ok(None);}
            let candidate=current.state.iter().zip(scale).zip(&step).map(|((x,s),d)|x+s*d).collect::<Vec<_>>();
            if candidate.iter().all(|v|finite(*v))&&candidate.iter().zip(&current.state).any(|(a,z)|a.to_bits()!=z.to_bits()){
                Ok(Some(candidate))
            }else{Ok(None)}
        })
    }
    #[allow(clippy::too_many_arguments)]
    pub(super) fn advance(&mut self,q:&mut[f64],v:&mut[f64],target_q:&[f64],target_v:&[f64],scale:&[f64],
        relaxation:f64,merit:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let n=q.len();
        if v.len()!=n||target_q.len()!=n||target_v.len()!=n||scale.len()!=self.extent||self.extent!=2*n||!finite(merit)||merit<0.{
            return Err("E_NUMERIC: actual coupled projected phase correction".into());
        }
        if self.maximum==0{
            for ((x,y),(&a,&z)) in q.iter_mut().zip(v.iter_mut()).zip(target_q.iter().zip(target_v)){
                b.charge(4,c)?;*x+=relaxation*(a-*x);*y+=relaxation*(z-*y);
            }
            return Ok(());
        }
        if let Some(pending)=self.pending.take(){
            // The full nonlinear physical solve at the proposed state,
            // not its linearized residual estimate, decides whether to
            // retain the new search direction.
            if merit>=pending.merit{
                q.copy_from_slice(&pending.fallback[..n]);v.copy_from_slice(&pending.fallback[n..]);
                self.rows.clear();
                self.rejected=self.rejected.checked_add(1).ok_or("E_LIMIT: rejected nonlinear proposals")?;
                return Ok(());
            }
        }
        b.charge(bytes(self.extent,16)?,c)?;
        let state=q.iter().chain(v.iter()).copied().collect::<Vec<_>>();
        let target=target_q.iter().chain(target_v.iter());
        let defect=target.clone().zip(&state).zip(scale).map(|((a,x),s)|(a-x)/s).collect::<Vec<_>>();
        let fallback=target.zip(&state).map(|(a,x)|x+relaxation*(a-x)).collect::<Vec<_>>();
        if fallback.iter().any(|x|!finite(*x)){return Err("E_NUMERIC: finite ordinary nonlinear correction".into());}
        if defect.iter().any(|x|!finite(*x)){
            self.rows.clear();q.copy_from_slice(&fallback[..n]);v.copy_from_slice(&fallback[n..]);return Ok(());
        }
        if self.rows.len()==self.maximum{self.rows.remove(0);}
        self.rows.push(Sample{state,defect});
        if let Some(candidate)=self.proposal(scale,relaxation,b,c)?{
            q.copy_from_slice(&candidate[..n]);v.copy_from_slice(&candidate[n..]);
            self.pending=Some(Pending{fallback,merit});
            self.proposals=self.proposals.checked_add(1).ok_or("E_LIMIT: nonlinear proposal count")?;
        }else{
            q.copy_from_slice(&fallback[..n]);v.copy_from_slice(&fallback[n..]);
        }
        Ok(())
    }
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_worse_nonlinear_projection_rolls_back_to_the_unmodified_relaxed_candidate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<23);
        let mut a=History::new(1,true,8,&mut b).unwrap();let mut q=[0.];let mut v=[0.];
        a.advance(&mut q,&mut v,&[1.],&[1.],&[1.,1.],1.,1.,&mut b,&c).unwrap();
        a.advance(&mut q,&mut v,&[-1.],&[-1.],&[1.,1.],1.,2.,&mut b,&c).unwrap();
        assert!(a.pending.is_some());assert_eq!(a.proposals,1);
        let record=a.checkpoint(&mut b,&c).unwrap().unwrap();
        let mut z=History::new(1,true,8,&mut b).unwrap();z.restore(&record,2,&mut b,&c).unwrap();
        z.advance(&mut q,&mut v,&[8.],&[8.],&[1.,1.],1.,8.,&mut b,&c).unwrap();
        assert_eq!(q,[-1.]);assert_eq!(v,[-1.]);assert_eq!(z.rejected,1);assert!(z.rows.is_empty());
    }
}
