//! E04 event obligations on actual certified mechanical surface trajectories.
//! A distance event is not a grasp, support exchange or load witness.
use super::{bytes,clock_projection,continuous::Path,interval::{evaluate,evaluate_with_rate,Range,State},pose_binding,real,size,Budget,Result,Value};
use serde_json::json;
use std::cmp::Ordering;
use std::sync::atomic::AtomicBool;

const PHASES:[&str;5]=["reach","hold","release","recover","rest"];
#[path="owned_spatial_facing.rs"]mod facing;
#[path="owned_spatial_material_lock.rs"]mod material_lock;
#[path="owned_spatial_visibility.rs"]mod visibility;
#[path="owned_spatial_action_program.rs"]mod action_program;
type Curve = [[Range;3];4];
const ZERO:Range=Range{low:0.,high:0.,defined:true};

#[derive(Clone,Copy)]
enum Axis<'a>{Static(Range),World(usize),Expression(&'a Value)}
struct Anchor<'a>{axes:[[Axis<'a>;3];3],weights:[Range;3]}

fn shape(value:&Value,keys:&[&str])->bool{
    value.as_object().is_some_and(|v|v.len()==keys.len()&&keys.iter().all(|k|v.contains_key(*k)))
}
fn ratio(value:&Value)->Result<(u128,u128)>{
    if !shape(value,&["numerator","denominator"]){return Err("E_CLOCK: exact spatial event rational shape".into());}
    Ok((u128::from(value["numerator"].as_u64().ok_or("E_CLOCK: exact spatial event numerator")?),
        u128::from(value["denominator"].as_u64().filter(|n|*n!=0).ok_or("E_CLOCK: exact spatial event denominator")?)))
}
fn cmp(a:(u128,u128),z:(u128,u128))->Ordering{(a.0*z.1).cmp(&(z.0*a.1))}
fn boundary(times:&[Value],value:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let wanted=ratio(value)?;
    let(mut low,mut high)=(0,times.len());
    while low<high{
        b.charge(32,c)?;
        let mid=low+(high-low)/2;
        match cmp(ratio(&times[mid])?,wanted){
            Ordering::Less=>low=mid+1,Ordering::Greater=>high=mid,Ordering::Equal=>return Ok(mid),
        }
    }
    Err("E_CLOCK: event boundary is not an actual retained solver clock".into())
}
fn anchor<'a>(value:&Value,geometry:&'a Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Anchor<'a>>{
    if !shape(value,&["component","triangle","weights","denominator"])||
        value["component"].as_str().is_none_or(str::is_empty)||!value["triangle"].is_u64(){
        return Err("E_TYPE: typed spatial event surface anchor".into());
    }
    let raw=value["weights"].as_array().filter(|a|a.len()==3).ok_or("E_TYPE: three spatial event anchor weights")?;
    let mut integers=[0u32;3];
    for n in 0..3{integers[n]=u32::try_from(size(&raw[n])?)?;}
    let denom=u32::try_from(size(&value["denominator"])?)?;
    if denom==0||integers.iter().map(|n|u64::from(*n)).sum::<u64>()!=u64::from(denom){
        return Err("E_TYPE: event anchor weights must partition unity exactly".into());
    }
    let mut face=None;
    for row in geometry["triangles"].as_array().ok_or("E_BINDING: certified surface faces")?{
        b.charge(32,c)?;
        if row["source"]["component"]==value["component"]&&row["source"]["triangle"]==value["triangle"]{
            if face.replace(row).is_some(){return Err("E_BINDING: ambiguous certified event face".into());}
        }
    }
    let face=face.ok_or("E_BINDING: event face absent from actual certified surface")?;
    let incidence=face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual event triangle incidence")?;
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: certified world vertices")?;
    let bindings=geometry["sourceBindings"].as_array().ok_or("E_BINDING: certified mechanical bindings")?;
    fn dynamic(term:&Value,depth:usize,max:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(1,c)?;
        if depth>max{return Err("E_BUDGET: actual event anchor expression depth".into());}
        if matches!(term["op"].as_str(),Some("coordinate"|"velocity"|"time")){return Ok(true);}
        if let Some(args)=term["args"].as_array(){
            for value in args{if dynamic(value,depth+1,max,b,c)?{return Ok(true);}}
        }
        Ok(false)
    }
    let unusable=|_|Err("E_UNSUPPORTED: actual stationary event expression has a dynamic dependency".into());
    let stationary=State{coordinate:&unusable,velocity:&unusable,time:None};
    let mut axes=[[Axis::Static(ZERO);3];3];
    for corner in 0..3{
        if integers[corner]==0{continue;}
        let vertex=vertices.get(size(&incidence[corner])?).ok_or("E_BINDING: event face corner absent")?;
        if vertex["source"]["component"]!=value["component"]{return Err("E_BINDING: foreign event face corner".into());}
        let terms=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: event world face expressions")?;
        for (axis,term) in terms.iter().enumerate(){
            axes[corner][axis]=if term["op"]=="coordinate"{
                let index=size(&term["index"])?;
                let bound=bindings.get(index).ok_or("E_BINDING: event coordinate absent")?;
                if bound["kind"]!="component"||bound["id"]!=vertex["source"]["component"]||
                    bound["vertex"]!=vertex["source"]["vertex"]||bound["axis"].as_u64()!=Some(axis as u64)||
                    bound["frame"]!="world"||bound["unit"]!="m"{
                    return Err("E_BINDING: event requires exact direct world coordinate of its own face".into());
                }
                Axis::World(index)
            }else if dynamic(term,0,size(&policy["maximumExpressionDepth"])?,b,c)?{
                // Prior exact trajectory binding verifies this immutable
                // world-position expression came from the actual surface.
                Axis::Expression(term)
            }else{
                let live=b.live_bytes;
                let actual=evaluate(term,&stationary,policy,b,c);
                b.live_bytes=live;
                let actual=actual?;
                if !actual.defined{return Err("E_UNSUPPORTED: unresolved stationary event anchor".into());}
                Axis::Static(actual)
            };
        }
    }
    Ok(Anchor{axes,weights:integers.map(|n|Range::exact(f64::from(n)).div(Range::exact(f64::from(denom))))})
}

fn outgoing_key(state:&Value)->&'static str{
    if state.get("outgoingVelocity").is_some(){"outgoingVelocity"}else{"velocity"}
}
fn coordinate(state:&Value,key:&str,index:usize)->Result<Range>{
    let item=state[key].as_array().and_then(|v|v.get(index)).ok_or("E_BINDING: event anchor coordinate absent from retained state")?;
    Ok(Range::exact(real(item)?))
}
fn controls(anchor:&Anchor<'_>,left:&Value,right:&Value,dt:f64,cubic:bool)->Result<Curve>{
    let mut output=[[ZERO;3];4];
    let third=Range::exact(1.).div(Range::exact(3.));
    let dt_third=Range::exact(dt).mul(third);
    for corner in 0..3{
        for axis in 0..3{
            let points=match anchor.axes[corner][axis]{
                Axis::Static(value)=>[value;4],
                Axis::Expression(_)=>return Err("E_INVARIANT: actual nonlinear event path cannot be treated as a cubic polynomial".into()),
                Axis::World(index)=>{
                    let a=coordinate(left,"coordinates",index)?;let z=coordinate(right,"coordinates",index)?;
                    if cubic{
                        [a,a.add(coordinate(left,outgoing_key(left),index)?.mul(dt_third)),
                           z.sub(coordinate(right,"velocity",index)?.mul(dt_third)),z]
                    }else{
                        let increment=z.sub(a).mul(third);
                        [a,a.add(increment),z.sub(increment),z]
                    }
                }
            };
            for i in 0..4{output[i][axis]=output[i][axis].add(points[i].mul(anchor.weights[corner]));}
        }
    }
    Ok(output)
}
fn relative(a:Curve,z:Curve)->Curve{std::array::from_fn(|i|std::array::from_fn(|j|a[i][j].sub(z[i][j])))}
fn norm2(point:[Range;3])->Range{point.into_iter().fold(ZERO,|sum,axis|sum.add(axis.square()))}
fn hull(values:impl Iterator<Item=Range>)->Range{
    let mut lower=f64::INFINITY;let mut upper=f64::NEG_INFINITY;
    for value in values{
        if !value.defined{return Range::interval(f64::NEG_INFINITY,f64::INFINITY);}
        lower=lower.min(value.low);upper=upper.max(value.high);
    }
    Range::interval(lower,upper)
}
fn enclosure(curve:&Curve)->(Range,Range){
    let axis_hulls:[Range;3]=std::array::from_fn(|axis|hull(curve.iter().map(|p|p[axis])));
    let slope=(0..3).fold(ZERO,|acc,axis|{
        let derivative=hull((0..3).map(|k|curve[k+1][axis].sub(curve[k][axis])));
        // The omitted positive factors (2*3 and segment duration) cannot change sign.
        acc.add(axis_hulls[axis].mul(derivative))
    });
    (norm2(axis_hulls),slope)
}
fn split(mut t:Curve)->(Curve,Curve){
    let mut left=[[ZERO;3];4];let mut right=left;left[0]=t[0];right[3]=t[3];
    let half=Range::exact(0.5);
    for n in 1..4{
        for i in 0..4-n{
            for axis in 0..3{t[i][axis]=t[i][axis].mul(half).add(t[i+1][axis].mul(half));}
        }
        left[n]=t[0];right[3-n]=t[3-n];
    }
    (left,right)
}
#[derive(Clone,Copy)]
enum Gate { Closing, Hold, Opening, Clear }
struct Bounds{near:Range,far:Range,max_depth:u32,min_width:f64,max_nodes:usize}
fn prove(curve:&Curve,gate:Gate,bounds:&Bounds,b:&mut Budget,c:&AtomicBool)->Result<(bool,usize)>{
    let original=b.live_bytes;
    b.reserve(bytes(bounds.max_depth as usize+2,std::mem::size_of::<(Curve,u32)>()+64)?)?;
    let result=(||->Result<(bool,usize)>{
        let mut stack=Vec::new();stack.try_reserve_exact(bounds.max_depth as usize+2)?;
        stack.push((*curve,0u32));let mut used=0;
        while let Some((cell,depth))=stack.pop(){
            if used>=bounds.max_nodes{return Ok((false,used));}
            b.charge(400,c)?;used+=1;
            let (distance,slope)=enclosure(&cell);
            if !distance.defined||!slope.defined{return Ok((false,used));}
            let settled=match gate{
                Gate::Hold=>distance.high<bounds.near.low,
                Gate::Clear=>distance.low>bounds.far.high,
                // Both disjoint ends are allowed to settle; only the actual
                // hysteresis band must be strictly monotone. Strict endpoint
                // brackets then prove one traversal of the band in this window.
                Gate::Closing=>distance.high<bounds.near.low||distance.low>bounds.far.high||slope.high<0.,
                Gate::Opening=>distance.high<bounds.near.low||distance.low>bounds.far.high||slope.low>0.,
            };
            if settled{continue;}
            if matches!(gate,Gate::Hold)&&distance.low>=bounds.near.high{return Ok((false,used));}
            if depth>=bounds.max_depth||2f64.powi(-(depth as i32))<=bounds.min_width{return Ok((false,used));}
            let (a,z)=split(cell);stack.push((z,depth+1));stack.push((a,depth+1));
        }
        Ok((true,used))
    })();
    b.live_bytes=original;result
}

fn nonlinear(anchor:&Anchor<'_>)->bool{anchor.axes.iter().flatten().any(|a|matches!(a,Axis::Expression(_)))}
fn on_path(anchor:&Anchor<'_>,path:&Path<'_>,time:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<([Range;3],[Range;3])>{
    let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
    let acceleration=|i|path.acceleration(i,u);
    let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
    let mut position=[ZERO;3];let mut rate=[ZERO;3];
    for corner in 0..3{for axis in 0..3{
        if anchor.weights[corner].high==0.{continue;}
        b.charge(32,c)?;
        let (p,v)=match anchor.axes[corner][axis]{
            Axis::Static(v)=>(v,ZERO),
            Axis::World(i)=>{b.charge(288,c)?;(coordinate(i)?,velocity(i)?)}
            Axis::Expression(expression)=>evaluate_with_rate(expression,&state,&acceleration,program,b,c)?,
        };
        position[axis]=position[axis].add(p.mul(anchor.weights[corner]));
        rate[axis]=rate[axis].add(v.mul(anchor.weights[corner]));
    }}
    Ok((position,rate))
}
fn actual_enclosure(actor:&Anchor<'_>,other:&Anchor<'_>,path:&Path<'_>,time:f64,u:Range,offset:[Range;3],program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
    let (a,av)=on_path(actor,path,time,u,program,b,c)?;
    let (z,zv)=on_path(other,path,time,u,program,b,c)?;
    let delta=std::array::from_fn(|i|a[i].sub(z[i]).sub(offset[i]));
    let slope=(0..3).fold(ZERO,|sum,i|sum.add(delta[i].mul(av[i].sub(zv[i]))));
    Ok((norm2(delta),slope))
}

fn prove_actual(actor:&Anchor<'_>,other:&Anchor<'_>,path:&Path<'_>,time:f64,offset:[Range;3],gate:Gate,bounds:&Bounds,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<(bool,usize)>{
    let original=b.live_bytes;
    b.reserve(bytes(bounds.max_depth as usize+2,64)?)?;
    let result=(||->Result<(bool,usize)>{
        let mut stack=Vec::new();stack.try_reserve_exact(bounds.max_depth as usize+2)?;
        stack.push((0.,1.,0u32));let mut used=0;
        while let Some((lo,hi,depth))=stack.pop(){
            if used>=bounds.max_nodes{return Ok((false,used));}
            b.charge(256,c)?;used+=1;
            let (distance,slope)=actual_enclosure(actor,other,path,time,Range::interval(lo,hi),offset,program,b,c)?;
            let settled=distance.defined&&match gate{
                Gate::Hold=>distance.high<bounds.near.low,
                Gate::Clear=>distance.low>bounds.far.high,
                Gate::Closing=>distance.high<bounds.near.low||distance.low>bounds.far.high||slope.defined&&slope.high<0.,
                Gate::Opening=>distance.high<bounds.near.low||distance.low>bounds.far.high||slope.defined&&slope.low>0.,
            };
            if settled{continue;}
            if matches!(gate,Gate::Hold)&&distance.defined&&distance.low>=bounds.near.high{return Ok((false,used));}
            if depth>=bounds.max_depth||hi-lo<=bounds.min_width{return Ok((false,used));}
            let mid=lo+(hi-lo)*0.5;
            if lo>=mid||mid>=hi{return Ok((false,used));}
            stack.push((mid,hi,depth+1));stack.push((lo,mid,depth+1));
        }
        Ok((true,used))
    })();
    b.live_bytes=original;result
}

fn observe_transformed_segment(actor:&Anchor<'_>,other:&Anchor<'_>,left:&Value,right:&Value,time:f64,dt:f64,cubic:bool,
    gate:Gate,band:&Bounds,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,bool,usize)>{
    observe_offset_segment(actor,other,left,right,time,dt,cubic,[ZERO;3],gate,band,program,b,c)
}
fn observe_offset_segment(actor:&Anchor<'_>,other:&Anchor<'_>,left:&Value,right:&Value,time:f64,dt:f64,cubic:bool,
    offset:[Range;3],gate:Gate,band:&Bounds,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,bool,usize)>{
    let original=b.live_bytes;
    let result=(||->Result<_>{
        let row=|state:&Value,key:&str,b:&mut Budget|->Result<Vec<f64>>{
            let source=state[key].as_array().ok_or("E_BINDING: exact transformed spatial path coordinates")?;
            b.reserve(bytes(source.len(),16)?)?;
            let mut output=Vec::new();output.try_reserve_exact(source.len())?;
            for item in source{b.charge(1,c)?;output.push(real(item)?);}
            Ok(output)
        };
        let(a,z,av,zv)=(row(left,"coordinates",b)?,row(right,"coordinates",b)?,row(left,outgoing_key(left),b)?,row(right,"velocity",b)?);
        if a.len()!=z.len()||a.len()!=av.len()||a.len()!=zv.len(){return Err("E_BINDING: exact transformed anchor phase-space shape".into());}
        let path=Path{previous:&a,current:&z,previous_velocity:&av,current_velocity:&zv,dt,cubic};
        let(first,_)=actual_enclosure(actor,other,&path,time,Range::exact(0.),offset,program,b,c)?;
        let(last,_)=actual_enclosure(actor,other,&path,time,Range::exact(1.),offset,program,b,c)?;
        let (proved,visited)=prove_actual(actor,other,&path,time,offset,gate,band,program,b,c)?;
        Ok((first,last,proved,visited))
    })();
    b.live_bytes=original;result
}

fn threshold(near:&Value,far:&Value,max_depth:u32,min_width:f64,max_nodes:usize)->Result<Bounds>{
    let (near,far)=(real(near)?,real(far)?);
    if !(near>0.&&far>near){return Err("E_RANGE: spatial event far/near thresholds in metres".into());}
    let (near,far)=(Range::exact(near).square(),Range::exact(far).square());
    if !near.defined||near.low<=0.||!far.defined||near.high>=far.low{
        return Err("E_RANGE: numerically indistinguishable spatial event thresholds".into());
    }
    Ok(Bounds{near,far,max_depth,min_width,max_nodes})
}
fn distance_json(value:Range)->Value{if value.defined{json!([value.low,value.high])}else{Value::Null}}
const PERSISTENT_VISIBILITY:&str="asterion.spatial-semantic-point-visibility-intervals/1";
fn visibility_windows<'a>(request:&'a Value,maximum:usize)->Result<&'a [Value]>{
    if !shape(request,&["schema","id","probeId","anchor","windows","minimumScreenMarginPixels","maximumTriangles"]){
        return Err("E_TYPE: exact material point and continuous visibility windows".into());
    }
    request["windows"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .map(Vec::as_slice).ok_or_else(||"E_LIMIT: bounded actual semantic visibility windows".into())
}
fn bind_sampled_probe<'a>(request:&Value,view:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<&'a Value>{
    let probe_id=request["probeId"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: exact name of the sampled material point")?;
    let mut matched=None;
    for row in view["nativeSurfacePointProbes"].as_array().ok_or("E_BINDING: continuous observation must share the actual posed probe roster")?{
        b.charge(32,c)?;
        if row["id"]==probe_id&&matched.replace(row).is_some(){
            return Err("E_BINDING: repeated probed material-point identity".into());
        }
    }
    let probe=matched.ok_or("E_BINDING: actual continuous material point is not bound to the corresponding renderer sample")?;
    let anchor=&request["anchor"];
    let weights=anchor["weights"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact original continuous barycentric point")?;
    let denominator=size(&anchor["denominator"])?;
    if denominator==0||probe["schema"]!="asterion.native-semantic-surface-raster-probe/1"
        ||probe["component"]!=anchor["component"]||probe["triangle"]!=anchor["triangle"]
        ||probe["role"].as_str().is_none_or(str::is_empty){
        return Err("E_BINDING: sampled and continuous claims must use the same semantic material triangle".into());
    }
    let probe_weights=probe["barycentric"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: sampled material weights")?;
    for (n,w) in weights.iter().zip(probe_weights){
        b.charge(16,c)?;
        if size(n)? as f64/denominator as f64!=real(w)?{
            return Err("E_BINDING: sampled and continuous claims refer to different material points".into());
        }
    }
    Ok(probe)
}


pub(super) fn schedule(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let times=input["times"].as_array().ok_or("E_CLOCK: exact active native motion clock")?;
    action_program::schedule(&input["requirements"],times,size(&program["continuous"]["maximumIntervals"])?,b,c)
}
pub(super) fn observe(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let requests=inputs["requirements"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: one or more typed spatial event sequences")?;
    let timeline=&inputs["timeline"];let geometry=&inputs["geometry"];let track=&timeline["coordinatePath"];
    if geometry["schema"]!="asterion.mechanical-collision-geometry/1"||geometry["frame"]!="world"||geometry["positionUnit"]!="m"{
        return Err("E_BINDING: exact metre-based mechanical event surface authority".into());
    }
    let times=timeline["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: retained spatial event timeline")?;
    // The full renderer path is already verified for native production.
    // Rebind the actual independent certificate for the requested event
    // extent as well, without re-reading all other curves on every staged
    // sequence. Check the full cheap exact-clock order before binary search.
    for pair in times.windows(2){
        b.charge(16,c)?;
        if cmp(ratio(&pair[0])?,ratio(&pair[1])?)!=Ordering::Less{
            return Err("E_CLOCK: exact event path clocks must be strictly sorted".into());
        }
    }
    let max_intervals=size(&program["continuous"]["maximumIntervals"])?;
    let persistent=requests.iter().any(|request|request["schema"]==PERSISTENT_VISIBILITY);
    let masks=visibility::MaskTimeline::read(timeline,&inputs["appearance"],geometry,times,persistent,b,c)?;
    let mut first_step=times.len();let mut end_step=0;
    for request in requests{
        if request["schema"]=="asterion.spatial-anchor-action-program/1"{
            let (start,end)=action_program::extent(request,times,size(&program["continuous"]["maximumIntervals"])?,b,c)?;
            first_step=first_step.min(start);end_step=end_step.max(end);
        }else{
            let windows=if request["schema"]==PERSISTENT_VISIBILITY{visibility_windows(request,max_intervals)?}else{
                request["windows"].as_array().filter(|w|w.len()==PHASES.len()).map(Vec::as_slice).ok_or("E_CLOCK: exact ordered event windows")?
            };
            for window in windows{
                first_step=first_step.min(boundary(times,&window["start"],b,c)?);
                end_step=end_step.max(boundary(times,&window["end"],b,c)?);
            }
        }
    }
    let live=b.live_bytes;
    let proof=pose_binding::verify_event_intervals(timeline,&inputs["certified"],geometry,first_step..end_step,b,c);
    b.live_bytes=live;
    drop(proof?);
    let states=track["states"].as_array().ok_or("E_BINDING: spatial event states")?;
    let cubic=track["interpolation"]=="cubic-hermite";
    let p=&program["continuous"];
    let depth=u32::try_from(size(&p["maximumDepth"])?.min(52))?;
    let minimum=real(&p["minimumParameterWidth"])?;
    let nodes=size(&p["maximumIntervals"])?;
    if !(minimum>0.&&minimum<=1.)||nodes==0{return Err("E_RANGE: event continuous proof policy".into());}
    b.reserve(bytes(requests.len(),16_384)?)?;
    let mut results=Vec::new();results.try_reserve_exact(requests.len())?;
    for (index,request) in requests.iter().enumerate(){
        let request_id=request["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual spatial event sequence identifier")?;
        for previous in &requests[..index]{
            b.charge(u64::try_from(request_id.len())?.saturating_add(16),c)?;
            if previous["id"]==request["id"]{return Err("E_BINDING: duplicate spatial event sequence identifier".into());}
        }
        if request["schema"]=="asterion.spatial-anchor-action-program/1"{
            results.push(action_program::observe_with_mask(request,geometry,times,states,cubic,depth,minimum,nodes,program,
                &inputs["view"],&inputs["viewport"],masks.as_ref(),
                inputs["certified"].as_array().map(Vec::as_slice).ok_or("E_BINDING: actual certified mechanical action frames")?,b,c)?);
            continue;
        }
        if request["schema"]==PERSISTENT_VISIBILITY{
            let original_probe=bind_sampled_probe(request,&inputs["view"],b,c)?;
            let bound=anchor(&request["anchor"],geometry,program,b,c)?;
            let scope=visibility::Scope::read_persistent(request,&bound,geometry,&inputs["view"],&inputs["viewport"],b,c)?;
            let windows=visibility_windows(request,max_intervals)?;
            let mut observed=Vec::new();
            let mut complete=true;
            let mut prior_end=None;
            for window in windows{
                b.charge(96,c)?;
                if !shape(window,&["start","end","state"]){return Err("E_TYPE: exact declared continuous semantic visibility window".into());}
                let start=boundary(times,&window["start"],b,c)?;
                let end=boundary(times,&window["end"],b,c)?;
                if start>=end||prior_end.is_some_and(|prior|start<prior){
                    return Err("E_CLOCK: chronological, nonoverlapping exact material visibility windows".into());
                }
                prior_end=Some(end);
                let occluded=match window["state"].as_str(){
                    Some("visible")=>false,Some("opaque-foreground-occlusion")=>true,
                    _=>return Err("E_SCOPE: signed continuous visible or opaque foreground state".into()),
                };
                let proof=visibility::observe_state(&scope,geometry,times,states,start,end,cubic,program,depth,minimum,nodes,
                    masks.as_ref(),occluded,b,c)?;
                complete&=proof["complete"]==true;
                // The observer retained proof itself already; admit the
                // surrounding clock and typed publication record separately.
                b.reserve(1024)?;
                observed.push(json!({"clock":{"start":times[start],"end":times[end],"units":"s"},
                    "expectedState":window["state"],"continuousGeometricAndMaterialObservation":proof}));
            }
            results.push(json!({"id":request_id,"complete":complete,"observed":observed,
                "sourceAnchor":request["anchor"],"sourceProbeId":original_probe["id"],"semanticRole":original_probe["role"],
                "unrequestedIntervalsRemainUnresolved":true}));
            continue;
        }
        let event_keys=["schema","id","actor","target","recoveryAnchor","targetDistance","recoveryDistance","windows"];
        let visibility_keys=["schema","id","actor","target","recoveryAnchor","targetDistance","recoveryDistance","windows","visibility"];
        if !(shape(request,&event_keys)||shape(request,&visibility_keys))||
            request["schema"]!="asterion.spatial-anchor-events/1"||request["id"].as_str().is_none_or(str::is_empty)
            ||!shape(&request["targetDistance"],&["nearMetres","farMetres"])
            ||!shape(&request["recoveryDistance"],&["nearMetres","farMetres"]){
            return Err("E_TYPE: typed spatial reach/hold/release/recover/rest obligations".into());
        }
        let same_face=|a:&Value,z:&Value|a["component"]==z["component"]&&a["triangle"]==z["triangle"];
        for (a,z) in [("actor","target"),("actor","recoveryAnchor"),("target","recoveryAnchor")]{
            if same_face(&request[a],&request[z]){return Err("E_BINDING: spatial event anchor faces must be distinct".into());}
        }
        let actor=anchor(&request["actor"],geometry,program,b,c)?;
        let target=anchor(&request["target"],geometry,program,b,c)?;
        let recovery=anchor(&request["recoveryAnchor"],geometry,program,b,c)?;
        let visible=super::optional(request,"visibility").map(|scope|
            visibility::Scope::read(scope,request,&actor,&target,&recovery,geometry,&inputs["view"],&inputs["viewport"],b,c)).transpose()?;
        let distance=|key:&str|threshold(&request[key]["nearMetres"],&request[key]["farMetres"],depth,minimum,nodes);
        let target_band=distance("targetDistance")?;let recovery_band=distance("recoveryDistance")?;
        let windows=request["windows"].as_array().filter(|w|w.len()==PHASES.len()).ok_or("E_CLOCK: exact ordered event windows")?;
        let mut previous_end=None;
        let mut observed=Vec::with_capacity(PHASES.len());
        let mut complete=true;
        for (order,window) in windows.iter().enumerate(){
            if !shape(window,&["kind","start","end"])||window["kind"]!=PHASES[order]{
                return Err("E_CLOCK: explicit reach, hold, release, recover and rest order required".into());
            }
            let start=boundary(times,&window["start"],b,c)?;let end=boundary(times,&window["end"],b,c)?;
            if start>=end||previous_end.is_some_and(|n|n!=start){
                return Err("E_CLOCK: event windows must be contiguous, nonempty retained exact intervals".into());
            }
            previous_end=Some(end);
            let (other,band)=if order<3{(&target,&target_band)}else{(&recovery,&recovery_band)};
            let gate=match order{0|3=>Gate::Closing,2=>Gate::Opening,_=>Gate::Hold};
            let mut first=ZERO;let mut last=ZERO;let mut covered=true;let mut cells=0usize;
            for step in start..end{
                b.charge(512,c)?;
                let (time,dt)=clock_projection(&times[step],&times[step+1])?;
                let (at_start,at_end,proved,visited)=if nonlinear(&actor)||nonlinear(other){
                    observe_transformed_segment(&actor,other,&states[step],&states[step+1],time,dt,cubic,gate,band,program,b,c)?
                }else{
                    let curve=relative(controls(&actor,&states[step],&states[step+1],dt,cubic)?,
                        controls(other,&states[step],&states[step+1],dt,cubic)?);
                    let(proved,visited)=prove(&curve,gate,band,b,c)?;
                    (norm2(curve[0]),norm2(curve[3]),proved,visited)
                };
                if step==start{first=at_start;}last=at_end;
                cells=cells.checked_add(visited).ok_or("E_LIMIT: actual spatial event subdivision count")?;
                covered&=proved;
            }
            let boundaries=first.defined&&last.defined&&match gate{
                Gate::Closing=>first.low>band.far.high&&last.high<band.near.low,
                Gate::Opening=>first.high<band.near.low&&last.low>band.far.high,
                Gate::Hold=>first.high<band.near.low&&last.high<band.near.low,
                Gate::Clear=>first.low>band.far.high&&last.low>band.far.high,
            };
            let visibility=if let Some(scope)=visible.as_ref().filter(|v|v.applies(PHASES[order])){
                Some(visibility::observe(scope,geometry,times,states,start,end,cubic,program,depth,minimum,nodes,masks.as_ref(),b,c)?)
            }else{None};
            let valid=covered&&boundaries&&visibility.as_ref().is_none_or(|v|v["complete"]==true);
            complete&=valid;
            observed.push(json!({"kind":PHASES[order],"clock":{"start":&times[start],"end":&times[end],"units":"s"},
                "startDistanceSquaredMetres":distance_json(first),"endDistanceSquaredMetres":distance_json(last),
                "endpointBracketsProved":boundaries,"continuousEventPredicateProved":covered,"geometricVisibility":visibility,
                "solverIntervals":end-start,"visitedSubcells":cells,"state":if valid{"proved"}else{"unresolved"}}));
        }
        let id=request["id"].as_str().ok_or("E_TYPE: spatial event sequence identifier")?;
        b.reserve(u64::try_from(id.len())?.saturating_mul(2))?;
        results.push(json!({"id":id,"complete":complete,"observed":observed}));
    }
    Ok(json!({"complete":results.iter().all(|r|r["complete"]==true),"sequences":results,
        "scope":"certified-world-face-anchor-distance-band-traversal-and-hold",
        "independentlyReboundSolverStepExtent":[first_step,end_step],
        "contactLoadOrGraspProved":false,"rasterVisibilityProved":false,"empiricalAcceptance":"pending"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn time(index:usize)->Value{json!({"numerator":index,"denominator":1})}
    fn input(hold_departure:f64)->Value{
        let coordinates=[3.,0.2,0.2,4.,8.,8.];
        let speeds=[0.,hold_departure,0.,0.,0.,0.];
        let bindings=json!([{"kind":"component","id":"actor","vertex":0,"axis":0,"frame":"world","unit":"m"}]);
        let vertices=["actor","target","rest"].into_iter().zip([json!({"op":"coordinate","index":0}),json!(0.),json!(8.)])
            .enumerate().flat_map(|(id,(name,x))|(0..3).map(move |vertex|json!({
                "source":{"component":name,"vertex":vertex},"position":[&x,if vertex==1{1.}else{0.},if vertex==2{1.}else{0.}],
                "fixtureOrdinal":id,
            }))).collect::<Vec<_>>();
        let triangles=["actor","target","rest"].into_iter().enumerate().map(|(i,name)|
            json!({"source":{"component":name,"triangle":0},"vertices":[i*3,i*3+1,i*3+2]})).collect::<Vec<_>>();
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "sourceBindings":bindings,"vertices":vertices,"triangles":triangles});
        let states=coordinates.into_iter().zip(speeds).map(|(q,v)|json!({"coordinates":[q],"velocity":[v]})).collect::<Vec<_>>();
        let clock=|i|json!({"start":time(i),"end":time(i+1),"units":"s"});
        let segments=(0..5).map(|i|json!({"startTime":i as f64,"dt":1.,"sourceClock":clock(i)})).collect::<Vec<_>>();
        let timeline=json!({"times":(0..6).map(time).collect::<Vec<_>>(),"duration":time(5),
            "coordinatePath":{"schema":"asterion.mechanical-coordinate-trajectory/1","bindings":bindings,"interpolation":"cubic-hermite",
            "states":states,"segments":segments}});
        let certified=(0..5).map(|i|json!({"continuousVerification":{"schema":"asterion.mechanical-continuous-verification/1",
            "coverageComplete":true,"state":"proved",
            "geometry":{"schema":"asterion.mechanical-collision-verification/1","coverageComplete":true,"state":"proved","geometry":geometry},
            "path":{"kind":"cubic-hermite-coordinate","parameter":[0.,1.],"startTime":i as f64,"dt":1.,"sourceClock":clock(i),
                "startCoordinates":[coordinates[i]],"endCoordinates":[coordinates[i+1]],"startVelocity":[speeds[i]],"endVelocity":[speeds[i+1]]}}})).collect::<Vec<_>>();
        let anchor=|name|json!({"component":name,"triangle":0,"weights":[1,0,0],"denominator":1});
        let windows=PHASES.iter().enumerate().map(|(i,name)|json!({"kind":name,"start":time(i),"end":time(i+1)})).collect::<Vec<_>>();
        json!({"requirements":[{"schema":"asterion.spatial-anchor-events/1","id":"exact-relative-event","actor":anchor("actor"),"target":anchor("target"),
            "recoveryAnchor":anchor("rest"),"targetDistance":{"nearMetres":0.5,"farMetres":2.},
            "recoveryDistance":{"nearMetres":0.5,"farMetres":2.},"windows":windows}],"timeline":timeline,"geometry":geometry,"certified":certified})
    }
    fn check(request:&Value)->Result<Value>{
        observe(&json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12,
            "continuous":{"maximumIntervals":2048,"maximumDepth":16,"minimumParameterWidth":0.00001}}),
            request,&mut Budget::new(1<<24,1<<25),&AtomicBool::new(false))
    }
    #[test]
    fn spatial_action_graph_allows_concurrent_distinct_anchors_and_checks_actual_precedence(){
        let mut actual=input(0.);
        let original=actual["requirements"][0].clone();
        let action=|id:&str,kind:&str,target:&Value,start:usize,end:usize|json!({
            "id":id,"kind":kind,"actor":original["actor"],"target":target,
            "distance":original["targetDistance"],"window":{"start":time(start),"end":time(end)}});
        actual["requirements"]=json!([{"schema":"asterion.spatial-anchor-action-program/1","id":"authored-action-graph",
            "actions":[action("maintain","hold",&original["target"],1,2),action("clear-other","clear",&original["recoveryAnchor"],1,2),
                action("leave","separate",&original["target"],2,3)],
            "precedence":[{"before":"maintain","after":"leave"},{"before":"clear-other","after":"leave"}]}]);
        let observed=check(&actual).unwrap();
        assert_eq!(observed["complete"],true);
        assert_eq!(observed["independentlyReboundSolverStepExtent"],json!([1,3]));
        assert_eq!(observed["sequences"][0]["observed"][1]["kind"],"clear");
        actual["requirements"][0]["precedence"][0]=json!({"before":"leave","after":"maintain"});
        let rejected=check(&actual).unwrap();
        assert_eq!(rejected["complete"],false);
        assert_eq!(rejected["sequences"][0]["observedPrecedence"][0]["ordered"],false);
    }
    #[test]
    fn unrelated_tail_does_not_repeat_full_solver_proof_for_a_requested_event_sequence(){
        let mut actual=input(0.);
        actual["timeline"]["times"].as_array_mut().unwrap().push(time(6));
        actual["timeline"]["duration"]=time(6);
        let last=actual["timeline"]["coordinatePath"]["states"][5].clone();
        actual["timeline"]["coordinatePath"]["states"].as_array_mut().unwrap().push(last);
        actual["timeline"]["coordinatePath"]["segments"].as_array_mut().unwrap().push(json!({
            "startTime":5.,"dt":1.,"sourceClock":{"start":time(5),"end":time(6),"units":"s"}}));
        actual["certified"].as_array_mut().unwrap().push(Value::Null);
        let result=check(&actual).unwrap();
        assert_eq!(result["complete"],true);
        assert_eq!(result["independentlyReboundSolverStepExtent"],json!([0,5]));
        actual["certified"][4]=Value::Null;
        assert!(check(&actual).is_err());
    }
    #[test]
    fn actual_certified_transformed_face_drives_nonlinear_spatial_event_relation(){
        let mut actual=input(0.);
        let q=json!({"op":"coordinate","index":0});
        for face_corner in 0..3{
            actual["geometry"]["vertices"][face_corner]["position"][0]=json!({"op":"mul","args":[q,q]});
            actual["geometry"]["vertices"][face_corner+6]["position"][0]=json!(64.);
        }
        let geometry=actual["geometry"].clone();
        for row in actual["certified"].as_array_mut().unwrap(){
            row["continuousVerification"]["geometry"]["geometry"]=geometry.clone();
        }
        assert_eq!(check(&actual).unwrap()["complete"],true);
        actual["geometry"]["vertices"][0]["position"][0]=json!(0.0);
        assert!(check(&actual).is_err());
    }
    #[test]
    fn exact_target_and_recovery_with_distinct_clock_windows_are_observed(){
        let mut actual=input(0.);
        actual["requirements"][0]["windows"][1]["start"]=json!({"numerator":2,"denominator":2});
        let report=check(&actual).unwrap();
        assert_eq!(report["complete"],true);
        assert_eq!(report["sequences"][0]["observed"][1]["clock"]["start"],time(1));
        assert_eq!(report["contactLoadOrGraspProved"],false);
    }
    #[test]
    fn same_endpoint_keys_do_not_hide_an_interior_departure_from_the_target(){
        let result=check(&input(8.)).unwrap();
        assert_eq!(result["complete"],false);
        assert_eq!(result["sequences"][0]["observed"][1]["endpointBracketsProved"],true);
        assert_eq!(result["sequences"][0]["observed"][1]["continuousEventPredicateProved"],false);
    }
    #[test]
    fn wrong_target_clock_order_and_unrelated_trajectory_fail_closed(){
        let mut bad=input(0.);
        bad["requirements"][0]["target"]["triangle"]=json!(9);
        assert!(check(&bad).is_err());
        let mut bad=input(0.);
        bad["requirements"][0]["windows"][2]["kind"]=json!("recover");
        assert!(check(&bad).is_err());
        let mut bad=input(0.);
        bad["requirements"][0]["windows"][1]["start"]=json!({"numerator":3,"denominator":2});
        assert!(check(&bad).is_err());
        let mut bad=input(0.);
        bad["timeline"]["coordinatePath"]["states"][3]["velocity"]=json!([19.]);
        assert!(check(&bad).is_err());
    }
    #[test]
    fn actual_raster_probe_and_continuous_event_must_bind_the_same_material_point()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let requirement=json!({"probeId":"tracked-highlight","anchor":{"component":"garment",
            "triangle":7,"weights":[1,2,1],"denominator":4}});
        let mut view=json!({"nativeSurfacePointProbes":[{"schema":"asterion.native-semantic-surface-raster-probe/1",
            "id":"tracked-highlight","component":"garment","triangle":7,"barycentric":[0.25,0.5,0.25],"role":"paint-highlight"}]});
        assert_eq!(bind_sampled_probe(&requirement,&view,&mut b,&c)?["role"],"paint-highlight");
        view["nativeSurfacePointProbes"][0]["barycentric"]=json!([0.5,0.25,0.25]);
        assert!(bind_sampled_probe(&requirement,&view,&mut b,&c).is_err());
        Ok(())
    }

}
