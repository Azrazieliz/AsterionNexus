//! Shared private paired lowering. Only the children of bootstrap_lower
//! can consume leases or emit learned records. No imported model or grant.
//! Graph cuts preserve the exact visited edges, with alpha-renaming only.
use super::*;

pub(super) fn edge(i: usize) -> String {
    format!("value/{i:08}")
}

pub(super) fn key(node: &Value, i: usize) -> Result<&str> {
    node["inputs"][i]
        .as_str()
        .ok_or_else(|| "E_MODEL: missing learned edge".into())
}
pub(super) fn at(nodes: &[Value], operation: &str, parameter: &str) -> Result<usize> {
    nodes
        .iter()
        .position(|v| v["op"] == operation && v["inputs"][1] == parameter)
        .ok_or_else(|| format!("E_MODEL: missing learned cut {parameter}").into())
}
pub(super) fn producer(nodes: &[Value], name: &str) -> Result<usize> {
    let i = name
        .strip_prefix("value/")
        .and_then(|v| v.parse::<usize>().ok())
        .filter(|&i| i < nodes.len())
        .ok_or("E_MODEL: learned wire outside graph")?;
    if nodes[i]["id"] != name || name != edge(i) {
        return Err("E_MODEL: noncanonical learned wire".into());
    }
    Ok(i)
}

// All incoming edges must be explicit original graph inputs, parameters
// or named cuts. In particular no teacher target becomes an input.
pub(super) fn extract(
    heads: &mut BTreeMap<&'static str, Value>,
    g: &Value,
    name: &'static str,
    entry: &str,
    start: usize,
    end: usize,
    inputs: &[(&str, &str)],
    outputs: &[(&str, &str)],
    b: &mut Budget<'_>,
) -> Result<()> {
    let all = g["nodes"].as_array().ok_or("E_MODEL: learned graph")?;
    let rows = all
        .get(start..end)
        .filter(|s| !s.is_empty())
        .ok_or("E_MODEL: empty learned cut")?;
    let mut aliases = BTreeMap::new();
    let mut graph = json!({"version":1,"origin":"asterion-developed","entry":entry,
            "owned_architecture":g["owned_architecture"],"numerical_policy":g["numerical_policy"],
            "inputs":{},"parameters":{},"outputs":{}});
    for &(port, wire) in inputs {
        if aliases.insert(wire.to_string(), port.to_string()).is_some() {
            return Err("E_MODEL: aliased learned ports".into());
        }
        graph["inputs"][port] = if let Some(desc) = g["inputs"].get(wire) {
            desc.clone()
        } else {
            let i = producer(all, wire)?;
            if i >= start {
                return Err("E_MODEL: internal learned edge masquerades as an input".into());
            }
            json!({"shape":all[i]["shape"],"dtype":"f32le"})
        };
    }
    let mut nodes = Vec::with_capacity(rows.len());
    let mut used = std::collections::BTreeSet::new();
    for (i, row) in rows.iter().enumerate() {
        b.charge(
            value_bytes(row, b.limits.memory_bytes, 0)?.div_ceil(16) + 1,
            0,
        )?;
        let id = edge(start + i);
        if row["id"] != id {
            return Err("E_MODEL: unexpected learned node identity".into());
        }
        let mut target = row.clone();
        target["id"] = json!(edge(i));
        for arg in target["inputs"]
            .as_array_mut()
            .ok_or("E_MODEL: learned input")?
        {
            let input = arg.as_str().ok_or("E_MODEL: learned operand")?;
            if let Some(desc) = g["parameters"].get(input) {
                if input.strip_prefix("parameter/") != desc["owned_name"].as_str() {
                    return Err("E_MODEL: learned parameter mapping differs".into());
                }
                graph["parameters"][input] = desc.clone();
            } else {
                let mapped = aliases
                    .get(input)
                    .ok_or("E_MODEL: outside learned cut dependency")?;
                used.insert(mapped.clone());
                *arg = json!(mapped);
            }
        }
        if aliases.insert(id, edge(i)).is_some() {
            return Err("E_MODEL: repeated learned edge".into());
        }
        nodes.push(target);
    }
    for &(port, wire) in outputs {
        if !(start..end).contains(&producer(all, wire)?) {
            return Err("E_MODEL: learned output not produced by its own graph".into());
        }
        let alias = aliases.get(wire).ok_or("E_MODEL: unbound learned output")?;
        used.insert(alias.clone());
        graph["outputs"][port] = json!(alias);
    }
    if object(&graph, "inputs")?.keys().any(|k| !used.contains(k))
        || (0..nodes.len()).any(|i| !used.contains(&edge(i)))
        || !graph["parameters"].is_object()
        || graph["parameters"].as_object().is_none_or(|m| m.is_empty())
    {
        return Err("E_MODEL: disconnected learned inference path".into());
    }
    graph["nodes"] = Value::Array(nodes);
    if let Some(old) = heads.get(name) {
        if old != &graph {
            return Err(
                format!("E_MODEL: different {name} learned by distinct stages").into(),
            );
        }
    } else {
        heads.insert(name, graph);
    }
    Ok(())
}

pub(super) fn contract(domain: &str, name: &str, inputs: &[&str], outputs: &[&str]) -> Value {
    let ports = |keys: &[&str]| {
        let mut roles = json!({});
        for &key in keys {
            roles[key] = json!({"semantic_id":format!("asterion:{domain}/{key}"),"native_type":format!("{domain}:{key}"),
                "schema_revision":"asterion.native/1","shape":[],"unit":null,"frame":null,"orientation":null,
                "range":{"lower":null,"upper":null},"statuses":["known","unknown","conflicted","inapplicable"]});
        }
        roles
    };
    let conditions = inputs
        .iter()
        .map(|k| json!({"op":"present","value":{"path":format!("/{k}")}}))
        .collect::<Vec<_>>();
    json!({"id":format!("asterion.{domain}.{name}/1"),"version":1,"owner_revision":"self",
        "inputs":ports(inputs),"outputs":ports(outputs),"effects":[],
        "preconditions":conditions,"postconditions":[],"numeric_policy":"strict-reference-v1",
        "fidelity":{},"reference_checks":[],"applicability":format!("owned-{domain}-{name}")})
}

pub(super) fn symbolically_bind(value: &mut Value, bindings: &Value) -> Result<()> {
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
                .ok_or("E_MODEL: missing private relocation")?
                .clone();
        }
        _ => {}
    }
    Ok(())
}

fn pin(registry: &Value) -> Value {
    json!({"requestSha256":registry["requestSha256"],"checkpointSha256":registry["checkpointSha256"],
       "modelRevision":registry["modelRevision"],"selectorDigest":registry["selectorDigest"]})
}

/// Finalize the candidate privately. Do not copy any E07 study, general
/// writing operation or unused tensor into an unrelated visual/audio file.
pub(super) fn paired<'a>(
    mut em: Emitter<'a>,
    resolver: Acquired<'a>,
    scope_sha256: &str,
    epoch: u64,
    catalog: &str,
    token_pin: &str,
    studies: Vec<String>,
    evidence_roots: BTreeSet<String>,
    boundaries: &Value,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    let registry = em.registry;
    let domain = nonempty(registry, "profile")?;
    let namespace = em.owner.to_string();
    if scope_sha256.parse::<Digest>()? == Digest::default()
        || (domain == "E09") != (em.creator_seed.is_some() || em.creator_operational)
        || (em.creator_seed.is_some() && em.creator_operational)
        || !matches!(domain, "E01" | "E02" | "E03" | "E04" | "E05" | "E06" | "E08" | "E09")
        || resolver.registry["profile"] != "E07"
        || registry["productionSourceBound"] != true
        || resolver.registry["productionSourceBound"] != true
        || registry["signerSha256"] != resolver.registry["signerSha256"]
        || registry["job"] == resolver.registry["job"]
        || registry["job"] == namespace
        || resolver.registry["job"] == namespace
        || registry["modelRevision"] == resolver.registry["modelRevision"]
    {
        return Err("E_PERMISSION: distinct signed target and resolver journals required".into());
    }
    let primary = std::mem::take(&mut em.primary);
    if primary.is_empty()
        || !primary.iter().all(|op| em.exports.get(op).is_some())
        || em.records["objects"][em.id("production")]["type"] != "owned:production-interface"
        || em.records["objects"][catalog]["type"] != "owned:request-catalog"
        || studies.is_empty()
        || studies
            .iter()
            .any(|id| em.records["objects"][id]["type"] != "owned:mechanism-study")
        || evidence_roots.is_empty()
        || !evidence_roots.is_subset(&em.roots)
        || boundaries.as_array().is_none_or(|rows| {
            rows.is_empty()
                || rows.len() > 64
                || rows.iter().any(|row| {
                    row.as_str()
                        .is_none_or(|s| s.trim().is_empty() || s.len() > 2048)
                })
        })
        || token_pin.parse::<Digest>()? == Digest::default()
    {
        return Err(
            "E_INTEGRITY: missing production, observation, tokenizer or profile evidence".into(),
        );
    }
    let expected = object(&registry["manifest"], "parameters")?;
    let model = nonempty(registry, "modelRevision")?;
    if em.parents.as_object().is_none_or(|p| {
        p.len() != expected.len()
            || expected
                .keys()
                .any(|k| !p.contains_key(&format!("{model}/{k}")))
    }) {
        return Err("E_INTEGRITY: missed target parameters in private learned closure".into());
    }
    // Never inherit the Writing export, its general heads, its examples,
    // a namespace identity, or a requester's unverified language graph.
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
    attach_resolver(&mut em, &namespace, catalog, &decoder, b)?;
    let (learn, graph_names, parameter_names) = learning(&mut em, b)?;
    if parameter_names.len() != object(&registry["manifest"], "parameters")?.len() + only.len() {
        return Err("E_INTEGRITY: target or resolver parameter not in the live closure".into());
    }
    let evolution=em.object("evolution","owned:evolution-evidence",json!({
        "title":"Acquired revision","status":"trained-candidate","independentAcceptance":"pending",
        "acquisitionComponents":registry["components"],"evidence":registry["manifest"]["evidence_roots"],
        "sourceRevision":registry["modelRevision"],"improvements":[],"regressions":[],
        "boundaries":boundaries}),b)?;
    let mut roots = em
        .ops
        .as_object()
        .ok_or("E_INTERNAL: paired profile operations")
        .map(|v| {
            v.values()
                .map(|id| json!({"table":"mechanisms","id":id}))
                .collect::<Vec<_>>()
        })?;
    let mut resolver_pin = pin(resolver.registry);
    resolver_pin["job"] = resolver.registry["job"].clone();
    resolver_pin["tokenizerRevision"] = json!(res_pin);
    resolver_pin["scopeSha256"] = json!(scope_sha256);
    let mut profile_data=json!({
        "content":{"executable.production":[em.id("production")],"executable.mechanisms":studies,"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":domain,"ownedModelState":"trained_candidate","acquisitionSteps":registry["step"],
            "ownedArchitecture":registry["manifest"]["architecture"],
            "initialOwnedAcquisition":{"profile":domain,"modelRevision":registry["modelRevision"],
                "selectorDigest":registry["selectorDigest"],"tokenizerRevision":token_pin,
                "qualityAccepted":false,"primaryOperations":primary,"requestResolver":resolver_pin},
            "nativeAcquisitionOperations":{"asterion.acquire.parameters":{"mechanism":learn,
                "program":em.id("program/asterion.acquire.parameters"),"source":"authenticated-operational-episodes",
                "graphs":graph_names,"parameters":parameter_names,"canonicalWrite":false,"independentReleaseRequired":true}}
        }});
    if domain=="E09" {
        let mut providers=json!({});
        for k in ["K01","K02","K03","K04","K05","K06"] {
            let op=format!("construct/file/{k}/main");
            if em.exports.get(&op).is_none() {
                return Err("E_INTEGRITY: Creator Knowledge constructor absent".into());
            }
            providers[k]=json!([op]);
        }
        profile_data["data"]["portableProviderOperations"]=providers;
    }
    let profile=em.object("asterion.profile","asterion:profile",profile_data,b)?;
    roots.push(json!({"table":"objects","id":profile}));
    em.exports["asterion.profile"] = json!({"object":profile,"contract":em.templates["profileContract"],
        "policy":{"scope":"private","publication":false},"closureRoots":roots});
    let mut plan = json!({"schema":"nexus.first-file-plan/1","namespace":namespace,"profile":domain,
        "authorityEpoch":epoch,"ownedRoots":em.roots,"evidenceRoots":evidence_roots,
        "dependencies":[],"discovery":{"initialOwnedRegistry":pin(registry),"requestResolver":resolver_pin}});
    if let Some(seed) = em.creator_seed {
        plan["seedObservationSha256"] = json!(seed);
    }
    if em.creator_operational {
        plan["discovery"]["integratedCreator"] = json!({"operationalInitialization":true,
            "scopeSha256":scope_sha256,"independentMotionQualification":"not-evaluated",
            "empiricalQualityAccepted":false,"canonicalAuthority":false});
    }
    plan["records"] = em.records;
    plan["exports"] = em.exports;
    plan["chunks"] = Value::Array(em.chunks);
    let _ = value_bytes(&plan, b.limits.memory_bytes, 0)?;
    document(&plan, usize::try_from(b.limits.output_bytes)?, b, c)
}

/// Finalize the actual acquired *direct* Voice producer without claiming a
/// general request interpreter. Standalone lowering opens the same signed
/// target journal and checks all nine-role source-bound observations. The
/// paired path above remains mandatory for an edition that claims the
/// separately learned general request resolver.
pub(super) fn direct_voice<'a>(em:Emitter<'a>,epoch:u64,catalog:&str,token_pin:&str,
    studies:Vec<String>,evidence_roots:BTreeSet<String>,boundaries:&Value,
    b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    direct_observed_domain(em,"E06","Voice","produce/voice","directVoiceOnly",Some("plan/voice"),epoch,catalog,token_pin,studies,evidence_roots,boundaries,b,c)
}
pub(super) fn direct_recognition<'a>(em:Emitter<'a>,epoch:u64,catalog:&str,token_pin:&str,
    studies:Vec<String>,evidence_roots:BTreeSet<String>,boundaries:&Value,
    b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    direct_observed_domain(em,"E08","Identification","produce/identification","directRecognitionOnly",None,epoch,catalog,token_pin,studies,evidence_roots,boundaries,b,c)
}
/// Complete a learned typed-control studio without claiming general
/// request interpretation. No E07 weights enter the producer's closure.
pub(super) fn direct_specialist<'a>(em:Emitter<'a>,epoch:u64,catalog:&str,token_pin:&str,
    studies:Vec<String>,evidence_roots:BTreeSet<String>,boundaries:&Value,
    b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>> {
    let (profile,title,operation,auxiliary)=match em.registry["profile"].as_str(){
        Some("E01")=>("E01","Illustration","produce/image",Some("produce/image-edit")),
        Some("E02")=>("E02","Realistic image","produce/image",Some("produce/image-edit")),
        Some("E03")=>("E03","Geometry","produce/geometry",None),
        Some("E04")=>("E04","Animation","produce/animation",None),
        _=>return Err("E_SCOPE: unsupported direct studio".into())
    };
    direct_observed_domain(em,profile,title,operation,"directProductionOnly",auxiliary,
        epoch,catalog,token_pin,studies,evidence_roots,boundaries,b,c)
}
fn direct_observed_domain<'a>(mut em:Emitter<'a>,profile:&str,title:&str,operation:&str,marker:&str,auxiliary:Option<&str>,
    epoch:u64,catalog:&str,token_pin:&str,studies:Vec<String>,evidence_roots:BTreeSet<String>,boundaries:&Value,
    b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    let registry=em.registry;
    let namespace=em.owner.to_string();
    if registry["profile"]!=profile||registry["productionSourceBound"]!=true||registry["job"]==namespace||
        em.creator_seed.is_some()||em.creator_operational{
        return Err("E_PERMISSION: exact standalone source-bound production journal required".into())
    }
    let primary=std::mem::take(&mut em.primary);
    if primary.is_empty()||!primary.iter().all(|op|em.exports.get(op).is_some())||
        em.records["objects"][em.id("production")]["type"]!="owned:production-interface"||
        em.records["objects"][catalog]["type"]!="owned:request-catalog"||
        em.exports.get(operation).is_none()||auxiliary.is_some_and(|op|em.exports.get(op).is_none())||
        em.exports.get("asterion.request.resolve").is_some()||studies.is_empty()||
        studies.iter().any(|id|em.records["objects"][id]["type"]!="owned:mechanism-study")||
        evidence_roots.is_empty()||!evidence_roots.is_subset(&em.roots)||
        boundaries.as_array().is_none_or(|rows|rows.is_empty()||rows.len()>64||
            rows.iter().any(|row|row.as_str().is_none_or(|s|s.trim().is_empty()||s.len()>2048)))||
        token_pin.parse::<Digest>()?==Digest::default(){
        return Err("E_INTEGRITY: missing direct production, observation or tokenizer".into())
    }
    let expected=object(&registry["manifest"],"parameters")?;
    let model=nonempty(registry,"modelRevision")?;
    if em.parents.as_object().is_none_or(|p|p.len()!=expected.len()||
        expected.keys().any(|k|!p.contains_key(&format!("{model}/{k}")))){
        return Err("E_INTEGRITY: missing acquired parameter".into())
    }
    let (learn,graph_names,parameter_names)=learning(&mut em,b)?;
    if parameter_names.len()!=expected.len(){
        return Err("E_INTEGRITY: missed direct production parameter in live learning closure".into())
    }
    let evolution=em.object("evolution","owned:evolution-evidence",json!({
        "title":format!("Acquired direct {title} revision"),"status":"trained-candidate","independentAcceptance":"pending",
        "acquisitionComponents":registry["components"],"evidence":registry["manifest"]["evidence_roots"],
        "sourceRevision":registry["modelRevision"],"improvements":[],"regressions":[],"boundaries":boundaries}),b)?;
    let mut roots=em.ops.as_object().ok_or("E_INTERNAL: direct Voice operations")?.values()
        .map(|id|json!({"table":"mechanisms","id":id})).collect::<Vec<_>>();
    let root=em.object("asterion.profile","asterion:profile",json!({
        "content":{"executable.production":[em.id("production")],"executable.mechanisms":studies,"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":profile,"ownedModelState":"trained_candidate",
            "acquisitionSteps":registry["step"],"ownedArchitecture":registry["manifest"]["architecture"],
            "initialOwnedAcquisition":{"profile":profile,"modelRevision":registry["modelRevision"],
                "selectorDigest":registry["selectorDigest"],"tokenizerRevision":token_pin,
                "qualityAccepted":false,"primaryOperations":primary,
                (marker):true,"requestInterpreter":"not-included"},
            "nativeAcquisitionOperations":{"asterion.acquire.parameters":{"mechanism":learn,
                "program":em.id("program/asterion.acquire.parameters"),"source":"authenticated-operational-episodes",
                "graphs":graph_names,"parameters":parameter_names,"canonicalWrite":false,"independentReleaseRequired":true}}
        }}),b)?;
    roots.push(json!({"table":"objects","id":root}));
    em.exports["asterion.profile"]=json!({"object":root,"contract":em.templates["profileContract"],
        "policy":{"scope":"private","publication":false},"closureRoots":roots});
    let mut plan=json!({"schema":"nexus.first-file-plan/1","namespace":namespace,"profile":profile,"authorityEpoch":epoch,
        "ownedRoots":em.roots,"evidenceRoots":evidence_roots,"dependencies":[],
        "discovery":{"initialOwnedRegistry":pin(registry),(marker):true},
        "records":em.records,"exports":em.exports,"chunks":em.chunks});
    if let Some(successor)=registry["manifest"]["lineage"][0].get("voiceAcousticSuccessor"){
        if profile!="E06"{return Err("E_SCOPE: Voice successor candidate".into())}
        // Retain distinct paired lineage while the plan remains strictly
        // a private, independently unqualified candidate.
        plan["discovery"]["voiceAcousticSuccessor"]=successor.clone();
    }
    let _=value_bytes(&plan,b.limits.memory_bytes,0)?;
    document(&plan,usize::try_from(b.limits.output_bytes)?,b,c)
}

// Full direct Creator production is still an unqualified learned candidate,
// not a general request interpreter or an independently accepted Knowledge.
pub(super) fn direct_creator<'a>(mut em:Emitter<'a>,epoch:u64,catalog:&str,token_pin:&str,
    studies:Vec<String>,evidence_roots:BTreeSet<String>,boundaries:&Value,
    b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    let registry=em.registry;let namespace=em.owner.to_string();
    if registry["profile"]!="E09"||registry["productionSourceBound"]!=true||registry["job"]==namespace||
        em.creator_seed.is_some()||!em.creator_operational{
        return Err("E_PERMISSION: exact standalone source-bound Creator journal required".into());
    }
    let primary=std::mem::take(&mut em.primary);
    let mut providers=json!({});
    for profile in ["K01","K02","K03","K04","K05","K06"]{
        let op=format!("construct/file/{profile}/main");
        if em.exports.get(&op).is_none(){return Err("E_INTEGRITY: missing direct Knowledge constructor".into());}
        providers[profile]=json!([op]);
    }
    if primary.is_empty()||!primary.iter().all(|op|em.exports.get(op).is_some())||
        em.records["objects"][em.id("production")]["type"]!="owned:production-interface"||
        em.records["objects"][catalog]["type"]!="owned:request-catalog"||
        em.exports.get("produce/knowledge-proposal").is_none()||em.exports.get("asterion.request.resolve").is_some()||
        studies.len()!=8||studies.iter().any(|id|em.records["objects"][id]["type"]!="owned:mechanism-study")||
        evidence_roots.len()!=13||!evidence_roots.is_subset(&em.roots)||
        boundaries.as_array().is_none_or(|rows|rows.is_empty()||rows.len()>64||
            rows.iter().any(|row|row.as_str().is_none_or(|s|s.trim().is_empty()||s.len()>2048)))||
        token_pin.parse::<Digest>()?==Digest::default(){
        return Err("E_INTEGRITY: incomplete direct Creator production, studies or tokenizer".into());
    }
    let expected=object(&registry["manifest"],"parameters")?;let model=nonempty(registry,"modelRevision")?;
    if em.parents.as_object().is_none_or(|p|p.len()!=expected.len()||
        expected.keys().any(|k|!p.contains_key(&format!("{model}/{k}")))){
        return Err("E_INTEGRITY: missing acquired Creator parameter".into());
    }
    let (learn,graph_names,parameter_names)=learning(&mut em,b)?;
    if parameter_names.len()!=expected.len(){return Err("E_INTEGRITY: missed direct Creator parameter in live learning closure".into());}
    let evolution=em.object("evolution","owned:evolution-evidence",json!({
        "title":"Acquired direct Creator revision","status":"trained-candidate","independentAcceptance":"pending",
        "acquisitionComponents":registry["components"],"evidence":registry["manifest"]["evidence_roots"],
        "sourceRevision":registry["modelRevision"],"improvements":[],"regressions":[],"boundaries":boundaries}),b)?;
    let mut roots=em.ops.as_object().ok_or("E_INTERNAL: direct Creator operations")?.values()
        .map(|id|json!({"table":"mechanisms","id":id})).collect::<Vec<_>>();
    let profile=em.object("asterion.profile","asterion:profile",json!({
        "content":{"executable.production":[em.id("production")],"executable.mechanisms":studies,"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":"E09","ownedModelState":"trained_candidate",
            "acquisitionSteps":registry["step"],"ownedArchitecture":registry["manifest"]["architecture"],
            "initialOwnedAcquisition":{"profile":"E09","modelRevision":registry["modelRevision"],
                "selectorDigest":registry["selectorDigest"],"tokenizerRevision":token_pin,
                "qualityAccepted":false,"primaryOperations":primary,"directCreatorOnly":true,"requestInterpreter":"not-included"},
            "portableProviderOperations":providers,
            "nativeAcquisitionOperations":{"asterion.acquire.parameters":{"mechanism":learn,
                "program":em.id("program/asterion.acquire.parameters"),"source":"authenticated-operational-episodes",
                "graphs":graph_names,"parameters":parameter_names,"canonicalWrite":false,"independentReleaseRequired":true}}
        }}),b)?;
    roots.push(json!({"table":"objects","id":profile}));
    em.exports["asterion.profile"]=json!({"object":profile,"contract":em.templates["profileContract"],
        "policy":{"scope":"private","publication":false},"closureRoots":roots});
    let plan=json!({"schema":"nexus.first-file-plan/1","namespace":namespace,"profile":"E09","authorityEpoch":epoch,
        "ownedRoots":em.roots,"evidenceRoots":evidence_roots,"dependencies":[],
        "discovery":{"initialOwnedRegistry":pin(registry),"directCreatorOnly":true,
            "integratedCreator":{"operationalInitialization":true,"independentMotionQualification":"not-evaluated",
                "empiricalQualityAccepted":false,"canonicalAuthority":false}},
        "records":em.records,"exports":em.exports,"chunks":em.chunks});
    let _=value_bytes(&plan,b.limits.memory_bytes,0)?;
    document(&plan,usize::try_from(b.limits.output_bytes)?,b,c)
}
