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
/// Narrative perspectives remain source-bound and disjoint. A speaker's
/// attributed assertion is not narrator truth, and different perspectives
/// can be deliberately incompatible (mystery, unreliable narration, etc.).
struct Viewpoint{speaker:Value,commitment:Value,positive:Option<Value>,negative:Option<Value>}
struct Perspective{atom:Value,parser:Value,views:BTreeMap<String,Viewpoint>}
pub(super) fn perspective_questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["independentAcceptance"]!=false||carriage["canonicalWrite"]!=false{return Ok(vec![])}
    let mut tracks=BTreeMap::<String,Perspective>::new();let mut retained=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let Some(section)=source["section"].as_u64()else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            let kind=&claim["commitment"];let speaker=&claim["speaker"];
            if !(kind=="quoted"&&speaker.as_str().is_some_and(|s|!s.is_empty())||kind=="asserted"&&speaker.is_null()){continue}
            let mut atom=claim["atom"].clone();
            if atom["scope"].as_str().is_none_or(str::is_empty)||atom["predicate"].as_str().is_none_or(str::is_empty)||
                atom["arguments"].as_array().is_none_or(Vec::is_empty){continue}
            let Some(negative)=atom["negative"].as_bool()else{continue};
            atom.as_object_mut().unwrap().remove("negative");
            let parser=&source["parserProgramDigest"];
            let key=operative::digest_metered("writing-perspective-question/1",&json!({"atom":atom,"parser":parser}),&mut|n|b.charge(n,0))?;
            let view=operative::digest_metered("writing-source-perspective/1",&json!({"speaker":speaker,"commitment":kind}),&mut|n|b.charge(n,0))?;
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
            let additional=if let Some(track)=tracks.get(&key){
                if track.views.contains_key(&view){0}else{crate::native_program::value_bytes(speaker,b.limits.memory_bytes,0)?.saturating_add(1024)}
            }else{crate::native_program::value_bytes(&atom,b.limits.memory_bytes,0)?.saturating_add(crate::native_program::value_bytes(speaker,b.limits.memory_bytes,0)?).saturating_add(2048)};
            retained=retained.checked_add(additional).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: narrative perspective memory")?;
            let track=tracks.entry(key).or_insert_with(||Perspective{atom:atom.clone(),parser:parser.clone(),views:BTreeMap::new()});
            if track.atom!=atom||track.parser!=*parser{return Err("E_INTEGRITY: narrative perspective digest changed".into())}
            let record=track.views.entry(view).or_insert_with(||Viewpoint{speaker:speaker.clone(),commitment:kind.clone(),positive:None,negative:None});
            if record.speaker!=*speaker||record.commitment!=*kind{return Err("E_INTEGRITY: narrative speaker digest changed".into())}
            let slot=if negative{&mut record.negative}else{&mut record.positive};
            if slot.as_ref().is_none_or(|old|old["section"].as_u64().unwrap_or(0)<=section){*slot=Some(anchor);}
        }
    }
    let mut result=Vec::new();
    for(key,track)in tracks{
        b.charge(track.views.len() as u64+1,0)?;
        if track.views.len()<2||!track.views.values().any(|v|v.commitment=="quoted"){continue}
        let positive=track.views.values().filter(|v|v.positive.is_some()).count();
        let negative=track.views.values().filter(|v|v.negative.is_some()).count();
        let both=track.views.values().filter(|v|v.positive.is_some()&&v.negative.is_some()).count();
        // Count only different source perspectives: no quadratic pair list.
        if (positive as u128)*(negative as u128)<=both as u128{continue}
        let mut latest=0u64;let mut views=Vec::new();
        for(_,v)in track.views{
            if v.positive.is_none()&&v.negative.is_none(){continue}
            for anchor in v.positive.iter().chain(&v.negative){latest=latest.max(anchor["section"].as_u64().unwrap_or(0))}
            views.push(json!({"speaker":v.speaker,"commitment":v.commitment,"positiveAnchor":v.positive,"negativeAnchor":v.negative}));
        }
        result.push(json!({"questionDigest":key,"typedScopedAtom":track.atom,"parserProgramDigest":track.parser,"latestSection":latest,
            "state":"opposing-acquired-narrative-perspectives","viewpoints":views,"attributedSpeechIsNotNarratorTruth":true,
            "intentionalPerspectiveConflictPossible":true,"canonicalContradictionEstablished":false}));
    }
    result.sort_by(|a,z|z["latestSection"].as_u64().cmp(&a["latestSection"].as_u64()).then(a["questionDigest"].as_str().cmp(&z["questionDigest"].as_str())));
    Ok(result)
}
pub(super) fn combined_questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut rows=questions(carriage,b)?;rows.extend(perspective_questions(carriage,b)?);
    rows.sort_by(|a,z|z["latestSection"].as_u64().cmp(&a["latestSection"].as_u64()).then(a["questionDigest"].as_str().cmp(&z["questionDigest"].as_str())));
    Ok(rows)
}
#[path="native_writing_events.rs"]mod events;
pub(super) fn event_questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut rows=combined_questions(carriage,b)?;rows.extend(events::questions(carriage,b)?);
    rows.sort_by(|a,z|z["latestSection"].as_u64().cmp(&a["latestSection"].as_u64()).then(a["questionDigest"].as_str().cmp(&z["questionDigest"].as_str())));
    Ok(rows)
}
#[path="native_writing_event_recall.rs"]mod event_recall;
pub(super) fn focused_questions(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut rows=combined_questions(carriage,b)?;
    rows.extend(events::questions_policy(carriage,true,b)?);
    Ok(rows)
}
pub(super) fn focused_condition(capture:String,rows:&[Value],carriage:&Value,b:&mut Budget<'_>,
    fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    event_recall::condition(capture,rows,carriage,b,fits)
}
#[path="native_writing_goals.rs"]mod goals;
pub(super) fn goal_condition(capture:String,rows:&[Value],carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let (capture,goal_receipt)=goals::condition(capture,carriage,b,&mut fits)?;
    let (capture,mut receipt)=event_recall::condition(capture,rows,carriage,b,fits)?;
    receipt["characterObjectiveRecall"]=goal_receipt;
    Ok((capture,receipt))
}
#[path="native_writing_access.rs"]mod access;
pub(super) fn access_condition(capture:String,rows:&[Value],carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    // Preserve the existing admitted objective and event guidance first.
    // Add complete speaker-access context within the remaining actual
    // tokenizer grant rather than evicting established continuity evidence.
    let (capture,mut receipt)=goal_condition(capture,rows,carriage,b,&mut fits)?;
    let (capture,access_receipt)=access::condition(capture,carriage,b,fits)?;
    receipt["characterInformationAccess"]=access_receipt;Ok((capture,receipt))
}
#[path="native_writing_relational_recall.rs"]mod relational_recall;
pub(super) fn relational_condition(capture:String,rows:&[Value],carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    // The open acquired relation graph drives initial context rather than a
    // fixed vocabulary of goals, actions or speaker terms. Retain the old
    // specialized agenda afterwards where the actual encoder still fits it.
    let (capture,relations)=relational_recall::condition(capture,carriage,b,&mut fits)?;
    let (capture,mut receipt)=access_condition(capture,rows,carriage,b,fits)?;
    receipt["openRelationalRecall"]=relations;
    Ok((capture,receipt))
}
pub(super) fn condition(mut capture:String,rows:&[Value],b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let mut admitted=Vec::new();let mut omitted=Vec::new();let mut perspectives=Vec::new();let mut event_graphs=Vec::new();
    for row in rows{
        b.branch()?;
        let wire=serde_json::to_string(row)?;
        let header=if row["state"]=="opposing-acquired-narrative-perspectives"{
            "\nDistinct attributed perspectives on the same manuscript matter (preserve the speaker-specific knowledge or deliberate disagreement; follow the owner's direction):\n"
        }else if row["state"]=="source-scoped-event-order-and-dependency"{
            "\nEarlier acquired event relationships in one exact narrative scope. Preserve causal dependencies and explicit temporal order, not the presentation order; nonlinear chronology or unresolved cycles may be deliberate. Follow the owner's direction:\n"
        }else{"\nUnresolved manuscript continuity question (reconcile or preserve an intentional ambiguity; follow the owner's direction):\n"};
        let size=capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).ok_or("E_LIMIT: narrative continuity agenda extent")?;
        if size as u64<=b.limits.memory_bytes{
            let candidate=format!("{capture}{header}{wire}");
            if fits(&candidate,b)?{capture=candidate;admitted.push(row["questionDigest"].clone());if row["state"]=="opposing-acquired-narrative-perspectives"{perspectives.push(row["questionDigest"].clone());}
                if row["state"]=="source-scoped-event-order-and-dependency"{event_graphs.push(row["questionDigest"].clone());}continue}
        }
        omitted.push(row["questionDigest"].clone());
    }
    let mut receipt=json!({"schema":"asterion.writing-continuity-agenda/1","conditionedQuestions":admitted,"capacityPendingQuestions":omitted,
        "qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false});
    if !perspectives.is_empty(){receipt["conditionedPerspectiveQuestions"]=json!(perspectives);}
    if !event_graphs.is_empty(){receipt["conditionedEventGraphs"]=json!(event_graphs);}
    Ok((capture,receipt))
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
    #[test]fn opposed_character_perspectives_remain_attributed_and_condition_continuation()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let claim=|negative:bool,scope:&str,kind:&str,speaker:Value|json!({
            "atom":{"predicate":"opened","arguments":[{"entity":"vault","type":"object"}],"scope":scope,"negative":negative},
            "commitment":kind,"speaker":speaker,"span":[1,9],"spanSha256":"span"});
        let source=|section:u64,claims:Vec<Value>|json!({"section":section,"literalSha256":format!("s{section}"),"parserProgramDigest":"same","claims":claims});
        let carriage=json!({"schema":"asterion.writing-narrative-carriage/1","independentAcceptance":false,"canonicalWrite":false,"sources":[
            source(1,vec![claim(false,"night","quoted",json!("Mira"))]),
            source(2,vec![claim(true,"night","quoted",json!("Ivo")),claim(false,"day","quoted",json!("Ivo"))]),
            source(3,vec![claim(false,"night","hypothetical",Value::Null),claim(false,"night","asserted",Value::Null)])]});
        assert!(questions(&carriage,&mut b)?.is_empty());
        let rows=combined_questions(&carriage,&mut b)?;assert_eq!(rows.len(),1);
        assert_eq!(rows[0]["viewpoints"].as_array().unwrap().len(),3);
        assert_eq!(rows[0]["canonicalContradictionEstablished"],false);
        assert!(rows[0]["viewpoints"].as_array().unwrap().iter().any(|v| v["speaker"]=="Ivo"&&v["negativeAnchor"]["section"]==2&&v["positiveAnchor"].is_null()));
        let (capture,receipt)=condition("owner request".into(),&rows,&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("Distinct attributed perspectives"));assert!(capture.contains("Mira"));
        assert_eq!(receipt["conditionedPerspectiveQuestions"].as_array().unwrap().len(),1);
        Ok(())
    }

}
