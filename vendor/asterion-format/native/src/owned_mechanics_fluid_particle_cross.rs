//! Cross-column motion of an independently proved fully submerged rigid
//! hull. Pressure and water transport retain exact moving occupancy.
//! A separate passive coupling exchanges actual liquid and solid axial
//! momentum without attributing unresolved hydrostatic reactions to drag.
use super::*;
use super::displacement::occupancy::{self,Column,WaterColumn};
use crate::native_geometry::Triangle;
#[path="owned_mechanics_fluid_particle_pressure.rs"]pub(in super::super) mod pressure;

pub(in super::super) struct Cross{
    cells:Vec<usize>,columns:Vec<Column>,world_axis:usize,vertical_axis:usize,speed:f64,volume_error:f64,
    dynamic:bool,hydrostatic:Option<pressure::Policy>,work_limit:f64,minimum_clearance:f64,area:f64,entry_bounds:[f64;2],upper_y:f64,lower_y:f64,
}
#[derive(Clone,Copy)]
pub(in super::super) struct Ledger{
    count:usize,work:Range,moved:Range,absolute:Range,
    kicks:usize,pairs:usize,water_impulse:Range,solid_impulse:Range,dissipation:Range,
    pressure_steps:usize,pressure_impulse:Range,pressure_work:Range,pressure_body_work:Range,
    absolute_pressure_residual:Range,maximum_pressure_impulse_residual:f64,maximum_exterior_impulse_residual:f64,
    spatial_pressure:pressure::Spatial,
}
impl Ledger{
    pub(in super::super) fn new()->Self{
        let zero=Range::exact(0.);
        Self{count:0,work:zero,moved:zero,absolute:zero,
            kicks:0,pairs:0,water_impulse:zero,solid_impulse:zero,dissipation:zero,
            pressure_steps:0,pressure_impulse:zero,pressure_work:zero,pressure_body_work:zero,
            absolute_pressure_residual:zero,maximum_pressure_impulse_residual:0.,maximum_exterior_impulse_residual:0.,
            spatial_pressure:pressure::Spatial::zero()}
    }
}
pub(in super::super) const LAW:&str="prescribed horizontal pressure-transport-pressure split, exact swept clipped occupancy, water mass unchanged by actuator";
pub(in super::super) const DRAG_LAW:&str="symmetric passive axial drag split weighted by exact original hull volume in each independent wet column";
const MODES:[ [&str;6];2]=[
    ["prescribedCrossColumn","prescribedCrossColumnExchange","asterion.native-prescribed-immersed-solid-cross-column/1",
        "asterion.native-cross-column-immersed-solid-exchange/1","speedMetresPerSecond","maximumCumulativeActuatorWorkJoules"],
    ["reciprocalCrossColumn","reciprocalCrossColumnExchange","asterion.native-reciprocal-immersed-solid-cross-column/1",
        "asterion.native-reciprocal-cross-column-immersed-solid-exchange/1","maximumSpeedMetresPerSecond","maximumUnresolvedPressureWorkJoules"]
];
impl Cross{
    pub(in super::super) fn read(record:&Value,policy:&Value,input:&Value,owner:&str,world_axis:usize,vertical:usize,
        min_clearance:f64,upper:[f64;3],lower:[f64;3],dynamic:bool,fleet:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let fields=MODES[usize::from(dynamic)];
        let permission=if dynamic{"allowReciprocalCrossColumn"}else{"allowPrescribedCrossColumn"};
        let speed_limit=if dynamic{"maximumReciprocalCrossColumnSpeedMetresPerSecond"}else{"maximumPrescribedCrossColumnSpeedMetresPerSecond"};
        let work_limit_key=if dynamic{"maximumReciprocalCrossColumnUnresolvedPressureWorkJoules"}else{"maximumCrossColumnCumulativeActuatorWorkJoules"};
        let hydrostatic=if dynamic{pressure::Policy::read(&record["hydrostaticPressureRecovery"],policy)?}else{None};
        if record["schema"]!=fields[2]||
            record.as_object().is_none_or(|v|v.len()!=5+usize::from(hydrostatic.is_some()))||policy[permission]!=true||
            !input["channel"]["grid"]["stationaryBaffles"].is_null(){
            return Err("E_SCOPE: original cross-column immersed solid requires unobstructed native hydraulic lanes".into());
        }
        let speed=real(&record[fields[4]])?;
        let volume_error=real(&record["maximumPartitionErrorCubicMetres"])?;
        let work_limit=real(&record[fields[5]])?;
        if speed==0.||dynamic&&speed<0.||speed.abs()>real(&policy[speed_limit])?
            ||volume_error<=0.||volume_error>real(&policy["maximumCrossColumnPartitionErrorCubicMetres"])?
            ||work_limit<=0.||work_limit>real(&policy[work_limit_key])?{
            return Err("E_SCOPE: finite original cross-column speed and independent volume/work tolerances".into());
        }
        let cells=array(&record["cells"])?;
        let maximum=size(&policy["maximumCrossColumnCells"])?;
        if cells.len()<2||cells.len()>maximum{return Err("E_LIMIT: actual enrolled cross-column lane extent".into());}
        b.reserve(bytes(cells.len(),160)?)?;
        let mut ids=Vec::with_capacity(cells.len());
        for v in cells{
            b.charge(20,c)?;
            let id=size(v)?;
            if ids.last().is_some_and(|p|*p>=id){return Err("E_BINDING: original contiguous cross-column lane order".into());}
            ids.push(id);
        }
        // Whole-fleet disjoint layout validates every authored collision
        // component once. Retain the single-owner obstruction rejection
        // for independent single-hull admission.
        if !fleet{
            let water=&input["channel"]["component"];
            for v in array(&input["collisionGeometry"]["vertices"])?{
                b.charge(14,c)?;
                let actual=&v["source"]["component"];
                if actual!=owner&&actual!=water{return Err("E_SCOPE: prescribed cross-column clearance cannot stand in for other native obstructing geometry".into());}
            }
        }
        Ok(Self{cells:ids,columns:Vec::new(),world_axis,vertical_axis:vertical,speed,volume_error,dynamic,hydrostatic,work_limit,minimum_clearance:min_clearance,
            area:0.,entry_bounds:[0.;2],upper_y:upper[vertical],lower_y:lower[vertical]})
    }
    pub(in super::super) fn bounds(&self)->[f64;2]{self.entry_bounds}
    pub(in super::super) fn dynamic(&self)->bool{self.dynamic}
    pub(in super::super) fn hydrostatic(&self)->bool{self.hydrostatic.is_some()}
    pub(in super::super) fn cells(&self)->&[usize]{&self.cells}
    pub(in super::super) fn speed_limit(&self)->f64{self.speed.abs()}
    pub(in super::super) fn check_state(&self,state:State)->Result<()>{
        if !state.displacement.is_finite()||!state.velocity.is_finite()||self.dynamic&&state.velocity.abs()>self.speed{
            return Err("E_EVIDENCE: actual transported rigid hull exceeds signed speed envelope".into());
        }
        Ok(())
    }
    pub(in super::super) fn drift(&self,state:State,seconds:f64)->Result<State>{
        if !self.dynamic||!seconds.is_finite()||seconds<=0.{
            return Err("E_CLOCK: signed reciprocal submerged hull drift".into());
        }
        let next=State{displacement:state.displacement+seconds*state.velocity,velocity:state.velocity};
        self.check_state(next)?;
        Ok(next)
    }

    pub(in super::super) fn locate(&mut self,cell:usize,origin:[f64;2],spacing:[f64;2],axes:[usize;2],extent:[usize;2],
        lower:[f64;3],upper:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let [cols,rows]=extent;
        if cols==0||self.cells.binary_search(&cell).is_err()||self.vertical_axis>=3||axes.contains(&self.vertical_axis){
            return Err("E_BINDING: original displaced solid home cell and upright axis in enrolled lane".into());
        }
        let lane=axes.iter().position(|x|*x==self.world_axis).ok_or("E_BINDING: original cross-column horizontal direction")?;
        for pair in self.cells.windows(2){
            b.charge(30,c)?;
            if pair[1]/cols>=rows||(if lane==0{pair[1]-pair[0]!=1||pair[0]/cols!=pair[1]/cols}else{pair[1]-pair[0]!=cols}){
                return Err("E_BINDING: original signed slab cells must make one exact contiguous world lane".into());
            }
        }
        self.columns.clear();
        let other=1-lane;
        for &id in &self.cells{
            b.charge(40,c)?;
            let index=[id%cols,id/cols];
            // Evaluate a shared face from its canonical half-index on
            // both sides; do not independently round center +/- dx/2.
            let extent=std::array::from_fn(|i|{
                let k=index[i] as f64;
                [origin[i]+(k-0.5)*spacing[i],origin[i]+(k+0.5)*spacing[i]]
            });
            if extent.iter().any(|r|!r[0].is_finite()||!r[1].is_finite()||r[0]>=r[1]){
                return Err("E_EVIDENCE: independently located nondegenerate cross-column world faces".into());
            }
            if extent[other][0]>=lower[axes[other]]||extent[other][1]<=upper[axes[other]]||
                self.columns.last().is_some_and(|p|p.extents[lane][1]!=extent[lane][0]){
                return Err("E_EVIDENCE: independently observed solid transverse clearance or exact lane interface".into());
            }
            self.columns.push(Column{axes,extents:extent});
        }
        let start=self.columns.first().ok_or("E_BINDING: authored cross-column source lane")?.extents[lane][0];
        let end=self.columns.last().ok_or("E_BINDING: authored cross-column destination lane")?.extents[lane][1];
        let e=Range::exact;
        self.entry_bounds=[e(start).sub(e(lower[self.world_axis])).high,e(end).sub(e(upper[self.world_axis])).low];
        self.area=spacing[0]*spacing[1];
        if self.entry_bounds[0]>=self.entry_bounds[1]||!self.area.is_finite()||self.area<=0.{
            return Err("E_EVIDENCE: physical cross-column rigid hull clearance".into());
        }
        Ok(())
    }
    pub(in super::super) fn substep_bound(&self,duration:f64)->f64{
        let Some(head)=self.columns.first()else{return 0.;};
        let Some(lane)=head.axes.iter().position(|&x|x==self.world_axis)else{return 0.;};
        let cell=head.extents[lane];
        let upper=self.hydrostatic.map_or(duration,|p|duration.min(2.*p.max_half_step));
        upper.min(0.25*(cell[1]-cell[0])/self.speed.abs())
    }
    pub(in super::super) fn state_at(&self,seconds:f64)->Result<State>{
        let displacement=seconds*self.speed;
        if self.dynamic||!seconds.is_finite()||seconds<0.||!displacement.is_finite(){return Err("E_CLOCK: original prescribed cross-column trajectory clock".into());}
        Ok(State{displacement,velocity:self.speed})
    }
    pub(in super::super) fn key_state(&self,when:&Value)->Result<State>{
        let t=crate::owned_mechanics::cycle::rational(when)?;
        self.state_at(t.numerator as f64/t.denominator as f64)
    }
    fn occupies(&self,source:&[Triangle],solid:Range,state:State,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        occupancy::partition_translated(source,&self.columns,solid,self.volume_error,
            Some((self.world_axis,state.displacement)),b,c)
    }
    pub(in super::super) fn pressure_split(&self,source:&[Triangle],solid:Range,previous:State,next:State,water:&[[f64;4]],bed:&[f64],
        density:f64,gravity:f64,head_error:f64,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let mut next_ledger=*ledger;
        let local=self.pressure_columns(source,solid,previous,next,water,bed,density,gravity,head_error,&mut next_ledger,b,c)?;
        let result=self.materialize(bed,&local,b,c)?;
        b.release(bytes(local.len(),8)?);
        *ledger=next_ledger;
        Ok(result)
    }
    pub(in super::super) fn overlay(&self,bed:&mut [f64],local:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if local.len()!=self.cells.len(){return Err("E_BINDING: exact enrolled submerged pressure column population".into());}
        for (&cell,&height) in self.cells.iter().zip(local){
            b.charge(16,c)?;
            *bed.get_mut(cell).ok_or("E_BINDING: actual submerged hydraulic overlay cell")?=height;
        }
        Ok(())
    }
    fn materialize(&self,bed:&[f64],local:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        b.reserve(bytes(bed.len(),8)?)?;b.charge(bytes(bed.len(),8)?,c)?;
        let mut field=bed.to_vec();
        self.overlay(&mut field,local,b,c)?;
        Ok(field)
    }
    pub(in super::super) fn pressure_columns(&self,source:&[Triangle],solid:Range,previous:State,next:State,water:&[[f64;4]],bed:&[f64],
        density:f64,gravity:f64,head_error:f64,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let path=Range::interval(previous.displacement.min(next.displacement),previous.displacement.max(next.displacement));
        self.observe_pressure(source,solid,previous,next,water,bed,density,gravity,head_error,path,None,ledger,b,c)
    }
    fn observe_pressure(&self,source:&[Triangle],solid:Range,previous:State,next:State,water:&[[f64;4]],bed:&[f64],
        density:f64,gravity:f64,head_error:f64,path:Range,pressure:Option<pressure::Observation>,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        self.check_state(previous)?;
        self.check_state(next)?;
        let (occupancy,updated)=b.with_live_scope(|b|{
            let e=Range::exact;
            if !path.defined||path.low<=self.entry_bounds[0]||path.high>=self.entry_bounds[1]
                ||(!self.dynamic&&(previous.velocity!=self.speed||next.velocity!=self.speed)){
                return Err("E_EVIDENCE: actual rigid trajectory can outrun its proved wet-column lane".into());
            }
            let before=self.occupies(source,solid,previous,b,c)?;
            let after=self.occupies(source,solid,next,b,c)?;
            b.reserve(bytes(self.cells.len(),100)?)?;
            let mut affected=Vec::with_capacity(self.cells.len());
            for (&cell,&column) in self.cells.iter().zip(&self.columns){
                b.charge(34,c)?;
                let q=water.get(cell).ok_or("E_BINDING: original actual actuator water column")?;
                let datum=*bed.get(cell).ok_or("E_BINDING: original actual actuator physical floor")?;
                let swept=occupancy::swept(source,column,self.world_axis,path,b,c)?;
                if swept.high>0.{
                    // The undisplaced water head is a conservative floor
                    // for the actual liquid free surface in every reached
                    // cell and for every t in this physical actuator sweep.
                    let head=e(datum).add(e(q[0])).sub(e(self.upper_y));
                    let floor=e(self.lower_y).sub(e(datum));
                    if !head.defined||head.low<self.minimum_clearance||!floor.defined||floor.low<=0.{
                        return Err("E_EVIDENCE: actual continuous displaced solid path does not clear original floors and free surfaces".into());
                    }
                }
                affected.push(WaterColumn{area:self.area,original_floor:datum,water_depth:q[0]});
            }
            let observe=occupancy::exchange(&before,&after,&affected,solid,density,gravity,self.volume_error,head_error,b,c)?;
            let mut updated=*ledger;
            updated.moved=updated.moved.add(observe.moved_volume);
            if let Some(pressure)=&pressure{
                let residual=observe.prescribed_work.add(pressure.body_work);
                if !residual.defined{return Err("E_EVIDENCE: independently observed native pressure plus hull work".into());}
                updated.pressure_steps=updated.pressure_steps.checked_add(1).ok_or("E_LIMIT: hydrostatic recoil half-step population")?;
                updated.pressure_impulse=updated.pressure_impulse.add(pressure.axial);
                updated.pressure_work=updated.pressure_work.add(observe.prescribed_work);
                updated.pressure_body_work=updated.pressure_body_work.add(pressure.body_work);
                updated.maximum_pressure_impulse_residual=updated.maximum_pressure_impulse_residual.max(pressure.axial_residual);
                updated.maximum_exterior_impulse_residual=updated.maximum_exterior_impulse_residual.max(pressure.exterior_residual);
                updated.spatial_pressure=updated.spatial_pressure.add(pressure.spatial);
                updated.work=updated.work.add(residual);
                let error=e(residual.high.abs().max(residual.low.abs()));
                updated.absolute=updated.absolute.add(error);
                updated.absolute_pressure_residual=updated.absolute_pressure_residual.add(error);
            }else{
                // An unchanged exact phase projection is not a physical
                // half-step, and must not be used to fake a recoil receipt.
                updated.work=updated.work.add(observe.prescribed_work);
                updated.absolute=updated.absolute.add(e(observe.prescribed_work.high.abs().max(observe.prescribed_work.low.abs())));
            }
            updated.count=updated.count.checked_add(1).ok_or("E_LIMIT: actual counted solid actuator pressure half steps")?;
            if !updated.work.defined||!updated.moved.defined||!updated.absolute.defined||updated.absolute.high>self.work_limit
                ||!updated.pressure_impulse.defined||!updated.pressure_work.defined||!updated.pressure_body_work.defined
                ||!updated.absolute_pressure_residual.defined||!updated.spatial_pressure.defined(){
                return Err("E_EVIDENCE: cumulative submerged-solid pressure work grant exceeded".into());
            }
            Ok::<_,Box<dyn std::error::Error>>((observe.represented_after,updated))
        })?;
        b.reserve(bytes(occupancy.len(),8)?)?;
        *ledger=updated;
        Ok(occupancy)
    }
    pub(in super::super) fn initial_beds(&self,source:&[Triangle],solid:Range,state:State,water:&[[f64;4]],bed:&[f64],density:f64,
        gravity:f64,head_error:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        self.pressure_split(source,solid,state,state,water,bed,density,gravity,head_error,&mut Ledger::new(),b,c)
    }
    pub(in super::super) fn kick(&self,source:&[Triangle],solid:Range,state:State,water:&mut [[f64;4]],axis:usize,
        physical:[f64;5],dt:f64,reverse:bool,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<State>{
        if !self.dynamic||!dt.is_finite()||dt<=0.||![1,3].contains(&axis){
            return Err("E_SCOPE: actual passive submerged-hull half-kick".into());
        }
        self.check_state(state)?;
        b.with_live_scope(|b|{
            let occupied=self.occupies(source,solid,state,b,c)?;
            kick_columns(&self.cells,&occupied,solid,state,water,axis,physical,self.area,self.speed,dt,reverse,false,ledger,b,c)
        })
    }
    pub(in super::super) fn impulse_and_dissipation(l:Ledger)->(Range,Range){(l.solid_impulse.add(l.pressure_impulse),l.dissipation)}
    pub(in super::super) fn receipt_key(&self)->&'static str{MODES[usize::from(self.dynamic)][1]}
    pub(in super::super) fn receipt(&self,l:Ledger)->Value{
        let interval=|v:Range|[v.low,v.high];
        if self.dynamic{
            let mut receipt=json!({"schema":MODES[1][3],"law":DRAG_LAW,"originalCoveredCells":self.cells,
                "maximumSpeedMetresPerSecond":self.speed,"maximumPartitionErrorCubicMetres":self.volume_error,
                "maximumUnresolvedPressureWorkJoules":self.work_limit,
                "unresolvedHydraulicPressureWorkJoules":interval(l.work),"absoluteUnresolvedPressureWorkJoules":interval(l.absolute),
                "movedSolidVolumeCubicMetres":interval(l.moved),"observedPressureHalfSteps":l.count,
                "observedDragHalfSteps":l.kicks,"observedOccupiedDragPairs":l.pairs,
                "liquidDragImpulseNewtonSeconds":interval(l.water_impulse),"hullDragImpulseNewtonSeconds":interval(l.solid_impulse),
                "observedDragEnergyLossJoules":interval(l.dissipation),
                "hydrostaticHorizontalRecoilResolved":self.hydrostatic.is_some(),"fluidDrivenTorqueResolved":false});
            if let Some(policy)=self.hydrostatic{
                receipt["hydrostaticRecoil"]=json!({"law":pressure::LAW,"observedHalfSteps":l.pressure_steps,
                    "maximumHalfStepSeconds":policy.max_half_step,"maximumImpulseResidualNewtonSeconds":policy.impulse_error,
                    "maximumObservedImpulseResidualNewtonSeconds":l.maximum_pressure_impulse_residual,
                    "maximumIndependentExteriorImpulseResidualNewtonSeconds":l.maximum_exterior_impulse_residual,
                    "pressureVerifier":"oriented clipped original wet faces; excludes newly created column caps",
                    "opposingColumnPotentialWorkJoules":interval(l.pressure_work),"hullPressureKineticWorkJoules":interval(l.pressure_body_work),
                    "hullPressureImpulseNewtonSeconds":interval(l.pressure_impulse),
                    "absoluteUnbalancedPressureWorkJoules":interval(l.absolute_pressure_residual),
                    "spatialPressureImpulse":l.spatial_pressure.receipt(self.vertical_axis,self.world_axis),
                    "separateFluidVelocityPressureKick":false});
            }
            receipt
        }else{
            json!({"schema":MODES[0][3],"law":LAW,
                "originalCoveredCells":self.cells,"prescribedSpeedMetresPerSecond":self.speed,
                "maximumPartitionErrorCubicMetres":self.volume_error,"maximumCumulativeActuatorWorkJoules":self.work_limit,
                "physicalActuatorWorkJoules":interval(l.work),"absoluteActuatorWorkJoules":interval(l.absolute),
                "movedSolidVolumeCubicMetres":interval(l.moved),"observedPressureHalfSteps":l.count,
                "fluidDrivenTorqueOrReciprocalForceOnActuator":false})
        }
    }
}
pub(in super::super) fn kick_columns(cells:&[usize],occupied:&[Range],solid:Range,state:State,water:&mut [[f64;4]],axis:usize,
    physical:[f64;5],area:f64,maximum_speed:f64,dt:f64,reverse:bool,allow_zero_lower:bool,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<State>{
    if cells.len()!=occupied.len()||!dt.is_finite()||dt<=0.||![1,3].contains(&axis){
        return Err("E_BINDING: complete actual occupied drag support and finite native clock".into());
    }
    b.with_live_scope(|b|{
            let [mass,density,drag,maximum_momentum,maximum_energy]=physical;
            let mut observed=*ledger;
            let mut next=state;
            b.reserve(bytes(occupied.len(),std::mem::size_of::<(usize,f64)>())?)?;
            let mut changes=Vec::with_capacity(occupied.len());
            for k in 0..occupied.len(){
                b.charge(390,c)?;
                let k=if reverse{occupied.len()-1-k}else{k};
                let volume=occupied[k];
                if volume.high==0.{continue;}
                let w=volume.div(solid);
                if !w.defined||w.high<=0.||!allow_zero_lower&&w.low<=0.{
                    return Err("E_EVIDENCE: unresolved positive original hull volume for reciprocal drag".into());
                }
                let w=if allow_zero_lower{Range::interval(w.low.max(0.),w.high)}else{w};
                let cell=cells[k];
                let row=water.get(cell).ok_or("E_BINDING: original occupied wet column")?;
                let depth=row[0];
                if depth<=0.{return Err("E_EVIDENCE: original occupied column has no liquid mass for passive drag".into());}
                let scale=density*area;
                let fluid_mass=scale*depth;
                let fraction=w.low+0.5*(w.high-w.low);
                let reduced=fluid_mass*(mass/(mass+fluid_mass));
                let rate=drag*fraction*(1./mass+1./fluid_mass);
                let before_speed=next.velocity;
                let q=row[axis];
                let u=q/depth;
                let attenuation= -libm::expm1(-rate*dt);
                let impulse=reduced*(u-before_speed)*attenuation;
                let after_q=q-impulse/scale;
                let after_speed=before_speed+impulse/mass;
                if ![scale,reduced,fluid_mass,rate,u,after_q,after_speed].iter().all(|v|v.is_finite())||
                    scale<=0.||fluid_mass<=0.||rate<=0.||after_speed.abs()>maximum_speed{
                    return Err("E_EVIDENCE: finite actual passive exchange within original hull speed authority".into());
                }
                // Independent directed observer uses exact clipped-volume
                // enclosure, stored discharge and original liquid/body mass.
                // Neither the producer's attenuation nor impulse is trusted.
                let e=Range::exact;
                let scale=e(density).mul(e(area));let m=scale.mul(e(depth));
                let native_rate=e(drag).mul(w).mul(e(1.).div(e(mass)).add(e(1.).div(m)));
                let decay=interval::exp_range(native_rate.mul(e(dt)).neg(),b,c)?;
                let u0=e(q).div(e(depth));let u1=e(after_q).div(e(depth));
                let v0=e(before_speed);let v1=e(after_speed);
                let momentum_water=scale.mul(e(after_q).sub(e(q)));
                let momentum_body=e(mass).mul(v1.sub(v0));
                let net=momentum_water.add(momentum_body);
                let law=m.mul(u1.sub(v1).sub(u0.sub(v0).mul(decay)));
                let kinetic=|u:Range,v:Range|e(0.5).mul(m.mul(u.square()).add(e(mass).mul(v.square())));
                let energy=kinetic(u0,v0).sub(kinetic(u1,v1));
                let min_mass=m.mul(e(mass).div(m.add(e(mass))));
                let predicted=e(0.5).mul(min_mass).mul(u0.sub(v0).square()).mul(e(1.).sub(decay.square()));
                let energy_defect=energy.sub(predicted);
                let within=|r:Range,eps:f64|r.defined&&r.low>= -eps&&r.high<=eps;
                if !within(net,maximum_momentum)||!within(law,maximum_momentum)||
                    !within(energy_defect,maximum_energy)||!energy.defined||energy.low< -maximum_energy{
                    return Err("E_EVIDENCE: independent submerged hull drag impulse, relaxation or energy bound exceeded".into());
                }
                observed.water_impulse=observed.water_impulse.add(momentum_water);
                observed.solid_impulse=observed.solid_impulse.add(momentum_body);
                observed.dissipation=observed.dissipation.add(energy);
                changes.push((cell,after_q));
                next.velocity=after_speed;
            }
            if changes.is_empty()||[observed.water_impulse,observed.solid_impulse,observed.dissipation].iter().any(|r|!r.defined){
                return Err("E_EVIDENCE: independently observed finite original wet-hull support and cumulative exchange".into());
            }
            observed.kicks=observed.kicks.checked_add(1).ok_or("E_LIMIT: actual hull kick population")?;
            observed.pairs=observed.pairs.checked_add(changes.len()).ok_or("E_LIMIT: actual solid-fluid pairs")?;
            b.charge(bytes(changes.len(),16)?,c)?;
            // Each admitted world column is distinct. Expose all
            // independently verified discharges together, or none.
            for (cell,q) in changes{water[cell][axis]=q;}
            *ledger=observed;
            Ok(next)
    })
}
pub(in super::super) fn drag_receipt(ledger:Ledger)->(usize,usize,Range,Range,Range){
    (ledger.kicks,ledger.pairs,ledger.water_impulse,ledger.solid_impulse,ledger.dissipation)
}
fn read_interval(row:&Value)->Result<Range>{
    let row=array(row)?;
    if row.len()!=2{return Err("E_BINDING: exact independent hull exchange interval width".into());}
    let v=Range::interval(real(&row[0])?,real(&row[1])?);
    if !v.defined{return Err("E_BINDING: finite ordered independent hull exchange interval".into());}
    Ok(v)
}
const PRESCRIBED_WORK:[&str;2]=["physicalActuatorWorkJoules","absoluteActuatorWorkJoules"];
const RECIPROCAL_WORK:[&str;2]=["unresolvedHydraulicPressureWorkJoules","absoluteUnresolvedPressureWorkJoules"];
const KICK_RESULTS:[&str;3]=["liquidDragImpulseNewtonSeconds","hullDragImpulseNewtonSeconds","observedDragEnergyLossJoules"];
pub(in super::super) fn bind(config:&Value,conservation:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let particle=&config["immersedParticle"];
    let proof=&conservation["immersedParticleExchange"];
    bind_body(config,particle,proof,conservation,steps,None,b,c)
}
pub(in super::super) fn bind_body(config:&Value,particle:&Value,proof:&Value,conservation:&Value,steps:usize,
    fleet:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original=&particle["residentDisplacedSolid"];
    let dynamic=!original[MODES[1][0]].is_null();
    let mode=MODES[usize::from(dynamic)];
    if !proof[MODES[usize::from(!dynamic)][1]].is_null(){
        return Err("E_BINDING: actual native cross-column evidence has no original source authority".into());
    }
    let source=&original[mode[0]];
    let receipt=&proof[mode[1]];
    if source.is_null() {
        if !receipt.is_null(){return Err("E_BINDING: cross-column evidence has no authored authority".into());}
        return Ok(());
    }
    let count=steps.checked_mul(2).ok_or("E_LIMIT: actual independent pressure half-step population")?;
    let limit=real(&source[mode[5]])?;
    let speed_key=if dynamic{"maximumSpeedMetresPerSecond"}else{"prescribedSpeedMetresPerSecond"};
    let speed=real(&source[mode[4]])?;
    if receipt["schema"]!=mode[3]||receipt["law"]!=(if dynamic{DRAG_LAW}else{LAW})
        ||receipt["originalCoveredCells"]!=source["cells"]||real(&receipt[speed_key])?!=speed
        ||real(&receipt["maximumPartitionErrorCubicMetres"])?!=real(&source["maximumPartitionErrorCubicMetres"])?
        ||real(&receipt[mode[5]])?!=limit||size(&receipt["observedPressureHalfSteps"])?!=count{
        return Err("E_BINDING: actual original cross-column authority and independent half-step population".into());
    }
    if dynamic{
        let source_pressure=&source["hydrostaticPressureRecovery"];
        let pressure=!source_pressure.is_null();
        let has_drag=real(&particle["dragKgPerSecond"])?>0.;
        let kicks=if has_drag{count}else{0};
        let pairs=size(&receipt["observedOccupiedDragPairs"])?;
        let maximum=kicks.checked_mul(array(&source["cells"])?.len()).ok_or("E_LIMIT: admitted hull pair observations")?;
        if receipt["hydrostaticHorizontalRecoilResolved"]!=pressure||receipt["fluidDrivenTorqueResolved"]!=false
            ||proof["relativeLawIndependentlyObserved"]!=has_drag||size(&receipt["observedDragHalfSteps"])?!=kicks
            ||pairs<kicks||pairs>maximum||receipt[KICK_RESULTS[2]]!=proof["dissipatedExchangeEnergyJoules"]{
            return Err("E_BINDING: reciprocal hull pressure boundary and actual paired drag observations".into());
        }
        let e=Range::exact;
        let recovery=&receipt["hydrostaticRecoil"];
        let hydro=if pressure{
            if recovery["law"]!=pressure::LAW||size(&recovery["observedHalfSteps"])?!=count
                ||recovery["separateFluidVelocityPressureKick"]!=false
                ||recovery["pressureVerifier"]!="oriented clipped original wet faces; excludes newly created column caps"
                ||real(&recovery["maximumHalfStepSeconds"])?!=real(&source_pressure["maximumHalfStepSeconds"])?
                ||real(&recovery["maximumImpulseResidualNewtonSeconds"])?!=real(&source_pressure["maximumImpulseResidualNewtonSeconds"])?{
                return Err("E_BINDING: original independently admitted pressure and pressure half-step scope".into());
            }
            let residual=real(&recovery["maximumObservedImpulseResidualNewtonSeconds"])?;
            let independent=real(&recovery["maximumIndependentExteriorImpulseResidualNewtonSeconds"])?;
            let momentum_limit=real(&source_pressure["maximumImpulseResidualNewtonSeconds"])?;
            let column=read_interval(&recovery["opposingColumnPotentialWorkJoules"])?;
            let body=read_interval(&recovery["hullPressureKineticWorkJoules"])?;
            let unbalanced=read_interval(&recovery["absoluteUnbalancedPressureWorkJoules"])?;
            let combined=column.add(body);
            if residual<0.||residual>momentum_limit||independent<0.||independent>momentum_limit||unbalanced.low<0.||unbalanced.high>limit||
                !combined.defined||combined.low>unbalanced.high||combined.high< -unbalanced.high{
                return Err("E_EVIDENCE: total unresolved pressure recoil work or observed impulse grant exceeded".into());
            }
            let axial=read_interval(&recovery["hullPressureImpulseNewtonSeconds"])?;
            pressure::bind_spatial(&recovery["spatialPressureImpulse"],size(&config["verticalAxis"])?,
                size(&particle["worldAxis"])?,count,momentum_limit,axial)?;
            axial
        }else{
            if !recovery.is_null(){return Err("E_BINDING: no original source for claimed hydrostatic recoil".into());}
            e(0.)
        };
        let initial=fleet.map_or(&conservation["initialImmersedParticle"],|i|&conservation["initialImmersedFleet"][i]["state"]);
        let entry=State::read(initial)?;
        let frames=array(&conservation["frames"])?;
        let last=frames.last().ok_or("E_BINDING: actual terminal hull key")?;
        let terminal=fleet.map_or(&last["immersedParticle"],|i|&last["immersedFleet"][i]["state"]);
        let end=State::read(terminal)?;
        let endpoint=e(real(&particle["massKg"])?).mul(e(end.velocity).sub(e(entry.velocity)));
        let drag=read_interval(&receipt[KICK_RESULTS[1]])?;
        let _water=read_interval(&receipt[KICK_RESULTS[0]])?;
        let _energy=read_interval(&receipt[KICK_RESULTS[2]])?;
        let separated=drag.add(hydro);
        let body=read_interval(&proof["bodyMomentumTransferNewtonSeconds"])?;
        let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
        if !overlaps(endpoint,separated)||!overlaps(endpoint,body)||!overlaps(body,separated)||entry.velocity.abs()>speed{
            return Err("E_EVIDENCE: independent drag and pressure contributions must account for actual hull momentum change".into());
        }
    }else if receipt["fluidDrivenTorqueOrReciprocalForceOnActuator"]!=false{
        return Err("E_BINDING: authored actuator does not acquire reciprocal dynamics".into());
    }
    let [work,absolute]=if dynamic{RECIPROCAL_WORK}else{PRESCRIBED_WORK};
    let _=read_interval(&receipt[work])?;
    let absolute=read_interval(&receipt[absolute])?;
    let moved=read_interval(&receipt["movedSolidVolumeCubicMetres"])?;
    if absolute.low<0.||absolute.high>limit||moved.low<0.{
        return Err("E_EVIDENCE: actual immersed-solid unresolved/actuator work or displaced volume exceeds original grant".into());
    }
    let cells=array(&source["cells"])?;
    let base=array(&conservation["actualCellBedLevelsMetres"])?;
    let water_rows=size(&config["grid"]["rows"])?;
    let dx=real(&config["cellLengthMetres"])?;
    let dz=real(&config["channelWidthMetres"])?/water_rows as f64;
    let area=Range::exact(dx).mul(Range::exact(dz));
    let solid=array(&proof["residentDisplacedSolid"]["actualSolidVolumeCubicMetres"])?;
    if !area.defined||area.low<=0.||solid.len()!=2{return Err("E_BINDING: actual native cross-column original occupied-volume authority".into());}
    let solid=Range::interval(real(&solid[0])?,real(&solid[1])?);
    let allowed=Range::exact(real(&source["maximumPartitionErrorCubicMetres"])?).add(area.mul(Range::exact(
        real(&particle["residentDisplacedSolid"]["maximumEquivalentBedErrorMetres"])?))
        .mul(Range::exact(cells.len() as f64)));
    b.with_live_scope(|b|{
        b.reserve(bytes(cells.len(),64)?)?;
        let mut covered=std::collections::BTreeSet::new();
        for cell in cells{
            b.charge(20,c)?;
            if !covered.insert(size(cell)?)||size(cell)?>=base.len(){return Err("E_BINDING: actual preserved actuator lane cells".into());}
        }
        let check=|levels:&Value,b:&mut Budget|->Result<()>{
            let levels=array(levels)?;
            if levels.len()!=base.len(){return Err("E_BINDING: retained original and displaced bed field extent".into());}
            let mut accumulated=Range::exact(0.);
            for (i,(before,after)) in base.iter().zip(levels).enumerate(){
                b.charge(28,c)?;
                let (before,after)=(real(before)?,real(after)?);
                if covered.contains(&i){
                    if after<before{return Err("E_BINDING: actual displaced hull cannot lower original physical bed".into());}
                    accumulated=accumulated.add(Range::exact(after).sub(Range::exact(before)).mul(area));
                }else if fleet.is_none()&&after!=before{
                    return Err("E_BINDING: retained actuator column pressures claim unoccupied original physical cells".into());
                }
            }
            let residual=accumulated.sub(solid);
            if !allowed.defined||!residual.defined||residual.low< -allowed.low||residual.high>allowed.low{
                return Err("E_EVIDENCE: retained actuator equivalent beds do not conserve actual solid volume".into());
            }
            Ok(())
        };
        check(&conservation["initialActualBedLevelsMetres"],b)?;
        for row in array(&conservation["frames"])?{
            let clock=crate::owned_mechanics::cycle::rational(&row["time"])?;
            let wanted=speed*(clock.numerator as f64/clock.denominator as f64);
            let state=fleet.map_or(&row["immersedParticle"],|i|&row["immersedFleet"][i]["state"]);
            let actual=State::read(state)?;
            let invalid=if dynamic{actual.velocity.abs()>speed}else{actual.velocity!=speed||actual.displacement!=wanted};
            if invalid{
                return Err("E_BINDING: retained hull pose violates original motion authority".into());
            }
            check(&row["actualBedLevelsMetres"],b)?;
        }
        Ok(())
    })
}

pub(in super::super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    let dynamic=before["schema"]==MODES[1][3];
    let mode=MODES[usize::from(dynamic)];
    let immutable=if dynamic{
        ["maximumSpeedMetresPerSecond","hydrostaticHorizontalRecoilResolved","fluidDrivenTorqueResolved"]
    }else{["prescribedSpeedMetresPerSecond","fluidDrivenTorqueOrReciprocalForceOnActuator","schema"]};
    for field in ["schema","law","originalCoveredCells","maximumPartitionErrorCubicMetres",mode[5]].into_iter().chain(immutable){
        if before[field]!=after[field]{return Err("E_BINDING: immutable authored cross-column immersed solid authority changed".into());}
    }
    let fields=["observedPressureHalfSteps","observedDragHalfSteps","observedOccupiedDragPairs"];
    for field in &fields[..if dynamic{3}else{1}]{
        let key=*field;
        let count=size(&before[key])?.checked_add(size(&after[key])?)
            .ok_or("E_LIMIT: total actual authored solid pressure and drag observations")?;
        before[key]=json!(count);
    }
    let [work,absolute]=if dynamic{RECIPROCAL_WORK}else{PRESCRIBED_WORK};
    let exchange=[work,absolute,"movedSolidVolumeCubicMetres",KICK_RESULTS[0],KICK_RESULTS[1],KICK_RESULTS[2]];
    for &key in &exchange[..if dynamic{6}else{3}]{
        let merged=read_interval(&before[key])?.add(read_interval(&after[key])?);
        if !merged.defined||key==absolute&&merged.high>real(&before[mode[5]])?{
            return Err("E_EVIDENCE: actual cross-column absolute pressure work exceeds original authority".into());
        }
        before[key]=json!([merged.low,merged.high]);
    }
    if dynamic{
        let a=&mut before["hydrostaticRecoil"];
        let z=&after["hydrostaticRecoil"];
        if !a.is_null()||!z.is_null(){
            for field in ["law","maximumHalfStepSeconds","maximumImpulseResidualNewtonSeconds","separateFluidVelocityPressureKick","pressureVerifier"]{
                if a[field]!=z[field]{return Err("E_BINDING: immutable authored submerged pressure authority changed".into());}
            }
            a["observedHalfSteps"]=json!(size(&a["observedHalfSteps"])?.checked_add(size(&z["observedHalfSteps"])?)
                .ok_or("E_LIMIT: retained total hydrostatic recoil steps")?);
            for field in ["maximumObservedImpulseResidualNewtonSeconds","maximumIndependentExteriorImpulseResidualNewtonSeconds"]{
                a[field]=json!(real(&a[field])?.max(real(&z[field])?));
            }
            pressure::merge_spatial(&mut a["spatialPressureImpulse"],&z["spatialPressureImpulse"])?;
            for field in ["opposingColumnPotentialWorkJoules","hullPressureKineticWorkJoules","hullPressureImpulseNewtonSeconds",
                "absoluteUnbalancedPressureWorkJoules"]{
                let merged=read_interval(&a[field])?.add(read_interval(&z[field])?);
                if !merged.defined{return Err("E_EVIDENCE: retained total hydrostatic recoil work or impulse".into());}
                a[field]=json!([merged.low,merged.high]);
            }
        }
    }
    Ok(())
}


#[cfg(test)]
mod reciprocal_fixture{
    use super::*;
    #[test]
    fn nondyadic_native_spacing_gives_both_cells_one_shared_face(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let mut route=Cross{dynamic:true,hydrostatic:None,cells:vec![1,2],columns:Vec::new(),world_axis:0,vertical_axis:1,speed:5.,
            volume_error:1e-10,work_limit:1.,minimum_clearance:0.1,area:0.,entry_bounds:[0.;2],upper_y:1.,lower_y:0.};
        route.locate(1,[0.,0.],[0.1,1.],[0,2],[4,2],[0.09,0.,0.],[0.11,1.,0.1],&mut b,&c).unwrap();
        assert_eq!(route.columns[0].extents[0][1].to_bits(),route.columns[1].extents[0][0].to_bits());
    }

    #[test]
    fn exact_clipped_tetra_weights_drive_and_recoil_against_two_opposed_wet_columns(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let solid=Range::interval(1./6.-1e-14,1./6.+1e-14);
        let route=Cross{dynamic:true,hydrostatic:None,cells:vec![0,1],columns:vec![
                Column{axes:[0,2],extents:[[-0.5,0.5],[-0.5,1.5]]},
                Column{axes:[0,2],extents:[[0.5,1.5],[-0.5,1.5]]}],
            world_axis:0,vertical_axis:1,speed:5.,volume_error:1e-10,work_limit:1.,minimum_clearance:0.1,
            area:2.,entry_bounds:[-0.5,0.5],upper_y:1.,lower_y:0.};
        let initial=State{velocity:0.,displacement:0.};
        let mut water=[[1.,1.,0.25,0.], [1.,-0.5,0.5,0.]];
        let mut ledger=Ledger::new();
        let recovered=route.kick(&original,solid,initial,&mut water,1,[1.,1.,1.,1e-9,1e-9],0.125,false,&mut ledger,&mut b,&c).unwrap();
        // True tetra volumes are 7/8 and 1/8. Fluid masses are
        // independently 2 kg each, the body 1 kg, so the two
        // closed-form relaxations have analytic rate 3/2*weight.
        let k0= -libm::expm1(-1.5*(7./8.)*0.125);
        let k1= -libm::expm1(-1.5*(1./8.)*0.125);
        let v0=(2./3.)*k0;
        let v1=v0+(2./3.)*(-0.5-v0)*k1;
        assert!(v1>0.&&(recovered.velocity-v1).abs()<1e-11);
        assert!(water[0][1]<1.&&water[1][1]> -0.5);
        assert_eq!([water[0][0],water[1][0],water[0][2],water[1][2]],[1.,1.,0.25,0.5]);
        assert!(((water[0][1]+water[1][1]-0.5)*2.+recovered.velocity).abs()<1e-11);
        assert!(ledger.dissipation.low>0.&&ledger.pairs==2&&ledger.kicks==1);
        let dry_original=[[1.,1.,0.,0.],[0.;4]];
        let mut dry=dry_original;
        let mut rejected=Ledger::new();
        assert!(route.kick(&original,solid,initial,&mut dry,1,[1.,1.,1.,1e-9,1e-9],0.125,false,&mut rejected,&mut b,&c).is_err());
        assert_eq!(dry,dry_original);
        assert!(rejected.kicks==0&&rejected.pairs==0);
    }
}
