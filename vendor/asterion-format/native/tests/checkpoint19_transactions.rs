//! Future D22/G03/G12 transaction falsification over real signed neutral files.
//! These tests are source only during the Checkpoint 19 implementation phase.
use asterion_store::{Result,native_session::native_value,native_transactions::PackageAdmission,
    neutral::{ChunkKind,ChunkWrite,cbor,container::{Writer,Reader,ReadLimits},
        identity::{NamespaceId,SemanticId,Genesis,RevisionManifest,SignedManifest,AuthorityScope,TrustedKeys,Digest},merkle::MerkleMap},
    operative::{self,Budget,Limits,transactions::{Admission,Journal,HeadVector,ReadGuard,Proposal,DecisionReceipt,Decision}}};
use ed25519_dalek::{SigningKey,Signer};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},path::{Path,PathBuf},sync::atomic::AtomicBool};

// These scenarios intentionally combine several independently metered signed
// opens, admission attempts and decisions. Keep read/output/memory ceilings
// unchanged so the intended denial axis, not an earlier signature, is tested.
fn transaction_limits()->Limits{Limits{work:500_000_000,..Limits::default()}}

struct Fixture{path:PathBuf,key:SigningKey,namespace:NamespaceId,object:SemanticId,
    old:Digest,new:Digest,old_record:Digest,trust:TrustedKeys}
fn fixture(path:&Path,byte:u8)->Result<Fixture>{fixture_with_evidence(path,byte,false)}
fn fixture_with_evidence(path:&Path,byte:u8,evidence:bool)->Result<Fixture>{
    // Explicit deterministic conformance keys; never production credentials.
    let key=SigningKey::from_bytes(&[byte;32]);
    let mut raw=[byte;16];raw[6]=0x40|(raw[6]&15);raw[8]=0x80|(raw[8]&63);let namespace=NamespaceId(raw);
    let mut local=[byte.wrapping_add(1);16];local[6]=0x40|(local[6]&15);local[8]=0x80|(local[8]&63);
    let object=SemanticId{namespace,local};object.validate()?;
    let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
    let mut writer=Writer::create(path,ReadLimits::default())?;
    let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"deferred-transaction-conformance",&key)?.bytes()?)?;
    let record=|remaining:u64|json!({"id":object.to_string(),"kind":"Object","type":"constraint:remaining-tolerance",
        "authority":namespace.to_string(),"payload":{"remaining":remaining}});
    let old_record=writer.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&record(1))?,Default::default())?)?;
    let map=MerkleMap::default().insert(&mut writer,&object.key(),old_record)?;
    let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
    manifest.semantic_roots.insert("objects".into(),map.root.ok_or("absent semantic root")?);
    if evidence{manifest.evidence_roots.insert(writer.put(ChunkKind::NATIVE,b"retained original measurement")?);}
    let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?;
    let old=signed.manifest.digest()?;
    writer.commit(signed,|m|trust.authorize(m),&AtomicBool::new(false))?;drop(writer);
    let reader=Reader::open(path,ReadLimits::default(),|m|trust.authorize(m))?;
    let mut manifest=reader.manifest().manifest.clone();manifest.parents=vec![old];
    let mut writer=Writer::append(path,ReadLimits::default(),old,|m|trust.authorize(m))?;
    let changed=writer.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&record(0))?,Default::default())?)?;
    let map=(MerkleMap{root:manifest.semantic_roots.get("objects").copied()}).insert(&mut writer,&object.key(),changed)?;
    manifest.semantic_roots.insert("objects".into(),map.root.ok_or("absent changed semantic root")?);
    let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?;
    let new=signed.manifest.digest()?;
    writer.commit(signed,|m|trust.authorize(m),&AtomicBool::new(false))?;
    Ok(Fixture{path:path.into(),key,namespace,object,old,new,old_record,trust})
}
fn proof(key:&SigningKey,domain:&str,body:&Value)->Result<Value>{
    let hash=operative::digest(domain,body)?;let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
    Ok(json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(hash.as_bytes()).to_bytes())}))
}
fn proposal(id:&str,parent:HeadVector,target:&Fixture,read:&[&Fixture],coordinator:&Fixture)->Result<Proposal>{
    let mut p=Proposal{id:id.into(),parent,heads:BTreeMap::from([(target.namespace.to_string(),target.new.to_string())]),
        reads:read.iter().map(|file|ReadGuard{namespace:file.namespace.to_string(),revision:file.old.to_string(),
            records:BTreeMap::from([(format!("objects/{}",file.object),file.old_record.to_string())]),ranges:BTreeMap::new(),constraints:BTreeSet::new()}).collect(),
        writes:BTreeMap::from([(target.namespace.to_string(),BTreeSet::from([target.object.to_string()]))]),
        obligations:Vec::new(),witnesses:BTreeSet::new(),authority:Value::Null,retention_roots:BTreeSet::new(),coordinator:Some(coordinator.namespace.to_string())};
    let mut body=serde_json::to_value(&p)?;body.as_object_mut().ok_or("proposal object")?.remove("authority");
    p.authority=json!({"grants":[{"namespace":target.namespace.to_string(),"proof":proof(&target.key,"transaction-proposal",&body)?}]});Ok(p)
}
fn decision(p:&Proposal,digest:&str,coordinator:&Fixture,value:Decision)->Result<DecisionReceipt>{
    let mut receipt=DecisionReceipt{transaction:p.id.clone(),proposal_digest:digest.into(),coordinator:coordinator.namespace.to_string(),
        decision:value,participants:BTreeMap::from([("local-store".into(),digest.into())]),signature:Value::Null};
    let mut body=serde_json::to_value(&receipt)?;body.as_object_mut().ok_or("receipt object")?.remove("signature");
    receipt.signature=proof(&coordinator.key,"transaction-decision",&body)?;Ok(receipt)
}
fn admission(files:&[&Fixture],coordinator:&Fixture)->PackageAdmission{
    let mut trust=TrustedKeys::default();for file in files{trust.keys.extend(file.trust.keys.clone());}
    PackageAdmission{files:files.iter().map(|file|(file.namespace.to_string(),file.path.clone())).collect(),trust,
        coordinators:BTreeSet::from([coordinator.namespace.to_string()]),independent_evaluators:BTreeSet::new(),participant:"local-store".into()}
}

#[test]
fn write_skew_is_rejected_before_publication_and_old_snapshots_remain_readable()->Result<()>{
    let root=tempfile::tempdir()?;let a=fixture(&root.path().join("a.asterion"),11)?;let b=fixture(&root.path().join("b.asterion"),21)?;
    let authority=admission(&[&a,&b],&a);let journal=Journal::open(root.path().join("heads"))?;
    journal.initialize(BTreeMap::from([(a.namespace.to_string(),a.old.to_string()),(b.namespace.to_string(),b.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let pa=proposal("consume-a",parent.clone(),&a,&[&a,&b],&a)?;let pb=proposal("consume-b",parent.clone(),&b,&[&a,&b],&a)?;
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);
    let vote=journal.prepare(&pa,&authority,&mut budget)?;
    assert!(journal.prepare(&pb,&authority,&mut budget).is_err());
    assert_eq!(journal.current()?,parent);
    let updated=journal.decide(&decision(&pa,&vote,&a,Decision::Commit)?,&authority)?;
    assert_eq!(updated.heads[&a.namespace.to_string()],a.new.to_string());
    assert_eq!(updated.heads[&b.namespace.to_string()],b.old.to_string());
    assert!(journal.prepare(&pb,&authority,&mut budget).is_err());
    assert_eq!(Reader::open_revision(&a.path,ReadLimits::default(),a.old,|m|a.trust.authorize(m))?.revision(),a.old);
    assert_eq!(journal.prepare(&pa,&authority,&mut budget)?,vote);
    assert_eq!(journal.decide(&decision(&pa,&vote,&a,Decision::Commit)?,&authority)?,updated);
    Ok(())
}

#[test]
fn a_missing_coordinator_decision_blocks_and_an_authorized_abort_releases_reservations()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("participant.asterion"),31)?;
    let authority=admission(&[&file],&file);let path=root.path().join("journal");let journal=Journal::open(&path)?;
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let p=proposal("interrupted-prepare",parent.clone(),&file,&[&file],&file)?;
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);
    let vote=journal.prepare(&p,&authority,&mut budget)?;drop(journal);
    let recovered=Journal::open(&path)?;let pending=recovered.recover(&authority)?;
    assert_eq!(pending[0]["status"],"prepared_pending_decision");assert_eq!(recovered.current()?,parent);
    let mut forged=decision(&p,&vote,&file,Decision::Commit)?;forged.participants.clear();
    assert!(recovered.decide(&forged,&authority).is_err());
    assert_eq!(recovered.decide(&decision(&p,&vote,&file,Decision::Abort)?,&authority)?,parent);
    let next=proposal("new-attempt",parent,&file,&[&file],&file)?;
    recovered.prepare(&next,&authority,&mut budget)?;Ok(())
}

#[test]
fn undeclared_changes_and_absent_retention_bytes_do_not_pass_admission()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("candidate.asterion"),41)?;
    let authority=admission(&[&file],&file);let parent=HeadVector{epoch:0,heads:BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),transaction:None};
    let mut p=proposal("hidden-change",parent,&file,&[&file],&file)?;
    let wrong=SemanticId::mint(file.namespace)?.to_string();p.writes.insert(file.namespace.to_string(),BTreeSet::from([wrong]));
    let mut body=serde_json::to_value(&p)?;body.as_object_mut().ok_or("proposal object")?.remove("authority");
    p.authority=json!({"grants":[{"namespace":file.namespace.to_string(),"proof":proof(&file.key,"transaction-proposal",&body)?}]});
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);
    assert!(authority.authorize(&p,&mut budget).is_err());
    assert!(authority.verify_closure(&file.namespace.to_string(),&file.new.to_string(),&BTreeSet::from(["00".repeat(32)]),&mut budget).is_err());
    Ok(())
}

#[test]
fn aborted_physical_candidates_do_not_replace_the_published_head()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("owned.asterion"),51)?;
    let journal=Journal::open(root.path().join("head-vector"))?;
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let namespace=file.namespace.to_string();let keys=BTreeMap::from([(namespace.clone(),vec![file.key.verifying_key().to_bytes().iter().map(|b|format!("{b:02x}")).collect::<String>()])]);
    let session=asterion_store::native_session::NativeSession::open(&file.path,&json!({"trustedKeys":keys,
        "publication":{"journal":root.path().join("head-vector"),"participant":"local-store"}}))?;
    use asterion_store::operative::Snapshot;
    assert_eq!(session.source.revision(),file.old.to_string());
    assert_eq!(Reader::open(&file.path,ReadLimits::default(),|m|file.trust.authorize(m))?.revision(),file.new);
    Ok(())
}

#[test]
fn cancelled_or_exhausted_admission_never_prepares_or_publishes()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("bounded.asterion"),61)?;
    let authority=admission(&[&file],&file);let journal=Journal::open(root.path().join("journal"))?;
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let p=proposal("bounded-prepare",parent.clone(),&file,&[&file],&file)?;
    let cancellation=AtomicBool::new(true);let mut cancelled=Budget::new(transaction_limits(),&cancellation);
    assert!(journal.prepare(&p,&authority,&mut cancelled).is_err());assert!(journal.prepared(&p.id)?.is_none());assert_eq!(journal.current()?,parent);
    let cancel=AtomicBool::new(false);
    let mut insufficient_work=Budget::new(Limits::default(),&cancel);
    assert!(journal.prepare(&p,&authority,&mut insufficient_work).unwrap_err().to_string().contains("native query budget (work:"));
    assert!(journal.prepared(&p.id)?.is_none());assert_eq!(journal.current()?,parent);
    let mut grant=transaction_limits();grant.read_bytes=31;
    let mut tiny=Budget::new(grant,&cancel);assert!(journal.prepare(&p,&authority,&mut tiny).is_err());assert!(journal.prepared(&p.id)?.is_none());
    let mut sufficient=Budget::new(transaction_limits(),&cancel);let vote=journal.prepare(&p,&authority,&mut sufficient)?;
    assert!(sufficient.read_bytes>32+112);assert!(sufficient.work>1);
    let mut cancelled=Budget::new(transaction_limits(),&cancellation);
    assert!(journal.decide_bounded(&decision(&p,&vote,&file,Decision::Commit)?,&authority,&mut cancelled).is_err());
    assert_eq!(journal.current()?,parent);
    let mut sufficient=Budget::new(transaction_limits(),&cancel);
    assert_eq!(journal.decide_bounded(&decision(&p,&vote,&file,Decision::Abort)?,&authority,&mut sufficient)?,parent);Ok(())
}

#[test]
fn exact_index_admission_is_root_bound_and_cached_only_after_success()->Result<()>{
    use std::{cell::Cell,sync::Arc};use asterion_store::operative::Snapshot;
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("index.asterion"),71)?;
    let reader=Reader::open_revision(&file.path,ReadLimits::default(),file.old,|m|file.trust.authorize(m))?;
    let cancel=AtomicBool::new(false);let reads=Cell::new(0usize);
    let store=reader.checked(|_|{reads.set(reads.get()+1);Ok(8<<20)},&cancel);
    assert!(reader.verify_semantic_index("objects",&store,0,8<<20,&cancel).is_err());
    let first=reader.verify_semantic_index("objects",&store,100,8<<20,&cancel)?;assert_eq!(first.entries,1);assert!(first.nodes_read>0);
    let counted=reads.get();assert_eq!(reader.verify_semantic_index("objects",&store,0,8<<20,&cancel)?.nodes_read,0);assert_eq!(reads.get(),counted);drop(store);
    let snapshot=asterion_store::native_session::PackageSnapshot::new(Arc::new(reader));let mut budget=Budget::new(Limits::default(),&cancel);
    assert_eq!(snapshot.record("objects",&file.object.to_string(),&mut budget)?.ok_or("record")?["payload"]["remaining"],1);
    assert!(snapshot.record("objects",&SemanticId::mint(file.namespace)?.to_string(),&mut budget)?.is_none());
    let newer=Reader::open(&file.path,ReadLimits::default(),|m|file.trust.authorize(m))?;
    assert!(newer.verify_semantic_index("objects",&newer,0,8<<20,&cancel).is_err());Ok(())
}

#[test]
fn joint_current_resolution_blocks_partial_delivery_and_requires_both_actual_sources()->Result<()>{
    let root=tempfile::tempdir()?;let a=fixture(&root.path().join("a.asterion"),81)?;let b=fixture(&root.path().join("b.asterion"),91)?;
    let path_a=root.path().join("store-a");let path_b=root.path().join("store-b");let ja=Journal::open(&path_a)?;let jb=Journal::open(&path_b)?;
    ja.initialize(BTreeMap::from([(a.namespace.to_string(),a.old.to_string())]),|_|Ok(()))?;jb.initialize(BTreeMap::from([(b.namespace.to_string(),b.old.to_string())]),|_|Ok(()))?;
    let pa=proposal("joint-current",ja.current()?,&a,&[&a],&a)?;let pb=proposal("joint-current",jb.current()?,&b,&[&b],&a)?;
    let mut aa=admission(&[&a,&b],&a);aa.participant="store-a".into();let mut ab=admission(&[&a,&b],&a);ab.participant="store-b".into();
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);let va=ja.prepare(&pa,&aa,&mut budget)?;let vb=jb.prepare(&pb,&ab,&mut budget)?;
    let votes=BTreeMap::from([("store-a".to_owned(),va.clone()),("store-b".to_owned(),vb.clone())]);
    let common=json!({"transaction":"joint-current","decision":"commit","proposals":votes,"votes":votes});
    ja.record_coordinator("joint-current",&json!({"coordinator":a.namespace.to_string(),"body":common,"proof":proof(&a.key,"coordinator-decision",&common)?}))?;
    let receipt=|digest:&str|->Result<DecisionReceipt>{let mut r=DecisionReceipt{transaction:"joint-current".into(),proposal_digest:digest.into(),coordinator:a.namespace.to_string(),
        decision:Decision::Commit,participants:votes.clone(),signature:Value::Null};let mut body=serde_json::to_value(&r)?;body.as_object_mut().ok_or("receipt")?.remove("signature");r.signature=proof(&a.key,"transaction-decision",&body)?;Ok(r)};
    ja.decide(&receipt(&va)?,&aa)?;
    let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
    let keys=BTreeMap::from([(a.namespace.to_string(),vec![hex(&a.key.verifying_key().to_bytes())]),(b.namespace.to_string(),vec![hex(&b.key.verifying_key().to_bytes())])]);
    let files_a=BTreeMap::from([(a.namespace.to_string(),a.path.clone())]);let files_b=BTreeMap::from([(b.namespace.to_string(),b.path.clone())]);
    // A joint read verifies both participants' signed source and closure under one grant.
    let coherent_limits=transaction_limits();
    let q=json!({"operation":"coherentState","journal":path_a,"participant":"store-a","files":files_a,"trustedKeys":keys,"budget":coherent_limits,
        "coordinators":[a.namespace.to_string()],"transaction":"joint-current","coordinatorJournal":path_a,"participants":{
            "store-a":{"journal":path_a,"files":files_a},"store-b":{"journal":path_b,"files":files_b}}});
    assert!(asterion_store::native_transactions::request(&q,&cancel).unwrap_err().to_string().contains("E_PENDING"));
    jb.decide(&receipt(&vb)?,&ab)?;
    let mut underfunded=q.clone();underfunded["budget"]=serde_json::to_value(Limits::default())?;
    assert!(asterion_store::native_transactions::request(&underfunded,&cancel).unwrap_err().to_string().contains("E_RESOURCE_EXHAUSTED"));
    let current=asterion_store::native_transactions::request(&q,&cancel)?;assert_eq!(current["status"],"coherent_current");assert!(current.get("epoch").is_none());
    assert_eq!(current["heads"][a.namespace.to_string()],a.new.to_string());assert_eq!(current["heads"][b.namespace.to_string()],b.new.to_string());
    assert_eq!(current["participants"]["store-a"]["vector"]["transaction"],"joint-current");
    std::fs::remove_file(&b.path)?;
    assert!(asterion_store::native_transactions::request(&q,&cancel).unwrap_err().to_string().contains("E_PENDING"));
    assert_eq!(Reader::open_revision(&a.path,ReadLimits::default(),a.old,|m|a.trust.authorize(m))?.revision(),a.old);Ok(())
}

#[test]
fn legacy_prepare_without_retention_cannot_vote_or_commit_until_exact_replay()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("retention.asterion"),101)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;let authority=admission(&[&file],&file);
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let p=proposal("lost-retention",parent.clone(),&file,&[&file],&file)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(transaction_limits(),&cancel);
    let digest=journal.prepare(&p,&authority,&mut b)?;
    // Older builds could expose prepare before creating the retention record.
    std::fs::remove_file(path.join("retain-lost-retention.json"))?;drop(journal);
    let journal=Journal::open(&path)?;
    assert!(journal.prepared_bounded(&p.id,&mut b).unwrap_err().to_string().contains("E_PENDING"));
    assert_eq!(journal.recover(&authority)?[0]["status"],"prepare_retention_pending");
    assert!(journal.decide(&decision(&p,&digest,&file,Decision::Commit)?,&authority).is_err());
    assert_eq!(journal.current()?,parent);
    assert_eq!(journal.prepare(&p,&authority,&mut b)?,digest);
    assert!(path.join("retain-lost-retention.json").is_file());
    assert_eq!(journal.decide(&decision(&p,&digest,&file,Decision::Commit)?,&authority)?.transaction.as_deref(),Some(p.id.as_str()));
    Ok(())
}

#[test]
fn interrupted_pointer_intent_rebases_only_disjoint_heads_before_roll_forward()->Result<()>{
    let root=tempfile::tempdir()?;let file_a=fixture(&root.path().join("a.asterion"),102)?;let file_b=fixture(&root.path().join("b.asterion"),103)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;let authority=admission(&[&file_a,&file_b],&file_a);
    journal.initialize(BTreeMap::from([(file_a.namespace.to_string(),file_a.old.to_string()),(file_b.namespace.to_string(),file_b.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let a=proposal("before-replace",parent.clone(),&file_a,&[&file_a],&file_a)?;
    let b=proposal("other-owner",parent.clone(),&file_b,&[&file_b],&file_a)?;
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);
    let da=journal.prepare(&a,&authority,&mut budget)?;let db=journal.prepare(&b,&authority,&mut budget)?;
    let commit_a=decision(&a,&da,&file_a,Decision::Commit)?;
    // Independent fault cuts: exact signed decision and old temporary intent
    // are durable but the pointer replacement has not occurred yet.
    std::fs::write(path.join("decision-before-replace.json"),operative::canonical(&serde_json::to_value(&commit_a)?)?)?;
    let mut stale=parent.clone();stale.epoch+=1;stale.transaction=Some(a.id.clone());stale.heads.extend(a.heads.clone());
    let stale_value=serde_json::to_value(&stale)?;let stale_hash=operative::digest("head-vector",&stale_value)?;
    std::fs::write(path.join(format!("vector-{stale_hash}.json")),operative::canonical(&stale_value)?)?;
    std::fs::write(path.join("pointer-before-replace.pending"),operative::canonical(&json!({"vector":stale_hash}))?)?;
    let advanced=journal.decide(&decision(&b,&db,&file_a,Decision::Commit)?,&authority)?;
    assert_eq!(advanced.heads[&file_a.namespace.to_string()],file_a.old.to_string());drop(journal);
    let recovered=Journal::open(&path)?;
    let report=recovered.recover(&authority)?;
    assert_eq!(report[0]["transaction"],a.id);
    let current=recovered.current()?;assert_eq!(current.epoch,advanced.epoch+1);
    assert_eq!(current.heads[&file_a.namespace.to_string()],file_a.new.to_string());
    assert_eq!(current.heads[&file_b.namespace.to_string()],file_b.new.to_string());Ok(())
}

#[test]
fn completion_history_survives_another_commit_after_pointer_replacement()->Result<()>{
    let root=tempfile::tempdir()?;let file_a=fixture(&root.path().join("a.asterion"),104)?;let file_b=fixture(&root.path().join("b.asterion"),105)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;let authority=admission(&[&file_a,&file_b],&file_a);
    journal.initialize(BTreeMap::from([(file_a.namespace.to_string(),file_a.old.to_string()),(file_b.namespace.to_string(),file_b.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let a=proposal("visible-unfinished",parent.clone(),&file_a,&[&file_a],&file_a)?;
    let b=proposal("later-independent",parent,&file_b,&[&file_b],&file_a)?;
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(transaction_limits(),&cancel);
    let da=journal.prepare(&a,&authority,&mut budget)?;let db=journal.prepare(&b,&authority,&mut budget)?;
    let receipt_a=decision(&a,&da,&file_a,Decision::Commit)?;
    let historical=journal.decide(&receipt_a,&authority)?;
    // Reproduce a crash after durable CURRENT and before its done marker.
    std::fs::remove_file(path.join("done-visible-unfinished.json"))?;drop(journal);
    let reopened=Journal::open(&path)?;
    let latest=reopened.decide(&decision(&b,&db,&file_a,Decision::Commit)?,&authority)?;
    assert_eq!(latest.epoch,historical.epoch+1);
    assert_eq!(reopened.current()?,latest);
    assert!(reopened.finished_bounded(&receipt_a,&mut budget)?);
    assert_eq!(reopened.completion_vector_bounded(&receipt_a,&authority,&mut budget)?,Some(historical));
    assert_eq!(reopened.decide(&receipt_a,&authority)?,latest);
    assert_eq!(reopened.current()?,latest);Ok(())
}

#[test]
fn visible_commit_recovery_repairs_only_its_exact_completion_after_coordinator_revocation()->Result<()>{
    let root=tempfile::tempdir()?;
    let a=fixture(&root.path().join("visible.asterion"),172)?;
    let b=fixture(&root.path().join("pending.asterion"),173)?;
    let coordinator=fixture(&root.path().join("coordinator.asterion"),174)?;
    let path=root.path().join("journal");
    let journal=Journal::open(&path)?;
    let mut authority=admission(&[&a,&b,&coordinator],&coordinator);
    journal.initialize(BTreeMap::from([(a.namespace.to_string(),a.old.to_string()),
        (b.namespace.to_string(),b.old.to_string())]),|_|Ok(()))?;
    let cancel=AtomicBool::new(false);
    let mut budget=Budget::new(transaction_limits(),&cancel);
    let p=proposal("visible-before-revocation",journal.current()?,&a,&[&a],&coordinator)?;
    let vote=journal.prepare(&p,&authority,&mut budget)?;
    let receipt=decision(&p,&vote,&coordinator,Decision::Commit)?;
    let visible=journal.decide_bounded(&receipt,&authority,&mut budget)?;
    let next=proposal("unpublished-before-revocation",visible.clone(),&b,&[&b],&coordinator)?;
    let next_vote=journal.prepare(&next,&authority,&mut budget)?;
    let next_receipt=decision(&next,&next_vote,&coordinator,Decision::Commit)?;
    // Model interruption after CURRENT replacement but before its completion record.
    std::fs::remove_file(path.join(format!("done-{}.json",p.id)))?;
    drop(journal);

    authority.trust.revoked.insert(coordinator.key.verifying_key().to_bytes());
    let reopened=Journal::open(&path)?;
    let reports=reopened.recover(&authority)?;
    assert!(reports.iter().any(|entry|entry["transaction"]==p.id&&entry["decision"]=="commit"));
    assert!(reopened.finished_bounded(&receipt,&mut budget)?);
    assert_eq!(reopened.current()?,visible);
    // Finalizing the existing commit did not grant new decisions or access
    // to historical evidence under a revoked read/admission configuration.
    assert!(reopened.completion_vector_bounded(&receipt,&authority,&mut budget).is_err());
    assert!(reopened.decide_bounded(&next_receipt,&authority,&mut budget).is_err());
    let next_path=path.join(format!("decision-{}.json",next.id));
    assert!(!next_path.exists());
    // Bare signed bytes at the pre-CURRENT cut cannot prove when admission
    // occurred. Do not silently roll forward under an old coordinator key.
    std::fs::write(next_path,operative::canonical(&serde_json::to_value(&next_receipt)?)?)?;
    assert!(reopened.recover(&authority).is_err());
    assert!(!reopened.finished_bounded(&next_receipt,&mut budget)?);
    assert_eq!(reopened.current()?,visible);
    Ok(())
}

#[test]
fn signed_local_delivery_rolls_forward_only_after_its_exact_common_decision()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("local.asterion"),106)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;let mut authority=admission(&[&file],&file);
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let p=proposal("local-common-cut",parent.clone(),&file,&[&file],&file)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(transaction_limits(),&cancel);
    let digest=journal.prepare(&p,&authority,&mut b)?;
    let r=decision(&p,&digest,&file,Decision::Commit)?;
    // Cut after durable local delivery, before the coordinator writes COMMIT.
    std::fs::write(path.join("delivery-local-common-cut.json"),operative::canonical(&serde_json::to_value(&r)?)?)?;
    assert_eq!(journal.recover(&authority)?[0]["status"],"prepared_pending_decision");
    assert_eq!(journal.current()?,parent);
    let common=json!({"transaction":p.id,"decision":"commit","proposals":r.participants,"votes":r.participants});
    journal.record_coordinator(&p.id,&json!({"coordinator":file.namespace.to_string(),"body":common,
        "proof":proof(&file.key,"coordinator-decision",&common)?}))?;
    drop(journal);
    let mut revoked=authority.trust.clone();revoked.revoked.insert(file.key.verifying_key().to_bytes());
    std::mem::swap(&mut revoked,&mut authority.trust);
    let recovery=Journal::open(&path)?;
    // Common/receipt verification rechecks current trust before a new effect.
    assert!(recovery.recover(&authority).is_err());
    assert_eq!(recovery.current()?,parent);
    assert!(!path.join("decision-local-common-cut.json").exists());
    authority.trust=revoked;
    let report=recovery.recover(&authority)?;
    assert_eq!(report[0]["decision"],"commit");
    assert_eq!(recovery.current()?.heads[&file.namespace.to_string()],file.new.to_string());
    assert!(recovery.finished_bounded(&r,&mut b)?);
    assert!(recovery.recover(&authority)?.is_empty());
    Ok(())
}

#[test]
fn revoked_writer_cannot_turn_an_existing_prepare_into_a_first_commit()->Result<()>{
    let root=tempfile::tempdir()?;
    let owner=fixture(&root.path().join("owner.asterion"),107)?;
    let coordinator=fixture(&root.path().join("coordinator.asterion"),108)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;
    let mut authority=admission(&[&owner,&coordinator],&coordinator);
    journal.initialize(BTreeMap::from([(owner.namespace.to_string(),owner.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;
    let p=proposal("writer-revoked-after-prepare",parent.clone(),&owner,&[&owner],&coordinator)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(transaction_limits(),&cancel);
    let digest=journal.prepare(&p,&authority,&mut b)?;
    authority.trust.revoked.insert(owner.key.verifying_key().to_bytes());
    let commit=decision(&p,&digest,&coordinator,Decision::Commit)?;
    authority.verify_decision(&commit,&mut b)?; // the independent coordinator remains trusted
    assert!(journal.decide_bounded(&commit,&authority,&mut b).is_err());
    assert_eq!(journal.current()?,parent);
    assert!(!path.join("decision-writer-revoked-after-prepare.json").exists());
    let abort=decision(&p,&digest,&coordinator,Decision::Abort)?;
    assert_eq!(journal.decide(&abort,&authority)?,parent);
    Ok(())
}

#[test]
fn rollback_requires_new_signed_revision_with_current_parent_and_retained_lineage()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("rollback.asterion"),109)?;
    let authority=admission(&[&file],&file);let namespace=file.namespace.to_string();
    let journal=Journal::open(root.path().join("journal"))?;
    journal.initialize(BTreeMap::from([(namespace.clone(),file.new.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;
    let resign=|p:&mut Proposal|->Result<()>{
        let mut body=serde_json::to_value(&p)?;body.as_object_mut().ok_or("proposal object")?.remove("authority");
        p.authority=json!({"grants":[{"namespace":namespace,"proof":proof(&file.key,"transaction-proposal",&body)?}]});Ok(())
    };
    let mut p=proposal("guarded-rollback",parent.clone(),&file,&[],&file)?;
    p.heads.insert(namespace.clone(),file.old.to_string());resign(&mut p)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(transaction_limits(),&cancel);
    assert!(journal.prepare(&p,&authority,&mut b).unwrap_err().to_string().contains("exact published head"));
    assert_eq!(journal.current()?,parent);
    let old=Reader::open_revision(&file.path,ReadLimits::default(),file.old,|m|file.trust.authorize(m))?;
    let current=Reader::open_revision(&file.path,ReadLimits::default(),file.new,|m|file.trust.authorize(m))?;
    let mut manifest=current.manifest().manifest.clone();
    manifest.parents=vec![file.new,file.old];
    manifest.semantic_roots=old.manifest().manifest.semantic_roots.clone();
    let mut writer=Writer::append(&file.path,ReadLimits::default(),file.new,|m|file.trust.authorize(m))?;
    let signed=SignedManifest::sign(manifest,AuthorityScope::publication(file.namespace,0),&file.key)?;
    let rollback=signed.manifest.digest()?;
    writer.commit(signed,|m|file.trust.authorize(m),&cancel)?;drop(writer);
    p.heads.insert(namespace.clone(),rollback.to_string());resign(&mut p)?;
    let vote=journal.prepare(&p,&authority,&mut b)?;
    let vector=journal.decide(&decision(&p,&vote,&file,Decision::Commit)?,&authority)?;
    assert_ne!(rollback,file.old);assert_ne!(rollback,file.new);
    assert_eq!(vector.heads[&namespace],rollback.to_string());
    let recovered_content=Reader::open_revision(&file.path,ReadLimits::default(),rollback,|m|file.trust.authorize(m))?;
    assert_eq!(recovered_content.manifest().manifest.semantic_roots,old.manifest().manifest.semantic_roots);
    assert_eq!(recovered_content.manifest().manifest.parents,vec![file.new,file.old]);
    Ok(())
}

#[test]
fn fresh_rollback_cannot_drop_required_historical_evidence()->Result<()>{
    let root=tempfile::tempdir()?;
    let file=fixture_with_evidence(&root.path().join("evidence-rollback.asterion"),175,true)?;
    let authority=admission(&[&file],&file);let namespace=file.namespace.to_string();
    let journal=Journal::open(root.path().join("journal"))?;
    journal.initialize(BTreeMap::from([(namespace.clone(),file.new.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:500_000_000,..Limits::default()},&cancel);
    let old=Reader::open_revision(&file.path,ReadLimits::default(),file.old,|m|file.trust.authorize(m))?;
    let current=Reader::open_revision(&file.path,ReadLimits::default(),file.new,|m|file.trust.authorize(m))?;
    let mut broken=old.manifest().manifest.clone();
    broken.parents=vec![file.new,file.old];
    broken.evidence_roots.clear();
    let mut writer=Writer::append(&file.path,ReadLimits::default(),file.new,|m|file.trust.authorize(m))?;
    let signed=SignedManifest::sign(broken,AuthorityScope::publication(file.namespace,0),&file.key)?;
    let dropped=signed.manifest.digest()?;
    writer.commit(signed,|m|file.trust.authorize(m),&cancel)?;drop(writer);
    let mut p=proposal("rollback-evidence",parent.clone(),&file,&[],&file)?;
    p.reads.push(ReadGuard{namespace:namespace.clone(),revision:file.new.to_string(),records:BTreeMap::new(),
        ranges:current.manifest().manifest.semantic_roots.iter().map(|(role,root)|(role.clone(),root.to_string())).collect(),
        constraints:BTreeSet::new()});
    p.obligations.push(json!({"op":"eq","left":{"path":"/nativeRollback/verifiedPaths"},
        "right":{"literal":BTreeMap::from([(namespace.clone(),vec![file.new.to_string(),file.old.to_string()])])}}));
    let resign=|p:&mut Proposal,head:Digest|->Result<()>{
        p.heads.insert(namespace.clone(),head.to_string());
        let mut body=serde_json::to_value(&*p)?;body.as_object_mut().ok_or("proposal object")?.remove("authority");
        p.authority=json!({"grants":[{"namespace":namespace,"proof":proof(&file.key,"transaction-proposal",&body)?}]});Ok(())
    };
    resign(&mut p,dropped)?;
    let denied=journal.prepare(&p,&authority,&mut b).unwrap_err();
    assert!(denied.to_string().contains("drops required historical evidence roots"));
    assert_eq!(journal.current()?,parent);
    assert!(journal.prepared_bounded(&p.id,&mut b)?.is_none());

    let mut restored=old.manifest().manifest.clone();
    restored.parents=vec![file.new,file.old];
    let mut writer=Writer::append_branch(&file.path,ReadLimits::default(),dropped,file.new,|m|file.trust.authorize(m))?;
    restored.evidence_roots.insert(writer.put(ChunkKind::NATIVE,b"additional rollback evidence")?);
    let signed=SignedManifest::sign(restored,AuthorityScope::publication(file.namespace,0),&file.key)?;
    let target=signed.manifest.digest()?;
    writer.commit(signed,|m|file.trust.authorize(m),&cancel)?;drop(writer);
    resign(&mut p,target)?;
    // Denied admission, a new signed proposal and its subsequent signed
    // decision are separate host operations, each with a fresh finite grant.
    let mut b=Budget::new(transaction_limits(),&cancel);
    let vote=journal.prepare(&p,&authority,&mut b)?;
    let mut b=Budget::new(transaction_limits(),&cancel);
    let published=journal.decide_bounded(&decision(&p,&vote,&file,Decision::Commit)?,&authority,&mut b)?;
    assert_eq!(published.heads[&namespace],target.to_string());
    let restored=Reader::open_revision(&file.path,ReadLimits::default(),target,|m|file.trust.authorize(m))?;
    assert!(old.manifest().manifest.evidence_roots.is_subset(&restored.manifest().manifest.evidence_roots));
    assert_eq!(restored.manifest().manifest.evidence_roots.len(),2);
    Ok(())
}

#[test]
fn journal_storage_denial_leaves_no_visible_vote_and_retry_counts_only_new_bytes()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("journal-budget.asterion"),110)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;let authority=admission(&[&file],&file);
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;let p=proposal("bounded-journal",parent.clone(),&file,&[&file],&file)?;
    let cancel=AtomicBool::new(false);let mut limits=transaction_limits();
    let expected_retention=operative::canonical(&json!({"roots":p.retention_roots}))?.len() as u64;
    limits.output_bytes=expected_retention;
    let mut tiny=Budget::new(limits,&cancel);
    assert!(journal.prepare(&p,&authority,&mut tiny).unwrap_err().to_string().contains("storage bytes"));
    assert_eq!(tiny.output_bytes,expected_retention);
    assert!(tiny.work>0&&tiny.read_bytes>0);
    assert_eq!(journal.current()?,parent);
    assert!(journal.prepared(&p.id)?.is_none());
    let mut retry=Budget::new(transaction_limits(),&cancel);
    let digest=journal.prepare(&p,&authority,&mut retry)?;
    assert_eq!(retry.output_bytes,std::fs::metadata(path.join("prepare-bounded-journal.json"))?.len());
    assert_eq!(journal.prepare(&p,&authority,&mut retry)?,digest);
    assert_eq!(retry.output_bytes,std::fs::metadata(path.join("prepare-bounded-journal.json"))?.len());
    assert_eq!(journal.decide(&decision(&p,&digest,&file,Decision::Commit)?,&authority)?.transaction.as_deref(),Some(p.id.as_str()));
    Ok(())
}

#[test]
fn report_exhaustion_after_roll_forward_preserves_exact_durable_completion()->Result<()>{
    let root=tempfile::tempdir()?;let file=fixture(&root.path().join("recover-report.asterion"),111)?;
    let path=root.path().join("journal");let journal=Journal::open(&path)?;
    let authority=admission(&[&file],&file);
    journal.initialize(BTreeMap::from([(file.namespace.to_string(),file.old.to_string())]),|_|Ok(()))?;
    let parent=journal.current()?;
    let p=proposal("recover-report-budget",parent.clone(),&file,&[&file],&file)?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(transaction_limits(),&cancel);
    let digest=journal.prepare(&p,&authority,&mut b)?;
    let r=decision(&p,&digest,&file,Decision::Commit)?;
    std::fs::write(path.join("decision-recover-report-budget.json"),operative::canonical(&serde_json::to_value(&r)?)?)?;
    let mut next=parent.clone();next.epoch+=1;next.transaction=Some(p.id.clone());next.heads.extend(p.heads.clone());
    let vector=serde_json::to_value(&next)?;
    let hash=operative::digest("head-vector",&vector)?;
    let needed=operative::canonical(&vector)?.len()
        +operative::canonical(&json!({"vector":hash}))?.len()
        +operative::canonical(&json!({"decision":"commit","proposal":digest,"vector":hash}))?.len();
    // Exactly the write bytes plus the reserved short notice; full report is denied.
    let mut limits=transaction_limits();limits.output_bytes=needed as u64+512;
    let reports=journal.recover_bounded(&authority,&mut Budget::new(limits,&cancel))?;
    assert_eq!(reports[0]["status"],"recovery_report_deferred");
    assert_eq!(reports[0]["durableCompletion"],true);
    assert_eq!(journal.current()?,next);
    assert_eq!(journal.completion_vector_bounded(&r,&authority,&mut b)?,Some(next));
    assert!(journal.recover(&authority)?.is_empty());
    Ok(())
}

#[test]
fn authenticated_remote_outbox_replays_exact_cross_owner_decision_without_coordinator_online()->Result<()>{
    use asterion_store::native_transactions::request;
    let root=tempfile::tempdir()?;
    let a=fixture(&root.path().join("remote-a.asterion"),112)?;
    let b=fixture(&root.path().join("remote-b.asterion"),113)?;
    let path_a=root.path().join("participant-a");let path_b=root.path().join("participant-b");
    let coordinator=root.path().join("coordinator");
    let ja=Journal::open(&path_a)?;let jb=Journal::open(&path_b)?;
    ja.initialize(BTreeMap::from([(a.namespace.to_string(),a.old.to_string())]),|_|Ok(()))?;
    jb.initialize(BTreeMap::from([(b.namespace.to_string(),b.old.to_string())]),|_|Ok(()))?;
    let pa=proposal("remote-common",ja.current()?,&a,&[&a],&a)?;
    let pb=proposal("remote-common",jb.current()?,&b,&[&b],&a)?;
    let mut aa=admission(&[&a,&b],&a);aa.participant="store-a".into();
    let mut ab=admission(&[&a,&b],&a);ab.participant="store-b".into();
    let cancel=AtomicBool::new(false);let limits=transaction_limits();
    // The two independently authorized participants have independent work
    // budgets, exactly as their later request boundaries do.
    let mut budget=Budget::new(limits.clone(),&cancel);
    let va=ja.prepare(&pa,&aa,&mut budget)?;
    let mut budget=Budget::new(limits.clone(),&cancel);
    let vb=jb.prepare(&pb,&ab,&mut budget)?;
    let votes=BTreeMap::from([("store-a".to_owned(),va.clone()),("store-b".to_owned(),vb.clone())]);
    let receipt=|vote:&str|->Result<Value>{
        let mut r=DecisionReceipt{transaction:"remote-common".into(),proposal_digest:vote.into(),coordinator:a.namespace.to_string(),
            decision:Decision::Commit,participants:votes.clone(),signature:Value::Null};
        let mut signed=serde_json::to_value(&r)?;signed.as_object_mut().ok_or("receipt")?.remove("signature");
        r.signature=proof(&a.key,"transaction-decision",&signed)?;Ok(serde_json::to_value(r)?)
    };
    let ra=receipt(&va)?;let rb=receipt(&vb)?;
    let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
    let keys=BTreeMap::from([(a.namespace.to_string(),vec![hex(&a.key.verifying_key().to_bytes())]),
        (b.namespace.to_string(),vec![hex(&b.key.verifying_key().to_bytes())])]);
    let files_a=BTreeMap::from([(a.namespace.to_string(),a.path.clone())]);
    let files_b=BTreeMap::from([(b.namespace.to_string(),b.path.clone())]);
    let granted=json!({"store-a":a.namespace.to_string(),"store-b":b.namespace.to_string()});
    let base=|operation:&str,journal:&Path,participant:&str,files:Value|json!({
        "operation":operation,"journal":journal,"participant":participant,"files":files,
        "trustedKeys":keys,"coordinators":[a.namespace.to_string()],"transaction":"remote-common",
        "participantVoteAuthorities":granted,"transactionGrant":true,"budget":limits
    });
    let key_a=root.path().join("conformance-a.key");let key_b=root.path().join("conformance-b.key");
    std::fs::write(&key_a,a.key.to_bytes())?;std::fs::write(&key_b,b.key.to_bytes())?;
    let mut attest_a=base("attestPrepareVote",&path_a,"store-a",json!(files_a));
    let mut attest_b=base("attestPrepareVote",&path_b,"store-b",json!(files_b));
    attest_a["namespace"]=json!(a.namespace.to_string());attest_a["signingKeyFile"]=json!(key_a);
    attest_b["namespace"]=json!(b.namespace.to_string());attest_b["signingKeyFile"]=json!(key_b);
    let vote_a=request(&attest_a,&cancel)?;let vote_b=request(&attest_b,&cancel)?;
    let body=json!({"transaction":"remote-common","decision":"commit","proposals":votes,"votes":votes,
        "participantVoteAuthorities":granted});
    let common=json!({"coordinator":a.namespace.to_string(),"body":body,"proof":proof(&a.key,"coordinator-decision",&body)?,
        "prepareVotes":{"store-a":vote_a,"store-b":vote_b}});
    let mut seal=base("recordCoordinatorOutbox",&coordinator,"store-a",json!({}));
    seal["record"]=common.clone();seal["receipts"]=json!({"store-a":ra,"store-b":rb});
    seal["record"]["prepareVotes"]["store-b"]=vote_a;
    assert!(request(&seal,&cancel).unwrap_err().to_string().contains("attestation"));
    assert!(!coordinator.join("coordinator-remote-common.json").exists());
    seal["record"]=common;seal["receipts"]=json!({"store-a":ra,"store-b":ra});
    assert!(request(&seal,&cancel).unwrap_err().to_string().contains("recipient"));
    assert!(!coordinator.join("coordinator-remote-common.json").exists());
    seal["receipts"]=json!({"store-a":ra,"store-b":rb});
    assert_eq!(request(&seal,&cancel)?["status"],"coordinator_outbox_staged");
    let da=request(&base("coordinatorDelivery",&coordinator,"store-a",json!({})),&cancel)?["delivery"].clone();
    let db=request(&base("coordinatorDelivery",&coordinator,"store-b",json!({})),&cancel)?["delivery"].clone();
    let mut stage_a=base("stageDecisionDelivery",&path_a,"store-a",json!(files_a));
    let mut stage_b=base("stageDecisionDelivery",&path_b,"store-b",json!(files_b));
    stage_b["delivery"]=da.clone();assert!(request(&stage_b,&cancel).unwrap_err().to_string().contains("participant"));
    stage_a["delivery"]=da;assert_eq!(request(&stage_a,&cancel)?["status"],"participant_delivery_staged");
    assert_eq!(ja.current()?.heads[&a.namespace.to_string()],a.old.to_string());
    let mut shared_signer=base("attestDecisionAcceptance",&path_a,"store-a",json!(files_a));
    shared_signer["namespace"]=json!(a.namespace.to_string());
    shared_signer["signingKeyFile"]=json!(key_a);
    assert!(request(&shared_signer,&cancel).unwrap_err().to_string().contains("independent"));
    assert!(!path_a.join("accepted-remote-common.json").exists());
    let recover_a=base("recover",&path_a,"store-a",json!(files_a));
    request(&recover_a,&cancel)?;
    let mut coherent=base("coherentState",&coordinator,"store-a",json!({}));
    coherent["coordinatorJournal"]=json!(coordinator);
    coherent["participants"]=json!({"store-a":{"journal":path_a,"files":files_a},"store-b":{"journal":path_b,"files":files_b}});
    assert!(request(&coherent,&cancel).unwrap_err().to_string().contains("E_PENDING"));
    stage_b["delivery"]=db;request(&stage_b,&cancel)?;
    let recover_b=base("recover",&path_b,"store-b",json!(files_b));
    let mut exact_recovery=recover_b.clone();
    exact_recovery["acceptedTransaction"]=json!("remote-common");
    assert_eq!(request(&exact_recovery,&cancel)?["recovery"][0]["status"],"participant_acceptance_pending");
    assert!(!path_b.join("decision-remote-common.json").exists());
    let mut revoked=recover_b.clone();
    revoked["revokedKeys"]=json!([hex(&a.key.verifying_key().to_bytes())]);
    assert!(request(&revoked,&cancel).unwrap_err().to_string().contains("E_AUTHORITY"));
    assert!(!path_b.join("decision-remote-common.json").exists());
    let mut accept=base("attestDecisionAcceptance",&path_b,"store-b",json!(files_b));
    accept["namespace"]=json!(b.namespace.to_string());
    accept["signingKeyFile"]=json!(key_b);
    assert_eq!(request(&accept,&cancel)?["status"],"participant_decision_accepted");
    let accepted_path=path_b.join("accepted-remote-common.json");
    let actual_acceptance=std::fs::read(&accepted_path)?;
    assert!(!path_b.join("decision-remote-common.json").exists());
    assert_eq!(jb.current()?.heads[&b.namespace.to_string()],b.old.to_string());
    let mut differently_bound:Value=serde_json::from_slice(&actual_acceptance)?;
    differently_bound["body"]["receiptDigest"]=json!("00".repeat(32));
    std::fs::write(&accepted_path,operative::canonical(&differently_bound)?)?;
    assert!(request(&revoked,&cancel).unwrap_err().to_string().contains("exact retained outcome"));
    assert!(request(&recover_b,&cancel).is_err()); // no live-trust fallback from corrupt acceptance
    assert!(!path_b.join("decision-remote-common.json").exists());
    std::fs::write(&accepted_path,actual_acceptance)?;
    let mut signer_revoked=revoked.clone();
    signer_revoked["revokedKeys"]=json!([hex(&a.key.verifying_key().to_bytes()),hex(&b.key.verifying_key().to_bytes())]);
    assert!(request(&signer_revoked,&cancel).unwrap_err().to_string().contains("E_AUTHORITY"));
    let mut advanced_epoch=revoked.clone();
    advanced_epoch["minimumEpochs"]=json!({(b.namespace.to_string()):1});
    assert!(request(&advanced_epoch,&cancel).unwrap_err().to_string().contains("E_AUTHORITY"));
    let mut unpinned_origin=revoked.clone();
    unpinned_origin["trustedKeys"].as_object_mut().ok_or("origin keys")?.remove(&a.namespace.to_string());
    assert!(request(&unpinned_origin,&cancel).unwrap_err().to_string().contains("E_AUTHORITY"));
    assert!(!path_b.join("decision-remote-common.json").exists());
    let offline=root.path().join("coordinator-offline");std::fs::rename(&coordinator,&offline)?;
    drop(jb);
    exact_recovery["revokedKeys"]=revoked["revokedKeys"].clone();
    let mut unrelated=exact_recovery.clone();unrelated["acceptedTransaction"]=json!("other-task");
    assert_eq!(request(&unrelated,&cancel)?["recovery"][0]["status"],"participant_acceptance_pending");
    assert!(!path_b.join("decision-remote-common.json").exists());
    let completed=request(&exact_recovery,&cancel)?;
    assert_eq!(completed["recovery"][0]["decision"],"commit");
    let retry=request(&exact_recovery,&cancel)?;
    assert_eq!(retry["recovery"][0]["status"],"participant_completion_already_durable");
    assert_eq!(retry["recovery"][0]["claimsCurrent"],false);
    assert!(retry["recovery"][0].get("vector").is_none());
    let done_path=path_b.join("done-remote-common.json");
    let done=std::fs::read(&done_path)?;
    let mut invalid:Value=serde_json::from_slice(&done)?;
    // The pinned old vector is real and hash-valid, but it does not prove
    // this transaction was applied. A matching decision/proposal alone
    // must not let exact idempotent retry report durable completion.
    invalid["vector"]=json!(operative::digest("head-vector",&serde_json::to_value(&pb.parent)?)?);
    std::fs::write(&done_path,operative::canonical(&invalid)?)?;
    assert!(request(&exact_recovery,&cancel).unwrap_err().to_string().contains("does not identify this published commit"));
    std::fs::write(&done_path,done)?;
    let jb=Journal::open(&path_b)?;let visible=jb.current()?;
    assert_eq!(visible.heads[&b.namespace.to_string()],b.new.to_string());
    let mut historical=revoked.clone();historical["operation"]=json!("completion");
    assert!(request(&historical,&cancel).unwrap_err().to_string().contains("E_AUTHORITY"));
    request(&stage_b,&cancel)?;
    assert_eq!(request(&recover_b,&cancel)?["recovery"],json!([]));
    assert_eq!(jb.current()?,visible);
    std::fs::rename(&offline,&coordinator)?;
    let current=request(&coherent,&cancel)?;
    assert_eq!(current["status"],"coherent_current");
    assert_eq!(current["heads"][a.namespace.to_string()],a.new.to_string());
    assert_eq!(current["heads"][b.namespace.to_string()],b.new.to_string());

    // Advance a scoped owner through a freshly signed rollback while keeping
    // both exact completion vectors and a caller-pinned historical common digest.
    let old_a=Reader::open_revision(&a.path,ReadLimits::default(),a.old,|m|a.trust.authorize(m))?;
    let current_a=Reader::open_revision(&a.path,ReadLimits::default(),a.new,|m|a.trust.authorize(m))?;
    let mut manifest=current_a.manifest().manifest.clone();manifest.parents=vec![a.new,a.old];
    manifest.semantic_roots=old_a.manifest().manifest.semantic_roots.clone();
    let mut writer=Writer::append(&a.path,ReadLimits::default(),a.new,|m|a.trust.authorize(m))?;
    let signed=SignedManifest::sign(manifest,AuthorityScope::publication(a.namespace,0),&a.key)?;
    let next_a=signed.manifest.digest()?;
    writer.commit(signed,|m|a.trust.authorize(m),&cancel)?;drop(writer);
    let mut advance=proposal("subsequent-local-rollback",ja.current()?,&a,&[],&a)?;
    advance.heads.insert(a.namespace.to_string(),next_a.to_string());
    let mut body=serde_json::to_value(&advance)?;body.as_object_mut().ok_or("later proposal")?.remove("authority");
    advance.authority=json!({"grants":[{"namespace":a.namespace.to_string(),"proof":proof(&a.key,"transaction-proposal",&body)?}]});
    let mut budget=Budget::new(limits.clone(),&cancel);
    let advance_vote=ja.prepare(&advance,&aa,&mut budget)?;
    let mut later=decision(&advance,&advance_vote,&a,Decision::Commit)?;
    later.participants=BTreeMap::from([("store-a".into(),advance_vote)]);
    let mut body=serde_json::to_value(&later)?;body.as_object_mut().ok_or("later receipt")?.remove("signature");
    later.signature=proof(&a.key,"transaction-decision",&body)?;
    ja.decide(&later,&aa)?;
    assert!(request(&coherent,&cancel).unwrap_err().to_string().contains("footprint advanced"));
    coherent["operation"]=json!("coherentHistorical");
    coherent["commonDecisionDigest"]=json!("00".repeat(32));
    assert!(request(&coherent,&cancel).unwrap_err().to_string().contains("historical common decision differs"));
    coherent["commonDecisionDigest"]=current["commonDecisionDigest"].clone();
    let historical=request(&coherent,&cancel)?;
    assert_eq!(historical["status"],"coherent_historical");
    assert_eq!(historical["claimsCurrent"],false);
    assert_eq!(historical["heads"],current["heads"]);
    assert_eq!(ja.current()?.heads[&a.namespace.to_string()],next_a.to_string());
    Ok(())
}
