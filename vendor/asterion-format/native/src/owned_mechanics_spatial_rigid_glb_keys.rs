//! Author and independently admit conventional binary32 rigid transform
//! keys against the retained six-axis hydraulic half-holds. The error
//! bound is continuous, not a sample score, and covers both SLERP and
//! normalized-linear LINEAR quaternion consumers.
use super::{array,bytes,interval::{self,Range},real,rotor_glb_keys::{exact_add,exact_display_key,exact_sum},
    size,spatial_rigid_replay as replay,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

pub(crate) const CANDIDATE:&str="asterion.binary32-conventional-spatial-rigid-transform-keys/1";
const POLICY:&str="asterion.authorized-conventional-spatial-rigid-approximation/1";
type V=[Range;3];type Q=[Range;4];
fn e(v:f64)->Range{Range::exact(v)}
fn abs(r:Range)->f64{if r.defined{r.low.abs().max(r.high.abs())}else{f64::INFINITY}}
fn norm<const N:usize>(v:[Range;N],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    interval::sqrt_range(v.into_iter().fold(e(0.),|r,z|r.add(z.square())),b,c)
}
fn dot<const N:usize>(a:[Range;N],z:[Range;N])->Range{(0..N).fold(e(0.),|r,k|r.add(a[k].mul(z[k])))}
fn read32<const N:usize>(value:&Value)->Result<[f64;N]>{
    let a=array(value)?;
    if a.len()!=N{return Err("E_BINDING: decoded conventional spatial rigid array extent".into());}
    let mut x=[0.;N];for (i,v) in a.iter().enumerate(){
        x[i]=real(v)?;
        if f64::from(x[i]as f32)!=x[i]{return Err("E_BINDING: conventional spatial rigid values must be finite binary32".into());}
    }
    Ok(x)
}
#[derive(Clone,Copy)]
struct Policy{position:f64,angular:f64,keys:usize}
impl Policy{
    fn read(v:&Value)->Result<Self>{
        if v["schema"]!=POLICY||v.as_object().is_none_or(|v|v.len()!=4){
            return Err("E_SCOPE: explicit signed conventional spatial rigid approximation required".into());
        }
        let p=Self{position:real(&v["maximumPositionErrorMetres"])?,angular:real(&v["maximumAngleErrorRadians"])?,keys:size(&v["maximumKeys"])?};
        if p.position<=0.||p.angular<=0.||p.angular>=std::f64::consts::FRAC_PI_2||p.keys<2{
            return Err("E_SCOPE: signed conventional spatial rigid deviation and minimum complete key population".into());
        }
        Ok(p)
    }
}
#[derive(Clone,Copy)]
struct Hold{origin:f64,a:f64,z:f64,piece:replay::Piece}
struct Source<'a>{model:replay::Model<'a>,holds:Vec<Hold>,points:Vec<[f64;3]>}
impl<'a> Source<'a>{
    fn read(t:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let track=&t["coordinatePath"];let segments=array(&track["segments"])?;let times=array(&t["times"])?;
        let states=array(&track["states"])?;let witness=&t["coordinateProofBinding"];
        let retained=array(&t["closure"]["conservation"]["frames"])?;
        if track["schema"]!="asterion.mechanical-coordinate-trajectory/1"||track["interpolation"]!="linear"||
            t["periodic"]!=false||times.len()<2||segments.len()+1!=times.len()||states.len()!=times.len()||retained.len()!=segments.len()||
            witness["complete"]!=true||witness["coversWholeTrajectory"]!=true||
            size(&witness["nativeSpatialRigidReplayWindows"])?!=segments.len()||times.last()!=Some(&t["duration"])||
            exact_display_key(&times[0])?!=0.{
            return Err("E_BINDING: only complete independent original unretimed spatial pressure replay is portable".into());
        }
        let model_wire=&segments[0]["spatialRigidWindow"]["model"];
        let model=replay::Model::read(model_wire)?;
        let coordinates=array(&states[0]["coordinates"])?;let bindings=array(&track["bindings"])?;
        if bindings.len()!=coordinates.len(){return Err("E_BINDING: complete original spatial rigid position parameter scope".into());}
        let (points,index)=b.with_live_scope(|b|->Result<_>{
            let mut map=BTreeMap::<usize,[Option<usize>;3]>::new();
            for (i,s) in bindings.iter().enumerate(){
                b.charge(42,c)?;
                if s["id"]!=model.name{continue;}
                let axis=size(&s["axis"])?;let vertex=size(&s["vertex"])?;
                if axis>=3||s["kind"]!="component"||s["frame"]!="world"||s["unit"]!="m"{
                    return Err("E_BINDING: exact original spatial rigid vertex world axes".into());
                }
                b.reserve(112)?;
                if map.entry(vertex).or_default()[axis].replace(i).is_some(){
                    return Err("E_BINDING: duplicate original spatial rigid vertex coordinate".into());
                }
            }
            if map.is_empty(){return Err("E_BINDING: original spatial rigid body absent from solver geometry".into());}
            b.reserve(bytes(map.len(),48)?)?;
            let mut points=Vec::new();let mut indices=Vec::new();
            points.try_reserve_exact(map.len())?;indices.try_reserve_exact(map.len())?;
            for (i,(ordinal,slots)) in map.into_iter().enumerate(){
                let [Some(x),Some(y),Some(z)]=slots else{return Err("E_BINDING: complete actual spatial rigid vertex XYZ".into());};
                if ordinal!=i{return Err("E_BINDING: exact original spatial rigid ordinal coverage".into());}
                let point=[real(&coordinates[x])?,real(&coordinates[y])?,real(&coordinates[z])?];
                model.original_point(point)?;
                points.push(point);indices.push([x,y,z]);
            }
            Ok((points,indices))
        })?;
        b.reserve(bytes(points.len(),48)?)?;
        let mut holds=Vec::new();let mut phase=None;
        for (i,segment) in segments.iter().enumerate(){
            let start=exact_display_key(&times[i])?;let end=exact_display_key(&times[i+1])?;
            let clock=&segment["sourceClock"];let window=&segment["spatialRigidWindow"];
            let (scope,rows)=replay::rows(window,clock)?;
            b.charge(bytes(rows.len(),480)?,c)?;
            let dt=exact_add(end,-start).ok_or("E_CLOCK: original complete spatial pressure source duration")?;
            if window!=&retained[i]["spatialRigidWindow"]||times[i+1]!=retained[i]["time"]||scope!=model_wire||
                clock["start"]!=times[i]||clock["end"]!=times[i+1]||clock["units"]!="s"||
                real(&segment["startTime"])?!=start||real(&segment["dt"])?!=dt||dt<=0.{
                return Err("E_BINDING: portable spatial key input differs from retained actual source clock or hydraulic solver phases".into());
            }
            let mut at=start;
            b.reserve(bytes(rows.len(),std::mem::size_of::<Hold>())?)?;holds.try_reserve(rows.len())?;
            for row in rows{
                let piece=replay::Piece::read(row,model,b,c)?;
                let a=exact_sum(start,piece.start).map_err(|_|"E_UNIDENTIFIED: spatial pressure half-hold boundary cannot be exactly represented in standard binary32 clock")?;
                let z=exact_sum(start,piece.end).map_err(|_|"E_UNIDENTIFIED: spatial pressure half-hold boundary cannot be exactly represented in standard binary32 clock")?;
                if a!=at||z<=a||phase.is_some_and(|p|p!=piece.initial)||phase.is_none()&&!piece.initial.initial(){
                    return Err("E_BINDING: exact spatial pressure hold timing and phases are not contiguous".into());
                }
                holds.push(Hold{origin:start,a,z,piece});phase=Some(piece.terminal);at=z;
            }
            if at!=end{return Err("E_CLOCK: original spatial pressure holds do not cover complete source positions".into());}
            let q=phase.ok_or("E_BINDING: independently verified terminal spatial pressure phase")?;
            let keys=array(&states[i+1]["coordinates"])?;
            if keys.len()!=bindings.len(){return Err("E_BINDING: original native end-key position scope changed".into());}
            for (p,ids) in points.iter().zip(&index){
                b.charge(240,c)?;
                let z=q.project(*p,model.centre)?;
                for k in 0..3{
                    if abs(e(z[k]).sub(e(real(&keys[ids[k]])?)))>model.projection{
                        return Err("E_BINDING: retained hardware pose key cannot be reconstructed from actual spatial pressure phases".into());
                    }
                }
            }
        }
        b.release(bytes(points.len(),24)?);
        Ok(Self{model,holds,points})
    }
}
#[derive(Clone,Copy,Debug)]
struct Key{t:f64,translation:[f64;3],rotation:[f64;4]}
impl Key{
    fn wire(self)->Value{json!({"time":self.t,"translation":self.translation,"rotationXyzw":self.rotation})}
    fn read(value:&Value)->Result<Self>{
        let t=real(&value["time"])?;
        if f64::from(t as f32)!=t{return Err("E_BINDING: actual conventional spatial clock is not binary32".into());}
        Ok(Self{t,translation:read32(&value["translation"])?,rotation:read32(&value["rotationXyzw"])?})
    }
}
fn relative(a:Q,z:Q)->(V,Range){
    let vector=std::array::from_fn(|k|{let(i,j)=((k+1)%3,(k+2)%3);
        a[3].mul(z[k]).sub(z[3].mul(a[k])).sub(a[i].mul(z[j]).sub(a[j].mul(z[i])))});
    (vector,dot(a,z))
}
fn rotation_error(a:Q,z:Q,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let (v,w)=relative(a,z);
    let inner=if w.low>=0.{w}else if w.high<=0.{w.neg()}else{Range::interval(0.,abs(w))};
    if !w.defined||!inner.defined||inner.low<=0.{return Ok(Range::interval(0.,std::f64::consts::PI));}
    interval::atan2_range(norm(v,b,c)?,inner,b,c).map(|x|x.mul(e(2.)))
}
fn native(source:&Source<'_>,hold:Hold,time:f64)->Result<(V,Q)>{
    let t=exact_add(time,-hold.origin).ok_or("E_CLOCK: independent conventional spatial local clock")?;
    let (v,q)=hold.piece.directed_transform(t)?;
    Ok((std::array::from_fn(|k|v[k].add(e(source.model.centre[k]))),q))
}
fn native_limit(source:&Source<'_>,hold:Hold,time:f64)->Result<(V,Q)>{
    let t=exact_add(time,-hold.origin).ok_or("E_CLOCK: independent conventional rigid pressure arc limit clock")?;
    let (v,q)=hold.piece.directed_limit(t)?;
    Ok((std::array::from_fn(|k|v[k].add(e(source.model.centre[k]))),q))
}
fn from_native(s:&Source<'_>,hold:Hold,t:f64,b:&mut Budget,c:&AtomicBool)->Result<Key>{
    let (v,q)=native(s,hold,t)?;
    let norm=norm(q,b,c)?;
    if !norm.defined||norm.low<=0.{return Err("E_EVIDENCE: usable original projected rigid rotation key".into());}
    let rounded=|r:Range|f64::from((r.low*0.5+r.high*0.5)as f32);
    let translation=v.map(rounded);let rotation=q.map(|z|rounded(z.div(norm)));
    if translation.iter().chain(&rotation).any(|z|!z.is_finite()){
        return Err("E_UNIDENTIFIED: exact native spatial pose exceeds conventional binary32 transform coordinates".into());
    }
    Ok(Key{t,translation,rotation})
}
fn align(a:Key,mut z:Key)->Key{
    if (0..4).map(|k|a.rotation[k]*z.rotation[k]).sum::<f64>()<0.{z.rotation=z.rotation.map(|r|-r);}
    z
}
fn deviation(s:&Source<'_>,h:Hold,a:Key,z:Key,local:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    b.charge(920,c)?;
    let width=e(z.t).sub(e(a.t));
    if !width.defined||width.low<=0.||a.t<h.a||z.t>h.z{return Err("E_CLOCK: actual conventional key interval crosses or omits a native pressure hold".into());}
    let (ta,qa)=native(s,h,a.t)?;let (tz,qz)=native(s,h,z.t)?;
    let (la,ra)=native_limit(s,h,a.t)?;let (lz,rz)=native_limit(s,h,z.t)?;
    let q0=a.rotation.map(e);let q1=z.rotation.map(e);
    let (n0,n1)=(norm(q0,b,c)?,norm(q1,b,c)?);
    if abs(dot(q0,q0).sub(e(1.)))>2e-7||abs(dot(q1,q1).sub(e(1.)))>2e-7{
        return Err("E_BINDING: standard decoded spatial quaternion is not a binary32 rounded unit rotation".into());
    }
    let edge=abs(rotation_error(qa,q0,b,c)?).max(abs(rotation_error(qz,q1,b,c)?))
        .max(abs(rotation_error(ra,q0,b,c)?)).max(abs(rotation_error(rz,q1,b,c)?));
    let (cross,cos)=relative(q0,q1);
    if !cos.defined||cos.low<=0.{return Ok([f64::INFINITY;2]);}
    let theta=interval::atan2_range(norm(cross,b,c)?,cos,b,c)?.mul(e(2.));
    let slerp=theta.div(width);
    let unit0=q0.map(|q|q.div(n0));let unit1=q1.map(|q|q.div(n1));
    let unit_cos=dot(unit0,unit1);
    let raw_min=e(n0.square().low.min(n1.square().low).min(cos.low));
    let unit_min=e(unit_cos.low.min(1.));
    if !unit_cos.defined||raw_min.low<=0.||unit_min.low<=0.{return Ok([f64::INFINITY;2]);}
    let nlerp=|a:Q,z:Q,min:Range,b:&mut Budget|->Result<Range>{
        let chord=norm(std::array::from_fn::<_,4,_>(|k|z[k].sub(a[k])),b,c)?;
        Ok(e(2.).mul(chord).div(width.mul(interval::sqrt_range(min,b,c)?)))
    };
    let conventional=abs(slerp).max(abs(nlerp(q0,q1,raw_min,b)?)).max(abs(nlerp(unit0,unit1,unit_min,b)?));
    let (accel,omega)=h.piece.motion_enclosures(b,c)?;
    if !accel.defined||!omega.defined{return Ok([f64::INFINITY;2]);}
    let angular=e(edge).add(width.mul(e(0.5)).mul(e(conventional).add(e(omega.high))));
    let mut base=0f64;
    for (actual,wanted) in [(a.translation,ta),(z.translation,tz),(a.translation,la),(z.translation,lz)]{
        base=base.max(abs(norm(std::array::from_fn::<_,3,_>(|k|e(actual[k]).sub(wanted[k])),b,c)?));
    }
    // Linear interpolation of a quadratic centre: deviation is bounded by
    // f''*h²/8, with actual binary32 endpoint translation errors added.
    let position=e(base).add(e(accel.high).mul(width.square()).mul(e(0.125))).add(e(local))
        .add(e(s.model.radius).mul(angular));
    Ok([abs(position),abs(angular)])
}
fn local_error(s:&Source<'_>,positions:&[[f64;3]],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if positions.len()!=s.points.len(){return Err("E_BINDING: actual reopened local spatial rigid vertex population differs".into());}
    let mut maximum=0f64;
    for (a,z) in s.points.iter().zip(positions){
        b.charge(162,c)?;
        let difference=std::array::from_fn::<_,3,_>(|k|e(z[k]).sub(e(a[k]).sub(e(s.model.centre[k]))));
        maximum=maximum.max(abs(norm(difference,b,c)?));
    }
    Ok(maximum)
}
pub(crate) fn build(t:&Value,authorization:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::read(authorization)?;let source=Source::read(t,b,c)?;
    b.reserve(bytes(source.points.len(),352)?)?;
    let positions=source.points.iter().map(|p|std::array::from_fn(|k|f64::from((p[k]-source.model.centre[k])as f32))).collect::<Vec<_>>();
    let local=local_error(&source,&positions,b,c)?;
    let mut keys=Vec::new();
    let mut stack=Vec::new();b.reserve(bytes(256,160)?)?;stack.try_reserve_exact(256)?;
    for h in &source.holds{
        let first=from_native(&source,*h,h.a,b,c)?;
        if keys.is_empty(){b.reserve(2048)?;keys.push(first);}
        let last=from_native(&source,*h,h.z,b,c)?;
        stack.push(last);
        while let Some(z)=stack.pop(){
            let a=*keys.last().ok_or("E_INVARIANT: actual first conventional spatial key")?;
            let z=align(a,z);
            let [p,r]=deviation(&source,*h,a,z,local,b,c)?;
            if p<=policy.position&&r<=policy.angular{
                if keys.len()==policy.keys{return Err("E_UNIDENTIFIED: signed conventional spatial trajectory key grant exhausted".into());}
                b.reserve(2048)?;keys.push(z);
            }else{
                let mid=f64::from((a.t+0.5*(z.t-a.t))as f32);
                if !(a.t<mid&&mid<z.t)||stack.len()>=254||keys.len()+stack.len()+2>policy.keys{
                    return Err("E_UNIDENTIFIED: actual binary32 subkey sequence cannot satisfy signed spatial interpolation deviation".into());
                }
                stack.push(z);stack.push(from_native(&source,*h,mid,b,c)?);
            }
        }
    }
    drop(stack);b.release(bytes(256,160)?);
    Ok(json!({"schema":CANDIDATE,"component":source.model.name,"translation":keys[0].translation,
        "localPositions":positions,"keys":keys.into_iter().map(Key::wire).collect::<Vec<_>>() }))
}
pub(crate) fn witness(t:&Value,signed:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::read(signed)?;let source=Source::read(t,b,c)?;
    if decoded["schema"]!=CANDIDATE||decoded["component"]!=source.model.name{
        return Err("E_BINDING: reopened conventional spatial rigid transform targets the wrong source".into());
    }
    let local=array(&decoded["localPositions"])?;
    b.reserve(bytes(local.len(),32)?)?;
    let positions=local.iter().map(read32::<3>).collect::<Result<Vec<_>>>()?;
    let edge=local_error(&source,&positions,b,c)?;
    let keys=array(&decoded["keys"])?;
    if keys.len()<2||keys.len()>policy.keys{return Err("E_LIMIT: actual reopened spatial rigid key count exceeds signed policy".into());}
    let mut a=Key::read(&keys[0])?;
    if a.t!=source.holds[0].a||read32::<3>(&decoded["translation"])?!=a.translation{
        return Err("E_BINDING: decoded spatial body initial position or clock differs from exported native origin".into());
    }
    let mut worst=[0f64;2];let mut h=0;
    for raw in &keys[1..]{
        let z=Key::read(raw)?;
        let wet=*source.holds.get(h).ok_or("E_CLOCK: extra decoded spatial rigid key after exact source duration")?;
        let actual=deviation(&source,wet,a,z,edge,b,c)?;
        if actual[0]>policy.position||actual[1]>policy.angular{
            return Err("E_EVIDENCE: actual decoded quaternion/translation exceeds independent continuous spatial pose bounds".into());
        }
        worst=std::array::from_fn(|k|worst[k].max(actual[k]));
        if z.t==wet.z{h+=1;}a=z;
    }
    if h!=source.holds.len(){return Err("E_CLOCK: decoded spatial rigid keys did not cover every original native pressure hold".into());}
    b.reserve(4096)?;
    Ok(json!({"schema":"asterion.independent-conventional-spatial-rigid-glb/1","accepted":true,
        "actualDecodedKeys":keys.len(),"completeOriginalPressureHolds":h,"unretimedSourceBoundaries":true,
        "maximumObservedPositionErrorMetres":worst[0],"maximumObservedAngleErrorRadians":worst[1],
        "signedPositionErrorMetres":policy.position,"signedAngleErrorRadians":policy.angular,
        "bothStandardSphericalAndNormalizedLinearRotationBounded":true,"exactNativeEquivalenceClaimed":false,
        "curvedCollisionEquivalenceClaimed":false,"velocityEquivalenceClaimed":false}))
}
