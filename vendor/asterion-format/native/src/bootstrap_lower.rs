//! Native first-edition lowering. Graphs and f32 values originate in one
//! reverified, held acquisition journal. No imported model, closure, plan,
//! declarations of success or package-signing keys are input. An E07 can
//! supply its own acquired request decoder; another profile must not pretend
//! its main graph is the independently acquired language interpreter.
use super::{
    bootstrap_registry::{document, span},
    exact, json, operative, value_bytes, AtomicBool, Budget, Digest, Hash, Result, Sha256, Value,
};
use crate::{
    native_session::learning_cycle::Work,
    neutral::{
        identity::{NamespaceId, SemanticId},
        ChunkKind,
    },
};
use std::collections::{BTreeMap, BTreeSet};

#[path = "bootstrap_animation.rs"]
mod animation;
#[path = "bootstrap_creator.rs"]
mod creator;
#[path = "bootstrap_visual_study.rs"]
mod visual_study;
#[path = "bootstrap_finish.rs"]
mod finish;
#[path = "bootstrap_geometry_seed_bundle.rs"]
mod geometry_seed_bundle;
#[path = "bootstrap_geometry_rig_seed.rs"]
mod geometry_rig_seed;
#[path = "bootstrap_geometry_pbr_seed.rs"]
mod geometry_pbr_seed;
#[path = "bootstrap_geometry_unmapped_seed.rs"]
mod geometry_unmapped_seed;
#[path = "bootstrap_geometry_morph_seed.rs"]
mod geometry_morph_seed;
#[path = "bootstrap_geometry_assembly_seed.rs"]
mod geometry_assembly_seed;
#[path = "bootstrap_geometry_brief_seed.rs"]
mod geometry_brief_seed;
#[path = "bootstrap_geometry_hierarchy_seed.rs"]
mod geometry_hierarchy_seed;
#[path = "bootstrap_geometry.rs"]
mod geometry;
#[path = "bootstrap_image_genesis.rs"]
mod image_genesis;
pub(crate) fn sound_corpus_publication_heads(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{sound::corpus_publication_heads(architecture,b)}
pub(crate) fn sound_corpus_auxiliary_operations(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{sound::corpus_auxiliary_operations(architecture,b)}
pub(crate) fn animation_spatial_source_successor(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    if tier.ends_with(crate::owned_spatial_translation::SUFFIX){animation::spatial_seed::derive_translation(definition,tier,b)}
    else{animation::spatial_seed::derive(definition,tier,b)}
}
pub(crate) fn animation_corpus_publication_heads(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{animation::corpus_publication_heads(architecture,b)}
pub(crate) fn animation_corpus_auxiliary_operations(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{animation::corpus_auxiliary_operations(architecture,b)}
pub(crate) fn geometry_corpus_publication_heads(architecture:&Value,learned_hierarchy:bool,learned_articulated:bool,b:&mut Budget<'_>)->Result<Value>{geometry::corpus_publication_heads(architecture,learned_hierarchy,learned_articulated,b)}
pub(crate) fn geometry_corpus_auxiliary_operations(architecture:&Value,learned_hierarchy:bool,learned_articulated:bool,learned_articulated_reference:bool,b:&mut Budget<'_>)->Result<Value>{geometry::corpus_auxiliary_operations(architecture,learned_hierarchy,learned_articulated,learned_articulated_reference,b)}
pub(crate) fn artwork_corpus_publication_heads(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{
    image_genesis::corpus_publication_heads(architecture,b)
}
pub(crate) fn artwork_corpus_tokenizer(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{
    let source=&architecture["source"];
    let vocabulary=source["ownedArchitecture"]["vocabulary"].as_u64().ok_or("E_MODEL: actual Artwork corpus tokenizer vocabulary")?;
    Ok(tokenizer(&source["ownedAssets"],vocabulary,b)?.0)
}
pub(crate) fn artwork_corpus_auxiliary_operations(architecture:&Value,b:&mut Budget<'_>)->Result<Value>{
    image_genesis::corpus_auxiliary_operations(architecture,b)
}
pub(crate) fn verify_artwork_corpus_heads(architecture:&Value,b:&mut Budget<'_>)->Result<()>{
    image_genesis::recover(architecture,b)?;
    Ok(())
}

#[path = "bootstrap_radiometric.rs"]
mod radiometric;
#[path = "bootstrap_recognition.rs"]
mod recognition;
#[path = "bootstrap_sound.rs"]
mod sound;
#[path = "bootstrap_voice.rs"]
mod voice;

/// Both views must be created while their authenticated, independently
/// admitted journal leases are alive. Never accept a caller's manifest.
pub(super) struct Acquired<'a> {
    pub request: &'a Value,
    pub proof: &'a Value,
    pub registry: &'a Value,
    pub work: &'a Work,
}

/// Native-only overlay: constructed exclusively by the authenticated
/// full + extracted acoustic registry admission.
pub(super) struct VoiceOverlay<'a>{
    pub proof:&'a Value,pub work:&'a Work,pub selected:&'a BTreeSet<String>
}
pub(super) fn compile_voice_successor<'a>(full:Acquired<'a>,overlay:VoiceOverlay<'_>,namespace:&str,epoch:u64,maximum:u64,
    sink:&'a mut dyn FnMut(&[u8])->Result<()>,b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    voice::compile_direct_overlay(full,Some(overlay),namespace,epoch,maximum,sink,b,c)
}

pub(super) fn compile_paired(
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
    match target.request["profile"].as_str() {
        Some("E01") => image_genesis::compile(
            target,
            Some((resolver, scope_sha256)),
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E02") => radiometric::compile(
            target,
            Some((resolver, scope_sha256)),
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E03") => geometry::compile(
            target,
            Some((resolver, scope_sha256)),
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E04") => animation::compile(
            target,
            Some((resolver, scope_sha256)),
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E05") => sound::compile(
            target,
            Some((resolver, scope_sha256)),
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E06") => voice::compile(
            target,
            resolver,
            scope_sha256,
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        Some("E08") => recognition::compile(
            target,
            resolver,
            scope_sha256,
            namespace,
            epoch,
            maximum,
            sink,
            b,
            c,
        ),
        _ => Err(
            "E_INCOMPLETE: no complete paired producer admitted for this acquired profile".into(),
        ),
    }
}

pub(super) fn check_creator_page(
    request: &Value,
    role: &str,
    page: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    creator::validate(request, role, page, b)
}
pub(super) fn creator_bundle_count(request:&Value,b:&mut Budget<'_>)->Result<usize>{creator::bundle_count(request,b)}
pub(super) fn creator_bundle_identities(request:&Value,b:&mut Budget<'_>)->Result<std::collections::BTreeSet<String>>{creator::bundle_identities(request,b)}
pub(super) fn project_creator_full_pair(request:&Value,role:&str,page:&mut Value,b:&mut Budget<'_>)->Result<()> {
    creator::project_full_pair(request,role,page,b)
}


/// Pure structural proof through the same cuts used by private publication.
/// No samples, learned values, package authority or numerical execution enter
/// this check; it only proves that a constructed visual graph can be lowered.
pub(super) fn validate_visual_architecture(arch:&Value,b:&mut Budget<'_>)->Result<()>{
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02")){
        return Err("E_MODEL: visual growth profile".into())
    }
    image_genesis::recover(arch,b).map(|_|())
}

// Called only after independently authenticated Creator gate validation.
/// Spatial branches are available to every profile with a genuine
/// convolution feature. The profile's actual production extractor must
/// admit the transformed graph before training, rather than assuming a
/// compatible-looking training tensor implies a usable executable.
pub(super) fn validate_spatial_expansion(arch:&Value,b:&mut Budget<'_>)->Result<()>{
    match arch["profile"].as_str(){
        Some("E01"|"E02")=>validate_visual_architecture(arch,b),
        Some("E03")=>geometry::validate_growth(arch,b),
        Some("E04")=>animation::validate_growth(arch,b),
        Some("E05")=>sound::validate_growth(arch,b),
        Some("E06")=>voice::validate_growth(arch,b),
        // Writing exports its actual acquired graph bodies without a
        // visual head cut; ordinary graph admission checks operators.
        Some("E07")=>Ok(()),
        Some("E08")=>recognition::validate_growth(arch,b),
        Some("E09")=>creator::validate_growth(arch,b),
        _=>Err("E_MODEL: executable spatial profile".into()),
    }
}

pub(super) fn compile_creator(
    target: Acquired<'_>,
    resolver: Acquired<'_>,
    scope_sha256: &str,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    seed: &str,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    creator::compile(
        target,
        resolver,
        scope_sha256,
        namespace,
        epoch,
        maximum,
        Some(seed),
        sink,
        b,
        c,
    )
}

/// A same-host operational state is not a first-edition qualification. All
/// actual trained E09/E07 journals and originals remain independently reopened.
pub(super) fn compile_operational_creator(
    target: Acquired<'_>, resolver: Acquired<'_>, scope: &str, namespace: &str,
    epoch: u64, maximum: u64, sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>, c: &AtomicBool,
) -> Result<Vec<u8>> {
    creator::compile(target,resolver,scope,namespace,epoch,maximum,None,sink,b,c)
}

// Canonical v1 packing target only. Never use a transient memory grant
// to change signed chunk boundaries on a later independent verification.
const LAYOUT_TARGET: usize = 6 << 20;
const TENSOR_PAGE: usize = 1 << 20;

/// Checkpoint pages are intentionally small for optimizer updates. Repeating
/// their full descriptors in the pack, graphs, heads and parent catalog can
/// exhaust the signed plan before even opening a multi-GiB candidate. Derive
/// a bounded pack run from the authenticated topology, never free RAM, so a
/// later verifier deterministically regenerates the same plan.
fn tensor_run(proof: &Value, b: &mut Budget<'_>) -> Result<usize> {
    let mut pages = 0u64;
    let mut weights = 0u64;
    for row in object(&proof["checkpoint"], "parameters")?.values() {
        b.charge(4, 0)?;
        for name in ["tensor", "first", "second"] {
            let spans = row[name]["nativeSpans"].as_array()
                .ok_or("E_INTEGRITY: missing signed optimizer pages")?;
            pages = pages.checked_add(u64::try_from(spans.len())?)
                .ok_or("E_LIMIT: checkpoint page count")?;
        }
        weights = weights.checked_add(row["tensor"]["bytes"].as_u64()
            .ok_or("E_INTEGRITY: missing signed tensor extent")?)
            .ok_or("E_LIMIT: edition weight extents")?;
    }
    // Each verified descriptor contains two 64-character hashes. No legacy
    // signed progress document (at most 2 MiB) can cross this lower bound.
    // Thus all previously issuable plans keep the original chunk boundaries.
    if pages <= (2u64 << 20) / 128 {
        return Ok(TENSOR_PAGE);
    }
    // Target 4 KiB of plan space per run across its repeated projections.
    // Leave room for raw + checked copies within the neutral record policy.
    // This is a layout heuristic; the exact plan, read and memory checks stay.
    let runs = (LAYOUT_TARGET / 4096) as u64;
    let pages_per_run = weights.div_ceil(runs).div_ceil(TENSOR_PAGE as u64).clamp(1, 8);
    Ok(usize::try_from(pages_per_run)? * TENSOR_PAGE)
}
const STUDIES: [(&str, &str); 4] = [
    ("language", "language-realization"),
    ("narrative", "discourse-plan"),
    ("continuity", "semantic-entailment"),
    ("revision", "document-revision"),
];

fn hash(raw: &[u8]) -> String {
    format!("{:x}", Sha256::digest(raw))
}
fn nonempty<'a>(row: &'a Value, k: &str) -> Result<&'a str> {
    row[k]
        .as_str()
        .filter(|x| !x.trim().is_empty() && x.len() <= 65536)
        .ok_or_else(|| format!("E_INCOMPLETE: actual writing content {k}").into())
}
fn study_text<'a>(row:&'a Value,key:&str,b:&mut Budget<'_>)->Result<&'a str>{
    let text=row[key].as_str().filter(|t|!t.trim().is_empty()).ok_or("E_INCOMPLETE: actual writing source")?;
    let bytes=text.len() as u64;
    // The selected original, signed representation and exact native chunk
    // coexist here. Admission follows actual receiver resources, not 64 KiB.
    if bytes.checked_mul(8).is_none_or(|need|need>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: Writing source evidence workspace".into())}
    b.charge(bytes,0)?;Ok(text)
}
fn object<'a>(row: &'a Value, k: &str) -> Result<&'a serde_json::Map<String, Value>> {
    row[k]
        .as_object()
        .filter(|f| !f.is_empty())
        .ok_or_else(|| format!("E_INCOMPLETE: {k}").into())
}

#[path="bootstrap_writing_library_teacher.rs"] pub(super) mod writing_library_teacher;
fn studies(request: &Value,b:&mut Budget<'_>) -> Result<Value> {
    let source = &request["proposal"]["architecture"]["source"];
    let writing = &source["ownedAssets"]["initialWriting"];
    exact(writing, &["studies", "declaredBoundaries"])?;
    if writing["declaredBoundaries"].as_array().is_none_or(|a| {
        a.is_empty()
            || a.len() > 64
            || a.iter().any(|s| {
                s.as_str()
                    .is_none_or(|t| t.trim().is_empty() || t.len() > 2048)
            })
    }) {
        return Err("E_EVIDENCE: explicit writing boundaries required".into());
    }
    let inputs = &writing["studies"];
    let derived=source.get("libraryDerivedWriting").map(|proof|writing_library_teacher::verify(proof,inputs,b)).transpose()?;

    exact(inputs, &["language", "narrative", "continuity", "revision"])?;
    let mut ids = BTreeSet::new();
    let mut out = json!({});
    for (role, component) in STUDIES {
        let text = study_text(inputs,role,b)?;
        let digest = hash(text.as_bytes());
        if !ids.insert(digest.clone()) {
            return Err("E_EVIDENCE: different writing studies cannot alias one original".into());
        }
        let stages = request["proposal"]["acquisition"]["stages"]
            .as_array()
            .ok_or("E_MODEL: stages")?;
        let samples = request["samples"].as_array().ok_or("E_MODEL: samples")?;
        let reached = stages.iter().enumerate().any(|(i, stage)| {
            stage["corpus"] == component
                && samples.iter().any(|sample| {
                    sample["stage"] == format!("stage-{i}")
                        && sample["evidence"]
                            .as_array()
                            .is_some_and(|roots| roots.iter().any(|v| *v == digest))
                })
        });
        if !reached {
            return Err(
                "E_EVIDENCE: writing study is not the selected original of its acquired component"
                    .into(),
            );
        }
        out[role] = json!({"text":text,"sha256":digest,"bytes":text.len(),"component":component});
        if let Some(evidence)=&derived{out[role]["libraryDerivedEvidence"]=evidence.clone();}
    }
    Ok(out)
}

// Admission of training stages does not imply admission of an inference
// graph. Its actual output must depend on every exercised language slot
// and declared port, including the request context and its padding mask.
fn shared_taught_extension(arch:&Value,graph:&Value,key:&str)->bool{
    let Some(owned)=key.strip_prefix("parameter/evolution.")else{return false;};
    if owned.is_empty()||arch["source"]["parameterNames"][key].as_str()!=key.strip_prefix("parameter/"){
        return false;
    }
    let Some(descriptor)=graph["parameters"].get(key)else{return false;};
    // Every non-serving graph in an admitted E07 belongs to its complete
    // supervised curriculum. A mirror is additional acquired computation
    // only when it shares that exact canonical parameter representation.
    arch["programs"].as_object().is_some_and(|programs|programs.iter().any(|(name,taught)|
        !matches!(name.as_str(),"request-encoder"|"request-decoder")&&taught["parameters"].get(key)==Some(descriptor)))
}
fn decoder_path(arch: &Value, graph: &Value, output: &str, intent: bool) -> Result<()> {
    let realization = arch["programs"]
        .as_object()
        .and_then(|programs| programs.get("language-realization"))
        .ok_or("E_MODEL: direct language acquisition program")?;
    let inputs = object(graph, "inputs")?;
    let params = object(graph, "parameters")?;
    let mut targets = object(realization, "parameters")?
        .keys()
        .filter(|key| {
            if intent {
                key.starts_with("parameter/intent.")
            } else {
                [
                    "parameter/tokens.",
                    "parameter/blocks.",
                    "parameter/norm.",
                    "parameter/logits.",
                ]
                .iter()
                .any(|prefix| key.starts_with(prefix))
            }
        })
        .collect::<BTreeSet<_>>();
    for key in params.keys().filter(|key|key.starts_with("parameter/evolution.")){
        if !shared_taught_extension(arch,graph,key){return Err("E_MODEL: request extension has no exact acquired teaching path".into());}
        targets.insert(key);
    }
    if graph["owned_architecture"] != realization["owned_architecture"]
        || params.keys().collect::<BTreeSet<_>>() != targets
    {
        return Err("E_MODEL: decoder slots are not the acquired writing head".into());
    }
    exact(&graph["outputs"], &[output])?;
    let mut used = BTreeSet::from([nonempty(&graph["outputs"], output)?]);
    for node in graph["nodes"]
        .as_array()
        .ok_or("E_MODEL: request program nodes")?
        .iter()
        .rev()
    {
        let id = nonempty(node, "id")?;
        if !used.remove(id) {
            return Err("E_MODEL: disconnected request program".into());
        }
        for edge in node["inputs"]
            .as_array()
            .ok_or("E_MODEL: request program edge")?
        {
            used.insert(edge.as_str().ok_or("E_MODEL: malformed request input")?);
        }
    }
    if used.len() != inputs.len() + params.len()
        || inputs
            .keys()
            .chain(params.keys())
            .any(|name| !used.contains(name.as_str()))
    {
        return Err("E_MODEL: request decoder ignores context, mask or training parameters".into());
    }
    Ok(())
}

fn selectors(request: &Value) -> Result<(u64, u64, u64)> {
    if request["profile"] != "E07" {
        return Err("E_INCOMPLETE: this profile requires a separately enrolled, fully acquired E07 request resolver".into());
    }
    let arch = &request["proposal"]["architecture"];
    let spec = &arch["source"]["ownedArchitecture"];
    let vocabulary = spec["vocabulary"]
        .as_u64()
        .filter(|v| *v >= 264)
        .ok_or("E_MODEL: literal tokenizer vocabulary")?;
    let width = spec["context_width"]
        .as_u64()
        .ok_or("E_MODEL: language context width")?;
    let encoder = &arch["programs"]["request-encoder"];
    let forward = &arch["programs"]["request-decoder"];
    let contexts = encoder["inputs"]["tokens"]["shape"][1]
        .as_u64()
        .filter(|n| *n >= 2944)
        .ok_or("E_INCOMPLETE: actual E07 catalog context encoder required")?;
    let tokens = forward["inputs"]["tokens"]["shape"][1]
        .as_u64()
        .filter(|n| *n >= 256)
        .ok_or("E_INCOMPLETE: actual E07 request decoder required")?;
    exact(&encoder["inputs"], &["tokens"])?;
    exact(&forward["inputs"], &["tokens", "native", "native_mask"])?;
    let out = |g: &Value, name: &str| -> Result<Value> {
        let id = nonempty(&g["outputs"], name)?;
        g["nodes"]
            .as_array()
            .and_then(|nodes| nodes.iter().find(|r| r["id"] == id))
            .map(|r| r["shape"].clone())
            .ok_or_else(|| "E_MODEL: actual language output edge".into())
    };
    if encoder["entry"] != "intent"
        || forward["entry"] != "sequence"
        || encoder["inputs"]["tokens"]["shape"] != json!([1, contexts])
        || forward["inputs"]["tokens"]["shape"] != json!([1, tokens])
        || forward["inputs"]["native"]["shape"] != json!([1, contexts, width])
        || forward["inputs"]["native_mask"]["shape"] != json!([1, 1, 1, contexts])
        || out(encoder, "context")? != json!([1, contexts, width])
        || out(forward, "logits")? != json!([1, tokens, vocabulary])
        || object(encoder, "parameters")?
            .keys()
            .any(|k| !k.starts_with("parameter/intent.")&&!shared_taught_extension(arch,encoder,k))
        || object(forward, "parameters")?.keys().any(|k| {
            ![
                "parameter/tokens.",
                "parameter/blocks.",
                "parameter/norm.",
                "parameter/logits.",
            ]
            .iter()
            .any(|p| k.starts_with(p))
            &&!shared_taught_extension(arch,forward,k)
        })
        || encoder["parameters"]
            .get("parameter/intent.tokens.weight")
            .is_none()
        || forward["parameters"]
            .get("parameter/tokens.weight")
            .is_none()
        || forward["parameters"]
            .get("parameter/logits.weight")
            .is_none()
    {
        return Err("E_MODEL: actual learned E07 intent and language heads required".into());
    }
    decoder_path(arch, encoder, "context", true)?;
    decoder_path(arch, forward, "logits", false)?;
    Ok((contexts, tokens, vocabulary))
}

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    let assets = &request["proposal"]["architecture"]["source"]["ownedAssets"];
    match request["profile"].as_str() {
        Some("E09") => creator::source_bound(request, work, b),
        Some("E01") => image_genesis::source_bound(request, work, b),
        Some("E02") => radiometric::source_bound(request, work, b),
        Some("E03") => geometry::source_bound(request, work, b),
        Some("E06") => voice::source_bound(request, work, b),
        Some("E04") if assets.get("initialAnimation").is_some() => {
            animation::observations(request, work, b)?;
            Ok(true)
        }
        Some("E05") if assets.get("initialSound").is_some() => {
            sound::observations(request, work, b)?;
            Ok(true)
        }
        Some("E07") => Ok(selectors(request).is_ok() && studies(request,b).is_ok()),
        Some("E08") => recognition::source_bound(request, work, b),
        _ => Ok(false),
    }
}

pub(super) fn tokenizer(
    assets: &Value,
    vocabulary: u64,
    b: &mut Budget<'_>,
) -> Result<(Value, String)> {
    let merges = assets["tokenizer"]["merges"]
        .as_array()
        .filter(|rows| rows.len() as u64 + 264 <= vocabulary)
        .ok_or("E_MODEL: actual byte-complete tokenizer")?;
    let mut pieces: Vec<Vec<u8>> = (0..=255).map(|v| vec![v]).collect();
    let mut seen = BTreeSet::new();
    let mut used = 256usize;
    for pair in merges {
        let get = |i: usize| -> Result<usize> {
            pair[i]
                .as_u64()
                .and_then(|n| n.checked_sub(8))
                .filter(|n| *n < (pieces.len() as u64))
                .map(|n| n as usize)
                .ok_or_else(|| "E_MODEL: exact BPE merge".into())
        };
        let (a, d) = (get(0)?, get(1)?);
        if pair.as_array().is_none_or(|p| p.len() != 2) || !seen.insert((a, d)) {
            return Err("E_MODEL: invalid or duplicate BPE merge".into());
        }
        let count = pieces[a].len() + pieces[d].len();
        used = used
            .checked_add(count)
            .filter(|n| *n <= 65536)
            .ok_or("E_RESOURCE_EXHAUSTED: private tokenizer expansion")?;
        b.charge(count as u64 + 1, 0)?;
        pieces.push([pieces[a].as_slice(), pieces[d].as_slice()].concat());
    }
    let by_id = pieces
        .into_iter()
        .enumerate()
        .map(|(i, p)| ((i + 8).to_string(), p))
        .collect::<BTreeMap<_, _>>();
    let revision = hash(&serde_json::to_vec(
        &json!({"version":1,"kind":"literal-byte-bpe","merges":merges}),
    )?);
    Ok((
        json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"merges":merges,"pieces":by_id}),
        revision,
    ))
}

struct Emitter<'a> {
    owner: NamespaceId,
    templates: Value,
    registry: &'a Value,
    pack: &'a mut dyn FnMut(&[u8]) -> Result<()>,
    maximum: u64,
    bytes: u64,
    chunks: Vec<Value>,
    roots: BTreeSet<String>,
    records: Value,
    ops: Value,
    exports: Value,
    weights: Value,
    graphs: Value,
    parents: Value,
    bindings: Vec<Value>,
    lineage: Vec<Value>,
    primary: BTreeSet<String>,
    projection: u64,
    creator_seed: Option<String>,
    creator_operational: bool,
    recovery_blueprint: Option<String>,
}
impl Emitter<'_> {
    fn id(&self, label: &str) -> String {
        // Re-opening one retained, randomly minted UUIDv4 authority must
        // reproduce exactly its own identities, never another namespace's.
        let mut h = Sha256::new();
        h.update(b"asterion.initial-owned.semantic-id/1\0");
        h.update(self.owner.0);
        h.update(label.as_bytes());
        let hash = h.finalize();
        let mut local = [0u8; 16];
        local.copy_from_slice(&hash[..16]);
        local[6] = (local[6] & 15) | 64;
        local[8] = (local[8] & 63) | 128;
        SemanticId {
            namespace: self.owner,
            local,
        }
        .to_string()
    }
    fn chunk(&mut self, raw: &[u8], b: &mut Budget<'_>) -> Result<Value> {
        let n = raw.len() as u64;
        let end = self
            .bytes
            .checked_add(n)
            .filter(|n| *n <= self.maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: private source pack limit")?;
        if n == 0 || self.chunks.len() >= 100000 {
            return Err("E_LIMIT: actual source chunk".into());
        }
        b.charge(n * 4, 0)?;
        let digest = Digest::chunk(ChunkKind::NATIVE, raw).to_string();
        // A coalesced neutral record is still delivered to the host in
        // cancellable one-page writes. Offsets and digests cover the record.
        for page in raw.chunks(TENSOR_PAGE) {
            b.check()?;
            (self.pack)(page)?;
        }
        self.roots.insert(digest.clone());
        self.chunks
            .push(json!({"kind":6,"offset":self.bytes,"length":n,
            "expectedDigest":digest,"expectedSha256":hash(raw)}));
        self.bytes = end;
        Ok(json!({"chunk":digest,"kind":6,"bytes":n}))
    }
    fn record(
        &mut self,
        id: &str,
        table: &str,
        kind: &str,
        ty: &str,
        body: Value,
        b: &mut Budget<'_>,
    ) -> Result<()> {
        let n = value_bytes(&body, b.limits.memory_bytes, 0)?;
        self.projection = self
            .projection
            .checked_add(n + 4096)
            .filter(|n| *n <= b.limits.memory_bytes / 2)
            .ok_or("E_RESOURCE_EXHAUSTED: first-edition native records")?;
        b.charge(n / 16 + 1, 0)?;
        let mut row = json!({"id":id,"kind":kind,"type":ty});
        row["payload"] = body;
        if self.records[table]
            .as_object_mut()
            .ok_or("E_INTERNAL: semantic table")?
            .insert(id.to_owned(), row)
            .is_some()
        {
            return Err("E_CONFLICT: repeated first-edition identity".into());
        }
        Ok(())
    }
    fn object(&mut self, label: &str, ty: &str, body: Value, b: &mut Budget<'_>) -> Result<String> {
        let id = self.id(label);
        self.record(&id, "objects", "Object", ty, body, b)?;
        Ok(id)
    }
    fn dispatch(&self, kernel: &str, program: &str) -> Result<Vec<u8>> {
        let mut bytes = Vec::new();
        for i in [0, 1] {
            let hex = self.templates[kernel][i]
                .as_str()
                .ok_or("E_CAPABILITY: admitted portable kernel")?;
            if !hex.is_ascii() || hex.len() % 2 != 0 || program.len() != 73 {
                return Err("E_ENCODING: portable emitter".into());
            }
            for p in (0..hex.len()).step_by(2) {
                bytes.push(u8::from_str_radix(&hex[p..p + 2], 16)?);
            }
            if i == 0 {
                bytes.extend_from_slice(program.as_bytes());
            }
        }
        Ok(bytes)
    }
    fn tensor_chunks(
        &mut self,
        work: &Work,
        saved: &Value,
        run: usize,
        b: &mut Budget<'_>,
    ) -> Result<Vec<Value>> {
        let pages = saved["nativeSpans"].as_array().filter(|v| !v.is_empty())
            .ok_or("E_INTEGRITY: missing parameter spans")?;
        let mut chunks = Vec::new();
        if run == TENSOR_PAGE || pages.len() == 1 {
            for page in pages {
                let raw = span(work, page, b)?;
                chunks.push(self.chunk(&raw, b)?);
            }
            return Ok(chunks);
        }
        let expected = saved["bytes"].as_u64().filter(|n| *n > 0 && *n % 4 == 0)
            .ok_or("E_INTEGRITY: aligned parameter extent")?;
        let window = usize::try_from(expected.min(run as u64))?;
        // One aggregation window, one checked source page and one JNI page.
        // A smaller grant must refuse, never silently change signed layout.
        let live = (window as u64).checked_add((2 * TENSOR_PAGE + 65536) as u64)
            .ok_or("E_LIMIT: parameter run workspace")?;
        if live > b.limits.memory_bytes / 4 {
            return Err("E_RESOURCE_EXHAUSTED: bounded parameter run workspace".into());
        }
        let mut block = Vec::new();
        block.try_reserve_exact(window)?;
        let mut total = 0u64;
        let mut full = Sha256::new();
        for page in pages {
            let raw = span(work, page, b)?;
            total = total.checked_add(raw.len() as u64).filter(|n| *n <= expected)
                .ok_or("E_INTEGRITY: excess parameter data")?;
            b.charge(raw.len() as u64 * 2 + 1, 0)?;
            full.update(&raw);
            let mut input = raw.as_slice();
            while !input.is_empty() {
                let take = input.len().min(window - block.len());
                block.extend_from_slice(&input[..take]);
                input = &input[take..];
                if block.len() == window {
                    chunks.push(self.chunk(&block, b)?);
                    block.clear();
                }
            }
        }
        if total != expected || saved["sha256"] != format!("{:x}", full.finalize()) {
            return Err("E_INTEGRITY: coalesced parameter differs from signed checkpoint".into());
        }
        if !block.is_empty() {
            chunks.push(self.chunk(&block, b)?);
        }
        Ok(chunks)
    }
    fn acquired(
        &mut self,
        request: &Value,
        proof: &Value,
        work: &Work,
        only: Option<&BTreeSet<&str>>,
        b: &mut Budget<'_>,
    ) -> Result<()> {
        // Retain the actual admitted training representation independently of
        // a particular installation's private journal. Corpus samples and
        // optimizer moments are deliberately not copied into the package.
        self.recovery_blueprint=if only.is_none(){
            let model=nonempty(self.registry,"modelRevision")?.to_owned();
            let mut proposal=request["proposal"].clone();
            let tokenizer=proposal["architecture"]["source"]["ownedAssets"]["tokenizer"].clone();
            // Training originals/targets stay in their authorized evidence
            // storage. Only token identity is needed in a portable blueprint.
            proposal["architecture"]["source"]["ownedAssets"]=if tokenizer.is_null(){json!({})}else{json!({"tokenizer":tokenizer})};
            let id=self.object(&format!("learning-blueprint/{model}"),"owned:learning-blueprint",
                json!({"schema":"asterion.embedded-learning-blueprint/1","profile":request["profile"],
                    "modelRevision":model,"proposal":proposal,
                    "requestSha256":self.registry["requestSha256"],"checkpointSha256":self.registry["checkpointSha256"],
                    "signerSha256":self.registry["signerSha256"],"optimizerHistoryEmbedded":false}),b)?;
            Some(id)
        }else{None};
        let run = tensor_run(proof, b)?;
        for (wire, owned) in object(
            &request["proposal"]["architecture"]["source"],
            "parameterNames",
        )? {
            if only.is_some_and(|selected| !selected.contains(wire.as_str())) {
                continue;
            }
            let key = owned.as_str().ok_or("E_MODEL: acquired slot name")?;
            let saved = &proof["checkpoint"]["parameters"][wire]["tensor"];
            let chunks = self.tensor_chunks(work, saved, run, b)?;
            let mut d = self.registry["manifest"]["parameters"][key].clone();
            d["dtype"] = json!("<f4");
            d["chunks"] = Value::Array(chunks);
            self.weights[key] = d;
        }
        Ok(())
    }
    /// Two authenticated journals contribute at their exact individual
    /// tensor locations. No optimizer receipt is concatenated or rewritten.
    /// The full source supplies all production graph and role definitions;
    /// only the admitted waveform-flow rows may use the component donor.
    fn acquired_voice_overlay(&mut self,full:&Acquired<'_>,overlay:&VoiceOverlay<'_>,b:&mut Budget<'_>)->Result<()>{
        if full.request["profile"]!="E06"||overlay.selected.is_empty()||self.registry["manifest"]["lineage"][0]["voiceAcousticSuccessor"].is_null(){
            return Err("E_PERMISSION: exact derived full Voice candidate".into());
        }
        // The conventional single-journal blueprint cannot recover the
        // merged moments. Do not emit a false single-parent recovery grant.
        self.recovery_blueprint=None;
        let run=tensor_run(full.proof,b)?;
        for (wire,owned) in object(&full.request["proposal"]["architecture"]["source"],"parameterNames")?{
            let key=owned.as_str().ok_or("E_MODEL: full Voice owned parameter")?;
            let (proof,work)=if overlay.selected.contains(wire){(overlay.proof,overlay.work)}else{(full.proof,full.work)};
            let saved=&proof["checkpoint"]["parameters"][wire]["tensor"];
            let registered=self.registry["manifest"]["parameters"][key].clone();
            if saved["shape"]!=registered["shape"]||saved["sha256"]!=registered["sha256"]||saved["bytes"]!=registered["bytes"]{
                return Err("E_INTEGRITY: merged Voice registry tensor differs from exact journal".into())
            }
            let chunks=self.tensor_chunks(work,saved,run,b)?;
            let mut d=registered;d["dtype"]=json!("<f4");d["chunks"]=json!(chunks);
            self.weights[key]=d;
        }
        Ok(())
    }
    fn graph(&self, arch: &Value, key: &str) -> Result<Value> {
        self.fill(arch, arch["programs"][key].clone())
    }
    fn fill(&self, arch: &Value, mut graph: Value) -> Result<Value> {
        let table = graph["parameters"]
            .as_object_mut()
            .ok_or("E_MODEL: concrete learned program")?;
        for (wire, d) in table {
            let name = nonempty(&arch["source"]["parameterNames"], wire)?;
            let owned = self
                .weights
                .get(name)
                .ok_or("E_MODEL: acquired registered value")?;
            if d["shape"] != owned["shape"] {
                return Err("E_INTEGRITY: shared parameter shape mismatch".into());
            }
            *d = owned.clone();
            d["owned_name"] = json!(name);
        }
        Ok(graph)
    }
    fn mechanism(
        &mut self,
        name: &str,
        program: Value,
        kernel: &str,
        contract: Value,
        public: bool,
        b: &mut Budget<'_>,
    ) -> Result<String> {
        let _: operative::contracts::Contract = serde_json::from_value(contract.clone())?;
        let kind = match kernel {
            "native.program" => "owned:native-program",
            "signal.program" => "owned:signal-program",
            "sequence.decode" => "owned:sequence-program",
            "tensor.program" | "tensor.acquire" | "tensor.flow" | "sequence.encode"
            | "media.encode" | "media.decode" => "owned:tensor-program",
            _ => return Err("E_CAPABILITY: program kind".into()),
        };
        let id = self.id(&format!("mechanism/{name}"));
        let pid = self.id(&format!("program/{name}"));
        let wasm = self.dispatch(kernel, &pid)?;
        let body = self.chunk(&wasm, b)?;
        let mut payload = json!({"contract":contract,"entry":"run","body":body,"bodySha256":hash(&wasm),
            "abi":"asterion.native/1","imports":["length","read","allocate","write","request"],
            "program":pid,"numericalPolicy":"strict-reference-v1","mode":"deterministic",
            "origin":"asterion-developed","effects":[]});
        let mut ty = "owned:program-closure";
        if matches!(kernel, "sequence.decode" | "tensor.program" | "tensor.flow")
            || (kernel == "sequence.encode" && program["encode_only"] != true)
        {
            let model = nonempty(self.registry, "modelRevision")?;
            let mut used = json!({});
            let mut history = json!({});
            for pointer in ["", "/forward", "/encoder", "/field"] {
                let Some(graph) = program.pointer(pointer) else {
                    continue;
                };
                let Some(table) = graph["parameters"].as_object() else {
                    continue;
                };
                let mut correspondence = json!({});
                let graph_pointer = format!("/payload{pointer}");
                for (wire, d) in table {
                    let key = nonempty(d, "owned_name")?;
                    let parameter = format!("{model}/{key}");
                    let source = &self.weights[key];
                    let acquisition = &self.registry["manifest"]["parameter_acquisition"][key];
                    if !source.is_object() || !acquisition.is_object() {
                        return Err("E_MODEL: absent lineage".into());
                    }
                    used[key] = source.clone();
                    history[key] = acquisition.clone();
                    correspondence[wire] = json!(parameter);
                    if self.parents.get(&parameter).is_none() {
                        let mut parent = source.clone();
                        parent["trainable"] = json!(true);
                        parent["acquisition"] = acquisition.clone();
                        parent["originModel"] = json!(model);
                        parent["owned_name"] = json!(key);
                        self.parents[&parameter] = parent;
                    }
                    let local = wire.replace('~', "~0").replace('/', "~1");
                    self.bindings.push(json!({"table":"objects","id":pid,"pointer":format!("{graph_pointer}/parameters/{local}"),
                        "parameter":parameter,"kind":"parameter"}));
                }
                self.graphs[format!("{pid}#{graph_pointer}")] = json!({"object":pid,"pointer":graph_pointer,
                    "parameters":correspondence,"inputSignatures":graph["inputs"],"outputs":graph["outputs"],
                    "entry":graph["entry"],"ownedArchitecture":graph["owned_architecture"]});
            }
            for key in used
                .as_object()
                .filter(|v| !v.is_empty())
                .ok_or("E_MODEL: unweighted native program")?
                .keys()
            {
                let parameter = format!("{model}/{key}");
                self.bindings.push(json!({"table":"mechanisms","id":id,"pointer":format!("/payload/parameters/{key}"),
                    "parameter":parameter,"kind":"parameter"}));
                self.lineage.push(json!({"table":"mechanisms","id":id,"pointer":format!("/payload/parameterAcquisition/{key}"),
                    "parameter":parameter}));
            }
            payload["parameters"] = used;
            payload["parameterAcquisition"] = history;
            payload["acquisition"] = self.registry["manifest"]["lineage"].clone();
            payload["acquisitionState"] = json!("trained_candidate");
            payload["evidence"] = self.registry["manifest"]["evidence_roots"].clone();
            payload["nativeModelRevision"] = json!(model);
            if let Some(blueprint)=&self.recovery_blueprint{payload["learningBlueprint"]=json!(blueprint);}
            ty = "owned:learned-closure";
            self.primary.insert(name.to_owned());
        } else if kernel == "tensor.acquire" {
            payload["acquisitionGrantRequired"] = json!(true);
            payload["effects"] = json!(["candidate:parameters"]);
        }
        self.record(&pid, "objects", "Object", kind, program, b)?;
        self.record(&id, "mechanisms", "Mechanism", ty, payload, b)?;
        self.ops[name] = json!(id);
        if public {
            self.exports[name] = json!({"object":id,"contract":contract,"policy":{"scope":"private","publication":false},
                "closureRoots":[{"table":"mechanisms","id":id}]});
        }
        Ok(id)
    }
}

fn relocate(value: &mut Value, namespace: &str, catalog: &str, decoder: &str) {
    match value {
        Value::Array(values) => {
            for v in values {
                relocate(v, namespace, catalog, decoder)
            }
        }
        Value::Object(values) => {
            for v in values.values_mut() {
                relocate(v, namespace, catalog, decoder)
            }
        }
        Value::String(s) => match s.as_str() {
            "@owner" => *s = namespace.into(),
            "@catalog" => *s = catalog.into(),
            "@decoder" => *s = decoder.into(),
            _ => {}
        },
        _ => {}
    }
}

fn tensor_contract(name: &str, boundary: &Value) -> Result<Value> {
    let ports = |role: &str| -> Result<Value> {
        let mut result = json!({});
        for (port, row) in object(boundary, role)? {
            result[port] = json!({"semantic_id":row["semantic_id"],"native_type":row["native_type"],
                "schema_revision":row["schema_revision"],"shape":[],"unit":null,"frame":null,"orientation":null,
                "range":{"lower":null,"upper":null},"statuses":["actual"]});
        }
        Ok(result)
    };
    Ok(
        json!({"id":format!("asterion.e07.{name}/1"),"version":1,"owner_revision":"self",
        "inputs":ports("inputs")?,"outputs":ports("outputs")?,"effects":[],
        "preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
        "fidelity":{},"reference_checks":[],"applicability":"owned-native-writing"}),
    )
}

/// Pure lowering. The independent namespace owner, P-256 operator and
/// ordered predecessor approvals are consumed by the ordinary host writer,
/// not by this emitter. Private pack writes have no publication semantics.
pub(super) fn compile(
    request: &Value,
    proof: &Value,
    registry: &Value,
    work: &Work,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    seed: Option<&str>,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    let owner: NamespaceId = namespace.parse()?;
    if namespace == request["job"] || maximum == 0 {
        return Err("E_PERMISSION: distinct first-edition namespace".into());
    }
    // All five specialist studios already own a learned text/context and
    // typed input path. A new complete target may lower from its own verified
    // acquisition; optional general request interpretation remains a distinct
    // paired route and is not conjured by single-job lowering.
    if matches!(request["profile"].as_str(),Some("E01"|"E02"|"E03"|"E04"|"E05")){
        if seed.is_some(){return Err("E_PERMISSION: direct studio does not accept a Creator seed".into())}
        let target=Acquired{request,proof,registry,work};
        return match request["profile"].as_str(){
            Some("E01")=>image_genesis::compile(target,None,namespace,epoch,maximum,sink,b,c),
            Some("E02")=>radiometric::compile(target,None,namespace,epoch,maximum,sink,b,c),
            Some("E03")=>geometry::compile(target,None,namespace,epoch,maximum,sink,b,c),
            Some("E04")=>animation::compile(target,None,namespace,epoch,maximum,sink,b,c),
            Some("E05")=>sound::compile(target,None,namespace,epoch,maximum,sink,b,c),
            _=>unreachable!()
        };
    }
    if request["profile"]=="E06"{
        if seed.is_some(){return Err("E_PERMISSION: Voice direct lowering does not accept a Creator seed".into())}
        return voice::compile_direct(Acquired{request,proof,registry,work},namespace,epoch,maximum,sink,b,c)
    }
    if request["profile"]=="E08"{
        if seed.is_some(){return Err("E_PERMISSION: direct Identification lowering does not accept a Creator seed".into())}
        return recognition::compile_direct(Acquired{request,proof,registry,work},namespace,epoch,maximum,sink,b,c);
    }
    if request["profile"]=="E09"{
        if seed.is_some(){return Err("E_PERMISSION: direct Creator lowering does not claim the historical D23 witness".into())}
        return creator::compile_direct(Acquired{request,proof,registry,work},namespace,epoch,maximum,sink,b,c);
    }
    let (contexts, tokens, vocabulary) = selectors(request)?;
    if seed.is_some() {
        return Err("E_PERMISSION: pre-Creator evidence belongs only to E09".into());
    }
    let observed = studies(request,b)?;
    let arch = &request["proposal"]["architecture"];
    let assets = &arch["source"]["ownedAssets"];
    let (tokenizer, tokenizer_pin) = tokenizer(assets, vocabulary, b)?;
    let mut emitter = new_emitter(owner, registry, maximum, sink, b)?;
    emitter.acquired(request, proof, work, None, b)?;

    // Preserve each actual trained operation. Reused programs get one
    // stable exported identity, never an inflated count of aliases.
    let mut entries = BTreeMap::new();
    let mut by_component = BTreeMap::new();
    for stage in request["proposal"]["acquisition"]["stages"]
        .as_array()
        .ok_or("E_MODEL: stages")?
    {
        let key = nonempty(stage, "entry")?;
        let name = format!("writing/{}", nonempty(stage, "corpus")?);
        if !entries.contains_key(key) {
            let program = emitter.graph(arch, key)?;
            let contract = tensor_contract(&name, &arch["boundaries"][key])?;
            let id = emitter.mechanism(&name, program, "tensor.program", contract, true, b)?;
            entries.insert(key, id);
        }
        by_component.insert(nonempty(stage, "corpus")?, entries[key].clone());
    }
    let mut decode = request_graph(&emitter, arch, tokenizer, tokens)?;
    if writing_library_teacher::selected(request){
        decode["writingContextPolicy"]=json!("exact-masked-context-rows/1");
    }
    let mut document_program=decode.clone();
    document_program["observedAssociations"]=json!(true);
    // New explicitly frozen source proofs carry a separate unqualified
    // distributional representation. Keep historical packages byte-stable
    // and ordinary learned language paths independent if admission defers.
    let lexical_proof=&arch["source"]["libraryDerivedWriting"];
    if lexical_proof["lexicalContextStudy"]=="source-directional-context/1"{
        let remaining=(b.limits.memory_bytes/2).saturating_sub(emitter.projection);
        let study=crate::writing_lexical_foundation::retain_verified_study(lexical_proof,remaining/8,b)?;
        // This is an optional unqualified study, not a prerequisite for
        // preparing the Writer. A record that cannot fit simply stays
        // deferred; no lexical capability is falsely established.
        if value_bytes(&study,remaining/2,0).is_ok(){document_program["writingLexicalFoundation"]=study;}
        else{document_program["writingLexicalFoundation"]=json!({"schema":"asterion.writing-lexical-source-study/1","state":"deferred",
            "reason":"available signed native record workspace","canonicalWrite":false,"independentSemanticQualification":false});}
    }
    // The acquired parser has its own semantic_parser.* weights and reads
    // the actual completed literal. Keep that real graph; neither a copy
    // of the author's desired meanings nor the writing decoder is an
    // observation of what the resulting text says.
    let parser_stage=request["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: acquired Writing stages")?
        .iter().find(|stage|stage["corpus"]=="duplex-semantic-parser")
        .ok_or("E_INCOMPLETE: acquired Writing semantic parser is absent")?;
    let parser_graph=emitter.graph(arch,nonempty(parser_stage,"entry")?)?;
    exact(&parser_graph["inputs"],&["tokens","source_text"])?;
    exact(&parser_graph["outputs"],&["logits"])?;
    let source_shape=parser_graph["inputs"]["source_text"]["shape"].as_array()
        .filter(|s|s.len()==2&&s[0]==1).ok_or("E_MODEL: actual semantic source token shape")?;
    let parser_shape=parser_graph["inputs"]["tokens"]["shape"].as_array()
        .filter(|s|s.len()==2&&s[0]==1).ok_or("E_MODEL: actual semantic output token shape")?;
    let source_tokens=source_shape[1].as_u64().filter(|n|*n>0).ok_or("E_MODEL: semantic source capacity")?;
    let parser_tokens=parser_shape[1].as_u64().filter(|n|*n>0).ok_or("E_MODEL: semantic parser capacity")?;
    let mut parser_policy=decode["policy"].clone();parser_policy["max_tokens"]=json!(parser_tokens);
    parser_policy.as_object_mut().ok_or("E_MODEL: semantic parser policy")?.remove("revision");
    parser_policy["revision"]=json!(hash(&serde_json::to_vec(&parser_policy)?));
    document_program["semanticProduction"]=json!({"schema":"asterion.writing-semantic-production/1",
        "acquiredComponent":"duplex-semantic-parser","acquiredEntry":parser_stage["entry"],
        "sourceTokenCapacity":source_tokens,"sameOwnerIndependentAcceptance":false,
        "bridgeObservationPolicy":"forced-primary-source-bridges/1",
        "parser":{"version":1,"origin":"asterion-developed","policy":parser_policy,"tokenizer":decode["tokenizer"],
            "token_input":"tokens","logits_output":"logits","numerical_policy":"strict-reference-v1",
            "context_inputs":{"source_text":"literal_tokens"},"schema":{"type":"null"},"schema_input":"value_schema",
            "forward":parser_graph}});
    let mut document_contract=emitter.templates["documentContract"].clone();
    document_contract["inputs"]["visualKnowledge"]=finish::contract("e07","produce/document",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone();
    let document_id = emitter.mechanism(
        "produce/document",
        document_program,
        "sequence.decode",
        document_contract,
        true,
        b,
    )?;
    decode["schema"] = json!({"type":"null"});
    decode["schema_input"] = json!("value_schema");
    let decoder = emitter.mechanism(
        "asterion.request.decode",
        decode,
        "sequence.decode",
        emitter.templates["decoderContract"].clone(),
        false,
        b,
    )?;
    let production = emitter.object(
        "production",
        "owned:production-interface",
        json!({
        "title":"Writing","actions":{"produce":"produce/document"},
        "actionLabels":{"produce":"Write a document"},"inputSlots":[],
        "parameterControls":[{"id":"captured_context","label":"Writing brief","type":"text"}],
        "nativeStateRetained":true,"tokenCapacity":tokens,"contextCapacity":contexts,"writingControllerPolicy":"asterion.writing-source-bridge-controller/1",
        "mechanism":document_id}),
        b,
    )?;
    let catalog=emitter.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Writing"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/document":{"input_schema":{"type":"object",
                "properties":{"captured_context":{"type":"string","minLength":1,"maxLength":contexts-2}},
                "required":["captured_context"],"additionalProperties":false},"referents":[production]}}}),b)?;
    attach_resolver(&mut emitter, namespace, &catalog, &decoder, b)?;

    // Emit the same persistent learning pointers as portable_acquisition.
    // These are exact graph-to-chunk locations, not mutable parent pointers.
    if object(registry, "manifest")?["parameters"]
        .as_object()
        .map(|m| m.len())
        != emitter.parents.as_object().map(|m| m.len())
    {
        return Err(
            "E_INTEGRITY: some acquired parameters are not used in the operative closure".into(),
        );
    }
    let (learning, graph_names, parameter_names) = learning(&mut emitter, b)?;
    // Actual raw observation SHA-256 values stay in the model lineage.
    // A package manifest instead needs *native-domain chunk digests* so
    // independent readers can materialize every required evidence root.
    let mut evidence_roots = BTreeSet::new();
    let mut evidence = vec![];
    for (name, component) in STUDIES {
        let text = study_text(&observed[name],"text",b)?;
        let source = emitter.chunk(text.as_bytes(), b)?;
        evidence_roots.insert(nonempty(&source, "chunk")?.to_owned());
        let mut study = observed[name].clone();
        study["source"] = source;
        let artifact = emitter.object(
            &format!("artifact/{name}"),
            "native:representation",
            study,
            b,
        )?;
        let mechanism = by_component
            .get(component)
            .ok_or("E_INCOMPLETE: writing study mechanism")?;
        let id = emitter.object(
            &format!("study/{name}"),
            "owned:mechanism-study",
            json!({
            "title":name,"competencies":[name],"mechanism":[mechanism],
            "evidence":[observed[name]["sha256"]],"status":"construction-evidence",
            "demonstrations":[{"object":artifact,"label":if observed[name].get("libraryDerivedEvidence").is_some(){"Derived from observed Library source"}else{"Authorized original"}}]}),
            b,
        )?;
        evidence.push(id);
    }
    let evolution=emitter.object("evolution","owned:evolution-evidence",json!({
        "title":"Acquired revision","status":"trained-candidate","independentAcceptance":"pending",
        "acquisitionComponents":registry["components"],"evidence":registry["manifest"]["evidence_roots"],
        "sourceRevision":registry["modelRevision"],"improvements":[],"regressions":[],
        "boundaries":assets["initialWriting"]["declaredBoundaries"]}),b)?;
    let mut roots = emitter
        .ops
        .as_object()
        .ok_or("E_INTERNAL: learned operations")?
        .values()
        .map(|v| json!({"table":"mechanisms","id":v}))
        .collect::<Vec<_>>();
    let profile=emitter.object("asterion.profile","asterion:profile",json!({
        "content":{"executable.production":[production],"executable.mechanisms":evidence,"executable.evolution":[evolution]},
        "operations":emitter.ops,
        "data":{"domain":"E07","ownedModelState":"trained_candidate","acquisitionSteps":registry["step"],
            "ownedArchitecture":registry["manifest"]["architecture"],
            "initialOwnedAcquisition":{"profile":"E07","modelRevision":registry["modelRevision"],
                "selectorDigest":registry["selectorDigest"],"tokenizerRevision":tokenizer_pin,
                "qualityAccepted":false,"primaryOperations":emitter.primary},
            "nativeAcquisitionOperations":{"asterion.acquire.parameters":{"mechanism":learning,
                "program":emitter.id("program/asterion.acquire.parameters"),"source":"authenticated-operational-episodes",
                "graphs":graph_names,"parameters":parameter_names,"canonicalWrite":false,"independentReleaseRequired":true}}
        }}),b)?;
    roots.push(json!({"table":"objects","id":profile}));
    emitter.exports["asterion.profile"] = json!({"object":profile,"contract":emitter.templates["profileContract"],
        "policy":{"scope":"private","publication":false},"closureRoots":roots});
    let mut plan = json!({"schema":"nexus.first-file-plan/1","namespace":namespace,"profile":"E07",
        "authorityEpoch":epoch,"ownedRoots":emitter.roots,"evidenceRoots":evidence_roots,
        "dependencies":[],"discovery":{"initialOwnedRegistry":{
            "requestSha256":registry["requestSha256"],"checkpointSha256":registry["checkpointSha256"],
            "modelRevision":registry["modelRevision"],"selectorDigest":registry["selectorDigest"]}}});
    plan["records"] = emitter.records;
    plan["exports"] = emitter.exports;
    plan["chunks"] = Value::Array(emitter.chunks);
    let _ = value_bytes(&plan, b.limits.memory_bytes, 0)?;
    document(&plan, usize::try_from(b.limits.output_bytes)?, b, c)
}

fn new_emitter<'a>(
    owner: NamespaceId,
    registry: &'a Value,
    maximum: u64,
    sink: &'a mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
) -> Result<Emitter<'a>> {
    let templates = super::parse(include_bytes!("bootstrap_emitter.json"), b)?;
    Ok(Emitter {
        owner,
        templates,
        registry,
        pack: sink,
        maximum,
        bytes: 0,
        chunks: vec![],
        roots: BTreeSet::new(),
        records: json!({"objects":{},"assertions":{},"relations":{},"mechanisms":{}}),
        ops: json!({}),
        exports: json!({}),
        weights: json!({}),
        graphs: json!({}),
        parents: json!({}),
        bindings: vec![],
        lineage: vec![],
        primary: BTreeSet::new(),
        projection: 0,
        creator_seed: None,
        creator_operational: false,
        recovery_blueprint: None,
    })
}

fn request_graph(
    emitter: &Emitter<'_>,
    arch: &Value,
    tokenizer: Value,
    tokens: u64,
) -> Result<Value> {
    let mut policy = json!({"beam_width":4,"max_tokens":tokens,
        "max_grammar_states":32768,"plausibility_log_margin":4.0,"max_interpretations":4});
    policy["revision"] = json!(hash(&serde_json::to_vec(&policy)?));
    let mut decode = json!({"version":1,"origin":"asterion-developed",
        "policy":policy,"tokenizer":tokenizer,"token_input":"tokens","logits_output":"logits",
        "numerical_policy":"strict-reference-v1","context_inputs":{"native":"context_tensor","native_mask":"context_mask"},
        "context_encode":{"input":"captured_context","token_input":"tokens","output":"context",
            "native_port":"context_tensor","mask_port":"context_mask"},
        "schema":{"type":"object","properties":{"text":{"type":"string","minLength":1,"maxLength":tokens-14}},
            "required":["text"],"additionalProperties":false}});
    decode["encoder"] = emitter.graph(arch, "request-encoder")?;
    decode["forward"] = emitter.graph(arch, "request-decoder")?;
    Ok(decode)
}

fn attach_resolver(
    emitter: &mut Emitter<'_>,
    namespace: &str,
    catalog: &str,
    decoder: &str,
    b: &mut Budget<'_>,
) -> Result<()> {
    let mut resolved = emitter.templates["resolver"].take();
    relocate(&mut resolved, namespace, catalog, decoder);
    emitter.mechanism(
        "asterion.request.resolve",
        resolved,
        "native.program",
        emitter.templates["resolverContract"].clone(),
        true,
        b,
    )?;
    let root_refs = emitter.exports["asterion.request.resolve"]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: resolver closure")?;
    root_refs.extend([
        json!({"table":"objects","id":catalog}),
        json!({"table":"mechanisms","id":decoder}),
    ]);
    Ok(())
}

fn learning(
    emitter: &mut Emitter<'_>,
    b: &mut Budget<'_>,
) -> Result<(String, Vec<String>, Vec<String>)> {
    let graphs = std::mem::take(&mut emitter.graphs);
    let params = std::mem::take(&mut emitter.parents);
    let graph_names = graphs
        .as_object()
        .ok_or("E_MODEL: graph bindings")?
        .keys()
        .cloned()
        .collect::<Vec<_>>();
    let parameter_names = params
        .as_object()
        .ok_or("E_MODEL: acquired bindings")?
        .keys()
        .cloned()
        .collect::<Vec<_>>();
    let mut learn = json!({"schema":"asterion.native-acquisition/1","origin":"asterion-developed",
        "source":"authenticated-operational-episodes","stateBindings":[],"policy":emitter.templates["acquirePolicy"],
        "initialCompetence":"retained-actual-acquired-parents","releaseAuthority":"independent-evolution-gates"});
    learn["graphs"] = graphs;
    learn["parameters"] = params;
    learn["bindings"] = Value::Array(std::mem::take(&mut emitter.bindings));
    learn["lineageBindings"] = Value::Array(std::mem::take(&mut emitter.lineage));
    let learning = emitter.mechanism(
        "asterion.acquire.parameters",
        learn,
        "tensor.acquire",
        emitter.templates["acquireContract"].clone(),
        true,
        b,
    )?;
    Ok((learning, graph_names, parameter_names))
}

/// Source-only, independently signed initialization for ordinary E01/E02.
/// No E09, E07, acquired weights or caller-supplied graph is involved. The
/// actual native corpus optimizer remains the only producer of learned heads.
pub(crate) fn standalone_image_seed_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Read;
    let profile=operative::field(q,"profile")?;
    if !matches!(profile,"E01"|"E02")||q.get("records").is_some()||q.get("exports").is_some()||
        q.get("chunks").is_some()||q.get("baseFile").is_some()||q.get("expectedRevision").is_some(){
        return Err("E_PERMISSION: standalone image seed owns its actual fixed source definitions".into());
    }
    let namespace=operative::field(q,"namespace")?;
    let owner:NamespaceId=namespace.parse()?;
    let tier=match q.get("imageSeedTier"){
        None=>"historic",Some(value)=>value.as_str().ok_or("E_TYPE: actual image source tier")?
    };
    let encoded:&[u8]=match tier{
        "historic"=>include_bytes!("image_training_seeds.json.gz").as_slice(),
        "wide"=>include_bytes!("image_training_wide_seeds.json.gz").as_slice(),
        "deep"=>include_bytes!("image_training_deep_seeds.json.gz").as_slice(),
        "frontier"=>include_bytes!("image_training_frontier_seeds.json.gz").as_slice(),
        "studio"=>include_bytes!("image_training_studio_seeds.json.gz").as_slice(),
        _=>return Err("E_SCOPE: image seed tier is not an owned source definition".into())
    };
    let source_memory=b.limits.memory_bytes;
    // Keep the historic source byte boundary. Higher source-only artifact
    // construction derives its live metadata grant from actual host memory
    // and the exact temporary candidate/storage budget, not the old inline
    // one-MiB proposal boundary.
    let limit=if tier=="historic"{4u64<<20}else{
        (source_memory/16).min(q["maximumCandidateBytes"].as_u64().ok_or("E_PERMISSION: actual fresh image source storage grant")?)
    };
    if limit==0||source_memory<limit*16{return Err("E_RESOURCE_EXHAUSTED: image source definition workspace".into());}
    let mut raw=Vec::new();
    flate2::read::GzDecoder::new(encoded).take(limit+1).read_to_end(&mut raw)?;
    if raw.len()as u64>limit{return Err("E_LIMIT: bundled image source definition".into());}
    let mut definitions=super::parse(&raw,b)?;
    let mut definition=definitions[profile].take();
    // Only the selected profile stays live. The unused sibling definition
    // and compressed source buffer are no longer resident during emission.
    let selected_bytes=value_bytes(&definition,source_memory,0)?;drop(definitions);drop(raw);
    b.limits.memory_bytes=source_memory.checked_sub(selected_bytes).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: selected image source workspace")?;
    if definition["profile"]!=profile{return Err("E_INTEGRITY: bundled image source profile".into());}
    if tier!="historic"{
        crate::owned_artwork_corpus::growth::validate_fresh_seed(&definition,tier,q["maximumCandidateBytes"].as_u64().unwrap_or(0),source_memory,b.limits.work,b)?;
    }
    relocate(&mut definition,namespace,"","");
    let mut packed=Vec::<u8>::new();
    let mut sink=|bytes:&[u8]|->Result<()>{packed.extend_from_slice(bytes);Ok(())};
    let registry=json!({});
    let mut em=new_emitter(owner,&registry,limit,&mut sink,b)?;
    let programs=definition["programs"].as_array().ok_or("E_INTEGRITY: bundled source operations")?;
    let mut enrollment=None;
    for row in programs{
        let name=nonempty(row,"operation")?;
        let kernel=nonempty(row,"kernel")?;
        if !matches!(kernel,"native.program"|"tensor.acquire"){return Err("E_INTEGRITY: source-only image operation".into());}
        let id=em.mechanism(name,row["program"].clone(),kernel,row["contract"].clone(),true,b)?;
        if kernel=="tensor.acquire"{
            let program=em.records["mechanisms"][&id]["payload"]["program"].clone();
            enrollment=Some(json!({"mechanism":id,"program":program,"source":"owned-architecture-corpus",
                "derivatives":[profile],"canonicalWrite":false,"independentReleaseRequired":true}));
        }
    }
    let architecture=nonempty(&definition,"architecture")?;
    let construction=nonempty(&definition,"construction")?;
    let prep=nonempty(&definition,"preparation")?;
    let metadata=nonempty(&definition,"metadata")?;
    let mut marker=json!({"schema":"asterion.standalone-image-training-source/1","profile":profile});
    if tier!="historic"{marker["tier"]=json!(tier);marker["sourceCapacity"]=definition["capacity"].clone();}
    let production=em.object("image-training","owned:production-interface",
        json!({"title":"Image training","status":"untrained-source","actions":{"train":{"operation":"asterion.acquire.architecture","mode":"deterministic"}},
            "actionLabels":{"train":"Train"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":true}),b)?;
    let study=em.object("topology-study","owned:mechanism-study",
        json!({"title":"Native trainable image topology","status":"source-constructed","mechanism":[em.ops[architecture]],"competencies":["image-acquisition"]}),b)?;
    let evolution=em.object("image-evolution","owned:evolution-evidence",
        json!({"title":"First training source","status":"untrained-source","independentAcceptance":"required"}),b)?;
    let root=em.object("asterion.profile","asterion:profile",json!({
        "content":{"executable.production":[production],"executable.mechanisms":[study],"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":profile,"ownedModelState":"untrained-source","standaloneImageSeed":marker,
            "architectureProviderOperations":{(profile):[architecture]},"portableProviderOperations":{(profile):[construction]},
            "artworkCorpusTrainingProfiles":{(architecture):{"sourceExtent":definition["sourceExtent"],"preparations":{"artwork-texture":prep},"metadataPreparation":metadata,"imageProfile":definition["imageProfile"],"acquisitionPerformed":false}},
            "nativePreparationOperations":{(prep):{"mechanism":em.ops[prep],"modality":"image","canonicalWrite":false,"artworkVisitSchedule":"per-corpus-epoch"},
                (metadata):{"mechanism":em.ops[metadata],"modality":"native-record","canonicalWrite":false}},
            "nativeAcquisitionOperations":{"asterion.acquire.architecture":enrollment.ok_or("E_INTEGRITY: image acquisition enrollment")?},
            "fullProductionClosurePendingIndependentAcquisition":true}
    }),b)?;
    let mut closure=vec![json!({"table":"objects","id":root})];
    for id in em.ops.as_object().ok_or("E_INTEGRITY: image source operation table")?.values(){closure.push(json!({"table":"mechanisms","id":id}));}
    em.exports["asterion.profile"]=json!({"object":root,"contract":definition["profileContract"],"policy":{"scope":"private","publication":false},"closureRoots":closure});
    let chunks=std::mem::take(&mut em.chunks);
    let records=std::mem::take(&mut em.records);let exports=std::mem::take(&mut em.exports);let roots=std::mem::take(&mut em.roots);
    drop(em);drop(sink);
    let mut inline=Vec::new();
    for row in chunks{
        let first=row["offset"].as_u64().ok_or("E_INTEGRITY: seed source offset")?as usize;
        let length=row["length"].as_u64().ok_or("E_INTEGRITY: seed source length")?as usize;
        let bytes=packed.get(first..first.checked_add(length).ok_or("E_LIMIT: seed source span")?).ok_or("E_INTEGRITY: seed source span")?;
        inline.push(json!({"kind":6,"bytes":bytes,"expectedDigest":row["expectedDigest"],"expectedSha256":row["expectedSha256"]}));
    }
    let mut result=q.clone();
    result.as_object_mut().ok_or("E_TYPE: source seed request")?.remove("standaloneImageTrainingSeed");
    result.as_object_mut().ok_or("E_TYPE: source seed request")?.remove("imageSeedTier");
    result["records"]=records;result["exports"]=exports;result["chunks"]=json!(inline);result["ownedRoots"]=json!(roots);
    result["evidenceRoots"]=json!([]);result["dependencies"]=json!([]);result["discovery"]=json!({"standaloneImageSeed":marker});
    // Replace dead source/emitter reservations by the actual retained plan.
    drop(definition);drop(packed);
    let live=value_bytes(&result,source_memory,0).map_err(|e|format!("{profile} live signed source plan: {e}"))?;
    b.limits.memory_bytes=source_memory.checked_sub(live).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: retained image construction plan")?;
    b.check()?;
    Ok(result)
}

/// Sign the independent, complete E03 source topology and actual original
/// preparation mechanisms. This is intentionally not an acquired producer.
/// Only source definitions baked from Asterion's native graph algebra enter
/// this path. No E09, external model, weights or caller-supplied graph.
/// A wider structural enrollment offer is not an allocation. Fresh hosted
/// source editions keep the actual base declaration separate; ordinary
/// training independently admits a real resource-sized topology.
fn progressive_corpus_offer(q:&Value,definition:&Value)->Result<Option<Value>>{
    let Some(mode)=q.get("progressiveCorpusEnrollment")else{return Ok(None)};
    if mode!="asterion.progressive-corpus-enrollment/1"{return Err("E_TYPE: exact progressive corpus enrollment mode".into());}
    let rows=definition["programs"].as_array().ok_or("E_MODEL: actual corpus source programs")?;
    let enrollments=rows.iter().filter(|row|row["kernel"]=="tensor.acquire").collect::<Vec<_>>();
    let row=enrollments.first().filter(|_|enrollments.len()==1).ok_or("E_MODEL: unique actual corpus acquisition program")?;
    let limits=&row["program"]["architectureLimits"];
    let fields=["maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"];
    if limits.as_object().is_none_or(|m|m.len()!=fields.len())||fields.iter().any(|key|limits[*key].as_u64().is_none_or(|n|n==0||n>((1u64<<53)-1))){
        return Err("E_MODEL: complete exact base corpus topology offer".into());
    }
    Ok(Some(limits.clone()))
}
fn widen_progressive_corpus_program(program:&mut Value,base:Option<&Value>)->Result<()>{
    if let Some(base)=base{
        if &program["architectureLimits"]!=base{return Err("E_INTEGRITY: exact corpus base topology offer changed".into());}
        for field in ["maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"]{
            program["architectureLimits"][field]=json!((1u64<<53)-1);
        }
    }
    Ok(())
}

pub(crate) fn standalone_geometry_seed_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Read;
    if q["profile"]!="E03"||q["standaloneGeometryTrainingSeed"]!=true||q["standaloneImageTrainingSeed"]==true||
        ["records","exports","chunks","baseFile","expectedRevision"].iter().any(|k|q.get(*k).is_some()){
        return Err("E_PERMISSION: standalone geometry source owns its actual graph definitions".into());
    }
    let namespace=operative::field(q,"namespace")?;let owner:NamespaceId=namespace.parse()?;
    // Distinct direct source tiers, never replacements for an acquired parent.
    // The existing source remains the default for older explicit requests.
    let tier=match q.get("spatialSourceTier"){None=> "legacy",Some(v)=>v.as_str().ok_or("E_TYPE: E03 direct source tier")?};
    let (bundle,limit):(Option<&[u8]>,u64)=match tier{
        "legacy"=>(Some(include_bytes!("geometry_training_seed.json.gz").as_slice()),8u64<<20),
        "professional"=>(Some(include_bytes!("geometry_training_seed_professional.json.gz").as_slice()),16u64<<20),
        "large"=>(Some(include_bytes!("geometry_training_seed_large.json.gz").as_slice()),32u64<<20),
        "professional-reference-v1"|"professional-rig-reference-v2"|"professional-pbr-rig-reference-v3"|"professional-unmapped-pbr-rig-v4"|"professional-morph-surface-v5"|"professional-assembly-surface-v6"|"professional-source-brief-v7"|"professional-hierarchy-v8"|"professional-articulated-hierarchy-v9"|"professional-reference-articulation-v10"=>(None,20u64<<20),
        "large-reference-v1"|"large-rig-reference-v2"|"large-pbr-rig-reference-v3"|"large-unmapped-pbr-rig-v4"|"large-morph-surface-v5"|"large-assembly-surface-v6"|"large-source-brief-v7"|"large-hierarchy-v8"|"large-articulated-hierarchy-v9"|"large-reference-articulation-v10"=>(None,32u64<<20),
        "studio-reference-v1"|"studio-rig-reference-v2"|"studio-pbr-rig-reference-v3"|"studio-unmapped-pbr-rig-v4"|"studio-morph-surface-v5"|"studio-assembly-surface-v6"|"studio-source-brief-v7"|"studio-hierarchy-v8"|"studio-articulated-hierarchy-v9"|"studio-reference-articulation-v10"=>(None,48u64<<20),
        _=>return Err("E_TYPE: unknown direct E03 source tier".into())
    };
    let source_memory=b.limits.memory_bytes;
    if source_memory<limit*16{return Err("E_RESOURCE_EXHAUSTED: full geometry definition workspace".into());}
    let raw=if let Some(bundle)=bundle{
        let mut raw=Vec::new();
        flate2::read::GzDecoder::new(bundle).take(limit+1).read_to_end(&mut raw)?;
        if raw.len()as u64>limit{return Err("E_LIMIT: bundled geometry source definition".into());}
        raw
    }else{
        let base=match tier{"professional-rig-reference-v2"|"professional-pbr-rig-reference-v3"|"professional-unmapped-pbr-rig-v4"|"professional-morph-surface-v5"|"professional-assembly-surface-v6"|"professional-source-brief-v7"|"professional-hierarchy-v8"|"professional-articulated-hierarchy-v9"|"professional-reference-articulation-v10"=>"professional-reference-v1", "large-rig-reference-v2"|"large-pbr-rig-reference-v3"|"large-unmapped-pbr-rig-v4"|"large-morph-surface-v5"|"large-assembly-surface-v6"|"large-source-brief-v7"|"large-hierarchy-v8"|"large-articulated-hierarchy-v9"|"large-reference-articulation-v10"=>"large-reference-v1","studio-rig-reference-v2"|"studio-pbr-rig-reference-v3"|"studio-unmapped-pbr-rig-v4"|"studio-morph-surface-v5"|"studio-assembly-surface-v6"|"studio-source-brief-v7"|"studio-hierarchy-v8"|"studio-articulated-hierarchy-v9"|"studio-reference-articulation-v10"=>"studio-reference-v1",other=>other};
        geometry_seed_bundle::load(base,limit,b)?
    };
    let mut definition=super::parse(&raw,b)?;
    if tier.ends_with("-rig-reference-v2"){geometry_rig_seed::derive(&mut definition,tier,b)?;}
    if tier.ends_with("-pbr-rig-reference-v3"){
        let base=if tier.starts_with("professional-"){"professional-rig-reference-v2"}else if tier.starts_with("studio-"){"studio-rig-reference-v2"}else{"large-rig-reference-v2"};
        geometry_rig_seed::derive(&mut definition,base,b)?;
        geometry_pbr_seed::derive(&mut definition,tier,b)?;
    }
    if tier.ends_with("-unmapped-pbr-rig-v4"){
        let (rig,pbr)=if tier.starts_with("professional-"){("professional-rig-reference-v2","professional-pbr-rig-reference-v3")}
            else if tier.starts_with("studio-"){("studio-rig-reference-v2","studio-pbr-rig-reference-v3")}
            else{("large-rig-reference-v2","large-pbr-rig-reference-v3")};
        geometry_rig_seed::derive(&mut definition,rig,b)?;
        geometry_pbr_seed::derive(&mut definition,pbr,b)?;
        geometry_unmapped_seed::derive(&mut definition,tier,b)?;
    }
    if tier.ends_with("-morph-surface-v5"){
        let (rig,pbr,v4)=if tier.starts_with("professional-"){("professional-rig-reference-v2","professional-pbr-rig-reference-v3","professional-unmapped-pbr-rig-v4")}
            else if tier.starts_with("studio-"){("studio-rig-reference-v2","studio-pbr-rig-reference-v3","studio-unmapped-pbr-rig-v4")}
            else{("large-rig-reference-v2","large-pbr-rig-reference-v3","large-unmapped-pbr-rig-v4")};
        geometry_rig_seed::derive(&mut definition,rig,b)?;
        geometry_pbr_seed::derive(&mut definition,pbr,b)?;
        geometry_unmapped_seed::derive(&mut definition,v4,b)?;
        geometry_morph_seed::derive(&mut definition,tier,b)?;
    }
    if tier.ends_with("-assembly-surface-v6")||tier.ends_with("-source-brief-v7")||tier.ends_with("-hierarchy-v8")||tier.ends_with("-articulated-hierarchy-v9")||tier.ends_with("-reference-articulation-v10"){
        let (rig,pbr,v4,v5)=if tier.starts_with("professional-"){("professional-rig-reference-v2","professional-pbr-rig-reference-v3","professional-unmapped-pbr-rig-v4","professional-morph-surface-v5")}
            else if tier.starts_with("studio-"){("studio-rig-reference-v2","studio-pbr-rig-reference-v3","studio-unmapped-pbr-rig-v4","studio-morph-surface-v5")}
            else{("large-rig-reference-v2","large-pbr-rig-reference-v3","large-unmapped-pbr-rig-v4","large-morph-surface-v5")};
        geometry_rig_seed::derive(&mut definition,rig,b)?;
        geometry_pbr_seed::derive(&mut definition,pbr,b)?;
        geometry_unmapped_seed::derive(&mut definition,v4,b)?;
        geometry_morph_seed::derive(&mut definition,v5,b)?;
        let assembly=if tier.ends_with("-source-brief-v7")||tier.ends_with("-hierarchy-v8")||tier.ends_with("-articulated-hierarchy-v9")||tier.ends_with("-reference-articulation-v10"){
            if tier.starts_with("professional-"){"professional-assembly-surface-v6"}else if tier.starts_with("studio-"){"studio-assembly-surface-v6"}else{"large-assembly-surface-v6"}
        }else{tier};
        geometry_assembly_seed::derive(&mut definition,assembly,b)?;
        if tier.ends_with("-source-brief-v7")||tier.ends_with("-hierarchy-v8")||tier.ends_with("-articulated-hierarchy-v9")||tier.ends_with("-reference-articulation-v10"){
            let brief=if tier.ends_with("-hierarchy-v8")||tier.ends_with("-articulated-hierarchy-v9")||tier.ends_with("-reference-articulation-v10"){if tier.starts_with("professional-"){"professional-source-brief-v7"}else if tier.starts_with("studio-"){"studio-source-brief-v7"}else{"large-source-brief-v7"}}else{tier};
            geometry_brief_seed::derive(&mut definition,brief,b)?;
            if tier.ends_with("-hierarchy-v8"){geometry_hierarchy_seed::derive(&mut definition,tier,b)?;}
            if let Some(base)=tier.strip_suffix("-articulated-hierarchy-v9").or_else(||tier.strip_suffix("-reference-articulation-v10")){
                geometry_hierarchy_seed::derive(&mut definition,&format!("{base}-hierarchy-v8"),b)?;
                let articulated=format!("{base}-articulated-hierarchy-v9");
                geometry_hierarchy_seed::derive_articulated(&mut definition,&articulated,b)?;
                if tier.ends_with("-reference-articulation-v10"){geometry_hierarchy_seed::derive_articulated_reference(&mut definition,tier,b)?;}
            }
        }
    }
    if definition["profile"]!="E03"{return Err("E_INTEGRITY: bundled geometry source profile".into());}
    let source_tier=definition.get("sourceTier").cloned();
    if tier=="legacy"&&source_tier.is_some()||tier!="legacy"&&source_tier.as_ref().is_none_or(|m|
            m["id"]!=tier||m["state"]!="unacquired-native-source"||m["learnedQualityEstablished"]!=false||
            m["declaredTrainableParameters"].as_u64().is_none_or(|n|n==0)){
        return Err("E_INTEGRITY: bundled direct source tier".into());
    }
    if let Some(tier)=source_tier.as_ref(){
        let n=tier["declaredTrainableParameters"].as_u64().ok_or("E_INTEGRITY: source parameters")?;
        let bank=n.checked_mul(20).ok_or("E_LIMIT: native f32 master and two f64 Adam slots")?;
        let physical=bank.checked_mul(2).ok_or("E_LIMIT: retained plus rollback banks")?;
        if tier["parameterBytesIncludingDenseAdamMasterAndMomentsIfFullyResident"]!=bank||
            tier["physicalBytesForFullRetainedAndRollbackBanks"]!=physical{
            return Err("E_INTEGRITY: direct source numerical bank extent".into());
        }
        if q["maximumCandidateBytes"].as_u64().is_none_or(|grant|grant<physical){
            return Err("E_RESOURCE_EXHAUSTED: direct source needs physical master, Adam and rollback storage".into());
        }
    }
    let progressive_base=progressive_corpus_offer(q,&definition)?;
    relocate(&mut definition,namespace,"","");
    let mut packed=Vec::<u8>::new();
    let mut sink=|bytes:&[u8]|->Result<()>{packed.extend_from_slice(bytes);Ok(())};
    let registry=json!({});let mut em=new_emitter(owner,&registry,limit,&mut sink,b)?;
    em.templates["media.decode"]=definition["decoderDispatch"].clone();
    let decoder=nonempty(&definition,"decoder")?;
    let architecture=nonempty(&definition,"architecture")?;let construction=nonempty(&definition,"construction")?;let prep=nonempty(&definition,"preparation")?;
    let metadata=nonempty(&definition,"metadata")?;
    fn bind_geometry_decoder(value:&mut Value,id:&str)->Result<()>{
        match value{Value::Array(rows)=>{for row in rows{bind_geometry_decoder(row,id)?;}},
            Value::Object(rows)=>{for row in rows.values_mut(){bind_geometry_decoder(row,id)?;}},
            Value::String(s) if s=="@geometry-decoder"=>{if id.is_empty(){return Err("E_INTEGRITY: source geometry decoder is not enrolled".into());}*s=id.into();},_=>{}}
        Ok(())
    }
    let mut enrolled_decoder=String::new();let mut enrollment=None;
    for row in definition["programs"].as_array().ok_or("E_INTEGRITY: bundled geometry source operations")?{
        let name=nonempty(row,"operation")?;let kernel=nonempty(row,"kernel")?;
        if !matches!(kernel,"native.program"|"tensor.acquire"|"media.decode"){return Err("E_INTEGRITY: source-only geometry operation".into());}
        let mut program=row["program"].clone();bind_geometry_decoder(&mut program,&enrolled_decoder)?;
        if kernel=="tensor.acquire"{widen_progressive_corpus_program(&mut program,progressive_base.as_ref())?;}
        let id=em.mechanism(name,program,kernel,row["contract"].clone(),true,b)?;
        if name==decoder{enrolled_decoder=id.clone();}
        if name==prep{
            em.exports[name]["closureRoots"].as_array_mut().ok_or("E_INTEGRITY: geometry source closure")?
                .push(json!({"table":"mechanisms","id":enrolled_decoder}));
        }
        if kernel=="tensor.acquire"{
            let program=em.records["mechanisms"][&id]["payload"]["program"].clone();
            enrollment=Some(json!({"mechanism":id,"program":program,"source":"owned-architecture-corpus",
                "derivatives":["E03"],"canonicalWrite":false,"independentReleaseRequired":true}));
        }
    }
    let mut marker=json!({"schema":"asterion.standalone-geometry-training-source/1","profile":"E03"});
    if progressive_base.is_some(){marker["progressiveEnrollment"]=json!("asterion.progressive-corpus-enrollment/1");}
    if let Some(tier)=source_tier{marker["sourceTier"]=tier;}
    let production=em.object("geometry-training","owned:production-interface",json!({
        "title":"Geometry training","status":"untrained-source",
        "actions":{"train":{"operation":"asterion.acquire.architecture","mode":"deterministic"}},
        "actionLabels":{"train":"Train"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":true}),b)?;
    let study=em.object("topology-study","owned:mechanism-study",json!({"title":"Full native trainable geometry topology",
        "status":"source-constructed","mechanism":[em.ops[architecture]],"competencies":["geometry-acquisition"]}),b)?;
    let evolution=em.object("geometry-evolution","owned:evolution-evidence",json!({"title":"First geometry training source",
        "status":"untrained-source","independentAcceptance":"required"}),b)?;
    let policies=&definition["geometryCorpusPreparations"];
    let mut profile_data=json!({
        "content":{"executable.production":[production],"executable.mechanisms":[study],"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":"E03","ownedModelState":"untrained-source","standaloneGeometrySeed":marker,
            "architectureProviderOperations":{"E03":[architecture]},"portableProviderOperations":{"E03":[construction]},
            "geometryCorpusTrainingProfiles":{(architecture):{"preparation":prep,"metadataPreparation":metadata,"construction":construction,
                "geometryProfile":definition["geometryProfile"],"profileContract":definition["profileContract"],"rolePreparations":definition["geometryRolePreparations"],"geometryEventPolicy":policies["events"],
                "geometryViewPolicy":policies["views"],"geometrySurfacePolicy":policies["surface"],"geometryTexturePolicy":policies["texture"],"acquisitionPerformed":false}},
            "nativePreparationOperations":{(prep):{"mechanism":em.ops[prep],"modality":"geometry","canonicalWrite":false,
                "geometryEventPolicy":policies["events"],"geometryViewPolicy":policies["views"],"geometrySurfacePolicy":policies["surface"],"geometryTexturePolicy":policies["texture"],
                "geometryVisitSchedule":"per-corpus-epoch"},(metadata):{"mechanism":em.ops[metadata],"modality":"native-record","canonicalWrite":false}},
            "nativeAcquisitionOperations":{"asterion.acquire.architecture":enrollment.ok_or("E_INTEGRITY: geometry acquisition enrollment")?},
            "fullProductionClosurePendingIndependentAcquisition":true}
    });
    if let Some(base)=progressive_base{profile_data["data"]["geometryCorpusTrainingProfiles"][architecture]["baseArchitectureLimits"]=base;}
    let root=em.object("asterion.profile","asterion:profile",profile_data,b)?;
    let mut closure=vec![json!({"table":"objects","id":root})];
    for id in em.ops.as_object().ok_or("E_INTEGRITY: geometry source operation table")?.values(){closure.push(json!({"table":"mechanisms","id":id}));}
    em.exports["asterion.profile"]=json!({"object":root,"contract":definition["profileContract"],"policy":{"scope":"private","publication":false},"closureRoots":closure});
    let chunks=std::mem::take(&mut em.chunks);let records=std::mem::take(&mut em.records);
    let exports=std::mem::take(&mut em.exports);let roots=std::mem::take(&mut em.roots);
    drop(em);drop(sink);
    let mut inline=Vec::new();
    for row in chunks{
        let first=row["offset"].as_u64().ok_or("E_INTEGRITY: seed offset")?as usize;
        let length=row["length"].as_u64().ok_or("E_INTEGRITY: seed length")?as usize;
        let bytes=packed.get(first..first.checked_add(length).ok_or("E_LIMIT: seed span")?).ok_or("E_INTEGRITY: seed span")?;
        inline.push(json!({"kind":6,"bytes":bytes,"expectedDigest":row["expectedDigest"],"expectedSha256":row["expectedSha256"]}));
    }
    let mut result=q.clone();result.as_object_mut().ok_or("E_TYPE: geometry seed")?.remove("standaloneGeometryTrainingSeed");
    result.as_object_mut().ok_or("E_TYPE: source tier request")?.remove("spatialSourceTier");
    result.as_object_mut().unwrap().remove("progressiveCorpusEnrollment");
    result["records"]=records;result["exports"]=exports;result["chunks"]=json!(inline);result["ownedRoots"]=json!(roots);
    result["evidenceRoots"]=json!([]);result["dependencies"]=json!([]);result["discovery"]=json!({"standaloneGeometrySeed":marker});
    // The parsed definition and emitter templates have been replaced by the
    // actual construction record table. Release their dead reservations and
    // charge the live plan exactly once before the downstream signed writer.
    drop(definition);drop(raw);drop(packed);
    let live=value_bytes(&result,source_memory,0).map_err(|e|format!("E03 live signed source plan: {e}"))?;
    b.limits.memory_bytes=source_memory.checked_sub(live).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: retained Geometry construction plan")?;
    b.check()?;
    Ok(result)
}

pub(crate) fn standalone_animation_seed_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Read;
    if q["profile"]!="E04"||q["standaloneAnimationTrainingSeed"]!=true||q["standaloneImageTrainingSeed"]==true||q["standaloneGeometryTrainingSeed"]==true||
        ["records","exports","chunks","baseFile","expectedRevision"].iter().any(|k|q.get(*k).is_some()){
        return Err("E_PERMISSION: standalone animation source owns its actual graph definitions".into());
    }
    let namespace=operative::field(q,"namespace")?;let owner:NamespaceId=namespace.parse()?;
    // Distinct direct source tiers, never replacements for an acquired parent.
    // The existing source remains the default for older explicit requests.
    let tier=match q.get("spatialSourceTier"){None=> "legacy",Some(v)=>v.as_str().ok_or("E_TYPE: E04 direct source tier")?};
    let (bundle,limit):(&[u8],u64)=match tier{
        "legacy"=>(include_bytes!("animation_training_seed.json.gz").as_slice(),8u64<<20),
        "professional"|"professional-appearance-memory-v1"|"professional-spatial-rotation-v2"|"professional-spatial-travel-v3"=>(include_bytes!("animation_training_seed_professional.json.gz").as_slice(),8u64<<20),
        "large"|"large-appearance-memory-v1"|"large-spatial-rotation-v2"|"large-spatial-travel-v3"=>(include_bytes!("animation_training_seed_large.json.gz").as_slice(),8u64<<20),
        "studio"|"studio-appearance-memory-v1"|"studio-spatial-rotation-v2"|"studio-spatial-travel-v3"=>(include_bytes!("animation_training_seed_studio.json.gz").as_slice(),8u64<<20),
        _=>return Err("E_TYPE: unknown direct E04 source tier".into())
    };
    let source_memory=b.limits.memory_bytes;
    if source_memory<limit*16{return Err("E_RESOURCE_EXHAUSTED: full animation definition workspace".into());}
    let mut raw=Vec::new();
    flate2::read::GzDecoder::new(bundle).take(limit+1).read_to_end(&mut raw)?;
    if raw.len()as u64>limit{return Err("E_LIMIT: bundled animation source definition".into());}
    let mut definition=super::parse(&raw,b)?;
    if tier.ends_with("-appearance-memory-v1"){animation::derive_appearance_memory_seed(&mut definition,tier,b)?;}
    if let Some(base)=tier.strip_suffix(crate::owned_spatial_rotation::SUFFIX){
        animation::derive_appearance_memory_seed(&mut definition,&format!("{base}-appearance-memory-v1"),b)?;
        animation::spatial_seed::derive(&mut definition,tier,b)?;
    }
    if let Some(base)=tier.strip_suffix(crate::owned_spatial_translation::SUFFIX){
        animation::derive_appearance_memory_seed(&mut definition,&format!("{base}-appearance-memory-v1"),b)?;
        animation::spatial_seed::derive(&mut definition,&format!("{base}{}",crate::owned_spatial_rotation::SUFFIX),b)?;
        animation::spatial_seed::derive_translation(&mut definition,tier,b)?;
    }
    if definition["profile"]!="E04"{return Err("E_INTEGRITY: bundled animation source profile".into());}
    let source_tier=definition.get("sourceTier").cloned();
    if tier=="legacy"&&source_tier.is_some()||tier!="legacy"&&source_tier.as_ref().is_none_or(|m|
            m["id"]!=tier||m["state"]!="unacquired-native-source"||m["learnedQualityEstablished"]!=false||
            m["declaredTrainableParameters"].as_u64().is_none_or(|n|n==0)){
        return Err("E_INTEGRITY: bundled direct source tier".into());
    }
    if let Some(tier)=source_tier.as_ref(){
        let n=tier["declaredTrainableParameters"].as_u64().ok_or("E_INTEGRITY: source parameters")?;
        let bank=n.checked_mul(20).ok_or("E_LIMIT: native f32 master and two f64 Adam slots")?;
        let physical=bank.checked_mul(2).ok_or("E_LIMIT: retained plus rollback banks")?;
        if tier["parameterBytesIncludingDenseAdamMasterAndMomentsIfFullyResident"]!=bank||
            tier["physicalBytesForFullRetainedAndRollbackBanks"]!=physical{
            return Err("E_INTEGRITY: direct source numerical bank extent".into());
        }
        if q["maximumCandidateBytes"].as_u64().is_none_or(|grant|grant<physical){
            return Err("E_RESOURCE_EXHAUSTED: direct source needs physical master, Adam and rollback storage".into());
        }
    }
    let progressive_base=progressive_corpus_offer(q,&definition)?;
    relocate(&mut definition,namespace,"","");
    let mut packed=Vec::<u8>::new();
    let mut sink=|bytes:&[u8]|->Result<()>{packed.extend_from_slice(bytes);Ok(())};
    let registry=json!({});let mut em=new_emitter(owner,&registry,limit,&mut sink,b)?;
    em.templates["media.decode"]=definition["decoderDispatch"].clone();
    let decoder=nonempty(&definition,"decoder")?;
    let architecture=nonempty(&definition,"architecture")?;let construction=nonempty(&definition,"construction")?;let prep=nonempty(&definition,"preparation")?;
    let metadata=nonempty(&definition,"metadata")?;
    fn bind_animation_decoder(value:&mut Value,id:&str)->Result<()>{
        match value{Value::Array(rows)=>{for row in rows{bind_animation_decoder(row,id)?;}},
            Value::Object(rows)=>{for row in rows.values_mut(){bind_animation_decoder(row,id)?;}},
            Value::String(s) if s=="@animation-decoder"=>{if id.is_empty(){return Err("E_INTEGRITY: source animation decoder is not enrolled".into());}*s=id.into();},_=>{}}
        Ok(())
    }
    let mut enrolled_decoder=String::new();let mut enrollment=None;
    for row in definition["programs"].as_array().ok_or("E_INTEGRITY: bundled animation source operations")?{
        let name=nonempty(row,"operation")?;let kernel=nonempty(row,"kernel")?;
        if !matches!(kernel,"native.program"|"tensor.acquire"|"media.decode"){return Err("E_INTEGRITY: source-only animation operation".into());}
        let mut program=row["program"].clone();bind_animation_decoder(&mut program,&enrolled_decoder)?;
        if kernel=="tensor.acquire"{widen_progressive_corpus_program(&mut program,progressive_base.as_ref())?;}
        let id=em.mechanism(name,program,kernel,row["contract"].clone(),true,b)?;
        if name==decoder{enrolled_decoder=id.clone();}
        if name==prep{
            em.exports[name]["closureRoots"].as_array_mut().ok_or("E_INTEGRITY: animation source closure")?
                .push(json!({"table":"mechanisms","id":enrolled_decoder}));
        }
        if kernel=="tensor.acquire"{
            let program=em.records["mechanisms"][&id]["payload"]["program"].clone();
            enrollment=Some(json!({"mechanism":id,"program":program,"source":"owned-architecture-corpus",
                "derivatives":["E04"],"canonicalWrite":false,"independentReleaseRequired":true}));
        }
    }
    let mut marker=json!({"schema":"asterion.standalone-animation-training-source/1","profile":"E04"});
    if progressive_base.is_some(){marker["progressiveEnrollment"]=json!("asterion.progressive-corpus-enrollment/1");}
    if let Some(tier)=source_tier{marker["sourceTier"]=tier;}
    let production=em.object("animation-training","owned:production-interface",json!({
        "title":"Animation training","status":"untrained-source",
        "actions":{"train":{"operation":"asterion.acquire.architecture","mode":"deterministic"}},
        "actionLabels":{"train":"Train"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":true}),b)?;
    let study=em.object("topology-study","owned:mechanism-study",json!({"title":"Full native trainable animation topology",
        "status":"source-constructed","mechanism":[em.ops[architecture]],"competencies":["animation-acquisition"]}),b)?;
    let evolution=em.object("animation-evolution","owned:evolution-evidence",json!({"title":"First animation training source",
        "status":"untrained-source","independentAcceptance":"required"}),b)?;
    let mut profile_data=json!({
        "content":{"executable.production":[production],"executable.mechanisms":[study],"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":"E04","ownedModelState":"untrained-source","standaloneAnimationSeed":marker,
            "architectureProviderOperations":{"E04":[architecture]},"portableProviderOperations":{"E04":[construction]},
            "animationCorpusTrainingProfiles":{(architecture):{"preparation":prep,"metadataPreparation":metadata,"construction":construction,
                "animationProfile":definition["animationProfile"],"animationSourcePolicy":definition["animationSourcePolicy"],"profileContract":definition["profileContract"],"acquisitionPerformed":false}},
            "nativePreparationOperations":{(prep):{"mechanism":em.ops[prep],"modality":"video","canonicalWrite":false,
                "animationVisitSchedule":"per-corpus-epoch"},(metadata):{"mechanism":em.ops[metadata],"modality":"native-record","canonicalWrite":false}},
            "nativeAcquisitionOperations":{"asterion.acquire.architecture":enrollment.ok_or("E_INTEGRITY: animation acquisition enrollment")?},
            "fullProductionClosurePendingIndependentAcquisition":true}
    });
    if let Some(base)=progressive_base{profile_data["data"]["animationCorpusTrainingProfiles"][architecture]["baseArchitectureLimits"]=base;}
    let root=em.object("asterion.profile","asterion:profile",profile_data,b)?;
    let mut closure=vec![json!({"table":"objects","id":root})];
    for id in em.ops.as_object().ok_or("E_INTEGRITY: animation source operation table")?.values(){closure.push(json!({"table":"mechanisms","id":id}));}
    em.exports["asterion.profile"]=json!({"object":root,"contract":definition["profileContract"],"policy":{"scope":"private","publication":false},"closureRoots":closure});
    let chunks=std::mem::take(&mut em.chunks);let records=std::mem::take(&mut em.records);
    let exports=std::mem::take(&mut em.exports);let roots=std::mem::take(&mut em.roots);
    drop(em);drop(sink);
    let mut inline=Vec::new();
    for row in chunks{
        let first=row["offset"].as_u64().ok_or("E_INTEGRITY: seed offset")?as usize;
        let length=row["length"].as_u64().ok_or("E_INTEGRITY: seed length")?as usize;
        let bytes=packed.get(first..first.checked_add(length).ok_or("E_LIMIT: seed span")?).ok_or("E_INTEGRITY: seed span")?;
        inline.push(json!({"kind":6,"bytes":bytes,"expectedDigest":row["expectedDigest"],"expectedSha256":row["expectedSha256"]}));
    }
    let mut result=q.clone();result.as_object_mut().ok_or("E_TYPE: animation seed")?.remove("standaloneAnimationTrainingSeed");
    result.as_object_mut().ok_or("E_TYPE: source tier request")?.remove("spatialSourceTier");
    result.as_object_mut().unwrap().remove("progressiveCorpusEnrollment");
    result["records"]=records;result["exports"]=exports;result["chunks"]=json!(inline);result["ownedRoots"]=json!(roots);
    result["evidenceRoots"]=json!([]);result["dependencies"]=json!([]);result["discovery"]=json!({"standaloneAnimationSeed":marker});
    // The parsed definition and emitter templates have been replaced by the
    // actual construction record table. Release their dead reservations and
    // charge the live plan exactly once before the downstream signed writer.
    drop(definition);drop(raw);drop(packed);
    let live=value_bytes(&result,source_memory,0).map_err(|e|format!("E04 live signed source plan: {e}"))?;
    b.limits.memory_bytes=source_memory.checked_sub(live).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: retained Animation construction plan")?;
    b.check()?;
    Ok(result)
}

pub(crate) fn standalone_sound_seed_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Read;
    if q["profile"]!="E05"||q["standaloneSoundTrainingSeed"]!=true||q["standaloneImageTrainingSeed"]==true||q["standaloneGeometryTrainingSeed"]==true||q["standaloneAnimationTrainingSeed"]==true||
        ["records","exports","chunks","baseFile","expectedRevision"].iter().any(|k|q.get(*k).is_some()){
        return Err("E_PERMISSION: standalone sound source owns its actual graph definitions".into());
    }
    let namespace=operative::field(q,"namespace")?;let owner:NamespaceId=namespace.parse()?;
    let limit=8u64<<20;
    let source_memory=b.limits.memory_bytes;
    if source_memory<limit*16{return Err("E_RESOURCE_EXHAUSTED: full sound definition workspace".into());}
    let mut raw=Vec::new();
    let tier=q.get("soundCapacityEdition").and_then(Value::as_str);
    // The intent curriculum owns exactly the existing v10 native graphs.
    // Reuse the bundled immutable definition rather than adding enormous
    // redundant assets or silently altering any historical seed.
    let archive=match tier{
        Some("nexus.sound.orchestral.v11")=>Some("nexus.sound.orchestral.v10"),
        Some("nexus.sound.studio.v11")=>Some("nexus.sound.studio.v10"),
        Some("nexus.sound.concert.v11")=>Some("nexus.sound.concert.v10"),
        Some("nexus.sound.symphonic.v11")=>Some("nexus.sound.symphonic.v10"),
        _=>tier,
    };
    let (source,required_storage,required_memory)=match archive{
        None=>(include_bytes!("sound_training_seed.json.gz").as_slice(),0,0),
        Some("nexus.sound.orchestral.v10")=>(include_bytes!("sound_training_seed_orchestral_v10.json.gz").as_slice(),40u64*9_087_993_602,2u64<<30),
        Some("nexus.sound.orchestral.v9")=>(include_bytes!("sound_training_seed_orchestral_v9.json.gz").as_slice(),40u64*9_087_993_602,2u64<<30),
        Some("nexus.sound.studio.v10")=>(include_bytes!("sound_training_seed_studio_v10.json.gz").as_slice(),0,0),
        Some("nexus.sound.studio.v9")=>(include_bytes!("sound_training_seed_studio_v9.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v10")=>(include_bytes!("sound_training_seed_concert_v10.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.concert.v9")=>(include_bytes!("sound_training_seed_concert_v9.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v10")=>(include_bytes!("sound_training_seed_symphonic_v10.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.symphonic.v9")=>(include_bytes!("sound_training_seed_symphonic_v9.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.orchestral.v8")=>(include_bytes!("sound_training_seed_orchestral_v8.json.gz").as_slice(),40u64*9_087_993_602,2u64<<30),
        Some("nexus.sound.studio.v8")=>(include_bytes!("sound_training_seed_studio_v8.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v8")=>(include_bytes!("sound_training_seed_concert_v8.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v8")=>(include_bytes!("sound_training_seed_symphonic_v8.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.orchestral.v7")=>(include_bytes!("sound_training_seed_orchestral_v7.json.gz").as_slice(),40u64*9_087_993_602,2u64<<30),
        Some("nexus.sound.studio.v7")=>(include_bytes!("sound_training_seed_studio_v7.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v7")=>(include_bytes!("sound_training_seed_concert_v7.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v7")=>(include_bytes!("sound_training_seed_symphonic_v7.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.studio.v6")=>(include_bytes!("sound_training_seed_studio_v6.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v6")=>(include_bytes!("sound_training_seed_concert_v6.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v6")=>(include_bytes!("sound_training_seed_symphonic_v6.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.studio.v5")=>(include_bytes!("sound_training_seed_studio_v5.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v5")=>(include_bytes!("sound_training_seed_concert_v5.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v5")=>(include_bytes!("sound_training_seed_symphonic_v5.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.studio.v4")=>(include_bytes!("sound_training_seed_studio_v4.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v4")=>(include_bytes!("sound_training_seed_concert_v4.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v4")=>(include_bytes!("sound_training_seed_symphonic_v4.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.studio.v3")=>(include_bytes!("sound_training_seed_studio_v3.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v3")=>(include_bytes!("sound_training_seed_concert_v3.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v3")=>(include_bytes!("sound_training_seed_symphonic_v3.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.studio.v2")=>(include_bytes!("sound_training_seed_studio_v2.json.gz").as_slice(),0,0),
        Some("nexus.sound.concert.v2")=>(include_bytes!("sound_training_seed_concert_v2.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v2")=>(include_bytes!("sound_training_seed_symphonic_v2.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        Some("nexus.sound.concert.v1")=>(include_bytes!("sound_training_seed_concert_v1.json.gz").as_slice(),40u64*767_780_610,512u64<<20),
        Some("nexus.sound.symphonic.v1")=>(include_bytes!("sound_training_seed_symphonic_v1.json.gz").as_slice(),40u64*2_187_258_626,768u64<<20),
        _=>return Err("E_TYPE: exact owned Sound capacity edition".into()),
    };
    if q.get("soundCapacityEdition").is_some()&&tier.is_none(){return Err("E_TYPE: Sound capacity edition".into())}
    if required_storage>0&&(q["maximumCandidateBytes"].as_u64().unwrap_or(0)<required_storage||source_memory<required_memory){
        return Err("E_RESOURCE_EXHAUSTED: selected Sound capacity requires its actual checkpoint and rollback storage grant".into())
    }
    flate2::read::GzDecoder::new(source).take(limit+1).read_to_end(&mut raw)?;
    if raw.len()as u64>limit{return Err("E_LIMIT: bundled sound source definition".into());}
    let mut definition=super::parse(&raw,b)?;
    if definition["profile"]!="E05"||archive.is_some_and(|id|definition["capacityEdition"]!=id){return Err("E_INTEGRITY: bundled sound source profile".into());}
    if let Some(id)=tier.filter(|_|tier!=archive){
        let architecture=nonempty(&definition,"architecture")?.to_owned();
        let program=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
            .ok_or("E_MODEL: actual bundled Sound architecture provider")?;
        let source=program.pointer_mut("/program/body/bindings/1/value/args/0/value").ok_or("E_MODEL: actual bundled Sound source curriculum")?;
        if source["soundCapacityEdition"]!=archive.unwrap()||source.get("soundIntentCurriculum").is_some()||
            source["soundTimbreLanguage"]!=crate::owned_sound_corpus::timbre_language::POLICY||
            source["soundWholeForm"]!=crate::owned_sound_corpus::whole_form::POLICY{
            return Err("E_INTEGRITY: exact Sound intent source predecessor".into());
        }
        source["soundCapacityEdition"]=json!(id);source["soundIntentCurriculum"]=json!(crate::owned_sound_corpus::production_curriculum::INTENT_POLICY);
        definition["capacityEdition"]=json!(id);
    }
    let progressive_base=progressive_corpus_offer(q,&definition)?;
    relocate(&mut definition,namespace,"","");
    let mut packed=Vec::<u8>::new();
    let mut sink=|bytes:&[u8]|->Result<()>{packed.extend_from_slice(bytes);Ok(())};
    let registry=json!({});let mut em=new_emitter(owner,&registry,limit,&mut sink,b)?;
    em.templates["media.decode"]=definition["decoderDispatch"].clone();
    let decoder=nonempty(&definition,"decoder")?;
    let architecture=nonempty(&definition,"architecture")?;let construction=nonempty(&definition,"construction")?;let prep=nonempty(&definition,"preparation")?;
    let metadata=nonempty(&definition,"metadata")?;
    fn bind_sound_decoder(value:&mut Value,id:&str)->Result<()>{
        match value{Value::Array(rows)=>{for row in rows{bind_sound_decoder(row,id)?;}},
            Value::Object(rows)=>{for row in rows.values_mut(){bind_sound_decoder(row,id)?;}},
            Value::String(s) if s=="@sound-decoder"=>{if id.is_empty(){return Err("E_INTEGRITY: source sound decoder is not enrolled".into());}*s=id.into();},_=>{}}
        Ok(())
    }
    let mut enrolled_decoder=String::new();let mut enrollment=None;
    for row in definition["programs"].as_array().ok_or("E_INTEGRITY: bundled sound source operations")?{
        let name=nonempty(row,"operation")?;let kernel=nonempty(row,"kernel")?;
        if !matches!(kernel,"native.program"|"tensor.acquire"|"media.decode"){return Err("E_INTEGRITY: source-only sound operation".into());}
        let mut program=row["program"].clone();bind_sound_decoder(&mut program,&enrolled_decoder)?;
        if kernel=="tensor.acquire"{widen_progressive_corpus_program(&mut program,progressive_base.as_ref())?;}
        let id=em.mechanism(name,program,kernel,row["contract"].clone(),true,b)?;
        if name==decoder{enrolled_decoder=id.clone();}
        if name==prep{
            em.exports[name]["closureRoots"].as_array_mut().ok_or("E_INTEGRITY: sound source closure")?
                .push(json!({"table":"mechanisms","id":enrolled_decoder}));
        }
        if kernel=="tensor.acquire"{
            let program=em.records["mechanisms"][&id]["payload"]["program"].clone();
            enrollment=Some(json!({"mechanism":id,"program":program,"source":"owned-architecture-corpus",
                "derivatives":["E05"],"canonicalWrite":false,"independentReleaseRequired":true}));
        }
    }
    let mut marker=json!({"schema":"asterion.standalone-sound-training-source/1","profile":"E05"});
    if progressive_base.is_some(){marker["progressiveEnrollment"]=json!("asterion.progressive-corpus-enrollment/1");}
    if let Some(id)=tier{marker["capacityEdition"]=json!(id);marker["capacityLedger"]=definition["capacityLedger"].clone();}
    let production=em.object("sound-training","owned:production-interface",json!({
        "title":"Sound training","status":"untrained-source",
        "actions":{"train":{"operation":"asterion.acquire.architecture","mode":"deterministic"}},
        "actionLabels":{"train":"Train"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":true}),b)?;
    let study=em.object("topology-study","owned:mechanism-study",json!({"title":"Full native trainable sound topology",
        "status":"source-constructed","mechanism":[em.ops[architecture]],"competencies":["sound-acquisition"]}),b)?;
    let evolution=em.object("sound-evolution","owned:evolution-evidence",json!({"title":"First sound training source",
        "status":"untrained-source","independentAcceptance":"required"}),b)?;
    let mut profile_data=json!({
        "content":{"executable.production":[production],"executable.mechanisms":[study],"executable.evolution":[evolution]},
        "operations":em.ops,"data":{"domain":"E05","ownedModelState":"untrained-source","standaloneSoundSeed":marker,
            "architectureProviderOperations":{"E05":[architecture]},"portableProviderOperations":{"E05":[construction]},
            "soundCorpusTrainingProfiles":{(architecture):{"preparation":prep,"metadataPreparation":metadata,"construction":construction,
                "soundProfile":definition["soundProfile"],"soundSourcePolicy":definition["soundSourcePolicy"],"profileContract":definition["profileContract"],"acquisitionPerformed":false}},
            "nativePreparationOperations":{(prep):{"mechanism":em.ops[prep],"modality":"audio","canonicalWrite":false,
                "soundVisitSchedule":"per-corpus-epoch"},(metadata):{"mechanism":em.ops[metadata],"modality":"native-record","canonicalWrite":false}},
            "nativeAcquisitionOperations":{"asterion.acquire.architecture":enrollment.ok_or("E_INTEGRITY: sound acquisition enrollment")?},
            "fullProductionClosurePendingIndependentAcquisition":true}
    });
    if let Some(base)=progressive_base{profile_data["data"]["soundCorpusTrainingProfiles"][architecture]["baseArchitectureLimits"]=base;}
    let root=em.object("asterion.profile","asterion:profile",profile_data,b)?;
    let mut closure=vec![json!({"table":"objects","id":root})];
    for id in em.ops.as_object().ok_or("E_INTEGRITY: sound source operation table")?.values(){closure.push(json!({"table":"mechanisms","id":id}));}
    em.exports["asterion.profile"]=json!({"object":root,"contract":definition["profileContract"],"policy":{"scope":"private","publication":false},"closureRoots":closure});
    let chunks=std::mem::take(&mut em.chunks);let records=std::mem::take(&mut em.records);
    let exports=std::mem::take(&mut em.exports);let roots=std::mem::take(&mut em.roots);
    drop(em);drop(sink);
    let mut inline=Vec::new();
    for row in chunks{
        let first=row["offset"].as_u64().ok_or("E_INTEGRITY: seed offset")?as usize;
        let length=row["length"].as_u64().ok_or("E_INTEGRITY: seed length")?as usize;
        let bytes=packed.get(first..first.checked_add(length).ok_or("E_LIMIT: seed span")?).ok_or("E_INTEGRITY: seed span")?;
        inline.push(json!({"kind":6,"bytes":bytes,"expectedDigest":row["expectedDigest"],"expectedSha256":row["expectedSha256"]}));
    }
    let mut result=q.clone();result.as_object_mut().ok_or("E_TYPE: sound seed")?.remove("standaloneSoundTrainingSeed");
    result.as_object_mut().unwrap().remove("soundCapacityEdition");
    result.as_object_mut().unwrap().remove("progressiveCorpusEnrollment");
    result["records"]=records;result["exports"]=exports;result["chunks"]=json!(inline);result["ownedRoots"]=json!(roots);
    result["evidenceRoots"]=json!([]);result["dependencies"]=json!([]);result["discovery"]=json!({"standaloneSoundSeed":marker});
    // The parsed definition and emitter templates have been replaced by the
    // actual construction record table. Release their dead reservations and
    // charge the live plan exactly once before the downstream signed writer.
    drop(definition);drop(raw);drop(packed);
    let live=value_bytes(&result,source_memory,0).map_err(|e|format!("E05 live signed source plan: {e}"))?;
    b.limits.memory_bytes=source_memory.checked_sub(live).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: retained Sound construction plan")?;
    b.check()?;
    Ok(result)
}
