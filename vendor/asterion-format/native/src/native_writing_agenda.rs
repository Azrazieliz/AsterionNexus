//! Exact source-bound narrative continuity agenda. Opposing acquired readings
//! in the same explicit scope are unresolved literary questions, never
//! canonical contradictions or a mandate to undo a deliberate plot turn.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
struct Track{atom:Value,parser:Value,positive:Vec<Value>,negative:Vec<Value>}
pub(super) fn questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["independentAcceptance"]!=false||carriage["canonicalWrite"]!=false{return Ok(vec![])}
    let mut tracks=BTreeMap::<String,Track>::new();let mut retained=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let Some(section)=source["section"].as_u64()else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){continue}
            let mut neutral=claim["atom"].clone();
            if neutral["scope"].as_str().is_none_or(|s|s.is_empty())||neutral["predicate"].as_str().is_none_or(|s|s.is_empty())||
                neutral["arguments"].as_array().is_none_or(|a|a.is_empty()){continue}
            let Some(negative)=neutral.get("negative").and_then(Value::as_bool)else{continue};
            neutral.as_object_mut().unwrap().remove("negative");
            let key=operative::digest_metered("writing-same-scope-continuity-question/1",&json!({"atom":neutral,"parser":source["parserProgramDigest"]}),&mut|n|b.charge(n,0))?;
            if !tracks.contains_key(&key){
                let extent=crate::native_program::value_bytes(&neutral,b.limits.memory_bytes,0)?;
                retained=retained.checked_add(extent.saturating_add(1024)).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained narrative question memory")?;
            }
            let row=tracks.entry(key).or_insert_with(||Track{atom:neutral.clone(),parser:source["parserProgramDigest"].clone(),positive:vec![],negative:vec![]});
            if row.atom!=neutral||row.parser!=source["parserProgramDigest"]{return Err("E_INTEGRITY: narrative question digest changed".into())}
            let target=if negative{&mut row.negative}else{&mut row.positive};
            // Keep the earliest and most recent source anchors for each
            // polarity, not quadratic cross-section combinations.
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
            if target.first()==Some(&anchor)||target.last()==Some(&anchor){continue}
            if target.len()<2{target.push(anchor)}else{target[1]=anchor;}
        }
    }
    let mut result=Vec::new();
    for(key,row)in tracks{
        if row.positive.is_empty()||row.negative.is_empty(){continue}
        let sections=row.positive.iter().chain(&row.negative).filter_map(|a|a["section"].as_u64()).collect::<BTreeSet<_>>();
        if sections.len()<2{continue}
        let newest=*sections.last().unwrap();
        result.push(json!({"questionDigest":key,"typedScopedAtom":row.atom,"parserProgramDigest":row.parser,
            "positiveSourceAnchors":row.positive,"negativeSourceAnchors":row.negative,"latestSection":newest,
            "state":"unresolved-same-scope-opposing-acquired-assertions","intentionalPlotChangePossible":true,
            "canonicalContradictionEstablished":false}));
    }
    result.sort_by(|a,z|z["latestSection"].as_u64().cmp(&a["latestSection"].as_u64()).then(a["questionDigest"].as_str().cmp(&z["questionDigest"].as_str())));
    Ok(result)
}
pub(super) fn condition(mut capture:String,rows:&[Value],b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let mut admitted=Vec::new();let mut omitted=Vec::new();
    for row in rows{
        b.branch()?;
        let wire=serde_json::to_string(row)?;
        let header="\nUnresolved manuscript continuity question (reconcile or preserve an intentional ambiguity; follow the owner's direction):\n";
        let size=capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).ok_or("E_LIMIT: narrative continuity agenda extent")?;
        if size as u64<=b.limits.memory_bytes{
            let candidate=format!("{capture}{header}{wire}");
            if fits(&candidate,b)?{capture=candidate;admitted.push(row["questionDigest"].clone());continue}
        }
        omitted.push(row["questionDigest"].clone());
    }
    Ok((capture,json!({"schema":"asterion.writing-continuity-agenda/1","conditionedQuestions":admitted,"capacityPendingQuestions":omitted,
        "qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_same_scope_opposition_guides_actual_context_without_inventing_fact()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let claim=|negative:bool,scope:&str,commitment:&str|json!({"atom":{"predicate":"possesses","arguments":[{"entity":"Mira"},{"entity":"key"}],"scope":scope,"negative":negative},
            "commitment":commitment,"speaker":if commitment=="quoted"{json!("other")}else{Value::Null},"span":[0,4],"spanSha256":"span"});
        let source=|section:u64,claims:Vec<Value>|json!({"section":section,"literalSha256":format!("source{section}"),"parserProgramDigest":"same","claims":claims});
        let carriage=json!({"schema":"asterion.writing-narrative-carriage/1","independentAcceptance":false,"canonicalWrite":false,"sources":[
            source(1,vec![claim(false,"same-scene","asserted")]),
            source(2,vec![claim(true,"later-scene","asserted"),claim(true,"same-scene","quoted")]),
            source(3,vec![claim(true,"same-scene","asserted")])]});
        let rows=questions(&carriage,&mut b)?;assert_eq!(rows.len(),1);
        assert_eq!(rows[0]["positiveSourceAnchors"][0]["section"],1);assert_eq!(rows[0]["negativeSourceAnchors"][0]["section"],3);
        let (capture,receipt)=condition("owner direction".into(),&rows,&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("intentionalPlotChangePossible"));assert_eq!(receipt["conditionedQuestions"].as_array().unwrap().len(),1);
        let (unchanged,pending)=condition("owner direction".into(),&rows,&mut b,|_,_|Ok(false))?;
        assert_eq!(unchanged,"owner direction");assert_eq!(pending["capacityPendingQuestions"].as_array().unwrap().len(),1);Ok(())
    }
}
