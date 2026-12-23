//! Evidence-bound diagnosis of a completed independent comparison. A loss is
//! an observation, not an explanation. This module has no acquisition,
//! publication, signing, source-writing or evaluator-enrollment capability.
use crate::{native_competence::{Contract,Observation},operative::{self,Budget,
    evolution::ReleasePolicy},neutral::identity::TrustedKeys,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,io::Read,path::Path};

#[path="native_learning_diagnostic_arms.rs"]pub(crate) mod arms;

fn bounded(value:&Value,b:&mut Budget<'_>)->Result<()> {
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    if bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: diagnostic evidence and decision workspace".into());}
    b.charge(bytes.checked_mul(4).ok_or("E_LIMIT: diagnostic evidence extent")?,0)
}
fn retain(rows:&mut Vec<Value>,value:Value,b:&mut Budget<'_>)->Result<()> {
    let mut held=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
    for row in rows.iter(){
        b.charge(1,0)?;
        held=held.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: retained diagnostic findings")?;
    }
    if held>b.limits.memory_bytes/32{return Err("E_RESOURCE_EXHAUSTED: bounded diagnostic aggregate and signature workspace".into());}
    b.charge(held.div_ceil(16)+1,0)?;rows.push(value);Ok(())
}
fn closure(contract:&Contract,roots:&BTreeSet<String>,b:&mut Budget<'_>)->Result<BTreeSet<String>> {
    let mut found=BTreeSet::new();let mut pending=roots.clone();
    while let Some(id)=pending.pop_first(){
        b.charge(1,0)?;
        if found.insert(id.clone()){
            let component=contract.components.get(&id).ok_or("E_DEPENDENCY: diagnostic component absent from frozen inventory")?;
            pending.extend(component.uses.iter().filter(|id|!found.contains(*id)).cloned());
        }
    }
    Ok(found)
}
fn action(contract:&Contract,allocation:&str,kind:&str,components:&BTreeSet<String>,conditions:&BTreeSet<String>,basis:Value,b:&mut Budget<'_>)->Result<Value>{
    bounded(&serde_json::to_value(contract)?,b)?;
    let parameters=components.iter().flat_map(|id|contract.components[id].parameters.iter().cloned()).collect::<BTreeSet<_>>();
    let mut value=json!({"kind":kind,"components":components,"parameters":parameters,
        "baseline":contract.baseline,"baselineSha256":contract.baseline_sha256,
        "reviewedCandidate":contract.candidate,"reviewedCandidateSha256":contract.candidate_sha256,
        "contractDigest":contract.digest()?,"allocation":allocation,"conditions":conditions,
        "protectedCapabilities":contract.capabilities.keys().collect::<Vec<_>>(),"basis":basis,
        "requiresFreshEvidence":true,"qualificationRequired":true,"candidateOnly":true,
        "causalClaim":false,"published":false});
    bounded(&value,b)?;value["id"]=json!(operative::digest("learning-diagnostic-action",&value)?);Ok(value)
}
fn add_action(actions:&mut Vec<Value>,value:Value,b:&mut Budget<'_>)->Result<()> {
    b.charge(actions.len() as u64+1,0)?;
    if !actions.iter().any(|old|old["id"]==value["id"]){retain(actions,value,b)?;}Ok(())
}
pub(crate) fn controlled_action(contract:&Contract,allocation:&str,kind:&str,components:&BTreeSet<String>,
    conditions:&BTreeSet<String>,basis:Value,architecture_plan:Option<&Value>,b:&mut Budget<'_>)->Result<Value>{
    let mut value=action(contract,allocation,kind,components,conditions,basis,b)?;
    if let Some(plan)=architecture_plan{
        value.as_object_mut().ok_or("E_TYPE: diagnostic action")?.remove("id");
        value["architecturePlan"]=plan.clone();
        bounded(&value,b)?;
        value["id"]=json!(operative::digest("learning-diagnostic-action",&value)?);
    }
    Ok(value)
}

/// Called only after competence::observe reconstructed the actual matched
/// batch and the existing frozen release rule made its calibrated decision.
pub(crate) fn derive(contract:&Contract,observation:&Observation,policy:&ReleasePolicy,
    decision:&Value,verified:&Value,controlled:Option<&Value>,measured_scope:&BTreeSet<String>,
    previously_qualified:&BTreeSet<String>,allow_actions:bool,b:&mut Budget<'_>)->Result<Value>{
    bounded(decision,b)?;bounded(verified,b)?;
    if verified["contractDigest"]!=contract.digest()?||observation.contract_digest!=contract.digest()? {
        return Err("E_INTEGRITY: diagnosis requires the authenticated exact competence observation".into());
    }
    let failures=decision["failures"].as_array().ok_or("E_TYPE: independently admitted metric failures")?;
    let mut findings=Vec::new();let mut actions=Vec::new();let mut uncertain_conditions=BTreeSet::new();
    let changed=contract.components.iter().filter(|(_,component)|component.before!=component.after)
        .map(|(id,_)|id.clone()).collect::<BTreeSet<_>>();
    for (capability_id,capability) in &contract.capabilities{
        b.charge(1,0)?;
        let involved=closure(contract,&capability.components,b)?;
        let affected=involved.intersection(&changed).cloned().collect::<BTreeSet<_>>();
        let mut matching=Vec::new();
        for failure in failures{
            b.charge(1,0)?;
            if failure["metric"].as_str().is_some_and(|id|capability.metrics.contains(id))&&
                failure["stratum"].as_str().is_some_and(|condition|capability.conditions.contains(condition))||
                failure["exact"].as_str().is_some_and(|id|capability.exact_checks.contains(id)){
                retain(&mut matching,failure.clone(),b)?;
            }
        }
        let measured=measured_scope.contains(capability_id)&&capability.requirement!="unmeasured";
        let regression=measured&&matching.iter().any(|row|row["reason"]=="measured_regression");
        let uncertainty=measured&&matching.iter().any(|row|matches!(row["reason"].as_str(),Some("insufficient_independent_groups"|"uncertain_protection"|"uncertain_gain")));
        if uncertainty{uncertain_conditions.extend(capability.conditions.iter().cloned());}
        retain(&mut findings,json!({"kind":"capability-comparison","capability":capability_id,
            "requirement":capability.requirement,"conditions":capability.conditions,
            "componentClosure":involved,"changedComponents":affected,"failures":matching,
            "status":if !measured{"unmeasured"}else if regression{"measured-regression"}
                else if !matching.is_empty(){"not-qualified"}else if verified["experimentComplete"]!=true{"incomplete-observation"}
                else if verified["resourceSuitable"]!=true{"resource-unsuitable"}else{"measured-criteria-satisfied"},
            "previousQualification":contract.predecessor_profile,
            "previouslyQualifiedRegressionObserved":regression&&previously_qualified.contains(capability_id),
            "forgettingOrInterferenceCauseIdentified":false,
            "causeIdentified":false}),b)?;
        // A single changed, independently routable component gives a bounded
        // next experiment. It does not identify an optimizer or capacity cause.
        if allow_actions&&regression&&affected.len()==1&&!contract.dependency_changed()&&
            contract.baseline_architecture==contract.candidate_architecture&&verified["experimentComplete"]==true&&verified["resourceSuitable"]==true&&
            affected.iter().all(|id|contract.components[id].independently_routable){
            add_action(&mut actions,action(contract,&observation.allocation,"selective-refinement",&affected,&capability.conditions,
                json!({"kind":"single-changed-component-in-observed-regression","capability":capability_id,
                    "failureBounds":matching,"causeIdentified":false,"architectureChangeAllowed":false}),b)?,b)?;
        }
    }
    let no_components=BTreeSet::new();
    if !uncertain_conditions.is_empty()&&allow_actions{
        add_action(&mut actions,action(contract,&observation.allocation,"collect-independent-evidence",&no_components,&uncertain_conditions,
            json!({"kind":"insufficient-independent-evaluation-evidence","acquisitionDataDeficiencyIdentified":false,
                "reuseRetiredEvaluationFamilies":false}),b)?,b)?;
    }
    if verified["experimentComplete"]!=true||verified["resourceSuitable"]!=true{
        retain(&mut findings,json!({"kind":"observation-completeness","experimentComplete":verified["experimentComplete"],
            "failures":verified["experimentFailures"],"resourceFailures":verified["resourceFailures"],
            "modelCapacityCauseIdentified":false}),b)?;
        if allow_actions{
            add_action(&mut actions,action(contract,&observation.allocation,"repair-observation",&no_components,&BTreeSet::new(),
                json!({"kind":"actual-incomplete-or-resource-unsuitable-work","parameterUpdateAuthorized":false}),b)?,b)?;
        }
    }
    if contract.dependency_changed(){
        retain(&mut findings,json!({"kind":"dependency-comparison","matchedCombinations":verified["matchedCombinations"],
            "complete":verified["experimentComplete"],"effects":verified["interactions"],
            "interpretation":"descriptive matched effects; neither evaluator validity nor a general causal explanation is established",
            "causalClaim":false}),b)?;
        if allow_actions&&decision["status"]!="eligible_for_authorized_atomic_promotion"{
            add_action(&mut actions,action(contract,&observation.allocation,"matched-dependency-investigation",&changed,&BTreeSet::new(),
                json!({"kind":"producer-and-dependent-interpreter-changed","dependenciesBefore":contract.dependencies_before,
                    "dependenciesAfter":contract.dependencies_after,"producerOnlyRetryAdmitted":false}),b)?,b)?;
        }
    }
    if let Some(controlled)=controlled{
        retain(&mut findings,json!({"kind":"prospective-controlled-diagnostics","observations":controlled["contrasts"],
            "missingArms":controlled["missingArms"],"failures":controlled["failures"],
            "causalClaim":false,"sourceScopeCompleteBeyondFrozenControls":false}),b)?;
        if allow_actions{for value in controlled["actions"].as_array().ok_or("E_TYPE: controlled diagnostic actions")?{
            add_action(&mut actions,value.clone(),b)?;
        }}
    }
    if allow_actions&&actions.is_empty()&&decision["status"]!="eligible_for_authorized_atomic_promotion"{
        add_action(&mut actions,action(contract,&observation.allocation,"controlled-diagnostic-experiment",&changed,&BTreeSet::new(),
            json!({"kind":"deficit-without-identified-cause","requiredNext":"independently freeze matched intervention arms before exposure",
                "parameterUpdateAuthorized":false}),b)?,b)?;
    }
    let hypotheses=["acquisition-evidence","capacity","optimization","representation","interference","forgetting-cause","evaluator-validity"]
        .into_iter().map(|kind|json!({"hypothesis":kind,"status":"unknown",
            "reason":"an output deficit alone does not identify this cause; any controlled intervention supports only its frozen source/condition scope"})).collect::<Vec<_>>();
    let result=json!({"schema":"asterion.learning-diagnosis-result/1","profile":contract.profile,
        "contractDigest":contract.digest()?,"allocation":observation.allocation,
        "releasePolicyDigest":operative::digest("release-policy",&serde_json::to_value(policy)?)?,
        "baseline":contract.baseline,"candidate":contract.candidate,
        "baselineSha256":contract.baseline_sha256,"candidateSha256":contract.candidate_sha256,
        "decisionStatus":decision["status"],"findings":findings,"unknowns":hypotheses,"actions":actions,
        "qualificationRequired":true,"published":false,"automaticAcquisition":false});
    bounded(&result,b)?;Ok(result)
}

pub(crate) fn file_sha256(path:&Path,b:&mut Budget<'_>)->Result<String>{
    use sha2::{Digest,Sha256};
    let mut file=std::fs::File::open(path)?;let before=file.metadata()?;let mut digest=Sha256::new();
    let mut read=0u64;let mut block=[0u8;65536];
    while read<before.len(){
        b.check()?;let extent=usize::try_from((before.len()-read).min(block.len() as u64))?;
        b.charge(extent as u64,extent as u64)?;let n=file.read(&mut block[..extent])?;
        if n==0{return Err("E_IO: diagnosis source shortened during authentication".into());}
        digest.update(&block[..n]);read=read.checked_add(n as u64).ok_or("E_LIMIT: diagnostic source bytes")?;
    }
    let after=file.metadata()?;
    if after.len()!=before.len()||after.modified()?!=before.modified()?{return Err("E_STALE: diagnosis source changed during authentication".into());}
    Ok(format!("{:x}",digest.finalize()))
}
fn verified_envelope(envelope:&Value,domain:&str,issuer:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<()> {
    if envelope["domain"]!=domain||envelope["issuer"]!=issuer{return Err("E_AUTHORITY: independent diagnostic envelope scope".into());}
    bounded(envelope,b)?;b.charge(6_400_000,0)?;
    let digest=crate::native_session::verify_statement(trust,issuer,domain,&envelope["body"],&envelope["proof"])?;
    if envelope["digest"]!=digest{return Err("E_INTEGRITY: diagnostic signature digest".into());}Ok(())
}
/// `baseline_opening` is selected by the native planner, never by an archive
/// or the public review request. The public import authenticates the candidate.
pub(crate) fn verify(envelope:&Value,namespace:&str,revision:&str,sha:&str,baseline_opening:bool,
    trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Value>{
    let issuer=operative::field(envelope,"issuer")?;
    if issuer==namespace{return Err("E_AUTHORITY: producer cannot diagnose its own failed qualification".into());}
    verified_envelope(envelope,"learning-diagnosis",issuer,trust,b)?;
    let body=&envelope["body"];let contract:Contract=serde_json::from_value(body["contract"].clone())?;
    let policy:ReleasePolicy=serde_json::from_value(body["releasePolicy"].clone())?;
    let result=&body["result"];let review=&body["review"];
    verified_envelope(review,"independent-review",issuer,trust,b)?;
    if body["schema"]!="asterion.learning-diagnosis/1"||body["namespace"]!=namespace||body["profile"]!=contract.profile||
        body["contractDigest"]!=contract.digest()?||body["reviewDigest"]!=operative::digest("evaluator-record",review)?||
        review["body"]["namespace"]!=namespace||review["body"]["baseline"]!=contract.baseline||review["body"]["candidate"]!=contract.candidate||
        review["body"]["competence"]["contractDigest"]!=contract.digest()?||review["body"]["diagnosis"]!=*result||
        operative::digest("release-policy",&serde_json::to_value(&policy)?)?!=review["body"]["policyDigest"]||
        result["releasePolicyDigest"]!=review["body"]["policyDigest"]||
        result["schema"]!="asterion.learning-diagnosis-result/1"||result["contractDigest"]!=contract.digest()?||
        result["allocation"]!=review["body"]["allocation"]||result["decisionStatus"]!=review["body"]["decision"]["status"]||
        result["baseline"]!=contract.baseline||result["candidate"]!=contract.candidate||
        result["baselineSha256"]!=contract.baseline_sha256||result["candidateSha256"]!=contract.candidate_sha256||
        (if baseline_opening{&contract.baseline}else{&contract.candidate})!=revision||
        (if baseline_opening{&contract.baseline_sha256}else{&contract.candidate_sha256})!=sha {
        return Err("E_STALE: diagnosis does not describe the exact opened comparison and signed result".into());
    }
    let actions=result["actions"].as_array().ok_or("E_TYPE: signed admitted diagnostic actions")?;
    let mut identities=BTreeSet::new();
    for action in actions{
        bounded(action,b)?;bounded(&serde_json::to_value(&contract)?,b)?;
        let mut exact=action.clone();let id=exact.as_object_mut().ok_or("E_TYPE: diagnostic action")?.remove("id").ok_or("E_TYPE: diagnostic action identity")?;
        if id!=operative::digest("learning-diagnostic-action",&exact)?||!identities.insert(id.as_str().ok_or("E_TYPE: action digest")?.to_owned())||
            action["baseline"]!=contract.baseline||action["baselineSha256"]!=contract.baseline_sha256||
            action["reviewedCandidate"]!=contract.candidate||action["reviewedCandidateSha256"]!=contract.candidate_sha256||
            action["contractDigest"]!=contract.digest()?||action["allocation"]!=result["allocation"]||
            action["qualificationRequired"]!=true||action["requiresFreshEvidence"]!=true||action["candidateOnly"]!=true||action["causalClaim"]!=false||action["published"]!=false {
            return Err("E_INTEGRITY: diagnostic action changed its independent scope or authority".into());
        }
        let components:BTreeSet<String>=serde_json::from_value(action["components"].clone())?;
        if components.iter().any(|id|!contract.components.contains_key(id)){return Err("E_SCOPE: diagnostic action escaped its frozen components".into());}
        let parameters=components.iter().flat_map(|id|contract.components[id].parameters.iter().cloned()).collect::<BTreeSet<_>>();
        if action["parameters"]!=serde_json::to_value(parameters)?||action["protectedCapabilities"]!=serde_json::to_value(contract.capabilities.keys().collect::<Vec<_>>())?{
            return Err("E_SCOPE: diagnostic action changed exact component parameters or protected capability inventory".into());
        }
        let controlled=action["basis"]["kind"]=="prospectively-controlled-intervention-benefit";
        if action["kind"]=="component-expansion"&&!controlled||action["kind"]=="selective-refinement"&&!controlled&&
            action["basis"]["kind"]!="single-changed-component-in-observed-regression"{
            return Err("E_EVIDENCE: executable diagnostic action has no supported independent evidence basis".into());
        }
        if controlled{arms::verify_benefit_action(action,body,&contract,&policy,b)?;}
    }
    if review["body"].get("initialComparison").is_some()&&!actions.is_empty(){return Err("E_PERMISSION: nonpromoting benchmark cannot authorize a successor strategy".into());}
    Ok(json!({"schema":"asterion.verified-learning-diagnosis/1","namespace":namespace,"issuer":issuer,"profile":contract.profile,
        "baseline":contract.baseline,"candidate":contract.candidate,"baselineSha256":contract.baseline_sha256,"candidateSha256":contract.candidate_sha256,
        "diagnosisDigest":operative::digest("evaluator-record",envelope)?,"reviewDigest":body["reviewDigest"],
        "contractDigest":contract.digest()?,"findings":result["findings"],"unknowns":result["unknowns"],"actions":actions,
        "qualificationRequired":true,"published":false}))
}

pub(crate) fn selected<'a>(verified:&'a Value,id:&str)->Result<&'a Value>{
    verified["actions"].as_array().ok_or("E_TYPE: verified diagnostic actions")?.iter()
        .find(|value|value["id"]==id).ok_or_else(||"E_PERMISSION: selected action was not admitted by the independent diagnosis".into())
}
/// The ordinary native operational-episode learner has an actual trainable
/// parameter port. Refuse an unsupported growth/evidence strategy here rather
/// than relabeling a generic provider run as that diagnostic experiment.
pub(crate) fn admit_cycle(plan:&Value,verified:&Value,b:&mut Budget<'_>)->Result<Value>{
    let id=operative::field(&plan["diagnosisSelection"],"actionId")?;
    let action=selected(verified,id)?;
    if action["kind"]!="selective-refinement"||action["components"].as_array().is_none_or(|a|a.len()!=1){
        return Err("E_UNAVAILABLE: this native cycle only implements the admitted selective parameter-refinement action".into());
    }
    let allowed:BTreeSet<String>=serde_json::from_value(action["parameters"].clone())?;
    let trainable:BTreeSet<String>=serde_json::from_value(plan["diagnosisSelection"]["trainable"].clone())?;
    if trainable.is_empty()||!trainable.is_subset(&allowed)||plan["acquisition"]["operation"].as_str().is_none_or(str::is_empty){
        return Err("E_PERMISSION: exact independently mapped component parameters and actual acquisition operation required".into());
    }
    let scope:BTreeSet<String>=serde_json::from_value(plan["scope"].clone())?;
    let protected:BTreeSet<String>=serde_json::from_value(action["protectedCapabilities"].clone())?;
    if !protected.is_subset(&scope){return Err("E_SCOPE: diagnostic retry omitted protected competence".into());}
    let previous:ReleasePolicy=serde_json::from_value(plan["diagnosisSelection"]["diagnosis"]["body"]["releasePolicy"].clone())?;
    let next:ReleasePolicy=serde_json::from_value(plan["releasePolicy"].clone())?;
    if next.evaluator_revision!=previous.evaluator_revision||next.truth_revision!=previous.truth_revision||
        next.alpha>previous.alpha||next.minimum_coverage<previous.minimum_coverage||!previous.exact_checks.is_subset(&next.exact_checks){
        return Err("E_EVALUATION: diagnostic retry weakened protected error allowance, coverage or exact checks".into());
    }
    for metric in &previous.metrics{
        let retained=next.metrics.iter().find(|row|row.id==metric.id).ok_or("E_EVALUATION: diagnostic retry omitted a protected metric")?;
        if retained.loss_min!=metric.loss_min||retained.loss_max!=metric.loss_max||retained.allowed_degradation>metric.allowed_degradation||
            retained.minimum_groups<metric.minimum_groups||retained.alpha_share>metric.alpha_share||!metric.strata.is_subset(&retained.strata)||
            metric.required_gain.is_some_and(|gain|retained.required_gain.is_none_or(|next|next<gain)){
            return Err("E_EVALUATION: diagnostic retry weakened independently frozen competence criteria".into());
        }
    }
    bounded(action,b)?;Ok(action.clone())
}
pub(crate) fn admit_recipe(plan:&Value,inputs:&Value,action:&Value,b:&mut Budget<'_>)->Result<()> {
    bounded(&inputs["recipe"]["trainable"],b)?;
    let requested:BTreeSet<String>=serde_json::from_value(inputs["recipe"]["trainable"].clone())?;
    let selected:BTreeSet<String>=serde_json::from_value(plan["diagnosisSelection"]["trainable"].clone())?;
    let allowed:BTreeSet<String>=serde_json::from_value(action["parameters"].clone())?;
    if requested.is_empty()||requested!=selected||!requested.is_subset(&allowed){
        return Err("E_PERMISSION: actual numerical recipe escapes the independently admitted diagnostic component".into());
    }
    Ok(())
}
