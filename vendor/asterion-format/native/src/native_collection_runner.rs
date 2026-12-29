//! Authenticated bounded collection stages, fair scheduling, independent
//! current-obligation reuse, actual K07 association CAS and final native sweep.
use super::*;

// A completed job is historical evidence, not continuing authority. A
// withdrawn or disputed association can retain its old pointer, maintenance
// and K01 bytes. Check the actual owner row, without falling back from an
// external withdrawal to the local mirror's earlier retained target.
fn current_association(row:&Value,external:bool,target:&Value,maintenance:&Value)->bool{
    let source=if external{&row["sourceRecord"]["payload"]}else{row};
    row.get("lifecycle").is_none_or(|v|v=="active")&&source.get("lifecycle").is_none_or(|v|v=="active")&&
        source["associationStatus"]=="associated"&&target.is_object()&&source["character"]==*target&&
        maintenance.is_object()&&source["maintenance"]==*maintenance
}
fn current_result(run:&str,item:&Value,result:&Value,target:&Value,record:&Value,taxonomy:&Value)->bool{
    let row=&record["payload"];
    result["run"]==run&&result["identity"]==item["identity"]&&result["sourceDigest"]==item["sourceDigest"]&&
        result["status"]==item["status"]&&result["phase"]=="associated"&&result["entry"]==item["source"]["object"]&&
        result["taxonomyNamespace"]==*taxonomy&&target["taxonomy"]==*taxonomy&&target["independentAuthority"]==true&&
        target["canonicalIdentity"]==item["identity"]&&target["namespace"]==result["character"]["namespace"]&&
        record["type"]=="taxonomy:candidate"&&record["id"]==result["entry"]&&row["identity"]==item["identity"]&&
        current_association(row,result["externalAuthority"]==true,&result["character"],&result["maintenance"])
}

struct CollectionAdmission{owner:String,revision:String,path:PathBuf,scope:String,run:String,trust:TrustedKeys,now:u64}
impl CollectionAdmission{
    fn new(session:&NativeSession,run:&Value)->Result<Self>{Ok(Self{owner:session.source.namespace().into(),revision:session.source.revision().into(),path:session.path.clone(),
        scope:operative::field(run,"scope")?.into(),run:operative::field(run,"id")?.into(),trust:session.trust.as_ref().clone(),now:session.now})}
    fn native(&self,spec:&TaskSpec,require_live:bool)->Result<crate::native_tasks::NativeAdmission>{
        let mut trust=self.trust.clone();let mut files=BTreeMap::from([((self.owner.clone(),self.revision.clone()),json!({"namespace":self.owner,"revision":self.revision,"path":self.path}))]);
        for source in spec.context["collection"]["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: exact collection original source set")?{
            let dependency=&source["dependency"];let owner=NamespaceId::from_str(operative::field(dependency,"namespace")?)?;let revision=operative::field(dependency,"revision")?;
            let descriptor=&source["source"];
            let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
            if require_live&&(descriptor["notBefore"].as_u64().is_none_or(|time|time>now)||descriptor["expires"].as_u64().is_none_or(|time|time<=now)){return Err("E_REVOKED: collection original-source grant is not current".into());}
            for key in source["publicKeys"].as_array().ok_or("E_AUTHORITY: actual original source public authority")?{
                let key=decode_hex::<32>(key.as_str().ok_or("E_TYPE: source public key")?)?;if trust.revoked.contains(&key){return Err("E_REVOKED: original source owner was revoked".into());}
                trust.keys.entry(owner).or_default().insert(key);
            }
            let epoch=source["minimumEpoch"].as_u64().ok_or("E_AUTHORITY: actual source epoch")?;let current=trust.minimum_epoch.entry(owner).or_default();*current=(*current).max(epoch);
            let value=json!({"namespace":owner.to_string(),"revision":revision,"path":dependency["path"]});
            if let Some(old)=files.insert((owner.to_string(),revision.into()),value.clone()){if old!=value{return Err("E_CONFLICT: one actual native pin has competing source locators".into());}}
        }
        let mut q=trust_value(&trust);q["files"]=json!(files.values().collect::<Vec<_>>());crate::native_tasks::NativeAdmission::new(&q)
    }
}
fn renewal_projection(spec:&TaskSpec)->Result<Value>{
    let mut row=serde_json::to_value(spec)?;
    row["rebase"]=Value::Null;row["context"]["hostAuthority"]=Value::Null;
    Ok(row)
}
fn renewal_body(previous:&TaskSpec,prior:&Checkpoint,prior_digest:&str,next:&TaskSpec)->Result<Value>{
    Ok(json!({"schema":"asterion.collection-source-renewal/1","previousTask":previous.id,"previousSpec":prior.task_spec,
        "previousCheckpoint":prior_digest,"nextTask":next.id,"nextSpecDigest":operative::digest("collection-renewed-task",&renewal_projection(next)?)?,
        "identity":previous.context["collection"]["identity"],"run":previous.context["collection"]["run"],"sourceDigest":previous.context["collection"]["sourceDigest"],
        "reason":"expired-original-grant","reuseUnadmittedOutput":false}))
}
fn same_collection_renewal(previous:&TaskSpec,next:&TaskSpec)->Result<()>{
    let old=task_body(previous);let new=task_body(next);
    for key in ["run","scope","identity","sourceDigest","entry","requestDigest","targetAuthority"]{
        if old[key]!=new[key]{return Err(format!("E_REBASE_REQUIRED: renewed grant changed frozen collection {key}").into());}
    }
    if previous.entry.namespace!=next.entry.namespace||previous.entry.revision!=next.entry.revision||
        previous.entry.operation!=next.entry.operation||previous.entry.mechanism!=next.entry.mechanism||
        previous.entry.body!=next.entry.body||previous.entry.closure!=next.entry.closure||
        previous.entry.contract!=next.entry.contract||previous.request!=next.request||
        previous.numeric_policy!=next.numeric_policy||serde_json::to_value(&previous.pins)?!=serde_json::to_value(&next.pins)?||
        serde_json::to_value(&previous.streams)?!=serde_json::to_value(&next.streams)?||
        serde_json::to_value(&previous.resources)?!=serde_json::to_value(&next.resources)?{
        return Err("E_REBASE_REQUIRED: renewed original rights cannot change computation, source pins, seeds or construction request".into());
    }
    let old_rows=old["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: previous original source grants")?;
    let new_rows=new["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: renewed original source grants")?;
    if old_rows.len()!=new_rows.len()||old_rows.is_empty(){return Err("E_REBASE_REQUIRED: renewed source set differs from admitted originals".into());}
    for (a,z) in old_rows.iter().zip(new_rows){
        if ["owner","root","sourceDigest","dependency","claimsCanonicalTruth"].iter().any(|key|a[*key]!=z[*key])||
            super::source::stable_descriptor(&a["source"])!=super::source::stable_descriptor(&z["source"]){
            return Err("E_REBASE_REQUIRED: renewed original descriptor or signed native byte root changed".into());
        }
    }
    let mut a=old["construction"].clone();let mut z=new["construction"].clone();
    a["evidence"]=Value::Null;z["evidence"]=Value::Null;
    if a!=z{return Err("E_REBASE_REQUIRED: a source-rights renewal cannot change Creator policy or independent reviewer".into());}
    Ok(())
}
impl Admission for CollectionAdmission{
    fn validate(&self,spec:&TaskSpec,prior:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{
        if spec.continuation_protocol.as_deref()!=Some(tasks::HOST_COLLECTION_PROTOCOL)||spec.entry.namespace!=self.owner||spec.entry.revision!=self.revision||
            spec.context["collection"]["run"]!=self.run||spec.context["collection"]["scope"]!=self.scope||spec.context["collection"]["job"]!=spec.id||
            spec.context["collection"]["requestDigest"].as_str().is_none(){
            return Err("E_PERMISSION: collection task is outside this exact host/source continuation authority".into());
        }
        let extent=spec.resident_bytes()?.checked_mul(4).and_then(|n|n.checked_add(65536))
            .ok_or("E_LIMIT: collection admission source projections")?;
        let scratch=b.limits.memory_bytes.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: collection admission and retained task")?;
        b.charge(extent.div_ceil(32)+1,0)?;
        b.with_memory_cap(scratch,|b|{
            if spec.context["collection"]["requestDigest"]!=operative::digest("native-creator-work-request",&spec.request)?{
                return Err("E_INTEGRITY: captured collection construction request digest".into());
            }
            let mut body=serde_json::to_value(spec)?;body["context"]["hostAuthority"]=Value::Null;
            let admitted=verify(&spec.context["hostAuthority"],&self.owner,"native-collection-task",&self.trust,b)?;
            if admitted!=body{return Err("E_INTEGRITY: the host collection task differs from its authenticated work item".into());}
            let native=self.native(spec,prior.is_none_or(|p|!matches!(p.phase.as_str(),"association"|"cleanup"|"complete")))?;let mut inference=spec.clone();inference.continuation_protocol=None;
            native.validate(&inference,prior,b)
        })
    }
    fn rebase(&self,previous:&TaskSpec,checkpoint:&Checkpoint,next:&TaskSpec,b:&mut Budget<'_>)->Result<()>{
        let rebase=next.rebase.as_ref().ok_or("E_REBASE: explicit collection renewal")?;
        if rebase.reason!="expired-original-grant"||rebase.task!=previous.id||rebase.spec!=checkpoint.task_spec||
            matches!(checkpoint.phase.as_str(),"association"|"cleanup"|"complete"|"rejected"|"conflict")||
            previous.id==next.id||task_body(previous)["run"]!=self.run||task_body(previous)["scope"]!=self.scope{
            return Err("E_REBASE_REQUIRED: renewal applies only to unfinished independently scoped construction".into());
        }
        let mut previous_body=serde_json::to_value(previous)?;previous_body["context"]["hostAuthority"]=Value::Null;
        if verify(&previous.context["hostAuthority"],&self.owner,"native-collection-task",&self.trust,b)?!=previous_body{
            return Err("E_INTEGRITY: previous collection task lost authenticated scope".into());
        }
        same_collection_renewal(previous,next)?;
        let expected=renewal_body(previous,checkpoint,&rebase.checkpoint,next)?;
        if verify(&rebase.authorization,&self.owner,"native-collection-source-renewal",&self.trust,b)?!=expected{
            return Err("E_AUTHORITY: renewed task requires the exact owner-signed predecessor and next specification".into());
        }
        self.validate(next,None,b)
    }
    fn outcome(&self,call:&StageCall,outcome:&StageOutcome,b:&mut Budget<'_>)->Result<()>{
        let receipt=verify(&outcome.receipt,&self.owner,"native-collection-stage",&self.trust,b)?;
        if receipt["task"]!=call.spec.id||receipt["spec"]!=call.spec_digest||receipt["stage"]!=call.stage||receipt["fence"]!=call.fence||
            receipt["idempotenceKey"]!=call.idempotence_key||receipt["phase"]!=outcome.phase||receipt["stateDigest"]!=operative::digest("native-collection-stage-state",&outcome.native_state)?||
            outcome.pure||!outcome.outputs.is_empty()||receipt["actualResources"]["work"].as_u64().is_some_and(|work|work>outcome.work){
            return Err("E_INTEGRITY: actual host collection stage receipt/phase/fence/resource binding changed".into());
        }Ok(())
    }
}
fn stopped(error:&dyn std::error::Error)->bool{["E_CANCELLED","E_RESOURCE_EXHAUSTED","E_LIMIT","E_PENDING"].iter().any(|prefix|error.to_string().starts_with(prefix))}
fn outcome_status(state:&Value)->StageStatus{match state["phase"].as_str(){
    Some("complete")=>StageStatus::Completed,Some("rejected"|"conflict")=>StageStatus::Failed,
    Some("association")if state["associationRebaseRequired"]==true=>StageStatus::Paused,_=>StageStatus::Yielded}}
pub(super) fn task_body(spec:&TaskSpec)->&Value{&spec.context["collection"]}

impl NativeSession{
    fn collection_record_problem(&self,journal:&mut Journal,run:&Value,item:&Value,status:&str,reason:&str,release:bool,b:&mut Budget<'_>)->Result<Value>{
        let body=json!({"run":run["id"],"identity":item["identity"],"sourceDigest":item["sourceDigest"],"phase":status,"reason":reason,"canonicalFactsChanged":false,"populationComplete":false});
        let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection result owner")?,"native-collection-result",&body,b)?;
        journal.collection_result(operative::field(run,"id")?,operative::field(item,"identity")?,status,&signed,release,None,b)
    }
    pub(super) fn collection_advance(&mut self,configuration:&Value,_authority:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let run_id=operative::field(run,"id")?;let admission=CollectionAdmission::new(self,run)?;
        // Only a bounded number of entry workspaces coexist. The frontier is
        // ordered and every live task gets its lowest-stage turn before any
        // already advanced task can monopolize the admitted population slots.
        for identity in journal.collection_frontier(run_id,b)?{
            let Some(_entry_lock)=journal.collection_lock(run_id,&identity)? else{continue};let item=journal.collection_entry(run_id,&identity,b)?;
            if item["status"]!="pending"{continue;}
            if item["source"]["lifecycle"]=="retired"{
                self.collection_record_problem(journal,run,&item,"retired","The actual canonical authority retains this retired identity; no Character construction is requested.",true,b)?;
                let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"identity":identity,"status":"retired","advanced":true});b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
            }
            if !journal.collection_reserve(run_id,&identity,integer(&configuration["creator"],"maximumJournalBytes")?,integer(&configuration["creator"],"maximumCandidateBytes")?.checked_add(160).ok_or("E_LIMIT: target ownership storage reservation")?,
                integer(configuration,"maximumWorkingBytes")?,integer(configuration,"maximumPublishedBytes")?,integer(configuration,"maximumActiveItems")?,b)?{break;}
            let prepared=(||->Result<TaskSpec>{
                let(current,_memory)=self.collection_taxonomy(configuration,None,false,b)?;
                let row=current.source.record("objects",operative::field(&item["source"],"object")?,b)?.ok_or("E_UNAVAILABLE: current canonical Character entry")?;
                if row["type"]!="taxonomy:candidate"||row["payload"]!=source_entry(&item["source"])?{return Err("E_CONFLICT: canonical entry changed since this immutable collection was enumerated".into());}
                self.collection_prepare(configuration,journal,run,&item,b,cancel)
            })();
            let spec=match prepared{
                Ok(spec)=>spec,
                Err(error)if !stopped(error.as_ref())=>{
                    let status=if error.to_string().starts_with("E_CONFLICT")||error.to_string().starts_with("E_IDENTITY"){"conflict"}else{"unavailable"};
                    self.collection_record_problem(journal,run,&item,status,&error.to_string(),true,b)?;
                    let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"identity":identity,"status":status,"reason":error.to_string(),"advanced":true,"populationComplete":false});
                    b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
                },Err(error)=>return Err(error),
            };
            let task=journal.submit(spec.clone(),&admission,b)?;journal.collection_bind_task(run_id,&identity,operative::field(&item,"sourceDigest")?,&task.id,b)?;
            let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"identity":identity,"status":task.status,"task":task.id,"phase":"prepared","advanced":true,"populationComplete":false});
            b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        }
        let Some(task)=journal.collection_next_task(run_id,b)? else{
            let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"status":"pending","advanced":false,"counts":journal.collection_counts(run_id,b)?,
                "enumerated":run["enumerated"],"reason":"No currently admissible queued item; enumerate, recover stopped items or provide the missing original/owner handoff.","populationComplete":false});b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        };
        let attempt=journal.claim_task(q["worker"].as_str().unwrap_or("native-collection"),&task,&admission,b)?;
        let Some(lease)=attempt.lease else{
            let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"status":"pending","task":task,"reasons":attempt.pending,"advanced":false});b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        };
        let resources=&lease.call.resources;
        // Keep an admitted independent remainder for scheduler persistence and
        // cleanup. An executing child never obtains a reset cumulative grant.
        if resources.work>b.limits.work.saturating_sub(b.work)/2||resources.read_bytes>b.limits.read_bytes.saturating_sub(b.read_bytes)/2||
            resources.output_bytes>b.limits.output_bytes.saturating_sub(b.output_bytes)/2{
            journal.abandon(&lease,&json!({"error":"The next native collection stage needs its complete execution and persistence resource slices."}),b)?;
            return Err("E_RESOURCE_EXHAUSTED: complete collection stage and durable persistence grant required".into());
        }
        // A stage checkpoint can become durable before its index is refreshed.
        // Leave this much memory/output available for its exact compact receipt.
        const REPORT_MEMORY:u64=16<<10;
        if b.limits.output_bytes.saturating_sub(b.output_bytes)<1024||b.limits.memory_bytes<REPORT_MEMORY{
            return Err("E_RESOURCE_EXHAUSTED: exact collection checkpoint receipt".into());
        }
        let memory=lease.call.host_resident_bytes()?;
        let mut limits=resources.limits();
        limits.memory_bytes=limits.memory_bytes.min(b.limits.memory_bytes).checked_sub(memory)
            .and_then(|bytes|bytes.checked_sub(REPORT_MEMORY)).filter(|n|*n>=16<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: actual task state and collection worker memory")?;
        b.charge(128,0)?;
        let _captured=self.reserve_external(memory)?;
        limits.memory_bytes=limits.memory_bytes.min(self.available_memory()?);
        limits.depth=limits.depth.min(b.limits.depth);
        limits.branches=limits.branches.min(b.limits.branches.saturating_sub(b.branches));
        let shared=b.read_meter().is_some();
        let reads=b.nested_read_meter(limits.read_bytes);
        let stage_cancel=Arc::new(AtomicBool::new(cancel.load(std::sync::atomic::Ordering::Acquire)));
        let clock=tasks::StageClock::start()?;
        let mut watchdog=tasks::Watchdog::start(PathBuf::from(operative::field(configuration,"journal")?),&lease.call,cancel.clone(),stage_cancel.clone())?;
        let mut local=Budget::with_reads(limits,&stage_cancel,reads.clone());
        let executed=(||->Result<StageOutcome>{
            journal.validate_claim(&lease.call,&mut local)?;
            let state=self.collection_stage(configuration,journal,&lease.call,&mut local,&stage_cancel)?;
            journal.validate_claim(&lease.call,&mut local)?;
            let phase=operative::field(&state,"phase")?.to_owned();let status=outcome_status(&state);
            let state_extent=crate::native_program::value_bytes(&state,local.limits.memory_bytes,0)?;
            local.charge(state_extent.div_ceil(16)+1,0)?;
            let body=json!({"task":lease.call.spec.id,"spec":lease.call.spec_digest,"stage":lease.call.stage,"fence":lease.call.fence,"idempotenceKey":lease.call.idempotence_key,
                "phase":phase,"stateDigest":operative::digest("native-collection-stage-state",&state)?,"actualResources":local.receipt(),
                "hostOrchestration":true,"fileOwnedConstructor":lease.call.spec.entry,"domainCompetenceSuppliedByHost":false});
            let receipt=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection stage owner")?,"native-collection-stage",&body,&mut local)?;
            Ok(StageOutcome{status,phase:phase.clone(),native_state:state,continuation:json!({"protocol":tasks::HOST_COLLECTION_PROTOCOL,"job":lease.call.spec.id,"phase":phase}),
                streams:lease.call.advanced_streams("collection")?,outputs:vec![],retained_artifacts:BTreeSet::new(),receipt,pure:false,work:local.work,read_bytes:reads.used()})
        })();
        let timing=clock.elapsed();watchdog.stop();
        local.read_bytes=reads.used();
        settle(&local,b,shared)?;
        let observation=tasks::AttemptObservation{work:Some(local.work),read_bytes:Some(local.read_bytes),output_bytes:Some(local.output_bytes),
            timing:timing.as_ref().ok().cloned(),complete_execution:executed.is_ok()};
        let completed=match executed{
            Ok(outcome)if !stage_cancel.load(std::sync::atomic::Ordering::Acquire)=>match timing{
                Ok(timing)=>journal.complete(&lease,outcome,timing,&admission,b),Err(error)=>Err(error),
            },
            Ok(_)=>Err(watchdog.reason().unwrap_or_else(||"E_CANCELLED: bounded collection stage".into()).into()),
            Err(error)=>Err(error),
        };
        let state=match completed{
            Ok(state)=>state,
            Err(error)=>{
                let mut limits=b.limits.clone();
                limits.work=limits.work.saturating_sub(b.work);limits.read_bytes=limits.read_bytes.saturating_sub(b.read_bytes);
                limits.output_bytes=limits.output_bytes.saturating_sub(b.output_bytes);limits.branches=limits.branches.saturating_sub(b.branches);
                let still_cleanup=AtomicBool::new(false);
                let mut cleanup=Budget::with_reads(limits,&still_cleanup,b.nested_read_meter(b.limits.read_bytes.saturating_sub(b.read_bytes)));
                let stopped=journal.abandon_observed(&lease,&json!({"error":error.to_string(),"actualNativePublication":"reconciled from exact Creator/CAS state on recovery","uncheckpointedClaimsAccepted":false}),&observation,&mut cleanup);
                settle(&cleanup,b,shared)?;
                let stopped=stopped.map_err(|cause|format!("E_PENDING: collection interruption requires exact task recovery ({error}; {cause})"))?;
                let result=json!({"protocol":"asterion.native-collection/1","run":run_id,"task":stopped.id,"identity":task_body(&lease.call.spec)["identity"],"status":stopped.status,
                    "phase":"interrupted","reason":error.to_string(),"advanced":false,"populationComplete":false,"budget":b.receipt()});
                return Ok(result);
            }
        };
        let deferred=||json!({"protocol":"asterion.native-collection/1","run":run_id,"task":state.id,"identity":task_body(&lease.call.spec)["identity"],
            "status":state.status,"stage":state.stage,"checkpoint":state.checkpoint,"checkpointDurable":true,
            "phase":"checkpoint-retained","reportDeferred":true,"advanced":true,"populationComplete":false});
        let rich=(||->Result<Value>{
            self.collection_finish_entry(configuration,journal,&state.id,b)?;
            let (_,checkpoint)=journal.historical_checkpoint(&state.id,None,b)?;
            let mut result=json!({"protocol":"asterion.native-collection/1","run":run_id,"task":state.id,"identity":task_body(&lease.call.spec)["identity"],
                "status":state.status,"stage":state.stage,"checkpoint":state.checkpoint,"checkpointDurable":true,
                "phase":checkpoint.phase,"advanced":true,"populationComplete":false});
            if !checkpoint.native_state["externalAssociation"].is_null(){
                result["externalAssociation"]=checkpoint.native_state["externalAssociation"].clone();
                result["externalReceipt"]=checkpoint.native_state["externalReceipt"].clone();
                result["associationAttempt"]=checkpoint.native_state["associationAttempt"].clone();
                if checkpoint.native_state["associationRebaseRequired"]==true{
                    result["associationRebaseRequired"]=json!(true);result["reason"]=checkpoint.native_state["reason"].clone();
                    result["counts"]=journal.collection_counts(run_id,b)?;
                }
            }
            b.output(&result)?;result["budget"]=b.receipt();Ok(result)
        })();
        match rich{Ok(value)=>Ok(value),Err(error)=>{let mut result=deferred();result["reason"]=json!(error.to_string());Ok(result)}}
    }

    fn collection_creator_state(&self,spec:&TaskSpec,b:&mut Budget<'_>)->Result<Value>{
        let context=task_body(spec);let work=learning_cycle::Work::open(&context["construction"],operative::field(context,"job")?,false)?;
        let state=work.load(self.source.namespace(),&self.trust,b)?.ok_or("E_UNAVAILABLE: actual durable collection Creator state")?;
        if state["requestDigest"]!=context["requestDigest"]||state["request"]!=spec.request||state["owner"]!=self.source.namespace()||state["baseline"]!=self.source.revision(){return Err("E_INTEGRITY: actual Creator checkpoint differs from the authenticated collection item".into());}Ok(state)
    }
    fn collection_stage(&mut self,configuration:&Value,journal:&mut Journal,call:&StageCall,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let context=task_body(&call.spec);let job=operative::field(context,"job")?;
        if call.prior.phase=="cleanup"{
            let state=call.prior.native_state.clone();let result=verify(&state["association"],self.source.namespace(),"native-collection-result",&self.trust,b)?;
            if result["requestDigest"]!=context["requestDigest"]||!matches!(result["status"].as_str(),Some("associated"|"unchanged")){return Err("E_INTEGRITY: cleanup needs an actual independently admitted canonical association receipt".into());}
            self.collection_cleanup(&context["construction"],job,b)?;let mut state=state;state["phase"]=json!("complete");return Ok(state);
        }
        let(mut worker,_memory)=self.collection_worker(configuration,&call.spec,b)?;
        let free=b.limits.memory_bytes.checked_sub(worker.resident_bytes()?)
            .ok_or("E_RESOURCE_EXHAUSTED: collection worker and caller workspace")?;
        b.with_memory_cap(free,|b|{
        if call.prior.phase=="association"{
            let actual=worker.creator(&json!({"operation":"inspect","job":job}),b,cancel.clone())?;
            if actual["published"]!=true||actual["phase"]!="complete"{return Err("E_INCOMPLETE: actual collection file is not independently admitted and published".into());}
            let state=worker.collection_creator_state(&call.spec,b)?;
            let result=self.collection_associate(configuration,journal,call,&mut worker,&state,b,cancel)?;
            if result["state"]=="pending"||result["state"]=="rebase-required"{return Ok(json!({
                "phase":"association","creator":actual,"externalAssociation":result["externalAssociation"],"externalReceipt":result["externalReceipt"],
                "associationAttempt":result["associationAttempt"],"associationRebaseRequired":result["state"]=="rebase-required","reason":result["reason"]}));}
            if result["state"]=="conflict"{return Ok(json!({"phase":"conflict","creator":actual,"externalAssociation":result["externalAssociation"],"externalReceipt":result["externalReceipt"],"reason":result["reason"]}));}
            return Ok(json!({"phase":"cleanup","creator":actual,"association":result}));
        }
        let operation=if call.prior.stage==0{"start"}else{"advance"};
        let request=json!({"operation":operation,"job":job,"request":call.spec.request});
        let current=if call.prior.stage==0{None}else{Some(worker.collection_creator_state(&call.spec,b)?)};
        let result=if current.as_ref().is_some_and(|state|state["phase"]=="publication"){
            journal.collection_effect(call,b,|b|worker.creator(&request,b,cancel.clone()))?
        }else{worker.creator(&request,b,cancel.clone())?};
        let phase=if result["phase"]=="complete"{"association"}else if result["phase"]=="rejected"{"rejected"}else if result["phase"]=="cancelled"{"conflict"}else{operative::field(&result,"phase")?};
        Ok(json!({"phase":phase,"creator":result,"originalSourceAccess":"actual bounded native source capabilities"}))
        })
    }

    fn collection_associate(&self,configuration:&Value,journal:&mut Journal,call:&StageCall,worker:&mut NativeSession,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let context=task_body(&call.spec);let construction=&context["construction"];creator::admitted(state,&construction["evaluator"])?;
        let published=&state["publication"];if published["published"]!=true||published["revision"]!=state["candidate"]["revision"]{return Err("E_INCOMPLETE: canonical association requires the actual independently published candidate".into());}
        let target=json!({"namespace":published["namespace"],"revision":published["revision"],"object":published["object"],"manifestChunk":published["manifestChunk"]});
        let(mut taxonomy,_memory)=self.collection_taxonomy(configuration,None,true,b)?;taxonomy.trust=worker.trust.clone();
        let profile=taxonomy.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
        let root=taxonomy.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual K07 profile")?;
        let authority=&root["payload"]["data"]["taxonomy"]["externalAuthority"];
        let external=!authority.is_null();
        if !external{crate::canonical_catalog::require_local_association_authority(&root["payload"]["data"]["taxonomy"])?;}
        let snapshot_pending=!root["payload"]["data"]["taxonomy"]["externalPending"].is_null();
        let entry=&context["entry"];let id=operative::field(entry,"object")?;
        let current=taxonomy.source.record("objects",id,b)?.ok_or("E_UNAVAILABLE: actual canonical association entry")?;
        if current["type"]!="taxonomy:candidate"||current["payload"]["identity"]!=context["identity"]{return Err("E_IDENTITY: native collection association cannot replace another canonical entity".into());}
        let mut registration=trust_value(&worker.trust);for field in ["namespace","revision","object","manifestChunk"]{registration[field]=target[field].clone();}
        registration["path"]=context["targetAuthority"]["path"].clone();registration["signingKeyFile"]=context["targetAuthority"]["signingKeyFile"].clone();
        registration["edit"]=json!(true);registration["construct"]=json!(true);registration["registrationGrant"]=json!(true);registration["title"]=context["identity"].clone();
        registration["expectedCharacterIdentity"]=context["identity"].clone();
        let registered=taxonomy.register_constructed(&registration,b,cancel.clone())?;
        if registered["namespace"]!=target["namespace"]||registered["revision"]!=target["revision"]||registered["object"]!=target["object"]{return Err("E_STALE: actual native K01 registration differs from the independently admitted publication".into());}
        let actual=taxonomy.source_at(operative::field(&target,"namespace")?,operative::field(&target,"revision")?)?;
        let actual_profile=PackageSnapshot::new(actual).record("objects",operative::field(&target,"object")?,b)?.ok_or("E_INCOMPLETE: independently published native Character identity")?;
        if actual_profile["payload"]["data"]["character"]["identity"]["canonicalForm"]!=context["identity"]{return Err("E_IDENTITY: an actual published Character belongs to another canonical CH identity".into());}
        let attributes=crate::native_session::registration::derive_character_attributes(
            &actual_profile["payload"]["data"]["character"],&root["payload"]["data"]["taxonomy"],&target,b)?;
        let status=if state["retainedCandidate"]==true{"unchanged"}else{"associated"};
        let complete_obligation=operative::field(configuration,"completeObligation")?;
        if !call.spec.request["obligations"].as_array().is_some_and(|rows|rows.iter().any(|row|row==complete_obligation)){return Err("E_PERMISSION: the population completeness criterion is not in its actual frozen obligation set".into());}
        let maintenance=json!({"source":call.spec.request["objective"]["collectionSource"],"workDigest":context["requestDigest"],"collectionRun":context["run"],
            "candidateSha256":state["candidate"]["candidateSha256"],"verifier":state["review"]["verifier"],"verificationDigest":operative::digest("native-collection-review",&state["review"] )?,
            "constructionStatus":status,"sourceEvidence":call.spec.request["evidence"],"retainedSource":if state["retainedCandidate"]==true{actual_profile["payload"]["data"]["collectionSource"].clone()}else{Value::Null},
            "knowledgeStatus":if actual_profile["payload"]["data"]["missingObligations"].as_array().is_some_and(|rows|!rows.is_empty()){"operationally_partial"}else{"independently_admitted"},
            "knowledgeUncertainty":state["native"]["uncertainty"],
            "empiricalReleaseVerified":false});
        let mut external_receipt=Value::Null;
        let mut external_entry_revision=Value::Null;
        let recovered=!external&&current_association(&current["payload"],false,&target,&maintenance)&&
            current["payload"]["attributes"]==attributes&&construction_facts(&current["payload"])?==construction_facts(entry)?;
        let revision=if external{
            let result=self.collection_external_association(configuration,call,&mut taxonomy,authority,snapshot_pending,&current,&target,&maintenance,b)?;
            if result["state"]!="associated"{return Ok(result);}
            external_receipt=result["externalReceipt"].clone();external_entry_revision=result["entryRevision"].clone();
            operative::field(&result,"nativeRevision")?.to_owned()
        }else if recovered{taxonomy.source.revision().to_owned()}else{
            if current["payload"]!=source_entry(entry)?{return Err("E_CONFLICT: current canonical entry changed after selection; the actual published Character is retained for reconciliation".into());}
            let operation=Self::collection_profile_operation(&taxonomy,operative::field(&configuration["taxonomy"],"object")?,"taxonomy.update",b)?;
            let proposal=taxonomy.invoke_metered(&json!({"operation":operation,"revision":taxonomy.source.revision(),"inputs":{"revision":taxonomy.source.revision(),"object":id,
                // Construction status belongs to this association's retained
                // maintenance evidence. It must not overwrite the canonical
                // subject's approved observation status or uncertainty, nor
                // cause its own next unchanged pass to look like a new fact.
                "expectedEntryRevision":entry["revision"],"changes":{"character":target,"associationStatus":"associated","maintenance":maintenance,"attributes":attributes},
                "evidence":call.spec.request["evidence"],"retention":configuration["associationRetention"],
                "intent":"Associate this independently admitted actual Character revision with its unchanged canonical identity."},"seed":call.spec.request["seed"]}),b,cancel.clone())?["result"].clone();
            if proposal["state"]!="guarded-native-proposal"||proposal["published"]!=false||proposal["entry"]!=id{return Err("E_INTEGRITY: actual owned K07 maintenance did not produce its exact guarded entry patch".into());}
            let patch:operative::conversation::Patch=serde_json::from_value(proposal["patch"].clone())?;
            let snapshot=taxonomy.patch_snapshot(&patch,b)?;
            let staged=operative::conversation::stage_patch(&snapshot,&patch,&NativeEditAuthority{session:&taxonomy,cancel:cancel.clone(),artist_recording_measurement:false},b)?;
            let memory=b.limits.memory_bytes;
            let committed=journal.collection_effect(call,b,|b|taxonomy.publish(&staged["snapshot"],&patch.expected_revision,b));b.limits.memory_bytes=memory;let committed=committed?;
            if committed["status"]!="committed"||committed["namespace"]!=configuration["taxonomy"]["namespace"]{return Err("E_INTEGRITY: actual K07 canonical association did not publish".into());}
            operative::field(&committed,"revision")?.to_owned()
        };
        let after=taxonomy.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: actual post-publication canonical association")?;
        if !current_association(&after["payload"],external,&target,&maintenance)||
            (!external&&(after["payload"]["attributes"]!=attributes||construction_facts(&after["payload"])?!=construction_facts(entry)?)){
            return Err("E_INTEGRITY: actual canonical association differs from its independently admitted target and source record".into());
        }
        let body=json!({"run":context["run"],"identity":context["identity"],"sourceDigest":context["sourceDigest"],"requestDigest":context["requestDigest"],"status":status,"phase":"associated",
            "taxonomyNamespace":configuration["taxonomy"]["namespace"],"taxonomyRevision":revision,"entry":id,"entryRevision":after["payload"]["revision"],"character":target,
            "candidateSha256":state["candidate"]["candidateSha256"],"candidateBytes":state["candidate"]["candidateBytes"],"verification":state["review"],"verificationReceipt":state["reviewReceipt"],
            "maintenance":maintenance,"externalAuthority":external,"externalReceipt":external_receipt,"externalEntryRevision":external_entry_revision,"uncertainty":state["native"]["uncertainty"],"missingObligations":actual_profile["payload"]["data"]["missingObligations"],
            "requiredCompletenessObligation":complete_obligation,"obligationsComplete":state["review"]["witnesses"][complete_obligation]["verdict"]=="true",
            "recovered":recovered,"canonicalIdsPreserved":true,"independentAuthorityPreserved":true,"empiricalReleaseVerified":false});
        sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection association witness owner")?,"native-collection-result",&body,b)
    }
    fn collection_cleanup(&self,construction:&Value,job:&str,b:&mut Budget<'_>)->Result<()>{
        let root=Path::new(operative::field(construction,"journal")?).join(job);if !root.exists(){return Ok(());}
        if !std::fs::symlink_metadata(&root)?.file_type().is_dir(){return Err("E_PATH: collection workspace is not its own ordinary work directory".into());}
        let canonical=std::fs::canonicalize(&root)?;
        for field in ["path","signingKeyFile"]{
            let target=Path::new(operative::field(&construction["targets"]["character"],field)?);
            if std::fs::canonicalize(target)?.starts_with(&canonical){return Err("E_PERMISSION: a canonical Character or owner key cannot be inside a disposable work directory".into());}
        }
        let work=learning_cycle::Work::open(construction,job,true)?;let mut count=0u64;
        for entry in std::fs::read_dir(&work.root)?{
            b.charge(1,0)?;count+=1;if count>100_000{return Err("E_RESOURCE_EXHAUSTED: bounded collection work cleanup frontier".into());}
            let entry=entry?;if !entry.file_type()?.is_file(){return Err("E_PERMISSION: a private collection workspace contains an unexpected subdirectory or symlink".into());}
            if entry.file_name()!="LOCK"{std::fs::remove_file(entry.path())?;}
        }
        drop(work);b.charge(2,0)?;std::fs::remove_file(root.join("LOCK"))?;std::fs::remove_dir(&root)?;
        operative::durable::sync_directory(root.parent().ok_or("E_PATH: collection work root")?)?;Ok(())
    }
    fn collection_finish_entry(&self,configuration:&Value,journal:&mut Journal,task:&str,b:&mut Budget<'_>)->Result<()>{
        let spec=journal.specification(task,b)?;let context=task_body(&spec);let(checkpoint_digest,checkpoint)=journal.historical_checkpoint(task,None,b)?;
        let current=journal.collection_entry(operative::field(context,"run")?,operative::field(context,"identity")?,b)?;
        if current["task"]!=task{return Err("E_STALE: superseded collection task cannot replace the current association result".into());}
        if checkpoint.phase=="complete"{
            let signed=&checkpoint.native_state["association"];let result=verify(signed,self.source.namespace(),"native-collection-result",&self.trust,b)?;
            if result["run"]!=context["run"]||result["identity"]!=context["identity"]||result["requestDigest"]!=context["requestDigest"]{return Err("E_INTEGRITY: task completion and actual canonical association witness differ".into());}
            journal.collection_result(operative::field(context,"run")?,operative::field(context,"identity")?,operative::field(&result,"status")?,signed,true,
                Some((operative::field(&configuration["taxonomy"],"namespace")?,result["candidateBytes"].as_u64().ok_or("E_EVIDENCE: actual retained canonical file bytes")?.checked_add(80).ok_or("E_LIMIT: retained target key extent")?)),b)?;
        }else if checkpoint.phase=="association"&&checkpoint.native_state["associationRebaseRequired"]==true{
            let reason=json!({"run":context["run"],"identity":context["identity"],"sourceDigest":context["sourceDigest"],
                "phase":"conflict","reason":checkpoint.native_state["reason"],"associationRebaseRequired":true,
                "associationAttempt":checkpoint.native_state["associationAttempt"],"publishedCharacterRetained":true,"populationComplete":false});
            let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection result owner")?,"native-collection-result",&reason,b)?;
            journal.collection_hold_association(operative::field(context,"run")?,operative::field(context,"identity")?,task,&checkpoint_digest,&signed,b)?;
        }else if checkpoint.phase=="rejected"||checkpoint.phase=="conflict"{
            let item=journal.collection_entry(operative::field(context,"run")?,operative::field(context,"identity")?,b)?;
            self.collection_record_problem(journal,&json!({"id":context["run"]}),&item,operative::field(&checkpoint.native_state,"phase")?,
                "The actual independent candidate did not satisfy the frozen obligations; its private candidate and evidence remain retained within the granted workspace.",false,b)?;
        }Ok(())
    }
    /// Recover an expired capability by an explicit new immutable task, not
    /// by altering historical source authority or a signed task checkpoint.
    /// No construction is executed by this operation. The old work is fenced
    /// and retained; the fresh task performs independent re-admission.
    pub(super) fn collection_renewal_requirements(&self,configuration:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let id=operative::field(run,"id")?;let identity=operative::field(q,"identity")?;
        let item=journal.collection_entry(id,identity,b)?;
        let task=operative::field(&item,"task")?;
        let prior=journal.specification(task,b)?;
        let (digest,checkpoint)=journal.historical_checkpoint(task,None,b)?;
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let rows=task_body(&prior)["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: prior source grants")?;
        let expired=rows.iter().filter(|row|row["source"]["expires"].as_u64().is_some_and(|n|n<=now)).map(|row|json!({
            "source":row["source"]["resource"],"expiredAt":row["source"]["expires"]})).collect::<Vec<_>>();
        let eligible=run["status"]=="active"&&configuration["evidenceHandoffGrant"]==true&&
            matches!(item["taskStatus"].as_str(),Some("paused"|"cancelled"))&&
            item["attempt"].as_u64().unwrap_or(u64::MAX)<integer(configuration,"maximumRetries")?&&
            !matches!(checkpoint.phase.as_str(),"association"|"cleanup"|"complete"|"rejected"|"conflict")&&!expired.is_empty();
        let result=json!({"protocol":"asterion.native-collection/1","run":id,"identity":identity,"task":task,"expected":digest,
            "eligible":eligible,"expired":expired,"requiresCurrentOriginalGrants":true,"populationComplete":false});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn collection_renew_entry(&self,configuration:&Value,journal:&mut Journal,run:&Value,q:&Value,
        b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if run["status"]!="active"||configuration["evidenceHandoffGrant"]!=true{
            return Err("E_PERMISSION: active collection and current owner-granted original handoff required".into());
        }
        let id=operative::field(run,"id")?;let identity=operative::field(q,"identity")?;
        let _lock=journal.collection_lock(id,identity)?.ok_or("E_PENDING: collection entry renewal lock")?;
        let item=journal.collection_entry(id,identity,b)?;
        let previous_id=operative::field(q,"task")?;
        if item["task"]!=previous_id{
            // The caller can inspect the new signed task after a crash. Never
            // apply one renewal request to an already replaced task.
            return Err("E_STALE: collection entry no longer names the requested prior task".into());
        }
        if !matches!(item["taskStatus"].as_str(),Some("paused"|"cancelled"))||
            item["attempt"].as_u64().unwrap_or(u64::MAX)>=integer(configuration,"maximumRetries")?{
            return Err("E_STATE: recover or pause the stopped task before explicit renewal".into());
        }
        let previous=journal.specification(previous_id,b)?;
        let (checkpoint_digest,checkpoint)=journal.historical_checkpoint(previous_id,None,b)?;
        if q["expected"]!=checkpoint_digest||matches!(checkpoint.phase.as_str(),"association"|"cleanup"|"complete"|"rejected"|"conflict"){
            return Err("E_REBASE_REQUIRED: exact unfinished predecessor checkpoint required".into());
        }
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let prior_rows=task_body(&previous)["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: actual old source grants")?;
        if !prior_rows.iter().any(|row|row["source"]["expires"].as_u64().is_some_and(|n|n<=now)){
            return Err("E_PERMISSION: use ordinary recovery when no original grant has expired".into());
        }
        let(current,_memory)=self.collection_taxonomy(configuration,None,false,b)?;
        let row=current.source.record("objects",operative::field(&item["source"],"object")?,b)?.ok_or("E_UNAVAILABLE: current canonical Character entry")?;
        if row["type"]!="taxonomy:candidate"||row["payload"]!=source_entry(&item["source"])?{
            return Err("E_REBASE_REQUIRED: current canonical entry changed; a new population scope is required".into());
        }
        drop(current);drop(_memory);
        let mut next=self.collection_prepare(configuration,journal,run,&item,b,cancel)?;
        same_collection_renewal(&previous,&next)?;
        let locator=operative::digest("native-collection-renewed-job",&json!({"previous":previous_id,"checkpoint":checkpoint_digest,
            "originalGrants":next.context["collection"]["evidenceHandoffs"]}))?;
        next.id=format!("collection-{}",&locator[..48]);next.context["collection"]["job"]=json!(next.id);
        next.context["hostAuthority"]=Value::Null;
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: owner collection renewal")?;
        let body=renewal_body(&previous,&checkpoint,&checkpoint_digest,&next)?;
        let authorization=sign(key,"native-collection-source-renewal",&body,b)?;
        next.rebase=Some(tasks::Rebase{task:previous_id.into(),spec:checkpoint.task_spec.clone(),checkpoint:checkpoint_digest.clone(),
            reason:"expired-original-grant".into(),authorization:authorization.clone()});
        let signed=sign(key,"native-collection-task",&serde_json::to_value(&next)?,b)?;next.context["hostAuthority"]=signed;
        let admission=CollectionAdmission::new(self,run)?;
        admission.rebase(&previous,&checkpoint,&next,b)?;
        let replacement=journal.submit(next,&admission,b)?;
        if replacement.status=="paused"{
            // A concurrent generic queue scan may see the authenticated
            // replacement before its binding commits. No stage can run
            // while unbound. Resume only after the actual source admission.
            journal.resume(&replacement.id,&admission,b)?;
        }else if replacement.status!="queued"{return Err("E_PENDING: renewed source grants not yet admitted".into());}
        // No running task can be replaced: the exact old checkpoint is
        // immutable, and cancellation revokes promotion before binding.
        if item["taskStatus"]!="cancelled"{
            journal.interrupt(previous_id,"cancel",&authorization,true,b)?;
        }
        let next_spec=journal.specification(&replacement.id,b)?;
        let (_,next_checkpoint)=journal.historical_checkpoint(&replacement.id,None,b)?;
        admission.validate(&next_spec,Some(&next_checkpoint),b)?;
        let bound=journal.collection_bind_rebase(id,identity,previous_id,&replacement.id,&authorization,
            integer(configuration,"maximumWorkingBytes")?,integer(configuration,"maximumRetries")?,b)?;
        let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"identity":identity,"task":replacement.id,
            "previousTask":previous_id,"previousCheckpoint":checkpoint_digest,"status":bound["status"],"rebase":authorization,
            "originalSourcesUnchanged":true,"privateHistoryRetained":true,"populationComplete":false});
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    pub(super) fn collection_recover(&self,configuration:&Value,_authority:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let admission=CollectionAdmission::new(self,run)?;let id=operative::field(run,"id")?;
        let page=if let Some(identity)=q["identity"].as_str(){json!({"entries":[journal.collection_entry(id,identity,b)?],"after":q["after"],"complete":true})}
            else{journal.collection_recovery_frontier(id,q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(16))?,b)?};
        let mut results=Vec::new();
        for item in page["entries"].as_array().ok_or("E_INTEGRITY: actual collection recovery frontier")?{
            if let Some(task)=item["task"].as_str(){
                let recovered=journal.recover_task(task,&admission,b)?;let current=journal.state(task,b)?;
                if current["task"]["status"]=="completed"||current["task"]["status"]=="failed"{self.collection_finish_entry(configuration,journal,task,b)?;}
                if matches!(current["task"]["status"].as_str(),Some("invalidated"|"cancelled")){
                    self.collection_record_problem(journal,run,item,if current["task"]["status"]=="cancelled"{"cancelled"}else{"unavailable"},
                        "The exact task or original-source authority was withdrawn. Its retained private work requires a new independently scoped admission.",false,b)?;
                    results.push(json!({"identity":item["identity"],"task":task,"status":current["task"]["status"],"newScopeRequired":true}));continue;
                }
                if current["task"]["status"]=="paused"{
                    let (_,checkpoint)=journal.historical_checkpoint(task,None,b)?;
                    if checkpoint.phase=="association"&&checkpoint.native_state["associationRebaseRequired"]==true{
                        self.collection_finish_entry(configuration,journal,task,b)?;
                        let restored=if run["status"]=="active"{
                            self.collection_external_rebase(configuration,journal,run,&json!({"operation":"restoreApprovedAssociation","identity":item["identity"],"task":task}),b)?
                        }else{json!({"restored":false,"ownerApprovalRequired":true})};
                        results.push(json!({"identity":item["identity"],"task":task,
                            "status":if restored["restored"]==true{"association-successor-restored"}else{"association-rebase-required"},
                            "ownerApprovalRequired":restored["restored"]!=true,"recovery":restored}));continue;
                    }
                }
                if q["operation"]=="retry"&&current["task"]["status"]=="paused"{
                    if !journal.collection_retry_task(id,operative::field(item,"identity")?,integer(configuration,"maximumRetries")?,b)?{
                        results.push(json!({"identity":item["identity"],"status":"retry-limit","task":task,"newScopeRequired":true}));continue;
                    }
                    match journal.resume(task,&admission,b){
                        Ok(_)=>{},Err(error)if !stopped(error.as_ref())=>{
                            self.collection_record_problem(journal,run,item,"unavailable",&error.to_string(),false,b)?;
                            results.push(json!({"identity":item["identity"],"task":task,"status":"unavailable","reason":error.to_string(),"newScopeMayBeRequired":true}));continue;
                        },Err(error)=>return Err(error),
                    }
                    // An explicit retry may select a previously unavailable
                    // item. Its exact existing task re-enters this run's active
                    // frontier only after actual current admission succeeds.
                    journal.collection_bind_task(id,operative::field(item,"identity")?,operative::field(item,"sourceDigest")?,task,b)?;
                }
                results.push(json!({"identity":item["identity"],"task":task,"recovery":recovered}));
            }else if q["operation"]=="retry"{
                if item["attempt"].as_u64().unwrap_or(0)>=integer(configuration,"maximumRetries")?{results.push(json!({"identity":item["identity"],"status":"retry-limit"}));continue;}
                let result=journal.collection_retry(id,operative::field(item,"identity")?,b)?;results.push(json!({"identity":item["identity"],"status":result["status"]}));
            }
        }
        let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"recovery":results,"after":page["after"],"complete":page["complete"],"populationComplete":false});b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    pub(super) fn collection_inspect_entry(&mut self,configuration:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(run,"id")?;let identity=operative::field(q,"identity")?;
        let item=journal.collection_entry(id,identity,b)?;
        if !matches!(item["status"].as_str(),Some("associated"|"unchanged")){return Err("E_INCOMPLETE: this collection item has no independently admitted published file".into());}
        let result=verify(&item["result"],self.source.namespace(),"native-collection-result",&self.trust,b)?;
        if result["run"]!=id||result["identity"]!=identity||result["sourceDigest"]!=item["sourceDigest"]{return Err("E_INTEGRITY: actual collection result identity".into());}
        let signed=journal.collection_target(operative::field(&configuration["taxonomy"],"namespace")?,identity,b)?.ok_or("E_UNAVAILABLE: actual retained independent Character owner")?;
        let target=verify(&signed,self.source.namespace(),"native-collection-target",&self.trust,b)?;
        let(taxonomy,_memory)=self.collection_taxonomy(configuration,None,false,b)?;
        let current=taxonomy.source.record("objects",operative::field(&result,"entry")?,b)?.ok_or("E_UNAVAILABLE: actual current canonical association")?;
        if !current_result(id,&item,&result,&target,&current,&configuration["taxonomy"]["namespace"])||
            construction_facts(&current["payload"])?!=construction_facts(&item["source"])?{
            return Err("E_STALE: this retained collection result no longer matches the current canonical association".into());
        }
        // The exact series title is retained from the actual reviewed series
        // record, not from a guessed Character title or a mutable lookup.
        // Legacy records may contain only the code.
        let historical_series=&current["payload"]["researchProvenance"]["seriesReference"];
        let series_reference=if historical_series["code"].is_string()&&historical_series["code"]==current["payload"]["series_code"]&&
            historical_series["name"].is_string(){historical_series.clone()}else{Value::Null};
        drop(taxonomy);drop(_memory);
        let mut trust=self.trust.as_ref().clone();let owner=NamespaceId::from_str(operative::field(&target,"namespace")?)?;
        let key=decode_hex::<32>(operative::field(&target,"publicKey")?)?;if trust.revoked.contains(&key){return Err("E_REVOKED: selected independent Character owner".into());}
        trust.keys.entry(owner).or_default().insert(key);let mut registration=trust_value(&trust);
        for field in ["namespace","revision","object","manifestChunk"]{registration[field]=result["character"][field].clone();}
        registration["path"]=target["path"].clone();registration["signingKeyFile"]=target["signingKeyFile"].clone();
        registration["edit"]=json!(true);registration["construct"]=json!(true);registration["registrationGrant"]=json!(true);registration["title"]=json!(identity);
        registration["expectedCharacterIdentity"]=json!(identity);
        let actual=self.register_constructed(&registration,b,cancel.clone())?;
        // Expose only the same read-only published view already used by the
        // native document viewer. The host can retain this exact signed file
        // as an ordinary Knowledge result without reopening research later.
        let view=self.constructed_view(&json!({"namespace":actual["namespace"],"revision":actual["revision"]}),b)?;
        if view["published"]!=true||view["privateCandidate"]!=false||view["readOnly"]!=true||view["profile"]!="K01"||
            view["namespace"]!=actual["namespace"]||view["revision"]!=actual["revision"]||view["object"]!=actual["object"]{
            return Err("E_INTEGRITY: actual independently admitted Character view changed".into());
        }
        let mut response=json!({"protocol":"asterion.native-collection/1","run":id,"producer":self.source.namespace(),"producerRevision":self.source.revision(),"identity":identity,
            "targetFile":actual,"publishedView":view,"canonicalName":current["payload"]["canonicalName"],"seriesCode":current["payload"]["series_code"],
            "canonicalAliases":current["payload"]["aliases"],"canonicalSeries":series_reference,"canonicalAssociation":{"taxonomyNamespace":result["taxonomyNamespace"],
                "taxonomyRevision":result["taxonomyRevision"],"entryObject":result["entry"],"entryRevision":result["entryRevision"],
                "sourceDigest":result["sourceDigest"]},
            "candidateSha256":result["candidateSha256"],"candidateBytes":result["candidateBytes"],"obligationsComplete":result["obligationsComplete"],
            "knowledgeStatus":result["maintenance"]["knowledgeStatus"],"missingObligations":result["missingObligations"],
            "independentlyAdmitted":true,"populationComplete":false});b.output(&response)?;response["budget"]=b.receipt();Ok(response)
    }
    fn current_collection_census(&self,configuration:&Value,authority:&Value,journal:&mut Journal,run:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(run,"id")?;let (source,_memory)=self.collection_taxonomy(configuration,None,false,b)?;
        let revision=source.source.revision();
        if let Some(retained)=journal.collection_census(id,b)?{
            let body=verify(&retained,self.source.namespace(),"native-collection-census",&self.trust,b)?;
            if body["revision"]==revision&&body["scope"]==run["scope"]&&body["frozenEntries"]==run["entries"]&&body["run"]==id{return Ok(body);}
        }
        let subset=!authority["approvedResearch"].is_null();
        let (count,receipt)=if subset{
            let count=authority["approvedResearch"]["identities"].as_array().ok_or("E_INTEGRITY: frozen approved subset")?.len()as u64;
            (count,json!({"submission":authority["approvedResearch"]["submission"],"subset":true}))
        }else{
            // Use the actual K07-owned canonical enumeration operation, not
            // a metadata count or the number of completed historical jobs.
            let operation=Self::collection_profile_operation(&source,operative::field(&configuration["taxonomy"],"object")?,"taxonomy.collection-page",b)?;
            let result=source.invoke_metered(&json!({"operation":operation,"revision":revision,"inputs":{"revision":revision,
                "limit":1,"cursor":Value::Null},"seed":configuration["seed"]}),b,cancel.clone())?;
            let page=&result["result"];
            if page["revision"]!=revision||page["canonical_order"]!=true||page["entries"].as_array().is_none_or(|a|a.len()>1)||result["receipt"].is_null(){
                return Err("E_INTEGRITY: actual current canonical census page".into());
            }
            let count=page["count"].as_u64().ok_or("E_INTEGRITY: current canonical population extent")?;
            if (count==0)!=page["entries"].as_array().unwrap().is_empty(){return Err("E_INTEGRITY: census count differs from actual first entry".into());}
            (count,result["receipt"].clone())
        };
        let body=json!({"schema":"asterion.native-collection-current-census/1","run":id,"scope":run["scope"],"revision":revision,
            "taxonomyNamespace":configuration["taxonomy"]["namespace"],"frozenEntries":run["entries"],"currentEntries":count,
            "approvedSubset":subset,"countMatches":run["entries"]==count,"actualCanonicalReceipt":receipt});
        let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: current collection census")?,"native-collection-census",&body,b)?;
        journal.collection_bind_census(id,revision,&signed,b)?;Ok(body)
    }

    pub(super) fn collection_sweep(&self,configuration:&Value,authority:&Value,journal:&mut Journal,run:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(run,"id")?;
        if run["enumerated"]!=true{return Err("E_INCOMPLETE: canonical enumeration must finish before population inspection".into());}
        let census=self.current_collection_census(configuration,authority,journal,run,b,cancel)?;
        let revision=operative::field(&census,"revision")?.to_owned();
        if census["countMatches"]!=true{
            let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"status":"maintenance-required",
                "populationComplete":false,"approvedSubsetComplete":false,"census":census,
                "reason":"The current canonical roster differs from the frozen enumeration. Open a new owner-authorized run at the current K07 revision; unchanged independently admitted Characters will be reused."});
            b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        }
        let mut run=journal.collection_sweep_start(id,&revision,b)?;
        let page=journal.collection_items(id,run["sweepAfter"].as_u64(),1,b)?;
        if let Some(item)=page["entries"].as_array().and_then(|entries|entries.first()){
            let observation=(||->Result<bool>{
            let(source,_memory)=self.collection_taxonomy(configuration,Some(&revision),false,b)?;
            let record=source.source.record("objects",operative::field(&item["source"],"object")?,b)?.ok_or("E_INCOMPLETE: final actual canonical association entry")?;
            // Equal counts alone do not prove equal identity sets. Resolve
            // every member in the exact current canonical index, including
            // retired identities, and compare its construction facts.
            let indexed=crate::canonical_catalog::query(&source.source.reader,&json!({"revision":revision,
                "canonicalNamespace":"CH","mode":"get","canonicalId":item["identity"]}),&source.lease(),source.now,b)?;
            let actual=indexed["entries"].as_array().filter(|a|a.len()==1).and_then(|a|a.first()).ok_or("E_INCOMPLETE: current canonical identity no longer indexed")?;
            if actual["object"]!=item["source"]["object"]||record["type"]!="taxonomy:candidate"||record["payload"]!=source_entry(actual)?||
                construction_facts(actual)?!=construction_facts(&item["source"])?{return Ok(false);}
            let verified=if item["status"]=="retired"{record["payload"]["lifecycle"]=="retired"&&record["payload"]["identity"]==item["identity"]}else if matches!(item["status"].as_str(),Some("associated"|"unchanged")){
                let result=verify(&item["result"],self.source.namespace(),"native-collection-result",&self.trust,b)?;
                let signed=journal.collection_target(operative::field(&configuration["taxonomy"],"namespace")?,operative::field(item,"identity")?,b)?.ok_or("E_INCOMPLETE: retained actual canonical target authority")?;
                let target=verify(&signed,self.source.namespace(),"native-collection-target",&self.trust,b)?;
                if !current_result(id,item,&result,&target,&record,&configuration["taxonomy"]["namespace"]){return Ok(false);}
                let mut trust=self.trust.as_ref().clone();let owner=NamespaceId::from_str(operative::field(&target,"namespace")?)?;let key=decode_hex::<32>(operative::field(&target,"publicKey")?)?;
                if trust.revoked.contains(&key){return Err("E_REVOKED: final collection target owner".into());}trust.keys.entry(owner).or_default().insert(key);
                let reader=memory::open_reader(Path::new(operative::field(&target,"path")?),None,false,&trust,0,b)?;
                let(hash,size)=creator::store::digest_file(Path::new(operative::field(&target,"path")?),integer(&configuration["creator"],"maximumCandidateBytes")?,b)?;
                result["obligationsComplete"]==true&&result["requiredCompletenessObligation"]==configuration["completeObligation"]&&
                    reader.manifest().manifest.exports.get("asterion.profile").is_some_and(|e|result["character"]["object"]==e.object.to_string())&&
                    reader.manifest().manifest.profile==Some(Profile::Knowledge(1))&&reader.manifest().manifest.namespace==owner&&reader.revision().to_string()==result["character"]["revision"]&&
                    reader.manifest().chunk_digest()?.to_string()==result["character"]["manifestChunk"]&&result["candidateSha256"]==hash&&result["candidateBytes"]==size
            }else{false};Ok(verified)})();
            let(verified,reason)=match observation{Ok(value)=>(value,Value::Null),Err(error)if !stopped(error.as_ref())=>(false,json!(error.to_string())),Err(error)=>return Err(error)};
            let audit=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection inspection owner")?,"native-collection-sweep",&json!({"run":id,"identity":item["identity"],
                "sourceDigest":item["sourceDigest"],"taxonomyRevision":revision,"censusDigest":operative::digest("native-collection-current-census",&census)?,"verified":verified,"reason":reason,"canonicalTruthInvented":false}),b)?;
            run=journal.collection_sweep_item(id,&revision,item["ordinal"].as_u64().ok_or("E_INTEGRITY: final collection cursor")?,verified,&audit,b)?;
        }
        let entries=run["entries"].as_u64().ok_or("E_INTEGRITY: actual canonical enumeration extent")?;
        let traversed=entries==0||run["sweepAfter"].as_u64().is_some_and(|last|last.checked_add(1)==Some(entries));
        let verified=journal.collection_swept(id,&revision,b)?;
        let latest=self.collection_taxonomy(configuration,None,false,b)?;
        let current=latest.0.source.revision()==revision;let complete=traversed&&current&&verified==entries&&run["enumerated"]==true;
        b.check()?;let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"status":if complete{"complete"}else{"incomplete"},"populationComplete":complete&&authority["approvedResearch"].is_null(),"approvedSubsetComplete":complete&&!authority["approvedResearch"].is_null(),
            "sweep":{"revision":revision,"after":run["sweepAfter"],"traversed":traversed,"current":current,"verified":verified,"expected":entries},"counts":journal.collection_counts(id,b)?,
            "scope":"actual current canonical associations and independently admitted mandatory Character completeness witnesses","empiricalReleaseVerified":false});
        result["census"]=census;result["maintenanceRequired"]=json!(traversed&&current&&!complete);b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
}

#[cfg(test)]
mod current_association_tests{
    use super::*;
    #[test]fn historical_pointer_cannot_witness_a_disputed_retired_or_withdrawn_association(){
        let target=json!({"namespace":"owner","revision":"exact","object":"profile"});
        let maintenance=json!({"workDigest":"reviewed"});
        let local=json!({"lifecycle":"active","associationStatus":"associated","character":target,"maintenance":maintenance});
        assert!(current_association(&local,false,&target,&maintenance));
        for state in ["conflicted","unknown","unassociated"]{
            let mut disputed=local.clone();disputed["associationStatus"]=json!(state);
            assert!(!current_association(&disputed,false,&target,&maintenance));
        }
        let mut retired=local.clone();retired["lifecycle"]=json!("retired");
        assert!(!current_association(&retired,false,&target,&maintenance));
        let mut mirror=local.clone();mirror["sourceRecord"]=json!({"payload":local});
        assert!(current_association(&mirror,true,&target,&maintenance));
        mirror["sourceRecord"]["payload"]["character"]=Value::Null;
        assert!(!current_association(&mirror,true,&target,&maintenance));
    }
}
