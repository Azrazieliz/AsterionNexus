//! Directed mechanical-energy observation of actual retained liquid
//! states, independent of the finite-volume flux and source formulas.
use super::{interval::Range,real,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;
const SCHEMA:&str="asterion.native-shallow-liquid-energy-policy/1";
const RECEIPT:&str="asterion.native-shallow-liquid-energy-observation/2";

#[derive(Clone,Copy)]
pub(super) struct Policy{increment:f64,total:f64,gravity:Range,area:Range,datum:f64,switching_patches:usize,floating_columns:usize}
pub(super) struct Ledger{policy:Policy,numerical:Range,drag:Range,drive:Range,positive:Range,max_increase:f64,observed:usize,subarea_observed:usize,floating_observed:usize}
pub(super) struct Step{before:Range,advected:Range,damped:Range,after:Range,subarea_observed:usize,floating_observed:usize}
const SUBAREA_LAW:&str="independent two-subarea gravitational potential at prepared advection, drag and drive states";
const FLOAT_LAW:&str="original convex hull wet-volume first moment at fixed pose; independently resolved pre/post advection heads";
fn enrolled_floating_hull_columns(config:&Value)->Result<usize>{
    let solid=&config["immersedPlanarSolid"];
    if solid["verticalResponse"]["schema"]!="asterion.native-free-surface-hull-buoyancy/1"&&
       solid["spatialRigidResponse"]["freeSurface"]["schema"]!="asterion.native-spatial-rigid-free-surface/1"{return Ok(0);}
    let cells=super::array(&solid["cells"])?;
    if cells.is_empty(){return Err("E_BINDING: signed original floating-hull transport support cannot be empty".into());}
    Ok(cells.len())
}
fn enrolled_wetting_patches(config:&Value)->Result<usize>{
    let coupling=&config["movingBottomCoupling"];
    if coupling.is_null(){return Ok(0);}
    let bodies=super::array(&coupling["bodies"])?;
    bodies.iter().try_fold(0usize,|sum,body|{
        let scope=&body["partialFootprint"];
        if scope["allowSubareaWettingAndDrying"]!=true{return Ok(sum);}
        sum.checked_add(super::array(&scope["patches"])?.len()).ok_or_else(||"E_LIMIT: independent subarea-energy observation population".into())
    })
}
impl Policy{
    pub(super) fn read(config:&Value,bed:&[f64],gravity:f64,area:f64)->Result<Option<Self>>{
        let Some(value)=config.get("energyVerification")else{return Ok(None)};
        if value["schema"]!=SCHEMA||value.as_object().is_none_or(|v|v.len()!=3){
            return Err("E_SCOPE: original typed shallow-liquid mechanical-energy grant".into());
        }
        let increment=real(&value["maximumAdvectionEnergyIncreasePerDensityPerSubstep"])?;
        let total=real(&value["maximumCumulativeAdvectionEnergyIncreasePerDensity"])?;
        if increment<=0.||total<=0.||bed.is_empty()||bed.iter().any(|v|!v.is_finite()){
            return Err("E_SCOPE: explicit positive liquid numerical-energy tolerances and finite bed datum".into());
        }
        let datum=bed.iter().copied().fold(f64::INFINITY,f64::min);
        Ok(Some(Self{increment,total,gravity:Range::exact(gravity),area:Range::exact(area),datum,switching_patches:enrolled_wetting_patches(config)?,floating_columns:enrolled_floating_hull_columns(config)?}))
    }
    pub(super) fn ledger(self)->Ledger{
        Ledger{policy:self,numerical:Range::exact(0.),drag:Range::exact(0.),drive:Range::exact(0.),positive:Range::exact(0.),
            max_increase:0.,observed:0,subarea_observed:0,floating_observed:0}
    }
    fn kinetic<const N:usize>(q:[f64;N])->Result<Range>{
        let depth=Range::exact(q[0]);
        let x=Range::exact(q[1]);
        let z=Range::exact(q.get(3).copied().unwrap_or(0.));
        if depth.low<0.||!depth.defined||!x.defined||!z.defined{return Err("E_NUMERIC: finite actual liquid energy state".into());}
        let kinetic=if depth.low==0.{
            if x.low!=0.||z.low!=0.{return Err("E_EVIDENCE: actual dry cell retains liquid momentum".into());}
            Range::exact(0.)
        }else if x.low==0.&&z.low==0.{Range::exact(0.)}
        else{x.square().add(z.square()).div(depth).mul(Range::exact(0.5))};
        Ok(kinetic)
    }
    fn energy<const N:usize>(self,q:[f64;N],bed:f64)->Result<Range>{
        let depth=Range::exact(q[0]);
        let gravity=self.gravity.mul(depth.mul(depth.mul(Range::exact(0.5)).add(Range::exact(bed).sub(Range::exact(self.datum)))));
        let result=Self::kinetic(q)?.add(gravity).mul(self.area);
        if !result.defined{return Err("E_NUMERIC: directed actual liquid energy".into());}
        Ok(result)
    }
    fn partially_wet<const N:usize>(self,q:[f64;N],geometry:(f64,f64,f64))->Result<Range>{
        let u=super::bottom::wetting::potential(geometry.0,geometry.1,q[0],geometry.2,self.datum)?;
        let out=Self::kinetic(q)?.add(self.gravity.mul(u)).mul(self.area);
        if !out.defined{return Err("E_NUMERIC: directed actually partially wet gravitational energy".into());}
        Ok(out)
    }
}
impl Step{
    pub(super) fn empty()->Self{Self{before:Range::exact(0.),advected:Range::exact(0.),damped:Range::exact(0.),after:Range::exact(0.),subarea_observed:0,floating_observed:0}}
    pub(super) fn cell<const N:usize>(&mut self,ledger:&Ledger,states:[[f64;N];4],bed:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(256,c)?;
        self.before=self.before.add(ledger.policy.energy(states[0],bed)?);
        self.advected=self.advected.add(ledger.policy.energy(states[1],bed)?);
        self.damped=self.damped.add(ledger.policy.energy(states[2],bed)?);
        self.after=self.after.add(ledger.policy.energy(states[3],bed)?);
        Ok(())
    }
    pub(super) fn floating_hull_cell(&mut self,ledger:&Ledger,states:[[f64;4];4],potential:[Range;2],
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(328,c)?;
        if states[1][0]!=states[2][0]||states[1][0]!=states[3][0]||
            potential.iter().any(|r|!r.defined||r.low<0.){
            return Err("E_EVIDENCE: drag/drive cannot alter water volume or forge wet-hull gravity potential".into());
        }
        let energy=|index:usize|->Result<Range>{
            let value=Policy::kinetic(states[index])?.mul(ledger.policy.area)
                .add(ledger.policy.gravity.mul(potential[usize::from(index!=0)]));
            if !value.defined{return Err("E_EVIDENCE: finite actual wetted floating-hull fluid energy".into());}
            Ok(value)
        };
        self.before=self.before.add(energy(0)?);
        self.advected=self.advected.add(energy(1)?);
        self.damped=self.damped.add(energy(2)?);
        self.after=self.after.add(energy(3)?);
        self.floating_observed=self.floating_observed.checked_add(1).ok_or("E_LIMIT: actual floating-hull transport observations")?;
        Ok(())
    }
    pub(super) fn partially_wet_cell<const N:usize>(&mut self,ledger:&Ledger,states:[[f64;N];4],geometry:(f64,f64,f64),b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(470,c)?;
        self.before=self.before.add(ledger.policy.partially_wet(states[0],geometry)?);
        self.advected=self.advected.add(ledger.policy.partially_wet(states[1],geometry)?);
        self.damped=self.damped.add(ledger.policy.partially_wet(states[2],geometry)?);
        self.after=self.after.add(ledger.policy.partially_wet(states[3],geometry)?);
        self.subarea_observed=self.subarea_observed.checked_add(1).ok_or("E_LIMIT: actual subarea-energy observations in this step")?;
        Ok(())
    }
}
impl Ledger{
    pub(super) fn datum(&self)->f64{self.policy.datum}
    pub(super) fn submit(&mut self,step:Step)->Result<()>{
        if step.subarea_observed!=self.policy.switching_patches||step.floating_observed!=self.policy.floating_columns{
            return Err("E_EVIDENCE: actual liquid energy omitted or duplicated a switching patch or original floating-hull column".into());
        }
        let loss=step.advected.sub(step.before);
        let drag=step.damped.sub(step.advected);let drive=step.after.sub(step.damped);
        if !loss.defined||!drag.defined||!drive.defined||loss.high>self.policy.increment||drag.low>0.{
            return Err("E_EVIDENCE: actual liquid advection creates excessive energy or linear damping provably adds energy".into());
        }
        self.positive=self.positive.add(Range::interval(loss.low.max(0.),loss.high.max(0.)));
        self.numerical=self.numerical.add(loss);self.drag=self.drag.add(drag);self.drive=self.drive.add(drive);
        self.max_increase=self.max_increase.max(loss.high);
        self.observed=self.observed.checked_add(1).ok_or("E_LIMIT: liquid energy step extent")?;
        self.subarea_observed=self.subarea_observed.checked_add(step.subarea_observed).ok_or("E_LIMIT: aggregate subarea-energy observations")?;
        self.floating_observed=self.floating_observed.checked_add(step.floating_observed).ok_or("E_LIMIT: aggregate floating-hull energy observations")?;
        if !self.positive.defined||self.positive.high>self.policy.total||!self.numerical.defined||!self.drag.defined||!self.drive.defined{
            return Err("E_EVIDENCE: source cumulative native liquid numerical energy tolerance exceeded".into());
        }
        Ok(())
    }
    pub(super) fn receipt(self)->Value{
        let interval=|v:Range|[v.low,v.high];
        let mut receipt=json!({"schema":RECEIPT,"units":"m5/s2 per liquid density","observedSubsteps":self.observed,
            "datumMetres":self.policy.datum,"allowedCumulativePositiveGainPerDensity":self.policy.total,
            "allowedPositiveAdvectionGainPerDensityPerSubstep":self.policy.increment,
            "maximumObservedPositiveAdvectionGainPerDensity":self.max_increase,
            "positiveAdvectionGainPerDensity":interval(self.positive),"advectionEnergyChangePerDensity":interval(self.numerical),
            "dragEnergyChangePerDensity":interval(self.drag),"driveEnergyChangePerDensity":interval(self.drive)});
        if self.policy.switching_patches>0{
            receipt["subareaEnergy"]=json!({"law":SUBAREA_LAW,"patchesPerSubstep":self.policy.switching_patches,
                "observedPatchSubsteps":self.subarea_observed});
        }
        if self.policy.floating_columns>0{
            receipt["floatingHullEnergy"]=json!({"law":FLOAT_LAW,"columnsPerSubstep":self.policy.floating_columns,
                "observedColumnSubsteps":self.floating_observed});
        }
        receipt
    }
}

pub(super) fn bind_receipt(receipt:&Value,source:&Value,program:&Value,bed:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let config=&source["channel"];
    let Some(policy)=config.get("energyVerification")else{
        return if receipt.is_null(){Ok(())}else{Err("E_BINDING: no independent liquid energy authority for the retained observation".into())};
    };
    let count=config["initialState"].as_array().map(Vec::len).filter(|v|*v>0).ok_or("E_BINDING: actual source liquid cell extent")?;
    let bed=bed.as_array().filter(|v|v.len()==count).ok_or("E_BINDING: exact retained liquid bed catalog")?;
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(count)?.checked_mul(32).ok_or("E_LIMIT: actual base liquid energy datum proof")?)?;
        let mut original=vec![None;count];
        let targets=super::array(&config["coordinateTargets"])?;
        for row in targets{
            b.charge(48,c)?;
            let at=super::size(&row["cell"])?;
            let actual=real(&row["bedLevelMetres"])?;
            let slot=original.get_mut(at).ok_or("E_BINDING: actual energy original cell ordinal")?;
            if slot.is_some_and(|v|v!=actual){return Err("E_BINDING: conflicting original cell levels".into());}
            *slot=Some(actual);
        }
        let mut expected=original.into_iter().collect::<Option<Vec<f64>>>()
            .ok_or("E_BINDING: original cell levels are incomplete")?;
        // A resident, fully submerged solid reduces the fluid-column volume
        // and changes the represented hydraulic floor. Recompute that floor
        // from the original mesh, grid and signed solid policy, not from an
        // untrusted frontier's displaced-volume or energy receipt.
        if !config["immersedParticle"]["residentDisplacedSolid"].is_null(){
            let dimension=super::size(&source["coordinates"])?;
            let axis=super::size(&config["verticalAxis"])?;
            let bindings=super::array(&source["bindings"])?;
            if axis>=3||bindings.len()!=dimension||source["collisionGeometry"]["sourceBindings"]!=source["bindings"]{
                return Err("E_BINDING: original immersed energy coordinate census".into());
            }
            let positions=super::super::vector(&source["initial"]["coordinates"],dimension,b)?;
            let velocities=super::super::vector(&source["initial"]["velocity"],dimension,b)?;
            let grid=&config["grid"];
            let rows=super::size(&grid["rows"])?;
            let dx=real(&config["cellLengthMetres"])?;
            if rows<2||dx<=0.{return Err("E_SCOPE: original immersed energy grid".into());}
            let dz=real(&config["channelWidthMetres"])?/rows as f64;
            if !dz.is_finite()||dz<=0.{return Err("E_SCOPE: original immersed energy grid spacing".into());}
            let mut plane=[0usize;2];let mut i=0;
            for k in 0..3{if k!=axis{plane[i]=k;i+=1;}}
            let origin=if config["wetTopology"]["schema"]==super::super::wet_topology::footprints::SCHEMA{
                super::super::wet_topology::footprints::origin(source,b,c)?
            }else{
                let target=targets.iter().find(|r|r["cell"].as_u64()==Some(0)).ok_or("E_BINDING: original liquid origin")?;
                let anchor=bindings.get(super::size(&target["coordinate"])?).ok_or("E_BINDING: original energy origin binding")?;
                if anchor["id"]!=config["component"]||anchor["axis"].as_u64()!=Some(axis as u64)||anchor["kind"]!="component"||anchor["unit"]!="m"||anchor["frame"]!="world"{
                    return Err("E_BINDING: original liquid energy origin vertical binding".into());
                }
                let mut xy=[None;2];
                for (ordinal,bind) in bindings.iter().enumerate(){
                    b.charge(16,c)?;
                    if bind["id"]!=anchor["id"]||bind["vertex"]!=anchor["vertex"]{continue;}
                    for k in 0..2{
                        if bind["axis"].as_u64()==Some(plane[k]as u64){
                            if bind["kind"]!="component"||bind["unit"]!="m"||bind["frame"]!="world"||xy[k].replace(positions[ordinal]).is_some(){
                                return Err("E_BINDING: original liquid energy origin horizontal binding".into());
                            }
                        }
                    }
                }
                [xy[0].ok_or("E_BINDING: original energy origin first axis")?,xy[1].ok_or("E_BINDING: original energy origin second axis")?]
            };
            let mut solid=super::particle::Plan::read(source,program,axis,bindings,&positions,&velocities,None,b,c)?
                .ok_or("E_BINDING: original immersed solid energy authority")?;
            solid.locate(grid,origin,[dx,dz],plane,b,c)?;
            solid.hydraulic_bed(&mut expected)?;
        }
        let mut datum=f64::INFINITY;
        for (z,actual) in bed.iter().zip(expected){
            b.charge(16,c)?;
            if z.as_f64()!=Some(actual){return Err("E_BINDING: retained liquid energy datum does not match all original cell levels".into());}
            datum=datum.min(actual);
        }
        let per=real(&policy["maximumAdvectionEnergyIncreasePerDensityPerSubstep"])?;
        let total=real(&policy["maximumCumulativeAdvectionEnergyIncreasePerDensity"])?;
        if policy["schema"]!=SCHEMA||per<=0.||total<=0.
            ||receipt["schema"]!=RECEIPT||receipt["units"]!="m5/s2 per liquid density"
            ||receipt["observedSubsteps"].as_u64()!=Some(u64::try_from(steps)?)
            ||receipt["datumMetres"].as_f64()!=Some(datum)
            ||receipt["allowedPositiveAdvectionGainPerDensityPerSubstep"].as_f64()!=Some(per)
            ||receipt["allowedCumulativePositiveGainPerDensity"].as_f64()!=Some(total){
            return Err("E_BINDING: actual original liquid energy policy and substep frontier".into());
        }
        let greatest=real(&receipt["maximumObservedPositiveAdvectionGainPerDensity"])?;
        let patches=enrolled_wetting_patches(config)?;
        let eligible=&receipt["subareaEnergy"];
        if patches>0{
            let count=steps.checked_mul(patches).ok_or("E_LIMIT: expected retained subarea-energy observations")?;
            if eligible["law"]!=SUBAREA_LAW||super::size(&eligible["patchesPerSubstep"])?!=patches||
                super::size(&eligible["observedPatchSubsteps"])?!=count{
                return Err("E_BINDING: independent partially wet energy receipt differs from the original patch and substep population".into());
            }
        }else if !eligible.is_null(){
            return Err("E_BINDING: the original ledger has no partially wet energy observations".into());
        }
        let columns=enrolled_floating_hull_columns(config)?;
        let observed=&receipt["floatingHullEnergy"];
        if columns>0{
            let count=steps.checked_mul(columns).ok_or("E_LIMIT: expected actual floating-hull transport census")?;
            if observed["law"]!=FLOAT_LAW||super::size(&observed["columnsPerSubstep"])?!=columns||
                super::size(&observed["observedColumnSubsteps"])?!=count{
                return Err("E_BINDING: original independently re-solved floating-hull transport energy scope or count changed".into());
            }
        }else if !observed.is_null(){
            return Err("E_BINDING: unrelated liquid run cannot provide original floating-hull energy evidence".into());
        }
        if greatest<0.||greatest>per{return Err("E_EVIDENCE: retained actual liquid energy gain exceeds its per-substep allowance".into());}
        for key in ["positiveAdvectionGainPerDensity","advectionEnergyChangePerDensity","dragEnergyChangePerDensity","driveEnergyChangePerDensity"]{
            b.charge(40,c)?;
            let interval=receipt[key].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: retained directed liquid energy intervals")?;
            let [lo,hi]=[real(&interval[0])?,real(&interval[1])?];
            if lo>hi||key=="positiveAdvectionGainPerDensity"&&(lo<0.||hi>total||greatest>hi){
                return Err("E_EVIDENCE: retained cumulative liquid energy observation does not satisfy the signed grant".into());
            }
        }
        Ok(())
    })
}

pub(super) fn merge(first:&mut Value,last:&Value)->Result<()>{
    if first.is_null()&&last.is_null(){return Ok(());}
    if first["schema"]!=RECEIPT||last["schema"]!=RECEIPT||first["datumMetres"]!=last["datumMetres"]
        ||first["allowedCumulativePositiveGainPerDensity"]!=last["allowedCumulativePositiveGainPerDensity"]
        ||first["allowedPositiveAdvectionGainPerDensityPerSubstep"]!=last["allowedPositiveAdvectionGainPerDensityPerSubstep"]{
        return Err("E_BINDING: native liquid energy stage authority disagrees".into());
    }
    let count=|v:&Value|->Result<u64>{v["observedSubsteps"].as_u64().ok_or_else(||"E_BINDING: exact independent energy step count".into())};
    let observed=count(first)?.checked_add(count(last)?).ok_or("E_LIMIT: aggregate observed energy steps")?;
    let later=&last["subareaEnergy"];
    if !first["subareaEnergy"].is_null()||!later.is_null(){
        let earlier=first.get_mut("subareaEnergy").ok_or("E_BINDING: original staged partially wet energy receipt is missing")?;
        if earlier["law"]!=SUBAREA_LAW||later["law"]!=SUBAREA_LAW||earlier["patchesPerSubstep"]!=later["patchesPerSubstep"]{
            return Err("E_BINDING: staged partially wet energy authorities differ".into());
        }
        earlier["observedPatchSubsteps"]=json!(super::size(&earlier["observedPatchSubsteps"])?.checked_add(super::size(&later["observedPatchSubsteps"])?)
            .ok_or("E_LIMIT: aggregate independently observed subarea-energy population")?);
    }
    let later=&last["floatingHullEnergy"];
    if !first["floatingHullEnergy"].is_null()||!later.is_null(){
        let earlier=first.get_mut("floatingHullEnergy").ok_or("E_BINDING: original staged floating-hull energy receipt is missing")?;
        if earlier["law"]!=FLOAT_LAW||later["law"]!=FLOAT_LAW||earlier["columnsPerSubstep"]!=later["columnsPerSubstep"]{
            return Err("E_BINDING: staged floating-hull water energy authorities differ".into());
        }
        earlier["observedColumnSubsteps"]=json!(super::size(&earlier["observedColumnSubsteps"])?.checked_add(super::size(&later["observedColumnSubsteps"])?)
            .ok_or("E_LIMIT: aggregate independently observed floating-hull energy population")?);
    }
    first["observedSubsteps"]=json!(observed);
    let maximum=real(&first["maximumObservedPositiveAdvectionGainPerDensity"])?.max(real(&last["maximumObservedPositiveAdvectionGainPerDensity"])?);
    first["maximumObservedPositiveAdvectionGainPerDensity"]=json!(maximum);
    for key in ["positiveAdvectionGainPerDensity","advectionEnergyChangePerDensity","dragEnergyChangePerDensity","driveEnergyChangePerDensity"]{
        let interval=|v:&Value|->Result<Range>{Ok(Range::interval(real(&v[0])?,real(&v[1])?))};
        let sum=interval(&first[key])?.add(interval(&last[key])?);
        if !sum.defined||key=="positiveAdvectionGainPerDensity"&&sum.high>real(&first["allowedCumulativePositiveGainPerDensity"])?{
            return Err("E_EVIDENCE: cumulative independently observed liquid energy after resume".into());
        }
        first[key]=json!([sum.low.max(if key=="positiveAdvectionGainPerDensity"{0.}else{f64::NEG_INFINITY}),sum.high]);
    }
    Ok(())
}

#[cfg(test)]
mod future_independent_energy_fixtures{
    use super::*;
    #[test]
    fn actual_fixed_hull_potential_separates_advection_from_momentum_only_stages(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<19,1<<20);
        let config=json!({"energyVerification":{"schema":SCHEMA,"maximumAdvectionEnergyIncreasePerDensityPerSubstep":1e-8,
            "maximumCumulativeAdvectionEnergyIncreasePerDensity":1e-7},
            "immersedPlanarSolid":{"cells":[0],"verticalResponse":{"schema":"asterion.native-free-surface-hull-buoyancy/1"}}});
        let policy=Policy::read(&config,&[0.,0.],8.,1.).unwrap().unwrap();
        let mut ledger=policy.ledger();
        let mut step=Step::empty();
        // Delta physical U=-1/20, multiplied by g=8, exceeds the
        // exact kinetic advection gain 1/2 * (1/5)^2 / (2/5).
        // Substituting a constant fictitious potential would wrongly fail.
        let states=[[0.5,0.,0.,0.],[0.4,0.2,0.,0.],[0.4,0.1,0.,0.],[0.4,0.2,0.,0.]];
        step.floating_hull_cell(&ledger,states,[Range::exact(0.1),Range::exact(0.05)],&mut b,&c).unwrap();
        ledger.submit(step).unwrap();
        let receipt=ledger.receipt();
        assert_eq!(receipt["floatingHullEnergy"]["observedColumnSubsteps"],1);
        assert!(real(&receipt["advectionEnergyChangePerDensity"][1]).unwrap()<0.);
        assert!(real(&receipt["dragEnergyChangePerDensity"][1]).unwrap()<0.);
        assert!(real(&receipt["driveEnergyChangePerDensity"][0]).unwrap()>0.);
        let mut reused=policy.ledger();
        let mut bad=Step::empty();
        bad.floating_hull_cell(&reused,states,[Range::exact(0.1),Range::exact(0.1)],&mut b,&c).unwrap();
        assert!(reused.submit(bad).is_err());
        assert!(reused.submit(Step::empty()).is_err());
        let mut altered=states;
        altered[2][0]=0.5;
        let mut step=Step::empty();
        assert!(step.floating_hull_cell(&reused,altered,[Range::exact(0.1),Range::exact(0.05)],&mut b,&c).is_err());
    }
    #[test]
    fn observed_drive_is_separate_from_unphysical_advection_gain(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<19,1<<20);
        let config=json!({"energyVerification":{"schema":SCHEMA,"maximumAdvectionEnergyIncreasePerDensityPerSubstep":1e-8,
            "maximumCumulativeAdvectionEnergyIncreasePerDensity":1e-7}});
        let policy=Policy::read(&config,&[0.],8.,1.).unwrap().unwrap();
        let mut actual=policy.ledger();let mut step=Step::empty();
        step.cell(&actual,[[1.,1.,0.],[1.,1.,0.],[1.,0.5,0.],[1.,2.,0.]],0.,&mut b,&c).unwrap();
        actual.submit(step).unwrap();
        let outcome=actual.receipt();
        assert!(outcome["dragEnergyChangePerDensity"][1].as_f64().unwrap()<0.);
        assert!(outcome["driveEnergyChangePerDensity"][0].as_f64().unwrap()>0.);
        let mut created=policy.ledger();let mut step=Step::empty();
        step.cell(&created,[[1.,1.,0.],[1.,2.,0.],[1.,2.,0.],[1.,2.,0.]],0.,&mut b,&c).unwrap();
        assert!(created.submit(step).is_err());
    }
}
