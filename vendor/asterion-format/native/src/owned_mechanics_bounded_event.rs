//! Execute an isolated physical inward zero at a separately identified
//! representable numerical key. Geometry-referenced coordinates must have
//! exact finite values at the algebraic root, proved by polynomial reduction.
//! Other Cartesian coordinates retain their actual free-flight state and
//! independent position, velocity, momentum and acceleration bounds.
use super::*;
use super::super::{continuous::Path,interval::{Range,rational_clock_key},expression,initial_impact};
use crate::operative::contracts::Rational;
#[path="owned_mechanics_bounded_inertia.rs"]mod bounded_inertia;
use bounded_inertia::Inertia;

pub(super) struct Policy{
    clock:f64, position:f64, velocity:f64, acceleration:f64,
}
impl Policy{
    pub(super) fn read(continuous:&Value)->Result<Option<Self>>{
        let Some(row)=optional(continuous,"boundedInwardEventExecution") else{return Ok(None);};
        if row["schema"]!="asterion.native-bounded-inward-event-execution/1"||
            row.as_object().is_none_or(|v|v.len()!=5)||
            continuous["allowPolynomialContactDiscovery"]!=true{
            return Err("E_SCOPE: bounded inward execution requires its own calibrated policy and exact isolation authority".into());
        }
        let p=Self{clock:real(&row["maximumClockErrorSeconds"])?,
            position:real(&row["maximumPositionErrorMetres"])?,
            velocity:real(&row["maximumVelocityErrorMetresPerSecond"])?,
            acceleration:real(&row["maximumFlightAccelerationErrorMetresPerSecondSquared"])?};
        if [p.clock,p.position,p.velocity,p.acceleration].iter().any(|v|*v<=0.){
            return Err("E_SCOPE: positive independent bounded-event error budgets".into());
        }
        Ok(Some(p))
    }
}
type Fraction=(BigInt,BigInt);
fn fraction(v:Rational)->Fraction{(BigInt::from(v.numerator),BigInt::from(v.denominator))}
fn subtract(a:&Fraction,z:&Fraction)->Fraction{(&a.0*&z.1-&z.0*&a.1,&a.1*&z.1)}
fn order(a:&Fraction,z:&Fraction)->std::cmp::Ordering{(&a.0*&z.1).cmp(&(&z.0*&a.1))}
fn wire(v:&Fraction)->Value{json!({"numerator":v.0.to_string(),"denominator":v.1.to_string()})}
fn ratio(v:&Fraction)->Result<Range>{
    // Bracket the exact integer quotient at a 53-bit binary grid before
    // conversion. All floating integer casts below are themselves exact.
    if v.1.sign()!=Sign::Plus{return Err("E_NUMERIC: positive exact event denominator".into());}
    if v.0.sign()==Sign::NoSign{return Ok(Range::exact(0.));}
    let negative=v.0.sign()==Sign::Minus;
    let magnitude=if negative{-&v.0}else{v.0.clone()};
    let shift=52i64+i64::try_from(v.1.bits())?-i64::try_from(magnitude.bits())?;
    if !(-1023..=1022).contains(&shift){return Err("E_NUMERIC: event ratio outside supported normal enclosure".into());}
    let (a,z)=if shift>=0{(magnitude<<shift as usize,v.1.clone())}
        else{(magnitude,&v.1<<(-shift) as usize)};
    let q=&a/&z;
    let low=q.to_string().parse::<u64>()?;
    let high=low.checked_add(u64::from(&a%&z!=BigInt::from(0))).ok_or("E_LIMIT: event ratio grid")?;
    if high>1u64<<53{return Err("E_NUMERIC: exact event quotient grid".into());}
    let scale=2f64.powi(-(shift as i32));
    let out=Range::interval(low as f64,high as f64).mul(Range::exact(scale));
    if !out.defined{return Err("E_NUMERIC: finite event ratio enclosure".into());}
    Ok(if negative{out.neg()}else{out})
}
fn bound(v:Range,limit:f64,label:&str)->Result<f64>{
    if !v.defined||v.low< -limit||v.high>limit{return Err(format!("E_EVIDENCE: bounded inward event exceeds {label}").into());}
    Ok(v.low.abs().max(v.high.abs()))
}
fn add_error(sum:&mut Range,error:Range,limit:f64,label:&str)->Result<()>{
    // A directed L1 bound is also a conservative bound on Euclidean error;
    // a signed vector tolerance must not silently become n scalar grants.
    *sum=sum.add(Range::exact(bound(error,limit,label)?));
    bound(*sum,limit,label)?;
    Ok(())
}
fn root_bracket(start:Rational,end:Rational,p:&Polynomial,grant:(usize,usize,usize),b:&mut Budget,c:&AtomicBool)
    ->Result<(Fraction,Fraction,usize,usize)>{
    let n=degree(p);
    if n==0||n>grant.2||n>6{return Err("E_SCOPE: physical inward ordering exceeds its original polynomial grant".into());}
    let (cells,depth,_)=grant;
    let a=fraction(start);let z=fraction(end);let width=subtract(&z,&a);
    if width.0.sign()!=Sign::Plus{return Err("E_CLOCK: positive physical event interval".into());}
    let controls=bernstein_controls(p,&width.0,&width.1,b,c)?;
    b.reserve(bytes(depth+4,8192)?)?;
    let mut pending=vec![(0u64,0usize,controls)];let mut visited=0usize;
    while let Some((slot,d,controls))=pending.pop(){
        b.charge(512,c)?;visited+=1;
        if visited>cells{return Err("E_LIMIT: bounded inward root isolation work".into());}
        if controls[0].sign()==Sign::Minus{return Err("E_EVIDENCE: earlier inward root was not excluded".into());}
        let at_left=controls[0].sign()==Sign::NoSign&&controls[1].sign()==Sign::Minus;
        let at_right=controls[n].sign()==Sign::NoSign&&controls[n-1].sign()==Sign::Plus&&
            controls[..n].iter().all(|v|v.sign()!=Sign::Minus);
        if at_left||at_right{
            let cell=UnresolvedInwardClock::read(start,end,slot,d,n,visited,b,c)?;
            let exact=if at_left{cell.lower}else{cell.upper};
            if order(&exact,&a).is_le(){return Err("E_EVIDENCE: approaching initial boundary requires supported contact law".into());}
            return Ok((exact.clone(),exact,d,visited));
        }
        if controls[..=n].iter().all(|v|v.sign()!=Sign::Minus){continue;}
        let inward=controls[0].sign()==Sign::Plus&&controls[n].sign()==Sign::Minus&&
            controls[..=n].windows(2).all(|pair|pair[0]>pair[1]);
        if d>=depth{
            if !inward{return Err("E_UNIDENTIFIED: no certified strictly inward root at the admitted isolation depth".into());}
            let cell=UnresolvedInwardClock::read(start,end,slot,d,n,visited,b,c)?;
            return Ok((cell.lower,cell.upper,d,visited));
        }
        let (left,right)=split_controls(controls,n,b,c)?;
        pending.push((slot*2+1,d+1,right));pending.push((slot*2,d+1,left));
    }
    Err("E_EVIDENCE: no physical inward root to execute".into())
}
fn key(lower:&Fraction,upper:&Fraction,start:Rational,end:Rational,policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Value,f64)>{
    let a=fraction(start);let z=fraction(end);
    // Prefer a representable key at or immediately before the root. A
    // rational source key is an execution coordinate, not the physical root.
    for depth in (0..=52usize).rev(){
        b.charge(192,c)?;
        let grid=BigInt::from(1u8)<<depth;
        let number=(&lower.0*&grid)/&lower.1;
        let shared=coefficient_gcd(number.clone(),grid.clone(),b,c)?;
        let Ok(num)=(&number/&shared).to_string().parse::<i64>()else{continue;};
        let Ok(den)=(&grid/shared).to_string().parse::<u64>()else{continue;};
        let value=json!({"numerator":num,"denominator":den});
        let tick=cycle::rational(&value)?;let f=fraction(tick);
        if !order(&a,&f).is_lt()||!order(&f,&z).is_lt()||order(&f,lower).is_gt(){continue;}
        let v=rational_clock_key(tick);
        if !v.defined||v.low!=v.high{continue;}
        let distance=ratio(&subtract(upper,&f))?;
        if distance.defined&&distance.low>=0.&&distance.high<=policy.clock{return Ok((value,distance.high));}
    }
    Err("E_UNIDENTIFIED: no representable interior execution key within signed physical clock error".into())
}
fn stationary_geometry(value:&Value,dependent:&mut[bool],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(8,c)?;
    if value["op"]=="time"||value["op"]=="velocity"{
        return Err("E_SCOPE: bounded finite geometry cannot depend explicitly on event time or velocity".into());
    }
    if value["op"]=="coordinate"{
        *dependent.get_mut(size(&value["index"])?).ok_or("E_BINDING: bounded geometry references an absent coordinate")?=true;
    }
    match value{
        Value::Array(rows)=>{for row in rows{stationary_geometry(row,dependent,b,c)?;}},
        Value::Object(rows)=>{for row in rows.values(){stationary_geometry(row,dependent,b,c)?;}},
        _=>{},
    }
    Ok(())
}

fn exact_contact_coordinate(position:f64,velocity:f64,acceleration:f64,jerk:f64,p:&Polynomial,
    b:&mut Budget,c:&AtomicBool)->Result<f64>{
    b.with_live_scope(|b|{
        b.reserve(49152)?;b.charge(1024,c)?;
        let dyadic=BigInt::from(1u8)<<1074usize;
        let mut divisor=&dyadic*6u8;
        let mut remainder=[dyadic_scaled(position)*6u8,dyadic_scaled(velocity)*6u8,
            dyadic_scaled(acceleration)*3u8,dyadic_scaled(jerk)];
        let order=degree(p);
        if !(1..=3).contains(&order){return Err("E_SCOPE: exact finite configuration needs an isolated linear, quadratic or cubic gap".into());}
        // Pseudo-reduce the true Cartesian coordinate modulo the actual
        // physical gap. At its root these polynomials remain equal over the
        // positive common denominator, without floating division.
        for power in (order..=3).rev(){
            if remainder[power].sign()==Sign::NoSign{continue;}
            b.charge(768,c)?;
            let coefficient=remainder[power].clone();
            for term in &mut remainder{*term*=&p[order];}
            divisor*=&p[order];
            for i in 0..=order{remainder[power-order+i]-=&coefficient*&p[i];}
        }
        if remainder[1..].iter().any(|term|term.sign()!=Sign::NoSign){
            return Err("E_UNIDENTIFIED: actual finite contact geometry retains nonconstant coordinate at the physical root".into());
        }
        let [mut value,..]=remainder;
        if divisor.sign()==Sign::Minus{value=-value;divisor=-divisor;}
        let enclosure=ratio(&(value.clone(),divisor.clone()))?;
        let centre=enclosure.low+0.5*(enclosure.high-enclosure.low);
        [centre,enclosure.low,enclosure.high].into_iter().find(|candidate|
            candidate.is_finite()&&dyadic_scaled(*candidate)*&divisor==&value*&dyadic)
            .ok_or_else(||"E_UNIDENTIFIED: actual finite contact coordinate is not represented exactly".into())
    })
}

// Reopen the admitted source as exact rational expressions over the
// original rational clock; the native integrator's rounded acceleration
// and jerk are not authority for the physical root.
pub(super) fn exact_source_accelerations(interval:&Value,start:Rational,forces:&[f64],accel:&[f64],
    jerk:&[f64],limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let inertia=Inertia::read(interval,accel.len(),b,c)?;
        prove_source_accelerations(interval,start,&inertia,forces,accel,jerk,limits,b,c)
    })
}
fn prove_source_accelerations(interval:&Value,start:Rational,inertia:&Inertia<'_>,forces:&[f64],accel:&[f64],
    jerk:&[f64],limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let dyadic=BigInt::from(1u8)<<1074usize;
    let n=inertia.len();
    if forces.len()!=n||accel.len()!=n||(!jerk.is_empty()&&jerk.len()!=n)||
        forces.iter().chain(accel).chain(jerk).any(|x|!x.is_finite()){
        return Err("E_BINDING: complete finite independent source acceleration".into());
    }
    let authored=if jerk.is_empty(){None}else{
        Some(interval["forceExpressions"].as_array().filter(|v|v.len()==n)
            .ok_or("E_SCOPE: separately admitted complete affine-time force source")?)
    };
    if let Inertia::Diagonal(values)=inertia{
        // Sparse original coordinate lanes stay O(1) scratch with no
        // cross-axis work: the dense route must not burden common cases.
        return b.with_live_scope(|b|{
            b.reserve(8192)?;
            for i in 0..n{
                b.charge(512,c)?;
                let inverse=dyadic_scaled(real(&values[i])?);
                let base=dyadic_scaled(forces[i]);
                if let Some(rows)=authored{
                    b.with_live_scope(|b|->Result<()>{
                        let mut visited=0;
                        let empty=json!({"coordinates":[],"velocity":[]});
                        let exact=rational_gap(&rows[i],&empty,&[],&[],[1,1],Some(start),limits,1,0,&mut visited,b,c)?;
                        let p=&exact.numerators[0]*&dyadic+&base*&exact.denominator;
                        if dyadic_scaled(accel[i])*&dyadic*&exact.denominator!=&inverse*p||
                            dyadic_scaled(jerk[i])*&exact.denominator!=&inverse*&exact.numerators[1]{
                            return Err("E_UNIDENTIFIED: actual affine derivative differs from original diagonal physical forces".into());
                        }
                        Ok(())
                    })?;
                }else if dyadic_scaled(accel[i])*&dyadic!=inverse*base{
                    return Err("E_UNIDENTIFIED: actual constant acceleration differs from original diagonal physical forces".into());
                }
            }
            Ok(())
        });
    }
    b.with_live_scope(|b|->Result<()>{
        // Compute exact constant and affine source terms only once per
        // physical axis, before mixing them through actual inverse inertia.
        b.reserve(bytes(n,8192)?.checked_add(32768).ok_or("E_LIMIT: exact source kinetic coefficients")?)?;
        let mut sources=Vec::new();sources.try_reserve_exact(n)?;
        for (i,&force) in forces.iter().enumerate(){
            b.charge(1024,c)?;
            let base=dyadic_scaled(force);
            if let Some(rows)=authored{
                let terms=b.with_live_scope(|b|->Result<_>{
                    let mut visited=0;
                    let empty=json!({"coordinates":[],"velocity":[]});
                    let exact=rational_gap(&rows[i],&empty,&[],&[],[1,1],Some(start),limits,1,0,&mut visited,b,c)?;
                    let denominator=exact.denominator;
                    let origin=&exact.numerators[0]*&dyadic+&base*&denominator;
                    let slope=exact.numerators[1].clone();
                    if [&origin,&slope,&denominator].into_iter().any(|v|v.bits()>8192){
                        return Err("E_LIMIT: original exact affine force coefficient width".into());
                    }
                    Ok((origin,slope,denominator))
                })?;
                sources.push(terms);
            }else{sources.push((base,BigInt::from(0u8),BigInt::from(1u8)));}
        }
        for i in 0..n{
            let mut first=BigInt::from(0u8);let mut next=BigInt::from(0u8);let mut denominator=BigInt::from(1u8);
            inertia.row(i,|j,entry,b|{
                b.charge(3072,c)?;
                let (p,q,d)=&sources[j];
                if p.sign()==Sign::NoSign&&q.sign()==Sign::NoSign{return Ok(());}
                let w=dyadic_scaled(entry);
                let common=coefficient_gcd(denominator.clone(),d.clone(),b,c)?;
                let left=d/&common;let right=&denominator/&common;
                first=&first*&left+&w*p*&right;
                next=&next*&left+&w*q*&right;
                denominator=&denominator*left;
                if [&first,&next,&denominator].into_iter().any(|v|v.bits()>16384){
                    return Err("E_LIMIT: actual exact inverse inertia force combination width".into());
                }
                Ok(())
            },b,c)?;
            if dyadic_scaled(accel[i])*&dyadic*&denominator!=first||
                !jerk.is_empty()&&dyadic_scaled(jerk[i])*&denominator!=next{
                return Err("E_UNIDENTIFIED: actual acceleration or jerk does not exactly bind the original inverse inertia and forces".into());
            }
        }
        Ok(())
    })
}

fn exact_gradient(program:&Value,equation:&Value,coordinates:&[f64],dependent:&[bool],normal:bool,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let n=coordinates.len();
    let zero=vec![0.;n];
    let state=expression::State{coordinates,velocity:&zero,time:None};
    let (gap,gradient)=expression::sparse(equation,state,program,b,c)?;
    if !gap.is_finite()||(normal&&(gap!=0.||gradient.coordinates.is_empty()))||!gradient.velocity.is_empty(){
        return Err("E_EVIDENCE: exact-root contact has no actual active position gradient".into());
    }
    let mut actual=vec![0.;n];
    for &(i,value) in &gradient.coordinates{
        *actual.get_mut(i).ok_or("E_BINDING: actual finite contact normal coordinate extent")?=value;
    }
    let gradient_bytes=gradient.bytes()?;drop(gradient);b.release(gradient_bytes);
    b.with_live_scope(|b|->Result<()>{
        let at_root=exact_root_chart::jet(equation,coordinates,None,limits,b,c)?;
        if normal&&at_root.numerators[0].sign()!=Sign::NoSign{return Err("E_EVIDENCE: physical root geometry is not exactly active".into());}
        Ok(())
    })?;
    let dyadic=BigInt::from(1u8)<<1074usize;
    for i in 0..n{
        b.charge(16,c)?;
        if !dependent[i]{
            if actual[i]!=0.{return Err("E_EVIDENCE: geometry-independent coordinate has an unexpected impulse direction".into());}
            continue;
        }
        b.with_live_scope(|b|->Result<()>{
            let source=exact_root_chart::jet(equation,coordinates,Some(i),limits,b,c)?;
            if dyadic_scaled(actual[i])*&source.denominator!=&source.numerators[1]*&dyadic{
                return Err("E_UNIDENTIFIED: actual physical-root normal derivative is not exactly represented".into());
            }
            Ok(())
        })?;
    }
    Ok(actual)
}

// A common polynomial factor is only useful if its own real zero lies inside
// both independently isolated first-inward brackets. Merely overlapping
// brackets, matching their midpoint, or sharing another root is insufficient.
fn same_physical_root(a:&Polynomial,z:&Polynomial,ab:&(Fraction,Fraction),zb:&(Fraction,Fraction),
    origin:&Fraction,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let intersection_low=if order(&ab.0,&zb.0).is_lt(){&zb.0}else{&ab.0};
    let intersection_high=if order(&ab.1,&zb.1).is_gt(){&zb.1}else{&ab.1};
    if order(intersection_low,intersection_high).is_gt(){return Ok(false);}
    b.with_live_scope(|b|{
        b.reserve(262144)?;
        let Some(g)=exact_polynomial_gcd(a.clone(),z.clone(),b,c)?else{return Ok(false);};
        let n=degree(&g);
        if n==0{return Ok(false);}
        let sign_at=|absolute:&Fraction,b:&mut Budget|->Result<Sign>{
            let (num,den)=subtract(absolute,origin);
            let mut value=g[n].clone();
            let mut factor=BigInt::from(1u8);
            for k in (0..n).rev(){
                b.charge(4096,c)?;
                factor*=&den;
                value=value*&num+&g[k]*&factor;
                if value.bits()>32768{return Err("E_LIMIT: exact common algebraic contact clock".into());}
            }
            Ok(value.sign())
        };
        let left=sign_at(intersection_low,b)?;
        let right=sign_at(intersection_high,b)?;
        Ok(left==Sign::NoSign||right==Sign::NoSign||left!=right)
    })
}

#[cfg(test)]
pub(super) fn competing_boundary(staged:&[(&Value,&Value)],interval:&Value,preview:&Value,
    acceleration:&[f64],jerk:&[f64],limits:[usize;2],grant:(usize,usize,usize),
    allow_normalized_face:bool,b:&mut Budget,c:&AtomicBool)->Result<(usize,Value)>{
    let (active,proof)=competing_manifold(staged,interval,preview,acceleration,jerk,limits,grant,allow_normalized_face,b,c)?;
    if active.len()!=1{return Err("E_SCOPE: simultaneous roots cannot authorize a scalar impulse".into());}
    Ok((active[0],proof))
}

/// Independently order the original contact roster. Every earlier or
/// ambiguous candidate is excluded or joined by an exact common-root proof.
pub(super) fn competing_manifold(staged:&[(&Value,&Value)],interval:&Value,preview:&Value,
    acceleration:&[f64],jerk:&[f64],limits:[usize;2],grant:(usize,usize,usize),
    allow_normalized_face:bool,b:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,Value)>{
    let n=acceleration.len();
    if staged.len()<2||n==0||preview["coordinates"].as_array().is_none_or(|v|v.len()!=n)||
        preview["velocity"].as_array().is_none_or(|v|v.len()!=n)||
        acceleration.iter().any(|v|!v.is_finite())||
        !jerk.is_empty()&&(jerk.len()!=n||jerk.iter().any(|v|!v.is_finite()))||
        jerk.is_empty()&&optional(interval,"forceExpressions").is_some()||real(&interval["damping"])?!=0.||
        ["massMatrix","viscousMetric"].into_iter().any(|key|optional(interval,key).is_some()){
        return Err("E_SCOPE: competing bounded impact order requires independently exact fixed Cartesian inertial forcing".into());
    }
    let forces=super::super::vector(&interval["forces"],n,b)?;
    let start_row=&interval["clock"]["start"];let end_row=&interval["clock"]["end"];
    let start=cycle::rational(start_row)?;let end=cycle::rational(end_row)?;
    exact_source_accelerations(interval,start,&forces,acceleration,jerk,limits,b,c)?;
    b.reserve(bytes(staged.len(),8192)?.checked_add(bytes(n,16)?).ok_or("E_LIMIT: entire bounded contact root roster")?)?;
    let mut roots=Vec::<Option<((Fraction,Fraction),Polynomial)>>::new();
    roots.try_reserve_exact(staged.len())?;
    for (_,equation) in staged{
        let root=b.with_live_scope(|b|->Result<Option<((Fraction,Fraction),Polynomial)>>{
            let mut visited=0;
            // Each signed competitor, even one whose actual face deforms,
            // needs an independent inward time enclosure. This does not
            // waive the separately checked geometry/impulse execution scope.
            let p=if allow_normalized_face{
                normalized_contact_polynomial(equation,preview,acceleration,jerk,[start_row,end_row],start,limits,grant,b,c)?
            }else{
                along_jets(equation,preview,acceleration,jerk,[2,6],Some(start),limits,grant.2,0,&mut visited,b,c)?
            };
            if degree(&p)>grant.2{return Err("E_SCOPE: competing contact gap exceeds its enrolled polynomial degree".into());}
            match polynomial_clock(start_row,end_row,p.clone(),grant.0,grant.1,b,c){
                Ok(Some(key))=>{let exact=fraction(cycle::rational(&key)?);Ok(Some(((exact.clone(),exact),p)))},
                Ok(None)=>Ok(None),
                Err(error) if is_unrepresentable_contact_clock(error.as_ref())=>{
                    let (low,high,_,_)=root_bracket(start,end,&p,grant,b,c)?;
                    Ok(Some(((low,high),p)))
                },
                Err(error)=>Err(error),
            }
        })?;
        roots.push(root);
    }
    // A lower-endpoint minimum is only a nomination. Strict separation
    // of the complete enclosures is the independent order predicate.
    let mut first:Option<usize>=None;
    for (i,root) in roots.iter().enumerate(){
        b.charge(192,c)?;
        if let Some(((lo,_),_))=root{
            let earlier=if let Some(j)=first{
                let ((previous,_),_)=roots[j].as_ref().ok_or("E_INTEGRITY: nominated root enclosure")?;
                order(lo,previous).is_lt()
            }else{true};
            if earlier{first=Some(i);}
        }
    }
    let index=first.ok_or("E_EVIDENCE: no physical inward boundary in the complete competing flight")?;
    let (chosen,p)=roots[index].as_ref().ok_or("E_INVARIANT: proved selected physical inward root")?;
    let (low,high)=chosen;
    let origin=fraction(start);
    let mut active=Vec::new();active.try_reserve_exact(staged.len())?;
    let mut joined=Vec::new();joined.try_reserve_exact(staged.len().saturating_sub(1))?;
    let mut exclusions=Vec::new();exclusions.try_reserve_exact(staged.len()-1)?;
    for (i,root) in roots.iter().enumerate(){
        b.charge(384,c)?;
        if i==index{active.push(i);continue;}
        let relation=if let Some((bracket,q))=root{
            let (a,z)=bracket;
            if !order(high,a).is_lt(){
                if !same_physical_root(p,q,chosen,bracket,&origin,b,c)?{
                    return Err("E_SCOPE: overlapping competing brackets lack a proved common finite contact root".into());
                }
                active.push(i);
                joined.push(json!({"constraint":staged[i].0["constraint"],"lowerAbsolute":wire(a),"upperAbsolute":wire(z),
                    "exactPolynomialCommonRootWithinBothBrackets":true}));
                continue;
            }
            json!({"state":"independently-later-inward-root","lowerAbsolute":wire(a),"upperAbsolute":wire(z)})
        }else{json!({"state":"no-inward-crossing-in-full-source-window"})};
        exclusions.push(json!({"constraint":staged[i].0["constraint"],"relation":relation}));
    }
    let mut evidence=json!({"schema":"asterion.native-competing-affine-flight-root-order/1",
        "selectedConstraint":staged[index].0["constraint"],
        "physicalRootLowerAbsolute":wire(low),"physicalRootUpperAbsolute":wire(high),"origin":start_row,
        "excludedRelations":exclusions,"simultaneousRelations":joined,"completeRelationCount":staged.len(),
        "actualMovingPolynomialRelationsChecked":true,"normalizedOrientedFaceNominationAdmitted":allow_normalized_face,
        "otherRelationExcludedAtAndBeforeSelectedRoot":true});
    // Preserve the existing two-wall replay contract. Larger rosters are
    // represented by the complete independently checked exclusions above.
    if staged.len()==2&&active.len()==1{
        evidence["excludedConstraint"]=evidence["excludedRelations"][0]["constraint"].clone();
        evidence["otherRelation"]=evidence["excludedRelations"][0]["relation"].clone();
    }
    Ok((active,evidence))
}

#[derive(Debug)]
pub(super) struct CoulombBranchBlocked {pub(super) observation:Value}
impl std::fmt::Display for CoulombBranchBlocked{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{
        write!(f,"E_AMBIGUITY: {}",self.observation)
    }
}
impl std::error::Error for CoulombBranchBlocked{}

pub(super) struct Event{
    pub(super) clock:Value,
    pub(super) terminal:Vec<f64>,
    pub(super) receipt:Value,
    policy:Policy,
}
impl Event{
    pub(super) fn prepare(program:&Value,interval:&Value,law:&Value,equations:&[&Value],preview:&Value,
        accel:&[f64],jerk:&[f64],limits:[usize;2],grant:(usize,usize,usize),policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let n=accel.len();
        let manifold=law["schema"]=="asterion.native-initial-frictionless-impact-manifold/1"||
            law["schema"]=="asterion.native-initial-coulomb-impact-manifold/1"||law["schema"]==initial_impact::MIXED_MANIFOLD;
        let single=law["schema"]=="asterion.native-initial-frictionless-contact-impact/1"||
            law["schema"]=="asterion.native-initial-coulomb-contact-impact/1";
        let requests=if manifold{
            law["contacts"].as_array().filter(|v|v.len()>=2).map(Vec::as_slice)
                .ok_or("E_BINDING: bounded simultaneous source roster")?
        }else{std::slice::from_ref(law)};
        if !(manifold||single)||equations.len()!=requests.len()||n==0||
            ["coordinateUnits","forceUnits"].iter().zip(["m","N"]).any(|(key,unit)|
                interval[*key].as_array().is_none_or(|v|v.len()!=n||v.iter().any(|value|value!=unit)))||
            optional(interval,"massMatrix").is_some()||optional(interval,"viscousMetric").is_some()||
            (jerk.is_empty()&&optional(interval,"forceExpressions").is_some())||
            (!jerk.is_empty()&&(jerk.len()!=n||program["continuous"]["allowAffineTimeForceIntegration"]!=true)){
            return Err("E_SCOPE: bounded inward execution requires fixed Cartesian inverse inertia and position-only signed finite barriers".into());
        }
        b.reserve(bytes(requests.len(),32)?)?;
        let catalog=interval["constraints"].as_array().ok_or("E_BINDING: signed original algebraic-contact tangent catalog")?;
        let mut tangent_laws=Vec::new();tangent_laws.try_reserve_exact(requests.len())?;
        for request in requests{
            let mut selected=None;
            if initial_impact::contact_uses_coulomb(law,request)?{
                for row in catalog{
                    b.charge(32,c)?;
                    if row["id"]==request["constraint"]&&selected.replace(&row["friction"]).is_some(){
                        return Err("E_BINDING: duplicate original algebraic-contact tangent relation".into());
                    }
                }
                if selected.is_none(){return Err("E_BINDING: actual original algebraic-contact tangent relation".into());}
            }
            tangent_laws.push(selected);
        }
        let vector=|value:&Value,b:&mut Budget|super::super::vector(value,n,b);
        let q0=vector(&preview["coordinates"],b)?;
        let v0=vector(&preview["velocity"],b)?;
        let masses=Inertia::read(interval,n,b,c)?;
        let forces=vector(&interval["forces"],b)?;
        b.reserve(bytes(n,1536)?.checked_add(32768).ok_or("E_LIMIT: actual full-coordinate event witnesses")?)?;
        let mut dependent=vec![false;n];
        stationary_geometry(&interval["collisionGeometry"],&mut dependent,b,c)?;
        stationary_geometry(&interval["constraints"],&mut dependent,b,c)?;
        for equation in equations{stationary_geometry(equation,&mut dependent,b,c)?;}
        let start=cycle::rational(&interval["clock"]["start"])?;
        let end=cycle::rational(&interval["clock"]["end"])?;
        prove_source_accelerations(interval,start,&masses,&forces,accel,jerk,limits,b,c)?;
        let mut visited=0;
        let normalized=program["continuous"]["allowVariableContactNormalization"]==true;
        let p=if normalized{
            normalized_contact_polynomial(equations[0],preview,accel,jerk,[&interval["clock"]["start"],&interval["clock"]["end"]],
                start,limits,grant,b,c)?
        }else{along_jets(equations[0],preview,accel,jerk,[2,6],Some(start),limits,grant.2,0,&mut visited,b,c)?};
        let (lower,upper,depth,cells)=root_bracket(start,end,&p,grant,b,c)?;
        let (clock,time_error)=key(&lower,&upper,start,end,&policy,b,c)?;
        let absolute_start=fraction(start);
        let bracket=(lower.clone(),upper.clone());
        let lo=ratio(&subtract(&lower,&absolute_start))?;
        let hi=ratio(&subtract(&upper,&absolute_start))?;
        let actual_t=Range::interval(lo.low,hi.high);
        let ex=Range::exact;
        let (_,dt)=cycle::clock_projection(&interval["clock"]["start"],&clock)?;
        let numerical_time=ex(dt);
        let mut nominal=Vec::with_capacity(n);
        let mut terminal=Vec::with_capacity(n);
        let mut incoming=Vec::with_capacity(n);
        let mut true_v=Vec::with_capacity(n);
        let mut positions=Vec::with_capacity(n);
        let mut true_geometry=Vec::with_capacity(n);
        let mut root_positions=Vec::with_capacity(n);
        let mut key_positions=Vec::with_capacity(n);
        let mut gauge_indices=Vec::new();gauge_indices.try_reserve_exact(n)?;
        let mut translation_witnesses=Vec::new();translation_witnesses.try_reserve_exact(n)?;
        let mut position_error=ex(0.);let mut velocity_error=ex(0.);let mut physical_position_error=ex(0.);
        for i in 0..n{
            b.charge(160,c)?;
            let slope=jerk.get(i).copied().unwrap_or(0.);
            let (q,u)=if jerk.is_empty(){(q0[i]+dt*v0[i]+(0.5*dt*dt)*accel[i],v0[i]+dt*accel[i])}
                else{(q0[i]+dt*(v0[i]+dt*(0.5*accel[i]+dt/6.*slope)),v0[i]+dt*(accel[i]+0.5*dt*slope))};
            if !q.is_finite()||!u.is_finite(){return Err("E_NUMERIC: actual finite full-state execution coordinate".into());}
            let q_law=|t:Range|{
                let half_acceleration=ex(0.5).mul(ex(accel[i]));
                let cubic=ex(slope).div(ex(6.));
                ex(q0[i]).add(t.mul(ex(v0[i]).add(t.mul(half_acceleration.add(t.mul(cubic))))))
            };
            let occupied=q_law(actual_t);
            let exact_q=if dependent[i]{
                match exact_root_chart::coordinate(q0[i],v0[i],accel[i],slope,&p,&bracket,&absolute_start,occupied,b,c){
                    Ok(value)=>Some(value),
                    Err(error) if matches!(error.to_string().as_str(),
                        "E_SCOPE: exact finite configuration needs an isolated linear, quadratic or cubic gap"|
                        "E_UNIDENTIFIED: actual finite contact geometry retains nonconstant coordinate at the physical root"|
                        "E_UNIDENTIFIED: actual finite contact coordinate is not represented exactly")=>{
                        let Some(mut witness)=root_translation::prove(&interval["collisionGeometry"],i,limits,b,c)?else{return Err(error);};
                        let mut checked=0;
                        for tangent in tangent_laws.iter().flatten(){
                            if !root_translation::tangent_frame_invariant(tangent,i,limits,b,c)?{
                                return Err("E_UNIDENTIFIED: original material tangent frame changes with nonrepresentable world origin".into());
                            }
                            checked+=1;
                        }
                        witness["invariantOriginalMaterialTangentFrames"]=json!(checked);
                        gauge_indices.push(i);translation_witnesses.push(witness);
                        None
                    },
                    Err(error)=>return Err(error),
                }
            }else{None};
            let admitted_q=exact_q.unwrap_or(q);
            let physical_q=exact_q.map(ex).unwrap_or(occupied);
            let physical_v=ex(v0[i]).add(actual_t.mul(ex(accel[i]).add(ex(0.5).mul(ex(slope)).mul(actual_t))));
            add_error(&mut velocity_error,ex(u).sub(physical_v),policy.velocity,"full-state preimpact velocity error")?;
            terminal.push(admitted_q);nominal.push(q);incoming.push(u);true_v.push(physical_v);
            root_positions.push(physical_q);key_positions.push(q_law(numerical_time));
            positions.push(json!([physical_q.low,physical_q.high]));true_geometry.push(exact_q);
        }
        root_translation::choose(program,&interval["collisionGeometry"],&mut terminal,&nominal,&incoming,&gauge_indices,
            &root_positions,&key_positions,policy.position,b,c)?;
        for (i,&accepted) in terminal.iter().enumerate(){
            b.charge(96,c)?;
            add_error(&mut position_error,ex(accepted).sub(key_positions[i]),policy.position,"full-state execution-key position correction")?;
            add_error(&mut physical_position_error,ex(accepted).sub(root_positions[i]),policy.position,"full-state physical-root position error")?;
        }
        // Every original relative finite surface and signed normal is
        // invariant under a certified common translation column. Otherwise
        // all geometry-bearing coordinates must equal the physical root.
        let mut geometry_normals=Vec::new();
        b.reserve(bytes(n.checked_mul(equations.len()).ok_or("E_LIMIT: actual finite contact normal extent")?,32)?)?;
        geometry_normals.try_reserve_exact(equations.len())?;
        for equation in equations{
            let mut equation_scope=vec![false;n];
            stationary_geometry(equation,&mut equation_scope,b,c)?;
            geometry_normals.push(exact_gradient(program,equation,&terminal,&equation_scope,true,limits,b,c)?);
        }
        let mut charts=Vec::new();
        b.reserve(bytes(n.checked_mul(requests.len()).ok_or("E_LIMIT: algebraic tangent Jacobians")?,64)?)?;
        charts.try_reserve_exact(requests.len())?;
        for tangent in tangent_laws{
            let Some(tangent)=tangent else{charts.push(None);continue;};
            tangent_impulse::proper_frame(tangent,&terminal,limits,b,c)?;
            let coefficient=real(&tangent["coefficient"])?;
            if coefficient<=0.{return Err("E_SCOPE: original bounded Coulomb tangent coefficient".into());}
            let source=tangent["expressions"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original material tangent axes")?;
            let mut row=|axis:usize,b:&mut Budget|->Result<Vec<f64>>{
                let mut scope=vec![false;n];
                stationary_geometry(&source[axis],&mut scope,b,c)?;
                exact_gradient(program,&source[axis],&terminal,&scope,false,limits,b,c)
            };
            charts.push(Some(tangent_impulse::Chart{coefficient,rows:[row(0,b)?,row(1,b)?]}));
        }
        let independent_disks=tangent_impulse::independent(&charts,&geometry_normals,&masses,b,c)?;
        let actual_time=rational_clock_key(cycle::rational(&clock)?);
        let mut contact=copy(interval,b,c)?;
        contact["clock"]["start"]=copy(&clock,b,c)?;
        contact["time"]=json!(actual_time.low);
        contact["initialContactImpact"]=copy(law,b,c)?;
        contact["contactImpactBoundary"]=copy(&clock,b,c)?;
        let (after,impulse)=initial_impact::apply(&contact,program,&terminal,&incoming,b,c)?
            .ok_or("E_INVARIANT: bounded event lost actual finite-geometry impulse")?;
        let speed_tol=real(&law["maximumNormalSpeedResidualMetresPerSecond"])?;
        let momentum_tol=real(&law["maximumMomentumResidualNewtonSeconds"])?;
        let observations=if manifold{
            impulse["coupledContacts"].as_array().filter(|v|v.len()==requests.len()).map(Vec::as_slice)
                .ok_or("E_BINDING: bounded simultaneous representative observations")?
        }else{std::slice::from_ref(&impulse)};
        let proof=physical_impulse::observe(&geometry_normals,&charts,independent_disks,&masses,&true_v,&after,requests,observations,&impulse["coulombTangentialImpulse"],
            [speed_tol,momentum_tol,policy.velocity],&program["continuous"],b,c)?;
        if !proof.branches_proven{
            let report=json!({"schema":"asterion.native-blocked-algebraic-coulomb-boundary/1",
                "state":proof.branch_evidence["state"],"operationAdvanced":false,"authorizedImpulse":false,
                "sameOriginalSourceCanBeReobserved":true,
                "immutableOriginalClockWindow":interval["clock"],"physicalRootLowerAbsolute":wire(&lower),"physicalRootUpperAbsolute":wire(&upper),
                "signedSourceConstraints":requests.iter().map(|row|&row["constraint"]).collect::<Vec<_>>(),
                "independentlyEnclosedLocalCandidateContacts":proof.contacts,"independentlyEnclosedLocalCandidateKinetics":proof.combined,
                "alternativeStatus":proof.branch_evidence});
            return Err(Box::new(CoulombBranchBlocked{observation:report}));
        }
        let g=if manifold{Value::Null}else{json!(geometry_normals[0])};
        let effective_inverse=if manifold{Value::Null}else{proof.contacts[0]["effectiveInverseMassEnclosure"].clone()};
        let ideal_lambda=if manifold{Value::Null}else{proof.contacts[0]["actualImpulseEnclosureNewtonSeconds"].clone()};
        let root_velocities=true_v.iter().map(|value|json!([value.low,value.high])).collect::<Vec<_>>();
        let scalar_velocity=if n==1{root_velocities[0].clone()}else{Value::Null};
        let scalar_position=if n==1{json!(true_geometry[0])}else{Value::Null};
        let scalar_nominal=if n==1{json!(nominal[0])}else{Value::Null};
        let mut receipt=json!({
            "schema":"asterion.native-executed-bounded-inward-event/1",
            "physicalRoot":{"lower":wire(&lower),"upper":wire(&upper),"relativeGapPolynomial":p.iter().map(|x|x.to_string()).collect::<Vec<_>>(),
                "origin":interval["clock"]["start"],"partitionDepth":depth,"isolationCellsVisited":cells,
                "earlierInwardRootsExcluded":true,"strictlyInward":true,"exactSpatialContactCoordinate":scalar_position,
                "originalMovingNormalizerAdmitted":normalized,"originalActiveNormalDifferentiatedExactly":true,
                "exactGeometryCoordinates":true_geometry,"actualPositionEnclosureEachCoordinate":positions,
                "positionOnlyCommonWorldTranslationColumns":translation_witnesses,
                "effectiveInverseMassEnclosure":effective_inverse,"exactNormalDerivative":g,
                "actualImpulseEnclosureNewtonSeconds":ideal_lambda,"coupledPhysicalContactProofs":proof.contacts,
                "coupledEffectiveInverseMassEnclosures":proof.gram,"combinedPhysicalNormalTangentSolve":proof.combined,
                "globalOriginalCoulombBranchAuthority":proof.branch_evidence},
            "executionClock":clock,"executionClockIsPhysicalRoot":false,"actualTimeErrorUpperSeconds":time_error,
            "actualPositionCorrectionUpperMetres":position_error.high,"unconstrainedNumericalEndCoordinate":scalar_nominal,
            "unconstrainedNumericalEndCoordinates":nominal,"actualPhysicalRootPositionErrorUpperMetres":physical_position_error.high,
            "physicalRootVelocityEnclosure":scalar_velocity,"physicalRootVelocityEnclosureEachCoordinate":root_velocities,
            "actualIncomingVelocityErrorUpperMetresPerSecond":velocity_error.high,
            "actualOutgoingVelocityErrorUpperMetresPerSecond":proof.post_error,"physicalRootNormalRestitutionResidualUpperMetresPerSecond":proof.normal_error,
            "physicalRootMomentumResidualUpperNewtonSeconds":proof.momentum_error,"physicalRootWorkBalance":proof.work,
            "fullStateErrorNorm":"directed-L1-bound-also-bounds-Euclidean-error",
             "physicalForceLaw":match (jerk.is_empty(),masses.dense()){
                (true,false)=>"exact-constant-diagonal-force",(false,false)=>"exact-authored-affine-time-diagonal-force",
                (true,true)=>"exact-constant-dense-inverse-force",(false,true)=>"exact-authored-affine-time-dense-inverse-force"},
            "physicalAccelerationAtSourceStart":accel,"physicalJerk":jerk,
            "representativeImpulse":impulse,"sameFiniteContactGeometryAtPhysicalRoot":gauge_indices.is_empty(),
            "sameFiniteRelativeContactGeometryAtPhysicalRoot":true,
            "scope":"multi-coordinate position-driven finite contact; exact coupled normal support, independently certified coupled stick/slide branches, and local full-state event errors, not a global trajectory bound",
            "empiricalAcceptance":"pending"});
        if masses.dense(){receipt["independentlyObservedFixedInertia"]=json!("directed-LDLt-over-exact-original-dense-inverse");}
        Ok(Self{clock:clock.clone(),terminal,policy,receipt})
    }
    pub(super) fn verify_flight(&mut self,interval:&Value,preview:&Value,result:&Value,acceleration:&[f64],jerk:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        // Preserve every exact acceptance predicate while exposing which
        // independent boundary rejected the candidate.
        let coordinates_match=result["state"]["coordinates"]==json!(self.terminal);
        let velocity_match=result["state"]["velocity"]==self.receipt["representativeImpulse"]["originalVelocity"];
        let converged=result["converged"]==true;
        let continuous=result["continuousVerification"]["state"]=="proved";
        let force_reopened=jerk.is_empty()||result["integration"]["affineTimeForceObservation"]["independentSourceForceExpressionsReopened"]==true;
        if !(coordinates_match&&velocity_match&&converged&&continuous&&force_reopened){
            return Err(format!("E_EVIDENCE: bounded event candidate did not retain the actual verified incoming path (coordinates={}, velocity={}, converged={}, continuous={}, force-reopened={}; discrete-force={}, geometry={};{})",
                coordinates_match,velocity_match,converged,continuous,force_reopened,
                result["forceVerification"]["state"],result["continuousVerification"]["geometry"]["state"],
                super::super::continuous::failure_location(&result["continuousVerification"])).into());
        }
        let n=acceleration.len();
        let vector=|value:&Value,b:&mut Budget|super::super::vector(value,n,b);
        let q0=vector(&preview["coordinates"],b)?;let v0=vector(&preview["velocity"],b)?;
        let q1=vector(&result["state"]["coordinates"],b)?;let v1=vector(&result["state"]["velocity"],b)?;
        let path=Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,
            dt:real(&interval["dt"])?,cubic:true};
        // The retained cubic's acceleration and the original signed source
        // acceleration are affine in the same execution clock. Their
        // difference throughout the cell is bounded by both endpoints.
        let mut maximum=0f64;
        for u in [0.,1.]{
            let mut endpoint=Range::exact(0.);
            for (i,&a) in acceleration.iter().enumerate(){
                b.charge(128,c)?;
                let exact=Range::exact;
                let source=exact(a).add(exact(jerk.get(i).copied().unwrap_or(0.)).mul(exact(path.dt)).mul(exact(u)));
                add_error(&mut endpoint,path.acceleration(i,exact(u))?.sub(source),
                    self.policy.acceleration,"whole incoming flight acceleration")?;
            }
            maximum=maximum.max(endpoint.high);
        }
        self.receipt["actualWholeFlightAccelerationErrorUpperMetresPerSecondSquared"]=json!(maximum);
        self.receipt["incomingContinuousCollisionAndConstraintProof"]=json!(true);
        drop((q0,v0,q1,v1));b.release(bytes(n,32)?);
        Ok(())
    }
}

// Exact arithmetic used for replay incidence does not round a rational
// physical event onto the native clock. The second interval is independently
// reconstructed from the signed force and boundary law rather than from
// the stored post-impact velocity.
// A conservative multicoordinate admission: every physical degree of
// freedom remains on one exact straight lane. A frictionless elastic impulse
// reverses the whole velocity iff that lane is the signed M^-1 gap normal.
struct ReferenceLane{
    anchor:usize,
    slope:Vec<f64>,
    acceleration:Vec<f64>,
    hit_coordinate:f64,
    gap_slope:Fraction,
}
impl ReferenceLane{
    fn read(definition:&Value,event:&Value,initial:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let n=initial.len()/2;
        let vector=|value:&Value,b:&mut Budget|super::super::vector(value,n,b);
        let inverse=vector(&definition["inverseMass"]["diagonal"],b)?;
        let force=vector(&definition["forces"],b)?;
        let root=&event["physicalRoot"];
        let gradient=vector(&root["exactNormalDerivative"],b)?;
        let physical=root["exactGeometryCoordinates"].as_array().filter(|v|v.len()==n)
            .ok_or("E_BINDING: exact complete finite event geometry witness")?;
        b.reserve(bytes(n,2048)?.checked_add(65536).ok_or("E_LIMIT: exact vector physical lane")?)?;
        let dyadic=BigInt::from(1u8)<<1074usize;
        let mut acceleration=Vec::with_capacity(n);
        for i in 0..n{
            b.charge(896,c)?;
            let a=inverse[i]*force[i];
            if inverse[i]<=0.||!a.is_finite()||
                dyadic_scaled(a)*&dyadic!=dyadic_scaled(inverse[i])*dyadic_scaled(force[i]){
                return Err("E_SCOPE: exact signed constant diagonal Cartesian inertia and acceleration".into());
            }
            acceleration.push(a);
        }
        let anchor=(0..n).filter(|&i|gradient[i]!=0.&&acceleration[i]!=0.)
            .max_by(|&i,&j|acceleration[i].abs().total_cmp(&acceleration[j].abs()))
            .ok_or("E_SCOPE: a nonzero exact reference lane needs an active normal / force coordinate")?;
        let hit_coordinate=real(&physical[anchor])?;
        let normal=dyadic_scaled(inverse[anchor])*dyadic_scaled(gradient[anchor]);
        let a=dyadic_scaled(acceleration[anchor]);
        let v=dyadic_scaled(initial[n+anchor]);
        let dx=dyadic_scaled(hit_coordinate)-dyadic_scaled(initial[anchor]);
        let mut slope=Vec::with_capacity(n);
        let mut normal_projection=BigInt::from(0);
        for i in 0..n{
            b.charge(2048,c)?;
            let factor=acceleration[i]/acceleration[anchor];
            if !factor.is_finite(){
                return Err("E_SCOPE: finite exact reference-lane coefficient".into());
            }
            let f=dyadic_scaled(factor);
            let dual=dyadic_scaled(inverse[i])*dyadic_scaled(gradient[i]);
            if &a*&f!=dyadic_scaled(acceleration[i])*&dyadic||
                &normal*&f!=dual*&dyadic||&v*&f!=dyadic_scaled(initial[n+i])*&dyadic{
                return Err("E_SCOPE: physical acceleration, incoming free velocity and metric normal are not collinear on an exact Cartesian lane".into());
            }
            if !physical[i].is_null()&&
                (dyadic_scaled(real(&physical[i])?)-dyadic_scaled(initial[i]))*&dyadic!=&dx*&f{
                return Err("E_EVIDENCE: exact finite event geometry is not the physical reference-lane configuration".into());
            }
            slope.push(factor);
            normal_projection+=dyadic_scaled(gradient[i])*f;
        }
        if normal_projection.sign()==Sign::NoSign{return Err("E_EVIDENCE: physical reference lane has no true normal speed".into());}
        Ok(Self{anchor,slope,acceleration,hit_coordinate,gap_slope:(normal_projection,&dyadic*&dyadic)})
    }
}
// The stationary replay observer consumes the same explicit physical-domain
// and vertex provenance as the independently checked swept source. Reject
// other domains and fields instead of treating them as inert metadata.
fn stationary_open_sheet_roster(geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(fields)=geometry.as_object()else{return Ok(false);};
    if fields.len()!=6||!["schema","frame","positionUnit","vertices","triangles","surfacePhysics"].iter().all(|key|fields.contains_key(*key)){
        return Ok(false);
    }
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: original replay vertices")?;
    let faces=geometry["triangles"].as_array().ok_or("E_BINDING: original replay triangles")?;
    let domains=geometry["surfacePhysics"].as_object().ok_or("E_BINDING: original replay physical domains")?;
    if domains.len()!=faces.len(){return Ok(false);}
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(faces.len())?.checked_mul(192).ok_or("E_LIMIT: original replay sheet roster")?)?;
        let mut observed=std::collections::BTreeSet::new();
        for face in faces{
            b.charge(96,c)?;
            let component=face["source"]["component"].as_str().ok_or("E_BINDING: original replay component")?;
            if !observed.insert(component){return Ok(false);}
            let Some(domain)=domains.get(component)else{return Ok(false);};
            if domain["domain"]!="surface"||domain.as_object().is_none_or(|v|v.len()!=2)||
                real(&domain["thickness"])?!=real(&face["thickness"])?{
                return Ok(false);
            }
            let ids=face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original replay triangle incidence")?;
            let mut local=[false;3];
            for id in ids{
                let Some(vertex)=vertices.get(size(id)?)else{return Ok(false);};
                if vertex["source"]["component"]!=component{return Ok(false);}
                let index=size(&vertex["source"]["vertex"])?;
                if index>=3||local[index]{return Ok(false);}
                local[index]=true;
            }
        }
        Ok(true)
    })
}
fn planar_gap(definition:&Value,initial:&[f64],lane:&ReferenceLane,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let geom=&definition["collisionGeometry"];
    let rows=geom["triangles"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: one physical finite triangle pair")?;
    let vertices=geom["vertices"].as_array().filter(|v|v.len()==6).ok_or("E_SCOPE: separate finite physical triangle vertices")?;
    let relations=definition["constraints"].as_array().filter(|v|v.len()==1).ok_or("E_SCOPE: one physical stationary barrier")?;
    let relation=&relations[0];
    let sources=&relation["friction"]["geometryBinding"];
    if geom["schema"]!="asterion.mechanical-collision-geometry/1"||geom["frame"]!="world"||geom["positionUnit"]!="m"
        ||!stationary_open_sheet_roster(geom,b,c)?{
        return Err("E_SCOPE: complete stationary world triangle-pair geometry".into());
    }
    let mut used=[false;6];
    let mut planes:Vec<RationalGap>=Vec::with_capacity(2);
    let mut thickness=BigInt::from(0);
    let n=lane.slope.len();
    let state=json!({"coordinates":&initial[..n],"velocity":lane.slope});
    let zero=vec![0.;n];
    let mut tangential: [Option<RationalGap>;2]=[None,None];
    let polynomial=|expr:&Value,b:&mut Budget| {
        let mut visited=0;
        rational_gap(expr,&state,&zero,&[],[1,1],None,limits,1,0,&mut visited,b,c)
    };
    for side in ["first","second"]{
        let face=rows.iter().find(|row|row["source"]==sources[side]).ok_or("E_BINDING: exact physical contact triangle source")?;
        let indices=face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_SCOPE: exact finite triangle index roster")?;
        let radius=real(&face["thickness"])?;
        if radius<0.{return Err("E_SCOPE: nonnegative physical thickness".into());}
        thickness+=dyadic_scaled(radius);
        for (i,index) in indices.iter().enumerate(){
            let index=size(index)?;
            let slot=used.get_mut(index).ok_or("E_BINDING: physical triangle vertex outside exact roster")?;
            if *slot{return Err("E_SCOPE: no shared vertex or alternative triangle pair in physical replay".into());}
            *slot=true;
            let position=vertices[index]["position"].as_array().filter(|v|v.len()==3).ok_or("E_SCOPE: actual world triangle position")?;
            for (j,axis) in position[..2].iter().enumerate(){
                if let Some(expected)=&tangential[j]{
                    b.with_live_scope(|b|->Result<()>{
                        let source=polynomial(axis,b)?;
                        if &source.numerators[1]*&expected.denominator!=&expected.numerators[1]*&source.denominator{
                            return Err("E_SCOPE: physical replay requires rigid tangential geometry along its reference lane".into());
                        }
                        Ok(())
                    })?;
                }else{tangential[j]=Some(polynomial(axis,b)?);}
            }
            if i==0{planes.push(polynomial(&position[2],b)?);}
            else{
                b.with_live_scope(|b|->Result<()>{
                    let plane=polynomial(&position[2],b)?;let expected=&planes[planes.len()-1];
                    if (0..2).any(|k|&plane.numerators[k]*&expected.denominator!=&expected.numerators[k]*&plane.denominator){
                        return Err("E_SCOPE: physical replay requires horizontal rigid faces".into());
                    }
                    Ok(())
                })?;
            }
        }
    }
    let mut gap=planes.remove(0);
    gap.add(planes.remove(0),true,b,c)?;
    let dyadic=BigInt::from(1u8)<<1074usize;
    gap.add(RationalGap::sparse([(0,thickness)],dyadic.clone()),true,b,c)?;
    let relation=polynomial(&relation["expression"],b)?;
    let delta=dyadic_scaled(lane.hit_coordinate)-dyadic_scaled(initial[lane.anchor]);
    if (0..2).any(|k|&gap.numerators[k]*&relation.denominator!=&relation.numerators[k]*&gap.denominator)
        ||&gap.numerators[0]*&dyadic+&gap.numerators[1]*delta!=BigInt::from(0)
        ||&gap.numerators[1]*&lane.gap_slope.1!=&lane.gap_slope.0*&gap.denominator{
        return Err("E_EVIDENCE: oriented normal gap is not the independent finite physical separation".into());
    }
    Ok(())
}

fn pos_controls(q0:Range,v0:Range,q1:Range,v1:Range,dt:Range)->[Range;4]{
    let third=dt.div(Range::exact(3.));
    [q0,q0.add(v0.mul(third)),q1.sub(v1.mul(third)),q1]
}
fn vel_controls(q0:Range,v0:Range,q1:Range,v1:Range,dt:Range)->[Range;3]{
    [v0,q1.sub(q0).mul(Range::exact(3.)).div(dt).sub(v0).sub(v1),v1]
}

fn certify_cell(cell:&Value,actual:[Range;5],physical_start:Range,initial:&[f64],lane:&ReferenceLane,
    policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<[f64;4]>{
    b.charge(1024,c)?;
    let path=&cell["continuousVerification"]["path"];
    let n=lane.slope.len();
    let phase=|key:&str,i:usize|->Result<Range>{
        let row=path[key].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: exact complete retained Hermite phase")?;
        Ok(Range::exact(real(&row[i])?))
    };
    if cell["converged"]!=true||cell["continuousVerification"]["state"]!="proved"
        ||cell["continuousVerification"]["coverageComplete"]!=true||path["kind"]!="cubic-hermite-coordinate"
        ||cell["continuousVerification"]["geometry"]["state"]!="proved"
        ||cell["continuousVerification"]["geometry"]["coverageComplete"]!=true{
        return Err("E_EVIDENCE: actual retained replay cell lacks complete continuous finite geometry".into());
    }
    let [dq0,w0,dq1,w1,dt]=actual;
    let ex=Range::exact;
    let dx=ex(real(&path["dt"])?);
    let at=ex(real(&path["startTime"])?);
    if !dt.defined||dt.low<=0.||dx.low<=0.{return Err("E_EVIDENCE: strictly positive certified physical and replay flight duration".into());}
    let mut total_position=ex(0.);let mut total_velocity=ex(0.);let mut total_accel=ex(0.);
    for i in 0..n{
        b.charge(512,c)?;
        let direction=ex(lane.slope[i]);let base=ex(initial[i]);
        let [q0,v0,q1,v1]=[base.add(direction.mul(dq0)),direction.mul(w0),base.add(direction.mul(dq1)),direction.mul(w1)];
        let [x0,u0,x1,u1]=[phase("startCoordinates",i)?,phase("startVelocity",i)?,phase("endCoordinates",i)?,phase("endVelocity",i)?];
        let mut position:f64=0.;
        let mut velocity:f64=0.;
        // The entire common [0,1] cell is enclosed by Hermite control
        // differences. Velocity compares each curve on its own phase clock.
        for (x,q) in pos_controls(x0,u0,x1,u1,dx).into_iter().zip(pos_controls(q0,v0,q1,v1,dt)){
            position=position.max(bound(x.sub(q),policy.position,"globally aligned flight position")?);
        }
        let native=vel_controls(x0,u0,x1,u1,dx);
        for (u,v) in native.into_iter().zip([v0,v0.add(v1).mul(ex(0.5)),v1]){
            velocity=velocity.max(bound(u.sub(v),policy.velocity,"globally aligned flight velocity")?);
        }
        let mut accel:f64=0.;
        for j in 0..2{
            let d=native[j+1].sub(native[j]).mul(ex(2.)).div(dx);
            accel=accel.max(bound(d.sub(ex(lane.acceleration[i])),policy.acceleration,"globally aligned flight acceleration")?);
        }
        // Directed L1 upper bound also bounds Euclidean phase error, and
        // prevents one signed limit silently becoming n component limits.
        add_error(&mut total_position,ex(position),policy.position,"global full-vector flight position")?;
        add_error(&mut total_velocity,ex(velocity),policy.velocity,"global full-vector flight velocity")?;
        add_error(&mut total_accel,ex(accel),policy.acceleration,"global full-vector flight acceleration")?;
    }
    let start_error=bound(at.sub(physical_start),policy.clock,"first actual replay clock endpoint")?;
    let end_error=bound(at.add(dx).sub(physical_start.add(dt)),policy.clock,"last actual replay clock endpoint")?;
    Ok([total_position.high,total_velocity.high,total_accel.high,start_error.max(end_error)])
}

fn replay_cells(frame:&Value)->Result<&[Value]>{
    match optional(frame,"segmentFrames"){
        Some(value)=>value.as_array().filter(|v|!v.is_empty()).map(Vec::as_slice)
            .ok_or_else(||"E_BINDING: nonempty physical flight partition for each authored window".into()),
        None=>Ok(std::slice::from_ref(frame)),
    }
}

// Discover the one actually executed impact from the retained replay and
// rebind all windows to a single physical law. A non-impact window is not
// assumed identical merely because it uses the same dimensional extent.
fn replay_source<'a>(definitions:&'a[Value],history:&'a[Value],n:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<(&'a Value,&'a Value,usize,usize)>{
    if definitions.is_empty()||definitions.len()!=history.len(){
        return Err("E_BINDING: one retained physical replay frame for every authored interval".into());
    }
    let mut event=None;
    for (step,frame) in history.iter().enumerate(){
        let cells=replay_cells(frame)?;
        let mut pending=None;
        for (index,cell) in cells.iter().enumerate(){
            b.charge(96,c)?;
            let integration=&cell["integration"];
            let incoming=optional(integration,"initialContactImpact");
            if optional(integration,"terminalContactImpact").is_some(){
                return Err("E_SCOPE: no additional terminal physical impact is admitted in propagated replay".into());
            }
            if let Some(prior)=pending.take(){
                let prior:&Value=prior;
                if incoming!=Some(&prior["representativeImpulse"])||
                    integration["incomingBoundedInwardEvent"]!=*prior||
                    integration["sourceClock"]["start"]!=prior["executionClock"]{
                    return Err("E_BINDING: actual replay does not apply the proved representative impulse at its execution key".into());
                }
            }else if incoming.is_some()||optional(integration,"incomingBoundedInwardEvent").is_some(){
                return Err("E_SCOPE: another unpropagated physical impact is present in the replay".into());
            }
            if let Some(receipt)=optional(integration,"boundedInwardEvent"){
                if event.is_some(){return Err("E_SCOPE: only one bounded physical impact can propagate around this orbit".into());}
                if receipt["schema"]!="asterion.native-executed-bounded-inward-event/1"||
                    receipt["incomingContinuousCollisionAndConstraintProof"]!=true||
                    receipt["executionClockIsPhysicalRoot"]!=false||
                    integration["sourceClock"]["end"]!=receipt["executionClock"]{
                    return Err("E_BINDING: retained physical impact does not certify its actual incoming path".into());
                }
                event=Some((receipt,step,index));
                pending=Some(receipt);
            }
        }
        if pending.is_some(){return Err("E_BINDING: bounded impact is missing its same-window outgoing flight".into());}
    }
    let (receipt,event_step,event_cell)=event.ok_or("E_BINDING: no executed bounded physical impact to propagate")?;
    let definition=&definitions[event_step];
    let law=&definition["discoverContactImpact"];
    if law["schema"]!="asterion.native-initial-frictionless-contact-impact/1"||real(&law["restitution"])?!=1.{
        return Err("E_SCOPE: bounded cyclic physical replay needs one elastic, frictionless impact".into());
    }
    for window in definitions{
        b.charge(128,c)?;
        if real(&window["damping"])?!=0.||
            window["clock"]["units"]!="s"||window["trajectory"]["interpolation"]!="cubic-hermite"||
            [("coordinateUnits","m"),("forceUnits","N")].into_iter().any(|(key,unit)|
                window[key].as_array().is_none_or(|rows|rows.len()!=n||rows.iter().any(|value|value!=unit)))||
            ["forceExpressions","massMatrix","viscousMetric","potentialExpression","initialContactImpact","contactImpactBoundary"]
                .into_iter().any(|key|optional(window,key).is_some())||
            optional(window,"discoverContactImpact").is_some_and(|candidate|candidate!=law)||
            window["controlReceipts"].as_array().is_some_and(|rows|!rows.is_empty()){
            return Err("E_SCOPE: each physical replay window needs the same stationary constant-force and contact law".into());
        }
        for key in ["collisionGeometry","constraints","inverseMass","forces"]{
            super::super::held(&window[key],b,c)?;
            if window[key]!=definition[key]{
                return Err("E_SCOPE: actual finite geometry, force, inertia or constraints changed between replay windows".into());
            }
        }
    }
    Ok((definition,receipt,event_step,event_cell))
}

#[path="owned_mechanics_corridor_replay.rs"]mod corridor_replay;

pub(in super::super) fn verify_cycle(program:&Value,definitions:&[Value],initial:&[f64],history:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let policy=Policy::read(&program["continuous"])?.ok_or("E_SCOPE: no signed physical replay error budgets")?;
        if program["shooting"]["allowBoundedInwardEventCycle"]==true&&definitions.iter().any(|window|
            window["discoverContactImpact"]["schema"]=="asterion.native-initial-frictionless-impact-manifold/1"){
            return corridor_replay::verify(program,definitions,initial,history,&policy,b,c);
        }
        let n=initial.len()/2;
        if program["shooting"]["allowBoundedInwardEventCycle"]!=true||n==0||initial.len()%2!=0{
            return Err("E_SCOPE: bounded cyclic physical replay needs signed Cartesian propagation authority".into());
        }
        let (definition,event,event_step,event_cell)=replay_source(definitions,history,n,b,c)?;
        let lane=ReferenceLane::read(definition,event,initial,b,c)?;
        let accel=lane.acceleration[lane.anchor];
        let aa=dyadic_scaled(accel);
        let q_hit=lane.hit_coordinate;
        let [q0,v0]=[initial[lane.anchor],initial[n+lane.anchor]];
        let start=cycle::rational(&definitions[0]["clock"]["start"])?;
        let end=cycle::rational(&definitions[definitions.len()-1]["clock"]["end"])?;
        let duration=subtract(&fraction(end),&fraction(start));
        let nominal=cycle::rational(&event["executionClock"])?;
        let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
        planar_gap(definition,initial,&lane,limits,b,c)?;
        let g=ratio(&lane.gap_slope)?;
        let inward=g.mul(Range::exact(accel));
        if !inward.defined||inward.high>=0.{return Err("E_EVIDENCE: physical periodic flight must curve toward its wall".into());}
        // Exact full phase closure for this elastic constant-force orbit
        // implies t_hit = T/2 - v0/a from the final velocity equation.
        let mut hit=(&duration.0*&aa-BigInt::from(2u8)*dyadic_scaled(v0)*&duration.1,
            BigInt::from(2u8)*&duration.1*&aa);
        if hit.1.sign()==Sign::Minus{hit=(-hit.0,-hit.1);}
        let zero=(BigInt::from(0),BigInt::from(1));
        if !order(&zero,&hit).is_lt()||!order(&hit,&duration).is_lt(){
            return Err("E_EVIDENCE: exact physical closing event is outside the actual replay period".into());
        }
        let read_fraction=|row:&Value|->Result<Fraction>{
            let parse=|key:&str|->Result<BigInt>{
                let raw=row[key].as_str().filter(|t|!t.is_empty()&&t.len()<=256).ok_or("E_BINDING: admitted rational physical root endpoint")?;
                Ok(raw.parse::<BigInt>()?)
            };
            let pair=(parse("numerator")?,parse("denominator")?);
            if pair.1.sign()!=Sign::Plus{return Err("E_BINDING: positive physical root endpoint denominator".into());}
            Ok(pair)
        };
        let root=&event["physicalRoot"];
        let origin=fraction(start);
        let low=subtract(&read_fraction(&root["lower"])?,&origin);
        let high=subtract(&read_fraction(&root["upper"])?,&origin);
        if order(&hit,&low).is_lt()||order(&hit,&high).is_gt(){
            return Err("E_EVIDENCE: exact closing orbit is not the isolated actual physical event".into());
        }
        let d2=&hit.1*&hit.1;
        if BigInt::from(2u8)*dyadic_scaled(q0)*&d2+BigInt::from(2u8)*dyadic_scaled(v0)*&hit.0*&hit.1+&aa*&hit.0*&hit.0
            !=BigInt::from(2u8)*dyadic_scaled(q_hit)*&d2{
            return Err("E_EVIDENCE: exact closing clock misses the reconstructed physical wall".into());
        }
        let dt=ratio(&duration)?;
        let t=ratio(&hit)?;
        let exact=Range::exact;
        let incoming=exact(v0).add(exact(accel).mul(t));
        let outgoing=incoming.neg();
        let departure=outgoing.mul(g);
        let wall_delta=exact(q_hit).sub(exact(q0));
        let endpoint=wall_delta.neg().mul(g);
        if !departure.defined||departure.low<=0.||!endpoint.defined||endpoint.low<=0.||!dt.defined{
            return Err("E_EVIDENCE: no independent strictly separated physical orbit except for one inward event".into());
        }
        // With exact velocity return and equal energy in the same time-
        // independent linear potential, nonzero force implies exact
        // position return. Each strictly concave oriented wall gap is >=
        // its chord, so no additional pre- or post-impact crossing exists.
        let clock_error=bound(ratio(&subtract(&hit,&subtract(&fraction(nominal),&origin)))?,
            policy.clock,"continuous event-aligned replay clock")?;
        let source_origin=ratio(&origin)?;
        let endpoint_state=|time:&Fraction,post:bool|->Result<[Range;2]>{
            if order(time,&hit).is_eq(){return Ok([wall_delta,if post{outgoing}else{incoming}]);}
            if order(time,&zero).is_eq()||order(time,&duration).is_eq(){return Ok([exact(0.),exact(v0)]);}
            let (q,v,elapsed)=if post{(wall_delta,outgoing,ratio(&subtract(time,&hit))?)}
                else{(exact(0.),exact(v0),ratio(time)?)};
            Ok([q.add(v.mul(elapsed)).add(exact(0.5).mul(exact(accel)).mul(elapsed.square())),
                v.add(exact(accel).mul(elapsed))])
        };
        let mut latest=start;
        let mut physical_cursor=zero.clone();
        let mut maxima=[0f64,0.,0.,clock_error];
        let mut verified_cells=0usize;
        for (step,(window,frame)) in definitions.iter().zip(history).enumerate(){
            let begin=cycle::rational(&window["clock"]["start"])?;
            let finish=cycle::rational(&window["clock"]["end"])?;
            if begin!=latest||!begin.compare(&finish)?.is_lt(){
                return Err("E_BINDING: authored physical replay windows must exactly partition their period".into());
            }
            for (index,cell) in replay_cells(frame)?.iter().enumerate(){
                let source=&cell["integration"]["sourceClock"];
                let source_start=cycle::rational(&source["start"])?;
                let source_end=cycle::rational(&source["end"])?;
                if source["units"]!="s"||source_start!=latest||!source_start.compare(&source_end)?.is_lt()
                    ||source_end.compare(&finish)?.is_gt(){
                    return Err("E_BINDING: actual replay cells must exactly partition their authored window".into());
                }
                let proof=&cell["continuousVerification"];
                super::super::held(&proof["geometry"]["geometry"],b,c)?;
                if proof["geometry"]["geometry"]!=window["collisionGeometry"]||proof["path"]["sourceClock"]!=*source
                    ||cell["forceVerification"]["state"]!="converged"{
                    return Err("E_BINDING: a retained flight loses its actual signed clock, finite surface geometry or force proof".into());
                }
                let boundary=(step,index)==(event_step,event_cell);
                let post=(step,index)>(event_step,event_cell);
                let physical_end=if boundary{hit.clone()}else{subtract(&fraction(source_end),&origin)};
                if !order(&physical_cursor,&physical_end).is_lt()
                    || (!post&&order(&physical_end,&hit).is_gt())
                    || (post&&order(&physical_cursor,&hit).is_lt()){
                    return Err("E_EVIDENCE: exact physical contact cannot be aligned to the corresponding closed replay window".into());
                }
                let [left,left_velocity]=endpoint_state(&physical_cursor,post)?;
                let [right,right_velocity]=endpoint_state(&physical_end,post)?;
                let numerical=certify_cell(cell,[left,left_velocity,right,right_velocity,
                    ratio(&subtract(&physical_end,&physical_cursor))?],source_origin.add(ratio(&physical_cursor)?),
                    initial,&lane,&policy,b,c)?;
                for i in 0..4{maxima[i]=maxima[i].max(numerical[i]);}
                latest=source_end;
                physical_cursor=physical_end;
                verified_cells=verified_cells.checked_add(1).ok_or("E_LIMIT: actual verified physical flight cells")?;
            }
            if latest!=finish{return Err("E_BINDING: an actual retained replay window is missing its final phase".into());}
        }
        if latest!=end||!order(&physical_cursor,&duration).is_eq(){
            return Err("E_BINDING: physical replay is missing its exact period end".into());
        }
        Ok(json!({"schema":"asterion.native-physical-hybrid-replay-proof/1","state":"proved",
            "physicalPhaseReturnsExactly":true,"physicalAdditionalContactExcluded":true,
            "nonAccumulatingPhysicalSeam":true,"verifiedCells":verified_cells,"verifiedAuthoredWindows":definitions.len(),
            "coordinateExtent":n,"exactReferenceLane":lane.slope,"referenceLaneAnchor":lane.anchor,
            "fullStateErrorNorm":"directed-L1-bound-also-bounds-Euclidean-error",
            "boundedEventWindow":event_step,"boundedEventCell":event_cell,"exactEventTimeAfterOrigin":wire(&hit),
            "maximumEventAlignedClockErrorSeconds":maxima[3],
            "maximumWholeReplayPositionErrorMetres":maxima[0],
            "maximumWholeReplayVelocityErrorMetresPerSecond":maxima[1],
            "maximumWholeReplayAccelerationErrorMetresPerSecondSquared":maxima[2],
            "outgoingNormalSpeedLowerMetresPerSecond":departure.low,
            "seamFiniteClearanceLowerMetres":endpoint.low,
            "scope":"single elastic constant-force Cartesian orbit on exact metric-normal lane; all unchanged-law windows and their event-aligned Hermite flights"}))
    })
}

#[cfg(test)]
mod deferred{
    use super::*;
    fn coupled_fixture()->(Value,Value){finite_fixture(false)}
    fn finite_fixture(deforming:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let k=|v:f64|json!({"op":"constant","value":v});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let xy=[[0.,0.],[2.,0.],[0.,2.]];
        // Both actual horizontal triangles translate in x. The upper one
        // also falls in z. At t=sqrt(1/2), x=0 and z=1 exactly; an unrelated
        // third coordinate remains moving and is independently bounded.
        let x=|base:f64|if deforming{e("mul",vec![k(base),e("add",vec![k(1.),q(0)])])}
            else{e("add",vec![k(base),q(0)])};
        let altitude=if deforming{e("sub",vec![q(1),k(1.)])}else{q(1)};
        let first=xy.map(|p|[x(p[0]),k(p[1]),altitude.clone()]);
        let second=xy.map(|p|[x(p[0]),k(p[1]),k(0.)]);
        let offset=k(if deforming{0.}else{-1.});
        let weights=[0.25,0.25,0.5];
        let anchor=|face:&[[Value;3];3],j:usize|e("add",(0..3).map(|i|
            e("mul",vec![k(weights[i]),face[i][j].clone()])).collect());
        let edge=|i:usize,j:usize|e("sub",vec![second[i][j].clone(),second[0][j].clone()]);
        let cross=(0..3).map(|j|{
            let (a,z)=((j+1)%3,(j+2)%3);
            e("sub",vec![e("mul",vec![edge(1,a),edge(2,z)]),e("mul",vec![edge(1,z),edge(2,a)])])
        }).collect::<Vec<_>>();
        let norm=e("sqrt",vec![e("add",cross.iter().map(|value|e("mul",vec![value.clone(),value.clone()])).collect())]);
        let normal=cross.iter().map(|value|e("div",vec![value.clone(),norm.clone()])).collect::<Vec<_>>();
        let displacement=(0..3).map(|j|e("sub",vec![anchor(&first,j),anchor(&second,j)])).collect::<Vec<_>>();
        let gap=e("add",vec![e("add",(0..3).map(|i|e("mul",vec![normal[i].clone(),displacement[i].clone()])).collect()),offset.clone()]);
        let tangent=[[k(1.),k(0.),k(0.)],[k(0.),k(1.),k(0.)]];
        let tangent_equations=tangent.iter().map(|direction|e("add",(0..3).map(|i|
            e("mul",vec![direction[i].clone(),displacement[i].clone()])).collect())).collect::<Vec<_>>();
        let a=json!({"component":"upper","triangle":0});let z=json!({"component":"lower","triangle":0});
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":first.iter().chain(&second).enumerate().map(|(i,p)|json!({"id":format!("vertex-{i}"),"position":p,
                "source":{"component":if i<3{"upper"}else{"lower"},"vertex":i%3}})).collect::<Vec<_>>(),
            "surfacePhysics":{"upper":{"domain":"surface","thickness":if deforming{0.}else{0.25}},
                "lower":{"domain":"surface","thickness":if deforming{0.}else{0.75}}},
            "triangles":[{"id":"upper-triangle","source":a,"vertices":[0,1,2],"thickness":if deforming{0.}else{0.25}},
                         {"id":"lower-triangle","source":z,"vertices":[3,4,5],"thickness":if deforming{0.}else{0.75}}]});
        let input=json!({"constraints":[{"id":"boundary","kind":"nonnegative","unit":"m","compliance":0.,
            "expression":gap,"residualScale":1.,"friction":{"coefficient":0.,"normalOffset":offset,
                "normalVector":normal,"relativeDisplacement":displacement,"basisVectors":tangent,"expressions":tangent_equations,
                "basis":"orthonormal-material-displacement","unit":"m","frame":"world-contact-tangents",
                "compliance":0.,"residualScale":1.,"multiplierScale":1.,
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":a,"second":z,
                    "anchors":{"first":{"component":"upper","triangle":0,"barycentric":weights},
                        "second":{"component":"lower","triangle":0,"barycentric":weights}}}}}],
            "collisionGeometry":geometry,"time":0.,"dt":1.,"damping":0.,"forces":[-4.,-4.,-2.],
            "state":{"coordinates":[0.5,1.5,-1.],"velocity":[0.,0.,0.25]},
            "trajectory":{"interpolation":"cubic-hermite"},"coordinateUnits":["m","m","m"],"forceUnits":["N","N","N"],
            "inverseMass":{"diagonal":[0.5,0.5,0.5]},
            "clock":{"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1},"units":"s"},
            "discoverContactImpact":{"schema":"asterion.native-initial-frictionless-contact-impact/1","constraint":"boundary",
                "restitution":0.5,"maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumIterations":8,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":16,"multiplierTolerance":1e-9},
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,"scaledTolerance":1e-8,
                "allowConstantForceBallisticDiscovery":true,"allowPolynomialContactDiscovery":true,
                "maximumContactIsolationDepth":40,"maximumContactIsolationCells":256,
                "maximumImpactWorkResidualJoules":1e-8,
                "boundedInwardEventExecution":{"schema":"asterion.native-bounded-inward-event-execution/1",
                    "maximumClockErrorSeconds":1e-10,"maximumPositionErrorMetres":1e-10,
                    "maximumVelocityErrorMetresPerSecond":1e-9,"maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8}},
            "collision":{"allowBoundSurfaceContact":true,"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,
                "maximumVertices":16,"maximumTriangles":8,"leafTriangles":2,"maximumPairs":32,"maximumCoverageCells":64}});
        (input,program)
    }

    #[test]
    fn exact_polynomial_reduction_keeps_only_representable_physical_configuration()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let gap=[1,0,-2,0,0,0,0].map(BigInt::from);
        assert_eq!(exact_contact_coordinate(1.5,0.,-2.,0.,&gap,&mut b,&cancel)?,1.);
        assert_eq!(exact_contact_coordinate(0.5,0.,-2.,0.,&gap,&mut b,&cancel)?,0.);
        assert!(exact_contact_coordinate(0.5,0.125,-2.,0.,&gap,&mut b,&cancel).is_err());
        let non_dyadic_clock=[1,-3,0,0,0,0,0].map(BigInt::from);
        assert_eq!(exact_contact_coordinate(1.,-3.,0.,0.,&non_dyadic_clock,&mut b,&cancel)?,0.);
        assert!(exact_contact_coordinate(0.,1.,0.,0.,&non_dyadic_clock,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn actual_coupled_contact_geometry_and_free_coordinate_survive_the_irrational_jump()->Result<()>{
        let (mut input,program)=coupled_fixture();let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        let output=super::super::super::execute(&program,&input,&mut b,&cancel)?;
        let frames=output["segmentFrames"].as_array().ok_or("actual bounded flight cells")?;
        assert_eq!(frames.len(),2);
        let incoming=&frames[0]["integration"]["boundedInwardEvent"];
        assert_eq!(incoming["physicalRoot"]["exactGeometryCoordinates"],json!([0.,1.,null]));
        assert_eq!(incoming["representativeImpulse"],frames[1]["integration"]["initialContactImpact"]);
        assert_eq!(incoming["executionClockIsPhysicalRoot"],false);
        assert!(incoming["physicalRootMomentumResidualUpperNewtonSeconds"].as_f64().unwrap()<1e-8);
        for (actual,expected) in frames[1]["state"]["velocity"].as_array().unwrap().iter().zip([-2.,3.*0.5f64.sqrt()-2.,-0.75]){
            assert!((actual.as_f64().unwrap()-expected).abs()<1e-9);
        }
        let tolerance=&incoming["actualWholeFlightAccelerationErrorUpperMetresPerSecondSquared"];
        assert!(tolerance.as_f64().unwrap()<1e-8);
        input["state"]["velocity"][0]=json!(0.125);
        let translated=super::super::super::execute(&program,&input,&mut b,&cancel)?;
        let translated_cells=translated["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual translated hybrid flight")?;
        let event=&translated_cells[0]["integration"]["boundedInwardEvent"];
        assert_eq!(event["sameFiniteContactGeometryAtPhysicalRoot"],false);
        assert_eq!(event["sameFiniteRelativeContactGeometryAtPhysicalRoot"],true);
        assert_eq!(event["physicalRoot"]["exactGeometryCoordinates"],json!([null,1.,null]));
        let gauge=&event["physicalRoot"]["positionOnlyCommonWorldTranslationColumns"][0];
        assert_eq!(gauge["coordinate"],0);
        assert_eq!(gauge["worldTranslationPerCoordinate"][0],json!({"numerator":"1","denominator":"1"}));
        assert_eq!(event["representativeImpulse"],translated_cells[1]["integration"]["initialContactImpact"]);
        Ok(())
    }
    #[test]
    fn actual_algebraic_impact_transfers_momentum_through_dense_mobile_inertia_and_reopens() -> Result<()>{
        let (mut input,mut program)=coupled_fixture();
        // Both components actually travel; q2 is their common world
        // translation, q1 is their relative vertical separation. A normal
        // impulse on q1 necessarily redistributes q2 velocity via h12.
        let z=json!({"op":"coordinate","index":2});
        let vertices=input["collisionGeometry"]["vertices"].as_array_mut()
            .ok_or("actual original retained render vertices")?;
        for vertex in vertices{
            let original=std::mem::take(&mut vertex["position"][2]);
            vertex["position"][2]=json!({"op":"add","args":[original,z]});
        }
        // Recreate the original face law from actual vertices to avoid
        // introducing translation into normal offsets or basis vectors.
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let k=|v:f64|json!({"op":"constant","value":v});
        let vertex=|i:usize,j:usize|input["collisionGeometry"]["vertices"][i]["position"][j].clone();
        let weights=[0.25,0.25,0.5];
        let anchor=|base:usize,j:usize|e("add",(0..3).map(|i|
            e("mul",vec![k(weights[i]),vertex(base+i,j)])).collect());
        let delta=(0..3).map(|j|e("sub",vec![anchor(0,j),anchor(3,j)])).collect::<Vec<_>>();
        let edge=|i:usize,j:usize|e("sub",vec![vertex(3+i,j),vertex(3,j)]);
        let cross=(0..3).map(|j|{let (a,z)=((j+1)%3,(j+2)%3);
            e("sub",vec![e("mul",vec![edge(1,a),edge(2,z)]),e("mul",vec![edge(1,z),edge(2,a)])])
        }).collect::<Vec<_>>();
        let norm=e("sqrt",vec![e("add",cross.iter().map(|t|e("mul",vec![t.clone(),t.clone()])).collect())]);
        let normal=cross.into_iter().map(|t|e("div",vec![t,norm.clone()])).collect::<Vec<_>>();
        let projected=|direction:&[Value]|e("add",(0..3).map(|i|
            e("mul",vec![direction[i].clone(),delta[i].clone()])).collect());
        let expression=e("add",vec![projected(&normal),k(-1.)]);
        let tangent=[projected(&[k(1.),k(0.),k(0.)]),projected(&[k(0.),k(1.),k(0.)])];
        input["constraints"][0]["expression"]=expression;
        input["constraints"][0]["friction"]["normalVector"]=json!(normal);
        input["constraints"][0]["friction"]["relativeDisplacement"]=json!(delta);
        input["constraints"][0]["friction"]["expressions"]=json!(tangent);
        input["forces"]=json!([-4.,-4.,0.]);
        input["inverseMass"]=json!({"matrix":[[0.5,0.,0.],[0.,0.5,0.125],[0.,0.125,0.5]]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        let frames=direct["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual incoming and outgoing free trajectories")?;
        let event=&frames[0]["integration"]["boundedInwardEvent"];
        assert_eq!(event["independentlyObservedFixedInertia"],"directed-LDLt-over-exact-original-dense-inverse");
        assert_eq!(event["physicalRoot"]["exactGeometryCoordinates"],json!([0.,1.,null]));
        assert_eq!(event["representativeImpulse"],frames[1]["integration"]["initialContactImpact"]);
        let speed=real(&frames[1]["state"]["velocity"][2])?;
        assert!((speed-(-0.25+3.*2.0_f64.sqrt()/8.)).abs()<1e-8);
        let residual=real(&event["physicalRootMomentumResidualUpperNewtonSeconds"])?;
        assert!(residual<1e-8);
        program["operation"]=json!("constrained-step-stage");
        let first=super::super::super::execute(&program,&input,&mut b,&c)?;
        let mut changed=input.clone();
        changed["frontier"]=first["frontier"].clone();
        changed["inverseMass"]["matrix"][2][1]=json!(0.0625);
        assert!(super::super::super::execute(&program,&changed,&mut b,&c).is_err());
        input["frontier"]=first["frontier"].clone();
        let finished=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(finished["solution"],direct);
        Ok(())
    }

    #[test]
    fn original_deforming_face_algebraic_height_is_applied_and_reopened()->Result<()>{
        let (input,mut program)=finite_fixture(true);
        program["continuous"]["allowVariableContactNormalization"]=json!(true);
        program["frictionSolve"]["basisTolerance"]=json!(0.01);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let output=super::super::super::execute(&program,&input,&mut b,&c)?;
        let cells=output["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual original changing-area impact cells")?;
        let root=&cells[0]["integration"]["boundedInwardEvent"]["physicalRoot"];
        assert_eq!(root["originalMovingNormalizerAdmitted"],true);
        assert_eq!(root["exactGeometryCoordinates"],json!([0.,1.,null]));
        assert_eq!(root["exactNormalDerivative"],json!([0.,1.,0.]));
        assert_ne!(root["relativeGapPolynomial"][4],"0");
        assert_eq!(cells[0]["integration"]["boundedInwardEvent"]["representativeImpulse"],
            cells[1]["integration"]["initialContactImpact"]);
        assert!(cells.iter().all(|cell|cell["continuousVerification"]["state"]=="proved"));
        program["continuous"]["allowVariableContactNormalization"]=json!(false);
        assert!(super::super::super::execute(&program,&input,&mut b,&c).is_err());
        program["continuous"]["allowVariableContactNormalization"]=json!(true);
        let mut unsnappable=input;
        unsnappable["state"]["velocity"][0]=json!(0.125);
        assert!(super::super::super::execute(&program,&unsnappable,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn original_local_normal_derivative_includes_real_moving_normalizer()->Result<()>{
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let q=json!({"op":"coordinate","index":0});
        // 2/sqrt(4+q) - 1, evaluated at q=0: gap 0, slope -1/8.
        let eq=e("sub",vec![e("div",vec![json!(2),e("sqrt",vec![e("add",vec![json!(4),q])])]),json!(1)]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let proved=exact_root_chart::jet(&eq,&[0.],Some(0),[32,128],&mut b,&c)?;
        assert_eq!(proved.numerators[0],BigInt::from(0));
        assert_eq!(proved.numerators[1],BigInt::from(-1));
        assert_eq!(proved.denominator,BigInt::from(8));
        Ok(())
    }

    fn repeating_fixture()->(Value,Value){
        fn scalarize(v:&mut Value){
            if v["op"]=="coordinate"{
                *v=if v["index"]==0{json!({"op":"constant","value":0.})}else{json!({"op":"coordinate","index":0})};
                return;
            }
            match v{
                Value::Array(values)=>for row in values{scalarize(row);},
                Value::Object(values)=>for row in values.values_mut(){scalarize(row);},
                _=>(),
            }
        }
        let (mut input,mut program)=coupled_fixture();
        scalarize(&mut input["collisionGeometry"]);
        scalarize(&mut input["constraints"]);
        input["inverseMass"]["diagonal"]=json!([1.]);
        input["forces"]=json!([-9.]);
        input["coordinateUnits"]=json!(["m"]);
        input["forceUnits"]=json!(["N"]);
        input["state"]=json!({"coordinates":[5.],"velocity":[-3.]});
        input["discoverContactImpact"]["restitution"]=json!(1.);
        input["time"]=json!(0.25);
        input["dt"]=json!(2.);
        input["clock"]=json!({"start":{"numerator":1000000000000000001i64,"denominator":4000000000000000001u64},
            "end":{"numerator":9000000000000000003i64,"denominator":4000000000000000001u64},"units":"s"});
        program["shooting"]=json!({"allowBoundedInwardEventCycle":true});
        (input,program)
    }

    #[test]
    fn staged_actual_bounded_impact_reopens_original_prefix_and_publishes_same_complete_flight()->Result<()>{
        let (mut input,mut program)=repeating_fixture();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        program["operation"]=json!("constrained-step-stage");
        let first=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(first["state"],"yielded");
        assert_eq!(first["frontier"]["schema"],"asterion.native-affine-impact-frontier/1");
        assert_eq!(first["frontier"]["nextSegment"],1);
        assert!(first["solution"].is_null());
        input["frontier"]=first["frontier"].clone();
        let mut damaged=input.clone();
        damaged["frontier"]["frames"][0]["state"]["coordinates"]=json!([1.125]);
        assert!(super::super::super::execute(&program,&damaged,&mut b,&c).is_err());
        let mut damaged=input.clone();
        damaged["frontier"]["frames"][0]["continuousVerification"]["path"]["endVelocity"]=json!([-3.]);
        assert!(super::super::super::execute(&program,&damaged,&mut b,&c).is_err());
        let mut damaged=input.clone();
        damaged["frontier"]["frames"][0]["integration"]["boundedInwardEvent"]["physicalRoot"]["earlierInwardRootsExcluded"]=json!(false);
        assert!(super::super::super::execute(&program,&damaged,&mut b,&c).is_err());
        let mut changed=input.clone();changed["forces"]=json!([-8.]);
        assert!(super::super::super::execute(&program,&changed,&mut b,&c).is_err());
        let completed=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(completed["state"],"completed");
        assert_eq!(completed["solution"],direct);
        assert!(completed["frontier"].is_null());
        Ok(())
    }

    #[test]
    fn exact_physical_repeat_is_bound_to_retained_whole_flights_not_a_small_native_endpoint() -> Result<()>{
        let (input,mut program)=repeating_fixture();
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::execute(&program,&input,&mut b,&c)?;
        let proof=verify_cycle(&program,std::slice::from_ref(&input),&[5.,-3.],std::slice::from_ref(&frame),&mut b,&c)?;
        assert_eq!(proof["physicalPhaseReturnsExactly"],true);
        assert_eq!(proof["verifiedCells"],2);
        let event=&proof["exactEventTimeAfterOrigin"];
        assert_eq!(event["numerator"].as_str().unwrap().parse::<BigInt>()?*3u8,
            event["denominator"].as_str().unwrap().parse::<BigInt>()?*2u8);
        let mut damaged=frame.clone();
        damaged["segmentFrames"][1]["continuousVerification"]["path"]["endVelocity"]=json!([-3.00001]);
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[5.,-3.],&[damaged],&mut b,&c).is_err());
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[5.00001,-3.],std::slice::from_ref(&frame),&mut b,&c).is_err());
        program["shooting"]["allowBoundedInwardEventCycle"]=json!(false);
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[5.,-3.],std::slice::from_ref(&frame),&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn physical_cycle_replays_actual_ballistic_windows_before_and_after_the_middle_impact()->Result<()>{
        let (input,program)=repeating_fixture();
        let early_end=json!({"numerator":6000000000000000003i64,"denominator":8000000000000000002u64});
        let middle_end=json!({"numerator":5000000000000000002i64,"denominator":4000000000000000001u64});
        let mut definitions=[input.clone(),input.clone(),input];
        definitions[0]["clock"]["end"]=early_end.clone();
        definitions[1]["clock"]["start"]=early_end;
        definitions[1]["clock"]["end"]=middle_end.clone();
        definitions[2]["clock"]["start"]=middle_end;
        definitions[0].as_object_mut().unwrap().remove("discoverContactImpact");
        definitions[2].as_object_mut().unwrap().remove("discoverContactImpact");
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        for (window,(start,dt)) in definitions.iter_mut().zip([(0.25,0.5),(0.75,0.5),(1.25,1.)]){
            window["time"]=json!(start);
            window["dt"]=json!(dt);
        }
        // Carrying the policy in an ordinary step is not hybrid authority.
        let ordinary=super::super::super::execute(&program,&definitions[0],&mut b,&c)?;
        assert_eq!(ordinary["state"]["coordinates"],json!([1.25]));
        let mut periodic=program.clone();
        periodic["operation"]=json!("periodic-cycle");
        periodic["shooting"]=json!({"maximumIterations":4,"maximumLineSearch":4,"residualTolerance":1e-8,
            "differenceStep":1e-5,"pivotTolerance":1e-9,"allowExactHybridCycle":true,"allowBoundedInwardEventCycle":true});
        let input=json!({"time":0.25,"initial":{"coordinates":[5.],"velocity":[-3.]},
            "stateScale":[1.,1.],"fixed":[],"steps":definitions});
        let replay=super::super::super::execute(&periodic,&input,&mut b,&c)?;
        assert_eq!(replay["method"],"bounded-inward-event-hybrid-cycle-replay");
        let frames=replay["frames"].as_array().ok_or("actual periodic replay frames")?;
        assert_eq!(frames[0]["state"]["coordinates"],json!([2.375]));
        let proof=verify_cycle(&program,&definitions,&[5.,-3.],frames,&mut b,&c)?;
        assert_eq!(replay["continuousVerification"]["hybridSeam"]["physicalReplay"],proof);
        assert_eq!(proof["verifiedAuthoredWindows"],3);
        assert_eq!(proof["verifiedCells"],4);
        assert_eq!(proof["boundedEventWindow"],1);
        assert_eq!(proof["nonAccumulatingPhysicalSeam"],true);
        let mut altered=definitions.clone();
        altered[2]["forces"][0]=json!(-8.);
        assert!(verify_cycle(&program,&altered,&[5.,-3.],&frames,&mut b,&c).is_err());
        let mut altered=frames.clone();
        altered[2]["continuousVerification"]["path"]["endVelocity"]=json!([-2.999]);
        assert!(verify_cycle(&program,&definitions,&[5.,-3.],&altered,&mut b,&c).is_err());
        let mut altered=frames.clone();
        altered.swap(0,2);
        assert!(verify_cycle(&program,&definitions,&[5.,-3.],&altered,&mut b,&c).is_err());
        assert!(verify_cycle(&program,&definitions,&[5.,-3.],&frames[..2],&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn exact_metric_normal_lane_replays_all_actuated_coordinates_and_shared_rigid_motion()->Result<()>{
        fn vector_geometry(value:&mut Value){
            if value["op"]=="coordinate"{
                let target=if value["index"]==0{1}else{2};
                *value=json!({"op":"add","args":[value.clone(),{"op":"coordinate","index":target}]});
                return;
            }
            match value{
                Value::Array(values)=>for row in values{vector_geometry(row);},
                Value::Object(values)=>for row in values.values_mut(){vector_geometry(row);},
                _=>(),
            }
        }
        let (_,mut program)=repeating_fixture();
        let (source,_)=repeating_fixture();
        let (mut input,_)=coupled_fixture();
        vector_geometry(&mut input["collisionGeometry"]);
        vector_geometry(&mut input["constraints"]);
        input["clock"]=source["clock"].clone();
        input["time"]=source["time"].clone();
        input["dt"]=source["dt"].clone();
        input["discoverContactImpact"]["restitution"]=json!(1.);
        input["inverseMass"]["diagonal"]=json!([1.,1.,2.]);
        input["forces"]=json!([0.,-9.,-9.]);
        input["state"]=json!({"coordinates":[0.,5.,8.],"velocity":[0.,-3.,-6.]});
        program["shooting"]["allowBoundedInwardEventCycle"]=json!(true);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::execute(&program,&input,&mut b,&c)?;
        let phase=[0.,5.,8.,0.,-3.,-6.];
        let proof=verify_cycle(&program,std::slice::from_ref(&input),&phase,std::slice::from_ref(&frame),&mut b,&c)?;
        assert_eq!(proof["coordinateExtent"],3);
        assert_eq!(proof["physicalPhaseReturnsExactly"],true);
        assert_eq!(proof["exactReferenceLane"],json!([0.,0.5,1.]));
        assert_eq!(proof["referenceLaneAnchor"],2);
        let mut drift=phase;
        drift[3]=0.001;
        let error=verify_cycle(&program,std::slice::from_ref(&input),&drift,std::slice::from_ref(&frame),&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("not collinear"));
        let mut altered=frame.clone();
        altered["segmentFrames"][1]["continuousVerification"]["path"]["endVelocity"][1]=json!(-2.999);
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&phase,&[altered],&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn exact_common_root_requires_location_not_just_gcd_or_bracket_overlap()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let x=|n:i32,d:i32|(BigInt::from(n),BigInt::from(d));
        let p=[1,0,-2,0,0,0,0].map(BigInt::from);
        // (1-2t²)(t+2) has the same positive algebraic root.
        let q=[2,1,-4,-2,0,0,0].map(BigInt::from);
        let a=(x(7,10),x(3,4));
        let z=(x(69,100),x(71,100));
        assert!(same_physical_root(&p,&q,&a,&z,&x(0,1),&mut b,&cancel)?);
        // These brackets overlap but contain no common zero of the gcd.
        let z=(x(71,100),x(4,5));
        assert!(!same_physical_root(&p,&q,&z,&a,&x(0,1),&mut b,&cancel)?);
        // This distinct inward zero is in the very same bracket.
        let z=(x(69,100),x(73,100));
        let other=[51,0,-100,0,0,0,0].map(BigInt::from);
        assert!(!same_physical_root(&p,&other,&a,&z,&x(0,1),&mut b,&cancel)?);
        Ok(())
    }

    #[test]
    fn competing_bounded_scalar_roster_selects_exact_earliest_relation_and_refuses_ties()->Result<()>{
        let req=[json!({"constraint":"upper"}),json!({"constraint":"lower"})];
        let q=json!({"op":"coordinate","index":0});
        let upper=json!({"op":"sub","args":[5.,q]});
        let lower=q.clone();
        let overlapping=json!({"op":"mul","args":[2.,q]});
        let interval=json!({"clock":{"start":{"numerator":1,"denominator":7},"end":{"numerator":13,"denominator":7}},
            "forces":[0],"inverseMass":{"diagonal":[1.]},"damping":0.});
        let state=json!({"coordinates":[2.],"velocity":[-3.]});
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<27);
        let (index,proof)=competing_boundary(&[(&req[0],&upper),(&req[1],&lower)],&interval,&state,&[0.],&[],[16,128],(128,40,4),false,&mut b,&c)?;
        assert_eq!(index,1);
        assert_eq!(proof["excludedConstraint"],"upper");
        assert_eq!(proof["otherRelationExcludedAtAndBeforeSelectedRoot"],true);
        assert!(competing_boundary(&[(&req[0],&overlapping),(&req[1],&lower)],&interval,&state,&[0.],&[],[16,128],(128,40,4),false,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn independent_competing_quadratic_order_isolates_the_only_irrational_inward_stop()->Result<()>{
        let req=[json!({"constraint":"upper"}),json!({"constraint":"lower"})];
        let q=json!({"op":"coordinate","index":0});
        let upper=json!({"op":"sub","args":[2.,q]});
        let lower=q.clone();
        let interval=json!({"clock":{"start":{"numerator":1,"denominator":7},"end":{"numerator":13,"denominator":7}},
            "forces":[4.],"inverseMass":{"diagonal":[0.5]},"damping":0.});
        let state=json!({"coordinates":[1.],"velocity":[-1.]});
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<27);
        let (index,proof)=competing_boundary(&[(&req[0],&upper),(&req[1],&lower)],&interval,&state,&[2.],&[],[16,128],(256,40,4),false,&mut b,&c)?;
        assert_eq!(index,0);
        assert_ne!(proof["physicalRootLowerAbsolute"],proof["physicalRootUpperAbsolute"]);
        assert_eq!(proof["otherRelationExcludedAtAndBeforeSelectedRoot"],true);
        Ok(())
    }

    #[test]
    fn complete_competing_multicoordinate_roster_excludes_later_and_absent_roots_and_refuses_overlap()->Result<()>{
        let req=[json!({"constraint":"x-stop"}),json!({"constraint":"y-stop"}),json!({"constraint":"z-stop"})];
        let x=json!({"op":"coordinate","index":0});
        let y=json!({"op":"coordinate","index":1});
        let z=json!({"op":"coordinate","index":2});
        let interval=json!({"clock":{"start":{"numerator":0,"denominator":1},"end":{"numerator":2,"denominator":1}},
            "forces":[-2.,0.,0.],"inverseMass":{"diagonal":[1.,1.,1.]},"damping":0.});
        let state=json!({"coordinates":[0.5,1.5,2.],"velocity":[0.,-1.,1.]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let rows=[(&req[0],&x),(&req[1],&y),(&req[2],&z)];
        let (index,proof)=competing_boundary(&rows,&interval,&state,&[-2.,0.,0.],&[],[16,128],(1024,40,4),false,&mut b,&c)?;
        assert_eq!(index,0);assert_eq!(proof["completeRelationCount"],3);
        assert_eq!(proof["excludedRelations"][0]["constraint"],"y-stop");
        assert_eq!(proof["excludedRelations"][0]["relation"]["state"],"independently-later-inward-root");
        assert_eq!(proof["excludedRelations"][1]["relation"]["state"],"no-inward-crossing-in-full-source-window");
        assert_ne!(proof["physicalRootLowerAbsolute"],proof["physicalRootUpperAbsolute"]);
        let simultaneous=json!({"op":"mul","args":[2.,x]});
        assert!(competing_boundary(&[(&req[0],&x),(&req[1],&simultaneous),(&req[2],&z)],&interval,&state,
            &[-2.,0.,0.],&[],[16,128],(1024,40,4),false,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_signed_time_varying_force_executes_a_nonrepresentable_cubic_finite_impact()->Result<()>{
        let (mut input,mut program)=repeating_fixture();
        input["clock"]=json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1},"units":"s"});
        input["time"]=json!(0.);input["dt"]=json!(1.);
        input["discoverContactImpact"]["restitution"]=json!(0.5);
        input["state"]=json!({"coordinates":[1.5],"velocity":[0.]});
        input["stateScale"]=json!([1.,1.]);input["forceScale"]=json!([1.]);
        input["inverseMass"]["diagonal"]=json!([0.5]);input["forces"]=json!([0.]);
        input["forceExpressions"]=json!([{"op":"mul","args":[-12.,{"op":"time"}]}]);
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(true);
        program["continuous"]["maximumAffineAccelerationErrorMetresPerSecondSquared"]=json!(1e-8);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let result=super::super::super::execute(&program,&input,&mut b,&c)?;
        let frames=result["segmentFrames"].as_array().ok_or("actual affine-time finite impact flights")?;
        assert_eq!(frames.len(),2);
        let receipt=&frames[0]["integration"]["boundedInwardEvent"];
        assert_eq!(receipt["physicalForceLaw"],"exact-authored-affine-time-diagonal-force");
        assert_eq!(receipt["physicalJerk"],json!([-6.]));
        assert_eq!(receipt["physicalRoot"]["exactGeometryCoordinates"],json!([1.]));
        assert_eq!(receipt["representativeImpulse"],frames[1]["integration"]["initialContactImpact"]);
        assert_eq!(frames[0]["integration"]["affineTimeForceObservation"]["independentSourceForceExpressionsReopened"],true);
        let hit=0.5f64.cbrt();
        let actual=frames[1]["state"]["velocity"][0].as_f64().unwrap();
        assert!((actual-(4.5*hit*hit-3.)).abs()<1e-9);
        let start=cycle::rational(&input["clock"]["start"])?;
        assert!(exact_source_accelerations(&input,start,&[0.],&[0.],&[-5.999],[32,2048],&mut b,&c).is_err());
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(false);
        assert!(super::super::super::execute(&program,&input,&mut b,&c).is_err());
        Ok(())
    }

}

#[path="owned_mechanics_contact_bracket.rs"]mod finite_bracket;
#[path="owned_mechanics_bounded_impulse.rs"]mod physical_impulse;
#[path="owned_mechanics_bounded_tangent.rs"]mod tangent_impulse;
#[path="owned_mechanics_exact_root_chart.rs"]mod exact_root_chart;
#[path="owned_mechanics_root_translation.rs"]mod root_translation;
pub(in super::super) use finite_bracket::observe as observe_finite_bracket;
