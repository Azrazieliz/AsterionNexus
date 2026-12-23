use asterion_store::{owned_inference::{self,Budget,ParameterSource,Tensor},Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

struct Parameters(BTreeMap<String,Tensor>);
impl ParameterSource for Parameters {
    fn load(&self,name:&str,_descriptor:&Value,_budget:&mut Budget,_cancel:&AtomicBool)->Result<Tensor>{
        self.0.get(name).cloned().ok_or_else(||"E_UNAVAILABLE: essential parameter".into())
    }
}
fn tensor(shape:&[usize],values:&[f32])->Tensor{Tensor::new(shape.to_vec(),values.to_vec()).unwrap()}

#[test]
fn owned_graph_needs_actual_weights_and_preserves_input_state(){
    let program=json!({"version":1,"origin":"asterion-developed","inputs":{"x":{"shape":[1,2]}},
        "parameters":{"weight":{"shape":[1,2]}},"nodes":[{"id":"y","op":"linear","inputs":["x","weight"],"shape":[1,1],"attrs":{}}],"outputs":{"answer":"y"}});
    let inputs=BTreeMap::from([("x".into(),tensor(&[1,2],&[3.,5.]))]);
    let missing=Parameters(BTreeMap::new());let cancel=AtomicBool::new(false);
    assert!(owned_inference::execute(&program,&inputs,&missing,&mut Budget::new(1024,100),&cancel).is_err());
    let weights=Parameters(BTreeMap::from([("weight".into(),tensor(&[1,2],&[2.,-1.]))]));
    let output=owned_inference::execute(&program,&inputs,&weights,&mut Budget::new(1024,100),&cancel).unwrap();
    assert_eq!(output["answer"].values,vec![1.]);assert_eq!(inputs["x"].values,vec![3.,5.]);
}

#[test]
fn masked_attention_does_not_consume_occluded_values(){
    let program=json!({"version":1,"origin":"asterion-developed","inputs":{"q":{"shape":[1,1,2]},"k":{"shape":[1,2,2]},"v":{"shape":[1,2,2]},"mask":{"shape":[1,1,1,2]}},"parameters":{},
        "nodes":[{"id":"y","op":"attention","inputs":["q","k","v","mask"],"shape":[1,1,2],"attrs":{"heads":1,"causal":false}}],"outputs":{"answer":"y"}});
    let inputs=BTreeMap::from([("q".into(),tensor(&[1,1,2],&[1.,0.])),("k".into(),tensor(&[1,2,2],&[1.,0.,99.,0.])),
        ("v".into(),tensor(&[1,2,2],&[2.,3.,1000.,2000.])),("mask".into(),tensor(&[1,1,1,2],&[1.,0.]))]);
    let output=owned_inference::execute(&program,&inputs,&Parameters(BTreeMap::new()),&mut Budget::new(4096,1000),&AtomicBool::new(false)).unwrap();
    assert_eq!(output["answer"].values,vec![2.,3.]);
}

#[test]
fn reference_flow_executes_field_and_reports_actual_exhaustion(){
    let cancel=AtomicBool::new(false);let initial=tensor(&[1],&[-0.2]);
    let actual=owned_inference::integrate(initial.clone(),4,&mut Budget::new(4096,100),&cancel,|x,_,_|Tensor::new(x.shape.clone(),vec![1.])).unwrap();
    assert!((actual.values[0]-0.8).abs()<1e-6);
    assert!(owned_inference::integrate(initial,4,&mut Budget::new(4096,1),&cancel,|x,_,_|Tensor::new(x.shape.clone(),vec![1.])).is_err());
}

#[test]
fn nonfinite_or_empty_native_tensors_are_rejected(){
    assert!(Tensor::new(vec![1],vec![f32::NAN]).is_err());
    assert!(Tensor::new(vec![0],vec![]).is_err());
}

#[test]
fn native_flac_preserves_declared_quantized_samples_and_clock(){
    use asterion_store::owned_codec;
    let values=(0..257usize).flat_map(|channel|{
        // Distinct exact PCM values exercise signed endpoints, prediction,
        // an incomplete terminal block, and both channel directions.
        let value=((channel as i32*101)%65536)-32768;
        [value as f64/32768.,-(value as f64)/32768.]
    }).collect::<Vec<_>>();
    let program=json!({"schema":"asterion.codec/1","format":"flac","input":"media","layout":"TC",
        "sampleRate":44100,"bitDepth":16,"blockSize":128,"predictorOrder":8});
    let cancel=AtomicBool::new(false);
    let encoded=owned_codec::encode(&program,&json!({"media":{"shape":[257,2],"values":values}}),
        &mut Budget::new(1<<24,1<<28),&cancel).unwrap();
    assert_eq!(encoded["mime"],"audio/flac");
    assert!(encoded["bytes"]["nativeBytes"].is_array());
    let decoded=owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"audio","input":"media",
        "maximumFrames":257,"maximumChannels":2,"maximumPacketFrames":128}),
        &json!({"bytes":encoded["bytes"],"track":null}),&mut Budget::new(1<<24,1<<28),&cancel).unwrap();
    assert_eq!(decoded["audio"]["shape"],json!([1,2,257]));
    assert_eq!(decoded["sampleRate"],44100);
    assert_eq!(decoded["native"]["checksumVerified"],true);
    for frame in 0..257{for channel in 0..2{
        let quantized=(values[frame*2+channel]*32768.).clamp(-32768.,32767.);
        assert_eq!(decoded["audio"]["values"][channel*257+frame].as_f64().unwrap(),quantized/32768.);
    }}
}

#[test]
fn compressed_audio_cannot_silently_truncate_to_a_smaller_admission(){
    use asterion_store::owned_codec;
    let cancel=AtomicBool::new(false);
    let program=json!({"schema":"asterion.codec/1","format":"wav","input":"media","layout":"NCT",
        "sampleRate":48000,"bitDepth":24});
    let encoded=owned_codec::encode(&program,&json!({"media":{"shape":[1,1,33],"values":vec![0.125;33]}}),
        &mut Budget::new(1<<20,1<<20),&cancel).unwrap();
    let result=owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"audio","input":"media",
        "maximumFrames":32,"maximumChannels":1,"maximumPacketFrames":65536}),
        &json!({"bytes":encoded["bytes"],"track":null}),&mut Budget::new(1<<24,1<<24),&cancel);
    assert!(result.is_err());
    assert!(owned_codec::encode(&program,&json!({"media":{"shape":[1,1,1],"values":[0.]} }),
        &mut Budget::new(1<<20,1<<20),&AtomicBool::new(true)).is_err());
}

#[test]
fn fractional_waveguide_solves_actual_instantaneous_network_and_retains_state(){
    use asterion_store::owned_signal;
    let frames=json!([
        {"sample":0,"areas":[1.,1.4],"retention":[0.995,0.996],"reflection":[0.4,-0.5],
            "frequency":120.,"gain":0.01,"harmonics":[1.,0.4,0.1],"spectralExponent":1.,"noiseGain":0.,"noiseIndex":1},
        {"sample":63,"areas":[1.2,1.3],"retention":[0.995,0.996],"reflection":[0.4,-0.5],
            "frequency":140.,"gain":0.01,"harmonics":[1.,0.4,0.1],"spectralExponent":1.,"noiseGain":0.,"noiseIndex":1}
    ]);
    let output=owned_signal::execute(&json!({"schema":"asterion.signal/1","numericPolicy":"strict-reference-v1",
        "operation":"waveguide","solveTolerance":1e-12}),
        &json!({"sampleRate":48000,"samples":64,"delaysSamples":[0.6,1.25],"frames":frames,
            "noise":{"shape":[1,1,64],"values":vec![0.;64]},"state":null}),
        &mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap();
    let values=output["signal"]["values"].as_array().unwrap();
    assert_eq!(values.len(),64);
    assert!(values.iter().all(|sample|sample.as_f64().unwrap().is_finite()));
    assert!(values.iter().any(|sample|sample.as_f64().unwrap()!=0.));
    assert_eq!(output["measurement"]["instantaneousConstraintsSolved"],true);
    assert_eq!(output["state"]["buffers"].as_array().unwrap().len(),4);
}

#[test]
fn owned_constraint_tape_differentiates_the_actual_equation(){
    let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"expression-gradient",
        "maximumExpressionNodes":128,"maximumExpressionDepth":32});
    let input=json!({"coordinates":[3.,4.],"expression":{"op":"add","args":[
        {"op":"mul","args":[{"op":"coordinate","index":0},{"op":"coordinate","index":0}]},
        {"op":"mul","args":[{"op":"coordinate","index":1},{"op":"coordinate","index":1}]}]}});
    let original=input.clone();
    let result=asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(1<<20,1<<20),&AtomicBool::new(false)).unwrap();
    assert_eq!(result["value"],25.);assert_eq!(result["gradient"],json!([6.,8.]));assert_eq!(input,original);
    assert!(asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(32,1<<20),&AtomicBool::new(false)).is_err());
}

#[test]
fn nonlinear_cycle_solves_the_actual_forced_compliant_fixed_point(){
    let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
        "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
        "shooting":{"maximumIterations":16,"maximumLineSearch":16,"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-12}});
    let step=json!({"dt":0.1,"damping":1.,"inverseMass":{"diagonal":[1.]},"forces":[1.],"coordinateUnits":["m"],
        "constraints":[{"id":"actual-restoring-law","kind":"equal","compliance":1.,"residualScale":1.,"expression":{"op":"coordinate","index":0}}]});
    let input=json!({"initial":{"coordinates":[0.],"velocity":[0.]},"stateScale":[1.,1.],"fixed":[],"steps":vec![step;10]});
    let result=asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(1<<26,1<<28),&AtomicBool::new(false)).unwrap();
    assert_eq!(result["converged"],true);assert_eq!(result["endpointBlending"],false);
    assert!((result["initial"]["coordinates"][0].as_f64().unwrap()-1.).abs()<1e-5);
    assert!(result["maximumScaledClosureResidual"].as_f64().unwrap()<=1e-8);
    assert_eq!(result["frames"].as_array().unwrap().len(),10);
}


#[test]
fn periodic_shooting_frontier_reopens_each_iteration_and_replays_its_actual_seam(){
    let mut program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
        "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
        "shooting":{"maximumIterations":16,"maximumLineSearch":16,"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-12}});
    let step=json!({"dt":0.1,"damping":1.,"inverseMass":{"diagonal":[1.]},"forces":[1.],"coordinateUnits":["m"],
        "constraints":[{"id":"actual-restoring-law","kind":"equal","compliance":1.,"residualScale":1.,"expression":{"op":"coordinate","index":0}}]});
    let mut input=json!({"initial":{"coordinates":[0.],"velocity":[0.]},"stateScale":[1.,1.],"fixed":[],"steps":vec![step;10]});
    let c=AtomicBool::new(false);
    let ordinary=asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(1<<26,1<<28),&c).unwrap();
    program["operation"]=json!("periodic-cycle-stage");
    input["frontier"]=serde_json::Value::Null;
    let mut iterations=0;let mut intervals=0;
    for _ in 0..27{
        let result=asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(1<<26,1<<28),&c).unwrap();
        if result["state"]=="completed"{
            assert!(iterations>=2);assert_eq!(intervals,10);assert_eq!(result["solution"],ordinary);
            assert!(result["frontier"].is_null());return;
        }
        assert_eq!(result["state"],"yielded");assert!(result["solution"].is_null());
        if result["frontier"]["replay"].is_null(){iterations+=1;}else{
            intervals+=1;
            assert_eq!(result["frontier"]["replay"]["frames"].as_array().unwrap().len(),intervals);
            assert_eq!(result["frontier"]["replay"]["frames"][intervals-1]["step"],intervals-1);
        }
        assert_eq!(result["frontier"]["trace"].as_array().unwrap().len(),iterations);
        input["frontier"]=serde_json::from_slice(&serde_json::to_vec(&result["frontier"]).unwrap()).unwrap();
    }
    panic!("an enrolled finite Newton iteration/replay sequence did not finish");
}

#[test]
fn periodic_gauge_cannot_hide_actual_position_drift(){
    let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
        "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
        "shooting":{"maximumIterations":16,"maximumLineSearch":16,"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-12}});
    let step=json!({"dt":0.1,"damping":1.,"inverseMass":{"diagonal":[1.]},"forces":[1.],"coordinateUnits":["m"],"constraints":[]});
    let input=json!({"initial":{"coordinates":[0.],"velocity":[0.]},"stateScale":[1.,1.],"fixed":[{"index":0,"value":0.}],"steps":vec![step;10]});
    let result=asterion_store::owned_mechanics::execute(&program,&input,&mut Budget::new(1<<26,1<<28),&AtomicBool::new(false)).unwrap();
    assert_eq!(result["converged"],false);
    assert!(result["maximumScaledClosureResidual"].as_f64().unwrap()>1e-3);
    assert!(result["maximumScaledShootingResidual"].as_f64().unwrap()<1e-8);
}

#[test]
fn spectral_transport_retains_actual_radiance_and_is_seed_reproducible(){
    let program=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","sceneInput":"scene","cameraInput":"camera","extentInput":"extent",
        "wavelengthsNm":[500.,600.],"quadratureWeightsNm":[0.5,0.5],"sensorResponse":[[1.,1.,1.],[1.,1.,1.]],
        "maximumExtent":[2,2],"samplesPerPixel":4,"maximumBounces":4,"rouletteStart":2,"leafTriangles":4,"rayEpsilonMeters":1e-7,
        "maximumTriangles":8,"maximumMaterials":2,"maximumMedia":2,"maximumPointLights":2});
    let material=json!({"kind":"diffuse","albedo":[0.,0.],"refractiveIndex":[1.,1.],"extinctionCoefficient":[0.,0.],"emissionRadiance":[2.,2.],
        "roughness":0.,"twoSidedEmission":false,"interiorMedium":null});
    let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.,0.],"media":[],"materials":[material],"pointLights":[],
        "triangles":[{"vertices":[[-10.,-10.,-1.],[10.,-10.,-1.],[0.,10.,-1.]],"material":0,"object":0}]});
    let camera=json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],
        "focalLength":0.05,"sensorWidth":0.036,"sensorHeight":0.024,"focusDistance":1.,"apertureRadius":0.,"principalPoint":[0.5,0.5],
        "radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-12,"inverseDistortionIterations":16,"containingMedia":[]});
    let input=json!({"scene":scene,"camera":camera,"extent":[2,2],"seed":vec![17;32]});let original=input.clone();
    let first=asterion_store::owned_transport::execute(&program,&input,&mut Budget::new(1<<24,1<<26),&AtomicBool::new(false)).unwrap();
    let again=asterion_store::owned_transport::execute(&program,&input,&mut Budget::new(1<<24,1<<26),&AtomicBool::new(false)).unwrap();
    assert_eq!(first,again);assert_eq!(input,original);assert_eq!(first["transport"]["complete"],true);
    for value in first["radiance"]["values"].as_array().unwrap(){assert_eq!(value.as_f64(),Some(2.));}
    for value in first["varianceOfMean"]["values"].as_array().unwrap(){assert_eq!(value.as_f64(),Some(0.));}
    assert!(asterion_store::owned_transport::execute(&program,&input,&mut Budget::new(1<<24,1<<26),&AtomicBool::new(true)).is_err());
}

#[test]
fn actual_native_animation_exports_reimport_exact_frames_and_source_clocks(){
    let cancel=AtomicBool::new(false);
    let media=json!({"shape":[1,4,2,1,1],"values":[1.,-1.,-1.,1.,-1.,-1.,1.,1.]});
    let times=json!([{"numerator":1,"denominator":10},{"numerator":3,"denominator":20}]);
    let decoder=json!({"schema":"asterion.codec/1","format":"video","maximumFrames":8,"maximumPixels":64,
        "maximumFramePixels":16,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1048576});
    for format in ["apng","ugoira","mov"]{
        let encoded=asterion_store::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":format,"input":"media",
            "layout":"NCTHW","sampleDomain":"signed-unit","plays":0}),&json!({"media":media,"durations":times}),
            &mut Budget::new(1<<26,1<<28),&cancel).unwrap();
        let decoded=asterion_store::owned_codec::decode(&decoder,&json!({"bytes":encoded["bytes"],"track":null,"schedule":null}),
            &mut Budget::new(1<<26,1<<28),&cancel).unwrap();
        assert_eq!(decoded["frames"]["shape"],media["shape"]);
        assert_eq!(decoded["frames"]["values"],media["values"]);
        assert_eq!(decoded["durations"],times);
        assert_eq!(decoded["positions"],json!([{"numerator":0,"denominator":1},{"numerator":1,"denominator":10}]));
        assert_eq!(decoded["sourceSha256"],encoded["sha256"]);
        assert_eq!(decoded["native"]["canonicalRepresentationReplaced"],false);
    }
}

#[test]
fn video_decode_checks_source_crc_cancellation_and_complete_coverage_bounds(){
    let cancel=AtomicBool::new(false);
    let encoded=asterion_store::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"apng","input":"media","layout":"NCTHW","sampleDomain":"signed-unit"}),
        &json!({"media":{"shape":[1,4,2,1,1],"values":[1.,-1.,-1.,1.,-1.,-1.,1.,1.]},
            "durations":[{"numerator":1,"denominator":10},{"numerator":1,"denominator":10}]}),&mut Budget::new(1<<26,1<<28),&cancel).unwrap();
    let program=json!({"schema":"asterion.codec/1","format":"video","maximumFrames":1,"maximumPixels":64,
        "maximumFramePixels":16,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1048576});
    assert!(asterion_store::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut Budget::new(1<<26,1<<28),&cancel).is_err());
    let mut admitted=program.clone();admitted["maximumFrames"]=json!(2);
    assert!(asterion_store::owned_codec::decode(&admitted,&json!({"bytes":encoded["bytes"]}),&mut Budget::new(1<<26,1<<28),&AtomicBool::new(true)).is_err());
    let mut damaged=encoded["bytes"].clone();damaged["nativeBytes"][20]=json!(damaged["nativeBytes"][20].as_u64().unwrap()^1);
    assert!(asterion_store::owned_codec::decode(&admitted,&json!({"bytes":damaged}),&mut Budget::new(1<<26,1<<28),&cancel).is_err());
}

#[test]
fn periodic_newton_probes_reopen_inside_the_base_jacobian_and_line_schedule(){
    let mut program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
        "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
        "shooting":{"maximumIterations":16,"maximumLineSearch":16,"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-12}});
    let step=json!({"dt":0.1,"damping":1.,"inverseMass":{"diagonal":[1.]},"forces":[1.],"coordinateUnits":["m"],
        "constraints":[{"id":"actual-restoring-law","kind":"equal","compliance":1.,"residualScale":1.,"expression":{"op":"coordinate","index":0}}]});
    let mut input=json!({"initial":{"coordinates":[0.],"velocity":[0.]},"stateScale":[1.,1.],"fixed":[],"steps":vec![step;10]});
    let c=AtomicBool::new(false);
    let execute=|program:&serde_json::Value,input:&serde_json::Value|
        asterion_store::owned_mechanics::execute(program,input,&mut Budget::new(1<<26,1<<28),&c);
    let ordinary=execute(&program,&input).unwrap();
    program["operation"]=json!("periodic-cycle-stage");
    program["shooting"]["maximumTrialStepsPerStage"]=json!(3);
    let mut phases=std::collections::BTreeSet::new();
    for _ in 0..140{
        let result=execute(&program,&input).unwrap();
        if result["state"]=="completed"{
            for phase in ["base","positive","negative","line"]{assert!(phases.contains(phase));}
            assert_eq!(result["solution"],ordinary);return;
        }
        assert!(result["solution"].is_null());
        let next=&result["frontier"];
        if let Some(phase)=next["newton"]["phase"].as_str(){
            if let Some(step)=next["newton"]["trial"]["nextStep"].as_u64(){
                assert!([3,6,9].contains(&step));
                if phases.is_empty(){
                    let mut bad=input.clone();bad["frontier"]=next.clone();
                    bad["frontier"]["newton"]["trial"]["timeBits"]=json!("0000000000000000");
                    assert!(execute(&program,&bad).err().unwrap().to_string().contains("E_CLOCK"));
                }
                phases.insert(phase.to_owned());
            }
        }
        input["frontier"]=serde_json::from_slice(&serde_json::to_vec(next).unwrap()).unwrap();
    }
    panic!("native trial checkpoints did not reach independent final replay");
}
