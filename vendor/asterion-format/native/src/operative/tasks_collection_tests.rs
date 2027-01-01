//! Future actual-journal counterexamples. These isolate collection scheduling
//! and do not impersonate Character competence or independent acceptance.
//! These fixtures exercise real journal writes, exact entry bindings and fences.
use super::*;
use crate::neutral::{NamespaceId,SemanticId};

fn limits()->Limits{Limits{work:1_000_000_000,read_bytes:512<<20,output_bytes:256<<20,memory_bytes:256<<20,depth:128,branches:1_000_000}}
fn scope()->String{"12".repeat(32)}
fn entry_value(index:u64,retired:bool)->Value{
    let owner=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);let mut local=(index+1).to_be_bytes().repeat(2);local[6]=0x40;local[8]=0x80;
    let object=SemanticId{namespace:owner,local:local.try_into().expect("fixture semantic identity")};
    json!({"identity":format!("CH{index:06}"),"object":object.to_string(),"revision":"34".repeat(32),"lifecycle":if retired{"retired"}else{"active"},
        "attributes":{},"evidence":[],"character":null,"approvedSelection":{"owner":"preserve"}})
}
fn page(entries:Vec<Value>,next:Value,count:u64)->Value{json!({"entries":entries,"next_cursor":next,"complete":next.is_null(),"canonical_order":true,"count":count})}
fn start(journal:&mut Journal,b:&mut Budget<'_>)->Result<()>{journal.collection_schema(b)?;journal.collection_start("collection",&scope(),&json!({"unitScope":"scheduler-only"}),b)?;Ok(())}

#[test]
fn page_cursor_and_every_identity_commit_together_and_replay_preserves_retired_rows()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;start(&mut journal,&mut b)?;
    let first=page(vec![entry_value(1,false)],json!({"after":1}),2);
    journal.collection_page("collection",&scope(),&Value::Null,&first,&json!({"actualCall":1}),&mut b)?;
    // An identical source page can have a different measured invocation
    // receipt. Neither a duplicate identity nor an extra cursor is inserted.
    journal.collection_page("collection",&scope(),&Value::Null,&first,&json!({"actualCall":2}),&mut b)?;
    assert_eq!(journal.collection_run("collection",&mut b)?["entries"],1);
    assert!(journal.collection_page("collection",&scope(),&json!({"after":1}),&page(vec![],Value::Null,2),&json!({}),&mut b).is_err());
    assert_eq!(journal.collection_run("collection",&mut b)?["cursor"],json!({"after":1}));
    assert!(journal.collection_page("collection",&scope(),&json!({"after":1}),&page(vec![entry_value(1,false)],Value::Null,2),&json!({}),&mut b).is_err());
    let finished=journal.collection_page("collection",&scope(),&json!({"after":1}),&page(vec![entry_value(2,true)],Value::Null,2),&json!({}),&mut b)?;
    assert_eq!(finished["enumerated"],true);drop(journal);
    let reopened=Journal::open(directory.path(),Policy::default(),false,&mut b)?;
    assert_eq!(reopened.collection_items("collection",None,2,&mut b)?["entries"][1]["source"]["lifecycle"],"retired");
    assert_eq!(reopened.collection_counts("collection",&mut b)?["pending"],2);Ok(())
}

#[test]
fn working_and_published_storage_remain_reserved_across_restart_and_release_once()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;start(&mut journal,&mut b)?;
    journal.collection_page("collection",&scope(),&Value::Null,&page(vec![entry_value(1,false),entry_value(2,false)],Value::Null,2),&json!({}),&mut b)?;
    assert!(journal.collection_reserve("collection","CH000001",1000,500,1000,1000,1,&mut b)?);
    assert!(!journal.collection_reserve("collection","CH000002",1000,500,1000,1000,1,&mut b)?);drop(journal);
    let mut reopened=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    assert!(!reopened.collection_reserve("collection","CH000002",1000,500,1000,1000,1,&mut b)?);
    reopened.collection_result("collection","CH000001","unavailable",&json!({"actualMissingEvidence":true}),true,None,&mut b)?;
    reopened.collection_result("collection","CH000001","unavailable",&json!({"actualMissingEvidence":true}),true,None,&mut b)?;
    assert!(reopened.collection_reserve("collection","CH000002",1000,500,1000,1000,1,&mut b)?);
    assert_eq!(reopened.collection_counts("collection",&mut b)?["unavailable"],1);
    let allocated:u64=reopened.db.query_row("SELECT value FROM statistics WHERE key='collection_workspace'",[],|r|r.get(0))?;assert_eq!(allocated,1000);Ok(())
}

#[test]
fn final_sweep_binds_its_cursor_to_one_revision_and_cannot_turn_a_failed_entry_complete()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;start(&mut journal,&mut b)?;
    journal.collection_page("collection",&scope(),&Value::Null,&page(vec![entry_value(1,false),entry_value(2,true)],Value::Null,2),&json!({}),&mut b)?;
    let old="56".repeat(32);let new="78".repeat(32);journal.collection_sweep_start("collection",&old,&mut b)?;
    assert!(journal.collection_sweep_item("collection",&old,1,true,&json!({}),&mut b).is_err());
    journal.collection_sweep_item("collection",&old,0,false,&json!({"verified":false,"missing":"actual independent observation"}),&mut b)?;
    journal.collection_sweep_item("collection",&old,1,true,&json!({"verified":true,"lifecycle":"retired"}),&mut b)?;
    assert_eq!(journal.collection_swept("collection",&old,&mut b)?,1);
    journal.collection_sweep_start("collection",&new,&mut b)?;assert_eq!(journal.collection_swept("collection",&new,&mut b)?,0);
    assert!(journal.collection_sweep_item("collection",&old,0,true,&json!({}),&mut b).is_err());
    assert_eq!(journal.collection_entry("collection","CH000001",&mut b)?["audit"]["missing"],"actual independent observation");Ok(())
}

struct Boundary;
impl Admission for Boundary{
    fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,_:&mut Budget<'_>)->Result<()>{Err("unit fixture does not authorize rebase".into())}
    fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
}
fn task()->TaskSpec{
    let namespace=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);let object=entry_value(1,false)["object"].as_str().expect("fixture identity").to_owned();let hash="ab".repeat(32);
    TaskSpec{protocol:"asterion.task/1".into(),id:"item-task".into(),entry:Entry{namespace:namespace.to_string(),revision:hash.clone(),operation:"future-unit-constructor".into(),mechanism:object,body:hash.clone(),contract:hash.clone(),closure:hash.clone()},
        request:json!({"fixture":"journal boundary only"}),context:json!({"collection":{"run":"collection","scope":scope()}}),
        pins:vec![Pin{namespace:namespace.to_string(),revision:hash.clone(),manifest:hash.clone(),roots:BTreeSet::from([hash])}],streams:BTreeMap::from([("collection".into(),SeedStream{seed:"17".repeat(32),counter:0})]),
        numeric_policy:json!("strict-reference-v1"),dependencies:vec![],priority:0,resources:Resources{work:1000,memory_bytes:64<<20,read_bytes:1<<20,output_bytes:1<<20,wall_nanos:1_000_000_000,cpu_nanos:1_000_000_000},
        continuation_protocol:Some(HOST_COLLECTION_PROTOCOL.into()),rebase:None}
}

#[test]
fn collection_pause_revokes_a_live_stage_and_ordinary_native_callbacks_cannot_admit_host_phases()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;start(&mut journal,&mut b)?;
    journal.collection_page("collection",&scope(),&Value::Null,&page(vec![entry_value(1,false)],Value::Null,1),&json!({}),&mut b)?;
    let source=journal.collection_entry("collection","CH000001",&mut b)?["sourceDigest"].as_str().ok_or("fixture source digest")?.to_owned();
    assert!(journal.collection_reserve("collection","CH000001",1000,500,1000,1000,1,&mut b)?);
    let mut specification=task();specification.context["collection"]["identity"]=json!("CH000001");specification.context["collection"]["sourceDigest"]=json!(source);
    journal.submit(specification.clone(),&Boundary,&mut b)?;
    assert!(journal.collection_bind_task("collection","CH000001","wrong-source",&specification.id,&mut b).is_err());
    journal.collection_bind_task("collection","CH000001",&source,&specification.id,&mut b)?;
    let attempt=journal.claim_task("unit-worker",&specification.id,&Boundary,&mut b)?;
    assert!(attempt.pending.is_empty(),"{:?}",attempt.pending);
    let lease=attempt.lease.ok_or("fixture claim")?;
    let probe=RevocationProbe::open(directory.path(),&lease.call)?;assert!(!probe.revoked()?);
    journal.collection_control("collection","paused",&mut b)?;assert!(probe.revoked()?);assert!(journal.validate_claim(&lease.call,&mut b).is_err());
    let ordinary=crate::native_tasks::NativeAdmission::new(&json!({"files":[{"namespace":specification.entry.namespace,"revision":specification.entry.revision,"path":"not-opened-by-this-negative-fixture"}],"trustedKeys":{}}))?;
    let error=ordinary.validate(&specification,None,&mut b).expect_err("ordinary callback must not execute a host continuation");assert!(error.to_string().starts_with("E_PERMISSION"));Ok(())
}

#[test]
fn fifty_thousand_identity_frontier_uses_bounded_pages_and_exact_counters()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut grant=limits();grant.read_bytes=8<<30;grant.output_bytes=2<<30;grant.work=100_000_000_000;
    let mut b=Budget::new(grant,&cancel);let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;start(&mut journal,&mut b)?;
    let total=50_000u64;let mut cursor=Value::Null;let mut first=0;
    while first<total{let end=(first+64).min(total);let next=if end==total{Value::Null}else{json!({"after":end})};
        journal.collection_page("collection",&scope(),&cursor,&page((first..end).map(|n|entry_value(n+1,n%997==0)).collect(),next.clone(),total),&json!({"unitPage":first}),&mut b)?;
        cursor=next;first=end;
    }
    assert_eq!(journal.collection_counts("collection",&mut b)?["pending"],total);assert_eq!(journal.collection_run("collection",&mut b)?["entries"],total);
    let page=journal.collection_items("collection",Some(total-18),16,&mut b)?;assert_eq!(page["entries"].as_array().ok_or("actual bounded page")?.len(),16);assert_eq!(page["complete"],false);
    let last=journal.collection_items("collection",page["after"].as_u64(),16,&mut b)?;assert_eq!(last["entries"].as_array().ok_or("last bounded page")?.len(),1);assert_eq!(last["complete"],true);Ok(())
}
