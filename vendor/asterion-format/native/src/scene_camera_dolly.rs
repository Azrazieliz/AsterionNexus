//! Native fixed-basis camera translation on an exact authored clock.
//! No target is synthesized at large origins; the admitted original
//! orientation is reused while the actual camera eye moves.
use crate::Result;
use serde_json::{json,Value};
use std::sync::atomic::{AtomicBool,Ordering};

pub(crate) const MAX_KEYS:usize=4096;
#[derive(Clone,Copy,Debug,Eq,PartialEq)]
pub(crate) enum Interpolation{Linear,Step}
#[derive(Clone,Copy,Debug)]
pub(crate) struct Key{pub rational:[u64;2],pub time:f64,pub eye:[f32;3],pub orientation:Option<[f32;4]>,pub fov:Option<f32>}
#[derive(Clone,Debug)]
pub(crate) struct Dolly{pub keys:Vec<Key>,pub interpolation:Interpolation}
pub(crate) fn normalized(q:[f32;4])->Result<[f64;4]>{
    let q=q.map(f64::from);
    let len=q.iter().fold(0f64,|sum,v|sum.hypot(*v));
    if !len.is_finite()||(len-1.).abs()>2e-6{return Err("E_TYPE: camera orientation needs an actual unit quaternion".into());}
    Ok(q.map(|v|v/len))
}
pub(crate) fn camera_basis(q:[f64;4])->[[f64;3];3]{
    let [x,y,z,w]=q;
    // Columns map camera local +X/+Y/+Z into the registered world.
    [[1.-2.*(y*y+z*z),2.*(x*y+w*z),2.*(x*z-w*y)],
        [2.*(x*y-w*z),1.-2.*(x*x+z*z),2.*(y*z+w*x)],
        [2.*(x*z+w*y),2.*(y*z-w*x),1.-2.*(x*x+y*y)]]
}
// Only [0, pi/2] is used by the shortest arc. Terms decrease and the
// omitted first term after twelve recurrences is below 2.4e-23.
fn short_sine(value:f64)->f64{
    let square=value*value;let mut term=value;let mut sum=value;
    for k in 1..=12{term=-(term*square)/f64::from((2*k)*(2*k+1));sum+=term;}
    sum
}
fn short_sine_enclosure(value:crate::owned_mechanics::interval::Range)->crate::owned_mechanics::interval::Range{
    use crate::owned_mechanics::interval::Range;
    let square=value.mul(value);let mut term=value;let mut sum=value;
    for k in 1..=12{term=term.mul(square).neg().div(Range::exact(f64::from((2*k)*(2*k+1))));sum=sum.add(term);}
    sum
}
const HALF_FOV_RAD:f64=std::f64::consts::PI/360.;
pub(crate) fn lens_scale(height:u32,field_degrees:f32)->Result<f32>{
    if height==0||!(0.01..179.).contains(&field_degrees){return Err("E_TYPE: finite animated perspective lens".into());}
    let angle=f64::from(field_degrees)*HALF_FOV_RAD;
    let value=(f64::from(height)*0.5*short_sine(std::f64::consts::FRAC_PI_2-angle)/short_sine(angle))as f32;
    if !value.is_finite()||value<=0.{return Err("E_NUMERIC: animated perspective projection scale".into());}
    Ok(value)
}
fn aligned(a:[f64;4],mut z:[f64;4])->([f64;4],f64){
    let mut cosine=a.into_iter().zip(z).map(|(a,z)|a*z).sum::<f64>();
    if cosine<0.{z=z.map(|v|-v);cosine=-cosine;}
    (z,cosine.clamp(0.,1.))
}
fn compare(a:[u64;2],z:[u64;2])->std::cmp::Ordering{
    (u128::from(a[0])*u128::from(z[1])).cmp(&(u128::from(z[0])*u128::from(a[1])))
}
pub(crate) fn shortest_rotation(a:[f32;4],z:[f32;4],u:f64)->Result<[f64;4]>{
    let a=normalized(a)?;let z=normalized(z)?;
    if !(0. ..=1.).contains(&u){return Err("E_TIME: actual scoped rotation phase".into());}
    if u==0.{return Ok(a);}if u==1.{return Ok(z);}
    let (z,cosine)=aligned(a,z);
    let (one,two)=if cosine>=1.-8.*f64::EPSILON{(1.-u,u)}else{
        let angle=libm::acos(cosine);let sine=short_sine(angle);
        (short_sine((1.-u)*angle)/sine,short_sine(u*angle)/sine)
    };
    let q:[f64;4]=std::array::from_fn(|i|one*a[i]+two*z[i]);
    let length=q.iter().map(|x|x*x).sum::<f64>().sqrt();
    if !length.is_finite()||length==0.{return Err("E_NUMERIC: actual interpolated orientation is undefined".into());}
    Ok(q.map(|v|v/length))
}
pub(crate) fn exact_time(value:&Value)->Result<[u64;2]>{
    let n=value["numerator"].as_u64().ok_or("E_CLOCK: exact nonnegative camera rational numerator")?;
    let d=value["denominator"].as_u64().filter(|v|*v!=0).ok_or("E_CLOCK: exact positive camera rational denominator")?;
    if u128::from(n)>u128::from(d)*1_000_000_000_000u128{return Err("E_CLOCK: bounded native camera time".into());}
    Ok([n,d])
}
impl Dolly{
    pub(crate) fn count(value:&Value)->Result<usize>{
        let rotates=value["schema"]=="asterion.native-camera-transform-track/1";
        let focal=value.get("verticalFovDegrees").is_some();
        if value["schema"]!="asterion.native-fixed-basis-camera-dolly/1"&&!rotates
            ||value.as_object().is_none_or(|fields|fields.len()!=4+usize::from(rotates)+usize::from(focal)){
            return Err("E_TYPE: exact native authored camera translation timeline".into());
        }
        let count=value["times"].as_array().filter(|v|(2..=MAX_KEYS).contains(&v.len())).map(Vec::len)
            .ok_or("E_LIMIT: admitted authored camera keys")?;
        if value["positions"].as_array().is_none_or(|v|v.len()!=count){return Err("E_BINDING: complete camera eye key clock incidence".into());}
        if focal&&value["verticalFovDegrees"].as_array().is_none_or(|v|v.len()!=count){
            return Err("E_BINDING: every camera pose needs its corresponding perspective lens key".into());
        }
        if rotates&&value["orientations"].as_array().is_none_or(|v|v.len()!=count){
            return Err("E_BINDING: complete camera orientation key clock incidence".into());
        }
        Ok(count)
    }
    pub(crate) fn read(value:&Value,c:&AtomicBool)->Result<Self>{
        let count=Self::count(value)?;
        let interpolation=match value["interpolation"].as_str(){
            Some("linear")=>Interpolation::Linear,Some("step")=>Interpolation::Step,
            _=>return Err("E_TYPE: native camera translation interpolation".into()),
        };
        let mut keys=Vec::new();keys.try_reserve_exact(count)?;
        for i in 0..count{
            if c.load(Ordering::Relaxed){return Err("E_CANCELLED: authored production camera key admission".into());}
            let rational=exact_time(&value["times"][i])?;
            let time=rational[0] as f64/rational[1] as f64;
            let source=value["positions"][i].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual camera eye coordinate extent")?;
            let mut eye=[0.;3];
            for (p,value) in eye.iter_mut().zip(source){
                *p=value.as_f64().filter(|v|v.is_finite()&&v.abs()<=f32::MAX as f64).ok_or("E_TYPE: finite actual camera eye")? as f32;
            }
            if i==0&&rational[0]!=0||keys.last().is_some_and(|last:&Key|
                compare(last.rational,rational)!=std::cmp::Ordering::Less||last.time>=time){
                return Err("E_CLOCK: increasing exact and native camera key clocks starting at zero".into());
            }
            let orientation=if value["schema"]=="asterion.native-camera-transform-track/1"{
                let row=value["orientations"][i].as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: actual camera quaternion key extent")?;
                let mut q=[0.;4];
                for (p,value) in q.iter_mut().zip(row){
                    *p=value.as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_TYPE: finite actual camera orientation key")? as f32;
                }
                normalized(q)?;Some(q)
            }else{None};
            let fov=if let Some(row)=value.get("verticalFovDegrees"){
                let degrees=row[i].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: actual animated vertical field of view")? as f32;
                if !(0.01..179.).contains(&degrees){return Err("E_RANGE: actual finite perspective optics".into());}
                Some(degrees)
            }else{None};
            keys.push(Key{rational,time,eye,orientation,fov});
        }
        Ok(Self{keys,interpolation})
    }
    pub(crate) fn validate_extent(&self,first:&Value,last:&Value)->Result<()>{
        if compare(self.keys[0].rational,exact_time(first)?)!=std::cmp::Ordering::Equal
            ||compare(self.keys[self.keys.len()-1].rational,exact_time(last)?)!=std::cmp::Ordering::Equal{
            return Err("E_CLOCK: actual authored camera must bind the complete retained scene clock".into());
        }
        Ok(())
    }
    pub(crate) fn sample(&self,time:f64)->Result<[f32;3]>{
        let after=self.keys.partition_point(|key|key.time<=time);
        if after==0{return Ok(self.keys[0].eye);}
        let first=self.keys[after-1];
        if after==self.keys.len()||self.interpolation==Interpolation::Step{return Ok(first.eye);}
        let last=self.keys[after];
        let mix=((time-first.time)/(last.time-first.time)).clamp(0.,1.);
        let position=std::array::from_fn(|i|if first.eye[i]==last.eye[i]{first.eye[i]}
            else{((1.-mix)*f64::from(first.eye[i])+mix*f64::from(last.eye[i]))as f32});
        if position.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite interpolated camera eye".into());}
        Ok(position)
    }
    pub(crate) fn has_orientation(&self)->bool{self.keys[0].orientation.is_some()}
    pub(crate) fn has_lens(&self)->bool{self.keys[0].fov.is_some()}
    pub(crate) fn sample_lens(&self,time:f64,exact_step:Option<[u64;2]>)->Result<Option<f32>>{
        if !self.has_lens(){return Ok(None);}
        let next=if let Some(rational)=exact_step.filter(|_|self.interpolation==Interpolation::Step){
            self.keys.partition_point(|key|compare(key.rational,rational)!=std::cmp::Ordering::Greater)
        }else{self.keys.partition_point(|key|key.time<=time)};
        let current=self.keys[next.saturating_sub(1)];
        let fov=current.fov.ok_or("E_BINDING: actual animated field of view at this key")?;
        if next==0||next==self.keys.len()||self.interpolation==Interpolation::Step{return Ok(Some(fov));}
        let later=self.keys[next];
        let new=later.fov.ok_or("E_BINDING: actual later optical key")?;
        if fov==new{return Ok(Some(fov));}
        let u=((time-current.time)/(later.time-current.time)).clamp(0.,1.);
        Ok(Some(((1.-u)*f64::from(fov)+u*f64::from(new))as f32))
    }
    pub(crate) fn linear_optical_scale(&self,time:crate::owned_mechanics::interval::Range,height:u32,
        b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<Option<crate::owned_mechanics::interval::Range>>{
        use crate::owned_mechanics::interval::Range;
        if !time.defined||!self.has_lens()||self.interpolation!=Interpolation::Linear{return Ok(None);}
        let first=time.low.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let last=time.high.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let start=self.keys.partition_point(|key|key.time<first).saturating_sub(1);
        let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
        let scalar=Range::exact;
        for pair in self.keys[start..].windows(2){
            b.charge(384,c)?;
            if pair[0].time>last{break;}
            if pair[1].time<first{continue;}
            let evaluation=Range::interval(first.max(pair[0].time),last.min(pair[1].time));
            let u=evaluation.sub(scalar(pair[0].time)).div(scalar(pair[1].time-pair[0].time));
            if !u.defined{return Ok(None);}
            let u=Range::interval(u.low.clamp(0.,1.),u.high.clamp(0.,1.));
            let a=f64::from(pair[0].fov.ok_or("E_BINDING: actual lens start value")?);
            let z=f64::from(pair[1].fov.ok_or("E_BINDING: actual lens end value")?);
            let degrees=if a==z{scalar(a)}else{scalar(1.).sub(u).mul(scalar(a)).add(u.mul(scalar(z)))};
            if !degrees.defined{return Ok(None);}
            let degrees=Range::interval(f64::from(degrees.low as f32),f64::from(degrees.high as f32));
            let angle=degrees.mul(scalar(HALF_FOV_RAD));
            let sine=short_sine_enclosure(angle);
            let cosine=short_sine_enclosure(scalar(std::f64::consts::FRAC_PI_2).sub(angle));
            if sine.low<=0.||cosine.low<=0.{return Ok(None);}
            let scale=scalar(f64::from(height)*0.5).mul(cosine).div(sine);
            if !scale.defined{return Ok(None);}
            low=low.min(f64::from(scale.low as f32));high=high.max(f64::from(scale.high as f32));
        }
        let value=Range::interval(low,high);Ok(value.defined.then_some(value))
    }

    pub(crate) fn sample_basis(&self,time:f64,exact_step:Option<[u64;2]>)->Result<Option<[[f64;3];3]>>{
        if !self.has_orientation(){return Ok(None);}
        let after=if let Some(rational)=exact_step.filter(|_|self.interpolation==Interpolation::Step){
            self.keys.partition_point(|key|compare(key.rational,rational)!=std::cmp::Ordering::Greater)
        }else{self.keys.partition_point(|key|key.time<=time)};
        let a=self.keys[after.saturating_sub(1)];
        let Some(q)=a.orientation else{return Err("E_INTEGRITY: missing bound camera orientation".into());};
        if after==0||after==self.keys.len()||self.interpolation==Interpolation::Step||a.time==time{
            return Ok(Some(camera_basis(normalized(q)?)));
        }
        let z=self.keys[after];
        let u=((time-a.time)/(z.time-a.time)).clamp(0.,1.);
        let rotation=shortest_rotation(q,z.orientation.ok_or("E_INTEGRITY: actual camera orientation key")?,u)?;
        Ok(Some(camera_basis(rotation)))
    }
    pub(crate) fn step_eye(&self,time:[u64;2])->[f32;3]{
        let at=self.keys.partition_point(|key|compare(key.rational,time)!=std::cmp::Ordering::Greater);
        self.keys[at.saturating_sub(1)].eye
    }
    pub(crate) fn check_step_knots(&self,times:&[Value],b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<()>{
        if self.interpolation!=Interpolation::Step{return Ok(());}
        let mut i=0usize;
        for time in times{
            b.charge(32,c)?;
            if i>=self.keys.len(){break;}
            match compare(self.keys[i].rational,exact_time(time)?){
                std::cmp::Ordering::Less=>return Err("E_CLOCK: a moving-camera STEP requires one actual independently verified solver boundary".into()),
                std::cmp::Ordering::Equal=>i+=1,
                _=>(),
            }
        }
        if i!=self.keys.len(){return Err("E_CLOCK: incomplete moving-camera STEP/solver incidence".into());}Ok(())
    }
    pub(crate) fn linear_eye_range(&self,time:crate::owned_mechanics::interval::Range,
        b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<[crate::owned_mechanics::interval::Range;3]>{
        use crate::owned_mechanics::interval::Range;
        if !time.defined||self.interpolation!=Interpolation::Linear{return Err("E_BINDING: finite continuous authored camera range".into());}
        let first=time.low.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let last=time.high.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];
        let start=self.keys.partition_point(|key|key.time<first).saturating_sub(1);
        for pair in self.keys[start..].windows(2){
            b.charge(96,c)?;
            if pair[0].time>last{break;}
            if pair[1].time<first{continue;}
            let evaluation=Range::interval(first.max(pair[0].time),last.min(pair[1].time));
            // Follow the same rounded denominator as the viewport. The
            // directed range encloses every binary64 phase/mix expression
            // before the renderer's monotone final binary32 conversion.
            let dt=pair[1].time-pair[0].time;
            let fraction=evaluation.sub(Range::exact(pair[0].time)).div(Range::exact(dt));
            if !fraction.defined{return Err("E_NUMERIC: moving camera interpolation loses its bounded clock".into());}
            let mix=Range::interval(fraction.low.clamp(0.,1.),fraction.high.clamp(0.,1.));
            for i in 0..3{
                let a=Range::exact(f64::from(pair[0].eye[i]));let z=Range::exact(f64::from(pair[1].eye[i]));
                let value=if a.low==z.low{a}else{Range::exact(1.).sub(mix).mul(a).add(mix.mul(z))};
                if !value.defined{return Err("E_NUMERIC: continuous camera eye range unavailable".into());}
                low[i]=low[i].min(f64::from(value.low as f32));high[i]=high[i].max(f64::from(value.high as f32));
            }
        }
        Ok(std::array::from_fn(|i|Range::interval(low[i],high[i])))
    }
    /// Enclose actual projection axes on the same recorded clock. Unlike
    /// checking only the frame raster, this covers every intermediate phase.
    pub(crate) fn linear_basis_range(&self,time:crate::owned_mechanics::interval::Range,
        b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<Option<[[crate::owned_mechanics::interval::Range;3];3]>>{
        use crate::owned_mechanics::interval::{sqrt_range,Range};
        if !time.defined||!self.has_orientation()||self.interpolation!=Interpolation::Linear{return Ok(None);}
        let first=time.low.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let last=time.high.clamp(self.keys[0].time,self.keys[self.keys.len()-1].time);
        let mut low=[[f64::INFINITY;3];3];let mut high=[[f64::NEG_INFINITY;3];3];
        let mut include=|candidate:[[Range;3];3]|->bool{
            for i in 0..3{for j in 0..3{
                let value=if i==2{candidate[i][j].neg()}else{candidate[i][j]};
                if !value.defined{return false;}
                low[i][j]=low[i][j].min(f64::from(value.low as f32));
                high[i][j]=high[i][j].max(f64::from(value.high as f32));
            }}
            true
        };
        let scalar=Range::exact;
        let square=|v:Range|{
            if !v.defined{return v;}
            let least=if v.low<=0.&&v.high>=0.{0.}else{v.low.abs().min(v.high.abs())};
            let most=v.low.abs().max(v.high.abs());
            Range::interval(scalar(least).mul(scalar(least)).low.max(0.),scalar(most).mul(scalar(most)).high)
        };
        let start=self.keys.partition_point(|key|key.time<first).saturating_sub(1);
        for pair in self.keys[start..].windows(2){
            b.charge(768,c)?;
            if pair[0].time>last{break;}
            if pair[1].time<first{continue;}
            let q=normalized(pair[0].orientation.ok_or("E_BINDING: original rotating camera key")?)?;
            let endpoint=normalized(pair[1].orientation.ok_or("E_BINDING: original rotating camera end key")?)?;
            if first<=pair[0].time&&pair[0].time<=last&&!include(camera_basis(q).map(|a|a.map(scalar))){return Ok(None);}
            if first<=pair[1].time&&pair[1].time<=last&&!include(camera_basis(endpoint).map(|a|a.map(scalar))){return Ok(None);}
            let (z,cosine)=aligned(q,endpoint);
            let evaluation=Range::interval(first.max(pair[0].time),last.min(pair[1].time));
            let dt=pair[1].time-pair[0].time;
            let fraction=evaluation.sub(scalar(pair[0].time)).div(scalar(dt));
            if !fraction.defined{return Ok(None);}
            let u=Range::interval(fraction.low.clamp(0.,1.),fraction.high.clamp(0.,1.));
            let v=scalar(1.).sub(u);
            let (a,t)=if cosine>=1.-8.*f64::EPSILON{(v,u)}else{
                let angle=libm::acos(cosine);let d=scalar(short_sine(angle));
                (short_sine_enclosure(v.mul(scalar(angle))).div(d),short_sine_enclosure(u.mul(scalar(angle))).div(d))
            };
            let unnormalized:[Range;4]=std::array::from_fn(|i|a.mul(scalar(q[i])).add(t.mul(scalar(z[i]))));
            let sum=unnormalized.into_iter().fold(scalar(0.),|a,q|a.add(square(q)));
            let norm=sqrt_range(sum,b,c)?;
            if !norm.defined||norm.low<=0.{return Ok(None);}
            let [x,y,z,w]=unnormalized.map(|axis|axis.div(norm));
            let one=scalar(1.);let two=scalar(2.);
            let xx=x.mul(x);let yy=y.mul(y);let zz=z.mul(z);
            let basis=[
                [one.sub(two.mul(yy.add(zz))),two.mul(x.mul(y).add(w.mul(z))),two.mul(x.mul(z).sub(w.mul(y)))],
                [two.mul(x.mul(y).sub(w.mul(z))),one.sub(two.mul(xx.add(zz))),two.mul(y.mul(z).add(w.mul(x)))],
                [two.mul(x.mul(z).add(w.mul(y))),two.mul(y.mul(z).sub(w.mul(x))),one.sub(two.mul(xx.add(yy)))],
            ];
            if !include(basis){return Ok(None);}
        }
        let result=std::array::from_fn(|i|std::array::from_fn(|j|Range::interval(low[i][j],high[i][j])));
        Ok(result.iter().flatten().all(|v|v.defined).then_some(result))
    }
    pub(crate) fn value(&self)->Value{
        let mut record=json!({"schema":if self.has_orientation(){"asterion.native-camera-transform-track/1"}
                else{"asterion.native-fixed-basis-camera-dolly/1"},
            "times":self.keys.iter().map(|k|json!({"numerator":k.rational[0],"denominator":k.rational[1]})).collect::<Vec<_>>(),
            "positions":self.keys.iter().map(|k|k.eye).collect::<Vec<_>>(),
            "interpolation":match self.interpolation{Interpolation::Linear=>"linear",Interpolation::Step=>"step"}});
        if self.has_orientation(){record["orientations"]=json!(self.keys.iter().map(|k|k.orientation).collect::<Vec<_>>());}
        if self.has_lens(){record["verticalFovDegrees"]=json!(self.keys.iter().map(|k|k.fov).collect::<Vec<_>>());}
        record
    }
}
