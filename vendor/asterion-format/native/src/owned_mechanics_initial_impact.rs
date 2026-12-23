//! An instantaneous, source-bound frictionless restitution impulse at the
//! beginning of a nonrepeating native clip. The subsequent path has its
//! real post-impact velocity; the discontinuity stays a separate witness.
use super::{bytes,expression,friction,interval,metric::Metric,optional,real,size,Budget,Result,Value};
use crate::native_geometry::exact_triangle_envelopes;
use serde_json::json;
use std::{cmp::Ordering,sync::atomic::AtomicBool};

fn exact(v:f64)->interval::Range{interval::Range::exact(v)}
fn position_only(root:&Value,exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let max_depth=size(&program["maximumExpressionDepth"])?;
    let max_nodes=size(&program["maximumExpressionNodes"])?;
    fn walk(e:&Value,depth:usize,seen:&mut usize,bounds:[usize;2],exact_clock:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(4,c)?;*seen=seen.checked_add(1).ok_or("E_LIMIT: initial impact position expression")?;
        if depth>bounds[0]||*seen>bounds[1]{return Err("E_LIMIT: proven position-only impact expression".into());}
        if e["op"]=="velocity"{return Err("E_EVIDENCE: geometry cannot move at a velocity impulse".into());}
        if e["op"]=="time"&&!exact_clock{
            return Err("E_UNIDENTIFIED: a projected floating clock cannot certify exact time-dependent finite contact".into());
        }
        if let Some(args)=e["args"].as_array(){for arg in args{walk(arg,depth+1,seen,bounds,exact_clock,b,c)?;}}
        Ok(())
    }
    let mut seen=0;
    walk(root,0,&mut seen,[max_depth,max_nodes],exact_clock,b,c)
}
pub(super) fn rest_position(expression:&Value,state:expression::State<'_>,exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    position_only(expression,exact_clock,program,b,c)?;
    let (value,derivative)=expression::sparse(expression,state,program,b,c)?;
    if !derivative.velocity.is_empty(){return Err("E_EVIDENCE: geometry cannot move instantaneously as a function of impact velocity".into());}
    let bytes=derivative.bytes()?;drop(derivative);b.release(bytes);
    super::affine_impact::prove_exact_impact_vertex(expression,state.coordinates,state.time,value,program,b,c)?;
    Ok(value)
}
fn impact_surface(binding:&Value,geometry:&Value,state:expression::State<'_>,exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<([[f64;3];3],f64)>{
    let source=geometry["triangles"].as_array().ok_or("E_BINDING: initial impact triangle universe")?;
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: initial impact coordinate universe")?;
    let mut resolved=None;
    for triangle in source{
        b.charge(32,c)?;
        if triangle["source"]==*binding&&resolved.replace(triangle).is_some(){
            return Err("E_BINDING: more than one actual initial impact triangle has the same source identity".into());
        }
    }
    let row=resolved.ok_or("E_BINDING: actual bound initial impact triangle was not found")?;
    let ids=row["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: initial impact triangle shape")?;
    let radius=real(&row["thickness"])?;
    if radius<0.{return Err("E_RANGE: actual bound initial impact thickness".into());}
    let mut triangle=[[0.;3];3];
    for i in 0..3{
        let vertex=vertices.get(size(&ids[i])?).ok_or("E_BINDING: initial impact vertex not found")?;
        let expr=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual initial impact world expression")?;
        for j in 0..3{triangle[i][j]=rest_position(&expr[j],state,exact_clock,program,b,c)?;}
    }
    Ok((triangle,radius))
}
fn anchor(row:&Value)->Result<[f64;3]>{
    let values=row["barycentric"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual initial impact material anchor")?;
    let result=[real(&values[0])?,real(&values[1])?,real(&values[2])?];
    if result.iter().any(|v|*v<0.){return Err("E_RANGE: actual positive material anchor coordinate".into());}Ok(result)
}
/// The ordinary exact envelope proves the anchor separation length.
/// Independently check that this same anchor difference follows the
/// positive oriented second-face normal, not another nearest feature or
/// the back of the sheet. No normalized floating gap is used as proof.
fn oriented_exact_anchor(first:[[f64;3];3],second:[[f64;3];3],anchors:[[f64;3];2],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    use num_bigint::{BigInt,Sign};
    use super::affine_impact::dyadic_scaled as dyadic;
    b.with_live_scope(|b|{
        b.reserve(65536)?;b.charge(24576,c)?;
        let v1:[BigInt;3]=std::array::from_fn(|i|dyadic(second[1][i])-dyadic(second[0][i]));
        let v2:[BigInt;3]=std::array::from_fn(|i|dyadic(second[2][i])-dyadic(second[0][i]));
        let cross=|a:&[BigInt;3],z:&[BigInt;3]|-> [BigInt;3]{
            std::array::from_fn(|axis|{
                let i=(axis+1)%3;let j=(axis+2)%3;
                &a[i]*&z[j]-&a[j]*&z[i]
            })
        };
        let normal=cross(&v1,&v2);
        if normal.iter().all(|v|v.sign()==Sign::NoSign){return Ok(false);}
        let difference:[BigInt;3]=std::array::from_fn(|i|{
            (0..3).map(|k|dyadic(anchors[0][k])*dyadic(first[k][i])-dyadic(anchors[1][k])*dyadic(second[k][i]))
                .fold(BigInt::from(0u8),|a,z|a+z)
        });
        if cross(&normal,&difference).iter().any(|v|v.sign()!=Sign::NoSign){return Ok(false);}
        let dot=normal.iter().zip(difference).map(|(x,z)|x*z).fold(BigInt::from(0u8),|a,z|a+z);
        Ok(dot.sign()!=Sign::Minus)
    })
}

#[path="owned_mechanics_impact_lcp.rs"]mod complementarity;
/// Only numerical complementarity is shared with the impact solver;
/// endpoint position multipliers confer no impulse or restitution authority.
pub(super) fn project_finite_normal_block(matrix:&[f64],demand:&[f64],tolerance:f64,iterations:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let n=demand.len();
    if n<2||matrix.len()!=n.checked_mul(n).ok_or("E_LIMIT: actual finite normal block")?||
        tolerance<=0.||!tolerance.is_finite()||iterations==0{
        return Err("E_TYPE: actual bounded positional complementarity data".into());
    }
    if !complementarity::strongly_monotone(matrix,n,b,c)?{return Ok(None);}
    if demand.iter().all(|v|*v<=tolerance){
        b.reserve(bytes(n,8)?)?;
        return Ok(Some(vec![0.;n]));
    }
    match complementarity::solve_admitted(matrix,demand,tolerance,iterations,b,c){
        Ok(loads)=>Ok(Some(loads)),
        Err(error) if {
            let code=error.to_string();
            code.starts_with("E_EVIDENCE:")||code.starts_with("E_UNIDENTIFIED:")
        }=>Ok(None),
        Err(error)=>Err(error),
    }
}

#[path="owned_mechanics_impact_work_metric.rs"]mod work_metric;
#[path="owned_mechanics_impact_contraction.rs"]mod impact_contraction;

fn coupled_contact_limit(program:&Value)->Result<usize>{
    let maximum=optional(&program["frictionSolve"],"maximumCoupledContacts").map(size).transpose()?.unwrap_or(8);
    if maximum==0{return Err("E_LIMIT: positive signed simultaneous Coulomb block extent".into());}
    Ok(maximum)
}

pub(super) const MIXED_MANIFOLD:&str="asterion.native-initial-mixed-impact-manifold/1";

/// A mixed source law types every member, not only the whole event clock.
pub(super) fn contact_uses_coulomb(law:&Value,request:&Value)->Result<bool>{
    if law["schema"]==MIXED_MANIFOLD{
        return match request["tangentLaw"].as_str(){
            Some("coulomb")=>Ok(true),
            Some("frictionless")=>Ok(false),
            _=>Err("E_BINDING: exact per-contact tangent law in a mixed manifold".into()),
        };
    }
    Ok(law["schema"]=="asterion.native-initial-coulomb-contact-impact/1"||
        law["schema"]=="asterion.native-initial-coulomb-impact-manifold/1")
}

fn bind_contact<'a>(inputs:&'a Value,id:&str,coulomb:bool,original:expression::State<'_>,exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<(&'a Value,&'a Value,expression::SparseGradient)>{
        let constraints=inputs["constraints"].as_array().ok_or("E_BINDING: actual impact constraint catalog")?;
        let mut candidate=None;
        for constraint in constraints{
            b.charge(32,c)?;
            if constraint["id"]==id&&candidate.replace(constraint).is_some(){
                return Err("E_BINDING: duplicate signed initial impact constraint".into());
            }
        }
        let constraint=candidate.ok_or("E_BINDING: exact source impact relation not found")?;
        let geometry=&inputs["collisionGeometry"];
        if super::friction::uses_incremental_transport(&constraint["friction"]){
        return Err("E_SCOPE: finite-step incremental material friction does not authorize an instantaneous impact law".into());
    }
    let coefficient=real(&constraint["friction"]["coefficient"])?;
        if (coulomb&&coefficient<=0.)||(!coulomb&&coefficient!=0.){
            return Err("E_SCOPE: actual material friction contradicts the signed impact law".into());
        }
        if !friction::independently_admits_boundary(constraint,geometry,b,c)?{
            return Err("E_SCOPE: actual authored impact requires its own independently verified rigid triangle-pair law".into());
        }
        let binding=&constraint["friction"]["geometryBinding"];
        if binding["first"]["component"]==binding["second"]["component"]{
            return Err("E_SCOPE: initial impulse must bind distinct actual material components".into());
        }
        let anchors=[anchor(&binding["anchors"]["first"])?,anchor(&binding["anchors"]["second"])?];
        let rotation=super::cartesian_face_slide::impact_chart(&constraint["friction"])?;
        if let Some(chart)=rotation.filter(|chart|chart.impact_pivot_corner.is_some()){
            let corner=chart.impact_pivot_corner.ok_or("E_INVARIANT: exact independently rotating pivot")?;
            if !exact_clock||coulomb||binding["normal"]!="oriented-second-face"||
                anchors[0]!=std::array::from_fn::<_,3,_>(|i|if i==corner{1.}else{0.})||
                !anchors[1].iter().all(|v|*v>0.&&*v<1.){
                return Err("E_SCOPE: located original independent frictionless pivot and exact finite support anchors".into());
            }
            let corners=super::affine_impact::original_signed_finite_corners(geometry,binding,b,c)?;
            let points=std::array::from_fn(|i|std::array::from_fn(|axis|&corners[i/3][i%3][axis]));
            let (point,support)=super::rotating_face::exact_independent_pivot_contact(points,chart,original,program,b,c)?;
            if !crate::native_geometry::exact_barycentric_point(point,support,anchors[1],b,c)?{
                return Err("E_EVIDENCE: actual independent rotating pivot is not at the signed finite original support".into());
            }
        }else{
            let (first,second,radius_a,radius_z)=if let Some(chart)=rotation{
                if !exact_clock{return Err("E_CLOCK: actual proper-carrier finite impact needs a located exact source-clock key".into());}
                let corners=super::affine_impact::original_signed_finite_corners(geometry,binding,b,c)?;
                let points=std::array::from_fn(|i|std::array::from_fn(|axis|&corners[i/3][i%3][axis]));
                let [first,second]=super::rotating_face::exact_local_impact_pose(points,chart,original,program,b,c)?;
                (first,second,0.,0.)
            }else{
                let (first,radius_a)=impact_surface(&binding["first"],geometry,original,exact_clock,program,b,c)?;
                let (second,radius_z)=impact_surface(&binding["second"],geometry,original,exact_clock,program,b,c)?;
                (first,second,radius_a,radius_z)
            };
            let exact_surface=exact_triangle_envelopes(first,second,[radius_a,radius_z],None,Some(anchors),b,c)?;
            let oriented=if let Some(edge)=super::edge_impact_binding::EdgeBinding::from_source(binding)?{
                if !super::edge_impact_binding::transient(constraint,program)||!exact_clock||radius_a!=0.||radius_z!=0.{
                    return Err("E_SCOPE: actual transient edge impulse needs its exact signed original finite source grant".into());
                }
                super::edge_impact_binding::exact_witness(first,second,edge.starts,b,c)?
                    .is_some_and(|proved|proved.binding==edge&&proved.weights==anchors)
            }else{oriented_exact_anchor(first,second,anchors,b,c)?};
            if exact_surface.thickness!=Ordering::Equal||!exact_surface.author_anchors_at_minimum||!oriented{
                return Err("E_EVIDENCE: actual enrolled impact anchors are not at an exact oriented finite surface envelope contact".into());
            }
        }
        let equation=&constraint["expression"];
        position_only(equation,exact_clock,program,b,c)?;
        let (gap,gradient)=expression::sparse(equation,original,program,b,c)?;
        if !gap.is_finite()||gradient.coordinates.is_empty()||!gradient.velocity.is_empty(){
            return Err("E_EVIDENCE: initial contact equation has no active velocity-independent normal".into());
        }
    Ok((constraint,binding,gradient))
}
struct Contact<'a>{id:&'a str,restitution:f64,equation:&'a Value,constraint:&'a Value,binding:&'a Value,gradient:expression::SparseGradient,
    direction:Vec<(usize,f64)>,inverse_mass:f64,rate:f64,coulomb:bool}

fn solve_frictional_block<'a>(contacts:&[&Contact<'a>],metric:&Metric,original:expression::State<'_>,tolerance:f64,
    clock:interval::Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Vec<Option<super::impact_friction::Tangent<'a>>>,Vec<f64>,Option<f64>)>{
    let maximum=size(&program["frictionSolve"]["maximumIterations"])?;
    let n=original.velocity.len();
    if maximum==0||contacts.is_empty()||contacts.len()>coupled_contact_limit(program)?{
        return Err("E_SCOPE: actual bounded simultaneous Coulomb contact grant".into());
    }
    let contraction=if contacts.len()>8{Some(impact_contraction::certify(contacts,metric,original,clock,program,b,c)?)}else{None};
    b.reserve(bytes(n,64)?.checked_add(bytes(contacts.len(),1024)?)
        .and_then(|v|v.checked_add(bytes(n.checked_mul(contacts.len())?,8).ok()?))
        .ok_or("E_LIMIT: actual moving tangent manifold worksets")?)?;
    let mut increments=vec![vec![0.;n];contacts.len()];
    let mut impulses=vec![0.;contacts.len()];
    let mut tangents=(0..contacts.len()).map(|_|None).collect::<Vec<_>>();
    let mut after=original.velocity.to_vec();
    for _ in 0..maximum{
        let mut change=0f64;
        for (i,contact) in contacts.iter().enumerate(){
            b.charge(72,c)?;
            let mut base=original.velocity.to_vec();
            for (j,values) in increments.iter().enumerate(){
                if i==j{continue;}
                for (speed,delta) in base.iter_mut().zip(values){b.charge(4,c)?;*speed+=*delta;}
            }
            let mut rate=contact.gradient.time;
            for &(j,g) in &contact.gradient.coordinates{b.charge(8,c)?;rate+=g*base[j];}
            let demand=-contact.restitution*contact.rate.min(0.)-rate;
            if !demand.is_finite(){return Err("E_NUMERIC: actual local Coulomb restitution demand".into());}
            let mut local=base.clone();
            let (load,tangent)=if demand<=0.{(0.,None)}else if contact.coulomb{
                let phase=expression::State{coordinates:original.coordinates,velocity:&base,time:original.time};
                let (normal,tangent)=b.with_live_scope(|b|super::impact_friction::apply(contact.constraint,&contact.gradient,&contact.direction,
                    [demand,contact.inverse_mass],phase,&mut local,metric,program,b,c))?;
                (normal,Some(tangent))
            }else{
                let load=demand/contact.inverse_mass;
                if !load.is_finite()||load<=0.{return Err("E_NUMERIC: actual mixed manifold frictionless normal load".into());}
                for &(index,value) in &contact.direction{b.charge(16,c)?;local[index]+=load*value;}
                (load,None)
            };
            impulses[i]=load;tangents[i]=tangent;
            for j in 0..n{
                b.charge(8,c)?;
                let actual=local[j]-base[j];
                if !actual.is_finite(){return Err("E_NUMERIC: actual simultaneous Coulomb velocity jump".into());}
                change=change.max((actual-increments[i][j]).abs());
                increments[i][j]=actual;
            }
        }
        if change<=tolerance*0.125{
            after.copy_from_slice(original.velocity);
            for values in &increments{for (slot,delta) in after.iter_mut().zip(values){b.charge(4,c)?;*slot+=*delta;}}
            // Small generalized updates (especially angular ones) do not
            // imply small physical contact-speed residuals. Screen the
            // assembled velocity in metres per second before ending the
            // iteration; the independent source-equation observer still
            // has final authority over the returned impact.
            let mut settled=true;
            for (contact,&load) in contacts.iter().zip(&impulses){
                b.charge(16,c)?;
                let mut separation=contact.gradient.time;
                for &(index,value) in &contact.gradient.coordinates{
                    b.charge(8,c)?;
                    separation+=value*after[index];
                }
                let residual=separation+contact.restitution*contact.rate.min(0.);
                settled&=separation.is_finite()&&residual.is_finite()&&separation>=-tolerance&&
                    residual>=-tolerance&&(load==0.||residual<=tolerance);
            }
            if settled{return Ok((impulses,tangents,after,contraction));}
        }
    }
    Err("E_UNIDENTIFIED: simultaneous Coulomb active set did not resolve under the actual bounded coupled work grant".into())
}

#[path="owned_mechanics_impact_components.rs"]mod impact_components;
fn solve_frictional_manifold<'a>(contacts:&[Contact<'a>],metric:&Metric,original:expression::State<'_>,tolerance:f64,
    source:&Value,clock:interval::Range,exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool,
)->Result<(Vec<f64>,Vec<Option<super::impact_friction::Tangent<'a>>>,Vec<f64>,Vec<Vec<usize>>,Vec<Option<f64>>)>{
    let groups=impact_components::calibrated(contacts,metric,original,source,clock,exact_clock,program,b,c)?;
    let n=original.velocity.len();
    b.reserve(bytes(n,64)?.checked_add(bytes(contacts.len(),4096)?).ok_or("E_LIMIT: retained disjoint impulse block results")?)?;
    let mut impulses=vec![0.;contacts.len()];
    let mut tangents=(0..contacts.len()).map(|_|None).collect::<Vec<_>>();
    let mut after=original.velocity.to_vec();
    let mut contractions=Vec::new();contractions.try_reserve_exact(groups.len())?;
    for group in &groups{
        let (loads,tangent,velocity,contraction)=b.with_live_scope(|b|{
            b.reserve(bytes(group.len(),32)?)?;
            let active=group.iter().map(|&i|&contacts[i]).collect::<Vec<_>>();
            solve_frictional_block(&active,metric,original,tolerance,clock,program,b,c)
        })?;
        contractions.push(contraction);
        for((i,load),actual)in group.iter().copied().zip(loads).zip(tangent){
            impulses[i]=load;tangents[i]=actual;
        }
        for (i,speed) in velocity.into_iter().enumerate(){
            b.charge(12,c)?;
            if speed==original.velocity[i]{continue;}
            if after[i]!=original.velocity[i]{
                return Err("E_INTEGRITY: independently partitioned normal/tangent blocks changed one unrestricted coordinate twice".into());
            }
            after[i]=speed;
        }
    }
    Ok((impulses,tangents,after,groups,contractions))
}

pub(super) fn apply(inputs:&Value,program:&Value,position:&[f64],velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<f64>,Value)>>{
    let Some(law)=optional(inputs,"initialContactImpact")else{return Ok(None);};
    let result=b.with_live_scope(|b|->Result<_>{
        let coulomb_single=law["schema"]=="asterion.native-initial-coulomb-contact-impact/1";
        let coulomb_manifold=law["schema"]=="asterion.native-initial-coulomb-impact-manifold/1";
        let mixed_manifold=law["schema"]==MIXED_MANIFOLD;
        let single=coulomb_single||law["schema"]=="asterion.native-initial-frictionless-contact-impact/1";
        let simultaneous=coulomb_manifold||mixed_manifold||law["schema"]=="asterion.native-initial-frictionless-impact-manifold/1";
        let momentum_tolerance=real(&law["maximumMomentumResidualNewtonSeconds"])?;
        let speed_tolerance=real(&law["maximumNormalSpeedResidualMetresPerSecond"])?;
        let source_clock=super::cycle::rational(&inputs["clock"]["start"])?;
        let time=real(&inputs["time"])?;
        let bound_clock=interval::rational_clock_key(source_clock);
        let exact_clock=bound_clock.defined&&bound_clock.low==time&&bound_clock.high==time;
        let enrolled=optional(inputs,"contactImpactBoundary");
        if !(single||simultaneous)||law.as_object().is_none_or(|v|v.len()!=if single{5}else{4})
            ||momentum_tolerance<=0.||speed_tolerance<=0.||source_clock.numerator<0
            ||inputs["clock"]["units"]!="s"||time!=source_clock.numerator as f64/source_clock.denominator as f64
            ||source_clock.numerator!=0&&(enrolled!=Some(&inputs["clock"]["start"])||inputs["trajectory"]["interpolation"]!="cubic-hermite")
            ||enrolled.is_some_and(|v|v!=&inputs["clock"]["start"])||program["collision"]["allowBoundSurfaceContact"]!=true{
            return Err("E_SCOPE: impact needs the actual signed solver boundary clock and actual native contact authority".into());
        }
        let length=position.len();
        if length==0||length!=velocity.len(){return Err("E_BINDING: exact original generalized momentum state".into());}
        let coordinate_units=inputs["coordinateUnits"].as_array().filter(|v|v.len()==length)
            .ok_or("E_BINDING: complete original impact coordinate units")?;
        let force_units=inputs["forceUnits"].as_array().filter(|v|v.len()==length)
            .ok_or("E_BINDING: complete original impact force and torque units")?;
        let angular_policy=optional(&program["continuous"],"generalizedImpactMomentum");
        let mut angular=false;
        for (q,f) in coordinate_units.iter().zip(force_units){
            b.charge(16,c)?;
            match (q.as_str(),f.as_str()){
                (Some("m"),Some("N"))=>{},
                (Some("rad"),Some("N*m"))=>angular=true,
                _=>return Err("E_BINDING: actual impact momentum units must be translational or rotational work-conjugate pairs".into()),
            }
        }
        let angular_tolerance=if angular{
            let grant=angular_policy.filter(|row|row["schema"]=="asterion.native-generalized-impact-momentum-policy/1"&&
                row.as_object().is_some_and(|v|v.len()==2))
                .ok_or("E_SCOPE: independently admitted articulated impact requires a signed angular momentum tolerance")?;
            let tolerance=real(&grant["absoluteToleranceNewtonMetreSeconds"])?;
            if tolerance<=0.||!exact_clock{
                return Err("E_SCOPE: articulated impulse needs a positive angular tolerance and the exact physical impact phase".into());
            }
            Some(tolerance)
        }else{
            if angular_policy.is_some(){return Err("E_BINDING: signed angular impulse policy without rotational axes".into());}
            None
        };
        let requests=if single{std::slice::from_ref(law)}else{
            law["contacts"].as_array().filter(|v|v.len()>=2).map(Vec::as_slice)
                .ok_or("E_LIMIT: actual bounded simultaneous impact contact set")?
        };
        let original=expression::State{coordinates:position,velocity,time:Some(time)};
        let metric=Metric::parse(inputs,original,program,b,c)?;
        b.reserve(bytes(requests.len(),4096)?.checked_add(bytes(length,128)?).ok_or("E_LIMIT: actual initial impact proof state")?)?;
        let mut verified=Vec::new();let mut ids=std::collections::BTreeSet::new();let mut pairs=std::collections::BTreeSet::new();
        for request in requests{
            b.charge(96,c)?;
            let id=request["constraint"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_BINDING: actual impact constraint identity")?;
            let restitution=real(&request["restitution"])?;
            let coulomb=contact_uses_coulomb(law,request)?;
            if !ids.insert(id)||!(0.0..=1.0).contains(&restitution)||
                simultaneous&&request.as_object().is_none_or(|v|v.len()!=if mixed_manifold{3}else{2}){
                return Err("E_SCOPE: unique actual enrolled coefficient for every initial impact".into());
            }
            let (constraint,binding,gradient)=bind_contact(inputs,id,coulomb,original,exact_clock,program,b,c)?;
            let equation=&constraint["expression"];
            fn pair(v:&Value)->Result<(&str,usize)>{
                Ok((v["component"].as_str().ok_or("E_BINDING: actual impact material component")?,size(&v["triangle"])?))
            }
            let a=pair(&binding["first"])?;let z=pair(&binding["second"])?;
            if !pairs.insert((a.min(z),a.max(z))){
                return Err("E_SCOPE: one signed normal impact law per actual triangle pair".into());
            }
            let (inverse_mass,direction)=metric.direction(&gradient.coordinates,b,c)?;
            if inverse_mass<=0.||!inverse_mass.is_finite(){return Err("E_EVIDENCE: supported finite normal impulse effective mass".into());}
            let mut rate=gradient.time;
            for (i,g) in &gradient.coordinates{b.charge(8,c)?;rate+=*g*velocity[*i];}
            if !rate.is_finite(){return Err("E_EVIDENCE: initial normal speed is unresolved".into());}
            verified.push(Contact{id,restitution,equation,constraint,binding,gradient,direction,inverse_mass,rate,coulomb});
        }
        if !verified.iter().any(|row|row.rate<0.){
            return Err("E_EVIDENCE: an initial impact requires actual approaching material motion".into());
        }
        let n=verified.len();
        let order=n.checked_mul(n).ok_or("E_LIMIT: actual coupled contact Gram order")?;
        b.reserve(bytes(order,8)?.checked_add(bytes(n,64)?).ok_or("E_LIMIT: actual impact matrix and demand")?)?;
        let mut matrix=Vec::new();matrix.try_reserve_exact(order)?;
        let mut target=Vec::new();target.try_reserve_exact(n)?;
        for row in &verified{
            target.push(-row.rate-row.restitution*row.rate.min(0.));
            for column in &verified{
                let mut sum=0.;
                for (i,g) in &row.gradient.coordinates{
                    b.charge(12,c)?;
                    if let Ok(j)=column.direction.binary_search_by_key(i,|r|r.0){sum+=g*column.direction[j].1;}
                }
                matrix.push(sum);
            }
        }
        let mut after=velocity.to_vec();
        let mut impact_groups=Value::Null;
        let mut impact_contractions=Value::Null;
        let any_coulomb=verified.iter().any(|row|row.coulomb);
        let (impulses,tangential)=if simultaneous&&any_coulomb{
            let (loads,tangents,actual,groups,contractions)=solve_frictional_manifold(&verified,&metric,original,speed_tolerance,inputs,bound_clock,exact_clock,program,b,c)?;
            impact_groups=json!(groups.iter().map(|members|members.iter().map(|&i|verified[i].id).collect::<Vec<_>>()).collect::<Vec<_>>());
            impact_contractions=json!(contractions);
            after=actual;
            (loads,tangents)
        }else if coulomb_single{
            let normal=&verified[0];
            let (load,tangent)=super::impact_friction::apply(normal.constraint,&normal.gradient,&normal.direction,
                [target[0],normal.inverse_mass],original,&mut after,&metric,program,b,c)?;
            (vec![load],vec![Some(tangent)])
        }else{
            let iterations=if target.len()>8{size(&program["maximumIterations"])?}else{1};
            let impulses=complementarity::solve_admitted(&matrix,&target,
                if target.len()>8{speed_tolerance*0.25}else{speed_tolerance},iterations,b,c)?;
            if !impulses.iter().any(|v|*v>0.){
                return Err("E_EVIDENCE: actual initial contact does not require a compressive impulse".into());
            }
            for (contact,&lambda) in verified.iter().zip(&impulses){
                for &(i,v) in &contact.direction{b.charge(16,c)?;after[i]+=lambda*v;}
            }
            (impulses,Vec::new())
        };
        if !impulses.iter().any(|v|*v>0.){
            return Err("E_EVIDENCE: actual contact set has no independently admissible compressive impulse".into());
        }
        if after.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual velocity after impact is not finite".into());}
        let position_at=|i|position.get(i).copied().map(exact).ok_or_else(||"E_BINDING: actual independent impact coordinates".into());
        let before_at=|i|velocity.get(i).copied().map(exact).ok_or_else(||"E_BINDING: actual pre-impact speed".into());
        let after_at=|i|after.get(i).copied().map(exact).ok_or_else(||"E_BINDING: actual post-impact speed".into());
        let before_phase=interval::State{coordinate:&position_at,velocity:&before_at,time:Some(bound_clock)};
        let after_phase=interval::State{coordinate:&position_at,velocity:&after_at,time:Some(bound_clock)};
        let mut observations=Vec::new();let mut dissipated=exact(0.);let mut closing_proved=false;
        for (row,&lambda) in verified.iter().zip(&impulses){
            let (_,approach)=interval::evaluate_with_rate(row.equation,&before_phase,&|_|Ok(exact(0.)),program,b,c)?;
            let (_,separation)=interval::evaluate_with_rate(row.equation,&after_phase,&|_|Ok(exact(0.)),program,b,c)?;
            let closing=interval::Range::interval(approach.low.min(0.),approach.high.min(0.));
            let velocity_residual=separation.add(closing.mul(exact(row.restitution)));
            if !approach.defined||!separation.defined||separation.low< -speed_tolerance||!velocity_residual.defined
                ||velocity_residual.low< -speed_tolerance||lambda>0.&&velocity_residual.high>speed_tolerance{
                return Err("E_EVIDENCE: independent simultaneous postimpact normal speeds do not satisfy complementarity and restitution".into());
            }
            closing_proved|=approach.high<0.;
            dissipated=dissipated.add(approach.add(separation).mul(exact(0.5)).mul(exact(lambda)));
            let metric_reference=if let Some(chart)=super::cartesian_face_slide::impact_chart(&row.constraint["friction"])?{
                chart.impact_metric_reference()
            }else{"original-world"};
            observations.push(json!({"signedConstraint":row.id,"finiteImpactMetricReference":metric_reference,"restitution":row.restitution,"effectiveInverseMass":row.inverse_mass,
                "tangentLaw":if row.coulomb{"coulomb"}else{"frictionless"},
                "impulseNewtonSeconds":lambda,"approachSpeed":[approach.low,approach.high],"separationSpeed":[separation.low,separation.high],
                "normalSpeedResidual":[velocity_residual.low,velocity_residual.high],
                "actualTrianglePair":{"first":row.binding["first"],"second":row.binding["second"]}}));
        }
        let mut tangent_receipts=Vec::new();
        for (index,tangent) in tangential.iter().enumerate(){
            if let Some(tangent)=tangent{
                let (work,mut receipt)=tangent.observe(&before_phase,&after_phase,[speed_tolerance,momentum_tolerance],&metric,length,program,b,c)?;
                dissipated=dissipated.add(work);
                receipt["signedConstraint"]=json!(verified[index].id);
                tangent_receipts.push(receipt);
            }
        }
        let work_policy=optional(&program["continuous"],"maximumImpactWorkResidualJoules").map(real).transpose()?;
        if work_policy.is_some_and(|v|v<=0.){
            return Err("E_SCOPE: positive authored impact energy-work closure tolerance".into());
        }
        let energy_balance=if work_policy.is_some(){
            b.with_live_scope(|b|->Result<Value>{
                let (kinetic,metric_scope)=work_metric::observe(inputs,&before_phase,velocity,&after,program,b,c)?;
                // Holding free coordinates fixed isolates the source clock
                // rate and any prescribed pinned support drift in the
                // actual relative normal and material tangent coordinates.
                let drives=|i:usize|->Result<interval::Range>{
                    if i>=length{return Err("E_BINDING: actual pinned-support velocity domain".into());}
                    Ok(if metric.fixed(i){exact(velocity[i]).add(exact(after[i])).mul(exact(0.5))}else{exact(0.)})
                };
                let phase=interval::State{coordinate:&position_at,velocity:&drives,time:Some(bound_clock)};
                let mut boundary=exact(0.);
                for (row,&impulse) in verified.iter().zip(&impulses){
                    if impulse==0.{continue;}
                    let (_,speed)=interval::evaluate_with_rate(row.equation,&phase,&|_|Ok(exact(0.)),program,b,c)?;
                    boundary=boundary.sub(exact(impulse).mul(speed));
                }
                for tangent in tangential.iter().flatten(){for axis in 0..2{
                    let (_,speed)=interval::evaluate_with_rate(tangent.equations[axis],&phase,&|_|Ok(exact(0.)),program,b,c)?;
                    boundary=boundary.sub(exact(tangent.impulse[axis]).mul(speed));
                }}
                let defect=kinetic.sub(boundary.add(dissipated));
                let admissible=defect.defined&&work_policy.is_some_and(|limit|defect.low>=-limit&&defect.high<=limit);
                if work_policy.is_some()&&!admissible{
                    return Err("E_EVIDENCE: independently observed body kinetic jump is incompatible with material and driven boundary work".into());
                }
                let enclosure=|v:interval::Range|v.defined.then_some([v.low,v.high]);
                Ok(json!({"state": if admissible{"proved-to-signed-joule-tolerance"}else if defect.defined{"observed-not-gated"}else{"unresolved"},
                    "bodyKineticChangeBoundsJoules":enclosure(kinetic),"prescribedBoundaryWorkBoundsJoules":enclosure(boundary),
                    "materialRelativeWorkBoundsJoules":enclosure(dissipated),"closureDefectBoundsJoules":enclosure(defect),
                    "signedToleranceJoules":work_policy,"metricScope":metric_scope}))
            })?
        }else{Value::Null};
        if !energy_balance.is_null(){
            let retained=super::held(&energy_balance,b,c)?;b.reserve(retained)?;
        }
        let tangent_receipt=if coulomb_single{tangent_receipts.into_iter().next().unwrap_or(Value::Null)}
            else if simultaneous&&any_coulomb{json!(tangent_receipts)}else{Value::Null};
        let work_slack=speed_tolerance*impulses.iter().sum::<f64>();
        if !closing_proved||!work_slack.is_finite()||!dissipated.defined||dissipated.high>work_slack{
            return Err("E_EVIDENCE: material-relative impact work or approaching material motion was not independently admissible".into());
        }
        // A direct configuration/time metric can change between the
        // rounded producer time and the exact signed source clock even
        // when all coordinates carry linear units. Reopen that original
        // inertia independently rather than confirming its own proposal.
        let directed_momentum=angular||metric.state_dependent;
        let independent_jump=if directed_momentum{
            Some(work_metric::momentum_jump(inputs,&before_phase,velocity,&after,program,b,c)?)
        }else{None};
        let nominal_momentum=if directed_momentum{None}else{Some((metric.momentum(velocity,b,c)?,metric.momentum(&after,b,c)?))};
        let mut maximum=0f64;
        let mut maximum_angular=0f64;
        let mut generalized_rows=Vec::new();
        if angular{
            b.reserve(bytes(length,1024)?)?;
            generalized_rows.try_reserve_exact(length)?;
        }
        let momentum_unit=|i:usize|if coordinate_units[i]=="rad"{"N*m*s"}else{"N*s"};
        for i in 0..length{
            b.charge(48,c)?;
            if metric.fixed(i){
                if angular{generalized_rows.push(json!({"coordinate":i,"unit":momentum_unit(i),"pinned":true,"identifiedMomentum":null}));}
                continue;
            }
            let mut expected=exact(0.);
            for (row,&lambda) in verified.iter().zip(&impulses){
                if lambda==0.{continue;}
                let (_,partial)=interval::evaluate_with_coordinate_partial(row.equation,&before_phase,i,program,b,c)?;
                expected=expected.add(exact(lambda).mul(partial));
            }
            for tangent in tangential.iter().flatten(){for axis in 0..2{
                let (_,partial)=interval::evaluate_with_coordinate_partial(tangent.equations[axis],&before_phase,i,program,b,c)?;
                expected=expected.add(exact(tangent.impulse[axis]).mul(partial));
            }}
            let observed=if let Some(jumps)=&independent_jump{
                jumps[i].ok_or("E_EVIDENCE: freely mobile original impulse coordinate lacks independent momentum")?
            }else{
                let (before,after)=nominal_momentum.as_ref().ok_or("E_INVARIANT: original momentum observer")?;
                exact(after[i]).sub(exact(before[i]))
            };
            let angular_row=coordinate_units[i]=="rad";
            let tolerance=if angular_row{angular_tolerance.ok_or("E_INVARIANT: actual angular momentum tolerance")?}else{momentum_tolerance};
            let residual=observed.sub(expected);
            if !residual.defined||residual.low< -tolerance||residual.high>tolerance{
                return Err("E_EVIDENCE: actual momentum jump does not match all independently signed normal and tangent wrenches".into());
            }
            if angular{
                generalized_rows.push(json!({"coordinate":i,"unit":momentum_unit(i),"pinned":false,
                    "actualMomentumChange":[observed.low,observed.high],"signedMaterialWrench":[expected.low,expected.high],
                    "residual":[residual.low,residual.high]}));
            }
            let upper=residual.high.abs().max(residual.low.abs());
            if angular_row{maximum_angular=maximum_angular.max(upper);}else{maximum=maximum.max(upper);}
        }
        let mut receipt=if single{observations[0].clone()}else{json!({"coupledContacts":observations})};
        let output=receipt.as_object_mut().ok_or("E_INVARIANT: actual initial momentum observation")?;
        for (key,value) in [("state",json!("independently-observed-native-initial-normal-impulse")),("originalClock",inputs["clock"]["start"].clone()),
            ("originalVelocity",json!(velocity)),("actualPostImpactVelocity",json!(after)),
            ("maximumMomentumResidualNewtonSeconds",json!(maximum)),("materialRelativeWorkBoundsJoules",json!([dissipated.low,dissipated.high])),
            ("workBalance",energy_balance),
            ("exactOriginalFiniteSheetContact",json!(true)),("trajectoryStartsWithPostImpactState",json!(true)),
            ("coulombTangentialImpulse",tangent_receipt),("independentCoulombSupportBlocks",impact_groups),
            ("largeCoupledImpulseContractionUpperBounds",impact_contractions),("solverMultipliersUsed",json!(false)),("pinnedSupportMomentumIndependentlyInferred",json!(false))]{
            output.insert(key.into(),value);
        }
        if metric.state_dependent{
            output.insert("originalDirectInertiaObservedWithDirectedMomentum".into(),json!(true));
        }
        if let Some(tolerance)=angular_tolerance{
            output.insert("maximumAngularMomentumResidualNewtonMetreSeconds".into(),json!(maximum_angular));
            output.insert("angularMomentumToleranceNewtonMetreSeconds".into(),json!(tolerance));
            output.insert("independentGeneralizedMomentumPerCoordinate".into(),Value::Array(generalized_rows));
            output.insert("originalGeneralizedMomentumObservedWithDirectedInertia".into(),json!(true));
        }
        Ok((after,receipt))
    })?;
    let retained=super::held(&result.1,b,c)?;
    b.reserve(bytes(result.0.capacity(),8)?.checked_add(retained).ok_or("E_LIMIT: retained initial momentum state and witness")?)?;
    Ok(Some(result))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn small_generalized_updates_do_not_terminate_before_physical_normal_complementarity()->Result<()>{
        // Actual bounded mixed-block iteration with two coupled normal
        // rows. First-sweep coordinate updates are all below 1.25e-9,
        // but the first active contact is still over 5e-8 m/s from rest.
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let empty=Value::Null;
        let original=expression::State{coordinates:&[0.,0.],velocity:&[-1e-10,-1e-10],time:Some(0.)};
        let mut program=json!({"frictionSolve":{"maximumIterations":1}});
        let metric=Metric::parse(&json!({"inverseMass":{"diagonal":[1.,1.]}}),original,&program,&mut b,&cancel)?;
        let mut source=Vec::new();
        for (id,coordinates) in [("fixture-long-lever-a",vec![(0,1024.)]),("fixture-long-lever-b",vec![(0,1024.),(1,1024.)])]{
            let (inverse_mass,direction)=metric.direction(&coordinates,&mut b,&cancel)?;
            let rate=coordinates.iter().map(|&(i,g)|g*original.velocity[i]).sum();
            source.push(Contact{id,restitution:0.,equation:&empty,constraint:&empty,binding:&empty,
                gradient:expression::SparseGradient{coordinates,velocity:Vec::new(),time:0.},
                direction,inverse_mass,rate,coulomb:false});
        }
        let rows=[&source[0],&source[1]];
        let error=solve_frictional_block(&rows,&metric,original,1e-8,exact(0.),&program,&mut b,&cancel)
            .err().ok_or("short contact sweep falsely claimed physical complementarity")?;
        assert!(error.to_string().contains("did not resolve"));
        program["frictionSolve"]["maximumIterations"]=json!(32);
        let (loads,_,after,_)=solve_frictional_block(&rows,&metric,original,1e-8,exact(0.),&program,&mut b,&cancel)?;
        assert!(loads.iter().all(|&load|load>=0.)&&loads[1]>0.);
        assert!((1024.*after[0]).abs()<=1e-8);
        assert!((1024.*(after[0]+after[1])).abs()<=1e-8);
        Ok(())
    }

    fn restitution_fixture(coulomb:bool)->(Value,Value){
        restitution_fixture_with_barrier(coulomb,json!({"op":"constant","value":0.}))
    }
    fn restitution_fixture_with_barrier(coulomb:bool,altitude:Value)->(Value,Value){
        restitution_fixture_with_offset(coulomb,altitude,0.)
    }
    fn restitution_fixture_with_offset(coulomb:bool,altitude:Value,x_origin:f64)->(Value,Value){
        restitution_fixture_with_world_origin(coulomb,altitude,x_origin,false)
    }
    fn restitution_fixture_with_world_origin(coulomb:bool,altitude:Value,x_origin:f64,origin_drift:bool)->(Value,Value){
        restitution_fixture_with_native_shear(coulomb,altitude,x_origin,origin_drift,0.)
    }
    fn restitution_fixture_with_native_shear(coulomb:bool,altitude:Value,x_origin:f64,origin_drift:bool,normal_shear:f64)->(Value,Value){
        let expr=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let world_x=|x:Value|if origin_drift{expr("add",vec![x,json!({"op":"coordinate","index":3})])}else{x};
        let a=[[x_origin,0.,1.],[x_origin+2.,0.,1.],[x_origin,2.,1.]].map(|p|{
            let point=|axis:usize|if coulomb{expr("add",vec![constant(p[axis]),json!({"op":"coordinate","index":axis+1})])}
                else{constant(p[axis])};
            let x=if normal_shear==0.{point(0)}else{
                expr("add",vec![point(0),expr("mul",vec![constant(normal_shear),
                    expr("sub",vec![json!({"op":"coordinate","index":0}),constant(1.)])])])
            };
            [world_x(x),point(1),json!({"op":"coordinate","index":0})]
        });
        let z=[[x_origin,0.],[x_origin+2.,0.],[x_origin,2.]].map(|p|[world_x(constant(p[0])),constant(p[1]),altitude.clone()]);
        let weights=[0.25,0.25,0.5];
        let anchor=|face:&[[Value;3];3],k:usize|expr("add",(0..3).map(|i|expr("mul",vec![constant(weights[i]),face[i][k].clone()])).collect());
        let edge=|i:usize,k:usize|expr("sub",vec![z[i][k].clone(),z[0][k].clone()]);
        let cross=(0..3).map(|k|{
            let (i,j)=((k+1)%3,(k+2)%3);
            expr("sub",vec![expr("mul",vec![edge(1,i),edge(2,j)]),expr("mul",vec![edge(1,j),edge(2,i)])])
        }).collect::<Vec<_>>();
        let norm=expr("sqrt",vec![expr("add",cross.iter().map(|n|expr("mul",vec![n.clone(),n.clone()])).collect())]);
        let first=json!({"component":"cloth","triangle":0});let second=json!({"component":"body","triangle":0});
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":a.iter().chain(&z).enumerate().map(|(i,p)|json!({"position":p,"source":{"component":if i<3{"cloth"}else{"body"},"vertex":i%3}})).collect::<Vec<_>>(),
            "surfacePhysics":{"cloth":{"domain":"surface","thickness":0.25},"body":{"domain":"surface","thickness":0.75}},
            "triangles":[{"source":first,"vertices":[0,1,2],"thickness":0.25},{"source":second,"vertices":[3,4,5],"thickness":0.75}]});
        let normal=cross.iter().map(|n|expr("div",vec![n.clone(),norm.clone()])).collect::<Vec<_>>();
        let displacement=(0..3).map(|k|expr("sub",vec![anchor(&a,k),anchor(&z,k)])).collect::<Vec<_>>();
        let gap=expr("add",vec![expr("add",(0..3).map(|i|expr("mul",vec![normal[i].clone(),displacement[i].clone()])).collect()),constant(-1.)]);
        let constraint=json!({"id":"impact-boundary","kind":"nonnegative","unit":"m","compliance":0.,
            "expression":gap,"friction":{"coefficient":0.,"normalOffset":constant(-1.),
                "normalVector":normal,"relativeDisplacement":displacement,
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":first,"second":second,
                "anchors":{"first":{"component":"cloth","triangle":0,"barycentric":weights},
                    "second":{"component":"body","triangle":0,"barycentric":weights}}}}});
        let mut inputs=json!({"constraints":[constraint],"collisionGeometry":geometry,"time":0.,
            "coordinateUnits":["m"],"forceUnits":["N"],"inverseMass":{"diagonal":[0.5]},
            "clock":{"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1},"units":"s"},
            "initialContactImpact":{"schema":"asterion.native-initial-frictionless-contact-impact/1","constraint":"impact-boundary",
                "restitution":0.5,"maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8}});
        let tangent=[[constant(1.),constant(0.),constant(0.)],[constant(0.),constant(1.),constant(0.)]];
        let equations=tangent.iter().map(|direction|expr("add",(0..3).map(|i|
            expr("mul",vec![direction[i].clone(),inputs["constraints"][0]["friction"]["relativeDisplacement"][i].clone()])).collect())).collect::<Vec<_>>();
        let law=&mut inputs["constraints"][0]["friction"];
        law["basisVectors"]=json!(tangent);law["expressions"]=json!(equations);
        for (key,value) in [("basis",json!("orthonormal-material-displacement")),("unit",json!("m")),
            ("frame",json!("world-contact-tangents")),("compliance",json!(0.)),("residualScale",json!(1.)),("multiplierScale",json!(1.))]{law[key]=value;}
        inputs["constraints"][0]["residualScale"]=json!(1.);
        for (index,vertex) in inputs["collisionGeometry"]["vertices"].as_array_mut().unwrap().iter_mut().enumerate(){
            vertex["id"]=json!(format!("vertex-{index}"));
        }
        for (index,triangle) in inputs["collisionGeometry"]["triangles"].as_array_mut().unwrap().iter_mut().enumerate(){
            triangle["id"]=json!(format!("triangle-{index}"));
        }
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumIterations":8,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":16,"multiplierTolerance":1e-9},
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,"scaledTolerance":1e-8},
            "collision":{"allowBoundSurfaceContact":true,"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,
                "maximumVertices":16,"maximumTriangles":8,"leafTriangles":2,"maximumPairs":32,"maximumCoverageCells":64}});
        if coulomb{
            inputs["coordinateUnits"]=json!(["m","m","m"]);inputs["forceUnits"]=json!(["N","N","N"]);
            inputs["inverseMass"]["diagonal"]=json!([0.5,0.5,0.5]);
            inputs["initialContactImpact"]["schema"]=json!("asterion.native-initial-coulomb-contact-impact/1");
            inputs["constraints"][0]["friction"]["coefficient"]=json!(0.25);
        }
        (inputs,program)
    }
    #[test]
    fn coupled_cartesian_impact_reopens_configuration_inertia_at_original_clock()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);
        let (mut input,program)=restitution_fixture(false);
        input["coordinateUnits"]=json!(["m","m"]);input["forceUnits"]=json!(["N","N"]);
        input.as_object_mut().unwrap().remove("inverseMass");
        input["trajectory"]["interpolation"]=json!("cubic-hermite");
        let install=|input:&mut Value,n:i64,d:u64|{
            let nominal=n as f64/d as f64;
            let source=json!({"numerator":n,"denominator":d});
            input["clock"]["start"]=source.clone();
            input["contactImpactBoundary"]=source;
            input["time"]=json!(nominal);
            // At the represented producer time and q=1, M=[[4,2],[2,2]].
            // At exact t=1/3 the first coefficient is in fact 4+2/3.
            input["massMatrix"]=json!({"entries":[[
                {"op":"add","args":[3.,{"op":"coordinate","index":0},
                    {"op":"mul","args":[36028797018963968.0,{"op":"sub","args":[{"op":"time"},nominal]}]}]},
                2.],[2.,2.]]});
        };
        install(&mut input,1,4);
        let (after,receipt)=apply(&input,&program,&[1.,0.],&[-2.,0.],&mut b,&cancel)?
            .ok_or("actual applied Cartesian finite impulse")?;
        assert_eq!(after,[1.,-3.]);
        assert_eq!(receipt["impulseNewtonSeconds"],6.);
        assert_eq!(receipt["originalDirectInertiaObservedWithDirectedMomentum"],true);
        install(&mut input,1,3);
        let error=apply(&input,&program,&[1.,0.],&[-2.,0.],&mut b,&cancel).unwrap_err();
        assert!(error.to_string().contains("actual momentum jump does not match"),"{error}");
        Ok(())
    }

    #[test]
    fn exact_original_articulated_impact_transfers_and_reopens_separate_angular_momentum()->Result<()>{
        // A 0.5 m/rad screw support moves under the real contact load. Its
        // lever is in the actual retained triangle expressions, not a
        // second caller-provided wrenched direction.
        let screw=json!({"op":"mul","args":[0.5,{"op":"coordinate","index":1}]});
        let (mut input,mut program)=restitution_fixture_with_barrier(false,screw);
        input["coordinateUnits"]=json!(["m","rad"]);
        input["forceUnits"]=json!(["N","N*m"]);
        input["inverseMass"]=json!({"matrix":[[0.5,0.125],[0.125,0.5]]});
        program["continuous"]["generalizedImpactMomentum"]=json!({
            "schema":"asterion.native-generalized-impact-momentum-policy/1","absoluteToleranceNewtonMetreSeconds":1e-8});
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (after,receipt)=apply(&input,&program,&[1.,0.],&[-2.,0.],&mut b,&c)?
            .ok_or("actual applied articulated finite impulse")?;
        assert_eq!(after,[0.625,-0.75]);
        assert_eq!(receipt["impulseNewtonSeconds"],6.);
        assert_eq!(receipt["independentGeneralizedMomentumPerCoordinate"][1]["unit"],"N*m*s");
        let angular=&receipt["independentGeneralizedMomentumPerCoordinate"][1]["actualMomentumChange"];
        assert!(real(&angular[0])?<= -3.&&real(&angular[1])?>= -3.);
        assert_eq!(receipt["workBalance"]["state"],"proved-to-signed-joule-tolerance");
        let mut wrong=input.clone();wrong["forceUnits"][1]=json!("N");
        assert!(apply(&wrong,&program,&[1.,0.],&[-2.,0.],&mut b,&c).is_err());
        program["continuous"].as_object_mut().unwrap().remove("generalizedImpactMomentum");
        assert!(apply(&input,&program,&[1.,0.],&[-2.,0.],&mut b,&c).is_err());
        Ok(())
    }

    fn rebind_fixture_graph(value:&mut Value,block:usize){
        match value{
            Value::Array(rows)=>{for row in rows{rebind_fixture_graph(row,block);}},
            Value::Object(map)=>{
                if map.get("op").and_then(Value::as_str)==Some("coordinate"){
                    let old=map["index"].as_u64().unwrap();
                    map.insert("index".into(),json!(old+3*block as u64));
                }
                if let Some(key)=map.get_mut("component"){
                    *key=json!(format!("{}:{block}",key.as_str().unwrap()));
                }
                for v in map.values_mut(){rebind_fixture_graph(v,block);}
            },
            _=>{},
        }
    }

    // The following composite regression fixtures consist exclusively of
    // disjoint authored open triangular sheets, never enclosed solids. Each
    // separately named original keeps its explicit thickness declaration.
    // Test-only enrollment; production may not infer physical authority.
    fn declare_composite_fixture_surfaces(geometry:&mut Value){
        let mut physics=serde_json::Map::new();
        for row in geometry["triangles"].as_array().unwrap(){
            let name=row["source"]["component"].as_str().unwrap();
            assert!(physics.insert(name.into(),json!({"domain":"surface","thickness":row["thickness"]})).is_none());
        }
        geometry["surfacePhysics"]=Value::Object(physics);
    }

    fn mixed_moving_support_fixture()->(Value,Value){
        let(mut input,mut program)=restitution_fixture(true);
        let(mut constraints,mut vertices,mut triangles)=(vec![],vec![],vec![]);
        for i in 0..2{
            let support=if i==0{json!({"op":"constant","value":0.})}
                else{json!({"op":"mul","args":[0.25,{"op":"time"}]})};
            let(mut block,_)=restitution_fixture_with_offset(true,support,i as f64*6.);
            rebind_fixture_graph(&mut block,i);
            block["constraints"][0]["id"]=json!(format!("mixed:{i}"));
            if i==1{block["constraints"][0]["friction"]["coefficient"]=json!(0.);}
            constraints.push(block["constraints"][0].clone());
            for(j,row)in block["collisionGeometry"]["vertices"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("vertex:{i}:{j}"));vertices.push(row);
            }
            for(j,row)in block["collisionGeometry"]["triangles"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("triangle:{i}:{j}"));
                row["vertices"]=json!((0..3).map(|k|6*i+3*j+k).collect::<Vec<_>>());triangles.push(row);
            }
        }
        input["collisionGeometry"]["vertices"]=Value::Array(vertices);
        input["collisionGeometry"]["triangles"]=Value::Array(triangles);
        declare_composite_fixture_surfaces(&mut input["collisionGeometry"]);
        input["constraints"]=Value::Array(constraints);
        input["coordinateUnits"]=json!(vec!["m";6]);input["forceUnits"]=json!(vec!["N";6]);
        let mut inverse=[[0.;6];6];
        for i in 0..6{inverse[i][i]=0.5;}
        inverse[0][3]=0.05;inverse[3][0]=0.05;
        input["inverseMass"]=json!({"matrix":inverse});
        input["initialContactImpact"]=json!({"schema":MIXED_MANIFOLD,"contacts":[
            {"constraint":"mixed:0","restitution":0.5,"tangentLaw":"coulomb"},
            {"constraint":"mixed:1","restitution":0.5,"tangentLaw":"frictionless"}],
            "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        program["frictionSolve"]["maximumIterations"]=json!(64);
        (input,program)
    }

    #[test]
    fn actual_moving_mixed_material_impacts_share_the_metric_but_not_tangent_laws(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut inputs,program)=mixed_moving_support_fixture();
        let q=[1.,0.,0.,1.,0.,0.];let v=[-2.,1.,0.,-1.5,1.25,0.];
        let (after,receipt)=apply(&inputs,&program,&q,&v,&mut b,&c).unwrap().unwrap();
        assert!((after[0]-1.).abs()<1e-8&&(after[3]-1.125).abs()<1e-8);
        assert!(after[1]<0.5&&after[1]>=0.&&after[4]==v[4]);
        let normal=receipt["coupledContacts"].as_array().unwrap();
        assert_eq!(normal[0]["tangentLaw"],"coulomb");
        assert_eq!(normal[1]["tangentLaw"],"frictionless");
        let tangents=receipt["coulombTangentialImpulse"].as_array().unwrap();
        assert_eq!(tangents.len(),1);
        assert_eq!(tangents[0]["signedConstraint"],"mixed:0");
        inputs["initialContactImpact"]["contacts"][1]["tangentLaw"]=json!("coulomb");
        assert!(apply(&inputs,&program,&q,&v,&mut b,&c).is_err());
    }

    #[test]
    fn simultaneous_exact_discovery_preserves_each_mixed_material_law_across_the_real_flight(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut input,program)=mixed_moving_support_fixture();
        let law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        input["discoverContactImpact"]=law;
        input["state"]=json!({"coordinates":[2.,-0.5,0.,1.875,0.,0.],"velocity":[-2.,1.,0.,-1.5,0.,0.],"multipliers":[]});
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.);input["damping"]=json!(0.);input["forces"]=json!(vec![0.;6]);
        let result=super::super::execute(&program,&input,&mut b,&c).unwrap();
        let segments=result["segmentFrames"].as_array().unwrap();
        assert_eq!(segments.len(),2);
        let exact=json!({"numerator":1,"denominator":2});
        assert_eq!(segments[0]["integration"]["sourceClock"]["end"],exact);
        assert_eq!(segments[1]["integration"]["discoveredImpactClock"],exact);
        let proof=&segments[1]["integration"]["initialContactImpact"];
        assert_eq!(proof["coupledContacts"][0]["tangentLaw"],"coulomb");
        assert_eq!(proof["coupledContacts"][1]["tangentLaw"],"frictionless");
        assert_eq!(proof["coulombTangentialImpulse"][0]["signedConstraint"],"mixed:0");
        assert!(segments.iter().all(|v|v["continuousVerification"]["state"]=="proved"));
    }

    // Source-level fixture only: these equations test a genuine coupled
    // configuration-dependent matrix and two finite contact geometries.
    // They are not independent acceptance evidence.
    fn configuration_dependent_coupled_discovery_fixture()->(Value,Value){
        let (mut input,mut program)=mixed_moving_support_fixture();
        input.as_object_mut().unwrap().remove("initialContactImpact");
        input.as_object_mut().unwrap().remove("inverseMass");
        input["constraints"][0]["friction"]["coefficient"]=json!(0.);
        input["discoverContactImpact"]=json!({
            "schema":"asterion.native-initial-frictionless-impact-manifold/1",
            "contacts":[{"constraint":"mixed:0","restitution":0.5},{"constraint":"mixed:1","restitution":0.5}],
            "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        input["state"]=json!({"coordinates":[2.,0.,0.,2.,0.,0.],
            "velocity":[-2.,0.,0.,-1.75,0.,0.],"multipliers":[]});
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.);input["damping"]=json!(0.);
        input["forces"]=json!(vec![0.;6]);
        input["stateScale"]=json!(vec![1.;12]);input["forceScale"]=json!(vec![1.;6]);
        let coupling=json!({"op":"add","args":[2.,{"op":"mul","args":[0.5,
            {"op":"sub","args":[{"op":"coordinate","index":0},1.]}]}]});
        let mut mass=vec![vec![json!(0.);6];6];
        for i in 0..6{mass[i][i]=json!(1.);}
        mass[0][0]=json!(4.);mass[3][3]=json!(2.);
        mass[0][3]=coupling.clone();mass[3][0]=coupling;
        input["massMatrix"]=json!({"entries":mass});
        let v=json!({"op":"velocity","index":0});
        let mut force=vec![json!(0.);6];
        force[3]=json!({"op":"mul","args":[0.5,{"op":"mul","args":[v.clone(),v]}]});
        input["forceExpressions"]=json!(force);
        program["forceSolve"]=json!({"maximumIterations":32,"residualTolerance":1e-9,"relaxation":1.});
        program["continuous"]["allowConfigurationDependentContactDiscovery"]=json!(true);
        (input,program)
    }

    #[test]
    fn configuration_dependent_coupled_discovery_positive(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (input,program)=configuration_dependent_coupled_discovery_fixture();
        let result=super::super::execute(&program,&input,&mut b,&c).unwrap();
        let segments=result["segmentFrames"].as_array().unwrap();
        assert_eq!(segments.len(),2);
        let exact=json!({"numerator":1,"denominator":2});
        assert_eq!(segments[0]["integration"]["sourceClock"]["end"],exact);
        assert_eq!(segments[1]["integration"]["discoveredImpactClock"],exact);
        let impact=&segments[1]["integration"]["initialContactImpact"];
        assert_eq!(impact["actualPostImpactVelocity"],json!([1.,0.,0.,1.25,0.,0.]));
        let contacts=impact["coupledContacts"].as_array().unwrap();
        assert_eq!(contacts.len(),2);
        assert_eq!(contacts[0]["impulseNewtonSeconds"],18.);
        assert_eq!(contacts[1]["impulseNewtonSeconds"],12.);
        for frame in segments{
            assert_eq!(frame["integration"]["configurationDependentFreeFlight"]["state"],"proved");
            assert_eq!(frame["integration"]["configurationDependentFreeFlight"]["wholeIntervalCovered"],true);
            assert_eq!(frame["continuousVerification"]["state"],"proved");
        }
    }

    #[test]
    fn configuration_dependent_coupled_discovery_negative(){
        let c=AtomicBool::new(false);
        let (input,mut program)=configuration_dependent_coupled_discovery_fixture();
        program["continuous"]["allowConfigurationDependentContactDiscovery"]=json!(false);
        assert!(super::super::execute(&program,&input,&mut Budget::new(1<<28,1<<31),&c).is_err());
        program["continuous"]["allowConfigurationDependentContactDiscovery"]=json!(true);
        let mut wrong=input.clone();wrong["forceExpressions"][3]=json!(0.);
        assert!(super::super::execute(&program,&wrong,&mut Budget::new(1<<28,1<<31),&c).is_err());

        // Both actual endpoints meet the force balance, but the additional
        // force is nonzero inside the first flight. Do not confuse endpoint
        // convergence with the independent continuous kinetic certificate.
        let mut interior=input.clone();
        let q=json!({"op":"coordinate","index":0});
        interior["forceExpressions"][0]=json!({"op":"mul","args":[
            {"op":"sub","args":[q.clone(),2.]},{"op":"sub","args":[q,1.]}]});
        interior["dt"]=json!(0.5);
        interior["clock"]["end"]=json!({"numerator":1,"denominator":2});
        let preview=json!({"coordinates":[2.,0.,0.,2.,0.,0.],"velocity":[-2.,0.,0.,-1.75,0.,0.]});
        let frame=json!({"state":{"coordinates":[1.,0.,0.,1.125,0.,0.],"velocity":preview["velocity"]}});
        let error=super::super::reactions::manifold::verify_configuration_drift(
            &program,&interior,&preview,&frame,&mut Budget::new(1<<28,1<<31),&c).unwrap_err();
        assert_eq!(error.to_string(),"E_EVIDENCE: original configuration kinetic/force law does not prove reaction-free affine drift");
        assert!(super::super::execute(&program,&interior,&mut Budget::new(1<<28,1<<31),&c).is_err());
    }

    #[test]
    fn nine_disjoint_finite_coulomb_impacts_use_actual_local_normal_and_tangent_blocks()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let(mut input,mut program)=restitution_fixture(true);
        let(mut constraints,mut vertices,mut triangles,mut requests)=(vec![],vec![],vec![],vec![]);
        for i in 0..9{
            let(mut block,_)=restitution_fixture_with_offset(true,json!({"op":"constant","value":0.}),i as f64*6.);
            rebind_fixture_graph(&mut block,i);
            let name=format!("impact:{i}");
            block["constraints"][0]["id"]=json!(name);
            constraints.push(block["constraints"][0].clone());
            requests.push(json!({"constraint":name,"restitution":0.5}));
            for(j,row)in block["collisionGeometry"]["vertices"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("vertex:{i}:{j}"));vertices.push(row);
            }
            for(j,row)in block["collisionGeometry"]["triangles"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("triangle:{i}:{j}"));
                row["vertices"]=json!((0..3).map(|k|6*i+3*j+k).collect::<Vec<_>>());triangles.push(row);
            }
        }
        input["collisionGeometry"]["vertices"]=Value::Array(vertices);
        input["collisionGeometry"]["triangles"]=Value::Array(triangles);
        declare_composite_fixture_surfaces(&mut input["collisionGeometry"]);
        input["constraints"]=Value::Array(constraints);
        input["coordinateUnits"]=json!(vec!["m";27]);input["forceUnits"]=json!(vec!["N";27]);
        input["inverseMass"]["diagonal"]=json!(vec![0.5;27]);
        input["initialContactImpact"]=json!({"schema":"asterion.native-initial-coulomb-impact-manifold/1","contacts":requests,
            "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        program["collision"]["maximumVertices"]=json!(64);
        program["collision"]["maximumTriangles"]=json!(32);
        let position=[1.,0.,0.].repeat(9);
        let velocity=[-1.,2.,0.].repeat(9);
        let (after,proof)=apply(&input,&program,&position,&velocity,&mut b,&c)?.unwrap();
        for row in after.chunks_exact(3){
            assert!((row[0]-0.5).abs()<1e-8&&(row[1]-1.625).abs()<1e-8&&row[2]==0.);
        }
        let groups=proof["independentCoulombSupportBlocks"].as_array().unwrap();
        assert_eq!(groups.len(),9);
        assert!(groups.iter().all(|block|block.as_array().unwrap().len()==1));
        assert_eq!(proof["coupledContacts"].as_array().unwrap().len(),9);
        let mut dense=vec![vec![0.;27];27];
        for i in 0..27{dense[i][i]=0.5;}
        for block in 0..9{
            // Exact within-body normal/tangent coupling, no generalization
            // from diagonal contact mobility or count of source meshes.
            let i=block*3;
            dense[i][i+1]=0.02;dense[i+1][i]=0.02;
        }
        input["inverseMass"]=json!({"matrix":dense});
        let (actual,proof)=apply(&input,&program,&position,&velocity,&mut b,&c)?.unwrap();
        assert_eq!(proof["independentCoulombSupportBlocks"].as_array().unwrap().len(),9);
        for row in actual.chunks_exact(3){
            assert!((row[0]-0.5).abs()<1e-8&&row[1]<2.&&row[1]>1.6&&row[2]==0.);
        }
        // These exact cross-body entries connect all nine supports and
        // invalidate the physical premise of the independent block solve.
        for block in 0..8{
            let i=block*3;
            dense[i][i+3]=0.005;dense[i+3][i]=0.005;
        }
        input["inverseMass"]=json!({"matrix":dense});
        let failure=apply(&input,&program,&position,&velocity,&mut b,&c).unwrap_err();
        assert!(failure.to_string().contains("exceeds its independently admitted block solver"));
        // Opt in to a genuinely connected nine-contact solve, not a split
        // witness. Normal-only local coupling with the other bodies supplies
        // a strictly contracting actual impulse map under the frozen metric.
        for block in 0..9{
            let i=block*3;
            dense[i][i+1]=0.;dense[i+1][i]=0.;
        }
        input["inverseMass"]=json!({"matrix":dense});
        program["frictionSolve"]["maximumCoupledContacts"]=json!(12);
        program["frictionSolve"]["maximumIterations"]=json!(64);
        let (actual,proof)=apply(&input,&program,&position,&velocity,&mut b,&c)?.unwrap();
        let groups=proof["independentCoulombSupportBlocks"].as_array().unwrap();
        assert_eq!(groups.len(),1);
        assert_eq!(groups[0].as_array().unwrap().len(),9);
        let contraction=proof["largeCoupledImpulseContractionUpperBounds"][0].as_f64().unwrap();
        assert!(contraction>0.&&contraction<1.);
        assert!(actual.chunks_exact(3).all(|row|(row[0]-0.5).abs()<1e-8));
        for block in 0..8{
            let i=block*3;
            dense[i][i+3]=0.2;dense[i+3][i]=0.2;
        }
        input["inverseMass"]=json!({"matrix":dense});
        let failure=apply(&input,&program,&position,&velocity,&mut b,&c).unwrap_err();
        assert!(failure.to_string().contains("lacks strict directed contraction"));
        program["frictionSolve"].as_object_mut().unwrap().remove("maximumCoupledContacts");
        let mut forward=vec![vec![json!(0.);27];27];
        for i in 0..27{forward[i][i]=json!({"op":"add","args":[2.,
            {"op":"mul","args":[0.01,{"op":"coordinate","index":i}]}]});}
        for block in 0..9{
            let i=block*3;
            forward[i][i+1]=json!(0.02);forward[i+1][i]=json!(0.02);
        }
        input.as_object_mut().unwrap().remove("inverseMass");
        input["massMatrix"]=json!({"entries":forward});
        let (actual,proof)=apply(&input,&program,&position,&velocity,&mut b,&c)?.unwrap();
        assert_eq!(proof["independentCoulombSupportBlocks"].as_array().unwrap().len(),9);
        for row in actual.chunks_exact(3){
            assert!((row[0]-0.5).abs()<1e-8&&row[1]<2.&&row[1]>1.6&&row[2]==0.);
        }
        for block in 0..8{
            let i=block*3;
            // An off-block expression that is nonzero at the actual
            // impact pose may not be omitted just because its base is zero.
            let varying=json!({"op":"mul","args":[0.002,{"op":"coordinate","index":i}]});
            forward[i][i+3]=varying.clone();forward[i+3][i]=varying;
        }
        input["massMatrix"]=json!({"entries":forward});
        let failure=apply(&input,&program,&position,&velocity,&mut b,&c).unwrap_err();
        assert!(failure.to_string().contains("exceeds its independently admitted block solver"));
        Ok(())
    }

    #[test]
    fn moving_original_boundary_uses_its_own_exact_clock_and_material_relative_speed(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);
        let (mut inputs,mut program)=restitution_fixture_with_barrier(false,json!({"op":"time"}));
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        let law=inputs.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        inputs["discoverContactImpact"]=law;
        inputs["state"]=json!({"coordinates":[2.],"velocity":[-1.],"multipliers":[0.]});
        inputs["stateScale"]=json!([1.,1.]);inputs["forces"]=json!([0.]);
        inputs["damping"]=json!(0.);inputs["dt"]=json!(1.);inputs["time"]=json!(0.25);
        inputs["trajectory"]=json!({"interpolation":"cubic-hermite"});
        inputs["clock"]["start"]=json!({"numerator":1,"denominator":4});
        inputs["clock"]["end"]=json!({"numerator":5,"denominator":4});
        let result=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        let cells=result["segmentFrames"].as_array().unwrap();
        assert_eq!(cells.len(),2);
        assert_eq!(cells[1]["integration"]["discoveredImpactClock"],json!({"numerator":5,"denominator":8}));
        assert_eq!(cells[1]["integration"]["initialContactImpact"]["originalVelocity"],json!([-1.]));
        assert_eq!(cells[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
        let work=&cells[1]["integration"]["initialContactImpact"]["workBalance"];
        assert_eq!(work["state"],"proved-to-signed-joule-tolerance");
        for (key,expected) in [("bodyKineticChangeBoundsJoules",3.),("prescribedBoundaryWorkBoundsJoules",6.),
            ("materialRelativeWorkBoundsJoules",-3.)]{
            assert!(work[key][0].as_f64().unwrap()<=expected&&work[key][1].as_f64().unwrap()>=expected);
        }
    }

    #[test]
    fn exact_moving_contact_cannot_substitute_a_rounded_nondyadic_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let (mut inputs,program)=restitution_fixture_with_barrier(false,json!({"op":"time"}));
        let source=json!({"numerator":1,"denominator":3});
        inputs["clock"]["start"]=source.clone();inputs["contactImpactBoundary"]=source;
        inputs["time"]=json!(1./3.);
        inputs["trajectory"]=json!({"interpolation":"cubic-hermite"});
        let failure=apply(&inputs,&program,&[1.+1./3.],&[-2.],&mut b,&c).unwrap_err();
        assert!(failure.to_string().contains("projected floating clock"));
    }

    #[test]
    fn exact_original_triangle_contact_resolves_actual_restitution_and_rejects_receding_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let (mut inputs,program)=restitution_fixture(false);
        let (after,proof)=apply(&inputs,&program,&[1.],&[-2.],&mut b,&c).unwrap().unwrap();
        assert_eq!(after,vec![1.]);
        assert_eq!(proof["impulseNewtonSeconds"],6.);
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert!(apply(&inputs,&program,&[1.],&[2.],&mut b,&c).is_err());
        assert!(apply(&inputs,&program,&[1.125],&[-2.],&mut b,&c).is_err());
        inputs["initialContactImpact"]["restitution"]=json!(0.);
        let (after,_)=apply(&inputs,&program,&[1.],&[-2.],&mut b,&c).unwrap().unwrap();
        assert_eq!(after,vec![0.]);
    }
    #[test]
    fn exact_finite_impulse_geometry_rejects_rounded_vertex_contact_and_the_wrong_oriented_sheet(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let (_,program)=restitution_fixture(false);
        let tiny=f64::from_bits(((1023-54)as u64)<<52);
        let shifted=json!({"op":"add","args":[{"op":"coordinate","index":0},tiny]});
        let position=[1.];let velocity=[-1.];
        let state=expression::State{coordinates:&position,velocity:&velocity,time:Some(0.)};
        assert_eq!(expression::scalar(&shifted,state,&program,&mut b,&c).unwrap(),1.);
        let error=rest_position(&shifted,state,true,&program,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("rounded impact vertex"));
        let translate=json!({"op":"add","args":[{"op":"coordinate","index":0},
            {"op":"mul","args":[0.25,{"op":"time"}]}]});
        let state=expression::State{coordinates:&position,velocity:&velocity,time:Some(0.5)};
        assert_eq!(rest_position(&translate,state,true,&program,&mut b,&c).unwrap(),1.125);

        let support=[[0.,0.,0.],[0.,1.,0.],[-4.,0.,3.]];
        let anchors=[[1.,0.,0.],[1.,0.,0.]];
        let offset=[3.,0.,4.];
        let forward=support.map(|p|std::array::from_fn(|i|p[i]+offset[i]));
        let behind=support.map(|p|std::array::from_fn(|i|p[i]-offset[i]));
        for (face,expected) in [(forward,true),(behind,false)]{
            let finite=exact_triangle_envelopes(face,support,[2.,3.],None,Some(anchors),&mut b,&c).unwrap();
            assert_eq!(finite.thickness,Ordering::Equal);
            assert!(finite.author_anchors_at_minimum);
            assert_eq!(oriented_exact_anchor(face,support,anchors,&mut b,&c).unwrap(),expected);
        }
    }

    #[test]
    fn automatic_law_inserts_actual_exact_contact_inside_one_source_step(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut inputs,program)=restitution_fixture(false);
        let law=inputs.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        inputs["discoverContactImpact"]=law;
        inputs["state"]=json!({"coordinates":[2.],"velocity":[-2.],"multipliers":[]});
        inputs["trajectory"]=json!({"interpolation":"cubic-hermite"});
        inputs["dt"]=json!(1.);inputs["damping"]=json!(0.);inputs["forces"]=json!([0.]);
        let result=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        let segments=result["segmentFrames"].as_array().unwrap();
        let impact=json!({"numerator":1,"denominator":2});
        assert_eq!(segments.len(),2);
        assert_eq!(segments[0]["integration"]["sourceClock"]["end"],impact);
        assert_eq!(segments[0]["state"]["velocity"],json!([-2.]));
        assert_eq!(segments[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([1.]));
        assert_eq!(segments[1]["state"]["coordinates"],json!([1.5]));
        assert!(segments.iter().all(|f|f["continuousVerification"]["state"]=="proved"));
        inputs["forces"][0]=json!(0.125);
        assert!(super::super::execute(&program,&inputs,&mut b,&c).is_err());
    }

    #[test]
    fn nonrepresentable_physical_root_executes_real_bounded_impulse_and_restarts(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let (mut input,mut program)=restitution_fixture(false);
        let law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        input["discoverContactImpact"]=law;
        input["state"]=json!({"coordinates":[1.5],"velocity":[0.]});
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.);input["damping"]=json!(0.);input["forces"]=json!([-4.]);
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumContactIsolationDepth"]=json!(40);
        program["continuous"]["maximumContactIsolationCells"]=json!(256);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
        program["continuous"]["boundedInwardEventExecution"]=json!({
            "schema":"asterion.native-bounded-inward-event-execution/1",
            "maximumClockErrorSeconds":1e-10,"maximumPositionErrorMetres":1e-10,
            "maximumVelocityErrorMetresPerSecond":1e-9,
            "maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8});
        let output=super::super::execute(&program,&input,&mut b,&c).unwrap();
        let cells=output["segmentFrames"].as_array().unwrap();assert_eq!(cells.len(),2);
        let event=&cells[0]["integration"]["boundedInwardEvent"];
        assert_eq!(event["executionClockIsPhysicalRoot"],false);
        assert_eq!(event["representativeImpulse"],cells[1]["integration"]["initialContactImpact"]);
        assert_eq!(event,cells[1]["integration"].get("incomingBoundedInwardEvent").unwrap());
        assert_eq!(cells[0]["state"]["coordinates"],json!([1.]));
        assert!(cells[1]["integration"]["discoveredImpactClock"].is_null());
        assert_eq!(cells[1]["integration"]["discoveredImpactExecutionClock"],event["executionClock"]);
        assert!(cells[1]["state"]["coordinates"][0].as_f64().unwrap()>1.);
        assert_eq!(output["converged"],true);
        program["continuous"]["boundedInwardEventExecution"]["maximumClockErrorSeconds"]=json!(1e-16);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn actual_algebraic_coulomb_impact_observes_sliding_and_sticking_from_both_retained_flights()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let (mut input,mut program)=restitution_fixture_with_world_origin(true,json!({"op":"constant","value":0.}),0.,true);
        let law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        input["discoverContactImpact"]=law;
        input["state"]=json!({"coordinates":[1.5,0.5,0.,0.],"velocity":[0.,0.,0.,0.25]});
        input["coordinateUnits"]=json!(["m","m","m","m"]);input["forceUnits"]=json!(["N","N","N","N"]);
        input["inverseMass"]["diagonal"]=json!([0.5,0.5,0.5,0.5]);
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.);input["damping"]=json!(0.);input["forces"]=json!([-4.,-4.,0.,0.]);
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumContactIsolationDepth"]=json!(40);
        program["continuous"]["maximumContactIsolationCells"]=json!(256);
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        program["continuous"]["boundedInwardEventExecution"]=json!({
            "schema":"asterion.native-bounded-inward-event-execution/1","maximumClockErrorSeconds":1e-10,
            "maximumPositionErrorMetres":1e-10,"maximumVelocityErrorMetresPerSecond":1e-9,
            "maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8});
        for (mu,kind) in [(0.25,"sliding"),(1.,"sticking")]{
            input["constraints"][0]["friction"]["coefficient"]=json!(mu);
            let result=super::super::execute(&program,&input,&mut b,&c)?;
            let frames=result["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual incoming/outgoing Coulomb flight cells")?;
            let event=&frames[0]["integration"]["boundedInwardEvent"];
            let applied=&frames[1]["integration"]["initialContactImpact"];
            let actual=&event["physicalRoot"]["coupledPhysicalContactProofs"][0]["independentPhysicalCoulombTangentProof"];
            assert_eq!(event["representativeImpulse"],*applied);
            assert_eq!(actual["state"],kind);
            assert_eq!(actual["exactMetricDecouplingProved"],true);
            let gauge=&event["physicalRoot"]["positionOnlyCommonWorldTranslationColumns"][0];
            assert_eq!(gauge["coordinate"],3);
            assert_eq!(gauge["invariantOriginalMaterialTangentFrames"],1);
            assert_eq!(event["sameFiniteRelativeContactGeometryAtPhysicalRoot"],true);
            assert_eq!(event["sameFiniteContactGeometryAtPhysicalRoot"],false);
            let x_kick=if mu<1.{0.75*2f64.sqrt()}else{2.*2f64.sqrt()};
            let wire=real(&applied["coulombTangentialImpulse"]["actualTangentImpulseNewtonSeconds"][0])?;
            assert!((wire-x_kick).abs()<1e-9);
            assert!(event["physicalRootWorkBalance"]["residualUpperJoules"].as_f64().unwrap()<=1e-8);
            assert!(frames.iter().all(|cell|cell["continuousVerification"]["state"]=="proved"));
        }
        let varying=json!({"op":"add","args":[1.,{"op":"coordinate","index":3}]});
        input["constraints"][0]["friction"]["basisVectors"][0][0]=varying.clone();
        input["constraints"][0]["friction"]["expressions"][0]["args"][0]["args"][0]=varying;
        let error=super::super::execute(&program,&input,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("tangent frame changes with nonrepresentable world origin"));
        Ok(())
    }

    #[test]
    fn actual_algebraic_coulomb_stick_and_slide_solve_joint_normal_and_tangent_wrench()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let(mut input,mut program)=restitution_fixture_with_native_shear(true,
            json!({"op":"constant","value":0.}),0.,false,0.25);
        let law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        input["discoverContactImpact"]=law;
        input["constraints"][0]["friction"]["coefficient"]=json!(1.);
        input["state"]=json!({"coordinates":[1.5,0.5,0.],"velocity":[0.,0.,0.]});
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.);input["damping"]=json!(0.);input["forces"]=json!([-4.,-4.,0.]);
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumContactIsolationDepth"]=json!(40);
        program["continuous"]["maximumContactIsolationCells"]=json!(256);
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        program["continuous"]["boundedInwardEventExecution"]=json!({
            "schema":"asterion.native-bounded-inward-event-execution/1","maximumClockErrorSeconds":1e-10,
            "maximumPositionErrorMetres":1e-10,"maximumVelocityErrorMetresPerSecond":1e-9,
            "maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8});
        let result=super::super::execute(&program,&input,&mut b,&c)?;
        let frames=result["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual joint impact applied to next force cell")?;
        let root=&frames[0]["integration"]["boundedInwardEvent"]["physicalRoot"];
        let combined=&root["combinedPhysicalNormalTangentSolve"];
        assert_eq!(combined["state"],"exact-root-coupled-sticking-gram");
        assert_eq!(root["globalOriginalCoulombBranchAuthority"]["state"],"proved-unique-across-all-active-coulomb-regimes");
        assert_eq!(root["globalOriginalCoulombBranchAuthority"]["neitherRepresentativeModeNorSeedIsAPremise"],true);
        let cross=&combined["allEffectiveMassEnclosures"][0][1];
        assert!((real(&cross[0])?..=real(&cross[1])?).contains(&0.125));
        let applied=&frames[1]["integration"]["initialContactImpact"];
        let normal=real(&applied["impulseNewtonSeconds"])?;
        let tangent=real(&applied["coulombTangentialImpulse"]["actualTangentImpulseNewtonSeconds"][0])?;
        assert!((normal-2.5625*2f64.sqrt()).abs()<1e-9);
        assert!((tangent-1.75*2f64.sqrt()).abs()<1e-9);
        assert_eq!(root["coupledPhysicalContactProofs"][0]["independentPhysicalCoulombTangentProof"]["jointNormalTangentStickSolve"],true);
        assert!(frames.iter().all(|cell|cell["continuousVerification"]["state"]=="proved"));
        input["constraints"][0]["friction"]["coefficient"]=json!(0.25);
        let sliding=super::super::execute(&program,&input,&mut b,&c)?;
        let frames=sliding["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual joint sliding flights")?;
        let root=&frames[0]["integration"]["boundedInwardEvent"]["physicalRoot"];
        let combined=&root["combinedPhysicalNormalTangentSolve"];
        assert_eq!(combined["state"],"exact-root-coupled-coulomb-fixed-point");
        assert_eq!(root["globalOriginalCoulombBranchAuthority"]["state"],"proved-unique-across-all-active-coulomb-regimes");
        assert!(real(&combined["directedWeightedContractionUpper"])?<1.);
        assert_eq!(root["coupledPhysicalContactProofs"][0]["independentPhysicalCoulombTangentProof"]["jointNormalTangentSlidingSolve"],true);
        let applied=&frames[1]["integration"]["initialContactImpact"];
        let normal=real(&applied["impulseNewtonSeconds"])?;
        let tangent=real(&applied["coulombTangentialImpulse"]["actualTangentImpulseNewtonSeconds"][0])?;
        assert!((normal-(48./17.)*2f64.sqrt()).abs()<1e-9);
        assert!((tangent-(12./17.)*2f64.sqrt()).abs()<1e-9);
        assert!(frames.iter().all(|cell|cell["continuousVerification"]["state"]=="proved"));
        program["continuous"]["boundedInwardEventExecution"]["maximumVelocityErrorMetresPerSecond"]=json!(1e-17);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn original_coupled_algebraic_roster_with_two_strict_solutions_never_publishes_either()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let(mut input,mut program)=restitution_fixture(true);
        let _=input.as_object_mut().unwrap().remove("initialContactImpact");
        let k=|v:f64|json!({"op":"constant","value":v});
        fn original_rows(value:&mut Value,block:usize){
            if value["op"]=="coordinate"{
                let base=3*block;let old=value["index"].as_u64().unwrap() as usize;
                let q=|i:usize|json!({"op":"coordinate","index":i});
                *value=match old-base{
                    0=>q(block),1=>json!({"op":"add","args":[q(1-block),q(2)]}),
                    2=>json!({"op":"constant","value":0.}),_=>unreachable!(),
                };
                return;
            }
            match value{
                Value::Array(values)=>for v in values{original_rows(v,block);},
                Value::Object(values)=>for v in values.values_mut(){original_rows(v,block);},
                _=>(),
            }
        }
        let(mut constraints,mut vertices,mut triangles)=(vec![],vec![],vec![]);
        for i in 0..2{
            let(mut block,_)=restitution_fixture_with_offset(true,k(0.),i as f64*6.);
            rebind_fixture_graph(&mut block,i);original_rows(&mut block,i);
            block["constraints"][0]["id"]=json!(format!("competing:{i}"));
            block["constraints"][0]["friction"]["coefficient"]=json!(2.);
            constraints.push(block["constraints"][0].clone());
            for(j,row)in block["collisionGeometry"]["vertices"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("vertex:{i}:{j}"));vertices.push(row);
            }
            for(j,row)in block["collisionGeometry"]["triangles"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("triangle:{i}:{j}"));
                row["vertices"]=json!((0..3).map(|k|6*i+3*j+k).collect::<Vec<_>>());triangles.push(row);
            }
        }
        // u=(-sqrt(2),-sqrt(2),-2sqrt(2)); normals e0,e1; original
        // tangent rows e1+e2, e0+e2. Either contact alone has inward
        // approach -sqrt(2), normal load sqrt(2), sticking load
        // (3/2)sqrt(2) below mu*N, and the other normal has outward
        // slack sqrt(2)/2. Both original modes are strictly valid.
        input["collisionGeometry"]["vertices"]=Value::Array(vertices);
        input["collisionGeometry"]["triangles"]=Value::Array(triangles);
        declare_composite_fixture_surfaces(&mut input["collisionGeometry"]);
        input["constraints"]=Value::Array(constraints);
        input["discoverContactImpact"]=json!({"schema":"asterion.native-initial-coulomb-impact-manifold/1",
            "contacts":[{"constraint":"competing:0","restitution":0.},{"constraint":"competing:1","restitution":0.}],
            "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        input["state"]=json!({"coordinates":[1.5,1.5,0.],"velocity":[0.,0.,0.]});
        input["inverseMass"]["diagonal"]=json!([1.,1.,1.]);
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});input["dt"]=json!(1.);input["damping"]=json!(0.);
        input["forces"]=json!([-2.,-2.,-4.]);
        program["frictionSolve"]["maximumIterations"]=json!(64);
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumContactIsolationDepth"]=json!(40);
        program["continuous"]["maximumContactIsolationCells"]=json!(256);
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        program["continuous"]["boundedInwardEventExecution"]=json!({
            "schema":"asterion.native-bounded-inward-event-execution/1","maximumClockErrorSeconds":1e-10,
            "maximumPositionErrorMetres":1e-10,"maximumVelocityErrorMetresPerSecond":1e-9,
            "maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8});
        program["operation"]=json!("constrained-step-stage");
        let rejected=super::super::execute(&program,&input,&mut b,&cancel).unwrap_err();
        assert!(rejected.to_string().contains("competing-original-active-regimes-certified"));
        program["operation"]=json!("observe-original-algebraic-coulomb-branches");
        let evidence=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(evidence["state"],"competing-original-active-regimes-certified");
        assert_eq!(evidence["operationAdvanced"],false);
        assert_eq!(evidence["authorizedImpulse"],false);
        assert_eq!(evidence["originalInputFrontierUnchanged"],true);
        assert_eq!(evidence["alternativeStatus"]["independentAlternativeBranch"]["activeNormalConstraintIndices"],json!([1]));
        assert!(evidence["physicalRootLowerAbsolute"]!=evidence["physicalRootUpperAbsolute"]);
        assert!(evidence.get("solution").is_none()&&evidence.get("frontier").is_none());
        Ok(())
    }

    #[test]
    fn actual_nonrepresentable_simultaneous_finite_contacts_exchange_coupled_momentum()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let(mut input,mut program)=restitution_fixture(false);
        let scalar_law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        let k=|v:f64|json!({"op":"constant","value":v});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let coupled=e("add",vec![q(3),e("mul",vec![k(0.5),e("sub",vec![q(0),k(1.)])])]);
        fn use_coupled_height(row:&mut Value,coupled:&Value){
            if row["op"]=="coordinate"&&row["index"]==3{*row=coupled.clone();return;}
            match row{
                Value::Array(values)=>for v in values{use_coupled_height(v,coupled);},
                Value::Object(values)=>for v in values.values_mut(){use_coupled_height(v,coupled);},
                _=>(),
            }
        }
        let(mut constraints,mut vertices,mut triangles)=(vec![],vec![],vec![]);
        for i in 0..2{
            let(mut block,_)=restitution_fixture_with_offset(false,k(0.),i as f64*6.);
            rebind_fixture_graph(&mut block,i);
            if i==1{use_coupled_height(&mut block,&coupled);}
            block["constraints"][0]["id"]=json!(format!("nonrational:{i}"));
            constraints.push(block["constraints"][0].clone());
            for(j,row)in block["collisionGeometry"]["vertices"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("vertex:{i}:{j}"));vertices.push(row);
            }
            for(j,row)in block["collisionGeometry"]["triangles"].as_array().unwrap().iter().enumerate(){
                let mut row=row.clone();row["id"]=json!(format!("triangle:{i}:{j}"));
                row["vertices"]=json!((0..3).map(|k|6*i+3*j+k).collect::<Vec<_>>());triangles.push(row);
            }
        }
        // The two visible finite contacts are spatially separate, but the
        // actual second attached body's height depends on both inertial
        // coordinates. At t=sqrt(1/2), G=[[1,0],[1/2,1]] and its Gram has a
        // nonzero 1/4 off-diagonal. Sequential jumps cannot pass this.
        input["collisionGeometry"]["vertices"]=Value::Array(vertices);
        input["collisionGeometry"]["triangles"]=Value::Array(triangles);
        declare_composite_fixture_surfaces(&mut input["collisionGeometry"]);
        input["constraints"]=Value::Array(constraints);
        input["discoverContactImpact"]=json!({"schema":"asterion.native-initial-frictionless-impact-manifold/1",
            "contacts":[{"constraint":"nonrational:0","restitution":0.5},{"constraint":"nonrational:1","restitution":0.5}],
            "maximumMomentumResidualNewtonSeconds":scalar_law["maximumMomentumResidualNewtonSeconds"],
            "maximumNormalSpeedResidualMetresPerSecond":scalar_law["maximumNormalSpeedResidualMetresPerSecond"]});
        input["state"]=json!({"coordinates":[1.5,0.,0.,1.5,0.,0.],"velocity":vec![0.;6]});
        input["coordinateUnits"]=json!(vec!["m";6]);input["forceUnits"]=json!(vec!["N";6]);
        input["inverseMass"]["diagonal"]=json!(vec![0.5;6]);
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});input["dt"]=json!(1.);input["damping"]=json!(0.);
        input["forces"]=json!([-4.,0.,0.,-4.,0.,0.]);
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumContactIsolationDepth"]=json!(40);
        program["continuous"]["maximumContactIsolationCells"]=json!(256);
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        program["continuous"]["boundedInwardEventExecution"]=json!({
            "schema":"asterion.native-bounded-inward-event-execution/1","maximumClockErrorSeconds":1e-10,
            "maximumPositionErrorMetres":1e-10,"maximumVelocityErrorMetresPerSecond":1e-9,
            "maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8});
        let result=super::super::execute(&program,&input,&mut b,&c)?;
        let cells=result["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual two hybrid flight cells")?;
        let event=&cells[0]["integration"]["boundedInwardEvent"];
        assert_eq!(event["competingPhysicalRootOrder"]["simultaneousRelations"][0]["exactPolynomialCommonRootWithinBothBrackets"],true);
        let physical=&event["physicalRoot"];
        let cross=&physical["coupledEffectiveInverseMassEnclosures"][0][1];
        assert!((real(&cross[0])?..=real(&cross[1])?).contains(&0.25));
        let impulse=&cells[1]["integration"]["initialContactImpact"];
        assert_eq!(event["representativeImpulse"],*impulse);
        for(index,wanted)in [1.5*2f64.sqrt(),3.*2f64.sqrt()].into_iter().enumerate(){
            let row=&physical["coupledPhysicalContactProofs"][index]["actualImpulseEnclosureNewtonSeconds"];
            assert!((real(&row[0])?..=real(&row[1])?).contains(&wanted));
            assert!((real(&impulse["coupledContacts"][index]["impulseNewtonSeconds"])?-wanted).abs()<1e-9);
        }
        assert!(cells.iter().all(|cell|cell["continuousVerification"]["state"]=="proved"));
        program["continuous"]["boundedInwardEventExecution"]["maximumClockErrorSeconds"]=json!(1e-16);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn elastic_ballistic_hybrid_cycle_replays_exact_internal_contact_and_phase_seam(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let (mut step,mut program)=restitution_fixture(false);
        let mut law=step.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        law["restitution"]=json!(1.);
        step["discoverContactImpact"]=law;
        step["trajectory"]=json!({"interpolation":"cubic-hermite"});
        step["dt"]=json!(2.);step["damping"]=json!(0.);step["forces"]=json!([-4.]);
        step["clock"]["end"]=json!({"numerator":2,"denominator":1});
        program["operation"]=json!("periodic-cycle");
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["shooting"]=json!({"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-9,
            "maximumIterations":4,"maximumLineSearch":4,"allowExactHybridCycle":true});
        let mut input=json!({"initial":{"coordinates":[1.75],"velocity":[-1.]},"stateScale":[1.,1.],
            "fixed":[],"steps":[step]});
        let output=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(output["method"],"exact-hybrid-cycle-replay");
        assert_eq!(output["converged"],true);
        assert_eq!(output["final"],input["initial"]);
        let cells=output["frames"][0]["segmentFrames"].as_array().unwrap();
        assert_eq!(cells.len(),2);
        assert_eq!(cells[1]["integration"]["discoveredImpactClock"],json!({"numerator":1,"denominator":2}));
        assert_eq!(cells[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
        let mut staged_program=program.clone();staged_program["operation"]=json!("periodic-cycle-stage");
        let seed=super::super::execute(&staged_program,&input,&mut b,&c).unwrap();
        input["frontier"]=seed["frontier"].clone();
        let replay=super::super::execute(&staged_program,&input,&mut b,&c).unwrap();
        input["frontier"]=replay["frontier"].clone();
        let completed=super::super::execute(&staged_program,&input,&mut b,&c).unwrap();
        assert_eq!(completed["solution"],output);
        let mut forged=input.clone();
        forged["frontier"]["replay"]["currentBits"][0]=json!("4000000000000000");
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();forged["steps"][0]["forces"][0]=json!(-8.);
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();
        forged["frontier"]["replay"]["frames"][0]["segmentFrames"][0]["continuousVerification"]["path"]["startVelocity"][0]=json!(-5.);
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();
        forged["frontier"]["replay"]["frames"][0]["segmentFrames"][1]["integration"]["sourceClock"]["start"]=
            json!({"numerator":5,"denominator":8});
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();
        forged["frontier"]["replay"]["frames"][0]["segmentFrames"][1]["continuousVerification"]["path"]["startVelocity"][0]=json!(3.);
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();
        forged["frontier"]["replay"]["frames"][0]["segmentFrames"][0]["continuousVerification"]["state"]=json!("unresolved");
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        forged=input.clone();
        forged["frontier"]["replay"]["frames"][0]["segmentFrames"][0]["continuousVerification"]["path"]["startTime"]=json!(0.125);
        assert!(super::super::execute(&staged_program,&forged,&mut b,&c).is_err());
        input["frontier"]=Value::Null;
        program["shooting"]["allowExactHybridCycle"]=json!(false);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
        program["shooting"]["allowExactHybridCycle"]=json!(true);
        input["initial"]["coordinates"]=json!([2.75]);
        let unresolved=super::super::execute(&program,&input,&mut b,&c);
        assert!(unresolved.as_ref().is_err()||unresolved.unwrap()["converged"]!=true);
    }

    #[test]
    fn bounded_hybrid_pattern_finds_and_replays_an_exact_event_orbit_from_a_non_event_seed(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let (mut step,mut program)=restitution_fixture(false);
        let mut law=step.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        law["restitution"]=json!(1.);step["discoverContactImpact"]=law;
        step["trajectory"]=json!({"interpolation":"cubic-hermite"});
        step["dt"]=json!(2.);step["damping"]=json!(0.);step["forces"]=json!([-4.]);
        step["clock"]["end"]=json!({"numerator":2,"denominator":1});
        program["operation"]=json!("periodic-cycle-stage");
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["shooting"]=json!({"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-9,
            "maximumIterations":4,"maximumLineSearch":4,"allowExactHybridCycle":true,
            "hybridPattern":{"schema":"asterion.native-hybrid-pattern-shooting/1","maximumRounds":2,
                "maximumProbes":3,"initialScaledStep":1.,"maximumScaledDisplacement":1.}});
        let mut input=json!({"initial":{"coordinates":[1.75],"velocity":[0.]},"stateScale":[1.,1.],
            "fixed":[{"index":0,"value":1.75}],"steps":[step]});
        let nominated=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(nominated["frontier"]["candidateBits"][1],json!(format!("{:016x}",(-1f64).to_bits())));
        input["frontier"]=nominated["frontier"].clone();
        let mut forged=input.clone();
        forged["frontier"]["candidateBits"][1]=json!(format!("{:016x}",(-3f64).to_bits()));
        assert!(super::super::execute(&program,&forged,&mut b,&c).is_err());
        let independently_verified=super::super::execute(&program,&input,&mut b,&c).unwrap();
        input["frontier"]=independently_verified["frontier"].clone();
        let result=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(result["solution"]["converged"],true);
        assert_eq!(result["solution"]["continuousVerification"]["hybridSeam"]["state"],"exact-same-native-phase");
        program["shooting"]["hybridPattern"]["maximumProbesPerStage"]=json!(1);
        input["frontier"]=Value::Null;
        let resumed_seed=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(resumed_seed["frontier"]["finalize"],false);
        assert_eq!(resumed_seed["frontier"]["hybridPatternFrontier"]["used"],1);
        input["frontier"]=resumed_seed["frontier"].clone();
        let mut forged=input.clone();
        forged["frontier"]["hybridPatternFrontier"]["used"]=json!(100);
        assert!(super::super::execute(&program,&forged,&mut b,&c).is_err());
        let nominated=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(nominated["frontier"]["finalize"],true);
        assert_eq!(nominated["frontier"]["candidateBits"][1],json!(format!("{:016x}",(-1f64).to_bits())));

    }

    #[test]
    fn derives_an_exact_elastic_orbit_from_the_actual_law_not_the_incidental_seed(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let (mut step,mut program)=restitution_fixture(false);
        let mut law=step.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        law["restitution"]=json!(1.);
        step["discoverContactImpact"]=law;
        step["trajectory"]=json!({"interpolation":"cubic-hermite"});
        step["dt"]=json!(2.);step["damping"]=json!(0.);step["forces"]=json!([-4.]);
        step["clock"]["end"]=json!({"numerator":2,"denominator":1});
        program["operation"]=json!("periodic-cycle");
        program["continuous"]["allowConstantForceBallisticDiscovery"]=json!(true);
        program["shooting"]=json!({"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-9,
            "maximumIterations":4,"maximumLineSearch":4,"allowExactHybridCycle":true,"deriveElasticAffineOrbitSeed":true});
        let mut input=json!({"initial":{"coordinates":[100.],"velocity":[-17.]},"stateScale":[1.,1.],
            "fixed":[],"steps":[step]});
        let result=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(result["converged"],true);
        assert_eq!(result["initial"],json!({"coordinates":[2.],"velocity":[0.]}));
        assert_eq!(result["initial"],result["final"]);
        assert_eq!(result["frames"][0]["segmentFrames"][0]["state"]["coordinates"],json!([1.]));
        assert_eq!(result["continuousVerification"]["hybridSeam"]["initialPhaseSource"],
            "derived-from-actual-barrier-force-metric-and-period");
        input["fixed"]=json!([{"index":0,"value":100.}]);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
        input["fixed"]=json!([]);input["steps"][0]["discoverContactImpact"]["restitution"]=json!(0.75);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn signed_affine_time_forcing_finds_a_real_cubic_impact_and_restarts_with_actual_acceleration(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let (mut input,mut program)=restitution_fixture(false);
        let law=input.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        input["discoverContactImpact"]=law;
        input["trajectory"]=json!({"interpolation":"cubic-hermite"});
        input["dt"]=json!(1.25);input["damping"]=json!(0.);input["forces"]=json!([0.]);
        input["forceExpressions"]=json!([{"op":"mul","args":[-12.,{"op":"time"}]}]);
        input["stateScale"]=json!([1.,1.]);input["forceScale"]=json!([1.]);
        input["state"]=json!({"coordinates":[2.],"velocity":[0.],"multipliers":[]});
        input["clock"]["end"]=json!({"numerator":5,"denominator":4});
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(true);
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(true);
        program["continuous"]["maximumAffineAccelerationErrorMetresPerSecondSquared"]=json!(1e-8);
        let actual=super::super::execute(&program,&input,&mut b,&c).unwrap();
        let cells=actual["segmentFrames"].as_array().unwrap();
        assert_eq!(cells.len(),2);
        assert_eq!(cells[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":1}));
        assert_eq!(cells[0]["state"]["velocity"],json!([-3.]));
        assert_eq!(cells[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([1.5]));
        assert_eq!(cells[1]["state"]["coordinates"],json!([1.171875]));
        assert_eq!(cells[1]["state"]["velocity"],json!([-0.1875]));
        assert!(cells.iter().all(|f|f["integration"]["affineTimeForceObservation"]["independentSourceForceExpressionsReopened"]==true));
        let mut direct=input.clone();
        direct.as_object_mut().unwrap().remove("inverseMass");
        direct["massMatrix"]=json!({"entries":[[{"op":"constant","value":4.}]]});
        direct["forceExpressions"]=json!([{"op":"mul","args":[-24.,{"op":"time"}]}]);
        program["continuous"]["allowConstantDirectMassForAffineFlight"]=json!(true);
        program["continuous"]["maximumAffineForceResidualNewtons"]=json!(1e-8);
        let direct=super::super::execute(&program,&direct,&mut b,&c).unwrap();
        let direct_cells=direct["segmentFrames"].as_array().unwrap();
        assert_eq!(direct_cells.len(),2);
        assert_eq!(direct_cells[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":1}));
        assert_eq!(direct_cells[1]["state"]["coordinates"],cells[1]["state"]["coordinates"]);
        assert!(direct_cells.iter().all(|f|f["integration"]["affineTimeForceObservation"]["usesAuthoredDirectConstantMass"]==true));
        program["continuous"]["allowPolynomialContactDiscovery"]=json!(false);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn automatic_law_commits_a_terminal_impulse_without_rewriting_the_approach(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut inputs,program)=restitution_fixture(false);
        let law=inputs.as_object_mut().unwrap().remove("initialContactImpact").unwrap();
        inputs["discoverContactImpact"]=law;
        inputs["state"]=json!({"coordinates":[3.],"velocity":[-2.],"multipliers":[]});
        inputs["trajectory"]=json!({"interpolation":"cubic-hermite"});
        inputs["dt"]=json!(1.);inputs["damping"]=json!(0.);inputs["forces"]=json!([0.]);
        let actual=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        let frames=actual["segmentFrames"].as_array().unwrap();
        assert_eq!(frames.len(),1);
        let old=&frames[0];
        assert_eq!(old["continuousVerification"]["state"],"proved");
        assert_eq!(old["state"]["coordinates"],json!([1.]));
        assert_eq!(old["state"]["velocity"],json!([-2.]));
        assert_eq!(old["continuousVerification"]["path"]["endVelocity"],json!([-2.]));
        let proof=&old["integration"]["terminalContactImpact"];
        assert_eq!(proof["originalClock"],inputs["clock"]["end"]);
        assert_eq!(proof["actualPostImpactVelocity"],json!([1.]));
        assert_eq!(actual["state"]["velocity"],json!([1.]));
        inputs["time"]=json!(1.);
        inputs["clock"]["start"]=json!({"numerator":1,"denominator":1});
        inputs["clock"]["end"]=json!({"numerator":2,"denominator":1});
        inputs["state"]=actual["state"].clone();
        let next=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(next["state"]["coordinates"],json!([2.]));
        assert_eq!(next["integration"]["terminalContactImpact"],Value::Null);
        assert_eq!(next["integration"]["initialContactImpact"],Value::Null);
    }

    #[test]
    fn actual_isotropic_coulomb_impact_observes_stick_slide_and_rejects_a_wrong_frame(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<27);
        let (mut inputs,program)=restitution_fixture(true);
        let (sliding,receipt)=apply(&inputs,&program,&[1.,0.,0.],&[-2.,1.,0.],&mut b,&c).unwrap().unwrap();
        assert_eq!(sliding[0],1.);
        assert!((sliding[1]-0.25).abs()<1e-12&&sliding[2]==0.);
        let proof=&receipt["coulombTangentialImpulse"];
        assert_eq!(proof["kind"],"sliding");
        assert!((proof["actualTangentImpulseNewtonSeconds"][0].as_f64().unwrap()+1.5).abs()<1e-12);
        let (sticking,receipt)=apply(&inputs,&program,&[1.,0.,0.],&[-2.,0.25,0.],&mut b,&c).unwrap().unwrap();
        assert_eq!(sticking,vec![1.,0.,0.]);
        assert_eq!(receipt["coulombTangentialImpulse"]["kind"],"sticking");
        let mut anisotropic=inputs.clone();anisotropic["inverseMass"]["diagonal"][2]=json!(0.75);
        let (after,proof)=apply(&anisotropic,&program,&[1.,0.,0.],&[-2.,1.,1.],&mut b,&c).unwrap().unwrap();
        assert_eq!(after[0],1.);
        assert_eq!(proof["coulombTangentialImpulse"]["tangentInverseMassPackedSymmetric"],json!([0.5,0.,0.75]));
        assert!(after[1]>0.&&after[2]>0.&&after[1]!=after[2]);
        let mut coupled=inputs.clone();
        coupled["inverseMass"]=json!({"matrix":[[0.5,0.1,0.],[0.1,0.5,0.],[0.,0.,0.75]]});
        let (after,receipt)=apply(&coupled,&program,&[1.,0.,0.],&[-2.,1.,0.],&mut b,&c).unwrap().unwrap();
        assert!((after[0]-1.).abs()<1e-8);
        assert!(receipt["impulseNewtonSeconds"].as_f64().unwrap()>6.);
        assert!(receipt["coulombTangentialImpulse"]["monotoneNormalResidualSlopeLowerBound"].as_f64().unwrap()>0.);
        coupled["inverseMass"]["matrix"][0][1]=json!(0.49);coupled["inverseMass"]["matrix"][1][0]=json!(0.49);
        coupled["constraints"][0]["friction"]["coefficient"]=json!(1.5);
        assert!(apply(&coupled,&program,&[1.,0.,0.],&[-2.,1.,0.],&mut b,&c).is_err());
        inputs["constraints"][0]["friction"]["basisVectors"][0][0]["value"]=json!(0.5);
        assert!(apply(&inputs,&program,&[1.,0.,0.],&[-2.,1.,0.],&mut b,&c).is_err());
    }

    #[test]
    fn actual_planar_impacts_keep_prescribed_slip_inside_the_complete_tangent_disk(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let(mut input,mut program)=restitution_fixture(true);
        input["inverseMass"]["diagonal"][2]=json!(0.);
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-8);
        let (after,proof)=apply(&input,&program,&[1.,0.,0.],&[-2.,0.25,0.],&mut b,&c).unwrap().unwrap();
        assert_eq!(after,vec![1.,0.,0.]);
        assert_eq!(proof["coulombTangentialImpulse"]["zeroFreeMobilityTangentChannels"],json!([false,true]));
        assert_eq!(proof["coulombTangentialImpulse"]["kind"],"sticking");
        let (moved,proof)=apply(&input,&program,&[1.,0.,0.],&[-2.,0.25,0.25],&mut b,&c).unwrap().unwrap();
        let direction=&proof["coulombTangentialImpulse"];
        assert_eq!(direction["kind"],"sliding");
        assert_eq!(moved[2],0.25);
        assert!(direction["actualTangentImpulseNewtonSeconds"][1].as_f64().unwrap()<0.);
        assert_eq!(proof["workBalance"]["state"],"proved-to-signed-joule-tolerance");
        assert!(proof["workBalance"]["prescribedBoundaryWorkBoundsJoules"][0].as_f64().unwrap()>0.);
    }

    #[test]
    fn coupled_coulomb_candidates_share_actual_normal_impulses_before_independent_checks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let (mut inputs,mut program)=restitution_fixture(true);
        program["frictionSolve"]["maximumIterations"]=json!(64);
        let mut inverse=[[0.;6];6];
        for i in 0..6{inverse[i][i]=0.5;}
        inverse[0][3]=0.05;inverse[3][0]=0.05;
        inputs["inverseMass"]=json!({"matrix":inverse});
        let first=inputs["constraints"][0].clone();
        let mut second=first.clone();
        fn shift(value:&mut Value){
            if value["op"]=="coordinate"{
                value["index"]=json!(value["index"].as_u64().unwrap()+3);
            }else if let Some(obj)=value.as_object_mut(){for v in obj.values_mut(){shift(v);}}
            else if let Some(seq)=value.as_array_mut(){for v in seq{shift(v);}}
        }
        shift(&mut second);
        let q=[1.,0.,0.,1.,0.,0.];let v=[-2.,1.,0.,-1.5,1.25,0.];
        let state=expression::State{coordinates:&q,velocity:&v,time:Some(0.)};
        let metric=Metric::parse(&inputs,state,&program,&mut b,&c).unwrap();
        let mut contacts=Vec::new();
        for (constraint,id,rate) in [(&first,"surface-a",v[0]),(&second,"surface-z",v[3])]{
            let equation=&constraint["expression"];
            let (_,gradient)=expression::sparse(equation,state,&program,&mut b,&c).unwrap();
            let (inverse_mass,direction)=metric.direction(&gradient.coordinates,&mut b,&c).unwrap();
            contacts.push(Contact{id,restitution:0.5,equation,constraint,binding:&constraint["friction"]["geometryBinding"],
                gradient,direction,inverse_mass,rate,coulomb:true});
        }
        let (actual,tangent,result,groups,_)=solve_frictional_manifold(&contacts,&metric,state,1e-8,&inputs,exact(0.),true,&program,&mut b,&c).unwrap();
        assert_eq!(groups,vec![vec![0,1]]);
        assert!((result[0]-1.).abs()<1e-8&&(result[3]-0.75).abs()<1e-8);
        assert!(actual[0]<6.&&actual[1]<4.5);
        assert!(tangent.into_iter().all(|v|v.is_some()));
    }

}
