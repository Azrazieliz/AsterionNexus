//! Condition an actual learned opening/continuation with future outline
//! commitments. Future plans remain intentions, separate from actual prior
//! story observations. Exact literal and acquired span evidence are checked;
//! a large future outline is admitted in independently useful pieces.
use super::*;
pub(super) fn condition(mut capture:String,q:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let ordinal=q["sectionOrdinal"].as_u64().filter(|n|*n>0).ok_or("E_SCOPE: future outline section")?;
    let rows=q["plannedFuture"].as_array().ok_or("E_TYPE: actual planned future roster")?;
    let mut past=ordinal;
    let mut admitted=Vec::new();let mut pending=Vec::new();
    let mut started=false;
    for row in rows{
        b.branch()?;
        let number=row["section"].as_u64().filter(|n|*n>past).ok_or("E_SCOPE: ordered future outline")?;past=number;
        let literal=text(row,"literal")?;
        if row["provisionalPlan"]!=true||row["literalSha256"]!=sha_text(literal)||!pin(&row["operationDigest"])||!pin(&row["capturedSha256"])||
            !row["complete"].is_boolean(){return Err("E_INTEGRITY: exact retained future plan literal".into())}
        let prefix=if !started{"\nFuture learned outline directions (not events that have already happened; prepare appropriate foreshadowing while obeying the current section and owner brief):\n"}else{"\n"};
        let item=json!({"section":number,"futureDirection":literal,"planComplete":row["complete"]});
        let wire=item.to_string();
        let extent=capture.len().checked_add(prefix.len()).and_then(|n|n.checked_add(wire.len())).ok_or("E_LIMIT: future outline capture")?;
        if extent as u64<=b.limits.memory_bytes{
            let trial=format!("{capture}{prefix}{wire}");
            if fits(&trial,b)?{
                capture=trial;started=true;
                admitted.push(json!({"section":number,"literalSha256":row["literalSha256"],"operationDigest":row["operationDigest"],"wholeDirection":true}));continue
            }
        }
        // Use only the actual acquired complete local claims if the literal
        // does not fit. This is a plan cue, not a generated summary or
        // canonical fact, and never promotes a quoted statement to truth.
        let observation=&row["observation"];
        if observation["schema"]!="asterion.writing-narrative-observation/1"||observation["literalSha256"]!=row["literalSha256"]||
            observation["canonicalWrite"]!=false||observation["independentAcceptance"]!=false||!pin(&observation["parserProgramDigest"]){
            pending.push(json!({"section":number,"literalSha256":row["literalSha256"]}));continue
        }
        let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
        let mut selected=Vec::new();
        for claim in observation["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            let span=claim["span"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual future source claim span")?;
            let a=usize::try_from(span[0].as_u64().ok_or("E_SCOPE: actual future claim start")?)?;
            let z=usize::try_from(span[1].as_u64().ok_or("E_SCOPE: actual future claim end")?)?;
            let source=literal_span(literal,&bounds,a,z)?;
            if claim["spanSha256"]!=sha_text(source){return Err("E_INTEGRITY: actual future outline semantic span".into())}
            let kind=claim["commitment"].as_str().ok_or("E_TYPE: exact future plan commitment")?;
            if !matches!(kind,"asserted"|"quoted"|"hypothetical")||
                (kind=="quoted"&&claim["speaker"].as_str().is_none_or(str::is_empty))||(kind!="quoted"&&!claim["speaker"].is_null()){
                return Err("E_SCOPE: actual future plan speaker scope".into())
            }
            let record=json!({"section":number,"plannedReading":claim["atom"],"commitment":kind,"speaker":claim["speaker"]});
            let wire=record.to_string();
            let prefix=if !started{"\nFuture learned outline cues (provisional intentions, not events that have occurred):\n"}else{"\n"};
            let extent=capture.len().checked_add(prefix.len()).and_then(|n|n.checked_add(wire.len())).ok_or("E_LIMIT: actual future outline claim capture")?;
            if extent as u64<=b.limits.memory_bytes{
                let trial=format!("{capture}{prefix}{wire}");
                if fits(&trial,b)?{capture=trial;started=true;selected.push(json!({"span":span,"spanSha256":claim["spanSha256"]}));}
            }
        }
        if selected.is_empty(){pending.push(json!({"section":number,"literalSha256":row["literalSha256"]}));}
        else{admitted.push(json!({"section":number,"literalSha256":row["literalSha256"],"operationDigest":row["operationDigest"],
            "wholeDirection":false,"sourceClaimSpans":selected,"parserProgramDigest":observation["parserProgramDigest"]}));}
    }
    Ok((capture,json!({"schema":"asterion.writing-future-outline-context/1","conditionedFuturePlans":admitted,
        "capacityPendingFuturePlans":pending,"futureEventsAsserted":false,"canonicalWrite":false,"qualityAccepted":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_future_plan_uses_exact_acquired_cue_when_full_literal_cannot_fit()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let literal=format!("雪{}", " extended detail".repeat(50));
        let row=json!({"section":3,"literal":literal,"literalSha256":sha_text(&literal),"operationDigest":"a".repeat(64),
            "capturedSha256":"b".repeat(64),"complete":true,"provisionalPlan":true,"observation":{
                "schema":"asterion.writing-narrative-observation/1","literalSha256":sha_text(&literal),"parserProgramDigest":"c".repeat(64),
                "canonicalWrite":false,"independentAcceptance":false,"claims":[{"atom":{"predicate":"arrives","arguments":[{"type":"character","entity":"雪"}],"scope":"future","negative":false},
                    "commitment":"asserted","speaker":null,"span":[0,1],"spanSha256":sha_text("雪")}] }});
        let q=json!({"sectionOrdinal":1,"plannedFuture":[row]});
        let(capture,receipt)=condition("Begin the story".into(),&q,&mut b,|s,_|Ok(s.len()<400))?;
        assert!(capture.contains("Begin the story"));assert!(capture.contains("arrives"));assert!(capture.contains("provisional intentions"));
        assert_eq!(receipt["futureEventsAsserted"],false);assert_eq!(receipt["conditionedFuturePlans"][0]["wholeDirection"],false);
        let mut tamper=q;tamper["plannedFuture"][0]["observation"]["claims"][0]["spanSha256"]=json!("d".repeat(64));
        assert!(condition("Begin the story".into(),&tamper,&mut b,|s,_|Ok(s.len()<400)).is_err());Ok(())
    }
}
