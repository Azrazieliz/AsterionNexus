//! E01/E02: derive rectified-flow supervision from the *current* learned
//! codec. A one-step checkpoint is required: stage zero learns from a real
//! projected raster before the encoder is ever queried. The next signed
//! step detaches its output; neither latent nor velocity is a page input.
use super::{check_fields, json, operative, selected, Budget, Result, Value, ORIGINALS};
use crate::{
    native_kernels::tensor_for,
    native_program::value_bytes,
    owned_graph::Checked,
    owned_inference::{self, Budget as Numeric, ParameterSource, Tensor},
    owned_training::{self, CheckpointStorage, SampleBatch},
};
use std::{
    collections::BTreeMap,
    sync::{atomic::AtomicBool, Arc},
};

const FLOW: &str = "asterion.initial-owned-codec-flow/1";

pub(in super::super) fn selected_flow(request: &Value, role: &str) -> Result<bool> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["imageProfile"];
    if profile.get("flowProjection").is_none() {
        return Ok(false);
    }
    let schedule = &request["proposal"]["acquisition"];
    let first = &schedule["stages"][0];
    if profile["flowProjection"] != FLOW
        || profile["originalProjection"] != ORIGINALS
        || schedule["checkpoint_every"] != 1
        || first["entry"] != "codec"
        || first["corpus"] != "codec"
        || first["weight"] != 1
    {
        return Err("E_PERMISSION: projected one-step visual codec curriculum required".into());
    }
    match (request["profile"].as_str(), role) {
        (Some("E01"), "image-flow")
        | (Some("E02"), "realistic-image-flow")
        | (Some("E01" | "E02"), "native-conditioning") => Ok(true),
        (_, "image-flow" | "realistic-image-flow" | "native-conditioning") => {
            Err("E_MODEL: wrong live visual flow role".into())
        }
        _ => Ok(false),
    }
}

struct Acquired<'a> {
    saved: &'a Value,
    store: &'a dyn CheckpointStorage,
}

impl ParameterSource for Acquired<'_> {
    fn load(
        &self,
        name: &str,
        descriptor: &Value,
        b: &mut Numeric,
        c: &AtomicBool,
    ) -> Result<Tensor> {
        let row = &self.saved["parameters"][name];
        let tensor = &row["tensor"];
        if !name.starts_with("parameter/codec.encoder.")
            || descriptor["acquisitionKey"] != name
            || descriptor["dtype"] != "f32le"
            || tensor["dtype"] != "f32le"
            || tensor["shape"] != descriptor["shape"]
            || row["step"]
                .as_u64()
                .is_none_or(|n| n == 0 || n > self.saved["step"].as_u64().unwrap_or(0))
            || tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty)
        {
            return Err("E_INTEGRITY: no acquired visual encoder slot at this signed step".into());
        }
        self.store.load_f32(tensor, b, c)
    }
}

// Stop at the actual first shared decoder edge; do not infer a latent
// shape from pixels, perform a second optimization or build another model.
fn encoder(graph: &Value, shape: &Value) -> Result<Value> {
    let rows = graph["nodes"].as_array().ok_or("E_MODEL: codec nodes")?;
    let split = rows
        .iter()
        .position(|row| {
            row["op"] == "conv" && row["inputs"][1] == "parameter/codec.decoder.0.weight"
        })
        .filter(|&n| n > 0)
        .ok_or("E_MODEL: visual decoder boundary")?;
    let latent = &rows[split]["inputs"][0];
    if !latent.is_string()
        || &rows[split - 1]["id"] != latent
        || &rows[split - 1]["shape"] != shape
        || rows[0]["inputs"][0] != "media"
        || graph["inputs"].as_object().is_none_or(|m| m.len() != 1)
    {
        return Err("E_MODEL: acquired visual codec is not the selected flow encoder".into());
    }
    let mut prefix = graph.clone();
    prefix["nodes"]
        .as_array_mut()
        .ok_or("E_MODEL: codec nodes")?
        .truncate(split);
    prefix["outputs"] = json!({"latent":latent});
    prefix["parameters"]
        .as_object_mut()
        .ok_or("E_MODEL: codec parameters")?
        .retain(|key, _| key.starts_with("parameter/codec.encoder."));
    Ok(prefix)
}

fn coordinates(
    mut target: Tensor,
    seed: &Value,
    b: &mut Numeric,
    c: &AtomicBool,
) -> Result<(Tensor, f32, Tensor)> {
    let mut noise = owned_training::initialize(
        "visual.flow.noise",
        &json!({"shape":target.shape,"initializer":{"kind":"normal","mean":0,"standard_deviation":1}}),
        seed,
        b,
        c,
    )?;
    let t = owned_training::initialize(
        "visual.flow.time",
        &json!({"shape":[1],"initializer":{"kind":"uniform","low":0,"high":1}}),
        seed,
        b,
        c,
    )?
    .values[0];
    b.charge(target.values.len() as u64 * 8 + 1, c)?;
    for (i, (y, z)) in target.values.iter_mut().zip(&mut noise.values).enumerate() {
        if i % 1024 == 0 {
            b.charge(1, c)?;
        }
        let state = (1.0 - t) * *z + t * *y;
        let velocity = *y - *z;
        if !state.is_finite() || !velocity.is_finite() {
            return Err("E_NUMERIC: non-finite visual supervision".into());
        }
        *y = state;
        *z = velocity;
    }
    Ok((target, t, noise))
}

pub(in super::super) fn derive(
    request: &Value,
    checked: &Checked,
    saved: &Value,
    store: &dyn CheckpointStorage,
    samples: &mut SampleBatch,
    b: &mut Budget<'_>,
) -> Result<()> {
    if !selected(request)
        || request["proposal"]["architecture"]["source"]["imageProfile"]
            .get("flowProjection")
            .is_none()
    {
        return Ok(());
    }
    if samples.rows.len() != 1 {
        return Err("E_PERMISSION: one freshly detached visual sample per checkpoint".into());
    }
    let ((stage, ordinal), page) = samples
        .rows
        .iter_mut()
        .next()
        .ok_or("E_EVIDENCE: visual row")?;
    let row = Arc::get_mut(page).ok_or("E_INVARIANT: aliased visual sample")?;
    let role = operative::field(row, "corpus")?.to_owned();
    if !selected_flow(request, &role)? {
        return Ok(());
    }
    if saved["cursors"]["stage-0"].as_u64().unwrap_or(0) == 0
        || saved["step"].as_u64().unwrap_or(0) == 0
    {
        return Err("E_INCOMPLETE: signed learned codec step required before visual flow".into());
    }
    let codec = checked
        .graphs
        .get("codec")
        .ok_or("E_MODEL: selected visual codec")?;
    let graph = checked
        .graphs
        .get(&role)
        .ok_or("E_MODEL: selected visual flow")?;
    let shape = &graph["inputs"]["state"]["shape"];
    let n = owned_inference::extent(&owned_inference::integers(shape)?)? as u64;
    let maximum = request["proposal"]["acquisition"]["maximum_sample_bytes"]
        .as_u64()
        .filter(|v| *v <= 1 << 20 && n > 0 && n <= v.saturating_sub(4) / 8)
        .ok_or("E_LIMIT: visual flow coordinates")?;
    let scratch = value_bytes(codec, b.limits.memory_bytes, 0)? + maximum + 65536;
    let held = 8192 + n * 2 * (std::mem::size_of::<Value>() as u64 + 16);
    let numeric = b
        .limits
        .memory_bytes
        .checked_sub(scratch + held)
        .ok_or("E_RESOURCE_EXHAUSTED: visual codec and detached coordinates")?;
    let program = encoder(codec, shape)?;
    let input = tensor_for(&row["fields"]["media"], &program["inputs"]["media"])?;
    let c = b.cancellation();
    let mut budget = Numeric::new(numeric, b.limits.work.saturating_sub(b.work));
    let source = Acquired { saved, store };
    let mut result = owned_inference::execute(
        &program,
        &BTreeMap::from([("media".to_string(), input)]),
        &source,
        &mut budget,
        c,
    )?;
    let target = result
        .remove("latent")
        .ok_or("E_MODEL: missing acquired visual target")?;
    if target.values.len() as u64 != n || json!(target.shape) != *shape {
        return Err("E_MODEL: detached codec does not fit the selected latent".into());
    }
    let seed = json!({"domain":FLOW,"request":saved["sourceRevision"],"step":saved["step"],
        "stage":stage,"ordinal":ordinal,"seed":checked.recipe["seed"]});
    let (state, time, velocity) = coordinates(target, &seed, &mut budget, c)?;
    b.record_observed(budget.work, 0, false)?;
    b.limits.memory_bytes -= held;
    let fields = row["fields"]
        .as_object_mut()
        .ok_or("E_EVIDENCE: missing visual fields")?;
    if role != "native-conditioning" {
        fields.remove("media");
    }
    for (name, t) in [("state", state), ("target_velocity", velocity)] {
        fields.insert(
            name.into(),
            json!({"shape":t.shape,"dtype":"f32le","values":t.values}),
        );
    }
    fields.insert(
        "time".into(),
        json!({"shape":[1],"dtype":"f32le","values":[time]}),
    );
    check_fields(row, maximum, b)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn frozen_codec_coordinates_reconstruct_target_and_follow_signed_step() -> Result<()> {
        let c = AtomicBool::new(false);
        let compute = |step| {
            let y = Tensor::new(vec![1, 1, 2, 2], vec![0.125, -0.5, 0.0, 1.5])?;
            let mut b = Numeric::new(1 << 20, 1 << 20);
            coordinates(y, &json!({"step":step}), &mut b, &c)
        };
        let (x, t, v) = compute(1)?;
        assert!(t > 0. && t < 1.);
        assert_eq!(x.values, compute(1)?.0.values);
        assert_ne!(x.values, compute(2)?.0.values);
        for (i, y) in [0.125, -0.5, 0.0, 1.5].into_iter().enumerate() {
            assert!((x.values[i] + (1. - t) * v.values[i] - y).abs() < 2e-6);
        }
        Ok(())
    }

    #[test]
    fn never_use_an_unlearned_or_stale_slice_encoder() -> Result<()> {
        let mut req = json!({"profile":"E01","proposal":{
            "architecture":{"source":{"imageProfile":{"flowProjection":FLOW,"originalProjection":ORIGINALS}}},
            "acquisition":{"checkpoint_every":1,"stages":[{"entry":"codec","corpus":"codec","weight":1}]}}});
        assert!(selected_flow(&req, "image-flow")?);
        assert!(selected_flow(&req, "realistic-image-flow").is_err());
        req["proposal"]["acquisition"]["checkpoint_every"] = json!(4);
        assert!(selected_flow(&req, "image-flow").is_err());
        req["proposal"]["acquisition"]["checkpoint_every"] = json!(1);
        req["proposal"]["acquisition"]["stages"][0]["entry"] = json!("another");
        assert!(selected_flow(&req, "image-flow").is_err());
        Ok(())
    }
}
