//! Independent whole-window horizontal impulse for the admitted passive
//! fluid–tracer split. Sum actual retained liquid discharges before any
//! pair kick and after all pair kicks, plus actual rigid axial momentum.
//! The sole expected impulse is the independently observed finite-volume
//! wall/bed/drag/drive law. Never add nominal drag kicks to that expected
//! impulse: they are internal to the water/body aggregate.
use super::{interval::Range,json,real,size,Budget,Result,Value};
use std::sync::atomic::AtomicBool;

const SCHEMA:&str="asterion.independent-passive-liquid-body-horizontal-momentum/1";
const SCOPE:&str="both horizontal axes across complete passive liquid-body substeps; actual finite-volume bed, walls and external drive retained; no hydrostatic body kick";
type Row=[Range;2];
fn zero()->Row{[Range::exact(0.);2]}
fn add(a:Row,z:Row)->Row{std::array::from_fn(|i|a[i].add(z[i]))}
fn sub(a:Row,z:Row)->Row{std::array::from_fn(|i|a[i].sub(z[i]))}
fn encode(v:Row)->[[f64;2];2]{v.map(|r|[r.low,r.high])}
fn exact(v:f64)->Range{Range::exact(v)}
fn reduction(rows:impl Iterator<Item=Result<[f64;2]>>,b:&mut Budget,c:&AtomicBool)->Result<Row>{
    let mut total=zero();
    for row in rows{
        b.charge(96,c)?;
        total=add(total,row?.map(exact));
    }
    if total.iter().any(|r|!r.defined){return Err("E_NUMERIC: finite whole-system liquid discharges".into());}
    Ok(total)
}
pub(super) fn discharges(rows:&[[f64;4]],b:&mut Budget,c:&AtomicBool)->Result<Row>{
    reduction(rows.iter().map(|q|Ok([q[1],q[3]])),b,c)
}
fn wire_discharges(rows:&Value,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Row>{
    let rows=rows.as_array().filter(|r|r.len()==count).ok_or("E_BINDING: exact original fluid row extent across retained passive endpoints")?;
    reduction(rows.iter().map(|q|{
        let q=q.as_array().filter(|v|v.len()==4).ok_or("E_BINDING: actual 2-axis retained liquid discharge")?;
        Ok([real(&q[1])?,real(&q[3])?])
    }),b,c)
}
fn read(v:&Value)->Result<Row>{
    let values=v.as_array().filter(|r|r.len()==2).ok_or("E_BINDING: complete passive horizontal impulse axis coverage")?;
    let read=|r:&Value|->Result<Range>{
        let r=r.as_array().filter(|r|r.len()==2).ok_or("E_BINDING: exact passive impulse bounds")?;
        let r=Range::interval(real(&r[0])?,real(&r[1])?);
        if !r.defined{return Err("E_NUMERIC: independently bounded passive impulse".into());}
        Ok(r)
    };
    Ok([read(&values[0])?,read(&values[1])?])
}
#[derive(Clone,Copy)]
pub(super) struct Spec{lane:usize,axes:[usize;2],rho:f64,mass:f64,volume_scale:Range,allowance:f64,count:usize}
impl Spec{
    pub(super) fn read(config:&Value,program:&Value)->Result<Option<Self>>{
        let body=&config["immersedParticle"];let displaced=&body["residentDisplacedSolid"];
        if body.is_null()||!body["anchoredRotor"].is_null()||!displaced["prescribedCrossColumn"].is_null()
            ||!displaced["reciprocalCrossColumn"]["hydrostaticPressureRecovery"].is_null(){return Ok(None);}
        let vertical=size(&config["verticalAxis"])?;
        let axis=size(&body["worldAxis"])?;
        if vertical>=3||axis>=3||axis==vertical{return Err("E_BINDING: original active horizontal body axis".into());}
        let mut horizontal=(0..3).filter(|v|*v!=vertical);
        let axes=[horizontal.next().ok_or("E_INVARIANT: actual first horizontal axis")?,
            horizontal.next().ok_or("E_INVARIANT: actual second horizontal axis")?];
        let lane=usize::from(axis==axes[1]);
        let rows=size(&config["grid"]["rows"])?;
        let cols=size(&config["grid"]["columns"])?;
        let count=rows.checked_mul(cols).filter(|v|*v>0).ok_or("E_LIMIT: actual passive liquid grid extent")?;
        let mass=real(&body["massKg"])?;
        let rho=real(&body["liquidDensityKgPerCubicMetre"])?;
        let volume_scale=exact(real(&config["cellLengthMetres"])?)
            .mul(exact(real(&config["channelWidthMetres"])?).div(exact(rows as f64))).mul(exact(rho));
        let pure=real(&config["momentumVerification"]["maximumMomentumResidualPerDensityPerSubstep"])?;
        let exchange=real(&program["fluid"]["immersedParticlePolicy"]["maximumExchangeMomentumResidualNewtonSeconds"])?;
        // Rigid exchange may occur once or split around the fluid advance.
        // This is a whole-window bound, not a sum over all covered cells.
        let allowance=exact(pure).mul(exact(rho)).add(exact(2.).mul(exact(exchange)));
        if pure<=0.||exchange<=0.||rho<=0.||mass<=0.||!volume_scale.defined||volume_scale.low<=0.||!allowance.defined||allowance.low<=0.{
            return Err("E_BINDING: positive actual passive system impulse and extent grants".into());
        }
        Ok(Some(Self{lane,axes,rho,mass,volume_scale,allowance:allowance.low,count}))
    }
    fn water_change(self,first:Row,last:Row)->Row{sub(last,first).map(|r|r.mul(self.volume_scale))}
    fn body_change(self,first:f64,last:f64)->Row{
        let mut result=zero();
        result[self.lane]=exact(last).sub(exact(first)).mul(exact(self.mass));
        result
    }
}
pub(super) struct Ledger{spec:Spec,steps:usize,max:[f64;2],water:Row,body:Row,external:Row}
impl Ledger{
    pub(super) fn new(spec:Spec)->Self{Self{spec,steps:0,max:[0.;2],water:zero(),body:zero(),external:zero()}}
    pub(super) fn observe(&mut self,entry:Row,updated:&[[f64;4]],velocity:[f64;2],expected:Row,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if updated.len()!=self.spec.count{return Err("E_BINDING: whole original liquid/body snapshot extent".into());}
        let water=self.spec.water_change(entry,discharges(updated,b,c)?);
        let body=self.spec.body_change(velocity[0],velocity[1]);
        let external=expected.map(|i|i.mul(exact(self.spec.rho)));
        let residual=sub(add(water,body),external);
        if residual.iter().any(|r|!r.defined||r.low< -self.spec.allowance||r.high>self.spec.allowance){
            return Err("E_EVIDENCE: actual water plus rigid momentum fails independently reconstructed horizontal external impulse".into());
        }
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: observed complete passive system substeps")?;
        self.water=add(self.water,water);self.body=add(self.body,body);self.external=add(self.external,external);
        if self.water.into_iter().chain(self.body).chain(self.external).any(|r|!r.defined){
            return Err("E_NUMERIC: finite integrated passive original fluid/body terms".into());
        }
        for (maximum,error) in self.max.iter_mut().zip(residual){*maximum=(*maximum).max(error.low.abs().max(error.high.abs()));}
        Ok(())
    }
    pub(super) fn receipt(self)->Value{
        json!({"schema":SCHEMA,"scope":SCOPE,"worldAxes":self.spec.axes,"observedSubsteps":self.steps,
            "maximumResidualNewtonSecondsPerSubstep":self.spec.allowance,"maximumObservedResidualNewtonSeconds":self.max,
            "actualLiquidMomentumDeltaNewtonSeconds":encode(self.water),"actualBodyMomentumDeltaNewtonSeconds":encode(self.body),
            "independentlyReconstructedExternalImpulseNewtonSeconds":encode(self.external)})
    }
}
const TERMS:[&str;3]=["actualLiquidMomentumDeltaNewtonSeconds","actualBodyMomentumDeltaNewtonSeconds",
    "independentlyReconstructedExternalImpulseNewtonSeconds"];
fn maxima(v:&Value)->Result<[f64;2]>{
    let v=v["maximumObservedResidualNewtonSeconds"].as_array().filter(|v|v.len()==2)
        .ok_or("E_BINDING: exact maximum passive momentum residual per axis")?;
    Ok([real(&v[0])?,real(&v[1])?])
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=SCHEMA||["schema","scope","worldAxes","maximumResidualNewtonSecondsPerSubstep"].into_iter()
        .any(|k|before[k]!=after[k]){return Err("E_BINDING: resumed complete liquid/body horizontal impulse scope changed".into());}
    before["observedSubsteps"]=json!(size(&before["observedSubsteps"])?.checked_add(size(&after["observedSubsteps"])?)
        .ok_or("E_LIMIT: verified combined liquid/body substep count")?);
    let initial=maxima(before)?;let last=maxima(after)?;
    before["maximumObservedResidualNewtonSeconds"]=json!([initial[0].max(last[0]),initial[1].max(last[1])]);
    for key in TERMS{
        let value=add(read(&before[key])?,read(&after[key])?);
        if value.iter().any(|r|!r.defined){return Err("E_NUMERIC: finite resumed combined horizontal impulse terms".into());}
        before[key]=json!(encode(value));
    }
    Ok(())
}
pub(super) fn bind(source:&Value,program:&Value,conservation:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let v=&conservation["immersedParticleExchange"]["wholeHorizontalMomentum"];
    let config=&source["channel"];
    let Some(spec)=Spec::read(config,program)? else{
        return if v.is_null(){Ok(())}else{Err("E_BINDING: unsupported retained complete fluid/body momentum claim".into())};
    };
    if v["schema"]!=SCHEMA||v["scope"]!=SCOPE||v["worldAxes"]!=json!(spec.axes)||size(&v["observedSubsteps"])?!=steps
        ||real(&v["maximumResidualNewtonSecondsPerSubstep"])?!=spec.allowance
        ||maxima(v)?.iter().any(|p|*p<0.||*p>spec.allowance){
        return Err("E_BINDING: complete retained verified liquid/body momentum source budget".into());
    }
    let frames=conservation["frames"].as_array().ok_or("E_BINDING: original actual passive water/body frame roster")?;
    let last=frames.last().ok_or("E_BINDING: terminal actual passive liquid/body frame")?;
    let initial=wire_discharges(&config["initialState"],spec.count,b,c)?;
    let final_liquid=wire_discharges(&last["state"],spec.count,b,c)?;
    let water=spec.water_change(initial,final_liquid);
    let initial_velocity=real(&conservation["initialImmersedParticle"]["velocityMetresPerSecond"])?;
    let end_velocity=real(&last["immersedParticle"]["velocityMetresPerSecond"])?;
    let body=spec.body_change(initial_velocity,end_velocity);
    let original=&conservation["independentMomentum"];
    let mut external=zero();
    for name in ["boundaryAndBedImpulsePerDensity","dragImpulsePerDensity","bodyDriveImpulsePerDensity"]{
        b.charge(128,c)?;
        external=add(external,read(&original[name])?);
    }
    let external=external.map(|v|v.mul(exact(spec.rho)));
    let residual=sub(add(water,body),external);
    let total=exact(spec.allowance).mul(exact(steps as f64));
    let overlaps=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    let mut retained=[zero();3];
    for (i,(name,independent)) in TERMS.into_iter().zip([water,body,external]).enumerate(){
        let term=read(&v[name])?;
        if !(0..2).all(|k|overlaps(term[k],independent[k])){
            return Err("E_EVIDENCE: resumed whole-system impulse term lost actual liquid/body endpoints or original external impulses".into());
        }
        retained[i]=term;
    }
    let cumulative=sub(add(retained[0],retained[1]),retained[2]);
    if !total.defined||residual.into_iter().chain(cumulative).any(|r|!r.defined||r.low< -total.high||r.high>total.high){
        return Err("E_EVIDENCE: retained actual passive liquid/body terminal momentum exceeds signed combined budget".into());
    }
    Ok(())
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn checks_actual_passive_pair_and_both_axis_drives_without_double_counting_the_kick(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let spec=Spec{lane:0,axes:[0,2],rho:2.,mass:2.,volume_scale:exact(2.),allowance:1e-10,count:2};
        let incoming=[[1.,0.,0.,0.];2];
        // Nonzero independent external x and z impulse: [0.25, 0.125]
        // per liquid density. The body loses 0.25 m/s * 2 kg, so the water
        // must gain 1 N*s in x, not just the 0.5 N*s external impulse.
        let outgoing=[[1.,0.5,0.,0.125],[1.,0.,0.,0.]];
        let expected=[exact(0.25),exact(0.125)];
        let before=discharges(&incoming,&mut b,&c).unwrap();
        let mut ledger=Ledger::new(spec);
        assert!(ledger.observe(before,&outgoing,[0.5,0.25],expected,&mut b,&c).is_ok());
        let recap=ledger.receipt();
        let body=read(&recap["actualBodyMomentumDeltaNewtonSeconds"]).unwrap();
        assert!(body[0].low<= -0.5&&body[0].high>= -0.5);
        assert_eq!([body[1].low,body[1].high],[0.,0.]);
        let mut changed=outgoing;
        changed[0][3]+=0.01;
        assert!(Ledger::new(spec).observe(before,&changed,[0.5,0.25],expected,&mut b,&c).is_err());
        assert!(Ledger::new(spec).observe(before,&outgoing,[0.5,0.25],
            [exact(0.5),exact(0.125)],&mut b,&c).is_err());
    }
}
