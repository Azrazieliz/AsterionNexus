//! Private learned image generation. The leased target supplies every
//! creative parameter. Its separately acquired E07 supplies only request
//! resolution. Neither journal is modified or authorized for publication.
use super::super::{parse, storage};
use super::finish::{contract, symbolically_bind};
use super::*;

#[path = "bootstrap_image_evidence.rs"]
mod evidence;
#[path = "bootstrap_image_graphs.rs"]
mod graphs;

fn drawing(profile: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let mut schemas = parse(include_bytes!("bootstrap_drawing.json"), b)?;
    if let Some(frame) = profile.get("drawingFrame") {
        if frame
            .as_str()
            .is_none_or(|v| v.trim().is_empty() || v.len() > 256)
        {
            return Err("E_MODEL: bounded drawing frame required".into());
        }
        let mut grammar = schemas["document"].take();
        symbolically_bind(&mut grammar, &json!({"frame":frame}))?;
        Ok(grammar)
    } else {
        // A stand-alone supervised operator is not a full anatomical model.
        Ok(schemas["command"].take())
    }
}

fn selected(arch: &Value, b: &mut Budget<'_>) -> Result<(Value, String)> {
    let source = &arch["source"];
    let profile = &source["imageProfile"];
    let id = nonempty(profile, "id")?;
    if id.len() > 128
        || !id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'-' | b'_'))
        || profile["maximum_steps"].as_u64().is_none_or(|max| {
            max > 1 << 20 || profile["steps"].as_u64().is_none_or(|s| s == 0 || s > max)
        })
    {
        return Err("E_MODEL: image resource identity or integration bounds".into());
    }
    let vocabulary = source["ownedArchitecture"]["vocabulary"]
        .as_u64()
        .filter(|v| (264..=16_777_216).contains(v))
        .ok_or("E_MODEL: image tokenizer vocabulary")?;
    tokenizer(&source["ownedAssets"], vocabulary, b)
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<BTreeMap<&'static str, Value>> {
    let mut heads = graphs::recover(arch, b)?;
    if arch["source"]["ownedArchitecture"]["profile"] == "E02" && arch["source"]["imageProfile"].get("corpusFlowProjection").is_none() {
        radiometric::extend(arch, &mut heads, b)?;
    }
    let names = object(&arch["source"], "parameterNames")?;
    let mut visited = BTreeSet::new();
    for head in heads.values() {
        for wire in object(head, "parameters")?.keys() {
            if wire.strip_prefix("parameter/") != names.get(wire).and_then(Value::as_str) {
                return Err("E_MODEL: visual parameter alias".into());
            }
            visited.insert(wire);
        }
    }
    if visited.len() != names.len() {
        return Err("E_MODEL: visual head does not cover the acquired parameter set".into());
    }
    Ok(heads)
}

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    if !matches!(request["profile"].as_str(), Some("E01" | "E02"))
        || source["ownedAssets"].get("initialImages").is_none()
    {
        return Ok(false);
    }
    b.with_memory_cap(b.limits.memory_bytes, |b| {
        let (lex, _) = selected(arch, b)?;
        evidence::observe(request, work, &lex, b)?;
        recover(arch, b)?;
        Ok(true)
    })
}

/// Reuse exactly the same learned operation wrappers for an initial
/// acquisition or an actual fully acquired E09 corpus. No wrapper owns
/// initialized or fabricated parameters.
fn wrap_head(arch:&Value,profile:&Value,lex:&Value,domain:&str,name:&str,key:&str,mut graph:Value,b:&mut Budget<'_>)->Result<(Value,&'static str,Value)>{
        // These programs are emitted only after the actual source-bound
        // acquisition, with its fitted shared codec. Historical programs do
        // not assert this capability merely because a recipe exists.
        if matches!(domain,"e01"|"e02")&&matches!(key,"source-encode"|"decode"){
            if let Some(texture)=profile.get("artworkTextureCurriculum"){graph["artworkTextureCurriculum"]=texture.clone();}
        }
        if key=="latent-detail"{graph["artworkLatentDetail"]=json!(crate::owned_artwork_corpus::latent_detail::POLICY);}
        if key=="texture-detail"{graph["artworkDetailPacking"]=profile.get("artworkDetailPacking").ok_or("E_MODEL: selected packed Artwork detail production profile")?.clone();}
        let ports = |k: &str| -> Result<Vec<&str>> {
            Ok(object(&graph, k)?.keys().map(String::as_str).collect())
        };
        let boundary = |inputs: &[&str], outputs: &[&str]| {
            let mut boundary=contract(domain,name,inputs,outputs);
            // Native flow steps and optional packed/flow specialists use the
            // kernel's existing tensor/controls envelope. A flat-only signed
            // precondition would reject that actual execution before dispatch.
            if matches!(key,"flow"|"flow-source"|"detail-flow"|"texture-detail"){
                boundary["preconditions"]=json!(inputs.iter().map(|name|json!({"op":"or","terms":[
                    {"op":"present","value":{"path":format!("/{name}")}},
                    {"op":"present","value":{"path":format!("/tensors/{name}")}}]})).collect::<Vec<_>>());
            }
            boundary
        };
        let (program, kernel, c) = match key {
            "context" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex});
                p["encoder"] = graph;
                if matches!(domain,"e01"|"e02"){if let Some(corpus)=profile.get("corpusFlowProjection"){p["artworkCorpusFlowProjection"]=corpus.clone();}}
                (
                    p,
                    "sequence.encode",
                    boundary(&["text"], &["context", "mask", "tokenCount"]),
                )
            }
            "flow" | "flow-source" | "detail-flow" => {
                let c = boundary(&ports("inputs")?, &["state"]);
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],
                    "velocity":"velocity","output":"state","steps":profile["steps"],"maximumSteps":profile["maximum_steps"],"method":"heun"}});
                if key=="detail-flow"{p["artworkIndependentDetailFlow"]=crate::owned_artwork_corpus::stochastic_detail::serving_geometry(&arch["programs"]["codec"])?;}
                p["field"] = graph;
                (p, "tensor.flow", c)
            }
            "analytic-drawing" | "physical-scene" | "inverse-hypotheses" => {
                let grammar = if key == "analytic-drawing" {
                    drawing(profile, b)?
                } else {
                    radiometric::schema(key, arch, b)?
                };
                let capacity = graph["inputs"]["tokens"]["shape"][1]
                    .as_u64()
                    .filter(|v| (2..=1 << 20).contains(v))
                    .ok_or("E_MODEL: bounded image decode")?;
                let mut policy = json!({"beam_width":4,"max_tokens":capacity,"max_grammar_states":32768,
                       "plausibility_log_margin":4.0,"max_interpretations":4});
                if key=="physical-scene"||key=="inverse-hypotheses"{policy["structural_progress"]=json!(true);}
                policy["revision"] = json!(hash(&serde_json::to_vec(&policy)?));
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "token_input":"tokens","logits_output":"logits","context_inputs":{"native":"context_tensor","native_mask":"context_mask"},
                    "tokenizer":lex,"policy":policy});
                p["forward"] = graph;
                p["schema"] = grammar;
                (
                    p,
                    "sequence.decode",
                    boundary(
                        &["context_tensor", "context_mask"],
                        &["complete", "values", "decode_policy", "bounded_search"],
                    ),
                )
            }
            _ => {
                let c = boundary(&ports("inputs")?, &ports("outputs")?);
                (graph, "tensor.program", c)
            }
        };
    Ok((program,kernel,c))
}

pub(super) fn corpus_publication_heads(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    let domain=match arch["profile"].as_str(){Some("E01")=>"e01",Some("E02")=>"e02",_=>return Err("E_SCOPE: Artwork corpus production heads".into())};
    let (lex,_)=selected(arch,b)?;
    let profile=&arch["source"]["imageProfile"];
    let prefix=format!("owned/{}/",nonempty(profile,"id")?);
    let mut result=serde_json::Map::new();
    for(key,graph)in recover(arch,b)?{
        b.branch()?;
        let name=format!("{prefix}{key}");
        let (program,kernel,contract)=wrap_head(arch,profile,&lex,domain,&name,key,graph.clone(),b)?;
        result.insert(key.to_owned(),json!({"graph":graph,"program":program,"kernel":kernel,"contract":contract,"operation":name}));
    }
    Ok(Value::Object(result))
}
fn heads(
    em: &mut Emitter<'_>,
    arch: &Value,
    domain: &str,
    lex: &Value,
    b: &mut Budget<'_>,
) -> Result<Value> {
    let mut refs = json!({});
    let profile = &arch["source"]["imageProfile"];
    let prefix = format!("owned/{}/", nonempty(profile, "id")?);
    let programs = recover(arch, b)?;
    for (key, unbound) in programs {
        let name = format!("{prefix}{key}");
        let graph = em.fill(arch, unbound)?;
        let (program,kernel,c)=wrap_head(arch,profile,lex,domain,&name,key,graph,b)?;
        refs[key] = json!(em.mechanism(&name, program, kernel, c, true, b)?);
    }
    if em.primary.len() != if domain == "e01" { 8 } else { 10 } {
        return Err("E_INTEGRITY: incomplete visual model".into());
    }
    let name = format!("{prefix}export");
    refs["export"] = json!(em.mechanism(
        &name,
        json!({"schema":"asterion.codec/1","format":"png","input":"media",
        "layout":"NCHW","sampleDomain":"signed-unit","nativeRasterObservation":true}),
        "media.encode",
        contract(
            domain,
            &name,
            &["media"],
            &["bytes", "mime", "sha256", "format", "metadata"]
        ),
        false,
        b
    )?);
    Ok(refs)
}

/// Reuse the exact original native image controllers, with either actual
/// first-edition mechanism handles or E09's explicit semantic relocation
/// markers. Output pixels always come from the same acquired heads.
fn image_refs(arch:&Value,owner:Value,domain:&str,mut refs:Value)->Result<Value>{
    let profile = &arch["source"]["imageProfile"];
    let spec = &arch["source"]["ownedArchitecture"];
    let count = profile["context_capacity"]
        .as_u64()
        .filter(|n| *n >= 3)
        .ok_or("E_MODEL: brief capacity")?;
    let width = spec["context_width"]
        .as_u64()
        .ok_or("E_MODEL: context width")?;
    let nodes = profile["construction"]["nodes"]
        .as_u64()
        .ok_or("E_MODEL: construction nodes")?;
    let h = profile["extent"][0].as_u64().ok_or("E_MODEL: height")?;
    let w = profile["extent"][1].as_u64().ok_or("E_MODEL: width")?;
    let channels = spec["input_channels"]
        .as_u64()
        .ok_or("E_MODEL: RGB(A) channels")?;
    let flow=if domain=="e01"{"image-flow"}else{"realistic-image-flow"};
    refs["owner"] = owner;
    refs["constructionType"] = json!(format!(
        "owned:{}-construction",
        spec["profile"].as_str().ok_or("E_MODEL: image profile")?
    ));
    refs["latent"] = arch["programs"][flow]["inputs"]["state"]["shape"].clone();
    refs["contextShape"] = json!([1, count + nodes, width]);
    refs["contextPad"] = json!(nodes * width);
    refs["maskShape"] = json!([1, 1, 1, count + nodes]);
    refs["maskPad"] = json!(nodes);
    refs["maskGrid"] = json!([1, 1, h, w]);
    refs["height"] = json!(h);
    refs["width"] = json!(w);
    refs["channels"] = json!(channels);
    refs["pixels"] = json!(w * h);
    refs["samples"] = json!(w * h * channels);
    Ok(refs)
}
fn image_controller(mut p:Value,refs:&Value,domain:&str,operation:&str,source:&str)->Result<(Value,Value,Vec<&'static str>)>{
        symbolically_bind(&mut p, refs)?;
        let mut inputs = vec!["instruction", "seed", "revision"];
        let mut dependencies = vec!["context", "decode", "export"];
        if source == "edit" {
            inputs.extend([
                "source",
                "editable",
                "fields",
                "labels",
                "adjacency",
                "valid",
            ]);
            dependencies.extend([
                "native-construction",
                "source-encode",
                "flow-source",
                "edit-localization",
            ]);
        } else {
            dependencies.push("flow");
        }
        // Preserve the original invocation ABI. Missing Knowledge is an
        // identity transform and editing still applies its mask *after* transfer.
        let bindings=p["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: image controller")?;
        let raw=bindings.iter_mut().find(|r|r["name"]=="raw").ok_or("E_MODEL: decoded image")?;
        let decoded=raw["value"].take();
        raw["value"]=json!({"op":"image.transfer","tensor":decoded,
            "models":{"op":"get","value":{"op":"input","path":""},"path":"/visualKnowledge","default":{"op":"const","value":[]}}});
        let rules=raw["value"]["models"].clone();
        p["body"]["value"]["body"]["body"]["fields"]["objects"]["items"][1]["fields"]["payload"]["fields"]["visualKnowledge"]=rules;
        let mut c = contract(
            domain,
            operation,
            &inputs,
            &["artifacts", "objects", "outputs", "construction", "state"],
        );
        c["inputs"]["visualKnowledge"]=contract(domain,operation,&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone();
    Ok((p,c,dependencies))
}
pub(super) fn corpus_auxiliary_operations(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    let profile=&arch["source"]["imageProfile"];
    let mut refs=json!({});
    let domain=match arch["profile"].as_str(){Some("E01")=>"e01",Some("E02")=>"e02",_=>return Err("E_SCOPE: image corpus auxiliary operations".into())};
    for role in ["context","source-encode","decode","flow","flow-source","native-construction","edit-localization","export"]{
        refs[role]=json!({"nativeRef":format!("artwork-acquired:artwork-production/{role}")});
    }
    if domain=="e01"{refs["analytic-drawing"]=json!({"nativeRef":"artwork-acquired:artwork-production/analytic-drawing"});}
    let refs=image_refs(arch,json!({"nativeOwner":true}),domain,refs)?;
    let mut templates=parse(include_bytes!("bootstrap_image.json"),b)?;
    let mut result=serde_json::Map::new();
    let export=format!("owned/{}/export",nonempty(profile,"id")?);
    result.insert("export".to_owned(),json!({"schema":"asterion.acquired-artwork-production-operation/1","operation":export,
        "mode":"deterministic","kernel":"media.encode","program":{"schema":"asterion.codec/1","format":"png","input":"media",
        "layout":"NCHW","sampleDomain":"signed-unit","nativeRasterObservation":true},
        "contract":contract(domain,&export,&["media"],&["bytes","mime","sha256","format","metadata"]),"dependencies":[]}));
    for (role,operation,source) in [("image","produce/image","render"),("image-edit","produce/image-edit","edit")]{
        let (program,c,dependencies)=image_controller(templates[source].take(),&refs,domain,operation,source)?;
        let dependencies=dependencies.into_iter().map(|name|format!("artwork-acquired:artwork-production/{name}")).collect::<Vec<_>>();
        result.insert(role.to_owned(),json!({"schema":"asterion.acquired-artwork-production-operation/1","operation":operation,
            "mode":"creative","kernel":"native.program","program":program,"contract":c,"dependencies":dependencies}));
    }
    Ok(Value::Object(result))
}
fn production(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    domain: &str,
    refs: Value,
    templates: &mut Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let profile=&arch["source"]["imageProfile"];
    let count=profile["context_capacity"].as_u64().ok_or("E_MODEL: brief capacity")?;
    let h=profile["extent"][0].as_u64().ok_or("E_MODEL: height")?;
    let w=profile["extent"][1].as_u64().ok_or("E_MODEL: width")?;
    let title=if domain=="e01"{"Anime Image Generation"}else{"Realistic Image Generation"};
    let refs=image_refs(arch,json!(namespace),domain,refs)?;
    for (operation, source) in [("produce/image", "render"), ("produce/image-edit", "edit")] {
        let (p,c,dependencies)=image_controller(templates[source].take(),&refs,domain,operation,source)?;
        let id = em.mechanism(operation, p, "native.program", c, true, b)?;
        em.records["mechanisms"][&id]["payload"]["mode"] = json!("creative");
        let roots = em.exports[operation]["closureRoots"]
            .as_array_mut()
            .ok_or("E_INTERNAL: visual operation dependencies")?;
        for key in dependencies {
            roots.push(json!({"table":"mechanisms","id":nonempty(&refs,key)?}));
        }
    }
    let production = em.object(
        "production",
        "owned:production-interface",
        json!({
        "title":title,"actions":{"produce":{"operation":"produce/image","mode":"creative"}},
        "actionLabels":{"produce":"Create image"},"inputSlots":[],
        "parameterControls":[{"id":"instruction","type":"text","label":"Visual brief"}],
        "visualKnowledge":"asterion.visual-transfer/1","nativeStateRetained":true,"contextCapacity":count,"height":h,"width":w,
        "mechanism":em.ops["produce/image"],"gridCorrection":{"operation":"produce/image-edit",
            "source":"signed-unit-NCHW","authorizedMask":"editable","preserveAlpha":true,
            "fields":["labels","fields","adjacency","valid"],"localization":"proposal-only"}}),
        b,
    )?;
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":title}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/image":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":count-2}},
                "required":["instruction"],"additionalProperties":false},"referents":[production]}}}),b)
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
    let registry = target.registry;
    let domain = match registry["profile"].as_str() {
        Some("E01") => "e01",
        Some("E02") => "e02",
        _ => return Err("E_PERMISSION: private visual target required".into()),
    };
    if scope_sha256.parse::<Digest>()? == Digest::default()
        || maximum == 0
        || target.request["profile"] != registry["profile"]
        || resolver.registry["profile"] != "E07"
        || registry["productionSourceBound"] != true
        || resolver.registry["productionSourceBound"] != true
        || registry["signerSha256"] != resolver.registry["signerSha256"]
        || registry["job"] == resolver.registry["job"]
        || registry["job"] == namespace
        || resolver.registry["job"] == namespace
        || registry["modelRevision"] == resolver.registry["modelRevision"]
    {
        return Err(
            "E_PERMISSION: independent signed visual and resolver journals required".into(),
        );
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let (lex, token_pin) = selected(arch, b)?;
    let observed = evidence::observe(target.request, target.work, &lex, b)?;
    let mut em = new_emitter(namespace.parse()?, registry, maximum, sink, b)?;
    let mut templates = parse(include_bytes!("bootstrap_image.json"), b)?;
    for k in ["sequence.encode", "media.encode", "tensor.flow"] {
        em.templates[k] = templates[k].take();
    }
    em.templates["profileContract"] = templates[domain].take();
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = heads(&mut em, arch, domain, &lex, b)?;
    if domain == "e02" {
        radiometric::proposals(&mut em, arch, namespace, &refs, b)?;
    }
    let catalog = production(
        &mut em,
        arch,
        namespace,
        domain,
        refs.clone(),
        &mut templates,
        b,
    )?;

    let mut artifacts = BTreeMap::new();
    let mut roots = BTreeSet::new();
    for (id, raw) in observed.originals {
        let mime = match source["ownedAssets"]["initialImages"][&id].as_str() {
            Some("jpeg") => "image/jpeg",
            Some("webp") => "image/webp",
            Some("png") => "image/png",
            None => "application/json",
            _ => return Err("E_EVIDENCE: unexpected image original format".into()),
        };
        let chunk = em.chunk(&raw, b)?;
        roots.insert(nonempty(&chunk, "chunk")?.to_owned());
        let resource = em.object(
            &format!("artifact/{id}/resource"),
            "native:resource",
            json!({"mime":mime,"size":raw.len(),"sha256":id,"chunks":[chunk]}),
            b,
        )?;
        let object=em.object(&format!("artifact/{id}"),"native:representation",json!({
            "title":if mime=="application/json"{"Structured acquisition document"}else{"Visual original"},
            "mime":mime,"resource":resource,"sha256":id,"bytes":raw.len(),"evidence":[id]}),b)?;
        artifacts.insert(id, object);
    }
    let mut studies = vec![];
    for (role, ids) in observed.roles {
        let heads: &[&str] = match role.as_str() {
            "codec" => &["source-encode", "decode"],
            "image-flow" | "realistic-image-flow" => &["context", "flow"],
            "analytic-drawing" => &["context", "analytic-drawing"],
            "native-conditioning" => &[
                "native-construction",
                "flow-source",
                "source-encode",
                "decode",
            ],
            "edit-localization" => &["edit-localization"],
            "radiometric-construction" => &["physical-source", "physical-scene"],
            "radiometric-inverse" => &["physical-source", "inverse-hypotheses"],
            _ => return Err("E_MODEL: visual stage role".into()),
        };
        let mechanisms = heads
            .iter()
            .map(|name| nonempty(&refs, name))
            .collect::<Result<Vec<_>>>()?;
        let mut demos = vec![];
        for id in &ids {
            let item = artifacts
                .get(id)
                .ok_or("E_EVIDENCE: unbound visual evidence")?;
            demos.push(json!({"object":item,"label":"Authorized original"}));
        }
        studies.push(em.object(
            &format!("study/{role}"),
            "owned:mechanism-study",
            json!({
            "title":role,"competencies":[role],"mechanism":mechanisms,"evidence":ids,
            "status":"construction-evidence","demonstrations":demos}),
            b,
        )?);
    }
    let boundaries=json!(["Private acquisition at the signed image grid. No independent quality or refinement acceptance.",
        "The original, explicit edit mask and raw result remain separate; localization is not authority.",
        if domain=="e02"{"Physical scene and inverse hypotheses are proposals, not observed calibration."}
        else if source["imageProfile"].get("drawingFrame").is_some(){"Analytic drawing proposals have no independent anatomical acceptance."}
        else{"Single curve command supervision is not full anatomical construction."}]);
    finish::paired(
        em,
        resolver,
        scope_sha256,
        epoch,
        &catalog,
        &token_pin,
        studies,
        roots,
        &boundaries,
        b,
        c,
    )
}
