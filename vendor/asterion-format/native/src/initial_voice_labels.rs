//! Signed private E06 supervision shared by the fit, replay and lowering
//! paths. Equal JSON values are not interchangeable token spellings. Neither
//! a valid digest nor a matching teacher shift proves phone or score support.
use super::{exact, json, operative, parse, Budget, Result, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

fn dimension(v: &Value) -> Result<u64> {
    v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or_else(|| "E_MODEL: positive bounded Voice extent".into())
}

fn object<'a>(v: &'a Value, key: &str) -> Result<&'a serde_json::Map<String, Value>> {
    v[key]
        .as_object()
        .filter(|m| !m.is_empty())
        .ok_or_else(|| "E_EVIDENCE: nonempty Voice object".into())
}

fn nonempty<'a>(v: &'a Value, k: &str) -> Result<&'a str> {
    operative::field(v, k).and_then(|s| {
        if s.trim().is_empty() || s.len() > 65536 {
            Err("E_EVIDENCE: bounded nonblank Voice source".into())
        } else {
            Ok(s)
        }
    })
}

fn tensor<'a>(fields: &'a Value, k: &str, shape: &Value, dtype: &str) -> Result<&'a [Value]> {
    let tensor = &fields[k];
    exact(tensor, &["shape", "dtype", "values"])?;
    let n = shape
        .as_array()
        .ok_or("E_MODEL: Voice tensor shape")?
        .iter()
        .try_fold(1u64, |acc, d| -> Result<u64> {
            Ok(acc
                .checked_mul(dimension(d)?)
                .filter(|&v| v <= 1 << 20)
                .ok_or("E_LIMIT: Voice shape")?)
        })?;
    if tensor["shape"] != *shape || tensor["dtype"] != dtype {
        return Err("E_EVIDENCE: Voice observation dtype or shape changed".into());
    }
    tensor["values"]
        .as_array()
        .filter(|a| a.len() as u64 == n)
        .map(Vec::as_slice)
        .ok_or_else(|| "E_EVIDENCE: Voice observation extent changed".into())
}

fn literal(
    fields: &Value,
    role: &str,
    pair: &Value,
    raw: &[u8],
    source: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let p = &source["voiceProfile"];
    exact(pair, &["component", "captured_context", "value"])?;
    exact(fields, &["brief_tokens", "tokens", "targets"])?;
    object(pair, "captured_context")?;
    object(pair, "value")?;
    let read = |k: &str, n: &Value| tensor(fields, k, &json!([1, n]), "int32");
    let brief = read("brief_tokens", &p["context_capacity"])?;
    let tokens = read("tokens", &p["token_capacity"])?;
    let target = read("targets", &p["token_capacity"])?;
    if pair["component"] != role || brief[0] != 1 || tokens[0] != 1 {
        return Err("E_EVIDENCE: bound Voice role and BOS required".into());
    }
    let bytes = |v: &[Value]| -> Result<Vec<u8>> {
        v.iter()
            .map(|d| {
                d.as_u64()
                    .and_then(|i| i.checked_sub(8))
                    .and_then(|i| u8::try_from(i).ok())
                    .ok_or_else(|| "E_EVIDENCE: Voice literal token outside byte alphabet".into())
            })
            .collect()
    };
    let end = brief
        .iter()
        .position(|v| *v == 2)
        .ok_or("E_EVIDENCE: missing context EOS")?;
    let last = target
        .iter()
        .position(|v| *v == 2)
        .ok_or("E_EVIDENCE: missing answer EOS")?;
    b.charge((brief.len() + tokens.len() + target.len()) as u64, 0)?;
    if end + last > raw.len()
        || brief[end + 1..].iter().any(|v| *v != 0)
        || target[last + 1..].iter().any(|v| *v != -100)
        || tokens[last + 1..].iter().any(|v| *v != 0)
        || tokens[1..last + 1] != target[..last]
    {
        return Err("E_EVIDENCE: substituted Voice teacher shift or padding".into());
    }
    // Parse the actual bytes rather than reformatting a number in Rust and
    // accepting a potentially different literal token under the same label.
    let captured = bytes(&brief[1..end])?;
    let label = bytes(&target[..last])?;
    let envelope: [&[u8]; 7] = [
        br#"{"captured_context":"#,
        &captured,
        br#","component":""#,
        role.as_bytes(),
        br#"","value":"#,
        &label,
        b"}",
    ];
    if !envelope.into_iter().flatten().eq(raw.iter())
        || parse(&captured, b)? != pair["captured_context"]
        || parse(&label, b)? != pair["value"]
    {
        return Err("E_EVIDENCE: Voice target or context differs from exact source bytes".into());
    }
    semantics(role, pair, source, label.len() as u64, b)
}

fn controls(
    fields: &Value,
    role: &str,
    original: &Value,
    source: &Value,
    graph: &Value,
) -> Result<()> {
    exact(
        original,
        &["schema", "component", "waveSha256", "observations"],
    )?;
    let names = object(original, "observations")?;
    let p = &source["voiceProfile"]["phone_capacity"];
    let profile = &source["voiceProfile"];
    let width = &source["ownedArchitecture"]["context_width"];
    let performance = role == "performance";
    let derived = role == "waveform-flow" && original["schema"] == super::voice::FLOW_SOURCE;
    let measured_performance=performance&&original["schema"]==super::voice::PERFORMANCE_SOURCE;
    if (derived||measured_performance) && profile["id"] != "nexus.voice.library48k.v2" {
        return Err("E_MODEL: compact source requires the matching 48 kHz codec".into());
    }
    let inputs = object(graph, "inputs")?;
    let extra = if measured_performance {
        &["start","end","voiced","effort","register","note_hz"][..]
    } else if performance {
        &[
            "log_duration",
            "phone_valid",
            "log_hz",
            "voiced",
            "effort",
            "register",
            "acoustic",
            "acoustic_valid",
            "observed_log_note_ratio",
            "note_valid",
        ][..]
    } else if derived {
        &[][..]
    } else {
        &["target_velocity"][..]
    };
    let keys = inputs
        .keys()
        .map(String::as_str)
        .filter(|k| !derived || !matches!(*k,"source"|"state"|"time"))
        .chain(extra.iter().copied())
        .collect::<Vec<_>>();
    exact(fields, &keys)?;
    if (!derived && !measured_performance && original["schema"] != "asterion.voice-controls/1")
        || original["component"] != role
        || names.len() != keys.len()
    {
        return Err("E_EVIDENCE: wrong role for observed Voice controls".into());
    }
    for k in keys {
        let shape = if let Some(row) = inputs.get(k) {
            row["shape"].clone()
        } else {
            match k {
                "acoustic" | "acoustic_valid" => json!([1, p, width]),
                "target_velocity" => graph["inputs"]["state"]["shape"].clone(),
                _ => json!([1, p]),
            }
        };
        let dtype = if matches!(k, "phones" | "brief_tokens" | "register") {
            "int32"
        } else {
            "f32le"
        };
        let row = tensor(fields, k, &shape, dtype)?;
        if names.get(k) != Some(&fields[k]["values"])
            || row
                .iter()
                .any(|x| x.as_f64().is_none_or(|v| !v.is_finite()))
        {
            return Err("E_EVIDENCE: detached Voice field is not its enrolled observation".into());
        }
    }
    let ids = source["ownedAssets"]["phone_inventory"]
        .as_array()
        .ok_or("E_MODEL: phone inventory")?
        .iter()
        .filter_map(|row| row["id"].as_u64())
        .collect::<BTreeSet<_>>();
    let v = &original["observations"];
    let mut pad = false;
    let mut last = 0.;
    let frames = dimension(&profile["extent"][0])? as f64;
    let hop = dimension(&source["ownedAssets"]["acoustic_hop_samples"])? as f64;
    let valid_bit = |v: &Value| match v.as_f64() {
        Some(0.) => Ok(false),
        Some(1.) => Ok(true),
        _ => Err("E_EVIDENCE: binary Voice support required"),
    };
    if !performance && !derived && !unit_interval(&v["time"][0]) {
        return Err("E_EVIDENCE: out-of-range Voice flow time".into());
    }
    let width = dimension(width)? as usize;
    for i in 0..dimension(p)? as usize {
        let id = v["phones"][i]
            .as_u64()
            .ok_or("E_EVIDENCE: observed phone")?;
        if (id == 0 && i == 0) || (id != 0 && (pad || !ids.contains(&id))) {
            return Err("E_EVIDENCE: control not in acquired phonetic inventory".into());
        }
        pad |= id == 0;
        if measured_performance {
            let voiced=valid_bit(&v["voiced"][i])?;
            let effort=&v["effort"][i];let register=&v["register"][i];
            let note=v["note_hz"][i].as_f64().filter(|x|*x>=0.0&&*x<source["ownedArchitecture"]["sample_rate"].as_f64().unwrap_or(0.0)/2.0)
                .ok_or("E_EVIDENCE: measured Voice score clock")?;
            let a=v["start"][i].as_f64().ok_or("E_EVIDENCE: observed start")?;
            let z=v["end"][i].as_f64().ok_or("E_EVIDENCE: observed end")?;
            if !unit_interval(effort)||(note>0.0&&!voiced)||(register!= -100&&uint(register)?>=dimension(&source["ownedArchitecture"]["region_classes"])?){
                return Err("E_EVIDENCE: invalid compact performance observation".into())
            }
            if pad{
                if voiced||note!=0.0||register!= -100||effort.as_f64()!=Some(0.0)||a!=0.0||z!=0.0{return Err("E_EVIDENCE: padding is not vocal supervision".into())}
            }else{
                if a<last||z<=a||z*hop>frames||((a*hop).round()-a*hop).abs()>1e-5||((z*hop).round()-z*hop).abs()>1e-5{return Err("E_EVIDENCE: compact performance outside exact recording clock".into())}
                last=z;
            }
        } else if performance {
            let supervised = valid_bit(&v["phone_valid"][i])?;
            let note = valid_bit(&v["note_valid"][i])?;
            let voiced = &v["voiced"][i];
            let register = &v["register"][i];
            if supervised == pad
                || !unit_interval(voiced)
                || !unit_interval(&v["effort"][i])
                || (note && voiced.as_f64() == Some(0.))
                || (pad && (note || voiced.as_f64() != Some(0.) || register != -100))
                || (register != -100
                    && uint(register)?
                        >= dimension(&source["ownedArchitecture"]["region_classes"])?)
            {
                return Err(
                    "E_EVIDENCE: invalid observed Voice mask or performance support".into(),
                );
            }
            for j in 0..width {
                if valid_bit(&v["acoustic_valid"][i * width + j])? && pad {
                    return Err("E_EVIDENCE: Voice padding carries acoustic supervision".into());
                }
            }
        } else {
            let a = v["start"][i].as_f64().ok_or("E_EVIDENCE: observed start")?;
            let z = v["end"][i].as_f64().ok_or("E_EVIDENCE: observed end")?;
            if !pad && (a < last || z <= a || z * hop > frames) {
                return Err("E_EVIDENCE: Voice controls exceed the selected recording".into());
            }
            last = z;
        }
    }
    Ok(())
}

fn uint(v: &Value) -> Result<u64> {
    v.as_u64()
        .ok_or_else(|| "E_EVIDENCE: integral Voice clock or index".into())
}

fn unit_interval(v: &Value) -> bool {
    v.as_f64().is_some_and(|x| (0.0..=1.0).contains(&x))
}

// Do not accept the desired output nested in a capture (including identity
// observations, which deliberately have no canonical speaker authority).
fn independent(v: &Value, target: &Value, extent: u64, b: &mut Budget<'_>) -> Result<()> {
    b.charge(1, 0)?;
    if let Some(fields) = v.as_object() {
        if fields.len() == target.as_object().map_or(0, |m| m.len()) {
            b.charge(extent * 4, 0)?;
            if v == target {
                return Err("E_EVIDENCE: direct Voice target leaked into context".into());
            }
        }
        for item in fields.values() {
            independent(item, target, extent, b)?;
        }
    } else if let Some(rows) = v.as_array() {
        for item in rows {
            independent(item, target, extent, b)?;
        }
    }
    Ok(())
}

fn clock(v: &Value, rate: u64) -> Result<u64> {
    exact(v, &["numerator", "denominator"])?;
    let numerator = uint(&v["numerator"])? as u128 * rate as u128;
    let denominator = uint(&v["denominator"])? as u128;
    if denominator == 0 || numerator % denominator != 0 {
        return Err("E_EVIDENCE: sub-sample Voice note boundary".into());
    }
    Ok(u64::try_from(numerator / denominator)?)
}

fn semantics(
    role: &str,
    pair: &Value,
    source: &Value,
    target_extent: u64,
    b: &mut Budget<'_>,
) -> Result<()> {
    let ctx = &pair["captured_context"];
    let result = &pair["value"];
    independent(ctx, result, target_extent, b)?;
    if role == "vocal-identity-construction" {
        return Ok(());
    }
    let text = nonempty(ctx, "transcript")?;
    let length = text.chars().count();
    let profile = &source["voiceProfile"];
    let max_phones = dimension(&profile["phone_capacity"])?;
    let pronunciation = if role == "phonology" {
        result
    } else {
        &ctx["pronunciation"]
    };
    let language = nonempty(pronunciation, "language")?;
    match role {
        "phonology" => {
            if let Some(locale) = ctx.get("locale") {
                exact(ctx, &["transcript", "instruction", "sourceScore", "locale"])?;
                if locale != language {
                    return Err("E_EVIDENCE: Voice language differs from context".into());
                }
            } else {
                exact(ctx, &["transcript", "instruction", "sourceScore"])?;
            }
            operative::field(ctx, "instruction")?;
        }
        "singing-score" => {
            let mut keys=vec!["transcript","instruction","pronunciation"];
            if let Some(mode)=ctx.get("deliveryMode"){
                keys.push("deliveryMode");
                if mode!=&result["kind"]{return Err("E_EVIDENCE: singing delivery mode mismatch".into())}
            }
            if ctx.get("ensembleContext").is_some(){
                keys.push("ensembleContext");
                if source["voiceSingingPlanner"]!="asterion.voice-acquired-original-singing-plan/1"||result["kind"]!="singing"{
                    return Err("E_SCOPE: acquired ensemble score supervision".into())
                }
                crate::voice_ensemble_context::independent_target(&ctx["ensembleContext"],result,
                    usize::try_from(dimension(&source["ownedArchitecture"]["sample_rate"])?)?,
                    usize::try_from(max_phones)?,usize::try_from(dimension(&profile["extent"][0])?)?)?;
            }
            exact(ctx,&keys)?;
            operative::field(ctx, "instruction")?;
        }
        "singing-alignment" => exact(ctx, &["transcript", "pronunciation", "score"])?,
        _ => return Err("E_MODEL: unsupported Voice sequence".into()),
    }
    let inventory = source["ownedAssets"]["phone_inventory"]
        .as_array()
        .ok_or("E_MODEL: Voice phone inventory")?;
    let vocabulary = dimension(&source["ownedArchitecture"]["vocabulary"])?;
    let mut ids = BTreeMap::new();
    for row in inventory {
        b.charge(64, 0)?;
        let phone = uint(&row["id"])?;
        if phone == 0
            || phone >= vocabulary
            || ids.insert(phone, nonempty(row, "language")?).is_some()
        {
            return Err("E_EVIDENCE: distinct articulated inventory required".into());
        }
    }
    let units = pronunciation["units"]
        .as_array()
        .filter(|v| !v.is_empty() && v.len() as u64 <= max_phones)
        .ok_or("E_EVIDENCE: actual Voice pronunciation units")?;
    let mut seen = vec![false; length];
    let mut previous = 0;
    for unit in units {
        exact(unit, &["phone", "stress", "boundary", "start", "end"])?;
        let first = uint(&unit["start"])?;
        let last = uint(&unit["end"])?;
        if first < previous
            || first > last
            || last > length as u64
            || ids.get(&uint(&unit["phone"])?).copied() != Some(language)
            || !unit_interval(&unit["stress"])
            || !matches!(
                operative::field(unit, "boundary")?,
                "none" | "syllable" | "word" | "phrase" | "sentence"
            )
        {
            return Err("E_EVIDENCE: ungrounded Voice phone, language or text span".into());
        }
        b.charge(64 + last - first, 0)?;
        previous = first;
        seen[first as usize..last as usize].fill(true);
    }
    if text
        .chars()
        .zip(seen)
        .any(|(c, covered)| !covered && !c.is_whitespace())
    {
        return Err("E_EVIDENCE: incomplete Voice pronunciation".into());
    }
    if role == "phonology" {
        return Ok(());
    }
    let score = if role == "singing-score" {
        result
    } else {
        &ctx["score"]
    };
    exact(score, &["kind", "notes"])?;
    let notes = score["notes"].as_array().ok_or("E_EVIDENCE: Voice score")?;
    if notes.is_empty() && score["kind"] == "speech" && role == "singing-score" {
        return Ok(());
    }
    if score["kind"] != "singing" || notes.is_empty() {
        return Err("E_EVIDENCE: missing sung notes".into());
    }
    let mut index = BTreeMap::new();
    let mut end = 0;
    let rate = dimension(&source["ownedArchitecture"]["sample_rate"])?;
    let limit = dimension(&profile["extent"][0])?;
    for (i, note) in notes.iter().enumerate() {
        b.charge(256, 0)?;
        exact(
            note,
            &[
                "id",
                "start",
                "duration",
                "frequency_hz",
                "text_start",
                "text_end",
                "register",
                "effort",
                "dynamics",
            ],
        )?;
        let a = clock(&note["start"], rate)?;
        let d = clock(&note["duration"], rate)?;
        let first = uint(&note["text_start"])?;
        let last = uint(&note["text_end"])?;
        nonempty(note, "register")?;
        if index.insert(nonempty(note, "id")?, i).is_some()
            || note["frequency_hz"]
                .as_f64()
                .is_none_or(|x| x < 1. || x >= rate as f64 / 2.)
            || !unit_interval(&note["effort"])
            || !unit_interval(&note["dynamics"])
            || first >= last
            || last > length as u64
            || a < end
            || d == 0
            || a > limit
            || d > limit - a
        {
            return Err("E_EVIDENCE: invalid Voice note clock, pitch or support".into());
        }
        end = a + d;
    }
    if role == "singing-score" {
        return Ok(());
    }
    let segments = result["segments"]
        .as_array()
        .filter(|s| !s.is_empty() && s.len() as u64 <= max_phones)
        .ok_or("E_EVIDENCE: observed Voice segments")?;
    // One-based cursors: the first segment must start at the first note
    // and phone. Repeated notes and phones remain valid; omissions do not.
    let mut last = (0usize, 0usize);
    for segment in segments {
        b.charge(64, 0)?;
        let i = usize::try_from(uint(&segment["phone_index"])?)?;
        let unit = units.get(i).ok_or("E_EVIDENCE: unknown sung phone")?;
        let j = *index
            .get(nonempty(segment, "note_id")?)
            .ok_or("E_EVIDENCE: unknown sung note")?;
        let note = &notes[j];
        if segment["weight"].as_f64().is_none_or(|v| v < 1e-12)
            || i + 1 < last.0
            || i > last.0
            || j + 1 < last.1
            || j > last.1
            || uint(&unit["start"])?.max(uint(&note["text_start"])?)
                >= uint(&unit["end"])?.min(uint(&note["text_end"])?)
        {
            return Err("E_EVIDENCE: omitted, reordered or detached Voice alignment".into());
        }
        last = (i + 1, j + 1);
    }
    if last != (units.len(), notes.len()) {
        return Err("E_EVIDENCE: incomplete Voice alignment".into());
    }
    Ok(())
}

/// The caller uses the same verified bytes for native packaging. Never
/// reconstruct a signed original from the numerical labels or from a graph.
pub(in super::super) fn verify<'a>(
    request: &'a Value,
    role: &str,
    page: &Value,
    b: &mut Budget<'_>,
) -> Result<(&'a [u8], Option<String>)> {
    exact(page, &["stage", "fields", "evidence"])?;
    let proposal = &request["proposal"];
    let stages = proposal["acquisition"]["stages"]
        .as_array()
        .ok_or("E_MODEL: Voice curriculum")?;
    let index = |name: &str| {
        stages
            .iter()
            .position(|v| v["entry"] == name && v["corpus"] == name)
            .map(|i| format!("stage-{i}"))
            .ok_or("E_MODEL: missing Voice teaching role")
    };
    let spoken=role=="performance"&&super::voice::spoken_flow::selected_performance(request,page);
    if page["stage"] != if spoken{"stage-9".to_owned()}else{index(role)?} {
        return Err("E_EVIDENCE: different Voice teaching role".into());
    }
    let arch = &proposal["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let digest = page["evidence"]
        .as_array()
        .filter(|a| a.len() == 1)
        .and_then(|a| a[0].as_str())
        .ok_or("E_EVIDENCE: one observed Voice pair")?;
    let raw_text=operative::field(&assets["initialVoice"]["observations"],digest)?;
    let max=if source["voiceProfile"]["id"]=="nexus.voice.library48k.v2" {3<<20}else{65536};
    if raw_text.trim().is_empty()||raw_text.len()>max{return Err("E_EVIDENCE: selected Voice observation wire extent".into())}
    let raw=raw_text.as_bytes();
    if assets["tokenizer"] != json!({"merges":[]}) || format!("{:x}", Sha256::digest(raw)) != digest
    {
        return Err("E_INTEGRITY: different Voice original or tokenizer".into());
    }
    let fields = &page["fields"];
    let inventory = assets["phone_inventory"]
        .as_array()
        .ok_or("E_MODEL: Voice inventory")?;
    // Two literal byte vectors, coverage and bounded supporting indexes;
    // parsed trees are independently metered in parse().
    let scratch = raw.len() as u64 * 8 + inventory.len() as u64 * 256 + 8192;
    let cap = b
        .limits
        .memory_bytes
        .checked_sub(scratch)
        .ok_or("E_RESOURCE_EXHAUSTED: Voice observation preflight")?;
    b.charge(scratch, 0)?;
    b.with_memory_cap(cap, |b| {
        let original = parse(raw, b)?;
        if matches!(role, "performance" | "waveform-flow") {
            controls(fields, role, &original, source, &arch["programs"][role])?;
            if role=="performance"{
                let selected=(if spoken{stages.get(9)}else{stages.iter().find(|row|row["entry"]==role)}).ok_or("E_MODEL: performance stage")?;
                let pitch=selected["objectives"].as_array().and_then(|rows|rows.iter().find(|r|r["output"]=="hz"));
                let required=if spoken{super::voice::spoken_flow::verify_performance(request,b)?.ok_or("E_EVIDENCE: spoken performance source")?.0}else{true};
                let validity=if original["schema"]==super::voice::PERFORMANCE_SOURCE{"pitch_valid"}else{"voiced"};
                if pitch.is_some()!=required||pitch.is_some_and(|row|row["validity"]!=validity){
                    return Err("E_EVIDENCE: selected Voice pitch support differs from its observation mode".into())
                }
            }
            let recording = nonempty(&original, "waveSha256")?;
            let rows = request["samples"]
                .as_array()
                .ok_or("E_EVIDENCE: signed Voice pages")?;
            b.charge(rows.len() as u64 * 16, 0)?;
            let codec = index("waveform-codec")?;
            if !rows.iter().any(|r| {
                r["stage"] == codec
                    && r["evidence"]
                        .as_array()
                        .is_some_and(|a| a.len() == 1 && a[0] == recording)
            }) {
                return Err("E_EVIDENCE: Voice controls reference an unselected recording".into());
            }
            Ok((raw, Some(recording.to_owned())))
        } else {
            literal(fields, role, &original, raw, source, b)?;
            Ok((raw, None))
        }
    })
}

#[cfg(test)]
#[path = "initial_voice_labels_tests.rs"]
mod tests;
