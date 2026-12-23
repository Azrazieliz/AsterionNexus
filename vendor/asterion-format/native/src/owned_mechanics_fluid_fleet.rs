//! Concurrent submerged solids in one Eulerian liquid grid. Each freely
//! translating hull occupies a disjoint signed swept lane, has its own mass,
//! native exterior geometry and pressure/drag/recovery state, and sees the
//! same transported water. This is not a coupled overlapping-body solver
//! or a six-axis spatial pressure/vorticity model.
use super::*;
use particle::{cross,Plan,State};
use std::collections::BTreeSet;

const SOURCE:&str="asterion.native-reciprocal-immersed-fleet/1";
const PROOF:&str="asterion.independent-immersed-fleet-hydraulic-split/1";
const SCOPE:&str="disjoint swept native hull lanes; one shared liquid transport per substep; independent axial hull pressure and reciprocal drag";
fn records<'a>(v:&'a Value,program:&Value)->Result<&'a [Value]>{
    // Lifetime is tied only to this signed fleet record, not its policy.
    let p=&program["fluid"]["immersedParticlePolicy"];
    if v["schema"]!=SOURCE||v.as_object().is_none_or(|v|v.len()!=2)||p["allowConcurrentHydrostaticHulls"]!=true{
        return Err("E_SCOPE: explicit signed concurrent submerged-hull authority".into());
    }
    let rows=array(&v["hulls"])?;
    if rows.len()<2||rows.len()>size(&p["maximumConcurrentImmersedHulls"])?{
        return Err("E_LIMIT: actual concurrent native hull population outside signed grant".into());
    }
    Ok(rows)
}

pub(super) struct Resume<'a>{pub states:&'a Value,pub original_coordinates:&'a [Value]}
pub(super) struct Fleet<'a>{pub plans:Vec<Plan<'a>>}
impl<'a> Fleet<'a>{
    pub(super) fn read(input:&'a Value,program:&Value,axis:usize,bindings:&[Value],positions:&[f64],velocity:&[f64],
        resume:Option<Resume<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let channel=&input["channel"];let raw=&channel["immersedFleet"];
        if raw.is_null(){
            if resume.is_some(){return Err("E_BINDING: unauthored immersed fleet continuation".into());}
            return Ok(None);
        }
        let rows=records(raw,program)?;
        let head=resume.as_ref().map(|r|array(r.states)).transpose()?;
        if head.is_some_and(|v|v.len()!=rows.len())||input["periodic"]!=false||
            !channel["immersedParticle"].is_null()||!channel["movingBottomCoupling"].is_null()||
            channel["grid"].is_null()||!channel["grid"]["stationaryBaffles"].is_null(){
            return Err("E_SCOPE: exact concurrent free hulls need one unobstructed shared nonperiodic liquid domain".into());
        }
        let mut names=BTreeSet::new();let mut touched=BTreeSet::new();
        let water=channel["component"].as_str().ok_or("E_BINDING: actual original fleet liquid surface")?;
        let density=real(&rows[0]["liquidDensityKgPerCubicMetre"])?;
        for row in rows{
            b.charge(96,c)?;b.reserve(128)?;
            let id=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: original concurrent hull identity")?;
            let solid=&row["residentDisplacedSolid"];
            let route=&solid["reciprocalCrossColumn"];
            if id==water||!names.insert(id)||route["hydrostaticPressureRecovery"].is_null()||
                !solid["prescribedCrossColumn"].is_null()||!solid["prescribedYaw"].is_null()||
                !row["anchoredRotor"].is_null()||!row["adjacentWetSupport"].is_null()||real(&row["liquidDensityKgPerCubicMetre"])?!=density{
                return Err("E_BINDING: independent positively identified pressure-driven hulls in one liquid density".into());
            }
            for cell in array(&route["cells"])?{
                b.charge(24,c)?;b.reserve(64)?;
                if !touched.insert(size(cell)?){return Err("E_SCOPE: multiple hulls cannot claim overlapping swept pressure support".into());}
            }
        }
        for kind in ["vertices","triangles"]{
            for row in array(&input["collisionGeometry"][kind])?{
                b.charge(48,c)?;
                let id=row["source"]["component"].as_str().ok_or("E_BINDING: actual original fleet collision source")?;
                if id!=water&&!names.contains(id){return Err("E_SCOPE: submerged fleet clearance cannot ignore unrelated moving or fixed colliders".into());}
            }
        }
        b.reserve(bytes(rows.len(),4096)?)?;
        let mut plans=Vec::new();plans.try_reserve_exact(rows.len())?;
        for (i,row) in rows.iter().enumerate(){
            let recovered=if let (Some(resume),Some(states))=(&resume,head){
                let name=row["component"].as_str().ok_or("E_BINDING: actual recovered hull identity")?;
                let state=&states[i];
                if state["component"]!=name{return Err("E_BINDING: recovered hull state was moved to another original component".into());}
                Some(particle::Resume{name,state:State::read(&state["state"])?,original_coordinates:resume.original_coordinates})
            }else{None};
            plans.push(Plan::read_record(input,program,row,axis,bindings,positions,velocity,recovered,true,b,c)?);
        }
        Ok(Some(Self{plans}))
    }
    pub(super) fn owns(&self,id:&Value)->bool{self.plans.iter().any(|plan|id==plan.name)}
    pub(super) fn entry(&self)->Vec<State>{self.plans.iter().map(|p|p.entry).collect()}
    pub(super) fn locate(&mut self,grid:&Value,origin:[f64;2],spacing:[f64;2],axes:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
        for p in &mut self.plans{p.locate(grid,origin,spacing,axes,b,c)?;}
        Ok(())
    }
    pub(super) fn layout(&self,states:&[State],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if states.len()!=self.plans.len(){return Err("E_BINDING: complete actual concurrent hull phase roster".into());}
        b.reserve(bytes(states.len(),3072)?)?;b.charge(bytes(states.len(),128)?,c)?;
        Ok(Value::Array(self.plans.iter().zip(states).map(|(p,s)|json!({"component":p.name,"state":s.wire()})).collect()))
    }
    pub(super) fn project(&self,record:&Value,origin:bool,time:&Value,values:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let rows=if origin{None}else{Some(array(record)?)};
        if rows.is_some_and(|rows|rows.len()!=self.plans.len()){return Err("E_BINDING: actual renderer fleet state extent".into());}
        for (i,p) in self.plans.iter().enumerate(){
            let state=if let Some(row)=rows.map(|r|&r[i]){
                if row["component"]!=p.name{return Err("E_BINDING: native fleet surface projection was assigned to a different hull".into());}
                State::read(&row["state"])?
            }else{p.entry};
            p.project(state,time,values,b,c)?;
        }
        Ok(())
    }
    pub(super) fn clock_and_speeds(&self,duration:f64,b:&mut Budget,c:&AtomicBool)->Result<(f64,[f64;2])>{
        let mut dt=duration;let mut speed=[0f64;2];
        for p in &self.plans{
            b.charge(48,c)?;
            let route=p.cross.as_ref().ok_or("E_BINDING: actual immersed fleet pressure member")?;
            dt=dt.min(route.substep_bound(duration));speed[p.lane]=speed[p.lane].max(route.speed_limit());
        }
        Ok((dt,speed))
    }
    pub(super) fn half(&self,states:&mut [State],ledgers:&mut [cross::Ledger],water:&mut [[f64;4]],bed:&[f64],
        gravity:f64,dt:f64,reverse:bool,reconstruct_bed:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
        if states.len()!=self.plans.len()||ledgers.len()!=self.plans.len(){return Err("E_BINDING: actual bounded concurrent pressure/drag state".into());}
        let mut combined=if reconstruct_bed{
            b.reserve(bytes(bed.len(),8)?)?;b.charge(bytes(bed.len(),8)?,c)?;Some(bed.to_vec())
        }else{None};
        for ((p,state),ledger) in self.plans.iter().zip(states).zip(ledgers){
            // Distinct supports make body order immaterial here: no hull
            // reads another hull's stage-local kicks. Only the single
            // intervening Eulerian advance transports between supports.
            let previous=if !reverse&&p.has_drag(){p.cross_kick(*state,water,dt,false,ledger,b,c)?}else{*state};
            let (next,affected)=p.fleet_pressure_columns(previous,water,bed,gravity,Some(dt),ledger,b,c)?;
            if let Some(beds)=combined.as_mut(){
                p.cross.as_ref().ok_or("E_BINDING: original fleet member support")?.overlay(beds,&affected,b,c)?;
            }
            b.release(bytes(affected.len(),8)?);
            *state=if reverse&&p.has_drag(){p.cross_kick(next,water,dt,true,ledger,b,c)?}else{next};
        }
        Ok(combined)
    }
    pub(super) fn bed(&self,states:&[State],water:&[[f64;4]],original:&[f64],gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        if states.len()!=self.plans.len(){return Err("E_BINDING: complete original fleet at rendered phase".into());}
        b.reserve(bytes(original.len(),8)?)?;
        b.charge(bytes(original.len(),8)?,c)?;
        let mut combined=original.to_vec();
        for (p,state) in self.plans.iter().zip(states){
            let route=p.cross.as_ref().ok_or("E_BINDING: actual outstanding fleet member support")?;
            let (_,affected)=p.fleet_pressure_columns(*state,water,original,gravity,None,&mut cross::Ledger::new(),b,c)?;
            route.overlay(&mut combined,&affected,b,c)?;
            b.release(bytes(affected.len(),8)?);
        }
        Ok(combined)
    }
    pub(super) fn receipt(&self,ledgers:&[cross::Ledger],steps:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if ledgers.len()!=self.plans.len(){return Err("E_BINDING: original single shared fluid step with complete per-hull receipts".into());}
        b.reserve(bytes(self.plans.len(),24576)?)?;
        let mut hulls=Vec::new();hulls.try_reserve_exact(self.plans.len())?;
        for (p,&ledger) in self.plans.iter().zip(ledgers){
            b.charge(128,c)?;
            let route=p.cross.as_ref().ok_or("E_BINDING: original fleet member pressure record")?;
            let (impulse,energy)=cross::Cross::impulse_and_dissipation(ledger);
            let mut proof=json!({"component":p.name,"observedSubsteps":steps,"cell":p.cell,"worldAxis":p.world_axis,
                "residentDisplacedSolid":p.displacement_receipt()?,
                "relativeLawIndependentlyObserved":p.has_drag(),
                "bodyMomentumTransferNewtonSeconds":[impulse.low,impulse.high],"dissipatedExchangeEnergyJoules":[energy.low,energy.high]});
            proof[route.receipt_key()]=route.receipt(ledger);
            hulls.push(proof);
        }
        Ok(json!({"schema":PROOF,"scope":SCOPE,"hulls":hulls,"sharedTransportSubsteps":steps,
            "freeAxesPerHull":1,"wholeFluidHullHydrostaticMomentumClosed":false,"fluidDrivenTorqueResolved":false}))
    }
}
fn range(v:&Value)->Result<interval::Range>{
    let row=array(v)?;
    if row.len()!=2{return Err("E_BINDING: finite bounded concurrent hull interval".into());}
    let actual=interval::Range::interval(real(&row[0])?,real(&row[1])?);
    if !actual.defined{return Err("E_NUMERIC: valid concurrent hull interval".into());}
    Ok(actual)
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=PROOF||before["scope"]!=SCOPE||after["schema"]!=PROOF||after["scope"]!=SCOPE{
        return Err("E_BINDING: actual concurrent pressure authority changed across resumed windows".into());
    }
    let steps=size(&before["sharedTransportSubsteps"])?.checked_add(size(&after["sharedTransportSubsteps"])?)
        .ok_or("E_LIMIT: actual accumulated common fleet transport")?;
    let z=array(&after["hulls"])?;
    let a=before["hulls"].as_array_mut().filter(|v|v.len()==z.len()).ok_or("E_BINDING: exact previous and next hull roster")?;
    for (a,z) in a.iter_mut().zip(z){
        for key in ["component","cell","worldAxis","residentDisplacedSolid","relativeLawIndependentlyObserved"]{
            if a[key]!=z[key]{return Err("E_BINDING: retained original body mechanics authority changed during recovery".into());}
        }
        for key in ["bodyMomentumTransferNewtonSeconds","dissipatedExchangeEnergyJoules"]{
            let merged=range(&a[key])?.add(range(&z[key])?);
            if !merged.defined{return Err("E_NUMERIC: aggregate actual fleet body momentum or power interval".into());}
            a[key]=json!([merged.low,merged.high]);
        }
        cross::merge(&mut a["reciprocalCrossColumnExchange"],&z["reciprocalCrossColumnExchange"])?;
        a["observedSubsteps"]=json!(steps);
    }
    before["sharedTransportSubsteps"]=json!(steps);
    Ok(())
}
pub(super) fn bind(config:&Value,program:&Value,conservation:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let request=&config["immersedFleet"];let receipt=&conservation["immersedFleetExchange"];
    if request.is_null(){return if receipt.is_null(){Ok(())}else{Err("E_BINDING: unauthored concurrent hull pressure receipt".into())};}
    let rows=records(request,program)?;let proofs=array(&receipt["hulls"])?;
    if receipt["schema"]!=PROOF||receipt["scope"]!=SCOPE||receipt["wholeFluidHullHydrostaticMomentumClosed"]!=false||
        receipt["fluidDrivenTorqueResolved"]!=false||size(&receipt["freeAxesPerHull"])?!=1||
        size(&receipt["sharedTransportSubsteps"])?!=steps||proofs.len()!=rows.len(){
        return Err("E_BINDING: actual completed common liquid transport and concurrent hull receipts".into());
    }
    let initial=array(&conservation["actualCellBedLevelsMetres"])?;
    b.with_live_scope(|b|{
        let mut cells=BTreeSet::new();
        for (i,(row,proof)) in rows.iter().zip(proofs).enumerate(){
            b.charge(96,c)?;
            if row["component"]!=proof["component"]||row["cell"]!=proof["cell"]||row["worldAxis"]!=proof["worldAxis"]||
                size(&proof["observedSubsteps"])?!=steps||
                proof["reciprocalCrossColumnExchange"]["hydrostaticHorizontalRecoilResolved"]!=true{
                return Err("E_BINDING: actual independent original hull pressure receipts not complete".into());
            }
            for cell in array(&row["residentDisplacedSolid"]["reciprocalCrossColumn"]["cells"])?{
                let cell=size(cell)?;b.charge(28,c)?;b.reserve(64)?;
                if cell>=initial.len()||!cells.insert(cell){return Err("E_BINDING: original recovered pressure supports overlap or leave shared liquid grid".into());}
            }
            cross::bind_body(config,row,proof,conservation,steps,Some(i),b,c)?;
        }
        let confirm=|state:&Value,beds:&Value,b:&mut Budget|->Result<()>{
            let phase=array(state)?;let beds=array(beds)?;
            if phase.len()!=rows.len()||beds.len()!=initial.len(){return Err("E_BINDING: complete native fleet state and shared displaced bed".into());}
            for (p,row) in phase.iter().zip(rows){
                b.charge(42,c)?;
                if p["component"]!=row["component"]{return Err("E_BINDING: actual fleet endpoints changed ownership".into());}
                State::read(&p["state"])?;
            }
            for (i,(after,before)) in beds.iter().zip(initial).enumerate(){
                b.charge(36,c)?;
                if !cells.contains(&i)&&real(after)?!=real(before)?{return Err("E_BINDING: recovered fleet modified unauthored bed cell".into());}
            }
            Ok(())
        };
        confirm(&conservation["initialImmersedFleet"],&conservation["initialActualBedLevelsMetres"],b)?;
        for frame in array(&conservation["frames"])?{
            confirm(&frame["immersedFleet"],&frame["actualBedLevelsMetres"],b)?;
        }
        Ok(())
    })
}
