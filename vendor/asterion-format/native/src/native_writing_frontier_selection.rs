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
    let original=methodology::evaluate_output(q,first,guidance.clone(),b)?;
    if methodology::revision_feedback(q,first,&original,b)?.is_none(){
        receipt["state"]=json!("no-definite-owner-constraint-failure");
        return Ok((0,Some(original),receipt))
    }
    let mut selected=0usize;let mut evidence=original;
    let mut examined=Vec::new();let mut retained_bytes=0u64;
    let initial_readback=compact_narrative_observation(first,&rows[0]["semanticReadback"],b)?;
    let mut current_readback=initial_readback.clone();
    for(i,row)in rows.iter().enumerate().skip(1){
        b.branch()?;
        let literal=text(&row["value"],"text")?;
        // Reuse the exact already-generated candidate. No added inference.
        let alternate=methodology::evaluate_output(q,literal,guidance.clone(),b)?;
        let comparison=methodology::compare_revision_version(&evidence,&alternate,true,b)?;
        let mut preservation=Value::Null;
        let mut baseline_preservation=Value::Null;
        let mut accepted=false;
        let mut readback=None;
        if comparison["improved"]==true{
            readback=compact_narrative_observation(literal,&row["semanticReadback"],b)?;
            let incumbent=text(&rows[selected]["value"],"text")?;
            preservation=revision::preserve(incumbent,literal,current_readback.as_ref(),readback.as_ref(),b)?;
            baseline_preservation=if selected==0{preservation.clone()}else{
                revision::preserve(first,literal,initial_readback.as_ref(),readback.as_ref(),b)?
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
