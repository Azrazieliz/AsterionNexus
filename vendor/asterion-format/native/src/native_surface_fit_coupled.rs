//! Matrix-free coupled robust surface normal equations. Only the fitting
//! originals enter this step. Reduce exact seam/protected displacement
//! constraints before assembling, and retain the actual camera Jacobian
//! cross terms and graph coupling instead of independent vertex diagonals.
use super::*;

pub(super) struct Reduction {
    group: Vec<Option<usize>>,
    count: usize,
}

impl Reduction {
    pub(super) fn new(protected:&[bool],seams:&[Vec<usize>],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(u64::try_from(protected.len())?.checked_mul(24).ok_or("E_LIMIT: reduced surface incidence")?)?;
        let mut group=vec![None;protected.len()];
        let mut count=0usize;
        for seam in seams{
            b.charge(u64::try_from(seam.len())?,c)?;
            if seam.is_empty(){return Err("E_INVARIANT: empty surface seam".into());}
            let fixed=protected[seam[0]];
            if seam.iter().any(|&i|protected[i]!=fixed){return Err("E_INVARIANT: inconsistent reduced seam protection".into());}
            if fixed{continue;}
            for &i in seam{
                if group[i].is_some(){return Err("E_INVARIANT: inconsistent reduced seam".into());}
                group[i]=Some(count);
            }
            count=count.checked_add(1).ok_or("E_LIMIT: reduced surface groups")?;
        }
        for i in 0..protected.len(){
            b.charge(1,c)?;
            if !protected[i]&&group[i].is_none(){
                group[i]=Some(count);
                count=count.checked_add(1).ok_or("E_LIMIT: reduced surface groups")?;
            }
        }
        Ok(Self{group,count})
    }
}

#[derive(Clone,Copy)]
enum Preconditioner {
    Block {lower:Mat3,scale:f64,diagonal:V3},
    Diagonal(V3),
}

fn preconditioner(a:&Mat3)->Result<Preconditioner>{
    let diagonal=[a[0][0],a[1][1],a[2][2]];
    if a.iter().flatten().any(|v|!v.is_finite())||diagonal.iter().any(|v|*v<=0.){
        return Err("E_NUMERIC: nonpositive or nonfinite reduced surface normal block".into());
    }
    let scale=diagonal.into_iter().fold(0.,f64::max);
    let mut lower=[[0.;3];3];
    for i in 0..3{
        for j in 0..=i{
            let value=a[i][j]/scale-(0..j).map(|k|lower[i][k]*lower[j][k]).sum::<f64>();
            if i==j{
                // A numerically ill-conditioned block may lose its small
                // positive pivot. Only the preconditioner falls back, not the
                // normal operator or its fitting evidence.
                if !value.is_finite()||value<=0.{return Ok(Preconditioner::Diagonal(diagonal));}
                lower[i][j]=libm::sqrt(value);
            }else{
                lower[i][j]=value/lower[j][j];
                if !lower[i][j].is_finite(){return Ok(Preconditioner::Diagonal(diagonal));}
            }
        }
    }
    Ok(Preconditioner::Block{lower,scale,diagonal})
}

fn precondition(p:Preconditioner,r:V3)->Result<V3>{
    let (trial,diagonal)=match p{
        Preconditioner::Diagonal(d)=>(None,d),
        Preconditioner::Block{lower,scale,diagonal}=>{
            let mut y=[0.;3];
            for i in 0..3{y[i]=(r[i]/scale-(0..i).map(|j|lower[i][j]*y[j]).sum::<f64>())/lower[i][i];}
            let mut x=[0.;3];
            for i in (0..3).rev(){x[i]=(y[i]-(i+1..3).map(|j|lower[j][i]*x[j]).sum::<f64>())/lower[i][i];}
            (x.iter().all(|v|v.is_finite()).then_some(x),diagonal)
        }
    };
    let x=trial.unwrap_or_else(||std::array::from_fn(|i|r[i]/diagonal[i]));
    if x.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: inverse surface normal preconditioner".into());}
    Ok(x)
}

fn apply_preconditioners(pre:&[Preconditioner],r:&[V3],z:&mut [V3],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for i in 0..r.len(){b.charge(64,c)?;z[i]=precondition(pre[i],r[i])?;}
    Ok(())
}

fn block_product(a:&Mat3,x:V3)->V3{std::array::from_fn(|i|dot(a[i],x))}

// This is the actual reduced normal operator P^T (J^T W J + L + prior) P.
// Edges internal to a seam group cancel exactly. A free/protected edge
// contributes its true diagonal, not an unconstrained hidden displacement.
fn product(blocks:&[Mat3],edges:&[[usize;2]],r:&Reduction,weight:f64,x:&[V3],out:&mut [V3],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    for i in 0..blocks.len(){b.charge(24,c)?;out[i]=block_product(&blocks[i],x[i]);}
    for &[a,z] in edges{
        b.charge(24,c)?;
        let ga=r.group[a];let gz=r.group[z];
        if ga==gz{continue;}
        let va=ga.map_or([0.;3],|i|x[i]);let vz=gz.map_or([0.;3],|i|x[i]);
        let force=mul(sub(va,vz),weight);
        if let Some(i)=ga{out[i]=add(out[i],force);}
        if let Some(i)=gz{out[i]=sub(out[i],force);}
    }
    if out.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: nonfinite coupled surface operator".into());}
    Ok(())
}

fn field_dot(a:&[V3],z:&[V3],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut result=0.;
    for (&x,&y) in a.iter().zip(z){b.charge(8,c)?;result+=dot(x,y);}
    if !result.is_finite(){return Err("E_NUMERIC: coupled surface inner product".into());}
    Ok(result)
}
fn maximum_norm(x:&[V3],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut result=0f64;
    for &v in x{b.charge(12,c)?;let n=length(v);if !n.is_finite(){return Err("E_NUMERIC: surface normal residual".into());}result=result.max(n);}
    Ok(result)
}
fn residual(blocks:&[Mat3],edges:&[[usize;2]],r:&Reduction,weight:f64,rhs:&[V3],x:&[V3],out:&mut [V3],
    b:&mut Budget,c:&AtomicBool)->Result<f64>{
    product(blocks,edges,r,weight,x,out,b,c)?;
    for (a,&z) in out.iter_mut().zip(rhs){b.charge(3,c)?;*a=sub(z,*a);}
    maximum_norm(out,b,c)
}

pub(super) struct StepReport {
    pub(super) gradient:f64,
    pub(super) iterations:usize,
    pub(super) relative_residual:f64,
    pub(super) converged:bool,
    pub(super) fallback:bool,
    pub(super) diagonal_blocks:usize,
}

pub(super) fn solve(g:&[V3],h:&[Mat3],edges:&[[usize;2]],reduction:&Reduction,policy:&Policy,delta:&mut [V3],
    b:&mut Budget,c:&AtomicBool)->Result<StepReport>{
    b.charge(0,c)?;
    b.with_live_scope(|b|{
        let n=reduction.count;
        b.reserve(u64::try_from(n)?.checked_mul(640).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: coupled normal workspace")?)?;
        let mut rhs=vec![[0.;3];n];let mut blocks=vec![[[0.;3];3];n];
        for i in 0..g.len(){
            b.charge(32,c)?;
            if let Some(k)=reduction.group[i]{
                rhs[k]=sub(rhs[k],g[i]);
                for j in 0..3{blocks[k][j]=add(blocks[k][j],h[i][j]);}
            }
        }
        let gradient=maximum_norm(&rhs,b,c)?;
        if gradient<=policy.gradient{
            b.charge(u64::try_from(delta.len())?,c)?;delta.fill([0.;3]);
            return Ok(StepReport{gradient,iterations:0,relative_residual:if gradient==0.{0.}else{1.},
                converged:gradient==0.,fallback:false,diagonal_blocks:0});
        }
        let mut diagonal=blocks.clone();
        for &[a,z] in edges{
            b.charge(12,c)?;
            let ga=reduction.group[a];let gz=reduction.group[z];
            if ga==gz{continue;}
            for k in [ga,gz].into_iter().flatten(){for axis in 0..3{diagonal[k][axis][axis]+=policy.regularization;}}
        }
        let mut pre=Vec::with_capacity(n);let mut diagonal_blocks=0usize;
        for block in &diagonal{
            b.charge(64,c)?;let p=preconditioner(block)?;
            if matches!(p,Preconditioner::Diagonal(_)){diagonal_blocks+=1;}
            pre.push(p);
        }
        drop(diagonal);
        let mut x=vec![[0.;3];n];let mut r=rhs.clone();let mut z=x.clone();let mut q=x.clone();
        apply_preconditioners(&pre,&r,&mut z,b,c)?;
        let mut direction=z.clone();
        let mut rz=field_dot(&r,&z,b,c)?;
        let max_iterations=n.checked_mul(3).ok_or("E_LIMIT: reduced surface dimension")?
            .min(policy.iterations.saturating_mul(4).max(16));
        let target=(gradient*1e-8).max(policy.gradient*0.1);
        let mut iterations=0usize;
        for k in 0..max_iterations{
            if rz<=0.{break;}
            product(&blocks,edges,reduction,policy.regularization,&direction,&mut q,b,c)?;
            let denominator=field_dot(&direction,&q,b,c)?;
            if denominator<=0.{break;}
            let alpha=rz/denominator;
            if !alpha.is_finite(){break;}
            for i in 0..n{b.charge(12,c)?;x[i]=add(x[i],mul(direction[i],alpha));r[i]=sub(r[i],mul(q[i],alpha));}
            iterations=k+1;
            // Do not trust a recursively accumulated small residual. Reopen
            // the actual normal operator at convergence or every 16 steps.
            let restart=maximum_norm(&r,b,c)?<=target||iterations%16==0;
            if restart{
                if residual(&blocks,edges,reduction,policy.regularization,&rhs,&x,&mut r,b,c)?<=target{break;}
            }
            apply_preconditioners(&pre,&r,&mut z,b,c)?;
            let next=field_dot(&r,&z,b,c)?;
            if next<=0.{break;}
            if restart{b.charge(u64::try_from(n)?,c)?;direction.copy_from_slice(&z);}
            else{
                let beta=next/rz;
                if !beta.is_finite(){break;}
                for i in 0..n{b.charge(6,c)?;direction[i]=add(z[i],mul(direction[i],beta));}
            }
            rz=next;
        }
        let mut fallback=false;
        if field_dot(&rhs,&x,b,c)?<=0.{
            // A bounded solve that made no positive predicted descent may
            // still use the real projected preconditioned gradient. Never
            // report this as a converged coupled solve.
            apply_preconditioners(&pre,&rhs,&mut x,b,c)?;
            fallback=true;
            if field_dot(&rhs,&x,b,c)?<=0.{return Err("E_NUMERIC: no constrained surface descent".into());}
        }
        let actual=residual(&blocks,edges,reduction,policy.regularization,&rhs,&x,&mut r,b,c)?;
        let relative=actual/gradient;
        if !relative.is_finite(){return Err("E_NUMERIC: actual relative surface normal residual".into());}
        // Charge the complete final copy before changing the caller's
        // direction buffer. Failed/cancelled solves cannot partially publish.
        b.charge(u64::try_from(delta.len())?.checked_mul(3).ok_or("E_LIMIT: actual surface direction copy")?,c)?;
        for (i,d) in delta.iter_mut().enumerate(){*d=reduction.group[i].map_or([0.;3],|k|x[k]);}
        Ok(StepReport{gradient,iterations,relative_residual:relative,converged:!fallback&&actual<=target,fallback,diagonal_blocks})
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    fn policy()->Policy{Policy{iterations:32,backtracking:12,regularization:0.75,prior:0.1,huber:2.,depth:0.01,
        area:1e-12,step:1.,displacement:1.,gradient:1e-10,fit_rms:1.,held_rms:1.}}
    #[test]
    fn coupled_normal_solution_reproduces_known_vector_with_seam_and_protected_node(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);let p=policy();
        let reduction=Reduction::new(&[false,false,true,false],&[vec![0,1]],&mut b,&c).unwrap();
        let h=[[[4.,1.,0.],[1.,3.,0.5],[0.,0.5,2.]],[[2.,-0.25,0.25],[-0.25,3.,0.],[0.25,0.,2.]],
            [[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],[[3.,0.4,0.2],[0.4,2.,0.1],[0.2,0.1,2.]]];
        let exact=[[0.2,-0.4,0.3],[0.2,-0.4,0.3],[0.;3],[-0.3,0.1,0.5]];
        let edges=[[0,1],[0,2],[1,3],[3,2]];
        // Independent explicit construction of the unreduced gradient at
        // the desired solution, including all original edge incidences.
        let mut g=[[0.;3];4];
        for i in 0..4{for j in 0..3{g[i][j]=-(0..3).map(|k|h[i][j][k]*exact[i][k]).sum::<f64>();}}
        for [a,z] in edges{for k in 0..3{g[a][k]-=p.regularization*(exact[a][k]-exact[z][k]);g[z][k]-=p.regularization*(exact[z][k]-exact[a][k]);}}
        let mut result=[[0.;3];4];
        let proof=solve(&g,&h,&edges,&reduction,&p,&mut result,&mut b,&c).unwrap();
        assert!(proof.converged&&!proof.fallback);
        assert!(proof.relative_residual<=1e-8);
        for i in 0..4{assert!(length(sub(result[i],exact[i]))<1e-7);}
        assert_eq!(result[0],result[1]);assert_eq!(result[2],[0.;3]);
    }
    #[test]
    fn constrained_stationarity_uses_group_gradient_not_individual_gradient(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let r=Reduction::new(&[false,false],&[vec![0,1]],&mut b,&c).unwrap();
        let h=[[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];2];let mut d=[[7.;3];2];
        let p=solve(&[[1.,2.,3.],[-1.,-2.,-3.]],&h,&[[0,1]],&r,&policy(),&mut d,&mut b,&c).unwrap();
        assert_eq!(p.gradient,0.);assert_eq!(d,[[0.;3];2]);assert_eq!(p.iterations,0);
    }
    #[test]
    fn cancelled_and_unfunded_normal_solves_do_not_publish_displacements(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let r=Reduction::new(&[false],&[],&mut b,&c).unwrap();
        let h=[[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]];let g=[[1.,2.,3.]];let mut d=[[7.;3]];
        let mut tiny=Budget::new(1,1<<20);
        assert!(solve(&g,&h,&[],&r,&policy(),&mut d,&mut tiny,&c).is_err());assert_eq!(d,[[7.;3]]);
        let cancelled=AtomicBool::new(true);let live=b.live_bytes;
        assert!(solve(&g,&h,&[],&r,&policy(),&mut d,&mut b,&cancelled).is_err());
        assert_eq!(b.live_bytes,live);assert_eq!(d,[[7.;3]]);
    }
}
