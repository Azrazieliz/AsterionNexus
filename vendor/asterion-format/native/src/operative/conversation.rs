//! Deterministic captured-context interpretation and reversible native edits.
//! The resolver is a pinned file-owned language mechanism, not a remote model
//! or a keyword substitute. Machine callers may supply typed operations directly.
use super::{canonical,digest,Budget,NativeHandle,Snapshot};
use super::{contracts,leases::Lease};
use crate::Result;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use unicode_normalization::UnicodeNormalization;

#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Context {
    pub utterance:String,pub selection:Option<NativeHandle>,pub version:Option<String>,
    pub playback_position:Option<contracts::Rational>,pub referents:BTreeMap<String,Vec<String>>,
    pub confirmed:Vec<Value>,pub locale:String,pub units:BTreeMap<String,String>,
    pub revisions:BTreeMap<String,String>,pub lease:String,pub lease_epoch:u64,
    #[serde(default)]
    pub revision_pins:BTreeMap<String,std::collections::BTreeSet<String>>,
    pub contract_versions:BTreeMap<String,String>,pub resolver_revision:String,
    pub renderer_revision:String,pub numeric_policy:String,pub explicit_time:Option<u64>,
    pub creative_authorization:Option<CreativeAuthorization>,
    /// Public semantic choices from the opening host and the actual signed
    /// E09 actions. No path, signing key or evaluator policy enters language
    /// interpretation. Empty legacy contexts preserve their original hash.
    #[serde(default,skip_serializing_if="BTreeMap::is_empty")]
    pub construction_actions:BTreeMap<String,Value>,
    /// Literal selected text and its actual native semantic correspondence.
    /// Omitted legacy contexts retain their original canonical fingerprint.
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub text_selection:Option<super::text::Selection>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CreativeAuthorization {
    pub task_id:String,pub seed:[u8;32],pub variations:u32,pub objective_scope:String,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Patch {
    pub namespace:String,pub expected_revision:String,pub targets:Vec<Change>,
    pub preconditions:Vec<Value>,pub protected:BTreeMap<String,String>,
    pub reconciliation:BTreeSet<String>,pub effects:BTreeSet<String>,
    pub retention:String,pub interpreted_intent:String,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Change {
    pub kind:String,pub id:String,pub pointer:String,pub expected:Value,pub replacement:Value,
    pub authority:String,pub evidence:BTreeSet<String>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(tag="kind",rename_all="snake_case",deny_unknown_fields)]
pub enum Interpretation {
    Query{namespace:String,query:Value,referents:BTreeSet<String>},
    Edit{patch:Patch},
    /// Dedicated canonical publication preserves indexed names, relationships
    /// and allocation history in one guarded K07 transaction. Generic patches
    /// remain unable to bypass that namespace authority.
    Canonical{namespace:String,expected_revision:String,action:Value,referents:BTreeSet<String>},
    Construction{namespace:String,action:String,parameters:Value,referents:BTreeSet<String>},
    Creative{namespace:String,operation:String,inputs:Value,referents:BTreeSet<String>},
}
pub trait Resolver {
    fn revision(&self)->&str;
    /// Implementation invokes the owned native language body in strict mode.
    /// A missing trained body/parameter chunk returns unavailable; it must not
    /// be replaced by invented interpretations or synthetic confidence.
    fn interpretations(&mut self,context:&Context,budget:&mut Budget<'_>)->Result<Vec<Interpretation>>;
}
pub struct NativeResolver<'a> {
    pub pin:String,
    pub invoke:&'a mut dyn FnMut(&Value,&mut Budget<'_>)->Result<Value>,
}
impl Resolver for NativeResolver<'_> {
    fn revision(&self)->&str{&self.pin}
    fn interpretations(&mut self,context:&Context,budget:&mut Budget<'_>)->Result<Vec<Interpretation>> {
        let output=(self.invoke)(&json!({"contract":"asterion.request.resolve/1","context":context,
            "mode":"deterministic","numericPolicy":context.numeric_policy}),budget)?;
        if output["complete"]!=true {return Err("E_INCOMPLETE: bounded language resolution".into());}
        let candidates=output["interpretations"].as_array().ok_or("E_TYPE: resolver interpretations")?;
        if candidates.len()>1024 {return Err("E_LIMIT: interpretation count".into());}
        candidates.iter().map(|x|Ok(serde_json::from_value(x.clone())?)).collect()
    }
}
impl Context {
    pub fn capture(mut self)->Result<Self> {
        self.utterance=self.utterance.nfc().collect();
        if self.utterance.is_empty()||self.utterance.len()>1<<20 || self.revisions.is_empty() ||
           self.locale.is_empty() || self.numeric_policy!="strict-reference-v1" {
            return Err("E_CONTEXT: incomplete deterministic request".into());
        }
        if let Some(h)=&self.selection {
            let pinned=self.revisions.get(&h.namespace)==Some(&h.revision)||self.revision_pins.get(&h.namespace).is_some_and(|pins|pins.contains(&h.revision));
            if !pinned||h.lease!=self.lease||h.lease_epoch!=self.lease_epoch {
                return Err("E_CONTEXT: selection does not match pinned scope".into());
            }
        }
        if let Some(text)=&self.text_selection{
            if self.selection.as_ref().is_none_or(|handle|handle.selector!=text.path)||text.start>=text.end||text.sha256.len()!=64{
                return Err("E_CONTEXT: literal text range has no matching native selection".into());
            }
        }
        if !self.revision_pins.is_empty()&&self.revisions.iter().any(|(namespace,revision)|!self.revision_pins.get(namespace).is_some_and(|pins|pins.contains(revision))){
            return Err("E_CONTEXT: default revision missing from the complete pin set".into());
        }
        if let Some(position)=&self.playback_position{position.validate()?;}
        if let Some(a)=&self.creative_authorization {
            if a.task_id.is_empty()||a.variations==0 {return Err("E_CONTEXT: explicit creative identity/count".into());}
        }
        Ok(self)
    }
    pub fn fingerprint(&self)->Result<String>{digest("resolved-context",&serde_json::to_value(self)?)}
}
fn references(i:&Interpretation)->(&str,BTreeSet<String>) {
    match i {
        Interpretation::Query{namespace,referents,..}|Interpretation::Creative{namespace,referents,..}|
        Interpretation::Canonical{namespace,referents,..}|Interpretation::Construction{namespace,referents,..}=>(namespace,referents.clone()),
        Interpretation::Edit{patch}=>(patch.namespace.as_str(),patch.targets.iter().map(|c|c.id.clone()).collect()),
    }
}
/// A language proposal does not get to substitute a different actual query
/// target after declaring the records that ground its interpretation.
fn verify_query_target(query:&Value,referents:&BTreeSet<String>,namespace:&str,revision:&str)->Result<()> {
    if query.get("namespace").is_some_and(|pin|pin.as_str()!=Some(namespace)) ||
        query.get("revision").is_some_and(|pin|pin.as_str()!=Some(revision)) {
        return Err("E_CONTEXT: resolved query namespace or revision differs from grounded source".into());
    }
    let operation=match query.get("operation") {
        None=>"get",
        Some(value)=>value.as_str().ok_or("E_TYPE: resolved query operation")?,
    };
    match operation {
        "get"|"traverse"=>{
            let target=super::field(query,"id")?;
            if !referents.contains(target) {
                return Err("E_CONTEXT: resolved query address is not a grounded referent".into());
            }
        }
        "scan"=>{},
        _=>return Err("E_UNSUPPORTED: interpretation names no admitted query operation".into()),
    }
    let kind=match query.get("kind"){
        None=>"objects",
        Some(value)=>value.as_str().ok_or("E_TYPE: resolved query record kind")?,
    };
    if !matches!(kind,"objects"|"assertions"|"relations"|"mechanisms"){
        return Err("E_TYPE: resolved query record kind".into());
    }
    Ok(())
}

pub(crate) fn ground(i:&Interpretation,c:&Context,s:&dyn Snapshot,l:&Lease,b:&mut Budget<'_>)->Result<()> {
    let (namespace,ids)=references(i);
    if namespace!=s.namespace()||c.revisions.get(namespace).map(String::as_str)!=Some(s.revision()) {
        return Err("E_CONTEXT: interpretation revision vector".into());
    }
    for id in ids {
        l.select(&id,"")?;
        let mut exists=false;
        for kind in ["objects","assertions","relations","mechanisms"] {
            if s.record(kind,&id,b)?.is_some(){exists=true;break;}
        }
        if !exists{return Err(format!("E_REFERENT: unavailable native object {id}").into());}
    }
    match i {
        Interpretation::Query{query,referents,..}=>{
            verify_query_target(query,referents,namespace,s.revision())?;
            if query["operation"].as_str().unwrap_or("get")=="get" {
                let kind=query["kind"].as_str().unwrap_or("objects");
                if !matches!(kind,"objects"|"assertions"|"relations"|"mechanisms") {
                    return Err("E_TYPE: resolved query record kind".into());
                }
                let target=super::field(query,"id")?;
                if s.record(kind,target,b)?.is_none() {
                    return Err("E_REFERENT: grounded query target is not in the queried record kind".into());
                }
            }
        }
        Interpretation::Edit{patch}=>{
            if patch.expected_revision!=s.revision()||!patch.effects.is_subset(&l.effects) {
                return Err("E_PERMISSION: proposed edit effects or revision".into());
            }
            for change in &patch.targets {l.select(&change.id,&change.pointer)?;}
        }
        Interpretation::Creative{..}=>{
            if c.creative_authorization.is_none(){return Err("E_CONTEXT: open creative choice not authorized".into());}
        }
        Interpretation::Canonical{expected_revision,action,..}=>{
            if expected_revision!=s.revision()||!l.effects.contains("candidate.write")||
                action["contextId"]!=c.fingerprint()?||action["intent"]!=c.utterance||
                !matches!(action["operation"].as_str(),Some("add"|"update"|"retire")){
                return Err("E_PERMISSION: canonical request lacks its exact captured owner edit scope".into());
            }
        }
        Interpretation::Construction{action,parameters,referents,..}=>{
            let descriptor=c.construction_actions.get(action).ok_or("E_PERMISSION: construction action is absent from the complete captured host scope")?;
            let actual=descriptor["referents"].as_array().ok_or("E_CONTEXT: native construction action referents")?.iter()
                .map(|value|value.as_str().map(str::to_owned).ok_or_else(||"E_CONTEXT: actual construction referent".into())).collect::<Result<BTreeSet<String>>>()?;
            let writing=descriptor["kind"]=="writing-revision";
            let effect_allowed=if writing{
                let selected=c.selection.as_ref().ok_or("E_CONTEXT: writing revision must bind the actual selected document")?;
                l.select(&selected.object,&selected.selector)?;
                actual.contains(&selected.object)&&parameters["documentAction"]=="revise-selected"
            }else{l.effects.contains("candidate.write")};
            if !effect_allowed||*referents!=actual||!crate::owned_decode::valid(parameters,&descriptor["input_schema"])||parameters["instruction"]!=c.utterance{
                return Err("E_PERMISSION: construction interpretation differs from its actual signed action, exact request or host-granted semantic choices".into());
            }
        }
        // Keep grounding exhaustive: an added interpretation must acquire
        // an explicit authorization rule here before it can resolve.
    }
    Ok(())
}
pub fn resolve(context:Context,resolver:&mut dyn Resolver,source:&dyn Snapshot,lease:&Lease,
               budget:&mut Budget<'_>)->Result<Value> {
    let now=context.explicit_time.unwrap_or(lease.not_before);
    resolve_at(context,resolver,source,lease,now,budget)
}
/// The live authority clock is independent of the retained semantic input.
/// Replaying a captured question must not revive an expired read grant.
pub fn resolve_at(context:Context,resolver:&mut dyn Resolver,source:&dyn Snapshot,lease:&Lease,
               live_now:u64,budget:&mut Budget<'_>)->Result<Value> {
    let context=context.capture()?;
    if resolver.revision()!=context.resolver_revision {return Err("E_CONTEXT: resolver changed".into());}
    lease.check(source.namespace(),source.revision(),"query",live_now)?;
    if context.lease!=lease.id||context.lease_epoch!=lease.epoch {return Err("E_CONTEXT: lease epoch".into());}
    let candidates=resolver.interpretations(&context,budget)?;
    let mut alternatives=BTreeMap::new();let mut rejected=Vec::new();
    for candidate in candidates {
        budget.branch()?;
        if let Err(e)=ground(&candidate,&context,source,lease,budget) {
            rejected.push(e.to_string());continue;
        }
        let value=serde_json::to_value(candidate)?;
        // Only byte-identical typed semantics collapse here. A more general
        // paraphrase equivalence requires a separately checked proof.
        alternatives.insert(canonical(&value)?,value);
    }
    let context_id=context.fingerprint()?;
    let result=if alternatives.len()>1 {
        json!({"status":"clarification_required","context":context,"contextId":context_id,
            "alternatives":alternatives.into_values().collect::<Vec<_>>(),
            "question":"Which of these native targets and operations did you intend?"})
    }else if let Some(operation)=alternatives.into_values().next() {
        json!({"status":"resolved","context":context,"contextId":context_id,
            "operationId":digest("resolved-operation",&operation)?,"operation":operation})
    }else{
        json!({"status":"unavailable_or_unresolved","context":context,"contextId":context_id,"reasons":rejected})
    };
    budget.output(&result)?;Ok(result)
}

/// A faithful rendering of typed evidence, with no free text invention. Higher
/// fluency may be supplied by a separately pinned entailment-checked renderer.
pub fn render_answer(context:&Context,result:&Value)->Result<Value> {
    if context.renderer_revision!="asterion.typed-answer/1" {return Err("E_UNSUPPORTED: answer renderer revision".into());}
    let records=result["records"].as_array().ok_or("E_TYPE: native answer records")?;
    let mut ordered:Vec<_>=records.iter().map(|r|Ok((canonical(r)?,r))).collect::<Result<_>>()?;
    ordered.sort_by(|a,b|a.0.cmp(&b.0));
    let mut parts=Vec::new();
    for (_,r) in ordered {
        let value=r.get("value").or_else(||r.get("payload")).unwrap_or(r);
        let status=r["status"].as_str().unwrap_or("unspecified");
        let units=r["units"].as_str().unwrap_or("");
        let literal=match value {Value::String(s)=>s.clone(),_=>String::from_utf8(canonical(value)?)?};
        parts.push(format!("{literal}{} [{status}]",if units.is_empty(){String::new()}else{format!(" {units}")}));
    }
    if parts.is_empty(){parts.push("No supported value is available in the selected scope.".to_owned());}
    if result["complete"]!=true{parts.push("The result is incomplete within the recorded query budget.".to_owned());}
    let mut grounded=result.clone();if let Some(fields)=grounded.as_object_mut(){fields.remove("budget");}
    Ok(json!({"text":parts.join("\n"),"locale":context.locale,"renderer":context.renderer_revision,
        "contextId":context.fingerprint()?,"result":grounded,"resultId":digest("question-result",&grounded)?}))
}
pub trait EditAuthority {
    fn authorize(&self,change:&Change)->Result<()>;
    fn reconcile(&self,before:&Value,staged:&Value,affected:&BTreeSet<String>,required:&BTreeSet<String>,budget:&mut Budget<'_>)->Result<Value>;
}
/// This stages all changes in one private candidate. The caller must pass the
/// result through the durable head-vector transaction; staging never publishes.
pub fn stage_patch(snapshot:&Value,patch:&Patch,authority:&dyn EditAuthority,budget:&mut Budget<'_>)->Result<Value> {
    if snapshot["namespace"]!=patch.namespace||snapshot["revision"]!=patch.expected_revision {
        return Err("E_CONFLICT: expected revision changed; explicit rebase required".into());
    }
    contracts::require_all(&patch.preconditions,snapshot,budget)?;
    for (pointer,expected) in &patch.protected {
        let actual=snapshot.pointer(pointer).ok_or("E_DEPENDENCY: protected content missing")?;
        if digest("protected-content",actual)?!=*expected{return Err("E_CONFLICT: protected input changed".into());}
    }
    let mut staged=snapshot.clone();let mut affected=BTreeSet::new();let mut footprints=BTreeSet::new();
    for change in &patch.targets {
        budget.charge(1,0)?;authority.authorize(change)?;
        if !matches!(change.kind.as_str(),"objects"|"assertions"|"relations"|"mechanisms") {
            return Err("E_TYPE: patch kind".into());
        }
        if change.pointer.is_empty() || !change.pointer.starts_with('/') ||
            ["/id","/namespace","/authority"].iter().any(|p|change.pointer==*p||change.pointer.strip_prefix(p).is_some_and(|tail|tail.starts_with('/'))) {
            return Err("E_PERMISSION: identity/authority replacement needs separate operation".into());
        }
        let footprint=(change.kind.clone(),change.id.clone(),change.pointer.clone());
        if footprints.iter().any(|(kind,id,p):&(String,String,String)|kind==&change.kind&&id==&change.id&&
            (p.strip_prefix(&change.pointer).is_some_and(|s|s.starts_with('/'))||change.pointer.strip_prefix(p).is_some_and(|s|s.starts_with('/')))){
            return Err("E_CONFLICT: overlapping patch targets".into());
        }
        if !footprints.insert(footprint){return Err("E_CONFLICT: duplicate patch target".into());}
        let record=match &mut staged[&change.kind]{
            Value::Object(records)=>records.get_mut(&change.id),
            Value::Array(records)=>records.iter_mut().find(|r|r["id"]==change.id),_=>None,
        }.ok_or("E_REFERENT: patch record missing")?;
        let value=record.pointer_mut(&change.pointer).ok_or("E_REFERENT: patch field missing")?;
        if canonical(value)?!=canonical(&change.expected)? {return Err("E_CONFLICT: patch compare guard".into());}
        *value=change.replacement.clone();affected.insert(change.id.clone());
    }
    let reconciled=authority.reconcile(snapshot,&staged,&affected,&patch.reconciliation,budget)?;
    if reconciled["complete"]!=true{return Err("E_PENDING: mandatory reconciliation incomplete".into());}
    staged=reconciled.get("snapshot").ok_or("E_TYPE: reconciliation state")?.clone();
    for (pointer,expected) in &patch.protected {
        if digest("protected-content",staged.pointer(pointer).ok_or("E_CONFLICT: protected output removed")?)?!=*expected {
            return Err("E_CONFLICT: protected unrelated content changed".into());
        }
    }
    Ok(json!({"status":"staged","snapshot":staged,"patch":patch,
        "patchId":digest("canonical-patch",&serde_json::to_value(patch)?)?,
        "affected":affected,"witnesses":reconciled["witnesses"],"published":false}))
}


#[cfg(test)]
mod future_resolved_query_footprints {
    use super::*;

    #[test]
    fn accepts_only_supported_typed_query_operations() -> Result<()> {
        let grounded=BTreeSet::new();
        verify_query_target(&json!({"operation":"scan","kind":"relations"}),&grounded,"owner","R")?;
        assert!(verify_query_target(&json!({"operation":"not_an_operation"}),&grounded,"owner","R").is_err());
        assert!(verify_query_target(&json!({"operation":"scan","kind":null}),&grounded,"owner","R").is_err());
        Ok(())
    }

    #[test]
    fn rejects_address_and_revision_substitution_before_query() -> Result<()> {
        let grounded=BTreeSet::from(["owner/weapon_a".to_owned()]);
        let exact=json!({"operation":"get","kind":"objects","id":"owner/weapon_a",
            "namespace":"owner","revision":"R"});
        verify_query_target(&exact,&grounded,"owner","R")?;
        let mut wrong=exact.clone();
        wrong["id"]=json!("owner/weapon_b");
        assert!(verify_query_target(&wrong,&grounded,"owner","R").is_err());
        wrong["operation"]=json!("traverse");
        assert!(verify_query_target(&wrong,&grounded,"owner","R").is_err());
        assert!(verify_query_target(&exact,&grounded,"owner","R2").is_err());
        assert!(verify_query_target(&exact,&grounded,"different_owner","R").is_err());
        Ok(())
    }
}
