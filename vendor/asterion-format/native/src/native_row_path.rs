//! Pure native reduction of an ordered series of measured records. All
//! intervals come from a declared, strictly increasing coordinate. No
//! sorting, inferred frame period, implicit wrap, interpolation across
//! missing observations, or correspondence between independent records.
use super::{Budget,Result,Value};
use super::row_correlation::{Axis,Sum};

#[derive(Clone,Copy,PartialEq)]
pub(super) enum Method{Integral,Mean,Variation,Secant,RmsRate,Travel,Turn,Fan,Response,Innovation,Cascade}
pub(super) const SINGLE:[Method;5]=[Method::Integral,Method::Mean,Method::Variation,Method::Secant,Method::RmsRate];
pub(super) const PAIRED:[Method;3]=[Method::Travel,Method::Turn,Method::Fan];
pub(super) const MEMORY:[Method;3]=[Method::Response,Method::Innovation,Method::Cascade];
impl Method{
    pub(super) fn name(self)->&'static str{match self{
        Self::Integral=>"trapezoid-integral",Self::Mean=>"interval-mean",Self::Variation=>"total-variation",
        Self::Secant=>"endpoint-rate",Self::RmsRate=>"interval-rms-rate",Self::Travel=>"track-distance",
        Self::Turn=>"signed-turn",Self::Fan=>"signed-fan-area",
        Self::Response=>"interval-response",Self::Innovation=>"interval-innovation",
        Self::Cascade=>"interval-cascade",
    }}
}
struct Fields<'a>{axis:Axis<'a>,signal:Axis<'a>,other:Option<Axis<'a>>,method:Method,memory:Option<f64>,per_row:u64}
fn fields(term:&Value)->Result<Fields<'_>>{
    let method=SINGLE.into_iter().chain(PAIRED).chain(MEMORY).find(|m|term["method"]==m.name())
        .ok_or("E_TYPE: unknown path measurement")?;
    let paired=PAIRED.contains(&method);
    let memory=if MEMORY.contains(&method){
        let t=super::numeric(&term["memoryScale"])?;
        if !t.is_finite()||t<=0.{return Err("E_TYPE: finite positive memory scale in axis units".into())}
        Some(t)
    }else{None};
    if term.as_object().is_none_or(|o|o.len()!=5+usize::from(paired)+usize::from(memory.is_some()))||term["op"]!="statistics.row-path"||
        !term["value"].is_object()||term.get("other").is_some()!=paired{
        return Err("E_TYPE: exact ordered path expression".into())
    }
    let axis=Axis::parse(&term["axis"])?;
    let signal=Axis::parse(&term["signal"])?;
    let other=if paired{Some(Axis::parse(&term["other"])?)}else{None};
    if axis.path==signal.path||other.is_some_and(|v|v.path==signal.path||v.path==axis.path){
        return Err("E_TYPE: distinct path coordinates".into())
    }
    let per_row=192+256*u64::from(memory.is_some())+(axis.path.len()+signal.path.len()+other.map_or(0,|v|v.path.len()))as u64;
    Ok(Fields{axis,signal,other,method,memory,per_row})
}
pub(super) fn check(term:&Value)->Result<()>{fields(term).map(|_|())}
pub(super) fn work(term:&Value,rows:u64)->Result<u64>{
    rows.checked_mul(fields(term)?.per_row).ok_or_else(||"E_LIMIT: ordered measurements".into())
}

#[derive(Clone,Copy)]
struct Point{t:f64,y:f64,z:f64}
impl Fields<'_>{
    fn point(&self,row:&Value)->Result<Option<Point>>{
        let Some(t)=self.axis.read(row)?else{return Ok(None)};
        let Some(y)=self.signal.read(row)?else{return Ok(None)};
        let z=if let Some(axis)=self.other{
            let Some(z)=axis.read(row)?else{return Ok(None)};z
        }else{0.};
        Ok(Some(Point{t,y,z}))
    }
}
fn midpoint(a:f64,b:f64)->f64{
    let sum=a+b;
    if sum.is_finite(){sum*0.5}else{a*0.5+b*0.5}
}
fn rate(a:f64,b:f64,dt:f64)->f64{
    let d=b-a;
    if d.is_finite(){d/dt}else{b/dt-a/dt}
}

// End-stamped observations; no resampling or unobserved values inserted.
// Use the smaller of the two weights to preserve small updates and the
// remaining tail. Handle opposite-signed extremes without forming b-a.
fn response(a:f64,z:f64,keep:f64,take:f64)->f64{
    let delta=z-a;
    if !delta.is_finite(){a*keep+z*take}
    else if take<=keep{a+delta*take}
    else{z-delta*keep}
}

// The same borrowed-row kernel computes both fitted predictors and actual
// program values. Undefined data abstains; a bad descriptor, exhausted
// grant or cancellation is not an abstention.
pub(super) fn measure(term:&Value,rows:&[Value],b:&mut Budget<'_>)->Result<Option<f64>>{
    let f=fields(term)?;
    b.check()?;
    if rows.len()<2||rows.len()<3&&matches!(f.method,Method::Turn|Method::Fan){return Ok(None)}
    b.charge(2*f.per_row,0)?;
    let Some(first)=f.point(&rows[0])?else{return Ok(None)};
    let Some(last)=f.point(&rows[rows.len()-1])?else{return Ok(None)};
    let span=last.t-first.t;
    if !span.is_finite()||span<=0.{return Ok(None)}
    let mut prev=first;
    let mut total=Sum::default();
    let (mut stage,mut cascade,mut innovation)=(first.y,first.y,0.);
    let mut speed=0.;
    let mut direction:Option<[f64;2]>=None;
    for block in rows[1..].chunks(128){
        b.charge(block.len()as u64*f.per_row,0)?;
        for row in block{
            let Some(p)=f.point(row)?else{return Ok(None)};
            let dt=p.t-prev.t;
            if !dt.is_finite()||dt<=0.{return Ok(None)}
            let (dy,dz)=(p.y-prev.y,p.z-prev.z);
            let step=match f.method{
                Method::Response|Method::Innovation|Method::Cascade=>{
                    let scale=f.memory.ok_or("E_TYPE: memory observation scale")?;
                    let ratio=dt/scale;
                    if ratio==0.{return Ok(None)}
                    let keep=libm::exp(-ratio);
                    let take= -libm::expm1(-ratio);
                    if f.method==Method::Innovation{
                        // Subtract before mixing: y - stage would round to
                        // zero for a finite but nearly forgotten residual.
                        let d=p.y-stage;
                        innovation=if d.is_finite(){d*keep}else{p.y*keep-stage*keep};
                    }
                    stage=response(stage,p.y,keep,take);
                    if f.method==Method::Cascade{
                        cascade=response(cascade,stage,keep,take);
                    }
                    if !stage.is_finite()||!cascade.is_finite(){return Ok(None)}
                    0.
                }
                Method::Integral=>dt*midpoint(prev.y,p.y),
                Method::Mean=>{
                    let weight=dt/span;
                    let mean=midpoint(prev.y,p.y);
                    if weight<f64::MIN_POSITIVE{(dt*mean)/span}else{weight*mean}
                }
                Method::Variation=>dy.abs(),
                Method::Secant=>0., // still validate every intervening measurement
                Method::RmsRate=>{
                    let weighted=rate(prev.y,p.y,dt)*(libm::sqrt(dt)/libm::sqrt(span));
                    speed=libm::hypot(speed,weighted);0.
                }
                Method::Travel=>libm::hypot(dy,dz),
                Method::Turn=>{
                    let length=libm::hypot(dy,dz);
                    if !length.is_finite()||length<=0.{return Ok(None)}
                    let now=[dy/length,dz/length];
                    let angle=if let Some(before)=direction{
                        let cross=before[0]*now[1]-before[1]*now[0];
                        let dot=before[0]*now[0]+before[1]*now[1];
                        // A reversal does not identify left vs right.
                        if dot<0.&&cross.abs()<=32.*f64::EPSILON{return Ok(None)}
                        libm::atan2(cross,dot)
                    }else{0.};
                    direction=Some(now);angle
                }
                Method::Fan=>0.5*((prev.y-first.y)*(p.z-first.z)-(prev.z-first.z)*(p.y-first.y)),
            };
            if !step.is_finite(){return Ok(None)}
            total.add(step);prev=p;
        }
    }
    let result=match f.method{
        Method::Secant=>rate(first.y,last.y,span),
        Method::RmsRate=>speed,
        Method::Response=>stage,
        Method::Innovation=>innovation,
        Method::Cascade=>cascade,
        _=>total.total(),
    };
    Ok(result.is_finite().then_some(result))
}

#[cfg(test)]
mod tests{
    use super::*;
    use serde_json::json;
    use std::sync::atomic::AtomicBool;
    fn expression(method:Method)->Value{
        let mut term=json!({"op":"statistics.row-path","method":method.name(),"value":{"op":"input","path":"/rows"},
            "axis":{"path":"/t","kind":"number"},"signal":{"path":"/u","kind":"number"}});
        if PAIRED.contains(&method){term["other"]=json!({"path":"/v","kind":"number"});}
        term
    }
    #[test]
    fn actual_vm_uses_irregular_intervals_and_signed_open_path_measures()->Result<()>{
        let input=json!({"rows":[{"t":2,"u":1,"v":1},{"t":3,"u":4,"v":1},{"t":6,"u":4,"v":5}]});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        for (method,expected)in [(Method::Integral,14.5),(Method::Mean,3.625),(Method::Secant,0.75),
            (Method::Variation,3.),(Method::RmsRate,1.5),(Method::Travel,7.),
            (Method::Turn,std::f64::consts::FRAC_PI_2),(Method::Fan,6.)]{
            let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":expression(method)});
            let actual=crate::native_program::execute(&program,&input,&mut b,&mut |_,_,_,_|Err("not an effect".into()))?;
            assert!((actual.as_f64().unwrap()-expected).abs()<1e-12);
        }
        Ok(())
    }
    #[test]
    fn duplicate_coordinates_reversal_missing_axes_and_arbitrary_methods_abstain_or_fail()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut path=vec![json!({"t":0,"u":0,"v":1}),json!({"t":1,"u":1,"v":1}),json!({"t":2,"u":0,"v":1})];
        let mut term=expression(Method::Turn);
        assert!(measure(&term,&path,&mut b)?.is_none());
        path[1]["t"]=json!(0);
        assert!(measure(&expression(Method::Secant),&path,&mut b)?.is_none());
        term["other"]["path"]=json!("/t");
        assert!(check(&term).is_err());
        term["method"]=json!("unknown");
        assert!(check(&term).is_err());
        assert!(measure(&expression(Method::Travel),&[json!({"t":0}),json!({"t":2})],&mut b).is_err());
        Ok(())
    }
}
