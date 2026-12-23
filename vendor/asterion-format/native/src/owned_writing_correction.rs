//! One explicitly selected revision from a completed, rejected literal.
//! The formatter never writes replacement prose. The existing acquired
//! decoder must produce it and the full parser must account for the edit.
use super::*;

fn requirements(observation:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if observation["contradicted"]!=true||observation["observerExecuted"]!=true||
        observation["frontierComplete"]!=true{return Ok(None)}
    let mut agreed:Option<Value>=None;
    for reading in observation["readings"].as_array().ok_or("E_INTEGRITY: literal reading frontier")?{
        let report=&reading["check"];
        if report["completeLiteralCoverage"]!=true||report["unresolvedFragments"]!=0{return Ok(None)}
        let witnesses=report["claims"].as_array().ok_or("E_INTEGRITY: observed literal claims")?;
        let mut edits=Vec::new();let mut ordered=Vec::new();let mut changed=BTreeSet::new();
        for row in witnesses{
            b.charge(32,c)?;
            let literal=&row["literal"];
            let mut atom=row["claim"].clone();
            match row["status"].as_str(){
                Some("supported")=>{},
                Some("refuted")=>{
                    // Only an explicit opposite at the very same tier,
                    // subject scope and speaker can be a correction.
                    let tier=operative::field(literal,"tier")?;
                    let proof=&row["evidence"][tier]["opposes"];
                    if !proof.as_array().is_some_and(|v|!v.is_empty()){return Ok(None)}
                    atom["negative"]=json!(!atom["negative"].as_bool().ok_or("E_TYPE: literal polarity")?);
                    changed.insert(literal["span"]["start"].as_u64().ok_or("E_TYPE: correction range")?);
                    edits.push(json!({"range":literal["span"],"require":atom,"tier":tier,
                        "speaker":literal["speaker"],"proof":proof}));
                },
                _=>return Ok(None),
            }
            ordered.push(json!([atom,literal["commitment"],literal["speaker"]]));
        }
        // An internal contradiction alone, a disputed premise or an
        // alternative parse must never become an automatic polarity flip.
        if edits.is_empty()||report["contradictedClaims"]!=edits.len(){return Ok(None)}
        let mut preserve=Vec::new();
        for row in witnesses{
            let span=&row["literal"]["span"];
            let fixed=!changed.contains(&span["start"].as_u64().ok_or("E_TYPE: retained range")?);
            preserve.push(if fixed{span["text"].clone()}else{Value::Null});
        }
        let plan=json!({"edits":edits,"claims":ordered,"protected":preserve});
        retain(&plan,b,c)?;
        if agreed.as_ref().is_some_and(|prior|prior!=&plan){return Ok(None)}
        agreed=Some(plan);
    }
    Ok(agreed)
}
fn preserved(plan:&Value,reading:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if reading["sourceConsistencyComplete"]!=true{return Ok(false)}
    let claims=plan["claims"].as_array().ok_or("E_INTEGRITY: planned claims")?;
    let alternatives=reading["readings"].as_array().ok_or("E_INTEGRITY: revision observations")?;
    if alternatives.is_empty(){return Ok(false)}
    for alt in alternatives{
        let rows=alt["check"]["claims"].as_array().ok_or("E_INTEGRITY: observed revision claims")?;
        if rows.len()!=claims.len(){return Ok(false)}
        for (i,(row,expected)) in rows.iter().zip(claims).enumerate(){
            b.charge(32,c)?;
            let literal=&row["literal"];let protected=&plan["protected"][i];
            if row["status"]!="supported"||row["claim"]!=expected[0]||
                literal["commitment"]!=expected[1]||literal["speaker"]!=expected[2]||
                (!protected.is_null()&&*protected!=literal["span"]["text"]){return Ok(false)}
        }
    }
    Ok(true)
}

pub(super) fn revise(previous:&Value,producer:&Value,inputs:&Value,reasoning:&Value,
                     source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,Value)>>{
    if reasoning["complete"]!=true{return Ok(None)}
    let old=&previous["semanticReadback"];
    retain(old,b,c)?;
    let Some(plan)=requirements(old,b,c)?else{return Ok(None)};
    let request=json!({"brief":inputs["captured_context"],"draft":previous["value"]["text"],
        "repair":plan["edits"],"preserve":"all other clauses, order, speaker and commitment"});
    retain(&request,b,c)?;
    let brief=json!(serde_json::to_string(&request)?);
    retain(&brief,b,c)?;
    let (context,retrieval)=match b.with_live_scope(|b|focus::select(producer,&brief,reasoning,b,c)){
        Ok(pair)=>pair,
        Err(e) if e.to_string().starts_with("E_CAPACITY:")=>return Ok(None),
        Err(e)=>return Err(e)
    };
    retain(&context,b,c)?;retain(&retrieval,b,c)?;retain(inputs,b,c)?;
    let mut run=inputs.clone();run["captured_semantic_context"]=context;
    let mut result=b.with_live_scope(|b|super::super::decode_metered(producer,&run,source,b,c))?;
    retain(&result,b,c)?;
    let mut passing=Vec::new();let mut attempts=Vec::new();
    let rows=std::mem::take(result["values"].as_array_mut().ok_or("E_INTEGRITY: revision frontier")?);
    for mut row in rows{
        let text=operative::field(&row["value"],"text")?;
        let observed=b.with_live_scope(|b|observe(false,text,&reasoning["memory"],&producer["semanticProduction"],source,b,c))?;
        retain(&observed,b,c)?;
        let accepted=observed["literalSha256"]!=old["literalSha256"]&&preserved(&plan,&observed,b,c)?;
        attempts.push(json!({"literalSha256":observed["literalSha256"],"claimsPreserved":accepted}));
        if accepted{
            row["semanticReadback"]=observed;
            passing.push(row);
        }
    }
    let report=json!({"parentLiteral":old["literalSha256"],"requirements":plan,
        "attempts":attempts,"accepted":passing.len(),"sameOwner":true,"independentAcceptance":false});
    result["values"]=Value::Array(passing);
    result["revisionRetrieval"]=retrieval;
    Ok(Some((result,report)))
}
