//! Fit-only complementary support search. A single greedy orthogonal path
//! can miss two measured terms whose independent combination explains the
//! target but whose individual correlation is weaker than a confound.
//! Retain independent low-rank alternative laws, not a held-label fitted
//! correction. The ordinary induction verifier still owns selection.
use super::*;

struct Column {
    index:usize,mean:f64,length:f64,correlation:f64,
}
struct Pair {
    first:usize,second:usize,intercept:f64,a:f64,z:f64,fit:f64,
}

pub(super) fn complementary_pairs(target:&[f64],samples:&[Sample<'_>],
    base:&[(Value,Vec<f64>)],budget:&mut Budget<'_>)->Result<Vec<Candidate>>{
    if target.len()!=samples.len()||base.len()<3{return Ok(vec![])}
    let fit=samples.iter().enumerate().filter(|(_,r)|!r.selection).map(|(i,_)|i).collect::<Vec<_>>();
    // Two slopes plus an intercept must have an independently observed
    // residual degree of freedom. Leave smaller studies to the incumbent.
    if fit.len()<4{return Ok(vec![])}
    let n=fit.len() as u64;
    let available=budget.limits.work.saturating_sub(budget.work);
    let branch_available=budget.limits.branches.saturating_sub(budget.branches);
    // Complementary support is exploratory. Preserve most of the live
    // grant for existing nonlinear/recurrent alternatives and verification.
    let phase=available/8;let branch_phase=branch_available/8;
    let work_start=budget.work;let branch_start=budget.branches;
    let profile_work=n.saturating_mul(7);
    let pair_work=n.saturating_mul(12).saturating_add(32);
    if profile_work.saturating_mul(base.len()as u64).saturating_add(pair_work)>phase||branch_phase==0{
        return Ok(vec![])
    }
    let mean=|values:&[f64]|fit.iter().enumerate().fold(0.,|m,(i,j)|m+(values[*j]-m)/(i+1)as f64);
    let center=mean(target);if !center.is_finite(){return Ok(vec![])}
    let mut columns=Vec::new();
    for (index,(_,values)) in base.iter().enumerate(){
        budget.charge(profile_work,0)?;
        if values.len()!=samples.len(){continue}
        let m=mean(values);let mut xx=0.;let mut xy=0.;
        for &i in &fit{let x=values[i]-m;xx+=x*x;xy+=x*(target[i]-center);}
        let length=libm::sqrt(xx);
        if length>0.&&length.is_finite()&&m.is_finite()&&xy.is_finite(){
            columns.push(Column{index,mean:m,length,correlation:xy/length});
        }
    }
    // When the resource grant cannot cover all pairs, promising independent
    // one-port evidence starts the frontier. This order consumes fit only,
    // but does not prenominate which two terms can form a valid relation.
    columns.sort_by(|a,z|z.correlation.abs().total_cmp(&a.correlation.abs()).then(a.index.cmp(&z.index)));
    let mut best:Vec<Pair>=vec![];
    'frontier:for i in 0..columns.len(){for j in i+1..columns.len(){
        if budget.work.saturating_sub(work_start).saturating_add(pair_work)>phase||
            budget.branches.saturating_sub(branch_start)>=branch_phase{break 'frontier;}
        budget.branch()?;budget.charge(pair_work-1,0)?;
        let a=&columns[i];let z=&columns[j];
        let first=&base[a.index].1;let second=&base[z.index].1;
        let mut r=0.;
        for &k in &fit{r+=((first[k]-a.mean)/a.length)*((second[k]-z.mean)/z.length);}
        let determinant=1.-r*r;
        if !determinant.is_finite()||determinant<=1e-8{continue}
        let ca=(a.correlation-r*z.correlation)/determinant/a.length;
        let cz=(z.correlation-r*a.correlation)/determinant/z.length;
        let intercept=center-ca*a.mean-cz*z.mean;
        if !ca.is_finite()||!cz.is_finite()||!intercept.is_finite(){continue}
        let mut loss=0.0f64;
        for &k in &fit{
            let error=(intercept+ca*first[k]+cz*second[k]-target[k]).abs();
            if !error.is_finite(){loss=f64::INFINITY;break}
            loss=loss.max(error);
        }
        if !loss.is_finite(){continue}
        let pair=Pair{first:a.index,second:z.index,intercept,a:ca,z:cz,fit:loss};
        let pos=best.partition_point(|p|p.fit.total_cmp(&loss).is_le());
        // Reuse the ordinary fit frontier width, not an output/owner quota.
        if pos<BEAM{best.insert(pos,pair);if best.len()>BEAM{best.pop();}}
    }}
    let mut result=Vec::new();
    // Bound the simultaneously retained prediction vectors and expression
    // trees by the actual query grant; do not make a larger observation
    // roster allocate an unbounded exploratory result.
    let workspace=budget.limits.memory_bytes/8;
    let mut retained=(columns.len()as u64).saturating_mul(64)
        .saturating_add((fit.len()as u64).saturating_mul(8));
    for p in best{
        let material_work=(samples.len()as u64).saturating_mul(5).saturating_add(8);
        if budget.work.saturating_sub(work_start).saturating_add(material_work)>phase{break;}
        budget.charge(material_work,0)?;
        let expr=ar("add",vec![constant(json!(p.intercept)),
            scaled_expression(base[p.first].0.clone(),p.a),scaled_expression(base[p.second].0.clone(),p.z)]);
        let Ok(expression_bytes)=value_bytes(&expr,workspace,0)else{continue;};
        let bytes=expression_bytes.saturating_add((samples.len()as u64).saturating_mul(8)).saturating_add(128);
        if retained.checked_add(bytes).is_none_or(|n|n>workspace){break;}
        retained+=bytes;
        let values=base[p.first].1.iter().zip(&base[p.second].1)
            .map(|(a,z)|p.intercept+p.a*a+p.z*z).collect();
        result.push(Candidate{expr,values,fit:p.fit,complexity:7});
    }
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn complementary_measured_support_generalizes_despite_a_stronger_fit_confound()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let limits=operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()};
        let literal=json!({});
        // Four fit measurements and six unseen inputs. Confounding source
        // tracks the output very closely in fit but breaks independently.
        let a=vec![-1.,-1.,1.,1.,2.,-3.,1.5,0.,4.,-2.];
        let z=vec![-1.,1.,-1.,1.,-2.,1.,4.,3.,-1.,-4.];
        let target=a.iter().zip(&z).map(|(x,y)|2.0*x+3.0*y+0.4).collect::<Vec<_>>();
        let mut confound=target.clone();
        for (x,e) in confound[..4].iter_mut().zip([0.2,-0.2,-0.2,0.2]){*x+=e;}
        confound[4..].copy_from_slice(&[-8.,11.,-2.,0.5,12.,-1.]);
        let base=vec![(input("/first"),a),(input("/second"),z),(input("/coincidence"),confound)];
        let samples=(0..target.len()).map(|i|Sample{input:&literal,output:&literal,selection:i>=4,id:"measured",root:"independent"}).collect::<Vec<_>>();
        let baseline=greedy_joint_affine(&target,&samples,&base,&mut Budget::new(limits.clone(),&cancel))?;
        let initial=baseline.iter().map(|c|error(&c.values,&target,&samples,true)).fold(f64::INFINITY,f64::min);
        assert!(initial>1e-2,"the incumbent must actually miss the independent support");
        let actual=joint_affine(&target,&samples,&base,&mut Budget::new(limits.clone(),&cancel))?;
        let valid=actual.iter().filter(|c|c.fit<1e-9).map(|c|error(&c.values,&target,&samples,true)).fold(f64::INFINITY,f64::min);
        assert!(valid<1e-9,"the independently held measurements must generalize, not just fit");
        let mut changed=target.clone();for n in &mut changed[4..]{*n+=100.;}
        let other=joint_affine(&changed,&samples,&base,&mut Budget::new(limits,&cancel))?;
        assert_eq!(actual.iter().map(|c|(&c.expr,&c.values,c.fit.to_bits())).collect::<Vec<_>>(),
            other.iter().map(|c|(&c.expr,&c.values,c.fit.to_bits())).collect::<Vec<_>>());
        println!("complementary support, held max residual: incumbent {initial} -> {valid}");
        Ok(())
    }
}
