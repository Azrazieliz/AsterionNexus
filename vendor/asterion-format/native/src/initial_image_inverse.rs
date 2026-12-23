//! Only exact, signed *fit* pages may contribute learned E02 inverse features.
//! No dummy observation, caller-supplied mask or withheld original is needed
//! for an unused slot. Reserve the bank while each original is decoded.
use super::{exact, json, Budget, Result, Value};
use std::collections::BTreeSet;

fn extent(v: &Value) -> Result<u64> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_LIMIT: E02 source bank extent")?)
}

pub(super) fn project(request: &Value, sample: &mut Value, b: &mut Budget<'_>) -> Result<()> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["imageProfile"];
    let views = extent(&profile["inverse"]["maximumViews"])?;
    let c = extent(&source["ownedArchitecture"]["input_channels"])?;
    let h = extent(&profile["extent"][0])?;
    let w = extent(&profile["extent"][1])?;
    let grant = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
    if request["profile"] != "E02"
        || !matches!(c, 3 | 4)
        || views < 2
        || 1 + c * h * w > grant / 4 / views
    {
        return Err("E_LIMIT: E02 projected bank exceeds signed grant or scope".into());
    }
    if profile.get("originalProjection").is_none() {
        // Numeric regression pages still cannot carry unobserved values.
        exact(sample, &["stage", "evidence", "fields"])?;
        let mask = &sample["fields"]["reference_valid"];
        let image = &sample["fields"]["reference_images"];
        if mask["shape"] != json!([1, views])
            || image["shape"] != json!([1, views, c, h, w])
            || mask["dtype"] != "f32le"
            || image["dtype"] != "f32le"
        {
            return Err("E_TYPE: E02 fit tensor extents or types".into());
        }
        let cells = c * h * w;
        let flags = mask["values"]
            .as_array()
            .filter(|v| v.len() as u64 == views)
            .ok_or("E_EVIDENCE: E02 fit membership")?;
        let values = image["values"]
            .as_array()
            .filter(|v| v.len() as u64 == views * cells)
            .ok_or("E_EVIDENCE: E02 fit data")?;
        b.charge(views * (cells + 1), 0)?;
        let mut any = false;
        for (flag, plane) in flags.iter().zip(values.chunks_exact(cells as usize)) {
            b.check()?;
            let active = match flag.as_f64() {
                Some(1.) => true,
                Some(0.) => false,
                _ => return Err("E_EVIDENCE: E02 non-binary fit flag".into()),
            };
            any |= active;
            if plane.iter().any(|v| {
                v.as_f64()
                    .is_none_or(|x| !(-1.0..=1.0).contains(&x) || (!active && x != 0.))
            }) {
                return Err("E_EVIDENCE: E02 invalid or withheld pixels".into());
            }
        }
        if !any {
            return Err("E_EVIDENCE: no E02 fit data".into());
        }
        return Ok(());
    }
    if profile["originalProjection"] != "asterion.initial-image-originals/1" {
        return Err("E_EVIDENCE: unknown E02 original projection".into());
    }
    exact(sample, &["stage", "evidence", "fields", "fitOriginals"])?;
    if sample["fields"].as_object().is_none_or(|fields| {
        fields.contains_key("reference_images") || fields.contains_key("reference_valid")
    }) {
        return Err("E_EVIDENCE: fit pixels and masks are native observations".into());
    }
    let pages = sample["fitOriginals"]
        .as_array()
        .filter(|rows| rows.len() as u64 == views)
        .ok_or("E_EVIDENCE: missing or misaligned E02 fit pages")?;
    let catalog = source["ownedAssets"]["initialImages"]
        .as_object()
        .filter(|m| !m.is_empty() && m.len() <= 16)
        .ok_or("E_EVIDENCE: selected inverse original catalog")?;
    let permitted = request["authority"]["originals"]
        .as_array()
        .filter(|a| a.len() <= 16)
        .ok_or("E_PERMISSION: signed inverse originals")?;
    let evidence = sample["evidence"]
        .as_array()
        .filter(|a| !a.is_empty() && a.len() <= 16)
        .ok_or("E_EVIDENCE: signed inverse page roots")?;
    let cells = c * h * w;
    let size = views * cells;
    b.charge(size * 3 + views * 4, 0)?;
    let available = b
        .limits
        .memory_bytes
        .checked_sub((size + views) * std::mem::size_of::<Value>() as u64 + 16384)
        .ok_or("E_RESOURCE_EXHAUSTED: E02 fit bank")?;
    let mut used = BTreeSet::new();
    let mut values = Vec::new();
    let mut valid = Vec::new();
    values.try_reserve_exact(size as usize)?;
    valid.try_reserve_exact(views as usize)?;
    for page in pages {
        b.check()?;
        if page.is_null() {
            values.resize(values.len() + cells as usize, json!(0));
            valid.push(json!(0));
            continue;
        }
        exact(page, &["sha256", "bytes"])?;
        let sha = page["sha256"]
            .as_str()
            .ok_or("E_TYPE: inverse original hash")?;
        if !used.insert(sha)
            || !permitted.contains(&page["sha256"])
            || !evidence.contains(&page["sha256"])
        {
            return Err("E_PERMISSION: duplicate or unselected fit original".into());
        }
        let codec = catalog
            .get(sha)
            .and_then(Value::as_str)
            .ok_or("E_EVIDENCE: unknown E02 original")?;
        let encoded = page["bytes"]
            .as_str()
            .ok_or("E_TYPE: inverse original bytes")?;
        let mut tensor = b.with_memory_cap(available, |b| {
            super::super::original::project(request, encoded, sha, codec, profile, b)
        })?;
        if tensor["shape"] != json!([1, c, h, w]) || tensor["dtype"] != "f32le" {
            return Err("E_INTEGRITY: different E02 fit tensor".into());
        }
        let data = tensor["values"]
            .as_array_mut()
            .filter(|v| v.len() as u64 == cells)
            .ok_or("E_INTEGRITY: incomplete E02 fit projection")?;
        values.append(data);
        valid.push(json!(1));
    }
    if used.is_empty()
        || evidence
            .iter()
            .filter_map(Value::as_str)
            .any(|sha| catalog.contains_key(sha) && !used.contains(sha))
    {
        return Err("E_EVIDENCE: exact nonempty E02 fit membership required".into());
    }
    let mut images = json!({"shape":[1, views, c, h, w], "dtype":"f32le"});
    let mut mask = json!({"shape":[1, views], "dtype":"f32le"});
    images["values"] = Value::Array(values);
    mask["values"] = Value::Array(valid);
    let held = crate::native_program::value_bytes(&images, b.limits.memory_bytes, 0)?
        + crate::native_program::value_bytes(&mask, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held + 1024)
        .ok_or("E_RESOURCE_EXHAUSTED: retained E02 fit observations")?;
    let fields = sample["fields"]
        .as_object_mut()
        .ok_or("E_TYPE: E02 fields")?;
    fields.insert("reference_images".into(), images);
    fields.insert("reference_valid".into(), mask);
    sample
        .as_object_mut()
        .ok_or("E_TYPE: E02 sample")?
        .remove("fitOriginals");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    // Deterministic two-by-two RGBA8 calibration target.
    const PNG: &str = "89504e470d0a1a0a0000000d494844520000000200000002080600000072b60d240000001249444154789c63f8cfc0f01f0c813498000040d106fae66bebf80000000049454e44ae426082";
    const SHA: &str = "63718cc5562621f9e1009b0bd21bde617e73d7d02e6a080058c085572c167273";

    fn case() -> (Value, Value) {
        let request = json!({"profile":"E02","authority":{"originals":[SHA]},
            "proposal":{"architecture":{"source":{"ownedArchitecture":{"input_channels":3},
            "imageProfile":{"extent":[2,2],"inverse":{"maximumViews":2},"originalProjection":"asterion.initial-image-originals/1"},
            "ownedAssets":{"initialImages":{(SHA):"png"}}}},"acquisition":{"maximum_sample_bytes":104}}});
        let sample = json!({"stage":"stage-4","evidence":[SHA],"fields":{},
            "fitOriginals":[null,{"sha256":SHA,"bytes":PNG}]});
        (request, sample)
    }

    #[test]
    fn fit_bank_uses_exact_original_and_derives_zeros_in_place() -> Result<()> {
        let (mut req, mut sample) = case();
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        let before = b.limits.memory_bytes;
        project(&req, &mut sample, &mut b)?;
        assert!(b.limits.memory_bytes < before);
        assert!(sample.get("fitOriginals").is_none());
        let fields = &sample["fields"];
        assert_eq!(fields["reference_valid"]["values"], json!([0, 1]));
        assert_eq!(fields["reference_images"]["shape"], json!([1, 2, 3, 2, 2]));
        let values = fields["reference_images"]["values"].as_array().unwrap();
        assert_eq!(values.len(), 24);
        for (i, code) in values.iter().enumerate() {
            assert_eq!(
                code.as_f64(),
                Some(if i < 12 {
                    0.
                } else if (i - 12) % 5 == 0 {
                    1.
                } else {
                    -1.
                })
            );
        }
        req["proposal"]["architecture"]["source"]["imageProfile"]
            .as_object_mut()
            .unwrap()
            .remove("originalProjection");
        project(&req, &mut sample, &mut b)?;
        for mask in [json!([0, 0]), json!([0, 0.5]), json!([1, 0])] {
            let mut other = sample.clone();
            other["fields"]["reference_valid"]["values"] = mask;
            assert!(project(&req, &mut other, &mut b).is_err());
        }
        sample["fields"]["reference_images"]["values"][0] = json!(0.01);
        assert!(project(&req, &mut sample, &mut b).is_err());
        Ok(())
    }

    #[test]
    fn refuse_replaced_duplicate_or_ungranted_e02_fit_pixels() {
        let stop = AtomicBool::new(false);
        for test in 0..10 {
            let mut b = Budget::new(crate::operative::Limits::default(), &stop);
            let (mut req, mut sample) = case();
            match test {
                0 => sample["fitOriginals"][1]["bytes"] = json!("ff"),
                1 => sample["fitOriginals"][0] = sample["fitOriginals"][1].clone(),
                2 => sample["evidence"] = json!(["absent"]),
                3 => sample["fields"]["reference_images"] = json!(null),
                4 => sample["fields"]["reference_valid"] = json!(null),
                5 => sample["fitOriginals"][1] = json!(null),
                6 => req["authority"]["originals"] = json!([]),
                7 => req["proposal"]["acquisition"]["maximum_sample_bytes"] = json!(103),
                8 => req["profile"] = json!("E01"),
                _ => b.limits.memory_bytes = 16384,
            }
            assert!(project(&req, &mut sample, &mut b).is_err(), "case {test}");
        }
    }
}
