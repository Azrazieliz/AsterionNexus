//! Fixed Checkpoint 19 derivative views over revision-pinned native content.
//!
//! This module is a projection of actual file authority, not a document generator.
//! It does not invent a missing illustration, voice, mechanism or result. Profile
//! admission reports content/binding failures separately from empirical competence.
use crate::Result;
use serde_json::{json, Map, Value};
#[path = "derivatives_bounded.rs"]
mod bounded;
pub use bounded::{describe_bounded, select_bounded, resolve_theme_bounded, validate_bounded};
pub(crate) use bounded::{resolve_theme_data_bounded,theme_refinement_probe};

#[derive(Clone, Copy)]
struct Slot {
    id: &'static str,
    title: &'static str,
    media: &'static str,
    required: bool,
    multiple: bool,
}
#[derive(Clone, Copy)]
struct Section {
    id: &'static str,
    title: &'static str,
    slots: &'static [Slot],
}
const fn slot(id: &'static str, title: &'static str, media: &'static str,
              required: bool, multiple: bool) -> Slot {
    Slot { id, title, media, required, multiple }
}
const CHARACTER: &[Section] = &[
    Section { id: "atlas", title: "Character", slots: &[
        slot("character.model", "Character", "mesh", true, false),
        slot("character.identity", "Identity", "identity", true, false),
        slot("character.canonical", "Canonical illustration", "illustration", true, false),
        slot("character.clinical", "Anatomical study", "illustration", true, false),
        slot("character.details", "Detail studies", "illustration", true, true),
        slot("character.clothing", "Canonical clothing", "independent-asset", false, true),
        slot("character.weapons", "Canonical weapons", "independent-asset", false, true),
        slot("character.equipment", "Other equipment", "independent-asset", false, true),
    ] },
];
const METHODOLOGY: &[Section] = &[
    Section { id: "purpose", title: "Purpose & rules", slots: &[
        slot("methodology.purpose", "Purpose", "knowledge", true, false),
        slot("methodology.rules", "Construction and evaluation", "mechanism", true, true),
        slot("methodology.controls", "Creative controls", "controls", true, true),
    ] },
    Section { id: "taxonomy", title: "Taxonomy", slots: &[
        slot("methodology.taxonomy", "Complete taxonomy", "taxonomy", true, false),
    ] },
    Section { id: "laboratory", title: "Laboratory", slots: &[
        slot("methodology.laboratory", "Construction", "production", true, false),
        slot("methodology.experiments", "Experiments", "study", false, true),
    ] },
];
const THEME: &[Section] = &[
    Section { id: "overview", title: "Overview", slots: &[
        slot("theme.identity", "Theme", "knowledge", true, false),
        slot("theme.representations", "Complete works", "illustration", true, true),
    ] },
    Section { id: "systems", title: "Systems", slots: &[
        slot("theme.systems", "Constitutive systems", "theme-system", true, true),
    ] },
    Section { id: "relations", title: "Relations", slots: &[
        slot("theme.relations", "Relationships", "relations", true, true),
        slot("theme.observed", "Observed contextual relationships", "knowledge", false, true),
    ] },
    Section { id: "versions", title: "Versions", slots: &[
        slot("theme.versions", "Versions", "theme-version", true, true),
        slot("theme.variation", "Variation and constraints", "study", false, true),
    ] },
];
const STYLE: &[Section] = &[
    Section { id: "overview", title: "Overview", slots: &[
        slot("style.identity", "Art Style", "knowledge", true, false),
        slot("style.illustrations", "Complete illustrations", "illustration", true, true),
    ] },
    Section { id: "grammar", title: "Grammar", slots: &[
        slot("style.grammar", "Visual grammar", "style-grammar", true, true),
    ] },
    Section { id: "studies", title: "Studies", slots: &[
        slot("style.studies", "Neutral studies", "study", true, true),
    ] },
    Section { id: "variation", title: "Variation", slots: &[
        slot("style.variation", "Boundaries and counterexamples", "study", true, true),
    ] },
];
const ARTIST: &[Section] = &[
    Section { id: "overview", title: "Overview", slots: &[
        slot("artist.identity", "Artist", "knowledge", true, false),
        slot("artist.examples", "Complete musical examples", "audio", true, true),
    ] },
    Section { id: "grammar", title: "Grammar", slots: &[
        slot("artist.grammar", "Musical expression", "music-grammar", true, true),
        slot("artist.demonstrations", "Audible mechanisms", "audio", true, true),
    ] },
    Section { id: "voice", title: "Voice", slots: &[
        slot("artist.voice.status", "Vocal package and evidence coverage", "knowledge", false, false),
        slot("artist.voice.samples", "Attributed vocal recordings", "audio", false, true),
        slot("artist.voice.mechanisms", "Owned vocal identity mechanisms", "mechanism", false, true),
        slot("artist.voice.studies", "Vocal performance studies", "knowledge", false, true),
    ] },
    Section { id: "studies", title: "Studies", slots: &[
        slot("artist.studies", "Equivalent-material studies", "audio-study", true, true),
    ] },
    Section { id: "variation", title: "Variation", slots: &[
        slot("artist.variation", "Variation and creative eras", "audio-study", true, true),
    ] },
];
const MOTION: &[Section] = &[
    Section { id: "overview", title: "Overview", slots: &[
        slot("motion.identity", "Motion", "knowledge", true, false),
        slot("motion.loops", "Representative motion", "animation", true, true),
    ] },
    Section { id: "dynamics", title: "Dynamics", slots: &[
        slot("motion.dynamics", "Movement and phases", "motion", true, true),
    ] },
    Section { id: "interactions", title: "Interactions", slots: &[
        slot("motion.interactions", "Regions, contact and material", "relations", false, true),
    ] },
    Section { id: "variation", title: "Variation", slots: &[
        slot("motion.variation", "Adaptation and boundaries", "animation-study", false, true),
        slot("motion.temporal.studies", "Native temporal studies", "knowledge", false, true),
    ] },
];
const EXECUTABLE: &[Section] = &[
    Section { id: "laboratory", title: "Laboratory", slots: &[
        slot("executable.production", "Work", "production", true, false),
        slot("executable.results", "Results", "result", false, true),
    ] },
    Section { id: "intelligence", title: "Intelligence", slots: &[
        slot("executable.mechanisms", "Intelligence", "mechanism-study", true, true),
    ] },
    Section { id: "evolution", title: "Evolution", slots: &[
        slot("executable.evolution", "Evolution", "evolution", true, false),
    ] },
];

fn schema(id: &str) -> Result<(&'static str, &'static [Section])> {
    Ok(match id {
        "K01" => ("Character", CHARACTER),
        "K02" => ("Methodology", METHODOLOGY),
        "K03" => ("Theme", THEME),
        "K04" => ("Art Style", STYLE),
        "K05" => ("Artist", ARTIST),
        "K06" => ("Motion", MOTION),
        "K07" => ("Identification Taxonomy", &[]),
        "E01" => ("Anime Image Generation", EXECUTABLE),
        "E02" => ("Realistic Image Generation", EXECUTABLE),
        "E03" => ("3D Generation", EXECUTABLE),
        "E04" => ("Animation", EXECUTABLE),
        "E05" => ("Sound", EXECUTABLE),
        "E06" => ("Voice", EXECUTABLE),
        "E07" => ("Writing", EXECUTABLE),
        "E08" => ("Identification", EXECUTABLE),
        "E09" => ("File Creator", EXECUTABLE),
        _ => return Err("E_UNSUPPORTED_PROFILE: derivative is not in Checkpoint 19".into()),
    })
}
pub fn profile(id: &str) -> Result<Value> {
    let (title, sections) = schema(id)?;
    Ok(json!({"id":id,"title":title,"family":if id.starts_with('K') {"Knowledge"} else {"Executables"},
        "humanFacing":id!="K07","layoutVersion":"checkpoint19/1",
        "sections":sections.iter().map(|section|json!({"id":section.id,"title":section.title,
            "slots":section.slots.iter().map(|s|json!({"role":s.id,"title":s.title,"media":s.media,
                "minimum":if s.required {1} else {0},"maximum":if s.multiple {Value::Null} else {json!(1)},
                "selection":"native-semantic-handle","expand":"actual-native-object"})).collect::<Vec<_>>()})).collect::<Vec<_>>() }))
}
fn text<'a>(v: &'a Value, key: &str) -> Result<&'a str> {
    v[key].as_str().filter(|s| !s.is_empty() && s.len() <= 4096)
        .ok_or_else(|| format!("E_TYPE: missing {key}").into())
}
pub(crate) fn body(v: &Value) -> &Value {
    v.get("value").or_else(|| v.get("native")).or_else(|| v.get("payload")).unwrap_or(v)
}
fn profile_id(snapshot: &Value) -> Result<&str> {
    snapshot["profile"].as_str().or_else(|| snapshot["profile"]["id"].as_str())
        .or_else(|| snapshot["derivative"].as_str())
        .ok_or_else(|| "E_UNSUPPORTED_PROFILE: missing pinned derivative".into())
}
fn objects(snapshot: &Value) -> Result<&Map<String, Value>> {
    snapshot["objects"].as_object().ok_or_else(|| "E_TYPE: native objects must be keyed by stable identity".into())
}
fn guard(snapshot: &Value, request: &Value) -> Result<()> {
    if let Some(expected) = request.get("expected") {
        if expected != &snapshot["revision"] { return Err("E_REVISION_CONFLICT: selected content changed".into()); }
    }
    Ok(())
}

pub fn describe(snapshot: &Value, request: &Value) -> Result<Value> {
    let cancel = std::sync::atomic::AtomicBool::new(false);
    let mut budget = crate::operative::Budget::new(crate::operative::Limits::default(), &cancel);
    describe_bounded(snapshot, request, &mut budget)
}

pub fn select(snapshot: &Value, request: &Value) -> Result<Value> {
    let cancel = std::sync::atomic::AtomicBool::new(false);
    let mut budget = crate::operative::Budget::new(crate::operative::Limits::default(), &cancel);
    select_bounded(snapshot, request, &mut budget)
}

fn has_native_content(snapshot: &Value, value: &Value, medium: &str) -> bool {
    let resource = value["resource"].as_str().or_else(||value["media"]["resource"].as_str());
    let materialized = resource.is_some_and(|r| snapshot["resources"][r]["size"].as_u64().is_some_and(|n|n>0)
        && snapshot["resources"][r]["sha256"].as_str().is_some());
    match medium {
        "illustration" => materialized || value["layers"].as_array().is_some_and(|a|!a.is_empty()) ||
            value["paths"].as_array().is_some_and(|a|!a.is_empty()),
        "mesh" => materialized || (value["vertices"].as_array().is_some_and(|a|a.len()>=3) &&
            value["faces"].as_array().is_some_and(|a|!a.is_empty())),
        "audio"|"animation" => materialized || value["media"].as_array().is_some_and(|a|a.iter().any(|v|
            v["resource"].as_str().is_some_and(|r|snapshot["resources"][r]["size"].as_u64().is_some_and(|n|n>0)))) ||
            (medium=="animation" && value["frames"].as_array().filter(|frames|!frames.is_empty()).is_some_and(|frames|
                frames.iter().try_fold(0u64,|clock,frame|{
                    let duration=frame["durationMs"].as_u64().filter(|n|*n>0)?;
                    let actual_illustration=frame["width"].as_u64().is_some_and(|n|n>0)&&frame["height"].as_u64().is_some_and(|n|n>0)&&
                        ["paths","regions","layers"].iter().any(|key|frame[*key].as_array().is_some_and(|rows|!rows.is_empty()));
                    if actual_illustration{clock.checked_add(duration)}else{None}
                }).is_some())),
        "mechanism"|"mechanism-study" => value.get("body").is_some() || value.get("graph").is_some() ||
            value.get("mechanism").is_some() || value["operations"].as_array().is_some_and(|a|!a.is_empty()),
        _ => value.as_object().is_some_and(|m|!m.is_empty()),
    }
}
pub fn validate(snapshot: &Value, request: &Value) -> Result<Value> {
    let cancel = std::sync::atomic::AtomicBool::new(false);
    let mut budget = crate::operative::Budget::new(crate::operative::Limits::default(), &cancel);
    validate_bounded(snapshot, request, &mut budget)
}

pub fn request(snapshot: &Value, request: &Value) -> Result<Value> {
    match text(request,"method")? {
        "derivativeDescribe" => describe(snapshot,request),
        "derivativeSelect" => select(snapshot,request),
        "derivativeValidate" => validate(snapshot,request),
        "derivativeProfiles" => Ok(json!(["K01","K02","K03","K04","K05","K06","K07","E01","E02","E03","E04","E05","E06","E07","E08","E09"]
            .iter().map(|id|profile(id)).collect::<Result<Vec<_>>>()?)),
        _ => Err("E_OPERATION: derivative operation".into()),
    }
}
