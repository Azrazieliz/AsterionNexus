//! Read-only ordinary replay of the exact signed protected D18 release
//! and its later separately authorized atomic rollback. No publication here.
use super::*;

const CHECK:&str="native-d18-alternative-projector";

fn active(session:&NativeSession,owner:&str,revision:&str,b:&mut Budget<'_>)->Result<()>{
    if session.publication.is_some()||session.source.namespace()!=owner||session.source.revision()!=revision{
        return Err("E_STALE: D18 rollback replay requires the exact current standalone signed file".into());
    }
    let head=memory::open_reader(&session.path,None,false,&session.trust,0,b)?;
    if head.revision().to_string()!=revision||head.commit().manifest_digest!=session.source.reader.commit().manifest_digest{
        return Err("E_STALE: D18 active standalone file moved during independent replay".into());
    }
    Ok(())
}

pub(super) fn inspect(session:&NativeSession,work:&Work,configuration:&Value,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
    let id=operative::field(q,"cycle")?;let owner=session.source.namespace();
    let pin=work.current_pin(b)?.ok_or("E_UNAVAILABLE: actual signed D18 rollback state")?;
    if q["stateDigest"]!=pin{return Err("E_STALE: D18 exact signed rollback CURRENT required".into());}
    let state=work.load_pin(&pin,owner,&session.trust,b)?;
    let rollback=&state["rollback"];
    let revision=operative::field(rollback,"revision")?;
    let old=operative::field(&state,"baseline")?;
    let candidate=operative::field(&state["candidate"],"revision")?;
    if state["phase"]!="rolled-back"||rollback["state"]!="committed"||rollback["published"]!=true||
        rollback["baseline"]!=old||rollback["replacedRevision"]!=candidate||revision==old||revision==candidate||old==candidate||
        rollback["historicalReplayPinsRetained"]!=true||rollback["restoredExactOperativeRoots"]!=true{
        return Err("E_EVIDENCE: exact actual committed D18 active-head rollback and both historical pins required".into());
    }
    let bytes=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
    let _state=session.reserve_external(bytes)?;
    let history_memory=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: D18 signed rollback state and predecessor review")?;
    let former=b.with_memory_cap(history_memory,|b|
        work.load_pin(operative::field(rollback,"expectedStateDigest")?,owner,&session.trust,b))?;
    if former["phase"]!="published"||former["publication"]["published"]!=true||former["publication"]["revision"]!=candidate||
        former["baseline"]!=old||former["review"]!=state["review"]||former["planDigest"]!=state["planDigest"]{
        return Err("E_EVIDENCE: D18 prior signed state does not authenticate the accepted exact repaired release".into());
    }
    drop(former);
    let(plan,plan_digest,diagnostic_action)=session.cycle_plan(configuration,b)?;
    if plan_digest!=state["planDigest"]||plan!=state["plan"]||
        &state["diagnosticAction"]!=diagnostic_action.as_ref().unwrap_or(&Value::Null){
        return Err("E_STALE: D18 actual independent policy differs from the original release".into());
    }
    let _plan=session.reserve_external(crate::native_program::value_bytes(&plan,b.limits.memory_bytes,0)?)?;
    let promotion_targets=learned_projector::d18_candidate(session,configuration,&plan,&state,b)?
        .ok_or("E_EVIDENCE: exact learned D18 signed projection targets are required")?;
    let mut rollback_targets=promotion_targets.clone();
    for row in rollback_targets["targets"].as_array_mut().ok_or("E_INTEGRITY: exact native D18 target delta roster")?{
        b.branch()?;
        let old=row["oldKey"].take();let new=row["newKey"].take();row["oldKey"]=new;row["newKey"]=old;
    }
    if state["publication"]["projectionCacheTargetDelta"]!=promotion_targets||
        rollback["projectionCacheTargetDelta"]!=rollback_targets{
        return Err("E_INTEGRITY: independently reopened native projection target deltas differ from signed promotion and rollback state".into());
    }
    let mut cache_transitions=Value::Null;
    let promotion_cache=&state["publication"]["projectionCacheTransition"];
    let rollback_cache=&rollback["projectionCacheTransition"];
    if !promotion_cache.is_null()||!rollback_cache.is_null(){
        let manifest=&session.source.reader.manifest().manifest;
        let owner_file=projection_head::owner_file_key(&session.path,manifest.namespace,manifest.genesis,b)?;
        let mut observed=serde_json::Map::new();
        for (phase,from,to,receipt,delta) in [("promotion",old,candidate,promotion_cache,&promotion_targets),
            ("rollback",candidate,revision,rollback_cache,&rollback_targets)]{
            if receipt["scope"]!=json!({"ownerFileKey":owner_file,"namespace":owner,"fromRevision":from,"toRevision":to,"phase":phase}){
                return Err("E_INTEGRITY: exact native D18 cache transition does not belong to both actual owner heads".into());
            }
            let mut expected=BTreeSet::new();let mut successor=BTreeSet::new();
            for row in delta["targets"].as_array().ok_or("E_INTEGRITY: actual D18 cache transition target roster")?{
                b.branch()?;expected.insert(operative::field(row,"oldKey")?.to_owned());
                successor.insert(operative::field(row,"newKey")?.to_owned());
            }
            if receipt["targets"]!=json!(expected)||receipt["successorTargets"]!=json!(successor){
                return Err("E_INTEGRITY: cache transition inputs differ from actual affected signed export set".into());
            }
            if receipt["unaffected"]["kind"]=="live-affine"&&receipt["unaffected"]["ownerFileKey"]==owner_file{
                let target=operative::field(&receipt["unaffected"],"target")?;
                if expected.contains(target)||successor.contains(target){
                    return Err("E_INTEGRITY: replaced or successor projection is not an unrelated witness".into());
                }
            }
            observed.insert(phase.into(),projection_execution::reopen_transition(session,receipt,b)?);
        }
        cache_transitions=Value::Object(observed);
    }
    let batch=observation::batch(&plan,&state,b)?;
    if batch["exact_results"][CHECK]!=true{return Err("E_EVIDENCE: D18 release lacks actual protected fixed and adaptive branch observations".into());}
    let batch:operative::evolution::EvaluationBatch=serde_json::from_value(batch)?;
    let mut unsigned=serde_json::to_value(batch)?;
    unsigned.as_object_mut().ok_or("E_INTEGRITY: exact D18 protected evaluation batch")?.remove("signature");
    let digest=operative::digest("evaluation-batch",&unsigned)?;
    drop(unsigned);
    let review=session.cycle_authority(configuration,&plan,&state,"review",b,json!({}))?;
    let body=&review["review"]["body"];
    if review["reviewDigest"]!=state["review"]["reviewDigest"]||body["scope"]!=plan["scope"]||
        body["namespace"]!=owner||body["allocation"]!=id||body["baseline"]!=old||body["candidate"]!=candidate||
        body["batchDigest"]!=digest||body["decision"]["status"]!="eligible_for_authorized_atomic_promotion"{
        return Err("E_EVALUATION: D18 actual independent sealed admission does not authorize this exact repaired revision".into());
    }
    // The failed rounded normal-equation trial is separately allocated; do not
    // manufacture its failure from the now repaired candidate's good score.
    let adverse_id=operative::field(q,"adverseAllocation")?;
    let adverse_revision=operative::field(q,"adverseRevision")?;
    let adverse_digest=operative::field(q,"adverseReviewDigest")?;
    if adverse_id==id||adverse_revision==old||adverse_revision==candidate||adverse_revision==revision{
        return Err("E_EVIDENCE: D18 adverse candidate must be a distinct independently reviewed fork".into());
    }
    let adverse=session.cycle_authority(configuration,&plan,&state,"review",b,json!({"allocation":adverse_id}))?;
    let negative=&adverse["review"]["body"];
    if adverse["reviewDigest"]!=adverse_digest||negative["namespace"]!=owner||negative["baseline"]!=old||
        negative["candidate"]!=adverse_revision||negative["allocation"]!=adverse_id||
        negative["decision"]["status"]!="retain_previous_revision"||
        negative["decision"]["failures"].as_array().is_none_or(|rows|!rows.iter().any(|row|
            row==&json!({"exact":"D18/near-singular-position-fidelity","reason":"failed_or_unverified"}))){
        return Err("E_EVALUATION: D18 actual independent signed review did not refuse this exact adverse revision".into());
    }
    active(session,owner,revision,b)?;
    let cases=plan["sealed"]["cases"].as_array().ok_or("E_EVIDENCE: D18 frozen protected plan cases absent")?;
    let mut replays=serde_json::Map::new();
    for kind in ["near-singular","guarded-well-conditioned"]{
        let case=cases.iter().find(|case|case["d18ProjectorCase"]==kind).ok_or("E_EVIDENCE: exact frozen D18 replay case absent")?;
        replays.insert(kind.to_owned(),session.d18_replay_rollback_case(configuration,&plan,&state,case,b,&cancel)?);
    }
    active(session,owner,revision,b)?;
    let mut observed=json!({"protocol":"asterion.worked-d18-rollback-replay/1","cycle":id,"stateDigest":pin,
        "namespace":owner,"revision":revision,"baseline":old,"candidate":candidate,"reviewDigest":review["reviewDigest"],
        "activeManifestChunk":session.source.reader.commit().manifest_digest.to_string(),"replays":replays,
        "adverseAllocation":adverse_id,"adverseRevision":adverse_revision,"adverseReviewDigest":adverse_digest,
        "projectionCacheTargetDeltas":{"promotion":promotion_targets,"rollback":rollback_targets},
        "projectionCacheTransitions":cache_transitions,
        "protectedReleaseReopened":true,"historicalAndCurrentServiceObserved":true,"sealedDetailsExposed":false,"canonicalWrite":false});
    b.output(&observed)?;observed["budget"]=b.receipt();
    Ok(observed)
}
