//! Admission for ONE complete pre-Creator curriculum, after signature,
//! generic graph, stored pages and optimizer checks. A collection of studies,
//! declared role names, or a mechanism with only initialized weights is not
//! an acquired executable. This grants no release or quality authority.
use crate::{
    operative::{self, Budget},
    Result,
};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

#[path = "bootstrap_image_admission.rs"]
mod image;
pub(crate) use image::verify_artwork_corpus_texture;
#[path = "bootstrap_geometry_admission.rs"]
mod geometry;
#[path = "bootstrap_animation_admission.rs"]
mod animation;
#[path = "bootstrap_recognition_admission.rs"]
mod recognition;
#[path = "bootstrap_creator_admission.rs"]
mod creator;

type Triple = (&'static str, &'static str, &'static str);

// Port of owned/training.py REQUIRED_ACQUISITION_COMPONENTS and
// acquire_curriculum. Component order is not authority: the signed weighted
// schedule determines order, sample selection and per-parameter coverage.
pub(super) fn required(profile: &str) -> Result<&'static [&'static str]> {
    Ok(match profile {
        "E01" => &[
            "codec",
            "image-flow",
            "analytic-drawing",
            "native-conditioning",
            "edit-localization",
        ],
        "E02" => &[
            "codec",
            "realistic-image-flow",
            "native-conditioning",
            "radiometric-construction",
            "radiometric-inverse",
            "edit-localization",
        ],
        "E03" => &[
            "geometry",
            "native-surface",
            "solid-depth-construction",
            "reference-reconstruction",
            "reference-correspondence",
            "surface-codec",
            "surface-flow",
            "native-conditioning",
        ],
        "E04" => &[
            "temporal-codec",
            "temporal-flow",
            "spatial-motion",
            "spatial-construction",
            "artwork-correspondence",
            "native-conditioning",
            "edit-localization",
        ],
        "E05" => &[
            "sound-structure",
            "long-form-sound",
            "audio-codec",
            "audio-flow",
            "audio-continuation",
            "native-conditioning",
        ],
        "E06" => &[
            "phonology",
            "singing-score",
            "singing-alignment",
            "vocal-identity-construction",
            "speech-transcription",
            "acoustic-alignment",
            "performance",
            "waveform-codec",
            "waveform-flow",
        ],
        "E07" => &[
            "discourse-plan",
            "discourse-revision",
            "language-realization",
            "document-revision",
            "semantic-repair",
            "duplex-semantic-parser",
            "semantic-entailment",
        ],
        "E08" => &[
            "perception",
            "native-observation",
            "native-conditioning",
            "observation-correction",
        ],
        "E09" => &[
            "native-construction",
            "operator-induction",
            "source-image",
            "source-audio",
            "source-video",
            "source-geometry",
            "source-text",
            "architecture-synthesis",
        ],
        _ => return Err("E_PERMISSION: only E01-E09 have executable acquisition curricula".into()),
    })
}

fn objective(profile: &str, component: &str) -> Result<Triple> {
    Ok(match component {
        "edit-localization" => ("edit-localization", "", ""),
        "codec" => ("codec", "", ""),
        "image-flow" => ("flow", "", ""),
        "realistic-image-flow" => ("flow", "", ""),
        "geometry" => ("geometry", "", ""),
        "native-surface" => ("sequence", "native_structure", ""),
        "solid-depth-construction" => ("sequence", "native_structure", ""),
        "surface-codec" => ("codec", "", "surface_texture"),
        "reference-reconstruction" => ("geometry", "", ""),
        "reference-correspondence" => ("sequence", "reference_observation", ""),
        "analytic-drawing" => ("sequence", "analytic_drawing", ""),
        "surface-flow" => ("flow", "", "surface_texture"),
        "temporal-codec" => ("codec", "", ""),
        "temporal-flow" => ("flow", "", ""),
        "sound-structure" => ("sequence", "structure", ""),
        "long-form-sound" => ("sequence", "long_form", ""),
        "audio-continuation" => ("flow", "", "audio"),
        "spatial-motion" => ("sequence", "spatial_plan", ""),
        "spatial-construction" => ("sequence", "spatial_scene", ""),
        "artwork-correspondence" => ("sequence", "artwork_plan", ""),
        "radiometric-construction" => ("sequence", "radiance_scene", ""),
        "radiometric-inverse" => ("sequence", "radiance_inverse", ""),
        "audio-codec" => ("codec", "", "audio"),
        "audio-flow" => ("flow", "", "audio"),
        "phonology" => ("sequence", "frontend", ""),
        "acoustic-alignment" => ("voice-alignment", "", ""),
        "speech-transcription" => ("speech-transcription", "transcription", ""),
        "singing-score" => ("sequence", "voice_score", ""),
        "singing-alignment" => ("sequence", "singing_alignment", ""),
        "vocal-identity-construction" => ("sequence", "identity_structure", ""),
        "performance" => ("voice-performance", "", ""),
        "waveform-codec" => ("codec", "", "waveform"),
        "waveform-flow" => ("flow", "", "waveform"),
        "discourse-plan" => ("sequence", "planner", ""),
        "language-realization" => ("sequence", "", ""),
        "document-revision" => ("sequence", "revision", ""),
        "discourse-revision" => ("sequence", "planner", ""),
        "semantic-repair" => ("sequence", "revision", ""),
        "duplex-semantic-parser" => ("sequence", "semantic_parser", ""),
        "semantic-entailment" => ("writing-entailment", "", ""),
        "perception" => ("perception", "", ""),
        "native-observation" => ("sequence", "knowledge", ""),
        "observation-correction" => ("sequence", "knowledge", ""),
        "native-construction" => ("sequence", "program", ""),
        "operator-induction" => ("creator", "", ""),
        "architecture-synthesis" => ("sequence", "program", ""),
        "source-image" => ("sequence", "observation", ""),
        "source-audio" => ("sequence", "observation", ""),
        "source-video" => ("sequence", "observation", ""),
        "source-geometry" => ("sequence", "observation", ""),
        "source-text" => ("sequence", "observation", ""),
        "native-conditioning" => match profile {
            "E03" => ("sequence", "native_structure", ""),
            "E08" => ("sequence", "knowledge", ""),
            "E05" => ("flow", "", "audio"),
            _ => ("flow", "", ""),
        },
        _ => return Err("E_MODEL: unknown owned acquisition component".into()),
    })
}

fn pin(v: &Value) -> bool {
    v.as_str().is_some_and(|s| {
        s.len() == 64
            && s.bytes().all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
            && s.bytes().any(|c| c != b'0')
    })
}
fn text<'a>(v: &'a Value, k: &str) -> Result<&'a str> {
    v[k].as_str()
        .filter(|s| !s.is_empty() && s.len() <= 1024)
        .ok_or_else(|| format!("E_MODEL: bounded acquisition identity {k}").into())
}
fn positive(v: &Value, k: &str) -> Result<u64> {
    v[k].as_u64()
        .filter(|x| *x != 0)
        .ok_or_else(|| format!("E_MODEL: positive acquisition extent {k}").into())
}
fn numbers(v: &Value) -> Result<Vec<u64>> {
    v.as_array()
        .filter(|a| !a.is_empty() && a.len() <= 16)
        .ok_or("E_MODEL: bounded acquisition shape")?
        .iter()
        .map(|n| {
            n.as_u64()
                .filter(|x| *x > 0 && *x <= 1 << 20)
                .ok_or_else(|| "E_MODEL: invalid acquisition extent".into())
        })
        .collect()
}
fn descriptor(profile: &str, c: &str, record: &Value) -> Result<Triple> {
    let expected = objective(profile, c)?;
    let modality = record
        .get("observation_modality")
        .and_then(Value::as_str)
        .unwrap_or("");
    let native = matches!(
        c,
        "native-conditioning" | "native-observation" | "observation-correction"
    );
    if record["component"] != c
        || record["objective"] != expected.0
        || record["sequence_root"] != expected.1
        || record["media_root"] != expected.2
        || modality != c.strip_prefix("source-").unwrap_or("")
        || (native && record["requires_native_construction"] != true)
        || (c == "audio-continuation" && record["audio_prefix_samples"].as_u64().is_none_or(|x| x < 2))
        || record
            .get("requires_native_construction")
            .is_some_and(|v| !v.is_boolean())
        || record.get("observation_modality").is_some_and(|v| !v.is_string())
        || record.get("audio_prefix_samples").is_some_and(|v| !v.is_u64())
    {
        return Err(format!("E_MODEL: {profile} acquisition plan does not implement {c}").into());
    }
    Ok(expected)
}

// These are bindings of the actual E05/E06/E07 observation producers, not just
// the names of the graph ports. owned_graph has normalized each source to a
// JSON pointer. Accepting prior_plan -> /brief_tokens, for example, would let
// an ordinary plan exercise stand in for the revision operation.
fn observed_fields(profile: &str, component: &str, stage: &Value) -> Result<()> {
    observed_fields_versioned(profile,component,stage,false,false)
}
fn observed_fields_versioned(profile: &str, component: &str, stage: &Value, voice_suffix:bool,voice_mixed_codec:bool) -> Result<()> {
    if !matches!(profile, "E05" | "E06" | "E07") {
        return Ok(());
    }
    for (port, field) in stage["inputs"].as_object().ok_or("E_MODEL: observed field map")? {
        if field.as_str().and_then(|v| v.strip_prefix('/')) != Some(port.as_str()) {
            return Err(
                format!("E_EVIDENCE: {component} does not read its own {port} observation").into(),
            );
        }
    }
    for loss in stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: expected role objectives")?
    {
        if profile == "E06" {
            let (target, validity) = match (component, text(loss, "output")?) {
                ("acoustic-alignment", "logits") => ("/ctcLabels", None),
                ("waveform-codec", "reconstruction") if voice_mixed_codec => ("/media", Some("/media_valid")),
                ("waveform-codec", "reconstruction") => ("/media", None),
                ("waveform-flow", "velocity") if voice_suffix => ("/target_velocity", Some("/latent_valid")),
                ("waveform-flow", "velocity") => ("/target_velocity", None),
                ("performance", "duration") => ("/log_duration", Some("/phone_valid")),
                ("performance", "hz") if loss["validity"]=="/pitch_valid" => ("/log_hz", Some("/pitch_valid")),
                ("performance", "hz") => ("/log_hz", Some("/voiced")),
                ("performance", "voiced_logits") => ("/voiced", Some("/phone_valid")),
                ("performance", "effort_logits") => ("/effort", Some("/phone_valid")),
                ("performance", "register_logits") => ("/register", None),
                ("performance", "acoustic") => ("/acoustic", Some("/acoustic_valid")),
                ("performance", "note_delta") => ("/observed_log_note_ratio", Some("/note_valid")),
                ("phonology" | "singing-score" | "singing-alignment" |
                 "vocal-identity-construction" | "speech-transcription", "logits") => ("/targets", None),
                _ => return Err("E_MODEL: unknown Voice supervision".into()),
            };
            if loss["target"] != target || loss["validity"].as_str() != validity
                || (loss["kind"] == "cross_entropy" && loss["ignore_index"] != -100)
            {
                return Err("E_EVIDENCE: substituted Voice target or support".into());
            }
            continue;
        }
        let target = match text(loss, "output")? {
            "logits" if component == "semantic-entailment" => "/truth",
            "logits" => "/targets",
            "reconstruction" => "/media",
            "velocity" => "/target_velocity",
            "retained_prefix" => "/prefix",
            "splice_delta" => "/boundary_delta",
            _ => continue,
        };
        if loss["target"] != target {
            return Err(
                format!("E_EVIDENCE: {component} does not use its own supervised target").into(),
            );
        }
    }
    Ok(())
}

struct Model<'a> {
    profile: &'a str,
    recognition_2d: bool,
    voice_suffix:bool,
    voice_mixed_codec:bool,
    spoken_performance:Option<(bool,bool)>,
    spec: &'a Value,
    image_profile: &'a Value,
    creator_obligations: u64,
    spec_digest: String,
    names: BTreeMap<&'a str, &'a str>, // actual canonical slot -> native wire key
    shapes: &'a Value,
}

impl<'a> Model<'a> {
    fn read(arch: &'a Value, b: &mut Budget<'_>) -> Result<Self> {
        let profile = text(arch, "profile")?;
        required(profile)?;
        let src = &arch["source"];
        let recognition_2d = super::recognition_supervision::two_dimensional(src)?;
        let voice_suffix=profile=="E06"&&src["voiceDeployableContinuation"]=="asterion.voice-observed-suffix-continuation/1"&&
            matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v4"|"nexus.voice.concert48k.v2"|"nexus.voice.symphonic48k.v2"|"nexus.voice.studio48k.v5"|"nexus.voice.concert48k.v3"|"nexus.voice.symphonic48k.v3"|"nexus.voice.studio48k.v6"|"nexus.voice.concert48k.v4"|"nexus.voice.symphonic48k.v4"|"nexus.voice.studio48k.v7"|"nexus.voice.concert48k.v5"|"nexus.voice.symphonic48k.v5"|"nexus.voice.studio48k.v8"|"nexus.voice.concert48k.v6"|"nexus.voice.symphonic48k.v6"|"nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if src.get("voiceDeployableContinuation").is_some()&&!voice_suffix{return Err("E_MODEL: exact observed Voice suffix curriculum edition".into());}
        let expressive_pitch=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v5"|"nexus.voice.concert48k.v3"|"nexus.voice.symphonic48k.v3"));
        let relative_pitch=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v6"|"nexus.voice.concert48k.v4"|"nexus.voice.symphonic48k.v4"|"nexus.voice.studio48k.v7"|"nexus.voice.concert48k.v5"|"nexus.voice.symphonic48k.v5"|"nexus.voice.studio48k.v8"|"nexus.voice.concert48k.v6"|"nexus.voice.symphonic48k.v6"|"nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if expressive_pitch!=(src["voicePitchContour"]=="asterion.voice-observed-pitch-contour/1")||
            relative_pitch!=(src["voicePitchContour"]=="asterion.voice-observed-relative-pitch-contour/1")||
            src.get("voicePitchContour").is_some()&&!expressive_pitch&&!relative_pitch||(expressive_pitch||relative_pitch)&&(!voice_suffix||src["ownedArchitecture"]["context_width"].as_u64().is_none_or(|n|n<96)){
            return Err("E_MODEL: exact observed Voice expressive pitch edition".into());
        }
        let spectral=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v7"|"nexus.voice.concert48k.v5"|"nexus.voice.symphonic48k.v5"|"nexus.voice.studio48k.v8"|"nexus.voice.concert48k.v6"|"nexus.voice.symphonic48k.v6"|"nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if spectral!=(src["voiceSpectralEnvelope"]=="asterion.voice-observed-spectral-envelope/1")||src.get("voiceSpectralEnvelope").is_some()&&!spectral||
            spectral&&(!relative_pitch||src["ownedArchitecture"]["context_width"].as_u64().is_none_or(|n|n<128)){
            return Err("E_MODEL: exact observed Voice spectral envelope edition".into());
        }
        let tail=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v8"|"nexus.voice.concert48k.v6"|"nexus.voice.symphonic48k.v6"|"nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if tail!=(src["voiceCausalTail"]=="asterion.voice-acoustic-short-tail/1")||src.get("voiceCausalTail").is_some()&&!tail||tail&&!spectral{
            return Err("E_MODEL: exact observed Voice causal tail edition".into());
        }
        let singing=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if singing!=(src["voiceSingingPlanner"]=="asterion.voice-acquired-original-singing-plan/1")||src.get("voiceSingingPlanner").is_some()&&!singing||singing&&!tail{
            return Err("E_MODEL: exact acquired original singing planner edition".into());
        }
        let scored=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if scored!=(src["voiceScoreConditioning"]=="asterion.voice-source-score-conditioned-performance/1")||src.get("voiceScoreConditioning").is_some()&&!scored||scored&&!singing{
            return Err("E_MODEL: exact source-score conditioned Voice edition".into());
        }
        let lexical=matches!(src["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"));
        if lexical!=(src["voiceLexicalContinuation"]=="asterion.voice-acquired-lexical-continuation/1")||src.get("voiceLexicalContinuation").is_some()&&!lexical||lexical&&!scored{
            return Err("E_MODEL: exact prior-only lexical Voice edition".into());
        }
        if src.get("voiceDeliveryControl").is_some()&&(profile!="E06"||!lexical||
            src["voiceDeliveryControl"]!=crate::native_session::voice_phrase::delivery_control::POLICY){
            return Err("E_MODEL: exact acquired Voice delivery control source".into())
        }
        let voice_mixed_codec=profile=="E06"&&lexical&&src["voiceMixedCodec"]=="asterion.voice-observed-speech-and-song-codec/1";
        if src.get("voiceMixedCodec").is_some()&&!voice_mixed_codec{return Err("E_MODEL: exact mixed-domain Voice codec source".into())}
        let spec = &src["ownedArchitecture"];
        if src["author"] != "asterion-developed"
            || src["purpose"] != "initial-owned-acquisition"
            || !pin(&src["approvalBinding"])
            || spec["profile"] != profile
            || spec["version"] != 1
        {
            return Err(
                "E_PERMISSION: a study or unbound architecture is not a full initial acquisition".into(),
            );
        }
        let fields = [
            "width",
            "depth",
            "heads",
            "latent_channels",
            "context_width",
            "vocabulary",
            "window",
            "memory_slots",
            "input_channels",
            "sample_rate",
            "region_classes",
            "instances",
            "landmarks",
            "source_audio_channels",
        ];
        for k in fields {
            if positive(spec, k)? > 1 << 20 {
                return Err("E_LIMIT: architecture extent".into());
            }
        }
        if spec.as_object().is_none_or(|m| m.len() != fields.len() + 3)
            || positive(spec, "width")? % positive(spec, "heads")? != 0
            || positive(spec, "width")? % 2 != 0
            || positive(spec, "depth")? > 4096
        {
            return Err("E_MODEL: incompatible owned architecture".into());
        }
        numbers(&spec["codec_widths"])?;
        let shapes = &arch["parameters"];
        let catalog = shapes
            .as_object()
            .filter(|m| !m.is_empty() && m.len() as u64 <= b.limits.memory_bytes/4096)
            .ok_or("E_MODEL: exact slot catalog")?;
        let mapping = src["parameterNames"]
            .as_object()
            .filter(|m| m.len() == catalog.len())
            .ok_or("E_MODEL: canonical slot map")?;
        let mut names = BTreeMap::new();
        for (wire, desc) in catalog {
            b.charge(wire.len() as u64 + 1, 0)?;
            let slot = mapping
                .get(wire)
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty() && s.len() <= 1024)
                .ok_or("E_MODEL: unresolved canonical slot")?;
            if wire.strip_prefix("parameter/").unwrap_or(wire) != slot
                || names.insert(slot, wire.as_str()).is_some()
                || desc["dtype"] != "f32le"
                || desc["trainable"] != true
            {
                return Err("E_MODEL: aliased, frozen or invalid model slot".into());
            }
        }
        let spec_digest = format!("{:x}", Sha256::digest(serde_json::to_vec(spec)?));
        if recognition_2d && names.keys().any(|name| name.starts_with("depth.") || name.starts_with("variance.")) {
            return Err("E_MODEL: observed 2D E08 cannot retain unacquired depth or uncertainty parameters".into());
        }
        Ok(Self {
            profile,
            recognition_2d,
            voice_suffix,
            voice_mixed_codec,
            spoken_performance:super::storage::spoken_performance_options(src)?,
            spec,
            image_profile:&src["imageProfile"],
            creator_obligations:if profile=="E09"{
                if src["creatorProfile"].get("induction_obligation_width").is_some(){
                    positive(&src["creatorProfile"],"induction_obligation_width")?
                }else{positive(spec,"context_width")?}
            }else{0},
            spec_digest,
            names,
            shapes,
        })
    }
    fn n(&self, name: &str) -> u64 {
        self.spec[name].as_u64().unwrap_or(0)
    }
}

struct Path<'a> {
    edges: BTreeSet<&'a str>,
    shape: Vec<u64>,
}

impl Path<'_> {
    fn need(&self, first: &str) -> Result<()> {
        if self.edges.contains(first) {
            Ok(())
        } else {
            Err(format!("E_MODEL: missing connected evidence or edge {first}").into())
        }
    }
    fn slot(&self, model: &Model<'_>, name: &str) -> Result<()> {
        self.need(
            model
                .names
                .get(name)
                .ok_or_else(|| format!("E_MODEL: missing owned parameter {name}"))?,
        )
    }
    // Generic graph validation checks each tensor against the lowered graph.
    // These are the independent dimensions of the owned sequence and intent
    // encoders, from networks.py. A self-consistent smaller graph cannot omit
    // a block, substitute another head or present an arbitrary shape catalog.
    fn tensor(&self, m: &Model<'_>, name: &str, expected: &[u64]) -> Result<()> {
        self.slot(m, name)?;
        if numbers(&m.shapes[m.names[name]]["shape"])? != expected {
            return Err(
                format!("E_MODEL: acquired slot differs from owned architecture: {name}").into(),
            );
        }
        Ok(())
    }
    fn attention(&self, m: &Model<'_>, base: &str, width: u64, context: u64) -> Result<()> {
        for (port, n) in [("q", width), ("k", context), ("v", context), ("out", width)] {
            self.tensor(m, &format!("{base}.{port}.weight"), &[width, n])?;
        }
        Ok(())
    }
    fn gated(&self, m: &Model<'_>, base: &str, width: u64) -> Result<()> {
        let hidden = (width * 8 / 3).div_ceil(64) * 64;
        for branch in ["up", "gate"] {
            self.tensor(m, &format!("{base}.{branch}.weight"), &[hidden, width])?;
        }
        self.tensor(m, &format!("{base}.down.weight"), &[width, hidden])
    }
    fn blocks(&self, m: &Model<'_>, prefix: &str, b: &mut Budget<'_>) -> Result<()> {
        let width = m.n("width");
        for i in 0..m.n("depth") {
            b.charge(14, 0)?;
            let base = format!("{prefix}blocks.{i}");
            for norm in 0..3 {
                self.tensor(m, &format!("{base}.norms.{norm}.weight"), &[width])?;
            }
            self.attention(m, &format!("{base}.self_attention"), width, width)?;
            self.attention(
                m,
                &format!("{base}.native_attention"),
                width,
                m.n("context_width"),
            )?;
            self.gated(m, &format!("{base}.ff"), width)?;
        }
        Ok(())
    }
    fn hidden(&self, m: &Model<'_>, root: &str, b: &mut Budget<'_>) -> Result<()> {
        let base = prefix(root, "");
        self.tensor(
            m,
            &format!("{base}tokens.weight"),
            &[m.n("vocabulary"), m.n("width")],
        )?;
        self.tensor(m, &format!("{base}norm.weight"), &[m.n("width")])?;
        self.blocks(m, &base, b)
    }
    fn intent(&self, m: &Model<'_>, b: &mut Budget<'_>) -> Result<()> {
        let width = m.n("context_width");
        self.tensor(m, "intent.tokens.weight", &[m.n("vocabulary"), width])?;
        for i in 0..4 {
            b.charge(8, 0)?;
            self.tensor(m, &format!("intent.norms.{i}.weight"), &[width])?;
            self.attention(m, &format!("intent.attention.{i}"), width, width)?;
            self.gated(m, &format!("intent.ff.{i}"), width)?;
        }
        Ok(())
    }
    fn extent(&self, rank: usize, axis: usize, n: u64) -> Result<()> {
        if self.shape.len() != rank || self.shape.get(axis) != Some(&n) {
            return Err("E_MODEL: acquired head shape differs from its owned architecture".into());
        }
        Ok(())
    }
    fn construction(&self, m: &Model<'_>, g: &Value) -> Result<()> {
        for field in ["labels", "fields", "adjacency", "valid"] {
            self.need(field)?;
        }
        let inputs = &g["inputs"];
        let [batch, nodes, _]: [u64; 3] = numbers(&inputs["labels"]["shape"])?
            .as_slice()
            .try_into()
            .map_err(|_| "E_MODEL: construction labels")?;
        if inputs["fields"]["shape"] != json!([batch, nodes, 16])
            || inputs["adjacency"]["shape"] != json!([batch, nodes, nodes])
            || inputs["valid"]["shape"] != json!([batch, nodes])
        {
            return Err("E_MODEL: invalid native construction support".into());
        }
        for slot in [
            "construction.tokens.weight",
            "construction.numeric.0.weight",
            "construction.numeric.2.weight",
            "construction.edge.3.weight",
            "construction.graph.3.v.weight",
            "construction.ff.3.down.weight",
        ] {
            self.slot(m, slot)?;
        }
        Ok(())
    }
}

// One graph may carry several independently supervised outputs. Visit its
// actual dependencies backward; a slot elsewhere on an unrelated head cannot
// satisfy this role. Generic owned_graph admission already enforces topological
// order, operator shapes, input boundaries and declaration equality.
struct Graph<'a, 'b> {
    model: &'b Model<'a>,
    program: &'a Value,
    stage: &'b Value,
    reached: BTreeSet<&'a str>,
    heads: BTreeSet<&'a str>,
}

impl<'a> Graph<'a, '_> {
    fn path(&self, port: &str, b: &mut Budget<'_>) -> Result<Path<'a>> {
        let out = text(&self.program["outputs"], port)?;
        let mut edges = BTreeSet::from([out]);
        let mut shape = None;
        for node in self.program["nodes"]
            .as_array()
            .ok_or("E_MODEL: owned graph nodes")?
            .iter()
            .rev()
        {
            b.charge(1, 0)?;
            let id = text(node, "id")?;
            if !edges.contains(id) {
                continue;
            }
            if id == out {
                shape = Some(numbers(&node["shape"])?);
            }
            let inputs = node["inputs"].as_array().ok_or("E_MODEL: graph adjacency")?;
            b.charge(inputs.len() as u64, 0)?;
            for input in inputs {
                edges.insert(input.as_str().ok_or("E_TYPE: graph edge")?);
            }
        }
        if self.program["inputs"]
            .as_object()
            .is_none_or(|m| !m.keys().any(|k| edges.contains(k.as_str())))
        {
            return Err("E_MODEL: prediction has no actual input path".into());
        }
        Ok(Path {
            edges,
            shape: shape.ok_or("E_MODEL: a direct input is not a learned prediction")?,
        })
    }
    fn head(&mut self, port: &str, kind: &str, slot: &str, b: &mut Budget<'_>) -> Result<Path<'a>> {
        let loss = self.stage["objectives"]
            .as_array()
            .ok_or("E_MODEL: signed curriculum objectives")?
            .iter()
            .find(|obj| obj["output"] == port && obj["kind"] == kind)
            .ok_or_else(|| format!("E_MODEL: missing {port} {kind} loss"))?;
        let path = self.path(port, b)?;
        if kind == "cross_entropy" && loss["class_axis"].as_u64() != Some(path.shape.len() as u64 - 1) {
            return Err("E_MODEL: wrong classification axis".into());
        }
        if port != "reconstruction"
            && self.stage["inputs"]
                .as_object()
                .is_some_and(|inputs| inputs.values().any(|v| *v == loss["target"]))
        {
            return Err("E_EVIDENCE: direct prediction input aliases its target".into());
        }
        let key = *self
            .model
            .names
            .get(slot)
            .ok_or_else(|| format!("E_MODEL: missing owned head {slot}"))?;
        path.need(key)?;
        self.heads.insert(key);
        Ok(path)
    }
    fn sequence(&mut self, root: &str, b: &mut Budget<'_>) -> Result<Path<'a>> {
        let m = self.model;
        let base = prefix(root, "");
        let p = self.head("logits", "cross_entropy", &format!("{base}logits.weight"), b)?;
        p.extent(3, 2, m.n("vocabulary"))?;
        p.hidden(m, root, b)?;
        p.tensor(
            m,
            &format!("{base}logits.weight"),
            &[m.n("vocabulary"), m.n("width")],
        )?;
        Ok(p)
    }
    fn role(&mut self, c: &str, record: &Value, plan: Triple, b: &mut Budget<'_>) -> Result<()> {
        let m = self.model;
        let g = self.program;
        let (objective, root, media) = plan;
        observed_fields_versioned(m.profile,c,self.stage,m.voice_suffix,m.voice_mixed_codec)?;
        let entry = match objective {
            "flow" => "media.velocity",
            "edit-localization" => "visual.edit-localization",
            "voice-alignment" => "voice.alignment",
            "voice-performance" => "voice.performance",
            "writing-entailment" => "writing.entailment",
            "speech-transcription" => "sequence",
            other => other,
        };
        if g["entry"] != entry || g["owned_architecture"] != m.spec_digest {
            return Err(format!("E_MODEL: {c} does not select the owned {entry} architecture").into());
        }
        let dims = match m.profile {
            "E04" => 5,
            "E05" | "E06" => 3,
            _ => 4,
        };
        let levels = numbers(&m.spec["codec_widths"])?.len();
        let channels = if media == "surface_texture" {
            4
        } else {
            m.n("input_channels")
        };
        let p = match objective {
            "sequence" | "speech-transcription" => self.sequence(root, b)?,
            "creator" => {
                let main = self.sequence("program", b)?;
                for (port, slot, columns) in [
                    ("family", "family.weight", 16),
                    ("obligations", "obligation.weight", m.creator_obligations),
                    ("parameters", "parameter.weight", 8),
                    ("resource_prediction", "cost.weight", 3),
                ] {
                    self.head(
                        port,
                        if port == "family" { "cross_entropy" } else { "mse" },
                        slot,
                        b,
                    )?
                    .extent(3, 2, columns)?;
                }
                main
            }
            "geometry" => {
                let main = self.sequence("program", b)?;
                for (name, width) in [
                    ("coordinates", 3),
                    ("normals", 3),
                    ("uv", 2),
                    ("material", 12),
                    ("joint", 16),
                ] {
                    self.head(name, "mse", &format!("{name}.weight"), b)?
                        .extent(3, 2, width)?;
                }
                let faces = self.head("vertex_pointer", "cross_entropy", "pointer_query.weight", b)?;
                faces.need("vertices")?;
                faces.slot(m, "vertex_encoding.2.weight")?;
                faces.extent(4, 2, 3)?;
                if g["inputs"]["vertices"]["shape"][1] != faces.shape[3] {
                    return Err("E_MODEL: pointer bank extent".into());
                }
                main
            }
            "perception" => {
                let mask =
                    self.head("mask_logits", "binary_cross_entropy", "mask_embedding.weight", b)?;
                mask.extent(4, 1, m.n("instances"))?;
                mask.need("image")?;
                mask.tensor(m, "queries", &[m.n("instances"), m.n("width")])?;
                mask.blocks(m, "", b)?;
                mask.slot(m, "stages.0.0.weight")?;
                let classes = self.head("class_logits", "cross_entropy", "classification.weight", b)?;
                classes.extent(3, 2, m.n("region_classes") + 1)?;
                classes.extent(3, 1, m.n("instances"))?;
                // Sparse known/unknown annotations must retain their own
                // validity. Unknown is never inferred from a missing label.
                self.head("knownness", "binary_cross_entropy", "knownness.weight", b)?
                    .extent(2, 1, m.n("instances"))?;
                if !self.valid("knownness") {
                    return Err("E_EVIDENCE: independently observed knownness support".into());
                }
                for (port, slot) in [
                    ("boxes", "box.weight"),
                    ("landmarks", "landmarks.weight"),
                    ("variance", "variance.weight"),
                    ("relative_inverse_depth", "depth.weight"),
                    ("depth_variance", "depth.weight"),
                ] {
                    if m.recognition_2d && matches!(port, "variance" | "relative_inverse_depth" | "depth_variance") {
                        if g["outputs"].get(port).is_some() {
                            return Err("E_MODEL: unmeasured E08 output must remain unavailable".into());
                        }
                        continue;
                    }
                    self.path(port, b)?.slot(m, slot)?;
                }
                mask
            }
            "codec" => {
                let decoder = prefix(media, &format!("codec.decoder.{}.weight", 2 * levels));
                let main = self.head("reconstruction", "l1", &decoder, b)?;
                main.need("media")?;
                main.extent(dims, 1, channels)?;
                main.slot(m, &prefix(media, "codec.encoder.0.weight"))?;
                main.slot(m, &prefix(media, "codec.decoder.0.weight"))?;
                if numbers(&g["inputs"]["media"]["shape"])? != main.shape {
                    return Err("E_MODEL: codec output differs from original extent".into());
                }
                main
            }
            "flow" => {
                let output = prefix(media, "output.weight");
                let main = self.head("velocity", "mse", &output, b)?;
                main.extent(dims, 1, m.n("latent_channels"))?;
                for input in ["state", "time"] {
                    main.need(input)?;
                }
                if numbers(&g["inputs"]["state"]["shape"])? != main.shape {
                    return Err("E_MODEL: actual flow state extent".into());
                }
                for suffix in [
                    "input.weight",
                    "time.0.weight",
                    "blocks.0.native.v.weight",
                    "output_norm.weight",
                ] {
                    main.slot(m, &prefix(media, suffix))?;
                }
                if m.profile == "E05" {
                    main.need("score_tokens")?;
                    main.slot(m, "structure.tokens.weight")?;
                    main.slot(m, "score_context.weight")?;
                }
                if c == "audio-continuation" {
                    let prefix = positive(record, "audio_prefix_samples")?;
                    let n = g["inputs"]["media"]["shape"][2]
                        .as_u64()
                        .ok_or("E_MODEL: prefix extent")?;
                    if prefix > n.saturating_sub(2) {
                        return Err("E_MODEL: missing prefix boundary".into());
                    }
                    main.need("media")?;
                    main.slot(m, "audio.source.weight")?;
                    main.slot(m, "audio.codec.encoder.0.weight")?;
                    self.head("retained_prefix", "l1", &output, b)?
                        .extent(3, 2, prefix)?;
                    self.head("splice_delta", "l1", &output, b)?.extent(3, 2, 3)?;
                }
                main
            }
            "voice-alignment" => {
                let main = self.head("logits", "ctc", "alignment_logits.weight", b)?;
                main.extent(3, 2, m.n("vocabulary"))?;
                main.need("media")?;
                main.tensor(m, "alignment_logits.weight", &[
                    m.n("vocabulary"), numbers(&m.spec["codec_widths"])?[levels - 1],
                ])?;
                if !self.losses()?.iter().any(|o| {
                    o["kind"] == "ctc" && o["output"] == "logits" && o["target"] == "/ctcLabels"
                }) {
                    return Err(
                        "E_MODEL: explicit packed phoneme and length observation required".into()
                    );
                }
                main
            }
            "voice-performance" => {
                let main = self.head("acoustic", "mse", "acoustic.weight", b)?;
                main.extent(3, 2, m.n("context_width"))?;
                let spoken=if self.stage["name"]=="stage-9"{
                    Some(m.spoken_performance.ok_or("E_SCOPE: independent spoken performance stage")?)
                }else{None};
                if spoken.is_none(){self.head("note_delta", "l1", "note_pitch_delta.weight", b)?;}
                self.head("duration", "l1", "duration.weight", b)?;
                if spoken.is_none_or(|(pitch,_)|pitch){self.head("hz", "l1", "pitch.weight", b)?;}
                self.head("voiced_logits", "binary_cross_entropy", "pitch.weight", b)?;
                self.head("effort_logits", "binary_cross_entropy", "effort.weight", b)?;
                if spoken.is_none_or(|(_,register)|register){
                    self.head("register_logits", "cross_entropy", "register.weight", b)?
                        .extent(3, 2, m.n("region_classes"))?;
                }
                if let Some((pitch,register))=spoken{
                    let objectives=self.losses()?;
                    if objectives.len()!=4+usize::from(pitch)+usize::from(register)||objectives.iter().any(|r|r["output"]=="note_delta"){
                        return Err("E_EVIDENCE: only supported non-score spoken objectives".into())
                    }
                }
                main
            }
            "writing-entailment" => {
                let main = self.head("logits", "cross_entropy", "statement_truth.weight", b)?;
                main.extent(2, 1, 3)?;
                main.hidden(m, "entailment", b)?;
                main.tensor(m, "statement_truth.weight", &[3, m.n("width")])?;
                main.tensor(m, "statement_truth.bias", &[3])?;
                main
            }
            "edit-localization" => {
                let main = self.head("logits", "binary_cross_entropy", "edit.up.0.weight", b)?;
                main.extent(4, 1, 1)?;
                main.need("image")?;
                main.blocks(m, "edit.", b)?;
                if !self.valid("logits") {
                    return Err("E_EVIDENCE: edit-region validity required".into());
                }
                main
            }
            _ => return Err("E_MODEL: unknown native objective".into()),
        };
        if m.profile == "E03" {
            self.geometry(c, &p, b)?;
        }
        if m.profile == "E04" {
            self.animation(c, &p, b)?;
        } else if matches!(m.profile, "E01" | "E02") {
            self.image(c, &p, b)?;
        }
        if m.profile == "E08" {
            self.recognition(c, &p, b)?;
        }
        if m.profile == "E09" {
            self.creator(c, &p, b)?;
        }
        if record["requires_native_construction"] == true || c == "source-geometry" {
            p.construction(m, g)?;
        }
        // The same planner/revision weights serve distinct user operations.
        // Each acquired operation must actually consume its own evidence,
        // never just relabel another path that happens to share a decoder.
        if m.profile == "E07" {
            p.intent(m, b)?;
            p.need(if c == "semantic-entailment" {
                "statement_tokens"
            } else {
                "tokens"
            })?;
            if c != "duplex-semantic-parser" {
                p.need("brief_tokens")?;
            }
            if matches!(c, "language-realization" | "semantic-entailment") {
                p.need("plan_tokens")?;
                p.hidden(m, "planner", b)?;
                p.tensor(
                    m,
                    "planner.state_projection.weight",
                    &[m.n("context_width"), m.n("width")],
                )?;
            }
        }
        if m.profile == "E06" {
            match objective {
                "voice-alignment" | "speech-transcription" => {
                    let widths = numbers(&m.spec["codec_widths"])?;
                    let mut incoming = m.n("input_channels");
                    let media = numbers(&g["inputs"]["media"]["shape"])?;
                    if media.len() != 3 || media[1] != incoming {
                        return Err("E_MODEL: Voice acoustic input topology".into());
                    }
                    let mut frames = media[2];
                    for (i, width) in widths.iter().enumerate() {
                        p.tensor(m, &format!("alignment_features.{}.weight", 2 * i), &[*width, incoming, 9])?;
                        incoming = *width;
                        frames = frames.div_ceil(4);
                    }
                    if objective == "voice-alignment" {
                        p.extent(3, 1, frames)?;
                    } else {
                        p.need("tokens")?;
                        p.need("speech_mask")?;
                        p.tensor(m, "transcription_context.weight", &[m.n("context_width"), incoming])?;
                        if g["inputs"]["speech_mask"]["shape"] != json!([media[0], 1, 1, frames]) {
                            return Err("E_MODEL: Voice transcription mask is not on the feature clock".into());
                        }
                    }
                }
                "sequence" => {
                    p.need("tokens")?;
                    p.need("brief_tokens")?;
                    p.intent(m, b)?;
                }
                "flow" | "voice-performance" => {
                    p.need("brief_tokens")?;
                    p.intent(m, b)?;
                    p.need("phones")?;
                    p.hidden(m, "linguistic", b)?;
                    if objective == "flow" {
                        for port in ["identity", "start", "end", "source"] {
                            p.need(port)?;
                        }
                        for key in ["performance_controls", "timeline_controls", "identity_controls",
                                    "expression_controls", "waveform.source"] {
                            p.slot(m, &format!("{key}.weight"))?;
                        }
                    }
                }
                _ => {}
            }
        }
        if m.profile == "E05" && objective != "codec" {
            p.need("brief_tokens")?;
            p.intent(m, b)?;
            if objective == "flow" {
                p.hidden(m, "structure", b)?;
                p.tensor(m, "score_context.weight", &[m.n("context_width"), m.n("width")])?;
            }
        }
        match c {
            "sound-structure" => p.need("tokens")?,
            "long-form-sound" => p.need("form")?,
            "discourse-revision" => p.need("prior_plan")?,
            "document-revision" | "duplex-semantic-parser" => p.need("source_text")?,
            "semantic-repair" => {
                p.need("source_text")?;
                p.need("conflict")?;
            }
            "surface-flow" => {
                p.need("material")?;
                p.tensor(m, "material_context.weight", &[m.n("context_width"), 12])?;
            }
            "reference-correspondence" | "reference-reconstruction" => {
                p.need("reference_images")?;
                p.slot(m, "reference_projection.weight")?;
            }
            "solid-depth-construction" => {
                p.need("depth_images")?;
                p.need("depth_valid")?;
                p.slot(m, "depth_projection.weight")?;
                let dims = numbers(&g["inputs"]["depth_images"]["shape"])?;
                if dims.len() != 5
                    || dims[2] != 6
                    || g["inputs"]["depth_valid"]["shape"] != json!([dims[0], dims[1]])
                    || g["inputs"].get("depth_heldout").is_some()
                {
                    return Err("E_EVIDENCE: six-channel fit-only depth observations".into());
                }
            }
            "radiometric-inverse" => {
                p.need("reference_images")?;
                p.need("reference_valid")?;
                p.slot(m, "radiance_source_context.weight")?;
            }
            "artwork-correspondence" => {
                p.need("media")?;
                p.slot(m, "artwork_source_context.weight")?;
            }
            "source-image" | "source-audio" | "source-video" => {
                p.need("media")?;
                p.slot(m, &format!("{}_source.project.weight", &c[7..]))?;
            }
            "native-observation" | "observation-correction" => {
                p.need("image")?;
                p.slot(m, "evidence_context.weight")?;
            }
            "speech-transcription" => {
                p.need("media")?;
                p.slot(m, "transcription_context.weight")?;
            }
            _ => {}
        }
        Ok(())
    }
    fn losses(&self) -> Result<&[Value]> {
        self.stage["objectives"]
            .as_array()
            .filter(|v| !v.is_empty())
            .map(Vec::as_slice)
            .ok_or_else(|| "E_MODEL: actual stage losses".into())
    }
    fn valid(&self, port: &str) -> bool {
        self.losses().is_ok_and(|losses| {
            losses.iter().any(|o| {
                o["output"] == port && o["validity"].is_string() && o["validity"] != o["target"]
            })
        })
    }
    fn collect(&mut self, b: &mut Budget<'_>) -> Result<()> {
        for objective in self.stage["objectives"]
            .as_array()
            .ok_or("E_MODEL: actual curriculum")?
        {
            let path = self.path(text(objective, "output")?, b)?;
            self.reached.extend(
                path.edges
                    .into_iter()
                    .filter(|k| self.program["parameters"].get(*k).is_some()),
            );
        }
        Ok(())
    }
}
fn prefix(root: &str, key: &str) -> String {
    if root.is_empty() {
        key.to_owned()
    } else {
        format!("{root}.{key}")
    }
}
fn keys(v: &Value) -> Result<BTreeSet<&str>> {
    let rows = v
        .as_array()
        .filter(|v| !v.is_empty())
        .ok_or("E_EVIDENCE: missing acquisition receipt set")?;
    let values = rows
        .iter()
        .map(|r| r.as_str().ok_or("E_TYPE: receipt identity"))
        .collect::<std::result::Result<BTreeSet<_>, _>>()?;
    if values.len() != rows.len() {
        return Err("E_INTEGRITY: duplicate acquisition identity".into());
    }
    Ok(values)
}

struct Record<'a> {
    digest: String,
    visits: u64,
    evidence: BTreeSet<&'a str>,
}

// storage::check_catalog has independently derived the exact weighted
// cursor set and checked the final retained observation. Only consumed
// samples can appear in the optimizer lineage, never the unvisited tail.
fn observed<'a>(
    request: &'a Value,
    proof: &Value,
    stage: &Value,
    b: &mut Budget<'_>,
) -> Result<Record<'a>> {
    let name = text(stage, "name")?;
    let visits = positive(&proof["checkpoint"]["cursors"], name)?;
    let mut evidence = BTreeSet::new();
    let mut seen = 0;
    for sample in request["samples"]
        .as_array()
        .ok_or("E_EVIDENCE: signed samples")?
    {
        b.charge(1, 0)?;
        if sample["stage"] == name {
            if seen >= visits {
                return Err("E_EVIDENCE: selected sample was not consumed by its stage".into());
            }
            evidence.extend(keys(&sample["evidence"])?);
            seen += 1;
        }
    }
    if evidence.is_empty() {
        return Err("E_EVIDENCE: required component has no consumed evidence".into());
    }
    let id = crate::owned_training::objective_identity(stage,crate::owned_training::response_spec(&proof["refinementBase"]["capacityMigration"]));
    let digest =
        operative::digest_metered("native-acquisition-objectives", &id, &mut |n| b.charge(n, 0))?;
    Ok(Record {
        digest,
        visits,
        evidence,
    })
}

fn confirm(row: &Value, reachable: u128, records: &[Record<'_>], b: &mut Budget<'_>) -> Result<()> {
    confirm_refined(row,reachable,records,&Value::Null,b)
}
fn confirm_refined(row: &Value, reachable: u128, records: &[Record<'_>], base:&Value, b: &mut Budget<'_>) -> Result<()> {
    let lineage = &row["acquisition"];
    let mut updates = 0u64;
    let mut evidence = BTreeSet::new();
    let mut objectives = BTreeSet::new();
    for (i, record) in records.iter().enumerate() {
        if reachable & (1u128 << i) == 0 {
            continue;
        }
        b.charge(record.evidence.len() as u64 + 1, 0)?;
        updates = updates.checked_add(record.visits).ok_or("E_LIMIT: updates")?;
        evidence.extend(record.evidence.iter().copied());
        objectives.insert(record.digest.as_str());
    }
    if updates==0{return Err("E_INCOMPLETE: refinement must actually visit each selected parameter".into());}
    if base["origin"]=="initialized-component/1"{
        // check_catalog proves that this identity belongs to the independently
        // reconstructed expansion and starts with an empty acquisition origin.
        if base["step"]!=0||base["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]}){
            return Err("E_INTEGRITY: newly allocated component learning origin".into())
        }
    }else if !base.is_null(){
        let inherited=base["step"].as_u64().filter(|n|*n>0||base["priorUpdates"].as_u64().unwrap_or(0)>0).ok_or("E_INTEGRITY: inherited optimizer clock")?;
        if base["acquisition"]["updates"]!=inherited{return Err("E_INTEGRITY: inherited update lineage".into());}
        updates=updates.checked_add(inherited).ok_or("E_LIMIT: cumulative parameter updates")?;
        evidence.extend(keys(&base["acquisition"]["evidence"])?);
        objectives.extend(keys(&base["acquisition"]["objectives"])?);
    }
    if lineage["updates"] != updates
        || row["step"] != updates
        || keys(&lineage["objectives"])? != objectives
        || keys(&lineage["evidence"])? != evidence
    {
        return Err(
            "E_INTEGRITY: parameter update count, objective or consumed original lineage differs".into(),
        );
    }
    Ok(())
}

pub(super) fn admit(request: &Value, proof: &Value, b: &mut Budget<'_>) -> Result<()> {
    let checked = super::admit(request, b)?;
    super::storage::check_catalog(proof, request)?;
    admit_checked(request, proof, b, &checked.recipe)
}

/// Internal assembly boundary. The caller retains the exact V2 proof after
/// the ordinary authenticated stored-page / catalog checks. Never concatenate
/// separate optimizer receipts. A successful check is not independent release.
pub(super) fn admit_checked(
    request: &Value,
    proof: &Value,
    b: &mut Budget<'_>,
    recipe: &Value,
) -> Result<()> {
    b.check()?;
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let model = Model::read(arch, b)?;
    if model.spoken_performance.is_some(){
        if super::storage::verify_spoken_performance(request,b)?!=model.spoken_performance{return Err("E_EVIDENCE: exact spoken performance course".into())}
    }
    let roster = required(model.profile)?;
    if model.profile == "E03" {
        geometry::profile(arch, &model)?;
    }
    if model.profile == "E04" {
        animation::profile(arch, &model)?;
    } else if matches!(model.profile, "E01" | "E02") {
        image::profile(arch, &model, b)?;
    }
    if model.profile == "E09" {
        creator::profile(arch, &model)?;
    }
    let saved = &proof["checkpoint"];
    let authority = &request["authority"];
    if request["schema"] != super::storage::DOMAIN
        || proof["schema"] != super::storage::RECEIPT
        || request["profile"] != model.profile
        || proof["profile"] != request["profile"]
        || proof["job"] != request["job"]
        || authority["partition"] != "construction"
        || authority["sealedTruth"] != false
        || authority["learningAllowed"] != true
        || proof["complete"] != true
        || proof["acquisitionPerformed"] != true
        || proof["gradientMovement"] != true
        || proof["storage"] != "native-spans"
        || proof["maximumStorageBytes"] != authority["maximumStorageBytes"]
        || [
            "accepted",
            "qualityVerified",
            "packageCreated",
            "sealedTruthConsumed",
            "canonicalWrite",
        ]
        .iter()
        .any(|k| proof[*k] != false)
        || !pin(&proof["requestSha256"])
        || proof["requestSha256"] != proof["sourceRevision"]
        || saved["sourceRevision"] != proof["requestSha256"]
        || saved["step"] != recipe["steps"]
        || saved["recipe"]
            != operative::digest_metered("native-acquisition-recipe", recipe, &mut |n| b.charge(n, 0))?
    {
        return Err("E_PERMISSION: one completed, unsealed, exact native acquisition required".into());
    }
    let schedule = recipe["stages"]
        .as_array()
        .filter(|a| a.len() >= roster.len() && a.len() <= 128)
        .ok_or("E_INCOMPLETE: complete derivative curriculum required")?;
    let plans = source["acquisitionComponents"]
        .as_array()
        .filter(|a| a.len() == schedule.len())
        .ok_or("E_MODEL: one owned plan per signed curriculum stage")?;
    let catalog = arch["parameters"]
        .as_object()
        .ok_or("E_MODEL: parameter catalog")?;
    let exclusive=recipe.get("exclusiveParameters").map(keys).transpose()?;
    let actual=if let Some(selected)=&exclusive{
        let delta=keys(&proof["refinementMovedParameters"])?;
        if delta.is_empty()||!delta.is_subset(selected){return Err("E_EVIDENCE: focused parameter movement required".into())}
        Some(delta)
    }else{None};
    let moved = keys(&proof["movedParameters"])?;
    if moved.iter().any(|k| !catalog.contains_key(*k))
        || keys(&proof["changedParameters"])?
            .iter()
            .any(|k| !catalog.contains_key(*k))
    {
        return Err("E_MODEL: unknown parameter update".into());
    }
    let mut components = BTreeSet::new();
    let mut entries = BTreeMap::new();
    let mut reached = BTreeMap::<&str, u128>::new();
    let mut records = Vec::new();
    for (index, (stage, plan)) in schedule.iter().zip(plans).enumerate() {
        b.branch()?;
        let c = text(stage, "corpus")?;
        let name = text(stage, "graph")?;
        if !roster.contains(&c) || entries.insert(name, c).is_some_and(|prior| prior != c) {
            return Err("E_MODEL: foreign component or aliased role entry".into());
        }
        let triple = descriptor(model.profile, c, plan)?;
        let mut graph = Graph {
            model: &model,
            program: &arch["programs"][name],
            stage,
            reached: BTreeSet::new(),
            heads: BTreeSet::new(),
        };
        graph.role(c, plan, triple, b)?;
        graph.collect(b)?;
        // The acquired shared prediction projection can remain byte-for-byte
        // unchanged while a neutral specialist on its actual supervised
        // dependency path learns. Check reachable, signed evolution weights,
        // not an unrelated parameter counter or an unconnected extra tensor.
        let neutral=source["nativeEvolution"]["schema"]==super::architecture_growth::RECORD&&
            source["nativeEvolution"]["behaviorAtInitialization"]=="residual-identity-over-finite-operands";
        let on_specialist_path=|changes:&BTreeSet<&str>|neutral&&changes.iter().any(|key|
            key.starts_with("parameter/evolution.")&&graph.reached.contains(key));
        if (recipe["refinementFocus"]==c||recipe["refinementGroup"].as_array().is_some_and(|v|v.iter().any(|role|role==c)))&&
            actual.as_ref().is_some_and(|delta|graph.heads.is_disjoint(delta)&&!on_specialist_path(delta)){
            return Err("E_EVIDENCE: selected prediction head or its actual specialist path did not change from its parent".into())
        }
        if graph.heads.is_disjoint(&moved)&&!on_specialist_path(&moved) {
            return Err(format!("E_EVIDENCE: {c} has no measured prediction-head movement").into());
        }
        for k in graph.reached {
            *reached.entry(k).or_default() |= 1u128 << index;
        }
        components.insert(c);
        records.push(observed(request, proof, stage, b)?);
    }
    let consumed = records
        .iter()
        .flat_map(|r| r.evidence.iter().copied())
        .collect::<BTreeSet<_>>();
    if consumed != keys(&authority["originals"])? {
        return Err("E_EVIDENCE: selected originals differ from consumed curriculum".into());
    }
    if components.len() != roster.len()
        || reached.len() != catalog.len()
        || request["samples"].as_array().is_none_or(|samples| {
            samples
                .iter()
                .any(|row| !schedule.iter().any(|s| s["name"] == row["stage"]))
        })
    {
        return Err("E_INCOMPLETE: missing component, orphan parameter or unbound sample".into());
    }
    let mut elements = 0u64;
    for (wire, desc) in catalog {
        b.charge(schedule.len() as u64 + 1, 0)?;
        let n = numbers(&desc["shape"])?
            .into_iter()
            .try_fold(1u64, u64::checked_mul)
            .ok_or("E_LIMIT: parameter size")?;
        elements = elements.checked_add(n).ok_or("E_LIMIT: parameter extent")?;
        let row = &saved["parameters"][wire];
        if row["tensor"]["shape"] != desc["shape"]
            || row["tensor"]["dtype"] != "f32le"
            || row["tensor"]["sha256"] != proof["tensorSha256"][wire]
            || !pin(&row["tensor"]["sha256"])
        {
            return Err("E_INTEGRITY: tensor shape, type or original digest changed".into());
        }
        if exclusive.as_ref().is_some_and(|keys|!keys.contains(wire.as_str())){
            let original=&proof["refinementBase"]["parameters"][wire];
            if row["step"]!=original["step"]||row["acquisition"]!=original["acquisition"]||
                row["tensor"]["sha256"]!=original["tensorSha256"]||row["first"]["sha256"]!=original["firstSha256"]||
                row["second"]["sha256"]!=original["secondSha256"]||!pin(&original["firstSha256"])||!pin(&original["secondSha256"]){
                return Err("E_INTEGRITY: frozen optimizer state or provenance changed".into())
            }
            continue
        }
        confirm_refined(
            row,
            *reached
                .get(wire.as_str())
                .ok_or("E_MODEL: unobserved parameter")?,
            &records,
            &super::recovery::optimizer_origin(proof)["parameters"][wire],
            b,
        )?;
    }
    if proof["parameterElements"] != elements {
        return Err("E_INTEGRITY: wrong learned tensor extent".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn only_owned_executables_have_an_initial_schedule() -> Result<()> {
        let mut count = 0;
        for (index, n) in [5, 6, 8, 7, 6, 9, 7, 4, 8].into_iter().enumerate() {
            let profile = format!("E{:02}", index + 1);
            let roster = required(&profile)?;
            assert_eq!(roster.len(), n);
            assert_eq!(roster.iter().collect::<BTreeSet<_>>().len(), n);
            for name in roster {
                assert!(!objective(&profile, name)?.0.is_empty());
                count += 1;
            }
        }
        assert_eq!(count, 60);
        for id in ["E00", "E10", "K02", "K07", "study"] {
            assert!(required(id).is_err());
        }
        assert!(objective("E08", "mask-study").is_err());
        Ok(())
    }

    #[test]
    fn shared_names_do_not_license_a_different_role_or_modality() -> Result<()> {
        let mut role = json!({"component":"native-conditioning","objective":"sequence","media_root":"",
            "sequence_root":"native_structure","requires_native_construction":true});
        descriptor("E03", "native-conditioning", &role)?;
        assert!(descriptor("E08", "native-conditioning", &role).is_err());
        role["sequence_root"] = json!("knowledge");
        descriptor("E08", "native-conditioning", &role)?;
        role["requires_native_construction"] = json!(false);
        assert!(descriptor("E08", "native-conditioning", &role).is_err());
        let mut audio = json!({"component":"audio-continuation","objective":"flow","media_root":"audio","sequence_root":""});
        assert!(descriptor("E05", "audio-continuation", &audio).is_err());
        audio["audio_prefix_samples"] = json!(2);
        descriptor("E05", "audio-continuation", &audio)?;
        let mislabeled = json!({"component":"source-video","objective":"sequence","sequence_root":"observation","media_root":"","observation_modality":"image"});
        assert!(descriptor("E09", "source-video", &mislabeled).is_err());
        Ok(())
    }

    #[test]
    fn role_ports_cannot_be_rebound_to_another_observation() -> Result<()> {
        let mut stage = json!({"inputs":{"prior_plan":"/prior_plan","brief_tokens":"/brief_tokens","tokens":"/tokens"},
            "objectives":[{"output":"logits","target":"/targets"}]});
        observed_fields("E07", "discourse-revision", &stage)?;
        stage["inputs"]["prior_plan"] = json!("/brief_tokens");
        assert!(observed_fields("E07", "discourse-revision", &stage).is_err());
        let mut codec = json!({"inputs":{"media":"/media"},"objectives":[{"output":"reconstruction","target":"/media"}]});
        let mut voice = json!({"inputs":{"media":"/media"},"objectives":[
            {"output":"logits","kind":"ctc","target":"/ctcLabels"}]});
        observed_fields("E06", "acoustic-alignment", &voice)?;
        voice["objectives"][0]["target"] = json!("/targets");
        assert!(observed_fields("E06", "acoustic-alignment", &voice).is_err());
        let mut pitch = json!({"inputs":{"phones":"/phones"},"objectives":[
            {"output":"hz","kind":"l1","target":"/log_hz","validity":"/voiced"}]});
        observed_fields("E06", "performance", &pitch)?;
        let old_flow=json!({"inputs":{"state":"/state"},"objectives":[{"output":"velocity","kind":"mse","target":"/target_velocity"}]});
        let mut new_flow=old_flow.clone();new_flow["objectives"][0]["validity"]=json!("/latent_valid");
        observed_fields("E06","waveform-flow",&old_flow)?;
        observed_fields_versioned("E06","waveform-flow",&new_flow,true,false)?;
        assert!(observed_fields("E06","waveform-flow",&new_flow).is_err());
        assert!(observed_fields_versioned("E06","waveform-flow",&old_flow,true,false).is_err());
        observed_fields("E06","waveform-codec",&codec)?;
        let mut mixed=codec.clone();mixed["objectives"][0]["validity"]=json!("/media_valid");
        observed_fields_versioned("E06","waveform-codec",&mixed,true,true)?;
        assert!(observed_fields("E06","waveform-codec",&mixed).is_err());
        assert!(observed_fields_versioned("E06","waveform-codec",&codec,true,true).is_err());
        pitch["objectives"][0]["validity"] = json!("/phone_valid");
        assert!(observed_fields("E06", "performance", &pitch).is_err());
        observed_fields("E05", "audio-codec", &codec)?;
        codec["objectives"][0]["target"] = json!("/prefix");
        assert!(observed_fields("E05", "audio-codec", &codec).is_err());
        Ok(())
    }

    #[test]
    fn unrelated_branches_cannot_furnish_acquired_coverage() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &stop);
        let model = Model {
            profile: "E08",
            recognition_2d: false,
            voice_suffix:false,
            voice_mixed_codec:false,
            spoken_performance:None,
            spec: &Value::Null,
            image_profile: &Value::Null,
            creator_obligations:0,
            spec_digest: String::new(),
            names: BTreeMap::new(),
            shapes: &Value::Null,
        };
        let g = json!({"inputs":{"tokens":{},"image":{}},"outputs":{"logits":"predicted","mask":"unused"},
            "parameters":{"parameter/knowledge":{},"parameter/mask":{}},
            "nodes":[{"id":"predicted","inputs":["tokens","parameter/knowledge"],"shape":[1,2,3]},
                     {"id":"unused","inputs":["image","parameter/mask"],"shape":[1,1,2,2]}]});
        let stage = json!({"objectives":[{"output":"logits"}]});
        let mut graph = Graph {
            model: &model,
            program: &g,
            stage: &stage,
            reached: BTreeSet::new(),
            heads: BTreeSet::new(),
        };
        graph.collect(&mut b)?;
        assert_eq!(graph.reached, BTreeSet::from(["parameter/knowledge"]));
        assert!(graph.path("logits", &mut b)?.need("image").is_err());
        stop.store(true, std::sync::atomic::Ordering::Release);
        assert!(graph.collect(&mut b).is_err());
        Ok(())
    }

    #[test]
    fn visits_cover_exactly_the_consumed_stage_samples() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &stop);
        let request = json!({"samples":[{"stage":"stage-0","evidence":["a"]},
            {"stage":"stage-1","evidence":["unrelated"]},{"stage":"stage-0","evidence":["b"]}]});
        let stage = json!({"name":"stage-0","graph":"revision","objectives":[]});
        let mut proof = json!({"checkpoint":{"cursors":{"stage-0":1}}});
        assert!(observed(&request, &proof, &stage, &mut b).is_err());
        proof["checkpoint"]["cursors"]["stage-0"] = json!(5);
        let selected = observed(&request, &proof, &stage, &mut b)?;
        assert_eq!(selected.visits, 5);
        assert_eq!(selected.evidence, BTreeSet::from(["a", "b"]));
        Ok(())
    }

    #[test]
    fn shared_parameters_require_every_consuming_objective() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &stop);
        let records = [
            Record {
                visits: 2,
                digest: "first".into(),
                evidence: BTreeSet::from(["a"]),
            },
            Record {
                visits: 1,
                digest: "second".into(),
                evidence: BTreeSet::from(["b"]),
            },
        ];
        let row = json!({"step":3,"acquisition":{"updates":3,"objectives":["second","first"],"evidence":["a","b"]}});
        confirm(&row, 3, &records, &mut b)?;
        assert!(confirm(&row, 1, &records, &mut b).is_err());
        for (k, v) in [
            ("objectives", json!(["first"])),
            ("updates", json!(2)),
            ("evidence", json!(["a", "a"])),
            ("evidence", json!(["a", "b", "other"])),
        ] {
            let mut changed = row.clone();
            changed["acquisition"][k] = v;
            assert!(confirm(&changed, 3, &records, &mut b).is_err());
        }
        Ok(())
    }
}
