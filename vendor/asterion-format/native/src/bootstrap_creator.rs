//! File Creator lowering from acquired E09 and a separately acquired E07.
//! Historical qualification additionally requires the independent K06/G11/D23
//! witness. Operational initialization never claims that empirical acceptance.
use super::super::parse;
use super::finish::{contract, symbolically_bind};
use super::*;
#[path = "bootstrap_creator_graphs.rs"]
mod graphs;
#[path="bootstrap_creator_routing.rs"]mod routing;

// Acquisition study, learned head, demonstrated competency, additional heads.
const ROLES: [(&str, &str, &str, &[&str]); 8] = [
    (
        "native-construction",
        "native-construction",
        "knowledge-construction",
        &["context"],
    ),
    (
        "operator-induction",
        "operator-induction",
        "mechanism-construction",
        &["context"],
    ),
    (
        "source-image",
        "image-source-interpretation",
        "evidence-extraction",
        &["context", "image-source-features"],
    ),
    (
        "source-audio",
        "audio-source-interpretation",
        "evidence-extraction",
        &["context", "audio-source-features"],
    ),
    (
        "source-video",
        "video-source-interpretation",
        "evidence-extraction",
        &["context", "video-source-features"],
    ),
    (
        "source-geometry",
        "geometry-source-interpretation",
        "cross-representation",
        &["context", "observed-geometry-fields"],
    ),
    (
        "source-text",
        "text-source-interpretation",
        "evidence-extraction",
        &["context"],
    ),
    (
        "architecture-synthesis",
        "architecture-synthesis",
        "revision",
        &["context"],
    ),
];

fn dimension(x: &Value) -> Result<u64> {
    x.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or_else(|| "E_MODEL: bounded Creator profile dimension required".into())
}

// Witness input is never taken from an acquisition, student or learned output.
#[path = "bootstrap_creator_evidence.rs"]
mod evidence;
pub(super) fn project_full_pair(request:&Value,role:&str,page:&mut Value,b:&mut Budget<'_>)->Result<()> {
    if role!="native-construction" {return Ok(());}
    let Some(raw)=request["proposal"]["architecture"]["source"]["ownedAssets"]["initialCreator"]["lessons"][role].as_str() else{return Ok(());};
    let lesson=parse(raw.as_bytes(),b)?;
    if evidence::is_bundle(&lesson){
        page["fields"]=evidence::bundle_fields(request,&lesson,page,b)?;
    }else if matches!(lesson["schema"].as_str(),Some("asterion.creator-full-construction-lesson/1"|"asterion.creator-full-construction-lesson/2"|"asterion.creator-scoped-construction-lesson/1")) {
        page["fields"]=evidence::full_pair_fields(request,&lesson,b)?;
    }
    Ok(())
}


pub(super) fn bundle_count(request:&Value,b:&mut Budget<'_>)->Result<usize>{evidence::bundle_count(request,b)}
pub(super) fn bundle_identities(request:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{evidence::bundle_identities(request,b)}

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    if request["proposal"]["architecture"]["source"]["ownedAssets"]
        .get("initialCreator")
        .is_none()
    {
        return Ok(false);
    }
    b.with_memory_cap(b.limits.memory_bytes, |b| {
        evidence::read(request, work, b)?;
        graphs::recover(&request["proposal"]["architecture"], b)?;
        Ok(true)
    })
}

pub(super) fn validate(
    request: &Value,
    role: &str,
    page: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let role = ROLES
        .iter()
        .find(|r| r.0 == role)
        .ok_or("E_MODEL: Creator role")?
        .0;
    b.with_memory_cap(b.limits.memory_bytes, |b| {
        evidence::page(request, role, page, b)?;
        Ok(())
    })
}

fn heads(em: &mut Emitter<'_>, arch: &Value, lex: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let profile = &arch["source"]["creatorProfile"];
    let name = nonempty(profile, "id")?;
    let t = dimension(&profile["token_capacity"])?;
    if t < 2
        || dimension(&profile["context_capacity"])? < 7
        || name.len() > 128
        || !name
            .bytes()
            .all(|v| v.is_ascii_alphanumeric() || matches!(v, b'.' | b'-' | b'_'))
    {
        return Err("E_MODEL: invalid Creator resource profile".into());
    }
    let mut ids = json!({});
    let mut policy = json!({"beam_width":4,"max_tokens":t,"max_grammar_states":32768,
        "plausibility_log_margin":4.0,"max_interpretations":4});
    policy["revision"] = json!(hash(&serde_json::to_vec(&policy)?));
    for (key, g) in graphs::recover(arch, b)? {
        let op = format!("owned/{name}/{key}");
        let graph = em.fill(arch, g)?;
        let (program, kernel, boundary) = if key == "context" {
            let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex});
            p["encoder"] = graph;
            (
                p,
                "sequence.encode",
                contract("e09", &op, &["text"], &["context", "mask", "tokenCount"]),
            )
        } else if graph["entry"] == "sequence" {
            if let Some(modality) = key
                .strip_suffix("-source-interpretation")
                .filter(|k| *k != "text")
            {
                let shape = &graph["inputs"]["native"]["shape"];
                let count = dimension(&shape[1])?
                    .checked_sub(dimension(&profile["context_capacity"])?)
                    .filter(|n| *n > 0)
                    .ok_or("E_MODEL: absent Creator observation")?;
                ids[format!("{modality}Count")] = json!(count);
                ids[format!("{modality}Context")] = shape.clone();
                ids[format!("{modality}Mask")] = graph["inputs"]["native_mask"]["shape"].clone();
            }
            let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                "tokenizer":lex,"policy":policy,"token_input":"tokens","logits_output":"logits",
                "context_inputs":{"native":"context_tensor","native_mask":"context_mask"},
                "schema":{"type":"null"},"schema_input":"value_schema"});
            p["forward"] = graph;
            (
                p,
                "sequence.decode",
                contract(
                    "e09",
                    &op,
                    &["context_tensor", "context_mask", "value_schema"],
                    &["complete", "values", "decode_policy", "bounded_search"],
                ),
            )
        } else {
            let inputs = object(&graph, "inputs")?
                .keys()
                .map(String::as_str)
                .collect::<Vec<_>>();
            let outputs = object(&graph, "outputs")?
                .keys()
                .map(String::as_str)
                .collect::<Vec<_>>();
            let boundary = contract("e09", &op, &inputs, &outputs);
            (graph, "tensor.program", boundary)
        };
        if key == "context" {
            let mut record = program.clone();
            record["context_encode"]["input"] = json!("captured_context");
            record["context_encode"]["textOnly"] = json!(false);
            record["creatorWindowPolicy"] = json!("complete-row-separable/1");
            ids["context-record"] = json!(em.mechanism("creator/context-record", record, "sequence.encode",
                contract("e09", "creator/context-record", &["captured_context"], &["context","mask","tokenCount"]), true, b)?);
        }
        if key=="native-construction"{
            let mut expanded=program.clone();
            expanded["creatorWindowPolicy"]=json!("complete-row-separable/1");
            expanded["policy"]["windowPolicy"]=json!("complete-row-separable/1");
            // The decoder already reserves a structural-completion beam.
            // Large typed file trees need the actual grammar lower bound
            // in that lane; other lanes still compete on learned logits.
            expanded["policy"]["structural_progress"]=json!(true);
            expanded["policy"].as_object_mut().ok_or("E_MODEL: Creator decode policy")?.remove("revision");
            expanded["policy"]["revision"]=json!(hash(&serde_json::to_vec(&expanded["policy"])?));
            ids["construction-window"]=json!(em.mechanism("creator/construction-window",expanded,"sequence.decode",
                contract("e09","creator/construction-window",&["context_tensor","context_mask","value_schema"],
                    &["complete","values","decode_policy","bounded_search"]),true,b)?);
        }
        ids[key] = json!(em.mechanism(&op, program, kernel, boundary, true, b)?);
    }
    if em.primary.len() != 15 {
        return Err("E_MODEL: missing Creator heads".into());
    }
    Ok(ids)
}

// The ordinary read-only proposal must use the same complete structured
// context and typed construction head actually trained by Blueprint lessons.
// A brief is an objective, not observed evidence or publication authority.
fn direct_proposal_controller(controller:&mut Value,owner:&str,decoders:&BTreeMap<String,String>)->Result<()> {
    let constant=|v:Value|json!({"op":"const","value":v});
    let record=|fields:Value|json!({"op":"record","fields":fields});
    let derivative=json!({"op":"input","path":"/derivative"});
    let instruction=json!({"op":"input","path":"/instruction"});
    let mut fields=serde_json::Map::new();
    for key in ["availableAssets","availableResources","fittedKnowledge","fittedResources","retainedVocalKnowledge","semanticReferences"]{
        fields.insert(key.into(),constant(json!({})));
    }
    for key in ["nativeKernels","observedMechanisms"]{fields.insert(key.into(),constant(json!([])));}
    fields.insert("task".into(),record(json!({"objective":record(json!({"identity":constant(json!("Unaccepted Knowledge proposal")),
        "goals":record(json!({"profile":derivative.clone(),"purpose":instruction})),
        "constraints":constant(json!({"scope":"read-only proposal without supplied original evidence","ownerWrite":false,"canonicalWrite":false}))})),
        "evidence":constant(json!([]))})));
    let invocation=|kind:&str|->Result<Value>{
        let id=decoders.get(kind).ok_or("E_MODEL: direct Creator decoder missing")?;
        Ok(json!({"op":"get","path":"/result","value":{"op":"native.invoke","request":record(json!({
            "namespace":constant(json!(owner)),"revision":constant(json!("self")),"operation":constant(json!(id)),
            "inputs":record(json!({"captured_context":{"op":"var","name":"context"}}))}))}}))
    };
    // The existing controller already asserts the seven allowed derivatives.
    let mut decoded=invocation("K07")?;
    for kind in ["K06","K05","K04","K03","K02","K01"]{
        decoded=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[derivative.clone(),constant(json!(kind))]},
            "then":invocation(kind)?,"else":decoded});
    }
    let bindings=controller.pointer_mut("/body/value/bindings").and_then(Value::as_array_mut).ok_or("E_MODEL: direct Creator proposal binding")?;
    for (name,value) in [("context",record(Value::Object(fields))),("decoded",decoded)]{
        let binding=bindings.iter_mut().find(|row|row["name"]==name).ok_or("E_MODEL: direct Creator proposal binding missing")?;
        binding["value"]=value;
    }
    // A genuinely composed typed tree need not carry one continuous token
    // sequence. Preserve its actual composition receipt; never invent tokens.
    let receipt=controller.pointer_mut("/body/value/body/value/body/fields/objects/items/1/fields/payload/fields")
        .and_then(Value::as_object_mut).ok_or("E_MODEL: direct Creator proposal receipt")?;
    receipt.get_mut("tokens").ok_or("E_MODEL: direct Creator proposal token receipt")?["default"]=constant(Value::Null);
    receipt.insert("composition".into(),json!({"op":"get","value":{"op":"var","name":"selected"},"path":"/composition","default":constant(Value::Null)}));
    // Keep the existing complete, non-ambiguous typed proposal validation,
    // seed-bound identity, result objects and pending independent review.
    Ok(())
}

fn production(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    ids: &Value,
    templates: &mut Value,
    direct_blueprint:bool,
    b: &mut Budget<'_>,
) -> Result<String> {
    let profile = &arch["source"]["creatorProfile"];
    let n = dimension(&profile["context_capacity"])?;
    let mut observations = json!({});
    let routed_heads=routing::declarations(em,ids,b)?;
    for modality in ["image", "audio", "video", "geometry", "text"] {
        let name = format!("interpret/{modality}");
        let decoder = format!("{modality}-source-interpretation");
        let mut keys = vec!["context", &decoder];
        let mut inputs = vec!["text", "value_schema"];
        let features = format!("{modality}-source-features");
        match modality {
            "geometry" => {
                keys.push("observed-geometry-fields");
                inputs.extend(["labels", "fields", "adjacency", "valid"]);
            }
            "text" => {}
            _ => {
                keys.push(&features);
                inputs.push("media");
            }
        }
        let mut program = templates["observations"][modality].take();
        symbolically_bind(&mut program, ids)?;
        routing::bind(&mut program,&routed_heads,None,b)?;
        em.mechanism(
            &name,
            program,
            "native.program",
            contract(
                "e09",
                &name,
                &inputs,
                &["complete", "values", "decode_policy", "bounded_search"],
            ),
            true,
            b,
        )?;
        let roots = em.exports[&name]["closureRoots"]
            .as_array_mut()
            .ok_or("E_MODEL: Creator observation roots")?;
        for k in keys {
            roots.push(json!({"table":"mechanisms","id":nonempty(ids,k)?}));
        }
        observations[modality] = json!(name);
    }
    let types = &templates["knowledge"];
    let mut controller = templates["construction"].clone();
    let mut decoder_roots=BTreeMap::new();
    if direct_blueprint {
        for kind in ["K01","K02","K03","K04","K05","K06","K07"]{
            let op=if kind=="K07"{"creator/propose-taxonomy".to_owned()}else{format!("creator/decode-full/{kind}")};
            decoder_roots.insert(kind.to_owned(),nonempty(&em.exports[&op],"object")?.to_owned());
        }
        direct_proposal_controller(&mut controller,namespace,&decoder_roots)?;
    }
    symbolically_bind(&mut controller, ids)?;
    if direct_blueprint{
        routing::bind_proposal(&mut controller,&routed_heads,&decoder_roots.values().map(String::as_str).collect(),b)?;
    }else{routing::bind(&mut controller,&routed_heads,None,b)?;}
    let name = "produce/knowledge-proposal";
    let mid = em.mechanism(
        name,
        controller,
        "native.program",
        templates["productionContract"].clone(),
        true,
        b,
    )?;
    em.records["mechanisms"][&mid]["payload"]["mode"] = json!("creative");
    let closure = em.exports[name]["closureRoots"]
        .as_array_mut()
        .ok_or("E_MODEL: Creator production roots")?;
    if direct_blueprint{
        for id in decoder_roots.values(){closure.push(json!({"table":"mechanisms","id":id}));}
        for k in ["context-record","construction-window"]{closure.push(json!({"table":"mechanisms","id":nonempty(ids,k)?}));}
    }else{
        for k in ["context", "native-construction"] {closure.push(json!({"table":"mechanisms","id":nonempty(ids,k)?}));}
    }
    let mut production_card=json!({
        "title":"File Creator","actions":{"produce":{"operation":name,"mode":"creative"}},
        "actionLabels":{"produce":"Construct Knowledge"},"inputSlots":[],
        "parameterControls":[{"id":"derivative","label":"Knowledge type","type":"choice","choices":types},
            {"id":"instruction","label":"Construction brief","type":"text"}],
        "nativeStateRetained":true,"contextCapacity":n,"tokenCapacity":profile["token_capacity"],
        "observationWindows":profile["observation_profiles"],"interpretationOperations":observations,
        "mechanism":mid,"independentAdmissionRequired":true});
    if routed_heads.as_object().is_some_and(|v|!v.is_empty()){
        production_card["textSpecialistPolicy"]=json!(crate::native_session::text_specialists::POLICY);
    }
    let production=em.object("production","owned:production-interface",production_card,b)?;
    let instruction_schema=if direct_blueprint{json!({"type":"string","minLength":1})}else{json!({"type":"string","minLength":1,"maxLength":n-6})};
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"File Creator"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            (name):{"input_schema":{"type":"object","properties":{
                "instruction":instruction_schema,"derivative":{"enum":types}},
                "required":["instruction","derivative"],"additionalProperties":false},"referents":[production]}}}),b)
}

// These are the existing portable complete-file compiler programs. They
// contain no model weights or predetermined Knowledge; the decoder is the
// actual acquired construction head. An undersized head returns its existing
// explicit capacity error rather than shortening the evidence or inventing a file.
fn semantic_blueprint_training(request:&Value,b:&mut Budget<'_>)->Result<bool>{
    let Some(raw)=request["proposal"]["architecture"]["source"]["ownedAssets"]["initialCreator"]["lessons"]["native-construction"].as_str()
        else{return Ok(false);};
    let lesson=parse(raw.as_bytes(),b)?;
    Ok(matches!(lesson["schema"].as_str(),Some("asterion.creator-full-construction-lesson/2"|"asterion.creator-scoped-construction-lesson/1"))||evidence::is_bundle(&lesson))
}
/// Re-lowering a historic signed acquisition must not silently revise its
/// operation program. Only a signed construction brief carrying the new
/// independent type declaration opts its direct Blueprint into V2. Inspect
/// the source brief, never the paired answer or held evaluation values.
fn structured_type_contract_training(request:&Value,b:&mut Budget)->Result<bool>{
    let lesson=parse(evidence::construction_lesson(request)?.as_bytes(),b)?;
    fn declared(row:&Value,b:&mut Budget)->Result<bool>{
        let brief=parse(nonempty(row,"brief")?.as_bytes(),b)?;
        Ok(brief["task"]["objective"]["constraints"].get("structuredOutputTypes").is_some())
    }
    if evidence::is_bundle(&lesson){
        for row in lesson["pairs"].as_array().ok_or("E_EVIDENCE: exact Creator construction roster")?{
            if declared(row,b)?{return Ok(true)}
        }Ok(false)
    }else if matches!(lesson["schema"].as_str(),Some("asterion.creator-full-construction-lesson/2"|"asterion.creator-scoped-construction-lesson/1")){
        declared(&lesson,b)
    }else{Ok(false)}
}
// A corrective decode receives the actual structural deficiency alongside
// the complete original evidence, never an evaluator's expected answer.
// Reuse this exact expression when retaining the independently reviewed
// teaching context so it is byte-equivalent to the corrective decoder input.
fn creator_diagnostic_context(base:Value,unresolved:Value)->Value{
    let constant=|value:Value|json!({"op":"const","value":value});
    let record=|fields:Value|json!({"op":"record","fields":fields});
    let merge=|a:Value,z:Value|json!({"op":"merge","replace":true,"args":[a,z]});
    let task=json!({"op":"get","value":base.clone(),"path":"/task"});
    let diagnostic=record(json!({"schema":constant(json!("asterion.creator-structural-correction/1")),
        "epistemic":constant(json!("unaccepted-proposal-deficiency")),"observation":unresolved,
        "direction":constant(json!("Resolve the observed structural deficiency using the original evidence and actual competing typed proposal alternatives. Preserve coherent disjoint source material where applicable; no competing proposal is a canonical fact."))}));
    merge(base,record(json!({"task":merge(task,record(json!({"compositionDiagnostics":diagnostic})))})))
}
fn creator_grounding_context(base:Value,observation:Value)->Value{
    let constant=|value:Value|json!({"op":"const","value":value});
    let record=|fields:Value|json!({"op":"record","fields":fields});
    let merge=|a:Value,z:Value|json!({"op":"merge","replace":true,"args":[a,z]});
    let task=json!({"op":"get","value":base.clone(),"path":"/task"});
    let diagnostic=record(json!({
        "schema":constant(json!("asterion.creator-source-correction/1")),
        "epistemic":constant(json!("conditional-source-local-observation")),
        "observation":observation,
        "direction":constant(json!("Resolve measured source-interval contradictions and mismatched explicitly attributed acquired joint bindings using the original evidence. Preserve the same source scope and existing supported relationships. Copy a complete observed alternative rather than combining its fields with another. Source interpretations are hypotheses, not canonical facts; original text order is not story event order. If reproducing a cross-original or cross-modal witness, preserve its exact source record addresses and actual comparison, including ambiguous or conflicting projection. Do not equate independent scenes, identities or causal conclusions. For a written Methodology, correct demonstrably impossible native rule dependencies using the exact author source and preserve all nonimplicated rules, rule IDs and byte spans. A synthetic executable witness checks consistency, not author meaning or artistic quality. Mark unresolved evidence."))
    }));
    merge(base,record(json!({"task":merge(task,record(json!({"sourceGroundingDiagnostics":diagnostic})))})))
}
fn knowledge_compilers(em: &mut Emitter<'_>, ids: &Value, blueprint:bool, structured_sections:bool, typed_sections:bool, lex:&Value, trained:usize, b: &mut Budget<'_>) -> Result<()> {
    use std::io::Read;
    let routed_heads=routing::declarations(em,ids,b)?;
    let compilers: [(&str, &[u8]);6] = [
        ("K01",include_bytes!("creator_provider_k01.json.gz")),
        ("K02",include_bytes!("creator_provider_k02.json.gz")),
        ("K03",include_bytes!("creator_provider_k03.json.gz")),
        ("K04",include_bytes!("creator_provider_k04.json.gz")),
        ("K05",include_bytes!("creator_provider_k05.json.gz")),
        ("K06",include_bytes!("creator_provider_k06.json.gz")),
    ];
    let constant = |value:Value| json!({"op":"const","value":value});
    let invocation = |operation:&str, inputs:Value| json!({"op":"get","path":"/result",
        "value":{"op":"native.invoke","request":{"op":"record","fields":{
            "namespace":constant(ids["owner"].clone()),"revision":constant(json!("self")),
            "operation":constant(ids[operation].clone()),"inputs":{"op":"record","fields":inputs}}}}});
    for (profile, compressed) in compilers {
        let limit=b.limits.memory_bytes/8;
        let mut bytes=Vec::new();
        flate2::read::GzDecoder::new(compressed).take(limit.saturating_add(1)).read_to_end(&mut bytes)?;
        if bytes.len() as u64>limit {return Err("E_RESOURCE: native Knowledge compiler workspace".into());}
        let mut source=parse(&bytes,b)?;
        if source["profile"]!=profile {return Err("E_INTEGRITY: Knowledge compiler profile".into());}
        let mut schema=source["value_schema"].take();
        // The existing specialist compiler consumes this owned data member.
        // Teach the connected decoder its type before ranking completions;
        // the compiler's independent semantic verification remains unchanged.
        schema["knowledgeDomain"]=json!(match profile{
            "K01"=>"character","K02"=>"methodology","K03"=>"theme",
            "K04"=>"style","K05"=>"artist","K06"=>"motion",
            _=>return Err("E_TYPE: Creator Knowledge compiler domain".into())
        });
        // A retained revision keeps the exact wire taught to its head.
        // Old personal/full-pair journals must not silently switch grammars.
        if !blueprint {
            schema.as_object_mut().ok_or("E_TYPE: Creator decoder schema")?.remove("semanticBlueprintTree");
            let keys=["assertions","content","data","derivative","discovery","exports","mechanisms","objects","operations","relations","uncertainty"];
            schema["properties"]["nodes"]["minItems"]=json!(12);
            let root=&mut schema["properties"]["nodes"]["prefixItems"][0]["properties"]["o"];
            root["minItems"]=json!(keys.len());
            root["prefixItems"]=json!(keys.iter().map(|key|json!({"const":key})).collect::<Vec<_>>());
        }
        let name=format!("creator/decode-full/{profile}");
        let input=json!({"op":"input","path":"/captured_context"});
        let variable=|name:&str|json!({"op":"var","name":name});
        let get=|value:Value,path:&str|json!({"op":"get","value":value,"path":path});
        let record=|fields:Value|json!({"op":"record","fields":fields});
        let call=|name:&str,args:Vec<Value>|json!({"op":"call","name":name,"args":args});
        let merge=|a:Value,z:Value|json!({"op":"merge","replace":true,"args":[a,z]});
        let one=|context:Value|{
            let value_schema=if structured_sections{json!({"op":if typed_sections{"creator.structured-section-schema-v2"}else{"creator.structured-section-schema-v1"},"schema":constant(schema.clone()),"context":context.clone()})}
                else{constant(schema.clone())};
            json!({"op":"let","bindings":[{"name":"encoded","value":invocation("context-record",json!({"captured_context":context}))}],
             "body":invocation("construction-window",json!({"context_tensor":get(variable("encoded"),"/context"),"context_mask":get(variable("encoded"),"/mask"),
                 "value_schema":value_schema}))})
        };
        // Retained qualification paths or legacy full-tree teachers keep
        // their exact old mechanism. New operational semantic Blueprint
        // editions may compose independently decoded source groups when
        // the complete actual context outgrows its acquired training extent.
        let decoder=if blueprint&&em.creator_operational {
            let group=variable("group");
            let context=merge(input.clone(),record(json!({"task":merge(get(input.clone(),"/task"),get(group.clone(),"/taskPatch"))})));
            let fragments=json!({"op":"map","value":get(variable("partition"),"/groups"),"itemName":"group","body":record(json!({
                "roots":get(group.clone(),"/roots"),"partitionReceipt":get(group,"/partitionReceipt"),"decoded":call("decode-one",vec![context])}))});
            let whole=call("decode-one",vec![input.clone()]);
            let unresolved=get(variable("composed"),"/bounded_search/composition");
            let recovery=record(json!({"state":constant(json!("whole-context-recovery")),"unresolvedAttempt":unresolved.clone()}));
            let fallback_values=json!({"op":"map","value":get(variable("fallback"),"/values"),"itemName":"candidate",
                "body":merge(variable("candidate"),record(json!({"composition":recovery})))});
            let fallback_search=merge(get(variable("fallback"),"/bounded_search"),record(json!({"compositionAttempt":unresolved})));
            let correction=creator_diagnostic_context(input.clone(),get(variable("composed"),"/bounded_search/composition"));
            let whole_fallback=json!({"op":"let","bindings":[{"name":"fallback","value":call("decode-one",vec![correction])}],
                "body":{"op":"creator.reconcile-proposals","original":variable("composed"),"revised":merge(variable("fallback"),record(json!({"bounded_search":fallback_search,"values":fallback_values})))}});
            let compact=variable("compact_cross_source");
            let actual_recovery=json!({"op":"let","bindings":[{"name":"compact_decoded","value":call("decode-one",vec![get(compact.clone(),"/context")])},
                {"name":"compact_recovered","value":{"op":"creator.reconcile-partition-recovery","original":variable("composed"),
                    "revised":variable("compact_decoded"),"plan":compact.clone()}}],
                "body":{"op":"if","condition":get(variable("compact_recovered"),"/complete"),
                    "then":variable("compact_recovered"),"else":whole_fallback.clone()}});
            let fallback=json!({"op":"let","bindings":[{"name":"compact_cross_source","value":{"op":"creator.plan-partition-recovery",
                "original":variable("composed"),"context":input.clone(),"tokenizer":constant(lex.clone()),"trainedContextSlots":constant(json!(trained))}}],
                "body":{"op":"if","condition":{"op":"compare","operator":"ne","args":[compact,constant(Value::Null)]},
                    "then":actual_recovery,"else":whole_fallback}});
            json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
                "functions":{"decode-one":{"parameters":["context"],"body":one(variable("context"))}},
                "body":{"op":"let","bindings":[{"name":"partition","value":{"op":if structured_sections{"creator.partition-context-v4"}else{"creator.partition-context-v3"},"context":input,
                    "tokenizer":constant(lex.clone()),"trainedContextSlots":constant(json!(trained))}}],
                    "body":{"op":"if","condition":get(variable("partition"),"/partitioned"),
                        "then":{"op":"let","bindings":[{"name":"fragments","value":fragments},
                            {"name":"composed","value":{"op":if structured_sections{"creator.compose-proposals-v9"}else{"creator.compose-proposals-v8"},"fragments":variable("fragments"),"context":input.clone(),
                                "roots":get(variable("partition"),"/sourceRoots")}}],
                            "body":{"op":"if","condition":get(variable("composed"),"/complete"),"then":variable("composed"),"else":fallback}},
                        "else":whole}}})
        }else{json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":one(input.clone())})};
        let mut decoder=decoder;
        if blueprint&&em.creator_operational {
            // Source grounding is based on actual local raster coordinates;
            // it cannot supply an answer key or turn provisional labels into truth.
            let initial=decoder["body"].take();
            let grounded=|decoded:Value,context:Value|json!({"op":if profile=="K01"{"creator.ground-proposals-v9"}else if profile=="K03"{"creator.ground-proposals-v19"}else if profile=="K05"{"creator.ground-proposals-v7"}else if profile=="K02"{"creator.ground-proposals-v18"}else if profile=="K06"{"creator.ground-proposals-v16"}else{"creator.ground-proposals-v4"},"decoded":decoded,"context":context});
            // Actual source-local iterative learned correction: preserve
            // complete previously correct structure and re-ground each
            // replacement under the full original source and owner context.
            let measured=grounded(initial,input.clone());
            let measured=if profile=="K03"{json!({"op":"creator.select-theme-frontier","decoded":measured,"context":input.clone()})}else{measured};
            decoder["body"]=json!({"op":"creator.repair-source-iteratively-v4","original":measured,
                "context":input.clone(),"tokenizer":constant(lex.clone()),"trainedContextSlots":constant(json!(trained))});
        }
        routing::bind(&mut decoder,&routed_heads,None,b)?;
        let decoder_id=em.mechanism(&name,decoder,"native.program",
            contract("e09",&name,&["captured_context"],&["complete","values","decode_policy","bounded_search"]),true,b)?;
        let roots=em.exports[&name]["closureRoots"].as_array_mut().ok_or("E_MODEL: Creator decoder roots")?;
        for key in ["context-record","construction-window"] {
            roots.push(json!({"table":"mechanisms","id":nonempty(ids,key)?}));
        }
        let name=format!("construct/file/{profile}/main");
        let mut program=source["compiler"].take();
        if blueprint&&em.creator_operational {
            // Build actual source relations before both the acquired decoder
            // and its retained training pair consume the captured context.
            // Raw originals and uncertain hypotheses remain distinct.
            let binding=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator context binding")?
                .iter_mut().find(|row|row["name"]=="captured_context").ok_or("E_MODEL: Creator captured context")?;
            let mut context=binding["value"].take();
            if matches!(profile,"K02"|"K06"){
                context=json!({"op":"merge","replace":true,"args":[context,{"op":"record","fields":{"ownerExportPolicy":{"op":"input","path":"/objective/export_policy"}}}]});
            }
            let measured_context=json!({"op":if profile=="K01"{"creator.structure-evidence-v15"}else if profile=="K03"{"creator.structure-evidence-v21"}else if profile=="K05"{"creator.structure-evidence-v16"}else if profile=="K04"{"creator.structure-evidence-v18"}else if profile=="K06"{"creator.structure-evidence-v13"}else if profile=="K02"{"creator.structure-evidence-v20"}else{"creator.structure-evidence-v3"},"context":context});
            let analogical_context=if matches!(profile,"K01"|"K03"|"K04"|"K05"|"K06"){
                json!({"op":"creator.structure-analogical-evidence-v1","context":measured_context,"tokenizer":constant(lex.clone()),"trainedContextSlots":constant(json!(trained))})
            }else{measured_context};
            binding["value"]=if matches!(profile,"K01"|"K03"|"K05"|"K06"){
                json!({"op":"creator.structure-acoustic-relations-v1","context":analogical_context,"tokenizer":constant(lex.clone()),"trainedContextSlots":constant(json!(trained))})
            }else{analogical_context};
            if profile=="K06"{
                // Preserve independently computed phase intent in the actual signed K06 data.
                let bindings=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator Motion profile data")?;
                let at=bindings.iter().rposition(|row|row["name"]=="data").ok_or("E_MODEL: Creator Motion final data")?;
                let prior=bindings[at]["value"].take();
                bindings[at]["value"]=json!({"op":"merge","replace":true,"args":[prior,
                    {"op":"record","fields":{"motionPhaseIntent":{"op":"get","value":variable("captured_context"),
                        "path":"/task/motionPhaseSynthesis","default":constant(Value::Null)}}}]});
            }
            if profile=="K02"{
                // Persist exact conditional source interpretation separately
                // from the learned written-policy law. It is advisory until
                // a consumer checks its source or the owner qualifies it.
                let bindings=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator Methodology profile data")?;
                let at=bindings.iter().rposition(|row|row["name"]=="data").ok_or("E_MODEL: Creator Methodology final data")?;
                let prior=bindings[at]["value"].take();
                bindings[at]["value"]=json!({"op":"merge","replace":true,"args":[prior,
                    {"op":"record","fields":{"authoredProcedureIntent":{"op":"get","value":variable("captured_context"),
                        "path":"/task/authoredProcedureSynthesis","default":constant(Value::Null)}}}]});
            }
            if profile=="K04"{
                let bindings=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator Art Style profile data")?;
                let at=bindings.iter().rposition(|row|row["name"]=="data").ok_or("E_MODEL: Creator Art Style final data")?;
                let prior=bindings[at]["value"].take();
                bindings[at]["value"]=json!({"op":"merge","replace":true,"args":[prior,
                    {"op":"record","fields":{"styleReferenceEvidence":{"op":"get","value":variable("captured_context"),
                        "path":"/task/styleReferenceSynthesis","default":constant(Value::Null)}}}]});
            }
            if profile=="K05"{
                let bindings=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator Artist profile data")?;
                let at=bindings.iter().rposition(|row|row["name"]=="data").ok_or("E_MODEL: Creator Artist final data")?;
                let prior=bindings[at]["value"].take();
                bindings[at]["value"]=json!({"op":"merge","replace":true,"args":[prior,
                    {"op":"record","fields":{"artistReferenceDynamics":{"op":"get","value":variable("captured_context"),
                        "path":"/task/artistDynamicsSynthesis","default":constant(Value::Null)},
                        "artistAcquiredDescriptions":{"op":"get","value":variable("captured_context"),"path":"/task/artistAcquiredDescriptions","default":constant(Value::Null)}}}]});
            }
            if profile=="K01"{
                let bindings=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: Creator Character profile data")?;
                let at=bindings.iter().rposition(|row|row["name"]=="data").ok_or("E_MODEL: Creator Character final data")?;
                let prior=bindings[at]["value"].take();
                bindings[at]["value"]=json!({"op":"merge","replace":true,"args":[prior,
                    {"op":"record","fields":{"characterLocalAppearanceEvidence":{"op":"get","value":variable("captured_context"),
                        "path":"/task/characterLocalAppearance","default":constant(Value::Null)}}}]});
            }
            // Store measured composition provenance beside, not inside, the
            // exact signed training-pair wire. Reopened downstream review can
            // distinguish composed teaching from a single learned decode.
            let fields=program.pointer_mut("/body/body/fields/nativeCandidate/fields/construction/fields")
                .and_then(Value::as_object_mut).ok_or("E_MODEL: Creator construction receipt location")?;
            if fields.contains_key("composition"){return Err("E_MODEL: duplicate Creator composition receipt".into());}
            fields.insert("composition".into(),json!({"op":"get","value":variable("choice"),"path":"/composition","default":constant(Value::Null)}));
            fields.insert("sourceGrounding".into(),json!({"op":"get","value":variable("choice"),"path":"/sourceGrounding","default":constant(Value::Null)}));
            fields.insert("authoredMoleculeEnactment".into(),json!({"op":"get","value":variable("choice"),"path":"/authoredMoleculeEnactment","default":constant(Value::Null)}));
            if profile=="K02"{fields.insert("authoredProcedureEnactment".into(),json!({"op":"get","value":variable("choice"),"path":"/authoredProcedureEnactment","default":constant(Value::Null)}));}
            if profile=="K06"{fields.insert("authoredMotionEnactment".into(),json!({"op":"get","value":variable("choice"),"path":"/authoredMotionEnactment","default":constant(Value::Null)}));}
            if profile=="K03"{fields.insert("learnedSceneElaborationEnactment".into(),json!({"op":"get","value":variable("choice"),"path":"/learnedSceneElaborationEnactment","default":constant(Value::Null)}));fields.insert("learnedThemeFrontier".into(),json!({"op":"get","value":variable("choice"),"path":"/learnedThemeFrontier","default":constant(Value::Null)}));fields.insert("authoredPhysicalEnactment".into(),json!({"op":"get","value":variable("choice"),"path":"/authoredPhysicalEnactment","default":constant(Value::Null)}));}
            // Preserve the actual corrected context for subsequent learning.
            // Ordinary and successfully composed candidates keep the full
            // original context; no held-out result or generated answer enters it.
            fields.insert("sourceLocalRepair".into(),json!({"op":"get","value":variable("choice"),"path":"/composition/sourceLocalRepairHistory","default":constant(Value::Null)}));
            fields.insert("sourceRepairTeaching".into(),json!({"op":"get","value":variable("choice"),"path":"/sourceRepairTeaching","default":constant(Value::Null)}));
            fields.insert("compactCrossSourceTeaching".into(),json!({"op":"get","value":variable("choice"),"path":"/compactCrossSourceTeaching","default":constant(Value::Null)}));
            let pair=fields.get_mut("trainingPair").and_then(|value|value["fields"].as_object_mut())
                .ok_or("E_MODEL: actual Creator training context receipt")?;
            // The authored heavy-atom hierarchy is a source-bound native
            // operation on an already exact proposal. Do not relabel its
            // deterministic output as the decoder's own training target.
            pair.insert("tree".into(),json!({"op":"get","value":variable("choice"),"path":"/preReconciliationTree",
                "default":{"op":"get","value":variable("choice"),"path":"/preEnactmentTree","default":get(variable("choice"),"/value")}}));
            let state=json!({"op":"get","value":variable("choice"),"path":"/composition/state","default":constant(Value::Null)});
            let correction=creator_diagnostic_context(variable("captured_context"),get(variable("choice"),"/composition/unresolvedAttempt"));
            let source_correction=creator_grounding_context(variable("captured_context"),get(variable("choice"),"/composition/unresolvedAttempt"));
            pair.insert("context".into(),json!({"op":"if","condition":{"op":"or","args":[{"op":"compare","operator":"eq","args":[state.clone(),constant(json!("whole-context-recovery"))]},
                    {"op":"compare","operator":"eq","args":[state.clone(),constant(json!("whole-context-recovery-with-disjoint-source-preservation"))]}]},
                "then":correction,"else":{"op":"if","condition":{"op":"compare","operator":"eq","args":[state,constant(json!("source-grounding-recovery"))]},
                    "then":source_correction,"else":variable("captured_context")}}));
            // Do not teach the deterministic splice as a complete learned
            // output. Only an exactly equivalent actual corrective decode
            // can be a full construction pair. Other exact raw attempts are
            // retained as scoped evidence, not admitted as full-tree lessons.
            let legacy_pair=fields["trainingPair"].take();
            let repair=get(variable("choice"),"/sourceRepairTeaching");
            let full=json!({"op":"get","value":repair.clone(),"path":"/fullEquivalent","default":constant(json!(false))});
            let scoped=record(json!({"schema":{"op":"if","condition":full,"then":constant(json!("asterion.creator-construction-pair/1")),
                "else":constant(json!("asterion.creator-local-repair-evidence/1"))},
                "tree":get(repair.clone(),"/tree"),"context":get(repair,"/context")}));
            fields.insert("trainingPair".into(),json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[
                {"op":"get","value":variable("choice"),"path":"/composition/state","default":constant(Value::Null)},constant(json!("source-local-iterative-recovery"))]},
                "then":scoped,"else":legacy_pair}));
            // A compact same-original recovery is a learned local correction,
            // not a whole-original construction lesson. Retain the actual raw
            // attempt and context; do not teach the deterministic splice.
            let previous_pair=fields["trainingPair"].take();
            fields.insert("compactDocumentTeaching".into(),json!({"op":"get","value":variable("choice"),"path":"/compactDocumentTeaching","default":constant(Value::Null)}));
            let doc=get(variable("choice"),"/compactDocumentTeaching");
            let doc_pair=record(json!({"schema":constant(json!("asterion.creator-local-repair-evidence/1")),
                "tree":get(doc.clone(),"/tree"),"context":get(doc,"/context")}));
            fields.insert("trainingPair".into(),json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[
                {"op":"get","value":variable("choice"),"path":"/composition/state","default":constant(Value::Null)},constant(json!("compact-document-learned-recovery"))]},
                "then":doc_pair,"else":previous_pair}));
            let current_pair=fields["trainingPair"].take();
            let compact_teaching=get(variable("choice"),"/compactCrossSourceTeaching");
            let compact_pair=record(json!({"schema":constant(json!("asterion.creator-compact-cross-source-evidence/1")),
                "tree":get(compact_teaching.clone(),"/tree"),"context":get(compact_teaching,"/context")}));
            fields.insert("trainingPair".into(),json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[
                {"op":"get","value":variable("choice"),"path":"/composition/state","default":constant(Value::Null)},constant(json!("compact-cross-source-learned-recovery"))]},
                "then":compact_pair,"else":current_pair}));
        }
        symbolically_bind(&mut program,&json!({"owner":ids["owner"],"direct-construction-decoder":decoder_id}))?;
        routing::bind(&mut program,&routed_heads,Some(&decoder_id),b)?;
        let boundary=contract("e09",&name,&["evidence","objective","seed"],&["nativeCandidate"]);
        let mid=em.mechanism(&name,program,"native.program",boundary,true,b)?;
        em.records["mechanisms"][&mid]["payload"]["mode"]=json!("creative");
        let roots=em.exports[&name]["closureRoots"].as_array_mut().ok_or("E_MODEL: Creator compiler roots")?;
        roots.push(json!({"table":"mechanisms","id":decoder_id}));
        for key in ["context-record","construction-window"] {
            roots.push(json!({"table":"mechanisms","id":nonempty(ids,key)?}));
        }
    }
    // K07 owns its own index authority. E09 may learn and return a
    // noncanonical typed proposal, never a complete package or mutation.
    if blueprint&&em.creator_operational{
        let mut bytes=Vec::new();
        flate2::read::GzDecoder::new(&include_bytes!("creator_provider_k06.json.gz")[..]).take(b.limits.memory_bytes/8+1).read_to_end(&mut bytes)?;
        if bytes.len()as u64>b.limits.memory_bytes/8{return Err("E_RESOURCE: Creator taxonomy proposal schema".into())}
        let mut source=parse(&bytes,b)?;let mut schema=source["value_schema"].take();
        schema["properties"]["derivative"]["const"]=json!("K07");schema["knowledgeDomain"]=json!("taxonomy");
        let encoded=json!({"op":"var","name":"encoded"});
        let get=|value:Value,path:&str|json!({"op":"get","value":value,"path":path});
        let mut program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
            "body":{"op":"let","bindings":[{"name":"encoded","value":invocation("context-record",json!({"captured_context":{"op": "input","path":"/captured_context"}}))}],
                "body":{"op":"merge","replace":true,"args":[invocation("construction-window",json!({"context_tensor":get(encoded.clone(),"/context"),"context_mask":get(encoded,"/mask"),
                    "value_schema":constant(schema)})),constant(json!({"proposalOnly":true,"canonicalWrite":false}))]}}});
        let mut view_program=program.clone();
        let decoded=view_program["body"].take();
        view_program["body"]=json!({"op":"creator.taxonomy-draft-view","decoded":decoded,"context":{"op":"input","path":"/captured_context"}});
        routing::bind(&mut program,&routed_heads,None,b)?;
        routing::bind(&mut view_program,&routed_heads,None,b)?;
        let name="creator/propose-taxonomy";
        em.mechanism(name,program,"native.program",contract("e09",name,&["captured_context"],&["complete","values","decode_policy","bounded_search","proposalOnly","canonicalWrite"]),true,b)?;
        let roots=em.exports[name]["closureRoots"].as_array_mut().ok_or("E_MODEL: taxonomy proposal closure")?;
        for key in ["context-record","construction-window"]{roots.push(json!({"table":"mechanisms","id":nonempty(ids,key)?}));}
        let view="creator/propose-taxonomy-view";
        em.mechanism(view,view_program,"native.program",contract("e09",view,&["captured_context"],&["schema","complete","proposalOnly","canonicalWrite","qualityAccepted","selectedFamily","actualDecoderDigest","proposals","unresolvedCandidates"]),true,b)?;
        let roots=em.exports[view]["closureRoots"].as_array_mut().ok_or("E_MODEL: taxonomy draft view closure")?;
        for key in ["context-record","construction-window"]{roots.push(json!({"table":"mechanisms","id":nonempty(ids,key)?}));}
    }
    Ok(())
}

fn retain(
    em: &mut Emitter<'_>,
    originals: Vec<evidence::Original>,
    ids: &Value,
    b: &mut Budget<'_>,
) -> Result<(Vec<String>, BTreeSet<String>)> {
    let mut roots = BTreeSet::new();
    let mut studies = Vec::new();
    for (role, key, competency, additional) in ROLES {
        let mut examples = Vec::new();
        let mut hashes = Vec::new();
        for (i, item) in originals.iter().filter(|o| o.role == role).enumerate() {
            let sha = hash(&item.bytes);
            let name = format!("artifact/{role}/{i}");
            let chunk = em.chunk(&item.bytes, b)?;
            roots.insert(nonempty(&chunk, "chunk")?.to_owned());
            let resource = em.object(
                &format!("{name}/resource"),
                "native:resource",
                json!({
                "mime":item.mime,"size":item.bytes.len(),"sha256":sha,"chunks":[chunk]}),
                b,
            )?;
            let mut row = json!({"title":role,"mime":item.mime,"resource":resource,
                "bytes":item.bytes.len(),"sha256":sha,"evidence":[sha]});
            if !item.shape.is_null() {
                row["rawObservation"] = json!({"dtype":"f32le","channelFirst":true,"sampleDomain":"signed-unit","shape":item.shape});
            }
            let artifact = em.object(&name, "native:representation", row, b)?;
            hashes.push(sha);
            examples.push(json!({"object":artifact,"label":role}));
        }
        let mut related = vec![nonempty(ids, key)?];
        for &head in additional {
            related.push(nonempty(ids, head)?);
        }
        studies.push(em.object(
            &format!("study/{role}"),
            "owned:mechanism-study",
            json!({
            "title":role,"competencies":[competency],"mechanism":related,
            "evidence":hashes,"status":"construction-evidence","demonstrations":examples}),
            b,
        )?);
    }
    if roots.len() != 13 {
        return Err("E_EVIDENCE: missing Creator original chunks".into());
    }
    Ok((studies, roots))
}

pub(super) fn compile(
    target: Acquired<'_>,
    resolver: Acquired<'_>,
    scope_sha256: &str,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    seed: Option<&str>,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    if maximum == 0
        || target.registry["profile"] != "E09"
        || target.request["profile"] != "E09"
        || seed.map(str::parse::<Digest>).transpose()?.is_some_and(|pin|pin==Digest::default())
        || resolver.registry["profile"] != "E07"
    {
        return Err("E_PERMISSION: Creator requires acquired E09 and a distinct acquired E07".into());
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let observed = evidence::read(target.request, target.work, b)?;
    let (lex, pin) = tokenizer(
        assets,
        dimension(&source["ownedArchitecture"]["vocabulary"])?,
        b,
    )?;
    let mut em = new_emitter(namespace.parse()?, target.registry, maximum, sink, b)?;
    em.creator_seed = seed.map(str::to_owned);
    em.creator_operational = seed.is_none();
    let mut templates = parse(include_bytes!("bootstrap_creator.json"), b)?;
    for key in ["sequence.encode", "profileContract"] {
        em.templates[key] = templates[key].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let mut ids = heads(&mut em, arch, &lex, b)?;
    ids["owner"] = json!(namespace);
    let catalog = production(&mut em, arch, namespace, &ids, &mut templates, false,b)?;
    knowledge_compilers(&mut em, &ids, semantic_blueprint_training(target.request,b)?,false,false,&lex,usize::try_from(dimension(&source["creatorProfile"]["context_capacity"])?)?,b)?;
    let (studies, roots) = retain(&mut em, observed, &ids, b)?;
    finish::paired(
        em,
        resolver,
        scope_sha256,
        epoch,
        &catalog,
        &pin,
        studies,
        roots,
        &assets["initialCreator"]["declaredBoundaries"],
        b,
        c,
    )
}

// Direct operational Knowledge construction needs no separate language
// executable. Keep the historical D23 paired qualification route intact;
// this lowers only the independently reopened, exact E09 acquisition.
pub(super) fn compile_direct(
    target: Acquired<'_>,namespace:&str,epoch:u64,maximum:u64,
    sink:&mut dyn FnMut(&[u8])->Result<()>,b:&mut Budget<'_>,c:&AtomicBool,
)->Result<Vec<u8>>{
    if maximum==0||target.registry["profile"]!="E09"||target.request["profile"]!="E09"{
        return Err("E_PERMISSION: direct acquired E09 journal required".into());
    }
    let arch=&target.request["proposal"]["architecture"];
    let source=&arch["source"];let assets=&source["ownedAssets"];
    let observed=evidence::read(target.request,target.work,b)?;
    let (lex,pin)=tokenizer(assets,dimension(&source["ownedArchitecture"]["vocabulary"])?,b)?;
    let mut em=new_emitter(namespace.parse()?,target.registry,maximum,sink,b)?;
    em.creator_operational=true;
    let mut templates=parse(include_bytes!("bootstrap_creator.json"),b)?;
    for key in ["sequence.encode","profileContract"]{em.templates[key]=templates[key].take();}
    em.acquired(target.request,target.proof,target.work,None,b)?;
    let mut ids=heads(&mut em,arch,&lex,b)?;
    ids["owner"]=json!(namespace);
    let blueprint=semantic_blueprint_training(target.request,b)?;
    let trained=usize::try_from(dimension(&source["creatorProfile"]["context_capacity"])?)?;
    if blueprint {
        let typed=structured_type_contract_training(target.request,b)?;
        knowledge_compilers(&mut em,&ids,true,true,typed,&lex,trained,b)?;
    }
    let catalog=production(&mut em,arch,namespace,&ids,&mut templates,blueprint,b)?;
    if !blueprint {knowledge_compilers(&mut em,&ids,false,false,false,&lex,trained,b)?;}
    let (studies,roots)=retain(&mut em,observed,&ids,b)?;
    finish::direct_creator(em,epoch,&catalog,&pin,studies,roots,&assets["initialCreator"]["declaredBoundaries"],b,c)
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}

#[cfg(test)]
mod direct_proposal_tests {
    use super::*;
    #[test]
    fn scoped_type_instruction_version_depends_only_on_signed_source_brief()->Result<()> {
        let stop=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&stop);
        let brief=json!({"task":{"objective":{"constraints":{"canonicalWrite":false,"ownerWrite":false}}}});
        let mut typed=brief.clone();typed["task"]["objective"]["constraints"]["structuredOutputTypes"]=json!({"schema":"asterion.creator-structured-output-types/1","profile":"K02","fields":{"arbitrary":"object"}});
        let request=|lesson:Value|json!({"proposal":{"architecture":{"source":{"ownedAssets":{"initialCreator":{"lessons":{"native-construction":lesson.to_string()}}}}}}});
        let old=json!({"schema":"asterion.creator-full-construction-lesson/2","brief":brief.to_string(),"answer":typed.to_string()});
        assert!(!structured_type_contract_training(&request(old),&mut b)?);
        let new=json!({"schema":"asterion.creator-full-construction-lesson/2","brief":typed.to_string(),"answer":brief.to_string()});
        assert!(structured_type_contract_training(&request(new),&mut b)?);
        let bundle=json!({"schema":"asterion.creator-full-construction-bundle/3","pairs":[{"brief":brief.to_string(),"answer":typed.to_string()},{"brief":typed.to_string(),"answer":brief.to_string()}]});
        assert!(structured_type_contract_training(&request(bundle),&mut b)?);Ok(())
    }
    #[test]
    fn direct_blueprint_reuses_all_signed_typed_decoders_and_preserves_review()->Result<()> {
        let templates:Value=serde_json::from_slice(include_bytes!("bootstrap_creator.json"))?;
        let prior=&templates["construction"];
        let mut controller=prior.clone();
        let decoders:BTreeMap<String,String>=["K01","K02","K03","K04","K05","K06","K07"].into_iter()
            .map(|kind|(kind.to_owned(),format!("fixture:actual/{kind}"))).collect();
        direct_proposal_controller(&mut controller,"fixture:read-only",&decoders)?;
        let bindings=controller.pointer("/body/value/bindings").and_then(Value::as_array).unwrap();
        let context=&bindings[0]["value"]["fields"];
        for key in ["availableAssets","availableResources","fittedKnowledge","fittedResources","retainedVocalKnowledge","semanticReferences"]{
            assert_eq!(context[key]["value"],json!({}));
        }
        assert_eq!(context["task"]["fields"]["evidence"]["value"],json!([]));
        let objective=&context["task"]["fields"]["objective"]["fields"];
        assert_eq!(objective["goals"]["fields"]["purpose"]["path"],"/instruction");
        assert_eq!(objective["constraints"]["value"]["canonicalWrite"],false);
        assert_eq!(objective["constraints"]["value"]["ownerWrite"],false);
        let mut branch=&bindings[1]["value"];
        for kind in ["K01","K02","K03","K04","K05","K06","K07"]{
            let call=if kind=="K07"{branch}else{assert_eq!(branch["condition"]["args"][1]["value"],kind);&branch["then"]};
            let fields=&call["value"]["request"]["fields"];
            assert_eq!(fields["operation"]["value"],decoders[kind]);
            assert_eq!(fields["inputs"]["fields"]["captured_context"]["name"],"context");
            assert_eq!(fields["revision"]["value"],"self");
            if kind!="K07"{branch=&branch["else"];}
        }
        assert_eq!(&controller["body"]["condition"],&prior["body"]["condition"]);
        assert_eq!(&bindings[2..],&prior.pointer("/body/value/bindings").unwrap().as_array().unwrap()[2..]);
        let receipt=controller.pointer("/body/value/body/value/body/fields/objects/items/1/fields/payload/fields").unwrap();
        assert_eq!(receipt["independentVerification"]["value"],"pending");
        assert_eq!(receipt["admittedAsKnowledge"]["value"],false);
        assert_eq!(receipt["canonicalWrite"]["value"],false);
        assert_eq!(receipt["tokens"]["default"]["value"],Value::Null);
        assert_eq!(receipt["composition"]["path"],"/composition");
        assert!(prior.to_string().contains("@context")&&prior.to_string().contains("@native-construction"));
        assert!(!controller.to_string().contains("@context")&&!controller.to_string().contains("@native-construction"));
        assert!(direct_proposal_controller(&mut prior.clone(),"fixture:read-only",&BTreeMap::new()).is_err());
        Ok(())
    }
}
