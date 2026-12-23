//! Host adapter for durable tasks. Only the already authorized host can bind a
//! journal, source paths or execution callback. File-owned programs see their
//! pinned task context and explicit continuation values, never host paths.
use crate::{native_construct,native_session::{PackageSnapshot,verify_statement},
    neutral::{self,ChunkKind,ChunkRead,container::{Reader,ReadLimits},identity::{Digest,TrustedKeys}},
    operative::{self,Budget,Limits,Snapshot,tasks::{self,Admission,TaskSpec,Checkpoint,StageCall,StageOutcome,Journal,Policy,QueueCursor}},Result};
use serde_json::{json,Value};
use sha2::{Digest as HashDigest,Sha256};
use std::{cell::RefCell,collections::{BTreeMap,BTreeSet},path::PathBuf,str::FromStr,sync::{Arc,atomic::{AtomicBool,Ordering}}};

pub(crate) struct NativeAdmission{files:BTreeMap<(String,String),PathBuf>,trust:TrustedKeys,verified:RefCell<BTreeSet<String>>}
impl NativeAdmission{
    pub(crate) fn new(q:&Value)->Result<Self>{
        let mut files=BTreeMap::new();
        if let Some(values)=q["files"].as_array(){for value in values{
            let namespace=operative::field(value,"namespace")?.to_owned();let revision=operative::field(value,"revision")?.to_owned();let path=PathBuf::from(operative::field(value,"path")?);
            if files.insert((namespace,revision),path).is_some(){return Err("E_CONFLICT: repeated task source binding".into());}
        }}else if let Some(values)=q["files"].as_object(){for(namespace,path)in values{files.insert((namespace.clone(),String::new()),PathBuf::from(path.as_str().ok_or("E_TYPE: task source path")?));}}
        else{return Err("E_DEPENDENCY: actual task source bindings".into());}
        if files.is_empty(){return Err("E_DEPENDENCY: no authorized task sources".into());}
        Ok(Self{files,trust:native_construct::trust(q)?,verified:RefCell::new(BTreeSet::new())})
    }
    fn open(&self,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Arc<Reader>>{
        let path=self.files.get(&(namespace.to_owned(),revision.to_owned())).or_else(||self.files.get(&(namespace.to_owned(),String::new()))).ok_or("E_UNAVAILABLE: pinned task source is not bound")?;
        let memory=b.limits.memory_bytes/8;let remaining=b.limits.read_bytes.saturating_sub(b.read_bytes);
        if memory<64<<10||remaining==0{return Err("E_RESOURCE_EXHAUSTED: task source opening grant".into());}
        let mut limits=ReadLimits::default();limits.live_decode_bytes=memory;limits.directory_bytes=limits.directory_bytes.min(memory/4).min(remaining);
        limits.directory_entries=limits.directory_entries.min(usize::try_from(memory/512)?);limits.raw_record_bytes=limits.raw_record_bytes.min(memory/2);limits.stored_record_bytes=limits.stored_record_bytes.min(memory/2);
        limits.recovery_scan_bytes=limits.recovery_scan_bytes.min(memory/4).min(remaining);
        let reader=crate::native_open::reader(path,limits,Some(Digest::from_str(revision)?),Some(&self.trust),b)?;
        if reader.manifest().manifest.namespace.to_string()!=namespace{return Err("E_AUTHORITY: task source namespace".into());}
        Ok(Arc::new(reader))
    }
    fn mechanism(&self,spec:&TaskSpec,b:&mut Budget<'_>)->Result<(Value,String)>{
        let reader=self.open(&spec.entry.namespace,&spec.entry.revision,b)?;
        let export=reader.manifest().manifest.exports.get(&spec.entry.operation).ok_or("E_UNAVAILABLE: file-owned task export")?;
        if export.object.to_string()!=spec.entry.mechanism||export.contract.to_string()!=spec.entry.contract||export.closure.to_string()!=spec.entry.closure{return Err("E_STALE: task mechanism/contract/closure pin differs from the native export".into());}
        let snapshot=PackageSnapshot::new(reader.clone());let record=snapshot.record("mechanisms",&spec.entry.mechanism,b)?.ok_or("E_UNAVAILABLE: file-owned task mechanism")?;
        let mechanism=record.get("payload").ok_or("E_TYPE: native task mechanism payload")?;
        if mechanism["body"]["chunk"]!=spec.entry.body||mechanism["abi"]!=operative::sandbox::ABI{return Err("E_INCOMPATIBLE: task portable mechanism body or ABI".into());}
        if matches!(mechanism["acquisitionState"].as_str(),Some("initialized"|"untrained"|"unacquired")){return Err("E_UNAVAILABLE: required owned intelligence remains unacquired".into());}
        let reference=reader.reference(Digest::from_str(&spec.entry.body)?)?;b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;
        let body=reader.get_bounded(reference.digest,b.limits.memory_bytes/4,b.cancellation())?;
        if body.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: task body byte kind".into());}
        let body_hash=format!("{:x}",Sha256::digest(&body.bytes));Ok((mechanism.clone(),body_hash))
    }
}
impl Admission for NativeAdmission{
    fn validate(&self,spec:&TaskSpec,prior:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{
        b.check()?;
        if spec.continuation_protocol.as_deref()==Some(tasks::HOST_COLLECTION_PROTOCOL){return Err("E_PERMISSION: a collection continuation requires the separately granted signed host coordinator, not a file-owned task callback".into());}
        if let Some(prior)=prior{if prior.numeric_policy!=operative::digest("task-numeric-policy",&spec.numeric_policy)?{return Err("E_REBASE_REQUIRED: resumed numerical policy changed".into());}}
        for pin in &spec.pins{
            let reader=self.open(&pin.namespace,&pin.revision,b)?;
            if reader.manifest().chunk_digest()?.to_string()!=pin.manifest{return Err("E_INTEGRITY: task signed manifest pin".into());}
            let scope=operative::digest("task-pin-closure",&serde_json::to_value(pin)?)?;
            if !self.verified.borrow().contains(&scope){
                let roots=pin.roots.iter().map(|value|Digest::from_str(value)).collect::<Result<BTreeSet<_>>>()?;
                let memory=b.limits.memory_bytes.checked_sub(reader.resident_bytes()?).ok_or("E_RESOURCE_EXHAUSTED: task source metadata")?/4;
                let policy=neutral::closure::Limits{chunks:usize::try_from(memory/4096)?.min(1_000_000),bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),depth:b.limits.depth as usize,
                    include_replay:true,include_optional:false,memory_bytes:memory};let cancel=b.cancellation();
                crate::native_storage::plan(&reader,&roots,policy,b)?;
                if self.verified.borrow().len()as u64*256>b.limits.memory_bytes/32{return Err("E_RESOURCE_EXHAUSTED: task admission cache".into());}self.verified.borrow_mut().insert(scope);
            }
        }
        let(mechanism,_)=self.mechanism(spec,b)?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["contract"].clone())?;
        if !contract.effects.is_empty(){return Err("E_PERMISSION: durable execution stages are inference-only; canonical changes require prepared publication".into());}
        let profile=spec.numeric_policy.as_str().or_else(||spec.numeric_policy["profile"].as_str()).ok_or("E_TYPE: task numerical profile")?;
        if profile!=contract.numeric_policy{return Err("E_INCOMPATIBLE: task numerical profile differs from its owned contract".into());}
        if let Some(protocol)=&spec.continuation_protocol{if mechanism["continuationProtocol"]!=*protocol{return Err("E_CAPABILITY: file does not own the requested continuation protocol".into());}}
        Ok(())
    }
    fn rebase(&self,previous:&TaskSpec,checkpoint:&Checkpoint,next:&TaskSpec,b:&mut Budget<'_>)->Result<()>{
        let rebase=next.rebase.as_ref().ok_or("E_REBASE: explicit rebase descriptor")?;
        let body=json!({"task":next.id,"previousTask":previous.id,"previousSpec":rebase.spec,"previousCheckpoint":rebase.checkpoint,
            "previousPins":previous.pins,"nextPins":next.pins,"entry":next.entry,"request":next.request,"context":next.context,"numericPolicy":next.numeric_policy,"reason":rebase.reason});
        verify_statement(&self.trust,&previous.entry.namespace,"task-rebase",&body,&rebase.authorization)?;
        if checkpoint.task_spec!=rebase.spec{return Err("E_INTEGRITY: rebase checkpoint scope".into());}
        // Fresh work starts with a revalidate phase and no carried authoritative
        // state. The file's declared stage contract must independently recreate
        // or revalidate any old branch it chooses to consume through its pins.
        self.validate(next,None,b)
    }
    fn outcome(&self,call:&StageCall,outcome:&StageOutcome,b:&mut Budget<'_>)->Result<()>{
        let(_,body)=self.mechanism(&call.spec,b)?;
        let receipt=&outcome.receipt;
        if receipt["namespace"]!=call.spec.entry.namespace||receipt["revision"]!=call.spec.entry.revision||receipt["mechanism"]!=call.spec.entry.mechanism||
            receipt["receipt"]["abi"]!=operative::sandbox::ABI||receipt["receipt"]["body"]!=body{return Err("E_INTEGRITY: actual task native execution receipt scope".into());}
        let fuel=receipt["receipt"]["fuel"].as_u64().ok_or("E_EVIDENCE: actual portable fuel receipt")?;
        let work=receipt["receipt"]["hostWork"].as_u64().ok_or("E_EVIDENCE: actual host work receipt")?;
        if fuel.checked_add(work).is_none_or(|work|work>outcome.work){return Err("E_EVIDENCE: task work under-reported its native receipt".into());}
        let read=receipt["accounting"]["readBytes"].as_u64().or_else(||receipt["receipt"]["readBytes"].as_u64()).ok_or("E_EVIDENCE: actual host read-byte accounting is required")?;
        if read>outcome.read_bytes{return Err("E_EVIDENCE: task read bytes under-reported".into());}
        if outcome.pure&&receipt["validatedPure"]!=true{return Err("E_EVIDENCE: pure cache requires the trusted adapter's validated effect receipt".into());}
        Ok(())
    }
}

fn limits(q:&Value)->Result<Limits>{Ok(q.get("budget").map(<Limits as serde::Deserialize>::deserialize).transpose()?.unwrap_or_default())}
fn policy(q:&Value)->Result<Policy>{q.get("schedulerPolicy").map(|v|serde_json::from_value(v.clone())).transpose().map(|v|v.unwrap_or_default()).map_err(Into::into)}
fn mutation(q:&Value)->Result<()>{if q["taskGrant"]!=true{return Err("E_PERMISSION: host durable task capability".into());}Ok(())}

pub fn request(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=limits(q)?;let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    request_report(q,cancel,limits,crate::host::WireEffect::task(q))
}
pub(crate) fn request_attached(q:&Value,cancel:&AtomicBool)->Result<Value>{
    request_report(q,cancel,limits(q)?,None)
}
pub(crate) fn request_standalone(q:&Value,cancel:&AtomicBool)->Result<Value>{
    request_report(q,cancel,limits(q)?,crate::host::WireEffect::task(q))
}
fn request_report(q:&Value,cancel:&AtomicBool,limits:Limits,effect:Option<crate::host::WireEffect>)->Result<Value>{
    let operation=operative::field(q,"operation")?;
    let mut b=Budget::new(limits,cancel);
    let extent=crate::native_program::value_bytes(q,b.limits.memory_bytes/4,0)?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(extent.checked_mul(4).ok_or("E_LIMIT: task host request and admission projection")?)
        .filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: task host envelope workspace")?;
    b.charge(extent.div_ceil(16)+1,0)?;
    if operation=="describeExport"{
        let admission=NativeAdmission::new(q)?;
        let namespace=operative::field(q,"namespace")?;let revision=operative::field(q,"revision")?;let name=operative::field(q,"export")?;
        let reader=admission.open(namespace,revision,&mut b)?;let export=reader.manifest().manifest.exports.get(name).ok_or("E_UNAVAILABLE: requested native export")?;
        let snapshot=PackageSnapshot::new(reader.clone());let record=snapshot.record("mechanisms",&export.object.to_string(),&mut b)?.ok_or("E_INCOMPATIBLE: requested export is not a mechanism")?;
        let payload=record.get("payload").ok_or("E_TYPE: exported mechanism payload")?;
        let body=operative::field(&payload["body"],"chunk")?;let reference=reader.reference(Digest::from_str(body)?)?;
        if reference.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: exported body native byte kind".into());}
        let contract:operative::contracts::Contract=serde_json::from_value(payload["contract"].clone())?;
        let result=json!({"entry":{"namespace":namespace,"revision":revision,"operation":name,"mechanism":export.object.to_string(),"body":body,
                "contract":export.contract.to_string(),"closure":export.closure.to_string()},
            "pin":{"namespace":namespace,"revision":revision,"manifest":reader.manifest().chunk_digest()?.to_string(),"roots":[export.closure.to_string()]},
            "numeric_policy":contract.numeric_policy,"effects":contract.effects,"continuation_protocol":payload["continuationProtocol"],
            "acquisition_state":payload["acquisitionState"],"source":"actual authorized native export"});b.output(&result)?;return Ok(result);
    }
    let readonly=matches!(operation,"state"|"list"|"specification"|"checkpoint"|"readArtifact"|"artifactInfo"|"resolveArtifact"|"receipt"|"events"|"storage"|"cacheState");
    if !readonly{mutation(q)?;}
    crate::host::report_completed_operation(q,effect,&mut b,|b|{
        let mut journal=Journal::open(operative::field(q,"journal")?,policy(q)?,!readonly,b)?;
        Ok(match operation{
        "storage"=>journal.storage(b)?,
        "cacheState"=>journal.cache_state(operative::field(q,"cacheKey")?,b)?,
        "evictCache"=>journal.evict_cache(operative::field(q,"cacheKey")?,operative::field(q,"expectedRecord")?,b)?,
        "state"=>journal.state(operative::field(q,"task")?,b)?,
        "list"=>journal.list(q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(32))?,b)?,
        "specification"=>serde_json::to_value(journal.specification(operative::field(q,"task")?,b)?)?,
        "checkpoint"=>{let(digest,checkpoint)=journal.historical_checkpoint(operative::field(q,"task")?,q["stage"].as_u64(),b)?;json!({"digest":digest,"checkpoint":checkpoint,"historical":q.get("stage").is_some()})},
        "artifactInfo"=>serde_json::to_value(journal.artifact_info(operative::field(q,"task")?,q["stage"].as_u64(),operative::field(q,"artifact")?,b)?)?,
        "resolveArtifact"=>journal.resolve_artifact(operative::field(q,"task")?,q["stage"].as_u64(),
            operative::field(q,"name")?,operative::field(q,"sha256")?,b)?,
        "receipt"=>journal.receipt(operative::field(q,"task")?,q["stage"].as_u64(),q["artifact"].as_str(),b)?,
        "events"=>journal.events(operative::field(q,"task")?,q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(32))?,b)?,
        "readArtifact"=>{let bytes=journal.read_artifact_at(operative::field(q,"task")?,q["stage"].as_u64(),operative::field(q,"artifact")?,q["start"].as_u64().ok_or("E_TYPE: artifact start")?,q["end"].as_u64().ok_or("E_TYPE: artifact end")?,b)?;
            if (bytes.len()as u64).checked_mul(64).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: artifact JSON projection".into());}json!({"bytes":bytes,"actual":true})},
        "submit"=>{
            let a=NativeAdmission::new(q)?;let spec:TaskSpec=serde_json::from_value(q["spec"].clone())?;
            if spec.context.get("retainedRasterCorrection").is_some(){
                return Err("E_PERMISSION: retained raster correction recovery is reserved to the native correction dispatcher".into());
            }
            json!({"task":journal.submit(spec,&a,b)?})
        },
        "pause"|"cancel"|"invalidate"=>journal.interrupt(operative::field(q,"task")?,operation,&q["reason"],operation!="pause",b)?,
        "invalidateSource"=>journal.invalidate_source(operative::field(q,"namespace")?,operative::field(q,"revision")?,&q["reason"],b)?,
        "resume"=>{let a=NativeAdmission::new(q)?;json!({"task":journal.resume(operative::field(q,"task")?,&a,b)?})},
        "recover"=>{let a=NativeAdmission::new(q)?;journal.recover(q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(32))?,&a,b)?},
        "run"=>return Err("E_CAPABILITY: a live native execution callback is required for task run".into()),
        _=>return Err("E_UNSUPPORTED: durable task operation".into()),
        })
    },|mut result,b|{
        // Return actual attached-host usage so an independently metered
        // caller can settle each bounded receipt/range instead of spending
        // its entire worst-case grant for every successful read.
        result.as_object_mut().ok_or("E_TYPE: actual task journal result envelope")?
            .insert("budget".into(),b.receipt());
        Ok(result)
    })
}

/// Execute one already queued stage through the real native host. The callback
/// cannot authorize publication; all outputs first enter immutable task state.
/// A stopped or interrupted stage retains only its last durable checkpoint.
pub fn run_next(q:&Value,outer:Arc<AtomicBool>,execute:&mut dyn FnMut(&StageCall,Arc<AtomicBool>)->Result<StageOutcome>)->Result<Value>{
    let mut limits=limits(q)?;let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    let mut budget=Budget::new(limits,&outer);
    // Older trusted adapters did not receive an attenuated budget. They
    // may run only when their entire declared callback slice is admitted.
    run_next_outer(q,outer.clone(),&mut budget,false,&mut |call,live,available,_|{
        if call.resources.work>available.work||call.resources.read_bytes>available.read_bytes||
            call.resources.memory_bytes>available.memory_bytes||call.resources.output_bytes>available.output_bytes{
            return Err("E_RESOURCE_EXHAUSTED: task callback declares more than the remaining host slice".into());
        }
        execute(call,live)
    })
}
type StageExecutor<'a>=dyn FnMut(&StageCall,Arc<AtomicBool>,&Limits,Arc<operative::ReadMeter>)->Result<StageOutcome>+'a;
pub(crate) fn run_next_metered(q:&Value,outer:Arc<AtomicBool>,b:&mut Budget<'_>,execute:&mut StageExecutor<'_>)->Result<Value>{
    run_next_outer(q,outer,b,true,execute)
}
fn run_next_outer(q:&Value,outer:Arc<AtomicBool>,b:&mut Budget<'_>,connected:bool,execute:&mut StageExecutor<'_>)->Result<Value>{
    mutation(q)?;if q["executionAuthorized"]!=true{return Err("E_PERMISSION: separately authorized execution phase required".into());}
    let saved=b.limits.clone();
    let result=run_next_inner(q,outer,b,connected,execute);
    b.limits=saved;
    result
}
fn subtract_budget(remaining:&Limits,b:&Budget<'_>)->Result<Limits>{
    let mut free=remaining.clone();
    free.work=free.work.checked_sub(b.work).ok_or("E_RESOURCE_EXHAUSTED: aggregate task work")?;
    free.read_bytes=free.read_bytes.checked_sub(b.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate task reads")?;
    free.output_bytes=free.output_bytes.checked_sub(b.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate task outputs")?;
    free.branches=free.branches.checked_sub(b.branches).ok_or("E_RESOURCE_EXHAUSTED: aggregate task branches")?;
    Ok(free)
}
fn run_next_inner(q:&Value,outer:Arc<AtomicBool>,b:&mut Budget<'_>,connected:bool,execute:&mut StageExecutor<'_>)->Result<Value>{
    let allowance=limits(q)?;let mut total=b.limits.clone();
    total.work=total.work.min(b.work.saturating_add(allowance.work));
    total.read_bytes=total.read_bytes.min(b.read_bytes.saturating_add(allowance.read_bytes));
    total.output_bytes=total.output_bytes.min(b.output_bytes.saturating_add(allowance.output_bytes));
    total.branches=total.branches.min(b.branches.saturating_add(allowance.branches));
    total.depth=total.depth.min(allowance.depth);
    total.memory_bytes=total.memory_bytes.min(allowance.memory_bytes);
    let extent=crate::native_program::value_bytes(q,total.memory_bytes,0)?;
    let input_and_admission=extent.checked_mul(4).and_then(|n|n.checked_add(65536))
        .ok_or("E_LIMIT: retained task request and admission projection")?;
    total.memory_bytes=total.memory_bytes.checked_sub(input_and_admission)
        .ok_or("E_RESOURCE_EXHAUSTED: retained task runner input and source admission")?;
    b.limits=total.clone();
    b.charge(extent.div_ceil(16)+1,0)?;
    let free=subtract_budget(&total,b)?;
    // Set aside part of this same operation grant before durable claim.
    // Cleanup can survive cancellation, but it does not mint a new budget.
    let mut cleanup_limits=free.clone();
    cleanup_limits.work=free.work/8;cleanup_limits.read_bytes=free.read_bytes/8;
    if cleanup_limits.work<128{return Err("E_RESOURCE_EXHAUSTED: cannot retain a task cleanup grant".into());}
    b.limits.work-=cleanup_limits.work;b.limits.read_bytes-=cleanup_limits.read_bytes;
    let mut journal=Journal::open(operative::field(q,"journal")?,policy(q)?,true,b)?;
    let a=NativeAdmission::new(q)?;
    let after=q.get("after").filter(|v|!v.is_null()).map(|v|serde_json::from_value::<QueueCursor>(v.clone())).transpose()?;
    let attempt=if let Some(id)=q["task"].as_str(){journal.claim_task(operative::field(q,"worker")?,id,&a,b)?}
        else{journal.claim(operative::field(q,"worker")?,after,&a,b)?};
    let Some(lease)=attempt.lease else{return Ok(json!({"status":"pending","after":attempt.after,"reasons":attempt.pending,"executed":false,"budget":b.receipt()}))};
    let stage_cancel=Arc::new(AtomicBool::new(outer.load(Ordering::Acquire)));
    let mut observation=tasks::AttemptObservation::default();
    let execution=(||->Result<tasks::TaskState>{
        let available=subtract_budget(&b.limits,b)?;
        let mut stage=lease.call.resources.limits().intersection(&available);
        // Keep real room for re-authentication and persistence after the
        // callback. The trusted adapter lowers its actual invocation to
        // this slice, not just its eventual reported resource counts.
        stage.work=stage.work.min(available.work-available.work/4);
        stage.read_bytes=stage.read_bytes.min(available.read_bytes-available.read_bytes/4);
        b.check()?;
        let clock=tasks::StageClock::start()?;
        let mut watchdog=tasks::Watchdog::start(PathBuf::from(operative::field(q,"journal")?),&lease.call,outer.clone(),stage_cancel.clone())?;
        let reads=b.nested_read_meter(stage.read_bytes);
        let returned=execute(&lease.call,stage_cancel.clone(),&stage,reads.clone());
        let child=connected.then_some(reads.as_ref());
        let timing=clock.elapsed();
        observation.timing=timing.as_ref().ok().cloned();
        let response=match returned{
            Ok(outcome)=>{
                observation.work=Some(outcome.work);observation.read_bytes=Some(outcome.read_bytes);
                observation.complete_execution=true;
                settle_stage_work(b,&stage,Some((outcome.work,outcome.read_bytes)),child)?;
                let (inline,streamed)=outcome.outputs.iter().try_fold((0u64,0u64),|(inline,streamed),artifact|->Result<_>{
                    let bytes=artifact.extent()?;
                    if artifact.stream.is_some(){Ok((inline,streamed.checked_add(bytes).ok_or("E_LIMIT: staged stream extent")?))}
                    else{Ok((inline.checked_add(bytes).ok_or("E_LIMIT: staged inline extent")?,streamed))}
                })?;
                let emitted=inline.checked_add(streamed.max(outcome.receipt["accounting"]["streamedOutputBytes"].as_u64().unwrap_or(0)))
                    .ok_or("E_LIMIT: actual task spool and inline output")?;
                observation.output_bytes=Some(emitted);
                b.output_bytes+=emitted.min(stage.output_bytes);
                if emitted>stage.output_bytes{return Err("E_INTEGRITY: task callback exceeded admitted output bytes".into());}
                if stage_cancel.load(Ordering::Acquire){Err(watchdog.reason().unwrap_or_else(||"E_CANCELLED: task stage".into()).into())}
                else{
                    let timing=timing?;
                    b.with_task_cancellation(stage_cancel.as_ref(),|b|journal.complete(&lease,outcome,timing,&a,b))
                        .map_err(|error|if error.to_string().starts_with("E_CANCELLED:"){
                            watchdog.reason().map(Into::into).unwrap_or(error)
                        }else{error})
                }
            }
            Err(error)=>{
                let measured=operative::sandbox::failed_work(error.as_ref());
                if let Some((work,reads))=measured{observation.work=Some(work);observation.read_bytes=Some(reads);}
                if let Some(child)=child{observation.read_bytes=Some(child.used());}
                settle_stage_work(b,&stage,measured,child)?;
                // The failed adapter has no authenticated output receipt.
                // Its admitted spool+inline allowance is not recycled here.
                b.output_bytes+=stage.output_bytes;
                Err(error)
            },
        };
        watchdog.stop();response
    })();
    match execution{
        Ok(state)=>Ok(json!({"status":state.status,"task":state,"stageExecuted":true,"canonicalPublication":false,"budget":b.receipt()})),
        Err(error)=>{
            b.limits=total;
            let cleanup_cancel=AtomicBool::new(false);
            let shared=b.read_meter();
            let mut cleanup=match shared.as_ref(){Some(reads)=>Budget::with_reads(cleanup_limits,&cleanup_cancel,reads.clone()),
                None=>Budget::new(cleanup_limits,&cleanup_cancel)};
            let reason=json!({"error":error.to_string(),"unpublishedOutputs":"discarded","retry":"explicit resume or rebase"});
            let stopped=journal.abandon_observed(&lease,&reason,&observation,&mut cleanup);
            b.record_observed(cleanup.work,cleanup.read_bytes,shared.is_some())?;
            match stopped{Ok(state)=>Ok(json!({"status":state.status,"task":state,"incomplete":true,"reason":reason,
                "canonicalPublication":false,"budget":b.receipt()})),
                Err(cleanup_error)=>Err(format!("E_PENDING: stage stopped ({error}); durable cleanup requires recovery ({cleanup_error})").into())}
        }
    }
}
pub(crate) fn settle_stage_work(b:&mut Budget<'_>,stage:&Limits,observed:Option<(u64,u64)>,child:Option<&operative::ReadMeter>)->Result<()>{
    let (work,reported)=observed.unwrap_or((stage.work,stage.read_bytes));
    let reads=child.map_or(reported,operative::ReadMeter::used);
    // Sources debit the bounded child (and therefore the shared ancestor,
    // when it exists) before doing I/O. Only mirror that debit locally here.
    b.record_observed(work.min(stage.work),reads.min(stage.read_bytes),child.is_some()&&b.read_meter().is_some())?;
    if work>stage.work||reads>stage.read_bytes||
        (child.is_some()&&observed.is_some()&&reported!=reads){
        return Err("E_INTEGRITY: task callback exceeded or misreported admitted work or reads".into());
    }
    Ok(())
}

#[cfg(test)]
mod future_aggregate_stage_fixtures{
    use super::*;
    #[test]fn cancelled_or_unreadable_stage_receipts_cannot_refund_resource_spend()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        b.charge(111,13)?;
        let mut stage=Limits::default();stage.work=100;stage.read_bytes=200;
        cancel.store(true,Ordering::Release);
        settle_stage_work(&mut b,&stage,Some((5,11)),None)?;
        assert_eq!((b.work,b.read_bytes),(116,24));
        assert!(settle_stage_work(&mut b,&stage,Some((101,23)),None).is_err());
        assert_eq!((b.work,b.read_bytes),(216,47));
        settle_stage_work(&mut b,&stage,None,None)?;
        assert_eq!((b.work,b.read_bytes),(316,247));
        Ok(())
    }
    #[test]fn stage_read_grant_debits_the_live_ancestor_before_io_and_settles_once()->Result<()>{
        let cancel=AtomicBool::new(false);let mut limits=Limits::default();limits.read_bytes=20;
        let shared=Arc::new(operative::ReadMeter::new(20));
        let mut b=Budget::with_reads(limits.clone(),&cancel,shared.clone());
        b.charge(0,7)?;
        let child=b.nested_read_meter(15);child.reserve(11)?;
        assert!(child.reserve(3).is_err());
        assert_eq!((b.read_bytes,child.used(),shared.used()),(7,11,18));
        settle_stage_work(&mut b,&limits,Some((4,11)),Some(&child))?;
        assert_eq!((b.work,b.read_bytes,shared.used()),(4,18,18));
        Ok(())
    }

}
