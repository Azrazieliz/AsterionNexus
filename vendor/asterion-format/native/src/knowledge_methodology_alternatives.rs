//! Exact owner-enrolled nonvisual procedure trials. Alternative values modify
//! a single literal input of the already source-bound pure operation; they do
//! not replace an authored procedure, grant a new effect or assert creative
//! quality. Independent controls are exact external typed observations.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
pub(crate) const SCHEMA:&str="asterion.k02-independent-procedure-trials/1";
pub(crate) const CASE:&str="asterion.k02-procedure-input/1";
pub(crate) const CONTROL:&str="asterion.k02-procedure-control/1";
pub(crate) fn hash(v:&Value)->Result<&str>{
    let s=v.as_str().ok_or("E_EVIDENCE: exact procedure trial digest")?;
    let _:crate::neutral::Digest=s.parse()?;Ok(s)
}
fn scalar(v:&Value)->bool{v.is_boolean()||v.is_string()||v.as_f64().is_some_and(|x|x.is_finite())}
pub(crate) fn implementation_digest()->String{
    let mut sha=Sha256::new();
    sha.update(include_bytes!("knowledge_methodology_alternatives.rs"));
    sha.update(include_bytes!("native_methodology_bound_execution.rs"));
    format!("{:x}",sha.finalize())
}
pub(crate) fn policy_digest(policy:&Value)->Result<String>{
    // Signed decoded native JSON and Android wire may encode an exact
    // integral real as either 1.0 or 1. Preserve every literal Unicode byte,
    // but give mathematically identical safe integral representations the
    // same identity. This is not global source normalization.
    fn normalize(v:&Value)->Value{match v{
        Value::Array(a)=>Value::Array(a.iter().map(normalize).collect()),
        Value::Object(o)=>Value::Object(o.iter().map(|(k,v)|(k.clone(),normalize(v))).collect()),
        Value::Number(n)if n.is_f64()=>match n.as_f64(){
            Some(x)if x.fract()==0.&&x.abs()<=9007199254740991.=>json!(x as i64),_=>v.clone()},
        _=>v.clone()
    }}
    let mut sha=Sha256::new();sha.update(b"k02-procedure-trial-policy/1\0");
    sha.update(serde_json::to_vec(&normalize(policy))?);Ok(format!("{:x}",sha.finalize()))
}
pub(crate) fn value_equal(a:&Value,b:&Value)->Result<bool>{
    if a.is_number()&&b.is_number(){Ok(operative::contracts::exact_real_compare(a,b)?.is_some_and(|o|o.is_eq()))}
    else{Ok(a==b)}
}
pub(crate) fn scalar_role(v:&crate::operative::contracts::Role)->bool{
    v.shape.is_empty()&&matches!(v.native_type.as_str(),"native:number"|"native:real"|"native:integer"|"native:string"|"native:text"|"native:boolean"|"native:bool")
}
pub(crate) fn loss(policy:&Value,actual:&Value,desired:&Value)->Result<f64>{
    if !scalar(actual)||!scalar(desired){return Err("E_TYPE: actual complete scalar comparator".into())}
    match policy["metric"].as_str(){
        Some("exact-value")=>Ok(if value_equal(actual,desired)?{0.}else{1.}),
        Some("absolute-native-unit-error"|"absolute-observed-scalar-error")=>{
            // Integer ranges beyond exactly representable f64 cannot be
            // converted into a misleading measured physical error.
            let exact=|v:&Value|->Option<f64>{let x=v.as_f64().filter(|x|x.is_finite())?;
                if (v.is_i64()||v.is_u64())&&x.abs()>9007199254740991.{None}else{Some(x)}};
            let n=(exact(actual).ok_or("E_NUMERIC: exact native numeric comparator")?-exact(desired).ok_or("E_NUMERIC: exact native numeric comparator")?).abs();
            if n.is_finite(){Ok(n)}else{Err("E_NUMERIC: comparator overflow".into())}
        },_=>Err("E_SCOPE: authored native comparator".into())
    }
}
pub(crate) struct Policy<'a>{pub values:&'a [Value],pub cases:BTreeMap<&'a str,(&'a str,&'a str,&'a str)>,pub minimum:f64}
pub(crate) fn validate(p:&Value)->Result<Policy<'_>>{
    if p["schema"]!=SCHEMA||p["controlRole"]!="independent-held-out"||
        !matches!(p["consumer"].as_str(),Some("E03"|"E04"|"E05"|"E06"|"E07"))||
        !matches!(p["metric"].as_str(),Some("exact-value"|"absolute-native-unit-error"|"absolute-observed-scalar-error"))||
        p["baseline"].is_null()||!scalar(&p["baseline"])||
        p["application"]!="native-bound-procedure/literal" {return Err("E_SCOPE: exact source-owned procedure alternative policy".into())}
    for key in ["sourceSha256","contractFingerprint"]{hash(&p[key])?;}
    for key in ["step","operation","inputPort","outputPointer"]{operative::field(p,key)?;}
    if !p["outputPointer"].as_str().is_some_and(|s|s.starts_with('/')&&s.len()>1){return Err("E_TYPE: exact output projection".into())}
    let span=p["procedureSourceSpan"].as_array().filter(|a|a.len()==2).ok_or("E_TYPE: exact procedure span")?;
    if span[0].as_u64().zip(span[1].as_u64()).is_none_or(|(a,z)|a>=z){return Err("E_TYPE: procedure span".into())}
    let values=p["candidates"].as_array().filter(|v|v.len()>=2).ok_or("E_EVIDENCE: authored baseline and challenger")?;
    let mut baseline=false;
    for (i,v) in values.iter().enumerate(){if !scalar(v){return Err("E_TYPE: alternative must be a literal typed scalar".into())}
        for old in &values[..i]{if value_equal(v,old)?{return Err("E_TYPE: distinct alternative values".into())}}
        baseline|=value_equal(v,&p["baseline"])?;
    }
    if !baseline{return Err("E_SCOPE: authored baseline absent".into())}
    let minimum=p["minimumAbsoluteImprovement"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_TYPE: authored measurable improvement")?;
    let cases=case_roster(p)?;
    Ok(Policy{values,cases,minimum})
}
pub(crate) fn case_roster(p:&Value)->Result<BTreeMap<&str,(&str,&str,&str)>>{
    let teaching=p["teachingRoots"].as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: actual teaching roots")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    let roots=p["cases"].as_array().filter(|a|a.len()>=2).ok_or("E_EVIDENCE: independent held-out work pairs")?;
    let(mut cases,mut all,mut works)=(BTreeMap::new(),BTreeSet::new(),BTreeSet::new());
    for r in roots{let work=operative::field(r,"work")?;let a=hash(&r["inputSha256"])?;let z=hash(&r["controlSha256"])?;let lineage=hash(&r["independentWorkRoot"])?;
        if teaching.contains(a)||teaching.contains(z)||teaching.contains(lineage)||!all.insert(a)||!all.insert(z)||!all.insert(lineage)||!works.insert(work){return Err("E_EVIDENCE: disjoint typed held-out originals and work identities".into())}
        cases.insert(a,(z,work,lineage));
    }
    Ok(cases)
}
/// Admission ties an owner-authored policy to the actual exact signed written
/// source and a unique binding. The production receiver further checks the
/// actual signed native role and pure contract; omission means no trial.
pub(crate) fn validate_enrollment(knowledge:&Value,intent:&Value,p:&Value)->Result<()> {
    validate(p)?;
    let source=knowledge["writtenPolicy"]["source"].as_str().ok_or("E_SCOPE: actual authored written source")?;
    let hash=format!("{:x}",Sha256::digest(source.as_bytes()));
    if p["sourceSha256"]!=hash||intent["sourceRoot"]!=hash||intent["schema"]!="asterion.creator-authored-procedure-synthesis/3"{
        return Err("E_STALE: exact authored procedure source".into())
    }
    use crate::native_program::methodology_procedure as proc;
    let mut clauses=intent["procedures"].as_array().into_iter().flatten().filter(|v|v["procedureSourceSpan"]==p["procedureSourceSpan"]);
    let clause=clauses.next().ok_or("E_SCOPE: exact source procedure")?;
    if clauses.next().is_some(){return Err("E_SCOPE: ambiguous authored procedure".into())}
    let mut bound=clause["operationBindings"].as_array().into_iter().flatten().filter(|v|proc::bound_step(source,v)==p["step"].as_str());
    let stepped=bound.next().ok_or("E_SCOPE: authored native step binding")?;
    if bound.next().is_some()||stepped["operation"]!=p["operation"]{return Err("E_SCOPE: ambiguous or changed native step".into())}
    let mut inputs=stepped["arguments"].as_array().into_iter().flatten().filter(|v|v["port"]==p["inputPort"]);
    let literal=inputs.next().ok_or("E_SCOPE: exact literal input port")?;
    if inputs.next().is_some()||proc::witnessed(source,literal,"from")!=Some("literal")||
        !value_equal(&serde_json::from_str::<Value>(proc::witnessed(source,literal,"selector").ok_or("E_SCOPE: actual authored literal")?)?,&p["baseline"])?{
        return Err("E_SCOPE: changed authored baseline".into())
    }
    Ok(())
}
pub(crate) fn case_doc(raw:&str,sha:&str,schema:&str,work:&str,lineage:&str)->Result<Value>{
    if format!("{:x}",Sha256::digest(raw.as_bytes()))!=sha{return Err("E_INTEGRITY: exact sealed typed original".into())}
    let doc:Value=serde_json::from_str(raw)?;
    if doc["schema"]!=schema||doc["work"]!=work||doc["independentWorkRoot"]!=lineage{return Err("E_SCOPE: exact signed control identity".into())}
    Ok(doc)
}
pub(crate) fn candidate_index(values:&[Value],v:&Value)->Result<usize>{
    for(i,x)in values.iter().enumerate(){if value_equal(x,v)?{return Ok(i)}}Err("E_SCOPE: candidate outside authored policy".into())
}
/// Selection is tied to the *actual* signed current receiver. A receptor,
/// policy or source change falls back to the authored baseline, never a
/// previously measured unrelated setting.
pub(crate) fn selected<'a>(policy:&Value,estimate:&'a Value,receiver:&Value)->Result<Option<&'a Value>>{
    let p=validate(policy)?;
    if estimate["policyDigest"]!=policy_digest(policy)?||estimate["receiver"]!=*receiver||
        estimate["comparisonPolicy"]!="complete-typed-held-out-no-regression/1"||estimate["sourceWorks"].as_u64()!=Some(p.cases.len() as u64)||
        estimate["qualityAccepted"]!=false{return Ok(None)}
    candidate_index(p.values,&estimate["parameter"])?;
    candidate_index(p.values,&estimate["priorParameter"])?;
    if !value_equal(&estimate["parameter"],&policy["baseline"])?{
        if value_equal(&estimate["parameter"],&estimate["priorParameter"])?||estimate["improved"]!=true{return Ok(None)}
        let rows=estimate["comparisons"].as_array().ok_or("E_EVIDENCE: retained matched comparison")?;
        if rows.len()!=p.values.len(){return Ok(None)}
        let mut found=BTreeSet::new();
        for r in rows{
            let i=candidate_index(p.values,&r["parameter"])?;
            if !found.insert(i){return Ok(None)}
        }
        let chosen=rows.iter().find(|r|value_equal(&r["parameter"],&estimate["parameter"]).unwrap_or(false));
        if !chosen.is_some_and(|r|r["completeCases"].as_u64()==Some(p.cases.len() as u64)&&r["nonRegressing"]==true&&r["improved"]==true){
            return Ok(None)
        }
    }
    Ok(Some(&estimate["parameter"]))
}
pub(crate) fn changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    if profile!="K02"{return Err("E_SCOPE: K02 only".into())}
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let field=operative::field(input,"field")?;
    let receipt=hash(&input["receiptSha256"])?;
    let allowed=evidence.as_array().ok_or("E_EVIDENCE: exact trial originals")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    let def=knowledge["editableFields"].get(field).ok_or("E_SCOPE: exact owned field")?;
    let rule=&def["measurementLearning"];let policy=&rule["productionWitness"];
    if def["authority"]!=namespace||rule["kind"]!="methodology-outcome"||rule["units"]!="native-contract-output"||
        policy["sourceSha256"]!=format!("{:x}",Sha256::digest(knowledge["writtenPolicy"]["source"].as_str().ok_or("E_SCOPE: signed written source")?.as_bytes())){
        return Err("E_SCOPE: signed source-owned procedure trial control".into())
    }
    let p=validate(policy)?;
    if !allowed.contains(receipt)||p.cases.iter().any(|(a,(z,_,_))|!allowed.contains(a)||!allowed.contains(z)){
        return Err("E_EVIDENCE: complete original and receipt roster".into())
    }
    let receiver=&input["receiver"];
    for field in ["sha256","revision","closure","contractFingerprint","implementation"]{hash(&receiver[field])?;}
    if receiver["implementation"]!=implementation_digest()||receiver["profile"]!=policy["consumer"]||receiver["operation"]!=policy["operation"]||receiver["contractFingerprint"]!=policy["contractFingerprint"]||receiver["namespace"].as_str().is_none(){
        return Err("E_SCOPE: exact native receiver".into())
    }
    let current=knowledge.pointer(operative::field(def,"pointer")?).ok_or("E_SCOPE: actual retained parameter history")?;
    let prior=selected(policy,&current["estimate"],receiver)?.unwrap_or(&policy["baseline"]);
    let incumbent=candidate_index(p.values,prior)?;
    let rows=input["trials"].as_array().ok_or("E_EVIDENCE: actual matched typed matrix")?;
    if p.cases.len().checked_mul(p.values.len())!=Some(rows.len()) {return Err("E_EVIDENCE: incomplete candidate/case matrix".into())}
    let mut checked_controls=BTreeMap::<&str,Value>::new();
    let raw=input["controlOriginals"].as_object().ok_or("E_EVIDENCE: exact transient control originals")?;
    if raw.len()!=p.cases.len(){return Err("E_EVIDENCE: complete independent original controls".into())}
    for(a,(z,work,lineage))in &p.cases{
        let text=raw.get(*z).and_then(Value::as_str).ok_or("E_EVIDENCE: exact control original")?;
        b.charge(text.len() as u64,0)?;
        let doc=case_doc(text,z,CONTROL,work,lineage)?;
        if doc["resultPointer"]!=policy["outputPointer"]{return Err("E_EVIDENCE: mismatched signed control projection".into())}
        checked_controls.insert(*a,doc["desired"].clone());
    }
    let pd=policy_digest(policy)?;let mut matrix=BTreeMap::new();let mut controls=BTreeMap::<&str,Value>::new();let mut context_roots=BTreeMap::<&str,&str>::new();
    for r in rows{
        b.branch()?;let a=hash(&r["inputSha256"])?;let (z,work,lineage)=p.cases.get(a).ok_or("E_EVIDENCE: unknown independent case")?;
        if r["controlSha256"]!=*z||r["work"]!=*work||r["independentWorkRoot"]!=*lineage||r["receiver"]!=*receiver||r["policyDigest"]!=pd||
            !r["observedCompletion"].is_boolean()||r["validatedPure"]!=true||r["qualityAccepted"]!=false{return Err("E_EVIDENCE: actual typed source invocation".into())}
        for k in ["inputDigest","resultDigest","receiptDigest"]{hash(&r[k])?;}
        let complete=r["observedCompletion"]==true;
        if complete{hash(&r["consequenceDigest"])?;}else if !r["actual"].is_null(){return Err("E_EVIDENCE: incomplete candidate cannot assert a scalar result".into())}
        let measured=if complete{Some(loss(policy,&r["actual"],&r["desired"])?)}else{None};
        if !value_equal(&checked_controls[a],&r["desired"])?{return Err("E_EVIDENCE: actual comparator differs from exact independent control".into())}
        let context=hash(&r["baselineInputDigest"])?;
        if let Some(old)=context_roots.insert(a,context){if old!=context{return Err("E_EVIDENCE: unmatched typed case contexts".into())}}
        if let Some(old)=controls.insert(a,r["desired"].clone()){if !value_equal(&old,&r["desired"])?{return Err("E_EVIDENCE: unmatched target across candidates".into())}}
        let i=candidate_index(p.values,&r["parameter"])?;
        if matrix.insert((a,i),(r,measured)).is_some(){return Err("E_EVIDENCE: repeated candidate/case".into())}
    }
    if context_roots.values().copied().collect::<BTreeSet<_>>().len()!=p.cases.len(){return Err("E_EVIDENCE: same actual source inputs do not establish independent cases".into())}
    let mut best=incumbent;let mut best_mean=f64::INFINITY;let mut comparisons=Vec::new();
    for(i,v)in p.values.iter().enumerate(){
        let(mut nonregressing,mut improved,mut mean,mut completed)=(true,false,0.,0usize);
        for a in p.cases.keys(){let x=matrix[&(*a,i)].1;let old=matrix[&(*a,incumbent)].1;
            if let Some(value)=x{completed+=1;mean+=value/p.cases.len()as f64;}
            if let(Some(value),Some(previous))=(x,old){nonregressing&=value<=previous;improved|=previous-value>=p.minimum;}
            else{nonregressing=false;}
        }
        if !mean.is_finite(){return Err("E_NUMERIC: typed comparison mean".into())}
        if i!=incumbent&&nonregressing&&improved&&mean<best_mean{best=i;best_mean=mean;}
        comparisons.push(json!({"parameter":v,"meanObservedLoss":(completed==p.cases.len()).then_some(mean),
            "completeCases":completed,"nonRegressing":nonregressing,"improved":improved&&nonregressing}));
    }
    let mut history=current["measurements"].as_array().ok_or("E_TYPE: retained original history")?.clone();
    let seen=history.iter().filter_map(|r|r["id"].as_str()).map(str::to_owned).collect::<BTreeSet<_>>();
    let old_len=history.len();
    for((a,i),(r,x))in matrix{
        let id=operative::digest("k02-procedure-trial-observation/1",&json!([pd,receiver,a,p.values[i],r["resultDigest"]]))?;
        if !seen.contains(&id){history.push(json!({"id":id,"work":r["work"],"independentWorkRoot":r["independentWorkRoot"],"inputSha256":a,"controlSha256":r["controlSha256"],"parameter":p.values[i],
            "actual":r["actual"],"desired":r["desired"],"observedCompletion":r["observedCompletion"],"loss":x,"receiver":receiver,"policyDigest":pd,"receiptSha256":receipt,
            "receiptDigest":r["receiptDigest"],"resultDigest":r["resultDigest"],"consequenceDigest":r["consequenceDigest"],"qualityAccepted":false}));}
    }
    if history.len()==old_len{return Ok(json!([]))}
    let mut replacement=current.clone();replacement["measurements"]=json!(history);
    // If another observation cannot improve an already qualified
    // incumbent, retain its actual predecessor comparison instead of
    // replacing it with a new self-comparison that cannot prove selection.
    if best==incumbent&&selected(policy,&current["estimate"],receiver)?.is_some()&&!value_equal(prior,&policy["baseline"])?{
        return Ok(json!([{"field":field,"expected":current,"replacement":replacement}]))
    }
    replacement["estimate"]=json!({"parameter":p.values[best],"priorParameter":prior,"receiver":receiver,"policyDigest":pd,
        "comparisonPolicy":"complete-typed-held-out-no-regression/1","hostPolicyKey":hash(&input["hostPolicyKey"])?,"sourceWorks":p.cases.len(),"improved":best!=incumbent,
        "comparisons":comparisons,"qualityAccepted":false});
    Ok(json!([{"field":field,"expected":current,"replacement":replacement}]))
}

#[cfg(test)]
mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn fixture()->(Value,Value,Value){
        let sha=|v:&str|format!("{:x}",Sha256::digest(v.as_bytes()));
        let source="An actual source literal";
        let receiver=json!({"profile":"E04","namespace":"native","revision":"1".repeat(64),"sha256":"2".repeat(64),"closure":"3".repeat(64),
            "contractFingerprint":"4".repeat(64),"operation":"produce/animation","implementation":implementation_digest()});
        let mut cases=Vec::new();let mut controls=serde_json::Map::new();let mut roots=vec!["5".repeat(64)];
        for(i,lineage)in ["6".repeat(64),"7".repeat(64)].into_iter().enumerate(){
            let work=format!("case-{i}");let a=sha(&format!("source-{i}"));
            let control=json!({"schema":CONTROL,"work":work,"independentWorkRoot":lineage,"resultPointer":"/state/count","desired":24}).to_string();
            let z=sha(&control);controls.insert(z.clone(),json!(control));roots.extend([a.clone(),z.clone()]);
            cases.push(json!({"work":work,"inputSha256":a,"controlSha256":z,"independentWorkRoot":lineage}));
        }
        let policy=json!({"schema":SCHEMA,"application":"native-bound-procedure/literal","controlRole":"independent-held-out","consumer":"E04",
            "sourceSha256":sha(source),"procedureSourceSpan":[0,1],"step":"render","operation":"produce/animation",
            "contractFingerprint":"4".repeat(64),"inputPort":"frameRate","baseline":20,"candidates":[20,24,30],"outputPointer":"/state/count",
            "metric":"absolute-observed-scalar-error","minimumAbsoluteImprovement":1,"teachingRoots":["8".repeat(64)],"cases":cases});
        let p=policy_digest(&policy).unwrap();let mut rows=Vec::new();
        for (i,c) in policy["cases"].as_array().unwrap().iter().enumerate(){
            for (j,actual)in [20,24,30].into_iter().enumerate(){
                rows.push(json!({"inputSha256":c["inputSha256"],"controlSha256":c["controlSha256"],"work":c["work"],"independentWorkRoot":c["independentWorkRoot"],
                    "receiver":receiver,"policyDigest":p,"parameter":actual,"actual":actual,"desired":24,"observedCompletion":true,"validatedPure":true,"qualityAccepted":false,
                    "baselineInputDigest":format!("{:064x}",10+i),"inputDigest":format!("{:064x}",20+i*3+j),
                    "resultDigest":format!("{:064x}",30+i*3+j),"receiptDigest":format!("{:064x}",40+i*3+j),"consequenceDigest":format!("{:064x}",50+i*3+j)}));
            }
        }
        let knowledge=json!({"writtenPolicy":{"source":source},"setting":{"estimate":null,"measurements":[]},"editableFields":{"clock":{"authority":"owner","pointer":"/setting",
            "measurementLearning":{"kind":"methodology-outcome","units":"native-contract-output","productionWitness":policy}}}});
        let request=json!({"schema":SCHEMA,"knowledgeNamespace":"owner","field":"clock","receiver":receiver,"receiptSha256":"5".repeat(64),
            "hostPolicyKey":"9".repeat(64),"trials":rows,"controlOriginals":controls});
        (knowledge,request,json!(roots))
    }
    #[test]fn measured_complete_matrix_and_exact_control_independence()->Result<()>{
        let(k,mut q,evidence)=fixture();let stop=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&stop);
        let change=changes("K02",&k,&q,&evidence,&mut b)?;
        let state=&change[0]["replacement"];assert_eq!(state["estimate"]["parameter"],24);
        assert_eq!(state["measurements"].as_array().unwrap().len(),6);
        let policy=&k["editableFields"]["clock"]["measurementLearning"]["productionWitness"];
        assert_eq!(selected(policy,&state["estimate"],&q["receiver"])?,Some(&json!(24)));
        q["trials"][4]["actual"]=json!(30);
        assert_eq!(changes("K02",&k,&q,&evidence,&mut b)?[0]["replacement"]["estimate"]["parameter"],20);
        q["trials"][4]["actual"]=Value::Null;q["trials"][4]["observedCompletion"]=json!(false);
        assert_eq!(changes("K02",&k,&q,&evidence,&mut b)?[0]["replacement"]["estimate"]["parameter"],20);
        q["trials"][4]["desired"]=json!(30);
        assert!(changes("K02",&k,&q,&evidence,&mut b).is_err());
        let(_,mut q,evidence)=fixture();
        for i in 3..6{q["trials"][i]["baselineInputDigest"]=q["trials"][0]["baselineInputDigest"].clone();}
        assert!(changes("K02",&k,&q,&evidence,&mut b).is_err());
        Ok(())
    }
    #[test]fn exact_literal_wire_identity_preserves_unicode_and_integral_real()->Result<()>{
        assert_eq!(policy_digest(&json!({"n":1.0}))?,policy_digest(&json!({"n":1}))?);
        assert_ne!(policy_digest(&json!({"s":"é"}))?,policy_digest(&json!({"s":"é"}))?);
        Ok(())
    }
}
