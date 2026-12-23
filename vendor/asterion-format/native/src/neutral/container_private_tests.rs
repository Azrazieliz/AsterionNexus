//! Future byte-level regressions. These tests are source only during the
//! Checkpoint 19 code-only phase and require subsequent execution authority.
use super::*;
use crate::neutral::identity::{AuthorityScope,NamespaceId,RevisionManifest,TrustedKeys};

struct Fixture{
    directory:tempfile::TempDir,path:std::path::PathBuf,
    key:ed25519_dalek::SigningKey,trust:TrustedKeys,source:Arc<Reader>,large:Digest,
}
fn fixture()->Result<Fixture>{
    let directory=tempfile::tempdir()?;let path=directory.path().join("source.asterion");
    let key=ed25519_dalek::SigningKey::from_bytes(&[74;32]);
    let mut bytes=[74;16];bytes[6]=0x4a;bytes[8]=0x8a;let namespace=NamespaceId(bytes);
    let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
    let mut writer=Writer::create(&path,ReadLimits::default())?;
    let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"deferred-private-append-test",&key)?.bytes()?)?;
    let large=writer.put(ChunkKind::NATIVE,&vec![0x37;2<<20])?;
    let mut manifest=RevisionManifest::new(namespace,genesis,None)?;manifest.owned_roots.insert(large);
    writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?,|manifest|trust.authorize(manifest),&AtomicBool::new(false))?;
    drop(writer);let source=Arc::new(Reader::open(&path,ReadLimits::default(),|manifest|trust.authorize(manifest))?);
    Ok(Fixture{directory,path,key,trust,source,large})
}
fn signed_child(fixture:&Fixture,new:Digest)->Result<SignedManifest>{
    let mut manifest=fixture.source.manifest().manifest.clone();manifest.parents=vec![fixture.source.revision()];manifest.owned_roots.insert(new);
    SignedManifest::sign(manifest,AuthorityScope::publication(fixture.source.manifest().manifest.namespace,0),&fixture.key)
}

#[test]
fn private_tail_reopens_actual_bytes_and_matches_later_canonical_revision()->Result<()>{
    let fixture=fixture()?;let cancel=AtomicBool::new(false);let before=std::fs::read(&fixture.path)?;
    let mut staged=Writer::private_append(fixture.source.clone(),fixture.directory.path(),ReadLimits::default(),|manifest|fixture.trust.authorize(manifest),&cancel)?;
    let new=staged.put(ChunkKind::NATIVE,b"actual edited native payload")?;let child=signed_child(&fixture,new)?;let revision=child.manifest.digest()?;
    let mut actual_reads=0u64;
    staged.commit_checked(child.clone(),|manifest|fixture.trust.authorize(manifest),&cancel,|reference|{
        actual_reads=actual_reads.checked_add(reference.raw_bytes).ok_or("test read count overflow")?;Ok(32<<20)
    })?;
    assert!(actual_reads>=2<<20,"complete closure verification still reads actual inherited bytes");
    let private_extent=staged.file.lock().map_err(|_|"test private lock")?.len()?.checked_sub(fixture.source.commit().committed_end).ok_or("test private extent")?;
    assert!(private_extent<64<<10,"unchanged 2 MiB native data must not be copied into the private tail");
    let private=staged.into_private_reader(|manifest|fixture.trust.authorize(manifest),1<<20,&cancel)?;
    assert!(private.is_private()?);assert_eq!(private.revision(),revision);
    assert_eq!(private.get(fixture.large)?.bytes,vec![0x37;2<<20]);
    assert_eq!(private.get(new)?.bytes,b"actual edited native payload");
    assert_eq!(std::fs::read(&fixture.path)?,before);

    // The private bytes are not a deliverable. The ordinary append publishes
    // exactly the same signed root and independently hash-verified records.
    let(mut canonical,opening_reads)=Writer::append_bounded(&fixture.path,ReadLimits::default(),fixture.source.revision(),
        |manifest|fixture.trust.authorize(manifest),1<<20,&cancel)?;
    assert!(opening_reads>HEADER_BYTES);
    assert_eq!(canonical.put(ChunkKind::NATIVE,b"actual edited native payload")?,new);
    canonical.commit_checked(child,|manifest|fixture.trust.authorize(manifest),&cancel,|_|Ok(32<<20))?;drop(canonical);
    let opened=Reader::open(&fixture.path,ReadLimits::default(),|manifest|fixture.trust.authorize(manifest))?;
    assert!(!opened.is_private()?);assert_eq!(opened.revision(),revision);
    assert_eq!(opened.get(new)?.bytes,private.get(new)?.bytes);
    assert_eq!(opened.get(fixture.large)?.bytes,private.get(fixture.large)?.bytes);Ok(())
}

#[test]
fn private_write_cleanup_and_read_denial_cannot_modify_the_prefix()->Result<()>{
    let fixture=fixture()?;let cancel=AtomicBool::new(false);let before=std::fs::read(&fixture.path)?;
    let mut staged=Writer::private_append(fixture.source.clone(),fixture.directory.path(),ReadLimits::default(),|manifest|fixture.trust.authorize(manifest),&cancel)?;
    {
        let mut bytes=staged.file.lock().map_err(|_|"test private bytes")?;
        bytes.seek(SeekFrom::Start(HEADER_BYTES))?;
        assert!(bytes.write_all(b"forbidden source mutation").is_err());
        assert!(bytes.set_len(HEADER_BYTES).is_err());
    }
    let new=staged.put(ChunkKind::NATIVE,b"unpublished change")?;
    assert!(staged.commit_checked(signed_child(&fixture,new)?,|manifest|fixture.trust.authorize(manifest),&cancel,
        |_|Err("E_RESOURCE_EXHAUSTED: deliberately denied future read grant".into())).is_err());
    staged.discard_staged()?;assert_eq!(staged.staged_bytes(),0);drop(staged);
    assert_eq!(std::fs::read(&fixture.path)?,before);
    let opened=Reader::open(&fixture.path,ReadLimits::default(),|manifest|fixture.trust.authorize(manifest))?;
    assert_eq!(opened.revision(),fixture.source.revision());Ok(())
}

#[test]
fn private_reopen_cannot_bypass_its_metadata_grant_or_make_nested_views()->Result<()>{
    let fixture=fixture()?;let cancel=AtomicBool::new(false);
    let mut staged=Writer::private_append(fixture.source.clone(),fixture.directory.path(),ReadLimits::default(),|manifest|fixture.trust.authorize(manifest),&cancel)?;
    let new=staged.put(ChunkKind::NATIVE,b"bounded candidate")?;
    staged.commit(signed_child(&fixture,new)?,|manifest|fixture.trust.authorize(manifest),&cancel)?;
    assert!(staged.into_private_reader(|manifest|fixture.trust.authorize(manifest),HEADER_BYTES,&cancel).is_err());
    let mut staged=Writer::private_append(fixture.source.clone(),fixture.directory.path(),ReadLimits::default(),|manifest|fixture.trust.authorize(manifest),&cancel)?;
    let new=staged.put(ChunkKind::NATIVE,b"bounded candidate")?;
    staged.commit(signed_child(&fixture,new)?,|manifest|fixture.trust.authorize(manifest),&cancel)?;
    let private=Arc::new(staged.into_private_reader(|manifest|fixture.trust.authorize(manifest),1<<20,&cancel)?);
    assert!(Writer::private_append(private,fixture.directory.path(),ReadLimits::default(),|manifest|fixture.trust.authorize(manifest),&cancel).is_err());
    Ok(())
}
