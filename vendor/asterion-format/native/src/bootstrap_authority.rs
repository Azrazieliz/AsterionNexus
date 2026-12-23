//! Admission for the direct first-edition path only. This never grants a
//! signature, performs a measurement or accepts a model. The caller verifies
//! the detached lineage and plan, independently pinned checker signature,
//! exact request/progress bytes and retained spans before using this result.
//! A receptor's ordinary E09 session is intentionally not an input.
use super::{exact, parse, roots, lineage_roots, inherited_roots, storage, value_bytes};
use crate::{
    neutral::identity::{Digest, NamespaceId, Profile},
    operative::{self, field, Budget},
    owned_graph::Checked,
    Result,
};
use serde_json::{json, Value};
use sha2::{Digest as Hash, Sha256};
use std::collections::{BTreeMap, BTreeSet};

const ORDER: [&str; 16] = [
    "K01", "K02", "K03", "K04", "K05", "K06", "K07", "E01", "E02", "E03", "E04", "E05", "E06",
    "E07", "E08", "E09",
];
const METRICS: [&str; 4] = [
    "analytic_mechanisms",
    "honest_entry_status",
    "D23/seed_tip_endpoint_metres",
    "D23/seed_tip_endpoint_velocity_metres_per_second",
];

fn pin(value: &Value) -> Result<Digest> {
    let digest: Digest = value.as_str().ok_or("E_TYPE: Genesis digest")?.parse()?;
    if digest == Digest::default() {
        return Err("E_INTEGRITY: zero Genesis pin".into());
    }
    Ok(digest)
}

fn roster(lineage: &Value, profile: &str, b: &mut Budget<'_>) -> Result<()> {
    let expected = ORDER
        .iter()
        .position(|v| *v == profile)
        .ok_or("E_PROFILE: first edition")?;
    let rows = lineage["predecessors"]
        .as_array()
        .filter(|v| v.len() == expected)
        .ok_or("E_AUTHORITY: missing, extra or circular predecessor")?;
    let mut owners = BTreeSet::from([field(lineage, "namespace")?.parse::<NamespaceId>()?]);
    let mut files = BTreeSet::new();
    for (name, row) in ORDER.iter().zip(rows) {
        b.branch()?;
        exact(
            row,
            &[
                "profile",
                "namespace",
                "revision",
                "manifestChunk",
                "closureDigest",
                "candidateSha256",
            ],
        )?;
        for key in ["revision", "manifestChunk", "closureDigest"] {
            pin(&row[key])?;
        }
        if field(row, "profile")? != *name
            || !owners.insert(field(row, "namespace")?.parse()?)
            || !files.insert(pin(&row["candidateSha256"])?)
        {
            return Err(
                "E_AUTHORITY: distinct ordered first-edition owners and originals required".into(),
            );
        }
    }
    Ok(())
}

fn checker_digest(hex: &str) -> Result<Digest> {
    if !(2..=1024).contains(&hex.len())
        || hex.len() % 2 != 0
        || !hex
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
    {
        return Err("E_AUTHORITY: noncanonical checker public key".into());
    }
    let mut sha = Sha256::new();
    for i in (0..hex.len()).step_by(2) {
        sha.update([u8::from_str_radix(&hex[i..i + 2], 16)?]);
    }
    Ok(Digest(sha.finalize().into()))
}

// Reparse the exact signed bytes, not a reconstruction of the observer's JSON.
// The signature and independent allocation are authenticated outside this
// routine. Only their public pins, never the protected truth, cross this gate.
fn motion(lineage: &Value, originals: &BTreeSet<Digest>, b: &mut Budget<'_>) -> Result<()> {
    let envelope = &lineage["preCreator"];
    if lineage["profile"] != "E09" {
        return if envelope.is_null() {
            Ok(())
        } else {
            Err("E_AUTHORITY: premature Creator witness".into())
        };
    }
    exact(
        envelope,
        &["signed", "signatureDerHex", "checkerSpkiHex", "frozen"],
    )?;
    let checker = checker_digest(field(envelope, "checkerSpkiHex")?)?;
    let signature = field(envelope, "signatureDerHex")?;
    let raw = field(envelope, "signed")?;
    if checker == pin(&lineage["operatorSpkiPin"])?
        || checker == pin(&lineage["signerSha256"])?
        || !(16..=144).contains(&signature.len())
        || signature.len() % 2 != 0
        || !signature
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
        || raw.is_empty()
        || raw.len() > 96 << 10
    {
        return Err("E_AUTHORITY: separate bounded independent K06 checker required".into());
    }
    let record = parse(raw.as_bytes(), b)?;
    let frozen = &envelope["frozen"];
    let result = &record["seedObservation"];
    exact(
        &record,
        &["schema", "creatorNamespace", "seed", "seedObservation"],
    )?;
    exact(
        frozen,
        &[
            "profile",
            "gate",
            "fixtures",
            "identity",
            "requestDigest",
            "truthDigest",
            "workedEquations",
            "instruments",
        ],
    )?;
    exact(
        result,
        &[
            "task",
            "requestDigest",
            "truthDigest",
            "observedSeedDigest",
            "instruments",
        ],
    )?;
    if record["schema"] != "nexus.pre-creator-observation/1"
        || record["creatorNamespace"] != lineage["namespace"]
        || record["seed"] != lineage["predecessors"][5]
        || frozen["profile"] != "K06"
        || frozen["gate"] != "G11"
        || frozen["fixtures"] != json!(["D23"])
        || field(frozen, "identity")?.trim().is_empty()
        || result["task"] != frozen["identity"]
        || result["requestDigest"] != frozen["requestDigest"]
        || result["truthDigest"] != frozen["truthDigest"]
        || frozen["workedEquations"] != json!(&METRICS[2..])
    {
        return Err(
            "E_AUTHORITY: pre-Creator D23 is not bound to this exact K06 and frozen trial".into(),
        );
    }
    for key in ["requestDigest", "truthDigest", "observedSeedDigest"] {
        if originals.contains(&pin(&result[key])?) {
            return Err("E_EVIDENCE: evaluation data may not train the first Creator".into());
        }
    }
    let allocation = &frozen["instruments"];
    let observed = &result["instruments"];
    exact(allocation, &METRICS)?;
    exact(observed, &METRICS)?;
    for (i, key) in METRICS.iter().enumerate() {
        b.branch()?;
        let expected = &allocation[*key];
        let actual = &observed[*key];
        let identity = if i < 2 {
            format!("G11/D23/K06/{key}")
        } else {
            key.to_string()
        };
        exact(expected, &["owner", "revision", "kind", "identity"])?;
        exact(actual, &["owner", "revision", "inputDigest", "receipt"])?;
        pin(&actual["revision"])?;
        let receipt = &actual["receipt"];
        if expected["kind"] != "exact"
            || expected["identity"] != identity
            || field(expected, "owner")?.trim().is_empty()
            || actual["owner"] != expected["owner"]
            || actual["revision"] != expected["revision"]
            || originals.contains(&pin(&actual["inputDigest"])?)
            || !(receipt.as_str().is_some_and(|s| !s.trim().is_empty())
                || receipt.as_object().is_some_and(|o| !o.is_empty()))
        {
            return Err("E_AUTHORITY: missing or mismatched independent D23 instrument".into());
        }
    }
    Ok(())
}

// A signed Creator permission is not an issuance lineage: the plan does
// not exist yet. Require the exact same ordered prefix and frozen independent
// measurement, including evaluation separation from *both* input journals.
pub(super) fn check_creator_gate(
    lineage: &Value,
    excluded: &BTreeSet<Digest>,
    b: &mut Budget<'_>,
) -> Result<()> {
    if lineage["profile"] != "E09" {
        return Err("E_PERMISSION: reserved Creator gate".into());
    }
    roster(lineage, "E09", b)?;
    motion(lineage, excluded, b)
}

fn hashes(list: &Value, maximum: usize, b: &mut Budget<'_>) -> Result<BTreeSet<Digest>> {
    let values = list
        .as_array()
        .filter(|v| v.len() <= maximum)
        .ok_or("E_LIMIT: bounded Genesis digest set")?;
    let mut out = BTreeSet::new();
    for value in values {
        b.charge(128, 0)?;
        if !out.insert(pin(value)?) {
            return Err("E_EVIDENCE: repeated Genesis digest".into());
        }
    }
    Ok(out)
}

// Reuse the kernel's lowered recipe: raw objective names are not the exact
// pointer-normalized targets hashed by AdamW. Only consumed samples count.
fn stages(
    request: &Value,
    proof: &Value,
    checked: &Checked,
    originals: &BTreeSet<Digest>,
    held_out: &BTreeSet<Digest>,
    b: &mut Budget<'_>,
) -> Result<()> {
    let saved = &proof["checkpoint"];
    let hash = |domain: &str, v: &Value, b: &mut Budget<'_>| {
        // The value itself is already resident. Reserve the peak canonical
        // sort/normalization scratch before hashing potentially large graphs.
        let scratch = operative::canonical_scratch(v, &mut |w| b.charge(w, 0))?;
        if scratch > b.limits.memory_bytes / 2 {
            return Err("E_RESOURCE_EXHAUSTED: Genesis fingerprint scratch".into());
        }
        operative::digest_metered(domain, v, &mut |w| b.charge(w, 0))
    };
    if saved["program"] != hash("native-acquisition-program", &checked.program, b)?
        || saved["recipe"] != hash("native-acquisition-recipe", &checked.recipe, b)?
    {
        return Err("E_STALE: acquired program or recipe differs from the signed topology".into());
    }
    let schedule = checked.recipe["stages"]
        .as_array()
        .filter(|s| !s.is_empty() && s.len() <= 128)
        .ok_or("E_MODEL: bounded Genesis curriculum required")?;
    let mut scope = BTreeMap::new();
    let mut counts = BTreeMap::new();
    for stage in schedule {
        b.branch()?;
        let id = field(stage, "name")?;
        let cursor = saved["cursors"][id]
            .as_u64()
            .filter(|n| *n > 0)
            .ok_or("E_EVIDENCE: unvisited Genesis stage")?;
        let graph = checked
            .graphs
            .get(field(stage, "graph")?)
            .ok_or("E_MODEL: Genesis stage graph")?;
        // This projection is temporary, never a second copy of the complete recipe.
        let extent = value_bytes(&stage["objectives"], b.limits.memory_bytes / 3, 0)?;
        b.charge(extent.div_ceil(16), 0)?;
        let objective = crate::owned_training::objective_identity(stage,crate::owned_training::response_spec(&proof["refinementBase"]["capacityMigration"]));
        let digest: Digest = hash("native-acquisition-objectives", &objective, b)?.parse()?;
        scope.insert(id, (cursor, &graph["parameters"], digest, BTreeSet::new()));
        counts.insert(id, 0u64);
    }
    let samples = request["samples"]
        .as_array()
        .filter(|v| !v.is_empty() && v.len() <= 4096)
        .ok_or("E_EVIDENCE: signed Genesis samples")?;
    for row in samples {
        b.branch()?;
        let stage = field(row, "stage")?;
        let (cursor, _, _, seen) = scope
            .get_mut(stage)
            .ok_or("E_EVIDENCE: sample outside Genesis stages")?;
        let count = counts
            .get_mut(stage)
            .ok_or("E_EVIDENCE: absent Genesis stage")?;
        let evidence = roots(&row["evidence"])?;
        if !evidence.is_subset(originals) || held_out.contains(&pin(&row["sampleSha256"])?) {
            return Err("E_EVIDENCE: outside construction scope or held-out sample".into());
        }
        if *count < *cursor {
            seen.extend(evidence);
        }
        *count += 1;
    }
    let bank = json!({"corpus":{"schema":storage::DOMAIN,"requestSha256":proof["requestSha256"]},"stageCounts":counts});
    if saved["samples"] != hash("native-acquisition-samples", &bank, b)?
        || scope
            .get(field(&proof["last"], "stage")?)
            .is_none_or(|(_, _, d, _)| pin(&proof["last"]["objective"]).ok() != Some(*d))
    {
        return Err("E_STALE: checkpoint sample bank or final objective differs".into());
    }
    let inherited=inherited_roots(proof)?;
    if !inherited.is_disjoint(held_out){return Err("E_EVIDENCE: held-out evidence overlaps inherited learning".into());}
    let mut expected=originals.clone();expected.extend(inherited);
    let mut observed = BTreeSet::new();
    // A verified embedded weight restart retains the source edition's
    // historical evidence separately from its deliberately fresh numerical
    // update lineage. Preserve those authenticated roots without inventing
    // optimizer visits to originals which this job has never consumed.
    if let Some(origin)=proof.get("recoveryBase"){
        observed.extend(lineage_roots(&origin["sourceEvidence"])?);
    }
    if let Some(evidence)=proof["refinementBase"].get("priorEvidence"){
        observed.extend(lineage_roots(evidence)?);
    }
    let mut used = BTreeSet::new();
    let rows = saved["parameters"]
        .as_object()
        .ok_or("E_MODEL: Genesis parameter catalog")?;
    for (name, row) in rows {
        b.branch()?;
        let acquisition = &row["acquisition"];
        let evidence = lineage_roots(&acquisition["evidence"])?;
        let objectives = hashes(&acquisition["objectives"], 4096, b)?;
        let mut eligible = BTreeSet::new();
        let mut matched = BTreeSet::new();
        let mut maximum = 0u64;
        for (stage, (cursor, table, digest, consumed)) in &scope {
            b.charge(32, 0)?;
            if table.get(name).is_some()
                && objectives.contains(digest)
                && !consumed.is_disjoint(&evidence)
            {
                matched.insert(*digest);
                used.insert(*stage);
                eligible.extend(consumed.iter().copied());
                maximum = maximum
                    .checked_add(*cursor)
                    .ok_or("E_LIMIT: Genesis updates")?;
            }
        }
        let base=&super::recovery::optimizer_origin(proof)["parameters"][name];
        if base["origin"]=="initialized-component/1"{
            if base["step"]!=0||base["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]}){
                return Err("E_INTEGRITY: new component cannot carry inherited visits".into())
            }
        }else if !base.is_null(){
            maximum=maximum.checked_add(base["step"].as_u64().ok_or("E_INTEGRITY: inherited optimizer clock")?)
                .ok_or("E_LIMIT: cumulative optimizer clock")?;
            eligible.extend(lineage_roots(&base["acquisition"]["evidence"])?);
            matched.extend(hashes(&base["acquisition"]["objectives"],4096,b)?);
        }
        if matched != objectives
            || !evidence.is_subset(&eligible)
            || acquisition["updates"]
                .as_u64()
                .is_none_or(|n| n == 0 || n > maximum)
        {
            return Err(
                "E_EVIDENCE: acquired parameter unbound to its actual stage and observed originals"
                    .into(),
            );
        }
        observed.extend(evidence);
    }
    if observed != expected || used.len() != schedule.len() {
        return Err("E_EVIDENCE: disconnected Genesis stages or unused original".into());
    }
    Ok(())
}

/// Registry inspection and private lowering have no package scope yet.
/// The caller has reopened the exact signed cursor, all spans and full role
/// coverage. A matching recipe alone is insufficient: bind the complete
/// lowered program and consumed sample bank to the same checkpoint too.
/// Verify uses admit() below instead, with its independent held-out set.
pub(super) fn check_model(
    request: &Value,
    proof: &Value,
    checked: &Checked,
    b: &mut Budget<'_>,
) -> Result<()> {
    check_model_held_out(request, proof, checked, &BTreeSet::new(), b)
}

pub(super) fn check_model_held_out(
    request: &Value,
    proof: &Value,
    checked: &Checked,
    held_out: &BTreeSet<Digest>,
    b: &mut Budget<'_>,
) -> Result<()> {
    let live = b
        .limits
        .memory_bytes
        .checked_sub(2 << 20)
        .ok_or("E_RESOURCE_EXHAUSTED: Genesis model index")?;
    b.with_memory_cap(live, |b| {
        let originals = roots(&request["authority"]["originals"])?;
        if !originals.is_disjoint(held_out) {
            return Err("E_EVIDENCE: held-out original overlaps construction".into());
        }
        stages(request, proof, checked, &originals, held_out, b)
    })
}

pub(super) fn admit(
    request: &Value,
    proof: &Value,
    lineage: &Value,
    checked: &Checked,
    b: &mut Budget<'_>,
) -> Result<()> {
    // Bound the simultaneously live roster, 4096 held-out digests and
    // 128 stages with at most 16 consumed original roots per stage.
    let live = b
        .limits
        .memory_bytes
        .checked_sub(2 << 20)
        .ok_or("E_RESOURCE_EXHAUSTED: Genesis lineage index")?;
    b.with_memory_cap(live, |b| admit_scoped(request, proof, lineage, checked, b))
}

fn admit_scoped(
    request: &Value,
    proof: &Value,
    lineage: &Value,
    checked: &Checked,
    b: &mut Budget<'_>,
) -> Result<()> {
    exact(
        lineage,
        &[
            "schema",
            "job",
            "profile",
            "namespace",
            "requestSha256",
            "checkpointSha256",
            "signerSha256",
            "approvalBinding",
            "operatorSpkiPin",
            "modelRevision",
            "selectorDigest",
            "planSha256",
            "heldOutSha256",
            "predecessors",
            "preCreator",
        ],
    )?;
    let profile = field(request, "profile")?;
    let _: NamespaceId = field(request, "job")?.parse()?;
    for key in [
        "requestSha256",
        "checkpointSha256",
        "signerSha256",
        "approvalBinding",
        "operatorSpkiPin",
        "modelRevision",
        "selectorDigest",
        "planSha256",
    ] {
        pin(&lineage[key])?;
    }
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let authority = &request["authority"];
    if lineage["schema"] != "asterion.initial-native-genesis-lineage/1"
        || request["schema"] != storage::DOMAIN
        || !matches!(Profile::parse(profile)?, Profile::Executable(_))
        || lineage["job"] != request["job"]
        || lineage["profile"] != profile
        || arch["profile"] != profile
        || source["author"] != "asterion-developed"
        || source["purpose"] != "initial-owned-acquisition"
        || source["approvalBinding"] != lineage["approvalBinding"]
        || source["ownedArchitecture"]["profile"] != profile
        || source.get("traceSource").is_some()
        || authority["partition"] != "construction"
        || authority["sealedTruth"] != false
        || authority["learningAllowed"] != true
        || lineage["operatorSpkiPin"] == lineage["signerSha256"]
    {
        return Err(
            "E_AUTHORITY: separate construction lineage for the full initial acquisition required"
                .into(),
        );
    }
    if proof["schema"] != storage::RECEIPT
        || proof["storage"] != "native-spans"
        || proof["job"] != lineage["job"]
        || proof["profile"] != profile
        || proof["signerSha256"] != lineage["signerSha256"]
        || proof["requestSha256"] != lineage["requestSha256"]
        || proof["sourceRevision"] != lineage["requestSha256"]
        || proof["checkpoint"]["sourceRevision"] != lineage["requestSha256"]
        || proof["phase"] != "private-component-acquisition"
        || proof["maximumStorageBytes"] != authority["maximumStorageBytes"]
        || proof["complete"] != true
        || proof["gradientMovement"] != true
        || proof["acquisitionPerformed"] != true
        || proof["sealedTruthConsumed"] != false
        || proof["accepted"] != false
        || proof["canonicalWrite"] != false
        || proof["packageCreated"] != false
        || proof["qualityVerified"] != false
        || proof["checkpoint"]["step"] != checked.recipe["steps"]
        || proof["last"]["step"] != proof["checkpoint"]["step"]
    {
        return Err("E_STALE: exact complete unaccepted private checkpoint required".into());
    }
    storage::check_catalog(proof, request)?;
    let parameters = checked
        .parameters
        .as_object()
        .ok_or("E_MODEL: Genesis parameter mapping")?;
    if proof["tensorSha256"]
        .as_object()
        .is_none_or(|m| m.len() != parameters.len())
    {
        return Err("E_INTEGRITY: exact Genesis tensor catalog required".into());
    }
    for name in parameters.keys() {
        b.charge(128, 0)?;
        pin(&proof["tensorSha256"][name])?;
    }
    let moved = proof["movedParameters"]
        .as_array()
        .filter(|v| !v.is_empty() && v.len() <= parameters.len())
        .ok_or("E_EVIDENCE: no measurable acquired movement")?;
    // The producer emits names in canonical key order. Checking adjacent
    // keys rejects duplicates without allocating another parameter map.
    let mut previous = None;
    for name in moved {
        b.charge(32, 0)?;
        let key = name.as_str().ok_or("E_TYPE: moved Genesis parameter")?;
        if !parameters.contains_key(key) || previous.is_some_and(|last| key <= last) {
            return Err("E_INTEGRITY: gradient movement outside the actual topology".into());
        }
        previous = Some(key);
    }
    roster(lineage, profile, b)?;
    let originals = roots(&authority["originals"])?;
    motion(lineage, &originals, b)?;
    let held = hashes(&lineage["heldOutSha256"], 4096, b)?;
    if !originals.is_disjoint(&held) {
        return Err("E_EVIDENCE: held-out original overlaps construction".into());
    }
    stages(request, proof, checked, &originals, &held, b)
}

#[cfg(test)]
#[path = "bootstrap_authority_tests.rs"]
mod tests;
