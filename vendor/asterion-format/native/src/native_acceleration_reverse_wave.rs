//! Dependency-ready reverse waves across distinct nodes. The caller only
//! admits nodes with disjoint adjoint destinations and no intra-wave graph
//! edge. Existing contributions are immutable until every worker joins.
use super::*;
pub(crate) struct ReverseJob<'a>{
    pub op:&'a str,pub args:Vec<&'a Tensor>,pub out:&'a Tensor,pub upstream:&'a [f64],
    pub attrs:&'a Value,pub prior:Vec<&'a [f64]>,
}
#[derive(Default)]
pub(super) struct Metrics{attempted:u64,completed:u64,cpu:u64,vulkan:u64,htp:u64,joined:u64,overlaps:u64,window_ns:u64,wall_ns:u64}
impl Metrics{pub(super) fn receipt(&self)->Value{json!({"attempted":self.attempted,"completed":self.completed,"cpuJobs":self.cpu,"vulkanJobs":self.vulkan,"htpJobs":self.htp,
    "joinedJobs":self.joined,"observedOverlappingPairs":self.overlaps,"submissionWindowOverlapNanoseconds":self.window_ns,"hostWallNanoseconds":self.wall_ns,
    "scope":"disjoint dependency-ready reverse nodes; original per-destination accumulation order"})}}
#[cfg(not(target_os="android"))]
pub(crate) fn execute_reverse_wave(_: &[ReverseJob<'_>],_:&mut Budget,_:&AtomicBool)->Result<Option<Vec<Vec<Vec<f64>>>>>{Ok(None)}

#[cfg(target_os="android")]
mod android{
use super::*;
fn choose(state:&mut State,jobs:&[ReverseJob<'_>])->Result<Option<Vec<Route>>>{
    let mut choices=Vec::new();
    for job in jobs{
        let rule=state.rules.get(&format!("{}/backward",job.op));
        let required=rule.is_some_and(|r|r.required);
        let mut routes=rule.map(|v|v.routes.clone()).unwrap_or_default();
        routes.retain(|r|r.backend==1||r.backend==2&&r.precision==2&&matches!(job.op,"linear"|"batch_matmul")&&job.args.len()==2);
        // This wave receiver publishes a complete node's adjoints. If one
        // edge cannot benefit from a device proposal, leave the independent
        // serial edge dispatcher free to route the other edges.
        for(i,_)in job.args.iter().enumerate(){
            routes=state.wave_candidates(job.op,1,i,&job.args,routes);
            if routes.is_empty(){break;}
        }
        if !required{routes.push(Route{backend:0,precision:1,quantization:Value::Null});}
        let mut estimates=Vec::new();for route in routes{
            let mut sum=0u64;for(i,t)in job.args.iter().enumerate(){
                let w=if code(job.op).is_some(){work(job.op,&job.args,job.attrs,t.values.len(),1,i)?}else{(t.values.len()as u64).saturating_mul(32)};
                let cost=if route.backend==0&&state.costs.get(&CostKey::new(job.op,1,i,&job.args,&route)).is_none(){100_000u64.saturating_add(w/64)}else{state.estimate(job.op,1,i,&job.args,&route,w)};
                sum=sum.saturating_add(cost);
            }estimates.push((route,sum));
        }if estimates.is_empty(){return Ok(None);}choices.push(estimates);
    }
    let serial=choices.iter().map(|v|v.iter().map(|(_,n)|*n).min().unwrap_or(u64::MAX)).fold(0u64,u64::saturating_add);
    fn visit(choices:&[Vec<(Route,u64)>],i:usize,mask:u32,peak:u64,current:&mut Vec<Route>,best:&mut Option<(u64,Vec<Route>)>){
        if i==choices.len(){let cost=peak.saturating_add(100_000);if best.as_ref().is_none_or(|(old,_)|cost<*old){*best=Some((cost,current.clone()));}return;}
        for(route,cost)in &choices[i]{let bit=1<<route.backend;if mask&bit!=0{continue;}current.push(route.clone());visit(choices,i+1,mask|bit,peak.max(*cost),current,best);current.pop();}
    }
    let mut best=None;visit(&choices,0,0,0,&mut Vec::new(),&mut best);
    Ok(best.and_then(|(cost,routes)|if cost<=serial&&routes.iter().any(|r|matches!(r.backend,1|2)){Some(routes)}else{None}))
}
enum Outcome{Device(Vec<(std::result::Result<Receipt,String>,Timing)>),Cpu(std::result::Result<Vec<Vec<f64>>,String>,u64,u64,Timing),NotStarted,Unknown}
fn cpu(job:&ReverseJob<'_>,memory:u64,limit:u64,c:&AtomicBool)->Outcome{
    let mut b=Budget::new(memory,limit);let first=unsafe{asterion_accel_monotonic_ns_v1()};
    let result=(||->Result<Vec<Vec<f64>>>{
        let n=job.prior.iter().try_fold(0u64,|sum,v|sum.checked_add(v.len()as u64).ok_or("E_LIMIT: reverse CPU destinations"))?;
        b.reserve(n.checked_mul(8).ok_or("E_LIMIT: reverse CPU accumulation")?)?;
        let mut result=job.prior.iter().map(|v|v.to_vec()).collect::<Vec<_>>();
        crate::owned_backward::backward_reference(job.op,&job.args,job.out,job.upstream,job.attrs,&mut b,c,|arg,index,value|{
            let x=result.get_mut(arg).and_then(|v|v.get_mut(index)).ok_or("E_INVARIANT: reverse CPU destination")?;*x+=value;
            if !x.is_finite(){return Err("E_NUMERIC: reverse CPU accumulation overflow".into());}Ok(())
        })?;Ok(result)
    })().map_err(|e|e.to_string());
    let last=unsafe{asterion_accel_monotonic_ns_v1()};
    Outcome::Cpu(result,b.work,b.peak_bytes,Timing{first_submit_ns:first,last_completion_ns:last,submissions:1,completions:1})
}
pub(super) fn run(jobs:&[ReverseJob<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Vec<Vec<f64>>>>>{
    if !(2..=3).contains(&jobs.len())||b.acceleration.oracle||unsafe{asterion_accel_thermal_status_v1()}>2{return Ok(None);}
    cancellation(c)?;
    let mut total=0u64;
    for job in jobs{
        if job.args.is_empty()||job.args.len()!=job.prior.len()||job.upstream.len()!=job.out.values.len()||job.upstream.iter().any(|v|!(*v as f32).is_finite())||
            owned_inference::primitive_shape(job.op,&job.args,job.attrs)?!=job.out.shape{return Ok(None);}
        for (t,p)in job.args.iter().zip(&job.prior){if t.values.len()!=p.len()||p.iter().any(|v|!v.is_finite()){return Err("E_INVARIANT: reverse-wave prior shape/value".into());}
            total=total.checked_add(t.values.len()as u64).ok_or("E_LIMIT: reverse-wave output count")?;}
        total=total.checked_add(job.upstream.len()as u64).ok_or("E_LIMIT: reverse-wave upstream count")?;
    }
    let Some(routes)=choose(&mut b.acceleration,jobs)?else{return Ok(None);};
    let reserve=total.checked_mul(40).and_then(|n|n.checked_add((jobs.len()as u64)*(2<<20))).ok_or("E_LIMIT: reverse-wave workspace")?;
    if reserve>b.max_bytes.saturating_sub(b.live_bytes)/2{return Ok(None);}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Vec<Vec<Vec<f64>>>>>{
        b.reserve(reserve)?;
        let has_cpu=routes.iter().any(|r|r.backend==0);
        let cpu_memory=if has_cpu{(b.max_bytes.saturating_sub(b.live_bytes)/4).min(128<<20)}else{0};
        if has_cpu&&cpu_memory<1<<20{return Ok(None);}b.reserve(cpu_memory)?;
        let mut gradients=Vec::new();let mut outputs=Vec::new();
        for job in jobs{gradients.push(Tensor::new(job.out.shape.clone(),job.upstream.iter().map(|v|finite_cast(*v)).collect::<Result<Vec<_>>>()?)?);
            outputs.push(job.args.iter().map(|t|Tensor{shape:t.shape.clone(),values:vec![0.0;t.values.len()]}).collect::<Vec<_>>());}
        let mut requests=Vec::new();let mut debits=Vec::new();let mut device_work=0u64;
        for(i,(job,route))in jobs.iter().zip(&routes).enumerate(){
            let mut rs=Vec::new();let mut ds=Vec::new();
            if route.backend!=0{
                let rule=b.acceleration.rules.get(&format!("{}/backward",job.op)).ok_or("E_INVARIANT: reverse wave policy")?;
                for(arg,target)in outputs[i].iter_mut().enumerate(){
                    let r=adjoint_request(job.op,&job.args,job.out,&gradients[i],job.attrs,route,arg,rule,target,b,c)?;
                    let transfer=transfer_ceiling(&r)?;let admitted=r.maximum_work.checked_add(transfer).ok_or("E_LIMIT: reverse wave dispatch")?;
                    device_work=device_work.checked_add(admitted).ok_or("E_LIMIT: combined reverse wave work")?;rs.push(r);ds.push((transfer,admitted));
                }
            }requests.push(rs);debits.push(ds);
        }
        let remaining=b.max_work.saturating_sub(b.work);let overhead=jobs.len()as u64;
        if device_work.saturating_add(overhead)>=remaining{return Ok(None);}
        let cpu_work=if has_cpu{(remaining-device_work-overhead)/2}else{0};
        if has_cpu&&cpu_work==0{return Ok(None);}
        b.charge(device_work.checked_add(cpu_work).and_then(|v|v.checked_add(overhead)).ok_or("E_LIMIT: reverse wave work grant")?,c)?;
        let clock=Instant::now();b.acceleration.reverse_waves.attempted=b.acceleration.reverse_waves.attempted.saturating_add(1);
        let observations=std::thread::scope(|scope|{
            let mut handles=Vec::new();
            for(i,((rs,targets),job))in requests.iter().zip(outputs.iter_mut()).zip(jobs).enumerate(){
                let thread=std::thread::Builder::new().name(format!("asterion-reverse-{i}")).stack_size(1<<20);
                let handle=if rs.is_empty(){thread.spawn_scoped(scope,move||cpu(job,cpu_memory,cpu_work,c))}
                    else{let scoped=rs.iter().map(ScopedRequest).collect::<Vec<_>>();thread.spawn_scoped(scope,move||{
                        Outcome::Device(scoped.into_iter().zip(targets).map(|(r,t)|r.run(job.op,&job.args,t)).collect())
                    })};
                handles.push(handle.ok());
            }
            handles.into_iter().map(|h|match h{Some(h)=>h.join().unwrap_or(Outcome::Unknown),None=>Outcome::NotStarted}).collect::<Vec<_>>()
        });
        b.acceleration.reverse_waves.wall_ns=b.acceleration.reverse_waves.wall_ns.saturating_add(nanos(clock));
        let mut actual=Vec::<Vec<Receipt>>::new();let mut results=Vec::<Option<Vec<Vec<f64>>>>::new();let mut clocks=Vec::new();let mut fatal=None;
        for(i,observation)in observations.into_iter().enumerate(){
            let route=&routes[i];let job=&jobs[i];let mut receipts=Vec::new();let mut result=None;
            match observation{
                Outcome::NotStarted=>{let admitted=if route.backend==0{cpu_work}else{debits[i].iter().map(|(_,n)|*n).sum()};b.settle_admitted_work(admitted,0)?;},
                Outcome::Unknown=>{fatal=Some("E_INTERNAL: reverse-wave completion unknown".to_owned());},
                Outcome::Cpu(observed,work_used,peak,timing)=>{
                    b.settle_admitted_work(cpu_work,work_used)?;
                    if peak>cpu_memory{fatal=Some("E_INTEGRITY: reverse-wave CPU working set".into());}
                    let elapsed=timing.last_completion_ns.saturating_sub(timing.first_submit_ns);
                    match observed{Ok(v)=>{result=Some(v);clocks.push(timing);b.acceleration.reverse_waves.cpu=b.acceleration.reverse_waves.cpu.saturating_add(1);},
                        Err(e)=>if c.load(Ordering::Acquire){fatal=Some(e);}}
                    b.acceleration.record_reference(job.op,"backward",elapsed,work_used);
                    b.acceleration.reverse_waves.joined=b.acceleration.reverse_waves.joined.saturating_add(1);
                },
                Outcome::Device(observed)=>{
                    let mut first=u64::MAX;let mut last=0u64;let mut submits=0u64;let mut completions=0u64;let mut ok=true;
                    for(arg,(receipt,timing))in observed.into_iter().enumerate(){
                        match receipt{Ok(r)=>{
                            let (transfer,admitted)=debits[i][arg];if let Err(e)=settle_driver_receipt(b,&requests[i][arg],&r,transfer,admitted){fatal=Some(e.to_string());}
                            if r.status==4||r.status==7{fatal=Some(if r.status==7{"E_THERMAL: native acceleration checkpoint required"}else{"E_CANCELLED: native result withheld"}.into());}
                            if r.status!=0{ok=false;}
                            if timing.submissions>0{first=first.min(timing.first_submit_ns);last=last.max(timing.last_completion_ns);submits=submits.saturating_add(timing.submissions);completions=completions.saturating_add(timing.completions);}
                            receipts.push(r);
                        },Err(e)=>{fatal=Some(e);ok=false;}}
                    }
                    if ok&&submits>0&&submits==completions{clocks.push(Timing{first_submit_ns:first,last_completion_ns:last,submissions:submits,completions});}
                    if ok{if route.backend==1{b.acceleration.reverse_waves.vulkan=b.acceleration.reverse_waves.vulkan.saturating_add(1);}else{b.acceleration.reverse_waves.htp=b.acceleration.reverse_waves.htp.saturating_add(1);}}
                    b.acceleration.reverse_waves.joined=b.acceleration.reverse_waves.joined.saturating_add(1);
                }
            }actual.push(receipts);results.push(result);
        }
        b.release(cpu_memory);
        for i in 0..clocks.len(){for j in i+1..clocks.len(){let overlap=clocks[i].last_completion_ns.min(clocks[j].last_completion_ns).saturating_sub(clocks[i].first_submit_ns.max(clocks[j].first_submit_ns));
            if overlap>0{b.acceleration.reverse_waves.overlaps=b.acceleration.reverse_waves.overlaps.saturating_add(1);b.acceleration.reverse_waves.window_ns=b.acceleration.reverse_waves.window_ns.saturating_add(overlap);}}}
        if c.load(Ordering::Acquire){fatal=Some("E_CANCELLED: reverse wave withheld".into());}
        if let Some(error)=fatal{
            for(i,receipts)in actual.iter().enumerate(){for receipt in receipts{b.acceleration.record(jobs[i].op,"backward",receipt,0,None);}}
            return Err(error.into());
        }
        for(i,job)in jobs.iter().enumerate(){
            if results[i].is_some(){continue;}
            let route=&routes[i];let mut accepted=false;
            if actual[i].len()==job.args.len(){
                let rule=b.acceleration.rules.get(&format!("{}/backward",job.op)).cloned().ok_or("E_INVARIANT: reverse-wave verification rule")?;
                let mut reference=None;accepted=true;
                for(arg,receipt)in actual[i].iter().enumerate(){
                    if !verify_adjoint(job.op,&job.args,job.out,job.upstream,&gradients[i],job.attrs,arg,route,&outputs[i][arg],receipt,&rule,&mut reference,b,c)?{accepted=false;}
                }
            }
            let mut accumulated=job.prior.iter().map(|v|v.to_vec()).collect::<Vec<_>>();
            if accepted{
                if route.backend==2{b.acceleration.qnn_adjoint_used=true;}
                for (target,candidate)in accumulated.iter_mut().zip(&outputs[i]){for(v,z)in target.iter_mut().zip(&candidate.values){*v+=*z as f64;}}
            }else{
                crate::owned_backward::backward(job.op,&job.args,job.out,job.upstream,job.attrs,b,c,|arg,index,value|{let v=accumulated.get_mut(arg).and_then(|v|v.get_mut(index)).ok_or("E_INVARIANT: reverse fallback destination")?;*v+=value;Ok(())})?;
            }
            results[i]=Some(accumulated);
        }
        cancellation(c)?;let result=results.into_iter().map(|v|v.ok_or_else(||"E_INVARIANT: reverse wave coverage".into())).collect::<Result<Vec<_>>>()?;
        if result.iter().flatten().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: reverse wave accumulation overflow".into());}
        b.acceleration.reverse_waves.completed=b.acceleration.reverse_waves.completed.saturating_add(1);Ok(Some(result))
    })();b.live_bytes=baseline;result
}
}
#[cfg(target_os="android")]
pub(crate) fn execute_reverse_wave(jobs:&[ReverseJob<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Vec<Vec<f64>>>>>{android::run(jobs,b,c)}
