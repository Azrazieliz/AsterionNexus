//! Conventional, binary32 mounted-rotor key preparation and an independent
//! continuous error gate. Transform a local rotor mesh by the constant
//! pivot and a GLB LINEAR quaternion sampler. Deliberately qualify both
//! shortest-arc spherical and normalized-linear readers. No GLB bytes are
//! emitted or claimed verified here; decoded bytes can supply the candidate
//! to the same numerical observer before a future full-scene export.
use super::{bytes,cycle,interval::{self,Range},real,rotor_replay as native,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

const POLICY:&str="asterion.authorized-conventional-immersed-rotor-approximation/1";
const CANDIDATE:&str="asterion.binary32-conventional-rotor-transform-keys/1";
fn e(v:f64)->Range{Range::exact(v)}
fn abs(r:Range)->f64{if r.defined{r.low.abs().max(r.high.abs())}else{f64::INFINITY}}
fn hull(a:Range,z:Range)->Range{
    if a.defined&&z.defined{Range::interval(a.low.min(z.low),a.high.max(z.high))}else{Range::interval(1.,0.)}
}
fn array(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: exact conventional rotor array".into())}
fn positive(v:&Value)->Result<f64>{let x=real(v)?;if x<=0.{return Err("E_SCOPE: signed positive conventional rotor error budget".into());}Ok(x)}
fn f32_wire(v:&Value)->Result<f64>{
    let x=real(v)?;
    if f64::from(x as f32)!=x{return Err("E_BINDING: exact finite binary32 conventional rotor datum".into());}
    Ok(x)
}
fn f32_row<const N:usize>(v:&Value)->Result<[f64;N]>{
    let v=array(v)?;if v.len()!=N{return Err("E_BINDING: exact conventional rotor binary32 vector extent".into());}
    let mut out=[0.;N];for(i,v)in v.iter().enumerate(){out[i]=f32_wire(v)?;}Ok(out)
}
#[derive(Clone,Copy)]struct Policy{limits:[f64;4],keys:usize}
impl Policy{
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!=POLICY||value.as_object().is_none_or(|v|v.len()!=6){
            return Err("E_SCOPE: explicit signed conventional rotor approximation required".into());
        }
        let limits=[positive(&value["maximumPositionErrorMetres"])?,positive(&value["maximumAngleErrorRadians"])?,
            positive(&value["maximumAngularSpeedErrorRadiansPerSecond"])?,positive(&value["maximumVertexSpeedErrorMetresPerSecond"])?];
        let keys=size(&value["maximumKeys"])?;
        if keys<2||limits[1]>=std::f64::consts::FRAC_PI_2{return Err("E_SCOPE: conventional rotor budget must distinguish the signed angular path".into());}
        Ok(Self{limits,keys})
    }
}
#[derive(Clone,Copy)]struct Hold<'a>{origin:f64,a:f64,z:f64,wire:&'a Value,piece:native::Piece}
struct Source<'a>{model:native::Model<'a>,holds:Vec<Hold<'a>>,points:Vec<[f64;3]>}
// Error-free two-sum: directed Range intentionally expands even exactly
// representable operations, so its width is not used as an exactness test.
pub(super) fn exact_add(a:f64,z:f64)->Option<f64>{
    let s=a+z;
    if !s.is_finite(){return None;}
    let v=s-a;
    let residual=(a-(s-v))+(z-v);
    (residual==0.).then_some(s)
}
pub(super) fn exact_display_key(v:&Value)->Result<f64>{
    let a=cycle::rational(v)?;
    let numerator=a.numerator as f64;
    let projected=numerator/a.denominator as f64;
    if !a.denominator.is_power_of_two()||numerator as i128!=i128::from(a.numerator)||projected<0.||
        f64::from(projected as f32)!=projected{
        return Err("E_UNIDENTIFIED: source rotor schedule is not exactly transportable on the conventional binary32 clock".into());
    }
    Ok(projected)
}
pub(super) fn exact_sum(start:f64,offset:f64)->Result<f64>{
    exact_add(start,offset).filter(|z|f64::from(*z as f32)==*z)
        .ok_or_else(||"E_UNIDENTIFIED: actual rotor split clock requires a separately bounded time-resampling law".into())
}
impl<'a> Source<'a>{
    fn read(t:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let track=&t["coordinatePath"];let segments=array(&track["segments"])?;let times=array(&t["times"])?;
        let witness=&t["coordinateProofBinding"];
        let conservation=&t["closure"]["conservation"];
        let retained=array(&conservation["frames"])?;
        if track["schema"]!="asterion.mechanical-coordinate-trajectory/1"||track["interpolation"]!="linear"||
            t["periodic"]!=false||times.len()<2||segments.len()+1!=times.len()||retained.len()!=segments.len()||
            witness["complete"]!=true||witness["coversWholeTrajectory"]!=true||
            size(&witness["exactNativeImmersedRotorWindows"])?!=segments.len()||times.last()!=Some(&t["duration"]){
            return Err("E_BINDING: only the complete independently verified original rotor trajectory is portable".into());
        }
        let states=array(&track["states"])?;
        if states.len()!=times.len()||exact_display_key(&times[0])?!=0.{return Err("E_CLOCK: actual mounted trajectory origin".into());}
        let model_wire=&segments[0]["immersedRotorWindow"]["model"];
        let model=native::Model::read(model_wire)?;
        let bindings=array(&track["bindings"])?;let coordinates=array(&states[0]["coordinates"])?;
        if bindings.len()!=coordinates.len(){return Err("E_BINDING: exact enrolled native rotor vertices".into());}
        let points=b.with_live_scope(|b|{
            let mut rows=BTreeMap::new();
            for(i,v)in bindings.iter().enumerate(){
                b.charge(32,c)?;
                if v["id"]!=model.name{continue;}
                let axis=size(&v["axis"])?;let vertex=size(&v["vertex"])?;
                if axis>=3||v["kind"]!="component"||v["unit"]!="m"||v["frame"]!="world"{
                    return Err("E_BINDING: actual native rotor world coordinate".into());
                }
                if !rows.contains_key(&vertex){b.reserve(128)?;}
                let row=rows.entry(vertex).or_insert([None;3]);
                if row[axis].replace(real(&coordinates[i])?).is_some(){return Err("E_BINDING: duplicate rotor coordinate".into());}
            }
            b.reserve(bytes(rows.len(),32)?)?;
            let mut out=Vec::new();out.try_reserve_exact(rows.len())?;
            for ((vertex,row),ordinal) in rows.into_iter().zip(0..){
                b.charge(24,c)?;
                let [Some(a),Some(y),Some(z)]=row else{return Err("E_BINDING: incomplete native rotor point".into());};
                if vertex!=ordinal{return Err("E_BINDING: actual rotor vertex ordinals must cover the conventional mesh".into());}
                out.push([a,y,z]);
            }
            if out.is_empty(){return Err("E_BINDING: actual native rotor point roster".into());}
            Ok::<_,Box<dyn std::error::Error>>(out)
        })?;
        b.reserve(bytes(points.capacity(),32)?)?;
        let mut holds=Vec::new();let mut phase=None;
        for (i,s) in segments.iter().enumerate(){
            let start=exact_display_key(&times[i])?;let end=exact_display_key(&times[i+1])?;
            let original=&s["sourceClock"];
            let rendered=&s["immersedRotorWindow"];
            let solved=&retained[i]["rotorWindow"];
            let (scope,rows)=native::original_rows(rendered,original)?;
            for name in ["schema","model","clock","holds"]{
                b.charge(bytes(rows.len(),128)?,c)?;
                if rendered[name]!=solved[name]{return Err("E_BINDING: conventional keys must derive from actual retained hydraulic phases, not a substituted display path".into());}
            }
            let dt=exact_add(end,-start).ok_or("E_CLOCK: exact conventional rotor source duration")?;
            if scope!=model_wire||original["units"]!="s"||original["start"]!=times[i]||original["end"]!=times[i+1]||
                dt<=0.||real(&s["dt"])?!=dt||real(&s["startTime"])?!=start{
                return Err("E_CLOCK: mounted transform keys must share the actual solved source clock and stationary pivot".into());
            }
            b.reserve(bytes(rows.len(),128)?)?;holds.try_reserve(rows.len())?;
            let mut at=start;
            for wire in rows{
                let p=native::read_row(wire,&model,b,c)?;
                let a=exact_sum(start,p.start)?;let z=exact_sum(start,p.end)?;
                let dt=exact_add(p.end,-p.start).ok_or("E_CLOCK: exact conventional rotor hold duration")?;
                if at!=a||dt!=real(&wire["hold"][6])?||
                    phase.is_some_and(|s|p.begin!=s)||(phase.is_none()&&p.begin[0]!=0.){
                    return Err("E_BINDING: finite-volume rotor phases and unretimed hold clocks must be contiguous".into());
                }
                holds.push(Hold{origin:start,a,z,wire,piece:p});phase=Some(p.finish);at=z;
            }
            if at!=end{return Err("E_CLOCK: missing original rotor hold at a conventional window boundary".into());}
            let [angle,speed]=phase.ok_or("E_BINDING: solved terminal phase for original rotor")?;
            let actual=&retained[i]["immersedParticle"];
            if retained[i]["time"]!=times[i+1]||real(&actual["angularPositionRadians"])?!=angle||
                real(&actual["angularSpeedRadiansPerSecond"])?!=speed{
                return Err("E_BINDING: original hydraulic terminal phase changed before conventional rotor construction".into());
            }
        }
        Ok(Self{model,holds,points})
    }
}

#[derive(Clone,Copy)]
struct Geometry{position_roundoff:f64,max_native_radius:f64,radius_roundoff:f64}
fn norm(v:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    interval::sqrt_range(v.into_iter().fold(e(0.),|sum,x|sum.add(x.square())),b,c)
}
fn geometry(s:&Source<'_>,pivot:[f64;3],local:&[[f64;3]],b:&mut Budget,c:&AtomicBool)->Result<Geometry>{
    if s.points.len()!=local.len(){return Err("E_BINDING: original rotor and conventional local positions must agree in incidence".into());}
    let centre=norm(std::array::from_fn(|k|e(pivot[k]).sub(e(s.model.pivot[k]))),b,c)?;
    let mut g=Geometry{position_roundoff:centre.high,max_native_radius:0.,radius_roundoff:0.};
    if !centre.defined{return Err("E_NUMERIC: finite conventional pivot error".into());}
    for (p,q) in s.points.iter().zip(local){
        b.charge(256,c)?;
        let rest:[Range;3]=std::array::from_fn(|k|e(p[k]).sub(e(s.model.pivot[k])));
        let difference:[Range;3]=std::array::from_fn(|k|e(q[k]).sub(rest[k]));
        let all=norm(difference,b,c)?;
        let radial=norm(std::array::from_fn(|k|if k==s.model.axis{e(0.)}else{difference[k]}),b,c)?;
        let radius=norm(std::array::from_fn(|k|if k==s.model.axis{e(0.)}else{rest[k]}),b,c)?;
        if [all,radial,radius].iter().any(|r|!r.defined){return Err("E_NUMERIC: complete conventional rotor point and radius error bounds".into());}
        g.position_roundoff=g.position_roundoff.max(centre.add(all).high);
        g.radius_roundoff=g.radius_roundoff.max(radial.high);
        g.max_native_radius=g.max_native_radius.max(radius.high);
    }
    Ok(g)
}
fn exact_local(hold:Hold<'_>,time:f64)->Result<f64>{
    let t=exact_add(time,-hold.origin).ok_or("E_CLOCK: exact conventional rotor local time")?;
    if t<hold.piece.start||t>hold.piece.end{
        return Err("E_CLOCK: candidate key must bind the actual unretimed wet hold".into());
    }
    Ok(t)
}

fn angular_error(actual:Range,q:[f64;4],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if q[..3].iter().enumerate().any(|(i,v)|i!=axis&&*v!=0.){
        return Err("E_BINDING: conventional rotor quaternion has an unauthorized out-of-plane axis".into());
    }
    let half=actual.mul(e(0.5));
    let sin=interval::sine_cosine(half,false,b,c)?;
    let cos=interval::sine_cosine(half,true,b,c)?;
    let raw_angle=e(q[axis]);let raw_scalar=e(q[3]);
    // Standard rotation payloads are normalized, modulo rounding from one
    // conversion into binary32. Never admit a projective surrogate.
    if abs(raw_angle.square().add(raw_scalar.square()).sub(e(1.)))>2.0e-7{
        return Err("E_BINDING: conventional rotor quaternion is not a binary32-rounded unit rotation".into());
    }
    // atan2 of the relative unoriented pair is unaffected by exact
    // normalization. A positive dot pins the retained quaternion sign.
    let cross=raw_angle.mul(cos).sub(raw_scalar.mul(sin));
    let dot=raw_scalar.mul(cos).add(raw_angle.mul(sin));
    if !dot.defined||dot.low<=0.{return Err("E_BINDING: conventional rotor quaternion sign or norm differs from original retained turn".into());}
    interval::atan2_range(cross,dot,b,c).map(|a|a.mul(e(2.)))
}
fn error(source:&Source<'_>,hold:Hold<'_>,start:f64,end:f64,q0:[f64;4],q1:[f64;4],g:Geometry,
    b:&mut Budget,c:&AtomicBool)->Result<[f64;4]>{
    b.charge(512,c)?;
    let width=e(end).sub(e(start));
    if !width.defined||width.low<=0.{return Err("E_CLOCK: actual conventional rotor key interval".into());}
    let [a,w0]=native::hold_bound(hold.wire,&source.model,exact_local(hold,start)?,b,c)?;
    let [z,w1]=native::hold_bound(hold.wire,&source.model,exact_local(hold,end)?,b,c)?;
    let d0=angular_error(a,q0,source.model.axis,b,c)?;let d1=angular_error(z,q1,source.model.axis,b,c)?;
    let represented0=a.add(d0);let represented1=z.add(d1);
    let angle_delta=represented1.sub(represented0);
    // No ambiguous shortest-path sign and no extrapolation across rotations
    // larger than the mathematical half-turn branch.
    if !angle_delta.defined||abs(angle_delta)>=3.1415926535897927{return Ok([f64::INFINITY;4]);}
    let half=angle_delta.mul(e(0.5));
    let cosine=interval::sine_cosine(half,true,b,c)?;
    let sine=interval::sine_cosine(half,false,b,c)?;
    let minimum=e(0.5).mul(e(1.).add(cosine));
    if !minimum.defined||minimum.low<=0.{return Ok([f64::INFINITY;4]);}
    // For normalized-linear [unit q0, unit q1]: 2*sin(halfDelta) /
    // (h*|(1-u)q0+u q1|²), with norm² in [(1+cos δ)/2,1].
    // Spherical uses the constant exact angle difference per second.
    let nlerp=e(2.).mul(sine).div(width.mul(Range::interval(minimum.low,1.)));
    let squared=|q:[f64;4]|e(q[source.model.axis]).square().add(e(q[3]).square());
    let [n0,n1]=[squared(q0),squared(q1)];
    let product=interval::sqrt_range(n0.mul(n1),b,c)?;
    let min=minimum.mul(e(n0.low.min(n1.low)));let max=n0.high.max(n1.high);
    let unnormalized_inputs=e(2.).mul(product).mul(sine).div(width.mul(Range::interval(min.low,max)));

    let spherical=angle_delta.div(width);
    let omega=hull(w0,w1);
    let portable=hull(hull(nlerp,unnormalized_inputs),spherical);
    let speed=abs(portable.sub(omega));
    let angle=e(abs(d0).max(abs(d1))).add(e(speed).mul(width).mul(e(0.5))).high;
    let position=e(g.position_roundoff).add(e(g.max_native_radius).mul(e(angle))).high;
    let vertex_speed=e(g.max_native_radius).mul(e(speed))
        .add(e(abs(portable)).mul(e(g.radius_roundoff).add(e(g.max_native_radius).mul(e(angle))))).high;
    let maxima=[position,angle,speed,vertex_speed];
    if [d0,d1,omega,portable].iter().any(|r|!r.defined)||maxima.iter().any(|v|!v.is_finite()||*v<0.){
        return Ok([f64::INFINITY;4]);
    }
    Ok(maxima)
}
fn within(error:[f64;4],limits:[f64;4])->bool{(0..4).all(|i|error[i]<=limits[i])}
fn quat(s:&Source<'_>,hold:Hold<'_>,time:f64)->Result<[f64;4]>{
    let angle=hold.piece.angle(exact_local(hold,time)?)?;
    let mut q=[0.;4];q[s.model.axis]=f64::from(libm::sin(angle*0.5)as f32);
    q[3]=f64::from(libm::cos(angle*0.5)as f32);
    Ok(q)
}

fn verify(s:&Source<'_>,candidate:&Value,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["schema"]!=CANDIDATE||candidate["component"]!=s.model.name||candidate["property"]!="rotation"||
        candidate["interpolation"]!="LINEAR"||candidate.as_object().is_none_or(|v|v.len()!=7){
        return Err("E_BINDING: exact conventional mounted transform payload".into());
    }
    let pivot=f32_row::<3>(&candidate["translation"])?;
    let local=array(&candidate["localPositions"])?;
    if local.len()!=s.points.len(){return Err("E_BINDING: actual portable local vertex incidence".into());}
    b.reserve(bytes(local.len(),32)?)?;
    let mut portable=Vec::new();portable.try_reserve_exact(local.len())?;
    for value in local{b.charge(32,c)?;portable.push(f32_row::<3>(value)?);}
    let g=geometry(s,pivot,&portable,b,c)?;
    let keys=array(&candidate["keys"])?;
    if keys.len()<2||keys.len()>policy.keys{return Err("E_LIMIT: actual conventional rotor key population".into());}
    let unpack=|v:&Value|->Result<(f64,[f64;4])>{Ok((f32_wire(&v["time"])?,f32_row::<4>(&v["rotationXyzw"])?))};
    let (mut t,mut q)=unpack(&keys[0])?;
    if t!=s.holds[0].a{return Err("E_CLOCK: actual conventional rotor clip origin".into());}
    let mut i=0usize;let mut maxima=[0f64;4];
    for key in &keys[1..]{
        b.charge(96,c)?;
        let (z,qz)=unpack(key)?;
        let h=*s.holds.get(i).ok_or("E_CLOCK: conventional keys extend beyond actual rotor clip")?;
        if t>=z||t<h.a||z>h.z{return Err("E_CLOCK: conventional key crosses or omits actual original rotor hold".into());}
        let err=error(s,h,t,z,q,qz,g,b,c)?;
        if !within(err,policy.limits){return Err("E_EVIDENCE: conventional quaternion candidate exceeds independently bounded rotor position, angle or speed".into());}
        for (maximum,error) in maxima.iter_mut().zip(err){*maximum=(*maximum).max(error);}
        if z==h.z{i+=1;}
        t=z;q=qz;
    }
    if i!=s.holds.len(){return Err("E_CLOCK: conventional rotor keys did not cover all authentic holds".into());}
    b.reserve(6144)?;
    Ok(json!({"schema":"asterion.independent-conventional-rotor-key-bounds/1","accepted":true,
        "glbBytesVerified":false,"exactAnalyticEquivalence":false,"component":s.model.name,
        "qualifiedCurves":["shortest-arc-spherical-of-unit-endpoints","normalized-linear-with-or-without-endpoint-normalization"],
        "clockPolicy":"exact binary32 source and numerical-hold clocks; no retiming",
        "units":["m","rad","rad/s","m/s"],"maximumErrors":maxima,"signedThresholds":policy.limits,
        "verifiedOriginalHolds":s.holds.len(),"verifiedKeyIntervals":keys.len()-1}))
}

fn candidate(s:&Source<'_>,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let pivot=s.model.pivot.map(|p|f64::from(p as f32));
    b.reserve(bytes(s.points.len(),128)?)?;
    let local=s.points.iter().map(|p|std::array::from_fn(|k|f64::from((p[k]-s.model.pivot[k])as f32))).collect::<Vec<[f64;3]>>();
    let g=geometry(s,pivot,&local,b,c)?;
    let mut keys=Vec::new();
    let first=s.holds[0];b.reserve(2304)?;
    keys.push(json!({"time":first.a,"rotationXyzw":quat(s,first,first.a)?}));
    let mut left_q=quat(s,first,first.a)?;
    let mut work=Vec::new();
    b.reserve(64)?;
    for &hold in &s.holds{
        b.reserve(64)?;work.try_reserve(1)?;work.push((hold.a,hold.z));
        while let Some((a,z))=work.pop(){
            b.charge(128,c)?;
            let right_q=quat(s,hold,z)?;
            if within(error(s,hold,a,z,left_q,right_q,g,b,c)?,policy.limits){
                if keys.len()==policy.keys{return Err("E_LIMIT: signed conventional rotor key budget exhausted".into());}
                b.reserve(2304)?;
                keys.try_reserve(1)?;keys.push(json!({"time":z,"rotationXyzw":right_q}));
                left_q=right_q;
            }else{
                let mid=f64::from((a+(z-a)*0.5)as f32);
                let projected=keys.len().checked_add(work.len()).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: rotor key count overflow")?;
                if !(a<mid&&mid<z)||projected>policy.keys{
                    return Err("E_UNIDENTIFIED: no distinct conventional key subdivision meets the signed rotor bounds".into());
                }
                b.reserve(128)?;work.try_reserve(2)?;work.push((mid,z));work.push((a,mid));
            }
        }
    }
    // Both the construction arrays and the serialized value coexist
    // during projection. Use the complete bound, not only raw float bytes.
    b.reserve(bytes(keys.len(),2304)?.checked_add(bytes(local.len(),128)?)
        .and_then(|v|v.checked_add(6144)).ok_or("E_LIMIT: actual conventional candidate retention")?)?;
    Ok(json!({"schema":CANDIDATE,"component":s.model.name,"property":"rotation","interpolation":"LINEAR",
        "translation":pivot,"localPositions":local,"keys":keys}))
}

pub(crate) fn build_export(timeline:&Value,signed:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::read(signed)?;
    let source=Source::read(timeline,b,c)?;
    candidate(&source,policy,b,c)
}
pub(crate) fn observe_export(timeline:&Value,signed:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::read(signed)?;
    let source=Source::read(timeline,b,c)?;
    verify(&source,decoded,policy,b,c)
}

pub(super) fn run(program:&Value,input:&Value,build:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::read(&program["fluid"]["conventionalRotorApproximation"])?;
    let source=Source::read(&input["timeline"],b,c)?;
    if !build{return verify(&source,&input["candidate"],policy,b,c);}
    let actual=candidate(&source,policy,b,c)?;
    // Read back the candidate's actual float fields; never accept on the
    // producer path's subdivision decisions or nominal quaternion alone.
    let proof=verify(&source,&actual,policy,b,c)?;
    b.reserve(1024)?;
    Ok(json!({"candidate":actual,"continuousObservation":proof}))
}

#[cfg(test)]
pub(crate) mod fixtures{
    use super::*;
    pub(crate) fn original()->Value{
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let clock=json!({"start":a,"end":z,"units":"s"});
        let end_angle=2./3.*(1.-(1.-(-1.5_f64).exp())/1.5);
        let end_speed=2./3.*(1.-(-1.5_f64).exp());
        let model=json!({"schema":"asterion.native-immersed-rotor-replay-model/1","component":"rotor",
            "pivotMetres":[0.,0.25,0.],"verticalAxis":1,"armMetres":0.5,"inertiaKgMetresSquared":0.5,
            "densityKgPerCubicMetre":1.,"areaSquareMetres":1.,"dragKgPerSecond":1.,"maximumAbsoluteAngleRadians":2.,
            "maximumAngleErrorRadians":1e-10,"maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumProjectionErrorMetres":1e-10});
        let native_window=json!({"schema":"asterion.native-immersed-rotor-replay-window/1","model":model,"clock":clock,
            "holds":[{"rangeSeconds":[0.,1.],"hold":[0.,0.,end_angle,end_speed,1.,1.,1.]}]});
        let mut visual=native_window.clone();
        visual["separation"]=json!("direct-original-surfaces; fixed-height rigid rotor beneath every original linear water face");
        json!({"times":[a,z],"duration":z,"periodic":false,
            "coordinateProofBinding":{"complete":true,"coversWholeTrajectory":true,"exactNativeImmersedRotorWindows":1},
            "closure":{"conservation":{"frames":[{"time":z,"rotorWindow":native_window,
                "immersedParticle":{"angularPositionRadians":end_angle,"angularSpeedRadiansPerSecond":end_speed}}]}},
            "coordinatePath":{"schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear",
                "states":[{"coordinates":[1.,0.25,0.]},{"coordinates":[end_angle.cos(),0.25,-end_angle.sin()]}],
                "bindings":[{"kind":"component","id":"rotor","vertex":0,"axis":0,"unit":"m","frame":"world"},
                    {"kind":"component","id":"rotor","vertex":0,"axis":1,"unit":"m","frame":"world"},
                    {"kind":"component","id":"rotor","vertex":0,"axis":2,"unit":"m","frame":"world"}],
                "segments":[{"sourceClock":clock,"startTime":0.,"dt":1.,"immersedRotorWindow":visual}]}})
    }
    #[test]
    fn actual_bounded_conventional_key_construction_reopens_but_rejects_bad_quaternion_and_timing(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let tree=original();
        let source=Source::read(&tree,&mut b,&c).unwrap();
        let policy=Policy{limits:[0.02,0.02,0.08,0.09],keys:128};
        let portable=candidate(&source,policy,&mut b,&c).unwrap();
        assert!(array(&portable["keys"]).unwrap().len()>2);
        let proof=verify(&source,&portable,policy,&mut b,&c).unwrap();
        assert_eq!(proof["accepted"],true);assert_eq!(proof["glbBytesVerified"],false);
        let mut wrong_axis=portable.clone();
        wrong_axis["keys"][1]["rotationXyzw"][2]=json!(0.125);
        assert!(verify(&source,&wrong_axis,policy,&mut b,&c).is_err());
        let mut wrong_clock=portable;
        wrong_clock["keys"][1]["time"]=json!(0.1);
        assert!(verify(&source,&wrong_clock,policy,&mut b,&c).is_err());
        let mut diverged=tree;
        diverged["coordinatePath"]["segments"][0]["immersedRotorWindow"]["holds"][0]["hold"][5]=json!(0.875);
        assert!(Source::read(&diverged,&mut b,&c).is_err());
    }
    #[test]
    fn exact_float_clock_admission_distinguishes_dyadic_keys_from_decimal_guesses(){
        assert_eq!(exact_display_key(&json!({"numerator":3,"denominator":8})).unwrap(),0.375);
        assert!(exact_display_key(&json!({"numerator":1,"denominator":10})).is_err());
        assert_eq!(exact_sum(0.125,0.0625).unwrap(),0.1875);
        assert!(exact_sum(0.125,2.0_f64.powi(-50)).is_err());
    }
}
