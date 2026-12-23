//! Bounded private native input materialization shared by selected media and
//! initial owned acquisition. Every actual read/write uses the caller meter.
//! The caller retains the temporary directory and the exact returned Reader;
//! this helper supplies neither canonical publication nor corpus authority.
use super::*;
use std::cell::RefCell;

pub(super) fn retain_output(budget:&mut Budget<'_>,bytes:u64)->Result<()>{
    budget.check()?;
    let used=budget.output_bytes.checked_add(bytes).filter(|used|*used<=budget.limits.output_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: retained native input bytes")?;
    budget.charge(bytes.div_ceil(64)+1,0)?;budget.output_bytes=used;Ok(())
}

pub(super) struct InputWriter<'a,'b>{
    writer:Writer,path:PathBuf,budget:RefCell<&'a mut Budget<'b>>,memory:u64,entries:u64,initial_bytes:u64,maximum_file_bytes:u64,
}
impl<'a,'b> InputWriter<'a,'b>{
    pub(super) fn create(path:&Path,budget:&'a mut Budget<'b>,memory:u64)->Result<Self>{
        let memory=memory.min(budget.limits.memory_bytes);
        let limits=edit::read_limits(memory)?;
        retain_output(budget,neutral::container::HEADER_BYTES)?;
        Ok(Self{writer:Writer::create(path,limits)?,path:path.to_owned(),budget:RefCell::new(budget),memory,entries:0,
            initial_bytes:neutral::container::HEADER_BYTES,maximum_file_bytes:u64::MAX})
    }
    /// Append to an already metered private copy. The caller owns and retains
    /// the exact committed prefix; this method neither copies it nor charges
    /// its storage twice. Original manifests and historical bytes stay intact.
    pub(super) fn append(path:&Path,budget:&'a mut Budget<'b>,memory:u64,expected:Digest,trust:&TrustedKeys)->Result<Self>{
        let memory=memory.min(budget.limits.memory_bytes);let limits=edit::read_limits(memory)?;
        let writer=crate::native_open::append(path,limits,expected,None,trust,budget)?;
        let resident=writer.directory_resident_bytes()?;
        if resident>memory/4{return Err("E_RESOURCE_EXHAUSTED: retained candidate history locator".into());}
        let entries=resident.checked_sub(4096).ok_or("E_INVARIANT: writer directory accounting")?/256;
        let initial_bytes=std::fs::metadata(path)?.len();
        Ok(Self{writer,path:path.to_owned(),budget:RefCell::new(budget),memory,entries,initial_bytes,maximum_file_bytes:u64::MAX})
    }
    pub(super) fn limit_physical_bytes(mut self,maximum:u64)->Result<Self>{
        if self.initial_bytes.checked_add(self.writer.staged_bytes()).is_none_or(|bytes|bytes>maximum){
            return Err("E_RESOURCE_EXHAUSTED: retained native input prefix exceeds its physical file grant".into());
        }
        self.maximum_file_bytes=maximum;Ok(self)
    }
    pub(super) fn budget(&mut self)->&mut Budget<'b>{self.budget.get_mut()}
    pub(super) fn plan(&self,roots:&BTreeSet<Digest>,policy:neutral::closure::Limits,cancel:&AtomicBool)->Result<neutral::closure::Materialization>{
        neutral::closure::plan_metered(self,roots,policy,cancel,&|work|self.budget.borrow_mut().charge(work,0))
    }
    pub(super) fn finish(self,manifest:SignedManifest,trust:&TrustedKeys,cancel:&AtomicBool)->Result<Arc<Reader>>{
        let Self{mut writer,path,budget,memory,maximum_file_bytes,..}=self;let budget=budget.into_inner();
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native input publication".into());}
        crate::native_storage::commit(&mut writer,manifest,trust,budget,memory,maximum_file_bytes)?;
        let revision=crate::native_storage::revision(&writer.head().ok_or("E_INCOMPLETE: actual native input head")?.manifest,budget)?.to_string();
        drop(writer);
        let saved=budget.limits.memory_bytes;budget.limits.memory_bytes=saved.min(memory);
        let opened=memory::open_reader(&path,Some(&revision),false,trust,0,budget);
        budget.limits.memory_bytes=saved;Ok(Arc::new(opened?))
    }
}
impl ChunkRead for InputWriter<'_,'_>{
    fn get(&self,hash:Digest)->Result<neutral::Chunk>{
        let mut budget=self.budget.borrow_mut();let reference=self.writer.reference(hash)?;
        budget.charge(reference.raw_bytes.div_ceil(16)+1,self.writer.read_reservation(hash)?)?;
        self.writer.get_bounded(hash,self.memory/4,budget.cancellation())
    }
    fn get_bounded(&self,hash:Digest,memory:u64,cancel:&AtomicBool)->Result<neutral::Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native input staged read".into());}
        let mut budget=self.budget.borrow_mut();let reference=self.writer.reference(hash)?;
        budget.charge(reference.raw_bytes.div_ceil(16)+1,self.writer.read_reservation(hash)?)?;
        self.writer.get_bounded(hash,self.memory.min(memory)/4,budget.cancellation())
    }
}
impl ChunkWrite for InputWriter<'_,'_>{
    fn put(&mut self,kind:ChunkKind,bytes:&[u8])->Result<Digest>{
        let length=bytes.len()as u64;
        if length>self.memory/8{return Err("E_RESOURCE_EXHAUSTED: native input chunk workspace".into());}
        let budget=self.budget.get_mut();budget.charge(length.div_ceil(16)+1,0)?;
        let digest=Digest::chunk(kind,bytes);
        if let Ok(reference)=self.writer.reference(digest){
            // Writer verifies actual existing bytes before reuse. This read is
            // charged even though no second physical payload is retained.
            budget.charge(reference.raw_bytes.div_ceil(16)+1,self.writer.read_reservation(digest)?)?;
        }else{
            let entries=self.entries.checked_add(1).ok_or("E_LIMIT: input directory entries")?;
            if entries.checked_mul(512).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>self.memory/4){
                return Err("E_RESOURCE_EXHAUSTED: input locator retention".into());
            }
            let physical=length.checked_add(neutral::container::RECORD_BYTES).ok_or("E_LIMIT: input physical record")?;
            if self.initial_bytes.checked_add(self.writer.staged_bytes()).and_then(|bytes|bytes.checked_add(physical)).is_none_or(|bytes|bytes>self.maximum_file_bytes){
                return Err("E_RESOURCE_EXHAUSTED: native record would exceed the actual file's physical storage grant".into());
            }
            retain_output(budget,physical)?;
            self.entries=entries;
        }
        self.writer.put(kind,bytes)
    }
}

#[cfg(test)]
mod future_input_accounting{
    use super::*;
    use neutral::identity::{Genesis,RevisionManifest};

    fn limits()->Limits{Limits{work:200_000_000,read_bytes:32<<20,output_bytes:8<<20,memory_bytes:64<<20,depth:128,branches:100_000}}

    #[test]
    fn actual_private_bytes_and_duplicate_reuse_have_one_retained_storage_debit(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("input.asterion");
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(limits(),&cancel);
        let namespace=NamespaceId::mint().unwrap();let signing=ed25519_dalek::SigningKey::from_bytes(&[19;32]);
        let mut trust=TrustedKeys::default();trust.keys.entry(namespace).or_default().insert(signing.verifying_key().to_bytes());
        let mut writer=InputWriter::create(&path,&mut budget,32<<20).unwrap();
        let genesis=Genesis::bind(namespace,"authored resource-accounting counterexample",&signing).unwrap();
        let genesis=writer.put(ChunkKind::AUTHORITY,&genesis.bytes().unwrap()).unwrap();
        let bytes=b"actual retained neutral bytes";let first=writer.put(ChunkKind::NATIVE,bytes).unwrap();
        let before=writer.budget().output_bytes;
        assert_eq!(writer.put(ChunkKind::NATIVE,bytes).unwrap(),first);
        assert_eq!(writer.budget().output_bytes,before);
        assert!(writer.budget().read_bytes>=bytes.len()as u64);
        let mut manifest=RevisionManifest::new(namespace,genesis,None).unwrap();manifest.owned_roots.insert(first);
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&signing).unwrap();
        let reader=writer.finish(signed,&trust,&cancel).unwrap();
        assert_eq!(reader.get(first).unwrap().bytes,bytes);
        assert_eq!(budget.output_bytes,reader.commit().committed_end);
        assert_eq!(std::fs::metadata(path).unwrap().len(),budget.output_bytes);
        assert!(budget.read_bytes>bytes.len()as u64&&budget.work>0);
    }

    #[test]
    fn denied_initial_storage_grant_creates_no_physical_input(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("denied.asterion");
        let cancel=AtomicBool::new(false);let mut grant=limits();grant.output_bytes=neutral::container::HEADER_BYTES-1;
        let mut budget=Budget::new(grant,&cancel);
        assert!(InputWriter::create(&path,&mut budget,32<<20).is_err());assert!(!path.exists());
    }

    #[test]
    fn appended_private_candidate_keeps_the_actual_previous_revision_and_charges_only_its_suffix(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("history.asterion");
        let cancel=AtomicBool::new(false);let mut initial=Budget::new(limits(),&cancel);
        let namespace=NamespaceId::mint().unwrap();let signing=ed25519_dalek::SigningKey::from_bytes(&[29;32]);
        let mut trust=TrustedKeys::default();trust.keys.entry(namespace).or_default().insert(signing.verifying_key().to_bytes());
        let mut writer=InputWriter::create(&path,&mut initial,32<<20).unwrap();
        let genesis=Genesis::bind(namespace,"retained actual revision counterexample",&signing).unwrap();
        let genesis=writer.put(ChunkKind::AUTHORITY,&genesis.bytes().unwrap()).unwrap();
        let first=writer.put(ChunkKind::NATIVE,b"earlier independently owned native value").unwrap();
        let mut manifest=RevisionManifest::new(namespace,genesis,None).unwrap();manifest.owned_roots.insert(first);
        let reader=writer.finish(SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&signing).unwrap(),&trust,&cancel).unwrap();
        let prior=reader.revision();let prior_size=reader.commit().committed_end;let mut next=reader.manifest().manifest.clone();drop(reader);
        let mut later=Budget::new(limits(),&cancel);
        let mut writer=InputWriter::append(&path,&mut later,32<<20,prior,&trust).unwrap().limit_physical_bytes(8<<20).unwrap();
        let second=writer.put(ChunkKind::NATIVE,b"new independently owned native value").unwrap();next.parents=vec![prior];next.owned_roots.insert(second);
        let reader=writer.finish(SignedManifest::sign(next,AuthorityScope::publication(namespace,0),&signing).unwrap(),&trust,&cancel).unwrap();
        assert_eq!(later.output_bytes,reader.commit().committed_end-prior_size);
        assert_eq!(reader.get(first).unwrap().bytes,b"earlier independently owned native value");
        assert_eq!(reader.get(second).unwrap().bytes,b"new independently owned native value");
        let historical=Reader::open_revision(&path,ReadLimits::default(),prior,|signed|trust.authorize(signed)).unwrap();
        assert_eq!(historical.commit().committed_end,prior_size);assert_eq!(historical.revision(),prior);
        assert!(historical.get(second).is_err());
    }

    #[test]
    fn candidate_specific_storage_denial_precedes_the_next_physical_record(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("bounded.asterion");
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(limits(),&cancel);
        let mut writer=InputWriter::create(&path,&mut budget,32<<20).unwrap().limit_physical_bytes(neutral::container::HEADER_BYTES+neutral::container::RECORD_BYTES+3).unwrap();
        let before=std::fs::metadata(&path).unwrap().len();
        assert!(writer.put(ChunkKind::NATIVE,b"this actual chunk exceeds the file-specific grant").is_err());
        assert_eq!(std::fs::metadata(&path).unwrap().len(),before);
    }

    #[test]
    fn denied_commit_storage_leaves_no_readable_publication(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("incomplete.asterion");
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(limits(),&cancel);
        let namespace=NamespaceId::mint().unwrap();let signing=ed25519_dalek::SigningKey::from_bytes(&[23;32]);
        let mut trust=TrustedKeys::default();trust.keys.entry(namespace).or_default().insert(signing.verifying_key().to_bytes());
        let mut writer=InputWriter::create(&path,&mut budget,32<<20).unwrap();
        let genesis=Genesis::bind(namespace,"denied footer resource counterexample",&signing).unwrap();
        let genesis=writer.put(ChunkKind::AUTHORITY,&genesis.bytes().unwrap()).unwrap();
        let manifest=RevisionManifest::new(namespace,genesis,None).unwrap();
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&signing).unwrap();
        let spent=writer.budget().output_bytes;writer.budget().limits.output_bytes=spent+1;
        assert!(writer.finish(signed,&trust,&cancel).is_err());
        assert!(Reader::open(&path,ReadLimits::default(),|signed|trust.authorize(signed)).is_err());
    }
}
