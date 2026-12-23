//! An inviscid, fully submerged rigid hull on a fixed vertical bearing.
//! The fixed bearing rejects all translation, so its independent opposite
//! linear impulse does no work. Internal hydrostatic strip torque drives
//! actual angular inertia; native water-column potential pays the work.
//! This is not a free rotor drag model or a global angular momentum claim.
use super::*;
use crate::native_geometry::RationalVertex;

const SCHEMA:&str="asterion.native-hydrostatic-vertical-bearing/1";
const RECEIPT:&str="asterion.independent-hydrostatic-vertical-bearing/1";
#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Phase{pub angle:f64,pub omega:f64}
impl Phase{
    pub(super) fn wire(self)->Value{json!({"angleRadians":self.angle,"angularVelocityRadiansPerSecond":self.omega})}
    pub(super) fn read(record:&Value)->Result<Self>{
        if record.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_BINDING: exact authenticated original vertical bearing phase".into());
        }
        Ok(Self{angle:real(&record["angleRadians"])?,omega:real(&record["angularVelocityRadiansPerSecond"])?})
    }
}
#[derive(Clone,Copy)]
pub(super) struct Policy{
    pivot:[f64;3],inertia:f64,angle:f64,speed:f64,projection:f64,angle_error:f64,impulse:f64,work:f64,
}
impl Policy{
    pub(super) fn read(value:&Value,grants:&Value)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        let grant=&grants["hydrostaticVerticalBearing"];
        let pivot=array(&value["pivotMetres"])?;
        if value["schema"]!=SCHEMA||grant["schema"]!=SCHEMA||value.as_object().is_none_or(|v|v.len()!=9)||pivot.len()!=3{
            return Err("E_SCOPE: original signed inviscid hydrostatic bearing policy and exactly three pivot coordinates".into());
        }
        let signed=|key:&str|->Result<f64>{
            let v=real(&value[key])?;
            if v<=0.||v>real(&grant[key])?{return Err("E_SCOPE: original vertical bearing accuracy or motion exceeds signed grant".into());}
            Ok(v)
        };
        let r=Self{pivot:[real(&pivot[0])?,real(&pivot[1])?,real(&pivot[2])?],
            inertia:real(&value["axialMomentOfInertiaKgMetresSquared"])?,
            angle:signed("maximumAbsAngleRadians")?,speed:signed("maximumAngularSpeedRadiansPerSecond")?,
            projection:signed("maximumProjectionErrorMetres")?,angle_error:signed("maximumAngleRepresentationErrorRadians")?,impulse:signed("maximumAngularImpulseErrorNewtonMetreSeconds")?,
            work:signed("maximumAngularPressureWorkResidualJoules")?};
        if r.inertia<=0.||r.inertia<real(&grant["minimumAxialMomentOfInertiaKgMetresSquared"])?||
            r.inertia>real(&grant["maximumAxialMomentOfInertiaKgMetresSquared"])?{
            return Err("E_SCOPE: admitted positive calibrated axial inertia and single unit-circle chart authority".into());
        }
        Ok(Some(r))
    }
    pub(super) fn check(self,phase:Phase)->Result<()>{
        if !phase.angle.is_finite()||!phase.omega.is_finite()||phase.angle.abs()>self.angle||phase.omega.abs()>self.speed{
            return Err("E_EVIDENCE: actual solved bearing phase exceeds signed angular range or speed".into());
        }
        Ok(())
    }
    fn rotation(self,axis:usize,phase:Phase,b:&mut Budget,c:&AtomicBool)->Result<occupancy::Yaw>{
        self.check(phase)?;
        let half=e(phase.angle).mul(e(0.5));
        let sin=interval::sine_cosine(half,false,b,c)?;
        let cos=interval::sine_cosine(half,true,b,c)?;
        let r=sin.div(cos);
        if !r.defined||cos.low<=0.{return Err("E_NUMERIC: original fixed bearing half-angle stereographic chart".into());}
        let parameter=mid(r);
        let direction=interval::atan2_range(e(parameter),e(1.),b,c)?.mul(e(2.));
        if !inside(direction.sub(e(phase.angle)),self.angle_error){
            return Err("E_EVIDENCE: actual solved native angle disagrees with exact rigid angle representation".into());
        }
        Ok(occupancy::Yaw{pivot:self.pivot,axis,parameter})
    }
}
fn mid(x:Range)->f64{0.5*x.low+0.5*x.high}

pub(super) struct Binding{policy:Policy,points:Vec<([usize;3],[f64;3])>,radius:f64}
impl Binding{
    pub(super) fn read(policy:Policy,name:&str,axis:usize,bindings:&[Value],positions:&[f64],originals:Option<&[Value]>,
        velocity:&[f64],phase:Phase,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let chart=interval::sine_cosine(Range::interval(-policy.angle,policy.angle).mul(e(0.5)),true,b,c)?;
        if !chart.defined||chart.low<=0.{
            return Err("E_SCOPE: admitted bearing chart must avoid the stereographic singularity across its whole signed angular range".into());
        }
        policy.check(phase)?;
        b.with_live_scope(|b|{
            let mut rows=std::collections::BTreeMap::<usize,[Option<usize>;3]>::new();
            for (i,key) in bindings.iter().enumerate(){
                b.charge(42,c)?;
                if key["id"]!=name{continue;}
                let kind=size(&key["axis"])?;
                if kind>=3||key["kind"]!="component"||key["frame"]!="world"||key["unit"]!="m"||
                    (originals.is_none()&&velocity[i]!=0.){
                    return Err("E_BINDING: actual fixed-bearing original native component uses stationary source coordinates and complete axes".into());
                }
                b.reserve(96)?;
                if rows.entry(size(&key["vertex"])?).or_default()[kind].replace(i).is_some(){
                    return Err("E_BINDING: duplicate original vertical-bearing vertex axis".into());
                }
            }
            let mut radius=0f64;let mut points=Vec::new();points.try_reserve_exact(rows.len())?;
            b.reserve(bytes(rows.len(),128)?)?;
            let yaw=policy.rotation(axis,phase,b,c)?;
            for row in rows.into_values(){
                let [Some(a),Some(z),Some(u)]=row else{return Err("E_BINDING: all actual original bearing XYZ coordinates required".into());};
                let ids=[a,z,u];
                let base=|i|if let Some(source)=originals{real(&source[i])}else{Ok(positions[i])};
                let point=[base(a)?,base(z)?,base(u)?];
                let disk=(0..3).filter(|k|*k!=axis).fold(e(0.),|r,k|r.add(e(point[k]).sub(e(policy.pivot[k])).square()));
                let r=interval::sqrt_range(disk,b,c)?;
                if !r.defined{return Err("E_NUMERIC: independently bounded original solid bearing radius".into());}
                radius=radius.max(r.high);
                let actual=project_point(point,yaw,policy,b,c)?;
                if ids.iter().enumerate().any(|(i,&slot)|actual[i]!=positions[slot]){
                    return Err("E_BINDING: recovered original bearing pose does not match actual native coordinates".into());
                }
                points.push((ids,point));
            }
            if points.len()<4||radius<=0.{return Err("E_BINDING: actual finite free bearing needs a nonzero original solid radius".into());}
            Ok(Self{policy,points,radius})
        }).and_then(|route|{
            b.reserve(bytes(route.points.len(),128)?)?;Ok(route)
        })
    }
    pub(super) fn check_rim_speed(&self,phase:Phase,limit:f64)->Result<()>{
        let speed=e(self.radius).mul(e(phase.omega.abs()));
        if !speed.defined||speed.high>limit{
            return Err("E_EVIDENCE: original turning hull point exceeds its signed peripheral speed bound".into());
        }
        Ok(())
    }
    fn disk(&self,k:usize)->Range{e(self.policy.pivot[k]).add(Range::interval(-self.radius,self.radius))}
    pub(super) fn check_domain(&self,h:&Hull<'_>)->Result<()>{
        for k in 0..2{
            let d=self.disk(h.axes[k]);let x=h.columns[0].extents[k][0];let z=h.columns[h.columns.len()-1].extents[k][1];
            if !d.defined||d.low<=x||d.high>=z{
                return Err("E_EVIDENCE: independent original bearing sweep can leave its actual pressure-support rectangle".into());
            }
        }
        Ok(())
    }
    fn clearance(&self,h:&Hull<'_>,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (i,cell) in h.columns.iter().enumerate(){
            b.charge(104,c)?;
            if (0..2).any(|k|{let d=self.disk(h.axes[k]);d.high<cell.extents[k][0]||d.low>cell.extents[k][1]}){continue;}
            let col=h.water_column(i,water,bed)?;
            let [minimum,maximum]=h.extent[h.vertical];
            let above=e(minimum).sub(e(col.original_floor));
            let under=e(col.original_floor).add(e(col.water_depth)).sub(e(maximum));
            if !above.defined||!under.defined||above.low<=0.||under.low<h.spec.minimum{
                return Err("E_EVIDENCE: full original bearing sweep may touch the physical bottom or leave guaranteed submerged clearance".into());
            }
        }
        Ok(())
    }
    pub(super) fn project(&self,phase:Phase,out:&mut [f64],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let yaw=self.policy.rotation(axis,phase,b,c)?;
        for &(ids,point) in &self.points{
            let world=project_point(point,yaw,self.policy,b,c)?;
            for (i,k) in ids.into_iter().enumerate(){
                *out.get_mut(k).ok_or("E_BINDING: complete original rigid-bearing renderer coordinate")?=world[i];
            }
        }
        Ok(())
    }
}
fn project_point(point:[f64;3],yaw:occupancy::Yaw,p:Policy,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
    let source=RationalVertex::yaw_binary64(point,yaw.pivot,yaw.axis,yaw.parameter,b,c)?;
    let (render,proof)=source.presentation(b,c)?;
    let u=e(yaw.parameter);let a=u.square();let scale=e(1.).add(a);
    let s=e(2.).mul(u).div(scale);let co=e(1.).sub(a).div(scale);
    let (i,j)=((yaw.axis+1)%3,(yaw.axis+2)%3);
    let x=e(point[i]).sub(e(yaw.pivot[i]));let z=e(point[j]).sub(e(yaw.pivot[j]));
    let mut observer=point.map(e);
    observer[i]=e(yaw.pivot[i]).add(co.mul(x)).sub(s.mul(z));
    observer[j]=e(yaw.pivot[j]).add(s.mul(x)).add(co.mul(z));
    for k in 0..3{
        if !inside(e(render[k]).sub(observer[k]),p.projection)||!inside(e(render[k]).sub(Range::interval(proof[k][0],proof[k][1])),p.projection){
            return Err("E_EVIDENCE: independent original rigid bearing projection exceeds its signed tolerance".into());
        }
    }
    Ok(render)
}
fn volumes(h:&Hull<'_>,yaw:occupancy::Yaw,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    b.reserve(bytes(h.cells.len(),std::mem::size_of::<Range>())?)?;
    let (source,whole,_)=h.geometry.cross_column_authority();
    let mut values=Vec::new();values.try_reserve_exact(h.columns.len())?;
    let mut covered=e(0.);
    for &cell in &h.columns{
        b.charge(68,c)?;
        let v=occupancy::yaw_volume(source,cell,yaw,b,c)?;
        covered=covered.add(v);values.push(v);
    }
    if !inside(covered.sub(whole),h.spec.volume_error){
        return Err("E_EVIDENCE: true exact original rotated solid partition differs from independent complete volume".into());
    }
    Ok(values)
}
fn heads(h:&Hull<'_>,volumes:&[Range],water:&[[f64;4]],bed:&[f64],datum:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    b.reserve(bytes(h.cells.len(),std::mem::size_of::<Range>())?)?;
    let mut heads=Vec::new();heads.try_reserve_exact(h.cells.len())?;
    for (i,v) in volumes.iter().enumerate(){
        b.charge(68,c)?;
        let q=h.water_column(i,water,bed)?;
        let z=e(q.original_floor).sub(e(datum)).add(e(q.water_depth)).add(v.div(e(h.area)));
        if !z.defined{return Err("E_NUMERIC: actual original pressure head around rotating rigid bearing".into());}
        heads.push(z);
    }
    Ok(heads)
}
pub(super) fn beds(h:&Hull<'_>,route:&Binding,phase:Phase,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    route.clearance(h,water,bed,b,c)?;
    let floors=b.with_live_scope(|b|{
        let yaw=route.policy.rotation(h.vertical,phase,b,c)?;
        let w=volumes(h,yaw,b,c)?;
        b.reserve(bytes(h.cells.len(),8)?)?;
        let (_,_,eps)=h.geometry.cross_column_authority();
        (0..h.cells.len()).map(|i|{
            b.charge(68,c)?;
            let q=h.water_column(i,water,bed)?;
            let shared=w[i].div(e(q.area));
            occupancy::represented_column_floor(q.original_floor,Range::interval(shared.low.max(0.),shared.high),eps)
        }).collect::<Result<Vec<_>>>()
    })?;
    b.reserve(bytes(floors.len(),8)?)?;
    let out=h.bed_for(&floors,bed,b,c)?;
    b.release(bytes(floors.len(),8)?);
    Ok(out)
}
pub(super) fn pressure(h:&Hull<'_>,route:&Binding,before:State,water:&[[f64;4]],bed:&[f64],gravity:f64,dt:f64,
    reconstruct:bool,ledger:&mut super::Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
    route.clearance(h,water,bed,b,c)?;
    let initial=before.yaw.ok_or("E_BINDING: actual native hydrostatic bearing starting angular phase")?;
    let p=route.policy;let s=h.spec;let rg=e(s.density).mul(e(gravity));
    let (source,whole,projection)=h.geometry.cross_column_authority();
    let datum=h.extent[h.vertical][0];
    let mut omega=initial.omega;
    for _ in 0..s.pressure.iterations{
        let next=b.with_live_scope(|b|{
            b.charge(368,c)?;
            let offset=|fraction:f64|e(initial.angle).add(e(dt).mul(e(fraction))
                .mul(e(initial.omega).add(e(omega).sub(e(initial.omega)).mul(e(0.5*fraction)))));
            let centre=Phase{angle:mid(offset(0.5)),omega:0.5*(initial.omega+omega)};
            route.check_rim_speed(centre,s.speed)?;
            let yaw=p.rotation(h.vertical,centre,b,c)?;
            let w=volumes(h,yaw,b,c)?;
            let heads=heads(h,&w,water,bed,datum,b,c)?;
            let mut cap=e(0.);
            for face in &h.faces{
                b.charge(180,c)?;
                let k=face.lane;let j=1-k;
                let arm=occupancy::yaw_section_arm(source,h.axes[k],face.level,(h.axes[j],face.strip,0.),yaw,b,c)?;
                let arm=if h.axes[k]==(h.vertical+1)%3{arm.neg()}else{arm};
                cap=cap.add(arm.mul(heads[face.a].sub(heads[face.z])));
            }
            let cap=cap.mul(rg).mul(e(dt));
            let impulse=e(p.inertia).mul(e(omega).sub(e(initial.omega)));
            let defect=impulse.sub(cap);
            if !defect.defined{return Err("E_NUMERIC: actual original hydraulic cap torque or resultant bearing inertia".into());}
            if !inside(defect,p.impulse){return Ok((None,initial.omega+mid(cap)/p.inertia));}
            let end=Phase{angle:mid(offset(1.)),omega};
            p.check(end)?;
            route.check_rim_speed(end,s.speed)?;
            let sweep=e(initial.angle).add(Range::interval(0.,dt).mul(Range::interval(initial.omega.min(omega),initial.omega.max(omega))));
            if !inside(sweep,p.angle)||!inside(e(end.angle).sub(offset(1.)),p.angle_error)||
                !inside(e(centre.angle).sub(offset(0.5)),p.angle_error){
                return Err("E_EVIDENCE: actual continuous original bearing motion exceeds signed angular range or drift law".into());
            }
            let mut wrench=Wrench::zero();
            for (i,head) in heads.into_iter().enumerate(){
                b.charge(100,c)?;
                wrench=wrench.add(occupancy::yaw_exterior(source,h.columns[i],yaw,head,datum,s.minimum,b,c)?);
            }
            wrench=wrench.mul(rg).mul(e(dt));
            let (i,j)=((h.vertical+1)%3,(h.vertical+2)%3);
            let about_bearing=wrench.moment[h.vertical].sub(e(p.pivot[i]).mul(wrench.force[j]).sub(e(p.pivot[j]).mul(wrench.force[i])));
            let exterior_error=about_bearing.sub(cap);
            let expected_vertical=whole.mul(rg).mul(e(dt));
            let error=wrench.force[h.vertical].sub(expected_vertical);
            if !wrench.defined()||!inside(exterior_error,p.impulse)||!inside(impulse.sub(about_bearing),p.impulse)||!inside(error,s.pressure.impulse_error){
                return Err("E_EVIDENCE: independent original exterior torque, cap-reaction torque, or original occupied-volume buoyancy disagrees".into());
            }
            let a=volumes(h,p.rotation(h.vertical,initial,b,c)?,b,c)?;
            let z=volumes(h,p.rotation(h.vertical,end,b,c)?,b,c)?;
            b.reserve(bytes(h.cells.len(),64)?)?;
            let support=(0..h.cells.len()).map(|i|h.water_column(i,water,bed)).collect::<Result<Vec<_>>>()?;
            let physical=occupancy::exchange(&a,&z,&support,whole,s.density,gravity,s.volume_error,projection,b,c)?;
            let kinetic=e(0.5).mul(impulse).mul(e(omega).add(e(initial.omega)));
            ledger.yaw.observe(impulse,about_bearing,kinetic,physical.prescribed_work,defect,exterior_error,wrench,p)?;
            ledger.observe([e(0.);2],wrench,expected_vertical,[e(0.),e(0.),physical.moved_volume],[e(0.);2],
                std::array::from_fn(|k|if k==h.vertical{error}else{e(0.)}),s.work)?;
            Ok((Some(end),omega))
        })?;
        if let Some(end)=next.0{
            let result=State{yaw:Some(end),..before};
            return Ok((result,if reconstruct{Some(beds(h,route,end,water,bed,b,c)?)}else{None}));
        }
        if omega==next.1||!next.1.is_finite(){break;}
        omega=next.1;
    }
    Err("E_EVIDENCE: actual original pressure torque did not converge within signed native step work".into())
}
const TERMS:[&str;4]=["appliedAngularImpulseNewtonMetreSeconds","observedOriginalExteriorTorqueImpulseNewtonMetreSeconds",
    "angularKineticWorkJoules","reciprocalActualWaterColumnPotentialWorkJoules"];
#[derive(Clone,Copy)]
pub(super) struct Ledger{n:usize,terms:[Range;4],reaction:[Range;3],absolute:Range,implicit:f64,exterior:f64}
impl Ledger{
    pub(super) fn new()->Self{Self{n:0,terms:[e(0.);4],reaction:[e(0.);3],absolute:e(0.),implicit:0.,exterior:0.}}
    fn observe(&mut self,impulse:Range,actual:Range,kinetic:Range,water:Range,defect:Range,error:Range,wrench:Wrench,p:Policy)->Result<()>{
        self.n=self.n.checked_add(1).ok_or("E_LIMIT: actual observed bearing torque holds")?;
        self.implicit=self.implicit.max(magnitude(defect));self.exterior=self.exterior.max(magnitude(error));
        let difference=kinetic.add(water);
        self.absolute=self.absolute.add(e(magnitude(difference)));
        for (value,step) in self.terms.iter_mut().zip([impulse,actual,kinetic,water]){*value=value.add(step);}
        for (r,force) in self.reaction.iter_mut().zip(wrench.force){*r=r.sub(force);}
        if !difference.defined||!self.absolute.defined||self.absolute.high>p.work||
            self.terms.iter().chain(&self.reaction).any(|v|!v.defined){
            return Err("E_EVIDENCE: actual original water potential and bearing kinetic work exceed signed residual".into());
        }
        Ok(())
    }
    pub(super) fn receipt(self,policy:Policy,axis:usize)->Value{
        let mut out=json!({"schema":RECEIPT,"pivotMetres":policy.pivot,"worldAxis":axis,
            "axialMomentOfInertiaKgMetresSquared":policy.inertia,"observedPressureHalfSteps":self.n,
            "maximumAngleRepresentationErrorRadians":policy.angle_error,
            "nativeSolvedRigidKeys":true,"interKeyRigidbodyRendererEquivalenceClaimed":false,
            "maximumAngularImpulseErrorNewtonMetreSeconds":policy.impulse,"maximumAngularPressureWorkResidualJoules":policy.work,
            "hydraulicComponentOfFixedBearingReactionImpulseNewtonSeconds":self.reaction.map(row),
            "bearingWorkJoules":[0.,0.],"absoluteAngularPressureWorkResidualJoules":row(self.absolute),
            "maximumObservedImplicitAngularImpulseError":self.implicit,"maximumObservedExteriorAngularImpulseError":self.exterior,
            "linearAndAngularLiquidMomentumClosureClaimed":false,"authoredFluidDragApplied":false});
        for (key,v) in TERMS.into_iter().zip(self.terms){out[key]=json!(row(v));}
        out
    }
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||["pivotMetres","worldAxis","axialMomentOfInertiaKgMetresSquared",
        "maximumAngularImpulseErrorNewtonMetreSeconds","maximumAngularPressureWorkResidualJoules","bearingWorkJoules",
        "maximumAngleRepresentationErrorRadians","nativeSolvedRigidKeys","interKeyRigidbodyRendererEquivalenceClaimed",
        "linearAndAngularLiquidMomentumClosureClaimed","authoredFluidDragApplied"].into_iter().any(|k|before[k]!=after[k]){
        return Err("E_BINDING: original independently admitted bearing authority changed across native windows".into());
    }
    before["observedPressureHalfSteps"]=json!(add_count(&before["observedPressureHalfSteps"],&after["observedPressureHalfSteps"])?);
    let combined=|a:&Value,z:&Value|->Result<Value>{
        let out=directed(a)?.add(directed(z)?);
        if !out.defined{return Err("E_NUMERIC: finite accumulated original bearing torque, reaction and work".into());}
        Ok(json!(row(out)))
    };
    for key in TERMS.into_iter().chain(["absoluteAngularPressureWorkResidualJoules"]){before[key]=combined(&before[key],&after[key])?;}
    let reaction="hydraulicComponentOfFixedBearingReactionImpulseNewtonSeconds";
    for k in 0..3{before[reaction][k]=combined(&before[reaction][k],&after[reaction][k])?;}
    for key in ["maximumObservedImplicitAngularImpulseError","maximumObservedExteriorAngularImpulseError"]{
        before[key]=json!(real(&before[key])?.max(real(&after[key])?));
    }
    Ok(())
}
pub(super) fn bind(value:&Value,p:Policy,axis:usize,old:Option<Phase>,last:Option<Phase>,exterior:&[Value],moment:&[Value],steps:usize,
    force_tolerance:f64)->Result<()>{
    let old=old.ok_or("E_BINDING: actual original recovered bearing phase")?;
    let last=last.ok_or("E_BINDING: actual terminal recovered bearing phase")?;
    p.check(old)?;p.check(last)?;
    let reaction=array(&value["hydraulicComponentOfFixedBearingReactionImpulseNewtonSeconds"])?;
    if value["schema"]!=RECEIPT||value["pivotMetres"]!=json!(p.pivot)||size(&value["worldAxis"])?!=axis||
        real(&value["axialMomentOfInertiaKgMetresSquared"])?!=p.inertia||size(&value["observedPressureHalfSteps"])?!=steps||
        real(&value["maximumAngularImpulseErrorNewtonMetreSeconds"])?!=p.impulse||
        real(&value["maximumAngleRepresentationErrorRadians"])?!=p.angle_error||
        value["nativeSolvedRigidKeys"]!=true||value["interKeyRigidbodyRendererEquivalenceClaimed"]!=false||
        real(&value["maximumAngularPressureWorkResidualJoules"])?!=p.work||
        value["bearingWorkJoules"]!=json!([0.,0.])||reaction.len()!=3||
        value["linearAndAngularLiquidMomentumClosureClaimed"]!=false||value["authoredFluidDragApplied"]!=false{
        return Err("E_BINDING: actual fixed bearing inertia, world axis and observed pressure work authority".into());
    }
    for k in 0..3{
        if !inside(directed(&reaction[k])?.add(directed(&exterior[k])?),force_tolerance){
            return Err("E_EVIDENCE: actual fixed bearing reaction does not oppose independently measured original exterior force".into());
        }
    }
    let (i,j)=((axis+1)%3,(axis+2)%3);
    let around_pivot=directed(&moment[axis])?.sub(e(p.pivot[i]).mul(directed(&exterior[j])?).sub(e(p.pivot[j]).mul(directed(&exterior[i])?)));
    let true_impulse=e(p.inertia).mul(e(last.omega).sub(e(old.omega)));
    let kinetic=e(0.5).mul(true_impulse).mul(e(old.omega).add(e(last.omega)));
    let work=directed(&value[TERMS[2]])?.add(directed(&value[TERMS[3]])?);
    let cap=directed(&value["absoluteAngularPressureWorkResidualJoules"])?;
    let bound=e(p.impulse).mul(e(steps as f64));
    let actual=directed(&value[TERMS[1]])?;
    let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    if !bound.defined||!overlaps(directed(&value[TERMS[0]])?,true_impulse)||
        !inside(actual.sub(true_impulse),bound.high)||!overlaps(actual,around_pivot)||
        !overlaps(directed(&value[TERMS[2]])?,kinetic)||!work.defined||cap.low<0.||cap.high>p.work||
        work.low>cap.high||work.high< -cap.high||
        ["maximumObservedImplicitAngularImpulseError","maximumObservedExteriorAngularImpulseError"].into_iter()
            .map(|k|real(&value[k])).any(|r|r.map_or(true,|v|v<0.||v>p.impulse)){
        return Err("E_EVIDENCE: restored bearing angle dynamics, true inertia, exterior torque or water work disagree".into());
    }
    Ok(())
}
