//! Purpose-bound private paired lowering. Read-only inspection is never a grant.
//! Both authenticated V2 journals stay open until the caller-owned temporary
//! pack is complete. Independent verification replays exactly the same scope
//! without returning a pack or granting issuance.
use super::super::{
    bootstrap_authority, exact, operative, parse, AtomicBool, Budget, Digest, Grant, Result, Value,
};
use super::{budget, reopen, sha, Reopened};
use crate::neutral::identity::NamespaceId;
use std::{
    collections::BTreeSet,
    time::{SystemTime, UNIX_EPOCH},
};

const SCOPE: &str = "asterion.initial-native-genesis-pair-lowering/1";
const CREATOR_SCOPE: &str = "asterion.initial-native-genesis-creator-lowering/1";
const OPERATIONAL_CREATOR_SCOPE: &str = "asterion.integrated-creator-initialization/1";

// Java authenticates the observer with an independently enrolled key. The
// operator's scope commits the full, unmodified gate bytes, not just a seed
// label, and no unsigned witness can flow through the normal pair ABI.
pub(super) struct Witness<'a> {
    pub raw: &'a [u8],
    pub statement: &'a [u8],
    pub signature: &'a [u8],
    pub checker: &'a [u8],
}

fn check_creator(
    scope: &Value,
    witness: &Witness<'_>,
    target: &Reopened,
    resolver: &Reopened,
    b: &mut Budget<'_>,
) -> Result<(Value, String)> {
    b.charge((witness.raw.len() as u64) * 4, 0)?;
    if scope["creatorGateSha256"] != sha(witness.raw) {
        return Err("E_INTEGRITY: Creator authorization names different gate bytes".into());
    }
    let mut gate = parse(witness.raw, b)?;
    exact(&gate, &["schema", "predecessors", "preCreator"])?;
    let shadow = &gate["preCreator"];
    if gate["schema"] != "asterion.initial-native-pre-creator-gate/1"
        || shadow["signed"].as_str().map(str::as_bytes) != Some(witness.statement)
        || shadow["signatureDerHex"] != super::hex(witness.signature)
        || shadow["checkerSpkiHex"] != super::hex(witness.checker)
        || witness.signature.is_empty()
        || witness.statement.is_empty()
        || witness.checker.is_empty()
    {
        return Err("E_PERMISSION: independent Creator checker or K06 statement differs".into());
    }
    let mut reserved = BTreeSet::new();
    for job in [target, resolver] {
        reserved.extend(super::super::roots(&job.request["authority"]["originals"])?);
        reserved.extend(super::super::inherited_roots(&job.proof)?);
        for page in job.request["samples"]
            .as_array()
            .ok_or("E_EVIDENCE: Creator samples")?
        {
            b.charge(128, 0)?;
            reserved.insert(pin(&page["sampleSha256"])?);
        }
    }
    let prefix = gate["predecessors"]
        .as_array()
        .filter(|v| v.len() == 15)
        .ok_or("E_AUTHORITY: ordered Creator predecessors required")?;
    if prefix
        .iter()
        .any(|row| row["namespace"] == target.row["job"] || row["namespace"] == resolver.row["job"])
    {
        return Err("E_AUTHORITY: Creator predecessors cannot alias training jobs".into());
    }
    gate["namespace"] = scope["namespace"].clone();
    gate["profile"] = scope["target"]["profile"].clone();
    gate["operatorSpkiPin"] = scope["operatorSpkiPin"].clone();
    gate["signerSha256"] = scope["hostSpkiPin"].clone();
    bootstrap_authority::check_creator_gate(&gate, &reserved, b)?;
    Ok((gate, sha(witness.statement)))
}

const PINS: [&str; 7] = [
    "approvalBinding",
    "checkpointSha256",
    "job",
    "modelRevision",
    "profile",
    "requestSha256",
    "selectorDigest",
];
const INDEPENDENT_PINS: [&str; 5] = [
    "checkpointSha256",
    "job",
    "modelRevision",
    "requestSha256",
    "selectorDigest",
];

pub(super) struct Journal<'a> {
    pub request: &'a [u8],
    pub progress: &'a [u8],
    pub grant: Grant,
}
pub(super) struct Review<'a> {
    pub lineage: &'a [u8],
    pub plan: &'a [u8],
}

fn pin(value: &Value) -> Result<Digest> {
    let literal = value.as_str().ok_or("E_TYPE: Genesis pair digest")?;
    let parsed: Digest = literal.parse()?;
    if parsed == Digest::default() || parsed.to_string() != literal {
        return Err("E_INTEGRITY: noncanonical Genesis pair digest".into());
    }
    Ok(parsed)
}

fn instant() -> Result<u64> {
    Ok(u64::try_from(
        SystemTime::now().duration_since(UNIX_EPOCH)?.as_millis(),
    )?)
}

fn check_time(scope: &Value, now: u64) -> Result<()> {
    let start = scope["notBeforeUtcMs"].as_u64().unwrap_or(0);
    let end = scope["expiresAtUtcMs"].as_u64().unwrap_or(0);
    if start == 0 || start > now || now >= end || end > 9_007_199_254_740_991 {
        return Err("E_PERMISSION: Genesis pair authorization outside its live window".into());
    }
    Ok(())
}

fn validate_scope(scope: &Value, host: Digest, operator: Digest, creator: bool) -> Result<()> {
    let operational = scope["schema"] == OPERATIONAL_CREATOR_SCOPE;
    if creator && operational {return Err("E_PERMISSION: operational initialization is not independent qualification".into());}
    let mut fields = vec![
        "authorityEpoch",
        "expiresAtUtcMs",
        "heldOutSha256",
        "hostSpkiPin",
        "maximumSourceBytes",
        "namespace",
        "notBeforeUtcMs",
        "operatorSpkiPin",
        "resolver",
        "schema",
        "target",
    ];
    if creator {
        fields.push("creatorGateSha256");
        pin(&scope["creatorGateSha256"])?;
    }
    exact(scope, &fields)?;
    let namespace = operative::field(scope, "namespace")?;
    let _: NamespaceId = namespace.parse()?;
    if scope["schema"] != (if creator { CREATOR_SCOPE } else if operational { OPERATIONAL_CREATOR_SCOPE } else { SCOPE })
        || host != pin(&scope["hostSpkiPin"])?
        || operator != pin(&scope["operatorSpkiPin"])?
        || operator == host
        || scope["authorityEpoch"]
            .as_u64()
            .is_none_or(|v| v > i64::MAX as u64)
        || scope["maximumSourceBytes"]
            .as_u64()
            .is_none_or(|v| !(1..=9_007_199_254_740_991u64).contains(&v))
    {
        return Err(
            "E_PERMISSION: distinct signed private lowering operator and bounded scope required"
                .into(),
        );
    }
    for name in ["target", "resolver"] {
        let selection = &scope[name];
        exact(selection, &PINS)?;
        let job = operative::field(selection, "job")?;
        let _: NamespaceId = job.parse()?;
        let valid = if name == "resolver" {
            selection["profile"] == "E07"
        } else if creator || operational {
            selection["profile"] == "E09"
        } else {
            matches!(
                selection["profile"].as_str(),
                Some("E01" | "E02" | "E03" | "E04" | "E05" | "E06" | "E08")
            )
        };
        if namespace == job || !valid {
            return Err(
                "E_PERMISSION: distinct supported target, E07 and output owners required".into(),
            );
        }
        for field in PINS.iter().filter(|v| !matches!(**v, "job" | "profile")) {
            pin(&selection[*field])?;
        }
    }
    if INDEPENDENT_PINS
        .iter()
        .any(|k| scope["target"][*k] == scope["resolver"][*k])
    {
        return Err("E_PERMISSION: aliased Genesis journals".into());
    }
    Ok(())
}

fn held_out(scope: &Value, b: &mut Budget<'_>) -> Result<BTreeSet<Digest>> {
    let rows = scope["heldOutSha256"]
        .as_array()
        .filter(|v| v.len() <= 4096)
        .ok_or("E_LIMIT: bounded Genesis pair held-out set")?;
    let mut previous = None;
    let mut held = BTreeSet::new();
    for row in rows {
        b.charge(128, 0)?;
        let digest = pin(row)?;
        if previous.is_some_and(|p| p >= digest) {
            return Err("E_EVIDENCE: exact ordered disjoint held-out digests required".into());
        }
        previous = Some(digest);
        held.insert(digest);
    }
    Ok(held)
}

fn validate_reopened(
    selection: &Value,
    reopened: &Reopened,
    held: &BTreeSet<Digest>,
    b: &mut Budget<'_>,
) -> Result<()> {
    if PINS.iter().any(|k| selection[*k] != reopened.row[*k])
        || reopened.row["productionSourceBound"] != true
    {
        return Err(
            "E_STALE: authenticated private model or bound production source differs".into(),
        );
    }
    bootstrap_authority::check_model_held_out(
        &reopened.request,
        &reopened.proof,
        &reopened.checked,
        held,
        b,
    )
}

// A compiler is deliberately not enough to obtain this scope. Java verifies
// the detached signatures on private copies against separately enrolled keys.
pub(super) fn lower(
    target: Journal<'_>,
    resolver: Journal<'_>,
    raw: &[u8],
    host: Digest,
    operator: Digest,
    memory: u64,
    plan_limit: usize,
    review: Option<Review<'_>>,
    witness: Option<Witness<'_>>,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    compile: impl FnOnce(
        &Reopened,
        &Reopened,
        Option<&str>,
        &str,
        &str,
        u64,
        u64,
        &mut dyn FnMut(&[u8]) -> Result<()>,
        &mut Budget<'_>,
        &AtomicBool,
    ) -> Result<Vec<u8>>,
) -> Result<Vec<u8>> {
    let c = AtomicBool::new(false);
    let mut b = budget(memory, plan_limit, &c)?;
    b.limits.read_bytes = super::storage::read_window(target.grant.maximum)? + super::storage::read_window(resolver.grant.maximum)?;
    let scope = parse(raw, &mut b)?;
    if scope["schema"] == OPERATIONAL_CREATOR_SCOPE && (review.is_some() || witness.is_some()) {
        return Err("E_PERMISSION: integrated initialization cannot issue an empirical acceptance receipt".into());
    }
    validate_scope(&scope, host, operator, witness.is_some())?;
    check_time(&scope, instant()?)?;
    let roster = scope["heldOutSha256"].as_array().map_or(0, Vec::len);
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(u64::try_from(roster)?.saturating_mul(128))
        .ok_or("E_RESOURCE_EXHAUSTED: Genesis pair held-out index")?;
    let held = held_out(&scope, &mut b)?;
    let target_home = target.grant.root.parent().and_then(|p| p.parent());
    let resolver_home = resolver.grant.root.parent().and_then(|p| p.parent());
    if target_home.is_none()
        || target_home != resolver_home
        || target.grant.root == resolver.grant.root
    {
        return Err("E_PERMISSION: paired dedicated directories must share one workspace".into());
    }
    for (kind, journal) in [("target", &target), ("resolver", &resolver)] {
        b.charge(
            u64::try_from(journal.request.len() + journal.progress.len())?.saturating_mul(2),
            0,
        )?;
        if scope[kind]["requestSha256"] != sha(journal.request)
            || scope[kind]["checkpointSha256"] != sha(journal.progress)
        {
            return Err("E_STALE: exact signed journal bytes changed".into());
        }
    }
    let target_open = reopen(
        target.request,
        target.progress,
        host,
        &target.grant,
        false,
        true,
        &mut b,
        &c,
    )?;
    validate_reopened(&scope["target"], &target_open, &held, &mut b)?;
    let resolver_open = reopen(
        resolver.request,
        resolver.progress,
        host,
        &resolver.grant,
        false,
        false,
        &mut b,
        &c,
    )?;
    validate_reopened(&scope["resolver"], &resolver_open, &held, &mut b)?;
    let creator = witness
        .as_ref()
        .map(|w| check_creator(&scope, w, &target_open, &resolver_open, &mut b))
        .transpose()?;
    let namespace = operative::field(&scope, "namespace")?;
    let epoch = scope["authorityEpoch"]
        .as_u64()
        .ok_or("E_TYPE: Genesis pair epoch")?;
    let maximum = scope["maximumSourceBytes"]
        .as_u64()
        .ok_or("E_TYPE: Genesis pair pack grant")?;
    b.charge(u64::try_from(raw.len())?, 0)?;
    let scope_sha256 = sha(raw);
    // The operator signed the exact scope, lineage, and complete compact plan
    // outside JNI. The plan embeds this scope's digest and both acquired
    // selections. Requiring canonical bytes from the same pure lowering
    // binds every source extent and content digest, not a caller's projection.
    let verified = review.as_ref().map(|review| -> Result<_> {
        let bytes = u64::try_from(review.lineage.len().checked_add(review.plan.len())
            .ok_or("E_LIMIT: pair verification envelope")?)?;
        b.limits.memory_bytes = b.limits.memory_bytes.checked_sub(bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: retained pair verification envelope")?;
        b.charge(bytes.checked_mul(2).ok_or("E_LIMIT: pair verification digest work")?, 0)?;
        let signed_plan = sha(review.plan);
        let lineage_sha = sha(review.lineage);
        let lineage = parse(review.lineage, &mut b)?;
        if creator.as_ref().is_some_and(|(gate,_)|lineage["predecessors"]!=gate["predecessors"] || lineage["preCreator"]!=gate["preCreator"]) {
            return Err("E_AUTHORITY: Creator issuance changes the signed predecessors or reviewed K06".into());
        }
        if lineage["namespace"] != namespace
            || lineage["operatorSpkiPin"] != operator.to_string()
            || lineage["planSha256"] != signed_plan
            || lineage["heldOutSha256"] != scope["heldOutSha256"]
            || PINS.iter().chain(["signerSha256"].iter())
                .any(|k| lineage[*k] != target_open.row[*k])
        {
            return Err("E_STALE: signed issuance lineage does not bind this exact pair, held-out set and plan".into());
        }
        bootstrap_authority::admit(&target_open.request, &target_open.proof, &lineage,
            &target_open.checked, &mut b)?;
        Ok((lineage_sha, signed_plan))
    }).transpose()?;
    check_time(&scope, instant()?)?;
    let result = compile(
        &target_open,
        &resolver_open,
        creator.as_ref().map(|(_, digest)| digest.as_str()),
        &scope_sha256,
        namespace,
        epoch,
        maximum,
        &mut |block| {
            check_time(&scope, instant()?)?;
            // The verification operation is strictly read-only. The caller
            // must still independently rehash the actual pack it retained.
            if review.is_some() {
                Ok(())
            } else {
                sink(block)
            }
        },
        &mut b,
        &c,
    )?;
    check_time(&scope, instant()?)?;
    if let Some(review) = review {
        let (lineage_sha, plan_sha) = verified.ok_or("E_INTERNAL: pair verification receipt")?;
        if result.as_slice() != review.plan {
            return Err(
                "E_INTEGRITY: signed plan differs from exact paired native lowering".into(),
            );
        }
        let receipt = super::super::json!({
            "schema":"asterion.initial-native-genesis-pair-verification/1",
            "scopeSha256":scope_sha256,"lineageSha256":lineage_sha,"planSha256":plan_sha,
            "namespace":namespace,"profile":target_open.row["profile"],"job":target_open.row["job"],
            "modelRevision":target_open.row["modelRevision"],"selectorDigest":target_open.row["selectorDigest"],
            "resolverJob":resolver_open.row["job"],"resolverRevision":resolver_open.row["modelRevision"],
            "resolverSelectorDigest":resolver_open.row["selectorDigest"],"operatorSpkiPin":operator.to_string(),
            "productionSourceBound":true,"verified":true,"packageCreated":false,
            "accepted":false,"qualityVerified":false,"canonicalWrite":false
        });
        drop(result);
        return super::document(&receipt, super::PROGRESS, &mut b, &c);
    }
    Ok(result)
}
