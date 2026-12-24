//! E04-specific reconstruction and ownership checks. The ordinary graph
//! verifier checks individual tensors. Here they must agree *across* the
//! original clip, planar artwork and the spatially independent heads.
use super::{json, numbers, positive, text, Budget, Graph, Model, Path, Result, Value};

fn observed(stage: &Value, component: &str) -> Result<()> {
    for (name, source) in stage["inputs"]
        .as_object()
        .ok_or("E_MODEL: E04 observation map")?
    {
        if source.as_str().and_then(|s| s.strip_prefix('/')) != Some(name) {
            return Err("E_EVIDENCE: rebound E04 input".into());
        }
    }
    let losses = stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: E04 losses")?;
    let expected: &[(&str, &str, &str)] = match component {
        "temporal-codec" => &[
            ("l1", "reconstruction", "/media"),
            ("l1", "frame_delta", "/frame_delta"),
            ("l1", "row_delta", "/row_delta"),
            ("l1", "column_delta", "/column_delta"),
        ],
        "temporal-flow" | "native-conditioning" => &[("mse", "velocity", "/target_velocity")],
        "edit-localization" => &[("binary_cross_entropy", "logits", "/editable")],
        _ => &[("cross_entropy", "logits", "/targets")],
    };
    if losses.len() != expected.len()
        || !expected.iter().all(|&(kind, port, target)| {
            losses.iter().any(|obj| {
                obj["kind"] == kind
                    && obj["output"] == port
                    && obj["target"] == target
                    && if component == "edit-localization" {
                        obj["validity"] == "/editable_valid"
                    } else {
                        obj["validity"].is_null()
                    }
            })
        })
    {
        return Err("E_EVIDENCE: alias or missing E04 supervision".into());
    }
    Ok(())
}

// The numeric value of a delta is checked independently in the retained
// sample reader. Here check that the corresponding prediction is really the
// difference of neighbouring *decoded* samples, without wrapping at borders.
fn differences(g: &Value, extent: &[u64], b: &mut Budget<'_>) -> Result<()> {
    let output = &g["outputs"];
    let rows = g["nodes"].as_array().ok_or("E_MODEL: E04 graph nodes")?;
    let mut node = |id: &Value| -> Result<&Value> {
        b.charge(rows.len() as u64 + 1, 0)?;
        rows.iter()
            .find(|n| n["id"] == *id)
            .ok_or_else(|| "E_MODEL: E04 motion edge not computed".into())
    };
    for (axis, port) in [(2, "frame_delta"), (3, "row_delta"), (4, "column_delta")] {
        let sub = node(&output[port])?;
        if sub["op"] != "sub" || sub["inputs"].as_array().is_none_or(|a| a.len() != 2) {
            return Err("E_MODEL: missing E04 adjacent subtraction".into());
        }
        let mut size = extent.to_vec();
        size[axis] = size[axis].checked_sub(1).ok_or("E_MODEL: clip axis")?;
        for (port, offset) in [(0, 1), (1, 0)] {
            let slice = node(&sub["inputs"][port])?;
            let mut start = [0; 5];
            start[axis] = offset;
            if slice["op"] != "slice"
                || slice["inputs"][0] != output["reconstruction"]
                || slice["attrs"]["start"] != json!(start)
                || slice["attrs"]["shape"] != json!(size)
            {
                return Err("E_MODEL: E04 delta is not the selected decoded neighbour".into());
            }
        }
    }
    Ok(())
}

pub(super) fn profile(arch: &Value, m: &Model<'_>) -> Result<()> {
    let profile = &arch["source"]["animationProfile"];
    let grid = numbers(&profile["extent"])?;
    if grid.len() != 3 || grid.iter().any(|n| *n < 2) {
        return Err("E_MODEL: E04 requires a genuine frame and image grid".into());
    }
    let c = m.n("input_channels");
    let (t, h, w) = (grid[0], grid[1], grid[2]);
    let levels=numbers(&m.spec["codec_widths"])?.len();
    let factor = 1u64.checked_shl(levels.try_into()?).ok_or("E_LIMIT: E04 codec factor")?;
    let temporal_factor=if let Some(value)=profile.get("temporal_downsample_levels"){
        let n=value.as_u64().filter(|n|*n<levels as u64).ok_or("E_MODEL: actual E04 temporal codec levels")?;
        let f=1u64.checked_shl(n.try_into()?).ok_or("E_LIMIT: E04 temporal factor")?;
        if t.div_ceil(f)<2{return Err("E_MODEL: E04 temporal attention requires distinct latent samples".into());}f
    }else{factor};
    let image = json!([1, c, h, w]);
    let state = json!([
        1,
        m.n("latent_channels"),
        t.div_ceil(temporal_factor),
        h.div_ceil(factor),
        w.div_ceil(factor)
    ]);
    let count = positive(profile, "context_capacity")?;
    let tokens = positive(profile, "token_capacity")?;
    let nodes = positive(&profile["construction"], "nodes")?;
    let labels = positive(&profile["construction"], "label_tokens")?;
    for component in super::required("E04")? {
        let inputs = &arch["programs"][*component]["inputs"];
        if match *component {
            "temporal-codec" => inputs["media"]["shape"] != json!([1, c, t, h, w]),
            "temporal-flow" | "native-conditioning" => {
                inputs["state"]["shape"] != state
                    || inputs["time"]["shape"] != json!([1])
                    || (*component == "native-conditioning" && (inputs["image"]["shape"] != image ||
                        (profile["motion_prefix_frames"]==2 && inputs["next_image"]["shape"]!=image)))
            }
            "edit-localization" => inputs["image"]["shape"] != image,
            _ => {
                inputs["tokens"]["shape"] != json!([1, tokens])
                    || (*component == "artwork-correspondence" && inputs["media"]["shape"] != image)
            }
        } || (*component != "temporal-codec"
            && inputs["brief_tokens"]["shape"] != json!([1, count]))
            || (matches!(*component, "native-conditioning" | "spatial-motion")
                && inputs["labels"]["shape"] != json!([1, nodes, labels]))
        {
            return Err("E_MODEL: E04 observation differs from the selected profile".into());
        }
    }
    Ok(())
}

impl Graph<'_, '_> {
    pub(super) fn animation(&self, name: &str, p: &Path<'_>, b: &mut Budget<'_>) -> Result<()> {
        observed(self.stage, name)?;
        if text(self.stage, "graph")? != name {
            return Err("E_MODEL: E04 operation and observed curriculum differ".into());
        }
        let m = self.model;
        if name == "temporal-codec" {
            return differences(self.program, &p.shape, b);
        }
        p.need("brief_tokens")?;
        p.intent(m, b)?;
        match name {
            "native-conditioning" => {
                p.need("image")?;
                if self.program["inputs"].get("next_image").is_some(){p.need("next_image")?;}
                p.slot(m, "source.weight")?;
                p.slot(m, "codec.encoder.0.weight")?;
                p.construction(m, self.program)?;
            }
            "spatial-motion" => {
                p.need("tokens")?;
                p.construction(m, self.program)?;
            }
            "spatial-construction" => p.need("tokens")?,
            "artwork-correspondence" => {
                p.need("tokens")?;
                p.slot(m, "codec.encoder.0.weight")?;
                p.tensor(
                    m,
                    "artwork_source_context.weight",
                    &[m.n("context_width"), m.n("latent_channels")],
                )?;
            }
            "edit-localization" => {
                let s = numbers(&self.program["inputs"]["image"]["shape"])?;
                if s.len() != 4 || p.shape != [s[0], 1, s[2], s[3]] {
                    return Err("E_MODEL: E04 edit mask is not the artwork grid".into());
                }
            }
            _ => {}
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn supervision_cannot_use_an_alias_or_its_own_validity() -> Result<()> {
        let mut stage = json!({"inputs":{"image":"/image","brief_tokens":"/brief_tokens"},
            "objectives":[{"kind":"binary_cross_entropy","output":"logits","target":"/editable","validity":"/editable_valid"}]});
        observed(&stage, "edit-localization")?;
        stage["inputs"]["image"] = json!("/editable");
        assert!(observed(&stage, "edit-localization").is_err());
        stage["inputs"]["image"] = json!("/image");
        stage["objectives"][0]["validity"] = json!("/editable");
        assert!(observed(&stage, "edit-localization").is_err());
        Ok(())
    }

    #[test]
    fn neighbours_must_be_in_order_on_the_actual_decoded_clip() -> Result<()> {
        let grid = [1, 4, 3, 5, 7];
        let mut g = json!({"nodes":[],"outputs":{"reconstruction":"decoded"}});
        for (axis, port) in [(2, "frame_delta"), (3, "row_delta"), (4, "column_delta")] {
            let mut size = grid;
            size[axis] -= 1;
            let mut start = [0; 5];
            start[axis] = 1;
            g["outputs"][port] = json!(port);
            let nodes = g["nodes"].as_array_mut().unwrap();
            nodes.push(
                json!({"id":port,"op":"sub","inputs":[format!("{port}1"),format!("{port}0")]}),
            );
            for (offset, origin) in [(1, start), (0, [0; 5])] {
                nodes.push(
                    json!({"id":format!("{port}{offset}"),"op":"slice","inputs":["decoded"],
                            "attrs":{"start":origin,"shape":size}}),
                );
            }
        }
        let stop = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &stop);
        differences(&g, &grid, &mut b)?;
        let mut reversed = g.clone();
        reversed["nodes"][0]["inputs"]
            .as_array_mut()
            .unwrap()
            .reverse();
        assert!(differences(&reversed, &grid, &mut b).is_err());
        g["nodes"][1]["inputs"][0] = json!("media");
        assert!(differences(&g, &grid, &mut b).is_err());
        Ok(())
    }
}
