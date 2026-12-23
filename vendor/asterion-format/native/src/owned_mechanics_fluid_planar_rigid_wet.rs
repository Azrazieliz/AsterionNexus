//! Shared free surfaces for a truly moving six-axis rigid body.
//! Solve real water-only capacity per column; verify spatial pressure
//! against both manufactured caps and actual original wetted outer faces.
use super::*;

pub(super) const SCHEMA:&str="asterion.native-spatial-rigid-free-surface/1";
#[derive(Clone,Copy)]
pub(super) struct Policy{pub error:f64,iterations:usize}
impl Policy{
    pub(super) fn read(record:&Value,grant:&Value)->Result<Option<Self>>{
        if record.is_null(){return Ok(None);}
        let error=real(&record["maximumFreeSurfaceHeadErrorMetres"])?;
        let iterations=size(&record["maximumFreeSurfaceHeadIterations"])?;
        if record["schema"]!=SCHEMA||grant["schema"]!=SCHEMA||record.as_object().is_none_or(|v|v.len()!=3)||
            error<=0.||error>real(&grant["maximumFreeSurfaceHeadErrorMetres"])?||
            iterations==0||iterations>size(&grant["maximumFreeSurfaceHeadIterations"])?{
            return Err("E_SCOPE: original independently admitted finite rigid free-surface head and intersection work".into());
        }
        Ok(Some(Self{error,iterations}))
    }
}
#[derive(Clone,Copy)]
pub(super) struct Wet{pub head:Range,pub volume:Range,pub arm:V,pub floor_moment:Range,pub potential:Range,pub residual:Range}
fn capacity_slope(h:&Hull<'_>,radius:f64)->Result<Range>{
    let d=e(radius).mul(e(2.));
    let width=h.spacing.map(|z|Range::interval(d.low.min(z),d.high.min(z)));
    let open=e(h.area).sub(width[0].mul(width[1]));
    if !open.defined||open.low<=0.{
        return Err("E_EVIDENCE: original spatial hull envelope cannot prove any open surface storage in an occupied column".into());
    }
    Ok(Range::interval(open.low,h.area))
}
pub(super) fn wave_factor(h:&Hull<'_>,radius:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let slope=capacity_slope(h,radius)?;
    let factor=interval::sqrt_range(e(h.area).div(e(slope.low)),b,c)?;
    if !factor.defined||factor.high<1.{return Err("E_EVIDENCE: finite true storage-aware rigid free-surface clock".into());}
    Ok(factor.high)
}
// A directed bounding box from all vertices of the same original
// posed shell. It is an exclusion witness only; any possible wet overlap
// still reaches the independent exact clipping and pressure sweeps.
pub(super) struct Bounds{pose:occupancy::RigidPose,sphere:V,posed:Option<V>}
impl Bounds{
    pub(super) fn new(pose:occupancy::RigidPose,radius:f64)->Result<Self>{
        let sphere=std::array::from_fn(|k|e(pose.centre[k]).add(e(pose.shift[k])).add(Range::interval(-radius,radius)));
        if sphere.iter().any(|q|!q.defined){return Err("E_NUMERIC: valid original spatial column and centre sphere".into());}
        Ok(Self{pose,sphere,posed:None})
    }
    pub(super) fn coarse(&self)->V{self.sphere}
    pub(super) fn tight(&mut self,h:&Hull<'_>,b:&mut Budget,c:&AtomicBool)->Result<V>{
        if let Some(bounds)=self.posed{return Ok(bounds);}
        let pose=self.pose;
    let (source,_,_)=h.geometry.cross_column_authority();
    let centre:V=std::array::from_fn(|k|e(pose.centre[k]).add(e(pose.shift[k])));
    let mut lower=[f64::INFINITY;3];let mut upper=[f64::NEG_INFINITY;3];
    for face in source{for vertex in face{
        b.charge(198,c)?;
        let local=std::array::from_fn(|k|e(vertex[k]).sub(e(pose.centre[k])));
        let world=add(centre,rotate(local,pose.chart));
        if world.iter().any(|q|!q.defined){self.posed=Some(self.sphere);return Ok(self.sphere);}
        for k in 0..3{lower[k]=lower[k].min(world[k].low);upper[k]=upper[k].max(world[k].high);}
    }}
    let bounds=std::array::from_fn(|k|Range::interval(lower[k],upper[k]));
    if bounds.iter().any(|q|!q.defined){self.posed=Some(self.sphere);return Ok(self.sphere);}
    self.posed=Some(bounds);
    Ok(bounds)
    }
}
fn outside(bounds:V,column:occupancy::Column,vertical:usize,head:f64)->bool{
    head<=bounds[vertical].low||column.axes.iter().enumerate().any(|(i,&k)|
        bounds[k].high<column.extents[i][0]||bounds[k].low>column.extents[i][1])
}
pub(super) fn sample(h:&Hull<'_>,bounds:&mut Bounds,radius:f64,cell:usize,base:f64,d:f64,datum:f64,
    p:Policy,b:&mut Budget,c:&AtomicBool)->Result<Wet>{
    if !base.is_finite()||!d.is_finite()||d<0.||!datum.is_finite(){
        return Err("E_EVIDENCE: original finite rigid-body column capacity and water-only depth".into());
    }
    let pose=bounds.pose;
    let area=e(h.area);let q=e(d);let floor=e(base);
    let bare=floor.add(q);let column=h.columns[cell];
    let centre=std::array::from_fn::<_,3,_>(|k|e(pose.centre[k]).add(e(pose.shift[k])));
    let water_potential=|head:Range,moment:Range|area.mul(e(0.5)).mul(head.sub(floor).square()).sub(moment)
        .add(area.mul(q).mul(floor.sub(e(datum))));
    if !bare.defined{return Err("E_NUMERIC: valid original spatial column water head".into());}
    let dry=||Wet{head:bare,volume:e(0.),arm:zeros(),floor_moment:e(0.),potential:water_potential(bare,e(0.)),residual:e(0.)};
    if d==0.||outside(bounds.coarse(),column,h.vertical,bare.high){return Ok(dry());}
    let bounds=bounds.tight(h,b,c)?;
    if outside(bounds,column,h.vertical,bare.high){return Ok(dry());}
    let (source,whole,_)=h.geometry.cross_column_authority();
    let slope=capacity_slope(h,radius)?;
    let [mut lo,mut hi]=[bare.low.max(base),bare.add(whole.div(area)).high];
    if !lo.is_finite()||!hi.is_finite()||hi<lo{return Err("E_NUMERIC: finite original rigid free-surface head bracket".into());}
    b.with_live_scope(|b|{
    let mut prepared=None;
    let mut clip=|height,b:&mut Budget|->Result<[Range;4]>{
        if height<=bounds[h.vertical].low{return Ok([e(0.);4]);}
        if prepared.is_none(){
            prepared=Some(occupancy::RigidWetColumn::prepare(source,column,pose,h.vertical,b,c)?);
        }
        prepared.as_ref().ok_or("E_INVARIANT: exact prepared wet column")?.at_head(height,b,c)
    };
    let residual=|head:Range,occluded:Range|area.mul(head.sub(floor)).sub(occluded).sub(area.mul(q));
    let mut last_clip=None;
    for _ in 0..p.iterations{
        b.charge(126,c)?;
        let centre=lo+0.5*(hi-lo);
        if !(lo<centre&&centre<hi){break;}
        let section=clip(centre,b)?;
        last_clip=Some((centre,section));
        let lost=section[0];
        let r=residual(e(centre),lost);
        let bracket=e(centre).sub(r.div(slope));
        if !bracket.defined{return Err("E_NUMERIC: independently bounded water capacity derivative and residual".into());}
        let z=[lo.max(bracket.low),hi.min(bracket.high)];
        if z[0]>z[1]{return Err("E_EVIDENCE: inconsistent actual rigid free-surface capacity bracket".into());}
        if z==[lo,hi]{break;}
        [lo,hi]=z;
    }
    let head=Range::interval(lo,hi);let width=e(hi).sub(e(lo));
    if !head.defined||!width.defined||width.high>p.error{
        return Err("E_EVIDENCE: actual rigid free-surface head did not converge within signed budget".into());
    }
    let mut final_clip=|height,b:&mut Budget|match last_clip{
        Some((previous,section)) if height==previous=>Ok(section),
        _=>clip(height,b),
    };
    let low=final_clip(lo,b)?;let high=if lo==hi{low}else{final_clip(hi,b)?};
    let middle=mid(head);
    let measured=if middle==lo{low}else if middle==hi{high}else{final_clip(middle,b)?};
    let volume=Range::interval(low[0].low,high[0].high);
    if !volume.defined||volume.low<0.{return Err("E_EVIDENCE: valid monotone clipped rigid wet volume".into());}
    // Signed first moments need not be monotone. All omitted/added wet
    // mass within either bound is limited by the actual shell radius.
    let width=e(high[0].high).sub(e(low[0].low));
    let pad=width.mul(e(radius));
    if !pad.defined||pad.high<0.{return Err("E_NUMERIC: spatial wetted first-moment head uncertainty".into());}
    let arm=std::array::from_fn(|k|measured[k+1].add(Range::interval(-pad.high,pad.high)));
    let moment=arm[h.vertical].add(centre[h.vertical].sub(floor).mul(volume));
    let r=residual(head,volume);
    let grant=area.mul(e(p.error)).mul(e(2.));
    if !moment.defined||moment.high<0.||!grant.defined||!inside(r,grant.high)||r.low>0.||r.high<0.{
        return Err("E_EVIDENCE: exact wetted spatial measure fails independent retained water-only volume and height".into());
    }
    let floor_moment=Range::interval(moment.low.max(0.),moment.high);
    let potential=water_potential(head,floor_moment);
    if !potential.defined{return Err("E_NUMERIC: physical rigid wet gravity potential".into());}
    Ok(Wet{head,volume,arm,floor_moment,potential,residual:r})
    })
}
/// Fully open unit pressure derivative on a section is bounded by the
/// original diameter squared; lever magnitude is bounded by the rigid
/// sphere about the moving COM. No signed arm monotonicity is assumed.
pub(super) fn cap(h:&Hull<'_>,bounds:&mut Bounds,radius:f64,face:&Face,head:Range,b:&mut Budget,c:&AtomicBool)->Result<V>{
    let (source,_,_)=h.geometry.cross_column_authority();
    let normal=h.axes[face.lane];let tangent=h.axes[1-face.lane];
    let outside=|bounds:V|{
        let [x,y,z]=[bounds[normal],bounds[h.vertical],bounds[tangent]];
        face.level<x.low||face.level>x.high||z.high<face.strip[0]||z.low>face.strip[1]||head.high<=y.low
    };
    if outside(bounds.coarse())||outside(bounds.tight(h,b,c)?){return Ok(zeros());}
    let pose=bounds.pose;
    let nominal=mid(head);
    let [force,tangent_arm,vertical_arm]=occupancy::rigid_wet_cap_load(source,normal,face.level,(tangent,face.strip),pose,h.vertical,nominal,b,c)?;
    let spread=head.sub(e(nominal));
    let size=e(radius).mul(e(2.)).square().mul(e(magnitude(spread)));
    let torque_pad=size.mul(e(radius));
    if !spread.defined||!size.defined||!torque_pad.defined{return Err("E_NUMERIC: independent original pressure cap uncertainty".into());}
    let pad=|x:Range,eps:Range|x.add(Range::interval(-eps.high,eps.high));
    Ok([pad(force,size),pad(tangent_arm,torque_pad),pad(vertical_arm,torque_pad)])
}
pub(super) fn surface_area(triangles:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut total=e(0.);
    for face in triangles{
        b.charge(180,c)?;
        let a=std::array::from_fn(|k|e(face[1][k]).sub(e(face[0][k])));
        let z=std::array::from_fn(|k|e(face[2][k]).sub(e(face[0][k])));
        let cr=cross(a,z);
        total=total.add(interval::sqrt_range(cr.iter().fold(e(0.),|r,q|r.add(q.square())),b,c)?.mul(e(0.5)));
    }
    Ok(total)
}
pub(super) fn exterior(h:&Hull<'_>,bounds:&mut Bounds,radius:f64,cell:usize,head:Range,datum:f64,area:Range,
    b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    let (source,_,_)=h.geometry.cross_column_authority();
    let col=h.columns[cell];
    if outside(bounds.coarse(),col,h.vertical,head.high)||outside(bounds.tight(h,b,c)?,col,h.vertical,head.high){
        return Ok(Wrench::zero());
    }
    let pose=bounds.pose;
    let nominal=mid(head);
    let mut result=occupancy::rigid_wet_exterior(source,h.columns[cell],pose,h.vertical,nominal,datum,b,c)?;
    let pad=area.mul(e(magnitude(head.sub(e(nominal)))));
    let arm=(0..3).fold(e(radius),|r,k|r.add(e(magnitude(e(pose.centre[k]).add(e(pose.shift[k]))))));
    let torque=pad.mul(arm);
    if !pad.defined||!torque.defined{return Err("E_NUMERIC: directed actual wet exterior pressure or moment uncertainty".into());}
    result.force=result.force.map(|v|v.add(Range::interval(-pad.high,pad.high)));
    result.moment=result.moment.map(|v|v.add(Range::interval(-torque.high,torque.high)));
    Ok(result)
}
pub(super) fn wire(h:&Hull<'_>,states:&[ColumnPhase],state:State,water:&[[f64;4]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(bytes(states.len(),8192)?)?;
    let mut rows=Vec::new();rows.try_reserve_exact(states.len())?;
    for (i,s) in states.iter().enumerate(){
        b.charge(205,c)?;
        let wet=s.wet.ok_or("E_BINDING: original rotated free-surface state has no retained wet witness")?;
        rows.push(json!({"schema":"asterion.native-floating-hull-wet-state/1","originalCell":h.cells[i],
            "verticalDisplacementMetres":state.height(),"actualWaterOnlyDepthMetres":water[h.cells[i]][0],
            "physicalFreeSurfaceHeadMetres":row(wet.head),"wetOriginalVolumeCubicMetres":row(wet.volume),
            "excludedVerticalFirstMomentRelativeToFloor":row(wet.floor_moment),"waterOnlyCapacityResidualCubicMetres":row(wet.residual),
            "signedWetFirstMomentsAboutMovingMassCentre":wet.arm.map(row)}));
    }
    Ok(json!({"schema":"asterion.native-floating-hull-wet-column-partition/1",
        "verticalDisplacementMetres":state.height(),"actualOriginalColumns":rows}))
}
