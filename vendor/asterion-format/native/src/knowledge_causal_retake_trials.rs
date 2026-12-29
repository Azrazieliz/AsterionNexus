//! Optional, owner-enrolled E07 full causal-retake procedure alternatives.
//! All strategies use the same strongest v3 causal/access/temporal comparator.
//! Candidate preparation can differ; no strategy may relax that comparator.
use crate::{knowledge_methodology_alternatives as common,operative::{self,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const SCHEMA:&str="asterion.k02-causal-retake-trials/1";
pub(crate) const CASE:&str="asterion.k02-causal-retake-input/1";
pub(crate) const CONTROL:&str="asterion.k02-causal-retake-control/1";
pub(crate) const BASE:&str="all-observed-conflicts/3";
pub(crate) const FOCUSED:&str="single-exact-conflict-with-full-fallback/1";
pub(crate) const POLICY:&str="complete-causal-held-out-no-regression/1";
pub(crate) fn implementation_digest()->String{
    let mut sha=Sha256::new();
    for bytes in [include_bytes!("knowledge_causal_retake_trials.rs").as_slice(),include_bytes!("native_writing_sequence.rs").as_slice(),
        include_bytes!("native_writing_causal_retake.rs").as_slice(),include_bytes!("native_writing_access_retake.rs").as_slice(),
        include_bytes!("native_writing_methodology.rs").as_slice(),include_bytes!("native_writing_methodology_semantic.rs").as_slice()] {sha.update(bytes);}
    format!("{:x}",sha.finalize())
}
pub(crate) fn validate(p:&Value)->Result<BTreeMap<&str,(&str,&str,&str)>>{
    if p["schema"]!=SCHEMA||p["consumer"]!="E07"||p["application"]!="native-writing-causal-retake/procedure"||
        p["controlRole"]!="independent-held-out"||p["baseline"]!=BASE||p["comparison"]!="fixed-v3-exact-causal-and-control-invariants/1"{
        return Err("E_SCOPE: signed causal retake policy".into())
    }
    common::hash(&p["sourceSha256"])?;common::hash(&p["contractFingerprint"])?;
    if p["candidates"]!=json!([BASE,FOCUSED]){return Err("E_SCOPE: exact supported causal procedures".into())}
    let span=p["sourceSpan"].as_array().filter(|a|a.len()==2).ok_or("E_SCOPE: exact source authorization span")?;
    if span[0].as_u64().zip(span[1].as_u64()).is_none_or(|(a,z)|a>=z)||p["sourceText"].as_str().is_none_or(str::is_empty){
        return Err("E_SCOPE: written source authorization".into())
    }
    common::case_roster(p)
}
/// The owner separately signs this declared policy and its exact original
/// written source span. It cannot be inferred merely from a prose retake.
pub(crate) fn validate_enrollment(knowledge:&Value,p:&Value)->Result<()> {
    validate(p)?;
    let raw=knowledge["writtenPolicy"]["source"].as_str().ok_or("E_SCOPE: signed written Methodology")?;
    let a=usize::try_from(p["sourceSpan"][0].as_u64().ok_or("E_SCOPE: source begin")?)?;
    let z=usize::try_from(p["sourceSpan"][1].as_u64().ok_or("E_SCOPE: source end")?)?;
    if p["sourceSha256"]!=format!("{:x}",Sha256::digest(raw.as_bytes()))||raw.get(a..z)!=p["sourceText"].as_str(){
        return Err("E_SCOPE: exact written source authorization".into())
    }
    Ok(())
}
pub(crate) fn literal_digest(literal:&str)->String{format!("{:x}",Sha256::digest(literal.as_bytes()))}
pub(crate) fn prior_source_digest(case:&Value)->Result<String>{
    let current=case["sectionOrdinal"].as_u64().filter(|n|*n>1).ok_or("E_SCOPE: actual case section ordinal")?;
    let opening=operative::field(case,"opening")?;let previous=operative::field(case,"previous")?;
    if current==2&&opening!=previous{return Err("E_EVIDENCE: inconsistent first passage".into())}
    let mut roster=BTreeMap::from([(1,literal_digest(opening)),(current-1,literal_digest(previous))]);
    for row in case["earlierContinuity"].as_array().into_iter().flatten(){
        let section=row["section"].as_u64().filter(|n|*n>1&&*n<current-1).ok_or("E_SCOPE: actual earlier passage")?;
        let source=operative::field(row,"text")?;let sha=literal_digest(source);
        if row["sha256"]!=sha||roster.insert(section,sha).is_some(){return Err("E_EVIDENCE: duplicate or changed exact earlier passage".into())}
    }
    operative::digest("k02-exact-causal-source-roster/1",&json!(roster))
}
pub(crate) fn selected(p:&Value,estimate:&Value,receiver:&Value)->Result<bool>{
    let cases=validate(p)?;
    if estimate["policyDigest"]!=common::policy_digest(p)?||estimate["receiver"]!=*receiver||estimate["comparisonPolicy"]!=POLICY||
        estimate["sourceWorks"].as_u64()!=Some(cases.len() as u64)||estimate["qualityAccepted"]!=false||estimate["parameter"]!=FOCUSED||
        estimate["allCasesNonRegressing"]!=true||estimate["atLeastOneStrictImprovement"]!=true{return Ok(false)}
    let proofs=estimate["caseComparisons"].as_array().ok_or("E_EVIDENCE: complete matched retake cases")?;
    let mut seen=BTreeSet::new();
    if proofs.len()!=cases.len(){return Ok(false)}
    let mut better=false;
    for row in proofs{
        let a=common::hash(&row["inputSha256"])?;
        if !seen.insert(a)||!cases.contains_key(a)||row["nonRegressing"]!=true{return Ok(false)}
        better|=row["strictlyImproved"]==true;
    }
    Ok(better)
}
const DEFICITS:[&str;4]=["remainingOpposingRelations","remainingJointTemporalRelations","remainingUnexplainedAccessChanges","missingControlClaims"];
fn complete_measurement(r:&Value)->bool{
    let Some(c)=r["comparison"].as_object()else{return false};
    for k in ["unverifiedRemovedRelations","newOpposingRelations","newJointTemporalRelations","newUnexplainedAccessChanges","unverifiedRemovedAccessChanges"]{
        if c.get(k).and_then(Value::as_u64)!=Some(0){return false}
    }
    for k in ["missingUnrelatedClaimDigests","newlyNegatedUnrelatedClaimDigests"]{
        if !c.get(k).and_then(Value::as_array).is_some_and(Vec::is_empty){return false}
    }
    r["actualComplete"]==true&&r["methodologyNoVerifiedRegression"]==true&&r["fixedComparator"]==true&&r["qualityAccepted"]==false&&
        c.get("explicitlyRepaired").and_then(Value::as_u64).is_some()&&DEFICITS.iter().all(|k|c.get(*k).and_then(Value::as_u64).is_some())
}
pub(crate) fn compare(base:&Value,next:&Value)->(bool,bool){
    if !complete_measurement(base)||!complete_measurement(next){return (false,false)}
    let(a,z)=(&base["comparison"],&next["comparison"]);
    let mut better=z["explicitlyRepaired"].as_u64()>a["explicitlyRepaired"].as_u64();
    let mut nonregressing=z["explicitlyRepaired"].as_u64()>=a["explicitlyRepaired"].as_u64();
    for k in DEFICITS{let x=a[k].as_u64().unwrap();let y=z[k].as_u64().unwrap();nonregressing&=y<=x;better|=y<x;}
    (nonregressing,better&&nonregressing)
}
pub(crate) fn changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    if profile!="K02"{return Err("E_SCOPE: K02 causal alternatives only".into())}
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let field=operative::field(input,"field")?;
    let receipt=common::hash(&input["receiptSha256"])?;
    let def=knowledge["editableFields"].get(field).ok_or("E_SCOPE: actual signed field")?;
    let rule=&def["measurementLearning"];let policy=&rule["productionWitness"];
    if def["authority"]!=namespace||rule["kind"]!="methodology-outcome"||rule["units"]!="native-causal-repair-observations"{return Err("E_SCOPE: exact signed causal learning law".into())}
    validate_enrollment(knowledge,policy)?;
    let cases=validate(policy)?;
    let pd=common::policy_digest(policy)?;
    let allowed=evidence.as_array().ok_or("E_EVIDENCE: exact original case and control roots")?.iter().map(common::hash).collect::<Result<BTreeSet<_>>>()?;
    let receiver=&input["receiver"];
    for field in ["sha256","revision","closure","contractFingerprint","implementation"]{common::hash(&receiver[field])?;}
    if receiver["profile"]!="E07"||receiver["operation"]!="produce/document"||receiver["contractFingerprint"]!=policy["contractFingerprint"]||
        receiver["implementation"]!=implementation_digest()||receiver["namespace"].as_str().is_none()||!allowed.contains(receipt){
        return Err("E_SCOPE: exact acquired Writing parser/producer receiver".into())
    }
    let raw=input["controlOriginals"].as_object().ok_or("E_EVIDENCE: exact independent controls")?;
    let inputs=input["inputOriginals"].as_object().ok_or("E_EVIDENCE: exact independent drafts and prior passages")?;
    if raw.len()!=cases.len()||inputs.len()!=cases.len(){return Err("E_EVIDENCE: complete sealed control roster".into())}
    let mut originals=BTreeMap::new();
    for(a,(z,work,lineage))in &cases{
        if !allowed.contains(a)||!allowed.contains(z){return Err("E_EVIDENCE: missing sealed sources".into())}
        let text=raw.get(*z).and_then(Value::as_str).ok_or("E_EVIDENCE: retained control literal")?;
        b.charge(text.len() as u64,0)?;
        let doc=common::case_doc(text,z,CONTROL,work,lineage)?;
        let control=doc["repairedLiteral"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact full repaired original")?;
        let input_text=inputs.get(*a).and_then(Value::as_str).ok_or("E_EVIDENCE: exact independent input original")?;
        b.charge(input_text.len()as u64,0)?;
        let case=common::case_doc(input_text,a,CASE,work,lineage)?;
        let draft=operative::field(&case,"draft")?;
        originals.insert(*a,(literal_digest(draft),prior_source_digest(&case["writing"])?,literal_digest(control)));
    }
    let rows=input["trials"].as_array().ok_or("E_EVIDENCE: full matched causal procedure trials")?;
    if cases.len().checked_mul(2)!=Some(rows.len()){return Err("E_EVIDENCE: missing matched retake attempts".into())}
    let mut matrix=BTreeMap::new();let mut unique=BTreeMap::<&str,(&str,&str,&str)>::new();
    for row in rows{
        b.branch()?;let a=common::hash(&row["inputSha256"])?;let(z,work,lineage)=cases.get(a).ok_or("E_EVIDENCE: unknown independent case")?;
        let strategy=operative::field(row,"parameter")?;
        if !matches!(strategy,BASE|FOCUSED)||row["controlSha256"]!=*z||row["work"]!=*work||row["independentWorkRoot"]!=*lineage||
            row["receiver"]!=*receiver||row["policyDigest"]!=pd||row["methodologyNamespace"]!=namespace||row["methodologyRevision"]!=input["knowledgeRevision"]||
            row["methodologySourceSha256"]!=policy["sourceSha256"]||row["controlVerifiedByFixedComparator"]!=true||
            row["qualityAccepted"]!=false||row["actualComplete"]!=true{return Err("E_EVIDENCE: actual complete retake scope".into())}
        for k in ["baseDraftSha256","priorCarriageDigest","parserProgramDigest","controlReadbackDigest","selectedLiteralSha256","actualRetakeReceiptDigest"]{common::hash(&row[k])?;}
        let actual=&originals[a];
        if row["baseDraftSha256"]!=actual.0||row["priorSourceDigest"]!=actual.1||row["controlLiteralSha256"]!=actual.2{
            return Err("E_EVIDENCE: changed exact prior, draft or repaired original".into())
        }
        let identity=(common::hash(&row["baseDraftSha256"])?,common::hash(&row["priorCarriageDigest"])?,common::hash(&row["parserProgramDigest"])?);
        if let Some(old)=unique.insert(a,identity){if old!=identity{return Err("E_EVIDENCE: procedures compared on different initial source/parser".into())}}
        if matrix.insert((a,strategy),row).is_some(){return Err("E_EVIDENCE: duplicate retake trial".into())}
    }
    if unique.values().map(|(draft,carry,_)|(*draft,*carry)).collect::<BTreeSet<_>>().len()!=cases.len(){return Err("E_EVIDENCE: equivalent source lineage twice".into())}
    let(mut all,mut some)=(true,false);let mut comparisons=Vec::new();
    for a in cases.keys(){
        let base=matrix[&(*a,BASE)];let next=matrix[&(*a,FOCUSED)];
        if base["controlReadbackDigest"]!=next["controlReadbackDigest"]{return Err("E_EVIDENCE: changed independent repaired interpretation".into())}
        let(ok,improved)=compare(base,next);all&=ok;some|=improved;
        comparisons.push(json!({"inputSha256":a,"nonRegressing":ok,"strictlyImproved":improved}));
    }
    let current=knowledge.pointer(operative::field(def,"pointer")?).ok_or("E_SCOPE: actual procedure field")?;
    let mut history=current["measurements"].as_array().ok_or("E_TYPE: actual retained history")?.clone();
    let seen=history.iter().filter_map(|r|r["id"].as_str()).map(str::to_owned).collect::<BTreeSet<_>>();let old=history.len();
    for((a,strategy),row)in matrix{
        let id=operative::digest("k02-causal-trial-observation/1",&json!([pd,receiver,a,strategy,row["selectedLiteralSha256"],row["actualRetakeReceiptDigest"]]))?;
        if !seen.contains(&id){let mut r=row.clone();r["id"]=json!(id);r["receiptSha256"]=json!(receipt);history.push(r);}
    }
    if history.len()==old{return Ok(json!([]))}
    let mut replacement=current.clone();replacement["measurements"]=json!(history);
    replacement["estimate"]=json!({"parameter":if all&&some{FOCUSED}else{BASE},"policyDigest":pd,"receiver":receiver,
        "hostPolicyKey":common::hash(&input["hostPolicyKey"])?,"comparisonPolicy":POLICY,"sourceWorks":cases.len(),
        "caseComparisons":comparisons,"allCasesNonRegressing":all,"atLeastOneStrictImprovement":some,"qualityAccepted":false});
    Ok(json!([{"field":field,"expected":current,"replacement":replacement}]))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn measured(opposing:u64,temporal:u64,access:u64,missing:u64,repaired:u64)->Value{
        json!({"comparison":{"remainingOpposingRelations":opposing,"remainingJointTemporalRelations":temporal,
            "remainingUnexplainedAccessChanges":access,"missingControlClaims":missing,"explicitlyRepaired":repaired,
            "unverifiedRemovedRelations":0,"newOpposingRelations":0,"newJointTemporalRelations":0,
            "newUnexplainedAccessChanges":0,"unverifiedRemovedAccessChanges":0,
            "missingUnrelatedClaimDigests":[],"newlyNegatedUnrelatedClaimDigests":[]},
            "actualComplete":true,"methodologyNoVerifiedRegression":true,"fixedComparator":true,"qualityAccepted":false})
    }
    #[test]fn no_aggregate_gain_can_hide_causal_or_methodology_regression(){
        let base=measured(2,2,1,1,2);
        let improvement=measured(2,1,1,0,3);
        assert_eq!(compare(&base,&improvement),(true,true));
        assert_eq!(compare(&base,&measured(0,0,2,0,8)),(false,false));
        let mut candidate=improvement.clone();candidate["methodologyNoVerifiedRegression"]=json!(false);
        assert_eq!(compare(&base,&candidate),(false,false));
        candidate=improvement.clone();candidate["comparison"]["unverifiedRemovedAccessChanges"]=json!(1);
        assert_eq!(compare(&base,&candidate),(false,false));
        candidate=improvement.clone();candidate["comparison"]["missingUnrelatedClaimDigests"]=json!(["actual"]);
        assert_eq!(compare(&base,&candidate),(false,false));
        assert_eq!(compare(&base,&base),(true,false));
    }
    #[test]fn actual_prior_source_roster_cannot_relabel_the_same_opening(){
        let q=json!({"sectionOrdinal":2,"opening":"a","previous":"a"});
        assert!(prior_source_digest(&q).is_ok());
        let bad=json!({"sectionOrdinal":2,"opening":"a","previous":"b"});
        assert!(prior_source_digest(&bad).is_err());
    }
}
