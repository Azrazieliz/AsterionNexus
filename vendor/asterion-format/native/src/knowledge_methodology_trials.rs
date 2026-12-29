//! Independent, original-resolution K02 transfer laboratory. The owner
//! enrolls exact disjoint input/target pairs and permissible strength settings
//! in its signed editable-field policy. The host actually invokes the retained
//! pure transfer and observes each result against held-out original pixels.
//! No replacement parameter or aesthetic score is accepted from the host.
use super::{Budget,Result,Value,json,operative,hash,number};
use std::collections::{BTreeMap,BTreeSet};
const SCHEMA:&str="asterion.k02-independent-transfer-trials/1";
const METRIC:&str="rgba-code-absolute-error";

pub(super) fn changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    if profile!="K02"{return Err("E_SCOPE: K02 transfer laboratory only".into());}
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let revision=operative::field(input,"knowledgeRevision")?;
    let receipt=hash(&input["receiptSha256"])?;
    let trial_model=hash(&input["trialModel"])?;let condition_model=hash(&input["conditionModel"])?;let policy_key=hash(&input["policyKey"])?;
    let allowed=evidence.as_array().ok_or("E_EVIDENCE: exact trial originals")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    if !allowed.contains(receipt){return Err("E_EVIDENCE: retained downstream receipt".into());}
    let field=operative::field(input,"field")?;
    let definition=knowledge["editableFields"].get(field).ok_or("E_SCOPE: actually signed trial field")?;
    let learning=&definition["measurementLearning"];let policy=&learning["productionWitness"];
    if definition["authority"]!=namespace||learning["kind"]!="methodology-outcome"||learning["units"]!="normalized-rgba-code-mae"||
        policy["schema"]!=SCHEMA||policy["metric"]!=METRIC||policy["application"]!="visual.condition/strength"||
        policy["controlRole"]!="independent-held-out"{return Err("E_SCOPE: exact signed K02 trial law".into());}
    let current=knowledge.pointer(operative::field(definition,"pointer")?).ok_or("E_REFERENT: measured Methodology setting")?;
    let history=current["measurements"].as_array().ok_or("E_TYPE: retained trial history")?;
    let strengths=policy["strengths"].as_array().ok_or("E_TYPE: authored trial strengths")?;
    let mut candidates=Vec::new();
    for value in strengths{let x=number(value)?;if !(0. ..=1.).contains(&x)||candidates.contains(&x){return Err("E_TYPE: distinct permitted transfer strengths".into());}candidates.push(x);}
    if candidates.len()<2{return Err("E_EVIDENCE: actual comparator required".into());}
    if number(&policy["baselineStrength"])?!=1.{return Err("E_SCOPE: comparator must preserve the actual unmodified ordinary transfer default".into());}
    let previous=&current["estimate"];
    let baseline=if previous["comparisonPolicy"]=="held-out-matched-no-regression/1"&&previous["trialModel"]==trial_model&&previous["conditionModel"]==condition_model&&previous["policyKey"]==policy_key{
        number(&previous["parameter"])?
    }else{1.};
    if !candidates.contains(&baseline){return Err("E_SCOPE: selected and baseline setting must be among authored trials".into());}
    let teaching=policy["teachingRoots"].as_array().ok_or("E_EVIDENCE: independent teaching roster")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    if teaching.is_empty(){return Err("E_EVIDENCE: independent teaching roster") .into();}
    let cases=policy["cases"].as_array().ok_or("E_TYPE: signed paired originals")?;
    let mut exact=BTreeMap::new();let mut independent=BTreeSet::new();
    for pair in cases{
        let source=hash(&pair["inputSha256"])?;let target=hash(&pair["targetSha256"])?;
        if source==target||teaching.contains(source)||teaching.contains(target)||!independent.insert(source)||!independent.insert(target)||
            !allowed.contains(source)||!allowed.contains(target){return Err("E_EVIDENCE: disjoint independent trial originals".into());}
        exact.insert(source,target);
    }
    if exact.len()<2{return Err("E_EVIDENCE: more than one independent held-out work required".into());}
    let tolerance=number(&policy["minimumAbsoluteImprovement"])?;
    if !(0. ..=1.).contains(&tolerance)||tolerance==0.{return Err("E_TYPE: signed measurable improvement margin".into());}
    let trial_rows=input["trials"].as_array().ok_or("E_TYPE: actual complete trial matrix")?;
    if exact.len().checked_mul(candidates.len())!=Some(trial_rows.len()){return Err("E_EVIDENCE: complete matched trial matrix") .into();}
    let mut observations=BTreeMap::<(&str,usize),(&Value,f64)>::new();
    for trial in trial_rows{
        b.branch()?;let source=hash(&trial["inputSha256"])?;let target=hash(&trial["targetSha256"])?;
        if exact.get(source)!=Some(&target)||trial["namespace"]!=namespace||trial["revision"]!=revision||
            trial["operation"]!="visual.apply"||trial["coverage"]!="complete-original-pixels"||
            trial["validatedPure"]!=true||trial["qualityAccepted"]!=false{return Err("E_EVIDENCE: exact independent native invocation") .into();}
        let _=hash(&trial["invocationDigest"])?;let _=hash(&trial["resultDigest"])?;
        let x=number(&trial["strength"])?;let i=candidates.iter().position(|v|*v==x).ok_or("E_SCOPE: unapproved strength")?;
        let width=trial["width"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: trial original width")?;
        let height=trial["height"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: trial original height")?;
        let pixels=width.checked_mul(height).ok_or("E_LIMIT: trial pixel count")?;
        if trial["pixels"].as_u64()!=Some(pixels)||!trial["alphaPreserved"].is_boolean(){return Err("E_EVIDENCE: complete trial support and preservation") .into();}
        let denominator=pixels.checked_mul(4).and_then(|v|v.checked_mul(255)).ok_or("E_LIMIT: trial code sum")?;
        let loss=trial["absoluteCodeError"].as_u64().filter(|v|*v<=denominator).ok_or("E_NUMERIC: valid paired code differences")? as f64/denominator as f64;
        if observations.insert((source,i),(trial,loss)).is_some(){return Err("E_EVIDENCE: repeated matched trial") .into();}
    }
    // Compare every challenger against the *current* setting on all the
    // same independent originals. An average cannot conceal a regression.
    let prior=candidates.iter().position(|v|*v==baseline).unwrap();
    let mut best=prior;let mut best_average=1.;let mut comparisons=Vec::new();
    for (i,strength) in candidates.iter().enumerate(){
        let mut losses=Vec::new();let mut dominates=true;let mut improved=false;
        for source in exact.keys(){
            let &(trial,loss)=observations.get(&(*source,i)).ok_or("E_EVIDENCE: missing challenger case")?;
            let &(baseline_trial,base)=observations.get(&(*source,prior)).ok_or("E_EVIDENCE: missing selected case")?;
            if loss>base||trial["alphaPreserved"]!=true{dominates=false;}
            if base-loss>=tolerance||baseline_trial["alphaPreserved"]==false&&trial["alphaPreserved"]==true{improved=true;}losses.push(loss);
        }
        let mean=losses.iter().sum::<f64>()/losses.len()as f64;
        comparisons.push(json!({"parameter":strength,"meanObservedLoss":mean,"nonRegressing":dominates,"improved":improved,"sourceWorks":losses.len()}));
        if i!=prior&&dominates&&improved&&mean<best_average{best=i;best_average=mean;}
    }
    let policy_digest=operative::digest("k02-transfer-trial-policy/1",policy)?;
    let mut updated=history.clone();let existing=history.iter().filter_map(|row|row["id"].as_str()).collect::<BTreeSet<_>>();
    for ((source,i),(trial,loss)) in observations{
        let id=operative::digest("k02-independent-transfer-trial/1",&json!([namespace,field,policy_digest,trial_model,condition_model,source,candidates[i],trial["resultDigest"]]))?;
        if existing.contains(id.as_str()){continue;}
        // Compact actual measurements, no original pixel or source journal.
        updated.push(json!({"id":id,"work":source,"sourceSha256":source,"value":candidates[i],"loss":loss,"targetSha256":exact[source],
            "receiptSha256":receipt,"invocationDigest":trial["invocationDigest"],"resultDigest":trial["resultDigest"],"policyDigest":policy_digest,
            "alphaPreserved":trial["alphaPreserved"],"trialRevision":revision,"trialModel":trial_model,"conditionModel":condition_model,"qualityAccepted":false}));
    }
    if updated.len()==history.len(){return Ok(json!([]));}
    let mut replacement=current.clone();replacement["measurements"]=json!(updated);
    replacement["estimate"]=json!({"parameter":candidates[best],"sourceWorks":exact.len(),"policyDigest":policy_digest,
        "comparisonPolicy":"held-out-matched-no-regression/1","trialModel":trial_model,"conditionModel":condition_model,"policyKey":policy_key,"priorParameter":baseline,"improved":best!=prior,"comparisons":comparisons,
        "qualityAccepted":false});
    Ok(json!([{"field":field,"expected":current,"replacement":replacement}]))
}

#[cfg(test)]
mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn scenario()->(Value,Value,Value){
        let source="1".repeat(64);let target="2".repeat(64);let later="3".repeat(64);let goal="4".repeat(64);let receipt="5".repeat(64);
        let policy=json!({"schema":SCHEMA,"metric":METRIC,"application":"visual.condition/strength","controlRole":"independent-held-out",
            "strengths":[1.0,0.5],"baselineStrength":1.0,"minimumAbsoluteImprovement":0.01,"teachingRoots":["6".repeat(64)],
            "cases":[{"inputSha256":source,"targetSha256":target},{"inputSha256":later,"targetSha256":goal}]});
        let knowledge=json!({"setting":{"measurements":[],"estimate":{"parameter":1.0}},"editableFields":{"strength":{"authority":"owner","pointer":"/setting",
            "measurementLearning":{"kind":"methodology-outcome","units":"normalized-rgba-code-mae","productionWitness":policy}}}});
        let trial=|a:&str,z:&str,strength:f64,loss:u64|json!({"inputSha256":a,"targetSha256":z,"namespace":"owner","revision":"current","operation":"visual.apply",
            "coverage":"complete-original-pixels","validatedPure":true,"qualityAccepted":false,"width":10,"height":10,"pixels":100,"alphaPreserved":true,
            "strength":strength,"absoluteCodeError":loss,"invocationDigest":"a".repeat(64),"resultDigest":format!("{:064x}",loss)});
        let input=json!({"schema":SCHEMA,"knowledgeNamespace":"owner","knowledgeRevision":"current","receiptSha256":receipt,"field":"strength",
            "trialModel":"7".repeat(64),"conditionModel":"9".repeat(64),"policyKey":"8".repeat(64),"trials":[trial(&source,&target,1.0,50000),trial(&source,&target,0.5,30000),
              trial(&later,&goal,1.0,45000),trial(&later,&goal,0.5,25000)]});
        (knowledge,input,json!([source,target,later,goal,receipt]))
    }
    #[test]fn complete_trials_choose_real_nonregressing_challenger_and_preserve_history(){
        let (mut k,mut input,evidence)=scenario();let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        // The denominator is 102000 original-pixel RGBA code units;
        // a real lower error on each independently matched pair qualifies.
        let change=changes("K02",&k,&input,&evidence,&mut b).unwrap();
        assert_eq!(change[0]["replacement"]["estimate"]["parameter"],0.5);
        assert_eq!(change[0]["replacement"]["measurements"].as_array().unwrap().len(),4);
        k["setting"]=change[0]["replacement"].clone();assert_eq!(changes("K02",&k,&input,&evidence,&mut b).unwrap(),json!([]));
        let (k,_,_)=scenario();input["trials"][3]["absoluteCodeError"]=json!(50000);
        assert_eq!(changes("K02",&k,&input,&evidence,&mut b).unwrap()[0]["replacement"]["estimate"]["parameter"],1.0);
        input["trials"][3]["absoluteCodeError"]=json!(25000);input["trials"][3]["alphaPreserved"]=json!(false);
        assert_eq!(changes("K02",&k,&input,&evidence,&mut b).unwrap()[0]["replacement"]["estimate"]["parameter"],1.0);
        input["trials"].as_array_mut().unwrap().pop();assert!(changes("K02",&k,&input,&evidence,&mut b).is_err());
    }
}
