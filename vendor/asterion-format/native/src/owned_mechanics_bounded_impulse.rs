//! Independent interval proof of physical normal impulses at an algebraic
//! event. The representative solver's support is only a hypothesis. The
//! original continuous force velocities and actual signed Jacobians determine
//! the physical Gram matrix, compressive loads and inactive normal slack.
use super::*;

pub(super) struct Proof {
    pub(super) contacts:Vec<Value>,
    pub(super) gram:Vec<Vec<[f64;2]>>,
    pub(super) combined:Value,
    pub(super) branches_proven:bool,
    pub(super) branch_evidence:Value,
    pub(super) post_error:f64,
    pub(super) normal_error:f64,
    pub(super) momentum_error:f64,
    pub(super) work:Value,
}
fn ex(v:f64)->Range{Range::exact(v)}
fn bounds(v:Range)->[f64;2]{[v.low,v.high]}

fn interval_active_solve(gram:&[Range],n:usize,active:&[usize],demand:&[Range],b:&mut Budget,c:&AtomicBool)
    ->Result<Vec<Range>>{
    let m=active.len();
    let mut lower=vec![ex(0.);m.checked_mul(m).ok_or("E_LIMIT: physical active contact factor extent")?];
    let mut diagonal=vec![ex(0.);m];
    // Symmetric LDL^T with directed interval operations. A strictly
    // positive enclosure for every pivot proves an invertible, positive
    // active kinetic Gram block, not just convergence of the nominal LCP.
    for i in 0..m{
        for j in 0..=i{
            let mut element=gram[active[i]*n+active[j]];
            for k in 0..j{
                b.charge(96,c)?;
                let cross=if i==j{lower[i*m+k].square()}else{lower[i*m+k].mul(lower[j*m+k])};
                element=element.sub(cross.mul(diagonal[k]));
            }
            if i==j{
                if !element.defined||element.low<=0.{
                    return Err("E_EVIDENCE: exact-root active contact Gram does not prove a positive independent pivot".into());
                }
                diagonal[i]=element;lower[i*m+i]=ex(1.);
            }else{
                lower[i*m+j]=element.div(diagonal[j]);
            }
        }
        b.charge(48,c)?;
    }
    let mut x=vec![ex(0.);m];
    for i in 0..m{
        let mut v=demand[active[i]];
        for j in 0..i{b.charge(64,c)?;v=v.sub(lower[i*m+j].mul(x[j]));}
        x[i]=v;
    }
    for i in 0..m{b.charge(48,c)?;x[i]=x[i].div(diagonal[i]);}
    for i in (0..m).rev(){
        for j in i+1..m{b.charge(64,c)?;x[i]=x[i].sub(lower[j*m+i].mul(x[j]));}
        if !x[i].defined{
            return Err("E_EVIDENCE: exact-root active kinetic block produced an unbounded load".into());
        }
    }
    let mut loads=vec![ex(0.);n];
    for (i,&j) in active.iter().enumerate(){loads[j]=x[i];}
    Ok(loads)
}

fn column_pair(a:&[f64],z:&[f64],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    mass.pair(a,z,b,c)
}

fn rate(row:&[f64],incoming:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut total=ex(0.);
    for (&g,&u) in row.iter().zip(incoming){b.charge(96,c)?;total=total.add(ex(g).mul(u));}
    Ok(total)
}
#[path="owned_mechanics_bounded_coupled_slide.rs"]mod coupled_slide;
#[path="owned_mechanics_bounded_coulomb_uniqueness.rs"]mod coulomb_uniqueness;

struct Joint {normals:Vec<Range>,tangents:Vec<Option<([Range;2],Range)>>,proof:Value}
fn joint_sticking(normals:&[Vec<f64>],tangents:&[Option<tangent_impulse::Chart>],active:&[usize],demand:&[Range],
    incoming:&[Range],representatives:Option<&[&Value]>,mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<Joint>{
    let maximum=active.len().checked_mul(3).ok_or("E_LIMIT: combined algebraic-contact row extent")?;
    let square=maximum.checked_mul(maximum).ok_or("E_LIMIT: combined algebraic-contact Gram size")?;
    b.reserve(bytes(square,256)?.checked_add(bytes(maximum,4096)?).ok_or("E_LIMIT: algebraic coupled stick accounting")?)?;
    let mut jacobians:Vec<(&[f64],usize,Option<usize>,Range)>=Vec::new();jacobians.try_reserve_exact(maximum)?;
    for &i in active{
        b.charge(72,c)?;
        jacobians.push((&normals[i],i,None,demand[i]));
        let Some(tangent)=tangents[i].as_ref()else{continue;};
        if representatives.is_some_and(|v|v[i]["kind"]!="sticking"){
            return Err("E_UNIDENTIFIED: jointly coupled algebraic Coulomb slip needs independent nonlinear disk enclosure".into());
        }
        for axis in 0..2{
            let row=&tangent.rows[axis];
            if row.iter().all(|v|*v==0.){continue;}
            jacobians.push((row,i,Some(axis),rate(row,incoming,b,c)?.neg()));
        }
    }
    let n=jacobians.len();
    let mut gram=vec![ex(0.);n.checked_mul(n).ok_or("E_LIMIT: actual combined algebraic-contact rows")?];
    for i in 0..n{
        for j in 0..=i{
            let value=column_pair(jacobians[i].0,jacobians[j].0,mass,b,c)?;
            gram[i*n+j]=value;gram[j*n+i]=value;
        }
    }
    let rhs=jacobians.iter().map(|row|row.3).collect::<Vec<_>>();
    let every=(0..n).collect::<Vec<_>>();
    let load=interval_active_solve(&gram,n,&every,&rhs,b,c)?;
    let mut normal=vec![ex(0.);normals.len()];
    let mut tangent=tangents.iter().map(|v|v.as_ref().map(|_|([ex(0.);2],ex(0.)))).collect::<Vec<_>>();
    let mut rows=Vec::new();rows.try_reserve_exact(n)?;
    for ((_,i,axis,rhs),load) in jacobians.into_iter().zip(load){
        b.charge(96,c)?;
        if let Some(axis)=axis{
            tangent[i].as_mut().ok_or("E_INVARIANT: actual combined tangential impulse")?.0[axis]=load;
        }else{normal[i]=load;}
        rows.push(json!({"sourceConstraintIndex":i,"tangentAxis":axis,"signedVelocityDemand":bounds(rhs),"actualImpulse":bounds(load)}));
    }
    let gram=gram.chunks(n).map(|row|row.iter().copied().map(bounds).collect::<Vec<_>>()).collect::<Vec<_>>();
    Ok(Joint{normals:normal,tangents:tangent,proof:json!({"state":"exact-root-coupled-sticking-gram",
        "independentPositiveActiveGram":true,"normalAndOriginalTangentRows":rows,"allEffectiveMassEnclosures":gram})})
}

pub(super) fn observe(normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],independent_disks:bool,mass:&Inertia<'_>,incoming:&[Range],actual_after:&[f64],requests:&[Value],
    observed:&[Value],tangents:&Value,limits:[f64;3],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Proof>{
    let n=normals.len();let d=mass.len();
    if n==0||charts.len()!=n||requests.len()!=n||observed.len()!=n||incoming.len()!=d||actual_after.len()!=d||
        normals.iter().any(|row|row.len()!=d){return Err("E_INVARIANT: physical bounded contact proof extent".into());}
    let cells=n.checked_mul(n).ok_or("E_LIMIT: coupled physical-root Gram size")?;
    let result=b.with_live_scope(|b|{
        b.reserve(bytes(cells,128)?.checked_add(bytes(n,6144)?)
            .and_then(|v|v.checked_add(bytes(d,128).ok()?))
            .and_then(|v|v.checked_add(bytes(n.checked_mul(d)?,128).ok()?)).ok_or("E_LIMIT: coupled physical root proof storage")?)?;
        let mut rate=vec![ex(0.);n];
        let mut demand=vec![ex(0.);n];
        let mut sampled_after=vec![ex(0.);n];
        let mut sampled_load=vec![0.;n];
        let mut active=Vec::new();active.try_reserve_exact(n)?;
        let mut gram=vec![ex(0.);cells];
        for i in 0..n{
            if observed[i]["signedConstraint"]!=requests[i]["constraint"]{
                return Err("E_BINDING: representative impulse observations do not cover the exact originating constraint roster".into());
            }
            let e=real(&requests[i]["restitution"])?;
            let lambda=real(&observed[i]["impulseNewtonSeconds"])?;
            if !(0.0..=1.0).contains(&e)||lambda<0.{return Err("E_EVIDENCE: authored restitution or sampled normal impulse".into());}
            sampled_load[i]=lambda;
            if lambda>0.{active.push(i);}
            for j in 0..d{
                b.charge(96,c)?;
                rate[i]=rate[i].add(incoming[j].mul(ex(normals[i][j])));
                sampled_after[i]=sampled_after[i].add(ex(actual_after[j]).mul(ex(normals[i][j])));
            }
            if !rate[i].defined||rate[i].high>=0.{
                return Err("E_EVIDENCE: coupled physical-root contact does not prove independently inward material speed".into());
            }
            demand[i]=ex(-1.).sub(ex(e)).mul(rate[i]);
            for k in 0..=i{
                let v=column_pair(&normals[i],&normals[k],mass,b,c)?;
                gram[i*n+k]=v;gram[k*n+i]=v;
            }
        }
        if active.is_empty(){return Err("E_EVIDENCE: no compressive actual physical-root contact".into());}
        let mut normal_error=0f64;
        let mut work=ex(0.);
        let mut contacts=Vec::new();let mut disks=Vec::new();
        contacts.try_reserve_exact(n)?;disks.try_reserve_exact(n)?;
        let tangent_catalog=match tangents{
            Value::Null=>&[][..],Value::Array(rows)=>rows.as_slice(),Value::Object(_)=>std::slice::from_ref(tangents),
            _=>return Err("E_BINDING: actual representative tangent receipt roster".into()),
        };
        let mut tangent_count=0usize;
        let mut representatives=Vec::new();representatives.try_reserve_exact(n)?;
        for (i,request) in requests.iter().enumerate(){
            let mut representative=None;
            if charts[i].is_some(){
                for row in tangent_catalog{
                    b.charge(32,c)?;
                    if row["signedConstraint"]==request["constraint"]&&representative.replace(row).is_some(){
                        return Err("E_BINDING: duplicate actual original Coulomb contact tangent receipt".into());
                    }
                }
            }
            tangent_count+=usize::from(representative.is_some());
            representatives.push(representative.unwrap_or(&Value::Null));
        }
        if tangent_count!=tangent_catalog.len(){
            return Err("E_BINDING: representative Coulomb tangent receipt outside actual bounded source roster".into());
        }
        let joint=if independent_disks{None}else if active.iter().any(|&i|charts[i].is_some()&&representatives[i]["kind"]=="sliding"){
            Some(coupled_slide::solve(normals,charts,&active,&demand,incoming,actual_after,&sampled_load,&representatives,mass,b,c)?)
        }else{Some(joint_sticking(normals,charts,&active,&demand,incoming,Some(&representatives),mass,b,c)?)};
        let candidate;
        let ideal=if let Some(joint)=joint.as_ref(){&joint.normals}else{
            candidate=interval_active_solve(&gram,n,&active,&demand,b,c)?;
            &candidate
        };
        for &i in &active{
            if !ideal[i].defined||ideal[i].low<=0.{
                return Err("E_EVIDENCE: claimed active physical-root normal impulse is not strictly compressive".into());
            }
        }
        for i in 0..n{
            let mut physical_slack=demand[i].neg();
            for j in 0..n{
                b.charge(64,c)?;physical_slack=physical_slack.add(gram[i*n+j].mul(ideal[j]));
                if let (Some(joint),Some(chart))=(joint.as_ref(),charts[j].as_ref()){
                    let (impulses,_)=joint.tangents[j].ok_or("E_INVARIANT: actual combined contact tangents")?;
                    for axis in 0..2{
                        if impulses[axis].low==0.&&impulses[axis].high==0.{continue;}
                        let gain=column_pair(&normals[i],&chart.rows[axis],mass,b,c)?;
                        physical_slack=physical_slack.add(gain.mul(impulses[axis]));
                    }
                }
            }
            let support=sampled_load[i]>0.;
            if !physical_slack.defined||(!support&&physical_slack.low<0.){
                return Err("E_EVIDENCE: proposed inactive physical-root contact does not prove complementarity slack".into());
            }
            let sampled_slack=sampled_after[i].add(rate[i].mul(ex(real(&requests[i]["restitution"])?)));
            if !sampled_slack.defined||sampled_slack.low< -limits[0]||
                !sampled_after[i].defined||sampled_after[i].low< -limits[0]{
                return Err("E_EVIDENCE: physical-root representative closing speed or negative restitution slack".into());
            }
            normal_error=normal_error.max(if support{bound(sampled_slack,limits[0],"physical-root restitution")?}
                else{(-sampled_slack.low).max(0.)});
            work=work.add(rate[i].add(sampled_after[i]).mul(ex(0.5)).mul(ex(sampled_load[i])));
            let mut tangent_proof=Value::Null;
            let resolved=if let Some(source)=&charts[i]{
                let combined=joint.as_ref().and_then(|v|v.tangents[i]);
                let mut solved=tangent_impulse::observe(source,mass,incoming,actual_after,ideal[i],sampled_load[i],
                    representatives[i],combined,[limits[0],limits[1]],b,c)?;
                work=work.add(solved.work);
                tangent_proof=std::mem::take(&mut solved.proof);
                Some(solved)
            }else{None};
            disks.push(resolved);
            contacts.push(json!({"signedConstraint":requests[i]["constraint"],
                "exactNormalDerivative":normals[i],"effectiveInverseMassEnclosure":bounds(gram[i*n+i]),
                "actualImpulseEnclosureNewtonSeconds":bounds(ideal[i]),"activePhysicalRootSupport":support,
                "physicalRootIncomingNormalSpeed":bounds(rate[i]),
                "physicalRootComplementaritySlack":bounds(physical_slack),
                "representativePhysicalRootRestitutionResidual":bounds(sampled_slack),
                "independentPhysicalCoulombTangentProof":tangent_proof}));
        }
        let mut energy=ex(0.);
        let mut post_error=ex(0.);
        let mut momentum_error=ex(0.);
        b.reserve(bytes(d,8*std::mem::size_of::<Range>())?)?;
        let mut physical_wrenches=vec![ex(0.);d];
        let mut sampled_wrenches=vec![ex(0.);d];
        for i in 0..d{
            let mut physical_wrench=ex(0.);
            let mut sampled_wrench=ex(0.);
            for j in 0..n{
                b.charge(128,c)?;
                let g=ex(normals[j][i]);
                physical_wrench=physical_wrench.add(g.mul(ideal[j]));
                sampled_wrench=sampled_wrench.add(g.mul(ex(sampled_load[j])));
                if let (Some(chart),Some(disk))=(&charts[j],&disks[j]){
                    for axis in 0..2{
                        b.charge(128,c)?;
                        let g=ex(chart.rows[axis][i]);
                        physical_wrench=physical_wrench.add(g.mul(disk.physical[axis]));
                        sampled_wrench=sampled_wrench.add(g.mul(ex(disk.applied[axis])));
                    }
                }
            }
            physical_wrenches[i]=physical_wrench;sampled_wrenches[i]=sampled_wrench;
        }
        if let Inertia::Diagonal(values)=mass{
            // Preserve the established diagonal physical receipt and
            // operation order for already retained continuation records.
            for i in 0..d{
                b.charge(128,c)?;
                let inverse=ex(real(&values[i])?);
                let actual=ex(actual_after[i]);
                let true_after=incoming[i].add(inverse.mul(physical_wrenches[i]));
                add_error(&mut post_error,actual.sub(true_after),limits[2],"full-state postimpact velocity error")?;
                let residual=actual.sub(incoming[i]).div(inverse).sub(sampled_wrenches[i]);
                add_error(&mut momentum_error,residual,limits[1],"full-state physical-root momentum")?;
                energy=energy.add(actual.square().sub(incoming[i].square()).div(ex(2.).mul(inverse)));
            }
        }else{
            let after=actual_after.iter().copied().map(ex).collect::<Vec<_>>();
            let jump=after.iter().zip(incoming).map(|(z,a)|z.sub(*a)).collect::<Vec<_>>();
            let mut momentum_jump=vec![ex(0.);d];mass.momentum(&jump,&mut momentum_jump,b,c)?;
            let mut momentum_after=vec![ex(0.);d];mass.momentum(&after,&mut momentum_after,b,c)?;
            let mut momentum_before=vec![ex(0.);d];mass.momentum(incoming,&mut momentum_before,b,c)?;
            for i in 0..d{
                b.charge(256,c)?;
                let true_after=incoming[i].add(mass.inverse_product(i,&physical_wrenches,b,c)?);
                add_error(&mut post_error,after[i].sub(true_after),limits[2],"full-state postimpact velocity error")?;
                let residual=momentum_jump[i].sub(sampled_wrenches[i]);
                add_error(&mut momentum_error,residual,limits[1],"full-state physical-root momentum")?;
                energy=energy.add(ex(0.5).mul(after[i].mul(momentum_after[i]).sub(incoming[i].mul(momentum_before[i]))));
            }
        }
        let work_proof=if let Some(value)=optional(policy,"maximumImpactWorkResidualJoules"){
            let tolerance=real(value)?;
            if tolerance<=0.{return Err("E_SCOPE: positive physical root work tolerance".into());}
            let residual=bound(energy.sub(work),tolerance,"physical-root work balance")?;
            if !work.defined||work.high>tolerance{return Err("E_EVIDENCE: closed stationary root impulse creates material energy".into());}
            json!({"energyChangeJoules":bounds(energy),"relativeWorkJoules":bounds(work),"residualUpperJoules":residual})
        }else{Value::Null};
        let gram=gram.chunks(n).map(|row|row.iter().copied().map(bounds).collect()).collect();
        let combined=joint.map(|v|v.proof).unwrap_or(Value::Null);
        let mut branches=coulomb_uniqueness::observe(normals,charts,mass,b,c)?;
        let branch_bytes=super::super::super::held(&branches.report,b,c)?;
        b.reserve(branch_bytes)?;
        if !branches.proved{
            coulomb_uniqueness::observe_sticking_alternatives(&mut branches,normals,charts,&active,&representatives,
                &demand,incoming,mass,size(&policy["maximumIntervals"])?,b,c)?;
        }
        Ok(Proof{contacts,gram,combined,branches_proven:branches.proved,branch_evidence:branches.report,post_error:post_error.high,normal_error,
            momentum_error:momentum_error.high,work:work_proof})
    })?;
    let retained=result.contacts.iter().try_fold(0u64,|sum,contact|->Result<u64>{
        sum.checked_add(super::super::super::held(contact,b,c)?).ok_or_else(||"E_LIMIT: retained coupled root contact evidence".into())
    })?;
    let joint=super::super::super::held(&result.combined,b,c)?;
    let branches=super::super::super::held(&result.branch_evidence,b,c)?;
    b.reserve(retained.checked_add(bytes(cells,16)?).and_then(|v|v.checked_add(bytes(n,24).ok()?))
        .and_then(|v|v.checked_add(joint)).and_then(|v|v.checked_add(branches)).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: retained coupled physical-root proof")?)?;
    Ok(result)
}
