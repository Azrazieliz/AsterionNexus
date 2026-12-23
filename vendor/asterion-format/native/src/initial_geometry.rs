//! E03 fitting inputs. Rebuild view tensors from authenticated originals on
//! each acquisition window and inspection. Only construction partitions are
//! visible here. Neither a view mask nor precomputed depth is host-supplied.
use super::{check_fields, exact, json, operative, original, parse, Budget, Result, Value};
use crate::owned_inference::Budget as Numeric;
use sha2::{Digest, Sha256};

fn selected(request: &Value) -> bool {
    request["profile"] == "E03"
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

fn extent(v: &Value) -> Result<usize> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_LIMIT: E03 bounded extent")? as usize)
}

fn depth(profile: &Value, records: &[Value], pins: &[Value], b: &mut Budget<'_>) -> Result<Value> {
    let policy = &profile["solid_reconstruction"];
    if policy["requireExplicitDepthPartition"] != true
        || extent(&policy["maximumLabelBytes"])? > 65536
    {
        return Err("E_EVIDENCE: explicit depth view assignments required".into());
    }
    let mut sources = Vec::with_capacity(records.len());
    for (record, pin) in records.iter().zip(pins) {
        let wire = record
            .as_str()
            .filter(|s| !s.is_empty() && s.len() < 1 << 20)
            .ok_or("E_EVIDENCE: expected literal original depth document")?
            .as_bytes();
        b.charge(wire.len() as u64 + 1, 0)?;
        if pin.as_str() != Some(format!("{:x}", Sha256::digest(wire)).as_str()) {
            return Err("E_INTEGRITY: E03 depth original differs from its signed selection".into());
        }
        let doc = parse(wire, b)?;
        if doc["independentPartition"]["role"] != "fit" {
            return Err(
                "E_EVIDENCE: no held-out or unassigned depth in an acquisition window".into(),
            );
        }
        let mut row = json!({"sha256":pin});
        row["value"] = doc;
        sources.push(row);
    }
    // Same calibrated first-hit binning, confidence, sigma, coverage,
    // free-space constraints and source-lineage checks as E03 production.
    let mut numeric = Numeric::new(b.limits.memory_bytes, b.limits.work.saturating_sub(b.work));
    let observed = crate::owned_poisson::conditioning(
        &Value::Array(sources),
        &profile["depth_conditioning"],
        policy,
        &mut numeric,
        b.cancellation(),
    );
    b.record_observed(numeric.work, 0, false)?;
    let mut result = observed?;
    if result["heldoutNumericConditioning"] != false
        || result["explicitOriginalDepthPartitions"] != true
    {
        return Err("E_EVIDENCE: incomplete E03 fitting partition".into());
    }
    Ok(result["views"].take())
}

fn derive(
    request: &Value,
    role: &str,
    sample: &Value,
    b: &mut Budget<'_>,
) -> Result<(Value, Option<Value>)> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["geometryProfile"];
    if profile["observations"] != "asterion.e03-private-originals/1" {
        return Err("E_EVIDENCE: explicit E03 private observation selection required".into());
    }
    let maximum = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
    let texture = role == "surface-codec";
    let solid = role == "solid-depth-construction";
    let (n, channels, height, width) = if solid {
        let grid = &profile["depth_conditioning"]["extent"];
        (
            extent(&profile["solid_reconstruction"]["maximumSources"])?,
            6,
            extent(&grid[0])?,
            extent(&grid[1])?,
        )
    } else if texture {
        let t = &profile["texture"];
        (1, 4, extent(&t["height"])?, extent(&t["width"])?)
    } else {
        let grid = &profile["references"]["extent"];
        (
            extent(&profile["references"]["maximum_views"])?,
            extent(&source["ownedArchitecture"]["input_channels"])?,
            extent(&grid[0])?,
            extent(&grid[1])?,
        )
    };
    let count = [n, channels, height, width]
        .into_iter()
        .try_fold(1usize, |a, v| {
            a.checked_mul(v)
                .filter(|k| *k <= maximum / 4)
                .ok_or("E_LIMIT: E03 camera tensor")
        })?;
    let records = sample["geometryOriginals"]
        .as_array()
        .filter(|r| !r.is_empty() && r.len() <= n)
        .ok_or("E_EVIDENCE: missing or excess geometry observations")?;
    let pins = sample["evidence"]
        .as_array()
        .filter(|p| p.len() >= records.len() && p.len() <= 16)
        .ok_or("E_EVIDENCE: geometry observation not selected")?;
    let reserve = (count + n) as u64 * 64 + 32768;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(reserve)
        .ok_or("E_RESOURCE_EXHAUSTED: E03 camera fields")?;
    b.charge((count + n) as u64 * 3, 0)?;
    let mut values = Vec::new();
    values.try_reserve_exact(count)?;
    if solid {
        let mut projected = depth(profile, records, pins, b)?;
        let views = projected
            .as_array_mut()
            .filter(|v| v.len() == n)
            .ok_or("E_MODEL: depth view count")?;
        for view in &mut views[..records.len()] {
            if view["active"] != true || view["pixels"]["shape"] != json!([1, 6, height, width]) {
                return Err(
                    "E_EVIDENCE: each selected fitting view needs actual visible depth".into(),
                );
            }
            values.append(
                view["pixels"]["values"]
                    .as_array_mut()
                    .ok_or("E_MODEL: depth view pixels")?,
            );
        }
    } else {
        // Surface texture codecs remain RGBA even if the learned reference
        // encoder consumes RGB. Use only these two exact projection bounds.
        let bounds = json!({"proposal":{"architecture":{"source":{"ownedArchitecture":{
            "input_channels":channels}}},"acquisition":{"maximum_sample_bytes":maximum}}});
        let grid = json!({"extent":[height,width]});
        for (record, pin) in records.iter().zip(pins) {
            exact(record, &["bytes", "codec"])?;
            let mut field = original::project(
                &bounds,
                operative::field(record, "bytes")?,
                pin.as_str().ok_or("E_TYPE: geometry digest")?,
                operative::field(record, "codec")?,
                &grid,
                b,
            )?;
            if texture {
                return Ok((field, None));
            }
            values.append(
                field["values"]
                    .as_array_mut()
                    .ok_or("E_MODEL: reference view pixels")?,
            );
        }
    }
    if values.len() != count / n * records.len() {
        return Err("E_MODEL: incomplete geometry observation".into());
    }
    values.resize(count, json!(0));
    let mut mask = vec![json!(0); n];
    mask[..records.len()].fill(json!(1));
    let mut tensor = json!({"dtype":"f32le","shape":[1,n,channels,height,width]});
    tensor["values"] = Value::Array(values);
    let mut support = json!({"dtype":"f32le","shape":[1,n]});
    support["values"] = Value::Array(mask);
    Ok((tensor, Some(support)))
}

fn raster(role: &str) -> bool {
    matches!(
        role,
        "surface-codec"
            | "reference-reconstruction"
            | "reference-correspondence"
            | "solid-depth-construction"
    )
}

pub(super) fn project(
    request: &Value,
    role: &str,
    sample: &mut Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    if !selected(request) || !raster(role) {
        return Ok(());
    }
    exact(
        sample,
        &["stage", "evidence", "geometryOriginals", "fields"],
    )?;
    let fields = sample["fields"]
        .as_object()
        .ok_or("E_TYPE: E03 fitting labels")?;
    if [
        "media",
        "reference_images",
        "reference_valid",
        "depth_images",
        "depth_valid",
        "depth_heldout",
    ]
    .iter()
    .any(|k| fields.contains_key(*k))
    {
        return Err(
            "E_EVIDENCE: E03 original pixels and view support cannot be host-supplied".into(),
        );
    }
    let (pixels, valid) = b.with_memory_cap(b.limits.memory_bytes, |scope| {
        derive(request, role, sample, scope)
    })?;
    let mut held = crate::native_program::value_bytes(&pixels, b.limits.memory_bytes, 0)?;
    if let Some(ref mask) = valid {
        held = held
            .checked_add(crate::native_program::value_bytes(
                mask,
                b.limits.memory_bytes,
                0,
            )?)
            .ok_or("E_LIMIT: retained E03 view support")?;
    }
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: retained E03 views")?;
    let (image, support) = match role {
        "surface-codec" => ("media", ""),
        "solid-depth-construction" => ("depth_images", "depth_valid"),
        _ => ("reference_images", "reference_valid"),
    };
    sample["fields"][image] = pixels;
    if let Some(mask) = valid {
        sample["fields"][support] = mask;
    }
    sample
        .as_object_mut()
        .ok_or("E_TYPE: geometry sample")?
        .remove("geometryOriginals");
    Ok(())
}

pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    let index = operative::field(row, "stage")?
        .strip_prefix("stage-")
        .ok_or("E_MODEL: E03 observation stage")?
        .parse::<usize>()?;
    let plan = &request["proposal"]["acquisition"];
    let role = operative::field(&plan["stages"][index], "corpus")?;
    if !raster(role) {
        return Ok(());
    }
    b.with_memory_cap(
        b.limits.memory_bytes.saturating_sub(raw.len() as u64),
        |scope| {
            let mut sample = parse(raw, scope)?;
            if sample["stage"] != row["stage"] || sample["evidence"] != row["evidence"] {
                return Err(
                    "E_INTEGRITY: E03 observation selection differs from the signed journal".into(),
                );
            }
            project(request, role, &mut sample, scope)?;
            check_fields(
                &sample,
                extent(&plan["maximum_sample_bytes"])? as u64,
                scope,
            )
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn case() -> (Value, Value) {
        let mut policy = json!({"maximumSources":2, "requireExplicitDepthPartition":true, "maximumDepth":8,
                        "minimumDepth":1,"minimumHeldoutSamples":0,"isovalue":0.5,"freeSpaceSigmaMargin":3.});
        for key in "maximumDepthPixels maximumSamples maximumComponents maximumCells maximumNodes maximumTetrahedra maximumNonzeros maximumStencil maximumVertices maximumFaces maximumPairChecks maximumSupportLeaves maximumFreeCells maximumBalancePasses maximumIterations maximumLevels smoothingSweeps coarseSweeps maximumLabelBytes holdoutStride minimumFittingSamples".split_whitespace() {
            policy[key] = json!(64);
        }
        for key in "screeningWeight normalSupportScale resolutionSigmaScale normalFieldScale relativeResidualTolerance absoluteResidualTolerance maximumFitPotentialRms maximumHeldoutPotentialRms minimumConfidence minimumFacingCosine maximumRelativeDepthJump minimumPositiveDepth minimumDoubleArea cameraRankTolerance barycentricTolerance maximumNormalizedSigma minimumIsovalueSeparation minimumComponentVolume".split_whitespace() {
            policy[key] = json!(0.001);
        }
        let doc = json!({"schema":"asterion.depth-observations/1","depthConvention":"projective-denominator",
                        "independentPartition":{"schema":"asterion.depth-independent-partition/1","role":"fit",
                        "sourceWork":"neutral","captureLineage":["synthetic"]},"measurementState":"synthetic",
                        "frame":"metres","sourceGroup":"test","projection":[[1,0,0,0],[0,1,0,0],[0,0,1,0]],
                        "width":2,"height":1,"depth":[2,1],"valid":[true,false],"confidence":[0.75,1],
                        "sigma":[0.2,0.1],"freeDepth":[1,null]}).to_string();
        let req = json!({"profile":"E03","proposal":{"architecture":{"source":{"purpose":"initial-owned-acquisition",
            "ownedArchitecture":{"input_channels":3},"geometryProfile":{"observations":"asterion.e03-private-originals/1",
            "depth_conditioning":{"extent":[1,1]},"solid_reconstruction":policy,"references":{"extent":[2,2],"maximum_views":2},
            "texture":{"height":2,"width":2}}}},"acquisition":{"maximum_sample_bytes":1024,
            "stages":[{"corpus":"solid-depth-construction"}]}}});
        let sample = json!({"stage":"stage-0","evidence":[format!("{:x}", Sha256::digest(doc.as_bytes()))],
                    "fields":{},"geometryOriginals":[doc]});
        (req, sample)
    }

    #[test]
    fn production_depth_binning_reopens_and_rejects_replaced_or_unassigned_views() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &stop);
        let (req, original) = case();
        let role = "solid-depth-construction";
        let mut sample = original.clone();
        project(&req, role, &mut sample, &mut b)?;
        let fields = &sample["fields"];
        assert_eq!(fields["depth_images"]["shape"], json!([1, 2, 6, 1, 1]));
        let values = fields["depth_images"]["values"]
            .as_array()
            .unwrap()
            .iter()
            .map(|n| n.as_f64().unwrap())
            .collect::<Vec<_>>();
        assert_eq!(
            values,
            [1., 0.1, 0.75, 0.5, 0.5, 0.5, 0., 0., 0., 0., 0., 0.]
        );
        assert_eq!(fields["depth_valid"]["values"], json!([1, 0]));
        assert!(sample.get("geometryOriginals").is_none());
        verify(&req, &original, &serde_json::to_vec(&original)?, &mut b)?;
        for role_name in ["heldout", "missing"] {
            let mut denied = original.clone();
            let wire = denied["geometryOriginals"][0]
                .as_str()
                .unwrap()
                .replace("\"fit\"", &format!("\"{role_name}\""));
            denied["evidence"][0] = json!(format!("{:x}", Sha256::digest(wire.as_bytes())));
            denied["geometryOriginals"][0] = json!(wire);
            assert!(project(&req, role, &mut denied, &mut b).is_err());
            assert!(verify(&req, &denied, &serde_json::to_vec(&denied)?, &mut b).is_err());
        }
        for key in ["depth_heldout", "depth_images", "depth_valid"] {
            let mut substituted = original.clone();
            substituted["fields"][key] = json!([]);
            assert!(project(&req, role, &mut substituted, &mut b).is_err());
        }
        let mut stale = original.clone();
        stale["evidence"][0] = json!("f".repeat(64));
        assert!(project(&req, role, &mut stale, &mut b).is_err());
        let mut narrow = req;
        narrow["proposal"]["acquisition"]["maximum_sample_bytes"] = json!(47);
        assert!(project(&narrow, role, &mut original.clone(), &mut b).is_err());
        Ok(())
    }

    #[test]
    fn production_reference_bank_and_texture_do_not_share_channel_assumptions() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &stop);
        let (req, mut sample) = case();
        sample["geometryOriginals"] = json!([{"codec":"png","bytes":"89504e470d0a1a0a0000000d494844520000000200000002080600000072b60d240000001249444154789c63f8cfc0f01f0c813498000040d106fae66bebf80000000049454e44ae426082"}]);
        sample["evidence"] =
            json!(["63718cc5562621f9e1009b0bd21bde617e73d7d02e6a080058c085572c167273"]);
        let mut texture = sample.clone();
        project(&req, "surface-codec", &mut texture, &mut b)?;
        assert_eq!(texture["fields"]["media"]["shape"], json!([1, 4, 2, 2]));
        project(&req, "reference-correspondence", &mut sample, &mut b)?;
        assert_eq!(
            sample["fields"]["reference_images"]["shape"],
            json!([1, 2, 3, 2, 2])
        );
        assert_eq!(sample["fields"]["reference_valid"]["values"], json!([1, 0]));
        assert!(sample["fields"]["reference_images"]["values"]
            .as_array()
            .unwrap()[12..]
            .iter()
            .all(|v| v == 0));
        Ok(())
    }
}
