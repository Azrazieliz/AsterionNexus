//! Invocation-local acceleration for strictly causal, row-separable file graphs.
//! Only the last occupied row is observed by the beam search. A causal row
//! needs the previous K/V rows, never future PAD values. Its fixed projections,
//! authenticated weights and full position grid are invariant across beams.
//! No cache key, hidden state or parameter survives the enclosing invocation.
use crate::{
    owned_inference::{
        extent, integers, primitive, primitive_shape_only, Budget, ParameterSource, ReadyGraph,
        Tensor,
    },
    Result,
};
use serde_json::{json, Value};
use std::{
    collections::{BTreeMap, BTreeSet},
    rc::Rc,
    sync::atomic::AtomicBool,
};

#[derive(PartialEq, Eq, Clone, Copy)]
enum Axis {
    Fixed,
    Token,
    Rows,
}

enum Eval {
    Once,
    Position,
    Row,
    // At row t the K/V slice ends at t. Every column in that slice
    // is visible; a second, local row-zero causal mask would be wrong.
    Causal(Value),
}

struct Step<'a> {
    id: &'a str,
    op: &'a str,
    edges: Vec<&'a str>,
    attrs: &'a Value,
    width: usize,
    eval: Eval,
}

#[derive(Default)]
pub(super) struct Prefix {
    len: usize,
    kv: Vec<Tensor>,
}

pub(super) struct Plan<'a> {
    token: &'a str,
    output: &'a str,
    fixed: BTreeMap<&'a str, Tensor>,
    steps: Vec<Step<'a>>,
    capacity: usize,
    min_vocab: usize,
}

fn memory(total: &mut u64, elements: usize, copies: u64) -> Result<()> {
    let extra = (elements as u64)
        .checked_mul(4)
        .and_then(|n| n.checked_add(512))
        .and_then(|n| n.checked_mul(copies))
        .ok_or("E_LIMIT: causal workspace")?;
    *total = total
        .checked_add(extra)
        .ok_or("E_LIMIT: causal workspace")?;
    Ok(())
}

impl<'a> Plan<'a> {
    /// Prove prefix independence on the *original* full graph before reading
    /// any parameter. Decline other topologies, device routes and plans that
    /// compete with streaming storage. Never retry a failed parameter read.
    pub(super) fn prepare(
        program: &'a Value,
        token: &'a str,
        logits: &str,
        fixed: &'a BTreeMap<String, Tensor>,
        capacity: usize,
        pad: usize,
        beam_width: usize,
        source: &dyn ParameterSource,
        b: &mut Budget,
        c: &AtomicBool,
    ) -> Result<Option<Self>> {
        let baseline = b.live_bytes;
        let plan = Self::admit(
            program, token, logits, fixed, capacity, pad, beam_width, source, b, c,
        );
        if !matches!(plan, Ok(Some(_))) {
            b.live_bytes = baseline;
        }
        plan
    }

    fn admit(
        program: &'a Value,
        token: &'a str,
        logits: &str,
        fixed: &'a BTreeMap<String, Tensor>,
        capacity: usize,
        pad: usize,
        beam_width: usize,
        source: &dyn ParameterSource,
        b: &mut Budget,
        c: &AtomicBool,
    ) -> Result<Option<Self>> {
        if program["version"] != 1
            || program["origin"] != "asterion-developed"
            || program["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1"
            || fixed.contains_key(token)
            || capacity < 2
        {
            return Ok(None);
        }
        let nodes = program["nodes"]
            .as_array()
            .ok_or("E_MODEL: decoder nodes")?;
        let inputs = program["inputs"]
            .as_object()
            .ok_or("E_MODEL: decoder inputs")?;
        let params = program["parameters"]
            .as_object()
            .ok_or("E_MODEL: decoder parameters")?;
        let outputs = program["outputs"]
            .as_object()
            .ok_or("E_MODEL: decoder outputs")?;
        if inputs.len() != fixed.len() + 1
            || outputs.len() != 1
            || params.keys().any(|k| inputs.contains_key(k))
        {
            return Ok(None);
        }
        let output = outputs
            .get(logits)
            .and_then(Value::as_str)
            .ok_or("E_MODEL: decoder output")?;
        let room = b.max_bytes.saturating_sub(b.live_bytes);
        let records = crate::native_program::value_bytes(program, b.max_bytes, 0)?;
        let metadata = records
            .checked_mul(2)
            .and_then(|n| {
                n.checked_add(
                    ((nodes.len() + inputs.len() + params.len()) as u64).checked_mul(2048)?,
                )
            })
            .ok_or("E_LIMIT: causal plan")?;
        if metadata > room / 8 {
            return Ok(None);
        }
        b.reserve(metadata)?;
        b.charge(records.div_ceil(16) + 1, c)?;
        // Includes unreferenced nodes, duplicate identities and forward edges.
        b.with_live_scope(|b| ReadyGraph::new(nodes, inputs, params, b, c).map(drop))?;
        let mut layout = BTreeMap::new();
        let mut need = 0u64;
        for (name, desc) in inputs {
            let shape = integers(&desc["shape"])?;
            if name == token {
                if shape != [1, capacity] {
                    return Err("E_MODEL: decoder capacity".into());
                }
                layout.insert(name.as_str(), (Axis::Token, shape));
            } else {
                let t = fixed.get(name).ok_or("E_MODEL: fixed context absent")?;
                if t.shape != shape {
                    return Err("E_MODEL: native input shape".into());
                }
                memory(&mut need, t.values.len(), 1)?;
                layout.insert(name.as_str(), (Axis::Fixed, shape));
            }
        }
        for (name, desc) in params {
            let shape = integers(&desc["shape"])?;
            memory(&mut need, extent(&shape)?, 1)?;
            layout.insert(name.as_str(), (Axis::Fixed, shape));
        }
        let mut steps = Vec::with_capacity(nodes.len());
        let mut referenced = BTreeSet::new();
        let mut min_vocab = usize::MAX;
        let mut found_causal = false;
        for node in nodes {
            let op = node["op"].as_str().ok_or("E_MODEL: decoder op")?;
            if b.acceleration.has_device_route(op, "forward") {
                return Ok(None);
            }
            let id = node["id"].as_str().ok_or("E_MODEL: decoder id")?;
            let attrs = &node["attrs"];
            let edges = node["inputs"]
                .as_array()
                .ok_or("E_MODEL: decoder edges")?
                .iter()
                .map(|edge| edge.as_str().ok_or("E_MODEL: decoder edge"))
                .collect::<std::result::Result<Vec<_>, _>>()?;
            referenced.extend(edges.iter().copied());
            let axes = edges.iter().map(|name| layout[name].0).collect::<Vec<_>>();
            let shapes = edges
                .iter()
                .map(|name| layout[name].1.as_slice())
                .collect::<Vec<_>>();
            let shape = primitive_shape_only(op, &shapes, attrs)?;
            if shape != integers(&node["shape"])? {
                return Err("E_MODEL: typed causal shape".into());
            }
            use Axis::*;
            let eval = match (op, axes.as_slice()) {
                ("position_grid", []) => Eval::Position,
                ("embedding", [Token, Fixed]) => {
                    min_vocab = min_vocab.min(shapes[1][0]);
                    Eval::Row
                }
                ("linear", [Fixed, Fixed]) => Eval::Once,
                ("rms_norm" | "linear", [Rows, Fixed]) | ("silu", [Rows]) => Eval::Row,
                ("add" | "mul", [Rows, Rows]) if shapes[0] == shapes[1] => Eval::Row,
                ("attention", [Rows, Fixed, Fixed] | [Rows, Fixed, Fixed, Fixed])
                    if attrs["causal"] == false
                        && (edges.len() == 3 || shapes[3] == [1, 1, 1, shapes[1][1]]) =>
                {
                    Eval::Row
                }
                ("attention", [Rows, Rows, Rows]) if attrs["causal"] == true => {
                    // Both frontiers can be alive together. A fork shares its
                    // immutable parent; only surviving children append K/V.
                    let copies = (beam_width as u64)
                        .checked_mul(2)
                        .and_then(|n| n.checked_add(1))
                        .and_then(|n| n.checked_mul(2))
                        .ok_or("E_LIMIT: causal beam frontiers")?;
                    memory(&mut need, extent(&shape)?, copies)?;
                    found_causal = true;
                    Eval::Causal(json!({"heads":attrs["heads"],"causal":false}))
                }
                _ => return Ok(None),
            };
            let axis = if matches!(eval, Eval::Once) {
                Fixed
            } else {
                Rows
            };
            if axis == Rows && (shape.len() != 3 || shape[..2] != [1, capacity]) {
                return Ok(None);
            }
            let width = *shape.last().ok_or("E_MODEL: decoder width")?;
            if matches!(eval, Eval::Once | Eval::Position) {
                memory(&mut need, extent(&shape)?, 1)?;
            }
            // One live row per node; logits from warm-up rows never pile up.
            memory(&mut need, width, 2)?;
            layout.insert(id, (axis, shape));
            steps.push(Step {
                id,
                op,
                edges,
                attrs,
                width,
                eval,
            });
        }
        if !found_causal
            || params
                .keys()
                .any(|name| !referenced.contains(name.as_str()))
            || min_vocab == usize::MAX
            || pad >= min_vocab
            || !layout
                .get(output)
                .is_some_and(|(axis, _)| *axis == Axis::Rows)
            || need > room / 4
            || b.max_bytes
                .saturating_sub(b.live_bytes)
                .saturating_sub(need)
                < (1 << 20)
        {
            return Ok(None);
        }
        b.reserve(need)?;
        let mut store = BTreeMap::new();
        for (name, t) in fixed {
            b.charge(t.values.len() as u64, c)?;
            store.insert(name.as_str(), t.clone());
        }
        for (name, desc) in params {
            b.charge(1, c)?;
            let t = source.load(name, desc, b, c)?;
            if t.shape != layout[name.as_str()].1 {
                return Err("E_MODEL: causal parameter shape".into());
            }
            store.insert(name.as_str(), t);
        }
        for s in &steps {
            if matches!(s.eval, Eval::Once | Eval::Position) {
                let args = s.edges.iter().map(|id| &store[id]).collect::<Vec<_>>();
                let t = primitive(s.op, &args, s.attrs, b, c)?;
                if t.shape != layout[s.id].1 {
                    return Err("E_MODEL: fixed decoder projection".into());
                }
                b.charge(t.values.len() as u64, c)?;
                store.insert(s.id, t);
            }
        }
        Ok(Some(Self {
            token,
            output,
            fixed: store,
            steps,
            capacity,
            min_vocab,
        }))
    }

    fn row(
        &self,
        token: usize,
        prior: &Prefix,
        b: &mut Budget,
        c: &AtomicBool,
    ) -> Result<(Tensor, Prefix)> {
        if token > 16_777_216 || token >= self.min_vocab || prior.len >= self.capacity {
            return Err("E_MODEL: causal prefix index".into());
        }
        let mut now = Prefix {
            len: prior.len + 1,
            kv: Vec::new(),
        };
        let mut rows = BTreeMap::from([(self.token, Tensor::new(vec![1, 1], vec![token as f32])?)]);
        for s in &self.steps {
            b.charge(1 + s.width as u64, c)?;
            let value = match &s.eval {
                Eval::Once => continue,
                Eval::Position => {
                    let start = prior.len * s.width;
                    Tensor::new(
                        vec![1, 1, s.width],
                        self.fixed[s.id].values[start..start + s.width].to_vec(),
                    )?
                }
                Eval::Causal(attrs) => {
                    let index = now.kv.len();
                    for name in &s.edges[1..3] {
                        let n = now
                            .len
                            .checked_mul(s.width)
                            .ok_or("E_LIMIT: causal projection")?;
                        b.charge(n as u64, c)?;
                        let mut v = Vec::new();
                        v.try_reserve_exact(n)?;
                        if prior.len != 0 {
                            v.extend_from_slice(
                                &prior
                                    .kv
                                    .get(now.kv.len())
                                    .ok_or("E_INVARIANT: causal cache")?
                                    .values,
                            );
                        }
                        v.extend_from_slice(&rows[name].values);
                        now.kv.push(Tensor::new(vec![1, now.len, s.width], v)?);
                    }
                    primitive(
                        s.op,
                        &[&rows[s.edges[0]], &now.kv[index], &now.kv[index + 1]],
                        attrs,
                        b,
                        c,
                    )?
                }
                Eval::Row => {
                    let args = s
                        .edges
                        .iter()
                        .map(|name| {
                            rows.get(name)
                                .or_else(|| self.fixed.get(name))
                                .ok_or("E_INVARIANT: causal input")
                        })
                        .collect::<std::result::Result<Vec<_>, _>>()?;
                    primitive(s.op, &args, s.attrs, b, c)?
                }
            };
            if value.shape != [1, 1, s.width] {
                return Err("E_MODEL: causal row shape".into());
            }
            rows.insert(s.id, value);
        }
        Ok((
            rows.remove(self.output)
                .ok_or("E_INVARIANT: causal logits")?,
            now,
        ))
    }

    pub(super) fn logits(
        &self,
        tokens: &[usize],
        parent: Option<&Prefix>,
        b: &mut Budget,
        c: &AtomicBool,
    ) -> Result<(Tensor, Rc<Prefix>)> {
        let (&last, warmup) = tokens.split_last().ok_or("E_MODEL: empty decoder prefix")?;
        let mut seed = Prefix::default();
        let prior = if let Some(history) = parent {
            if history.len != warmup.len() {
                return Err("E_INVARIANT: causal lineage length".into());
            }
            history
        } else {
            for &token in warmup {
                seed = self.row(token, &seed, b, c)?.1;
            }
            &seed
        };
        let (logits, next) = self.row(last, prior, b, c)?;
        Ok((logits, Rc::new(next)))
    }
}

#[cfg(test)]
#[path = "owned_causal_tests.rs"]
mod tests;
