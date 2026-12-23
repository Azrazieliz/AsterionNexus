//! Future physical acceptance tests. Written during the code-only phase;
//! none of these scenes or computations has been executed in that phase.
use asterion_store::{native_geometry::{Bvh,Interval,Ray},owned_inference::Budget,owned_transport};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn fixture()->(Value,Value){
    let program=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","sceneInput":"scene","cameraInput":"camera","extentInput":"extent",
        "wavelengthsNm":[500.,600.],"quadratureWeightsNm":[0.5,0.5],"sensorResponse":[[1.,2.,3.],[1.,2.,3.]],
        "maximumExtent":[4,4],"samplesPerPixel":8,"maximumBounces":4,"rouletteStart":2,"leafTriangles":2,"rayEpsilonMeters":1e-7,
        "maximumTriangles":8,"maximumMaterials":4,"maximumMedia":4,"maximumPointLights":4,
        "maximumTextures":8,"maximumTextureValues":128,"maximumVolumeValues":128,"maximumMotionKeys":32,"maximumTrackingSteps":4096});
    let material=json!({"kind":"diffuse","albedo":[0.,0.],"refractiveIndex":[1.,1.],"extinctionCoefficient":[0.,0.],"emissionRadiance":[0.,0.],"roughness":0.,"twoSidedEmission":false,"interiorMedium":null,
        "fields":{"emissionRadiance":{"texture":0,"uvSet":0,"transform":[1.,0.,0.,0.,1.,0.],"combine":"replace"}}});
    let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.,0.],"media":[],"materials":[material],"pointLights":[],
        "textures":[{"width":2,"height":2,"channels":2,"encoding":"linear","filter":"bilinear","wrapU":"mirror","wrapV":"clamp","values":vec![2.;8]}],
        "triangles":[{"vertices":[[-10.,-10.,-1.],[10.,-10.,-1.],[0.,10.,-1.]],"uvSets":{"0":[[0.,0.],[1.,0.],[0.5,1.]]},"material":0,"object":7}]});
    let camera=json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],
        "focalLength":0.05,"sensorWidth":0.036,"sensorHeight":0.024,"focusDistance":1.,"apertureRadius":0.,"principalPoint":[0.5,0.5],
        "radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-12,"inverseDistortionIterations":16,"containingMedia":[]});
    (program,json!({"scene":scene,"camera":camera,"extent":[2,2],"seed":vec![53;32]}))
}
#[test]
fn later_spectral_texture_emission_preserves_independent_analytic_sensor_response(){
    let(p,input)=fixture();let original=input.clone();let result=owned_transport::execute(&p,&input,&mut Budget::new(1<<25,1<<28),&AtomicBool::new(false)).unwrap();
    assert_eq!(input,original);assert_eq!(result["radiance"]["values"],json!([2.,2.,2.,2.,4.,4.,4.,4.,6.,6.,6.,6.]));
    assert_eq!(result["varianceOfMean"]["values"],json!(vec![0.;12]));assert_eq!(result["transport"]["spectralTextures"],1);
    let mut invalid=input;invalid["scene"]["triangles"][0]["uvSets"]=json!({});
    assert!(owned_transport::execute(&p,&invalid,&mut Budget::new(1<<25,1<<28),&AtomicBool::new(false)).is_err());
}
#[test]
fn later_shutter_trajectory_remains_native_and_missing_time_coverage_is_rejected(){
    let(p,mut input)=fixture();input["camera"]["shutterSeconds"]=json!([0.,1.]);
    input["scene"]["triangles"][0]["motion"]=json!({"timeUnit":"s","interpolation":"linear","timesSeconds":[0.,1.],
        "vertices":[[[-10.,-10.,-1.],[10.,-10.,-1.],[0.,10.,-1.]],[[-10.,-10.,-2.],[10.,-10.,-2.],[0.,10.,-2.]]]});
    let original=input.clone();let result=owned_transport::execute(&p,&input,&mut Budget::new(1<<25,1<<28),&AtomicBool::new(false)).unwrap();
    assert_eq!(input,original);assert_eq!(result["radiance"]["values"],json!([2.,2.,2.,2.,4.,4.,4.,4.,6.,6.,6.,6.]));assert_eq!(result["transport"]["motionKeys"],2);
    input["camera"]["shutterSeconds"]=json!([-1.,1.]);assert!(owned_transport::execute(&p,&input,&mut Budget::new(1<<25,1<<28),&AtomicBool::new(false)).is_err());
}
#[test]
fn later_refit_preserves_exact_source_identity_and_rolls_back_rejected_geometry(){
    let c=AtomicBool::new(false);let mut budget=Budget::new(1<<24,1<<26);let source=[[[-1.,-1.,1.],[1.,-1.,1.],[0.,1.,1.]],[[-1.,-1.,2.],[1.,-1.,2.],[0.,1.,2.]]];
    let mut tree=Bvh::build(2,1,|i|Ok(source[i]),&mut budget,&c).unwrap();let ray=Ray{origin:[0.,0.,0.],direction:[0.,0.,1.]};
    tree.refit(|index|{let mut triangle=source[index];for point in &mut triangle{point[2]+=if index==0{3.}else{0.};}Ok(triangle)},&mut budget,&c).unwrap();
    let hit=tree.closest(ray,Interval::open(0.,10.),&[],&mut budget,&c).unwrap().unwrap();assert_eq!(hit.index,1);assert_eq!(hit.parameter,2.);
    assert!(tree.refit(|_|Ok([[0.;3];3]),&mut budget,&c).is_err());assert_eq!(tree.closest(ray,Interval::open(0.,10.),&[],&mut budget,&c).unwrap().unwrap().index,1);
}
#[test]
fn later_authenticated_stage_replay_preserves_exact_radiometric_moments_and_rejects_new_inputs(){
    let(mut program,mut input)=fixture();let c=AtomicBool::new(false);
    program["adaptive"]=json!({"pilotSamples":2,"minimumSamples":2,"maximumSamples":8,"absoluteError":0.01,"relativeError":0.01,"errorMultiplier":3.,"boundaryMinimumSamples":4});
    program["tileExtent"]=json!([1,1]);let reference=owned_transport::execute(&program,&input,&mut Budget::new(1<<26,1<<29),&c).unwrap();
    program["checkpointInput"]=json!("checkpoint");program["maximumSamplesPerStage"]=json!(3);
    let first=owned_transport::execute(&program,&input,&mut Budget::new(1<<26,1<<29),&c).unwrap();assert_eq!(first["transport"]["complete"],false);assert_eq!(first["transport"]["stagePaths"],3);
    let retained=first["checkpoint"].clone();input["checkpoint"]=retained.clone();let mut complete=None;
    // Future integration supplies this same retained value through an
    // authenticated task artifact. This numerical unit test covers identity,
    // moments and seed continuation, not the separate authority boundary.
    for _ in 0..16{let next=owned_transport::execute(&program,&input,&mut Budget::new(1<<26,1<<29),&c).unwrap();
        if next["transport"]["complete"]==true{complete=Some(next);break;}input["checkpoint"]=next["checkpoint"].clone();}
    let complete=complete.expect("actual bounded stages should finish this analytic scene");assert_eq!(complete["radiance"],reference["radiance"]);
    assert_eq!(complete["varianceOfMean"],reference["varianceOfMean"]);assert_eq!(complete["sampleCounts"],reference["sampleCounts"]);assert_eq!(complete["transport"]["pilotPaths"],8);
    input["checkpoint"]=retained;input["scene"]["textures"][0]["values"][0]=json!(3.);
    let error=owned_transport::execute(&program,&input,&mut Budget::new(1<<26,1<<29),&c).unwrap_err();assert!(error.to_string().contains("E_STALE"));
}
