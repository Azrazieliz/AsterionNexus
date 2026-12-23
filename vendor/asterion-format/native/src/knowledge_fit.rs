//! Fit tool-specific priors by weighted least squares, an observed transition
//! language model, and owner-labelled image prototypes. No held-out observation
//! is used in the fit, including for vocabulary, weights, or label assignment.
use super::{visit, Features, Observation, Result};
use rusqlite::{params, Connection};
use serde_json::{json, Value};
use std::collections::BTreeMap;

#[derive(Default)]
struct Regression {
    // A separate intercept per measurable feature. Missing features are absent
    // observations, not zero-valued targets (e.g. timbre on a silent interval).
    stats: BTreeMap<String, (f64, f64)>,
}

impl Regression {
    fn add(&mut self, values: &Features, weight: f64) {
        for (key, &value) in values {
            let (mean, total) = self.stats.entry(key.clone()).or_default();
            *total += weight;
            *mean += (value - *mean) * weight / *total;
        }
    }

    fn emit(self, dst: &mut Value) {
        for (name, (mean, _)) in self.stats {
            if let Some((target, field)) = name.split_once('/') {
                let value = match field {
                    "width" | "height" | "durationMs" | "sentenceWords" | "paragraphWords" =>
                        json!(mean.round() as i64),
                    _ => json!(mean),
                };
                dst["defaults"][target][field] = value;
            } else {
                dst[name.as_str()] = json!(mean);
            }
        }
    }
}

pub(super) fn learn(db: &Connection, tool: &str) -> Result<(i64, Value)> {
    let mut model = json!({"tool":tool,"schema":1});
    let mut regression = Regression::default();
    let mut classes = BTreeMap::<String, Regression>::new();
    if tool == "E09" {
        db.execute_batch(
            "CREATE TEMP TABLE IF NOT EXISTS settings(
               key TEXT NOT NULL, x REAL NOT NULL, weight INTEGER NOT NULL);
             DELETE FROM settings;",
        )?;
    }
    if tool == "E07" {
        db.execute_batch(
            "CREATE TEMP TABLE IF NOT EXISTS lexicon(
                word TEXT NOT NULL, next TEXT NOT NULL, n INTEGER NOT NULL,
                PRIMARY KEY(word,next)) WITHOUT ROWID;
             DELETE FROM lexicon;",
        )?;
    }
    let count = visit(db, tool, false, |sha, sample| {
        let weight = if sample.correction.is_some() { 3u32 } else { 1 };
        if tool == "E09" {
            let mut put = db.prepare_cached("INSERT INTO settings VALUES(?1,?2,?3)")?;
            for (field, value) in &sample.features {
                put.execute(params![field, value, weight])?;
            }
        } else {
            regression.add(&sample.features, f64::from(weight));
        }
        if let Some(correction) = &sample.correction {
            if tool == "E08" && !correction.after.is_empty() {
                let class = &correction.after;
                classes.entry(class.clone()).or_default().add(&sample.features, 1.);
                model["identities"][sha] = json!(class);
            }
            if tool == "E07" && !correction.before.is_empty() && !correction.after.is_empty() {
                model["replacements"][correction.before.as_str()] = json!(correction.after);
            }
        }
        if tool == "E07" {
            let mut upsert = db.prepare_cached(
                "INSERT INTO lexicon(word,next,n) VALUES(?1,?2,?3)
                 ON CONFLICT(word,next) DO UPDATE SET n=n+excluded.n",
            )?;
            for (word, continuations) in sample.pairs {
                for (next, n) in continuations {
                    upsert.execute(params![word, next, n.checked_mul(u64::from(weight))
                        .ok_or("Word count overflow")?])?;
                }
            }
        }
        Ok(())
    })?;
    if tool == "E09" {
        // Robust, owner-weighted median per target and setting. A single
        // extreme dimension in a Knowledge file cannot pull the mean.
        let mut query = db.prepare(
            "WITH ranked AS (
                SELECT key, x, SUM(weight) OVER (PARTITION BY key ORDER BY x) AS pos,
                    SUM(weight) OVER (PARTITION BY key) AS n FROM settings)
             SELECT key, MIN(x) FROM ranked WHERE pos * 2 >= n GROUP BY key",
        )?;
        let mut rows = query.query([])?;
        while let Some(row) = rows.next()? {
            regression.stats.insert(row.get(0)?, (row.get(1)?, 1.));
        }
    }
    regression.emit(&mut model);
    for (name, group) in classes {
        group.emit(&mut model["classes"][name.as_str()]);
    }
    if tool == "E07" {
        // Count every occurrence in every training original. Only the deployed
        // language model is pruned, not the Library or the fitting population.
        let mut query = db.prepare(
            "WITH lex AS (
               SELECT word,next,n,sum(n) OVER (PARTITION BY word) AS total,
               row_number() OVER (PARTITION BY word ORDER BY n DESC,next) AS rank
               FROM lexicon)
             SELECT word,next,CAST(n AS REAL)/total FROM lex WHERE rank<=12
             ORDER BY total DESC,word,rank LIMIT 65536",
        )?;
        let mut rows = query.query([])?;
        while let Some(row) = rows.next()? {
            let word: String = row.get(0)?;
            let next: String = row.get(1)?;
            model["transitions"][word.as_str()][next.as_str()] = json!(row.get::<_, f64>(2)?);
        }
    }
    Ok((count, model))
}

// The defaults here match the production readers. Use each feature's natural
// scale so e.g. frame rate cannot mask an equally serious timing regression.
fn default_for(tool: &str, key: &str) -> (f64, f64) {
    match (tool, key) {
        ("E01","red") => (0.55,1.), ("E01","green") => (0.52,1.),
        ("E01","blue") => (0.51,1.), ("E01","luma") => (0.53,1.),
        ("E01","contrast") => (0.24,0.5), ("E01","saturation") => (0.38,1.),
        ("E02","green"|"luma") => (0.48,1.), ("E02","blue") => (0.46,1.),
        ("E02","contrast") => (0.2,0.5), ("E02","saturation") => (0.26,1.),
        ("E02","edge") => (0.04,0.5), (_,"edge") => (0.08,0.5),
        (_,"saturation") => (0.35,1.), (_,"contrast") => (0.22,0.5),
        ("E04","aspect") => (16./9.,2.), (_,"aspect") => (1.,2.),
        (_,"depthRatio") => (0.18,1.), (_,"density") => (1.8,2.),
        (_,"roughness") => (0.58,1.), (_,"metallic") => (0.,1.),
        (_,"fps") => (24.,30.), (_,"duration"|"durationSeconds") => (3.,15.),
        (_,"durationMs") => (3000.,15000.), (_,"motion") => (0.05,0.25), (_,"panX") => (0.005,0.1),
        (_,"bpm") => (110.,120.), ("E06","pitch") => (165.,200.),
        (_,"pitch") => (261.6256,300.), ("E06","rms") => (0.135,0.5),
        (_,"rms") => (0.16,0.5), ("E06","brightness") => (0.32,1.),
        (_,"brightness") => (0.45,1.), ("E06","voiced") => (0.7,1.),
        (_,"voiced") => (0.8,1.), (_,"syllablesPerSecond") => (4.,5.),
        (_,"sentenceWords") => (16.,20.), (_,"paragraphWords") => (80.,100.),
        (_,"dialogue") => (0.1,1.), (_,"width"|"height") => (1024.,1024.),
        (_,"speed"|"volume"|"rate"|"scale") => (1.,1.),
        _ => (0.5,1.),
    }
}

fn feature_loss(tool: &str, sample: &Observation, prior: &Value, proposal: &Value)
    -> Option<(f64, f64)> {
    let mut old = 0.;
    let mut new = 0.;
    let mut n = 0u32;
    for (name, &target) in &sample.features {
        let (from, field) = name.split_once('/').unwrap_or((tool, name));
        let parameter = |model: &Value| {
            if tool == "E09" { model["defaults"][from][field].as_f64() }
            else { model[field].as_f64() }
        };
        // Require out-of-sample support for the same predictive target.
        if parameter(proposal).is_none() && parameter(prior).is_none() { continue; }
        let (default, scale) = default_for(from, field);
        let error = |v: &Value| ((parameter(v).unwrap_or(default) - target) / scale).powi(2);
        old += error(prior);
        new += error(proposal);
        n += 1;
    }
    (n > 0).then(|| (old / f64::from(n), new / f64::from(n)))
}

fn word_loss(sample: &Observation, model: &Value) -> f64 {
    let mut loss = 0.;
    let mut total = 0.;
    for (word, pairs) in &sample.pairs {
        for (next, &count) in pairs {
            let p = model["transitions"][word.as_str()][next.as_str()].as_f64().unwrap_or(0.);
            let weight = count as f64;
            loss -= weight * p.max(1e-8).ln();
            total += weight;
        }
    }
    if total > 0. { loss / total / -(1e-8f64).ln() } else { 0. }
}

fn class_loss(sample: &Observation, expected: &str, model: &Value) -> f64 {
    let Some(groups) = model["classes"].as_object() else { return 1.; };
    let nearest = groups.iter().map(|(class, centre)| {
        let distance = sample.features.iter().map(|(feature, &target)| {
            let (default, scale) = default_for("E08", feature);
            ((centre[feature.as_str()].as_f64().unwrap_or(default)-target)/scale).powi(2)
        }).sum::<f64>();
        (class, distance)
    }).min_by(|a, b| a.1.total_cmp(&b.1));
    if nearest.is_some_and(|(name, _)| name == expected) { 0. } else { 1. }
}

pub(super) fn loss(tool: &str, sample: &Observation, prior: &Value, proposal: &Value)
    -> Result<Option<(f64, f64)>> {
    let Some((old, new)) = feature_loss(tool, sample, prior, proposal) else {
        return Ok(None);
    };
    let extra = |model: &Value| {
        let mut penalty = if tool == "E07" { word_loss(sample, model) } else { 0. };
        if let Some(c) = &sample.correction {
            if tool == "E08" && !c.after.is_empty() {
                penalty += class_loss(sample, &c.after, model);
            }
            if tool == "E07" && !c.before.is_empty()
                && model["replacements"][c.before.as_str()].as_str() != Some(c.after.as_str()) {
                penalty += 1.;
            }
        }
        penalty
    };
    Ok(Some((old + extra(prior), new + extra(proposal))))
}
