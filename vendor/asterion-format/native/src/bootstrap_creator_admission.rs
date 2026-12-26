//! E09 uses shared decoder slots. An observed text or synthesis operation
//! must not be discharged by renaming another program stage. All induction
//! heads must read the same hidden representation as the executable logits.
use super::{json, numbers, positive, text, Budget, Graph, Model, Path, Result, Value};

fn inputs(role: &str) -> (&'static str, &'static str) {
    match role {
        "operator-induction" => ("brief_tokens", "terms"),
        "architecture-synthesis" => ("architecture_brief", "tokens"),
        "source-text" => ("source_text", "tokens"),
        _ => ("brief_tokens", "tokens"),
    }
}

fn medium(role: &str) -> Option<(&'static str, usize)> {
    match role {
        "source-image" => Some(("image", 2)),
        "source-audio" => Some(("audio", 1)),
        "source-video" => Some(("video", 3)),
        _ => None,
    }
}

pub(super) fn profile(arch: &Value, m: &Model<'_>) -> Result<()> {
    let selected = &arch["source"]["creatorProfile"];
    let obs = &selected["observation_profiles"];
    let context = positive(selected, "context_capacity")?;
    let capacity = positive(selected, "token_capacity")?;
    if m.n("input_channels") != 4
        || m.n("context_width") % 2 != 0
        || m.n("vocabulary") < 264
        || obs.as_object().is_none_or(|o| o.len() != 5)
        || !obs["text"].is_object()
    {
        return Err("E_MODEL: E09 observation catalog".into());
    }
    for role in super::required("E09")? {
        let ports = &arch["programs"][*role]["inputs"];
        let (brief, terms) = inputs(role);
        let mut count = 2;
        if let Some((source, rank)) = medium(role) {
            let shape = numbers(&obs[source]["source_extent"])?;
            let channels = if source == "audio" {
                m.n("source_audio_channels")
            } else {
                4
            };
            if shape.len() != rank + 1
                || shape[0] != channels
                || numbers(&ports["media"]["shape"])? != [vec![1], shape].concat()
            {
                return Err("E_MODEL: E09 source channels or grid extent".into());
            }
            count += 1;
        } else if *role == "source-geometry" {
            let scene = &obs["geometry"]["construction_profile"];
            if ports["labels"]["shape"]
                != json!([
                    1,
                    positive(scene, "nodes")?,
                    positive(scene, "label_tokens")?
                ])
            {
                return Err("E_MODEL: E09 observed scene differs from profile".into());
            }
            count += 4;
        }
        if ports.as_object().is_none_or(|p| p.len() != count)
            || ports[brief]["shape"] != json!([1, context])
            || ports[terms]["shape"] != json!([1, capacity])
        {
            return Err("E_MODEL: E09 unregistered observation or capacity".into());
        }
    }
    Ok(())
}

fn observed(role: &str, stage: &Value) -> Result<()> {
    if text(stage, "graph")? != role
        || stage["inputs"].as_object().is_none_or(|bindings| {
            bindings
                .iter()
                .any(|(port, field)| field.as_str().and_then(|v| v.strip_prefix('/')) != Some(port))
        })
    {
        return Err("E_EVIDENCE: rebound E09 observation".into());
    }
    let losses = stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: E09 objectives")?;
    let required = [
        ("logits", "/targets"),
        ("family", "/family"),
        ("obligations", "/obligations"),
        ("parameters", "/parameters"),
        ("resource_prediction", "/resource_prediction"),
    ];
    let count = if role == "operator-induction" { 5 } else { 1 };
    if losses.len() != count
        || !required[..count].iter().all(|&(key, target)| {
            losses.iter().any(|obj| {
                obj["output"] == key
                    && obj["target"] == target
                    && obj["validity"].is_null()
                    && if matches!(key, "logits" | "family") {
                        obj["kind"] == "cross_entropy"
                            && obj["ignore_index"] == -100
                            && obj["class_axis"] == 2
                    } else {
                        obj["kind"] == "mse"
                    }
            })
        })
    {
        return Err("E_EVIDENCE: missing or substituted E09 target".into());
    }
    Ok(())
}

fn scene(m: &Model<'_>, p: &Path<'_>) -> Result<()> {
    let w = m.n("context_width");
    p.tensor(m, "construction.tokens.weight", &[m.n("vocabulary"), w])?;
    for (layer, n) in [(0, 16), (2, w)] {
        p.tensor(m, &format!("construction.numeric.{layer}.weight"), &[w, n])?;
        p.tensor(m, &format!("construction.numeric.{layer}.bias"), &[w])?;
    }
    for i in 0..2 {
        p.tensor(m, &format!("construction.lexical_norm.{i}.weight"), &[w])?;
        p.attention(m, &format!("construction.lexical.{i}"), w, w)?;
        p.gated(m, &format!("construction.lexical_ff.{i}"), w)?;
    }
    for i in 0..4 {
        p.tensor(m, &format!("construction.edge.{i}.weight"), &[w, w])?;
        p.tensor(m, &format!("construction.norm.{i}.weight"), &[w])?;
        p.attention(m, &format!("construction.graph.{i}"), w, w)?;
        p.gated(m, &format!("construction.ff.{i}"), w)?;
    }
    Ok(())
}

fn encoder(
    m: &Model<'_>,
    p: &Path<'_>,
    source: &str,
    rank: usize,
    g: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    p.need("media")?;
    let extent = numbers(&g["inputs"]["media"]["shape"])?;
    if extent.len() != rank + 2 {
        return Err("E_MODEL: E09 source rank".into());
    }
    let mut incoming = extent[1];
    let mut spatial = extent[2..].to_vec();
    let layer = |name: &str, out: u64, from: u64, kernel: u64| -> Result<()> {
        let mut shape = vec![out];
        if kernel > 0 {
            shape.push(from);
            shape.extend(vec![kernel; rank]);
        }
        p.tensor(m, &format!("{name}.weight"), &shape)?;
        p.tensor(m, &format!("{name}.bias"), &[out])
    };
    for (i, width) in numbers(&m.spec["codec_widths"])?.into_iter().enumerate() {
        b.charge(10, 0)?;
        let base = format!("{source}_source.stages.{i}");
        layer(&format!("{base}.0"), width, incoming, 3)?;
        for part in ["norm1", "norm2"] {
            layer(&format!("{base}.1.{part}"), width, 0, 0)?;
        }
        for part in ["first", "second"] {
            layer(&format!("{base}.1.{part}"), width, width, 3)?;
        }
        incoming = width;
        spatial.iter_mut().for_each(|n| *n = n.div_ceil(2));
    }
    layer(
        &format!("{source}_source.project"),
        m.n("context_width"),
        incoming,
        1,
    )?;
    // Position-bearing raw observations, not a pooled context or a latent
    // supplied in place of the original media. Check the actual attention
    // bank and its validity extent as well as the slot catalog.
    let count = spatial
        .iter()
        .try_fold(1u64, |v, n| v.checked_mul(*n))
        .ok_or("E_LIMIT: source grid")?;
    let size = numbers(&g["inputs"]["brief_tokens"]["shape"])?
        .last()
        .copied()
        .ok_or("E_MODEL: brief")?
        .checked_add(count)
        .ok_or("E_LIMIT: E09 attention grid")?;
    let rows = g["nodes"].as_array().ok_or("E_MODEL: E09 graph")?;
    b.charge(rows.len() as u64 * 3, 0)?;
    let has = |op: &str, attr: &str, want: Value, shape: Value| {
        rows.iter().any(|n| {
            n["id"].as_str().is_some_and(|id| p.edges.contains(id))
                && n["op"] == op
                && n["attrs"][attr] == want
                && n["shape"] == shape
        })
    };
    if !has(
        "position_grid",
        "spatial",
        json!(spatial),
        json!([1, count, m.n("context_width")]),
    ) || !has(
        "concat",
        "axis",
        json!(1),
        json!([1, size, m.n("context_width")]),
    ) || !has("concat", "axis", json!(3), json!([1, 1, 1, size]))
    {
        return Err("E_MODEL: E09 position-bearing source context required".into());
    }
    Ok(())
}

impl Graph<'_, '_> {
    pub(super) fn creator(&self, role: &str, p: &Path<'_>, b: &mut Budget<'_>) -> Result<()> {
        observed(role, self.stage)?;
        let m = self.model;
        let g = self.program;
        let (brief, terms) = inputs(role);
        p.need(brief)?;
        p.need(terms)?;
        p.intent(m, b)?;
        let root = if role.starts_with("source-") {
            "observation"
        } else {
            "program"
        };
        let nodes = g["nodes"].as_array().ok_or("E_MODEL: E09 graph")?;
        for (port, base) in [(brief, "intent"), (terms, root)] {
            b.charge(nodes.len() as u64, 0)?;
            let key = format!("parameter/{base}.tokens.weight");
            if !nodes.iter().any(|n| {
                n["op"] == "embedding"
                    && n["inputs"][0] == port
                    && n["inputs"][1] == key
                    && n["id"].as_str().is_some_and(|id| p.edges.contains(id))
            }) {
                return Err("E_MODEL: E09 embedded source or generation prefix differs".into());
            }
        }
        if let Some((source, rank)) = medium(role) {
            encoder(m, p, source, rank, g, b)?;
        }
        if role == "source-geometry" {
            scene(m, p)?;
        }
        let node = |id: &Value, b: &mut Budget<'_>| -> Result<&Value> {
            b.charge(nodes.len() as u64, 0)?;
            nodes
                .iter()
                .find(|r| r["id"] == *id)
                .ok_or_else(|| "E_MODEL: E09 computed prediction required".into())
        };
        let logits = node(&g["outputs"]["logits"], b)?;
        let hidden = &logits["inputs"][0];
        let norm = node(hidden, b)?;
        if logits["op"] != "linear"
            || logits["inputs"][1] != format!("parameter/{root}.logits.weight")
            || norm["op"] != "rms_norm"
            || norm["inputs"][1] != format!("parameter/{root}.norm.weight")
        {
            return Err("E_MODEL: E09 decoder head differs".into());
        }
        if role == "operator-induction" {
            for (output, slot, columns) in [
                ("family", "family", 16),
                ("obligations", "obligation", m.creator_obligations),
                ("parameters", "parameter", 8),
                ("resource_prediction", "cost", 3),
            ] {
                let mut head = node(&g["outputs"][output], b)?;
                if slot == "cost" {
                    if head["op"] != "softplus" {
                        return Err("E_MODEL: E09 costs must be positive".into());
                    }
                    head = node(&head["inputs"][0], b)?;
                }
                let bias = format!("{slot}.bias");
                let weight = format!("{slot}.weight");
                let aux = self.path(output, b)?;
                aux.tensor(m, &bias, &[columns])?;
                aux.tensor(m, &weight, &[columns, m.n("width")])?;
                if head["op"] != "linear"
                    || head["inputs"]
                        != json!([hidden, m.names[weight.as_str()], m.names[bias.as_str()]])
                {
                    return Err("E_MODEL: detached E09 induction head".into());
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn text_cannot_read_the_decoder_prefix_in_place_of_the_original() -> Result<()> {
        let mut stage = json!({"graph":"source-text","inputs":{"tokens":"/tokens","source_text":"/source_text"},
            "objectives":[{"kind":"cross_entropy","output":"logits","target":"/targets","class_axis":2,"ignore_index":-100}]});
        observed("source-text", &stage)?;
        stage["inputs"]["source_text"] = json!("/tokens");
        assert!(observed("source-text", &stage).is_err());
        Ok(())
    }

    #[test]
    fn all_induction_targets_are_separate_and_required() -> Result<()> {
        let mut stage = json!({"graph":"operator-induction","inputs":{"terms":"/terms","brief_tokens":"/brief_tokens"},
            "objectives":[{"kind":"cross_entropy","output":"logits","target":"/targets","class_axis":2,"ignore_index":-100},
                {"kind":"cross_entropy","output":"family","target":"/family","class_axis":2,"ignore_index":-100},
                {"kind":"mse","output":"obligations","target":"/obligations"},
                {"kind":"mse","output":"resource_prediction","target":"/resource_prediction"},
                {"kind":"mse","output":"parameters","target":"/parameters"}]});
        observed("operator-induction", &stage)?;
        stage["objectives"][4]["target"] = json!("/obligations");
        assert!(observed("operator-induction", &stage).is_err());
        stage["objectives"].as_array_mut().unwrap().pop();
        assert!(observed("operator-induction", &stage).is_err());
        Ok(())
    }
}
