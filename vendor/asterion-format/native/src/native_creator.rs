//! Host-native, restartable E09 construction. Owned producer mechanisms make
//! actual candidates; an independently owned frozen plan executes them before
//! exact-byte CAS publication. The host supplies authority, never competence.
use super::*;
use super::learning_cycle::Work;

#[path="native_creator_store.rs"]pub(super) mod store;
#[path="native_creator_source.rs"]mod evidence;
pub(in crate::native_session) use evidence::{creator_require_written_policy,creator_written_document};
#[path="native_creator_roster.rs"]mod roster;
#[path="native_creator_verify.rs"]mod verify;
#[path="native_creator_correspondence.rs"]mod correspondence;
#[path="native_creator_successor.rs"]mod successor;
#[path="native_creator_downstream.rs"]mod downstream;
#[path="native_creator_action.rs"]mod action;
#[path="native_creator_retained.rs"]mod retained;
#[path="native_creator_voice.rs"]mod voice;
#[path="native_creator_experience.rs"]pub(super) mod experience;
#[path="native_creator_clinical_panel.rs"]mod clinical_panel;
#[path="native_creator_specialists.rs"]mod specialists;
#[path="native_creator_calibration.rs"]mod calibration;

fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}
fn target<'a>(configuration:&'a Value,request:&Value)->Result<&'a Value>{
    let key=operative::field(request,"target")?;
    let target=configuration["targets"].get(key).filter(|value|value.is_object()).ok_or("E_PERMISSION: actual construction target is outside the opening host grant")?;
    if let Some(identity)=target.get("canonicalIdentity").filter(|value|!value.is_null()){
        if identity.as_str().is_none_or(str::is_empty)||identity!=&request["identity"]{
            return Err("E_IDENTITY: Creator request differs from the opening host's exact canonical target".into());
        }
    }
    Ok(target)
}
fn creator_reopen_editable_body_preview(child:&NativeSession,state:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if state["candidate"]["profile"]!="K01"{return Ok(None);}
    let actual=&state["fitting"]["fittedKnowledge"]["character.measuredMetricSurface"]["value"]["hiddenEditableBodyAttachment"];
    if actual["state"]!="editable-hidden-body-attachment-unaccepted"{return Ok(None);}
    let body=&actual["completion"]["diagnostics"]["independentBodyCompletionCandidate"]["editableBody"];
    let asset=&body["asset"];
    if child.source.reader.authority()!=AuthorityState::Authorized||body["state"]!="editable-original-bound-inferred-native-body"
        ||body["canonicalMutation"]!=false||body["claimsWholeBodyCoverage"]!=false||asset["lengthUnit"]!="m"||
        asset["space"]!="world"||asset["components"].as_array().is_none_or(Vec::is_empty){
        return Err("E_EVIDENCE: editable body preview needs actual independently constructed partial fit geometry".into());
    }
    let available=b.limits.memory_bytes.min(child.available_memory()?);
    b.with_memory_cap(available,|b|{
        let profile_id=operative::field(&state["candidate"],"object")?;
        let profile=child.source.record("objects",profile_id,b)?.ok_or("E_INCOMPLETE: actual K01 preview profile")?;
        let registration=&profile["payload"]["data"]["creatorEditableBodyPreview"];
        let object=operative::field(registration,"object")?;
        let id=SemanticId::from_str(object)?;
        for key in ["meshDigest","editableBodyDigest","bindingGeometryDigest","attachmentCorrespondenceDigest","measuredCompositionDigest"]{
            Digest::from_str(operative::field(registration,key)?)?;
        }
        if id.namespace.to_string()!=child.source.namespace()||object==profile_id||
            registration["schema"]!="asterion.creator-private-editable-body-preview/1"||
            registration["state"]!="unaccepted-editable-native-body-preview"||
            registration["editableBodyDigest"]!=body["editableDigest"]||
            registration["bindingGeometryDigest"]!=body["bindingGeometryDigest"]||
            registration["attachmentCorrespondenceDigest"]!=body["attachmentCorrespondenceDigest"]||
            registration["measuredCompositionDigest"]!=actual["measuredCompositionDigest"]||
            registration["officialCharacterRepresentation"]!=false||registration["canonicalMutation"]!=false||
            registration["empiricalAcceptance"]!=false{
            return Err("E_INTEGRITY: preview registration is not the exact read-only independently constructed body scope".into());
        }
        let profile_bytes=crate::native_program::value_bytes(&profile,available,0)?;
        let remaining=available.checked_sub(profile_bytes).ok_or("E_RESOURCE_EXHAUSTED: concurrent editable preview profile and representation")?;
        let opened=b.with_memory_cap(remaining,|b|child.source.record("objects",object,b))?
            .ok_or("E_INCOMPLETE: actual reopened independently fitted editable native body")?;
        let (live,encoded)=crate::native_program::canonical_extent(&opened["payload"],remaining,0)?;
        if live.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>remaining){
            return Err("E_RESOURCE_EXHAUSTED: exact editable-body preview comparison and digest scratch".into());
        }
        b.charge(encoded.checked_mul(4).ok_or("E_LIMIT: actual editable preview comparison and digest")?,0)?;
        if opened["id"]!=object||opened["kind"]!="Object"||opened["type"]!="native:representation"||opened["payload"]!=*asset||
            registration["meshDigest"]!=operative::digest("K01-creator-private-editable-preview/v1",&opened["payload"])?{
            return Err("E_INTEGRITY: candidate preview geometry changed from the actual original-bound editable fit".into());
        }
        Ok(Some(json!({"schema":registration["schema"],"state":registration["state"],"namespace":child.source.namespace(),
            "revision":child.source.revision(),"object":object,"meshDigest":registration["meshDigest"],
            "editableBodyDigest":registration["editableBodyDigest"],"attachmentCorrespondenceDigest":registration["attachmentCorrespondenceDigest"],
            "observedSemanticState":state["fitting"]["fittedKnowledge"]["character.measuredMetricSurface"]["value"]["editableSemanticObservation"]["state"],
            "nativeRenderer":"scenePick","privateCandidate":true,"readOnly":true,"published":false,
            "officialCharacterRepresentation":false,"empiricalAcceptance":false})))
    })
}

fn trust_options(trust:&TrustedKeys)->Value{
    json!({"trustedKeys":trust.keys.iter().map(|(owner,keys)|(owner.to_string(),keys.iter().map(|key|hex(key)).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>(),
        "revokedKeys":trust.revoked.iter().map(|key|hex(key)).collect::<Vec<_>>(),
        "minimumEpochs":trust.minimum_epoch.iter().map(|(owner,epoch)|(owner.to_string(),*epoch)).collect::<BTreeMap<_,_>>()})
}
fn authority_scope(configuration:&Value)->Result<String>{
    let mut scope=configuration.clone();
    // Recording bounded readback from already authorized calls does not
    // change construction authority or the identity of an existing work item.
    if let Some(fields)=scope.as_object_mut(){fields.remove("successorProductionTrace");}
    // Live lease refresh can restore the same immutable originals. It cannot
    // change evidence identity, rights, target, policy or any host effect.
    if let Some(evidence)=scope["evidence"].as_object_mut(){for source in evidence.values_mut(){
        if let Some(handle)=source["resource"].as_object_mut(){handle.retain(|key,_|!matches!(key.as_str(),"lease"|"lease_epoch"|"generation"));}
        if let Some(fields)=source.as_object_mut(){fields.remove("notBefore");fields.remove("expires");}
    }}
    // Readback can be separately authorized after a job is complete. It does
    // not change construction, admission, publication or its durable scope.
    if let Some(targets)=scope["targets"].as_object_mut(){for target in targets.values_mut(){
        if let Some(fields)=target.as_object_mut(){fields.remove("operativeReadbackGrant");}
    }}
    operative::digest("native-creator-opening-authority",&scope)
}
pub(in crate::native_session) fn admitted(state:&Value,evaluator:&Value)->Result<()>{
    let review=&state["review"];let candidate=&state["candidate"];
    if candidate["privateClinicalDraft"]==true||candidate["nativeProfileValid"]==false{
        return Err("E_INCOMPLETE: an original-bound private clinical source cannot pass K01 admission".into());
    }
    if review["verifier"]!=evaluator["revision"]||review["independent"]!=true||review["candidateDigest"]!=state["candidateDigest"]||
        review["candidateRevision"]!=candidate["revision"]||review["candidateSha256"]!=candidate["candidateSha256"]{
        return Err("E_EVALUATION: independent review does not bind the actual staged candidate bytes".into());
    }
    let witnesses=review["witnesses"].as_object().ok_or("E_EVALUATION: actual independent construction witnesses")?;
    if witnesses.get("profile_valid").is_none_or(|witness|witness["verdict"]!="true")||witnesses.values().any(|witness|witness["verdict"]!="true")||
        state["request"]["obligations"].as_array().is_none_or(|rows|rows.iter().any(|row|row.as_str().is_none_or(|key|!witnesses.contains_key(key)))){
        return Err("E_INCOMPLETE: a required independently observed construction obligation did not pass".into());
    }
    if candidate["clinicalStudies"].is_object()||state["clinicalPreparation"].is_object(){
        clinical_panel::require_clinical_review(state,witnesses.get("clinical_pair"))?;
    }
    if let Some(original)=state["sourceEvidence"].as_array().into_iter().flatten().find(|row|row["epistemic"]=="retained-original-native-construction"){
        let preservation=&state["originalPreservation"];
        if witnesses.get("original_character_preservation").is_none_or(|witness|witness["verdict"]!="true")||
            preservation["schema"]!="asterion.original-character-operative-preservation/1"||preservation["complete"]!=true||
            preservation["sourceRoot"]!=original["root"]||preservation["candidateRevision"]!=candidate["revision"]||
            preservation["candidateSha256"]!=candidate["candidateSha256"]||
            preservation["sourceCoverage"]["schema"]!="asterion.original-character-source-coverage/1"||preservation["sourceCoverage"]["complete"]!=true||
            preservation["sourceCoverage"]!=state["originalSourceCoverage"]||preservation["sourceCoverage"]["sourceRoot"]!=original["root"]||
            preservation["resolvedPlanDigest"]!=state["originalResolvedPlanDigest"]||
            preservation["comparisons"].as_array().is_none_or(|rows|rows.is_empty()||rows.iter().any(|row|row["equal"]!=true)){
            return Err("E_INCOMPLETE: original Character construction has no matching independent operative preservation witness".into());
        }
    }
    if state["originalResolvedPlan"].is_object(){
        let digest=operative::digest("original-character-resolved-review-plan",&state["originalResolvedPlan"])?;
        if state["originalResolvedPlanDigest"]!=digest||state["originalPlanSelection"]["receipt"].is_null()||
            state["originalPlanSelection"]["reviewer"]!=evaluator["revision"]||state["originalPlanSelection"]["templateDigest"]!=state["planDigest"]{
            return Err("E_INTEGRITY: source-selected original review must retain its independent plan and invocation receipt".into());
        }
    }
    if let Some(requirements)=state["inductionRequirements"].as_array(){
        if !requirements.is_empty(){
            if witnesses.get("induced_mechanism_operativity").is_none_or(|w|w["verdict"]!="true"){
                return Err("E_INCOMPLETE: actual induced laws lack independent operative acceptance".into());
            }
            for requirement in requirements{
                if state["observations"].as_array().is_none_or(|observations|!observations.iter().any(|o|
                    o["task"]==requirement["task"]&&o["completed"]==true&&o["actualCandidateRevision"]==candidate["revision"]&&
                    o["independentMeasurement"]["schema"]=="asterion.independent-mechanism-comparison/1"&&
                    o["independentMeasurement"]["reference"]==requirement["independentMeasurement"]&&
                    o["independentMeasurement"]["recordDigest"]==requirement["independentMeasurement"]["digest"]&&
                    o["independentMeasurement"]["matched"]==true)){
                    return Err("E_INCOMPLETE: an actual induced native operation was not exercised on this candidate revision".into());
                }
            }
        }
    }
    downstream::require_admission(state,witnesses)?;
    if state["request"]["derivative"]=="E09"{successor::validate_successor_admission(state)?;}
    Ok(())
}
// Opt-in observation of the exact signed direct-construction frontier. Do not
// project corpus proposal rows as if they were all samples used by training.
fn direct_e08_evidence_receipt(state:&Value,configuration:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if configuration["constructionEvidenceReceiptGrant"]!=true||state["request"]["derivative"]!="E08"||
        state["phase"]!="complete"||state["publication"]["published"]!=true||state["retainedCandidate"]==true||
        state["request"]["acquisitionJob"].is_string(){return Ok(None);}
    let rows=state["sourceEvidence"].as_array().filter(|v|!v.is_empty()&&v.len()<=1024)
        .ok_or("E_EVIDENCE: exact nonempty retained E08 direct evidence roster")?;
    let withheld=configuration["protectedGroups"].as_array().filter(|v|v.len()<=4096)
        .ok_or("E_EVIDENCE: bounded exact E08 protected work roster")?;
    let mut roots=BTreeSet::<String>::new();let mut groups=BTreeSet::<String>::new();let mut protected=BTreeSet::<String>::new();
    let mut memory=0u64;let cap=b.limits.memory_bytes/16;
    let mut put=|set:&mut BTreeSet<String>,v:&Value,b:&mut Budget<'_>|->Result<()>{
        let token=v.as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or("E_EVIDENCE: bounded E08 lineage member")?;
        b.charge(u64::try_from(token.len())?.div_ceil(16)+1,0)?;
        if !set.contains(token){
            memory=memory.checked_add(u64::try_from(token.len())?+160).filter(|n|*n<=cap)
                .ok_or("E_RESOURCE_EXHAUSTED: exact E08 construction lineage")?;
            set.insert(token.to_owned());
        }
        Ok(())
    };
    for token in withheld{put(&mut protected,token,b)?;}
    for row in rows{
        b.branch()?;
        Digest::from_str(operative::field(row,"root")?)?;
        put(&mut roots,&row["root"],b)?;
        let lineage=row["groups"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: exact E08 consumed original groups")?;
        for token in lineage{put(&mut groups,token,b)?;}
    }
    if !groups.is_disjoint(&protected){return Err("E_EVIDENCE: signed E08 construction overlaps a protected work".into());}
    Ok(Some(json!({"schema":"asterion.e08-direct-construction-lineage/1","job":state["id"],
        "namespace":state["publication"]["namespace"],"revision":state["publication"]["revision"],
        "roots":roots,"groups":groups,"protectedGroups":protected})))
}

fn e08_exact_acquired_publication(state:&Value,job:&str,q:&Value)->Result<()>{
    let request=&state["request"];let actual=&state["publication"];let candidate=&state["candidate"];
    let namespace=operative::field(q,"namespace")?;NamespaceId::from_str(namespace)?;
    let revision=operative::field(q,"revision")?;Digest::from_str(revision)?;
    let sha=operative::field(actual,"sha256")?;Digest::from_str(sha)?;
    if state["id"]!=job||state["phase"]!="complete"||request["derivative"]!="E08"||state["retainedCandidate"]==true||
        request["acquisitionJob"].as_str().is_none_or(str::is_empty)||actual["published"]!=true||
        actual["namespace"]!=namespace||actual["revision"]!=revision||candidate["profile"]!="E08"||
        candidate["candidateSha256"]!=sha||candidate["candidateBytes"]!=actual["bytes"]||
        ["namespace","revision","object","manifestChunk"].into_iter().any(|key|candidate[key]!=actual[key])||
        state["targetFile"]["revision"]!=revision||state["targetFile"]["namespace"]!=namespace{
        return Err("E_EVIDENCE: proof requires the genuine completed acquired E08 publication and exact target revision".into());
    }
    Ok(())
}

fn summary(state:&Value,configuration:&Value,b:&mut Budget<'_>)->Result<Value>{
    let published=state["publication"]["published"]==true;
    let pending=experience::pending(state)?;
    // The target may be published while an already checkpointed observation
    // still needs its separate owner-memory CAS. Native and collection loops
    // must keep advancing that queue before reporting a terminal job.
    let draining=pending>0&&matches!(state["phase"].as_str(),Some("complete"|"cancelled"|"rejected"));
    let mut result=json!({"protocol":"asterion.native-creator/1","job":state["id"],"phase":if draining{json!("memory-enrollment")}else{state["phase"].clone()},
        "constructionPhase":state["phase"],"pendingMemoryEpisodes":pending,"sequence":state["sequence"],
        "producerNamespace":state["owner"],"producerRevision":state["baseline"],"derivative":state["request"]["derivative"],
        "namespace":if published{&state["publication"]["namespace"]}else{&state["candidate"]["namespace"]},
        "revision":if published{&state["publication"]["revision"]}else{&state["candidate"]["revision"]},"published":published,
        "targetFile":state["targetFile"],"previewAvailable":!published&&state["candidate"]["state"]=="private_unpublished_candidate"&&state["candidate"]["profile"]!="K07","inspection":if state["targetFile"]["hostView"]==true{"registered"}else{"unregistered"},
        "completedTasks":state["observations"].as_array().map(Vec::len).unwrap_or(0),
        "originalSpecialistWork":{"complete":state["originalSpecialistWork"]["complete"],"completedRoutes":state["originalSpecialistWork"]["next"]},"verification":state["reviewSummary"],
        "uncertainty":state["native"]["uncertainty"],"successor":state["successorSummary"],"pending":state["pending"],"operationalMemory":state["experienceStatus"],
        "mechanismDiscovery":{"state":state["mechanismSearch"]["state"],"mechanismCount":state["mechanismSearch"]["mechanismCount"],
            "completedMechanisms":state["mechanismSearch"]["entries"].as_object().map(|rows|rows.values().filter(|row|row["checkpoint"]["state"]=="ready").count()).unwrap_or(0),
            "latestReceipt":state["discoveryReceipt"]},
        "status":if published&&state["retainedCandidate"]==true{"independently_readmitted_unchanged_file"}else if published{"independently_admitted_native_file"}else{"incomplete_candidate"},"protectedTruthExposed":false});
    if !published&&state["candidate"]["state"]=="private_unpublished_candidate"&&state["candidate"]["profile"]=="K01"&&
        configuration["privateClinicalPanelStageGrant"]==true&&configuration["privateClinicalStudyGrant"]==true{
        result["privateClinicalInspectionGranted"]=json!(true);
    }
    if !published&&state["candidate"]["clinicalStudies"].is_object(){
        result["clinicalCandidate"]=json!({"studies":state["candidate"]["clinicalStudies"],
            "manifestChunk":state["candidate"]["manifestChunk"],"candidateSha256":state["candidate"]["candidateSha256"],
            "independentReleaseRequired":true,"published":false});
    }
    if !published&&state["candidate"]["privateClinicalDraft"]==true{
        let source=&state["candidate"];
        result["privateClinicalSource"]=json!({"namespace":source["namespace"],"revision":source["revision"],
            "manifestChunk":source["manifestChunk"],"object":source["object"],"nativeProfileValid":false,"published":false,
            "candidateSha256":source["candidateSha256"],"candidateBytes":source["candidateBytes"]});
    }
    if !draining&&state["phase"]=="complete"&&state["targetFile"]["hostView"]==true{result["outputs"]=json!([state["targetFile"]]);}
    if let Some(evidence)=direct_e08_evidence_receipt(state,configuration,b)?{result["directConstructionLineage"]=evidence;}
    if !draining&&published&&state["phase"]=="complete"&&configuration["successorProductionTrace"]==true{
        if state["successorProductionTrace"].is_object(){
            result["successorProductionTrace"]=state["successorProductionTrace"].clone();
        }
    }
    b.output(&result)?;result["budget"]=b.receipt();Ok(result)
}

pub(super) fn call_limits(configuration:&Value,b:&Budget<'_>,memory:u64)->Result<Limits>{
    let requested:Limits=serde_json::from_value(configuration["perCallBudget"].clone())?;
    let mut remaining=b.limits.clone();remaining.work=remaining.work.saturating_sub(b.work);remaining.read_bytes=remaining.read_bytes.saturating_sub(b.read_bytes);
    remaining.output_bytes=remaining.output_bytes.saturating_sub(b.output_bytes);remaining.branches=remaining.branches.saturating_sub(b.branches);
    remaining.memory_bytes=remaining.memory_bytes.min(memory);let admitted=requested.intersection(&remaining);
    if serde_json::to_value(&requested)?!=serde_json::to_value(&admitted)?{
        return Err("E_RESOURCE_EXHAUSTED: the next frozen Creator call needs its complete admitted slice; resume with another grant".into());
    }Ok(admitted)
}

/// A separate local budget cannot reset the caller's accumulated work. These
/// totals are settled on success and failure, including retained output bytes.
fn settle(local:&Budget<'_>,outer:&mut Budget<'_>)->Result<()>{
    outer.charge(local.work,local.read_bytes)?;
    outer.output_bytes=outer.output_bytes.checked_add(local.output_bytes).filter(|used|*used<=outer.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: accumulated Creator output")?;
    outer.branches=outer.branches.checked_add(local.branches).filter(|used|*used<=outer.limits.branches).ok_or("E_RESOURCE_EXHAUSTED: accumulated Creator branches")?;Ok(())
}

impl NativeSession{
    fn creator_configuration(&self)->Result<Value>{
        let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("creator")).ok_or("E_PERMISSION: the host has not granted native File Creator operations")?;
        let standalone=self.standalone_image_training_source().or_else(||self.standalone_geometry_training_source()).or_else(||self.standalone_animation_training_source()).or_else(||self.standalone_sound_training_source());
        let same_profile=standalone.as_ref().is_some_and(|profile|configuration["targets"].as_object().is_some_and(|targets|
            !targets.is_empty()&&targets.values().all(|target|target["derivatives"]==json!([profile]))));
        if configuration["executionAuthorized"]!=true||configuration["constructionGrant"]!=true||!self.compute||!self.edit||self.output_only||self.signing.is_none()||
            (!same_profile&&self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))){
            return Err("E_PERMISSION: actual E09 execution and separately granted host construction authority required".into());
        }
        for field in ["maximumCandidateBytes","materializationMemoryBytes","maximumEvidenceBytes","maximumInspectionBytes","maximumTasks"]{
            if configuration[field].as_u64().is_none_or(|value|value==0){return Err("E_RESOURCE: native Creator needs explicit bounded construction and independent inspection grants".into());}
        }
        // The signed task allowance is a maximum, not a population allocation.
        // Actual plan admission checks the task roster and current native budget.
        Ok(configuration.clone())
    }
    fn creator_profile(&self,b:&mut Budget<'_>)->Result<Value>{
        let id=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual E09 profile export")?.object.to_string();
        self.source.record("objects",&id,b)?.ok_or_else(||"E_INCOMPLETE: actual independently owned E09 profile".into())
    }
    pub(super) fn creator_child(&self,path:&Path,revision:&str,configuration:&Value,b:&mut Budget<'_>,extra:Option<&Value>)->Result<(NativeSession,memory::Reservation)>{
        let limits=call_limits(configuration,b,self.available_memory()?/2)?;
        let child_memory=limits.memory_bytes.checked_mul(2).filter(|bytes|*bytes<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: independent child source and execution workspace")?;
        let reserved=self.reserve_external(child_memory)?;let mut options=trust_options(&self.trust);
        options["compute"]=json!(true);options["edit"]=json!(false);options["revision"]=json!(revision);options["observedTime"]=json!(self.now);
        options["caller"]=json!("asterion-independent-construction-observer");options["budget"]=serde_json::to_value(&limits)?;options["budget"]["memory_bytes"]=json!(child_memory);
        if let Some(extra)=extra{for(key,value)in extra.as_object().ok_or("E_TYPE: exact clean successor host capability")?{options[key]=value.clone();}}
        options["accelerationQualifications"]=(*self.acceleration_qualifications).clone();
        let saved=b.limits.memory_bytes;b.limits.memory_bytes=saved.min(child_memory);
        let opened=NativeSession::open_metered(path,&options,b);b.limits.memory_bytes=saved;let session=opened?;
        if session.source.revision()!=revision{return Err("E_STALE: independently opened actual construction revision changed".into());}
        Ok((session,reserved))
    }
    pub(super) fn creator_call(&self,child:&NativeSession,request:&Value,configuration:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let limits=call_limits(configuration,b,child.available_memory()?)?;
        // The child's memory is already reserved by creator_child. The same
        // bounded grant applies to the actual invocation and all callbacks.
        let mut local=Budget::new(limits,&cancel);let result=child.invoke_metered(request,&mut local,cancel.clone());
        if result.is_err(){
            // Some trapped sandbox paths return no final total receipt. The
            // already admitted slice is a conservative debit, never zero.
            local.work=local.limits.work;local.read_bytes=local.limits.read_bytes;
            local.output_bytes=local.limits.output_bytes;local.branches=local.limits.branches;
        }
        let accounted=settle(&local,b);accounted?;result
    }
    pub(super) fn creator(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let configuration=self.creator_configuration()?;let operation=operative::field(q,"operation")?;
        if operation=="reviewPlanStatus"{return self.creator_plan_status(&configuration,b);}
        if !matches!(operation,"start"|"advance"|"inspect"|"preview"|"cancel"|"successorEvidence"|"acquiredConstructionEvidence"|"operativePublication"|"clinicalCandidateStudy"|"clinicalCandidatePanel"|"prepareClinicalCandidate"){return Err("E_OPERATION: native File Creator work operation".into());}
        let id=operative::field(q,"job")?;let work=Work::open(&configuration,id,!matches!(operation,"inspect"|"preview"|"successorEvidence"|"acquiredConstructionEvidence"|"operativePublication"|"clinicalCandidateStudy"))?;
        let current=work.load(self.source.namespace(),&self.trust,b)?;
        // Memory is appended by a separate owner session. An interrupted job
        // always resumes its original code and parameters after actual
        // memory-only equivalence checks, never the current model by accident.
        let restore=self.creator_experience_pin(current.as_ref(),b)?;
        let result=self.creator_frozen(&work,&configuration,q,current,b,cancel);
        if let Some(source)=restore{self.source=source;}
        result
    }
    fn creator_frozen(&mut self,work:&Work,configuration:&Value,q:&Value,current:Option<Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let operation=operative::field(q,"operation")?;let id=operative::field(q,"job")?;
        let scope=authority_scope(configuration)?;
        if current.as_ref().is_some_and(|state|state["schema"]!="asterion.native-creator/1"||state["scope"]!=scope||state["baseline"]!=self.source.revision()){
            return Err("E_REBASE_REQUIRED: actual Creator source, target or independent policy differs from its durable job".into());
        }
        if operation=="clinicalCandidatePanel"{
            let state=current.ok_or("E_UNAVAILABLE: exact actual Creator work")?;
            return self.creator_clinical_panel(work,configuration,&state,q,b,&cancel);
        }
        if operation=="clinicalCandidateStudy"{
            let state=current.ok_or("E_UNAVAILABLE: exact actual Creator work")?;
            return self.creator_clinical_candidate_study(work,configuration,&state,q,b,&cancel);
        }
        if operation=="preview"{
            let mut state=current.ok_or("E_UNAVAILABLE: actual native Creator job")?;
            if q.get("clinicalPanel").is_some(){
                // Preview still addresses the original signed private parent,
                // never a hypothetical child of the newly prepared candidate.
                if state["clinicalPreparation"]["privateSource"].is_object(){
                    state["candidate"]=state["clinicalPreparation"]["privateSource"].take();
                }
                return self.preview_clinical_panel(work,configuration,&state,q,b);
            }
            let candidate=&state["candidate"];
            if state["publication"]["published"]==true||candidate["state"]!="private_unpublished_candidate"||candidate["profile"]=="K07"{
                return Err("E_PERMISSION: an unpublished human-facing materialized candidate is required".into());
            }
            let namespace=operative::field(candidate,"namespace")?;
            let revision=operative::field(candidate,"revision")?;
            let path=Path::new(operative::field(candidate,"candidateFile")?);
            if path.parent()!=Some(work.root.as_path())||namespace==self.source.namespace()||
                target(configuration,&state["request"])?["namespace"]!=namespace{return Err("E_AUTHORITY: candidate preview escaped its frozen construction target".into());}
            let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: native candidate bound")?;
            let(hash,size)=store::digest_file(path,maximum,b)?;
            if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_STALE: candidate preview bytes differ from the frozen materialization".into());}
            // Discard the previous ephemeral preview before admitting a new
            // reader; never modify the registered/published file map or leases.
            self.candidate_preview=None;
            let (mut child,reservation)=self.creator_child(path,revision,configuration,b,Some(&json!({"compute":false,"edit":false,"caller":"private-candidate-inspection"})))?;
            let manifest=child.source.reader.manifest();
            if child.source.namespace()!=namespace||manifest.chunk_digest()?.to_string()!=candidate["manifestChunk"]||manifest.manifest.profile.map(|p|p.to_string())!=candidate["profile"].as_str().map(str::to_owned)||
                manifest.manifest.exports.get("asterion.profile").map(|v|v.object.to_string())!=candidate["object"].as_str().map(str::to_owned){
                return Err("E_INTEGRITY: preview reader differs from the exact candidate profile".into());
            }
            let mut result=json!({"namespace":namespace,"revision":revision,"object":candidate["object"],"profile":candidate["profile"],
                "hostView":true,"privateCandidate":true,"readOnly":true,"published":false});
            if let Some(preview)=creator_reopen_editable_body_preview(&child,&state,b)?{
                // Same object selection as the ordinary native mesh viewer;
                // do not touch the live Character or replace its profile root.
                if candidate["clinicalStudies"].is_object(){
                    // Keep the private inferred body inspectable without
                    // obscuring the actual model and the reviewed pair.
                    result["clinicalStudies"]=candidate["clinicalStudies"].clone();
                }else{
                    child.view_state["selected"]=json!({"object":preview["object"]});
                }
                result["editableBodyPreview"]=preview;
            }
            b.output(&result)?;b.check()?;
            drop(reservation);self.candidate_preview=Some(Box::new(child));return Ok(result);
        }
        if operation=="operativePublication"{
            if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"job"|"namespace"|"revision"|"derivative"|"budget"|"maximumReplyBytes"))){
                return Err("E_PERMISSION: operative publication readback accepts exact identities only".into());
            }
            let state=current.ok_or("E_UNAVAILABLE: exact actual Creator work")?;
            let namespace=operative::field(q,"namespace")?;NamespaceId::from_str(namespace)?;
            let revision=operative::field(q,"revision")?;Digest::from_str(revision)?;
            let derivative=operative::field(q,"derivative")?;let profile=Profile::parse(derivative)?;
            let target=target(configuration,&state["request"])?;
            if target["operativeReadbackGrant"]!=true||target["publicationGrant"]!=true||target["namespace"]!=namespace{
                return Err("E_PERMISSION: the host has not separately granted this operative publication observation".into());
            }
            let actual=&state["publication"];let candidate=&state["candidate"];
            if state["id"]!=id||state["phase"]!="complete"||actual["published"]!=true||
                state["request"]["derivative"]!=derivative||candidate["profile"]!=derivative||
                actual["namespace"]!=namespace||actual["revision"]!=revision||actual["path"]!=target["path"]||
                candidate["candidateSha256"]!=actual["sha256"]||candidate["candidateBytes"]!=actual["bytes"]||
                ["namespace","revision","object","manifestChunk"].into_iter().any(|key|candidate[key]!=actual[key])||
                state["targetFile"]["revision"]!=revision||state["targetFile"]["namespace"]!=namespace{
                return Err("E_EVIDENCE: exact completed independently admitted operative publication required".into());
            }
            admitted(&state,&configuration["evaluator"])?;
            let retained=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
            let _held=self.reserve_external(retained)?;
            let limit=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: exact operative publication workspace")?;
            let mut observed=b.with_memory_cap(limit,|b|self.creator_reopen_operative_publication(configuration,&state,profile,b))?;
            b.output(&observed)?;observed["budget"]=b.receipt();return Ok(observed);
        }
        if operation=="acquiredConstructionEvidence"{
            if configuration["constructionEvidenceReceiptGrant"]!=true||
                q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"job"|"namespace"|"revision"|"budget"|"maximumReplyBytes"))){
                return Err("E_PERMISSION: private independently granted acquired E08 evidence readback".into());
            }
            let state=current.ok_or("E_EVIDENCE: exact published Creator work is unavailable")?;
            e08_exact_acquired_publication(&state,id,q)?;
            admitted(&state,&configuration["evaluator"])?;
            let target=target(configuration,&state["request"])?;
            if target["namespace"]!=state["publication"]["namespace"]||target["path"]!=state["publication"]["path"]{
                return Err("E_STALE: acquired E08 proof target escaped its frozen publication grant".into());
            }
            let retained=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
            let _held=self.reserve_external(retained)?;
            let limit=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: exact Creator proof workspace")?;
            let mut proof=b.with_memory_cap(limit,|b|self.creator_e08_acquired_evidence(&state,b))?;
            b.output(&proof)?;proof["budget"]=b.receipt();return Ok(proof);
        }
        if operation=="successorEvidence"{
            if configuration["successor"]["behaviorProbeGrant"]!=true{
                return Err("E_PERMISSION: actual scoped independent successor evidence readback".into());
            }
            let state=current.ok_or("E_UNAVAILABLE: actual native Creator job")?;
            if !matches!(state["phase"].as_str(),Some("review"|"publication"|"registration"|"complete"))||
                state["request"]["derivative"]!="E09"||state["successor"]["changedProviderBehavior"].is_null(){
                return Err("E_PENDING: the independently scoped successor trial has not observed changed behavior and fresh production".into());
            }
            successor::validate_successor_admission(&state)?;
            let trials=state["successor"]["trials"].as_object().ok_or("E_INTEGRITY: actual successor evidence roster")?;
            let mut report=json!({"protocol":"asterion.native-successor-evidence/1","planDigest":state["planDigest"],
                "behavior":state["successor"]["changedProviderBehavior"],"actualTrialCount":trials.len(),
                "predecessorAbsent":state["successor"]["predecessorAbsent"],"seedExecutableAbsent":state["successor"]["seedExecutableAbsent"],
                "actualNewDerivativeConstruction":state["successor"]["actualNewDerivativeConstruction"],
                "trials":trials.iter().map(|(id,trial)|(id,json!({"produced":trial["produced"],"independentReview":trial["independentReview"],
                    "productionTrace":trial["productionTrace"],"actualRegisteredSources":trial["actualRegisteredSources"],
                    "heldOutOriginalRootClosure":trial["heldOutOriginalRootClosure"]}))).collect::<BTreeMap<_,_>>()});
            b.output(&report)?;report["budget"]=b.receipt();return Ok(report);
        }
        if operation=="inspect"{
            let mut observed=current.ok_or("E_UNAVAILABLE: actual native Creator job")?;
            self.creator_recover_publication(&configuration,&mut observed,b)?;
            self.creator_restore_view(&configuration,&mut observed,b,&cancel)?;
            return summary(&observed,configuration,b);
        }
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: actual E09 journal owner")?.clone();
        let mut state=if operation=="start"{
            let request=&q["request"];
            if let Some(profile)=self.standalone_image_training_source().or_else(||self.standalone_geometry_training_source()).or_else(||self.standalone_animation_training_source()).or_else(||self.standalone_sound_training_source()){
                if request["derivative"]!=profile||request["mode"]!="original"||request["acquisitionJob"].as_str().is_none(){
                    return Err("E_PERMISSION: standalone publication requires its actual same-profile acquired job".into());
                }
            }
            if request.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"target"|"derivative"|"identity"|"mode"|"objective"|"evidence"|"evidenceSelection"|"obligations"|"operation"|"reconstructionOperation"|"acquisitionJob"|"expectedAcquisitionRequest"|"seed"))){
                return Err("E_PERMISSION: a construction request may select semantics, never host paths, keys or policy".into());
            }
            let target=target(&configuration,request)?;let derivative=operative::field(request,"derivative")?;Profile::parse(derivative)?;
            let namespace=operative::field(target,"namespace")?;NamespaceId::from_str(namespace)?;
            if namespace==self.source.namespace()||target["derivatives"].as_array().is_none_or(|rows|!rows.iter().any(|value|value==derivative))||
                !matches!(request["mode"].as_str(),Some("original"|"reconstruction"))||request["identity"].as_str().is_none_or(str::is_empty)||
                request["objective"]["namespace"]!=namespace||request["objective"]["identity"]!=request["identity"]||request["evidence"].as_array().is_none()||
                request["obligations"]!=target["obligations"]||request["obligations"].as_array().is_none_or(Vec::is_empty)||target["preserve"].as_array().is_none(){
                return Err("E_PERMISSION: actual native construction scope differs from its exact owner target grant".into());
            }
            if request["objective"].as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"identity"|"identities"|"profile_contract"|"export_policy"|"goals"|"constraints"|"nativeInputs"|"existingFile"|"immutableEvidence"|"repair"|"original"|"collectionSource"))){
                return Err("E_PERMISSION: owned full-file construction receives only declared semantic objectives".into());
            }
            if request["acquisitionJob"].is_string()==request["operation"].is_string(){return Err("E_TYPE: choose one actual complete-file operation or one completed owned acquisition job".into());}
            let automatic=request["evidenceSelection"]=="automatic";
            if !request["evidenceSelection"].is_null()&&(!automatic||request["acquisitionJob"].is_string()||
                request["evidence"].as_array().is_none_or(|rows|!rows.is_empty())||target["reuseCandidate"].is_object()){
                return Err("E_PERMISSION: automatic evidence replaces manual input selection only for a new direct construction".into());
            }
            if let Some(expected)=request.get("expectedAcquisitionRequest").filter(|value|!value.is_null()){
                if !request["acquisitionJob"].is_string(){return Err("E_SCOPE: acquisition request binding requires its exact job".into());}
                Digest::from_str(expected.as_str().ok_or("E_TYPE: exact acquisition request digest")?)?;
            }
            if let Some(expected)=target["expectedRevision"].as_str(){Digest::from_str(expected)?;}
            let digest=operative::digest("native-creator-work-request",request)?;
            if let Some(mut current)=current{
                if current["requestDigest"]!=digest{return Err("E_CONFLICT: actual native Creator job was already assigned another request".into());}
                self.creator_recover_publication(&configuration,&mut current,b)?;self.creator_restore_view(&configuration,&mut current,b,&cancel)?;
                return summary(&current,configuration,b);
            }
            // The unsigned request digest identifies the invariant intent, not
            // the time a live lease happened to be available. The resolved
            // request is signed within the same durable work state and never
            // opportunistically reselected after interruption.
            let mut resolved=None;
            if automatic{
                let mut selected=request.clone();
                selected["evidence"]=json!(self.creator_select_automatic_evidence(configuration,target,request,b,&cancel)?);
                resolved=Some(selected);
            }
            let request=resolved.as_ref().unwrap_or(request);
            let(plan,plan_digest)=self.creator_plan(&configuration,request,b)?;
            let mut initial=json!({"schema":"asterion.native-creator/1","id":id,"owner":self.source.namespace(),"baseline":self.source.revision(),"scope":scope,
                "request":request,"requestDigest":digest,"planDigest":plan_digest,"plan":plan,"qualificationProtocol":downstream::PROTOCOL,
                "phase":if target["reuseCandidate"].is_object(){"retained"}else{"construction"},"sequence":0,"observations":[],"inspection":[],"attempt":0});
            self.creator_experience_assign(configuration,&mut initial,b)?;initial
        }else{current.ok_or("E_UNAVAILABLE: actual durable Creator job")?};
        let retained=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual Creator state retention")?;
        let _state=self.reserve_external(retained)?;let saved=b.limits.memory_bytes;
        b.limits.memory_bytes=saved.checked_sub(retained).filter(|memory|*memory>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: actual Creator state and next bounded phase")?;
        let changed=(||->Result<()>{
            if operation=="cancel"{
                // Stopping a known signed job does not reuse any of its
                // source grants, append learning memory or run pending work.
                // First acknowledge an exact already-durable publication;
                // it cannot be undone by cancellation or expired evidence.
                self.creator_recover_publication(configuration,&mut state,b)?;
                if state["publication"]["published"]!=true{state["phase"]=json!("cancelled");}
                else{self.creator_restore_view(configuration,&mut state,b,&cancel)?;}
                return work.save(&mut state,&key,configuration,b);
            }
            if operation=="prepareClinicalCandidate"{
                // The authenticated journal changes only after both approvals,
                // a fresh structural admission and byte-exact materialization.
                // No advance, learning, review or publication in this call.
                self.creator_prepare_clinical(work,configuration,&mut state,q,b,&cancel)?;
                return work.save(&mut state,&key,configuration,b);
            }
            if matches!(state["phase"].as_str(),Some("cancelled")){return Ok(());}
            if operation!="start"{self.creator_experience_anchor(work,configuration,&mut state,b)?;}
            if !state["experienceCapturePending"].is_null(){
                self.creator_experience_recover_capture(configuration,&mut state,b)?;
                work.save(&mut state,&key,&configuration,b)?;
            }
            if operation=="advance"&&state["experienceAssignment"]["publishMemory"]==true&&state["experienceCursor"].as_u64().unwrap_or(0)==0{
                // Reserve original/work partition membership under the real
                // owner CAS before any source observer or fitter can run.
                self.creator_experience_reservation(configuration,&mut state,b)?;
                work.save(&mut state,&key,&configuration,b)?;
                self.creator_experience_enroll(work,configuration,&mut state,b,&cancel)?;
                return work.save(&mut state,&key,&configuration,b);
            }
            if matches!(state["phase"].as_str(),Some("construction"|"fitting"|"assembly"|"retained")){
                self.creator_refresh_evidence_grants(configuration,&mut state,b)?;
            }
            self.creator_recover_publication(&configuration,&mut state,b)?;
            if operation=="advance"&&!matches!(state["phase"].as_str(),Some("complete"|"cancelled"|"rejected")){
                let mut before=self.creator_experience_before(&state,b)?;
                let original_limits=self.creator_experience_stage_grant(configuration,&state,b)?;
                let advanced=self.advance_creator(&work,&configuration,&mut state,b,&cancel);
                if let Some(limits)=original_limits{b.limits=limits;}
                if !before.is_null(){
                    before["outcomeResources"]=b.receipt();before["outcomeError"]=advanced.as_ref().err().map(|error|json!(error.to_string())).unwrap_or(Value::Null);
                    state["experienceCapturePending"]=before;
                    // This signed checkpoint retains the actual outcome and
                    // original counters even if subsequent projection or the
                    // memory append needs another resource grant.
                    work.save(&mut state,&key,&configuration,b)?;
                    self.creator_experience_recover_capture(configuration,&mut state,b)?;
                }
                if let Err(error)=advanced{work.save(&mut state,&key,&configuration,b)?;return Err(error);}
            }
            work.save(&mut state,&key,&configuration,b)?;
            if state["experienceAssignment"].is_null(){return Ok(());}
            if operation=="start"{
                self.creator_experience_anchor(work,configuration,&mut state,b)?;
                self.creator_experience_reservation(configuration,&mut state,b)?;
                work.save(&mut state,&key,&configuration,b)?;
            }
            self.creator_experience_enroll(work,configuration,&mut state,b,&cancel)?;
            work.save(&mut state,&key,&configuration,b)
        })();b.limits.memory_bytes=saved;changed?;summary(&state,configuration,b)
    }
    // This private handoff is neither ordinary preview compute nor a
    // Creator phase transition. The caller must bring an existing exact
    // independently bound owner clip; this adapter cannot issue one.
    fn creator_clinical_candidate_study(&self,work:&Work,configuration:&Value,state:&Value,q:&Value,
            b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        use sha2::{Digest as HashDigest,Sha256};
        const READ:&str="character.surface.read-retained-reconstructed-semantics";
        const CREATOR_READ:&str="character.surface.read-unaccepted-clinical-morphology";
        const CREATOR_SCHEMA:&str="asterion.creator-unaccepted-clinical-morphology/1";
        const CREATOR_STATE:&str="original-bound-editable-semantics-unaccepted";
        const CREATOR_DOMAIN:&str="K01-creator-unaccepted-clinical-observation/v1";
        const RECONCILE:&str="character.surface.reconcile-reconstructed-semantics";
        const SEMANTICS:&str="asterion.character-retained-reconstructed-semantics/1";
        let grant=&configuration["privateClinicalProducer"];
        if configuration["privateClinicalStudyGrant"]!=true||
            grant.as_object().is_none_or(|fields|fields.len()!=3)||
            q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                "method"|"operation"|"job"|"attachment"|"seed"|"view"|"budget"|"maximumReplyBytes"))){
            return Err("E_PERMISSION: private clinical study needs an explicit bounded Creator operating grant".into());
        }
        let producer_ns=operative::field(grant,"namespace")?;
        let producer_revision=operative::field(grant,"revision")?;
        let operation=operative::field(grant,"operation")?;
        NamespaceId::from_str(producer_ns)?;Digest::from_str(producer_revision)?;
        if !operation.strip_prefix("produce/drawing/").is_some_and(|label|!label.is_empty()){
            return Err("E_SCOPE: private clinical study needs the exact ordinary learned E01 drawing export".into());
        }
        let candidate=&state["candidate"];
        let ns=operative::field(candidate,"namespace")?;
        let revision=operative::field(candidate,"revision")?;
        if state["publication"]["published"]==true||state["request"]["derivative"]!="K01"||candidate["profile"]!="K01"||
            candidate["state"]!="private_unpublished_candidate"||self.source.namespace()==ns||producer_ns==ns||
            producer_ns==self.source.namespace()||target(configuration,&state["request"])?["namespace"]!=ns{
            return Err("E_PERMISSION: unpublished K01 materialization and separate independently granted E01 are required".into());
        }
        let path=Path::new(operative::field(candidate,"candidateFile")?);
        if path.parent()!=Some(work.root.as_path()){
            return Err("E_AUTHORITY: private clinical source escaped its exact job workspace".into());
        }
        let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: native candidate bound")?;
        let (hash,size)=store::digest_file(path,maximum,b)?;
        if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{
            return Err("E_STALE: candidate changed before the private clinical read".into());
        }
        let view=if q["view"].is_null(){None}else{
            Some(q["view"].as_str().filter(|v|matches!(*v,"fit"|"heldout"))
                .ok_or("E_TYPE: select an available original calibrated clinical perspective")?)
        };
        let instruction="Construct an editable clinical full-body character study using the selected Character Knowledge, measured morphology and available calibrated perspective.";
        if q["seed"].as_i64().is_none(){return Err("E_TYPE: exact private clinical drawing seed required".into());}
        let attachment=&q["attachment"];
        if attachment.as_object().is_none_or(|fields|fields.len()!=5)||
            attachment["method"]!="clipAttach"||attachment["namespace"]!=ns||attachment["revision"]!=revision||
            attachment["manifestChunk"]!=candidate["manifestChunk"]||!attachment["policy"].is_object(){
            return Err("E_PERMISSION: exact separately signed private K01 clinical clip is required".into());
        }
        let policy=&attachment["policy"];
        let chain=policy["leases"].as_array().filter(|entries|!entries.is_empty()&&entries.len()<=8)
            .ok_or("E_RESOURCE: bounded signed private clinical lease chain")?;
        let active=chain.iter().filter(|entry|entry["lease"]["id"]==policy["activeLease"]).collect::<Vec<_>>();
        let bindings=policy["bindings"].as_object().filter(|rows|rows.len()==1)
            .ok_or("E_PERMISSION: private clinical clip may bind only one original-bound read")?;
        let creator_observation=bindings.contains_key(CREATOR_READ);
        let read=if creator_observation{CREATOR_READ}else{READ};
        if view.is_some()&&!creator_observation{
            return Err("E_PERMISSION: calibrated learned perspectives require separately original-bound Creator camera observations".into());
        }
        if active.len()!=1||active[0]["lease"]["operations"]!=json!(["invoke"])||
            active[0]["lease"]["effects"].as_array().is_none_or(|effects|!effects.is_empty())||
            active[0]["lease"]["delegate"]!=false||active[0]["lease"]["caller"]!=producer_ns{
            return Err("E_PERMISSION: active clinical clip may invoke only for the exact nondelegating E01".into());
        }
        let binding=bindings.get(read).ok_or("E_PERMISSION: private clinical clip must bind an exact original-bound K01 read")?;
        let verifier_ns=operative::field(binding,"evaluatorNamespace")?;
        let verifier_revision=operative::field(&binding["witness"],"evaluator_revision")?;
        if [ns,producer_ns,self.source.namespace()].contains(&verifier_ns)||
            self.source_at(verifier_ns,verifier_revision)?.authority()!=AuthorityState::Authorized{
            return Err("E_AUTHORITY: the existing exact independent semantic conformance verifier is required".into());
        }
        let origin=self.source_at(producer_ns,producer_revision)?;
        if origin.authority()!=AuthorityState::Authorized||origin.manifest().manifest.profile!=Some(Profile::Executable(1)){
            return Err("E_AUTHORITY: exact authorized independent E01 was not pre-enrolled".into());
        }
        let producer_path=self.dependency_paths.get(producer_ns).ok_or("E_UNAVAILABLE: pinned E01 dependency file")?;
        let verifier_path=self.dependency_paths.get(verifier_ns).ok_or("E_UNAVAILABLE: pinned clinical verifier file")?;
        let options=json!({"dependencies":[{"path":path,"revision":revision},{"path":verifier_path,"revision":verifier_revision}],
            "compute":true,"edit":false,"caller":"private-character-clinical-study"});
        let (mut child,_memory)=self.creator_child(producer_path,producer_revision,configuration,b,Some(&options))?;
        if child.source.namespace()!=producer_ns||child.source.reader.manifest().chunk_digest()?!=origin.manifest().chunk_digest()?{
            return Err("E_STALE: isolated E01 mechanism closure changed".into());
        }
        let export=child.source.reader.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: authorized ordinary E01 drawing export")?;
        let node=child.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual E01 drawing mechanism")?;
        let contract:operative::contracts::Contract=serde_json::from_value(node["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!contract.inputs.contains_key("clinicalMorphologyAuto")||
            !contract.inputs.contains_key("clinicalMorphologySource")||view.is_some()&&!contract.inputs.contains_key("clinicalMorphologyView"){
            return Err("E_PERMISSION: private clinical producer must be the effect-free owned drawing mechanism".into());
        }
        let source=PackageSnapshot::new(child.source_at(ns,revision)?);
        if source.reader.authority()!=AuthorityState::Authorized||
            source.reader.manifest().manifest.profile.map(|p|p.to_string()).as_deref()!=Some("K01")||
            source.reader.manifest().chunk_digest()?.to_string()!=candidate["manifestChunk"]{
            return Err("E_STALE: isolated E01 did not reopen the exact signed private K01 candidate".into());
        }
        let profile_id=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: private K01 profile")?.object.to_string();
        let data=source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: actual K01 clinical source profile")?;
        let mut original_camera=None;
        let semantic_digest=if creator_observation{
            let scope=&data["payload"]["data"]["creatorClinicalObservation"];
            let preview=&data["payload"]["data"]["creatorEditableBodyPreview"];
            let actual=&state["fitting"]["fittedKnowledge"]["character.measuredMetricSurface"]["value"]["editableSemanticObservation"];
            if scope["schema"]!=CREATOR_SCHEMA||scope["operation"]!=read||scope["state"]!=CREATOR_STATE||
                scope["officialCharacterRepresentation"]!=false||scope["empiricalAcceptance"]!=false||
                actual["state"]!=CREATOR_STATE||actual["retainedCanonicalSemantics"]!=false||
                actual["empiricalAcceptance"]!=false||actual["editableBodyDigest"]!=preview["editableBodyDigest"]||
                !source.reader.manifest().manifest.exports.contains_key(read){
                return Err("E_EVIDENCE: exact unaccepted Creator observation and distinct private clinical read are required".into());
            }
            let object=operative::field(scope,"object")?;
            if SemanticId::from_str(object)?.namespace.to_string()!=ns{
                return Err("E_AUTHORITY: private clinical observation record belongs to a different file".into());
            }
            let available=b.limits.memory_bytes.min(child.available_memory()?);
            let held=crate::native_program::value_bytes(&data,available,0)?;
            let remaining=available.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: exact private clinical profile and observation")?;
            let record=b.with_memory_cap(remaining,|b|source.record("objects",object,b))?
                .ok_or("E_UNAVAILABLE: actual original-bound private clinical observation record")?;
            let (live,encoded)=crate::native_program::canonical_extent(&record["payload"],remaining,0)?;
            if live.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>remaining){
                return Err("E_RESOURCE_EXHAUSTED: exact private clinical observation digest scratch".into());
            }
            b.charge(encoded.checked_mul(4).ok_or("E_LIMIT: exact private clinical observation digest")?,0)?;
            if record["type"]!="character:unaccepted-original-semantic-observation"||record["payload"]!=actual["report"]||
                scope["digest"]!=operative::digest(CREATOR_DOMAIN,&record["payload"])?{
                return Err("E_INTEGRITY: reopened clinical semantics differ from the actual measured Creator fit".into());
            }
            if let Some(role)=view{
                let pair=&record["payload"]["creatorClinicalCameras"];
                let camera=&pair[role];
                if pair["schema"]!="asterion.native-clinical-camera-pair/1"||pair["sourcePixelsIncluded"]!=false||
                    pair["anatomicalViewLabelsAsserted"]!=false||pair["fit"]["capture"]==pair["heldout"]["capture"]||
                    camera["projection"].as_array().is_none_or(|rows|rows.len()!=3)||
                    camera["capture"].as_str().is_none_or(|capture|capture.is_empty()){
                    return Err("E_EVIDENCE: exact separately measured and distinct original clinical camera is unavailable".into());
                }
                original_camera=Some(json!({"schema":pair["schema"],"view":role,"capture":camera["capture"],
                    "minimumObservedRaySeparationSine":pair["minimumObservedRaySeparationSine"],
                    "sensorExtent":camera["sensorExtent"],"projection":camera["projection"],
                    "anatomicalViewLabelsAsserted":false}));
            }
            operative::field(scope,"digest")?.to_owned()
        }else{
            let semantics=&data["payload"]["data"]["retainedReconstructedSemantics"];
            if semantics["schema"]!=SEMANTICS||semantics["read"]!=READ||!source.reader.manifest().manifest.exports.contains_key(READ)||
                data["payload"]["data"]["mandatoryReconciliation"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==RECONCILE)){
                return Err("E_UNAVAILABLE: private K01 lacks the enrolled original-bound reconciliation provider".into());
            }
            let record=source.record("objects",operative::field(semantics,"record")?,b)?
                .ok_or("E_UNAVAILABLE: private K01 clinical semantic record is missing")?;
            let retained=&record["payload"]["correspondence"];
            if retained["schema"]!=SEMANTICS||retained["state"]!="retained-original-bound-correspondence"||
                retained["body"]["geometry"]["role"]!="original-bound-editable-native-body-geometry"{
                return Err("E_UNAVAILABLE: private K01 has no actual owner-reconciled original-bound morphology".into());
            }
            operative::field(retained,"digest")?.to_owned()
        };
        Digest::from_str(&semantic_digest)?;
        let policy_bytes=crate::native_program::value_bytes(policy,b.limits.memory_bytes,0)?;
        b.charge(policy_bytes.checked_mul(128).and_then(|n|n.checked_add(6_400_000u64*chain.len()as u64))
            .ok_or("E_LIMIT: private clinical signed policy verification")?,0)?;
        let attached=child.attach_clip(attachment,cancel.clone())?;
        if attached["attached"]!=true||attached["receiverUnchanged"]!=true||attached["namespace"]!=ns||attached["revision"]!=revision||
            attached["recipient"]!=json!({"namespace":producer_ns,"revision":producer_revision}){
            return Err("E_AUTHORITY: private clinical clip resolved to another owner or receiver".into());
        }
        let mut request=json!({"operation":operation,"revision":producer_revision,"inputs":{"instruction":instruction,
            "seed":q["seed"],"revision":producer_revision,"namespace":producer_ns,"task":{},"selection":null,
            "deterministic":true,"nativeInputs":{},"nativeConstruction":null,"nativeProtection":null,
            "characterSources":[],"characterSelections":[],"themeSource":null,"themeSelection":null,
            "styleKnowledgeSource":null,"styleSelection":null,"nativeReferenceMode":"reconstruction",
            "nativeDrawing":null,"drawingConstraints":[],"editableParameters":null,"protectedFeatures":[],
            "styleSource":null,"authorityChecks":[],"visibilityChecks":[],"nativeCharacterMark":null,
            "clinicalMorphology":null,"clinicalMorphologyAuto":true,"clinicalMorphologySource":{
                "namespace":ns,"revision":revision,"operation":read,"lease":attached["lease"],
                "lease_epoch":attached["lease_epoch"],"generation":attached["generation"]}}});
        if let Some(role)=view{request["inputs"]["clinicalMorphologyView"]=json!(role);}
        let mut actual=self.creator_call(&child,&request,configuration,b,cancel)?;
        child.check_output_retention(&actual["dependencies"],"local",cancel)?;
        if actual["namespace"]!=producer_ns||actual["revision"]!=producer_revision||actual["receipt"].is_null()||
            actual["validatedPure"]!=true||actual["acquisitionGranted"]!=false{
            return Err("E_INTEGRITY: private clinical output lost its actual enrolled E01 invocation".into());
        }
        let result=actual.as_object_mut().and_then(|data|data.remove("result")).ok_or("E_INCOMPLETE: actual clinical drawing result")?;
        let construction_id=operative::field(&result,"construction")?;
        let objects=result["objects"].as_array().ok_or("E_INCOMPLETE: actual clinical editable objects")?;
        let matches=objects.iter().filter(|row|row["id"]==construction_id&&row["type"]=="owned:E01-construction").collect::<Vec<_>>();
        let payload=matches.first().map(|value|&value["payload"]).unwrap_or(&Value::Null);
        let evidence=&payload["clinicalMorphologyEvidence"];
        let decoder=&payload["clinicalDecoderBinding"];
        if result["state"]!="unaccepted-candidate"||matches.len()!=1||
            evidence["source"]!=json!({"namespace":ns,"revision":revision,"operation":read})||
            evidence["actualMorphology"]["semanticDigest"]!=semantic_digest||
            evidence["selectionAuthority"]!=(if creator_observation{"exact-unaccepted-creator-original-observation"}
                else{"exact-retained-K01-eligible-original-roster"})||
            evidence["independentlyOriginatedArtworkVerified"]!=false||
            original_camera.as_ref().is_some_and(|camera|camera!=&evidence["cameraProvenance"])||
            decoder["namespace"]!=producer_ns||decoder["revision"]!=producer_revision||
            payload["independentAnatomyAppearanceAcceptance"]!="pending"{
            return Err("E_INCOMPLETE: learned drawing did not retain the exact private Character and operator lineage".into());
        }
        let artifact=result["artifacts"].as_array().filter(|rows|rows.len()==1).map(|rows|&rows[0])
            .ok_or("E_INCOMPLETE: one actual clinical PNG")?;
        if artifact["mime"]!="image/png"||artifact["construction"]!=construction_id{
            return Err("E_INTEGRITY: clinical PNG escaped its actual editable construction".into());
        }
        let octets=artifact["bytes"]["nativeBytes"].as_array().filter(|data|data.len()>=8)
            .ok_or("E_INCOMPLETE: actual clinical PNG bytes were not retained")?;
        let mut digest=Sha256::new();
        for (index,row) in octets.iter().enumerate(){
            if index%65536==0{b.charge(u64::try_from((octets.len()-index).min(65536))?,0)?;b.check()?;}
            let byte=u8::try_from(row.as_u64().ok_or("E_TYPE: clinical PNG octet")?)?;
            if index<8&&byte!=b"\x89PNG\r\n\x1a\n"[index]{return Err("E_INTEGRITY: actual clinical PNG signature".into());}
            digest.update([byte]);
        }
        if artifact["sha256"]!=format!("{:x}",digest.finalize())||
            store::digest_file(path,maximum,b)?!=(hash.clone(),size){
            return Err("E_INTEGRITY: actual clinical PNG or private candidate bytes changed".into());
        }
        let lineage=json!({"namespace":ns,"revision":revision,"manifestChunk":candidate["manifestChunk"],
            "candidateSha256":hash,"semanticDigest":semantic_digest});
        let answer=json!({"schema":"asterion.native-creator-private-clinical-study/1","job":state["id"],
            "sourceCandidate":lineage,"producer":{"namespace":producer_ns,"revision":producer_revision,"operation":operation},
            "nativeReceipt":actual["receipt"],"result":result,"cameraProvenance":original_camera,"canonicalPublication":false,
            "candidateMutated":false,"independentAnatomicalAndArtisticAcceptance":"pending"});
        b.output(&answer)?;b.check()?;
        Ok(answer)
    }

    fn advance_creator(&mut self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let(plan,digest)=self.creator_plan(configuration,&state["request"],b)?;
        if state["planDigest"]!=digest||state["plan"]!=plan{return Err("E_STALE: actual independent frozen construction plan changed".into());}
        match operative::field(state,"phase")?{
            "retained"=>{self.creator_prepare_retained(configuration,state,b,cancel)?;},
            "construction"=>{self.creator_source(work,configuration,state,b,cancel)?;
                if state["phase"]!="rejected"{state["phase"]=json!(if state["native"].is_object(){"materialization"}else{"fitting"});}},
            "fitting"=>{self.creator_fit(work,configuration,state,b,cancel)?;},
            "assembly"=>{self.creator_source(work,configuration,state,b,cancel)?;
                if state["native"].is_object()&&state["phase"]!="rejected"{state["phase"]=json!("materialization");}},
            "materialization"=>{
                self.creator_materialize(work,configuration,state,b,cancel)?;
                if state["candidate"]["privateClinicalDraft"]==true{
                    // End this publication attempt. Private study operations
                    // read the preserved signed fit without advancing the job.
                    state["phase"]=json!("rejected");
                    state["pending"]=json!({"missingRole":"character.clinical","nativeProfileValid":false,
                        "privatePanelAvailableForConstruction":true,"canonicalMutation":false,
                        "reason":"The original-bound fit is private. Construct and independently review its first clinical views before a separate complete candidate."});
                }else{state["phase"]=json!("inspection");}
            },
            "inspection"=>{self.creator_inspect(configuration,state,b,cancel)?;},
            "verification"=>{self.creator_task(configuration,state,b,cancel)?;},
            "succession"=>{self.creator_successor(configuration,state,b,cancel)?;},
            "review"=>{
                self.creator_review(configuration,state,b,cancel)?;
                if admitted(state,&configuration["evaluator"]).is_ok(){state["phase"]=json!("publication");}
                else if state["retainedCandidate"]==true&&state["downstreamCaseExposure"].as_object().is_none_or(|rows|rows.is_empty()){
                    // Reuse is an independently measured proposal, never a
                    // trusted old status. A failed current obligation starts
                    // actual selective repair with the already observed
                    // originals, retaining the negative independent result.
                    state["retainedAdmission"]=json!({"candidate":state["candidate"],"review":state["review"],"receipt":state["reviewReceipt"],"successor":state["successor"],"accepted":false});
                    for field in ["native","candidate","candidateDigest","closure","review","reviewSummary","reviewReceipt","inspectionPages","inspectionCursor","successor","successorSummary","successorSuite","successorProgress","successorAdvances"]{state[field]=Value::Null;}
                    state["observations"]=json!([]);state["inspection"]=json!([]);state["retainedCandidate"]=json!(false);state["phase"]=json!("fitting");
                }else{state["phase"]=json!("rejected");state["pending"]=json!("The actual independently reviewed candidate did not satisfy every mandatory obligation.");}
            },
            "publication"=>{
                let result=self.creator_publish(configuration,state,b,cancel)?;
                if result["published"]!=true||result["revision"]!=state["candidate"]["revision"]{return Err("E_INTEGRITY: actual publication result changed admitted target".into());}
                state["publication"]=result;state["phase"]=json!("registration");
            },
            "registration"=>{
                self.creator_restore_view(configuration,state,b,cancel)?;
            },
            _=>return Err("E_INTEGRITY: unknown native Creator durable phase".into()),
        }Ok(())
    }

    fn creator_restore_view(&mut self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if state["publication"]["published"]!=true{return Ok(());}
        let publication=&state["publication"];let namespace=operative::field(publication,"namespace")?;let revision=operative::field(publication,"revision")?;
        let target=target(configuration,&state["request"])?;
        let character=state["request"]["derivative"]=="K01";
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: actual constructed view lease book")?.generation();
        if self.registered_views.get(namespace).is_some_and(|view|view.source.revision()==revision)&&state["targetFile"]["generation"]==generation&&
            (!character||state["targetFile"]["verifiedCharacterIdentity"]==state["request"]["identity"]){
            state["phase"]=json!("complete");return Ok(());
        }
        let mut envelope=trust_options(&self.trust);
        for field in ["namespace","revision","object","manifestChunk"]{envelope[field]=publication[field].clone();}
        envelope["path"]=target["path"].clone();envelope["signingKeyFile"]=target["signingKeyFile"].clone();
        envelope["construct"]=json!(true);envelope["edit"]=json!(true);envelope["registrationGrant"]=json!(true);envelope["title"]=state["request"]["identity"].clone();
        if character{envelope["expectedCharacterIdentity"]=state["request"]["identity"].clone();}
        envelope["budget"]=serde_json::to_value(&b.limits)?;
        let registered=self.register_constructed(&envelope,b,cancel.clone())?;
        if registered["namespace"]!=publication["namespace"]||registered["revision"]!=publication["revision"]||
            (character&&registered["verifiedCharacterIdentity"]!=state["request"]["identity"]){
            return Err("E_STALE: actual created-file native view changed identity".into());
        }
        state["targetFile"]=registered;state["phase"]=json!("complete");Ok(())
    }
}

#[cfg(test)]mod future_admission{
    use super::*;
    #[test]fn acquired_e08_readback_rejects_replaced_target_or_non_acquired_publication(){
        let namespace=NamespaceId::mint().unwrap().to_string();
        let revision="aa".repeat(32);let sha="bb".repeat(32);let object="profile";let manifest="cc".repeat(32);
        let q=json!({"namespace":namespace,"revision":revision});
        let mut state=json!({"id":"creator","phase":"complete","retainedCandidate":false,"request":{"derivative":"E08","acquisitionJob":"actual"},
            "publication":{"published":true,"namespace":namespace,"revision":revision,"sha256":sha,"bytes":42,"object":object,"manifestChunk":manifest},
            "candidate":{"profile":"E08","namespace":namespace,"revision":revision,"candidateSha256":sha,"candidateBytes":42,"object":object,"manifestChunk":manifest},
            "targetFile":{"namespace":namespace,"revision":revision}});
        assert!(e08_exact_acquired_publication(&state,"creator",&q).is_ok());
        assert!(e08_exact_acquired_publication(&state,"other",&q).is_err());
        let mut substituted=q.clone();substituted["revision"]=json!("dd".repeat(32));assert!(e08_exact_acquired_publication(&state,"creator",&substituted).is_err());
        state["request"]["acquisitionJob"]=Value::Null;assert!(e08_exact_acquired_publication(&state,"creator",&q).is_err());
    }

    #[test]fn direct_creator_requests_cannot_retarget_an_exact_granted_canonical_identity(){
        let configuration=json!({"targets":{"character":{"canonicalIdentity":"CH000042"},"original":{}}});
        assert!(target(&configuration,&json!({"target":"character","identity":"CH000042"})).is_ok());
        assert!(target(&configuration,&json!({"target":"character","identity":"CH000043"})).is_err());
        assert!(target(&configuration,&json!({"target":"character","identity":null})).is_err());
        assert!(target(&configuration,&json!({"target":"original","identity":"local creation"})).is_ok());
    }
    #[test]fn a_claimed_successor_without_actual_new_derivative_authorship_is_not_admitted(){
        let mut state=json!({"request":{"derivative":"E09","obligations":["profile_valid"]},"candidateDigest":"candidate","candidate":{"revision":"revision","candidateSha256":"bytes"},
            "review":{"verifier":"independent","independent":true,"candidateDigest":"candidate","candidateRevision":"revision","candidateSha256":"bytes","witnesses":{"profile_valid":{"verdict":"true"}}}});
        assert!(admitted(&state,&json!({"revision":"independent"})).is_err());
        state["successor"]=json!({"complete":true});assert!(admitted(&state,&json!({"revision":"independent"})).is_err());
        state["review"]["candidateSha256"]=json!("another-file");assert!(admitted(&state,&json!({"revision":"independent"})).is_err());
    }
    #[test]fn refreshed_evidence_leases_cannot_retarget_a_durable_creator_authority(){
        let mut grant=json!({"evidence":{"one":{"resource":{"namespace":"owner","revision":"original","object":"input","lease":"old","lease_epoch":1,"generation":1}}},"targets":{}});
        let original=authority_scope(&grant).unwrap();grant["evidence"]["one"]["resource"]["lease"]=json!("renewed");
        assert_eq!(authority_scope(&grant).unwrap(),original);grant["evidence"]["one"]["resource"]["revision"]=json!("replacement");
        assert_ne!(authority_scope(&grant).unwrap(),original);
    }
    #[test]fn every_granted_obligation_and_every_reported_witness_must_pass_for_actual_candidate_bytes(){
        let mut state=json!({"request":{"derivative":"K04","obligations":["profile_valid","independent_style_study"]},"candidateDigest":"actual-candidate",
            "candidate":{"revision":"actual-revision","candidateSha256":"actual-bytes"},"plan":{"tasks":[]},"review":{"verifier":"frozen-reviewer","independent":true,
                "candidateDigest":"actual-candidate","candidateRevision":"actual-revision","candidateSha256":"actual-bytes","witnesses":{"profile_valid":{"verdict":"true"}}}});
        let evaluator=json!({"revision":"frozen-reviewer"});assert!(admitted(&state,&evaluator).is_err());
        state["review"]["witnesses"]["independent_style_study"]=json!({"verdict":"unknown"});assert!(admitted(&state,&evaluator).is_err());
        state["review"]["witnesses"]["independent_style_study"]=json!({"verdict":"true"});assert!(admitted(&state,&evaluator).is_ok());
        // The deliberately isolated legacy witness fixture has a frozen
        // empty task frontier. Current Knowledge creation also requires a
        // real downstream consumer; an affirmative reviewer alone cannot
        // manufacture this or supply a missing durable plan.
        state["qualificationProtocol"]=json!(downstream::PROTOCOL);assert!(admitted(&state,&evaluator).is_err());
        state["qualificationProtocol"]=Value::Null;
        let plan=state["plan"].take();assert!(admitted(&state,&evaluator).is_err());state["plan"]=plan;
        state["review"]["candidateSha256"]=json!("substituted-bytes");assert!(admitted(&state,&evaluator).is_err());
        state["review"]["candidateSha256"]=json!("actual-bytes");
        state["review"]["witnesses"]["retained_geometry"]=json!({"verdict":"false"});assert!(admitted(&state,&evaluator).is_err());
    }
}
