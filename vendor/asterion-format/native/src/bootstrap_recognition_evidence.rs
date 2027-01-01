//! Reopen the same authorized pages already projected by initial_recognition
//! under the retained work lease. Never copy labels, a feature tensor, a
//! decoder answer, or a requester's path into a private resource.
use super::*;

pub(super) struct Studies {
    pub originals: BTreeMap<String, (&'static str, Vec<u8>)>,
    pub stages: BTreeMap<String, BTreeSet<String>>,
    pub pages: BTreeMap<String, BTreeSet<String>>,
}

fn unpack_with_limit(page: &Value, sha: &str, maximum:usize, b: &mut Budget<'_>) -> Result<Vec<u8>> {
    exact(page, &["stage", "evidence", "fields", "recognition"])?;
    // A verified page can legitimately contain no additional measured
    // fields. Require the exact object envelope, not at least one key;
    // only the independently decoded original supplies the input pixels.
    if page["fields"].as_object().ok_or("E_TYPE: actual E08 sample fields object")?.contains_key("image") {
        return Err("E_EVIDENCE: manually supplied E08 pixels".into());
    }
    let text = page["recognition"]
        .as_str()
        .ok_or("E_ENCODING: absent E08 original")?;
    if text.is_empty() || text.len() >= maximum || text.len() % 2 != 0 || !text.is_ascii() {
        return Err("E_LIMIT: E08 bounded original bytes".into());
    }
    b.charge(text.len() as u64 * 4 + 1, 0)?;
    let mut raw = Vec::new();
    raw.try_reserve_exact(text.len() / 2)?;
    for (i, pair) in text.as_bytes().chunks_exact(2).enumerate() {
        if i % 4096 == 0 {
            b.check()?;
        }
        if !pair
            .iter()
            .all(|v| v.is_ascii_digit() || matches!(v, b'a'..=b'f'))
        {
            return Err("E_ENCODING: noncanonical E08 original".into());
        }
        raw.push(u8::from_str_radix(std::str::from_utf8(pair)?, 16)?);
    }
    if hash(&raw) != sha {
        return Err("E_INTEGRITY: E08 original changed".into());
    }
    Ok(raw)
}

#[cfg(test)]
fn unpack(page:&Value,sha:&str,b:&mut Budget<'_>)->Result<Vec<u8>>{unpack_with_limit(page,sha,1<<20,b)}

pub(super) fn observe(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<Studies> {
    let auth = &request["authority"];
    let arch = &request["proposal"]["architecture"];
    let assets = &arch["source"]["ownedAssets"];
    let approved = object(assets, "initialRecognition")?;
    let pins = super::super::super::roots(&auth["originals"])?;
    let plan = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .ok_or("E_EVIDENCE: E08 plan")?;
    let index = request["samples"]
        .as_array()
        .ok_or("E_EVIDENCE: E08 samples")?;
    if request["profile"] != "E08"
        || auth["partition"] != "construction"
        || auth["learningAllowed"] != true
        || auth["sealedTruth"] != false
        || arch["source"]["purpose"] != "initial-owned-acquisition"
        || !(1..=16).contains(&pins.len())
        || pins.len() != approved.len()
        || !pins.iter().all(|d| approved.contains_key(&d.to_string()))
        || plan.len() != 4
    {
        return Err("E_PERMISSION: E08 approved construction media required".into());
    }
    let mut slots = BTreeMap::new();
    for (i, s) in plan.iter().enumerate() {
        let role = nonempty(s, "entry")?;
        if s["corpus"] != role
            || !matches!(
                role,
                "perception"
                    | "native-observation"
                    | "native-conditioning"
                    | "observation-correction"
            )
        {
            return Err("E_EVIDENCE: E08 unexpected role".into());
        }
        slots.insert(format!("stage-{i}"), role.to_string());
    }
    let mut evidence = Studies {
        originals: BTreeMap::new(),
        stages: BTreeMap::new(),
        pages: BTreeMap::new(),
    };
    let wide=arch["source"]["recognitionProfile"]["id"]=="visual-regions-64-v2";
    let maximum=if wide{(4<<20)-(256<<10)+1}else{1<<20};
    let mut held = 0u64;
    for row in index {
        let role = slots
            .get(nonempty(row, "stage")?)
            .ok_or("E_EVIDENCE: E08 unknown stage")?;
        let sha = row["evidence"]
            .as_array()
            .filter(|v| v.len() == 1)
            .and_then(|v| v[0].as_str())
            .ok_or("E_EVIDENCE: E08 one original required")?;
        let mime = match approved.get(sha).and_then(Value::as_str) {
            Some("png") => "image/png",
            Some("jpeg") => "image/jpeg",
            Some("webp") => "image/webp",
            _ => return Err("E_PERMISSION: E08 unselected image".into()),
        };
        // storage::verify has already authenticated, decoded and resampled
        // every compressed original under this same signed request. Reopen
        // its exact sample SHA here rather than trusting a replacement tensor.
        let room = b
            .limits
            .memory_bytes
            .checked_sub(held + if wide{8<<20}else{2<<20})
            .ok_or("E_RESOURCE_EXHAUSTED: E08 retained originals")?;
        let raw = b.with_memory_cap(room, |b| {
            let page = parse(&storage::read(work, row, b)?, b)?;
            if page["evidence"] != row["evidence"] || page["stage"] != row["stage"] {
                return Err("E_EVIDENCE: E08 index substitution".into());
            }
            unpack_with_limit(&page, sha, maximum, b)
        })?;
        if !evidence.originals.contains_key(sha) {
            held += raw.len() as u64;
            evidence.originals.insert(sha.to_owned(), (mime, raw));
        }
        evidence
            .stages
            .entry(role.clone())
            .or_default()
            .insert(sha.to_owned());
        evidence
            .pages
            .entry(role.clone())
            .or_default()
            .insert(nonempty(row, "sampleSha256")?.to_owned());
    }
    if evidence.stages.len()!=4||evidence.originals.len()!=approved.len()||
        wide&&evidence.stages.values().any(|roots|roots.len()!=approved.len()||!approved.keys().all(|sha|roots.contains(sha))) {
        return Err("E_EVIDENCE: E08 missing role or unobserved source".into());
    }
    Ok(evidence)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn exact_original_not_reprojected_input() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        let mut page =
            json!({"stage":"stage-0","evidence":["s"],"recognition":"a021ff","fields":{}});
        let raw = [0xa0, 0x21, 0xff];
        let pin = hash(&raw);
        assert_eq!(unpack(&page, &pin, &mut b)?, raw);
        for changed in ["a0", "a021Fe", "a021fg", "a021f", "a021fe", "A021FF"] {
            page["recognition"] = json!(changed);
            assert!(unpack(&page, &pin, &mut b).is_err());
        }
        page["recognition"] = json!("a021ff");
        page["fields"]=json!([]);
        assert!(unpack(&page,&pin,&mut b).is_err());
        page["fields"]=json!({});
        page["fields"]["image"] = json!({"values":[1]});
        assert!(unpack(&page, &pin, &mut b).is_err());
        // 64 KiB is the ASCII *identifier* ceiling, not the original limit.
        page["fields"] = json!({});
        let large = vec![171u8; 65537];
        page["recognition"] = json!("ab".repeat(large.len()));
        assert_eq!(unpack(&page, &hash(&large), &mut b)?, large);
        Ok(())
    }
}
