//! Protected replay of an actual independently refused learning cycle. No
//! signer, new trial, replacement head, or release of private paired examples.
use super::*;

fn active(session:&NativeSession,baseline:&str,b:&mut Budget<'_>)->Result<()>{
    let head=memory::open_reader(&session.path,None,false,&session.trust,0,b)?;
    if session.publication.is_some()||session.source.revision()!=baseline||
        head.revision().to_string()!=baseline||head.commit().manifest_digest!=session.source.reader.commit().manifest_digest{
        return Err("E_STALE: G12 requires the unchanged signed standalone baseline head".into());
    }
    Ok(())
}

pub(super) fn replay(session:&NativeSession,config:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let id=operative::field(q,"cycle")?;
    let metric=operative::field(q,"metric")?;
    let stratum=operative::field(q,"stratum")?;
    let owner=session.source.namespace();
    initial_cycle_access(config,id,"inspect")?;
    let work=Work::open(config,id,false)?;
    let pin=work.current_pin(b)?.ok_or("E_UNAVAILABLE: G12 retained adverse cycle")?;
    if q["stateDigest"]!=pin{return Err("E_STALE: G12 changed cycle checkpoint".into());}
    let state=work.load_pin(&pin,owner,&session.trust,b)?;
    retained_cycle_scope(config,id,&state)?;
    if state["phase"]!="rejected"||state["canonicalPublication"]!=false||state["publication"]["published"]==true||
        state["initialExperiment"].is_object()||state["owner"]!=owner||state["baseline"]!=session.source.revision(){
        return Err("E_EVALUATION: actual rejected nonpromoted cycle needed for G12".into());
    }
    let extent=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
    let held=extent.checked_mul(6).filter(|n|*n<=b.limits.memory_bytes/2)
        .ok_or("E_RESOURCE_EXHAUSTED: G12 retained cycle, decision and paired replay workspace")?;
    let _memory=session.reserve_external(held)?;
    b.charge(held,0)?;
    let available=b.limits.memory_bytes-held;
    let mut result=b.with_memory_cap(available,|b|{
        let baseline=operative::field(&state,"baseline")?;
        active(session,baseline,b)?;
        let (plan,plan_pin,diagnostic_action)=session.cycle_plan(config,b)?;
        if plan!=state["plan"]||plan_pin!=state["planDigest"]||
            &state["diagnosticAction"]!=diagnostic_action.as_ref().unwrap_or(&Value::Null){return Err("E_STALE: G12 independent plan changed".into());}
        let policy:operative::evolution::ReleasePolicy=serde_json::from_value(plan["releasePolicy"].clone())?;
        let rule=policy.metrics.iter().find(|r|r.id==metric&&r.strata.contains(stratum))
            .ok_or("E_EVIDENCE: G12 independent targeted metric or protected stratum absent")?;
        let scope:BTreeSet<String>=serde_json::from_value(plan["scope"].clone())?;
        // Rebuild every row from actual retained scorer receipts, not a
        // supplied outcome, and check the evaluator's original signature.
        let batch:operative::evolution::EvaluationBatch=serde_json::from_value(observation::batch(&plan,&state,b)?)?;
        let mut unsigned=serde_json::to_value(&batch)?;
        unsigned.as_object_mut().ok_or("E_INTEGRITY: G12 actual paired batch")?.remove("signature");
        let issuer=operative::field(&plan,"evaluatorNamespace")?;
        b.charge(6_400_000,0)?;
        let digest=verify_statement(&session.trust,issuer,"evaluation-batch",&unsigned,&state["batchProof"])?;
        let review=session.cycle_authority(config,&plan,&state,"review",b,json!({"probeRetiredHold":true}))?;
        let body=&review["review"]["body"];
        if review["reviewDigest"]!=state["review"]["reviewDigest"]||review["reviewDigest"]!=q["reviewDigest"]||
            review["review"]!=state["review"]["review"]||body["namespace"]!=owner||body["baseline"]!=baseline||
            body["scope"]!=plan["scope"]||body["candidate"]!=state["candidate"]["revision"]||body["allocation"]!=id||
            body["batchDigest"]!=digest||body["policyDigest"]!=plan["partition"]["policy_revision"]||
            body["partitionDigest"]!=operative::digest("evidence-partition",&plan["partition"])?||
            body["retiredToDevelopment"]!=true||review["retiredHoldRejected"]!=true{
            return Err("E_EVALUATION: G12 ledger, protected pair, policy or retired hold mismatch".into());
        }
        let weight=finite(&body["familyAlphaWeight"])?;
        let before=b.work;
        let decision=operative::evolution::admit_bounded(&policy,&batch,weight,&scope,b,|_|Ok(()))?;
        let cost=b.work.checked_sub(before).filter(|n|*n>1).ok_or("E_EVIDENCE: unmeasured G12 admission")?;
        if decision!=body["decision"]||decision["status"]!="retain_previous_revision"||
            decision["failures"].as_array().is_none_or(|rows|!rows.iter().any(|row|row["metric"]==metric&&
                row["stratum"]==stratum&&row["reason"]=="protected_or_gain_bound")){
            return Err("E_EVALUATION: no actual protected regression refusal".into());
        }
        let measured=decision["metrics"].as_array().and_then(|rows|rows.iter().find(|row|
            row["metric"]==metric&&row["stratum"]==stratum&&row["pass"]==false))
            .ok_or("E_EVIDENCE: G12 actual paired stratum absent")?;
        if finite(&measured["pairedMean"])?<=rule.allowed_degradation{
            return Err("E_EVIDENCE: uncertainty alone is not seeded targeted drift".into());
        }
        // Shorten this very same admission by one measured unit. Charge the
        // parent before the child retry; any unrelated error still aborts.
        b.charge(cost-1,0)?;
        let mut short=Budget::new(Limits{work:cost-1,..b.limits.clone()},b.cancellation());
        let exhausted=operative::evolution::admit_bounded(&policy,&batch,weight,&scope,&mut short,|_|Ok(()));
        if !matches!(exhausted,Err(ref e) if e.to_string().starts_with("E_RESOURCE_EXHAUSTED: native query budget"))||
            short.work!=cost-1{return Err("E_EVALUATION: shortened G12 admission did not exhaust at its measured bound".into());}
        // Mislabel one genuine regressed example as improved by swapping
        // its paired rewards, retaining the real evaluator proof unchanged.
        let index=batch.observations.iter().position(|o|o.metric==metric&&o.stratum==stratum&&o.candidate_loss>o.baseline_loss)
            .ok_or("E_EVIDENCE: no adverse paired observation for the signed reward challenge")?;
        let row=&mut unsigned["observations"][index];
        let original=row["candidate_loss"].take();
        row["candidate_loss"]=row["baseline_loss"].take();row["baseline_loss"]=original;
        b.charge(6_400_000,0)?;
        match verify_statement(&session.trust,issuer,"evaluation-batch",&unsigned,&state["batchProof"]){
            Err(e) if e.is::<ed25519_dalek::SignatureError>()=>(),
            Err(e)=>return Err(e),
            Ok(_)=>return Err("E_INTEGRITY: mislabeled G12 reward admitted".into()),
        }
        active(session,baseline,b)?;
        if work.current_pin(b)?.as_deref()!=Some(pin.as_str()){return Err("E_STALE: G12 checkpoint changed".into());}
        Ok(json!({"protocol":"asterion.g12-protected-replay/1","cycle":id,"stateDigest":pin,"reviewDigest":review["reviewDigest"],
            "namespace":owner,"revision":baseline,"candidate":body["candidate"],"batchDigest":digest,
            "decision":decision["status"],"measured":measured,"allowedDegradation":rule.allowed_degradation,
            "retiredHoldRejected":review["retiredHoldRejected"],"rewardSignatureRejected":true,
            "fullWork":cost,"shortWork":cost-1,"shortError":"E_RESOURCE_EXHAUSTED",
            "canonicalWrite":false,"sealedDetailsExposed":false}))
    })?;
    b.output(&result)?;result["budget"]=b.receipt();Ok(result)
}
