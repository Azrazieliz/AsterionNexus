//! Owner memory commits reuse the ordinary neutral Writer, signed manifest,
//! common head-vector publication and retained Reader. They cannot replace an
//! operative mechanism or classify a new learned capability as accepted.
use super::*;
use std::cell::RefCell;

impl NativeSession{
    pub(super) fn publish_experience<F>(&mut self,q:&Value,root:&Value,b:&mut Budget<'_>,prepare:F)->Result<Value>
    where F:FnOnce(&mut Writer,&mut Budget<'_>)->Result<(Value,BTreeMap<String,Value>,Value)>{
        let memory=b.limits.memory_bytes;
        let result=self.publish_experience_inner(q,root,b,prepare);
        b.limits.memory_bytes=memory;result
    }
    fn publish_experience_inner<F>(&mut self,q:&Value,root:&Value,b:&mut Budget<'_>,prepare:F)->Result<Value>
    where F:FnOnce(&mut Writer,&mut Budget<'_>)->Result<(Value,BTreeMap<String,Value>,Value)>{
        let expected=operative::field(q,"expected")?.to_owned();let namespace=self.source.reader.manifest().manifest.namespace;
        if expected!=self.source.revision(){return Err("E_CONFLICT: owned memory baseline moved".into());}
        let cancel=b.cancellation();let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual experience profile")?.object;
        if root["id"]!=profile.to_string(){return Err("E_IDENTITY: owned memory root".into());}
        if let Some(publication)=&self.publication{
            if operative::transactions::Journal::open_readonly(&publication.journal)?.current_bounded(b)?!=publication.vector{
                return Err("E_CONFLICT: common publication vector moved before memory capture".into());
            }
        }
        let held=crate::native_program::value_bytes(root,b.limits.memory_bytes,0)?;
        let _root=self.reserve_external(held)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(held).map(|memory|memory.min(self.available_memory().unwrap_or(0)))
            .filter(|memory|*memory>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: owned memory root and writer")?;
        let limits=edit::read_limits(b.limits.memory_bytes/2)?;
        let storage_revision=if self.publication.is_some(){Some(memory::open_reader(&self.path,None,false,&self.trust,0,b)?.revision())}else{None};
        let writer_ceiling=(limits.directory_entries as u64).checked_mul(512).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: experience writer metadata")?;
        let writer_memory=self.reserve_external(writer_ceiling)?;
        let mut writer=crate::native_open::append(&self.path,limits,storage_revision.unwrap_or(expected.parse()?),
            storage_revision.map(|_|expected.parse()).transpose()?,&self.trust,b)?;
        writer.inherit_semantic_admission(&self.source.reader)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(writer_ceiling).filter(|bytes|*bytes>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: experience writer and record transformation")?;
        let(next,mut records,receipt)=prepare(&mut writer,b)?;
        if receipt["unchanged"]==true{
            if next!=*root||!records.is_empty(){return Err("E_INTEGRITY: idempotent memory capture changed records".into());}
            let result=json!({"status":"already-remembered","namespace":namespace.to_string(),"revision":expected,"published":false,"experience":receipt,"budget":b.receipt()});
            b.output(&result)?;return Ok(result);
        }
        // Learning facts, classifications, parameters and code are separate
        // candidate operations. This narrow commit only adds operational memory.
        let protection_memory=self.reserve_external(held.checked_mul(2).ok_or("E_LIMIT: protected experience record comparison")?)?;
        b.charge(held.div_ceil(8)+1,0)?;
        let mut protected_before=root.clone();let mut protected_after=next.clone();
        for value in [&mut protected_before,&mut protected_after]{
            let data=value["payload"]["data"].as_object_mut().ok_or("E_TYPE: owning profile data")?;
            data.remove("experienceJournal");data.remove("experiencePolicy");
        }
        if protected_before!=protected_after||records.contains_key(&profile.to_string()){
            return Err("E_PERMISSION: memory capture cannot change operative content or owner identity".into());
        }
        drop(protected_before);drop(protected_after);drop(protection_memory);
        let memory=records.values().try_fold(crate::native_program::value_bytes(&next,b.limits.memory_bytes,0)?,|sum,record|->Result<u64>{
            sum.checked_add(crate::native_program::value_bytes(record,b.limits.memory_bytes,0)?+512).filter(|n|*n<=b.limits.memory_bytes/3)
                .ok_or_else(||"E_RESOURCE_EXHAUSTED: remembered record retention".into())})?;
        let _records=self.reserve_external(memory)?;b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(memory).ok_or("E_RESOURCE_EXHAUSTED: experience encoding scratch")?;
        records.insert(profile.to_string(),next);
        let mut manifest=self.source.reader.manifest().manifest.clone();manifest.parents=vec![expected.parse()?];manifest.validation_receipts.clear();
        let mut store=crate::canonical_series::Store{writer:&mut writer,budget:RefCell::new(b)};
        let mut objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
        let prior=objects.get(&store,&profile.key())?.ok_or("E_INTEGRITY: experience original profile root")?;
        let mut writes=BTreeSet::new();let mut replacements=BTreeMap::new();
        for(id,record)in &records{
            store.budget.borrow().check()?;let identity:SemanticId=id.parse()?;
            if identity.namespace!=namespace||record["id"]!=*id||record["kind"]!="Object"||
                (identity!=profile&&record["type"]!="evolution:experience"){
                return Err("E_PERMISSION: experience publication contains an unrelated native record".into());
            }
            for(table,root)in &manifest.semantic_roots{
                if table!="objects"&&(MerkleMap{root:Some(*root)}).get(&store,&identity.key())?.is_some(){return Err("E_IDENTITY: memory record collides with another foundation".into());}
            }
            let old=objects.get(&store,&identity.key())?;
            if identity!=profile&&old.is_some(){return Err("E_IDENTITY: an operational episode is immutable".into());}
            let bytes=crate::native_program::value_bytes(record,store.budget.borrow().limits.memory_bytes,0)?;
            if bytes.checked_mul(4).is_none_or(|n|n>store.budget.borrow().limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: episode canonical encoding scratch".into());}
            store.budget.borrow_mut().charge(bytes.div_ceil(16)+1,0)?;
            let encoded=cbor::encode(&native_value(record)?,Default::default())?;let hash=store.put(ChunkKind::OBJECT,&encoded)?;
            if let Some(previous)=old{replacements.insert(previous,ChunkRef{digest:hash,kind:ChunkKind::OBJECT,raw_bytes:encoded.len()as u64});}
            objects=objects.insert(&mut store,&identity.key(),hash)?;writes.insert(id.clone());
        }
        manifest.semantic_roots.insert("objects".into(),objects.root.ok_or("E_INTEGRITY: owned memory object map")?);
        crate::canonical_catalog::refresh_changed_closures(&mut store,&mut manifest,&replacements,prior)?;drop(store);
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: retained file-owner signing capability")?;
        let epoch=self.source.reader.manifest().signatures.iter().map(|signature|signature.scope.epoch).max().unwrap_or(0);
        let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,epoch),key,b)?;
        crate::native_storage::authorize(&signed,&self.trust,b)?;
        let revision=signed.manifest.digest()?;
        let admission=json!({"protocol":"asterion.experience-admission/1","baseline":expected,"candidate":revision.to_string(),"writes":writes,
            "operativeContentUnchanged":true,"learnedCompetencePromoted":false,"sealedTruthConsumed":false,"experience":receipt});
        let joint=self.publication.as_ref().filter(|publication|publication.coherence.is_some()).map(|publication|{
            let common=publication.coherence.as_ref().unwrap_or(&Value::Null);
            json!({"status":"awaiting-joint-publication","namespace":namespace.to_string(),"revision":expected,"candidateRevision":revision.to_string(),"published":false,
                "experience":receipt,"memoryAdmission":admission,"proposalFragment":{"parent":publication.vector,"heads":{(namespace.to_string()):revision.to_string()},
                    "writes":{(namespace.to_string()):writes},"retention_roots":signed.manifest.required_roots(true).iter().map(ToString::to_string).collect::<Vec<_>>(),
                    "coordinator":common["coordinator"],"baselineCommonDecision":common["commonDecisionDigest"],"baselineHeads":common["heads"],
                    "participant":publication.participant,"memoryAdmission":admission}})
        });
        b.charge(writer.directory_resident_bytes()?.checked_mul(4).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: memory locator publication work")?,0)?;
        let checking_memory=b.limits.memory_bytes;
        crate::native_storage::commit(&mut writer,signed,&self.trust,b,checking_memory,u64::MAX)?;
        drop(writer);drop(writer_memory);
        if let Some(result)=joint{b.output(&result)?;return Ok(result);}
        if let Some(publication)=&mut self.publication{
            let mut files=self.dependency_paths.clone();files.insert(namespace.to_string(),self.path.clone());
            publication.vector=crate::native_transactions::publish_local_bounded(&operative::transactions::Journal::open(&publication.journal)?,
                &publication.participant,publication.vector.clone(),&namespace.to_string(),&revision.to_string(),files,self.trust.as_ref().clone(),key,writes,b)?;
        }
        self.pinned_sources.insert((namespace.to_string(),expected.clone()),self.source.reader.clone());
        let opened=match memory::open_reader(&self.path,Some(&revision.to_string()),false,&self.trust,0,b){
            Ok(reader)=>reader,Err(error)=>return Ok(json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,
                "experience":receipt,"memoryAdmission":admission,"sessionState":"reopen-required","inspectionError":error.to_string()})),
        };
        opened.inherit_semantic_admission(&self.source.reader)?;
        if opened.resident_bytes()?.checked_add(self.resident_bytes()?).and_then(|n|n.checked_add(self.external_memory.load(Ordering::Acquire))).is_none_or(|n|n>self.host_limits.memory_bytes){
            return Ok(json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,"experience":receipt,
                "memoryAdmission":admission,"sessionState":"reopen-required"}));
        }
        self.source=PackageSnapshot::new(Arc::new(opened));self.scene_cache=Default::default();self.media_cache=Default::default();self.view_state["selected"]=Value::Null;
        self.resolved.clear();self.staged.clear();self.continuations.lock().map_err(|_|"E_INTERNAL: experience continuation invalidation")?.clear();
        // This narrow publisher proved that only memory/policy changed and
        // pinned the previous immutable Reader. Keep already authorized
        // historical result views usable. New receiver calls still require
        // exact current revision/clip keys; general operative edits retain
        // their ordinary handle invalidation and revalidation behavior.
        let result=json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,"experience":receipt,
            "memoryAdmission":admission,"budget":b.receipt()});b.output(&result)?;Ok(result)
    }
}
