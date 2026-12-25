//! E09 literal UTF-8 observation, not an external embedding or a transcription.
//! The private journal keeps the original; no text is copied to the registry.
use super::super::{bootstrap_lower, NoParents, Numeric};
use super::{check_fields, exact, json, operative, parse, Budget, Result, Value};
use sha2::{Digest, Sha256};

fn selected(request: &Value) -> bool {
    request["profile"] == "E09"
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

pub(super) fn project(
    request: &Value,
    role: &str,
    sample: &mut Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    if selected(request)
        && request["proposal"]["architecture"]["source"]["ownedAssets"]
            .get("initialCreator")
            .is_some()
    {
        bootstrap_lower::check_creator_page(request, role, sample, b)?;
        bootstrap_lower::project_creator_full_pair(request,role,sample,b)?;
    }
    if !selected(request) || role != "source-text" {
        return Ok(());
    }
    exact(sample, &["stage", "evidence", "creatorText", "fields"])?;
    exact(&sample["fields"], &["tokens", "targets"])?;
    let raw = sample["creatorText"]
        .as_str()
        .filter(|s| !s.is_empty() && s.len() <= 1 << 20)
        .ok_or("E_EVIDENCE: exact nonempty E09 text required")?
        .as_bytes();
    b.charge(raw.len() as u64 + 1, 0)?;
    if sample["evidence"][0] != format!("{:x}", Sha256::digest(raw)) {
        return Err("E_INTEGRITY: E09 original text digest differs".into());
    }
    let proposal = &request["proposal"];
    let source = &proposal["architecture"]["source"];
    let maximum = proposal["acquisition"]["maximum_sample_bytes"]
        .as_u64()
        .ok_or("E_LIMIT: E09 tensor budget")?;
    let capacity = source["creatorProfile"]["context_capacity"]
        .as_u64()
        .filter(|n| *n >= 3 && *n <= maximum / 4)
        .ok_or("E_LIMIT: E09 context outside numerical grant")?;
    let vocabulary = source["ownedArchitecture"]["vocabulary"]
        .as_u64()
        .ok_or("E_MODEL: E09 vocabulary")?;
    // The shared tokenizer builder enforces the 64 KiB expansion limit.
    // Leave room for its maps and JSON projection before numerical work.
    let available = b
        .limits
        .memory_bytes
        .checked_sub(16 << 20)
        .ok_or("E_RESOURCE_EXHAUSTED: E09 tokenizer")?;
    let (tokenizer, _) = bootstrap_lower::tokenizer(&source["ownedAssets"], vocabulary, b)?;
    let mut program = json!({"version":1,"origin":"asterion-developed","encode_only":true,
        "context_encode":{"input":"creatorText","textOnly":true},"token_capacity":capacity});
    program["tokenizer"] = tokenizer;
    let mut numeric = Numeric::new(available, b.limits.work.saturating_sub(b.work));
    let encoded =
        crate::owned_decode::encode(&program, sample, &NoParents, &mut numeric, b.cancellation());
    b.record_observed(numeric.work, 0, false)?;
    let mut tensor = encoded?["tokens"].take();
    tensor["dtype"] = json!("int32");
    let held = crate::native_program::value_bytes(&tensor, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: E09 context")?;
    sample["fields"]["source_text"] = tensor;
    sample
        .as_object_mut()
        .ok_or("E_TYPE: E09 observation")?
        .remove("creatorText");
    Ok(())
}

pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    let stage = operative::field(row, "stage")?;
    let index = stage
        .strip_prefix("stage-")
        .ok_or("E_MODEL: E09 sample stage")?
        .parse::<usize>()?;
    let plan = &request["proposal"]["acquisition"];
    let role = operative::field(&plan["stages"][index], "corpus")?;
    if role != "source-text"
        && request["proposal"]["architecture"]["source"]["ownedAssets"]
            .get("initialCreator")
            .is_none()
    {
        return Ok(());
    }
    let memory = b.limits.memory_bytes.saturating_sub(raw.len() as u64);
    b.with_memory_cap(memory, |b| {
        let mut sample = parse(raw, b)?;
        if sample["stage"] != stage || sample["evidence"] != row["evidence"] {
            return Err("E_INTEGRITY: E09 source index differs".into());
        }
        project(request, role, &mut sample, b)?;
        let maximum = plan["maximum_sample_bytes"]
            .as_u64()
            .ok_or("E_LIMIT: E09 sample bytes")?;
        check_fields(&sample, maximum, b)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn exact_unicode_original_replayed_with_its_own_merges() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &cancel);
        let mut request = json!({"profile":"E09","proposal":{"architecture":{"source":{
            "purpose":"initial-owned-acquisition","creatorProfile":{"context_capacity":6},
            "ownedArchitecture":{"vocabulary":265},"ownedAssets":{"tokenizer":{"merges":[[203,177]]}}}},
            "acquisition":{"maximum_sample_bytes":1024,"stages":[{"corpus":"source-text"}]}}});
        let digest = format!("{:x}", Sha256::digest("é!".as_bytes()));
        let base = json!({"stage":"stage-0","creatorText":"é!","evidence":[digest],"fields":{
            "tokens":{"dtype":"int32","shape":[1,1],"values":[1]},
            "targets":{"dtype":"f32le","shape":[1,1],"values":[2]}}});
        let mut sample = base.clone();
        project(&request, "source-text", &mut sample, &mut b)?;
        assert_eq!(
            sample["fields"]["source_text"]["values"],
            json!([1, 264, 41, 2, 0, 0])
        );
        assert!(sample.get("creatorText").is_none());
        verify(&request, &base, &serde_json::to_vec(&base)?, &mut b)?;
        let mut altered = base.clone();
        altered["creatorText"] = json!("e\u{301}!");
        assert!(verify(&request, &base, &serde_json::to_vec(&altered)?, &mut b).is_err());
        let mut injected = base.clone();
        injected["fields"]["source_text"] = sample["fields"]["source_text"].clone();
        assert!(project(&request, "source-text", &mut injected, &mut b).is_err());
        request["proposal"]["architecture"]["source"]["creatorProfile"]["context_capacity"] =
            json!(3);
        assert!(project(&request, "source-text", &mut base.clone(), &mut b).is_err());
        Ok(())
    }
}
