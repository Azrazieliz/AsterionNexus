//! Private E02 Genesis. The image composer shares the owned image, source
//! edit and context heads. Only E02 carries spectrally typed scene and
//! inverse proposal decoders. No calibrated fit, transport or acceptance
//! follows merely from training a proposal head.
use super::super::parse;
use super::finish::{edge, extract, symbolically_bind};
use super::*;

fn dimension(v: &Value) -> Result<u64> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_MODEL: bounded E02 dimensions required")?)
}

fn bands(profile: &Value) -> Result<u64> {
    Ok(profile["spectralCount"]
        .as_u64()
        .filter(|n| (1..=1 << 17).contains(n))
        .ok_or("E_MODEL: explicit E02 spectral extent, independent of image channels")?)
}

/// Reuse the production decoder grammars, with only the acquired spectral
/// and view dimensions relocated. In particular a caller cannot supply a
/// schema containing the answer to either task.
pub(super) fn schema(key: &str, arch: &Value, b: &mut Budget<'_>) -> Result<Value> {
    if !matches!(key, "physical-scene" | "inverse-hypotheses")
        || arch["source"]["ownedArchitecture"]["profile"] != "E02"
    {
        return Err("E_MODEL: only E02 owns a radiometric decoder".into());
    }
    let profile = &arch["source"]["imageProfile"];
    let n = bands(profile)?;
    let views = dimension(&profile["inverse"]["maximumViews"])?;
    if views < 2 {
        return Err("E_MODEL: E02 inverse requires multiple fit slots".into());
    }
    let mut schemas = parse(include_bytes!("bootstrap_radiometric.json"), b)?;
    let mut result = schemas[key].take();
    symbolically_bind(
        &mut result,
        &json!({"spectrum":n, "volumeFloor":n*8, "views":views}),
    )?;
    Ok(result)
}

/// E02 targets are retained, digest-bound, unshifted BPE observations. A
/// valid byte stream alone is not evidence that the scene/inverse roles
/// were taught the right type, or that all cameras correspond to fit pages.
pub(super) fn validate_label(
    role: &str,
    arch: &Value,
    raw: &[u8],
    views: usize,
    b: &mut Budget<'_>,
) -> Result<()> {
    let name = match role {
        "radiometric-construction" if views == 1 => "physical-scene",
        "radiometric-inverse" if views >= 2 => "inverse-hypotheses",
        _ => return Err("E_EVIDENCE: inconsistent E02 role or fit view count".into()),
    };
    b.with_memory_cap(b.limits.memory_bytes, |b| {
        let expected = schema(name, arch, b)?;
        let value = parse(raw, b)?;
        b.charge((raw.len() as u64) * 32 + 1, 0)?;
        if !crate::owned_decode::valid(&value, &expected) {
            return Err(
                "E_EVIDENCE: E02 teaching document differs from the native proposal grammar".into(),
            );
        }
        let scene = if name == "inverse-hypotheses" {
            let native = &value["native"];
            if ["cameras", "exposures"]
                .iter()
                .any(|k| native[*k].as_array().map(Vec::len) != Some(views))
            {
                return Err(
                    "E_EVIDENCE: every E02 fit image requires its own labelled camera and exposure"
                        .into(),
                );
            }
            &native["scene"]
        } else {
            &value["scene"]
        };
        let materials = scene["materials"]
            .as_array()
            .ok_or("E_EVIDENCE: E02 materials")?
            .len();
        let media = scene["media"]
            .as_array()
            .ok_or("E_EVIDENCE: E02 media")?
            .len();
        if scene["triangles"].as_array().is_none_or(|rows| {
            rows.iter().any(|row| {
                row["material"]
                    .as_u64()
                    .is_none_or(|n| n >= materials as u64)
            })
        }) || scene["materials"].as_array().is_none_or(|rows| {
            rows.iter().any(|row| {
                let medium = &row["interiorMedium"];
                if medium.is_null() {
                    return row["kind"] == "dielectric";
                }
                medium.as_u64().is_none_or(|n| {
                    n >= media as u64
                        || (row["kind"] == "dielectric"
                            && scene["media"][n as usize]["refractiveIndex"]
                                != row["refractiveIndex"])
                })
            })
        }) {
            return Err("E_EVIDENCE: dangling E02 surface, volume or dielectric source".into());
        }
        Ok(())
    })
}

// Compare the actual supervised composition, not merely the presence of
// independently named parameter slots. These joins have no learned slots
// of their own and must not hide another operation during extraction.
struct Join<'a> {
    rows: &'a [Value],
    cursor: usize,
}
impl Join<'_> {
    fn check(&mut self, op: &str, inputs: Value, shape: Value, attrs: Value) -> Result<String> {
        let id = edge(self.cursor);
        if self.rows.get(self.cursor)
            != Some(&json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}))
        {
            return Err(format!(
                "E_MODEL: E02 physical projection, mask or context join changed at {id}"
            )
            .into());
        }
        self.cursor += 1;
        Ok(id)
    }
    fn reshape(&mut self, input: &str, shape: Value) -> Result<String> {
        self.check(
            "reshape",
            json!([input]),
            shape.clone(),
            json!({"shape":shape}),
        )
    }
    fn pad(&mut self, input: &str, shape: Value, start: Value) -> Result<String> {
        self.check(
            "pad",
            json!([input]),
            shape.clone(),
            json!({"shape":shape,"start":start}),
        )
    }
    fn expand(&mut self, input: &str, shape: Value) -> Result<String> {
        self.check(
            "expand",
            json!([input]),
            shape.clone(),
            json!({"shape":shape}),
        )
    }
}

// The inverse teaching graph is the exact same source encoder as in the
// codec and direct physical route, operating on a view batch. Only the
// leading batch extent and temporary wire identities may differ.
fn codec_batch(
    join: &mut Join<'_>,
    source: &Value,
    input: &str,
    batch: u64,
    b: &mut Budget<'_>,
) -> Result<String> {
    let nodes = source["nodes"]
        .as_array()
        .filter(|v| !v.is_empty())
        .ok_or("E_MODEL: E02 source encoder nodes")?;
    let start = join.cursor;
    for (i, row) in nodes.iter().enumerate() {
        b.charge(
            value_bytes(row, b.limits.memory_bytes, 0)?.div_ceil(16) + 1,
            0,
        )?;
        let mut inputs = row["inputs"].clone();
        for arg in inputs
            .as_array_mut()
            .ok_or("E_MODEL: E02 encoder operands")?
        {
            let wire = arg.as_str().ok_or("E_MODEL: E02 encoder wire")?;
            if wire == "media" {
                *arg = json!(input);
            } else if wire.starts_with("value/") {
                let slot = super::finish::producer(&nodes[..i], wire)?;
                *arg = json!(edge(start + slot));
            }
        }
        let mut shape = row["shape"].clone();
        let mut attrs = row["attrs"].clone();
        if shape[0] != 1 {
            return Err("E_MODEL: E02 source encoder batch".into());
        }
        shape[0] = json!(batch);
        if attrs.get("shape").is_some() {
            if attrs["shape"][0] != 1 {
                return Err("E_MODEL: E02 source padding batch".into());
            }
            attrs["shape"][0] = json!(batch);
        }
        join.check(nonempty(row, "op")?, inputs, shape, attrs)?;
    }
    if source["outputs"]["latent"] != edge(nodes.len() - 1) {
        return Err("E_MODEL: E02 source encoding is not the final learned latent".into());
    }
    Ok(edge(join.cursor - 1))
}

/// Split only graph boundaries learned by the actual V2 curriculum.
/// No teacher tokens, images, loss targets or fitted latents are emitted as
/// graph constants. The inverse branch must gate pixels *and* biased source
/// features plus attention, and have the same acquired projection as scene.
pub(super) fn extend(
    arch: &Value,
    heads: &mut BTreeMap<&'static str, Value>,
    b: &mut Budget<'_>,
) -> Result<()> {
    let source = &arch["source"];
    let profile = &source["imageProfile"];
    let spec = &source["ownedArchitecture"];
    if spec["profile"] != "E02" {
        return Err("E_MODEL: physical selection requires E02".into());
    }
    let slots = dimension(&profile["inverse"]["maximumViews"])?;
    let text = dimension(&profile["context_capacity"])?;
    let context = text + dimension(&profile["construction"]["nodes"])?;
    let width = dimension(&spec["context_width"])?;
    let channels = dimension(&spec["input_channels"])?;
    let h = dimension(&profile["extent"][0])?;
    let w = dimension(&profile["extent"][1])?;
    let latent = dimension(&spec["latent_channels"])?;
    let vocab = dimension(&spec["vocabulary"])?;
    let spatial =
        &heads.get("decode").ok_or("E_MODEL: E02 shared decoder")?["inputs"]["latent"]["shape"];
    let cells = dimension(&spatial[2])? * dimension(&spatial[3])?;
    if slots < 2
        || !matches!(channels, 3 | 4)
        || cells > 1 << 20
        || (context + slots * cells) * width > 1 << 20
    {
        return Err("E_LIMIT: E02 selected fit and scene extent".into());
    }
    let prompt = heads
        .get("context")
        .and_then(|v| v["nodes"].as_array())
        .filter(|v| !v.is_empty())
        .ok_or("E_MODEL: E02 shared learned context")?
        .len();
    for (role, head, root, capacity, batch) in [
        (
            "radiometric-construction",
            "physical-scene",
            "radiance_scene",
            dimension(&profile["token_capacity"])?,
            1,
        ),
        (
            "radiometric-inverse",
            "inverse-hypotheses",
            "radiance_inverse",
            dimension(&profile["inverse"]["tokenCapacity"])?,
            slots,
        ),
    ] {
        let g = &arch["programs"][role];
        let rows = g["nodes"].as_array().ok_or("E_MODEL: E02 physical nodes")?;
        b.charge(rows.len() as u64 * 24 + 1, 0)?;
        if g["entry"] != "sequence"
            || g["inputs"]["tokens"]["shape"] != json!([1, capacity])
            || g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1"
            || g["owned_architecture"] != heads["context"]["owned_architecture"]
        {
            return Err("E_MODEL: E02 scene/inverse sequence signature".into());
        }
        extract(
            heads,
            g,
            "context",
            "intent",
            0,
            prompt,
            &[("tokens", "brief_tokens")],
            &[("context", &edge(prompt - 1))],
            b,
        )?;
        let mut join = Join {
            rows,
            cursor: prompt,
        };
        let active = join.check(
            "not_equal",
            json!(["brief_tokens"]),
            json!([1, text]),
            json!({"scalar":0}),
        )?;
        let mask = join.reshape(&active, json!([1, 1, 1, text]))?;
        let brief = join.pad(
            &edge(prompt - 1),
            json!([1, context, width]),
            json!([0, 0, 0]),
        )?;
        let attention = join.pad(&mask, json!([1, 1, 1, context]), json!([0, 0, 0, 0]))?;

        let media = if batch == 1 {
            if g["inputs"]["media"]["shape"] != json!([1, channels, h, w]) {
                return Err("E_MODEL: E02 direct source grid".into());
            }
            "media".to_owned()
        } else {
            if g["inputs"]["reference_images"]["shape"] != json!([1, slots, channels, h, w])
                || g["inputs"]["reference_valid"]["shape"] != json!([1, slots])
            {
                return Err("E_MODEL: E02 source bank size".into());
            }
            let valid = join.reshape("reference_valid", json!([1, slots, 1, 1, 1]))?;
            let gated = join.check(
                "mul",
                json!(["reference_images", valid]),
                json!([1, slots, channels, h, w]),
                json!({}),
            )?;
            join.reshape(&gated, json!([slots, channels, h, w]))?
        };
        let first = join.cursor;
        let encoded = codec_batch(
            &mut join,
            heads
                .get("source-encode")
                .ok_or("E_MODEL: E02 shared source encoder")?,
            &media,
            batch,
            b,
        )?;
        let flattened = join.reshape(&encoded, json!([batch, latent, cells]))?;
        let pixels = join.check(
            "transpose",
            json!([flattened]),
            json!([batch, cells, latent]),
            json!({"permutation":[0,2,1]}),
        )?;
        let features = join.check(
            "linear",
            json!([
                pixels,
                "parameter/radiance_source_context.weight",
                "parameter/radiance_source_context.bias"
            ]),
            json!([batch, cells, width]),
            json!({}),
        )?;
        let count = context + batch * cells;
        let (native, mask) = if batch == 1 {
            extract(
                heads,
                g,
                "physical-source",
                "realistic.source.context",
                first,
                join.cursor,
                &[("media", "media")],
                &[("context", &features)],
                b,
            )?;
            let one = join.check(
                "constant",
                json!([]),
                json!([1]),
                json!({"shape":[1],"values":[1]}),
            )?;
            let observed = join.expand(&one, json!([1, 1, 1, cells]))?;
            (
                join.check(
                    "concat",
                    json!([brief, features]),
                    json!([1, count, width]),
                    json!({"axis":1}),
                )?,
                join.check(
                    "concat",
                    json!([attention, observed]),
                    json!([1, 1, 1, count]),
                    json!({"axis":3}),
                )?,
            )
        } else {
            let valid = join.reshape("reference_valid", json!([slots, 1, 1]))?;
            let gated = join.check(
                "mul",
                json!([features, valid]),
                json!([slots, cells, width]),
                json!({}),
            )?;
            let bank = join.reshape(&gated, json!([1, slots * cells, width]))?;
            let valid = join.reshape("reference_valid", json!([1, slots, 1]))?;
            let observed = join.expand(&valid, json!([1, slots, cells]))?;
            let native = join.check(
                "concat",
                json!([brief, bank]),
                json!([1, count, width]),
                json!({"axis":1}),
            )?;
            let observed = join.reshape(&observed, json!([1, 1, 1, slots * cells]))?;
            (
                native,
                join.check(
                    "concat",
                    json!([attention, observed]),
                    json!([1, 1, 1, count]),
                    json!({"axis":3}),
                )?,
            )
        };
        let path = format!("parameter/{root}.");
        let token = &format!("{path}tokens.weight");
        let logits = nonempty(&g["outputs"], "logits")?;
        if rows
            .get(join.cursor)
            .is_none_or(|row| row["op"] != "embedding" || row["inputs"] != json!(["tokens", token]))
            || rows.last().is_none_or(|row| {
                row["id"] != logits
                    || row["op"] != "linear"
                    || row["inputs"][1] != format!("{path}logits.weight")
                    || row["shape"] != json!([1, capacity, vocab])
            })
        {
            return Err(
                "E_MODEL: E02 prediction does not use its own acquired decoding head".into(),
            );
        }
        extract(
            heads,
            g,
            head,
            "sequence",
            join.cursor,
            rows.len(),
            &[
                ("tokens", "tokens"),
                ("native", &native),
                ("native_mask", &mask),
            ],
            &[("logits", logits)],
            b,
        )?;
        if object(&heads[head], "parameters")?
            .keys()
            .any(|slot| !slot.starts_with(&path))
        {
            return Err("E_MODEL: E02 scene and inverse parameters cannot be substituted".into());
        }
    }
    Ok(())
}

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    let arch = &request["proposal"]["architecture"];
    if request["profile"] != "E02"
        || arch["source"]["imageProfile"]
            .get("spectralCount")
            .is_none()
    {
        return Ok(false);
    }
    bands(&arch["source"]["imageProfile"])?;
    image_genesis::source_bound(request, work, b)
}

pub(super) fn compile(
    target: Acquired<'_>,
    resolver: Acquired<'_>,
    scope_sha256: &str,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    if target.request["profile"] != "E02" || target.registry["profile"] != "E02" {
        return Err("E_PERMISSION: private radiometric target must be E02".into());
    }
    bands(&target.request["proposal"]["architecture"]["source"]["imageProfile"])?;
    image_genesis::compile(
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
}

/// Both operations read signed image resources through the existing native
/// query lease. There is no "model" or feature override input. Empty slots
/// do not run the biased source encoder, and stay masked in decoder attention.
pub(super) fn proposals(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    refs: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let source = &arch["source"];
    let profile = &source["imageProfile"];
    let spec = &source["ownedArchitecture"];
    let width = dimension(&spec["context_width"])?;
    let channels = dimension(&spec["input_channels"])?;
    let nodes = dimension(&profile["construction"]["nodes"])?;
    let text = dimension(&profile["context_capacity"])?;
    let latent = &arch["programs"]["realistic-image-flow"]["inputs"]["state"]["shape"];
    let cells = dimension(&latent[2])? * dimension(&latent[3])?;
    let inverse = dimension(&profile["inverse"]["maximumViews"])?;
    if spec["profile"] != "E02"
        || !matches!(channels, 3 | 4)
        || inverse < 2
        || cells > 1 << 20
        || (text + nodes + cells * inverse) * width > 1 << 20
    {
        return Err("E_MODEL: bounded E02 source context and inverse selection required".into());
    }
    let mut templates = parse(include_bytes!("bootstrap_radiometric_proposals.json"), b)?;
    for (head, views) in [("physical-scene", 1), ("inverse-hypotheses", inverse)] {
        let count = text + nodes + cells * views;
        let mut program = templates[head].take();
        let mut symbols = json!({"owner":namespace,"views":views,"height":profile["extent"][0],
            "width":profile["extent"][1],"channels":channels,"cells":cells,"featureValues":cells*width,
            "contextShape":[1,count,width],"maskShape":[1,1,1,count],"padNodes":nodes,"padValues":nodes*width});
        let mut dependencies = vec![];
        for key in ["context", "physical-source", head] {
            let id = nonempty(refs, key)?;
            if em.records["mechanisms"][id]["type"] != "owned:learned-closure" {
                return Err("E_MODEL: missing E02 reference or decoder mechanism".into());
            }
            symbols[key] = json!(id);
            dependencies.push(json!({"table":"mechanisms","id":id}));
        }
        symbolically_bind(&mut program, &symbols)?;
        let name = format!("propose/{head}");
        let contract = super::finish::contract(
            "e02",
            &name,
            &["instruction", "originals"],
            &[
                "sources",
                "complete",
                "values",
                "decode_policy",
                "bounded_search",
                "calibration",
                "independentAcceptance",
            ],
        );
        em.mechanism(&name, program, "native.program", contract, true, b)?;
        em.exports[&name]["closureRoots"]
            .as_array_mut()
            .ok_or("E_INTERNAL: E02 proposal closure")?
            .extend(dependencies);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn observations() -> (Value, Value, Value) {
        let arch = json!({"source":{"ownedArchitecture":{"profile":"E02"},"imageProfile":{"spectralCount":3,"inverse":{"maximumViews":3}}}});
        // A sky-only scene: no triangle, fitted parameter or invented
        // material is necessary for the structure/extent checks here.
        let scene = json!({"lengthUnit":"m","spectralUnit":"per-nm","materials":[],"triangles":[],"media":[],
            "environmentRadiance":[0.05,0.07,0.09],"pointLights":[]});
        let camera = json!({"lengthUnit":"m","projection":"thin-lens","position":[0,0,1],"target":[0,0,0],"up":[0,1,0],
            "focalLength":0.01,"sensorWidth":0.02,"sensorHeight":0.02,"focusDistance":1,"apertureRadius":0,
            "principalPoint":[0.5,0.5],"radialDistortion":[0,0,0],"tangentialDistortion":[0,0],
            "inverseDistortionTolerance":0.00001,"inverseDistortionIterations":4,"containingMedia":[]});
        let direct =
            json!({"scene":scene,"camera":camera,"evidence":[],"uncertainty":0,"unobserved":[]});
        let inverse = json!({"native":{"scene":scene,"cameras":[camera,camera],"exposures":[1,1.5],"unobserved":[]},
            "parameters":[],"directions":[],"constraints":[]});
        (arch, direct, inverse)
    }

    #[test]
    fn both_grammars_require_the_declared_spectrum_and_fit_view_count() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        let (mut arch, scene, inverse) = observations();
        let direct = serde_json::to_vec(&scene)?;
        let reverse = serde_json::to_vec(&inverse)?;
        validate_label("radiometric-construction", &arch, &direct, 1, &mut b)?;
        validate_label("radiometric-inverse", &arch, &reverse, 2, &mut b)?;
        for (role, answer, count) in [
            ("radiometric-inverse", &reverse, 1usize),
            ("radiometric-inverse", &reverse, 3),
            ("radiometric-inverse", &direct, 2),
            ("radiometric-construction", &reverse, 1),
        ] {
            assert!(validate_label(role, &arch, answer, count, &mut b).is_err());
        }
        let mut bad = scene.clone();
        bad["scene"]["triangles"] =
            json!([{"vertices":[[-1,0,0],[1,0,0],[0,1,0]],"object":0,"material":0}]);
        assert!(validate_label(
            "radiometric-construction",
            &arch,
            &serde_json::to_vec(&bad)?,
            1,
            &mut b
        )
        .is_err());
        arch["source"]["imageProfile"]["spectralCount"] = json!(4);
        assert!(validate_label("radiometric-construction", &arch, &direct, 1, &mut b).is_err());
        assert!(validate_label("radiometric-inverse", &arch, &reverse, 2, &mut b).is_err());
        Ok(())
    }

    #[test]
    fn shared_encoder_cannot_be_substituted_behind_the_inverse_observation_mask() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        let source = json!({"nodes":[
            {"id":edge(0),"op":"pad","inputs":["media"],"shape":[1,3,4,4],"attrs":{"shape":[1,3,4,4],"start":[0,0,0,0]}},
            {"id":edge(1),"op":"conv","inputs":[edge(0),"weight"],"shape":[1,4,2,2],"attrs":{"stride":[2,2]}}],
            "outputs":{"latent":edge(1)}});
        let rows = json!([{}, {},
            {"id":edge(2),"op":"pad","inputs":[edge(1)],"shape":[3,3,4,4],"attrs":{"shape":[3,3,4,4],"start":[0,0,0,0]}},
            {"id":edge(3),"op":"conv","inputs":[edge(2),"weight"],"shape":[3,4,2,2],"attrs":{"stride":[2,2]}}]);
        let run = |x: &Value, b: &mut Budget<'_>| {
            codec_batch(
                &mut Join {
                    rows: x.as_array().unwrap(),
                    cursor: 2,
                },
                &source,
                &edge(1),
                3,
                b,
            )
        };
        assert_eq!(run(&rows, &mut b)?, edge(3));
        for (path, bad) in [
            ("/2/inputs/0", json!("reference_images")),
            ("/2/attrs/start/2", json!(1)),
            ("/3/inputs/1", json!("other")),
            ("/3/attrs/stride/0", json!(1)),
        ] {
            let mut changed = rows.clone();
            *changed.pointer_mut(path).unwrap() = bad;
            assert!(run(&changed, &mut b).is_err());
        }
        Ok(())
    }
}
