//! Recover the inference graph from each signed teaching path. No labels,
//! masks, dummy supervision, sample pages or imported weights become code.
use super::finish::{at, edge, extract, key};
use super::*;
type Heads = BTreeMap<&'static str, Value>;

/// Original camera pages are taught in a view batch. The runtime projects a
/// single view per call. Only strictly batch-independent operators are allowed
/// in this cut. The spatial positional constant is already batch-broadcast.
fn camera(
    heads: &mut Heads,
    g: &Value,
    ns: &[Value],
    is_depth: bool,
    b: &mut Budget<'_>,
) -> Result<()> {
    let (name, stem, entry) = if is_depth {
        ("depth-fields", "depth", "geometry.depth-context")
    } else {
        (
            "reference-fields",
            "reference",
            "geometry.reference-context",
        )
    };
    let begin = at(ns, "conv", &format!("parameter/{stem}_stages.0.0.weight"))?;
    let projection = at(ns, "conv", &format!("parameter/{stem}_projection.weight"))?;
    let end = projection + 5;
    let last = ns.get(end - 1).ok_or("E_MODEL: E03 view positions")?;
    let wire = key(&ns[begin], 0)?;
    if last["op"] != "add"
        || ns[projection + 1]["op"] != "reshape"
        || ns[projection + 2]["op"] != "transpose"
        || ns[projection + 3]["op"] != "constant"
        || begin == 0
        || wire != edge(begin - 1)
        || ns[begin - 1]["op"] != "reshape"
        || ns[begin - 1]["inputs"] != json!([format!("{stem}_images")])
    {
        return Err("E_MODEL: E03 spatial camera graph".into());
    }
    let mut cut = Heads::new();
    extract(
        &mut cut,
        g,
        name,
        entry,
        begin,
        end,
        &[("media", wire)],
        &[("context", &edge(end - 1))],
        b,
    )?;
    let mut graph = cut.remove(name).ok_or("E_MODEL: E03 view cut")?;
    let count = graph["inputs"]["media"]["shape"][0]
        .as_u64()
        .filter(|n| *n > 0)
        .ok_or("E_MODEL: E03 views")?;
    graph["inputs"]["media"]["shape"][0] = json!(1);
    for n in graph["nodes"]
        .as_array_mut()
        .ok_or("E_MODEL: E03 camera nodes")?
    {
        if n["op"] == "constant" && n["shape"][0] == 1 {
            continue;
        }
        if n["shape"][0] != count {
            return Err("E_MODEL: coupled E03 view batch".into());
        }
        match n["op"].as_str() {
            Some("conv" | "group_norm" | "silu" | "add") => {}
            Some("reshape") if n["attrs"]["shape"] == n["shape"] => {
                n["attrs"]["shape"][0] = json!(1);
            }
            Some("transpose") if n["attrs"]["permutation"] == json!([0, 2, 1]) => {}
            _ => return Err("E_MODEL: coupled E03 view operation".into()),
        }
        n["shape"][0] = json!(1);
    }
    if heads
        .insert(name, graph.clone())
        .is_some_and(|prior| prior != graph)
    {
        return Err(
            "E_MODEL: E03 reconstruction and correspondence use different visual features".into(),
        );
    }
    Ok(())
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let mut h = Heads::new();
    let programs = object(arch, "programs")?;
    if programs.len() != 8 {
        return Err("E_MODEL: E03 complete curriculum".into());
    }
    for (role, g) in programs {
        if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1" {
            return Err("E_MODEL: E03 numeric policy".into());
        }
        let ns = g["nodes"]
            .as_array()
            .filter(|v| !v.is_empty())
            .ok_or("E_MODEL: E03 nodes")?;
        let outputs = object(g, "outputs")?
            .iter()
            .map(|(k, v)| Ok((k.as_str(), v.as_str().ok_or("E_MODEL: E03 output")?)))
            .collect::<Result<Vec<_>>>()?;
        if role == "surface-codec" {
            let dec = at(
                ns,
                "conv",
                "parameter/surface_texture.codec.decoder.0.weight",
            )?;
            let latent = key(&ns[dec], 0)?;
            extract(
                &mut h,
                g,
                "texture-encode",
                "codec.encode",
                0,
                dec,
                &[("media", "media")],
                &[("latent", latent)],
                b,
            )?;
            extract(
                &mut h,
                g,
                "texture-decode",
                "codec.decode",
                dec,
                ns.len(),
                &[("latent", latent)],
                &[("media", nonempty(&g["outputs"], "reconstruction")?)],
                b,
            )?;
            continue;
        }
        let prefix = ns
            .iter()
            .rposition(|n| n["op"] == "not_equal" && n["inputs"] == json!(["brief_tokens"]))
            .filter(|&i| i > 0)
            .ok_or("E_MODEL: E03 literal brief mask")?;
        extract(
            &mut h,
            g,
            "context",
            "intent",
            0,
            prefix,
            &[("tokens", "brief_tokens")],
            &[("context", &edge(prefix - 1))],
            b,
        )?;
        if role == "surface-flow" {
            let m = at(ns, "linear", "parameter/material_context.weight")?;
            let f = at(ns, "conv", "parameter/surface_texture.input.weight")?;
            if f != m + 4 || ns[m + 1]["op"] != "concat" || ns[m + 3]["op"] != "concat" {
                return Err("E_MODEL: E03 material and mask".into());
            }
            extract(
                &mut h,
                g,
                "texture-material",
                "geometry.material-context",
                m,
                m + 2,
                &[("native", key(&ns[m + 1], 0)?), ("material", "material")],
                &[("context", &edge(m + 1))],
                b,
            )?;
            extract(
                &mut h,
                g,
                "texture-flow",
                "media.velocity",
                f,
                ns.len(),
                &[
                    ("state", "state"),
                    ("time", "time"),
                    ("native", &edge(m + 1)),
                    ("native_mask", &edge(m + 3)),
                ],
                &outputs,
                b,
            )?;
            continue;
        }
        let (name, root) = match role.as_str() {
            "geometry" => ("geometry", "program"),
            "reference-reconstruction" => ("reference-reconstruction", "program"),
            "native-conditioning" => ("rig-construction", "native_structure"),
            "native-surface" | "solid-depth-construction" => ("surface", "native_structure"),
            "reference-correspondence" => ("reference-correspondence", "reference_observation"),
            _ => return Err("E_MODEL: unexpected E03 role".into()),
        };
        let start = at(ns, "embedding", &format!("parameter/{root}.tokens.weight"))?;
        if start < 2 {
            return Err("E_MODEL: E03 native condition".into());
        }
        if role == "native-conditioning" {
            if ns[start - 2]["op"] != "concat" || ns[start - 1]["op"] != "concat" {
                return Err("E_MODEL: E03 native fusion".into());
            }
            extract(
                &mut h,
                g,
                "native-construction",
                "native.construction",
                prefix + 2,
                start - 2,
                &[
                    ("labels", "labels"),
                    ("fields", "fields"),
                    ("adjacency", "adjacency"),
                    ("valid", "valid"),
                ],
                &[
                    ("context", key(&ns[start - 2], 1)?),
                    ("mask", key(&ns[start - 1], 1)?),
                ],
                b,
            )?;
        }
        if role.starts_with("reference-") || role == "solid-depth-construction" {
            camera(&mut h, g, ns, role == "solid-depth-construction", b)?;
        }
        let context = edge(start - 2);
        let mask = edge(start - 1);
        let mut inputs = vec![
            ("tokens", "tokens"),
            ("native", context.as_str()),
            ("native_mask", mask.as_str()),
        ];
        let entry = if root == "program" {
            inputs.extend([("vertices", "vertices"), ("joints", "joints")]);
            "geometry"
        } else {
            "sequence"
        };
        extract(
            &mut h,
            g,
            name,
            entry,
            start,
            ns.len(),
            &inputs,
            &outputs,
            b,
        )?;
    }
    if h.len() != 13 {
        return Err("E_MODEL: E03 incomplete native heads".into());
    }
    Ok(h)
}
