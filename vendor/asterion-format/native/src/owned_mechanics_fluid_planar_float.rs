//! Free-surface flotation inside an actual native resident liquid column.
//! Given water-only depth d and rigid height z, solve
//! A*(head-floor) - V_hull_below(head,z) = A*d.
//! Independently integrate the wet original hull exterior, then compare
//! body work to water's closed-column gravitational potential including the
//! displaced first moment. This is a reduced hydrostatic/heave law, not
//! free-surface vortex dynamics or vertical liquid momentum.
use super::*;
#[path="owned_mechanics_fluid_planar_float_columns.rs"]mod columns;

pub(super) const AUTHORITY:&str="asterion.native-free-surface-hull-buoyancy/1";
const RECEIPT:&str="asterion.independent-original-free-surface-hull/1";
const SCOPE:&str="resident original convex hull; dry, partial and fully immersed phases; actual water-only volume and wet exterior work; no resolved vertical liquid momentum or angular response";
const TERMS:[&str;5]=["actualWetExteriorVerticalImpulseNewtonSeconds","bodyWeightImpulseNewtonSeconds",
    "bodyVerticalKineticWorkJoules","bodyGravitationalPotentialWorkJoules","actualWaterPotentialWorkJoules"];
#[derive(Clone,Copy)]
pub(super) struct Policy{pub error:f64,iterations:usize}
impl Policy{
    pub(super) fn read(record:&Value,authority:&Value)->Result<Self>{
        let error=real(&record["maximumFreeSurfaceHeadErrorMetres"])?;
        let iterations=size(&record["maximumFreeSurfaceHeadIterations"])?;
        if record.as_object().is_none_or(|v|v.len()!=4)||authority["allowFreeSurfaceHullBuoyancy"]!=true||
            error<=0.||error>real(&authority["maximumFreeSurfaceHullHeadErrorMetres"])?||
            iterations==0||iterations>size(&authority["maximumFreeSurfaceHullHeadIterations"])?{
            return Err("E_SCOPE: signed independent free-surface head and intersection-work bounds".into());
        }
        Ok(Self{error,iterations})
    }
}
#[derive(Clone,Copy)]
pub(super) struct Wet{head:Range,volume:Range,moment:Range,potential_per_density_and_gravity:Range,residual:Range}
fn footprint(h:&Hull<'_>,limit:[f64;2])->Range{
    (0..2).fold(e(1.),|r,k|{
        let [a,z]=h.extent[h.axes[k]];
        let width=e(z).sub(e(a));
        r.mul(Range::interval(width.low.min(limit[k]),width.high.min(limit[k])))
    })
}
fn wet(h:&Hull<'_>,rise:f64,p:WaterColumn,surface:Policy,b:&mut Budget,c:&AtomicBool)->Result<Wet>{
    wet_at(h,State{position:[0.;2],velocity:[0.;2],vertical:Some(buoyancy::Phase{displacement:rise,speed:0.}),yaw:None,rigid:None},0,p,surface,b,c)
}
fn wet_at(h:&Hull<'_>,state:State,index:usize,p:WaterColumn,surface:Policy,b:&mut Budget,c:&AtomicBool)->Result<Wet>{
    wet_at_precision(h,state,index,p,surface,false,b,c)
}
fn wet_at_precision(h:&Hull<'_>,state:State,index:usize,p:WaterColumn,surface:Policy,projection:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Wet>{
    let rise=state.height();
    let (source,volume,_)=h.geometry.cross_column_authority();
    let spatial=h.cells.len()>1;
    let dry=|head:Range|Wet{head,volume:e(0.),moment:e(0.),potential_per_density_and_gravity:e(p.area).mul(e(0.5)).mul(head.sub(e(p.original_floor)).square()),residual:e(0.)};
    if spatial{
        let col=h.columns[index];
        if (0..2).any(|k|{
            let [a,z]=h.extent[h.axes[k]].map(|v|e(v).add(e(state.position[k])));
            z.high<=col.extents[k][0]||a.low>=col.extents[k][1]
        }){return Ok(dry(e(p.original_floor).add(e(p.water_depth))));}
    }
    let bounds=h.extent[h.vertical].map(|p|e(p).add(e(rise)));
    if bounds.iter().any(|r|!r.defined)||bounds[0].low<=p.original_floor{
        return Err("E_EVIDENCE: original floating solid touches the physical floor at proposed free-surface phase".into());
    }
    let area=e(p.area);
    let demand=area.mul(e(p.water_depth));
    let slope=area.sub(footprint(h,if spatial{h.spacing}else{[f64::INFINITY;2]}));
    if !demand.defined||!slope.defined||slope.low<=0.||p.water_depth<0.{
        return Err("E_EVIDENCE: free-surface equilibrium requires an independently positive actual open water column".into());
    }
    if p.water_depth==0.{
        return Ok(Wet{head:e(p.original_floor),volume:e(0.),moment:e(0.),potential_per_density_and_gravity:e(0.),residual:e(0.)});
    }
    // Complete signed geometry gives both a bracket and a strictly
    // positive lower slope of the wet-capacity function. This prevents
    // non-unique plug/wall solutions.
    let bare=e(p.original_floor).add(e(p.water_depth));
    if spatial&&bare.high<=bounds[0].low{return Ok(dry(bare));}
    let mut lo=bare.low.max(p.original_floor);let mut hi=bare.add(volume.div(area)).high;
    if ![lo,hi].iter().all(|v|v.is_finite())||hi<lo{return Err("E_NUMERIC: valid original free-surface head bracket".into());}
    let sample=|head:f64,b:&mut Budget|->Result<[Range;2]>{
        if head<=bounds[0].low{return Ok([e(0.);2]);}
        if spatial{
            let mut shift=h.translate(state.position);shift[h.vertical]=rise;
            occupancy::wet_spatial_volume_moment(source,h.columns[index],h.vertical,head,shift,p.original_floor,b,c)
        }else{occupancy::wet_volume_moment(source,h.vertical,head,rise,p.original_floor,b,c)}
    };
    let residual=|at:f64,covered:Range|area.mul(e(at).sub(e(p.original_floor))).sub(covered).sub(demand);
    for _ in 0..surface.iterations{
        b.charge(96,c)?;
        let span=e(hi).sub(e(lo));
        // Signed tolerances bound physical volume/work, but a visible
        // source key is rebound by exact binary64 equality. Keep tightening
        // the same independently proved capacity bracket for that projection,
        // within the original work/iteration grant and without reading an
        // authored target height.
        if span.defined&&span.high<=surface.error&&!spatial&&!projection{break;}
        let middle=lo+0.5*(hi-lo);
        if !(lo<middle&&middle<hi){break;}
        let lost=sample(middle,b)?[0];
        let r=residual(middle,lost);
        if !r.defined{return Err("E_NUMERIC: original water-only column capacity residual".into());}
        // A shared bound on actual wetted capacity slope (between the
        // certified open projection and the whole column) removes almost
        // all of the height bracket for a small floating hull without
        // repeatedly reclipping exact source faces. The sign still cannot
        // discard anything that its directed enclosure includes.
        let around=e(middle).sub(r.div(Range::interval(slope.low,p.area)));
        if !around.defined{return Err("E_NUMERIC: independent original open-water residual derivative".into());}
        let next=[lo.max(around.low),hi.min(around.high)];
        if next[0]>next[1]{return Err("E_EVIDENCE: inconsistent actual native free-surface enclosure".into());}
        if next==[lo,hi]{break;}
        [lo,hi]=next;
    }
    let head=Range::interval(lo,hi);let width=e(hi).sub(e(lo));
    if !head.defined||!width.defined||width.high>surface.error{
        return Err("E_EVIDENCE: no uniquely resolved native free-surface head within signed witness bounds".into());
    }
    let a=sample(lo,b)?;let z=sample(hi,b)?;
    let wet_volume=Range::interval(a[0].low,z[0].high);
    let wet_moment=Range::interval(a[1].low,z[1].high);
    let heights=head.sub(e(p.original_floor));
    let potential=area.mul(e(0.5)).mul(heights.square()).sub(wet_moment);
    let r=area.mul(heights).sub(wet_volume).sub(demand);
    let volume_error=area.mul(e(surface.error)).mul(e(2.));
    if !potential.defined||!wet_volume.defined||!wet_moment.defined||!r.defined||r.low>0.||r.high<0.||
        !volume_error.defined||!inside(r,volume_error.high){
        return Err("E_EVIDENCE: actual retained water volume not independently enclosed by clipped wet hull and resolved free surface".into());
    }
    Ok(Wet{head,volume:wet_volume,moment:wet_moment,potential_per_density_and_gravity:potential,residual:r})
}
/// Maximum open-water gravity-wave scale for each enclosed column:
/// dH/dd = A/(A-dVwet/dH), where d is water-only equivalent depth.
/// The projected original hull bounds every horizontal wet slice, giving
/// a conservative derivative cap for the entire authored translation.
pub(super) fn wave_factor(h:&Hull<'_>,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let projection=footprint(h,h.spacing);
    let area=e(h.area);
    let open=area.sub(projection);
    if !open.defined||open.low<=0.{
        return Err("E_EVIDENCE: original floating hull has no positive lower storage-area bound for CFL admission".into());
    }
    let factor=interval::sqrt_range(area.div(open),b,c)?;
    if !factor.defined||factor.high<1.{
        return Err("E_EVIDENCE: original compressible water-column capacity has no finite transport wave bound".into());
    }
    Ok(factor.high)
}
/// Actual gravitational first moment about a shared base datum for two
/// independent conserved depths with the same rigid pose, not energy in
/// a fictitious solid raised uniformly as a permanent artificial floor.
pub(super) fn transport_potential(h:&Hull<'_>,state:State,index:usize,base:f64,depth:[f64;2],datum:f64,
    policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    let capacity=|water_depth:f64,b:&mut Budget|->Result<Range>{
        if !water_depth.is_finite()||water_depth<0.||!base.is_finite()||!datum.is_finite()||base<datum{
            return Err("E_EVIDENCE: original independently admitted pre/post transport water depth and gravity datum".into());
        }
        let support=WaterColumn{area:h.area,original_floor:base,water_depth};
        let energy=wet_at(h,state,index,support,policy,b,c)?.potential_per_density_and_gravity;
        let absolute=energy.add(e(h.area).mul(e(water_depth)).mul(e(base).sub(e(datum))));
        if !absolute.defined||absolute.high<0.{
            return Err("E_EVIDENCE: actual gravity potential of the original floating-hull water volume".into());
        }
        Ok(Range::interval(absolute.low.max(0.),absolute.high))
    };
    let a=capacity(depth[0],b)?;
    let z=if depth[0]==depth[1]{a}else{capacity(depth[1],b)?};
    Ok([a,z])
}
fn representative(r:Range)->f64{r.low*0.5+r.high*0.5}
fn actual_exterior(h:&Hull<'_>,state:State,support:WaterColumn,observed:Wet,gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_at(h,state,0,support,observed,gravity,b,c)
}
fn exterior_at(h:&Hull<'_>,state:State,index:usize,support:WaterColumn,observed:Wet,gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    let (original,_,_)=h.geometry.cross_column_authority();
    let mut shift=h.translate(state.position);shift[h.vertical]=state.height();
    let q=representative(observed.head);
    let centre=occupancy::wet_exterior_wrench(original,h.columns[index],h.vertical,shift,q,support.original_floor,b,c)?;
    let spread=observed.head.sub(e(q));
    let mut surface=e(0.);
    let mut max_arm=0f64;
    for face in original{
        b.charge(164,c)?;
        let x:[Range;3]=std::array::from_fn(|k|e(face[1][k]).sub(e(face[0][k])));
        let y:[Range;3]=std::array::from_fn(|k|e(face[2][k]).sub(e(face[0][k])));
        let area=(0..3).fold(e(0.),|r,i|{
            let (j,k)=((i+1)%3,(i+2)%3);
            r.add(x[j].mul(y[k]).sub(x[k].mul(y[j])).square())
        });
        surface=surface.add(interval::sqrt_range(area,b,c)?.mul(e(0.5)));
        for p in face{
            let arm=(0..3).fold(e(0.),|r,k|r.add(e(magnitude(e(p[k]).add(e(shift[k]))))));
            max_arm=max_arm.max(arm.high);
        }
    }
    // Hydrostatic traction at an original face point is Lipschitz in the
    // head: p = rho*g*max(head-y,0). Bound all normals by their actual
    // triangulated total area, and moments by the original max lever arm.
    let force_pad=surface.mul(e(magnitude(spread)));
    let moment_pad=force_pad.mul(e(max_arm));
    if !force_pad.defined||!moment_pad.defined{return Err("E_NUMERIC: original wet exterior head-solve influence bound".into());}
    let mut actual=centre;
    actual.force=actual.force.map(|v|v.add(Range::interval(-force_pad.high,force_pad.high)));
    actual.moment=actual.moment.map(|v|v.add(Range::interval(-moment_pad.high,moment_pad.high)));
    Ok(actual.mul(e(h.spec.density).mul(e(gravity))))
}
pub(super) fn occupied(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    if h.cells.len()>1{return columns::occupied(h,state,water,bed,policy,b,c);}
    b.reserve(bytes(1,std::mem::size_of::<Range>())?)?;
    Ok(vec![wet(h,state.height(),h.water_column(0,water,bed)?,policy,b,c)?.volume])
}
fn projected_bed(h:&Hull<'_>,bed:&[f64],p:WaterColumn,x:Wet,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let (_,_,error)=h.geometry.cross_column_authority();
    let floor=e(representative(x.head)).sub(e(p.water_depth));
    let gain=x.volume.div(e(p.area));
    let represented=occupancy::represented_column_floor(p.original_floor,Range::interval(gain.low.max(0.),gain.high),error)?;
    if !floor.defined||!inside(e(represented).sub(floor),policy.error+error){
        return Err("E_EVIDENCE: actual floating hull Eulerian projection does not retain solved physical liquid head".into());
    }
    h.bed_for(&[represented],bed,b,c)
}
pub(super) fn beds(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    if h.cells.len()>1{return columns::render(h,state,water,bed,policy,false,b,c).map(|p|p.0);}
    let p=h.water_column(0,water,bed)?;let x=wet(h,state.height(),p,policy,b,c)?;
    projected_bed(h,bed,p,x,policy,b,c)
}
pub(super) fn render_wet(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Value)>{
    if h.cells.len()>1{return columns::render(h,state,water,bed,policy,true,b,c);}
    let p=h.water_column(0,water,bed)?;
    let x=wet_at_precision(h,state,0,p,policy,true,b,c)?;
    b.reserve(8192)?;
    let witness=json!({"schema":"asterion.native-floating-hull-wet-state/1","originalCell":h.cells[0],
        "verticalDisplacementMetres":state.height(),"actualWaterOnlyDepthMetres":p.water_depth,
        "physicalFreeSurfaceHeadMetres":row(x.head),"wetOriginalVolumeCubicMetres":row(x.volume),
        "excludedVerticalFirstMomentRelativeToFloor":row(x.moment),"waterOnlyCapacityResidualCubicMetres":row(x.residual)});
    Ok((projected_bed(h,bed,p,x,policy,b,c)?,witness))
}
pub(super) fn verify_wet(rendered:&Value,water:&Value,beds:&Value,original:&[Value],support:usize,
    state:State,area:Range,whole:Range,head_error:f64,projection:f64)->Result<()>{
    let base=real(&original[support])?;let bed=real(&beds[support])?;let q=real(&water[support][0])?;
    let height=state.height();
    let head=directed(&rendered["physicalFreeSurfaceHeadMetres"])?;
    let volume=directed(&rendered["wetOriginalVolumeCubicMetres"])?;
    let moment=directed(&rendered["excludedVerticalFirstMomentRelativeToFloor"])?;
    let reported=directed(&rendered["waterOnlyCapacityResidualCubicMetres"])?;
    let geometric=area.mul(head.sub(e(base))).sub(volume).sub(area.mul(e(q)));
    let represented=e(bed).add(e(q));
    let wet_projection=area.mul(e(bed).sub(e(base))).sub(volume);
    let allowed=area.mul(e(head_error)).mul(e(2.));
    if rendered["schema"]!="asterion.native-floating-hull-wet-state/1"||size(&rendered["originalCell"])?!=support||
        real(&rendered["verticalDisplacementMetres"])?!=height||real(&rendered["actualWaterOnlyDepthMetres"])?!=q||
        head.low<base||e(head.high).sub(e(head.low)).high>head_error||volume.low<0.||volume.high>whole.high+allowed.high||
        moment.low<0.||moment.low>volume.mul(head.sub(e(base))).high||!inside(reported,allowed.high)||!geometric.defined||geometric.low>0.||geometric.high<0.||
        geometric.low>reported.high||geometric.high<reported.low||
        !inside(represented.sub(head),head_error+projection)||
        !inside(wet_projection,area.mul(e(projection)).high){
        return Err("E_EVIDENCE: restored visible head does not match actual water-only depth and original wetted hull capacity".into());
    }
    Ok(())
}
pub(super) fn verify_columns(rendered:&Value,water:&Value,beds:&Value,original:&[Value],cells:&[Value],
    state:State,area:Range,whole:Range,head_error:f64,projection:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if rendered["schema"]!="asterion.native-floating-hull-wet-column-partition/1"||rendered.as_object().is_none_or(|r|r.len()!=3)||
        real(&rendered["verticalDisplacementMetres"])?!=state.height(){
        return Err("E_BINDING: exact recovered floating hull wet column partition".into());
    }
    let rows=array(&rendered["actualOriginalColumns"])?;
    if rows.len()!=cells.len(){return Err("E_BINDING: all original floating hull columns required on reopen".into());}
    let mut total=e(0.);
    for (wire,cell) in rows.iter().zip(cells){
        b.charge(368,c)?;
        verify_wet(wire,water,beds,original,size(cell)?,state,area,whole,head_error,projection)?;
        total=total.add(directed(&wire["wetOriginalVolumeCubicMetres"])?);
    }
    let allowed=area.mul(e(head_error)).mul(e(2.)).mul(e(cells.len() as f64));
    if total.low<0.||!total.defined||!allowed.defined||total.high>whole.high+allowed.high{
        return Err("E_EVIDENCE: restored whole hull wet volume overcounts original geometric solid".into());
    }
    Ok(())
}
pub(super) fn pressure(h:&Hull<'_>,before:State,water:&[[f64;4]],bed:&[f64],gravity:f64,dt:f64,reconstruct:bool,
    ledger:&mut super::Ledger,authority:buoyancy::Policy,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
    if h.cells.len()>1{return columns::pressure(h,before,water,bed,gravity,dt,reconstruct,ledger,authority,policy,b,c);}
    let original=before.vertical.ok_or("E_BINDING: actual finite-mass floating hull vertical phase")?;
    let (_,full,_)=h.geometry.cross_column_authority();let s=h.spec;
    let support=h.water_column(0,water,bed)?;
    let pressure_force=e(s.density).mul(e(gravity));
    let weight=e(-s.mass).mul(e(gravity)).mul(e(dt));
    let low=e(original.speed).sub(e(gravity).mul(e(dt)));
    let high=e(original.speed).add(full.mul(pressure_force).mul(e(dt)).add(weight).div(e(s.mass)));
    if !low.defined||!high.defined||low.low>high.high{
        return Err("E_NUMERIC: finite physical free-surface buoyancy/weight velocity bracket".into());
    }
    let mut bounds=[low.low,high.high];
    let projected=footprint(h,[f64::INFINITY;2]);let area=e(support.area);
    let response_slope=projected.mul(area).div(area.sub(projected));
    let residual_slope=e(s.mass).add(pressure_force.mul(response_slope).mul(e(dt).square()).mul(e(0.125)));
    if !residual_slope.defined||residual_slope.low<=0.{
        return Err("E_EVIDENCE: signed floating hull has no conservative positive force-solve response slope".into());
    }
    for _ in 0..s.pressure.iterations{
        b.charge(192,c)?;
        let speed=bounds[0]+0.5*(bounds[1]-bounds[0]);
        let acceleration=e(speed).sub(e(original.speed)).div(e(dt));
        let position=|t:f64|e(original.displacement).add(e(t).mul(e(original.speed).add(e(0.5).mul(e(t)).mul(acceleration))));
        let midpoint=representative(position(0.5*dt));
        let middle=State{position:std::array::from_fn(|k|before.position[k]+0.5*dt*before.velocity[k]),
            velocity:before.velocity,vertical:Some(buoyancy::Phase{displacement:midpoint,speed:0.5*(speed+original.speed)}),yaw:None,rigid:None};
        h.check(middle)?;
        let at=wet(h,midpoint,support,policy,b,c)?;
        let impulse=e(s.mass).mul(e(speed).sub(e(original.speed)));
        let raw_expected=at.volume.mul(pressure_force).mul(e(dt));
        let expected=if raw_expected.defined{Range::interval(raw_expected.low.max(0.),raw_expected.high)}else{raw_expected};
        let defect=impulse.sub(expected.add(weight));
        if !defect.defined{return Err("E_NUMERIC: actual finite-mass free-surface pressure solve".into());}
        if !inside(defect,s.pressure.impulse_error){
            // Force is monotone under upward translation, and its
            // slope magnitude is bounded using native projected hull
            // section B and remaining open projection A-B. Thus the
            // midpoint impulse residual derivative is in [m,m+Kdt²/8].
            let next=e(speed).sub(defect.div(Range::interval(s.mass,residual_slope.high)));
            if !next.defined{return Err("E_NUMERIC: independently bounded heave impulse slope".into());}
            let safe=[bounds[0].max(next.low),bounds[1].min(next.high)];
            if safe[0]>safe[1]{return Err("E_EVIDENCE: inconsistent actual finite-mass heave bracket".into());}
            if safe==bounds{break;}
            bounds=safe;
            continue;
        }
        let displacement=representative(position(dt));
        if !inside(e(displacement).sub(position(dt)),s.position_error)||
            !inside(e(midpoint).sub(position(0.5*dt)),s.position_error){
            return Err("E_EVIDENCE: independently observed free-surface hull midpoint or terminal heave disagrees with actual acceleration".into());
        }
        let next=State{position:std::array::from_fn(|k|before.position[k]+dt*before.velocity[k]),velocity:before.velocity,
            vertical:Some(buoyancy::Phase{displacement,speed}),yaw:None,rigid:None};
        h.check(next)?;
        for k in 0..2{
            if !inside(e(next.position[k]).sub(e(before.position[k]).add(e(dt).mul(e(before.velocity[k])))),s.position_error){
                return Err("E_EVIDENCE: actual horizontal floating hull drift changes without an admitted pressure force".into());
            }
        }
        let through=Range::interval(original.speed.min(speed),original.speed.max(speed));
        let raw=e(original.displacement).add(Range::interval(0.,dt).mul(through));
        let sweep=Range::interval(raw.low.min(displacement),raw.high.max(displacement));
        let planar=std::array::from_fn(|k|Range::interval(before.position[k].min(next.position[k]),before.position[k].max(next.position[k])));
        h.clearance(planar,sweep,water,bed,b,c)?;
        let exterior=actual_exterior(h,middle,support,at,gravity,b,c)?.mul(e(dt));
        let error=std::array::from_fn(|k|if k==h.vertical{exterior.force[k].sub(expected)}else{exterior.force[k]});
        if error.iter().any(|r|!inside(*r,s.pressure.impulse_error))||
            !inside(impulse.sub(exterior.force[h.vertical].add(weight)),s.pressure.impulse_error){
            return Err("E_EVIDENCE: original independently clipped wet exterior does not account for actual floating body impulse".into());
        }
        let open=wet(h,original.displacement,support,policy,b,c)?;
        let end=wet(h,displacement,support,policy,b,c)?;
        let rise=e(displacement).sub(e(original.displacement));
        let dry_work=e(s.mass).mul(e(gravity)).mul(rise);
        let wet_work=end.potential_per_density_and_gravity.sub(open.potential_per_density_and_gravity).mul(pressure_force);
        let kinetic=e(0.5).mul(impulse).mul(e(speed).add(e(original.speed)));
        ledger.float.observe(exterior.force[h.vertical],weight,kinetic,dry_work,wet_work,[open,at,end],defect,authority.work_limit,h)?;
        ledger.observe([e(0.);2],exterior,expected,[e(0.);3],[e(0.);2],error,s.work)?;
        return Ok((next,if reconstruct{Some(projected_bed(h,bed,support,end,policy,b,c)?)}else{None}));
    }
    Err("E_EVIDENCE: independently observed native free-surface buoyancy did not converge within signed budget".into())
}

#[derive(Clone,Copy)]
pub(super) struct Ledger{steps:usize,terms:[Range;5],absolute:Range,maximum_volume:f64,head_error:f64,
    maximum_impulse:f64,phases:[usize;3]}
impl Ledger{
    pub(super) fn new()->Self{Self{steps:0,terms:[e(0.);5],absolute:e(0.),maximum_volume:0.,head_error:0.,maximum_impulse:0.,phases:[0;3]}}
    fn observe(&mut self,pressure:Range,weight:Range,kinetic:Range,solid:Range,water:Range,states:[Wet;3],residual:Range,
        cap:f64,h:&Hull<'_>)->Result<()>{
        let error=kinetic.add(solid).add(water);
        let absolute=self.absolute.add(e(magnitude(error)));
        if !error.defined||!absolute.defined||absolute.high>cap{
            return Err("E_EVIDENCE: sampled true wet-volume first moment, water potential and heave kinetic work exceed original budget".into());
        }
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: actual observed free-surface pressure holds")?;
        self.absolute=absolute;self.maximum_impulse=self.maximum_impulse.max(magnitude(residual));
        let (_,body,_)=h.geometry.cross_column_authority();
        for state in states{
            self.maximum_volume=self.maximum_volume.max(magnitude(state.residual));
            self.head_error=self.head_error.max(e(state.head.high).sub(e(state.head.low)).high);
            let eps=e(h.area).mul(e(h.spec.vertical.and_then(|v|v.floating).ok_or("E_BINDING: actual source free-surface policy")?.error));
            let k=if state.volume.high==0.{0}
                else if inside(state.volume.sub(body),eps.high){2}else{1};
            self.phases[k]=self.phases[k].checked_add(1).ok_or("E_LIMIT: actual dry/partial/full support observations")?;
        }
        for (total,next) in self.terms.iter_mut().zip([pressure,weight,kinetic,solid,water]){
            *total=total.add(next);if !total.defined{return Err("E_NUMERIC: actual conventional cumulative free-surface work or impulse".into());}
        }
        Ok(())
    }
    pub(super) fn receipt(self,authority:buoyancy::Policy,policy:Policy,multi:bool)->Value{
        let mut v=json!({"schema":RECEIPT,"scope":SCOPE,"observedPressureHalfSteps":self.steps,
            "maximumFreeSurfaceHeadErrorMetres":policy.error,"maximumVerticalWorkResidualJoules":authority.work_limit,
            "maximumObservedHeadIntervalMetres":self.head_error,"maximumObservedWaterVolumeResidualCubicMetres":self.maximum_volume,
            "maximumObservedImpulseResidualNewtonSeconds":self.maximum_impulse,"dryPartialAndFullObservedPhaseCounts":self.phases,
            "absoluteVerticalWorkResidualJoules":row(self.absolute),"verticalFluidMomentumClosureClaimed":false,"verticalDragApplied":false});
        if multi{v["reciprocalHorizontalWetColumns"]=json!(true);}
        for (name,value) in TERMS.into_iter().zip(self.terms){v[name]=json!(row(value));}
        v
    }
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||before["scope"]!=SCOPE||after["scope"]!=SCOPE||
        ["maximumFreeSurfaceHeadErrorMetres","maximumVerticalWorkResidualJoules","verticalFluidMomentumClosureClaimed","verticalDragApplied","reciprocalHorizontalWetColumns"]
            .into_iter().any(|key|before[key]!=after[key]){
        return Err("E_BINDING: recovered original free-surface authority changed".into());
    }
    before["observedPressureHalfSteps"]=json!(add_count(&before["observedPressureHalfSteps"],&after["observedPressureHalfSteps"])?);
    for key in ["maximumObservedHeadIntervalMetres","maximumObservedWaterVolumeResidualCubicMetres","maximumObservedImpulseResidualNewtonSeconds"]{
        before[key]=json!(real(&before[key])?.max(real(&after[key])?));
    }
    for k in 0..3{
        let field="dryPartialAndFullObservedPhaseCounts";
        before[field][k]=json!(add_count(&before[field][k],&after[field][k])?);
    }
    for name in TERMS.into_iter().chain(["absoluteVerticalWorkResidualJoules"]){
        let both=directed(&before[name])?.add(directed(&after[name])?);
        if !both.defined{return Err("E_NUMERIC: finite actual staged free-surface impulse or work".into());}
        before[name]=json!(row(both));
    }
    Ok(())
}
pub(super) fn bind(value:&Value,s:Spec,h:buoyancy::Policy,p:Policy,old:Option<buoyancy::Phase>,end:Option<buoyancy::Phase>,
    volume:Range,gravity:f64,elapsed:f64,exterior:Range,area:Range,steps:usize,cells:usize)->Result<()>{
    let old=old.ok_or("E_BINDING: actual original free-surface hull world phase")?;
    let end=end.ok_or("E_BINDING: actual final free-surface hull world phase")?;
    let phase=array(&value["dryPartialAndFullObservedPhaseCounts"])?;
    let mut observed=0usize;
    for cell in phase{observed=observed.checked_add(size(cell)?).ok_or("E_LIMIT: exact staged free-surface phase counts")?;}
    let wanted=steps.checked_mul(3).ok_or("E_LIMIT: complete original wet phase population")?;
    if value["schema"]!=RECEIPT||value["scope"]!=SCOPE||value["verticalFluidMomentumClosureClaimed"]!=false||
        value["verticalDragApplied"]!=false||(if cells>1{value["reciprocalHorizontalWetColumns"]!=true}
            else{!value["reciprocalHorizontalWetColumns"].is_null()})||size(&value["observedPressureHalfSteps"])?!=steps||phase.len()!=3||
        observed!=wanted||
        real(&value["maximumVerticalWorkResidualJoules"])?!=h.work_limit||
        real(&value["maximumFreeSurfaceHeadErrorMetres"])?!=p.error{
        return Err("E_BINDING: exact independently observed dry/partial/full original hull phases".into());
    }
    let force=directed(&value[TERMS[0]])?;let weight=directed(&value[TERMS[1]])?;
    let [k,solid,water]=[directed(&value[TERMS[2]])?,directed(&value[TERMS[3]])?,directed(&value[TERMS[4]])?];
    let load=e(-s.mass).mul(e(gravity));
    let expected_body=e(s.mass).mul(e(end.speed).sub(e(old.speed)));
    let height=e(end.displacement).sub(e(old.displacement));
    let eps=e(s.pressure.impulse_error).mul(e(steps as f64));
    let cumulative=directed(&value["absoluteVerticalWorkResidualJoules"])?;
    let work=k.add(solid).add(water);
    let max_volume=area.mul(e(p.error)).mul(e(2.));
    let max_force=volume.mul(e(s.density)).mul(e(gravity)).mul(e(elapsed));
    let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    if !eps.defined||!overlaps(force,exterior)||force.low< -eps.high||force.high>max_force.high+eps.high||
        !inside(weight.sub(load.mul(e(elapsed))),eps.high)||!inside(force.add(weight).sub(expected_body),eps.high)||
        !overlaps(solid,load.neg().mul(height))||!overlaps(k,e(0.5).mul(expected_body).mul(e(end.speed).add(e(old.speed))))||
        !work.defined||cumulative.low<0.||cumulative.high>h.work_limit||work.low>cumulative.high||work.high< -cumulative.high||
        real(&value["maximumObservedHeadIntervalMetres"])?<0.||real(&value["maximumObservedHeadIntervalMetres"])?>p.error||
        real(&value["maximumObservedWaterVolumeResidualCubicMetres"])?<0.||
        real(&value["maximumObservedWaterVolumeResidualCubicMetres"])?>max_volume.high||
        real(&value["maximumObservedImpulseResidualNewtonSeconds"])?<0.||
        real(&value["maximumObservedImpulseResidualNewtonSeconds"])?>s.pressure.impulse_error{
        return Err("E_EVIDENCE: actual restored wet exterior impulse, weight, owner water-only mass and original hull work disagree".into());
    }
    Ok(())
}
