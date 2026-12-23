//! Distributed horizontal viscous drag between the moving original
//! wetted solid and actual finite water-only cell masses. The solver
//! uses both first and second material moments, never a fictitious
//! effective torque lever. No vertical liquid momentum or cell spin is
//! inferred from the depth-averaged discharges.
use super::*;
#[path="owned_mechanics_fluid_planar_drag_calibration.rs"]mod calibration;
#[cfg(test)]
pub(in super::super::super) use calibration::fixtures::observation_rows;

const SCHEMA:&str="asterion.native-spatial-rigid-distributed-wet-drag/1";
const RECEIPT:&str="asterion.independent-spatial-rigid-distributed-wet-drag/1";
#[derive(Clone,Copy)]
pub(super) struct Policy{gamma:f64,momentum:f64,energy:f64,directional:Option<calibration::Calibration>}
impl Policy{
    pub(super) fn read(value:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        let calibrated=!value["directionalCalibration"].is_null();
        if value["schema"]!=SCHEMA||grant["schema"]!=SCHEMA||value.as_object().is_none_or(|p|p.len()!=4+usize::from(calibrated)){
            return Err("E_SCOPE: original spatial body distributed wet drag must be separately signed".into());
        }
        let read=|key:&str|->Result<f64>{
            let z=real(&value[key])?;
            if z<=0.||z>real(&grant[key])?{return Err("E_SCOPE: actual spatial distributed drag coefficient or proof bound exceeds signed admission".into());}Ok(z)
        };
        let gamma=read("wetDragKgPerSecondAtFullImmersion")?;
        let directional=calibration::Calibration::read(&value["directionalCalibration"],&grant["directionalCalibration"],gamma,b,c)?;
        Ok(Some(Self{gamma,momentum:read("maximumLocalMomentumResidualNewtonSeconds")?,
            energy:read("maximumCumulativeWorkResidualJoules")?,directional}))
    }
}
#[derive(Clone,Copy)]
pub(super) struct CellUpdate{cell:usize,discharge:[f64;2]}
pub(super) struct Exchange{
    pub body:V,pub angular:V,fluid:V,pub body_work:Range,fluid_work:Range,dissipation:Range,
    residual:Range,pub updates:Vec<CellUpdate>,
}
impl Exchange{
    fn empty()->Self{Self{body:zeros(),angular:zeros(),fluid:zeros(),body_work:e(0.),fluid_work:e(0.),dissipation:e(0.),residual:e(0.),updates:Vec::new()}}
    pub(super) fn apply(&self,water:&mut [[f64;4]])->Result<()>{
        for q in &self.updates{
            if q.cell>=water.len(){return Err("E_BINDING: complete actual reciprocal wet drag cell destination".into());}
        }
        for q in &self.updates{water[q.cell][1]=q.discharge[0];water[q.cell][3]=q.discharge[1];}
        Ok(())
    }
}
fn inside_moment(m:occupancy::DragMoments,wet:Option<wet::Wet>,whole:Range,radius:f64)->Result<occupancy::DragMoments>{
    let Some(w)=wet else{return Ok(m);};
    // The exact representative head is surrounded by a monotone actual
    // wet-volume enclosure. Added or removed mass bounds every moment:
    // |r_i|<=R and |r_i r_j|<=R² on the original rigid geometry.
    let extra=w.volume.sub(m.volume);
    let delta=e(magnitude(extra));
    let pad=delta.mul(e(radius));let quadratic=pad.mul(e(radius));
    if !extra.defined||!pad.defined||!quadratic.defined||w.volume.high>whole.high+delta.high{
        return Err("E_EVIDENCE: finite physically bounded wetted drag moment enclosure".into());
    }
    Ok(occupancy::DragMoments{volume:w.volume,
        first:m.first.map(|r|r.add(Range::interval(-pad.high,pad.high))),
        second:m.second.map(|row|row.map(|r|r.add(Range::interval(-quadratic.high,quadratic.high))))})
}
/// The signed material tensor generally has cross-axis terms after
/// actual body rotation. Solve both opposing finite water velocities
/// together, preserving the exact integrated original wet lever moments.
fn directional(h:&Hull<'_>,row:[f64;4],mass:Range,m:occupancy::DragMoments,scale:Range,velocity:V,w:V,
    tensor:[[Range;2];2],radius:f64,p:Policy,out:&mut Exchange,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    b.charge(2100,c)?;
    let basis:[V;2]=std::array::from_fn(|i|{
        let mut v=zeros();v[h.axes[i]]=e(1.);
        // e_j dot (w cross r) = (e_j cross w) dot r.
        cross(v,w)
    });
    let mat=|r:[Range;2]|-> [Range;2]{tensor.map(|d|d[0].mul(r[0]).add(d[1].mul(r[1])))};
    let angular=basis.map(|v|dot(v,m.first));
    let conserved=[1,3];
    let local=h.axes.map(|i|velocity[i]);
    let old=conserved.map(|i|e(row[i]).div(e(row[0])));
    let slipped=std::array::from_fn(|i|m.volume.mul(local[i].sub(old[i])).add(angular[i]));
    let alpha=scale.div(mass);
    let k=e(0.5).mul(alpha).mul(m.volume);
    let [[a,x],[y,z]]=tensor.map(|r|r.map(|v|k.mul(v)));
    let (a,z)=(a.add(e(1.)),z.add(e(1.)));
    let determinant=a.mul(z).sub(x.mul(y));
    let rhs=mat(slipped).map(|v|v.mul(alpha));
    if !determinant.defined||determinant.low<=0.{
        return Err("E_EVIDENCE: directional finite water-mass midpoint solve has no independent positive pivot".into());
    }
    let response=[z.mul(rhs[0]).sub(x.mul(rhs[1])).div(determinant),a.mul(rhs[1]).sub(y.mul(rhs[0])).div(determinant)];
    if response.iter().any(|v|!v.defined){
        return Err("E_EVIDENCE: finite actual directional water response is not resolved".into());
    }
    let new=std::array::from_fn::<_,2,_>(|i|row[conserved[i]]+row[0]*mid(response[i]));
    let midpoint=std::array::from_fn::<_,2,_>(|i|e(new[i]).add(e(row[conserved[i]])).mul(e(0.5)).div(e(row[0])));
    let base=std::array::from_fn::<_,2,_>(|i|local[i].sub(midpoint[i]));
    p.directional.ok_or("E_BINDING: original directional tensor requires its calibrated operating domain")?
        .check_operating_slip(base,w,radius,b,c)?;
    let mean=std::array::from_fn(|i|m.volume.mul(base[i]).add(angular[i]));
    let impulse=mat(mean).map(|r|r.mul(scale));
    let lever:[V;2]=std::array::from_fn(|i|std::array::from_fn(|k|m.first[k].mul(base[i]).add(dot(m.second[k],basis[i]))));
    for (i,&axis) in h.axes.iter().enumerate(){
        let actual=e(h.area).mul(e(h.spec.density)).mul(e(new[i]).sub(e(row[conserved[i]])));
        if !inside(actual.sub(impulse[i]),p.momentum){
            return Err("E_EVIDENCE: actual anisotropic coupled depth discharge violates independently integrated reciprocal impulse".into());
        }
        out.fluid[axis]=out.fluid[axis].add(actual);
        out.body[axis]=out.body[axis].sub(impulse[i]);
        out.fluid_work=out.fluid_work.add(actual.mul(midpoint[i]));
        let loading=std::array::from_fn(|k|tensor[i][0].mul(lever[0][k]).add(tensor[i][1].mul(lever[1][k])).mul(scale));
        let mut unit=zeros();unit[axis]=e(1.);
        out.angular=add(out.angular,cross(loading,unit).map(Range::neg));
    }
    // Independent quadratic law: solve uses only first moments. Test
    // dissipation with the entire second moment of the original wet
    // volume and both cross-direction products of the slip field.
    let mut diss=e(0.);
    for i in 0..2{for j in 0..2{
        let transformed=m.second.map(|row|dot(row,basis[j]));
        let correlation=m.volume.mul(base[i]).mul(base[j]).add(base[i].mul(angular[j]))
            .add(base[j].mul(angular[i])).add(dot(basis[i],transformed));
        diss=diss.add(tensor[i][j].mul(correlation));
    }}
    let diss=diss.mul(scale);
    if !diss.defined||diss.high<0.{return Err("E_EVIDENCE: independently measured calibrated directional drag must dissipate nonnegative energy".into());}
    out.dissipation=out.dissipation.add(Range::interval(diss.low.max(0.),diss.high));
    Ok(new)
}
/// Integrate the affine rigid surface velocity field over each actual
/// nearest cell's wetted material. The finite cell mass is coupled by a
/// closed-form midpoint solve, conditional on the current body candidate.
pub(super) fn evaluate(h:&Hull<'_>,route:&Binding,pose:occupancy::RigidPose,middle:State,columns:&[ColumnPhase],water:&[[f64;4]],dt:f64,
    p:Policy,b:&mut Budget,c:&AtomicBool)->Result<Exchange>{
    let phase=middle.rigid.ok_or("E_BINDING: actual midpoint spatial drag phase")?;
    let w=phase.angular.map(e);let velocity=h.translate(middle.velocity).map(e);
    let (triangles,whole,_)=h.geometry.cross_column_authority();
    let scale=e(dt).div(whole);let gain=scale.mul(e(p.gamma));
    let tensor=p.directional.map(|q|q.project(pose,h.axes,b,c)).transpose()?;
    if !gain.defined||gain.low<=0.{return Err("E_EVIDENCE: signed actual finite distributed viscous gain".into());}
    let mut out=Exchange::empty();
    b.reserve(bytes(columns.len(),64)?)?;
    out.updates.try_reserve_exact(columns.len())?;
    for (i,column) in columns.iter().enumerate(){
        b.charge(780,c)?;
        if column.volume.high==0.{continue;}
        let cell=h.cells[i];let row=water[cell];
        let mass=e(row[0]).mul(e(h.area)).mul(e(h.spec.density));
        if !mass.defined||mass.low<=0.{return Err("E_EVIDENCE: drag cannot act through absent actual water-only cell mass".into());}
        let measured=occupancy::rigid_drag_moments(triangles,h.columns[i],pose,h.vertical,column.wet.map(|v|mid(v.head)),b,c)?;
        let m=inside_moment(measured,column.wet,whole,route.radius)?;
        if !m.volume.defined||m.volume.low>column.volume.high||m.volume.high<column.volume.low{
            return Err("E_EVIDENCE: independent material drag roster omits or duplicates actual occupied wet volume".into());
        }
        if let Some(tensor)=tensor{
            let discharge=directional(h,row,mass,m,scale,velocity,w,tensor,route.radius,p,&mut out,b,c)?;
            out.updates.push(CellUpdate{cell,discharge});
            continue;
        }
        let mut new=[0.;2];
        let mut delivered=zeros();
        for (lane,axis) in h.axes.into_iter().enumerate(){
            let(i,j)=((axis+1)%3,(axis+2)%3);
            let storage=1+lane*2;
            let old=e(row[storage]).div(e(row[0]));
            // Integral of the angular part of the slip, and the
            // actual unaveraged point lever for its torque.
            let spin=w[i].mul(m.first[j]).sub(w[j].mul(m.first[i]));
            let alpha=gain.div(mass);
            let response=alpha.mul(m.volume.mul(velocity[axis].sub(old)).add(spin))
                .div(e(1.).add(e(0.5).mul(alpha).mul(m.volume)));
            new[lane]=row[storage]+row[0]*mid(response);
            let fluid_delta=e(h.area).mul(e(h.spec.density)).mul(e(new[lane]).sub(e(row[storage])));
            let fluid_mid=e(new[lane]).add(e(row[storage])).mul(e(0.5)).div(e(row[0]));
            let base=velocity[axis].sub(fluid_mid);
            let opposing=m.volume.mul(base).add(spin).mul(gain);
            if !response.defined||!inside(fluid_delta.sub(opposing),p.momentum){
                return Err("E_EVIDENCE: actual updated liquid discharge does not reciprocate independently integrated wetted rigid drag".into());
            }
            // Use the independently integrated law for the body; verify
            // the actual binary64 liquid response, rather than forcing it.
            delivered[axis]=opposing;
            out.fluid[axis]=out.fluid[axis].add(fluid_delta);
            out.fluid_work=out.fluid_work.add(fluid_delta.mul(fluid_mid));
            let lever:V=std::array::from_fn(|k|m.first[k].mul(base).add(w[i].mul(m.second[k][j]))
                .sub(w[j].mul(m.second[k][i])).mul(gain));
            let mut direction=zeros();direction[axis]=e(1.);
            let opposite=cross(lever,direction);
            out.angular=add(out.angular,opposite.map(Range::neg));
            let quadratic=m.volume.mul(base.square()).add(e(2.).mul(base).mul(spin))
                .add(w[i].square().mul(m.second[j][j])).add(w[j].square().mul(m.second[i][i]))
                .sub(e(2.).mul(w[i]).mul(w[j]).mul(m.second[i][j])).mul(gain);
            if !quadratic.defined||quadratic.high<0.{
                return Err("E_EVIDENCE: actual material slip, integrated independently, must dissipate nonnegative energy".into());
            }
            out.dissipation=out.dissipation.add(Range::interval(quadratic.low.max(0.),quadratic.high));
        }
        out.body=add(out.body,delivered.map(Range::neg));
        out.updates.push(CellUpdate{cell,discharge:new});
    }
    out.body_work=dot(out.body,velocity).add(dot(out.angular,w));
    out.residual=out.body_work.add(out.fluid_work).add(out.dissipation);
    let cap=e(p.momentum).mul(e(out.updates.len()as f64));
    if !cap.defined||!inside(out.residual,p.energy)||(0..3).any(|k|!inside(out.body[k].add(out.fluid[k]),cap.high)){
        return Err("E_EVIDENCE: independently measured spatial distributed drag violates reciprocal momentum or positive work dissipation".into());
    }
    Ok(out)
}
const TERMS:[&str;4]=["bodyKineticWorkJoules","liquidKineticWorkJoules","dissipatedEnergyJoules","absoluteWorkResidualJoules"];
const VECTORS:[&str;3]=["bodyImpulseNewtonSeconds","liquidImpulseNewtonSeconds","bodyAngularImpulseNewtonMetreSeconds"];
#[derive(Clone,Copy)]
pub(super) struct Ledger{count:usize,cells:usize,terms:[Range;4],vectors:[V;3]}
impl Ledger{
    pub(super) fn new()->Self{Self{count:0,cells:0,terms:[e(0.);4],vectors:[zeros();3]}}
    pub(super) fn observe(&mut self,q:&Exchange,p:Policy)->Result<()>{
        self.count=self.count.checked_add(1).ok_or("E_LIMIT: actual spatial viscous half-step population")?;
        self.cells=self.cells.checked_add(q.updates.len()).ok_or("E_LIMIT: actual admitted distributed wet exchange partners")?;
        for (a,z) in self.terms.iter_mut().zip([q.body_work,q.fluid_work,q.dissipation,e(magnitude(q.residual))]){*a=a.add(z);}
        for (a,z) in self.vectors.iter_mut().zip([q.body,q.fluid,q.angular]){*a=add(*a,z);}
        if self.terms[3].high>p.energy||self.terms.iter().chain(self.vectors.iter().flatten()).any(|v|!v.defined){
            return Err("E_EVIDENCE: real original distributed drag exceeds total independent dissipation residual grant".into());
        }
        Ok(())
    }
    pub(super) fn wire(self,p:Policy)->Value{
        let mut v=json!({"schema":RECEIPT,"observedPressureHalfSteps":self.count,"observedWetCellPairs":self.cells,
            "wetDragKgPerSecondAtFullImmersion":p.gamma,"maximumLocalMomentumResidualNewtonSeconds":p.momentum,
            "maximumCumulativeWorkResidualJoules":p.energy,"fluidAngularMomentumClosureClaimed":false,
            "verticalFluidMomentumIntroduced":false});
        if let Some(q)=p.directional{v["directionalCalibration"]=q.evidence();}
        for (k,r) in TERMS.into_iter().zip(self.terms){v[k]=json!(row(r));}
        for (k,r) in VECTORS.into_iter().zip(self.vectors){v[k]=json!(r.map(row));}
        v
    }
}
pub(super) fn merge(a:&mut Value,z:&Value)->Result<()>{
    if a.is_null()&&z.is_null(){return Ok(());}
    if a["schema"]!=RECEIPT||z["schema"]!=RECEIPT||
        ["wetDragKgPerSecondAtFullImmersion","maximumLocalMomentumResidualNewtonSeconds","maximumCumulativeWorkResidualJoules",
            "fluidAngularMomentumClosureClaimed","verticalFluidMomentumIntroduced","directionalCalibration"].into_iter().any(|k|a[k]!=z[k]){
        return Err("E_BINDING: exact original distributed viscous authority changed across recovered windows".into());
    }
    for k in ["observedPressureHalfSteps","observedWetCellPairs"]{a[k]=json!(add_count(&a[k],&z[k])?);}
    let combine=|a:&Value,z:&Value|->Result<Value>{
        let out=directed(a)?.add(directed(z)?);
        if !out.defined{return Err("E_NUMERIC: finite cumulative distributed wet drag observations".into());}
        Ok(json!(row(out)))
    };
    for k in TERMS{a[k]=combine(&a[k],&z[k])?;}
    for k in VECTORS{for i in 0..3{a[k][i]=combine(&a[k][i],&z[k][i])?;}}
    Ok(())
}
pub(super) fn bind(v:&Value,p:Policy,steps:usize,columns:usize,vertical:usize)->Result<(V,V,Range)>{
    let pairs=size(&v["observedWetCellPairs"])?;
    if v["schema"]!=RECEIPT||size(&v["observedPressureHalfSteps"])?!=steps||
        pairs>steps.checked_mul(columns).ok_or("E_LIMIT: original pressure × wet cell census")?||
        real(&v["wetDragKgPerSecondAtFullImmersion"])?!=p.gamma||
        real(&v["maximumLocalMomentumResidualNewtonSeconds"])?!=p.momentum||
        real(&v["maximumCumulativeWorkResidualJoules"])?!=p.energy||v["fluidAngularMomentumClosureClaimed"]!=false||
        v["verticalFluidMomentumIntroduced"]!=false||v["directionalCalibration"]!=p.directional.map_or(Value::Null,|q|q.evidence()){
        return Err("E_BINDING: actual restored distributed drag grant, half holds or liquid authority disagrees".into());
    }
    let vec=|k:&str|->Result<V>{
        let r=array(&v[k])?;
        if r.len()!=3{return Err("E_BINDING: actual restored distributed drag spatial vector".into());}
        Ok([directed(&r[0])?,directed(&r[1])?,directed(&r[2])?])
    };
    let [body,water,angular]=[vec(VECTORS[0])?,vec(VECTORS[1])?,vec(VECTORS[2])?];
    let k=directed(&v[TERMS[0]])?;let fluid=directed(&v[TERMS[1]])?;
    let dissipation=directed(&v[TERMS[2]])?;let error=directed(&v[TERMS[3]])?;
    let cap=e(p.momentum).mul(e(pairs as f64));let work=k.add(fluid).add(dissipation);
    if body[vertical].low!=0.||body[vertical].high!=0.||water[vertical].low!=0.||water[vertical].high!=0.||
        !cap.defined||(0..3).any(|i|!inside(body[i].add(water[i]),cap.high))||!work.defined||
        dissipation.low<0.||error.low<0.||error.high>p.energy||work.low>error.high||work.high< -error.high{
        return Err("E_EVIDENCE: restored distributed native wet impulses or kinetic dissipation disagree".into());
    }
    Ok((body,angular,k))
}
