//! E04 supervision at the V2 signed page boundary, before fitting and again
//! on read-only replay. A signed label alone cannot turn spatial differences
//! into motion. This checks derived signals, not authorization or aesthetics.
use super::{check_fields, exact, json, operative, parse, Budget, Result, Value};

fn selected(request: &Value) -> bool {
    request["profile"] == "E04"
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

fn values<'a>(field: &'a Value, extent: &[usize]) -> Result<&'a [Value]> {
    let count = extent.iter().try_fold(1usize, |n, &axis| {
        n.checked_mul(axis)
            .filter(|&size| size > 0 && size <= (1 << 20) / 4)
            .ok_or("E_LIMIT: E04 supervised extent")
    })?;
    if field["dtype"] != "f32le" || field["shape"] != json!(extent) {
        return Err("E_EVIDENCE: animation supervision grid differs from source".into());
    }
    Ok(field["values"]
        .as_array()
        .filter(|v| v.len() == count)
        .ok_or("E_EVIDENCE: incomplete E04 observation")?)
}

fn number(v: &Value) -> Result<f32> {
    Ok(v.as_f64()
        .filter(|n| n.is_finite() && n.abs() <= f32::MAX as f64)
        .ok_or("E_TYPE: expected finite E04 observation")? as f32)
}

fn shape<const N: usize>(field: &Value) -> Result<[usize; N]> {
    let axes = field["shape"]
        .as_array()
        .filter(|s| s.len() == N)
        .ok_or("E_EVIDENCE: animation observation rank")?;
    let mut shape = [0; N];
    for (axis, out) in axes.iter().zip(&mut shape) {
        *out = usize::try_from(axis.as_u64().ok_or("E_TYPE: E04 observation shape")?)?;
    }
    Ok(shape)
}

const ADJACENT: &str = "asterion.ncthw-adjacent-differences/1";
const AXES: [(usize, &str); 3] = [(2, "frame_delta"), (3, "row_delta"), (4, "column_delta")];

fn adjacent(
    source: &[Value],
    grid: [usize; 5],
    axis: usize,
    b: &mut Budget<'_>,
    mut visit: impl FnMut(usize, f32) -> Result<()>,
) -> Result<()> {
    let stride: usize = grid[axis + 1..].iter().product();
    let plane = stride * (grid[axis] - 1);
    let count = source.len() / grid[axis] * (grid[axis] - 1);
    b.charge(6 * count as u64 + 1, 0)?;
    for i in 0..count {
        if i % 1024 == 0 {
            b.check()?;
        }
        // Skip the last sample of this axis in each outer slab. Comparing
        // flat adjacent scalars would cross channels or row boundaries.
        let k = i + i / plane * stride;
        let delta = number(&source[k + stride])? - number(&source[k])?;
        if !delta.is_finite() {
            return Err("E_TYPE: non-finite E04 clip difference".into());
        }
        visit(i, delta)?;
    }
    Ok(())
}

// The raw-only mode is a signed source choice, not authorization inferred
// from missing data. Enrollment binds the original media field unchanged.
// Only this private training window contains the three derived targets.
pub(super) fn derive(
    request: &Value,
    role: &str,
    sample: &mut Value,
    maximum: u64,
    b: &mut Budget<'_>,
) -> Result<()> {
    if !selected(request)
        || role != "temporal-codec"
        || request["proposal"]["architecture"]["source"]["animationProfile"]["adjacentDifferences"]
            != ADJACENT
    {
        return Ok(());
    }
    let fields = &mut sample["fields"];
    if fields
        .as_object()
        .is_none_or(|m| m.len() != 1 || !m.contains_key("media"))
    {
        // Never overwrite, ignore or silently repair supplied supervision.
        return exact(
            fields,
            &["media", "frame_delta", "row_delta", "column_delta"],
        );
    }
    let media = &fields["media"];
    let grid = shape::<5>(media)?;
    let source = values(media, &grid)?;
    if grid[2..].iter().any(|&axis| axis < 2) {
        return Err("E_EVIDENCE: adjacent targets require an actual temporal image grid".into());
    }
    let derived: usize = AXES
        .iter()
        .map(|(axis, _)| source.len() / grid[*axis] * (grid[*axis] - 1))
        .sum();
    if (source.len() + derived) as u64 * 4 > maximum {
        return Err("E_LIMIT: E04 decoded targets exceed signed sample bytes".into());
    }
    // Reserve scalar arrays and the new map, key and shape storage before
    // building any targets. All three live until this sample batch drops.
    let bytes = derived as u64 * std::mem::size_of::<Value>() as u64 + 16_384;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: E04 motion supervision")?;
    let mut targets = Vec::with_capacity(3);
    for (axis, key) in AXES {
        let mut size = grid;
        size[axis] -= 1;
        let mut raw = Vec::new();
        raw.try_reserve_exact(size.iter().product())?;
        adjacent(source, grid, axis, b, |_, delta| {
            raw.push(json!(delta as f64));
            Ok(())
        })?;
        let mut field = json!({"dtype":"f32le", "shape":size});
        field["values"] = Value::Array(raw);
        targets.push((key, field));
    }
    for (key, field) in targets {
        fields[key] = field;
    }
    Ok(())
}

fn clip(fields: &Value, b: &mut Budget<'_>) -> Result<()> {
    let media = &fields["media"];
    let grid = shape::<5>(media)?;
    let source = values(media, &grid)?;
    for (axis, name) in AXES {
        let mut size = grid;
        // values() already checked every dimension and the full product.
        size[axis] -= 1;
        let delta = values(&fields[name], &size)?;
        adjacent(source, grid, axis, b, |i, value| {
            if number(&delta[i])? != value {
                return Err("E_EVIDENCE: E04 delta differs from the signed clip".into());
            }
            Ok(())
        })?;
    }
    Ok(())
}

fn edit(fields: &Value, b: &mut Budget<'_>) -> Result<()> {
    let [batch, _, h, w] = shape::<4>(&fields["image"])?;
    let mask = [batch, 1, h, w];
    let actual = values(&fields["editable"], &mask)?;
    let valid = values(&fields["editable_valid"], &mask)?;
    b.charge(4 * actual.len() as u64 + 1, 0)?;
    let mut seen = false;
    for (i, (value, support)) in actual.iter().zip(valid).enumerate() {
        if i % 1024 == 0 {
            b.check()?;
        }
        let support = number(support)?;
        if !(0.0..=1.0).contains(&number(value)?) || !(0.0..=1.0).contains(&support) {
            return Err("E_EVIDENCE: E04 edit supervision outside its measured domain".into());
        }
        seen |= support > 0.0;
    }
    if !seen {
        return Err("E_EVIDENCE: missing measured E04 edit support".into());
    }
    Ok(())
}

pub(super) fn check(request: &Value, role: &str, sample: &Value, b: &mut Budget<'_>) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    match role {
        "temporal-codec" => clip(&sample["fields"], b),
        "edit-localization" => edit(&sample["fields"], b),
        _ => Ok(()),
    }
}

pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    let stage = operative::field(row, "stage")?;
    let index = stage
        .strip_prefix("stage-")
        .ok_or("E_MODEL: E04 sample stage")?
        .parse::<usize>()?;
    let plan = &request["proposal"]["acquisition"];
    let role = operative::field(&plan["stages"][index], "corpus")?;
    if !matches!(role, "temporal-codec" | "edit-localization") {
        return Ok(());
    }
    let memory = b.limits.memory_bytes.saturating_sub(raw.len() as u64);
    b.with_memory_cap(memory, |b| {
        let mut sample = parse(raw, b)?;
        exact(&sample, &["stage", "evidence", "fields"])?;
        if sample["stage"] != stage || sample["evidence"] != row["evidence"] {
            return Err("E_INTEGRITY: E04 observation differs from its signed selection".into());
        }
        let maximum = plan["maximum_sample_bytes"]
            .as_u64()
            .ok_or("E_LIMIT: E04 sample bytes")?;
        derive(request, role, &mut sample, maximum, b)?;
        check_fields(&sample, maximum, b)?;
        check(request, role, &sample, b)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn exact_order_on_all_three_axes_and_unequal_slab_boundaries() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &cancel);
        let mut fields = json!({
            "media":{"dtype":"f32le","shape":[1,2,2,2,2],
                     "values":[0,1,3,7,10,12,15,20, 1,0,3,-1,2,9,7,1]},
            "frame_delta":{"dtype":"f32le","shape":[1,2,1,2,2],"values":[10,11,12,13, 1,9,4,2]},
            "row_delta":{"dtype":"f32le","shape":[1,2,2,1,2],"values":[3,6,5,8, 2,-1,5,-8]},
            "column_delta":{"dtype":"f32le","shape":[1,2,2,2,1],"values":[1,4,2,5, -1,-4,7,-6]}
        });
        clip(&fields, &mut b)?;
        for k in ["frame_delta", "row_delta", "column_delta"] {
            let mut swapped = fields.clone();
            swapped[k]["values"][7] = json!(0);
            assert!(clip(&swapped, &mut b).is_err());
        }
        fields["media"]["shape"] = json!([1, 2, 1, 2, 4]);
        assert!(clip(&fields, &mut b).is_err());
        Ok(())
    }

    #[test]
    fn raw_motion_derivation_is_bounded_explicit_and_never_repairs_supplied_labels() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &cancel);
        let mut req = json!({"profile":"E04","proposal":{"architecture":{"source":{
            "purpose":"initial-owned-acquisition","animationProfile":{}}}}});
        let raw = json!({"fields":{"media":{"dtype":"f32le","shape":[1,1,2,2,2],
                     "values":[0,1,3,7,10,12,15,20]}}});
        let mut sample = raw.clone();
        derive(&req, "temporal-codec", &mut sample, 80, &mut b)?;
        assert_eq!(sample, raw);
        req["proposal"]["architecture"]["source"]["animationProfile"]["adjacentDifferences"] =
            json!(ADJACENT);
        assert!(derive(&req, "temporal-codec", &mut sample, 79, &mut b).is_err());
        assert_eq!(sample, raw);
        let live = b.limits.memory_bytes;
        assert!(b
            .with_memory_cap(256, |b| derive(&req, "temporal-codec", &mut sample, 80, b))
            .is_err());
        assert_eq!(sample, raw);
        derive(&req, "temporal-codec", &mut sample, 80, &mut b)?;
        assert!(b.limits.memory_bytes < live);
        assert_eq!(sample["fields"]["media"], raw["fields"]["media"]);
        assert_eq!(
            sample["fields"]["frame_delta"]["values"],
            json!([10.0, 11.0, 12.0, 13.0])
        );
        check(&req, "temporal-codec", &sample, &mut b)?;
        sample["fields"]["frame_delta"]["values"][0] = json!(-10.0);
        derive(&req, "temporal-codec", &mut sample, 80, &mut b)?;
        assert!(check(&req, "temporal-codec", &sample, &mut b).is_err());
        sample["fields"]
            .as_object_mut()
            .unwrap()
            .remove("row_delta");
        assert!(derive(&req, "temporal-codec", &mut sample, 80, &mut b).is_err());
        Ok(())
    }

    #[test]
    fn edit_mask_requires_independent_support_not_the_target_class() -> Result<()> {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &cancel);
        let mut f = json!({"image":{"shape":[1,4,1,2]},
           "editable":{"dtype":"f32le","shape":[1,1,1,2],"values":[0.0,0.0]},
           "editable_valid":{"dtype":"f32le","shape":[1,1,1,2],"values":[1.0,0.0]}});
        edit(&f, &mut b)?;
        f["editable_valid"]["values"][0] = json!(0.0);
        assert!(edit(&f, &mut b).is_err());
        f["editable_valid"]["values"][0] = json!(1.1);
        assert!(edit(&f, &mut b).is_err());
        Ok(())
    }
}
