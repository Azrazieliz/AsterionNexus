//! Reuse the actual completed learned prose frontier before invoking a
//! second expensive decoder. The owner's authored K02 evaluator measures
//! strict improvements and the acquired source readback protects narrative
//! facts. No additional acceptance criterion or synthetic writing target.
use super::*;
pub(super) fn choose(q:&Value,result:&Value,guidance:&Value,b:&mut Budget<'_>)->Result<(usize,Option<Value>,Value)>{
    let mut receipt=json!({"schema":"asterion.writing-native-frontier-selection/1","state":"not-applicable",
        "selectedOrdinal":0,"examined":[],"independentAcceptance":false,"qualityAccepted":false});
    let Some(rows)=result["values"].as_array().filter(|v|result["complete"]==true&&v.len()>1)else{return Ok((0,None,receipt))};
    let first=text(&rows[0]["value"],"text")?;
    let original=methodology::evaluate_candidate(q,first,&rows[0]["semanticReadback"],guidance.clone(),b)?;
    if methodology::revision_feedback(q,first,&original,b)?.is_none(){
        receipt["state"]=json!("no-definite-owner-constraint-failure");
        return Ok((0,Some(original),receipt))
    }
    let mut selected=0usize;let mut evidence=original;
    let original_evidence=if q["methodologyAdaptiveRevision"]=="native-verified/7"{Some(evidence.clone())}else{None};
    let mut examined=Vec::new();let mut retained_bytes=0u64;
    let initial_readback=compact_narrative_observation(first,&rows[0]["semanticReadback"],b)?;
    let mut current_readback=initial_readback.clone();
    for(i,row)in rows.iter().enumerate().skip(1){
        b.branch()?;
        let literal=text(&row["value"],"text")?;
        // Reuse the exact already-generated candidate. No added inference.
        let alternate=methodology::evaluate_candidate(q,literal,&row["semanticReadback"],guidance.clone(),b)?;
        let comparison=methodology::compare_revision_version(&evidence,&alternate,true,b)?;
        let mut preservation=Value::Null;
        let mut baseline_preservation=Value::Null;
        let mut accepted=false;
        let mut readback=None;
        if comparison["improved"]==true{
            readback=compact_narrative_observation(literal,&row["semanticReadback"],b)?;
            let incumbent=text(&rows[selected]["value"],"text")?;
            preservation=methodology_semantic::preserve(q,incumbent,literal,current_readback.as_ref(),readback.as_ref(),&evidence,&alternate,b)?;
            baseline_preservation=if selected==0{preservation.clone()}else{
                methodology_semantic::preserve(q,first,literal,initial_readback.as_ref(),readback.as_ref(),original_evidence.as_ref().unwrap_or(&evidence),&alternate,b)?
            };
            accepted=preservation["preserved"]==true&&baseline_preservation["preserved"]==true;
        }
        let proof=json!({"candidateOrdinal":i,"candidateLiteralSha256":sha_text(literal),
            "comparedToOrdinal":selected,"comparison":comparison,"narrativePreservation":preservation,
            "initialNarrativePreservation":baseline_preservation,"selected":accepted});
        let extent=crate::native_program::value_bytes(&proof,b.limits.memory_bytes,0)?;
        retained_bytes=retained_bytes.checked_add(extent+256).ok_or("E_LIMIT: Writing frontier comparison receipt")?;
        if retained_bytes>b.limits.memory_bytes/2||retained_bytes>b.limits.output_bytes.saturating_sub(b.output_bytes)/4{
            return Err("E_RESOURCE_EXHAUSTED: actual Writing frontier comparison receipts".into())
        }
        examined.push(proof);
        if accepted{selected=i;evidence=alternate;current_readback=readback;}
        // No remaining definite authored failures: no reason to scan more
        // candidate prose or trade a native decoder's own creative ranking.
        let chosen=text(&rows[selected]["value"],"text")?;
        if methodology::revision_feedback(q,chosen,&evidence,b)?.is_none(){break}
    }
    receipt["state"]=json!(if selected>0{"existing-native-alternative-improved"}else{"original-native-alternative-retained"});
    receipt["selectedOrdinal"]=json!(selected);
    receipt["examined"]=json!(examined);
    Ok((selected,Some(evidence),receipt))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_acquired_methodology_order_selects_only_semantically_corrected_frontier()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="In chapter, departure occurs before arrival.";
        let policy=json!({"schema":"asterion.written-method-rules/7","source":source,"rules":[{
            "id":"order","kind":"constraint","span":{"startByte":0,"endByte":source.len()},
            "condition":{"procedure":{"trace":{"from":"native","path":"/writing/semantic/eventOrder/chapter"},
                "before":"departure","after":"arrival"}}}]});
        let q=json!({"mode":"open","methodologyAdaptiveRevision":"native-verified/7",
            "writingContext":{"kind":"light-novel","phase":"production"},"knowledge":[{
            "profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
            "writtenSourceSha256":sha_text(source),"writtenPolicy":policy}]});
        let event=|a:&str,z:&str|json!({"predicate":"before","scope":"chapter","negative":false,
            "arguments":[{"type":"event","entity":a},{"type":"event","entity":z}]});
        let row=|literal:&str,atom:Value,kept:bool,quoted:bool|{
            let claim=|atom:Value,speaker:Value|json!({"claim":atom,"literal":{"commitment":if speaker.is_null(){"asserted"}else{"quoted"},"speaker":speaker,
                "span":{"start":0,"end":literal.chars().count(),"text":literal}}});
            let mut claims=vec![claim(atom,if quoted{json!("witness")}else{Value::Null})];
            if kept{claims.push(claim(json!({"predicate":"shines","scope":"chapter","negative":false,
                "arguments":[{"type":"object","entity":"lamp"}]}),Value::Null));}
            json!({"value":{"text":literal},"semanticReadback":{"observerExecuted":true,"literalSha256":sha_text(literal),
                "parserProgramDigest":"d".repeat(64),"boundedSearch":{"truncated":false},
                "readings":[{"check":{"completeLiteralCoverage":true,"claims":claims}}]}})
        };
        let wrong=row("Arrival preceded departure. A lamp shone.",event("arrival","departure"),true,false);
        let dropped=row("Departure preceded arrival.",event("departure","arrival"),false,false);
        let corrected=row("Departure preceded arrival. A lamp shone.",event("departure","arrival"),true,false);
        let quote=row("The witness said that departure preceded arrival.",event("departure","arrival"),true,true);
        let output=json!({"complete":true,"values":[wrong,dropped,quote,corrected]});
        let(index,evidence,receipt)=choose(&q,&output,&Value::Null,&mut b)?;
        assert_eq!(index,3);
        assert_eq!(receipt["examined"][0]["selected"],false);
        assert_eq!(receipt["examined"][1]["selected"],false);
        assert_eq!(receipt["examined"][2]["selected"],true);
        assert_eq!(receipt["examined"][2]["narrativePreservation"]["ownerAuthorizedTemporalCorrections"].as_array().unwrap().len(),1);
        assert_eq!(evidence.unwrap()["policies"][0]["evaluation"]["trace"][0]["status"],"satisfied");
        Ok(())
    }
    #[test]fn actual_native_frontier_repairs_owner_lines_without_altering_words()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="Two lines. Keep two words.";
        let rule=|id:&str,span:&str,path:&str,value:Value|{let a=source.find(span).unwrap();json!({"id":id,"kind":"constraint",
            "span":{"startByte":a,"endByte":a+span.len()},"condition":{"from":"native","path":path,"op":"eq","value":value}})};
        let policy=json!({"schema":"asterion.written-method-rules/6","source":source,"rules":[
            rule("lines","Two lines.","/writing/metrics/lineCount",json!(2)),rule("words","Keep two words.","/writing/metrics/wordCount",json!(2))]});
        let q=json!({"mode":"open","writingContext":{"kind":"light-novel","phase":"production"},"knowledge":[{
            "profile":"K02","namespace":"native-K02","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),
            "writtenSourceSha256":sha_text(source),"writtenPolicy":policy}]});
        let output=json!({"complete":true,"values":[{"value":{"text":"雪 gate"}},{"value":{"text":"雪\ngate dawn"}},{"value":{"text":"雪\ngate"}}]});
        let(index,evidence,receipt)=choose(&q,&output,&Value::Null,&mut b)?;
        assert_eq!(index,2);assert_eq!(receipt["examined"][0]["selected"],false);assert_eq!(receipt["examined"][1]["selected"],true);
        assert_eq!(receipt["examined"][1]["narrativePreservation"]["basis"],"exact-unicode-token-sequence-whitespace-only-equivalence");
        assert!(methodology::revision_feedback(&q,"雪\ngate",&evidence.unwrap(),&mut b)?.is_none());
        assert_eq!(output["values"][0]["value"]["text"],"雪 gate");
        Ok(())
    }
}
