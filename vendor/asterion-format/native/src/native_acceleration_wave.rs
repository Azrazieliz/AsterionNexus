//! Dependency-ready graph-wave dispatcher. Actual independent operands are
//! borrowed until all native/CPU workers have joined. Each hardware backend
//! retains its single bounded driver gate; work and memory admission are
//! shared, and numerical acceptance remains on the original owning thread.
use super::*;
pub(crate) struct ForwardJob<'a>{pub op:&'a str,pub args:Vec<&'a Tensor>,pub attrs:&'a Value}
#[derive(Default)]
pub(super) struct Metrics{
    attempted:u64,completed:u64,jobs:u64,cpu:u64,gpu:u64,htp:u64,
    overlapping_pairs:u64,observed_window_ns:u64,wall_ns:u64,failed_workers:u64,
}
impl Metrics{
    pub(super) fn receipt(&self)->Value{json!({"attempted":self.attempted,"completed":self.completed,
        "joinedJobs":self.jobs,"cpuJobs":self.cpu,"vulkanJobs":self.gpu,"htpJobs":self.htp,
        "observedOverlappingPairs":self.overlapping_pairs,"submissionWindowOverlapNanoseconds":self.observed_window_ns,
        "hostWallNanoseconds":self.wall_ns,"workerFailures":self.failed_workers,"maximumWidth":3,
        "scope":"ready independent forward nodes; distinct physical routes; actual joined worker observations"})}
}
#[cfg(not(target_os="android"))]
pub(crate) fn execute_ready_wave(_: &[ForwardJob<'_>],_:&mut Budget,_:&AtomicBool)->Result<Option<Vec<Tensor>>>{Ok(None)}

#[cfg(target_os="android")]
mod android{
use super::*;
fn physical(backend:u32)->u32{if backend==0||backend==3{8}else{1<<backend}}
fn choose(state:&mut State,jobs:&[ForwardJob<'_>],counts:&[usize])->Result<Option<Vec<Route>>>{
    let mut choices=Vec::<Vec<(Route,u64)>>::new();
    for(job,count)in jobs.iter().zip(counts){
        let key=format!("{}/forward",job.op);let rule=state.rules.get(&key);
        let required=rule.is_some_and(|r|r.required);
        let routes=rule.map(|r|r.routes.clone()).unwrap_or_default();
        let mut routes=state.wave_candidates(job.op,0,0,&job.args,routes);
        if !required{routes.push(Route{backend:0,precision:1,quantization:Value::Null});}
        let mut costs=Vec::new();
        for route in routes{
            if route.backend!=0&&code(job.op).is_none(){continue;}
            if route.backend==3&&!matches!(job.op,"add"|"sub"|"mul"|"relu"|"linear"|"batch_matmul"){continue;}
            let amount=if code(job.op).is_some(){work(job.op,&job.args,job.attrs,*count,0,0)?}else{(*count as u64).saturating_mul(32)};
            let mut estimate=state.estimate(job.op,0,0,&job.args,&route,amount);
            if route.backend==0&&state.costs.get(&CostKey::new(job.op,0,0,&job.args,&route)).is_none(){
                estimate=100_000u64.saturating_add(amount/64);
            }
            costs.push((route,estimate));
        }
        if costs.is_empty(){return Ok(None);}choices.push(costs);
    }
    let serial=choices.iter().map(|v|v.iter().map(|(_,n)|*n).min().unwrap_or(u64::MAX)).fold(0u64,u64::saturating_add);
    fn visit(choices:&[Vec<(Route,u64)>],at:usize,mask:u32,peak:u64,current:&mut Vec<Route>,best:&mut Option<(u64,Vec<Route>)>){
        if at==choices.len(){let score=peak.saturating_add(100_000);
            if best.as_ref().is_none_or(|(old,_)|score<*old){*best=Some((score,current.clone()));}return;}
        for(route,cost)in &choices[at]{let flag=physical(route.backend);if mask&flag!=0{continue;}
            current.push(route.clone());visit(choices,at+1,mask|flag,peak.max(*cost),current,best);current.pop();}
    }
    let mut best=None;visit(&choices,0,0,0,&mut Vec::new(),&mut best);
    Ok(best.and_then(|(cost,routes)|if cost<=serial&&routes.iter().any(|r|matches!(r.backend,1|2)){Some(routes)}else{None}))
}
enum Outcome{
    Device(std::result::Result<Receipt,String>,Timing),
    Cpu(std::result::Result<Tensor,String>,u64,u64,Timing),
    NotStarted,
    Unknown,
}
fn run_cpu(job:&ForwardJob<'_>,memory:u64,maximum_work:u64,c:&AtomicBool)->Outcome{
    let mut local=Budget::new(memory,maximum_work);
    let first=unsafe{asterion_accel_monotonic_ns_v1()};
    let result=owned_inference::primitive_reference(job.op,&job.args,job.attrs,&mut local,c).map_err(|e|e.to_string());
    let last=unsafe{asterion_accel_monotonic_ns_v1()};
    Outcome::Cpu(result,local.work,local.peak_bytes,Timing{first_submit_ns:first,last_completion_ns:last,submissions:1,completions:1})
}
pub(super) fn run(jobs:&[ForwardJob<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Tensor>>>{
    if !(2..=3).contains(&jobs.len())||b.acceleration.oracle||b.acceleration.private_matrix_trial(){return Ok(None);}
    cancellation(c)?;
    // No concurrent launch when actual Android thermal status is unavailable,
    // moderate/severe, or the host has revoked the computation.
    if unsafe{asterion_accel_thermal_status_v1()}>2{return Ok(None);}
    let shapes=jobs.iter().map(|j|owned_inference::primitive_shape(j.op,&j.args,j.attrs)).collect::<Result<Vec<_>>>()?;
    let counts=shapes.iter().map(|s|extent(s)).collect::<Result<Vec<_>>>()?;
    let Some(routes)=choose(&mut b.acceleration,jobs,&counts)?else{return Ok(None)};
    let total=counts.iter().try_fold(0u64,|sum,n|sum.checked_add(*n as u64).ok_or("E_LIMIT: graph-wave outputs"))?;
    let reserve=total.checked_mul(16).and_then(|n|n.checked_add((jobs.len()as u64)*(2<<20))).and_then(|n|n.checked_add(64<<10)).ok_or("E_LIMIT: graph-wave workspace")?;
    if reserve>b.max_bytes.saturating_sub(b.live_bytes)/2{return Ok(None);}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Vec<Tensor>>>{
        b.reserve(reserve)?;
        let cpu=routes.iter().any(|r|r.backend==0);
        let cpu_memory=if cpu{(b.max_bytes.saturating_sub(b.live_bytes)/4).min(64<<20)}else{0};
        if cpu&&cpu_memory<1<<20{return Ok(None);}b.reserve(cpu_memory)?;
        let mut outputs=shapes.iter().zip(&counts).map(|(shape,n)|Tensor{shape:shape.clone(),values:vec![0.0;*n]}).collect::<Vec<_>>();
        let mut requests=Vec::new();let mut debits=Vec::new();let mut total_device=0u64;
        for (i,(job,route))in jobs.iter().zip(&routes).enumerate(){
            if route.backend==0{requests.push(None);debits.push((0,0));continue;}
            let rule=b.acceleration.rules.get(&format!("{}/forward",job.op)).ok_or("E_INVARIANT: graph-wave owner policy")?;
            let mut r=request(job.op,&job.args,&outputs[i],job.attrs,route,0,0,rule,b,c)?;
            r.destination=outputs[i].values.as_mut_ptr();r.maximum_work=work(job.op,&job.args,job.attrs,counts[i],0,0)?;
            r.maximum_work=matrix_work_ceiling(&r,b)?;
            let transfer=transfer_ceiling(&r)?;let admitted=r.maximum_work.checked_add(transfer).ok_or("E_LIMIT: ready job work")?;
            total_device=total_device.checked_add(admitted).ok_or("E_LIMIT: combined graph-wave work")?;
            requests.push(Some(r));debits.push((transfer,admitted));
        }
        let remaining=b.max_work.saturating_sub(b.work);
        if total_device.saturating_add(jobs.len()as u64)>=remaining{return Ok(None);}
        // Leave at least half the remaining arithmetic grant to verification.
        // The CPU reference gets a disjoint admitted work slice.
        let cpu_work=if cpu{(remaining-total_device-jobs.len()as u64)/2}else{0};
        if cpu&&cpu_work==0{return Ok(None);}
        let admitted=total_device.checked_add(cpu_work).and_then(|v|v.checked_add(jobs.len()as u64)).ok_or("E_LIMIT: actual graph-wave work")?;
        b.charge(admitted,c)?;
        let started=Instant::now();b.acceleration.waves.attempted=b.acceleration.waves.attempted.saturating_add(1);
        let observed=std::thread::scope(|scope|{
            let mut workers=Vec::new();
            for(i,((request,out),job))in requests.iter().zip(outputs.iter_mut()).zip(jobs).enumerate(){
                let builder=std::thread::Builder::new().name(format!("asterion-ready-{i}")).stack_size(1<<20);
                let worker=if let Some(r)=request{
                    let scoped=ScopedRequest(r);
                    builder.spawn_scoped(scope,move||{let (receipt,timing)=scoped.run(job.op,&job.args,out);Outcome::Device(receipt,timing)})
                }else{builder.spawn_scoped(scope,move||run_cpu(job,cpu_memory,cpu_work,c))};
                workers.push(worker.ok());
            }
            workers.into_iter().map(|h|match h{Some(h)=>h.join().unwrap_or(Outcome::Unknown),None=>Outcome::NotStarted}).collect::<Vec<_>>()
        });
        b.acceleration.waves.wall_ns=b.acceleration.waves.wall_ns.saturating_add(nanos(started));
        let mut accepted=vec![false;jobs.len()];let mut actual=Vec::<Option<Receipt>>::new();let mut clocks=Vec::new();let mut fatal=None;
        for(i,outcome)in observed.into_iter().enumerate(){
            let route=&routes[i];let job=&jobs[i];let (transfer,reserved)=debits[i];
            match outcome{
                Outcome::NotStarted=>{
                    b.settle_admitted_work(if route.backend==0{cpu_work}else{reserved},0)?;
                    b.acceleration.waves.failed_workers=b.acceleration.waves.failed_workers.saturating_add(1);actual.push(None);
                }
                Outcome::Unknown=>{
                    // No refund without an observable completion receipt.
                    fatal=Some("E_INTERNAL: graph-wave worker completion unknown".to_owned());actual.push(None);
                    b.acceleration.waves.failed_workers=b.acceleration.waves.failed_workers.saturating_add(1);
                }
                Outcome::Cpu(result,used,peak,timing)=>{
                    b.settle_admitted_work(cpu_work,used)?;
                    if peak>cpu_memory{fatal=Some("E_INTEGRITY: CPU graph-wave memory grant".into());}
                    let elapsed=timing.last_completion_ns.saturating_sub(timing.first_submit_ns);
                    let mut receipt=Receipt{execute_ns:elapsed,submitted_work:used,..Receipt::default()};
                    match result{
                        Ok(t) if t.shape==shapes[i]=>{outputs[i]=t;accepted[i]=true;clocks.push(timing);b.acceleration.waves.cpu=b.acceleration.waves.cpu.saturating_add(1);b.acceleration.observe_cost(job.op,0,0,&job.args,route,&receipt,true);}
                        Ok(_)=>{receipt.status=2;fatal=Some("E_INTEGRITY: CPU graph-wave result topology".into());}
                        Err(e)=>{receipt.status=if c.load(Ordering::Acquire){4}else{3};if receipt.status==4{fatal=Some(e);}}
                    }
                    b.acceleration.record(job.op,"forward",&receipt,0,None);actual.push(None);
                    b.acceleration.waves.jobs=b.acceleration.waves.jobs.saturating_add(1);
                }
                Outcome::Device(result,timing)=>{
                    match result{
                        Ok(receipt)=>{
                            if let Err(e)=settle_driver_receipt(b,requests[i].as_ref().ok_or("E_INVARIANT: graph-wave request")?,&receipt,transfer,reserved){fatal=Some(e.to_string());}
                            if receipt.status==4||receipt.status==7{fatal=Some(if receipt.status==7{"E_THERMAL: native acceleration checkpoint required"}else{"E_CANCELLED: native result withheld"}.into());}
                            if receipt.status==0{
                                clocks.push(timing);match receipt.backend{1=>b.acceleration.waves.gpu=b.acceleration.waves.gpu.saturating_add(1),2=>b.acceleration.waves.htp=b.acceleration.waves.htp.saturating_add(1),3=>b.acceleration.waves.cpu=b.acceleration.waves.cpu.saturating_add(1),_=>{}}
                            }
                            actual.push(Some(receipt));b.acceleration.waves.jobs=b.acceleration.waves.jobs.saturating_add(1);
                        }
                        Err(e)=>{fatal=Some(e);actual.push(None);}
                    }
                }
            }
        }
        b.release(cpu_memory);
        for i in 0..clocks.len(){for j in i+1..clocks.len(){
            let x=&clocks[i];let y=&clocks[j];
            if x.submissions>0&&y.submissions>0&&x.submissions==x.completions&&y.submissions==y.completions{
                let overlap=x.last_completion_ns.min(y.last_completion_ns).saturating_sub(x.first_submit_ns.max(y.first_submit_ns));
                if overlap>0{b.acceleration.waves.overlapping_pairs=b.acceleration.waves.overlapping_pairs.saturating_add(1);b.acceleration.waves.observed_window_ns=b.acceleration.waves.observed_window_ns.saturating_add(overlap);}
            }
        }}
        if c.load(Ordering::Acquire){fatal=Some("E_CANCELLED: ready graph wave withheld".into());}
        if let Some(error)=fatal{
            for(i,receipt)in actual.iter().enumerate(){if let Some(r)=receipt{b.acceleration.record(jobs[i].op,"forward",r,0,None);}}
            return Err(error.into());
        }
        // Every native result follows the same signed qualification or
        // all-element independent reference comparison as a serial dispatch.
        for(i,receipt)in actual.iter().enumerate(){
            let job=&jobs[i];let route=&routes[i];
            if let Some(r)=receipt{
                let rule=b.acceleration.rules.get(&format!("{}/forward",job.op)).cloned().ok_or("E_INVARIANT: ready route policy")?;
                if r.status==0{
                    if let Some(proof)=b.acceleration.qualified(job.op,"forward",job.attrs,&job.args,&outputs[i],r,&rule,&[]){
                        b.acceleration.observe_cost(job.op,0,0,&job.args,route,r,true);
                        b.acceleration.record_qualified(job.op,"forward",r,proof);accepted[i]=true;
                    }else{
                        let started=Instant::now();let before=b.work;b.acceleration.oracle=true;
                        let reference=owned_inference::primitive_reference(job.op,&job.args,job.attrs,b,c);b.acceleration.oracle=false;
                        let reference=reference?;let reference_ns=nanos(started);let reference_work=b.work.saturating_sub(before);
                        b.charge(counts[i]as u64,c)?;let comparison=compare(&outputs[i].values,&reference.values,&rule);
                        b.acceleration.observe_cost(job.op,0,0,&job.args,route,r,comparison.2);
                        b.acceleration.record(job.op,"forward",r,reference_ns,Some(comparison));
                        observe_probe(job.op,"forward",job.attrs,&job.args,&outputs[i],crate::native_acceleration_qualification::Reference::F32(&reference.values),r,&rule,&[],b,c)?;
                        if comparison.2{accepted[i]=true;}
                        else if !rule.required{outputs[i]=reference;accepted[i]=true;b.acceleration.record_reference(job.op,"forward",reference_ns,reference_work);}
                    }
                }else{b.acceleration.observe_cost(job.op,0,0,&job.args,route,r,false);b.acceleration.record(job.op,"forward",r,0,None);}
            }
            if !accepted[i]{
                outputs[i]=owned_inference::primitive(job.op,&job.args,job.attrs,b,c)?;
            }
            if outputs[i].shape!=shapes[i]||outputs[i].values.iter().any(|v|!v.is_finite()){return Err("E_INTEGRITY: complete ready-wave result".into());}
        }
        cancellation(c)?;b.acceleration.waves.completed=b.acceleration.waves.completed.saturating_add(1);Ok(Some(outputs))
    })();
    b.live_bytes=baseline;result
}
}
#[cfg(target_os="android")]
pub(crate) fn execute_ready_wave(jobs:&[ForwardJob<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Tensor>>>{android::run(jobs,b,c)}
