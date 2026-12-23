//! Equivalent conventional lowering of the representable subset of an
//! actual unwrapped fixed-axis rotation. Exact native knots remain in
//! the encoded clock. Nonlinear Hermite source arcs are split on a
//! representable glTF clock, with a directed full-interval chord bound
//! and separate verification of the actual decoded rotation accessors.
use super::{index,number,row,unsupported,Budget,Result,Value};
use crate::{native_geometry::exact_affine_enclosure,owned_mechanics::interval::{sine_cosine,Range}};
use num_bigint::BigUint;
use serde_json::json;
use std::sync::atomic::AtomicBool;

const ANGULAR_ERROR_RADIANS:f64=8e-6;
const CHORD_BUDGET_RADIANS:f64=ANGULAR_ERROR_RADIANS*0.5;
const MAXIMUM_CLOCK_KEYS:usize=16_384;
pub(super) struct Source{
    axis:usize,base:[f64;2],radius:f64,segments:Vec<Angle>,
}
struct Angle{times:[f32;2],controls:[Range;4],second:[Range;2],affine:bool}
fn magnitude(v:Range)->f64{if v.defined{v.low.abs().max(v.high.abs())}else{f64::INFINITY}}
impl Angle{
    fn contains(&self,time:f32)->bool{self.times[0]<=time&&time<=self.times[1]}
    fn parameter(&self,time:f32)->Range{
        let [a,z]=self.times;
        if time==a{return Range::exact(0.);}if time==z{return Range::exact(1.);}
        let start=Range::exact(f64::from(a));let end=Range::exact(f64::from(z));
        let phase=Range::exact(f64::from(time)).sub(start).div(end.sub(start));
        if !self.contains(time)||!phase.defined{return Range::interval(f64::INFINITY,f64::NEG_INFINITY);}
        Range::interval(phase.low.max(0.),phase.high.min(1.))
    }
    fn value(&self,time:f32)->Range{
        if time==self.times[0]{return self.controls[0];}if time==self.times[1]{return self.controls[3];}
        let u=self.parameter(time);
        let mut p=self.controls;
        let s=Range::exact(1.).sub(u);
        let mix=|a:Range,z:Range|a.mul(s).add(z.mul(u));
        if self.affine{return mix(p[0],p[3]);}
        for n in (1..=3).rev(){for i in 0..n{p[i]=mix(p[i],p[i+1]);}}
        p[0]
    }
    fn bounds(&self,a:f32,z:f32)->Option<(Range,Range,f64)>{
        if !self.contains(a)||!self.contains(z)||a>=z{return None;}
        let (left,right)=(self.value(a),self.value(z));
        if !left.defined||!right.defined{return None;}
        if self.affine{return Some((left,right,0.));}
        let x=self.parameter(a);let y=self.parameter(z);
        let mix=|u|self.second[0].mul(Range::exact(1.).sub(u)).add(self.second[1].mul(u));
        let curvature=magnitude(mix(x)).max(magnitude(mix(y)));
        let width=y.sub(x);
        let error=Range::exact(curvature).mul(width.mul(width)).mul(Range::exact(0.125));
        error.defined.then_some((left,right,error.high))
    }
}
fn checked_chord(segment:&Angle,left:f32,right:f32,radius:f64)->Option<(Range,Range,f64)>{
    let (a,z,error)=segment.bounds(left,right)?;
    let envelope=Range::exact(magnitude(a).max(magnitude(z))).add(Range::exact(error));
    if error>CHORD_BUDGET_RADIANS||!envelope.defined||envelope.high>radius||
        magnitude(z.sub(a))>=std::f64::consts::PI-4.*ANGULAR_ERROR_RADIANS{return None;}
    Some((a,z,error))
}
pub(super) fn clock_is_exact(key:&Value,time:f32,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(96,c)?;
    let numerator=key["numerator"].as_u64().ok_or("E_CLOCK: exact native lifted-key numerator")?;
    let denominator=key["denominator"].as_u64().filter(|v|*v!=0).ok_or("E_CLOCK: exact native lifted-key denominator")?;
    if !time.is_finite()||time<0.{return Ok(false);}
    let bits=time.to_bits();
    let exponent=((bits>>23)&255)as i32;
    let fraction=bits&((1u32<<23)-1);
    let significand=if exponent==0{fraction}else{fraction|(1u32<<23)};
    let shift=if exponent==0{-149}else{exponent-150};
    let left=BigUint::from(numerator);
    let right=BigUint::from(denominator)*BigUint::from(significand);
    Ok(if shift<0{(left<<shift.unsigned_abs()as usize)==right}else{left==(right<<shift as usize)})
}
pub(super) fn source(binding:&Value,coordinate:usize,joint:&Value,keys:&[Value],times:&[f32],states:&[Value],dim:usize,cubic:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Source>{
    let axis=index(&binding["axis"])?;
    let scope=&joint["rotationAxisLift"];
    let radius=number(&scope["maximumAbsRadians"])?;
    if axis>=3||binding["frame"]!="local"||binding["unit"]!="rad"||binding["kind"]!="joint"||binding["id"]!=joint["id"]
        ||binding["path"]!="rotation-axis-lift"||scope["schema"]!="asterion.native-joint-axis-lift/1"||scope["axis"]!=binding["axis"]
        ||scope["maximumAbsRadians"]!=binding["maximumAbsRadians"]||radius<=0.||!joint["limits"].is_null(){
        return Err(unsupported("the actual lifted joint and source chart authority do not match"));
    }
    let base=if joint["rotation"].is_null(){[0.,1.]}else{
        let r=row(&joint["rotation"])?;
        if r.len()!=4{return Err(unsupported("native lifted rest rotation is not a full quaternion"));}
        for k in 0..3{
            if k!=axis&&number(&r[k])?!=0.{return Err(unsupported("rest rotation is not in the same fixed-axis plane"));}
        }
        let x=number(&r[axis])?;let w=number(&r[3])?;
        if (x*x+w*w-1.).abs()>1e-6{return Err(unsupported("native lifted rest quaternion is not normalized"));}
        [x,w]
    };
    if keys.len()!=times.len()||keys.len()!=states.len()||keys.len()<2||times.first()!=Some(&0.)||
        times.windows(2).any(|p|!p[0].is_finite()||!p[1].is_finite()||p[0]>=p[1]){
        return Err("E_SHAPE: actual decoded lifted track key extent".into());
    }
    b.reserve(super::super::byte_extent(&[states.len(),64])? as u64)?;
    let mut coordinates=Vec::new();coordinates.try_reserve_exact(states.len())?;
    for (i,key) in keys.iter().enumerate(){
        if !clock_is_exact(key,times[i],b,c)?{return Err(unsupported("the actual lifted angle and GLB channel require exactly the same rational clock"));}
        let q=row(&states[i]["coordinates"])?;
        if q.len()!=dim{return Err("E_SHAPE: actual lifted GLB coordinate state width".into());}
        let angle=number(&q[coordinate])?;
        if angle.abs()>radius{return Err(unsupported("actual native lifted angular position leaves the admitted chart"));}
        coordinates.push(angle);
    }
    b.reserve(u64::try_from(times.len())?.checked_mul(384).ok_or("E_LIMIT: retained lifted Hermite source controls")?)?;
    let mut segments=Vec::new();segments.try_reserve_exact(times.len()-1)?;
    for i in 0..coordinates.len()-1{
        b.charge(96,c)?;
        let a=coordinates[i];let z=coordinates[i+1];
        let mut controls=[Range::exact(a),Range::exact(a),Range::exact(z),Range::exact(z)];
        let mut affine=true;
        if cubic{
            let v0=row(states[i].get("outgoingVelocity").unwrap_or(&states[i]["velocity"]))?;
            let v1=row(&states[i+1]["velocity"])?;
            if v0.len()!=dim||v1.len()!=dim{return Err("E_SHAPE: actual lifted GLB angular velocity width".into());}
            let v0=number(&v0[coordinate])?;let v1=number(&v1[coordinate])?;
            let dt=crate::owned_mechanics::clock_projection(&keys[i],&keys[i+1])?.1;
            if !dt.is_finite()||dt<=0.{return Err(unsupported("actual native lifted angular clock does not advance"));}
            affine=v0==v1&&exact_affine_enclosure(&[dt,-1.,1.],&[v0,z,a],0.,b,c)?==[0.,0.];
            controls[1]=controls[0].add(Range::exact(v0).mul(Range::exact(dt)).div(Range::exact(3.)));
            controls[2]=controls[3].sub(Range::exact(v1).mul(Range::exact(dt)).div(Range::exact(3.)));
        }
        let second=std::array::from_fn(|j|controls[j].sub(controls[j+1].mul(Range::exact(2.)))
            .add(controls[j+2]).mul(Range::exact(6.)));
        segments.push(Angle{times:[times[i],times[i+1]],controls,second,affine});
    }
    Ok(Source{axis,base,radius,segments})
}
pub(super) struct Portable{pub times:Vec<f32>,pub samples:Vec<[f32;4]>}
pub(super) fn samples(source:&Source,b:&mut Budget,c:&AtomicBool)->Result<Portable>{
    let (mut times,mut samples)=(Vec::new(),Vec::new());
    let [base_sin,base_cos]=source.base;
    let mut push=|time:f32,angle:Range,b:&mut Budget|->Result<()>{
        if times.len()==MAXIMUM_CLOCK_KEYS{return Err(unsupported("lifted curve needs more than the admitted conventional key budget"));}
        b.charge(64,c)?;b.reserve(128)?;
        let angle=angle.low*0.5+angle.high*0.5;
        let (sin,cos)=(libm::sin(angle*0.5),libm::cos(angle*0.5));
        let mut sample=[0.;4];sample[source.axis]=(base_sin*cos+base_cos*sin)as f32;sample[3]=(base_cos*cos-base_sin*sin)as f32;
        times.push(time);samples.push(sample);Ok(())
    };
    let first=source.segments.first().ok_or("E_SHAPE: actual lifted animation needs a source interval")?;
    push(first.times[0],first.controls[0],b)?;
    for segment in &source.segments{
        b.reserve(1024)?;
        let mut pending=Vec::new();pending.try_reserve_exact(65)?;pending.push((segment.times[0],segment.times[1],0u8));
        while let Some((a,z,depth))=pending.pop(){
            b.charge(96,c)?;
            if let Some((_,angle,_))=checked_chord(segment,a,z,source.radius){push(z,angle,b)?;continue;}
            if depth==64{return Err(unsupported("actual lifted angular curve cannot be bounded within its signed chart"));}
            let middle=(f64::from(a)*0.5+f64::from(z)*0.5)as f32;
            if middle<=a||middle>=z{return Err(unsupported("binary32 clock cannot resolve the native lifted angular curve"));}
            pending.push((middle,z,depth+1));pending.push((a,middle,depth+1));
        }
        drop(pending);b.release(1024);
    }
    drop(push);
    Ok(Portable{times,samples})
}
pub(super) fn verify(source:&Source,times:&[f32],received:&[[f32;4]],joint:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if times.len()!=received.len()||times.len()<2||times.len()>MAXIMUM_CLOCK_KEYS||
        times.first().copied()!=source.segments.first().map(|s|s.times[0])||
        times.last().copied()!=source.segments.last().map(|s|s.times[1]){
        return Err("E_EXPORT: actual decoded lifted angle clock or sample extent".into());
    }
    let mut maximum=0f64;let mut max_chord=0f64;
    let mut last:Option<([f64;2],f64)>=None;let mut native=0usize;
    for (i,q) in received.iter().enumerate(){
        b.charge(64,c)?;
        if q.iter().any(|v|!v.is_finite())||(0..3).any(|k|k!=source.axis&&q[k]!=0.){
            return Err("E_EXPORT: actual GLB lifted rotation left its original axis plane".into());
        }
        let q=[f64::from(q[source.axis]),f64::from(q[3])];
        let [x,w]=q.map(Range::exact);
        if (q[0]*q[0]+q[1]*q[1]-1.).abs()>1e-5{
            return Err("E_EXPORT: actual GLB lifted quaternion key is not unit length".into());
        }
        let t=times[i];
        let (angle,chord)=if i==0{(source.segments[0].controls[0],0.)}else{
            let segment=source.segments.get(native).ok_or("E_EXPORT: actual decoded arc exceeds native lifted clock")?;
            let (_,value,chord)=checked_chord(segment,times[i-1],t,source.radius)
                .ok_or("E_EXPORT: actual decoded arc crosses a native knot, reverses winding or exceeds its chord budget")?;
            if t==segment.times[1]{native+=1;}
            (value,chord)
        };
        let half=angle.mul(Range::exact(0.5));
        let sin=sine_cosine(half,false,b,c)?;let cos=sine_cosine(half,true,b,c)?;
        let [a,z]=source.base.map(Range::exact);
        let reference_x=a.mul(cos).add(z.mul(sin));
        let reference_w=z.mul(cos).sub(a.mul(sin));
        let along=x.mul(reference_x).add(w.mul(reference_w));
        let across=x.mul(reference_w).sub(w.mul(reference_x));
        if !along.defined||along.low<=0.||!across.defined{return Err("E_EXPORT: actual GLB lifted quaternion changed its signed arc".into());}
        // atan(r) <= r for r>=0. Multiplication by two converts the
        // quaternion-plane angle to physical rotation radians.
        let error=Range::exact(across.low.abs().max(across.high.abs())).div(Range::exact(along.low)).mul(Range::exact(2.));
        if !error.defined||error.high>ANGULAR_ERROR_RADIANS{
            return Err("E_EXPORT: actual GLB lifted orientation conversion exceeds the angular proof limit".into());
        }
        if let Some((old,old_error))=last{
            let directed=Range::exact(old[0]).mul(x).add(Range::exact(old[1]).mul(w));
            if !directed.defined||directed.low<=0.{
                return Err("E_EXPORT: decoded lifted orientations do not trace the admitted shortest signed arc".into());
            }
            // SLERP advances affinely along the same signed great circle;
            // endpoint angular error plus the native scalar chord sagitta
            // bounds the entire interval, not merely sampled raster times.
            let combined=Range::exact(error.high.max(old_error)).add(Range::exact(chord));
            if !combined.defined||combined.high>ANGULAR_ERROR_RADIANS{
                return Err("E_EXPORT: actual lifted arc exceeds its independently observed full-interval angular error".into());}
            maximum=maximum.max(combined.high);max_chord=max_chord.max(chord);
        }
        last=Some((q,error.high));
    }
    if native!=source.segments.len(){return Err("E_EXPORT: actual decoded rotation omitted an original lifted source interval".into());}
    b.reserve(4096+joint.len()as u64*2)?;
    Ok(json!({"joint":joint,"axis":source.axis,"interpolation":"glTF-LINEAR-shortest-arc","keyCount":received.len(),
        "maximumContinuousAngularErrorRadians":maximum,"maximumNativeChordErrorRadians":max_chord,
        "exactNativeClock":true,"physicalWindingPreservedOnEveryInterval":true,
        "scope":"fixed-axis linear or Hermite physical angle independently observed on every actual decoded glTF shortest arc"}))
}
