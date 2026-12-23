//! Reopen the actual finite-volume rotor holds. Replay uses the closed
//! continuous drag equation and independently checks the recorded solver
//! endpoints from original per-hold liquid depth/discharge.
use super::{interval::{self,Range},real,size,Budget,Result,Value};
use std::sync::atomic::AtomicBool;

const MODEL:&str="asterion.native-immersed-rotor-replay-model/1";
const WINDOW:&str="asterion.native-immersed-rotor-replay-window/1";
fn e(v:f64)->Range{Range::exact(v)}
fn actual<const N:usize>(v:&Value)->Result<[f64;N]>{
    let v=v.as_array().filter(|v|v.len()==N).ok_or("E_BINDING: original rotor replay coefficient extent")?;
    let mut out=[0.;N];for(i,v)in v.iter().enumerate(){out[i]=real(v)?;}Ok(out)
}
pub(crate) struct Model<'a>{
    pub name:&'a str,pub pivot:[f64;3],pub axis:usize,
    arm:f64,inertia:f64,density:f64,area:f64,drag:f64,maximum:f64,angle_error:f64,impulse_error:f64,
    pub projection_error:f64,
}
impl<'a> Model<'a>{
    pub fn read(value:&'a Value)->Result<Self>{
        if value["schema"]!=MODEL||value.as_object().is_none_or(|v|v.len()!=13){
            return Err("E_BINDING: original mounted rotor replay model".into());
        }
        let m=Self{name:value["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: original rotor part")?,
            pivot:actual(&value["pivotMetres"])?,axis:size(&value["verticalAxis"])?,
            arm:real(&value["armMetres"])?,inertia:real(&value["inertiaKgMetresSquared"])?,
            density:real(&value["densityKgPerCubicMetre"])?,area:real(&value["areaSquareMetres"])?,
            drag:real(&value["dragKgPerSecond"])?,maximum:real(&value["maximumAbsoluteAngleRadians"])?,
            angle_error:real(&value["maximumAngleErrorRadians"])?,impulse_error:real(&value["maximumAngularImpulseErrorNewtonMetreSeconds"])?,
            projection_error:real(&value["maximumProjectionErrorMetres"])?};
        if m.axis>=3||[m.arm,m.inertia,m.density,m.area,m.drag,m.maximum,m.angle_error,m.impulse_error,m.projection_error].iter().any(|v|*v<=0.){
            return Err("E_BINDING: finite positive original rotor replay parameters".into());
        }
        Ok(m)
    }
}
#[derive(Clone,Copy)]
pub(crate) struct Piece{pub start:f64,pub end:f64,dt:f64,pub begin:[f64;2],pub finish:[f64;2],omega_delta:f64,rate:f64}
impl Piece{
    pub fn angle(self,elapsed:f64)->Result<f64>{
        if elapsed<=self.start{return Ok(self.begin[0]);}
        if elapsed>=self.end{return Ok(self.finish[0]);}
        let t=self.dt*((elapsed-self.start)/(self.end-self.start));
        let x=self.rate*t;
        let fraction=if x<0.0002{x*(0.5+x*(-1./6.+x*(1./24.-x/120.)))}
            else{1.+libm::expm1(-x)/x};
        let angle=self.begin[0]+t*(self.begin[1]+self.omega_delta*fraction);
        if !angle.is_finite(){return Err("E_NUMERIC: original rotor replay angle overflow".into());}
        Ok(angle)
    }
}
fn local(v:&Value,m:&Model<'_>)->Result<(Piece,[f64;2])>{
    if v.as_object().is_none_or(|v|v.len()!=2){return Err("E_BINDING: exact original mounted-rotor hold row".into());}
    let [start,end]=actual::<2>(&v["rangeSeconds"])?;
    let [t,w,z,q_end,h,q,dt]=actual::<7>(&v["hold"])?;
    let mass=m.density*m.area*h;let k=1./mass+m.arm*m.arm/m.inertia;
    let rate=m.drag*k;let omega_delta=m.arm*(q/h-m.arm*w)/(m.inertia*k);
    if start<0.||start>=end||dt<=0.||h<=0.||!k.is_finite()||!rate.is_finite()||!omega_delta.is_finite()||
        !mass.is_finite()||rate<=0.||t.abs()>m.maximum||z.abs()>m.maximum||
        (start+dt-end).abs()>f64::EPSILON*end*8. {
        return Err("E_BINDING: exact original rotor hold clock, angular domain and wet mobility".into());
    }
    Ok((Piece{start,end,dt,begin:[t,w],finish:[z,q_end],omega_delta,rate},[h,q]))
}
// Independent series encloses the time integral of exp(-x) on
// [0,1/8] without catastrophic cancellation. Otherwise directed exp.
fn mean_decay(x:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.defined||x.low<0.{return Err("E_NUMERIC: directed native rotor replay rate".into());}
    if x.high<=0.125{
        let mut term=e(1.);let mut sum=e(1.);let mut low=sum;
        for n in 1..=12{
            b.charge(8,c)?;
            term=term.mul(x.neg()).div(e((n+1)as f64));sum=sum.add(term);
            if n==11{low=sum;}
        }
        Ok(Range::interval(low.low,sum.high.min(1.)))
    }else{
        Ok(e(1.).sub(interval::exp_range(x.neg(),b,c)?).div(x))
    }
}
fn directed(p:Piece,h:f64,q:f64,m:&Model<'_>,time:Range,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    let arm=e(m.arm);let inertia=e(m.inertia);
    let mass=e(m.density).mul(e(m.area)).mul(e(h));
    let k=e(1.).div(mass).add(arm.square().div(inertia));
    let delta=arm.mul(e(q).div(e(h)).sub(arm.mul(e(p.begin[1])))).div(inertia.mul(k));
    let rate_time=e(m.drag).mul(k).mul(time);
    let loss=e(1.).sub(mean_decay(rate_time,b,c)?);
    let decay=e(1.).sub(interval::exp_range(rate_time.neg(),b,c)?);
    let elapsed=time;
    Ok([e(p.begin[0]).add(elapsed.mul(e(p.begin[1]).add(delta.mul(loss)))),
        e(p.begin[1]).add(delta.mul(decay))])
}
fn close(a:Range,tolerance:f64)->bool{a.defined&&a.low>= -tolerance&&a.high<=tolerance}
pub(crate) fn original_rows<'a>(v:&'a Value,clock:&Value)->Result<(&'a Value,&'a [Value])>{
    let rows=v["holds"].as_array().filter(|r|!r.is_empty()).ok_or("E_BINDING: complete original rotor hold population")?;
    if v["schema"]!=WINDOW||v["clock"]!=*clock||v.as_object().is_none_or(|v|v.len()!=5)||
        v["separation"]!="direct-original-surfaces; fixed-height rigid rotor beneath every original linear water face"{
        return Err("E_BINDING: rotor replay must retain its exact source clock".into());
    }
    Ok((&v["model"],rows))
}
pub(crate) fn read_row(v:&Value,m:&Model<'_>,b:&mut Budget,c:&AtomicBool)->Result<Piece>{
    b.charge(512,c)?;
    let (p,[depth,q])=local(v,m)?;
    let [angle,omega]=directed(p,depth,q,m,e(p.dt),b,c)?;
    if !close(e(p.finish[0]).sub(angle),m.angle_error)||
        !close(e(p.finish[1]).sub(omega).mul(e(m.inertia)),m.impulse_error){
        return Err("E_EVIDENCE: replayed actual wet mobility does not reproduce the retained rotor endpoints".into());
    }
    Ok(p)
}
fn selected(rows:&[Value],elapsed:f64)->Result<&Value>{
    // Exact read_row admission checks every advance and order at load.
    let index=rows.partition_point(|v|v["rangeSeconds"][1].as_f64().is_some_and(|end|end<=elapsed)).min(rows.len()-1);
    Ok(&rows[index])
}
pub(crate) fn bound_at(rows:&[Value],m:&Model<'_>,elapsed:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    b.charge(u64::from(usize::BITS-rows.len().leading_zeros())*128,c)?;
    let (p,[h,q])=local(selected(rows,elapsed)?,m)?;
    if elapsed<=p.start{return Ok(p.begin.map(e));}
    if elapsed>=p.end{return Ok(p.finish.map(e));}
    let time=e(elapsed).sub(e(p.start)).div(e(p.end).sub(e(p.start))).mul(e(p.dt));
    directed(p,h,q,m,time,b,c)
}
/// Deliberately keep the within-hold limiting analytic state and the
/// actual committed numerical endpoint in the independent enclosure.
pub(crate) fn hold_bound(v:&Value,m:&Model<'_>,elapsed:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    let (p,[depth,q])=local(v,m)?;
    if elapsed<p.start||elapsed>p.end{return Err("E_CLOCK: sample outside its actual rotor hold".into());}
    let time=if elapsed==p.start{e(0.)}else if elapsed==p.end{e(p.dt)}
        else{e(elapsed).sub(e(p.start)).div(e(p.end).sub(e(p.start))).mul(e(p.dt))};
    let proof=directed(p,depth,q,m,time,b,c)?;
    let commit=if elapsed==p.start{Some(p.begin)}else if elapsed==p.end{Some(p.finish)}else{None};
    if let Some(state)=commit{Ok(std::array::from_fn(|i|
        if proof[i].defined{Range::interval(proof[i].low.min(state[i]),proof[i].high.max(state[i]))}else{Range::interval(1.,0.)}))}
    else{Ok(proof)}
}
pub(crate) fn project(p:[f64;3],pivot:[f64;3],axis:usize,angle:f64)->[f64;3]{
    if angle==0.{return p;}
    let [a,z]=[(axis+1)%3,(axis+2)%3];
    let u=p[a]-pivot[a];let v=p[z]-pivot[z];
    let [cos,sin]=[libm::cos(angle),libm::sin(angle)];
    let mut out=p;
    out[a]=pivot[a]+cos*u-sin*v;out[z]=pivot[z]+sin*u+cos*v;out
}
pub(crate) fn project_bound(p:[f64;3],m:&Model<'_>,angle:Range,speed:Range,b:&mut Budget,c:&AtomicBool)->Result<([Range;3],[Range;3])>{
    let [a,z]=[(m.axis+1)%3,(m.axis+2)%3];
    let u=e(p[a]).sub(e(m.pivot[a]));let v=e(p[z]).sub(e(m.pivot[z]));
    let [cos,sin]=[interval::sine_cosine(angle,true,b,c)?,interval::sine_cosine(angle,false,b,c)?];
    let mut values=p.map(e);let mut rates=[e(0.);3];
    let radial=cos.mul(u).sub(sin.mul(v));let tangent=sin.mul(u).add(cos.mul(v));
    values[a]=e(m.pivot[a]).add(radial);values[z]=e(m.pivot[z]).add(tangent);
    rates[a]=speed.mul(tangent).neg();rates[z]=speed.mul(radial);
    Ok((values,rates))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    use serde_json::json;
    #[test]
    fn exact_original_hold_replays_a_rigid_arc_not_the_endpoint_chord(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let wire=json!({"schema":MODEL,"component":"wheel","pivotMetres":[0.,0.,0.],"verticalAxis":1,
            "armMetres":0.5,"inertiaKgMetresSquared":0.5,"densityKgPerCubicMetre":1.,"areaSquareMetres":1.,
            "dragKgPerSecond":1.,"maximumAbsoluteAngleRadians":2.,"maximumAngleErrorRadians":1e-10,
            "maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumProjectionErrorMetres":1e-10});
        let m=Model::read(&wire).unwrap();
        // I=1/2, arm=1/2, h=q=rho=A=1 -> mobility 3/2.
        // For omega(0)=0, at t=1:
        // omega=(2/3)*(1-exp(-1.5)), angle=(2/3)*(1-(1-exp(-1.5))/1.5).
        let omega=|t:f64|2./3.*(1.-(-1.5*t).exp());
        let theta=|t:f64|2./3.*(t-(1.-(-1.5*t).exp())/1.5);
        let hold=json!({"rangeSeconds":[0.,1.],"hold":[0.,0.,theta(1.),omega(1.),1.,1.,1.]});
        let next=read_row(&hold,&m,&mut b,&c).unwrap();
        let angle=next.angle(0.5).unwrap();
        assert!((angle-theta(0.5)).abs()<1e-13);
        assert!((angle-theta(1.)/2.).abs()>0.03);
        let original=[1.,0.25,0.];
        let result=project(original,m.pivot,m.axis,angle);
        let [a,w]=bound_at(&[hold.clone()],&m,0.5,&mut b,&c).unwrap();
        let (p,_)=project_bound(original,&m,a,w,&mut b,&c).unwrap();
        assert!(p.iter().zip(result).all(|(r,x)|r.low-1e-14<=x&&x<=r.high+1e-14));
        assert!((result[0].hypot(result[2])-1.).abs()<1e-13);
        let mut false_discharge=hold;
        false_discharge["hold"][5]=json!(0.95);
        assert!(read_row(&false_discharge,&m,&mut b,&c).is_err());
    }
}
