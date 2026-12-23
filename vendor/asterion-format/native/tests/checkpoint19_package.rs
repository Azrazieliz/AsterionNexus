//! Deferred Checkpoint 19 package acceptance. This source is intentionally not
//! executed during the owner's implementation-only phase. These tests establish
//! package behavior only; they do not establish derivative/domain competence.
use asterion_store::{neutral::{
    cbor::{self, Limits as CborLimits, Value},
    closure::{self, ChunkRef, Closure, Edge},
    container::{self, AuthorityState, Codec, ReadLimits, Reader, Writer},
    identity::{AuthorityScope, DependencyClass,DependencyPin, Digest, Genesis, KeyRotation, NamespaceId, RevisionManifest, SignedManifest, TrustedKeys},
    merkle::MerkleMap, ChunkKind, ChunkRead, ChunkWrite, MemoryStore,
}, Result};
use ed25519_dalek::SigningKey;
use std::{collections::{BTreeMap, BTreeSet}, fs::{self, OpenOptions}, io::{Read, Seek, SeekFrom, Write}, path::Path, sync::atomic::AtomicBool};

fn authority() -> Result<(SigningKey, Genesis, TrustedKeys)> {
    let key = SigningKey::from_bytes(&[7; 32]);
    let mut namespace = [1; 16]; namespace[6] = 0x41; namespace[8] = 0x81;
    let genesis = Genesis::bind(NamespaceId(namespace), "package-conformance-author", &key)?;
    let mut trust = TrustedKeys::default();
    trust.keys.insert(genesis.namespace, BTreeSet::from([key.verifying_key().to_bytes()]));
    Ok((key, genesis, trust))
}
fn sign(manifest: RevisionManifest, key: &SigningKey) -> Result<SignedManifest> {
    let scope = AuthorityScope::publication(manifest.namespace, 0);
    SignedManifest::sign(manifest, scope, key)
}
fn file(path: &Path) -> Result<(TrustedKeys, Digest, ChunkRef, ChunkRef)> {
    let (key, genesis, trust) = authority()?;
    let mut writer = Writer::create(path, ReadLimits::default())?;
    let genesis_hash = writer.put(ChunkKind::AUTHORITY, &genesis.bytes()?)?;
    let payload = writer.put_chunk(ChunkKind::NATIVE, b"retained native payload", Codec::Raw)?;
    let unselected = writer.put_chunk(ChunkKind::NATIVE, b"unselected independent payload", Codec::Raw)?;
    let object = writer.put(ChunkKind::OBJECT, &cbor::encode(&Value::map([(0, Value::text("native-content")), (1, payload.value())]), CborLimits::default())?)?;
    let map = MerkleMap::default().insert(&mut writer, b"independent-role", object)?;
    let mut manifest = RevisionManifest::new(genesis.namespace, genesis_hash, None)?;
    manifest.semantic_roots.insert("objects".into(), map.root.ok_or("absent map root")?);
    let manifest = sign(manifest, &key)?; let revision = manifest.manifest.digest()?;
    writer.commit(manifest, |m| trust.authorize(m), &AtomicBool::new(false))?;
    Ok((trust, revision, payload, unselected))
}

#[test]
fn deterministic_cbor_preferred_encoding_and_rejection_vectors() -> Result<()> {
    let limits = CborLimits::default();
    let cases = [
        (Value::Unsigned(23), vec![0x17]),
        (Value::Unsigned(24), vec![0x18, 0x18]),
        (Value::integer(-25), vec![0x38, 0x18]),
        (Value::float(1.0), vec![0xf9, 0x3c, 0x00]),
        (Value::float(-0.0), vec![0xf9, 0x80, 0x00]),
        (Value::float(2f64.powi(-24)), vec![0xf9, 0x00, 0x01]),
        (Value::float(f64::NAN), vec![0xf9, 0x7e, 0x00]),
    ];
    for (value, encoded) in cases {
        assert_eq!(cbor::encode(&value, limits)?, encoded);
        assert_eq!(cbor::decode(&encoded, limits)?, value);
    }
    for malformed in [vec![0x18, 0x01], vec![0x9f, 0xff], vec![0xa2, 0x01, 0x00, 0x01, 0x01],
        vec![0xa2, 0x02, 0x00, 0x01, 0x00], vec![0xfa, 0x3f, 0x80, 0, 0], vec![0xf9, 0x7e, 1], vec![0, 0]] {
        assert!(cbor::decode(&malformed, limits).is_err());
    }
    assert!(cbor::encode(&Value::Text("e\u{301}".into()), limits).is_err());
    assert_eq!(Value::text("e\u{301}"), Value::Text("é".into()));
    let shuffled = Value::Map(vec![(Value::Unsigned(2), Value::Bool(true)), (Value::Unsigned(1), Value::Bool(false))]);
    assert_eq!(cbor::encode(&shuffled, limits)?, vec![0xa2, 0x01, 0xf4, 0x02, 0xf5]);
    assert!(cbor::decode(&[0x9b, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff], limits).is_err());
    Ok(())
}

#[test]
fn namespace_authority_key_rotation_and_scope_cannot_be_forged() -> Result<()> {
    let (key, genesis, trust) = authority()?;
    let manifest = sign(RevisionManifest::new(genesis.namespace, genesis.digest()?, None)?, &key)?;
    trust.authorize(&manifest)?;
    let mut altered = manifest.clone(); altered.manifest.discovery = Value::text("altered after signature");
    assert!(altered.verify_origin().is_err());
    let foreign = SigningKey::from_bytes(&[9; 32]);
    let forged = sign(manifest.manifest.clone(), &foreign)?;
    forged.verify_origin()?;
    assert!(trust.authorize(&forged).is_err());
    let rotation = KeyRotation::sign(genesis.namespace, genesis.digest()?, 1, &key, &foreign)?;
    rotation.verify(genesis.namespace, genesis.digest()?, 0, genesis.key)?;
    assert!(rotation.verify(genesis.namespace, genesis.digest()?, 1, genesis.key).is_err());
    assert_eq!(KeyRotation::from_bytes(&rotation.bytes()?)?, rotation);
    assert_eq!(genesis.namespace, rotation.namespace);
    Ok(())
}

#[test]
fn exact_physical_widths_and_no_implicit_authority_from_origin() -> Result<()> {
    let directory = tempfile::tempdir()?; let path = directory.path().join("native.asterion");
    let (trust, revision, payload, _) = file(&path)?;
    let reader = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    assert_eq!(reader.revision(), revision);
    assert_eq!(reader.authority(), AuthorityState::Authorized);
    assert_eq!(reader.slice(payload, 9, 15)?, b"native");
    let bytes = fs::read(&path)?;
    assert_eq!(&bytes[..8], b"ASTERION");
    assert_eq!(&bytes[8..12], &[1, 0, 0, 0]);
    assert_eq!(&bytes[16..20], &[32, 0, 0, 0]);
    assert!(bytes[20..32].iter().all(|b| *b == 0));
    let record = reader.inventory().get(&payload.digest).ok_or("payload absent")?;
    assert_eq!(record.length, 56 + payload.raw_bytes);
    assert_eq!(reader.commit().committed_end - reader.commit().trailer_offset, 112);
    assert_eq!(&bytes[reader.commit().trailer_offset as usize..][..8], b"ASTRCMT1");
    let inspection = Reader::inspect(&path, ReadLimits::default())?;
    assert_eq!(inspection.authority(), AuthorityState::VerifiedOriginOnly);
    assert!(Reader::open(&path, ReadLimits::default(), |m| TrustedKeys::default().authorize(m)).is_err());
    Ok(())
}

#[test]
fn host_discriminator_preserves_accepted_legacy_and_reports_unknown_neutral_versions(){
    let mut neutral=[0u8;32];neutral[..8].copy_from_slice(b"ASTERION");neutral[8..10].copy_from_slice(&99u16.to_le_bytes());neutral[16..20].copy_from_slice(&32u32.to_le_bytes());
    assert!(container::is_neutral_header(&neutral));
    let mut legacy=[0u8;32];legacy[..12].copy_from_slice(b"ASTERION\0\x01\0\0");legacy[12..16].copy_from_slice(&80u32.to_be_bytes());legacy[16..21].copy_from_slice(b"{\"id\"");
    assert!(!container::is_neutral_header(&legacy));
    assert!(!container::is_neutral_header(b"SQLite format 3\0"));
}

#[test]
fn bounded_decode_and_opening_charge_actual_metadata_before_allocating()->Result<()>{
    let value=Value::Array(vec![Value::Unsigned(0);10000]);let encoded=cbor::encode(&value,CborLimits::default())?;
    assert!(cbor::decode_bounded(&encoded,CborLimits::default(),16<<10).is_err());
    assert_eq!(cbor::decode_bounded(&encoded,CborLimits::default(),1<<20)?,value);
    let directory=tempfile::tempdir()?;let path=directory.path().join("bounded.asterion");let(trust,revision,_,_)=file(&path)?;
    assert!(Reader::open_revision_bounded(&path,ReadLimits::default(),revision,|m|trust.authorize(m),31,&AtomicBool::new(false)).is_err());
    assert!(Reader::open_bounded(&path,ReadLimits::default(),|m|trust.authorize(m),1<<20,&AtomicBool::new(true)).is_err());
    let reader=Reader::open_bounded(&path,ReadLimits::default(),|m|trust.authorize(m),1<<20,&AtomicBool::new(false))?;
    assert!(reader.recovery().metadata_read_bytes>=32+112);assert!(reader.recovery().metadata_read_bytes<1<<20);Ok(())
}

#[test]
fn standalone_replay_uses_retained_signed_manifest_pins_without_source_footers()->Result<()>{
    let directory=tempfile::tempdir()?;let source=directory.path().join("source.asterion");let portable=directory.path().join("portable.asterion");
    let(trust,first,old_payload,_)=file(&source)?;let key=SigningKey::from_bytes(&[7;32]);let cancel=AtomicBool::new(false);
    let reader=Reader::open(&source,ReadLimits::default(),|m|trust.authorize(m))?;
    let mut next=reader.manifest().manifest.clone();next.parents=vec![first];next.semantic_roots.clear();
    next.dependencies.push(DependencyPin{namespace:next.namespace,revision:first,manifest_chunk:reader.commit().manifest_digest,class:DependencyClass::Replay,policy:Value::Null});
    next.discovery=Value::text("explicit replay-retained revision");drop(reader);
    let mut writer=Writer::append(&source,ReadLimits::default(),first,|m|trust.authorize(m))?;
    let current_bytes=writer.put_chunk(ChunkKind::NATIVE,&vec![41;9<<20],Codec::Raw)?;next.owned_roots.insert(current_bytes.digest);
    let next=sign(next,&key)?;let current=next.manifest.digest()?;writer.commit(next,|m|trust.authorize(m),&cancel)?;drop(writer);
    let reader=Reader::open(&source,ReadLimits::default(),|m|trust.authorize(m))?;
    Writer::materialize(&reader,&portable,ReadLimits::default(),true,|m|trust.authorize(m),&cancel)?;drop(reader);
    let physical=Reader::open(&portable,ReadLimits::default(),|m|trust.authorize(m))?;
    assert_eq!(physical.revision(),current);assert_eq!(physical.commit().previous_trailer,None);drop(physical);
    // The original source may be unavailable: exact logical history is owned
    // by this standalone file, independent of source offsets and trailers.
    fs::remove_file(&source)?;
    let old=Reader::open_revision_bounded(&portable,ReadLimits::default(),first,|m|trust.authorize(m),1<<20,&cancel)?;
    assert_eq!(old.revision(),first);assert!(old.recovery().retained_logical_revision);
    assert_eq!(old.get(old_payload.digest)?.bytes,b"retained native payload");assert!(old.recovery().metadata_read_bytes<1<<20);
    old.verify_closure(true,&cancel)?;Ok(())
}

#[test]
fn materialization_checks_every_source_read_and_never_promotes_a_denied_copy()->Result<()>{
    let directory=tempfile::tempdir()?;let source=directory.path().join("source.asterion");
    let output=directory.path().join("bounded.asterion");let denied=directory.path().join("denied.asterion");
    let(trust,revision,payload,unselected)=file(&source)?;let cancel=AtomicBool::new(false);
    let reader=Reader::open(&source,ReadLimits::default(),|m|trust.authorize(m))?;
    let observed=std::cell::RefCell::new(BTreeMap::<Digest,usize>::new());
    let checked=reader.checked(|reference|{*observed.borrow_mut().entry(reference.digest).or_default()+=1;Ok(8<<20)},&cancel);
    Writer::materialize_checked(&reader,&checked,&output,ReadLimits::default(),closure::Limits{memory_bytes:8<<20,..Default::default()},|m|trust.authorize(m),&cancel)?;
    assert_eq!(Reader::open(&output,ReadLimits::default(),|m|trust.authorize(m))?.revision(),revision);
    assert_eq!(observed.borrow().get(&payload.digest),Some(&2),"closure discovery and payload copy each use the caller's grant");
    assert!(!observed.borrow().contains_key(&unselected.digest));
    let calls=std::cell::Cell::new(0usize);let rejecting=reader.checked(|_|{calls.set(calls.get()+1);Err("E_RESOURCE_EXHAUSTED: exact caller read grant".into())},&cancel);
    assert!(Writer::materialize_checked(&reader,&rejecting,&denied,ReadLimits::default(),closure::Limits::default(),|m|trust.authorize(m),&cancel).is_err());
    assert_eq!(calls.get(),1);assert!(!denied.exists());Ok(())
}

#[test]
fn torn_append_and_corrupt_new_manifest_recover_exact_prior_commit() -> Result<()> {
    let directory = tempfile::tempdir()?; let path = directory.path().join("recovery.asterion");
    let (trust, first, _, _) = file(&path)?;
    let before = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    let prior_footer = before.commit().trailer_offset;
    let mut next = before.manifest().manifest.clone(); next.parents = vec![first]; next.discovery = Value::text("next revision");
    let key = SigningKey::from_bytes(&[7; 32]);
    let mut writer = Writer::append(&path, ReadLimits::default(), first, |m| trust.authorize(m))?;
    let second = writer.commit(sign(next, &key)?, |m| trust.authorize(m), &AtomicBool::new(false))?;
    assert_eq!(second.previous_trailer, Some(prior_footer));
    drop(writer);
    OpenOptions::new().append(true).open(&path)?.write_all(b"partial uncommitted record ASTRCMT1")?;
    let recovered = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    assert_eq!(recovered.commit(), &second);
    assert!(recovered.recovery().ignored_tail_bytes > 0);
    let record = *recovered.inventory().get(&second.manifest_digest).ok_or("manifest absent")?;
    let mut damaged = OpenOptions::new().read(true).write(true).open(&path)?;
    damaged.seek(SeekFrom::Start(record.offset + 56))?;
    let mut byte = [0; 1]; damaged.read_exact(&mut byte)?; byte[0] ^= 1;
    damaged.seek(SeekFrom::Start(record.offset + 56))?; damaged.write_all(&byte)?; damaged.sync_all()?;
    let recovered = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    assert_eq!(recovered.revision(), first);
    assert_eq!(recovered.commit().trailer_offset, prior_footer);
    Ok(())
}

#[test]
fn staged_branch_extends_the_published_parent_and_retains_physical_candidate_history()->Result<()>{
    let directory=tempfile::tempdir()?;let path=directory.path().join("branch.asterion");
    let(trust,published,payload,_)=file(&path)?;let key=SigningKey::from_bytes(&[7;32]);let cancel=AtomicBool::new(false);
    let baseline=Reader::open_revision(&path,ReadLimits::default(),published,|m|trust.authorize(m))?;
    let original=baseline.manifest().manifest.clone();let original_footer=baseline.commit().trailer_offset;drop(baseline);
    let mut candidate=original.clone();candidate.parents=vec![published];candidate.discovery=Value::text("candidate excluded by the published vector");
    let mut writer=Writer::append(&path,ReadLimits::default(),published,|m|trust.authorize(m))?;
    // Future fixture places the old footer beyond the raw recovery scan grant.
    // Its exact pin remains reachable through the retained footer chain.
    let gap=writer.put_chunk(ChunkKind::NATIVE,&vec![29;9<<20],Codec::Raw)?;candidate.owned_roots.insert(gap.digest);
    let candidate=sign(candidate,&key)?;let storage=candidate.manifest.digest()?;
    let staged=writer.commit(candidate,|m|trust.authorize(m),&cancel)?;drop(writer);
    assert!(staged.trailer_offset-original_footer>ReadLimits::default().recovery_scan_bytes);
    assert_eq!(Reader::open_revision(&path,ReadLimits::default(),published,|m|trust.authorize(m))?.revision(),published);
    assert!(Writer::append(&path,ReadLimits::default(),published,|m|trust.authorize(m)).is_err());
    assert!(Writer::append_branch(&path,ReadLimits::default(),published,published,|m|trust.authorize(m)).is_err());
    let mut branch=Writer::append_branch(&path,ReadLimits::default(),storage,published,|m|trust.authorize(m))?;
    assert_eq!(branch.head().ok_or("storage head")?.manifest.digest()?,storage);
    let mut wrong=original.clone();wrong.parents=vec![storage];wrong.discovery=Value::text("wrong logical parent");
    assert!(branch.commit(sign(wrong,&key)?,|m|trust.authorize(m),&cancel).is_err());
    let mut corrected=original;corrected.parents=vec![published];corrected.discovery=Value::text("corrected candidate from the still-published revision");
    let corrected=sign(corrected,&key)?;let corrected_revision=corrected.manifest.digest()?;
    let committed=branch.commit(corrected,|m|trust.authorize(m),&cancel)?;assert_eq!(committed.previous_trailer,Some(staged.trailer_offset));drop(branch);
    let latest=Reader::open(&path,ReadLimits::default(),|m|trust.authorize(m))?;assert_eq!(latest.revision(),corrected_revision);
    assert_eq!(latest.manifest().manifest.parents,vec![published]);assert!(latest.inventory().contains_key(&gap.digest));
    assert_eq!(latest.get(payload.digest)?.bytes,b"retained native payload");
    assert_eq!(Reader::open_revision(&path,ReadLimits::default(),storage,|m|trust.authorize(m))?.revision(),storage);
    assert!(Writer::append_branch(&path,ReadLimits::default(),corrected_revision,Digest([99;32]),|m|trust.authorize(m)).is_err());Ok(())
}

#[test]
fn portable_export_preserves_signatures_and_reachable_bytes_only() -> Result<()> {
    let directory = tempfile::tempdir()?; let path = directory.path().join("source.asterion");
    let (trust, _, payload, unused) = file(&path)?;
    let reader = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    let destination = directory.path().join("independent.asterion");
    Writer::materialize(&reader, &destination, ReadLimits::default(), false, |m| trust.authorize(m), &AtomicBool::new(false))?;
    let transferred = Reader::open(&destination, ReadLimits::default(), |m| trust.authorize(m))?;
    assert_eq!(reader.manifest().bytes()?, transferred.manifest().bytes()?);
    assert_eq!(reader.revision(), transferred.revision());
    assert_eq!(reader.get(payload.digest)?, transferred.get(payload.digest)?);
    assert!(!transferred.inventory().contains_key(&unused.digest));
    transferred.verify_closure(false, &AtomicBool::new(false))?;
    Ok(())
}

#[test]
fn missing_operative_content_prevents_promotion_but_optional_reference_does_not() -> Result<()> {
    let directory = tempfile::tempdir()?; let path = directory.path().join("closure.asterion");
    let (key, genesis, trust) = authority()?;
    let mut writer = Writer::create(&path, ReadLimits::default())?;
    let genesis_hash = writer.put(ChunkKind::AUTHORITY, &genesis.bytes()?)?;
    let absent = ChunkRef { digest: Digest::chunk(ChunkKind::NATIVE, b"missing weights"), kind: ChunkKind::NATIVE, raw_bytes: 15 };
    let mut closure = Closure { operation: "native.producer".into(), roots: vec![Edge { target: absent, class: DependencyClass::Operative, scope: "owned parameters".into() }] };
    let root = writer.put(ChunkKind::CLOSURE, &closure.bytes()?)?;
    let mut manifest = RevisionManifest::new(genesis.namespace, genesis_hash, None)?; manifest.owned_roots.insert(root);
    assert!(writer.commit(sign(manifest.clone(), &key)?, |m| trust.authorize(m), &AtomicBool::new(false)).is_err());
    assert!(Reader::inspect(&path, ReadLimits::default()).is_err());
    closure.roots[0].class = DependencyClass::Optional;
    manifest.owned_roots = BTreeSet::from([writer.put(ChunkKind::CLOSURE, &closure.bytes()?)?]);
    writer.commit(sign(manifest, &key)?, |m| trust.authorize(m), &AtomicBool::new(false))?;
    drop(writer);
    let reader = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    reader.verify_closure(false, &AtomicBool::new(false))?;
    assert!(closure::plan(&reader, &reader.manifest().manifest.required_roots(false), closure::Limits { include_optional: true, ..Default::default() }, &AtomicBool::new(false)).is_err());
    Ok(())
}

#[test]
fn persistent_balanced_map_keeps_history_and_revision_bound_range_cursors() -> Result<()> {
    let cancel = AtomicBool::new(false); let mut store = MemoryStore::new(64 << 20); let mut map = MerkleMap::default();
    let mut expected = BTreeMap::new();
    for index in (0u32..4096).rev() {
        let value = store.put(ChunkKind::NATIVE, &index.to_le_bytes())?;
        map = map.insert(&mut store, &index.to_be_bytes(), value)?; expected.insert(index.to_be_bytes().to_vec(), value);
    }
    let checked = map.verify(&store, 8192, &cancel)?;
    assert_eq!(checked.entries, 4096); assert!(checked.height <= 18);
    let before = map;
    let page = map.range(&store, &100u32.to_be_bytes(), Some(&300u32.to_be_bytes()), None, 17, 100, &cancel)?;
    assert_eq!(page.entries, expected.range(100u32.to_be_bytes().to_vec()..300u32.to_be_bytes().to_vec()).take(17).map(|(k, v)| (k.clone(), *v)).collect::<Vec<_>>());
    let cursor = page.next.ok_or("range should continue")?;
    map = map.remove(&mut store, &125u32.to_be_bytes())?;
    assert!(map.range(&store, &100u32.to_be_bytes(), Some(&300u32.to_be_bytes()), Some(&cursor), 17, 100, &cancel).is_err());
    assert_eq!(map.get(&store, &125u32.to_be_bytes())?, None);
    assert_eq!(before.get(&store, &125u32.to_be_bytes())?, expected.get(&125u32.to_be_bytes().to_vec()).copied());
    map.verify(&store, 8192, &cancel)?;
    assert!(map.verify(&store, 10, &cancel).is_err());
    Ok(())
}

#[test]
fn compressed_frames_are_independent_and_dead_roles_are_not_read() -> Result<()> {
    let directory = tempfile::tempdir()?; let path = directory.path().join("selective.asterion");
    let (trust, revision, payload, unrelated) = file(&path)?;
    let before = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    let mut writer = Writer::append(&path, ReadLimits::default(), revision, |m| trust.authorize(m))?;
    let raw = (0..4096).map(|i| (i % 251) as u8).collect::<Vec<_>>();
    let compressed = writer.put_chunk(ChunkKind::NATIVE, &raw, Codec::Zstd(3))?;
    let mut manifest = before.manifest().manifest.clone(); manifest.parents.push(revision); manifest.owned_roots.insert(compressed.digest);
    writer.commit(sign(manifest, &SigningKey::from_bytes(&[7; 32]))?, |m| trust.authorize(m), &AtomicBool::new(false))?; drop(writer);
    let reader = Reader::open(&path, ReadLimits::default(), |m| trust.authorize(m))?;
    assert_eq!(reader.get(compressed.digest)?.bytes, raw);
    let entry = *reader.inventory().get(&unrelated.digest).ok_or("unrelated chunk absent")?;
    let mut damaged = OpenOptions::new().write(true).open(&path)?; damaged.seek(SeekFrom::Start(entry.offset + 56))?; damaged.write_all(b"X")?; damaged.sync_all()?;
    let selected = container::selective_read(&reader, &BTreeSet::from([payload.digest]), payload.raw_bytes, &AtomicBool::new(false))?;
    assert_eq!(selected.len(), 1);
    assert!(reader.get(unrelated.digest).is_err());
    assert!(container::selective_read(&reader, &BTreeSet::from([payload.digest]), payload.raw_bytes - 1, &AtomicBool::new(false)).is_err());
    Ok(())
}
