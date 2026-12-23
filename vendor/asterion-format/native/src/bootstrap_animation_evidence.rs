//! Digital E04 evidence only. Reopen exact APNG bytes and the original
//! accompanying teaching document. No camera, physical K06 claim, generated
//! trajectory or new motion authority is inferred from these observations.
use super::super::super::{parse, roots, storage, NoParents, Numeric};
use super::*;
use crate::{owned_decode, owned_video};

pub(super) struct Observation {
    pub clip: Vec<u8>,
    pub notes: Vec<u8>,
}

fn clip_bytes(row: &Value, b: &mut Budget<'_>) -> Result<Vec<u8>> {
    let source = row["apng"]
        .as_str()
        .filter(|v| {
            (16..=1 << 20).contains(&v.len())
                && v.len() % 2 == 0
                && v.bytes()
                    .all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
        })
        .ok_or("E_EVIDENCE: complete E04 APNG source")?;
    b.charge(source.len() as u64 * 8, 0)?;
    Ok((0..source.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&source[i..i + 2], 16))
        .collect::<std::result::Result<Vec<_>, _>>()?)
}

fn check_pixels(media: &Value, grid: [usize; 3], b: &mut Budget<'_>) -> Result<Vec<Vec<u8>>> {
    let [t, h, w] = grid;
    let pixels = h.checked_mul(w).ok_or("E_LIMIT: E04 frame size")?;
    let size = pixels
        .checked_mul(t)
        .and_then(|n| n.checked_mul(4))
        .filter(|&n| n > 0 && n <= 1 << 18)
        .ok_or("E_LIMIT: E04 digital grid")?;
    let shape = if t == 1 {
        json!([1, 4, h, w])
    } else {
        json!([1, 4, t, h, w])
    };
    let values = media["values"]
        .as_array()
        .filter(|v| v.len() == size)
        .ok_or("E_EVIDENCE: E04 pixels")?;
    if media["dtype"] != "f32le"
        || media["shape"] != shape
        || (size + 32 * t) as u64 > b.limits.memory_bytes / 2
    {
        return Err("E_EVIDENCE: E04 training media differs from the original grid".into());
    }
    b.charge(size as u64 * 12, 0)?;
    let mut frames = vec![vec![0u8; pixels * 4]; t];
    for (i, x) in values.iter().enumerate() {
        if i % 4096 == 0 {
            b.check()?;
        }
        let v = x
            .as_f64()
            .filter(|v| (-1.0..=1.).contains(v))
            .ok_or("E_EVIDENCE: E04 signed-unit sample")? as f32;
        let byte = ((v as f64 + 1.) * 127.5).round() as u8;
        // Exact f32 projection, not "close enough to round to this pixel".
        if v != (byte as f64 / 127.5 - 1.) as f32 {
            return Err("E_EVIDENCE: E04 sample not the exact signed-unit RGBA projection".into());
        }
        frames[(i / pixels) % t][(i % pixels) * 4 + i / (pixels * t)] = byte;
    }
    Ok(frames)
}

fn original(
    grid: [usize; 3],
    clip: &[u8],
    notes: &Value,
    media: &Value,
    b: &mut Budget<'_>,
) -> Result<Vec<u8>> {
    let frames = check_pixels(media, grid, b)?;
    let [t, h, w] = grid;
    let plays = u32::try_from(notes["plays"].as_u64().ok_or("E_CLOCK: E04 exact plays")?)?;
    let schedule = &notes["durations"];
    for row in schedule
        .as_array()
        .filter(|v| v.len() == t)
        .ok_or("E_CLOCK: E04 digital schedule")?
    {
        exact(row, &["numerator", "denominator"])?;
        crate::owned_codec::rational(row)?;
    }
    let mut meter = Numeric::new(
        b.limits.memory_bytes / 2,
        b.limits.work.saturating_sub(b.work),
    );
    let observed = owned_video::verify_lossless_export(
        "apng",
        clip,
        &frames,
        w,
        h,
        schedule,
        plays,
        &mut meter,
        b.cancellation(),
    );
    b.charge(meter.work, 0)?;
    observed?;
    let mut frames = frames.into_iter();
    let first = frames.next().ok_or("E_EVIDENCE: E04 frame zero")?;
    if frames.all(|v| v == first) {
        return Err("E_EVIDENCE: E04 temporal source has no changing frames".into());
    }
    Ok(first)
}

fn tokens(lex: &Value, text: &str, capacity: u64, b: &mut Budget<'_>) -> Result<Vec<Value>> {
    if capacity > 1 << 20 || value_bytes(lex, b.limits.memory_bytes, 0)? > b.limits.memory_bytes / 4
    {
        return Err("E_LIMIT: E04 language supervision".into());
    }
    let program = json!({"version":1,"origin":"asterion-developed","encode_only":true,
                       "token_capacity":capacity,"context_encode":{"input":"text","textOnly":true},"tokenizer":lex});
    let mut meter = Numeric::new(
        b.limits.memory_bytes / 2,
        b.limits.work.saturating_sub(b.work),
    );
    let encoded = owned_decode::encode(
        &program,
        &json!({"text":text}),
        &NoParents,
        &mut meter,
        b.cancellation(),
    );
    b.charge(meter.work, 0)?;
    let mut encoded = encoded?;
    let count = encoded["tokenCount"]
        .as_u64()
        .filter(|&n| n >= 3 && n <= capacity)
        .ok_or("E_EVIDENCE: E04 tokens")?;
    let mut ids = std::mem::take(
        encoded["tokens"]["values"]
            .as_array_mut()
            .ok_or("E_MODEL: E04 token result")?,
    );
    ids.truncate(count as usize);
    Ok(ids)
}

fn instruction(
    fields: &Value,
    role: &str,
    notes: &Value,
    profile: &Value,
    lex: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let count = profile["context_capacity"]
        .as_u64()
        .ok_or("E_MODEL: E04 context")?;
    let mut brief = tokens(lex, nonempty(notes, "instruction")?, count, b)?;
    brief.resize(count as usize, json!(0));
    if fields["brief_tokens"] != json!({"dtype":"int32","shape":[1,count],"values":brief}) {
        return Err("E_EVIDENCE: E04 brief not derived from original annotations".into());
    }
    if matches!(
        role,
        "spatial-motion" | "spatial-construction" | "artwork-correspondence"
    ) {
        let n = profile["token_capacity"]
            .as_u64()
            .filter(|&n| n < 1 << 20)
            .ok_or("E_MODEL: E04 planner capacity")?;
        let mut ids = tokens(lex, nonempty(&notes["plans"], role)?, n + 1, b)?;
        let length = ids.len() - 1;
        ids.pop();
        ids.resize(n as usize, json!(0));
        let labels = fields["targets"]["values"]
            .as_array()
            .filter(|v| v.len() == n as usize)
            .ok_or("E_EVIDENCE: E04 target alignment")?;
        if fields["tokens"] != json!({"dtype":"int32","shape":[1,n],"values":ids})
            || labels.iter().enumerate().any(|(i, x)| {
                x.as_f64()
                    != if i + 1 < length {
                        ids[i + 1].as_f64()
                    } else if i < length {
                        Some(2.)
                    } else {
                        Some(-100.)
                    }
            })
        {
            return Err("E_EVIDENCE: E04 teacher forcing differs from the authored plan".into());
        }
    }
    let group = match role {
        "native-conditioning" | "spatial-motion" => Some("construction"),
        "edit-localization" => Some("correction"),
        _ => None,
    };
    if let Some(key) = group {
        for (port, expected) in object(notes, key)? {
            if fields[port] != *expected {
                return Err("E_EVIDENCE: E04 typed construction or edit target changed".into());
            }
        }
    }
    Ok(())
}

pub(super) fn read(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<Vec<Observation>> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["animationProfile"];
    let assets = &source["ownedAssets"];
    let policy = &assets["initialAnimation"];
    exact(policy, &["studies", "declaredBoundaries"])?;
    if policy["declaredBoundaries"].as_array().is_none_or(|v| {
        v.is_empty()
            || v.len() > 64
            || v.iter().any(|x| {
                x.as_str()
                    .is_none_or(|s| s.trim().is_empty() || s.len() > 2048)
            })
    }) {
        return Err("E_EVIDENCE: E04 must state digital study limitations".into());
    }
    let selected = policy["studies"]
        .as_array()
        .filter(|v| !v.is_empty() && v.len() <= 8)
        .ok_or("E_LIMIT: bounded E04 study bank")?;
    let mut grid = [0usize; 3];
    for (i, d) in grid.iter_mut().enumerate() {
        *d = profile["extent"][i]
            .as_u64()
            .filter(|v| (2..=1 << 18).contains(v))
            .ok_or("E_MODEL: E04 clip grid")? as usize;
    }
    let vocab = source["ownedArchitecture"]["vocabulary"]
        .as_u64()
        .filter(|&n| n >= 264)
        .ok_or("E_MODEL: E04 vocabulary")?;
    let (lex, _) = tokenizer(assets, vocab, b)?;
    let stages = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .filter(|v| v.len() == 7)
        .ok_or("E_MODEL: E04 stages")?;
    let samples = request["samples"]
        .as_array()
        .ok_or("E_EVIDENCE: E04 observations")?;
    let mut ids = BTreeSet::new();
    let mut retained = Vec::new();
    let mut accounted = 0;
    for row in selected {
        exact(row, &["apng", "annotations"])?;
        let text = row["annotations"]
            .as_str()
            .filter(|t| !t.trim().is_empty())
            .ok_or("E_EVIDENCE: original digital annotations")?;
        let clip = clip_bytes(row, b)?;
        let a = hash(&clip);
        let d = hash(text.as_bytes());
        if !ids.insert(a.clone()) || !ids.insert(d.clone()) {
            return Err("E_EVIDENCE: duplicate E04 original".into());
        }
        let notes = parse(text.as_bytes(), b)?;
        exact(
            &notes,
            &[
                "schema",
                "clipSha256",
                "durations",
                "plays",
                "instruction",
                "plans",
                "construction",
                "correction",
            ],
        )?;
        exact(
            &notes["plans"],
            &[
                "spatial-motion",
                "spatial-construction",
                "artwork-correspondence",
            ],
        )?;
        exact(
            &notes["construction"],
            &["labels", "fields", "adjacency", "valid"],
        )?;
        exact(&notes["correction"], &["editable", "editable_valid"])?;
        if notes["schema"] != "asterion.digital-animation-study/1" || notes["clipSha256"] != a {
            return Err("E_EVIDENCE: E04 annotations identify a different animation".into());
        }
        let mut first = Vec::new();
        for role in [
            "temporal-codec",
            "temporal-flow",
            "native-conditioning",
            "spatial-motion",
            "spatial-construction",
            "artwork-correspondence",
            "edit-localization",
        ] {
            let at = stages
                .iter()
                .position(|v| v["entry"] == role && v["corpus"] == role)
                .ok_or("E_MODEL: E04 stage identity")?;
            let stage = format!("stage-{at}");
            let digest = if role == "temporal-codec" {
                json!([a])
            } else {
                json!([a, d])
            };
            let mut seen = false;
            for sample in samples {
                b.charge(3, 0)?;
                if sample["stage"] != stage || sample["evidence"] != digest {
                    continue;
                }
                let amount = sample["sampleBytes"]
                    .as_u64()
                    .ok_or("E_TYPE: E04 page extent")?;
                let cap = b
                    .limits
                    .memory_bytes
                    .checked_sub(amount + 2_097_152)
                    .ok_or("E_LIMIT: E04 page")?;
                b.with_memory_cap(cap, |b| {
                    let page = parse(&storage::read(work, sample, b)?, b)?;
                    if page["stage"] != stage || page["evidence"] != digest {
                        return Err("E_EVIDENCE: E04 page does not match signed study".into());
                    }
                    let f = &page["fields"];
                    if role == "temporal-codec" {
                        first = original(grid, &clip, &notes, &f["media"], b)?;
                    } else {
                        instruction(f, role, &notes, profile, &lex, b)?;
                        if matches!(
                            role,
                            "native-conditioning" | "artwork-correspondence" | "edit-localization"
                        ) {
                            let port = if role == "artwork-correspondence" {
                                "media"
                            } else {
                                "image"
                            };
                            let frames = check_pixels(&f[port], [1, grid[1], grid[2]], b)?;
                            if frames[0] != first {
                                return Err(
                                    "E_EVIDENCE: E04 conditioning must use exactly frame zero"
                                        .into(),
                                );
                            }
                        }
                    }
                    Ok(())
                })?;
                seen = true;
                accounted += 1;
            }
            if !seen {
                return Err("E_EVIDENCE: E04 study not visited by all seven stages".into());
            }
        }
        retained.push(Observation {
            clip,
            notes: text.as_bytes().to_vec(),
        });
    }
    if accounted != samples.len()
        || roots(&request["authority"]["originals"])?
            .iter()
            .map(ToString::to_string)
            .collect::<BTreeSet<_>>()
            != ids
    {
        return Err(
            "E_EVIDENCE: E04 selected studies differ from authorized originals or reached samples"
                .into(),
        );
    }
    Ok(retained)
}
