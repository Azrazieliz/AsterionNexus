//! Lower representable local mechanical trajectories to ordinary glTF TRS
//! channels. Retained generalized coordinates remain the source of truth.
//! Unsupported surface paths and ill-conditioned rotations fail closed.
use super::{byte_extent,number,Budget,Result,Value};
use serde_json::json;
use crate::owned_mechanics::interval::{Range,sqrt_range};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

#[derive(Debug)]
pub(super) struct Unavailable(pub(super) &'static str);
impl std::fmt::Display for Unavailable{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{
        write!(f,"E_CAPABILITY: equivalent GLB encoding of the retained mechanical coordinate path: {}",self.0)
    }
}
impl std::error::Error for Unavailable{}
fn unsupported(why:&'static str)->Box<dyn std::error::Error>{Box::new(Unavailable(why))}

fn index(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: mechanical GLB index")?)?)}
#[path="owned_codec_mechanical_normals.rs"]mod normals;
#[path="owned_codec_mechanical_axis_glb.rs"]mod axis_glb;
#[path="owned_codec_mechanical_log_glb.rs"]mod log_glb;
pub(super) fn exact_clock_key(key:&Value,time:f32,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    axis_glb::clock_is_exact(key,time,b,c)
}
fn row(value:&Value)->Result<&[Value]>{value.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: mechanical GLB array".into())}

fn bounded_quaternion_controls(a:[f64;4],z:[f64;4],outgoing:[f64;4],incoming:[f64;4],width:Range)->[[Range;4];4]{
    let exact=Range::exact;
    let scale=width.div(exact(3.));
    [a.map(exact),std::array::from_fn(|i|exact(a[i]).add(scale.mul(exact(outgoing[i])))),
        std::array::from_fn(|i|exact(z[i]).sub(scale.mul(exact(incoming[i])))),z.map(exact)]
}

fn bounded_linear_quaternion_controls(a:[f64;4],z:[f64;4])->[[Range;4];4]{
    let a=a.map(Range::exact);let z=z.map(Range::exact);
    let third:[Range;4]=std::array::from_fn(|i|z[i].sub(a[i]).div(Range::exact(3.)));
    [a,std::array::from_fn(|i|a[i].add(third[i])),std::array::from_fn(|i|z[i].sub(third[i])),z]
}

fn normalization_floor(controls:&[[Range;4];4],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(64,c)?;
    if controls.iter().flatten().any(|v|!v.defined){return Ok(None);}
    let mut lower=0f64;
    for axis in 0..4{
        lower=lower.max(controls.iter().map(|q|q[axis].low).fold(f64::INFINITY,f64::min));
        lower=lower.max(controls.iter().map(|q|-q[axis].high).fold(f64::INFINITY,f64::min));
    }
    if lower>=0.125{return Ok(Some(lower));}
    // Axis-orthogonal planes are just an inexpensive sufficient case.
    // Seek an oblique supporting plane with a tiny fixed-dimensional
    // closest-point iteration. The proposal has no evidentiary weight:
    // only the outward dot products against *all* original controls do.
    let magnitude=controls.iter().flatten().map(|r|r.low.abs().max(r.high.abs())).fold(0.,f64::max);
    if !magnitude.is_finite()||magnitude==0.{return Ok(None);}
    let points=controls.map(|p|p.map(|r|0.5*(r.low/magnitude)+0.5*(r.high/magnitude)));
    let mut direction=[0.;4];
    for point in points{for axis in 0..4{direction[axis]+=point[axis]*0.25;}}
    let exact=Range::exact;
    let scalar=|x:[f64;4],z:[f64;4]|x.into_iter().zip(z).map(|(u,v)|u*v).sum::<f64>();
    for _ in 0..12{
        b.charge(256,c)?;
        let scale=direction.iter().map(|v|v.abs()).fold(0.,f64::max);
        if scale==0.||!scale.is_finite(){break;}
        let d=direction.map(|v|v/scale);
        let support=controls.iter().map(|point|point.iter().zip(d).fold(exact(0.),
            |sum,(x,v)|sum.add(x.mul(exact(v)))));
        let mut margin=f64::INFINITY;
        for projected in support{
            if !projected.defined{margin=f64::NEG_INFINITY;break;}
            margin=margin.min(projected.low);
        }
        if margin>0.{
            let squared=d.into_iter().fold(exact(0.),|sum,x|sum.add(exact(x).square()));
            let norm=sqrt_range(squared,b,c)?;
            let proved=exact(margin).div(norm);
            if proved.defined{lower=lower.max(proved.low);}
            if lower>=0.125{return Ok(Some(lower));}
        }
        let closest=points.into_iter().min_by(|a,z|scalar(d,*a).total_cmp(&scalar(d,*z))).unwrap();
        let update:[f64;4]=std::array::from_fn(|i|closest[i]-direction[i]);
        let length=scalar(update,update);
        if length==0.{break;}
        let fraction=(-scalar(direction,update)/length).clamp(0.,1.);
        if fraction==0.{break;}
        for i in 0..4{direction[i]+=fraction*update[i];}
    }
    Ok((lower>1e-4).then_some(lower))
}

/// Continuous strict positivity for a scalar scale curve, not a demand
/// that each unsplit Bézier control be positive. Both the encoder and
/// the independent readback must prove this on their own retained curves.
fn positive_scale_curve(controls:[Range;4],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    fn visit(q:[Range;4],depth:u32,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(96,c)?;
        if q.iter().any(|v|!v.defined)||q[0].low<=0.||q[3].low<=0.{return Ok(false);}
        if q.iter().all(|v|v.low>0.){return Ok(true);}
        // Depth is the binary64 phase resolution, not a shape or speed
        // limit. Work/cancellation may stop before reaching this bound.
        if depth==53{return Ok(false);}
        let average=|a:Range,z:Range|a.mul(Range::exact(0.5)).add(z.mul(Range::exact(0.5)));
        let [a,z]=[q[0],q[3]];
        let [d,e,f]=std::array::from_fn(|i|average(q[i],q[i+1]));
        let [g,h]=[average(d,e),average(e,f)];
        let m=average(g,h);
        if !m.defined||m.low<=0.{return Ok(false);}
        Ok(visit([a,d,g,m],depth+1,b,c)?&&visit([m,h,f,z],depth+1,b,c)?)
    }
    if controls.iter().all(|v|v.defined&&v.low>0.){b.charge(16,c)?;return Ok(true);}
    b.with_live_scope(|b|{
        b.reserve(54*512)?;
        visit(controls,0,b,c)
    })
}

fn outward_quaternion_curve_difference(a:&[[Range;4];4],z:&[[Range;4];4])->Option<f64>{
    let mut upper=0f64;
    for (a,z) in a.iter().zip(z){
        let mut sum=Range::exact(0.);
        for (a,z) in a.iter().zip(z){
            let delta=a.sub(*z);
            if !delta.defined{return None;}
            sum=sum.add(Range::exact(delta.low.abs().max(delta.high.abs())));
        }
        if !sum.defined{return None;}
        upper=upper.max(sum.high);
    }
    Some(upper)
}

fn surface_indices(bindings:&[Value],id:&str,vertices:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    b.reserve(u64::try_from(byte_extent(&[vertices,64])?)?)?;
    let mut axes=vec![[usize::MAX;3];vertices];
    for (coordinate,bind) in bindings.iter().enumerate(){
        b.charge(16,c)?;
        if bind["kind"]!="component"||bind["id"]!=id{continue;}
        let vertex=index(&bind["vertex"])?;let axis=index(&bind["axis"])?;
        if bind["frame"]!="world"||bind["unit"]!="m"||vertex>=vertices||axis>=3||axes[vertex][axis]!=usize::MAX{
            return Err("E_BINDING: exact independent surface component/vertex coordinate incidence".into());
        }
        axes[vertex][axis]=coordinate;
    }
    if axes.iter().flatten().any(|i|*i==usize::MAX){return Err("E_BINDING: a final world-space component must cover every vertex and axis".into());}
    Ok(axes)
}

fn seconds(key:&Value)->Result<f64>{
    let n=key["numerator"].as_u64().ok_or("E_CLOCK: native key numerator")?;
    let d=key["denominator"].as_u64().filter(|v|*v!=0).ok_or("E_CLOCK: native key denominator")?;
    Ok(n as f64/d as f64)
}
pub(super) fn clock_observation(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // Preserve rational authority even when a mechanically lowered channel
    // uses a reported piecewise-affine conventional projection. Ordinary
    // authored tracks have also already been verified from actual accessors.
    let timeline=&source["timeline"];
    let main=row(&timeline["times"])?;
    fn measure(keys:&[Value],b:&mut Budget,c:&AtomicBool)->Result<(f64,bool)>{
        if keys.is_empty(){return Err("E_CLOCK: retained conventional clock needs at least one key".into());}
        let mut maximum=0f64;
        let mut all_exact=true;
        let mut previous=None;
        for key in keys{
            b.charge(16,c)?;
            let seconds=seconds(key)?;
            let projected=seconds as f32;
            if !projected.is_finite()||previous.is_some_and(|last|last>=projected){
                return Err("E_CLOCK: conventional clock has a collapsed or reversed native key".into());
            }
            maximum=maximum.max((f64::from(projected)-seconds).abs());
            all_exact&=exact_clock_key(key,projected,b,c)?;
            previous=Some(projected);
        }
        Ok((maximum,all_exact))
    }
    fn clone_keys(keys:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let extent=crate::native_program::value_bytes(keys,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent.div_ceil(16)+1,c)?;
        b.reserve(extent)?;
        Ok(keys.clone())
    }
    let(mut maximum,mut all_exact)=measure(main,b,c)?;
    let inherited=(maximum,all_exact);
    let channels=if timeline["channels"].is_null(){&[][..]}else{row(&timeline["channels"])?};
    b.reserve(u64::try_from(byte_extent(&[channels.len(),512])?)?.checked_add(4096)
        .ok_or("E_LIMIT: retained conventional clock observation")?)?;
    let mut observations=Vec::new();observations.try_reserve_exact(channels.len())?;
    for channel in channels{
        b.charge(64,c)?;
        let explicit=channel.get("times");
        let (displacement,exact)=if let Some(keys)=explicit{
            if channel["clock"]["timeUnit"]!="s"||channel["clock"]["encoding"]!="rational"{
                return Err("E_CLOCK: independent native channel clock requires exact rational seconds".into());
            }
            measure(row(keys)?,b,c)?
        }else{inherited};
        maximum=maximum.max(displacement);
        all_exact&=exact;
        let mut observation=json!({
            "clockSource":if explicit.is_some(){"channel"}else{"nativeMainClock"},
            "maximumKeyDisplacementSecondsFromNativeNumericClock":displacement,
            "conventionalFloatKeysExactlyRepresentNativeRationals":exact,
        });
        observation["target"]=clone_keys(&channel["target"],b,c)?;
        observation["path"]=clone_keys(&channel["path"],b,c)?;
        if let Some(keys)=explicit{observation["nativeKeys"]=clone_keys(keys,b,c)?;}
        observations.push(observation);
    }
    let mut observation=json!({"mapping":"piecewise-affine key correspondence",
        "maximumKeyDisplacementSecondsFromNativeNumericClock":maximum,
        "nativeExactRationalScheduleRetained":true,
        "conventionalFloatKeysExactlyRepresentNativeRationals":all_exact});
    observation["duration"]=clone_keys(&timeline["duration"],b,c)?;
    observation["nativeMainClock"]=clone_keys(&timeline["times"],b,c)?;
    observation["channelClocks"]=Value::Array(observations);
    Ok(observation)
}
fn segment_scale(keys:&[Value],times:&[f32],index:usize)->Result<(f64,f64,f32)>{
    let source=crate::owned_mechanics::clock_projection(&keys[index],&keys[index+1])?.1;
    let encoded=f64::from(times[index+1])-f64::from(times[index]);
    let ratio=(source/encoded)as f32;
    if encoded<=0.||!ratio.is_finite()||ratio<=0.{return Err(unsupported("collapsed or unrepresentable conventional presentation interval"));}
    Ok((source,encoded,ratio))
}

// Shared admission only; verification still recovers curves from the actual
// decoded conventional accessors and compares each original native interval.
fn admit_one_sided_export(states:&[Value],bindings:&[Value],cubic:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for state in states{
        b.charge(1,c)?;
        let Some(right)=state.get("outgoingVelocity") else {continue};
        if !cubic{return Err(unsupported("physical one-sided tangents require the actual native cubic trajectory"));}
        let left=row(&state["velocity"])?;let right=row(right)?;
        if left.len()!=bindings.len()||right.len()!=bindings.len(){
            return Err("E_SHAPE: complete source impact derivative extent".into());
        }
        b.charge(u64::try_from(bindings.len())?,c)?;
        for (a,z) in left.iter().zip(right){number(a)?;number(z)?;}
    }
    Ok(())
}

// Only changed, actually consumed start tangents get another accessor.
// Identical sides keep the original basis width, even on an impacted rig.
fn surface_rate_splits(states:&[Value],indices:&[[usize;3]],cubic:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<usize>>>{
    b.reserve(u64::try_from(byte_extent(&[states.len(),std::mem::size_of::<Option<usize>>()])?)?)?;
    let mut slots=Vec::new();slots.try_reserve_exact(states.len())?;
    let mut count=0usize;
    for (frame,state) in states.iter().enumerate(){
        b.charge(1,c)?;
        let mut split=None;
        if cubic&&frame+1<states.len(){
            if let Some(after)=state.get("outgoingVelocity"){
                let after=row(after)?;let before=row(&state["velocity"])?;
                for key in indices.iter().flatten().copied(){
                    b.charge(8,c)?;
                    if number(after.get(key).ok_or("E_SHAPE: outgoing native surface coordinate")?)?!=
                        number(before.get(key).ok_or("E_SHAPE: incoming native surface coordinate")?)?{
                        split=Some(count);count+=1;break;
                    }
                }
            }
        }
        slots.push(split);
    }
    Ok(slots)
}

pub(super) fn exact_conventional_clock(value:&Value,projected:f32,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    axis_glb::clock_is_exact(value,projected,b,c)
}

type AuthoredChannels<'a>=BTreeMap<(&'a str,&'a str),&'a Value>;
fn authored_joint_channels<'a>(timeline:&'a Value,bindings:&[Value],b:&mut Budget,c:&AtomicBool)->Result<AuthoredChannels<'a>>{
    let authored=if timeline["channels"].is_null(){&[][..]}else{row(&timeline["channels"])?};
    let mut result=BTreeMap::new();
    for channel in authored{
        b.charge(32,c)?;
        if channel["target"]["kind"]=="component"&&
            matches!(channel["path"].as_str(),Some("weights"|"translation"|"rotation"|"scale")){
            continue; // handled by the separately scoped component domain
        }
        let id=channel["target"]["id"].as_str().filter(|id|!id.is_empty())
            .ok_or("E_BINDING: independently authored joint identity")?;
        let property=channel["path"].as_str().filter(|property|matches!(*property,"rotation"|"translation"|"scale"))
            .ok_or("E_BINDING: independently authored joint property")?;
        if channel["target"]["kind"]!="joint"||result.insert((id,property),channel).is_some(){
            return Err("E_CONFLICT: a retained joint property needs one independent authored channel".into());
        }
        b.reserve(160)?;
    }
    for binding in bindings{
        b.charge(32,c)?;
        if binding["kind"]!="joint"{continue;}
        let id=binding["id"].as_str().ok_or("E_BINDING: mechanically driven joint identity")?;
        let property=match binding["path"].as_str(){
            Some("rotation"|"rotation-axis-lift"|"rotation-log"|"rotation-log-factor")=>"rotation",
            Some("translation")=>"translation",
            Some("scale")=>"scale",
            _=>return Err("E_BINDING: mechanically driven joint property".into()),
        };
        if result.contains_key(&(id,property)){
            return Err("E_CONFLICT: independently authored and mechanical tracks both drive the same joint property".into());
        }
    }
    Ok(result)
}

fn authored_component_channels<'a>(timeline:&'a Value,bindings:&[Value],surfaces:&BTreeMap<&str,&Value>,
    b:&mut Budget,c:&AtomicBool)->Result<AuthoredChannels<'a>>{
    let rows=if timeline["channels"].is_null(){&[][..]}else{row(&timeline["channels"])?};
    let mut result=BTreeMap::new();let mut owned_world=std::collections::BTreeSet::new();
    for bind in bindings{
        b.charge(40,c)?;
        if bind["kind"]=="component"{
            let id=bind["id"].as_str().ok_or("E_BINDING: actual solved mechanical surface identity")?;
            if owned_world.insert(id){b.reserve(96)?;}
        }
    }
    for channel in rows{
        b.charge(64,c)?;
        if channel["target"]["kind"]!="component"{continue;}
        let id=channel["target"]["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual independent component motion identity")?;
        let path=channel["path"].as_str().filter(|v|matches!(*v,"weights"|"translation"|"rotation"|"scale"))
            .ok_or("E_BINDING: actual independent component motion property")?;
        if owned_world.contains(id)||surfaces.contains_key(id){
            return Err("E_CONFLICT: independent object motion cannot compete with final world authority on its own component".into());
        }
        if result.insert((id,path),channel).is_some(){
            return Err("E_CONFLICT: duplicate independent component motion authority".into());
        }
        b.reserve(160)?;
    }
    let bytes=u64::try_from(owned_world.len())?.checked_mul(96).ok_or("E_LIMIT: mechanical world scope lookup")?;
    drop(owned_world);b.release(bytes);
    Ok(result)
}

fn authored_key_vector(samples:&Value,slot:usize,cubic:bool,width:usize)->Result<[f32;4]>{
    let raw=if cubic{row(samples)?.get(slot).filter(|_|samples.as_array().is_some_and(|r|r.len()==3))
        .ok_or("E_SHAPE: independent authored cubic in/value/out vectors")?}else{samples};
    let row=row(raw)?;
    if row.len()!=width{return Err("E_SHAPE: independently authored conventional vector extent".into());}
    let mut value=[0.;4];
    for i in 0..width{
        value[i]=number(&row[i])? as f32;
        if !value[i].is_finite(){return Err("E_RANGE: independently authored binary32 scene value".into());}
    }
    Ok(value)
}

fn verify_authored_joint<'a>(source:&Value,timeline:&Value,received:gltf::animation::Channel<'a>,binary:&[u8],property:&str,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    verify_authored_transform(source,timeline,received,binary,property,false,b,c)
}
fn verify_authored_transform<'a>(source:&Value,timeline:&Value,received:gltf::animation::Channel<'a>,binary:&[u8],property:&str,
    signed_object_scale:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    use gltf::animation::{Interpolation,util::ReadOutputs};
    let interpolation=match source["interpolation"].as_str(){
        Some("STEP")=>Interpolation::Step,Some("LINEAR")=>Interpolation::Linear,Some("CUBICSPLINE")=>Interpolation::CubicSpline,
        _=>return Err("E_EXPORT: exact independently authored interpolation".into()),
    };
    if received.sampler().interpolation()!=interpolation{return Err("E_EXPORT: independently authored interpolation changed".into());}
    let own_time=source.get("times");
    if own_time.is_some()&&(source["clock"]["timeUnit"]!="s"||source["clock"]["encoding"]!="rational"){
        return Err("E_CLOCK: independently authored channel time override needs explicit rational seconds".into());
    }
    let keys=row(own_time.unwrap_or(&timeline["times"]))?;
    let samples=row(&source["samples"])?;
    let reader=received.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut times=reader.read_inputs().ok_or("E_EXPORT: independently authored decoded clock accessor")?;
    if keys.is_empty()||samples.len()!=keys.len(){
        return Err("E_EXPORT: independently authored clock/sample extent changed".into());
    }
    let last=keys.last().ok_or("E_CLOCK: actual authored terminal key")?;
    let terminal=&timeline["duration"];
    let rational=|value:&Value|->Result<(u64,u64)>{
        let n=value["numerator"].as_u64().ok_or("E_CLOCK: unsigned authored channel clock")?;
        let d=value["denominator"].as_u64().filter(|d|*d>0).ok_or("E_CLOCK: positive authored channel denominator")?;
        Ok((n,d))
    };
    let (a,z)=(rational(last)?,rational(terminal)?);
    if u128::from(a.0)*u128::from(z.1)>u128::from(z.0)*u128::from(a.1){
        return Err("E_CLOCK: independently authored channel exceeds global end".into());
    }
    let cubic=interpolation==Interpolation::CubicSpline;
    let width=if property=="rotation"{4}else{3};
    let slots=if cubic{3}else{1};
    // The native scene retains f32 sample vectors even for authored
    // f64 request literals. The exact reopened bytes must match those
    // operative values and use their exact, not projected, time keys.
    let mut verify=|values:&mut dyn Iterator<Item=[f32;4]>|->Result<()>{
        let mut previous:Option<(f32,[f32;4],[f32;4])>=None;
        for (index,(key,sample)) in keys.iter().zip(samples).enumerate(){
            b.charge(128,c)?;
            let t=times.next().ok_or("E_EXPORT: authored channel clock was truncated")?;
            if !exact_clock_key(key,t,b,c)?||previous.is_some_and(|p|p.0>=t){
                return Err("E_EXPORT: independently authored channel clock not exactly retained".into());
            }
            let mut found=[[0.;4];3];
            for slot in 0..slots{
                let value=values.next().ok_or("E_EXPORT: independently authored channel accessor truncated")?;
                let expected=authored_key_vector(sample,slot,cubic,width)?;
                if value.iter().zip(expected).any(|(x,z)|x.to_bits()!=z.to_bits()){
                    return Err("E_EXPORT: independently authored channel sample or tangent changed".into());
                }
                found[slot]=value;
            }
            let value=found[usize::from(cubic)];
            if property=="scale"&&value[..3].iter().any(|v|if signed_object_scale{*v==0.}else{*v<=0.}){
                return Err("E_EXPORT: independently authored transform scale key must stay in its admitted nonsingular domain".into());
            }
            if signed_object_scale&&property=="scale"&&interpolation!=Interpolation::Step{
                if let Some((_,prior,_))=previous{
                    if (0..3).any(|axis|prior[axis].signum()!=value[axis].signum()){
                        return Err("E_EXPORT: actual decoded continuous object scale crosses a singularity".into());
                    }
                }
            }
            if cubic&&index>0&&matches!(property,"scale"|"rotation"){
                let (start,a,out)=previous.ok_or("E_INVARIANT: previous authored cubic knot")?;
                let width=Range::exact(f64::from(t)).sub(Range::exact(f64::from(start)));
                let controls=bounded_quaternion_controls(a.map(f64::from),value.map(f64::from),out.map(f64::from),found[0].map(f64::from),width);
                if property=="rotation"&&normalization_floor(&controls,b,c)?.is_none(){
                    return Err("E_EXPORT: independently authored quaternion cannot be proved away from its pole".into());
                }
                if property=="scale"{
                    for axis in 0..3{
                        if !positive_scale_curve(controls.map(|p|if signed_object_scale&&value[axis]<0.{p[axis].neg()}else{p[axis]}),b,c)?{
                            return Err("E_EXPORT: independently authored scale cannot be proved positive between keys".into());
                        }
                    }
                }
            }
            previous=Some((t,value,found[2]));
        }
        if times.next().is_some()||values.next().is_some(){
            return Err("E_EXPORT: independently authored decoded channel has extra keys or values".into());
        }
        Ok(())
    };
    match (property,reader.read_outputs()){
        ("translation",Some(ReadOutputs::Translations(values)))=>verify(&mut values.map(|[x,y,z]|[x,y,z,0.])),
        ("scale",Some(ReadOutputs::Scales(values)))=>verify(&mut values.map(|[x,y,z]|[x,y,z,0.])),
        ("rotation",Some(ReadOutputs::Rotations(values)))=>verify(&mut values.into_f32()),
        _=>Err("E_EXPORT: independently authored decoded channel has wrong accessor type".into()),
    }
}

fn authored_surface_tracks<'a>(timeline:&'a Value,bindings:&[Value],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,&'a Value>>{
    let authored=if timeline["cloth"].is_null(){&[][..]}else{row(&timeline["cloth"])?};
    b.reserve(u64::try_from(byte_extent(&[authored.len(),160])?)?)?;
    let mut result=BTreeMap::new();
    for track in authored{
        b.charge(48,c)?;
        let id=track["component"].as_str().filter(|id|!id.is_empty()).ok_or("E_BINDING: independently authored surface identity")?;
        let cubic=track["interpolation"]=="CUBICSPLINE";
        if track["space"]!="world"||track["deformation"]!="final"||track.get("times").is_some()||
            (track.get("velocities").is_some()!=cubic)||!cubic&&track.get("outgoingVelocities").is_some()||
            track.get("derivativeClockScales").is_some()||!matches!(track["interpolation"].as_str(),Some("LINEAR"|"STEP"|"CUBICSPLINE")){
            return Err("E_BINDING: independently authored final-world surface needs its explicit native sampled clock and derivative scope".into());
        }
        if result.insert(id,track).is_some(){return Err("E_CONFLICT: duplicate independently authored surface".into());}
    }
    for binding in bindings{
        b.charge(16,c)?;
        if binding["kind"]=="component"&&binding["id"].as_str().is_some_and(|id|result.contains_key(id)){
            return Err("E_CONFLICT: independent surface samples and mechanical coordinates both own the same component".into());
        }
    }
    Ok(result)
}

/// Materialize just one independently authored frame, not a first
/// approximation or a whole duplicate of the animated scene. The scene
/// consumes the original sample positions as f32 before interpolation.
fn authored_surface_state(source:&Value,track:&Value,frame:usize,vertices:usize,cubic:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut flatten=|source:&Value|->Result<Value>{
        let source=row(source)?;
        if source.len()!=vertices{return Err("E_SHAPE: independently retained final-world frame extent".into());}
        let mut flat=Vec::new();flat.try_reserve_exact(vertices.checked_mul(3).ok_or("E_LIMIT: authored surface frame")?)?;
        for raw in source{
            b.charge(32,c)?;
            flat.extend(native_f32::<3>(raw)?.into_iter().map(|value|Value::from(f64::from(value))));
        }
        Ok(Value::Array(flat))
    };
    let mut state=serde_json::Map::new();
    state.insert("coordinates".into(),flatten(source)?);
    if cubic{
        state.insert("velocity".into(),flatten(&track["velocities"][frame])?);
        if !track["outgoingVelocities"][frame].is_null(){
            state.insert("outgoingVelocity".into(),flatten(&track["outgoingVelocities"][frame])?);
        }
    }
    Ok(Value::Object(state))
}

fn authored_rate_splits(track:&Value,keys:usize,vertices:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<usize>>>{
    let rates=row(&track["velocities"])?;
    if rates.len()!=keys{return Err("E_SHAPE: actual cubic surface rates must share the complete source clock".into());}
    let outgoing=if track["outgoingVelocities"].is_null(){None}else{
        let after=row(&track["outgoingVelocities"])?;
        if after.len()!=keys{return Err("E_SHAPE: actual cubic surface outgoing clock".into());}
        Some(after)
    };
    b.reserve(u64::try_from(byte_extent(&[keys,24])?)?)?;
    let mut result=Vec::new();result.try_reserve_exact(keys)?;
    let mut count=0usize;
    for (i,key) in rates.iter().enumerate(){
        let before=row(key)?;
        let after=outgoing.and_then(|rows|rows.get(i)).filter(|value|!value.is_null()).map(row).transpose()?;
        if before.len()!=vertices||after.is_some_and(|x|x.len()!=vertices){
            return Err("E_SHAPE: exact cubic surface tangent vertex extent".into());
        }
        let mut differs=false;
        for (j,p) in before.iter().enumerate(){
            b.charge(64,c)?;
            let velocity=native_f32::<3>(p)?;
            if let Some(after)=after{
                differs|=velocity!=native_f32::<3>(&after[j])?;
            }
        }
        if differs&&i+1<keys{result.push(Some(count));count+=1;}else{result.push(None);}
    }
    Ok(result)
}

// glTF carries binary32 seconds. For independently authored continuous
// Hermite surfaces, an explicitly admitted clock margin can allow the
// nearest ordered representation. Affine key correspondence then bounds
// the clock drift across the *whole* segment by its largest endpoint drift.
fn authored_clock_limit(track:&Value)->Result<Option<f64>>{
    let Some(policy)=track.get("portableClockProjection")else{return Ok(None);};
    if track["interpolation"]!="CUBICSPLINE"||policy["schema"]!="asterion.native-surface-portable-clock/1"||
        policy.as_object().is_none_or(|fields|fields.len()!=2){
        return Err("E_CLOCK: explicit bounded portable clock requires an authored continuous surface".into());
    }
    let limit=number(&policy["maximumKeyDisplacementSeconds"])?;
    if limit<=0.{return Err("E_CLOCK: a bounded portable clock requires positive explicit tolerance".into());}
    Ok(Some(limit))
}
fn surface_clock_key(key:&Value,time:f32,limit:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if time!=seconds(key)? as f32||!time.is_finite()||time<0.{
        return Err(unsupported("the actual surface key is not the retained binary32 projection"));
    }
    if exact_clock_key(key,time,b,c)?{return Ok(0.);}
    let Some(limit)=limit else{
        return Err(unsupported("independently authored world surface requires its exact portable clock or explicit continuous clock tolerance"));
    };
    let rounded_integer=|n:u64|{
        let v=n as f64;
        match (v as u128).cmp(&u128::from(n)){
            std::cmp::Ordering::Equal=>Range::exact(v),
            std::cmp::Ordering::Less=>Range::interval(v,f64::from_bits(v.to_bits()+1)),
            std::cmp::Ordering::Greater=>Range::interval(f64::from_bits(v.to_bits()-1),v),
        }
    };
    let a=key["numerator"].as_u64().ok_or("E_CLOCK: actual unsigned rational numerator")?;
    let z=key["denominator"].as_u64().filter(|v|*v!=0).ok_or("E_CLOCK: actual positive rational denominator")?;
    b.charge(96,c)?;
    let delta=rounded_integer(a).div(rounded_integer(z)).sub(Range::exact(f64::from(time)));
    let drift=delta.low.abs().max(delta.high.abs());
    if !delta.defined||drift>limit{return Err(unsupported("actual binary32 surface clock exceeds its explicit displacement limit"));}
    Ok(drift)
}

fn verify_embedded_surface_clock(timeline:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !timeline["cloth"].as_array().into_iter().flatten().any(|row|row.get("portableClockProjection").is_some()){
        return Ok(());
    }
    let container=gltf::binary::Glb::from_slice(bytes)?;
    let document=b.with_live_scope(|b|->Result<bool>{
        let size=u64::try_from(container.json.len())?;
        b.reserve(size.checked_mul(8).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: exact conventional clock document")?)?;
        b.charge(size.checked_mul(2).ok_or("E_LIMIT: actual rational clock document")?,c)?;
        let value:Value=serde_json::from_slice(&container.json)?;
        let extras=&value["animations"][0]["extras"];
        Ok(extras["nativeClock"]==timeline["times"]&&extras["duration"]==timeline["duration"])
    })?;
    if !document{return Err("E_EXPORT: bounded native surface projection lost its exact original rational clock and duration".into());}
    Ok(())
}

pub(super) fn prepare_authored_cubic_surface(track:&mut Value,vertices:usize,keys:&[Value],times:&[f32],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if track["interpolation"]!="CUBICSPLINE"||track.get("derivativeClockScales").is_some()||track.get("times").is_some()||
        keys.len()!=times.len()||row(&track["positions"])?.len()!=keys.len(){
        return Err("E_SCOPE: actual authored cubic world surface and its original shared clock".into());
    }
    let limit=authored_clock_limit(track)?;
    for (key,time) in keys.iter().zip(times){surface_clock_key(key,*time,limit,b,c)?;}
    if times.windows(2).any(|p|p[0]>=p[1]){
        return Err(unsupported("the retained surface clock has a collapsed portable segment"));
    }
    b.reserve(u64::try_from(byte_extent(&[keys.len(),128])?)?)?;
    let mut scales=Vec::new();
    for i in 0..keys.len().saturating_sub(1){scales.push(segment_scale(keys,times,i)?.2);}
    let splits=authored_rate_splits(track,keys.len(),vertices,b,c)?;
    if let Some(after)=track["outgoingVelocities"].as_array_mut(){
        for (key,value) in after.iter_mut().enumerate(){if splits[key].is_none(){*value=Value::Null;}}
    }
    track["derivativeClockScales"]=json!(scales);
    Ok(())
}

pub(super) fn lower(mesh:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let timeline=&mesh["timeline"];
    let track=&timeline["coordinatePath"];
    if track.is_null(){return Ok(None);}
    if track["schema"]!="asterion.mechanical-coordinate-trajectory/1"{
        return Err(unsupported("unrecognized trajectory contract"));
    }
    let cubic=match track["interpolation"].as_str(){
        Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err(unsupported("unrecognized interpolation")),
    };
    let source_times=row(&timeline["times"])?;
    if source_times.len()<2||source_times.last()!=Some(&timeline["duration"]){
        return Err(unsupported("the source duration must equal the final exported key"));
    }
    let states=row(&track["states"])?;
    let segments=row(&track["segments"])?;
    for segment in segments{
        b.charge(16,c)?;
        if !segment["spatialRigidWindow"].is_null(){
            return Err(unsupported("retained six-axis pressure half-holds require a separately qualified standard GLB approximation; a linear mesh chord is not equivalent"));
        }
        if !segment["immersedRotorWindow"].is_null(){
            return Err(unsupported("exact submerged rotor exponential playback has no equivalent glTF key interpolation"));
        }
    }
    let bindings=row(&track["bindings"])?;
    if states.len()!=source_times.len()||segments.len()!=states.len()-1||bindings.is_empty(){
        return Err("E_SHAPE: mechanical GLB states, clock, and coordinate bindings".into());
    }
    let authored=authored_joint_channels(timeline,bindings,b,c)?;
    let authored_surfaces=authored_surface_tracks(timeline,bindings,b,c)?;
    let authored_components=authored_component_channels(timeline,bindings,&authored_surfaces,b,c)?;
    admit_one_sided_export(states,bindings,cubic,b,c)?;
    b.reserve(u64::try_from(byte_extent(&[source_times.len(),32])?)?)?;
    b.charge(u64::try_from(byte_extent(&[source_times.len(),128])?)?,c)?;
    let mut times=Vec::new();times.try_reserve_exact(source_times.len())?;
    for key in source_times{
        b.charge(1,c)?;
        let encoded=seconds(key)? as f32;
        if !encoded.is_finite()||times.last().is_some_and(|last|*last>=encoded){
            return Err(unsupported("the GLB float clock collapses or reverses native keys"));
        }
        times.push(encoded);
    }
    if times[0]!=0.{return Err("E_CLOCK: mechanical GLB timeline origin".into());}
    let mut clock_scales=Vec::new();clock_scales.try_reserve_exact(segments.len())?;
    for (i,segment) in segments.iter().enumerate(){
        b.charge(32,c)?;
        let(start,dt)=crate::owned_mechanics::clock_projection(&source_times[i],&source_times[i+1])?;
        if number(&segment["startTime"])?!=start||number(&segment["dt"])?!=dt
            ||segment["sourceClock"]["units"]!="s"||segment["sourceClock"]["start"]!=source_times[i]
            ||segment["sourceClock"]["end"]!=source_times[i+1]{
            return Err("E_CLOCK: native Hermite segment does not match the retained exact source clock".into());
        }
        clock_scales.push(segment_scale(source_times,&times,i)?.2);
    }
    if mesh["matrixConvention"]!="row-major"||mesh["skinConvention"]!="world-joint-times-inverse-bind"
        ||mesh["componentCoordinates"]!="bind-world"{
        return Err(unsupported("the source frame, inverse-bind and skin conventions are not admitted"));
    }
    let joints=row(&mesh["joints"])?;
    for (i,joint) in joints.iter().enumerate(){
        b.charge(16,c)?;
        if !joint["parent"].is_null()&&!joint["parent"].as_u64().is_some_and(|p|p<i as u64){
            return Err(unsupported("joint hierarchy is not lowered to conventional parent indexes"));
        }
        if joint.get("angle").is_some_and(|v|!v.is_null())&&joint["rotation"].is_null(){
            return Err(unsupported("an axis-angle rest orientation must first be projected without changing the pose"));
        }
    }

    let extent=u64::try_from(byte_extent(&[bindings.len(),192])?)?;
    b.reserve(extent)?;
    let mut groups=BTreeMap::<(usize,&str),[Option<usize>;4]>::new();
    let mut lifts=BTreeMap::<usize,(usize,&Value)>::new();
    let mut log_joints=std::collections::BTreeSet::new();
    let mut surfaces=std::collections::BTreeSet::new();
    for (coordinate,bind) in bindings.iter().enumerate(){
        b.charge((joints.len()as u64).checked_mul(16).ok_or("E_LIMIT: mechanical GLB target lookup")?,c)?;
        if bind["kind"]=="component"{
            let id=bind["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: mechanical GLB component identity")?;
            surfaces.insert(id);continue;
        }
        if bind["kind"]=="joint"&&bind["path"]=="rotation-axis-lift"{
            let id=bind["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: lifted mechanical GLB joint identity")?;
            let mut ids=joints.iter().enumerate().filter(|(_,joint)|joint["id"]==id);
            let (joint,_)=ids.next().ok_or("E_SCOPE: original lifted mechanical GLB joint")?;
            if ids.next().is_some()||lifts.insert(joint,(coordinate,bind)).is_some(){
                return Err("E_BINDING: a lifted mechanical GLB joint needs one fixed signed coordinate".into());
            }
            continue;
        }
        if bind["kind"]=="joint"&&matches!(bind["path"].as_str(),Some("rotation-log"|"rotation-log-factor")){
            let id=bind["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual local rotation chart owner")?;
            let mut ids=joints.iter().enumerate().filter(|(_,joint)|joint["id"]==id);
            let (joint,_)=ids.next().ok_or("E_SCOPE: original local rotation chart joint")?;
            if ids.next().is_some(){return Err("E_BINDING: an actual rotation chart must target one native joint".into());}
            log_joints.insert(joint);continue;
        }
        let (property,units)=match (bind["kind"].as_str(),bind["path"].as_str()){
            (Some("joint"),Some("translation"))=>("translation","m"),
            (Some("joint"),Some("scale"))=>("scale","unit"),
            (Some("joint"),Some("rotation"))=>("rotation","unit"),
            _=>return Err(unsupported("world surface binding has no admitted conventional representation in this profile")),
        };
        let axis=index(&bind["axis"])?;
        if axis>=(if property=="rotation"{4}else{3})||bind["frame"]!="local"||bind["unit"]!=units{
            return Err("E_UNITS: mechanical GLB local joint coordinate".into());
        }
        let id=bind["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: mechanical GLB joint identity")?;
        let mut ids=joints.iter().enumerate().filter(|(_,joint)|joint["id"]==id);
        let (joint,_)=ids.next().ok_or("E_SCOPE: mechanical GLB joint does not exist")?;
        if ids.next().is_some(){return Err("E_SCOPE: ambiguous mechanical GLB joint identity".into());}
        let axes=groups.entry((joint,property)).or_insert([None;4]);
        if axes[axis].replace(coordinate).is_some(){return Err("E_CONFLICT: repeated mechanical GLB joint axis".into());}
    }
    for component in row(&mesh["components"])?{
        b.charge(48,c)?;
        let id=component["id"].as_str().ok_or("E_BINDING: actual animated native component identity")?;
        if (surfaces.contains(id)||authored_surfaces.contains_key(id))&&
            (!component["transform"].is_null()||!component["nodeTransform"].is_null()||
                component["morphTargets"].as_array().is_some_and(|v|!v.is_empty())||
                component["morph_targets"].as_array().is_some_and(|v|!v.is_empty())){
            return Err(unsupported("final world geometry competes with the object's own retained transform or intrinsic morph"));
        }
    }
    if lifts.keys().any(|joint|groups.contains_key(&(*joint,"rotation"))||log_joints.contains(joint))
        ||log_joints.iter().any(|joint|groups.contains_key(&(*joint,"rotation"))){
        return Err("E_BINDING: actual native rotation forms have conflicting joint owners".into());
    }
    let channels_count=groups.len().checked_add(lifts.len()).and_then(|v|v.checked_add(log_joints.len()))
        .ok_or("E_LIMIT: mechanical GLB retained channels")?;
    b.reserve(u64::try_from(byte_extent(&[channels_count,states.len(),1024])?)?)?;
    let mut channels=Vec::new();channels.try_reserve_exact(channels_count)?;
    for (joint,(coordinate,binding)) in lifts{
        let source=axis_glb::source(binding,coordinate,&joints[joint],source_times,&times,states,bindings.len(),cubic,b,c)?;
        let portable=axis_glb::samples(&source,b,c)?;
        channels.push(json!({"target":{"kind":"joint","id":joints[joint]["id"]},"path":"rotation",
            "interpolation":"LINEAR","times":portable.times,"samples":portable.samples}));
    }
    for joint in log_joints{
        let row=&joints[joint];
        let (indices,radii,_)=log_glb::enroll(bindings,row,b,c)?.ok_or("E_BINDING: original rotation chart enrollment")?;
        let source=log_glb::source(row,indices,radii,source_times,states,bindings.len(),cubic,b,c)?;
        let portable=log_glb::lower(&source,b,c)?;
        channels.push(json!({"target":{"kind":"joint","id":row["id"]},"path":"rotation",
            "interpolation":"LINEAR","times":portable.times,"samples":portable.samples}));
    }
    for ((joint,property),axes) in groups{
        let rotation=property=="rotation";
        let width=if rotation{4}else{3};
        let cubic_output=cubic||rotation;
        let defaults=if rotation&&joints[joint]["rotation"].is_null(){None}else{Some(row(&joints[joint][property])?)};
        let defaults=defaults.unwrap_or(&[]);
        if (!rotation||!defaults.is_empty())&&defaults.len()!=width{return Err("E_TYPE: complete default mechanical joint components".into());}
        let mut values=Vec::new();let mut incoming=Vec::new();let mut outgoing=Vec::new();
        values.try_reserve_exact(states.len())?;incoming.try_reserve_exact(states.len())?;outgoing.try_reserve_exact(states.len())?;
        for state in states{
            b.charge(112,c)?;
            let q=row(&state["coordinates"])?;let v=row(&state["velocity"])?;
            let right=row(state.get("outgoingVelocity").unwrap_or(&state["velocity"]))?;
            if q.len()!=bindings.len()||v.len()!=bindings.len()||right.len()!=bindings.len(){return Err("E_SHAPE: mechanical GLB coordinate state width".into());}
            let mut value=[0f32;4];let mut tangent=[0f32;4];let mut after=[0f32;4];
            for axis in 0..width{
                value[axis]=if let Some(i)=axes[axis]{number(&q[i])? as f32}
                    else if let Some(default)=defaults.get(axis){number(default)? as f32}
                    else if rotation&&axis==3{1.}else{0.};
                if let Some(i)=axes[axis]{tangent[axis]=number(&v[i])? as f32;after[axis]=number(&right[i])? as f32;}
                if !value[axis].is_finite()||!tangent[axis].is_finite()||!after[axis].is_finite(){return Err(unsupported("coordinate or derivative is outside binary32"));}
                if property=="scale"&&value[axis]<=0.{return Err(unsupported("GLB scale key must be positive"));}
            }
            if rotation&&(value.iter().map(|v|f64::from(*v).powi(2)).sum::<f64>()-1.).abs()>1e-5{
                return Err(unsupported("rotation keys need a common admitted unit-quaternion parameterization"));
            }
            values.push(value);incoming.push(tangent);outgoing.push(after);
        }
        if cubic{
            for (i,factor) in clock_scales.iter().enumerate(){
                b.charge(16,c)?;
                outgoing[i]=outgoing[i].map(|v|v*factor);
                incoming[i+1]=incoming[i+1].map(|v|v*factor);
                if outgoing[i].iter().chain(incoming[i+1].iter()).any(|v|!v.is_finite()){
                    return Err(unsupported("clock-adjusted joint derivative is not representable"));
                }
            }
        }
        if rotation&&!cubic{
            // The source is normalized linear in quaternion coordinates.
            // glTF LINEAR uses slerp: use a cubic with one-sided secants to
            // represent the original raw linear polynomial and normalize.
            for i in 0..times.len()-1{
                b.charge(32,c)?;
                let dt=f64::from(times[i+1])-f64::from(times[i]);
                let slope=std::array::from_fn(|axis|((f64::from(values[i+1][axis])-f64::from(values[i][axis]))/dt)as f32);
                if slope.iter().any(|v|!v.is_finite()){return Err(unsupported("linear rotation derivative cannot be encoded"));}
                outgoing[i]=slope;incoming[i+1]=slope;
            }
        }
        if cubic_output{
            for i in 0..times.len()-1{
                b.charge(48,c)?;
                let width=Range::exact(f64::from(times[i+1])).sub(Range::exact(f64::from(times[i])));
                if rotation||property=="scale"{
                    let bounded=bounded_quaternion_controls(values[i].map(f64::from),values[i+1].map(f64::from),
                        outgoing[i].map(f64::from),incoming[i+1].map(f64::from),width);
                    if rotation&&normalization_floor(&bounded,b,c)?.is_none(){
                        return Err(unsupported("rotation cannot be bounded away from a normalization pole"));
                    }
                    if property=="scale"{
                        for axis in 0..3{
                            if !positive_scale_curve(bounded.map(|p|p[axis]),b,c)?{
                                return Err(unsupported("strictly positive cubic scale could not be bounded"));
                            }
                        }
                    }
                }
            }
        }
        let samples=if cubic_output{json!((0..values.len()).map(|i|
            [&incoming[i][..width],&values[i][..width],&outgoing[i][..width]]).collect::<Vec<_>>())}
            else{json!(values.iter().map(|row|&row[..width]).collect::<Vec<_>>())};
        channels.push(json!({"target":{"kind":"joint","id":joints[joint]["id"]},"path":property,
            "interpolation":if cubic_output{"CUBICSPLINE"}else{"LINEAR"},"samples":samples}));
    }
    let mut cloth=Vec::new();cloth.try_reserve_exact(surfaces.len())?;
    for id in surfaces{
        let components=row(&mesh["components"])?;
        b.charge((components.len()as u64).checked_mul(16).ok_or("E_LIMIT: mechanical surface lookup work")?,c)?;
        let mut candidates=components.iter().filter(|part|part["id"]==id);
        let part=candidates.next().ok_or("E_SCOPE: missing driven surface component")?;
        if candidates.next().is_some(){return Err("E_SCOPE: duplicate driven surface component".into());}
        let vertices=row(&part["vertices"])?.len();
        let indices=surface_indices(bindings,id,vertices,b,c)?;
        b.reserve(u64::try_from(byte_extent(&[states.len(),vertices,if cubic{512}else{256}])?)?)?;
        let splits=surface_rate_splits(states,&indices,cubic,b,c)?;
        let split_count=splits.iter().flatten().count();
        b.reserve(u64::try_from(byte_extent(&[split_count,vertices,256])?)?)?;
        let mut positions=Vec::new();positions.try_reserve_exact(states.len())?;
        let mut velocities=Vec::new();let mut right=Vec::new();
        if cubic{velocities.try_reserve_exact(states.len())?;}
        if split_count>0{b.reserve(u64::try_from(byte_extent(&[states.len(),64])?)?)?;right.try_reserve_exact(states.len())?;}
        for (frame,state) in states.iter().enumerate(){
            let mut field=|key:&str|->Result<Vec<[f32;3]>>{
                let coordinates=row(&state[key])?;
                if coordinates.len()!=bindings.len(){return Err("E_SHAPE: mechanical final surface state".into());}
                let mut points=Vec::new();points.try_reserve_exact(vertices)?;
                for [x,y,z] in &indices{
                    b.charge(32,c)?;
                    let value=[number(&coordinates[*x])? as f32,number(&coordinates[*y])? as f32,number(&coordinates[*z])? as f32];
                    if value.iter().any(|v|!v.is_finite()){return Err(unsupported("surface value or derivative cannot be represented in binary32"));}
                    points.push(value);
                }
                Ok(points)
            };
            positions.push(field("coordinates")?);
            if cubic{velocities.push(field("velocity")?);}
            if split_count>0{right.push(if splits[frame].is_some(){Some(field("outgoingVelocity")?)}else{None});}
        }
        let mut entry=json!({"component":id,"space":"world","deformation":"final","positions":positions});
        if cubic{entry["velocities"]=json!(velocities);entry["derivativeClockScales"]=json!(clock_scales);}
        if split_count>0{entry["outgoingVelocities"]=json!(right);}
        cloth.push(entry);
    }
    // Preserve complete original channel records, including exact clock
    // overrides; reserve each copy before cloning it into the result.
    let authored_count=authored.len().checked_add(authored_components.len()).ok_or("E_LIMIT: independently authored mixed animation channels")?;
    let authored_map_bytes=u64::try_from(byte_extent(&[authored_count,160])?)?;
    b.reserve(u64::try_from(byte_extent(&[authored_count,2*std::mem::size_of::<Value>()])?)?)?;
    channels.try_reserve_exact(authored_count)?;
    for source in authored.into_values().chain(authored_components.into_values()){
        let held=crate::native_program::value_bytes(source,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(held)?;b.charge(held.div_ceil(16),c)?;
        channels.push(source.clone());
    }
    b.release(authored_map_bytes);
    let authored_surface_count=authored_surfaces.len();
    b.reserve(u64::try_from(byte_extent(&[authored_surface_count,2*std::mem::size_of::<Value>()])?)?)?;
    cloth.try_reserve_exact(authored_surface_count)?;
    for source in authored_surfaces.into_values(){
        let held=crate::native_program::value_bytes(source,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(held)?;b.charge(held.div_ceil(16),c)?;
        let mut retained=source.clone();
        if source["interpolation"]=="CUBICSPLINE"{
            let part=row(&mesh["components"])?.iter().find(|row|row["id"]==source["component"])
                .ok_or("E_SCOPE: independently authored cubic surface owns no actual native component")?;
            prepare_authored_cubic_surface(&mut retained,row(&part["vertices"])?.len(),source_times,&times,b,c)?;
        }
        cloth.push(retained);
    }
    b.release(u64::try_from(byte_extent(&[authored_surface_count,160])?)?);
    Ok(Some(json!({"channels":channels,"cloth":cloth})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_fixed_axis_glb_reopens_constant_speed_lift_across_the_principal_cut(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"wheel","translation":[0.,0.,0.],
            "rotationAxisLift":{"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":7.}}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],"materials":[],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[1.5],"velocity":[2.5]},{"coordinates":[4.],"velocity":[2.5]}],
                "bindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift","axis":2,"frame":"local","unit":"rad","maximumAbsRadians":7.}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let (bytes,witness)=super::super::glb(&mesh,&mut b,&c).unwrap();
        let proof=&witness["independentLiftedAxisRotationBounds"][0];
        assert_eq!(proof["physicalWindingPreservedOnEveryInterval"],true);
        assert!(proof["maximumContinuousAngularErrorRadians"].as_f64().unwrap()<=8e-6);
        mesh["timeline"]["coordinatePath"]["states"][1]["velocity"][0]=json!(2.);
        assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_err());
        let (changed,curved)=super::super::glb(&mesh,&mut b,&c).unwrap();
        let subdivided=&curved["independentLiftedAxisRotationBounds"][0];
        assert!(subdivided["keyCount"].as_u64().unwrap()>2);
        assert!(subdivided["maximumNativeChordErrorRadians"].as_f64().unwrap()>0.);
        assert!(subdivided["maximumContinuousAngularErrorRadians"].as_f64().unwrap()<=8e-6);
        mesh["timeline"]["coordinatePath"]["states"][1]["velocity"][0]=json!(2.5);
        assert!(verify_binary(&mesh,&changed,&mut b,&c).is_err());

        // Preserve actual winding across a sweep too long for a single
        // shortest path, instead of relying on equal endpoint rotations.
        mesh["timeline"]["coordinatePath"]["states"][1]["coordinates"][0]=json!(6.5);
        for state in mesh["timeline"]["coordinatePath"]["states"].as_array_mut().unwrap(){
            state["velocity"][0]=json!(5.);
        }
        let (_,long)=super::super::glb(&mesh,&mut b,&c).unwrap();
        assert!(long["independentLiftedAxisRotationBounds"][0]["keyCount"].as_u64().unwrap()>2);
        let alias=json!({"numerator":9007199254740991u64,"denominator":9007199254740990u64});
        mesh["timeline"]["times"][1]=alias.clone();mesh["timeline"]["duration"]=alias.clone();
        mesh["timeline"]["coordinatePath"]["segments"][0]["sourceClock"]["end"]=alias;
        assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn decoded_glb_reopens_actual_noncommuting_rotation_factors_on_the_native_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"wrist","translation":[0.,0.,0.],
            "rotationLogFactors":[{"schema":"asterion.native-local-rotation-factor/1","factor":0,"maximumRadiusRadians":2.5},
                                  {"schema":"asterion.native-local-rotation-factor/1","factor":1,"maximumRadiusRadians":2.5}]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],"materials":[],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[0.25,0.5],"velocity":[0.8,-0.4]},
                          {"coordinates":[0.75,0.9],"velocity":[-0.1,0.7]}],
                "bindings":[{"kind":"joint","id":"wrist","path":"rotation-log-factor","factor":0,"axis":0,"frame":"local","unit":"rad","maximumRadiusRadians":2.5},
                            {"kind":"joint","id":"wrist","path":"rotation-log-factor","factor":1,"axis":1,"frame":"local","unit":"rad","maximumRadiusRadians":2.5}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let (bytes,witness)=super::super::glb(&mesh,&mut b,&c).unwrap();
        let proof=&witness["independentLocalRotationChartBounds"][0];
        assert_eq!(proof["nativeIntervalCount"],1);
        assert!(proof["keyCount"].as_u64().unwrap()>2);
        assert!(proof["maximumContinuousAngularErrorRadians"].as_f64().unwrap()<4e-5);
        mesh["timeline"]["coordinatePath"]["bindings"][0]["factor"]=json!(1);
        mesh["timeline"]["coordinatePath"]["bindings"][1]["factor"]=json!(0);
        assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_err());
        let single=&mut mesh["timeline"]["coordinatePath"]["bindings"];
        for row in single.as_array_mut().unwrap(){
            row["path"]=json!("rotation-log");row.as_object_mut().unwrap().remove("factor");
        }
        let (_,original_log)=super::super::glb(&mesh,&mut b,&c).unwrap();
        assert_eq!(original_log["independentLocalRotationChartBounds"][0]["exactNativeClock"],true);
    }

    #[test]
    fn decoded_axis_and_log_charts_use_the_correct_side_of_each_impact_knot(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);
        let a=json!({"numerator":0,"denominator":1});let m=json!({"numerator":1,"denominator":1});
        let z=json!({"numerator":2,"denominator":1});
        for path in ["rotation-axis-lift","rotation-log","rotation-log-factor"]{
            let mut joint=json!({"id":"wrist","translation":[0.,0.,0.]});
            let mut binding=json!({"kind":"joint","id":"wrist","path":path,"axis":2,"frame":"local","unit":"rad"});
            if path=="rotation-axis-lift"{
                joint["rotationAxisLift"]=json!({"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":2.5});
                binding["maximumAbsRadians"]=json!(2.5);
            }else{
                binding["maximumRadiusRadians"]=json!(2.5);
                if path=="rotation-log-factor"{
                    joint["rotationLogFactors"]=json!([{"schema":"asterion.native-local-rotation-factor/1","factor":0,"maximumRadiusRadians":2.5},
                        {"schema":"asterion.native-local-rotation-factor/1","factor":1,"maximumRadiusRadians":2.5}]);
                    binding["factor"]=json!(0);
                }
            }
            let mut mesh=json!({"joints":[joint],"matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
                "componentCoordinates":"bind-world","materials":[],
                "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
                "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
                "timeline":{"channels":[],"cloth":[],"times":[a,m,z],"duration":z,"coordinatePath":{
                    "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                    "states":[{"coordinates":[0.],"velocity":[0.5]},
                              {"coordinates":[0.5],"velocity":[0.5],"outgoingVelocity":[-0.25]},
                              {"coordinates":[0.25],"velocity":[-0.25]}],
                    "bindings":[binding],
                    "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":m,"units":"s"}},
                                {"startTime":1.,"dt":1.,"sourceClock":{"start":m,"end":z,"units":"s"}}]}}});
            let bytes=super::super::glb(&mesh,&mut b,&c).unwrap().0;
            assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_ok(),"{path}");
            mesh["timeline"]["coordinatePath"]["states"][1]["outgoingVelocity"][0]=json!(0.5);
            assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_err(),"{path}");
        }
    }

    #[test]
    fn actual_glb_keeps_distinct_cubic_tangents_at_an_interior_impact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<26);
        let a=json!({"numerator":0,"denominator":1});let m=json!({"numerator":1,"denominator":1});
        let z=json!({"numerator":2,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"body","translation":[2.,3.,4.]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[],"inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,m,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[2.],"velocity":[-1.]},
                          {"coordinates":[1.],"velocity":[-1.],"outgoingVelocity":[0.5]},
                          {"coordinates":[1.5],"velocity":[0.5]}],
                "bindings":[{"kind":"joint","id":"body","path":"translation","axis":0,"frame":"local","unit":"m"}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":m,"units":"s"}},
                            {"startTime":1.,"dt":1.,"sourceClock":{"start":m,"end":z,"units":"s"}}]}}});
        let bytes=super::super::glb(&mesh,&mut b,&c).unwrap().0;
        let conventional=gltf::Gltf::from_slice(&bytes).unwrap();
        let animation=conventional.animations().next().unwrap();
        let channel=animation.channels().find(|row|row.target().property()==gltf::animation::Property::Translation).unwrap();
        let reader=channel.reader(|buffer|if buffer.index()==0{conventional.blob.as_deref()}else{None});
        let Some(gltf::animation::util::ReadOutputs::Translations(values))=reader.read_outputs() else {panic!("translation sampler")};
        let rows=values.collect::<Vec<_>>();
        assert_eq!(rows[3],[-1.,0.,0.]);
        assert_eq!(rows[4],[1.,3.,4.]);
        assert_eq!(rows[5],[0.5,0.,0.]);
        assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_ok());
        mesh["timeline"]["coordinatePath"]["states"][1]["outgoingVelocity"][0]=json!(-1.);
        assert!(verify_binary(&mesh,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn independent_exact_step_track_coexists_with_a_mechanical_curve_without_joint_authority_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<27);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mid=json!({"numerator":1,"denominator":2});
        let mut model=json!({"joints":[{"id":"wrist","translation":[0.,0.,0.],"scale":[1.,1.,1.]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "componentCoordinates":"bind-world","materials":[],
            "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[{"target":{"id":"wrist","kind":"joint"},"path":"scale","interpolation":"STEP",
                "times":[a,mid,z],"clock":{"timeUnit":"s","encoding":"rational"},
                "samples":[[1.,1.,1.],[1.5,1.,1.],[2.,1.,1.]]}],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[0.],"velocity":[0.25]},{"coordinates":[0.5],"velocity":[-0.5]}],
                "bindings":[{"kind":"joint","id":"wrist","path":"translation","axis":0,"frame":"local","unit":"m"}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let (bytes,proof)=super::super::glb(&model,&mut b,&c).unwrap();
        assert_eq!(proof["independentlyReopenedAuthoredJointChannels"],1);
        let doc=gltf::Gltf::from_slice(&bytes).unwrap();
        let anim=doc.animations().next().unwrap();
        assert_eq!(anim.channels().count(),2);
        for ch in anim.channels(){
            use gltf::animation::{Interpolation,Property};
            match ch.target().property(){
                Property::Translation=>assert_eq!(ch.sampler().interpolation(),Interpolation::CubicSpline),
                Property::Scale=>assert_eq!(ch.sampler().interpolation(),Interpolation::Step),
                _=>panic!("unexpected mixed joint property"),
            }
        }
        let mut sampled=model.clone();
        sampled["timeline"]["cloth"]=json!([{"component":"surface","space":"world","deformation":"final",
            "interpolation":"STEP","positions":[[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],
                                                   [[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]]]}]);
        let (surface,proof)=super::super::glb(&sampled,&mut b,&c).unwrap();
        assert_eq!(proof["componentBounds"][0]["allStepStatesAndExactJumpClocksVerified"],true);
        let reopened=gltf::Gltf::from_slice(&surface).unwrap();
        let mut animation=reopened.animations().next().unwrap().channels();
        assert_eq!(animation.find(|ch|ch.target().property()==gltf::animation::Property::MorphTargetWeights)
            .unwrap().sampler().interpolation(),gltf::animation::Interpolation::Step);
        sampled["timeline"]["cloth"][0]["interpolation"]=json!("LINEAR");
        assert!(verify_binary(&sampled,&surface,&mut b,&c).is_err());
        let (linear,proof)=super::super::glb(&sampled,&mut b,&c).unwrap();
        assert_eq!(proof["componentBounds"][0]["decodedGeometryBoundedVertexSegments"],3);
        sampled["timeline"]["cloth"][0]["positions"][1][0][2]=json!(1.25);
        assert!(verify_binary(&sampled,&linear,&mut b,&c).is_err());
        sampled["timeline"]["coordinatePath"]["bindings"].as_array_mut().unwrap().push(
            json!({"kind":"component","id":"surface","vertex":0,"axis":2,"frame":"world","unit":"m"}));
        let overlap=lower(&sampled,&mut b,&c).unwrap_err().to_string();
        assert!(overlap.contains("both own the same component"));
        model["timeline"]["channels"][0]["samples"][1][0]=json!(1.7);
        assert!(verify_binary(&model,&bytes,&mut b,&c).is_err());
        model["timeline"]["channels"][0]["times"][1]=json!({"numerator":1,"denominator":3});
        assert!(super::super::glb(&model,&mut b,&c).is_err());
        model["timeline"]["channels"][0]["path"]=json!("translation");
        let err=lower(&model,&mut b,&c).unwrap_err().to_string();
        assert!(err.contains("both drive the same joint property"));
    }

    #[test]
    fn independently_authored_cubic_world_track_retains_both_sides_of_an_interior_key(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mid=json!({"numerator":1,"denominator":2});
        let triangle=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let still=[[0.;3];3];
        let mut scene=json!({"joints":[],"materials":[],
            "components":[{"id":"cloth","vertices":triangle,"triangles":[[0,1,2]]}],
            "timeline":{"channels":[],"cloth":[{"component":"cloth","space":"world","deformation":"final",
                "interpolation":"CUBICSPLINE","positions":[triangle,triangle,triangle],
                "velocities":[still,([[0.,0.,2.];3]),still],"outgoingVelocities":[null,([[0.,0.,-4.];3]),null]}],
                "times":[a,mid,z],"duration":z}});
        let (bytes,observed)=super::super::glb(&scene,&mut b,&c).unwrap();
        let proof=&observed["observedDirectWorldSurfaces"][0];
        assert_eq!(proof["separateOutgoingSurfaceTangentsCompared"],1);
        assert_eq!(proof["bothGeometryProofsCoveredAllVertexSegments"],true);
        let reopened=gltf::Gltf::from_slice(&bytes).unwrap();
        let mut channels=reopened.animations().next().unwrap().channels();
        assert_eq!(channels.next().unwrap().sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        assert!(channels.next().is_none());
        scene["timeline"]["cloth"][0]["outgoingVelocities"][1][0][2]=json!(-3.);
        assert!(observe_authored_cubic_bytes(&scene,&bytes,&mut b,&c).is_err());
        scene["timeline"]["cloth"][0]["outgoingVelocities"][1][0][2]=json!(-4.);
        scene["timeline"]["times"][1]=json!({"numerator":1,"denominator":3});
        assert!(super::super::glb(&scene,&mut b,&c).is_err());
        let policy=json!({"schema":"asterion.native-surface-portable-clock/1","maximumKeyDisplacementSeconds":2e-8});
        scene["timeline"]["cloth"][0]["portableClockProjection"]=policy;
        let (bytes,observed)=super::super::glb(&scene,&mut b,&c).unwrap();
        let clock=&observed["observedDirectWorldSurfaces"][0]["authoredClockReadback"];
        assert_eq!(clock["exactConventionalClock"],false);
        assert!(clock["actualAllKeyAndIntervalClockDriftUpperSeconds"].as_f64().unwrap()<=2e-8);
        assert_eq!(clock["continuousShapeComparedAtActualAffineSegmentPhase"],true);
        scene["timeline"]["cloth"][0]["portableClockProjection"]["maximumKeyDisplacementSeconds"]=json!(1e-10);
        assert!(observe_authored_cubic_bytes(&scene,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn source_and_reopened_cubic_scale_can_have_negative_controls_but_not_negative_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<26);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut model=json!({"joints":[{"id":"wrist","translation":[0.,0.,0.],"scale":[1.,1.,1.]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "componentCoordinates":"bind-world","materials":[],
            "components":[{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[1.],"velocity":[-3.6]},{"coordinates":[1.],"velocity":[3.6]}],
                "bindings":[{"kind":"joint","id":"wrist","path":"scale","axis":0,"frame":"local","unit":"unit"}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        // q(t)=1-3.6*t*(1-t) >= 0.1 although its middle controls are -0.2.
        let (bytes,_)=super::super::glb(&model,&mut b,&c).unwrap();
        assert!(verify_binary(&model,&bytes,&mut b,&c).is_ok());
        // Same keys, but this false curve collapses and changes scale sign.
        model["timeline"]["coordinatePath"]["states"][0]["velocity"]=json!([-4.5]);
        model["timeline"]["coordinatePath"]["states"][1]["velocity"]=json!([4.5]);
        assert!(lower(&model,&mut b,&c).is_err());
        assert!(verify_binary(&model,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn lowering_retains_cubic_derivatives_and_unbound_axes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<21);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"wrist","translation":[2.,3.,4.]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "componentCoordinates":"bind-world","components":[],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                "states":[{"coordinates":[2.],"velocity":[4.]},{"coordinates":[2.],"velocity":[-4.]}],
                "bindings":[{"kind":"joint","id":"wrist","path":"translation","axis":0,"frame":"local","unit":"m"}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]
            }}});
        let actual=lower(&mesh,&mut b,&c).unwrap().unwrap();
        assert_eq!(actual["channels"][0]["samples"],json!([[[4.,0.,0.],[2.,3.,4.],[4.,0.,0.]],[[-4.,0.,0.],[2.,3.,4.],[-4.,0.,0.]]]));
        mesh["components"]=json!([{"id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}]);
        mesh["materials"]=json!([]);
        mesh["inverse_bind_matrices"]=json!([[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]]);
        let encoded=super::super::glb(&mesh,&mut b,&c).unwrap().0;
        let mut rotation=mesh.clone();
        let track=&mut rotation["timeline"]["coordinatePath"];
        track["interpolation"]=json!("linear");
        track["bindings"]=json!([
            {"kind":"joint","id":"wrist","path":"rotation","axis":2,"frame":"local","unit":"unit"},
            {"kind":"joint","id":"wrist","path":"rotation","axis":3,"frame":"local","unit":"unit"}]);
        track["states"]=json!([{"coordinates":[0.,1.],"velocity":[0.,0.]},{"coordinates":[0.6,0.8],"velocity":[0.,0.]}]);
        let mut surface=mesh.clone();
        let track=&mut surface["timeline"]["coordinatePath"];
        track["interpolation"]=json!("linear");
        track["bindings"]=json!((0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"surface","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>());
        track["states"]=json!([
            {"coordinates":[0,0,0,1,0,0,0,1,0],"velocity":[0,0,0,0,0,0,0,0,0]},
            {"coordinates":[0,0,0,1,0,1,0,1,0],"velocity":[0,0,0,0,0,0,0,0,0]}]);
        let (surface_bytes,shading)=super::super::glb(&surface,&mut b,&c).unwrap();
        assert_eq!(shading["componentBounds"][0]["boundedVertexSegments"],3);
        assert_eq!(shading["componentBounds"][0]["unresolvedVertexSegments"],0);
        assert_eq!(shading["componentBounds"][0]["decodedGeometryBoundedVertexSegments"],3);
        assert_eq!(shading["componentBounds"][0]["decodedGeometryUnresolvedVertexSegments"],0);
        assert!(verify_binary(&surface,&surface_bytes,&mut b,&c).is_ok());
        surface["timeline"]["coordinatePath"]["states"][1]["coordinates"][5]=json!(2.);
        assert!(verify_binary(&surface,&surface_bytes,&mut b,&c).is_err());
        surface["timeline"]["coordinatePath"]["interpolation"]=json!("cubic-hermite");
        surface["timeline"]["coordinatePath"]["states"][0]["velocity"][5]=json!(2.);
        surface["timeline"]["coordinatePath"]["states"][1]["velocity"][5]=json!(-2.);
        let (cubic_surface,appearance)=super::super::glb(&surface,&mut b,&c).unwrap();
        assert_eq!(appearance["componentBounds"][0]["geometricNormalDerivativesCompared"],true);
        let conventional=gltf::Gltf::from_slice(&cubic_surface).unwrap();
        let blob=conventional.blob.as_deref().unwrap();
        let decoded_mesh=conventional.meshes().next().unwrap();
        let prim=decoded_mesh.primitives().next().unwrap();
        let reader=prim.reader(|buffer|if buffer.index()==0{Some(blob)}else{None});
        let (_,rate,_)=reader.read_morph_targets().nth(2).unwrap();
        assert!(rate.unwrap().flatten().any(|component|component!=0.));
        assert!(verify_binary(&surface,&cubic_surface,&mut b,&c).is_ok());
        surface["timeline"]["coordinatePath"]["states"][0]["velocity"][5]=json!(0.);
        assert!(verify_binary(&surface,&cubic_surface,&mut b,&c).is_err());

        let rot_bytes=super::super::glb(&rotation,&mut b,&c).unwrap().0;
        assert!(verify_binary(&rotation,&rot_bytes,&mut b,&c).is_ok());
        // Every coordinate axis fails to separate this raw path from
        // zero. The oblique direction (z+w) nevertheless remains positive.
        let states=&mut rotation["timeline"]["coordinatePath"]["states"];
        states[0]["coordinates"]=json!([-0.6,0.8]);
        states[1]["coordinates"]=json!([0.8,-0.6]);
        let (oblique,observation)=super::super::glb(&rotation,&mut b,&c).unwrap();
        let bounded=&observation["independentRawQuaternionBounds"];
        assert_eq!(bounded["coveredIntervals"],1);
        assert!(bounded["minimumNormalizationNorm"].as_f64().unwrap()>0.12);
        assert!(verify_binary(&rotation,&oblique,&mut b,&c).is_ok());
        assert!(verify_binary(&rotation,&rot_bytes,&mut b,&c).is_err());
        // Exactly opposite endpoint quaternions can describe the same
        // physical orientation, but this source polynomial hits zero.
        rotation["timeline"]["coordinatePath"]["states"][1]["coordinates"]=json!([0.6,-0.8]);
        assert!(lower(&rotation,&mut b,&c).is_err());

        assert!(verify_binary(&mesh,&encoded,&mut b,&c).is_ok());
        let mut misplaced=mesh.clone();
        misplaced["joints"][0]["translation"][1]=json!(5.);
        assert!(verify_binary(&misplaced,&encoded,&mut b,&c).is_err());
        let mut rebound=mesh.clone();
        rebound["inverse_bind_matrices"][0][0][0]=json!(2.);
        assert!(verify_binary(&rebound,&encoded,&mut b,&c).is_err());
        let mut static_context=mesh.clone();
        static_context["components"][0]["vertices"][0][2]=json!(0.125);
        assert!(verify_binary(&static_context,&encoded,&mut b,&c).is_err());

        // Same endpoint keys, different interior curve.
        let mut wrong=mesh.clone();
        wrong["timeline"]["coordinatePath"]["states"][0]["velocity"][0]=json!(0.);
        wrong["timeline"]["coordinatePath"]["states"][1]["velocity"][0]=json!(0.);
        assert!(verify_binary(&wrong,&encoded,&mut b,&c).is_err());
        let mut fractional=mesh.clone();
        let third=json!({"numerator":1,"denominator":3});
        fractional["timeline"]["times"][1]=third.clone();
        fractional["timeline"]["duration"]=third.clone();
        fractional["timeline"]["coordinatePath"]["segments"][0]["sourceClock"]["end"]=third;
        fractional["timeline"]["coordinatePath"]["segments"][0]["dt"]=json!(1./3.);
        let fractional_bytes=super::super::glb(&fractional,&mut b,&c).unwrap().0;
        assert!(verify_binary(&fractional,&fractional_bytes,&mut b,&c).is_ok());
        let clock=clock_observation(&fractional,&mut b,&c).unwrap();
        assert!(clock["maximumKeyDisplacementSecondsFromNativeNumericClock"].as_f64().unwrap()>0.);

        mesh["timeline"]["coordinatePath"]["bindings"][0]["kind"]=json!("component");
        assert!(lower(&mesh,&mut b,&c).is_err());
        // Optional representation cannot conceal a malformed native binding.
        let error=super::super::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media",
            "optionalMechanicalExport":true}),&json!({"media":mesh}),&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("missing driven surface component"));

    }
}

// Derive each normal independently from original oriented source incidence
// and actual world coordinates. The renderer works in f32; use the same
// admitted display positions but a separate f64 accumulation/check path.
fn verify_key_normal_field(part:&Value,indices:&[[usize;3]],coordinates:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Vec<[f64;3]>>{
    let mut surface=Vec::new();surface.try_reserve_exact(indices.len())?;
    for index in indices{
        b.charge(16,c)?;
        let mut point=[0.;3];
        for k in 0..3{
            let value=number(coordinates.get(index[k]).ok_or("E_SHAPE: independent world normal vertices")?)? as f32;
            if !value.is_finite(){return Err(unsupported("nonfinite projected normal geometry"));}
            point[k]=f64::from(value);
        }
        surface.push(point);
    }
    let mut normal=vec![[0.0f64;3];indices.len()];
    for triangle in row(&part["triangles"])?{
        b.charge(96,c)?;
        let triangle=row(triangle)?;
        if triangle.len()!=3{return Err("E_TYPE: actual source normal face extent".into());}
        let mut origin=[0usize;3];
        for k in 0..3{origin[k]=index(&triangle[k])?;if origin[k]>=surface.len(){
            return Err("E_SHAPE: actual source normal incidence".into());}}
        let [a,z,q]=origin.map(|i|surface[i]);
        let ab:[f64;3]=std::array::from_fn(|k|z[k]-a[k]);
        let ac:[f64;3]=std::array::from_fn(|k|q[k]-a[k]);
        let area=[ab[1]*ac[2]-ab[2]*ac[1],ab[2]*ac[0]-ab[0]*ac[2],ab[0]*ac[1]-ab[1]*ac[0]];
        for vertex in origin{for axis in 0..3{normal[vertex][axis]+=area[axis];}}
    }
    for value in &mut normal{
        b.charge(16,c)?;
        let squared=value.iter().map(|n|n*n).sum::<f64>();
        if !squared.is_finite()||squared<=1e-20{return Err(unsupported("independent shading normal not identifiable at an exported surface key"));}
        let length=squared.sqrt();for n in value{*n/=length;}
    }
    Ok(normal)
}

fn reference_normal_rate(part:&Value,indices:&[[usize;3]],coordinates:&[Value],velocity:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Vec<[f64;3]>>{
    let collect=|values:&[Value],b:&mut Budget|->Result<Vec<[f64;3]>>{
        let mut output=Vec::new();output.try_reserve_exact(indices.len())?;
        for bind in indices{
            b.charge(8,c)?;
            let read=|axis:usize|->Result<f64>{
                let value=number(values.get(bind[axis]).ok_or("E_SHAPE: actual world normal-rate coordinate")?)? as f32;
                if value.is_finite(){Ok(f64::from(value))}else{Err("E_EXPORT: unrepresentable source normal-rate coordinate".into())}
            };
            output.push([read(0)?,read(1)?,read(2)?]);
        }
        Ok(output)
    };
    let p=collect(coordinates,b)?;let v=collect(velocity,b)?;
    let mut totals=vec![[[0.;3];2];indices.len()];
    let difference=|z:[f64;3],a:[f64;3]|std::array::from_fn::<_,3,_>(|k|z[k]-a[k]);
    for value in row(&part["triangles"])?{
        b.charge(128,c)?;
        let face=row(value)?;
        if face.len()!=3{return Err("E_SHAPE: world normal-rate triangle".into());}
        let [a,z,q]=[index(&face[0])?,index(&face[1])?,index(&face[2])?];
        if [a,z,q].into_iter().any(|i|i>=indices.len()){return Err("E_EXPORT: actual normal-rate triangle index".into());}
        let e=difference(p[z],p[a]);let f=difference(p[q],p[a]);
        let ed=difference(v[z],v[a]);let fd=difference(v[q],v[a]);
        for id in [a,z,q]{
            for axis in 0..3{
                let i=(axis+1)%3;let j=(axis+2)%3;
                totals[id][0][axis]+=e[i]*f[j]-e[j]*f[i];
                totals[id][1][axis]+=(ed[i]*f[j]+e[i]*fd[j])-(ed[j]*f[i]+e[j]*fd[i]);
            }
        }
    }
    let mut result=Vec::with_capacity(indices.len());
    for [area,rate] in totals{
        b.charge(32,c)?;
        let magnitude=area[0].hypot(area[1]).hypot(area[2]);
        if !magnitude.is_finite()||magnitude<=0.{return Err(unsupported("native normal derivative is unresolved at a retained key"));}
        let n=area.map(|x|x/magnitude);
        let projection=(0..3).map(|k|rate[k]*n[k]).sum::<f64>();
        result.push(std::array::from_fn(|k|(rate[k]-n[k]*projection)/magnitude));
    }
    Ok(result)
}

// A material split is not a split of native vertex, skin, or morph
// authority. Inspect every actual oriented index stream and equality of the
// independently decoded conventional accessors before using one common
// vertex-domain reader for the continuous world-surface proof.
fn world_partition<'a>(mesh:gltf::Mesh<'a>,part:&Value,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(gltf::mesh::Primitive<'a>,usize)>{
    use std::collections::BTreeMap;
    let faces=row(&part["triangles"])?;
    if faces.is_empty(){return Err("E_EXPORT: actual driven surface is empty".into());}
    let assignments=if part["faceMaterials"].is_null(){None}else{
        Some(part["faceMaterials"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_EXPORT: exact driven surface material incidence")?)
    };
    let material=|value:&Value|if value.is_null(){Ok(None)}else{index(value).map(Some)};
    let baseline=b.live_bytes;
    let result=(||->Result<(gltf::mesh::Primitive<'a>,usize)>{
        b.reserve(u64::try_from(byte_extent(&[faces.len(),192])?)?)?;
        let mut expected=BTreeMap::<Option<usize>,Vec<&Value>>::new();
        for (face,value) in faces.iter().enumerate(){
            b.charge(8,c)?;
            expected.entry(material(assignments.map_or(&part["material"],|v|&v[face]))?).or_default().push(value);
        }
        let mut primitives=mesh.primitives();
        let canonical=primitives.next().ok_or("E_EXPORT: missing decoded surface primitive")?;
        let attributes=|primitive:&gltf::mesh::Primitive<'_>,b:&mut Budget|->Result<Vec<(String,usize)>>{
            let mut rows=Vec::new();
            for (semantic,accessor) in primitive.attributes(){
                b.charge(8,c)?;b.reserve(128)?;rows.push((format!("{semantic:?}"),accessor.index()));
            }
            rows.sort_unstable();Ok(rows)
        };
        let targets=|primitive:&gltf::mesh::Primitive<'_>,b:&mut Budget|->Result<Vec<[Option<usize>;3]>>{
            let mut rows=Vec::new();
            for target in primitive.morph_targets(){
                b.charge(8,c)?;b.reserve(128)?;
                rows.push([target.positions().map(|v|v.index()),target.normals().map(|v|v.index()),target.tangents().map(|v|v.index())]);
            }
            Ok(rows)
        };
        let actual_attributes=attributes(&canonical,b)?;
        let actual_targets=targets(&canonical,b)?;
        let mut count=0usize;
        for primitive in mesh.primitives(){
            b.charge(8,c)?;
            if primitive.mode()!=gltf::mesh::Mode::Triangles{
                return Err("E_EXPORT: driven material primitive changes triangle topology".into());
            }
            let saved=b.live_bytes;
            let fields=attributes(&primitive,b)?;let morphs=targets(&primitive,b)?;
            if fields!=actual_attributes||morphs!=actual_targets{
                return Err("E_EXPORT: material partition changes the driven vertex or morph domain".into());
            }
            drop(fields);drop(morphs);b.live_bytes=saved;
            let wanted=expected.remove(&primitive.material().index()).ok_or("E_EXPORT: duplicate or unexpected driven material assignment")?;
            let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
            let mut decoded=reader.read_indices().ok_or("E_EXPORT: final world surface indexed topology")?.into_u32();
            for face in wanted{for corner in row(face)?{
                b.charge(1,c)?;
                if decoded.next().map(u64::from)!=corner.as_u64(){return Err("E_EXPORT: driven surface oriented indices or material assignment changed".into());}
            }}
            if decoded.next().is_some(){return Err("E_EXPORT: extra driven surface indices".into());}
            count+=1;
        }
        if !expected.is_empty(){return Err("E_EXPORT: actual driven material primitive omitted".into());}
        Ok((canonical,count))
    })();
    b.live_bytes=baseline;result
}

fn native_f32<const N:usize>(source:&Value)->Result<[f32;N]>{
    let values=row(source)?;
    if values.len()!=N{return Err("E_EXPORT: exact conventional numerical attribute extent".into());}
    let mut result=[0.;N];
    for (i,value) in values.iter().enumerate(){
        let x=number(value)? as f32;
        if !x.is_finite(){return Err("E_EXPORT: native numerical attribute exceeds the conventional domain".into());}
        result[i]=x;
    }
    Ok(result)
}
fn native_inverse_bind_columns(matrix:&Value,convention:&Value)->Result<[[f32;4];4]>{
    let m=row(matrix)?;
    if m.len()!=4{return Err("E_EXPORT: retained native inverse bind needs four vectors".into());}
    let mut values=[[0.;4];4];
    for (i,column_or_row) in m.iter().enumerate(){values[i]=native_f32::<4>(column_or_row)?;}
    if convention=="column-major"{Ok(values)}
    else if convention.is_null()||convention=="row-major"{
        Ok(std::array::from_fn(|column|std::array::from_fn(|i|values[i][column])))
    }else{Err("E_EXPORT: unknown native inverse-bind matrix convention".into())}
}

fn joint_rest_rotation_matches(joint:&Value,decoded:[f32;4])->Result<bool>{
    if let Some(rotation)=joint.get("rotation").filter(|v|!v.is_null()){
        return Ok(decoded==native_f32::<4>(rotation)?);
    }
    let Some(angle)=joint.get("angle").filter(|v|!v.is_null()) else{
        return Ok(decoded==[0.,0.,0.,1.]);
    };
    let angle=number(angle)?;
    let axis=native_f32::<3>(&joint["axis"])?;
    let axis_len=(axis.iter().map(|value|value*value).sum::<f32>()).sqrt();
    if !(angle as f32).is_finite()||!axis_len.is_finite()||axis_len<1e-12{
        return Err("E_EXPORT: invalid retained native axis-angle rest orientation".into());
    }
    if let Some(limits)=joint["limits"].as_array(){
        if limits.len()!=2||angle<number(&limits[0])?||angle>number(&limits[1])?{
            return Err("E_EXPORT: native axis-angle rest state violates its retained envelope".into());
        }
    }
    // Compute the authored rotation independently at the renderer's native
    // f32 angle/axis precision. Accept only arithmetic roundoff, not a
    // different rest pose or a materially non-unit decoded quaternion.
    let half=f64::from(angle as f32)*0.5;
    let norm=axis.iter().map(|v|f64::from(*v).powi(2)).sum::<f64>().sqrt();
    let expected=[f64::from(axis[0])*half.sin()/norm,f64::from(axis[1])*half.sin()/norm,
        f64::from(axis[2])*half.sin()/norm,half.cos()];
    if decoded.iter().any(|v|!v.is_finite()){return Ok(false);}
    let error=|sign:f64|decoded.iter().zip(expected).map(|(x,y)|(f64::from(*x)-sign*y).powi(2))
        .sum::<f64>().sqrt();
    Ok(error(1.).min(error(-1.))<=8.*f64::from(f32::EPSILON))
}

fn verify_bound_skin(source:&Value,document:&gltf::Document,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let joints=if source["joints"].is_null(){&[][..]}else{row(&source["joints"])?};
    let first_joint=row(&source["components"])?.len();
    let mut skins=document.skins();
    if joints.is_empty(){
        if skins.next().is_some(){return Err("E_EXPORT: unbound native scene gained a skin".into());}
        return Ok(());
    }
    let skin=skins.next().ok_or("E_EXPORT: actual authored skin catalog is absent")?;
    if skins.next().is_some(){return Err("E_EXPORT: extra conventional skin authority".into());}
    let mut nodes=skin.joints();
    let reader=skin.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut inverses=reader.read_inverse_bind_matrices().ok_or("E_EXPORT: retained inverse-bind matrix accessor missing")?;
    let expected=row(&source["inverse_bind_matrices"])?;
    if expected.len()!=joints.len(){return Err("E_EXPORT: exact native inverse-bind extent".into());}
    for (i,matrix) in expected.iter().enumerate(){
        b.charge(32,c)?;
        let decoded=nodes.next().ok_or("E_EXPORT: retained joint missing from actual skin palette")?;
        if decoded.index()!=first_joint.checked_add(i).ok_or("E_LIMIT: decoded skin node index")?{
            return Err("E_EXPORT: decoded joint palette order changed".into());
        }
        let columns=native_inverse_bind_columns(matrix,&source["matrixConvention"])?;
        if inverses.next()!=Some(columns){return Err("E_EXPORT: actual decoded inverse-bind data changed".into());}
    }
    if nodes.next().is_some()||inverses.next().is_some(){return Err("E_EXPORT: extra decoded joint influence domain".into());}
    Ok(())
}
fn verify_static_mesh_part(primitive:&gltf::mesh::Primitive<'_>,part:&Value,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut decoded=reader.read_positions().ok_or("E_EXPORT: actual unanimated mesh position accessor absent")?;
    for value in row(&part["vertices"])?{
        b.charge(6,c)?;
        if decoded.next()!=Some(native_f32::<3>(value)?){return Err("E_EXPORT: visible context mesh coordinates changed in the alternate".into());}
    }
    if decoded.next().is_some(){return Err("E_EXPORT: extra visible context mesh vertices".into());}
    if let Some(expected)=part["normals"].as_array().filter(|v|!v.is_empty()){
        let mut normals=reader.read_normals().ok_or("E_EXPORT: authored static mesh normal accessor absent")?;
        for normal in expected{
            b.charge(6,c)?;
            if normals.next()!=Some(native_f32::<3>(normal)?){return Err("E_EXPORT: authored visible context normals changed".into());}
        }
        if normals.next().is_some(){return Err("E_EXPORT: extra static mesh normals".into());}
    }
    Ok(())
}

fn verify_context_skin(primitive:&gltf::mesh::Primitive<'_>,part:&Value,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=row(&part["vertices"])?.len();
    let ids=part["joint_indices"].as_array().filter(|v|!v.is_empty());
    let weights=part["weights"].as_array().filter(|v|!v.is_empty());
    let rows=match (ids,weights){
        (None,None)=>None,
        (Some(ids),Some(weights))if ids.len()==n&&weights.len()==n=>Some((ids,weights)),
        _=>return Err("E_EXPORT: exact context skin influence incidence".into()),
    };
    let mut expected_sets=0usize;
    if let Some((ids,weights))=rows{
        for (i,w) in ids.iter().zip(weights){
            b.charge(4,c)?;
            if row(i)?.is_empty()||row(i)?.len()!=row(w)?.len(){return Err("E_EXPORT: actual context skin influence pairing".into());}
            expected_sets=expected_sets.max(row(i)?.len().div_ceil(4));
        }
    }
    let mut actual_joints=0usize;let mut actual_weights=0usize;
    for (semantic,_) in primitive.attributes(){
        match semantic{
            gltf::Semantic::Joints(i) if usize::try_from(i)?<expected_sets=>actual_joints+=1,
            gltf::Semantic::Weights(i) if usize::try_from(i)?<expected_sets=>actual_weights+=1,
            gltf::Semantic::Joints(_)|gltf::Semantic::Weights(_)=>return Err("E_EXPORT: unexpected context skin attribute set".into()),
            _=>{},
        }
    }
    if actual_joints!=expected_sets||actual_weights!=expected_sets{return Err("E_EXPORT: missing context skin attribute set".into());}
    if let Some((ids,weights))=rows{
        let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
        for set in 0..expected_sets{
            let mut actual_ids=reader.read_joints(u32::try_from(set)?).ok_or("E_EXPORT: complete context skin joint accessor")?.into_u16();
            let mut actual_weights=reader.read_weights(u32::try_from(set)?).ok_or("E_EXPORT: complete context skin weight accessor")?.into_f32();
            for (joints,weights) in ids.iter().zip(weights){
                b.charge(16,c)?;
                let joints=row(joints)?;let weights=row(weights)?;
                let mut expected_ids=[0u16;4];let mut expected_weights=[0f32;4];
                for column in 0..4{
                    let i=set*4+column;
                    if let Some(joint)=joints.get(i){
                        expected_ids[column]=u16::try_from(index(joint)?)?;
                        expected_weights[column]=number(&weights[i])? as f32;
                    }
                }
                if actual_ids.next()!=Some(expected_ids)||actual_weights.next()!=Some(expected_weights){
                    return Err("E_EXPORT: actual context mesh skin influences changed".into());
                }
            }
            if actual_ids.next().is_some()||actual_weights.next().is_some(){return Err("E_EXPORT: excess context mesh influence rows".into());}
        }
    }
    Ok(())
}

fn verify_active_attributes(primitive:&gltf::mesh::Primitive<'_>,part:&Value,binary:&[u8],driven:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    use std::collections::{BTreeMap,BTreeSet};
    let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut uv=BTreeMap::<u32,&Value>::new();let mut colors=BTreeMap::<u32,&Value>::new();
    if part["texcoords"].is_object()&&part["uvSets"].is_object()&&part["texcoords"]!=part["uvSets"]{
        return Err("E_EXPORT: conflicting native UV set aliases".into());
    }
    if let Some(sets)=part["texcoords"].as_object().or_else(||part["uvSets"].as_object()){
        for(key,value)in sets{b.charge(4,c)?;b.reserve(96)?;uv.insert(key.parse::<u32>()?,value);}
    }
    if !part["uv"].is_null()&&part["uv"].as_array().is_some_and(|v|!v.is_empty()){
        b.reserve(96)?;uv.entry(0).or_insert(&part["uv"]);
    }
    if let Some(sets)=part["colors"].as_object(){
        for(key,value)in sets{b.charge(4,c)?;b.reserve(96)?;colors.insert(key.parse::<u32>()?,value);}
    }else if part["colors"].is_array(){b.reserve(96)?;colors.insert(0,&part["colors"]);}
    let mut seen_uv=BTreeSet::new();let mut seen_colors=BTreeSet::new();
    let mut tangents=false;
    for(semantic,_) in primitive.attributes(){
        match semantic{
            gltf::Semantic::TexCoords(i)=>{b.reserve(64)?;seen_uv.insert(i);},
            gltf::Semantic::Colors(i)=>{b.reserve(64)?;seen_colors.insert(i);},
            gltf::Semantic::Tangents=>{tangents=true;},
            _=>{},
        }
    }
    if !seen_uv.iter().copied().eq(uv.keys().copied())||!seen_colors.iter().copied().eq(colors.keys().copied()){
        return Err("E_EXPORT: actual animated surface UV/color attribute universe changed".into());
    }
    for (set,values) in uv{
        let mut observed=reader.read_tex_coords(set).ok_or("E_EXPORT: missing actual UV attribute accessor")?.into_f32();
        for row in row(values)?{
            b.charge(8,c)?;
            if observed.next()!=Some(native_f32::<2>(row)?){return Err("E_EXPORT: decoded retained animated UV coordinate changed".into());}
        }
        if observed.next().is_some(){return Err("E_EXPORT: unexpected decoded animated UV rows".into());}
    }
    for (set,values) in colors{
        let mut observed=reader.read_colors(set).ok_or("E_EXPORT: missing actual color attribute accessor")?.into_rgba_f32();
        for row in row(values)?{
            b.charge(8,c)?;
            if observed.next()!=Some(native_f32::<4>(row)?){return Err("E_EXPORT: decoded retained animated vertex color changed".into());}
        }
        if observed.next().is_some(){return Err("E_EXPORT: unexpected decoded animated color rows".into());}
    }
    let authored=part["tangents"].as_array().filter(|v|!v.is_empty()&&!driven);
    if tangents!=authored.is_some(){return Err("E_EXPORT: decoded tangent authority differs from the native posed mode".into());}
    if let Some(authored)=authored{
        let mut observed=reader.read_tangents().ok_or("E_EXPORT: actual context tangent accessor")?;
        for value in authored{b.charge(8,c)?;
            if observed.next()!=Some(native_f32::<4>(value)?){return Err("E_EXPORT: decoded retained context tangents changed".into());}
        }
        if observed.next().is_some(){return Err("E_EXPORT: unexpected decoded context tangent rows".into());}
    }
    Ok(())
}

fn observe_material_payloads(source:&Value,document:&gltf::Document,bytes:&[u8],binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use sha2::{Digest,Sha256};
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        let header=bytes.get(12..20).filter(|head| &head[4..8]==b"JSON").ok_or("E_EXPORT: actual conventional material JSON section")?;
        let size=usize::try_from(u32::from_le_bytes(header[..4].try_into()?))?;
        let end=20usize.checked_add(size).ok_or("E_LIMIT: decoded appearance JSON extent")?;
        let json_bytes=bytes.get(20..end).ok_or("E_EXPORT: truncated decoded material JSON section")?;
        b.reserve(u64::try_from(size)?.checked_mul(96).ok_or("E_LIMIT: decoded appearance JSON tree")?)?;
        b.charge(u64::try_from(size)?,c)?;
        let document_json:Value=serde_json::from_slice(json_bytes)?;
        let inherited=source["sourceGltf"]["images"].as_array().map_or(0,Vec::len);
        let mut images=Vec::new();
        for image in document.images(){
            b.reserve(512)?;b.charge(32,c)?;
            let gltf::image::Source::View{view,mime_type}=image.source()else{
                return Err("E_EXPORT: actual animated texture requires portable embedded material bytes".into());};
            if view.buffer().index()!=0{return Err("E_EXPORT: unexpectedly external decoded texture buffer".into());}
            let start=view.offset();let end=start.checked_add(view.length()).ok_or("E_LIMIT: actual animated texture extent")?;
            let payload=binary.get(start..end).ok_or("E_EXPORT: an animated texture is outside the actual binary buffer")?;
            let mut sha=Sha256::new();
            for chunk in payload.chunks(65536){b.charge(u64::try_from(chunk.len())?,c)?;sha.update(chunk);}
            let mut record=json!({"index":image.index(),"mime":mime_type,"sha256":format!("{:x}",sha.finalize()),"state":"materialized"});
            if image.index()>=inherited{
                b.reserve(u64::try_from(payload.len())?.checked_mul(48).ok_or("E_LIMIT: actual native texture payload projection")?)?;
                record["bytes"]=json!({"nativeBytes":payload});
            }
            images.push(record);
        }
        let decoded=json!({"document":document_json,"images":images});
        let actual_uv=|material:usize,set:u32,b:&mut Budget,c:&AtomicBool|->Result<()>{
            for mesh in document.meshes(){for primitive in mesh.primitives(){
                b.charge(32,c)?;
                if primitive.material().index()!=Some(material){continue;}
                let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
                let positions=reader.read_positions().ok_or("E_EXPORT: material-bound GLB positions")?.len();
                let uv=reader.read_tex_coords(set).ok_or("E_EXPORT: actual bound texture has no decoded UV accessor")?.into_f32();
                if uv.len()!=positions{return Err("E_EXPORT: full decoded material UV accessor coverage".into());}
                for p in uv{b.charge(8,c)?;
                    if p.iter().any(|v|!v.is_finite()){return Err("E_EXPORT: finite actual decoded material UV coordinates".into());}
                }
            }}
            Ok(())
        };
        crate::owned_surface::verify_export_materials_with_uv(source,&decoded,&actual_uv,b,c)
    })();
    b.live_bytes=baseline;
    if let Ok(result)=&result{b.reserve(crate::native_program::value_bytes(result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}

fn active_geometry(source:&Value,document:&gltf::Document,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<std::collections::BTreeSet<usize>>{
    active_geometry_domain(source,document,binary,false,b,c)
}
fn ordinary_node_transform(part:&Value,node:&gltf::Node<'_>,direct:bool)->Result<bool>{
    let rest=crate::scene_asset::component_pose::Trs::rest(part)?;
    let raw=node.transform();
    if rest.is_some()||direct{
        let expected=rest.unwrap_or_default();
        let gltf::scene::Transform::Decomposed{translation,rotation,scale}=raw else{return Ok(false);};
        return Ok(translation==expected.translation&&rotation==expected.rotation&&scale==expected.scale);
    }
    if let Some(matrix)=part.get("transform").filter(|v|!v.is_null()){
        let entries=row(matrix)?;
        if entries.len()!=4{return Err("E_SHAPE: actual ordinary component matrix rows".into());}
        let parsed=[native_f32::<4>(&entries[0])?,native_f32::<4>(&entries[1])?,
            native_f32::<4>(&entries[2])?,native_f32::<4>(&entries[3])?];
        let expected=if part["matrixConvention"]=="column-major"{parsed}
            else{std::array::from_fn(|i|std::array::from_fn(|j|parsed[j][i]))};
        return Ok(matches!(raw,gltf::scene::Transform::Matrix{matrix}if matrix==expected));
    }
    Ok(raw.matrix()==[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]])
}
fn active_geometry_domain(source:&Value,document:&gltf::Document,binary:&[u8],ordinary_morphs:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<std::collections::BTreeSet<usize>>{
    use std::collections::{BTreeMap,BTreeSet};
    let components=row(&source["components"])?;
    let joints=if source["joints"].is_null(){&[][..]}else{row(&source["joints"])?};
    let size=components.len().checked_add(joints.len()).ok_or("E_LIMIT: decoded active scene extent")?;
    let count=document.nodes().count();
    if document.meshes().count()!=components.len()||count!=size{
        return Err("E_EXPORT: active alternate changes component or joint node universe".into());
    }
    b.reserve(u64::try_from(byte_extent(&[size,512])?)?)?;
    let mut parts=BTreeMap::new();let mut rig=BTreeMap::new();let mut joint_ordinals=BTreeMap::new();
    let graph=if ordinary_morphs&&components.iter().any(|part|!part["parentComponent"].is_null()){
        b.reserve(u64::try_from(byte_extent(&[components.len(),416])?)?)?;
        crate::scene_asset::component_pose::Hierarchy::read(&components.iter().collect::<Vec<_>>(),|n|b.charge(n,c))?
    }else{None};
    for (i,component) in components.iter().enumerate(){
        b.charge(1,c)?;let id=component["id"].as_str().ok_or("E_EXPORT: stable native component name")?;
        if parts.insert(id,(i,component)).is_some(){return Err("E_EXPORT: ambiguous native component name".into());}
    }
    for (i,joint) in joints.iter().enumerate(){
        b.charge(64,c)?;
        let id=joint["id"].as_str().filter(|id|!id.is_empty()).ok_or("E_EXPORT: stable native joint name")?;
        if joint_ordinals.insert(id,i).is_some()||rig.insert(id,(i,joint)).is_some(){
            return Err("E_EXPORT: ambiguous native joint name".into());
        }
    }
    let path=&source["timeline"]["coordinatePath"];
    let bindings=if path.is_null(){&[][..]}else{row(&path["bindings"])?};
    let mut driven=BTreeSet::new();
    for binding in bindings{
        b.charge(1,c)?;
        if binding["kind"]=="component"{
            driven.insert(binding["id"].as_str().ok_or("E_EXPORT: driven native component identity")?);
        }
    }
    let cloth=if ordinary_morphs&&source["timeline"]["cloth"].is_null(){&[][..]}else{row(&source["timeline"]["cloth"])?};
    for field in cloth{
        b.charge(1,c)?;
        driven.insert(field["component"].as_str().ok_or("E_EXPORT: independently driven native surface identity")?);
    }
    let mut direct=BTreeSet::new();
    if ordinary_morphs{
        for channel in source["timeline"]["channels"].as_array().into_iter().flatten(){
            b.charge(48,c)?;
            if crate::scene_asset::component_pose::direct_channel(channel){
                b.reserve(96)?;
                direct.insert(channel["target"]["id"].as_str().ok_or("E_BINDING: active ordinary component node")?);
            }
        }
    }
    let mut carries_objects=vec![false;components.len()];
    if let Some(graph)=&graph{for parent in graph.parents.iter().flatten(){b.charge(1,c)?;carries_objects[*parent]=true;}}
    let scene=document.default_scene().ok_or("E_EXPORT: actual decoded alternate has no active scene")?;
    let mut pending=Vec::new();pending.try_reserve_exact(size)?;
    for node in scene.nodes(){pending.push((node,None));}
    let mut seen=BTreeSet::new();let mut seen_mesh=BTreeSet::new();
    while let Some((node,parent))=pending.pop(){
        b.charge(16,c)?;
        if !seen.insert(node.index()){return Err("E_EXPORT: repeated active scene node or cycle".into());}
        let id=node.name().ok_or("E_EXPORT: actual active node identity")?;
        if let Some(mesh)=node.mesh(){
            let (i,part)=parts.remove(id).ok_or("E_EXPORT: unexpected active geometry component")?;
            let parent_expected=graph.as_ref().and_then(|graph|graph.parents[i]);
            let rest_matched=if ordinary_morphs{ordinary_node_transform(part,&node,direct.contains(id))?}
                else{node.transform().matrix()==[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]};
            if !seen_mesh.insert(mesh.index())||mesh.name()!=Some(id)||parent!=parent_expected||graph.is_some()&&node.index()!=i||!rest_matched{
                return Err("E_EXPORT: actual animated component was reparented, moved or duplicated".into());
            }
            let skinned=!driven.contains(id)&&part["weights"].as_array().is_some_and(|rows|!rows.is_empty());
            if (parent_expected.is_some()||carries_objects[i])
                && (skinned||driven.contains(id)){
                return Err("E_CONFLICT: decoded parented object overlaps a skin or solved world surface".into());
            }
            if direct.contains(id)&&(skinned||driven.contains(id)){
                return Err("E_CONFLICT: direct conventional object motion competes with a separately owned skin or final world surface".into());
            }
            if (skinned&&node.skin().is_none_or(|v|v.index()!=0))||(!skinned&&node.skin().is_some()){
                return Err("E_EXPORT: active animated component uses a different skin authority".into());
            }
            if node.weights().is_some(){
                return Err("E_EXPORT: node-level morph overrides would change the actual initial presentation".into());
            }
            if !ordinary_morphs&&!driven.contains(id)&&(mesh.weights().is_some()||mesh.primitives().any(|primitive|primitive.morph_targets().next().is_some())){
                return Err("E_EXPORT: unchanged context mesh gained an actual morph authority".into());
            }
            // Driven components already go through this observer with their
            // actual channel. Ordinary visible context geometry also gets its
            // complete independently decoded material/index incidence.
            if !driven.contains(id){
                let (primitive,_)=world_partition(mesh.clone(),part,binary,b,c)?;
                if ordinary_morphs{verify_ordinary_morph_basis(&mesh,&primitive,part,binary,b,c)?;}
                verify_static_mesh_part(&primitive,part,binary,b,c)?;
                verify_active_attributes(&primitive,part,binary,false,b,c)?;
                verify_context_skin(&primitive,part,binary,b,c)?;
            }
        }else{
            let (i,joint)=rig.remove(id).ok_or("E_EXPORT: unexpected active joint node")?;
            let first=components.len();
            if node.index()!=first.checked_add(i).ok_or("E_LIMIT: decoded joint position")?||node.skin().is_some(){
                return Err("E_EXPORT: unexpected skin-bearing or relocated joint node".into());
            }
            let expected_parent=if joint["parent"].is_null(){None}else{
                let ordinal=if let Some(name)=joint["parent"].as_str(){
                    *joint_ordinals.get(name).ok_or("E_EXPORT: unresolved stable native parent identity")?
                }else{index(&joint["parent"])?};
                if ordinal>=joints.len()||ordinal==i{return Err("E_EXPORT: invalid native joint parent incidence".into());}
                Some(first.checked_add(ordinal).ok_or("E_LIMIT: decoded native parent index")?)
            };
            if parent!=expected_parent{return Err("E_EXPORT: actual animated joint parent hierarchy changed".into());}
            let gltf::scene::Transform::Decomposed{translation,rotation,scale}=node.transform() else{
                return Err("E_EXPORT: actual joint must preserve editable local TRS without an extra matrix".into());
            };
            let authored_translation=if joint["translation"].is_null(){[0.;3]}else{native_f32::<3>(&joint["translation"])?};
            let authored_scale=if joint["scale"].is_null(){[1.;3]}else{native_f32::<3>(&joint["scale"])?};
            if translation!=authored_translation||scale!=authored_scale||!joint_rest_rotation_matches(joint,rotation)?{
                return Err("E_EXPORT: actual decoded rest joint transforms changed".into());
            }
        }
        for child in node.children(){
            b.charge(1,c)?;
            if pending.len()>=size{return Err("E_EXPORT: actual active scene edge universe".into());}
            pending.push((child,Some(node.index())));
        }
    }
    if seen.len()!=count||!parts.is_empty()||!rig.is_empty(){
        return Err("E_EXPORT: active animated scene omitted a native component or joint".into());
    }
    verify_bound_skin(source,document,binary,b,c)?;
    Ok(seen)
}

fn verify_world_surface(
    source:&Value,authored:Option<&Value>,channel:gltf::animation::Channel<'_>,binary:&[u8],
    used:&mut std::collections::BTreeSet<usize>,b:&mut Budget,c:&AtomicBool,
)->Result<Value>{
    use gltf::animation::{Interpolation,util::ReadOutputs};
    let node=channel.target().node();
    let id=node.name().ok_or("E_EXPORT: decoded world-surface component identity")?;
    let mesh=node.mesh().ok_or("E_EXPORT: driven world surface needs a decoded mesh instance")?;
    if node.skin().is_some()||node.transform().matrix()!=[
        [1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]{
        return Err("E_EXPORT: final world surface cannot be transformed or skinned twice".into());
    }
    let timeline=&source["timeline"];let track=&timeline["coordinatePath"];
    let cubic=authored.map_or(track["interpolation"]=="cubic-hermite",|row|row["interpolation"]=="CUBICSPLINE");
    let stepped=authored.is_some_and(|track|track["interpolation"]=="STEP");
    let interpolation=if stepped{Interpolation::Step}else if cubic{Interpolation::CubicSpline}else{Interpolation::Linear};
    if channel.sampler().interpolation()!=interpolation{
        return Err("E_EXPORT: decoded world-surface interpolation changed".into());
    }
    let mut parts=row(&source["components"])?.iter().filter(|part|part["id"]==id);
    let part=parts.next().ok_or("E_EXPORT: decoded driven component is not retained")?;
    if parts.next().is_some(){return Err("E_EXPORT: ambiguous decoded driven surface identity".into());}
    let vertices=row(&part["vertices"])?.len();
    let indices=if authored.is_some(){
        b.reserve(u64::try_from(byte_extent(&[vertices,64])?)?)?;
        let mut indices=Vec::new();indices.try_reserve_exact(vertices)?;
        for i in 0..vertices{
            b.charge(8,c)?;
            let base=i.checked_mul(3).ok_or("E_LIMIT: authored world coordinates")?;
            indices.push([base,base+1,base+2]);
        }
        indices
    }else{
        let indices=surface_indices(row(&track["bindings"])?,id,vertices,b,c)?;
        for coordinate in indices.iter().flatten(){b.charge(1,c)?;if !used.insert(*coordinate){
            return Err("E_EXPORT: world surface coordinate is covered by more than one decoded channel".into());}}
        indices
    };
    let keys=row(&timeline["times"])?;
    let states=if let Some(authored)=authored{row(&authored["positions"])?}else{row(&track["states"])?};
    let animation=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    b.reserve(u64::try_from(byte_extent(&[keys.len(),4])?)?)?;
    let mut decoded=animation.read_inputs().ok_or("E_EXPORT: driven surface clock")?;
    let mut times=Vec::new();times.try_reserve_exact(keys.len())?;
    let limit=authored.map(authored_clock_limit).transpose()?.flatten();
    let mut verified_clock_drift=0f64;
    for key in keys{
        b.charge(8,c)?;
        let time=decoded.next().ok_or("E_EXPORT: missing decoded surface key")?;
        if times.last().is_some_and(|prior|*prior>=time){return Err("E_EXPORT: actual decoded surface keys must stay strictly ordered".into());}
        if authored.is_some(){
            verified_clock_drift=verified_clock_drift.max(surface_clock_key(key,time,limit,b,c)?);
        }else if time!=seconds(key)? as f32{
            return Err("E_EXPORT: decoded mechanical world-surface clock changed".into());
        }
        times.push(time);
    }
    if decoded.next().is_some(){return Err("E_EXPORT: extra decoded surface key".into());}
    let Some(ReadOutputs::MorphTargetWeights(weights))=animation.read_outputs()else{return Err("E_EXPORT: actual decoded surface morph weights".into());};
    let mut weights=weights.into_f32();
    if states.len()!=keys.len(){return Err("E_EXPORT: retained world-surface clock extent".into());}
    let splits=if let Some(source)=authored.filter(|_|cubic){
        authored_rate_splits(source,keys.len(),vertices,b,c)?
    }else{surface_rate_splits(states,&indices,cubic,b,c)?};
    let core_basis=keys.len().checked_mul(if cubic{2}else{1}).ok_or("E_LIMIT: decoded surface basis extent")?;
    let split_count=splits.iter().flatten().count();
    let basis_count=core_basis.checked_add(split_count).ok_or("E_LIMIT: decoded outgoing basis extent")?;
    for frame in 0..keys.len(){for slot in 0..(if cubic{3}else{1}){
        b.charge(u64::try_from(basis_count)?,c)?;
        let derivative=cubic&&slot!=1;
        let identity=match (derivative,slot,splits[frame]){
            (true,2,Some(extra))=>core_basis+extra,
            (true,_,_)=>keys.len()+frame,
            _=>frame,
        };
        let factor=if derivative&&slot==0&&frame>0{segment_scale(keys,&times,frame-1)?.2}
            else if derivative&&slot==2&&frame+1<keys.len(){segment_scale(keys,&times,frame)?.2}else{1.};
        for basis in 0..basis_count{
            if weights.next()!=Some(if identity==basis{factor}else{0.}){
                return Err("E_EXPORT: decoded surface blend does not select the native position and derivative basis".into());
            }
        }
    }}
    let rest=mesh.weights().filter(|weights|weights.len()==basis_count).ok_or("E_EXPORT: decoded native initial morph state")?;
    if rest.iter().enumerate().any(|(i,weight)|*weight!=if i==0{1.}else{0.}){
        return Err("E_EXPORT: decoded native initial morph coefficients changed".into());
    }
    if weights.next().is_some(){return Err("E_EXPORT: extra decoded surface morph weight".into());}
    let (primitive,material_partitions)=world_partition(mesh,part,binary,b,c)?;
    verify_active_attributes(&primitive,part,binary,true,b,c)?;
    let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut targets=reader.read_morph_targets();
    let normal_scratch=u64::try_from(byte_extent(&[indices.len(),if split_count>0||authored.is_some(){1536}else{1024}])?)?;
    b.reserve(normal_scratch)?;
    let mut previous_key=Vec::new();let mut previous_rate=Vec::new();
    let mut previous_position=Vec::new();let mut previous_position_rate=Vec::new();
    let mut shading_rates=reader.read_morph_targets().skip(keys.len()).take(if cubic{keys.len()}else{0});
    let mut outgoing_rates=reader.read_morph_targets().skip(core_basis);
    let mut maximum=0f64;let mut bounded=0usize;let mut unresolved=0usize;
    let mut reopened_maximum=0f64;let mut reopened_bounded=0usize;let mut reopened_unresolved=0usize;
    let mut previous_authored=Value::Null;
    for (frame,original) in states.iter().enumerate(){
        let authored_state=if let Some(track)=authored{
            Some(authored_surface_state(original,track,frame,vertices,cubic,b,c)?)
        }else{None};
        let state=authored_state.as_ref().unwrap_or(original);
        let coordinates=row(&state["coordinates"])?;
        let exact_normals=verify_key_normal_field(part,&indices,coordinates,b,c)?;
        let mut base=reader.read_positions().ok_or("E_EXPORT: driven surface base positions")?;
        let mut base_normals=reader.read_normals().ok_or("E_EXPORT: driven surface base normal array")?;
        let (position,normal,tangent)=targets.next().ok_or("E_EXPORT: complete decoded surface morph target")?;
        if tangent.is_some(){return Err("E_EXPORT: unsupported world-space tangent morph".into());}
        let mut moves=position.ok_or("E_EXPORT: decoded driven surface target positions")?;
        let mut shading=normal.ok_or("E_EXPORT: decoded driven surface target normal array")?;
        let mut this_key=Vec::new();this_key.try_reserve_exact(indices.len())?;
        let mut this_position=Vec::new();this_position.try_reserve_exact(indices.len())?;
        use crate::owned_mechanics::interval::Range;
        for (coordinate,desired_normal) in indices.iter().zip(exact_normals){
            b.charge(24,c)?;
            let p=base.next().ok_or("E_EXPORT: short decoded surface vertex array")?;
            let delta=moves.next().ok_or("E_EXPORT: short decoded surface displacement array")?;
            this_position.push(std::array::from_fn(|k|Range::exact(f64::from(p[k])).add(Range::exact(f64::from(delta[k])))));
            let n=base_normals.next().ok_or("E_EXPORT: short base shading array")?;
            let dn=shading.next().ok_or("E_EXPORT: short displaced shading array")?;
            let vector=std::array::from_fn::<_,3,_>(|k|f64::from(n[k])+f64::from(dn[k]));
            let norm=vector.iter().map(|x|x*x).sum::<f64>().sqrt();
            this_key.push(std::array::from_fn(|k|crate::owned_mechanics::interval::Range::exact(f64::from(n[k]))
                .add(crate::owned_mechanics::interval::Range::exact(f64::from(dn[k])))));
            if !norm.is_finite()||norm<0.999||norm>1.001||
                (0..3).any(|axis|(vector[axis]/norm-desired_normal[axis]).abs()>2e-4){
                return Err(unsupported("decoded surface shading key differs from independently derived oriented world geometry"));
            }
            for axis in 0..3{
                let observed=f64::from(p[axis])+f64::from(delta[axis]);
                let desired=number(coordinates.get(coordinate[axis]).ok_or("E_SHAPE: retained surface coordinate state")?)?;
                if !observed.is_finite()||(observed-desired).abs()>1e-5+4e-6*desired.abs(){
                    return Err("E_EXPORT: decoded final world vertex differs from its retained key".into());
                }
            }
        }
        if base.next().is_some()||moves.next().is_some()||base_normals.next().is_some()||shading.next().is_some(){
            return Err("E_EXPORT: extra driven surface vertices or normals".into());}
        let mut this_rate=Vec::new();let mut this_position_rate=Vec::new();
        let mut right=None;
        if cubic{
            let prev=if frame>0{Some(segment_scale(keys,&times,frame-1)?)}else{None};
            let next=if frame+1<keys.len(){Some(segment_scale(keys,&times,frame)?)}else{None};
            let mut observe_rates=|position:Option<gltf::mesh::util::ReadPositions<'_>>,
                normal:Option<gltf::mesh::util::ReadNormals<'_>>,
                has_tangent:bool,field:&str,clocks:[Option<(f64,f64,f32)>;2]|->Result<_>{
                let derivatives=row(&state[field])?;
                let reference=reference_normal_rate(part,&indices,coordinates,derivatives,b,c)?;
                let mut observed_position: gltf::mesh::util::ReadPositions<'_>=position.ok_or("E_EXPORT: actual decoded world position derivative basis")?;
                let mut observed_normal: gltf::mesh::util::ReadNormals<'_>=normal.ok_or("E_EXPORT: actual decoded geometric normal-rate rows")?;
                if has_tangent{return Err("E_EXPORT: unexpected world derivative tangent basis".into());}
                let mut rates=Vec::new();let mut motion=Vec::new();
                rates.try_reserve_exact(indices.len())?;motion.try_reserve_exact(indices.len())?;
                for (coordinate,expected_normal) in indices.iter().zip(reference){
                    b.charge(64,c)?;
                    let vector=observed_normal.next().ok_or("E_EXPORT: short decoded geometric normal rate")?;
                    let velocity=observed_position.next().ok_or("E_EXPORT: short decoded world position rate")?;
                    motion.push(velocity.map(|v|Range::exact(f64::from(v))));
                    rates.push(vector.map(|v|Range::exact(f64::from(v))));
                    for axis in 0..3{
                        let error=(f64::from(vector[axis])-expected_normal[axis]).abs();
                        if !error.is_finite()||error>1e-5+8e-6*expected_normal[axis].abs(){
                            return Err("E_EXPORT: decoded geometric normal derivative does not follow native key geometry".into());
                        }
                        let desired=number(derivatives.get(coordinate[axis]).ok_or("E_SHAPE: retained surface derivative state")?)?;
                        for (source_width,encoded_width,scale) in clocks.into_iter().flatten(){
                            let expected=desired*source_width/3.;
                            let actual=f64::from(velocity[axis])*f64::from(scale)*encoded_width/3.;
                            if !actual.is_finite()||(actual-expected).abs()>1e-5+4e-6*expected.abs(){
                                return Err("E_EXPORT: decoded final world vertex derivative changes its between-key curve".into());
                            }
                        }
                    }
                }
                if observed_normal.next().is_some()||observed_position.next().is_some(){
                    return Err("E_EXPORT: extra actual decoded geometric normal or position rate rows".into());
                }
                Ok((rates,motion))
            };
            let (position,normals,tangent)=shading_rates.next().ok_or("E_EXPORT: actual decoded incoming normal derivative basis")?;
            (this_rate,this_position_rate)=observe_rates(position,normals,tangent.is_some(),"velocity",
                [prev,if splits[frame].is_none(){next}else{None}])?;
            if splits[frame].is_some(){
                let (position,normals,tangent)=outgoing_rates.next().ok_or("E_EXPORT: actual decoded outgoing normal derivative basis")?;
                right=Some(observe_rates(position,normals,tangent.is_some(),"outgoingVelocity",[None,next])?);
            }
        }
        if frame>0&&!stepped{
            let (duration,projected,ratio)=segment_scale(keys,&times,frame-1)?;
            let scaled=crate::owned_mechanics::interval::Range::exact(projected)
                .mul(crate::owned_mechanics::interval::Range::exact(f64::from(ratio)));
            let measured=cubic.then_some((previous_rate.as_slice(),this_rate.as_slice(),scaled));
            let (bound,unresolved_vertices,source_conflicts)=normals::observe(part,&indices,normals::Geometry::Retained{
                start:if authored.is_some(){&previous_authored}else{&states[frame-1]},end:state,duration},&previous_key,&this_key,measured,cubic,b,c)?;
            // Position error per vertex is not an angular error bound: a
            // skinny or very small decoded triangle can fold while all
            // its actual f32 coordinates stay inside the position tolerance.
            let (reopened,unknown,reopened_conflicts)=normals::observe(part,&indices,normals::Geometry::Reopened{
                first:&previous_position,last:&this_position,rates:cubic.then_some((
                    previous_position_rate.as_slice(),this_position_rate.as_slice(),scaled))},
                &previous_key,&this_key,measured,cubic,b,c)?;
            if source_conflicts>0||reopened_conflicts>0{
                return Err(unsupported("independently proved a nonacute or degenerate world-surface normal between retained keys"));
            }
            if let Some(tangent)=reopened{reopened_maximum=reopened_maximum.max(tangent);}
            reopened_bounded=reopened_bounded.checked_add(indices.len()-unknown).ok_or("E_LIMIT: reopened decoded normal coverage count")?;
            reopened_unresolved=reopened_unresolved.checked_add(unknown).ok_or("E_LIMIT: unresolved reopened normal coverage count")?;
            if let Some(tangent)=bound{maximum=maximum.max(tangent);}
            bounded=bounded.checked_add(indices.len()-unresolved_vertices).ok_or("E_LIMIT: decoded normal coverage count")?;
            unresolved=unresolved.checked_add(unresolved_vertices).ok_or("E_LIMIT: unresolved decoded normal coverage count")?;
        }
        if let Some(state)=authored_state{previous_authored=state;}
        previous_key=this_key;previous_position=this_position;
        (previous_rate,previous_position_rate)=right.unwrap_or((this_rate,this_position_rate));
    }
    if outgoing_rates.next().is_some(){return Err("E_EXPORT: extra decoded world-surface pose or derivative target".into());}
    drop((previous_authored,previous_key,previous_rate,previous_position,previous_position_rate));b.release(normal_scratch);
    // Verified weights give the conventional piecewise linear or Hermite
    // basis. Convexity of the equivalent Bernstein segment propagates the
    // decoded endpoint and derivative bounds to all intermediate positions.
    b.reserve(2048)?;
    Ok(json!({"component":id,"boundedVertexSegments":bounded,"unresolvedVertexSegments":unresolved,
        "verifiedMaterialPartitionsWithSharedMorphs":material_partitions,"geometricNormalDerivativesCompared":cubic,
        "independentlyAuthoredSourceTrack":authored.is_some(),"allStepStatesAndExactJumpClocksVerified":stepped,
        "authoredClockReadback":authored.map(|_|json!({"nativeExactRationalsRetained":true,
            "actualAllKeyAndIntervalClockDriftUpperSeconds":verified_clock_drift,
            "exactConventionalClock":verified_clock_drift==0.,"admittedClockDriftSeconds":limit,
            "continuousShapeComparedAtActualAffineSegmentPhase":cubic})),
        "separateOutgoingSurfaceTangentsCompared":split_count,
        "maximumTangentUpperBoundOnBoundedSegments":(bounded>0).then_some(maximum),
        "decodedGeometryBoundedVertexSegments":reopened_bounded,"decodedGeometryUnresolvedVertexSegments":reopened_unresolved,
        "decodedGeometryMaximumTangentUpperBound":(reopened_bounded>0).then_some(reopened_maximum),
        "bothGeometryProofsCoveredAllVertexSegments":unresolved==0&&reopened_unresolved==0&&(stepped||bounded>0||keys.len()==1)}))
}

fn verify_ordinary_morph_basis(mesh:&gltf::Mesh<'_>,primitive:&gltf::mesh::Primitive<'_>,part:&Value,binary:&[u8],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let aliases=part.get("morphTargets").zip(part.get("morph_targets"));
    if aliases.is_some_and(|(a,z)|a!=z){return Err("E_BINDING: ordinary native morph aliases disagree".into());}
    let expected=part.get("morphTargets").or_else(||part.get("morph_targets")).map(row).transpose()?.unwrap_or(&[]);
    let rest=part.get("morphWeights").or_else(||part.get("morph_weights")).map(row).transpose()?;
    let actual_rest=mesh.weights().unwrap_or(&[]);
    if actual_rest.len()!=expected.len()||rest.is_some_and(|v|v.len()!=expected.len()){
        return Err("E_EXPORT: exact ordinary native morph rest width".into());
    }
    for (i,&sample) in actual_rest.iter().enumerate(){
        b.charge(24,c)?;
        let value=rest.map(|r|number(&r[i])).transpose()?.unwrap_or(0.)as f32;
        if sample.to_bits()!=value.to_bits(){return Err("E_EXPORT: decoded ordinary morph default weight changed".into());}
    }
    let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut actual=reader.read_morph_targets();
    let vertices=row(&part["vertices"])?.len();
    for target in expected{
        b.charge(96,c)?;
        let (positions,normals,tangents)=actual.next().ok_or("E_EXPORT: independently authored morph target missing from actual bytes")?;
        let verify=|name:&str,mut decoded:Option<&mut dyn Iterator<Item=[f32;3]>>,b:&mut Budget|->Result<()>{
            let authored=target.get(name).map(row).transpose()?;
            if authored.is_some()!=decoded.is_some(){return Err("E_EXPORT: actual authored morph delta semantic changed".into());}
            if let (Some(authored),Some(got))=(authored,decoded.as_mut()){
                if authored.len()!=vertices{return Err("E_EXPORT: complete original morph delta vertex domain".into());}
                for entry in authored{
                    b.charge(32,c)?;
                    if got.next().map(|p|p.map(f32::to_bits))!=Some(native_f32::<3>(entry)?.map(f32::to_bits)){
                        return Err("E_EXPORT: actual conventional morph delta binds different geometry or shading".into());
                    }
                }
                if got.next().is_some(){return Err("E_EXPORT: extra conventional morph delta samples".into());}
            }
            Ok(())
        };
        let(mut p,mut n,mut t)=(positions,normals,tangents);
        verify("positions",p.as_mut().map(|v|v as &mut dyn Iterator<Item=[f32;3]>),b)?;
        verify("normals",n.as_mut().map(|v|v as &mut dyn Iterator<Item=[f32;3]>),b)?;
        verify("tangents",t.as_mut().map(|v|v as &mut dyn Iterator<Item=[f32;3]>),b)?;
    }
    if actual.next().is_some(){return Err("E_EXPORT: conventional asset gained an unowned morph basis".into());}
    Ok(())
}

fn verify_ordinary_morph_curve(source:&Value,timeline:&Value,channel:gltf::animation::Channel<'_>,binary:&[u8],width:usize,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    use gltf::animation::{Interpolation,util::ReadOutputs};
    if width==0{return Err("E_EXPORT: ordinary weight curve without its actual morph basis".into());}
    let mode=match source["interpolation"].as_str(){
        Some("LINEAR")=>Interpolation::Linear,Some("STEP")=>Interpolation::Step,Some("CUBICSPLINE")=>Interpolation::CubicSpline,
        _=>return Err("E_EXPORT: actual ordinary morph interpolation".into()),
    };
    if channel.sampler().interpolation()!=mode{return Err("E_EXPORT: actual ordinary morph interpolation changed".into());}
    if source.get("times").is_some()&&(source["clock"]["timeUnit"]!="s"||source["clock"]["encoding"]!="rational"){
        return Err("E_CLOCK: distinct ordinary morph clock requires exact rational seconds".into());
    }
    let keys=row(source.get("times").unwrap_or(&timeline["times"]))?;
    let weights=row(&source["samples"])?;
    if keys.is_empty()||keys.len()!=weights.len(){return Err("E_CLOCK: complete ordinary morph key/weight extent".into());}
    let clock_pair=|value:&Value|crate::scene_camera_dolly::exact_time(value);
    let [last_n,last_d]=clock_pair(keys.last().ok_or("E_CLOCK: actual ordinary morph terminal key")?)?;
    let [end_n,end_d]=clock_pair(&timeline["duration"])?;
    if u128::from(last_n)*u128::from(end_d)>u128::from(end_n)*u128::from(last_d){
        return Err("E_CLOCK: ordinary morph channel exceeds the original scene clock".into());
    }
    let reader=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
    let mut input=reader.read_inputs().ok_or("E_EXPORT: actual conventional ordinary morph clock accessor")?;
    let Some(ReadOutputs::MorphTargetWeights(output))=reader.read_outputs()else{return Err("E_EXPORT: ordinary morph scalar sampler output".into());};
    let mut values=output.into_f32();let mut previous=None;
    for (key,sample) in keys.iter().zip(weights){
        b.charge(72,c)?;
        let actual=input.next().ok_or("E_EXPORT: ordinary morph clock truncated")?;
        if !exact_clock_key(key,actual,b,c)?||previous.is_some_and(|prior|prior>=actual){
            return Err("E_CLOCK: ordinary morph interpolation authored on a changed or inexact clock".into());
        }
        let mut verify=|sample:&Value,b:&mut Budget|->Result<()>{
            let weights=row(sample)?;
            if weights.len()!=width{return Err("E_SHAPE: actual ordinary morph scalar output width".into());}
            for w in weights{
                b.charge(16,c)?;
                let expected=number(w)?as f32;
                if !expected.is_finite()||values.next().map(f32::to_bits)!=Some(expected.to_bits()){
                    return Err("E_EXPORT: actual ordinary morph weight or tangent differs from its retained key".into());
                }
            }
            Ok(())
        };
        if mode==Interpolation::CubicSpline{
            let triplet=row(sample)?;
            if triplet.len()!=3{return Err("E_SHAPE: ordinary cubic morph derivatives and original key".into());}
            for row in triplet{verify(row,b)?;}
        }else{verify(sample,b)?;}
        previous=Some(actual);
    }
    if input.next().is_some()||values.next().is_some(){return Err("E_EXPORT: extra ordinary morph channel inputs or weights".into());}
    Ok(())
}

/// Ordinary authored rigs, correctives and direct world tracks need no
/// mechanical coordinate trajectory to be usable conventional assets.
pub(super) fn observe_ordinary_scene_bytes(source:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use gltf::animation::Property;
    let proof=b.with_live_scope(|b|->Result<Value>{
        let extent=u64::try_from(bytes.len())?;
        b.reserve(extent.checked_mul(8).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: decoded ordinary rig and morph proof workspace")?)?;
        b.charge(extent.checked_mul(4).ok_or("E_LIMIT: ordinary GLB independent readback work")?,c)?;
        let decoded=gltf::Gltf::from_slice(bytes)?;
        let binary=decoded.blob.as_deref().ok_or("E_EXPORT: ordinary portable geometry has no conventional binary data")?;
        let active=active_geometry_domain(source,&decoded.document,binary,true,b,c)?;
        let timeline=&source["timeline"];
        verify_embedded_surface_clock(timeline,bytes,b,c)?;
        let mut surfaces=if timeline["cloth"].is_null(){BTreeMap::new()}else{authored_surface_tracks(timeline,&[],b,c)?};
        let channels=if timeline["channels"].is_null(){&[][..]}else{row(&timeline["channels"])?};
        b.reserve(u64::try_from(channels.len())?.checked_mul(192).ok_or("E_LIMIT: ordinary authored curve walk")?)?;
        let mut expected=BTreeMap::new();
        for channel in channels{
            b.charge(72,c)?;
            let id=channel["target"]["id"].as_str().ok_or("E_BINDING: actual ordinary animation identity")?;
            let role=channel["target"]["kind"].as_str().ok_or("E_BINDING: actual ordinary animation target role")?;
            let path=channel["path"].as_str().ok_or("E_BINDING: actual ordinary animation property")?;
            if !matches!((role,path),("joint","rotation"|"translation"|"scale")|("component","weights"|"rotation"|"translation"|"scale"))||
                expected.insert((role,id,path),channel).is_some(){
                return Err("E_BINDING: exact independent ordinary animation target authorities".into());
            }
        }
        let mut clips=decoded.animations();
        let animation=clips.next();
        if clips.next().is_some()||animation.is_some()!=( !expected.is_empty()||!surfaces.is_empty()){
            return Err("E_EXPORT: actual ordinary primary animation does not match the retained geometry tracks".into());
        }
        let (mut joints,mut morphs,mut actors)=(0usize,0usize,0usize);
        let mut used=std::collections::BTreeSet::new();let mut reports=Vec::new();
        if let Some(animation)=animation{
            for channel in animation.channels(){
                b.charge(72,c)?;
                let target=channel.target();let node=target.node();
                let id=node.name().filter(|_|active.contains(&node.index())).ok_or("E_EXPORT: unknown active ordinary animation node")?;
                let path=match target.property(){Property::Translation=>"translation",Property::Scale=>"scale",
                    Property::Rotation=>"rotation",Property::MorphTargetWeights=>"weights",_=>return Err("E_EXPORT: ordinary core animation property".into())};
                if path=="weights"{
                    if let Some(track)=surfaces.remove(id){
                        reports.push(verify_world_surface(source,Some(track),channel,binary,&mut used,b,c)?);
                    }else{
                        let track=expected.remove(&("component",id,path))
                            .ok_or("E_EXPORT: undeclared ordinary morph animation")?;
                        let width=node.mesh().and_then(|mesh|mesh.weights().map(<[f32]>::len)).ok_or("E_EXPORT: actual conventional morph basis width")?;
                        verify_ordinary_morph_curve(track,timeline,channel,binary,width,b,c)?;morphs+=1;
                    }
                }else{
                    let role=if node.mesh().is_some(){"component"}else{"joint"};
                    let track=expected.remove(&(role,id,path)).ok_or("E_EXPORT: undeclared actual ordinary TRS animation")?;
                    if track["target"]["kind"]=="joint"&&node.mesh().is_none(){
                        verify_authored_joint(track,timeline,channel,binary,path,b,c)?;joints+=1;
                    }else if track["target"]["kind"]=="component"&&node.mesh().is_some()&&node.skin().is_none()&&
                        matches!(node.transform(),gltf::scene::Transform::Decomposed{..}){
                        verify_authored_transform(track,timeline,channel,binary,path,true,b,c)?;actors+=1;
                    }else{return Err("E_EXPORT: actual ordinary TRS animation changed component/joint ownership".into());}
                }
            }
        }
        if !expected.is_empty()||!surfaces.is_empty(){return Err("E_EXPORT: ordinary active animation omitted actual original geometry tracks".into());}
        let materials=observe_material_payloads(source,&decoded.document,bytes,binary,b,c)?;
        Ok(json!({"schema":"asterion.native-ordinary-glb-geometry-observation/1","activeNodes":active.len(),
            "observedIndependentJointChannels":joints,"observedIndependentMorphChannels":morphs,"observedDirectComponentTrsChannels":actors,
            "observedDirectWorldSurfaces":reports,"materialRecordObservation":materials,
            "actualCoreAnimationObserved":joints>0||morphs>0||actors>0||!reports.is_empty(),
            "scope":"independently reopened active topology, skin, intrinsic deltas, authored clocks, curves and authored materials; not pixel-equivalence"}))
    })?;
    let retained=crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(proof)
}

pub(super) fn observe_authored_cubic_bytes(source:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use gltf::animation::Property;
    let timeline=&source["timeline"];
    if timeline["cloth"].as_array().is_none_or(|rows|!rows.iter().any(|row|row["interpolation"]=="CUBICSPLINE")){
        return Ok(Value::Null);
    }
    let proof=b.with_live_scope(|b|->Result<Value>{
        let extent=u64::try_from(bytes.len())?;
        b.reserve(extent.checked_mul(8).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: decoded authored surface curve workset")?)?;
        b.charge(extent.checked_mul(4).ok_or("E_LIMIT: authored surface GLB byte verification")?,c)?;
        let decoded=gltf::Gltf::from_slice(bytes)?;
        let binary=decoded.blob.as_deref().ok_or("E_EXPORT: actual authored cubic bytes have no binary samples")?;
        let active=active_geometry(source,&decoded.document,binary,b,c)?;
        verify_embedded_surface_clock(timeline,bytes,b,c)?;
        let mut surfaces=authored_surface_tracks(timeline,&[],b,c)?;
        let mut joints=if timeline["channels"].is_null(){BTreeMap::new()}else{authored_joint_channels(timeline,&[],b,c)?};
        let mut animations=decoded.animations();
        let animation=animations.next().ok_or("E_EXPORT: missing authored world surface animation")?;
        if animations.next().is_some(){return Err("E_EXPORT: ambiguous authored surface animation".into());}
        let mut reports=Vec::new();let mut used=std::collections::BTreeSet::new();
        for channel in animation.channels(){
            b.charge(32,c)?;
            let target=channel.target();let node=target.node();
            if !active.contains(&node.index()){return Err("E_EXPORT: authored surface animation targets a foreign scene".into());}
            let id=node.name().ok_or("E_EXPORT: genuine authored animation target identity")?;
            if target.property()==Property::MorphTargetWeights{
                let track=surfaces.remove(id).ok_or("E_EXPORT: unknown or duplicate authored world-surface track")?;
                reports.push(verify_world_surface(source,Some(track),channel,binary,&mut used,b,c)?);
            }else{
                let property=match target.property(){Property::Translation=>"translation",Property::Scale=>"scale",Property::Rotation=>"rotation",_=>unreachable!()};
                let track=joints.remove(&(id,property)).ok_or("E_EXPORT: unknown or duplicate authored rig track")?;
                verify_authored_joint(track,timeline,channel,binary,property,b,c)?;
            }
        }
        if !surfaces.is_empty()||!joints.is_empty(){return Err("E_EXPORT: conventional export omitted authored joint or surface curves".into());}
        Ok(json!({"schema":"asterion.authored-surface-curve-observation/1","surfaces":reports}))
    })?;
    let size=crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size)?;Ok(proof)
}

// Read the actual binary attribute accessors independently of the lowering
// records. A cubic segment stays within its scalar Bernstein control hull;
// bounding differences at all four controls checks the complete interval,
// not merely equality of keys and one handpicked intermediate frame.
pub(super) fn verify_binary(source:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use gltf::animation::{Interpolation,Property,util::ReadOutputs};
    use std::collections::BTreeSet;
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        let extent=u64::try_from(bytes.len())?;
        b.reserve(extent.checked_mul(8).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: decoded GLB animation proof scratch")?)?;
        b.charge(extent.checked_mul(4).ok_or("E_LIMIT: GLB animation byte verification work")?,c)?;
        let decoded=gltf::Gltf::from_slice(bytes)?;
        let binary=decoded.blob.as_deref().ok_or("E_EXPORT: verified GLB animation has no binary samples")?;
        let active=active_geometry_domain(source,&decoded.document,binary,true,b,c)?;
        let material_observation=observe_material_payloads(source,&decoded.document,bytes,binary,b,c)?;
        let timeline=&source["timeline"];let track=&timeline["coordinatePath"];
        let bindings=row(&track["bindings"])?;let states=row(&track["states"])?;
        let keys=row(&timeline["times"])?;let joints=row(&source["joints"])?;
        let cubic=track["interpolation"]=="cubic-hermite";
        let mut authored=authored_joint_channels(timeline,bindings,b,c)?;let authored_count=authored.len();
        verify_embedded_surface_clock(timeline,bytes,b,c)?;
        let mut authored_surfaces=authored_surface_tracks(timeline,bindings,b,c)?;
        let mut authored_components=authored_component_channels(timeline,bindings,&authored_surfaces,b,c)?;
        let authored_component_count=authored_components.len();
        admit_one_sided_export(states,bindings,cubic,b,c)?;
        let mut animations=decoded.animations();
        let animation=animations.next().ok_or("E_EXPORT: actual decoded mechanical GLB has no animation")?;
        if animations.next().is_some(){return Err("E_EXPORT: ambiguous mechanical GLB timeline".into());}
        let mut used=BTreeSet::new();let mut channel_ids=BTreeSet::new();let mut normal_bounds=Vec::new();let mut axis_observations=Vec::new();let mut log_observations=Vec::new();
        let mut quaternion_intervals=0usize;let mut quaternion_floor=f64::INFINITY;let mut quaternion_error=0f64;
        for channel in animation.channels(){
            b.charge(32,c)?;
            let target=channel.target();let node=target.node();
            if !active.contains(&node.index()){return Err("E_EXPORT: animation channel is not in the active decoded scene".into());}
            let id=node.name().ok_or("E_EXPORT: decoded joint or surface name")?;
            if target.property()==Property::MorphTargetWeights{
                if !channel_ids.insert(("component",id,"weights")){return Err("E_EXPORT: duplicate decoded driven surface channel".into());}
                if let Some(authored)=authored_components.remove(&(id,"weights")){
                    let width=node.mesh().and_then(|mesh|mesh.weights().map(<[f32]>::len)).ok_or("E_EXPORT: actual mixed-clip intrinsic morph basis")?;
                    verify_ordinary_morph_curve(authored,timeline,channel,binary,width,b,c)?;
                }else{normal_bounds.push(verify_world_surface(source,authored_surfaces.remove(id),channel,binary,&mut used,b,c)?);}
                continue;
            }
            let property=match target.property(){Property::Translation=>"translation",Property::Scale=>"scale",Property::Rotation=>"rotation",
                _=>return Err("E_EXPORT: unexpected decoded mechanical animation property".into())};
            let role=if node.mesh().is_some(){"component"}else{"joint"};
            if !channel_ids.insert((role,id,property)){return Err("E_EXPORT: duplicate decoded animation target".into());}
            if role=="component"{
                let track=authored_components.remove(&(id,property)).filter(|_|node.skin().is_none()&&
                    matches!(node.transform(),gltf::scene::Transform::Decomposed{..}))
                    .ok_or("E_EXPORT: actual conventional component transform has no independent unskinned authority")?;
                verify_authored_transform(track,timeline,channel,binary,property,true,b,c)?;
                continue;
            }
            let mut matching=joints.iter().filter(|joint|joint["id"]==id);
            let joint=matching.next().ok_or("E_EXPORT: decoded channel does not target a retained joint")?;
            if matching.next().is_some(){return Err("E_EXPORT: decoded joint identity is ambiguous".into());}
            if let Some(authored)=authored.remove(&(id,property)){
                verify_authored_joint(authored,timeline,channel,binary,property,b,c)?;
                continue;
            }
            if property=="rotation"{
                let mut sources=bindings.iter().enumerate().filter(|(_,row)|row["kind"]=="joint"&&row["id"]==id&&row["path"]=="rotation-axis-lift");
                if let Some((coordinate,binding))=sources.next(){
                    if sources.next().is_some()||!used.insert(coordinate)||channel.sampler().interpolation()!=Interpolation::Linear
                        ||bindings.iter().any(|row|row["kind"]=="joint"&&row["id"]==id&&
                            matches!(row["path"].as_str(),Some("rotation"|"rotation-log"|"rotation-log-factor"))){
                        return Err("E_EXPORT: conflicting or non-linear decoded lifted mechanical joint".into());
                    }
                    let reader=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
                    let times=reader.read_inputs().ok_or("E_EXPORT: actual decoded lifted GLB clock")?.collect::<Vec<_>>();
                    b.reserve(u64::try_from(keys.len())?.checked_mul(16).ok_or("E_LIMIT: original lifted knot clock workspace")?)?;
                    let native_times=keys.iter().map(|k|Ok(seconds(k)? as f32)).collect::<Result<Vec<_>>>()?;
                    let expected=axis_glb::source(binding,coordinate,joint,keys,&native_times,states,bindings.len(),cubic,b,c)?;
                    let received=match reader.read_outputs(){
                        Some(ReadOutputs::Rotations(values))=>values.into_f32().collect::<Vec<_>>(),
                        _=>return Err("E_EXPORT: expected a conventional lifted rotation accessor".into()),
                    };
                    axis_observations.push(axis_glb::verify(&expected,&times,&received,id,b,c)?);
                    continue;
                }
            }
            if property=="rotation"{
                if let Some((indices,radii,coordinates))=log_glb::enroll(bindings,joint,b,c)?{
                    if channel.sampler().interpolation()!=Interpolation::Linear||
                        bindings.iter().any(|row|row["kind"]=="joint"&&row["id"]==id&&matches!(row["path"].as_str(),Some("rotation"|"rotation-axis-lift")))||
                        coordinates.into_iter().any(|coordinate|!used.insert(coordinate)){
                        return Err("E_EXPORT: conflicting decoded native local rotation chart owners".into());
                    }
                    let source=log_glb::source(joint,indices,radii,keys,states,bindings.len(),cubic,b,c)?;
                    let reader=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
                    let clock=reader.read_inputs().ok_or("E_EXPORT: actual decoded local-chart GLB clock")?.collect::<Vec<_>>();
                    let rotations=match reader.read_outputs(){
                        Some(ReadOutputs::Rotations(values))=>values.into_f32().collect::<Vec<_>>(),
                        _=>return Err("E_EXPORT: actual decoded local-chart rotation accessor".into()),
                    };
                    log_observations.push(log_glb::verify(&source,&clock,&rotations,id,b,c)?);
                    continue;
                }
            }
            let rotation=property=="rotation";
            let width=if rotation{4}else{3};
            let cubic_output=cubic||rotation;
            let span=if cubic_output{3}else{1};let centre=usize::from(cubic_output);
            let default_rotation=json!([0.,0.,0.,1.]);
            let defaults=row(if rotation&&joint["rotation"].is_null(){&default_rotation}else{&joint[property]})?;
            if defaults.len()!=width{return Err("E_EXPORT: decoded joint needs its complete source defaults".into());}
            let mut axes=[None;4];
            for (coordinate,bind) in bindings.iter().enumerate(){
                b.charge(8,c)?;
                if bind["kind"]=="joint"&&bind["id"]==id&&bind["path"]==property{
                    let axis=index(&bind["axis"])?;
                    if axis>=width||axes[axis].replace(coordinate).is_some()||!used.insert(coordinate){
                        return Err("E_EXPORT: decoded mechanical channel changes joint axis authority".into());
                    }
                }
            }
            if axes.iter().all(Option::is_none){return Err("E_EXPORT: an extra channel has no retained driven axis".into());}
            if channel.sampler().interpolation()!=(if cubic_output{Interpolation::CubicSpline}else{Interpolation::Linear}){
                return Err("E_EXPORT: decoded mechanical interpolation changed".into());
            }
            let reader=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
            let times=reader.read_inputs().ok_or("E_EXPORT: decoded clock accessor")?.collect::<Vec<_>>();
            if times.len()!=keys.len(){return Err("E_EXPORT: decoded animation clock extent changed".into());}
            for (key,time) in keys.iter().zip(&times){
                b.charge(8,c)?;
                if *time!=seconds(key)? as f32{return Err("E_EXPORT: decoded mechanical projected clock changed".into());}
            }
            let values=match (property,reader.read_outputs()){
                ("translation",Some(ReadOutputs::Translations(values)))=>values.map(|[x,y,z]|[x,y,z,0.]).collect::<Vec<_>>(),
                ("scale",Some(ReadOutputs::Scales(values)))=>values.map(|[x,y,z]|[x,y,z,0.]).collect::<Vec<_>>(),
                ("rotation",Some(ReadOutputs::Rotations(values)))=>values.into_f32().collect::<Vec<_>>(),
                _=>return Err("E_EXPORT: decoded mechanical accessor type differs".into()),
            };
            if values.len()!=byte_extent(&[states.len(),span])?{return Err("E_EXPORT: decoded mechanical key/derivative extent changed".into());}
            let actual=|key:usize,slot:usize,axis:usize|f64::from(values[key*span+slot][axis]);
            let outgoing_field=|key:usize|if states[key].get("outgoingVelocity").is_some(){"outgoingVelocity"}else{"velocity"};
            let expected=|key:usize,axis:usize,field:&str|->Result<f64>{
                match axes[axis]{
                    Some(index)=>number(row(&states[key][field])?.get(index).ok_or("E_SHAPE: source mechanical state extent")?),
                    None if field=="coordinates"=>number(&defaults[axis]),
                    None=>Ok(0.),
                }
            };
            let compare=|actual:f64,expected:f64|->Result<()>{
                // Stated conversion bound, not a physical or artistic gate.
                let allowed=1e-6+8.*f64::from(f32::EPSILON)*expected.abs();
                if !actual.is_finite()||!expected.is_finite()||(actual-expected).abs()>allowed{
                    return Err("E_EXPORT: decoded mechanical curve differs from the native track".into());
                }
                Ok(())
            };
            for i in 0..states.len(){
                b.charge(48,c)?;
                for axis in 0..width{
                    let a=actual(i,centre,axis);
                    let x=expected(i,axis,"coordinates")?;
                    compare(a,x)?;
                    if property=="scale"&&(a<=0.||x<=0.){
                        return Err("E_EXPORT: decoded or retained mechanical scale key is not positive".into());
                    }
                    if cubic&&!rotation&&i+1<states.len(){
                        let (source,encoded,_)=segment_scale(keys,&times,i)?;
                        let z=actual(i+1,centre,axis);let y=expected(i+1,axis,"coordinates")?;
                        compare(a+encoded*actual(i,2,axis)/3.,x+source*expected(i,axis,outgoing_field(i))?/3.)?;
                        compare(z-encoded*actual(i+1,0,axis)/3.,y-source*expected(i+1,axis,"velocity")?/3.)?;
                        if property=="scale"{
                            let scalar_controls=|a:f64,z:f64,out:f64,inc:f64,width:Range|{
                                let exact=Range::exact;let dt=width.div(exact(3.));
                                [exact(a),exact(a).add(dt.mul(exact(out))),exact(z).sub(dt.mul(exact(inc))),exact(z)]
                            };
                            let actual_dt=Range::exact(f64::from(times[i+1])).sub(Range::exact(f64::from(times[i])));
                            let decoded=scalar_controls(a,z,actual(i,2,axis),actual(i+1,0,axis),actual_dt);
                            let retained=scalar_controls(x,y,expected(i,axis,outgoing_field(i))?,
                                expected(i+1,axis,"velocity")?,Range::exact(source));
                            if !positive_scale_curve(decoded,b,c)?||!positive_scale_curve(retained,b,c)?{
                                return Err("E_EXPORT: decoded or retained mechanical scale is not proved positive between keys".into());
                            }
                        }
                    }
                }
            }
            if rotation{
                for i in 0..states.len()-1{
                    b.charge(96,c)?;
                    let (native_dt,_,_)=segment_scale(keys,&times,i)?;
                    let(mut a,mut z,mut before,mut after)=([0.;4],[0.;4],[0.;4],[0.;4]);
                    for axis in 0..4{
                        a[axis]=expected(i,axis,"coordinates")?;
                        z[axis]=expected(i+1,axis,"coordinates")?;
                        if cubic{
                            before[axis]=expected(i,axis,outgoing_field(i))?;
                            after[axis]=expected(i+1,axis,"velocity")?;
                        }
                    }
                    let source_controls=if cubic{bounded_quaternion_controls(a,z,before,after,Range::exact(native_dt))}
                        else{bounded_linear_quaternion_controls(a,z)};
                    let actual_controls=bounded_quaternion_controls(values[i*3+1].map(f64::from),values[(i+1)*3+1].map(f64::from),
                        values[i*3+2].map(f64::from),values[(i+1)*3].map(f64::from),
                        Range::exact(f64::from(times[i+1])).sub(Range::exact(f64::from(times[i]))));
                    let lower=normalization_floor(&source_controls,b,c)?.zip(normalization_floor(&actual_controls,b,c)?)
                        .map(|(a,z)|a.min(z)).ok_or_else(||unsupported("decoded and source quaternion norms are not uniformly bounded away from zero"))?;
                    let maximum=outward_quaternion_curve_difference(&source_controls,&actual_controls)
                        .ok_or("E_EXPORT: unresolved outward quaternion trajectory difference")?;
                    // ||normalize(a)-normalize(b)|| <= 2||a-b||/min(||a||,||b||).
                    // All four independently decoded Bernstein controls
                    // contribute to the entire interval, including impacts.
                    let normalized=Range::exact(2.).mul(Range::exact(maximum)).div(Range::exact(lower));
                    if !normalized.defined||normalized.high>4e-5{
                        return Err("E_EXPORT: decoded quaternion trajectory differs between retained keys".into());
                    }
                    quaternion_intervals=quaternion_intervals.checked_add(1).ok_or("E_LIMIT: decoded quaternion intervals")?;
                    quaternion_floor=quaternion_floor.min(lower);quaternion_error=quaternion_error.max(normalized.high);
                }
            }
        }
        if used.len()!=bindings.len()||!authored.is_empty()||!authored_surfaces.is_empty()||!authored_components.is_empty(){
            return Err("E_EXPORT: decoded animation dropped a retained mechanical coordinate or independent authored joint channel".into());
        }
        let complete_bound_coverage=!normal_bounds.is_empty()&&normal_bounds.iter()
            .all(|proof|proof["bothGeometryProofsCoveredAllVertexSegments"]==true);
        b.reserve(512)?;
        Ok(json!({"scope":"decoded morph normals versus independently derived continuous oriented geometry from both retained source and actual decoded positions at corresponding segment phase",
            "method":"outward Bernstein cross/dot bounds; coverage is not a tolerance or lighting verdict",
            "bothGeometryProofsCoveredAllWorldMorphVertexSegments":complete_bound_coverage,
            "componentBounds":normal_bounds,"independentLiftedAxisRotationBounds":axis_observations,
            "independentLocalRotationChartBounds":log_observations,
            "independentlyReopenedAuthoredJointChannels":authored_count,
            "independentlyReopenedAuthoredComponentChannels":authored_component_count,
            "independentRawQuaternionBounds":(quaternion_intervals>0).then(||json!({
                "coveredIntervals":quaternion_intervals,"minimumNormalizationNorm":quaternion_floor,
                "maximumNormalizedDifference":quaternion_error,"method":"outward Bernstein supporting planes over both curves"})),
            "activeSceneAndPrimitiveMaterialsObserved":true,"materialRecordObservation":material_observation,
            "betweenKeyMaterialOrLightingEquivalence":false}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}

#[cfg(test)]
mod independent_normal_tests{
    use super::*;
    #[test]
    fn ordinary_reopened_skin_preserves_named_edges_axis_angle_bind_layout_and_each_actual_key(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<25);
        let zero=json!({"numerator":0,"denominator":1});let quarter=json!({"numerator":1,"denominator":4});
        let half=json!({"numerator":1,"denominator":2});let end=json!({"numerator":1,"denominator":1});
        let identity=json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]);
        let row_bind=json!([[1,0,0,-0.25],[0,1,0,0],[0,0,1,0],[0,0,0,1]]);
        let col_bind=json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[-0.25,0,0,1]]);
        let angle=0.25f64;
        let mut encoded_source=json!({"components":[{
            "id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]],
            "weights":[[1],[1],[1]],"joint_indices":[[1],[1],[1]]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "joints":[{"id":"carrier","translation":[0.25,0,0],"rotation":[0,0,0,1]},
                {"id":"hinge","parent":0,"translation":[0,0,0],
                 "rotation":[0.,(angle/2.).sin(),0.,(angle/2.).cos()]}],
            "inverse_bind_matrices":[row_bind,row_bind],"materials":[],
            "timeline":{"channels":[
                {"target":{"kind":"joint","id":"carrier"},"path":"translation","interpolation":"LINEAR",
                 "times":[zero,quarter,end],"clock":{"timeUnit":"s","encoding":"rational"},
                 "samples":[[0.25,0,0],[0.25,0.125,0],[0.25,0.25,0]]},
                {"target":{"kind":"joint","id":"hinge"},"path":"rotation","interpolation":"LINEAR",
                 "times":[zero,half,end],"clock":{"timeUnit":"s","encoding":"rational"},
                 "samples":[[0,0,0,1],[0.6,0,0,0.8],[0.8,0,0,0.6]]}],
                "cloth":[],"times":[zero,end],"duration":end}});
        let (bytes,_)=super::super::glb(&encoded_source,&mut b,&c).unwrap();
        let authored=&mut encoded_source;
        authored["matrixConvention"]=json!("column-major");
        authored["inverse_bind_matrices"]=json!([col_bind,col_bind]);
        authored["joints"][1]=json!({"id":"hinge","parent":"carrier","axis":[0,3,0],"angle":angle,"limits":[0,1]});
        let observed=observe_ordinary_scene_bytes(authored,&bytes,&mut b,&c).unwrap();
        assert_eq!(observed["observedIndependentJointChannels"],2);
        let clock=clock_observation(authored,&mut b,&c).unwrap();
        assert_eq!(clock["nativeMainClock"],json!([zero,end]));
        assert_eq!(clock["channelClocks"][0]["nativeKeys"],json!([zero,quarter,end]));
        assert_eq!(clock["channelClocks"][1]["nativeKeys"],json!([zero,half,end]));
        assert_eq!(clock["conventionalFloatKeysExactlyRepresentNativeRationals"],true);
        let mut fractional=authored.clone();
        let third=json!({"numerator":1,"denominator":3});
        fractional["timeline"]["channels"][1]["times"][1]=third.clone();
        let fraction_proof=clock_observation(&fractional,&mut b,&c).unwrap();
        assert_eq!(fraction_proof["channelClocks"][1]["nativeKeys"][1],third);
        assert_eq!(fraction_proof["conventionalFloatKeysExactlyRepresentNativeRationals"],false);
        assert!(fraction_proof["maximumKeyDisplacementSecondsFromNativeNumericClock"].as_f64().unwrap()>0.);
        assert!(observe_ordinary_scene_bytes(&fractional,&bytes,&mut b,&c).is_err());

        let mut different=authored.clone();different["joints"][1]["angle"]=json!(0.30);
        assert!(observe_ordinary_scene_bytes(&different,&bytes,&mut b,&c).is_err());
        let mut different=authored.clone();different["joints"][1]["parent"]=Value::Null;
        assert!(observe_ordinary_scene_bytes(&different,&bytes,&mut b,&c).is_err());
        let mut different=authored.clone();different["inverse_bind_matrices"][1]=identity;
        assert!(observe_ordinary_scene_bytes(&different,&bytes,&mut b,&c).is_err());
        let mut different=authored.clone();different["timeline"]["channels"][1]["times"][1]=quarter;
        assert!(observe_ordinary_scene_bytes(&different,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn actual_world_morph_spans_exact_material_partitions_without_duplicate_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let bindings=(0..4).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"panel","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let mut source=json!({"components":[{
            "id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[1.,1.,0.]],
            "triangles":[[0,1,2],[1,3,2]],"uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]],
            "colors":{"0":[[1.,0.,0.,1.],[0.,1.,0.,1.],[0.,0.,1.,1.],[1.,1.,1.,1.]]},
            "material":0,"faceMaterials":[1,0]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "joints":[],"materials":[{"base_color":[1.,0.,0.,1.]},{"base_color":[0.,1.,0.,1.]}],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear","bindings":bindings,
                "states":[{"coordinates":[0,0,0,1,0,0,0,1,0,1,1,0],"velocity":[0,0,0,0,0,0,0,0,0,0,0,0]},
                    {"coordinates":[0,0,0,1,0,0,0,1,0,1,1,0.25],"velocity":[0,0,0,0,0,0,0,0,0,0,0,0]}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]
            }}});
        let (bytes,observed)=super::super::glb(&source,&mut b,&c).unwrap();
        assert_eq!(observed["componentBounds"][0]["verifiedMaterialPartitionsWithSharedMorphs"],2);
        assert!(verify_binary(&source,&bytes,&mut b,&c).is_ok());
        assert_eq!(observed["materialRecordObservation"]["materialCount"],2);
        let mut recolored=source.clone();
        recolored["components"][0]["colors"]["0"][0][0]=json!(0.25);
        assert!(verify_binary(&recolored,&bytes,&mut b,&c).is_err());
        let mut different_uv=source.clone();
        different_uv["components"][0]["uv"][0][0]=json!(0.25);
        assert!(verify_binary(&different_uv,&bytes,&mut b,&c).is_err());
        let mut different_material=source.clone();
        different_material["materials"][0]["base_color"][0]=json!(0.25);
        assert!(verify_binary(&different_material,&bytes,&mut b,&c).is_err());
        source["components"][0]["faceMaterials"]=json!([0,1]);
        assert!(verify_binary(&source,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn actual_world_morph_reopens_different_surface_rates_on_either_side_of_one_key(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let a=json!({"numerator":0,"denominator":1});let m=json!({"numerator":1,"denominator":1});
        let z=json!({"numerator":2,"denominator":1});
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"plate","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let mut source=json!({"components":[{
            "id":"plate","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "joints":[],"materials":[],"timeline":{"channels":[],"cloth":[],"times":[a,m,z],"duration":z,"coordinatePath":{
            "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite","bindings":bindings,
            "states":[{"coordinates":[0,0,0,1,0,0,0,1,0.25],"velocity":[0,0,0,0,0,0,0,0,-0.25]},
                {"coordinates":[0,0,0,1,0,0,0,1,0],"velocity":[0,0,0,0,0,0,0,0,-0.25],
                 "outgoingVelocity":[0,0,0,0,0,0,0,0,0.5]},
                {"coordinates":[0,0,0,1,0,0,0,1,0.5],"velocity":[0,0,0,0,0,0,0,0,0.5]}],
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":m,"units":"s"}},
                        {"startTime":1.,"dt":1.,"sourceClock":{"start":m,"end":z,"units":"s"}}]
        }}});
        let (bytes,proof)=super::super::glb(&source,&mut b,&c).unwrap();
        assert_eq!(proof["componentBounds"][0]["separateOutgoingSurfaceTangentsCompared"],1);
        let decoded=gltf::Gltf::from_slice(&bytes).unwrap();
        let primitive=decoded.meshes().next().unwrap().primitives().next().unwrap();
        let reader=primitive.reader(|buffer|if buffer.index()==0{decoded.blob.as_deref()}else{None});
        let (incoming,_,_)=reader.read_morph_targets().nth(4).unwrap();
        let (outgoing,_,_)=reader.read_morph_targets().nth(6).unwrap();
        assert_eq!(incoming.unwrap().nth(2),Some([0.,0.,-0.25]));
        assert_eq!(outgoing.unwrap().nth(2),Some([0.,0.,0.5]));
        assert!(verify_binary(&source,&bytes,&mut b,&c).is_ok());
        source["timeline"]["coordinatePath"]["states"][1]["outgoingVelocity"][8]=json!(0.75);
        assert!(verify_binary(&source,&bytes,&mut b,&c).is_err());
    }

    #[test]
    fn conventional_world_alternate_refuses_between_key_normal_reversal_with_legal_keys(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"plate","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let source=json!({"components":[{
            "id":"plate","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "joints":[],"materials":[],"timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
            "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite","bindings":bindings,
            "states":[{"coordinates":[0,0,0,1,0,0,0,1,0],"velocity":[0,0,0,0,0,0,0,-8,0]},
                {"coordinates":[0,0,0,1,0,0,0,1,0],"velocity":[0,0,0,0,0,0,0,8,0]}],
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]
        }}});
        let error=super::super::glb(&source,&mut b,&c).unwrap_err();
        assert!(error.is::<Unavailable>());
        assert!(error.to_string().contains("nonacute or degenerate world-surface normal"));
    }

    #[test]
    fn world_normal_witness_follows_retained_oriented_topology_not_exported_normal_declarations(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let coords=json!([0.,0.,0.,1.,0.,0.,0.,1.,0.]);
        let coords=coords.as_array().unwrap();
        let indices=[[0,1,2],[3,4,5],[6,7,8]];
        let positive=json!({"triangles":[[0,1,2]],"normals":[[0,0,-1],[0,0,-1],[0,0,-1]]});
        let negative=json!({"triangles":[[0,2,1]]});
        assert_eq!(verify_key_normal_field(&positive,&indices,coords,&mut budget,&cancel).unwrap(),vec![[0.,0.,1.];3]);
        assert_eq!(verify_key_normal_field(&negative,&indices,coords,&mut budget,&cancel).unwrap(),vec![[0.,0.,-1.];3]);
    }
}
