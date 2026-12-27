//! Private E01/E02 visual observations. Both advance and read-only inspection
//! reopen a signed page; no target may silently replace an original or mark
//! an edited pixel as protected. Values generated here are window-local.
use super::{check_fields, exact, json, operative, parse, Budget, Result, Value};

#[path = "initial_image_flow.rs"]
pub(super) mod flow;
#[path = "initial_image_inverse.rs"]
mod inverse;
#[path = "initial_image_study.rs"]
mod study;
pub(crate) use study::{typed as visual_fields,typed_pages as visual_field_pages,typed_selected_page as visual_selected_page,typed_relational_pages as visual_relational_pages,typed_scoped_relational_pages as visual_scoped_relational_pages,typed_relational_selected_page as visual_relational_selected_page,typed_spatial_selected_page as visual_spatial_selected_page,RELATIONAL_PAGES,typed_geometry};

const ORIGINALS: &str = "asterion.initial-image-originals/1";
const DELTAS: &str = "asterion.nchw-adjacent-differences/1";

fn selected(request: &Value) -> bool {
    matches!(request["profile"].as_str(), Some("E01" | "E02"))
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

fn grid(request: &Value, maximum: u64) -> Result<[usize; 4]> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["imageProfile"];
    let axes = profile["extent"]
        .as_array()
        .filter(|s| s.len() == 2)
        .ok_or("E_MODEL: image grid")?;
    let size = |n: &Value| -> Result<usize> {
        Ok(n.as_u64()
            .filter(|v| (2..=1 << 20).contains(v))
            .ok_or("E_MODEL: image dimension")? as usize)
    };
    let channels = size(&source["ownedArchitecture"]["input_channels"])?;
    let (h, w) = (size(&axes[0])?, size(&axes[1])?);
    if !matches!(channels, 3 | 4)
        || (channels as u64) * h as u64 * w as u64 * 4 > maximum.min(1 << 20)
        || profile["adjacentDifferences"] != DELTAS
    {
        return Err("E_LIMIT: exact RGB(A) observation grid and difference policy required".into());
    }
    Ok([1, channels, h, w])
}

fn values<'a>(tensor: &'a Value, shape: [usize; 4]) -> Result<&'a [Value]> {
    if tensor["shape"] != json!(shape) || tensor["dtype"] != "f32le" {
        return Err("E_EVIDENCE: expected exact visual NCHW topology".into());
    }
    Ok(tensor["values"]
        .as_array()
        .filter(|v| v.len() == shape.iter().product::<usize>())
        .ok_or("E_EVIDENCE: incomplete image tensor")?)
}

fn number(x: &Value, min: f64, max: f64) -> Result<f32> {
    Ok(x.as_f64()
        .filter(|n| (min..=max).contains(n))
        .ok_or("E_EVIDENCE: invalid image sample")? as f32)
}

fn project_originals(
    request: &Value,
    role: &str,
    sample: &mut Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["imageProfile"];
    let catalog = &source["ownedAssets"]["initialImages"];
    if profile.get("originalProjection").is_none() {
        if catalog.is_null() && sample.get("imageOriginals").is_none() {
            return Ok(());
        }
        return Err("E_PERMISSION: original projection not selected".into());
    }
    if profile["originalProjection"] != ORIGINALS {
        return Err("E_PERMISSION: unknown image projection".into());
    }
    let table = catalog
        .as_object()
        .filter(|c| !c.is_empty() && c.len() <= 16)
        .ok_or("E_EVIDENCE: missing selected visual originals")?;
    let approved = request["authority"]["originals"]
        .as_array()
        .ok_or("E_EVIDENCE: approved visual originals")?;
    if table.iter().any(|(hash, codec)| {
        !approved.iter().any(|id| id == hash)
            || !matches!(codec.as_str(), Some("png" | "jpeg" | "webp"))
    }) {
        return Err("E_PERMISSION: image outside authorized selection".into());
    }
    let live = flow::selected_flow(request, role)?;
    let keys: &[&str] = match role {
        "codec" | "radiometric-construction" => &["media"],
        "native-conditioning" => &["source", "media"],
        "edit-localization" => &["image"],
        _ if live => &["media"],
        _ => return Ok(()),
    };
    exact(sample, &["stage", "evidence", "fields", "imageOriginals"])?;
    exact(&sample["imageOriginals"], keys)?;
    for key in keys {
        let row = &sample["imageOriginals"][*key];
        exact(row, &["sha256", "bytes"])?;
        let sha = operative::field(row, "sha256")?;
        let codec = table
            .get(sha)
            .and_then(Value::as_str)
            .filter(|_| {
                sample["evidence"]
                    .as_array()
                    .is_some_and(|ids| ids.iter().any(|id| id == sha))
            })
            .ok_or("E_INTEGRITY: visual original missing from signed observation")?;
        if sample["fields"].get(*key).is_some() {
            return Err("E_EVIDENCE: an original projection cannot be overridden".into());
        }
        let tensor = super::original::project(
            request,
            operative::field(row, "bytes")?,
            sha,
            codec,
            profile,
            b,
        )?;
        let held = crate::native_program::value_bytes(&tensor, b.limits.memory_bytes, 0)?;
        b.limits.memory_bytes = b
            .limits
            .memory_bytes
            .checked_sub(held + 1024)
            .ok_or("E_RESOURCE_EXHAUSTED: visual original page")?;
        sample["fields"]
            .as_object_mut()
            .ok_or("E_TYPE: visual fields")?
            .insert(key.to_string(), tensor);
    }
    sample
        .as_object_mut()
        .ok_or("E_TYPE: visual page")?
        .remove("imageOriginals");
    Ok(())
}

// The source row is not a flat run across channel or row boundaries.
// Derive omitted deltas, or verify a complete supplied pair, never repair it.
fn codec(fields: &mut Value, grid: [usize; 4], maximum: u64, b: &mut Budget<'_>) -> Result<()> {
    let pixels = values(&fields["media"], grid)?;
    let derive = fields.as_object().is_some_and(|m| m.len() == 1);
    if !derive {
        exact(fields, &["media", "row_delta", "column_delta"])?;
    }
    let [_, c, h, w] = grid;
    let count = c * ((h - 1) * w + h * (w - 1));
    if (pixels.len() + count) as u64 * 4 > maximum {
        return Err("E_LIMIT: measured image and neighbour targets exceed signed grant".into());
    }
    if derive {
        let memory = count as u64 * std::mem::size_of::<Value>() as u64 + 16_384;
        b.limits.memory_bytes = b
            .limits
            .memory_bytes
            .checked_sub(memory)
            .ok_or("E_RESOURCE_EXHAUSTED: image deltas")?;
    }
    b.charge(count as u64 * 6 + 1, 0)?;
    let mut additions = Vec::new();
    for (axis, name, stride) in [(2, "row_delta", w), (3, "column_delta", 1)] {
        let mut shape = grid;
        shape[axis] -= 1;
        let n = shape.iter().product::<usize>();
        let slab = shape[axis] * stride;
        let mut derived = Vec::new();
        let actual = if derive {
            derived.try_reserve_exact(n)?;
            None
        } else {
            Some(values(&fields[name], shape)?)
        };
        for i in 0..n {
            if i % 1024 == 0 {
                b.check()?;
            }
            let at = i + i / slab * stride;
            let delta = number(&pixels[at + stride], -1., 1.)? - number(&pixels[at], -1., 1.)?;
            if let Some(raw) = actual {
                if number(&raw[i], -2., 2.)? != delta {
                    return Err("E_EVIDENCE: gradient differs from signed image".into());
                }
            } else {
                derived.push(json!(delta as f64));
            }
        }
        if derive {
            let mut field = json!({"shape":shape,"dtype":"f32le"});
            field["values"] = Value::Array(derived);
            additions.push((name, field));
        }
    }
    for (name, tensor) in additions {
        fields[name] = tensor;
    }
    Ok(())
}

fn mask(fields: &Value, mut shape: [usize; 4], protected: bool, b: &mut Budget<'_>) -> Result<()> {
    let (source, coverage, target) = if protected {
        (
            Some(values(&fields["source"], shape)?),
            values(&fields["protected"], shape)?,
            values(&fields["media"], shape)?,
        )
    } else {
        values(&fields["image"], shape)?;
        shape[1] = 1;
        (
            None,
            values(&fields["editable_valid"], shape)?,
            values(&fields["editable"], shape)?,
        )
    };
    b.charge(6 * coverage.len() as u64 + 1, 0)?;
    let mut support = false;
    for (i, v) in coverage.iter().enumerate() {
        if i % 1024 == 0 {
            b.check()?;
        }
        let active = number(v, 0., 1.)? > 0.;
        support |= active;
        if let Some(original) = source {
            if number(&original[i], -1., 1.)? != number(&target[i], -1., 1.)? && active {
                return Err("E_EVIDENCE: the edit alters protected original samples".into());
            }
        } else {
            number(&target[i], 0., 1.)?;
        }
    }
    if !support {
        return Err("E_EVIDENCE: empty visual mask support".into());
    }
    Ok(())
}

pub(super) fn project(
    request: &Value,
    role: &str,
    sample: &mut Value,
    maximum: u64,
    b: &mut Budget<'_>,
) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    let shape = grid(request, maximum)?;
    let profile=&request["proposal"]["architecture"]["source"]["imageProfile"];
    let texture=if role=="codec"&&request["profile"]=="E01" {
        profile.get("artworkTextureCurriculum").map(|curriculum| -> Result<(Value,Value)> {
            let hash=sample["imageOriginals"]["media"]["sha256"].as_str().ok_or("E_EVIDENCE: same-original Artwork texture needs the signed original")?;
            Ok((curriculum["scale"].clone(),json!(hash)))
        }).transpose()?
    }else{None};
    study::project(request, role, sample, shape, b)?;
    if flow::selected_flow(request, role)? {
        // Immutable pages contain only the observations. No caller-supplied
        // time, velocity, latent, noise, decoded image or alternative target.
        let keys: &[&str] = if role == "native-conditioning" {
            &[
                "brief_tokens",
                "labels",
                "fields",
                "adjacency",
                "valid",
                "protected",
            ]
        } else {
            &["brief_tokens"]
        };
        exact(&sample["fields"], keys)?;
    }
    project_originals(request, role, sample, b)?;
    if role == "radiometric-inverse" && request["profile"] == "E02" {
        inverse::project(request, sample, b)?;
    }
    exact(sample, &["stage", "evidence", "fields"])?;
    let fields = &mut sample["fields"];
    match role {
        "codec" => {
            codec(fields,shape,maximum,b)?;
            if let Some((scale,hash))=texture{
                let [_,c,h,w]=shape;
                let mut derived=crate::native_artwork_texture::condition(&fields["media"],&json!([c,h,w]),&scale,&hash,b)?;
                for (key,wire) in [("texture_source","textureSource"),("texture_residual","textureResidual"),("texture_valid","textureValid")]{
                    fields[key]=derived[wire].take();
                }
            }
            Ok(())
        },
        "native-conditioning" => mask(fields, shape, true, b),
        "edit-localization" => mask(fields, shape, false, b),
        "radiometric-construction" => values(&fields["media"], shape).map(|_| ()),
        _ => Ok(()),
    }
}

pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    if !selected(request) {
        return Ok(());
    }
    let index = operative::field(row, "stage")?
        .strip_prefix("stage-")
        .ok_or("E_MODEL: image stage")?
        .parse::<usize>()?;
    let plan = &request["proposal"]["acquisition"];
    let role = operative::field(&plan["stages"][index], "corpus")?;
    let maximum = plan["maximum_sample_bytes"]
        .as_u64()
        .ok_or("E_LIMIT: image sample extent")?;
    b.with_memory_cap(
        b.limits.memory_bytes.saturating_sub(raw.len() as u64),
        |b| {
            let mut sample = parse(raw, b)?;
            if sample["stage"] != row["stage"] || sample["evidence"] != row["evidence"] {
                return Err("E_INTEGRITY: mismatched signed image observation".into());
            }
            project(request, role, &mut sample, maximum, b)?;
            check_fields(&sample, maximum, b)
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn tensor(values: Vec<f32>) -> Value {
        json!({"dtype":"f32le","shape":[1,3,2,2],"values":values})
    }

    #[test]
    fn exact_private_original_reopened_on_fit_and_inspection() -> Result<()> {
        let png = "89504e470d0a1a0a0000000d494844520000000200000002080600000072b60d240000001249444154789c63f8cfc0f01f0c813498000040d106fae66bebf80000000049454e44ae426082";
        let hash = "63718cc5562621f9e1009b0bd21bde617e73d7d02e6a080058c085572c167273";
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        let page = json!({"stage":"stage-0","evidence":[hash],"fields":{},"imageOriginals":{"media":{"sha256":hash,"bytes":png}}});
        for profile in ["E01", "E02"] {
            let req = json!({"profile":profile,"authority":{"originals":[hash]},"proposal":{"architecture":{"source":{
                "purpose":"initial-owned-acquisition","ownedArchitecture":{"input_channels":3},
                "imageProfile":{"extent":[2,2],"adjacentDifferences":DELTAS,"originalProjection":ORIGINALS},
                "ownedAssets":{"initialImages":{(hash):"png"}}}},
                "acquisition":{"maximum_sample_bytes":96,"stages":[{"corpus":"codec"}]}}});
            let mut observed = page.clone();
            project(&req, "codec", &mut observed, 96, &mut b)?;
            assert!(observed.get("imageOriginals").is_none());
            assert_eq!(
                observed["fields"]["row_delta"]["values"],
                json!([-2., 0., 0., -2., 2., 0.])
            );
            assert_eq!(
                observed["fields"]["column_delta"]["values"],
                json!([-2., 0., 2., 0., 0., -2.])
            );
            verify(&req, &page, &serde_json::to_vec(&page)?, &mut b)?;
            for field in ["media", "row_delta", "column_delta"] {
                let mut changed = page.clone();
                changed["fields"][field] = observed["fields"][field].clone();
                assert!(verify(&req, &page, &serde_json::to_vec(&changed)?, &mut b).is_err());
            }
            let mut changed = page.clone();
            changed["imageOriginals"]["media"]["bytes"] = json!("abcd");
            assert!(verify(&req, &page, &serde_json::to_vec(&changed)?, &mut b).is_err());
            assert!(project(&req, "codec", &mut page.clone(), 95, &mut b).is_err());
            let mut changed = req.clone();
            changed["authority"]["originals"] = json!([]);
            assert!(project(&changed, "codec", &mut page.clone(), 96, &mut b).is_err());
        }
        Ok(())
    }

    #[test]
    fn no_wraparound_or_repair_of_unmeasured_neighbours() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        let mut fields = json!({"media":tensor(vec![0.,1.,-1.,0.,1.,0.,0.,1.,-1.,0.,1.,0.])});
        let shape = [1, 3, 2, 2];
        codec(&mut fields, shape, 96, &mut b)?;
        codec(&mut fields, shape, 96, &mut b)?;
        fields["column_delta"]["values"][0] = json!(-1.);
        assert!(codec(&mut fields, shape, 96, &mut b).is_err());
        fields.as_object_mut().unwrap().remove("column_delta");
        assert!(codec(&mut fields, shape, 96, &mut b).is_err());
        Ok(())
    }

    #[test]
    fn locality_requires_finite_observed_support_and_unchanged_original() -> Result<()> {
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        let shape = [1, 3, 2, 2];
        let mut fields = json!({"source":tensor(vec![0.;12]),"media":tensor(vec![0.;12]),"protected":tensor(vec![0.25;12])});
        mask(&fields, shape, true, &mut b)?;
        fields["media"]["values"][3] = json!(1.);
        assert!(mask(&fields, shape, true, &mut b).is_err());
        fields["protected"]["values"][3] = json!(0.);
        mask(&fields, shape, true, &mut b)?;
        fields["protected"] = tensor(vec![0.; 12]);
        assert!(mask(&fields, shape, true, &mut b).is_err());
        fields["protected"]["values"][1] = json!(1.1);
        assert!(mask(&fields, shape, true, &mut b).is_err());
        let mut edit = json!({"image":tensor(vec![0.;12]),
            "editable":{"shape":[1,1,2,2],"dtype":"f32le","values":[0.,1.,0.,0.]},
            "editable_valid":{"shape":[1,1,2,2],"dtype":"f32le","values":[0.,1.,0.,0.]}});
        mask(&edit, shape, false, &mut b)?;
        edit["editable_valid"]["values"][1] = json!(0.);
        assert!(mask(&edit, shape, false, &mut b).is_err());
        Ok(())
    }
}
