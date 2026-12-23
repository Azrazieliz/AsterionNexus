//! Independent E03 admission. A renamed direct fit cannot satisfy reference,
//! depth, material or rig construction just by sharing its decoder.
use super::{json, numbers, positive, text, Budget, Graph, Model, Path, Result, Value};

pub(super) fn profile(arch: &Value, m: &Model<'_>) -> Result<()> {
    let p = &arch["source"]["geometryProfile"];
    let t = &p["texture"];
    let r = &p["references"];
    let s = &p["solid_reconstruction"];
    let reference = numbers(&r["extent"])?;
    let depth = numbers(&p["depth_conditioning"]["extent"])?;
    let (h, w) = (positive(t, "height")?, positive(t, "width")?);
    let factor = 1u64
        .checked_shl(numbers(&m.spec["codec_widths"])?.len().try_into()?)
        .ok_or("E_LIMIT: E03 codec levels")?;
    let (vertices, joints) = (
        positive(p, "vertex_capacity")?,
        positive(p, "joint_capacity")?,
    );
    let (brief, tokens) = (
        positive(p, "context_capacity")?,
        positive(p, "token_capacity")?,
    );
    let channels = m.n("input_channels");
    if p["observations"] != "asterion.e03-private-originals/1"
        || s["requireExplicitDepthPartition"] != true
        || !matches!(channels, 3 | 4)
        || vertices < 3
        || joints < 2
        || reference.len() != 2
        || depth.len() != 2
        || positive(t, "steps")? > positive(t, "maximum_steps")?
    {
        return Err("E_MODEL: E03 camera, texture or mesh profile".into());
    }
    for &role in super::required("E03")? {
        let inputs = &arch["programs"][role]["inputs"];
        let mut expected = json!({});
        if role != "surface-codec" {
            expected["brief_tokens"] = json!([1, brief]);
        }
        if !matches!(role, "surface-codec" | "surface-flow") {
            expected["tokens"] = json!([1, tokens]);
        }
        if matches!(role, "geometry" | "reference-reconstruction") {
            expected["vertices"] = json!([1, vertices, 3]);
            expected["joints"] = json!([1, joints, 3]);
        }
        match role {
            "reference-reconstruction" | "reference-correspondence" => {
                let n = positive(r, "maximum_views")?;
                expected["reference_images"] = json!([1, n, channels, reference[0], reference[1]]);
                expected["reference_valid"] = json!([1, n]);
            }
            "solid-depth-construction" => {
                let n = positive(s, "maximumSources")?;
                expected["depth_images"] = json!([1, n, 6, depth[0], depth[1]]);
                expected["depth_valid"] = json!([1, n]);
            }
            "native-conditioning" => {
                let n = positive(&p["construction"], "nodes")?;
                expected["labels"] = json!([1, n, positive(&p["construction"], "label_tokens")?]);
                expected["fields"] = json!([1, n, 16]);
                expected["adjacency"] = json!([1, n, n]);
                expected["valid"] = json!([1, n]);
            }
            "surface-codec" => expected["media"] = json!([1, 4, h, w]),
            "surface-flow" => {
                expected["state"] = json!([
                    1,
                    m.n("latent_channels"),
                    h.div_ceil(factor),
                    w.div_ceil(factor)
                ]);
                expected["time"] = json!([1]);
                expected["material"] = json!([1, 1, 12]);
            }
            _ => {}
        }
        let ports = expected.as_object().ok_or("E_MODEL: E03 ports")?;
        if inputs.as_object().is_none_or(|a| a.len() != ports.len())
            || ports
                .iter()
                .any(|(key, shape)| inputs[key]["shape"] != *shape)
        {
            return Err("E_MODEL: E03 unexpected input or substituted observation profile".into());
        }
    }
    Ok(())
}

fn observed(role: &str, stage: &Value) -> Result<()> {
    if text(stage, "graph")? != role
        || stage["inputs"].as_object().is_none_or(|bindings| {
            bindings
                .iter()
                .any(|(key, path)| path.as_str().and_then(|s| s.strip_prefix('/')) != Some(key))
        })
    {
        return Err("E_EVIDENCE: rebound E03 input".into());
    }
    let losses = stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: E03 objectives")?;
    let geometry = matches!(role, "geometry" | "reference-reconstruction");
    if losses.len() != if geometry { 9 } else { 1 } {
        return Err("E_EVIDENCE: incomplete E03 supervision".into());
    }
    for obj in losses {
        let head = text(obj, "output")?;
        let (target, masked) = match head {
            "logits" => ("targets", false),
            "reconstruction" => ("media", false),
            "velocity" => ("target_velocity", false),
            "joint_parent_pointer" => ("joint_parent_target", false),
            "vertex_pointer" => ("vertex_target", false),
            "coordinates" | "normals" | "uv" | "material" | "joint" | "skin_weights" => {
                (head, true)
            }
            _ => return Err("E_EVIDENCE: unknown E03 loss".into()),
        };
        if obj["target"] != format!("/{target}")
            || if masked {
                obj["validity"] != format!("/{head}_valid")
            } else {
                !obj["validity"].is_null()
                    || (obj["kind"] == "cross_entropy" && obj["ignore_index"] != -100)
            }
        {
            return Err("E_EVIDENCE: substituted E03 target or validity".into());
        }
    }
    Ok(())
}

impl Graph<'_, '_> {
    pub(super) fn geometry(&mut self, role: &str, p: &Path<'_>, b: &mut Budget<'_>) -> Result<()> {
        observed(role, self.stage)?;
        let m = self.model;
        if role == "surface-codec" {
            return Ok(());
        }
        p.need("brief_tokens")?;
        p.intent(m, b)?;
        if role != "surface-flow" {
            p.need("tokens")?;
        }
        if matches!(role, "geometry" | "reference-reconstruction") {
            let n = self.program["inputs"]["joints"]["shape"][1]
                .as_u64()
                .ok_or("E_MODEL: E03 joint count")?;
            for (head, kind, key) in [
                ("skin_weights", "mse", "skin_query.weight"),
                (
                    "joint_parent_pointer",
                    "cross_entropy",
                    "joint_parent.weight",
                ),
            ] {
                let path = self.head(head, kind, key, b)?;
                path.need("joints")?;
                path.slot(m, "vertex_encoding.2.weight")?;
                path.extent(3, 2, n)?;
            }
        }
        if matches!(
            role,
            "reference-reconstruction" | "reference-correspondence" | "solid-depth-construction"
        ) {
            let stem = if role == "solid-depth-construction" {
                "depth"
            } else {
                "reference"
            };
            p.need(&format!("{stem}_valid"))?;
            for i in 0..numbers(&m.spec["codec_widths"])?.len() {
                b.charge(5, 0)?;
                for suffix in ["0", "1.norm1", "1.first", "1.norm2", "1.second"] {
                    p.slot(m, &format!("{stem}_stages.{i}.{suffix}.weight"))?;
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
    fn fit_masks_and_targets_are_not_interchangeable() -> Result<()> {
        let role = "solid-depth-construction";
        let mut stage = json!({"graph":role,"inputs":{"depth_valid":"/depth_valid"},
            "objectives":[{"output":"logits","kind":"cross_entropy","target":"/targets","ignore_index":-100}]});
        observed(role, &stage)?;
        stage["inputs"]["depth_valid"] = json!("/depth_heldout");
        assert!(observed(role, &stage).is_err());
        stage["inputs"]["depth_valid"] = json!("/depth_valid");
        stage["objectives"][0]["target"] = json!("/tokens");
        assert!(observed(role, &stage).is_err());
        Ok(())
    }
}
