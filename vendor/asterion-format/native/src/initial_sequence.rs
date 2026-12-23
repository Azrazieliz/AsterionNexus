//! Private read-only inference on a completed signed sequence study.
//! The caller holds the shared journal lock across verify, load and execute.
//! No optimizer, scratch cleanup, package publication or evaluation authority.
use super::{
    host, json, owned_graph, AtomicBool, Budget, Hash, Numeric, ParameterSource, Result, Sha256,
    Tensor, Value,
};
use crate::{
    native_session::{acquisition_storage::span_path, learning_cycle::Work},
    owned_inference,
};
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::Read,
};

const COUNT: usize = 64;
const WIDTH: usize = 24;
const MEMORY: usize = 4;
const VOCAB: usize = 264;
const OFFSET: usize = 8;
fn hash(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

struct Acquired(BTreeMap<String, Tensor>);
impl ParameterSource for Acquired {
    fn load(&self, name: &str, d: &Value, b: &mut Numeric, c: &AtomicBool) -> Result<Tensor> {
        let row = self
            .0
            .get(name)
            .ok_or("E_PERMISSION: parameter not in the signed selection")?;
        if d["acquisitionKey"] != name
            || d["dtype"] != "f32le"
            || owned_inference::integers(&d["shape"])? != row.shape
        {
            return Err("E_INTEGRITY: acquired graph parameter differs from checkpoint".into());
        }
        b.charge(row.values.len() as u64, c)?;
        Ok(row.clone())
    }
}

/// verify_retained_checkpoint already walked all moments, parameters and
/// native chunk domains. Check again the exact bytes about to enter inference;
/// never open learning Storage (which can remove obsolete scratch).
fn acquire_read_only(
    work: &Work,
    saved: &Value,
    graph: &Value,
    b: &mut Budget<'_>,
) -> Result<Acquired> {
    let mut selected = BTreeMap::new();
    let mut total = 0usize;
    for (name, slot) in graph["parameters"]
        .as_object()
        .ok_or("E_MODEL: native sequence slots")?
    {
        b.branch()?;
        let row = &saved["parameters"][name];
        let tensor = &row["tensor"];
        let shape = owned_inference::integers(&slot["shape"])?;
        let bytes = owned_inference::extent(&shape)?
            .checked_mul(4)
            .ok_or("E_LIMIT: sequence slot size")?;
        total = total
            .checked_add(bytes)
            .filter(|n| *n <= 4 * 9744)
            .ok_or("E_LIMIT: sequence parameter extent")?;
        if row["step"] != saved["step"]
            || tensor["dtype"] != "f32le"
            || tensor["shape"] != slot["shape"]
            || tensor["bytes"] != bytes
        {
            return Err("E_INTEGRITY: expected every sequence tensor at the retained step".into());
        }
        let mut raw = Vec::with_capacity(bytes + 1);
        for span in tensor["nativeSpans"]
            .as_array()
            .ok_or("E_TYPE: private native spans")?
        {
            let count = span["bytes"]
                .as_u64()
                .filter(|n| *n > 0 && *n <= (bytes - raw.len()) as u64)
                .ok_or("E_INTEGRITY: sequence span coverage")?;
            b.charge(count * 5 + 1, count + 1)?;
            let path = span_path(&work.root, span)?;
            let info = fs::symlink_metadata(&path)?;
            if !info.file_type().is_file() || info.len() != count {
                return Err("E_INTEGRITY: changed sequence span".into());
            }
            let start = raw.len();
            File::open(path)?.take(count + 1).read_to_end(&mut raw)?;
            if raw.len() - start != count as usize || span["sha256"] != hash(&raw[start..]) {
                return Err("E_INTEGRITY: opened sequence span bytes differ".into());
            }
        }
        if raw.len() != bytes || tensor["sha256"] != hash(&raw) {
            return Err("E_INTEGRITY: opened sequence tensor bytes differ".into());
        }
        let mut values = Vec::with_capacity(bytes / 4);
        for word in raw.chunks_exact(4) {
            values.push(f32::from_le_bytes(word.try_into()?));
        }
        selected.insert(name.clone(), Tensor::new(shape, values)?);
    }
    if total != 4 * 9744 || selected.len() != 17 {
        return Err("E_MODEL: sequence architecture differs".into());
    }
    Ok(Acquired(selected))
}

/// Use the same literal ByteTokenizer and earlier-byte memory as the training
/// window. Missing history carries no bipolar signal. A short sequence gets
/// one BOS following any left padding. No future target is ever supplied.
fn context(bytes: &[u8]) -> Result<BTreeMap<String, Tensor>> {
    let start = bytes.len().saturating_sub(WIDTH);
    let mut tokens = vec![0.0; WIDTH];
    let padding = WIDTH - (bytes.len() - start);
    if padding > 0 {
        tokens[padding - 1] = 1.0;
    }
    for (value, byte) in tokens[padding..].iter_mut().zip(&bytes[start..]) {
        *value = (*byte as usize + OFFSET) as f32;
    }
    let mut native = vec![0.0; MEMORY * 8];
    let memory = &bytes[start.saturating_sub(MEMORY)..start];
    for (slot, byte) in native[(MEMORY - memory.len()) * 8..]
        .chunks_exact_mut(8)
        .zip(memory)
    {
        for (j, bit) in slot.iter_mut().enumerate() {
            *bit = if (byte >> (7 - j)) & 1 == 1 {
                1.0
            } else {
                -1.0
            };
        }
    }
    Ok(BTreeMap::from([
        ("tokens".to_owned(), Tensor::new(vec![1, WIDTH], tokens)?),
        (
            "native".to_owned(),
            Tensor::new(vec![1, MEMORY, 8], native)?,
        ),
    ]))
}

fn plain(c: char) -> bool {
    matches!(c, '\n' | '\r' | '\t')
        || (!c.is_control()
            && !matches!(c,'\u{061c}'|'\u{200b}'..='\u{200f}'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}'|'\u{feff}'))
}
fn admissible(out: &[u8], start: usize, next: u8) -> bool {
    let mut unit = [0u8; 4];
    let n = out.len() - start;
    unit[..n].copy_from_slice(&out[start..]);
    unit[n] = next;
    let width = match unit[0] {
        0..=127 => 1,
        0xc2..=0xdf => 2,
        0xe0..=0xef => 3,
        0xf0..=0xf4 => 4,
        _ => return false,
    };
    if start + width > COUNT {
        return false;
    }
    match std::str::from_utf8(&unit[..n + 1]) {
        Ok(s) => s.chars().all(plain),
        Err(e) => e.error_len().is_none() && n + 1 < width,
    }
}

/// Hash the actual lowered Files programs before acquisitionKey and
/// initializer augmentation. Pin the computational route, not a supplied
/// name for an arbitrary output head. Compact key-sorted serde_json.
fn program<'a>(request: &Value, checked: &'a owned_graph::Checked) -> Result<&'a Value> {
    let (entry, root, digest) = match request["profile"].as_str() {
        Some("E07") => (
            "writing.next-literal",
            "",
            "4f0f44e6bca335d0a3b0f10daaea915e8591ce37a14d0e768eaa4e750d4ba941",
        ),
        Some("E09") => (
            "creator.structure-continuation",
            "program",
            "89881df5ae9827089e82e70d1e7370754dfbc3fd65f207934508c7d1880720e0",
        ),
        _ => return Err("E_CAPABILITY: private sequence entry requires E07 or E09".into()),
    };
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let graph = &arch["programs"][entry];
    let plan = &request["proposal"]["acquisition"];
    let stage = &plan["stages"][0];
    let binding = source["approvalBinding"]
        .as_str()
        .ok_or("E_PERMISSION: private component binding")?;
    if binding.len() != 64
        || !binding
            .bytes()
            .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
        || plan["steps"] != 16
        || plan["checkpoint_every"] != 4
        || plan["device"] != "cpu"
        || plan["stages"].as_array().is_none_or(|rows| rows.len() != 1)
        || request["samples"]
            .as_array()
            .is_none_or(|rows| rows.len() != 16 || rows.iter().any(|r| r["stage"] != "stage-0"))
        || stage["entry"] != entry
        || stage["corpus"] != "local"
        || stage["weight"] != 1
        || stage["inputs"] != json!({"native":"native","tokens":"input"})
        || stage["objectives"]
            != json!([{"class_axis":2,"ignore_index":-100,"kind":"cross_entropy",
                                       "output":"logits","target":"target","weight":1}])
    {
        return Err("E_PERMISSION: expected the admitted private sequence curriculum".into());
    }
    if source["task"] != entry
        || source["author"] != "asterion-developed"
        || source["purpose"] != "private-component-study"
        || source["sequenceRoot"] != root
        || source["contextEncoding"] != "preceding-literal-bytes-msb-bipolar/1"
        || source["ownedArchitecture"]["profile"] != request["profile"]
        || checked.graphs.len() != 1
        || graph["owned_architecture"] != hash(&serde_json::to_vec(&source["ownedArchitecture"])?)
        || hash(&serde_json::to_vec(graph)?) != digest
    {
        return Err("E_MODEL: expected the admitted owned private sequence program".into());
    }
    checked
        .graphs
        .get(entry)
        .ok_or_else(|| "E_MODEL: missing admitted sequence".into())
}

pub(super) fn run(
    work: &Work,
    request: &Value,
    saved: &Value,
    checked: &owned_graph::Checked,
    previous: &[u8],
    prompt: &[u8],
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    let text = std::str::from_utf8(prompt)?;
    if prompt.len() > 512
        || text.trim().is_empty()
        || !text.chars().all(plain)
        || saved["step"] != request["proposal"]["acquisition"]["steps"]
    {
        return Err("E_PERMISSION: expected a plain prompt and completed acquisition".into());
    }
    // Reserve room for graph identity, the checked immutable 38 KiB
    // parameter cache, UTF-8 output and JNI envelope outside numeric scratch.
    let bytes = b
        .limits
        .memory_bytes
        .checked_sub(4 << 20)
        .ok_or("E_RESOURCE_EXHAUSTED: sequence workspace")?;
    let graph = program(request, checked)?;
    let source = acquire_read_only(work, saved, graph, b)?;
    let mut numeric = Numeric::new(bytes, (b.limits.work - b.work).min(256_000_000));
    let mut history = prompt.to_vec();
    let mut out = Vec::with_capacity(COUNT);
    let mut start = 0;
    let mut probability = 0.0;
    for index in 0..COUNT {
        numeric.charge(4 * VOCAB as u64 + 1, c)?;
        let results =
            owned_inference::execute(graph, &context(&history)?, &source, &mut numeric, c)?;
        let logits = results
            .get("logits")
            .filter(|v| v.shape == [1, WIDTH, VOCAB])
            .ok_or("E_MODEL: next literal logits")?;
        let row = &logits.values[(WIDTH - 1) * VOCAB..];
        let mut best = None;
        for byte in 0..=255u8 {
            let score = row[byte as usize + OFFSET];
            if admissible(&out, start, byte) && best.is_none_or(|(_, prior)| score > prior) {
                best = Some((byte, score));
            }
        }
        let (byte, score) = best.ok_or("E_MODEL: no plain UTF-8 continuation")?;
        if index == 0 {
            // Original 264-way distribution, not renormalized after display
            // constraints and never a claim of correctness or quality.
            let maximum = row.iter().copied().fold(f32::NEG_INFINITY, f32::max) as f64;
            let sum = row.iter().map(|x| (*x as f64 - maximum).exp()).sum::<f64>();
            probability = (score as f64 - maximum).exp() / sum;
            if !probability.is_finite() {
                return Err("E_NUMERIC: sequence softmax".into());
            }
        }
        out.push(byte);
        history.push(byte);
        if std::str::from_utf8(&out[start..]).is_ok() {
            start = out.len();
        }
    }
    b.charge(numeric.work, 0)?;
    let reply = json!({"schema":"asterion.initial-native-continuation/1","job":request["job"],"profile":request["profile"],
        "approvalBinding":request["proposal"]["architecture"]["source"]["approvalBinding"],
        "digest":hash(previous),"requestSha256":saved["sourceRevision"],"step":saved["step"],"promptSha256":hash(prompt),
        "generated":std::str::from_utf8(&out)?,"byteCount":out.len(),"topProbability":probability,
        "work":b.work,"acquisitionPerformed":false,"canonicalWrite":false,"packageCreated":false,
        "accepted":false,"qualityVerified":false});
    let size = host::count_json(&reply, 4096, c)?;
    host::encode_json(&reply, size, c)
}
