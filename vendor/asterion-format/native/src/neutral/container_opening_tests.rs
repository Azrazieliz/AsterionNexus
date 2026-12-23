//! Deferred hostile-opening/resource regressions. No fixture or test has been
//! executed in the source-only implementation phase.
use super::*;
use crate::neutral::identity::{AuthorityScope,NamespaceId,RevisionManifest,TrustedKeys,SIGNATURE_WORK};
use ed25519_dalek::SigningKey;

struct Fixture{directory:tempfile::TempDir,path:std::path::PathBuf,trust:TrustedKeys,first:Digest,last:Digest}
fn fixture()->Result<Fixture>{
    // Authored nonsecret test key; never a production signing capability.
    let key=SigningKey::from_bytes(&[7;32]);let directory=tempfile::tempdir()?;let path=directory.path().join("opening.asterion");let cancel=AtomicBool::new(false);
    let namespace=NamespaceId::mint()?;let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
    let mut writer=Writer::create(&path,ReadLimits::default())?;let genesis=Genesis::bind(namespace,"counterexample",&key)?;
    let root=writer.put(ChunkKind::AUTHORITY,&genesis.bytes()?)?;let manifest=RevisionManifest::new(namespace,root,None)?;
    let first=manifest.digest()?;writer.commit(SignedManifest::sign(manifest.clone(),AuthorityScope::publication(namespace,0),&key)?,|signed|trust.authorize(signed),&cancel)?;
    let mut second=manifest;second.parents=vec![first];second.discovery=crate::neutral::cbor::Value::text("second immutable root");let last=second.digest()?;
    writer.commit(SignedManifest::sign(second,AuthorityScope::publication(namespace,0),&key)?,|signed|trust.authorize(signed),&cancel)?;drop(writer);
    Ok(Fixture{directory,path,trust,first,last})
}

#[test]
fn denied_signature_stops_before_genesis_or_recovery_can_spend_more(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    for denied in 1..=3{
        let signatures=Cell::new(0usize);let denied_at=Cell::new(None);let reads=Cell::new(0u64);
        let charge=|work,read|->Result<()>{
            assert!(denied_at.get().is_none(),"resource denial must be terminal, not interpreted as a corrupt footer");
            reads.set(reads.get()+read);
            if work==SIGNATURE_WORK{signatures.set(signatures.get()+1);if signatures.get()==denied{
                denied_at.set(Some(reads.get()));return Err("E_RESOURCE_EXHAUSTED: authored denied crypto reservation".into());}}
            Ok(())
        };
        let result=Reader::open_metered(&fixture.path,ReadLimits::default(),None,AuthorityState::Authorized,
            |signed|fixture.trust.authorize_metered(signed,&|work|charge(work,0)),1<<20,&cancel,&charge);
        assert!(result.is_err());assert_eq!(signatures.get(),denied);assert_eq!(denied_at.get(),Some(reads.get()));
    }
}

#[test]
fn pinned_history_bills_every_actual_origin_and_genesis_check(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let open=|revision|->Result<(Reader,usize,u64)>{
        let signatures=Cell::new(0usize);let reads=Cell::new(0u64);
        let charge=|work,read|->Result<()>{if work==SIGNATURE_WORK{signatures.set(signatures.get()+1);}reads.set(reads.get()+read);Ok(())};
        let reader=Reader::open_metered(&fixture.path,ReadLimits::default(),revision,AuthorityState::Authorized,
            |signed|fixture.trust.authorize_metered(signed,&|work|charge(work,0)),1<<20,&cancel,&charge)?;
        Ok((reader,signatures.get(),reads.get()))
    };
    let(latest,count,reads)=open(None).unwrap();assert_eq!(latest.revision(),fixture.last);assert_eq!(count,3);
    assert!(reads>=latest.recovery().metadata_read_bytes);
    let(prior,old_count,old_reads)=open(Some(fixture.first)).unwrap();assert_eq!(prior.revision(),fixture.first);
    assert!(old_count>count&&old_reads>reads);assert!(!prior.recovery().retained_logical_revision);
}

#[test]
fn a_shared_native_budget_denies_before_the_first_unfunded_crypto_operation(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let shared=Arc::new(crate::operative::ReadMeter::new(1<<20));
    let mut budget=crate::operative::Budget::with_reads(crate::operative::Limits{work:SIGNATURE_WORK-1,read_bytes:1<<20,
        memory_bytes:32<<20,..Default::default()},&cancel,shared.clone());
    let result=crate::native_open::reader(&fixture.path,ReadLimits{live_decode_bytes:32<<20,..Default::default()},None,Some(&fixture.trust),&mut budget);
    assert!(result.is_err());assert!(budget.work<SIGNATURE_WORK);assert!(budget.read_bytes>0);
    assert_eq!(shared.used(),budget.read_bytes);
    cancel.store(true,Ordering::Release);let before=(budget.work,budget.read_bytes);
    assert!(crate::native_open::reader(&fixture.path,ReadLimits::default(),None,Some(&fixture.trust),&mut budget).is_err());
    assert_eq!(before,(budget.work,budget.read_bytes));
}

#[test]
fn private_append_and_reopen_use_the_same_work_and_read_meter(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);let mut budget=crate::operative::Budget::new(
        crate::operative::Limits{work:1_000_000_000,read_bytes:4<<20,memory_bytes:128<<20,..Default::default()},&cancel);
    let source=Arc::new(crate::native_open::reader(&fixture.path,ReadLimits::default(),None,Some(&fixture.trust),&mut budget).unwrap());
    let before=budget.work;let writer=crate::native_open::private(source.clone(),fixture.directory.path(),ReadLimits::default(),&fixture.trust,&mut budget).unwrap();
    assert!(budget.work>=before+SIGNATURE_WORK);
    let after=budget.work;let reopened=crate::native_open::read_private(writer,&fixture.trust,&mut budget).unwrap();
    assert_eq!(reopened.revision(),source.revision());assert!(budget.work>=after+3*SIGNATURE_WORK);
}

#[test]
fn latest_committed_locator_denial_never_selects_an_older_revision(){
    let fixture=fixture().unwrap();
    let first=Reader::open_revision(&fixture.path,ReadLimits::default(),fixture.first,|signed|fixture.trust.authorize(signed)).unwrap();
    let last=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    assert_eq!(last.revision(),fixture.last);
    assert!(first.commit().locator_length<last.commit().locator_length);
    let limits=ReadLimits{directory_bytes:first.commit().locator_length-RECORD_BYTES,..Default::default()};
    let result=Reader::open(&fixture.path,limits,|signed|fixture.trust.authorize(signed));
    assert!(matches!(result,Err(error) if error.to_string().starts_with("E_RESOURCE_EXHAUSTED: committed locator")));
}

#[test]
fn unselected_large_payload_does_not_spend_callers_payload_grant(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let source=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut manifest=source.manifest().manifest.clone();manifest.parents=vec![source.revision()];
    let key=SigningKey::from_bytes(&[7;32]);let mut writer=Writer::append(&fixture.path,ReadLimits::default(),source.revision(),|signed|fixture.trust.authorize(signed)).unwrap();
    let large=writer.put(ChunkKind::NATIVE,&vec![0x5a;64<<10]).unwrap();manifest.owned_roots.insert(large);
    let expected=manifest.digest().unwrap();
    writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(source.manifest().manifest.namespace,0),&key).unwrap(),
        |signed|fixture.trust.authorize(signed),&cancel).unwrap();
    drop(writer);
    let limits=ReadLimits{raw_record_bytes:8<<10,stored_record_bytes:8<<10,..Default::default()};
    let reader=Reader::open(&fixture.path,limits,|signed|fixture.trust.authorize(signed)).unwrap();
    assert_eq!(reader.revision(),expected);
    assert_eq!(reader.reference(large).unwrap().raw_bytes,64<<10);
    assert!(matches!(reader.get_bounded(large,1<<20,&cancel),Err(error) if error.to_string().starts_with("E_RESOURCE_EXHAUSTED: native raw or stored")));
}

#[test]
fn short_metadata_reads_consume_the_local_reservation_without_a_refund(){
    let mut file=tempfile::tempfile().unwrap();file.write_all(b"abc").unwrap();
    let mut backing=Backing::physical(file);
    let cancel=AtomicBool::new(false);let debited=Cell::new(0u64);
    let charge=|_,bytes|->Result<()>{debited.set(debited.get()+bytes);Ok(())};
    let mut source=MeteredPhysicalRead{file:&mut backing,read:0,reserved:0,maximum:20,cancel:&cancel,charge:&charge};
    let mut bytes=[0u8;16];
    assert_eq!(source.read(&mut bytes).unwrap(),3);
    assert_eq!(source.read(&mut bytes).unwrap(),0);
    assert!(source.read(&mut bytes).is_err());
    assert_eq!(source.read,3);
    assert_eq!(source.reserved,20);assert_eq!(debited.get(),20);
}

#[test]
fn branch_parent_cannot_borrow_the_live_storage_head_workspace(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let authorize=|signed:&SignedManifest|fixture.trust.authorize(signed);
    let independent=|memory:u64|->Result<()>{
        let limits=ReadLimits{live_decode_bytes:memory,..Default::default()};
        let first=Reader::open_revision_bounded(&fixture.path,limits,fixture.first,authorize,1<<20,&cancel)?;
        assert_eq!(first.revision(),fixture.first);drop(first);
        let last=Reader::open_bounded(&fixture.path,limits,authorize,1<<20,&cancel)?;
        assert_eq!(last.revision(),fixture.last);drop(last);
        drop(Writer::append_bounded(&fixture.path,limits,fixture.last,authorize,1<<20,&cancel)?);
        Ok(())
    };
    // Derive the exact standalone admission boundary from the actual
    // readers. A historical 32 KiB literal is no longer sufficient after
    // charging the complete CBOR workspace and retained structures.
    let mut lo=0u64;let mut hi=1u64<<20;
    independent(hi).unwrap();
    while hi-lo>1{
        let mid=lo+(hi-lo)/2;
        if independent(mid).is_ok(){hi=mid;}else{lo=mid;}
    }
    independent(hi).unwrap();
    let limits=ReadLimits{live_decode_bytes:hi,..Default::default()};
    let before=std::fs::metadata(&fixture.path).unwrap().len();
    let denied=Writer::append_branch_bounded(&fixture.path,limits,fixture.last,fixture.first,authorize,1<<20,&cancel);
    assert!(denied.is_err(),"a parent must not borrow the already retained storage head's workspace");
    assert_eq!(std::fs::metadata(&fixture.path).unwrap().len(),before);
    let ample=ReadLimits{live_decode_bytes:1<<20,..Default::default()};
    drop(Writer::append_branch_bounded(&fixture.path,ample,fixture.last,fixture.first,authorize,1<<20,&cancel).unwrap());
    assert_eq!(std::fs::metadata(&fixture.path).unwrap().len(),before);
    assert_eq!(Reader::open(&fixture.path,ReadLimits::default(),authorize).unwrap().revision(),fixture.last);
}

#[test]
fn denied_payload_codec_work_cannot_publish_or_refund_its_physical_debit(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let source=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut child=source.manifest().manifest.clone();child.parents=vec![source.revision()];
    let key=SigningKey::from_bytes(&[7;32]);let mut writer=Writer::append(&fixture.path,ReadLimits::default(),source.revision(),|signed|fixture.trust.authorize(signed)).unwrap();
    let bytes=vec![0x67;7919];let digest=writer.put(ChunkKind::NATIVE,&bytes).unwrap();child.owned_roots.insert(digest);
    let committed=writer.head().unwrap().manifest.digest().unwrap();let stage=writer.physical_bytes();
    let signed=SignedManifest::sign(child,AuthorityScope::publication(source.manifest().manifest.namespace,0),&key).unwrap();
    let payload_read=Cell::new(0u64);let debit=Cell::new(0);
    let denied_work=(bytes.len()as u64)*40+512;
    let result=writer.commit_metered_with_scratch(signed,1<<20,|m|fixture.trust.authorize(m),&cancel,|reference,physical|{
        if reference.digest==digest{payload_read.set(payload_read.get()+physical);}
        Ok(1<<20)
    },&|work|{
        if work==denied_work{
            debit.set(debit.get()+1);
            return Err("E_RESOURCE_EXHAUSTED: authored payload work denial".into());
        }
        Ok(())
    });
    assert!(matches!(result,Err(error) if error.to_string().contains("authored payload work denial")));
    assert_eq!(debit.get(),1);assert_eq!(payload_read.get(),RECORD_BYTES+bytes.len()as u64);
    assert_eq!(writer.physical_bytes(),stage);assert_eq!(writer.head().unwrap().manifest.digest().unwrap(),committed);
    drop(writer);
    assert_eq!(Reader::open(&fixture.path,ReadLimits::default(),|m|fixture.trust.authorize(m)).unwrap().revision(),fixture.last);
}

#[test]
fn retry_verifies_retained_manifest_through_the_same_read_grant(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let source=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut child=source.manifest().manifest.clone();child.parents=vec![source.revision()];
    let key=SigningKey::from_bytes(&[7;32]);let mut writer=Writer::append(&fixture.path,ReadLimits::default(),source.revision(),|signed|fixture.trust.authorize(signed)).unwrap();
    let signed=SignedManifest::sign(child,AuthorityScope::publication(source.manifest().manifest.namespace,0),&key).unwrap();
    let manifest=writer.put(ChunkKind::MANIFEST,&signed.bytes().unwrap()).unwrap();
    let stage=writer.physical_bytes();let hits=Cell::new(0);
    let result=writer.commit_metered(signed,|m|fixture.trust.authorize(m),&cancel,|reference,_|{
        if reference.digest==manifest{hits.set(hits.get()+1);return Err("E_RESOURCE_EXHAUSTED: authored reuse grant denial".into());}
        Ok(1<<20)
    },&|_|Ok(()));
    assert!(matches!(result,Err(error) if error.to_string().contains("authored reuse grant denial")));
    assert_eq!(hits.get(),1);assert_eq!(writer.physical_bytes(),stage);
    assert_eq!(writer.head().unwrap().manifest.digest().unwrap(),fixture.last);
}

#[test]
fn selected_reader_charges_header_before_denied_codec_and_reuses_the_meter(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let source=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut child=source.manifest().manifest.clone();child.parents=vec![source.revision()];
    let key=SigningKey::from_bytes(&[7;32]);let mut writer=Writer::append(&fixture.path,ReadLimits::default(),source.revision(),|signed|fixture.trust.authorize(signed)).unwrap();
    let payload=vec![0x4c;3211];let digest=writer.put(ChunkKind::NATIVE,&payload).unwrap();child.owned_roots.insert(digest);
    writer.commit(SignedManifest::sign(child,AuthorityScope::publication(source.manifest().manifest.namespace,0),&key).unwrap(),
        |signed|fixture.trust.authorize(signed),&cancel).unwrap();
    drop(writer);
    let reader=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let reserved=Cell::new(0u64);let approved=Cell::new(false);let codec_debits=Cell::new(0usize);
    let codec_work=(payload.len()as u64)*40+512;
    let debit=|work,bytes|->Result<()>{
        if work==codec_work {
            if !approved.get(){return Err("E_RESOURCE_EXHAUSTED: authored selected codec denial".into());}
            codec_debits.set(codec_debits.get()+1);
        }
        reserved.set(reserved.get()+bytes);Ok(())
    };
    let metered=reader.checked_metered(1<<20,&cancel,&debit);
    let denied=metered.get(digest);
    assert!(matches!(denied,Err(error) if error.to_string().contains("authored selected codec denial")));
    assert_eq!(reserved.get(),RECORD_BYTES);assert_eq!(codec_debits.get(),0);
    approved.set(true);
    assert_eq!(metered.get(digest).unwrap().bytes,payload);
    assert_eq!(reserved.get(),2*RECORD_BYTES+payload.len()as u64);assert_eq!(codec_debits.get(),1);
    cancel.store(true,Ordering::Release);
    assert!(matches!(metered.get(digest),Err(error) if error.to_string().starts_with("E_CANCELLED:")));
    assert_eq!(reserved.get(),2*RECORD_BYTES+payload.len()as u64);
}

#[test]
fn unknown_selected_codec_is_not_digest_corruption_or_an_older_head(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let reader=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let manifest=reader.commit().manifest_digest;
    let location=reader.inventory()[&manifest];
    let mut file=OpenOptions::new().write(true).open(&fixture.path).unwrap();
    file.seek(SeekFrom::Start(location.offset+2)).unwrap();file.write_all(&2u16.to_le_bytes()).unwrap();file.sync_all().unwrap();
    let reserved=Cell::new(0u64);
    let debit=|_,bytes|->Result<()>{reserved.set(reserved.get()+bytes);Ok(())};
    let selected=reader.get_metered(manifest,1<<20,&cancel,&debit);
    assert!(matches!(selected,Err(error) if error.to_string()=="E_UNSUPPORTED: native record codec 2"));
    assert_eq!(reserved.get(),RECORD_BYTES);
    let head=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed));
    assert!(matches!(head,Err(error) if error.to_string()=="E_UNSUPPORTED: native record codec 2"));
    // Restore the codec byte; a distinct corruption of the authenticated
    // payload is independently diagnosed as an integrity failure.
    file.seek(SeekFrom::Start(location.offset+2)).unwrap();file.write_all(&0u16.to_le_bytes()).unwrap();
    file.seek(SeekFrom::Start(location.offset+RECORD_BYTES)).unwrap();file.write_all(&[0x01]).unwrap();file.sync_all().unwrap();
    let corrupt=reader.get_metered(manifest,1<<20,&cancel,&debit);
    assert!(matches!(corrupt,Err(error) if error.to_string()=="E_INTEGRITY: native payload digest"));
    assert_eq!(reserved.get(),RECORD_BYTES+location.length);
}

#[test]
fn record_write_denial_preserves_exact_prefix_debit_and_unpublished_head(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let mut writer=Writer::append(&fixture.path,ReadLimits::default(),fixture.last,|signed|fixture.trust.authorize(signed)).unwrap();
    let before=writer.physical_bytes();let payload=b"only the granted prefix can become physical";
    let debit=|_,_|->Result<()>{panic!("absolute extent rejection must precede every write debit")};
    let short=StorageGrant::new(before+RECORD_BYTES+payload.len()as u64-1,&cancel,&debit);
    assert!(matches!(writer.put_chunk_metered(ChunkKind::NATIVE,payload,Codec::Raw,&short),
        Err(error) if error.to_string().starts_with("E_RESOURCE_EXHAUSTED: native publication file extent")));
    assert_eq!(writer.actual_physical_bytes().unwrap(),before);

    let allow_payload=Cell::new(false);let accepted=Cell::new(0u64);
    let debit=|part,bytes|->Result<()>{
        if part==StoragePart::RecordPayload&&!allow_payload.get(){
            return Err("E_RESOURCE_EXHAUSTED: authored payload write denial".into());
        }
        accepted.set(accepted.get()+bytes);Ok(())
    };
    let grant=StorageGrant::new(u64::MAX,&cancel,&debit);
    let digest=Digest::chunk(ChunkKind::NATIVE,payload);
    assert!(matches!(writer.put_chunk_metered(ChunkKind::NATIVE,payload,Codec::Raw,&grant),
        Err(error) if error.to_string().contains("authored payload write denial")));
    assert_eq!(accepted.get(),RECORD_BYTES);
    assert_eq!(writer.actual_physical_bytes().unwrap(),before+RECORD_BYTES);
    assert_eq!(writer.physical_bytes(),before);assert!(writer.reference(digest).is_err());
    assert_eq!(writer.head().unwrap().manifest.digest().unwrap(),fixture.last);
    assert!(!writer.publication_uncertain);
    assert!(writer.put_chunk_metered(ChunkKind::NATIVE,payload,Codec::Raw,&grant).is_err());
    assert_eq!(accepted.get(),RECORD_BYTES); // no new I/O: torn record was not reused
    writer.discard_staged().unwrap();
    assert_eq!(writer.actual_physical_bytes().unwrap(),before);
    allow_payload.set(true);
    assert_eq!(writer.put_chunk_metered(ChunkKind::NATIVE,payload,Codec::Raw,&grant).unwrap().digest,digest);
    assert_eq!(accepted.get(),2*RECORD_BYTES+payload.len()as u64);
    assert_eq!(writer.put_chunk_metered(ChunkKind::NATIVE,payload,Codec::Raw,&grant).unwrap().digest,digest);
    assert_eq!(accepted.get(),2*RECORD_BYTES+payload.len()as u64); // a duplicate never writes again
}

#[test]
fn denying_footer_before_syscall_allows_same_candidate_to_retry(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let before=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut child=before.manifest().manifest.clone();child.parents=vec![before.revision()];
    let expected=child.digest().unwrap();let key=SigningKey::from_bytes(&[7;32]);
    let signed=SignedManifest::sign(child,AuthorityScope::publication(before.manifest().manifest.namespace,0),&key).unwrap();
    let mut writer=Writer::append(&fixture.path,ReadLimits::default(),fixture.last,|signed|fixture.trust.authorize(signed)).unwrap();
    let initial=writer.physical_bytes();let footer_allowed=Cell::new(false);let accepted=Cell::new(0u64);
    let debit=|part,bytes|->Result<()>{
        if part==StoragePart::CommitFooter&&!footer_allowed.get() {return Err("E_RESOURCE_EXHAUSTED: authored footer debit denial".into());}
        accepted.set(accepted.get()+bytes);Ok(())
    };
    let grant=StorageGrant::new(u64::MAX,&cancel,&debit);
    let result=writer.commit_metered_with_storage(signed.clone(),1<<20,|m|fixture.trust.authorize(m),&cancel,|_,_|Ok(1<<20),&|_|Ok(()),&grant);
    assert!(matches!(result,Err(error) if error.to_string().contains("authored footer debit denial")));
    assert!(!writer.publication_uncertain);
    assert_eq!(writer.head().unwrap().manifest.digest().unwrap(),fixture.last);
    let retained=writer.actual_physical_bytes().unwrap();
    assert!(retained>initial);assert_eq!(accepted.get(),retained-initial);
    assert_eq!(Reader::open(&fixture.path,ReadLimits::default(),|m|fixture.trust.authorize(m)).unwrap().revision(),fixture.last);
    footer_allowed.set(true);
    let committed=writer.commit_metered_with_storage(signed,1<<20,|m|fixture.trust.authorize(m),&cancel,|_,_|Ok(1<<20),&|_|Ok(()),&grant).unwrap();
    assert_eq!(accepted.get(),committed.committed_end-initial);
    assert_eq!(writer.head().unwrap().manifest.digest().unwrap(),expected);
    drop(writer);
    assert_eq!(Reader::open(&fixture.path,ReadLimits::default(),|m|fixture.trust.authorize(m)).unwrap().revision(),expected);
}

#[test]
fn a_short_footer_then_failed_syscall_keeps_both_attempts_and_uncertainty(){
    struct ShortThenFail{calls:usize}
    impl Write for ShortThenFail{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            self.calls+=1;if self.calls==1{Ok(bytes.len().min(7))}
            else{Err(std::io::Error::other("authored storage failure"))}
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut file=ShortThenFail{calls:0};let cancel=AtomicBool::new(false);let reserved=Cell::new(0u64);
    let debit=|part,bytes|->Result<()>{assert_eq!(part,StoragePart::CommitFooter);reserved.set(reserved.get()+bytes);Ok(())};
    let grant=StorageGrant::new(u64::MAX,&cancel,&debit);let mut started=false;
    assert!(write_physical(&mut file,&[0;TRAILER_BYTES as usize],StoragePart::CommitFooter,&grant,Some(&mut started)).is_err());
    assert!(started);assert_eq!(file.calls,2);assert_eq!(reserved.get(),2*TRAILER_BYTES-7);
}

#[test]
fn selective_result_cannot_keep_separately_admissible_chunks_under_one_small_grant(){
    let fixture=fixture().unwrap();let cancel=AtomicBool::new(false);
    let source=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let mut child=source.manifest().manifest.clone();child.parents=vec![source.revision()];
    let key=SigningKey::from_bytes(&[7;32]);let mut writer=Writer::append(&fixture.path,ReadLimits::default(),source.revision(),|signed|fixture.trust.authorize(signed)).unwrap();
    let size=32usize<<10;
    let first=writer.put(ChunkKind::NATIVE,&vec![0x11;size]).unwrap();
    let second=writer.put(ChunkKind::NATIVE,&vec![0x22;size]).unwrap();
    child.owned_roots.extend([first,second]);
    writer.commit(SignedManifest::sign(child,AuthorityScope::publication(source.manifest().manifest.namespace,0),&key).unwrap(),
        |signed|fixture.trust.authorize(signed),&cancel).unwrap();
    drop(writer);
    let reader=Reader::open(&fixture.path,ReadLimits::default(),|signed|fixture.trust.authorize(signed)).unwrap();
    let refs=BTreeSet::from([first,second]);
    let raw=2*size as u64;
    let map_memory=2*256+4096;
    let available=map_memory+raw-1;
    let paid=Cell::new(0u64);
    let debit=|_,bytes|->Result<()>{paid.set(paid.get()+bytes);Ok(())};
    assert!(matches!(selective_read_metered(&reader,&refs,raw,available,&cancel,&debit),
        Err(error) if error.to_string().contains("simultaneous selective output buffers")));
    assert_eq!(paid.get(),0); // whole-result admission occurs before either read
    for digest in &refs{assert_eq!(reader.get_metered(*digest,available,&cancel,&debit).unwrap().bytes.len(),size);}
    let before=paid.get();
    let result=selective_read_metered(&reader,&refs,raw,available+size as u64+1,&cancel,&debit).unwrap();
    assert_eq!(result.len(),2);assert_eq!(paid.get()-before,raw+2*RECORD_BYTES);
}

#[test]
fn exact_older_commit_uses_only_its_physical_prefix_and_never_claims_a_preserved_whole_file()->Result<()>{
    let fixture=fixture()?;let cancel=AtomicBool::new(false);
    let first=Reader::open_revision(&fixture.path,ReadLimits::default(),fixture.first,|m|fixture.trust.authorize(m))?;
    let extent=first.commit().committed_end;
    assert!(extent<first.recovery().physical_bytes);
    let open=|revision,end|Reader::open_locked_prefix(&fixture.path,ReadLimits::default(),revision,end,
        |m|fixture.trust.authorize(m),1<<20,&cancel,&|_,_|Ok(()));
    let mut selected=open(fixture.first,extent)?;
    assert!(selected.restart_path().is_none());
    let source=std::fs::read(&fixture.path)?;
    let expected=Digest(Sha256::digest(&source[..extent as usize]).into());
    let mut budget=crate::operative::Budget::new(crate::operative::Limits{work:1<<20,read_bytes:1<<20,
        memory_bytes:32<<20,..Default::default()},&cancel);
    assert_eq!(selected.locked_commit_digest(&mut budget)?,expected);
    assert_eq!(budget.read_bytes,extent);
    assert!(selected.verify_preserved_file(expected,&mut budget).is_err());
    assert_eq!(selected.preserved_sha256(),None);
    assert!(open(fixture.last,extent).is_err());
    assert!(open(fixture.first,extent+1).is_err());
    assert!(open(fixture.first,extent-1).is_err());
    assert!(open(fixture.first,source.len() as u64+1).is_err());
    cancel.store(true,Ordering::Release);
    assert!(selected.locked_commit_digest(&mut budget).is_err());
    Ok(())
}
