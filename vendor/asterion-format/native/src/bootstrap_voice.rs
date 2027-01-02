//! Private Voice bootstrap. Only the authenticated dual journal dispatcher
//! supplies Acquired. There is no signing, publication or identity authority.
use super::super::parse;
use super::finish::{contract, symbolically_bind};
use super::*;
#[path = "bootstrap_voice_graphs.rs"]
mod graphs;
#[path = "bootstrap_voice_routing.rs"]mod audio_routing;
#[path = "bootstrap_voice_observations.rs"]
mod observation;
#[path = "bootstrap_voice_events.rs"]
mod events;
#[path = "bootstrap_voice_observer.rs"]
mod observer;
#[path="bootstrap_voice_singing.rs"]mod singing;

// Curriculum, required study competency and its actual recovered mechanism.
const ROLES: [(&str, &str, &[&str]); 9] = [
    ("phonology", "articulation", &["context", "phonology"]),
    ("singing-score", "singing", &["singing-score"]),
    ("singing-alignment", "singing", &["singing-alignment"]),
    (
        "vocal-identity-construction",
        "identity",
        &["vocal-identity-construction"],
    ),
    (
        "speech-transcription",
        "correction",
        &["speech-context", "speech-transcription"],
    ),
    (
        "acoustic-alignment",
        "articulation",
        &["acoustic-alignment"],
    ),
    (
        "performance",
        "register",
        &["performance", "singing-performance"],
    ),
    ("waveform-codec", "correction", &["source-encode", "decode"]),
    (
        "waveform-flow",
        "prosody",
        &["performance-context", "flow", "flow-source"],
    ),
];

fn dimension(v: &Value) -> Result<u64> {
    v.as_u64()
        .filter(|x| (1..=1 << 20).contains(x))
        .ok_or_else(|| "E_MODEL: bounded Voice resource profile".into())
}

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    if request["proposal"]["architecture"]["source"]["ownedAssets"]
        .get("initialVoice")
        .is_none()
    {
        return Ok(false);
    }
    b.with_memory_cap(b.limits.memory_bytes, |b| {
        observation::collect(request, work, b)?;
        Ok(true)
    })
}

fn frontend(assets: &Value, profile: &Value, tokenizer: &Value, graph: Value) -> Result<Value> {
    let tokens = dimension(&profile["token_capacity"])?;
    if tokens < 3 {
        return Err("E_MODEL: short voice token profile".into());
    }
    let mut ids = BTreeSet::new();
    let mut languages = BTreeSet::new();
    for row in assets["phone_inventory"]
        .as_array()
        .ok_or("E_MODEL: actual phone inventory")?
    {
        ids.insert(dimension(&row["id"])?);
        languages.insert(nonempty(row, "language")?);
    }
    let position =
        json!({"type":"integer","minimum":0,"maximum":profile["context_capacity"],"maxDigits":20});
    let schema = json!({"type":"object","properties":{
        "language":{"enum":languages},"units":{"type":"array","minItems":1,"maxItems":profile["phone_capacity"],
        "items":{"type":"object","additionalProperties":false,"required":["phone","start","end","stress","boundary"],
         "properties":{"phone":{"enum":ids},"start":position,"end":position,
         "stress":{"type":"number","minimum":0,"maximum":1,"maxDigits":12},
         "boundary":{"enum":["none","syllable","word","phrase","sentence"]}}}}},
         "required":["units","language"],"additionalProperties":false});
    let mut policy = json!({"beam_width":4,"max_tokens":tokens,"max_grammar_states":32768,
        "plausibility_log_margin":4.0,"max_interpretations":4});
    policy["revision"] = json!(hash(&serde_json::to_vec(&policy)?));
    let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
        "tokenizer":tokenizer,"token_input":"tokens","logits_output":"logits","schema":schema,"policy":policy,
        "context_inputs":{"native":"context_tensor","native_mask":"context_mask"}});
    p["forward"] = graph;
    Ok(p)
}

fn heads(
    em: &mut Emitter<'_>,
    arch: &Value,
    tokenizer: &Value,
    b: &mut Budget<'_>,
) -> Result<Value> {
    let src = &arch["source"];
    let profile = &src["voiceProfile"];
    let id = nonempty(profile, "id")?;
    let steps = dimension(&profile["steps"])?;
    let limit = dimension(&profile["maximum_steps"])?;
    if steps > limit
        || id.len() > 128
        || !id
            .bytes()
            .all(|k| k.is_ascii_alphanumeric() || matches!(k, b'.' | b'-' | b'_'))
    {
        return Err("E_MODEL: Voice acquired resource profile".into());
    }
    let mut refs = json!({});
    // Only the exact compact acquisition derives a zero source tensor. Its
    // independently observed waveform/latent targets remain unchanged.
    // Existing signed packages are never modified; new lowering retains the
    // actual learned affine bias instead of dropping a trained component.
    let mut compact_zero=false;
    if let Some(rows)=src["ownedAssets"]["initialVoice"]["observations"].as_object(){
        for raw in rows.values().filter_map(Value::as_str){
            if raw.contains("\"schema\":\"asterion.voice-flow-source/1\"")&&raw.contains("\"component\":\"waveform-flow\""){
                let doc=parse(raw.as_bytes(),b)?;
                if doc["schema"]=="asterion.voice-flow-source/1"&&doc["component"]=="waveform-flow"{compact_zero=true;break;}
            }
        }
    }
    let mut recovered=graphs::recover(arch,b)?;
    if compact_zero&&profile["id"]=="nexus.voice.library48k.v2"{
        let source=recovered.get("flow-source").ok_or("E_MODEL: compact Voice learned source flow")?;
        let exact=graphs::compact_zero_source(source)?;
        recovered.insert("flow",exact);
    }
    for (key, g) in recovered {
        let name = format!("owned/{id}/{key}");
        let graph = em.fill(arch, g)?;
        if src["voiceSingingPlanner"]=="asterion.voice-acquired-original-singing-plan/1"&&matches!(key,"singing-score"|"singing-alignment"){
            let operation=format!("owned/{id}/{key}-plan");
            let decoder=singing::decoder(key,graph.clone(),src,tokenizer)?;
            let mechanism=em.mechanism(&operation,decoder,"sequence.decode",contract("e06",&operation,&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]),true,b)?;
            refs["automaticSingingHeads"][key]=json!({"operation":operation,"mechanism":mechanism});
        }
        let ports = |v: &Value| -> Result<Vec<String>> {
            Ok(object(v, "inputs")?.keys().cloned().collect())
        };
        let boundary = |inputs: &[&str], outputs: &[&str]| contract("e06", &name, inputs, outputs);
        let (program, kernel, mut c) = match key {
            "context" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "context_encode":{"input":"captured_context","token_input":"tokens","output":"context","textOnly":false},"tokenizer":tokenizer});
                p["encoder"] = graph;
                (
                    p,
                    "sequence.encode",
                    boundary(&["captured_context"], &["context", "mask", "tokenCount"]),
                )
            }
            "phonology" => {
                let p = frontend(&src["ownedAssets"], profile, tokenizer, graph)?;
                (
                    p,
                    "sequence.decode",
                    boundary(
                        &["context_tensor", "context_mask"],
                        &["complete", "values", "decode_policy", "bounded_search"],
                    ),
                )
            }
            "speech-transcription" => (
                observer::decoder(graph,src,tokenizer)?,
                "sequence.decode",
                boundary(&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]),
            ),
            "flow" | "flow-source" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],
                    "velocity":"velocity","output":"state","steps":steps,"maximumSteps":limit,"method":"heun"}});
                let inputs = ports(&graph)?;
                p["field"] = graph;
                (
                    p,
                    "tensor.flow",
                    boundary(
                        &inputs.iter().map(String::as_str).collect::<Vec<_>>(),
                        &["state"],
                    ),
                )
            }
            _ => {
                let keys = |k: &str| -> Result<Vec<&str>> {
                    Ok(object(&graph, k)?.keys().map(String::as_str).collect())
                };
                let c = boundary(&keys("inputs")?, &keys("outputs")?);
                (graph, "tensor.program", c)
            }
        };
        let actual=crate::native_session::sound_sequence::specialists::graph(&program);
        let ids=crate::native_session::sound_sequence::specialists::declared(actual)?;
        if matches!(kernel,"tensor.program"|"tensor.flow"){
            crate::native_session::sound_sequence::specialists::routed_boundary(&mut c,actual)?;
        }
        let mechanism=em.mechanism(&name, program, kernel, c, true, b)?;
        refs[key]=json!(mechanism);
        if !ids.is_empty(){
            refs["audioSpecialistHeads"][key]=json!({"operation":name,"mechanism":mechanism,"declared":ids,
                "sequence":matches!(kernel,"sequence.decode"|"sequence.encode")});
        }
    }
    let wav = json!({"schema":"asterion.codec/1","format":"wav","layout":"NCT","sampleDomain":"signed-unit",
        "sampleRate":src["ownedArchitecture"]["sample_rate"],"bitDepth":24,"input":"media"});
    let name = format!("owned/{id}/wav");
    refs["wav"] = json!(em.mechanism(
        &name,
        wav,
        "media.encode",
        contract(
            "e06",
            &name,
            &["media"],
            &["bytes", "mime", "sha256", "format"]
        ),
        false,
        b
    )?);
    Ok(refs)
}

/// Recover the actual names of observed register classes. The compact and
/// legacy performance labels use identical numeric class IDs; note names
/// come only from the same signed articulation/score alignment. Do not invent
/// names for the remaining classifier output slots.
#[path="voice_causal_program.rs"]mod causal_program;
fn identity_registers(src:&Value,b:&mut Budget<'_>)->Result<(Value,bool,bool)>{
    let mut docs=BTreeMap::new();let mut causal=false;
    for (digest,raw) in object(&src["ownedAssets"]["initialVoice"],"observations")?{
        if src["ownedAssets"]["initialVoice"]["spokenPerformance"]["performance"].as_str()==Some(digest.as_str()){continue}
        let text=raw.as_str().ok_or("E_TYPE: exact Voice observation")?;
        // A compact flow-source schema is the actual enrolled acquisition
        // route that derives causal conditioning. Do not mark legacy raw
        // numeric flow samples or unacquired profile aliases.
        if text.contains("\"component\":\"waveform-flow\"")&&text.contains("\"schema\":\"asterion.voice-flow-source/1\""){
            let doc=parse(text.as_bytes(),b)?;
            let fields=&doc["observations"];
            if doc["schema"]=="asterion.voice-flow-source/1"&&doc["component"]=="waveform-flow"{
                causal|=fields["phones"].as_array().zip(fields["start"].as_array()).is_some_and(|(phones,starts)|
                    phones.iter().zip(starts).any(|(id,start)|id.as_u64().is_some_and(|n|n>0)&&start.as_f64().is_some_and(|n|n>0.)));
            }
        }
        // Avoid parsing the large unrelated flow-coordinate record again.
        if !["phonology","singing-score","singing-alignment","performance"].iter().any(|role|text.contains(&format!("\"component\":\"{role}\""))){continue}
        let row=parse(text.as_bytes(),b)?;
        if matches!(row["component"].as_str(),Some("phonology"|"singing-score"|"singing-alignment"|"performance")){
            let role=nonempty(&row,"component")?.to_owned();if docs.insert(role,row).is_some(){return Err("E_INTEGRITY: duplicate Voice role".into())}
        }
    }
    let read=|role:&str|docs.get(role).ok_or("E_EVIDENCE: missing selected Voice role");
    let units=read("phonology")?["value"]["units"].as_array().ok_or("E_EVIDENCE: owned phones")?;
    let notes=read("singing-score")?["value"]["notes"].as_array().ok_or("E_EVIDENCE: owned score")?;
    let segments=read("singing-alignment")?["value"]["segments"].as_array().ok_or("E_EVIDENCE: observed sung alignment")?;
    let performance=&read("performance")?["observations"];
    let mut mapped=BTreeMap::<u64,BTreeSet<String>>::new();
    let maximum=dimension(&src["ownedArchitecture"]["region_classes"])?;
    for row in segments{
        b.branch()?;let i=usize::try_from(row["phone_index"].as_u64().ok_or("E_EVIDENCE: phone index")?)?;
        let Some(unit)=units.get(i)else{continue};
        if performance["phones"][i]!=unit["phone"]{continue}
        let Some(class)=performance["register"][i].as_u64().filter(|n|*n<maximum)else{continue};
        let Some(note)=notes.iter().find(|note|note["id"]==row["note_id"])else{continue};
        let Some(label)=note["register"].as_str().filter(|s|!s.trim().is_empty())else{continue};
        mapped.entry(class).or_default().insert(label.to_owned());
    }
    let measured=read("performance")?["schema"]=="asterion.voice-performance-source/1"
        &&src["voiceProfile"]["id"]=="nexus.voice.library48k.v2"&&src["ownedArchitecture"]["context_width"].as_u64().is_some_and(|n|n>=8);
    Ok((json!(mapped.into_iter().filter_map(|(id,labels)|if labels.len()==1{Some(json!([id,labels.into_iter().next().unwrap()]))}else{None}).collect::<Vec<_>>()),measured,causal&&measured))
}

fn window(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    mut refs: Value,
    templates: &mut Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let src = &arch["source"];
    let spec = &src["ownedArchitecture"];
    let profile = &src["voiceProfile"];
    let assets = &src["ownedAssets"];
    let inventory = &assets["phone_inventory"];
    let ids = inventory
        .as_array()
        .ok_or("E_MODEL: Voice inventory")?
        .iter()
        .map(|r| dimension(&r["id"]))
        .collect::<Result<Vec<_>>>()?;
    let cap = dimension(&profile["phone_capacity"])?;
    let count = dimension(&profile["context_capacity"])?;
    let rate = dimension(&spec["sample_rate"])?;
    let samples = dimension(&profile["extent"][0])?;
    if count < 60 || ids.is_empty() {
        return Err("E_MODEL: complete Voice capture must fit in context".into());
    }
    refs["owner"] = json!(namespace);
    refs["capacity"] = json!(cap);
    refs["ids"] = json!(ids);
    refs["inventory"] = inventory.clone();
    refs["samples"] = json!(samples);
    refs["channels"] = spec["input_channels"].clone();
    refs["rate"] = json!(rate);
    refs["hop"] = json!(dimension(&assets["acoustic_hop_samples"])?);
    refs["latent"] = arch["programs"]["waveform-flow"]["inputs"]["state"]["shape"].clone();
    let (register_map,measured_performance,causal_continuity)=b.with_memory_cap(b.limits.memory_bytes,|b|identity_registers(src,b))?;
    let mut cooperation=Value::Null;
    if register_map.as_array().is_some_and(|rows|!rows.is_empty()){
        // Reuse the original Files Character/Artist native callback renderer.
        // This is a separate actual signed vocal realization, not a timbre
        // transfer or a receiver-specific guessed identity.
        let mut identity=parse(include_bytes!("bootstrap_voice_identity.json"),b)?;
        em.templates["signal.program"]=identity["signal.program"].take();
        templates["window"]=identity["window"].take();
        templates["productionContract"]=identity["productionContract"].take();
        cooperation=identity["voiceCooperation"].take();
        refs["registerMap"]=register_map;
        refs["registerCount"]=spec["region_classes"].clone();
        let name=format!("owned/{}/identity-waveguide",nonempty(profile,"id")?);
        let mut wave=contract("e06",&name,&["sampleRate","samples","delaysSamples","frames","noise","state","nasalBranch"],
            &["signal","sampleRate","clock","state","measurement"]);
        wave["preconditions"].as_array_mut().ok_or("E_MODEL: physical vocal source contract")?.retain(|row|!matches!(row["value"]["path"].as_str(),Some("/state"|"/nasalBranch")));
        refs["waveguide"]=json!(em.mechanism(&name,json!({"schema":"asterion.signal/1","operation":"waveguide","numericPolicy":"strict-reference-v1","solveTolerance":1e-12}),
            "signal.program",wave,true,b)?);
    }
    let score_conditioned=crate::native_session::voice_phrase::score_condition::admitted(src)?;
    if src["voiceLexicalContinuation"]==crate::native_session::voice_phrase::lexical::POLICY{
        let bytes=value_bytes(&src["ownedAssets"]["initialVoice"]["observations"],b.limits.memory_bytes,0)?;b.charge(bytes.saturating_mul(4),0)?;
    }
    let lexical_continuity=causal_continuity&&crate::native_session::voice_phrase::lexical::admitted(src)?;
    let mut program = templates["window"].take();
    symbolically_bind(&mut program, &refs)?;
    if !cooperation.is_null(){
        crate::native_session::voice_phrase::owned_articulation::bind(&mut program)?;
        templates["productionContract"]["inputs"]["voiceOwnedArticulation"]=contract("e06","produce/voice",&["voiceOwnedArticulation"],&[])["inputs"]["voiceOwnedArticulation"].clone();
    }
    use crate::native_program::voice_pronunciation_choice as pronunciation_choice;
    let observed_pronunciation={
        let spent=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let result=pronunciation_choice::observed_memory(&src["ownedAssets"]["initialVoice"]["observations"],inventory,usize::try_from(cap)?,&|n|{
            b.check()?;let next=spent.get().checked_add(n).ok_or("E_LIMIT: observed Voice grapheme work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: observed Voice grapheme memory".into())}spent.set(next);Ok(())
        });b.charge(spent.get(),0)?;result?
    };
    pronunciation_choice::bind_with_memory(&mut program,inventory,cap,&observed_pronunciation)?;
    for port in ["voicePronunciationChoice","voicePronunciationLanguage"]{
        templates["productionContract"]["inputs"][port]=contract("e06","produce/voice",&[port],&[])["inputs"][port].clone();
    }
    program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut)
        .ok_or("E_MODEL: acquired Voice pronunciation receipt")?.insert("pronunciationChoice".into(),pronunciation_choice::proof());
    let delivery_control=src["voiceDeliveryControl"]==crate::native_session::voice_phrase::delivery_control::POLICY;
    let acoustic_stress=delivery_control&&measured_performance;
    if delivery_control{
        crate::native_session::voice_phrase::delivery_control::bind(&mut program,usize::try_from(cap)?)?;
        crate::native_session::voice_phrase::delivery_control::bind_balanced_clock(&mut program,dimension(&refs["hop"])?,samples)?;
        if acoustic_stress{crate::native_session::voice_phrase::delivery_control::bind_acoustic_stress(&mut program,usize::try_from(cap)?,usize::try_from(dimension(&spec["context_width"])?)?)?;}
        templates["productionContract"]["inputs"]["voiceDelivery"]=contract("e06","produce/voice",&["voiceDelivery"],&[])["inputs"]["voiceDelivery"].clone();
        program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut)
            .ok_or("E_MODEL: actual Voice delivery receipt")?.insert("voiceDelivery".into(),crate::native_session::voice_phrase::delivery_control::input());
    }
    // The exact acquired production prefix also owns a deterministic
    // planning operation. It stops before random latent initialization,
    // the flow, decoder, PCM preparation and WAV encoding.
    let mut plan=program.clone();
    if let Some(functions)=plan["functions"].as_object_mut(){functions.retain(|name,_|!name.starts_with("voice.character")&&name!="voice.bound-performance");}
    let bindings=plan["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: Voice planning bindings")?;
    let end=bindings.iter().position(|row|row["name"]=="timeline").ok_or("E_MODEL: Voice planning clock")?;
    bindings.truncate(end+1);
    plan["body"]["value"]["body"]=json!({"op":"record","fields":{
        "pronunciation":{"op":"var","name":"pronunciation"},
        "pronunciationChoice":pronunciation_choice::proof(),
        "timeline":{"op":"var","name":"timeline"}}});
    let mut plan_contract=contract("e06","plan/voice",&["instruction","phones","notes","revision","seed"],&["pronunciation","timeline","pronunciationChoice"]);
    for port in ["voicePronunciationChoice","voicePronunciationLanguage"]{
        plan_contract["inputs"][port]=contract("e06","plan/voice",&[port],&[])["inputs"][port].clone();
    }
    if delivery_control{
        plan_contract["inputs"]["voiceDelivery"]=contract("e06","plan/voice",&["voiceDelivery"],&[])["inputs"]["voiceDelivery"].clone();
        plan["body"]["value"]["body"]["fields"]["voiceDelivery"]=crate::native_session::voice_phrase::delivery_control::input();
    }
    if audio_routing::bind(&mut plan,&refs["audioSpecialistHeads"],true,b)?{
        plan_contract["inputs"]["audioSpecialistRoute"]=contract("e06","plan/voice",&["audioSpecialistRoute"],&[])["inputs"]["audioSpecialistRoute"].clone();
    }
    // Preserve the exact historical planner. Newly admitted lexical
    // editions also export the same phonology/performance prefix with the
    // actual prior-literal port used by their production controller.
    let contextual=if lexical_continuity{
        let mut contextual=plan.clone();let mut contextual_contract=plan_contract.clone();
        let prior=crate::native_session::voice_phrase::lexical::bind_instruction(&mut contextual)?;
        contextual["body"]["value"]["body"]["fields"]["voicePriorText"]=prior;
        contextual_contract["inputs"]["voicePriorText"]=contract("e06","plan/voice-contextual",&["voicePriorText"],&[])["inputs"]["voicePriorText"].clone();
        Some((contextual,contextual_contract))
    }else{None};
    let _plan=em.mechanism("plan/voice",plan,"native.program",plan_contract,true,b)?;
    if let Some((program,mut exact_contract))=contextual{
        // Use exact operation-specific contract identity; clone optional
        // ports from the matched base planner rather than dropping them.
        let mut own=contract("e06","plan/voice-contextual",&["instruction","phones","notes","revision","seed","voicePriorText"],&["pronunciation","timeline","voicePriorText","pronunciationChoice"]);
        own["inputs"]=exact_contract["inputs"].take();
        let _contextual=em.mechanism("plan/voice-contextual",program,"native.program",own,true,b)?;
    }
    for name in ["plan/voice","plan/voice-contextual"]{
        if let Some(export)=em.exports.get_mut(name){
            let planning_roots=export["closureRoots"].as_array_mut().ok_or("E_MODEL: Voice planning dependencies")?;
            for k in ["context","phonology","performance","singing-performance"]{
                planning_roots.push(json!({"table":"mechanisms","id":refs[k]}));
            }
        }
    }
    if score_conditioned{
        let source_score=json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceSourceScore","default":{"op":"const","value":null}});
        let brief=program["body"]["value"]["bindings"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["name"]=="brief")).ok_or("E_MODEL: score-conditioned acquired brief")?;
        let port=brief.pointer_mut("/value/value/request/fields/inputs/fields/captured_context/fields/sourceScore").ok_or("E_MODEL: exact source score input")?;
        if *port!=json!({"op":"const","value":null}){return Err("E_MODEL: original null score capture changed".into())}
        *port=source_score.clone();
        program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut).ok_or("E_MODEL: scored performance receipt")?.insert("voiceSourceScore".into(),source_score);
        templates["productionContract"]["inputs"]["voiceSourceScore"]=contract("e06","produce/voice",&["voiceSourceScore"],&[])["inputs"]["voiceSourceScore"].clone();
    }
    if lexical_continuity{
        let prior=crate::native_session::voice_phrase::lexical::bind_instruction(&mut program)?;
        program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut).ok_or("E_MODEL: lexical Voice receipt")?.insert("voicePriorText".into(),prior);
        templates["productionContract"]["inputs"]["voicePriorText"]=contract("e06","produce/voice",&["voicePriorText"],&[])["inputs"]["voicePriorText"].clone();
    }
    if causal_continuity{
        let width=dimension(&spec["context_width"])?;
        if src["voiceCausalTail"]=="asterion.voice-acoustic-short-tail/1"{
            causal_program::bind_width(&mut program,usize::try_from(cap)?,usize::try_from(width)?,16)?;
        }else{causal_program::bind(&mut program,usize::try_from(cap)?,usize::try_from(width)?)?;}
        templates["productionContract"]["inputs"]["voiceContinuity"]=super::finish::contract("e06","produce/voice",&["voiceContinuity"],&[])["inputs"]["voiceContinuity"].clone();
        templates["productionContract"]["inputs"]["voiceCausalRows"]=super::finish::contract("e06","produce/voice",&["voiceCausalRows"],&[])["inputs"]["voiceCausalRows"].clone();
    }
    let pitch_realization=measured_performance&&src["voicePitchContour"]=="asterion.voice-observed-relative-pitch-contour/1";
    if pitch_realization{
        crate::native_program::voice_pitch_realization::bind(&mut program,rate)?;
        templates["productionContract"]["inputs"]["voicePitchRealizationPolicy"]=contract("e06","produce/voice",&["voicePitchRealizationPolicy"],&[])["inputs"]["voicePitchRealizationPolicy"].clone();
        templates["productionContract"]["inputs"]["voiceScorePitchRealizationPolicy"]=contract("e06","produce/voice",&["voiceScorePitchRealizationPolicy"],&[])["inputs"]["voiceScorePitchRealizationPolicy"].clone();
    }
    let spectral_realization=measured_performance&&src["voiceSpectralEnvelope"]=="asterion.voice-observed-spectral-envelope/1";
    if spectral_realization{
        crate::native_program::voice_spectral_realization::bind(&mut program,rate)?;
        templates["productionContract"]["inputs"]["voiceSpectralRealizationPolicy"]=contract("e06","produce/voice",&["voiceSpectralRealizationPolicy"],&[])["inputs"]["voiceSpectralRealizationPolicy"].clone();
        templates["productionContract"]["inputs"]["voiceSpectralResidualPolicy"]=contract("e06","produce/voice",&["voiceSpectralResidualPolicy"],&[])["inputs"]["voiceSpectralResidualPolicy"].clone();
    }
    crate::knowledge_media::bind(&mut program,&mut templates["productionContract"],
        super::finish::contract("e06","produce/voice",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),
        "audio","voice.envelope")?;
    let bound=program["body"]["value"]["bindings"].as_array_mut().and_then(|a|a.iter_mut().find(|r|r["name"]=="audio"))
        .ok_or("E_MODEL: acoustic output")?;
    bound["value"]["rate"]=json!({"op":"const","value":refs["rate"]});
    let routing=audio_routing::bind(&mut program,&refs["audioSpecialistHeads"],false,b)?;
    if routing{
        templates["productionContract"]["inputs"]["audioSpecialistRoute"]=contract("e06","produce/voice",&["audioSpecialistRoute"],&[])["inputs"]["audioSpecialistRoute"].clone();
    }
    let mid = em.mechanism(
        "produce/voice",
        program,
        "native.program",
        templates["productionContract"].take(),
        true,
        b,
    )?;
    em.records["mechanisms"][&mid]["payload"]["mode"] = json!("creative");
    let closure = em.exports["produce/voice"]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: Voice production dependencies")?;
    for k in [
        "context",
        "phonology",
        "performance",
        "singing-performance",
        "performance-context",
        "flow",
        "decode",
        "wav",
    ] {
        closure.push(json!({"table":"mechanisms","id":refs[k]}));
    }
    if !cooperation.is_null(){closure.push(json!({"table":"mechanisms","id":refs["waveguide"]}));}
    if measured_performance{closure.push(json!({"table":"mechanisms","id":refs["acoustic-alignment"]}));}
    let mut observed_contract=contract("e06","observe/blind-voice-window",&["media","validFrames"],
        &["complete","candidates","sampleRate","validFrames","claimsIndependentAcceptance"]);
    observed_contract["outputs"]["candidates"]["semantic_id"]=json!("asterion:speech/acoustically-observed-window-hypotheses");
    observed_contract["inputs"]["media"]["shape"]=json!([1,spec["input_channels"],samples]);
    let _observed=em.mechanism("observe/blind-voice-window",observer::program(src,&refs,namespace)?,
        "native.program",observed_contract,true,b)?;
    let roots=em.exports["observe/blind-voice-window"]["closureRoots"].as_array_mut().ok_or("E_MODEL: acquired Voice observation dependencies")?;
    for k in ["speech-context","speech-transcription"]{roots.push(json!({"table":"mechanisms","id":refs[k]}));}
    let vocal_events=events::recover(src,b)?;
    let mut production_card=json!({
        "title":"Voice","actions":{"produce":{"operation":"produce/voice","mode":"creative"}},
        "actionLabels":{"produce":"Render a vocal phrase"},"inputSlots":[],
        "parameterControls":[{"id":"instruction","label":"Words to voice","type":"text"}],
        "defaults":{"phones":[],"notes":[]},"phoneInventory":inventory,"phoneCapacity":cap,"vocalEvents":vocal_events,
        "nativeStateRetained":true,"sampleRate":rate,"maximumSamples":samples,"acousticHopSamples":refs["hop"],
        "contextCapacity":count,"mechanism":mid,"canonicalIdentity":null,
        "description":"Speak an utterance, or supply explicit phone corrections and one pitched note per segment. No speaker identity is asserted."});
    production_card["pronunciationChoicePolicy"]=json!(pronunciation_choice::POLICY);
    if !observed_pronunciation.is_null(){production_card["observedPronunciationMemory"]=observed_pronunciation;}
    if delivery_control{
        production_card["deliveryControlPolicy"]=json!(crate::native_session::voice_phrase::delivery_control::POLICY);
        production_card["balancedDeliveryClockPolicy"]=json!(crate::native_session::voice_phrase::delivery_control::BALANCED_CLOCK_POLICY);
    }
    if acoustic_stress{production_card["acousticStressPolicy"]=json!(crate::native_session::voice_phrase::delivery_control::ACOUSTIC_STRESS_POLICY);}
    if lexical_continuity{production_card["lexicalContinuationPolicy"]=json!(crate::native_session::voice_phrase::lexical::POLICY);}
    if score_conditioned{production_card["scoreConditioningPolicy"]=json!(crate::native_session::voice_phrase::score_condition::POLICY);}
    if src["voiceSingingPlanner"]=="asterion.voice-acquired-original-singing-plan/1"{
        let id=nonempty(profile,"id")?;
        let mut delivery_mode=false;
        for raw in src["ownedAssets"]["initialVoice"]["observations"].as_object().into_iter().flatten().filter_map(|(_,v)|v.as_str()){
            if raw.contains("\"component\":\"singing-score\""){let doc=parse(raw.as_bytes(),b)?;if doc["component"]=="singing-score"{delivery_mode=doc["captured_context"].get("deliveryMode").is_some();}}
        }
        production_card["automaticSinging"]=json!({"policy":src["voiceSingingPlanner"],"scoreDeliveryMode":delivery_mode,"context":format!("owned/{id}/context"),"phonology":format!("owned/{id}/phonology"),
            "score":refs["automaticSingingHeads"]["singing-score"],"alignment":refs["automaticSingingHeads"]["singing-alignment"]});
        if let Some(teacher)=crate::voice_ensemble_context::admitted(src)?{
            production_card["automaticSinging"]["ensembleContext"]=json!({"policy":crate::voice_ensemble_context::POLICY,
                "enrolledAnnotation":teacher,"independentMusicalQualityAccepted":false});
        }
    }
    if routing{
        production_card["audioSpecialistHeads"]=refs["audioSpecialistHeads"].clone();
        production_card["audioSpecialistPolicy"]=json!(crate::native_session::sound_sequence::specialists::POLICY);
    }
    if causal_continuity{
        production_card["causalContinuityPolicy"]=json!("asterion.voice-causal-continuity/1");
        production_card["intraPhraseCausalPolicy"]=json!("asterion.voice-intra-phrase-causal-refinement/1");
        if src["voiceCausalTail"]=="asterion.voice-acoustic-short-tail/1"{production_card["causalTailProjection"]=src["voiceCausalTail"].clone();}
    }
    if measured_performance{
        // Signed proof that the learned acoustic columns correspond to the
        // actual compact observation feature law, not arbitrary latent rows.
        production_card["performanceReadbackPolicy"]=json!("asterion.voice-measured-performance/1");
        // New editions have exact intra-phone dyadic supervision in expanded
        // coordinates, and a macro-contour comparison even at width eight.
        production_card["prosodyProjection"]=json!("asterion.voice-prosody-hierarchy/1");
        if matches!(src["voicePitchContour"].as_str(),Some("asterion.voice-observed-pitch-contour/1"|"asterion.voice-observed-relative-pitch-contour/1")){
            if dimension(&spec["context_width"])?<96{return Err("E_MODEL: acquired Voice expressive pitch bank extent".into())}
            production_card["prosodyPitchProjection"]=src["voicePitchContour"].clone();
            if pitch_realization{
                production_card["pitchRealizationPolicy"]=json!(crate::native_program::voice_pitch_realization::POLICY);
                production_card["scorePitchRealizationPolicy"]=json!(crate::native_program::voice_pitch_realization::SCORE_POLICY);
            }
        }
        if src["voiceSpectralEnvelope"]=="asterion.voice-observed-spectral-envelope/1"{
            if dimension(&spec["context_width"])?<128{return Err("E_MODEL: acquired Voice spectral envelope bank extent".into())}
            production_card["prosodySpectralProjection"]=src["voiceSpectralEnvelope"].clone();
            if spectral_realization{production_card["spectralRealizationPolicy"]=json!(crate::native_program::voice_spectral_realization::POLICY);
                production_card["spectralResidualPolicy"]=json!(crate::native_program::voice_spectral_realization::RESIDUAL_POLICY);}
        }
        // The acquired acoustic alignment CTC is a separate observer of
        // actual delivered PCM, not a phonology target replay. Sign its
        // precise frame stride and mechanism in newly lowered editions.
        let levels=spec["codec_widths"].as_array().filter(|v|!v.is_empty()&&v.len()<=16).ok_or("E_MODEL: Voice articulation frame hierarchy")?.len();
        let stride=1u64.checked_shl((levels*2) as u32).ok_or("E_LIMIT: Voice articulation stride")?;
        production_card["articulationReadback"]=json!({"policy":"asterion.voice-acoustic-articulation-readback/1",
            "operation":format!("owned/{}/acoustic-alignment",nonempty(profile,"id")?),"mechanism":refs["acoustic-alignment"],
            "frameStride":stride,"mediaShape":[1,spec["input_channels"],samples]});
    }
    if !cooperation.is_null(){
        production_card["cooperationSlots"]=json!([cooperation]);production_card["defaults"]["voiceIdentity"]=Value::Null;
        production_card["ownedVocalArticulationPolicy"]=json!(crate::native_session::voice_phrase::owned_articulation::POLICY);
        production_card["inputDefaults"]=json!({"phones":[],"notes":[],"voiceIdentity":null,"visualKnowledge":[]});
        production_card["description"]=json!("Direct Voice or the actual acquired Character/Artist vocal realization on the learned performance clock. Identity and expressive quality remain subject to independent listening.");
    }
    let production=em.object("production","owned:production-interface",production_card,b)?;
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Voice"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/voice":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":count-56},
                "phones":{"type":"array","maxItems":cap,"items":{"enum":ids}},
                "notes":{"type":"array","maxItems":cap,"items":{"type":"object",
                    "properties":{"samples":{"type":"integer","minimum":1,"maximum":samples,"maxDigits":12},
                    "frequency_hz":{"type":"number","minimum":1,"maximum":rate/2,"maxDigits":12}},
                    "required":["samples","frequency_hz"],"additionalProperties":false}}},
                "required":["instruction","phones","notes"],"additionalProperties":false},"referents":[production]}}}),b)
}

pub(super) fn compile(
    target: Acquired<'_>,
    resolver: Acquired<'_>,
    scope_sha256: &str,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    if target.registry["profile"] != "E06"
        || target.registry["productionSourceBound"] != true
        || resolver.registry["profile"] != "E07"
        || resolver.registry["productionSourceBound"] != true
    {
        return Err("E_PERMISSION: separate admitted Voice and Writing journals required".into());
    }
    let arch = &target.request["proposal"]["architecture"];
    let assets = &arch["source"]["ownedAssets"];
    let observed = observation::collect(target.request, target.work, b)?;
    let vocabulary = dimension(&arch["source"]["ownedArchitecture"]["vocabulary"])?;
    let (lex, token_pin) = tokenizer(assets, vocabulary, b)?;
    let mut em = new_emitter(namespace.parse()?, target.registry, maximum, sink, b)?;
    let mut templates = parse(include_bytes!("bootstrap_voice.json"), b)?;
    for k in [
        "sequence.encode",
        "media.encode",
        "tensor.flow",
        "profileContract",
    ] {
        em.templates[k] = templates[k].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = heads(&mut em, arch, &lex, b)?;
    let (studies, roots) = observed.emit(&mut em, &refs, b)?;
    let catalog = window(&mut em, arch, namespace, refs, &mut templates, b)?;
    finish::paired(
        em,
        resolver,
        scope_sha256,
        epoch,
        &catalog,
        &token_pin,
        studies,
        roots,
        &assets["initialVoice"]["declaredBoundaries"],
        b,
        c,
    )
}

/// No synthetic interpreter or second executable is required for a user
/// choosing the Voice studio directly. All real Voice evidence and learned
/// parameters must still pass the identical acquired-source closure.
pub(super) fn compile_direct<'a>(target:Acquired<'a>,namespace:&str,epoch:u64,maximum:u64,
    sink:&'a mut dyn FnMut(&[u8])->Result<()>,b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    compile_direct_overlay(target,None,namespace,epoch,maximum,sink,b,c)
}
pub(super) fn compile_direct_overlay<'a>(target:Acquired<'a>,overlay:Option<VoiceOverlay<'_>>,namespace:&str,epoch:u64,maximum:u64,
    sink:&'a mut dyn FnMut(&[u8])->Result<()>,b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    if target.registry["profile"]!="E06"||target.registry["productionSourceBound"]!=true||
        target.request["job"]==namespace||maximum==0{
        return Err("E_PERMISSION: exact standalone Voice acquisition required".into())
    }
    let arch=&target.request["proposal"]["architecture"];
    let assets=&arch["source"]["ownedAssets"];
    let observed=observation::collect(target.request,target.work,b)?;
    let vocabulary=dimension(&arch["source"]["ownedArchitecture"]["vocabulary"])?;
    let (lex,token_pin)=tokenizer(assets,vocabulary,b)?;
    let mut em=new_emitter(namespace.parse()?,target.registry,maximum,sink,b)?;
    let mut templates=parse(include_bytes!("bootstrap_voice.json"),b)?;
    for k in ["sequence.encode","media.encode","tensor.flow","profileContract"]{em.templates[k]=templates[k].take();}
    if let Some(overlay)=overlay{em.acquired_voice_overlay(&target,&overlay,b)?;}
    else{em.acquired(target.request,target.proof,target.work,None,b)?;}
    let refs=heads(&mut em,arch,&lex,b)?;
    let (studies,roots)=observed.emit(&mut em,&refs,b)?;
    let catalog=window(&mut em,arch,namespace,refs,&mut templates,b)?;
    finish::direct_voice(em,epoch,&catalog,&token_pin,studies,roots,&assets["initialVoice"]["declaredBoundaries"],b,c)
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}
