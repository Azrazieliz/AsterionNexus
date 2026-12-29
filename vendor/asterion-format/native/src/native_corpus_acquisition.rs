//! Actual E09 topology -> original-source curriculum -> native optimization ->
//! independent full-file construction. This host effect only checkpoints an
//! unaccepted candidate; existing verification/publication remains mandatory.
use super::*;
use crate::owned_training::{AcquisitionContext,SampleBatch};
use super::learning_cycle::Work;

#[path="native_corpus_assets.rs"]mod assets;
#[path="native_nexus_corpus.rs"]mod nexus;
#[path="native_corpus_prepared_cache.rs"]mod prepared_cache;
#[path="native_corpus_consumption.rs"]mod consumption;
#[path="native_acquisition_schedule.rs"]mod scheduling;
#[path="owned_corpus_domain_growth.rs"]mod domain_growth;
#[path="sound_replay_focus.rs"]mod sound_replay_focus;
#[path="owned_geometry_lab_focus.rs"]mod geometry_lab_focus;
#[path="animation_replay_focus.rs"]mod animation_replay_focus;

/// The original file-owned provider result stays intact. A separately
/// verified host growth/retention proposal, when present, is the operative
/// graph. It remains in the same authenticated private CURRENT state.
pub(super) fn effective_proposal(state:&Value)->&Value{
    state.get("operativeArchitectureProposal").filter(|v|v.is_object())
        .unwrap_or(&state["proposal"]["result"]["architectureProposal"])
}

// A pause is a private journal decision, not a phase or an altered curriculum.
fn acquisition_status(state:&Value)->Result<&'static str>{
    match (operative::field(state,"phase")?,state.get("paused")){
        ("complete",None|Some(Value::Bool(false)))=>Ok("complete"),
        ("cancelled",None|Some(Value::Bool(false)))=>Ok("cancelled"),
        ("rejected",None|Some(Value::Bool(false)))=>Ok("rejected"),
        ("proposal"|"acquisition"|"fitting"|"assembly",None|Some(Value::Bool(false)))=>Ok("active"),
        ("proposal"|"acquisition"|"fitting"|"assembly",Some(Value::Bool(true)))=>Ok("paused"),
        _=>Err("E_INTEGRITY: unknown native corpus-acquisition lifecycle".into()),
    }
}

fn summary(state:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=json!({"protocol":"asterion.native-corpus-acquisition/1","job":state["id"],"sourceNamespace":state["owner"],
        "sourceRevision":state["baseline"],"phase":state["phase"],"status":acquisition_status(state)?,
        "sequence":state["sequence"],"derivative":state["request"]["derivative"],
        "targetNamespace":state["request"]["namespace"],"progress":state["progress"],"pending":state["pending"],"candidateReady":state["phase"]=="complete",
        "canonicalWrite":false,"accepted":false,"qualityVerified":false,"sealedTruthConsumed":false});
    if let Some(lineage)=state.get("incrementalLineage"){result["incrementalLineage"]=lineage.clone();}
    if let Some(seed)=state.get("seedInitialization"){result["seedInitialization"]=seed.clone();}
    if let Some(transfer)=state.get("visualFoundationLineage"){result["visualFoundationLineage"]=transfer.clone();}
    if let Some(retention)=state.get("topologyRetention"){result["topologyRetention"]=retention.clone();}
    if let Some(reason)=state.get("specialistCapacityDeferred"){result["specialistCapacityDeferred"]=reason.clone();}
    if let Some(growth)=state.get("specialistGrowthLineage"){
        result["specialistCapacityGrowth"]=json!({"actualDeclaredParameters":growth["actualDeclaredParameters"],"previousDeclaredParameters":growth["previousDeclaredParameters"],
            "target":growth["target"],"family":growth["family"],"growthKind":growth["growthKind"],
            "sparseCourse":growth["sparseCourse"],"branchMasterAndMomentBytes":growth["branchMasterAndMomentBytes"],"branchOperationEstimate":growth["branchOperationEstimate"],"qualityVerified":false});
    }
    if matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02")){
        if let Some(fields)=effective_proposal(state)["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"].as_object(){
            let markers=["latentSubpixelDecoder","latentDetailEndpoint","independentDetailFlow","detailConditionCourse","detailSemanticCondition","detailRadianceEndpoint","subjectPartitionFields","globalSceneGrid",
                "hierarchicalCoarseVelocity","hierarchicalFineVelocity","ordinaryCompositionControls","spatialRefinementCourse","detailGlobalCoordinates"].into_iter()
                .filter_map(|name|fields.get(name).map(|value|(name.to_owned(),value.clone()))).collect::<serde_json::Map<_,_>>();
            result["visualCurriculum"]=Value::Object(markers);
            if fields.get("detailSemanticCondition").is_some(){
                result["visualCurriculum"]["detailSemanticContextAcquired"]=json!(
                    crate::owned_artwork_corpus::stochastic_detail::eligible(&state["consumedCorpus"]["semanticDetailTeacher"],
                        &state["incrementalLineage"]["retainedSemanticDetailTeacher"],&state["acquisitionCheckpoint"]).is_some());
            }
            if fields.get("detailGlobalCoordinates").is_some(){
                result["visualCurriculum"]["detailGlobalCoordinatesAcquired"]=json!(
                    crate::owned_artwork_corpus::stochastic_detail::position_publication(&state["consumedCorpus"]["globalDetailPositionTeachers"],
                        &state["incrementalLineage"]["retainedGlobalDetailPositionTeachers"],&state["acquisitionCheckpoint"]).is_some());
            }
        }
    }
    if state["request"]["derivative"]=="E05"{
        if let Some(edition)=effective_proposal(state)["architecture"]["source"]["soundCapacityEdition"].as_str(){
            result["soundCurriculum"]=json!(edition);
        }
    }
    b.output(&result)?;result["budget"]=b.receipt();Ok(result)
}

/// The sibling is a real signed, completed E01 numerical job under this same
/// Creator revision and target identity. It is not a user-provided parameter
/// bank, private file path, or a request to publish another candidate.
pub(super) fn artwork_inheritance_pending(state:&Value)->bool{
    state["phase"]=="proposal"&&state["request"].get("incrementalParent").is_some()&&state["incrementalLineage"]["prepared"]!=true
}
fn incremental_parent<'a>(request:&'a Value,job:&str)->Result<Option<&'a Value>>{
    let Some(parent)=request.get("incrementalParent")else{return Ok(None)};
    if !matches!(request["derivative"].as_str(),Some("E01"|"E02"|"E03"|"E04"|"E05"))||request["mode"]!="original"||parent.as_object().is_none_or(|m|m.len()!=2||m.keys().any(|k|!matches!(k.as_str(),"job"|"requestDigest"))){
        return Err("E_PERMISSION: exact incremental Artwork predecessor only".into());
    }
    let id=operative::field(parent,"job")?;Digest::from_str(operative::field(parent,"requestDigest")?)?;
    if id==job||id.len()>128||id.is_empty()||!id.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'-'|b'_')){return Err("E_PERMISSION: exact distinct Artwork predecessor job".into());}
    Ok(Some(parent))
}
fn check_parent_identity(previous:&Value,current:&Value,reference:&Value,enrollment_successor:bool)->Result<()> {
    if previous["schema"]!="asterion.native-corpus-acquisition/1"||previous["id"]!=reference["job"]||
        previous["requestDigest"]!=reference["requestDigest"]||previous["owner"]!=current["owner"]||
        (previous["baseline"]!=current["baseline"]&&!enrollment_successor)||
        previous["phase"]!="complete"||previous["request"]["derivative"]!=current["request"]["derivative"]||previous["request"]["namespace"]!=current["request"]["namespace"]||
        previous["request"]["identity"]!=current["request"]["identity"]||previous["request"]["architectureOperation"]!=current["request"]["architectureOperation"]||
        previous["request"]["acquisitionOperation"]!=current["request"]["acquisitionOperation"]||
        previous["acquisition"]["result"]["complete"]!=true||previous["acquisitionCheckpoint"]["step"]!=effective_proposal(previous)["acquisition"]["steps"]||
        previous["acquisitionCheckpoint"]["step"].as_u64().is_none_or(|n|n==0){return Err("E_EVIDENCE: exact completely acquired Artwork predecessor is unavailable".into());}
    Ok(())
}
/// The numerical journal retains its historical source pin. Only a
/// separately authenticated enrollment-only successor can rebind the
/// unchanged architecture topology to the current source edition.
fn retained_parent_proposal<'a>(prior:&'a Value,current:&Value)->Result<std::borrow::Cow<'a,Value>>{
    let proposal=effective_proposal(prior);
    if prior["baseline"]==current["baseline"]{return Ok(std::borrow::Cow::Borrowed(proposal));}
    let receipt=&current["incrementalLineage"]["enrollmentSuccessor"];
    let spatial=receipt["schema"]==crate::owned_spatial_enrollment::RECEIPT&&matches!(prior["request"]["derivative"].as_str(),Some("E03"|"E04"));
    if (!spatial&&receipt["schema"]!="asterion.verified-image-source-enrollment/1")||
        receipt["actualSourceTopologyUnchanged"]!=true||receipt["checkpointTransferred"]!=false||
        receipt["parentRevision"]!=prior["baseline"]||receipt["successorRevision"]!=current["baseline"]||
        proposal["architecture"]["source"]["revision"]!=prior["baseline"]{
        return Err("E_INTEGRITY: only exact source enrollment succession may rebind the retained proposal".into());
    }
    let mut rebound=proposal.clone();
    rebound["architecture"]["source"]["revision"]=current["baseline"].clone();
    if spatial&&prior["request"]["derivative"]=="E03"{
        let source=&mut rebound["architecture"]["source"];
        let curriculum=&receipt["enrollment"]["exactChangedCurriculum"];
        let reference=curriculum==crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER;
        let articulated=reference||curriculum==crate::owned_geometry_articulated_hierarchy::MARKER;
        if source["nativeSourceBriefTraining"]!="actual-authored-and-measured-surface-brief/7"||
            (!articulated&&curriculum!=crate::owned_geometry_hierarchy::MARKER)||
            source.get("nativeArticulatedReferenceTraining").is_some(){
            return Err("E_INTEGRITY: exact geometry source curriculum predecessor".into());
        }
        if source.get("nativeHierarchyTraining").is_none(){
            source["nativeHierarchyTraining"]=json!(crate::owned_geometry_hierarchy::MARKER);
        }else if !articulated||source["nativeHierarchyTraining"]!=crate::owned_geometry_hierarchy::MARKER{
            return Err("E_INTEGRITY: actual retained hierarchy predecessor".into());
        }
        if articulated{
            if source["nativeRiggedSurfaceTraining"]!="actual-original-bind-palette/2"{return Err("E_INTEGRITY: actual retained bind palette".into());}
            if source.get("nativeArticulatedHierarchyTraining").is_none(){
                source["nativeArticulatedHierarchyTraining"]=json!(crate::owned_geometry_articulated_hierarchy::MARKER);
            }else if !reference||source["nativeArticulatedHierarchyTraining"]!=crate::owned_geometry_articulated_hierarchy::MARKER{
                return Err("E_INTEGRITY: exact retained articulated hierarchy".into());
            }
        }
        if reference{
            if source["nativeReferenceSurfaceTraining"]!="actual-image-conditioned-native-surface/1"{return Err("E_INTEGRITY: actual retained reference heads".into());}
            source["nativeArticulatedReferenceTraining"]=json!(crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER);
        }
    }else if spatial{
        let profile=&mut rebound["architecture"]["source"]["animationProfile"];
        let label=operative::field(profile,"id")?.to_owned();
        let curriculum=&receipt["enrollment"]["exactChangedCurriculum"];
        let translation=curriculum==crate::owned_spatial_translation::MARKER;
        let fresh_rotation=label.ends_with(crate::owned_animation_corpus::appearance_memory::FAMILY_SUFFIX)&&profile.get("nativeSpatialMotion").is_none();
        let retained_rotation=label.ends_with(crate::owned_spatial_rotation::SUFFIX)&&profile["nativeSpatialMotion"]==crate::owned_spatial_rotation::MARKER;
        if fresh_rotation&&(translation||curriculum==crate::owned_spatial_rotation::MARKER){
            profile["id"]=json!(format!("{label}{}",crate::owned_spatial_rotation::SUFFIX));
            profile["nativeSpatialMotion"]=json!(crate::owned_spatial_rotation::MARKER);
        }else if !(retained_rotation&&translation){return Err("E_INTEGRITY: exact prior E04 motion source".into());}
        if translation{
            let label=operative::field(profile,"id")?.to_owned();
            if profile.get("nativeSpatialTranslation").is_some(){return Err("E_INTEGRITY: actual local travel predecessor".into());}
            profile["id"]=json!(format!("{label}{}",crate::owned_spatial_translation::SUFFIX));
            profile["nativeSpatialTranslation"]=json!(crate::owned_spatial_translation::MARKER);
        }
    }
    Ok(std::borrow::Cow::Owned(rebound))
}
fn check_incremental_topology(old:&Value,new:&Value)->Result<()> {
    let a=&old["architecture"];let z=&new["architecture"];
    for key in ["profile","version","kind","programs","parameters","boundaries","limits"]{
        if a.get(key).is_none()||a[key]!=z[key]{return Err("E_MODEL: incremental Artwork requires the actual previous topology and parameter identities".into());}
    }
    let image=matches!(a["profile"].as_str(),Some("E01"|"E02"));
    let prior_detail=&a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["localDetail"];
    let next_detail=&z["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["localDetail"];
    // The new observed-original detail weighting preserves the same graph,
    // objectives, original supervision and optimizer. Permit only this exact
    // opt-in from an older profile; do not silently change other policies.
    let detail_upgrade=image&&prior_detail.is_null()&&next_detail=="observed-texture-residual-priority/1";
    let prior_review=&a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["reviewedRegions"];
    let next_review=&z["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["reviewedRegions"];
    let review_upgrade=image&&prior_review.is_null()&&next_review=="exact-owner-reviewed-region-priority/1"&&
        next_detail=="observed-texture-residual-priority/1";
    let prior_orientation=&a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["orientedDetail"];
    let next_orientation=&z["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["orientedDetail"];
    let orientation_upgrade=image&&prior_orientation.is_null()&&next_orientation=="exact-observed-grid-dihedral/1"&&
        next_detail=="observed-texture-residual-priority/1";
    let profile_without_schedule=|source:&Value|{let mut result=source["imageProfile"].clone();
        if image{if let Some(row)=result["corpusFlowProjection"].as_object_mut(){row.remove("stageWeights");}
            if let Some(policy)=result["corpusFlowProjection"]["selfSupervision"].as_object_mut(){
                if detail_upgrade{policy.remove("localDetail");}if review_upgrade{policy.remove("reviewedRegions");}if orientation_upgrade{policy.remove("orientedDetail");}
            }
        }result};
    if profile_without_schedule(&a["source"])!=profile_without_schedule(&z["source"])||a["source"]["animationProfile"]!=z["source"]["animationProfile"]||a["source"]["geometryProfile"]!=z["source"]["geometryProfile"]||a["source"]["soundProfile"]!=z["source"]["soundProfile"]{return Err("E_MODEL: Artwork preparation profile changed; explicit migration required".into());}
    // Sound's authored source curriculum is part of operative semantics.
    // In particular a pinned v7 provider cannot silently downgrade the
    // already migrated v8 numerical lineage on the following course.
    if a["profile"]=="E05"&&["soundCapacityEdition","soundHarmonicLanguage","soundObservedMacroLanguage",
        "soundArrangementLanguage","soundRhythmicClock","soundCausalProductionCurriculum",
        "soundAcousticMacroForecast","soundAcousticForecast","soundWholeForm","soundTimbreLanguage","soundIntentCurriculum"].iter().any(|key|a["source"].get(*key)!=z["source"].get(*key)){
        return Err("E_MODEL: Sound curriculum changed; exact native semantic successor required".into());
    }
    let stage_semantics=|q:&Value|{let mut rows=q["acquisition"]["stages"].clone();
        // A newly authorized ordinary course may redistribute visits to
        // actual specialist roles; input/objective/corpus semantics remain exact.
        if let Some(rows)=rows.as_array_mut(){for stage in rows{if let Some(row)=stage.as_object_mut(){row.remove("weight");}}}rows};
    if stage_semantics(old)!=stage_semantics(new){return Err("E_MODEL: incremental acquisition stage objectives changed".into());}
    for key in ["learning_rate","weight_decay","gradient_clip","device","acceleration"]{
        if old["acquisition"].get(key)!=new["acquisition"].get(key){return Err("E_MODEL: Artwork successor altered its previous operative optimizer or graph objectives".into());}
    }
    Ok(())
}

/// A higher fresh provider tier must never silently discard the actual
/// retained architecture. Rebind the same old operational stages to the
/// newly signed evidence schedule; any tensor/profile migration is separate.
fn rebind_retained_proposal(old:&Value,fresh:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut next=old.clone();
    let a=&old["architecture"]["source"];let z=&fresh["architecture"]["source"];
    if old["architecture"]["profile"]!=fresh["architecture"]["profile"]||
        ["namespace","revision","operation","author","purpose"].iter().any(|key|a[*key]!=z[*key]){
        return Err("E_INTEGRITY: retained executable source authority differs".into());
    }
    for key in ["evidence","objective","seed"]{if let Some(value)=z.get(key){next["architecture"]["source"][key]=value.clone();}}
    let old_stages=next["acquisition"]["stages"].as_array_mut().ok_or("E_MODEL: retained teaching stages")?;
    let new_stages=fresh["acquisition"]["stages"].as_array().ok_or("E_MODEL: new admitted teaching schedule")?;
    if old_stages.len()!=new_stages.len(){return Err("E_MODEL: retained and new teaching roles differ".into());}
    for stage in old_stages{
        b.branch()?;let matches=new_stages.iter().filter(|row|row["entry"]==stage["entry"]&&row["corpus"]==stage["corpus"]).collect::<Vec<_>>();
        let row=matches.first().filter(|_|matches.len()==1).ok_or("E_MODEL: retained exact teaching role/source binding")?;
        stage["weight"]=row["weight"].clone();
    }
    for key in ["steps","checkpoint_every","seed","maximum_sample_bytes"]{
        next["acquisition"][key]=fresh["acquisition"][key].clone();
    }
    if matches!(old["architecture"]["profile"].as_str(),Some("E01"|"E02")){
        if let Some(weights)=fresh["architecture"]["source"]["imageProfile"]["corpusFlowProjection"].get("stageWeights"){
            if next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"].is_object(){
                next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["stageWeights"]=weights.clone();
            }
        }
    }
    check_incremental_topology(old,&next)?;Ok(next)
}
fn incremental_base(previous:&Value,provider:&Value,image:bool,b:&mut Budget<'_>)->Result<(Value,Option<Value>,BTreeSet<String>)>{
    if check_incremental_topology(previous,provider).is_ok(){
        return Ok((provider.clone(),None,BTreeSet::new()));
    }
    if image{
        if let Ok(fresh)=crate::owned_artwork_corpus::exact_packed_successor(previous,provider,b){
            return Ok((provider.clone(),None,fresh));
        }
    }
    let base=rebind_retained_proposal(previous,provider,b)?;
    let receipt=json!({"schema":"asterion.retained-executable-topology/1",
        "reason":"fresh provider tier differs; exact previous topology retained for this incremental course",
        "previousParameters":declared_parameters(previous)?,"candidateParameters":declared_parameters(provider)?});
    Ok((base,Some(receipt),BTreeSet::new()))
}
/// Exact Sound source language editions share the actual four numerical
/// graph families and optimizer ledger. Retain historic signed migration
/// identities and teach the missing original-derived languages directly.
fn sound_curriculum_successor(base:&Value,recorded:Option<&str>,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !crate::owned_sound_corpus::enabled(&base["architecture"]){return Ok(None);}
    let source=&base["architecture"]["source"];
    let Some(edition)=source["soundCapacityEdition"].as_str()else{return Ok(None);};
    let (family,version)=if let Some(family)=edition.strip_suffix(".v7"){(family,7)}
        else if let Some(family)=edition.strip_suffix(".v8"){(family,8)}
        else if let Some(family)=edition.strip_suffix(".v9"){(family,9)}
        else if let Some(family)=edition.strip_suffix(".v10"){(family,10)}else{return Ok(None);};
    if !matches!(family,"nexus.sound.studio"|"nexus.sound.concert"|"nexus.sound.symphonic"|"nexus.sound.orchestral"){return Ok(None);}
    let latest=format!("{family}.v11");
    let next_edition=recorded.unwrap_or(&latest);
    let next_version=if next_edition==format!("{family}.v8"){8}
        else if next_edition==format!("{family}.v9"){9}
        else if next_edition==format!("{family}.v10"){10}
        else if next_edition==latest{11}else{0};
    if next_version<=version{return Err("E_INTEGRITY: exact forward-only Sound curriculum identity".into());}
    if source.get("soundIntentCurriculum").is_some()||
        (if version<10{source.get("soundTimbreLanguage").is_some()}else{source["soundTimbreLanguage"]!=crate::owned_sound_corpus::timbre_language::POLICY})||
        (if version<9{source.get("soundWholeForm").is_some()}else{source["soundWholeForm"]!=crate::owned_sound_corpus::whole_form::POLICY})||
        (if version==7{source.get("soundHarmonicLanguage").is_some()}else{source["soundHarmonicLanguage"]!=crate::owned_sound_corpus::harmonic_language::POLICY})||
        source["soundObservedMacroLanguage"]!=crate::owned_sound_corpus::macro_language::POLICY||
        source["soundRhythmicClock"]!=crate::owned_sound_corpus::rhythmic_clock::POLICY||
        source["soundArrangementLanguage"]!=crate::owned_sound_corpus::arrangement_language::POLICY{
        return Err("E_INTEGRITY: exact previous Sound macro, harmonic and timbral curriculum".into());
    }
    let bytes=crate::native_program::value_bytes(base,b.limits.memory_bytes,0)?;
    if bytes.checked_mul(3).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact Sound curriculum migration metadata".into());}
    b.charge(bytes.div_ceil(32)+1,0)?;
    let mut next=base.clone();
    next["architecture"]["source"]["soundCapacityEdition"]=json!(next_edition);
    next["architecture"]["source"]["soundHarmonicLanguage"]=json!(crate::owned_sound_corpus::harmonic_language::POLICY);
    if next_version>=9{next["architecture"]["source"]["soundWholeForm"]=json!(crate::owned_sound_corpus::whole_form::POLICY);}
    if next_version>=10{next["architecture"]["source"]["soundTimbreLanguage"]=json!("asterion.sound-observed-timbre-language/1");}
    if next_version>=11{next["architecture"]["source"]["soundIntentCurriculum"]=json!(crate::owned_sound_corpus::production_curriculum::INTENT_POLICY);}
    Ok(Some(next))
}
/// Retain the already approved visits of the actual new teaching graphs.
/// Other graphs get one forward observation, not a redundant Library pass.
/// This is an independently reconstructible reduction in computation, not
/// an increase in the host's approved training budget.
fn sparse_specialist_course(base:&Value,next:&mut Value,selected:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let original=base["acquisition"]["stages"].as_array().ok_or("E_MODEL: actual prior curriculum stages")?;
    let steps=base["acquisition"]["steps"].as_u64().ok_or("E_MODEL: actual prior curriculum extent")?;
    let total=original.iter().try_fold(0u64,|sum,row|->Result<u64>{
        sum.checked_add(row["weight"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual stage allocation")?).ok_or("E_LIMIT: actual prior curriculum allocation".into())
    })?;
    if total==0{return Err("E_MODEL: empty acquired curriculum".into());}
    let mut prefix=0u64;let mut next_steps=0u64;let mut role_visits=serde_json::Map::new();let mut active_roles=BTreeSet::new();
    for row in original{
        b.branch()?;let role=operative::field(row,"entry")?;
        let amount=row["weight"].as_u64().unwrap();
        let visits=(steps/total).checked_mul(amount).and_then(|v|v.checked_add((steps%total).saturating_sub(prefix).min(amount)))
            .ok_or("E_LIMIT: original approved role visits")?;
        prefix=prefix.checked_add(amount).ok_or("E_LIMIT: original role prefix")?;
        let graph=&next["architecture"]["programs"][role];
        let teaches=graph["parameters"].as_object().ok_or("E_MODEL: actual expanded domain parameter graph")?.keys().any(|key|selected.contains(key));
        if teaches{active_roles.insert(role.to_owned());}
        let allocated=if teaches{visits}else{1};
        if allocated==0||role_visits.insert(role.to_owned(),json!(allocated)).is_some(){return Err("E_MODEL: exact new curriculum role visit identity".into());}
        next_steps=next_steps.checked_add(allocated).ok_or("E_LIMIT: sparse specialist curriculum steps")?;
    }
    if active_roles.is_empty()||next_steps>steps{return Err("E_MODEL: sparse specialist must reach actual new weights within existing approved visits".into());}
    let stages=next["acquisition"]["stages"].as_array_mut().ok_or("E_MODEL: actual expanded curriculum")?;
    for row in stages{let role=operative::field(row,"entry")?.to_owned();row["weight"]=role_visits.get(&role).cloned().ok_or("E_MODEL: exact focused teaching role")?;}
    next["acquisition"]["steps"]=json!(next_steps);
    if let Some(old)=next["acquisition"]["checkpoint_every"].as_u64(){next["acquisition"]["checkpoint_every"]=json!(old.min(next_steps));}
    if next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"].is_object(){
        next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["stageWeights"]=json!(role_visits);
    }
    Ok(json!({"schema":"asterion.native-sparse-specialist-course/1","originalSteps":steps,"scheduledSteps":next_steps,
        "activeRoles":active_roles,"roleVisits":role_visits,"omittedRedundantVisits":steps-next_steps,"qualityVerified":false}))
}
/// An exact focused flow repair retains the upstream codec and all
/// unrelated learned roles. Re-teach the existing terminal field and actual
/// independent spatial specialists through the new original-derived loss.
fn flow_detail_course_parameters(proposal:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let a=&proposal["architecture"];
    let roles=BTreeSet::from([if a["profile"]=="E01"{"image-flow".to_owned()}else if a["profile"]=="E02"{"realistic-image-flow".to_owned()}
        else{return Err("E_SCOPE: actual image flow detail course".into())},"native-conditioning".to_owned()]);
    let programs=a["programs"].as_object().ok_or("E_MODEL: actual detail course programs")?;
    let masters=a["parameters"].as_object().ok_or("E_MODEL: actual detail course learned catalog")?;
    let mut selected=BTreeSet::new();let mut unrelated=BTreeSet::new();
    for stage in proposal["acquisition"]["stages"].as_array().ok_or("E_MODEL: actual detail course roles")?{
        let name=operative::field(stage,"entry")?;
        let graph=programs.get(name).ok_or("E_MODEL: actual detail course graph")?;
        for key in graph["parameters"].as_object().ok_or("E_MODEL: actual graph parameters")?.keys(){
            b.branch()?;
            if !roles.contains(name){unrelated.insert(key.clone());continue;}
            if (matches!(key.as_str(),"parameter/output.weight"|"parameter/output_norm.weight")||
                key.starts_with("parameter/evolution.artwork-scene-grid.")||key.starts_with("parameter/evolution.artwork-coarse-velocity.")||
                key.starts_with("parameter/evolution.artwork-fine-velocity."))&&masters.get(key).is_some_and(|row|row["trainable"]==true){
                selected.insert(key.clone());
            }
        }
    }
    selected.retain(|key|!unrelated.contains(key));
    if !selected.contains("parameter/output.weight")||selected.iter().any(|k|k.starts_with("parameter/codec.")){
        return Err("E_MODEL: retained flow terminal and independent hierarchy parameters not actually shared".into());
    }
    Ok((selected,roles))
}

/// Image hierarchy plan wire records actual capacities, not the generic
/// expansion-plan object. Select the actual optional branches from signed
/// graphs rather than handing a capacity map to the generic route parser.
/// Keep the complementary prior macro branch in the same flow path, even
/// during focused updates to just a new fine/codec component.
fn detail_condition_course_parameters(proposal:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let architecture=&proposal["architecture"];
    let profile=&architecture["source"]["imageProfile"];
    if !crate::owned_artwork_corpus::stochastic_detail::robust(profile){
        return Err("E_MODEL: exact independent detail conditioning course missing".into());
    }
    let names=architecture["parameters"].as_object().ok_or("E_MODEL: actual acquired parameter roster")?;
    let mut selected=BTreeSet::new();for name in names.keys(){
        b.branch()?;if name.starts_with("parameter/codec.stochastic_detail."){selected.insert(name.clone());}
    }
    if selected.len()!=4||selected.iter().any(|name|architecture["programs"]["codec"]["parameters"].get(name).is_none()){
        return Err("E_INTEGRITY: exact four already acquired detail field slots".into());
    }
    Ok((selected,BTreeSet::from(["codec".to_owned()])))
}
fn detail_radiance_course_parameters(proposal:&Value,semantic_acquired:bool,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let architecture=&proposal["architecture"];let profile=&architecture["source"]["imageProfile"];
    if !crate::owned_artwork_corpus::stochastic_detail::radiance_enabled(profile){return Err("E_MODEL: actual original detail radiance course".into());}
    let mut selected=BTreeSet::new();
    for name in architecture["parameters"].as_object().ok_or("E_MODEL: actual detail radiance parameters")?.keys(){
        b.branch()?;
        if name.starts_with("parameter/codec.stochastic_detail.")&&
            (!crate::owned_artwork_corpus::stochastic_detail::semantic_slot(name)||semantic_acquired){selected.insert(name.clone());}
    }
    if selected.len()!=(if semantic_acquired{7}else{4})||selected.iter().any(|name|architecture["programs"]["codec"]["parameters"].get(name).is_none()){
        return Err("E_INTEGRITY: exact acquired detail radiance weight roster".into());
    }
    Ok((selected,BTreeSet::from(["codec".to_owned()])))
}
/// The high-band branch is independent of every pre-existing codec output.
/// An inherited course that updates only its four verified slots need not
/// compute unrelated image/radiance/texture losses or their adjoints. The
/// signed proposal still retains the complete old graph and objectives.
fn focus_image_detail_objectives(checked:&mut crate::owned_graph::Checked,b:&mut Budget<'_>)->Result<()>{
    let selected=checked.recipe["exclusiveParameters"].as_array().ok_or("E_MODEL: independent detail learning selection")?;
    const PREFIX:&str="parameter/codec.stochastic_detail.";
    let base=["lift.weight","horizontal.weight","vertical.weight","project.weight"].into_iter()
        .map(|suffix|format!("{PREFIX}{suffix}")).collect::<BTreeSet<_>>();
    let semantic=["semantic.lift.weight","semantic.join.weight","semantic.project.weight"].into_iter()
        .map(|suffix|format!("{PREFIX}{suffix}")).collect::<BTreeSet<_>>();
    let both=base.union(&semantic).cloned().collect::<BTreeSet<_>>();
    let selected=selected.iter().map(|v|v.as_str().ok_or("E_TYPE: exact selected detail parameter").map(str::to_owned))
        .collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if selected!=base&&selected!=semantic&&selected!=both{return Ok(());} // unrelated mixed courses retain every objective
    let graph=checked.graphs.get("codec").ok_or("E_MODEL: actual acquired high-band codec")?;
    let locals=graph["parameters"].as_object().ok_or("E_MODEL: acquired high-band parameters")?;
    let nodes=graph["nodes"].as_array().ok_or("E_MODEL: acquired high-band dependency graph")?;
    let stage=checked.recipe["stages"].as_array_mut().and_then(|rows|rows.iter_mut().find(|row|row["graph"]=="codec"))
        .ok_or("E_MODEL: exact high-band acquisition stage")?;
    let mut active=Vec::new();
    for objective in stage["objectives"].as_array().ok_or("E_MODEL: actual image codec loss roster")?{
        let output=operative::field(objective,"output")?;
        let edge=graph["outputs"][output].as_str().ok_or("E_MODEL: actual image codec output")?;
        let mut live=BTreeSet::from([edge]);
        for node in nodes.iter().rev(){
            b.branch()?;if !live.contains(operative::field(node,"id")?){continue;}
            for input in node["inputs"].as_array().ok_or("E_MODEL: actual image dependency inputs")?{
                live.insert(input.as_str().ok_or("E_MODEL: actual image edge identity")?);
            }
        }
        let reached=locals.iter().filter(|(local,_)|live.contains(local.as_str()))
            .filter_map(|(_,d)|d["acquisitionKey"].as_str().filter(|name|selected.contains(*name)).map(str::to_owned))
            .collect::<BTreeSet<_>>();
        if reached.is_empty(){continue;}
        if !crate::owned_artwork_corpus::stochastic_detail::detail_objective(output)||reached!=selected{
            return Err("E_INTEGRITY: independent detail branch shares an unauthorized codec loss".into());
        }
        active.push(objective.clone());
    }
    let expected=1+usize::from(graph["outputs"].get(crate::owned_artwork_corpus::stochastic_detail::RADIANCE_OUTPUT).is_some());
    if active.len()!=expected||!active.iter().any(|o|o["output"]==crate::owned_artwork_corpus::stochastic_detail::OUTPUT){
        return Err("E_MODEL: actual independent original detail target missing".into());}
    stage["objectives"]=json!(active);
    Ok(())
}
fn configure_image_hierarchy_routes(checked:&mut crate::owned_graph::Checked,b:&mut Budget<'_>)->Result<()>{
    let known=BTreeSet::from([crate::owned_artwork_corpus::scene_grid::ID,
        crate::owned_artwork_corpus::coarse_velocity::ID,crate::owned_artwork_corpus::fine_velocity::ID]);
    let mut actual=BTreeSet::new();
    for graph in checked.graphs.values(){for node in graph["nodes"].as_array().ok_or("E_MODEL: actual hierarchy teaching graph")?{
        b.branch()?;if let Some(id)=node["attrs"]["optionalSpecialist"].as_str().filter(|id|known.contains(id)){
            actual.insert(id.to_owned());
        }
    }}
    let components=actual.into_iter().map(|id|json!({"id":id,"optionalSpecialist":true})).collect::<Vec<_>>();
    super::initial_acquisition::configure_sparse_specialist_training(checked,&json!({"components":components}),b)
}
fn next_capacity_target(current:u64)->Result<u64>{
    [600_000_000u64,1_500_000_000,3_000_000_000,5_000_000_000,8_000_000_000,12_000_000_000,20_000_000_000,35_000_000_000,50_000_000_000]
        .into_iter().find(|n|*n>current).map(Ok).unwrap_or_else(||current.checked_mul(2).ok_or("E_LIMIT: next progressive capacity extent".into()))
}
fn declared_parameters(proposal:&Value)->Result<u64>{
    proposal["architecture"]["parameters"].as_object().ok_or("E_MODEL: actual capacity catalog")?.values().try_fold(0u64,|sum,row|
        sum.checked_add(crate::owned_inference::extent(&crate::owned_inference::integers(&row["shape"])?)? as u64)
            .ok_or("E_LIMIT: actual architecture capacity".into()))
}

/// A role-scale-rotation/1 signed corpus deliberately teaches the image
/// representation before later objectives. Keep the exact codec weights
/// reached by that first teaching graph fixed during sibling stages. The
/// codec can still be used by every later forward and adjoint path; only
/// its already acquired optimizer slots stop moving. Historical recipes
/// without the explicit new source schedule retain their old update rules.
fn pin_visual_codec_between_roles(configuration:&Value,checked:&mut crate::owned_graph::Checked,b:&mut Budget<'_>)->Result<()> {
    let foundation=crate::owned_artwork_corpus::foundation::enabled(&checked.program["architecture"]["source"]["imageProfile"]);
    if !matches!(checked.program["architecture"]["profile"].as_str(),Some("E01"|"E02"))||
        !foundation&&!configuration["corpora"].as_object().is_some_and(|banks|banks.values().any(|bank|bank["preparations"].as_array().is_some_and(|rows|rows.iter().any(|row|matches!(row["selection"]["artworkVisitSchedule"].as_str(),Some("role-scale-rotation/1"|"role-scale-rotation/2"|"role-scale-rotation/3")))))){
        return Ok(());
    }
    let codec=checked.recipe["stages"].as_array().and_then(|rows|rows.first()).filter(|row|row["graph"]=="codec")
        .ok_or("E_MODEL: ordered visual representation acquisition")?;
    let graph=checked.graphs.get("codec").ok_or("E_MODEL: actual acquired codec teaching graph")?;
    let mut nodes=BTreeMap::new();for node in graph["nodes"].as_array().ok_or("E_MODEL: codec topology")?{
        b.branch()?;nodes.insert(operative::field(node,"id")?,node);
    }
    let mut frontier=Vec::new();let mut reached=BTreeSet::new();
    for objective in codec["objectives"].as_array().ok_or("E_MODEL: codec objectives")?{
        frontier.push(graph["outputs"][operative::field(objective,"output")?].as_str().ok_or("E_MODEL: codec objective edge")?);
    }
    while let Some(edge)=frontier.pop(){b.branch()?;if !reached.insert(edge){continue;}
        if let Some(node)=nodes.get(edge){for value in node["inputs"].as_array().ok_or("E_MODEL: codec graph inputs")?{frontier.push(value.as_str().ok_or("E_MODEL: codec input edge")?);}}
    }
    let mut protected=BTreeSet::new();
    for (wire,descriptor) in graph["parameters"].as_object().ok_or("E_MODEL: codec parameter bank")?{
        b.branch()?;let key=operative::field(descriptor,"acquisitionKey")?;
        if reached.contains(wire.as_str())&&key.starts_with("parameter/codec.")&&checked.recipe["trainable"].as_array().is_some_and(|rows|rows.iter().any(|name|name==key)){
            protected.insert(key.to_owned());
        }
    }
    for stage in checked.recipe["stages"].as_array_mut().ok_or("E_MODEL: actual visual stages")?{
        b.branch()?;let entry=operative::field(stage,"graph")?;if entry=="codec"{continue;}
        let graph=checked.graphs.get(entry).ok_or("E_MODEL: actual visual sibling graph")?;
        let mut frozen=BTreeSet::new();for descriptor in graph["parameters"].as_object().ok_or("E_MODEL: visual sibling parameters")?.values(){
            b.branch()?;let key=operative::field(descriptor,"acquisitionKey")?;if protected.contains(key){frozen.insert(key.to_owned());}
        }
        if !frozen.is_empty(){stage["frozenParameters"]=json!(frozen);}
    }
    Ok(())
}

/// Names the next phase's transport metadata banks without opening any of
/// them. The signed job or its signed topology proposal selects the names;
/// the preparation host cannot substitute its own. Actual corpus admission,
/// graph checks, original authorization and all learning remain in advance.
fn nexus_index_plan<'a>(configuration:&Value,state:&'a Value,now:u64,b:&mut Budget<'_>)->Result<BTreeSet<&'a str>>{
    let mut names=BTreeSet::new();
    if acquisition_status(state)?!="active"||artwork_inheritance_pending(state){return Ok(names);}
    let mut add=|name:&'a str,metric:bool|->Result<()>{
        b.branch()?;
        if name.is_empty()||name.len()>1024{return Err("E_TYPE: bounded exact acquisition corpus identity".into());}
        let declaration=configuration["corpora"].get(name).ok_or("E_PERMISSION: phase corpus is outside the opening grant")?;
        if declaration["kind"]=="nexus-snapshot"{
            if metric{return Err("E_PERMISSION: Nexus construction snapshots are not calibrated Character evidence banks".into());}
            require_corpus_construction_right(declaration,now)?;
            names.insert(name);
        }
        Ok(())
    };
    let phase=operative::field(state,"phase")?;
    if phase=="acquisition"{
        let proposal=effective_proposal(state);
        let limit=configuration["graphAcquisition"]["maximumStages"].as_u64().ok_or("E_PERMISSION: exact curriculum stage grant")?;
        let stages=proposal["acquisition"]["stages"].as_array().filter(|rows|!rows.is_empty()&&rows.len()as u64<=limit)
            .ok_or("E_MODEL: bounded phase corpus roster of the actual native architecture proposal")?;
        // The native graph admission preserves each stage corpus verbatim;
        // it does not allocate, resolve aliases, or admit any original here.
        for stage in stages{add(operative::field(stage,"corpus")?,false)?;}
    }else{
        let request=&state["request"];
        let derivative=operative::field(request,"derivative")?;
        let evidence=request["evidence"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=64)
            .ok_or("E_INTEGRITY: exact phase's initial construction bank roster")?;
        for reference in evidence{
            add(operative::field(reference,"corpus")?,is_character_metric_reference(reference,derivative)?)?;
        }
        if phase=="fitting"||phase=="assembly"{
            let learned=state["corpora"].as_object().ok_or("E_INTEGRITY: signed admitted learning-bank roster")?;
            for name in learned.keys(){add(name,false)?;}
        }
    }
    Ok(names)
}
fn parent_catalog_room(total:u64,roster:u64,selected:u64,catalog:u64)->Result<u64>{
    total.checked_sub(roster).and_then(|bytes|bytes.checked_sub(selected)).and_then(|bytes|bytes.checked_sub(catalog))
        .ok_or_else(||"E_RESOURCE_EXHAUSTED: selected parents and active catalog exceed their aggregate memory".into())
}
fn collect_selected_parent_descriptors(wanted:&BTreeSet<String>,catalog:&Value,
    out:&mut serde_json::Map<String,Value>,retained:&mut u64,limit:u64,b:&mut Budget<'_>)->Result<()>{
    let catalog=catalog.as_object().ok_or("E_TYPE: acquired parent descriptors")?;
    let mut visit=|key:&str,value:&Value,b:&mut Budget<'_>|->Result<()>{
        if out.contains_key(key){return Err("E_CONFLICT: ambiguous selected independently owned parent identity".into());}
        let extent=crate::native_program::value_bytes(value,limit,0)?;
        *retained=retained.checked_add(extent).and_then(|n|n.checked_add(key.len()as u64+256)).filter(|n|*n<=limit)
            .ok_or("E_RESOURCE_EXHAUSTED: exact retained acquired parent descriptors")?;
        b.charge(extent.div_ceil(16)+1,0)?;
        out.insert(key.to_owned(),value.clone());
        Ok(())
    };
    if wanted.len()<=catalog.len(){
        for key in wanted{
            b.charge(1,0)?;
            if let Some(value)=catalog.get(key){visit(key,value,b)?;}
        }
    }else{
        for (key,value) in catalog{
            b.charge(1,0)?;
            if wanted.contains(key){visit(key,value,b)?;}
        }
    }
    Ok(())
}
fn scoped(reference:&Value,configuration:&Value)->Result<Value>{
    let namespace=operative::field(reference,"namespace")?;NamespaceId::from_str(namespace)?;
    let revision=operative::field(reference,"revision")?;Digest::from_str(revision)?;
    let object=operative::field(reference,"object")?;
    if SemanticId::from_str(object)?.namespace.to_string()!=namespace{return Err("E_AUTHORITY: native corpus source identity scope".into());}
    let key=format!("{namespace}@{revision}/{object}");
    let value=configuration["resourceCapabilities"].get(&key).unwrap_or(reference);
    if value["namespace"]!=namespace||value["revision"]!=revision||value["object"]!=object||value.as_object().is_none_or(|fields|
        fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"object"|"lease"|"lease_epoch"|"generation"|"selector"))){
        return Err("E_PERMISSION: current corpus capability may refresh authority only, never its original content pin".into());
    }Ok(value.clone())
}
fn authority_scope(configuration:&Value)->Result<String>{
    // Reissued leases can restore the same immutable corpus after interruption.
    // Scope still binds every source pin, right, limit, destination and purpose;
    // live authorization is checked anew on every actual source access.
    let mut scope=configuration.clone();
    if let Some(fields)=scope.as_object_mut(){
        fields.remove("nexusRuntimeSources");
        // Checkpoint protection is append-only signed state. A later host
        // may narrow retirement by adding a baseline without changing source
        // authority, and omitting a pin never removes earlier protection.
        fields.remove("acquisitionProtectedStates");
    }
    fn identity(value:&mut Value){if let Some(fields)=value.as_object_mut(){fields.retain(|name,_|matches!(name.as_str(),"namespace"|"revision"|"object"));}}
    if let Some(capabilities)=scope["resourceCapabilities"].as_object_mut(){for value in capabilities.values_mut(){identity(value);}}
    if let Some(corpora)=scope["corpora"].as_object_mut(){for value in corpora.values_mut(){identity(&mut value["resource"]);}}
    operative::digest("native-corpus-acquisition-authority",&scope)
}
fn require_corpus_construction_right(declaration:&Value,now:u64)->Result<()>{
    require_corpus_right(declaration,"train_owned_candidate",now)
}
fn require_corpus_right(declaration:&Value,purpose:&str,now:u64)->Result<()>{
    if declaration["rightsReceipt"].as_str().is_none_or(str::is_empty)||
        declaration["purposes"].as_array().is_none_or(|purposes|!purposes.iter().any(|value|value==purpose))||
        declaration["notBefore"].as_u64().is_none_or(|time|time>now)||
        declaration["expires"].as_u64().is_none_or(|time|time<=now){
        return Err("E_PERMISSION: actual original corpus construction right is absent or expired".into());
    }
    Ok(())
}
fn current_corpus_time(session:&NativeSession)->Result<u64>{
    Ok(session.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()))
}
pub(super) fn expected_window(recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>)->Result<Vec<(String,u64)>>{
    expected_window_admitted(recipe,checkpoint,counts,None)
}
fn expected_window_admitted(recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>,admission:Option<&crate::owned_training::AcquisitionSlice>)->Result<Vec<(String,u64)>>{
    let stages=recipe["stages"].as_array().ok_or("E_TYPE: actual curriculum stages")?;let mut schedule=Vec::new();let mut total=0u64;let mut cursors=BTreeMap::new();
    for stage in stages{
        let name=operative::field(stage,"name")?;let weight=stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: positive curriculum schedule weight")?;
        total=total.checked_add(weight).ok_or("E_LIMIT: curriculum schedule weight")?;schedule.push((total,name));
        let cursor=if checkpoint.is_null(){0}else{checkpoint["cursors"][name].as_u64().ok_or("E_INTEGRITY: exact continued corpus cursor")?};cursors.insert(name,cursor);
    }
    let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: exact acquired step")?};
    let steps=recipe["steps"].as_u64().ok_or("E_MODEL: actual acquisition steps")?;let slice=recipe["stepsPerCheckpoint"].as_u64().ok_or("E_MODEL: actual bounded acquisition slice")?;
    let end=if let Some(admission)=admission{admission.end(recipe,checkpoint)?}else{start.saturating_add(slice).min(steps)};
    if start>=end||total==0{return Err("E_STALE: exhausted actual acquisition continuation".into());}
    let mut requested=BTreeSet::new();
    for step in start..end{let name=schedule.iter().find(|(limit,_)|step%total<*limit).ok_or("E_INVARIANT: curriculum stage schedule")?.1;
        let count=*counts.get(name).filter(|n|**n>0).ok_or("E_EVIDENCE: actual pinned corpus stage count")?;let cursor=cursors.get_mut(name).ok_or("E_INVARIANT: stage cursor")?;
        requested.insert((name.to_owned(),*cursor%count));*cursor=cursor.checked_add(1).ok_or("E_LIMIT: continued corpus ordinal")?;
    }Ok(requested.into_iter().collect())
}
// An explicit WorkItem selection may bind the whole immutable sample row,
// or every constituent original/label root. A root of one media member
// alone is not authority for another paired source. Nexus metadata identity
// is allocated once in the signed index, so its exact record digest can be
// determined from that pin before importing original bytes.
fn reference_roots(reference:&Value)->Result<Option<BTreeSet<String>>>{
    if reference.as_object().is_none_or(|m|m.keys().any(|k|!matches!(k.as_str(),"corpus"|"ordinal"|"evidenceRoots"|"use"))){
        return Err("E_TYPE: exact acquisition source selection".into());
    }
    if operative::field(reference,"corpus")?.is_empty()||reference["ordinal"].as_u64().is_none(){
        return Err("E_TYPE: exact initial corpus and ordinal".into());
    }
    let Some(raw)=reference.get("evidenceRoots")else{
        if reference.get("use").is_some(){return Err("E_EVIDENCE: exact calibrated original roots are mandatory".into());}
        return Ok(None);
    };
    let rows=raw.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: nonempty exact WorkItem evidence roots")?;
    let mut roots=BTreeSet::new();
    for row in rows{
        let root=row.as_str().ok_or("E_TYPE: immutable WorkItem evidence root")?;
        Digest::from_str(root)?;
        if !roots.insert(root.to_owned()){return Err("E_CONFLICT: repeated WorkItem evidence root".into());}
    }
    Ok(Some(roots))
}
fn indexed_source_roots(result:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let sample=operative::field(result,"sampleDigest")?;Digest::from_str(sample)?;
    let sources=result["sample"]["sources"].as_object().filter(|m|!m.is_empty()).ok_or("E_EVIDENCE: actual indexed original sources")?;
    let mut roots=BTreeSet::from([sample.to_owned()]);
    for source in sources.values(){
        b.branch()?;
        let root=match source["kind"].as_str(){
            Some("original-media"|"nexus-original")=>operative::field(source,"sha256")?.to_owned(),
            Some("native-record")=>operative::field(source,"digest")?.to_owned(),
            Some("nexus-metadata")=>{
                let id=SemanticId::from_str(operative::field(&source["nativeIdentity"],"metadata")?)?;
                let record=super::input::metadata_record(id,&source["pin"])?;
                let extent=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
                b.charge(extent.checked_mul(2).ok_or("E_LIMIT: paired Nexus metadata pin")?,0)?;
                operative::digest("native-acquisition-native-record",&record)?
            },_=>return Err("E_EVIDENCE: indexed source has no actual original/record identity".into())
        };
        Digest::from_str(&root)?;roots.insert(root);
    }Ok(roots)
}
fn selected_source_roots(reference:&Value,result:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let actual=indexed_source_roots(result,b)?;
    if let Some(requested)=reference_roots(reference)?{
        let sample=operative::field(result,"sampleDigest")?;
        if !requested.is_subset(&actual)||(!requested.contains(sample)&&actual.iter().any(|root|root!=sample&&!requested.contains(root))){
            return Err("E_EVIDENCE: actual selected corpus row or paired source escapes the frozen WorkItem evidence roots".into());
        }
    }
    Ok(actual)
}

/// Exact signed proposal occurrence, checked without repeating media preparation.
#[derive(Clone,Copy,PartialEq,Eq)]
enum RetainedCorpusUse { LiveOriginals, AssembledCandidate }

fn exact_creator_acquisition_handoff(state:&Value,creator:&Value,job:&str,b:&mut Budget<'_>)->Result<()>{
    let request=&state["request"];let consumer=&creator["request"];let receipt=&creator["productionReceipt"];
    let extent=crate::native_program::value_bytes(&consumer["objective"],b.limits.memory_bytes,0)?
        .checked_add(crate::native_program::value_bytes(&request["constructionObjective"],b.limits.memory_bytes,0)?)
        .ok_or("E_LIMIT: exact acquired construction objective comparison")?;
    b.charge(extent.div_ceil(16)+1,0)?;
    if state["phase"]!="complete"||consumer["acquisitionJob"]!=job||receipt["acquisitionJob"]!=job||
        receipt["requestDigest"]!=state["requestDigest"]||state["requestDigest"].as_str().is_none_or(|digest|Digest::from_str(digest).is_err())||
        consumer["expectedAcquisitionRequest"].as_str().is_some_and(|expected|state["requestDigest"]!=expected)||
        request["namespace"]!=consumer["objective"]["namespace"]||request["identity"]!=consumer["identity"]||
        request["derivative"]!=consumer["derivative"]||request["mode"]!=consumer["mode"]||
        request["constructionObjective"]!=consumer["objective"]{
        return Err("E_STALE: acquired construction no longer matches the complete signed job used by Creator".into());
    }
    Ok(())
}

// The proposal compiler sees the actual selected sample observations. The
// fitter can see additional bound original hashes in authenticated calibration
// records. Both are tracked separately from every optimizer occurrence.
fn e08_auxiliary_lineage(evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    let rows=evidence.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=1024)
        .ok_or("E_EVIDENCE: exact E08 proposal or fitting input roster")?;
    let mut roots=BTreeSet::<String>::new();let mut groups=BTreeSet::<String>::new();let mut held=0u64;
    let mut add=|value:&Value,root:bool,b:&mut Budget<'_>|->Result<()>{
        let token=value.as_str().filter(|p|!p.is_empty()&&p.len()<=1024).ok_or("E_EVIDENCE: exact E08 auxiliary identity")?;
        if root&&Digest::from_str(token)?.to_string()!=token{return Err("E_EVIDENCE: exact E08 auxiliary source root".into());}
        b.charge(u64::try_from(token.len())?.div_ceil(16)+1,0)?;
        let set=if root{&mut roots}else{&mut groups};
        if !set.contains(token){
            held=held.checked_add(u64::try_from(token.len())?+160).filter(|n|*n<=b.limits.memory_bytes/32)
                .ok_or("E_RESOURCE_EXHAUSTED: exact E08 auxiliary ledger")?;
            set.insert(token.to_owned());
        }
        Ok(())
    };
    for row in rows{
        b.branch()?;
        add(&row["root"],true,b)?;
        for v in row["groups"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact E08 auxiliary work roster")?{
            add(v,false,b)?;
        }
        let provenance=&row["provenance"];let acquired=&provenance["nativeAcquisition"];
        for v in acquired["sources"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact auxiliary original root provenance")?{
            add(v,true,b)?;
        }
        for v in acquired["groups"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact auxiliary original group provenance")?{
            add(v,false,b)?;
        }
        for list in row.get("evidenceRoots"){
            for root in list.as_array().ok_or("E_TYPE: exact bound E08 original root roster")?{add(root,true,b)?;}
        }
        if let Some(bindings)=row.get("calibrationBindings"){
            for binding in bindings.as_array().filter(|list|!list.is_empty()).ok_or("E_INTEGRITY: exact calibration binding roster")?{
                b.branch()?;
                if binding["independentReferenceVerified"]!=true{return Err("E_EVIDENCE: E08 calibration attachment lacks independent native binding".into());}
                for root in binding["sourceRoots"].as_array().filter(|list|!list.is_empty()).ok_or("E_EVIDENCE: calibration original roots")?{
                    add(root,true,b)?;
                }
                for group in binding["sourceGroups"].as_array().filter(|list|!list.is_empty()).ok_or("E_EVIDENCE: calibration original groups")?{
                    add(group,false,b)?;
                }
            }
        }
    }
    Ok(json!({"rows":rows.len(),"roots":roots,"groups":groups}))
}
fn e08_auxiliary_disjoint(aux:&Value,roots:&BTreeSet<String>,groups:&BTreeSet<String>,b:&mut Budget<'_>)->Result<u64>{
    let count=aux["rows"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: exact E08 auxiliary evidence extent")?;
    for (field,excluded) in [("roots",roots),("groups",groups)]{
        for token in aux[field].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: exact E08 auxiliary cohort scope")?{
            b.branch()?;
            if excluded.contains(token.as_str().ok_or("E_EVIDENCE: exact E08 auxiliary member")?){
                return Err("E_EVIDENCE: protected original or related work appears in acquired proposal or fitting evidence".into());
            }
        }
    }
    Ok(count)
}
fn e08_protected_cohorts(configuration:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let declared=configuration["protectedGroups"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=4096)
        .ok_or("E_PERMISSION: bounded independently frozen acquired E08 exclusions")?;
    let mut groups=BTreeSet::new();let mut roots=BTreeSet::new();let mut projected=0u64;
    for value in declared{
        let group=value.as_str().filter(|name|!name.is_empty()&&name.len()<=1024).ok_or("E_TYPE: exact protected E08 work")?;
        b.charge(u64::try_from(group.len())?.div_ceil(16)+1,0)?;
        projected=projected.checked_add(u64::try_from(group.len())?+256).filter(|n|*n<=b.limits.memory_bytes/32)
            .ok_or("E_RESOURCE_EXHAUSTED: protected E08 work frontier")?;
        if !groups.insert(group.to_owned()){return Err("E_EVIDENCE: repeated protected E08 work".into());}
        if let Some(root)=group.strip_prefix("native-measurement-root:"){
            if Digest::from_str(root)?.to_string()!=root{return Err("E_EVIDENCE: exact protected E08 original digest".into());}
            roots.insert(root.to_owned());
        }
    }
    if roots.is_empty()||roots.len()==groups.len(){return Err("E_EVIDENCE: exact independent E08 byte and work exclusions are both required".into());}
    Ok((roots,groups))
}

pub(super) fn e08_acquisition_lineage_pin(state:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    if state["request"]["derivative"]!="E08"||state["consumedCorpus"].is_null(){return Ok(None);}
    let acquired=&state["candidate"]["architectureAcquisition"];
    let cp=&state["acquisitionCheckpoint"];
    if state["phase"]!="complete"||acquired["nativeSteps"]!=cp["step"]||acquired["evidence"]!=cp["samples"]||
        state["consumedCorpus"]["endStep"]!=cp["step"]||acquired["actualCompilerReceipt"].as_object().is_none(){
        return Err("E_INTEGRITY: acquired E08 candidate is not bound to its exact optimizer and compiler checkpoint".into());
    }
    let proposal=&state["initialEvidenceBindings"];
    let fit=&state["e08FittingLineage"];
    let mut measure=1024u64;
    for value in [proposal,fit,&acquired["actualCompilerReceipt"]]{
        b.branch()?;
        measure=measure.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)
            .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: acquired E08 proof workspace")?;
    }
    b.charge(measure.checked_mul(4).ok_or("E_LIMIT: E08 construction cohort pin work")?,0)?;
    let request=operative::digest("native-e08-acquired-proposal-selection",proposal)?;
    let compiler=operative::digest("native-e08-acquired-compiler",&acquired["actualCompilerReceipt"])?;
    Ok(Some(operative::digest("native-e08-acquired-construction-proof",&json!({
        "job":state["id"],"scope":state["scope"],"sourceRevision":state["baseline"],"requestDigest":state["requestDigest"],
        "namespace":state["request"]["namespace"],"consumedCorpus":state["consumedCorpus"],"samples":cp["samples"],
        "recipe":cp["recipe"],"steps":cp["step"],"proposalSelection":request,
        "fitting":fit,"compiler":compiler}))?))
}

fn admitted_portable_corpus_candidate(state:&Value)->Result<()>{
    let request=&state["request"];let native=&state["candidate"];let closure=&native["architectureAcquisition"];
    if state["phase"]!="complete"||native["portableClosure"]!=true||
        native["namespace"]!=request["namespace"]||native["derivative"]!=request["derivative"]||
        closure["canonicalWrite"]!=false||closure["initialEvidenceBindings"]!=state["initialEvidenceBindings"]||
        closure["actualCompilerReceipt"].as_object().is_none(){
        return Err("E_INTEGRITY: released original captures require an actual assembled portable candidate and exact compiler receipt".into());
    }
    Ok(())
}

fn is_retired_nexus_query(row:&Value,state:&Value)->bool{
    row["leaseOperation"]=="query"&&row["consistency"]=="historically_verified"&&
        state["proposalOriginals"].as_object().is_some_and(|sources|sources.values().any(|source|{
            let actual=&source["nativeIdentity"];
            actual["namespace"].is_string()&&row["namespace"]==actual["namespace"]&&row["object"].is_string()&&
                (row["object"]==actual["object"]||row["object"]==actual["metadata"])
        }))
}

fn check_reopened_corpus_binding(reference:&Value,binding:&Value,known_index:&Value,actual:&Value,b:&mut Budget<'_>)->Result<()>{
    if binding["corpus"]!=reference["corpus"]||binding["ordinal"]!=reference["ordinal"]||binding["use"]!=reference["use"]||
        actual["indexDigest"]!=known_index["indexDigest"]||actual["ordinal"]!=reference["ordinal"]||
        actual["sampleDigest"]!=binding["sampleDigest"]||
        binding["observedRoots"]!=json!(selected_source_roots(reference,actual,b)?){
        return Err("E_STALE: reopened ordinary acquisition source differs from its exact retained occurrence".into());
    }
    Ok(())
}

/// The deterministic signed Artwork topology consumes source identities and
/// observations, not the full numerical training tensor. Keep the actual
/// authenticated original preparation, metadata and tensor descriptors in
/// the acquisition journal; its later optimizer reopens the exact original
/// and numerical values. Never store a 512-grid texture array as semantic
/// evidence or substitute it for the separately verified original.
fn artwork_visit_epoch(cursor:u64,ordinal:u64,count:u64)->Result<u64>{
    if count==0||ordinal>=count{return Err("E_INVARIANT: actual Artwork visit population".into());}
    let position=cursor%count;
    let offset=if ordinal>=position{ordinal-position}else{count-position+ordinal};
    Ok(cursor.checked_add(offset).ok_or("E_LIMIT: exact Artwork visit occurrence")?/count)
}
#[cfg(test)]
#[test]
fn artwork_epoch_visit_stays_exact_when_wrapping_or_resuming()->Result<()>{
    assert_eq!(artwork_visit_epoch(3,3,5)?,0);
    assert_eq!(artwork_visit_epoch(3,4,5)?,0);
    assert_eq!(artwork_visit_epoch(3,0,5)?,1);
    assert_eq!(artwork_visit_epoch(5,0,5)?,1);
    assert_eq!(artwork_visit_epoch(10,0,5)?,2);
    assert!(artwork_visit_epoch(0,0,0).is_err());Ok(())
}
fn artwork_proposal_observations(sample:&Value,b:&mut Budget<'_>)->Result<Value>{
    let fields=sample["fields"].as_object().ok_or("E_EVIDENCE: actual Artwork prepared observations")?;
    let receipts=sample["preparation"].as_array().ok_or("E_EVIDENCE: actual Artwork preparation receipts")?;
    let media=receipts.iter().filter(|row|row["fields"]["media"]=="/media"&&
        row["sourceObservation"]["modality"]=="image"&&row["sourceObservation"]["interpretation"]=="actual-decoded-source"&&
        row["sourceObservation"]["claimsCanonicalTruth"]==false).collect::<Vec<_>>();
    if media.len()!=1||!sample["evidence"].as_array().is_some_and(|roots|roots.contains(&media[0]["sourceObservation"]["sha256"])){
        return Err("E_EVIDENCE: exact original Artwork preparation is absent from the construction occurrence".into());
    }
    let mut summaries=serde_json::Map::new();
    for(name,value)in fields{
        b.branch()?;
        let shape=value.get("shape").and_then(Value::as_array);
        if let Some(shape)=shape.filter(|_|value.get("values").is_some()||value.get("f32leHex").is_some()){
            let count=shape.iter().try_fold(1u64,|n,v|n.checked_mul(v.as_u64().filter(|v|*v>0)?))
                .ok_or("E_SHAPE: actual prepared Artwork observation extent")?;
            if let Some(packed)=crate::native_kernels::compact_f32_count(value)?{
                b.charge(packed.checked_mul(8).ok_or("E_LIMIT: actual compact prepared observation")?,0)?;
                if packed!=count{return Err("E_SHAPE: actual prepared Artwork compact extent".into());}
            }else if value["values"].as_array().is_none_or(|v|v.len()as u64!=count){return Err("E_SHAPE: actual prepared Artwork observation array".into());}
            summaries.insert(name.clone(),json!({"shape":shape,"dtype":value["dtype"],"elements":count,
                "valuesRetainedInProposal":false,"sourcePreparation":media[0]["execution"]}));
        }else{
            let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
            b.charge(extent.div_ceil(16)+1,0)?;summaries.insert(name.clone(),value.clone());
        }
    }
    Ok(json!({"schema":"asterion.e01-retained-source-observation-descriptors/1","originalSha256":media[0]["sourceObservation"]["sha256"],
        "actualPreparedFields":summaries,"numericalTrainingReopensOriginal":true,"claimsCanonicalTruth":false}))
}

fn specialty_corpus_proposal_observations(sample:&Value,modality:&str,b:&mut Budget<'_>)->Result<Value>{
    // Deterministic standalone architecture providers consume root/rights
    // identities. The actual optimizer reopens every exact original.
    let fields=sample["fields"].as_object().ok_or("E_EVIDENCE: actual specialist prepared observations")?;
    let receipts=sample["preparation"].as_array().ok_or("E_EVIDENCE: actual specialist preparation receipts")?;
    let media=receipts.iter().filter(|row|row["sourceObservation"]["modality"]==modality&&
        row["sourceObservation"]["interpretation"]=="actual-decoded-source"&&row["sourceObservation"]["claimsCanonicalTruth"]==false).collect::<Vec<_>>();
    if media.is_empty(){return Err("E_EVIDENCE: exact original specialist preparation absent".into());}
    let mut originals=BTreeSet::new();
    for row in &media{b.branch()?;let root=operative::field(&row["sourceObservation"],"sha256")?;Digest::from_str(root)?;
        if !sample["evidence"].as_array().is_some_and(|roots|roots.iter().any(|v|v==root)){return Err("E_INTEGRITY: specialist proposal original is outside actual corpus evidence".into());}
        originals.insert(root.to_owned());}
    let mut summaries=serde_json::Map::new();
    for(name,value)in fields{
        b.branch()?;let shape=value.get("shape").and_then(Value::as_array);
        if let Some(shape)=shape.filter(|_|value.get("values").is_some()||value.get("f32leHex").is_some()){
            let count=shape.iter().try_fold(1u64,|n,v|n.checked_mul(v.as_u64().filter(|v|*v>0)?)).ok_or("E_SHAPE: actual specialist observation extent")?;
            if let Some(packed)=crate::native_kernels::compact_f32_count(value)?{
                b.charge(packed.checked_mul(8).ok_or("E_LIMIT: compact specialist observation")?,0)?;
                if packed!=count{return Err("E_SHAPE: exact compact specialist observation extent".into());}
            }else if value["values"].as_array().is_none_or(|v|v.len()as u64!=count){return Err("E_SHAPE: actual specialist observation array extent".into());}
            let matches=media.iter().filter(|r|r["fields"].get(name).is_some()).collect::<Vec<_>>();
            if matches.len()!=1{return Err("E_INTEGRITY: exact specialist tensor preparation incidence".into());}
            summaries.insert(name.clone(),json!({"shape":shape,"dtype":value["dtype"],"elements":count,
                "valuesRetainedInProposal":false,"sourcePreparation":matches[0]["execution"],"originalSha256":matches[0]["sourceObservation"]["sha256"]}));
        }else{
            let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;b.charge(extent.div_ceil(16)+1,0)?;
            summaries.insert(name.clone(),value.clone());
        }
    }
    Ok(json!({"schema":"asterion.retained-specialist-corpus-observation-descriptors/1","modality":modality,"originalSha256":originals,
        "actualPreparedFields":summaries,"numericalTrainingReopensOriginal":true,"claimsCanonicalTruth":false}))
}

fn select(value:&Value,observed:&Value,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: acquisition selection binding depth".into());}
    if let Some(fields)=value.as_object(){
        if fields.len()==1&&fields.contains_key("$observed"){
            let actual=observed.pointer(operative::field(value,"$observed")?).ok_or("E_EVIDENCE: actual source selection value absent")?;
            let size=crate::native_program::value_bytes(actual,b.limits.memory_bytes,0)?;if size>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: actual selected source value".into());}
            b.charge(size.div_ceil(16)+1,0)?;return Ok(actual.clone());
        }
        return Ok(Value::Object(fields.iter().map(|(key,value)|Ok((key.clone(),select(value,observed,b,depth+1)?))).collect::<Result<_>>()?));
    }
    if let Some(values)=value.as_array(){return Ok(Value::Array(values.iter().map(|value|select(value,observed,b,depth+1)).collect::<Result<_>>()?));}
    Ok(value.clone())
}

// Acquisition can pair observations across modalities, but a top-level row
// cannot relabel a protected camera, work, identity or source cohort carried
// by an actual original. Preserve the union as native sample provenance.
fn require_enlargement_original_pair(receipts:&[Value],b:&mut Budget<'_>)->Result<()>{
    let mut low=None;let mut high=None;
    for receipt in receipts{
        b.charge(1,0)?;
        let observed=&receipt["sourceObservation"];
        let requested=&observed["selection"]["reconstructionPair"];
        let pair=&observed["reconstructionPair"];
        if pair.is_null()&&requested.is_null(){continue;}
        if pair!=requested||pair["schema"]!="asterion.original-image-reconstruction-pair/1"
            ||pair["sourceSha256"]!=observed["sha256"]||observed["decodedSourceSha256"]!=observed["sha256"]{
            return Err("E_INTEGRITY: prepared reconstruction pair does not bind the actual decoded original and declaration".into());
        }
        let fields=receipt["fields"].as_object().ok_or("E_EVIDENCE: exact reconstruction training field bindings")?;
        if !fields.values().any(|pointer|pointer=="/media"){return Err("E_EVIDENCE: the actual reconstruction-side pixels must be retained".into());}
        match pair["role"].as_str(){
            Some("conditioning-original") if low.is_none()=>low=Some(receipt),
            Some("target-original") if high.is_none()&&fields.values().any(|pointer|pointer=="/valid")=>high=Some(receipt),
            _=>return Err("E_EVIDENCE: a reconstruction sample needs one qualifying source and one target with exact padding validity".into()),
        }
    }
    let (low,high)=match (low,high){
        (None,None)=>return Ok(()),
        (Some(low),Some(high))=>(low,high),
        _=>return Err("E_EVIDENCE: cannot prepare learned enlargement from one original or an unobserved counterpart".into()),
    };
    let a=&low["sourceObservation"];let z=&high["sourceObservation"];
    let left=&a["reconstructionPair"];let right=&z["reconstructionPair"];
    if low["source"]==high["source"]||a["sha256"]==z["sha256"]
        ||left["counterpartSha256"]!=z["sha256"]||right["counterpartSha256"]!=a["sha256"]
        ||left["targetCanvas"]!=right["targetCanvas"]||a["selection"]["window"]!=z["selection"]["window"]
        ||["start","validExtent","viewExtent"].iter().any(|key|a["window"][*key].is_null()||a["window"][*key]!=z["window"][*key]){
        return Err("E_BINDING: actual low and target originals do not share the exact reconstruction window and source cross-pins".into());
    }
    Ok(())
}

fn construction_groups(row:&Value,protected:&Value,b:&mut Budget<'_>)->Result<Value>{
    let declared=|v:&Value|v.as_array().is_some_and(|rows|!rows.is_empty());
    if !declared(&row["groups"]){return Err("E_EVIDENCE: actual source/identity/work evidence groups required".into());}
    let protected=protected.as_array().ok_or("E_PERMISSION: explicit independent source-group exclusion required")?;
    let sources=row["sources"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: real original media or native source observations required")?;
    let mut groups=BTreeSet::<String>::new();let mut ordered=Vec::new();let mut retained=0u64;
    let mut add=|value:&Value,b:&mut Budget<'_>|->Result<()>{
        let cohort=value.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact nonempty original acquisition cohort")?;
        b.charge(u64::try_from(cohort.len())?.div_ceil(16)+1,0)?;
        for withheld in protected { b.charge(1,0)?;if withheld==value{return Err("E_EVIDENCE: acquisition cannot consume a protected original source group".into());} }
        if !groups.contains(cohort){
            retained=retained.checked_add(u64::try_from(cohort.len())?.checked_mul(3).and_then(|n|n.checked_add(160)).ok_or("E_LIMIT: actual acquisition cohort")?)
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact original acquisition cohorts")?;
            groups.insert(cohort.to_owned()); ordered.push(cohort.to_owned());
        } Ok(())
    };
    for group in row["groups"].as_array().into_iter().flatten(){add(group,b)?;}
    for source in sources.values(){
        b.branch()?;
        // Use the same exact byte-root exclusion as direct Creator. A
        // repeated original must not enter this corpus under a new group.
        if source["kind"]=="original-media"{
            let root=operative::field(source,"sha256")?;
            Digest::from_str(root)?;
            add(&json!(format!("native-measurement-root:{root}")),b)?;
        }
        // Explicit groups are actual independent work/identity cohorts.
        // Modern provider sourceGroups instead describe authenticated
        // collection membership (not every member is the same work). Do
        // not reject those ordinary live originals as invalid strings or
        // collapse an entire collection into one training/holdout group.
        // Historical string sourceGroups remain exact exclusion keys.
        for value in source.get("groups").map(|v|v.as_array().ok_or("E_EVIDENCE: exact source-level acquisition cohort list"))
            .transpose()?.into_iter().flatten(){add(value,b)?;}
        if let Some(pin)=source.get("pin"){
            if let Some(memberships)=pin.get("sourceGroups"){
                for value in memberships.as_array().ok_or("E_EVIDENCE: exact provider source membership roster")?{
                    if value.is_string(){add(value,b)?;}
                    else{
                        b.branch()?;
                        if !value.is_object()||["collectionId","kind","sourceIdentity"].iter().any(|key|value[*key].as_str().is_none_or(str::is_empty)){
                            return Err("E_EVIDENCE: exact structured provider source membership".into());
                        }
                    }
                }
            }
            // Explicit pin groups still protect corresponding source works.
            for value in pin.get("groups").map(|v|v.as_array().ok_or("E_EVIDENCE: exact pinned source-level acquisition cohort list"))
                .transpose()?.into_iter().flatten(){add(value,b)?;}
        }
        // Original work and source groups are distinct even when unification
        // puts them in the same independent partition exclusion closure.
        for provenance in [source.get("provenance"),source.get("pin").and_then(|pin|pin.get("provenance"))].into_iter().flatten(){
            if !provenance.is_null()&&!provenance.is_object(){return Err("E_EVIDENCE: exact source-level acquisition provenance".into());}
            for field in ["source_group","work_group","sourceWork"]{
                if let Some(value)=provenance.get(field).filter(|v|!v.is_null()){add(value,b)?;}
            }
        }
    }
    Ok(json!(ordered))
}

fn match_original_selection(expected:Option<&Value>,sample_digest:&Value,sources:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<()>{
    // Older explicitly host-granted jobs may bind source by their immutable
    // index alone. Work-item authorizations preserve their additional roots.
    let Some(value)=expected else{return Ok(());};
    let expected=value.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact nonempty selected original roots")?;
    let mut seen=BTreeSet::new();
    for digest in expected{
        b.branch()?;let key=digest.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact chosen original root")?;
        if !seen.insert(key){return Err("E_EVIDENCE: repeated selected original root".into());}
        let mut matched=digest==sample_digest;
        for source in sources.values(){
            b.charge(1,0)?;
            match source["kind"].as_str(){
                Some("original-media")=>matched|=source["sha256"]==*digest,
                Some("native-record")=>matched|=source["digest"]==*digest,
                _=>(),
            }
        }
        if !matched{return Err("E_STALE: original corpus ordinal no longer matches the authorized evidence roots".into());}
    }
    Ok(())
}

// Direct Creator and shared corpus acquisition use the same enrolled K01
// metric source roster. The corpus may add prepared vectors, but those
// cannot replace the original resource and independent camera/rig records.
/// A calibrated sidecar is reconstruction evidence, not a curriculum sample.
/// Its scope is recognized only for an explicitly selected K01 target and a
/// separately granted immutable corpus partition, never by a media MIME guess.
/// Pull the original-resource roots genuinely selected by an enrolled
/// Motion observation. Preparation products are not a substitute for these
/// originals and never get new source-work assignments at the fit boundary.
fn actual_motion_source_roots(evidence:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,BTreeSet<String>>>{
    let rows=evidence.as_array().ok_or("E_INTEGRITY: actual initial reconstruction evidence")?;
    let mut roots=BTreeMap::<String,BTreeSet<String>>::new();
    let mut retained=0u64;
    for row in rows{
        b.charge(1,0)?;
        let native_options=std::iter::once(&row["native"]).chain(row["native"]["observations"].as_array()
            .into_iter().flatten().map(|observation|&observation["native"]));
        for native in native_options{
            b.charge(1,0)?;
            let native=native.get("payload").unwrap_or(native);
            let package=&native["reconstructionEvidence"];
            if package["schema"]!="asterion.native-reconstruction-evidence/1"||package["derivative"]!="K06"{continue;}
            for observation in package["observations"].as_array().ok_or("E_EVIDENCE: actual Motion package observations")?{
                b.charge(1,0)?;
                let selection=&observation["originalMotion"];
                let stereo=matches!(selection["kind"].as_str(),Some("stereo-hinge"|"stereo-world-point"|"stereo-local-orientation"));
                if !matches!(selection["kind"].as_str(),Some("video-region"|"animation-channel"|"native-json"|"stereo-hinge"|"stereo-world-point"|"stereo-local-orientation")){continue;}
                let first=operative::field(selection,"sourceRoot")?;
                let companion=if stereo{
                    let root=operative::field(selection,"companionRoot")?;
                    if root==first{return Err("E_EVIDENCE: actual calibrated stereo Motion needs different original occurrences".into());}
                    Some(root)
                }else{None};
                let work=operative::field(observation,"sourceWork")?;
                let Some(groups)=row["groups"].as_array()else{return Err("E_EVIDENCE: actual prepared Motion source groups".into());};
                b.charge(u64::try_from(groups.len())?,0)?;
                if !groups.iter().any(|entry|entry==work){
                    return Err("E_PERMISSION: claimed Motion observation work has no matching actual acquisition cohort".into());
                }
                let orientation=selection["kind"]=="stereo-local-orientation";
                let views=if stereo{selection["stereoViews"].as_array().map(Vec::as_slice).unwrap_or(&[])}else{&[]};
                // The actual signed operation additionally enforces its own
                // camera budget before opening bytes. The corpus registry
                // only discovers the full immutable original roster here.
                let max_views=if orientation{16}else{2};
                if selection.get("stereoViews").is_some()&&stereo&&!(2..=max_views).contains(&views.len()){
                    return Err("E_EVIDENCE: exact enrolled bounded Motion camera set".into());
                }
                let mut cameras=Vec::new();
                let mut videos=Vec::new();
                for (i,view) in views.iter().enumerate(){
                    b.charge(8,0)?;
                    let root=operative::field(view,"root")?;
                    if (i==0&&root!=first)||(i==1&&Some(root)!=companion)||cameras.contains(&root){
                        return Err("E_EVIDENCE: Motion camera roster disagrees with its primary occurrences or repeats a root".into());
                    }
                    cameras.push(root);
                    if let Some(video)=view.get("videoRoot").filter(|v|!v.is_null()){
                        let root=video.as_str().ok_or("E_EVIDENCE: actual pinned original camera video root")?;
                        if root==first||companion==Some(root)||videos.contains(&root){
                            return Err("E_EVIDENCE: actual video and calibration root for each independent camera are distinct".into());
                        }
                        videos.push(root);
                    }
                }
                if !videos.is_empty()&&(videos.len()!=views.len()||videos.iter().any(|root|cameras.contains(root))){
                    return Err("E_EVIDENCE: the original video of every camera needs distinct exact authority".into());
                }
                for root in std::iter::once(first).chain(companion).chain(cameras.into_iter().skip(2)).chain(videos){
                    b.charge(1,0)?;
                    let root_matches=observation["sourceRoots"].as_array().is_some_and(|roots|roots.iter().any(|id|id==root));
                    if !root_matches{return Err("E_EVIDENCE: learned Motion selectors cannot add a new evidence root".into());}
                    Digest::from_str(root)?;
                    let tuple=roots.entry(root.to_owned()).or_default();
                    if tuple.insert(work.to_owned()){
                        retained=retained.checked_add(u64::try_from(work.len())?.saturating_mul(2).saturating_add(384))
                            .filter(|n|*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: exact Motion original roster")?;
                    }
                }
            }
        }
    }
    Ok(roots)
}

fn is_character_metric_reference(reference:&Value,derivative:&str)->Result<bool>{
    match reference.get("use").and_then(Value::as_str){
        Some("character-metric") if derivative=="K01"=>Ok(true),
        Some("character-metric")=>Err("E_PERMISSION: calibrated Character evidence belongs only to K01".into()),
        None if reference.get("use").is_none()=>Ok(false),
        _=>Err("E_TYPE: unsupported corpus evidence purpose".into()),
    }
}

fn exclude_character_metric_overlap(groups:&Value,evidence:&Value,exclusion:&Value,b:&mut Budget<'_>)->Result<()>{
    if exclusion.is_null(){return Ok(());}
    for (field,values) in [("groups",groups),("evidence",evidence)]{
        let admitted=values.as_array().ok_or("E_INTEGRITY: actual sample provenance fields")?;
        let reserved=exclusion[field].as_array().ok_or("E_INTEGRITY: frozen Character metric isolation")?;
        for value in admitted{for other in reserved{
            b.charge(1,0)?;
            if value==other{return Err("E_EVIDENCE: ordinary acquisition cannot consume a reserved K01 metric original or cohort".into());}
        }}
    }
    Ok(())
}

fn character_metric_port_admitted(profile:&Value,identity:Option<&str>,handle:&Value,sha:&Value,mime:Option<&str>,b:&mut Budget<'_>)->Result<bool>{
    let Some(identity)=identity else{return Ok(false);};
    let Some(rows)=profile["payload"]["data"]["characterMetricOriginalInputs"][identity].as_array() else{return Ok(false);};
    let mut matched=false;
    for row in rows{
        b.charge(1,0)?;
        if !["namespace","revision","object"].into_iter().all(|field|row["handle"][field]==handle[field]&&handle[field].is_string()){
            continue;
        }
        let accepted=match mime{
            Some("application/json"|"image/png")=>row["sha256"]==*sha&&!sha.is_null(),
            Some(_)=>false,
            None=>row["sha256"].is_null(),
        };
        if !accepted{continue;}
        if matched{return Err("E_INTEGRITY: duplicate exact original authority in K01 metric preparation".into());}
        matched=true;
    }
    Ok(matched)
}

/// A shared signed calibration object is an invariant original input. The
/// ordinal, paired capture cohorts and caller provenance belong to the
/// independently admitted occurrence, not to the object's immutable port.
fn metric_native_original(handle:&Value,digest:&Value,record:&Value,rights:&Value)->Value{
    json!({"root":digest,"sha256":digest,"source":handle,"native":record,
        "rightsReceipt":rights,"provenance":{"sources":[digest]},
        "epistemic":"retained-signed-native-source","characterMetricPort":true,"claimsCanonicalTruth":false})
}
fn metric_native_occurrence(source:&Value,handle:&Value)->Value{
    json!({"source":handle,"root":source["digest"],"sourceGroups":source["groups"],
        "sourceProvenance":source["provenance"],"pinnedSourceGroups":source["pin"]["sourceGroups"],
        "pinnedProvenance":source["pin"]["provenance"]})
}

/// Catalog identity is the original pinned resource, not the capture ordinal
/// that referenced it. Keep authority-bearing and canonical bindings exact.
fn metric_media_original(source:&Value,handle:&Value,descriptor:&Value,rights:&Value,name:&str)->(Value,Value){
    let root=&source["sha256"];
    let mut asset=json!({"origin":"observed-input","state":"materialized-evidence","resource":handle,
        "descriptor":descriptor,"evidence":[root],"canonicalAssetId":source["canonicalAssetId"],
        "provenance":{"sources":[root]},"rightsReceipt":rights,"claimsCanonicalTruth":false});
    if let Some(value)=source.get("memoryRights"){asset["memoryRights"]=value.clone();}
    let port=json!({"root":root,"sha256":root,"source":handle,"mime":source["mime"],"bytes":source["bytes"],
        "rightsReceipt":rights,"provenance":{"sources":[root]},"characterMetricPort":true,
        "native":{"observations":[],"nativeResource":{"name":name,"descriptor":descriptor,"source":handle},
            "calibratedOriginalAdmission":"signed-K01-metric-input-descriptor-only",
            "epistemic":"uninterpreted-calibrated-original","claimsCanonicalTruth":false}});
    (asset,port)
}
fn metric_media_occurrence(source:&Value,handle:&Value)->Value{
    json!({"source":handle,"root":source["sha256"],"sourceGroups":source["groups"],
        "sourceProvenance":source["provenance"],"pinnedSourceGroups":source["pin"]["sourceGroups"],
        "pinnedProvenance":source["pin"]["provenance"]})
}
fn check_reused_original(existing:Option<&Value>,incoming:&Value,b:&mut Budget<'_>)->Result<bool>{
    let Some(prior)=existing else{return Ok(false);};
    let bytes=crate::native_program::value_bytes(incoming,b.limits.memory_bytes,0)?;
    b.charge(bytes.div_ceil(16).saturating_add(1),0)?;
    if prior!=incoming{return Err("E_CONFLICT: original media byte identity has conflicting native authority or provenance".into());}
    Ok(true)
}

impl NativeSession{
    fn corpus_configuration(&self)->Result<Value>{
        let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("acquisition")).ok_or("E_PERMISSION: native acquisition is a separately granted host effect")?;
        let standalone=self.standalone_image_training_source().or_else(||self.standalone_geometry_training_source()).or_else(||self.standalone_animation_training_source()).or_else(||self.standalone_sound_training_source());
        let same_profile=standalone.as_ref().is_some_and(|profile|configuration["derivatives"]==json!([profile]));
        if configuration["executionAuthorized"]!=true||configuration["acquisitionAuthorized"]!=true||configuration["constructionGrant"]!=true||
            !self.compute||!self.edit||self.signing.is_none()||self.output_only||
            (!same_profile&&self.source.reader.manifest().manifest.profile.map(|p|p.to_string()).as_deref()!=Some("E09")){
            return Err("E_PERMISSION: independently owned File Creator and future native acquisition/construction authority required".into());
        }
        Ok(configuration.clone())
    }
    fn corpus_profile(&self,b:&mut Budget<'_>)->Result<Value>{
        let id=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual E09 profile")?.object.to_string();
        self.source.record("objects",&id,b)?.ok_or_else(||"E_INCOMPLETE: independently owned E09 state".into())
    }
    fn corpus_preparation_roster(&self,profile:&Value,b:&mut Budget<'_>)->Result<serde_json::Map<String,Value>>{
        let data=&profile["payload"]["data"];
        if let Some(value)=data.get("nativePreparationOperations"){
            let records=value.as_object().ok_or("E_TYPE: actual owned raw-source preparation mechanisms")?;
            b.charge(records.len()as u64,0)?;return Ok(records.clone());
        }
        // Recover the redundant enrollment linkage from the exact earlier
        // standalone image source; do not rewrite or replace its signed bytes.
        let code=self.standalone_image_training_source().ok_or("E_INCOMPLETE: actual owned raw-source preparation mechanisms")?;
        let profiles=data["artworkCorpusTrainingProfiles"].as_object().filter(|rows|rows.len()==1)
            .ok_or("E_INTEGRITY: exact standalone image source acquisition roster")?;
        let (architecture,descriptor)=profiles.iter().next().unwrap();
        if !architecture.starts_with(&format!("construct/architecture/{code}/"))||!architecture.ends_with("/artwork-corpus")||
            !data["architectureProviderOperations"][&code].as_array().is_some_and(|rows|rows.iter().any(|name|name==architecture)){
            return Err("E_INTEGRITY: exact independently owned image architecture".into());
        }
        let preparation=operative::field(&descriptor["preparations"],"artwork-texture")?;
        let metadata=operative::field(descriptor,"metadataPreparation")?;
        let prefix=format!("acquire/prepare/observe/image/standalone/{code}/");
        if !preparation.starts_with(&prefix)||!preparation.ends_with("/artwork-texture")||metadata!="acquire/prepare/native-record"{
            return Err("E_INTEGRITY: independent image original and metadata preparation roles".into());
        }
        let exports=&self.source.reader.manifest().manifest.exports;let mut records=serde_json::Map::new();
        for (operation,modality) in [(preparation,"image"),(metadata,"native-record")]{
            b.charge(1,0)?;let export=exports.get(operation).ok_or("E_INCOMPLETE: signed standalone image preparation export")?;
            let mechanism=export.object.to_string();
            if profile["payload"]["operations"][operation]!=mechanism{return Err("E_INTEGRITY: signed standalone image preparation differs from its manifest".into());}
            records.insert(operation.to_owned(),json!({"mechanism":mechanism,"modality":modality,"canonicalWrite":false}));
        }Ok(records)
    }
    fn corpus_info(&self,configuration:&Value,name:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        self.corpus_info_for(configuration,name,false,b,cancel)
    }
    fn corpus_info_for(&self,configuration:&Value,name:&str,metric:bool,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let declaration=configuration["corpora"].get(name).ok_or("E_PERMISSION: actual requested corpus is outside the granted source bank")?;
        require_corpus_right(declaration,if metric{"construct_owned_file"}else{"train_owned_candidate"},current_corpus_time(self)?)?;
        if declaration["kind"]=="nexus-snapshot"{
            if metric{return Err("E_PERMISSION: Nexus construction snapshots are not calibrated Character evidence banks".into());}
            return nexus::info(self,configuration,name,b);
        }
        let mut query=scoped(&declaration["resource"],configuration)?;query["id"]=query["object"].clone();query["operation"]=json!("acquisitionCorpus");query["mode"]=json!("info");
        let result=if metric{self.query_metered_retained(&query,b,cancel.clone(),"export")?}else{self.query_metered(&query,b,cancel.clone())?};
        if result["count"]!=declaration["count"]||result["indexDigest"]!=declaration["indexDigest"]||result["revision"]!=declaration["resource"]["revision"]{
            return Err("E_STALE: actual corpus index differs from its frozen acquisition grant".into());
        }
        Ok(json!({"namespace":result["namespace"],"revision":result["revision"],"object":result["object"],"count":result["count"],"indexDigest":result["indexDigest"]}))
    }
    fn corpus_sample(&self,configuration:&Value,profile:&Value,corpus:&str,ordinal:u64,reference:Option<&Value>,character_identity:Option<&str>,metric_exclusion:&Value,artwork_visit:Option<u64>,artwork_role:Option<&str>,allow_animation_memo:bool,mut cache:Option<&mut prepared_cache::Cache<'_>>,nexus_index:&mut nexus::IndexRead,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let declaration=configuration["corpora"].get(corpus).ok_or("E_PERMISSION: actual selected corpus grant")?;
        let metric=character_identity.is_some();
        let purpose=if metric{"construct_owned_file"}else{"train_owned_candidate"};
        require_corpus_right(declaration,purpose,current_corpus_time(self)?)?;
        let result=if declaration["kind"]=="nexus-snapshot"{
            if metric{return Err("E_PERMISSION: Nexus construction snapshots are not calibrated Character evidence banks".into());}
            nexus_index.sample(self,configuration,corpus,ordinal,b)?
        }else{
            let mut query=scoped(&declaration["resource"],configuration)?;query["id"]=query["object"].clone();query["operation"]=json!("acquisitionCorpus");query["mode"]=json!("sample");query["ordinal"]=json!(ordinal);
            if metric{self.query_metered_retained(&query,b,cancel.clone(),"export")?}else{self.query_metered(&query,b,cancel.clone())?}};
        if metric&&result["partitionPolicy"]!="character-metric-only-with-live-rights-and-independent-group-exclusion"{
            return Err("E_PERMISSION: calibrated Character inputs need the signed metric-only native corpus index".into());
        }
        let partition=if metric{"character-metric"}else{"construction"};
        // Compare indexed authority before any raw-source preparation.
        let indexed_roots=if let Some(reference)=reference{Some(selected_source_roots(reference,&result,b)?)}else{None};
        let actual_row=if declaration["kind"]=="nexus-snapshot"{nexus::resolved_sample(&result["sample"],configuration)?}else{result["sample"].clone()};let row=&actual_row;
        require_corpus_right(declaration,purpose,current_corpus_time(self)?)?;
        if declaration.get("indexDigest").is_some_and(|expected|result["indexDigest"]!=*expected)||result["ordinal"]!=ordinal||row["partition"]!=partition||row["rightsReceipt"]!=declaration["rightsReceipt"]{
            return Err("E_PERMISSION: actual original corpus sample is not currently granted construction evidence".into());
        }
        let groups={
            let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
            let _temporary=self.reserve_external(bytes.checked_mul(4).ok_or("E_LIMIT: original cohort comparison")?)?;
            construction_groups(row,&configuration["protectedGroups"],b)?
        };
        let _cohorts=self.reserve_external(crate::native_program::value_bytes(&groups,b.limits.memory_bytes,0)?)?;
        let sources=row["sources"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: real original media or native source observations required")?;
        match_original_selection(reference.and_then(|selection|selection.get("evidenceRoots")),&result["sampleDigest"],sources,b)?;
        if metric{
            let selected=reference.and_then(|selection|selection.get("evidenceRoots")).and_then(Value::as_array).ok_or("E_EVIDENCE: exact calibrated original roots are mandatory")?;
            for source in sources.values(){
                b.charge(1,0)?;
                let root=if source["kind"]=="native-record" {&source["digest"]}else{&source["sha256"]};
                if !selected.contains(root){return Err("E_PERMISSION: a calibrated source root lies outside the explicit Character evidence selection".into());}
            }
        }else if !metric_exclusion.is_null(){
            // Fail before raw-source preparation, not after a prohibited
            // original has already passed through an ordinary learned encoder.
            let mut roots=vec![&result["sampleDigest"]];
            for source in sources.values(){
                b.charge(1,0)?;
                roots.push(if source["kind"]=="native-record"{&source["digest"]}else{&source["sha256"]});
            }
            exclude_character_metric_overlap(&groups,&json!(roots),metric_exclusion,b)?;
        }
        let maximum=configuration["graphAcquisition"]["maximumSampleBytes"].as_u64().filter(|n|*n>0).ok_or("E_RESOURCE: actual prepared sample byte grant")?;
        if metric&&row.get("preparations").is_some_and(|v|v.as_array().is_none_or(|rows|!rows.is_empty())){
            return Err("E_PERMISSION: calibrated-only K01 rows may not prescribe statistical preparation".into());
        }
        let mut originals=serde_json::Map::new();let mut media=serde_json::Map::new();let mut metric_ports=BTreeMap::new();let mut metric_occurrences=serde_json::Map::new();let mut metric_media_occurrences=serde_json::Map::new();
        let mut port_reservations=Vec::new();
        let mut evidence=BTreeSet::from([operative::field(&result,"sampleDigest")?.to_owned()]);
        let mut retained=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?;let mut handles=BTreeMap::new();
        for(name,source)in sources{
            b.branch()?;require_corpus_right(declaration,purpose,current_corpus_time(self)?)?;
            let handle=scoped(&source["resource"],configuration)?;let mut query=handle.clone();query["id"]=handle["object"].clone();
            let mut metric_port=None;
            if metric{
                let (hash,mime)=match source["kind"].as_str(){
                    Some("native-record")=>(&source["digest"],None),
                    Some("original-media")=>(&source["sha256"],Some(operative::field(source,"mime")?)),
                    _=>return Err("E_TYPE: actual calibrated original source representation".into()),
                };
                if !character_metric_port_admitted(profile,character_identity,&handle,hash,mime,b)?{
                    return Err("E_PERMISSION: selected calibrated original is not enrolled for this exact Character".into());
                }
            }
            if source["kind"]=="native-record"{
                query["operation"]=json!("get");let actual=if metric{self.query_metered_retained(&query,b,cancel.clone(),"export")?}else{self.query_metered(&query,b,cancel.clone())?};
                let record=actual["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_EVIDENCE: actual paired native label record")?[0].clone();
                if operative::digest("native-acquisition-native-record",&record)?!=operative::field(source,"digest")?{return Err("E_STALE: exact paired native source record changed".into());}
                evidence.insert(operative::field(source,"digest")?.to_owned());
                if character_metric_port_admitted(profile,character_identity,&handle,&source["digest"],None,b)?{
                    metric_port=Some(metric_native_original(&handle,&source["digest"],&record,&row["rightsReceipt"]));
                    let occurrence=metric_native_occurrence(source,&handle);
                    let bytes=crate::native_program::value_bytes(&occurrence,b.limits.memory_bytes,0)?;
                    retained=retained.checked_add(bytes).ok_or("E_LIMIT: actual K01 calibrated source occurrence state")?;
                    port_reservations.push(self.reserve_external(bytes.checked_add(1024)
                        .ok_or("E_LIMIT: retained original K01 occurrence")?)?);
                    metric_occurrences.insert(name.clone(),occurrence);
                }
                originals.insert(name.clone(),record);
            }else if source["kind"]=="original-media"{
                query["operation"]=json!("resourceInfo");let actual=if metric{self.query_metered_retained(&query,b,cancel.clone(),"export")?}else{self.query_metered(&query,b,cancel.clone())?};
                if actual["info"]["sha256"]!=source["sha256"]||actual["info"]["size"]!=source["bytes"]||actual["info"]["mime"]!=source["mime"]{
                    return Err("E_STALE: acquisition needs the actual original byte identity and media representation".into());
                }
                Digest::from_str(operative::field(source,"sha256")?)?;evidence.insert(operative::field(source,"sha256")?.to_owned());originals.insert(name.clone(),actual["info"].clone());
                let asset_name=format!("source/{}@{}/{}",operative::field(&handle,"namespace")?,operative::field(&handle,"revision")?,operative::field(&handle,"object")?);
                let descriptor=json!({"bytes":actual["info"]["size"],"size":actual["info"]["size"],"sha256":actual["info"]["sha256"],"chunks":actual["info"]["chunks"],"mime":actual["info"]["mime"]});
                let asset=if character_metric_port_admitted(profile,character_identity,&handle,&source["sha256"],source["mime"].as_str(),b)?{
                    let(asset,port)=metric_media_original(source,&handle,&descriptor,&row["rightsReceipt"],&asset_name);
                    metric_port=Some(port);
                    let occurrence=metric_media_occurrence(source,&handle);
                    let bytes=crate::native_program::value_bytes(&occurrence,b.limits.memory_bytes,0)?;
                    retained=retained.checked_add(bytes).ok_or("E_LIMIT: actual K01 calibrated media occurrence state")?;
                    port_reservations.push(self.reserve_external(bytes.checked_add(1024)
                        .ok_or("E_LIMIT: retained original K01 media occurrence")?)?);
                    metric_media_occurrences.insert(name.clone(),occurrence);
                    asset
                }else{
                    let mut asset=json!({"origin":"observed-input","state":"materialized-evidence",
                        "resource":handle,"descriptor":descriptor,
                        "evidence":[source["sha256"]],"canonicalAssetId":source["canonicalAssetId"],
                        "provenance":source["provenance"],"claimsCanonicalTruth":false});
                    for key in ["groups","memoryRights","clockEvidence"]{if let Some(value)=source.get(key){asset[key]=value.clone();}}
                    asset
                };
                if !check_reused_original(media.get(&asset_name),&asset,b)?{
                    let bytes=crate::native_program::value_bytes(&asset,b.limits.memory_bytes,0)?;
                    retained=retained.checked_add(bytes).ok_or("E_LIMIT: actual original media catalog state")?;
                    port_reservations.push(self.reserve_external(bytes.checked_add(1024)
                        .ok_or("E_LIMIT: retained original media catalog asset")?)?);
                    media.insert(asset_name,asset);
                }
            }else{return Err("E_EVIDENCE: descriptions or generated labels cannot replace actual acquisition sources".into());}
            retained=retained.checked_add(crate::native_program::value_bytes(originals.get(name).ok_or("E_INVARIANT: actual source")?,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: source preparation state")?;
            if let Some(port)=metric_port{
                let bytes=crate::native_program::value_bytes(&port,b.limits.memory_bytes,0)?;
                retained=retained.checked_add(bytes).ok_or("E_LIMIT: actual K01 calibrated source port state")?;
                port_reservations.push(self.reserve_external(bytes.checked_add(1024).ok_or("E_LIMIT: actual K01 calibrated source port")?)?);
                let pin=format!("{}@{}/{}",operative::field(&handle,"namespace")?,operative::field(&handle,"revision")?,operative::field(&handle,"object")?);
                if metric_ports.insert(pin,port.clone()).is_some_and(|earlier|earlier!=port){
                    return Err("E_CONFLICT: actual original K01 source ports disagree on one immutable source".into());
                }
            }
            if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: paired original-source metadata working set".into());}handles.insert(name.clone(),handle);
        }
        if indexed_roots.as_ref().is_some_and(|roots|roots!=&evidence){
            return Err("E_INTEGRITY: actual resolved original and paired metadata differ from their indexed source bindings".into());
        }
        if metric{
            require_corpus_right(declaration,purpose,current_corpus_time(self)?)?;
            let mut result=json!({"ordinal":ordinal,"evidence":evidence,"groups":groups,
                "corpus":corpus,"sampleDigest":result["sampleDigest"],"sourceRevision":self.source.revision(),
                "rightsReceipt":row["rightsReceipt"],"partition":partition,"mediaAssets":media,
                "characterMetricPorts":metric_ports,"characterMetricNativeOccurrences":metric_occurrences,
                "characterMetricMediaOccurrences":metric_media_occurrences});
            for key in ["provenance","memoryRights"]{if let Some(value)=row.get(key){result[key]=value.clone();}}
            if crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?>maximum{
                return Err("E_RESOURCE_EXHAUSTED: complete calibrated Character evidence and source provenance".into());
            }
            return Ok(result);
        }
        let prepared=self.corpus_preparation_roster(profile,b)?;
        let compact_numerical=configuration["derivatives"].as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(|v|matches!(v.as_str(),Some("E01"|"E02"|"E03"|"E04"|"E05"))));
        let _sources=self.reserve_external(retained.checked_mul(2).ok_or("E_LIMIT: actual source preparation ownership")?)?;
        let original_preparations=row["preparations"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: actual paired source transformations required")?;
        // Only an explicitly signed repeat-visit recipe changes its
        // conditioning window across committed corpus epochs. The source
        // identity, rights, role, original pixels and selection namespace
        // remain exact. The resolved per-epoch selection enters cache keys.
        let mut visited=Vec::new();let mut localized_replay=None;
        let preparations=if let Some(epoch)=artwork_visit{
            visited=original_preparations.clone();
            for preparation in &mut visited{
                b.branch()?;
                if matches!(preparation["selection"]["artworkVisitSchedule"].as_str(),Some("role-scale-rotation/1"|"role-scale-rotation/2"|"role-scale-rotation/3"))&&
                    preparation["operation"].as_str().is_some_and(|s|s.starts_with("acquire/prepare/observe/image/")&&(s.ends_with("/artwork-multiscale")||s.ends_with("/artwork-texture"))){
                    let role=artwork_role.ok_or("E_SCOPE: signed role-scale Artwork preparation needs its actual teaching graph")?;
                    let resolved_epoch=if let Some((exact,replay))=crate::owned_artwork_corpus::replay::select(&configuration["artworkLocalizedReplay"],
                        &originals[operative::field(preparation,"source")?],self.source.revision(),operative::field(preparation,"operation")?,&preparation["selection"],role,ordinal)?{
                        localized_replay=Some(replay);exact
                    }else{
                        if role=="codec"&&crate::owned_artwork_corpus::replay::focused(configuration){
                            return Err("E_STALE: selected original is outside the exact localized Artwork correction population".into());
                        }
                        epoch
                    };
                    crate::owned_artwork_corpus::resolve_role_visit(&mut preparation["selection"],role,ordinal,resolved_epoch)?;
                    // The newly signed role roster permits media-only acquisition.
                    // Keep legacy jobs untouched, including their texture receipt.
                    if let Some(texture_roles)=preparation["selection"]["artworkTextureRoles"].as_array(){
                        let required=texture_roles.iter().any(|v|v.as_str()==Some(role));
                        if role=="codec"&&!required{return Err("E_EVIDENCE: codec requires actual texture supervision".into());}
                        preparation["selection"]["artworkTextureRequired"]=json!(required);
                        if !required{
                            let fields=preparation["fields"].as_object_mut().ok_or("E_TYPE: Artwork media field bindings")?;
                            for field in ["texture_source","texture_residual","texture_valid"]{fields.remove(field);}
                        }
                    }
                }
                if preparation["selection"]["artworkVisitSchedule"]=="per-corpus-epoch"&&preparation["selection"]["artworkScale"]=="mixed"&&
                    preparation["operation"].as_str().is_some_and(|s|s.starts_with("acquire/prepare/observe/image/")&&(s.ends_with("/artwork-multiscale")||s.ends_with("/artwork-texture"))){
                    let seed=preparation["selection"]["artworkVisitSeed"].as_u64().ok_or("E_TYPE: signed Artwork visit seed")?;
                    preparation["selection"]["artworkVisitSeed"]=json!(seed^epoch.rotate_left(17));
                }
                if preparation["selection"]["animationVisitSchedule"]=="per-corpus-epoch"&&
                    preparation["operation"].as_str().is_some_and(|s|s.starts_with("acquire/prepare/observe/video/")){
                    let first=preparation["selection"]["animationVisit"].as_u64().ok_or("E_TYPE: signed animation visit")?;
                    preparation["selection"]["animationVisit"]=json!(first.checked_add(epoch).ok_or("E_LIMIT: animation visit window")?);
                }
                if preparation["selection"]["soundVisitSchedule"]=="per-corpus-epoch"&&preparation["operation"].as_str().is_some_and(|s|s.starts_with("acquire/prepare/observe/audio/")){
                    let first=preparation["selection"]["soundVisit"].as_u64().ok_or("E_TYPE: signed sound visit")?;
                    preparation["selection"]["soundVisit"]=json!(first.checked_add(epoch).ok_or("E_LIMIT: sound visit window")?);
                }
                if preparation["selection"]["geometryVisitSchedule"]=="per-corpus-epoch"&&
                    preparation["operation"].as_str().is_some_and(|s|s.starts_with("acquire/prepare/observe/geometry/")){
                    for field in ["geometryPatch","geometryEvents","geometryViewStudy","geometrySurfaceStudy","geometryTextureStudy"]{
                        if preparation["selection"][field]["schema"]=="asterion.original-spatial-patch-auto/1"{
                            let first=preparation["selection"][field]["window"].as_u64().ok_or("E_TYPE: signed Geometry visit window")?;
                            preparation["selection"][field]["window"]=json!(first.checked_add(epoch).ok_or("E_LIMIT: Geometry visit window")?);
                        }
                    }
                }
            }
            &visited
        }else{original_preparations};
        // Selection expressions read the same actual source records on
        // every role. Keep one bounded owning context, not a deep copy per
        // preparation operation or cache hit.
        let original_context=Value::Object(originals.clone());
        let (cache_key,portable_key)=if let Some(cache)=cache.as_deref().filter(|cache|cache.maximum_entry()>=1024&&
            row["memoryRights"]["remember"]!=false&&sources.values().all(|source|source["memoryRights"]["remember"]!=false)){
            let mut signature=json!({"producer":self.source.namespace(),"revision":self.source.revision(),"corpus":corpus,
                "ordinal":ordinal,"index":result["indexDigest"],"sample":result["sampleDigest"],"purpose":purpose,
                "rights":row["rightsReceipt"],"sources":handles.iter().map(|(name,handle)|(name,prepared_cache::resource_pin(handle))).collect::<BTreeMap<_,_>>(),
                "preparations":preparations});
            if compact_numerical{signature["preparedRepresentation"]=json!("f32le-hex/1");}
            // The local key binds the current work/corpus. The reusable
            // key omits changing corpus ordinals and transient handles only
            // after binding exact actual original content and selections.
            let mut original_digests=BTreeMap::new();let mut media_recipes=Vec::new();
            // Fresh standalone image courses may reuse revision-neutral
            // original raster tensors when the exact signed native
            // preparation export, contract, closure, rights and resolved
            // source window have not changed. This excludes general
            // custom programs, native metadata and every previous policy.
            let standalone_code=if configuration["preparedObservationCache"]["projectionIdentity"]=="standalone-image-export-content/1"{
                self.standalone_image_training_source()
            }else{None};
            let mut export_identity=Vec::new();let mut exact_image=standalone_code.is_some();
            for (name,original) in &originals{
                b.branch()?;if sources[name]["kind"]!="original-media"{continue;}
                // The exact original's SHA and MIME describe the decoder
                // input. Chunk identities are retained too; provider/session
                // addresses must not determine reusable content identity.
                let content=json!({"sha256":original["sha256"],"size":original["size"],"mime":original["mime"],"chunks":original["chunks"]});
                original_digests.insert(name,operative::digest_metered("actual-prepared-original-content/1",&content,&mut |n|b.charge(n,0))?);
            }
            for recipe in preparations{
                b.branch()?;let name=operative::field(recipe,"source")?;
                if sources[name]["kind"]=="original-media"{
                    media_recipes.push(json!({"source":name,"operation":recipe["operation"],"fields":recipe["fields"],
                        "selection":select(&recipe["selection"],&original_context,b,0)?}));
                    if let Some(code)=standalone_code.as_deref().filter(|_|exact_image){
                        let operation=operative::field(recipe,"operation")?;
                        let prefix=format!("acquire/prepare/observe/image/standalone/{code}/");
                        let known_fields=recipe["fields"].as_object().is_some_and(|fields|!fields.is_empty()&&fields.values().all(|pointer|
                            matches!(pointer.as_str(),Some("/media"|"/valid"|"/textureSource"|"/textureResidual"|"/textureValid"))));
                        if operation.starts_with(&prefix)&&operation.ends_with("/artwork-texture")&&known_fields&&
                            prepared.get(operation).is_some_and(|row|row["modality"]=="image"&&row["canonicalWrite"]==false){
                            let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: exact original raster export")?;
                            if prepared[operation]["mechanism"]!=export.object.to_string(){return Err("E_INTEGRITY: exact raster export enrollment".into());}
                            let policy=crate::native_session::projection_bounded(&export.policy,64<<10)?;
                            export_identity.push(json!({"object":export.object.to_string(),"contract":export.contract.to_string(),
                                "closure":export.closure.to_string(),"policy":policy,"enrollment":prepared[operation]}));
                        }else{exact_image=false;}
                    }
                }
            }
            let portable=if media_recipes.is_empty(){None}else{
                let mut identity=json!({"producer":self.source.namespace(),"revision":self.source.revision(),
                    "purpose":purpose,"actualOriginals":original_digests,"preparations":media_recipes,"compactNumerical":compact_numerical});
                if exact_image&&export_identity.len()==media_recipes.len(){
                    identity.as_object_mut().ok_or("E_TYPE: actual original preparation identity")?.remove("revision");
                    identity["projectionIdentity"]=json!("standalone-image-export-content/1");
                    identity["exactNativePreparationExports"]=json!(export_identity);
                }
                Some(prepared_cache::portable_key(&identity,b)?)
            };
            (Some(cache.key(&signature,b)?),portable)
        }else{(None,None)};
        let cached=match (cache_key.as_deref(),cache.as_deref_mut()){
            (Some(key),Some(bank))=>bank.load(key,portable_key.as_deref(),self,b)?,
            _=>None,
        };
        let mut fields=serde_json::Map::new();let mut receipts=Vec::new();let mut used=BTreeSet::new();let mut bytes=0u64;let mut field_retention=Vec::new();
        let mut animation_observation_reuse=false;
        if let Some((mut cached,resident,historical_media))=cached{
            // A historical projection is not a source lease. Reestablish
            // live export retention on each exact consumed source and
            // reconstruct receipts with *current* transient handles.
            field_retention.push(resident);
            let mut prior_receipts=std::mem::take(cached["preparation"].as_array_mut().filter(|rows|historical_media||rows.len()==preparations.len())
                .ok_or("E_INTEGRITY: retained preparation incidence")?);
            fields=std::mem::take(cached["fields"].as_object_mut().filter(|rows|!rows.is_empty())
                .ok_or("E_INTEGRITY: retained prepared fields")?);
            if historical_media{
                let mut selected=BTreeSet::new();
                for preparation in preparations{
                    let source=operative::field(preparation,"source")?;
                    if sources[source]["kind"]=="original-media"{
                        for field in preparation["fields"].as_object().ok_or("E_TYPE: portable media fields")?.keys(){selected.insert(field.clone());}
                    }
                }
                fields.retain(|name,_|selected.contains(name));
                if selected.iter().any(|name|!fields.contains_key(name)){return Err("E_INTEGRITY: portable media field roster".into());}
            }
            for (index,preparation) in preparations.iter().enumerate(){
                b.branch()?;
                let source=operative::field(preparation,"source")?;let operation=operative::field(preparation,"operation")?;
                let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual raw preparation export")?;
                let enrolled=prepared.get(operation).ok_or("E_PERMISSION: retained preparation is outside current owned enrollment")?;
                if enrolled["mechanism"]!=export.object.to_string(){return Err("E_INTEGRITY: current preparation export changed".into());}
                if historical_media&&sources[source]["kind"]=="native-record"{
                    // The current metadata/query receipt belongs to this
                    // exact new signed corpus. Re-evaluate only this cheap
                    // operation; do not reuse previous ratings, tags or
                    // provider snapshot claims along with cached pixels.
                    let handle=handles.get(source).ok_or("E_PERMISSION: current native record scope")?;
                    let selection=select(&preparation["selection"],&original_context,b,0)?;
                    require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                    let output=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),
                        "inputs":{"resource":handle,"selection":selection,"revision":self.source.revision()}}),b,cancel.clone())?;
                    require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                    self.check_output_retention(&output["dependencies"],"export",cancel)?;
                    if enrolled["modality"]!="native-record"||output["result"]["canonicalWrite"]!=false||output["result"]["empiricalTruthNotInvented"]!=true||
                        output["result"]["sourceRevision"]!=self.source.revision()||output["result"]["source"]["resource"]!=*handle||
                        output["result"]["fields"]["native"]!=originals[source]||output["receipt"].is_null(){
                        return Err("E_INTEGRITY: current native metadata preparation is not the selected record".into());
                    }
                    let extent=crate::native_program::value_bytes(&output,b.limits.memory_bytes,0)?;let _output=self.reserve_external(extent)?;
                    for (field,pointer) in preparation["fields"].as_object().ok_or("E_TYPE: current metadata field bindings")?{
                        let value=output["result"]["fields"].pointer(pointer.as_str().ok_or("E_TYPE: current metadata pointer")?).ok_or("E_EVIDENCE: current metadata field")?;
                        let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
                        field_retention.push(self.reserve_external(extent.checked_add(1024).ok_or("E_LIMIT: current prepared metadata")?)?);
                        fields.insert(field.clone(),value.clone());
                    }
                    used.insert(source.to_owned());receipts.push(json!({"operation":operation,"source":source,"sourceObservation":output["result"]["source"],
                        "execution":operative::digest("native-acquisition-preparation-execution",&output["receipt"])?,"fields":preparation["fields"]}));continue;
                }
                let record=if historical_media{prior_receipts.iter_mut().find(|row|row["operation"]==operation&&row["source"]==source&&row["fields"]==preparation["fields"])}
                    else{prior_receipts.get_mut(index)}.ok_or("E_INTEGRITY: missing retained prepared medium")?;
                if record["operation"]!=operation||
                    record["source"]!=source||record["fields"]!=preparation["fields"]{
                    return Err("E_INTEGRITY: retained projection no longer obeys its exact signed preparation".into());
                }
                Digest::from_str(operative::field(record,"execution")?)?;
                let handle=handles.get(source).ok_or("E_PERMISSION: retained projection original is outside actual source scope")?;
                if used.insert(source.to_owned()){
                    require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                    let mut query=handle.clone();query["id"]=handle["object"].clone();
                    let actual=if sources[source]["kind"]=="native-record"{
                        query["operation"]=json!("get");
                        let current=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                        let row=current["records"].as_array().filter(|rows|rows.len()==1)
                            .ok_or("E_INTEGRITY: actual renewed original record scope")?;
                        row[0]==originals[source]
                    }else{
                        query["operation"]=json!("resourceInfo");
                        let current=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                        current["info"]==originals[source]
                    };
                    if !actual{return Err("E_STALE: exact original changed while refreshing cached preparation authority".into());}
                }
                let observed=record["sourceObservation"].as_object_mut().ok_or("E_INTEGRITY: retained preparation source observation")?;
                if sources[source]["kind"]=="original-media"{
                    let original=&originals[source];
                    let selection=select(&preparation["selection"],&original_context,b,0)?;
                    for (field,expected) in [("sha256",&original["sha256"]),("bytes",&original["size"]),("mime",&original["mime"]),
                        ("selection",&selection),("modality",&enrolled["modality"])]{
                        if observed.get(field)!=Some(expected){return Err("E_INTEGRITY: retained prepared original/selection changed".into());}
                    }
                }
                if observed["modality"]=="video"&&sources[source]["kind"]=="original-media"{animation_observation_reuse=true;}
                observed.insert("resource".into(),handle.clone());
                receipts.push(std::mem::take(record));
            }
        }else{
            let mut transferable=cache_key.is_some();
            for preparation in preparations{
                b.branch()?;let operation=operative::field(preparation,"operation")?;let enrolled=prepared.get(operation).ok_or("E_PERMISSION: raw preparation is not an actual owned mechanism")?;
                let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual raw preparation export")?;
                if enrolled["mechanism"]!=export.object.to_string(){return Err("E_INTEGRITY: source preparation enrollment differs from actual signed export".into());}
                let source=operative::field(preparation,"source")?;let handle=handles.get(source).ok_or("E_PERMISSION: preparation source outside actual paired evidence")?;used.insert(source.to_owned());
                if (enrolled["modality"]=="native-record")!=(sources[source]["kind"]=="native-record"){return Err("E_TYPE: native labels and original media need their actual source preparation path".into());}
                let selection=select(&preparation["selection"],&original_context,b,0)?;
                let request=json!({"operation":operation,"revision":self.source.revision(),"inputs":{"resource":handle,"selection":selection,"revision":self.source.revision()}});
                require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                let output=self.invoke_metered(&request,b,cancel.clone())?;
                require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                // These exact observations become independently portable learned
                // parameters and owned evidence. Local-only temporary clipping
                // cannot be widened into an exported acquisition artifact.
                self.check_output_retention(&output["dependencies"],"export",cancel)?;
                let original_only=prepared_cache::original_only(&output["dependencies"],handle);
                transferable&=original_only;
                if original_only&&enrolled["modality"]=="video"&&sources[source]["kind"]=="original-media"{animation_observation_reuse=true;}
                if output["result"]["canonicalWrite"]!=false||output["result"]["empiricalTruthNotInvented"]!=true||output["result"]["sourceRevision"]!=self.source.revision()||output["result"]["source"]["resource"]!=*handle{
                    return Err("E_INTEGRITY: actual raw preparation lost original authority, source or selection".into());
                }
                // Bind the consumed observation to the independent source query,
                // not merely the preparation provider's asserted authority flags.
                let observed=&output["result"]["source"];
                if output["receipt"].is_null(){return Err("E_INTEGRITY: actual raw preparation receipt absent".into());}
                if sources[source]["kind"]=="original-media"{
                    let original=&originals[source];
                    if observed["sha256"]!=original["sha256"]||observed["bytes"]!=original["size"]||
                        observed["mime"]!=original["mime"]||observed["selection"]!=selection||
                        observed["modality"]!=enrolled["modality"]||
                        observed.get("decodedSourceSha256").is_some_and(|digest|digest!=&original["sha256"]){
                        return Err("E_INTEGRITY: prepared observation differs from actual pinned original or selection".into());
                    }
                }else if output["result"]["fields"]["native"]!=originals[source]{
                    return Err("E_INTEGRITY: prepared native label differs from actual signed source record".into());
                }
                let held=crate::native_program::value_bytes(&output,b.limits.memory_bytes,0)?;let _output=self.reserve_external(held)?;
                for(name,pointer)in preparation["fields"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: actual prepared field bindings")?{
                    let pointer=pointer.as_str().filter(|value|value.starts_with('/')).ok_or("E_TYPE: exact observed preparation field pointer")?;
                    let value=output["result"]["fields"].pointer(pointer).ok_or("E_EVIDENCE: requested actual training field is absent")?;
                    let compact=if compact_numerical&&matches!(enrolled["modality"].as_str(),Some("image"|"geometry"|"video"|"audio")){crate::native_kernels::compact_f32_source_extent(value)?}else{None};
                    let extent=match compact{Some(n)=>n,None=>crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?};
                    field_retention.push(self.reserve_external(extent.checked_add(1024).ok_or("E_LIMIT: retained preparation field")?)?);
                    let retained=if compact.is_some(){b.charge(extent,0)?;crate::native_kernels::compact_f32_source(value)?}else{value.clone()};
                    let actual=crate::native_program::value_bytes(&retained,b.limits.memory_bytes,0)?;
                    if actual>extent{return Err("E_INVARIANT: actual retained preparation exceeds reserved value extent".into());}
                    bytes=bytes.checked_add(actual).ok_or("E_LIMIT: actual paired training fields")?;
                    if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual complete prepared sample grant".into());}
                    if fields.insert(name.clone(),retained).is_some(){return Err("E_CONFLICT: actual paired field would be overwritten by another source".into());}
                }
                receipts.push(json!({"operation":operation,"source":source,"sourceObservation":output["result"]["source"],
                    "execution":operative::digest("native-acquisition-preparation-execution",&output["receipt"])?,"fields":preparation["fields"]}));
            }
            require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
            require_enlargement_original_pair(&receipts,b)?;
            if transferable&&used==sources.keys().cloned().collect(){
                if let (Some(key),Some(bank))=(cache_key.as_deref(),cache.as_deref_mut()){
                    let held=receipts.iter().try_fold(0u64,|sum,row|->Result<u64>{
                        sum.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?)
                            .ok_or_else(||"E_LIMIT: retained preparation receipts".into())
                    })?;
                    let _cache_scope=self.reserve_external(held.checked_mul(2).ok_or("E_LIMIT: prepared receipt copy")?)?;
                    let mut stripped=receipts.clone();let mut allowed=true;
                    for row in &mut stripped{
                        row["sourceObservation"].as_object_mut().ok_or("E_INTEGRITY: native preparation source observation")?.remove("resource");
                        allowed&=prepared_cache::transferable(row,b,0)?;
                    }
                    for value in fields.values(){allowed&=prepared_cache::transferable(value,b,0)?;}
                    if allowed&&bytes.checked_add(held).is_some_and(|extent|extent<=bank.maximum_entry()){
                        bank.save(key,portable_key.as_deref(),&mut fields,&mut stripped,self,b)?;
                    }else if let Some(portable)=portable_key.as_deref(){
                        // Provider metadata may contain volatile addresses
                        // or the complete sample may not fit. Retain only
                        // actual transferable original-derived media fields.
                        // Move large tensors rather than clone them.
                        let mut media_receipts=Vec::new();let mut media_names=BTreeSet::new();let mut media_allowed=true;
                        for record in stripped{
                            let source=operative::field(&record,"source")?;
                            if sources[source]["kind"]!="original-media"{continue;}
                            media_allowed&=prepared_cache::transferable(&record,b,0)?;
                            for name in record["fields"].as_object().ok_or("E_TYPE: retained media field roster")?.keys(){media_names.insert(name.clone());}
                            media_receipts.push(record);
                        }
                        for name in &media_names{media_allowed&=prepared_cache::transferable(fields.get(name).ok_or("E_INTEGRITY: prepared media field absent")?,b,0)?;}
                        if media_allowed&&!media_names.is_empty(){
                            let mut media_fields=serde_json::Map::new();
                            for name in media_names{let value=fields.remove(&name).ok_or("E_INTEGRITY: prepared media transfer")?;media_fields.insert(name,value);}
                            let saved=bank.save(portable,Some(portable),&mut media_fields,&mut media_receipts,self,b);
                            fields.extend(media_fields);saved?;
                        }
                    }
                }
            }
        }
        require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
        if used!=sources.keys().cloned().collect(){return Err("E_EVIDENCE: claimed acquisition source was never actually consumed".into());}
        require_enlargement_original_pair(&receipts,b)?;
        let mut sample=json!({"ordinal":ordinal,"evidence":evidence,"groups":groups,
             "corpus":corpus,"sampleDigest":result["sampleDigest"],"sourceRevision":self.source.revision(),"rightsReceipt":row["rightsReceipt"],"partition":partition,"mediaAssets":media});
        sample["fields"]=Value::Object(fields);
        if let Some(replay)=localized_replay{crate::owned_artwork_corpus::replay::verify(&replay,&receipts)?;sample["artworkLocalizedReplay"]=replay;}
        sample["preparation"]=Value::Array(receipts);
        // Private only: the actual E04 teacher removes this marker before
        // the sample is consumed. The source must have granted remembrance
        // and actual original-only export retention, including cache hits.
        if allow_animation_memo&&cache_key.is_some()&&animation_observation_reuse{
            sample["animationObservationReuseAuthorized"]=json!(true);
        }
        if !metric_ports.is_empty(){sample["characterMetricPorts"]=json!(metric_ports);}
        if !metric_occurrences.is_empty(){sample["characterMetricNativeOccurrences"]=Value::Object(metric_occurrences);}
        if !metric_media_occurrences.is_empty(){sample["characterMetricMediaOccurrences"]=Value::Object(metric_media_occurrences);}
        for key in ["provenance","memoryRights"]{if let Some(value)=row.get(key){sample[key]=value.clone();}}
        if crate::native_program::value_bytes(&sample,b.limits.memory_bytes,0)?>maximum{return Err("E_RESOURCE_EXHAUSTED: complete sample and actual provenance retention".into());}Ok(sample)
    }
    /// A signed work checkpoint freezes what was used, not a perpetual
    /// authorization to use it. Reopen exact indexes and the bounded initial
    /// original/label occurrences before fitting or exporting a private
    /// candidate. This is metadata inspection, not another corpus traversal.
    fn revalidate_ordinary_corpus_sources(&self,configuration:&Value,state:&Value,usage:RetainedCorpusUse,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let portable=usage==RetainedCorpusUse::AssembledCandidate;
        if portable{admitted_portable_corpus_candidate(state)?;}
        if let Some(dependencies)=state["proposal"]["dependencies"].as_array(){
            if portable{
                // Only exact temporary Nexus input queries can be retired.
                // Independently clipped providers still need live retention.
                let mut live=Vec::new();
                for row in dependencies{
                    b.branch()?;
                    if !is_retired_nexus_query(row,state){live.push(row);}
                }
                self.check_output_retention(&json!(live),"export",cancel)?;
            }else{
                self.check_output_retention(&state["proposal"]["dependencies"],"export",cancel)?;
            }
        }
        let derivative=operative::field(&state["request"],"derivative")?;
        let original=state["request"]["evidence"].as_array().ok_or("E_INTEGRITY: exact initial construction occurrences")?;
        let bindings=state["initialEvidenceBindings"].as_array().filter(|rows|rows.len()==original.len())
            .ok_or("E_INTEGRITY: exact signed initial construction source bindings")?;
        let trained=state["corpora"].as_object().ok_or("E_INTEGRITY: actual admitted learning-bank index roster")?;
        let mut indexes=BTreeSet::new();
        for(name,expected)in trained{
            b.branch()?;
            if self.corpus_info(configuration,name,b,cancel)?!=*expected{
                return Err("E_STALE: actual learning-bank index changed before retained candidate use".into());
            }
            indexes.insert(name.as_str());
        }
        let mut nexus_index=nexus::IndexRead::default();
        for (reference,binding) in original.iter().zip(bindings){
            b.branch()?;
            if is_character_metric_reference(reference,derivative)?{continue;}
            let name=operative::field(reference,"corpus")?;
            let ordinal=reference["ordinal"].as_u64().ok_or("E_TYPE: actual initial construction ordinal")?;
            let declaration=configuration["corpora"].get(name).ok_or("E_PERMISSION: current original acquisition grant")?;
            require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
            let expected=&state["proposalCorpora"][name];
            if indexes.insert(name){
                if self.corpus_info(configuration,name,b,cancel)?!=*expected{
                    return Err("E_STALE: actual proposal corpus index changed before retained source use".into());
                }
            }else if trained.get(name).is_some_and(|index|index!=expected){
                return Err("E_STALE: learned and proposal corpus pins disagree".into());
            }
            let actual=if declaration["kind"]=="nexus-snapshot"{
                nexus_index.sample(self,configuration,name,ordinal,b)?
            }else{
                let mut query=scoped(&declaration["resource"],configuration)?;
                query["id"]=query["object"].clone();query["operation"]=json!("acquisitionCorpus");
                query["mode"]=json!("sample");query["ordinal"]=json!(ordinal);
                self.query_metered(&query,b,cancel.clone())?
            };
            check_reopened_corpus_binding(reference,binding,expected,&actual,b)?;
            if actual["sample"]["partition"]!="construction"||actual["sample"]["rightsReceipt"]!=declaration["rightsReceipt"]{
                return Err("E_PERMISSION: reopened initial source does not have its exact construction authority".into());
            }
            if portable&&declaration["kind"]=="nexus-snapshot"{
                // The signed immutable index proves the selected originals;
                // bytes selected by the compiler already live in the
                // candidate's independently hashed private spans. Provider
                // files were deliberately closed after assembly.
                require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                continue;
            }
            let row=if declaration["kind"]=="nexus-snapshot"{nexus::resolved_sample(&actual["sample"],configuration)?}else{actual["sample"].clone()};
            for source in row["sources"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: current initial source roster")?.values(){
                b.branch()?;
                let mut query=scoped(&source["resource"],configuration)?;
                query["id"]=query["object"].clone();
                match source["kind"].as_str(){
                    Some("native-record")=>{
                        query["operation"]=json!("get");
                        let current=self.query_metered(&query,b,cancel.clone())?;
                        let record=current["records"].as_array().filter(|rows|rows.len()==1).and_then(|rows|rows.first())
                            .ok_or("E_EVIDENCE: exact renewed initial native observation")?;
                        if current["revision"]!=query["revision"]||source["digest"]!=operative::digest("native-acquisition-native-record",record)?{
                            return Err("E_STALE: renewed initial observations do not bind the exact signed native record".into());
                        }
                    },
                    Some("original-media")=>{
                        query["operation"]=json!("resourceInfo");
                        let current=self.query_metered(&query,b,cancel.clone())?;
                        if current["info"]["sha256"]!=source["sha256"]||current["info"]["size"]!=source["bytes"]||current["info"]["mime"]!=source["mime"]{
                            return Err("E_STALE: renewed initial media do not bind the exact original extent".into());
                        }
                    },
                    _=>return Err("E_EVIDENCE: exact initial media or native source required".into()),
                }
            }
            require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
        }
        Ok(())
    }

    /// Reopen just the admitted port metadata under current construction
    /// authority after long-running numerical acquisition or interruption.
    /// Actual geometry and color readers still hash the consumed originals.
    fn revalidate_character_metric_ports(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if state["characterMetricExclusion"].is_null(){return Ok(());}
        let now=current_corpus_time(self)?;
        for entry in state["request"]["evidence"].as_array().ok_or("E_INTEGRITY: exact acquisition source occurrences")?{
            b.charge(1,0)?;
            if !is_character_metric_reference(entry,"K01")?{continue;}
            let name=operative::field(entry,"corpus")?;let declared=&configuration["corpora"][name];
            require_corpus_right(declared,"construct_owned_file",now)
                .map_err(|_|"E_REVOKED: the calibrated Character construction scope expired before fitting or assembly")?;
            let index=self.corpus_info_for(configuration,name,true,b,cancel)?;
            if index!=state["proposalCorpora"][name]{return Err("E_STALE: exact calibrated Character corpus index no longer bound".into());}
        }
        let mut count=0usize;
        for port in state["evidence"].as_array().ok_or("E_INTEGRITY: exact acquisition evidence")?{
            b.charge(1,0)?;
            if port["characterMetricPort"]!=true{continue;}
            count+=1;
            let mut query=scoped(&port["source"],configuration)?;query["id"]=query["object"].clone();
            if port["mime"].is_string(){
                query["operation"]=json!("resourceInfo");let info=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                if info["info"]["sha256"]!=port["sha256"]||info["info"]["size"]!=port["bytes"]||info["info"]["mime"]!=port["mime"]{
                    return Err("E_STALE: renewed Character calibrated original does not match the retained source descriptor".into());
                }
            }else{
                query["operation"]=json!("get");let actual=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                let rows=actual["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_STALE: exact signed Character calibration record no longer bound")?;
                let size=crate::native_program::value_bytes(&rows[0],b.limits.memory_bytes,0)?;b.charge(size.div_ceil(16)+1,0)?;
                if rows[0]!=port["native"]{return Err("E_STALE: renewed Character calibration record differs from the original".into());}
            }
        }
        if count==0{return Err("E_INTEGRITY: missing retained Character metric original ports".into());}
        Ok(())
    }
    /// Only the K06 deterministic fitter receives this original-resource
    /// projection; the topology proposal and optimizer consumed ordinary
    /// signed preparation records, never an embedded full source video.
    fn motion_fit_evidence(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let evidence=&state["evidence"];
        let mut selected=actual_motion_source_roots(evidence,b)?;
        if selected.is_empty(){return Ok(evidence.clone());}
        let media=state["mediaAssets"].as_object().ok_or("E_INTEGRITY: actual immutable Motion source media catalog")?;
        let mut companions=BTreeMap::<String,BTreeSet<String>>::new();
        for asset in media.values(){
            b.charge(1,0)?;
            let Some(root)=asset["descriptor"]["sha256"].as_str()else{continue;};
            let Some(works)=selected.get(root)else{continue;};
            let Some(clock)=asset.get("clockEvidence")else{continue;};
            let companion=operative::field(clock,"root")?;
            Digest::from_str(companion)?;
            if companion==root||clock["sha256"]!=companion{return Err("E_EVIDENCE: exact separate original Ugoira timing resource".into());}
            let covered=companions.entry(companion.to_owned()).or_default();
            covered.extend(works.iter().cloned());
        }
        for (root,works) in companions{selected.entry(root).or_default().extend(works);}
        let source_size=crate::native_program::value_bytes(evidence,b.limits.memory_bytes,0)?;
        let _copy=self.reserve_external(source_size)?;
        let mut result=evidence.as_array().ok_or("E_INTEGRITY: actual original Motion fitting evidence")?.clone();
        let mut cumulative=0u64;let mut held=Vec::new();
        for (root,works) in selected{
            let mut candidates=media.iter().filter(|(_,asset)|asset["descriptor"]["sha256"].as_str()==Some(root.as_str()));
            let (name,asset)=candidates.next().ok_or("E_EVIDENCE: actual requested Motion original is absent from the source corpus")?;
            if candidates.next().is_some(){return Err("E_AMBIGUOUS: one Motion original byte root binds multiple active source resource pins".into());}
            let current=scoped(&asset["resource"],configuration)?;
            let mut query=current.clone();query["id"]=current["object"].clone();query["operation"]=json!("resourceInfo");
            let info=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
            let descriptor=&asset["descriptor"];
            if info["info"]["sha256"]!=descriptor["sha256"]||info["info"]["size"]!=descriptor["size"]||
                info["info"]["mime"]!=descriptor["mime"]||info["info"]["chunks"]!=descriptor["chunks"]{
                return Err("E_STALE: original Motion evidence changed after the earlier ordinary preparation".into());
            }
            for work in &works{
                let mut covered=false;
                for row in evidence.as_array().ok_or("E_INTEGRITY: actual Motion source work roster")?{
                    b.charge(1,0)?;
                    if row["groups"].as_array().is_some_and(|groups|groups.iter().any(|v|v==work.as_str()))
                        &&row["provenance"]["nativeAcquisition"]["sources"].as_array().is_some_and(|roots|roots.iter().any(|v|v==root.as_str())){
                        covered=true;break;
                    }
                }
                if !covered{return Err("E_EVIDENCE: selected Motion original and actual source work never co-occurred in the acquired corpus".into());}
            }
            let mut row=json!({"root":root,"sha256":descriptor["sha256"],"mime":descriptor["mime"],"bytes":descriptor["size"],
                "source":current,"groups":works,"provenance":asset["provenance"],"sharedCorpusOriginalPort":true,
                "native":{"nativeResource":{"name":name,"descriptor":descriptor,"source":current},"observations":[],
                    "claimsCanonicalTruth":false},"epistemic":"uninterpreted-authorized-original-motion-source"});
            if let Some(value)=asset.get("clockEvidence"){row["native"]["clockEvidence"]=value.clone();}
            if let Some(value)=asset.get("memoryRights"){row["memoryRights"]=value.clone();}
            let bytes=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            cumulative=cumulative.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/8)
                .ok_or("E_RESOURCE_EXHAUSTED: compact native Motion original descriptors")?;
            held.push(self.reserve_external(bytes.checked_add(1024).ok_or("E_LIMIT: retained original Motion source port")?)?);
            if let Some(index)=result.iter().position(|other|other["root"]==row["root"]){
                if result[index]["sharedCorpusOriginalPort"]!=true{return Err("E_CONFLICT: prepared/acquired Motion value aliases an original byte root".into());}
                result[index]=row;
            }else{result.push(row);}
        }
        Ok(Value::Array(result))
    }

    fn corpus_enrollment(&self,profile:&Value,operation:&str,b:&mut Budget<'_>)->Result<(String,Value)>{
        let entry=&profile["payload"]["data"]["nativeAcquisitionOperations"][operation];
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: actual owned topology-acquisition export")?;
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual acquisition mechanism")?;
        let id=operative::field(&mechanism["payload"],"program")?;
        if entry["source"]!="owned-architecture-corpus"||entry["program"]!=id||entry["mechanism"]!=export.object.to_string()||mechanism["payload"]["acquisitionGrantRequired"]!=true{
            return Err("E_PERMISSION: exact independently owned topology-acquisition enrollment required".into());
        }
        let program=self.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: actual owned acquisition program")?["payload"].clone();
        if program["source"]!="owned-architecture-corpus"||program["schema"]!="asterion.native-acquisition/1"{return Err("E_TYPE: actual native architecture acquisition program".into());}
        Ok((export.object.to_string(),program))
    }
    fn corpus_parents(&self,profile:&Value,proposal:&Value,b:&mut Budget<'_>)->Result<(Value,memory::Reservation)>{
        let limit=self.available_memory()?.min(b.limits.memory_bytes);
        let mut held=self.reserve_external(limit)?;
        let wanted=b.with_memory_cap(limit,|b|crate::owned_graph::inherited_parameter_keys(proposal,b))?;
        let mut parents=serde_json::Map::new();
        if wanted.is_empty(){held.shrink(0)?;return Ok((Value::Object(parents),held));}
        let entries=profile["payload"]["data"]["nativeAcquisitionOperations"].as_object().ok_or("E_INCOMPLETE: actual acquisition enrollment")?;
        let mut scanned=BTreeSet::new();let mut retained=0;
        let mut roster=wanted.iter().try_fold(1024u64,|sum,key|sum.checked_add(key.len()as u64).and_then(|n|n.checked_add(256))
            .ok_or("E_LIMIT: retained parent-selection roster"))?;
        for entry in entries.values().filter(|entry|entry["source"]=="authenticated-operational-episodes"){
            b.branch()?;
            let id=operative::field(entry,"program")?;
            if scanned.contains(id){continue;} // Another alias for the exact same immutable catalog.
            roster=roster.checked_add(128).ok_or("E_LIMIT: retained parent-catalog identity roster")?;
            let decode_room=parent_catalog_room(limit,roster,retained,0)?;
            scanned.insert(id);
            let program=b.with_memory_cap(decode_room,|b|self.source.record("objects",id,b))?
                .ok_or("E_INCOMPLETE: actual acquired parent catalog")?;
            let catalog=crate::native_program::value_bytes(&program,decode_room,0)?;
            let selected_limit=parent_catalog_room(limit,roster,0,catalog)?;
            collect_selected_parent_descriptors(&wanted,&program["payload"]["parameters"],&mut parents,&mut retained,selected_limit,b)?;
        }
        if parents.len()!=wanted.len(){return Err("E_PERMISSION: an exact selected inherited parameter is not in the file's actual acquired parent catalog".into());}
        drop(scanned);drop(wanted);
        held.shrink(retained.checked_add(1024).ok_or("E_LIMIT: retained admitted parent descriptor map")?)?;
        Ok((Value::Object(parents),held))
    }

    fn admit_corpus_proposal(&self,configuration:&Value,profile:&Value,enrollment:&Value,proposal:&Value,b:&mut Budget<'_>)->Result<crate::owned_graph::Checked>{
        // Keep the selected parent map charged through the actual graph
        // admission. That admission counts its own copies and workspace.
        let limit=self.available_memory()?.min(b.limits.memory_bytes);
        b.with_memory_cap(limit,|b|{
            let (parents,_parent_residency)=self.corpus_parents(profile,proposal,b)?;
            // A new signed host grant opts into actual training dispatch.
            // Old jobs have no field and retain their original numerical program.
            if let Some(mode)=configuration["graphAcquisition"].get("trainingAcceleration"){
                if proposal["acquisition"]["device"]!="native"||proposal["acquisition"].get("acceleration").is_some(){
                    return Err("E_PERMISSION: exact ordinary native corpus accelerator grant".into());
                }
                let mut enrollment=enrollment.clone();
                enrollment["policy"]["acceleration"]=crate::native_acceleration::training_policy(mode)?;
        enrollment["policy"]["trainingAcceleration"]=mode.clone();
                let mut checked=crate::owned_graph::admit(proposal,&enrollment,&configuration["graphAcquisition"],&parents,b)?;
                pin_visual_codec_between_roles(configuration,&mut checked,b)?;Ok(checked)
            }else{
                let mut checked=crate::owned_graph::admit(proposal,enrollment,&configuration["graphAcquisition"],&parents,b)?;
                pin_visual_codec_between_roles(configuration,&mut checked,b)?;Ok(checked)
            }
        })
    }

    /// Choose a directly viable actual specialist on the fresh or inherited
    /// model. The target ladder is an engineering direction, never a claim
    /// of acquired parameters. A real resource refusal retains the existing
    /// graph; no user source or acquired tensor is discarded.
    fn capacity_choice(&self,work:&Work,configuration:&Value,profile:&Value,state:&Value,provider:&Value,observed:&serde_json::Map<String,Value>,matched_out:&mut Option<Value>,b:&mut Budget<'_>)
        ->Result<(Option<Value>,Option<Value>,Option<Value>,Option<String>)>{
        let image=matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02"));
        let (mut base,mut retention,earlier_fresh,prior_cadence,prior_matched)=if state["request"].get("incrementalParent").is_some(){
            let(_,prior,_)=self.artwork_parent(configuration,state,b)?;
            let retained=retained_parent_proposal(&prior,state)?;
            let(base,retention,fresh)=incremental_base(retained.as_ref(),provider,image,b)?;
            (base,retention,fresh,prior["teachingCadence"].clone(),prior["matchedTeachingCadence"].clone())
        }else{(provider.clone(),None,BTreeSet::new(),Value::Null,Value::Null)};
        if crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"])&&state["matchedTeachingCadence"].is_null(){
            *matched_out=Some(crate::owned_training::cadence::inherit_matched(&prior_matched,b)?);
        }
        if crate::owned_artwork_corpus::replay::focused(configuration){
            if !earlier_fresh.is_empty(){return Err("E_INCOMPATIBLE: the packed correction must not create new parameter slots".into());}
            let retained=if base!=*provider{Some(base)}else{None};
            return Ok((retained,retention,None,None));
        }
        // Upgrade existing Sound learning with its actual current shared
        // graph, not a new seed or another huge set of parameters. A focused
        // narrow correction cannot teach the complete new language, so
        // retain its exact historical semantics until an ordinary course.
        if state["request"]["derivative"]=="E05"&&!sound_replay_focus::validate(&state["request"])?{
            match sound_curriculum_successor(&base,None,b){
                Ok(Some(candidate))=>{
                    let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                    match self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b){
                        Ok(_)=>{
                            let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                            receipt["soundCurriculumUpgrade"]=json!({"previous":base["architecture"]["source"]["soundCapacityEdition"],
                                "next":candidate["architecture"]["source"]["soundCapacityEdition"],"allActualParametersAndOptimizerRetained":true,
                                "ordinaryFullLanguageCourse":true,"qualityVerified":false});
                            return Ok((Some(candidate),retention,None,None));
                        }
                        Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                            return Ok((if base!=*provider{Some(base)}else{None},retention,None,Some(error.to_string())));
                        }
                        Err(error)=>return Err(error),
                    }
                }
                Ok(None)=>{},
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    return Ok((if base!=*provider{Some(base)}else{None},retention,None,Some(error.to_string())));
                }
                Err(error)=>return Err(error),
            }
        }
        let mut interior_applied=false;let mut interior_deferred=None;
        if image{
            let extension=match crate::owned_artwork_corpus::interior::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                // Independent native teacher reconstruction preserves
                // every serving graph and old numerical parameter exactly.
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::interior::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: interior supervision must not invent learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalInteriorSupervision"]=json!({"schema":"asterion.packed-original-interior-1",
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;interior_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut codec_radiance_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::codec_radiance::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::codec_radiance::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: original codec radiance teacher must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalCodecRadianceSupervision"]=json!({"schema":crate::owned_artwork_corpus::codec_radiance::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;codec_radiance_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut refinement_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::refinement::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::refinement::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: original coarse-parent supervision must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalCoarseParentSupervision"]=json!({"schema":crate::owned_artwork_corpus::refinement::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;refinement_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut typed_observation_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::typed_observation::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::typed_observation::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: observed production typed fields must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalTypedFieldSupervision"]=json!({"schema":crate::owned_artwork_corpus::typed_observation::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;typed_observation_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        // Fresh eligible courses can bridge exact observed typed graph
        // relations across page boundaries. Keep every prior parameter and
        // the historical /1 teacher intact. /2 is an explicit independently
        // reconstructed native successor, not a reinterpretation of /1.
        let mut relational_typed_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::typed_observation::construct_relational(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::typed_observation::exact_relational_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: observed cross-page typed relations must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalRelationalTypedFieldSupervision"]=json!({"schema":crate::owned_artwork_corpus::typed_observation::RELATIONAL_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;relational_typed_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut reviewed_spatial_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::typed_observation::construct_spatial(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::typed_observation::exact_spatial_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: reviewed spatial source conditioning must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalReviewedSpatialSupervision"]=json!({"schema":crate::owned_artwork_corpus::typed_observation::SPATIAL_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;reviewed_spatial_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut radiance_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::radiance::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::radiance::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: original radiance teacher must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalRadianceSupervision"]=json!({"schema":crate::owned_artwork_corpus::radiance::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;radiance_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut foundation_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::foundation::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::foundation::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: original foundation decoder teacher must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalFoundationEndpointSupervision"]=json!({"schema":crate::owned_artwork_corpus::foundation::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;foundation_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut foundation_context_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::foundation_context::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::foundation_context::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: native Foundation context alignment must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalFoundationNativeContextSupervision"]=json!({"schema":crate::owned_artwork_corpus::foundation_context::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;foundation_context_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut precise_numeric_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::typed_observation::construct_numeric(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::typed_observation::exact_numeric_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: native numerical precision must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalPreciseNumericSupervision"]=json!({"schema":crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;precise_numeric_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut subject_partition_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::typed_observation::construct_subject(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::typed_observation::exact_subject_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: native subject field partition must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["originalSubjectPartitionSupervision"]=json!({"schema":crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;subject_partition_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut ordinary_composition_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::composition::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::composition::exact_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: ordinary composition supervision must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["ordinaryCompositionSupervision"]=json!({"schema":crate::owned_artwork_corpus::composition::POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;ordinary_composition_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut spatial_refinement_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::refinement::construct_spatial(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::refinement::exact_spatial_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: spatial refinement supervision must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["spatialRefinementSupervision"]=json!({"schema":crate::owned_artwork_corpus::refinement::SPATIAL_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;spatial_refinement_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        let mut detail_position_applied=false;
        if image{
            let extension=match crate::owned_artwork_corpus::stochastic_detail::construct_position(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                },
                Err(error)=>return Err(error),
            };
            if let Some(candidate)=extension{
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                let checked=(||->Result<()>{
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_position_successor(&base,&candidate,b)?.is_empty(){
                        return Err("E_INTEGRITY: global detail position supervision must preserve learned parameters".into());
                    }
                    self.admit_corpus_proposal(configuration,profile,&enrollment,&candidate,b)?;Ok(())
                })();
                match checked{
                    Ok(())=>{
                        let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                        receipt["detailGlobalCoordinatesSupervision"]=json!({"schema":crate::owned_artwork_corpus::stochastic_detail::POSITION_POLICY,
                            "learnedParametersUnchanged":true,"servingHeadsUnchanged":true,"qualityVerified":false});
                        base=candidate;detail_position_applied=true;
                    }
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                    Err(error)=>return Err(error)
                }
            }
        }
        if image&&state["request"].get("incrementalParent").is_some()&&earlier_fresh.is_empty()&&
            state["request"].get("specialistCapacityGrowth").is_some(){
            let extension=match crate::owned_artwork_corpus::stochastic_detail::construct_radiance(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                }
                Err(error)=>return Err(error),
            };
            if let Some(mut next)=extension{
                let capacity=crate::owned_artwork_corpus::stochastic_detail::radiance_capacity(&base,b)?;
                let bytes=capacity["sumOfNewNodeF32Bytes"].as_u64().ok_or("E_LIMIT: actual detail radiance activation")?;
                let prepared=capacity["derivedStateTargetSupportBytes"].as_u64().unwrap_or(0);
                let memory=bytes.checked_mul(4).and_then(|v|v.checked_add(prepared.checked_mul(2)?)).ok_or("E_LIMIT: radiance training workspace")?;
                let work=bytes.checked_mul(8).and_then(|v|v.checked_add(prepared.checked_mul(8)?)).ok_or("E_LIMIT: radiance training work")?;
                let maximum=state["request"]["specialistCapacityGrowth"]["maximumTrainingWork"].as_u64().ok_or("E_TYPE: actual detail radiance grant")?;
                if memory<=self.available_memory()?.min(b.limits.memory_bytes)/2&&work<=maximum&&
                    prepared<=next["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: actual signed sample grant")?{
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_radiance_successor(&base,&next,b)?.is_empty(){return Err("E_INTEGRITY: radiance course changed actual parameter slots".into());}
                    let semantic_acquired=state["incrementalLineage"]["retainedSemanticDetailTeacher"].is_object();
                    let (selected,roles)=detail_radiance_course_parameters(&next,semantic_acquired,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if course["activeRoles"]!=json!(roles){return Err("E_INTEGRITY: exact original detail radiance teaching role".into());}
                    let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                    match self.admit_corpus_proposal(configuration,profile,&enrollment,&next,b){
                        Ok(_)=>{
                            let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                            receipt["detailRadianceCourse"]=json!({"schema":crate::owned_artwork_corpus::stochastic_detail::RADIANCE_POLICY,
                                "capacity":capacity,"semanticAcquired":semantic_acquired,"selected":selected,"roles":roles,"course":course,"qualityVerified":false});
                            return Ok((Some(next),retention,None,None));
                        }
                        Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                        Err(error)=>return Err(error),
                    }
                }else{interior_deferred=Some("Actual resource grant cannot yet admit the original detail radiance objective".into());}
            }
        }
        // A genuine missing 2-D global relation mechanism is an explicit
        // independently teachable branch, not indiscriminate width growth.
        // Its zero terminal preserves the incumbent while the new slots
        // learn exact authored x/y composition. Use this specific course
        // before considering unrelated deep specialist expansion.
        if image&&state["request"].get("specialistCapacityGrowth").is_some(){
            let current=declared_parameters(&base)?;
            let occupied=work.storage_footprint(b)?.bytes;
            let inherited=state["request"].get("incrementalParent").is_some();
            let base_reserve=if inherited{0}else{current.checked_mul(40).ok_or("E_LIMIT: direct retained checkpoint and rollback")?};
            let additional=work.storage.saturating_sub(occupied).saturating_sub(base_reserve)
                .min(self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64()).unwrap_or(u64::MAX));
            let available=self.available_memory()?.min(b.limits.memory_bytes)/2;
            let maximum_work=state["request"]["specialistCapacityGrowth"]["maximumTrainingWork"].as_u64()
                .ok_or("E_TYPE: actual hierarchical scene work grant")?;
            let mut candidate=base.clone();
            let mut plans=serde_json::Map::new();
            let mut new_slots=BTreeSet::new();
            let(mut params,mut logical,mut activation,mut operation)=(0u64,0u64,0u64,0u64);
            // Admit both independent missing global mechanisms together
            // whenever the real device grant allows. No forced intermediate
            // edition. The existing exact grid-only lineage remains valid.
            for kind in ["latent-detail","independent-detail-flow","detail-condition-course","detail-radiance-course","detail-semantic","scene-grid","coarse-velocity","fine-velocity","flow-detail-endpoint"]{
                if kind=="flow-detail-endpoint"&&inherited{continue;}
                if matches!(kind,"detail-condition-course"|"detail-radiance-course")&&inherited&&!plans.contains_key("independent-detail-flow"){continue;}
                let extension=match if kind=="flow-detail-endpoint"{crate::owned_artwork_corpus::flow_detail::construct(&candidate,b)}
                    else if kind=="latent-detail"{crate::owned_artwork_corpus::latent_detail::construct(&candidate,b)}
                    else if kind=="independent-detail-flow"{crate::owned_artwork_corpus::stochastic_detail::construct(&candidate,b)}
                    else if kind=="detail-condition-course"{crate::owned_artwork_corpus::stochastic_detail::construct_robust(&candidate,b)}
                    else if kind=="detail-radiance-course"{crate::owned_artwork_corpus::stochastic_detail::construct_radiance(&candidate,b)}
                    else if kind=="detail-semantic"{crate::owned_artwork_corpus::stochastic_detail::construct_semantic(&candidate,b)}
                    else if kind=="scene-grid"{crate::owned_artwork_corpus::scene_grid::construct(&candidate,b)}
                    else if kind=="coarse-velocity"{crate::owned_artwork_corpus::coarse_velocity::construct(&candidate,b)}
                    else{crate::owned_artwork_corpus::fine_velocity::construct(&candidate,b)}{
                    Ok(value)=>value,
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                        interior_deferred=Some(error.to_string());None
                    }
                    Err(error)=>return Err(error),
                };
                let Some(next)=extension else{continue;};
                let (capacity,slots)=if kind=="flow-detail-endpoint"{
                    (crate::owned_artwork_corpus::flow_detail::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::flow_detail::exact_successor(&candidate,&next,b)?)
                }else if kind=="latent-detail"{
                    (crate::owned_artwork_corpus::latent_detail::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::latent_detail::exact_successor(&candidate,&next,b)?)
                }else if kind=="independent-detail-flow"{
                    (crate::owned_artwork_corpus::stochastic_detail::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::stochastic_detail::exact_successor(&candidate,&next,b)?)
                }else if kind=="detail-condition-course"{
                    (crate::owned_artwork_corpus::stochastic_detail::robust_capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::stochastic_detail::exact_robust_successor(&candidate,&next,b)?)
                }else if kind=="detail-radiance-course"{
                    (crate::owned_artwork_corpus::stochastic_detail::radiance_capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::stochastic_detail::exact_radiance_successor(&candidate,&next,b)?)
                }else if kind=="detail-semantic"{
                    (crate::owned_artwork_corpus::stochastic_detail::semantic_capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::stochastic_detail::exact_semantic_successor(&candidate,&next,b)?)
                }else if kind=="scene-grid"{
                    (crate::owned_artwork_corpus::scene_grid::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::scene_grid::exact_successor(&candidate,&next,b)?)
                }else if kind=="coarse-velocity"{
                    (crate::owned_artwork_corpus::coarse_velocity::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::coarse_velocity::exact_successor(&candidate,&next,b)?)
                }else{
                    (crate::owned_artwork_corpus::fine_velocity::capacity(&candidate,b)?,
                        crate::owned_artwork_corpus::fine_velocity::exact_successor(&candidate,&next,b)?)
                };
                let n=capacity["newParameters"].as_u64().ok_or("E_LIMIT: actual hierarchical learned extent")?;
                if declared_parameters(&next)?.checked_sub(declared_parameters(&candidate)?)!=Some(n)||
                    slots.iter().any(|name|earlier_fresh.contains(name)||new_slots.contains(name)){
                    return Err("E_INTEGRITY: independently declared hierarchy differs from actual expansion".into());
                }
                let storage=capacity["retainedAndRollbackBytes"].as_u64().ok_or("E_LIMIT: actual hierarchy retained bytes")?;
                let bytes=capacity["sumOfNewNodeF32Bytes"].as_u64().ok_or("E_LIMIT: actual hierarchy forward extents")?;
                let macs=capacity["newForwardDenseMultiplyAccumulates"].as_u64().ok_or("E_LIMIT: actual hierarchy dense forward work")?;
                let prepared=capacity["derivedStateTargetSupportBytes"].as_u64().unwrap_or(0);
                let a=bytes.checked_mul(4).and_then(|v|v.checked_add(prepared.checked_mul(2)?)).ok_or("E_LIMIT: hierarchy training workspace estimate")?;
                let o=macs.checked_mul(8).and_then(|v|v.checked_add(bytes.checked_mul(8)?)).and_then(|v|v.checked_add(prepared.checked_mul(8)?)).ok_or("E_LIMIT: hierarchy training work estimate")?;
                let total_bytes=logical.checked_add(storage).ok_or("E_LIMIT: cumulative hierarchy retained bytes")?;
                let total_memory=activation.checked_add(a).ok_or("E_LIMIT: cumulative hierarchy activation")?;
                let total_work=operation.checked_add(o).ok_or("E_LIMIT: cumulative hierarchy work")?;
                if total_bytes>additional||total_memory>available||total_work>maximum_work||
                    prepared>next["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: actual signed sample grant")?{
                    interior_deferred=Some(format!("Actual resource grant cannot yet admit the {kind} branch"));continue;
                }
                let mut selected=earlier_fresh.clone();selected.extend(new_slots.iter().cloned());selected.extend(slots.iter().cloned());
                let mut proposal=next.clone();
                if inherited{sparse_specialist_course(&base,&mut proposal,&selected,b)?;}
                let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                match self.admit_corpus_proposal(configuration,profile,&enrollment,&proposal,b){
                    Ok(_)=>{params=params.checked_add(n).ok_or("E_LIMIT: cumulative hierarchy parameters")?;
                        logical=total_bytes;activation=total_memory;operation=total_work;
                        plans.insert(kind.into(),capacity);new_slots.extend(slots);candidate=next;},
                    Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{interior_deferred=Some(error.to_string());},
                    Err(error)=>return Err(error),
                }
            }
            if !new_slots.is_empty()||!inherited&&(plans.contains_key("flow-detail-endpoint")||plans.contains_key("detail-condition-course")||plans.contains_key("detail-radiance-course")){
                let actual=declared_parameters(&candidate)?;
                if actual.checked_sub(current)!=Some(params){return Err("E_INTEGRITY: cumulative hierarchy extent".into());}
                let mut combined=earlier_fresh.clone();combined.extend(new_slots.iter().cloned());
                let sparse_course=if inherited{Some(sparse_specialist_course(&base,&mut candidate,&combined,b)?)}else{None};
                let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                let growth_kind=if plans.len()>1{"scene-hierarchy"}else if plans.contains_key("scene-grid"){"scene-grid"}
                    else if plans.contains_key("coarse-velocity"){"coarse-velocity"}else if plans.contains_key("fine-velocity"){"fine-velocity"}
                    else if plans.contains_key("independent-detail-flow"){"independent-detail-flow"}
                    else if plans.contains_key("detail-semantic"){"detail-semantic"}else{"latent-detail"};
                let plan=if plans.len()==1{plans.values().next().unwrap().clone()}else{Value::Object(plans.clone())};
                receipt["actualIndependentImageHierarchy"]=json!({"schema":"asterion.independent-image-hierarchy/1",
                    "learnedIncumbentSlotsUnchanged":true,"newSlots":new_slots,"stages":plans,"qualityVerified":false});
                if !inherited{return Ok((Some(candidate),retention,None,interior_deferred));}
                let base_digest=operative::digest_metered("native-progressive-image-base-proposal",&base,&mut |n|b.charge(n,0))?;
                let record=json!({"schema":"asterion.progressive-image-specialist-growth/1","family":Value::Null,
                    "growthKind":growth_kind,"selectionEvidence":{"mode":"actual-missing-independent-hierarchical-generation","qualityVerified":false},
                    "sparseCourse":sparse_course,"interiorTeacherApplied":interior_applied,"codecRadianceTeacherApplied":codec_radiance_applied,
                    "coarseParentTeacherApplied":refinement_applied,"typedObservationTeacherApplied":typed_observation_applied,
                    "relationalTypedTeacherApplied":relational_typed_applied,"reviewedSpatialTeacherApplied":reviewed_spatial_applied,
                    "radianceTeacherApplied":radiance_applied,"foundationTeacherApplied":foundation_applied,
                    "foundationNativeContextTeacherApplied":foundation_context_applied,"preciseNumericTeacherApplied":precise_numeric_applied,"subjectPartitionTeacherApplied":subject_partition_applied,"ordinaryCompositionTeacherApplied":ordinary_composition_applied,"spatialRefinementTeacherApplied":spatial_refinement_applied,"detailPositionTeacherApplied":detail_position_applied,"plan":plan,"baseProposalDigest":base_digest,
                    "newParameters":combined,"deepParameters":new_slots,"packedParameters":earlier_fresh,
                    "previousDeclaredParameters":current,"actualDeclaredParameters":actual,"target":actual,
                    "branchMasterAndMomentBytes":params.checked_mul(20).ok_or("E_LIMIT: hierarchical numerical storage")?,
                    "branchActivationEstimate":activation,"branchOperationEstimate":operation,"fullTrainingWorkspaceMeasured":false,
                    "qualityVerified":false});
                return Ok((Some(candidate),retention,Some(record),interior_deferred));
            }
        }
        if image&&state["request"].get("incrementalParent").is_some()&&earlier_fresh.is_empty()&&
            state["request"].get("specialistCapacityGrowth").is_some(){
            let extension=match crate::owned_artwork_corpus::stochastic_detail::construct_robust(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                }
                Err(error)=>return Err(error),
            };
            if let Some(mut next)=extension{
                let capacity=crate::owned_artwork_corpus::stochastic_detail::robust_capacity(&base,b)?;
                let bytes=capacity["sumOfNewNodeF32Bytes"].as_u64().ok_or("E_LIMIT: independent conditioning activation")?;
                let memory=bytes.checked_mul(4).ok_or("E_LIMIT: independent conditioning training activation")?;
                let work=bytes.checked_mul(8).ok_or("E_LIMIT: independent conditioning training work")?;
                let maximum=state["request"]["specialistCapacityGrowth"]["maximumTrainingWork"].as_u64().ok_or("E_TYPE: actual detail conditioning grant")?;
                if memory<=self.available_memory()?.min(b.limits.memory_bytes)/2&&work<=maximum{
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_robust_successor(&base,&next,b)?.is_empty(){
                        return Err("E_INTEGRITY: robust detail course changed an acquired slot".into());
                    }
                    let (selected,roles)=detail_condition_course_parameters(&next,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if course["activeRoles"]!=json!(roles){return Err("E_INTEGRITY: exact independent detail teaching role".into());}
                    let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                    match self.admit_corpus_proposal(configuration,profile,&enrollment,&next,b){
                        Ok(_)=>{
                            let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                            receipt["detailConditionCourse"]=json!({"schema":crate::owned_artwork_corpus::stochastic_detail::CONDITION_POLICY,
                                "capacity":capacity,"selected":selected,"roles":roles,"course":course,"qualityVerified":false});
                            return Ok((Some(next),retention,None,None));
                        }
                        Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>interior_deferred=Some(error.to_string()),
                        Err(error)=>return Err(error),
                    }
                }else{interior_deferred=Some("Actual resource grant cannot yet admit the acquired detail conditioning course".into());}
            }
        }
        // A retained latent-detail decoder needs its exact learned flow
        // endpoint corrected using the actual existing field masters, not a
        // second newly initialized image bank. Preserve the already taught
        // codec and unrelated roles while teaching both actual flow paths.
        if image&&state["request"].get("incrementalParent").is_some()&&earlier_fresh.is_empty()&&
            state["request"].get("specialistCapacityGrowth").is_some(){
            let extension=match crate::owned_artwork_corpus::flow_detail::construct(&base,b){
                Ok(value)=>value,
                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                    interior_deferred=Some(error.to_string());None
                }
                Err(error)=>return Err(error)
            };
            if let Some(mut next)=extension{
                let capacity=crate::owned_artwork_corpus::flow_detail::capacity(&base,b)?;
                let bytes=capacity["sumOfNewNodeF32Bytes"].as_u64().ok_or("E_LIMIT: actual flow detail activation")?;
                let macs=capacity["newForwardDenseMultiplyAccumulates"].as_u64().ok_or("E_LIMIT: actual flow detail work")?;
                let memory=bytes.checked_mul(4).ok_or("E_LIMIT: flow detail training activation")?;
                let work=macs.checked_mul(8).and_then(|v|v.checked_add(bytes.checked_mul(8)?)).ok_or("E_LIMIT: flow detail training work")?;
                let maximum=state["request"]["specialistCapacityGrowth"]["maximumTrainingWork"].as_u64().ok_or("E_TYPE: actual flow teacher grant")?;
                if memory<=self.available_memory()?.min(b.limits.memory_bytes)/2&&work<=maximum{
                    if !crate::owned_artwork_corpus::flow_detail::exact_successor(&base,&next,b)?.is_empty(){return Err("E_INTEGRITY: flow detail teacher introduced new parameters".into());}
                    let (selected,roles)=flow_detail_course_parameters(&next,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if course["activeRoles"]!=json!(roles){return Err("E_INTEGRITY: exact flow detail teaching roles".into());}
                    let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
                    match self.admit_corpus_proposal(configuration,profile,&enrollment,&next,b){
                        Ok(_)=>{
                            let receipt=retention.get_or_insert_with(||json!({"schema":"asterion.retained-executable-topology/1"}));
                            receipt["flowDetailCourse"]=json!({"schema":crate::owned_artwork_corpus::flow_detail::POLICY,
                                "capacity":capacity,"selected":selected,"roles":roles,"course":course,"qualityVerified":false});
                            return Ok((Some(next),retention,None,None));
                        }
                        Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{interior_deferred=Some(error.to_string());}
                        Err(error)=>return Err(error),
                    }
                }else{interior_deferred=Some("Current measured resource grant cannot admit the acquired flow detail course".into());}
            }
        }
        if let Some(focus)=geometry_lab_focus::validate(&state["request"])?{
            if !earlier_fresh.is_empty(){return Err("E_SCOPE: local geometry correction requires an unchanged retained topology".into());}
            let (selected,roles)=geometry_lab_focus::selection(&base,focus,b)?;
            let mut directed=base.clone();let mut course=sparse_specialist_course(&base,&mut directed,&selected,b)?;
            if course["activeRoles"]!=json!(roles){return Err("E_INTEGRITY: exact diagnosed geometry teaching consumers".into());}
            if geometry_lab_focus::active_only(&state["request"])?{
                geometry_lab_focus::bind_sources(&state["request"],configuration,Some(&roles))?;
                let exact=state["request"]["architectureObjective"]["goals"].get("geometryFocusedSourceRoles").is_some();
                geometry_lab_focus::reduce(&mut directed,&mut course,&roles,exact.then_some(observed),b)?;
            }
            let proof=geometry_lab_focus::receipt(focus,&selected,&roles,&course,b)?;
            let mut lineage=retention.unwrap_or_else(||json!({"schema":"asterion.retained-executable-topology/1","reason":"source-bound local geometry defect correction retains exact learned topology"}));
            lineage["geometryLabFocus"]=proof;
            return Ok((Some(directed),Some(lineage),None,None));
        }
        let override_base=base!=*provider;
        let retained=||if override_base{Some(base.clone())}else{None};
        let Some(growth)=state["request"].get("specialistCapacityGrowth") else{return Ok((retained(),retention,None,interior_deferred));};
        let demand=matches!(growth["schema"].as_str(),Some("asterion.progressive-image-specialist/2"|"asterion.progressive-domain-specialist/2"));
        let current=declared_parameters(&base)?;let target=if demand{current}else{next_capacity_target(current)?};
        let mut demand_packed=None;
        if demand&&image{
            let packed=crate::owned_training::cadence::growth_opportunity(&prior_matched,&BTreeSet::from(["codec"]));
            let flow=crate::owned_training::cadence::growth_opportunity(&prior_matched,&BTreeSet::from(["image-flow","realistic-image-flow"]));
            demand_packed=match(packed,flow){(None,None)=>return Ok((retained(),retention,None,Some("Existing learned image roles receive the ordinary course; no distinct matched-source evidence justifies a new specialist".into()))),
                (Some(_),None)=>Some(true),(None,Some(_))=>Some(false),(Some(p),Some(f))=>Some(p.1>=f.1)};
        }

        let mut priority=Value::Null;
        let family=if image{None}else{
            let components=base["architecture"]["programs"].as_object().ok_or("E_MODEL: actual domain graph roster")?
                .values().flat_map(|graph|graph["nodes"].as_array().into_iter().flatten())
                .filter_map(|row|row["attrs"]["optionalSpecialist"].as_str()).collect::<BTreeSet<_>>();
            let rotation=domain_growth::rotating_family(&base,components.len()as u64,b)?;
            let matched=crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"]);
            let mut observed=Vec::new();let mut eligible=Vec::new();
            for choice in domain_growth::families(&base,b)?{
                let anchor=domain_growth::anchors(&base,Some(&choice),b)?;
                let roles=anchor["targets"].as_array().ok_or("E_MODEL: actual domain teaching mirrors")?.iter()
                    .map(|row|operative::field(row,"graph")).collect::<Result<BTreeSet<_>>>()?;
                let value=if matched{crate::owned_training::cadence::matched_difficulty(&prior_matched,&roles)}else{crate::owned_training::cadence::difficulty(&prior_cadence,&roles)};
                if demand{if let Some((count,score))=crate::owned_training::cadence::growth_opportunity(&prior_matched,&roles){eligible.push((choice.clone(),count,score));}}
                if let Some(value)=value{observed.push((choice,value));}
            }
            // One isolated measured role cannot justify never exploring
            // another role. With multiple compatible trajectories, guide the
            // next specialist toward the least improved observed objective,
            // not the largest raw (incomparable) loss or a declared count.
            observed.sort_by(|(a,x),(z,y)|y.total_cmp(x).then_with(||(a!=&rotation).cmp(&(z!=&rotation))).then_with(||a.cmp(z)));
            let measured=observed.len()>1&&observed.first().map(|v|v.1)!=observed.last().map(|v|v.1);
            eligible.sort_by(|(a,_,x),(z,_,y)|y.total_cmp(x).then_with(||a.cmp(z)));
            let chosen=if demand{let Some(best)=eligible.first()else{return Ok((retained(),retention,None,Some("Existing domain specialists receive this course; no distinct matched-source evidence justifies expansion".into())))};best.0.clone()}
                else if measured{observed[0].0.clone()}else{rotation};
            priority=json!({"schema":"asterion.measured-teaching-specialist-selection/1","family":chosen,
                "mode":if demand{"distinct-original-repeated-course-nonimprovement-experiment"}else if measured&&matched{"matched-exact-view-training-difficulty"}else if measured{"observed-relative-training-difficulty"}else{"stable-domain-rotation"},
                "observed":observed.iter().map(|(family,difficulty)|json!({"family":family,"relativeDifficulty":difficulty})).collect::<Vec<_>>(),
                "independentQualityVerified":false});
            if demand{priority["growthCandidates"]=json!(eligible);}
            Some(chosen)
        };
        let packing=&base["architecture"]["source"]["imageProfile"]["artworkDetailPacking"];
        // Alternate global composition/identity and actual local detail
        // specialists; the first new interior objective needs a learned
        // packed residual of its own rather than a frozen codec teacher.
        let packed_count=packing["deepSpecialists"].as_array().map(Vec::len).unwrap_or(0);
        let flow_count=base["architecture"]["programs"].as_object().into_iter().flat_map(|m|m.values())
            .flat_map(|graph|graph["nodes"].as_array().into_iter().flatten()).filter_map(|row|row["attrs"]["optionalSpecialist"].as_str())
            .collect::<BTreeSet<_>>().len().saturating_sub(packed_count);
        let packed_available=image&&!refinement_applied&&!typed_observation_applied&&!relational_typed_applied&&!reviewed_spatial_applied&&!radiance_applied&&!foundation_applied&&!foundation_context_applied&&!precise_numeric_applied&&!subject_partition_applied&&!ordinary_composition_applied&&!spatial_refinement_applied&&!detail_position_applied&&packing.get("interiorWeight").is_some();
        if demand_packed==Some(true)&&!packed_available{return Ok((retained(),retention,None,Some("The measured packed-detail role retains its existing teacher until its exact packed route is available".into())));}
        let packed_growth=packed_available&&demand_packed.unwrap_or(interior_applied||packed_count<=flow_count);
        let (channels,positions,packed_factor)=if packed_growth{
            let shape=crate::owned_inference::integers(&base["architecture"]["programs"]["codec"]["inputs"]["texture_source"]["shape"])?;
            let [_,c,h,w]:[usize;4]=shape.try_into().map_err(|_|"E_SHAPE: actual packed detail source grid")?;
            let factor=crate::owned_artwork_corpus::interior::factor(packing)?.filter(|v|*v<=h.min(w)).ok_or("E_MODEL: actual acquired packed detail factor")? as u64;
            let channels=(c as u64).checked_mul(factor).and_then(|n|n.checked_mul(factor)).ok_or("E_LIMIT: actual packed detail channel extent")?;
            let positions=(h as u64).div_ceil(factor).checked_mul((w as u64).div_ceil(factor)).ok_or("E_LIMIT: actual packed detail cells")?;
            (channels,positions,Some(factor))
        }else{
            let anchor=if image{crate::owned_artwork_corpus::growth::anchors(&base,b)?}
                else{domain_growth::anchors(&base,family.as_deref(),b)?};
            let shape=crate::owned_inference::integers(&anchor["shape"])?;
            let [batch,tokens,channels]:[usize;3]=shape.try_into().map_err(|_|"E_SHAPE: actual latent specialist grid")?;
            ((channels as u64),(batch as u64).checked_mul(tokens as u64).ok_or("E_LIMIT: actual latent positions")?,None)
        };
        let occupied=work.storage_footprint(b)?.bytes;
        let base_reserve=if state["request"].get("incrementalParent").is_none(){current.checked_mul(40).ok_or("E_LIMIT: direct retained checkpoint and rollback")?}else{0};
        let additional=work.storage.saturating_sub(occupied).saturating_sub(base_reserve)
            .min(self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64()).unwrap_or(u64::MAX));
        let work_limit=growth["maximumTrainingWork"].as_u64().ok_or("E_TYPE: actual specialist work grant")?;
        let available=self.available_memory()?.min(b.limits.memory_bytes)/2;
        let operations_per_parameter=positions.checked_mul(8).ok_or("E_LIMIT: actual specialist training work estimate")?;
        let activation_per_width=positions.checked_mul(32).ok_or("E_LIMIT: actual specialist activation estimate")?;
        // A milestone guides the desired branch geometry, not an upper
        // bound on learned tensor count. Crossing a rung needs no separate
        // intermediate training course; only actual resources bound growth.
        let cap=(additional/40).min(work_limit/operations_per_parameter);
        let deferred=||Some("Actual storage/work/activation grant cannot yet admit a new independent deep specialist".to_owned());
        if cap<=channels||available==0{return Ok((retained(),retention,None,deferred()));}
        let width_by_storage=(cap-channels)/(2*channels);
        let width_by_memory=available/activation_per_width;
        let width_by_write=self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64())
            .map(|n|libm::sqrt((n/20)as f64)as u64).unwrap_or(u64::MAX);
        let expansion=libm::sqrt(target as f64/current as f64).max(2.);
        // New ordinary courses try the least costly independent nonlinear
        // contextual branch at the actual learned feature width. Future
        // courses may expand again; historical explicit /1 requests retain
        // the original capacity-ladder proposal and no architecture ceiling.
        let depth_goal=if demand{2.}else{(base["architecture"]["source"]["ownedArchitecture"]["depth"].as_u64().unwrap_or(1)as f64*expansion).max(2.)};
        let width=if demand{channels.max(1)}else{((2.*channels as f64*expansion)as u64).max(libm::sqrt(cap as f64/depth_goal)as u64)};
        let requested_width=width.min(width_by_storage).min(width_by_memory).min(width_by_write);
        let width=requested_width.min(libm::sqrt((cap/2)as f64)as u64);
        if width==0{return Ok((retained(),retention,None,deferred()));}
        let base_count=channels+2*channels*width;
        let layer=width.checked_mul(width).and_then(|n|n.checked_add(width)).ok_or("E_LIMIT: real hidden layer dimensions")?;
        let depth=(1+(cap-base_count)/layer).min(depth_goal as u64);
        // Prefer real learned contextual projections over another purely
        // pointwise hidden branch if native positions and actual grant allow.
        // Packed pixel-specialist history remains distinct and exact.
        let contextual=if !packed_growth&&positions>1{
            if demand{crate::owned_contextual_growth::choose_compact(requested_width,depth_goal as u64,channels,positions,cap,available,work_limit)}
            else{crate::owned_contextual_growth::choose(requested_width,depth_goal as u64,channels,positions,cap,available,work_limit)}
        }else{None};
        let (width,depth,parameter_estimate,activation_estimate,operation_estimate)=if let Some(choice)=&contextual{
            (choice.width,choice.depth,choice.parameters,choice.activation,choice.work)
        }else{
            if depth<2{return Ok((retained(),retention,None,deferred()));}
            let parameters=base_count.checked_add((depth-1).checked_mul(layer).ok_or("E_LIMIT: specialty hidden extent")?).ok_or("E_LIMIT: specialty parameter count")?;
            (width,depth,parameters,width.checked_mul(activation_per_width).ok_or("E_LIMIT: specialty activation estimate")?,
                parameters.checked_mul(operations_per_parameter).ok_or("E_LIMIT: specialty work estimate")?)
        };
        let suffix=operative::field(state,"requestDigest")?.chars().take(24).collect::<String>();
        let id=if let Some(family)=&family{format!("capacity-{family}-{suffix}")}else{format!("capacity-{suffix}")};
        let mut specs=json!([{"id":id,"width":width,"depth":depth}]);
        if let Some(choice)=&contextual{
            specs[0]["attentionHeads"]=json!(choice.heads);specs[0]["attentionRank"]=json!(choice.rank);
            if choice.hidden_rank>0{specs[0]["hiddenRank"]=json!(choice.hidden_rank);}
        }
        let plan=if let Some(factor)=packed_factor{json!([{"id":id,"factor":factor,"width":width,"depth":depth}])}
            else if let Some(family)=&family{domain_growth::plan(&base,family,&specs,b)?}
            else{crate::owned_artwork_corpus::growth::plan(&base,&specs,b)?};
        let mut expanded=if packed_growth{crate::owned_artwork_corpus::packed_growth::construct(&base,&plan,b)?}
            else{super::initial_acquisition::construct_architecture(&base,&plan,b)?};
        let new_slots=if packed_growth{crate::owned_artwork_corpus::packed_growth::exact_successor(&base,&expanded,b)?}
            else if image{crate::owned_artwork_corpus::growth::exact_successor(&base,&expanded,&expanded,b)?}
            else{domain_growth::exact_successor(&base,&expanded,&expanded,b)?};
        let mut combined=earlier_fresh.clone();combined.extend(new_slots.iter().cloned());
        let sparse_course=if state["request"].get("incrementalParent").is_some(){
            let mut course=sparse_specialist_course(&base,&mut expanded,&combined,b)?;
            // This measured material-field growth actually consumes only
            // original embedded atlases. Prior codec weights and coordinate
            // chart were acquired and inherited under the exact signed bank;
            // executing a dummy codec observation would teach nothing.
            if state["request"]["derivative"]=="E03"&&family.as_deref()==Some("material-field")&&earlier_fresh.is_empty()&&
                state["request"]["architectureObjective"]["goals"]["geometryRetainedMaterialFlow"]==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY&&
                state["incrementalLineage"]["retainedTextureCodec"].is_object(){
                if course["activeRoles"]==json!(["surface-flow"])&&crate::owned_geometry_corpus_flow::compatible_chart(
                    &expanded["architecture"],&state["incrementalLineage"]["retainedTextureCodec"],b)?{
                    let bank=observed.get("surface-flow").ok_or("E_EVIDENCE: actual material originals")?;
                    crate::owned_geometry_corpus_flow::material_course(&mut expanded,&mut course,bank,b)?;
                }
            }
            Some(course)
        }else{None};
        let actual=declared_parameters(&expanded)?;
        let new_parameters=actual.checked_sub(current).ok_or("E_INTEGRITY: positive actual specialist expansion")?;
        if new_parameters!=parameter_estimate{return Err("E_INTEGRITY: actual deep specialist count differs from its proposed matrix dimensions".into());}
        // Verify the exact signed native enrollment admits it before changing
        // the growth job. A real resource mismatch is not a new content gate.
        let(_,enrollment)=self.corpus_enrollment(profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
        match self.admit_corpus_proposal(configuration,profile,&enrollment,&expanded,b){
            Ok(_)=>{},
            Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                return Ok((retained(),retention,None,Some(error.to_string())));
            }
            Err(error)=>return Err(error)
        }
        let base_digest=operative::digest_metered("native-progressive-image-base-proposal",&base,&mut |n|b.charge(n,0))?;
        let mut record=json!({"schema":if image{"asterion.progressive-image-specialist-growth/1"}else{"asterion.progressive-domain-specialist-growth/1"},"family":family,"growthKind":if packed_growth{"packed-detail"}else if image{"deep-flow"}else{"native-domain"},"selectionEvidence":priority,"sparseCourse":sparse_course,"interiorTeacherApplied":interior_applied,"codecRadianceTeacherApplied":codec_radiance_applied,"coarseParentTeacherApplied":refinement_applied,"typedObservationTeacherApplied":typed_observation_applied,"radianceTeacherApplied":radiance_applied,"foundationTeacherApplied":foundation_applied,"plan":plan,"baseProposalDigest":base_digest,
            "newParameters":combined,"deepParameters":new_slots,"packedParameters":earlier_fresh,
            "previousDeclaredParameters":current,"actualDeclaredParameters":actual,"target":if demand{actual}else{target},
            "branchMasterAndMomentBytes":new_parameters.checked_mul(20).ok_or("E_LIMIT: logical specialty storage")?,
            "branchActivationEstimate":activation_estimate,
            "branchOperationEstimate":operation_estimate,
            "qualityVerified":false});
        if relational_typed_applied{record["relationalTypedTeacherApplied"]=json!(true);}
        if reviewed_spatial_applied{record["reviewedSpatialTeacherApplied"]=json!(true);}
        if foundation_context_applied{record["foundationNativeContextTeacherApplied"]=json!(true);}
        if precise_numeric_applied{record["preciseNumericTeacherApplied"]=json!(true);}
        if subject_partition_applied{record["subjectPartitionTeacherApplied"]=json!(true);}
        if ordinary_composition_applied{record["ordinaryCompositionTeacherApplied"]=json!(true);}
        if spatial_refinement_applied{record["spatialRefinementTeacherApplied"]=json!(true);}
        if detail_position_applied{record["detailPositionTeacherApplied"]=json!(true);}
        if demand{record["demandDrivenExperiment"]=json!(true);}
        Ok((Some(expanded),retention,Some(record),None))
    }

    pub(super) fn admit_effective_corpus_proposal(&self,configuration:&Value,profile:&Value,enrollment:&Value,state:&Value,b:&mut Budget<'_>)->Result<crate::owned_graph::Checked>{
        let mut checked=self.admit_corpus_proposal(configuration,profile,enrollment,effective_proposal(state),b)?;
        if sound_replay_focus::validate(&state["request"])?{
            sound_replay_focus::bind_source(&state["request"],configuration)?;
            if state.get("specialistGrowthLineage").is_some(){return Err("E_INTEGRITY: Sound replay must preserve its existing topology".into());}
            let maximum=configuration["graphAcquisition"]["maximumScheduleWeight"].as_u64().ok_or("E_RESOURCE: authorized Sound replay schedule")?;
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            sound_replay_focus::configure(&state["request"],&mut checked.recipe,&checked.graphs,maximum,&|n|{
                b.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: Sound replay incidence")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Sound replay incidence".into())}used.set(next);Ok(())})?;
            b.charge(used.get(),0)?;
        }
        if let Some(focus)=geometry_lab_focus::validate(&state["request"])?{
            let (selected,roles)=geometry_lab_focus::selection(effective_proposal(state),focus,b)?;
            let proof=&state["topologyRetention"]["geometryLabFocus"];
            let course=&proof["sparseCourse"];
            if &geometry_lab_focus::receipt(focus,&selected,&roles,course,b)?!=proof||course["scheduledSteps"]!=checked.recipe["steps"]||
                course["activeRoles"]!=json!(roles){return Err("E_INTEGRITY: retained exact measured geometry correction course".into());}
            let mut actual=BTreeSet::new();let mut corpora=BTreeSet::new();
            for stage in checked.recipe["stages"].as_array().ok_or("E_MODEL: actual geometry correction stages")?{
                let name=operative::field(stage,"graph")?;let graph=checked.graphs.get(name).ok_or("E_MODEL: exact retained geometry teaching graph")?;
                if graph["parameters"].as_object().is_some_and(|m|m.values().any(|d|d["acquisitionKey"].as_str().is_some_and(|k|selected.contains(k)))){
                    actual.insert(name.to_owned());corpora.insert(operative::field(stage,"corpus")?.to_owned());
                }
            }
            if actual!=roles{return Err("E_INTEGRITY: actual diagnosed geometry existing parameter consumer roster".into());}
            checked.recipe["exclusiveParameters"]=json!(selected);checked.recipe["refinementGraphs"]=json!(actual);
            checked.recipe["refinementGroup"]=json!(corpora);checked.recipe["refinementFocus"]=json!("source-bound-local-geometry-defect/1");
            if geometry_lab_focus::active_only(&state["request"])?{
                geometry_lab_focus::bind_sources(&state["request"],configuration,Some(&roles))?;
                let exact=state["request"]["architectureObjective"]["goals"].get("geometryFocusedSourceRoles").is_some();
                geometry_lab_focus::retained_recipe(&mut checked.recipe,&roles,course,exact.then_some(&state["proposalCorpora"]),b)?;
            }else if course.get("executionPolicy").is_some(){return Err("E_INTEGRITY: unexpected Geometry retained-bank course".into());}
        }
        if let Some(proof)=state["topologyRetention"].get("detailRadianceCourse"){
            let semantic_acquired=state["incrementalLineage"]["retainedSemanticDetailTeacher"].is_object();
            let (selected,roles)=detail_radiance_course_parameters(effective_proposal(state),semantic_acquired,b)?;
            let course=&proof["course"];
            if proof["schema"]!=crate::owned_artwork_corpus::stochastic_detail::RADIANCE_POLICY||
                proof["semanticAcquired"]!=semantic_acquired||proof["selected"]!=json!(selected)||proof["roles"]!=json!(roles)||
                course["activeRoles"]!=json!(roles)||course["scheduledSteps"]!=checked.recipe["steps"]||state.get("specialistGrowthLineage").is_some(){
                return Err("E_INTEGRITY: retained original radiance course or actual learned roster changed".into());}
            let groups=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual detail radiance stage")?.iter()
                .filter(|row|row["graph"].as_str().is_some_and(|name|roles.contains(name)))
                .map(|row|operative::field(row,"corpus").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            checked.recipe["exclusiveParameters"]=json!(selected);checked.recipe["refinementGraphs"]=json!(roles);
            checked.recipe["refinementFocus"]=json!(crate::owned_artwork_corpus::stochastic_detail::RADIANCE_POLICY);
            checked.recipe["refinementGroup"]=json!(groups);
            configure_image_hierarchy_routes(&mut checked,b)?;
            if crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"]){focus_image_detail_objectives(&mut checked,b)?;}
        }
        if let Some(proof)=state["topologyRetention"].get("detailConditionCourse"){
            let (selected,roles)=detail_condition_course_parameters(effective_proposal(state),b)?;
            let course=&proof["course"];
            if proof["schema"]!=crate::owned_artwork_corpus::stochastic_detail::CONDITION_POLICY||
                proof["selected"]!=json!(selected)||proof["roles"]!=json!(roles)||course["activeRoles"]!=json!(roles)||
                course["scheduledSteps"]!=checked.recipe["steps"]||state.get("specialistGrowthLineage").is_some(){
                return Err("E_INTEGRITY: actual retained robust detail course or parameter roster".into());
            }
            let groups=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual detail conditioning stage")?.iter()
                .filter(|row|row["graph"].as_str().is_some_and(|name|roles.contains(name)))
                .map(|row|operative::field(row,"corpus").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            checked.recipe["exclusiveParameters"]=json!(selected);checked.recipe["refinementGraphs"]=json!(roles);
            checked.recipe["refinementFocus"]=json!(crate::owned_artwork_corpus::stochastic_detail::CONDITION_POLICY);
            checked.recipe["refinementGroup"]=json!(groups);
            configure_image_hierarchy_routes(&mut checked,b)?;
            if crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"]){
                focus_image_detail_objectives(&mut checked,b)?;
            }
        }
        if let Some(proof)=state["topologyRetention"].get("flowDetailCourse"){
            let (selected,roles)=flow_detail_course_parameters(effective_proposal(state),b)?;
            let course=&proof["course"];
            if proof["schema"]!=crate::owned_artwork_corpus::flow_detail::POLICY||proof["selected"]!=json!(selected)||proof["roles"]!=json!(roles)||
                course["activeRoles"]!=json!(roles)||course["scheduledSteps"]!=checked.recipe["steps"]||state.get("specialistGrowthLineage").is_some(){
                return Err("E_INTEGRITY: actual retained flow teacher schedule or parameter roster".into());}
            let groups=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual flow detail stages")?.iter()
                .filter(|row|row["graph"].as_str().is_some_and(|name|roles.contains(name)))
                .map(|row|operative::field(row,"corpus").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            checked.recipe["exclusiveParameters"]=json!(selected);checked.recipe["refinementGraphs"]=json!(roles);
            checked.recipe["refinementFocus"]=json!("source-bound-image-detail-endpoint/1");checked.recipe["refinementGroup"]=json!(groups);
            configure_image_hierarchy_routes(&mut checked,b)?;
        }
        crate::owned_artwork_corpus::replay::configure(configuration,&state["request"],&mut checked.recipe,&checked.graphs,b)?;
        if animation_replay_focus::validate(&state["request"])?{
            animation_replay_focus::bind_source(&state["request"],configuration)?;
            if state.get("specialistGrowthLineage").is_some(){return Err("E_INTEGRITY: Animation replay must preserve its existing topology".into());}
            let maximum=configuration["graphAcquisition"]["maximumScheduleWeight"].as_u64().ok_or("E_RESOURCE: authorized Animation replay schedule")?;
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            animation_replay_focus::configure(&state["request"],&mut checked.recipe,&checked.graphs,maximum,&|n|{
                b.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: Animation replay incidence")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Animation replay incidence".into())}used.set(next);Ok(())})?;
            b.charge(used.get(),0)?;
        }
        if state["request"].get("incrementalParent").is_some(){
            if let Some(growth)=state.get("specialistGrowthLineage"){
                let selected=growth["newParameters"].as_array().ok_or("E_MODEL: actual acquired specialist growth roster")?.iter()
                    .map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: actual specialist identity"))
                    .collect::<std::result::Result<BTreeSet<_>,_>>()?;
                if selected.is_empty(){return Err("E_MODEL: empty new specialist parameter roster".into());}
                let mut group=BTreeSet::new();let mut active_graphs=BTreeSet::new();
                for stage in checked.recipe["stages"].as_array().ok_or("E_MODEL: actual specialist stages")?{
                    let graph=checked.graphs.get(operative::field(stage,"graph")?).ok_or("E_MODEL: actual specialist teaching graph")?;
                    if graph["parameters"].as_object().is_some_and(|map|map.values().any(|d|
                        d["acquisitionKey"].as_str().is_some_and(|k|selected.contains(k)))){
                        group.insert(operative::field(stage,"corpus")?.to_owned());
                        active_graphs.insert(operative::field(stage,"graph")?.to_owned());
                    }
                }
                if group.is_empty(){return Err("E_MODEL: specialist expansion has no actual teaching stage".into());}
                if growth["sparseCourse"].is_object(){
                    if growth["sparseCourse"]["activeRoles"]!=json!(active_graphs)||growth["sparseCourse"]["scheduledSteps"]!=checked.recipe["steps"]{
                        return Err("E_INTEGRITY: actual sparse specialist course changed".into());
                    }
                    checked.recipe["refinementGraphs"]=json!(active_graphs);
                }else if growth["schema"]=="asterion.progressive-domain-specialist-growth/1"||growth["growthKind"]=="packed-detail"{
                    // Multiple spatial/audio roles may teach from one source
                    // corpus. Bind the actual graph incidence, not the corpus
                    // name alone, and give new components the existing
                    // authorized curriculum rather than repeatedly checking
                    // every unrelated role on every original.
                    let steps=checked.recipe["steps"].as_u64().ok_or("E_MODEL: exact specialist curriculum extent")?;
                    let maximum=configuration["graphAcquisition"]["maximumScheduleWeight"].as_u64().ok_or("E_RESOURCE: authorized specialist schedule")?;
                    if steps>maximum{return Err("E_RESOURCE_EXHAUSTED: exact specialist teaching schedule grant".into());}
                    let stages=checked.recipe["stages"].as_array_mut().ok_or("E_MODEL: actual specialist stage map")?;
                    let taught=stages.iter().filter(|row|row["graph"].as_str().is_some_and(|name|active_graphs.contains(name))).count()as u64;
                    let mandatory=stages.len()as u64-taught;
                    let directed=steps.checked_sub(mandatory).filter(|n|*n>=taught&&taught>0).ok_or("E_MODEL: specialist teaching schedule cannot reach all selected roles")?;
                    let mut remainder=directed%taught;
                    for row in stages{
                        let active=row["graph"].as_str().is_some_and(|name|active_graphs.contains(name));
                        let weight=if active{let extra=u64::from(remainder>0);remainder=remainder.saturating_sub(1);directed/taught+extra}else{1};
                        row["weight"]=json!(weight);
                    }
                    checked.recipe["refinementGraphs"]=json!(active_graphs);
                }
                checked.recipe["exclusiveParameters"]=json!(selected);
                checked.recipe["refinementFocus"]=json!("new-components-only/1");
                checked.recipe["refinementGroup"]=json!(group);
                if growth["sparseCourse"]["executionPolicy"]==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY{
                    if state["request"]["derivative"]!="E03"||growth["family"]!="material-field"||growth["growthKind"]!="native-domain"||
                        state["request"]["architectureObjective"]["goals"]["geometryRetainedMaterialFlow"]!=crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY||
                        growth["packedParameters"].as_array().is_none_or(|v|!v.is_empty()){
                        return Err("E_INTEGRITY: actual measured material-field retained codec authority".into());
                    }
                    if !crate::owned_geometry_corpus_flow::compatible_chart(&checked.program["architecture"],&state["incrementalLineage"]["retainedTextureCodec"],b)?{
                        return Err("E_INTEGRITY: material specialist changed inherited codec graph or projection".into());
                    }
                    let actual=checked.recipe["exclusiveParameters"].as_array().ok_or("E_MODEL: material updates")?.iter()
                        .map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: material parameter")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
                    crate::owned_geometry_corpus_flow::material_recipe(&mut checked.recipe,&growth["sparseCourse"],
                        &state["incrementalLineage"]["retainedTextureCodec"],&actual,&state["proposalCorpora"]["surface-flow"],b)?;
                }
                if growth["growthKind"]=="packed-detail"{
                    let selected=growth["plan"].as_array().ok_or("E_MODEL: exact packed growth route")?.iter()
                        .map(|row|json!({"id":row["id"],"optionalSpecialist":true})).collect::<Vec<_>>();
                    super::initial_acquisition::configure_sparse_specialist_training(&mut checked,&json!({"components":selected}),b)?;
                }else if matches!(growth["growthKind"].as_str(),Some("latent-detail"|"independent-detail-flow"|"detail-semantic"|"scene-grid"|"coarse-velocity"|"fine-velocity"|"scene-grid-and-coarse"|"scene-hierarchy")){
                    configure_image_hierarchy_routes(&mut checked,b)?;
                    if crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"])&&
                        (matches!(growth["growthKind"].as_str(),Some("independent-detail-flow"|"detail-semantic"))||
                            growth["plan"].get("independent-detail-flow").is_some()||growth["plan"].get("detail-semantic").is_some()){
                        focus_image_detail_objectives(&mut checked,b)?;
                    }
                }else{super::initial_acquisition::configure_sparse_specialist_training(&mut checked,&growth["plan"],b)?;}
            }
        }
        // A newly authorized ordinary E03 course uses one visit per
        // actually admitted construction original in each role. Sparse
        // specialist growth retains its own measured teaching schedule.
        if state.get("specialistGrowthLineage").is_none()&&state["request"]["architectureObjective"]["goals"].get("geometryRoleCoverage").is_some(){
            let maximum=configuration["graphAcquisition"]["maximumScheduleWeight"].as_u64()
                .ok_or("E_RESOURCE: authorized Geometry role coverage schedule")?;
            crate::owned_geometry_corpus_flow::configure_role_coverage(&state["request"],&state["proposalCorpora"],&mut checked.recipe,maximum,b)?;
        }
        Ok(checked)
    }

    /// Revalidate the exact acquisition-to-Creator handoff before creating
    /// new bytes or publishing them. Read only the signed job and the
    /// existing bounded original metadata checks; do not rebuild or train.
    pub(in crate::native_session) fn creator_revalidate_acquired_handoff(&self,creator:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let Some(job)=creator["request"]["acquisitionJob"].as_str()else{return Ok(());};
        let configuration=self.corpus_configuration()?;
        let work=Work::open(&configuration,job,false)?;
        let state=work.load(self.source.namespace(),&self.trust,b)?.ok_or("E_UNAVAILABLE: actual completed acquisition handoff")?;
        if state["schema"]!="asterion.native-corpus-acquisition/1"||state["id"]!=job||
            state["baseline"]!=self.source.revision()||state["scope"]!=authority_scope(&configuration)?{
            return Err("E_REBASE_REQUIRED: acquired construction publication requires the exact opening host scope".into());
        }
        let bytes=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&configuration,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: exact retained acquisition authority workspace")?;
        let _held=self.reserve_external(bytes)?;
        let available=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: exact retained acquisition authority workspace")?;
        b.with_memory_cap(available,|b|{
            exact_creator_acquisition_handoff(&state,creator,job,b)?;
            self.revalidate_ordinary_corpus_sources(&configuration,&state,RetainedCorpusUse::AssembledCandidate,b,cancel)?;
            self.revalidate_character_metric_ports(&configuration,&state,b,cancel)
        })
    }

    /// Reopen the private signed work behind the actual published Creator job.
    /// No raw sources, per-occurrence membership, or truth labels leave the work.
    pub(in crate::native_session) fn creator_e08_acquired_evidence(&self,creator:&Value,b:&mut Budget<'_>)->Result<Value>{
        let job=operative::field(&creator["request"],"acquisitionJob")?;
        let configuration=self.corpus_configuration()?;
        let work=Work::open(&configuration,job,false)?;
        let state=work.load(self.source.namespace(),&self.trust,b)?.ok_or("E_EVIDENCE: signed acquired E08 job is unavailable")?;
        if state["schema"]!="asterion.native-corpus-acquisition/1"||state["id"]!=job||state["request"]["derivative"]!="E08"||
            state["baseline"]!=self.source.revision()||state["scope"]!=authority_scope(&configuration)?{
            return Err("E_REBASE_REQUIRED: acquired E08 evidence requires its exact signed and scoped work".into());
        }
        let retained=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&configuration,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: acquired E08 membership workspace")?;
        let _held=self.reserve_external(retained)?;
        let available=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: acquired E08 proof workspace")?;
        b.with_memory_cap(available,|b|{
            exact_creator_acquisition_handoff(&state,creator,job,b)?;
            admitted_portable_corpus_candidate(&state)?;
            let pin=e08_acquisition_lineage_pin(&state,b)?.ok_or("E_EVIDENCE: no signed acquired E08 consumption proof")?;
            if creator["productionReceipt"]["e08LineageCommitment"]!=pin{
                return Err("E_INTEGRITY: acquired E08 proof does not match the actual Creator publication input".into());
            }
            let (roots,groups)=e08_protected_cohorts(&configuration,b)?;
            let proposal=e08_auxiliary_lineage(&state["evidence"],b)?;
            let request=state["request"]["evidence"].as_array().ok_or("E_INTEGRITY: exact E08 proposal requests")?;
            let bindings=state["initialEvidenceBindings"].as_array().filter(|rows|rows.len()==request.len())
                .ok_or("E_INTEGRITY: exact signed E08 proposal source bindings")?;
            let rows=state["evidence"].as_array().filter(|rows|rows.len()==bindings.len()).ok_or("E_INTEGRITY: exact bound E08 proposal inputs")?;
            for ((selection,binding),row) in request.iter().zip(bindings).zip(rows){
                b.branch()?;
                let actual=&row["provenance"]["nativeAcquisition"];
                if selection["corpus"]!=binding["corpus"]||selection["ordinal"]!=binding["ordinal"]||
                    binding["sampleDigest"]!=row["root"]||binding["observedRoots"]!=actual["sources"]||actual["partition"]!="construction"||
                    actual["ordinal"]!=binding["ordinal"]||actual["corpus"]!=state["proposalCorpora"][operative::field(selection,"corpus")?]{
                    return Err("E_INTEGRITY: acquired E08 proposal row is not its exact authorized original occurrence".into());
                }
            }
            let proposal_rows=e08_auxiliary_disjoint(&proposal,&roots,&groups,b)?;
            let fit=&state["e08FittingLineage"];
            let fit_rows=if state["fitting"].is_object(){
                if fit["schema"]!="asterion.e08-fit-input-lineage/1"||fit["receipt"]!=state["fittingReceipt"]||
                    fit["outputRoots"]!=state["fitting"]["evidence"]{
                    return Err("E_INTEGRITY: missing exact separately consumed E08 fitter inputs".into());
                }
                e08_auxiliary_disjoint(&fit["inputs"],&roots,&groups,b)?
            }else{
                if fit["schema"]!="asterion.e08-fit-input-lineage/1"||fit["notUsed"]!=true||!state["fittingReceipt"].is_null(){
                    return Err("E_EVIDENCE: no signed E08 fitting decision".into());
                }
                0
            };
            let mut cohort=consumption::verify_disjoint(self,&work,&state,&roots,&groups,b)?;
            cohort["sampleBankCommitment"]=state["acquisitionCheckpoint"]["samples"].clone();
            cohort["schedulerCommitment"]=state["acquisitionCheckpoint"]["recipe"].clone();
            Ok(json!({"schema":"asterion.e08-acquired-construction-lineage/1","job":creator["id"],
                "namespace":creator["publication"]["namespace"],"revision":creator["publication"]["revision"],
                "publicationSha256":creator["publication"]["sha256"],"acquisitionJob":job,
                "acquisitionRequestDigest":state["requestDigest"],"constructionCommitment":pin,
                "protectedGroups":groups,"cohort":cohort,"auxiliary":{"proposalRows":proposal_rows,"fittingRows":fit_rows}}))
        })
    }

    /// Private semantic check for an opaque opening-host Creator action.
    /// No job locator, objective, digest or opening grant is added to the
    /// outward acquisition or Creator form payload.
    pub(in crate::native_session) fn creator_acquisition_status(&self,job:&str,b:&mut Budget<'_>)->Result<Value>{
        let configuration=self.corpus_configuration()?;
        let work=Work::open(&configuration,job,false)?;
        let state=work.load(self.source.namespace(),&self.trust,b)?.ok_or("E_UNAVAILABLE: actual completed acquisition handoff")?;
        if state["schema"]!="asterion.native-corpus-acquisition/1"||state["owner"]!=self.source.namespace()||
            state["baseline"]!=self.source.revision()||state["scope"]!=authority_scope(&configuration)?||state["id"]!=job{
            return Err("E_REBASE_REQUIRED: selected acquisition differs from the exact opening host scope".into());
        }
        let request=&state["request"];
        let objective=crate::native_program::value_bytes(&request["constructionObjective"],b.limits.memory_bytes,0)?;
        if objective>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: exact private acquisition handoff objective".into());}
        b.charge(objective.div_ceil(32)+1,0)?;
        Ok(json!({"job":job,"phase":state["phase"],"candidateReady":state["phase"]=="complete",
            "requestDigest":state["requestDigest"],"targetNamespace":request["namespace"],"identity":request["identity"],
            "derivative":request["derivative"],"mode":request["mode"],"constructionObjective":request["constructionObjective"]}))
    }

    pub(super) fn corpus_acquisition(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let configuration=self.corpus_configuration()?;let operation=operative::field(q,"operation")?;
        if matches!(operation,"index-start"|"index-page"|"index-seal"|"index-status"){return self.nexus_index(&configuration,q,b);}
        if !matches!(operation,"start"|"advance"|"inspect"|"candidate"|"pause"|"resume"|"cancel"|"index-plan"|"requirements"|"bind-original"|"subject-localizer-course"|"subject-localizer-fit"|"subject-localizer-plan"){return Err("E_UNSUPPORTED: native corpus acquisition operation".into());}
        let job=operative::field(q,"job")?;let work=Work::open(&configuration,job,!matches!(operation,"inspect"|"index-plan"|"candidate"|"subject-localizer-course"|"subject-localizer-fit"|"subject-localizer-plan"))?;
        let scope=authority_scope(&configuration)?;
        let current=work.load(self.source.namespace(),&self.trust,b)?;
        if current.as_ref().is_some_and(|state|state["schema"]!="asterion.native-corpus-acquisition/1"||
            state["id"]!=job||state["scope"]!=scope||state["baseline"]!=self.source.revision()){
            return Err("E_REBASE_REQUIRED: actual acquisition work, source revision or authority differs".into());
        }
        if operation=="inspect"{return summary(&current.ok_or("E_UNAVAILABLE: actual acquisition job")?,b);}
        if operation=="index-plan"{
            let state=current.ok_or("E_UNAVAILABLE: actual acquisition job")?;
            let held=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
            let _state=self.reserve_external(held)?;
            let indexes=nexus_index_plan(&configuration,&state,current_corpus_time(self)?,b)?;
            let outcome=json!({"protocol":"asterion.nexus-acquisition-index-plan/1","job":state["id"],
                "sourceNamespace":state["owner"],"sourceRevision":state["baseline"],"phase":state["phase"],
                "status":acquisition_status(&state)?,"indexCorpora":indexes,"originalMediaCopied":false});
            b.output(&outcome)?;return Ok(outcome);
        }
        if operation=="subject-localizer-plan"{
            let state=current.ok_or("E_UNAVAILABLE: actual localizer plan job")?;
            if state["phase"]!="complete"||state["acquisitionCheckpoint"].is_null()||
                !matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02")){return Err("E_PENDING: completed acquired Artwork localizer codec required".into());}
            let profile=self.corpus_profile(b)?;
            let (_,enrollment)=self.corpus_enrollment(&profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;
            let checked=self.admit_effective_corpus_proposal(&configuration,&profile,&enrollment,&state,b)?;
            let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual localizer codec")?;
            let role=if checked.graphs.contains_key("image-flow"){"image-flow"}else{"realistic-image-flow"};
            let flow=checked.graphs.get(role).ok_or("E_MODEL: actual localizer flow")?;
            let [1,_,h,w]:[usize;4]=serde_json::from_value(codec["inputs"]["media"]["shape"].clone())? else{return Err("E_SHAPE: actual localizer source raster".into());};
            let program=crate::owned_artwork_flow::encoder(codec,&flow["inputs"]["state"]["shape"])?;
            let digest=crate::owned_artwork_corpus::subject_localizer::checkpoint_codec(&program,&state["acquisitionCheckpoint"],b)?;
            let corpus=checked.recipe["stages"].as_array().into_iter().flatten().find(|r|r["graph"]=="codec").and_then(|r|r["corpus"].as_str()).ok_or("E_MODEL: actual localizer codec corpus")?;
            let answer=json!({"schema":"asterion.artwork-identity-localizer-construction-plan/1","job":job,"requestDigest":state["requestDigest"],
                "sourceRevision":self.source.revision(),"derivative":state["request"]["derivative"],"corpus":corpus,"codec":digest,"grid":[w,h],"checkpointUnchanged":true});
            b.output(&answer)?;return Ok(answer);
        }
        if operation=="subject-localizer-course"{
            // Pure extraction from the exact retained approved construction
            // corpus; never open development/sealed through the optimizer
            // authority. Their separate read-only evaluator must supply
            // corresponding independent source-bound course evidence.
            let state=current.ok_or("E_UNAVAILABLE: actual localizer acquisition job")?;
            let request=&state["request"];
            if state["phase"]!="complete"||state["acquisitionCheckpoint"].is_null()||
                !matches!(request["derivative"].as_str(),Some("E01"|"E02")){
                return Err("E_PENDING: completed acquired Artwork encoder required".into());
            }
            let corpus=operative::field(q,"corpus")?;
            let ordinal=q["ordinal"].as_u64().ok_or("E_TYPE: exact localizer construction ordinal")?;
            let origin:[usize;2]=serde_json::from_value(q["origin"].clone())?;
            let profile=self.corpus_profile(b)?;
            let (_,enrollment)=self.corpus_enrollment(&profile,operative::field(request,"acquisitionOperation")?,b)?;
            let checked=self.admit_effective_corpus_proposal(&configuration,&profile,&enrollment,&state,b)?;
            if !checked.recipe["stages"].as_array().is_some_and(|rows|rows.iter().any(|r|r["corpus"]==corpus&&r["graph"]=="codec")){
                return Err("E_PERMISSION: exact approved Artwork codec construction corpus".into());
            }
            let declaration=&configuration["corpora"][corpus];
            require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
            let mut index=nexus::IndexRead::default();let indexed=index.sample(self,&configuration,corpus,ordinal,b)?;
            let row=&indexed["sample"];let source=&row["sources"]["original"]["pin"];
            if row["partition"]!="construction"||row["rightsReceipt"]!=declaration["rightsReceipt"]||
                indexed["ordinal"]!=ordinal||source["originalSha256"].is_null(){return Err("E_PERMISSION: exact indexed localizer construction member".into());}
            let input=&q["input"];
            if input["state"]!="observed_input"||input["receiverUnchanged"]!=true{return Err("E_EVIDENCE: exact native imported construction original".into());}
            let mut query=json!({"operation":"resourceInfo","id":input["object"]});
            for k in ["namespace","revision","lease","lease_epoch","generation","selector"]{query[k]=input.get(k).ok_or("E_PERMISSION: exact imported construction query handle")?.clone();}
            let response=self.query_metered_retained(&query,b,cancel.clone(),"local")?;
            let info=response.get("info").ok_or("E_EVIDENCE: actual imported construction source")?;
            let meta=&info["provenance"]["receipt"];let original=operative::field(info,"sha256")?;
            if info["sha256"]!=input["sha256"]||info["size"]!=input["size"]||info["mime"]!=input["mime"]||
                meta["purpose"]!="library_read"||meta["contract"]!="asterion.nexus-corpus/1"||meta["originalSha256"]!=original||
                info["provenance"]["claimsCanonicalTruth"]!=false{
                return Err("E_EVIDENCE: exact approved imported construction original identity".into());
            }
            // Compare all actual provider/source/metadata pins, never a
            // caller-supplied label or an evaluator selection.
            for key in ["assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime","providerPackage","providerSigner","snapshotId","snapshotRevision","taxonomyRevision","metadata","canonicalAssociations","observations","ratings","corrections","sourceGroups","groups","provenance","memoryRights"]{
                if meta.get(key)!=source.get(key){return Err("E_STALE: imported localizer source differs from the signed admitted original pin".into());}
            }
            if meta["memoryRights"]["learn"]!=true||meta["memoryRights"]["remember"]!=true{return Err("E_PERMISSION: actual localizer original learning and retention rights".into());}
            let mut groups=crate::owned_artwork_corpus::subject_localizer::source_group_keys(meta,original)?;
            for group in row["groups"].as_array().ok_or("E_EVIDENCE: exact indexed construction groups")?{
                groups.insert(group.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual indexed construction group")?.to_owned());
            }
            if configuration["protectedGroups"].as_array().ok_or("E_PERMISSION: exact protected construction exclusions")?.iter()
                .any(|v|v.as_str().is_some_and(|v|groups.contains(v))){return Err("E_PERMISSION: protected source cannot teach localizer".into());}
            let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual localizer image codec")?;
            let [1,channels,h,w]:[usize;4]=serde_json::from_value(codec["inputs"]["media"]["shape"].clone())? else{return Err("E_SHAPE: localizer image codec".into())};
            let format=match info["mime"].as_str(){Some("image/png")=>"png",Some("image/jpeg")=>"jpeg",Some("image/webp")=>"webp",Some("image/gif")=>"gif",Some("image/tiff")=>"tiff",Some("image/bmp"|"image/x-ms-bmp")=>"bmp",_=>return Err("E_UNSUPPORTED: reviewed construction image codec".into())};
            query["operation"]=json!("conditionImage");query["codec"]=json!(format);query["mode"]=json!("native-source-window");
            query["origin"]=json!(origin);query["conditioningChannels"]=json!(channels);query["conditioningExtent"]=json!([w,h]);
            query["fullSamplePrecision"]=json!(true);query["maximumSourceBytes"]=info["size"].clone();query["maximumPixels"]=q["maximumPixels"].clone();
            let mut observed=self.query_metered_retained(&query,b,cancel.clone(),"local")?;
            let native=&observed["native"];let condition=&native["conditioning"];
            let [vw,vh]:[usize;2]=serde_json::from_value(condition["validExtent"].clone())?;
            let full:[usize;2]=[usize::try_from(native["width"].as_u64().ok_or("E_SHAPE: original width")?)?,usize::try_from(native["height"].as_u64().ok_or("E_SHAPE: original height")?)?];
            if observed["sourceSha256"]!=original||condition["origin"]!=json!(origin)||condition["extent"]!=json!([w,h])||
                condition["padding"]!="zero-conditioning-outside-canvas"||vw==0||vh==0||vw>w||vh>h||
                native["originalResourcePreserved"]!=true||native["presentationOrientationApplied"]!=true{return Err("E_EVIDENCE: exact native construction original window".into());}
            let observation=json!({"sha256":original,"nativeWindowPreserved":true,"artworkScale":"detail",
                "window":{"sourceShape":[channels,full[1],full[0]],"start":[0,origin[1],origin[0]],"validExtent":[channels,vh,vw],"coordinateSystem":"original-source-index"}});
            let media=crate::native_kernels::tensor_for(&observed["pixels"].take(),&Value::Null)?;
            let area=w.checked_mul(h).ok_or("E_LIMIT: actual construction image extent")?;
            if media.shape!=[1,channels,h,w]{return Err("E_SHAPE: actual localizer codec source window".into());}
            let mut validity=vec![0f32;channels*area];for c in 0..channels{for y in 0..vh{validity[c*area+y*w..c*area+y*w+vw].fill(1.);}}
            let valid=crate::owned_inference::Tensor::new(media.shape.clone(),validity)?;
            let admission=json!({"sampleDigest":indexed["sampleDigest"],"groups":groups,"evidence":[original],"rightsReceipt":row["rightsReceipt"],"partition":"construction","corpus":corpus,"ordinal":ordinal});
            let checkpoint=&state["acquisitionCheckpoint"];
            let storage=acquisition_storage::Storage::open(&work.root,work.storage,Some(checkpoint),b)?;
            let course=crate::owned_artwork_corpus::subject_localizer_imported_course(&checked,checkpoint,&storage,original,meta,&observation,&admission,&media,&valid,b)?;
            let mut answer=json!({"schema":"asterion.artwork-identity-localizer-construction-course/1","job":job,"requestDigest":state["requestDigest"],
                "sourceRevision":self.source.revision(),"derivative":request["derivative"],"course":course,"authorizedPartition":"construction",
                "checkpointUnchanged":true,"accepted":false});
            use ed25519_dalek::Signer;
            let signer=self.signing.as_ref().ok_or("E_AUTHORITY: exact localizer construction source signer")?;
            let fingerprint=operative::digest_metered("artwork-localizer-source-course-receipt/1",&answer,&mut |n|b.charge(n,0))?;
            answer["proof"]=json!({"publicKey":signer.verifying_key().to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>(),
                "signature":signer.sign(fingerprint.as_bytes()).to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>()});
            answer["receiptJson"]=json!(serde_json::to_string(&answer)?);
            b.output(&answer)?;return Ok(answer);
        }
        if operation=="subject-localizer-fit"{
            let state=current.ok_or("E_UNAVAILABLE: actual localizer fit job")?;
            if state["phase"]!="complete"||!matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02")){
                return Err("E_PENDING: completed acquired encoder source required".into());
            }
            let signer=self.signing.as_ref().ok_or("E_AUTHORITY: actual frozen source localizer fit")?;
            let mut banks=Vec::new();
            for role in ["reference","fit"]{
                let rows=q[role].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independently prepared localizer construction course roster")?;
                let mut courses=Vec::new();
                for raw in rows{
                    b.branch()?;let row=if let Some(raw)=raw.as_str(){serde_json::from_str::<Value>(raw)?}else{raw.clone()};
                    let mut unsigned=row.clone();unsigned.as_object_mut().ok_or("E_TYPE: signed localizer course")?.remove("receiptJson");
                    let proof=unsigned.as_object_mut().and_then(|v|v.remove("proof")).ok_or("E_AUTHORITY: actual localizer course receipt signature")?;
                    if row["schema"]!="asterion.artwork-identity-localizer-construction-course/1"||row["job"]!=job||row["requestDigest"]!=state["requestDigest"]||
                       row["sourceRevision"]!=self.source.revision()||row["derivative"]!=state["request"]["derivative"]||
                       row["authorizedPartition"]!="construction"||row["checkpointUnchanged"]!=true||row["accepted"]!=false||row["course"].is_null(){
                        return Err("E_SCOPE: same authenticated completed construction courses only".into());
                    }
                    let fingerprint=operative::digest_metered("artwork-localizer-source-course-receipt/1",&unsigned,&mut |n|b.charge(n,0))?;
                    let public=decode_hex::<32>(operative::field(&proof,"publicKey")?)?;
                    if public!=signer.verifying_key().to_bytes(){return Err("E_AUTHORITY: localizer construction course signer changed".into());}
                    let signature=ed25519_dalek::Signature::from_bytes(&decode_hex::<64>(operative::field(&proof,"signature")?)?);
                    signer.verifying_key().verify_strict(fingerprint.as_bytes(),&signature)?;
                    courses.push(row["course"].clone());
                }banks.push(courses);
            }
            let codec=operative::field(&banks[0][0],"codec")?;
            let rate=q["rate"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_TYPE: localizer learning rate")?;
            let epochs=q["epochs"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: actual localizer acquisition passes")?;
            let fitted=crate::owned_artwork_corpus::subject_localizer::fit_reference(codec,&banks[0],&banks[1],rate,epochs,b)?;
            let mut answer=json!({"schema":"asterion.artwork-identity-localizer-construction-fit/1","job":job,"requestDigest":state["requestDigest"],
                "sourceRevision":self.source.revision(),"sourceNamespace":self.source.namespace(),"derivative":state["request"]["derivative"],
                "frozen":fitted,"evaluationAccessed":false,"accepted":false});
            use ed25519_dalek::Signer;
            let fingerprint=operative::digest_metered("artwork-localizer-frozen-fit-receipt/1",&answer,&mut |n|b.charge(n,0))?;
            answer["proof"]=json!({"publicKey":signer.verifying_key().to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>(),
                "signature":signer.sign(fingerprint.as_bytes()).to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>()});
            answer["receiptJson"]=json!(serde_json::to_string(&answer)?);
            b.output(&answer)?;return Ok(answer);
        }
        if operation=="candidate"{
            let state=current.ok_or("E_UNAVAILABLE: actual acquisition job")?;
            if state["phase"]!="complete"{return Err("E_PENDING: actual acquisition and operative file construction are incomplete".into());}
            self.revalidate_ordinary_corpus_sources(&configuration,&state,RetainedCorpusUse::AssembledCandidate,b,&cancel)?;
            self.revalidate_character_metric_ports(&configuration,&state,b,&cancel)?;
            return self.corpus_candidate(&work,&state,b,&cancel);
        }
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: private acquisition checkpoint signature")?.clone();
        let mut state=if operation=="start"{
            let request=&q["request"];let derivative=operative::field(request,"derivative")?;crate::neutral::identity::Profile::parse(derivative)?;
            NamespaceId::from_str(operative::field(request,"namespace")?)?;
            if configuration["derivatives"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==derivative))||
                request.as_object().is_none_or(|rows|rows.keys().any(|key|!matches!(key.as_str(),"derivative"|"namespace"|"identity"|"mode"|"architectureOperation"|"constructionOperation"|"reconstructionOperation"|"acquisitionOperation"|"architectureObjective"|"constructionObjective"|"seed"|"evidence"|"incrementalParent"|"specialistCapacityGrowth"|"soundReplayFocus"|"geometryLabFocus"|"animationReplayFocus"|"visualFoundationTransfer"))){
                return Err("E_PERMISSION: complete native acquisition request leaves its host-granted derivative scope".into());
            }
            incremental_parent(request,job)?;
            super::visual_foundation::grant(request,&configuration)?;
            sound_replay_focus::bind_source(request,&configuration)?;
            geometry_lab_focus::validate(request)?;
            geometry_lab_focus::active_only(request)?;
            geometry_lab_focus::bind_sources(request,&configuration,None)?;
            if let Some(policy)=request["architectureObjective"]["goals"].get("geometryRetainedMaterialFlow"){
                if derivative!="E03"||request["mode"]!="original"||policy!=crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY||
                    request.get("incrementalParent").is_none()||request.get("geometryLabFocus").is_some()||
                    request["architectureObjective"]["goals"]["geometryRoleCoverage"]!="exact-role-population-single-pass/1"{
                    return Err("E_PERMISSION: exact ordinary inherited Geometry material course".into());
                }
            }
            animation_replay_focus::bind_source(request,&configuration)?;
            if let Some(growth)=request.get("specialistCapacityGrowth"){
                let valid=match derivative{
                    "E01"|"E02"=>growth["schema"]=="asterion.progressive-image-specialist/1"||growth["schema"]=="asterion.progressive-image-specialist/2",
                    "E03"|"E04"|"E05"=>growth["schema"]=="asterion.progressive-domain-specialist/2"||growth["schema"]=="asterion.progressive-domain-specialist/1"&&request.get("incrementalParent").is_some(),
                    _=>false,
                };
                if !valid||request["mode"]!="original"||
                    growth.as_object().is_none_or(|v|v.len()!=2)||
                    growth["maximumTrainingWork"].as_u64().is_none_or(|n|n==0){
                    return Err("E_PERMISSION: exact resource-admitted Artwork specialist expansion request".into());
                }
            }
            if request["constructionObjective"]["namespace"]!=request["namespace"]||request["constructionObjective"]["identity"]!=request["identity"]||
                request["identity"].as_str().is_none_or(str::is_empty)||!matches!(request["mode"].as_str(),Some("original"|"reconstruction")){
                return Err("E_AUTHORITY: actual new independently owned target namespace and source-bound entity identity".into());
            }
            for(field,allowed)in [("architectureObjective",&["goals","constraints","nativeBoundaries","evidenceBindings","availableParents","repair","original"][..]),
                ("constructionObjective",&["namespace","identity","identities","profile_contract","export_policy","goals","constraints","nativeInputs","existingFile","immutableEvidence","repair","original","collectionSource"][..])]{
                if request[field].as_object().is_none_or(|fields|fields.keys().any(|key|!allowed.contains(&key.as_str()))){
                    return Err("E_PERMISSION: a file-owned constructor receives its declared objective, never private host authority fields".into());
                }
            }
            let references=request["evidence"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=64)
                .ok_or("E_RESOURCE: bounded initial source selection")?;
            let mut selected=BTreeSet::new();
            for reference in references{
                b.branch()?;reference_roots(reference)?;
                let metric=is_character_metric_reference(reference,operative::field(request,"derivative")?)?;
                let corpus=operative::field(reference,"corpus")?;
                let ordinal=reference["ordinal"].as_u64().ok_or("E_TYPE: initial corpus ordinal")?;
                let declared=configuration["corpora"].get(corpus).ok_or("E_PERMISSION: initial corpus not granted")?;
                if metric&&declared["kind"]=="nexus-snapshot"{
                    return Err("E_PERMISSION: calibrated Character evidence requires its own signed native corpus partition".into());
                }
                if !selected.insert((corpus.to_owned(),ordinal))||declared["count"].as_u64().is_none_or(|count|ordinal>=count){
                    return Err("E_SCOPE: initial corpus selection repeats or escapes its immutable extent".into());
                }
            }
            let digest=operative::digest("native-corpus-acquisition-request",request)?;
            if let Some(current)=current{if current["requestDigest"]!=digest{return Err("E_CONFLICT: acquisition job identity already binds another actual objective".into());}return summary(&current,b);}
            json!({"schema":"asterion.native-corpus-acquisition/1","id":job,"owner":self.source.namespace(),"baseline":self.source.revision(),
                "scope":scope,"request":request,"requestDigest":digest,"phase":"proposal","paused":false,"sequence":0,
                "inputNamespace":NamespaceId::mint()?.to_string(),"acquisitionCheckpoint":null,"canonicalWrite":false,
                "acquisitionRollbackGenerations":configuration["acquisitionRollbackGenerations"]})
        }else{current.ok_or("E_UNAVAILABLE: actual acquisition work")?};
        if state["acquisitionRollbackGenerations"]!=configuration["acquisitionRollbackGenerations"]{
            return Err("E_PERMISSION: numerical retention must match the signed corpus-job creation grant".into());
        }
        if operation=="advance"&&work.protect_acquisition_states(&mut state,&configuration,&self.trust,b)?{
            work.save(&mut state,&key,&configuration,b)?;
        }
        let held=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: signed native acquisition state retention")?;
        let _state=self.reserve_external(held)?;b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(held).filter(|n|*n>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: acquisition state and actual working set")?;
        let status=acquisition_status(&state)?;
        // The current signed pointer may already have advanced when its
        // capture retirement was interrupted. Repair that window first;
        // cancel is special because the stop decision itself must win first.
        if operation!="cancel"{self.nexus_release_window(&work,&mut state,b)?;}
        if matches!(operation,"pause"|"resume"){
            if !matches!(status,"active"|"paused"){return Err("E_CONFLICT: finished acquisition cannot be paused or resumed".into());}
            let pause=operation=="pause";
            if pause!=(status=="paused"){
                state["paused"]=json!(pause);
                if pause{nexus::stage_window_release(&mut state,"pause")?;}
                work.save(&mut state,&key,&configuration,b)?;
                if pause{self.nexus_release_window(&work,&mut state,b)?;}
            }
            return summary(&state,b);
        }
        if matches!(operation,"requirements"|"bind-original")&&status!="active"{
            return Err("E_CONFLICT: only an active acquisition may select or bind an original window".into());
        }
        if operation=="requirements"{let mut result=self.nexus_requirements(&configuration,&mut state,b,&cancel)?;work.save(&mut state,&key,&configuration,b)?;result["sequence"]=state["sequence"].clone();return Ok(result);}
        if operation=="bind-original"{let mut result=self.nexus_bind_original(&work,&configuration,&mut state,q,b,&cancel)?;work.save(&mut state,&key,&configuration,b)?;result["sequence"]=state["sequence"].clone();b.output(&result)?;return Ok(result);}
        if operation=="cancel"{
            if matches!(status,"active"|"paused"){
                state["phase"]=json!("cancelled");state["paused"]=json!(false);
                nexus::stage_window_release(&mut state,"cancel")?;
                work.save(&mut state,&key,&configuration,b)?;
            }
            self.nexus_release_window(&work,&mut state,b)?;
            return summary(&state,b);
        }
        if operation=="advance"{
            if status!="active"{return summary(&state,b);}
            let was=operative::field(&state,"phase")?.to_owned();
            if !artwork_inheritance_pending(&state)&&!self.seed_initialization_pending(&state)&&configuration["corpora"].as_object().is_some_and(|values|values.values().any(|value|value["kind"]=="nexus-snapshot")){
                let active=self.nexus_runtime_configuration(&configuration,&state,b,&cancel)?;
                self.advance_corpus(&work,&active,&mut state,b,cancel)?;
                nexus::stage_window_release(&mut state,&was)?;
            }else{self.advance_corpus(&work,&configuration,&mut state,b,cancel)?;}
        }
        // Persist progress and the exact retirement roster before deleting any
        // original window. If saving cannot confirm publication, leave the
        // captures intact. Cleanup can be resumed independently.
        work.save(&mut state,&key,&configuration,b)?;
        self.nexus_release_window(&work,&mut state,b)?;
        summary(&state,b)
    }

    /// Reopen the exact previous owner-signed journal. Its old corpus scope
    /// is deliberately not reused for new originals; the successor has its
    /// own current immutable acquisition grant.
    fn image_enrollment_receipt(&self,parent_revision:&str,state:&Value,b:&mut Budget<'_>)->Result<Value>{
        let spatial=matches!(state["request"]["derivative"].as_str(),Some("E03"|"E04"));
        let schema=if spatial{crate::owned_spatial_enrollment::RECEIPT}else{"asterion.verified-image-source-enrollment/1"};
        if !matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02"|"E03"|"E04"))||
            state["baseline"]!=self.source.revision()||
            self.source.reader.manifest().manifest.parents!=vec![parent_revision.parse::<Digest>()?]{
            return Err("E_REBASE_REQUIRED: prior numerical bank requires exact direct image enrollment succession".into());
        }
        let expected=self.source.reader.commit().manifest_digest.to_string();
        // This receipt exists only in the authenticated native job CURRENT,
        // never the caller's request. Its immutable source/namespace binding
        // is independently checked on every subsequent opening.
        if let Some(value)=state["incrementalLineage"].get("enrollmentSuccessor"){
            if value["schema"]!=schema||
                value["actualSourceTopologyUnchanged"]!=true||value["checkpointTransferred"]!=false||
                value["namespace"]!=self.source.namespace()||
                value["profile"]!=state["request"]["derivative"]||value["parentRevision"]!=parent_revision||
                value["successorRevision"]!=state["baseline"]||value["successorManifestChunk"]!=expected{
                return Err("E_INTEGRITY: retained exact source enrollment proof changed".into());
            }
            return Ok(value.clone())
        }
        let old=memory::open_reader(&self.path,Some(parent_revision),false,&self.trust,self.resident_bytes()?,b)?;
        if spatial{crate::owned_spatial_enrollment::validate(&old,&self.source.reader,b)}
        else{crate::owned_artwork_corpus::enrollment::validate(&old,&self.source.reader,b)}
    }
    fn artwork_parent(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>)->Result<(Work,Value,Option<Value>)>{
        let reference=incremental_parent(&state["request"],operative::field(state,"id")?)?.ok_or("E_SCOPE: Artwork predecessor not requested")?;
        let job=operative::field(reference,"job")?;
        let current_root=std::path::PathBuf::from(operative::field(configuration,"journal")?);
        let mut verified=None;
        let work=if current_root.join(job).join("LOCK").is_file(){
            Work::open(configuration,job,false)?
        }else{
            // The ordinary Android host separates signed journal roots by
            // source revision. Do not copy/move a historic job or accept a
            // caller-provided old path. An actual direct signed enrollment
            // successor authorizes only the one deterministic sibling.
            let parents=&self.source.reader.manifest().manifest.parents;
            if parents.len()!=1||current_root.file_name().and_then(|v|v.to_str())!=Some(self.source.revision())||
                current_root.parent().and_then(|v|v.file_name()).and_then(|v|v.to_str())!=Some("asterion-native-acquisition-work"){
                return Err("E_UNAVAILABLE: actual learned predecessor journal is unavailable".into());
            }
            let parent_revision=parents[0].to_string();
            let receipt=self.image_enrollment_receipt(&parent_revision,state,b)?;
            let previous_root=current_root.parent().ok_or("E_SCOPE: exact source journal root")?.join(&parent_revision);
            if previous_root.canonicalize()?!=previous_root||previous_root.join(job).canonicalize()?!=previous_root.join(job)||
                !std::fs::symlink_metadata(previous_root.join(job).join("LOCK")).is_ok_and(|m|m.file_type().is_file()){
                return Err("E_UNAVAILABLE: exact historical image predecessor journal was not retained".into());
            }
            let mut historical=configuration.clone();historical["journal"]=json!(previous_root);
            verified=Some(receipt);Work::open(&historical,job,false)?
        };
        let prior=work.load(self.source.namespace(),&self.trust,b)?.ok_or("E_UNAVAILABLE: actual learned Artwork predecessor")?;
        let successor=if prior["baseline"]!=state["baseline"]{
            let parent_revision=operative::field(&prior,"baseline")?;
            if prior["owner"]!=state["owner"]||prior["acquisitionCheckpoint"]["sourceRevision"]!=prior["baseline"]{
                return Err("E_INTEGRITY: exact historical numerical checkpoint source pin".into());
            }
            let receipt=if let Some(value)=verified{if value["parentRevision"]!=parent_revision{return Err("E_INTEGRITY: historical journal source differs from the verified enrollment parent".into());}value}
                else{self.image_enrollment_receipt(parent_revision,state,b)?};
            Some(receipt)
        }else{
            if verified.is_some(){return Err("E_INTEGRITY: historical journal must retain its actual source revision".into());}
            None
        };
        check_parent_identity(&prior,state,reference,successor.is_some())?;
        Ok((work,prior,successor))
    }
    /// A signed resumable transfer of the previous immutable tensor and Adam
    /// slots. Prefer no-copy hard links; verify the exact complete row before
    /// advancing the durable cursor. Never mutate or retire the parent.
    fn prepare_artwork_inheritance(&self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        let(parent,prior,successor)=self.artwork_parent(configuration,state,b)?;
        let resident=crate::native_program::value_bytes(&prior,b.limits.memory_bytes,0)?;let _resident=self.reserve_external(resident)?;
        let checkpoint=&prior["acquisitionCheckpoint"];
        let digest=operative::digest_metered("e01-inherited-numerical-checkpoint",checkpoint,&mut |n|b.charge(n,0))?;
        let rows=checkpoint["parameters"].as_object().filter(|m|!m.is_empty()).ok_or("E_INTEGRITY: previous Artwork parameter and optimizer bank")?;
        let count=rows.len() as u64;
        if state.get("incrementalLineage").is_none(){state["incrementalLineage"]=json!({"schema":"asterion.e01-incremental-acquisition/1","parentJob":prior["id"],
            "parentRequestDigest":prior["requestDigest"],"parentCheckpoint":digest,"parentSteps":checkpoint["step"],"parentSamples":checkpoint["samples"],
            "parameterCount":count,"verifiedParameters":0,"prepared":false,"optimizerMomentsPreserved":true});
            let source_transition=successor.is_some();
            if let Some(receipt)=successor{state["incrementalLineage"]["enrollmentSuccessor"]=receipt;}
            if matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02")){
                if let Some(teacher)=crate::owned_artwork_corpus::stochastic_detail::eligible(
                    &prior["consumedCorpus"]["semanticDetailTeacher"],&prior["incrementalLineage"]["retainedSemanticDetailTeacher"],checkpoint){
                    state["incrementalLineage"]["retainedSemanticDetailTeacher"]=teacher;
                }
                let retained=crate::owned_artwork_corpus::composition::retained(&prior["consumedCorpus"]["ordinaryCompositionTeachers"],
                    &prior["incrementalLineage"]["retainedOrdinaryCompositionTeachers"],checkpoint,b)?;
                if retained.as_object().is_some_and(|m|!m.is_empty()){
                    state["incrementalLineage"]["retainedOrdinaryCompositionTeachers"]=retained;
                }
                let retained=crate::owned_artwork_corpus::composition::retained_detail(&prior["consumedCorpus"]["ordinaryCompositionDetailTeachers"],
                    &prior["incrementalLineage"]["retainedOrdinaryCompositionDetailTeachers"],checkpoint,b)?;
                if retained.as_object().is_some_and(|m|!m.is_empty()){
                    state["incrementalLineage"]["retainedOrdinaryCompositionDetailTeachers"]=retained;
                }
                let retained=crate::owned_artwork_corpus::stochastic_detail::retained_position(&prior["consumedCorpus"]["globalDetailPositionTeachers"],
                    &prior["incrementalLineage"]["retainedGlobalDetailPositionTeachers"],checkpoint);
                if retained.as_object().is_some_and(|m|!m.is_empty()){
                    state["incrementalLineage"]["retainedGlobalDetailPositionTeachers"]=retained;
                }
            }
            if state["request"]["derivative"]=="E03"{
                if state["request"]["architectureObjective"]["goals"]["geometryRetainedMaterialFlow"]==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY{
                    if let Some(proof)=crate::owned_geometry_corpus_flow::codec_dependency(&effective_proposal(&prior)["architecture"],checkpoint,b)?{
                        state["incrementalLineage"]["retainedTextureCodec"]=proof;
                    }
                }
                let retained=crate::owned_geometry_hierarchy_evidence::inherited(&prior["consumedCorpus"]["geometryHierarchyTeachers"],
                    &prior["incrementalLineage"]["retainedGeometryHierarchyTeachers"],checkpoint);
                if retained.as_object().is_some_and(|rows|!rows.is_empty()){state["incrementalLineage"]["retainedGeometryHierarchyTeachers"]=retained;}
                let retained=crate::owned_geometry_hierarchy_evidence::inherited_articulated(&prior["consumedCorpus"]["articulatedHierarchyTeachers"],
                    &prior["incrementalLineage"]["retainedArticulatedHierarchyTeachers"],checkpoint);
                if retained.as_object().is_some_and(|rows|!rows.is_empty()){state["incrementalLineage"]["retainedArticulatedHierarchyTeachers"]=retained;}

            }
            if state["request"]["derivative"]=="E04"{
                if let Some(teacher)=crate::owned_animation_corpus::appearance_memory::retained_teacher(
                    &prior["consumedCorpus"]["causalMotionTeacher"],&prior["incrementalLineage"]["retainedCausalMotionTeacher"],checkpoint){
                    state["incrementalLineage"]["retainedCausalMotionTeacher"]=teacher;
                }
                let current=&prior["consumedCorpus"]["authoredSpatialMotion"];
                let retained=&prior["incrementalLineage"]["retainedAuthoredSpatialTeacher"];
                let evidence=&checkpoint["parameters"]["parameter/spatial_plan.logits.weight"]["acquisition"]["evidence"];
                if let Some(teacher)=[current,retained].into_iter().find(|teacher|
                    teacher["schema"]==crate::owned_spatial_rotation::MARKER&&
                    evidence.as_array().is_some_and(|rows|rows.contains(&teacher["sampleDigest"]))){
                    state["incrementalLineage"]["retainedAuthoredSpatialTeacher"]=teacher.clone();
                }
                let current=&prior["consumedCorpus"]["authoredMetricTravel"];let retained=&prior["incrementalLineage"]["retainedAuthoredMetricTravelTeacher"];
                if let Some(teacher)=[current,retained].into_iter().find(|teacher|teacher["schema"]==crate::owned_spatial_translation::MARKER&&
                    evidence.as_array().is_some_and(|rows|rows.contains(&teacher["sampleDigest"]))){
                    state["incrementalLineage"]["retainedAuthoredMetricTravelTeacher"]=teacher.clone();
                }
            }
            let maximum=configuration["maximumStateBytes"].as_u64().unwrap_or(0);
            let held=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
            if let Some(inherited)=prepared_cache::parent_index(&prior,maximum.saturating_sub(held).min(maximum/8),b)?{
                state["preparedObservationParent"]=inherited;
            }
            // Persist the verified source equivalence even when its complete
            // closure verification consumed the numerical slice. The next
            // invocation can start copying exact rows without repeating it.
            if source_transition{
                state["pending"]=json!("Exact learned image source enrollment successor verified; retaining numerical bank");
                return Ok(());
            }
        }
        let lineage=&state["incrementalLineage"];
        if lineage["parentCheckpoint"]!=digest||lineage["parentJob"]!=prior["id"]||lineage["parameterCount"]!=count{return Err("E_STALE: previous Artwork checkpoint changed".into());}
        let mut cursor=lineage["verifiedParameters"].as_u64().filter(|n|*n<=count).ok_or("E_INTEGRITY: inherited Artwork transfer cursor")?;
        let initial=cursor;let mut footprint=work.storage_footprint(b)?.bytes;let mut block=[0u8;65536];
        // Bounded row verification yields between calls, retaining actual
        // progress even with a large model and a quiet phone resource slice.
        for (name,row) in rows.iter().skip(usize::try_from(cursor)?){
            let extent=["tensor","first","second"].iter().try_fold(0u64,|sum,key|sum.checked_add(row[*key]["bytes"].as_u64()?).filter(|n|*n>0)).ok_or("E_INTEGRITY: actual inherited optimizer extent")?;
            let work_needed=extent.checked_mul(8).and_then(|n|n.checked_add(20_000_000)).ok_or("E_LIMIT: inherited row verification work")?;
            if b.limits.work.saturating_sub(b.work)<work_needed||b.limits.read_bytes.saturating_sub(b.read_bytes)<extent.saturating_mul(2){
                if cursor==initial{return Err("E_RESOURCE_EXHAUSTED: one actual inherited Artwork parameter needs a larger numerical slice".into());}break;
            }
            for slot in ["tensor","first","second"]{
                for reference in row[slot]["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact inherited Artwork spans")?{
                    b.branch()?;let from=acquisition_storage::span_path(&parent.root,reference)?;let to=acquisition_storage::span_path(&work.root,reference)?;
                    let n=reference["bytes"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: inherited span extent")?;
                    let meta=std::fs::symlink_metadata(&from)?;if !meta.file_type().is_file()||meta.len()!=n{return Err("E_INTEGRITY: prior Artwork span changed".into());}
                    if to.exists(){let info=std::fs::symlink_metadata(&to)?;if !info.file_type().is_file()||info.len()!=n{return Err("E_INTEGRITY: inherited destination span extent".into());}continue;}
                    footprint=footprint.checked_add(n).filter(|v|*v<=work.storage).ok_or("E_RESOURCE_EXHAUSTED: retained Artwork continuation storage")?;
                    if acquisition_storage::shareable_span(&from,n)?&&std::fs::hard_link(&from,&to).is_ok(){b.charge(1,0)?;continue;}
                    #[cfg(target_os="android")]
                    {let free=fs2::available_space(&work.root)?;
                        if n>free.saturating_sub((64u64<<20).max(free/20)){
                            return Err("E_RESOURCE_EXHAUSTED: phone recovery reserve during inherited span copy".into());
                        }}
                    let stage=work.root.join(format!("acquisition-stage-{}",operative::field(reference,"sha256")?));
                    if stage.exists(){if !std::fs::symlink_metadata(&stage)?.file_type().is_file(){return Err("E_PERMISSION: inherited span staging type".into());}std::fs::remove_file(&stage)?;}
                    let copy=(||->Result<()>{
                        b.output_bytes=b.output_bytes.checked_add(n).filter(|v|*v<=b.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: actual inherited tensor copy")?;
                        let mut input=std::fs::File::open(&from)?;let mut output=std::fs::OpenOptions::new().create_new(true).write(true).open(&stage)?;
                        let mut remaining=n;let mut written=0usize;
                        while remaining>0{let take=usize::try_from(remaining.min(block.len()as u64))?;b.charge((take as u64)*2,take as u64)?;
                            input.read_exact(&mut block[..take])?;acquisition_storage::append_fresh_pages(&mut output,&block[..take],&mut written)?;remaining-=take as u64;}
                        let mut extra=[0u8;1];if input.read(&mut extra)?!=0{return Err("E_INTEGRITY: inherited span changed during copy".into());}
                        acquisition_storage::finish_private_span_copy(&output,n,written)?;drop(output);std::fs::rename(&stage,&to)?;Ok(())})();
                    if copy.is_err(){let _=std::fs::remove_file(&stage);}copy?;
                }
            }
            let one=json!({"parameters":{(name):row}});
            acquisition_storage::verify_retained_checkpoint(&work.root,&one,b)?;
            cursor+=1;
        }
        std::fs::File::open(&work.root)?.sync_all()?;
        state["incrementalLineage"]["verifiedParameters"]=json!(cursor);
        state["incrementalLineage"]["prepared"]=json!(cursor==count);
        state["pending"]=if cursor==count{Value::Null}else{json!("Preserving the previous Artwork tensors and optimizer state")};
        Ok(())
    }
    fn verified_incremental_fresh(&self,old:&Value,next:&Value,state:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
        let image=matches!(old["architecture"]["profile"].as_str(),Some("E01"|"E02"));
        let provider=&state["proposal"]["result"]["architectureProposal"];
        let compatible=|z:&Value,b:&mut Budget<'_>|->Result<BTreeSet<String>>{
            // The exact previous signed inventory can stay directly
            // compatible; additive packed migration is independently proven.
            if check_incremental_topology(old,z).is_ok(){return Ok(BTreeSet::new());}
            let (mut base,_,fresh)=incremental_base(old,provider,image,b)?;
            if &base==z{return Ok(fresh);}
            if old["architecture"]["profile"]=="E05"&&state["topologyRetention"]["soundCurriculumUpgrade"].is_object(){
                let receipt=&state["topologyRetention"]["soundCurriculumUpgrade"];
                let successor=sound_curriculum_successor(&base,Some(operative::field(receipt,"next")?),b)?.ok_or("E_INTEGRITY: recorded exact Sound curriculum successor unavailable")?;
                if receipt["previous"]!=base["architecture"]["source"]["soundCapacityEdition"]||
                    receipt["next"]!=successor["architecture"]["source"]["soundCapacityEdition"]||
                    receipt["allActualParametersAndOptimizerRetained"]!=true||receipt["ordinaryFullLanguageCourse"]!=true||
                    &successor!=z{return Err("E_INTEGRITY: Sound curriculum successor or retained parameters changed".into());}
                return Ok(fresh);
            }
            if image{
                // Read the claimed exact markers and reconstruct only those
                // native migrations that were actually selected. Do not
                // clone giant graphs repeatedly to try every subset.
                let profile=|q:&Value|q.pointer("/architecture/source/imageProfile").cloned().unwrap_or(Value::Null);
                let wanted=profile(z);let seen=profile(&base);
                if wanted["artworkDetailPacking"].get("interiorWeight").is_some()&&seen["artworkDetailPacking"].get("interiorWeight").is_none(){
                    let teacher=crate::owned_artwork_corpus::interior::construct(&base,b)?.ok_or("E_INTEGRITY: recorded interior teacher unavailable")?;
                    if !crate::owned_artwork_corpus::interior::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: interior teacher changed learned slots".into());}
                    base=teacher;
                }
                let wish=&wanted["corpusFlowProjection"]["selfSupervision"];
                let path="/architecture/source/imageProfile/corpusFlowProjection/selfSupervision";
                if wish.get("codecRadiance").is_some()&&base.pointer(path).and_then(|v|v.get("codecRadiance")).is_none(){
                    let teacher=crate::owned_artwork_corpus::codec_radiance::construct(&base,b)?.ok_or("E_INTEGRITY: recorded codec radiance teacher unavailable")?;
                    if !crate::owned_artwork_corpus::codec_radiance::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: codec radiance source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish.get("refinementSource").is_some()&&base.pointer(path).and_then(|v|v.get("refinementSource")).is_none(){
                    let teacher=crate::owned_artwork_corpus::refinement::construct(&base,b)?.ok_or("E_INTEGRITY: recorded coarse-parent teacher unavailable")?;
                    if !crate::owned_artwork_corpus::refinement::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: coarse-parent teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish.get("typedObservedFields").is_some()&&base.pointer(path).and_then(|v|v.get("typedObservedFields")).is_none(){
                    let teacher=crate::owned_artwork_corpus::typed_observation::construct(&base,b)?.ok_or("E_INTEGRITY: recorded typed source teacher unavailable")?;
                    if !crate::owned_artwork_corpus::typed_observation::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: typed source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish["typedObservedFields"]==crate::owned_artwork_corpus::typed_observation::RELATIONAL_POLICY&&
                    base.pointer(path).and_then(|v|v.get("typedObservedFields"))!=Some(&wish["typedObservedFields"]){
                    let teacher=crate::owned_artwork_corpus::typed_observation::construct_relational(&base,b)?.ok_or("E_INTEGRITY: recorded relational typed source teacher unavailable")?;
                    if !crate::owned_artwork_corpus::typed_observation::exact_relational_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: relational typed source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish["reviewedSpatialFields"]==crate::owned_artwork_corpus::typed_observation::SPATIAL_POLICY&&
                    base.pointer(path).and_then(|v|v.get("reviewedSpatialFields"))!=Some(&wish["reviewedSpatialFields"]){
                    let teacher=crate::owned_artwork_corpus::typed_observation::construct_spatial(&base,b)?.ok_or("E_INTEGRITY: recorded reviewed spatial source teacher unavailable")?;
                    if !crate::owned_artwork_corpus::typed_observation::exact_spatial_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: reviewed spatial source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish.get("radiancePyramid").is_some()&&base.pointer(path).and_then(|v|v.get("radiancePyramid")).is_none(){
                    let teacher=crate::owned_artwork_corpus::radiance::construct(&base,b)?.ok_or("E_INTEGRITY: recorded radiance source teacher unavailable")?;
                    if !crate::owned_artwork_corpus::radiance::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: radiance source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish.get("foundationEndpoint").is_some()&&base.pointer(path).and_then(|v|v.get("foundationEndpoint")).is_none(){
                    let teacher=crate::owned_artwork_corpus::foundation::construct(&base,b)?.ok_or("E_INTEGRITY: recorded foundation source teacher unavailable")?;
                    if !crate::owned_artwork_corpus::foundation::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: foundation source teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish["foundationNativeContext"]==crate::owned_artwork_corpus::foundation_context::POLICY&&
                    base.pointer(path).and_then(|v|v.get("foundationNativeContext"))!=Some(&wish["foundationNativeContext"]){
                    let teacher=crate::owned_artwork_corpus::foundation_context::construct(&base,b)?.ok_or("E_INTEGRITY: recorded native Foundation context unavailable")?;
                    if !crate::owned_artwork_corpus::foundation_context::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: native Foundation context changed learned slots".into());}
                    base=teacher;
                }
                if wish["preciseNumericFields"]==crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY&&
                    base.pointer(path).and_then(|v|v.get("preciseNumericFields"))!=Some(&wish["preciseNumericFields"]){
                    let teacher=crate::owned_artwork_corpus::typed_observation::construct_numeric(&base,b)?.ok_or("E_INTEGRITY: recorded native precise numerical fields unavailable")?;
                    if !crate::owned_artwork_corpus::typed_observation::exact_numeric_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: precise numerical fields changed learned slots".into());}
                    base=teacher;
                }
                if wish["subjectPartitionFields"]==crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY&&
                    base.pointer(path).and_then(|v|v.get("subjectPartitionFields"))!=Some(&wish["subjectPartitionFields"]){
                    let teacher=crate::owned_artwork_corpus::typed_observation::construct_subject(&base,b)?.ok_or("E_INTEGRITY: recorded subject partition unavailable")?;
                    if !crate::owned_artwork_corpus::typed_observation::exact_subject_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: subject partition changed learned slots".into());}
                    base=teacher;
                }
                if wish["ordinaryCompositionControls"]==crate::owned_artwork_corpus::composition::POLICY&&
                    base.pointer(path).and_then(|v|v.get("ordinaryCompositionControls"))!=Some(&wish["ordinaryCompositionControls"]){
                    let teacher=crate::owned_artwork_corpus::composition::construct(&base,b)?.ok_or("E_INTEGRITY: recorded ordinary composition teacher unavailable")?;
                    if !crate::owned_artwork_corpus::composition::exact_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: ordinary composition teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish["spatialRefinementCourse"]==crate::owned_artwork_corpus::refinement::SPATIAL_POLICY&&
                    base.pointer(path).and_then(|v|v.get("spatialRefinementCourse"))!=Some(&wish["spatialRefinementCourse"]){
                    let teacher=crate::owned_artwork_corpus::refinement::construct_spatial(&base,b)?.ok_or("E_INTEGRITY: recorded spatial refinement teacher unavailable")?;
                    if !crate::owned_artwork_corpus::refinement::exact_spatial_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: spatial refinement teacher changed learned slots".into());}
                    base=teacher;
                }
                if wish["detailGlobalCoordinates"]==crate::owned_artwork_corpus::stochastic_detail::POSITION_POLICY&&
                    base.pointer(path).and_then(|v|v.get("detailGlobalCoordinates"))!=Some(&wish["detailGlobalCoordinates"]){
                    let teacher=crate::owned_artwork_corpus::stochastic_detail::construct_position(&base,b)?.ok_or("E_INTEGRITY: recorded global detail position teacher unavailable")?;
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_position_successor(&base,&teacher,b)?.is_empty(){return Err("E_INTEGRITY: global detail position course changed learned slots".into());}
                    base=teacher;
                }
                if let Some(proof)=state["topologyRetention"].get("detailRadianceCourse"){
                    let capacity=crate::owned_artwork_corpus::stochastic_detail::radiance_capacity(&base,b)?;
                    let mut next=crate::owned_artwork_corpus::stochastic_detail::construct_radiance(&base,b)?.ok_or("E_INTEGRITY: recorded original radiance teacher unavailable")?;
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_radiance_successor(&base,&next,b)?.is_empty(){return Err("E_INTEGRITY: recorded radiance teacher changed acquired slots".into());}
                    let semantic_acquired=state["incrementalLineage"]["retainedSemanticDetailTeacher"].is_object();
                    let (selected,roles)=detail_radiance_course_parameters(&next,semantic_acquired,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if proof!=&json!({"schema":crate::owned_artwork_corpus::stochastic_detail::RADIANCE_POLICY,"capacity":capacity,
                        "semanticAcquired":semantic_acquired,"selected":selected,"roles":roles,"course":course,"qualityVerified":false})||&next!=z{
                        return Err("E_INTEGRITY: retained original radiance teacher or exact learning schedule changed".into());}
                    return Ok(fresh);
                }
                if let Some(proof)=state["topologyRetention"].get("detailConditionCourse"){
                    let capacity=crate::owned_artwork_corpus::stochastic_detail::robust_capacity(&base,b)?;
                    let mut next=crate::owned_artwork_corpus::stochastic_detail::construct_robust(&base,b)?
                        .ok_or("E_INTEGRITY: recorded robust detail teacher unavailable")?;
                    if !crate::owned_artwork_corpus::stochastic_detail::exact_robust_successor(&base,&next,b)?.is_empty(){
                        return Err("E_INTEGRITY: recorded robust teacher changed parameter roster".into());
                    }
                    let (selected,roles)=detail_condition_course_parameters(&next,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if proof!=&json!({"schema":crate::owned_artwork_corpus::stochastic_detail::CONDITION_POLICY,"capacity":capacity,
                        "selected":selected,"roles":roles,"course":course,"qualityVerified":false})||&next!=z{
                        return Err("E_INTEGRITY: retained robust detail teacher or exact learning schedule changed".into());}
                    return Ok(fresh);
                }
                if let Some(proof)=state["topologyRetention"].get("flowDetailCourse"){
                    let capacity=crate::owned_artwork_corpus::flow_detail::capacity(&base,b)?;
                    let mut next=crate::owned_artwork_corpus::flow_detail::construct(&base,b)?.ok_or("E_INTEGRITY: recorded flow detail teacher unavailable")?;
                    if !crate::owned_artwork_corpus::flow_detail::exact_successor(&base,&next,b)?.is_empty(){return Err("E_INTEGRITY: recorded flow teacher changed parameter roster".into());}
                    let (selected,roles)=flow_detail_course_parameters(&next,b)?;
                    let course=sparse_specialist_course(&base,&mut next,&selected,b)?;
                    if proof!=&json!({"schema":crate::owned_artwork_corpus::flow_detail::POLICY,"capacity":capacity,
                        "selected":selected,"roles":roles,"course":course,"qualityVerified":false})||&next!=z{
                        return Err("E_INTEGRITY: retained detail endpoint teacher or exact learning schedule changed".into());}
                    return Ok(fresh);
                }
                if &base==z{return Ok(fresh);}
            }
            Err("E_INCOMPATIBLE: retained corpus proposal is not the exact native reconstructed teacher or parameter migration".into())
        };
        if let Some(growth)=state.get("specialistGrowthLineage").filter(|v|v.is_object()){
            // The original provider result and signed previous journal
            // already contain the complete base. Rebuild its exact migration
            // rather than duplicating a potentially enormous graph in CURRENT.
            let derived;
            let base=if let Some(value)=growth.get("baseProposal"){value}else{
                let initial=incremental_base(old,provider,image,b)?.0;
                let interior=if image&&growth["interiorTeacherApplied"]==true{
                    crate::owned_artwork_corpus::interior::construct(&initial,b)?.ok_or("E_INTEGRITY: recorded interior teacher extension is unavailable")?
                }else{initial};
                let codec=if image&&growth["codecRadianceTeacherApplied"]==true{
                    crate::owned_artwork_corpus::codec_radiance::construct(&interior,b)?.ok_or("E_INTEGRITY: recorded codec radiance source teacher extension is unavailable")?
                }else{interior};
                let coarse=if image&&growth["coarseParentTeacherApplied"]==true{
                    crate::owned_artwork_corpus::refinement::construct(&codec,b)?.ok_or("E_INTEGRITY: recorded coarse-parent teacher extension is unavailable")?
                }else{codec};
                let typed=if image&&growth["typedObservationTeacherApplied"]==true{
                    crate::owned_artwork_corpus::typed_observation::construct(&coarse,b)?.ok_or("E_INTEGRITY: recorded typed source teacher extension is unavailable")?
                }else{coarse};
                let relational=if image&&growth["relationalTypedTeacherApplied"]==true{
                    crate::owned_artwork_corpus::typed_observation::construct_relational(&typed,b)?.ok_or("E_INTEGRITY: recorded relational typed source teacher extension is unavailable")?
                }else{typed};
                let reviewed=if image&&growth["reviewedSpatialTeacherApplied"]==true{
                    crate::owned_artwork_corpus::typed_observation::construct_spatial(&relational,b)?.ok_or("E_INTEGRITY: recorded reviewed spatial source teacher extension is unavailable")?
                }else{relational};
                let radiant=if image&&growth["radianceTeacherApplied"]==true{
                    crate::owned_artwork_corpus::radiance::construct(&reviewed,b)?.ok_or("E_INTEGRITY: recorded radiance source teacher extension is unavailable")?
                }else{reviewed};
                let foundation=if image&&growth["foundationTeacherApplied"]==true{
                    crate::owned_artwork_corpus::foundation::construct(&radiant,b)?.ok_or("E_INTEGRITY: recorded foundation source teacher extension is unavailable")?
                }else{radiant};
                let context=if image&&growth["foundationNativeContextTeacherApplied"]==true{
                    crate::owned_artwork_corpus::foundation_context::construct(&foundation,b)?.ok_or("E_INTEGRITY: recorded native Foundation context extension is unavailable")?
                }else{foundation};
                let numeric=if image&&growth["preciseNumericTeacherApplied"]==true{
                    crate::owned_artwork_corpus::typed_observation::construct_numeric(&context,b)?.ok_or("E_INTEGRITY: recorded precise numeric teacher unavailable")?
                }else{context};
                let subject=if image&&growth["subjectPartitionTeacherApplied"]==true{
                    crate::owned_artwork_corpus::typed_observation::construct_subject(&numeric,b)?.ok_or("E_INTEGRITY: recorded subject partition unavailable")?
                }else{numeric};
                let ordinary=if image&&growth["ordinaryCompositionTeacherApplied"]==true{
                    crate::owned_artwork_corpus::composition::construct(&subject,b)?.ok_or("E_INTEGRITY: recorded ordinary composition teacher unavailable")?
                }else{subject};
                let spatial=if image&&growth["spatialRefinementTeacherApplied"]==true{
                    crate::owned_artwork_corpus::refinement::construct_spatial(&ordinary,b)?.ok_or("E_INTEGRITY: recorded spatial refinement teacher unavailable")?
                }else{ordinary};
                derived=if image&&growth["detailPositionTeacherApplied"]==true{
                    crate::owned_artwork_corpus::stochastic_detail::construct_position(&spatial,b)?.ok_or("E_INTEGRITY: recorded global detail position teacher unavailable")?
                }else{spatial};
                let digest=operative::digest_metered("native-progressive-image-base-proposal",&derived,&mut |n|b.charge(n,0))?;
                if growth["baseProposalDigest"]!=digest{return Err("E_INTEGRITY: exact reconstructed image specialist base proposal".into());}
                &derived
            };
            let mut fresh=compatible(base,b)?;
            if json!(fresh)!=growth["packedParameters"]{return Err("E_INTEGRITY: exact packed growth roster".into());}
            let hierarchical=matches!(growth["growthKind"].as_str(),Some("latent-detail"|"independent-detail-flow"|"detail-semantic"|"scene-grid"|"coarse-velocity"|"fine-velocity"|"scene-grid-and-coarse"|"scene-hierarchy"));
            let (mut rebuilt,deep)=if hierarchical{
                if !image{return Err("E_INTEGRITY: only actual image hierarchy may use scene growth".into());}
                let both=growth["growthKind"]=="scene-grid-and-coarse";
                let multiple=growth["growthKind"]=="scene-hierarchy";
                if multiple&&growth["plan"].as_object().is_none_or(|m|m.len()<2||m.keys().any(|k|!matches!(k.as_str(),"latent-detail"|"independent-detail-flow"|"detail-condition-course"|"detail-radiance-course"|"detail-semantic"|"scene-grid"|"coarse-velocity"|"fine-velocity"))){
                    return Err("E_INTEGRITY: exact staged image hierarchy roster".into());}
                let mut rebuilt=base.clone();let mut slots=BTreeSet::new();
                for kind in ["latent-detail","independent-detail-flow","detail-condition-course","detail-radiance-course","detail-semantic","scene-grid","coarse-velocity","fine-velocity"]{
                    if both&&!matches!(kind,"scene-grid"|"coarse-velocity")||multiple&&growth["plan"].get(kind).is_none()||!both&&!multiple&&growth["growthKind"]!=kind{continue;}
                    let expected=if both||multiple{&growth["plan"][kind]}else{&growth["plan"]};
                    let (plan,next)=if kind=="latent-detail"{
                        (crate::owned_artwork_corpus::latent_detail::capacity(&rebuilt,b)?,crate::owned_artwork_corpus::latent_detail::construct(&rebuilt,b)?)
                    }else if kind=="independent-detail-flow"{
                        (crate::owned_artwork_corpus::stochastic_detail::capacity(&rebuilt,b)?,crate::owned_artwork_corpus::stochastic_detail::construct(&rebuilt,b)?)
                    }else if kind=="detail-condition-course"{
                        (crate::owned_artwork_corpus::stochastic_detail::robust_capacity(&rebuilt,b)?,crate::owned_artwork_corpus::stochastic_detail::construct_robust(&rebuilt,b)?)
                    }else if kind=="detail-radiance-course"{
                        (crate::owned_artwork_corpus::stochastic_detail::radiance_capacity(&rebuilt,b)?,crate::owned_artwork_corpus::stochastic_detail::construct_radiance(&rebuilt,b)?)
                    }else if kind=="detail-semantic"{
                        (crate::owned_artwork_corpus::stochastic_detail::semantic_capacity(&rebuilt,b)?,crate::owned_artwork_corpus::stochastic_detail::construct_semantic(&rebuilt,b)?)
                    }else if kind=="scene-grid"{
                        (crate::owned_artwork_corpus::scene_grid::capacity(&rebuilt,b)?,crate::owned_artwork_corpus::scene_grid::construct(&rebuilt,b)?)
                    }else if kind=="coarse-velocity"{
                        (crate::owned_artwork_corpus::coarse_velocity::capacity(&rebuilt,b)?,crate::owned_artwork_corpus::coarse_velocity::construct(&rebuilt,b)?)
                    }else{
                        (crate::owned_artwork_corpus::fine_velocity::capacity(&rebuilt,b)?,crate::owned_artwork_corpus::fine_velocity::construct(&rebuilt,b)?)
                    };
                    if &plan!=expected{return Err("E_INTEGRITY: exact recorded hierarchical capacity".into());}
                    let next=next.ok_or("E_INTEGRITY: recorded independent hierarchy unavailable")?;
                    let names=if kind=="latent-detail"{crate::owned_artwork_corpus::latent_detail::exact_successor(&rebuilt,&next,b)?}
                        else if kind=="independent-detail-flow"{crate::owned_artwork_corpus::stochastic_detail::exact_successor(&rebuilt,&next,b)?}
                        else if kind=="detail-condition-course"{crate::owned_artwork_corpus::stochastic_detail::exact_robust_successor(&rebuilt,&next,b)?}
                        else if kind=="detail-radiance-course"{crate::owned_artwork_corpus::stochastic_detail::exact_radiance_successor(&rebuilt,&next,b)?}
                        else if kind=="detail-semantic"{crate::owned_artwork_corpus::stochastic_detail::exact_semantic_successor(&rebuilt,&next,b)?}
                        else if kind=="scene-grid"{crate::owned_artwork_corpus::scene_grid::exact_successor(&rebuilt,&next,b)?}
                        else if kind=="coarse-velocity"{crate::owned_artwork_corpus::coarse_velocity::exact_successor(&rebuilt,&next,b)?}
                        else{crate::owned_artwork_corpus::fine_velocity::exact_successor(&rebuilt,&next,b)?};
                    if names.iter().any(|name|slots.contains(name)){return Err("E_INTEGRITY: duplicate independent hierarchy slot".into());}
                    slots.extend(names);rebuilt=next;
                }
                (rebuilt,slots)
            }else{
                let trial=if growth["growthKind"]=="packed-detail"{crate::owned_artwork_corpus::packed_growth::construct(base,&growth["plan"],b)?}
                    else{super::initial_acquisition::construct_architecture(base,&growth["plan"],b)?};
                let deep=if growth["growthKind"]=="packed-detail"{crate::owned_artwork_corpus::packed_growth::exact_successor(base,next,b)?}
                    else if image{crate::owned_artwork_corpus::growth::exact_successor(base,next,&trial,b)?}
                    else{domain_growth::exact_successor(base,next,&trial,b)?};
                (trial,deep)
            };
            if growth["sparseCourse"].is_object(){
                let mut selected=fresh.clone();selected.extend(deep.iter().cloned());
                let mut course=sparse_specialist_course(base,&mut rebuilt,&selected,b)?;
                if growth["sparseCourse"]["executionPolicy"]==crate::owned_geometry_corpus_flow::RETAINED_CODEC_POLICY{
                    if state["request"]["derivative"]!="E03"||growth["family"]!="material-field"||!fresh.is_empty()||
                        state["incrementalLineage"]["retainedTextureCodec"].is_null(){
                        return Err("E_INTEGRITY: exact inherited material dependency course".into());
                    }
                    crate::owned_geometry_corpus_flow::material_course(&mut rebuilt,&mut course,&state["proposalCorpora"]["surface-flow"],b)?;
                }
                if course!=growth["sparseCourse"]||rebuilt!=*next{return Err("E_INTEGRITY: exact resource-efficient focused curriculum changed".into());}
            }else if hierarchical&&rebuilt!=*next{return Err("E_INTEGRITY: exact scene branch or original acquisition course changed".into());}
            if json!(deep)!=growth["deepParameters"]||deep.iter().any(|name|fresh.contains(name)){
                return Err("E_INTEGRITY: exact deep growth roster".into());
            }
            fresh.extend(deep);Ok(fresh)
        }else{compatible(next,b)}
    }
    fn artwork_warm(&self,work:&Work,configuration:&Value,state:&Value,checked:&crate::owned_graph::Checked,
        b:&mut Budget<'_>,cancel:&AtomicBool)->Result<(Option<Value>,Option<Value>)>{
        if state["acquisitionCheckpoint"].is_object()||state["request"].get("incrementalParent").is_none(){return Ok((None,None));}
        let(_,mut prior,_)=self.artwork_parent(configuration,state,b)?;
        let checkpoint=&prior["acquisitionCheckpoint"];
        let digest=operative::digest_metered("e01-inherited-numerical-checkpoint",checkpoint,&mut |n|b.charge(n,0))?;
        if state["incrementalLineage"]["prepared"]!=true||state["incrementalLineage"]["parentCheckpoint"]!=digest||
            state["incrementalLineage"]["verifiedParameters"]!=state["incrementalLineage"]["parameterCount"]{return Err("E_INTEGRITY: prior Artwork numerical bank was not completely verified".into());}
        let old=retained_parent_proposal(&prior,state)?;
        let next=effective_proposal(state);
        let fresh=self.verified_incremental_fresh(old.as_ref(),next,state,b)?;drop(old);
        let mut warm=prior["acquisitionCheckpoint"].take();let mut migration=None;
        if !fresh.is_empty(){
            let declarations=checked.program["parameters"].as_object().ok_or("E_MODEL: packed migration declarations")?;
            let old_rows=warm["parameters"].as_object().ok_or("E_INTEGRITY: retained Artwork parameter rows")?;
            let trainable=checked.recipe["trainable"].as_array().ok_or("E_MODEL: packed migration trainable roster")?.iter()
                .map(|v|v.as_str().ok_or("E_MODEL: packed trainable identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
            if old_rows.keys().any(|name|fresh.contains(name))||
                old_rows.keys().map(String::as_str).chain(fresh.iter().map(String::as_str)).collect::<BTreeSet<_>>()!=trainable{
                return Err("E_INTEGRITY: exact old and fresh packed parameter partition".into());
            }
            // Persist only the actual new component. Old tensor and both
            // Adam slots are unchanged, hardlinked from the verified parent.
            let store=acquisition_storage::Storage::open(&work.root,work.storage,Some(&warm),b)?;
            let metadata=b.limits.memory_bytes/16;let _metadata=self.reserve_external(metadata)?;store.admit_metadata(metadata)?;
            let reads=b.nested_read_meter(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);
            let write=self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64()).unwrap_or(work.storage)
                .min(b.limits.output_bytes.saturating_sub(b.output_bytes));
            store.grant(reads.clone(),write)?;
            let available=self.available_memory()?.min(b.limits.memory_bytes);
            let mut numeric=crate::owned_inference::Budget::new(available/2,b.limits.work.saturating_sub(b.work));
            let mut rows=serde_json::Map::new();
            let initialized=(||->Result<()>{
                for name in &fresh{
                    let descriptor=declarations.get(name).filter(|d|d["initializer"].is_object()&&d["trainable"]!=false)
                        .ok_or("E_MODEL: exact new packed detail initializer")?;
                    let row=numeric.with_live_scope(|budget|crate::owned_training::initialize_record(name,descriptor,
                        &checked.recipe["seed"],&store,budget,cancel))?;
                    rows.insert(name.clone(),row);
                }
                store.persist_seed(&json!({"parameters":rows}),&mut numeric,cancel)?;
                Ok(())
            })();
            b.record_observed(numeric.work,reads.used(),true)?;
            b.output_bytes=b.output_bytes.checked_add(store.written()).filter(|n|*n<=b.limits.output_bytes)
                .ok_or("E_RESOURCE_EXHAUSTED: exact packed detail initializer writes")?;
            initialized?;
            let init=operative::digest_metered("artwork-packed-detail-initialized",&json!(rows),&mut |n|b.charge(n,0))?;
            for(name,row)in rows{warm["parameters"][name]=row;}
            migration=Some(json!({"schema":"asterion.artwork-packed-detail-migration/1",
                "newParameters":fresh,"initialization":init,"parentTensorsAndOptimizerPreserved":true,"qualityVerified":false}));
        }
        Ok((Some(warm),migration))
    }
    /// New independently owned numerical banks can be initialized over
    /// signed step-zero prefixes. An interruption loses at most the current
    /// prefix, never all earlier weights. No optimizer clock, evidence or
    /// acquisition-performed claim is created by this preparation.
    pub(super) fn seed_initialization_pending(&self,state:&Value)->bool{
        if state["phase"]!="acquisition"||(state["request"].get("incrementalParent").is_some()&&state.get("specialistGrowthLineage").is_none())||
            !matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02"|"E03"|"E04"|"E05")){return false;}
        if state.get("seedInitialization").is_some(){
            return state["seedInitialization"]["complete"]!=true;
        }
        if !state["acquisitionCheckpoint"].is_null()||self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64()).is_none(){return false;}
        effective_proposal(state)["architecture"]["parameters"].as_object()
            .is_some_and(|rows|!rows.is_empty()&&rows.values().filter(|row|row["trainable"]!=false)
                .all(|row|row["initializer"].is_object()&&!row["chunks"].is_array()))
    }
    /// Reopen only the exact separately authorized sibling journal. The
    /// accepted producer's actual source encoder digest is bound by the
    /// owner host grant, not inferred from a job filename.
    fn visual_foundation_donor(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>)->Result<Option<(Work,Value)>>{
        let Some(g)=super::visual_foundation::grant(&state["request"],configuration)?else{return Ok(None)};
        if g["sourceNamespace"]==self.source.namespace()||g["job"]==state["id"]{
            return Err("E_PERMISSION: distinct signed image donor and target".into())
        }
        let current=PathBuf::from(operative::field(configuration,"journal")?);
        if current.file_name().and_then(|v|v.to_str())!=Some(self.source.revision())||
            current.parent().and_then(|v|v.file_name()).and_then(|v|v.to_str())!=Some("asterion-native-acquisition-work"){
            return Err("E_SCOPE: exact private image acquisition sibling root".into())
        }
        let root=current.parent().ok_or("E_SCOPE: exact sibling journal root")?.join(operative::field(g,"sourceRevision")?);
        let id=operative::field(g,"job")?;
        if root.canonicalize()?!=root||root.join(id).canonicalize()?!=root.join(id)||
            !std::fs::symlink_metadata(root.join(id).join("LOCK")).is_ok_and(|m|m.file_type().is_file()){
            return Err("E_UNAVAILABLE: exact accepted image donor journal not retained".into())
        }
        let mut donor_configuration=configuration.clone();donor_configuration["journal"]=json!(root);
        let work=Work::open(&donor_configuration,id,false)?;
        let prior=work.load(operative::field(g,"sourceNamespace")?,&self.trust,b)?.ok_or("E_UNAVAILABLE: exact signed image source checkpoint")?;
        Ok(Some((work,prior)))
    }
    fn prepare_zero_checkpoint(&self,work:&Work,configuration:&Value,state:&mut Value,checked:&crate::owned_graph::Checked,
        identity:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<()>{
        use crate::owned_training::initialize_record;
        let declaration=checked.program["parameters"].as_object().ok_or("E_MODEL: admitted initializer declarations")?;
        let names:BTreeSet<_>=checked.recipe["trainable"].as_array().ok_or("E_MODEL: admitted seed roster")?.iter()
            .map(|v|v.as_str().ok_or("E_MODEL: exact seed identity")).collect::<std::result::Result<_,_>>()?;
        if names.is_empty()||names.len()!=checked.recipe["trainable"].as_array().unwrap().len()||
            names.iter().any(|name|declaration.get(*name).is_none_or(|d|d["trainable"]==false||d["chunks"].is_array()||!d["initializer"].is_object())){
            return Err("E_INTEGRITY: only independently initialized owned parameters can enter the seed prefix".into());
        }
        let write_grant=self.task_runtime.as_ref().and_then(|v|v["retainedAcquisitionWriteBytes"].as_u64()).filter(|n|*n>0&&*n<=work.storage)
            .ok_or("E_PERMISSION: exact admitted initialization disk grant")?;
        let program=operative::digest_metered("native-acquisition-program",&checked.program,&mut |n|b.charge(n,0))?;
        let recipe=operative::digest_metered("native-acquisition-recipe",&checked.recipe,&mut |n|b.charge(n,0))?;
        let samples=operative::digest_metered("native-acquisition-samples",&json!({"corpus":identity,"stageCounts":counts}),&mut |n|b.charge(n,0))?;
        let zero_cursors: BTreeMap<_,_>=counts.keys().map(|name|(name.clone(),0u64)).collect();
        let mut inherited=serde_json::Map::new();
        let fresh:BTreeSet<String>=if state.get("specialistGrowthLineage").is_some(){
            let (_,prior,_)=self.artwork_parent(configuration,state,b)?;
            let checkpoint=&prior["acquisitionCheckpoint"];
            let digest=operative::digest_metered("e01-inherited-numerical-checkpoint",checkpoint,&mut |n|b.charge(n,0))?;
            if state["incrementalLineage"]["prepared"]!=true||state["incrementalLineage"]["parentCheckpoint"]!=digest||
                state["incrementalLineage"]["verifiedParameters"]!=state["incrementalLineage"]["parameterCount"]{
                return Err("E_INTEGRITY: prior numerical bank must be completely verified before specialist initialization".into());
            }
            inherited=checkpoint["parameters"].as_object().ok_or("E_INTEGRITY: inherited numerical rows")?.clone();
            let old=retained_parent_proposal(&prior,state)?;
            let fresh=self.verified_incremental_fresh(old.as_ref(),effective_proposal(state),state,b)?;
            if inherited.keys().any(|name|fresh.contains(name))||
                inherited.keys().map(String::as_str).chain(fresh.iter().map(String::as_str)).collect::<BTreeSet<_>>()!=names{
                return Err("E_INTEGRITY: inherited and fresh specialist parameter partition".into());
            }
            fresh
        }else{names.iter().map(|name|(*name).to_owned()).collect()};
        let checkpoint=&state["acquisitionCheckpoint"];
        let mut next=if checkpoint.is_null(){json!({"schema":"asterion.native-acquisition-checkpoint/1","sourceRevision":self.source.revision(),
            "program":program,"recipe":recipe,"samples":samples,"step":0,"cursors":zero_cursors,
            "numericalPolicy":{"reference":"native-f32-edges-f64-adjoints-adamw-v1","acceleration":checked.program.get("accelerationPolicy").or_else(||checked.program["policy"].get("acceleration"))},"parameters":inherited})
        }else{
            if checkpoint["schema"]!="asterion.native-acquisition-checkpoint/1"||checkpoint["sourceRevision"]!=self.source.revision()||checkpoint["program"]!=program||checkpoint["recipe"]!=recipe||checkpoint["samples"]!=samples||checkpoint["step"]!=0||
                checkpoint["cursors"]!=json!(zero_cursors)||checkpoint["parameters"].as_object().is_none_or(|rows|
                    inherited.iter().any(|(name,row)|rows.get(name)!=Some(row))||
                    rows.iter().any(|(name,row)|!inherited.contains_key(name)&&(!fresh.contains(name)||row["step"]!=0||row["acquisition"]["updates"]!=0))){
                return Err("E_INTEGRITY: exact signed step-zero initializer prefix".into());
            }checkpoint.clone()
        };
        let cursor=next["parameters"].as_object().ok_or("E_INTEGRITY: seed prefix parameter map")?.len().checked_sub(inherited.len()).ok_or("E_INTEGRITY: missing inherited numerical rows")?;
        if fresh.iter().take(cursor).any(|name|next["parameters"].get(name).is_none()){
            return Err("E_INTEGRITY: signed initializer prefix order".into());
        }
        if cursor>=fresh.len(){return Err("E_INTEGRITY: completed seed must enter actual optimization".into());}
        let available=self.available_memory()?.min(b.limits.memory_bytes);
        let target=available/32;let mut selected=0u64;let mut prefix=Vec::new();
        for name in fresh.iter().skip(cursor){
            let d=&declaration[name];let shape=crate::owned_inference::integers(&d["shape"])?;
            let bytes=(crate::owned_inference::extent(&shape)? as u64).checked_mul(20).ok_or("E_LIMIT: streamed seed parameter extent")?;
            let sum=selected.checked_add(bytes).ok_or("E_LIMIT: streamed initial prefix extent")?;
            if !prefix.is_empty()&&sum>target{break;}
            prefix.push(name.clone());selected=sum;
        }
        let mut donor_tensors=serde_json::Map::new();
        if let Some(g)=super::visual_foundation::grant(&state["request"],configuration)?{
            let retained=state["visualFoundationLineage"].clone();
            // Compatibility is resolved against the actual operative target,
            // never a prospective tier or the declared width alone. A fully
            // incompatible encoder simply leaves independent training intact.
            let needs_observation=retained.is_null()||retained["state"]=="compatible"&&prefix.iter().any(|name|retained["masters"].get(name).is_some());
            if needs_observation{
                let already_transferred=next["parameters"].as_object().unwrap().keys().any(|name|retained["masters"].get(name).is_some());
                let resolved=(||->Result<Option<(Work,Value,Value)>>{
                    let (donor,prior)=self.visual_foundation_donor(configuration,state,b)?.ok_or("E_SCOPE: authorized visual donor")?;
                    let residency=crate::native_program::value_bytes(&prior,b.limits.memory_bytes,0)?;
                    let _resident=self.reserve_external(residency)?;
                    let source=effective_proposal(&prior);let target=effective_proposal(state);
                    let Some((names,topology))=super::visual_foundation::compatible(source,target,b)?else{return Ok(None)};
                    let tensors=super::visual_foundation::donor_checkpoint(&prior,g,&names,b)?;
                    let masters=tensors.as_object().ok_or("E_MODEL: actual acquired encoder masters")?.iter()
                        .map(|(name,v)|(name.clone(),v["sha256"].clone())).collect::<BTreeMap<_,_>>();
                    let receipt=json!({"schema":super::visual_foundation::RECEIPT,"state":"compatible","source":g,"topologySha256":topology,"masters":masters,
                        "targetOptimizer":"fresh-target-moments/1","dependencyInstalled":false,"qualityEvaluated":false});
                    if !retained.is_null()&&retained!=receipt{return Err("E_INTEGRITY: exact visual donor changed between initializer prefixes".into())}
                    for (name,row) in next["parameters"].as_object().unwrap(){
                        if let Some(sha)=masters.get(name){if &row["tensor"]["sha256"]!=sha{return Err("E_INTEGRITY: previously initialized visual donor master".into())}}
                    }
                    Ok(Some((donor,tensors,receipt)))
                })();
                let observed=match resolved{
                    Ok(v)=>v,
                    Err(error) if !already_transferred=>{
                        // No donor record has ever entered the target's
                        // signed checkpoint. Preserve independent Train if
                        // donor custody, accepted topology or actual working
                        // resources no longer support this optional origin.
                        b.check()?;
                        state["visualFoundationLineage"]=json!({"schema":super::visual_foundation::RECEIPT,"state":"unavailable","source":g,
                            "reason":"exact-donor-reopen-or-proof-unavailable","targetOptimizer":"independent-target-moments/1","dependencyInstalled":false,"qualityEvaluated":false});
                        drop(error);None
                    }
                    Err(error)=>return Err(error)
                };
                if let Some((donor,tensors,receipt))=observed{
                    let mut footprint=work.storage_footprint(b)?.bytes;
                    for name in &prefix{
                        if let Some(tensor)=tensors.get(name){
                            super::visual_foundation::copy_master(&donor.root,work,tensor,&mut footprint,b)?;
                            donor_tensors.insert(name.clone(),tensor.clone());
                        }
                    }
                    std::fs::File::open(&work.root)?.sync_all()?;
                    state["visualFoundationLineage"]=receipt;
                }else if state["visualFoundationLineage"]["state"]!="unavailable"{
                    if already_transferred{return Err("E_INTEGRITY: exact previously initialized encoder topology changed".into())}
                    state["visualFoundationLineage"]=json!({"schema":super::visual_foundation::RECEIPT,"state":"incompatible","source":g,
                        "targetOptimizer":"independent-target-moments/1","dependencyInstalled":false,"qualityEvaluated":false});
                }
            }
        }
        // The freshly copied signed donor spans must join the target
        // read-only reference authorization before Storage validates them.
        // This opening-only projection never enters a signed checkpoint;
        // persist_seed writes full fresh Adam rows, or no prefix at all.
        let mut opening=next.clone();
        for(name,tensor)in &donor_tensors{opening["parameters"][name]=json!({"tensor":tensor});}
        let storage=acquisition_storage::Storage::open(&work.root,work.storage,Some(&opening),b)?;
        drop(opening);
        let metadata=b.limits.memory_bytes/16;let _metadata=self.reserve_external(metadata)?;storage.admit_metadata(metadata)?;
        let reads=b.nested_read_meter(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);
        let write=write_grant.min(b.limits.output_bytes.saturating_sub(b.output_bytes));
        storage.grant(reads.clone(),write)?;
        let mut numeric=crate::owned_inference::Budget::new(available/2,b.limits.work.saturating_sub(b.work));
        let mut rows=serde_json::Map::new();
        let result=(||->Result<()>{
            for name in &prefix{
                let d=&declaration[name];
                let row=numeric.with_live_scope(|budget|{
                    if let Some(tensor)=donor_tensors.get(name){
                        use crate::owned_training::CheckpointStorage;
                        let shape=crate::owned_inference::integers(&d["shape"])?;
                        let zero=storage.zero_f64(&shape,budget,cancel)?;
                        Ok(json!({"step":0,"acquisition":{"updates":0,"evidence":[],"objectives":[]},"tensor":tensor,"first":zero,"second":zero}))
                    }else{initialize_record(name,d,&checked.recipe["seed"],&storage,budget,cancel)}
                })?;
                rows.insert(name.clone(),row);
            }
            storage.persist_seed(&json!({"parameters":rows}),&mut numeric,cancel)?;
            Ok(())
        })();
        // Account the attempted work and writes, including an interrupted
        // prefix. The prior signed checkpoint remains authoritative on error.
        b.record_observed(numeric.work,reads.used(),true)?;
        b.output_bytes=b.output_bytes.checked_add(storage.written()).filter(|n|*n<=b.limits.output_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: actual initializer disk writes")?;
        result?;
        for (name,row)in rows{next["parameters"][name]=row;}
        let initialized=next["parameters"].as_object().unwrap().len();
        let complete=initialized==names.len();
        if complete&&state["visualFoundationLineage"]["state"]=="compatible"{
            let masters=state["visualFoundationLineage"]["masters"].as_object().ok_or("E_INTEGRITY: exact initialized visual encoder master roster")?;
            for(name,sha)in masters{
                let row=&next["parameters"][name];
                if row["tensor"]["sha256"]!=*sha||row["step"]!=0||row["acquisition"]["updates"]!=0{
                    return Err("E_INTEGRITY: completed visual initialization must contain every transferred master and fresh clock".into())
                }
            }
            let transferred=masters.len();
            state["visualFoundationLineage"]["transferCompleted"]=json!(true);
            state["visualFoundationLineage"]["transferredTensors"]=json!(transferred);
        }
        state["acquisitionCheckpoint"]=next;
        state["seedInitialization"]=json!({"schema":"asterion.native-corpus-seed-prefix/1","initialized":initialized,"inherited":inherited.len(),"total":names.len(),"complete":complete,"optimizerStep":0});
        state["pending"]=if complete{Value::Null}else{json!("Initializing native parameter bank; verified prefixes retained")};
        Ok(())
    }
    fn advance_corpus(&mut self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<()>{
        if let Some(replay)=configuration.get("artworkLocalizedReplay"){
            if replay["schema"]!=crate::owned_artwork_corpus::replay::POLICY||
                replay["sourceRevision"]!=self.source.revision()||replay["parent"]!=state["request"]["incrementalParent"]||
                replay["parent"].is_null()||!matches!(state["request"]["derivative"].as_str(),Some("E01"|"E02")){
                return Err("E_INTEGRITY: exact localized Artwork correction parent".into());
            }
        }
        if artwork_inheritance_pending(state){return self.prepare_artwork_inheritance(work,configuration,state,b);}
        let profile=self.corpus_profile(b)?;let request=&state["request"];let derivative=operative::field(request,"derivative")?;
        let mut nexus_index=nexus::IndexRead::default();
        match operative::field(state,"phase")?{
            "proposal"=>{
                let operation=operative::field(request,"architectureOperation")?;
                if profile["payload"]["data"]["architectureProviderOperations"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|row|row==operation)){
                    return Err("E_PERMISSION: source file does not own this derivative's actual architecture construction operation".into());
                }
                let compact_artwork=matches!(derivative,"E01"|"E02")&&operation.ends_with("/artwork-corpus")&&
                    request["architectureObjective"]["goals"]["schema"]==if derivative=="E02"{"asterion.e02-native-corpus-objective/1"}else{"asterion.e01-native-corpus-objective/1"};
                let compact_specialty=match derivative{
                    "E03" if self.standalone_geometry_training_source().is_some()&&operation.ends_with("/geometry-corpus")&&request["architectureObjective"]["goals"]["schema"]=="asterion.e03-native-corpus-objective/1"=>Some("geometry"),
                    "E04" if self.standalone_animation_training_source().is_some()&&operation.ends_with("/animation-corpus")&&request["architectureObjective"]["goals"]["schema"]=="asterion.e04-native-corpus-objective/1"=>Some("video"),
                    "E05" if self.standalone_sound_training_source().is_some()&&operation.ends_with("/sound-corpus")&&request["architectureObjective"]["goals"]["schema"]=="asterion.e05-native-corpus-objective/1"=>Some("audio"),
                    _=>None,
                };
                let mut evidence=Vec::new();let mut observed=serde_json::Map::new();let mut retained=0u64;let mut evidence_memory=Vec::new();let mut media=serde_json::Map::new();
                let mut initial_bindings=BTreeMap::new();
                let mut metric_ports=BTreeMap::new();let mut metric_provenance=Vec::new();
                let character_identity=if derivative=="K01"{Some(operative::field(request,"identity")?)}else{None};
                let references=request["evidence"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=64).ok_or("E_RESOURCE: bounded actual initial architecture evidence")?;
                let mut metric_groups=BTreeSet::<String>::new();let mut metric_roots=BTreeSet::<String>::new();
                let mut selections=BTreeSet::new();let mut ordinary=Vec::new();let mut calibrated=Vec::new();
                let mut metric_exclusion=Value::Null;
                for reference in references{
                    let metric=is_character_metric_reference(reference,derivative)?;
                    let key=(operative::field(reference,"corpus")?,reference["ordinal"].as_u64().ok_or("E_TYPE: actual initial evidence ordinal")?);
                    if !selections.insert(key){return Err("E_EVIDENCE: duplicate architecture or calibrated evidence occurrence".into());}
                    if metric{calibrated.push(reference);}else{ordinary.push(reference);}
                }
                if ordinary.is_empty(){return Err("E_EVIDENCE: topology acquisition must have actual ordinary construction evidence".into());}
                for reference in calibrated.into_iter().chain(ordinary){
                    let metric=is_character_metric_reference(reference,derivative)?;
                    let corpus=operative::field(reference,"corpus")?;let ordinal=reference["ordinal"].as_u64().ok_or("E_TYPE: actual initial evidence ordinal")?;
                    if !observed.contains_key(corpus){observed.insert(corpus.to_owned(),self.corpus_info_for(configuration,corpus,metric,b,&cancel)?);}
                    if !metric&&metric_exclusion.is_null()&&!metric_roots.is_empty(){
                        metric_exclusion=json!({"groups":metric_groups,"evidence":metric_roots});
                    }
                    let sample=self.corpus_sample(configuration,&profile,corpus,ordinal,Some(reference),if metric{character_identity}else{None},&metric_exclusion,None,None,false,None,&mut nexus_index,b,&cancel)?;
                    initial_bindings.insert((corpus,ordinal),json!({"corpus":corpus,"ordinal":ordinal,"sampleDigest":sample["sampleDigest"],
                        "use":reference["use"],"requestedRoots":reference_roots(reference)?.map(|roots|roots.into_iter().collect::<Vec<_>>()),
                        "observedRoots":sample["evidence"]}));
                    for (key,value) in sample["characterMetricPorts"].as_object().into_iter().flatten(){
                        b.charge(1,0)?;
                        if let Some(prior)=metric_ports.get(key){
                            if prior!=value{return Err("E_CONFLICT: actual K01 materialization selects conflicting original source authority".into());}
                            continue;
                        }
                        let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
                        retained=retained.checked_add(bytes).ok_or("E_LIMIT: actual retained K01 calibrated source ports")?;
                        if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete scoped K01 calibrated source ports".into());}
                        evidence_memory.push(self.reserve_external(bytes)?);
                        metric_ports.insert(key.clone(),value.clone());
                    }
                    for(name,value)in sample["mediaAssets"].as_object().ok_or("E_TYPE: actual original input resources")?{
                        if !check_reused_original(media.get(name),value,b)?{
                            let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
                            retained=retained.checked_add(bytes).ok_or("E_LIMIT: retained original construction media")?;
                            if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete original construction media catalog".into());}
                            evidence_memory.push(self.reserve_external(bytes.checked_add(1024)
                                .ok_or("E_LIMIT: retained original construction media")?)?);
                            media.insert(name.clone(),value.clone());
                        }
                    }
                    let mut provenance=sample.get("provenance").cloned().unwrap_or_else(||json!({}));
                    if !provenance.is_object(){return Err("E_TYPE: actual original acquisition provenance".into());}
                    provenance["nativeAcquisition"]=json!({"corpus":observed[corpus],"ordinal":ordinal,"sources":sample["evidence"],"groups":sample["groups"],"preparation":sample["preparation"],"partition":sample["partition"]});
                    if let Some(occurrences)=sample.get("characterMetricNativeOccurrences"){
                        provenance["nativeAcquisition"]["metricNativeOccurrences"]=occurrences.clone();
                    }
                    if let Some(occurrences)=sample.get("characterMetricMediaOccurrences"){
                        provenance["nativeAcquisition"]["metricMediaOccurrences"]=occurrences.clone();
                    }
                    if provenance.get("groups").is_none(){provenance["groups"]=sample["groups"].clone();}
                    // Retain original source/work and optional memory grants
                    // exactly. A construction grant never invents them.
                    if provenance.get("sources").is_none(){provenance["sources"]=sample["evidence"].clone();}
                    if metric{
                        for (items,set) in [(&sample["groups"],&mut metric_groups),(&sample["evidence"],&mut metric_roots)]{
                            for value in items.as_array().ok_or("E_INTEGRITY: frozen calibrated source provenance")?{
                                b.charge(1,0)?;set.insert(value.as_str().ok_or("E_INTEGRITY: exact calibrated source provenance string")?.to_owned());
                            }
                        }
                    }
                    let mut row=json!({"root":sample["sampleDigest"],"sha256":sample["sampleDigest"],"native":if metric{json!({"calibratedOccurrenceOnly":true,"claimsCanonicalTruth":false})}else if compact_artwork{artwork_proposal_observations(&sample,b)?}else if let Some(modality)=compact_specialty{specialty_corpus_proposal_observations(&sample,modality,b)?}else{sample["fields"].clone()},"rightsReceipt":sample["rightsReceipt"],"groups":sample["groups"],
                        "provenance":provenance,
                        "uncertainty":["construction evidence; independent acceptance is separate"]});
                    if let Some(rights)=sample.get("memoryRights"){row["memoryRights"]=rights.clone();}
                    retained=retained.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: actual source context")?;
                    if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete source context for owned topology construction".into());}
                    evidence_memory.push(self.reserve_external(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?)?);
                    if metric{metric_provenance.push(row);}else{evidence.push(row);}
                }
                drop(nexus_index);
                if derivative=="K02"&&request["constructionObjective"]["goals"]["writtenMethodology"]==true{
                    // Reject a missing or ambiguous original before proposing
                    // architecture or advancing the acquisition curriculum.
                    assets::authored_corpus_asset(&request["constructionObjective"],&media,&evidence,b)?;
                }
                let _evidence=self.reserve_external(retained.checked_mul(2).ok_or("E_LIMIT: source context and actual owned input")?)?;
                let inputs=json!({"evidence":evidence,"objective":request["architectureObjective"],"seed":request["seed"],"revision":self.source.revision(),"deterministic":true});
                let outcome=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"inputs":inputs,"seed":super::direct_experience::authored_seed(&request["seed"])?}),b,cancel)?;
                self.check_output_retention(&outcome["dependencies"],"export",b.cancellation())?;
                if outcome["result"]["state"]!="unaccepted-owned-architecture"||outcome["result"]["sourceRevision"]!=self.source.revision()||outcome["result"]["derivative"]!=derivative||
                    outcome["result"]["canonicalWrite"]!=false||outcome["result"]["acquisitionPerformed"]!=false{
                    return Err("E_INTEGRITY: actual E09 architecture construction result changed its authority or acquisition state".into());
                }
                let architecture=&outcome["result"]["architectureProposal"]["architecture"];
                if architecture["source"]["namespace"]!=self.source.namespace()||architecture["source"]["revision"]!=self.source.revision()||architecture["source"]["operation"]!=operation||architecture["profile"]!=derivative{
                    return Err("E_INTEGRITY: owned variable topology lost its actual operative producer".into());
                }
                let mut matched_inherited=None;
                let (operative,retention,growth,deferred)=self.capacity_choice(work,configuration,&profile,state,
                    &outcome["result"]["architectureProposal"],&observed,&mut matched_inherited,b)?;
                // Only the derivative-specific fitter (then the private
                // compiler) sees the calibrated originals and occurrences.
                // The topology proposal has already consumed ordinary rows.
                evidence.extend(metric_provenance);evidence.extend(metric_ports.into_values());
                // Calibrated rows are inspected first, but the result binds
                // the original request order consumed by NativeCorpusResolver.
                let bindings=references.iter().map(|reference|{
                    let key=(operative::field(reference,"corpus")?,reference["ordinal"].as_u64().ok_or("E_INTEGRITY: bound source ordinal")?);
                    initial_bindings.remove(&key).ok_or_else(||"E_INTEGRITY: missing bound source occurrence".into())
                }).collect::<Result<Vec<_>>>()?;
                if let Some(value)=matched_inherited{state["matchedTeachingCadence"]=value;}
                if let Some(proposal)=operative{state["operativeArchitectureProposal"]=proposal;}
                if let Some(record)=retention{state["topologyRetention"]=record;}
                if let Some(record)=growth{state["specialistGrowthLineage"]=record;}
                if let Some(reason)=deferred{state["specialistCapacityDeferred"]=json!(reason);}
                if !metric_exclusion.is_null(){state["characterMetricExclusion"]=metric_exclusion;}
                state["proposal"]=outcome;state["evidence"]=json!(evidence);state["initialEvidenceBindings"]=json!(bindings);state["proposalCorpora"]=Value::Object(observed);state["mediaAssets"]=Value::Object(media);state["phase"]=json!("acquisition");
            }
            "acquisition"=>{
                let resource_start=scheduling::counters(b);
                let(operation,enrollment)=self.corpus_enrollment(&profile,operative::field(request,"acquisitionOperation")?,b)?;
                let architecture_operation=operative::field(request,"architectureOperation")?;
                if enrollment["architectureProviders"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|name|name==architecture_operation)){
                    return Err("E_PERMISSION: actual acquired topology is not owned by this enrollment".into());
                }
                let proposal=effective_proposal(state);
                let checked=self.admit_effective_corpus_proposal(configuration,&profile,&enrollment,state,b)?;
                let mut counts=BTreeMap::new();let mut banks=serde_json::Map::new();let mut stage_corpora=BTreeMap::new();let mut stage_graphs=BTreeMap::new();
                for stage in checked.recipe["stages"].as_array().ok_or("E_TYPE: actual admitted curriculum")?{
                    let corpus=operative::field(stage,"corpus")?;if !banks.contains_key(corpus){banks.insert(corpus.to_owned(),self.corpus_info(configuration,corpus,b,&cancel)?);}
                    let name=operative::field(stage,"name")?;counts.insert(name.to_owned(),banks[corpus]["count"].as_u64().ok_or("E_TYPE: actual corpus stage extent")?);stage_corpora.insert(name.to_owned(),corpus.to_owned());stage_graphs.insert(name.to_owned(),operative::field(stage,"graph")?.to_owned());
                }
                let identity=json!({"schema":"asterion.immutable-acquisition-corpus/1","preparationOwner":{"namespace":self.source.namespace(),"revision":self.source.revision()},"corpora":banks});
                if self.seed_initialization_pending(state){
                    return self.prepare_zero_checkpoint(work,configuration,state,&checked,&identity,&counts,b,&cancel);
                }
                let history_cap=b.limits.memory_bytes/2;
                let history=if configuration.get("acquisitionRollbackGenerations").is_some(){
                    b.with_memory_cap(history_cap,|b|work.verify_acquisition_history(state,configuration,&self.trust,b))?
                }else{None};
                let history_memory=if history.is_some(){Some(self.reserve_external(history_cap/8)?)}else{None};
                let (warm,migration)=self.artwork_warm(work,configuration,state,&checked,b,&cancel)?;
                let checkpoint=&state["acquisitionCheckpoint"];
                let _warm_residency=warm.as_ref().map(|value|self.reserve_external(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)).transpose()?;
                let inherited_checkpoint=warm.as_ref().unwrap_or(checkpoint);
                let maximum_sample_bytes=effective_proposal(state)["acquisition"]["maximum_sample_bytes"]
                    .as_u64().ok_or("E_MODEL: actual owned sample extent")?;
                let capture=scheduling::capture_ceiling(state)?;
                let artwork_ceiling=crate::owned_artwork_corpus::slice_ceiling(&proposal["architecture"],&checked.recipe,checkpoint,&counts,b)?;
                let geometry_ceiling=crate::owned_geometry_corpus_flow::slice_ceiling(&proposal["architecture"],&checked.recipe,checkpoint,&counts,b)?;
                let animation_ceiling=crate::owned_animation_corpus::slice_ceiling(&proposal["architecture"],&checked.recipe,checkpoint,&counts,b)?;
                let sound_ceiling=crate::owned_sound_corpus::slice_ceiling(&proposal["architecture"],&checked.recipe,checkpoint,&counts,b)?;
                let ceiling=[capture,artwork_ceiling,geometry_ceiling,animation_ceiling,sound_ceiling].into_iter().flatten().min();
                let slice=scheduling::plan(&checked.recipe,checkpoint,&state["progress"],maximum_sample_bytes,ceiling,b)?;
                let requested=expected_window_admitted(&checked.recipe,checkpoint,&counts,Some(&slice))?;
                let mut rows=BTreeMap::new();let mut held=0u64;let mut sample_memory=Vec::new();
                let mut prepared=BTreeMap::<(&str,u64,Option<u64>,Option<String>),Arc<Value>>::new();
                let mut preparation_cache=prepared_cache::Cache::open(work,configuration,state,b)?;
                let artwork=crate::owned_artwork_corpus::enabled(&proposal["architecture"])?;
                let geometry=proposal["architecture"]["profile"]=="E03";
                for(name,ordinal)in requested{
                    let corpus=stage_corpora.get(&name).ok_or("E_INTEGRITY: exact stage corpus authority")?.as_str();
                    let declaration=&configuration["corpora"][corpus];
                    require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
                    b.branch()?;
                    // Only aliases inside this authenticated activation may
                    // share a preparation. Never cross corpus, revision,
                    // purpose, work-item scope, or a fresh lease boundary.
                    let alias_bytes=u64::try_from(name.len())?.checked_add(256).ok_or("E_LIMIT: actual acquisition sample alias")?;
                    held=held.checked_add(alias_bytes).filter(|n|*n<=b.limits.memory_bytes/8)
                        .ok_or("E_RESOURCE_EXHAUSTED: the admitted acquisition prefix exceeds actual stage-alias residency")?;
                    sample_memory.push(self.reserve_external(alias_bytes)?);
                    let visit=if artwork||geometry||crate::owned_animation_corpus::enabled(&proposal["architecture"])||crate::owned_sound_corpus::enabled(&proposal["architecture"]){
                        let cursor=if checkpoint.is_null(){0}else{checkpoint["cursors"][&name].as_u64().ok_or("E_INTEGRITY: exact Artwork visit cursor")?};
                        Some(artwork_visit_epoch(cursor,ordinal,*counts.get(&name).ok_or("E_INVARIANT: exact Artwork visit count")?)?)
                    }else{None};
                    let role=if artwork{Some(stage_graphs.get(&name).ok_or("E_INTEGRITY: actual Artwork teaching graph")?.as_str())}else{None};
                    let mut scale=None;
                    if let Some(role)=role{
                        for p in declaration["preparations"].as_array().into_iter().flatten(){
                            if let Some(actual)=crate::owned_artwork_corpus::scheduled_role_scale(&p["selection"],role,ordinal,visit.unwrap_or(0))?{
                                scale=Some(actual);break;
                            }
                        }
                    }
                    let texture_role=role.and_then(|role|declaration["preparations"].as_array()?.iter().find_map(|p|{
                        let selection=&p["selection"];
                        if matches!(selection["artworkVisitSchedule"].as_str(),Some("role-scale-rotation/1"|"role-scale-rotation/2"|"role-scale-rotation/3")){
                            selection["artworkTextureRoles"].as_array().map(|roles|roles.iter().any(|v|v.as_str()==Some(role)))
                        }else{None}
                    }));
                    let mixed=role.is_some_and(|role|declaration["preparations"].as_array().into_iter().flatten().any(|p|
                        matches!(p["selection"]["artworkVisitSchedule"].as_str(),Some("role-scale-rotation/2"|"role-scale-rotation/3"))&&p["selection"]["artworkRoleScales"][role]=="mixed"));
                    let alias_role=role.map(|role|if mixed{format!("mixed-{}-{}-{}",scale.unwrap_or(role),visit.unwrap_or(0)&1,if texture_role==Some(true){"texture"}else{"media"})}else{match texture_role{
                        Some(true)=>format!("{}+texture",scale.unwrap_or(role)),
                        Some(false)=>format!("{}+media",scale.unwrap_or(role)),
                        None=>scale.unwrap_or(role).to_owned()
                    }});
                    let alias_epoch=if scale==Some("overview"){Some(0)}else{visit};
                    let alias_key=(corpus,ordinal,alias_epoch,alias_role);
                    let actual=if let Some(row)=prepared.get(&alias_key){
                        Arc::clone(row)
                    }else{
                        let sample=self.corpus_sample(configuration,&profile,corpus,ordinal,None,None,&state["characterMetricExclusion"],visit,role,crate::owned_animation_corpus::enabled(&proposal["architecture"]),Some(&mut preparation_cache),&mut nexus_index,b,&cancel)?;
                        let sample_bytes=crate::native_program::value_bytes(&sample,b.limits.memory_bytes,0)?;
                        if sample_bytes>maximum_sample_bytes{
                            return Err("E_RESOURCE_EXHAUSTED: actual prepared source exceeds the owned curriculum's declared sample extent".into());
                        }
                        let resident=sample_bytes.checked_add(256).ok_or("E_LIMIT: exact admitted native corpus sample")?;
                        held=held.checked_add(resident).filter(|n|*n<=b.limits.memory_bytes/8)
                            .ok_or("E_RESOURCE_EXHAUSTED: the next actual prepared example exceeds the host-admitted acquisition window")?;
                        sample_memory.push(self.reserve_external(resident)?);
                        let sample=Arc::new(sample);
                        prepared.insert(alias_key,Arc::clone(&sample));
                        sample
                    };
                    rows.insert((name,ordinal),actual);
                }
                drop(prepared);drop(nexus_index);
                // The compact original-derived E04 motion observations may
                // be cached during the following projection. Its private
                // footprint is refreshed before any post-preparation write.
                held=held.checked_add(crate::native_program::value_bytes(&checked.program,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: complete owned acquisition context")?;
                for graph in checked.graphs.values(){held=held.checked_add(crate::native_program::value_bytes(graph,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: complete owned graph context")?;}
                let _context=self.reserve_external(held.checked_mul(2).ok_or("E_LIMIT: actual acquisition context residency")?)?;
                // The exact acquired codec is read through its own
                // one-use, metered private projection capability. Close that
                // capability before opening optimizer storage: neither grant
                // can be rebound or write to a signed input generation.
                let artwork_projection=crate::owned_artwork_corpus::enabled(&proposal["architecture"])?;
                let geometry_projection=crate::owned_geometry_corpus_flow::enabled(&proposal["architecture"]);
                let animation_projection=crate::owned_animation_corpus::enabled(&proposal["architecture"]);
                let sound_projection=crate::owned_sound_corpus::enabled(&proposal["architecture"]);
                let mut animation_cache_residency=Vec::new();
                // No prepared-cache disk writes while codec Storage has a
                // live journal/storage census. Compact candidate slots are
                // staged in admitted memory and committed after projection.
                let mut animation_pending=BTreeMap::new();
                let derived=if artwork_projection||geometry_projection||animation_projection||sound_projection{
                    let projection=acquisition_storage::Storage::open(&work.root,work.storage,(!inherited_checkpoint.is_null()).then_some(inherited_checkpoint),b)?;
                    let metadata=b.limits.memory_bytes/16;
                    let _index=self.reserve_external(metadata)?;projection.admit_metadata(metadata)?;
                    let reads=b.nested_read_meter(b.limits.read_bytes.saturating_sub(b.read_bytes)/2);
                    let write=b.limits.output_bytes.saturating_sub(b.output_bytes)/2;
                    projection.grant(reads.clone(),write)?;
                    let available=self.available_memory()?.min(b.limits.memory_bytes);
                    let result=b.with_memory_cap(available,|b|if geometry_projection{
                        crate::owned_geometry_corpus_flow::derive(&proposal["architecture"],&checked,inherited_checkpoint,&projection,&mut rows,maximum_sample_bytes,b)
                    }else if sound_projection{crate::owned_sound_corpus::derive(&proposal["architecture"],&checked,inherited_checkpoint,&projection,&mut rows,maximum_sample_bytes,b)}else if animation_projection{crate::owned_animation_corpus::derive(&proposal["architecture"],&checked,inherited_checkpoint,&projection,&mut rows,maximum_sample_bytes,
                        &mut |identity,produced,b|{
                            let signature=json!({"producer":self.source.namespace(),"revision":self.source.revision(),"purpose":"train_owned_candidate","animationObservation":identity});
                            let key=prepared_cache::portable_key(&signature,b)?;
                            if let Some(value)=produced{
                                let bytes=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
                                if bytes<=preparation_cache.maximum_entry(){
                                    if let Ok(resident)=self.reserve_external(bytes.saturating_add(1024)){
                                        animation_pending.insert(key,(value.clone(),resident));
                                    }
                                }
                                Ok(Some(value))
                            }else{
                                if let Some((value,_))=animation_pending.get(&key){
                                    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
                                    if let Ok(resident)=self.reserve_external(bytes){animation_cache_residency.push(resident);return Ok(Some(value.clone()));}
                                }
                                let loaded=match preparation_cache.load(&key,Some(&key),self,b){
                                    Ok(value)=>value,Err(e) if e.to_string().starts_with("E_RESOURCE_EXHAUSTED:")=>None,Err(e)=>return Err(e),
                                };
                                let Some((mut cached,resident,_))=loaded else{return Ok(None)};
                                if cached["preparation"].as_array().is_none_or(|rows|!rows.is_empty())||cached["fields"].as_object().is_none_or(|rows|rows.len()!=1||!rows.contains_key("originalAnimationMotion")){
                                    return Err("E_INTEGRITY: exact isolated Animation observation cache payload".into());
                                }
                                animation_cache_residency.push(resident);
                                Ok(Some(cached["fields"]["originalAnimationMotion"].take()))
                            }
                        },b)}else{crate::owned_artwork_corpus::derive(&proposal["architecture"],&checked,inherited_checkpoint,&projection,&mut rows,maximum_sample_bytes,b)});
                    b.record_observed(0,reads.used(),true)?;
                    b.output_bytes=b.output_bytes.checked_add(projection.written()).filter(|v|*v<=b.limits.output_bytes)
                        .ok_or("E_RESOURCE_EXHAUSTED: actual acquired codec projection scratch")?;
                    drop(projection);
                    result?
                }else{0};
                drop(animation_cache_residency);
                let _derived=match self.reserve_external(derived){
                    Ok(resident)=>resident,
                    Err(_) if !animation_pending.is_empty()=>{animation_pending.clear();self.reserve_external(derived)?},
                    Err(error)=>return Err(error),
                };
                if !animation_pending.is_empty(){
                    preparation_cache.invalidate_footprint();
                    for (key,(value,_resident)) in animation_pending{
                        let mut fields=serde_json::Map::from_iter([("originalAnimationMotion".to_owned(),value)]);
                        match preparation_cache.save(&key,Some(&key),&mut fields,&mut Vec::new(),self,b){
                            Ok(())=>{},Err(e) if e.to_string().starts_with("E_RESOURCE_EXHAUSTED:")=>break,Err(e)=>return Err(e),
                        }
                    }
                }
                let prepared_index=preparation_cache.index();
                let storage=Arc::new(acquisition_storage::Storage::open_with_retention(&work.root,work.storage,(!inherited_checkpoint.is_null()).then_some(inherited_checkpoint),history,b)?);
                drop(history_memory);
                let metadata=b.limits.memory_bytes/16;let _storage=self.reserve_external(metadata)?;storage.admit_metadata(metadata)?;
                let context=Arc::new(AcquisitionContext{enrollment:operative::digest("native-acquisition-enrollment",&enrollment)?,program:checked.program,graphs:checked.graphs,
                    recipe:checked.recipe.clone(),batch:SampleBatch{identity,counts,rows},slice,warm});
                let inputs=json!({"recipe":checked.recipe,"samples":[],"checkpoint":checkpoint,"revision":self.source.revision()});
                let outcome=self.invoke_architecture_wire(&json!({"operation":request["acquisitionOperation"],"revision":self.source.revision(),"inputs":inputs,"seed":super::direct_experience::authored_seed(&request["seed"])?}),
                    &operation,storage.clone(),Arc::clone(&context),b,cancel.clone())?;
                // A long numerical slice cannot publish a checkpoint under
                // a construction lease that expired after preparation.
                for corpus in banks.keys(){
                    b.branch()?;
                    if self.corpus_info(configuration,corpus,b,&cancel)?!=banks[corpus]{
                        return Err("E_STALE: exact learning-bank capability changed during the numerical slice".into());
                    }
                }
                storage.verify_result(&outcome["result"],b)?;
                context.slice.verify_result(&outcome["result"])?;
                if outcome["result"]["sourceRevision"]!=self.source.revision()||outcome["result"]["canonicalWrite"]!=false||outcome["result"]["sealedTruthConsumed"]!=false||outcome["result"]["acquisitionPerformed"]!=true{
                    return Err("E_INTEGRITY: actual numerical acquisition changed source or release authority".into());
                }
                // The exact numerical result, its consumed corpus root, and
                // the window retirement roster share one signed CURRENT.
                // A failed save cannot expose a prepared or orphaned page.
                let consumed=consumption::stage_admitted(self,work,state,&context.recipe,&context.batch,&context.slice,&outcome["result"],b)?;
                state["consumedCorpus"]=consumed;
                if let Some(record)=migration{state["incrementalLineage"]["packedDetailMigration"]=record;}
                if outcome["result"]["complete"]!=true{
                    nexus::stage_adjacent_capture_overlap(self,state,&context.recipe,&outcome["result"]["checkpoint"],&context.batch.counts,&stage_corpora,b)?;
                }
                let coverage=scheduling::coverage(&context.recipe,&outcome["result"]["checkpoint"],&context.batch.counts,b)?;
                let observation=scheduling::observation(&context.slice,&outcome["result"],resource_start,b)?;
                state["acquisitionCheckpoint"]=outcome["result"]["checkpoint"].clone();state["progress"]=json!({"step":outcome["result"]["checkpoint"]["step"],"sampleCursors":outcome["result"]["checkpoint"]["cursors"],"last":outcome["result"]["last"],"dispatch":outcome["result"]["dispatch"],"receipt":outcome["receipt"],
                    "admittedSlice":context.slice.receipt(),"resourceObservation":observation,"coverage":coverage,"consumedEvidence":state["consumedCorpus"],
                    "numericalRollbackGenerations":configuration["acquisitionRollbackGenerations"],"protectedNumericalStates":state["acquisitionProtectedStates"],
                    "retiredPayloadPolicy":if configuration.get("acquisitionRollbackGenerations").is_some(){"explicit-host-retention; signed envelopes and protected baselines preserved"}else{"preserve-all-generations"}});
                if let Some(capacity)=outcome["result"].get("specialistCapacity"){
                    state["progress"]["specialistCapacity"]=capacity.clone();
                }
                if let Some(actual)=outcome["result"].get("actualOptimizerUpdates"){
                    state["progress"]["actualOptimizerUpdates"]=actual.clone();
                }
                if let Some(retained)=outcome["result"].get("retainedBankObservation"){
                    state["progress"]["retainedBankObservation"]=retained.clone();
                }
                if let Some(inactive)=outcome["result"].get("inactiveOptimizerVerification"){
                    state["progress"]["inactiveOptimizerVerification"]=inactive.clone();
                }
                if let Some(observations)=outcome["result"].get("stageTeachingObservations"){
                    state["teachingCadence"]=crate::owned_training::cadence::merge(&state["teachingCadence"],observations,b)?;
                    state["progress"]["stageTeachingObservations"]=observations.clone();
                }
                if let Some(rows)=outcome["result"].get("stepTeachingObservations"){
                    state["progress"]["stepTeachingObservations"]=rows.clone();
                    if crate::native_acceleration::matched_teaching(&configuration["graphAcquisition"]["trainingAcceleration"]){
                        if let Some(stages)=outcome["result"].get("stageTeachingObservations"){
                            let course=operative::field(state,"requestDigest")?;
                            let demand=matches!(state["request"]["specialistCapacityGrowth"]["schema"].as_str(),Some("asterion.progressive-image-specialist/2"|"asterion.progressive-domain-specialist/2"));
                            match crate::owned_training::cadence::merge_matched_mode(&state["matchedTeachingCadence"],stages,rows,course,demand,b){
                                Ok(matched)=>state["matchedTeachingCadence"]=matched,
                                Err(error) if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_BUDGET")=>{
                                    state["progress"]["matchedTeachingDiagnosticDeferred"]=json!(true);
                                },
                                Err(error)=>return Err(error),
                            }
                        }
                    }
                }
                state["corpora"]=json!(banks);
                state["preparedObservationCache"]=prepared_index;
                if outcome["result"]["complete"]==true{state["acquisition"]=outcome;state["phase"]=json!("fitting");}
            }
            "fitting"=>{
                self.revalidate_ordinary_corpus_sources(configuration,state,RetainedCorpusUse::LiveOriginals,b,&cancel)?;
                self.revalidate_character_metric_ports(configuration,state,b,&cancel)?;
                let restore_motion_evidence=derivative=="K06";
                let actual_evidence=if restore_motion_evidence{self.motion_fit_evidence(configuration,state,b,&cancel)?}else{state["evidence"].clone()};
                let _source=if restore_motion_evidence{
                    let passed=crate::native_program::value_bytes(&actual_evidence,b.limits.memory_bytes,0)?;
                    Some(self.reserve_external(passed.checked_mul(3).ok_or("E_LIMIT: exact Motion fitting evidence residency")?)?)
                }else{None};
                let mut fit=json!({"request":{"derivative":request["derivative"],"identity":request["identity"],"mode":request["mode"],
                    "objective":request["constructionObjective"],"seed":request["seed"],"evidence":actual_evidence,"reconstructionOperation":request["reconstructionOperation"]},
                    "sourceEvidence":actual_evidence});
                self.creator_fit(work,configuration,&mut fit,b,&cancel)?;
                if !state["characterMetricExclusion"].is_null()&&fit["phase"]=="assembly"&&
                    fit["fitting"]["fittedKnowledge"].as_object().is_none_or(|fits|!fits.values().any(|candidate|candidate["kind"]=="measured-metric-reconstruction")){
                    fit["phase"]=json!("rejected");
                    fit["pending"]=json!({"reason":"registered Character originals did not construct a unique supported metric reconstruction",
                        "uncertainty":fit["fitting"]["uncertainty"]});
                }
                if derivative=="E08"{
                    // Capture the actual post-enrollment fitting inputs before
                    // the private temporary fitter state is discarded.
                    state["e08FittingLineage"]=if fit["fitting"].is_object(){
                        json!({"schema":"asterion.e08-fit-input-lineage/1","inputs":e08_auxiliary_lineage(&fit["sourceEvidence"],b)?,
                            "outputRoots":fit["fitting"]["evidence"],"receipt":fit["fittingReceipt"]})
                    }else{json!({"schema":"asterion.e08-fit-input-lineage/1","notUsed":true})};
                }
                if restore_motion_evidence{state["evidence"]=actual_evidence;}
                state["fitting"]=fit["fitting"].clone();state["fittingReceipt"]=fit["fittingReceipt"].clone();
                state["pending"]=fit["pending"].clone();state["phase"]=fit["phase"].clone();
            }
            "assembly"=>{
                self.revalidate_ordinary_corpus_sources(configuration,state,RetainedCorpusUse::LiveOriginals,b,&cancel)?;
                self.revalidate_character_metric_ports(configuration,state,b,&cancel)?;
                self.assemble_corpus_candidate(work,configuration,state,&profile,b,&cancel)?;
                // A large assembly may outlive the opening grant even when
                // the source bytes are already captured in private work.
                for(name,_)in state["corpora"].as_object().ok_or("E_INTEGRITY: actual learning-bank authority roster")?{
                    b.branch()?;
                    require_corpus_construction_right(&configuration["corpora"][name],current_corpus_time(self)?)?;
                }
                state["phase"]=json!("complete");
            }
            _=>return Err("E_INTEGRITY: unknown native corpus-acquisition checkpoint phase".into()),
        }Ok(())
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn artwork_successor_requires_exact_prior_owner_target_and_topology(){
        let pin="a".repeat(64);let parent=json!({"job":"old","requestDigest":pin});
        let request=json!({"derivative":"E01","mode":"original","namespace":"artwork","identity":"Artwork","architectureOperation":"owned","acquisitionOperation":"fit","incrementalParent":parent});
        assert!(incremental_parent(&request,"next").unwrap().is_some());assert!(incremental_parent(&request,"old").is_err());
        let current=json!({"owner":"producer","baseline":"exact","request":request});
        let old=json!({"schema":"asterion.native-corpus-acquisition/1","id":"old","requestDigest":pin,"owner":"producer","baseline":"exact","phase":"complete",
            "request":request,"acquisition":{"result":{"complete":true}},"acquisitionCheckpoint":{"step":12},"proposal":{"result":{"architectureProposal":{"acquisition":{"steps":12}}}}});
        assert!(check_parent_identity(&old,&current,&parent,false).is_ok());
        let mut realistic=current.clone();realistic["request"]["derivative"]=json!("E02");
        assert!(incremental_parent(&realistic["request"],"next").unwrap().is_some());
        assert!(check_parent_identity(&old,&realistic,&parent,false).is_err());
        let mut realistic_old=old.clone();realistic_old["request"]["derivative"]=json!("E02");
        assert!(check_parent_identity(&realistic_old,&realistic,&parent,false).is_ok());
        let mut different=old.clone();different["request"]["namespace"]=json!("other");
        assert!(check_parent_identity(&different,&current,&parent,false).is_err());
        let old=json!({"architecture":{"profile":"E01","version":1,"kind":"native-graph","programs":{"a":1},"parameters":{"weight":2},"boundaries":{},"limits":{},"source":{"imageProfile":{"extent":[512,512]}}},
            "acquisition":{"steps":20,"stages":[],"learning_rate":0.01,"weight_decay":0,"gradient_clip":1,"device":"native"}});
        let mut next=old.clone();next["acquisition"]["steps"]=json!(5);assert!(check_incremental_topology(&old,&next).is_ok());
        next["architecture"]["parameters"]["weight"]=json!(3);assert!(check_incremental_topology(&old,&next).is_err());
    }
    #[test]fn sparse_course_retains_actual_role_visits_without_repeating_unrelated_roles()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let stages=json!([{"entry":"codec","weight":100},{"entry":"image-flow","weight":100},
            {"entry":"analytic-drawing","weight":100},{"entry":"native-conditioning","weight":100},{"entry":"edit-localization","weight":100}]);
        let base=json!({"acquisition":{"steps":500,"checkpoint_every":1,"stages":stages}});
        let selected=BTreeSet::from(["new-detail".to_owned(),"new-flow".to_owned()]);
        let mut next=base.clone();next["architecture"]["programs"]=json!({
            "codec":{"parameters":{"new-detail":{}}},"image-flow":{"parameters":{"new-flow":{}}},
            "analytic-drawing":{"parameters":{"existing":{}}},"native-conditioning":{"parameters":{"existing":{}}},
            "edit-localization":{"parameters":{"existing":{}}}});
        next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]=json!({});
        let receipt=sparse_specialist_course(&base,&mut next,&selected,&mut b)?;
        assert_eq!(next["acquisition"]["steps"],203);
        assert_eq!(receipt["omittedRedundantVisits"],297);
        assert_eq!(receipt["roleVisits"]["codec"],100);
        assert_eq!(receipt["roleVisits"]["image-flow"],100);
        assert_eq!(receipt["roleVisits"]["analytic-drawing"],1);
        assert_eq!(next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["stageWeights"],receipt["roleVisits"]);
        Ok(())
    }
    #[test]fn enrollment_only_rebind_preserves_every_previous_weight_and_objective(){
        let old="a".repeat(64);let new="b".repeat(64);
        let prior=json!({"baseline":old,"proposal":{"result":{"architectureProposal":{
            "architecture":{"source":{"revision":old,"namespace":"n"},"parameters":{"w":{"shape":[3,4]}},
            "programs":{"head":{"kind":"exact"}}},"acquisition":{"stages":[{"name":"old"}]}}}}});
        let mut current=json!({"baseline":new});
        assert!(retained_parent_proposal(&prior,&current).is_err());
        current["incrementalLineage"]=json!({"enrollmentSuccessor":{
            "schema":"asterion.verified-image-source-enrollment/1","actualSourceTopologyUnchanged":true,
            "checkpointTransferred":false,"parentRevision":old,"successorRevision":new}});
        let rebound=retained_parent_proposal(&prior,&current).unwrap();
        let mut expected=effective_proposal(&prior).clone();
        expected["architecture"]["source"]["revision"]=json!(new);
        assert_eq!(rebound.as_ref(),&expected);
        assert_eq!(effective_proposal(&prior)["architecture"]["source"]["revision"],old);
    }
    #[test]fn a_parent_catalog_and_retained_descriptor_clones_must_fit_together(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let wanted=BTreeSet::from(["voice/embedding".to_owned(),"music/embedding".to_owned()]);
        let voice=json!({"voice/embedding":{"pin":"voice","lineage":[1,2,3]}});
        let music=json!({"music/embedding":{"pin":"music","lineage":[4,5,6]}});
        let mut out=serde_json::Map::new();let mut selected=0;
        collect_selected_parent_descriptors(&wanted,&voice,&mut out,&mut selected,65536,&mut b).unwrap();
        let roster=1024;
        let music_live=crate::native_program::value_bytes(&music,65536,0).unwrap();
        let total=roster+selected+music_live;
        assert_eq!(parent_catalog_room(total,roster,selected,0).unwrap(),music_live);
        assert!(parent_catalog_room(total-1,roster,selected,music_live).is_err());
        let next_selected_limit=parent_catalog_room(total,roster,0,music_live).unwrap();
        assert!(collect_selected_parent_descriptors(&wanted,&music,&mut out,&mut selected,next_selected_limit,&mut b).is_err());
        assert_eq!(out.len(),1); // The next descriptor was not cloned.
    }
    #[test]fn new_topology_has_no_required_parent_and_inherited_selection_ignores_unrelated_duplicates(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut proposal=json!({"architecture":{"parameters":{"native":{"initializer":{"kind":"normal","mean":0.0,"standard_deviation":0.2}}}}});
        assert!(crate::owned_graph::inherited_parameter_keys(&proposal,&mut b).unwrap().is_empty());
        proposal["architecture"]["parameters"]["inherited"]=json!({"initializer":{"kind":"owned-parent","model":"voice","parameter":"embedding"}});
        let selected=crate::owned_graph::inherited_parameter_keys(&proposal,&mut b).unwrap();
        assert_eq!(selected,BTreeSet::from(["voice/embedding".to_owned()]));
        let mut actual=serde_json::Map::new();let mut retained=0;
        collect_selected_parent_descriptors(&selected,&json!({"unrelated/shared":{"catalog":1},"voice/embedding":{"exact":true}}),&mut actual,&mut retained,4096,&mut b).unwrap();
        collect_selected_parent_descriptors(&selected,&json!({"unrelated/shared":{"catalog":2}}),&mut actual,&mut retained,4096,&mut b).unwrap();
        assert_eq!(actual,serde_json::Map::from_iter([("voice/embedding".into(),json!({"exact":true}))]));
        assert!(collect_selected_parent_descriptors(&selected,&json!({"voice/embedding":{"substituted":true}}),&mut actual,&mut retained,4096,&mut b).is_err());
        let mut too_small=0;
        assert!(collect_selected_parent_descriptors(&selected,&json!({"voice/embedding":{"exact":true}}),&mut serde_json::Map::new(),&mut too_small,1,&mut b).is_err());
    }
    #[test]fn phase_index_plan_selects_only_bound_nexus_banks_without_unrelated_expiry(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let live=json!({"kind":"nexus-snapshot","rightsReceipt":"owner","notBefore":0,"expires":20,
            "purposes":["train_owned_candidate"]});
        let mut excluded=live.clone();excluded["expires"]=json!(4);
        let conf=json!({"corpora":{"proposal":live,"audio":live,"still":live,"native":{"kind":"native"},"off":excluded},
            "graphAcquisition":{"maximumStages":8}});
        let mut state=json!({"phase":"proposal","request":{"derivative":"E01","evidence":[{"corpus":"proposal","ordinal":0},
            {"corpus":"native","ordinal":0}]}});
        assert_eq!(nexus_index_plan(&conf,&state,5,&mut b).unwrap(),BTreeSet::from(["proposal"]));
        state["phase"]=json!("acquisition");
        state["proposal"]=json!({"result":{"architectureProposal":{"acquisition":{"stages":[
            {"corpus":"still"},{"corpus":"audio"},{"corpus":"still"},{"corpus":"native"}]}}}});
        assert_eq!(nexus_index_plan(&conf,&state,5,&mut b).unwrap(),BTreeSet::from(["audio","still"]));
        state["proposal"]["result"]["architectureProposal"]["acquisition"]["stages"][2]["corpus"]=json!("off");
        assert!(nexus_index_plan(&conf,&state,5,&mut b).is_err());
        state["proposal"]["result"]["architectureProposal"]["acquisition"]["stages"][2]["corpus"]=json!("ungranted");
        assert!(nexus_index_plan(&conf,&state,5,&mut b).is_err());
        state["phase"]=json!("fitting");state["corpora"]=json!({"still":{},"native":{},"audio":{}});
        assert_eq!(nexus_index_plan(&conf,&state,5,&mut b).unwrap(),BTreeSet::from(["audio","proposal","still"]));
        state["phase"]=json!("assembly");state["paused"]=json!(true);
        assert!(nexus_index_plan(&conf,&state,5,&mut b).unwrap().is_empty());
    }
    #[test]fn acquired_e08_auxiliary_check_cannot_hide_calibration_source_roots_or_shared_works(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let sample="aa".repeat(32);let original="bb".repeat(32);let companion="cc".repeat(32);
        let evidence=json!([{"root":sample,"groups":["main-work"],"provenance":{"nativeAcquisition":{"sources":[sample,original],"groups":["main-work"]}},
            "calibrationBindings":[{"independentReferenceVerified":true,"sourceRoots":[companion],"sourceGroups":["same-scene"]}]}]);
        let projection=e08_auxiliary_lineage(&evidence,&mut b).unwrap();
        assert_eq!(e08_auxiliary_disjoint(&projection,&BTreeSet::new(),&BTreeSet::new(),&mut b).unwrap(),1);
        assert!(e08_auxiliary_disjoint(&projection,&BTreeSet::from([companion]),&BTreeSet::new(),&mut b).is_err());
        assert!(e08_auxiliary_disjoint(&projection,&BTreeSet::new(),&BTreeSet::from([String::from("same-scene")]),&mut b).is_err());
        let mut malformed=evidence;
        malformed[0]["calibrationBindings"][0]["independentReferenceVerified"]=json!(false);
        assert!(e08_auxiliary_lineage(&malformed,&mut b).is_err());
    }
    #[test]fn acquired_creator_publication_cannot_drift_to_a_different_completed_job_or_objective(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let digest="ab".repeat(32);
        let objective=json!({"namespace":"owner","identity":"voice","constraints":{"native":true}});
        let mut acquired=json!({"phase":"complete","requestDigest":digest,"request":{"namespace":"owner","identity":"voice",
            "mode":"reconstruction","derivative":"E06","constructionObjective":objective}});
        let mut creator=json!({"request":{"acquisitionJob":"exact","identity":"voice","mode":"reconstruction",
            "derivative":"E06","objective":objective},"productionReceipt":{"acquisitionJob":"exact","requestDigest":digest}});
        assert!(exact_creator_acquisition_handoff(&acquired,&creator,"exact",&mut b).is_ok());
        acquired["request"]["constructionObjective"]["constraints"]["native"]=json!(false);
        assert!(exact_creator_acquisition_handoff(&acquired,&creator,"exact",&mut b).is_err());
        acquired["request"]["constructionObjective"]=objective;
        creator["productionReceipt"]["acquisitionJob"]=json!("other");
        assert!(exact_creator_acquisition_handoff(&acquired,&creator,"exact",&mut b).is_err());
        creator["productionReceipt"]["acquisitionJob"]=json!("exact");
        creator["productionReceipt"]["requestDigest"]=json!("cd".repeat(32));
        assert!(exact_creator_acquisition_handoff(&acquired,&creator,"exact",&mut b).is_err());
    }
    #[test]fn acquisition_lifecycle_preserves_old_checkpoints_and_distinguishes_pause_from_completion(){
        let mut state=json!({"phase":"acquisition","acquisitionCheckpoint":{"step":19},"sequence":6});
        assert_eq!(acquisition_status(&state).unwrap(),"active");
        state["paused"]=json!(true);
        assert_eq!(acquisition_status(&state).unwrap(),"paused");
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let visible=summary(&state,&mut b).unwrap();
        assert_eq!(visible["status"],"paused");
        assert_eq!(visible["phase"],"acquisition");
        assert_eq!(visible["sequence"],6);
        assert_eq!(visible["candidateReady"],false);
        assert_eq!(state["acquisitionCheckpoint"]["step"],19);
        state["phase"]=json!("complete");
        assert!(acquisition_status(&state).is_err());
        state["paused"]=json!(false);
        assert_eq!(acquisition_status(&state).unwrap(),"complete");
    }
    #[test]fn only_a_signed_complete_portable_candidate_may_survive_retiring_exact_nexus_inputs(){
        let mut state=json!({"phase":"complete","request":{"namespace":"candidate-owner","derivative":"K02"},
            "initialEvidenceBindings":["actual-occurrence"],"proposalOriginals":{"original":{"nativeIdentity":{
                "namespace":"private-source","object":"original-object","metadata":"metadata-object"}}},
            "candidate":{"portableClosure":true,"namespace":"candidate-owner","derivative":"K02","architectureAcquisition":{
                "canonicalWrite":false,"actualCompilerReceipt":{"observed":true},"initialEvidenceBindings":["actual-occurrence"]}}});
        assert!(admitted_portable_corpus_candidate(&state).is_ok());
        let exact=json!({"leaseOperation":"query","consistency":"historically_verified","namespace":"private-source","object":"original-object"});
        assert!(is_retired_nexus_query(&exact,&state));
        let mut other=exact.clone();other["object"]=json!("unrelated-operator");assert!(!is_retired_nexus_query(&other,&state));
        other=exact;other["leaseOperation"]=json!("invoke");assert!(!is_retired_nexus_query(&other,&state));
        state["phase"]=json!("assembly");assert!(admitted_portable_corpus_candidate(&state).is_err());
    }
    #[test]fn reopened_initial_binding_rejects_a_different_sample_or_original(){
        let sample="1".repeat(64);let image="2".repeat(64);
        let reference=json!({"corpus":"actual","ordinal":7,"evidenceRoots":[sample]});
        let index=json!({"indexDigest":"exact"});
        let actual=json!({"ordinal":7,"sampleDigest":sample,"indexDigest":"exact",
            "sample":{"sources":{"pixels":{"kind":"original-media","sha256":image}}}});
        let binding=json!({"corpus":"actual","ordinal":7,"sampleDigest":sample,"observedRoots":[sample,image]});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        assert!(check_reopened_corpus_binding(&reference,&binding,&index,&actual,&mut b).is_ok());
        let mut wrong=actual.clone();wrong["sample"]["sources"]["pixels"]["sha256"]=json!("3".repeat(64));
        assert!(check_reopened_corpus_binding(&reference,&binding,&index,&wrong,&mut b).is_err());
        let mut wrong=actual;wrong["ordinal"]=json!(8);
        assert!(check_reopened_corpus_binding(&reference,&binding,&index,&wrong,&mut b).is_err());
    }
    #[test]fn explicit_work_item_root_cannot_select_another_original_or_omit_paired_label(){
        let sample="1".repeat(64);let image="2".repeat(64);let label="3".repeat(64);
        let result=json!({"sampleDigest":sample,"sample":{"sources":{
            "original":{"kind":"original-media","sha256":image},"label":{"kind":"native-record","digest":label}}}});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let selection=|roots:Value|json!({"corpus":"actual","ordinal":0,"evidenceRoots":roots});
        assert!(selected_source_roots(&selection(json!([image])),&result,&mut b).is_err());
        assert!(selected_source_roots(&selection(json!([image,"4".repeat(64)])),&result,&mut b).is_err());
        assert_eq!(selected_source_roots(&selection(json!([sample])),&result,&mut b).unwrap().len(),3);
        assert_eq!(selected_source_roots(&selection(json!([image,label])),&result,&mut b).unwrap().len(),3);
        assert!(reference_roots(&selection(json!([]))).is_err());
    }
    #[test]fn both_actual_camera_roots_are_needed_for_an_enrolled_local_orientation(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&c);
        let first=Digest::domain(b"test",b"separate left camera").to_string();
        let other=Digest::domain(b"test",b"separate right camera").to_string();
        let mut evidence=json!([{"groups":["real-camera-work"],"native":{"reconstructionEvidence":{
            "schema":"asterion.native-reconstruction-evidence/1","derivative":"K06","observations":[{
                "sourceWork":"real-camera-work","sourceRoots":[first,other],
                "originalMotion":{"kind":"stereo-local-orientation","sourceRoot":first,"companionRoot":other}}]}}}]);
        let actual=actual_motion_source_roots(&evidence,&mut b).unwrap();
        assert_eq!(actual.len(),2);
        assert!(actual[&first].contains("real-camera-work")&&actual[&other].contains("real-camera-work"));
        let observed=&mut evidence[0]["native"]["reconstructionEvidence"]["observations"][0];
        observed["sourceRoots"]=json!([first]);
        assert!(actual_motion_source_roots(&evidence,&mut b).is_err());
    }

    #[test]fn complementary_orientation_cameras_keep_exact_original_authority(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&c);
        let roots=(0..6).map(|i|Digest::domain(b"test camera bank",&[i]).to_string()).collect::<Vec<_>>();
        let mut evidence=json!([{"groups":["real-camera-work"],"native":{"reconstructionEvidence":{
            "schema":"asterion.native-reconstruction-evidence/1","derivative":"K06","observations":[{
                "sourceWork":"real-camera-work","sourceRoots":roots,"originalMotion":{
                    "kind":"stereo-local-orientation","sourceRoot":roots[0],"companionRoot":roots[1],
                    "stereoViews":[{"root":roots[0],"videoRoot":roots[3]},
                        {"root":roots[1],"videoRoot":roots[4]},{"root":roots[2],"videoRoot":roots[5]}]}}]}}}]);
        let actual=actual_motion_source_roots(&evidence,&mut b).unwrap();
        assert_eq!(actual.len(),6);
        assert!(roots.iter().all(|root|actual[root].contains("real-camera-work")));
        let observed=&mut evidence[0]["native"]["reconstructionEvidence"]["observations"][0];
        observed["sourceRoots"].as_array_mut().unwrap().remove(2);
        assert!(actual_motion_source_roots(&evidence,&mut b).unwrap_err().to_string().contains("cannot add a new evidence root"));
    }

    #[test]fn prepared_motion_may_select_a_resource_but_cannot_invent_its_work_or_root(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&c);
        let root=Digest::domain(b"motion-fixture",b"actual-video").to_string();
        let mut evidence=json!([{"root":"prepared-row","groups":["actual-capture-work"],
            "native":{"reconstructionEvidence":{"schema":"asterion.native-reconstruction-evidence/1","derivative":"K06",
                "observations":[{"sourceWork":"actual-capture-work","sourceRoots":[root],
                    "originalMotion":{"kind":"video-region","sourceRoot":root}}]}}}]);
        let picked=actual_motion_source_roots(&evidence,&mut b).unwrap();
        assert_eq!(picked.get(&root).unwrap(),&BTreeSet::from(["actual-capture-work".to_owned()]));
        evidence[0]["native"]["reconstructionEvidence"]["observations"][0]["sourceWork"]=json!("fabricated-other-capture");
        assert!(actual_motion_source_roots(&evidence,&mut b).is_err());
    }
    #[test]fn selected_character_metric_inputs_never_overlap_ordinary_acquisition_evidence(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let metric=json!({"corpus":"registered-captures","ordinal":0,"use":"character-metric"});
        assert_eq!(is_character_metric_reference(&metric,"K01").unwrap(),true);
        assert!(is_character_metric_reference(&metric,"E03").is_err());
        let isolated=json!({"groups":["test-camera-cohort"],"evidence":["same-original-depth"]});
        for (groups,roots) in [(json!(["alias-group"]),json!(["same-original-depth"])),
                              (json!(["test-camera-cohort"]),json!(["second-image-from-cohort"]))]{
            assert!(exclude_character_metric_overlap(&groups,&roots,&isolated,&mut b).is_err());
        }
        assert!(exclude_character_metric_overlap(&json!(["other-photos"]),&json!(["independent-training-original"]),&isolated,&mut b).is_ok());
    }
    #[test]fn next_native_corpus_window_follows_the_exact_weighted_continuation(){
        let recipe=json!({"steps":9,"stepsPerCheckpoint":4,"stages":[{"name":"a","weight":2},{"name":"b","weight":1}]});
        let counts=BTreeMap::from([("a".into(),3),("b".into(),2)]);
        assert_eq!(expected_window(&recipe,&Value::Null,&counts).unwrap(),vec![("a".into(),0),("a".into(),1),("a".into(),2),("b".into(),0)]);
        let checkpoint=json!({"step":4,"cursors":{"a":3,"b":1}});
        assert_eq!(expected_window(&recipe,&checkpoint,&counts).unwrap(),vec![("a".into(),0),("a".into(),1),("a".into(),2),("b".into(),1)]);
    }
    #[test]fn source_capability_refresh_preserves_the_original_native_content_pin(){
        let owner=NamespaceId::mint().unwrap();let object=SemanticId::mint(owner).unwrap();let revision=Digest::domain(b"fixture",b"revision").to_string();
        let resource=json!({"namespace":owner.to_string(),"revision":revision,"object":object.to_string()});
        let key=format!("{}@{}/{}",owner,revision,object);let mut configuration=json!({"resourceCapabilities":{}});
        let mut wider=resource.clone();wider["path"]=json!("/ambient/source");configuration["resourceCapabilities"][&key]=wider;
        assert!(scoped(&resource,&configuration).is_err());
    }
    #[test]fn ordinary_provider_memberships_preserve_actual_independent_work_groups(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let row=json!({"groups":["construction-row"],"sources":{"frame":{"kind":"original-media","sha256":"ab".repeat(32),
            "groups":["original-work"],"pin":{"sourceGroups":[{"collectionId":"artwork","kind":"provider","sourceIdentity":"actual-image"}],
            "groups":["verified-session"],"provenance":{"sourceWork":"exact-source-work"}}}}});
        let actual=construction_groups(&row,&json!(["artwork"]),&mut b).unwrap();
        assert!(actual.as_array().unwrap().contains(&json!("verified-session")));
        assert!(actual.as_array().unwrap().contains(&json!("exact-source-work")));
        assert!(!actual.as_array().unwrap().contains(&json!("artwork")));
        assert!(construction_groups(&row,&json!(["verified-session"]),&mut b).is_err());
        let mut malformed=row;malformed["sources"]["frame"]["pin"]["sourceGroups"][0]["sourceIdentity"]=json!("");
        assert!(construction_groups(&malformed,&json!([]),&mut b).is_err());
    }
    #[test]fn paired_construction_cannot_relabel_hidden_original_independent_groups(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let row=json!({"groups":["construction-row"],"sources":{
            "registered-rgbd":{"groups":["camera-group"],"provenance":{"source_group":"capture-group"},
                "pin":{"sourceGroups":["source-frame-group"],"provenance":{"sourceWork":"rgbd-original-work"}}},
            "native-pose":{"groups":["independent-pose-group"],"provenance":{"work_group":"trajectory-work"}}}});
        let groups=construction_groups(&row,&json!([]),&mut b).unwrap();
        assert_eq!(groups,json!(["construction-row","independent-pose-group","trajectory-work","camera-group",
            "source-frame-group","capture-group","rgbd-original-work"]));
        for group in ["source-frame-group","rgbd-original-work","trajectory-work"]{
            assert!(construction_groups(&row,&json!([group]),&mut b).unwrap_err().to_string().contains("protected original"));
        }
    }

    #[test]fn exact_acquisition_original_cannot_reenter_under_different_groups(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let original="ab".repeat(32);
        let withheld=format!("native-measurement-root:{original}");
        let row=json!({"groups":["training-row"],"sources":{"frame":{"kind":"original-media",
            "sha256":original,"groups":["renamed-source"]}}});
        assert!(construction_groups(&row,&json!([]),&mut b).unwrap().as_array().unwrap().contains(&json!(withheld)));
        assert!(construction_groups(&row,&json!([withheld]),&mut b).is_err());
    }

    #[test]fn observed_input_selection_rejects_retargeting_an_original_ordinal(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let captured=json!({"depth":{"kind":"original-media","sha256":"rgbd-source"},
            "pose":{"kind":"native-record","digest":"pose-evidence"},
            "untrusted":{"kind":"other","digest":"unsupported-root"}});
        let sources=captured.as_object().unwrap();
        let sample=json!("sample-revision");
        assert!(match_original_selection(Some(&json!(["rgbd-source","pose-evidence","sample-revision"])),&sample,sources,&mut b).is_ok());
        for selection in [json!(["wrong-source"]),json!(["unsupported-root"]),json!(["pose-evidence","pose-evidence"]),json!([])]{
            assert!(match_original_selection(Some(&selection),&sample,sources,&mut b).is_err());
        }
    }

    #[test]fn repeated_signed_calibration_keeps_one_original_and_separate_independent_occurrences(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let object=json!({"namespace":"owner","revision":"exact","object":"camera"});
        let record=json!({"id":"camera","payload":{"calibration":[[1,0,0],[0,1,0],[0,0,1]]}});
        let rights=json!({"purpose":"train_owned_candidate","grant":"fixed"});
        let first=json!({"groups":["capture-a"],"sources":{"frame-registration":{"kind":"native-record","digest":"same-record",
            "groups":["original-camera"],"provenance":{"work_group":"left-registered-capture"}}}});
        let second=json!({"groups":["capture-b"],"sources":{"frame-registration":{"kind":"native-record","digest":"same-record",
            "groups":["original-camera"],"provenance":{"work_group":"right-registered-capture"}}}});
        for row in [&first,&second]{assert!(construction_groups(row,&json!([]),&mut b).is_ok());}
        assert!(construction_groups(&second,&json!(["right-registered-capture"]),&mut b).is_err());
        let a=&first["sources"]["frame-registration"];let d=&second["sources"]["frame-registration"];
        let invariant=metric_native_original(&object,&a["digest"],&record,&rights);
        assert_eq!(invariant,metric_native_original(&object,&d["digest"],&record,&rights));
        assert_ne!(metric_native_occurrence(a,&object),metric_native_occurrence(d,&object));
        assert_ne!(invariant,metric_native_original(&object,&d["digest"],&record,&json!({"grant":"other"})));
        assert_ne!(invariant,metric_native_original(&object,&json!("changed-record"),&record,&rights));
    }

    #[test]fn repeated_signed_calibrated_media_keeps_the_byte_port_and_distinct_occurrences(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let handle=json!({"namespace":"owner","revision":"exact","object":"depth"});
        let descriptor=json!({"bytes":3,"size":3,"chunks":[{"chunk":"depth-chunk","bytes":3}],"sha256":"depth-bytes","mime":"image/png"});
        let rights=json!({"purpose":"train_owned_candidate","grant":"fixed"});
        let one=json!({"canonicalAssetId":"depth-reference","mime":"image/png","bytes":3,"sha256":"depth-bytes",
            "groups":["original-depth"],"provenance":{"work_group":"left-registered-capture"},"memoryRights":{"grant":"remember-exact"}});
        let mut two=one.clone();
        two["provenance"]["work_group"]=json!("right-registered-capture");
        let (asset,port)=metric_media_original(&one,&handle,&descriptor,&rights,"depth");
        let (same,other_port)=metric_media_original(&two,&handle,&descriptor,&rights,"depth");
        assert!(check_reused_original(Some(&asset),&same,&mut b).unwrap());
        assert_eq!(port,other_port);
        assert_ne!(metric_media_occurrence(&one,&handle),metric_media_occurrence(&two,&handle));
        for change in ["rights","bytes","canonical","memory"]{
            let(mut src,mut desc,mut grant)=(two.clone(),descriptor.clone(),rights.clone());
            match change{
                "rights"=>grant["grant"]=json!("different"),
                "bytes"=>desc["chunks"][0]["chunk"]=json!("different"),
                "canonical"=>src["canonicalAssetId"]=json!("different"),
                _=>src["memoryRights"]["grant"]=json!("different"),
            }
            let (changed,_)=metric_media_original(&src,&handle,&desc,&grant,"depth");
            assert!(check_reused_original(Some(&asset),&changed,&mut b).is_err());
        }
    }

    #[test]fn shared_corpus_only_ports_original_k01_sources_from_the_target_canonical_roster(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let depth=json!({"namespace":"owner","revision":"exact-depth","object":"depth"});
        let witness=json!({"namespace":"owner","revision":"exact-registered-view","object":"camera"});
        let profile=json!({"payload":{"data":{"characterMetricOriginalInputs":{"CH000047":[
            {"handle":depth,"sha256":"original-depth-bytes"},{"handle":witness,"sha256":null}]}}}});
        assert!(character_metric_port_admitted(&profile,Some("CH000047"),&depth,&json!("original-depth-bytes"),Some("application/json"),&mut b).unwrap());
        assert!(character_metric_port_admitted(&profile,Some("CH000047"),&witness,&json!("original-native-record"),None,&mut b).unwrap());
        assert!(!character_metric_port_admitted(&profile,None,&depth,&json!("original-depth-bytes"),Some("application/json"),&mut b).unwrap());
        assert!(!character_metric_port_admitted(&profile,Some("CH000048"),&depth,&json!("original-depth-bytes"),Some("application/json"),&mut b).unwrap());
        assert!(!character_metric_port_admitted(&profile,Some("CH000047"),&depth,&json!("changed-depth-bytes"),Some("application/json"),&mut b).unwrap());
        assert!(!character_metric_port_admitted(&profile,Some("CH000047"),&witness,&json!("original-native-record"),Some("image/png"),&mut b).unwrap());
    }

}

#[cfg(test)]
mod corpus_right_tests {
    use super::*;
    #[test]
    fn construction_right_is_checked_at_each_observed_time() {
        let mut grant=json!({"rightsReceipt":"owner-right","purposes":["train_owned_candidate"],"notBefore":10,"expires":20});
        assert!(require_corpus_construction_right(&grant,9).is_err());
        assert!(require_corpus_construction_right(&grant,10).is_ok());
        assert!(require_corpus_construction_right(&grant,19).is_ok());
        assert!(require_corpus_construction_right(&grant,20).is_err());
        grant["purposes"]=json!(["library_read"]);
        assert!(require_corpus_construction_right(&grant,15).is_err());
    }
}
