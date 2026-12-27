//! Produce concrete K02 event-order operands from the same complete,
//! source-bound acquired parser readback used by ordinary Writer.
//! Narrative chronology is not physical span order or causal dependence.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

pub(super) fn edge(claim:&Value)->Option<(&str,&str,&str)>{
    if claim["commitment"]!="asserted"||!claim["speaker"].is_null()||claim["atom"]["negative"]!=false{return None}
    let atom=&claim["atom"];
    let scope=atom["scope"].as_str().filter(|v|!v.is_empty())?;
    let args=atom["arguments"].as_array().filter(|v|v.len()==2)?;
    if args.iter().any(|r|r["type"]!="event"){return None}
    let a=args[0]["entity"].as_str().filter(|v|!v.is_empty())?;
    let z=args[1]["entity"].as_str().filter(|v|!v.is_empty())?;
    if a==z{return None}
    match atom["predicate"].as_str(){Some("before")=>Some((scope,a,z)),Some("after")=>Some((scope,z,a)),_=>None}
}

fn scope_key(tail:&str)->Option<String>{
    if tail.is_empty()||tail.contains('/'){return None}
    let mut result=String::new();let mut iter=tail.chars();
    while let Some(ch)=iter.next(){if ch=='~'{match iter.next(){Some('0')=>result.push('~'),Some('1')=>result.push('/'),_=>return None}}else{result.push(ch)}}
    Some(result)
}
pub(super) fn scoped_path(path:&str)->Option<String>{
    scope_key(path.strip_prefix("/writing/semantic/eventOrder/")?)
}
fn collect_condition(v:&Value,out:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    b.branch()?;
    if let Some(row)=v.get("procedure"){
        if row["trace"]["from"]=="native"{if let Some(scope)=row["trace"]["path"].as_str().and_then(scoped_path){out.insert(scope);}}
    }
    match v{
        Value::Array(a)=>for r in a{collect_condition(r,out,b)?},
        Value::Object(m)=>for r in m.values(){collect_condition(r,out,b)?},
        _=>{}
    }Ok(())
}
pub(super) fn requested(q:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if q["methodologyAdaptiveRevision"]!="native-verified/7"{return Ok(BTreeSet::new())}
    let mut out=BTreeSet::new();
    for row in q["knowledge"].as_array().into_iter().flatten(){
        if row["writtenPolicy"]["schema"]=="asterion.written-method-rules/7"{
            collect_condition(&row["writtenPolicy"]["rules"],&mut out,b)?;
        }
    }Ok(out)
}
pub(super) fn project(obs:&Value,scopes:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let mut found=BTreeMap::<String,BTreeMap<(String,String),Value>>::new();
    let mut bytes=0u64;
    for claim in obs["claims"].as_array().into_iter().flatten(){
        b.branch()?;
        let Some((scope,a,z))=edge(claim)else{continue};
        if !scopes.contains(scope){continue}
        let anchor=json!({"literalSha256":obs["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
        let key=(a.to_owned(),z.to_owned());let scoped=found.entry(scope.into()).or_default();
        if !scoped.contains_key(&key){
            let n=crate::native_program::value_bytes(&anchor,b.limits.memory_bytes,0)?;
            bytes=bytes.checked_add(n+(a.len()+z.len()+scope.len())as u64+512).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: exact acquired Methodology event graph")?;
            scoped.insert(key,anchor);
        }
    }
    let mut result=serde_json::Map::new();
    for(scope,edges)in found{
        let rows=edges.into_iter().map(|((before,after),source)|json!({"before":before,"after":after,"source":source})).collect::<Vec<_>>();
        result.insert(scope.clone(),json!({"schema":"asterion.writing-observed-event-order/1","scope":scope,
            "parserProgramDigest":obs["parserProgramDigest"],"literalSha256":obs["literalSha256"],
            "edges":rows,"canonicalTruth":false,"independentAcceptance":false}));
    }
    Ok(json!({"eventOrder":result}))
}

// A prior narrative relation may change only for an explicitly failed and
// then satisfied owner-authored direct semantic order rule. No inferred
// exception for generic qualitative requirements or compound conditions.
pub(super) fn repairs(q:&Value,old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<(String,String,String)>>{
    if q["methodologyAdaptiveRevision"]!="native-verified/7"{return Ok(BTreeSet::new())}
    let mut result=BTreeSet::new();
    for row in q["knowledge"].as_array().into_iter().flatten(){
        if row["writtenPolicy"]["schema"]!="asterion.written-method-rules/7"{continue}
        let read=|evidence:&Value|->Option<Value>{evidence["policies"].as_array()?.iter().find(|r|r["namespace"]==row["namespace"]&&r["revision"]==row["revision"]).cloned()};
        let(Some(a),Some(z))=(read(old),read(new))else{continue};
        if a["policyDigest"]!=z["policyDigest"]{continue}
        for rule in row["writtenPolicy"]["rules"].as_array().into_iter().flatten(){
            b.branch()?;
            if rule["kind"]!="constraint"||rule["condition"].as_object().is_none_or(|m|m.len()!=1){continue}
            let procedure=&rule["condition"]["procedure"];
            if procedure["trace"]["from"]!="native"{continue}
            let Some(scope)=procedure["trace"]["path"].as_str().and_then(scoped_path)else{continue};
            let(Some(before),Some(after))=(procedure["before"].as_str(),procedure["after"].as_str())else{continue};
            let status=|value:&Value,expected:&str|value["evaluation"]["trace"].as_array().is_some_and(|trace|trace.iter().any(|r|r["rule"]==rule["id"]&&r["status"]==expected));
            if status(&a,"not-satisfied")&&status(&z,"satisfied"){result.insert((scope,before.into(),after.into()));}
        }
    }Ok(result)
}

pub(super) fn preserve(q:&Value,before:&str,after:&str,old:Option<&Value>,new:Option<&Value>,old_evidence:&Value,new_evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    let allowed=repairs(q,old_evidence,new_evidence,b)?;
    if allowed.is_empty(){return super::revision::preserve(before,after,old,new,b)}
    let(Some(a),Some(z))=(old,new)else{return super::revision::preserve(before,after,old,new,b)};
    if a["parserProgramDigest"]!=z["parserProgramDigest"]{return super::revision::preserve(before,after,old,new,b)}
    let new_edges=z["claims"].as_array().into_iter().flatten().filter_map(edge).collect::<BTreeSet<_>>();
    let mut original=a.clone();let Some(claims)=original["claims"].as_array_mut()else{return super::revision::preserve(before,after,old,new,b)};
    let mut corrected=Vec::new();
    claims.retain(|claim|{
        let Some((scope,earlier,later))=edge(claim)else{return true};
        if allowed.contains(&(scope.into(),later.into(),earlier.into()))&&new_edges.contains(&(scope,later,earlier))&&!new_edges.contains(&(scope,earlier,later)){
            corrected.push(json!({"scope":scope,"previous":[earlier,later],"corrected":[later,earlier]}));false
        }else{true}
    });
    let count=claims.len();
    let mut result=if count==0&&!corrected.is_empty(){json!({"preserved":true,"basis":"only-exact-owner-authorized-order-claims-corrected","semanticQualityEstablished":false})}
        else{super::revision::preserve(before,after,Some(&original),new,b)?};
    if !corrected.is_empty(){result["ownerAuthorizedTemporalCorrections"]=json!(corrected);}
    Ok(result)
}

/// Re-open the exact retained E07 parser projection against the actual
/// output bytes in a separately opened K02 evaluator. This is a repeatable
/// evaluation conditioned on one shared acquired readback, not a second
/// independently learned interpretation of that output.
pub(super) fn reopen(literal:&str,observation:&Value,scope_rows:&Value,b:&mut Budget<'_>)->Result<Value>{
    use sha2::{Digest,Sha256};
    let sha=|v:&str|format!("{:x}",Sha256::digest(v.as_bytes()));
    let hex=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)));
    if observation["schema"]!="asterion.writing-narrative-observation/1"||observation["literalSha256"]!=sha(literal)||
        !hex(&observation["parserProgramDigest"])||observation["independentAcceptance"]!=false||observation["canonicalWrite"]!=false{
        return Err("E_INTEGRITY: exact retained acquired semantic readback".into())
    }
    let count=literal.chars().count().checked_add(1).ok_or("E_LIMIT: exact retained narrative scalar count")?;
    if (count as u64).checked_mul(8).is_none_or(|n|n>b.limits.memory_bytes/4){return Err("E_RESOURCE_EXHAUSTED: exact retained narrative scalar index".into())}
    b.charge(literal.len()as u64,0)?;
    let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
    for row in observation["claims"].as_array().ok_or("E_TYPE: actual retained acquired claims")?{
        b.branch()?;
        let span=row["span"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact retained claim scalar span")?;
        let a=span[0].as_u64().and_then(|n|usize::try_from(n).ok()).ok_or("E_SCOPE: retained semantic start")?;
        let z=span[1].as_u64().and_then(|n|usize::try_from(n).ok()).ok_or("E_SCOPE: retained semantic end")?;
        if a>=z||z>=bounds.len()||row["spanSha256"]!=sha(&literal[bounds[a]..bounds[z]])||!row["atom"].is_object(){
            return Err("E_INTEGRITY: retained acquired semantic span differs from actual literal".into())
        }
        let kind=row["commitment"].as_str().ok_or("E_TYPE: retained narrative commitment")?;
        if !matches!(kind,"asserted"|"quoted"|"hypothetical")||
            (kind=="quoted"&&!row["speaker"].as_str().is_some_and(|s|!s.is_empty()))||
            (kind!="quoted"&&!row["speaker"].is_null()){return Err("E_SCOPE: retained narrative commitment".into())}
        b.charge((bounds[z]-bounds[a])as u64,0)?;
    }
    let mut scopes=BTreeSet::new();
    for row in scope_rows.as_array().ok_or("E_TYPE: observed semantic scope roster")?{
        b.branch()?;
        let id=row.as_str().filter(|s|!s.is_empty()).ok_or("E_SCOPE: actual retained narrative scope")?;
        if !scopes.insert(id.to_owned()){return Err("E_INTEGRITY: duplicated retained narrative scope".into())}
    }
    project(observation,&scopes,b)
}

#[cfg(test)]mod tests{
    use super::*;
    use sha2::{Digest,Sha256};
    #[test]fn retained_acquired_semantic_projection_reopens_exact_unicode_bytes()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let literal="雪。Arrival came after departure.";
        let sha=|v:&str|format!("{:x}",Sha256::digest(v.as_bytes()));
        let mut obs=json!({"schema":"asterion.writing-narrative-observation/1","literalSha256":sha(literal),
            "parserProgramDigest":"d".repeat(64),"independentAcceptance":false,"canonicalWrite":false,"claims":[{
                "atom":{"predicate":"after","scope":"chapter","negative":false,"arguments":[
                    {"type":"event","entity":"arrival"},{"type":"event","entity":"departure"}]},
                "commitment":"asserted","speaker":null,"span":[0,literal.chars().count()],"spanSha256":sha(literal)}]});
        let scopes=json!(["chapter"]);
        let direct=project(&obs,&BTreeSet::from(["chapter".into()]),&mut b)?;
        let reopened=reopen(literal,&obs,&scopes,&mut b)?;
        assert_eq!(direct,reopened);
        assert_eq!(reopened["eventOrder"]["chapter"]["edges"][0]["before"],"departure");
        obs["claims"][0]["span"][0]=json!(1);
        assert!(reopen(literal,&obs,&scopes,&mut b).is_err());
        Ok(())
    }
}
