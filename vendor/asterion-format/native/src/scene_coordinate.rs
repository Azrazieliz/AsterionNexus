//! Playback of the actual retained mechanical coordinate path. The endpoint
//! values, derivatives and integration dt are retained as binary64, instead
//! of being replaced by separately inferred quaternion or surface keyframes.
use super::{check,Instance,Node,Property,RetainedScene,Result,Value};
use crate::owned_mechanics::{rotor_replay as rotor,spatial_rigid_replay as rigid};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[derive(Clone)]struct JointBinding{node:usize,property:Property,axis:usize,coordinate:usize}
#[derive(Clone,Copy)]struct AxisLift{axis:usize,coordinate:usize,maximum:f64}
#[derive(Clone,Copy)]struct LogFactor{indices:[Option<usize>;3],radius:f64}
#[derive(Clone)]
struct RotorPath{pivot:[f64;3],axis:usize,vertices:Vec<([usize;3],[f64;3])>,windows:Vec<Vec<rotor::Piece>>}
#[derive(Clone)]
struct RigidPath{centre:[f64;3],vertices:Vec<([usize;3],[f64;3])>,windows:Vec<Vec<rigid::Piece>>}
#[derive(Clone)]pub(super) struct Track{
    coordinates:Vec<Vec<f64>>,velocities:Vec<Vec<f64>>,outgoing:Vec<Option<Vec<f64>>>,dt:Vec<f64>,times:Vec<f64>,cubic:bool,rotor:Option<RotorPath>,rigid:Option<RigidPath>,
    joints:Vec<JointBinding>,log_joints:BTreeMap<usize,[Option<usize>;3]>,lift_joints:BTreeMap<usize,AxisLift>,chain_joints:BTreeMap<usize,[LogFactor;2]>,surfaces:BTreeMap<(usize,usize),Vec<[usize;3]>>,dimension:usize,
}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: actual retained mechanical scalar".into())}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual coordinate identity index")?)?)}
fn reserve(bytes:&mut usize,amount:usize,limit:usize)->Result<()>{*bytes=bytes.checked_add(amount).filter(|v|*v<=limit).ok_or("E_LIMIT: retained coordinate trajectory memory")?;Ok(())}
fn chart_increment(delta:[f64;3],radius:f64)->Result<[f64;4]>{
    let [x,y,z]=delta.map(|v|v*0.5);
    let half=x.hypot(y).hypot(z);
    if !half.is_finite()||!radius.is_finite()||radius<=0.||radius>std::f64::consts::PI||half>=radius*0.5{
        return Err("E_SCOPE: retained local rotation exceeds its signed finite logarithm chart".into());
    }
    let sinc=if half==0.{1.}else{libm::sin(half)/half};
    Ok([x*sinc,y*sinc,z*sinc,libm::cos(half)])
}
fn chart_rotation(base:[f32;4],delta:[f64;3])->Result<[f32;4]>{
    multiply_rotation(base,chart_increment(delta,std::f64::consts::PI)?)
}
fn lifted_rotation(base:[f32;4],axis:usize,angle:f64,maximum:f64)->Result<[f32;4]>{
    if axis>=3||!angle.is_finite()||!maximum.is_finite()||maximum<=0.||angle.abs()>maximum{
        return Err("E_SCOPE: actual retained unwrapped joint exceeds its signed fixed-axis lift".into());
    }
    let half=angle*0.5;
    let mut increment=[0.,0.,0.,libm::cos(half)];
    increment[axis]=libm::sin(half);
    multiply_rotation(base,increment)
}
fn quaternion_product(base:[f64;4],increment:[f64;4])->Result<[f64;4]>{
    let [x,y,z,w]=increment;
    let [a,b,c,d]=base;
    let result=[d*x+a*w+b*z-c*y,d*y+b*w+c*x-a*z,d*z+c*w+a*y-b*x,d*w-a*x-b*y-c*z];
    if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual local rotation-log playback".into());}
    Ok(result)
}
fn multiply_rotation(base:[f32;4],increment:[f64;4])->Result<[f32;4]>{
    Ok(quaternion_product(base.map(f64::from),increment)?.map(|v|v as f32))
}
fn log_chain(base:[f32;4],deltas:[[f64;3];2],radii:[f64;2])->Result<[f32;4]>{
    let first=quaternion_product(base.map(f64::from),chart_increment(deltas[0],radii[0])?)?;
    Ok(quaternion_product(first,chart_increment(deltas[1],radii[1])?)?.map(|v|v as f32))
}
#[cfg(test)]
#[test]
fn retained_terminal_impact_requires_its_actual_clock_and_both_one_sided_states(){
    let clock=serde_json::json!({"numerator":1,"denominator":1});
    let before=serde_json::json!([-2.]);let after=serde_json::json!([2.]);
    let impulse=serde_json::json!({"state":"independently-observed-native-initial-normal-impulse",
        "trajectoryStartsWithPostImpactState":false,"terminalFlightBoundary":true,
        "originalClock":clock,"originalVelocity":before,"actualPostImpactVelocity":after});
    assert!(exact_terminal_impulse(&impulse,&clock,&before,&after));
    assert!(!exact_terminal_impulse(&impulse,&clock,&after,&after));
}
fn exact_terminal_impulse(value:&Value,clock:&Value,incoming:&Value,outgoing:&Value)->bool{
    value["state"]=="independently-observed-native-initial-normal-impulse"&&
        value["trajectoryStartsWithPostImpactState"]==false&&value["terminalFlightBoundary"]==true&&
        value["originalClock"]==*clock&&value["originalVelocity"]==*incoming&&
        value["actualPostImpactVelocity"]==*outgoing
}
impl Track{
    pub fn load(value:&Value,times:&[f64],exact_times:&Value,parts:&[&Value],instances:&[Instance],native_joints:&[Value],names:&BTreeMap<&str,usize>,joint_start:usize,nodes:&[Node],bytes:&mut usize,limit:usize,c:&AtomicBool,admit:&dyn Fn(u64)->Result<()>)->Result<Self>{
        if value["schema"]!="asterion.mechanical-coordinate-trajectory/1"{return Err("E_TYPE: actual native coordinate trajectory schema".into());}
        let cubic=match value["interpolation"].as_str(){Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err("E_CAPABILITY: actual mechanical coordinate interpolation".into())};
        let states=value["states"].as_array().filter(|v|v.len()==times.len()&&v.len()>=2).ok_or("E_SHAPE: actual mechanical coordinate key extent")?;
        let bindings=value["bindings"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual mechanical coordinate bindings")?;let dimension=bindings.len();
        let cells=states.len().checked_mul(dimension).ok_or("E_LIMIT: retained coordinate cell extent")?;
        reserve(bytes,cells.checked_mul(16).and_then(|v|v.checked_add(states.len().checked_mul(128)?)).and_then(|v|v.checked_add(bindings.len().checked_mul(256)?)).ok_or("E_LIMIT: actual phase-space retention")?,limit)?;
        let mut coordinates=Vec::new();let mut velocities=Vec::new();coordinates.try_reserve_exact(states.len())?;velocities.try_reserve_exact(states.len())?;
        for state in states{admit(16)?;let mut columns=Vec::new();columns.try_reserve_exact(2)?;
            for name in["coordinates","velocity"]{let source=state[name].as_array().filter(|v|v.len()==dimension).ok_or("E_SHAPE: actual coordinate/velocity state extent")?;
                let mut row=Vec::new();row.try_reserve_exact(dimension)?;
                for block in source.chunks(4096){check(c)?;admit((block.len()as u64)*16)?;
                    for item in block{row.push(real(item)?);}}columns.push(row);}
            velocities.push(columns.pop().ok_or("E_INVARIANT: retained velocity column")?);coordinates.push(columns.pop().ok_or("E_INVARIANT: retained coordinate column")?);
        }
        let segments=value["segments"].as_array().filter(|v|v.len()+1==states.len()).ok_or("E_SHAPE: one actual numerical mapping per source interval")?;
        let mut outgoing=Vec::new();outgoing.try_reserve_exact(segments.len())?;
        for (i,segment) in segments.iter().enumerate(){
            admit(48)?;let impact=&segment["contactImpulse"];
            let incoming=&segment["incomingBoundedInwardEvent"];
            if !incoming.is_null(){
                let previous=i.checked_sub(1).and_then(|j|segments.get(j))
                    .ok_or("E_BINDING: actual bounded event requires its retained approaching segment")?;
                if previous["boundedInwardEvent"]!=*incoming||
                    incoming["schema"]!="asterion.native-executed-bounded-inward-event/1"||
                    incoming["executionClockIsPhysicalRoot"]!=false||
                    incoming["executionClock"]!=segment["sourceClock"]["start"]||
                    incoming["representativeImpulse"]!=*impact||
                    segment["discoveredContactClock"]!=Value::Null||
                    segment["discoveredContactExecutionClock"]!=incoming["executionClock"]{
                    return Err("E_BINDING: renderer must retain the actual event and its separate numerical clock".into());
                }
            }else if !segment["discoveredContactExecutionClock"].is_null(){
                return Err("E_BINDING: numerical contact key has no actual bounded event receipt".into());
            }
            if !segment["boundedInwardEvent"].is_null(){
                if segments.get(i+1).is_none_or(|next|next["incomingBoundedInwardEvent"]!=segment["boundedInwardEvent"]){
                    return Err("E_BINDING: bounded contact event has no actual outgoing numerical segment".into());
                }
            }
            let previous_material=i.checked_sub(1).map(|p|&segments[p]["terminalMaterialFriction"]);
            let has_material=previous_material.is_some_and(|v|!v.is_null());
            let previous_terminal=i.checked_sub(1).map(|p|&segments[p]["terminalContactImpulse"]);
            let has_terminal=previous_terminal.is_some_and(|v|!v.is_null());
            if has_terminal&&(has_material||!impact.is_null()){
                return Err("E_BINDING: retained clock cannot apply its terminal event twice".into());
            }
            let changed=states[i].get("outgoingVelocity");
            if let Some(raw)=changed{
                let material=previous_material.is_some_and(|v|impact.is_null()&&
                    crate::owned_mechanics::matches_material_friction_phase(v,&segment["sourceClock"]["start"],&states[i]["velocity"],raw));
                let terminal=previous_terminal.is_some_and(|v|exact_terminal_impulse(v,&segment["sourceClock"]["start"],
                    &states[i]["velocity"],raw));
                let kinetic=i>0&&!has_material&&!has_terminal&&impact["state"]=="independently-observed-native-initial-normal-impulse"&&
                    impact["originalClock"]==segment["sourceClock"]["start"]&&impact["originalVelocity"]==states[i]["velocity"]&&
                    raw==&impact["actualPostImpactVelocity"];
                if !material&&!terminal&&!kinetic{
                    return Err("E_BINDING: one-sided native tangent requires its actual retained impact and original phase state".into());
                }
                let row=raw.as_array().filter(|v|v.len()==dimension).ok_or("E_SHAPE: actual native one-sided phase tangent")?;
                reserve(bytes,dimension.checked_mul(8).ok_or("E_LIMIT: actual one-sided native tangent")?,limit)?;
                let mut acquired=Vec::new();acquired.try_reserve_exact(dimension)?;
                for v in row{admit(16)?;acquired.push(v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: finite retained outgoing tangent")?);}
                outgoing.push(Some(acquired));
            }else{
                if has_material||has_terminal||i>0&&!impact.is_null()||i==0&&!impact.is_null()&&impact["actualPostImpactVelocity"]!=states[i]["velocity"]{
                    return Err("E_BINDING: native track cannot hide an authored impulse from the outgoing tangent".into());
                }
                outgoing.push(None);
            }
        }
        if let (Some(last),Some(segment))=(states.last(),segments.last()){
            let material=&segment["terminalMaterialFriction"];
            let impulse=&segment["terminalContactImpulse"];
            let changed=last.get("outgoingVelocity");
            if changed.is_some()||!material.is_null()||!impulse.is_null(){
                let key=&segment["sourceClock"]["end"];
                let original=&last["velocity"];
                let admitted=changed.is_some_and(|value|{
                    (impulse.is_null()&&crate::owned_mechanics::matches_material_friction_phase(material,key,original,value))||
                    (material.is_null()&&exact_terminal_impulse(impulse,key,original,value))
                });
                if !admitted{return Err("E_BINDING: terminal derivative requires its one actual original boundary impulse".into());}
                let row=last["outgoingVelocity"].as_array().filter(|v|v.len()==dimension)
                    .ok_or("E_SHAPE: actual final outgoing event tangent")?;
                for v in row{admit(16)?;real(v)?;}
            }
        }

        reserve(bytes,segments.len().checked_mul(8).and_then(|v|v.checked_add(times.len().checked_mul(8)?)).ok_or("E_LIMIT: coordinate clock admission")?,limit)?;
        let exact=exact_times.as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: exact coordinate source clock")?;let mut dt=Vec::new();dt.try_reserve_exact(segments.len())?;
        for(index,segment)in segments.iter().enumerate(){admit(128)?;let step=real(&segment["dt"])?;
            let(projected_start,projected_dt)=crate::owned_mechanics::clock_projection(&exact[index],&exact[index+1])?;
            if step<=0.||segment["sourceClock"]["units"]!="s"||segment["sourceClock"]["start"]!=exact[index]||segment["sourceClock"]["end"]!=exact[index+1]
                ||real(&segment["startTime"])?!=times[index]||projected_start!=times[index]||step!=projected_dt{return Err("E_CLOCK: actual coordinate segment must bind the same exact retained source interval".into());}dt.push(step);
        }
        let mut joints=Vec::new();joints.try_reserve_exact(bindings.len())?;let mut log_joints=BTreeMap::<usize,[Option<usize>;3]>::new();let mut lift_joints=BTreeMap::<usize,AxisLift>::new();let mut chain_joints=BTreeMap::<usize,[LogFactor;2]>::new();let mut surfaces=BTreeMap::<(usize,usize),Vec<[usize;3]>>::new();let mut used=BTreeSet::new();
        for(coordinate,binding)in bindings.iter().enumerate(){admit(64)?;let axis=index(&binding["axis"])?;
            match binding["kind"].as_str(){
                Some("joint")=>{let id=binding["id"].as_str().ok_or("E_IDENTITY: mechanical joint binding")?;
                    let joint=*names.get(id).ok_or("E_SCOPE: mechanical joint binding")?;
                    let node=joint_start.checked_add(joint).ok_or("E_LIMIT: mechanical joint node")?;
                    if node>=nodes.len(){return Err("E_SCOPE: actual mechanical rig node".into());}
                    if binding["path"]=="rotation-axis-lift"{
                        let source=native_joints.get(joint).ok_or("E_BINDING: original native joint rotation lift")?;
                        let grant=&source["rotationAxisLift"];
                        let maximum=real(&binding["maximumAbsRadians"])?;
                        if axis>=3||binding["frame"]!="local"||binding["unit"]!="rad"||grant["schema"]!="asterion.native-joint-axis-lift/1"
                            ||grant["axis"]!=binding["axis"]||grant["maximumAbsRadians"]!=binding["maximumAbsRadians"]||maximum<=0.
                            ||!source["limits"].is_null(){
                            return Err("E_BINDING: actual lifted rotation does not match the retained joint's authorized fixed-axis range".into());
                        }
                        if lift_joints.insert(node,AxisLift{axis,coordinate,maximum}).is_some(){
                            return Err("E_CONFLICT: more than one owned unwrapped axis for the same native joint".into());
                        }
                        continue;
                    }
                    if binding["path"]=="rotation-log-factor"{
                        let source=native_joints.get(joint).ok_or("E_BINDING: original native joint rotation factors")?;
                        let grant=source["rotationLogFactors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual ordered native rotation factor catalog")?;
                        let factor=index(&binding["factor"])?;
                        if axis>=3||factor>=2||binding["frame"]!="local"||binding["unit"]!="rad"||!source["limits"].is_null()
                            ||grant[factor]["maximumRadiusRadians"]!=binding["maximumRadiusRadians"]{
                            return Err("E_BINDING: actual factor coordinate is outside its original joint's signed chart".into());
                        }
                        let mut local=[LogFactor{indices:[None;3],radius:0.};2];
                        for(i,scope)in grant.iter().enumerate(){
                            let radius=real(&scope["maximumRadiusRadians"])?;
                            if scope["schema"]!="asterion.native-local-rotation-factor/1"||index(&scope["factor"])?!=i
                                ||radius<=0.||radius>std::f64::consts::PI{
                                return Err("E_BINDING: finite bounded ordered local rotation factors".into());
                            }
                            local[i].radius=radius;
                        }
                        if chain_joints.entry(node).or_insert(local)[factor].indices[axis].replace(coordinate).is_some(){
                            return Err("E_CONFLICT: repeated actual native rotation-factor coordinate".into());
                        }
                        continue;
                    }
                    if binding["path"]=="rotation-log"{
                        if axis>=3||binding["frame"]!="local"||binding["unit"]!="rad"{
                            return Err("E_UNITS: actual local rotation-log coordinates in radians".into());
                        }
                        if log_joints.entry(node).or_insert([None;3])[axis].replace(coordinate).is_some(){
                            return Err("E_CONFLICT: repeated actual native rotation-log coordinate".into());
                        }
                        continue;
                    }
                    let property=match binding["path"].as_str(){Some("translation")=>Property::Translation,Some("rotation")=>Property::Rotation,Some("scale")=>Property::Scale,_=>return Err("E_CAPABILITY: actual mechanical joint coordinate kind".into())};
                    if axis>=if property==Property::Rotation{4}else{3}||binding["frame"]!="local"||binding["unit"]!=if property==Property::Translation{"m"}else{"unit"}{return Err("E_UNITS: actual mechanical local joint coordinate".into());}
                    if !used.insert((node,property as u8,axis)){return Err("E_CONFLICT: repeated actual mechanical joint coordinate".into());}joints.push(JointBinding{node,property,axis,coordinate});
                },
                Some("component")=>{let id=binding["id"].as_str().ok_or("E_IDENTITY: actual final surface binding")?;
                    admit((parts.len()as u64).checked_mul(16).ok_or("E_LIMIT: mechanical component lookup work")?)?;let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==id);
                    let(part,_) = matching.next().ok_or("E_SCOPE: actual final surface component")?;if matching.next().is_some(){return Err("E_CONFLICT: ambiguous actual final surface component".into());}
                    let instance=instances.get(part).ok_or("E_SCOPE: actual final surface instance")?;let vertex=index(&binding["vertex"])?;
                    if axis>=3||vertex>=instance.geometry.positions.len()||binding["frame"]!="world"||binding["unit"]!="m"{return Err("E_UNITS: actual final world-space mechanical surface coordinate".into());}
                    let key=(instance.node,instance.primitive);if !surfaces.contains_key(&key){reserve(bytes,instance.geometry.positions.len().checked_mul(std::mem::size_of::<[usize;3]>()).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: full mechanical surface binding")?,limit)?;
                        admit((instance.geometry.positions.len()as u64).checked_mul(12).ok_or("E_LIMIT: mechanical surface indexing work")?)?;
                        surfaces.insert(key,vec![[usize::MAX;3];instance.geometry.positions.len()]);}
                    let row=&mut surfaces.get_mut(&key).ok_or("E_INVARIANT: admitted actual mechanical surface")?[vertex];if row[axis]!=usize::MAX{return Err("E_CONFLICT: repeated final mechanical surface coordinate".into());}row[axis]=coordinate;
                },_=>return Err("E_CAPABILITY: retained mechanical coordinate target".into()),
            }
        }
        if joints.iter().any(|b|b.property==Property::Rotation&&(log_joints.contains_key(&b.node)||lift_joints.contains_key(&b.node)||chain_joints.contains_key(&b.node)))
            ||lift_joints.keys().any(|node|log_joints.contains_key(node))
            ||chain_joints.keys().any(|node|log_joints.contains_key(node)||lift_joints.contains_key(node)){
            return Err("E_CONFLICT: a retained joint cannot combine raw rotation, a local log chart and a fixed-axis lift".into());
        }
        if surfaces.values().any(|rows|rows.iter().flatten().any(|value|*value==usize::MAX)){return Err("E_INCOMPLETE: final world surface requires its complete actual vertex/axis correspondence".into());}
        let rotor=if segments.iter().any(|v|!v["immersedRotorWindow"].is_null()){
            if cubic{return Err("E_BINDING: exact immersed rotor has no cubic coordinate substitute".into());}
            let model_wire=&segments[0]["immersedRotorWindow"]["model"];
            let model=rotor::Model::read(model_wire)?;
            let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==model.name);
            let (part,_)=matching.next().ok_or("E_BINDING: actual mounted renderer surface")?;
            if matching.next().is_some(){return Err("E_BINDING: mounted renderer surface is ambiguous".into());}
            let instance=instances.get(part).ok_or("E_BINDING: original mounted instance")?;
            let indices=surfaces.get(&(instance.node,instance.primitive)).ok_or("E_BINDING: complete mounted renderer surface binding")?;
            reserve(bytes,indices.len().checked_mul(64).and_then(|v|v.checked_add(segments.len().checked_mul(32)?))
                .ok_or("E_LIMIT: actual mounted rotor replay vertices and window extent")?,limit)?;
            let mut vertices=Vec::new();vertices.try_reserve_exact(indices.len())?;
            for &ids in indices{admit(96)?;vertices.push((ids,ids.map(|i|coordinates[0][i])));}
            let mut windows=Vec::new();windows.try_reserve_exact(segments.len())?;
            let mut phase=None;
            for (i,segment) in segments.iter().enumerate(){
                let (scope,rows)=rotor::original_rows(&segment["immersedRotorWindow"],&segment["sourceClock"])?;
                if scope!=model_wire{return Err("E_BINDING: mounted rotor playback law changed across keys".into());}
                reserve(bytes,rows.len().checked_mul(128).ok_or("E_LIMIT: actual across-key rotor hold extent")?,limit)?;
                let mut pieces=Vec::new();pieces.try_reserve_exact(rows.len())?;
                let mut end=0.;
                for raw in rows{
                    admit(8192)?;
                    let mut proof=crate::owned_inference::Budget::new(1<<15,8192);
                    let p=rotor::read_row(raw,&model,&mut proof,c)?;
                    if p.start!=end||phase.is_some_and(|s|p.begin!=s)||(phase.is_none()&&p.begin[0]!=0.){
                        return Err("E_BINDING: original immersed rotor angular holds are not contiguous".into());
                    }
                    phase=Some(p.finish);end=p.end;pieces.push(p);
                }
                if end!=dt[i]{return Err("E_CLOCK: mounted rotor holds do not cover the exact native window".into());}
                let angle=phase.ok_or("E_BINDING: original mounted rotor terminal angle")?[0];
                for &(ids,point) in &vertices{
                    admit(192)?;
                    let z=rotor::project(point,model.pivot,model.axis,angle);
                    if (0..3).any(|k|!z[k].is_finite()||(z[k]-coordinates[i+1][ids[k]]).abs()>model.projection_error){
                        return Err("E_BINDING: actual mounted rotor rendered key and original mechanics disagree".into());
                    }
                }
                windows.push(pieces);
            }
            Some(RotorPath{pivot:model.pivot,axis:model.axis,vertices,windows})
        }else{None};
        let rigid=if segments.iter().any(|v|!v["spatialRigidWindow"].is_null()){
            if cubic||rotor.is_some(){return Err("E_BINDING: solved spatial pressure holds cannot use cubic coordinates or another immersed trajectory".into());}
            let model_wire=&segments[0]["spatialRigidWindow"]["model"];
            let model=rigid::Model::read(model_wire)?;
            let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==model.name);
            let (part,_)=matching.next().ok_or("E_BINDING: exact native solved spatial renderer surface")?;
            if matching.next().is_some(){return Err("E_BINDING: duplicate native spatial renderer surface identity".into());}
            let instance=instances.get(part).ok_or("E_BINDING: actual spatial renderer instance")?;
            let layout=surfaces.get(&(instance.node,instance.primitive)).ok_or("E_BINDING: complete original spatial body vertex binding")?;
            reserve(bytes,layout.len().checked_mul(96).and_then(|v|v.checked_add(segments.len().checked_mul(32)?))
                .ok_or("E_LIMIT: actual native spatial replay vertices and window storage")?,limit)?;
            let mut vertices=Vec::new();vertices.try_reserve_exact(layout.len())?;
            for &ids in layout{
                admit(128)?;
                let point=ids.map(|i|coordinates[0][i]);
                model.original_point(point)?;
                vertices.push((ids,point));
            }
            let mut windows=Vec::new();windows.try_reserve_exact(segments.len())?;
            let mut phase=None;
            for (i,segment) in segments.iter().enumerate(){
                let (scope,rows)=rigid::rows(&segment["spatialRigidWindow"],&segment["sourceClock"])?;
                if scope!=model_wire{return Err("E_BINDING: original spatial sphere and pose law changed across source keys".into());}
                reserve(bytes,rows.len().checked_mul(std::mem::size_of::<rigid::Piece>()).ok_or("E_LIMIT: retained spatial pressure hold extent")?,limit)?;
                let mut pieces=Vec::new();pieces.try_reserve_exact(rows.len())?;
                let mut cursor=0.;
                for raw in rows{
                    admit(2200)?;
                    let mut proof=crate::owned_inference::Budget::new(1<<15,2200);
                    let piece=rigid::Piece::read(raw,model,&mut proof,c)?;
                    if piece.start!=cursor||phase.is_some_and(|old|old!=piece.initial)||phase.is_none()&&!piece.initial.initial(){
                        return Err("E_BINDING: original native spatial half-hold phases do not join exactly".into());
                    }
                    cursor=piece.end;phase=Some(piece.terminal);pieces.push(piece);
                }
                if cursor!=dt[i]{return Err("E_CLOCK: spatial pressure holds do not cover exact native source interval".into());}
                let phase=phase.ok_or("E_BINDING: actual terminal spatial replay phase")?;
                for &(ids,point) in &vertices{
                    admit(240)?;
                    let end=phase.project(point,model.centre)?;
                    if (0..3).any(|k|(end[k]-coordinates[i+1][ids[k]]).abs()>model.projection){
                        return Err("E_BINDING: actual rigidly transformed native source key and rendered vertex disagree".into());
                    }
                }
                windows.push(pieces);
            }
            Some(RigidPath{centre:model.centre,vertices,windows})
        }else{None};
        admit(times.len()as u64)?;
        Ok(Self{coordinates,velocities,outgoing,dt,times:times.to_vec(),cubic,rotor,rigid,joints,log_joints,lift_joints,chain_joints,surfaces,dimension})
    }
    pub fn sample(&self,time:f64,c:&AtomicBool)->Result<Vec<f64>>{
        check(c)?;let lower=self.times.partition_point(|t|*t<=time).saturating_sub(1).min(self.times.len()-1);let upper=(lower+1).min(self.times.len()-1);
        let mut result=Vec::new();result.try_reserve_exact(self.dimension)?;
        if lower==upper{result.extend_from_slice(&self.coordinates[lower]);return Ok(result);}
        let u=((time-self.times[lower])/(self.times[upper]-self.times[lower])).clamp(0.,1.);let u2=u*u;let u3=u2*u;
        let start_velocity=self.outgoing[lower].as_ref().unwrap_or(&self.velocities[lower]);
        for index in 0..self.dimension{if index%4096==0{check(c)?;}let a=self.coordinates[lower][index];let z=self.coordinates[upper][index];let value=if self.cubic{
                (2.*u3-3.*u2+1.)*a+(u3-2.*u2+u)*self.dt[lower]*start_velocity[index]
                    +(3.*u2-2.*u3)*z+(u3-u2)*self.dt[lower]*self.velocities[upper][index]
            }else if a==z||u==0.{a}else if u==1.{z}else{(1.-u)*a+u*z};if !value.is_finite(){return Err("E_MATERIALIZATION: retained mechanical path overflow".into());}result.push(value);
        }
        if let Some(rotor)=&self.rotor{
            // Exact source keys still return their admitted native binary
            // values, not another trigonometric rounding of the key.
            if u>0.&&u<1.{
                let elapsed=u*self.dt[lower];
                let pieces=&rotor.windows[lower];
                let piece=pieces[pieces.partition_point(|p|p.end<=elapsed).min(pieces.len()-1)];
                let angle=piece.angle(elapsed)?;
                for (i,&(ids,p)) in rotor.vertices.iter().enumerate(){
                    if i%4096==0{check(c)?;}
                    let pose=rotor::project(p,rotor.pivot,rotor.axis,angle);
                    if pose.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: posed mounted rotor overflow".into());}
                    for k in 0..3{result[ids[k]]=pose[k];}
                }
            }
        }
        if let Some(rigid)=&self.rigid{
            if u>0.&&u<1.{
                let elapsed=u*self.dt[lower];
                let pieces=&rigid.windows[lower];
                let at=pieces.partition_point(|p|p.end<=elapsed).min(pieces.len()-1);
                let pose=pieces[at].sample(elapsed)?;
                for (i,&(ids,p)) in rigid.vertices.iter().enumerate(){
                    if i%4096==0{check(c)?;}
                    let posed=pose.project(p,rigid.centre)?;
                    for k in 0..3{result[ids[k]]=posed[k];}
                }
            }
        }
        Ok(result)
    }
    pub fn pose(&self,coordinates:&[f64],nodes:&mut[Node])->Result<()>{
        for binding in &self.joints{let value=coordinates[binding.coordinate];if value.abs()>f32::MAX as f64{return Err("E_RANGE: actual mechanical joint coordinate exceeds display precision range".into());}
            let node=nodes.get_mut(binding.node).ok_or("E_SCOPE: retained mechanical joint")?;let value=value as f32;
            match binding.property{Property::Translation=>node.translation[binding.axis]=value,Property::Rotation=>node.rotation[binding.axis]=value,Property::Scale=>node.scale[binding.axis]=value,
                Property::Weights=>return Err("E_INVARIANT: a surface coordinate cannot become a morph-weight binding".into())}
        }
        for (&node,indices) in &self.log_joints{
            let target=nodes.get_mut(node).ok_or("E_SCOPE: actual retained rotation-log joint")?;
            let mut raw=[0.;3];
            for (i,key) in indices.iter().enumerate(){
                if let Some(key)=key{raw[i]=*coordinates.get(*key).ok_or("E_SCOPE: actual retained rotation-log coordinate")?;}
            }
            target.rotation=chart_rotation(target.rotation,raw)?;
        }
        for (&node,lift) in &self.lift_joints{
            let target=nodes.get_mut(node).ok_or("E_SCOPE: retained lifted joint node")?;
            let coordinate=*coordinates.get(lift.coordinate).ok_or("E_BINDING: retained lifted joint coordinate")?;
            target.rotation=lifted_rotation(target.rotation,lift.axis,coordinate,lift.maximum)?;
        }
        for (&node,factors) in &self.chain_joints{
            let target=nodes.get_mut(node).ok_or("E_SCOPE: retained native rotation-factor joint")?;
            let mut deltas=[[0.;3];2];
            for (i,factor) in factors.iter().enumerate(){for (axis,key) in factor.indices.iter().enumerate(){
                if let Some(key)=key{deltas[i][axis]=*coordinates.get(*key).ok_or("E_BINDING: actual retained rotation-factor coordinate")?;}
            }}
            target.rotation=log_chain(target.rotation,deltas,factors.map(|f|f.radius))?;
        }
        Ok(())
    }
    pub fn joint_properties(&self)->impl Iterator<Item=(usize,Property)>+'_ {
        self.joints.iter().map(|binding|(binding.node,binding.property))
            .chain(self.log_joints.keys().chain(self.lift_joints.keys()).chain(self.chain_joints.keys()).map(|node|(*node,Property::Rotation)))
    }
    pub fn surface(&self,node:usize,primitive:usize)->Option<&[[usize;3]]>{self.surfaces.get(&(node,primitive)).map(Vec::as_slice)}
    pub fn scratch_bytes(&self)->Result<usize>{self.dimension.checked_mul(8).ok_or_else(||"E_LIMIT: actual coordinate frame workspace".into())}
    pub fn resident(&self,retained:&mut RetainedScene)->Result<()>{
        retained.vec(&self.coordinates)?;for row in &self.coordinates{retained.vec(row)?;}retained.vec(&self.velocities)?;for row in &self.velocities{retained.vec(row)?;}retained.vec(&self.outgoing)?;for row in self.outgoing.iter().flatten(){retained.vec(row)?;}
        retained.vec(&self.dt)?;retained.vec(&self.times)?;retained.vec(&self.joints)?;
        retained.add((self.log_joints.len()as u64).checked_add(self.lift_joints.len()as u64)
            .and_then(|v|v.checked_mul(192)).ok_or("E_LIMIT: actual native rotation map retention")?)?;
        retained.add((self.chain_joints.len()as u64).checked_mul(384).ok_or("E_LIMIT: retained rotation factor domain")?)?;
        if let Some(rotor)=&self.rotor{
            retained.vec(&rotor.vertices)?;retained.vec(&rotor.windows)?;
            for window in &rotor.windows{retained.vec(window)?;}
        }
        if let Some(rigid)=&self.rigid{
            retained.vec(&rigid.vertices)?;retained.vec(&rigid.windows)?;
            for window in &rigid.windows{retained.vec(window)?;}
        }
        retained.add((self.surfaces.len()as u64).checked_mul(256).ok_or("E_LIMIT: actual coordinate map retention")?)?;for rows in self.surfaces.values(){retained.vec(rows)?;}Ok(())
    }
}

#[cfg(test)]
mod log_chart_fixtures{
    use super::*;
    #[test]
    fn lifted_native_spin_crosses_the_principal_cut_with_the_original_continuous_quaternion_sign(){
        let root=[0.,0.,0.,1.];let pi=std::f64::consts::PI;
        let left=lifted_rotation(root,2,pi-0.01,7.).unwrap();
        let right=lifted_rotation(root,2,pi+0.01,7.).unwrap();
        assert!(left[2]>0.999&&right[2]>0.999&&left[3]>0.&&right[3]<0.);
        let complete=lifted_rotation(root,2,2.*pi,7.).unwrap();
        assert!((complete[3]+1.).abs()<1e-6&&complete[2].abs()<1e-6);
        assert!(lifted_rotation(root,2,7.01,7.).is_err());
    }
    #[test]
    fn two_local_chart_factors_cross_a_principal_cut_and_transport_noncommuting_axes(){
        let root=[0.,0.,0.,1.];let half=std::f64::consts::FRAC_PI_2;
        let y=log_chain(root,[[0.,2.,0.],[0.,2.,0.]],[3.,3.]).unwrap();
        assert!(y[1]>0.9&&y[3]<0.);
        let xy=log_chain(root,[[half,0.,0.],[0.,half,0.]],[2.,2.]).unwrap();
        let yx=log_chain(root,[[0.,half,0.],[half,0.,0.]],[2.,2.]).unwrap();
        assert!((xy[2]-0.5).abs()<1e-6&&(yx[2]+0.5).abs()<1e-6);
        assert!(log_chain(root,[[half,0.,0.],[0.,half,0.]],[1.,2.]).is_err());
    }
    #[test]
    fn actual_rotating_playback_composes_the_local_log_with_a_retained_reference(){
        let root=[0.,0.,0.,1.];
        assert_eq!(chart_rotation(root,[0.,0.,0.]).unwrap(),root);
        let q=chart_rotation(root,[0.,0.,std::f64::consts::FRAC_PI_2]).unwrap();
        assert!((q[2]-std::f32::consts::FRAC_1_SQRT_2).abs()<1e-6);
        assert!(chart_rotation(root,[0.,0.,std::f64::consts::PI]).is_err());
        let y=chart_rotation(root,[0.,std::f64::consts::FRAC_PI_2,0.]).unwrap();
        let product=chart_rotation(y,[0.,0.,std::f64::consts::FRAC_PI_2]).unwrap();
        assert!(product.into_iter().all(|v|(v-0.5).abs()<1e-6));
    }
}
