//! Low-cost ordinary operations enter the same authenticated task/experience
//! path when the opening host has assigned a learning trigger. This does not
//! replace the owned operation, reinterpret its inputs or certify its result.
//! The exact request and seed survive restart; inference feedback and eventual
//! canonical memory remain distinct from independent competence promotion.
use super::*;
use operative::tasks::{Entry,Journal,Pin,Policy,Resources,SeedStream,StageCall,StageClock,TaskSpec,Watchdog};

const CONTEXT:&str="asterion.direct-invocation-context/1";

pub(super) fn is_direct(spec:&TaskSpec)->bool{spec.context["schema"]==CONTEXT}

/// Deterministic UI actions use a SHA-256 seed string; explicit callers may
/// supply its exact 32 octets. Both denote the same runtime stream. Do not
/// hash a supplied seed again or substitute host entropy during recovery.
pub(super) fn decode_seed(value:Option<&Value>)->Result<[u8;32]>{
    match value.filter(|value|!value.is_null()){
        None=>Ok([0;32]),
        Some(Value::String(value))=>decode_hex::<32>(value),
        Some(value)=>Ok(serde_json::from_value::<[u8;32]>(value.clone())?),
    }
}

/// Creator requests retain the user's numerical seed. Derive a stable
/// sandbox stream without altering the file-visible authored value.
pub(super) fn authored_seed(value:&Value)->Result<Value>{
    if let Some(number)=value.as_u64(){return Ok(json!(operative::digest("native-authored-request-seed/1",&json!(number))?));}
    decode_seed(Some(value))?;Ok(value.clone())
}

pub(super) fn operation_seed(call:&StageCall)->Result<Option<[u8;32]>>{
    if !is_direct(&call.spec){return Ok(None);}
    let context=&call.spec.context;
    if call.stage!=1||call.prior.stage!=0||call.spec.continuation_protocol.is_some()||
        context["receiver"]["namespace"]!=call.spec.entry.namespace||
        context["receiver"]["revision"]!=call.spec.entry.revision||
        context["operation"]!=call.spec.entry.operation||
        context["inputsDigest"]!=operative::digest("direct-native-input",&call.spec.request)?{
        return Err("E_INTEGRITY: remembered direct invocation changed its frozen call".into());
    }
    let seed=decode_seed(context.get("operationSeed"))?;
    let retained=call.prior.streams.get("entry").ok_or("E_CONTEXT: direct invocation seed stream")?;
    if retained.counter!=0||retained.seed!=hex(&seed){return Err("E_INTEGRITY: direct invocation seed identity changed".into());}
    Ok(Some(seed))
}

fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}

impl NativeSession{
    /// Only opening-host policy chooses an operation's source partition and
    /// memory rights. Ordinary UI requests cannot supply or widen this policy.
    pub(super) fn direct_experience_enabled(&self,q:&Value)->bool{
        !self.foreign_request(q)&&self.task_runtime.as_ref().and_then(|host|host.get("directExperience"))
            .and_then(|values|q["operation"].as_str().and_then(|name|values.get(name))).is_some()
    }
    fn direct_assignment(&self,operation:&str,retention_only:bool)->Result<Value>{
        let host=self.task_runtime.as_ref().ok_or("E_CAPABILITY: actual host task/memory capability")?;
        if retention_only{
            if host["taskGrant"]!=true||host["executionAuthorized"]!=true||host["directRetention"]!=true||
                !self.compute||self.edit||self.output_only||
                !matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Executable(1..=9))){
                return Err("E_PERMISSION: exact read-only ordinary production retention required".into());
            }
            return Ok(json!({"schema":"asterion.direct-retention-policy/1","trigger":"ordinary-output-retention",
                "publishMemory":false,"learning":Value::Null}));
        }
        if host["taskGrant"]!=true||host["experienceGrant"]!=true||host["executionAuthorized"]!=true||!self.compute||self.output_only{
            return Err("E_PERMISSION: host has not granted ordinary-operation experience capture".into());
        }
        let selected=host["directExperience"].get(operation).filter(|value|value.is_object())
            .ok_or("E_PERMISSION: no preassigned learning trigger for this actual operation")?;
        if selected["schema"]!="asterion.direct-experience-policy/1"||selected["trigger"].as_str().is_none_or(str::is_empty)||
            !selected["learning"].is_object()||!selected["publishMemory"].is_boolean(){
            return Err("E_TYPE: complete direct experience trigger, source assignment and publication policy required".into());
        }
        if selected["publishMemory"]==true&&(!self.edit||self.signing.is_none()){
            return Err("E_PERMISSION: portable memory requires this file owner's actual publication authority".into());
        }
        Ok(selected.clone())
    }
    fn direct_scope(&self,spec:&TaskSpec)->Result<()> {
        if !is_direct(spec)||spec.context["caller"]!=self.caller||spec.entry.namespace!=self.source.namespace()||
            spec.context["receiver"]["namespace"]!=spec.entry.namespace||spec.context["receiver"]["revision"]!=spec.entry.revision{
            return Err("E_PERMISSION: ordinary experience belongs to another receiver or host caller".into());
        }
        if spec.entry.revision!=self.source.revision(){return Err("E_STALE: restore the exact invocation revision before resuming its ordinary work".into());}
        let assignment=self.direct_assignment(&spec.entry.operation,spec.context["retentionOnly"]==true)?;
        if spec.context["directPolicyDigest"]!=operative::digest("direct-experience-policy",&assignment)?{
            return Err("E_PERMISSION: the opening host's learning assignment changed after execution was assigned".into());
        }
        Ok(())
    }
    fn direct_submit(&mut self,invocation:&Value,retention_only:bool,b:&mut Budget<'_>)->Result<String>{
        if self.foreign_request(invocation){return Err("E_PERMISSION: a receiver cannot publish another file's experience".into());}
        if invocation.get("revision").is_some_and(|pin|pin!=self.source.revision()&&pin!="self"){
            return Err("E_STALE: direct experience source revision".into());
        }
        let operation=operative::field(invocation,"operation")?.to_owned();
        let assignment=self.direct_assignment(&operation,retention_only)?;
        let export=self.source.reader.manifest().manifest.exports.get(&operation)
            .ok_or("E_UNAVAILABLE: observed ordinary operation needs its actual signed export")?.clone();
        let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: ordinary experience mechanism")?;
        let payload=&record["payload"];
        let contract:operative::contracts::Contract=serde_json::from_value(payload["contract"].clone())?;
        if !contract.effects.is_empty()||payload.get("continuationProtocol").is_some_and(|value|!value.is_null()){
            return Err("E_CAPABILITY: direct feedback uses an ordinary pure operation; continuation work uses its existing task interface".into());
        }
        if !invocation["inputs"].is_object(){return Err("E_TYPE: exact ordinary operation inputs".into());}
        operative::contracts::require_all(&contract.preconditions,&invocation["inputs"],b)?;
        let seed=if retention_only&&invocation["seed"].as_u64().is_some(){
            // The authored numeric seed remains unchanged in the actual
            // named input. Only its sandbox stream needs exact 32 octets.
            decode_seed(Some(&authored_seed(&invocation["seed"])?))?
        }else{decode_seed(invocation.get("seed"))?};
        let mut host=self.action_task_host(b)?;
        host["learning"]=assignment["learning"].clone();
        let mut context=json!({"schema":CONTEXT,"caller":self.caller,"receiver":{"namespace":self.source.namespace(),"revision":self.source.revision()},
            "operation":operation,"operationSeed":seed,"inputsDigest":operative::digest("direct-native-input",&invocation["inputs"])?,
            "directPolicyDigest":operative::digest("direct-experience-policy",&assignment)?,"trigger":assignment["trigger"],
            "publishMemory":assignment["publishMemory"],"selection":invocation["selection"],"task":invocation["task"]});
        if retention_only{context["retentionOnly"]=json!(true);}
        self.bind_experience_assignment(&mut context,&host,b)?;
        context["transientInputs"]=self.capture_task_inputs(&invocation["inputs"],b)?;
        let(descriptors,input_files)=self.task_source_inputs(b)?;context["inputFiles"]=descriptors;
        context["clips"]=json!(self.clips.lock().map_err(|_|"E_INTERNAL: actual direct experience clip registry")?.iter()
            .filter(|((receiver,pin,_,_),_)|receiver==self.source.namespace()&&pin==self.source.revision())
            .map(|((_,_,namespace,revision),policy)|Ok(json!({"namespace":namespace,"revision":revision,
                "manifestChunk":self.source_at(namespace,revision)?.manifest().chunk_digest()?.to_string(),"policy":policy})))
            .collect::<Result<Vec<_>>>()?);
        let mut selected=self.pinned_sources.clone();selected.insert((self.source.namespace().into(),self.source.revision().into()),self.source.reader.clone());
        let pins=selected.iter().map(|((namespace,revision),reader)|Ok(Pin{namespace:namespace.clone(),revision:revision.clone(),
            manifest:reader.manifest().chunk_digest()?.to_string(),roots:if reader.manifest().manifest.exports.is_empty(){
                reader.manifest().manifest.required_roots(false).iter().map(ToString::to_string).collect()
            }else{reader.manifest().manifest.exports.values().map(|export|export.closure.to_string()).collect()}})).collect::<Result<Vec<_>>>()?;
        let mut resources:Resources=serde_json::from_value(host["resources"].clone())?;
        // Admission, actual execution, and persistence spend one outer grant.
        // Reserve room for the second durable copy and checkpoint inspection.
        resources.work=resources.work.min(b.limits.work.saturating_sub(b.work)/2);
        resources.read_bytes=resources.read_bytes.min(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);
        resources.output_bytes=resources.output_bytes.min(b.limits.output_bytes.saturating_sub(b.output_bytes)/3);
        resources.memory_bytes=resources.memory_bytes.min(self.available_memory()?).min(b.limits.memory_bytes);
        let mut nonce=[0u8;16];getrandom::fill(&mut nonce).map_err(|error|format!("E_ENTROPY: direct task identity: {error}"))?;
        let id=format!("direct-{}",hex(&nonce));
        let spec=TaskSpec{protocol:"asterion.task/1".into(),id:id.clone(),entry:Entry{namespace:self.source.namespace().into(),revision:self.source.revision().into(),
                operation,mechanism:export.object.to_string(),body:operative::field(&payload["body"],"chunk")?.into(),contract:export.contract.to_string(),closure:export.closure.to_string()},
            request:invocation["inputs"].clone(),context,pins,streams:BTreeMap::from([("entry".into(),SeedStream{seed:hex(&seed),counter:0})]),
            numeric_policy:json!(contract.numeric_policy),dependencies:Vec::new(),priority:0,resources,continuation_protocol:None,rebase:None};
        self.direct_scope(&spec)?;
        let policy=host.get("schedulerPolicy").map(|value|serde_json::from_value::<Policy>(value.clone())).transpose()?.unwrap_or_default();
        let mut journal=Journal::open(operative::field(&host,"journal")?,policy,true,b)?;
        let submitted=journal.submit_with_inputs(spec,&input_files,&crate::native_tasks::NativeAdmission::new(&host)?,b)?;
        if submitted.status!="queued"{return Err(format!("E_PENDING: direct invocation {id} retained with status {}",submitted.status).into());}
        Ok(id)
    }
    fn direct_execute(&mut self,id:&str,b:&mut Budget<'_>,cancel:Arc<AtomicBool>,recover:bool)->Result<Value>{
        let mut host=self.action_task_host(b)?;
        let policy=host.get("schedulerPolicy").map(|value|serde_json::from_value::<Policy>(value.clone())).transpose()?.unwrap_or_default();
        let mut journal=Journal::open(operative::field(&host,"journal")?,policy,true,b)?;
        let spec=journal.specification(id,b)?;self.direct_scope(&spec)?;
        self.restore_task_sources(&journal,&spec,b,&cancel)?;host=self.action_task_host(b)?;
        let admission=crate::native_tasks::NativeAdmission::new(&host)?;
        if recover{journal.recover_task(id,&admission,b)?;let state=journal.state(id,b)?;
            if state["task"]["status"]=="paused"{journal.resume(id,&admission,b)?;}}
        let state=journal.state(id,b)?;
        if state["task"]["status"]=="completed"{return self.direct_result(&journal,&spec,b,cancel);}
        if spec.resources.work>b.limits.work.saturating_sub(b.work)||spec.resources.read_bytes>b.limits.read_bytes.saturating_sub(b.read_bytes)||
            spec.resources.output_bytes>b.limits.output_bytes.saturating_sub(b.output_bytes)||spec.resources.memory_bytes>self.available_memory()?{
            return Err(format!("E_RESOURCE_EXHAUSTED: direct invocation {id} retains its original execution reservation").into());
        }
        let attempt=journal.claim_task(operative::field(&host,"worker")?,id,&admission,b)?;
        let Some(lease)=attempt.lease else{return Err(format!("E_PENDING: direct invocation {id} is not runnable: {}",json!(attempt.pending)).into());};
        // A stage's independent byte meter is reconciled into the outer
        // meter once. Reserving then subtracting only the outer receipt used
        // to leave a shared ReadMeter charged for unread bytes.
        let mut stage=spec.resources.limits();
        if stage.work>b.limits.work.saturating_sub(b.work)||stage.read_bytes>b.limits.read_bytes.saturating_sub(b.read_bytes){
            return Err("E_RESOURCE_EXHAUSTED: direct stage work or reads after claim".into());
        }
        let retained=spec.resident_bytes()?.checked_add(crate::native_program::value_bytes(&host,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: retained host specification during ordinary execution")?;
        let memory=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: direct execution and retained specification")?;
        stage.memory_bytes=stage.memory_bytes.min(memory);
        b.output_bytes=b.output_bytes.checked_add(spec.resources.output_bytes).filter(|bytes|*bytes<=b.limits.output_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: direct operation output reservation")?;
        let stage_cancel=Arc::new(AtomicBool::new(cancel.load(Ordering::Acquire)));
        let clock=StageClock::start()?;
        let mut watchdog=Watchdog::start(PathBuf::from(operative::field(&host,"journal")?),&lease.call,cancel.clone(),stage_cancel.clone())?;
        let reads=b.nested_read_meter(stage.read_bytes);
        let returned=self.task_stage(&host,&lease.call,stage_cancel.clone(),&stage,reads.clone());
        let timing=clock.elapsed();
        let result=(||->Result<()> {
            let observed=match &returned{Ok(outcome)=>Some((outcome.work,outcome.read_bytes)),
                Err(error)=>operative::sandbox::failed_work(error.as_ref())};
            crate::native_tasks::settle_stage_work(b,&stage,observed,Some(&reads))?;
            let outcome=returned?;
            let streamed=outcome.receipt["accounting"]["streamedOutputBytes"].as_u64().ok_or("E_EVIDENCE: actual ordinary streamed-output accounting")?;
            let content=outcome.outputs.iter().try_fold(0u64,|sum,output|->Result<u64>{sum.checked_add(output.extent()?).ok_or_else(||"E_LIMIT: direct output extent".into())})?;
            let inline=outcome.outputs.iter().try_fold(0u64,|sum,output|->Result<u64>{sum.checked_add(output.bytes.len()as u64).ok_or_else(||"E_LIMIT: direct inline output extent".into())})?;
            let emitted=inline.checked_add(streamed.max(content.checked_sub(inline).ok_or("E_INVARIANT: direct output byte accounting")?))
                .ok_or("E_LIMIT: actual direct output and abandoned spool growth")?;
            if outcome.work>spec.resources.work||outcome.read_bytes>spec.resources.read_bytes||emitted>spec.resources.output_bytes{
                return Err("E_EVIDENCE: ordinary operation returned an out-of-grant resource observation".into());
            }
            b.output_bytes-=spec.resources.output_bytes-emitted;
            if stage_cancel.load(Ordering::Acquire){return Err("E_CANCELLED: remembered ordinary operation".into());}
            b.with_memory_cap(memory,|b|journal.complete(&lease,outcome,timing?,&admission,b))?;Ok(())
        })();
        watchdog.stop();
        if let Err(error)=result{
            // The last immutable checkpoint and exact source pins remain.
            // Recovery revokes the old fence before any retry can publish.
            if !cancel.load(Ordering::Acquire){let _=journal.abandon(&lease,&json!({"error":error.to_string(),"origin":"direct-invocation","uncheckpointedWork":"discarded"}),b);}
            return Err(format!("E_PENDING: direct invocation {id} stopped; its checkpoint is retained ({error})").into());
        }
        self.direct_result(&journal,&spec,b,cancel)
    }
    fn direct_result(&mut self,journal:&Journal,spec:&TaskSpec,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.direct_scope(spec)?;
        let restored=self.restore_task_invocation(journal,spec,&json!({}),b,&cancel)?;
        let checkpoint=restored.invocation["taskCheckpoint"].clone();
        let held=restored.buffers.values().try_fold(crate::native_program::value_bytes(&restored.invocation,b.limits.memory_bytes,0)?,|sum,buffer|->Result<u64>{
            sum.checked_add(buffer.resident_bytes()?).and_then(|bytes|bytes.checked_add(512)).ok_or_else(||"E_LIMIT: restored ordinary result retention".into())})?;
        let restore_memory=self.reserve_external(held)?;
        let mut memory=json!({"task":spec.id,"checkpoint":checkpoint,"assignedBeforeExecution":true,"trigger":spec.context["trigger"],
            "state":"authenticated-operation-remembering-pending","independentAcceptance":false,"canonicalPublication":false});
        if spec.context["publishMemory"]==true{
            let expected=self.source.revision().to_owned();
            let published=self.experience(&json!({"operation":"capture","task":spec.id,"stage":1,"expected":expected,"publicationGrant":true}),b,cancel.clone());
            match published{
                Ok(receipt)=>{memory["state"]=json!(if receipt["published"]==true{"remembered-operational-feedback"}else{"memory-publication-pending"});memory["publication"]=receipt;},
                Err(error)=>{memory["captureError"]=json!(error.to_string());memory["state"]=json!("authenticated-operation-memory-capture-pending");}
            }
        }
        drop(restore_memory);
        // A successful memory append may advance the owning file. Accept the
        // already authenticated result afterwards, so its immutable original
        // revision receives a real historical output view and exact handles.
        let mut result=self.accept_restored_production_metered(&restored,b,&cancel)?;
        if spec.context["retentionOnly"]==true{
            result["retainedDirectOutput"]=json!({"schema":"asterion.retained-direct-output/1",
                "task":spec.id,"checkpoint":checkpoint,"canonicalPublication":false,"learningPerformed":false});
        }else{result["operationalMemory"]=memory;}
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    pub(super) fn observe_direct_invocation(&mut self,invocation:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let retained=crate::native_program::value_bytes(invocation,b.limits.memory_bytes,0)?.checked_mul(3).and_then(|bytes|bytes.checked_add(65536))
            .filter(|bytes|*bytes<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: direct request and immutable task capture")?;
        let _request=self.reserve_external(retained)?;b.charge(retained.div_ceil(32)+1,0)?;
        let id=self.direct_submit(invocation,false,b)?;self.direct_execute(&id,b,cancel,false)
    }
    /// Only the actual signed ordinary action dispatcher calls this path.
    /// The public experience "observe" entry cannot use this host grant.
    pub(super) fn retain_direct_invocation(&mut self,invocation:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let retained=crate::native_program::value_bytes(invocation,b.limits.memory_bytes,0)?.checked_mul(3).and_then(|bytes|bytes.checked_add(65536))
            .filter(|bytes|*bytes<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: exact ordinary output request capture")?;
        let _request=self.reserve_external(retained)?;b.charge(retained.div_ceil(32)+1,0)?;
        let id=self.direct_submit(invocation,true,b)?;self.direct_execute(&id,b,cancel,false)
    }
    fn retained_direct_list(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let host=self.action_task_host(b)?;
        if host["directRetention"]!=true||!self.compute||self.edit||self.output_only{
            return Err("E_PERMISSION: exact ordinary output-retention list required".into());
        }
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let limit=u32::try_from(q["limit"].as_u64().unwrap_or(16).min(u64::from(policy.queue_scan)))?;
        // Roster initialization is the existing trusted private journal
        // authority, not a native file mutation or a production action.
        let journal=Journal::open(operative::field(&host,"journal")?,policy,true,b)?;
        let page=journal.list(q["after"].as_u64(),limit,b)?;
        let rows=page["tasks"].as_array().ok_or("E_TYPE: exact retained output page")?;
        let mut tasks=Vec::new();
        for row in rows{
            b.check()?;
            let spec=journal.specification(operative::field(row,"id")?,b)?;
            if spec.context["retentionOnly"]!=true{continue;}
            self.direct_scope(&spec)?;
            tasks.push(row.clone());
        }
        let value=json!({"schema":"asterion.retained-direct-output-page/1","namespace":self.source.namespace(),
            "revision":self.source.revision(),"tasks":tasks,"after":page["after"],"complete":rows.len()<limit as usize});
        b.output(&value)?;Ok(value)
    }
    pub(super) fn direct_experience(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        match operative::field(q,"operation")?{
            "observe"=>self.observe_direct_invocation(&q["invocation"],b,cancel),
            "retainedOutputList"=>self.retained_direct_list(q,b),
            "observeResume"=>self.direct_execute(operative::field(q,"task")?,b,cancel,true),
            "observeState"|"observeResult"=>{
                let host=self.action_task_host(b)?;
                let policy=host.get("schedulerPolicy").map(|value|serde_json::from_value::<Policy>(value.clone())).transpose()?.unwrap_or_default();
                let journal=Journal::open(operative::field(&host,"journal")?,policy,false,b)?;
                let spec=journal.specification(operative::field(q,"task")?,b)?;self.direct_scope(&spec)?;
                if q["operation"]=="observeState"{journal.state(&spec.id,b)}else{
                    self.restore_task_sources(&journal,&spec,b,&cancel)?;self.direct_result(&journal,&spec,b,cancel)
                }
            },
            _=>Err("E_UNSUPPORTED: direct experience operation".into()),
        }
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn call()->StageCall{
        let seed=[0x92u8;32];let owner="00000000-0000-4000-8000-000000000001";let revision="a".repeat(64);
        let request=json!({"subject":{"name":"exact input","observed":null},"seed":"an ordinary domain field"});
        let context=json!({"schema":CONTEXT,"receiver":{"namespace":owner,"revision":revision},"operation":"produce",
            "operationSeed":seed,"inputsDigest":operative::digest("direct-native-input",&request).unwrap()});
        let resources=Resources{work:100000,memory_bytes:32<<20,read_bytes:32<<20,output_bytes:8<<20,wall_nanos:1_000_000_000,cpu_nanos:1_000_000_000};
        let streams=BTreeMap::from([("entry".into(),SeedStream{seed:hex(&seed),counter:0})]);
        let spec=TaskSpec{protocol:"asterion.task/1".into(),id:"actual-direct".into(),entry:Entry{namespace:owner.into(),revision,
            operation:"produce".into(),mechanism:format!("{owner}:00000000-0000-4000-8000-000000000002"),body:"b".repeat(64),contract:"c".repeat(64),closure:"d".repeat(64)},
            request,context,pins:Vec::new(),streams:streams.clone(),numeric_policy:json!("deterministic"),dependencies:Vec::new(),priority:0,
            resources:resources.clone(),continuation_protocol:None,rebase:None};
        let prior=operative::tasks::Checkpoint{protocol:"asterion.task-checkpoint/1".into(),task_spec:"e".repeat(64),stage:0,previous:None,
            phase:"start".into(),native_state:Value::Null,continuation:Value::Null,streams,dependency_fingerprints:BTreeMap::new(),
            artifacts:Vec::new(),receipt:"f".repeat(64),numeric_policy:"0".repeat(64),execution_status:"pending".into()};
        StageCall{spec,spec_digest:"e".repeat(64),prior,checkpoint_digest:"1".repeat(64),stage:1,fence:1,idempotence_key:"2".repeat(64),
            dependency_fingerprints:BTreeMap::new(),artifacts:BTreeMap::new(),resources}
    }
    #[test]
    fn action_digest_and_explicit_octets_select_the_same_stream(){
        let seed=[0x92u8;32];assert_eq!(decode_seed(Some(&json!(hex(&seed)))).unwrap(),seed);
        assert_eq!(decode_seed(Some(&json!(seed))).unwrap(),seed);assert_eq!(decode_seed(None).unwrap(),[0;32]);
        assert!(decode_seed(Some(&json!("9200"))).is_err());assert!(decode_seed(Some(&json!(vec![257;32]))).is_err());
        assert!(decode_seed(Some(&json!("zz".repeat(32)))).is_err());
    }
    #[test]
    fn numerical_creator_seed_preserves_explicit_streams_and_is_recoverable(){
        let original=json!(42u64);let first=authored_seed(&original).unwrap();
        assert_eq!(original,json!(42));assert_eq!(first,authored_seed(&original).unwrap());
        assert_ne!(first,authored_seed(&json!(43u64)).unwrap());assert!(decode_seed(Some(&first)).is_ok());
        let explicit=json!(vec![9u8;32]);assert_eq!(authored_seed(&explicit).unwrap(),explicit);
        assert_eq!(authored_seed(&first).unwrap(),first);assert!(authored_seed(&json!(-1)).is_err());
    }
    #[test]
    fn recovery_preserves_the_original_stream_without_adding_input_roles(){
        let first=call();let mut recovered=first.clone();recovered.fence=73;
        assert_eq!(operation_seed(&first).unwrap(),Some([0x92;32]));
        assert_eq!(operation_seed(&first).unwrap(),operation_seed(&recovered).unwrap());
        assert_eq!(first.spec.request,recovered.spec.request);
        assert!(first.spec.request.get("namespace").is_none());
        assert_eq!(first.spec.request["seed"],"an ordinary domain field");
    }
    #[test]
    fn altered_call_cannot_reuse_a_remembered_seed_or_before_state(){
        let first=call();
        let mut changed=first.clone();changed.spec.request["subject"]["observed"]=json!(true);assert!(operation_seed(&changed).is_err());
        let mut changed=first.clone();changed.spec.entry.operation="another".into();assert!(operation_seed(&changed).is_err());
        let mut changed=first.clone();changed.prior.streams.get_mut("entry").unwrap().counter=1;assert!(operation_seed(&changed).is_err());
        let mut changed=first.clone();changed.spec.context["operationSeed"]=json!(vec![0;32]);assert!(operation_seed(&changed).is_err());
        let mut changed=first.clone();changed.spec.continuation_protocol=Some("asterion.continuation/1".into());assert!(operation_seed(&changed).is_err());
        let mut changed=first;changed.stage=2;assert!(operation_seed(&changed).is_err());
    }
}
