//! Phone-owned learning for Knowledge runs. A source contributes once by digest,
//! independently of the number of aliases, pages, retries or worker restarts.
//! The private database contains observations and trained parameters; it is
//! never packaged with Nexus or interpreted as machine authority.
use crate::Result;
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::path::Path;

#[path = "knowledge_fit.rs"]
mod fit;
#[path = "knowledge_signals.rs"]
mod signals;
#[path = "knowledge_observe.rs"]
mod observe;

type Features = BTreeMap<String, f64>;

#[derive(Default, Serialize, Deserialize)]
struct Observation {
    features: Features,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pairs: BTreeMap<String, BTreeMap<String, u64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    correction: Option<Correction>,
}

#[derive(Clone, Serialize, Deserialize)]
struct Correction {
    // Optional transcription correction or identification class, supplied
    // through the owner's explicit approval action on the saved result.
    #[serde(default)]
    before: String,
    #[serde(default)]
    after: String,
}

fn tool_id(tool: &str) -> Result<()> {
    match tool {
        "E01" | "E02" | "E03" | "E04" | "E05" | "E06" | "E07" | "E08" | "E09" => Ok(()),
        _ => Err("Invalid executable for this publication".into()),
    }
}

fn open(root: &Path) -> Result<Connection> {
    std::fs::create_dir_all(root)?;
    let db = Connection::open(root.join("editions.sqlite3"))?;
    db.busy_timeout(std::time::Duration::from_secs(8))?;
    db.execute_batch(
        "PRAGMA trusted_schema=OFF;
         PRAGMA journal_mode=WAL;
         PRAGMA synchronous=FULL;
         PRAGMA temp_store=FILE;
         CREATE TABLE IF NOT EXISTS examples(
           tool TEXT NOT NULL, sha TEXT NOT NULL, review INTEGER NOT NULL,
           approved INTEGER NOT NULL, observation BLOB NOT NULL,
           PRIMARY KEY(tool,sha)) WITHOUT ROWID;
         CREATE INDEX IF NOT EXISTS by_fold ON examples(tool,review,sha);
         CREATE TABLE IF NOT EXISTS revisions(
           id INTEGER PRIMARY KEY, tool TEXT NOT NULL, parent INTEGER NOT NULL,
           digest TEXT NOT NULL, model BLOB NOT NULL, training INTEGER NOT NULL,
           held INTEGER NOT NULL, old_loss REAL NOT NULL, loss REAL NOT NULL,
           accepted INTEGER NOT NULL);
         CREATE INDEX IF NOT EXISTS by_tool ON revisions(tool,accepted,id);",
    )?;
    Ok(db)
}

fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

// Decode and reread the committed edition on *every* run. A torn or damaged
// entry cannot obscure the last complete reviewed revision.
fn active(db: &Connection, tool: &str) -> Result<(i64, Value)> {
    let mut statement = db.prepare(
        "SELECT id,digest,model FROM revisions
         WHERE tool=?1 AND accepted=1 ORDER BY id DESC",
    )?;
    let mut rows = statement.query([tool])?;
    while let Some(row) = rows.next()? {
        let bytes: Vec<u8> = row.get(2)?;
        if digest(&bytes) != row.get::<_, String>(1)? {
            continue;
        }
        let Ok(value) = serde_json::from_slice::<Value>(&bytes) else { continue };
        if !value.is_object() || value["tool"] != tool {
            continue;
        }
        return Ok((row.get(0)?, value));
    }
    Ok((0, json!({})))
}

pub(crate) fn current(root: &Path, tool: &str) -> Result<Value> {
    tool_id(tool)?;
    if !root.join("editions.sqlite3").try_exists()? {
        return Ok(json!({}));
    }
    // Read-only opening keeps a long fit from serialising ordinary Create.
    let db = Connection::open_with_flags(
        root.join("editions.sqlite3"),
        rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY,
    )?;
    db.busy_timeout(std::time::Duration::from_secs(8))?;
    let (version, mut model) = active(&db, tool)?;
    if version != 0 {
        model["revision"] = version.into();
    }
    Ok(model)
}

fn retain(root: &Path, sha: &str, examples: &[(String, Observation)]) -> Result<Vec<String>> {
    let mut db = open(root)?;
    let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let mut changed = Vec::new();
    for (tool, sample) in examples {
        tool_id(tool)?;
        if sample.features.is_empty() || sample.features.values().any(|v| !v.is_finite()) {
            return Err("Missing or non-finite original measurements".into());
        }
        let approved = sample.correction.is_some();
        let data = zstd::stream::encode_all(serde_json::to_vec(sample)?.as_slice(), 1)?;
        let prior: Option<(bool, Vec<u8>)> = tx.query_row(
            "SELECT approved,observation FROM examples WHERE tool=?1 AND sha=?2",
            params![tool, sha], |row| Ok((row.get(0)?, row.get(1)?)),
        ).optional()?;
        if let Some((was_approved, previous)) = prior {
            if was_approved && !approved || previous == data {
                continue;
            }
            // Correction of an example cannot move it across the split.
            tx.execute(
                "UPDATE examples SET approved=?1,observation=?2 WHERE tool=?3 AND sha=?4",
                params![approved, data, tool, sha],
            )?;
        } else {
            // Reserve a real, independent comparison even in small libraries.
            // Thereafter assign by content, never by file name or directory.
            let (has_fit, has_hold): (bool, bool) = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM examples WHERE tool=?1 AND review=0),
                        EXISTS(SELECT 1 FROM examples WHERE tool=?1 AND review=1)",
                [tool], |row| Ok((row.get(0)?, row.get(1)?)),
            )?;
            let held = has_fit && (!has_hold || u8::from_str_radix(&sha[..2], 16)? < 51);
            tx.execute(
                "INSERT INTO examples VALUES(?1,?2,?3,?4,?5)",
                params![tool, sha, held, approved, data],
            )?;
        }
        changed.push(tool.clone());
    }
    tx.commit()?;
    Ok(changed)
}

fn visit(db: &Connection, tool: &str, held: bool,
         mut consume: impl FnMut(&str, Observation) -> Result<()>) -> Result<i64> {
    let mut statement = db.prepare(
        "SELECT sha,observation FROM examples WHERE tool=?1 AND review=?2 ORDER BY sha",
    )?;
    let mut rows = statement.query(params![tool, held])?;
    let mut count = 0;
    while let Some(row) = rows.next()? {
        let blob: Vec<u8> = row.get(1)?;
        let sample = serde_json::from_reader(zstd::Decoder::new(blob.as_slice())?)?;
        consume(&row.get::<_, String>(0)?, sample)?;
        count += 1;
    }
    Ok(count)
}

fn review(root: &Path, tool: &str) -> Result<Value> {
    tool_id(tool)?;
    let mut db = open(root)?;
    let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let (parent, baseline) = active(&tx, tool)?;
    let (training, candidate) = fit::learn(&tx, tool)?;
    let mut previous = 0.0;
    let mut proposed = 0.0;
    let mut comparisons = 0i64;
    let mut regressed_corrections = false;
    let held = visit(&tx, tool, true, |_, sample| {
        if let Some((old, new)) = fit::loss(tool, &sample, &baseline, &candidate)? {
            if sample.correction.is_some() && new > old + 1e-10 {
                regressed_corrections = true;
            }
            previous += old;
            proposed += new;
            comparisons += 1;
        }
        Ok(())
    })?;
    if training == 0 || comparisons == 0 {
        return Ok(json!({"tool":tool,"status":"needsExamples","training":training,
                         "held":held,"revision":parent}));
    }
    let old_loss = previous / comparisons as f64;
    let loss = proposed / comparisons as f64;
    if !old_loss.is_finite() || !loss.is_finite() {
        return Err("Invalid held-out evaluation".into());
    }
    let bytes = serde_json::to_vec(&candidate)?;
    let fingerprint = digest(&bytes);
    let accepted = !regressed_corrections && loss + 1e-10 < old_loss;
    let duplicate: Option<i64> = tx.query_row(
        "SELECT id FROM revisions WHERE tool=?1 AND parent=?2 AND digest=?3
          AND training=?4 AND held=?5 AND old_loss=?6 AND loss=?7 AND accepted=?8",
        params![tool, parent, fingerprint, training, held, old_loss, loss, accepted],
        |row| row.get(0),
    ).optional()?;
    let id = if let Some(id) = duplicate { id } else {
        tx.execute(
            "INSERT INTO revisions(tool,parent,digest,model,training,held,old_loss,loss,accepted)
             VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9)",
            params![tool, parent, fingerprint, bytes, training, held, old_loss, loss, accepted],
        )?;
        tx.last_insert_rowid()
    };
    if accepted && active(&tx, tool)?.0 != id {
        return Err("Candidate failed readback".into());
    }
    tx.commit()?;
    Ok(json!({"tool":tool, "status":if accepted {"accepted"} else {"retained"},
              "training":training,"held":held,"compared":comparisons,
              "revision":if accepted {id} else {parent},
              "currentLoss":old_loss,"candidateLoss":loss}))
}
