//! Host-bound independent evaluation authority and durable sealed allocations.
//! Candidate mechanisms have no import for this authority, its signing key,
//! protected evidence, publication policy or ledger directory.
use crate::{native_construct,native_session::{verify_statement,decode_hex},
    neutral::{self,identity::{NamespaceId,TrustedKeys},container::{Reader,ReadLimits}},
    operative::{self,Budget,Limits,evolution::{self,Partition,ReleasePolicy,EvaluationBatch,SealedLedger}},Result};
use ed25519_dalek::{Signer,SigningKey};
use fs2::FileExt;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use sha2::{Digest as HashDigest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},fs::{File,OpenOptions},io::Read,
    path::{Path,PathBuf},str::FromStr,sync::atomic::{AtomicBool,Ordering}};
#[path="native_phone_review.rs"]mod phone;
#[path="native_phone_envelope.rs"]mod envelope;
#[path="native_phone_consequences.rs"]pub(crate) mod consequences;
#[path="native_evolution_review.rs"]mod quality_review;
#[path="native_learning_diagnosis.rs"]pub(crate) mod diagnosis;

/// Separate host review authority. There is deliberately no file-owned import
/// for the protected ledger, reviewer key, artifact paths or human judgments.
pub(crate) fn review(q:&Value,budget:&mut Budget<'_>)->Result<Value>{quality_review::request(q,budget)}

#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Allocation{
    id:String,release:String,trial:u64,weight:f64,policy:ReleasePolicy,policy_digest:String,
    partition_digest:String,namespace:String,candidate:String,baseline:String,scope:BTreeSet<String>,
    independent_groups:BTreeSet<String>,evidence_ids:BTreeSet<String>,state:String,
    #[serde(default,skip_serializing_if="BTreeMap::is_empty")]
    evidence_groups:BTreeMap<String,String>,
    batch_digest:Option<String>,review_digest:Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none",rename="initialComparison")]
    initial_comparison:Option<InitialComparison>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    competence:Option<crate::native_competence::Contract>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    competence_profile:Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    exposure_digest:Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    observation_digest:Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    diagnostic_contract:Option<diagnosis::arms::Scope>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    diagnostic_observation_digest:Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    diagnosis_digest:Option<String>,
}

// The signed evaluator record, not just the editable owner's work journal,
// must distinguish a nonpromoting experiment from a release allocation.
// Preserve the serialized form of existing ordinary allocations.
#[derive(Clone,PartialEq,Eq,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct InitialComparison{
    request_digest:String,plan_digest:String,baseline_sha256:String,candidate_sha256:String,
    promotion_prohibited:bool,
}
impl InitialComparison{
    pub(crate) fn bind(request:&str,plan:&str,baseline:&str,candidate:&str)->Result<Self>{
        for pin in [request,plan,baseline,candidate]{decode_hex::<32>(pin)?;}
        if baseline==candidate{return Err("E_EVIDENCE: initial comparison must use two separate physical packages".into());}
        Ok(Self{request_digest:request.into(),plan_digest:plan.into(),baseline_sha256:baseline.into(),
            candidate_sha256:candidate.into(),promotion_prohibited:true})
    }
    fn target(target:&Value)->Result<Option<Self>>{
        if target.get("initialRequestDigest").is_none()&&target.get("initialPlanDigest").is_none(){return Ok(None);}
        Ok(Some(Self::bind(operative::field(target,"initialRequestDigest")?,operative::field(target,"initialPlanDigest")?,
            operative::field(target,"baselineSha256")?,operative::field(target,"candidateSha256")?)?))
    }
}
fn require_release_allocation(pair:Option<&InitialComparison>)->Result<()>{
    if pair.is_some(){return Err("E_PERMISSION: an initial benchmark cannot issue a promotion witness".into());}
    Ok(())
}
#[derive(Clone,Default,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct State{epoch:u64,sealed:SealedLedger,allocations:BTreeMap<String,Allocation>,previous:Option<String>}
struct Authority{root:PathBuf,lock:File,namespace:String,trust:TrustedKeys,key:Option<SigningKey>}
impl Authority{
    fn open(q:&Value,write:bool,budget:&mut Budget<'_>)->Result<Self>{
        budget.charge(1,0)?;
        let namespace=operative::field(q,"evaluatorNamespace")?.to_owned();let parsed=NamespaceId::from_str(&namespace)?;
        let root=PathBuf::from(operative::field(q,"ledger")?);let trust=native_construct::trust(q)?;
        let key=if write{
            if q["evaluationGrant"]!=true||q["executionAuthorized"]!=true{return Err("E_PERMISSION: separately authorized evaluation phase and evaluator capability required".into());}
            budget.charge(33,33)?;let mut raw=Vec::new();File::open(operative::field(q,"signingKeyFile")?)?.take(33).read_to_end(&mut raw)?;
            if raw.len()!=32{return Err("E_AUTHORITY: evaluator key extent".into());}
            let key=SigningKey::from_bytes(raw.as_slice().try_into()?);raw.fill(0);
            if !trust.keys.get(&parsed).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes()))||trust.revoked.contains(&key.verifying_key().to_bytes()){
                return Err("E_AUTHORITY: trusted independent evaluator signing capability".into());
            }
            std::fs::create_dir_all(&root)?;Some(key)
        }else{None};
        let lock=OpenOptions::new().read(true).write(write).create(write).truncate(false).open(root.join("LOCK"))?;
        Ok(Self{root,lock,namespace,trust,key})
    }
    fn exclusive<T>(&self,action:impl FnOnce()->Result<T>)->Result<T>{
        FileExt::try_lock_exclusive(&self.lock)?;let result=action();let unlock=FileExt::unlock(&self.lock);
        match result{Ok(value)=>{unlock?;Ok(value)},Err(error)=>Err(error)}
    }
    fn envelope(&self,domain:&str,body:&Value)->Result<Value>{
        let key=self.key.as_ref().ok_or("E_PERMISSION: evaluator write capability")?;
        let digest=operative::digest(domain,body)?;let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
        Ok(json!({"issuer":self.namespace,"domain":domain,"body":body,"digest":digest,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),
            "signature":hex(&key.sign(digest.as_bytes()).to_bytes())}}))
    }
    fn verify(&self,envelope:&Value,domain:&str)->Result<Value>{
        if envelope["issuer"]!=self.namespace||envelope["domain"]!=domain{return Err("E_AUTHORITY: evaluation record scope".into());}
        if envelope.get("digest").is_some_and(|digest|operative::digest(domain,&envelope["body"]).is_ok_and(|actual|*digest!=actual)){
            return Err("E_INTEGRITY: evaluator envelope digest".into());
        }
        verify_statement(&self.trust,&self.namespace,domain,&envelope["body"],&envelope["proof"])?;
        Ok(envelope["body"].clone())
    }
    fn new_file(&self,name:&str,value:&Value,budget:&mut Budget<'_>)->Result<()> {
        let held=crate::native_program::value_bytes(value,budget.limits.memory_bytes,0)?;
        if held>budget.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: evaluator record encoding and retained ledger memory".into());}
        budget.charge(held.checked_mul(4).ok_or("E_LIMIT: evaluator record encoding")?,0)?;
        let path=self.root.join(name);
        if path.exists(){
            let previous=operative::transactions::read_json_bounded(&path,64<<20,budget)?;
            if previous!=*value{return Err("E_CONFLICT: independent immutable evaluator record differs".into());}return Ok(());
        }
        // Retained authority outputs use the same admitted output allowance.
        budget.output(value)?;let bytes=operative::canonical(value)?;operative::durable::create_immutable(&path,&bytes)
    }
    fn load(&self,budget:&mut Budget<'_>)->Result<(State,Option<String>)>{
        let pointer=self.root.join("CURRENT");
        match std::fs::metadata(&pointer){
            Err(error)if error.kind()==std::io::ErrorKind::NotFound=>return Ok((State::default(),None)),
            Err(error)=>return Err(error.into()),_=>{}
        }
        let pointer=operative::transactions::read_json_bounded(&pointer,4096,budget)?;let digest=operative::field(&pointer,"state")?;decode_hex::<32>(digest)?;
        let envelope=operative::transactions::read_json_bounded(&self.root.join(format!("state-{digest}.json")),64<<20,budget)?;
        if operative::digest("evaluator-state-envelope",&envelope)?!=digest{return Err("E_INTEGRITY: evaluator state pointer".into());}
        Ok((serde_json::from_value(self.verify(&envelope,"evaluator-state")?)?,Some(digest.into())))
    }
    fn store(&self,state:&mut State,parent:Option<String>,budget:&mut Budget<'_>)->Result<String>{
        state.epoch=state.epoch.checked_add(1).ok_or("E_LIMIT: evaluator ledger epoch")?;state.previous=parent;
        let envelope=self.envelope("evaluator-state",&serde_json::to_value(&state)?)?;
        let digest=operative::digest("evaluator-state-envelope",&envelope)?;
        self.new_file(&format!("state-{digest}.json"),&envelope,budget)?;
        let pending=self.root.join(format!("pointer-{digest}.pending"));
        self.new_file(&format!("pointer-{digest}.pending"),&json!({"state":digest}),budget)?;
        operative::durable::replace(&pending,&self.root.join("CURRENT"))?;Ok(digest)
    }
    fn record(&self,domain:&str,body:&Value,budget:&mut Budget<'_>)->Result<(String,Value)>{
        let envelope=self.envelope(domain,body)?;let digest=operative::digest("evaluator-record",&envelope)?;
        self.new_file(&format!("record-{digest}.json"),&envelope,budget)?;Ok((digest,envelope))
    }
    fn retained(&self,digest:&str,domain:&str,budget:&mut Budget<'_>)->Result<Value>{
        Ok(self.retained_envelope(digest,domain,budget)?["body"].clone())
    }
    fn retained_envelope(&self,digest:&str,domain:&str,budget:&mut Budget<'_>)->Result<Value>{
        decode_hex::<32>(digest)?;let envelope=operative::transactions::read_json_bounded(&self.root.join(format!("record-{digest}.json")),64<<20,budget)?;
        if operative::digest("evaluator-record",&envelope)?!=digest{return Err("E_INTEGRITY: evaluator record content".into());}
        self.verify(&envelope,domain)?;Ok(envelope)
    }
}

#[cfg(test)]
#[test]
fn evaluator_keeps_both_initial_packages_nonpromoting()->Result<()>{
    let mut target=json!({"initialRequestDigest":"1".repeat(64),"initialPlanDigest":"2".repeat(64),
        "baselineSha256":"3".repeat(64),"candidateSha256":"4".repeat(64)});
    let pair=InitialComparison::target(&target)?.ok_or("missing exact measurement")?;
    assert!(require_release_allocation(Some(&pair)).is_err());
    assert!(require_release_allocation(InitialComparison::target(&json!({}))?.as_ref()).is_ok());
    let record=serde_json::to_value(&pair)?;
    assert_eq!(record["promotionProhibited"],true);
    assert_eq!(record["baselineSha256"],target["baselineSha256"]);
    assert_eq!(record["candidateSha256"],target["candidateSha256"]);
    target["candidateSha256"]=json!("5".repeat(64));
    assert!(InitialComparison::target(&target)?.as_ref()!=Some(&pair));
    target["candidateSha256"]=json!("3".repeat(64));
    assert!(InitialComparison::target(&target).is_err());
    target["candidateSha256"]=Value::Null;
    assert!(InitialComparison::target(&target).is_err());
    Ok(())
}

pub(crate) fn validate_release(policy:&ReleasePolicy)->Result<()>{
    if policy.id.is_empty()||policy.metrics.is_empty()||policy.exact_checks.is_empty()||policy.authorized_scope.is_empty()||
        !policy.alpha.is_finite()||policy.alpha<=0.||policy.alpha>=1.||!policy.minimum_coverage.is_finite()||!(0.0..=1.0).contains(&policy.minimum_coverage){
        return Err("E_EVALUATION: incomplete frozen release policy".into());
    }
    let mut ids=BTreeSet::new();let mut shares=0.;
    for metric in &policy.metrics{
        if !ids.insert(&metric.id)||metric.strata.is_empty()||metric.minimum_groups==0||!metric.alpha_share.is_finite()||metric.alpha_share<=0.||
            !metric.loss_min.is_finite()||!metric.loss_max.is_finite()||metric.loss_min>=metric.loss_max||!metric.allowed_degradation.is_finite()||metric.allowed_degradation<0.||
            metric.required_gain.is_some_and(|gain|!gain.is_finite()||gain<=0.){return Err("E_EVALUATION: invalid frozen metric".into());}
        shares+=metric.alpha_share;
    }
    if !shares.is_finite()||shares>1.{return Err("E_EVALUATION: family error shares exceed frozen allowance".into());}Ok(())
}
fn pinned_source(path:&str,revision:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    pinned_source_with_bytes(path,revision,None,trust,b)
}
fn pinned_source_with_bytes(path:&str,revision:&str,sha256:Option<&str>,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    let memory=b.limits.memory_bytes/4;if memory<1<<20{return Err("E_RESOURCE_EXHAUSTED: independent source opening memory".into());}
    let mut limits=ReadLimits::default();limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
    limits.directory_entries=limits.directory_entries.min(usize::try_from(memory/512)?);
    limits.directory_bytes=limits.directory_bytes.min(memory/4);limits.raw_record_bytes=limits.raw_record_bytes.min(memory/2);
    limits.stored_record_bytes=limits.stored_record_bytes.min(memory/2);limits.recovery_scan_bytes=limits.recovery_scan_bytes.min(memory/4);
    if let Some(hash)=sha256{
        b.with_memory_cap(memory,|b|crate::native_open::reader_preserved(Path::new(path),limits,revision.parse()?,hash.parse()?,trust,b))
    }else{crate::native_open::reader(Path::new(path),limits,Some(revision.parse()?),Some(trust),b)}
}
fn complete_source(reader:&Reader,b:&mut Budget<'_>)->Result<()> {
    let memory=b.limits.memory_bytes/4;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);
    let nodes=usize::try_from(b.limits.work.saturating_sub(b.work))?;let cancel=b.cancellation();let depth=b.limits.depth as usize;
    let checked=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(memory)},cancel);
    for table in ["objects","assertions","relations","mechanisms"]{reader.verify_semantic_index(table,&checked,nodes,usize::try_from(memory)?,cancel)?;}
    drop(checked);
    crate::native_storage::plan(reader,&reader.manifest().manifest.required_roots(true),neutral::closure::Limits{
        chunks:usize::try_from(memory/1024)?.min(1_000_000),bytes:maximum,depth,memory_bytes:memory,include_replay:true,include_optional:false},b)?;Ok(())
}
fn target(q:&Value,authority:&Authority,budget:&mut Budget<'_>)->Result<(String,String,String)>{
    let namespace=operative::field(&q["target"],"namespace")?;
    if namespace==authority.namespace{return Err("E_EVALUATION: candidate cannot be its own evaluator".into());}
    let candidate=operative::field(&q["target"],"candidate")?;let baseline=operative::field(&q["target"],"baseline")?;
    if candidate==baseline{return Err("E_EVALUATION: identical candidate and baseline".into());}
    let mut profile=None;
    let physical=!q["target"]["candidateSha256"].is_null()||!q["target"]["baselineSha256"].is_null();
    for(key,pin,revision)in [("candidateFile","candidateSha256",candidate),("baselineFile","baselineSha256",baseline)]{
        let hash=physical.then(||operative::field(&q["target"],pin)).transpose()?;
        let reader=pinned_source_with_bytes(operative::field(&q["target"],key)?,revision,hash,&authority.trust,budget)?;
        if reader.manifest().manifest.namespace.to_string()!=namespace{return Err("E_AUTHORITY: evaluation target changed independent owner".into());}
        if let Some(expected)=profile{if reader.manifest().manifest.profile!=expected{return Err("E_TYPE: target derivative changed during evolution".into());}}
        profile=Some(reader.manifest().manifest.profile);complete_source(&reader,budget)?;
    }
    Ok((namespace.into(),candidate.into(),baseline.into()))
}
fn frozen_sources(q:&Value,authority:&Authority,policy:&ReleasePolicy,target_namespace:&str,budget:&mut Budget<'_>)->Result<()>{
    let evaluator=pinned_source(operative::field(q,"evaluatorFile")?,&policy.evaluator_revision,&authority.trust,budget)?;
    if evaluator.manifest().manifest.namespace.to_string()!=authority.namespace{return Err("E_AUTHORITY: frozen evaluator is not owned by the independent authority".into());}
    complete_source(&evaluator,budget)?;drop(evaluator);
    let truth=pinned_source(operative::field(q,"truthFile")?,&policy.truth_revision,&authority.trust,budget)?;
    if truth.manifest().manifest.namespace.to_string()==target_namespace{return Err("E_EVALUATION: candidate-owned truth cannot certify its own evolution".into());}
    complete_source(&truth,budget)?;Ok(())
}
fn evidence_groups(q:&Value,partition:&Partition,budget:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>,BTreeSet<String>)>{
    let ids:BTreeSet<String>=serde_json::from_value(q["evidenceIds"].clone())?;
    if ids.is_empty()||!ids.is_subset(&partition.sealed){return Err("E_EVIDENCE: allocation must select actual sealed evidence".into());}
    let declared=q["independentGroups"].as_object().ok_or("E_EVIDENCE: frozen independent grouping")?;
    let sources=q["evidenceFiles"].as_object().ok_or("E_UNAVAILABLE: authorized sealed evidence bytes")?;
    let mut groups=BTreeSet::new();let mut lineage=BTreeMap::<String,String>::new();let mut retired_keys=BTreeSet::new();
    let maximum=q["maximumEvidenceBytes"].as_u64().unwrap_or(8u64<<30);let mut total=0u64;
    for id in &ids{
        budget.charge(1,0)?;
        let evidence=&partition.evidence[id];let group=declared.get(id).and_then(Value::as_str).filter(|group|!group.is_empty()).ok_or("E_EVIDENCE: missing independent group")?;
        if evidence.rights["evaluate"]!=true{return Err("E_PERMISSION: protected source is not granted for independent evaluation".into());}
        groups.insert(group.to_owned());
        let mut frontier=evidence.derived_from.clone();frontier.insert(id.clone());let mut seen=BTreeSet::new();
        while let Some(ancestor)=frontier.pop_first(){
            budget.charge(1,0)?;
            if !seen.insert(ancestor.clone()){continue;}
            let e=partition.evidence.get(&ancestor).ok_or("E_EVIDENCE: absent sealed source ancestor")?;
            let keys=std::iter::once(format!("source:{}",e.source_digest)).chain(std::iter::once(format!("provenance:{}",e.provenance_group)))
                .chain(e.subject_groups.iter().map(|subject|format!("subject:{subject}")));
            for key in keys{
                if lineage.insert(key.clone(),group.into()).is_some_and(|previous|previous!=group){return Err("E_EVIDENCE: correlated subjects/sources split into allegedly independent groups".into());}
                retired_keys.insert(key);
            }
            frontier.extend(e.derived_from.iter().cloned());
        }
        decode_hex::<32>(&evidence.source_digest)?;
        let path=sources.get(id).and_then(Value::as_str).ok_or("E_UNAVAILABLE: sealed source path is not granted")?;
        let mut file=File::open(path)?;let mut digest=Sha256::new();let mut block=[0u8;65536];let size=file.metadata()?.len();
        total=total.checked_add(size).filter(|sum|*sum<=maximum).ok_or("E_RESOURCE_EXHAUSTED: authorized sealed source extent")?;
        let mut read=0u64;while read<size{
            let count=usize::try_from((size-read).min(block.len()as u64))?;budget.charge(count as u64,count as u64)?;
            file.read_exact(&mut block[..count])?;digest.update(&block[..count]);read+=count as u64;
        }
        budget.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0{return Err("E_INTEGRITY: protected source grew during admission".into());}
        if format!("{:x}",digest.finalize())!=evidence.source_digest{return Err("E_INTEGRITY: sealed evidence changed bytes".into());}
    }
    Ok((ids,groups,retired_keys))
}

// A single evaluator-owned delivery for the phone. No protected source,
// per-case truth or signer path leaves the ledger. Repeat delivery reopens
// the SAME reviewed allocation without observing any retired examples.
fn delivery(authority:&Authority,allocation:&Allocation,b:&mut Budget<'_>)->Result<Value>{
    if allocation.state!="reviewed"||allocation.initial_comparison.is_some()||allocation.competence.is_none(){
        return Err("E_PENDING: completed independent release allocation required".into())
    }
    let id=allocation.diagnosis_digest.as_deref().ok_or("E_PENDING: no signed allocation diagnosis")?;
    let diagnosis=authority.retained_envelope(id,"learning-diagnosis",b)?;
    let review=allocation.review_digest.as_deref().ok_or("E_PENDING: no completed review")?;
    let body=&diagnosis["body"];
    if body["reviewDigest"]!=review||body["review"]["body"]["allocation"]!=allocation.id||
        body["contractDigest"]!=allocation.competence.as_ref().ok_or("E_INTEGRITY: competence allocation")?.digest()?||
        operative::digest("evaluator-record",&body["review"])?!=review{
        return Err("E_INTEGRITY: diagnosis belongs to a different allocation".into())
    }
    let mut result=json!({"schema":"asterion.independent-outcome/1","reviewDigest":review,
        "diagnosis":diagnosis,"published":false});
    let eligible=body["review"]["body"]["decision"]["status"]=="eligible_for_authorized_atomic_promotion";
    if eligible!=allocation.competence_profile.is_some(){return Err("E_INTEGRITY: release eligibility differs from retained profile".into())}
    if let Some(id)=&allocation.competence_profile{
        let profile=authority.retained_envelope(id,"competence-profile",b)?;
        if profile["body"]["review"]!=body["review"]||profile["body"]["contract"]!=body["contract"]||
            profile["body"]["releasePolicy"]!=body["releasePolicy"]||profile["body"]["allocation"]!=allocation.id{
            return Err("E_INTEGRITY: profile and diagnosis do not describe the same reviewed producer".into())
        }
        result["profile"]=profile;
    }
    let (native,wire)=crate::native_program::canonical_extent(&result,b.limits.memory_bytes,0)?;
    if native.saturating_mul(4)>b.limits.memory_bytes||wire>b.limits.output_bytes{
        return Err("E_RESOURCE_EXHAUSTED: reviewed allocation delivery".into())
    }
    b.charge(wire,0)?;Ok(result)
}

fn request_limits(q:&Value)->Result<Limits>{Ok(q.get("budget").map(<Limits as serde::Deserialize>::deserialize).transpose()?.unwrap_or_default())}
pub fn request(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=request_limits(q)?;let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    request_report(q,cancel,limits,crate::host::WireEffect::evolution(q))
}
pub(crate) fn request_attached(q:&Value,cancel:&AtomicBool)->Result<Value>{
    request_report(q,cancel,request_limits(q)?,None)
}
pub(crate) fn request_standalone(q:&Value,cancel:&AtomicBool)->Result<Value>{
    request_report(q,cancel,request_limits(q)?,crate::host::WireEffect::evolution(q))
}
fn request_report(q:&Value,cancel:&AtomicBool,limits:Limits,effect:Option<crate::host::WireEffect>)->Result<Value>{
    report(q,cancel,limits,effect,None)
}
fn validate_phone_review_outcome(q:&Value)->Result<()>{
    let request=q.as_object().ok_or("E_TYPE: retained private phone review request")?;
    let fields=["operation","allocation","target","ledger","evaluatorNamespace","trustedKeys","budget"];
    if q["operation"]!="phoneReviewOutcome"||fields.iter().any(|name|!request.contains_key(*name))||
        request.keys().any(|name|!fields.contains(&name.as_str())&&!matches!(name.as_str(),"revokedKeys"|"minimumEpochs")){
        return Err("E_PERMISSION: only an exact read-only phone review outcome request is allowed".into());
    }
    decode_hex::<32>(operative::field(q,"allocation")?)?;
    let target=q["target"].as_object().ok_or("E_TYPE: retained phone review target")?;
    let pins=["candidate","baseline","candidateSha256","baselineSha256"];
    if target.len()!=pins.len()+1||!target.contains_key("namespace"){
        return Err("E_SCOPE: exact retained phone review target fields required".into());
    }
    for field in pins{decode_hex::<32>(operative::field(&q["target"],field)?)?;}
    NamespaceId::from_str(operative::field(&q["target"],"namespace")?)?;
    Ok(())
}

#[cfg(test)]
#[test]
fn creator_outcome_read_cannot_carry_observation_or_signing_fields()->Result<()>{
    let mut request=json!({"operation":"phoneReviewOutcome","allocation":"1".repeat(64),"ledger":"private-ledger",
        "evaluatorNamespace":"123e4567-e89b-42d3-a456-426614174000","trustedKeys":{},"budget":{},
        "target":{"namespace":"123e4567-e89b-42d3-a456-426614174001","candidate":"2".repeat(64),
            "baseline":"3".repeat(64),"candidateSha256":"4".repeat(64),"baselineSha256":"5".repeat(64)}});
    validate_phone_review_outcome(&request)?;
    for key in ["signingKeyFile","evaluationGrant","executionAuthorized","sealedRequest","cases","reviewControl"]{
        request[key]=Value::Null;
        assert!(validate_phone_review_outcome(&request).is_err());
        request.as_object_mut().unwrap().remove(key);
    }
    request["target"]["candidateFile"]=json!("foreign");
    assert!(validate_phone_review_outcome(&request).is_err());
    Ok(())
}

pub(crate) fn phone_review(q:&Value,cancel:std::sync::Arc<AtomicBool>,parent:&mut Budget<'_>)->Result<Value>{
    if q["operation"]=="phoneReviewOutcome"{validate_phone_review_outcome(q)?;}
    else if q["operation"]!="phoneReview"{return Err("E_PERMISSION: private observation operation required".into())}
    // Only the independent host port can open this immutable grant.
    // Account the reads, digest and structural parser before the report.
    let restored=if q.get("sealedRequest").is_some(){
        Some(envelope::reopen(q,&cancel,parent)?)
    }else{None};
    let q=restored.as_ref().unwrap_or(q);
    let mut limits=parent.limits.clone();
    limits.work=limits.work.saturating_sub(parent.work);
    limits.read_bytes=limits.read_bytes.saturating_sub(parent.read_bytes);
    limits.output_bytes=limits.output_bytes.saturating_sub(parent.output_bytes);
    limits.branches=limits.branches.saturating_sub(parent.branches);
    report(q,&cancel,limits,None,Some(cancel.clone()))
}
fn report(q:&Value,cancel:&AtomicBool,limits:Limits,effect:Option<crate::host::WireEffect>,
    private:Option<std::sync::Arc<AtomicBool>>)->Result<Value>{
    let operation=operative::field(q,"operation")?;
    if operation=="phoneReviewOutcome"&&private.is_none(){
        return Err("E_PERMISSION: retained phone review requires the private host port".into());
    }
    let mut budget=Budget::new(limits,cancel);
    let request_bytes=crate::native_program::value_bytes(q,budget.limits.memory_bytes,0)?;
    if request_bytes>budget.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: independent evaluation request memory".into());}
    budget.limits.memory_bytes-=request_bytes;
    if operation=="allocation"&&!Path::new(operative::field(q,"ledger")?).exists(){return Ok(json!({"found":false,"budget":budget.receipt()}));}
    crate::host::report_completed_operation(q,effect,&mut budget,|budget|{
        let authority=Authority::open(q,!matches!(operation,"inspect"|"review"|"allocation"|"competenceProfile"|"diagnosis"|
            "independentOutcome"|"phoneReviewOutcome"),budget)?;
        authority.exclusive(||{
        let(mut state,parent)=authority.load(budget)?;
        match operation{
            "allocation"=>{
                let id=operative::field(q,"allocation")?;
                Ok(match state.allocations.get(id){Some(allocation)=>json!({"found":true,"allocation":allocation,"stateDigest":parent}),
                    None=>json!({"found":false})})
            }
            "inspect"=>Ok(json!({"epoch":state.epoch,"authority":authority.namespace,
                "allocations":state.allocations.values().map(|a|json!({"id":a.id,"release":a.release,"trial":a.trial,"state":a.state,"candidate":a.candidate,"baseline":a.baseline,"review":a.review_digest})).collect::<Vec<_>>(),
                "sealedGroupsRetired":state.sealed.retired.len()})),
            "allocate"=>{
                let policy:ReleasePolicy=serde_json::from_value(q["policy"].clone())?;validate_release(&policy)?;
                let policy_value=serde_json::to_value(&policy)?;let policy_digest=operative::digest("release-policy",&policy_value)?;
                verify_statement(&authority.trust,&authority.namespace,"release-policy",&policy_value,&q["policyProof"])?;
                let partition:Partition=serde_json::from_value(q["partition"].clone())?;partition.validate_bounded(budget)?;
                if partition.evaluator_revision!=policy.evaluator_revision||partition.policy_revision!=policy_digest{return Err("E_EVALUATION: frozen partition policy/evaluator changed".into());}
                let partition_value=serde_json::to_value(&partition)?;
                verify_statement(&authority.trust,&authority.namespace,"evidence-partition",&partition_value,&q["partitionProof"])?;
                let initial_comparison=InitialComparison::target(&q["target"])?;
                let(namespace,candidate,baseline)=target(q,&authority,budget)?;
                frozen_sources(q,&authority,&policy,&namespace,budget)?;
                let scope:BTreeSet<String>=serde_json::from_value(q["scope"].clone())?;
                if scope.is_empty()||!scope.is_subset(&policy.authorized_scope){return Err("E_PERMISSION: evaluation scope outside frozen release".into());}
                let established=state.allocations.values().filter(|old|old.namespace==namespace&&old.candidate==baseline)
                    .filter_map(|old|old.competence_profile.as_ref()).collect::<BTreeSet<_>>();
                if !established.is_empty()&&q.get("competence").is_none(){
                    return Err("E_EVALUATION: established competence cannot be downgraded to a legacy narrow allocation".into());
                }
                let competence=if let Some(value)=q.get("competence"){
                    verify_statement(&authority.trust,&authority.namespace,"competence-contract",value,&q["competenceProof"])?;
                    let contract:crate::native_competence::Contract=serde_json::from_value(value.clone())?;
                    contract.validate(&policy,&scope,budget)?;
                    if contract.baseline!=baseline||contract.candidate!=candidate||q["target"]["baselineSha256"]!=contract.baseline_sha256||
                        q["target"]["candidateSha256"]!=contract.candidate_sha256 {
                        return Err("E_STALE: competence contract differs from reopened producer packages".into());
                    }
                    if let Some(parent)=&contract.predecessor_profile{
                        let previous=authority.retained(parent,"competence-profile",budget)?;
                        let old:crate::native_competence::Contract=serde_json::from_value(previous["contract"].clone())?;
                        contract.preserves_inventory(&old)?;
                    }
                    if !established.is_empty()&&!contract.predecessor_profile.as_ref().is_some_and(|id|established.contains(id)){
                        return Err("E_EVALUATION: retained predecessor competence profile cannot be omitted from succession".into());
                    }
                    // Several independent qualifications of the same revision
                    // may protect different capabilities. Selecting one parent
                    // does not erase the other already established inventories.
                    for digest in &established{
                        let previous=authority.retained(digest,"competence-profile",budget)?;
                        let old:crate::native_competence::Contract=serde_json::from_value(previous["contract"].clone())?;
                        contract.preserves_inventory(&old)?;
                    }
                    Some(contract)
                }else{None};
                let diagnostic_contract=if let Some(value)=q.get("diagnosticContract"){
                    let competence=competence.as_ref().ok_or("E_EVALUATION: controlled diagnostics require frozen competence observations")?;
                    budget.charge(6_400_000,0)?;
                    verify_statement(&authority.trust,&authority.namespace,"learning-diagnostic-contract",value,&q["diagnosticContractProof"])?;
                    let diagnostics:diagnosis::arms::Scope=serde_json::from_value(value.clone())?;
                    if serde_json::to_value(&diagnostics)?!=*value{return Err("E_EVALUATION: diagnostic contract must use its exact canonical typed representation".into());}
                    diagnostics.validate(competence,budget)?;
                    diagnosis::arms::authenticate(&diagnostics,q,&authority,&namespace,&competence.profile,budget)?;
                    Some(diagnostics)
                }else{None};
                let id=operative::field(q,"allocation")?.to_owned();
                if state.allocations.contains_key(&id){return Err("E_EVALUATION: allocation identity already used".into());}
                let(evidence_ids,independent_groups,keys)=evidence_groups(q,&partition,budget)?;
                let evidence_groups=evidence_ids.iter().map(|id|Ok((id.clone(),
                    operative::field(&q["independentGroups"],id)?.to_owned()))).collect::<Result<BTreeMap<_,_>>>()?;
                let(trial,weight)=state.sealed.allocate(&policy.id,&id,keys)?;
                let allocation=Allocation{id:id.clone(),release:policy.id.clone(),trial,weight,policy,policy_digest,partition_digest:operative::digest("evidence-partition",&partition_value)?,
                    namespace,candidate,baseline,scope,independent_groups,evidence_ids,evidence_groups,initial_comparison,competence,competence_profile:None,exposure_digest:None,observation_digest:None,
                    diagnostic_contract,diagnostic_observation_digest:None,diagnosis_digest:None,
                    state:"allocated".into(),batch_digest:None,review_digest:None};
                let receipt=authority.envelope("sealed-allocation",&serde_json::to_value(&allocation)?)?;
                state.allocations.insert(id,allocation);authority.store(&mut state,parent,budget)?;
                // This boundary is granted only to the independent evaluator.
                // Candidate-facing Evolution views use aggregate `inspect`.
                Ok(receipt)
            }
            "beginObservation"=>{
                let id=operative::field(q,"allocation")?;
                let mut allocation=state.allocations.get(id).cloned().ok_or("E_EVALUATION: allocation missing")?;
                let contract=allocation.competence.as_ref().ok_or("E_EVALUATION: frozen competence contract required")?;
                let mut body=json!({"allocation":id,"contractDigest":contract.digest()?,"candidate":allocation.candidate,
                    "baseline":allocation.baseline,"policyDigest":allocation.policy_digest,"partitionDigest":allocation.partition_digest});
                if let Some(scope)=&allocation.diagnostic_contract{body["diagnosticContractDigest"]=json!(scope.digest()?);}
                let exposure=operative::digest("competence-exposure",&body)?;
                if allocation.exposure_digest.as_ref().is_some_and(|old|old!=&exposure){return Err("E_CONFLICT: observation identity changed".into());}
                if allocation.exposure_digest.is_none(){
                    if allocation.state!="allocated"{return Err("E_EVALUATION: sealed allocation is no longer available".into());}
                    // Burn sealed families before the first output is exposed.
                    // Cancellation and failed candidates cannot recycle them.
                    state.sealed.retire(id)?;
                    allocation.exposure_digest=Some(exposure.clone());allocation.state="exposed".into();
                    state.allocations.insert(id.into(),allocation);authority.store(&mut state,parent,budget)?;
                }
                authority.envelope("competence-exposure",&body)
            }
            "independentOutcome"=>{
                let allocation=state.allocations.get(operative::field(q,"allocation")?).ok_or("E_EVALUATION: allocation missing")?;
                delivery(&authority,allocation,budget)
            }
            "phoneReviewOutcome"=>{
                // A failed JNI delivery may be recovered without a signing
                // key, observation, additional allowance or release decision.
                let id=operative::field(q,"allocation")?;
                let allocation=state.allocations.get(id).ok_or("E_EVALUATION: retained allocation missing")?;
                let contract=allocation.competence.as_ref().ok_or("E_SCOPE: no retained competence contract")?;
                let target=&q["target"];
                if contract.profile!="E09"||contract.activation!="whole_revision"||allocation.initial_comparison.is_some()||
                    target["namespace"]!=allocation.namespace||target["candidate"]!=allocation.candidate||
                    target["baseline"]!=allocation.baseline||target["candidateSha256"]!=contract.candidate_sha256||
                    target["baselineSha256"]!=contract.baseline_sha256{
                    return Err("E_SCOPE: independently reviewed Creator and its exact predecessor required".into());
                }
                match allocation.state.as_str(){
                    "reviewed"=>delivery(&authority,allocation,budget),
                    "allocated"|"exposed"|"consumed"=>Ok(json!({"schema":"asterion.phone-review-outcome-status/1",
                        "state":"pending","allocation":id})),
                    _=>Err("E_PERMISSION: this allocation cannot deliver a retained outcome".into())
                }
            }
            "competenceProfile"=>{
                let allocation=state.allocations.get(operative::field(q,"allocation")?).ok_or("E_EVALUATION: allocation missing")?;
                let digest=allocation.competence_profile.as_ref().ok_or("E_PENDING: independently qualified competence profile unavailable")?;
                Ok(json!({"profile":authority.retained_envelope(digest,"competence-profile",budget)?,"profileDigest":digest}))
            }
            "diagnosis"=>{
                let allocation=state.allocations.get(operative::field(q,"allocation")?).ok_or("E_EVALUATION: allocation missing")?;
                let digest=allocation.diagnosis_digest.as_ref().ok_or("E_PENDING: this allocation has no independently derived diagnosis")?;
                Ok(json!({"diagnosis":authority.retained_envelope(digest,"learning-diagnosis",budget)?,"diagnosisDigest":digest,"published":false}))
            }
            "evaluate"|"phoneReview"=>{
                let prepared;
                let q=if operation=="phoneReview"{
                    let flag=private.clone().ok_or("E_PERMISSION: phone host capability required")?;
                    match phone::advance(q,&authority,&mut state,parent.clone(),budget,flag)?{
                        phone::Next::Progress(value)=>return Ok(value),
                        phone::Next::Evaluate(value)=>{prepared=value;&prepared}
                    }
                }else{q};
                let batch:EvaluationBatch=serde_json::from_value(q["batch"].clone())?;
                let mut allocation=state.allocations.get(&batch.allocation).cloned().ok_or("E_EVALUATION: unknown sealed allocation")?;
                if q["deliverIndependentOutcome"]==true&&(allocation.competence.is_none()||allocation.initial_comparison.is_some()){
                    return Err("E_SCOPE: outcome delivery requires a competence release allocation".into())
                }
                if batch.candidate!=allocation.candidate||batch.baseline!=allocation.baseline||batch.signed_by!=authority.namespace{
                    return Err("E_EVALUATION: independent candidate/baseline/evaluator binding".into());
                }
                if InitialComparison::target(&q["target"])?!=allocation.initial_comparison{
                    return Err("E_INTEGRITY: evaluated package bytes or initial experiment differ from the sealed allocation".into());
                }
                let mut body=serde_json::to_value(&batch)?;body.as_object_mut().ok_or("E_TYPE: evaluation batch")?.remove("signature");
                verify_statement(&authority.trust,&authority.namespace,"evaluation-batch",&body,&batch.signature)?;
                let mut actual_observation=None;
                let observation=if let Some(contract)=&allocation.competence{
                    if allocation.exposure_digest.is_none(){return Err("E_PERMISSION: retire sealed families with beginObservation before evaluating completed outputs".into());}
                    let value=&q["competenceObservation"];
                    verify_statement(&authority.trust,&authority.namespace,"competence-observation",value,&q["competenceObservationProof"])?;
                    let observed:crate::native_competence::Observation=serde_json::from_value(value.clone())?;
                    let checked=crate::native_competence::observe(contract,&observed,&allocation.policy,&batch,&allocation.evidence_ids,
                        &allocation.independent_groups,&allocation.evidence_groups,budget)?;
                    actual_observation=Some(observed);Some(checked)
                }else{None};
                let diagnostic_observed=if allocation.diagnostic_contract.is_some(){
                    if let Some(value)=q.get("diagnosticObservation"){
                        budget.charge(6_400_000,0)?;
                        verify_statement(&authority.trust,&authority.namespace,"learning-diagnostic-observation",value,&q["diagnosticObservationProof"])?;
                        Some(serde_json::from_value::<diagnosis::arms::Observed>(value.clone())?)
                    }else{None}
                }else{
                    if q.get("diagnosticObservation").is_some(){return Err("E_PERMISSION: diagnostic arms were not frozen before protected exposure".into());}
                    None
                };
                for observation in &batch.observations{
                    budget.charge(1,0)?;
                    if !allocation.independent_groups.contains(&observation.independent_group)||
                        !allocation.policy.metrics.iter().any(|metric|metric.id==observation.metric&&metric.strata.contains(&observation.stratum)){
                        return Err("E_EVALUATION: observations escape the assigned sealed groups or frozen metrics".into());
                    }
                }
                let batch_digest=operative::digest("evaluation-batch",&body)?;
                let observation_digest=if observation.is_some(){Some(operative::digest("competence-observation",&q["competenceObservation"])?)}else{None};
                // Explicit absence is committed too. Missing arms cannot be
                // adaptively filled after a retired comparison was inspected.
                let diagnostic_observation_digest=if allocation.diagnostic_contract.is_some(){
                    Some(operative::digest("learning-diagnostic-observation",&q["diagnosticObservation"])?)
                }else{None};
                if allocation.batch_digest.as_ref().is_some_and(|digest|digest!=&batch_digest){return Err("E_EVALUATION: consumed allocation cannot accept another adaptive trial".into());}
                if allocation.observation_digest.as_ref().is_some_and(|digest|Some(digest)!=observation_digest.as_ref()){
                    return Err("E_EVALUATION: consumed dependency combinations cannot be replaced by an adaptive observation".into());
                }
                if allocation.diagnostic_observation_digest.as_ref().is_some_and(|digest|Some(digest)!=diagnostic_observation_digest.as_ref()){
                    return Err("E_EVALUATION: consumed diagnostic arms cannot be replaced or completed adaptively".into());
                }
                if let Some(review)=&allocation.review_digest{
                    if q["deliverIndependentOutcome"]==true{return delivery(&authority,&allocation,budget)}
                    let mut result=json!({"review":authority.retained_envelope(review,"independent-review",budget)?,"reviewDigest":review,"published":false});
                    if let Some(digest)=&allocation.diagnosis_digest{
                        result["diagnosis"]=authority.retained_envelope(digest,"learning-diagnosis",budget)?;result["diagnosisDigest"]=json!(digest);
                    }
                    return Ok(result);
                }
                if allocation.initial_comparison.is_some()||allocation.competence.is_some()&&q["deliverIndependentOutcome"]==true{
                    // A fresh signature must not attest replacements made
                    // after the last paired case. Reopen both at the pins.
                    let(owner,new,old)=target(q,&authority,budget)?;
                    if owner!=allocation.namespace||new!=allocation.candidate||old!=allocation.baseline||
                        allocation.competence.as_ref().is_some_and(|contract|q["target"]["candidateSha256"]!=contract.candidate_sha256||
                            q["target"]["baselineSha256"]!=contract.baseline_sha256){
                        return Err("E_INTEGRITY: initial benchmark owner or exact package revision changed".into());
                    }
                }
                let next_parent=if allocation.state=="allocated"||allocation.state=="exposed"{
                    // Retire before admission. Crash/retry can finish exactly
                    // this signed batch, but never inspect a second candidate.
                    if allocation.state=="allocated"{state.sealed.retire(&allocation.id)?;}
                    allocation.state="consumed".into();allocation.batch_digest=Some(batch_digest.clone());
                    allocation.observation_digest=observation_digest;
                    allocation.diagnostic_observation_digest=diagnostic_observation_digest;
                    authority.record("private-evaluation-batch",&serde_json::to_value(&batch)?,budget)?;
                    if let Some(observed)=&diagnostic_observed{authority.record("private-diagnostic-observation",&serde_json::to_value(observed)?,budget)?;}
                    state.allocations.insert(allocation.id.clone(),allocation.clone());Some(authority.store(&mut state,parent,budget)?)
                }else{parent};
                if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: evaluation allocation retired; exact batch can resume".into());}
                let main_weight=allocation.weight*(1.0-allocation.diagnostic_contract.as_ref().map_or(0.0,|scope|scope.error_share));
                let mut decision=evolution::admit_bounded(&allocation.policy,&batch,main_weight,&allocation.scope,budget,|_|Ok(()))?;
                if observation.as_ref().is_some_and(|value|value["resourceSuitable"]!=true){
                    decision["status"]=json!("retain_previous_revision");decision["disposition"]=json!("resource_unsuitable");
                }
                if observation.as_ref().is_some_and(|value|value["experimentComplete"]!=true){
                    decision["status"]=json!("retain_previous_revision");decision["disposition"]=json!("inconclusive_incomplete_dependency_experiment");
                }
                let mut review=json!({"namespace":allocation.namespace,"candidate":allocation.candidate,"baseline":allocation.baseline,
                    "scope":allocation.scope,"policyDigest":allocation.policy_digest,"partitionDigest":allocation.partition_digest,
                    "evaluatorRevision":allocation.policy.evaluator_revision,"truthRevision":allocation.policy.truth_revision,
                    "allocation":allocation.id,"trial":allocation.trial,"familyAlphaWeight":allocation.weight,"batchDigest":batch_digest,
                    "decision":decision,"published":false,"retiredToDevelopment":true});
                if let Some(pair)=&allocation.initial_comparison{review["initialComparison"]=serde_json::to_value(pair)?;}
                if let Some(observation)=&observation{review["competence"]=observation.clone();}
                if let (Some(contract),Some(observed),Some(verified))=(&allocation.competence,&actual_observation,&observation){
                    let mut previously_qualified=BTreeSet::new();
                    if let Some(previous)=&contract.predecessor_profile{
                        let retained=authority.retained(previous,"competence-profile",budget)?;
                        let old:crate::native_competence::Contract=serde_json::from_value(retained["contract"].clone())?;
                        contract.preserves_inventory(&old)?;
                        let scope:BTreeSet<String>=serde_json::from_value(retained["scope"].clone())?;
                        previously_qualified.extend(old.capabilities.iter().filter(|(id,capability)|
                            scope.contains(*id)&&capability.requirement!="unmeasured").map(|(id,_)|id.clone()));
                    }
                    let controlled=allocation.diagnostic_contract.as_ref().map(|scope|diagnosis::arms::observe(scope,
                        diagnostic_observed.as_ref(),contract,observed,&allocation.policy,&allocation.scope,
                        allocation.weight,&authority.namespace,budget)).transpose()?;
                    review["diagnosis"]=diagnosis::derive(contract,observed,&allocation.policy,&review["decision"],verified,
                        controlled.as_ref(),&allocation.scope,&previously_qualified,allocation.initial_comparison.is_none(),budget)?;
                    if let Some(scope)=&allocation.diagnostic_contract{
                        review["diagnosticContractDigest"]=json!(scope.digest()?);review["releaseAlphaWeight"]=json!(main_weight);
                    }
                }
                let(digest,envelope)=authority.record("independent-review",&review,budget)?;
                if allocation.initial_comparison.is_none()&&review["decision"]["status"]=="eligible_for_authorized_atomic_promotion"{
                    if let (Some(contract),Some(observed))=(&allocation.competence,&observation){
                        let profile=json!({"schema":"asterion.competence-profile/1","namespace":allocation.namespace,"profile":contract.profile,
                            "contract":contract,"contractDigest":contract.digest()?,"review":envelope,"reviewDigest":digest,
                            "releasePolicy":allocation.policy,
                            "observation":observed,"scope":allocation.scope,"allocation":allocation.id,"published":false});
                        let (profile_digest,_)=authority.record("competence-profile",&profile,budget)?;
                        allocation.competence_profile=Some(profile_digest);
                    }
                }
                let mut result=json!({"review":envelope,"reviewDigest":digest,"published":false});
                if let Some(contract)=&allocation.competence{
                    let body=json!({"schema":"asterion.learning-diagnosis/1","namespace":allocation.namespace,"profile":contract.profile,
                        "contract":contract,"contractDigest":contract.digest()?,"diagnosticContract":allocation.diagnostic_contract,
                        "releasePolicy":allocation.policy,
                        "review":envelope,"reviewDigest":digest,"result":review["diagnosis"],"published":false});
                    let(diagnosis_digest,diagnosis)=authority.record("learning-diagnosis",&body,budget)?;
                    result["diagnosis"]=diagnosis;result["diagnosisDigest"]=json!(diagnosis_digest);
                    allocation.diagnosis_digest=Some(diagnosis_digest);
                }
                allocation.review_digest=Some(digest.clone());allocation.state="reviewed".into();state.allocations.insert(allocation.id.clone(),allocation);
                authority.store(&mut state,next_parent,budget)?;
                if q["deliverIndependentOutcome"]==true{
                    return delivery(&authority,state.allocations.get(&batch.allocation).ok_or("E_PENDING: review unavailable")?,budget)
                }
                Ok(result)
            }
            "review"=>{
                let id=operative::field(q,"allocation")?;let allocation=state.allocations.get(id).ok_or("E_EVALUATION: allocation missing")?;
                let digest=allocation.review_digest.as_ref().ok_or("E_PENDING: independent review not complete")?;
                let mut result=json!({"review":authority.retained_envelope(digest,"independent-review",budget)?,"reviewDigest":digest,"published":false});
                if let Some(diagnosis)=&allocation.diagnosis_digest{
                    result["diagnosis"]=authority.retained_envelope(diagnosis,"learning-diagnosis",budget)?;result["diagnosisDigest"]=json!(diagnosis);
                }
                if q["probeRetiredHold"]==true{
                    // Use the actual signed allocation and a fresh trial ID.
                    // Only the locked in-memory view is challenged. This read
                    // path has no signing key and can never persist a change.
                    if q["evaluationGrant"]!=true||q["executionAuthorized"]!=true||allocation.state!="reviewed"||
                        operative::digest("evidence-partition",&q["partition"])?!=allocation.partition_digest{
                        return Err("E_PERMISSION: G12 exact reviewed partition and evaluation authority required".into());
                    }
                    let source=allocation.evidence_ids.iter().next().ok_or("E_EVIDENCE: no actual retired hold")?;
                    let sha=operative::field(&q["partition"]["evidence"][source.as_str()],"source_digest")?;
                    decode_hex::<32>(sha)?;
                    let key=format!("source:{sha}");
                    let probe=format!("g12-fresh-{digest}");
                    if !state.sealed.retired.contains(&key)||state.allocations.contains_key(&probe)||
                        state.sealed.allocated.contains_key(&probe){
                        return Err("E_EVIDENCE: exact retired G12 lineage and unused trial identity required".into());
                    }
                    budget.charge(state.sealed.allocated.len() as u64+1,0)?;
                    match state.sealed.allocate(&allocation.release,&probe,BTreeSet::from([key])){
                        Err(e) if e.to_string()=="E_EVALUATION: allocation reused"=>result["retiredHoldRejected"]=json!(true),
                        Err(e)=>return Err(e),
                        Ok(_)=>return Err("E_EVALUATION: retired G12 evidence was reallocated".into()),
                    }
                }
                Ok(result)
            }
            "promotionWitness"=>{
                let id=operative::field(q,"allocation")?;let allocation=state.allocations.get(id).ok_or("E_EVALUATION: allocation missing")?;
                require_release_allocation(allocation.initial_comparison.as_ref())?;
                let contract=allocation.competence.as_ref().ok_or("E_SCOPE: whole producer promotion requires an independently qualified competence contract; legacy narrow reviews remain scoped evidence")?;
                if contract.activation!="whole_revision"{
                    return Err("E_SCOPE: a component qualification cannot replace a whole producer head; retain its scoped certificate for an independently routable consumer".into());
                }
                // A qualification added after allocation still protects the
                // baseline. Never publish a stale comparison that silently
                // omits its newly established preservation requirements.
                for digest in state.allocations.values().filter(|old|old.namespace==allocation.namespace&&old.candidate==allocation.baseline)
                    .filter_map(|old|old.competence_profile.as_ref()).collect::<BTreeSet<_>>(){
                    let previous=authority.retained(digest,"competence-profile",budget)?;
                    let old:crate::native_competence::Contract=serde_json::from_value(previous["contract"].clone())?;
                    contract.preserves_inventory(&old)?;
                }
                let digest=allocation.review_digest.as_ref().ok_or("E_PENDING: independent review required")?;
                let review=authority.retained(digest,"independent-review",budget)?;
                if review["decision"]["status"]!="eligible_for_authorized_atomic_promotion"{return Err("E_EVALUATION: retain previous operational revision".into());}
                let grant=&q["ownerGrant"];
                verify_statement(&authority.trust,&allocation.namespace,"evolution-publication-grant",&grant["body"],&grant["proof"])?;
                let body=&grant["body"];
                if body["namespace"]!=allocation.namespace||body["baseline"]!=allocation.baseline||body["candidate"]!=allocation.candidate||body["policyDigest"]!=allocation.policy_digest||
                    body["scope"]!=serde_json::to_value(&allocation.scope)?||body["automaticPublication"]!=true{
                    return Err("E_PERMISSION: independent owner promotion scope differs from evaluated change".into());
                }
                let statement=json!({"transaction":q["transaction"],"heads":q["heads"],"namespace":allocation.namespace,
                    "baseline":allocation.baseline,"candidate":allocation.candidate,"scope":allocation.scope,"review":digest,
                    "checks":{"independentEvaluation":true,"frozenPolicy":true,"freshSealedAllocation":true,"protectedCompetence":true,"ownerAuthorized":true}});
                if statement["heads"][&allocation.namespace]!=allocation.candidate{return Err("E_SCOPE: promotion witness target head".into());}
                let envelope=authority.envelope("transaction-witness",&statement)?;
                Ok(json!({"issuer":authority.namespace,"statement":statement,"proof":envelope["proof"],"published":false,
                    "requiredNextOperation":"authorized signed head-vector transaction"}))
            }
            "signPolicy"|"signPartition"|"signBatch"|"signCompetence"|"signCompetenceObservation"|"signDiagnosticContract"|"signDiagnosticObservation"=>{
                let(domain,mut body)=match operation{"signPolicy"=>("release-policy",q["policy"].clone()),
                    "signPartition"=>("evidence-partition",q["partition"].clone()),"signCompetence"=>("competence-contract",q["competence"].clone()),
                    "signCompetenceObservation"=>("competence-observation",q["competenceObservation"].clone()),
                    "signDiagnosticContract"=>("learning-diagnostic-contract",q["diagnosticContract"].clone()),
                    "signDiagnosticObservation"=>("learning-diagnostic-observation",q["diagnosticObservation"].clone()),_=>("evaluation-batch",q["batch"].clone())};
                if operation=="signBatch"{body.as_object_mut().ok_or("E_TYPE: evaluation batch")?.remove("signature");}
                authority.envelope(domain,&body)
            }
            _=>Err("E_UNSUPPORTED: independent evolution authority operation".into()),
        }
        })
    },|result,_|Ok(result)).map(|mut result|{
        if result["protocol"]!="asterion.host-completion/1"{result["budget"]=budget.receipt();}
        result
    })

}
