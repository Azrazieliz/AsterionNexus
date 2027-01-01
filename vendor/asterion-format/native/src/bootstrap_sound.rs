//! Private E05 lowering. This module has no public/JNI entry. Only the
//! independent, fresh target + resolver admission can supply both leases.
//! A score-guided window is not acceptance of long-form musical competence.
use super::super::{parse, storage};
use super::*;
#[path = "bootstrap_sound_graphs.rs"]
mod graphs;

const ROLES: [(&str, &str, &str); 6] = [
    ("musical-structure", "sound-structure", "structure"),
    ("arrangement", "long-form-sound", "long-form"),
    ("timbre", "audio-codec", "decode"),
    ("acoustics", "audio-flow", "flow"),
    ("production", "audio-continuation", "flow-continuation"),
    (
        "non-musical-sound",
        "native-conditioning",
        "native-construction",
    ),
];

/// A bootstrap original is a complete, explicitly retained PCM16 WAVE
/// document. Do not silently select a prefix of a longer file, convert a
/// recording or broaden the already signed V2 request or storage grant.
fn wave(
    hex: &str,
    channels: usize,
    rate: usize,
    frames: usize,
    b: &mut Budget<'_>,
) -> Result<Vec<u8>> {
    let n = channels
        .checked_mul(frames)
        .and_then(|n| n.checked_mul(2))
        .filter(|&n| n > 0 && n <= 1 << 19)
        .ok_or("E_RESOURCE_EXHAUSTED: Sound observation")?;
    if hex.len() != 2 * (44 + n)
        || !hex
            .bytes()
            .all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
    {
        return Err("E_EVIDENCE: exact complete study bytes required".into());
    }
    b.charge((n + 44) as u64 * 8 + 1, 0)?;
    let raw = (0..hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&hex[i..i + 2], 16))
        .collect::<std::result::Result<Vec<_>, _>>()?;
    let u16at = |i: usize| u16::from_le_bytes([raw[i], raw[i + 1]]) as usize;
    let u32at =
        |i: usize| u32::from_le_bytes([raw[i], raw[i + 1], raw[i + 2], raw[i + 3]]) as usize;
    if &raw[..4] != b"RIFF"
        || u32at(4) != n + 36
        || &raw[8..16] != b"WAVEfmt "
        || u32at(16) != 16
        || u16at(20) != 1
        || u16at(22) != channels
        || u32at(24) != rate
        || u32at(28) != rate * channels * 2
        || u16at(32) != channels * 2
        || u16at(34) != 16
        || &raw[36..40] != b"data"
        || u32at(40) != n
    {
        return Err("E_EVIDENCE: Sound original clock, extent, channels or encoding differ".into());
    }
    Ok(raw)
}

fn measured(
    raw: &[u8],
    sample: &Value,
    channels: usize,
    frames: usize,
    prefix: Option<usize>,
    b: &mut Budget<'_>,
) -> Result<()> {
    let field = |k: &str, n: usize| -> Result<&[Value]> {
        let d = &sample["fields"][k];
        if d["dtype"] != "f32le" || d["shape"] != json!([1, channels, n]) {
            return Err("E_EVIDENCE: actual PCM shape".into());
        }
        d["values"]
            .as_array()
            .filter(|v| v.len() == channels * n)
            .map(Vec::as_slice)
            .ok_or_else(|| "E_EVIDENCE: actual PCM extent".into())
    };
    let media = field("media", frames)?;
    let continuation = prefix
        .map(|n| -> Result<_> { Ok((n, field("prefix", n)?, field("boundary_delta", 3)?)) })
        .transpose()?;
    for ch in 0..channels {
        let pcm = |i: usize| {
            let at = 44 + 2 * (i * channels + ch);
            i16::from_le_bytes([raw[at], raw[at + 1]]) as f64 / 32768.0
        };
        b.charge(frames as u64 * 4 + 10, 0)?;
        if (0..frames).any(|i| media[ch * frames + i].as_f64() != Some(pcm(i))) {
            return Err("E_EVIDENCE: codec or continuation training samples differ from the actual original".into());
        }
        if let Some((n, prior, delta)) = continuation {
            if (0..n).any(|i| prior[ch * n + i].as_f64() != Some(pcm(i)))
                || (0..3)
                    .any(|i| delta[ch * 3 + i].as_f64() != Some(pcm(n - 1 + i) - pcm(n - 2 + i)))
            {
                return Err(
                    "E_EVIDENCE: retained prefix or splice derivative differs from original PCM"
                        .into(),
                );
            }
        }
    }
    Ok(())
}

pub(super) fn observations(
    request: &Value,
    work: &Work,
    b: &mut Budget<'_>,
) -> Result<BTreeMap<&'static str, Vec<u8>>> {
    let source = &request["proposal"]["architecture"]["source"];
    let policy = &source["ownedAssets"]["initialSound"];
    exact(policy, &["studies", "declaredBoundaries"])?;
    if policy["declaredBoundaries"].as_array().is_none_or(|a| {
        a.is_empty()
            || a.len() > 64
            || a.iter().any(|s| {
                s.as_str()
                    .is_none_or(|t| t.trim().is_empty() || t.len() > 2048)
            })
    }) {
        return Err("E_EVIDENCE: state the actual Sound limitations".into());
    }
    let inputs = object(policy, "studies")?;
    let spec = &source["ownedArchitecture"];
    let profile = &source["soundProfile"];
    let channels = spec["input_channels"]
        .as_u64()
        .filter(|n| (1..=8).contains(n))
        .ok_or("E_MODEL: Sound channels")? as usize;
    let rate = spec["sample_rate"]
        .as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_MODEL: Sound rate")? as usize;
    let frames = profile["extent"][0]
        .as_u64()
        .filter(|n| (6..=1 << 20).contains(n))
        .ok_or("E_MODEL: Sound frames")? as usize;
    let prefix = profile["long_form"]["prefixSamples"]
        .as_u64()
        .filter(|&n| n >= 2 && n <= frames as u64 / 2 && n + 4 <= frames as u64)
        .ok_or("E_MODEL: Sound prefix")? as usize;
    let stages = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .ok_or("E_MODEL: Sound curriculum")?;
    let samples = request["samples"]
        .as_array()
        .ok_or("E_EVIDENCE: Sound samples")?;
    let mut ids = BTreeSet::new();
    let mut output = BTreeMap::new();
    if inputs.len() != ROLES.len()
        || stages.len() != ROLES.len()
        || profile["extent"] != json!([frames])
    {
        return Err("E_MODEL: expected the complete Sound study and first-window curriculum".into());
    }
    for (role, component, _) in ROLES {
        let i = stages
            .iter()
            .position(|v| v["entry"] == component && v["corpus"] == component)
            .ok_or("E_MODEL: Sound role does not select its own teaching graph")?;
        let name = format!("stage-{i}");
        let raw = wave(
            operative::field(&policy["studies"], role)?,
            channels,
            rate,
            frames,
            b,
        )?;
        let digest = hash(&raw);
        if !ids.insert(digest.clone()) {
            return Err("E_EVIDENCE: Sound studies alias the same original".into());
        }
        let mut count = 0;
        for row in samples {
            b.charge(1, 0)?;
            if row["stage"] != name {
                continue;
            }
            // All rows were independently shown to fall under this
            // checkpoint's weighted cursors; now bind the exact raw source.
            if row["evidence"] != json!([digest]) {
                return Err("E_EVIDENCE: Sound stage uses a different original".into());
            }
            if matches!(component, "audio-codec" | "audio-continuation") {
                let limit = b
                    .limits
                    .memory_bytes
                    .checked_sub(1 << 20)
                    .ok_or("E_RESOURCE_EXHAUSTED: Sound observations")?;
                b.with_memory_cap(limit, |b| {
                    let page = parse(&storage::read(work, row, b)?, b)?;
                    if page["evidence"] != row["evidence"] || page["stage"] != name {
                        return Err("E_EVIDENCE: different retained Sound page".into());
                    }
                    measured(
                        &raw,
                        &page,
                        channels,
                        frames,
                        (component == "audio-continuation").then_some(prefix),
                        b,
                    )
                })?;
            }
            count += 1;
        }
        if count == 0 {
            return Err("E_EVIDENCE: unvisited Sound study".into());
        }
        output.insert(role, raw);
    }
    let originals = super::super::roots(&request["authority"]["originals"])?;
    if originals
        .iter()
        .map(ToString::to_string)
        .collect::<BTreeSet<_>>()
        != ids
    {
        return Err("E_EVIDENCE: Sound study closure differs from authorized originals".into());
    }
    Ok(output)
}

fn contract(name: &str, inputs: &[&str], outputs: &[&str]) -> Value {
    let ports = |keys: &[&str]| {
        let mut roles = json!({});
        for &key in keys {
            roles[key] = json!({"semantic_id":format!("asterion:e05/{key}"),"native_type":format!("e05:{key}"),
                "schema_revision":"asterion.native/1","shape":[],"unit":null,"frame":null,"orientation":null,
                "range":{"lower":null,"upper":null},"statuses":["known","unknown","conflicted","inapplicable"]});
        }
        roles
    };
    let conditions = inputs
        .iter()
        .map(|k| json!({"op":"present","value":{"path":format!("/{k}")}}))
        .collect::<Vec<_>>();
    json!({"id":format!("asterion.e05.{name}/1"),"version":1,"owner_revision":"self",
        "inputs":ports(inputs),"outputs":ports(outputs),"effects":[],
        "preconditions":conditions,"postconditions":[],"numeric_policy":"strict-reference-v1",
        "fidelity":{},"reference_checks":[],"applicability":format!("owned-e05-{name}")})
}

fn symbolically_bind(value: &mut Value, bindings: &Value) -> Result<()> {
    match value {
        Value::Array(values) => {
            for v in values {
                symbolically_bind(v, bindings)?
            }
        }
        Value::Object(values) => {
            for v in values.values_mut() {
                symbolically_bind(v, bindings)?
            }
        }
        Value::String(s) if s.starts_with('@') => {
            *value = bindings
                .get(&s[1..])
                .ok_or("E_MODEL: missing Sound relocation")?
                .clone();
        }
        _ => {}
    }
    Ok(())
}

fn add_heads(
    em: &mut Emitter<'_>,
    arch: &Value,
    tokenizer: &Value,
    b: &mut Budget<'_>,
) -> Result<Value> {
    let source = &arch["source"];
    let profile = &source["soundProfile"];
    let label = nonempty(profile, "id")?;
    if label.len() > 128
        || !label
            .bytes()
            .all(|k| k.is_ascii_alphanumeric() || matches!(k, b'.' | b'-' | b'_'))
    {
        return Err("E_MODEL: unscoped Sound resource profile".into());
    }
    let maximum = profile["maximum_steps"]
        .as_u64()
        .filter(|v| (1..=1 << 20).contains(v))
        .ok_or("E_MODEL: Sound step ceiling")?;
    let steps = profile["steps"]
        .as_u64()
        .filter(|v| (1..=maximum).contains(v))
        .ok_or("E_MODEL: Sound integration steps")?;
    let mut refs = json!({});
    let heads = graphs::recover(arch, b)?;
    let prefix = format!("owned/{label}/");
    for (key, g) in heads {
        let name = format!("{prefix}{key}");
        let graph = em.fill(arch, g)?;
        let (program, kernel, mut boundary) = match key {
            "context" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":tokenizer});
                p["encoder"] = graph;
                (
                    p,
                    "sequence.encode",
                    contract(&name, &["text"], &["context", "mask", "tokenCount"]),
                )
            }
            "flow" | "flow-continuation" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],
                        "velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"}});
                let ports = object(&graph, "inputs")?
                    .keys()
                    .map(String::as_str)
                    .collect::<Vec<_>>();
                let c = contract(&name, &ports, &["state"]);
                p["field"] = graph;
                (p, "tensor.flow", c)
            }
            _ => {
                let roles = |k: &str| -> Result<Vec<&str>> {
                    Ok(object(&graph, k)?.keys().map(String::as_str).collect())
                };
                let c = contract(&name, &roles("inputs")?, &roles("outputs")?);
                (graph, "tensor.program", c)
            }
        };
        if matches!(kernel,"tensor.program"|"tensor.flow"){
            let actual=crate::native_session::sound_sequence::specialists::graph(&program);
            crate::native_session::sound_sequence::specialists::routed_boundary(&mut boundary,actual)?;
        }
        refs[key] = json!(em.mechanism(&name, program, kernel, boundary, true, b)?);
    }
    if em.parents.as_object().map(|t| t.len()) != em.weights.as_object().map(|t| t.len())
        || em.primary.len() != 9
    {
        return Err("E_INTEGRITY: Sound has unbound learned slots".into());
    }
    let name = format!("{prefix}score-tokens");
    let score = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
        "encode_only":true,"token_capacity":profile["token_capacity"],"context_encode":{"input":"text","textOnly":true},"tokenizer":tokenizer});
    refs["score-tokens"] = json!(em.mechanism(
        &name,
        score,
        "sequence.encode",
        contract(&name, &["text"], &["tokens", "mask", "tokenCount"]),
        false,
        b
    )?);
    let wave = json!({"schema":"asterion.codec/1","format":"wav","layout":"NCT","sampleDomain":"signed-unit",
        "sampleRate":source["ownedArchitecture"]["sample_rate"],"bitDepth":24,"input":"media"});
    let name = format!("{prefix}wav");
    refs["wav"] = json!(em.mechanism(
        &name,
        wave,
        "media.encode",
        contract(&name, &["media"], &["bytes", "mime", "sha256", "format"]),
        false,
        b
    )?);
    Ok(refs)
}

/// Write one bounded score-guided operation, not a stand-in for the
/// separately exported arrangement and continuation graphs.
fn window(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    mut refs: Value,
    templates: &mut Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let source = &arch["source"];
    let profile = &source["soundProfile"];
    let spec = &source["ownedArchitecture"];
    let bound = |k: &Value| {
        k.as_u64()
            .filter(|n| (1..=1 << 20).contains(n))
            .ok_or("E_MODEL: bounded Sound profile")
    };
    let nodes = bound(&profile["construction"]["nodes"])?;
    let count = bound(&profile["context_capacity"])?;
    let tokens = bound(&profile["token_capacity"])?;
    let width = bound(&spec["context_width"])?;
    refs["owner"] = json!(namespace);
    refs["rate"] = spec["sample_rate"].clone();
    refs["samples"] = profile["extent"][0].clone();
    refs["latent"] = arch["programs"]["audio-flow"]["inputs"]["state"]["shape"].clone();
    refs["contextShape"] = json!([1, count + nodes, width]);
    refs["contextPad"] = json!(nodes * width);
    refs["maskShape"] = json!([1, 1, 1, count + nodes]);
    refs["maskPad"] = json!(nodes);
    let mut win = templates["window"].take();
    symbolically_bind(&mut win, &refs)?;
    crate::knowledge_media::bind(&mut win,&mut templates["productionContract"],
        super::finish::contract("e05","produce/sound",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),
        "wave","artist.transfer")?;
    let bound=win["body"]["value"]["bindings"].as_array_mut().and_then(|a|a.iter_mut().find(|r|r["name"]=="wave"))
        .ok_or("E_MODEL: acoustic output")?;
    bound["value"]["rate"]=json!({"op":"const","value":refs["rate"]});
    let id = em.mechanism(
        "produce/sound",
        win,
        "native.program",
        templates["productionContract"].take(),
        true,
        b,
    )?;
    em.records["mechanisms"][&id]["payload"]["mode"] = json!("creative");
    let roots = em.exports["produce/sound"]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: Sound dependencies")?;
    for key in [
        "context",
        "score-tokens",
        "score-context",
        "flow",
        "decode",
        "wav",
    ] {
        roots.push(json!({"table":"mechanisms","id":refs[key]}));
    }
    let production=em.object("production","owned:production-interface",json!({
        "title":"Sound","actions":{"produce":{"operation":"produce/sound","mode":"creative"}},
        "actionLabels":{"produce":"Render a sound window"},"inputSlots":[],
        "parameterControls":[{"id":"instruction","label":"Sound brief","type":"text"},{"id":"score","label":"Score","type":"text"}],
        "nativeStateRetained":true,"tokenCapacity":tokens,"contextCapacity":count,
        "sampleRate":refs["rate"],"samples":refs["samples"],"mechanism":id}),b)?;
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Sound"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/sound":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":count-2},
                "score":{"type":"string","minLength":1,"maxLength":tokens-2}},
                "required":["instruction","score"],"additionalProperties":false},"referents":[production]}}}),b)
}

fn pin(registry: &Value) -> Value {
    json!({"requestSha256":registry["requestSha256"],"checkpointSha256":registry["checkpointSha256"],
       "modelRevision":registry["modelRevision"],"selectorDigest":registry["selectorDigest"]})
}

pub(super) fn compile(
    target: Acquired<'_>,
    resolver: Option<(Acquired<'_>, &str)>,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    let registry = target.registry;
    if maximum == 0 || registry["profile"] != "E05" || target.request["profile"] != "E05"
        || registry["productionSourceBound"] != true || registry["job"] == namespace {
        return Err("E_PERMISSION: exact signed Sound journal required".into());
    }
    if let Some((writer,scope_sha256))=resolver.as_ref(){
        if scope_sha256.parse::<Digest>()? == Digest::default() || writer.registry["profile"] != "E07"
            || writer.registry["productionSourceBound"] != true
            || registry["signerSha256"] != writer.registry["signerSha256"]
            || registry["job"] == writer.registry["job"] || writer.registry["job"] == namespace
            || registry["modelRevision"] == writer.registry["modelRevision"] {
            return Err("E_PERMISSION: distinct signed Sound and resolver journals required".into());
        }
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let observed = observations(target.request, target.work, b)?;
    let vocabulary = source["ownedArchitecture"]["vocabulary"]
        .as_u64()
        .filter(|v| *v >= 264)
        .ok_or("E_MODEL: Sound vocabulary")?;
    let (lex, token_pin) = tokenizer(assets, vocabulary, b)?;
    let mut em = new_emitter(namespace.parse()?, registry, maximum, sink, b)?;
    let mut templates = parse(include_bytes!("bootstrap_sound.json"), b)?;
    for k in [
        "sequence.encode",
        "media.encode",
        "tensor.flow",
        "profileContract",
    ] {
        em.templates[k] = templates[k].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = add_heads(&mut em, arch, &lex, b)?;
    let primary = std::mem::take(&mut em.primary);
    let catalog = window(&mut em, arch, namespace, refs.clone(), &mut templates, b)?;

    // Complete exact standalone Sound is a score-and-brief studio, not
    // an implicitly paired natural-language request interpreter.
    let own_count=object(&registry["manifest"],"parameters")?.len();
    let mut parameter_count=own_count;
    let resolver_pin=if let Some((resolver,scope_sha256))=resolver {
    let (_, tokens, vocab) = selectors(resolver.request)?;
    let res = &resolver.request["proposal"]["architecture"];
    let only = object(&res["programs"]["request-encoder"], "parameters")?
        .keys()
        .chain(object(&res["programs"]["request-decoder"], "parameters")?.keys())
        .map(String::as_str)
        .collect::<BTreeSet<_>>();
    em.registry = resolver.registry;
    em.weights = json!({});
    em.acquired(
        resolver.request,
        resolver.proof,
        resolver.work,
        Some(&only),
        b,
    )?;
    let (tok, res_pin) = tokenizer(&res["source"]["ownedAssets"], vocab, b)?;
    let mut decode = request_graph(&em, res, tok, tokens)?;
    decode["schema"] = json!({"type":"null"});
    decode["schema_input"] = json!("value_schema");
    let decoder = em.mechanism(
        "asterion.request.decode",
        decode,
        "sequence.decode",
        em.templates["decoderContract"].clone(),
        false,
        b,
    )?;
    attach_resolver(&mut em, namespace, &catalog, &decoder, b)?;
        parameter_count=parameter_count.checked_add(only.len()).ok_or("E_LIMIT: parameter inventory")?;
        let mut resolver_pin=pin(resolver.registry);
        resolver_pin["job"]=resolver.registry["job"].clone();
        resolver_pin["tokenizerRevision"]=json!(res_pin);
        resolver_pin["scopeSha256"]=json!(scope_sha256);
        Some(resolver_pin)
    }else{
        if em.exports.get("asterion.request.resolve").is_some(){
            return Err("E_INTEGRITY: direct Sound cannot claim a resolver".into());
        }
        None
    };
    let (learn, graph_names, parameter_names)=learning(&mut em,b)?;
    if parameter_names.len()!=parameter_count {
        return Err("E_INTEGRITY: Sound or resolver parameters not in the live closure".into());
    }
    let mut evidence_roots = BTreeSet::new();
    let mut evidence = vec![];
    for (role, _, head) in ROLES {
        let raw = &observed[role];
        let sha = hash(raw);
        let chunk = em.chunk(raw, b)?;
        evidence_roots.insert(nonempty(&chunk, "chunk")?.to_owned());
        let resource = em.object(
            &format!("artifact/{role}/resource"),
            "native:resource",
            json!({"mime":"audio/wav","size":raw.len(),"sha256":sha,"chunks":[chunk]}),
            b,
        )?;
        let artifact=em.object(&format!("artifact/{role}"),"native:representation",json!({
            "title":role,"mime":"audio/wav","resource":resource,"bytes":raw.len(),"sha256":sha,"evidence":[sha]}),b)?;
        evidence.push(em.object(&format!("study/{role}"),"owned:mechanism-study",json!({
            "title":role,"competencies":[role],"mechanism":[refs[head]],"evidence":[sha],
            "status":"construction-evidence","demonstrations":[{"object":artifact,"label":"Authorized original"}]}),b)?);
    }
    let evolution=em.object("evolution","owned:evolution-evidence",json!({
        "title":"Acquired revision","status":"trained-candidate","independentAcceptance":"pending",
        "acquisitionComponents":registry["components"],"evidence":registry["manifest"]["evidence_roots"],
        "sourceRevision":registry["modelRevision"],"improvements":[],"regressions":[],
        "boundaries":assets["initialSound"]["declaredBoundaries"]}),b)?;
    let mut roots = em
        .ops
        .as_object()
        .ok_or("E_INTERNAL: Sound profile operations")
        .map(|v| {
            v.values()
                .map(|id| json!({"table":"mechanisms","id":id}))
                .collect::<Vec<_>>()
        })?;
    let mut acquisition=json!({"profile":"E05","modelRevision":registry["modelRevision"],
        "selectorDigest":registry["selectorDigest"],"tokenizerRevision":token_pin,
        "qualityAccepted":false,"primaryOperations":primary});
    if let Some(ref pin)=resolver_pin{acquisition["requestResolver"]=pin.clone();}
    else{acquisition["directProductionOnly"]=json!(true);acquisition["requestInterpreter"]=json!("not-included");}
    let profile=em.object("asterion.profile","asterion:profile",json!({
        "content":{"executable.production":[em.id("production")],"executable.mechanisms":evidence,"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":"E05","ownedModelState":"trained_candidate","acquisitionSteps":registry["step"],
            "soundSequence":{"schema":"asterion.sound-sequence/1",
                "frames":arch["source"]["soundProfile"]["extent"][0],
                "prefix":arch["source"]["soundProfile"]["long_form"]["prefixSamples"],
                "rate":arch["source"]["ownedArchitecture"]["sample_rate"],
                "channels":arch["source"]["ownedArchitecture"]["input_channels"],
                "latentChannels":arch["programs"]["audio-flow"]["inputs"]["state"]["shape"][1],
                "latentFrames":arch["programs"]["audio-flow"]["inputs"]["state"]["shape"][2],
                "context":arch["source"]["soundProfile"]["context_capacity"].as_u64().ok_or("E_MODEL: Sound context")?
                    .checked_add(arch["source"]["soundProfile"]["construction"]["nodes"].as_u64().ok_or("E_MODEL: Sound construction")?).ok_or("E_LIMIT: Sound context")?,
                "width":arch["source"]["ownedArchitecture"]["context_width"],
                "score":arch["source"]["soundProfile"]["token_capacity"],
                "form":arch["source"]["soundProfile"]["long_form"]["formTokenCapacity"]},
            "ownedArchitecture":registry["manifest"]["architecture"],
            "initialOwnedAcquisition":acquisition,
            "nativeAcquisitionOperations":{"asterion.acquire.parameters":{"mechanism":learn,
                "program":em.id("program/asterion.acquire.parameters"),"source":"authenticated-operational-episodes",
                "graphs":graph_names,"parameters":parameter_names,"canonicalWrite":false,"independentReleaseRequired":true}}
        }}),b)?;
    roots.push(json!({"table":"objects","id":profile}));
    em.exports["asterion.profile"] = json!({"object":profile,"contract":em.templates["profileContract"],
        "policy":{"scope":"private","publication":false},"closureRoots":roots});
    let mut plan = json!({"schema":"nexus.first-file-plan/1","namespace":namespace,"profile":"E05",
        "authorityEpoch":epoch,"ownedRoots":em.roots,"evidenceRoots":evidence_roots,
        "dependencies":[],"discovery":{"initialOwnedRegistry":pin(registry)}});
    if let Some(resolver_pin)=resolver_pin{plan["discovery"]["requestResolver"]=resolver_pin;}
    else{plan["discovery"]["directProductionOnly"]=json!(true);}
    plan["records"] = em.records;
    plan["exports"] = em.exports;
    plan["chunks"] = Value::Array(em.chunks);
    let _ = value_bytes(&plan, b.limits.memory_bytes, 0)?;
    document(&plan, usize::try_from(b.limits.output_bytes)?, b, c)
}

/// Reopen the already acquired Sound graph interiors; this does not render
/// audio, supply a score, or create any learned parameter from thin air.
pub(super) fn corpus_publication_heads(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    if !crate::owned_sound_corpus::enabled(arch){return Err("E_SCOPE: actual sound corpus heads".into());}
    let source=&arch["source"];let profile=&source["soundProfile"];let label=nonempty(profile,"id")?;
    let steps=profile["steps"].as_u64().ok_or("E_MODEL: Sound integration steps")?;let maximum=profile["maximum_steps"].as_u64().filter(|v|*v>=steps&&steps>0).ok_or("E_MODEL: Sound integration range")?;
    let lex=super::tokenizer(&source["ownedAssets"],source["ownedArchitecture"]["vocabulary"].as_u64().ok_or("E_MODEL: Sound vocabulary")?,b)?.0;
    let mut out=serde_json::Map::new();for(role,graph)in graphs::recover(arch,b)?{b.branch()?;let name=format!("owned/{label}/{role}");
        let ports=|k:&str|->Result<Vec<&str>>{Ok(object(&graph,k)?.keys().map(String::as_str).collect())};
        let (program,kernel,mut c)=match role{
            "context"=>(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex,"encoder":graph}),"sequence.encode",contract(&name,&["text"],&["context","mask","tokenCount"])),
            "flow"|"flow-continuation"=>(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],"velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"},"field":graph}),"tensor.flow",contract(&name,&ports("inputs")?,&["state"])),
            _=>(graph.clone(),"tensor.program",contract(&name,&ports("inputs")?,&ports("outputs")?))};
        if matches!(kernel,"tensor.program"|"tensor.flow"){
            crate::native_session::sound_sequence::specialists::routed_boundary(&mut c,&graph)?;
        }
        out.insert(role.into(),json!({"operation":name,"program":program,"graph":graph,"kernel":kernel,"contract":c}));
    }
    // A distinct native operation exposes the same acquired form parameters
    // to acoustic readback. No duplicate learned weights or external model.
    // Earlier editions without this acquired entry retain their exact path.
    let mut acoustic=out.get("long-form").ok_or("E_MODEL: acquired Sound form head")?.clone();
    let name=format!("owned/{label}/acoustic-form-hierarchy-likelihood");
    acoustic["operation"]=json!(name);
    acoustic["contract"]=contract(&name,&["tokens","native","native_mask"],&["logits"]);
    {let g=acoustic["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut acoustic["contract"],&g)?;}
    out.insert("acoustic-form-hierarchy-likelihood".into(),acoustic);
    if arch["source"]["soundIntentCurriculum"]==crate::owned_sound_corpus::production_curriculum::INTENT_POLICY{
        // This signed entry binds the explicit intent-trained form decoder.
        // It shares the actual acquired parameter bank; no second model.
        let mut direction=out.get("long-form").ok_or("E_MODEL: acquired Sound intent form head")?.clone();
        let operation=format!("owned/{label}/complete-original-direction-likelihood");
        direction["operation"]=json!(operation);direction["contract"]=contract(&operation,&["tokens","native","native_mask"],&["logits"]);
        {let g=direction["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut direction["contract"],&g)?;}
        out.insert("complete-original-direction-likelihood".into(),direction);
    }
    if arch["source"]["soundAcousticForecast"]==crate::owned_sound_corpus::future_plan::POLICY {
        let mut planned=out.get("long-form").ok_or("E_MODEL: acquired Sound forecast head")?.clone();
        let name=format!("owned/{label}/acoustic-transition-forecast");planned["operation"]=json!(name);
        planned["contract"]=contract(&name,&["tokens","native","native_mask"],&["logits"]);
        {let g=planned["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut planned["contract"],&g)?;}
    out.insert("acoustic-transition-forecast".into(),planned);
    }
    if arch["source"]["soundAcousticMacroForecast"]==crate::owned_sound_corpus::future_plan::MACRO_POLICY {
        let mut planned=out.get("long-form").ok_or("E_MODEL: acquired macro Sound forecast head")?.clone();
        let name=format!("owned/{label}/acoustic-macro-forecast");planned["operation"]=json!(name);
        planned["contract"]=contract(&name,&["tokens","native","native_mask"],&["logits"]);
        {let g=planned["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut planned["contract"],&g)?;}
    if arch["source"]["soundObservedMacroLanguage"]==crate::owned_sound_corpus::macro_language::POLICY{
        let mut language=planned.clone();let operation=format!("owned/{label}/acoustic-macro-language-forecast");
        language["operation"]=json!(operation);language["contract"]=contract(&operation,&["tokens","native","native_mask"],&["logits"]);
        {let g=language["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut language["contract"],&g)?;}
        out.insert("acoustic-macro-language-forecast".into(),language);
    }
    out.insert("acoustic-macro-forecast".into(),planned);
    }
    // The continuation stage receives causal H: form prefixes from actual
    // preceding source samples. Publish the exact score-context graph under
    // a distinct operation so old editions cannot be misidentified as trained.
    let mut history=out.get("score-context").ok_or("E_MODEL: acquired causal Sound context")?.clone();
    let name=format!("owned/{label}/causal-history-score-context");
    history["operation"]=json!(name);
    history["contract"]=contract(&name,&["tokens","native","native_mask"],&["context","mask"]);
    {let g=history["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut history["contract"],&g)?;}
    if arch["source"]["soundRhythmicClock"]==crate::owned_sound_corpus::rhythmic_clock::POLICY{
        let mut rhythmic=history.clone();let operation=format!("owned/{label}/rhythmic-clock-score-context");
        rhythmic["operation"]=json!(operation);rhythmic["contract"]=contract(&operation,&["tokens","native","native_mask"],&["context","mask"]);
        {let g=rhythmic["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut rhythmic["contract"],&g)?;}
        out.insert("rhythmic-clock-score-context".into(),rhythmic);
    }
    if arch["source"]["soundHarmonicLanguage"]==crate::owned_sound_corpus::harmonic_language::POLICY{
        let mut harmonic=history.clone();let operation=format!("owned/{label}/harmonic-goal-score-context");
        harmonic["operation"]=json!(operation);harmonic["contract"]=contract(&operation,&["tokens","native","native_mask"],&["context","mask"]);
        {let g=harmonic["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut harmonic["contract"],&g)?;}
        out.insert("harmonic-goal-score-context".into(),harmonic);
    }
    if arch["source"]["soundTimbreLanguage"]==crate::owned_sound_corpus::timbre_language::POLICY{
        let mut timbre=history.clone();let operation=format!("owned/{label}/timbre-goal-score-context");
        timbre["operation"]=json!(operation);timbre["contract"]=contract(&operation,&["tokens","native","native_mask"],&["context","mask"]);
        {let g=timbre["graph"].clone();crate::native_session::sound_sequence::specialists::routed_boundary(&mut timbre["contract"],&g)?;}
        out.insert("timbre-goal-score-context".into(),timbre);
    }
    if arch["source"]["soundWholeForm"]==crate::owned_sound_corpus::whole_form::POLICY{
        let mut form=out.get("context").ok_or("E_MODEL: acquired whole-form text context")?.clone();
        let operation=format!("owned/{label}/whole-form-context");
        form["operation"]=json!(operation);form["contract"]=contract(&operation,&["text"],&["context","mask","tokenCount"]);
        out.insert("whole-form-context".into(),form);
    }
    out.insert("causal-history-score-context".into(),history);
    Ok(Value::Object(out))
}
pub(super) fn corpus_auxiliary_operations(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    let source=&arch["source"];let profile=&source["soundProfile"];let spec=&source["ownedArchitecture"];let label=nonempty(profile,"id")?;let namespace=nonempty(source,"namespace")?;
    let nodes=profile["construction"]["nodes"].as_u64().ok_or("E_MODEL: Sound construction")?;let count=profile["context_capacity"].as_u64().ok_or("E_MODEL: Sound context")?;let width=spec["context_width"].as_u64().ok_or("E_MODEL: Sound width")?;
    let prefix="sound-acquired:sound-production/";let mut refs=json!({"owner":namespace,"rate":spec["sample_rate"],"samples":profile["extent"][0],"latent":arch["programs"]["audio-flow"]["inputs"]["state"]["shape"],"contextShape":[1,count+nodes,width],"contextPad":nodes*width,"maskShape":[1,1,1,count+nodes],"maskPad":nodes});
    let roles=["context","score-tokens","score-context","flow","decode","wav"];for k in roles{refs[k]=json!({"nativeRef":format!("{prefix}{k}")});}
    let mut templates=parse(include_bytes!("bootstrap_sound.json"),b)?;let mut window=templates["window"].take();symbolically_bind(&mut window,&refs)?;
    let mut boundary=templates["productionContract"].take();crate::knowledge_media::bind(&mut window,&mut boundary,super::finish::contract("e05","produce/sound",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),"wave","artist.transfer")?;
    let selected=window["body"]["value"]["bindings"].as_array_mut().and_then(|a|a.iter_mut().find(|r|r["name"]=="wave")).ok_or("E_MODEL: bound Sound output clock")?;
    selected["value"]["rate"]=json!({"op":"const","value":spec["sample_rate"]});
    let lex=super::tokenizer(&source["ownedAssets"],spec["vocabulary"].as_u64().ok_or("E_MODEL: Sound vocabulary")?,b)?.0;
    let score_name=format!("owned/{label}/score-tokens");let wav_name=format!("owned/{label}/wav");
    let op=|name:&str,kernel:&str,program:Value,c:Value,deps:Vec<String>,mode:&str|json!({"schema":"asterion.acquired-sound-production-operation/1","operation":name,"kernel":kernel,"program":program,"contract":c,"dependencies":deps,"mode":mode});
    Ok(json!({"score-tokens":op(&score_name,"sequence.encode",json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","encode_only":true,"token_capacity":profile["token_capacity"],"context_encode":{"input":"text","textOnly":true},"tokenizer":lex}),contract(&score_name,&["text"],&["tokens","mask","tokenCount"]),vec![],"deterministic"),
        "wav":op(&wav_name,"media.encode",json!({"schema":"asterion.codec/1","format":"wav","layout":"NCT","sampleDomain":"signed-unit","sampleRate":spec["sample_rate"],"bitDepth":24,"input":"media"}),contract(&wav_name,&["media"],&["bytes","mime","sha256","format"]),vec![],"deterministic"),
        "producer":op("produce/sound","native.program",window,boundary,roles.iter().map(|k|format!("{prefix}{k}")).collect(),"creative")}))
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}
