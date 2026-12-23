//! Sufficient directed uniqueness/convergence certificate for a larger
//! genuinely coupled Coulomb impact block. It is not a replacement for
//! observing the actual momentum, relative work and restitution.
use super::{bytes,Contact,Metric,Budget,Result,Value};
use super::super::{expression,interval::{self,Range,State}};
use std::sync::atomic::AtomicBool;

fn exact(x:f64)->Range{Range::exact(x)}
fn zero(x:Range)->bool{x.defined&&x.low==0.&&x.high==0.}
fn absolute_upper(x:Range)->Result<Range>{
    if !x.defined{return Err("E_UNIDENTIFIED: unknown actual large contact coupling".into());}
    Ok(exact(x.low.abs().max(x.high.abs())))
}
fn pairing(left:&[(usize,Range)],right:&[(usize,Range)],metric:&Metric,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut total=exact(0.);
    for &(i,a) in left{for &(j,z) in right{
        b.charge(32,c)?;
        let coefficient=metric.exact_source_inverse_entry(i,j)
            .ok_or("E_UNIDENTIFIED: large coupled impulse needs signed explicit inverse kinetic coefficients")?;
        if coefficient!=0.{total=total.add(a.mul(exact(coefficient)).mul(z));}
    }}
    Ok(total)
}
pub(super) fn certify(contacts:&[&Contact<'_>],metric:&Metric,original:expression::State<'_>,clock:Range,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let n=original.coordinates.len();
    let coordinate=|i:usize|original.coordinates.get(i).copied().map(exact)
        .ok_or_else(||"E_BINDING: original large impact coordinate".into());
    let velocity=|i:usize|original.velocity.get(i).copied().map(exact)
        .ok_or_else(||"E_BINDING: original large impact velocity".into());
    let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(clock)};
    b.with_live_scope(|b|{
        b.reserve(bytes(contacts.len(),256)?)?;
        let mut blocks=Vec::new();blocks.try_reserve_exact(contacts.len())?;
        for contact in contacts{
            let tangent=if contact.coulomb{
                contact.constraint["friction"]["expressions"].as_array().filter(|v|v.len()==2)
                    .ok_or("E_BINDING: admitted large Coulomb tangent chart")?.as_slice()
            }else{&[][..]};
            let mut rows=Vec::new();rows.try_reserve_exact(1+tangent.len())?;
            for term in std::iter::once(contact.equation).chain(tangent){
                let mut row=Vec::new();
                for i in 0..n{
                    b.charge(16,c)?;
                    if metric.fixed(i){continue;}
                    let (_,partial)=interval::evaluate_with_coordinate_partial(term,&state,i,program,b,c)?;
                    if !partial.defined{return Err("E_UNIDENTIFIED: actual large impact covector extent".into());}
                    if !zero(partial){b.reserve(96)?;row.try_reserve(1)?;row.push((i,partial));}
                }
                rows.push(row);
            }
            blocks.push(rows);
        }
        let mut bound=0f64;
        for (i,rows) in blocks.iter().enumerate(){
            let w=pairing(&rows[0],&rows[0],metric,b,c)?;
            if !w.defined||w.low<=0.{return Err("E_UNIDENTIFIED: directed compressive mobility of larger coupled impact".into());}
            let normal_lip=exact(1.).div(w);
            let mut response=normal_lip;
            if rows.len()==3{
                if !zero(pairing(&rows[0],&rows[1],metric,b,c)?)||!zero(pairing(&rows[0],&rows[2],metric,b,c)?){
                    return Err("E_UNIDENTIFIED: large Coulomb block needs locally decoupled normal/tangent mobility".into());
                }
                let a=pairing(&rows[1],&rows[1],metric,b,c)?;
                let z=pairing(&rows[2],&rows[2],metric,b,c)?;
                let off=absolute_upper(pairing(&rows[1],&rows[2],metric,b,c)?)?;
                let lower=exact(a.low.min(z.low)).sub(off);let upper=exact(a.high.max(z.high)).add(off);
                if !a.defined||!z.defined||!lower.defined||lower.low<=0.||!upper.defined{
                    return Err("E_UNIDENTIFIED: directed positive material tangent modes of large Coulomb block".into());
                }
                // Quadratic disk minimizer is 1/lambda_min Lipschitz
                // in its drive (Euclidean norm), and lambda_max/lambda_min
                // Lipschitz in the disk radius, by the active KKT relation.
                // Convert 2D induced norms conservatively with 2 >= sqrt(2).
                let mu=exact(super::super::real(&contacts[i].constraint["friction"]["coefficient"])?);
                let tangent_lip=exact(2.).div(lower).add(mu.mul(normal_lip).mul(upper.div(lower)));
                if !tangent_lip.defined||!normal_lip.defined{return Err("E_UNIDENTIFIED: bounded large Coulomb response".into());}
                response=exact(normal_lip.high.max(tangent_lip.high));
            }
            let mut cross=0f64;
            for row in rows{
                let mut sum=exact(0.);
                for (j,other) in blocks.iter().enumerate(){if i!=j{
                    for term in other{sum=sum.add(absolute_upper(pairing(row,term,metric,b,c)?)?);}
                }}
                if !sum.defined{return Err("E_UNIDENTIFIED: finite large impact cross-load coupling".into());}
                cross=cross.max(sum.high);
            }
            let measured=response.mul(exact(cross));
            if !measured.defined||measured.high>=1.{
                return Err("E_UNIDENTIFIED: admitted large coupled impulse lacks strict directed contraction".into());
            }
            bound=bound.max(measured.high);
        }
        Ok(bound)
    })
}
