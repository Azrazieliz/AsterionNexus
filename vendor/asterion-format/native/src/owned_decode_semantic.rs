//! Selected Knowledge enters the real integrated Writing producer. Its
//! separately acquired semantic parser reads the completed literal through
//! its original source_text input. Neither the brief nor source facts are
//! supplied as the parser's observations. This is an internal consistency
//! gate; two heads owned by one file are not independent qualification.
use super::*;
use crate::operative::{self,Budget as Logical,Limits};
use crate::native_program::semantic_memory;
use sha2::{Digest,Sha256};

#[path="owned_semantic_focus.rs"]mod focus;
#[path="owned_writing_correction.rs"]mod correction;

const PROTOCOL:&str="asterion.writing-semantic-production/1";

fn retain(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let held=bytes.checked_mul(4).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: retained Writing semantic value")?;
    b.reserve(held)?;b.charge(bytes.div_ceil(8)+1,c)?;Ok(held)
}
fn digest(domain:&str,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        retain(value,b,c)?;
        operative::digest_metered(domain,value,&mut |n|b.charge(n,c))
    })
}
fn kernel(b:&mut Budget,c:&AtomicBool,phase:impl FnOnce(&mut Logical<'_>)->Result<Value>)->Result<Value>{
    b.charge(1,c)?;
    let value=b.with_live_scope(|b|{
        let memory=b.max_bytes.checked_sub(b.live_bytes).ok_or("E_BUDGET: Writing semantic workspace")?;
        let work=b.max_work.checked_sub(b.work).ok_or("E_BUDGET: Writing semantic work")?;
        if memory==0||work==0{return Err("E_BUDGET: Writing semantic grant is exhausted".into());}
        b.reserve(memory)?;
        let mut logical=Logical::new(Limits{work,read_bytes:0,output_bytes:memory,memory_bytes:memory,depth:128,branches:work},c);
        let result=phase(&mut logical);
        // Debit failed and incomplete reasoning too. The child never gets
        // another inference grant or an uncancellable local token.
        b.work=b.work.checked_add(logical.work).filter(|n|*n<=b.max_work).ok_or("E_LIMIT: shared Writing semantic work")?;
        result
    })?;
    retain(&value,b,c)?;Ok(value)
}
fn object(properties:Value)->Value{
    let required=properties.as_object().map(|m|m.keys().cloned().collect::<Vec<_>>()).unwrap_or_default();
    json!({"type":"object","properties":properties,"required":required,"additionalProperties":false})
}
fn text_schema(maximum:usize,nonempty:bool)->Value{json!({"type":"string","minLength":usize::from(nonempty),"maxLength":maximum})}

fn reading_schema(memory:&Value,scalars:usize,tokens:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let signatures=memory["signatures"].as_object().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual selected semantic vocabulary")?;
    let mut alternatives=Vec::new();
    for(name,types)in signatures{
        b.charge(name.len()as u64+1,c)?;
        let types=types.as_array().ok_or("E_TYPE: actual semantic predicate roles")?;
        let mut terms=Vec::new();let mut seen=BTreeSet::new();
        for kind in types{
            let kind=kind.as_str().ok_or("E_TYPE: semantic role identity")?;
            if !seen.insert(kind){continue;}
            for key in ["entity","claim","literal"]{
                let value=match key{
                    "claim"=>json!({"type":"string","minLength":64,"maxLength":64}),
                    "literal"=>json!({"oneOf":[text_schema(tokens,false),{"type":"number"},{"type":"boolean"},{"type":"null"}]}),
                    _=>text_schema(tokens,true),
                };
                let term=object(json!({(key):value,"type":{"const":kind}}));retain(&term,b,c)?;terms.push(term);
            }
        }
        let atom=object(json!({"predicate":{"const":name},"scope":text_schema(tokens,true),"negative":{"type":"boolean"},
            "arguments":{"type":"array","minItems":types.len(),"maxItems":types.len(),"items":
                if terms.is_empty(){json!({"type":"null"})}else{json!({"oneOf":terms})}}}));
        let claim=object(json!({"kind":{"const":"relation"},"atom":atom}));retain(&claim,b,c)?;alternatives.push(claim);
    }
    let span=object(json!({"start":{"type":"integer","minimum":0,"maximum":scalars},
        "end":{"type":"integer","minimum":0,"maximum":scalars},"text":text_schema(scalars,true)}));
    let clause=object(json!({"span":span,"commitment":{"enum":["asserted","quoted","hypothetical"]},
        "speaker":{"oneOf":[text_schema(tokens,true),{"type":"null"}]},
        "claims":{"type":"array","maxItems":tokens,"items":{"oneOf":alternatives}}}));
    let schema=object(json!({"clauses":{"type":"array","minItems":1,"maxItems":scalars.min(tokens),"items":clause}}));
    retain(&schema,b,c)?;Ok(schema)
}

fn check_reading(text:&str,reading:&Value,memory:&Value,parser_pin:&str,literal:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let clauses=reading["clauses"].as_array().ok_or("E_TYPE: actual parsed Writing clauses")?;
    b.reserve((text.len()as u64).checked_mul(16).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: actual literal scalar boundaries")?)?;
    let mut boundaries=text.char_indices().map(|(i,_)|i).collect::<Vec<_>>();boundaries.push(text.len());
    let count=boundaries.len()-1;let mut cursor=0usize;let mut errors=Vec::new();let mut queries=Vec::new();let mut commitments=Vec::new();
    let mut contexts=BTreeMap::<String,(Value,Vec<Value>)>::new();let mut empty_clauses=0usize;
    for(index,clause)in clauses.iter().enumerate(){
        b.charge(1,c)?;
        let a=usize::try_from(clause["span"]["start"].as_u64().ok_or("E_TYPE: literal semantic start")?)?;
        let z=usize::try_from(clause["span"]["end"].as_u64().ok_or("E_TYPE: literal semantic end")?)?;
        if a<cursor||z<=a||z>count||clause["span"]["text"].as_str()!=Some(&text[boundaries[a]..boundaries[z]]){
            return Err("E_SCOPE: semantic parser span differs from actual completed literal".into());
        }
        let gap=&text[boundaries[cursor]..boundaries[a]];
        b.charge((gap.len()+boundaries[z]-boundaries[a])as u64+1,c)?;
        if !gap.chars().all(char::is_whitespace){errors.push(json!({"code":"unparsed-literal","start":cursor,"end":a}));}
        cursor=z;
        let commitment=clause["commitment"].as_str().ok_or("E_TYPE: actual parsed commitment")?;
        let tier=match commitment{"asserted"=>"established","quoted"=>"attributed","hypothetical"=>"hypothetical",_=>return Err("E_TYPE: actual parsed commitment kind".into())};
        if (commitment=="quoted"&&clause["speaker"].as_str().is_none_or(str::is_empty))||
            (commitment!="quoted"&&!clause["speaker"].is_null()){
            return Err("E_TYPE: exact quoted speaker scope".into());
        }
        let claims=clause["claims"].as_array().ok_or("E_TYPE: actual parsed relational claims")?;
        if claims.is_empty(){empty_clauses+=1;}
        let context=json!({"commitment":commitment,"speaker":clause["speaker"]});
        let context_id=digest("writing-literal-commitment-context/1",&context,b,c)?;
        for(j,claim)in claims.iter().enumerate(){
            if claim["kind"]!="relation"{return Err("E_TYPE: actual generic relational claim".into());}
            let atom=&claim["atom"];retain(atom,b,c)?;queries.push(atom.clone());
            commitments.push(json!({"tier":tier,"span":clause["span"],"commitment":commitment,"speaker":clause["speaker"]}));
            let fact=json!({"id":format!("{literal}:{index}:{j}"),"origin":if commitment=="hypothetical"{"hypothesis"}else{"source-assertion"},
                "sources":[literal,parser_pin,serde_json::to_string(&clause["span"])?],"atom":atom});
            retain(&fact,b,c)?;
            contexts.entry(context_id.clone()).or_insert_with(||(context.clone(),Vec::new())).1.push(fact);
        }
    }
    if !text[boundaries[cursor]..].chars().all(char::is_whitespace){errors.push(json!({"code":"unparsed-literal","start":cursor,"end":count}));}
    let queried=kernel(b,c,|local|semantic_memory::reason(memory,&json!({"queries":queries}),local))?;
    let answers=queried["answers"].as_array().ok_or("E_INTEGRITY: actual semantic compatibility answers")?;
    if answers.len()!=commitments.len(){return Err("E_INTEGRITY: actual parsed claims changed order".into());}
    let mut witnesses=Vec::new();let mut contradicted=0usize;let mut unknown=empty_clauses;
    for(answer,commitment)in answers.iter().zip(&commitments){
        b.charge(1,c)?;
        let tier=commitment["tier"].as_str().ok_or("E_INTEGRITY: parsed evidence tier")?;
        let status=answer[tier]["value"].as_str().ok_or("E_INTEGRITY: actual parsed semantic truth")?;
        if matches!(status,"refuted"|"inconsistent"){contradicted+=1;}else if status!="supported"{unknown+=1;}
        let witness=json!({"claim":answer["atom"],"literal":commitment,"status":status,"evidence":answer,
            "canonicalAcceptance":false,"worldFactEstablished":false});retain(&witness,b,c)?;witnesses.push(witness);
    }
    let mut observed=Vec::new();
    for(_, (context,facts))in contexts{
        // Only statements extracted from this exact literal seed the
        // resulting memory. Selected source rules may infer consequences;
        // the desired/source facts cannot fill an omission in the output.
        let value=kernel(b,c,|local|semantic_memory::reason(&Value::Null,&json!({"signatures":memory["signatures"],
            "addFacts":facts,"addRules":memory["rules"]}),local))?;
        let conflicts=value["contradictions"].as_array().ok_or("E_INTEGRITY: literal contradiction report")?.len();
        contradicted=contradicted.checked_add(conflicts).ok_or("E_LIMIT: literal contradiction count")?;
        if value["complete"]!=true{unknown+=1;}
        observed.push(json!({"context":context,"reasoning":value,"source":"acquired-parser-of-actual-literal"}));
    }
    Ok(json!({"completeLiteralCoverage":errors.is_empty(),"counterexamples":errors,"claims":witnesses,
        "unresolvedFragments":unknown,"contradictedClaims":contradicted,"observedSemanticContexts":observed,
        "sourceConsistencyComplete":!queries.is_empty()&&errors.is_empty()&&unknown==0&&contradicted==0&&queried["complete"]==true,
        "canonicalWrite":false,"independentAcceptance":false}))
}

fn observe(record_frontier:bool,text:&str,memory:&Value,protocol:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(text.len()as u64+1,c)?;
    let literal=format!("{:x}",Sha256::digest(text.as_bytes()));
    let parser=&protocol["parser"];
    let capacity=usize::try_from(protocol["sourceTokenCapacity"].as_u64().ok_or("E_MODEL: acquired semantic input capacity")?)?;
    if parser["forward"]["inputs"]["source_text"]["shape"]!=json!([1,capacity])||parser["context_inputs"]!=json!({"source_text":"literal_tokens"})||
        parser["token_input"]!="tokens"||parser["schema_input"]!="value_schema"||parser.get("encoder").is_some()||parser["observedAssociations"]==true{
        return Err("E_MODEL: exact acquired semantic parser input path".into());
    }
    let parser_pin=digest("writing-actual-semantic-parser/1",parser,b,c)?;
    let tokens=size(&parser["policy"],"max_tokens")?;
    let schema=reading_schema(memory,text.chars().count(),tokens,b,c)?;
    let encoder=json!({"version":1,"origin":"asterion-developed","tokenizer":parser["tokenizer"],
        "encode_only":true,"token_capacity":capacity,"context_encode":{"input":"literal","textOnly":true}});
    retain(&encoder,b,c)?;
    let encoded=match super::encode(&encoder,&json!({"literal":text}),source,b,c){
        Ok(encoded)=>encoded,
        Err(error)if error.to_string().starts_with("E_BUDGET: actual native token sequence exceeds its admitted capacity")=>{
            return Ok(json!({"literalSha256":literal,"parserProgramDigest":parser_pin,"readings":[],
                "sourceConsistencyComplete":false,"contradicted":false,"sourceExceedsParserCapacity":true,
                "sourceTokenCapacity":capacity,"observerExecuted":false,"sameOwner":true,
                "parserQualityMeasured":false,"independentAcceptance":false,"canonicalWrite":false}));
        },
        Err(error)=>return Err(error),
    };retain(&encoded,b,c)?;
    let inputs=json!({"literal_tokens":encoded["tokens"],"value_schema":schema});retain(&inputs,b,c)?;
    let decoded=b.with_live_scope(|b|super::decode_metered(parser,&inputs,source,b,c))?;retain(&decoded,b,c)?;
    let values=decoded["values"].as_array().ok_or("E_INTEGRITY: actual acquired semantic decoder returned no frontier")?;
    let mut readings=Vec::new();let mut complete=decoded["complete"]==true&&!values.is_empty();let mut contradicted=false;
    for value in values{
        let checked=b.with_live_scope(|b|check_reading(text,&value["value"],memory,&parser_pin,&literal,b,c));
        let report=match checked{
            Ok(report)=>report,
            Err(error)if ["E_TYPE","E_SCOPE","E_CONFLICT","E_INCOMPATIBLE"].iter().any(|prefix|error.to_string().starts_with(*prefix))=>
                json!({"sourceConsistencyComplete":false,"completeLiteralCoverage":false,"error":error.to_string(),"independentAcceptance":false}),
            Err(error)=>return Err(error),
        };
        complete&=report["sourceConsistencyComplete"]==true;
        contradicted|=report["contradictedClaims"].as_u64().is_some_and(|n|n>0);
        let reading=json!({"proposal":value,"check":report});retain(&reading,b,c)?;readings.push(reading);
    }
    let mut observation=json!({"literalSha256":literal,"parserProgramDigest":parser_pin,"acquiredComponent":protocol["acquiredComponent"],
        "readings":readings,"decodePolicy":decoded["decode_policy"],"boundedSearch":decoded["bounded_search"],
        "sourceConsistencyComplete":complete,"contradicted":contradicted,"observerExecuted":true,"sameOwner":true,
        "parserQualityMeasured":false,"independentAcceptance":false,"canonicalWrite":false});
    if record_frontier{observation["frontierComplete"]=json!(decoded["complete"]==true);}
    Ok(observation)
}

pub(super) fn decode(program:&Value,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if program["observedAssociations"]!=true{return Ok(None);}
    let Some(rows)=inputs["visualKnowledge"].as_array()else{return Ok(None);};
    let policy=rows.first().and_then(|row|row.get("writingContext"));
    let revise=policy.is_some_and(|v|v=="proof-revision/1");
    let focused=policy.is_some();
    if (focused&&!revise&&policy.is_some_and(|v|v!="proof-focus/1"))||
        rows.iter().any(|row|row.get("writingContext")!=policy){return Err("E_SCOPE: one context policy for all selected Writing sources".into())}
    let mut sources=Vec::new();
    for row in rows{
        b.charge(1,c)?;
        let visible=&row["relations"]["semanticMemory"];
        let exact;
        let memory=if let Some(raw)=row.get("semanticWire"){
            let raw=raw.as_str().ok_or("E_TYPE: transported semantic snapshot")?;
            let work=b.max_work.saturating_sub(b.work);
            let limits=Limits{work,read_bytes:0,output_bytes:0,memory_bytes:b.max_bytes.saturating_sub(b.live_bytes),depth:128,branches:work};
            let (value,spent)=crate::host::parse_json_metered(raw.as_bytes(),limits,c)?;
            b.charge(spent,c)?;retain(&value,b,c)?;
            if value["revision"]!=visible["revision"]||value["signatures"]!=visible["signatures"]||value["schema"]!=visible["schema"]{
                return Err("E_INTEGRITY: semantic transport differs from selected vocabulary".into())
            }
            exact=value;&exact
        }else{visible};
        if memory.is_null()||memory["signatures"].as_object().is_some_and(|s|s.is_empty()){continue;}
        if memory["schema"]!="asterion.semantic-memory/1"{return Err("E_TYPE: selected Writing semantic memory".into());}
        let role=row["profile"].as_str().ok_or("E_TYPE: selected semantic Knowledge role")?;
        let operation=match role{"K01"=>"character.appearance","K02"|"K03"|"K04"=>"visual.condition","K05"=>"artist.condition","K06"=>"motion.condition",_=>return Err("E_TYPE: selected Writing semantic source role".into())};
        for field in ["namespace","revision","manifestChunk","sha256"]{
            if row[field].as_str().is_none_or(str::is_empty){return Err("E_EVIDENCE: selected semantic Knowledge source pin missing".into());}
        }
        let pinned=json!({"pin":{"namespace":row["namespace"],"revision":row["revision"],"manifestChunk":row["manifestChunk"],
            "sha256":row["sha256"],"operation":operation,"pointer":"/condition/relations/semanticMemory"},"memory":memory});
        retain(&pinned,b,c)?;sources.push(pinned);
    }
    if sources.is_empty(){return Ok(None);}
    let protocol=&program["semanticProduction"];
    if protocol["schema"]!=PROTOCOL||protocol["acquiredComponent"]!="duplex-semantic-parser"{
        return Err("E_INCOMPLETE: Writing semantic source selection requires its retained acquired parse-back program".into());
    }
    let reasoning=kernel(b,c,|local|semantic_memory::compose(&json!(sources),&json!({}),local))?;
    let memory=&reasoning["memory"];
    // Both the complete premise graph and its separately tiered closure
    // condition actual learned construction. Source contradictions remain
    // explicit; no inference result is silently promoted to a world fact.
    let (context,mut retrieval)=if focused{
        b.with_live_scope(|b|focus::select(program,&inputs["captured_context"],&reasoning,b,c))?
    }else{(json!({"brief":inputs["captured_context"],"relationMemory":memory,
        "relationalReasoning":{"conclusions":reasoning["conclusions"],"contradictions":reasoning["contradictions"],"complete":reasoning["complete"]},
        "sourcePins":reasoning["sourcePins"]}),Value::Null)};
    retain(&context,b,c)?;retain(&retrieval,b,c)?;
    retain(inputs,b,c)?;retain(program,b,c)?;
    let mut contextual=inputs.clone();contextual["captured_semantic_context"]=context;
    let mut producer=program.clone();producer["context_encode"]["input"]=json!("captured_semantic_context");
    let mut result=b.with_live_scope(|b|super::decode_metered(&producer,&contextual,source,b,c))?;retain(&result,b,c)?;
    let values=std::mem::take(result["values"].as_array_mut().ok_or("E_INTEGRITY: actual Writing candidate frontier")?);
    let mut retained=Vec::new();let mut rejected=Vec::new();let mut all_complete=reasoning["complete"]==true;
    for mut row in values{
        let literal=row["value"]["text"].as_str().ok_or("E_TYPE: actual completed Writing literal")?;
        let observation=b.with_live_scope(|b|observe(revise,literal,memory,protocol,source,b,c))?;retain(&observation,b,c)?;
        let contradicted=observation["contradicted"]==true;
        if !contradicted{all_complete&=observation["sourceConsistencyComplete"]==true;}
        row["semanticReadback"]=observation;
        if contradicted{rejected.push(row);}else{retained.push(row);}
    }
    let mut revision=None;
    if revise&&retained.is_empty()&&!rejected.is_empty(){
        // Exactly one attempt on the highest-ranked rejected literal.
        // Never substitute a later, more convenient diagnosis.
        let retry=b.with_live_scope(|b|correction::revise(&rejected[0],&producer,&contextual,&reasoning,source,b,c))?;
        if let Some((mut revised,mut report))=retry{
            retain(&revised,b,c)?;retain(&report,b,c)?;
            if report["accepted"].as_u64().unwrap_or(0)>0{
                report["initialRetrieval"]=retrieval;
                retrieval=revised["revisionRetrieval"].take();
                revised.as_object_mut().ok_or("E_INTEGRITY: revised result")?.remove("revisionRetrieval");
                retained=std::mem::take(revised["values"].as_array_mut().ok_or("E_INTEGRITY: revised documents")?);
                if result["complete"]!=true{revised["complete"]=json!(false);}
                result=revised;
            }
            revision=Some(report);
        }
    }
    let has_output=!retained.is_empty();
    if !has_output||!all_complete{result["complete"]=json!(false);}
    result["values"]=json!(retained);
    result["semanticProduction"]=json!({"schema":PROTOCOL,"sourceMemory":memory,"sourceReasoning":reasoning,
        "sourceConsistencyComplete":all_complete&&has_output,"rejectedCandidates":rejected,
        "observationSource":"actual-completed-literal-through-acquired-semantic-parser",
        "sourceAuthentication":"attributed-host-selected-source-pins","independentAcceptance":false,"canonicalWrite":false});
    if let Some(report)=revision{result["semanticProduction"]["revisionAttempt"]=report;}
    if focused{
        result["semanticProduction"]["retrieval"]=retrieval.clone();
        if retrieval["omitted"].as_u64().unwrap_or(0)>0{
            result["bounded_search"]["semanticContextSubset"]=json!(true);
            result["complete"]=json!(false);
        }
    }
    if !all_complete||!has_output{result["bounded_search"]["semanticSourceConsistencyIncomplete"]=json!(true);}
    retain(&result,b,c)?;Ok(Some(result))
}
