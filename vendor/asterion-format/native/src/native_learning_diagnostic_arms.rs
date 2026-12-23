//! Prospective controlled interventions share the existing sealed allocation.
//! Their extra comparisons spend a prespecified part of its error allowance.
//! An absent arm remains unknown; a source control label is never causal proof.
use super::*;
use crate::{native_competence::{Cell,Trial},operative::{Snapshot,evolution::{EvaluationBatch,PairedObservation}},
    native_session::PackageSnapshot};
use serde::{Deserialize,Serialize};
use std::{collections::BTreeMap,sync::Arc};

#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct Control {
    pub kind:String,pub table:String,pub object:String,pub pointer:String,pub digest:String,
    #[serde(default,skip_serializing_if="is_false")]
    pub absent:bool,
}
#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct Arm {
    pub producer:String,pub producer_sha256:String,pub dependencies:BTreeMap<String,String>,
    pub controls:BTreeMap<String,Control>,pub evidence_roots:BTreeSet<String>,
}
#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct ProposedAction {
    pub kind:String,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub architecture_plan:Option<Value>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub architecture_plan_control:Option<String>,
}
#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct Contrast {
    pub reference:String,pub intervention:String,pub hypothesis:String,
    pub changed_controls:BTreeSet<String>,pub components:BTreeSet<String>,pub alpha_share:f64,
    pub proposed_action:ProposedAction,
}
#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct Scope {
    pub schema:String,pub competence_digest:String,pub error_share:f64,
    pub arms:BTreeMap<String,Arm>,pub contrasts:BTreeMap<String,Contrast>,
}
#[derive(Clone,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct Observed {
    pub schema:String,pub contract_digest:String,pub allocation:String,pub cells:BTreeMap<String,Cell>,
}
fn pin(value:&str)->Result<()> {crate::native_session::decode_hex::<32>(value)?;Ok(())}
fn is_false(value:&bool)->bool{!*value}
fn name(value:&str)->Result<()> {
    if value.is_empty()||value.chars().any(char::is_control){return Err("E_TYPE: exact diagnostic control or arm identity".into());}Ok(())
}
impl Scope {
    pub(crate) fn digest(&self)->Result<String>{operative::digest("learning-diagnostic-contract",&serde_json::to_value(self)?)}
    pub(crate) fn validate(&self,competence:&Contract,b:&mut Budget<'_>)->Result<()> {
        bounded(&serde_json::to_value(self)?,b)?;
        if self.schema!="asterion.learning-diagnostic-contract/1"||self.competence_digest!=competence.digest()?||
            !self.error_share.is_finite()||self.error_share<=0.0||self.error_share>=1.0||self.arms.len()<2||self.contrasts.is_empty(){
            return Err("E_EVALUATION: prospective diagnostic scope and shared nonzero error allowance required".into());
        }
        let required=["capacity","optimization","evidence","representation","initialization","curriculum","acquisition-budget"]
            .into_iter().collect::<BTreeSet<_>>();
        for (id,arm) in &self.arms{
            b.charge(1,0)?;name(id)?;pin(&arm.producer)?;pin(&arm.producer_sha256)?;
            for (id,pin_value) in &arm.dependencies{name(id)?;pin(pin_value)?;}
            for root in &arm.evidence_roots{pin(root)?;b.charge(1,0)?;}
            let kinds=arm.controls.values().map(|control|control.kind.as_str()).collect::<BTreeSet<_>>();
            if !required.is_subset(&kinds){return Err("E_INCOMPLETE: diagnostic arm omits an acquisition, representation or initialization control".into());}
            for (key,control) in &arm.controls{
                b.charge(1,0)?;name(key)?;name(&control.kind)?;pin(&control.digest)?;
                if !matches!(control.table.as_str(),"objects"|"mechanisms")||
                    !control.pointer.starts_with('/')||control.pointer=="/"||control.object.is_empty()||control.absent&&control.kind!="capacity"{
                    return Err("E_TYPE: actual signed source control selector required".into());
                }
            }
        }
        let mut shares=0.0;let mut used=BTreeSet::new();
        for (id,contrast) in &self.contrasts{
            b.charge(1,0)?;name(id)?;
            let a=self.arms.get(&contrast.reference).ok_or("E_EVIDENCE: reference diagnostic arm missing")?;
            let z=self.arms.get(&contrast.intervention).ok_or("E_EVIDENCE: intervention diagnostic arm missing")?;
            if contrast.reference==contrast.intervention||a.producer==z.producer||a.producer_sha256==z.producer_sha256||
                a.producer!=competence.baseline||a.producer_sha256!=competence.baseline_sha256||
                a.dependencies!=competence.dependencies_before||z.dependencies!=a.dependencies||
                contrast.components.is_empty()||contrast.components.iter().any(|id|!competence.components.contains_key(id))||
                !contrast.alpha_share.is_finite()||contrast.alpha_share<=0.0||contrast.alpha_share>1.0 {
                return Err("E_EVALUATION: exact baseline, unchanged interpreter, scoped components and prespecified diagnostic share required".into());
            }
            used.insert(contrast.reference.clone());used.insert(contrast.intervention.clone());shares+=contrast.alpha_share;
            if a.controls.keys().collect::<Vec<_>>()!=z.controls.keys().collect::<Vec<_>>(){
                return Err("E_EVIDENCE: diagnostic control inventory changed between arms".into());
            }
            let mut changed=BTreeSet::new();
            for (key,old) in &a.controls{
                b.charge(1,0)?;let new=&z.controls[key];
                if old.kind!=new.kind{return Err("E_EVALUATION: changed diagnostic factor meaning".into());}
                if old.digest!=new.digest||old.absent!=new.absent{changed.insert(key.clone());}
            }
            let kind=match contrast.hypothesis.as_str(){"acquisition-evidence"=>"evidence",
                "capacity"=>"capacity","optimization"=>"optimization","representation"=>"representation",
                _=>return Err("E_EVALUATION: this controlled producer comparison does not identify evaluator, forgetting or interference causes".into())};
            if changed.is_empty()||changed!=contrast.changed_controls||changed.iter().any(|key|
                a.controls[key].kind!=kind&&!(kind=="optimization"&&a.controls[key].kind=="acquisition-budget")){
                return Err("E_EVALUATION: all actual changed controls must belong to the single frozen intervention hypothesis".into());
            }
            match contrast.proposed_action.kind.as_str(){
                "selective-refinement"=>{
                    if kind=="capacity"||contrast.components.len()!=1||contrast.components.iter().any(|id|!competence.components[id].independently_routable)||
                        contrast.proposed_action.architecture_plan.is_some()||contrast.proposed_action.architecture_plan_control.is_some(){
                        return Err("E_SCOPE: selective refinement must keep computational architecture and one independently routable component".into());
                    }
                },
                "component-expansion"=>{
                    let plan=contrast.proposed_action.architecture_plan.as_ref().ok_or("E_EVIDENCE: concrete observed component expansion plan required")?;
                    let key=contrast.proposed_action.architecture_plan_control.as_ref().ok_or("E_EVIDENCE: source-bound component expansion control required")?;
                    let control=z.controls.get(key).ok_or("E_EVIDENCE: actual architecture plan control missing")?;
                    if kind!="capacity"||plan["schema"]!="asterion.native-component-expansion-plan/1"||
                        plan["components"].as_array().is_none_or(Vec::is_empty)||!changed.contains(key)||
                        control.absent||control.table!="objects"||control.pointer!="/payload/proposal/architecture/source/nativeEvolution/plan"||
                        control.digest!=operative::digest("learning-diagnostic-control",plan)? {
                        return Err("E_SCOPE: expansion action must be the exact plan observed in its signed learning blueprint".into());
                    }
                },
                "controlled-diagnostic-experiment"=>{
                    if contrast.proposed_action.architecture_plan.is_some()||contrast.proposed_action.architecture_plan_control.is_some(){
                        return Err("E_SCOPE: manual experiment cannot smuggle an automatic growth plan".into());
                    }
                },
                _=>return Err("E_PERMISSION: unsupported automatic diagnostic successor strategy".into()),
            }
        }
        if !shares.is_finite()||shares>1.0||used!=self.arms.keys().cloned().collect(){
            return Err("E_EVALUATION: diagnostic family allowance or unused adaptive arm".into());
        }
        Ok(())
    }
}

/// Every selected control is read from the exact retained source bytes before
/// exposure. The projection scope stays visible in the signed contract; it
/// does not certify that unobserved influences elsewhere are absent.
pub(in crate::native_evolution) fn authenticate(scope:&Scope,q:&Value,authority:&super::super::Authority,
    owner:&str,profile:&str,b:&mut Budget<'_>)->Result<()> {
    let sources=q["diagnosticSources"].as_object().ok_or("E_PERMISSION: host-resolved retained diagnostic arm sources")?;
    if sources.keys().collect::<BTreeSet<_>>()!=scope.arms.keys().collect(){return Err("E_SCOPE: exact prospective diagnostic source roster".into());}
    bounded(&q["partition"],b)?;
    let partition:operative::evolution::Partition=serde_json::from_value(q["partition"].clone())?;
    let mut pending=partition.construction.union(&partition.development).cloned().collect::<BTreeSet<_>>();
    let mut visited=BTreeSet::new();let mut allowed_roots=BTreeSet::new();let mut ancestry_bytes=0u64;
    while let Some(id)=pending.pop_first(){
        b.charge(1,0)?;if !visited.insert(id.clone()){continue;}
        ancestry_bytes=ancestry_bytes.checked_add(id.len() as u64+384).ok_or("E_LIMIT: diagnostic ancestry identities")?;
        let evidence=partition.evidence.get(&id).ok_or("E_EVIDENCE: diagnostic arm construction ancestor absent from frozen partition")?;
        allowed_roots.insert(evidence.source_digest.clone());
        pending.extend(evidence.derived_from.iter().filter(|id|!visited.contains(*id)).cloned());
        if ancestry_bytes>b.limits.memory_bytes/16{
            return Err("E_RESOURCE_EXHAUSTED: diagnostic construction-evidence ancestry".into());
        }
    }
    for (id,arm) in &scope.arms{
        if !arm.evidence_roots.is_subset(&allowed_roots){return Err("E_EVIDENCE: diagnostic intervention acquisition originals escape the nonprotected frozen partition".into());}
        b.branch()?;let file=operative::field(&sources[id],"file")?;
        let reader=super::super::pinned_source_with_bytes(file,&arm.producer,Some(&arm.producer_sha256),&authority.trust,b)?;
        if reader.manifest().manifest.namespace.to_string()!=owner||reader.manifest().manifest.profile.map(|p|p.to_string()).as_deref()!=Some(profile){
            return Err("E_AUTHORITY: diagnostic intervention source changed producer owner or profile".into());
        }
        super::super::complete_source(&reader,b)?;
        let source=PackageSnapshot::new(Arc::new(reader));
        let mut observed_evidence=BTreeSet::new();
        for control in arm.controls.values(){
            b.branch()?;let record=source.record(&control.table,&control.object,b)?.ok_or("E_UNAVAILABLE: actual diagnostic source control record")?;
            bounded(&record,b)?;
            let value=record.pointer(&control.pointer);let absent=json!({"absent":true});
            let value=if control.absent{
                if value.is_some(){return Err("E_EVIDENCE: explicit absent diagnostic control exists in the source".into());}
                &absent
            }else{value.ok_or("E_UNAVAILABLE: actual diagnostic control selector")?};
            if operative::digest("learning-diagnostic-control",value)?!=control.digest{
                return Err("E_STALE: diagnostic control differs from authenticated source bytes".into());
            }
            if control.kind=="evidence"{
                for root in value.as_array().ok_or("E_EVIDENCE: actual acquisition control must expose its exact original-root array")?{
                    let root=root.as_str().ok_or("E_TYPE: actual diagnostic acquisition root")?;pin(root)?;b.charge(1,0)?;
                    if !arm.evidence_roots.contains(root){return Err("E_EVIDENCE: actual intervention source concealed an acquisition original".into());}
                    observed_evidence.insert(root.to_owned());
                }
            }
            if control.pointer=="/payload/proposal/architecture/source/nativeEvolution/plan"&&record["type"]!="owned:learning-blueprint"{
                return Err("E_EVIDENCE: automatic expansion plan must come from the actual embedded acquisition blueprint".into());
            }
        }
        if observed_evidence!=arm.evidence_roots{return Err("E_EVIDENCE: diagnostic acquisition root set differs from actual signed source controls".into());}
    }
    Ok(())
}

fn matches_trial(row:&Trial,reference:&Trial,contract:&Contract,policy:&ReleasePolicy,b:&mut Budget<'_>)->Result<()> {
    b.charge(1,0)?;
    if row.evidence!=reference.evidence||row.independent_group!=reference.independent_group||row.stratum!=reference.stratum||
        row.input_digest!=reference.input_digest||row.seed!=reference.seed||row.budget!=reference.budget||row.budget!=contract.resource_ceilings{
        return Err("E_EVIDENCE: diagnostic arms changed actual source family, condition, input, seed or resource grant".into());
    }
    for digest in row.output_digests.values(){pin(digest)?;}
    if row.completed&&row.output_digests.is_empty(){return Err("E_EVIDENCE: completed diagnostic arm has no independently observed output".into());}
    for (id,loss) in &row.losses{
        let metric=policy.metrics.iter().find(|m|m.id==*id&&m.strata.contains(&row.stratum)).ok_or("E_EVALUATION: diagnostic loss outside frozen observation metric")?;
        if !loss.is_finite()||*loss<metric.loss_min||*loss>metric.loss_max{return Err("E_NUMERIC: diagnostic loss outside frozen range".into());}
    }
    Ok(())
}
fn done(row:&Trial,policy:&ReleasePolicy)->bool {
    row.completed&&policy.metrics.iter().any(|m|m.strata.contains(&row.stratum))&&
        policy.metrics.iter().filter(|m|m.strata.contains(&row.stratum)).all(|m|row.losses.contains_key(&m.id))
}
/// A passing preservation policy does not itself establish a useful
/// intervention. The gain must have been frozen for a measured capability
/// that depends on the selected components, with its exact conditions.
fn positive_gain_criteria(contrast:&Contrast,contract:&Contract,policy:&ReleasePolicy,
    admission_scope:&BTreeSet<String>,b:&mut Budget<'_>)->Result<(Vec<Value>,BTreeSet<String>)>{
    let mut affected=contrast.components.clone();
    loop {
        let mut grew=false;
        for (id,component) in &contract.components{
            b.charge(component.uses.len() as u64+1,0)?;
            if !affected.contains(id)&&!component.uses.is_disjoint(&affected){affected.insert(id.clone());grew=true;}
        }
        if !grew{break;}
    }
    let mut criteria=Vec::new();let mut conditions=BTreeSet::new();
    for (id,capability) in &contract.capabilities{
        b.charge(capability.components.len() as u64+1,0)?;
        if !admission_scope.contains(id)||capability.requirement!="improve"||capability.components.is_disjoint(&affected){continue;}
        for metric in &capability.metrics{
            b.charge(policy.metrics.len() as u64+1,0)?;
            let rule=policy.metrics.iter().find(|rule|rule.id==*metric).ok_or("E_EVALUATION: diagnostic capability metric absent from frozen policy")?;
            if capability.conditions.is_empty()||!capability.conditions.is_subset(&rule.strata){
                return Err("E_EVALUATION: diagnostic gain conditions absent from frozen metric strata".into());
            }
            if rule.required_gain.is_some_and(|gain|gain.is_finite()&&gain>0.0){
                retain(&mut criteria,json!({"capability":id,"metric":metric,"requiredGain":rule.required_gain,
                    "conditions":capability.conditions}),b)?;
                conditions.extend(capability.conditions.iter().cloned());
            }
        }
    }
    Ok((criteria,conditions))
}

fn one<'a>(rows:&'a [Value],mut matches:impl FnMut(&Value)->bool,b:&mut Budget<'_>)->Result<&'a Value>{
    let mut selected=None;
    for row in rows{
        b.charge(1,0)?;
        if matches(row){
            if selected.is_some(){return Err("E_INTEGRITY: ambiguous signed controlled diagnostic observation".into());}
            selected=Some(row);
        }
    }
    selected.ok_or_else(||"E_EVIDENCE: actual signed controlled diagnostic observation missing".into())
}
fn number(value:&Value)->Result<f64>{
    value.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite independently recorded diagnostic bound required".into())
}

/// Verify an archived benefit against the same frozen criteria used at
/// derivation. Signatures authenticate the recorded measurements and bounds;
/// this checks their scope and thresholds without rerunning an observation or
/// assigning a fresh error allowance. Older unscoped benefit labels fail shut.
pub(super) fn verify_benefit_action(action:&Value,body:&Value,contract:&Contract,policy:&ReleasePolicy,b:&mut Budget<'_>)->Result<()> {
    let review=&body["review"]["body"];let basis=&action["basis"];
    if basis["kind"]!="prospectively-controlled-intervention-benefit"{
        return Err("E_EVIDENCE: controlled benefit needs its actual independently observed contrast".into());
    }
    bounded(&body["diagnosticContract"],b)?;
    let diagnostics:Scope=serde_json::from_value(body["diagnosticContract"].clone())?;
    let measured:BTreeSet<String>=serde_json::from_value(review["scope"].clone())?;
    super::super::validate_release(policy)?;
    contract.validate(policy,&measured,b)?;diagnostics.validate(contract,b)?;
    let digest=diagnostics.digest()?;
    if serde_json::to_value(&diagnostics)?!=body["diagnosticContract"]||
        serde_json::to_value(&measured)?!=review["scope"]||review["diagnosticContractDigest"]!=digest||
        basis["diagnosticContractDigest"]!=digest {
        return Err("E_INTEGRITY: archived benefit changed its frozen diagnostic contract or measured scope".into());
    }
    let id=operative::field(basis,"contrast")?;
    let contrast=diagnostics.contrasts.get(id).ok_or("E_SCOPE: archived benefit references an unfrozen contrast")?;
    let (criteria,conditions)=positive_gain_criteria(contrast,contract,policy,&measured,b)?;
    if criteria.is_empty()||basis["positiveGainCriteria"]!=serde_json::to_value(&criteria)?||
        action["conditions"]!=serde_json::to_value(&conditions)?||action["components"]!=serde_json::to_value(&contrast.components)?||
        action["kind"]!=contrast.proposed_action.kind||action.get("architecturePlan")!=contrast.proposed_action.architecture_plan.as_ref()||
        basis["hypothesis"]!=contrast.hypothesis||basis["changedControls"]!=serde_json::to_value(&contrast.changed_controls)?||
        basis["referenceProducer"]!=diagnostics.arms[&contrast.reference].producer||
        basis["interventionProducer"]!=diagnostics.arms[&contrast.intervention].producer||
        basis["sourceScopeCompleteBeyondFrozenControls"]!=false {
        return Err("E_EVALUATION: archived controlled benefit lacks exact relevant positive gains or changed its admitted action".into());
    }
    let findings=review["diagnosis"]["findings"].as_array().ok_or("E_TYPE: signed diagnostic findings")?;
    let finding=one(findings,|row|row["kind"]=="prospective-controlled-diagnostics",b)?;
    if finding["causalClaim"]!=false||finding["sourceScopeCompleteBeyondFrozenControls"]!=false{
        return Err("E_EVALUATION: controlled observation cannot assert a general causal explanation".into());
    }
    for arm in finding["missingArms"].as_array().ok_or("E_TYPE: signed missing diagnostic arms")?{
        b.charge(1,0)?;
        if arm==&contrast.reference||arm==&contrast.intervention{return Err("E_INCOMPLETE: archived benefit has a missing actual arm".into());}
    }
    for failure in finding["failures"].as_array().ok_or("E_TYPE: signed diagnostic failure accounting")?{
        b.charge(1,0)?;
        if failure["arm"]==contrast.reference||failure["arm"]==contrast.intervention{
            return Err("E_INCOMPLETE: archived benefit has a failed or resource-unsuitable actual arm".into());
        }
    }
    let observations=finding["observations"].as_array().ok_or("E_TYPE: signed actual diagnostic contrasts")?;
    let observed=one(observations,|row|row["id"]==id,b)?;
    if observed["status"]!="controlled-benefit-observed"||observed["positiveGainCriteria"]!=serde_json::to_value(&criteria)?||
        observed["reference"]!=contrast.reference||observed["intervention"]!=contrast.intervention||
        observed["hypothesis"]!=contrast.hypothesis||observed["changedControls"]!=serde_json::to_value(&contrast.changed_controls)?||
        observed["globalDeficiencyIdentified"]!=false||observed["causalClaim"]!=false{
        return Err("E_EVALUATION: benefit action differs from its actual signed scoped contrast".into());
    }
    let allocation=number(&review["familyAlphaWeight"])?;
    if allocation<=0.0||allocation>1.0{return Err("E_EVALUATION: invalid retained diagnostic allocation weight".into());}
    let weight=allocation*diagnostics.error_share*contrast.alpha_share;
    if weight<=0.0||number(&observed["familyAlphaWeight"])?!=weight||
        number(&review["releaseAlphaWeight"])?!=allocation*(1.0-diagnostics.error_share){
        return Err("E_EVALUATION: archived diagnostic benefit changed its prespecified error allowance".into());
    }
    let decision=&observed["decision"];
    if decision["status"]!="eligible_for_authorized_atomic_promotion"||decision["disposition"]!="eligible"||decision["published"]!=false||
        decision["candidate"]!=diagnostics.arms[&contrast.intervention].producer||decision["baseline"]!=diagnostics.arms[&contrast.reference].producer||
        decision["allocation"]!=review["allocation"]||decision["policy"]!=policy.id||
        decision["failures"].as_array().is_none_or(|rows|!rows.is_empty())||number(&decision["coverage"])?!=1.0{
        return Err("E_EVALUATION: archived benefit has no complete passing independently signed contrast decision".into());
    }
    let rows=decision["metrics"].as_array().ok_or("E_TYPE: actual signed diagnostic metric bounds")?;
    let mut expected=0usize;
    for rule in &policy.metrics{
        expected=expected.checked_add(rule.strata.len()).ok_or("E_LIMIT: diagnostic metric condition count")?;
        let alpha=policy.alpha*weight*rule.alpha_share/(rule.strata.len() as f64);
        let tail=alpha/2.0;
        if !alpha.is_finite()||alpha<=0.0||tail<=0.0{return Err("E_EVALUATION: retained diagnostic confidence allowance exhausted".into());}
        for condition in &rule.strata{
            let row=one(rows,|row|row["metric"]==rule.id&&row["stratum"]==*condition,b)?;
            let upper=number(&row["upperBound"])?;let lower=number(&row["lowerBound"])?;let mean=number(&row["pairedMean"])?;
            if row["pass"]!=true||row["groups"].as_u64().is_none_or(|n|n<rule.minimum_groups as u64)||
                number(&row["alpha"])?!=alpha||number(&row["tailAlpha"])?!=tail||lower>upper||mean<lower||mean>upper||
                upper>rule.allowed_degradation||rule.required_gain.is_some_and(|gain|upper> -gain){
                return Err("E_EVALUATION: recorded controlled bounds do not satisfy the exact frozen protection and positive-gain criteria".into());
            }
        }
    }
    if rows.len()!=expected{return Err("E_EVALUATION: archived diagnostic decision contains unmatched metric conditions".into());}
    Ok(())
}

pub(crate) fn observe(scope:&Scope,observed:Option<&Observed>,contract:&Contract,current:&Observation,
    policy:&ReleasePolicy,admission_scope:&BTreeSet<String>,allocation_weight:f64,issuer:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut missing=Vec::new();let mut failures=Vec::new();let mut results=Vec::new();let mut actions=Vec::new();
    let current_before=&current.cells["previous/previous"];
    if let Some(observed)=observed{
        if observed.schema!="asterion.learning-diagnostic-observation/1"||observed.contract_digest!=scope.digest()?||observed.allocation!=current.allocation||
            observed.cells.keys().any(|id|!scope.arms.contains_key(id)){
            return Err("E_EVALUATION: actual diagnostic observations escaped the frozen allocation".into());
        }
        for (id,cell) in &observed.cells{
            let arm=&scope.arms[id];
            if cell.producer!=arm.producer||cell.producer_sha256!=arm.producer_sha256||cell.dependencies!=arm.dependencies||
                cell.trials.keys().collect::<Vec<_>>()!=current_before.trials.keys().collect::<Vec<_>>(){
                return Err("E_STALE: diagnostic producer, interpreter or actual case inventory changed".into());
            }
            let repeated=current.cells.values().find(|known|known.producer==cell.producer&&known.producer_sha256==cell.producer_sha256&&known.dependencies==cell.dependencies);
            for (case,row) in &cell.trials{
                matches_trial(row,&current_before.trials[case],contract,policy,b)?;
                if let Some(known)=repeated{
                    let exact=&known.trials[case];
                    if row.completed!=exact.completed||row.output_digests!=exact.output_digests||row.losses!=exact.losses||
                        row.exact_results!=exact.exact_results||row.resources!=exact.resources{
                        return Err("E_EVALUATION: the same frozen producer/input/seed cannot be replaced by a different diagnostic observation".into());
                    }
                }
                let resources=contract.resource_ceilings.iter().filter(|(key,limit)|row.resources.get(*key).is_none_or(|n|n>*limit))
                    .map(|(key,limit)|json!({"resource":key,"limit":limit,"actual":row.resources.get(key)})).collect::<Vec<_>>();
                if !done(row,policy)||!resources.is_empty(){retain(&mut failures,json!({"arm":id,"case":case,"completed":row.completed,
                    "missingMetrics":policy.metrics.iter().filter(|m|m.strata.contains(&row.stratum)&&!row.losses.contains_key(&m.id)).map(|m|&m.id).collect::<Vec<_>>(),
                    "resources":resources}),b)?;}
            }
        }
    }
    for id in scope.arms.keys(){b.charge(1,0)?;if observed.is_none_or(|o|!o.cells.contains_key(id)){missing.push(id.clone());}}
    for (id,contrast) in &scope.contrasts{
        b.branch()?;
        let cells=observed.and_then(|o|o.cells.get(&contrast.reference).zip(o.cells.get(&contrast.intervention)));
        let Some((before,after))=cells else{
            retain(&mut results,json!({"id":id,"hypothesis":contrast.hypothesis,"status":"unknown","reason":"missing-actual-controlled-arm","causalClaim":false}),b)?;continue;
        };
        if failures.iter().any(|failure|failure["arm"]==contrast.reference||failure["arm"]==contrast.intervention){
            retain(&mut results,json!({"id":id,"hypothesis":contrast.hypothesis,"status":"unknown","reason":"failed-incomplete-or-resource-unsuitable-arm","causalClaim":false}),b)?;continue;
        }
        let extent=(before.trials.len() as u64).checked_mul(policy.metrics.len() as u64).and_then(|n|n.checked_mul(512))
            .ok_or("E_LIMIT: diagnostic paired comparison extent")?;
        if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: diagnostic independent-group comparison workspace".into());}
        b.charge(extent,0)?;
        let mut paired=Vec::new();let mut exact=policy.exact_checks.iter().map(|id|(id.clone(),true)).collect::<BTreeMap<_,_>>();
        for (id,a) in &before.trials{
            let z=&after.trials[id];
            for metric in policy.metrics.iter().filter(|metric|metric.strata.contains(&a.stratum)){
                paired.push(PairedObservation{metric:metric.id.clone(),stratum:a.stratum.clone(),independent_group:a.independent_group.clone(),
                    baseline_loss:a.losses[&metric.id],candidate_loss:z.losses[&metric.id]});
            }
            for (id,pass) in &mut exact{*pass&=z.exact_results.get(id)==Some(&true);}
        }
        let batch=EvaluationBatch{candidate:after.producer.clone(),baseline:before.producer.clone(),evaluator_revision:policy.evaluator_revision.clone(),
            truth_revision:policy.truth_revision.clone(),allocation:current.allocation.clone(),observations:paired,exact_results:exact,
            attempted:before.trials.len() as u64,completed:before.trials.len() as u64,signed_by:issuer.into(),signature:Value::Null};
        let weight=allocation_weight*scope.error_share*contrast.alpha_share;
        let decision=operative::evolution::admit_bounded(policy,&batch,weight,admission_scope,b,|_|Ok(()))?;
        let eligible=decision["status"]=="eligible_for_authorized_atomic_promotion";
        let (gain_criteria,conditions)=positive_gain_criteria(contrast,contract,policy,admission_scope,b)?;
        let supported=eligible&&!gain_criteria.is_empty();
        retain(&mut results,json!({"id":id,"hypothesis":contrast.hypothesis,
            "status":if supported{"controlled-benefit-observed"}else if eligible{"controlled-noninferiority-observed"}else{"not-established"},
            "reference":contrast.reference,"intervention":contrast.intervention,"changedControls":contrast.changed_controls,
            "positiveGainCriteria":gain_criteria,"decision":decision,"familyAlphaWeight":weight,
            "globalDeficiencyIdentified":false,"causalClaim":false}),b)?;
        if supported{
            add_action(&mut actions,controlled_action(contract,&current.allocation,&contrast.proposed_action.kind,&contrast.components,&conditions,
                json!({"kind":"prospectively-controlled-intervention-benefit","hypothesis":contrast.hypothesis,
                    "diagnosticContractDigest":scope.digest()?,"contrast":id,"changedControls":contrast.changed_controls,
                    "positiveGainCriteria":gain_criteria,
                    "referenceProducer":before.producer,"interventionProducer":after.producer,"sourceScopeCompleteBeyondFrozenControls":false}),
                contrast.proposed_action.architecture_plan.as_ref(),b)?,b)?;
        }
    }
    let result=json!({"schema":"asterion.learning-controlled-diagnostics/1","contractDigest":scope.digest()?,
        "reservedErrorShare":scope.error_share,"missingArms":missing,"failures":failures,"contrasts":results,"actions":actions,
        "independentObservationRequired":true,"causalClaim":false,"published":false});
    bounded(&result,b)?;Ok(result)
}
