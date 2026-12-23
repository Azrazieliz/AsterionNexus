//! Private one-mesh acquisition window. Independently match learned targets
//! to the measured mesh and recover the original camera/texture resources.
//! Raster admission itself (including fit-only depth) runs on readback.
use super::*;
use super::{parse, storage};
pub(super) struct Studies {
    pub originals: BTreeMap<String, (&'static str, Vec<u8>)>,
    pub stages: BTreeMap<String, Vec<String>>,
}

fn rows<'a>(v: &'a Value, k: &str) -> Result<&'a [Value]> {
    v[k].as_array()
        .filter(|a| !a.is_empty())
        .map(Vec::as_slice)
        .ok_or_else(|| format!("E_EVIDENCE: geometry {k}").into())
}
fn extent(v: &Value) -> Result<usize> {
    Ok(v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_MODEL: geometry extent")? as usize)
}
fn measured(v: &Value) -> Result<f32> {
    Ok(v.as_f64()
        .map(|x| x as f32)
        .filter(|x| x.is_finite())
        .ok_or("E_EVIDENCE: nonfinite geometry measurement")?)
}
fn same(actual: &Value, expected: &Value) -> Result<()> {
    if actual.as_f64() != Some(measured(expected)? as f64) {
        return Err("E_EVIDENCE: geometry labels differ from exact mesh".into());
    }
    Ok(())
}
fn labels(m: &Value, fields: &Value, profile: &Value, b: &mut Budget<'_>) -> Result<()> {
    let s = &m["surface"];
    let v = extent(&profile["vertex_capacity"])?;
    let j = extent(&profile["joint_capacity"])?;
    let t = extent(&profile["token_capacity"])?;
    let faces = rows(m, "triangles")?;
    let parents = rows(m, "parents")?;
    if v < 3 || j < 2 || v.max(j) > 64 || v.max(j) > t || parents.len() != j || faces.len() > t {
        return Err("E_MODEL: expected a bounded one-window surface and rig".into());
    }
    let field = |k: &str, n: usize| -> Result<&[Value]> {
        let col = &fields[k];
        let values = rows(col, "values")?;
        if col["dtype"] != "f32le" || values.len() != n {
            return Err("E_EVIDENCE: measured field length".into());
        }
        b.check()?;
        Ok(values)
    };
    for (name, count, width) in [
        ("coordinates", v, 3),
        ("uv", v, 2),
        ("normals", v, 3),
        ("material", 1, 12),
        ("skin_weights", v, j),
        ("joint", j, 16),
    ] {
        let truth = rows(s, name)?;
        if truth.len() != count {
            return Err("E_EVIDENCE: missing measured vertex, joint or material".into());
        }
        let actual = field(name, t * width)?;
        let valid = field(&format!("{name}_valid"), t * width)?;
        let bank = match name {
            "coordinates" => Some(field("vertices", v * 3)?),
            "joint" => Some(field("joints", j * 3)?),
            _ => None,
        };
        for i in 0..t * width {
            if valid[i].as_f64() != Some(if i < count * width { 1. } else { 0. }) {
                return Err("E_EVIDENCE: geometry validity mask changed".into());
            }
            if i >= count * width {
                continue;
            }
            let row = &truth[i / width];
            if row.as_array().is_none_or(|a| a.len() != width) {
                return Err("E_EVIDENCE: actual measurement width".into());
            }
            let value = &row[i % width];
            same(&actual[i], value)?;
            if let Some(bank) = bank.filter(|_| i % width < 3) {
                same(&bank[i / width * 3 + i % width], value)?
            }
        }
    }
    let tri = field("vertex_target", t * 3)?;
    for (i, p) in tri.iter().enumerate() {
        if i >= faces.len() * 3 {
            if p.as_f64() != Some(-100.) {
                return Err("E_EVIDENCE: additional unmeasured face".into());
            }
            continue;
        }
        let face = &faces[i / 3];
        let n = i % 3;
        if face.as_array().is_none_or(|a| a.len() != 3)
            || face[n].as_u64().is_none_or(|x| x >= v as u64)
            || face[n] == face[(n + 1) % 3]
        {
            return Err("E_EVIDENCE: invalid face index".into());
        }
        same(p, &face[n])?;
    }
    for (i, p) in field("joint_parent_target", t)?.iter().enumerate() {
        let value = if i >= j || i == 0 && parents[i].is_null() {
            -100.
        } else {
            parents[i]
                .as_u64()
                .filter(|&n| n < i as u64)
                .ok_or("E_EVIDENCE: measured root-first joint hierarchy")? as f64
        };
        if p.as_f64() != Some(value) {
            return Err("E_EVIDENCE: changed rig hierarchy".into());
        }
    }
    Ok(())
}
fn source(record: &Value, b: &mut Budget<'_>) -> Result<(&'static str, Vec<u8>)> {
    if let Some(wire) = record.as_str() {
        if wire.is_empty() || wire.len() > 1 << 20 {
            return Err("E_EVIDENCE: depth extent".into());
        }
        b.charge(wire.len() as u64 * 2, 0)?;
        let doc = parse(wire.as_bytes(), b)?;
        if doc["schema"] != "asterion.depth-observations/1"
            || doc["independentPartition"]["role"] != "fit"
        {
            return Err("E_EVIDENCE: depth study is not a fitting view".into());
        }
        return Ok(("application/json", wire.as_bytes().to_vec()));
    }
    exact(record, &["bytes", "codec"])?;
    let mime = match operative::field(record, "codec")? {
        "png" => "image/png",
        "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        _ => return Err("E_EVIDENCE: geometry original codec".into()),
    };
    let hex = operative::field(record, "bytes")?;
    if hex.is_empty() || hex.len() > 1 << 20 || hex.len() % 2 != 0 || !hex.is_ascii() {
        return Err("E_EVIDENCE: camera extent".into());
    }
    b.charge(hex.len() as u64 * 4, 0)?;
    let raw = (0..hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&hex[i..i + 2], 16))
        .collect::<std::result::Result<Vec<_>, _>>()?;
    Ok((mime, raw))
}

pub(super) fn observe(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<Studies> {
    let policy = &request["proposal"]["architecture"]["source"]["ownedAssets"]["initialGeometry"];
    exact(policy, &["mesh", "declaredBoundaries"])?;
    if policy["declaredBoundaries"].as_array().is_none_or(|a| {
        a.is_empty()
            || a.len() > 64
            || a.iter().any(|v| {
                v.as_str()
                    .is_none_or(|s| s.trim().is_empty() || s.len() > 2048)
            })
    }) {
        return Err("E_EVIDENCE: missing geometry limitations".into());
    }
    let wire = operative::field(policy, "mesh")?.as_bytes();
    if wire.len() > 1 << 18 {
        return Err("E_LIMIT: geometry study".into());
    }
    let mesh = parse(wire, b)?;
    exact(&mesh, &["surface", "triangles", "parents"])?;
    exact(
        &mesh["surface"],
        &[
            "coordinates",
            "uv",
            "normals",
            "material",
            "skin_weights",
            "joint",
        ],
    )?;
    let pin = hash(wire);
    let mut originals = BTreeMap::from([(pin.clone(), ("application/json", wire.to_vec()))]);
    let mut stages = BTreeMap::new();
    let plan = rows(&request["proposal"]["acquisition"], "stages")?;
    let profile = &request["proposal"]["architecture"]["source"]["geometryProfile"];
    let indices = rows(request, "samples")?;
    let authorized = super::super::super::roots(&request["authority"]["originals"])?
        .into_iter()
        .map(|d| d.to_string())
        .collect::<BTreeSet<_>>();
    if plan.len() != 8 || indices.len() != 8 || !authorized.contains(&pin) {
        return Err("E_EVIDENCE: one signed page per E03 study stage required".into());
    }
    for (i, stage) in plan.iter().enumerate() {
        let role = operative::field(stage, "entry")?;
        let name = format!("stage-{i}");
        let row = indices
            .iter()
            .find(|r| r["stage"] == name)
            .ok_or("E_EVIDENCE: missing geometry study page")?;
        let pins = rows(row, "evidence")?
            .iter()
            .map(|v| {
                v.as_str()
                    .map(str::to_string)
                    .ok_or("E_EVIDENCE: geometry original identity")
            })
            .collect::<std::result::Result<Vec<_>, _>>()?;
        if stage["corpus"] != role
            || stages.insert(role.to_owned(), pins.clone()).is_some()
            || !pins.iter().all(|sha| authorized.contains(sha))
        {
            return Err("E_EVIDENCE: unexpected geometry role or original".into());
        }
        let reserve = originals
            .values()
            .map(|(_, data)| data.len() as u64)
            .sum::<u64>()
            + (2 << 20);
        let max = b
            .limits
            .memory_bytes
            .checked_sub(reserve)
            .ok_or("E_RESOURCE_EXHAUSTED: geometry studies")?;
        b.with_memory_cap(max, |b| {
            let page = parse(&storage::read(work, row, b)?, b)?;
            if page["evidence"] != row["evidence"] || page["stage"] != name {
                return Err("E_EVIDENCE: geometry observation changed".into());
            }
            let extras = match role {
                "surface-flow" => 2,
                "surface-codec" => 0,
                _ => 1,
            };
            let views = page["geometryOriginals"]
                .as_array()
                .map(Vec::as_slice)
                .unwrap_or_default();
            if views.len() + extras != pins.len()
                || (extras > 0 && pins[views.len()] != pin)
                || matches!(
                    role,
                    "reference-reconstruction"
                        | "reference-correspondence"
                        | "surface-codec"
                        | "solid-depth-construction"
                ) == views.is_empty()
            {
                return Err("E_EVIDENCE: geometry role requires its own observations".into());
            }
            for (record, sha) in views.iter().zip(&pins) {
                let (mime, raw) = source(record, b)?;
                if (mime == "application/json") != (role == "solid-depth-construction")
                    || hash(&raw) != *sha
                    || sha == &pin
                {
                    return Err("E_EVIDENCE: geometric original substitution".into());
                }
                originals.entry(sha.clone()).or_insert((mime, raw));
            }
            let fields = &page["fields"];
            match role {
                "geometry" | "reference-reconstruction" => labels(&mesh, fields, profile, b)?,
                "surface-flow" => {
                    let source = &mesh["surface"]["material"][0];
                    let actual = rows(&fields["material"], "values")?;
                    if actual.len() != 12 {
                        return Err("E_EVIDENCE: texture material extent".into());
                    }
                    for (i, value) in actual.iter().enumerate() {
                        same(value, &source[i])?
                    }
                }
                "native-conditioning" => {
                    let joint = rows(&mesh["surface"], "joint")?;
                    let actual = rows(&fields["fields"], "values")?;
                    if actual.len() != 16 * joint.len() {
                        return Err("E_EVIDENCE: actual rig study count".into());
                    }
                    for (i, value) in actual.iter().enumerate() {
                        same(value, &joint[i / 16][i % 16])?
                    }
                }
                "reference-correspondence"
                | "native-surface"
                | "solid-depth-construction"
                | "surface-codec" => {}
                _ => return Err("E_EVIDENCE: E03 stage".into()),
            }
            Ok(())
        })?;
    }
    if stages.get("reference-correspondence") != stages.get("reference-reconstruction")
        || stages.get("surface-flow").and_then(|v| v.get(1))
            != stages.get("surface-codec").and_then(|v| v.first())
        || originals.keys().cloned().collect::<BTreeSet<_>>() != authorized
    {
        return Err("E_EVIDENCE: disjoint, missing or surplus geometry study originals".into());
    }
    Ok(Studies { originals, stages })
}
