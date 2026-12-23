//! Directed interval fixed-point certificate for actual coupled active
//! normal/tangent impulses at an algebraic clock. The numerical impact
//! supplies a seed and an active support, not the physical solution.
use super::*;

struct Slip {normal:usize,tangent:[Option<usize>;2],mu_squared:Range}
struct System {
    gram:Vec<Range>,demand:Vec<Range>,sliding:Vec<Slip>,impulses:usize,
}
impl System {
    fn size(&self)->usize{self.impulses+self.sliding.len()}
    fn equations(&self,x:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        let m=self.impulses;
        let mut out=vec![ex(0.);self.size()];
        for i in 0..m{
            out[i]=self.demand[i].neg();
            for j in 0..m{b.charge(64,c)?;out[i]=out[i].add(self.gram[i*m+j].mul(x[j]));}
        }
        for (i,s) in self.sliding.iter().enumerate(){
            b.charge(192,c)?;
            let eta=x[m+i];
            let mut cone=s.mu_squared.mul(x[s.normal].square()).neg();
            for axis in s.tangent.iter().flatten().copied(){
                out[axis]=out[axis].add(eta.mul(x[axis]));
                cone=cone.add(x[axis].square());
            }
            out[m+i]=cone;
        }
        if out.iter().any(|v|!v.defined){return Err("E_EVIDENCE: nonlinear algebraic Coulomb residual is unbounded".into());}
        Ok(out)
    }
    fn jacobian(&self,x:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        let m=self.impulses;let n=self.size();
        let mut out=vec![ex(0.);n.checked_mul(n).ok_or("E_LIMIT: nonlinear algebraic Coulomb Jacobian")?];
        for i in 0..m{
            b.charge(bytes(m,32)?,c)?;
            out[i*n..i*n+m].copy_from_slice(&self.gram[i*m..i*m+m]);
        }
        for (i,s) in self.sliding.iter().enumerate(){
            b.charge(192,c)?;
            let id=m+i;
            out[id*n+s.normal]=ex(-2.).mul(s.mu_squared).mul(x[s.normal]);
            for axis in s.tangent.iter().flatten().copied(){
                out[axis*n+axis]=out[axis*n+axis].add(x[id]);
                out[axis*n+id]=x[axis];
                out[id*n+axis]=ex(2.).mul(x[axis]);
            }
        }
        if out.iter().any(|v|!v.defined){return Err("E_EVIDENCE: nonlinear algebraic Coulomb Jacobian is unbounded".into());}
        Ok(out)
    }
}

fn inverse(j:&[Range],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    // Only a numerical preconditioner. No inverse residual or claimed
    // nonsingularity is trusted: the later interval contraction proves it.
    let width=n.checked_mul(2).ok_or("E_LIMIT: nonlinear Coulomb preconditioner width")?;
    let extent=n.checked_mul(width).ok_or("E_LIMIT: nonlinear Coulomb preconditioner storage")?;
    let mut a=vec![0.;extent];
    for i in 0..n{
        for k in 0..n{
            b.charge(32,c)?;
            let v=j[i*n+k];
            a[i*width+k]=0.5*v.low+0.5*v.high;
        }
        a[i*width+n+i]=1.;
    }
    for i in 0..n{
        let mut pivot=i;
        for k in i+1..n{b.charge(24,c)?;if a[k*width+i].abs()>a[pivot*width+i].abs(){pivot=k;}}
        for k in 0..width{a.swap(i*width+k,pivot*width+k);}
        let d=a[i*width+i];
        if d==0.||!d.is_finite(){return Err("E_UNIDENTIFIED: nominal nonlinear Coulomb phase Jacobian has no usable preconditioner".into());}
        for k in 0..width{
            b.charge(48,c)?;
            a[i*width+k]/=d;
        }
        for r in 0..n{
            if r==i{continue;}
            let gain=a[r*width+i];
            if gain==0.{continue;}
            for k in 0..width{
                b.charge(64,c)?;
                let v=a[i*width+k];a[r*width+k]-=gain*v;
            }
        }
    }
    let mut out=Vec::new();out.try_reserve_exact(n*n)?;
    for r in 0..n{out.extend_from_slice(&a[r*width+n..r*width+width]);}
    if out.iter().any(|v|!v.is_finite()){return Err("E_UNIDENTIFIED: nonfinite nominal nonlinear Coulomb preconditioner".into());}
    Ok(out)
}
fn magnitude(v:Range)->f64{v.low.abs().max(v.high.abs())}
fn enclosed(system:&System,center:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(Vec<Range>,Range)>{
    let n=system.size();
    let center_span=center.iter().copied().map(ex).collect::<Vec<_>>();
    let point=system.equations(&center_span,b,c)?;
    let inv=inverse(&system.jacobian(&center_span,b,c)?,n,b,c)?;
    let mut defect=vec![ex(0.);n];
    for i in 0..n{
        for j in 0..n{b.charge(64,c)?;defect[i]=defect[i].sub(ex(inv[i*n+j]).mul(point[j]));}
    }
    // A strict Banach map in the closed interval, proved for every point
    // in the original velocity/data enclosure. A weighted sup norm keeps
    // different physical impulse and multiplier units from becoming a
    // single arbitrary numerical coordinate scale.
    for scale in [4.,16.,64.,256.]{
        let mut domain=Vec::new();let mut offset=Vec::new();let mut unit=Vec::new();
        domain.try_reserve_exact(n)?;offset.try_reserve_exact(n)?;unit.try_reserve_exact(n)?;
        for i in 0..n{
            b.charge(128,c)?;
            let floor=(1.+center[i].abs())*128.*f64::EPSILON;
            let radius=magnitude(defect[i]).max(floor)*scale;
            if !defect[i].defined||!radius.is_finite()||radius<=0.{
                return Err("E_UNIDENTIFIED: numerical Coulomb candidate has no bounded interval seed".into());
            }
            let delta=Range::interval(-radius,radius);
            let area=ex(center[i]).add(delta);
            domain.push(area);offset.push(area.sub(ex(center[i])));unit.push(ex(radius));
        }
        let jac=system.jacobian(&domain,b,c)?;
        let mut contraction=ex(0.);
        let mut inclusion=true;
        for i in 0..n{
            let mut compressed=defect[i];
            let mut row_norm=ex(0.);
            for j in 0..n{
                let mut derivative=ex(if i==j{1.}else{0.});
                for k in 0..n{
                    b.charge(64,c)?;
                    derivative=derivative.sub(ex(inv[i*n+k]).mul(jac[k*n+j]));
                }
                compressed=compressed.add(derivative.mul(offset[j]));
                row_norm=row_norm.add(ex(magnitude(derivative)).mul(unit[j]).div(unit[i]));
            }
            let image=ex(center[i]).add(compressed);
            if !row_norm.defined||!image.defined||image.low<=domain[i].low||image.high>=domain[i].high{
                inclusion=false;break;
            }
            contraction=Range::interval(0.,contraction.high.max(row_norm.high));
        }
        if inclusion&&contraction.defined&&contraction.high<1.{
            // The interval image is also a tighter complete enclosure of
            // the fixed point. Returning the already validated domain
            // avoids one extra cubic proof pass.
            return Ok((domain,contraction));
        }
    }
    Err("E_UNIDENTIFIED: physical algebraic coupled sliding root is not certified within a strict original active interval".into())
}

pub(super) fn solve(normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],active:&[usize],demand:&[Range],
    incoming:&[Range],applied_after:&[f64],nominal_load:&[f64],receipts:&[&Value],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<Joint>{
    let maximum=active.len().checked_mul(4).ok_or("E_LIMIT: nonlinear algebraic Coulomb row count")?;
    b.reserve(bytes(maximum.checked_mul(maximum).ok_or("E_LIMIT: coupled algebraic Coulomb matrix dimension")?,384)?
        .checked_add(bytes(maximum,4096)?).ok_or("E_LIMIT: nonlinear algebraic Coulomb worksets")?)?;
    let mut rows:Vec<(&[f64],usize,Option<usize>)> = Vec::new();rows.try_reserve_exact(maximum)?;
    let mut tangent_columns=vec![[None;2];normals.len()];
    let mut center=Vec::new();center.try_reserve_exact(maximum)?;
    let mut rhs=Vec::new();rhs.try_reserve_exact(maximum)?;
    let mut sliding=Vec::new();sliding.try_reserve_exact(active.len())?;
    let mut multiplier=Vec::new();multiplier.try_reserve_exact(active.len())?;
    for &i in active{
        b.charge(192,c)?;
        let index=rows.len();rows.push((&normals[i],i,None));
        center.push(nominal_load[i]);rhs.push(demand[i]);
        let Some(chart)=&charts[i]else{continue;};
        let raw=receipts[i]["actualTangentImpulseNewtonSeconds"].as_array().filter(|v|v.len()==2)
            .ok_or("E_BINDING: original active algebraic friction candidate needs the actual native tangent receipt")?;
        let nominal=[real(&raw[0])?,real(&raw[1])?];
        for axis in 0..2{
            if chart.rows[axis].iter().all(|v|*v==0.){
                if nominal[axis]!=0.{return Err("E_EVIDENCE: nominal nonzero impulse on a source-invariant tangent axis".into());}
                continue;
            }
            tangent_columns[i][axis]=Some(rows.len());
            rows.push((&chart.rows[axis],i,Some(axis)));
            center.push(nominal[axis]);rhs.push(rate(&chart.rows[axis],incoming,b,c)?.neg());
        }
        match receipts[i]["kind"].as_str(){
            Some("sticking")=>(),
            Some("sliding")=>{
                let mut numerator=0.;
                for axis in 0..2{
                    for (&j,&u) in chart.rows[axis].iter().zip(applied_after){
                        b.charge(48,c)?;numerator-=nominal[axis]*j*u;
                    }
                }
                let length=nominal[0]*nominal[0]+nominal[1]*nominal[1];
                let guess=numerator/length;
                if !guess.is_finite()||guess<=0.{
                    return Err("E_UNIDENTIFIED: nominal algebraic sliding multiplier has no positive candidate".into());
                }
                sliding.push(Slip{normal:index,tangent:tangent_columns[i],mu_squared:ex(chart.coefficient).square()});
                multiplier.push((i,guess));
            },
            _=>return Err("E_BINDING: actual friction support must explicitly report sticking or sliding".into()),
        }
    }
    let m=rows.len();
    let mut gram=vec![ex(0.);m.checked_mul(m).ok_or("E_LIMIT: actual nonlinear contact Gram order")?];
    for i in 0..m{
        for j in 0..=i{
            let g=column_pair(rows[i].0,rows[j].0,mass,b,c)?;
            gram[i*m+j]=g;gram[j*m+i]=g;
        }
    }
    center.extend(multiplier.iter().map(|(_,guess)|*guess));
    let system=System{gram,demand:rhs,sliding,impulses:m};
    let (boxes,contraction)=enclosed(&system,&center,b,c)?;
    let mut normal=vec![ex(0.);normals.len()];
    let mut tangent=charts.iter().map(|v|v.as_ref().map(|_|([ex(0.);2],ex(0.)))).collect::<Vec<_>>();
    let mut observed=Vec::new();observed.try_reserve_exact(rows.len())?;
    for (i,(_,contact,axis)) in rows.into_iter().enumerate(){
        if let Some(axis)=axis{tangent[contact].as_mut().ok_or("E_INVARIANT: actual nonlinear contact tangent row")?.0[axis]=boxes[i];}
        else{
            if !boxes[i].defined||boxes[i].low<=0.{return Err("E_EVIDENCE: nonlinear physical-root normal support is not strictly compressive".into());}
            normal[contact]=boxes[i];
        }
        observed.push(json!({"sourceConstraintIndex":contact,"tangentAxis":axis,"signedVelocityDemand":bounds(system.demand[i]),"actualImpulse":bounds(boxes[i])}));
    }
    let mut multipliers=Vec::new();multipliers.try_reserve_exact(multiplier.len())?;
    for (j,(contact,_)) in multiplier.into_iter().enumerate(){
        let eta=boxes[m+j];
        if !eta.defined||eta.low<=0.{return Err("E_EVIDENCE: physical algebraic sliding branch multiplier is not strictly positive".into());}
        tangent[contact].as_mut().ok_or("E_INVARIANT: actual nonlinear contact disk multiplier")?.1=eta;
        multipliers.push(json!({"sourceConstraintIndex":contact,"slipMultiplierEnclosure":bounds(eta)}));
    }
    let gram=system.gram.chunks(m).map(|row|row.iter().copied().map(bounds).collect::<Vec<_>>()).collect::<Vec<_>>();
    Ok(Joint{normals:normal,tangents:tangent,proof:json!({"state":"exact-root-coupled-coulomb-fixed-point",
        "originalPhysicalActiveSystemHasLocalUniqueRoot":true,"directedWeightedContractionUpper":contraction.high,
        "normalAndOriginalTangentRows":observed,"allEffectiveMassEnclosures":gram,"originalSlidingConeMultipliers":multipliers})})
}
