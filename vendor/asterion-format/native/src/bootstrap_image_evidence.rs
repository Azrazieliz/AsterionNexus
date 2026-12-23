//! Private image evidence is the original compressed document, or a full
//! signed structured answer recovered from its own teacher sequence. Numeric
//! regressions without original bindings do not become Genesis candidates.
use super::super::super::{exact, roots};
use super::{
    drawing, hash, nonempty, object, parse, radiometric, storage, BTreeMap, BTreeSet, Budget,
    Result, Value, Work,
};

pub(super) struct Studies {
    pub originals: BTreeMap<String, Vec<u8>>,
    pub roles: BTreeMap<String, BTreeSet<String>>,
}

fn label(fields: &Value, tokenizer: &Value, b: &mut Budget<'_>) -> Result<Vec<u8>> {
    let labels = &fields["targets"];
    let tokens = &fields["tokens"];
    let xs = tokens["values"]
        .as_array()
        .ok_or("E_EVIDENCE: structured input tokens")?;
    let ys = labels["values"]
        .as_array()
        .ok_or("E_EVIDENCE: structured labels")?;
    if tokens["dtype"] != "int32"
        || labels["dtype"] != "f32le"
        || tokens["shape"] != labels["shape"]
        || xs.len() != ys.len()
        || xs.len() < 2
        || xs[0] != 1
    {
        return Err("E_EVIDENCE: malformed visual teacher sequence".into());
    }
    let mut raw = Vec::new();
    let mut ended = false;
    b.charge((xs.len() as u64) * 32 + 1, 0)?;
    for (i, y) in ys.iter().enumerate() {
        let v = y
            .as_f64()
            .filter(|n| n.fract() == 0. && (-100.0..=16_777_216.).contains(n))
            .ok_or("E_EVIDENCE: noninteger token")? as i64;
        if ended {
            if v != -100 || xs[i] != 0 {
                return Err("E_EVIDENCE: unmasked teacher suffix".into());
            }
            continue;
        }
        if v == 2 {
            ended = true;
            continue;
        }
        if xs.get(i + 1).and_then(Value::as_i64) != Some(v) {
            return Err("E_EVIDENCE: input-to-target token shift differs".into());
        }
        let piece = tokenizer["pieces"][v.to_string()]
            .as_array()
            .ok_or("E_EVIDENCE: unregistered token")?;
        if raw.len().saturating_add(piece.len()) > 1 << 20 {
            return Err("E_LIMIT: decoded visual training document".into());
        }
        b.charge(piece.len() as u64 * 8 + 1, 0)?;
        for byte in piece {
            raw.push(u8::try_from(
                byte.as_u64().ok_or("E_MODEL: tokenizer octet")?,
            )?);
        }
    }
    if !ended || raw.is_empty() {
        return Err("E_EVIDENCE: incomplete visual teaching observation".into());
    }
    Ok(raw)
}

fn original(
    row: &Value,
    catalog: &Value,
    selected: &BTreeSet<String>,
    out: &mut Studies,
    b: &mut Budget<'_>,
) -> Result<()> {
    exact(row, &["sha256", "bytes"])?;
    let id = nonempty(row, "sha256")?;
    let encoded = row["bytes"]
        .as_str()
        .filter(|s| !s.is_empty() && s.len() < 1 << 20 && s.len() % 2 == 0)
        .ok_or("E_EVIDENCE: bounded visual original")?;
    b.charge(encoded.len() as u64 * 6 + 1, 0)?;
    if !selected.contains(id)
        || !matches!(catalog[id].as_str(), Some("png" | "webp" | "jpeg"))
        || !encoded
            .bytes()
            .all(|v| v.is_ascii_digit() || matches!(v, b'a'..=b'f'))
    {
        return Err("E_EVIDENCE: selected compressed visual document required".into());
    }
    let bytes: Vec<u8> = (0..encoded.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&encoded[i..i + 2], 16))
        .collect::<std::result::Result<_, _>>()?;
    if hash(&bytes) != id {
        return Err("E_INTEGRITY: changed visual original".into());
    }
    out.originals.entry(id.to_owned()).or_insert(bytes);
    Ok(())
}

pub(super) fn observe(
    request: &Value,
    work: &Work,
    lex: &Value,
    b: &mut Budget<'_>,
) -> Result<Studies> {
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let catalog = &source["ownedAssets"]["initialImages"];
    let stages = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .ok_or("E_MODEL: image stages")?;
    let samples = request["samples"]
        .as_array()
        .ok_or("E_EVIDENCE: image samples")?;
    let approved = roots(&request["authority"]["originals"])?
        .iter()
        .map(ToString::to_string)
        .collect::<BTreeSet<_>>();
    let images = object(&source["ownedAssets"], "initialImages")?
        .keys()
        .cloned()
        .collect::<BTreeSet<_>>();
    if !images.is_subset(&approved)
        || source["imageProfile"]["originalProjection"] != "asterion.initial-image-originals/1"
        || request["profile"] != source["ownedArchitecture"]["profile"]
    {
        return Err("E_PERMISSION: private visual selection or profile differs".into());
    }
    let mut out = Studies {
        originals: BTreeMap::new(),
        roles: BTreeMap::new(),
    };
    // At most sixteen original digests in one V2 scope. Budget one
    // retained copy each before opening additional signed pages.
    let mut held = 0;
    if let Some(study) = source["ownedAssets"].get("initialImageSupervision") {
        let raw = study
            .as_str()
            .filter(|s| s.len() <= 16384)
            .ok_or("E_EVIDENCE: bounded original visual annotation")?
            .as_bytes();
        let digest = hash(raw);
        if !approved.contains(&digest)
            || images.contains(&digest)
            || source["imageProfile"]["flowProjection"] != "asterion.initial-owned-codec-flow/1"
        {
            return Err("E_PERMISSION: unapproved visual annotation".into());
        }
        b.charge(raw.len() as u64 * 4 + 1, 0)?;
        held = raw.len() as u64 + 512;
        out.originals.insert(digest, raw.to_vec());
    }
    for row in samples {
        let stage_id = nonempty(row, "stage")?
            .strip_prefix("stage-")
            .ok_or("E_MODEL: visual stage")?
            .parse::<usize>()?;
        let stage = stages.get(stage_id).ok_or("E_MODEL: visual stage index")?;
        let role = nonempty(stage, "entry")?;
        let selected = roots(&row["evidence"])?
            .iter()
            .map(ToString::to_string)
            .collect::<BTreeSet<_>>();
        let has_image = !selected.is_disjoint(&images);
        if role != stage["corpus"]
            || !selected.is_subset(&approved)
            || (role != "analytic-drawing" && !has_image)
        {
            return Err("E_PERMISSION: visual teaching row lacks its own selected evidence".into());
        }
        let available = b
            .limits
            .memory_bytes
            .checked_sub(held + (2 << 20))
            .ok_or("E_RESOURCE_EXHAUSTED: visual page and document")?;
        b.with_memory_cap(available, |b| {
            // storage::verify already decoded these pages and checked
            // protected source/target, camera fits and adjacent differences.
            // Re-read and hash this exact page under the same journal lease.
            let page = parse(&storage::read(work, row, b)?, b)?;
            if page["evidence"] != row["evidence"] || page["stage"] != row["stage"] {
                return Err("E_EVIDENCE: changed image training page".into());
            }
            if let Some(fields) = page["imageOriginals"].as_object() {
                for pin in fields.values() {
                    original(pin, catalog, &selected, &mut out, b)?;
                }
            }
            let mut fit = 0;
            if let Some(views) = page["fitOriginals"].as_array() {
                for pin in views.iter().filter(|v| !v.is_null()) {
                    original(pin, catalog, &selected, &mut out, b)?;
                    fit += 1;
                }
            }
            if matches!(
                role,
                "analytic-drawing" | "radiometric-construction" | "radiometric-inverse"
            ) {
                let raw = label(&page["fields"], lex, b)?;
                let id = hash(&raw);
                if !selected.contains(&id)
                    || images.contains(&id)
                    || source["ownedAssets"]["initialImageSupervision"]
                        .as_str()
                        .is_some_and(|v| hash(v.as_bytes()) == id)
                {
                    return Err(
                        "E_EVIDENCE: structured target differs from authorized document".into(),
                    );
                }
                if role == "analytic-drawing" {
                    let grammar = drawing(&source["imageProfile"], b)?;
                    let value = parse(&raw, b)?;
                    b.charge((raw.len() as u64) * 32 + 1, 0)?;
                    if !crate::owned_decode::valid(&value, &grammar) {
                        return Err(
                            "E_EVIDENCE: analytic label outside the declared drawing grammar"
                                .into(),
                        );
                    }
                } else {
                    radiometric::validate_label(
                        role,
                        arch,
                        &raw,
                        if role == "radiometric-inverse" {
                            fit
                        } else {
                            1
                        },
                        b,
                    )?;
                }
                out.originals.entry(id).or_insert(raw);
            }
            Ok(())
        })?;
        out.roles
            .entry(role.to_string())
            .or_default()
            .extend(selected);
        held = out
            .originals
            .values()
            .map(|v| v.capacity() as u64 + 512)
            .sum::<u64>()
            + 32_768;
    }
    if out.roles.len() != stages.len()
        || out.originals.keys().cloned().collect::<BTreeSet<_>>() != approved
    {
        return Err(
            "E_EVIDENCE: incomplete observed evidence for the acquired visual stages".into(),
        );
    }
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: held visual originals")?;
    Ok(out)
}
