//! Six-degree-of-freedom fully submerged inviscid rigid motion with
//! calibrated isotropic or independently realized full material-site inertia.
//! All three translations and arbitrary
//! world angular axes respond to shared hydrostatic columns. Closed-shell
//! cut moments supply the solver, original exterior traction independently
//! verifies it, and real water gravity potential pays the whole body work.
use super::*;
use crate::native_geometry::{orientation_3d,RationalVertex};
use std::cmp::Ordering;
#[path="owned_mechanics_fluid_planar_mass.rs"]mod mass;
#[path="owned_mechanics_fluid_planar_rigid_wet.rs"]mod wet;
#[path="owned_mechanics_fluid_planar_rigid_drag.rs"]mod drag;
#[cfg(test)]
pub(in super::super) use drag::observation_rows;
use mass::{Inertia,Site};

const SCHEMA:&str="asterion.native-spatial-hydrostatic-rigid-body/1";
const RECEIPT:&str="asterion.independent-spatial-hydrostatic-rigid-body/1";
type V=[Range;3];
fn cross(a:V,z:V)->V{std::array::from_fn(|i|{let(j,k)=((i+1)%3,(i+2)%3);a[j].mul(z[k]).sub(a[k].mul(z[j]))})}
fn dot(a:V,z:V)->Range{(0..3).fold(e(0.),|r,k|r.add(a[k].mul(z[k])))}
fn add(a:V,z:V)->V{std::array::from_fn(|k|a[k].add(z[k]))}
fn mid(x:Range)->f64{0.5*x.low+0.5*x.high}
fn zeros()->V{[e(0.);3]}
fn triplet(value:&Value)->Result<[f64;3]>{
    let p=array(value)?;
    if p.len()!=3{return Err("E_BINDING: original finite 3D spatial body vector".into());}
    Ok([real(&p[0])?,real(&p[1])?,real(&p[2])?])
}
#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Phase{pub vertical:f64,pub vertical_speed:f64,chart:[f64;3],angular:[f64;3]}
impl Phase{
    pub(super) fn initial()->Self{Self{vertical:0.,vertical_speed:0.,chart:[0.;3],angular:[0.;3]}}
    pub(super) fn wire(self)->Value{json!({"verticalDisplacementMetres":self.vertical,"verticalVelocityMetresPerSecond":self.vertical_speed,
        "unitQuaternionChart":self.chart,"angularVelocityWorldRadiansPerSecond":self.angular})}
    pub(super) fn read(record:&Value)->Result<Self>{
        if record.as_object().is_none_or(|v|v.len()!=4){return Err("E_BINDING: exact authenticated spatial rigid pose and rates".into());}
        Ok(Self{vertical:real(&record["verticalDisplacementMetres"])?,vertical_speed:real(&record["verticalVelocityMetresPerSecond"])?,
            chart:triplet(&record["unitQuaternionChart"])?,angular:triplet(&record["angularVelocityWorldRadiansPerSecond"])?})
    }
}
#[derive(Clone,Copy)]
pub(super) struct Policy{
    centre:[f64;3],inertia:Inertia,omega:f64,projection:f64,chart:f64,impulse:f64,work:f64,free_surface:Option<wet::Policy>,drag:Option<drag::Policy>,
}
impl Policy{
    pub(super) fn read(value:&Value,grants:&Value,total:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        let calibrated=value["schema"]==mass::SCHEMA;
        let (grant,schema,arity)=if calibrated{(&grants["spatialAnisotropicHydrostaticRigidBody"],mass::SCHEMA,13)}
            else{(&grants["spatialHydrostaticRigidBody"],SCHEMA,8)};
        let free_surface=wet::Policy::read(&value["freeSurface"],&grants["spatialRigidFreeSurface"])?;
        let drag=drag::Policy::read(&value["distributedWetDrag"],&grants["spatialRigidDistributedWetDrag"],b,c)?;
        if value["schema"]!=schema||grant["schema"]!=schema||value.as_object().is_none_or(|v|v.len()!=arity+
            usize::from(free_surface.is_some())+usize::from(drag.is_some())){
            return Err("E_SCOPE: original signed calibrated isotropic or realizable full tensor spatial rigid response".into());
        }
        let signed=|key:&str|->Result<f64>{
            let v=real(&value[key])?;
            if v<=0.||v>real(&grant[key])?{return Err("E_SCOPE: original spatial rigid body tolerance or speed exceeds signed grant".into());}
            Ok(v)
        };
        let centre=triplet(&value["centreOfMassMetres"])?;
        let inertia=if calibrated{Inertia::Calibrated(mass::Calibrated::read(value,grant,centre,total,b,c)?)}
            else{
                let i=real(&value["isotropicMomentOfInertiaKgMetresSquared"])?;
                if i<=0.||i<real(&grant["minimumIsotropicMomentOfInertiaKgMetresSquared"])?||
                    i>real(&grant["maximumIsotropicMomentOfInertiaKgMetresSquared"])?{
                    return Err("E_SCOPE: finite positive originally calibrated isotropic inertia".into());
                }
                Inertia::Isotropic(i)
            };
        let p=Self{centre,inertia,omega:signed("maximumAngularSpeedRadiansPerSecond")?,projection:signed("maximumRigidProjectionErrorMetres")?,
            chart:signed("maximumOrientationChartResidual")?,impulse:signed("maximumAngularImpulseErrorNewtonMetreSeconds")?,
            work:signed("maximumCoupledWorkResidualJoules")?,free_surface,drag};
        Ok(Some(p))
    }
    pub(super) fn free_surface_error(self)->Option<f64>{self.free_surface.map(|p|p.error)}
    pub(super) fn distributed_drag(self,proof:&Value,steps:usize,columns:usize,vertical:usize)->Result<(V,V,Range)>{
        if let Some(p)=self.drag{return drag::bind(&proof["distributedWetDrag"],p,steps,columns,vertical);}
        if !proof["distributedWetDrag"].is_null(){return Err("E_BINDING: unsigned original spatial distributed drag receipt".into());}
        Ok((zeros(),zeros(),e(0.)))
    }
    pub(super) fn check(self,p:Phase)->Result<()>{
        let w=p.angular.map(e);let squared=dot(w,w);
        if p.chart.iter().any(|v|!v.is_finite())||!p.vertical.is_finite()||!p.vertical_speed.is_finite()||
            !squared.defined||squared.high>e(self.omega).square().low{
            return Err("E_EVIDENCE: actual solved spatial angular phase exceeds signed rate/coordinate scope".into());
        }
        Ok(())
    }
}
fn rotate(v:V,chart:[f64;3])->V{
    let u=chart.map(e);let q2=dot(u,u);let d=e(1.).add(q2);let co=e(1.).sub(q2);
    let dot_u=dot(u,v);let cr=cross(u,v);
    std::array::from_fn(|k|co.mul(v[k]).add(e(2.).mul(u[k].mul(dot_u).add(cr[k]))).div(d))
}
fn advance(chart:[f64;3],half_step_omega:V,limit:f64)->Result<[f64;3]>{
    let u=chart.map(e);
    let d=e(1.).sub(dot(half_step_omega,u));
    let numer=add(add(u,half_step_omega),cross(half_step_omega,u));
    let observed=numer.map(|v|v.div(d));
    let result=observed.map(mid);
    if observed.iter().zip(result).any(|(r,q)|!inside(e(q).sub(*r),limit)){
        return Err("E_EVIDENCE: actual Cayley angular solve crossed its chart singularity or exceeded independent rounding error".into());
    }
    Ok(result)
}
pub(super) struct Binding{policy:Policy,points:Vec<([usize;3],[f64;3])>,radius:f64,sites:Vec<Site>}
impl Binding{
    pub(super) fn read(policy:Policy,name:&str,bindings:&[Value],positions:&[f64],originals:Option<&[Value]>,
        velocity:&[f64],h_axes:[usize;2],vertical:usize,phase:State,source:&[Triangle],body_mass:f64,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let rigid=phase.rigid.ok_or("E_BINDING: original spatial hull state")?;
        policy.check(rigid)?;
        let mut shift=[0.;3];shift[vertical]=rigid.vertical;
        for i in 0..2{shift[h_axes[i]]=phase.position[i];}
        let pose=occupancy::RigidPose{centre:policy.centre,chart:rigid.chart,shift};
        let result=b.with_live_scope(|b|->Result<Self>{
            for face in source{
                b.charge(42,c)?;
                if orientation_3d([face[0],face[1],face[2],policy.centre],b,c)?==Ordering::Greater{
                    return Err("E_EVIDENCE: calibrated body mass centre lies outside its actual original convex enclosure".into());
                }
            }
            let mut rows=std::collections::BTreeMap::<usize,[Option<usize>;3]>::new();
            for (i,key) in bindings.iter().enumerate(){
                b.charge(42,c)?;
                if key["id"]!=name{continue;}
                let axis=size(&key["axis"])?;
                if axis>=3||key["kind"]!="component"||key["frame"]!="world"||key["unit"]!="m"||
                    (originals.is_none()&&velocity[i]!=0.){
                    return Err("E_BINDING: a new unforced initial spatial hull needs complete original resting rigid coordinates".into());
                }
                b.reserve(96)?;
                if rows.entry(size(&key["vertex"])?).or_default()[axis].replace(i).is_some(){
                    return Err("E_BINDING: duplicate original spatial hull vertex coordinate".into());
                }
            }
            let mut points=Vec::new();points.try_reserve_exact(rows.len())?;
            b.reserve(bytes(rows.len(),128)?)?;
            let mut radius=0f64;
            let mut inertia_radius=[0f64;3];
            for row in rows.into_values(){
                let [Some(a),Some(z),Some(u)]=row else{return Err("E_BINDING: all original spatial rigid XYZ bindings required".into());};
                let ids=[a,z,u];
                let read=|i|if let Some(source)=originals{real(&source[i])}else{Ok(positions[i])};
                let point=[read(a)?,read(z)?,read(u)?];
                let arm=std::array::from_fn::<_,3,_>(|k|e(point[k]).sub(e(policy.centre[k])));
                let r=interval::sqrt_range(arm.iter().fold(e(0.),|v,p|v.add(p.square())),b,c)?;
                if !r.defined{return Err("E_NUMERIC: original continuously bounded spatial body radius".into());}
                radius=radius.max(r.high);
                for k in 0..3{
                    let perpendicular=arm[(k+1)%3].square().add(arm[(k+2)%3].square());
                    if !perpendicular.defined{return Err("E_NUMERIC: valid original spatial inertia geometry envelope".into());}
                    inertia_radius[k]=inertia_radius[k].max(perpendicular.high);
                }
                let world=project_point(point,pose,policy,b,c)?;
                if ids.iter().enumerate().any(|(k,&i)|world[k]!=positions[i]){
                    return Err("E_BINDING: retained spatial rigid world pose does not match the actual original native mesh".into());
                }
                points.push((ids,point));
            }
            let sites=match policy.inertia{
                Inertia::Calibrated(tensor)=>tensor.verify_sites(&authority["calibratedMassSites"],policy.centre,body_mass,source,b,c)?,
                Inertia::Isotropic(inertia)=>{
                    for maximum in inertia_radius{
                        let upper=e(body_mass).mul(e(maximum));
                        if !upper.defined||inertia>upper.high{
                            return Err("E_EVIDENCE: calibrated isotropic inertia exceeds what any original bounded body mass can realise".into());
                        }
                    }
                    Vec::new()
                }
            };
            if points.len()<4||radius<=0.{return Err("E_BINDING: actual original spatial rigid shape needs nonzero enclosing radius".into());}
            Ok(Self{policy,radius,points,sites})
        })?;
        b.reserve(bytes(result.points.len(),128)?.checked_add(bytes(result.sites.len(),128)?)
            .ok_or("E_LIMIT: retained original spatial source geometry and calibrated material mass witnesses")?)?;
        Ok(result)
    }
    pub(super) fn replay_model(&self,h:&Hull<'_>)->Value{
        json!({"schema":"asterion.native-spatial-rigid-replay-model/1","component":h.name,
            "originalCentreOfMassMetres":self.policy.centre,"verifiedSolidSphereRadiusMetres":self.radius,
            "maximumRigidProjectionErrorMetres":self.policy.projection,"maximumTranslationResidualMetres":h.spec.position_error,
            "maximumQuaternionChartResidual":self.policy.chart})
    }
    pub(super) fn replay_phase(&self,h:&Hull<'_>,state:State)->Result<Value>{
        let pose=self.pose(h,state)?;
        let rigid=state.rigid.ok_or("E_BINDING: actual native spatial phase for replay")?;
        let mut velocity=h.translate(state.velocity);velocity[h.vertical]=rigid.vertical_speed;
        Ok(json!({"displacementWorldMetres":pose.shift,"velocityWorldMetresPerSecond":velocity,
            "unitQuaternionChart":rigid.chart,"angularVelocityWorldRadiansPerSecond":rigid.angular}))
    }
    fn pose(&self,h:&Hull<'_>,state:State)->Result<occupancy::RigidPose>{
        let p=state.rigid.ok_or("E_BINDING: exact retained spatial rigid pose")?;
        self.policy.check(p)?;
        let mut shift=h.translate(state.position);shift[h.vertical]=p.vertical;
        Ok(occupancy::RigidPose{centre:self.policy.centre,chart:p.chart,shift})
    }
    pub(super) fn transport_face_openings(&self,h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],baffles:&grid::BarrierMap,b:&mut Budget,c:&AtomicBool)
        ->Result<grid::HullOpenings>{
        let Some(policy)=self.policy.free_surface else{return Ok(Default::default());};
        let pose=self.pose(h,state)?;
        let (original,_,_)=h.geometry.cross_column_authority();
        let mut bounds=wet::Bounds::new(pose,self.radius)?;
        let world=bounds.coarse();
        let mut result=std::collections::BTreeMap::new();
        let mut cache=std::collections::BTreeMap::new();
        for face in &h.faces{
            b.charge(92,c)?;
            let k=h.axes[face.lane];let t=h.axes[1-face.lane];
            if face.level<world[k].low||face.level>world[k].high||face.strip[1]<world[t].low||face.strip[0]>world[t].high{continue;}
            let mut heads=[e(0.);2];let mut floor=f64::NEG_INFINITY;
            for (i,j) in [face.a,face.z].into_iter().enumerate(){
                let cell=h.cells[j];
                let base=bed[cell];floor=floor.max(base);
                heads[i]=if let Some(&x)=cache.get(&j){x}else{
                    let head=wet::sample(h,&mut bounds,self.radius,j,base,water[cell][0],base,policy,b,c)?.head;
                    b.reserve(128)?;cache.insert(j,head);head
                };
            }
            // The numerical Riemann fan can wet an initially dry neighbor,
            // so its physical carrier cannot be limited to the lower head.
            let head=heads[0].max(heads[1]);
            if head.high<=floor||head.high<=world[h.vertical].low{continue;}
            let width=e(face.strip[1]).sub(e(face.strip[0]));
            let total=width.mul(head.sub(e(floor)).max(e(0.)));
            let clip=|z,b:&mut Budget|occupancy::rigid_wet_section_area(original,k,face.level,(t,face.strip),pose,
                h.vertical,floor,z,b,c);
            let early=clip(head.low,b)?;let late=if head.high==head.low{early}else{clip(head.high,b)?};
            let obstructed=Range::interval(early.low,late.high);
            if !obstructed.defined||!total.defined||obstructed.low>total.high{
                return Err("E_EVIDENCE: original shell section is not inside its admitted physical wet transport ribbon".into());
            }
            if obstructed.high==0.{continue;}
            let directed=if total.low<=0.{Range::interval(0.,1.)}else{
                let open=e(1.).sub(obstructed.div(total));
                Range::interval(open.low.max(0.),open.high.min(1.))
            };
            if !directed.defined{return Err("E_EVIDENCE: independently cut original hull section cannot certify a valid conservative open fraction".into());}
            let key=(face.lane,h.cells[face.a]);
            let lateral=if let Some(wall)=baffles.get(&key){
                let partial=wall.bypass.filter(|shape|shape.exact_plane==Some(face.level))
                    .ok_or("E_EVIDENCE: joint wet-face transport needs an exact original partial stationary baffle")?;
                let [lo,hi]=partial.blocked;
                if wall.allows_overflow||lo<face.strip[0]||hi>face.strip[1]||width.low!=partial.face_width||
                    width.high!=partial.face_width||[face.a,face.z].into_iter().any(|i|bed[h.cells[i]]<wall.bottom)||
                    head.high>wall.top{
                    return Err("E_EVIDENCE: actual baffle and rigid hull do not share one verified full-height wet ribbon".into());
                }
                // Cutting the ACTUAL original shell over the baffle's
                // exact strip at the upper wet-head enclosure bounds every
                // admitted common wetted area, not only an intersection
                // of their smoothed scalar flow fractions.
                let common=occupancy::rigid_wet_section_area(original,k,face.level,(t,partial.blocked),pose,
                    h.vertical,floor,head.high,b,c)?;
                Some((partial,common))
            }else{None};
            b.reserve(160)?;
            result.insert(key,grid::HullOpening::verified(directed,lateral)?);
        }
        Ok(result)
    }
    pub(super) fn project(&self,h:&Hull<'_>,state:State,out:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let pose=self.pose(h,state)?;
        for &(ids,p) in &self.points{
            let world=project_point(p,pose,self.policy,b,c)?;
            for (k,i) in ids.into_iter().enumerate(){*out.get_mut(i).ok_or("E_BINDING: actual original spatial rigid renderer coordinate")?=world[k];}
        }
        Ok(())
    }
    pub(super) fn check(&self,h:&Hull<'_>,state:State,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let p=state.rigid.ok_or("E_BINDING: actual solved spatial body motion")?;
        let linear=[state.velocity[0],state.velocity[1],p.vertical_speed].map(e);
        let omega=p.angular.map(e);
        let norm=|r:V,b:&mut Budget|interval::sqrt_range(r.iter().fold(e(0.),|v,p|v.add(p.square())),b,c);
        let maximum=norm(linear,b)?.add(norm(omega,b)?.mul(e(self.radius)));
        if !maximum.defined||maximum.high>h.spec.speed{
            return Err("E_EVIDENCE: physical spatial rigid hull exceeds signed surface point speed".into());
        }
        Ok(())
    }
    pub(super) fn wave_factor(&self,h:&Hull<'_>,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        if self.policy.free_surface.is_some(){wet::wave_factor(h,self.radius,b,c)}else{Ok(1.)}
    }
    pub(super) fn transport_potential(&self,h:&Hull<'_>,state:State,cell:usize,floor:f64,depth:[f64;2],datum:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;2]>>{
        let Some(p)=self.policy.free_surface else{return Ok(None);};
        let Ok(i)=h.cells.binary_search(&cell)else{return Ok(None);};
        let pose=self.pose(h,state)?;
        let mut bounds=wet::Bounds::new(pose,self.radius)?;
        let mut physical=|q,b:&mut Budget|->Result<Range>{
            let v=wet::sample(h,&mut bounds,self.radius,i,floor,q,datum,p,b,c)?.potential;
            if floor<datum||!v.defined||v.high<0.{return Err("E_EVIDENCE: valid actual rotated wet water transport gravity potential".into());}
            Ok(Range::interval(v.low.max(0.),v.high))
        };
        let a=physical(depth[0],b)?;
        let z=if depth[0]==depth[1]{a}else{physical(depth[1],b)?};
        Ok(Some([a,z]))
    }
    fn clearance(&self,h:&Hull<'_>,shift:V,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let extent=std::array::from_fn::<_,3,_>(|k|e(self.policy.centre[k]).add(shift[k]).add(Range::interval(-self.radius,self.radius)));
        if extent.iter().any(|p|!p.defined)||(0..2).any(|k|{let r=extent[h.axes[k]];
            r.low<=h.columns[0].extents[k][0]||r.high>=h.columns[h.columns.len()-1].extents[k][1]}){
            return Err("E_EVIDENCE: whole rotating hull may leave original hydraulic containment at a continuous path point".into());
        }
        clear_stationary_obstacles(extent,&h.stationary_obstacles,b,c)?;
        for (i,col) in h.columns.iter().enumerate(){
            b.charge(110,c)?;
            if (0..2).any(|k|extent[h.axes[k]].high<col.extents[k][0]||extent[h.axes[k]].low>col.extents[k][1]){continue;}
            let q=h.water_column(i,water,bed)?;
            let r=extent[h.vertical];
            let above=e(r.low).sub(e(q.original_floor));
            let clearance=e(q.original_floor).add(e(q.water_depth)).sub(e(r.high));
            if !above.defined||above.low<=0.||!clearance.defined||
                (self.policy.free_surface.is_none()&&clearance.low<h.spec.minimum){
                return Err("E_EVIDENCE: exact sphere-bounded spatial rotation may hit floor or leave fully submerged original liquid".into());
            }
        }
        Ok(())
    }
}
// Exact physical replay integrates a linear velocity and uses a proper
// rotation. The entire displacement lies in this outward interval,
// independently of any intermediate rendered or transport sample.
fn hold_translation(old:[f64;3],end:[f64;3],v0:[f64;3],v1:[f64;3],dt:f64)->V{
    std::array::from_fn(|k|{
        let r=e(old[k]).add(Range::interval(0.,dt).mul(Range::interval(v0[k].min(v1[k]),v0[k].max(v1[k]))));
        if r.defined{Range::interval(r.low.min(end[k]),r.high.max(end[k]))}else{r}
    })
}
fn clear_stationary_obstacles(extent:V,obstacles:&[V],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for obstacle in obstacles{
        b.charge(96,c)?;
        if !(0..3).any(|k|extent[k].defined&&obstacle[k].defined&&
            (extent[k].high<obstacle[k].low||obstacle[k].high<extent[k].low)){
            return Err("E_EVIDENCE: continuous physical hold may intersect an original stationary baffle".into());
        }
    }
    Ok(())
}
#[cfg(test)]
#[test]
fn original_stationary_baffle_checks_whole_rigid_hold_not_only_both_keys(){
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
    let box_at=|shift:V|shift.map(|x|x.add(Range::interval(-0.03125,0.03125)));
    let wall=[[e(0.125),Range::interval(-0.25,0.25),Range::interval(-0.25,0.25)]];
    let still=[e(0.);3];
    assert!(clear_stationary_obstacles(box_at(still),&wall,&mut b,&c).is_ok());
    // x(t)= t*(1-t) leaves and returns to the same admitted key.
    let sweep=hold_translation([0.;3],[0.;3],[1.,0.,0.],[-1.,0.,0.],1.);
    assert!(clear_stationary_obstacles(box_at(sweep),&wall,&mut b,&c).is_err());
    let far=[[e(0.125),Range::interval(0.5,0.75),Range::interval(-0.25,0.25)]];
    assert!(clear_stationary_obstacles(box_at(sweep),&far,&mut b,&c).is_ok());
}
fn project_point(p:[f64;3],pose:occupancy::RigidPose,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
    let source=RationalVertex::rigid_chart_binary64(p,pose.centre,pose.chart,b,c)?;
    let (render,proof)=source.presentation(b,c)?;
    let relative=rotate(std::array::from_fn(|k|e(p[k]).sub(e(pose.centre[k]))),pose.chart);
    let result=std::array::from_fn::<_,3,_>(|k|render[k]+pose.shift[k]);
    for k in 0..3{
        let target=e(pose.centre[k]).add(relative[k]).add(e(pose.shift[k]));
        let measured=Range::interval(proof[k][0],proof[k][1]).add(e(pose.shift[k]));
        if !inside(e(result[k]).sub(target),policy.projection)||!inside(e(result[k]).sub(measured),policy.projection){
            return Err("E_EVIDENCE: actual native spatial pose disagrees with independently evaluated proper rotation".into());
        }
    }
    Ok(result)
}
#[derive(Clone,Copy)]
struct ColumnPhase{volume:Range,head:Range,potential:Range,wet:Option<wet::Wet>}
fn columns(h:&Hull<'_>,route:&Binding,pose:occupancy::RigidPose,water:&[[f64;4]],bed:&[f64],datum:f64,bounds:&mut Option<wet::Bounds>,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<ColumnPhase>>{
    b.reserve(bytes(h.cells.len(),std::mem::size_of::<ColumnPhase>())?)?;
    let (source,whole,_)=h.geometry.cross_column_authority();
    let mut values=Vec::new();values.try_reserve_exact(h.columns.len())?;
    let mut total=e(0.);
    for (i,&col) in h.columns.iter().enumerate(){
        b.charge(205,c)?;
        let p=h.water_column(i,water,bed)?;
        if let Some(policy)=route.policy.free_surface{
            let bounds=bounds.as_mut().ok_or("E_INVARIANT: floating column support needs original posed bounds")?;
            let clipped=wet::sample(h,bounds,route.radius,i,p.original_floor,p.water_depth,datum,policy,b,c)?;
            values.push(ColumnPhase{volume:clipped.volume,head:clipped.head,potential:clipped.potential,wet:Some(clipped)});
            total=total.add(clipped.volume);
            continue;
        }
        let [volume,moment]=occupancy::rigid_column(source,col,pose,h.vertical,p.original_floor,b,c)?;
        let rise=volume.div(e(p.area)).add(e(p.water_depth));
        let relative=e(p.original_floor).sub(e(datum));
        let head=rise.add(relative);
        let potential=e(p.area).mul(e(0.5)).mul(rise.square()).sub(moment)
            .add(e(p.area).mul(e(p.water_depth)).mul(relative));
        total=total.add(volume);
        if !head.defined||!potential.defined{return Err("E_EVIDENCE: actual spatial rotor water-only gravity potential".into());}
        values.push(ColumnPhase{volume,head,potential,wet:None});
    }
    let allowed=if let Some(policy)=route.policy.free_surface{
        let extra=e(h.area).mul(e(policy.error)).mul(e(2.)).mul(e(h.cells.len()as f64)).add(e(h.spec.volume_error));
        extra.defined&&total.defined&&total.low>=0.&&total.high<=whole.high+extra.high
    }else{inside(total.sub(whole),h.spec.volume_error)};
    if !allowed{
        return Err("E_EVIDENCE: exact original rotated solid partition differs from independent closed volume".into());
    }
    Ok(values)
}
/// Independent original first moments, derived without any column caps
/// or exterior pressure. The potential works even for heterogeneous mass:
/// the geometric centre of buoyancy need not be the calibrated mass centre.
fn original_volume_moment(source:&[Triangle],centre:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<V>{
    let origin=source[0][0];
    let d=std::array::from_fn(|k|e(origin[k]).sub(e(centre[k])));
    let mut moment=zeros();
    for face in source{
        b.charge(216,c)?;
        let [a,z,t]=face.map(|p|std::array::from_fn(|k|e(p[k]).sub(e(origin[k]))));
        let volume=dot(a,cross(z,t)).div(e(6.));
        let centroid=add(d,add(add(a,z),t).map(|p|p.mul(e(0.25))));
        moment=add(moment,centroid.map(|p|p.mul(volume)));
    }
    Ok(moment)
}
fn cap_load(h:&Hull<'_>,route:&Binding,pose:occupancy::RigidPose,columns:&[ColumnPhase],rho_g:Range,whole:Range,original_moment:V,
    bounds:&mut Option<wet::Bounds>,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    let (source,_,_)=h.geometry.cross_column_authority();
    let mut vertical=zeros();vertical[h.vertical]=e(1.);
    let (volume,wet_arm)=if route.policy.free_surface.is_some(){
        let mut m=zeros();let mut v=e(0.);
        for state in columns{
            let q=state.wet.ok_or("E_BINDING: original spatial partial-liquid load requires wet volume and displaced centroid")?;
            v=v.add(q.volume);m=add(m,q.arm);
        }
        (v,m)
    }else{(whole,rotate(original_moment,pose.chart))};
    let mut force=vertical.map(|p|p.mul(volume));
    let mut moment=cross(wet_arm,vertical);
    for face in &h.faces{
        b.charge(154,c)?;
        let normal=h.axes[face.lane];let tangent=h.axes[1-face.lane];
        let left=columns[face.a].head;let right=columns[face.z].head;
        let delta=left.sub(right);
        if delta.low==0.&&delta.high==0.{continue;}
        let [cap_force,tangent_arm,vertical_arm]=if route.policy.free_surface.is_some(){
            // The one signed section per side gives force and the two
            // pressure-weighted arms from the same exact clipped ring.
            let bounds=bounds.as_mut().ok_or("E_INVARIANT: floating cap support needs original posed bounds")?;
            let a=wet::cap(h,bounds,route.radius,face,left,b,c)?;
            let z=wet::cap(h,bounds,route.radius,face,right,b,c)?;
            std::array::from_fn(|i|a[i].sub(z[i]))
        }else{
            let section=|arm,b:&mut Budget|->Result<Range>{
                Ok(occupancy::rigid_section(source,normal,face.level,(tangent,face.strip),pose,arm,b,c)?.mul(delta))
            };
            [section(None,b)?,section(Some(tangent),b)?,section(Some(h.vertical),b)?]
        };
        let mut arm=zeros();arm[tangent]=tangent_arm;arm[h.vertical]=vertical_arm;
        let mut n=zeros();n[normal]=e(1.);
        moment=add(moment,cross(arm,n));
        force[normal]=force[normal].add(cap_force);
    }
    let out=Wrench{force,moment}.mul(rho_g);
    if !out.defined(){return Err("E_EVIDENCE: finite independently resolved spatial cap load".into());}
    Ok(out)
}
pub(super) fn beds(h:&Hull<'_>,route:&Binding,phase:State,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    render(h,route,phase,water,bed,false,b,c).map(|p|p.0)
}
pub(super) fn render(h:&Hull<'_>,route:&Binding,phase:State,water:&[[f64;4]],bed:&[f64],witness:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<f64>,Value)>{
    let pose=route.pose(h,phase)?;
    route.clearance(h,pose.shift.map(e),water,bed,b,c)?;
    let (floors,witness)=b.with_live_scope(|b|->Result<_>{
        let mut bounds=route.policy.free_surface.map(|_|wet::Bounds::new(pose,route.radius)).transpose()?;
        let cells=columns(h,route,pose,water,bed,0.,&mut bounds,b,c)?;
        b.reserve(bytes(h.cells.len(),8)?)?;
        let (_,_,eps)=h.geometry.cross_column_authority();
        let floors=(0..h.cells.len()).map(|i|{
            b.charge(68,c)?;
            let q=h.water_column(i,water,bed)?;
            let rise=cells[i].volume.div(e(q.area));
            let floor=occupancy::represented_column_floor(q.original_floor,Range::interval(rise.low.max(0.),rise.high),eps)?;
            if let (Some(w),Some(p))=(cells[i].wet,route.policy.free_surface){
                if !inside(e(floor).add(e(q.water_depth)).sub(w.head),eps+p.error){
                    return Err("E_EVIDENCE: actual rigid water renderer does not retain independent free-surface head".into());
                }
            }
            Ok(floor)
        }).collect::<Result<Vec<_>>>()?;
        let wire=if witness&&route.policy.free_surface.is_some(){wet::wire(h,&cells,phase,water,b,c)?}else{Value::Null};
        Ok((floors,wire))
    })?;
    b.reserve(bytes(floors.len(),8)?)?;
    if !witness.is_null(){b.reserve(bytes(floors.len(),8192)?)?;}
    let out=h.bed_for(&floors,bed,b,c)?;
    b.release(bytes(floors.len(),8)?);
    Ok((out,witness))
}
/// Independent staged relation between the original spatial mass-centre
/// witness and the separately retained per-column physical floor moment.
pub(super) fn verify_wet_moments(value:&Value,base:&[Value],cells:&[Value],vertical:usize,phase:State,p:Policy,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let rows=array(&value["actualOriginalColumns"])?;
    if rows.len()!=cells.len(){return Err("E_BINDING: complete original rigid wet moment census".into());}
    let centre=e(p.centre[vertical]).add(e(phase.height()));
    for (wire,cell) in rows.iter().zip(cells){
        b.charge(264,c)?;
        let xyz=array(&wire["signedWetFirstMomentsAboutMovingMassCentre"])?;
        if xyz.len()!=3{return Err("E_BINDING: complete original signed spatial wet first moment".into());}
        let arm=[directed(&xyz[0])?,directed(&xyz[1])?,directed(&xyz[2])?];
        let volume=directed(&wire["wetOriginalVolumeCubicMetres"])?;
        let floor=real(&base[size(cell)?])?;
        let stored=directed(&wire["excludedVerticalFirstMomentRelativeToFloor"])?;
        let physical=arm[vertical].add(centre.sub(e(floor)).mul(volume));
        if !stored.defined||!physical.defined||stored.low>physical.high||stored.high<physical.low||
            (volume.high==0.&&arm.iter().any(|v|v.low>0.||v.high<0.)){
            return Err("E_EVIDENCE: restored spatial wetted first moments disagree with moving mass centre and original floor".into());
        }
    }
    Ok(())
}
pub(super) fn pressure(h:&Hull<'_>,route:&Binding,before:State,water:&mut [[f64;4]],bed:&[f64],gravity:f64,dt:f64,
    reconstruct:bool,ledger:&mut super::Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
    let old=before.rigid.ok_or("E_BINDING: exact original spatial rigid phase")?;
    let old_pose=route.pose(h,before)?;
    let p=route.policy;let s=h.spec;let rho_g=e(s.density).mul(e(gravity));let weight=e(-s.mass).mul(e(gravity)).mul(e(dt));
    let (source,whole,_)=h.geometry.cross_column_authority();
    let datum=bed.iter().copied().fold(f64::INFINITY,f64::min);
    b.charge(bytes(bed.len(),12)?,c)?;
    let mut v0=h.translate(before.velocity);v0[h.vertical]=old.vertical_speed;
    let original_moment=if p.free_surface.is_none(){original_volume_moment(source,p.centre,b,c)?}else{zeros()};
    let surface=if p.free_surface.is_some(){wet::surface_area(source,b,c)?}else{e(0.)};
    let [mut velocity,mut omega]=[v0,old.angular];
    for _ in 0..s.pressure.iterations{
        let (solved,next_v,next_w)=b.with_live_scope(|b|->Result<(Option<(State,Option<drag::Exchange>)>,[f64;3],[f64;3])>{
            b.charge(425,c)?;
            let sample=|fraction:f64,b:&mut Budget|->Result<State>{
                let t=e(dt).mul(e(fraction));
                let at=|x:f64,z:f64|e(x).add(e(z).sub(e(x)).mul(e(fraction*0.5)));
                let x=std::array::from_fn::<_,3,_>(|k|e(old_pose.shift[k]).add(t.mul(at(v0[k],velocity[k]))));
                let chart=advance(old.chart,std::array::from_fn(|k|t.mul(e(0.5)).mul(at(old.angular[k],omega[k]))),p.chart)?;
                let position=x.map(mid);
                if x.iter().zip(position).any(|(r,v)|!inside(e(v).sub(*r),s.position_error)){
                    return Err("E_EVIDENCE: actual six-axis load drift exceeds signed original position residual".into());
                }
                let linear=std::array::from_fn::<_,3,_>(|k|if fraction==1.{velocity[k]}else{0.5*(v0[k]+velocity[k])});
                let angular=std::array::from_fn(|k|if fraction==1.{omega[k]}else{0.5*(old.angular[k]+omega[k])});
                let phase=State{position:h.axes.map(|k|position[k]),velocity:h.axes.map(|k|linear[k]),rigid:Some(Phase{
                    vertical:position[h.vertical],vertical_speed:linear[h.vertical],chart,angular}),..before};
                h.check(phase)?;route.check(h,phase,b,c)?;
                Ok(phase)
            };
            let middle=sample(0.5,b)?;
            let pose=route.pose(h,middle)?;
            route.clearance(h,pose.shift.map(e),water,bed,b,c)?;
            let mut bounds=p.free_surface.map(|_|wet::Bounds::new(pose,route.radius)).transpose()?;
            let fluid=columns(h,route,pose,water,bed,datum,&mut bounds,b,c)?;
            let expected=cap_load(h,route,pose,&fluid,rho_g,whole,original_moment,&mut bounds,b,c)?.mul(e(dt));
            let coupling=if let Some(scope)=p.drag{Some(drag::evaluate(h,route,pose,middle,&fluid,water,dt,scope,b,c)?)}else{None};
            let drag_force=coupling.as_ref().map_or_else(zeros,|d|d.body);
            let drag_torque=coupling.as_ref().map_or_else(zeros,|d|d.angular);
            let mut linear=add(expected.force,drag_force);linear[h.vertical]=linear[h.vertical].add(weight);
            let total_torque=add(expected.moment,drag_torque);
            let dv=std::array::from_fn::<_,3,_>(|k|e(s.mass).mul(e(velocity[k]).sub(e(v0[k]))));
            let proposed=if p.inertia.scalar().is_some(){None}else{Some(sample(1.,b)?)};
            let end_phase=if let Some(prediction)=proposed{
                prediction.rigid.ok_or("E_BINDING: attempted terminal world angular-momentum phase")?
            }else{Phase{angular:omega,..old}};
            let dw=p.inertia.change(old,end_phase);
            let er=std::array::from_fn::<_,3,_>(|k|dv[k].sub(linear[k]));
            let err=std::array::from_fn::<_,3,_>(|k|dw[k].sub(total_torque[k]));
            if er.iter().any(|r|!inside(*r,s.pressure.impulse_error))||err.iter().any(|r|!inside(*r,p.impulse)){
                let v=std::array::from_fn(|k|v0[k]+mid(linear[k])/s.mass);
                let w=p.inertia.candidate(old,end_phase,total_torque,b,c)?;
                return Ok((None,v,w));
            }
            let next=if let Some(proposed)=proposed{proposed}else{sample(1.,b)?};
            let end=route.pose(h,next)?;
            let sweep=hold_translation(old_pose.shift,end.shift,v0,velocity,dt);
            route.clearance(h,sweep,water,bed,b,c)?;
            let mut measured=Wrench::zero();
            for (i,w) in fluid.iter().enumerate(){
                b.charge(102,c)?;
                measured=measured.add(if w.wet.is_some(){
                    let bounds=bounds.as_mut().ok_or("E_INVARIANT: floating exterior needs original posed bounds")?;
                    wet::exterior(h,bounds,route.radius,i,w.head,datum,surface,b,c)?
                }else{occupancy::rigid_exterior(source,h.columns[i],pose,h.vertical,w.head,datum,s.minimum,b,c)?});
            }
            measured=measured.mul(rho_g).mul(e(dt));
            let measured_centre=std::array::from_fn(|k|e(p.centre[k]).add(e(pose.shift[k])));
            let centre_arm=cross(measured_centre,measured.force);
            let torque=add(measured.moment,centre_arm.map(Range::neg));
            let discrepancy=std::array::from_fn::<_,3,_>(|k|measured.force[k].sub(expected.force[k]));
            let moment_error=std::array::from_fn::<_,3,_>(|k|torque[k].sub(expected.moment[k]));
            if !measured.defined()||(0..3).any(|k|!inside(discrepancy[k],s.pressure.impulse_error)||
                !inside(moment_error[k],p.impulse)||!inside(dw[k].sub(torque[k].add(drag_torque[k])),p.impulse)||
                !inside(dv[k].sub(measured.force[k].add(drag_force[k]).add(if k==h.vertical{weight}else{e(0.)})),s.pressure.impulse_error)){
                return Err("E_EVIDENCE: independently observed true original six-DOF exterior force or torque disagrees with cap closure".into());
            }
            let mut old_bounds=p.free_surface.map(|_|wet::Bounds::new(old_pose,route.radius)).transpose()?;
            let mut end_bounds=p.free_surface.map(|_|wet::Bounds::new(end,route.radius)).transpose()?;
            let a=columns(h,route,old_pose,water,bed,datum,&mut old_bounds,b,c)?;
            let z=columns(h,route,end,water,bed,datum,&mut end_bounds,b,c)?;
            let delta=a.iter().zip(&z).fold(e(0.),|v,(a,z)|v.add(z.potential.sub(a.potential))).mul(rho_g);
            let moved=a.iter().zip(&z).fold(e(0.),|r,(a,z)|{
                let moved=z.volume.sub(a.volume);
                r.add(Range::interval(moved.low.max(0.),moved.high.max(0.)))
            });
            let work_linear=dot(dv,std::array::from_fn(|k|e(velocity[k]).add(e(v0[k])).mul(e(0.5))));
            let work_angular=p.inertia.kinetic_change(old,end_phase);
            let sample=if p.inertia.angular_work_limit().is_some(){
                let (l0,t0)=mass::measure_points(&route.sites,p.centre,old,b,c)?;
                let (l1,t1)=mass::measure_points(&route.sites,p.centre,end_phase,b,c)?;
                let observed=add(l1,l0.map(Range::neg));
                if (0..3).any(|k|!inside(observed[k].sub(dw[k]),p.impulse)||!inside(observed[k].sub(torque[k].add(drag_torque[k])),p.impulse)){
                    return Err("E_EVIDENCE: independent positive mass-site kinematics contradict calibrated inertial angular momentum or original exterior torque".into());
                }
                let actual=t1.sub(t0);
                let power=dot(add(torque,drag_torque),std::array::from_fn(|k|e(old.angular[k]).add(e(omega[k])).mul(e(0.5))));
                Some((actual.sub(work_angular),actual.sub(power)))
            }else{None};
            let work_gravity=e(s.mass).mul(e(gravity)).mul(e(end.shift[h.vertical]).sub(e(old_pose.shift[h.vertical])));
            if let (Some(d),Some(scope))=(&coupling,p.drag){ledger.rigid.drag.observe(d,scope)?;}
            let body_drag_work=coupling.as_ref().map_or(e(0.),|d|d.body_work);
            ledger.rigid.observe(dv,dw,torque,centre_arm,[work_linear,work_angular,work_gravity,delta],weight,moment_error,err,sample,body_drag_work,p)?;
            let buoy=expected.force[h.vertical];
            let buoy=Range::interval(buoy.low.max(0.),buoy.high);
            ledger.observe(h.axes.map(|k|dv[k].sub(drag_force[k])),measured,buoy,[e(0.),e(0.),moved],h.axes.map(|k|er[k]),discrepancy,s.work)?;
            Ok((Some((next,coupling)),velocity,omega))
        })?;
        if let Some((next,coupling))=solved{
            let retained=bytes(coupling.as_ref().map_or(0,|d|d.updates.capacity()),64)?;
            b.reserve(retained)?;
            let result=if reconstruct{Some(beds(h,route,next,water,bed,b,c)?)}else{None};
            if let Some(coupling)=coupling{
                b.charge(bytes(coupling.updates.len(),48)?,c)?;
                coupling.apply(water)?;
            }
            b.release(retained);
            return Ok((next,result));
        }
        if (next_v==velocity&&next_w==omega)||next_v.iter().chain(&next_w).any(|v|!v.is_finite()){break;}
        velocity=next_v;omega=next_w;
    }
    Err("E_EVIDENCE: true coupled spatial pressure impulse did not converge within signed budget".into())
}
const VECTORS:[&str;4]=["appliedLinearImpulseNewtonSeconds","appliedAngularImpulseNewtonMetreSeconds",
    "observedOriginalExteriorTorqueAboutMovingCentre","observedWorldCentreCrossExteriorImpulse"];
const WORK:[&str;5]=["translationalKineticWorkJoules","angularKineticWorkJoules",
    "bodyGravitationalPotentialWorkJoules","reciprocalActualWaterPotentialWorkJoules","bodyWeightImpulseNewtonSeconds"];
#[derive(Clone,Copy)]
pub(super) struct Ledger{n:usize,vectors:[V;4],work:[Range;5],absolute:Range,implicit:f64,actual:f64,point_checks:usize,point_work:Range,point_power:Range,drag:drag::Ledger}
impl Ledger{
    pub(super) fn new()->Self{Self{n:0,vectors:[zeros();4],work:[e(0.);5],absolute:e(0.),implicit:0.,actual:0.,point_checks:0,point_work:e(0.),point_power:e(0.),drag:drag::Ledger::new()}}
    fn observe(&mut self,linear:V,angular:V,torque:V,centre_arm:V,terms:[Range;4],weight:Range,real_error:V,nominal:V,point:Option<(Range,Range)>,drag_work:Range,p:Policy)->Result<()>{
        self.n=self.n.checked_add(1).ok_or("E_LIMIT: observed original six-DOF pressure holds")?;
        match (point,p.inertia.angular_work_limit()){
            (Some((work,power)),Some(limit))=>{
                self.point_checks=self.point_checks.checked_add(1).ok_or("E_LIMIT: actual independent material site angular observations")?;
                self.point_work=self.point_work.add(e(magnitude(work)));
                self.point_power=self.point_power.add(e(magnitude(power)));
                if !work.defined||!power.defined||!self.point_work.defined||!self.point_power.defined||
                    self.point_work.high>limit||self.point_power.high>limit{
                    return Err("E_EVIDENCE: independent material site energy or actual exterior angular work exceeds calibrated grant".into());
                }
            }
            (None,None)=>{},
            _=>return Err("E_BINDING: anisotropic rigid response omitted or substituted independent material-site kinematic checks".into()),
        }
        self.implicit=self.implicit.max(nominal.into_iter().map(magnitude).fold(0.,f64::max));
        self.actual=self.actual.max(real_error.into_iter().map(magnitude).fold(0.,f64::max));
        for (u,z) in self.vectors.iter_mut().zip([linear,angular,torque,centre_arm]){*u=add(*u,z);}
        for (a,z) in self.work.iter_mut().zip(terms.into_iter().chain([weight])){*a=a.add(z);}
        let error=terms.into_iter().fold(e(0.),Range::add).sub(drag_work);
        self.absolute=self.absolute.add(e(magnitude(error)));
        if !error.defined||!self.absolute.defined||self.absolute.high>p.work||
            self.vectors.iter().flatten().chain(&self.work).any(|p|!p.defined){
            return Err("E_EVIDENCE: independently observed spatial rigid and true water potential violate shared pressure-work grant".into());
        }
        Ok(())
    }
    pub(super) fn receipt(self,policy:Policy)->Value{
        let mut v=json!({"schema":RECEIPT,"originalCentreOfMassMetres":policy.centre,
            "observedPressureHalfSteps":self.n,
            "maximumAngularImpulseErrorNewtonMetreSeconds":policy.impulse,"maximumCoupledWorkResidualJoules":policy.work,
            "absoluteCoupledWorkResidualJoules":row(self.absolute),"maximumObservedImplicitAngularImpulseError":self.implicit,
            "maximumObservedExteriorAngularImpulseError":self.actual,"legacyPlanarWorkFieldsNotApplicable":true,
             "linearAndAngularLiquidMomentumClosureClaimed":false,"interKeyRigidbodyRendererEquivalenceClaimed":false,
            "interKeyRigidNumericalReplayRetained":true});
        if let Some(p)=policy.free_surface{v["freeSurface"]=json!({"schema":wet::SCHEMA,"headToleranceMetres":p.error});}
        if let Some(p)=policy.drag{v["distributedWetDrag"]=self.drag.wire(p);}
        if let Some(i)=policy.inertia.scalar(){v["isotropicMomentOfInertiaKgMetresSquared"]=json!(i);}
        else{
            v["calibratedTensor"]=policy.inertia.evidence();
            v["independentMassSiteAngularWork"]=json!({"observedPressureHalfSteps":self.point_checks,
                "absoluteSiteVersusTensorKineticResidualJoules":row(self.point_work),
                "absoluteSiteVersusOriginalExteriorPowerResidualJoules":row(self.point_power)});
        }
        for (name,values) in VECTORS.into_iter().zip(self.vectors){v[name]=json!(values.map(row));}
        for (name,value) in WORK.into_iter().zip(self.work){v[name]=json!(row(value));}
        v
    }
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||
        ["originalCentreOfMassMetres", "isotropicMomentOfInertiaKgMetresSquared","calibratedTensor","freeSurface","maximumAngularImpulseErrorNewtonMetreSeconds",
            "maximumCoupledWorkResidualJoules","legacyPlanarWorkFieldsNotApplicable","linearAndAngularLiquidMomentumClosureClaimed",
            "interKeyRigidbodyRendererEquivalenceClaimed","interKeyRigidNumericalReplayRetained"].into_iter().any(|k|before[k]!=after[k]){
        return Err("E_BINDING: original independently admitted spatial rigid authority changed at recovery".into());
    }
    before["observedPressureHalfSteps"]=json!(add_count(&before["observedPressureHalfSteps"],&after["observedPressureHalfSteps"])?);
    let sum=|a:&Value,z:&Value|->Result<Value>{
        let r=directed(a)?.add(directed(z)?);
        if !r.defined{return Err("E_NUMERIC: valid cumulative spatial force, torque or work".into());}
        Ok(json!(row(r)))
    };
    for key in VECTORS{for k in 0..3{before[key][k]=sum(&before[key][k],&after[key][k])?;}}
    for key in WORK.into_iter().chain(["absoluteCoupledWorkResidualJoules"]){before[key]=sum(&before[key],&after[key])?;}
    if !before["distributedWetDrag"].is_null()||!after["distributedWetDrag"].is_null(){
        drag::merge(&mut before["distributedWetDrag"],&after["distributedWetDrag"])?;
    }
    let after_point=&after["independentMassSiteAngularWork"];
    if !before["independentMassSiteAngularWork"].is_null()||!after_point.is_null(){
        let a=before.get_mut("independentMassSiteAngularWork").ok_or("E_BINDING: missing staged calibrated mass-site observation")?;
        a["observedPressureHalfSteps"]=json!(add_count(&a["observedPressureHalfSteps"],&after_point["observedPressureHalfSteps"])?);
        for key in ["absoluteSiteVersusTensorKineticResidualJoules","absoluteSiteVersusOriginalExteriorPowerResidualJoules"]{
            a[key]=sum(&a[key],&after_point[key])?;
        }
    }
    for key in ["maximumObservedImplicitAngularImpulseError","maximumObservedExteriorAngularImpulseError"]{
        before[key]=json!(real(&before[key])?.max(real(&after[key])?));
    }
    Ok(())
}
pub(super) fn bind(value:&Value,p:Policy,s:Spec,old:State,end:State,axes:[usize;2],vertical:usize,
    exterior:&[Value],moment:&[Value],gravity:f64,elapsed:f64,steps:usize,columns:usize,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let pa=old.rigid.ok_or("E_BINDING: exact original spatial rigid starting phase")?;
    let pz=end.rigid.ok_or("E_BINDING: exact terminal spatial rigid phase")?;
    p.check(pa)?;p.check(pz)?;
    if value["schema"]!=RECEIPT||size(&value["observedPressureHalfSteps"])?!=steps||
        value["originalCentreOfMassMetres"]!=json!(p.centre)||
        value["freeSurface"]!=p.free_surface.map_or(Value::Null,|q|json!({"schema":wet::SCHEMA,"headToleranceMetres":q.error}))||
        value["isotropicMomentOfInertiaKgMetresSquared"]!=json!(p.inertia.scalar())||value["calibratedTensor"]!=p.inertia.evidence()||
        real(&value["maximumAngularImpulseErrorNewtonMetreSeconds"])?!=p.impulse||real(&value["maximumCoupledWorkResidualJoules"])?!=p.work||
        value["legacyPlanarWorkFieldsNotApplicable"]!=true||value["linearAndAngularLiquidMomentumClosureClaimed"]!=false||
        value["interKeyRigidbodyRendererEquivalenceClaimed"]!=false||value["interKeyRigidNumericalReplayRetained"]!=true{
        return Err("E_BINDING: actual bound spatial rigid inertia and original six-DOF pressure schedule".into());
    }
    let vector=|key:&str|->Result<V>{
        let r=array(&value[key])?;
        if r.len()!=3{return Err("E_BINDING: exact retained spatial rigid world vector length".into());}
        Ok([directed(&r[0])?,directed(&r[1])?,directed(&r[2])?])
    };
    let [lin,ang,ext,arm]=[vector(VECTORS[0])?,vector(VECTORS[1])?,vector(VECTORS[2])?,vector(VECTORS[3])?];
    let (drag_force,drag_torque,drag_work)=p.distributed_drag(value,steps,columns,vertical)?;
    let load=e(-s.mass).mul(e(gravity));
    let wd=directed(&value[WORK[4]])?;
    let mut before=[0.;3];let mut after=[0.;3];
    for (i,&k) in axes.iter().enumerate(){before[k]=old.velocity[i];after[k]=end.velocity[i];}
    before[vertical]=pa.vertical_speed;after[vertical]=pz.vertical_speed;
    let lin_rhs=std::array::from_fn::<_,3,_>(|k|e(s.mass).mul(e(after[k]).sub(e(before[k]))));
    let ang_rhs=p.inertia.change(pa,pz);
    let lin_e=e(s.pressure.impulse_error).mul(e(steps as f64));
    let ang_e=e(p.impulse).mul(e(steps as f64));
    let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    if !lin_e.defined||!ang_e.defined||!inside(wd.sub(load.mul(e(elapsed))),lin_e.high){
        return Err("E_EVIDENCE: source-clock weight impulse or spatial cumulative numerical tolerance".into());
    }
    for k in 0..3{
        if !overlaps(lin[k],lin_rhs[k])||!overlaps(ang[k],ang_rhs[k])||
            !inside(ext[k].add(drag_torque[k]).sub(ang_rhs[k]),ang_e.high)||!overlaps(ext[k].add(arm[k]),directed(&moment[k])?)||
            !inside(directed(&exterior[k])?.add(if k==vertical{wd}else{e(0.)}).add(drag_force[k]).sub(lin_rhs[k]),lin_e.high){
            return Err("E_EVIDENCE: actual terminal spatial velocity or moving-centre exterior torque violates signed impulse".into());
        }
    }
    let body=dot(lin_rhs,std::array::from_fn(|k|e(0.5).mul(e(after[k]).add(e(before[k])))));
    let spin=p.inertia.kinetic_change(pa,pz);
    if let Some(limit)=p.inertia.angular_work_limit(){
        let owned=&value["independentMassSiteAngularWork"];
        let work=directed(&owned["absoluteSiteVersusTensorKineticResidualJoules"])?;
        let power=directed(&owned["absoluteSiteVersusOriginalExteriorPowerResidualJoules"])?;
        if size(&owned["observedPressureHalfSteps"])?!=steps||work.low<0.||power.low<0.||work.high>limit||power.high>limit{
            return Err("E_BINDING: original staged independent angular-work scope, count or numerical grant changed".into());
        }
        b.with_live_scope(|b|->Result<()>{
            let samples=mass::sites(&source["calibratedMassSites"],size(&value["calibratedTensor"]["siteCount"])?,b,c)?;
            let (a,t)=mass::measure_points(&samples,p.centre,pa,b,c)?;
            let (z,q)=mass::measure_points(&samples,p.centre,pz,b,c)?;
            if (0..3).any(|k|!inside(z[k].sub(a[k]).sub(ang_rhs[k]),ang_e.high))||
                !inside(q.sub(t).sub(spin),limit){
                return Err("E_EVIDENCE: restored spatial angular motion differs from independent original material mass-site kinematics".into());
            }
            Ok(())
        })?;
    }else if !value["independentMassSiteAngularWork"].is_null(){
        return Err("E_BINDING: isotropic rigid path has no calibrated material mass-site work authority".into());
    }
    let height=load.neg().mul(e(pz.vertical).sub(e(pa.vertical)));
    let [l,a,g,u]=[directed(&value[WORK[0]])?,directed(&value[WORK[1]])?,directed(&value[WORK[2]])?,directed(&value[WORK[3]])?];
    let net=l.add(a).add(g).add(u).sub(drag_work);
    let w=directed(&value["absoluteCoupledWorkResidualJoules"])?;
    if !overlaps(body,l)||!overlaps(spin,a)||!overlaps(height,g)||!net.defined||w.low<0.||w.high>p.work||
        net.low>w.high||net.high< -w.high||
        ["maximumObservedImplicitAngularImpulseError","maximumObservedExteriorAngularImpulseError"].into_iter()
            .map(|k|real(&value[k])).any(|r|r.map_or(true,|v|v<0.||v>p.impulse)){
        return Err("E_EVIDENCE: actual restored spatial kinetic, gravitational or water potential work is inconsistent".into());
    }
    Ok(())
}
