//! Admission for the private one-original staging area. A user-approved
//! correction never grants access to any neighbouring file or machine package.
use super::{retain, review, tool_id, Correction, Features, Observation, Result};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::Path;
use unicode_segmentation::UnicodeSegmentation;

fn writing(path: &Path) -> Result<Observation> {
    let mut observation = Observation::default();
    let (mut sentences, mut paragraphs, mut words, mut dialogue) = (0u64, 0u64, 0u64, 0u64);
    for line in BufReader::new(File::open(path)?).lines() {
        let line = line?;
        if line.contains('\0') { return Err("Not a UTF-8 writing original".into()); }
        let text = line.trim();
        if text.is_empty() { continue; }
        paragraphs += 1;
        let is_dialogue = text.starts_with(['"', '“', '‘', '「', '『', '«', '—']);
        for sentence in text.unicode_sentences() {
            let mut last = None;
            let mut any = false;
            for token in sentence.unicode_words() {
                any = true;
                words += 1;
                if is_dialogue { dialogue += 1; }
                // Opaque uninterrupted runs do not become vocabulary entries.
                if token.len() > 256 { last = None; continue; }
                let word = token.to_lowercase();
                if let Some(previous) = last.replace(word.clone()) {
                    *observation.pairs.entry(previous).or_default().entry(word).or_default() += 1;
                }
            }
            if any { sentences += 1; }
        }
    }
    if words == 0 { return Err("No writing in this original".into()); }
    observation.features = Features::from([
        ("sentenceWords".into(), words as f64 / sentences as f64),
        ("paragraphWords".into(), words as f64 / paragraphs as f64),
        ("dialogue".into(), dialogue as f64 / words as f64),
    ]);
    Ok(observation)
}

fn creator(path: &Path) -> Result<Features> {
    // Open using the very same package and Knowledge validation as Run.
    let fields = crate::knowledge_run::read_fields(path)?;
    let target = fields["tool"].as_str().ok_or("Missing executable target")?;
    tool_id(target)?;
    let mut selected = Features::new();
    for field in [
        "width","height","fps","duration","durationSeconds","durationMs","bpm",
        "pitch","volume","speed","rate","roughness","metallic","scale",
        "sentenceWords","paragraphWords","voicePitch","syllablesPerSecond",
        "intensity","strength","saturation","contrast","smoothness",
    ] {
        if let Some(value) = fields[field].as_f64().filter(|v| v.is_finite()) {
            selected.insert(format!("{target}/{field}"), value);
        }
    }
    if selected.is_empty() {
        return Err("No supported numeric production settings in this Knowledge original".into());
    }
    Ok(selected)
}

fn animation(clock: &Value) -> Result<Features> {
    let n = clock["frames"].as_u64().filter(|n|*n >= 2).ok_or("No frame sequence")?;
    let span = clock["spanUs"].as_u64().filter(|n|*n > 0).ok_or("Missing original timestamps")?;
    let duration = clock["durationUs"].as_u64().filter(|n|*n >= span)
        .ok_or("Invalid video duration")?;
    let aspect = clock["aspect"].as_f64().filter(|n|*n > 0.).ok_or("Missing frame size")?;
    let mut result = Features::from([
        ("fps".into(), (n-1) as f64 * 1_000_000. / span as f64),
        ("duration".into(), duration as f64 / 1_000_000.),
        ("aspect".into(), aspect),
    ]);
    for key in ["motion", "panX"] {
        if let Some(value) = clock[key].as_f64() {
            if !(-1.0..=1.0).contains(&value) || (key == "motion" && value < 0.) {
                return Err("Invalid frame observation".into());
            }
            result.insert(key.into(), value);
        }
    }
    Ok(result)
}

fn measured(features: Features) -> Observation {
    Observation { features, ..Observation::default() }
}

pub(super) fn invoke(request: &Value) -> Result<Value> {
    let root = Path::new(request["root"].as_str().ok_or("Missing private storage")?);
    if root.canonicalize()? != root || root.file_name().and_then(|n|n.to_str()) != Some("knowledge-editions") {
        return Err("Invalid edition root".into());
    }
    if let Some(tool) = request["review"].as_str() { return review(root, tool); }
    let sha = request["sha"].as_str().filter(|s|s.len() == 64 &&
        s.bytes().all(|b|b.is_ascii_hexdigit() && !b.is_ascii_uppercase()))
        .ok_or("Missing original digest")?;
    let path = root.join("inbox").join(sha);
    if path.canonicalize()? != path || !path.is_file() {
        return Err("Original is unavailable".into());
    }
    let only = request["approvedFor"].as_str();
    if let Some(tool) = only { tool_id(tool)?; }
    let mut examples = Vec::<(String, Observation)>::new();
    let mut emit = |tool: &str, mut sample: Observation| -> Result<()> {
        if only.is_some_and(|target| target != tool) { return Ok(()); }
        if only.is_some() {
            let c: Correction = serde_json::from_value(request["approval"].clone())?;
            if (tool == "E08" && c.after.trim().is_empty())
                || (tool == "E07" && c.before.is_empty() != c.after.is_empty()) {
                return Err("Incomplete correction".into());
            }
            sample.correction = Some(c);
        }
        examples.push((tool.into(), sample));
        Ok(())
    };
    match request["kind"].as_str() {
        Some("image") => {
            let features = crate::knowledge_identify::visual_features(&path)?;
            for tool in ["E01","E02","E08"] {
                emit(tool, measured(features.clone()))?;
            }
        }
        Some("mesh") => emit("E03", measured(super::signals::mesh(&path)?))?,
        Some("video") => emit("E04", measured(animation(&request["clock"])?))?,
        Some("audio") => {
            let mut values = super::signals::audio(&path)?;
            let mut music = values.clone();
            music.remove("syllablesPerSecond");
            emit("E05", measured(music))?;
            values.remove("bpm");
            if only == Some("E06") || (values.get("voiced").copied().unwrap_or(0.) >= 0.25
                && values.get("pitch").is_some_and(|hz|(65.0..=410.0).contains(hz))
                && values.get("syllablesPerSecond").is_some_and(|s|(1.0..=9.0).contains(s))) {
                emit("E06", measured(values))?;
            }
        }
        Some("text") => emit("E07", writing(&path)?)?,
        Some("knowledge") => emit("E09", measured(creator(&path)?))?,
        _ => return Err("Unsupported original for native learning".into()),
    }
    if examples.is_empty() { return Err("No compatible learning target".into()); }
    // Rehash the staged bytes after decoding and before committing. A crash
    // between here and the Android checkpoint is safe to replay by SHA-256.
    let mut hash = Sha256::new();
    std::io::copy(&mut File::open(&path)?, &mut hash)?;
    if format!("{:x}", hash.finalize()) != sha { return Err("Original changed".into()); }
    let changed = retain(root, sha, &examples)?;
    Ok(json!({"tools":examples.into_iter().map(|e|e.0).collect::<Vec<_>>(), "updated":changed}))
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_com_asterion_nexus_NexusKnowledgeTrainingNative_invoke0(
    mut env: jni::JNIEnv, _:jni::objects::JObject, request: jni::objects::JString,
) -> jni::sys::jstring {
    use std::panic::{catch_unwind, AssertUnwindSafe};
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jni::sys::jstring> {
        crate::android::string_extent(&env, &request, 128 << 10)?;
        let text: String = env.get_string(&request)?.into();
        let reply = invoke(&serde_json::from_str(&text)?)?;
        Ok(env.new_string(serde_json::to_string(&reply)?)?.into_raw())
    }));
    match result {
        Ok(Ok(response)) => return response,
        Ok(Err(failure)) => crate::android::report_diagnostic(&mut env, &failure),
        Err(_) => crate::android::report_diagnostic(&mut env, &"Original processing failed"),
    }
    std::ptr::null_mut()
}
