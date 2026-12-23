//! Explicit time sampling of actual native trajectories. Motion blur integrates
//! a uniform shutter exposure over frozen scene times; it does not claim a
//! transient speed-of-light solver or silently extrapolate an absent frame.
use super::{count,real,reserve,vec3,Budget,Result,V};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

pub(super) struct Track<const N:usize>{times:Vec<f64>,values:Vec<[V;N]>}
impl<const N:usize> Track<N>{
    fn parse(source:&Value,field:&str,program:&Value,total:&mut usize,b:&mut Budget,c:&AtomicBool,mut row:impl FnMut(&Value)->Result<[V;N]>)->Result<Option<Self>>{
        let Some(motion)=source.get("motion")else{return Ok(None);};if motion["timeUnit"]!="s"||motion["interpolation"]!="linear"{return Err("E_TYPE: actual motion clock and linear trajectory policy".into());}
        let times=motion["timesSeconds"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: nonempty authored motion clock")?;
        let values=motion[field].as_array().filter(|v|v.len()==times.len()).ok_or("E_TYPE: complete authored motion samples")?;
        *total=total.checked_add(times.len()).ok_or("E_LIMIT: physical motion admission")?;if *total>count(&program["maximumMotionKeys"])?{return Err("E_BUDGET: actual physical motion keys".into());}
        reserve(b,times.len(),8+std::mem::size_of::<[V;N]>())?;let mut clock=Vec::new();let mut samples=Vec::new();clock.try_reserve_exact(times.len())?;samples.try_reserve_exact(times.len())?;
        for(time,value)in times.iter().zip(values){b.charge((N*3+1)as u64,c)?;let time=real(time)?;if clock.last().is_some_and(|last|time<=*last){return Err("E_TYPE: strictly increasing actual motion clock".into());}clock.push(time);samples.push(row(value)?);}
        Ok(Some(Self{times:clock,values:samples}))
    }
    pub fn covers(&self,shutter:[f64;2])->Result<()>{if shutter[0]<self.times[0]||shutter[1]>*self.times.last().ok_or("E_INVARIANT: motion clock")?{return Err("E_SCOPE_UNLOADED: actual motion does not cover the requested exposure".into());}Ok(())}
    pub fn sample(&self,time:f64,b:&mut Budget,c:&AtomicBool)->Result<[V;N]>{
        b.charge((usize::BITS-self.times.len().leading_zeros())as u64+(N*12)as u64,c)?;self.covers([time,time])?;
        let end=self.times.partition_point(|t|*t<=time);if end==self.times.len()||self.times[end-1]==time{return Ok(self.values[end-1]);}
        let start=end-1;let duration=self.times[end]-self.times[start];if !duration.is_finite()||duration<=0.{return Err("E_NUMERIC: motion segment clock resolution".into());}let weight=(time-self.times[start])/duration;
        let values:[V;N]=std::array::from_fn(|index|V(std::array::from_fn(|axis|self.values[start][index].0[axis]*(1.-weight)+self.values[end][index].0[axis]*weight)));
        if values.iter().flat_map(|v|v.0).any(|v|!v.is_finite()){return Err("E_NUMERIC: native motion interpolation overflow".into());}Ok(values)
    }
}
pub(super) fn triangle(source:&Value,program:&Value,total:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Track<3>>>{
    Track::parse(source,"vertices",program,total,b,c,|v|{let v=v.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: complete triangle trajectory key")?;Ok([vec3(&v[0])?,vec3(&v[1])?,vec3(&v[2])?])})
}
pub(super) fn point(source:&Value,program:&Value,total:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Track<1>>>{Track::parse(source,"positions",program,total,b,c,|v|Ok([vec3(v)?]))}
pub(super) fn camera(source:&Value,program:&Value,total:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Track<3>>>{Track::parse(source,"poses",program,total,b,c,|v|Ok([vec3(&v["position"])?,vec3(&v["target"])?,vec3(&v["up"])?]))}
pub(super) fn shutter(camera:&Value,has_motion:bool)->Result<[f64;2]>{
    let Some(shutter)=camera.get("shutterSeconds")else{if has_motion{return Err("E_TYPE: moving physical geometry requires an explicit shutter clock".into());}return Ok([0.,0.]);};
    let rows=shutter.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual shutter opening and closing times")?;let shutter=[real(&rows[0])?,real(&rows[1])?];
    if shutter[1]<shutter[0]||!(shutter[1]-shutter[0]).is_finite(){return Err("E_TYPE: finite nonnegative actual shutter interval".into());}Ok(shutter)
}
