//! Safe-integer core evaluator over verified snapshots. Unsupported domain components fail closed.
use super::{canonical, execution_budget::ExecutionBudget, Package, Result};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicBool, Ordering};

struct Source<'a> {
    pkg: &'a Package,
    rev: String,
    manifest: Value,
}
pub struct Environment<'a> {
    root: String,
    active: BTreeMap<String, Source<'a>>,
}
fn text(v: &Value) -> Result<&str> {
    v.as_str().ok_or_else(|| "E_TYPE: expected string".into())
}
fn array(v: &Value) -> Result<&Vec<Value>> {
    v.as_array().ok_or_else(|| "E_TYPE: expected list".into())
}
fn record(v: &Value) -> Result<&Map<String, Value>> {
    v.as_object()
        .ok_or_else(|| "E_TYPE: expected record".into())
}
fn int(v: &Value) -> Result<i64> {
    let n = v.as_i64().ok_or("E_TYPE: expected integer")?;
    if n.unsigned_abs() > 9_007_199_254_740_991 {
        return Err("E_TYPE: unsafe integer".into());
    }
    Ok(n)
}
fn boolean(v: &Value) -> Result<bool> {
    v.as_bool().ok_or_else(|| "E_TYPE: expected boolean".into())
}
fn matches(v: &Value, t: &str) -> bool {
    match t {
        "int" => int(v).is_ok(),
        "bool" => v.is_boolean(),
        "string" => v.is_string(),
        "record" => v.is_object(),
        "list" => v.is_array(),
        "json" => true,
        _ => false,
    }
}
fn lookup<'a>(v: &'a Value, k: &Value) -> Result<&'a Value> {
    let result = if let Some(s) = k.as_str() {
        v.get(s)
    } else {
        v.get(usize::try_from(int(k)?)?)
    };
    result.ok_or_else(|| "E_DEFINITION: missing field".into())
}
impl<'a> Environment<'a> {
    pub fn new(root: &'a Package, dependencies: &'a [Package]) -> Result<Self> {
        Self::at(root, dependencies, &root.head("main")?)
    }
    pub fn at(root: &'a Package, dependencies: &'a [Package], revision: &str) -> Result<Self> {
        let rev = revision.to_string();
        let id = text(&root.manifest(&rev)?["id"])?.to_owned();
        let mut env = Self {
            root: id.clone(),
            active: BTreeMap::new(),
        };
        let mut supplied = BTreeMap::new();
        for p in std::iter::once(root).chain(dependencies.iter()) {
            let pin = if std::ptr::eq(p, root) {
                rev.clone()
            } else {
                p.head("main")?
            };
            let name = text(&p.manifest(&pin)?["id"])?.to_owned();
            if supplied.insert(name, (p, pin)).is_some() {
                return Err("E_COLLISION: duplicate package".into());
            }
        }
        env.visit(root, &id, &rev, &supplied, &mut BTreeSet::new())?;
        Ok(env)
    }
    fn visit(
        &mut self,
        p: &'a Package,
        id: &str,
        rev: &str,
        supplied: &BTreeMap<String, (&'a Package, String)>,
        path: &mut BTreeSet<String>,
    ) -> Result<()> {
        if path.contains(id) || path.len() >= 96 {
            return Err("E_DEP: cyclic or excessive import depth".into());
        }
        if let Some(existing) = self.active.get(id) {
            if existing.rev != rev {
                return Err("E_CONFLICT: incompatible pins".into());
            }
            return Ok(());
        }
        let m = p.manifest(rev)?;
        if text(&m["id"])? != id {
            return Err("E_INTEGRITY: namespace mismatch".into());
        }
        path.insert(id.to_string());
        for (name, pin) in record(&m["dependencies"])? {
            let key = text(pin)?;
            if let Some((other, _)) = supplied.get(name) {
                // A supplied package may have evolved; use the exact declared historical
                // snapshot if still present, never its newer head implicitly.
                if !other.manifest(key).is_ok_and(|m|m["id"]==*name) {
                    return Err("E_INTEGRITY: dependency pin mismatch".into());
                }
                self.visit(other, name, key, supplied, path)?;
            } else if &m["embedded"][name] == pin {
                self.visit(p, name, key, supplied, path)?;
            }
        }
        path.remove(id);
        self.active.insert(
            id.to_owned(),
            Source {
                pkg: p,
                rev: rev.to_owned(),
                manifest: m,
            },
        );
        Ok(())
    }
    pub fn root_id(&self) -> &str {
        &self.root
    }
    pub fn snapshot(&self, id: &str) -> Result<(&'a Package, &str, &Value)> {
        let s = self.active.get(id).ok_or("E_DEP: inactive package")?;
        Ok((s.pkg, &s.rev, &s.manifest))
    }
    pub fn inspect(&self, address: &str) -> Result<Value> {
        let (owner, id) = address.split_once('/').ok_or("E_DEFINITION")?;
        let (p, r, _) = self.snapshot(owner)?;
        p.object(r, id)
    }
    fn raw(&self, caller: &str, target: &str) -> Result<Value> {
        let (owner, id) = target
            .split_once('/')
            .ok_or("E_DEFINITION: invalid address")?;
        let p = self.active.get(owner).ok_or("E_DEP: missing package")?;
        if caller != owner
            && self.snapshot(caller)?.2["dependencies"][owner].as_str() != Some(p.rev.as_str())
        {
            return Err("E_SCOPE: undeclared or incompatible import".into());
        }
        p.pkg.object(&p.rev, id)
    }
    fn check_type(&self, owner: &str, o: &Value, expected: Option<&str>) -> Result<bool> {
        let Some(schema) = o.get("schema") else {
            return Ok(expected.is_none_or(|t| o["type"] == t));
        };
        let schema = text(schema)?;
        let mut stack = vec![(owner.to_string(), schema.to_string(), false)];
        let mut active = BTreeSet::new();
        let mut visited = BTreeSet::new();
        let mut names = BTreeSet::new();
        let mut fields = BTreeMap::new();
        let mut edges = 0;
        while let Some((caller, address, exit)) = stack.pop() {
            if exit {
                active.remove(&address);
                visited.insert(address);
                continue;
            }
            // Check visibility even when encountering an already visited declaration.
            let decl = self.raw(&caller, &address)?;
            if visited.contains(&address) {
                continue;
            }
            if !active.insert(address.clone()) {
                return Err("E_CONTRADICTION: cyclic type inheritance".into());
            }
            if visited.len() + active.len() > 128 {
                return Err("E_LIMIT: type traversal".into());
            }
            if decl["type"] != "schema:type" {
                return Err("E_TYPE: declaration".into());
            }
            let v = &decl["value"];
            let name = text(&v["name"])?;
            if address == schema && o["type"] != name {
                return Err("E_TYPE: declared type mismatch".into());
            }
            names.insert(name.to_string());
            if let Some(fs) = v.get("fields") {
                for (k, spec) in record(fs)? {
                    if fields
                        .insert(k.clone(), spec.clone())
                        .is_some_and(|prior| prior != *spec)
                    {
                        return Err("E_CONTRADICTION: incompatible inherited field".into());
                    }
                }
            }
            let here = address.split_once('/').ok_or("E_SCOPE")?.0.to_string();
            stack.push((caller, address, true));
            if let Some(parents) = v.get("parents") {
                for parent in array(parents)? {
                    edges += 1;
                    if edges > 512 {
                        return Err("E_LIMIT: type edges".into());
                    }
                    stack.push((here.clone(), text(parent)?.into(), false));
                }
            }
        }
        for (k, spec) in fields {
            let Some(value) = record(&o["value"])?.get(&k) else {
                if spec.get("required") == Some(&Value::Bool(false)) {
                    continue;
                }
                return Err(format!("E_DEFINITION: missing field {k}").into());
            };
            if !matches(value, text(&spec["type"])?)
                || spec
                    .get("unit")
                    .is_some_and(|u| o["units"].get(&k) != Some(u))
            {
                return Err(format!("E_TYPE: property {k}").into());
            }
        }
        Ok(expected.is_none_or(|t| names.contains(t)))
    }
    pub fn resolve(&self, caller: &str, target: &str) -> Result<Value> {
        let o = self.raw(caller, target)?;
        self.check_type(target.split_once('/').ok_or("E_SCOPE")?.0, &o, None)?;
        Ok(o)
    }
    pub(crate) fn validate_object(&self, address: &str) -> Result<Value> {
        let owner = address.split_once('/').ok_or("E_SCOPE")?.0;
        let object = self.resolve(self.root_id(), address)?;
        for r in array(&object["refs"])? {
            let target = text(&r["target"])?;
            let other = self.resolve(owner, target)?;
            if !self.check_type(target.split_once('/').ok_or("E_SCOPE")?.0, &other, Some(text(&r["type"])?))? {
                return Err(format!("E_TYPE: relationship {address} -> {target}").into());
            }
        }
        Ok(object)
    }
    pub fn run(&self, entry: &str, inputs: &Value, seed: u32) -> Result<Value> {
        self.run_with(entry, inputs, seed, false, &AtomicBool::new(false))
    }
    pub fn run_with(
        &self,
        entry: &str,
        inputs: &Value,
        seed: u32,
        wasm: bool,
        cancel: &AtomicBool,
    ) -> Result<Value> {
        self.run_budget(entry,inputs,seed,wasm,cancel,&ExecutionBudget::default())
    }
    pub fn run_budget(
        &self,
        entry:&str,
        inputs:&Value,
        seed:u32,
        wasm:bool,
        cancel:&AtomicBool,
        budget:&ExecutionBudget,
    )->Result<Value> {
        let (owner, id) = entry.split_once('/').ok_or("E_SCOPE")?;
        if owner != self.root
            || !array(&self.active[owner].manifest["entrypoints"])?
                .iter()
                .any(|e| e.as_str() == Some(id))
        {
            return Err("E_SCOPE: root entrypoint required".into());
        }
        self.run_export_budget(&self.root,entry,inputs,seed,wasm,cancel,budget)
    }
    /// Explicit typed invocation of a directly imported exported operation.
    /// This grants no transitive read authority: all subsequent reads/calls
    /// continue to use the defining package's exact dependency declarations.
    pub fn run_export_budget(
        &self,caller:&str,entry:&str,inputs:&Value,seed:u32,wasm:bool,
        cancel:&AtomicBool,budget:&ExecutionBudget,
    )->Result<Value> {
        self.run_export_remaining(caller,entry,inputs,seed,wasm,cancel,budget,budget.max_steps)
    }
    /// Apply a containing operation's remaining step allowance without changing
    /// the recorded per-operation configuration or historical successful receipts.
    pub(crate) fn run_export_remaining(
        &self,caller:&str,entry:&str,inputs:&Value,seed:u32,wasm:bool,
        cancel:&AtomicBool,budget:&ExecutionBudget,remaining_steps:u32,
    )->Result<Value> {
        let (owner,id)=entry.split_once('/').ok_or("E_SCOPE")?;
        self.snapshot(caller)?;
        self.raw(caller,entry)?;
        if !array(&self.snapshot(owner)?.2["entrypoints"])?
            .iter().any(|e|e.as_str()==Some(id)) {
            return Err("E_SCOPE: exported entrypoint required".into());
        }
        let mut e = Evaluation {
            env: self,
            steps: 0,
            bytes: budget.max_value_bytes,
            rng: seed,
            wasm,
            cancel,
            trace: vec![],
            budget,
            step_ceiling: remaining_steps.min(budget.max_steps),
        };
        let result = e.call(caller, entry, inputs, 0)?;
        let deps: BTreeMap<_, _> = self.active.iter().map(|(k, p)| (k, &p.rev)).collect();
        // Preserve the established cross-language receipt for unchanged
        // defaults; negotiated settings are explicit additive evidence.
        let mut configuration=json!({"maxSteps":budget.max_steps,"maxBytes":budget.max_value_bytes,
            "grants":if wasm{vec!["compute.wasm"]}else{vec![]}});
        if *budget!=ExecutionBudget::default(){
            configuration["maxDepth"]=json!(budget.max_depth);
            configuration["wasm"]=budget.wasm.describe();
        }
        Ok(
            json!({"version":2,"entrypoint":entry,"inputs":inputs,"result":result,"seed":seed,"numeric":"safe-int-v1","steps":e.steps,
                 "trace":e.trace,"dependencies":deps,"configuration":configuration}),
        )
    }
}
struct Evaluation<'a, 'b> {
    env: &'a Environment<'b>,
    wasm: bool,
    cancel: &'a AtomicBool,
    steps: u32,
    bytes: usize,
    rng: u32,
    trace: Vec<Value>,
    budget: &'a ExecutionBudget,
    step_ceiling: u32,
}
impl Evaluation<'_, '_> {
    fn charge(&mut self, depth: usize) -> Result<()> {
        if self.cancel.load(Ordering::Relaxed) {
            return Err("E_CANCELLED".into());
        }
        self.steps = self.steps.checked_add(1).ok_or("E_LIMIT: execution steps")?;
        if self.steps > self.step_ceiling || depth > self.budget.max_depth {
            return Err("E_LIMIT: execution budget".into());
        }
        Ok(())
    }
    fn measure(&mut self, x: &Value) -> Result<Value> {
        self.bytes = self
            .bytes
            .checked_sub(canonical(x)?.len())
            .ok_or("E_LIMIT: value budget")?;
        Ok(x.clone())
    }
    fn call(&mut self, caller: &str, target: &str, inputs: &Value, depth: usize) -> Result<Value> {
        self.charge(depth)?;
        let o = self.env.resolve(caller, target)?;
        let (owner, _) = target.split_once('/').ok_or("E_SCOPE")?;
        if !["core:operator", "component:wasm"].contains(&text(&o["type"])?) {
            return Err("E_COMPONENT: native core operator required".into());
        }
        for r in array(&o["refs"])? {
            let t = self.env.resolve(owner, text(&r["target"])?)?;
            if !self.env.check_type(
                text(&r["target"])?.split_once('/').ok_or("E_SCOPE")?.0,
                &t,
                Some(text(&r["type"])?),
            )? {
                return Err("E_TYPE: relationship mismatch".into());
            }
        }
        self.measure(inputs)?;
        let v = &o["value"];
        let params = record(inputs)?;
        let types = record(&v["inputs"])?;
        if !params.keys().eq(types.keys())
            || !types
                .iter()
                .all(|(k, t)| t.as_str().is_some_and(|typ| matches(&params[k], typ)))
        {
            return Err("E_TYPE: call inputs".into());
        }
        self.trace.push(json!({"enter":target}));
        for assertion in v
            .get("requires")
            .map(array)
            .transpose()?
            .into_iter()
            .flatten()
        {
            if !boolean(&self.eval(assertion, inputs, owner, depth + 1)?)? {
                return Err("E_CONSTRAINT: precondition".into());
            }
        }
        let result = if o["type"] == "component:wasm" {
            if !self.wasm {
                return Err("E_PERMISSION: compute.wasm requires explicit host grant".into());
            }
            let (p, r, _) = self.env.snapshot(owner)?;
            let (out, receipt) = crate::component::run_budget(p, r, v, inputs, self.cancel, &self.budget.wasm)?;
            self.trace.push(receipt);
            out
        } else {
            self.eval(&v["body"], inputs, owner, depth + 1)?
        };
        if !matches(&result, text(&v["output"])?) {
            return Err("E_TYPE: output".into());
        }
        let mut post = inputs.clone();
        post["result"] = result.clone();
        for assertion in v
            .get("ensures")
            .map(array)
            .transpose()?
            .into_iter()
            .flatten()
        {
            if !boolean(&self.eval(assertion, &post, owner, depth + 1)?)? {
                return Err("E_CONSTRAINT: postcondition".into());
            }
        }
        self.trace.push(json!({"exit":target}));
        self.measure(&result)
    }
    fn eval(&mut self, e: &Value, scope: &Value, owner: &str, depth: usize) -> Result<Value> {
        self.charge(depth)?;
        let op = text(&e["op"])?;
        let mut go = |expr: &Value| self.eval(expr, scope, owner, depth + 1);
        match op {
            "lit" => self.measure(e.get("value").ok_or("E_TYPE")?),
            "input" => self.measure(scope.get(text(&e["name"])?).ok_or("E_DEFINITION")?),
            "gap" => Err(format!("E_SEMANTIC: {}", text(&e["reason"])?).into()),
            "if" => {
                let cond = boolean(&go(&e["cond"])?)?;
                go(&e[if cond { "then" } else { "else" }])
            }
            "read" | "field" => {
                let object = if op == "read" {
                    let obj = self.env.resolve(owner, text(&e["target"])?)?;
                    if obj["type"] == "core:gap" {
                        return Err("E_SEMANTIC".into());
                    }
                    if obj["type"] == "core:operator" {
                        return Err("E_TYPE".into());
                    }
                    obj["value"].clone()
                } else {
                    go(&e["value"])?
                };
                let mut v = &object;
                for k in array(&e["path"])? {
                    v = lookup(v, k)?
                }
                self.measure(v)
            }
            "record" | "call" => {
                let mut values = Map::new();
                let key = if op == "call" { "inputs" } else { "items" };
                let mut items: Vec<_> = record(&e[key])?.iter().collect();
                items.sort_by(|(a, _), (b, _)| a.encode_utf16().cmp(b.encode_utf16()));
                for (k, x) in items {
                    values.insert(k.clone(), go(x)?);
                }
                if op == "call" {
                    self.call(
                        owner,
                        text(&e["target"])?,
                        &Value::Object(values),
                        depth + 1,
                    )
                } else {
                    self.measure(&Value::Object(values))
                }
            }
            "array" => {
                let out = array(&e["items"])?
                    .iter()
                    .map(go)
                    .collect::<Result<Vec<_>>>()?;
                self.measure(&Value::Array(out))
            }
            "map" | "filter" => {
                let input = go(&e["source"])?;
                let mut out = vec![];
                let name = text(&e["name"])?;
                for item in array(&input)? {
                    let mut local = scope.clone();
                    local[name] = item.clone();
                    let r = self.eval(&e["body"], &local, owner, depth + 1)?;
                    if op == "map" {
                        out.push(r)
                    } else if boolean(&r)? {
                        out.push(item.clone())
                    }
                }
                self.measure(&Value::Array(out))
            }
            "random32" => {
                self.rng = self.rng.wrapping_mul(1664525).wrapping_add(1013904223);
                Ok(json!(self.rng))
            }
            _ => {
                let args = array(&e["args"])?;
                let unary = op == "length" || op == "not";
                if args.len() != if unary { 1 } else { 2 } {
                    return Err("E_TYPE: arity".into());
                }
                let a = go(&args[0])?;
                match op {
                    "length" => {
                        return Ok(json!(match &a {
                            Value::Array(v) => v.len(),
                            Value::Object(v) => v.len(),
                            Value::String(v) => v.chars().count(),
                            _ => return Err("E_TYPE".into()),
                        }))
                    }
                    "not" => return Ok(json!(!boolean(&a)?)),
                    "and" if !boolean(&a)? => return Ok(json!(false)),
                    "or" if boolean(&a)? => return Ok(json!(true)),
                    _ => (),
                }
                let b = go(&args[1])?;
                match op {
                    "and" | "or" => Ok(json!(boolean(&b)?)),
                    "eq" => Ok(json!(a == b)),
                    "at" => self.measure(lookup(&a, &b)?),
                    _ => {
                        let x = int(&a)?;
                        let y = int(&b)?;
                        if op == "lt" {
                            return Ok(json!(x < y));
                        }
                        let n = match op {
                            "add" => x.checked_add(y),
                            "sub" => x.checked_sub(y),
                            "mul" => x.checked_mul(y),
                            "mod" if y > 0 => Some(x.rem_euclid(y)),
                            "quot" if y != 0 => Some(x / y),
                            "mod" | "quot" => return Err("E_CONSTRAINT".into()),
                            _ => return Err("E_OPERATOR".into()),
                        }
                        .ok_or("E_TYPE: overflow")?;
                        let val = json!(n);
                        int(&val)?;
                        self.measure(&val)
                    }
                }
            }
        }
    }
}
