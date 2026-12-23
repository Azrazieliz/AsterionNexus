//! Recoil for the fully submerged, one-axis native hydraulic lane.
//! Across each shared column face, hydrostatic force is the occupied exact
//! section area multiplied by the difference of the two reconstructed
//! heads. The common vertical pressure moment cancels for a submerged
//! section. Column potential work is observed from re-clipped END poses,
//! independently of the midpoint impulse producer.
use super::*;

pub(super) const LAW:&str="implicit midpoint axial force from original exact submerged section and opposing column heads; separate endpoint potential work";
#[derive(Clone,Copy)]
pub(in super::super::super) struct Policy{
    pub impulse_error:f64,
    pub max_half_step:f64,
    pub iterations:usize,
}
impl Policy{
    pub(in super::super::super) fn read(record:&Value,authority:&Value)->Result<Option<Self>>{
        if record.is_null(){return Ok(None);}
        let impulse_error=real(&record["maximumImpulseResidualNewtonSeconds"])?;
        let max_half_step=real(&record["maximumHalfStepSeconds"])?;
        let iterations=size(&record["maximumIterations"])?;
        if record["schema"]!="asterion.native-reciprocal-immersed-solid-pressure/1"||
            record.as_object().is_none_or(|v|v.len()!=4)||authority["allowReciprocalCrossColumnHydrostatic"]!=true||
            impulse_error<=0.||impulse_error>real(&authority["maximumReciprocalCrossColumnPressureImpulseResidualNewtonSeconds"])?||
            max_half_step<=0.||max_half_step>real(&authority["maximumReciprocalCrossColumnPressureHalfStepSeconds"])?||
            iterations==0||iterations>size(&authority["maximumReciprocalCrossColumnPressureIterations"])?{
            return Err("E_SCOPE: signed native submerged pressure step and independent impulse grant".into());
        }
        Ok(Some(Self{impulse_error,max_half_step,iterations}))
    }
}

const WRENCH_SCHEMA:&str="asterion.original-submerged-hull-spatial-pressure-impulse/1";
#[derive(Clone,Copy)]
pub(super) struct Spatial{
    pub impulse:occupancy::Wrench,pub expected_buoyancy:Range,pub nonaxial_residual:f64,
}
impl Spatial{
    pub(super) fn zero()->Self{Self{impulse:occupancy::Wrench::zero(),expected_buoyancy:Range::exact(0.),nonaxial_residual:0.}}
    pub(super) fn add(self,row:Self)->Self{Self{impulse:self.impulse.add(row.impulse),
        expected_buoyancy:self.expected_buoyancy.add(row.expected_buoyancy),nonaxial_residual:self.nonaxial_residual.max(row.nonaxial_residual)}}
    pub(super) fn defined(self)->bool{self.impulse.defined()&&self.expected_buoyancy.defined&&self.nonaxial_residual.is_finite()}
    pub(super) fn receipt(self,vertical:usize,axial:usize)->Value{
        let row=|v:Range|[v.low,v.high];
        json!({"schema":WRENCH_SCHEMA,"axialWorldAxis":axial,"verticalWorldAxis":vertical,
            "fixedWorldOriginMetres":[0.,0.,0.],
            "forceImpulseNewtonSeconds":self.impulse.force.map(row),
            "angularImpulseAboutOriginNewtonMetreSeconds":self.impulse.moment.map(row),
            "originalDisplacedVolumeBuoyancyImpulseNewtonSeconds":row(self.expected_buoyancy),
            "maximumIndependentNonAxialImpulseResidualNewtonSeconds":self.nonaxial_residual,
            "angularResponseApplied":false})
    }
}
pub(super) struct Observation{
    pub axial:Range,pub body_work:Range,pub axial_residual:f64,pub exterior_residual:f64,pub spatial:Spatial,
}

fn spatial_read(v:&Value,vertical:usize,axial:usize)->Result<Spatial>{
    if v["schema"]!=WRENCH_SCHEMA||size(&v["axialWorldAxis"])?!=axial||size(&v["verticalWorldAxis"])?!=vertical
        ||v["fixedWorldOriginMetres"]!=json!([0.,0.,0.])||v["angularResponseApplied"]!=false
        ||axial>=3||vertical>=3||axial==vertical{
        return Err("E_BINDING: exact original spatial hydrostatic wrench scope and fixed origin".into());
    }
    let read=|field:&str|->Result<[Range;3]>{
        let values=array(&v[field])?;
        if values.len()!=3{return Err("E_BINDING: full original three-axis hydrostatic impulse".into());}
        Ok([read_interval(&values[0])?,read_interval(&values[1])?,read_interval(&values[2])?])
    };
    Ok(Spatial{impulse:occupancy::Wrench{
        force:read("forceImpulseNewtonSeconds")?,moment:read("angularImpulseAboutOriginNewtonMetreSeconds")?,
    },expected_buoyancy:read_interval(&v["originalDisplacedVolumeBuoyancyImpulseNewtonSeconds"])?,
        nonaxial_residual:real(&v["maximumIndependentNonAxialImpulseResidualNewtonSeconds"])?})
}
pub(super) fn bind_spatial(v:&Value,vertical:usize,axial:usize,steps:usize,bound:f64,axial_impulse:Range)->Result<()>{
    let spatial=spatial_read(v,vertical,axial)?;
    let e=Range::exact;
    let budget=e(bound).mul(e(steps as f64));
    let transverse=3-axial-vertical;
    let close=|r:Range|r.defined&&budget.defined&&r.low>= -budget.high&&r.high<=budget.high;
    if !spatial.defined()||spatial.expected_buoyancy.low<0.||spatial.nonaxial_residual<0.||
        spatial.nonaxial_residual>bound||!close(spatial.impulse.force[transverse])
        ||!close(spatial.impulse.force[axial].sub(axial_impulse))
        ||!close(spatial.impulse.force[vertical].sub(spatial.expected_buoyancy)){
        return Err("E_EVIDENCE: spatial hydrostatic impulse does not reconcile with signed axial and original-volume buoyancy evidence".into());
    }
    Ok(())
}
pub(super) fn merge_spatial(before:&mut Value,after:&Value)->Result<()>{
    let vertical=size(&before["verticalWorldAxis"])?;
    let axial=size(&before["axialWorldAxis"])?;
    let merged=spatial_read(before,vertical,axial)?.add(spatial_read(after,vertical,axial)?);
    if !merged.defined(){return Err("E_NUMERIC: finite cumulative original hydrostatic wrench".into());}
    *before=merged.receipt(vertical,axial);
    Ok(())
}

impl Cross{
    fn pressure_force(&self,source:&[Triangle],solid:Range,state:State,water:&[[f64;4]],bed:&[f64],
        density:f64,gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        b.with_live_scope(|b|{
            if state.displacement<=self.entry_bounds[0]||state.displacement>=self.entry_bounds[1]{
                return Err("E_EVIDENCE: tentative hydrostatic midpoint exceeds original rigid lane".into());
            }
            let volumes=self.occupies(source,solid,state,b,c)?;
            let e=Range::exact;
            let head=|k:usize|->Result<Range>{
                let id=self.cells[k];
                let depth=water.get(id).ok_or("E_BINDING: actual source wet cell for pressure")?[0];
                let floor=*bed.get(id).ok_or("E_BINDING: actual source column datum for pressure")?;
                let result=e(floor).add(e(depth)).add(volumes[k].div(e(self.area)));
                if depth<0.||!result.defined{return Err("E_NUMERIC: valid original opposed pressure head".into());}
                Ok(result)
            };
            let vertical=self.columns[0].axes.iter().position(|&x|x==self.world_axis)
                .ok_or("E_BINDING: measured perpendicular submerged section axis")?;
            let mut force=e(0.);
            let mut before=head(0)?;
            for k in 0..self.cells.len()-1{
                b.charge(96,c)?;
                let after=head(k+1)?;
                let difference=before.sub(after);
                if difference.low!=0.||difference.high!=0.{
                    let plane=self.columns[k].extents[vertical][1];
                    let area=occupancy::section(source,self.world_axis,plane,state.displacement,b,c)?;
                    force=force.add(area.mul(difference));
                }
                before=after;
            }
            let force=force.mul(e(density)).mul(e(gravity));
            if !force.defined{return Err("E_NUMERIC: bounded actual opposing hydrostatic force".into());}
            Ok(force)
        })
    }

    // Independent geometric balance: do not infer fluid force
    // from the producer's interface caps or its nominated impulse.
    // Integrate the exact locally clipped original exterior shell.
    fn exterior_wrench(&self,source:&[Triangle],solid:Range,state:State,water:&[[f64;4]],bed:&[f64],
        density:f64,gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<occupancy::Wrench>{
        b.with_live_scope(|b|{
            let occupied=self.occupies(source,solid,state,b,c)?;
            let vertical=self.vertical_axis;
            let datum=self.lower_y;
            let e=Range::exact;
            let mut projected=occupancy::Wrench::zero();
            for ((&cell,&column),volume) in self.cells.iter().zip(&self.columns).zip(occupied){
                b.charge(96,c)?;
                let first=*bed.get(cell).ok_or("E_BINDING: original exterior-pressure floor datum")?;
                let depth=water.get(cell).ok_or("E_BINDING: actual original wet pressure support")?[0];
                let liquid=e(first).sub(e(datum)).add(e(depth));
                let head=liquid.add(volume.div(e(self.area)));
                projected=projected.add(occupancy::exterior_pressure_wrench(source,column,self.world_axis,vertical,state.displacement,head,datum,self.minimum_clearance,b,c)?);
            }
            let wrench=projected.mul(e(density).mul(e(gravity)));
            if !wrench.defined(){return Err("E_EVIDENCE: finite independently integrated hull exterior pressure wrench".into());}
            Ok(wrench)
        })
    }

    pub(in super::super::super) fn hydrostatic_half(&self,source:&[Triangle],solid:Range,state:State,
        water:&[[f64;4]],bed:&[f64],mass:f64,density:f64,gravity:f64,head_error:f64,dt:f64,
        ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Vec<f64>)>{
        let mut next_ledger=*ledger;
        let (end,local)=self.hydrostatic_columns(source,solid,state,water,bed,mass,density,gravity,head_error,dt,&mut next_ledger,b,c)?;
        let effective=self.materialize(bed,&local,b,c)?;
        b.release(bytes(local.len(),8)?);
        *ledger=next_ledger;
        Ok((end,effective))
    }
    pub(in super::super::super) fn hydrostatic_columns(&self,source:&[Triangle],solid:Range,state:State,
        water:&[[f64;4]],bed:&[f64],mass:f64,density:f64,gravity:f64,head_error:f64,dt:f64,
        ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Vec<f64>)>{
        let policy=self.hydrostatic.ok_or("E_BINDING: original hydrostatic submerged recoil authority")?;
        if !dt.is_finite()||dt<=0.||dt>policy.max_half_step||mass<=0.{
            return Err("E_SCOPE: actual finite-mass hydrostatic recoil half-step".into());
        }
        self.check_state(state)?;
        let e=Range::exact;
        let mut candidate=state.velocity;
        for _ in 0..policy.iterations{
            b.charge(96,c)?;
            // Implicit midpoint for the coupled inertial coordinate.
            // Water depth is held fixed during this pressure split only;
            // advection and drag are performed on separate ledgers.
            let midpoint_velocity=0.5*state.velocity+0.5*candidate;
            let midpoint=State{velocity:midpoint_velocity,displacement:state.displacement+0.5*dt*midpoint_velocity};
            let force=self.pressure_force(source,solid,midpoint,water,bed,density,gravity,b,c)?;
            let impulse=e(mass).mul(e(candidate).sub(e(state.velocity)));
            let residual=impulse.sub(force.mul(e(dt)));
            if residual.defined&&residual.low>= -policy.impulse_error&&residual.high<=policy.impulse_error{
                let next=State{velocity:candidate,displacement:state.displacement+dt*midpoint_velocity};
                self.check_state(next)?;
                let exterior=self.exterior_wrench(source,solid,midpoint,water,bed,density,gravity,b,c)?.mul(e(dt));
                let direct=impulse.sub(exterior.force[self.world_axis]);
                if !direct.defined||direct.low< -policy.impulse_error||direct.high>policy.impulse_error{
                    return Err("E_EVIDENCE: accepted column force does not agree with the separately clipped original exterior pressure impulse".into());
                }
                let vertical=self.vertical_axis;
                let transverse=3-self.world_axis-vertical;
                // Piecewise constant free surface heads jump only
                // across vertical interfaces: their height offsets add
                // no vertical traction. The original signed solid volume
                // therefore independently gives buoyancy. The fully
                // interior transverse lane has no pressure-head jump.
                let buoyancy=solid.mul(e(density)).mul(e(gravity)).mul(e(dt));
                let orthogonal=[exterior.force[vertical].sub(buoyancy),exterior.force[transverse]];
                if orthogonal.iter().any(|r|!r.defined||r.low< -policy.impulse_error||r.high>policy.impulse_error){
                    return Err("E_EVIDENCE: original pressure wrench disagrees with buoyancy or transverse lane force balance".into());
                }
                let nonaxial_residual=orthogonal.iter().map(|r|r.low.abs().max(r.high.abs())).fold(0.,f64::max);
                // Independently bind the actual committed drift and the force
                // evaluation coordinate; endpoint rounding does not grant a
                // larger radial lane or excuse a path reversal.
                let origin=e(state.displacement);
                let average=e(state.velocity).add(e(next.velocity)).mul(e(0.5));
                let ideal=origin.add(average.mul(e(dt)));
                let velocities=Range::interval(state.velocity.min(next.velocity),state.velocity.max(next.velocity));
                let path=if velocities.low>=0.||velocities.high<=0.{
                    Range::interval(state.displacement.min(next.displacement).min(ideal.low),
                        state.displacement.max(next.displacement).max(ideal.high))
                }else{origin.add(Range::interval(0.,dt).mul(velocities))};
                let kinetic=e(0.5).mul(impulse).mul(e(next.velocity).add(e(state.velocity)));
                let effective=self.observe_pressure(source,solid,state,next,water,bed,density,gravity,head_error,
                    path,Some(Observation{axial:impulse,body_work:kinetic,axial_residual:residual.low.abs().max(residual.high.abs()),
                        exterior_residual:direct.low.abs().max(direct.high.abs()),
                        spatial:Spatial{impulse:exterior,expected_buoyancy:buoyancy,nonaxial_residual}}),ledger,b,c)?;
                return Ok((next,effective));
            }
            let representative=0.5*force.low+0.5*force.high;
            let next=state.velocity+dt*(representative/mass);
            if !next.is_finite()||next.abs()>self.speed_limit()||next==candidate{break;}
            candidate=next;
        }
        Err("E_EVIDENCE: independent submerged pressure midpoint impulse did not converge within signed budget".into())
    }
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn exact_submerged_section_and_head_difference_push_a_stationary_tetra_and_pay_for_its_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let solid=Range::interval(1./6.-1e-14,1./6.+1e-14);
        let route=Cross{dynamic:true,hydrostatic:Some(Policy{impulse_error:1e-12,max_half_step:0.01,iterations:20}),cells:vec![0,1],
            columns:vec![Column{axes:[0,2],extents:[[-0.5,0.5],[-0.5,1.5]]},Column{axes:[0,2],extents:[[0.5,1.5],[-0.5,1.5]]}],
            world_axis:0,vertical_axis:1,speed:5.,volume_error:1e-10,work_limit:1e-9,minimum_clearance:0.01,
            area:2.,entry_bounds:[-0.5,0.5],upper_y:1.,lower_y:0.};
        let initial=State{velocity:0.,displacement:0.};
        let water=[[2.5,0.,0.25,0.], [3.5,0.,0.5,0.]];
        let bed=[-1.;2];
        let observed=route.pressure_force(&original,solid,initial,&water,&bed,1.,8.,&mut b,&c).unwrap();
        // True projected tetra section is (1-.5)^2/2. Difference
        // in opposed full heads is -1+(7-1)/(8*6*2) = -0.9375 m.
        assert!(observed.low<= -0.9375&&observed.high>= -0.9375);
        let exterior=route.exterior_wrench(&original,solid,initial,&water,&bed,1.,8.,&mut b,&c).unwrap();
        let contains=|r:Range,x:f64|r.low<=x&&x<=r.high;
        assert!(contains(exterior.force[0],-0.9375));
        assert!(contains(exterior.force[1],8./6.));
        assert!(contains(exterior.force[2],0.));
        // Uniform-head buoyancy works through the volume centroid,
        // offset of head across the x=.5 slice contributes axial force
        // through that triangle's (y,z) centroid (1/6,1/6).
        assert!(contains(exterior.moment[0],-1./3.));
        assert!(contains(exterior.moment[1],-0.9375/6.));
        assert!(contains(exterior.moment[2],1./3.+0.9375/6.));
        let mut level=water;
        level[1][0]=level[0][0]+0.0625;
        let balanced=route.exterior_wrench(&original,solid,initial,&level,&bed,1.,8.,&mut b,&c).unwrap().force[0];
        assert!(balanced.low<=0.&&balanced.high>=0.&&balanced.low> -1e-10&&balanced.high<1e-10);
        let mut ledger=Ledger::new();
        let dt=1./1024.;
        let (next,_)=route.hydrostatic_half(&original,solid,initial,&water,&bed,1.,1.,8.,1e-10,dt,&mut ledger,&mut b,&c).unwrap();
        assert!(next.velocity<0.&&next.displacement<0.);
        assert!((next.velocity/dt+0.9375).abs()<1e-4);
        assert!(ledger.pressure_steps==1&&ledger.pressure_impulse.high<0.&&ledger.pressure_work.high<0.);
        assert!(ledger.absolute_pressure_residual.high<1e-9&&ledger.kicks==0);
        assert!(ledger.pressure_body_work.low>0.&&ledger.maximum_pressure_impulse_residual<=1e-12);
    }
}
