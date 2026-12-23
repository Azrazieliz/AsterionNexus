//! Future source contracts. These tests are deliberately unexecuted during
//! the owner's strict code-only phase and confer no empirical acceptance.
use asterion_store::{owned_inference::Budget,owned_mechanics};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn policy()->Value{json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
    "maximumIterations":64,"residualTolerance":1e-11,"maximumExpressionNodes":4096,"maximumExpressionDepth":64,"warmStart":false,
    "forceSolve":{"maximumIterations":512,"residualTolerance":1e-10,"relaxation":0.5}})}
fn base()->Value{json!({"state":{"coordinates":[1.],"velocity":[0.],"multipliers":[]},"coordinateUnits":["m"],"time":0.,"dt":0.1,"damping":0.,
    "inverseMass":{"diagonal":[1.]},"forces":[0.],"stateScale":[1.,1.],"forceScale":[1.],"constraints":[],"trajectory":{"interpolation":"cubic-hermite"}})}
fn constant(v:f64)->Value{json!({"op":"constant","value":v})}
fn q()->Value{json!({"op":"coordinate","index":0})}
fn v()->Value{json!({"op":"velocity","index":0})}
fn product(a:Value,b:Value)->Value{json!({"op":"mul","args":[a,b]})}
fn run(program:&Value,input:&Value)->Value{owned_mechanics::execute(program,input,&mut Budget::new(1<<28,1<<30),&AtomicBool::new(false)).unwrap()}

#[test]
fn same_state_force_solves_the_implicit_spring_damper_equation(){
    let mut input=base();input["forceExpressions"]=json!([{"op":"add","args":[product(constant(-2.),q()),product(constant(-0.5),v()),{"op":"time"}]}]);
    let source=input.clone();let result=run(&policy(),&input);
    // Independent closed-form implicit Euler solution at the actual end time.
    let expected_velocity=(-0.2+0.01)/(1.+0.05+0.02);let expected_position=1.+0.1*expected_velocity;
    assert_eq!(result["converged"],true);assert_eq!(result["forceVerification"]["state"],"converged");
    assert!((result["state"]["velocity"][0].as_f64().unwrap()-expected_velocity).abs()<2e-10);
    assert!((result["state"]["coordinates"][0].as_f64().unwrap()-expected_position).abs()<2e-10);
    assert_eq!(result["forceVerification"]["time"],0.1);assert_eq!(input,source);
}

#[test]
fn coordinate_dependent_kinetic_metric_retains_its_inertial_force(){
    let mut input=base();input.as_object_mut().unwrap().remove("inverseMass");input["state"]["velocity"]=json!([0.2]);input["dt"]=json!(0.01);
    input["massMatrix"]=json!({"entries":[[{"op":"add","args":[constant(1.),product(q(),q())]}]]});
    let result=run(&policy(),&input);let position=result["state"]["coordinates"][0].as_f64().unwrap();let velocity=result["state"]["velocity"][0].as_f64().unwrap();
    // Euler–Lagrange for L=(1+q^2)v^2/2 gives M*a + q*v^2 = F.
    let independent=(1.+position*position)*(velocity-0.2)/0.01+position*velocity*velocity;
    assert_eq!(result["converged"],true);assert!(independent.abs()<2e-10);
    assert!((velocity-0.2).abs()>1e-6);assert_eq!(result["forceVerification"]["integrationTruncationErrorBounded"],false);
}

#[test]
fn expression_gradient_reads_actual_time_and_velocity_without_freezing_them(){
    let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"expression-gradient","maximumExpressionNodes":256,"maximumExpressionDepth":32});
    let input=json!({"coordinates":[2.],"velocity":[3.],"time":0.5,"expression":{"op":"mul","args":[q(),v(),{"op":"time"}]}});
    let result=run(&program,&input);assert_eq!(result,json!({"value":3.,"gradient":[1.5]}));
}

#[test]
fn squared_angle_functions_preserve_the_smooth_zero_value_and_derivative(){
    let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"expression-gradient","maximumExpressionNodes":256,"maximumExpressionDepth":32});
    for(operator,expected_derivative)in[("sinc-sqrt",-1./6.),("cos-sqrt",-0.5)]{
        let input=json!({"coordinates":[0.],"expression":{"op":operator,"args":[q()]}});
        let result=run(&program,&input);assert_eq!(result["value"],1.);assert_eq!(result["gradient"][0],expected_derivative);
        let mut invalid=input;invalid["coordinates"]=json!([-1.]);
        assert!(owned_mechanics::execute(&program,&invalid,&mut Budget::new(1<<28,1<<30),&AtomicBool::new(false)).is_err());
    }
    let small=json!({"coordinates":[0.0001],"expression":{"op":"sinc-sqrt","args":[q()]}});
    let result=run(&program,&small);
    // Independent terms of the defining entire series at an exact source
    // scalar; the tolerance is a future numerical test, not a proof claim.
    let s=0.0001;let value=1.-s/6.+s*s/120.-s*s*s/5040.;let derivative=-1./6.+s/60.-s*s/1680.;
    assert!((result["value"].as_f64().unwrap()-value).abs()<2e-15);
    assert!((result["gradient"][0].as_f64().unwrap()-derivative).abs()<2e-15);
}

fn certify(program:&mut Value){program["continuous"]=json!({"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1./4096.,"scaledTolerance":0.});}
fn hard_nonnegative()->Value{json!({"id":"actual-nonnegative-coordinate","kind":"nonnegative","compliance":0.,"residualScale":1.,"expression":q()})}

#[test]
fn cubic_between_sample_violation_is_not_hidden_by_valid_endpoints(){
    let mut program=policy();certify(&mut program);let mut input=base();input["dt"]=json!(1.);input["state"]["velocity"]=json!([-8.]);input["forces"]=json!([8.]);input["constraints"]=json!([hard_nonnegative()]);
    let result=run(&program,&input);assert_eq!(result["state"]["coordinates"],json!([1.]));assert_eq!(result["state"]["velocity"],json!([0.]));
    assert_eq!(result["forceVerification"]["state"],"converged");assert_eq!(result["continuousVerification"]["state"],"violating");assert_eq!(result["converged"],false);
    let proof=&result["continuousVerification"]["constraints"][0];assert_eq!(proof["expression"],q());assert_eq!(proof["coverageComplete"],true);
    let mut end=0.;for interval in proof["intervals"].as_array().unwrap(){let bounds=interval["parameter"].as_array().unwrap();assert_eq!(bounds[0].as_f64().unwrap(),end);end=bounds[1].as_f64().unwrap();}assert_eq!(end,1.);
}

#[test]
fn constant_safe_path_is_proved_without_claiming_unbound_surface_coverage(){
    let mut program=policy();certify(&mut program);let mut input=base();input["constraints"]=json!([hard_nonnegative()]);
    let result=run(&program,&input);assert_eq!(result["converged"],true);assert_eq!(result["continuousVerification"]["state"],"proved");
    assert_eq!(result["continuousVerification"]["geometryCoverage"],"requires-independent-complete-surface-and-contact-set-binding");
    assert!(owned_mechanics::execute(&program,&input,&mut Budget::new(1<<28,1<<30),&AtomicBool::new(true)).is_err());
    assert!(owned_mechanics::execute(&program,&input,&mut Budget::new(128,1<<30),&AtomicBool::new(false)).is_err());
}

#[test]
fn exhausted_continuous_partition_retains_unknown_instead_of_accepting(){
    let mut program=policy();certify(&mut program);program["continuous"]["maximumIntervals"]=json!(1);let mut input=base();input["dt"]=json!(1.);input["state"]["velocity"]=json!([-8.]);input["forces"]=json!([8.]);input["constraints"]=json!([hard_nonnegative()]);
    let result=run(&program,&input);assert_eq!(result["continuousVerification"]["state"],"unresolved");assert_eq!(result["converged"],false);
    assert_eq!(result["continuousVerification"]["constraints"][0]["coverageComplete"],true);
}

fn contact_input(coefficient:f64,horizontal_force:f64)->Value{
    let coordinate=|index|json!({"op":"coordinate","index":index});
    let displacement=json!([coordinate(0),coordinate(1),coordinate(2)]);
    // t0 × t1 = n: x cross -z is +y. All identities and source
    // equations remain in the contact record consumed by the numerical path.
    let tangents=json!([[constant(1.),constant(0.),constant(0.)],[constant(0.),constant(0.),constant(-1.)]]);
    let normal=json!([constant(0.),constant(1.),constant(0.)]);
    let dot=|basis:&Value|json!({"op":"add","args":(0..3).map(|axis|product(basis[axis].clone(),displacement[axis].clone())).collect::<Vec<_>>()});
    let constraint=json!({"id":"actual-plane-contact","kind":"nonnegative","compliance":0.,"residualScale":1.,"continuousTolerance":0.,"unit":"m",
        "expression":{"op":"add","args":[dot(&normal),constant(0.)]},
        "friction":{"basis":"orthonormal-material-displacement","unit":"m","frame":"world","basisVectors":tangents,
            "normalVector":normal,"relativeDisplacement":displacement,"normalOffset":constant(0.),
            "expressions":[dot(&tangents[0]),dot(&tangents[1])],"coefficient":coefficient,"compliance":0.,"residualScale":1.,"multiplierScale":1.}});
    json!({"state":{"coordinates":[0.,0.,0.],"velocity":[0.,0.,0.],"multipliers":[]},"coordinateUnits":["m","m","m"],"time":0.,"dt":0.1,"damping":0.,
        "inverseMass":{"diagonal":[1.,1.,1.]},"forces":[horizontal_force,-10.,0.],"stateScale":[1.,1.,1.,1.,1.,1.],"forceScale":[1.,1.,1.],"constraints":[constraint]})
}
fn friction_policy()->Value{let mut result=policy();result["frictionSolve"]=json!({"pivotTolerance":1e-14,"maximumIterations":256,"multiplierTolerance":1e-13,"basisTolerance":1e-13});result}

#[test]
fn material_contact_sticks_only_inside_its_actual_coulomb_disk(){
    let input=contact_input(0.5,1.);let result=run(&friction_policy(),&input);
    assert_eq!(result["converged"],true);assert!(result["state"]["coordinates"][0].as_f64().unwrap().abs()<1e-11);
    assert!((result["state"]["multipliers"][0].as_f64().unwrap()-0.1).abs()<1e-11);
    assert!((result["state"]["frictionMultipliers"][0][0].as_f64().unwrap()+0.01).abs()<1e-11);
    assert_eq!(result["residuals"][0]["friction"]["basisResidual"],0.);
    let slip=run(&friction_policy(),&contact_input(0.,1.));assert_eq!(slip["converged"],true);
    assert!((slip["state"]["coordinates"][0].as_f64().unwrap()-0.01).abs()<1e-11);
    let limited=run(&friction_policy(),&contact_input(0.5,20.));assert_eq!(limited["converged"],true);
    assert!((limited["state"]["coordinates"][0].as_f64().unwrap()-0.15).abs()<1e-10);
    assert!((limited["state"]["frictionMultipliers"][0][0].as_f64().unwrap()+0.05).abs()<1e-10);
}

#[test]
fn contact_basis_and_expression_binding_cannot_be_asserted_by_a_label(){
    let mut input=contact_input(0.5,1.);input["constraints"][0]["friction"]["basisVectors"][0][0]=constant(2.);
    assert!(owned_mechanics::execute(&friction_policy(),&input,&mut Budget::new(1<<28,1<<30),&AtomicBool::new(false)).is_err());
    let mut input=contact_input(0.5,1.);input["constraints"][0]["friction"]["expressions"][0]=constant(0.);
    assert!(owned_mechanics::execute(&friction_policy(),&input,&mut Budget::new(1<<28,1<<30),&AtomicBool::new(false)).is_err());
    let mut program=friction_policy();program["collision"]=json!({});
    assert!(owned_mechanics::execute(&program,&contact_input(0.5,1.),&mut Budget::new(1<<28,1<<30),&AtomicBool::new(false)).is_err());
}

fn solid_geometry(displacement:f64)->Value{
    let positions=[[0.,0.,0.],[4.,0.,0.],[0.,4.,0.],[0.,0.,4.],
        [0.5+displacement,0.5,0.5],[1.+displacement,0.5,0.5],[0.5+displacement,1.,0.5],[0.5+displacement,0.5,1.]];
    let vertices=positions.iter().enumerate().map(|(index,position)|json!({"id":{"component":if index<4{"outer"}else{"other"},"vertex":index%4},
        "source":{"component":if index<4{"outer"}else{"other"},"vertex":index%4},"position":position.iter().map(|value|constant(*value)).collect::<Vec<_>>()})).collect::<Vec<_>>();
    let faces=[[0usize,2,1],[0,1,3],[0,3,2],[1,2,3]];
    let triangles=(0..2).flat_map(|component|faces.iter().enumerate().map(move |(face,indices)|json!({"id":{"component":if component==0{"outer"}else{"other"},"triangle":face},
        "source":{"component":if component==0{"outer"}else{"other"},"triangle":face},"vertices":indices.map(|index|index+4*component),"thickness":0.}))).collect::<Vec<_>>();
    json!({"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world","vertices":vertices,"triangles":triangles,
        "surfacePhysics":{"outer":{"domain":"solid","solidRule":"nonzero","thickness":0.},"other":{"domain":"solid","solidRule":"nonzero","thickness":0.}}})
}
fn solid_policy()->Value{let mut result=policy();certify(&mut result);result["collision"]=json!({"maximumVertices":1024,"maximumTriangles":1024,"leafTriangles":2,
    "maximumPairs":4096,"maximumCoverageCells":4096,"maximumIntervals":256,"maximumDepth":16,"minimumParameterWidth":1./4096.,
    "maximumContainmentTests":64,"containmentDirections":[[1.,2.,3.],[3.,5.,7.],[-5.,3.,1.]]});result}

#[test]
fn initially_nested_solids_are_rejected_even_when_their_boundaries_do_not_meet(){
    let mut input=base();input["collisionGeometry"]=solid_geometry(0.);let result=run(&solid_policy(),&input);
    assert_eq!(result["continuousVerification"]["geometry"]["solids"]["state"],"interpenetrating");assert_eq!(result["converged"],false);
    let containment=result["continuousVerification"]["geometry"]["solids"]["containment"].as_array().unwrap();
    assert!(containment.iter().any(|row|row["source"]=="other"&&row["target"]=="outer"&&row["state"]=="inside"));
}

#[test]
fn solid_topology_and_initial_outside_classification_are_actual_source_checks(){
    let mut input=base();input["collisionGeometry"]=solid_geometry(10.);let result=run(&solid_policy(),&input);
    assert_eq!(result["continuousVerification"]["geometry"]["solids"]["state"],"proved-initially-outside");
    input["collisionGeometry"]["triangles"].as_array_mut().unwrap().remove(0);let result=run(&solid_policy(),&input);
    assert_eq!(result["continuousVerification"]["geometry"]["solids"]["state"],"invalid-topology");assert_eq!(result["converged"],false);
}

#[test]
fn material_frame_invariants_cover_the_retained_interval_separately_from_force_closure(){
    let mut program=friction_policy();certify(&mut program);let mut input=contact_input(0.5,0.);input["forces"]=json!([0.,0.,0.]);input["trajectory"]=json!({"interpolation":"cubic-hermite"});
    let result=run(&program,&input);let frames=&result["continuousVerification"]["frictionFrames"];
    assert_eq!(frames["state"],"proved");assert_eq!(frames["proof"]["constraints"].as_array().unwrap().len(),7);
    assert_eq!(frames["continuousFrictionForceBalance"],"not-established-by-frame-proof");
}
