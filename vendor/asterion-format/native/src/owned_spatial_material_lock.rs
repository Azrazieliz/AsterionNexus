//! Full-window relative material-point retention on the true spatial path.
//! An articulated point is evaluated through its original world expression;
//! the requested lock or solver multipliers are never used as observations.
use super::{anchor,bytes,clock_projection,controls,distance_json,nonlinear,norm2,observe_offset_segment,prove,real,relative,
    shape,Bounds,Budget,Gate,Range,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

struct Profile{offset:[f64;3],maximum:f64,squared:Range}
fn profile(scope:&Value)->Result<Profile>{
    if !shape(scope,&["schema","offsetFrame","offsetMetres","maximumErrorMetres","solverAuthority"])||
        scope["schema"]!="asterion.native-relative-material-lock/1"||scope["offsetFrame"]!="world"{
        return Err("E_TYPE: explicit world-relative material-point lock".into())
    }
    let raw=scope["offsetMetres"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: material-lock world offset")?;
    let offset=[real(&raw[0])?,real(&raw[1])?,real(&raw[2])?];let maximum=real(&scope["maximumErrorMetres"])?;
    let squared=Range::exact(maximum).square();
    if maximum<=0.||!squared.defined||squared.low<=0.{return Err("E_RANGE: representable positive material-lock error envelope".into())}
    if let Some(authority)=scope.get("solverAuthority").filter(|v|!v.is_null()){
        if !shape(authority,&["schema","marginMetres","residualScale"])||authority["schema"]!="asterion.native-relative-material-lock-solver/1"{
            return Err("E_TYPE: explicit material-lock construction authority".into())
        }
        let margin=real(&authority["marginMetres"])?;let limit=maximum-margin;
        let inner=Range::exact(limit).square();
        if margin<=0.||limit<=0.||limit>=maximum||real(&authority["residualScale"])?<=0.||!inner.defined||inner.low<=0.||inner.high>=squared.low{
            return Err("E_SCOPE: strict representable material-lock solver margin".into())
        }
    }
    Ok(Profile{offset,maximum,squared})
}
pub(super) fn check(scope:&Value)->Result<()>{profile(scope).map(|_|())}
pub(super) fn observe(scope:&Value,request:&Value,geometry:&Value,times:&[Value],states:&[Value],start:usize,end:usize,cubic:bool,
    program:&Value,depth:u32,min:f64,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let profile=profile(scope)?;let original=b.live_bytes;
    let answer=(||->Result<Value>{
        let actor=anchor(&request["actor"],geometry,program,b,c)?;
        let target=anchor(&request["target"],geometry,program,b,c)?;
        let bounds=Bounds{near:profile.squared,far:profile.squared,max_depth:depth,min_width:min,max_nodes:maximum};
        let offset=profile.offset.map(Range::exact);let mut complete=true;let mut intervals=Vec::new();
        b.reserve(bytes(end.saturating_sub(start),4096)?)?;
        intervals.try_reserve_exact(end.saturating_sub(start))?;
        for step in start..end{
            b.charge(192,c)?;
            let (time,dt)=clock_projection(&times[step],&times[step+1])?;
            let (first,last,proved,visited)=if nonlinear(&actor)||nonlinear(&target){
                observe_offset_segment(&actor,&target,&states[step],&states[step+1],time,dt,cubic,offset,Gate::Hold,&bounds,program,b,c)?
            }else{
                let delta=relative(controls(&actor,&states[step],&states[step+1],dt,cubic)?,
                    controls(&target,&states[step],&states[step+1],dt,cubic)?);
                let curve=delta.map(|point|std::array::from_fn(|axis|point[axis].sub(offset[axis])));
                let(proved,visited)=prove(&curve,Gate::Hold,&bounds,b,c)?;
                (norm2(curve[0]),norm2(curve[3]),proved,visited)
            };
            let endpoints=first.defined&&last.defined&&first.high<profile.squared.low&&last.high<profile.squared.low;
            let passed=proved&&endpoints;complete&=passed;
            intervals.push(json!({"solverInterval":step,"clock":{"start":times[step],"end":times[step+1],"units":"s"},
                "state":if passed{"proved"}else{"unresolved"},"fullIntervalProved":proved,"endpointsProved":endpoints,
                "visitedSubcells":visited,"startErrorSquaredMetres":distance_json(first),"endErrorSquaredMetres":distance_json(last)}));
        }
        Ok(json!({"complete":complete&&!intervals.is_empty(),"offsetFrame":"world","offsetMetres":profile.offset,
            "maximumErrorMetres":profile.maximum,"intervals":intervals,"sourceRigRewritten":false,
            "clock":{"start":times[start],"end":times[end],"units":"s"},
            "scope":"continuous relative displacement of the actual bound material points; no friction, grip, support load or whole-foot contact inferred"}))
    })();
    b.live_bytes=original;
    if let Ok(value)=&answer{let retained=super::super::held(value,b,c)?;b.reserve(retained)?;}
    answer
}
