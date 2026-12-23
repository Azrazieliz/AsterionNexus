//! Bounded inverse transport over original, calibrated observations.
//!
//! The file owns the scene hypotheses, parameter bindings, sensor calibration,
//! numerical policy and learned proposal mechanism. This kernel evaluates the
//! actual spectral transport; it contains no scene library or image prior.
//! Polling is deliberately derivative free: visibility changes need not have
//! a fabricated smooth derivative. Every retained alternative is fitted only
//! to its fit partition. Held-out originals never choose an optimization step.
use crate::{owned_inference::Budget, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::sync::atomic::AtomicBool;
#[path="owned_inverse_observation.rs"] mod observation;
#[path="owned_inverse_parameters.rs"] mod parameters;

fn real(value:&Value)->Result<f64>{let number=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite inverse-transport quantity")?;
    if value.as_i64().is_some_and(|i|number as i128!=i as i128)||value.as_u64().is_some_and(|i|number as i128!=i as i128){return Err("E_NUMERIC: inverse physical integer is not exactly represented".into());}Ok(number)}
fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: explicit inverse-transport bound")?)?)}
fn positive(value:&Value)->Result<f64>{let v=real(value)?;if v<=0.{return Err("E_TYPE: positive inverse-transport policy".into());}Ok(v)}
fn finite(value:f64)->Result<f64>{if value.is_finite(){Ok(value)}else{Err("E_NUMERIC: inverse transport left its finite domain".into())}}
fn reserve(b:&mut Budget,count:usize,width:usize)->Result<()>{b.reserve(u64::try_from(count.checked_mul(width).ok_or("E_LIMIT: inverse-transport allocation")?)?)}
fn value_extent(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<u64>{let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.charge(bytes.div_ceil(8)+1,c)?;Ok(bytes)}
fn digest_piece(hash:&mut Sha256,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let(native,encoded)=crate::native_program::canonical_extent(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let memory=native.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: inverse binding memory")?;
    b.reserve(memory)?;let result=(||->Result<()>{b.charge(native.checked_add(encoded).ok_or("E_LIMIT: inverse binding work")?,c)?;
        let bytes=crate::operative::canonical(value)?;hash.update((bytes.len()as u64).to_le_bytes());hash.update(bytes);Ok(())})();b.release(memory);result
}
fn binding(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut hash=Sha256::new();hash.update(b"asterion-owned-inverse-transport-v1\0");digest_piece(&mut hash,program,b,c)?;
    for key in ["hypotheses","observations","protectedPaths","seed"]{digest_piece(&mut hash,&inputs[key],b,c)?;}Ok(format!("{:x}",hash.finalize()))
}
fn stream(seed:&Value,source:&str,held_out:bool)->Result<Value>{
    let bytes=seed.as_array().filter(|v|v.len()==32).ok_or("E_TYPE: exact inverse-transport seed")?;let mut hash=Sha256::new();hash.update(b"asterion-inverse-common-random-numbers-v1\0");
    for value in bytes{hash.update([u8::try_from(value.as_u64().ok_or("E_TYPE: inverse seed octet")?)?]);}hash.update(source.as_bytes());
    hash.update(if held_out{b"held-out".as_slice()}else{b"fit".as_slice()});Ok(json!(hash.finalize().to_vec()))
}

#[derive(Clone,Serialize,Deserialize,Default)]
struct Evaluation{loss:f64,squared:f64,maximum:f64,monte_carlo:f64,measurements:u64,excluded:u64,views:u64,per_view:Vec<Value>}
impl Evaluation{
    fn rms(&self)->f64{if self.measurements==0{f64::INFINITY}else{libm::sqrt(self.squared/self.measurements as f64)}}
    fn mean(&self)->f64{if self.measurements==0{f64::INFINITY}else{self.loss/self.measurements as f64}}
    fn valid(&self)->bool{[self.loss,self.squared,self.maximum,self.monte_carlo].iter().all(|v|v.is_finite()&&*v>=0.)}
    fn summary(&self)->Value{json!({"robustMeanLoss":self.mean(),"standardizedRms":self.rms(),"maximumStandardizedResidual":self.maximum,
        "maximumMonteCarloVarianceRatio":self.monte_carlo,"measurements":self.measurements,"excludedMeasurements":self.excluded,"views":self.views,"perView":self.per_view})}
}
#[derive(Serialize,Deserialize)]
struct Pending{values:Vec<f64>,view:usize,window:usize,current_view:observation::ViewEvaluation,evaluation:Evaluation,transport:Option<Value>}
#[derive(Serialize,Deserialize)]
struct Fitted{values:Vec<f64>,fit:Evaluation,held_out:Option<Evaluation>,termination:String,rounds:usize,evaluations:usize,step:f64}
#[derive(Serialize,Deserialize)]
struct State{schema:String,binding:String,branch:usize,phase:String,values:Vec<f64>,best:Option<Evaluation>,
    round:usize,direction:usize,step:f64,improved:bool,evaluations:usize,pending:Option<Pending>,fitted:Vec<Fitted>}

struct Policy{maximum_hypotheses:usize,maximum_parameters:usize,maximum_directions:usize,maximum_rounds:usize,
    maximum_evaluations:usize,maximum_stage_steps:usize,initial_step:f64,minimum_step:f64,contraction:f64,
    improvement:f64,huber:f64,maximum_fit:f64,maximum_held_out:f64,equivalence:f64,maximum_mc:f64}
impl Policy{
    fn read(value:&Value)->Result<Self>{let p=Self{maximum_hypotheses:count(&value["maximumHypotheses"])?,maximum_parameters:count(&value["maximumParameters"])?,
        maximum_directions:count(&value["maximumDirections"])?,maximum_rounds:count(&value["maximumRounds"])?,maximum_evaluations:count(&value["maximumEvaluations"])?,
        maximum_stage_steps:count(&value["maximumStageSteps"])?,initial_step:positive(&value["initialStep"])?,minimum_step:positive(&value["minimumStep"])?,
        contraction:positive(&value["contraction"])?,improvement:real(&value["minimumImprovement"])?,huber:positive(&value["huberDelta"])?,
        maximum_fit:positive(&value["maximumFitRms"])?,maximum_held_out:positive(&value["maximumHeldOutRms"])?,
        equivalence:real(&value["equivalenceLoss"])?,maximum_mc:positive(&value["maximumMonteCarloVarianceRatio"])?};
        if [p.maximum_hypotheses,p.maximum_parameters,p.maximum_directions,p.maximum_rounds,p.maximum_evaluations,p.maximum_stage_steps].contains(&0)
            ||p.minimum_step>p.initial_step||p.initial_step>1.||p.contraction>=1.||p.improvement<0.||p.equivalence<0.{return Err("E_TYPE: explicit bounded inverse polling policy".into());}Ok(p)
    }
}
fn initial_state(binding:String,hypotheses:&[Value],p:&Policy)->Result<State>{
    Ok(State{schema:"asterion.inverse-transport-state/1".into(),binding,branch:0,phase:"fit".into(),values:parameters::initial(&hypotheses[0])?,best:None,
        round:0,direction:0,step:p.initial_step,improved:false,evaluations:0,pending:None,fitted:vec![]})
}
fn validate_state(state:&State,scope:&str,hypotheses:&[Value],observations:&[Value],p:&Policy)->Result<()>{
    if state.schema!="asterion.inverse-transport-state/1"||state.binding!=scope||state.branch>hypotheses.len()
        ||!matches!(state.phase.as_str(),"fit"|"held-out"|"complete")||state.round>p.maximum_rounds
        ||state.evaluations>p.maximum_evaluations||state.direction>p.maximum_directions.checked_add(p.maximum_parameters.checked_mul(2).ok_or("E_LIMIT: polling directions")?).ok_or("E_LIMIT: polling directions")?
        ||!state.step.is_finite()||state.step<=0.||state.step>p.initial_step||state.fitted.len()>hypotheses.len()
        ||state.best.as_ref().is_some_and(|e|!e.valid())||state.pending.as_ref().is_some_and(|e|!e.evaluation.valid()||!e.current_view.valid())
        ||state.fitted.iter().any(|e|!e.fit.valid()||e.held_out.as_ref().is_some_and(|v|!v.valid())){
        return Err("E_STALE: inverse state is outside its exact original inputs and owned policy".into());}
    let expected=match state.phase.as_str(){"fit"=>state.branch,"held-out"=>hypotheses.len(),_=>hypotheses.len()};
    if state.fitted.len()!=expected||state.phase=="complete"&&state.branch!=hypotheses.len()
        ||state.phase!="complete"&&state.branch>=hypotheses.len(){return Err("E_INCONSISTENT: inverse branch continuation".into());}
    if let Some(pending)=&state.pending{
        if pending.view>observations.len()||pending.window!=pending.current_view.window_count()||
            pending.view==observations.len()&&(pending.window!=0||pending.transport.is_some())||
            pending.view<observations.len()&&pending.window>=observation::windows(&observations[pending.view])?.len(){
            return Err("E_INCONSISTENT: authenticated inverse original sensor window cursor".into());}
    }
    for(i,result)in state.fitted.iter().enumerate(){parameters::check_values(&hypotheses[i],&result.values)?;}
    if state.branch<hypotheses.len(){parameters::check_values(&hypotheses[state.branch],&state.values)?;
        if let Some(pending)=&state.pending{parameters::check_values(&hypotheses[state.branch],&pending.values)?;}}
    Ok(())
}
fn done_branch(state:&mut State,hypotheses:&[Value],p:&Policy,termination:&str)->Result<()>{
    let fit=state.best.take().ok_or("E_INCOMPLETE: actual baseline was not evaluated")?;
    state.fitted.push(Fitted{values:state.values.clone(),fit,held_out:None,termination:termination.into(),rounds:state.round,evaluations:state.evaluations,step:state.step});
    state.branch+=1;state.pending=None;
    if state.branch==hypotheses.len(){state.phase="held-out".into();state.branch=0;state.values=state.fitted[0].values.clone();}
    else{state.values=parameters::initial(&hypotheses[state.branch])?;}
    state.round=0;state.direction=0;state.step=p.initial_step;state.improved=false;state.evaluations=0;Ok(())
}
fn start_poll(state:&mut State,hypothesis:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    if state.best.is_none(){return Ok(Some(state.values.clone()));}
    let parameters=hypothesis["parameters"].as_array().ok_or("E_TYPE: inverse parameter list")?;
    let directions=hypothesis["directions"].as_array().ok_or("E_TYPE: inverse coupled directions")?;
    let total=parameters.len().checked_mul(2).and_then(|n|n.checked_add(directions.len())).ok_or("E_LIMIT: inverse direction count")?;
    if state.direction==total{
        state.round=state.round.checked_add(1).ok_or("E_LIMIT: inverse iteration count")?;
        if !state.improved{state.step=finite(state.step*p.contraction)?;}state.direction=0;state.improved=false;
        return Ok(None);
    }
    let selected=state.direction;state.direction+=1;let mut candidate=state.values.clone();
    for(index,(value,parameter))in candidate.iter_mut().zip(parameters).enumerate(){b.charge(4,c)?;
        let direction=if selected<parameters.len()*2{if selected/2==index{if selected%2==0{1.}else{-1.}}else{0.}}
            else{real(&directions[selected-parameters.len()*2][index])?};
        let span=real(&parameter["upper"])?-real(&parameter["lower"])?;
        *value=finite(*value+state.step*direction*span)?.clamp(real(&parameter["lower"])?,real(&parameter["upper"])?);
    }
    if candidate==state.values||!parameters::feasible(hypothesis,&candidate,b,c)?{return Ok(None);}Ok(Some(candidate))
}
fn transport(program:&Value,physical:&Value,observation:&Value,window:&Value,view:usize,seed:&Value,checkpoint:&Option<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rect=observation::rectangle(observation,window)?;
    let mut inputs=json!({"scene":physical["scene"],"camera":physical["cameras"][view],"extent":[rect.w,rect.h],"seed":stream(seed,observation["sourceSha256"].as_str().ok_or("E_TYPE: exact original digest")?,observation["partition"]=="held-out")?});
    let transport=&program["transport"];let role=transport["checkpointInput"].as_str().ok_or("E_TYPE: inverse render checkpoint role")?;
    inputs[role]=checkpoint.clone().unwrap_or(Value::Null);
    if let Some(role)=transport["rasterWindowInput"].as_str(){
        inputs[role]=json!({"origin":[rect.x,rect.y],"fullExtent":observation::full_extent(observation)?});
    }else if observation.get("windows").is_some(){return Err("E_CAPABILITY: actual full-sensor window transport required".into());}
    let memory=value_extent(&inputs,b,c)?;b.reserve(memory)?;let mut child=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let result=crate::owned_transport::execute(transport,&inputs,&mut child,c);
    let work=b.charge(child.work,c);b.peak_bytes=b.peak_bytes.max(b.live_bytes.saturating_add(child.peak_bytes));b.release(memory);work?;
    let result=result?;let bytes=value_extent(&result,b,c)?;b.reserve(bytes)?;Ok(result)
}
fn finish_result(state:&State,hypotheses:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let selected=state.fitted.iter().enumerate().min_by(|(ai,a),(bi,z)|a.fit.mean().total_cmp(&z.fit.mean()).then(ai.cmp(bi))).map(|(i,_)|i).ok_or("E_INCOMPLETE: no fitted scene")?;
    let best=&state.fitted[selected];let cutoff=finite(best.fit.mean()+p.equivalence)?;let mut alternatives=Vec::new();
    for(index,result)in state.fitted.iter().enumerate(){b.charge(1,c)?;let held_out=result.held_out.as_ref().ok_or("E_INCOMPLETE: actual held-out originals were not measured")?;
        let accepted=result.fit.rms()<=p.maximum_fit&&held_out.rms()<=p.maximum_held_out&&result.fit.monte_carlo<=p.maximum_mc&&held_out.monte_carlo<=p.maximum_mc;
        let native=parameters::materialize(&hypotheses[index],&result.values,b,c)?;
        let mut bindings=hypotheses[index]["parameters"].clone();for(binding,value)in bindings.as_array_mut().ok_or("E_TYPE: actual retained parameter bindings")?.iter_mut().zip(&result.values){binding["value"]=json!(value);}
        alternatives.push(json!({"hypothesis":index,"native":native,"values":result.values,"parameters":bindings,"directions":hypotheses[index]["directions"],"constraints":hypotheses[index]["constraints"],
            "fit":result.fit.summary(),"heldOut":held_out.summary(),
            "conditionalResidualChecksPassed":accepted,"indistinguishableUnderDeclaredLoss":result.fit.mean()<=cutoff,"termination":result.termination,
            "rounds":result.rounds,"evaluations":result.evaluations,"finalNormalizedStep":result.step,"uncertainty":"retained feasible alternatives; no global or statistical coverage claim"}));
    }
    let admitted=alternatives[selected]["conditionalResidualChecksPassed"]==true;
    Ok(json!({"selected":selected,"alternatives":alternatives,"conditionalResidualChecksPassed":admitted,
        "selection":"fit partition only; held-out originals never select an optimization step or preferred branch",
        "estimatedStateIsCanonicalFact":false,"independentAcceptance":"pending","calibrationScope":"conditional on the acquired sensor policy and actual source-bound calibration"}))
}

pub fn execute(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;if program["schema"]!="asterion.inverse-transport/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_TYPE: owned inverse transport program".into());}
    let policy=Policy::read(&program["policy"])?;let hypotheses=inputs["hypotheses"].as_array().filter(|v|!v.is_empty()&&v.len()<=policy.maximum_hypotheses).ok_or("E_LIMIT: actual bounded physical hypotheses")?;
    let observations=observation::admit(program,&inputs["observations"],b,c)?;
    let protected=inputs["protectedPaths"].as_array().ok_or("E_TYPE: explicit protected physical paths")?;
    for hypothesis in hypotheses{parameters::admit(hypothesis,observations.len(),protected,program,&policy,b,c)?;}
    let scope=binding(program,inputs,b,c)?;
    let state_memory=if inputs["state"].is_null(){value_extent(&inputs["hypotheses"],b,c)?}else{value_extent(&inputs["state"],b,c)?};
    let mut largest_pixels=0usize;
    for view in observations{for window in observation::windows(view)?{
        largest_pixels=largest_pixels.max(window["pixels"]["values"].as_array().ok_or("E_TYPE: actual inverse window samples")?.len()/3);
    }}
    let state_scratch=(largest_pixels as u64).checked_mul(4096).and_then(|n|n.checked_add(state_memory.checked_mul(4)?)).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: inverse continuation memory")?;
    b.reserve(state_scratch)?;
    let mut state=if inputs["state"].is_null(){initial_state(scope.clone(),hypotheses,&policy)?}else{serde_json::from_value::<State>(inputs["state"].clone())?};
    validate_state(&state,&scope,hypotheses,observations,&policy)?;
    let mut steps=0usize;
    while state.phase!="complete"&&steps<policy.maximum_stage_steps{
        steps+=1;b.charge(1,c)?;
        if state.pending.is_none(){
            if state.phase=="fit"{
                if state.best.is_some()&&(state.round>=policy.maximum_rounds||state.evaluations>=policy.maximum_evaluations||state.step<policy.minimum_step){
                    let reason=if state.step<policy.minimum_step{"poll-scale-exhausted"}else{"owned-search-budget-exhausted"};done_branch(&mut state,hypotheses,&policy,reason)?;continue;
                }
                let branch=state.branch;
                let Some(values)=start_poll(&mut state,&hypotheses[branch],&policy,b,c)?else{continue;};
                state.pending=Some(Pending{values,view:0,window:0,current_view:observation::ViewEvaluation::default(),evaluation:Evaluation::default(),transport:None});
            }else{state.pending=Some(Pending{values:state.fitted[state.branch].values.clone(),view:0,window:0,current_view:observation::ViewEvaluation::default(),evaluation:Evaluation::default(),transport:None});}
        }
        let held_out=state.phase=="held-out";let pending=state.pending.as_mut().ok_or("E_INVARIANT: inverse pending evaluation")?;
        while pending.view<observations.len()&&(observations[pending.view]["partition"]=="held-out")!=held_out{
            if pending.window!=0||pending.transport.is_some(){return Err("E_INCONSISTENT: pending inverse window partition".into());}
            pending.view+=1;b.charge(1,c)?;
        }
        if pending.view==observations.len(){
            let completed=state.pending.take().ok_or("E_INVARIANT: completed inverse evaluation")?;
            if completed.evaluation.measurements==0{return Err("E_EVIDENCE: inverse partition has no usable calibrated measurements".into());}
            if held_out{
                state.fitted[state.branch].held_out=Some(completed.evaluation);state.branch+=1;
                if state.branch==hypotheses.len(){state.phase="complete".into();}else{state.values=state.fitted[state.branch].values.clone();}
            }else{
                state.evaluations=state.evaluations.checked_add(1).ok_or("E_LIMIT: inverse evaluation counter")?;
                if state.best.as_ref().map(|old|completed.evaluation.mean()+policy.improvement<old.mean()).unwrap_or(true){
                    state.values=completed.values;state.best=Some(completed.evaluation);state.improved=true;
                }
            }continue;
        }
        let physical=parameters::materialize(&hypotheses[state.branch],&pending.values,b,c)?;
        let view=&observations[pending.view];let windows=observation::windows(view)?;
        let window=windows.get(pending.window).ok_or("E_INCONSISTENT: actual inverse window cursor")?;
        let result=transport(program,&physical,view,window,pending.view,&inputs["seed"],&pending.transport,b,c)?;
        if result["transport"]["samplingComplete"]==true&&result["transport"]["complete"]!=true{
            return Err("E_UNACCEPTED: inverse observations cannot be fitted with truncated physical paths".into());
        }
        if result["transport"]["complete"]==true{
            observation::accumulate(program,view,window,&result,real(&physical["exposures"][pending.view])?,&policy,&mut pending.evaluation,&mut pending.current_view,b,c)?;
            pending.window+=1;pending.transport=None;
            if pending.window==windows.len(){
                observation::finish_view(program,view,&mut pending.evaluation,std::mem::take(&mut pending.current_view))?;
                pending.view+=1;pending.window=0;
            }
        }else{pending.transport=Some(result["checkpoint"].clone());}
        // The returned Value and native scene are invocation-local scratch.
        // The serialized state keeps only sufficient statistics and the one
        // unfinished transport checkpoint, never complete rendered histories.
        b.release(crate::native_program::value_bytes(&result,u64::MAX,0)?);
        b.release(crate::native_program::value_bytes(&physical,u64::MAX,0)?);
    }
    let complete=state.phase=="complete";
    let result=if complete{finish_result(&state,hypotheses,&policy,b,c)?}else{Value::Null};
    let phase=state.phase.clone();let state=serde_json::to_value(state)?;let bytes=value_extent(&state,b,c)?;b.reserve(bytes)?;
    Ok(json!({"state":state,"complete":complete,"phase":phase,"result":result,"stageSteps":steps,
        "authority":"resume only from the actual authenticated task checkpoint; numeric binding is not execution evidence"}))
}
