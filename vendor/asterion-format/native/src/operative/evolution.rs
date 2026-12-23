//! Evidence separation, bounded abstraction and independent revision admission.
//! Candidate code never supplies its own release truth or changes these gates.
use super::{canonical,digest,Budget};
use crate::Result;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(rename_all="snake_case")]
pub enum EvidenceKind {Observation,Authority,Derived,Intervention,Simulation,Synthetic,IndependentWitness}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Evidence {
    pub id:String,pub kind:EvidenceKind,pub source_digest:String,pub provenance_group:String,
    pub derived_from:BTreeSet<String>,pub subject_groups:BTreeSet<String>,pub rights:Value,
    pub instrument:Value,pub coordinate_or_time:Value,pub uncertainty:Value,pub scope:String,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Partition {
    pub construction:BTreeSet<String>,pub development:BTreeSet<String>,pub sealed:BTreeSet<String>,
    pub evidence:BTreeMap<String,Evidence>,pub evaluator_revision:String,pub policy_revision:String,
}
impl Partition {
    pub fn validate(&self)->Result<()> {
        let cancel=std::sync::atomic::AtomicBool::new(false);
        self.validate_bounded(&mut Budget::new(super::Limits::default(),&cancel))
    }
    pub fn validate_bounded(&self,budget:&mut Budget<'_>)->Result<()> {
        if !self.construction.is_disjoint(&self.development)||!self.construction.is_disjoint(&self.sealed)||
            !self.development.is_disjoint(&self.sealed){return Err("E_EVIDENCE: overlapping partition IDs".into());}
        let mut lineage:BTreeMap<String,u8>=BTreeMap::new();
        let mut subjects:BTreeMap<String,u8>=BTreeMap::new();
        for (split,ids) in [(0,&self.construction),(1,&self.development),(2,&self.sealed)] {
            for id in ids {
                budget.charge(1,0)?;
                let e=self.evidence.get(id).ok_or("E_EVIDENCE: absent partition source")?;
                if e.provenance_group.is_empty()||e.source_digest.is_empty(){return Err("E_EVIDENCE: missing group/digest".into());}
                for key in [&e.provenance_group,&e.source_digest] {
                    if lineage.insert(key.clone(),split).is_some_and(|x|x!=split){return Err("E_EVIDENCE: derived/source leakage".into());}
                }
                for group in &e.subject_groups {
                    budget.charge(1,0)?;
                    if subjects.insert(group.clone(),split).is_some_and(|x|x!=split){return Err("E_EVIDENCE: subject-family split leakage".into());}
                }
                let mut frontier=e.derived_from.clone();let mut visited=BTreeSet::new();
                while let Some(parent)=frontier.pop_first() {
                    budget.charge(1,0)?;
                    if !visited.insert(parent.clone()){continue;}
                    if (visited.len() as u64).checked_mul(192).is_none_or(|bytes|bytes>budget.limits.memory_bytes/4){return Err("E_RESOURCE_EXHAUSTED: evidence ancestry working set".into());}
                    let p=self.evidence.get(&parent).ok_or("E_EVIDENCE: unknown lineage parent")?;
                    for key in [&p.source_digest,&p.provenance_group]{
                        if key.is_empty()||lineage.insert(key.clone(),split).is_some_and(|x|x!=split){return Err("E_EVIDENCE: ancestor source-family leakage".into());}
                    }
                    for group in &p.subject_groups{
                        budget.charge(1,0)?;
                        if subjects.insert(group.clone(),split).is_some_and(|x|x!=split){return Err("E_EVIDENCE: ancestor subject-family leakage".into());}
                    }
                    if split==2&&matches!(p.kind,EvidenceKind::Synthetic){return Err("E_EVIDENCE: synthetic ancestry cannot become independent sealed truth".into());}
                    frontier.extend(p.derived_from.clone());
                }
                if split==2 && matches!(e.kind,EvidenceKind::Synthetic|EvidenceKind::Derived) {
                    return Err("E_EVIDENCE: candidate-derived truth is not sealed independent evidence".into());
                }
            }
        }Ok(())
    }
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Experience {
    pub id:String,pub aim:Value,pub inputs:BTreeMap<String,String>,pub rights:Value,
    pub mechanisms:BTreeMap<String,String>,pub seeds:BTreeMap<String,String>,
    pub before:String,pub after:String,pub result:Value,pub error_class:Option<String>,
    pub resource_counters:Value,pub evidence:BTreeSet<String>,pub effects:BTreeSet<String>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MetricPolicy {
    pub id:String,pub strata:BTreeSet<String>,pub minimum_groups:usize,
    pub loss_min:f64,pub loss_max:f64,pub allowed_degradation:f64,
    pub required_gain:Option<f64>,pub alpha_share:f64,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ReleasePolicy {
    pub id:String,pub evaluator_revision:String,pub truth_revision:String,
    pub alpha:f64,pub metrics:Vec<MetricPolicy>,pub exact_checks:BTreeSet<String>,
    pub minimum_coverage:f64,pub authorized_scope:BTreeSet<String>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PairedObservation {
    pub metric:String,pub stratum:String,pub independent_group:String,
    pub baseline_loss:f64,pub candidate_loss:f64,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct EvaluationBatch {
    pub candidate:String,pub baseline:String,pub evaluator_revision:String,
    pub truth_revision:String,pub allocation:String,pub observations:Vec<PairedObservation>,
    pub exact_results:BTreeMap<String,bool>,pub attempted:u64,pub completed:u64,
    pub signed_by:String,pub signature:Value,
}
/// Persistent state belongs to the evaluator authority, outside candidate writes.
#[derive(Clone,Debug,Serialize,Deserialize,Default)]
#[serde(deny_unknown_fields)]
pub struct SealedLedger {
    pub release_trials:BTreeMap<String,u64>,pub allocated:BTreeMap<String,BTreeSet<String>>,
    pub retired:BTreeSet<String>,
}
impl SealedLedger {
    pub fn allocate(&mut self,release:&str,id:&str,groups:BTreeSet<String>)->Result<(u64,f64)> {
        if groups.is_empty()||self.allocated.contains_key(id)||!groups.is_disjoint(&self.retired)||
            self.allocated.values().any(|g|!g.is_disjoint(&groups)) {return Err("E_EVALUATION: allocation reused".into());}
        let trial=self.release_trials.entry(release.to_owned()).or_default();
        *trial=trial.checked_add(1).ok_or("E_LIMIT: release trials")?;
        if *trial>1022{return Err("E_EVALUATION: prespecified error allocation exhausted".into());}
        self.allocated.insert(id.to_owned(),groups);
        Ok((*trial,2f64.powi(-(*trial as i32))))
    }
    pub fn retire(&mut self,id:&str)->Result<()> {
        let groups=self.allocated.remove(id).ok_or("E_EVALUATION: unknown allocation")?;
        self.retired.extend(groups);Ok(())
    }
}
fn release_disposition(failures:&[Value])->&'static str{
    if failures.is_empty(){"eligible"}
    else if failures.iter().all(|row| row["reason"]=="insufficient_independent_groups" ||
        row["reason"]=="insufficient_completed_coverage"||row["reason"]=="uncertain_protection"||
        row["reason"]=="uncertain_gain"||row["reason"]=="no_meaningful_gain"){
        "deferred_for_insufficient_independent_evidence"
    }else{"failed_or_unverified_requirement"}
}

pub fn admit(policy:&ReleasePolicy,batch:&EvaluationBatch,allocation_weight:f64,
             scope:&BTreeSet<String>,verify:impl FnOnce(&EvaluationBatch)->Result<()>)->Result<Value> {
    let cancel=std::sync::atomic::AtomicBool::new(false);
    admit_bounded(policy,batch,allocation_weight,scope,&mut Budget::new(super::Limits::default(),&cancel),verify)
}
pub fn admit_bounded(policy:&ReleasePolicy,batch:&EvaluationBatch,allocation_weight:f64,
             scope:&BTreeSet<String>,budget:&mut Budget<'_>,verify:impl FnOnce(&EvaluationBatch)->Result<()>)->Result<Value> {
    budget.check()?;
    if batch.evaluator_revision!=policy.evaluator_revision||batch.truth_revision!=policy.truth_revision||
       !scope.is_subset(&policy.authorized_scope)||batch.candidate==batch.baseline {
        return Err("E_EVALUATION: evaluator, truth, scope or candidate mismatch".into());
    }
    verify(batch)?;
    if !(0.0..1.0).contains(&policy.alpha)||!policy.alpha.is_finite()||
       !(0.0..=1.0).contains(&allocation_weight)||allocation_weight==0.0 {
        return Err("E_EVALUATION: error allocation".into());
    }
    let shares:f64=policy.metrics.iter().map(|m|m.alpha_share).sum();
    if !shares.is_finite()||shares>1.0||shares<=0.0{return Err("E_EVALUATION: metric error shares".into());}
    let mut failures=Vec::new();let mut summaries=Vec::new();
    for check in &policy.exact_checks {
        budget.charge(1,0)?;
        if batch.exact_results.get(check)!=Some(&true){failures.push(json!({"exact":check,"reason":"failed_or_unverified"}));}
    }
    let coverage=if batch.attempted==0{0.0}else{batch.completed as f64/batch.attempted as f64};
    if batch.completed>batch.attempted||!policy.minimum_coverage.is_finite()||
       !(0.0..=1.0).contains(&policy.minimum_coverage) {
        failures.push(json!({"coverage":coverage,"required":policy.minimum_coverage,"reason":"invalid_frozen_coverage_or_batch_extent"}));
    }else if coverage<policy.minimum_coverage {
        failures.push(json!({"coverage":coverage,"required":policy.minimum_coverage,"reason":"insufficient_completed_coverage"}));
    }
    for m in &policy.metrics {
        budget.charge(1,0)?;
        if m.minimum_groups==0||m.strata.is_empty()||!m.loss_min.is_finite()||!m.loss_max.is_finite()||
            m.loss_min>=m.loss_max||!m.allowed_degradation.is_finite()||m.allowed_degradation<0.0||
            !(2.0*(m.loss_max-m.loss_min)).is_finite()||
            !m.alpha_share.is_finite()||m.alpha_share<=0.0||m.required_gain.is_some_and(|x|!x.is_finite()||x<=0.0) {
            return Err("E_EVALUATION: malformed frozen metric policy".into());
        }
        let alpha=policy.alpha*allocation_weight*m.alpha_share/(m.strata.len() as f64);
        if !alpha.is_finite()||alpha<=0.0{return Err("E_EVALUATION: prespecified numerical error allocation exhausted".into());}
        for stratum in &m.strata {
            budget.charge(1,0)?;
            let mut groups:BTreeMap<&str,(f64,u64)>=BTreeMap::new();
            for o in &batch.observations {
                budget.charge(1,0)?;
                if o.metric!=m.id||o.stratum!=*stratum{continue;}
                if o.independent_group.is_empty()||!o.baseline_loss.is_finite()||!o.candidate_loss.is_finite()||
                    o.baseline_loss<m.loss_min||o.baseline_loss>m.loss_max||o.candidate_loss<m.loss_min||o.candidate_loss>m.loss_max {
                    return Err("E_EVALUATION: out-of-range or ungrouped observation".into());
                }
                if !groups.contains_key(o.independent_group.as_str())&&groups.len().checked_add(1).and_then(|n|n.checked_mul(200)).is_none_or(|n|n as u64>budget.limits.memory_bytes){
                    return Err("E_RESOURCE_EXHAUSTED: grouped evaluation memory".into());
                }
                let(mean,count)=groups.entry(&o.independent_group).or_insert((0.0,0));
                *count=count.checked_add(1).ok_or("E_LIMIT: within-group observations")?;
                let n=*count as f64;*mean=*mean*((n-1.0)/n)+(o.candidate_loss-o.baseline_loss)/n;
            }
            let means:Vec<f64>=groups.values().map(|(mean,_)|*mean).collect();
            if means.len()<m.minimum_groups {
                failures.push(json!({"metric":m.id,"stratum":stratum,"reason":"insufficient_independent_groups","groups":means.len()}));continue;
            }
            let mean=means.iter().sum::<f64>()/means.len() as f64;
            // Distribution-free one-sided Hoeffding bound on independent group
            // means. Within-group variants never inflate the sample count.
            let range=2.0*(m.loss_max-m.loss_min);
            // Both the upper preservation/gain bound and the lower regression
            // classification are reported. Share the frozen error allowance
            // across the two tails rather than claiming two bounds at one tail's cost.
            let tail_alpha=alpha/2.0;
            if tail_alpha<=0.0{return Err("E_EVALUATION: two-tail confidence allowance exhausted".into());}
            let radius=range*((-tail_alpha.ln())/(2.0*means.len() as f64)).sqrt();
            let upper=mean+radius;let lower=mean-radius;
            let passes=upper<=m.allowed_degradation&&m.required_gain.is_none_or(|gain|upper<=-gain);
            summaries.push(json!({"metric":m.id,"stratum":stratum,"groups":means.len(),"pairedMean":mean,
                "lowerBound":lower,"upperBound":upper,"alpha":alpha,"tailAlpha":tail_alpha,"pass":passes}));
            if !passes{
                let reason=if lower>m.allowed_degradation{"measured_regression"}
                    else if upper>m.allowed_degradation{"uncertain_protection"}
                    else if m.required_gain.is_some_and(|gain|lower> -gain){"no_meaningful_gain"}else{"uncertain_gain"};
                failures.push(json!({"metric":m.id,"stratum":stratum,"reason":reason,"lowerBound":lower,"upperBound":upper}));
            }
        }
    }
    Ok(json!({"candidate":batch.candidate,"baseline":batch.baseline,"policy":policy.id,
        "allocation":batch.allocation,"status":if failures.is_empty(){"eligible_for_authorized_atomic_promotion"}else{"retain_previous_revision"},
        "coverage":coverage,"disposition":release_disposition(&failures),"metrics":summaries,"failures":failures,"published":false}))
}

#[cfg(test)]
mod deficit_disposition{
    use super::*;
    #[test]
    fn insufficient_groups_are_not_a_success_or_a_measured_regression(){
        let gap=json!({"metric":"solver","stratum":"near-rank","reason":"insufficient_independent_groups","groups":2});
        assert_eq!(release_disposition(&[gap.clone()]),"deferred_for_insufficient_independent_evidence");
        assert_eq!(release_disposition(&[gap.clone(),json!({"reason":"protected_or_gain_bound"})]),"failed_or_unverified_requirement");
        assert_eq!(release_disposition(&[gap,json!({"reason":"failed_or_unverified","exact":"branch"})]),"failed_or_unverified_requirement");
    }
}

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq,PartialOrd,Ord)]
#[serde(tag="kind",rename_all="snake_case",deny_unknown_fields)]
pub enum Term {
    Parameter{index:u32,native_type:String,role:String},
    Literal{native_type:String,canonical_value:String},
    Call{operator:String,native_type:String,role:String,units:String,effects:BTreeSet<String>,arguments:Vec<Term>},
}
fn signature(t:&Term)->(&str,&str){match t{Term::Parameter{native_type,role,..}|Term::Call{native_type,role,..}=>(native_type,role),Term::Literal{native_type,..}=>(native_type,"")}}
/// Least general generalization retains repeated pairs as the same parameter,
/// preserving type, semantic role, units and effects rather than text likeness.
pub fn anti_unify(left:&Term,right:&Term,budget:&mut Budget<'_>)->Result<(Term,BTreeMap<u32,(Term,Term)>)> {
    fn walk(a:&Term,b:&Term,memo:&mut BTreeMap<(Term,Term),u32>,bindings:&mut BTreeMap<u32,(Term,Term)>,budget:&mut Budget<'_>,depth:u32)->Result<Term> {
        budget.charge(1,0)?;if depth>budget.limits.depth{return Err("E_LIMIT: abstraction depth".into());}
        if a==b{return Ok(a.clone());}
        if signature(a)!=signature(b){return Err("E_INCOMPATIBLE: abstraction semantic type".into());}
        if let (Term::Call{operator:ao,native_type:at,role:ar,units:au,effects:ae,arguments:aa},
                Term::Call{operator:bo,units:bu,effects:be,arguments:ba,..})=(a,b) {
            if ao==bo&&au==bu&&ae==be&&aa.len()==ba.len(){
                let args=aa.iter().zip(ba).map(|(x,y)|walk(x,y,memo,bindings,budget,depth+1)).collect::<Result<_>>()?;
                return Ok(Term::Call{operator:ao.clone(),native_type:at.clone(),role:ar.clone(),units:au.clone(),effects:ae.clone(),arguments:args});
            }
            if ae!=be||au!=bu{return Err("E_INCOMPATIBLE: abstraction effect/unit weakening".into());}
        }
        let pair=(a.clone(),b.clone());
        let index=if let Some(i)=memo.get(&pair){*i}else{let i=u32::try_from(memo.len())?;memo.insert(pair.clone(),i);bindings.insert(i,pair);i};
        let (native_type,role)=signature(a);Ok(Term::Parameter{index,native_type:native_type.into(),role:role.into()})
    }
    let mut memo=BTreeMap::new();let mut bindings=BTreeMap::new();
    let term=walk(left,right,&mut memo,&mut bindings,budget,0)?;Ok((term,bindings))
}
pub fn experience_key(experience:&Experience)->Result<String>{digest("experience",&serde_json::to_value(experience)?)}
pub fn exact_witness_reusable(old:&Value,new:&Value)->Result<bool>{
    for key in ["closure","observations","policy","epoch","assumptions","fidelity","authority"] {
        if old.get(key).is_none()||new.get(key).is_none()||canonical(&old[key])?!=canonical(&new[key])? {return Ok(false);}
    }Ok(true)
}
