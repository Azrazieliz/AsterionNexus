//! Evaluate a learned finite driver against the actual source-anchored
//! authored linear law. Match only a unique identical physical target,
//! frame, units and effect; unknown target meaning is never a contradiction.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

fn time(v:&Value)->Option<f64>{v.as_f64().filter(|n|n.is_finite()&&*n>=0.).map(|n|if n==0.{0.}else{n})}
fn interval(v:&Value)->Option<[f64;2]>{let row=v.as_array().filter(|a|a.len()==2)?;let a=time(&row[0])?;let z=time(&row[1])?;(a<z).then_some([a,z])}
fn exact_scope(driver:&Value,source:&Value)->bool{
    ["target","frame","units","effect","timeDomain","basis"].iter().all(|k|driver[*k]==source[*k])&&
        (source["frame"]!="parent-local-xyz"||["parent","receiverBinding"].iter().all(|k|driver[*k]==source[*k]))&&
        interval(&driver["interval"])==interval(&source["interval"])&&driver["basis"]=="finite-linear"
}
fn boundaries(driver:&Value,scope:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Option<BTreeSet<u64>>>{
    let Some(segments)=driver["segments"].as_array().filter(|a|!a.is_empty())else{return Ok(None)};
    let mut keys=BTreeSet::new();
    let mut at=scope[0];
    for segment in segments{
        b.charge(1,c)?;
        let(Some(a),Some(z))=(time(&segment["start"]),time(&segment["end"]))else{return Ok(None)};
        // The source law is contiguous over the authored interval. No
        // sorting, extrapolation or repairing candidate knots in evaluation.
        if a!=at||z<=a||z>scope[1]{return Ok(None)}
        at=z;
        if keys.insert(a.to_bits()){b.reserve(64)?}
        if keys.insert(z.to_bits()){b.reserve(64)?}
    }
    Ok((at==scope[1]).then_some(keys))
}
// A validated finite-linear roster is ordered and complete. Reuse an
// actual native single-segment invocation instead of rescanning every
// learned key for every source/candidate sample. Half-open selection and
// final endpoint behaviour match driver_at exactly.
struct Sampler<'a>{rows:&'a[Value],at:usize,dimensions:usize}
impl<'a> Sampler<'a>{
    fn position(&mut self,t:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
        while self.at+1<self.rows.len()&&self.rows[self.at]["end"].as_f64().is_some_and(|z|t>=z){
            b.charge(1,c)?;self.at+=1;
        }
        let piece=&self.rows[self.at];let n=crate::native_program::value_bytes(piece,b.max_bytes,0)?;
        b.charge(n.div_ceil(8)+1,c)?;
        b.with_live_scope(|b|{
            b.reserve(n+512)?;
            let scoped=json!({"basis":"finite-linear","segments":[piece]});
            Ok(match crate::knowledge_native::driver_at(&scoped,t){
                Ok((p,_))if p.len()==self.dimensions&&p.iter().all(|n|n.is_finite())=>Some(p),
                _=>None,
            })
        })
    }
}
fn equivalent(a:&[f64],z:&[f64])->bool{
    a.len()==z.len()&&a.iter().zip(z).all(|(x,y)|(x-y).abs()<=1e-12*x.abs().max(y.abs()).max(1.))
}
fn assess(driver:&Value,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(scope)=interval(&source["interval"])else{return Err("E_INTEGRITY: actual authored finite interval".into())};
    let Some(mut knots)=boundaries(source,scope,b,c)?else{return Err("E_INTEGRITY: actual authored finite segments".into())};
    let boundaries=boundaries(driver,scope,b,c)?;
    let mut failures=Vec::new();let mut compared=0usize;
    let valid_intervals=boundaries.is_some();
    // Exact reconstructed motion, not whether the learner happened to
    // emit an optional discontinuity annotation. Detect actual jumps by
    // sampling the adjacent endpoint values below.
    let valid_structure=valid_intervals;
    if let Some(keys)=boundaries{for k in keys{if knots.insert(k){b.reserve(64)?}}}
    let dimensions=source["segments"][0]["first"].as_array().map(Vec::len).filter(|n|matches!(*n,2|3)).ok_or("E_TYPE: authored finite Motion dimensions")?;
    let mut source_sampler=Sampler{rows:source["segments"].as_array().unwrap(),at:0,dimensions};
    let mut learned_sampler=if valid_intervals{Some(Sampler{rows:driver["segments"].as_array().unwrap(),at:0,dimensions})}else{None};
    // A linear function on each interval is fully determined by its
    // endpoints. Every authored AND learned breakpoint is visited. A
    // midpoint independently observes the segment's left-limit behaviour
    // even if the learned sampler picks the next segment at a discontinuity.
    b.reserve((knots.len()as u64).checked_mul(32).ok_or("E_LIMIT: authored motion comparison instants")?)?;
    let knots=knots.into_iter().map(f64::from_bits).collect::<Vec<_>>();
    let mut tests=Vec::new();
    for(i,&t)in knots.iter().enumerate(){
        tests.push(t);
        if let Some(&next)=knots.get(i+1){let half=t+(next-t)*0.5;if half>t&&half<next{tests.push(half)}}
    }
    for t in tests{
        let expected=source_sampler.position(t,b,c)?.ok_or("E_INTEGRITY: source driver cannot enact its own exact linear law")?;
        let actual=if let Some(sampler)=&mut learned_sampler{sampler.position(t,b,c)?}else{None};
        compared+=1;
        if actual.as_deref().is_none_or(|a|!equivalent(a,&expected)){
            let failure=json!({"atSeconds":t,"exactSourcePosition":expected,"actualPosition":actual});
            b.reserve(crate::native_program::value_bytes(&failure,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: motion failure witness")?)?;
            failures.push(failure);
        }
    }
    // A segment whose final value is inconsistent with its successor can
    // have a hidden jump selected away by the native endpoint evaluator.
    // Read the actual adjacent endpoint values as well.
    if let Some(rows)=driver["segments"].as_array(){for pair in rows.windows(2){
        b.charge(1,c)?;
        let a=pair[0]["last"].as_array().and_then(|v|v.iter().map(Value::as_f64).collect::<Option<Vec<_>>>());
        let z=pair[1]["first"].as_array().and_then(|v|v.iter().map(Value::as_f64).collect::<Option<Vec<_>>>());
        if a.as_deref().zip(z.as_deref()).is_none_or(|(a,z)|!equivalent(a,z)){
            let failure=json!({"discontinuousAtSeconds":pair[1]["start"],"leftPosition":a,"rightPosition":z});
            b.reserve(crate::native_program::value_bytes(&failure,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: motion discontinuity witness")?)?;
            failures.push(failure);
        }
    }}
    Ok(json!({"completeLinearIntervalCompared":valid_structure,"evaluatedPositions":compared,
        "failureCount":failures.len(),"failures":failures,"sameFinitePhysicalScope":true,
        "matchesEntireAuthoredPiecewiseLinearLaw":valid_structure&&failures.is_empty(),
        "nativeDriverExecuted":valid_intervals,"physicalMotionObserved":false}))
}
fn esc(s:&str)->String{s.replace('~',"~0").replace('/',"~1")}
pub(super) fn claims(candidate:&Value,report:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if candidate["derivative"]!="K06"||report["schema"]!="asterion.creator-authored-finite-motion/1"{return Ok(vec![])}
    let Some(known)=report["drivers"].as_object()else{return Ok(vec![])};
    let Some(learned)=candidate["data"]["motion"]["drivers"].as_object()else{return Ok(vec![])};
    let mut targets=BTreeMap::<&str,Vec<(&str,&Value)>>::new();
    for(id,driver)in learned{b.charge(1,c)?;if let Some(target)=driver["target"].as_str(){targets.entry(target).or_default().push((id,driver));}}
    let mut rows=Vec::new();
    for(id,law) in known{
        b.charge(1,c)?;
        let Some(target)=law["target"].as_str()else{continue};
        let Some(candidates)=targets.get(target).filter(|v|v.len()==1)else{continue};
        let (key,driver)=candidates[0];
        if !exact_scope(driver,law){continue}
        let mut detail=assess(driver,law,b,c)?;
        let correct=detail["matchesEntireAuthoredPiecewiseLinearLaw"]==true;
        detail["sourceLawDigest"]=json!(crate::operative::digest_metered("creator-exact-authored-motion-law/1",law,&mut|n|b.charge(n,c))?);
        detail["exactSourceKeyWitnesses"]=report["keyframeEvidence"].as_array().into_iter().flatten().find(|r|r["driver"]==id.as_str()).cloned().unwrap_or(Value::Null);
        let row=json!({"path":format!("/data/motion/drivers/{}",esc(key)),"sourceRoot":report["sourceRoot"],
            "left":key,"right":target,"predicate":"enacts-exact-authored-finite-trajectory","metric":law["units"],
            "state":if correct{"supported"}else{"contradicted"},"exactSourceContradiction":!correct,
            "observations":[{"association":"exact-authored-motion-driver-readback","actual":detail}],
            "canonicalTruth":false});
        b.reserve(crate::native_program::value_bytes(&row,b.max_bytes,0)?.checked_add(256).ok_or("E_LIMIT: actual Motion driver claims")?)?;
        rows.push(row);
    }
    Ok(rows)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn equal_endpoints_are_not_enough_for_actual_authored_linear_motion()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32<<20,10_000_000);
        let driver=|segments:Value|json!({"target":"screen/0/1","frame":"normalised-screen-xy-down","units":"frame-fraction","effect":"displacement",
            "basis":"finite-linear","timeDomain":"finite","interval":[0.,2.],"discontinuities":[],"segments":segments});
        let law=driver(json!([{"start":0.,"end":2.,"first":[0.,0.],"last":[1.,0.]}]));
        let curved=driver(json!([{"start":0.,"end":1.,"first":[0.,0.],"last":[0.8,0.2]},
            {"start":1.,"end":2.,"first":[0.8,0.2],"last":[1.,0.]}]));
        let same=driver(json!([{"start":0.,"end":1.,"first":[0.,0.],"last":[0.5,0.]},
            {"start":1.,"end":2.,"first":[0.5,0.],"last":[1.,0.]}]));
        let report=json!({"schema":"asterion.creator-authored-finite-motion/1","sourceRoot":"original","drivers":{"authored":law},
            "keyframeEvidence":[{"driver":"authored","keyWitnesses":[]}]});
        let candidate=|d:Value|json!({"derivative":"K06","data":{"motion":{"drivers":{"learned":d}}}});
        assert_eq!(claims(&candidate(curved),&report,&mut b,&c)?[0]["state"],"contradicted");
        assert_eq!(claims(&candidate(same),&report,&mut b,&c)?[0]["state"],"supported");
        let mut unrelated=law.clone();unrelated["target"]=json!("screen/0/2");
        assert!(claims(&candidate(unrelated),&report,&mut b,&c)?.is_empty());
        Ok(())
    }
}
