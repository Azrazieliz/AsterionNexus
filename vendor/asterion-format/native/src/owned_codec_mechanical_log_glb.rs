//! Conventional export of actual local exponential joint coordinates and
//! ordered two-factor charts. The authoring and decoded proofs operate on
//! the retained coordinates, not on a surrogate animation.
use super::{axis_glb,index,number,row,seconds,unsupported,Budget,Result,Value};
use crate::owned_mechanics::interval::{rotation_increment_enclosure,sqrt_range,Range};
use serde_json::json;
use std::sync::atomic::AtomicBool;

const ANGULAR_ERROR:f64=4e-5;
// Native pose materialization rounds the already composed quaternion to
// four binary32 channels before its orientation is used.
const NATIVE_PRESENTER_ANGULAR_GUARD:f64=16.*f32::EPSILON as f64;
const MAXIMUM_KEYS:usize=16_384;
type Q=[Range;4];
type Cart=[Range;3];
type Controls=[[Range;4];3];
pub(super) type Binding=[[[Option<usize>;3];2];2];

fn e(v:f64)->Range{Range::exact(v)}
fn square(x:Range)->Range{
    if !x.defined{return x;}
    let v=x.mul(x);if v.defined{Range::interval(v.low.max(0.),v.high)}else{v}
}
fn norm<const N:usize>(v:[Range;N],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sqrt_range(v.into_iter().fold(e(0.),|a,x|a.add(square(x))),b,c)
}
fn normalize(q:Q,b:&mut Budget,c:&AtomicBool)->Result<Q>{
    let d=norm(q,b,c)?;
    if !d.defined||d.low<=0.{return Err("E_EXPORT: actual decoded rotational norm is not provably positive".into());}
    Ok(q.map(|v|v.div(d)))
}
fn multiply([a,b,c,d]:Q,[x,y,z,w]:Q)->Q{
    [d.mul(x).add(a.mul(w)).add(b.mul(z)).sub(c.mul(y)),
     d.mul(y).add(b.mul(w)).add(c.mul(x)).sub(a.mul(z)),
     d.mul(z).add(c.mul(w)).add(a.mul(y)).sub(b.mul(x)),
     d.mul(w).sub(a.mul(x)).sub(b.mul(y)).sub(c.mul(z))]
}
fn mean(x:Range)->f64{x.low*0.5+x.high*0.5}
fn blend(a:Range,z:Range,u:Range)->Range{
    if u.low==0.&&u.high==0.{a}else if u.low==1.&&u.high==1.{z}
    else{a.mul(e(1.).sub(u)).add(z.mul(u))}
}
fn at<const N:usize>(mut p:[Range;N],u:Range)->Range{
    for i in (1..N).rev(){for j in 0..i{p[j]=blend(p[j],p[j+1],u);}}
    p[0]
}
fn hull(a:Range,z:Range)->Range{
    if !a.defined||!z.defined{return Range::interval(f64::INFINITY,f64::NEG_INFINITY);}
    Range::interval(a.low.min(z.low),a.high.max(z.high))
}

pub(super) fn enroll(bindings:&[Value],joint:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(Binding,[f64;2],Vec<usize>)>>{
    let mut keys=[[[None;3];2];2];let mut used=Vec::new();
    let mut radii=[std::f64::consts::PI;2];
    let id=joint["id"].as_str().ok_or("E_BINDING: native rotation chart joint identity")?;
    for (i,key) in bindings.iter().enumerate(){
        b.charge(4,c)?;
        if key["kind"]!="joint"||key["id"]!=id{continue;}
        let (mode,factor)=match key["path"].as_str(){
            Some("rotation-log")=>(0,0),Some("rotation-log-factor")=>(1,index(&key["factor"])?),
            _=>continue,
        };
        let axis=index(&key["axis"])?;
        if key["frame"]!="local"||key["unit"]!="rad"||axis>=3||factor>=2||
            keys[mode][factor][axis].replace(i).is_some(){
            return Err("E_BINDING: exact declared local joint chart coordinate incidence".into());
        }
        if mode==1{
            let scopes=joint["rotationLogFactors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: native ordered rotation chart grant")?;
            if !joint["limits"].is_null(){return Err("E_BINDING: ordered rotation chart conflicts with raw rotation limits".into());}
            for (j,scope) in scopes.iter().enumerate(){
                radii[j]=number(&scope["maximumRadiusRadians"])?;
                if scope["schema"]!="asterion.native-local-rotation-factor/1"||index(&scope["factor"])?!=j||
                    radii[j]<=0.||radii[j]>std::f64::consts::PI{
                    return Err("E_BINDING: actual ordered native chart radius and order".into());
                }
            }
            if key["maximumRadiusRadians"]!=scopes[factor]["maximumRadiusRadians"]{
                return Err("E_BINDING: exact native source-to-ordered-chart grant".into());
            }
        }
        b.reserve(32)?;used.push(i);
    }
    if used.is_empty(){return Ok(None);}
    if keys[0][0].iter().any(Option::is_some)&&keys[1].iter().flatten().any(Option::is_some){
        return Err("E_BINDING: one joint cannot substitute ordered factors for a single rotation log".into());
    }
    Ok(Some((keys,radii,used)))
}
struct Span{time:[f32;2],curves:[Controls;2],linear:bool}
impl Span{
    fn contains(&self,time:f32)->bool{self.time[0]<=time&&time<=self.time[1]}
    fn phase(&self,t:f32)->Range{
        let [a,z]=self.time;
        if t==a{return e(0.);}if t==z{return e(1.);}
        let start=e(f64::from(a));let end=e(f64::from(z));
        let p=e(f64::from(t)).sub(start).div(end.sub(start));
        if !p.defined||!self.contains(t){return Range::interval(f64::INFINITY,f64::NEG_INFINITY);}
        Range::interval(p.low.max(0.),p.high.min(1.))
    }
    fn value(&self,u:Range)->[Cart;2]{
        self.curves.map(|r|r.map(|p|if self.linear{blend(p[0],p[3],u)}else{at(p,u)}))
    }
    fn bound(&self,start:f32,end:f32,radii:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
        b.charge(128,c)?;
        if !self.contains(start)||!self.contains(end)||start>=end{return Ok(None);}
        let (u,z)=(self.phase(start),self.phase(end));
        if !u.defined||!z.defined{return Ok(None);}
        let width=z.sub(u);
        let mut speed=e(0.);let mut acceleration=e(0.);
        for (i,axes) in self.curves.iter().enumerate(){
            let derivative=axes.map(|p|{
                if self.linear{p[3].sub(p[0])}else{
                    let v=std::array::from_fn::<_,3,_>(|j|p[j+1].sub(p[j]).mul(e(3.)));
                    // Derivative is quadratic. Its Bernstein control hull
                    // bounds the whole interval; projection stays sound
                    // even if the native chart crosses a zero derivative.
                    v.into_iter().reduce(hull).unwrap_or(e(0.))
                }
            });
            let second=axes.map(|p|{
                if self.linear{e(0.)}else{
                    let v=std::array::from_fn::<_,2,_>(|j|p[j].sub(p[j+1].mul(e(2.))).add(p[j+2]).mul(e(6.)));
                    hull(blend(v[0],v[1],u),blend(v[0],v[1],z))
                }
            });
            let ds=norm(derivative,b,c)?;
            let dds=norm(second,b,c)?;
            let origin=norm(self.value(u)[i],b,c)?;
            let radius=origin.add(ds.mul(width));
            if !radius.defined||radius.high>=radii[i]||!dds.defined{return Ok(None);}
            speed=speed.add(ds.mul(e(0.5)));
            acceleration=acceleration.add(dds.mul(e(0.5)));
        }
        // Duhamel's derivative of exp of a pure quaternion uses products
        // of unit quaternions. For two ordered factors the cross term is
        // included by squaring the sum of the factor speed bounds.
        let speed_on_arc=speed.mul(width);
        let chord=acceleration.add(square(speed)).mul(square(width)).mul(e(0.125));
        Ok((speed_on_arc.defined&&chord.defined).then_some((speed_on_arc.high,chord.high)))
    }
}
pub(super) struct Source{spans:Vec<Span>,base:Q,radii:[f64;2]}
impl Source{
    fn quaternion(&self,span:&Span,time:f32,b:&mut Budget,c:&AtomicBool)->Result<Q>{
        let [a,z]=span.value(span.phase(time));
        let first=rotation_increment_enclosure(a,b,c)?;
        let second=rotation_increment_enclosure(z,b,c)?;
        Ok(multiply(multiply(self.base,first),second))
    }
}
pub(super) fn source(joint:&Value,indices:Binding,radii:[f64;2],keys:&[Value],states:&[Value],dim:usize,cubic:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Source>{
    if keys.len()!=states.len()||keys.len()<2||keys.len()>MAXIMUM_KEYS{return Err(unsupported("actual native local chart key extent"));}
    b.reserve(u64::try_from(keys.len())?.checked_mul(1536).ok_or("E_LIMIT: actual native rotation chart source")?)?;
    let base=if joint["rotation"].is_null(){[e(0.),e(0.),e(0.),e(1.)]}else{
        let data=row(&joint["rotation"])?;
        if data.len()!=4{return Err(unsupported("actual complete original rest quaternion"));}
        let mut raw=[e(0.);4];for(i,v)in data.iter().enumerate(){raw[i]=e(f64::from(number(v)? as f32));}
        let length=norm(raw,b,c)?;
        if !length.defined||length.low<0.99999||length.high>1.00001{return Err(unsupported("actual original rest quaternion must be unit"));}raw
    };
    let base=normalize(base,b,c)?;
    let mut times=Vec::new();times.try_reserve_exact(keys.len())?;
    for key in keys{
        b.charge(16,c)?;let time=seconds(key)? as f32;
        if !axis_glb::clock_is_exact(key,time,b,c)?||times.last().is_some_and(|last|*last>=time){
            return Err(unsupported("actual local chart clocks must be distinct exact conventional knots"));
        }
        times.push(time);
    }
    if times[0]!=0.{return Err("E_CLOCK: native local rotation chart timeline origin".into());}
    let use_chain=indices[1].iter().flatten().any(Option::is_some);
    let indices=indices[usize::from(use_chain)];
    let mut spans=Vec::new();spans.try_reserve_exact(times.len()-1)?;
    for i in 0..times.len()-1{
        b.charge(96,c)?;
        let dt=crate::owned_mechanics::clock_projection(&keys[i],&keys[i+1])?.1;
        if dt<=0.||!dt.is_finite(){return Err("E_CLOCK: native local rotation chart interval".into());}
        let fields=|k:usize,key:&str|->Result<&[Value]>{
            let v=row(&states[k][key])?;
            if v.len()!=dim{return Err("E_SHAPE: actual native mechanical state width".into());}Ok(v)
        };
        let a=fields(i,"coordinates")?;let z=fields(i+1,"coordinates")?;
        let right=if states[i].get("outgoingVelocity").is_some(){"outgoingVelocity"}else{"velocity"};
        let va=if cubic{Some(fields(i,right)?)}else{None};
        let vz=if cubic{Some(fields(i+1,"velocity")?)}else{None};
        let mut curves=[[[e(0.);4];3];2];
        for (f,factor) in indices.iter().enumerate(){for (axis,key) in factor.iter().copied().enumerate(){
            let Some(k)=key else{continue;};
            let a=e(number(&a[k])?);let z=e(number(&z[k])?);
            let va=va.map(|v|number(&v[k])).transpose()?.unwrap_or(0.);
            let vz=vz.map(|v|number(&v[k])).transpose()?.unwrap_or(0.);
            let h=e(dt).div(e(3.));
            curves[f][axis]=[a,a.add(h.mul(e(va))),z.sub(h.mul(e(vz))),z];
        }}
        spans.push(Span{time:[times[i],times[i+1]],curves,linear:!cubic});
    }
    Ok(Source{spans,base,radii})
}
pub(super) fn lower(source:&Source,b:&mut Budget,c:&AtomicBool)->Result<axis_glb::Portable>{
    let(mut times,mut samples)=(Vec::new(),Vec::new());
    let mut push=|span:&Span,time:f32,b:&mut Budget|->Result<()>{
        if times.len()==MAXIMUM_KEYS{return Err(unsupported("actual rotation chart exceeds the bounded conventional key count"));}
        b.reserve(128)?;let q=source.quaternion(span,time,b,c)?;
        if q.iter().any(|v|!v.defined){return Err(unsupported("actual source exponential cannot be certified at a conventional key"));}
        times.push(time);samples.push(q.map(|v|mean(v)as f32));Ok(())
    };
    let first=source.spans.first().ok_or("E_CLOCK: actual source rotation chart span")?;
    push(first,first.time[0],b)?;
    for span in &source.spans{
        b.reserve(1024)?;let mut pending=Vec::new();pending.try_reserve_exact(65)?;
        pending.push((span.time[0],span.time[1],0u8));
        while let Some((a,z,depth))=pending.pop(){
            if let Some((speed,source_error))=span.bound(a,z,source.radii,b,c)?{
                // Conservative producer prefilter. The decoded verifier
                // independently computes the actual great-circle sagitta.
                if speed<0.25&&4.*(source_error+2.*speed*speed)<ANGULAR_ERROR*0.5{push(span,z,b)?;continue;}
            }
            let mid=(f64::from(a)*0.5+f64::from(z)*0.5)as f32;
            if depth==64||mid<=a||mid>=z{return Err(unsupported("actual native rotation chart cannot be enclosed at conventional clock precision"));}
            pending.push((mid,z,depth+1));pending.push((a,mid,depth+1));
        }
        drop(pending);b.release(1024);
    }
    drop(push);
    Ok(axis_glb::Portable{times,samples})
}
pub(super) fn verify(source:&Source,times:&[f32],sample:&[[f32;4]],id:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if sample.len()!=times.len()||times.len()<2||times.len()>MAXIMUM_KEYS||
        times.first().copied()!=source.spans.first().map(|s|s.time[0])||
        times.last().copied()!=source.spans.last().map(|s|s.time[1]){
        return Err("E_EXPORT: actual decoded local rotation key or clock extent".into());
    }
    let mut index=0usize;let mut previous:Option<(Q,f64)>=None;let mut maximum=0f64;
    for (i,&time) in times.iter().enumerate(){
        b.charge(48,c)?;
        let span=source.spans.get(index).ok_or("E_CLOCK: decoded rotation chart exceeds source domain")?;
        let bound=if i==0{0.}else{
            span.bound(times[i-1],time,source.radii,b,c)?.ok_or("E_EXPORT: actual decoded arc skips a native knot or leaves its chart")?.1
        };
        let raw=sample[i].map(|v|e(f64::from(v)));
        let unit=norm(raw,b,c)?;
        if !unit.defined||unit.low<0.99999||unit.high>1.00001{return Err("E_EXPORT: actual decoded rotation chart key is not unit".into());}
        let decoded=normalize(raw,b,c)?;
        let expected=source.quaternion(span,time,b,c)?;
        let distance=norm(std::array::from_fn::<_,4,_>(|j|decoded[j].sub(expected[j])),b,c)?;
        if !distance.defined||distance.high>=0.25{return Err("E_EXPORT: decoded chart rotation changed its signed source key".into());}
        if let Some((old,error))=previous{
            let dot=(0..4).fold(e(0.),|acc,j|acc.add(old[j].mul(decoded[j])));
            if !dot.defined||dot.low<=0.{return Err("E_EXPORT: decoded chart rotation changed shortest-arc winding".into());}
            let chord=norm(std::array::from_fn::<_,4,_>(|j|decoded[j].sub(old[j])),b,c)?;
            // For a unit chord of length d <= 1, the great-circle angle
            // 2 asin(d/2) is bounded by 2 d. Its second derivative
            // bounds portable curvature independently of native data.
            if !chord.defined||chord.high>1.{return Err("E_EXPORT: decoded chart arc lacks a bounded great-circle chord".into());}
            let portable=square(chord.mul(e(2.))).mul(e(0.125));
            let displacement=e(distance.high.max(error)).add(e(bound)).add(portable);
            // The physical rotation angle between two unit quaternions is
            // <= 4 d in this local displacement range.
            let angle=displacement.mul(e(4.)).add(e(NATIVE_PRESENTER_ANGULAR_GUARD));
            if !angle.defined||angle.high>ANGULAR_ERROR{return Err("E_EXPORT: actual conventional local rotation exceeds its independent interval error".into());}
            maximum=maximum.max(angle.high);
        }
        previous=Some((decoded,distance.high));
        if time==span.time[1]{index+=1;}
    }
    if index!=source.spans.len(){return Err("E_EXPORT: actual decoded local rotation omitted a native span".into());}
    b.reserve(4096+id.len()as u64*2)?;
    Ok(json!({"joint":id,"representation":"native-local-exponential-joint-chart","keyCount":times.len(),
        "nativeIntervalCount":index,"maximumContinuousAngularErrorRadians":maximum,
        "nativePresentationGuardRadians":NATIVE_PRESENTER_ANGULAR_GUARD,"exactNativeClock":true,
        "physicalWindingPreservedOnEveryInterval":true}))
}
