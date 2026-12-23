//! Independently frozen competence scopes and matched dependency experiments.
//! This module has no signing, publication, training or canonical-write port.
//! Its callers must authenticate the contract and observed output records with
//! the existing independent evaluator authority before using a decision.
use crate::{operative::{self, Budget, evolution::{ReleasePolicy, EvaluationBatch, PairedObservation}}, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
#[path="native_competence_matrix.rs"]mod matrix;
pub(crate) const MATRIX:&str="closed-matched-production-axes";

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Component {
    pub before: Option<String>, pub after: Option<String>,
    pub uses: BTreeSet<String>, pub independently_routable: bool,
    /// Optional exact native trainable identities. Absence preserves older
    /// contracts but cannot authorize a diagnosis-driven numerical recipe.
    #[serde(default,skip_serializing_if="BTreeSet::is_empty")]
    pub parameters: BTreeSet<String>,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Capability {
    pub components: BTreeSet<String>, pub conditions: BTreeSet<String>,
    pub metrics: BTreeSet<String>, pub exact_checks: BTreeSet<String>,
    /// unmeasured never means absent, irrelevant, preserved or successful.
    pub requirement: String, pub critical: bool,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Contract {
    pub schema: String, pub profile: String,
    pub baseline: String, pub candidate: String,
    pub baseline_sha256: String, pub candidate_sha256: String,
    pub baseline_architecture: String, pub candidate_architecture: String,
    pub activation: String, pub components: BTreeMap<String, Component>,
    pub capabilities: BTreeMap<String, Capability>,
    pub dependencies_before: BTreeMap<String, String>,
    pub dependencies_after: BTreeMap<String, String>,
    pub resource_ceilings: BTreeMap<String, u64>,
    pub predecessor_profile: Option<String>,
}
fn pin(s:&str)->Result<()> { crate::native_session::decode_hex::<32>(s)?; Ok(()) }
fn label(s:&str)->Result<()> {
    if s.is_empty() || s.chars().any(char::is_control) { return Err("E_TYPE: empty or control-bearing competence identity".into()); }
    Ok(())
}
// A matched experiment can introduce or retire a Knowledge identity.
// Absence is an explicit, role-specific comparison state. It is never a
// package pin, an interpreter or permission to omit a real prior dependency.
pub(crate) fn knowledge_absent(role:&str,digest:&str)->bool{
    use sha2::{Digest as _,Sha256};
    let identity=role.strip_prefix("parent:").unwrap_or(role);
    let Some((kind,namespace))=identity.split_once(':')else{return false};
    if !matches!(kind,"K01"|"K02"|"K03"|"K04"|"K05"|"K06"|"K07")||namespace.is_empty(){return false}
    format!("{:x}",Sha256::digest(format!("asterion.knowledge.absent/1/{role}").as_bytes()))==digest
}
fn same_inventory(a:&BTreeMap<String,String>,z:&BTreeMap<String,String>)->bool{
    let present=|pair:&(&String,&String)|!knowledge_absent(pair.0,pair.1);
    a.iter().filter(present).eq(z.iter().filter(present))
}
impl Contract {
    pub(crate) fn digest(&self)->Result<String>{operative::digest("competence-contract",&serde_json::to_value(self)?)}
    pub(crate) fn dependency_changed(&self)->bool { self.dependencies_before!=self.dependencies_after }
    pub(crate) fn validate(&self, policy:&ReleasePolicy, scope:&BTreeSet<String>, b:&mut Budget<'_>)->Result<BTreeSet<String>> {
        if self.schema!="asterion.competence-contract/1" || !matches!(self.profile.as_str(),"E01"|"E02"|"E03"|"E04"|"E05"|"E06"|"E07"|"E08"|"E09") ||
            !matches!(self.activation.as_str(),"whole_revision"|"scoped_components") || self.components.is_empty() || self.capabilities.is_empty() || self.resource_ceilings.is_empty() {
            return Err("E_EVALUATION: complete frozen competence contract required".into());
        }
        for value in [&self.baseline,&self.candidate,&self.baseline_sha256,&self.candidate_sha256,&self.baseline_architecture,&self.candidate_architecture] { pin(value)?; }
        if self.baseline==self.candidate || self.baseline_sha256==self.candidate_sha256 {return Err("E_EVALUATION: distinct exact producer revisions required".into());}
        if let Some(parent)=&self.predecessor_profile {pin(parent)?;}
        for (name,limit) in &self.resource_ceilings {label(name)?; if *limit==0{return Err("E_RESOURCE_EXHAUSTED: zero frozen resource allowance".into());}}
        for dependencies in [&self.dependencies_before,&self.dependencies_after] {for (name,revision) in dependencies {label(name)?;pin(revision)?;}}
        if self.dependencies_before.keys().collect::<Vec<_>>()!=self.dependencies_after.keys().collect::<Vec<_>>() {
            return Err("E_EVALUATION: adding/removing a shared dependency requires an explicit absent-state revision in the matched experiment".into());
        }
        let mut affected=BTreeSet::new();
        for (id,component) in &self.components {
            b.charge(1,0)?;label(id)?;
            if component.before.is_none()&&component.after.is_none(){return Err("E_TYPE: component absent from both revisions".into());}
            for value in [&component.before,&component.after].into_iter().flatten(){pin(value)?;}
            for parameter in &component.parameters{label(parameter)?;b.charge(1,0)?;}
            if component.uses.iter().any(|id|!self.components.contains_key(id)){return Err("E_DEPENDENCY: incomplete component closure".into());}
            if component.before!=component.after {affected.insert(id.clone());}
        }
        // Reverse transitive closure includes unchanged consumers of changed
        // shared state. An unchanged parameter hash does not prove isolation.
        loop {
            let mut grew=false;
            for (id,component) in &self.components {
                b.charge(component.uses.len() as u64+1,0)?;
                if !affected.contains(id)&&component.uses.iter().any(|id|affected.contains(id)) {affected.insert(id.clone());grew=true;}
            }
            if !grew{break;}
        }
        let mut required=BTreeSet::new();
        for (id,capability) in &self.capabilities {
            b.charge(1,0)?;label(id)?;
            if capability.components.is_empty()||capability.components.iter().any(|id|!self.components.contains_key(id))||
                !matches!(capability.requirement.as_str(),"preserve"|"improve"|"unmeasured") {
                return Err("E_EVALUATION: invalid capability dependency or preservation requirement".into());
            }
            let impacted=self.activation=="whole_revision"||self.dependency_changed()||capability.critical||capability.components.iter().any(|id|affected.contains(id));
            // Every claimed measured capability must carry valid criteria,
            // including optional scope beyond the mandatory affected closure.
            if !impacted&&!scope.contains(id) {continue;}
            if impacted {required.insert(id.clone());}
            if capability.requirement=="unmeasured"||capability.conditions.is_empty()||capability.metrics.is_empty()||
                !capability.exact_checks.is_subset(&policy.exact_checks) {
                return Err("E_INCOMPLETE: affected or claimed competence remains unmeasured or lacks frozen preservation criteria".into());
            }
            let mut gain=false;
            for metric in &capability.metrics {
                let rule=policy.metrics.iter().find(|m|m.id==*metric).ok_or("E_EVALUATION: capability metric absent from frozen policy")?;
                if !capability.conditions.is_subset(&rule.strata){return Err("E_EVALUATION: capability conditions absent from evaluation strata".into());}
                gain|=rule.required_gain.is_some_and(|gain|gain.is_finite()&&gain>0.0);
            }
            if capability.requirement=="improve"&&!gain{return Err("E_EVALUATION: improvement requires an independently frozen strictly positive gain".into());}
        }
        if required.is_empty()||!required.is_subset(scope)||!scope.iter().all(|id|self.capabilities.contains_key(id)) {
            return Err("E_SCOPE: measured scope does not cover the affected competence closure".into());
        }
        if !scope.iter().any(|id|self.capabilities[id].requirement=="improve"){
            return Err("E_EVALUATION: promotion needs a frozen meaningful improvement in addition to preservation".into());
        }
        if self.activation=="scoped_components"&&affected.iter().any(|id|!self.components[id].independently_routable) {
            return Err("E_SCOPE: shared component change requires broader revision qualification".into());
        }
        Ok(required)
    }
    pub(crate) fn preserves_inventory(&self, old:&Contract)->Result<()> {
        if self.baseline!=old.candidate||self.baseline_sha256!=old.candidate_sha256||self.profile!=old.profile||
            self.baseline_architecture!=old.candidate_architecture||
            !(self.dependencies_before==old.dependencies_after||
                (self.activation=="whole_revision"&&old.activation=="whole_revision"&&matches!(self.profile.as_str(),"E01"|"E02"|"E03"|"E04"|"E05"|"E06"|"E07"|"E08")&&
                    same_inventory(&self.dependencies_before,&old.dependencies_after))) {
            return Err("E_STALE: competence predecessor identity or dependency vector".into());
        }
        for (id,prior) in &old.capabilities {
            let next=self.capabilities.get(id).ok_or("E_EVALUATION: predecessor capability was omitted")?;
            if prior.requirement!="unmeasured"&&(next.requirement=="unmeasured"||!prior.conditions.is_subset(&next.conditions)||
                !prior.metrics.is_subset(&next.metrics)||!prior.exact_checks.is_subset(&next.exact_checks)||prior.critical&&!next.critical) {
                return Err("E_EVALUATION: established competence preservation was weakened".into());
            }
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Trial {
    pub evidence: String, pub independent_group: String, pub stratum: String,
    pub input_digest: String, pub seed: String, pub budget: BTreeMap<String,u64>,
    pub output_digests: BTreeMap<String,String>, pub losses: BTreeMap<String,f64>,
    pub exact_results: BTreeMap<String,bool>, pub resources: BTreeMap<String,u64>,
    pub completed: bool,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Cell {
    pub producer: String, pub producer_sha256: String,
    pub dependencies: BTreeMap<String,String>, pub trials: BTreeMap<String,Trial>,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all="camelCase")]
pub(crate) struct Observation {
    pub contract_digest: String, pub allocation: String,
    pub cells: BTreeMap<String,Cell>,
}
/// Reconstruct the admitted batch from independently observed completed
/// outputs. Signed scalar summaries cannot silently omit failed cases, resource
/// overruns, seeds, changed dependencies or cross-combination observations.
pub(crate) fn observe(contract:&Contract, observation:&Observation, policy:&ReleasePolicy,
    batch:&EvaluationBatch, evidence:&BTreeSet<String>, groups:&BTreeSet<String>,
    evidence_groups:&BTreeMap<String,String>, b:&mut Budget<'_>)->Result<Value> {
    if observation.contract_digest!=contract.digest()?||observation.allocation!=batch.allocation {
        return Err("E_EVALUATION: observations not bound to the exact competence allocation".into());
    }
    if evidence_groups.keys().collect::<BTreeSet<_>>()!=evidence.iter().collect()||
        evidence_groups.values().collect::<BTreeSet<_>>()!=groups.iter().collect(){
        return Err("E_INCOMPLETE: frozen evidence-to-independent-group allocation required".into());
    }
    let names:Vec<&str>=if contract.dependency_changed(){vec!["previous/previous","previous/candidate","candidate/previous","candidate/candidate"]}
        else{vec!["previous/previous","candidate/candidate"]};
    if observation.cells.keys().map(String::as_str).collect::<BTreeSet<_>>()!=names.iter().copied().collect(){
        return Err("E_INCOMPLETE: matched producer/dependency combinations required".into());
    }
    let before=&observation.cells["previous/previous"];
    let after=&observation.cells["candidate/candidate"];
    if before.trials.is_empty(){return Err("E_EVIDENCE: completed-output observations required".into());}
    let mut seen=BTreeSet::new();let mut resource_failures=Vec::new();let mut experiment_failures=Vec::new();
    for (name,cell) in &observation.cells {
        let candidate=name.starts_with("candidate/");let new_dependencies=name.ends_with("/candidate");
        if cell.producer!=*if candidate{&contract.candidate}else{&contract.baseline}||
            cell.producer_sha256!=*if candidate{&contract.candidate_sha256}else{&contract.baseline_sha256}||
            cell.dependencies!=*if new_dependencies{&contract.dependencies_after}else{&contract.dependencies_before}||
            cell.trials.keys().collect::<Vec<_>>()!=before.trials.keys().collect::<Vec<_>>() {
            return Err("E_STALE: unmatched producer, dependencies or case inventory".into());
        }
        for (id,row) in &cell.trials {
            b.charge(1,0)?;label(id)?;
            let old=&before.trials[id];
            if !evidence.contains(&row.evidence)||evidence_groups.get(&row.evidence)!=Some(&row.independent_group)||row.evidence!=old.evidence||
                row.independent_group!=old.independent_group||row.stratum!=old.stratum||row.input_digest!=old.input_digest||
                row.seed!=old.seed||row.budget!=old.budget||row.budget!=contract.resource_ceilings {
                return Err("E_EVIDENCE: unmatched inputs, source family, seed or resource grant".into());
            }
            seen.insert(row.evidence.clone());pin(&row.input_digest)?;pin(&row.seed)?;
            if row.completed&&row.output_digests.is_empty(){return Err("E_EVIDENCE: completed work has no independently observed output".into());}
            let needed=policy.metrics.iter().filter(|metric|metric.strata.contains(&row.stratum)).collect::<Vec<_>>();
            let missing=needed.iter().filter(|metric|!row.losses.contains_key(&metric.id)).map(|metric|metric.id.clone()).collect::<Vec<_>>();
            if !row.completed||needed.is_empty()||!missing.is_empty(){
                experiment_failures.push(json!({"cell":name,"case":id,"completed":row.completed,"missingMetrics":missing}));
            }
            for hash in row.output_digests.values(){pin(hash)?;}
            for (resource,limit) in &contract.resource_ceilings {
                if row.resources.get(resource).is_none_or(|used|used>limit) {
                    resource_failures.push(json!({"cell":name,"case":id,"resource":resource,"limit":limit,"observed":row.resources.get(resource)}));
                }
            }
            for (metric,loss) in &row.losses {
                let m=policy.metrics.iter().find(|m|m.id==*metric&&m.strata.contains(&row.stratum)).ok_or("E_EVALUATION: observation outside frozen metric/stratum")?;
                if !loss.is_finite()||*loss<m.loss_min||*loss>m.loss_max{return Err("E_NUMERIC: independently observed loss outside frozen range".into());}
            }
        }
    }
    if &seen!=evidence{return Err("E_EVIDENCE: allocated originals omitted from matched observations".into());}
    let mut paired=Vec::new();let mut complete=0u64;let mut exact:BTreeMap<String,bool>=policy.exact_checks.iter().map(|k|(k.clone(),true)).collect();
    for (id,a) in &before.trials {
        let z=&after.trials[id];
        let needed=policy.metrics.iter().filter(|m|m.strata.contains(&a.stratum)).collect::<Vec<_>>();
        let done=a.completed&&z.completed&&!needed.is_empty()&&needed.iter().all(|m|a.losses.contains_key(&m.id)&&z.losses.contains_key(&m.id));
        if done {
            complete=complete.checked_add(1).ok_or("E_LIMIT: completed competence trials")?;
            for m in needed {paired.push(PairedObservation{metric:m.id.clone(),stratum:a.stratum.clone(),independent_group:a.independent_group.clone(),baseline_loss:a.losses[&m.id],candidate_loss:z.losses[&m.id]});}
        }
        for (check,passed) in &mut exact {*passed &= done&&z.exact_results.get(check)==Some(&true);}
    }
    let canonical_rows=|rows:&[PairedObservation]|->Result<Vec<String>>{let mut encoded=rows.iter().map(|r|operative::canonical(&serde_json::to_value(r)?).map(|v|String::from_utf8_lossy(&v).into_owned())).collect::<Result<Vec<_>>>()?;encoded.sort();Ok(encoded)};
    if batch.attempted!=before.trials.len() as u64||batch.completed!=complete||batch.exact_results!=exact||canonical_rows(&batch.observations)?!=canonical_rows(&paired)? {
        return Err("E_EVALUATION: batch does not reproduce independently observed output trials".into());
    }
    let mut interactions=Vec::new();
    let mut production_matrix=None;
    if policy.exact_checks.contains(MATRIX){
        let (proof,aggregates)=matrix::collect(contract,observation,policy,batch,
            experiment_failures.is_empty(),resource_failures.is_empty(),b)?;
        production_matrix=Some(proof);interactions=aggregates;
    }else if contract.dependency_changed() {
        let producer=&observation.cells["candidate/previous"];let dependency=&observation.cells["previous/candidate"];
        for (id,old) in &before.trials {
            let (new,p,d)=(&after.trials[id],&producer.trials[id],&dependency.trials[id]);
            for (metric,&base) in &old.losses {
                if let (Some(&joint),Some(&producer),Some(&dependency))=(new.losses.get(metric),p.losses.get(metric),d.losses.get(metric)) {
                    interactions.push(json!({"case":id,"metric":metric,"producerEffect":producer-base,"dependencyEffect":dependency-base,
                        "jointEffect":joint-base,"interaction":joint-producer-dependency+base,"statisticalClaim":false}));
                }
            }
        }
    }
    let mut result=json!({"schema":"asterion.competence-observation/1","contractDigest":contract.digest()?,"scope":contract.capabilities,
        "baseline":contract.baseline,"candidate":contract.candidate,"baselineSha256":contract.baseline_sha256,"candidateSha256":contract.candidate_sha256,
        "dependenciesBefore":contract.dependencies_before,"dependenciesAfter":contract.dependencies_after,
        "activation":contract.activation,"resourceFailures":resource_failures,"resourceSuitable":resource_failures.is_empty(),
        "experimentComplete":experiment_failures.is_empty(),"experimentFailures":experiment_failures,
        "matchedCombinations":names,"interactions":interactions,"completed":complete,"attempted":before.trials.len(),
        "unobservedCapabilities":"No competence claim beyond the independently frozen inventory and conditions"});
    if let Some(matrix)=production_matrix{result["productionMatrix"]=matrix;}
    Ok(result)
}

/// Verify a portable qualification with the opening host's existing trust.
/// The certificate cannot introduce keys, grants or its own evaluator. Both
/// nested signatures and every producer/dependency pin remain independently
/// inspectable after the private evaluation ledger is offline.
pub(crate) fn verify_certificate(envelope:&Value, namespace:&str, revision:&str, sha:&str,
    trust:&crate::neutral::identity::TrustedKeys, b:&mut Budget<'_>)->Result<Value>{
    let issuer=operative::field(envelope,"issuer")?;
    if issuer==namespace||envelope["domain"]!="competence-profile" {
        return Err("E_AUTHORITY: independent competence profile required".into());
    }
    b.charge(6_400_000,0)?;
    let digest=crate::native_session::verify_statement(trust,issuer,"competence-profile",&envelope["body"],&envelope["proof"])?;
    if envelope["digest"]!=digest{return Err("E_INTEGRITY: competence certificate digest".into());}
    let body=&envelope["body"];
    let contract:Contract=serde_json::from_value(body["contract"].clone())?;
    if body["schema"]!="asterion.competence-profile/1"||body["namespace"]!=namespace||body["profile"]!=contract.profile||
        contract.candidate!=revision||contract.candidate_sha256!=sha||body["contractDigest"]!=contract.digest()? {
        return Err("E_STALE: certificate does not describe the opened exact producer".into());
    }
    let review=&body["review"];
    if review["issuer"]!=issuer||review["domain"]!="independent-review" {return Err("E_AUTHORITY: certificate review issuer".into());}
    b.charge(6_400_000,0)?;
    let review_digest=crate::native_session::verify_statement(trust,issuer,"independent-review",&review["body"],&review["proof"])?;
    if review["digest"]!=review_digest||body["reviewDigest"]!=operative::digest("evaluator-record",review)? {
        return Err("E_INTEGRITY: retained independent review changed".into());
    }
    let checked=&review["body"];
    if checked["namespace"]!=namespace||checked["candidate"]!=revision||checked["baseline"]!=contract.baseline||
        checked["decision"]["status"]!="eligible_for_authorized_atomic_promotion"||checked.get("initialComparison").is_some()||
        checked["scope"]!=body["scope"]||checked["competence"]!=body["observation"]||
        checked["competence"]["contractDigest"]!=contract.digest()?||checked["competence"]["resourceSuitable"]!=true||
        checked["competence"]["experimentComplete"]!=true {
        return Err("E_EVALUATION: qualification is incomplete, nonpromoting or differs from observed work".into());
    }
    // A portable receipt must describe the same completed experiment as
    // the frozen contract, not just carry an eligible decision next to its
    // digest. No input, target or independent-family identifier is exported.
    let observed=&checked["competence"];
    let cells=if contract.dependency_changed(){
        json!(["previous/previous","previous/candidate","candidate/previous","candidate/candidate"])
    }else{json!(["previous/previous","candidate/candidate"])};
    let allocation=operative::field(body,"allocation")?;
    if allocation.is_empty()||checked["allocation"]!=allocation||checked["retiredToDevelopment"]!=true||
        checked["published"]!=false||body["published"]!=false||
        observed["schema"]!="asterion.competence-observation/1"||observed["matchedCombinations"]!=cells||
        observed["baseline"]!=contract.baseline||observed["candidate"]!=contract.candidate||
        observed["baselineSha256"]!=contract.baseline_sha256||observed["candidateSha256"]!=contract.candidate_sha256||
        observed["activation"]!=contract.activation||observed["scope"]!=serde_json::to_value(&contract.capabilities)?||
        observed["dependenciesBefore"]!=serde_json::to_value(&contract.dependencies_before)?||
        observed["dependenciesAfter"]!=serde_json::to_value(&contract.dependencies_after)?||
        observed["attempted"].as_u64().unwrap_or(0)==0||observed["attempted"]!=observed["completed"]||
        observed["resourceFailures"].as_array().is_none_or(|rows|!rows.is_empty())||
        observed["experimentFailures"].as_array().is_none_or(|rows|!rows.is_empty()){
        return Err("E_EVALUATION: qualification does not attest the complete matched producer and dependency experiment".into());
    }
    // Historical signatures preserve evidence, but cannot bypass current
    // scope/gain admission. Retain the complete frozen policy so offline
    // import can revalidate the criteria instead of trusting a status label.
    let policy:ReleasePolicy=serde_json::from_value(body.get("releasePolicy")
        .ok_or("E_INCOMPLETE: frozen release policy required to revalidate imported competence")?.clone())?;
    crate::native_evolution::validate_release(&policy)?;
    let measured_scope:BTreeSet<String>=serde_json::from_value(body["scope"].clone())?;
    if operative::digest("release-policy",&serde_json::to_value(&policy)?)?!=checked["policyDigest"]||
        checked["evaluatorRevision"]!=policy.evaluator_revision||checked["truthRevision"]!=policy.truth_revision||
        !measured_scope.is_subset(&policy.authorized_scope){
        return Err("E_INTEGRITY: imported competence policy differs from its independent review or measured authority".into());
    }
    contract.validate(&policy,&measured_scope,b)?;
    let mut result=json!({"schema":"asterion.verified-competence/1","issuer":issuer,"profile":contract.profile,"namespace":namespace,
        "baseline":contract.baseline,"candidate":contract.candidate,"baselineSha256":contract.baseline_sha256,"candidateSha256":contract.candidate_sha256,
        "contractDigest":contract.digest()?,"certificateDigest":operative::digest("evaluator-record",envelope)?,
        "reviewDigest":body["reviewDigest"],"scope":body["scope"],"activation":contract.activation,
        "dependenciesBefore":contract.dependencies_before,"dependenciesAfter":contract.dependencies_after,
        "architectureChanged":contract.baseline_architecture!=contract.candidate_architecture,
        "capabilities":contract.capabilities,"resourceCeilings":contract.resource_ceilings,"qualityAccepted":false,"published":false});
    if policy.exact_checks.contains(MATRIX){
        result["productionMatrix"]=matrix::verify(&contract,&policy,allocation,observed,b)?;
    }else if observed.get("productionMatrix").is_some(){
        return Err("E_SCOPE: production matrix was not frozen before observation".into())
    }
    Ok(result)
}
