//! Private pre-Creator E08 acquisition. Retain the compressed image only in
//! its immutable host page. Fit and inspection must both reopen/reproduce
//! RGB(A) using the production EXIF, color and bounded resampling path.
use super::{check_fields, exact, parse, Budget, Result, Value};

fn selected(request: &Value) -> bool {
    request["profile"] == "E08"
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

fn extent(v: &Value) -> Result<u32> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_LIMIT: E08 recognition extent")? as u32)
}

fn pixels(request: &Value, sample: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let source = &request["proposal"]["architecture"]["source"];
    let catalog = source["ownedAssets"]["initialRecognition"]
        .as_object()
        .filter(|m| !m.is_empty() && m.len() <= 16)
        .ok_or("E_EVIDENCE: selected recognition sources")?;
    let originals = request["authority"]["originals"]
        .as_array()
        .filter(|s| s.len() == catalog.len())
        .ok_or("E_PERMISSION: unmatched recognition authorization")?;
    for pin in originals {
        if pin.as_str().is_none_or(|sha| !catalog.contains_key(sha)) {
            return Err("E_PERMISSION: different recognition source selection".into());
        }
    }
    let sha = sample["evidence"]
        .as_array()
        .filter(|s| s.len() == 1)
        .and_then(|s| s[0].as_str())
        .ok_or("E_EVIDENCE: exactly one selected recognition original per observation")?;
    let codec = catalog
        .get(sha)
        .and_then(Value::as_str)
        .filter(|v| matches!(*v, "png" | "jpeg" | "webp"))
        .ok_or("E_EVIDENCE: unsupported or unselected recognition original")?;
    let max_encoded=if source["recognitionProfile"]["id"]=="visual-regions-64-v2"{(4<<20)-(256<<10)+1}else{1<<20};
    let encoded = sample["recognition"]
        .as_str()
        .filter(|v| !v.is_empty() && v.len() < max_encoded && v.len() % 2 == 0)
        .ok_or("E_EVIDENCE: missing compressed recognition original")?;
    super::original::project(
        request,
        encoded,
        sha,
        codec,
        &source["recognitionProfile"],
        b,
    )
}

pub(super) fn project(request: &Value, sample: &mut Value, b: &mut Budget<'_>) -> Result<()> {
    if super::super::visual_pretraining::selected(request){return super::super::visual_pretraining::project(request,sample,b);}
    if !selected(request) {
        return Ok(());
    }
    exact(sample, &["stage", "evidence", "fields", "recognition"])?;
    super::super::recognition_supervision::sample(&request["proposal"]["architecture"]["source"], sample, b)?;
    let image = pixels(request, sample, b)?;
    let held = crate::native_program::value_bytes(&image, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: retained E08 projection")?;
    let fields = sample["fields"]
        .as_object_mut()
        .ok_or("E_TYPE: recognition observations")?;
    // The host may not replace, supply or overwrite any projected pixels.
    if fields.contains_key("image") {
        return Err(
            "E_EVIDENCE: recognition original pixels must be derived by the native reader".into(),
        );
    }
    fields.insert("image".into(), image);
    sample
        .as_object_mut()
        .ok_or("E_TYPE: recognition sample")?
        .remove("recognition");
    Ok(())
}

pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    if !selected(request)&&!super::super::visual_pretraining::selected(request) {
        return Ok(());
    }
    let memory = b.limits.memory_bytes.saturating_sub(raw.len() as u64);
    b.with_memory_cap(memory, |b| {
        let mut sample = parse(raw, b)?;
        if sample["stage"] != row["stage"] || sample["evidence"] != row["evidence"] {
            return Err("E_INTEGRITY: recognition index differs from signed observations".into());
        }
        project(request, &mut sample, b)?;
        let maximum = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
        check_fields(&sample, u64::from(maximum), b)
    })
}
