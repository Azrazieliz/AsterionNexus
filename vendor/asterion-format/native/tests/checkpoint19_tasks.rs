//! Future interruption/replay tests for host machinery. The admission fixture
//! below deliberately isolates scheduling from model/domain correctness; it is
//! not a replacement for the real signed-native adapter or product acceptance.
//! No test in this file has been run during the source-only phase.
use asterion_store::{Result,neutral::{ChunkKind,Digest,NamespaceId,SemanticId},operative::{Budget,Limits,tasks::*}};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Boundary;
impl Admission for Boundary{
    fn validate(&self,spec:&TaskSpec,prior:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)?;if let Some(prior)=prior{
        if prior.numeric_policy!=asterion_store::operative::digest("task-numeric-policy",&spec.numeric_policy)?{return Err("changed numerical policy".into());}}Ok(())}
    fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    fn outcome(&self,_:&StageCall,outcome:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)?;if outcome.receipt["unitBoundary"]!=true{return Err("not this unit-test execution boundary".into());}Ok(())}
}
fn limits()->Limits{Limits{work:10_000_000,read_bytes:128<<20,output_bytes:32<<20,memory_bytes:256<<20,depth:128,branches:100_000}}
fn task(id:&str,priority:i32)->TaskSpec{
    let namespace=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);let semantic=SemanticId{namespace,local:[0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,2]};
    let pin=Digest::chunk(ChunkKind::NATIVE,b"future scheduler fixture scope").to_string();
    TaskSpec{protocol:"asterion.task/1".into(),id:id.into(),entry:Entry{namespace:namespace.to_string(),revision:pin.clone(),operation:"declared_unit_stage".into(),mechanism:semantic.to_string(),body:pin.clone(),contract:pin.clone(),closure:pin.clone()},
        request:json!({"exact":"request","inputs":[1,2,3]}),context:json!({"selection":"immutable unit fixture"}),pins:vec![Pin{namespace:namespace.to_string(),revision:pin.clone(),manifest:pin.clone(),roots:BTreeSet::from([pin])}],
        streams:BTreeMap::from([("root".into(),SeedStream{seed:"17".repeat(32),counter:0})]),numeric_policy:json!("strict-reference-v1"),dependencies:vec![],priority,
        resources:Resources{work:100_000,memory_bytes:32<<20,read_bytes:1<<20,output_bytes:1<<20,wall_nanos:1_000_000_000,cpu_nanos:1_000_000_000},continuation_protocol:Some("asterion.continuation/1".into()),rebase:None}
}
fn outcome(call:&StageCall,status:StageStatus,data:&[u8])->Result<StageOutcome>{Ok(StageOutcome{status,phase:"owned boundary".into(),native_state:json!({"stage":call.stage,"actualState":[0.125,0.5]}),continuation:if status==StageStatus::Completed{Value::Null}else{json!({"next":"owned phase","cursor":7})},
    streams:call.advanced_streams("root")?,outputs:vec![OwnedBytes{name:"state".into(),role:"native-working-buffer".into(),media_type:"application/octet-stream".into(),bytes:data.to_vec(),stream:None,receipt:json!({"owned":"exact unit bytes"})}],
    retained_artifacts:BTreeSet::new(),receipt:json!({"unitBoundary":true}),pure:true,work:32,read_bytes:0})}
fn timing()->Timing{Timing{wall_nanos:1,thread_cpu_nanos:1,process_cpu_nanos:1,process_cpu_is_shared:true}}

#[test]
fn a_bound_action_advances_only_its_selected_task_and_recovery_does_not_touch_other_work()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    journal.submit(task("unrelated-priority",100),&Boundary,&mut b)?;journal.submit(task("selected-action",0),&Boundary,&mut b)?;
    let selected=journal.claim_task("user-action","selected-action",&Boundary,&mut b)?.lease.ok_or("selected claim")?;
    assert_eq!(selected.call.spec.id,"selected-action");assert_eq!(journal.state("unrelated-priority",&mut b)?["task"]["status"],"queued");
    let unrelated=journal.claim_task("worker","unrelated-priority",&Boundary,&mut b)?.lease.ok_or("unrelated claim")?;
    drop(selected);journal.recover_task("selected-action",&Boundary,&mut b)?;
    assert_eq!(journal.state("selected-action",&mut b)?["task"]["status"],"queued");
    assert_eq!(journal.state("unrelated-priority",&mut b)?["task"]["status"],"running");drop(unrelated);Ok(())
}

#[test]
fn submission_captures_original_source_bytes_before_temporary_provider_paths_disappear()->Result<()>{
    let directory=tempfile::tempdir()?;let source=tempfile::tempdir()?;let path=source.path().join("selected-original");
    let bytes=[0u8,1,17,128,255];std::fs::write(&path,bytes)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    journal.submit_with_inputs(task("retained-original",0),&[SourceFile{name:"actual-selected-original".into(),role:"host-original-input".into(),
        media_type:"application/octet-stream".into(),path:path.clone(),bytes:bytes.len()as u64,receipt:json!({"unitEvidence":"actual authored byte source"})}],&Boundary,&mut b)?;
    drop(journal);drop(source);
    let mut reopened=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    let(_,initial)=reopened.historical_checkpoint("retained-original",Some(0),&mut b)?;
    assert_eq!(initial.artifacts.len(),1);let id=&initial.artifacts[0];
    assert_eq!(reopened.read_artifact_at("retained-original",Some(0),id,0,bytes.len()as u64,&mut b)?,bytes);
    let run=reopened.claim_task("worker","retained-original",&Boundary,&mut b)?.lease.ok_or("claim")?;
    reopened.complete(&run,outcome(&run.call,StageStatus::Completed,&[42])?,timing(),&Boundary,&mut b)?;
    assert_eq!(reopened.read_artifact_at("retained-original",Some(0),id,2,5,&mut b)?,bytes[2..]);
    assert_eq!(reopened.receipt("retained-original",Some(0),Some(id),&mut b)?["receipt"]["unitEvidence"],"actual authored byte source");Ok(())
}

#[test]
fn actual_sqlite_wal_and_database_growth_stay_inside_one_store_grant()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut policy=Policy::default();
    policy.max_store_bytes=1<<20;policy.max_record_bytes=64<<10;
    let mut journal=Journal::open(directory.path(),policy.clone(),true,&mut b)?;journal.submit(task("retained",0),&Boundary,&mut b)?;
    let mut full=false;let mut committed=Vec::new();
    for index in 0..128{let id=format!("fill-{index}");let mut specification=task(&id,0);specification.context=json!({"ownedContext":"x".repeat(16<<10),"entry":index});
        match journal.submit(specification,&Boundary,&mut b){Ok(_)=>committed.push(id),Err(error)=>{assert!(error.to_string().contains("E_RESOURCE_EXHAUSTED"),"unexpected failure: {error}");full=true;break;}}
        let sizes=journal.storage(&mut b)?;assert!(sizes["managedFileBytes"].as_u64().ok_or("file extent")?<=policy.max_store_bytes);
    }
    assert!(full,"source test must exercise actual WAL/main-page exhaustion");let sizes=journal.storage(&mut b)?;assert!(sizes["managedFileBytes"].as_u64().ok_or("extent")?<=policy.max_store_bytes);
    assert_eq!(journal.state("retained",&mut b)?["task"]["stage"],0);drop(journal);
    let reopened=Journal::open(directory.path(),policy,false,&mut b)?;assert_eq!(reopened.state("retained",&mut b)?["task"]["stage"],0);
    for id in committed{assert_eq!(reopened.state(&id,&mut b)?["task"]["id"],id);}Ok(())
}
#[test]
fn resource_grant_resize_cannot_race_a_live_registered_task_connection()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut policy=Policy::default();policy.max_store_bytes=8<<20;policy.max_record_bytes=1<<20;
    let journal=Journal::open(directory.path(),policy.clone(),true,&mut b)?;let mut larger=policy.clone();larger.max_store_bytes=16<<20;
    assert!(Journal::open(directory.path(),larger.clone(),true,&mut b).is_err());drop(journal);
    let resized=Journal::open(directory.path(),larger.clone(),true,&mut b)?;assert_eq!(resized.storage(&mut b)?["maximumManagedFileBytes"],larger.max_store_bytes);Ok(())
}

#[test]
fn restart_reclaims_only_lost_leases_and_repeats_the_exact_stage_seed()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let p=Policy::default();
    let mut first=Journal::open(directory.path(),p.clone(),true,&mut b)?;first.submit(task("resume",0),&Boundary,&mut b)?;
    let live=first.claim("worker-a",None,&Boundary,&mut b)?.lease.ok_or("unclaimed")?;let seed=live.call.operation_seed("root")?;let key=live.call.idempotence_key.clone();
    let mut restarted=Journal::open(directory.path(),p,true,&mut b)?;
    let report=restarted.recover(None,32,&Boundary,&mut b)?;assert_eq!(report["tasks"][0]["status"],"live");assert_eq!(report["tasks"][0]["recovered"],false);
    drop(live);drop(first);
    restarted.recover(None,32,&Boundary,&mut b)?;
    let resumed=restarted.claim("worker-b",None,&Boundary,&mut b)?.lease.ok_or("unclaimed resumed task")?;
    assert_eq!(resumed.call.idempotence_key,key);assert_eq!(resumed.call.operation_seed("root")?,seed);assert_eq!(resumed.call.prior.stage,0);assert_eq!(resumed.call.fence,2);
    assert_eq!(resumed.call.spec.request,json!({"exact":"request","inputs":[1,2,3]}));
    Ok(())
}
#[test]
fn checkpoint_keeps_actual_bytes_state_counters_and_historical_selection_after_restart()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.submit(task("history",0),&Boundary,&mut b)?;
    let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("claim")?;let bytes=[7u8,8,9,10];
    journal.complete(&lease,outcome(&lease.call,StageStatus::Yielded,&bytes)?,timing(),&Boundary,&mut b)?;drop(lease);
    let(_,first)=journal.historical_checkpoint("history",Some(1),&mut b)?;let record=first.artifacts[0].clone();assert_eq!(first.streams["root"].counter,1);
    let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("second claim")?;assert_eq!(lease.call.prior.continuation,json!({"next":"owned phase","cursor":7}));
    journal.complete(&lease,outcome(&lease.call,StageStatus::Completed,&[42])?,timing(),&Boundary,&mut b)?;drop(lease);drop(journal);
    let journal=Journal::open(directory.path(),Policy::default(),false,&mut b)?;
    assert_eq!(journal.read_artifact_at("history",Some(1),&record,1,3,&mut b)?,[8,9]);
    let(_,last)=journal.historical_checkpoint("history",None,&mut b)?;assert_eq!(last.streams["root"].counter,2);assert_eq!(last.execution_status,"completed");
    assert_eq!(journal.state("history",&mut b)?["productAcceptance"],"not established by the scheduler");Ok(())
}
#[test]
fn dependency_cancellation_revokes_live_outputs_and_keeps_reservation_until_stopped()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut policy=Policy::default();policy.max_running=1;
    let mut journal=Journal::open(directory.path(),policy,true,&mut b)?;
    let upstream=journal.submit(task("upstream",0),&Boundary,&mut b)?;let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("claim")?;
    journal.complete(&lease,outcome(&lease.call,StageStatus::Completed,&[1,2])?,timing(),&Boundary,&mut b)?;drop(lease);
    let mut downstream=task("downstream",10);downstream.dependencies.push(Dependency{task:"upstream".into(),spec:upstream.spec,stage:None,checkpoint:None});journal.submit(downstream,&Boundary,&mut b)?;
    journal.submit(task("other",0),&Boundary,&mut b)?;
    let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("downstream claim")?;assert_eq!(lease.call.spec.id,"downstream");
    let probe=RevocationProbe::open(directory.path(),&lease.call)?;assert!(!probe.revoked()?);
    journal.interrupt("upstream","cancel",&json!({"owner":"withdrawn"}),true,&mut b)?;assert!(probe.revoked()?);
    assert!(journal.claim("second-worker",None,&Boundary,&mut b)?.lease.is_none(),"revoked running work still holds its actual reservation until interruption completes");
    assert!(journal.complete(&lease,outcome(&lease.call,StageStatus::Completed,&[99])?,timing(),&Boundary,&mut b).is_err());
    journal.abandon(&lease,&json!({"cancelled":true}),&mut b)?;drop(lease);
    assert_eq!(journal.claim("second-worker",None,&Boundary,&mut b)?.lease.ok_or("free reservation")?.call.spec.id,"other");
    assert_eq!(journal.state("downstream",&mut b)?["task"]["stage"],0);Ok(())
}
#[test]
fn changed_idempotent_request_and_changed_checkpoint_counter_are_rejected()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    journal.submit(task("stable",0),&Boundary,&mut b)?;let mut changed=task("stable",0);changed.request["inputs"][1]=json!(99);assert!(journal.submit(changed,&Boundary,&mut b).is_err());
    let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("claim")?;let mut forged=outcome(&lease.call,StageStatus::Yielded,&[])?;forged.streams.get_mut("root").ok_or("root stream")?.seed="99".repeat(32);
    assert!(journal.complete(&lease,forged,timing(),&Boundary,&mut b).is_err());Ok(())
}

#[test]
fn authenticated_context_and_actual_task_buffers_expire_with_the_claim_fence()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let policy=Policy::default();
    let mut journal=Journal::open(directory.path(),policy.clone(),true,&mut b)?;let expected=task("context",0);journal.submit(expected.clone(),&Boundary,&mut b)?;
    let first=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("first claim")?;
    let mut produced=outcome(&first.call,StageStatus::Yielded,&[4,5,6])?;produced.outputs[0].name=expected.entry.mechanism.clone();
    journal.complete(&first,produced,timing(),&Boundary,&mut b)?;drop(first);
    let lease=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("resumed claim")?;
    let binding=TaskReadBinding::for_call_bounded(directory.path().to_path_buf(),policy,&lease.call,1<<20)?;
    let context=binding.context(&mut b)?;assert_eq!(context["authenticated"],true);assert_eq!(context["request"],expected.request);
    assert_eq!(context["task"]["stage"],2);assert_eq!(context["checkpoint"]["stage"],1);assert_eq!(context["nativeState"],lease.call.prior.native_state);
    assert_eq!(context["canonicalPublicationAuthorized"],false);assert!(context.get("journal").is_none());
    let artifact=lease.call.prior.artifacts[0].clone();assert_eq!(binding.read(&artifact,1,3,&mut b)?,[5,6]);
    let receipt=journal.receipt("context",Some(1),None,&mut b)?;assert_eq!(receipt["receipt"]["actual"]["unitBoundary"],true);
    assert_eq!(journal.receipt("context",Some(1),Some(&artifact),&mut b)?["receipt"],json!({"owned":"exact unit bytes"}));
    assert!(journal.receipt("context",Some(0),Some(&artifact),&mut b).is_err());
    assert!(!journal.events("context",None,32,&mut b)?["events"].as_array().ok_or("events")?.is_empty());
    journal.interrupt("context","cancel",&json!({"owner":"stopped"}),true,&mut b)?;
    assert!(binding.context(&mut b).is_err());assert!(binding.read(&artifact,0,1,&mut b).is_err());Ok(())
}
#[test]
fn one_explicit_source_withdrawal_revokes_collection_work_and_future_submissions()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    let specification=task("source-owner",0);let owner=journal.submit(specification.clone(),&Boundary,&mut b)?;
    let first=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("first claim")?;journal.complete(&first,outcome(&first.call,StageStatus::Completed,&[7])?,timing(),&Boundary,&mut b)?;drop(first);
    let mut dependent=task("consumer",10);dependent.dependencies.push(Dependency{task:owner.id,spec:owner.spec,stage:None,checkpoint:None});journal.submit(dependent,&Boundary,&mut b)?;
    let live=journal.claim("worker",None,&Boundary,&mut b)?.lease.ok_or("consumer claim")?;let probe=RevocationProbe::open(directory.path(),&live.call)?;
    let result=journal.invalidate_source(&specification.entry.namespace,&specification.entry.revision,&json!({"owner":"source evidence withdrawn"}),&mut b)?;
    assert_eq!(result["affected"],2);assert!(probe.revoked()?);assert!(journal.complete(&live,outcome(&live.call,StageStatus::Completed,&[8])?,timing(),&Boundary,&mut b).is_err());
    let late=journal.submit(task("late-entry",0),&Boundary,&mut b)?;assert_eq!(late.status,"invalidated");
    let(_,history)=journal.historical_checkpoint("source-owner",Some(1),&mut b)?;assert_eq!(journal.read_artifact_at("source-owner",Some(1),&history.artifacts[0],0,1,&mut b)?,[7]);Ok(())
}

#[test]
fn task_persistence_cannot_borrow_its_live_stage_outcome_or_database_bytes()->Result<()>{
    struct PersistenceBoundary{limit:u64}
    impl Admission for PersistenceBoundary{
        fn validate(&self,spec:&TaskSpec,prior:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{Boundary.validate(spec,prior,b)}
        fn rebase(&self,before:&TaskSpec,cp:&Checkpoint,spec:&TaskSpec,b:&mut Budget<'_>)->Result<()>{Boundary.rebase(before,cp,spec,b)}
        fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{
            b.charge(13,0)?;
            assert_eq!(b.limits.memory_bytes,self.limit);
            Err("E_RESOURCE_EXHAUSTED: independent persistence fault".into())
        }
    }
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    journal.submit(task("retained-stage",0),&Boundary,&mut b)?;
    let lease=journal.claim_task("owner","retained-stage",&Boundary,&mut b)?.lease.ok_or("claim")?;
    let result=outcome(&lease.call,StageStatus::Completed,&[1,2,3])?;
    let peak=lease.call.host_resident_bytes()?+result.resident_bytes()?;
    let before=b.work;let outer=b.limits.memory_bytes;
    let fault=PersistenceBoundary{limit:lease.call.resources.memory_bytes.min(outer)-peak};
    assert!(journal.complete(&lease,result,timing(),&fault,&mut b).is_err());
    assert_eq!(b.work,before+13);
    assert_eq!(b.limits.memory_bytes,outer);
    assert_eq!(journal.historical_checkpoint("retained-stage",None,&mut b)?.1.stage,0);
    journal.abandon(&lease,&json!({"cause":"admitted persistence rejected"}),&mut b)?;
    assert_eq!(journal.state("retained-stage",&mut b)?["task"]["status"],"paused");
    Ok(())
}
