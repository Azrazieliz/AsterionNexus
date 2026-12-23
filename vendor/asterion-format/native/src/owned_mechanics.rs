//! Generic mechanics over equations, identities, units and states owned by
//! the invoking file. This module supplies numerical operations, not a rig,
//! garment, body, motion repertoire or learned controller.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
#[path="owned_mechanics_expression.rs"]mod expression;
#[path="owned_mechanics_metric.rs"]mod metric;
#[path="owned_mechanics_viscous.rs"]mod viscous;
#[path="owned_mechanics_step.rs"]mod integration;
#[path="owned_mechanics_harmonic_seed.rs"]mod harmonic_seed;
#[path="owned_mechanics_cycle.rs"]mod cycle;
#[path="owned_mechanics_interval.rs"]pub(crate) mod interval;
#[path="owned_mechanics_continuous.rs"]mod continuous;
#[path="owned_mechanics_collision.rs"]mod collision;
#[path="owned_mechanics_friction.rs"]mod friction;
#[path="owned_mechanics_deforming_edge_transport.rs"]mod deforming_edge_transport;
#[path="owned_mechanics_rotating_face.rs"]mod rotating_face;
#[path="owned_mechanics_cartesian_face_slide.rs"]mod cartesian_face_slide;
#[path="owned_mechanics_reactions.rs"]mod reactions;
#[path="owned_mechanics_centroidal_support.rs"]mod centroidal_support;
#[path="owned_mechanics_rotation.rs"]pub(crate) mod rotation;
#[path="owned_mechanics_observation.rs"]mod observation;
#[path="owned_mechanics_pose_binding.rs"]pub(crate) mod pose_binding;
#[path="owned_mechanics_joints.rs"]mod joints;
#[path="owned_spatial_events.rs"]mod spatial_events;
#[path="owned_mechanics_force_window.rs"]mod force_window;
#[path="owned_mechanics_initial_impact.rs"]mod initial_impact;
#[path="owned_mechanics_edge_impact_binding.rs"]mod edge_impact_binding;
#[path="owned_mechanics_fluid.rs"]mod fluid;
#[path="owned_mechanics_rotor_replay.rs"]pub(crate) mod rotor_replay;
#[path="owned_mechanics_spatial_rigid_replay.rs"]pub(crate) mod spatial_rigid_replay;
#[path="owned_mechanics_spatial_rigid_glb_keys.rs"]pub(crate) mod spatial_rigid_glb_keys;
#[path="owned_mechanics_rotor_glb_keys.rs"]pub(crate) mod rotor_glb_keys;
#[path="owned_mechanics_fluid_wet.rs"]pub(crate) mod wet_topology;
#[path="owned_mechanics_impact_friction.rs"]mod impact_friction;
#[path="owned_mechanics_affine_impact.rs"]mod affine_impact;
#[path="owned_mechanics_affine_time.rs"]mod affine_time;
#[path="owned_mechanics_artwork_contact.rs"]mod artwork_contact;
#[path="owned_mechanics_deformable_surface.rs"]pub(crate) mod deformable_surface;
pub(crate) use deformable_surface::terminal_friction::matches_phase as matches_material_friction_phase;

fn real(value:&Value)->Result<f64>{let number=value.as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: finite actual mechanical scalar")?;
    if value.as_i64().is_some_and(|i|number as i128!=i as i128)||value.as_u64().is_some_and(|i|number as i128!=i as i128){return Err("E_NUMERIC: mechanical integer is not exactly representable in binary64".into());}Ok(number)}
fn array(value:&Value)->Result<&Vec<Value>>{value.as_array().ok_or_else(||"E_TYPE: actual mechanical array".into())}
fn size(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: actual mechanical extent")?)?)}
fn bytes(count:usize,width:usize)->Result<u64>{Ok(u64::try_from(count.checked_mul(width).ok_or("E_LIMIT: mechanical allocation extent")?)?)}
fn optional<'a>(value:&'a Value,key:&str)->Option<&'a Value>{value.get(key).filter(|v|!v.is_null())}
fn vector(value:&Value,length:usize,budget:&mut Budget)->Result<Vec<f64>>{
    let rows=value.as_array().filter(|rows|rows.len()==length).ok_or("E_TYPE: actual mechanical vector extent")?;
    budget.reserve(bytes(length,8)?)?;let mut result=Vec::new();result.try_reserve_exact(length)?;for row in rows{result.push(real(row)?);}Ok(result)
}
fn dot(left:&[f64],right:&[f64])->Result<f64>{
    if left.len()!=right.len(){return Err("E_TYPE: mechanical vector pairing".into());}
    let value=left.iter().zip(right).map(|(a,b)|a*b).sum::<f64>();
    if !value.is_finite(){return Err("E_NUMERIC: mechanical dot overflow".into());}Ok(value)
}
fn held(value:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<u64>{
    let amount=crate::native_program::value_bytes(value,budget.max_bytes,0)?;
    budget.charge(amount/16+1,cancel)?;Ok(amount)
}
fn copy(value:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{let amount=held(value,budget,cancel)?;budget.reserve(amount)?;Ok(value.clone())}
pub(crate) fn clock_projection(start:&Value,end:&Value)->Result<(f64,f64)>{cycle::clock_projection(start,end)}

/// Reuse the complete swept-triangle engine on actual reopened affine cap
/// endpoints. The caller independently owns articulation and interval
/// geometry; this path admits no unilateral contacts or projection.
/// A single actual closed-boundary assembly is checked as an indexed
/// surface universe here. Solid orientation and interior authority are
/// verified separately by the owning reopened cap proof.
pub(crate) fn verify_reopened_affine_shell(first:&[[f64;3]],last:&[[f64;3]],triangles:&[[usize;3]],
    maximum_pairs:usize,maximum_cells:usize,maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if first.is_empty()||first.len()!=last.len()||triangles.is_empty()||maximum_pairs==0||maximum_cells==0||!(1..=24).contains(&maximum_depth){
        return Err("E_SCOPE: bounded independently reopened affine cap shell".into());
    }
    let result=b.with_live_scope(|b|->Result<_>{
        b.reserve(bytes(first.len(),2048)?.checked_add(bytes(triangles.len(),1024)?)
            .ok_or("E_LIMIT: actual affine shell verification source")?)?;
        let mut vertices=Vec::new();let mut faces=Vec::new();
        for i in 0..first.len(){
            b.charge(24,c)?;
            let base=i.checked_mul(3).ok_or("E_LIMIT: affine cap coordinate index")?;
            vertices.push(json!({"id":i,"source":{"component":"decoded-cap-shell","vertex":i},
                "position":(0..3).map(|k|json!({"op":"coordinate","index":base+k})).collect::<Vec<_>>()}));
        }
        for (i,t) in triangles.iter().enumerate(){
            b.charge(24,c)?;
            if t.iter().any(|v|*v>=first.len()){return Err("E_BINDING: actual reopened affine shell triangle indices".into());}
            faces.push(json!({"id":i,"source":{"component":"decoded-cap-shell","triangle":i},"vertices":t,"thickness":0.}));
        }
        let program=json!({"maximumExpressionNodes":8,"maximumExpressionDepth":4,"collision":{
            "maximumVertices":first.len(),"maximumTriangles":triangles.len(),"maximumPairs":maximum_pairs,"leafTriangles":8,
            "maximumCoverageCells":maximum_pairs,"maximumDepth":maximum_depth,"maximumIntervals":maximum_cells,
            "minimumParameterWidth":libm::ldexp(1.,-(maximum_depth as i32))}});
        let input=json!({"constraints":[],"collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1",
            "frame":"world","positionUnit":"m","vertices":vertices,"triangles":faces,
            "surfacePhysics":{"decoded-cap-shell":{"id":"decoded-cap-shell","domain":"surface","thickness":0.}}}});
        let first=first.iter().flatten().copied().collect::<Vec<_>>();let last=last.iter().flatten().copied().collect::<Vec<_>>();
        let zero=vec![0.;first.len()];
        let path=continuous::Path{previous:&first,previous_velocity:&zero,current:&last,current_velocity:&zero,dt:1.,cubic:false};
        collision::verify(&program,&input,&path,0.,b,c)?.ok_or_else(||"E_BINDING: actual affine shell coverage absent".into())
    })?;
    let retained=held(&result,b,c)?;
    b.reserve(retained)?;
    Ok(result)
}

pub(crate) fn verify_directed_shell_cell(points:&[[interval::Range;3]],faces:&[[usize;3]],maximum_candidates:usize,remaining:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    collision::directed_shell_cell(points,faces,maximum_candidates,remaining,b,c)
}

pub(crate) fn verify_reopened_analytic_shell(geometry:&Value,maximum_pairs:usize,
    maximum_cells:usize,maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let vertices=geometry["vertices"].as_array().ok_or("E_SHAPE: actual analytic cap vertices")?.len();
    let triangles=geometry["triangles"].as_array().ok_or("E_SHAPE: actual analytic cap triangles")?.len();
    if vertices==0||triangles==0||maximum_pairs==0||maximum_cells==0||!(1..=24).contains(&maximum_depth){
        return Err("E_SCOPE: bounded reopened analytic cap shell".into());
    }
    let result=b.with_live_scope(|b|->Result<_>{
        let program=json!({"maximumExpressionNodes":4096,"maximumExpressionDepth":8,"collision":{
            "maximumVertices":vertices,"maximumTriangles":triangles,"maximumPairs":maximum_pairs,"leafTriangles":8,
            "maximumCoverageCells":maximum_pairs,"maximumDepth":maximum_depth,"maximumIntervals":maximum_cells,
            "minimumParameterWidth":libm::ldexp(1.,-(maximum_depth as i32))}});
        let input=json!({"constraints":[],"collisionGeometry":copy(geometry,b,c)?});
        let path=continuous::Path{previous:&[],previous_velocity:&[],current:&[],current_velocity:&[],dt:1.,cubic:false};
        collision::verify(&program,&input,&path,0.,b,c)?.ok_or_else(||"E_BINDING: actual analytic cap swept shell coverage absent".into())
    })?;
    let retained=held(&result,b,c)?;b.reserve(retained)?;Ok(result)
}

pub fn execute(program:&Value,inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    budget.charge(1,cancel)?;
    if program["schema"]!="asterion.mechanics/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_TYPE: actual owned mechanical integration program".into());}
    let baseline=budget.live_bytes;
    let result=(||->Result<Value>{match program["operation"].as_str(){
        Some("constrained-step")=>match integration::step_timed_window(program,inputs,budget,cancel)?{
            Some(result)=>Ok(result),None=>affine_impact::solve(program,inputs,budget,cancel)},
        Some("constrained-step-stage")=>if let Some(result)=integration::stage_timed_window(program,inputs,budget,cancel)?{
            Ok(result)
        }else if optional(inputs,"discoverContactImpact").is_some(){
            affine_impact::stage(program,inputs,budget,cancel)
        }else{
            let mut result=integration::stage(program,inputs,budget,cancel)?;
            // Ordinary and resumed no-event steps expose the same result
            // schema. Only a genuinely split path carries segment frames.
            if result["state"]=="completed"{
                result["solution"]["segmentFrames"]=Value::Null;
            }
            Ok(result)
        },
        Some("observe-original-finite-contact-bracket")=>affine_impact::observe_finite_bracket(program,inputs,budget,cancel),
        Some("observe-original-algebraic-coulomb-branches")=>affine_impact::observe_algebraic_coulomb_branches(program,inputs,budget,cancel),
        Some("periodic-cycle")=>cycle::solve(program,inputs,budget,cancel),
        Some("conserved-liquid-channel")=>fluid::animate(program,inputs,budget,cancel),
        Some("conserved-liquid-channel-stage")=>fluid::stage(program,inputs,budget,cancel),
        Some("build-immersed-rotor-conventional-keys")=>rotor_glb_keys::run(program,inputs,true,budget,cancel),
        Some("observe-immersed-rotor-conventional-keys")=>rotor_glb_keys::run(program,inputs,false,budget,cancel),
        Some("periodic-cycle-stage")=>cycle::stage(program,inputs,budget,cancel),
        Some("observe-spatial-events")=>spatial_events::observe(program,inputs,budget,cancel),
        Some("schedule-spatial-actions")=>spatial_events::schedule(program,inputs,budget,cancel),
        Some("observe-planar-static-contacts")=>artwork_contact::verify(program,inputs,budget,cancel),
        Some("observe-planar-force-window")=>force_window::observe(program,inputs,budget,cancel),
        Some("observe-planar-feedback-curve")=>force_window::observe_feedback(program,inputs,budget,cancel),
        Some("observe-path")=>{
            let count=inputs["previous"]["coordinates"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual retained observation path extent")?.len();
            let previous=vector(&inputs["previous"]["coordinates"],count,budget)?;let previous_velocity=vector(&inputs["previous"]["velocity"],count,budget)?;
            let current=vector(&inputs["current"]["coordinates"],count,budget)?;let current_velocity=vector(&inputs["current"]["velocity"],count,budget)?;
            Ok(json!({"observations":observation::step(program,inputs,&previous,&previous_velocity,&current,&current_velocity,budget,cancel)?}))
        },
        Some("expression-gradient")=>{
            let source=inputs["coordinates"].as_array().ok_or("E_TYPE: actual expression coordinates")?;budget.charge(source.len()as u64,cancel)?;
            let coordinates=vector(&inputs["coordinates"],source.len(),budget)?;
            let velocity=inputs.get("velocity").map(|v|vector(v,source.len(),budget)).transpose()?.unwrap_or_default();
            let time=inputs.get("time").map(real).transpose()?;
            let(value,gradient)=expression::gradient(&inputs["expression"],expression::State{coordinates:&coordinates,velocity:&velocity,time},program,budget,cancel)?;
            budget.reserve(bytes(gradient.len(),64)?.checked_add(4096).ok_or("E_LIMIT: actual derivative output")?)?;Ok(json!({"value":value,"gradient":gradient}))
        },
        _=>Err("E_UNSUPPORTED: owned mechanical numerical operation".into()),
    }})();
    // All operation-local typed workspaces are dead. Account for the retained
    // actual JSON result, preserving work and the peak reached by every trial.
    budget.live_bytes=baseline;
    if let Ok(value)=&result{let amount=held(value,budget,cancel)?;budget.reserve(amount)?;}result
}

#[cfg(test)]
mod future_reopened_shell_contract_fixtures{
    use super::*;
    #[test]
    fn actual_affine_reopened_boundary_is_admitted_and_cannot_cross_another_face(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<27);
        let start=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[0.25,0.25,1.],[1.,0.25,1.],[0.25,1.,1.]];
        let separated=start.map(|p|[1.+p[0],p[1],p[2]]);
        let a=verify_reopened_affine_shell(&start,&separated,&[[0,1,2],[3,4,5]],8,16,8,&mut b,&c).unwrap();
        assert_eq!(a["state"],"proved");
        assert_eq!(a["coverageComplete"],true);
        let mut crossed=start;
        for p in &mut crossed[3..]{p[2] = -1.;}
        let a=verify_reopened_affine_shell(&start,&crossed,&[[0,1,2],[3,4,5]],8,48,8,&mut b,&c).unwrap();
        assert_ne!(a["state"],"proved");
    }
}
