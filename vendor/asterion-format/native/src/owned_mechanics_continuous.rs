//! Complete interval partitions for actual retained coordinate trajectories.
//! This proves only the supplied zero-compliance predicates. Collision-set
//! coverage and the native surface-to-coordinate map remain separate evidence.
use super::{bytes,copy,interval,real,size,Budget,Result};
use interval::Range;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

pub(super) fn digest(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let available=b.max_bytes.saturating_sub(b.live_bytes);let(native,encoded)=crate::native_program::canonical_extent(value,available,0)?;
    let scratch=native.checked_mul(2).and_then(|v|v.checked_add(encoded.checked_mul(2)?)).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: mechanical predicate digest scratch")?;
    b.reserve(scratch)?;let result=(||->Result<_>{b.charge(native.checked_add(encoded).ok_or("E_LIMIT: predicate digest work")?,c)?;let source=crate::operative::canonical(value)?;
        let mut hash=Sha256::new();hash.update(b"asterion-mechanical-expression-v1\0");hash.update(source);Ok(format!("{:x}",hash.finalize()))})();b.release(scratch);result
}
// Restricted Bernstein control hull on the closed admitted path cell.
// For cubic paths this uses blossoms at the two *actual* cell boundaries;
// it does not treat the same normalized time as unrelated t/t²/t³ terms.
fn bernstein_blend(a:Range,z:Range,t:f64)->Range{
    if t==0.{return a;}if t==1.{return z;}
    if a.defined&&z.defined&&a.low==a.high&&z.low==z.high&&a.low==z.low{return a;}
    let time=Range::exact(t);
    a.mul(Range::exact(1.).sub(time)).add(z.mul(time))
}
pub(super) fn bernstein_cell<const N:usize>(controls:[Range;N],u:Range)->Range{
    if !u.defined||u.low<0.||u.high>1.{return Range::interval(f64::NEG_INFINITY,f64::INFINITY);}
    let mut lower=f64::INFINITY;let mut upper=f64::NEG_INFINITY;
    // The full-cell hull is just the original controls.
    if u.low==0.&&u.high==1.{
        for value in controls{
            if !value.defined{return value;}
            lower=lower.min(value.low);upper=upper.max(value.high);
        }
        return Range::interval(lower,upper);
    }
    for j in 0..N{
        let mut values=controls;
        for tier in 1..N{
            let time=if tier<N-j{u.low}else{u.high};
            for k in 0..N-tier{values[k]=bernstein_blend(values[k],values[k+1],time);}
        }
        let value=values[0];
        if !value.defined{return value;}
        lower=lower.min(value.low);upper=upper.max(value.high);
        if u.low==u.high{break;}
    }
    Range::interval(lower,upper)
}
pub(super) struct Path<'a>{pub previous:&'a[f64],pub previous_velocity:&'a[f64],pub current:&'a[f64],pub current_velocity:&'a[f64],pub dt:f64,pub cubic:bool}
impl Path<'_>{
    pub fn value(&self,index:usize,u:Range,velocity:bool)->Result<Range>{
        let q0=Range::exact(*self.previous.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);let q1=Range::exact(*self.current.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);
        // These are exact defining endpoint identities of the retained path,
        // not an approximate polynomial evaluation. Avoid widening an exact
        // endpoint through canceling Hermite coefficients.
        if !velocity&&u.defined&&u.low==u.high{if u.low==0.{return Ok(q0);}if u.low==1.{return Ok(q1);}}
        let dt=Range::exact(self.dt);
        let offset=if q0.defined&&q1.defined&&q0.low==q1.low{Range::exact(0.)}else{q1.sub(q0)};
        if !self.cubic{return Ok(if velocity{offset.div(dt)}else{bernstein_cell([q0,q1],u)});}
        let v0=Range::exact(*self.previous_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);let v1=Range::exact(*self.current_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);
        if velocity&&u.defined&&u.low==u.high{if u.low==0.{return Ok(v0);}if u.low==1.{return Ok(v1);}}
        if velocity{
            let middle=offset.mul(Range::exact(3.)).div(dt).sub(v0).sub(v1);
            Ok(bernstein_cell([v0,middle,v1],u))
        }else{
            let third=dt.div(Range::exact(3.));
            Ok(bernstein_cell([q0,q0.add(v0.mul(third)),q1.sub(v1.mul(third)),q1],u))
        }
    }
    pub fn acceleration(&self,index:usize,u:Range)->Result<Range>{
        let q0=Range::exact(*self.previous.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);
        let q1=Range::exact(*self.current.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);
        if !self.cubic{return Ok(Range::exact(0.));}
        let v0=Range::exact(*self.previous_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);
        let v1=Range::exact(*self.current_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);
        let dt=Range::exact(self.dt);
        let offset=if q0.defined&&q1.defined&&q0.low==q1.low{Range::exact(0.)}else{q1.sub(q0)};
        let base=offset.mul(Range::exact(6.)).div(dt);
        let start=base.sub(Range::exact(4.).mul(v0)).sub(Range::exact(2.).mul(v1)).div(dt);
        let end=base.neg().add(Range::exact(2.).mul(v0)).add(Range::exact(4.).mul(v1)).div(dt);
        Ok(bernstein_cell([start,end],u))
    }
    pub fn jerk(&self,index:usize)->Result<Range>{
        let q0=Range::exact(*self.previous.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);
        let q1=Range::exact(*self.current.get(index).ok_or("E_TYPE: actual trajectory coordinate")?);
        if !self.cubic{return Ok(Range::exact(0.));}
        let v0=Range::exact(*self.previous_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);
        let v1=Range::exact(*self.current_velocity.get(index).ok_or("E_TYPE: actual trajectory velocity")?);
        let dt=Range::exact(self.dt);
        let offset=if q0.defined&&q1.defined&&q0.low==q1.low{Range::exact(0.)}else{q1.sub(q0)};
        Ok(v0.add(v1).mul(Range::exact(6.)).sub(offset.div(dt).mul(Range::exact(12.))).div(dt.square()))
    }

}
#[derive(Clone,Copy)]struct Segment{low:f64,high:f64,depth:usize}
#[derive(Clone,Copy)]struct Enclosed{segment:Segment,bound:Range,class:&'static str}
pub(super) fn verify(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_with_frames(program,inputs,previous,previous_velocity,current,current_velocity,b,c,true,None,None)
}
pub(super) fn verify_basis(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_with_frames(program,inputs,previous,previous_velocity,current,current_velocity,b,c,false,None,None)
}
// Only the liquid solver may supply its actual conserved footprint authority.
// Never interpret an identically named request field as an exemption.
pub(super) fn verify_fluid_basis(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],footprints:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_with_frames(program,inputs,previous,previous_velocity,current,current_velocity,b,c,false,Some(footprints),None)
}
pub(super) fn verify_floating_basis(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],
    current:&[f64],current_velocity:&[f64],footprints:Option<&Value>,interface:[&str;2],faces:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let interface=super::collision::FluidInterface{liquid:interface[0],hull:interface[1],liquid_faces:faces};
    verify_with_frames(program,inputs,previous,previous_velocity,current,current_velocity,b,c,false,footprints,Some(interface))
}
fn verify_with_frames(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],
    b:&mut Budget,c:&AtomicBool,include_frames:bool,footprints:Option<&Value>,interface:Option<super::collision::FluidInterface<'_>>)->Result<Value>{
    if inputs.get("liquidCellFootprints").is_some(){return Err("E_AUTHORITY: internal conserved fluid footprint is not an authored mechanical exemption".into());}
    let Some(policy)=program.get("continuous")else{
        if super::optional(program,"collision").is_some(){return Err("E_TYPE: requested swept collision verification requires the actual continuous trajectory policy".into());}
        b.reserve(2048)?;return Ok(json!({"schema":"asterion.mechanical-continuous-verification/1","state":"not-requested","scope":"no-between-sample-proof-claimed"}));};
    let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;let width=real(&policy["minimumParameterWidth"])?;let tolerance=real(&policy["scaledTolerance"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.||tolerance<0.{return Err("E_TYPE: actual continuous verification admission and tolerance".into());}
    let cubic=match inputs["trajectory"]["interpolation"].as_str(){Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err("E_TYPE: continuous verification needs the actual retained coordinate interpolation".into())};
    let dt=real(&inputs["dt"])?;let start=real(&inputs["time"])?;if dt<=0.||!start.is_finite()||!(start+dt).is_finite(){return Err("E_CLOCK: actual continuous trajectory time".into());}
    if previous.len()!=current.len()||previous_velocity.len()!=previous.len()||current_velocity.len()!=current.len(){return Err("E_TYPE: actual retained trajectory extent".into());}
    let path=Path{previous,previous_velocity,current,current_velocity,dt,cubic};let source=inputs["constraints"].as_array().ok_or("E_TYPE: actual continuous predicate set")?;
    let manifold=policy["forceBalance"]["schema"]=="asterion.native-affine-manifold-force-balance-policy/1";
    let mixed_timed=super::viscous::finite_window_policy(program)?.is_some();
    let timed=if include_frames&&(mixed_timed||manifold&&policy["forceBalance"]["requireFiniteLoadSupportWindows"]==true){
        Some(super::collision::contact_windows(&program["collision"],inputs,b,c)?)
    }else{None};
    b.reserve(bytes(source.len(),std::mem::size_of::<Value>())?.checked_add(bytes(previous.len(),512)?).and_then(|v|v.checked_add(16384)).ok_or("E_LIMIT: actual continuous proof output")?)?;
    let geometry=if let Some(interface)=interface{
        super::collision::verify_floating(program,inputs,&path,start,footprints,interface,b,c)?
    }else{match footprints{
        Some(record)=>super::collision::verify_fluid(program,inputs,&path,start,record,b,c)?,
        None=>super::collision::verify(program,inputs,&path,start,b,c)?,
    }};
    let oblique=if timed.is_some(){
        geometry.as_ref().map(|value|super::collision::exact_uniform_plane_zero_cells(value,b,c)).transpose()?
    }else{None};
    let verified_endpoints=if policy["automaticFiniteFaceFeatures"].is_object(){
        geometry.as_ref().map(|value|super::collision::exact_finite_endpoint_nonnegative(value,b,c)).transpose()?
    }else{None};
    let mut constraints=Vec::new();constraints.try_reserve_exact(source.len())?;let mut all_proved=true;let mut any_violating=false;
    for(index,constraint)in source.iter().enumerate(){b.charge(1,c)?;if real(&constraint["compliance"])?!=0.{continue;}
        let id=constraint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: continuous predicate identity")?;let unilateral=match constraint["kind"].as_str(){Some("equal")=>false,Some("nonnegative")=>true,_=>return Err("E_TYPE: continuous predicate relation".into())};
        if super::cartesian_face_slide::impact_chart(&constraint["friction"])?.is_some(){
            // Do not treat the event template's seed point or infinite
            // signed plane as a continuous force/position constraint.
            // Complete independent swept original geometry still has to
            // clear every cell, and the impulse is separately authorized.
            b.reserve(2048+u64::try_from(id.len())?)?;
            constraints.push(json!({"id":id,"index":index,"kind":constraint["kind"],
                "expression":copy(&constraint["expression"],b,c)?,"intervals":[],"coverageComplete":true,
                "parameterScope":null,"state":"geometry-only-signed-transient-contact-template"}));
            continue;
        }
        if timed.as_ref().and_then(|windows|windows.get(id)).is_some_and(Option::is_none){
            b.charge(24,c)?;b.reserve(4096+u64::try_from(id.len())?)?;
            let expression=copy(&constraint["expression"],b,c)?;
            constraints.push(json!({"id":id,"index":index,"kind":constraint["kind"],"expression":expression,
                "intervals":[],"coverageComplete":true,"parameterScope":null,
                "state":"inactive-outside-signed-finite-contact-clock"}));
            continue;
        }
        // Only an independently verified finite geometry law has a
        // restricted signed clock. Ordinary constraints remain global.
        let signed_scope=if unilateral&&geometry.as_ref().is_some_and(|v|
            v["state"]=="proved"&&v["coverageComplete"]==true){
            timed.as_ref().and_then(|windows|windows.get(id)).copied().flatten()
        }else{None};
        let [scope_start,scope_end]=signed_scope.unwrap_or([0.,1.]);
        let scale=real(&constraint["residualScale"])?;let allowed=constraint.get("continuousTolerance").map(real).transpose()?.unwrap_or(tolerance*scale);
        if scale<=0.||allowed<0.||!allowed.is_finite(){return Err("E_TYPE: explicit continuous residual tolerance".into());}
        let digest=digest(&constraint["expression"],b,c)?;let baseline=b.live_bytes;
        let intervals=(||->Result<Vec<Enclosed>>{
            // A depth-first partition needs only depth+1 pending intervals.
            // Maximum evaluated nodes plus pending leaves bounds the retained
            // certificate even when a budget policy stops subdivision.
            let extent=maximum.checked_add(depth).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: continuous partition extent")?;
            let oblique_cells=oblique.as_ref().and_then(|rows|rows.get(id)).map(Vec::as_slice).unwrap_or(&[]);
            let endpoint_cells=if unilateral{
                verified_endpoints.as_ref().and_then(|rows|rows.get(id)).map(Vec::as_slice).unwrap_or(&[])
            }else{&[]};
            let clock_extent=oblique_cells.len().checked_add(endpoint_cells.len()).and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(depth+2))
                .ok_or("E_LIMIT: exact oblique continuous partition extent")?;
            let extent=extent.checked_add(clock_extent).ok_or("E_LIMIT: exact oblique retained predicate extent")?;
            b.reserve(bytes(clock_extent,std::mem::size_of::<Segment>()+16)?
                .checked_add(bytes(extent,std::mem::size_of::<Enclosed>())?).ok_or("E_LIMIT: interval partition admission")?)?;
            let mut queue=Vec::new();queue.try_reserve_exact(clock_extent)?;
            let mut cuts=Vec::new();cuts.try_reserve_exact(clock_extent)?;cuts.extend([scope_start,scope_end]);
            for range in oblique_cells{b.charge(4,c)?;for &edge in range{
                if scope_start<edge&&edge<scope_end{cuts.push(edge);}
            }}
            for (range,_) in endpoint_cells{b.charge(4,c)?;for &edge in range{
                if scope_start<edge&&edge<scope_end{cuts.push(edge);}
            }}
            b.charge(u64::try_from(cuts.len())?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: oblique hard-gap cut ordering")?,c)?;
            cuts.sort_unstable_by(f64::total_cmp);cuts.dedup();
            for window in cuts.windows(2).rev(){
                queue.push(Segment{low:window[0],high:window[1],depth:0});
            }
            let mut output=Vec::new();output.try_reserve_exact(extent)?;let mut visited=0usize;
            // Exact affine predicate enclosure is independent of whether the
            // caller additionally requests a continuous force manifold.
            let affine=super::reactions::manifold::predicate(&constraint["expression"],&path,start,program,b,c)?;
            let normalized=if affine.is_none()&&timed.as_ref().is_some_and(|windows|windows.contains_key(id)){
                super::reactions::manifold::normalized_plane_predicate(&constraint["expression"],&path,start,program,b,c)?
            }else{None};
            while let Some(segment)=queue.pop(){b.charge(1,c)?;let u=Range::interval(segment.low,segment.high);
                let coordinate=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
                let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(start).add(u.mul(Range::exact(dt))))};
                if !oblique_cells.is_empty(){b.charge(u64::from(usize::BITS),c)?;}
                let seat=oblique_cells.get(oblique_cells.partition_point(|v|v[1]<=u.low));
                let exact_oblique=seat.is_some_and(|range|range[0]<=u.low&&range[1]>=u.high);
                if !endpoint_cells.is_empty(){b.charge(u64::from(usize::BITS),c)?;}
                let endpoint=endpoint_cells.get(endpoint_cells.partition_point(|(range,_)|range[1]<=u.low))
                    .filter(|(range,_)|range[0]<=u.low&&range[1]>=u.high);
                let bound=if visited<maximum{
                    visited+=1;
                    if exact_oblique{Range::exact(0.)}
                    else if let Some((_,high))=endpoint{Range::interval(0.,*high)}
                    else if let Some(affine)=&affine{b.charge(32,c)?;affine(u)}
                    else if let Some(normalized)=&normalized{b.charge(48,c)?;normalized(u)}
                    else{interval::evaluate(&constraint["expression"],&state,program,b,c)?}
                }else{Range{low:f64::NEG_INFINITY,high:f64::INFINITY,defined:false}};
                let class=if bound.defined&&bound.low>=-allowed&&(unilateral||bound.high<=allowed){"proved"}
                    else if bound.defined&&(bound.high< -allowed||!unilateral&&bound.low>allowed){"violating"}else{"unresolved"};
                if class=="unresolved"&&visited<maximum&&segment.depth<depth&&segment.high-segment.low>width{
                    let middle=segment.low+(segment.high-segment.low)*0.5;
                    if middle>segment.low&&middle<segment.high{queue.push(Segment{low:middle,high:segment.high,depth:segment.depth+1});queue.push(Segment{low:segment.low,high:middle,depth:segment.depth+1});continue;}
                }
                if output.len()>=extent{return Err("E_INVARIANT: actual interval partition exceeded its admitted leaf bound".into());}output.push(Enclosed{segment,bound,class});
            }Ok(output)
        })()?;
        let mut cursor=scope_start;for value in &intervals{b.charge(1,c)?;if value.segment.low!=cursor||value.segment.high<=value.segment.low{return Err("E_INVARIANT: actual continuous partition has a gap or overlap".into());}cursor=value.segment.high;}
        if cursor!=scope_end{return Err("E_INVARIANT: actual continuous partition does not cover the signed predicate scope".into());}
        let proved=intervals.iter().all(|v|v.class=="proved");let violating=intervals.iter().any(|v|v.class=="violating");all_proved&=proved;any_violating|=violating;
        b.reserve(bytes(intervals.len(),2048)?.checked_add(u64::try_from(id.len())?.checked_mul(2).ok_or("E_LIMIT: predicate identity retention")?).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual interval certificate output")?)?;
        let expression=copy(&constraint["expression"],b,c)?;
        let mut result=json!({"id":id,"index":index,"expressionDigest":digest,"kind":constraint["kind"],"allowedResidual":{"minimum":-allowed,"maximum":if unilateral{None}else{Some(allowed)}},
            "intervals":intervals.iter().map(|value|json!({"parameter":[value.segment.low,value.segment.high],"depth":value.segment.depth,"bound":if value.bound.defined{Some([value.bound.low,value.bound.high])}else{None},"classification":value.class})).collect::<Vec<_>>(),
            "coverageComplete":true,"state":if proved{"proved"}else if violating{"violating"}else{"unresolved"}});
        if let Some(scope)=signed_scope{
            result["parameterScope"]=json!(scope);
            result["outsideScopeAuthority"]=json!("independently-proved-complete-swept-collision");
        }
        result.as_object_mut().ok_or("E_INVARIANT: actual continuous predicate certificate")?.insert("expression".into(),expression);
        drop(intervals);b.live_bytes=baseline;let retained=super::held(&result,b,c)?;b.reserve(retained)?;constraints.push(result);
    }
    let joints=super::joints::verify(program,inputs,&path,start,b,c)?;
    all_proved&=joints.as_ref().is_none_or(|value|value["state"]=="proved");
    any_violating|=joints.as_ref().is_some_and(|value|value["state"]=="violating");
    let geometry_proved=geometry.as_ref().is_none_or(|value|value["state"]=="proved");all_proved&=geometry_proved;
    any_violating|=geometry.as_ref().is_some_and(|value|value["state"]=="violating");
    let reactions=if include_frames{super::reactions::observe(program,inputs,&path,start,geometry.as_ref(),b,c)?}else{None};
    all_proved&=reactions.as_ref().is_none_or(|value|value["state"]=="proved");
    any_violating|=reactions.as_ref().is_some_and(|value|value["state"]=="violating");
    let centroidal=if include_frames{
        super::centroidal_support::observe(program,inputs,&path,start,geometry.as_ref(),reactions.as_ref(),b,c)?
    }else{None};
    all_proved&=centroidal.as_ref().is_none_or(|value|value["state"]=="proved");
    any_violating|=centroidal.as_ref().is_some_and(|value|value["state"]=="violating");
    let friction=if include_frames{super::friction::verify_frame_path(program,inputs,geometry.as_ref(),previous,previous_velocity,current,current_velocity,b,c)?}else{None};
    all_proved&=friction.as_ref().is_none_or(|value|value["state"]=="proved");any_violating|=friction.as_ref().is_some_and(|value|value["state"]=="violating");
    let units=copy(&inputs["coordinateUnits"],b,c)?;let source_clock=inputs.get("clock").map(|value|copy(value,b,c)).transpose()?;
    let mut result=json!({"schema":"asterion.mechanical-continuous-verification/1","numericPolicy":"outward-interval-binary64-series-v1","coordinateEnclosure":"retained curve with directed Bernstein subcell controls",
        "expressionSemantics":"real-functions-over-exact-binary64-literals",
        "scope":if reactions.as_ref().is_some_and(|row|row["compliantLoadProved"]==true){
            "zero-compliance-hard-constraints-and-independently-observed-compliant-force-balance"
        }else{"all-zero-compliance-input-constraints"},"geometryCoverage":if geometry.is_some(){"complete-bound-triangle-pairs; source-enumeration-check-required"}else{"requires-independent-complete-surface-and-contact-set-binding"},
        "path":{"kind":if cubic{"cubic-hermite-coordinate"}else{"linear-coordinate"},"parameter":[0.,1.],"startTime":start,"dt":dt,
            "startCoordinates":previous,"endCoordinates":current,"startVelocity":previous_velocity,"endVelocity":current_velocity,
            "velocitySemantics":"derivative-of-the-same-retained-coordinate-path"},
        "coverageComplete":true,"state":if all_proved{"proved"}else if any_violating{"violating"}else{"unresolved"},"empiricalAcceptance":"pending"});
    let path=result["path"].as_object_mut().ok_or("E_INVARIANT: actual retained certificate path")?;
    path.insert("coordinateUnits".into(),units);path.insert("sourceClock".into(),source_clock.unwrap_or(Value::Null));
    let output=result.as_object_mut().ok_or("E_INVARIANT: actual continuous certificate")?;output.insert("constraints".into(),Value::Array(constraints));
    output.insert("geometry".into(),geometry.unwrap_or(Value::Null));output.insert("frictionFrames".into(),friction.unwrap_or(Value::Null));
    let force_key=if manifold{"continuousManifoldForceBalance"}else{"continuousAxisForceBalance"};
    output.insert(force_key.into(),reactions.unwrap_or(Value::Null));
    if manifold{output.insert("continuousAxisForceBalance".into(),Value::Null);}
    if let Some(centroidal)=centroidal{output.insert("centroidalSupportControl".into(),centroidal);}
    output.insert("jointEnvelopes".into(),joints.unwrap_or(Value::Null));Ok(result)
}

// Compact failure localization; never changes the continuous proof or admission.
 // Bound traversal and output independently of the size of the retained proof.
pub(in crate::owned_mechanics) fn failure_location(proof:&Value)->String{
    use std::fmt::Write;
    let mut out=String::with_capacity(512);
    for key in ["jointEnvelopes","frictionFrames","continuousAxisForceBalance","continuousManifoldForceBalance","centroidalSupportControl"]{
        if let Some(state)=proof[key]["state"].as_str(){
            if state!="proved"{let _=write!(out," {key}={:.64}",state);}
        }
    }
    let geometry=&proof["geometry"];
    if let Some(state)=geometry["solids"]["state"].as_str(){
        let _=write!(out," solids={:.64}",state);
    }
    for key in ["primitiveValidity","pairs"]{
        if let Some(rows)=geometry[key].as_array(){
            if let Some((index,row))=rows.iter().take(128).enumerate().find(|(_,row)|row["state"]!="proved"){
                let _=write!(out," {key}[{index}]");
                if let Some(indices)=row["triangles"].as_array(){
                    for v in indices.iter().take(2){if let Some(n)=v.as_u64(){let _=write!(out," {n}");}}
                }
                if let Some(n)=row["triangle"].as_u64(){let _=write!(out," {n}");}
                if let Some(intervals)=row["intervals"].as_array(){
                    if let Some((i,cell))=intervals.iter().take(128).enumerate().find(|(_,cell)|{
                        cell["classification"].as_str().is_none_or(|v|!matches!(v,
                            "proved-separated"|"proved-nondegenerate"|"proved-open-flight-between-original-finite-contact-seats"))
                    }){
                        let _=write!(out," cell[{i}]={:.96}",cell["classification"].as_str().unwrap_or("missing"));
                    }
                }
            }else if rows.len()>128{let _=write!(out," {key}:first-128-only");}
        }
    }
    if let Some(rows)=proof["constraints"].as_array(){
        if let Some((index,row))=rows.iter().take(128).enumerate().find(|(_,row)|{
            matches!(row["state"].as_str(),Some("unresolved"|"violating"))
        }){
            let _=write!(out," constraint[{index}]={:.64}",row["id"].as_str().unwrap_or("missing"));
        }
    }
    out
}

#[cfg(test)]
mod exact_cell_fixtures{
    use super::*;
    #[test]
    fn authored_internal_fluid_authority_is_rejected_before_generic_verification(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let inputs=json!({"liquidCellFootprints":{"schema":"asterion.native-wet-cell-footprints/1"}});
        assert!(verify_basis(&json!({}),&inputs,&[0.],&[0.],&[0.],&[0.],&mut b,&c).is_err());
    }
    #[test]
    fn retained_world_coordinates_and_rates_share_one_exact_subcell_basis(){
        let a=[0.,12.];let z=[0.,12.];let v0=[3.,0.];let v1=[-3.,0.];
        let path=Path{previous:&a,previous_velocity:&v0,current:&z,current_velocity:&v1,dt:1.,cubic:true};
        let u=Range::interval(0.25,0.5);
        let q=path.value(0,u,false).unwrap();
        assert!(q.defined&&q.low<=0.5625&&q.high>=0.75&&q.high-q.low<0.188);
        let v=path.value(0,u,true).unwrap();
        assert!(v.defined&&v.low<=0.&&v.high>=1.5&&v.high-v.low<1.501);
        let a=path.acceleration(0,u).unwrap();
        assert!(a.defined&&a.low<=-6.&&a.high>=-6.&&a.high-a.low<1e-10);
        let pinned=path.value(1,Range::interval(0.,1.),false).unwrap();
        assert_eq!((pinned.low,pinned.high),(12.,12.));
        assert_eq!(path.value(0,Range::exact(0.),true).unwrap().low,3.);
    }
}
