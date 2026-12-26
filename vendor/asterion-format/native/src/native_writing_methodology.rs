//! Enact exact reopened written K02 policies during ordinary E07 writing.
//! Only observed textual facts and owner-selected creative context are
//! measured. A rule with unobserved meaning remains unknown, and a draft is
//! never automatically vetoed or assigned artistic quality.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use unicode_segmentation::UnicodeSegmentation;

struct Policy<'a>{row:&'a Value,policy:&'a Value,source:&'a str}
fn digest(s:&str)->String{format!("{:x}",Sha256::digest(s.as_bytes()))}
fn policies<'a>(q:&'a Value,b:&mut Budget<'_>)->Result<Vec<Policy<'a>>>{
    let Some(rows)=q.get("knowledge")else{return Ok(Vec::new());};
    let rows=rows.as_array().ok_or("E_TYPE: exact Writing Knowledge roster")?;
    let mut ids=BTreeSet::new();let mut result=Vec::new();
    for row in rows{
        b.branch()?;let Some(policy)=row.get("writtenPolicy")else{continue;};
        let namespace=operative::field(row,"namespace")?;
        if row["profile"]!="K02"||!ids.insert(namespace){return Err("E_SCOPE: exact independent written Methodology".into());}
        for key in ["revision","sha256","manifestChunk","writtenSourceSha256"]{
            let value=operative::field(row,key)?;
            if value.len()!=64||!value.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)){
                return Err("E_INTEGRITY: exact written Methodology source pin".into());
            }
        }
        let source=operative::field(policy,"source")?;b.charge(source.len()as u64,0)?;
        if row["writtenSourceSha256"]!=digest(source){return Err("E_INTEGRITY: actual written Methodology source changed".into());}
        result.push(Policy{row,policy,source});
    }Ok(result)
}
fn case(q:&Value)->Result<Value>{
    let mut actual=json!({"mode":q["mode"]});
    if let Some(context)=q.get("writingContext"){
        if !context.is_object(){return Err("E_TYPE: actual Writing context".into());}
        for key in ["kind","phase"]{if let Some(value)=context.get(key){
            let text=value.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: observed Writing context label")?;
            actual[key]=json!(text);
        }}
        for key in ["sectionOrdinal","sections"]{if let Some(value)=context.get(key){
            actual[key]=json!(value.as_u64().filter(|v|*v>0).ok_or("E_RANGE: actual Writing section context")?);
        }}
        if actual["sectionOrdinal"].as_u64().zip(actual["sections"].as_u64()).is_some_and(|(i,n)|i>n){return Err("E_RANGE: Writing section exceeds its plan".into());}
        if let Some(genres)=context.get("genres"){
            let rows=genres.as_array().ok_or("E_TYPE: owner-selected Writing genres")?;
            let mut selected=BTreeMap::new();for row in rows{
                let name=row.as_str().filter(|v|!v.trim().is_empty()).ok_or("E_TYPE: owner genre")?;
                selected.insert(name,true);
            }
            actual["genres"]=genres.clone();actual["genreFlags"]=json!(selected);actual["genreCount"]=json!(rows.len());
        }
    }
    Ok(json!({"writing":actual}))
}
fn metrics(text:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge((text.len()as u64).checked_mul(12).ok_or("E_LIMIT: actual Writing observation work")?,0)?;
    let mut lines=0usize;let mut nonempty=0usize;let mut paragraphs=0usize;let mut inside=false;
    for line in text.lines(){
        b.check()?;lines+=1;
        if line.trim().is_empty(){inside=false;}else{nonempty+=1;if !inside{paragraphs+=1;inside=true;}}
    }
    let count= text.unicode_words().count();
    Ok(json!({"utf8Bytes":text.len(),"unicodeScalars":text.chars().count(),"graphemes":text.graphemes(true).count(),
        "wordCount":count,"lineCount":lines,"nonemptyLines":nonempty,"paragraphCount":paragraphs,
        "lineBreakCount":text.bytes().filter(|&v|v==b'\n').count()}))
}
fn known_native(path:&str)->bool{
    matches!(path,"/writing/text"|"/text"|"/writing/metrics/utf8Bytes"|"/writing/metrics/unicodeScalars"|
        "/writing/metrics/graphemes"|"/writing/metrics/wordCount"|"/writing/metrics/lineCount"|
        "/writing/metrics/nonemptyLines"|"/writing/metrics/paragraphCount"|"/writing/metrics/lineBreakCount"|
        "/wordCount"|"/lineCount"|"/paragraphCount")
}
fn known_case(path:&str)->bool{
    matches!(path,"/writing/mode"|"/writing/kind"|"/writing/phase"|"/writing/sectionOrdinal"|"/writing/sections"|"/writing/genreCount")||
        path.starts_with("/writing/genreFlags/")||path.starts_with("/writing/genres/")
}
fn relevant(value:&Value,b:&mut Budget<'_>)->Result<bool>{
    b.charge(1,0)?;
    match value{
        Value::Object(rows)=>{
            if let Some(path)=value["path"].as_str(){
                if match value["from"].as_str(){Some("native")=>known_native(path),Some("case")=>known_case(path),_=>false}{return Ok(true);}
            }
            for child in rows.values(){if relevant(child,b)?{return Ok(true);}}Ok(false)
        },
        Value::Array(rows)=>{for child in rows{if relevant(child,b)?{return Ok(true);}}Ok(false)},
        _=>Ok(false)
    }
}
/// Actual complete source spans only. Preserve the owner's full brief and
/// selected continuity before trying Methodology guidance; never chop a
/// rule or assume an unrelated technical policy is a writing instruction.
pub(super) fn condition_capture(q:&Value,base:String,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let policies=policies(q,b)?;if policies.is_empty(){return Ok((base,Value::Null));}
    let case=case(q)?;
    let mut capture=base;let mut receipts=Vec::new();let mut added=BTreeSet::<(&str,usize,usize)>::new();
    let outline=case["writing"]["phase"]=="outline";
    for policy in policies{
        // Re-use the exact authored byte-span evaluator with only known
        // case observations. Case exemptions are not instructions.
        let prior=crate::knowledge_native::evaluate_written_policy(policy.policy,&case,&Value::Null,b)?;
        let rows=policy.policy["rules"].as_array().ok_or("E_TYPE: exact written rules")?;
        let statuses=prior["trace"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_INTEGRITY: written Methodology trace")?;
        for (row,status) in rows.iter().zip(statuses){
            b.branch()?;
            let rule=operative::field(row,"id")?;
            if status["rule"]!=rule{return Err("E_INTEGRITY: written Methodology rule trace shifted".into());}
            let mut state="no-observed-writing-operand";
            let relevant=relevant(&row["condition"],b)?;
            let start=usize::try_from(row["span"]["startByte"].as_u64().ok_or("E_EVIDENCE: exact Methodology rule byte start")?)?;
            let end=usize::try_from(row["span"]["endByte"].as_u64().ok_or("E_EVIDENCE: exact Methodology rule byte end")?)?;
            let span=policy.source.get(start..end).ok_or("E_EVIDENCE: exact Methodology rule source span")?;
            if outline{state="deferred-to-actual-manuscript";}
            else if status["status"]=="exempt"{state="authored-case-exemption";}
            else if relevant{
                let source=operative::field(policy.row,"writtenSourceSha256")?;
                if added.contains(&(source,start,end)){state="already-conditioned-exact-span";}
                else{
                    let separator="\nSelected authored Methodology:\n";
                    let extent=capture.len().checked_add(separator.len()).and_then(|n|n.checked_add(span.len())).ok_or("E_LIMIT: exact writing guidance bytes")?;
                    if extent as u64>b.limits.memory_bytes{state="actual-context-capacity-pending";}
                    else{
                        let mut candidate=String::with_capacity(extent);candidate.push_str(&capture);candidate.push_str(separator);candidate.push_str(span);
                        if fits(&candidate,b)?{capture=candidate;added.insert((source,start,end));state="conditioned-exact-source-span";}
                        else{state="actual-context-capacity-pending";}
                    }
                }
            }
            receipts.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"sha256":policy.row["sha256"],
                "sourceSha256":policy.row["writtenSourceSha256"],"rule":rule,"span":row["span"],"spanSha256":digest(span),"state":state}));
        }
    }
    Ok((capture,json!(receipts)))
}
/// Native actual-output measurements and exact source-anchored rule trace.
/// The source policy itself was reopened from the selected signed K02 by
/// the host. This is the same native evaluator used by its ordinary
/// written Laboratory operation, not a second learned interpretation.
pub(super) fn evaluate_output(q:&Value,literal:&str,guidance:Value,b:&mut Budget<'_>)->Result<Value>{
    let policies=policies(q,b)?;if policies.is_empty(){return Ok(Value::Null);}
    let case=case(q)?;
    if case["writing"]["phase"]=="outline"{return Ok(json!({"schema":"asterion.writing-methodology-observation/1",
        "state":"deferred-to-actual-manuscript","literalSha256":digest(literal),"qualityAccepted":false,"canonicalWrite":false}));}
    let resident=(literal.len()as u64).checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: written observation workspace")?;
    if resident>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact written observation workspace".into());}
    let facts=metrics(literal,b)?;
    let native=json!({"writing":{"text":literal,"metrics":facts},"text":literal,
        "wordCount":facts["wordCount"],"lineCount":facts["lineCount"],"paragraphCount":facts["paragraphCount"]});
    let mut results=Vec::new();
    for policy in policies{
        b.branch()?;
        let evaluated=crate::knowledge_native::evaluate_written_policy(policy.policy,&case,&native,b)?;
        results.push(json!({"namespace":policy.row["namespace"],"revision":policy.row["revision"],"sha256":policy.row["sha256"],
            "manifestChunk":policy.row["manifestChunk"],"writtenSourceSha256":policy.row["writtenSourceSha256"],
            "policyDigest":operative::digest_metered("writing-authored-methodology-policy/1",policy.policy,&mut|n|b.charge(n,0))?,
            "evaluation":evaluated}));
    }
    Ok(json!({"schema":"asterion.writing-methodology-observation/1","literalSha256":digest(literal),"case":case,
        "observedFacts":facts,"wordBoundary":"unicode-segmentation","scope":"actual literal and selected owner context, not inferred narrative semantics",
        "guidance":guidance,"policies":results,"qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false}))
}

#[cfg(test)]mod tests{
    use super::*;
    fn request()->Value{
        let text="Use exactly two lines. Prefer a short passage. Preserve the narrative meaning.";
        let lines="Use exactly two lines.";
        let preference="Prefer a short passage.";
        let narrative="Preserve the narrative meaning.";
        let span=|s:&str|{let start=text.find(s).unwrap();json!({"startByte":start,"endByte":start+s.len()})};
        let policy=json!({"schema":"asterion.written-method-rules/6","source":text,"rules":[
            {"id":"line-rule","kind":"constraint","span":span(lines),"condition":{"from":"native","path":"/writing/metrics/lineCount","op":"eq","value":2}},
            {"id":"short","kind":"preference","span":span(preference),"condition":{"from":"native","path":"/writing/metrics/wordCount","op":"le","value":2}},
            {"id":"meaning","kind":"constraint","span":span(narrative),"condition":{"from":"native","path":"/writing/facts/preservedMeaning","op":"eq","value":true}}
        ]});
        json!({"mode":"open","writingContext":{"kind":"light-novel","genres":["Fantasy"],"sectionOrdinal":1,"sections":1,"phase":"production"},
            "knowledge":[{"profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
                "writtenSourceSha256":digest(text),"writtenPolicy":policy}]})
    }
    #[test]fn authored_methodology_conditions_actual_output_and_never_guesses_or_vetoes()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);let q=request();
        let base="Write an original fantasy scene.".to_owned();
        let (capture,guide)=condition_capture(&q,base.clone(),&mut b,|s,_|Ok(s.len()<90))?;
        assert!(capture.starts_with(&base));assert!(capture.contains("Use exactly two lines."));
        assert!(!capture.contains("Preserve the narrative meaning."));
        assert_eq!(guide[0]["state"],"conditioned-exact-source-span");
        assert_eq!(guide[1]["state"],"actual-context-capacity-pending");assert_eq!(guide[2]["state"],"no-observed-writing-operand");
        let text="Moon rises.\nWind turns.";
        let actual=evaluate_output(&q,text,guide,&mut b)?;
        let trace=&actual["policies"][0]["evaluation"]["trace"];
        assert_eq!(trace[0]["status"],"satisfied");assert_eq!(trace[1]["status"],"not-satisfied");
        assert_eq!(trace[2]["status"],"insufficient-observation");
        assert_eq!(actual["literalSha256"],digest(text));assert_eq!(actual["observedFacts"]["wordCount"],4);
        assert_eq!(actual["policies"][0]["evaluation"]["constraintsSatisfied"],false);
        assert_eq!(actual["outputVetoed"],false);assert_eq!(actual["qualityAccepted"],false);
        let mut outline=q.clone();outline["writingContext"]["phase"]=json!("outline");
        let (_,guide)=condition_capture(&outline,base.clone(),&mut b,|_,_|Ok(true))?;
        assert_eq!(guide[0]["state"],"deferred-to-actual-manuscript");
        assert_eq!(evaluate_output(&outline,"plan",guide,&mut b)?["state"],"deferred-to-actual-manuscript");
        let mut invalid=q;invalid["knowledge"][0]["writtenPolicy"]["source"]=json!("different bytes");
        assert!(condition_capture(&invalid,base,&mut b,|_,_|Ok(true)).is_err());
        Ok(())
    }
}
