//! Actual native byte observations for comparison with independent readers.
//! This is the existing host's read-only verification path. It neither runs
//! Mechanisms nor grants empirical competence, training or release acceptance.
use super::*;
use crate::neutral::{closure,identity::{DependencyClass,Genesis,RevisionManifest}};
use std::cell::{Cell,RefCell};
use sha2::{Digest as HashDigest,Sha256};

fn included(class:DependencyClass,replay:bool,optional:bool)->bool{
    matches!(class,DependencyClass::Operative|DependencyClass::Evidence)||class==DependencyClass::Replay&&replay||class==DependencyClass::Optional&&optional
}
fn pin_count(manifest:&RevisionManifest,replay:bool,optional:bool)->usize{
    manifest.dependencies.iter().filter(|pin|included(pin.class,replay,optional)).count()
}
fn validate_pins(manifest:&RevisionManifest,store:&impl ChunkRead,budget:&RefCell<&mut Budget<'_>>,maximum:u64,
    pins:&mut BTreeMap<Digest,(NamespaceId,Digest)>,replay:bool,optional:bool,cancel:&AtomicBool)->Result<()>{
    for pin in &manifest.dependencies{
        if !included(pin.class,replay,optional){continue;}
        budget.borrow().check()?;
        if let Some(previous)=pins.get(&pin.manifest_chunk){
            if previous!=&(pin.namespace,pin.revision){return Err("E_INTEGRITY: conflicting exact foreign manifest pin".into());}continue;
        }
        let metadata=(pins.len()as u64+1).checked_mul(512).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: pin observation metadata")?;
        let remaining=maximum.checked_sub(metadata).ok_or("E_RESOURCE_EXHAUSTED: exact foreign pin observation")?;
        let chunk=store.get_bounded(pin.manifest_chunk,remaining/3,cancel)?;
        if chunk.kind!=ChunkKind::MANIFEST{return Err("E_INTEGRITY: pinned manifest has another chunk kind".into());}
        let charge=|work|budget.borrow_mut().charge(work,0);
        let observed=SignedManifest::from_bytes_metered(&chunk.bytes,remaining/3,&charge)?;
        if observed.manifest.namespace!=pin.namespace||observed.manifest.digest_metered(&charge)?!=pin.revision{return Err("E_INTEGRITY: exact dependency namespace/revision differs from actual bytes".into());}
        let genesis=store.get_bounded(observed.manifest.genesis,remaining/3,cancel)?;
        if genesis.kind!=ChunkKind::AUTHORITY||genesis.bytes.len()>16<<10||Genesis::from_bytes_metered(&genesis.bytes,&charge)?.namespace!=pin.namespace{
            return Err("E_INTEGRITY: dependency namespace genesis differs from actual bytes".into());
        }
        pins.insert(pin.manifest_chunk,(pin.namespace,pin.revision));
    }Ok(())
}

impl NativeSession{
    pub(super) fn observe_neutral(&self,q:&Value,budget:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        if self.output_only{return Err("E_PERMISSION: retained output does not grant source-container inspection".into());}
        if self.foreign_request(q){return Err("E_SCOPE: independent container observation requires its own pinned host session".into());}
        let replay=q["history"]==true;let optional=q["includeOptional"]==true;
        let reader=&self.source.reader;let manifest=&reader.manifest().manifest;
        let roots_bound=manifest.owned_roots.len().checked_add(manifest.semantic_roots.len()).and_then(|n|n.checked_add(manifest.evidence_roots.len()))
            .and_then(|n|n.checked_add(manifest.validation_receipts.len())).and_then(|n|n.checked_add(manifest.exports.len().checked_mul(2)?))
            .and_then(|n|n.checked_add(manifest.dependencies.len())).and_then(|n|n.checked_add(3)).ok_or("E_LIMIT: observation roots")?;
        let root_memory=(roots_bound as u64).checked_mul(512).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: observation root memory")?;
        let maximum=budget.limits.memory_bytes.min(self.available_memory()?).checked_sub(root_memory).filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: independent native root observations")?;
        budget.charge(roots_bound as u64+1,0)?;
        let mut roots=manifest.required_roots(replay);
        if optional{roots.extend(manifest.dependencies.iter().map(|pin|pin.manifest_chunk));}
        // Permit the bounded attempt to resolve one missing required edge
        // after every materialized locator member has been visited. Otherwise
        // a real one-chunk omission can masquerade as a resource-limit fault.
        let closure_inventory=reader.inventory().len().saturating_add(1);
        let max_chunks=usize::try_from(q["maximumChunks"].as_u64().unwrap_or(closure_inventory as u64))?.min(closure_inventory);
        let policy=closure::Limits{chunks:max_chunks,bytes:q["maximumClosureBytes"].as_u64().unwrap_or(budget.limits.read_bytes),
            depth:usize::try_from(q["maximumClosureDepth"].as_u64().unwrap_or(1024))?.min(1024),
            include_replay:replay,include_optional:optional,memory_bytes:maximum};
        let shared=RefCell::new(budget);let read_memory=Cell::new(maximum);
        let checked=reader.checked(|reference|{
            // Read/hash admission is separate from metered canonical parsing
            // and the exact signature count in the materialization traversal.
            let work=reference.raw_bytes.checked_mul(if reference.kind==ChunkKind::NATIVE{1}else{8})
                .and_then(|work|work.checked_add(64)).ok_or("E_LIMIT: actual observation work")?;
            let physical=reader.inventory().get(&reference.digest).ok_or("E_UNAVAILABLE: observed native record")?.length;
            let mut grant=shared.borrow_mut();grant.charge(work,reference.raw_bytes.max(physical))?;Ok(grant.limits.memory_bytes.min(read_memory.get()))
        },cancel);
        let plan=closure::plan_metered(&checked,&roots,policy,cancel,&|work|shared.borrow_mut().charge(work,0))?;
        let plan_memory=(plan.chunks.len()as u64).checked_add(plan.roots.len()as u64).and_then(|n|n.checked_mul(256)).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: retained closure observation")?;
        let working=maximum.checked_sub(plan_memory).filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: closure observation and native checks")?;
        read_memory.set(working);
        let mut hasher=Sha256::new();hasher.update(b"ASTERION/independent-closure/v1\0");
        for(digest,reference)in &plan.chunks{
            shared.borrow_mut().charge(2,0)?;hasher.update(digest.0);hasher.update(reference.kind.0.to_le_bytes());hasher.update(reference.raw_bytes.to_le_bytes());
        }
        let closure_digest=format!("{:x}",hasher.finalize());let mut pins=BTreeMap::new();
        if (pin_count(manifest,replay,optional)as u64).checked_mul(512).is_none_or(|bytes|bytes>working/4){return Err("E_RESOURCE_EXHAUSTED: exact foreign pin metadata".into());}
        validate_pins(manifest,&checked,&shared,working,&mut pins,replay,optional,cancel)?;
        for(digest,reference)in &plan.chunks{
            if reference.kind!=ChunkKind::MANIFEST{continue;}
            let chunk=checked.get_bounded(*digest,working/4,cancel)?;
            let observed=SignedManifest::from_bytes_metered(&chunk.bytes,working/4,&|work|shared.borrow_mut().charge(work,0))?;
            let genesis=checked.get_bounded(observed.manifest.genesis,working/4,cancel)?;
            if genesis.kind!=ChunkKind::AUTHORITY||genesis.bytes.len()>16<<10||Genesis::from_bytes_metered(&genesis.bytes,&|work|shared.borrow_mut().charge(work,0))?.namespace!=observed.manifest.namespace{
                return Err("E_INTEGRITY: reachable manifest namespace genesis differs from actual bytes".into());
            }
            drop(genesis);
            validate_pins(&observed.manifest,&checked,&shared,working/2,&mut pins,replay,optional,cancel)?;
        }
        let mut tables=serde_json::Map::new();
        if q["semanticTables"]==true{
            let index_memory=working.checked_sub((pins.len()as u64).checked_mul(512).ok_or("E_LIMIT: retained pin metadata")?).filter(|bytes|*bytes>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: native semantic observation memory")?;
            read_memory.set(index_memory/4);
            for(role,root)in &manifest.semantic_roots{
                let expected=match role.as_str(){"objects"=>Some(ChunkKind::OBJECT),"assertions"=>Some(ChunkKind::ASSERTION),"relations"=>Some(ChunkKind::RELATION),"mechanisms"=>Some(ChunkKind::MECHANISM),_=>None};
                let map=MerkleMap{root:Some(*root)};
                let validation=map.verify_keys(&checked,max_chunks,usize::try_from(index_memory/4)?,cancel,&|key|{
                    if expected.is_some(){
                        if key.len()!=32{return Err("E_INTEGRITY: semantic index key extent".into());}
                        let id=SemanticId{namespace:NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};id.validate()?;
                        if id.namespace!=manifest.namespace{return Err("E_INTEGRITY: semantic key namespace".into());}
                    }Ok(())
                })?;
                if let Some(kind)=expected{
                    let mut cursor=None;let mut rows=0u64;
                    loop{
                        // Bounded pages retain only key/digest pairs. The
                        // complete AVL was independently admitted above.
                        let page=map.range(&checked,&[],None,cursor.as_ref(),64,max_chunks,cancel)?;
                        for(key,digest)in &page.entries{
                            let chunk=checked.get_bounded(*digest,index_memory/4,cancel)?;
                            if chunk.kind!=kind{return Err("E_INTEGRITY: semantic table record kind".into());}
                            let native=cbor::decode_bounded(&chunk.bytes,cbor::Limits::default(),usize::try_from(index_memory/4)?)?;
                            let cbor::Value::Map(fields)=&native else{return Err("E_TYPE: actual semantic record".into());};
                            let id=fields.iter().find_map(|(name,value)|matches!(name,cbor::Value::Text(name)if name=="id").then_some(value)).ok_or("E_INTEGRITY: actual semantic record ID")?;
                            let id=SemanticId::from_value(id)?;let mut encoded=[0u8;32];encoded[..16].copy_from_slice(&id.namespace.0);encoded[16..].copy_from_slice(&id.local);
                            if key.as_slice()!=encoded.as_slice(){return Err("E_INTEGRITY: actual semantic record identity differs from index key".into());}rows+=1;
                        }
                        cursor=page.next;if cursor.is_none(){break;}
                    }
                    if rows!=validation.entries{return Err("E_INTEGRITY: semantic table traversal count".into());}
                }
                let retained=(tables.len()as u64+1).checked_mul(4096).ok_or("E_LIMIT: table observation output")?;
                if retained>index_memory/4{return Err("E_RESOURCE_EXHAUSTED: table observation output memory".into());}
                tables.insert(role.clone(),json!({"root":root.to_string(),"entries":validation.entries,"height":validation.height,"nodesRead":validation.nodes_read,"complete":true}));
            }
        }
        // The manifest is retained natively in the pinned Reader. Its checked
        // signed chunk identity is derived from that exact selected revision,
        // including a retained logical revision without an old physical footer.
        let directory_memory=(reader.inventory().len()as u64).checked_mul(256).ok_or("E_LIMIT: reader locator extent")?;
        let signed_memory=reader.resident_bytes()?.checked_sub(directory_memory).and_then(|n|n.checked_mul(8)).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: signed observation serialization")?;
        let observation_memory=(pins.len()as u64).checked_mul(512).and_then(|n|n.checked_add((tables.len()as u64).checked_mul(4096)?)).ok_or("E_LIMIT: retained observation metadata")?;
        if signed_memory.checked_add(observation_memory).is_none_or(|bytes|bytes>working){return Err("E_RESOURCE_EXHAUSTED: actual signed manifest observation".into());}
        shared.borrow_mut().charge(reader.manifest().signatures.len()as u64*100_000,0)?;
        let signed=reader.manifest().bytes()?;let signed_digest=Digest::chunk(ChunkKind::MANIFEST,&signed);drop(signed);
        let recovery=reader.recovery();let commit=reader.commit();
        let report=json!({"implementation":"asterion.native-rust-reader/1","namespace":manifest.namespace.to_string(),"revision":reader.revision().to_string(),
            "signedManifestChunk":signed_digest.to_string(),"profile":manifest.profile.map(|profile|profile.to_string()),
            "authority":if reader.authority()==AuthorityState::Authorized{"authorized-for-observation"}else{"verified-origin-only"},
            "committedBytes":commit.committed_end,"physicalBytes":recovery.physical_bytes,"ignoredTailBytes":recovery.ignored_tail_bytes,
            "readBytes":shared.borrow().read_bytes,"recoveryScanBytes":recovery.scan_bytes,"rejectedFooters":recovery.rejected_footer_candidates,
            "retainedLogicalRevision":recovery.retained_logical_revision,"locatedChunks":reader.inventory().len(),"mechanismsExecuted":false,"domainCompetenceObserved":false});
        let closure=json!({"complete":true,"chunks":plan.chunks.len(),"rawBytes":plan.total_bytes,"closureDigest":closure_digest,
            "roots":plan.roots.iter().map(ToString::to_string).collect::<Vec<_>>(),"includeReplay":replay,"includeOptional":optional,"pinsChecked":pins.len(),
            "scope":"all and only reachable declared byte dependencies"});
        let mut result=json!({"complete":true,"revision":reader.revision().to_string(),"materializedChunks":plan.chunks.len(),"materializedBytes":plan.total_bytes,
            "report":report,"closure":closure,"semanticTables":tables,"effectObservation":"none; reader does not execute mechanisms"});
        shared.borrow_mut().output(&result)?;result["budget"]=shared.borrow().receipt();Ok(result)
    }
}
