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
                        choices.insert(id.clone(),json!({"label":field["label"].as_str().unwrap_or(id),"schema":field["schema"],"value":value,
                            "pointer":pointer,"unit":field["unit"],"effects":field["effects"],"measurementLearning":field["measurementLearning"]}));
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
        let staged=operative::conversation::stage_patch(&snapshot,&patch,&NativeEditAuthority{session:self,cancel:cancel.clone()},b)?;
        let id=operative::field(&staged,"patchId")?.to_owned();
        let impact_pin=json!({"namespace":namespace,"revision":expected});
        let staged_objects=&staged["snapshot"]["objects"];
        let staged_row=staged_objects.get(&profile).or_else(||staged_objects.as_array().and_then(|rows|rows.iter().find(|row|row["id"]==profile)));
        let next_theme=staged_row.map(|row|&row["payload"]["data"]["theme"]).unwrap_or(&Value::Null);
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
