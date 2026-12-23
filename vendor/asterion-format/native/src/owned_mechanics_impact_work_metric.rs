//! Independent kinetic change at the same original impact position and clock.
//! Does not use the actor's momentum solve, Cholesky buffer or projection multipliers.
use super::{bytes,exact,interval,optional,real,Budget,Result,Value};
use interval::Range;
use std::sync::atomic::AtomicBool;

fn change(a:f64,z:f64)->Range{if a==z{exact(0.)}else{exact(z).sub(exact(a))}}
fn average(a:f64,z:f64)->Range{if a==z{exact(a)}else{exact(z).add(exact(a)).mul(exact(0.5))}}
fn kinetic_direct(rows:&[Value],phase:&interval::State<'_>,pre:&[f64],post:&[f64],program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let n=pre.len();
    let mut kinetic=exact(0.);
    for (i,row) in rows.iter().enumerate(){
        let entries=row.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: original direct impact mass row")?;
        let delta=change(pre[i],post[i]);
        if delta.low==0.&&delta.high==0.{continue;}
        let mut momentum=exact(0.);
        for (j,value) in entries.iter().enumerate(){
            b.charge(32,c)?;
            let speed=average(pre[j],post[j]);
            if speed.low==0.&&speed.high==0.{continue;}
            let entry=interval::evaluate(value,phase,program,b,c)?;
            momentum=momentum.add(entry.mul(speed));
        }
        kinetic=kinetic.add(delta.mul(momentum));
    }
    Ok(kinetic)
}

fn solve_inverse(rows:&[Value],mut rhs:Vec<Range>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    let n=rhs.len();let count=n.checked_mul(n).ok_or("E_LIMIT: independent dense inverse impact metric")?;
    b.reserve(bytes(count,std::mem::size_of::<Range>())?)?;
    let mut metric=Vec::<Range>::new();metric.try_reserve_exact(count)?;
    for (row,source) in rows.iter().enumerate(){
        let entries=source.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual dense inverse impact metric row")?;
        for (col,entry) in entries.iter().enumerate(){
            b.charge(16,c)?;
            let value=real(entry)?;
            if row>col&&metric[col*n+row].low!=value{
                return Err("E_BINDING: actual dense inverse impact metric must be symmetric".into());
            }
            metric.push(exact(value));
        }
    }
    // Every admitted pivot encloses the original Schur complement.
    // Refuse a near-singular interval; do not ask the producer's solve.
    for k in 0..n{
        b.charge(32,c)?;
        let pivot=metric[k*n+k];
        if !pivot.defined||pivot.low<=0.{return Err("E_UNIDENTIFIED: independent dense impact kinetic pivot is not positive".into());}
        for i in k+1..n{
            let factor=metric[i*n+k].div(pivot);
            for j in k+1..n{
                b.charge(32,c)?;
                metric[i*n+j]=metric[i*n+j].sub(factor.mul(metric[k*n+j]));
            }
            rhs[i]=rhs[i].sub(factor.mul(rhs[k]));
        }
    }
    for i in (0..n).rev(){
        let mut v=rhs[i];
        for j in i+1..n{b.charge(32,c)?;v=v.sub(metric[i*n+j].mul(rhs[j]));}
        rhs[i]=v.div(metric[i*n+i]);
    }
    if rhs.iter().any(|v|!v.defined){return Err("E_EVIDENCE: independent exact-phase momentum interval did not close".into());}
    Ok(rhs)
}
fn kinetic_inverse(rows:&[Value],pre:&[f64],post:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    b.reserve(bytes(pre.len(),std::mem::size_of::<Range>())?)?;
    let rhs=pre.iter().zip(post).map(|(&a,&z)|average(a,z)).collect::<Vec<_>>();
    let rhs=solve_inverse(rows,rhs,b,c)?;
    let mut kinetic=exact(0.);
    for (i,momentum) in rhs.into_iter().enumerate(){
        b.charge(24,c)?;kinetic=kinetic.add(change(pre[i],post[i]).mul(momentum));
    }
    Ok(kinetic)
}

/// Directed re-observation of the source generalized momentum difference
/// at the one exact impact phase. Pinned coordinates return no identified
/// momentum, not a fictional zero-mass external support impulse.
pub(super) fn momentum_jump(inputs:&Value,phase:&interval::State<'_>,pre:&[f64],post:&[f64],program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<Range>>>{
    let n=pre.len();
    if n==0||n!=post.len(){return Err("E_BINDING: complete generalized momentum state".into());}
    let value=b.with_live_scope(|b|{
        b.reserve(bytes(n,std::mem::size_of::<Range>()+std::mem::size_of::<Option<Range>>())?)?;
        let rhs=pre.iter().zip(post).map(|(&a,&z)|change(a,z)).collect::<Vec<_>>();
        let mut result=Vec::new();result.try_reserve_exact(n)?;
        if let Some(mass)=optional(inputs,"massMatrix"){
            let rows=mass["entries"].as_array().filter(|v|v.len()==n)
                .ok_or("E_BINDING: actual original configuration inertia entries")?;
            let extent=n.checked_mul(n).ok_or("E_LIMIT: independently observed generalized inertia matrix")?;
            b.reserve(bytes(extent,std::mem::size_of::<Range>())?)?;
            let mut observed=vec![exact(0.);extent];
            for i in 0..n{
                let row=rows[i].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual configuration inertia row")?;
                let mut demand=exact(0.);
                for (j,coefficient) in row.iter().enumerate(){
                    b.charge(32,c)?;
                    if i>j{
                        if coefficient!=&rows[j][i]{return Err("E_BINDING: independently signed configuration inertia must be structurally symmetric".into());}
                        observed[i*n+j]=observed[j*n+i];
                    }else{
                        observed[i*n+j]=interval::evaluate(coefficient,phase,program,b,c)?;
                    }
                    demand=demand.add(observed[i*n+j].mul(rhs[j]));
                }
                result.push(Some(demand));
            }
            if !interval::positive_definite_enclosure(&mut observed,n,b,c)?{
                return Err("E_EVIDENCE: actual articulated inertia did not prove positive at the exact original impact phase".into());
            }
        }else if let Some(rows)=inputs["inverseMass"]["matrix"].as_array().filter(|v|v.len()==n){
            result.extend(solve_inverse(rows,rhs,b,c)?.into_iter().map(Some));
        }else{
            let rows=inputs["inverseMass"]["diagonal"].as_array().filter(|v|v.len()==n)
                .ok_or("E_BINDING: actual full diagonal impulse inertia")?;
            for (i,row) in rows.iter().enumerate(){
                b.charge(32,c)?;
                let inverse=real(row)?;
                if inverse<0.{return Err("E_BINDING: nonnegative original inverse inertia".into());}
                result.push((inverse>0.).then(||rhs[i].div(exact(inverse))));
            }
        }
        Ok(result)
    })?;
    b.reserve(bytes(value.capacity(),std::mem::size_of::<Option<Range>>())?)?;
    Ok(value)
}

pub(super) fn observe(inputs:&Value,phase:&interval::State<'_>,pre:&[f64],post:&[f64],program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<(Range,&'static str)>{
    let n=pre.len();
    if n==0||n!=post.len(){return Err("E_BINDING: actual Cartesian impact energy phase extent".into());}
    if let Some(mass)=optional(inputs,"massMatrix"){
        let rows=mass["entries"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual direct impact mass entries")?;
        return Ok((kinetic_direct(rows,phase,pre,post,program,b,c)?,"direct-original-mass-at-exact-source-phase"));
    }
    let inverse=&inputs["inverseMass"];
    if let Some(rows)=inverse["matrix"].as_array().filter(|v|v.len()==n){
        return Ok((kinetic_inverse(rows,pre,post,b,c)?,"directed-independent-inverse-metric-elimination"));
    }
    let rows=inverse["diagonal"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual original Cartesian impact diagonal")?;
    let mut kinetic=exact(0.);
    for (i,row) in rows.iter().enumerate(){
        b.charge(64,c)?;
        let inverse=real(row)?;
        if inverse<0.{return Err("E_EVIDENCE: actual diagonal impact work coefficient".into());}
        if inverse==0.{continue;}
        kinetic=kinetic.add(change(pre[i],post[i]).mul(average(pre[i],post[i])).div(exact(inverse)));
    }
    Ok((kinetic,"fixed-diagonal-Cartesian-free-coordinates"))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    use serde_json::json;
    #[test]
    fn directed_dense_impact_work_observes_exact_original_cross_coordinate_coupling(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<19,1<<25);
        let pre=[-1.,0.5];let post=[2.,1.];
        let empty=|_:usize|->Result<Range>{Err("coordinate not enrolled".into())};
        let phase=interval::State{coordinate:&empty,velocity:&empty,time:Some(exact(0.))};
        let program=json!({"maximumExpressionDepth":16,"maximumExpressionNodes":32});
        for (source,expected) in [(json!({"inverseMass":{"matrix":[[0.5,0.125],[0.125,0.5]]}}),8./3.),
            (json!({"massMatrix":{"entries":[[2.,0.5],[0.5,3.]]}}),5.375)]{
            let (bounds,_)=observe(&source,&phase,&pre,&post,&program,&mut b,&c).unwrap();
            assert!(bounds.defined&&bounds.low<=expected&&bounds.high>=expected);
            assert!(bounds.high-bounds.low<1e-10);
        }
    }
}
