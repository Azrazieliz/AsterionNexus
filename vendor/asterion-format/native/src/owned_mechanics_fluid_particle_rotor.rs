//! An anchored, fully submerged one-cell rotary drag coupler. An effective
//! signed contact arm gives the liquid–rotor tangent mobility. The bearing
//! fixes the pivot, takes the opposing translational impulse and does no
//! work. This is a reduced sub-grid interaction, not hull pressure, resolved
//! fluid vorticity, or free-body motion.
use super::*;

const AUTHORITY:&str="asterion.native-anchored-immersed-rotor/1";
const RECEIPT:&str="asterion.independent-immersed-rotor-exchange/1";
const SCOPE:&str="observed anchored sub-grid tangent torque only; no spatial vorticity, hull pressure or bearing work";
const TERMS:[&str;4]=["actualLiquidTangentImpulseNewtonSeconds","derivedBearingTangentImpulseNewtonSeconds",
    "actualRotorAngularImpulseNewtonMetreSeconds","dissipatedKineticEnergyJoules"];
fn e(v:f64)->Range{Range::exact(v)}
fn enclosed(v:Range,limit:f64)->bool{v.defined&&v.low>= -limit&&v.high<=limit}
fn row(v:Range)->[f64;2]{[v.low,v.high]}
fn directed(v:&Value)->Result<Range>{
    let a=v.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original rotor impulse enclosure")?;
    let r=Range::interval(real(&a[0])?,real(&a[1])?);
    if !r.defined{return Err("E_NUMERIC: valid signed rotor impulse enclosure".into());}
    Ok(r)
}

#[derive(Clone,Copy)]
struct Spec{pivot:[f64;3],arm:f64,inertia:f64,initial:f64,linear:f64,angular:f64,angle:f64,energy:f64,
    projection:f64,velocity_error:f64,angle_bound:f64}
impl Spec{
    fn read(value:&Value,policy:&Value)->Result<Self>{
        let pivot=array(&value["pivotMetres"])?;
        if value["schema"]!=AUTHORITY||value.as_object().is_none_or(|v|v.len()!=6)||pivot.len()!=3||
            policy["allowAnchoredImmersedRotor"]!=true{return Err("E_SCOPE: signed reduced native anchored rotor grant".into());}
        let spec=Self{pivot:[real(&pivot[0])?,real(&pivot[1])?,real(&pivot[2])?],
            arm:real(&value["effectiveTangentLeverArmMetres"])?,inertia:real(&value["axialMomentOfInertiaKgMetresSquared"])?,
            initial:real(&value["initialAngularSpeedRadiansPerSecond"])?,angle_bound:real(&value["maximumAbsoluteAngleRadians"])?,
            linear:real(&policy["maximumExchangeMomentumResidualNewtonSeconds"])?,
            angular:real(&policy["maximumRotorAngularImpulseResidualNewtonMetreSeconds"])?,
            angle:real(&policy["maximumRotorAngleResidualRadians"])?,energy:real(&policy["maximumExchangeEnergyResidualJoules"])?,
            projection:real(&policy["maximumRotorProjectionErrorMetres"])?,
            velocity_error:real(&policy["maximumRotorVelocityErrorMetresPerSecond"])?};
        if [spec.arm,spec.inertia,spec.angle_bound,spec.linear,spec.angular,spec.angle,spec.energy,spec.projection,spec.velocity_error]
            .iter().any(|v|*v<=0.)||spec.angle_bound>real(&policy["maximumRotorAbsoluteAngleRadians"])?{
            return Err("E_SCOPE: finite positive original rotor inertia, lever arm and independent proof bounds".into());
        }
        Ok(spec)
    }
}
pub(in super::super) struct Rotor{spec:Spec,vertical:usize,tangent:usize,points:Vec<([usize;3],[f64;3])>,radius:f64}
impl Rotor{
    pub(in super::super) fn read(record:&Value,policy:&Value,vertical:usize,tangent:usize,
        name:&str,bindings:&[Value],positions:&[f64],velocity:&[f64],baseline:Option<&[Value]>,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let spec=Spec::read(record,policy)?;
        let a=(vertical+1)%3;let z=(vertical+2)%3;
        let (points,radius)=b.with_live_scope(|b|{
            let mut rows=std::collections::BTreeMap::new();
            for(i,q)in bindings.iter().enumerate(){
                if q["id"]!=name{continue;}
                b.charge(42,c)?;
                let vertex=size(&q["vertex"])?;let k=size(&q["axis"])?;
                if k>=3{return Err("E_BINDING: original rotor world coordinate axis".into());}
                if !rows.contains_key(&vertex){b.reserve(160)?;}
                let slots=rows.entry(vertex).or_insert([None;3]);
                if slots[k].replace(i).is_some(){return Err("E_BINDING: conflicting native rotor coordinate ordinals".into());}
            }
            b.reserve(bytes(rows.len(),128)?)?;
            let mut points=Vec::new();points.try_reserve_exact(rows.len())?;
            let mut radius=0f64;let mut radius_lower=0f64;
            for slots in rows.values(){
                b.charge(108,c)?;
                let [Some(x),Some(y),Some(zz)]=*slots else{return Err("E_BINDING: actual rotor has incomplete world vertex".into());};
                let ids=[x,y,zz];
                let mut p=[0.;3];
                for k in 0..3{p[k]=if let Some(source)=baseline{real(&source[ids[k]])?}else{positions[ids[k]]};}
                let u=e(p[a]).sub(e(spec.pivot[a]));let v=e(p[z]).sub(e(spec.pivot[z]));
                let r=interval::sqrt_range(u.square().add(v.square()),b,c)?;
                if !r.defined{return Err("E_NUMERIC: original rotor all-angle cylinder radius".into());}
                if baseline.is_none(){
                    let abounds=e(spec.initial).mul(v).neg();let zbounds=e(spec.initial).mul(u);
                    // Authored velocities may be rounded binary64, but may
                    // not assign a second translational or vertical law.
                    if velocity[ids[vertical]]!=0.||
                        !enclosed(e(velocity[ids[a]]).sub(abounds),spec.velocity_error)||
                        !enclosed(e(velocity[ids[z]]).sub(zbounds),spec.velocity_error){
                        return Err("E_BINDING: original point velocities do not match the mounted rotor angular speed".into());
                    }
                }
                radius=radius.max(r.high);radius_lower=radius_lower.max(r.low);points.push((ids,p));
            }
            if points.is_empty()||radius_lower<spec.arm{return Err("E_SCOPE: effective contact arm exceeds original mounted geometry radius".into());}
            Ok::<_,Box<dyn std::error::Error>>((points,radius))
        })?;
        b.reserve(bytes(points.len(),64)?.checked_add(512).ok_or("E_LIMIT: retained measured mounted rotor geometry")?)?;
        Ok(Self{spec,vertical,tangent,points,radius})
    }
    pub(in super::super) fn entry(&self)->State{State{displacement:0.,velocity:self.spec.initial}}
    pub(in super::super) fn extend_envelope(&self,lower:&mut [f64;3],upper:&mut [f64;3])->Result<()>{
        for k in 0..3{
            if k==self.vertical{continue;}
            let radius=e(self.radius).add(e(self.spec.projection));
            let x=e(self.spec.pivot[k]).add(Range::interval(-radius.high,radius.high));
            if !x.defined{return Err("E_NUMERIC: full immersed rotor envelope".into());}
            lower[k]=x.low;upper[k]=x.high;
        }
        Ok(())
    }
    pub(in super::super) fn check_state(&self,s:State)->Result<()>{
        if !s.displacement.is_finite()||!s.velocity.is_finite()||s.displacement.abs()>self.spec.angle_bound{
            return Err("E_EVIDENCE: exact original mounted rotor state outside signed angular domain".into());
        }
        Ok(())
    }
    pub(in super::super) fn project(&self,state:State,values:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.check_state(state)?;
        let theta=state.displacement;let (a,z)=((self.vertical+1)%3,(self.vertical+2)%3);
        let (cos,sin)=(libm::cos(theta),libm::sin(theta));
        let (c_proof,s_proof)=if theta==0.{(e(1.),e(0.))}else{
            (interval::sine_cosine(e(theta),true,b,c)?,interval::sine_cosine(e(theta),false,b,c)?)
        };
        for &(ids,p) in &self.points{
            b.charge(220,c)?;
            let mut wire=p;
            if theta!=0.{
                let (u,v)=(p[a]-self.spec.pivot[a],p[z]-self.spec.pivot[z]);
                wire[a]=self.spec.pivot[a]+cos*u-sin*v;wire[z]=self.spec.pivot[z]+sin*u+cos*v;
                let (u,v)=(e(p[a]).sub(e(self.spec.pivot[a])),e(p[z]).sub(e(self.spec.pivot[z])));
                let predicted=[
                    e(self.spec.pivot[a]).add(c_proof.mul(u).sub(s_proof.mul(v))),
                    e(self.spec.pivot[z]).add(s_proof.mul(u).add(c_proof.mul(v)))];
                if !enclosed(e(wire[a]).sub(predicted[0]),self.spec.projection)||
                    !enclosed(e(wire[z]).sub(predicted[1]),self.spec.projection){
                    return Err("E_EVIDENCE: mounted rotor endpoint pose lost its independently evaluated rigid rotation".into());
                }
            }
            for k in 0..3{*values.get_mut(ids[k]).ok_or("E_BINDING: mounted rotor projected world coordinate")?=wire[k];}
        }
        Ok(())
    }
    pub(in super::super) fn solve(&self,before:State,discharge:f64,depth:f64,density:f64,area:f64,drag:f64,dt:f64,depth_limit:usize,
        b:&mut Budget,c:&AtomicBool)->Result<(State,f64,Observation)>{
        self.check_state(before)?;b.charge(384,c)?;
        let spec=self.spec;let r=spec.arm;let i=spec.inertia;
        let m=density*area*depth;let u=discharge/depth;
        let mobility=1./m+r*r/i;
        let rate=drag*mobility;let relative=u-r*before.velocity;
        if ![m,u,mobility,rate,relative,dt].iter().all(|v|v.is_finite())||m<=0.||rate<=0.||dt<=0.{
            return Err("E_NUMERIC: actual finite wet rotor tangent mobility and clock".into());
        }
        let fraction=-libm::expm1(-rate*dt);
        let j=relative*fraction/mobility;
        let q=discharge-j/(density*area);
        let omega=before.velocity+r*j/i;
        let equilibrium_delta=r*relative/(i*mobility);
        let theta=0.5*rate*dt;
        // Mean of 1-exp(-rate*t) from t=0 to dt. Stable Taylor
        // evaluation at a weak exchange, otherwise direct expm1.
        let mean=if theta<0.0001{theta*(1.+theta*(-2./3.+theta*(1./3.+theta*(-2./15.))))}
            else{1.-fraction/(rate*dt)};
        let end=State{displacement:before.displacement+dt*(before.velocity+equilibrium_delta*mean),velocity:omega};
        self.check_state(end)?;
        let obs=self.observe(before,end,[discharge,q],depth,density,area,drag,dt,depth_limit,b,c)?;
        Ok((end,q,obs))
    }
    fn observe(&self,before:State,end:State,q:[f64;2],depth:f64,density:f64,area:f64,drag:f64,dt:f64,depth_limit:usize,
        b:&mut Budget,c:&AtomicBool)->Result<Observation>{
        let s=self.spec;let r=e(s.arm);let i=e(s.inertia);let scale=e(density).mul(e(area));
        let m=scale.mul(e(depth));let [u0,u1]=q.map(|q|e(q).div(e(depth)));
        let [w0,w1]=[e(before.velocity),e(end.velocity)];
        let j=scale.mul(e(q[1]).sub(e(q[0])));
        let l=i.mul(w1.sub(w0));
        // From the actual liquid endpoint, not the producer's nominal
        // impulse. The retained bearing impulse is the external impulse
        // on the constrained rotor's zero translational degree.
        let angular=l.add(r.mul(j));
        let k=e(1.).div(m).add(r.square().div(i));
        let rate=e(drag).mul(k);
        let remains=interval::exp_range(e(-dt).mul(rate),b,c)?;
        let v0=u0.sub(r.mul(w0));let v1=u1.sub(r.mul(w1));
        let law=v1.sub(v0.mul(remains)).div(k);
        let loss=i.mul(w0.square().sub(w1.square())).add(m.mul(u0.square().sub(u1.square()))).mul(e(0.5));
        let predicted=v0.square().mul(e(1.).sub(remains.square())).div(k).mul(e(0.5));
        let w_steady=w0.add(r.mul(v0).div(i.mul(k)));
        let ideal=displacement_at(e(before.displacement),w0,w_steady,rate,dt,b,c)?;
        let position=e(end.displacement).sub(ideal);
        if !enclosed(angular,s.angular)||!enclosed(law,s.linear)||!enclosed(loss.sub(predicted),s.energy)||
            loss.low< -s.energy||!enclosed(position,s.angle){
            return Err("E_EVIDENCE: original mounted rotor endpoints fail independent moment, slip, displacement or work law".into());
        }
        certify_residence([-s.angle_bound,s.angle_bound],e(before.displacement),w0,w_steady,rate,dt,depth_limit,b,c)?;
        Ok(Observation{values:[j,j,l,loss],maximum:[angular.low.abs().max(angular.high.abs()),law.low.abs().max(law.high.abs())],
            hold:[before.displacement,before.velocity,end.displacement,end.velocity,depth,q[0],dt]})
    }
    pub(in super::super) fn playback_model(&self,name:&str,area:f64,density:f64,drag:f64)->Value{
        json!({"schema":"asterion.native-immersed-rotor-replay-model/1","component":name,
            "pivotMetres":self.spec.pivot,"verticalAxis":self.vertical,"armMetres":self.spec.arm,
            "inertiaKgMetresSquared":self.spec.inertia,"densityKgPerCubicMetre":density,"areaSquareMetres":area,
            "dragKgPerSecond":drag,"maximumAbsoluteAngleRadians":self.spec.angle_bound,
            "maximumAngleErrorRadians":self.spec.angle,
            "maximumAngularImpulseErrorNewtonMetreSeconds":self.spec.angular,
            "maximumProjectionErrorMetres":self.spec.projection})
    }
    pub(in super::super) fn receipt(&self,ledger:Ledger,cell:usize)->Value{
        let radial=3-self.vertical-self.tangent;
        // Find the signed world radial coordinate producing +r about the
        // right-handed vertical axis for +tangent force on the rotor.
        let sign=if (radial+1)%3==self.tangent{1.}else{-1.};
        let mut arm=[0.;3];arm[radial]=sign*self.spec.arm;
        let mut v=json!({"schema":RECEIPT,"pivotMetres":self.spec.pivot,"verticalWorldAxis":self.vertical,
            "tangentWorldAxis":self.tangent,"signedEffectiveArmMetres":arm,"cell":cell,
            "axialMomentOfInertiaKgMetresSquared":self.spec.inertia,
            "scope":SCOPE,
            "bearingWorkJoules":0.,"observedSubsteps":ledger.steps,"maximumObservedMomentAndSlipResidual":ledger.maximum});
        for (name,val) in TERMS.into_iter().zip(ledger.terms){v[name]=json!(row(val));}
        v
    }
}
#[derive(Clone,Copy)]
pub(in super::super) struct Observation{values:[Range;4],maximum:[f64;2],pub hold:[f64;7]}
pub(in super::super) struct Ledger{steps:usize,terms:[Range;4],maximum:[f64;2]}
impl Ledger{
    pub(in super::super) fn new()->Self{Self{steps:0,terms:[e(0.);4],maximum:[0.;2]}}
    pub(in super::super) fn observe(&mut self,obs:Observation)->Result<()>{
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: actual rotor substeps")?;
        for (term,next) in self.terms.iter_mut().zip(obs.values){
            *term=term.add(next);if !term.defined{return Err("E_NUMERIC: finite cumulative original rotor evidence".into());}
        }
        for (term,next) in self.maximum.iter_mut().zip(obs.maximum){*term=(*term).max(next);}
        Ok(())
    }
}
fn maxima(v:&Value)->Result<[f64;2]>{
    let a=v["maximumObservedMomentAndSlipResidual"].as_array().filter(|v|v.len()==2)
        .ok_or("E_BINDING: actual rotor angular and slip residual maxima")?;
    Ok([real(&a[0])?,real(&a[1])?])
}
pub(in super::super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||
        ["pivotMetres","verticalWorldAxis","tangentWorldAxis","signedEffectiveArmMetres","cell","axialMomentOfInertiaKgMetresSquared",
            "bearingWorkJoules","scope"].into_iter().any(|k|before[k]!=after[k]){
        return Err("E_BINDING: unchanged actual mounted rotor recovery authority".into());
    }
    before["observedSubsteps"]=json!(size(&before["observedSubsteps"])?.checked_add(size(&after["observedSubsteps"])?)
        .ok_or("E_LIMIT: cumulative native rotor substeps")?);
    let [a,z]=[maxima(before)?,maxima(after)?];
    before["maximumObservedMomentAndSlipResidual"]=json!([a[0].max(z[0]),a[1].max(z[1])]);
    for term in TERMS{
        let value=directed(&before[term])?.add(directed(&after[term])?);
        if !value.defined{return Err("E_NUMERIC: retained mounted rotor impulse or work".into());}
        before[term]=json!(row(value));
    }
    Ok(())
}
pub(in super::super) fn bind(config:&Value,program:&Value,conservation:&Value,steps:usize)->Result<()>{
    let request=&config["immersedParticle"]["anchoredRotor"];
    let receipt=&conservation["immersedParticleExchange"]["anchoredRotor"];
    if request.is_null(){return if receipt.is_null(){Ok(())}else{Err("E_BINDING: unauthored mounted rotor proof".into())};}
    let s=Spec::read(request,&program["fluid"]["immersedParticlePolicy"])?;
    let v=size(&config["verticalAxis"])?;let t=size(&config["immersedParticle"]["worldAxis"])?;
    if v>=3||t>=3||v==t{return Err("E_BINDING: actual perpendicular mounted rotor axes".into());}
    let radial=3-v-t;
    let mut arm=[0.;3];arm[radial]=(if (radial+1)%3==t{1.}else{-1.})*s.arm;
    let entry=State::read_rotor(&conservation["initialImmersedParticle"])?;
    let frames=array(&conservation["frames"])?;
    let end=State::read_rotor(&frames.last().ok_or("E_BINDING: actual mounted rotor terminal frame")?["immersedParticle"])?;
    let [angular,slip]=maxima(receipt)?;
    let liquid=directed(&receipt[TERMS[0]])?;let bearing=directed(&receipt[TERMS[1]])?;
    let spin=directed(&receipt[TERMS[2]])?;let energy=directed(&receipt[TERMS[3]])?;
    let expected=e(s.inertia).mul(e(end.velocity).sub(e(entry.velocity)));
    let budget=|limit:f64|e(limit).mul(e(steps as f64)).high;
    if receipt["schema"]!=RECEIPT||receipt["scope"]!=SCOPE||size(&receipt["observedSubsteps"])?!=steps||
        receipt["pivotMetres"]!=json!(s.pivot)||receipt["signedEffectiveArmMetres"]!=json!(arm)||
        size(&receipt["verticalWorldAxis"])?!=v||size(&receipt["tangentWorldAxis"])?!=t||
        receipt["cell"]!=config["immersedParticle"]["cell"]||real(&receipt["axialMomentOfInertiaKgMetresSquared"])?!=s.inertia||
        real(&receipt["bearingWorkJoules"])?!=0.||angular<0.||angular>s.angular||slip<0.||slip>s.linear||
        entry.displacement.abs()>s.angle_bound||end.displacement.abs()>s.angle_bound||
        spin.low>expected.high||expected.low>spin.high||!enclosed(spin.add(liquid.mul(e(s.arm))),budget(s.angular))||
        !enclosed(bearing.sub(liquid),budget(s.linear))||energy.low< -budget(s.energy){
        return Err("E_EVIDENCE: retained actual mounted rotor angular state and liquid/bearing moment balance disagree".into());
    }
    if cycle::rational(array(&conservation["exactSourceClock"])?.first().ok_or("E_CLOCK: mounted rotor original clock")?)?.numerator==0&&
        (entry.displacement!=0.||entry.velocity!=s.initial){
        return Err("E_BINDING: mounted rotor entry not grounded in original angular state".into());
    }
    Ok(())
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn exact_reduced_exchange_turns_the_rotor_and_rejects_an_independently_changed_endpoint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let rotor=Rotor{spec:Spec{pivot:[0.;3],arm:0.5,inertia:0.5,initial:0.,linear:1e-11,angular:1e-11,
            energy:1e-11,angle:1e-11,projection:1e-11,velocity_error:1e-11,angle_bound:1.},
            vertical:1,tangent:0,points:vec![],radius:1.};
        let j=0.25;let d=1.5;
        let dt=(1_f64- j*d).ln()/-d;
        let (end,water,observed)=rotor.solve(rotor.entry(),1.,1.,1.,1.,1.,dt,16,&mut b,&c).unwrap();
        assert!((end.velocity-0.25).abs()<1e-13);
        assert!((water-0.75).abs()<1e-13);
        let contains=|r:Range,x:f64|r.low<=x&&r.high>=x;
        assert!(contains(observed.values[0],-0.25)&&contains(observed.values[2],0.125));
        assert!(contains(observed.values[3],0.203125));
        assert!(rotor.observe(rotor.entry(),end,[1.,water+0.001],1.,1.,1.,1.,dt,16,&mut b,&c).is_err());
        assert!(rotor.observe(rotor.entry(),State{displacement:end.displacement+0.001,..end},[1.,water],
            1.,1.,1.,1.,dt,16,&mut b,&c).is_err());
    }
}
