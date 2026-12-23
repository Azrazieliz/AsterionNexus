use crate::{canonical, executor::Environment, persistence::hash, Package, Result};
use serde_json::{json, Value};

pub fn proof(obj: &Value) -> Result<Value> {
    proof_with(obj,&std::sync::atomic::AtomicBool::new(false))
}
pub(crate) fn proof_with(obj:&Value,cancel:&std::sync::atomic::AtomicBool)->Result<Value>{
    if cancel.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into());}
    if obj["type"]=="theory:linear-certificate"{return crate::linear_proof::verify(obj,cancel);}
    let v = &obj["value"];
    if obj["type"] == "theory:formula" {
        let claim = &v["claim"];
        if claim["op"] == "gap" {
            return Ok(
                json!({"state":"undefined","code":"E_PROOF_OBLIGATION","reason":claim["reason"]}),
            );
        }
        if v["assumptions"].as_array().is_some_and(|a| !a.is_empty()) {
            return Ok(
                json!({"state":"undetermined","code":"E_PROOF_OBLIGATION","reason":"assumption consistency requires a solver"}),
            );
        }
        fn nonnegative(e: &Value, vars: &Value) -> bool {
            let args = e["args"].as_array();
            match e["op"].as_str() {
                Some("lit") => e["value"].as_i64().is_some_and(|v| v >= 0),
                Some("add" | "mul") => args.is_some_and(|a| {
                    a.len() == 2
                        && ((e["op"] == "mul"
                            && a[0] == a[1]
                            && a[0]["op"] == "input"
                            && a[0]["name"].as_str().is_some_and(|k| vars[k] == "int"))
                            || (nonnegative(&a[0], vars) && nonnegative(&a[1], vars)))
                }),
                _ => false,
            }
        }
        let lt = &claim["args"][0];
        let ok = claim["op"] == "not"
            && claim["args"].as_array().is_some_and(|a| a.len() == 1)
            && lt["op"] == "lt"
            && lt["args"].as_array().is_some_and(|a| {
                a.len() == 2
                    && a[1] == json!({"op":"lit","value":0})
                    && nonnegative(&a[0], &v["variables"])
            });
        return Ok(if ok {
            json!({"state":"proven","kernel":"integer-sign/1","conclusion":claim})
        } else {
            json!({"state":"undetermined","code":"E_PROOF_OBLIGATION"})
        });
    }
    if obj["type"] != "theory:derivation" {
        return Err("E_PROOF_OBLIGATION: unsupported proof object".into());
    }
    let premises = v["premises"].as_array().ok_or("E_PROOF")?;
    let mut trace: Vec<Value> = vec![];
    let steps = v["steps"].as_array().ok_or("E_PROOF")?;
    if steps.len() > 10000 {
        return Err("E_LIMIT".into());
    }
    for s in steps {
        if cancel.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into());}
        let idx = |name: &str| -> Result<usize> {
            Ok(usize::try_from(s[name].as_u64().ok_or("E_PROOF")?)?)
        };
        let fact = match s["rule"].as_str() {
            Some("premise") => premises.get(idx("index")?).ok_or("E_PROOF: premise")?,
            Some("modus_ponens") => {
                let arrow = trace.get(idx("implication")?).ok_or("E_PROOF")?;
                let a = arrow["implies"].as_array().ok_or("E_PROOF: implication")?;
                if arrow.as_object().map(|o| o.len()) != Some(1)
                    || a.len() != 2
                    || trace.get(idx("antecedent")?) != Some(&a[0])
                {
                    return Err("E_PROOF: invalid antecedent".into());
                }
                &a[1]
            }
            _ => return Err("E_PROOF: rule".into()),
        };
        trace.push(fact.clone());
    }
    if trace.last() != Some(&v["conclusion"]) {
        return Err("E_PROOF: conclusion".into());
    }
    Ok(
        json!({"state":"proven","kernel":"mp/1","trace":trace,"assumptions":premises,"conclusion":v["conclusion"]}),
    )
}
fn tensor(p: &Package, rev: &str, t: &Value, rows: usize, cols: usize) -> Result<Vec<f32>> {
    let n = rows
        .checked_mul(cols)
        .filter(|n| *n > 0 && *n <= 4_000_000)
        .ok_or("E_LIMIT: tensor")?;
    if t["dtype"] != "f32le" || t["shape"] != json!([rows, cols]) {
        return Err("E_MODEL: tensor interface".into());
    }
    let name = t["resource"].as_str().ok_or("E_MODEL")?;
    if p.manifest(rev)?["resources"][name]["size"].as_u64() != Some((n * 4) as u64) {
        return Err("E_MODEL: extent".into());
    }
    let mut raw = vec![];
    p.range(rev, name, 0, (n * 4) as u64, &mut raw)?;
    if t["sha256"] != hash(&raw) {
        return Err("E_INTEGRITY: tensor".into());
    }
    raw.chunks_exact(4)
        .map(|a| {
            let v = f32::from_le_bytes(a.try_into()?);
            if v.is_finite() {
                Ok(v)
            } else {
                Err("E_MODEL: nonfinite".into())
            }
        })
        .collect()
}
fn project(weights: &[f32], x: &[f32]) -> Vec<f32> {
    weights
        .chunks_exact(x.len())
        .map(|r| {
            r.iter()
                .zip(x)
                .map(|(a, b)| *a as f64 * *b as f64)
                .sum::<f64>() as f32
        })
        .collect()
}
pub fn infer(
    p: &Package,
    rev: &str,
    id: &str,
    cond: &Value,
    adapter: Option<&str>,
) -> Result<Value> {
    let obj = p.object(rev, id)?;
    let m = &obj["value"];
    let dim = |v: &Value| -> Result<usize> {
        Ok(v.as_u64()
            .filter(|n| *n > 0 && *n <= 4_000_000)
            .ok_or("E_MODEL: dimension")? as usize)
    };
    let (rows, cols) = (dim(&m["shape"][0])?, dim(&m["shape"][1])?);
    if obj["type"] != "model:linear"
        || m["abi"] != "dense-linear/f32-v1"
        || cond["interface"] != m["conditioning"]
    {
        return Err("E_MODEL: receiver".into());
    }
    let values = cond["values"].as_array().ok_or("E_MODEL")?;
    if values.len() != cols {
        return Err("E_MODEL: conditioning extent".into());
    }
    let x = values
        .iter()
        .map(|a| {
            a.as_f64()
                .map(|n| n as f32)
                .filter(|n| n.is_finite())
                .ok_or("E_MODEL")
        })
        .collect::<std::result::Result<Vec<_>, _>>()?;
    let mut y = project(&tensor(p, rev, &m["weight"], rows, cols)?, &x);
    if let Some(ad) = adapter {
        let o = p.object(rev, ad)?;
        let a = &o["value"];
        let rank = dim(&a["rank"])?;
        if o["type"] != "model:lora"
            || a["abi"] != m["abi"]
            || a["base"] != hash(canonical(&obj)?.as_bytes())
            || rank > rows.min(cols)
        {
            return Err("E_MODEL: adapter mismatch".into());
        }
        let delta = project(
            &tensor(p, rev, &a["B"], rows, rank)?,
            &project(&tensor(p, rev, &a["A"], rank, cols)?, &x),
        );
        let scale = a["alpha"].as_i64().ok_or("E_MODEL")? as f64 / rank as f64;
        for (v, d) in y.iter_mut().zip(delta) {
            *v = (*v as f64 + d as f64 * scale) as f32;
        }
    }
    if !y.iter().all(|n| n.is_finite()) {
        return Err("E_MODEL: nonfinite result".into());
    }
    Ok(
        json!({"values":y,"shape":[rows],"interface":m["output"],"dtype":"f32le","modelRevision":rev,"backend":m["abi"],"adapter":adapter}),
    )
}

pub fn simulate(env: &Environment, address: &str, ticks: u32) -> Result<Value> {
    simulate_with(env,address,ticks,&std::sync::atomic::AtomicBool::new(false))
}
pub(crate) fn simulate_with(env:&Environment,address:&str,ticks:u32,cancel:&std::sync::atomic::AtomicBool)->Result<Value>{
    let o = env.inspect(address)?;
    let v = &o["value"];
    if o["type"] != "simulation:system"
        || u64::from(ticks) > v["maxTicks"].as_u64().unwrap_or(0).min(4096)
    {
        return Err("E_LIMIT: simulation horizon".into());
    }
    let mut state = v["initial"].clone();
    let mut history = vec![state.clone()];
    let mut bytes = canonical(&state)?.len();
    let mut steps = 0;
    for t in 0..ticks {
        let r = env.run_with(
            v["transition"].as_str().ok_or("E_OPERATOR")?,
            &json!({"state":state,"tick":t}),
            t,false,cancel,
        )?;
        state = r["result"].clone();
        bytes += canonical(&state)?.len();
        steps += r["steps"].as_u64().unwrap_or(0);
        if bytes > 32 << 20 || steps > 2_000_000 {
            return Err("E_LIMIT: simulation budget".into());
        }
        history.push(state.clone());
    }
    Ok(json!({"state":state,"history":history,"tick":ticks,"steps":steps,"system":address}))
}
type Mat = [i64; 12];
const ID: Mat = [1000, 0, 0, 0, 0, 1000, 0, 0, 0, 0, 1000, 0];
fn mat(v: &Value) -> Result<Mat> {
    let a: Mat = serde_json::from_value(v.clone())?;
    if a.iter().any(|x| x.unsigned_abs() > 100_000_000) {
        return Err("E_TYPE: matrix".into());
    }
    Ok(a)
}
fn compose(a: &Mat, b: &Mat) -> Result<Mat> {
    let mut out = [0; 12];
    for r in 0..3 {
        for c in 0..4 {
            out[r * 4 + c] = (0..3)
                .map(|i| a[r * 4 + i] * b[4 * i + c])
                .sum::<i64>()
                .div_euclid(1000)
                + if c == 3 { a[4 * r + 3] } else { 0 };
        }
    }
    if out.iter().any(|x| x.unsigned_abs() > 100_000_000) {
        return Err("E_LIMIT: matrix".into());
    }
    Ok(out)
}
pub fn pose(env: &Environment, address: &str, tick: u32) -> Result<Value> {
    let o = env.inspect(address)?;
    if o["type"] != "motion:rig" {
        return Err("E_TYPE: rig".into());
    }
    let v = &o["value"];
    let owner = address.split_once('/').ok_or("E_SCOPE")?.0;
    let mesh = env.resolve(owner, v["mesh"].as_str().ok_or("E_BINDING")?)?;
    if mesh["type"] != "geometry:skin" {
        return Err("E_TYPE: mesh".into());
    }
    let m = &mesh["value"];
    let bones = v["bones"].as_array().ok_or("E_TYPE")?;
    let frame = v["frames"][tick as usize].as_array().ok_or("E_RANGE")?;
    if bones.is_empty() || bones.len() > 256 || bones.len() != frame.len() {
        return Err("E_BINDING".into());
    }
    let mut world = vec![];
    let mut skin = vec![];
    for (i, b) in bones.iter().enumerate() {
        let parent = b["parent"].as_i64().ok_or("E_BINDING")?;
        if parent < -1 || parent >= i as i64 {
            return Err("E_BINDING: hierarchy".into());
        }
        let w = compose(
            if parent < 0 {
                &ID
            } else {
                &world[parent as usize]
            },
            &mat(&frame[i])?,
        )?;
        skin.push(compose(&w, &mat(&b["inverseBind"])?)?);
        world.push(w);
    }
    let vertices = m["vertices"].as_array().ok_or("E_TYPE")?;
    let weights = m["weights"].as_array().ok_or("E_TYPE")?;
    if vertices.len() != weights.len() || vertices.len() > 200000 {
        return Err("E_LIMIT".into());
    }
    let mut positions = vec![];
    for (v, w) in vertices.iter().zip(weights) {
        let p: [i64; 3] = serde_json::from_value(v.clone())?;
        if p.iter().any(|x| x.unsigned_abs() > 10_000_000) {
            return Err("E_LIMIT".into());
        }
        let links = w.as_array().ok_or("E_BINDING")?;
        if links.len() > 8 {
            return Err("E_LIMIT".into());
        }
        let mut sum = 0;
        let mut xyz = [0i128; 3];
        for link in links {
            let [idx, weight]: [usize; 2] = serde_json::from_value(link.clone())?;
            if weight == 0 || weight > 1000 {
                return Err("E_BINDING".into());
            }
            sum += weight;
            let a = skin.get(idx).ok_or("E_BINDING")?;
            for r in 0..3 {
                xyz[r] += weight as i128
                    * ((0..3)
                        .map(|k| a[4 * r + k] as i128 * p[k] as i128)
                        .sum::<i128>()
                        + a[r * 4 + 3] as i128 * 1000);
            }
        }
        if sum != 1000 {
            return Err("E_BINDING: skin weights".into());
        }
        positions.push(xyz.map(|x| x.div_euclid(1_000_000) as i64));
    }
    let faces = m["faces"]
        .as_array()
        .filter(|f| f.len() <= 200000)
        .ok_or("E_LIMIT: skin faces")?;
    for face in faces {
        let tri: [usize; 3] = serde_json::from_value(face.clone())?;
        if tri.iter().any(|i| *i >= positions.len()) {
            return Err("E_TYPE: face index".into());
        }
    }
    Ok(
        json!({"vertices":positions,"faces":m["faces"],"materials":m["materials"],"joints":world,"tick":tick,"source":address}),
    )
}
