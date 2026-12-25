//! Bounded projection shared by signed visual acquisition windows. Callers
//! validate scope, evidence selection and role before providing a codec and
//! original digest. No path, URL, provider or private application state.
use super::{json, Budget, Result, Value};
use crate::owned_inference::Budget as Numeric;
use sha2::{Digest, Sha256};

fn extent(v: &Value) -> Result<u32> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_LIMIT: visual extent")? as u32)
}

pub(super) fn project(
    request: &Value,
    encoded: &str,
    sha: &str,
    codec: &str,
    profile: &Value,
    b: &mut Budget<'_>,
) -> Result<Value> {
    let source = &request["proposal"]["architecture"]["source"];
    let max_encoded=if request["profile"]=="E08"&&source["recognitionProfile"]["id"]=="visual-regions-64-v2"{
        (4<<20)-(256<<10)+1
    }else{1<<20};
    if !matches!(codec, "png" | "jpeg" | "webp")
        || encoded.is_empty()
        || encoded.len() >= max_encoded
        || encoded.len() % 2 != 0
    {
        return Err("E_EVIDENCE: missing compressed visual original".into());
    }
    let byte_count = encoded.len() / 2;
    let dims = profile["extent"]
        .as_array()
        .filter(|s| s.len() == 2)
        .ok_or("E_MODEL: visual height and width")?;
    let (h, w) = (extent(&dims[0])?, extent(&dims[1])?);
    let channels = extent(&source["ownedArchitecture"]["input_channels"])?;
    if !matches!(channels, 3 | 4) {
        return Err("E_MODEL: visual RGB or RGBA input required".into());
    }
    let count = u64::from(h) * u64::from(w) * u64::from(channels);
    let grant = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
    if 4 * count > u64::from(grant) {
        return Err("E_LIMIT: visual image exceeds input tensor budget".into());
    }
    let available = b
        .limits
        .memory_bytes
        .checked_sub(byte_count as u64 + 64 * count + 16384)
        .ok_or("E_RESOURCE_EXHAUSTED: visual original and output")?;
    b.charge(encoded.len() as u64 * 4 + count * 3 + 1, 0)?;
    let mut raw = Vec::new();
    raw.try_reserve_exact(byte_count)?;
    for (i, pair) in encoded.as_bytes().chunks_exact(2).enumerate() {
        if i % 4096 == 0 {
            b.check()?;
        }
        if !pair
            .iter()
            .all(|v| v.is_ascii_digit() || matches!(v, b'a'..=b'f'))
        {
            return Err("E_TYPE: expected literal image bytes".into());
        }
        raw.push(u8::from_str_radix(std::str::from_utf8(pair)?, 16)?);
    }
    if format!("{:x}", Sha256::digest(&raw)) != sha {
        return Err("E_INTEGRITY: different compressed visual original".into());
    }
    let mut numeric = Numeric::new(available, b.limits.work.saturating_sub(b.work));
    let decoded = crate::owned_video::image_color::condition_slice(
        &raw,
        codec,
        1 << 24,
        None,
        [w, h],
        &mut numeric,
        b.cancellation(),
    );
    b.record_observed(numeric.work, 0, false)?;
    let (image, _, _, digest, _, _) = decoded?;
    if digest != sha || image.dimensions() != (w, h) {
        return Err("E_INTEGRITY: visual projection or image source changed".into());
    }
    let mut values = Vec::new();
    values.try_reserve_exact(count as usize)?;
    for channel in 0..channels as usize {
        for (i, pixel) in image.pixels().enumerate() {
            if i % 1024 == 0 {
                b.check()?;
            }
            values.push(json!(f32::from(pixel[channel]) / 127.5 - 1.0));
        }
    }
    let mut tensor = json!({"shape":[1,channels,h,w],"dtype":"f32le"});
    tensor["values"] = Value::Array(values);
    Ok(tensor)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn exact_private_rgb_and_rgba_projection() -> Result<()> {
        // Original RGBA8 grid: red, green / blue, black.
        let png = "89504e470d0a1a0a0000000d494844520000000200000002080600000072b60d240000001249444154789c63f8cfc0f01f0c813498000040d106fae66bebf80000000049454e44ae426082";
        let hash = "63718cc5562621f9e1009b0bd21bde617e73d7d02e6a080058c085572c167273";
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        let grid = json!({"extent":[2,2]});
        for channels in [3usize, 4] {
            let req = json!({"proposal":{"architecture":{"source":{"ownedArchitecture":{"input_channels":channels}}},
                             "acquisition":{"maximum_sample_bytes":64}}});
            let pixel = project(&req, png, hash, "png", &grid, &mut b)?;
            assert_eq!(pixel["shape"], json!([1, channels, 2, 2]));
            let values = pixel["values"].as_array().unwrap();
            assert_eq!(values.len(), 4 * channels);
            for (i, code) in values.iter().enumerate() {
                let on = i >= 12 || i / 4 == i % 4;
                assert_eq!(code.as_f64(), Some(if on { 1.0 } else { -1.0 }));
            }
            assert!(project(&req, png, &"1".repeat(64), "png", &grid, &mut b).is_err());
            assert!(project(&req, png, hash, "gif", &grid, &mut b).is_err());
            let mut denied = req.clone();
            denied["proposal"]["acquisition"]["maximum_sample_bytes"] = json!(47);
            assert!(project(&denied, png, hash, "png", &grid, &mut b).is_err());
        }
        Ok(())
    }
}
