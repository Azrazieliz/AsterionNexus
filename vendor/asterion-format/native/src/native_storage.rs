//! One caller-owned meter through native staged reads, writes and publication.
//! All cryptography, dependency traversal and output reservations precede the
//! work they admit. Retained prefixes are not charged as newly written bytes.
use crate::{neutral::{self,Chunk,ChunkKind,ChunkRead,ChunkWrite,container::{Reader,Writer,ReadLimits,Commit,Codec,StorageGrant,RECORD_BYTES,TRAILER_BYTES},
    identity::{Digest,SignedManifest,TrustedKeys}},operative::Budget,Result};
use std::{cell::RefCell,sync::atomic::{AtomicBool,Ordering}};

pub(crate) fn limits(memory:u64)->Result<ReadLimits>{
    if memory<1<<20{return Err("E_RESOURCE_EXHAUSTED: bounded native source memory".into());}
    let mut limits=ReadLimits::default();limits.live_decode_bytes=limits.live_decode_bytes.min(memory/2);
    limits.raw_record_bytes=limits.raw_record_bytes.min(memory/8);limits.stored_record_bytes=limits.stored_record_bytes.min(memory/8);
    limits.directory_bytes=limits.directory_bytes.min(memory/8);limits.directory_entries=limits.directory_entries.min(usize::try_from(memory/1024)?);Ok(limits)
}
pub(crate) fn retain(budget:&mut Budget<'_>,bytes:u64)->Result<()>{
    let used=budget.output_bytes.checked_add(bytes).filter(|n|*n<=budget.limits.output_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: retained native storage bytes")?;
    budget.charge(bytes.div_ceil(16)+1,0)?;budget.output_bytes=used;Ok(())
}
pub(crate) fn put(writer:&mut Writer,kind:ChunkKind,bytes:&[u8],budget:&mut Budget<'_>)->Result<Digest>{
    put_in_extent(writer,kind,bytes,budget,u64::MAX,false)
}
/// Actual acquired native numerical payloads use the already supported
/// lossless container codec where compression pays off. No tensor quantization.
pub(crate) fn put_acquired(writer:&mut Writer,kind:ChunkKind,bytes:&[u8],budget:&mut Budget<'_>)->Result<Digest>{
    put_in_extent(writer,kind,bytes,budget,u64::MAX,true)
}
fn put_in_extent(writer:&mut Writer,kind:ChunkKind,bytes:&[u8],budget:&mut Budget<'_>,maximum:u64,adaptive:bool)->Result<Digest>{
    budget.check()?;
    let length=bytes.len()as u64;
    if length>budget.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: native record encoding workspace".into());}
    if kind==ChunkKind::LOCATOR{return Err("E_SCOPE: locator is private physical metadata".into());}
    let hash_work=length.div_ceil(16)+1;
    budget.charge(hash_work,0)?;let digest=Digest::chunk(kind,bytes);
    let cancel=budget.cancellation();
    let locator=writer.directory_resident_bytes()?;
    if let Ok(reference)=writer.reference(digest){
        budget.charge(1,0)?;writer.require_clean_stage()?;
        if reference.kind!=kind||reference.raw_bytes!=length{return Err("E_INTEGRITY: chunk collision".into());}
        let scratch=budget.limits.memory_bytes.checked_sub(locator).and_then(|n|n.checked_sub(length))
            .ok_or("E_RESOURCE_EXHAUSTED: native locator, selected input and stored duplicate workspace")?;
        let cell=RefCell::new(budget);
        let retained=writer.get_metered(digest,scratch/2,cancel,&|work,physical|cell.borrow_mut().charge(work,physical))?;
        if retained.bytes!=bytes{return Err("E_INTEGRITY: digest collision".into());}
        return Ok(digest);
    }
    if locator.checked_add(256).is_none_or(|n|n>budget.limits.memory_bytes/4){
        return Err("E_RESOURCE_EXHAUSTED: native writer locator retention".into());
    }
    // A lower-bound check avoids creating a torn record for a grant known
    // not to fit. Actual submitted writes debit the budget only at I/O.
    let extent=length.checked_add(RECORD_BYTES).ok_or("E_LIMIT: native record extent")?;
    let compress_cost=length.checked_mul(3).ok_or("E_LIMIT: bounded compression work")?;
    let free_memory=budget.limits.memory_bytes.saturating_sub(locator).saturating_sub(length);
    let compress=adaptive&&kind==ChunkKind::NATIVE&&length>=16384&&
        free_memory>=length.saturating_mul(2).saturating_add(5<<20)&&
        budget.limits.work.saturating_sub(budget.work)>=compress_cost.saturating_add(hash_work*2);
    if !compress&&budget.output_bytes.checked_add(extent).is_none_or(|n|n>budget.limits.output_bytes){
        return Err("E_RESOURCE_EXHAUSTED: native record storage bytes".into());
    }
    budget.charge(hash_work.checked_mul(2).ok_or("E_LIMIT: native new record hash work")?,0)?;
    if compress{budget.charge(compress_cost,0)?;}
    // Preflight the full actual stored extent before a prefix can be
    // emitted, whether compression succeeded or the raw fallback is chosen.
    let remaining=budget.limits.output_bytes.saturating_sub(budget.output_bytes);
    let maximum=maximum.min(writer.physical_bytes().saturating_add(remaining));
    let cell=RefCell::new(budget);
    let debit=|_,bytes|retain(&mut cell.borrow_mut(),bytes);
    let grant=StorageGrant::new(maximum,cancel,&debit);
    let result=writer.put_chunk_metered(kind,bytes,if compress{Codec::AdaptiveZstd(1)}else{Codec::Raw},&grant)?;
    if result.digest!=digest{return Err("E_INTEGRITY: native record digest changed during write".into());}
    Ok(digest)
}
pub(crate) struct Store<'a,'b,'c>{pub writer:&'a mut Writer,pub budget:RefCell<&'b mut Budget<'c>>}
impl ChunkRead for Store<'_,'_,'_>{
    fn get(&self,digest:Digest)->Result<Chunk>{
        let cancel=self.budget.borrow().cancellation();self.get_bounded(digest,u64::MAX,cancel)
    }
    fn get_bounded(&self,digest:Digest,memory:u64,cancel:&AtomicBool)->Result<Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native staged read".into());}
        let available=memory.min(self.budget.borrow().limits.memory_bytes/8);
        self.writer.get_metered(digest,available,cancel,&|work,bytes|self.budget.borrow_mut().charge(work,bytes))
    }
}
impl ChunkWrite for Store<'_,'_,'_>{
    fn put(&mut self,kind:ChunkKind,bytes:&[u8])->Result<Digest>{put(self.writer,kind,bytes,self.budget.get_mut())}
}
pub(crate) fn plan(reader:&Reader,roots:&std::collections::BTreeSet<Digest>,policy:neutral::closure::Limits,budget:&mut Budget<'_>)->Result<neutral::closure::Materialization>{
    let cancel=budget.cancellation();let cell=RefCell::new(budget);
    let debit=|work,physical|cell.borrow_mut().charge(work,physical);
    let checked=reader.checked_metered(policy.memory_bytes,cancel,&debit);
    neutral::closure::plan_metered(&checked,roots,policy,cancel,&|work|cell.borrow_mut().charge(work,0))
}
pub(crate) fn commit(writer:&mut Writer,manifest:SignedManifest,trust:&TrustedKeys,budget:&mut Budget<'_>,memory:u64,maximum:u64)->Result<Commit>{
    let scratch=memory.min(budget.limits.memory_bytes).checked_sub(writer.directory_resident_bytes()?)
        .filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: publication retained locator and scratch")?;
    commit_in_workspace(writer,manifest,trust,budget,scratch,maximum)
}
/// The caller has already accounted the existing writer locator. The supplied
/// workspace covers additional simultaneous manifests, traversal and codecs.
pub(crate) fn commit_in_workspace(writer:&mut Writer,manifest:SignedManifest,trust:&TrustedKeys,budget:&mut Budget<'_>,memory:u64,maximum:u64)->Result<Commit>{
    let memory=memory.min(budget.limits.memory_bytes);let cancel=budget.cancellation();
    budget.charge(1,0)?;writer.require_clean_stage()?;
    let before=writer.physical_bytes();
    if before.checked_add(TRAILER_BYTES).is_none_or(|end|end>maximum)||
        budget.output_bytes.checked_add(TRAILER_BYTES).is_none_or(|bytes|bytes>budget.limits.output_bytes){
        return Err("E_RESOURCE_EXHAUSTED: minimum native publication footer extent".into());
    }
    let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    // Keep the existing conservative normalization preflight. The container
    // also accounts for the simultaneous old/new manifests, locator, closure
    // and codecs. No speculative encoded storage or success-only refund.
    let manifest_memory=manifest.workspace_bytes(memory/16,&work)?;
    if manifest_memory.checked_mul(8).is_none_or(|n|n>memory/2){
        return Err("E_RESOURCE_EXHAUSTED: publication canonical working set".into());
    }
    let debit=|_,bytes|retain(&mut cell.borrow_mut(),bytes);
    let grant=StorageGrant::new(maximum,cancel,&debit);
    writer.commit_metered_with_storage(manifest,memory,|signed|trust.authorize_metered(signed,&work),cancel,|reference,physical|{
        cell.borrow_mut().charge(reference.raw_bytes.div_ceil(16)+1,physical)?;Ok(memory/2)
    },&work,&grant)
}

fn manifest_bound(memory:u64)->Result<u64>{
    let maximum=memory/16;
    if maximum<8192{return Err("E_RESOURCE_EXHAUSTED: native manifest and canonical verification workspace".into());}
    Ok(maximum)
}
pub(crate) fn sign(manifest:neutral::identity::RevisionManifest,scope:neutral::identity::AuthorityScope,key:&ed25519_dalek::SigningKey,budget:&mut Budget<'_>)->Result<SignedManifest>{
    let maximum=manifest_bound(budget.limits.memory_bytes)?;
    let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    let extent=manifest.workspace_bytes(maximum,&work)
        .map_err(|error|format!("{error} (revision signing workspace)"))?;
    let scope_extent=crate::neutral::cbor::value_bytes(&scope.applicability,maximum)?
        .checked_add(scope.purpose.len()as u64+8192).and_then(|n|n.checked_add((scope.propositions.len()as u64).checked_mul(256)?))
        .ok_or("E_LIMIT: signature scope workspace")?;
    if extent.checked_add(scope_extent).is_none_or(|bytes|bytes>maximum){return Err("E_RESOURCE_EXHAUSTED: concurrent revision and signature scope".into());}
    SignedManifest::sign_metered(manifest,scope,key,&work)
}
pub(crate) fn authorize(manifest:&SignedManifest,trust:&TrustedKeys,budget:&mut Budget<'_>)->Result<()>{
    let maximum=manifest_bound(budget.limits.memory_bytes)?;
    let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    manifest.workspace_bytes(maximum,&work)?;
    trust.authorize_metered(manifest,&work)
}
pub(crate) fn revision(manifest:&neutral::identity::RevisionManifest,budget:&mut Budget<'_>)->Result<Digest>{
    let maximum=manifest_bound(budget.limits.memory_bytes)?;
    let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    manifest.workspace_bytes(maximum,&work)?;manifest.digest_metered(&work)
}
pub(crate) fn manifest_chunk(manifest:&SignedManifest,budget:&mut Budget<'_>)->Result<Digest>{
    let memory=budget.limits.memory_bytes;let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    manifest.workspace_bytes(memory/16,&work)?;manifest.chunk_digest_metered(&work)
}
pub(crate) fn genesis(namespace:neutral::identity::NamespaceId,owner:&str,key:&ed25519_dalek::SigningKey,budget:&mut Budget<'_>)->Result<Vec<u8>>{
    let cell=RefCell::new(budget);let work=|units|cell.borrow_mut().charge(units,0);
    neutral::identity::Genesis::bind_metered(namespace,owner,key,&work)?.bytes_metered(&work)
}
/// Copy the actual declared replay/operative closure into a portable file.
/// Discovery, payload copies, the new physical locator and re-verification all
/// spend the same grant. A denied operation cannot expose a partial target.
fn materialization_root_workspace(manifest:&neutral::identity::RevisionManifest)->Result<u64>{
    let entries=[manifest.owned_roots.len(),manifest.evidence_roots.len(),manifest.validation_receipts.len(),
        manifest.semantic_roots.len(),manifest.dependencies.len(),manifest.exports.len().checked_mul(2).ok_or("E_LIMIT: materialization export roots")?];
    entries.into_iter().try_fold(3u64,|sum,n|sum.checked_add(n as u64).ok_or("E_LIMIT: materialization retained roots"))?
        .checked_mul(256).and_then(|n|n.checked_add(8192)).ok_or_else(||"E_LIMIT: materialization root workspace".into())
}
pub(crate) fn materialize(source:&Reader,path:&std::path::Path,trust:&TrustedKeys,budget:&mut Budget<'_>,maximum:u64)->Result<Commit>{
    let saved=budget.limits.memory_bytes;
    let result=(||{
        budget.limits.memory_bytes=saved.checked_sub(source.resident_bytes()?).filter(|n|*n>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: materialization source retention")?;
        if path.exists(){return Err("E_CONFLICT: materialization target exists".into());}
        let memory=budget.limits.memory_bytes;let limits=limits(memory)?;
        authorize(source.manifest(),trust,budget)?;
        let roots_memory=materialization_root_workspace(&source.manifest().manifest)?;
        let planning=memory.checked_sub(roots_memory).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: materialization root inventory")?;
        budget.charge(roots_memory.div_ceil(16)+1,0)?;
        let plan=budget.with_memory_cap(planning,|budget|{
            // The closure is a logical decoded-byte inventory. Its size
            // is not the physical package extent: a compressed numerical
            // edition may legitimately fit the latter with a larger raw
            // closure. Actual read/work meters and physical writes remain
            // separately enforced.
            let logical=maximum.max(budget.limits.work.saturating_sub(budget.work)/32);
            let policy=neutral::closure::Limits{chunks:limits.directory_entries,bytes:logical,include_replay:true,memory_bytes:planning/2,..Default::default()};
            let roots=source.manifest().manifest.required_roots(true);
            plan(source,&roots,policy,budget)
        })?;
        let retained=(plan.chunks.len()as u64).checked_add(plan.roots.len()as u64).and_then(|n|n.checked_mul(384))
            .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained materialization plan")?;
        budget.limits.memory_bytes=memory.checked_sub(retained).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: materialization plan and copy")?;
        let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(std::path::Path::new("."));
        let temporary=tempfile::tempdir_in(parent)?;let actual=temporary.path().join("portable.asterion");
        let cancel=budget.cancellation();
        let mut writer={
            let cell=RefCell::new(&mut *budget);
            let debit=|_,bytes|retain(&mut cell.borrow_mut(),bytes);
            Writer::create_metered(&actual,limits,&StorageGrant::new(maximum,cancel,&debit))?
        };
        for(digest,reference)in &plan.chunks{
            budget.branch()?;
            if source.reference(*digest)?!=*reference{return Err("E_INTEGRITY: materialization closure locator differs from its typed reference".into());}
            let copy_memory=budget.limits.memory_bytes.checked_sub(writer.directory_resident_bytes()?)
                .filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: materialization locator and decoded input")?;
            let cancel=budget.cancellation();let cell=RefCell::new(&mut *budget);
            let chunk=source.get_metered(*digest,copy_memory/4,cancel,&|work,physical|cell.borrow_mut().charge(work,physical))?;
            drop(cell);
            if put_in_extent(&mut writer,chunk.kind,&chunk.bytes,budget,maximum,chunk.kind==ChunkKind::NATIVE)?!=*digest{
                return Err("E_INTEGRITY: portable materialization digest".into());
            }
        }
        drop(plan);budget.limits.memory_bytes=memory;
        let workspace=memory.checked_sub(writer.directory_resident_bytes()?).filter(|n|*n>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: materialization locator and publication workspace")?;
        {
            let maximum=manifest_bound(workspace)?;
            let cell=RefCell::new(&mut *budget);
            source.manifest().workspace_bytes(maximum,&|work|cell.borrow_mut().charge(work,0))?;
        }
        let committed=budget.with_memory_cap(workspace,|budget|commit_in_workspace(&mut writer,source.manifest().clone(),trust,budget,workspace,maximum))?;
        drop(writer);
        budget.check()?;std::fs::hard_link(&actual,path)?;crate::operative::durable::sync_directory(parent)?;Ok(committed)
    })();
    budget.limits.memory_bytes=saved;result
}

#[cfg(test)]
mod manifest_workspace_fixtures{
    use super::*;
    use crate::{neutral::{cbor::Value,identity::{AuthorityScope,NamespaceId,RevisionManifest}},
        operative::{Limits},};
    #[test]fn oversized_manifest_never_reaches_signing_under_small_shared_workspace(){
        let mut bytes=[17u8;16];bytes[6]=0x41;bytes[8]=0x81;
        let namespace=NamespaceId(bytes);
        let mut manifest=RevisionManifest::new(namespace,Digest::chunk(ChunkKind::AUTHORITY,b"fixture"),None).unwrap();
        manifest.discovery=Value::Bytes(vec![0;60<<10]);
        let key=ed25519_dalek::SigningKey::from_bytes(&[69;32]);
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits{memory_bytes:1<<20,..Limits::default()},&cancel);
        let error=sign(manifest,AuthorityScope::publication(namespace,0),&key,&mut budget).unwrap_err();
        assert!(error.to_string().contains("workspace"));
        assert!(budget.work < 6_400_000);
    }
    #[test]fn a_tight_exact_commit_extent_does_not_buy_a_speculative_locator(){
        use crate::neutral::identity::Genesis;
        use std::collections::BTreeSet;
        let mut bytes=[23u8;16];bytes[6]=0x41;bytes[8]=0x81;
        let namespace=NamespaceId(bytes);
        let key=ed25519_dalek::SigningKey::from_bytes(&[72;32]);
        let genesis=Genesis::bind(namespace,"fixture",&key).unwrap().bytes().unwrap();
        let genesis_digest=Digest::chunk(ChunkKind::AUTHORITY,&genesis);
        let manifest=RevisionManifest::new(namespace,genesis_digest,None).unwrap();
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key).unwrap();
        let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let directory=tempfile::tempdir().unwrap();let cancel=AtomicBool::new(false);
        let mut reference=Writer::create(directory.path().join("reference.asterion"),ReadLimits::default()).unwrap();
        assert_eq!(reference.put(ChunkKind::AUTHORITY,&genesis).unwrap(),genesis_digest);
        let pre=reference.physical_bytes();
        let exact=reference.commit(signed.clone(),|m|trust.authorize(m),&cancel).unwrap().committed_end;
        drop(reference);
        let mut target=Writer::create(directory.path().join("budgeted.asterion"),ReadLimits::default()).unwrap();
        assert_eq!(target.put(ChunkKind::AUTHORITY,&genesis).unwrap(),genesis_digest);
        assert_eq!(target.physical_bytes(),pre);
        let mut budget=Budget::new(Limits{work:1_000_000_000,memory_bytes:32<<20,output_bytes:exact-pre,..Limits::default()},&cancel);
        let result=commit(&mut target,signed,&trust,&mut budget,32<<20,exact).unwrap();
        assert_eq!(result.committed_end,exact);assert_eq!(budget.output_bytes,exact-pre);
    }

}
