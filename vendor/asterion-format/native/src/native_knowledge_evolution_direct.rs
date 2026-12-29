//! An independently owned Knowledge file can reconcile new typed evidence
//! or corrections without invoking an E09 producer. The file's *own*
//! signed edit declarations, reconstruction operations and validators are
//! the authority, not a host-selected arbitrary pointer or a copied model.
use super::*;
use std::collections::{BTreeMap,BTreeSet};

fn domain(profile:Profile)->Result<&'static str>{
    match profile{
        Profile::Knowledge(1)=>Ok("character"),Profile::Knowledge(2)=>Ok("methodology"),
        Profile::Knowledge(3)=>Ok("theme"),Profile::Knowledge(4)=>Ok("style"),
        Profile::Knowledge(5)=>Ok("artist"),Profile::Knowledge(6)=>Ok("motion"),
        _=>Err("E_SCOPE: K01–K06 direct Knowledge evolution".into())
    }
}
fn strings(value:&Value)->Result<BTreeSet<String>>{
    if value.is_null(){return Ok(BTreeSet::new())}
    value.as_array().ok_or("E_TYPE: owned evolution declaration")?.iter()
        .map(|v|v.as_str().filter(|s|!s.is_empty()).map(str::to_owned).ok_or_else(||"E_TYPE: owned evolution declaration".into())).collect()
}
fn field_pointer(field:&Value,domain:&str)->Result<String>{
    let pointer=operative::field(field,"pointer")?;
    if !pointer.starts_with('/')||pointer=="/"||pointer.split('/').nth(1).is_some_and(|p|
        matches!(p,"editableFields"|"nativeReconciliation"|"nativeBindings"|"evolutionOperations"|"constructionIdentityMap"|"canonicalIdentity")){
        return Err("E_SCOPE: independently owned editable domain field required".into());
    }
    // A K01 identity is stable across revisions; changing the canonical
    // form is a separate identity operation, not a learning correction.
    if domain=="character"&&(pointer=="/identity"||pointer=="/identity/canonicalForm"){return Err("E_IDENTITY: Character identity cannot be replaced by evolution".into());}
    Ok(pointer.into())
}
fn signed_edit_catalog(session:&NativeSession,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(export)=session.source.reader.manifest().manifest.exports.get("asterion.request.resolve")else{return Ok(None)};
    let cancel=b.cancellation();let memory=b.limits.memory_bytes/4;
    let store=session.source.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
    let descriptor=store.get(export.closure)?;
    if descriptor.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: owned resolver closure".into());}
    let closure=neutral::closure::Closure::from_bytes(&descriptor.bytes)?;
    let mut found=None;
    for root in closure.roots.iter().filter(|root|root.target.kind==ChunkKind::OBJECT){
        let chunk=store.get(root.target.digest)?;
        root.target.verify(&chunk)?;
        let value=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory)?)?)?;
        if value["type"]=="owned:request-catalog"{
            if found.is_some(){return Err("E_INTEGRITY: ambiguous file-owned request catalog".into());}
            found=Some(value["payload"].clone());
        }
    }
    Ok(found)
}
/// Compare effective version views from the actual before/after owner
/// records. A shared change propagates through the existing independent
/// inheritance engine, respecting local refinements, overrides and
/// relationships. This is informational evidence, not an extra edit rule.
fn theme_version_impact(pin:&Value,before:&Value,after:&Value,b:&mut Budget<'_>)->Result<Value>{
    fn versions(value:&Value)->Result<BTreeSet<String>>{
        if let Some(rows)=value["versions"].as_object(){return Ok(rows.keys().cloned().collect());}
        value["versions"].as_array().ok_or("E_TYPE: Theme version roster")?.iter()
            .map(|r|Ok(operative::field(r,"id")?.to_owned())).collect()
    }
    let old=versions(before)?;let new=versions(after)?;
    let mut affected=Vec::new();let mut unchanged=Vec::new();let mut rows=Vec::new();
    for id in old.union(&new){
        b.branch()?;
        if !old.contains(id)||!new.contains(id){affected.push(id.clone());rows.push(json!({"version":id,"change":if new.contains(id){"added"}else{"removed"}}));continue;}
        let resolved=crate::derivatives::resolve_theme_data_bounded(pin,before,id,b)?;
        let held=crate::native_program::value_bytes(&resolved,b.limits.memory_bytes,0)?;
        let remaining=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: before/after Theme impact")?;
        let candidate=b.with_memory_cap(remaining,|b|crate::derivatives::resolve_theme_data_bounded(pin,after,id,b))?;
        let size=crate::native_program::value_bytes(&candidate,b.limits.memory_bytes,0)?;
        b.charge(held.checked_add(size).ok_or("E_LIMIT: Theme impact comparison")?.div_ceil(16),0)?;
        if resolved==candidate{unchanged.push(id.clone());continue;}
        affected.push(id.clone());
        let sections=["identity","rules","origins","order","content","objects","systems","relations","composition","nativeRepresentations","conflicts","requiredVerification","completeVersion"]
            .into_iter().filter(|section|resolved[*section]!=candidate[*section]).collect::<Vec<_>>();
        rows.push(json!({"version":id,"title":candidate["identity"]["title"],"changedSections":sections,
            "previousState":resolved["state"],"currentState":candidate["state"],
            "unresolvedConflicts":candidate["conflicts"].as_array().map(Vec::len).unwrap_or(0)}));
    }
    Ok(json!({"state":"computed","affectedVersions":affected,"unaffectedVersions":unchanged,"versions":rows,"qualityAccepted":false}))
}
fn theme_impact_optional(pin:&Value,old:&Value,new:&Value,snapshot:&Value,staged:&Value,b:&mut Budget<'_>)->Value{
    let result=(||->Result<Value>{
        let held=crate::native_program::value_bytes(snapshot,b.limits.memory_bytes,0)?.checked_add(
            crate::native_program::value_bytes(staged,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: retained Theme reconciliation")?;
        let available=b.limits.memory_bytes.checked_sub(held).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: retained Theme reconciliation and impact")?;
        b.with_memory_cap(available,|b|theme_version_impact(pin,old,new,b))
    })();
    result.unwrap_or_else(|e|json!({"state":"not-evaluated","reason":e.to_string(),"qualityAccepted":false}))
}
/// Qualify only changed, explicitly owner-enrolled physical references. Use
/// the same native transport admission and real camera ray used in production,
/// with a tiny independent validation observation, not a production render.
/// No authored scene is copied into an un-enrolled edition and no result is
/// treated as an artistic/physical calibration acceptance.
fn validate_physical_edits(before:&Value,after:&Value,b:&mut Budget<'_>)->Result<()> {
    let Some(versions)=before["versions"].as_object()else{return Ok(())};
    for (id,old) in versions {
        if old["physicalSceneEditing"]!="authored-physical-reference/1" {continue;}
        let next=&after["versions"][id];
        if old["physicalScene"]==next["physicalScene"] {continue;}
        b.branch()?;
        let physical=&next["physicalScene"];
        if next["physicalSceneEditing"]!=old["physicalSceneEditing"]||physical["schema"]!="asterion.theme-radiometric-scene/1"||
            physical["display"]["encoding"]!="sRGB"||!matches!(physical["display"]["toneMapping"].as_str(),Some("linear"|"reinhard"))||
            !physical["display"]["exposure"].as_f64().is_some_and(|x|x.is_finite()&&x>0.)||
            physical["transport"]!=old["physicalScene"]["transport"]||physical["scene"]["triangles"]!=old["physicalScene"]["scene"]["triangles"] {
            return Err("E_INTEGRITY: exact authored physical reference and unchanged optical calibration/geometry".into());
        }
        let size=crate::native_program::value_bytes(physical,b.limits.memory_bytes,0)?;
        let workspace=b.limits.memory_bytes.checked_sub(size.checked_mul(2).ok_or("E_LIMIT: physical reference edit")?).filter(|n|*n>0)
            .ok_or("E_RESOURCE_EXHAUSTED: exact physical source edit validation")?;
        let mut policy=physical["transport"].clone();
        let map=policy.as_object_mut().ok_or("E_TYPE: authored physical transport policy")?;
        // The small validation observation is never published as source or
        // changes the signed authored sampling/precision policy.
        for field in ["checkpointInput","maximumSamplesPerStage","rasterWindowInput","adaptive"] {map.remove(field);}
        map.insert("sceneInput".into(),json!("scene"));map.insert("cameraInput".into(),json!("camera"));map.insert("extentInput".into(),json!("extent"));
        map.insert("samplesPerPixel".into(),json!(2));
        let inputs=json!({"scene":physical["scene"],"camera":physical["camera"],"extent":[1,1],"seed":vec![0u8;32]});
        let mut numeric=crate::owned_inference::Budget::new(workspace,b.limits.work.saturating_sub(b.work));
        let observation=crate::owned_transport::execute(&policy,&inputs,&mut numeric,b.cancellation());
        b.record_observed(numeric.work,0,false)?;
        let observation=observation?;
        if observation["transport"]["samplingComplete"]!=true||observation["sampleCounts"]["values"]!=json!([2]) {
            return Err("E_INCOMPLETE: actual physical reference edit validation observation".into());
        }
    }
    Ok(())
}
impl NativeSession{
    pub(super) fn evolve_knowledge_direct(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let expected=self.source.revision().to_owned();
        let namespace=self.source.namespace().to_owned();
        let domain=domain(self.source.reader.manifest().manifest.profile.ok_or("E_TYPE: Knowledge profile")?)?;
        let grant=self.task_runtime.as_ref().and_then(|v|v.get("knowledgeDirectEvolution")).ok_or("E_PERMISSION: direct owner Knowledge evolution")?;
        if q["expected"]!=expected||grant["namespace"]!=namespace||grant["request"]!=q["request"]||
            self.source.reader.authority()!=AuthorityState::Authorized||self.output_only{return Err("E_SCOPE: exact signed owner Knowledge opening".into());}
        let request=&q["request"];
        if request["operation"]!="describe"&&(!self.edit||self.signing.is_none()){return Err("E_AUTHORITY: local Knowledge signing capability required".into());}
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Knowledge profile")?.object.to_string();
        let row=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: owned Knowledge data")?;
        let knowledge=&row["payload"]["data"][domain];
        let fields=knowledge["editableFields"].as_object();
        let catalog=signed_edit_catalog(self,b)?;
        let has_reconciliation=self.source.reader.manifest().manifest.exports.contains_key("knowledge.reconcile")&&catalog.is_some();
        if request["operation"]=="describe"{
            let mut choices=serde_json::Map::new();
            if has_reconciliation{
                for (id,field) in fields.into_iter().flatten(){
                    b.branch()?;
                    if field["authority"]!=namespace{continue;}
                    let Ok(pointer)=field_pointer(field,domain)else{continue};
                    let signed=&catalog.as_ref().unwrap()["editable_fields"][id];
                    if signed["id"]!=profile||signed["pointer"]!=format!("/payload/data/{domain}{pointer}")||signed["schema"]!=field["schema"]{continue;}
                    if !strings(&field["effects"])?.is_subset(&BTreeSet::from(["candidate.write".into()])){continue;}
                    if let Some(value)=knowledge.pointer(&pointer){
                        let mut measurement=field["measurementLearning"].clone();
                        if measurement["productionWitness"]["schema"]==crate::knowledge_methodology_alternatives::SCHEMA&&
                            crate::knowledge_methodology_alternatives::validate_enrollment(knowledge,&row["payload"]["data"]["authoredProcedureIntent"],&measurement["productionWitness"]).is_err()||
                            measurement["productionWitness"]["schema"]==crate::knowledge_causal_retake_trials::SCHEMA&&
                            crate::knowledge_causal_retake_trials::validate_enrollment(knowledge,&measurement["productionWitness"]).is_err(){
                            // An invalid optional trial cannot become a
                            // production control or disable ordinary editing.
                            measurement=Value::Null;
                        }
                        choices.insert(id.clone(),json!({"label":field["label"].as_str().unwrap_or(id),"schema":field["schema"],"value":value,
                            "pointer":pointer,"unit":field["unit"],"effects":field["effects"],"measurementLearning":measurement}));
                    }
                }
            }
            return Ok(json!({"namespace":namespace,"revision":expected,"state":if has_reconciliation{"owned-reconciliation"}else{"native-update-law-missing"},
                "fields":choices,"evolutionOperations":knowledge["evolutionOperations"],"requiresE09":false}));
        }
        if grant["write"]!=true||!has_reconciliation{return Err("E_UNAVAILABLE: this edition does not own its signed native update law".into());}
        // Learned file-owned operations can produce a bounded list of
        // changes from actual new observations. The operation must be
        // explicitly enrolled by the Knowledge authority; an arbitrary
        // callable operation or host-proposed rule cannot become learning.
        let (changes,observed)=if request["operation"]=="learn"{
            let name=operative::field(request,"law")?;
            let declaration=knowledge["evolutionOperations"].get(name).ok_or("E_UNAVAILABLE: no file-owned observation update law")?;
            let operation=operative::field(declaration,"operation")?;
            if !self.source.reader.manifest().manifest.exports.contains_key(operation){
                return Err("E_UNAVAILABLE: declared file-owned learning operation is absent".into());
            }
            let input=request.get("observations").ok_or("E_EVIDENCE: actual new observation input")?;
            if name=="measured-domain"&&(input["knowledgeNamespace"]!=namespace||input["knowledgeRevision"]!=expected){
                return Err("E_STALE: measured batch must bind the exact current Knowledge revision".into());
            }
            if input["schema"]=="asterion.k05-independent-recording-dynamics/1"{
                let prior=&row["payload"]["data"]["artistReferenceDynamics"];
                let source=&row["payload"]["data"]["referenceCustody"];
                if domain!="artist"||name!="measured-domain"||input["priorControl"]!=*prior||
                    !source.is_array()||input["recordings"].as_array().is_none_or(|records|records.iter().any(|record|
                        source.as_array().unwrap().iter().any(|old|old["source"]==record["sha256"]))){
                    return Err("E_STALE: ordinary artist study preserves exact retained reference controls".into())
                }
            }
            if input["schema"]=="asterion.k02-independent-transfer-trials/1"{
                let export=self.source.reader.manifest().manifest.exports.get("visual.apply").ok_or("E_SCOPE: actual retained Methodology transfer")?;
                let condition=self.source.reader.manifest().manifest.exports.get("visual.condition").ok_or("E_SCOPE: actual retained Methodology condition")?;
                if domain!="methodology"||name!="measured-domain"||input["trialModel"]!=export.closure.to_string()||input["conditionModel"]!=condition.closure.to_string(){
                    return Err("E_STALE: independent Methodology trials must use the exact signed transfer closure".into());
                }
            }
            if input["schema"]==crate::knowledge_causal_retake_trials::SCHEMA{
                if domain!="methodology"||name!="measured-domain"||declaration["observationRole"]!="retained-production-receipt"||
                    !declaration["sourceProfiles"].as_array().is_some_and(|rows|rows.iter().any(|r|r=="E07")){
                    return Err("E_SCOPE: independently enrolled causal retake is not declared by this Knowledge".into());
                }
                let field=operative::field(input,"field")?;
                let policy=&knowledge["editableFields"][field]["measurementLearning"]["productionWitness"];
                crate::knowledge_causal_retake_trials::validate_enrollment(knowledge,policy)?;
            }
            if input["schema"]==crate::knowledge_methodology_alternatives::SCHEMA{
                if domain!="methodology"||name!="measured-domain"||declaration["observationRole"]!="retained-production-receipt"||
                    !declaration["sourceProfiles"].as_array().is_some_and(|rows|rows.iter().any(|r|r==&input["receiver"]["profile"])){
                    return Err("E_SCOPE: independently enrolled procedure trial source is not declared by this Knowledge".into());
                }
                let field=operative::field(input,"field")?;
                let policy=&knowledge["editableFields"][field]["measurementLearning"]["productionWitness"];
                crate::knowledge_methodology_alternatives::validate_enrollment(knowledge,&row["payload"]["data"]["authoredProcedureIntent"],policy)?;
            }
            if input["schema"]=="asterion.k03-independent-light-calibration/1"{
                let export=self.source.reader.manifest().manifest.exports.get("theme.construct").ok_or("E_SCOPE: actual retained Theme construction")?;
                if domain!="theme"||name!="measured-domain"||input["constructionClosure"]!=export.closure.to_string(){
                    return Err("E_STALE: independent Theme calibration requires the exact signed construction closure".into());
                }
            }
            if input["schema"]=="nexus.knowledge-production-observation/1"{
                let producer=operative::field(input,"sourceProfile")?;
                if !declaration["sourceProfiles"].as_array().is_some_and(|rows|rows.iter().any(|r|r==producer))||
                    declaration["observationRole"]!="retained-production-receipt"||
                    (input["knowledgeRevision"]!=expected&&declaration["acceptsHistoricalEvidence"]!=true){
                    return Err("E_SCOPE: file-owned evolution law does not declare this observation source".into());
                }
            }
            let evidence=strings(&request["evidence"])?;
            if evidence.is_empty(){return Err("E_EVIDENCE: exact observation references required".into());}
            let reply=self.invoke_metered(&json!({"operation":operation,"inputs":{"observations":input,"evidence":evidence}}),b,cancel.clone())?;
            if reply["namespace"]!=namespace||reply["revision"]!=expected||reply["result"]["receiverModified"]!=false||
                strings(&reply["result"]["observedEvidence"])?!=strings(&request["evidence"])?{
                return Err("E_EVIDENCE: file-owned learning result is not bound to current observations".into());
            }
            (reply["result"]["changes"].clone(),reply["result"].clone())
        }else if matches!(request["operation"].as_str(),Some("preview"|"apply")){
            (request["changes"].clone(),Value::Null)
        }else{return Err("E_SCOPE: direct Knowledge evolution operation".into());};
        if request["operation"]=="learn"&&changes.as_array().is_some_and(Vec::is_empty){
            return Ok(json!({"namespace":namespace,"revision":expected,"state":"no-change","published":false}));
        }
        let changes=changes.as_array().filter(|r|!r.is_empty()&&r.len()<=64).ok_or("E_TYPE: bounded owned Knowledge changes")?;
        let catalog=catalog.as_ref().ok_or("E_UNAVAILABLE: actual file-owned edit catalog")?;
        let protected:BTreeMap<String,String>=serde_json::from_value(catalog.get("protected").cloned().unwrap_or_else(||json!({})))?;
        let permitted=strings(&catalog["permitted_effects"])?;
        let lease=self.lease();
        let mut targets=Vec::new();let mut reconciliation=BTreeSet::from(["knowledge.reconcile".into()]);
        let mut effects=BTreeSet::new();let mut preconditions=Vec::new();
        let owner_evidence=format!("owner-knowledge-correction:{}",operative::digest("knowledge-direct-evolution/1",request)?);
        for change in changes{
            b.branch()?;
            let id=operative::field(change,"field")?;
            let field=fields.and_then(|rows|rows.get(id)).ok_or("E_SCOPE: no owner-declared editable field")?;
            if field["authority"]!=namespace{return Err("E_AUTHORITY: direct evolution field belongs to another file".into());}
            let policy_schema=&field["measurementLearning"]["productionWitness"]["schema"];
            if (policy_schema==crate::knowledge_methodology_alternatives::SCHEMA||policy_schema==crate::knowledge_causal_retake_trials::SCHEMA)&&
                !(request["operation"]=="learn"&&request["observations"]["schema"]==*policy_schema){
                return Err("E_EVIDENCE: this owner-enrolled procedure setting evolves only through actual matched independent trials".into());
            }
            let pointer=field_pointer(field,domain)?;
            let absolute=format!("/payload/data/{domain}{pointer}");
            let signed=&catalog["editable_fields"][id];
            if signed["id"]!=profile||signed["pointer"]!=absolute||signed["schema"]!=field["schema"]||
                signed["authority"]!=namespace||signed["effects"]!=field["effects"]||signed["reconciliation"]!=field["reconciliation"]{
                return Err("E_SCOPE: edit differs from retained signed request catalog".into());
            }
            lease.select(&profile,&absolute)?;
            let previous=knowledge.pointer(&pointer).ok_or("E_REFERENT: exact owned field")?;
            if change["expected"]!=*previous{return Err("E_CONFLICT: owned field changed since observation".into());}
            let replacement=change.get("replacement").ok_or("E_TYPE: actual replacement")?;
            if !crate::owned_decode::valid(replacement,&field["schema"]){return Err("E_TYPE: replacement violates the file's actual native field schema".into());}
            if field.get("unit_conversion").is_some(){return Err("E_SCOPE: direct change must use the existing native unit-aware mechanism".into());}
            let declared_effects=strings(&field["effects"])?;
            if !declared_effects.is_subset(&permitted)||!declared_effects.is_subset(&lease.effects){return Err("E_PERMISSION: file-owned update exceeds local revision authority".into());}
            effects.extend(declared_effects);
            reconciliation.extend(strings(&field["reconciliation"])?);
            if let Some(rows)=field["preconditions"].as_array(){preconditions.extend(rows.iter().cloned());}
            let mut evidence=strings(&field["evidence"])?;
            evidence.insert(owner_evidence.clone());evidence.extend(strings(&request["evidence"])?);
            targets.push(operative::conversation::Change{kind:"objects".into(),id:profile.clone(),
                pointer:format!("/payload/data/{domain}{pointer}"),expected:previous.clone(),replacement:replacement.clone(),
                authority:namespace.clone(),evidence});
        }
        let patch=operative::conversation::Patch{namespace:namespace.clone(),expected_revision:expected.clone(),targets,
            preconditions,protected,reconciliation,effects,retention:"local".into(),
            interpreted_intent:"Evolve the selected independent Knowledge using its own native reconstruction law".into()};
        let snapshot=self.patch_snapshot(&patch,b)?;
        let artist_recording_measurement=domain=="artist"&&request["operation"]=="learn"&&request["law"]=="measured-domain"&&
            request["observations"]["schema"]=="asterion.k05-independent-recording-dynamics/1";
        let staged=operative::conversation::stage_patch(&snapshot,&patch,&NativeEditAuthority{session:self,cancel:cancel.clone(),artist_recording_measurement},b)?;
        let id=operative::field(&staged,"patchId")?.to_owned();
        let impact_pin=json!({"namespace":namespace,"revision":expected});
        let staged_objects=&staged["snapshot"]["objects"];
        let staged_row=staged_objects.get(&profile).or_else(||staged_objects.as_array().and_then(|rows|rows.iter().find(|row|row["id"]==profile)));
        let next_theme=staged_row.map(|row|&row["payload"]["data"]["theme"]).unwrap_or(&Value::Null);
        if domain=="theme"&&knowledge["versions"].as_object().is_some_and(|rows|rows.iter().any(|(id,old)|
            old["physicalSceneEditing"]=="authored-physical-reference/1"&&old["physicalScene"]!=next_theme["versions"][id]["physicalScene"])){
            let retained=crate::native_program::value_bytes(&snapshot,b.limits.memory_bytes,0)?.checked_add(
                crate::native_program::value_bytes(&staged,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: retained physical reference edit snapshots")?;
            let available=b.limits.memory_bytes.checked_sub(retained).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: retained physical reference edit snapshots")?;
            b.with_memory_cap(available,|b|validate_physical_edits(knowledge,next_theme,b))?;
        }
        if request["operation"]=="preview"{
            let mut result=json!({"namespace":namespace,"revision":expected,"state":"reconciled-preview","patchId":id,"changes":changes,
                "published":false,"qualityAccepted":false});
            if domain=="theme"{result["themeImpact"]=theme_impact_optional(&impact_pin,knowledge,next_theme,&snapshot,&staged,b);}
            return Ok(result);
        }
        let mut result=self.publish(&staged["snapshot"],&expected,b)?;
        result["patchId"]=json!(id);result["independentKnowledgeEvolution"]=json!(true);
        result["qualityAccepted"]=json!(false);result["learnedFromOwnedObservation"]=json!(!observed.is_null());
        // Never fail a committed edit merely because the optional comparison
        // exceeds the remaining phone workspace or time grant.
        if domain=="theme"{result["themeImpact"]=theme_impact_optional(&impact_pin,knowledge,next_theme,&snapshot,&staged,b);}
        Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn altered_authored_optics_are_checked_without_production_render()->Result<()>{
    let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.05],"media":[],"pointLights":[],
        "materials":[{"kind":"diffuse","roughness":0.0,"refractiveIndex":[1.0],"interiorMedium":null,"albedo":[0.0],"extinctionCoefficient":[0.0],"emissionRadiance":[0.5],"twoSidedEmission":true}],
        "triangles":[{"vertices":[[-1.0,-1.0,-2.0],[1.0,-1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0},{"vertices":[[1.0,-1.0,-2.0],[1.0,1.0,-2.0],[-1.0,1.0,-2.0]],"material":0,"object":0}]});
    let camera=json!({"lengthUnit":"m","projection":"thin-lens","position":[0.,0.,0.],"target":[0.,0.,-1.],"up":[0.,1.,0.],"focalLength":1.0,"sensorWidth":1.0,"sensorHeight":1.0,"focusDistance":2.0,"apertureRadius":0.0,"principalPoint":[0.5,0.5],"radialDistortion":[0.,0.,0.],"tangentialDistortion":[0.,0.],"inverseDistortionTolerance":1e-10,"inverseDistortionIterations":2,"containingMedia":[]});
    let transport=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","wavelengthsNm":[550.0],"quadratureWeightsNm":[1.0],"sensorResponse":[[1.,1.,1.]],"maximumExtent":[16,16],"samplesPerPixel":2,"maximumBounces":3,"rouletteStart":2,"leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":2,"maximumMaterials":1,"maximumMedia":0,"maximumPointLights":0});
    let source=json!({"schema":"asterion.theme-radiometric-scene/1","scene":scene,"camera":camera,"transport":transport,"display":{"encoding":"sRGB","toneMapping":"linear","exposure":1.0}});
        let old=json!({"versions":{"v":{"physicalSceneEditing":"authored-physical-reference/1","physicalScene":source}}});
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(Limits{memory_bytes:1<<28,work:1_000_000_000,..Limits::default()},&c);
        let mut edited=old.clone();edited["versions"]["v"]["physicalScene"]["camera"]["focalLength"]=json!(0.8);
        validate_physical_edits(&old,&edited,&mut b)?;
        let mut invalid=edited.clone();invalid["versions"]["v"]["physicalScene"]["camera"]["target"]=json!([0.,0.,0.]);
        assert!(validate_physical_edits(&old,&invalid,&mut b).is_err());
        let mut tampered=edited.clone();tampered["versions"]["v"]["physicalScene"]["transport"]["maximumBounces"]=json!(12);
        assert!(validate_physical_edits(&old,&tampered,&mut b).is_err());
        assert_eq!(old["versions"]["v"]["physicalScene"]["camera"]["focalLength"],json!(1.0));
        Ok(())
    }
    #[test]fn inherited_rule_edit_affects_only_versions_with_changed_effective_rule()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let content=|id:&str|json!({"theme.identity":[format!("identity-{id}")],"theme.representations":[format!("work-{id}")],
            "theme.systems":["contact"],"theme.relations":[],"theme.versions":[id]});
        let before=json!({"shared":{"rules":{"light":{"obligation":"preferred","scope":"lighting","authority":"owner",
            "roles":["host"],"value":"light","dependencies":[],"verification":"measure-light",
            "parameters":{"minimum":1.0,"maximum":5.0},"variation":{"mode":"range","allowOverridePreference":true}}}},
            "systems":{"contact":{"interaction":"scene"}},"relations":{},"versions":{
                "inherited":{"identity":{"title":"Inherited"},"content":content("inherited")},
                "override":{"identity":{"title":"Local"},"content":content("override"),"delta":{"overrides":{"light":{
                        "parameters":{"minimum":3.0},"authority":"version-owner","rationale":"local treatment"}}}}}});
        let mut after=before.clone();after["shared"]["rules"]["light"]["parameters"]["minimum"]=json!(2.0);
        let result=theme_version_impact(&json!({"namespace":"theme","revision":"old"}),&before,&after,&mut b)?;
        assert_eq!(result["affectedVersions"],json!(["inherited"]));
        assert_eq!(result["unaffectedVersions"],json!(["override"]));
        assert_eq!(before["shared"]["rules"]["light"]["parameters"]["minimum"],1.0);
        Ok(())
    }

    #[test]fn every_human_knowledge_profile_has_a_distinct_owned_update_domain()->Result<()>{
        let all=(1..=6).map(|p|domain(Profile::Knowledge(p))).collect::<Result<BTreeSet<_>>>()?;
        assert_eq!(all,BTreeSet::from(["character","methodology","theme","style","artist","motion"]));
        assert!(domain(Profile::Knowledge(7)).is_err());
        assert_eq!(field_pointer(&json!({"pointer":"/features/hair/value"}),"character")?,"/features/hair/value");
        for bad in ["/identity/canonicalForm","/nativeReconciliation/rules","/editableFields","/evolutionOperations/new"]{
            assert!(field_pointer(&json!({"pointer":bad}),"character").is_err());
        }
        Ok(())
    }
}
