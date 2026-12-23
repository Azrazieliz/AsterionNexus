//! Exact path from a signed standalone learned publication to a new
//! owner-authorized atomic descendant of its active head. A rollback restores
//! retained operative roots; it never repoints to or rewrites historical bytes.
use super::*;

fn restore_manifest(mut historical:neutral::identity::RevisionManifest,current:Digest)->neutral::identity::RevisionManifest{
    historical.parents=vec![current];
    // Validation receipts for the old signed identity remain in history.
    // They are not represented as a new independently evaluated release.
    historical.validation_receipts.clear();
    historical
}

pub(super) fn restore(session:&mut NativeSession,work:&Work,configuration:&Value,state:&mut Value,q:&Value,
    key:&ed25519_dalek::SigningKey,b:&mut Budget<'_>)->Result<()> {
    if configuration["publicationRollbackAuthorized"]!=true||session.publication.is_some()||
        state["initialExperiment"].is_object()||state["owner"]!=session.source.namespace()||
        q.as_object().is_none_or(|fields|fields.keys().any(|name|!matches!(name.as_str(),
            "method"|"operation"|"cycle"|"expectedStateDigest"|"expectedRevision"|"budget"|"maximumReplyBytes"))){
        return Err("E_PERMISSION: a separate exact owner grant and standalone audited rollback scope are required".into());
    }
    let expected=operative::field(q,"expectedStateDigest")?;
    let previous=operative::field(q,"expectedRevision")?;
    Digest::from_str(expected)?;
    let replaced=Digest::from_str(previous)?;
    let recorded=state["phase"]=="rolled-back";
    let at=work.current_pin(b)?.ok_or("E_UNAVAILABLE: actual signed learning state")?;
    let matches_state=if recorded{state["rollback"]["expectedStateDigest"]==expected}else{at==expected};
    if !matches_state{return Err("E_CONFLICT: actual signed publication state moved before rollback".into());}
    if (!recorded&&state["phase"]!="published")||state["publication"]["published"]!=true||
        state["canonicalPublication"]!=true||state["publication"]["namespace"]!=state["owner"]||
        state["publication"]["revision"]!=previous||state["candidate"]["revision"]!=previous||
        state["review"]["review"]["body"]["decision"]["status"]!="eligible_for_authorized_atomic_promotion"{
        return Err("E_EVIDENCE: exact previously authorized learned publication is required".into());
    }
    let projection_fence=if projection_execution::transition_enabled(configuration)&&learned_projector::requires_d18(&state["plan"]){
        Some(projection_head::exclusive_transition(&session.path)?)
    }else{None};
    let baseline=operative::field(state,"baseline")?.to_owned();
    let historic=Digest::from_str(&baseline)?;
    if historic==replaced{return Err("E_INTEGRITY: duplicate historical and released learning identities".into());}
    let old=memory::open_reader(&session.path,Some(&baseline),false,&session.trust,0,b)?;
    if old.manifest().manifest.namespace.to_string()!=session.source.namespace()||old.revision()!=historic{
        return Err("E_INTEGRITY: exact historical operative revision is not retained by this owner".into());
    }
    let old_memory=old.resident_bytes()?;
    let _old=session.reserve_external(old_memory)?;
    let old_chunk=old.manifest().chunk_digest()?.to_string();
    let former=memory::open_reader(&session.path,Some(previous),false,&session.trust,old_memory,b)?;
    let former_memory=former.resident_bytes()?;
    let _former=session.reserve_external(former_memory)?;
    if former.revision()!=replaced||former.manifest().chunk_digest()?.to_string()!=state["candidate"]["manifestChunk"]||
        !former.manifest().manifest.parents.contains(&historic)||
        former.manifest().manifest.namespace!=old.manifest().manifest.namespace||
        former.manifest().manifest.genesis!=old.manifest().manifest.genesis||
        former.manifest().manifest.profile!=old.manifest().manifest.profile{
        return Err("E_SCOPE: the guarded learning revision does not directly retain this owner's historical operative parent".into());
    }
    let projection_targets=if learned_projector::requires_d18(&state["plan"]){
        let prior=&old.manifest().manifest;let replaced=&former.manifest().manifest;
        if state["publication"]["projectionCacheTargetDelta"]!=task_cache::projection_target_delta(prior,replaced,b)?{
            return Err("E_INTEGRITY: D18 rollback publication projection targets differ from its reopened signed predecessor and release".into());
        }
        let targets=task_cache::projection_target_delta(replaced,prior,b)?;
        if recorded&&state["rollback"]["projectionCacheTargetDelta"]!=targets{
            return Err("E_INTEGRITY: D18 recorded rollback projection targets differ from its reopened signed sources".into());
        }
        Some(targets)
    }else{None};
    let required=old.manifest().manifest.required_roots(true);
    let caps=neutral::closure::Limits{
        bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),
        memory_bytes:b.limits.memory_bytes.checked_sub(old_memory).and_then(|n|n.checked_sub(former_memory))
            .ok_or("E_RESOURCE_EXHAUSTED: actual rollback history and closure")?,
        include_replay:true,..Default::default()
    };
    crate::native_storage::plan(&old,&required,caps,b)?;
    let manifest=restore_manifest(old.manifest().manifest.clone(),replaced);
    let revision=manifest.digest()?;
    let revision_text=revision.to_string();
    let epoch=former.manifest().signatures.iter().map(|signature|signature.scope.epoch).max().unwrap_or(0);
    drop(former);drop(_former);drop(old);drop(_old);
    let active=memory::open_reader(&session.path,None,false,&session.trust,0,b)?;
    if active.revision()!=replaced&&active.revision()!=revision{
        return Err("E_CONFLICT: current active head changed outside the exact guarded rollback".into());
    }
    if session.source.revision()!=previous&&session.source.revision()!=revision_text{
        return Err("E_STALE: open the exact active candidate or recovered rollback revision".into());
    }
    let recovered=active.revision()==revision;
    if recovered&&active.manifest().manifest!=manifest{
        return Err("E_INTEGRITY: recovered active rollback differs from the original guarded source".into());
    }
    if recorded{
        if !recovered||state["rollback"]["revision"]!=revision_text||session.source.revision()!=revision_text{
            return Err("E_STALE: recorded rollback is no longer the active exact revision".into());
        }
        return Ok(());
    }
    drop(active);
    if !recovered{
        let limits=edit::read_limits(b.limits.memory_bytes/2)?;
        let ceiling=(limits.directory_entries as u64).checked_mul(512).and_then(|n|n.checked_add(65536))
            .ok_or("E_LIMIT: guarded rollback writer metadata")?;
        let available=b.limits.memory_bytes.checked_sub(ceiling).filter(|n|*n>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: guarded rollback writer and native closure")?;
        let _writer=session.reserve_external(ceiling)?;
        // Native append must still see the guarded current physical head
        // after taking its exclusive file authority.
        let mut writer=crate::native_open::append(&session.path,limits,replaced,None,&session.trust,b)?;
        let signed=crate::native_storage::sign(manifest,neutral::identity::AuthorityScope::publication(
            session.source.reader.manifest().manifest.namespace,epoch),key,b)?;
        crate::native_storage::authorize(&signed,&session.trust,b)?;
        b.charge(writer.directory_resident_bytes()?.checked_mul(4).and_then(|n|n.checked_add(65536))
            .ok_or("E_LIMIT: guarded rollback locator work")?,0)?;
        crate::native_storage::commit_in_workspace(&mut writer,signed,&session.trust,b,available,u64::MAX)?;
    }
    let cache_transition=if let Some(fence)=&projection_fence{
        let targets=projection_targets.as_ref().ok_or("E_INTEGRITY: actual D18 rollback changed target roster")?;
        Some(projection_execution::transition(session,fence,"rollback",previous,&revision_text,targets,b)?)
    }else{None};
    // The durable file head was verified or moved above. Do not serve the
    // replaced operative context if the live owner's view cannot be rebound.
    let active_owner=session.source.namespace().to_owned();
    let rebound=(||->Result<()>{
        let reader=memory::open_reader(&session.path,Some(&revision_text),false,&session.trust,0,b)?;
        if reader.revision()!=revision||reader.resident_bytes()?.checked_add(session.resident_bytes()?)
            .and_then(|bytes|bytes.checked_add(session.external_memory.load(Ordering::Acquire)))
            .is_none_or(|bytes|bytes>session.host_limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact restored learning session".into());
        }
        session.continuations.lock().map_err(|_|"E_INTERNAL: rollback continuation invalidation")?.clear();
        session.leases.lock().map_err(|_|"E_INTERNAL: rollback handle invalidation")?.invalidate_handles()?;
        if session.source.revision()==previous{
            session.pinned_sources.insert((active_owner,previous.to_owned()),session.source.reader.clone());
        }
        session.source=PackageSnapshot::new(Arc::new(reader));
        session.resolved.clear();
        session.staged.clear();
        session.candidate_preview=None;
        session.view_state["selected"]=Value::Null;
        session.scene_cache=Default::default();
        session.media_cache.get_mut().retain_reopenable_static_only();
        Ok(())
    })();
    let session_state=if rebound.is_ok(){"ready"}else{
        session.compute=false;session.edit=false;"reopen-required"
    };
    state["phase"]=json!("rolled-back");
    state["rollback"]=json!({"state":"committed","published":true,"baseline":baseline,"baselineManifestChunk":old_chunk,
        "replacedRevision":previous,"revision":revision_text,"expectedStateDigest":expected,
        "historicalReplayPinsRetained":true,"restoredExactOperativeRoots":true,
        "recoveredAfterPublication":recovered,"sessionState":session_state});
    if let Some(targets)=projection_targets{state["rollback"]["projectionCacheTargetDelta"]=targets;}
    if let Some(observation)=cache_transition{state["rollback"]["projectionCacheTransition"]=observation;}
    state["pending"]=Value::Null;
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn rollback_names_new_parent_and_retains_historical_operative_roots(){
        let namespace=neutral::identity::NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x44,0x55,0x66,0x77,0x88]);
        let genesis=Digest::from_str(&"1".repeat(64)).unwrap();
        let body=Digest::from_str(&"2".repeat(64)).unwrap();
        let measured=Digest::from_str(&"3".repeat(64)).unwrap();
        let replaced=Digest::from_str(&"4".repeat(64)).unwrap();
        let mut old=neutral::identity::RevisionManifest::new(namespace,genesis,None).unwrap();
        old.semantic_roots.insert("objects".to_owned(),body);
        old.owned_roots.insert(body);
        old.evidence_roots.insert(measured);
        old.validation_receipts.insert(measured);
        let fresh=restore_manifest(old.clone(),replaced);
        assert_eq!(fresh.parents,vec![replaced]);
        assert_eq!(fresh.semantic_roots,old.semantic_roots);
        assert_eq!(fresh.owned_roots,old.owned_roots);
        assert_eq!(fresh.evidence_roots,old.evidence_roots);
        assert!(fresh.validation_receipts.is_empty());
        assert_ne!(fresh.digest().unwrap(),old.digest().unwrap());
    }
}
