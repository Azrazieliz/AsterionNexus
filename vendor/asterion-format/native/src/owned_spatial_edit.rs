//! Exact localized correction observation over actual retained native trajectories.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn same(a:&Value,z:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let work=crate::native_program::value_bytes(a,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(z,b.max_bytes,0)?)
        .ok_or("E_LIMIT: mechanical correction comparison work")?;
    b.charge(work,c)?;Ok(a==z)
}
fn index(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: exact spatial step index")?)?)}
fn rows<'a>(value:&'a Value,key:&str)->Result<&'a[Value]>{
    Ok(value[key].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: complete prior and proposed mechanical paths")?)
}
fn same_control_results(original:&Value,revised:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let (Some(a),Some(z))=(original.as_array(),revised.as_array())else{return Ok(false);};
    if a.len()!=z.len(){return Ok(false);}
    for (before,after) in a.iter().zip(z){
        b.charge(32,c)?;
        // Native host work/read meters and invocation lineage bookkeeping
        // may change when a retained step is reopened. The executed signed
        // operation and its actual continuous result may not: the result
        // also owns event/flux observables outside forces and constraints.
        for key in ["namespace","revision","mechanism"]{
            if before[key].as_str().is_none()||!same(&before[key],&after[key],b,c)?{return Ok(false);}
        }
        if before["validatedPure"]!=true||after["validatedPure"]!=true||
            before["acquisitionGranted"]!=false||after["acquisitionGranted"]!=false||
            before["result"]["state"]!="native-continuous-fields"||
            !same(&before["result"],&after["result"],b,c)?{
            return Ok(false);
        }
    }
    Ok(true)
}
pub fn verify(request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let previous=&request["previous"];let proposal=&request["proposal"];
    let earlier=&request["oldMotion"];let current=&request["motion"];
    if previous["converged"]!=true||proposal["converged"]!=true{
        return Err("E_PREDICATE: only independently verified actual mechanical solves may be compared".into());
    }
    let old=rows(previous,"definitions")?;let new=rows(proposal,"definitions")?;
    let old_pose=rows(previous,"frames")?;let new_pose=rows(proposal,"frames")?;
    let extent=old.len();
    let first=index(&request["firstStep"])?;let end=index(&request["lastStepExclusive"])?;
    if new.len()!=extent||old_pose.len()!=extent||new_pose.len()!=extent||first>=end||end>extent{
        return Err("E_SCOPE: exact source-preserving spatial correction interval".into());
    }
    for key in ["bindings","trajectory","periodic","duration"]{
        if earlier[key].is_null()||current[key].is_null()||!same(&earlier[key],&current[key],b,c)?{return Err("E_SCOPE: spatial correction cannot replace bindings, trajectory family or clock".into());}
    }
    if !previous["collisionGeometry"].is_object()||!proposal["collisionGeometry"].is_object()
        ||!same(&previous["collisionGeometry"],&proposal["collisionGeometry"],b,c)?{
        return Err("E_SCOPE: spatial correction cannot replace native collision topology or its position binding".into());
    }
    for k in [first,end]{
        let original=if k==0{&previous["initial"]}else{&old_pose[k-1]["state"]};
        let revised=if k==0{&proposal["initial"]}else{&new_pose[k-1]["state"]};
        if original.is_null()||revised.is_null()||!same(original,revised,b,c)?{
            return Err("E_PREDICATE: correction must rejoin both exact native cut states including velocity and constraint history".into());
        }
    }
    for i in 0..extent{
        if !old[i]["clock"].is_object()||!new[i]["clock"].is_object()
            ||!same(&old[i]["clock"],&new[i]["clock"],b,c)?{return Err("E_SCOPE: spatial correction changes the exact step clock".into());}
        if i>=first&&i<end{continue;}
        if !old_pose[i]["state"].is_object()||!new_pose[i]["state"].is_object()
            ||!old_pose[i]["integration"].is_object()||!new_pose[i]["integration"].is_object()
            ||!same(&old_pose[i]["state"],&new_pose[i]["state"],b,c)?
            ||!same(&old_pose[i]["integration"],&new_pose[i]["integration"],b,c)?{
            return Err("E_SCOPE: unaffected mechanical state or interpolation changed".into());
        }
        let a=old[i].as_object().ok_or("E_TYPE: actual prior step definition")?;
        let z=new[i].as_object().ok_or("E_TYPE: actual revised step definition")?;
        if a.len()!=z.len(){return Err("E_SCOPE: unaffected mechanical step definition changed".into());}
        for (key,value) in a{
            if key=="controlReceipts"{
                if !z.get(key).map(|other|same_control_results(value,other,b,c)).transpose()?.unwrap_or(false){
                    return Err("E_SCOPE: unaffected original Motion control or observation law changed".into());
                }
                continue;
            }
            if !z.get(key).map(|other|same(value,other,b,c)).transpose()?.unwrap_or(false){
                return Err("E_SCOPE: unaffected mechanical equation changed".into());
            }
        }
        let original=if i==0{&previous["initial"]}else{&old_pose[i-1]["state"]};
        let revised=if i==0{&proposal["initial"]}else{&new_pose[i-1]["state"]};
        if !same(original,revised,b,c)?{
            return Err("E_SCOPE: unaffected incoming mechanical state changed".into());
        }
    }
    b.reserve(4096)?;
    Ok(json!({"complete":true,"firstStep":first,"lastStepExclusive":end,"preservedUneditedIntervals":extent-(end-first),
        "cutPositionVelocityAndConstraintState":"exact","clock":"exact",
        "unaffectedMotionControlAndObservationLaw":"exact-source-and-native-result",
        "solverAndAppearanceQualification":"deferred"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn scoped_spatial_edit_keeps_cut_state_equations_and_unaffected_intervals(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<22);
        let pose=|position|json!({"coordinates":[position],"velocity":[0],"multipliers":[]});
        let definition=|i|json!({"clock":{"start":i,"end":i+1},"forceExpressions":[0],"controlReceipts":[
            {"namespace":"motion-source","revision":"exact-motion-source","mechanism":"signed-mechanical-fields",
                "validatedPure":true,"acquisitionGranted":false,"receipt":{"hostWork":5},
                "result":{"state":"native-continuous-fields","fields":[{"id":"flow",
                    "observationPlan":{"ledgers":[{"id":"independent-conservation","stored":0}]}}]}}]});
        let frames=(1..=4).map(|p|json!({"state":pose(p),"integration":{"dt":1,"start":p-1}})).collect::<Vec<_>>();
        let solution=json!({"initial":pose(0),"converged":true,"frames":frames,
            "definitions":(0..4).map(definition).collect::<Vec<_>>(),"collisionGeometry":{"triangles":[]}});
        let motion=json!({"bindings":[{"id":"actual-fixture-channel"}],"trajectory":{"interpolation":"linear"},
            "periodic":false,"duration":{"numerator":4,"denominator":1}});
        let mut request=json!({"previous":solution,"proposal":solution,"oldMotion":motion,"motion":motion,
            "firstStep":1,"lastStepExclusive":3});
        request["proposal"]["frames"][1]["state"]=pose(7);
        request["proposal"]["definitions"][1]["forceExpressions"]=json!([8]);
        request["proposal"]["definitions"][0]["controlReceipts"][0]["receipt"]["hostWork"]=json!(7);
        let correct=verify(&request,&mut budget,&cancel).unwrap();
        assert_eq!(correct["preservedUneditedIntervals"],2);
        assert_eq!(correct["unaffectedMotionControlAndObservationLaw"],"exact-source-and-native-result");
        let mut observation_only=request.clone();
        observation_only["proposal"]["definitions"][0]["controlReceipts"][0]["result"]["fields"][0]
            ["observationPlan"]["ledgers"][0]["stored"]=json!(1);
        assert!(verify(&observation_only,&mut budget,&cancel).unwrap_err().to_string()
            .contains("unaffected original Motion control or observation law changed"));
        let mut bad=request.clone();
        bad["proposal"]["frames"][2]["state"]["velocity"]=json!([3]);
        assert!(verify(&bad,&mut budget,&cancel).is_err());
        request["proposal"]["definitions"][3]["forceExpressions"]=json!([9]);
        assert!(verify(&request,&mut budget,&cancel).is_err());
    }
}
