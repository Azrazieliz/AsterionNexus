//! Independently enclose exact-root Coulomb disks after proving that their
//! two-axis tangent Gram blocks decouple from every admitted normal and
//! each other. Each eligible block includes general anisotropic, coupled
//! in-plane SPD inertia; a true zero-velocity axis can be eliminated.
use super::*;

pub(super) struct Chart {pub(super) coefficient:f64,pub(super) rows:[Vec<f64>;2]}
pub(super) struct Resolved {
    pub(super) physical:[Range;2],pub(super) applied:[f64;2],pub(super) work:Range,pub(super) proof:Value,
}
fn ex(v:f64)->Range{Range::exact(v)}
fn bounds(v:Range)->[f64;2]{[v.low,v.high]}

pub(super) fn proper_frame(law:&Value,position:&[f64],limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        b.reserve(65536)?;
        let basis=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original projected tangent basis")?;
        let source=[&basis[0],&basis[1],&law["normalVector"]];
        let zero=||RationalGap::sparse([],BigInt::from(1u8));
        let mut frame:[[RationalGap;3];3]=std::array::from_fn(|_|std::array::from_fn(|_|zero()));
        for (i,row) in source.into_iter().enumerate(){
            let row=row.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original physical tangent world axes")?;
            for j in 0..3{frame[i][j]=exact_root_chart::jet(&row[j],position,None,limits,b,c)?;}
        }
        let dot=|a:&[RationalGap;3],z:&[RationalGap;3],b:&mut Budget|->Result<RationalGap>{
            let mut out=zero();
            for j in 0..3{
                let mut p=a[j].clone();p.multiply(z[j].clone(),1,b,c)?;out.add(p,false,b,c)?;
            }
            Ok(out)
        };
        for i in 0..3{
            for j in 0..=i{
                let value=dot(&frame[i],&frame[j],b)?;
                let proper=if i==j{value.numerators[0]==value.denominator}else{value.numerators[0].sign()==Sign::NoSign};
                if !proper{
                    return Err("E_EVIDENCE: original material tangents are not exactly orthonormal at the physical algebraic root".into());
                }
            }
        }
        let mut cross=std::array::from_fn(|_|zero());
        for i in 0..3{
            let j=(i+1)%3;let k=(i+2)%3;
            let mut a=frame[0][j].clone();a.multiply(frame[1][k].clone(),1,b,c)?;
            let mut z=frame[0][k].clone();z.multiply(frame[1][j].clone(),1,b,c)?;
            a.add(z,true,b,c)?;cross[i]=a;
        }
        let orientation=dot(&cross,&frame[2],b)?;
        if orientation.numerators[0]!=orientation.denominator{
            return Err("E_EVIDENCE: original projected tangent frame orientation at the algebraic root".into());
        }
        Ok(())
    })
}

fn exact_orthogonal(a:&[f64],z:&[f64],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(65536)?;
        let mut sum=BigInt::from(0u8);
        for (i,&x) in a.iter().enumerate(){
            b.charge(16,c)?;if x==0.{continue;}
            mass.row(i,|j,m,b|{
                let y=z[j];
                b.charge(if y==0.{24}else{4096},c)?;
                if y!=0.{sum+=dyadic_scaled(x)*dyadic_scaled(y)*dyadic_scaled(m);}
                Ok(())
            },b,c)?;
        }
        Ok(sum.sign()==Sign::NoSign)
    })
}
pub(super) fn independent(charts:&[Option<Chart>],normals:&[Vec<f64>],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for (i,chart) in charts.iter().enumerate(){
        let Some(chart)=chart else{continue;};
        if chart.rows.iter().any(|r|r.len()!=mass.len()){return Err("E_INVARIANT: original exact-root tangent size".into());}
        for row in &chart.rows{
            for normal in normals{
                if !exact_orthogonal(row,normal,mass,b,c)?{
                    return Ok(false);
                }
            }
            for other in charts[..i].iter().flatten(){
                for prior in &other.rows{
                    if !exact_orthogonal(row,prior,mass,b,c)?{
                        return Ok(false);
                    }
                }
            }
        }
    }
    Ok(true)
}
fn norm(v:[Range;2],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if v.iter().all(|v|v.defined&&v.low==0.&&v.high==0.){return Ok(ex(0.));}
    let sum=v[0].square().add(v[1].square());
    if !sum.defined{return Err("E_EVIDENCE: directed algebraic-event tangent norm is unresolved".into());}
    super::super::super::interval::sqrt_range(Range::interval(sum.low.max(0.),sum.high),b,c)
}
fn response(metric:[Range;3],incoming:[Range;2],multiplier:Range)->Result<[Range;2]>{
    let [a,h,z]=metric;
    let a=a.add(multiplier);let z=z.add(multiplier);
    let pivot=a.mul(z).sub(h.square());
    if !a.defined||a.low<=0.||!pivot.defined||pivot.low<=0.{
        return Err("E_EVIDENCE: physical algebraic-root tangent block is not independently positive definite".into());
    }
    let p=[h.mul(incoming[1]).sub(z.mul(incoming[0])).div(pivot),
        h.mul(incoming[0]).sub(a.mul(incoming[1])).div(pivot)];
    if p.iter().any(|v|!v.defined){return Err("E_EVIDENCE: physical algebraic-root tangent solution is unresolved".into());}
    Ok(p)
}
fn disk(metric:[Range;3],slip:[Range;2],radius:Range,sliding:bool,b:&mut Budget,c:&AtomicBool)->Result<([Range;2],Range)>{
    let free=response(metric,slip,ex(0.))?;
    let free_length=norm(free,b,c)?;
    if !free_length.defined||!radius.defined||radius.low<=0.{
        return Err("E_EVIDENCE: positive physical algebraic-root contact cone".into());
    }
    if !sliding{
        if free_length.high>radius.low{return Err("E_EVIDENCE: physical-root sticking is not proved within the authorized cone".into());}
        return Ok((free,ex(0.)));
    }
    if free_length.low<=radius.high{return Err("E_EVIDENCE: physical-root sliding is not strictly separated from sticking".into());}
    let mut ceiling=norm(slip,b,c)?.high/radius.low;
    if !ceiling.is_finite()||ceiling<=0.{return Err("E_NUMERIC: positive algebraic-root sliding multiplier search".into());}
    // Positivity of H for the original two-axis block implies that the
    // norm of -(H+eta I)^-1 u is strictly decreasing for nonzero u.
    // So certified inside and outside values really enclose its root.
    loop{
        b.charge(96,c)?;
        let trial=norm(response(metric,slip,ex(ceiling))?,b,c)?;
        if trial.defined&&trial.high<=radius.low{break;}
        ceiling*=2.;
        if !ceiling.is_finite(){return Err("E_EVIDENCE: cannot prove inside bound for physical sliding disk".into());}
    }
    let mut outside=0.;let mut maybe_inside=ceiling;
    let mut maybe_outside=0.;let mut inside=ceiling;
    for _ in 0..64{
        b.charge(128,c)?;
        let candidate=outside+0.5*(maybe_inside-outside);
        if outside<candidate&&candidate<maybe_inside{
            if norm(response(metric,slip,ex(candidate))?,b,c)?.low>radius.high{outside=candidate;}
            else{maybe_inside=candidate;}
        }
        let candidate=maybe_outside+0.5*(inside-maybe_outside);
        if maybe_outside<candidate&&candidate<inside{
            if norm(response(metric,slip,ex(candidate))?,b,c)?.high<=radius.low{inside=candidate;}
            else{maybe_outside=candidate;}
        }
    }
    let eta=Range::interval(outside,inside);
    if !eta.defined||eta.low<=0.{return Err("E_EVIDENCE: physical-root sliding multiplier not strictly positive".into());}
    Ok((response(metric,slip,eta)?,eta))
}

pub(super) fn observe(chart:&Chart,mass:&Inertia<'_>,incoming:&[Range],after:&[f64],normal:Range,
    nominal_normal:f64,representative:&Value,combined:Option<([Range;2],Range)>,limits:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Resolved>{
    if nominal_normal==0.{
        if !representative.is_null()||!normal.defined||normal.low!=0.||normal.high!=0.{
            return Err("E_BINDING: inactive algebraic-root Coulomb row has a witnessed tangent or normal impulse".into());
        }
        return Ok(Resolved{physical:[ex(0.);2],applied:[0.;2],work:ex(0.),proof:json!({"state":"inactive-contact","physicalTangentImpulseEnclosureNewtonSeconds":[[0.,0.],[0.,0.]]})});
    }
    let raw=representative["actualTangentImpulseNewtonSeconds"].as_array().filter(|v|v.len()==2)
        .ok_or("E_BINDING: actual algebraic-root representative Coulomb impulse components")?;
    let applied=[real(&raw[0])?,real(&raw[1])?];
    let sliding=match representative["kind"].as_str(){
        Some("sliding")=>true,Some("sticking")=>false,_=>return Err("E_BINDING: actual retained physical tangent branch".into()),
    };
    let mut rate=[ex(0.);2];let mut terminal_rate=[ex(0.);2];
    let null=chart.rows.each_ref().map(|row|row.iter().all(|v|*v==0.));
    for i in 0..mass.len(){
        b.charge(256,c)?;
        let x=ex(chart.rows[0][i]);let z=ex(chart.rows[1][i]);
        rate[0]=rate[0].add(x.mul(incoming[i]));rate[1]=rate[1].add(z.mul(incoming[i]));
        terminal_rate[0]=terminal_rate[0].add(x.mul(ex(after[i])));terminal_rate[1]=terminal_rate[1].add(z.mul(ex(after[i])));
    }
    let metric=[mass.pair(&chart.rows[0],&chart.rows[0],b,c)?,mass.pair(&chart.rows[0],&chart.rows[1],b,c)?,
        mass.pair(&chart.rows[1],&chart.rows[1],b,c)?];
    // With no actual Jacobian there is exactly zero material speed and
    // generalized impulse. Fix this unobservable dual component to zero.
    let mut solve_metric=metric;
    for i in 0..2{
        if null[i]{
            if applied[i]!=0.||!rate[i].defined||rate[i].low!=0.||rate[i].high!=0.{
                return Err("E_EVIDENCE: representative tangent changed a zero-speed source axis".into());
            }
            solve_metric[2*i]=ex(1.);
        }
    }
    let radius=ex(chart.coefficient).mul(normal);
    let actual_radius=ex(chart.coefficient).mul(ex(nominal_normal));
    let sampled_length=norm(applied.map(ex),b,c)?;
    let cone_defect=sampled_length.sub(actual_radius);
    if !cone_defect.defined||cone_defect.high>limits[1]||sliding&&cone_defect.low< -limits[1]{
        return Err("E_EVIDENCE: applied algebraic-root tangent violates the independent Coulomb disk".into());
    }
    let (physical,eta)=if let Some((load,eta))=combined{
        // A sticking load must stay inside the original disk. For sliding,
        // positive multiplier and the exact cone equation were solved in
        // the independently certified nonlinear active system.
        let magnitude=norm(load,b,c)?;
        if !radius.defined||radius.low<=0.||!magnitude.defined||!eta.defined||
            (sliding&&eta.low<=0.)||(!sliding&&(eta.low!=0.||eta.high!=0.||magnitude.high>radius.low)){
            return Err("E_EVIDENCE: exact-root coupled contact load is not proved in the actual Coulomb mode".into());
        }
        (load,eta)
    }else{disk(solve_metric,rate,radius,sliding,b,c)?};
    let mut work=ex(0.);
    for i in 0..2{
        bound(terminal_rate[i].add(eta.mul(ex(applied[i]))),limits[0],"physical-root tangent stationarity")?;
        work=work.add(rate[i].add(terminal_rate[i]).mul(ex(0.5)).mul(ex(applied[i])));
    }
    let allowed_work=limits[0]*actual_radius.high;
    if !work.defined||!allowed_work.is_finite()||work.high>allowed_work{
        return Err("E_EVIDENCE: applied algebraic-root Coulomb impulse creates material work".into());
    }
    Ok(Resolved{physical,applied,work,proof:json!({
        "state":if sliding{"sliding"}else{"sticking"},"independentOriginalTangentJacobian":chart.rows,
        "trueZeroVelocityTangentAxes":null,"exactMetricDecouplingProved":combined.is_none(),
        "jointNormalTangentStickSolve":combined.is_some()&&!sliding,"jointNormalTangentSlidingSolve":combined.is_some()&&sliding,"originalProperWorldTangentFrameExact":true,
        "tangentMetricPackedEnclosures":metric.map(bounds),"actualPhysicalConeRadiusEnclosure":bounds(radius),
        "physicalTangentImpulseEnclosureNewtonSeconds":physical.map(bounds),"physicalRootMultiplierEnclosure":bounds(eta),
        "physicalRootIncomingTangentSpeedBounds":rate.map(bounds),"representativeTangentImpulseNewtonSeconds":applied,
        "representativePhysicalRootTangentWorkBoundsJoules":bounds(work)})})
}

#[cfg(test)]
mod authored_fixture{
    use super::*;
    #[test]
    fn exact_root_disk_independently_bounds_non_isotropic_sliding_and_rejects_stick()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let metric=[ex(2.),ex(0.25),ex(4.)];let slip=[ex(1.3),ex(2.475)];
        let (p,eta)=disk(metric,slip,ex(0.5),true,&mut b,&cancel)?;
        assert!(eta.low<=2.&&eta.high>=2.);
        assert!(p[0].low<=-0.3&&p[0].high>=-0.3);
        assert!(p[1].low<=-0.4&&p[1].high>=-0.4);
        assert!(disk(metric,slip,ex(0.5),false,&mut b,&cancel).is_err());
        Ok(())
    }
}
