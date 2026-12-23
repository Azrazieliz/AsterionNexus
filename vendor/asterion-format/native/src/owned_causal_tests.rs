use super::super::Grammar;
use super::*;
use std::cell::Cell;
use std::sync::atomic::Ordering;

#[derive(Default)]
struct Weights {
    reads: Cell<usize>,
    deny: bool,
}

impl ParameterSource for Weights {
    fn load(&self, name: &str, d: &Value, b: &mut Budget, c: &AtomicBool) -> Result<Tensor> {
        b.charge(1, c)?;
        self.reads.set(self.reads.get() + 1);
        if self.deny {
            return Err("E_INTEGRITY: fixture changed".into());
        }
        let shape = integers(&d["shape"])?;
        let values = (0..extent(&shape)?)
            .map(|i| ((i * 11 + name.len()) % 31) as f32 / 16. - 1.)
            .collect();
        Tensor::new(shape, values)
    }
}

fn graph() -> Value {
    json!({
        "version":1,"origin":"asterion-developed",
        "numerical_policy":"ordered-cpu-f64-accumulation-f32-storage/v1",
        "inputs":{"tokens":{"shape":[1,8]},"native":{"shape":[1,5,4]},"mask":{"shape":[1,1,1,5]}},
        "parameters":{"embedding":{"shape":[8,4]},"projection":{"shape":[4,4]},"head":{"shape":[8,4]}},
        "nodes":[
            {"id":"v","op":"embedding","inputs":["tokens","embedding"],"attrs":{},"shape":[1,8,4]},
            {"id":"p","op":"position_grid","inputs":[],"attrs":{"shape":[1,8,4],"spatial":[8]},"shape":[1,8,4]},
            {"id":"sum","op":"add","inputs":["v","p"],"attrs":{},"shape":[1,8,4]},
            {"id":"self","op":"attention","inputs":["sum","sum","sum"],"attrs":{"heads":2,"causal":true},"shape":[1,8,4]},
            {"id":"deeper","op":"attention","inputs":["self","self","sum"],"attrs":{"heads":1,"causal":true},"shape":[1,8,4]},
            {"id":"ctx","op":"linear","inputs":["native","projection"],"attrs":{},"shape":[1,5,4]},
            {"id":"cross","op":"attention","inputs":["deeper","ctx","native","mask"],"attrs":{"heads":2,"causal":false},"shape":[1,8,4]},
            {"id":"out","op":"linear","inputs":["cross","head"],"attrs":{},"shape":[1,8,8]}
        ],"outputs":{"logits":"out"}
    })
}

fn fixed() -> Result<BTreeMap<String, Tensor>> {
    Ok(BTreeMap::from([
        (
            "native".into(),
            Tensor::new(vec![1, 5, 4], (0..20).map(|i| i as f32 / 13.).collect())?,
        ),
        (
            "mask".into(),
            Tensor::new(vec![1, 1, 1, 5], vec![1., 0., 1., 0., 0.])?,
        ),
    ]))
}

#[test]
fn same_full_rows_across_forks_and_cold_prefixes() -> Result<()> {
    let p = graph();
    let ctx = fixed()?;
    let c = AtomicBool::new(false);
    let source = Weights::default();
    let mut b = Budget::new(8 << 20, 2_000_000);
    let plan = Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &source, &mut b, &c)?.unwrap();
    let dense = |tokens: &[usize]| -> Result<Tensor> {
        let mut input = ctx.clone();
        let mut padded = vec![7.; 8];
        for (i, t) in tokens.iter().enumerate() {
            padded[i] = *t as f32;
        }
        input.insert("tokens".into(), Tensor::new(vec![1, 8], padded)?);
        Ok(crate::owned_inference::execute(
            &p,
            &input,
            &Weights::default(),
            &mut Budget::new(8 << 20, 2_000_000),
            &c,
        )?
        .remove("logits")
        .unwrap())
    };
    let tokens = [1, 3, 2, 4, 0, 1, 3, 5];
    let full = dense(&tokens)?;
    let bits = |v: &[f32]| v.iter().map(|x| x.to_bits()).collect::<Vec<_>>();
    let mut parent = None;
    for i in 0..8 {
        let mut other = tokens;
        other[i] = 6;
        let (fork, _) = plan.logits(&other[..=i], parent.as_deref(), &mut b, &c)?;
        let (fresh, _) = plan.logits(&other[..=i], None, &mut b, &c)?;
        assert_eq!(bits(&fork.values), bits(&fresh.values));
        assert_eq!(
            bits(&fork.values),
            bits(&dense(&other)?.values[i * 8..i * 8 + 8])
        );
        let (row, cache) = plan.logits(&tokens[..=i], parent.as_deref(), &mut b, &c)?;
        assert_eq!(bits(&row.values), bits(&full.values[i * 8..i * 8 + 8]));
        parent = Some(cache);
    }
    assert_eq!(source.reads.get(), 3);
    assert!(plan.logits(&tokens, parent.as_deref(), &mut b, &c).is_err());
    assert!(plan.logits(&[8], None, &mut b, &c).is_err());
    c.store(true, Ordering::Relaxed);
    assert!(plan.logits(&[1], None, &mut b, &c).is_err());
    Ok(())
}

#[test]
fn no_cache_before_shape_causality_and_resource_admission() -> Result<()> {
    let ctx = fixed()?;
    let c = AtomicBool::new(false);
    let source = Weights::default();
    let mut b = Budget::new(8 << 20, 2_000_000);
    b.reserve(123)?;
    let mut p = graph();
    p["nodes"][3]["attrs"]["causal"] = json!(false);
    assert!(Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &source, &mut b, &c)?.is_none());
    assert_eq!(b.live_bytes, 123);
    p["nodes"][3]["attrs"]["causal"] = json!(true);
    p["nodes"][4]["shape"] = json!([1, 7, 4]);
    assert!(Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &source, &mut b, &c).is_err());
    assert_eq!(b.live_bytes, 123);
    let p = graph();
    let mut low = Budget::new(256 << 10, 2_000_000);
    assert!(Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &source, &mut low, &c)?.is_none());
    let mut low = Budget::new(8 << 20, 1);
    assert!(Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &source, &mut low, &c).is_err());
    assert_eq!(source.reads.get(), 0);
    let before = b.work;
    let denied = Weights {
        deny: true,
        ..Default::default()
    };
    assert!(Plan::prepare(&p, "tokens", "logits", &ctx, 8, 0, 4, &denied, &mut b, &c).is_err());
    assert_eq!(denied.reads.get(), 1);
    assert_eq!(b.live_bytes, 123);
    assert!(b.work > before);
    Ok(())
}

#[test]
fn pad_mask_suffix_is_exact_with_gaps_and_empty_rows() -> Result<()> {
    let c = AtomicBool::new(false);
    let mut b = Budget::new(8 << 20, 2_000_000);
    let x = Tensor::new(
        vec![2, 5, 4],
        (0..40).map(|i| i as f32 / 17. - 1.).collect(),
    )?;
    for mask in [vec![1., 0., 1., 0., 0.], vec![0.; 5], vec![1.; 5]] {
        let small = Tensor::new(vec![1, 1, 1, 5], mask.clone())?;
        let full = Tensor::new(vec![2, 2, 5, 5], mask.repeat(20))?;
        for causal in [false, true] {
            let attrs = json!({"heads":2,"causal":causal});
            let a = primitive("attention", &[&x, &x, &x, &small], &attrs, &mut b, &c)?;
            let z = primitive("attention", &[&x, &x, &x, &full], &attrs, &mut b, &c)?;
            assert!(a
                .values
                .iter()
                .zip(z.values)
                .all(|(l, r)| l.to_bits() == r.to_bits()));
            assert_eq!(b.live_bytes, 0);
        }
    }
    Ok(())
}

#[test]
fn split_utf8_preserves_scalar_boundaries_and_budget() -> Result<()> {
    let c = AtomicBool::new(false);
    let mut b = Budget::new(8 << 20, 2_000_000);
    let g = Grammar::new(&json!({"type":"string","maxLength":4,"minLength":1}), 64, false)?;
    let start = g.closure(BTreeSet::from([g.root.clone()]), &mut b, &c)?;
    for s in ["a", "é", "中", "🪐", "a中", "éé", "\\", "\n"] {
        let raw = serde_json::to_string(s)?;
        for i in 0..raw.len() {
            let partial = g.consume(&start, &[], &raw.as_bytes()[..i], &mut b, &c)?;
            let full = g.consume(&partial, &raw.as_bytes()[..i], &raw.as_bytes()[i..], &mut b, &c)?;
            assert!(full.contains(&Vec::new()), "split {i} of {raw:?}");
        }
    }
    for raw in [
        b"\x80".as_slice(),
        b"\xc0",
        b"\xed\xa0",
        b"\xe0\x80",
        b"\xf0\x80",
        b"\xf4\x90",
        b"a\xf0",
        b"ab\xe2",
        b"abc\xc2",
    ] {
        let partial = g.consume(&start, &[], b"\"", &mut b, &c)?;
        assert!(g.consume(&partial, b"\"", raw, &mut b, &c)?.is_empty());
    }
    assert_eq!(b.live_bytes, 0);
    Ok(())
}
