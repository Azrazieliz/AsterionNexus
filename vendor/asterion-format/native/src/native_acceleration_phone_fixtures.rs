//! Future phone-host-only integrated numerical fixtures. Explicit opt-in
//! build feature, no production JNI symbol. Results are unsigned observations,
//! not authority, deployment permission, or standalone benchmark reuse.
use super::*;
fn route(name:&str)->Value{json!({"backend":name,"precision":if name=="qnn-htp"{"float16"}else{"float32"}})}
fn policy(routes:&[&str],required:bool,tolerance:f64)->Value{
    json!({"routes":routes.iter().map(|name|route(name)).collect::<Vec<_>>(),
        "absoluteTolerance":tolerance,"relativeTolerance":tolerance,
        "verification":"all-output-elements","required":required,"maximumDispatchNanoseconds":30_000_000_000u64})
}
fn graph_policy(op:&str,routes:&[&str],required:bool)->Value{
    let mut ops=serde_json::Map::new();ops.insert(op.into(),json!({"forward":policy(routes,required,0.004),"backward":policy(routes,required,0.004)}));
    json!({"accelerationPolicy":{"schema":"asterion.acceleration-policy/1","operations":ops}})
}
fn tensor(shape:Vec<usize>,salt:usize)->Result<Tensor>{
    let n=extent(&shape)?;Tensor::new(shape,(0..n).map(|i|(((i*17+salt*7)%13)as i32-6)as f32/32.0).collect())
}
fn accepted(receipt:&Value,path:&str)->bool{
    receipt["paths"].as_array().is_some_and(|rows|rows.iter().any(|r|r["path"].as_str().is_some_and(|p|p.starts_with(path)&&p.ends_with("/0"))&&r["submittedWork"].as_u64().unwrap_or(0)>0&&r["rejectedComparisons"]==0))
}
fn matrix(op:&str,shapes:&[Vec<usize>],routes:&[&str],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.acceleration=State::default();b.acceleration.configure(&graph_policy(op,routes,true))?;
    let attrs=json!({});let mut original=None;let mut expected_receipts=Vec::new();
    for salt in [1,2,1]{
        b.with_live_scope(|b|{
            let scalar_count=shapes.iter().try_fold(0u64,|sum,s|Ok::<u64,Box<dyn std::error::Error>>(sum.checked_add(extent(s)? as u64).ok_or("E_LIMIT: fixture tensor extent")?))?;
            b.reserve(scalar_count.checked_mul(32).ok_or("E_LIMIT: fixture tensors and oracles")?)?;
            let inputs=shapes.iter().enumerate().map(|(i,s)|tensor(s.clone(),salt+i)).collect::<Result<Vec<_>>>()?;
            let args=inputs.iter().collect::<Vec<_>>();let shape=owned_inference::primitive_shape(op,&args,&attrs)?;
            let n=extent(&shape)?;b.reserve((n as u64).checked_mul(24).ok_or("E_LIMIT: fixture output")?)?;
            let reference=owned_inference::primitive_reference(op,&args,&attrs,b,c)?;
            let out=forward(op,&args,&attrs,b,c)?.ok_or("E_FIXTURE: required actual forward absent")?;
            let mut tolerance=Rule{routes:vec![],absolute:0.004,relative:0.004,required:true,timeout_ns:1,qualified:false,boundaries:json!([])};
            if !compare(&out.values,&reference.values,&tolerance).2{return Err("E_FIXTURE: independent forward mismatch".into());}
            let digest=held_out_input_digest(&[&out],&[])?;
            if salt==1{
                if let Some(first)=&original{if first!=&digest{return Err("E_FIXTURE: changed-input reversion was stale".into());}}
                else{original=Some(digest);}
            }else if original.as_ref()==Some(&digest){return Err("E_FIXTURE: changed inputs returned stale output".into());}
            let upstream=(0..n).map(|i|((i%7)as i32-3)as f64/64.0).collect::<Vec<_>>();
            let grads=backward(op,&args,&out,&upstream,&attrs,b,c)?.ok_or("E_FIXTURE: required actual adjoints absent")?;
            let mut expected=args.iter().map(|x|vec![0.0f64;x.values.len()]).collect::<Vec<_>>();
            crate::owned_backward::backward_reference(op,&args,&out,&upstream,&attrs,b,c,|argument,index,value|{expected[argument][index]+=value;Ok(())})?;
            tolerance.boundaries=json!([]);
            if grads.len()!=expected.len()||grads.iter().zip(&expected).any(|(actual,reference)|actual.len()!=reference.len()||
                actual.iter().zip(reference).any(|(v,z)|!v.is_finite()||(*v-*z).abs()>tolerance.absolute+tolerance.relative*z.abs())){
                return Err("E_FIXTURE: independent adjoint mismatch".into());
            }
            expected_receipts.push(json!({"inputVersion":salt,"outputDigest":held_out_input_digest(&[&out],&[])?,"forwardVerified":true,"adjointsVerified":true}));Ok(())
        })?;
    }
    let receipt=b.acceleration.receipt();
    let forward_observed=routes.iter().any(|r|accepted(&receipt,&format!("{op}/forward/{r}/")));
    let backward_observed=routes.iter().any(|r|accepted(&receipt,&format!("{op}/backward/{r}/")));
    let cache=receipt["paths"].as_array().is_some_and(|rows|rows.iter().any(|r|r["cacheHits"].as_u64().unwrap_or(0)>0));
    if !forward_observed||!backward_observed||!cache{return Err("E_FIXTURE: required real dispatch or graph/pipeline cache reuse missing".into());}
    Ok(json!({"actual":receipt,"changedInputs":expected_receipts,"peakBytes":b.peak_bytes,"work":b.work}))
}
fn optimizer(b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.acceleration=State::default();
    b.acceleration.configure(&json!({"accelerationPolicy":{"schema":"asterion.acceleration-policy/1","operations":{"adamw":{"update":policy(&["vulkan"],true,0.002)}}}}))?;
    b.reserve(64<<10)?;
    let mut w=vec![0.25f32,0.4,-0.75,0.1];let mut m=vec![0.003f64,-0.0007,0.01,-0.008];let mut v=vec![0.01f64,0.002,0.003,0.004];
    let g=[0.03125f64,-0.0625,0.015625,0.02];let coefficients=[0.003,0.01,0.9,0.999,1e-8,0.0,0.8,0.19,0.001999];
    let [rate,decay,beta1,beta2,epsilon,_,scale,c1,c2]=coefficients;
    let(mut ew,mut em,mut ev)=(w.clone(),m.clone(),v.clone());
    for i in 0..w.len(){let grad=g[i]*scale;em[i]=beta1*em[i]+(1.0-beta1)*grad;ev[i]=beta2*ev[i]+(1.0-beta2)*grad*grad;ew[i]=(ew[i]as f64*(1.0-rate*decay)-rate*(em[i]/c1)/(libm::sqrt(ev[i]/c2)+epsilon))as f32;}
    if !adamw(&mut w,&mut m,&mut v,&g,coefficients,b,c)?||w.iter().map(|x|x.to_bits()).ne(ew.iter().map(|x|x.to_bits()))||
        m.iter().map(|x|x.to_bits()).ne(em.iter().map(|x|x.to_bits()))||v.iter().map(|x|x.to_bits()).ne(ev.iter().map(|x|x.to_bits())){
        return Err("E_FIXTURE: exact optimizer publication changed native state".into());
    }
    let receipt=b.acceleration.receipt();if !accepted(&receipt,"adamw/update/vulkan/"){return Err("E_FIXTURE: actual fused device update absent".into());}
    Ok(json!({"actual":receipt,"exactMasterAndMoments":true}))
}
fn fallback(b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.acceleration.configure(&graph_policy("linear",&["qnn-htp","vulkan"],true))?;
    let x=Tensor::new(vec![3,5],vec![70000.0;15])?;let w=Tensor::new(vec![7,5],vec![0.125;35])?;
    let args=[&x,&w];b.reserve(64<<10)?;
    let out=forward("linear",&args,&json!({}),b,c)?.ok_or("E_FIXTURE: fallback did not return real GPU output")?;
    let receipt=b.acceleration.receipt();
    if out.values.iter().any(|v|*v!=43750.0)||!accepted(&receipt,"linear/forward/vulkan/")||
        !receipt["paths"].as_array().is_some_and(|rows|rows.iter().any(|r|r["path"].as_str().is_some_and(|p|p.starts_with("linear/forward/qnn-htp/")&&!p.ends_with("/0")))){
        return Err("E_FIXTURE: actual unsupported HTP precision did not fall back correctly".into());
    }
    Ok(json!({"actual":receipt,"ordinaryFallback":true}))
}
fn controls(mode:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let x=tensor(vec![64,64],1)?;let w=tensor(vec![64,64],2)?;let args=[&x,&w];let attrs=json!({});
    b.reserve(128<<10)?;b.acceleration.configure(&graph_policy("linear",&["vulkan"],true))?;
    match mode{
        "pre-cancel"=>{c.store(true,Ordering::Release);let result=forward("linear",&args,&attrs,b,c);c.store(false,Ordering::Release);
            if !result.is_err_and(|e|e.to_string().contains("E_CANCELLED")){return Err("E_FIXTURE: revoked work published output".into());}
            Ok(json!({"cancelledBeforePublication":true,"actual":b.acceleration.receipt()}))},
        "low-memory"=>{let prior=b.max_bytes;b.max_bytes=b.live_bytes+64;
            let result=forward("linear",&args,&attrs,b,c);b.max_bytes=prior;
            if !result.is_err_and(|e|e.to_string().contains("E_BUDGET")||e.to_string().contains("E_RESOURCE")){return Err("E_FIXTURE: low memory was not rejected".into());}
            let next=forward("linear",&args,&attrs,b,c)?.ok_or("E_FIXTURE: recovery forward absent")?;
            Ok(json!({"recovered":true,"shape":next.shape,"actual":b.acceleration.receipt()}))},
        _=>Err("E_FIXTURE: unknown control case".into())
    }
}
struct NoParameters;
impl owned_inference::ParameterSource for NoParameters{
    fn load(&self,_:&str,_:&Value,_:&mut Budget,_:&AtomicBool)->Result<Tensor>{Err("E_FIXTURE: unexpected parameter".into())}
}
fn dependency_wave(b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.acceleration.configure(&json!({"accelerationPolicy":{"schema":"asterion.acceleration-policy/1","operations":{
        "linear":{"forward":policy(&["vulkan"],true,0.004)},
        "batch_matmul":{"forward":policy(&["qnn-htp"],true,0.004)}
    }}}))?;
    let graph=json!({"version":1,"origin":"asterion-developed","inputs":{
        "x":{"shape":[64,64]},"w":{"shape":[64,64]},"a":{"shape":[1,64,64]},"z":{"shape":[1,64,64]}
    },"parameters":{},"nodes":[
        {"id":"gpu","op":"linear","inputs":["x","w"],"shape":[64,64],"attrs":{}},
        {"id":"htp","op":"batch_matmul","inputs":["a","z"],"shape":[1,64,64],"attrs":{}},
        {"id":"cpu","op":"relu","inputs":["x"],"shape":[64,64],"attrs":{}},
        {"id":"reshaped","op":"reshape","inputs":["htp"],"shape":[64,64],"attrs":{"shape":[64,64]}},
        {"id":"sum","op":"add","inputs":["gpu","cpu"],"shape":[64,64],"attrs":{}},
        {"id":"joined","op":"add","inputs":["sum","reshaped"],"shape":[64,64],"attrs":{}}
    ],"outputs":{"result":"joined"}});
    let inputs=BTreeMap::from([("x".into(),tensor(vec![64,64],1)?),("w".into(),tensor(vec![64,64],2)?),
        ("a".into(),tensor(vec![1,64,64],3)?),("z".into(),tensor(vec![1,64,64],4)?)]);
    b.reserve(256<<10)?;
    let actual=owned_inference::execute(&graph,&inputs,&NoParameters,b,c)?;
    let observed=b.acceleration.receipt();
    let mut oracle=Budget::new(b.max_bytes,b.max_work.saturating_sub(b.work));
    let expected=owned_inference::execute(&graph,&inputs,&NoParameters,&mut oracle,c)?;
    b.charge(oracle.work,c)?;
    let rule=Rule{routes:vec![],absolute:0.02,relative:0.02,required:true,timeout_ns:1,qualified:false,boundaries:json!([])};
    if !compare(&actual["result"].values,&expected["result"].values,&rule).2{return Err("E_FIXTURE: graph dependency result differs from the independent serial reference".into());}
    let waves=&observed["heterogeneousScheduler"]["graphWaves"];
    if waves["completed"].as_u64().unwrap_or(0)==0||waves["vulkanJobs"].as_u64().unwrap_or(0)==0||waves["htpJobs"].as_u64().unwrap_or(0)==0||waves["cpuJobs"].as_u64().unwrap_or(0)==0{
        return Err("E_FIXTURE: actual complete CPU/GPU/HTP graph wave not observed".into());
    }
    Ok(json!({"actual":observed,"dependencyResultCompared":true,"referenceWork":oracle.work,"physicalOverlapObserved":waves["observedOverlappingPairs"].as_u64().unwrap_or(0)>0}))
}
fn reverse_wave_fixture(b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.acceleration.configure(&json!({"accelerationPolicy":{"schema":"asterion.acceleration-policy/1","operations":{
        "linear":{"backward":policy(&["vulkan"],true,0.004)},
        "batch_matmul":{"backward":policy(&["qnn-htp"],true,0.004)}
    }}}))?;
    let attrs=json!({});
    let groups=vec![
        vec![tensor(vec![64,64],1)?,tensor(vec![64,64],2)?],
        vec![tensor(vec![1,64,64],3)?,tensor(vec![1,64,64],4)?],
        vec![tensor(vec![64,64],5)?],
    ];
    let ops=["linear","batch_matmul","relu"];
    b.reserve(2<<20)?;
    let args=groups.iter().map(|g|g.iter().collect::<Vec<_>>()).collect::<Vec<_>>();
    let outputs=ops.iter().zip(&args).map(|(op,ar)|owned_inference::primitive_reference(op,ar,&attrs,b,c)).collect::<Result<Vec<_>>>()?;
    let upstream=outputs.iter().map(|t|vec![0.125f64;t.values.len()]).collect::<Vec<_>>();
    let priors=groups.iter().map(|g|g.iter().map(|t|vec![0.0625f64;t.values.len()]).collect::<Vec<_>>()).collect::<Vec<_>>();
    let jobs=(0..3).map(|i|ReverseJob{op:ops[i],args:args[i].clone(),out:&outputs[i],upstream:&upstream[i],attrs:&attrs,prior:priors[i].iter().map(Vec::as_slice).collect()}).collect::<Vec<_>>();
    let actual=execute_reverse_wave(&jobs,b,c)?.ok_or("E_FIXTURE: required reverse graph wave absent")?;
    let mut oracle=priors.clone();
    for i in 0..3{crate::owned_backward::backward_reference(ops[i],&args[i],&outputs[i],&upstream[i],&attrs,b,c,|a,j,v|{oracle[i][a][j]+=v;Ok(())})?;}
    if actual.len()!=oracle.len()||actual.iter().zip(&oracle).any(|(x,z)|x.len()!=z.len()||x.iter().zip(z).any(|(x,z)|x.len()!=z.len()||x.iter().zip(z).any(|(x,z)|!x.is_finite()||(x-z).abs()>0.004+0.004*z.abs()))){
        return Err("E_FIXTURE: reverse wave comparison".into());
    }
    let receipt=b.acceleration.receipt();let wave=&receipt["heterogeneousScheduler"]["reverseWaves"];
    if ["completed","cpuJobs","vulkanJobs","htpJobs"].iter().any(|key|wave[*key].as_u64().unwrap_or(0)==0){return Err("E_FIXTURE: missing actual reverse routes".into());}
    Ok(json!({"actual":receipt,"priorAccumulationCompared":true}))
}
extern "C"{fn asterion_accel_fixture_arm_v1(mode:u32)->i32;fn asterion_accel_fixture_observed_v1()->u32;}
struct ArmedFixture;
impl Drop for ArmedFixture{fn drop(&mut self){unsafe{asterion_accel_fixture_arm_v1(0);}}}
fn fault_case(mode:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let x=tensor(vec![256,128],1)?;let w=tensor(vec![192,128],2)?;let args=[&x,&w];let attrs=json!({});
    b.reserve(512<<10)?;
    let (backend,code,expected)=match mode{
        "vulkan-inflight-revoke"=>("vulkan",1u32,4u32),
        "vulkan-loss-recovery"=>("vulkan",2,5),
        "htp-inflight-revoke"=>("qnn-htp",3,4),
        _=>return Err("E_FIXTURE: fault mode".into())
    };
    b.acceleration.configure(&graph_policy("linear",&[backend],true))?;
    let rule=b.acceleration.rules.get("linear/forward").cloned().ok_or("E_INVARIANT: fixture route")?;
    let route=&rule.routes[0];let mut output=Tensor::new(vec![256,192],vec![-12345.0;256*192])?;
    if unsafe{asterion_accel_fixture_arm_v1(code)}!=0{return Err("E_FIXTURE: opt-in native fault injection absent".into());}let guard=ArmedFixture;
    let mut r=request("linear",&args,&output,&attrs,route,0,0,&rule,b,c)?;r.destination=output.values.as_mut_ptr();
    r.maximum_work=work("linear",&args,&attrs,output.values.len(),0,0)?;r.maximum_work=matrix_work_ceiling(&r,b)?;
    let before=transfer_ceiling(&r)?;let reserved=r.maximum_work.checked_add(before).ok_or("E_LIMIT: fixture submission grant")?;
    b.charge(reserved,c)?;let mut timing=Timing::default();let receipt=dispatch_timed(&r,"linear",&args,&mut output,Some(&mut timing))?;
    settle_driver_receipt(b,&r,&receipt,before,reserved)?;b.acceleration.record("linear","forward",&receipt,0,None);
    if unsafe{asterion_accel_fixture_observed_v1()}!=code||receipt.status!=expected||receipt.submitted_work==0||timing.submissions==0||output.values.iter().any(|v|*v!=-12345.0){
        return Err("E_FIXTURE: actual submitted fault did not withhold private result".into());
    }
    drop(guard);
    // Pending HTP/GPU work may still own its buffers; retry only within a
    // bounded independent fixture deadline and never force-free it.
    let deadline=Instant::now()+std::time::Duration::from_secs(30);
    let mut recovered=None;while Instant::now()<deadline{
        cancellation(c)?;
        match forward("linear",&args,&attrs,b,c){Ok(Some(t))=>{recovered=Some(t);break;},Ok(None)=>{},Err(e)=>{
            if !e.to_string().contains("no requested backend"){return Err(e);}
        }}
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    let recovered=recovered.ok_or("E_FIXTURE: backend did not become available after bounded recovery")?;
    let reference=owned_inference::primitive_reference("linear",&args,&attrs,b,c)?;
    if !compare(&recovered.values,&reference.values,&rule).2{return Err("E_FIXTURE: recovery numerical result".into());}
    Ok(json!({"actual":b.acceleration.receipt(),"faultInjected":true,"physicalDeviceLossClaimed":false,"actualSubmissionObserved":true,"priorOutputWithheld":true,"recoveredAgainstReference":true,"faultStatus":receipt.status}))
}
fn thermal_control(b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if unsafe{asterion_accel_thermal_status_v1()}>2{return Err("E_FIXTURE: require cool actual device before simulated host thermal signal".into());}
    b.acceleration.configure(&graph_policy("linear",&["vulkan"],true))?;
    let x=tensor(vec![64,64],1)?;let w=tensor(vec![64,64],2)?;let args=[&x,&w];let attrs=json!({});
    b.reserve(128<<10)?;set_thermal_status(4)?;
    struct Restore;impl Drop for Restore{fn drop(&mut self){let _=set_thermal_status(0);}}
    let guard=Restore;let result=forward("linear",&args,&attrs,b,c);
    if !result.is_err_and(|e|e.to_string().contains("E_THERMAL")){return Err("E_FIXTURE: critical host thermal signal did not prevent promotion".into());}
    drop(guard);let recovered=forward("linear",&args,&attrs,b,c)?.ok_or("E_FIXTURE: thermal recovery absent")?;
    let expected=owned_inference::primitive_reference("linear",&args,&attrs,b,c)?;
    let rule=b.acceleration.rules.get("linear/forward").ok_or("E_INVARIANT: thermal policy")?;
    if !compare(&recovered.values,&expected.values,rule).2{return Err("E_FIXTURE: thermal recovery numerical fidelity".into());}
    Ok(json!({"actual":b.acceleration.receipt(),"hostThermalSignalInjected":true,"actualThermalThrottlingClaimed":false,"recoveredAgainstReference":true}))
}

pub(crate) fn run(mode:&str,maximum:u64,work:u64,fixture_root:&std::path::Path)->Result<Value>{
    if maximum<32<<20||maximum>512<<20||work==0||work>20_000_000_000{return Err("E_RESOURCE: bounded integrated fixture grant".into());}
    let mut b=Budget::new(maximum,work);let cancelled=AtomicBool::new(false);let c=&cancelled;
    let result=match mode{
        "gpu-aligned"=>matrix("linear",&[vec![64,64],vec![128,64]],&["vulkan"],&mut b,c),
        "gpu-tails-bias"=>matrix("linear",&[vec![121,15],vec![119,15],vec![119]],&["vulkan"],&mut b,c),
        "gpu-batched"=>matrix("batch_matmul",&[vec![2,121,15],vec![2,15,119]],&["vulkan"],&mut b,c),
        "htp-linear"=>matrix("linear",&[vec![64,64],vec![128,64]],&["qnn-htp"],&mut b,c),
        "htp-batched"=>matrix("batch_matmul",&[vec![2,64,64],vec![2,64,64]],&["qnn-htp"],&mut b,c),
        "heterogeneous"=>matrix("linear",&[vec![256,128],vec![192,128]],&["qnn-htp","vulkan"],&mut b,c),
        "optimizer"=>optimizer(&mut b,c),
        "inference-spill"=>crate::native_session::acquisition_storage::inference_spill_fixture(fixture_root,&mut b,c),
        "dependency-wave"=>dependency_wave(&mut b,c),
        "reverse-wave"=>reverse_wave_fixture(&mut b,c),
        "vulkan-inflight-revoke"|"vulkan-loss-recovery"|"htp-inflight-revoke"=>fault_case(mode,&mut b,c),
        "thermal-recovery"=>thermal_control(&mut b,c),
        "fallback"=>fallback(&mut b,c),
        "pre-cancel"|"low-memory"=>controls(mode,&mut b,c),
        _=>return Err("E_FIXTURE: unknown integrated phone fixture".into())
    };
    let result=result.and_then(|v|{
        if mode.starts_with("gpu-"){
            let variant=if mode=="gpu-aligned"{"|coop-fp32-"}else{"|coop-fp32-padded"};
            let actual=&v["actual"];
            if !actual["paths"].as_array().is_some_and(|rows|rows.iter().any(|r|r["actualKernelVariants"].as_object().is_some_and(|m|m.keys().any(|k|k.contains(variant))))){
                return Err("E_FIXTURE: expected actual cooperative variant was not observed".into());
            }
        }
        if mode=="heterogeneous"{
            let actual=&v["actual"];let scheduling=&actual["heterogeneousScheduler"];
            if !accepted(actual,"linear/backward/vulkan/")||!accepted(actual,"linear/backward/qnn-htp/")||
                scheduling["completedPairs"].as_u64().unwrap_or(0)==0||scheduling["observedSubmissionWindowOverlaps"].as_u64().unwrap_or(0)==0{
                return Err("E_FIXTURE: no completed actual heterogeneous overlap was measured".into());
            }
        }
        Ok(v)
    });
    let value=match result{Ok(v)=>json!({"assertionsPassed":true,"observation":v}),Err(e)=>json!({"assertionsPassed":false,"error":e.to_string(),"actual":b.acceleration.receipt()})};
    Ok(json!({"schema":"asterion.sm8850-integrated-fixture-observation/1","case":mode,"result":value,"qualified":false,"independentAuthorityRequired":true}))
}
