//! Generic bounded projective measurement. The authored Theme, not this
//! kernel, chooses geometry, roles, camera search and artistic obligations.
use crate::{operative::Budget, Result};
use serde_json::{json, Value};

fn vector<const N: usize>(value: &Value) -> Result<[f64; N]> {
    let source = value.as_array().filter(|v| v.len() == N)
        .ok_or("E_SHAPE: projected footprint vector")?;
    let mut result = [0.; N];
    for (out, x) in result.iter_mut().zip(source) {
        *out = x.as_f64().filter(|v| v.is_finite()).ok_or("E_TYPE: finite footprint coordinate")?;
    }
    Ok(result)
}

pub(super) fn measure(camera: &Value, vertices: &Value, sign: f64, near: f64,
    budget: &mut Budget<'_>) -> Result<Value> {
    if !matches!(sign, -1. | 1.) || !near.is_finite() || near <= 0. {
        return Err("E_RANGE: signed camera near plane".into());
    }
    let camera = camera.as_array().filter(|v| v.len() == 3).ok_or("E_SHAPE: projective camera")?;
    let camera = [vector::<4>(&camera[0])?, vector::<4>(&camera[1])?, vector::<4>(&camera[2])?];
    let vertices = vertices.as_array().filter(|v| v.len() >= 3)
        .ok_or("E_SHAPE: projected footprint needs support geometry")?;
    let mut low = [f64::INFINITY; 2];
    let mut high = [f64::NEG_INFINITY; 2];
    let mut depth = 0.0_f64;
    for block in vertices.chunks(256) {
        budget.charge(u64::try_from(block.len())? * 96, 0)?;
        for vertex in block {
            let [x, y, z] = vector::<3>(vertex)?;
            let project = |r: [f64; 4]| r[3] + ((r[0] * x + r[1] * y) + r[2] * z);
            let d = sign * project(camera[2]);
            // Near-plane violations must drive the solve even when it starts
            // behind the camera. Clamped projection is never evidence that
            // such vertices are visible.
            let divisor = sign * d.max(near);
            let point = [project(camera[0]) / divisor, project(camera[1]) / divisor];
            let failed_depth = (near - d).max(0.) / near;
            if !d.is_finite() || !failed_depth.is_finite() || point.iter().any(|v| !v.is_finite()) {
                return Err("E_RANGE: nonfinite projection".into());
            }
            depth = depth.max(failed_depth);
            for j in 0..2 {
                low[j] = low[j].min(point[j]);
                high[j] = high[j].max(point[j]);
            }
        }
    }
    let width = high[0] - low[0];
    let height = high[1] - low[1];
    let area = width * height;
    if [width, height, area].iter().any(|v| !v.is_finite()) {
        return Err("E_RANGE: nonfinite footprint".into());
    }
    Ok(json!({"bounds":[low[0],high[0],low[1],high[1]],"width":width,"height":height,
        "area":area,"depth":depth}))
}
