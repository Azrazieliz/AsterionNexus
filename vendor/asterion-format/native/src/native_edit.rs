//! Private, byte-backed reconciliation of an owner-authorized canonical edit.
//! The candidate's own new program is exercised before its revision is made
//! current. These local coherence observations never certify learned quality.
use super::*;
use std::cell::RefCell;

struct MeteredWriter<'a,'b,'c>{writer:&'a mut Writer,budget:RefCell<&'b mut Budget<'c>>,memory:u64}
impl ChunkRead for MeteredWriter<'_,'_,'_>{
    fn get(&self,hash:Digest)->Result<neutral::Chunk>{
        let reference=self.writer.reference(hash)?;let mut budget=self.budget.borrow_mut();
        budget.charge(reference.raw_bytes.div_ceil(64)+1,self.writer.read_reservation(hash)?)?;
        self.writer.get_bounded(hash,self.memory,budget.cancellation())
    }
    fn get_bounded(&self,hash:Digest,memory:u64,cancel:&AtomicBool)->Result<neutral::Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: staged content read".into());}
        let reference=self.writer.reference(hash)?;let mut budget=self.budget.borrow_mut();
        budget.charge(reference.raw_bytes.div_ceil(64)+1,self.writer.read_reservation(hash)?)?;
        self.writer.get_bounded(hash,self.memory.min(memory),budget.cancellation())
    }
}
impl ChunkWrite for MeteredWriter<'_,'_,'_>{
    fn put(&mut self,kind:ChunkKind,bytes:&[u8])->Result<Digest>{
        if bytes.len()as u64>self.memory/2{return Err("E_RESOURCE_EXHAUSTED: staged native chunk encoding".into());}
        crate::native_storage::put(self.writer,kind,bytes,self.budget.get_mut())
    }
}

pub(super) fn read_limits(memory:u64)->Result<ReadLimits>{
    crate::native_storage::limits(memory)
}

fn stage_free_memory(available:u64,held:&[u64])->Result<u64>{
    let held=held.iter().try_fold(0u64,|sum,bytes|sum.checked_add(*bytes).ok_or("E_LIMIT: staged live workspace"))?;
    available.checked_sub(held).filter(|bytes|*bytes>=65536)
        .ok_or_else(||"E_RESOURCE_EXHAUSTED: simultaneous staged validation state".into())
}

fn staged_digest(domain:&str,value:&Value,budget:&mut Budget<'_>)->Result<String>{
    let extent=crate::native_program::value_bytes(value,budget.limits.memory_bytes,0)?;
    budget.charge(extent.div_ceil(16)+1,0)?;
    let (normalized,encoded)=crate::native_program::canonical_extent(value,budget.limits.memory_bytes,0)?;
    if normalized.checked_mul(2).and_then(|bytes|bytes.checked_add(8192)).is_none_or(|bytes|bytes>budget.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: staged canonical digest workspace".into());
    }
    // The canonical projection is streamed twice, once for its extent and
    // once to the hasher. Pay for both before inspecting any bytes.
    budget.charge(encoded.checked_mul(2).ok_or("E_LIMIT: staged canonical digest work")?,0)?;
    operative::digest(domain,value)
}

/// A normalization for comparing actual native records, independent of the
/// viewer's map/array presentation. No runtime view or cached output is an
/// authoritative record merely because it was visible in the edit context.
fn records_digest(snapshot:&Value,transients:&BTreeMap<String,Value>,budget:&mut Budget<'_>)->Result<String>{
    use sha2::Digest as _;let mut digest=sha2::Sha256::new();digest.update(b"ASTERION/staged-semantic-records/1\0");
    for table in ["objects","assertions","relations","mechanisms"]{
        let rows:Box<dyn Iterator<Item=&Value>+'_>=match &snapshot[table]{Value::Object(rows)=>Box::new(rows.values()),Value::Array(rows)=>Box::new(rows.iter()),_=>return Err("E_TYPE: actual staged semantic tables".into())};
        let mut records=BTreeMap::new();
        for record in rows{
            budget.charge(1,0)?;
            let id=operative::field(record,"id")?;
            if transients.contains_key(id){continue;}
            if (records.len()as u64+1).checked_mul(512).is_none_or(|bytes|bytes>budget.limits.memory_bytes/8){return Err("E_RESOURCE_EXHAUSTED: staged semantic comparison index".into());}
            if records.insert(id,record).is_some(){return Err("E_IDENTITY: duplicate staged semantic record".into());}
        }
        digest.update((table.len()as u64).to_le_bytes());digest.update(table.as_bytes());digest.update((records.len()as u64).to_le_bytes());
        for(id,record)in records{
            let hash=budget.with_memory_cap(budget.limits.memory_bytes-budget.limits.memory_bytes/8,|budget|
                staged_digest("staged-semantic-record",record,budget))?;
            digest.update((id.len()as u64).to_le_bytes());digest.update(id.as_bytes());digest.update(hash.as_bytes());
        }
    }
    Ok(format!("{:x}",digest.finalize()))
}

impl NativeSession{
    /// Common deterministic writer for private validation and authoritative
    /// publication. Both callers reserve the resident snapshot(s) and writer
    /// before entering this method; all nested decoders/signing share the free
    /// budget. Both paths must produce the identical signed revision.
    pub(super) fn write_snapshot(&self,writer:&mut Writer,snapshot:&Value,expected:&str,budget:&mut Budget<'_>)->Result<(SignedManifest,BTreeSet<String>)>{
        use sha2::Digest as _;
        crate::native_construct::deny_clinical_publication(&self.source.reader.manifest().manifest)?;
        if expected!=self.source.revision()||snapshot["namespace"]!=self.source.namespace(){return Err("E_STALE: snapshot publication parent or owner".into());}
        if self.source.reader.manifest().manifest.profile==Some(Profile::Knowledge(7)){
            let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
            let root=self.source.record("objects",&profile.to_string(),budget)?.ok_or("E_INCOMPLETE: actual K07 profile")?;
            crate::canonical_catalog::require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
        }
        writer.inherit_semantic_admission(&self.source.reader)?;
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: host signing capability unavailable")?;
        let memory=budget.limits.memory_bytes;
        if memory<1<<20{return Err("E_RESOURCE_EXHAUSTED: staged writer transformation workspace".into());}
        self.write_saved_e03_media(writer,snapshot,budget)?;
        let cancel=budget.cancellation();
        let mut store=MeteredWriter{writer,budget:RefCell::new(budget),memory:memory/2};
        if let Some(chunks)=snapshot.get("chunks"){
            let mut seen=BTreeSet::new();
            for descriptor in chunks.as_array().ok_or("E_TYPE: reconciled actual chunks")?{
                store.budget.borrow().check()?;
                if descriptor["kind"].as_u64()!=Some(u64::from(ChunkKind::NATIVE.0)){return Err("E_PERMISSION: reconciliation may materialize native bytes only".into());}
                let values=descriptor["bytes"].get("nativeBytes").unwrap_or(&descriptor["bytes"]).as_array().ok_or("E_TYPE: actual reconciled byte payload")?;
                let extent=values.len()as u64;
                if extent.checked_mul(3).is_none_or(|bytes|bytes>memory/2){return Err("E_RESOURCE_EXHAUSTED: reconciliation bytes and encoding scratch".into());}
                store.budget.borrow_mut().charge(extent.div_ceil(16)+1,0)?;
                let mut bytes=Vec::new();bytes.try_reserve_exact(values.len())?;
                for block in values.chunks(65536){store.budget.borrow().check()?;for value in block{bytes.push(u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?);}}
                let raw=format!("{:x}",sha2::Sha256::digest(&bytes));let hash=Digest::from_str(operative::field(descriptor,"chunk")?)?;
                if descriptor["sha256"]!=raw||Digest::chunk(ChunkKind::NATIVE,&bytes)!=hash||descriptor.get("size").is_some_and(|size|size.as_u64()!=Some(extent)){
                    return Err("E_INTEGRITY: reconciled byte identity or extent".into());
                }
                if seen.insert(hash)&&store.put(ChunkKind::NATIVE,&bytes)?!=hash{return Err("E_INTEGRITY: staged native content digest".into());}
            }
        }
        let mut manifest=self.source.reader.manifest().manifest.clone();manifest.parents=vec![Digest::from_str(expected)?];
        // Historical receipts stay in the immutable parent. A changed head
        // cannot inherit an old current-validity claim without impact checks.
        manifest.validation_receipts.clear();
        let mut writes=BTreeSet::new();
        for table in ["objects","assertions","relations","mechanisms"]{
            let mut map=MerkleMap{root:manifest.semantic_roots.get(table).copied()};
            let values:Box<dyn Iterator<Item=&Value>+'_>=match &snapshot[table]{
                Value::Object(rows)=>Box::new(rows.values()),Value::Array(rows)=>Box::new(rows.iter()),
                _=>return Err("E_TYPE: complete staged semantic table views".into())
            };
            for record in values{
                store.budget.borrow_mut().charge(1,0)?;
                let id=SemanticId::from_str(operative::field(record,"id")?)?;
                if id.namespace!=manifest.namespace{return Err("E_PERMISSION: foreign canonical record".into());}
                if self.generated.contains_key(&id.to_string()){continue;}
                if record["kind"]!=match table{"objects"=>"Object","assertions"=>"Assertion","relations"=>"Relation",_=>"Mechanism"}||
                    record["authority"]!=self.source.namespace()||record["type"].as_str().is_none_or(str::is_empty)||record.get("payload").is_none(){
                    return Err("E_AUTHORITY: staged native foundation kind, owner, type or payload".into());
                }
                for(other,root)in &manifest.semantic_roots{
                    if other!=table&&(MerkleMap{root:Some(*root)}).get(&store,&id.key())?.is_some(){return Err("E_IDENTITY: a canonical ID cannot change foundation kind".into());}
                }
                let old=map.get(&store,&id.key())?;
                let native=match old{Some(hash)=>{let chunk=store.get(hash)?;
                    let decoded=cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/4)?)?;
                    if table=="objects"{
                        let prior=projection(&decoded)?;
                        if manifest.profile==Some(Profile::Knowledge(7)){
                            crate::canonical_series::protect_generic_change(Some(&prior),record)?;
                            self.verify_canonical_character_change(Some(&prior),record,store.budget.get_mut())?;
                        }
                        super::protect_operational_memory(Some(&prior),record)?;
                    }
                    merge_native(&decoded,record)?},None=>{
                    if table=="objects"{
                        if manifest.profile==Some(Profile::Knowledge(7)){
                            crate::canonical_series::protect_generic_change(None,record)?;
                            self.verify_canonical_character_change(None,record,store.budget.get_mut())?;
                        }
                        super::protect_operational_memory(None,record)?;
                    }
                    native_value(record)?
                }};
                if cbor::value_bytes(&native,memory/4)?>memory/4{return Err("E_RESOURCE_EXHAUSTED: staged native record tree".into());}
                let codec=cbor::Limits{bytes:usize::try_from(memory/8)?.min(64<<20),items:usize::try_from(memory/256)?.min(1_000_000),depth:128};
                let bytes=cbor::encode(&native,codec)?;let hash=store.put(kind(table)?,&bytes)?;
                if old!=Some(hash){writes.insert(id.to_string());}
                map=map.insert(&mut store,&id.key(),hash)?;
            }
            if let Some(root)=map.root{manifest.semantic_roots.insert(table.into(),root);}
        }
        if writes.is_empty(){return Err("E_TYPE: canonical patch has no changed semantic records".into());}
        crate::canonical_catalog::synchronize_candidate_indexes(&mut store,&self.source.reader.manifest().manifest,&mut manifest,&mut writes,memory)?;
        crate::native_construct::refresh_closures(&mut store,&mut manifest,cancel)?;
        let epoch=self.source.reader.manifest().signatures.iter().map(|proof|proof.scope.epoch).max().unwrap_or(0);
        let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(self.source.reader.manifest().manifest.namespace,epoch),key,store.budget.get_mut())?;
        crate::native_storage::authorize(&signed,&self.trust,store.budget.get_mut())?;Ok((signed,writes))
    }

    pub(super) fn validate_staged_behavior(&self,before:&Value,candidate:&Value,affected:&BTreeSet<String>,required:&BTreeSet<String>,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if !self.edit||self.signing.is_none(){return Err("E_PERMISSION: private canonical candidate capability".into());}
        if !required.is_empty()&&!self.compute{return Err("E_PERMISSION: actual staged program validation requires the host's execution grant".into());}
        let extent=crate::native_program::value_bytes(candidate,budget.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(before,budget.limits.memory_bytes,0)?)
            .filter(|bytes|*bytes<=budget.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: retained before/candidate staging context")?;
        let _context_reservation=self.reserve_external(extent)?;
        let available=self.available_memory()?;
        let memory=budget.limits.memory_bytes.checked_sub(extent).map(|free|free.min(available))
            .filter(|bytes|*bytes>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: actual candidate staging reservation")?;
        let limits=read_limits(memory/2)?;let parent=self.path.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let copied_metadata=self.source.reader.resident_bytes()?;
        let writer_ceiling=(limits.directory_entries as u64).checked_mul(256).and_then(|bytes|bytes.checked_add(copied_metadata)).ok_or("E_LIMIT: private writer metadata ceiling")?;
        let writer_reservation=self.reserve_external(writer_ceiling)?;
        let writer_free=memory.checked_sub(writer_ceiling).filter(|bytes|*bytes>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: private writer and closure-check workspace")?;
        let (reader,revision,writes)=budget.with_memory_cap(writer_free,|budget|{
            let mut writer=crate::native_open::private(self.source.reader.clone(),parent,limits,&self.trust,budget)?;
            let(signed,writes)=self.write_snapshot(&mut writer,candidate,self.source.revision(),budget)?;
            let revision=crate::native_storage::revision(&signed.manifest,budget)?;
            let metadata=writer.directory_resident_bytes()?;
            budget.charge(metadata.checked_mul(4).and_then(|work|work.checked_add(65536)).ok_or("E_LIMIT: private locator publication work")?,0)?;
            crate::native_storage::commit_in_workspace(&mut writer,signed,&self.trust,budget,writer_free,u64::MAX)?;
            Ok((crate::native_open::read_private(writer,&self.trust,budget)?,revision,writes))
        })?;
        drop(writer_reservation);
        let resident=reader.resident_bytes()?;
        let read_scope_memory=memory.checked_sub(resident).ok_or("E_RESOURCE_EXHAUSTED: private staged read scope")?;
        // A standalone native patch has no journal participant to perform
        // all-version admission. Inspect the signed private reader both at
        // stage time and on the mandatory re-stage immediately before publish.
        if self.publication.is_none(){
            budget.with_memory_cap(read_scope_memory,|budget|
                crate::native_transactions::verify_theme_publication(&reader,budget))?;
        }
        let scope=budget.with_memory_cap(read_scope_memory,|budget|self.staged_read_scope(&reader,budget,read_scope_memory))?;
        let scope_bytes=scope.as_ref().map(|value|value.resident_bytes()).unwrap_or(0);
        let private_retention=resident.checked_add(scope_bytes).ok_or("E_LIMIT: private validation retention")?;
        let _private_memory=self.reserve_external(private_retention)?;
        let actual=Arc::new(reader);let pinned=PackageSnapshot::new(actual.clone());
        let mut router=self.router(cancel.clone());router.root=self.source.namespace().into();router.root_revision=revision.to_string();
        router.staged_reads=scope.clone();
        router.sources.insert((router.root.clone(),router.root_revision.clone()),actual);
        // Candidate checks cannot consume transient producer outputs or stale
        // session frontiers as if they were part of the candidate's closure.
        router.transients.clear();router.continuations=Arc::new(Mutex::new(BTreeMap::new()));
        let execution_memory=memory.checked_sub(private_retention).filter(|bytes|*bytes>1<<20).ok_or("E_RESOURCE_EXHAUSTED: staged reader, read scope and execution memory")?;
        let snapshot=budget.with_memory_cap(execution_memory,|budget|self.snapshot_source_bounded(&pinned,None,budget))?;
        let snapshot_bytes=crate::native_program::value_bytes(&snapshot,execution_memory,0)?;
        let structural_memory=execution_memory.checked_sub(snapshot_bytes).filter(|bytes|*bytes>=65536)
            .ok_or("E_RESOURCE_EXHAUSTED: private profile state and structural validation")?;
        let admission=budget.with_memory_cap(structural_memory,|budget|
            crate::derivatives::validate_bounded(&snapshot,&json!({"method":"derivativeValidate"}),budget))?;
        if admission["state"]!="structurally-admissible"{return Err(format!("E_PENDING: actual staged derivative profile is incomplete: {admission}").into());}
        drop(snapshot);
        let admission_bytes=crate::native_program::value_bytes(&admission,execution_memory,0)?;
        let _admission_memory=self.reserve_external(admission_bytes)?;
        let remaining=stage_free_memory(execution_memory,&[admission_bytes])?.min(self.available_memory()?);
        let mut invocation_limits=budget.limits.clone();invocation_limits.work=invocation_limits.work.saturating_sub(budget.work);
        invocation_limits.read_bytes=invocation_limits.read_bytes.saturating_sub(budget.read_bytes);invocation_limits.memory_bytes=remaining;
        router.restrict(invocation_limits);
        if let Some(reads)=budget.read_meter(){router.reads=reads;}
        let expected_records=budget.with_memory_cap(remaining,|budget|records_digest(candidate,&self.generated,budget))?;
        let labels=affected.iter().try_fold(0u64,|sum,id|sum.checked_add(id.len()as u64+128).ok_or("E_LIMIT: staged affected IDs"))?;
        let input_bound=extent.checked_add(labels).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: staged invocation input")?;
        let mut observations=Vec::new();let mut proofs_memory=0u64;let mut proof_reservations=Vec::new();
        for operation in required{
            budget.check()?;
            let phase=stage_free_memory(remaining,&[proofs_memory])?.min(self.available_memory()?);
            stage_free_memory(phase,&[input_bound])?;
            let input_memory=self.reserve_external(input_bound)?;
            budget.charge(input_bound.div_ceil(16)+1,0)?;
            let mut inputs=json!({"before":before,"candidate":candidate,"affected":affected});
            inputs["candidate"]["revision"]=json!(revision.to_string());
            let remaining_work=budget.limits.work.saturating_sub(budget.work);
            // The router counts the input copy against this phase ceiling.
            // The host reservation accounts its lifetime across live owners.
            let invocation=router.invoke_metered_work(pinned.namespace(),pinned.revision(),operation,&inputs,None,cancel.clone(),remaining_work,phase,budget)?;
            drop(inputs);drop(input_memory);
            let invocation_bytes=crate::native_program::value_bytes(&invocation,phase,0)?;
            let invocation_memory=self.reserve_external(invocation_bytes)?;
            let proof_workspace=stage_free_memory(phase,&[invocation_bytes])?.min(self.available_memory()?);
            let receipt=&invocation["receipt"];
            let result=&invocation["result"];
            if result["complete"]!=true||result["valid"]!=true{return Err(format!("E_PENDING: changed native program failed its staged coherence operation {operation}").into());}
            let digest=budget.with_memory_cap(proof_workspace,|budget|{
                if let Some(reconciled)=result.get("candidate"){
                    if records_digest(reconciled,&self.generated,budget)?!=expected_records{return Err("E_PENDING: staged program proposed another canonical change; reconcile and validate that actual candidate before activation".into());}
                }
                staged_digest("staged-coherence-result",result,budget)
            })?;
            self.check_output_retention(&invocation["dependencies"],"local",&cancel)?;
            let receipt_bytes=crate::native_program::value_bytes(receipt,proof_workspace,0)?.checked_add(operation.len()as u64+4096).ok_or("E_LIMIT: staged proof record")?;
            stage_free_memory(proof_workspace,&[receipt_bytes])?;
            proof_reservations.push(self.reserve_external(receipt_bytes)?);
            proofs_memory=proofs_memory.checked_add(receipt_bytes).ok_or("E_LIMIT: staged proof population")?;
            observations.push(json!({"operation":operation,"mechanism":invocation["mechanism"],"receipt":receipt,
                "resultDigest":digest,"complete":true,"valid":true}));
            drop(invocation);drop(invocation_memory);
        }
        // The private suffix disappears after every borrowed Reader has been
        // released. Publication independently reconstructs and checks this
        // exact revision; a temporary byte view never grants file authority.
        let response_memory=stage_free_memory(remaining,&[proofs_memory])?.min(self.available_memory()?);
        let read_scope=budget.with_memory_cap(response_memory,|budget|scope.as_ref().map(|scope|scope.witness(budget)).transpose())?;
        let mut result=json!({"protocol":"asterion.staged-coherence/1","namespace":pinned.namespace(),"baseline":self.source.revision(),"candidate":revision.to_string(),
            "recordsDigest":expected_records,"writes":writes,"storage":"private-native-append-view",
            "localCoherence":true,"empiricalReleaseVerified":false,"independentEvolutionRequiredForChangedCompetence":true});
        result["observations"]=Value::Array(observations);
        result["profileAdmission"]=admission;
        result["privateQueryScope"]=read_scope.unwrap_or(Value::Null);
        drop(router);drop(pinned);
        budget.with_memory_cap(response_memory,|budget|budget.output(&result))?;
        drop(proof_reservations);Ok(result)
    }
}


#[cfg(test)]
mod staged_work_area_fixtures{
    use super::*;
    #[test]fn another_independent_proof_cannot_reuse_live_assurance_memory(){
        assert_eq!(stage_free_memory(1<<20,&[128<<10,512<<10]).unwrap(),384<<10);
        assert!(stage_free_memory(1<<20,&[128<<10,512<<10,350<<10]).is_err());
        assert!(stage_free_memory(u64::MAX,&[u64::MAX,1]).is_err());
    }
}
