//! Future actual inverse-transport counterexamples. Source only in the current
//! phase. These arithmetic scenes do not establish acquired realistic quality.
use asterion_store::{owned_inference::Budget,owned_inverse_transport,owned_codec};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn camera()->Value{json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],
    "focalLength":0.05,"sensorWidth":0.036,"sensorHeight":0.024,"focusDistance":1.,"apertureRadius":0.,"principalPoint":[0.5,0.5],
    "radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-12,"inverseDistortionIterations":16,"containingMedia":[]})}
fn fixture()->(Value,Value){
    let transport=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","sceneInput":"scene","cameraInput":"camera","extentInput":"extent",
        "wavelengthsNm":[550.],"quadratureWeightsNm":[1.],"sensorResponse":[[1.,1.,1.]],"maximumExtent":[2,2],"samplesPerPixel":4,
        "maximumBounces":4,"rouletteStart":2,"leafTriangles":2,"rayEpsilonMeters":1e-7,"maximumTriangles":8,"maximumMaterials":4,"maximumMedia":4,"maximumPointLights":4,
        "maximumTextures":8,"maximumTextureValues":128,"maximumVolumeValues":128,"maximumMotionKeys":32,"maximumTrackingSteps":64,
        "checkpointInput":"forwardCheckpoint","maximumSamplesPerStage":2,"tileExtent":[1,1]});
    let calibration=json!({"schema":"asterion.radiometric-calibration/1","id":"authored-independent-sensor-law","evidence":["future-authored-physical-calibration"],
        "wavelengthsNm":[550.],"quadratureWeightsNm":[1.],"sensorResponse":[[1.,1.,1.]],"encoding":"linear","sensorToLinear":[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],
        "blackOffset":[0.,0.,0.],"readNoiseVariance":[0.0001,0.0001,0.0001],"shotNoiseCoefficient":[0.,0.,0.],"minimumVariance":1e-12,"clippedLow":0.,"clippedHigh":1.});
    let policy=json!({"maximumHypotheses":4,"maximumParameters":4,"maximumDirections":8,"maximumRounds":40,"maximumEvaluations":128,"maximumStageSteps":4,
        "initialStep":0.25,"minimumStep":0.00001,"contraction":0.5,"minimumImprovement":1e-12,"huberDelta":2.,"maximumFitRms":0.01,"maximumHeldOutRms":0.01,
        "equivalenceLoss":1e-6,"maximumMonteCarloVarianceRatio":0.1,"maximumTargets":16,"maximumConstraints":8,"maximumConstraintTerms":32,"maximumPathBytes":128,
        "maximumViews":4,"maximumMeasurements":128,"maximumObservationPixels":4,"minimumViewMeasurements":3});
    let native=json!({"scene":{"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.2],"media":[],"materials":[],"triangles":[],"pointLights":[]},
        "cameras":[camera(),camera()],"exposures":[1.,1.],"unobserved":["This authored calibration observes only constant environment radiance."]});
    let hypothesis=json!({"native":native,"parameters":[{"id":"environment-energy","value":0.2,"lower":0.,"upper":1.,
        "targets":[{"path":"/scene/environmentRadiance/0","scale":1.,"offset":0.}]}],"directions":[],"constraints":[]});
    let observations=json!([{"sourceSha256":"1".repeat(64),"partition":"fit","calibrationId":"authored-independent-sensor-law","sourceBound":true,"resampled":false,
        "pixels":{"shape":[1,3,1,1],"values":[0.2,0.2,0.2]},"mask":[true]},
        {"sourceSha256":"2".repeat(64),"partition":"held-out","calibrationId":"authored-independent-sensor-law","sourceBound":true,"resampled":false,
            "pixels":{"shape":[1,3,1,1],"values":[0.2,0.2,0.2]},"mask":[true]}]);
    (json!({"schema":"asterion.inverse-transport/1","numericPolicy":"strict-reference-v1","transport":transport,"policy":policy,"calibration":calibration}),
     json!({"hypotheses":[hypothesis],"observations":observations,"protectedPaths":["/cameras/0","/cameras/1","/exposures/0","/exposures/1"],"seed":vec![59;32],"state":null}))
}
fn complete(program:&Value,input:&Value)->Value{
    let mut actual=input.clone();let cancel=AtomicBool::new(false);
    for _ in 0..4096{let result=owned_inverse_transport::execute(program,&actual,&mut Budget::new(1<<27,1<<30),&cancel).unwrap();
        if result["complete"]==true{return result;}actual["state"]=result["state"].clone();}
    panic!("the authored bounded scalar calibration did not terminate")
}

#[test]
fn later_actual_original_residuals_fit_physical_energy_and_preserve_sources(){
    let(program,input)=fixture();let original=input.clone();let result=complete(&program,&input);
    assert_eq!(input,original);let selected=&result["result"]["alternatives"][0];
    let energy=selected["native"]["scene"]["environmentRadiance"][0].as_f64().unwrap();
    assert!((energy-0.6).abs()<0.0001);assert_eq!(selected["conditionalResidualChecksPassed"],true);
    assert_eq!(selected["native"]["cameras"],input["hypotheses"][0]["native"]["cameras"]);
    assert_eq!(selected["fit"]["measurements"],3);assert_eq!(selected["heldOut"]["measurements"],3);
    assert_eq!(result["result"]["estimatedStateIsCanonicalFact"],false);
}
#[test]
fn later_changed_held_out_original_cannot_select_or_adjust_a_fit(){
    let(program,input)=fixture();let first=complete(&program,&input);let mut changed=input;
    changed["observations"][1]["pixels"]["values"]=json!([0.8,0.8,0.8]);let second=complete(&program,&changed);
    assert_eq!(first["result"]["alternatives"][0]["values"],second["result"]["alternatives"][0]["values"]);
    assert_eq!(first["result"]["alternatives"][0]["fit"],second["result"]["alternatives"][0]["fit"]);
    assert_eq!(second["result"]["alternatives"][0]["conditionalResidualChecksPassed"],false);
}
#[test]
fn later_partial_render_and_fit_resume_preserve_literal_result(){
    let(mut program,input)=fixture();let small=complete(&program,&input);program["policy"]["maximumStageSteps"]=json!(64);
    program["transport"]["maximumSamplesPerStage"]=json!(8);let large=complete(&program,&input);
    assert_eq!(small["result"],large["result"]);
}
#[test]
fn later_duplicate_changed_and_resampled_evidence_cannot_be_reused(){
    let(program,input)=fixture();let mut duplicated=input.clone();duplicated["observations"][1]["sourceSha256"]=duplicated["observations"][0]["sourceSha256"].clone();
    assert!(owned_inverse_transport::execute(&program,&duplicated,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(false)).unwrap_err().to_string().contains("E_EVIDENCE"));
    let first=owned_inverse_transport::execute(&program,&input,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(false)).unwrap();
    let mut changed=input.clone();changed["state"]=first["state"].clone();changed["observations"][0]["pixels"]["values"][0]=json!(0.3);
    assert!(owned_inverse_transport::execute(&program,&changed,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(false)).unwrap_err().to_string().contains("E_STALE"));
    changed=input;changed["observations"][0]["resampled"]=json!(true);
    assert!(owned_inverse_transport::execute(&program,&changed,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(false)).is_err());
}
#[test]
fn later_measured_camera_and_energy_constraints_are_operational(){
    let(program,mut input)=fixture();let mut camera_parameter=input["hypotheses"][0]["parameters"][0].clone();camera_parameter["id"]=json!("illegal-measured-camera-edit");
    camera_parameter["value"]=json!(0.05);camera_parameter["lower"]=json!(0.01);camera_parameter["targets"][0]["path"]=json!("/cameras/1/focalLength");
    input["hypotheses"][0]["parameters"].as_array_mut().unwrap().push(camera_parameter);
    assert!(owned_inverse_transport::execute(&program,&input,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(false)).unwrap_err().to_string().contains("E_PERMISSION"));
    let(program,mut constrained)=fixture();constrained["hypotheses"][0]["constraints"]=json!([{"kind":"linear","constant":0.,"terms":[{"parameter":0,"coefficient":1.}],
        "relation":"le","target":0.3,"tolerance":0.}]);
    let result=complete(&program,&constrained);assert!(result["result"]["alternatives"][0]["values"][0].as_f64().unwrap()<=0.3);
    assert_eq!(result["result"]["conditionalResidualChecksPassed"],false);
}
#[test]
fn later_indistinguishable_native_alternatives_are_retained_without_false_precision(){
    let(program,mut input)=fixture();let mut other=input["hypotheses"][0].clone();other["native"]["unobserved"]=json!(["A different unobserved background continuation."]);
    input["hypotheses"].as_array_mut().unwrap().push(other);let result=complete(&program,&input);
    let alternatives=result["result"]["alternatives"].as_array().unwrap();assert_eq!(alternatives.len(),2);
    assert!(alternatives.iter().all(|v|v["indistinguishableUnderDeclaredLoss"]==true));assert_ne!(alternatives[0]["native"]["unobserved"],alternatives[1]["native"]["unobserved"]);
}
#[test]
fn later_cancellation_budget_and_calibration_key_conflicts_are_explicit(){
    let(program,input)=fixture();assert!(owned_inverse_transport::execute(&program,&input,&mut Budget::new(1<<27,1<<30),&AtomicBool::new(true)).is_err());
    assert!(owned_inverse_transport::execute(&program,&input,&mut Budget::new(1<<27,1),&AtomicBool::new(false)).is_err());
    let codec=json!({"schema":"asterion.codec/1","format":"json","maximumBytes":4096});
    let duplicate=json!({"bytes":{"nativeBytes":b"{\"views\":[],\"views\":[1]}".to_vec()}});
    assert!(owned_codec::decode(&codec,&duplicate,&mut Budget::new(1<<20,1<<20),&AtomicBool::new(false)).unwrap_err().to_string().contains("duplicate"));
}
