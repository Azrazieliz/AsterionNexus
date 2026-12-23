use crate::{canonical, persistence::ident, Package, Result};
use pest::{iterators::Pair, Parser};
use pest_derive::Parser;
use serde_json::{json, Map, Value};
use std::collections::BTreeMap;
use std::path::Path;
#[derive(Parser)]
#[grammar = "language.pest"]
struct Language;
type Node<'s> = Pair<'s, Rule>;
type Types = BTreeMap<String, String>;
fn insert(m: &mut Map<String, Value>, k: &str, v: Value) -> Result<()> {
    if m.insert(k.into(), v).is_some() {
        return Err(format!("E_COLLISION: {k}").into());
    }
    Ok(())
}
fn expr(n: Node<'_>, depth: usize) -> Result<Value> {
    if depth > 96 {
        return Err("E_LIMIT: expression depth".into());
    }
    let rule = n.as_rule();
    let raw = n.as_str();
    let mut it = n.into_inner();
    let go = |x| expr(x, depth + 1);
    Ok(match rule {
        Rule::logic | Rule::compare | Rule::sum | Rule::product => {
            let mut l = go(it.next().ok_or("E_SYNTAX")?)?;
            while let Some(op) = it.next() {
                let r = go(it.next().ok_or("E_SYNTAX")?)?;
                let tag = match op.as_str() {
                    "and" => "and",
                    "or" => "or",
                    "+" => "add",
                    "-" => "sub",
                    "*" => "mul",
                    "%" => "mod",
                    "<" => "lt",
                    "==" => "eq",
                    _ => return Err("E_SYNTAX".into()),
                };
                l = json!({"op":tag,"args":[l,r]});
            }
            l
        }
        Rule::literal => json!({"op":"lit","value":serde_json::from_str::<Value>(raw)?}),
        Rule::name => json!({"op":"input","name":raw}),
        Rule::cond => {
            json!({"op":"if","cond":go(it.next().ok_or("E_SYNTAX")?)?,"then":go(it.next().ok_or("E_SYNTAX")?)?,"else":go(it.next().ok_or("E_SYNTAX")?)?})
        }
        Rule::read | Rule::field => {
            let first = it.next().ok_or("E_SYNTAX")?;
            let path = it
                .map(|k| serde_json::from_str::<Value>(k.as_str()))
                .collect::<std::result::Result<Vec<_>, _>>()?;
            if rule == Rule::read {
                json!({"op":"read","target":first.as_str(),"path":path})
            } else {
                json!({"op":"field","value":go(first)?,"path":path})
            }
        }
        Rule::call | Rule::record => {
            let target = if rule == Rule::call {
                Some(it.next().ok_or("E_SYNTAX")?.as_str())
            } else {
                None
            };
            let mut m = Map::new();
            for b in it {
                let mut b = b.into_inner();
                insert(
                    &mut m,
                    b.next().ok_or("E_SYNTAX")?.as_str(),
                    go(b.next().ok_or("E_SYNTAX")?)?,
                )?;
            }
            if let Some(t) = target {
                json!({"op":"call","target":t,"inputs":m})
            } else {
                json!({"op":"record","items":m})
            }
        }
        Rule::mapper => {
            json!({"op":it.next().ok_or("E_SYNTAX")?.as_str(),"source":go(it.next().ok_or("E_SYNTAX")?)?,"name":it.next().ok_or("E_SYNTAX")?.as_str(),"body":go(it.next().ok_or("E_SYNTAX")?)?})
        }
        Rule::collection => go(it.next().ok_or("E_SYNTAX")?)?,
        Rule::vector => json!({"op":"array","items":it.map(go).collect::<Result<Vec<_>>>()?}),
        Rule::builtin => {
            let op = it.next().ok_or("E_SYNTAX")?.as_str();
            let a = it.map(go).collect::<Result<Vec<_>>>()?;
            let arity = match op {
                "random32" => 0,
                "not" | "length" => 1,
                _ => 2,
            };
            if a.len() != arity {
                return Err("E_TYPE: builtin arity".into());
            }
            if op == "random32" {
                json!({"op":op})
            } else {
                json!({"op":op,"args":a})
            }
        }
        _ => return Err("E_SYNTAX: expression".into()),
    })
}
fn value_type(x: &Value) -> &'static str {
    match x {
        Value::Null => "json",
        Value::String(_) => "string",
        Value::Array(_) => "list",
        Value::Object(_) => "record",
        Value::Bool(_) => "bool",
        Value::Number(_) => "int",
    }
}
fn compatible(actual: &str, want: &str) -> Result<()> {
    if actual != want && actual != "json" && want != "json" {
        return Err(format!("E_TYPE: expected {want}, found {actual}").into());
    }
    Ok(())
}
fn infer(e: &Value, scope: &Types, resolve: &impl Fn(&str) -> Result<Value>) -> Result<String> {
    let op = e["op"].as_str().ok_or("E_TYPE")?;
    let recur = |x: &Value| infer(x, scope, resolve);
    let at = |x: &Value| resolve(x["target"].as_str().ok_or("E_SCOPE")?);
    Ok(match op {
        "lit" => value_type(&e["value"]).into(),
        "input" => scope
            .get(e["name"].as_str().ok_or("E_TYPE")?)
            .ok_or("E_DEFINITION: missing input")?
            .clone(),
        "read" => {
            let obj = at(e)?;
            if obj["type"] == "core:gap" {
                return Ok("json".into());
            }
            let mut v = &obj["value"];
            for k in e["path"].as_array().ok_or("E_TYPE")? {
                v = if let Some(s) = k.as_str() {
                    v.get(s)
                } else {
                    v.get(k.as_u64().ok_or("E_DEFINITION")? as usize)
                }
                .ok_or("E_DEFINITION: missing property")?;
            }
            value_type(v).into()
        }
        "field" => {
            recur(&e["value"])?;
            "json".into()
        }
        "if" => {
            compatible(&recur(&e["cond"])?, "bool")?;
            let a = recur(&e["then"])?;
            let b = recur(&e["else"])?;
            compatible(&a, &b)?;
            if a == "json" {
                b
            } else {
                a
            }
        }
        "call" => {
            let o = at(e)?;
            if o["type"] != "core:operator" && o["type"] != "component:wasm" {
                return Err("E_OPERATOR".into());
            }
            let args = e["inputs"].as_object().ok_or("E_TYPE")?;
            let sig = o["value"]["inputs"].as_object().ok_or("E_TYPE")?;
            if !args.keys().eq(sig.keys()) {
                return Err("E_TYPE: call signature".into());
            }
            for (k, x) in args {
                compatible(&recur(x)?, sig[k].as_str().ok_or("E_TYPE")?)?;
            }
            o["value"]["output"].as_str().ok_or("E_TYPE")?.into()
        }
        "array" => {
            for x in e["items"].as_array().ok_or("E_TYPE")? {
                recur(x)?;
            }
            "list".into()
        }
        "record" => {
            for x in e["items"].as_object().ok_or("E_TYPE")?.values() {
                recur(x)?;
            }
            "record".into()
        }
        "filter" | "map" => {
            compatible(&recur(&e["source"])?, "list")?;
            let mut s = scope.clone();
            s.insert(e["name"].as_str().ok_or("E_TYPE")?.into(), "json".into());
            let t = infer(&e["body"], &s, resolve)?;
            if op == "filter" {
                compatible(&t, "bool")?;
            }
            "list".into()
        }
        "random32" => "int".into(),
        _ => {
            let ts = e["args"]
                .as_array()
                .ok_or("E_TYPE")?
                .iter()
                .map(recur)
                .collect::<Result<Vec<_>>>()?;
            let expected = match op {
                "not" | "length" => 1,
                "at" | "eq" | "add" | "sub" | "mul" | "mod" | "quot" | "lt" | "and" | "or" => 2,
                _ => return Err(format!("E_CAPABILITY: static operator {op}").into()),
            };
            if ts.len() != expected {
                return Err("E_TYPE: operator arity".into());
            }
            match op {
                "at" => {
                    if !["json", "record", "list"].contains(&ts[0].as_str())
                        || !["int", "string", "json"].contains(&ts[1].as_str())
                    {
                        return Err("E_TYPE: lookup".into());
                    }
                    "json".into()
                }
                "length" => {
                    if !["json", "list", "record", "string"].contains(&ts[0].as_str()) {
                        return Err("E_TYPE: collection".into());
                    }
                    "int".into()
                }
                "eq" => "bool".into(),
                _ => {
                    for t in ts {
                        compatible(
                            &t,
                            if ["and", "or", "not"].contains(&op) {
                                "bool"
                            } else {
                                "int"
                            },
                        )?;
                    }
                    if ["and", "or", "not", "lt"].contains(&op) {
                        "bool".into()
                    } else {
                        "int".into()
                    }
                }
            }
        }
    })
}
// Bound nesting before recursive parser calls, including unparenthesized conditions.
fn source_bounds(src: &str) -> Result<()> {
    let (mut depth, mut conditions, mut operators) = (0usize, 0usize, 0usize);
    let mut bytes = src.bytes().peekable();
    while let Some(c) = bytes.next() {
        match c {
            b'"' => {
                while let Some(k) = bytes.next() {
                    if k == b'\\' {
                        bytes.next();
                    } else if k == b'"' {
                        break;
                    }
                }
            }
            b'#' => {
                for k in bytes.by_ref() {
                    if k == b'\n' {
                        break;
                    }
                }
            }
            b'(' | b'[' | b'{' => depth += 1,
            b')' | b']' | b'}' => depth = depth.saturating_sub(1),
            b';' => {
                conditions = 0;
                operators = 0
            }
            b'+' | b'-' | b'*' | b'%' | b'<' => operators += 1,
            k if k.is_ascii_alphabetic() || k == b'_' => {
                let mut word = vec![k];
                while bytes
                    .peek()
                    .is_some_and(|b| b.is_ascii_alphanumeric() || *b == b'_')
                {
                    if let Some(b) = bytes.next() {
                        word.push(b)
                    }
                }
                if word == b"if" {
                    conditions += 1
                }
                if word == b"and" || word == b"or" {
                    operators += 1
                }
            }
            _ => {}
        }
        if depth > 20 || conditions > 16 || operators > 64 {
            return Err("E_LIMIT: source expression complexity".into());
        }
    }
    Ok(())
}
pub(crate) struct CompiledUnit {
    id: String,
    profile: String,
    pub(crate) objects: Vec<Value>,
    pub(crate) entries: Vec<String>,
    pub(crate) dependencies: Value,
}

pub fn compile(src: &str, output: &Path, imports: &[Package]) -> Result<String> {
    let unit = compile_unit(src, imports, None, &[], false)?;
    Package::create_compiled(
        output,
        &unit.id,
        &unit.profile,
        &unit.objects,
        &unit.entries,
        unit.dependencies,
    )
}

/// Compile an additive source unit against an immutable existing snapshot.
/// Existing object definitions and dependency pins cannot be silently replaced.
pub fn compile_add(
    src: &str,
    package: &Package,
    branch: &str,
    expected: &str,
    imports: &[Package],
) -> Result<String> {
    let unit = compile_unit(src, imports, Some((package, expected)), &[], false)?;
    package.commit(
        branch,
        expected,
        "native-source-add",
        crate::persistence::Delta {
            objects: &unit.objects,
            dependencies: Some(unit.dependencies),
            entrypoints: Some(json!(unit.entries)),
            ..Default::default()
        },
    )
}

/// Source editing is explicit. Newly authored functions are editable; replacing an
/// existing function preserves its authority, relations, signature and contracts.
pub(crate) fn semantic_unit(
    src: &str, package: &Package, expected: &str, imports: &[Package], replace: &[String],
) -> Result<CompiledUnit> {
    compile_unit(src, imports, Some((package, expected)), replace, true)
}

pub(crate) fn validate_operator(o: &Value, resolve: &impl Fn(&str) -> Result<Value>) -> Result<()> {
    let val = &o["value"];
    let scope: Types = serde_json::from_value(val["inputs"].clone())?;
    compatible(&infer(&val["body"], &scope, resolve)?, val["output"].as_str().ok_or("E_TYPE")?)?;
    for group in ["requires", "ensures"] {
        let mut s = scope.clone();
        if group == "ensures" {
            s.insert("result".into(), val["output"].as_str().ok_or("E_TYPE")?.into());
        }
        if let Some(contracts) = val.get(group) {
            for assertion in contracts.as_array().ok_or("E_TYPE: contracts")? {
                compatible(&infer(assertion, &s, resolve)?, "bool")?;
            }
        }
    }
    Ok(())
}

fn compile_unit(
    src: &str,
    imports: &[Package],
    existing: Option<(&Package, &str)>,
    replace: &[String],
    editable_new: bool,
) -> Result<CompiledUnit> {
    if src.len() > 4 << 20 {
        return Err("E_LIMIT: source".into());
    }
    source_bounds(src)?;
    pest::set_call_limit(std::num::NonZeroUsize::new(20000));
    let file = Language::parse(Rule::file, src)
        .map_err(|e| format!("E_SYNTAX: {e}"))?
        .next()
        .ok_or("E_SYNTAX")?;
    let mut it = file.into_inner();
    let id = it.next().ok_or("E_SYNTAX")?.as_str();
    let profile = it.next().ok_or("E_SYNTAX")?.as_str();
    let existing_manifest = existing.map(|(p, pin)| p.manifest(pin)).transpose()?;
    if let Some(m) = &existing_manifest {
        if m["version"] != 2 || m["id"] != id || m["profile"] != profile {
            return Err("E_SCOPE: source identity or profile differs from document".into());
        }
    }
    let mut objects = Map::new();
    let mut deps = Map::new();
    let mut entries = vec![];
    let mut edges = vec![];
    let mut locations = BTreeMap::new();
    for d in it {
        let rule = d.as_rule();
        if rule == Rule::EOI {
            continue;
        }
        let (line, col) = d.as_span().start_pos().line_col();
        let mut v = d.into_inner();
        let key = v.next().ok_or("E_SYNTAX")?.as_str();
        let (ty, value) = match rule {
            Rule::data => (
                v.next().ok_or("E_SYNTAX")?.as_str(),
                serde_json::from_str(v.next().ok_or("E_SYNTAX")?.as_str())?,
            ),
            Rule::gap => (
                "core:gap",
                json!({"reason":serde_json::from_str::<String>(v.next().ok_or("E_SYNTAX")?.as_str())?}),
            ),
            Rule::use_dep => {
                let pin = serde_json::from_str::<String>(v.next().ok_or("E_SYNTAX")?.as_str())?;
                if key == id
                    || !ident(key)
                    || pin.len() != 64
                    || !pin
                        .bytes()
                        .all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
                {
                    return Err("E_DEP: invalid pin".into());
                }
                insert(&mut deps, key, json!(pin))?;
                continue;
            }
            Rule::edge => {
                let role = v.next().ok_or("E_SYNTAX")?.as_str();
                let target = v.next().ok_or("E_SYNTAX")?.as_str();
                let ty = v.next().ok_or("E_SYNTAX")?.as_str();
                edges.push((key, json!({"relation":role,"target":target,"type":ty})));
                continue;
            }
            Rule::function => {
                let mut p = v.next().ok_or("E_SYNTAX")?.into_inner();
                let mut inputs = Map::new();
                let types = ["int", "bool", "string", "record", "list", "json"];
                while let Some(n) = p.next() {
                    let t = p.next().ok_or("E_SYNTAX")?.as_str();
                    if !types.contains(&t) || n.as_str() == "result" {
                        return Err("E_TYPE: signature".into());
                    }
                    insert(&mut inputs, n.as_str(), json!(t))?;
                }
                let out = v.next().ok_or("E_SYNTAX")?.as_str();
                if !types.contains(&out) {
                    return Err("E_TYPE: output".into());
                }
                let mut val = json!({"inputs":inputs,"output":out,"requires":[],"ensures":[]});
                for child in v {
                    if child.as_rule() == Rule::contract {
                        let mut c = child.into_inner();
                        let k = c.next().ok_or("E_SYNTAX")?.as_str();
                        val[k]
                            .as_array_mut()
                            .ok_or("E_TYPE")?
                            .push(expr(c.next().ok_or("E_SYNTAX")?, 0)?);
                    } else {
                        val["body"] = expr(child, 0)?;
                    }
                }
                entries.push(key.to_string());
                ("core:operator", val)
            }
            _ => return Err("E_SYNTAX: declaration".into()),
        };
        if existing.is_some() && rule == Rule::data && ty == "core:operator" {
            return Err("E_AUTHORITY: declare source operators as checked functions".into());
        }
        locations.insert(key, (line, col));
        insert(
            &mut objects,
            key,
            json!({"id":key,"type":ty,"refs":[],"value":value}),
        )?;
    }
    if let Some(m) = &existing_manifest {
        for k in replace {
            if !objects.contains_key(k) || m["objects"].get(k).is_none() {
                return Err(format!("E_DEFINITION: replacement {k}").into());
            }
        }
        for (k, obj) in &mut objects {
            if m["objects"].get(k).is_some() {
                if !replace.contains(k) {
                    return Err(format!("E_COLLISION: existing definition {k}").into());
                }
                let (p, pin) = existing.ok_or("E_SCOPE")?;
                let mut old = p.object(pin, k)?;
                if old["authority"] != "editable" || old["type"] != "core:operator"
                    || obj["type"] != "core:operator" || old.get("schema").is_some()
                {
                    return Err(format!("E_AUTHORITY: replacement {k}").into());
                }
                for field in ["inputs", "output", "requires", "ensures"] {
                    if old["value"][field] != obj["value"][field] {
                        return Err(format!("E_CONFLICT: preserve {field} for {k}").into());
                    }
                }
                if edges.iter().any(|(id, _)| *id == k.as_str()) {
                    return Err("E_AUTHORITY: use explicit relationship modification".into());
                }
                old["value"]["body"] = obj["value"]["body"].clone();
                *obj = old;
            } else if editable_new {
                obj["authority"] = json!("editable");
            }
        }
        for (k, pin) in m["dependencies"].as_object().ok_or("E_SCHEMA")? {
            if let Some(new_pin) = deps.get(k) {
                if new_pin != pin {
                    return Err(format!("E_CONFLICT: dependency pin {k}").into());
                }
            } else {
                deps.insert(k.clone(), pin.clone());
            }
        }
    }
    let resolve = |target: &str| -> Result<Value> {
        let (pkg, k) = target.split_once('/').ok_or("E_SCOPE")?;
        if pkg == id {
            if let Some(o) = objects.get(k) {
                return Ok(o.clone());
            }
            if let Some((p, pin)) = existing {
                return p.object(pin, k);
            }
            return Err("E_DEFINITION".into());
        }
        let pin = deps
            .get(pkg)
            .and_then(Value::as_str)
            .ok_or("E_SCOPE: undeclared package")?;
        if let (Some((p, _)), Some(m)) = (existing, &existing_manifest) {
            if m["embedded"][pkg].as_str() == Some(pin) && p.manifest(pin)?["id"] == pkg {
                return p.object(pin, k);
            }
        }
        for p in imports {
            if p.manifest(pin).is_ok_and(|m| m["id"] == pkg) {
                return p.object(pin, k);
            }
        }
        Err("E_DEP: pinned compiler import unavailable".into())
    };
    for k in &entries {
        let val = &objects[k]["value"];
        let scope: Types = serde_json::from_value(val["inputs"].clone())?;
        let verify = || -> Result<()> {
            compatible(
                &infer(&val["body"], &scope, &resolve)?,
                val["output"].as_str().ok_or("E_TYPE")?,
            )?;
            for group in ["requires", "ensures"] {
                let mut s = scope.clone();
                if group == "ensures" {
                    s.insert(
                        "result".into(),
                        val["output"].as_str().ok_or("E_TYPE")?.into(),
                    );
                }
                for c in val[group].as_array().ok_or("E_TYPE")? {
                    compatible(&infer(c, &s, &resolve)?, "bool")?;
                }
            }
            Ok(())
        };
        verify().map_err(|e| {
            format!(
                "{e} at {}:{} in {k}",
                locations[k.as_str()].0,
                locations[k.as_str()].1
            )
        })?;
    }
    for (_, edge) in &edges {
        if resolve(edge["target"].as_str().ok_or("E_TYPE")?)?["type"] != edge["type"] {
            return Err("E_TYPE: relation".into());
        }
    }
    for (k, edge) in edges {
        objects.get_mut(k).ok_or("E_DEFINITION")?["refs"]
            .as_array_mut()
            .ok_or("E_TYPE")?
            .push(edge);
    }
    if let Some(m) = &existing_manifest {
        for entry in m["entrypoints"].as_array().ok_or("E_SCHEMA")? {
            entries.push(entry.as_str().ok_or("E_SCHEMA")?.to_owned());
        }
    }
    entries.sort();
    entries.dedup();
    canonical(&Value::Object(objects.clone()))?;
    Ok(CompiledUnit {
        id: id.to_owned(),
        profile: profile.to_owned(),
        objects: objects.into_iter().map(|(_, v)| v).collect(),
        entries,
        dependencies: Value::Object(deps),
    })
}
