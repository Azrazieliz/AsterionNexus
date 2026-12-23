//! Independent spatially integrated shallow-liquid momentum balance. The
//! observer never reads the producer's face fluxes or its damping factors.
//! Shared internal convective flux cancels algebraically; the unbalanced
//! terms are reconstructed from original geometry, depths and velocities.
use super::{grid::BarrierMap,interval::{self,Range},real,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

const POLICY:&str="asterion.native-shallow-liquid-momentum-policy/1";
const RECEIPT:&str="asterion.native-shallow-liquid-momentum-observation/1";
pub(super) struct Domain<'a>{
    pub bed:&'a[f64],pub barriers:Option<&'a BarrierMap>,pub rows:usize,pub columns:usize,
    pub spacing:[f64;2],pub wrapped:bool,pub gravity:f64,pub drag:f64,
}
pub(super) struct Ledger{
    allowance:f64,total_allowance:Option<f64>,axes:usize,steps:u64,residual:[f64;2],
    absolute_residual:[Range;2],boundary:[Range;2],drag:[Range;2],drive:[Range;2],change:[Range;2],
}
fn interval_json(v:Range)->[f64;2]{[v.low,v.high]}
fn scalar(v:f64)->Range{Range::exact(v)}
impl Ledger{
    pub(super) fn read(config:&Value,axes:usize)->Result<Option<Self>>{
        let Some(v)=config.get("momentumVerification")else{return Ok(None)};
        if v["schema"]!=POLICY||v.as_object().is_none_or(|m|m.keys().any(|k|
            !matches!(k.as_str(),"schema"|"maximumMomentumResidualPerDensityPerSubstep"|"maximumCumulativeAbsoluteResidualPerDensity")))
            ||!(1..=2).contains(&axes){
            return Err("E_SCOPE: exact signed independent shallow-liquid momentum policy".into());
        }
        let allowance=real(&v["maximumMomentumResidualPerDensityPerSubstep"])?;
        let total_allowance=v.get("maximumCumulativeAbsoluteResidualPerDensity").map(real).transpose()?;
        if allowance<=0.||total_allowance.is_some_and(|v|v<=0.){
            return Err("E_SCOPE: positive actual shallow-liquid momentum residual".into());
        }
        Ok(Some(Self{allowance,total_allowance,axes,steps:0,residual:[0.;2],absolute_residual:[scalar(0.);2],
            boundary:[scalar(0.);2],drag:[scalar(0.);2],
            drive:[scalar(0.);2],change:[scalar(0.);2]}))
    }
    #[cfg(test)]
    pub(super) fn observe<const N:usize>(&mut self,before:&[[f64;N]],after:&[[f64;N]],domain:&Domain<'_>,dt:f64,
        acceleration:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.observe_with_force(before,after,domain,dt,acceleration,None,b,c).map(|_|())
    }
    pub(super) fn observe_with_force<const N:usize>(&mut self,before:&[[f64;N]],after:&[[f64;N]],domain:&Domain<'_>,dt:f64,
        acceleration:[f64;2],affine:Option<(&super::drive::Schedule,f64)>,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
        if before.len()!=after.len()||domain.bed.len()!=before.len()||domain.rows.checked_mul(domain.columns)!=Some(before.len())
            ||domain.columns==0||domain.rows==0||N!=(if self.axes==1{3}else{4}){
            return Err("E_BINDING: exact independent liquid momentum domain incidence".into());
        }
        let area=scalar(domain.spacing[0]).mul(scalar(domain.spacing[1]));
        let mut initial=[scalar(0.);2];let mut final_momentum=[scalar(0.);2];let mut mass=scalar(0.);
        for (prior,next) in before.iter().zip(after){
            b.charge(144,c)?;
            mass=mass.add(scalar(prior[0]));
            for k in 0..self.axes{
                let i=if k==0{1}else{3};
                initial[k]=initial[k].add(scalar(prior[i]));
                final_momentum[k]=final_momentum[k].add(scalar(next[i]));
            }
        }
        let (decay,impulse)=decay_and_drive(domain.drag,dt,b,c)?;
        let actual=if let Some((law,elapsed))=affine{
            law.independent_impulse(elapsed,domain.drag,dt,impulse,b,c)?
        }else{acceleration.map(|driver|impulse.mul(scalar(driver)))};
        let mut increment=[scalar(0.);2];
        for k in 0..self.axes{
            let net=spatial_boundary(before,domain,k,b,c)?.mul(scalar(dt)).mul(scalar(domain.spacing[1-k]));
            let old=initial[k].mul(area);
            let advected=old.add(net);
            let damped=advected.mul(decay);
            let drive=actual[k].mul(mass.mul(area));
            let expected=damped.add(drive);
            let observed=final_momentum[k].mul(area);
            let residual=observed.sub(expected);
            if !residual.defined||residual.low< -self.allowance||residual.high>self.allowance{
                return Err("E_EVIDENCE: actual shallow-liquid momentum does not balance independently reconstructed boundary, drag and drive forces".into());
            }
            let magnitude=residual.low.abs().max(residual.high.abs());
            let minimum=if residual.low<=0.&&residual.high>=0.{0.}else{residual.low.abs().min(residual.high.abs())};
            self.residual[k]=self.residual[k].max(magnitude);
            self.absolute_residual[k]=self.absolute_residual[k].add(Range::interval(minimum,magnitude));
            if !self.absolute_residual[k].defined||self.total_allowance.is_some_and(|bound|self.absolute_residual[k].high>bound){
                return Err("E_EVIDENCE: independently accumulated absolute liquid momentum error exceeds its signed budget".into());
            }
            let applied_drag=advected.mul(decay.sub(scalar(1.)));
            increment[k]=net.add(applied_drag).add(drive);
            self.boundary[k]=self.boundary[k].add(net);
            self.drag[k]=self.drag[k].add(applied_drag);
            self.drive[k]=self.drive[k].add(drive);
            self.change[k]=self.change[k].add(observed.sub(old));
            if [self.boundary[k],self.drag[k],self.drive[k],self.change[k]].iter().any(|v|!v.defined){
                return Err("E_NUMERIC: independently accumulated real liquid momentum terms".into());
            }
        }
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: independent liquid momentum substeps")?;
        Ok(increment)
    }
    pub(super) fn receipt(self)->Value{
        json!({"schema":RECEIPT,"units":"m4/s per liquid density","axes":self.axes,"observedSubsteps":self.steps,
            "allowedResidualPerDensityPerSubstep":self.allowance,"maximumObservedResidualPerDensity":self.residual[..self.axes],
            "allowedCumulativeAbsoluteResidualPerDensity":self.total_allowance,
            "cumulativeAbsoluteResidualPerDensity":self.absolute_residual[..self.axes].iter().copied().map(interval_json).collect::<Vec<_>>(),
            "boundaryAndBedImpulsePerDensity":self.boundary[..self.axes].iter().copied().map(interval_json).collect::<Vec<_>>(),
            "dragImpulsePerDensity":self.drag[..self.axes].iter().copied().map(interval_json).collect::<Vec<_>>(),
            "bodyDriveImpulsePerDensity":self.drive[..self.axes].iter().copied().map(interval_json).collect::<Vec<_>>(),
            "observedMomentumChangePerDensity":self.change[..self.axes].iter().copied().map(interval_json).collect::<Vec<_>>()})
    }
}
fn decay_and_drive(drag:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
    if dt<=0.||drag<0.{return Err("E_SCOPE: actual signed liquid damping duration".into());}
    if drag==0.{return Ok((scalar(1.),scalar(dt)));}
    let x=scalar(drag).mul(scalar(dt));
    let decay=interval::exp_range(x.neg(),b,c)?;
    // The integrated constant drive uses an enclosing series at small x
    // rather than subtracting nearly equal rounded exponential values.
    let integral=if x.defined&&x.high<=0.5{
        let mut term=scalar(1.);let mut sum=term;
        for n in 1..=24{
            b.charge(16,c)?;term=term.mul(x.neg()).div(scalar(f64::from(n+1)));sum=sum.add(term);
        }
        let tail=term.mul(x).div(scalar(26.));
        let error=tail.low.abs().max(tail.high.abs());
        sum.add(Range::interval(-error,error)).mul(scalar(dt))
    }else{scalar(1.).sub(decay).div(scalar(drag))};
    if !integral.defined||!decay.defined{return Err("E_NUMERIC: independent liquid drag and drive integration".into());}
    Ok((decay,integral))
}
fn reflected_pressure(h:f64,q:f64,g:f64,upper:bool,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if h==0.&&q==0.{return Ok(scalar(0.));}
    if h<=0.{return Err("E_EVIDENCE: independent reflecting boundary cannot hold dry momentum".into());}
    let depth=scalar(h);let discharge=scalar(q);
    let velocity=discharge.div(depth);
    let speed=Range::interval(if velocity.low<=0.&&velocity.high>=0.{0.}else{velocity.low.abs().min(velocity.high.abs())},
        velocity.low.abs().max(velocity.high.abs())).add(interval::sqrt_range(scalar(g).mul(depth),b,c)?);
    let dynamic=discharge.mul(speed);
    Ok(discharge.square().div(depth).add(scalar(g).mul(depth.square()).mul(scalar(0.5)))
        .add(if upper{dynamic}else{dynamic.neg()}))
}
fn hydrostatic_net(a:f64,z:f64,beds:[f64;2],crest:f64,g:f64)->Range{
    if beds==[crest;2]{return scalar(0.);}
    let deficit=|h:f64,bed:f64|{
        let depth=scalar(h);
        let projected=depth.add(scalar(bed).sub(scalar(crest)));
        let still_wet=Range::interval(projected.low.max(0.),projected.high.max(0.));
        depth.square().sub(still_wet.square())
    };
    scalar(g).mul(scalar(0.5)).mul(deficit(z,beds[1]).sub(deficit(a,beds[0])))
}
fn independently_above_crest(bed:f64,depth:f64,top:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if ![bed,depth,top].iter().all(|v|v.is_finite()){
        return Err("E_NUMERIC: independent finite source crest head".into());
    }
    b.charge(28,c)?;
    let enclosed=scalar(depth).sub(scalar(top).sub(scalar(bed)));
    if enclosed.defined&&enclosed.high<=0.{return Ok(false);}
    if enclosed.defined&&enclosed.low>0.{return Ok(true);}
    // Enclosure at the switching threshold is inconclusive. Recover
    // dyadic integers from the source bits, rather than using or repeating
    // the finite-volume producer's compensated sum.
    b.with_live_scope(|b|{
        b.charge(384,c)?;b.reserve(3072)?;
        let unpack=super::super::force_window::cubic::scaled;
        Ok(unpack(depth)>unpack(top)-unpack(bed))
    })
}

fn barrier_net<const N:usize>(a:[f64;N],z:[f64;N],beds:[f64;2],solid:super::grid::Barrier,g:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let q=if solid.axis==0{1}else{3};
    let wall=|b:&mut Budget|->Result<Range>{
        Ok(reflected_pressure(z[0],z[q],g,false,b,c)?.sub(reflected_pressure(a[0],a[q],g,true,b,c)?))
    };
    if let Some(shape)=solid.bypass{
        let free=shape.directed();let fixed=scalar(1.).sub(free);
        return Ok(free.mul(hydrostatic_net(a[0],z[0],beds,beds[0].max(beds[1]),g)).add(fixed.mul(wall(b)?)));
    }
    if !solid.allows_overflow{return wall(b);}
    if independently_above_crest(beds[0],a[0],solid.top,b,c)?
        ||independently_above_crest(beds[1],z[0],solid.top,b,c)?{
        Ok(hydrostatic_net(a[0],z[0],beds,beds[0].max(beds[1]).max(solid.top),g))
    }else{wall(b)}
}

impl Ledger{
    pub(super) fn verify_moving_face(&self,states:[[f64;4];2],beds:[f64;2],solid:super::grid::Barrier,
        numerics:[f64;3],actual:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Range>{
        let [g,dt,width]=numerics;
        let integrate=|p:Range|p.mul(scalar(dt)).mul(scalar(width));
        let reconstructed=integrate(barrier_net(states[0],states[1],beds,solid,g,b,c)?.neg());
        let flux=integrate(scalar(actual[0]).sub(scalar(actual[1])));
        let residual=flux.sub(reconstructed);
        if !residual.defined||residual.low< -self.allowance||residual.high>self.allowance{
            return Err("E_EVIDENCE: actual moving crest face reaction disagrees with independent source-state pressure".into());
        }
        // Increment over the same independently reconstructed ordinary bed
        // face. Positive is along the lower-to-upper cell direction.
        let bed_only=integrate(hydrostatic_net(states[0][0],states[1][0],beds,beds[0].max(beds[1]),g).neg());
        let excess=reconstructed.sub(bed_only);
        if !excess.defined{return Err("E_NUMERIC: independently reconstructed moving crest increment".into());}
        Ok(excess)
    }
}
fn spatial_boundary<const N:usize>(states:&[[f64;N]],d:&Domain<'_>,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let q=if axis==0{1}else{3};
    let (lines,length,stride,line_stride)=if axis==0{(d.rows,d.columns,1,d.columns)}else{(d.columns,d.rows,d.columns,1)};
    let mut summed=scalar(0.);
    for line in 0..lines{
        b.charge(32,c)?;
        let first=line*line_stride;let last=first+(length-1)*stride;
        let net=if d.wrapped{
            hydrostatic_net(states[last][0],states[first][0],[d.bed[last],d.bed[first]],d.bed[last].max(d.bed[first]),d.gravity)
        }else{
            reflected_pressure(states[first][0],states[first][q],d.gravity,false,b,c)?
                .sub(reflected_pressure(states[last][0],states[last][q],d.gravity,true,b,c)?)
        };
        summed=summed.add(net);
        for i in 0..length-1{
            b.charge(112,c)?;
            let a=first+i*stride;let z=a+stride;
            let beds=[d.bed[a],d.bed[z]];let depths=[states[a][0],states[z][0]];
            let net=if let Some(solid)=d.barriers.and_then(|m|m.get(&(axis,a))){
                barrier_net(states[a],states[z],beds,*solid,d.gravity,b,c)?
            }else{hydrostatic_net(depths[0],depths[1],beds,beds[0].max(beds[1]),d.gravity)};
            summed=summed.add(net);
        }
    }
    if !summed.defined{return Err("E_NUMERIC: independently reconstructed actual liquid momentum boundary".into());}
    Ok(summed)
}
pub(super) fn bind_receipt(receipt:&Value,config:&Value,axes:usize,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let Some(policy)=Ledger::read(config,axes)?else{
        return if receipt.is_null(){Ok(())}else{Err("E_BINDING: unexpected prior liquid momentum receipt".into())};
    };
    if receipt["schema"]!=RECEIPT||receipt["observedSubsteps"].as_u64()!=Some(u64::try_from(steps)?)
        ||receipt["axes"].as_u64()!=Some(u64::try_from(axes)?)
        ||receipt["allowedResidualPerDensityPerSubstep"].as_f64()!=Some(policy.allowance)
        ||receipt["allowedCumulativeAbsoluteResidualPerDensity"].as_f64()!=policy.total_allowance{
        return Err("E_BINDING: prior liquid momentum receipt disagrees with the independently observed substep frontier or policy".into());
    }
    let bounded_rows=|key:&str|->Result<&Vec<Value>>{
        receipt[key].as_array().filter(|v|v.len()==axes).ok_or_else(||"E_BINDING: full independent liquid momentum axis evidence".into())
    };
    for maximum in bounded_rows("maximumObservedResidualPerDensity")?{
        b.charge(24,c)?;
        let value=real(maximum)?;
        if value<0.||value>policy.allowance{return Err("E_EVIDENCE: retained liquid momentum residual outside its original grant".into());}
    }
    for key in ["boundaryAndBedImpulsePerDensity","dragImpulsePerDensity","bodyDriveImpulsePerDensity",
        "observedMomentumChangePerDensity","cumulativeAbsoluteResidualPerDensity"]{
        for row in bounded_rows(key)?{
            b.charge(64,c)?;
            let row=row.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: retained directed liquid momentum envelope")?;
            let low=real(&row[0])?;let high=real(&row[1])?;
            if low>high||key=="cumulativeAbsoluteResidualPerDensity"&&
                (low<0.||policy.total_allowance.is_some_and(|bound|high>bound)){
                return Err("E_EVIDENCE: invalid retained directed liquid momentum envelope".into());
            }
        }
    }
    Ok(())
}

pub(super) fn merge(first:&mut Value,last:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if first.is_null()&&last.is_null(){return Ok(());}
    if first["schema"]!=RECEIPT||last["schema"]!=RECEIPT||first["axes"]!=last["axes"]
        ||first["allowedResidualPerDensityPerSubstep"]!=last["allowedResidualPerDensityPerSubstep"]
        ||first["allowedCumulativeAbsoluteResidualPerDensity"]!=last["allowedCumulativeAbsoluteResidualPerDensity"]{
        return Err("E_BINDING: unchanged independent liquid momentum scope on resumption".into());
    }
    let axes=super::size(&first["axes"])?;
    if !(1..=2).contains(&axes){return Err("E_BINDING: retained independent liquid momentum axes".into());}
    let first_count=first["observedSubsteps"].as_u64().ok_or("E_BINDING: prior liquid momentum work receipt")?;
    let last_count=last["observedSubsteps"].as_u64().ok_or("E_BINDING: next liquid momentum work receipt")?;
    first["observedSubsteps"]=json!(first_count.checked_add(last_count).ok_or("E_LIMIT: aggregate independent liquid momentum work")?);
    let cumulative_allowance=if first["allowedCumulativeAbsoluteResidualPerDensity"].is_null(){None}
        else{Some(real(&first["allowedCumulativeAbsoluteResidualPerDensity"])?)};
    for i in 0..axes{
        b.charge(256,c)?;
        let residual="maximumObservedResidualPerDensity";
        let upper=real(&first[residual][i])?.max(real(&last[residual][i])?);
        if upper>real(&first["allowedResidualPerDensityPerSubstep"])?{
            return Err("E_EVIDENCE: retained independent liquid momentum residual exceeds signed grant".into());
        }
        first[residual][i]=json!(upper);
        for name in ["boundaryAndBedImpulsePerDensity","dragImpulsePerDensity","bodyDriveImpulsePerDensity",
            "observedMomentumChangePerDensity","cumulativeAbsoluteResidualPerDensity"]{
            let interval=|v:&Value|->Result<Range>{
                let v=v.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual directed liquid momentum receipt")?;
                Ok(Range::interval(real(&v[0])?,real(&v[1])?))
            };
            let nonnegative=name=="cumulativeAbsoluteResidualPerDensity";
            let [old,new]=[interval(&first[name][i])?,interval(&last[name][i])?];
            if nonnegative&&(old.low<0.||new.low<0.){
                return Err("E_BINDING: cumulative independent liquid absolute momentum receipt cannot be negative".into());
            }
            let sum=old.add(new);
            if !sum.defined{return Err("E_BINDING: bounded cumulative independent liquid momentum receipt".into());}
            if nonnegative&&cumulative_allowance.is_some_and(|bound|sum.high>bound){
                return Err("E_EVIDENCE: resumed independent liquid momentum exceeds the cumulative absolute residual allowance".into());
            }
            first[name][i]=json!([if nonnegative{sum.low.max(0.)}else{sum.low},sum.high]);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn independently_observes_signed_original_crest_load_and_rejects_substituted_face_flux(){
        let policy=json!({"momentumVerification":{"schema":POLICY,"maximumMomentumResidualPerDensityPerSubstep":1e-10}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let observer=Ledger::read(&policy,2).unwrap().unwrap();
        let wall=super::super::grid::Barrier{axis:0,lower:0,bottom:0.,top:2.,allows_overflow:true,bypass:None};
        let states=[[1.,0.,0.,0.],[0.5,0.,0.,0.]];
        assert!(!independently_above_crest(0.5,0.5,1.,&mut b,&c).unwrap());
        assert!(independently_above_crest(1.,f64::from_bits(1),1.,&mut b,&c).unwrap());
        assert!(!independently_above_crest(1.,f64::from_bits(1),f64::from_bits(1f64.to_bits()+1),&mut b,&c).unwrap());
        // Analytic g h^2 / 2 gives 4 and 1. A quarter second and
        // width two yield signed +1.5 per unit liquid density.
        let observed=observer.verify_moving_face(states,[0.;2],wall,[8.,0.25,2.],[4.,1.],&mut b,&c).unwrap();
        assert!(observed.low<=1.5&&observed.high>=1.5&&observed.high-observed.low<1e-10);
        assert!(observer.verify_moving_face(states,[0.;2],wall,[8.,0.25,2.],[1.,4.],&mut b,&c).is_err());
    }
    #[test]
    fn restarting_cannot_reset_the_cumulative_absolute_momentum_budget(){
        let policy=json!({"momentumVerification":{"schema":POLICY,"maximumMomentumResidualPerDensityPerSubstep":0.01,
            "maximumCumulativeAbsoluteResidualPerDensity":0.012}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let domain=Domain{bed:&[0.;3],barriers:None,rows:1,columns:3,spacing:[1.,1.],wrapped:true,gravity:8.,drag:0.};
        let before=[[0.5,0.,0.];3];
        let mut positive=before;positive[0][1]=0.008;
        let bound=Ledger::read(&policy,1).unwrap().unwrap();
        let mut first=bound;
        first.observe(&before,&positive,&domain,0.25,[0.,0.],&mut b,&c).unwrap();
        let mut later=Ledger::read(&policy,1).unwrap().unwrap();
        later.observe(&positive,&before,&domain,0.25,[0.,0.],&mut b,&c).unwrap();
        assert!(merge(&mut first.receipt(),&later.receipt(),&mut b,&c).unwrap_err().to_string().contains("cumulative absolute"));
    }

    #[test]
    fn independently_computes_known_periodic_two_axis_drive_and_rejects_altered_actual_state(){
        let policy=json!({"momentumVerification":{"schema":POLICY,"maximumMomentumResidualPerDensityPerSubstep":1e-10}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let domain=Domain{bed:&[0.;4],barriers:None,rows:2,columns:2,spacing:[1.,1.],wrapped:true,gravity:8.,drag:0.};
        let before=[[0.5,0.,0.,0.];4];let after=[[0.5,0.25,0.,-0.125];4];
        let mut observation=Ledger::read(&policy,2).unwrap().unwrap();
        observation.observe(&before,&after,&domain,0.25,[2.,-1.],&mut b,&c).unwrap();
        let receipt=observation.receipt();
        assert_eq!(receipt["boundaryAndBedImpulsePerDensity"],json!([[0.,0.],[0.,0.]]));
        assert!(real(&receipt["bodyDriveImpulsePerDensity"][0][0]).unwrap()>0.99);
        assert!(real(&receipt["bodyDriveImpulsePerDensity"][1][1]).unwrap()< -0.499);
        let mut altered=after;altered[1][3]+=0.01;
        let mut observation=Ledger::read(&policy,2).unwrap().unwrap();
        assert!(observation.observe(&before,&altered,&domain,0.25,[2.,-1.],&mut b,&c).is_err());
    }
}
