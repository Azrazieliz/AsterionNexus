//! Reopen a complete, *single* acquired V2 bundle for first-edition lowering.
//! This is an attenuated read of the existing learning journal. The private
//! model revision has no package, publication, acceptance, or successor powers.
use super::{
    admit, authorize, bootstrap_authority, bootstrap_component_admission as roles, bootstrap_lower,
    checkpoint, host, json, operative, owned_graph, owned_training, parse, storage, value_bytes,
    AtomicBool, Budget, Digest, Grant, Hash, Limits, Numeric, Result, Sha256, Value, learning_memory,
    PROGRESS, JournalBudget,
};
use crate::native_session::{acquisition_storage::span_path, learning_cycle::Work};
use jni::{
    objects::{JByteArray, JClass, JObject, JObjectArray, JValue},
    sys::{jbyteArray, jlong},
    JNIEnv,
};
use std::{
    collections::BTreeSet,
    fs::{self, File},
    io::Read,
    panic::{catch_unwind, AssertUnwindSafe},
};

fn sha(raw: &[u8]) -> String {
    format!("{:x}", Sha256::digest(raw))
}

pub(super) fn document(
    value: &Value,
    maximum: usize,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    let n = host::count_json(value, maximum as u64, c)?;
    if n as u64 > b.limits.memory_bytes / 2 {
        return Err("E_RESOURCE_EXHAUSTED: signed registry document".into());
    }
    b.charge(n as u64 * 3, 0)?;
    host::encode_json(value, n, c)
}

// Only the already verified journal can select a span. Rehash on the same
// descriptor used for export; the full checkpoint was independently checked
// (including all Adam moments) before entry.
pub(super) fn span(work: &Work, row: &Value, b: &mut Budget<'_>) -> Result<Vec<u8>> {
    let n = row["bytes"]
        .as_u64()
        .filter(|n| *n > 0 && *n <= 1 << 20)
        .ok_or("E_LIMIT: acquired native span")?;
    let path = span_path(&work.root, row)?;
    let meta = fs::symlink_metadata(&path)?;
    if !meta.file_type().is_file() || meta.len() != n || n > b.limits.memory_bytes / 4 {
        return Err("E_INTEGRITY: changed acquired span".into());
    }
    b.charge(n * 6 + 1, n + 1)?;
    let mut raw = Vec::with_capacity(n as usize + 1);
    File::open(path)?.take(n + 1).read_to_end(&mut raw)?;
    if raw.len() as u64 != n
        || row["sha256"] != sha(&raw)
        || row["nativeDigest"] != Digest::chunk(crate::neutral::ChunkKind::NATIVE, &raw).to_string()
    {
        return Err("E_INTEGRITY: acquired span hash or native domain mismatch".into());
    }
    Ok(raw)
}

fn moved(
    work: &Work,
    name: &str,
    d: &Value,
    row: &Value,
    seed: &Value,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<bool> {
    let mut numeric = Numeric::new(b.limits.memory_bytes / 2, b.limits.work - b.work);
    let initial = owned_training::initializer_digest(name, d, seed, &mut numeric, c)?;
    b.charge(numeric.work, 0)?;
    if row["tensor"]["sha256"] == initial {
        return Ok(false);
    }
    for s in row["second"]["nativeSpans"]
        .as_array()
        .ok_or("E_TYPE: optimizer spans")?
    {
        let bytes = span(work, s, b)?;
        for word in bytes.chunks_exact(8) {
            if f64::from_le_bytes(word.try_into()?) > 0.0 {
                return Ok(true);
            }
        }
    }
    Ok(false)
}

fn registry(
    request: &Value,
    proof: &Value,
    checked: &owned_graph::Checked,
    work: &Work,
    checkpoint_sha: &str,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Value> {
    let profile = operative::field(request, "profile")?;
    let source = &request["proposal"]["architecture"]["source"];
    let catalog = source["parameterNames"]
        .as_object()
        .ok_or("E_INCOMPLETE: full owned name mapping required")?;
    let stored = proof["checkpoint"]["parameters"]
        .as_object()
        .ok_or("E_TYPE: measured parameters")?;
    if catalog.len() != stored.len()
        || proof["complete"] != true
        || proof["gradientMovement"] != true
    {
        return Err("E_INCOMPLETE: one complete acquired topology is required".into());
    }
    let mut table = json!({});
    let mut history = json!({});
    let mut moved_names = BTreeSet::new();
    for (wire, row) in stored {
        b.branch()?;
        let owned = catalog
            .get(wire)
            .and_then(Value::as_str)
            .filter(|s| {
                !s.is_empty()
                    && s.len() <= 1024
                    && s.bytes()
                        .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'_' | b'-'))
            })
            .ok_or("E_TYPE: missing canonical owned parameter name")?;
        if wire.strip_prefix("parameter/").unwrap_or(wire) != owned || table.get(owned).is_some() {
            return Err("E_CONFLICT: substituted or duplicate owned parameter".into());
        }
        let tensor = &row["tensor"];
        if moved(
            work,
            wire,
            &checked.parameters[wire],
            row,
            &checked.recipe["seed"],
            b,
            c,
        )? {
            moved_names.insert(wire);
        }
        table[owned] = json!({"dtype":"f32le","shape":tensor["shape"],
            "sha256":tensor["sha256"],"bytes":tensor["bytes"]});
        history[owned] = row["acquisition"].clone();
    }
    if moved_names.is_empty() || proof["movedParameters"] != json!(moved_names) {
        return Err("E_INTEGRITY: signed movement differs from actual optimizer spans".into());
    }
    let mut all_roots=super::roots(&request["authority"]["originals"])?;
    all_roots.extend(super::inherited_roots(proof)?);
    let mut roots = all_roots.iter()
        .map(ToString::to_string)
        .collect::<Vec<_>>();
    roots.sort();
    let components = roles::required(profile)?;
    let mut lineage = json!({"schema":"asterion.initial-native-owned-lineage/1","job":request["job"],
        "requestSha256":proof["requestSha256"],"checkpointSha256":checkpoint_sha,
        "signerSha256":proof["signerSha256"],"approvalBinding":source["approvalBinding"],
        "components":components,"stages":source["acquisitionComponents"],
        "cursors":proof["checkpoint"]["cursors"],"movedParameters":proof["movedParameters"]});
    if let Some(change)=proof["refinementBase"].get("capacityMigration"){lineage["capacityMigration"]=change.clone();}
    if let Some(origin)=proof.get("recoveryBase"){lineage["recoveryOrigin"]=origin.clone();}
    if let Some(focus)=request["authority"].get("refinementFocus"){lineage["refinementFocus"]=focus.clone();}
    // Native spans are retrieved only through the host's immutable job
    // grant. No content address is ever interpreted as a filesystem path.
    let manifest = json!({"schema":"asterion.initial-native-owned-model/1","version":1,
        "origin":"asterion-developed","architecture":source["ownedArchitecture"],
        "state":"trained_candidate","steps":proof["checkpoint"]["step"],
        "parameters":table,"parameter_acquisition":history,
        "lineage":[lineage],"evidence_roots":roots,
        "acquisition_components":components,"acceptance":[]});
    let manifest_limit = JournalBudget::from_memory(b.limits.memory_bytes).progress;
    let revision = sha(&document(&manifest, manifest_limit, b, c)?);
    let selector = json!({"model":request["job"],"revision":revision});
    let selected = sha(&document(&selector, 256, b, c)?);
    Ok(json!({"schema":"asterion.initial-native-model-registry/1",
        "modelRevision":revision,"selectorDigest":selected,"selector":selector,
        "manifest":manifest,"job":request["job"],"profile":profile,
        "approvalBinding":source["approvalBinding"],"signerSha256":proof["signerSha256"],
        "requestSha256":proof["requestSha256"],"checkpointSha256":checkpoint_sha,
        "components":components,"step":proof["checkpoint"]["step"],"parameterCount":catalog.len(),
        "productionSourceBound":bootstrap_lower::source_bound(request, work, b)?,"packageCreated":false,"accepted":false,"qualityVerified":false,"canonicalWrite":false}))
}

enum Action {
    Inspect,
    Lower {
        namespace: String,
        epoch: u64,
        maximum: u64,
        seed: Option<String>,
    },
    Verify {
        lineage: Vec<u8>,
        plan: Vec<u8>,
        operator: Digest,
        statement: Vec<u8>,
        signature: Vec<u8>,
        checker: Vec<u8>,
    },
}
fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|n| format!("{n:02x}")).collect()
}

pub(super) struct Reopened {
    request: Value,
    proof: Value,
    checked: owned_graph::Checked,
    work: Work,
    row: Value,
}

fn budget(memory: u64, plan_limit: usize, c: &AtomicBool) -> Result<Budget<'_>> {
    Ok(Budget::new(
        Limits {
            memory_bytes: learning_memory(memory)
                .checked_sub(24 << 20)
                .filter(|n| *n >= 16 << 20)
                .ok_or("E_RESOURCE_EXHAUSTED: registry workspace")?,
            read_bytes: 2u64 << 30,
            work: 16_000_000_000,
            depth: 64,
            output_bytes: u64::try_from(plan_limit)?,
            branches: JournalBudget::from_memory(learning_memory(memory)).branches(),
        },
        c,
    ))
}

// The read lease stays pinned across verification and lowering; neither a
// registry receipt nor a caller-selected array can substitute the spans.
fn reopen(
    raw: &[u8],
    progress: &[u8],
    key: Digest,
    grant: &Grant,
    validate_without_held_out: bool,
    owns_budget: bool,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Reopened> {
    reopen_with_mode(raw,progress,key,grant,validate_without_held_out,owns_budget,false,b,c)
}
/// Portable optimizer reopening deliberately does not reacquire historical
/// teaching samples. It is only called by the exact composite recovery
/// operation, whose independently opened package must pin the regenerated
/// model and both signed historical authorities before re-enrollment.
fn reopen_with_mode(raw:&[u8],progress:&[u8],key:Digest,grant:&Grant,
    validate_without_held_out:bool,owns_budget:bool,portable:bool,b:&mut Budget<'_>,c:&AtomicBool)->Result<Reopened>{
    if key == Digest::default() || !grant.verify {
        return Err("E_PERMISSION: private registry readback".into());
    }
    let request = parse(raw, b)?;
    authorize(&request, Some(grant), b)?;
    if owns_budget{b.limits.work=super::private_work(&request,grant)?;}
    let mut proof = parse(progress, b)?;
    let saved = checkpoint(
        &mut proof,
        &request,
        &sha(raw),
        &key.to_string(),
        Some(grant),
    )?;
    proof["checkpoint"] = saved;
    let source = &request["proposal"]["architecture"]["source"];
    if source["purpose"] != "initial-owned-acquisition"
        || source["author"] != "asterion-developed"
        || proof["complete"] != true
    {
        return Err("E_INCOMPLETE: private component studies cannot become first editions".into());
    }
    let checked = admit(&request, b)?;
    for v in checked
        .graphs
        .values()
        .chain([&checked.program, &checked.recipe, &checked.parameters])
    {
        let n = value_bytes(v, b.limits.memory_bytes, 0)?;
        b.limits.memory_bytes = b
            .limits
            .memory_bytes
            .checked_sub(n)
            .ok_or("E_RESOURCE_EXHAUSTED: full owned topology")?;
    }
    let work = grant.open(&request, b)?;
    if portable{crate::native_session::acquisition_storage::verify_retained_checkpoint(&work.root,&proof["checkpoint"],b)?;}
    else{storage::verify(&work, &request, &proof["checkpoint"], b)?;}
    roles::admit_checked(&request, &proof, b, &checked.recipe)?;
    if validate_without_held_out {
        bootstrap_authority::check_model(&request, &proof, &checked, b)?;
    }
    let proof_sha = sha(progress);
    let row = registry(&request, &proof, &checked, &work, &proof_sha, b, c)?;
    let n = value_bytes(&row, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(n)
        .ok_or("E_RESOURCE_EXHAUSTED: retained ownership catalog")?;
    Ok(Reopened {
        request,
        proof,
        checked,
        work,
        row,
    })
}

fn run(
    raw: &[u8],
    progress: &[u8],
    key: Digest,
    grant: &Grant,
    memory: u64,
    journal: JournalBudget,
    action: Action,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
) -> Result<Vec<u8>> {
    let c = AtomicBool::new(false);
    let mut b = budget(memory, journal.plan(), &c)?;
    b.limits.read_bytes = storage::read_window(grant.maximum)?;
    let Reopened {
        request,
        proof,
        checked,
        work,
        mut row,
    } = reopen(
        raw,
        progress,
        key,
        grant,
        !matches!(&action, Action::Verify { .. }),
        true,
        &mut b,
        &c,
    )?;
    let mut lower =
        |namespace: &str, epoch: u64, maximum: u64, seed: Option<&str>, b: &mut Budget<'_>| {
            bootstrap_lower::compile(
                &request, &proof, &row, &work, namespace, epoch, maximum, seed, sink, b, &c,
            )
        };
    match action {
        Action::Inspect => document(&row, journal.progress, &mut b, &c),
        Action::Lower {
            namespace,
            epoch,
            maximum,
            seed,
        } => lower(&namespace, epoch, maximum, seed.as_deref(), &mut b),
        Action::Verify {
            lineage,
            plan,
            operator,
            statement,
            signature,
            checker,
        } => {
            let scope = parse(&lineage, &mut b)?;
            if operator == Digest::default()
                || operator == key
                || scope["operatorSpkiPin"] != operator.to_string()
                || scope["planSha256"] != sha(&plan)
                || [
                    "job",
                    "profile",
                    "requestSha256",
                    "checkpointSha256",
                    "signerSha256",
                    "approvalBinding",
                    "modelRevision",
                    "selectorDigest",
                ]
                .iter()
                .any(|k| scope[*k] != row[*k])
            {
                return Err(
                    "E_STALE: operator selection does not bind this exact acquired model".into(),
                );
            }
            let seed = if request["profile"] == "E09" {
                let checker_row = &scope["preCreator"];
                if statement.is_empty()
                    || signature.is_empty()
                    || checker.is_empty()
                    || checker_row["signed"].as_str().map(str::as_bytes) != Some(&statement[..])
                    || checker_row["signatureDerHex"] != hex(&signature)
                    || checker_row["checkerSpkiHex"] != hex(&checker)
                {
                    return Err("E_PERMISSION: independently checked K06 statement differs".into());
                }
                Some(sha(&statement))
            } else {
                if !statement.is_empty() || !signature.is_empty() || !checker.is_empty() {
                    return Err("E_PERMISSION: D23 witness is scoped to E09 only".into());
                }
                None
            };
            bootstrap_authority::admit(&request, &proof, &scope, &checked, &mut b)?;
            // Read only the grant epoch: the rest must independently
            // regenerate byte-for-byte, including every chunk digest.
            let remaining = b.limits.memory_bytes;
            let signed = parse(&plan, &mut b)?;
            let epoch = signed["authorityEpoch"]
                .as_u64()
                .filter(|n| *n <= i64::MAX as u64)
                .ok_or("E_PERMISSION: signed operator epoch")?;
            drop(signed);
            b.limits.memory_bytes = remaining;
            if plan
                != lower(
                    operative::field(&scope, "namespace")?,
                    epoch,
                    u64::MAX,
                    seed.as_deref(),
                    &mut b,
                )?
            {
                return Err("E_INTEGRITY: signed plan differs from native lowering".into());
            }
            let fields = row.as_object_mut().ok_or("E_INTERNAL: registry object")?;
            fields.remove("manifest");
            fields.remove("selector");
            row["schema"] = json!("asterion.initial-native-genesis-verification/1");
            row["lineageSha256"] = json!(sha(&lineage));
            for name in ["namespace", "operatorSpkiPin", "planSha256"] {
                row[name] = scope[name].clone();
            }
            document(&row, PROGRESS, &mut b, &c)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_genesis0(
    mut env: JNIEnv,
    _: JClass,
    request: JByteArray,
    progress: JByteArray,
    key: JByteArray,
    path: JByteArray,
    maximum: jlong,
    namespace: JByteArray,
    epoch: jlong,
    source: jlong,
    seed: JByteArray,
    pack: JObject,
    review: JObjectArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jbyteArray> {
        let admission = host::begin_learning_admission()?;
        let journal = JournalBudget::jni(&mut env, admission.memory_limit())?;
        let bytes = |a: &JByteArray, lower: usize, upper: usize| -> Result<Vec<u8>> {
            if !(lower..=upper).contains(&(env.get_array_length(a)? as usize)) {
                return Err("E_LIMIT: first-edition envelope".into());
            }
            Ok(env.convert_byte_array(a)?)
        };
        let request = bytes(&request, 1, journal.request)?;
        let progress = bytes(&progress, 1, journal.progress)?;
        let signer = Digest(
            bytes(&key, 32, 32)?
                .try_into()
                .map_err(|_| "E_TYPE: local signing key")?,
        );
        let grant = Grant {
            root: String::from_utf8(bytes(&path, 1, 4096)?)?.into(),
            maximum: u64::try_from(maximum)?,
            verify: true,
        };
        let namespace = String::from_utf8(bytes(&namespace, 0, 36)?)?;
        let seed = String::from_utf8(bytes(&seed, 0, 64)?)?;
        let action = if !review.is_null() {
            if !pack.is_null()
                || !namespace.is_empty()
                || !seed.is_empty()
                || epoch != 0
                || source != 0
                || env.get_array_length(&review)? != 6
            {
                return Err("E_PERMISSION: verification must be read only".into());
            }
            let mut field = |i: i32, lower: usize, upper: usize| -> Result<Vec<u8>> {
                let a = JByteArray::from(env.get_object_array_element(&review, i)?);
                if !(lower..=upper).contains(&(env.get_array_length(&a)? as usize)) {
                    return Err("E_LIMIT: signed Genesis statement".into());
                }
                Ok(env.convert_byte_array(&a)?)
            };
            Action::Verify {
                lineage: field(0, 1, 256 << 10)?,
                plan: field(1, 1, journal.plan())?,
                operator: Digest(
                    field(2, 32, 32)?
                        .try_into()
                        .map_err(|_| "E_TYPE: operator pin")?,
                ),
                statement: field(3, 0, 96 << 10)?,
                signature: field(4, 0, 128)?,
                checker: field(5, 0, 512)?,
            }
        } else if pack.is_null() {
            if !namespace.is_empty() || !seed.is_empty() || epoch != 0 || source != 0 {
                return Err("E_PERMISSION: inspection must be read only".into());
            }
            Action::Inspect
        } else {
            Action::Lower {
                namespace,
                epoch: u64::try_from(epoch)?,
                maximum: u64::try_from(source)?,
                seed: (!seed.is_empty()).then_some(seed),
            }
        };
        let output = run(
            &request,
            &progress,
            signer,
            &grant,
            journal.available(learning_memory(admission.memory_limit()),
                &[request.len(),progress.len(),match &action {
                    Action::Verify { plan, .. } => plan.len(), _=>0,
                }],0)?,
            journal,
            action,
            &mut |block| {
                if !pack.is_null() {
                    let array = env.auto_local(env.byte_array_from_slice(block)?);
                    env.call_method(&pack, "write", "([B)V", &[JValue::Object(&array)])?;
                }
                Ok(())
            },
        )?;
        JournalBudget::admit_reply(&mut env,output.len())?;
        Ok(env.byte_array_from_slice(&output)?.into_raw())
    }));
    match result {
        Ok(Ok(reply)) => reply,
        failed => {
            let message = match failed {
                Ok(Err(err)) => err.to_string(),
                _ => "E_INTERNAL: first-edition readback failed".to_owned(),
            };
            if !env.exception_check().unwrap_or(true) {
                #[cfg(target_os = "android")]
                crate::android::report_diagnostic(&mut env, &message);
                #[cfg(not(target_os = "android"))]
                {
                    let _ = env.throw_new("java/io/IOException", message);
                }
            }
            std::ptr::null_mut()
        }
    }
}

#[path = "bootstrap_pair_lowering.rs"]
mod bootstrap_pair_lowering;

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialResolverBinding_lower0(
    env: JNIEnv,
    _: JClass,
    target_request: JByteArray,
    target_progress: JByteArray,
    target_path: JByteArray,
    target_maximum: jlong,
    resolver_request: JByteArray,
    resolver_progress: JByteArray,
    resolver_path: JByteArray,
    resolver_maximum: jlong,
    scope: JByteArray,
    host: JByteArray,
    operator: JByteArray,
    pack: JObject,
) -> jbyteArray {
    invoke_pair(
        env,
        target_request,
        target_progress,
        target_path,
        target_maximum,
        resolver_request,
        resolver_progress,
        resolver_path,
        resolver_maximum,
        scope,
        host,
        operator,
        Some(pack),
        None,
        None,
    )
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialResolverBinding_verify0(
    env: JNIEnv,
    _: JClass,
    target_request: JByteArray,
    target_progress: JByteArray,
    target_path: JByteArray,
    target_maximum: jlong,
    resolver_request: JByteArray,
    resolver_progress: JByteArray,
    resolver_path: JByteArray,
    resolver_maximum: jlong,
    scope: JByteArray,
    host: JByteArray,
    operator: JByteArray,
    lineage: JByteArray,
    plan: JByteArray,
) -> jbyteArray {
    invoke_pair(
        env,
        target_request,
        target_progress,
        target_path,
        target_maximum,
        resolver_request,
        resolver_progress,
        resolver_path,
        resolver_maximum,
        scope,
        host,
        operator,
        None,
        Some((lineage, plan)),
        None,
    )
}

// Distinct ABI: an ordinary pair or a single-job pre-Creator hash is not
// sufficient. No plan is written or accepted before gate authentication.
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialResolverBinding_creator0(
    env: JNIEnv,
    _: JClass,
    tr: JByteArray,
    tp: JByteArray,
    td: JByteArray,
    tm: jlong,
    rr: JByteArray,
    rp: JByteArray,
    rd: JByteArray,
    rm: jlong,
    scope: JByteArray,
    host: JByteArray,
    operator: JByteArray,
    pack: JObject,
    lineage: JByteArray,
    plan: JByteArray,
    witness: JObjectArray,
) -> jbyteArray {
    let pack = (!pack.is_null()).then_some(pack);
    let review = (!lineage.is_null() || !plan.is_null()).then_some((lineage, plan));
    invoke_pair(
        env,
        tr,
        tp,
        td,
        tm,
        rr,
        rp,
        rd,
        rm,
        scope,
        host,
        operator,
        pack,
        review,
        Some(witness),
    )
}

fn invoke_pair(
    mut env: JNIEnv,
    target_request: JByteArray,
    target_progress: JByteArray,
    target_path: JByteArray,
    target_maximum: jlong,
    resolver_request: JByteArray,
    resolver_progress: JByteArray,
    resolver_path: JByteArray,
    resolver_maximum: jlong,
    scope: JByteArray,
    host: JByteArray,
    operator: JByteArray,
    pack: Option<JObject>,
    review: Option<(JByteArray, JByteArray)>,
    witness: Option<JObjectArray>,
) -> jbyteArray {
    use bootstrap_pair_lowering::Journal;
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jbyteArray> {
        let admission = host::begin_learning_admission()?;
        let journal = JournalBudget::jni(&mut env, admission.memory_limit())?;
        if pack.as_ref().is_some_and(|p| p.is_null()) || pack.is_some() == review.is_some() {
            return Err("E_PERMISSION: private paired chunk sink required".into());
        }
        let bytes = |a: &JByteArray, lower: usize, upper: usize| -> Result<Vec<u8>> {
            if !(lower..=upper).contains(&(env.get_array_length(a)? as usize)) {
                return Err("E_LIMIT: pair input envelope extent".into());
            }
            Ok(env.convert_byte_array(a)?)
        };
        let grant = |a: &JByteArray, maximum: jlong| -> Result<Grant> {
            Ok(Grant {
                root: String::from_utf8(bytes(a, 1, 4096)?)?.into(),
                maximum: u64::try_from(maximum)?,
                verify: true,
            })
        };
        let digest = |a: &JByteArray| -> Result<Digest> {
            Ok(Digest(
                bytes(a, 32, 32)?
                    .try_into()
                    .map_err(|_| "E_TYPE: key pin")?,
            ))
        };
        let target = Journal {
            request: &bytes(&target_request, 1, journal.request)?,
            progress: &bytes(&target_progress, 1, journal.progress)?,
            grant: grant(&target_path, target_maximum)?,
        };
        let resolver = Journal {
            request: &bytes(&resolver_request, 1, journal.request)?,
            progress: &bytes(&resolver_progress, 1, journal.progress)?,
            grant: grant(&resolver_path, resolver_maximum)?,
        };
        let scope = bytes(&scope, 1, 288 << 10)?;
        let host_pin = digest(&host)?;
        let operator_pin = digest(&operator)?;
        let review = review
            .as_ref()
            .map(|(lineage, plan)| -> Result<_> {
                Ok((bytes(lineage, 1, 256 << 10)?, bytes(plan, 1, journal.plan())?))
            })
            .transpose()?;
        let witness = witness
            .as_ref()
            .map(|items| -> Result<_> {
                if items.is_null() || env.get_array_length(items)? != 4 {
                    return Err("E_PERMISSION: exact Creator witness required".into());
                }
                let mut field = |i: i32, max: usize| -> Result<Vec<u8>> {
                    let arr = JByteArray::from(env.get_object_array_element(items, i)?);
                    if arr.is_null() || !(1..=max).contains(&(env.get_array_length(&arr)? as usize))
                    {
                        return Err("E_LIMIT: Creator witness field".into());
                    }
                    Ok(env.convert_byte_array(&arr)?)
                };
                Ok((
                    field(0, 256 << 10)?,
                    field(1, 96 << 10)?,
                    field(2, 128)?,
                    field(3, 512)?,
                ))
            })
            .transpose()?;
        let resident=journal.available(learning_memory(admission.memory_limit()),&[
            target.request.len(),target.progress.len(),resolver.request.len(),resolver.progress.len(),
            review.as_ref().map_or(0, |(_,plan)|plan.len())
        ],0)?;
        let result = bootstrap_pair_lowering::lower(
            target,
            resolver,
            &scope,
            host_pin,
            operator_pin,
            resident,
            journal.plan(),
            review
                .as_ref()
                .map(|(lineage, plan)| bootstrap_pair_lowering::Review { lineage, plan }),
            witness
                .as_ref()
                .map(
                    |(raw, statement, signature, checker)| bootstrap_pair_lowering::Witness {
                        raw,
                        statement,
                        signature,
                        checker,
                    },
                ),
            &mut |block| {
                let stream = pack
                    .as_ref()
                    .ok_or("E_PERMISSION: private paired chunk sink absent")?;
                let array = env.auto_local(env.byte_array_from_slice(block)?);
                env.call_method(stream, "write", "([B)V", &[JValue::Object(&array)])?;
                Ok(())
            },
            |target, resolver, seed, scope_sha256, namespace, epoch, maximum, sink, b, c| {
                let target = bootstrap_lower::Acquired {
                    request: &target.request,
                    proof: &target.proof,
                    registry: &target.row,
                    work: &target.work,
                };
                let resolver = bootstrap_lower::Acquired {
                    request: &resolver.request,
                    proof: &resolver.proof,
                    registry: &resolver.row,
                    work: &resolver.work,
                };
                if let Some(seed) = seed {
                    return bootstrap_lower::compile_creator(
                        target,
                        resolver,
                        scope_sha256,
                        namespace,
                        epoch,
                        maximum,
                        seed,
                        sink,
                        b,
                        c,
                    );
                }
                if target.registry["profile"] == "E09" {
                    return bootstrap_lower::compile_operational_creator(
                        target,resolver,scope_sha256,namespace,epoch,maximum,sink,b,c);
                }
                bootstrap_lower::compile_paired(
                    target,
                    resolver,
                    scope_sha256,
                    namespace,
                    epoch,
                    maximum,
                    sink,
                    b,
                    c,
                )
            },
        )?;
        JournalBudget::admit_reply(&mut env,result.len())?;
        Ok(env.byte_array_from_slice(&result)?.into_raw())
    }));
    match result {
        Ok(Ok(reply)) => reply,
        failed => {
            let message = match failed {
                Ok(Err(err)) => err.to_string(),
                _ => "E_INTERNAL: paired private Genesis failed".to_owned(),
            };
            if !env.exception_check().unwrap_or(true) {
                #[cfg(target_os = "android")]
                crate::android::report_diagnostic(&mut env, &message);
                #[cfg(not(target_os = "android"))]
                {
                    let _ = env.throw_new("java/io/IOException", message);
                }
            }
            std::ptr::null_mut()
        }
    }
}

#[path="bootstrap_voice_successor.rs"]
mod voice_successor;
