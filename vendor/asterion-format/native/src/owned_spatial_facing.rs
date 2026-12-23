//! Independent finite oriented-face relationships on the actual coupled
//! spatial path. The full action window must pass; a solver multiplier or
//! requested placement target is not an observation of facing direction.
use super::{anchor,bytes,clock_projection,evaluate,real,shape,Anchor,Axis,Budget,Path,Range,Result,State,Value,ZERO};
use serde_json::json;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
struct Profile{sign:f64,cosine:f64}
fn profile(raw:&Value)->Result<Profile>{
    if !shape(raw,&["schema","mode","minimumCosine","solverAuthority"])||raw["schema"]!="asterion.native-spatial-facing/1"{
        return Err("E_TYPE: actual signed spatial facing relation".into());
    }
    let sign=match raw["mode"].as_str(){Some("aligned")=>1.,Some("opposed")=>-1.,
        _=>return Err("E_TYPE: actual aligned or opposed oriented face relation".into())};
    let cosine=real(&raw["minimumCosine"])?;
    if cosine<=0.||cosine>=1.{return Err("E_SCOPE: positive proper facing cone".into());}
    if let Some(solver)=raw.get("solverAuthority").filter(|v|!v.is_null()){
        if !shape(solver,&["schema","marginCosine","residualScale"])||solver["schema"]!="asterion.native-spatial-facing-solver-authority/1"{
            return Err("E_TYPE: explicit spatial-facing solver authorization".into());
        }
        let margin=real(&solver["marginCosine"])?;
        if margin<=0.||cosine+margin<=cosine||cosine+margin>=1.||real(&solver["residualScale"])?<=0.{
            return Err("E_SCOPE: positive representable strict solver margin inside its facing cone".into());
        }
    }
    Ok(Profile{sign,cosine})
}
pub(super) fn check(raw:&Value)->Result<()>{profile(raw).map(|_|())}
type Point=[Range;3];
fn subtract(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i].sub(z[i]))}
fn normal(anchor:&Anchor<'_>,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let mut points=[[ZERO;3];3];
        for (i,p) in points.iter_mut().enumerate(){for k in 0..3{
            b.charge(32,c)?;
            p[k]=match anchor.axes[i][k]{
                Axis::Static(v)=>v,Axis::World(v)=>(state.coordinate)(v)?,
                Axis::Expression(expression)=>evaluate(expression,state,program,b,c)?,
            };
        }}
        let a=subtract(points[1],points[0]);let z=subtract(points[2],points[0]);
        Ok(std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3]))))
    })();
    b.live_bytes=baseline;result
}
fn complete_face<'a>(source:&Value,geometry:&'a Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Anchor<'a>>{
    // All three original corners participate in the oriented normal. The
    // operational material points and their authored weights are unchanged.
    let face=json!({"component":source["component"],"triangle":source["triangle"],"weights":[1,1,1],"denominator":3});
    anchor(&face,geometry,program,b,c)
}
fn band(profile:Profile,a:Point,z:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    b.charge(96,c)?;
    let norm=|v:Point|v.into_iter().fold(ZERO,|sum,value|sum.add(value.square()));
    let (a2,z2)=(norm(a),norm(z));
    if !a2.defined||!z2.defined||a2.low<=0.||z2.low<=0.{return Ok(None);}
    let dot=a.into_iter().zip(z).fold(ZERO,|sum,(a,z)|sum.add(a.mul(z)));
    let sign=if profile.sign<0.{dot.neg()}else{dot};
    let magnitude=super::super::interval::sqrt_range(a2.mul(z2),b,c)?;
    let difference=sign.sub(magnitude.mul(Range::exact(profile.cosine)));
    Ok(difference.defined.then_some(difference))
}
pub(super) fn observe(scope:&Value,request:&Value,geometry:&Value,times:&[Value],states:&[Value],start:usize,end:usize,cubic:bool,
    program:&Value,depth:u32,min:f64,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let profile=profile(scope)?;
    let original=b.live_bytes;
    let result=(||->Result<Value>{
        let a=complete_face(&request["actor"],geometry,program,b,c)?;
        let z=complete_face(&request["target"],geometry,program,b,c)?;
        b.reserve(bytes(end.saturating_sub(start),1024)?.checked_add(bytes(depth as usize+2,384)?).ok_or("E_LIMIT: actual facing proof buffers")?)?;
        let mut intervals=Vec::new();let mut all_proved=true;let mut any_violating=false;
        for i in start..end{
            let baseline=b.live_bytes;
            let load=|row:&Value,key:&str,b:&mut Budget|->Result<Vec<f64>>{
                let vector=row[key].as_array().ok_or("E_BINDING: actual facing trajectory coordinate bank")?;
                b.reserve(bytes(vector.len(),8)?)?;
                let mut out=Vec::new();out.try_reserve_exact(vector.len())?;
                for value in vector{b.charge(4,c)?;out.push(real(value)?);}Ok(out)
            };
            let (time,dt)=clock_projection(&times[i],&times[i+1])?;
            let (first,last,first_velocity,last_velocity)=(load(&states[i],"coordinates",b)?,load(&states[i+1],"coordinates",b)?,
                load(&states[i],super::outgoing_key(&states[i]),b)?,load(&states[i+1],"velocity",b)?);
            if first.len()!=last.len()||first.len()!=first_velocity.len()||first.len()!=last_velocity.len(){
                return Err("E_BINDING: the actual oriented-face path has incompatible state rows".into());
            }
            let path=Path{previous:&first,current:&last,previous_velocity:&first_velocity,current_velocity:&last_velocity,dt,cubic};
            let mut queue=Vec::new();queue.try_reserve_exact(depth as usize+2)?;queue.push((0.,1.,0u32));
            let (mut current,mut used,mut passed,mut violated)=(0f64,0usize,true,false);
            while let Some((lo,hi,level))=queue.pop(){
                b.charge(32,c)?;
                let margin=if used<maximum{
                    used+=1;let u=Range::interval(lo,hi);let coordinates=|i|path.value(i,u,false);let velocities=|i|path.value(i,u,true);
                    let state=State{coordinate:&coordinates,velocity:&velocities,time:Some(Range::exact(time).add(u.mul(Range::exact(dt))))};
                    band(profile,normal(&a,&state,program,b,c)?,normal(&z,&state,program,b,c)?,b,c)?
                }else{None};
                let proved=margin.is_some_and(|v|v.low>=0.);let invalid=margin.is_some_and(|v|v.high<0.);
                if !proved&&!invalid&&used<maximum&&level<depth&&hi-lo>min{
                    let mid=lo+(hi-lo)*0.5;
                    if mid>lo&&mid<hi{queue.push((mid,hi,level+1));queue.push((lo,mid,level+1));continue;}
                }
                if lo!=current||hi<=lo{return Err("E_INVARIANT: incomplete observed facing interval coverage".into());}
                current=hi;passed&=proved;violated|=invalid;
            }
            if current!=1.{return Err("E_INVARIANT: actual facing proof omitted part of a solver interval".into());}
            drop((first,last,first_velocity,last_velocity,queue));b.live_bytes=baseline;
            all_proved&=passed;any_violating|=violated;
            b.reserve(1024)?;intervals.push(json!({"solverInterval":i,"proved":passed,"violating":violated,"visitedSubcells":used}));
        }
        Ok(json!({"complete":all_proved,"violating":any_violating,"coverageComplete":true,
            "mode":scope["mode"],"minimumCosine":profile.cosine,"intervals":intervals,
            "scope":"actual posed material face normals; no inferred grasp, load, or optical response"}))
    })();
    b.live_bytes=original;
    if let Ok(value)=&result{let retained=super::super::held(value,b,c)?;b.reserve(retained)?;}
    result
}
