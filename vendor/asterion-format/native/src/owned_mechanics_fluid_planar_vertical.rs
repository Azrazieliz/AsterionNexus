//! Genuine optional third translation degree for a fully submerged rigid
//! hull in hydrostatic shallow water. The resolved vertical fluid coupling
//! is conservative pressure work: changing the occupied vertical first
//! moment changes true water gravitational potential, not depth or a
//! fictitious vertical water momentum actuator.
use super::*;

const AUTHORITY:&str="asterion.native-fully-submerged-vertical-buoyancy/1";
const RECEIPT:&str="asterion.independent-fully-submerged-vertical-buoyancy/1";
const SCOPE:&str="fully submerged rigid vertical translation; buoyancy from displaced original volume minus weight; equal opposite water excluded-height potential work; no resolved vertical liquid momentum or drag";
const TERMS:[&str;5]=["actualExteriorPressureImpulseNewtonSeconds","bodyWeightImpulseNewtonSeconds",
    "bodyVerticalKineticWorkJoules","bodyGravitationalPotentialWorkJoules","waterExcludedHeightPotentialWorkJoules"];
#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Phase{pub displacement:f64,pub speed:f64}
impl Phase{
    pub(super) fn wire(self)->Value{json!({"signedDisplacementMetres":self.displacement,"velocityMetresPerSecond":self.speed})}
    pub(super) fn read(record:&Value)->Result<Self>{
        if record.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_BINDING: original independently admitted vertical hull phase".into());
        }
        Ok(Self{displacement:real(&record["signedDisplacementMetres"])?,speed:real(&record["velocityMetresPerSecond"])?})
    }
}
#[derive(Clone,Copy)]
pub(super) struct Policy{pub work_limit:f64,pub floating:Option<floating::Policy>}
impl Policy{
    pub(super) fn read(value:&Value,program:&Value)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        let work_limit=real(&value["maximumVerticalWorkResidualJoules"])?;
        let floating=if value["schema"]==floating::AUTHORITY{Some(floating::Policy::read(value,program)?)}
            else if value["schema"]==AUTHORITY&&value.as_object().is_some_and(|v|v.len()==2){None}
            else{return Err("E_SCOPE: original signed immersed or free-surface vertical buoyancy authority".into());};
        if program["allowPlanarSolidVerticalBuoyancy"]!=true||work_limit<=0.||
            work_limit>real(&program["maximumPlanarSolidVerticalWorkResidualJoules"])?{
            return Err("E_SCOPE: original signed fully submerged vertical buoyancy authority and work residual".into());
        }
        Ok(Some(Self{work_limit,floating}))
    }
}
pub(super) struct Step{
    pub next:Phase,pub midpoint:f64,pub swept:Range,
    old:Phase,weight:Range,buoyancy:Range,
}
fn force(volume:Range,mass:f64,density:f64,g:f64)->[Range;2]{
    [volume.mul(e(density)).mul(e(g)),e(-mass).mul(e(g))]
}
/// Closed solution for the actual constant hydrostatic vertical force
/// inside a completely submerged pressure hold. Pressure magnitude is
/// independently observed again from the exact shifted exterior facets.
pub(super) fn drift(old:Phase,volume:Range,s:Spec,g:f64,dt:f64)->Result<Step>{
    let [buy,weight]=force(volume,s.mass,s.density,g);
    let acceleration=buy.add(weight).div(e(s.mass));
    let a=acceleration.low*0.5+acceleration.high*0.5;
    let speed=old.speed+a*dt;
    let position_at=|t:f64|old.displacement+t*(old.speed+0.5*t*a);
    let midpoint=position_at(0.5*dt);
    let finish=position_at(dt);
    if !acceleration.defined||[a,speed,midpoint,finish].iter().any(|v|!v.is_finite()){
        return Err("E_NUMERIC: original vertical contour cannot resolve finite buoyancy translation".into());
    }
    let position=|t:f64|e(old.displacement).add(e(t).mul(e(old.speed).add(e(0.5).mul(e(t)).mul(acceleration))));
    let directed_end=position(dt);
    let directed_speed=e(old.speed).add(acceleration.mul(e(dt)));
    if !inside(e(finish).sub(directed_end),s.position_error)||
        !inside(e(midpoint).sub(position(0.5*dt)),s.position_error)||
        !inside(e(speed).sub(directed_speed).mul(e(s.mass)),s.pressure.impulse_error){
        return Err("E_EVIDENCE: original independently integrated vertical body speed, midpoint or endpoint does not match the buoyancy equation".into());
    }
    let begin=e(old.displacement);let low=begin.low.min(directed_end.low);let high=begin.high.max(directed_end.high);
    let steady=(old.speed>=0.&&directed_speed.low>=0.)||(old.speed<=0.&&directed_speed.high<=0.);
    let swept=if steady{Range::interval(low,high)}
        else{
            // The constant-force hold has at most one reversal. If its
            // turning clock is resolved, enclose the exact interior extremum.
            let zero=e(-old.speed).div(acceleration);
            if zero.defined&&zero.low>=0.&&zero.high<=dt{
                let turn=begin.sub(e(old.speed).square().div(e(2.).mul(acceleration)));
                Range::interval(low.min(turn.low),high.max(turn.high))
            }else{
                let v=Range::interval(old.speed.min(directed_speed.low),old.speed.max(directed_speed.high));
                begin.add(Range::interval(0.,dt).mul(v))
            }
        };
    if !swept.defined{return Err("E_EVIDENCE: unresolved swept fully submerged vertical trajectory".into());}
    Ok(Step{next:Phase{displacement:finish,speed},midpoint,swept:Range::interval(swept.low.min(finish),swept.high.max(finish)),
        old,weight:weight.mul(e(dt)),buoyancy:buy.mul(e(dt))})
}

#[derive(Clone,Copy)]
pub(super) struct Ledger{steps:usize,terms:[Range;5],absolute:Range,maximum:f64}
impl Ledger{
    pub(super) fn new()->Self{Self{steps:0,terms:[e(0.);5],absolute:e(0.),maximum:0.}}
    pub(super) fn observe(&mut self,step:&Step,exterior:Range,volume:Range,s:Spec,g:f64,policy:Policy)->Result<()>{
        let impulse=e(s.mass).mul(e(step.next.speed).sub(e(step.old.speed)));
        let momentum=impulse.sub(exterior.add(step.weight));
        let vertical_load=exterior.sub(step.buoyancy);
        if !inside(momentum,s.pressure.impulse_error)||!inside(vertical_load,s.pressure.impulse_error){
            return Err("E_EVIDENCE: actual original shifted pressure-bearing exterior does not account for vertical body impulse after weight".into());
        }
        let displacement=e(step.next.displacement).sub(e(step.old.displacement));
        let kinetic=e(0.5).mul(impulse).mul(e(step.old.speed).add(e(step.next.speed)));
        let [buy,weight]=force(volume,s.mass,s.density,g);
        let solid=weight.neg().mul(displacement);
        // Water head and water-only depth do not change due to pure
        // y-translation of a fully submerged rigid solid. Its removed
        // volume moves through height: exact global vertical first-moment
        // delta of the excluded water is -V*delta_y.
        let water=buy.neg().mul(displacement);
        let residual=kinetic.add(solid).add(water);
        if !residual.defined{return Err("E_NUMERIC: actual vertical excluded-water and body work identity".into());}
        let absolute=self.absolute.add(e(magnitude(residual)));
        if !absolute.defined||absolute.high>policy.work_limit{
            return Err("E_EVIDENCE: actual accumulated vertical hydrostatic work exceeds its signed balance".into());
        }
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: actual independently checked vertical pressure holds")?;
        self.absolute=absolute;self.maximum=self.maximum.max(magnitude(momentum)).max(magnitude(vertical_load));
        for (total,actual) in self.terms.iter_mut().zip([exterior,step.weight,kinetic,solid,water]){
            *total=total.add(actual);
            if !total.defined{return Err("E_NUMERIC: actual cumulative native vertical impulse or work".into());}
        }
        Ok(())
    }
    pub(super) fn receipt(self,policy:Policy)->Value{
        let mut v=json!({"schema":RECEIPT,"scope":SCOPE,"observedPressureHalfSteps":self.steps,
            "maximumVerticalWorkResidualJoules":policy.work_limit,"absoluteVerticalWorkResidualJoules":row(self.absolute),
            "maximumObservedImpulseResidualNewtonSeconds":self.maximum,"verticalFluidMomentumClosureClaimed":false,"verticalDragApplied":false});
        for (name,value) in TERMS.into_iter().zip(self.terms){v[name]=json!(row(value));}
        v
    }
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||before["scope"]!=SCOPE||after["scope"]!=SCOPE||
        before["maximumVerticalWorkResidualJoules"]!=after["maximumVerticalWorkResidualJoules"]||
        before["verticalDragApplied"]!=false||after["verticalDragApplied"]!=false||
        before["verticalFluidMomentumClosureClaimed"]!=false||after["verticalFluidMomentumClosureClaimed"]!=false{
        return Err("E_BINDING: unchanged exact requested vertical pressure and gravity law during staged recovery".into());
    }
    before["observedPressureHalfSteps"]=json!(add_count(&before["observedPressureHalfSteps"],&after["observedPressureHalfSteps"])?);
    let peak="maximumObservedImpulseResidualNewtonSeconds";
    before[peak]=json!(real(&before[peak])?.max(real(&after[peak])?));
    for term in TERMS.into_iter().chain(["absoluteVerticalWorkResidualJoules"]){
        let both=directed(&before[term])?.add(directed(&after[term])?);
        if !both.defined{return Err("E_NUMERIC: actual recovered cumulative vertical mixture impulse or work".into());}
        before[term]=json!(row(both));
    }
    Ok(())
}
pub(super) fn bind(value:&Value,s:Spec,old:Option<Phase>,end:Option<Phase>,volume:Range,gravity:f64,elapsed:f64,
    exterior:Range,steps:usize)->Result<()>{
    let Some(policy)=s.vertical else{
        return if value.is_null()&&old.is_none()&&end.is_none(){Ok(())}
            else{Err("E_BINDING: restored vertical hull capability has no original authority".into())};
    };
    let old=old.ok_or("E_BINDING: actual original vertical hull entry phase")?;
    let end=end.ok_or("E_BINDING: actual final vertical hull phase")?;
    if value["schema"]!=RECEIPT||value["scope"]!=SCOPE||value["verticalDragApplied"]!=false||
        value["verticalFluidMomentumClosureClaimed"]!=false||size(&value["observedPressureHalfSteps"])?!=steps||
        real(&value["maximumVerticalWorkResidualJoules"])?!=policy.work_limit{
        return Err("E_BINDING: actual original continuous vertical hull checkpoint authority".into());
    }
    let peak=real(&value["maximumObservedImpulseResidualNewtonSeconds"])?;
    let pressure=directed(&value[TERMS[0]])?;let weight=directed(&value[TERMS[1]])?;
    let [k,solid,water]=[directed(&value[TERMS[2]])?,directed(&value[TERMS[3]])?,directed(&value[TERMS[4]])?];
    let [buy,load]=force(volume,s.mass,s.density,gravity);
    let expected_body=e(s.mass).mul(e(end.speed).sub(e(old.speed)));
    let height=e(end.displacement).sub(e(old.displacement));
    let eps=e(s.pressure.impulse_error).mul(e(steps as f64));
    let cumulative=directed(&value["absoluteVerticalWorkResidualJoules"])?;
    let work=k.add(solid).add(water);
    let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    if peak<0.||peak>s.pressure.impulse_error||!eps.defined||!overlaps(pressure,exterior)||
        !inside(pressure.sub(buy.mul(e(elapsed))),eps.high)||!inside(weight.sub(load.mul(e(elapsed))),eps.high)||
        !inside(pressure.add(weight).sub(expected_body),eps.high)||
        !overlaps(solid,load.neg().mul(height))||!overlaps(water,buy.neg().mul(height))||
        !overlaps(k,e(0.5).mul(expected_body).mul(e(end.speed).add(e(old.speed))))||
        cumulative.low<0.||cumulative.high>policy.work_limit||!work.defined||work.low>cumulative.high||work.high< -cumulative.high{
        return Err("E_EVIDENCE: retained vertical exterior load, destination body state and opposite water potential do not close".into());
    }
    Ok(())
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn original_constant_buoyancy_rises_and_bounds_a_real_mid_hold_reversal(){
        let signed=json!({"fluid":{"immersedParticlePolicy":{
            "allowReciprocalPlanarSolid":true,"allowReciprocalCrossColumn":true,
            "allowReciprocalCrossColumnHydrostatic":true,"allowPlanarSolidVerticalBuoyancy":true,
            "maximumPlanarSolidVerticalWorkResidualJoules":1e-5,
            "maximumDragKgPerSecond":4.,"maximumExchangeMomentumResidualNewtonSeconds":1e-9,
            "maximumExchangeEnergyResidualJoules":1e-9,"maximumExchangePositionResidualMetres":1e-9,
            "maximumCrossColumnPartitionErrorCubicMetres":1e-9,"maximumReciprocalCrossColumnSpeedMetresPerSecond":12.,
            "maximumReciprocalCrossColumnUnresolvedPressureWorkJoules":1e-6,
            "maximumReciprocalCrossColumnPressureImpulseResidualNewtonSeconds":1e-9,
            "maximumReciprocalCrossColumnPressureHalfStepSeconds":1.,
            "maximumReciprocalCrossColumnPressureIterations":32}}});
        let source=json!({"schema":SCHEMA,"component":"light","cells":[0,1,2,3],"massKg":1.,
            "liquidDensityKgPerCubicMetre":4.,"dragKgPerSecond":0.,"minimumSubmersionMetres":0.1,
            "maximumSpeedMetresPerSecond":8.,"maximumPartitionErrorCubicMetres":1e-9,
            "maximumUnresolvedPressureWorkJoules":1e-6,"residentDisplacedSolid":{},
            "hydrostaticPressureRecovery":{"schema":"asterion.native-reciprocal-immersed-solid-pressure/1",
                "maximumImpulseResidualNewtonSeconds":1e-9,"maximumHalfStepSeconds":0.75,"maximumIterations":16},
            "verticalResponse":{"schema":AUTHORITY,"maximumVerticalWorkResidualJoules":1e-8}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let s=Spec::read(&source,&signed,&mut b,&c).unwrap();
        // Twice the mass displaced at g=2: a_y=+2. Initial downward
        // motion turns at .25 s and then rises above its initial datum.
        let volume=e(0.5);let old=Phase{displacement:0.,speed:-0.5};
        let path=drift(old,volume,s,2.,0.75).unwrap();
        assert!((path.next.speed-1.).abs()<1e-14);
        assert!((path.next.displacement-0.1875).abs()<1e-14);
        assert!(path.swept.low<= -0.0625&&path.swept.high>=0.1875);
        let mut ledger=Ledger::new();
        assert!(ledger.observe(&path,e(2.5),volume,s,2.,s.vertical.unwrap()).is_err());
        ledger.observe(&path,e(3.),volume,s,2.,s.vertical.unwrap()).unwrap();
        let receipt=ledger.receipt(s.vertical.unwrap());
        let work=directed(&receipt["waterExcludedHeightPotentialWorkJoules"]).unwrap();
        assert!(work.low<= -0.75&&work.high>= -0.75);
        bind(&receipt,s,Some(old),Some(path.next),volume,2.,0.75,e(3.),1).unwrap();
    }
}
