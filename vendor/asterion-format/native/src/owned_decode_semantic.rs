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
#[path="owned_writing_trajectory.rs"]mod trajectory;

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

// Independent Writing has no selected Knowledge vocabulary. Let its own
// acquired parser discover predicates and typed roles from the literal. The
// open grammar describes only the parser's wire, never a fixed story ontology.
fn open_reading_schema(scalars:usize,tokens:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut terms=Vec::new();
    for key in ["entity","claim","literal"]{
        let value=match key{"claim"=>json!({"type":"string","minLength":64,"maxLength":64}),
            "literal"=>json!({"oneOf":[text_schema(tokens,false),{"type":"number"},{"type":"boolean"},{"type":"null"}]}),_=>text_schema(tokens,true)};
        terms.push(object(json!({(key):value,"type":text_schema(tokens,true)})));
    }
    let atom=object(json!({"predicate":text_schema(tokens,true),"scope":text_schema(tokens,true),"negative":{"type":"boolean"},
        "arguments":{"type":"array","maxItems":tokens,"items":{"oneOf":terms}}}));
    let claim=object(json!({"kind":{"const":"relation"},"atom":atom}));
    let span=object(json!({"start":{"type":"integer","minimum":0,"maximum":scalars},"end":{"type":"integer","minimum":0,"maximum":scalars},"text":text_schema(scalars,true)}));
    let clause=object(json!({"span":span,"commitment":{"enum":["asserted","quoted","hypothetical"]},"speaker":{"oneOf":[text_schema(tokens,true),{"type":"null"}]},
        "claims":{"type":"array","maxItems":tokens,"items":claim}}));
    let schema=object(json!({"clauses":{"type":"array","minItems":1,"maxItems":scalars.min(tokens),"items":clause}}));retain(&schema,b,c)?;Ok(schema)
}
// Infer only role signatures from actual acquired parser alternatives. An
// inconsistent same-name arity/type is omitted rather than forced into one
// interpretation. No inferred proposition is installed in canonical memory.
fn open_signatures<'a>(atoms:impl Iterator<Item=&'a Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut signatures=BTreeMap::<String,Value>::new();let mut conflict=BTreeSet::new();
    for atom in atoms{
        b.charge(1,c)?;let Some(name)=atom["predicate"].as_str().filter(|s|!s.is_empty())else{continue};
        let Some(arguments)=atom["arguments"].as_array()else{continue};
        let Some(roles)=arguments.iter().map(|arg|arg["type"].as_str().filter(|s|!s.is_empty())).collect::<Option<Vec<_>>>()else{continue};
        let value=json!(roles);retain(&value,b,c)?;
        if signatures.get(name).is_some_and(|prior|prior!=&value){conflict.insert(name.to_owned());}
        else{signatures.insert(name.to_owned(),value);}
    }
    signatures.retain(|name,_|!conflict.contains(name));Ok(json!(signatures))
}
fn open_reading_memory(reading:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let signatures=open_signatures(reading["clauses"].as_array().into_iter().flatten().flat_map(|clause|clause["claims"].as_array().into_iter().flatten().map(|claim|&claim["atom"])),b,c)?;
    if signatures.as_object().is_none_or(|m|m.is_empty()){return Ok(None)}
    let reasoned=kernel(b,c,|local|semantic_memory::reason(&Value::Null,&json!({"signatures":signatures}),local))?;
    Ok(Some(reasoned["memory"].clone()))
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

fn observe_single(record_frontier:bool,text:&str,memory:&Value,protocol:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Value>{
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
    let open=memory.is_null();
    let schema=if open{open_reading_schema(text.chars().count(),tokens,b,c)?}else{reading_schema(memory,text.chars().count(),tokens,b,c)?};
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
        let checked=b.with_live_scope(|b|{
            if open{
                let Some(local)=open_reading_memory(&value["value"],b,c)?else{return Ok(json!({"completeLiteralCoverage":false,"sourceConsistencyComplete":false,"reason":"no-unambiguous-acquired-signatures"}))};
                check_reading(text,&value["value"],&local,&parser_pin,&literal,b,c)
            }else{check_reading(text,&value["value"],memory,&parser_pin,&literal,b,c)}
        });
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
        "parserQualityMeasured":false,"independentAcceptance":false,"canonicalWrite":false,"openAcquiredVocabulary":open});
    if record_frontier{observation["frontierComplete"]=json!(decoded["complete"]==true);}
    Ok(observation)
}

// A parser window is an acquired graph extent, not the limit of literary
// material. Locate exact scalar boundaries and prefer sentence/paragraph
// boundaries where possible; an arbitrary split is explicitly uncertain.
fn parser_windows(text:&str,capacity:usize,mut count:impl FnMut(&str)->Result<usize>)->Result<Vec<(usize,usize,usize,usize,bool)>>{
    let mut bounds=text.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(text.len());
    let mut windows=Vec::new();let mut start=0usize;let total=bounds.len()-1;
    while start<total{
        let fits=|end:usize,count:&mut dyn FnMut(&str)->Result<usize>|->Result<bool>{Ok(count(&text[bounds[start]..bounds[end]])?<=capacity)};
        let mut good=start+1;if !fits(good,&mut count)?{return Err("E_CAPACITY: one literal Unicode scalar exceeds acquired parser extent".into());}
        let mut bad=None;let mut probe=good;
        while probe<total{
            probe=total.min(start.saturating_add((probe-start).saturating_mul(2)));
            if fits(probe,&mut count)?{good=probe;}else{bad=Some(probe);break;}
        }
        if let Some(mut bad)=bad{while bad-good>1{let mid=good+(bad-good)/2;if fits(mid,&mut count)?{good=mid;}else{bad=mid;}}}
        let mut end=good;let mut strong=end==total;
        if !strong{
            // A punctuation split is a boundary candidate, not knowledge of
            // quotation or narrative scope. No cross-window entailment claim.
            for k in (start+1..=good).rev(){
                let ch=text[bounds[k-1]..bounds[k]].chars().next().unwrap();
                if matches!(ch,'\n'|'.'|'!'|'?'|'。'|'！'|'？')&&fits(k,&mut count)?{end=k;strong=true;break;}
            }
        }
        windows.push((start,end,bounds[start],bounds[end],strong));start=end;
    }
    Ok(windows)
}
// Recover semantic clauses crossing a forced primary edge from the actual
// acquired parser, not from joining inferred claims. Balanced growth admits
// both sides on the exact tokenizer, then uses spare room on either side.
fn parser_bridge(text:&str,bounds:&[usize],lo:usize,edge:usize,hi:usize,capacity:usize,
    mut count:impl FnMut(&str)->Result<usize>)->Result<Option<(usize,usize,usize,usize)>>{
    if !(lo<edge&&edge<hi&&hi<bounds.len()){return Err("E_SCOPE: exact adjacent literary windows".into())}
    let mut a=edge-1;let mut z=edge+1;
    if count(&text[bounds[a]..bounds[z]])?>capacity{return Ok(None)}
    let max=(edge-lo).min(hi-edge);
    let mut good=1;let mut bad=max+1;
    while bad-good>1{
        let mid=good+(bad-good)/2;
        if count(&text[bounds[edge-mid]..bounds[edge+mid]])?<=capacity{good=mid;}else{bad=mid;}
    }
    a=edge-good;z=edge+good;
    // Keep both sides even if one side is much shorter in scalar count.
    let mut low=lo;let mut high=a;
    while low<high{
        let mid=low+(high-low)/2;
        if count(&text[bounds[mid]..bounds[z]])?<=capacity{high=mid;}else{low=mid+1;}
    }
    a=high;
    let mut low=z;let mut high=hi;
    while low<high{
        let mid=low+(high-low+1)/2;
        if count(&text[bounds[a]..bounds[mid]])?<=capacity{low=mid;}else{high=mid-1;}
    }
    z=low;
    Ok(Some((a,z,bounds[a],bounds[z])))
}
fn observe(record_frontier:bool,text:&str,memory:&Value,protocol:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let one=observe_single(record_frontier,text,memory,protocol,source,b,c)?;
    if one["sourceExceedsParserCapacity"]!=true{return Ok(one)}
    let parser=&protocol["parser"];
    let capacity=usize::try_from(protocol["sourceTokenCapacity"].as_u64().ok_or("E_MODEL: acquired semantic input capacity")?)?;
    b.reserve((text.len()as u64).checked_mul(64).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: literary window bounds")?)?;
    let windows=parser_windows(text,capacity,|part|super::literal_observed_tokens(part.as_bytes(),&parser["tokenizer"],b,c).map(|t|t.len()))?;
    let mut records=Vec::new();let mut all_executed=true;let mut all_complete=true;let mut local_opposition=0usize;let mut prior_strong=true;
    for &(a,z,byte_a,byte_z,strong) in &windows{
        b.charge(1,c)?;
        let literal=&text[byte_a..byte_z];
        let observation=b.with_live_scope(|b|observe_single(record_frontier,literal,memory,protocol,source,b,c))?;
        all_executed&=observation["observerExecuted"]==true;
        all_complete&=observation["sourceConsistencyComplete"]==true;
        if observation["contradicted"]==true{local_opposition+=1;}
        let row=json!({"globalScalarStart":a,"globalScalarEnd":z,"globalByteStart":byte_a,"globalByteEnd":byte_z,
            "leftBoundaryCandidate":prior_strong,"rightBoundaryCandidate":strong,"observation":observation});
        retain(&row,b,c)?;records.push(row);prior_strong=strong;
    }
    let mut bridges=Vec::new();
    if protocol["bridgeObservationPolicy"]=="forced-primary-source-bridges/1"{
        let mut bounds=text.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(text.len());
        for adjacent in windows.windows(2){
            let (lo,edge,_,edge_byte,strong)=adjacent[0];
            let (next,hi,_,_,_)=adjacent[1];
            if strong{continue}
            if edge!=next{return Err("E_INTEGRITY: discontinuous primary literary windows".into())}
            b.charge(1,c)?;
            let Some((a,z,byte_a,byte_z))=parser_bridge(text,&bounds,lo,edge,hi,capacity,
                |part|super::literal_observed_tokens(part.as_bytes(),&parser["tokenizer"],b,c).map(|t|t.len()))? else{continue};
            let observation=b.with_live_scope(|b|observe_single(record_frontier,&text[byte_a..byte_z],memory,protocol,source,b,c))?;
            let row=json!({"globalScalarStart":a,"globalScalarEnd":z,"globalByteStart":byte_a,"globalByteEnd":byte_z,
                "crossesScalarBoundary":edge,"crossesByteBoundary":edge_byte,"observation":observation});
            retain(&row,b,c)?;bridges.push(row);
        }
    }
    let mut report=json!({"literalSha256":one["literalSha256"],"parserProgramDigest":one["parserProgramDigest"],"acquiredComponent":protocol["acquiredComponent"],
        "readings":[],"windowObservations":records,"observerExecuted":all_executed,"sourceConsistencyComplete":false,
        "contradicted":false,"windowLocalOppositionCount":local_opposition,"everyWindowLocallyComplete":all_complete,
        "frontierComplete":false,"crossWindowSemanticContinuityUnverified":true,"sameOwner":true,"canonicalWrite":false,"independentAcceptance":false});
    if protocol["bridgeObservationPolicy"]=="forced-primary-source-bridges/1"{
        report["bridgeObservationPolicy"]=protocol["bridgeObservationPolicy"].clone();
        report["bridgeObservations"]=json!(bridges);
    }
    retain(&report,b,c)?;Ok(report)
}

/// Read an independently supplied literal with the file's actual acquired
/// parser, not the realization head, prompt, or an authored answer key.
/// Called only through the authenticated current E07 read-only observer.
pub(super) fn observe_owner_literary_source(program:&Value,literal:&str,source:&dyn ParameterSource,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let protocol=&program["semanticProduction"];
    if program["observedAssociations"]!=true||protocol["schema"]!=PROTOCOL||
        protocol["acquiredComponent"]!="duplex-semantic-parser"{
        return Err("E_INCOMPLETE: current acquired Writing semantic parser required".into());
    }
    observe(true,literal,&Value::Null,protocol,source,b,c)
}

// Source-backed prose observations are a manuscript-local temporal view,
// never additions to canonical Knowledge or a rule that forbids a state
// transition. Retain every polarity/speaker variant of a chosen proposition
// family; the learned writer can distinguish prior circumstances and quotes.
fn narrative_groups(carriage:&Value,memory:&Value,parser_pin:&str,brief:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<Value>>>{
    let signatures=memory["signatures"].as_object().ok_or("E_TYPE: actual narrative predicate vocabulary")?;
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["canonicalWrite"]!=false||carriage["independentAcceptance"]!=false{
        return Err("E_SCOPE: manuscript-local narrative context only".into());}
    let current=carriage["currentSection"].as_u64().ok_or("E_TYPE: narrative section")?;
    let terms=|text:&str|text.split(|ch:char|!ch.is_alphanumeric()).filter(|s|!s.is_empty()).map(str::to_lowercase).collect::<BTreeSet<_>>();
    let wanted=terms(brief);let mut groups=BTreeMap::<String,(usize,u64,Vec<Value>,BTreeSet<String>)>::new();let mut last=0;
    for row in carriage["sources"].as_array().ok_or("E_TYPE: narrative source rows")?{
        let section=row["section"].as_u64().filter(|n|*n>last&&*n<current).ok_or("E_SCOPE: actual chronological narrative source")?;last=section;
        // A previous parser's unqualified interpretation is not reusable as
        // actual evidence of this acquired revision's understanding.
        if row["parserProgramDigest"]!=parser_pin{continue;}
        let source=row["literalSha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_TYPE: narrative literal pin")?;
        for claim in row["claims"].as_array().ok_or("E_TYPE: actual narrative claims")?{
            b.charge(1,c)?;let atom=&claim["atom"];
            let predicate=atom["predicate"].as_str().ok_or("E_TYPE: narrative predicate")?;
            let Some(types)=signatures.get(predicate).and_then(Value::as_array)else{continue;};
            let args=atom["arguments"].as_array().ok_or("E_TYPE: narrative term arguments")?;
            if atom.as_object().map_or(0,|o|o.len())!=4||atom["negative"].as_bool().is_none()||atom["scope"].as_str().is_none_or(str::is_empty)||
                args.len()!=types.len()||args.iter().zip(types).any(|(arg,kind)|arg["type"]!=*kind||arg.as_object().map_or(0,|o|o.len())!=2||
                    !(arg["entity"].as_str().is_some_and(|s|!s.is_empty())||arg["claim"].as_str().is_some_and(|s|s.len()==64)||
                        arg.get("literal").is_some_and(|v|!v.is_array()&&!v.is_object()))){continue;}
            let commitment=claim["commitment"].as_str().ok_or("E_TYPE: manuscript statement modality")?;
            if !matches!(commitment,"asserted"|"quoted"|"hypothetical")||
                (commitment=="quoted"&&claim["speaker"].as_str().is_none_or(str::is_empty))||
                (commitment!="quoted"&&!claim["speaker"].is_null()){continue;}
            let mut family=atom.clone();family["negative"]=json!(false);
            let key=digest("manuscript-proposition-family/1",&family,b,c)?;
            let relevance=terms(predicate).intersection(&wanted).count()+args.iter().filter_map(|arg|arg["entity"].as_str().or_else(||arg["literal"].as_str()))
                .map(|term|terms(term).intersection(&wanted).count()).sum::<usize>();
            let span=claim["spanSha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_TYPE: narrative span pin")?;
            let record=json!([section,commitment,claim["speaker"],atom,source,span]);retain(&record,b,c)?;
            let group=groups.entry(key).or_insert((0,0,Vec::new(),BTreeSet::new()));group.0=group.0.max(relevance);group.1=group.1.max(section);group.2.push(record);
            // Exact typed identity labels are weak retrieval links only. They
            // preserve surrounding narrative context across predicate and
            // scope changes; they do not prove co-reference or world facts.
            for arg in args.iter().filter(|arg|arg.get("entity").is_some()){
                let identity=digest("manuscript-typed-retrieval-entity/1",arg,b,c)?;
                if group.3.insert(identity){b.reserve(128)?;}
            }
        }
    }
    let ranked=groups.into_values().collect::<Vec<_>>();
    // Multi-source graph traversal through exact typed entities. One entity
    // is expanded once, avoiding pairwise graph edge materialization even
    // when a protagonist occurs in thousands of different propositions.
    let mut entity_index=BTreeMap::<&str,Vec<usize>>::new();
    for (i,group) in ranked.iter().enumerate(){for entity in &group.3{b.charge(1,c)?;b.reserve(24)?;entity_index.entry(entity).or_default().push(i);}}
    let mut distances=vec![usize::MAX;ranked.len()];let mut queue=std::collections::VecDeque::new();
    for (i,group) in ranked.iter().enumerate(){if group.0>0{distances[i]=0;queue.push_back(i);}}
    let mut visited_entities=BTreeSet::<&str>::new();
    while let Some(i)=queue.pop_front(){for entity in &ranked[i].3{
        b.charge(1,c)?;if !visited_entities.insert(entity){continue;}
        for &peer in &entity_index[entity.as_str()]{b.charge(1,c)?;if distances[peer]==usize::MAX{distances[peer]=distances[i].saturating_add(1);queue.push_back(peer);}}
    }}
    drop(visited_entities);drop(entity_index);
    let mut ranked=ranked.into_iter().zip(distances).collect::<Vec<_>>();
    ranked.sort_by(|(a,ad),(z,zd)|ad.cmp(zd).then_with(||z.0.cmp(&a.0)).then_with(||z.1.cmp(&a.1)));
    Ok(ranked.into_iter().map(|((_,_,mut records,_),_)|{records.sort_by_key(|r|r[0].as_u64());records.dedup();records}).collect())
}
fn narrative_context(program:&Value,context:&mut Value,carriage:&Value,memory:&Value,protocol:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let parser_pin=digest("writing-actual-semantic-parser/1",&protocol["parser"],b,c)?;
    let brief=context["brief"].as_str().ok_or("E_TYPE: complete Writing context brief")?;
    let groups=narrative_groups(carriage,memory,&parser_pin,brief,b,c)?;
    if carriage["trajectoryPolicy"]=="source-state-trajectories/1"{return trajectory::condition(program,context,groups,&parser_pin,b,c)}
    let available=groups.iter().map(Vec::len).sum::<usize>();
    let mut report=json!({"schema":"asterion.writing-narrative-conditioning/1","available":available,"included":0,
        "parserProgramDigest":parser_pin,"applied":false,"independentAcceptance":false,"canonicalWrite":false});
    if groups.is_empty(){return Ok(report);}
    let port=program["context_encode"]["token_input"].as_str().ok_or("E_MODEL: Writing narrative encoder port")?;
    let capacity=usize::try_from(program["encoder"]["inputs"][port]["shape"][1].as_u64().ok_or("E_MODEL: Writing narrative encoder extent")?)?;
    let tokenizer=&program["tokenizer"];let table=crate::native_program::value_bytes(tokenizer,b.max_bytes,0)?;
    b.reserve(table.checked_mul(4).ok_or("E_LIMIT: narrative tokenizer workspace")?)?;b.charge(table.div_ceil(16)+1,c)?;
    let pieces=super::token_pieces(tokenizer)?;
    let count=|value:&Value,b:&mut Budget,c:&AtomicBool|->Result<usize>{b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(value,b.max_bytes,0)?;
        b.reserve(extent.checked_mul(8).ok_or("E_LIMIT: narrative context projection")?)?;b.charge(extent.div_ceil(8)+1,c)?;
        Ok(super::encode_bytes(&serde_json::to_vec(value)?,tokenizer,&pieces,b,c)?.len())
    })};
    let baseline=count(context,b,c)?;
    if baseline>=capacity{return Ok(report);}
    // Select complete ranked proposition families with the real tokenizer.
    // A very large high-ranked family must not block all smaller relevant
    // families; skip it explicitly and continue. Byte-only tokenizers can
    // compute exact serialized length without rerunning BPE for every trial.
    let max_piece=pieces.values().map(Vec::len).max().unwrap_or(1);
    let byte_bound=capacity.saturating_sub(2).saturating_mul(max_piece);
    let simple_bytes=max_piece==1&&tokenizer["merges"].as_array().is_some_and(|v|v.is_empty());
    let template=json!({"schema":"asterion.manuscript-narrative/1",
        "epistemic":"prior-unaccepted-parser-readback; circumstances may change; quoted and hypothetical statements are not world facts",
        "columns":["section","commitment","speaker","atom","literalSha256","spanSha256"],"propositionFamilies":[]});
    context["manuscriptNarrative"]=template;
    let mut used=serde_json::to_vec(context)?.len();let mut selected=0usize;let mut selected_claims=0usize;let mut omitted=0usize;
    for group in &groups{
        let bytes=serde_json::to_vec(group)?.len();b.charge(bytes as u64+1,c)?;
        let more=bytes.saturating_add(usize::from(selected>0));let extent=used.saturating_add(more);
        if extent>byte_bound{omitted+=1;continue;}
        context["manuscriptNarrative"]["propositionFamilies"].as_array_mut().ok_or("E_TYPE: actual manuscript families")?.push(json!(group));
        let fits=if simple_bytes{extent.saturating_add(2)<=capacity}else{count(context,b,c)?<=capacity};
        if fits{used=extent;selected+=1;selected_claims+=group.len();}
        else{context["manuscriptNarrative"]["propositionFamilies"].as_array_mut().unwrap().pop();omitted+=1;}
    }
    if selected==0{context.as_object_mut().ok_or("E_TYPE: Writing context record")?.remove("manuscriptNarrative");return Ok(report);}
    let tokens=count(context,b,c)?;
    if tokens>capacity{return Err("E_INTEGRITY: exact narrative admission changed".into());}
    report["included"]=json!(selected_claims);report["applied"]=json!(true);
    report["selectedFamilies"]=json!(selected);report["omittedFamilies"]=json!(omitted);
    report["tokenCount"]=json!(tokens);report["capacity"]=json!(capacity);Ok(report)
}

fn independent_manuscript(program:&Value,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let protocol=&program["semanticProduction"];
    if protocol["schema"]!=PROTOCOL||protocol["acquiredComponent"]!="duplex-semantic-parser"{return super::decode_metered(program,inputs,source,b,c)}
    let carry=&inputs["controls"]["manuscriptSemanticCarry"];
    retain(inputs,b,c)?;retain(program,b,c)?;
    let mut contextual=inputs.clone();let mut producer=program.clone();let mut conditioning=Value::Null;
    if !carry.is_null(){
        let mut local=Budget::new(b.max_bytes.saturating_sub(b.live_bytes)/4,b.max_work.saturating_sub(b.work)/8);
        let attempt=(||->Result<(Value,Value)>{
            let parser_pin=digest("writing-actual-semantic-parser/1",&protocol["parser"],&mut local,c)?;
            let signatures=open_signatures(carry["sources"].as_array().into_iter().flatten().filter(|row|row["parserProgramDigest"]==parser_pin)
                .flat_map(|row|row["claims"].as_array().into_iter().flatten().map(|claim|&claim["atom"])),&mut local,c)?;
            let memory=json!({"signatures":signatures});let mut context=json!({"brief":inputs["captured_context"]});
            let report=narrative_context(program,&mut context,carry,&memory,protocol,&mut local,c)?;Ok((context,report))
        })();
        b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
        match attempt{
            Ok((context,report))=>{if report["applied"]==true{retain(&context,b,c)?;contextual["captured_narrative_context"]=context;producer["context_encode"]["input"]=json!("captured_narrative_context");}conditioning=report},
            Err(e)if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE_EXHAUSTED")=>{conditioning=json!({"schema":"asterion.writing-narrative-conditioning/1","applied":false,"reason":"current-production-resource-allocation","canonicalWrite":false,"independentAcceptance":false})},
            Err(e)=>return Err(e),
        }
    }
    let mut result=b.with_live_scope(|b|super::decode_metered(&producer,&contextual,source,b,c))?;retain(&result,b,c)?;
    // Observe actual completed prose under the remaining real grant. An
    // optional parser limited by hardware must not discard completed text.
    let mut completed=0usize;
    if let Some(rows)=result["values"].as_array_mut(){for row in rows{
        let literal=row["value"]["text"].as_str().ok_or("E_TYPE: actual independent Writing literal")?;
        let observed=b.with_live_scope(|b|observe(false,literal,&Value::Null,protocol,source,b,c)).and_then(|value|{retain(&value,b,c)?;Ok(value)});
        match observed{
            Ok(value)=>{if value["observerExecuted"]==true{completed+=1;}row["semanticReadback"]=value;},
            Err(e)if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE_EXHAUSTED")=>{break;},
            Err(e)=>return Err(e),
        }
    }}
    if !conditioning.is_null(){conditioning["retainedCandidateUsedNarrative"]=conditioning["applied"].clone();}
    result["semanticProduction"]=json!({"schema":PROTOCOL,"sourceMemory":Value::Null,"manuscriptNarrative":conditioning,
        "openAcquiredVocabulary":true,"observedCandidates":completed,"sourceConsistencyComplete":false,
        "observationSource":"actual-completed-literal-through-acquired-semantic-parser","independentAcceptance":false,"canonicalWrite":false});
    Ok(result)
}
pub(super) fn decode(program:&Value,inputs:&Value,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if program["observedAssociations"]!=true{return Ok(None);}
    let empty=Vec::new();let rows=inputs["visualKnowledge"].as_array().unwrap_or(&empty);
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
    if sources.is_empty(){
        if inputs["controls"]["retainManuscriptSemantics"]==true{return independent_manuscript(program,inputs,source,b,c).map(Some);}
        return Ok(None);
    }
    let protocol=&program["semanticProduction"];
    if protocol["schema"]!=PROTOCOL||protocol["acquiredComponent"]!="duplex-semantic-parser"{
        return Err("E_INCOMPLETE: Writing semantic source selection requires its retained acquired parse-back program".into());
    }
    let reasoning=kernel(b,c,|local|semantic_memory::compose(&json!(sources),&json!({}),local))?;
    let memory=&reasoning["memory"];
    // Both the complete premise graph and its separately tiered closure
    // condition actual learned construction. Source contradictions remain
    // explicit; no inference result is silently promoted to a world fact.
    let (mut context,mut retrieval)=if focused{
        b.with_live_scope(|b|focus::select(program,&inputs["captured_context"],&reasoning,b,c))?
    }else{(json!({"brief":inputs["captured_context"],"relationMemory":memory,
        "relationalReasoning":{"conclusions":reasoning["conclusions"],"contradictions":reasoning["contradictions"],"complete":reasoning["complete"]},
        "sourcePins":reasoning["sourcePins"]}),Value::Null)};
    let mut narrative=if let Some(carriage)=rows.first().and_then(|row|row.get("manuscriptNarrative")){
        // Optional memory preparation must leave the majority of the live
        // device/work grant for actual learned generation and parse-back.
        // Exceeding that allocation leaves the old source-conditioned path
        // intact; no manuscript is rejected or truncated to fit this view.
        let remaining=b.max_work.saturating_sub(b.work);let free=b.max_bytes.saturating_sub(b.live_bytes);
        let mut local=Budget::new(free/4,remaining/8);let mut trial=Value::Null;
        let measured=(||->Result<Value>{
            let extent=crate::native_program::value_bytes(&context,local.max_bytes,0)?;local.reserve(extent)?;
            trial=context.clone();narrative_context(program,&mut trial,carriage,memory,protocol,&mut local,c)
        })();
        b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
        match measured{
            Ok(report)=>{context=trial;report},
            Err(error)if error.to_string().starts_with("E_BUDGET")||error.to_string().starts_with("E_RESOURCE_EXHAUSTED")=>
                json!({"schema":"asterion.writing-narrative-conditioning/1","applied":false,"reason":"current-production-resource-allocation",
                    "independentAcceptance":false,"canonicalWrite":false}),
            Err(error)=>return Err(error),
        }
    }else{Value::Null};
    retain(&context,b,c)?;retain(&retrieval,b,c)?;retain(&narrative,b,c)?;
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
                if !narrative.is_null(){narrative["retainedCandidateUsedNarrative"]=json!(false);}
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
    if !narrative.is_null(){
        if narrative.get("retainedCandidateUsedNarrative").is_none(){narrative["retainedCandidateUsedNarrative"]=narrative["applied"].clone();}
        result["semanticProduction"]["manuscriptNarrative"]=narrative;
    }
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


#[cfg(test)]mod narrative_tests{
    #[test]fn complete_multilingual_windows_do_not_drop_unicode_or_overflow_the_parser(){
        let text="雪が降る。 The second sentence continues for a very long time. Fin.";
        let ranges=super::parser_windows(text,16,|part|Ok(part.len()+2)).unwrap();
        let mut cursor=0;let mut rebuilt=String::new();let mut forced=0;
        for (start,end,a,z,strong) in ranges{
            assert_eq!(a,cursor);assert!(end>start);assert!(z-a+2<=16);assert!(text.is_char_boundary(a)&&text.is_char_boundary(z));
            rebuilt.push_str(&text[a..z]);cursor=z;if !strong{forced+=1;}
        }
        assert_eq!(rebuilt,text);assert!(forced>0);
    }
    #[test]fn acquired_bridge_has_exact_multilingual_context_on_both_sides(){
        let text="Start 雪の鍵を拾い、それから帰った。End";
        let mut bounds=text.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(text.len());
        let edge=12;
        let (a,z,ba,bz)=super::parser_bridge(text,&bounds,0,edge,bounds.len()-1,25,|part|Ok(part.len()+2)).unwrap().unwrap();
        assert!(a<edge&&edge<z);assert_eq!(ba,bounds[a]);assert_eq!(bz,bounds[z]);assert!(bz-ba+2<=25);
        assert!(super::parser_bridge(text,&bounds,0,edge,bounds.len()-1,2,|part|Ok(part.len()+2)).unwrap().is_none());
    }
    use super::*;
    fn atom(negative:bool)->Value{json!({"predicate":"holds","scope":"scene-one","negative":negative,"arguments":[{"entity":"A","type":"character"},{"entity":"key","type":"object"}]})}
    fn claim(negative:bool,kind:&str,speaker:Value)->Value{json!({"atom":atom(negative),"commitment":kind,"speaker":speaker,"spanSha256":"b".repeat(64)})}
    #[test]fn independent_parser_infers_novel_typed_roles_without_external_knowledge()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let first=json!({"predicate":"unfamiliar-ritual","scope":"chapter","negative":false,"arguments":[{"entity":"雪","type":"traveller"},{"entity":"鍵","type":"relic"}]});
        let second=json!({"predicate":"unfamiliar-ritual","scope":"later","negative":true,"arguments":[{"entity":"火","type":"traveller"},{"entity":"鏡","type":"relic"}]});
        let inconsistent=json!({"predicate":"unfamiliar-ritual","scope":"quoted","negative":false,"arguments":[{"entity":"雪","type":"region"}]});
        let roles=open_signatures([&first,&second].into_iter(),&mut b,&c)?;
        assert_eq!(roles,json!({"unfamiliar-ritual":["traveller","relic"]}));
        assert_eq!(open_signatures([&first,&second,&inconsistent].into_iter(),&mut b,&c)?,json!({}));
        let schema=open_reading_schema(16,256,&mut b,&c)?;
        assert!(schema.to_string().contains("predicate"));assert!(!schema.to_string().contains("unfamiliar-ritual"));
        let reading=json!({"clauses":[{"claims":[{"atom":first},{"atom":second}]}]});
        let memory=open_reading_memory(&reading,&mut b,&c)?.unwrap();
        assert_eq!(memory["signatures"],roles);assert_eq!(memory["facts"],json!([]));assert_eq!(memory["rules"],json!([]));
        Ok(())
    }
    #[test]fn narrative_graph_recovers_older_related_scope_before_unrelated_recency()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);let parser="a".repeat(64);
        let atom=|predicate:&str,scope:&str,left:&str,right:&str|json!({"predicate":predicate,"scope":scope,"negative":false,"arguments":[{"entity":left,"type":"person"},{"entity":right,"type":"object"}]});
        let row=|section:u64,atom:Value|json!({"section":section,"literalSha256":"c".repeat(64),"parserProgramDigest":parser,
            "claims":[{"atom":atom,"commitment":"asserted","speaker":Value::Null,"spanSha256":"b".repeat(64)}]});
        let memory=json!({"signatures":{"seeks":["person","object"],"holds":["person","object"]}});
        let carry=json!({"schema":"asterion.writing-narrative-carriage/1","currentSection":8,"canonicalWrite":false,"independentAcceptance":false,"sources":[
            row(1,atom("holds","earlier","A","map")),row(2,atom("seeks","current","A","key")),row(7,atom("holds","remote","B","cup"))]});
        let groups=narrative_groups(&carry,&memory,&parser,"Return to the key",&mut b,&c)?;
        assert_eq!(groups.iter().map(|g|g[0][0].as_u64().unwrap()).collect::<Vec<_>>(),[2,1,7]);
        Ok(())
    }
    #[test]fn keeps_acquired_temporal_polarities_and_quoted_speaker_together()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);let parser="a".repeat(64);
        let memory=json!({"signatures":{"holds":["character","object"]}});
        let carry=json!({"schema":"asterion.writing-narrative-carriage/1","currentSection":5,"canonicalWrite":false,"independentAcceptance":false,"sources":[
            {"section":1,"literalSha256":"c".repeat(64),"parserProgramDigest":parser,"claims":[claim(false,"asserted",Value::Null)]},
            {"section":2,"literalSha256":"d".repeat(64),"parserProgramDigest":parser,"claims":[claim(true,"quoted",json!("B"))]},
            {"section":3,"literalSha256":"e".repeat(64),"parserProgramDigest":"f".repeat(64),"claims":[claim(true,"asserted",Value::Null)]},
            {"section":4,"literalSha256":"1".repeat(64),"parserProgramDigest":parser,"claims":[claim(true,"asserted",Value::Null)]}]});
        let groups=narrative_groups(&carry,&memory,&parser,"Return to A and the key",&mut b,&c)?;
        assert_eq!(groups.len(),1);assert_eq!(groups[0].len(),3);
        assert_eq!(groups[0].iter().map(|r|r[0].as_u64().unwrap()).collect::<Vec<_>>(),[1,2,4]);
        assert_eq!(groups[0][1][1],"quoted");assert_eq!(groups[0][1][2],"B");assert_eq!(groups[0][2][3]["negative"],true);Ok(())
    }
    #[test]fn conditions_actual_encoder_with_a_whole_temporal_family_without_changing_canonical_memory()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let protocol=json!({"parser":{"acquired":"actual-parser"}});
        let parser=digest("writing-actual-semantic-parser/1",&protocol["parser"],&mut b,&c)?;
        let memory=json!({"signatures":{"holds":["character","object"]},"canonical":"retained independently"});
        let carry=json!({"schema":"asterion.writing-narrative-carriage/1","currentSection":4,"canonicalWrite":false,"independentAcceptance":false,"sources":[
            {"section":1,"literalSha256":"c".repeat(64),"parserProgramDigest":parser,"claims":[claim(false,"asserted",Value::Null)]},
            {"section":2,"literalSha256":"d".repeat(64),"parserProgramDigest":parser,"claims":[claim(true,"quoted",json!("B"))]}]});
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let mut program=json!({"tokenizer":{"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]},
            "context_encode":{"token_input":"tokens"},"encoder":{"inputs":{"tokens":{"shape":[1,4096]}}}});
        let original=json!({"brief":"Return to A and the key","relationMemory":memory});let mut context=original.clone();
        let report=narrative_context(&program,&mut context,&carry,&memory,&protocol,&mut b,&c)?;
        assert_eq!(report["applied"],true);assert_eq!(report["included"],2);assert_eq!(context["relationMemory"],original["relationMemory"]);
        let family=&context["manuscriptNarrative"]["propositionFamilies"][0];assert_eq!(family[0][1],"asserted");assert_eq!(family[1][1],"quoted");
        program["encoder"]["inputs"]["tokens"]["shape"][1]=json!(16);let mut small=original.clone();
        assert_eq!(narrative_context(&program,&mut small,&carry,&memory,&protocol,&mut b,&c)?["applied"],false);assert_eq!(small,original);Ok(())
    }

}
