//! E08 recognition: independent query supervision, and a distinct observed
//! condition/prior for the two operations sharing the observation decoder.
use super::{json, numbers, Budget, Graph, Path, Result, Value};

fn observed(stage: &Value, component: &str, observed_2d: bool) -> Result<()> {
    for (name, source) in stage["inputs"]
        .as_object()
        .ok_or("E_MODEL: E08 observation map")?
    {
        if source.as_str().and_then(|v| v.strip_prefix('/')) != Some(name) {
            return Err("E_EVIDENCE: rebound recognition original, prior or observation".into());
        }
    }
    let losses = stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: E08 objectives")?;
    let expected: &[(&str, &str, &str, Option<&str>)] = if component == "perception" {
        &[
            ("class_logits", "cross_entropy", "/classes", None),
            (
                "mask_logits",
                "binary_cross_entropy",
                "/masks",
                Some("/mask_valid"),
            ),
            (
                "knownness",
                "binary_cross_entropy",
                "/knownness",
                Some("/knownness_valid"),
            ),
            ("boxes", "mse", "/boxes", Some("/boxes_valid")),
            ("variance", "mse", "/box_variance", Some("/boxes_valid")),
            ("positions", "l1", "/positions", Some("/positions_valid")),
            (
                "visibility",
                "binary_cross_entropy",
                "/visibility",
                Some("/visibility_valid"),
            ),
            (
                "relative_inverse_depth",
                "l1",
                "/inverse_depth",
                Some("/depth_valid"),
            ),
            (
                "depth_variance",
                "mse",
                "/depth_variance",
                Some("/depth_valid"),
            ),
        ]
    } else {
        &[("logits", "cross_entropy", "/targets", None)]
    };
    let included = |port: &str| !observed_2d || !matches!(port, "variance" | "relative_inverse_depth" | "depth_variance");
    if losses.len() != expected.iter().filter(|row| included(row.0)).count()
        || !expected.iter().filter(|row| included(row.0)).all(|&(port, kind, target, valid)| {
            losses.iter().any(|obj| {
                obj["output"] == port
                    && obj["kind"] == kind
                    && obj["target"] == target
                    && valid.map_or_else(
                        || obj["validity"].is_null(),
                        |support| obj["validity"] == support,
                    )
                    && (kind != "cross_entropy" || obj["ignore_index"] == -100)
            })
        })
    {
        return Err("E_EVIDENCE: missing or aliased recognition supervision".into());
    }
    Ok(())
}

impl Graph<'_, '_> {
    pub(super) fn recognition(
        &mut self,
        component: &str,
        p: &Path<'_>,
        b: &mut Budget<'_>,
    ) -> Result<()> {
        observed(self.stage, component, self.model.recognition_2d)?;
        let m = self.model;
        let g = self.program;
        p.need("image")?;
        p.need("brief_tokens")?;
        p.intent(m, b)?;
        let widths = numbers(&m.spec["codec_widths"])?;
        let mut incoming = m.n("input_channels");
        let shape = numbers(&g["inputs"]["image"]["shape"])?;
        if shape.len() != 4 || shape[0] != 1 || shape[1] != incoming {
            return Err("E_MODEL: E08 source extent".into());
        }
        // The dense mask head combines every pyramid level. The knowledge
        // decoder consumes query features, which rotate through one level
        // per block; a shallower decoder need not read unused mask levels.
        let consumed = if component == "perception" {
            widths.len()
        } else {
            widths.len().min(m.n("depth") as usize)
        };
        for (i, &width) in widths.iter().take(consumed).enumerate() {
            p.tensor(m, &format!("stages.{i}.0.weight"), &[width, incoming, 3, 3])?;
            p.tensor(
                m,
                &format!("projections.{i}.weight"),
                &[m.n("width"), width, 1, 1],
            )?;
            incoming = width;
        }
        let count = m.n("instances");
        p.tensor(m, "queries", &[count, m.n("width")])?;
        if component != "perception" {
            p.need("tokens")?;
            p.tensor(
                m,
                "evidence_context.weight",
                &[m.n("context_width"), m.n("width")],
            )?;
            match component {
                "native-conditioning" => p.need("condition_tokens")?,
                "observation-correction" => p.need("prior_tokens")?,
                "native-observation" => (),
                _ => return Err("E_MODEL: unexpected E08 decoder role".into()),
            }
            return Ok(());
        }
        let (h, w) = (shape[2].div_ceil(2), shape[3].div_ceil(2));
        if p.shape != [1, count, h, w] {
            return Err("E_MODEL: E08 region mask extent".into());
        }
        for (port, kind, slot, expected) in [
            ("boxes", "mse", "box.weight", vec![1, count, 4]),
            ("variance", "mse", "variance.weight", vec![1, count, 4]),
            (
                "positions",
                "l1",
                "landmarks.weight",
                vec![1, count, m.n("landmarks"), 2],
            ),
            (
                "visibility",
                "binary_cross_entropy",
                "landmarks.weight",
                vec![1, count, m.n("landmarks"), 1],
            ),
            (
                "relative_inverse_depth",
                "l1",
                "depth.weight",
                vec![1, 1, h, w],
            ),
            ("depth_variance", "mse", "depth.weight", vec![1, 1, h, w]),
        ] {
            if m.recognition_2d && matches!(port, "variance" | "relative_inverse_depth" | "depth_variance") {
                continue;
            }
            let prediction = self.head(port, kind, slot, b)?;
            prediction.need("image")?;
            if prediction.shape != expected {
                return Err("E_MODEL: invalid supervised recognition extent".into());
            }
        }
        // A landmark's third scalar is a visibility logit; it is not x or y.
        let nodes = g["nodes"].as_array().ok_or("E_MODEL: recognition graph")?;
        b.charge(nodes.len() as u64 * 2, 0)?;
        for (port, offset) in [("positions", 0), ("visibility", 2)] {
            if !nodes.iter().any(|node| {
                node["id"] == g["outputs"][port]
                    && node["op"] == "slice"
                    && node["inputs"] == json!([g["outputs"]["landmarks"]])
                    && node["attrs"]["start"] == json!([0, 0, 0, offset])
            }) {
                return Err("E_MODEL: landmark coordinates and visibility must be distinct".into());
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn correction_prior_and_targets_cannot_be_substituted() -> Result<()> {
        let mut stage = json!({"inputs":{"prior_tokens":"/prior_tokens","brief_tokens":"/brief_tokens"},
            "objectives":[{"output":"logits","kind":"cross_entropy","target":"/targets","ignore_index":-100}]});
        observed(&stage, "observation-correction", false)?;
        stage["inputs"]["prior_tokens"] = json!("/brief_tokens");
        assert!(observed(&stage, "observation-correction", false).is_err());
        stage["inputs"]["prior_tokens"] = json!("/prior_tokens");
        stage["objectives"][0]["target"] = json!("/prior_tokens");
        assert!(observed(&stage, "observation-correction", false).is_err());
        Ok(())
    }

    #[test]
    fn two_dimensional_scope_requires_all_six_observed_losses_and_no_unmeasured_heads() -> Result<()> {
        let objectives = json!([
            {"output":"class_logits","kind":"cross_entropy","target":"/classes","ignore_index":-100},
            {"output":"mask_logits","kind":"binary_cross_entropy","target":"/masks","validity":"/mask_valid"},
            {"output":"knownness","kind":"binary_cross_entropy","target":"/knownness","validity":"/knownness_valid"},
            {"output":"boxes","kind":"mse","target":"/boxes","validity":"/boxes_valid"},
            {"output":"positions","kind":"l1","target":"/positions","validity":"/positions_valid"},
            {"output":"visibility","kind":"binary_cross_entropy","target":"/visibility","validity":"/visibility_valid"}
        ]);
        let mut stage = json!({"inputs":{"image":"/image","brief_tokens":"/brief_tokens"},"objectives":objectives});
        observed(&stage, "perception", true)?;
        assert!(observed(&stage, "perception", false).is_err());
        stage["objectives"].as_array_mut().unwrap().push(json!({"output":"relative_inverse_depth","kind":"l1","target":"/inverse_depth","validity":"/depth_valid"}));
        assert!(observed(&stage, "perception", true).is_err());
        stage["objectives"] = objectives;
        stage["objectives"][4]["target"] = json!("/boxes");
        assert!(observed(&stage, "perception", true).is_err());
        Ok(())
    }
}
