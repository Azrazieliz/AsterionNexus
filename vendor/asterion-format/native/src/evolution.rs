//! Host-pinned evaluator, held-out rows and transactional election of a scoped parameter.
use crate::{
    canonical, executor::Environment, persistence::hash, session::string, Package, Result,
};
use serde_json::{json, Value};
use std::{collections::BTreeSet, sync::atomic::AtomicBool};
fn scores(
    env: &Environment,
    policy: &Value,
    value: &Value,
    rows: &[Value],
    cancel: &AtomicBool,
) -> Result<Vec<i64>> {
    rows.iter()
        .map(|ex| {
            let input = json!({"candidate":value,"sample":ex["input"]});
            let r = env.run_with(string(policy, "entry")?, &input, 0, false, cancel)?;
            let n = r["result"].as_i64().ok_or("E_TYPE: integer prediction")?;
            let y = ex["target"].as_i64().ok_or("E_TYPE: integer target")?;
            n.checked_sub(y)
                .and_then(i64::checked_abs)
                .filter(|n| *n <= 9_007_199_254_740_991)
                .ok_or_else(|| "E_LIMIT: score".into())
        })
        .collect()
}
pub fn experiment(
    env: &Environment,
    policy: &Value,
    current: &Value,
    cancel: &AtomicBool,
) -> Result<Value> {
    let (_, pin, _) = env.snapshot(env.root_id())?;
    if policy["evaluator"] != pin {
        return Err("E_AUTHORITY: evaluator pin".into());
    }
    let rows = |k: &str| {
        policy[k]
            .as_array()
            .filter(|v| !v.is_empty() && v.len() <= 256)
            .ok_or("E_LIMIT: experiment dimensions")
    };
    let (train, holdout, candidates) = (rows("train")?, rows("holdout")?, rows("candidates")?);
    if train.len() + holdout.len() > 256 || (train.len() + holdout.len()) * candidates.len() > 8192
    {
        return Err("E_LIMIT: experiment evaluations".into());
    }
    let unique = train
        .iter()
        .map(|r| canonical(&r["input"]))
        .collect::<Result<BTreeSet<_>>>()?;
    for row in holdout {
        if unique.contains(&canonical(&row["input"])?) {
            return Err("E_EVIDENCE: train and holdout overlap".into());
        }
    }
    let trial = |v: &Value| -> Result<Value> {
        Ok(
            json!({"value":v,"loss":scores(env,policy,v,train,cancel)?,"regression":scores(env,policy,v,holdout,cancel)?}),
        )
    };
    let baseline = trial(current)?;
    let mut best = baseline.clone();
    let sum = |t: &Value| {
        t["loss"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_i64)
            .map(i128::from)
            .sum::<i128>()
    };
    let mut trials = vec![];
    for c in candidates {
        let t = match trial(c) {
            Ok(t) => t,
            Err(e) => {
                if cancel.load(std::sync::atomic::Ordering::Relaxed) {
                    return Err("E_CANCELLED".into());
                }
                let s = e.to_string();
                trials.push(json!({"value":c,"error":s.split(':').next(),"detail":s}));
                continue;
            }
        };
        let fits = t["regression"]
            .as_array()
            .ok_or("E_TYPE")?
            .iter()
            .zip(baseline["regression"].as_array().ok_or("E_TYPE")?)
            .all(|(v, old)| v.as_i64() <= old.as_i64());
        if fits
            && sum(&t) < sum(&baseline)
            && (sum(&t), canonical(c)?) < (sum(&best), canonical(&best["value"])?)
        {
            best = t.clone()
        }
        trials.push(t);
    }
    Ok(
        json!({"policy":hash(canonical(policy)?.as_bytes()),"baseline":baseline,"trials":trials,"selected":best["value"],"improved":best!=baseline,"evaluator":pin}),
    )
}
pub fn evolve(
    p: &Package,
    branch: &str,
    expected: &str,
    env: &Environment,
    policy: &Value,
    grant: &str,
    cancel: &AtomicBool,
) -> Result<Value> {
    let m = p.manifest(expected)?;
    let owner = string(&m, "id")?;
    let id = string(policy, "target")?;
    if hash(canonical(policy)?.as_bytes()) != grant
        || m["profile"] != "model"
        || m["id"] != policy["package"]
        || env.snapshot(owner).is_ok()
    {
        return Err("E_AUTHORITY: evolution policy".into());
    }
    let mut target = p.object(expected, id)?;
    if target["type"] != "model:parameter" || target["authority"] != "evolvable" {
        return Err("E_AUTHORITY: protected target".into());
    }
    let mut report = experiment(env, policy, &target["value"], cancel)?;
    let logid = format!(
        "Experiment.{}",
        hash(canonical(&json!([expected, report]))?.as_bytes())
    );
    if m["objects"].get(&logid).is_some() {
        return Err("E_CONFLICT: existing trial identifier".into());
    }
    let mut changes = vec![
        json!({"id":logid,"type":"evolution:trial","refs":[],"value":{"policy":policy,"report":report,"from":expected}}),
    ];
    if report["improved"] == true {
        target["value"] = report["selected"].clone();
        changes.push(target);
    }
    if cancel.load(std::sync::atomic::Ordering::Relaxed) {
        return Err("E_CANCELLED".into());
    }
    let revision = p.revise(branch, expected, &changes, "bounded-experiment")?;
    report["revision"] = json!(revision);
    report["parent"] = json!(expected);
    report["experiment"] = json!(logid);
    Ok(report)
}
