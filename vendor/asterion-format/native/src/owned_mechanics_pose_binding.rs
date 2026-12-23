//! An independent sample observer: compare the collision expression for each
//! primitive vertex with the actual renderer's post-deformation world point.
//! The observer does not derive positions from renderer metadata or certify
//! interpolation between observed times.
use super::{continuous::Path,rotor_replay as rotor,spatial_rigid_replay as rigid,interval::{Range,State,evaluate},real,vector,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

fn seconds(value:&Value)->Result<f64>{
    let n=value["numerator"].as_u64().ok_or("E_CLOCK: sample numerator")?;
    let d=value["denominator"].as_u64().filter(|v|*v!=0).ok_or("E_CLOCK: sample denominator")?;
    Ok(n as f64/d as f64)
}

fn same_rational(a:&Value,z:&Value)->Result<bool>{
    let ratio=|v:&Value|->Result<(u128,u128)>{Ok((
        u128::from(v["numerator"].as_u64().ok_or("E_CLOCK: exact trajectory numerator")?),
        u128::from(v["denominator"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: exact trajectory denominator")?)))};
    let(n,d)=ratio(a)?;let(m,e)=ratio(z)?;Ok(n*e==m*d)
}
fn discrepancy(bound:Range,actual:f64,absolute:f64,relative:f64)->Result<f64>{
    if !bound.defined||!actual.is_finite(){return Err("E_BINDING: unresolved mechanical or rendered vertex position".into());}
    let difference=bound.sub(Range::exact(actual));
    let magnitude=difference.low.abs().max(difference.high.abs());
    let scale=bound.low.abs().max(bound.high.abs()).max(actual.abs());
    let allowance=Range::exact(relative).mul(Range::exact(scale)).add(Range::exact(absolute));
    if !difference.defined||!allowance.defined||magnitude>allowance.low{
        return Err("E_BINDING: rendered vertex differs from its retained mechanical position".into());
    }
    Ok(magnitude)
}

pub(crate) fn verify(
    native:&Value,geometry:&Value,time:f64,policy:&Value,
    mut rendered:impl FnMut(usize)->Result<[f32;3]>,b:&mut Budget,c:&AtomicBool,
)->Result<Value>{
    b.charge(1,c)?;
    let absolute=real(&policy["absoluteMetres"])?;
    let relative=real(&policy["relative"])?;
    if absolute<0.||relative<0.{return Err("E_TYPE: nonnegative signed render position admission".into());}
    let timeline=&native["timeline"];
    let track=&timeline["coordinatePath"];
    let bindings=track["bindings"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: complete pose coordinate bindings")?;
    b.charge((bindings.len()as u64).checked_mul(64).ok_or("E_LIMIT: coordinate binding comparison work")?,c)?;
    if track["schema"]!="asterion.mechanical-coordinate-trajectory/1"||track["bindings"]!=geometry["sourceBindings"]{
        return Err("E_BINDING: collision expressions and playback must use identical coordinate identities".into());
    }
    let times=timeline["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: pose sample clock")?;
    let states=track["states"].as_array().filter(|v|v.len()==times.len()).ok_or("E_BINDING: pose state extent")?;
    let segments=track["segments"].as_array().filter(|v|v.len()==times.len()-1).ok_or("E_CLOCK: pose interval extent")?;
    let end=seconds(times.last().ok_or("E_CLOCK: final pose clock")?)?;
    if time<0.||time>end||seconds(&timeline["duration"])?!=end{return Err("E_CLOCK: frame outside complete mechanical trajectory".into());}
    // Ordered distinct display clocks have already passed the renderer's
    // independent track admission. Locate the proof interval without copying
    // or retaining every prior state.
    let(mut low,mut high)=(0,times.len()-1);
    while high-low>1{
        b.charge(16,c)?;
        let mid=low+(high-low)/2;
        if seconds(&times[mid])?<=time{low=mid;}else{high=mid;}
    }
    let segment=&segments[low];
    let (a,dt)=super::clock_projection(&times[low],&times[high])?;
    let z=seconds(&times[high])?;
    if time<a||time>z||z<=a||real(&segment["dt"])?!=dt||real(&segment["startTime"])?!=a
        ||segment["sourceClock"]["units"]!="s"||segment["sourceClock"]["start"]!=times[low]||segment["sourceClock"]["end"]!=times[high]{
        return Err("E_CLOCK: collision sample and rendered interval are not the same retained exact clock".into());
    }
    let cubic=match track["interpolation"].as_str(){
        Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err("E_BINDING: retained mechanical interpolation".into())
    };
    b.charge((bindings.len()as u64).checked_mul(64).ok_or("E_LIMIT: sampled state work")?,c)?;
    let q0=vector(&states[low]["coordinates"],bindings.len(),b)?;
    let q1=vector(&states[high]["coordinates"],bindings.len(),b)?;
    let v0=vector(states[low].get("outgoingVelocity").unwrap_or(&states[low]["velocity"]),bindings.len(),b)?;
    let v1=vector(&states[high]["velocity"],bindings.len(),b)?;
    let path=Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,dt,cubic};
    let u=if time==a{Range::exact(0.)}else if time==z{Range::exact(1.)}else{
        let r=Range::exact(time).sub(Range::exact(a)).div(Range::exact(z).sub(Range::exact(a)));
        if !r.defined{return Err("E_CLOCK: unresolved mechanical time parameter enclosure".into());}
        Range::interval(r.low.max(0.),r.high.min(1.))
    };
    let coordinate=|index|path.value(index,u,false);
    let velocity=|index|path.value(index,u,true);
    let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(a).add(u.mul(Range::exact(dt))))};
    let vertices=geometry["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: complete collision vertex universe")?;
    let rotor=if time>a&&time<z&&!segment["immersedRotorWindow"].is_null(){
        let (raw,rows)=rotor::original_rows(&segment["immersedRotorWindow"],&segment["sourceClock"])?;
        let model=rotor::Model::read(raw)?;
        let elapsed=((time-a)/(z-a)).clamp(0.,1.)*dt;
        let angular=rotor::bound_at(rows,&model,elapsed,b,c)?;
        Some((model,angular))
    }else{None};
    let spatial=if time>a&&time<z&&!segment["spatialRigidWindow"].is_null(){
        let (raw,rows)=rigid::rows(&segment["spatialRigidWindow"],&segment["sourceClock"])?;
        let model=rigid::Model::read(raw)?;
        let elapsed=((time-a)/(z-a)).clamp(0.,1.)*dt;
        Some((model,rigid::piece_at(rows,model,elapsed,b,c)?,elapsed))
    }else{None};
    let mut maximum=0f64;
    for (index,vertex) in vertices.iter().enumerate(){
        b.charge(16,c)?;
        let source=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: complete collision position expressions")?;
        let actual=rendered(index)?;
        let rotor_position=if let Some((model,[angle,speed]))=rotor.as_ref().filter(|(m,_)|vertex["source"]["component"]==m.name){
            let mut original=[0.;3];
            for (world,term) in source.iter().enumerate(){
                let at=usize::try_from(term["index"].as_u64().ok_or("E_BINDING: original mounted vertex coordinate")?)?;
                let binding=bindings.get(at).ok_or("E_BINDING: original mounted direct coordinate identity")?;
                if term["op"]!="coordinate"||binding["id"]!=model.name||binding["vertex"]!=vertex["source"]["vertex"]||binding["axis"].as_u64()!=Some(world as u64){
                    return Err("E_BINDING: exact mounted rotor observation cannot use a substituted surface expression".into());
                }
                original[world]=real(&states[0]["coordinates"][at])?;
            }
            Some(rotor::project_bound(original,model,*angle,*speed,b,c)?.0)
        }else{None};
        let spatial_position=if let Some((model,hold,elapsed))=spatial.filter(|(m,_,_)|vertex["source"]["component"]==m.name){
            b.charge(376,c)?;
            let mut original=[0.;3];
            for (world,term) in source.iter().enumerate(){
                let at=usize::try_from(term["index"].as_u64().ok_or("E_BINDING: exact original spatial body direct XYZ coordinate")?)?;
                let binding=bindings.get(at).ok_or("E_BINDING: actual spatial body direct coordinate identity")?;
                if term["op"]!="coordinate"||binding["id"]!=model.name||binding["vertex"]!=vertex["source"]["vertex"]||
                    binding["axis"].as_u64()!=Some(world as u64)||binding["frame"]!="world"||binding["unit"]!="m"{
                    return Err("E_BINDING: exact rigid replay observation cannot use a substituted original surface expression".into());
                }
                original[world]=real(&states[0]["coordinates"][at])?;
            }
            Some(hold.observe(elapsed,model,original)?)
        }else{None};
        for axis in 0..3{
            let baseline=b.live_bytes;
            let bound=if let Some(pose)=spatial_position.or(rotor_position){Ok(pose[axis])}else{evaluate(&source[axis],&state,policy,b,c)};
            b.live_bytes=baseline;
            maximum=maximum.max(discrepancy(bound?,f64::from(actual[axis]),absolute,relative)?);
        }
    }
    b.reserve(4096)?;
    Ok(json!({"state":"observed-agreement","sampleSeconds":time,"clockInterval":[&times[low],&times[high]],
        "vertices":vertices.len(),"maxCoordinateDifferenceEnclosureMetres":maximum,"absoluteToleranceMetres":absolute,
        "relativeTolerance":relative,"comparison":if spatial.is_some(){
            "independent exact-clock spatial rigid half-hold evaluation for the body; directed collision expressions for other surfaces"
        }else{"all rendered world coordinates against bounded independent collision expressions"},
        "mountedRotorAnalyticObservation":rotor.is_some(),"spatialRigidObservation":spatial.is_some(),
        "continuousSurfaceEquivalence":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_world_expression_materialization_matches_independent_directed_source_sample(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let time=json!({"op":"time"});let q=json!({"op":"coordinate","index":0});
        let source=vec![json!({"op":"mul","args":[q,{"op":"cos","args":[time]}]}),
            json!(0.),json!({"op":"mul","args":[q,{"op":"sin","args":[time]}]})];
        let policy=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8});
        let actual=sample_authored_position(&source,&[1.5],0.5,&policy,&mut b,&c).unwrap();
        let q=|_|Ok(Range::exact(1.5));let v=|_|Ok(Range::exact(0.));
        let state=State{coordinate:&q,velocity:&v,time:Some(Range::exact(0.5))};
        for i in 0..3{
            let independent=evaluate(&source[i],&state,&policy,&mut b,&c).unwrap();
            assert!(discrepancy(independent,f64::from(actual[i]),1e-6,1e-6).is_ok());
        }
        assert!(discrepancy(evaluate(&source[2],&state,&policy,&mut b,&c).unwrap(),0.,1e-6,1e-6).is_err());
    }
    #[test]
    fn interior_motion_disagrees_with_a_rest_position_that_matches_endpoints(){
        let c=AtomicBool::new(false);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let bindings=json!([{"id":"moving"}]);
        let scene=json!({"timeline":{"times":[a,z],"duration":z,"coordinatePath":{
            "schema":"asterion.mechanical-coordinate-trajectory/1","bindings":bindings,"interpolation":"cubic-hermite",
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}],
            "states":[{"coordinates":[0.],"velocity":[4.]},{"coordinates":[0.],"velocity":[-4.]}]
        }}});
        let geometry=json!({"sourceBindings":bindings,"vertices":[{"position":[{"op":"coordinate","index":0},0.,0.]}]});
        let policy=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,"relative":1e-6,"absoluteMetres":1e-6});
        let sample=|time,x|verify(&scene,&geometry,time,&policy,|_|Ok([x,0.,0.]),&mut Budget::new(1<<20,1<<20),&c);
        assert!(sample(0.,0.).is_ok());
        assert!(sample(1.,0.).is_ok());
        assert!(sample(0.5,1.).is_ok());
        assert!(sample(0.5,0.).is_err());
    }
}

fn direct_world_coordinates(geometry:&Value,bindings:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let Some(vertices)=geometry["vertices"].as_array()else{return Ok(Vec::new());};
    b.reserve(u64::try_from(vertices.len())?.checked_mul(64).ok_or("E_LIMIT: direct world display scope")?)?;
    let mut matched=Vec::new();
    for vertex in vertices{
        b.charge(32,c)?;
        let Some(position)=vertex["position"].as_array().filter(|v|v.len()==3)else{continue;};
        let mut ids=[0usize;3];let mut exact=true;
        for (axis,term) in position.iter().enumerate(){
            if term["op"]!="coordinate"{exact=false;break;}
            let coordinate=usize::try_from(term["index"].as_u64().ok_or("E_BINDING: direct display coordinate index")?)?;
            let scope=bindings.get(coordinate).ok_or("E_BINDING: actual bound display coordinate")?;
            if scope["kind"]!="component"||scope["id"]!=vertex["source"]["component"]||scope["vertex"]!=vertex["source"]["vertex"]||
                scope["axis"].as_u64()!=Some(axis as u64)||scope["frame"]!="world"||scope["unit"]!="m"{
                exact=false;break;
            }
            ids[axis]=coordinate;
        }
        if exact{matched.extend(ids);}
    }
    matched.sort_unstable();matched.dedup();Ok(matched)
}
fn observe_display_interval(path:&Path<'_>,coordinates:&[usize],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut maximum=0f64;
    let extent=Range::interval(0.,1.);
    for &coordinate in coordinates{
        b.charge(96,c)?;
        // Use the entire exact solver cell, not a few maximum-looking
        // samples. The result only bounds the final binary32 cast; it does
        // not assert roundoff in the path evaluator or lighting response.
        let interval=path.value(coordinate,extent,false)?;
        if !interval.defined{return Err("E_BINDING: unresolved complete direct-world display range".into());}
        let absolute=interval.low.abs().max(interval.high.abs());
        if absolute>f64::from(f32::MAX){return Err("E_RANGE: direct-world surface may exceed display precision between retained keys".into());}
        let bound=Range::exact(absolute).mul(Range::exact(2f64.powi(-24))).add(Range::exact(f64::from(f32::from_bits(1))));
        if !bound.defined{return Err("E_BINDING: actual direct-world display conversion bound is unresolved".into());}
        maximum=maximum.max(bound.high);
    }
    Ok(maximum)
}

pub(crate) fn expression_pose_pins(track:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<[String;2]>{
    Ok([super::continuous::digest(track,b,c)?,super::continuous::digest(geometry,b,c)?])
}
pub(crate) fn sample_authored_position(terms:&[Value],q:&[f64],time:f64,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f32;3]>{
    if terms.len()!=3{return Err("E_SHAPE: original expression position extent".into());}
    let state=super::expression::State{coordinates:q,velocity:&[],time:Some(time)};
    let mut out=[0.;3];
    for (value,term) in out.iter_mut().zip(terms){
        let x=b.with_live_scope(|b|super::expression::scalar(term,state,policy,b,c))?;
        if x.abs()>f64::from(f32::MAX){return Err("E_RANGE: original expression position exceeds display precision".into());}
        *value=x as f32;
    }
    Ok(out)
}
/// Check every exact playback segment against the actual directed solver
/// witness that traversed the entire interval, not a producer's declared
/// frame count or an unrelated sample receipt.
pub(crate) fn verify_continuous_binding(timeline:&Value,certified:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    continuous_binding(timeline,certified,geometry,None,b,c)
}
pub(super) fn verify_event_intervals(timeline:&Value,certified:&Value,geometry:&Value,intervals:std::ops::Range<usize>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    continuous_binding(timeline,certified,geometry,Some(intervals),b,c)
}
fn continuous_binding(timeline:&Value,certified:&Value,geometry:&Value,requested:Option<std::ops::Range<usize>>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let track=&timeline["coordinatePath"];
    let times=timeline["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: complete rendered coordinate path")?;
    let states=track["states"].as_array().filter(|v|v.len()==times.len()).ok_or("E_BINDING: exact rendered coordinate states")?;
    let segments=track["segments"].as_array().filter(|v|v.len()+1==times.len()).ok_or("E_BINDING: exact rendered segment count")?;
    let certified=certified.as_array().filter(|v|v.len()==segments.len()).ok_or("E_BINDING: independently certified solver segment count")?;
    let coordinates=track["bindings"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: complete coordinate binding universe")?;
    let expected_kind=match track["interpolation"].as_str(){
        Some("linear")=>"linear-coordinate",Some("cubic-hermite")=>"cubic-hermite-coordinate",
        _=>return Err("E_BINDING: actual renderer coordinate basis".into()),
    };
    if track["schema"]!="asterion.mechanical-coordinate-trajectory/1"||track["bindings"]!=geometry["sourceBindings"]
        ||!same_rational(times.last().ok_or("E_CLOCK: final trajectory state")?,&timeline["duration"])?{
        return Err("E_BINDING: exact full renderer/collision binding universe and final clock".into());
    }
    let geometry_size=crate::native_program::value_bytes(geometry,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let count=coordinates.len();
    let full=requested.is_none();
    let intervals=requested.unwrap_or(0..segments.len());
    if intervals.start>=intervals.end||intervals.end>segments.len(){
        return Err("E_BINDING: actual continuous certificate step interval extent".into());
    }
    let direct=if full{direct_world_coordinates(geometry,coordinates,b,c)?}else{Vec::new()};
    let mut maximum_display_conversion=0f64;
    let mut rotor_segments=0usize;let mut previous_angle=None;
    let mut spatial_segments=0usize;let mut spatial_phase=None;let mut previous_spatial_model=None;
    let match_vectors=|a:&Value,z:&Value,b:&mut Budget|->Result<bool>{
        let a=a.as_array().filter(|v|v.len()==count).ok_or("E_BINDING: exact certified state vector")?;
        let z=z.as_array().filter(|v|v.len()==count).ok_or("E_BINDING: exact retained renderer state vector")?;
        for (x,y) in a.iter().zip(z){
            b.charge(8,c)?;
            if real(x)?!=real(y)?{return Ok(false);}
        }
        Ok(true)
    };
    // A repeating track may have actual interior impulses only when
    // the retained cyclic solver replays every cell and its seam closes
    // on the same native state without a boundary jump.
    let closure=&timeline["closure"];
    let bounded_cycle=timeline["periodic"]==true&&closure["method"]=="bounded-inward-event-hybrid-cycle-replay";
    let hybrid=timeline["periodic"]==true&&(closure["method"]=="exact-hybrid-cycle-replay"||bounded_cycle);
    if hybrid{
        let last=states.last().ok_or("E_BINDING: actual final hybrid phase state")?;
        if closure["converged"]!=true||closure["continuousVerification"]["state"]!="proved"
            ||closure["continuousVerification"]["hybridSeam"]["state"]!=if bounded_cycle{
                "exact-native-phase-with-proved-global-physical-replay"}else{"exact-same-native-phase"}
            ||(bounded_cycle&&(closure["continuousVerification"]["hybridSeam"]["globalPhysicalErrorBounded"]!=true||
                closure["continuousVerification"]["hybridSeam"]["physicalReplay"]["schema"]!="asterion.native-physical-hybrid-replay-proof/1"||
                closure["continuousVerification"]["hybridSeam"]["physicalReplay"]["state"]!="proved"||
                closure["continuousVerification"]["hybridSeam"]["physicalReplay"]["nonAccumulatingPhysicalSeam"]!=true))
            ||!match_vectors(&states[0]["coordinates"],&last["coordinates"],b)?
            ||!match_vectors(&states[0]["velocity"],&last["velocity"],b)?
            ||last.get("outgoingVelocity").is_some(){
            return Err("E_BINDING: repeating native impact track requires exact phase closure and no seam impulse".into());
        }
    }
    let impact=&timeline["initialContactImpact"];
    let recorded=&certified[0]["integration"]["initialContactImpact"];
    if impact!=recorded{return Err("E_BINDING: the rendered trajectory must preserve the actual solved initial impact witness".into());}
    if !impact.is_null(){
        if timeline["periodic"]==true||impact["state"]!="independently-observed-native-initial-normal-impulse"
            ||!same_rational(&impact["originalClock"],&times[0])?
            ||!match_vectors(&impact["actualPostImpactVelocity"],&states[0]["velocity"],b)?{
            return Err("E_BINDING: initial optical/geometry timeline does not start on the actual observed post-impact state".into());
        }
    }
    for index in intervals.clone(){
        b.charge(geometry_size.checked_add(256).ok_or("E_LIMIT: mechanical surface binding verification work")?,c)?;
        let segment=&segments[index];let proof=&certified[index]["continuousVerification"];
        let path=&proof["path"];let collision=&proof["geometry"];
        if proof["schema"]!="asterion.mechanical-continuous-verification/1"||proof["coverageComplete"]!=true||proof["state"]!="proved"
            ||collision["schema"]!="asterion.mechanical-collision-verification/1"||collision["coverageComplete"]!=true
            ||collision["state"]!="proved"||collision["geometry"]!=*geometry{
            return Err("E_BINDING: same independently checked complete surface universe is required over every segment".into());
        }
        let(a,dt)=super::clock_projection(&times[index],&times[index+1])?;
        if path["kind"]!=expected_kind||path["parameter"]!=json!([0.,1.])||real(&path["startTime"])?!=a
            ||real(&path["dt"])?!=dt||real(&segment["startTime"])?!=a||real(&segment["dt"])?!=dt
            ||path["sourceClock"]!=segment["sourceClock"]||path["sourceClock"]["units"]!="s"
            ||path["sourceClock"]["start"]!=times[index]||path["sourceClock"]["end"]!=times[index+1]{
            return Err("E_BINDING: actual solver and renderer segment clocks or interpolation differ".into());
        }
        let source_impulse=&certified[index]["integration"]["initialContactImpact"];
        if source_impulse!=&segment["contactImpulse"]{
            return Err("E_BINDING: exact signed contact impulse cannot be lost by the retained solver interval".into());
        }
        let integration=&certified[index]["integration"];
        let actual_rotor=&segment["immersedRotorWindow"];
        if actual_rotor!=&integration["immersedRotorWindow"]{
            return Err("E_BINDING: exact immersed rotor hold data was lost or substituted from the solved path".into());
        }
        if !actual_rotor.is_null(){
            if !full||expected_kind!="linear-coordinate"||timeline["periodic"]==true{
                return Err("E_SCOPE: local rotor holds do not certify another event basis or periodic seam".into());
            }
            let (raw,rows)=rotor::original_rows(actual_rotor,&segment["sourceClock"])?;
            let model=rotor::Model::read(raw)?;
            let mut cursor=0.;
            for row in rows{
                let p=rotor::read_row(row,&model,b,c)?;
                if p.start!=cursor||previous_angle.is_some_and(|s|p.begin!=s)||(previous_angle.is_none()&&p.begin[0]!=0.){
                    return Err("E_BINDING: actual mounted angular phases or hold clocks are not contiguous".into());
                }
                previous_angle=Some(p.finish);cursor=p.end;
            }
            if cursor!=dt{return Err("E_CLOCK: source rotor hold coverage does not match actual native interval".into());}
            rotor_segments=rotor_segments.checked_add(1).ok_or("E_LIMIT: exact mounted rotor trajectory segments")?;
        }
        let actual_spatial=&segment["spatialRigidWindow"];
        if actual_spatial!=&integration["spatialRigidWindow"]{
            return Err("E_BINDING: exact solved spatial pressure phases were lost or substituted in native replay".into());
        }
        if !actual_spatial.is_null(){
            if !full||expected_kind!="linear-coordinate"||timeline["periodic"]==true||!actual_rotor.is_null()||
                !source_impulse.is_null()||!segment["terminalContactImpulse"].is_null(){
                return Err("E_SCOPE: spatial pressure hold replay cannot reuse another solver event or a periodic closing basis".into());
            }
            let (raw,rows)=rigid::rows(actual_spatial,&segment["sourceClock"])?;
            if previous_spatial_model.is_some_and(|p|p!=raw){
                return Err("E_BINDING: actual original spatial pressure mapping changed across windows".into());
            }
            previous_spatial_model=Some(raw);
            let model=rigid::Model::read(raw)?;
            let mut cursor=0.;
            for row in rows{
                let p=rigid::Piece::read(row,model,b,c)?;
                if p.start!=cursor||spatial_phase.is_some_and(|old|p.initial!=old)||spatial_phase.is_none()&&!p.initial.initial(){
                    return Err("E_BINDING: actual spatial pressure holds do not retain exact native half- and whole-key continuity".into());
                }
                spatial_phase=Some(p.terminal);cursor=p.end;
            }
            if cursor!=dt{return Err("E_CLOCK: native spatial pressure holds do not cover the exact projected interval".into());}
            spatial_segments=spatial_segments.checked_add(1).ok_or("E_LIMIT: exact native spatial replay window count")?;
        }
        if segment["discoveredContactClock"]!=integration["discoveredImpactClock"]||
            segment["discoveredContactExecutionClock"]!=integration["discoveredImpactExecutionClock"]||
            segment["incomingBoundedInwardEvent"]!=integration["incomingBoundedInwardEvent"]||
            segment["boundedInwardEvent"]!=integration["boundedInwardEvent"]||
            segment["approachingDiscoveryCell"]!=integration["discoveredImpactSourceClock"]||
            segment["originalDiscoveryWindow"]!=integration["affineDiscoveryOriginalWindow"]{
            return Err("E_BINDING: actual discovered impact clock or original window changed".into());
        }
        if !integration["incomingBoundedInwardEvent"].is_null(){
            let event=&integration["incomingBoundedInwardEvent"];
            let before=index.checked_sub(1).and_then(|i|certified.get(i))
                .ok_or("E_BINDING: bounded inward execution has no actual approaching cell")?;
            if !integration["discoveredImpactClock"].is_null()||
                event["schema"]!="asterion.native-executed-bounded-inward-event/1"||
                event["executionClockIsPhysicalRoot"]!=false||
                event["incomingContinuousCollisionAndConstraintProof"]!=true||
                event["representativeImpulse"]!=*source_impulse||
                event!=&before["integration"]["boundedInwardEvent"]||
                !same_rational(&event["executionClock"],&times[index])?||
                !same_rational(&integration["discoveredImpactExecutionClock"],&times[index])?||
                before["integration"]["discoveredImpactSourceClock"]!=before["integration"]["sourceClock"]||
                before["integration"]["affineDiscoveryOriginalWindow"]!=integration["affineDiscoveryOriginalWindow"]||
                (timeline["periodic"]==true&&!bounded_cycle){
                return Err("E_BINDING: bounded physical root and actual representative impulse are not the same adjacent retained event".into());
            }
        }else if !integration["discoveredImpactExecutionClock"].is_null(){
            return Err("E_BINDING: numerical event clock lacks its independently executed physical-root receipt".into());
        }
        if !integration["discoveredImpactClock"].is_null(){
            let before=index.checked_sub(1).and_then(|i|certified.get(i))
                .ok_or("E_BINDING: discovered contact has no actual approaching segment")?;
            let original=&before["integration"]["discoveredImpactSourceClock"];
            if !same_rational(&integration["discoveredImpactClock"],&times[index])?||
                !same_rational(&original["start"],&times[index-1])?||
                !same_rational(&original["end"],&times[index])?||original["units"]!="s"||source_impulse.is_null()||
                before["integration"]["affineDiscoveryOriginalWindow"]!=integration["affineDiscoveryOriginalWindow"]{
                return Err("E_BINDING: discovered impact does not bind adjacent checked cells in the admitted source window".into());
            }
        }
        if !integration["affineDiscoveryOriginalWindow"].is_null(){
            let window=&integration["affineDiscoveryOriginalWindow"];
            let earlier=super::cycle::rational(&window["start"])?;let later=super::cycle::rational(&window["end"])?;
            let a=super::cycle::rational(&times[index])?;let z=super::cycle::rational(&times[index+1])?;
            let lt=|a:crate::operative::contracts::Rational,z:crate::operative::contracts::Rational|
                i128::from(a.numerator)*i128::from(z.denominator)<i128::from(z.numerator)*i128::from(a.denominator);
            if window["units"]!="s"||lt(a,earlier)||lt(later,z)||!lt(earlier,later){
                return Err("E_BINDING: actual automatic impact cell falls outside its original authored window".into());
            }
        }
        let terminal_impulse=&integration["terminalContactImpact"];
        let terminal_material=&integration["terminalMaterialFriction"];
        if &segment["terminalMaterialFriction"]!=terminal_material{
            return Err("E_BINDING: actual measured terminal Coulomb receipt was lost".into());
        }
        if !terminal_material.is_null()&&
            (!terminal_impulse.is_null()||timeline["periodic"]==true||
             !super::matches_material_friction_phase(terminal_material,&times[index+1],&states[index+1]["velocity"],
                 &states[index+1]["outgoingVelocity"])||
             !match_vectors(&certified[index]["state"]["velocity"],&states[index+1]["outgoingVelocity"],b)?){
            return Err("E_BINDING: measured material friction must retain independent incoming and outgoing phase tangents".into());
        }
        if &segment["terminalContactImpulse"]!=terminal_impulse{
            return Err("E_BINDING: actual terminal solver impulse was lost or replaced".into());
        }
        if !terminal_impulse.is_null(){
            let incoming=&integration["discoveredImpactSourceClock"];
            let window=&integration["affineDiscoveryOriginalWindow"];
            if (timeline["periodic"]==true&&(!hybrid||index+1==segments.len()))||terminal_impulse["terminalFlightBoundary"]!=true
                ||terminal_impulse["trajectoryStartsWithPostImpactState"]!=false
                ||terminal_impulse["state"]!="independently-observed-native-initial-normal-impulse"
                ||incoming!=&segment["sourceClock"]||window["units"]!="s"
                ||!same_rational(&window["end"],&times[index+1])?
                ||!same_rational(&terminal_impulse["originalClock"],&times[index+1])?
                ||!match_vectors(&terminal_impulse["originalVelocity"],&states[index+1]["velocity"],b)?
                ||!match_vectors(&terminal_impulse["actualPostImpactVelocity"],&states[index+1]["outgoingVelocity"],b)?
                ||certified.get(index+1).is_some_and(|next|!next["integration"]["initialContactImpact"].is_null()){
                return Err("E_BINDING: exact terminal material boundary must preserve both independent derivative states without double application".into());
            }
        }else if !integration["discoveredImpactSourceClock"].is_null(){
            let after=certified.get(index+1).ok_or("E_BINDING: discovered impact window lost the outgoing motion cell")?;
            let event=&integration["boundedInwardEvent"];
            if event.is_null(){
                if !same_rational(&after["integration"]["discoveredImpactClock"],&times[index+1])?{
                    return Err("E_BINDING: discovered impact window lost its exact material contact event".into());
                }
            }else if event!=&after["integration"]["incomingBoundedInwardEvent"]||
                !same_rational(&event["executionClock"],&times[index+1])?||
                !same_rational(&after["integration"]["discoveredImpactExecutionClock"],&times[index+1])?||
                event["representativeImpulse"]!=after["integration"]["initialContactImpact"]{
                return Err("E_BINDING: discovered physical event lost its executed numerical boundary".into());
            }
        }else if terminal_material.is_null()&&index+1==segments.len()&&states[index+1].get("outgoingVelocity").is_some(){
            return Err("E_BINDING: trailing derivative has no independently certified terminal event".into());
        }
        let outgoing=states[index].get("outgoingVelocity");
        if index>0{
            let previous_terminal=&certified[index-1]["integration"]["terminalContactImpact"];
            let previous_material=&certified[index-1]["integration"]["terminalMaterialFriction"];
            if (!previous_terminal.is_null()||!previous_material.is_null())&&!source_impulse.is_null(){
                return Err("E_BINDING: the same key cannot publish both terminal and initial impulses".into());
            }
            let boundary_impulse=if previous_terminal.is_null(){source_impulse}else{previous_terminal};
            if !previous_material.is_null(){
                if outgoing.is_none()||!boundary_impulse.is_null()||
                    !super::matches_material_friction_phase(previous_material,&times[index],&states[index]["velocity"],
                        &states[index]["outgoingVelocity"]){
                    return Err("E_BINDING: next verified segment must start from the actual corrected material velocity exactly once".into());
                }
            }else if let Some(outgoing)=outgoing{
                if (timeline["periodic"]==true&&!hybrid)||boundary_impulse["state"]!="independently-observed-native-initial-normal-impulse"
                    ||!same_rational(&boundary_impulse["originalClock"],&times[index])?
                    ||!match_vectors(&boundary_impulse["actualPostImpactVelocity"],outgoing,b)?
                    ||!match_vectors(&boundary_impulse["originalVelocity"],&states[index]["velocity"],b)?{
                    return Err("E_BINDING: one-sided native derivatives do not match independently observed impact phase states".into());
                }
            }else if !boundary_impulse.is_null(){return Err("E_BINDING: no outgoing native sample for retained impact".into());}
        }
        for (source,actual) in [("startCoordinates",&states[index]["coordinates"]),("endCoordinates",&states[index+1]["coordinates"]),
            ("startVelocity",outgoing.unwrap_or(&states[index]["velocity"])),("endVelocity",&states[index+1]["velocity"])]{
            if !match_vectors(&path[source],actual,b)?{
                return Err("E_BINDING: actual solver and renderer coordinate or derivative state differs".into());
            }
        }
        if !direct.is_empty(){
            let memory=b.live_bytes;
            let (q0,q1,v0,v1)=(vector(&states[index]["coordinates"],count,b)?,vector(&states[index+1]["coordinates"],count,b)?,
                vector(outgoing.unwrap_or(&states[index]["velocity"]),count,b)?,vector(&states[index+1]["velocity"],count,b)?);
            let actual=Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,dt,cubic:expected_kind=="cubic-hermite-coordinate"};
            let observation=observe_display_interval(&actual,&direct,b,c);
            drop((q0,q1,v0,v1));b.live_bytes=memory;
            maximum_display_conversion=maximum_display_conversion.max(observation?);
        }
    }
    if rotor_segments!=0&&rotor_segments!=intervals.len()||spatial_segments!=0&&spatial_segments!=intervals.len(){
        return Err("E_BINDING: mixed exact immersed path and unsupported coordinate trajectory".into());
    }
    let expression_components=geometry.get("expressionPoseComponents");
    let expression_pins=if full&&expression_components.is_some_and(|v|!v.is_null()){
        if rotor_segments!=0||spatial_segments!=0{
            return Err("E_SCOPE: original source expression display cannot replace specialized immersed pose laws".into());
        }
        Some(expression_pose_pins(track,geometry,b,c)?)
    }else{None};
    let expression_components=expression_components.map(|v|super::copy(v,b,c)).transpose()?;
    b.reserve(4096)?;
    Ok(json!({"complete":true,"segments":intervals.len(),"expressionPoseComponents":expression_components,
        "expressionPosePins":expression_pins,"coordinates":count,
        "verifiedStepInterval":[intervals.start,intervals.end],"coversWholeTrajectory":full,
        "scope":if rotor_segments!=0{"linear-liquid-collision-basis-with-separately-proved-original-mounted-rotor-rigid-trajectory"}
            else if spatial_segments!=0{"original-pair-collision-proof-is-for-chords; separate-spatial-rigid-numerical-replay-and-hydraulic-sphere-clearance"}
            else if full{"every-retained-renderer-coordinate-polynomial-matches-its-independently-certified-solver-cell"}
            else{"exact-requested-world-event-segments-match-their-independently-certified-solver-cells"},
        "worldSurfaceTransformEquivalence":"requires-renderer-binding-and-separate-surface-observation",
        "exactNativeImmersedRotorWindows":rotor_segments,"nativeSpatialRigidReplayWindows":spatial_segments,
        "spatialRigidCurvedPairCollisionEquivalenceClaimed":false,
        "directWorldDisplay":{"fullIntervalCoordinates":direct.len(),"maximumBinary32CastErrorMetres":
            (!direct.is_empty()&&rotor_segments==0&&spatial_segments==0).then_some(maximum_display_conversion),"pathEvaluatorRoundoffIncluded":false,"indirectSkinningIncluded":false},
        "rasterOrMaterialEquivalence":false}))
}

#[cfg(test)]
mod continuous_binding_tests{
    use super::*;
    #[test]
    fn exact_endpoints_do_not_hide_between_key_display_range_overflow(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let velocity=f64::from(f32::MAX)*16.;
        let bad=Path{previous:&[0.],previous_velocity:&[velocity],current:&[0.],current_velocity:&[-velocity],dt:1.,cubic:true};
        assert!(observe_display_interval(&bad,&[0],&mut b,&c).is_err());
        let good=Path{previous:&[0.],previous_velocity:&[2.],current:&[0.],current_velocity:&[-2.],dt:1.,cubic:true};
        assert!(observe_display_interval(&good,&[0],&mut b,&c).unwrap()>0.);
    }

    #[test]
    fn interior_impact_replays_distinct_incoming_and_outgoing_tangents_on_the_same_material_knot(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<21);
        let time=|n|json!({"numerator":n,"denominator":1});
        let a=time(0);let m=time(1);let z=time(2);
        let clock=|a:&Value,z:&Value|json!({"start":a,"end":z,"units":"s"});
        let contact=json!({"state":"independently-observed-native-initial-normal-impulse","originalClock":m,
            "originalVelocity":[-1.],"actualPostImpactVelocity":[0.5]});
        let geometry=json!({"sourceBindings":[{"id":"native-world-axis"}]});
        let mut timeline=json!({"times":[a,m,z],"duration":z,"periodic":false,"coordinatePath":{
            "schema":"asterion.mechanical-coordinate-trajectory/1","bindings":geometry["sourceBindings"],"interpolation":"cubic-hermite",
            "states":[{"coordinates":[2.],"velocity":[-1.]},{"coordinates":[1.],"velocity":[-1.],"outgoingVelocity":[0.5]},
                {"coordinates":[1.5],"velocity":[0.5]}],
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":clock(&a,&m)},
                {"startTime":1.,"dt":1.,"sourceClock":clock(&m,&z),"contactImpulse":contact}]}});
        let frame=|start:f64,q0:f64,q1:f64,v0:f64,v1:f64,clock:Value,receipt:&Value|json!({
            "integration":{"initialContactImpact":receipt},
            "continuousVerification":{"schema":"asterion.mechanical-continuous-verification/1","coverageComplete":true,"state":"proved",
                "geometry":{"schema":"asterion.mechanical-collision-verification/1","coverageComplete":true,"state":"proved","geometry":geometry},
                "path":{"kind":"cubic-hermite-coordinate","parameter":[0.,1.],"startTime":start,"dt":1.,"sourceClock":clock,
                    "startCoordinates":[q0],"endCoordinates":[q1],"startVelocity":[v0],"endVelocity":[v1]}}});
        let solver=json!([frame(0.,2.,1.,-1.,-1.,clock(&a,&m),&Value::Null),
            frame(1.,1.,1.5,0.5,0.5,clock(&m,&z),&contact)]);
        assert_eq!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).unwrap()["complete"],true);
        timeline["coordinatePath"]["states"][1]["outgoingVelocity"]=json!([-1.]);
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).is_err());

        let mut terminal=contact.clone();
        terminal["terminalFlightBoundary"]=json!(true);
        terminal["trajectoryStartsWithPostImpactState"]=json!(false);
        timeline["coordinatePath"]["states"][1]["outgoingVelocity"]=json!([0.5]);
        timeline["coordinatePath"]["segments"][0]["approachingDiscoveryCell"]=clock(&a,&m);
        timeline["coordinatePath"]["segments"][0]["originalDiscoveryWindow"]=clock(&a,&m);
        timeline["coordinatePath"]["segments"][0]["terminalContactImpulse"]=terminal.clone();
        timeline["coordinatePath"]["segments"][1]["contactImpulse"]=Value::Null;
        let mut solver=solver;
        solver[0]["integration"]["terminalContactImpact"]=terminal;
        solver[0]["integration"]["discoveredImpactSourceClock"]=clock(&a,&m);
        solver[0]["integration"]["affineDiscoveryOriginalWindow"]=clock(&a,&m);
        solver[1]["integration"]["initialContactImpact"]=Value::Null;
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).is_ok());
        solver[1]["continuousVerification"]["path"]["startVelocity"]=json!([-1.]);
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).is_err());
        solver.as_array_mut().unwrap().truncate(1);
        timeline["duration"]=m;
        timeline["times"].as_array_mut().unwrap().truncate(2);
        timeline["coordinatePath"]["states"].as_array_mut().unwrap().truncate(2);
        timeline["coordinatePath"]["segments"].as_array_mut().unwrap().truncate(1);
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).is_ok());
        timeline["coordinatePath"]["states"][1]["outgoingVelocity"]=json!([-1.]);
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&c).is_err());
    }

    #[test]
    fn exact_matching_endpoint_positions_do_not_bind_a_changed_cubic_derivative(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,1<<21);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let clock=json!({"start":a,"end":z,"units":"s"});
        let geometry=json!({"sourceBindings":[{"id":"native-surface-axis"}]});
        let mut timeline=json!({"times":[a,z],"duration":{"numerator":2,"denominator":2},"coordinatePath":{
            "schema":"asterion.mechanical-coordinate-trajectory/1","bindings":geometry["sourceBindings"],"interpolation":"cubic-hermite",
            "states":[{"coordinates":[0.],"velocity":[2.]},{"coordinates":[0.],"velocity":[-2.]}],
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":clock}]}});
        let solver=json!([{"continuousVerification":{"schema":"asterion.mechanical-continuous-verification/1",
            "coverageComplete":true,"state":"proved",
            "geometry":{"schema":"asterion.mechanical-collision-verification/1","coverageComplete":true,"state":"proved","geometry":geometry},
            "path":{"kind":"cubic-hermite-coordinate","parameter":[0.,1.],"startTime":0.,"dt":1.,"sourceClock":clock,
                "startCoordinates":[0.],"endCoordinates":[0.],"startVelocity":[2.],"endVelocity":[-2.]}}}]);
        assert_eq!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&cancel).unwrap()["complete"],true);
        timeline["coordinatePath"]["states"][1]["velocity"]=json!([-1.]);
        assert!(verify_continuous_binding(&timeline,&solver,&geometry,&mut b,&cancel).is_err());
    }
}
