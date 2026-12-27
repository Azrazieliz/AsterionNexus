//! Allocation-admitted fixed derivative projections. The immutable snapshot is
//! already charged by the caller; this tracker admits every retained clone and
//! temporary collection before allocation, including nested cards and selected
//! Theme content. It never replaces an exhausted grant with an empty card.
use super::{body, guard, objects, profile_id, schema, text};
use crate::{operative::Budget, Result};
use serde_json::{Map, Value};
use std::collections::{BTreeMap, BTreeSet};

const VALUE: u64 = std::mem::size_of::<Value>() as u64;
const MAP_BASE: u64 = 1024;
const MAP_ENTRY: u64 = 256;

struct Projection<'a, 'b> {
    budget: &'a mut Budget<'b>,
    live: u64,
    peak: u64,
}
impl<'a, 'b> Projection<'a, 'b> {
    fn new(budget: &'a mut Budget<'b>) -> Result<Self> {
        budget.check()?;
        Ok(Self { budget, live: 0, peak: 0 })
    }
    fn reserve(&mut self, bytes: u64) -> Result<()> {
        self.budget.charge(bytes.div_ceil(VALUE.max(1)).max(1), 0)?;
        self.live = self.live.checked_add(bytes).filter(|n| *n <= self.budget.limits.memory_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: aggregate derivative projection memory")?;
        self.peak = self.peak.max(self.live);
        Ok(())
    }
    fn scan(&mut self, value: &Value, depth: u32) -> Result<()> {
        self.budget.charge(1, 0)?;
        if depth > self.budget.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: derivative projection depth".into()); }
        match value {
            Value::String(s) => self.budget.charge((s.len() as u64).div_ceil(32), 0)?,
            Value::Array(values) => for value in values { self.scan(value, depth + 1)?; },
            Value::Object(values) => for (key, value) in values {
                self.budget.charge((key.len() as u64).div_ceil(32), 0)?;
                self.scan(value, depth + 1)?;
            },
            _ => {},
        }
        Ok(())
    }
    fn bytes(&mut self, value: &Value) -> Result<u64> {
        self.scan(value, 0)?;
        crate::native_program::value_bytes(value, self.budget.limits.memory_bytes, 0)
    }
    fn copy(&mut self, value: &Value) -> Result<Value> {
        let bytes = self.bytes(value)?;
        self.reserve(bytes)?;
        Ok(value.clone())
    }
    fn string(&mut self, value: &str) -> Result<Value> {
        self.reserve(VALUE.checked_add(value.len() as u64).ok_or("E_LIMIT: derivative string")?)?;
        Ok(Value::String(value.to_owned()))
    }
    fn pointer(&mut self, prefix: &str, component: &str) -> Result<Value> {
        let escapes = component.bytes().filter(|b| matches!(b, b'~' | b'/')).count();
        let size = prefix.len().checked_add(1).and_then(|n| n.checked_add(component.len())).and_then(|n| n.checked_add(escapes))
            .ok_or("E_LIMIT: selected native pointer")?;
        self.reserve(VALUE.checked_add(size as u64).ok_or("E_LIMIT: selected native pointer")?)?;
        let mut path = String::new(); path.try_reserve_exact(size)?; path.push_str(prefix); path.push('/');
        for character in component.chars() { match character { '~' => path.push_str("~0"), '/' => path.push_str("~1"), c => path.push(c) } }
        Ok(Value::String(path))
    }
    fn scalar(&mut self, value: Value) -> Result<Value> {
        if value.is_array() || value.is_object() || value.is_string() { return Err("E_INTERNAL: unadmitted derivative scalar".into()); }
        self.reserve(VALUE)?; Ok(value)
    }
    fn object(&mut self) -> Result<Value> { self.reserve(VALUE + MAP_BASE)?; Ok(Value::Object(Map::new())) }
    fn array(&mut self) -> Result<Value> { self.reserve(VALUE)?; Ok(Value::Array(Vec::new())) }
    fn put(&mut self, target: &mut Value, key: &str, value: Value) -> Result<()> {
        let map = target.as_object_mut().ok_or("E_INTERNAL: derivative result object")?;
        self.reserve(MAP_ENTRY.checked_add(key.len() as u64).ok_or("E_LIMIT: derivative field")?)?;
        if let Some(previous) = map.insert(key.to_owned(), value) {
            let bytes = self.bytes(&previous)?; drop(previous); self.release(bytes)?;
        }
        Ok(())
    }
    fn put_copy(&mut self, target: &mut Value, key: &str, source: &Value) -> Result<()> {
        let value = self.copy(source)?; self.put(target, key, value)
    }
    fn push(&mut self, target: &mut Value, value: Value) -> Result<()> {
        let values = target.as_array_mut().ok_or("E_INTERNAL: derivative result array")?;
        if values.len() == values.capacity() {
            // Preflight old plus replacement capacity; the allocator is never
            // assumed to grow in place. Retain the actual admitted capacity.
            let old = values.capacity();
            let capacity = old.checked_mul(2).unwrap_or(usize::MAX).max(4).max(values.len() + 1);
            self.reserve((capacity as u64).checked_mul(VALUE).ok_or("E_LIMIT: derivative vector capacity")?)?;
            values.try_reserve_exact(capacity - values.len())?;
            if values.capacity() > capacity { return Err("E_RESOURCE_EXHAUSTED: derivative allocator exceeded admitted capacity".into()); }
            self.release((old as u64).checked_mul(VALUE).ok_or("E_LIMIT: derivative vector capacity")?)?;
        }
        self.budget.charge(1, 0)?; values.push(value); Ok(())
    }
    fn release(&mut self, bytes: u64) -> Result<()> {
        self.live = self.live.checked_sub(bytes).ok_or("E_INTERNAL: derivative projection liveness")?; Ok(())
    }
    fn drop_value(&mut self, value: Value) -> Result<()> {
        let bytes = self.bytes(&value)?; drop(value); self.release(bytes)
    }
    fn finish(&mut self, base: u64, value: &Value) -> Result<()> {
        let bytes = self.bytes(value)?;
        let retained = base.checked_add(bytes).filter(|n| *n <= self.budget.limits.memory_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: retained derivative projection")?;
        if retained > self.live { return Err("E_INTERNAL: unadmitted derivative result allocation".into()); }
        // All scratch objects in a completed scope have been dropped. Values
        // moved into the result are counted once at their actual capacity.
        self.live = retained; self.peak = self.peak.max(retained); Ok(())
    }
    fn equal(&mut self, a: &Value, b: &Value) -> Result<bool> {
        self.scan(a, 0)?; self.scan(b, 0)?; Ok(a == b)
    }
}

macro_rules! put {
    ($p:expr, $out:expr, $key:expr, $value:expr) => {{ let value = $value; $p.put($out, $key, value)?; }};
}
macro_rules! push {
    ($p:expr, $out:expr, $value:expr) => {{ let value = $value; $p.push($out, value)?; }};
}

fn fatal(error: &dyn std::error::Error) -> bool {
    let text = error.to_string();
    text.starts_with("E_RESOURCE") || text.starts_with("E_LIMIT") || text.starts_with("E_CANCELLED") || text.starts_with("E_INTERNAL") || text.starts_with("E_SCOPE_UNLOADED")
}

struct View<'a> {
    snapshot: &'a Value,
    version: Option<&'a str>,
    resolved: Option<Value>,
}
impl<'a> View<'a> {
    fn object(&self, id: &str, p: &mut Projection<'_, '_>) -> Result<&Value> {
        p.budget.charge(1, 0)?;
        if let Some(value) = self.resolved.as_ref().and_then(|v| v["objects"].get(id)).or_else(|| self.snapshot["objects"].get(id)) { return Ok(value); }
        if let Some(projection) = self.snapshot.get("projection") {
            let mut absent = projection["objects"]["complete"] == true;
            for value in projection["objects"]["absent"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; absent |= value == id; }
            if !absent { return Err("E_SCOPE_UNLOADED: native object lies outside the acquired snapshot projection".into()); }
        }
        Err("E_UNAVAILABLE: referenced native content".into())
    }
    fn content(&self, role: &str) -> &Value {
        self.resolved.as_ref().and_then(|v| v["content"].get(role)).unwrap_or(&self.snapshot["content"][role])
    }
    fn version_value(&self, p: &mut Projection<'_, '_>) -> Result<Value> {
        match self.version { Some(version) => p.string(version), None => p.copy(&self.snapshot["selectedVersion"]) }
    }
    fn prepare(snapshot: &'a Value, request: &'a Value, p: &mut Projection<'_, '_>) -> Result<Self> {
        if snapshot.get("projection").is_some_and(|v| v["schema"] != "asterion.snapshot-projection/1") {
            return Err("E_TYPE: unsupported native snapshot projection declaration".into());
        }
        let version = if profile_id(snapshot)? == "K03" && request.get("version").is_some() { Some(text(request, "version")?) } else { None };
        let resolved = if let Some(version) = version.filter(|_| request["headerOnly"] != true) {
            let value = resolve_theme(snapshot, version, p)?;
            if value["state"] != "resolved" { return Err("E_CONFLICT: selected Theme version is unresolved".into()); }
            Some(value)
        } else { None };
        Ok(Self { snapshot, version, resolved })
    }
}

fn role_refs(view: &View<'_>, role: &str, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live;
    let projected = if let Some(projection) = view.snapshot.get("projection") {
        let mut complete = projection["content"]["complete"] == true;
        for value in projection["content"]["roles"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; complete |= value == role; }
        if !complete { return Err("E_SCOPE_UNLOADED: content role was not enumerated in the pinned snapshot".into()); }
        true
    } else { false };
    let mut ids = p.array()?;
    let append = |value: &Value, ids: &mut Value, p: &mut Projection<'_, '_>| -> Result<()> {
        let id = value.as_str().or_else(|| value["id"].as_str()).filter(|s| !s.is_empty() && s.len() <= 4096)
            .ok_or("E_TYPE: native content reference")?;
        push!(p, ids, p.string(id)?); Ok(())
    };
    match view.content(role) {
        Value::Null => {},
        value @ Value::String(_) => append(value, &mut ids, p)?,
        Value::Array(values) if values.len() <= 100_000 => for value in values { append(value, &mut ids, p)?; },
        _ => return Err("E_TYPE: native content role references".into()),
    }
    if !projected && ids.as_array().is_some_and(|a| a.is_empty()) {
        for (id, object) in objects(view.snapshot)? {
            p.budget.charge(1, 0)?;
            let object = view.object(id, p)?;
            let mut selected = object["role"] == role || body(object)["role"] == role;
            for value in object["roles"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; selected |= value == role; }
            if selected { push!(p, &mut ids, p.string(id)?); }
        }
        if let Some(local) = view.resolved.as_ref().and_then(|v| v["objects"].as_object()) {
            for (id, object) in local {
                p.budget.charge(1, 0)?; if view.snapshot["objects"].get(id).is_some() { continue; }
                let mut selected = object["role"] == role || body(object)["role"] == role;
                for value in object["roles"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; selected |= value == role; }
                if selected { push!(p, &mut ids, p.string(id)?); }
            }
        }
    }
    p.finish(base, &ids)?; Ok(ids)
}

fn each_record(value: &Value, p: &mut Projection<'_, '_>, mut consume: impl FnMut(&Value, &mut Projection<'_, '_>) -> Result<()>) -> Result<()> {
    match value {
        Value::Array(values) => for value in values { p.budget.charge(1, 0)?; consume(value, p)?; },
        Value::Object(values) => for value in values.values() { p.budget.charge(1, 0)?; consume(value, p)?; },
        Value::Null => {},
        _ => return Err("E_TYPE: native record collection".into()),
    }
    Ok(())
}

fn port_contains(value: &Value, id: &str, p: &mut Projection<'_, '_>, depth: u32) -> Result<bool> {
    p.budget.charge(1, 0)?;
    if depth > p.budget.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: native relation port depth".into()); }
    if let Some(values) = value.as_array() {
        for value in values { if port_contains(value, id, p, depth + 1)? { return Ok(true); } }
        Ok(false)
    } else { Ok(value == id || value["object"] == id) }
}

fn relationships(view: &View<'_>, id: &str, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live; let mut out = p.array()?;
    if let Some(projection) = view.snapshot.get("projection") {
        let mut complete = projection["relations"]["complete"] == true;
        for value in projection["relations"]["incidentTo"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; complete |= value == id; }
        if !complete { return Err("E_SCOPE_UNLOADED: incident relationships were not fully queried".into()); }
    }
    each_record(&view.snapshot["relations"], p, |record, p| {
        let edge = body(record);
        let mut selected = ["subject", "target", "from", "to"].iter().any(|key| edge[*key] == id);
        for value in edge["ports"].as_object().into_iter().flat_map(|m| m.values()) {
            selected |= port_contains(value, id, p, 0)?;
        }
        if selected {
            let mut value = p.copy(edge)?;
            p.put_copy(&mut value, "id", &record["id"])?; p.put_copy(&mut value, "authority", &record["authority"])?;
            p.push(&mut out, value)?;
        }
        Ok(())
    })?;
    p.finish(base, &out)?; Ok(out)
}

fn embedded(view: &View<'_>, value: &Value, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live;
    let out = if let Some(id) = value.as_str() {
        let value = view.object(id, p)?;
        let mut out = p.object()?;
        put!(p, &mut out, "id", p.string(id)?); p.put_copy(&mut out, "native", body(value))?;
        for key in ["type", "authority"] { p.put_copy(&mut out, key, &value[key])?; }
        out
    } else { p.copy(value)? };
    p.finish(base, &out)?; Ok(out)
}

fn actions(view: &View<'_>, object: &Value, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live; let mut out = p.object()?;
    for (name, action) in body(object)["actions"].as_object().into_iter().flatten() {
        p.budget.charge(1, 0)?;
        let id = action.as_str().or_else(|| action["operation"].as_str()).ok_or("E_TYPE: native action")?;
        let declaration = view.snapshot["operations"].get(id).or_else(|| view.snapshot["mechanisms"].get(id)).or_else(|| view.snapshot["objects"].get(id));
        let declaration = if let Some(value) = declaration {
            if let Some(id) = value.as_str() {
                let resolved = view.snapshot["mechanisms"].get(id).or_else(|| view.snapshot["objects"].get(id));
                if resolved.is_none() && view.snapshot.get("projection").is_some() {
                    return Err("E_SCOPE_UNLOADED: actual action mechanism declaration was not loaded".into());
                }
                resolved
            } else { Some(value) }
        } else { None };
        let mut value = p.object()?;
        put!(p, &mut value, "operation", p.string(id)?);
        if let Some(declaration) = declaration {
            p.put_copy(&mut value, "declaration", declaration)?; p.put_copy(&mut value, "binding", action)?;
            put!(p, &mut value, "state", p.string("bound")?);
        } else {
            put!(p, &mut value, "state", p.string("unavailable")?);
            put!(p, &mut value, "code", p.string("E_UNAVAILABLE_OPERATION")?);
        }
        p.put(&mut out, name, value)?;
    }
    p.finish(base, &out)?; Ok(out)
}

fn card(view: &View<'_>, id: &str, role: &str, medium: &str, p: &mut Projection<'_, '_>, depth: u32) -> Result<Value> {
    if depth > p.budget.limits.depth.min(32) { return Err("E_RESOURCE_EXHAUSTED: recursive derivative card depth".into()); }
    let base = p.live; let object = view.object(id, p)?; let native = body(object); let mut out = p.object()?;
    // Audio comparisons retained by an E05/E06 production keep the existing
    // Laboratory destination, but use the native matched-study renderer.
    let medium=if role=="executable.results"&&matches!(object["type"].as_str(),Some("artist:study"|"owned:voice-study"))&&
        native["comparisons"].as_array().is_some_and(|pairs|!pairs.is_empty()){"audio-study"}else{medium};
    for (key, value) in [("id", id), ("role", role), ("medium", medium)] { put!(p, &mut out, key, p.string(value)?); }
    if let Some(title) = native.get("title").or_else(|| native.get("name")) { p.put_copy(&mut out, "title", title)?; }
    else { put!(p, &mut out, "title", p.string(id)?); }
    let mut handle = p.object()?;
    for key in ["namespace", "revision"] { p.put_copy(&mut handle, key, &view.snapshot[key])?; }
    put!(p, &mut handle, "object", p.string(id)?); p.put_copy(&mut handle, "type", &object["type"])?;
    put!(p, &mut handle, "version", view.version_value(p)?);
    for key in ["lease", "lease_epoch", "generation", "hostView", "outputView"] {
        if let Some(value) = view.snapshot["readLease"].get(key) { p.put_copy(&mut handle, key, value)?; }
    }
    p.put(&mut out, "handle", handle)?; p.put_copy(&mut out, "native", native)?; p.put_copy(&mut out, "authority", &object["authority"])?;
    p.put_copy(&mut out, "provenance", object.get("provenance").or_else(|| native.get("provenance")).unwrap_or(&Value::Null))?;
    put!(p, &mut out, "relations", relationships(view, id, p)?);
    put!(p, &mut out, "actions", actions(view, object, p)?);
    for key in ["palette", "legend"] { if let Some(value) = native.get(key) { put!(p, &mut out, key, embedded(view, value, p)?); } }
    if medium == "identity" {
        let canonical=&view.snapshot["data"]["collectionIdentity"];
        if canonical["canonicalId"].is_string()&&canonical["canonicalId"]==native["canonicalForm"]{
            p.put_copy(&mut out,"canonicalIdentity",canonical)?;
        }
        let voices = role_refs(view, "character.voice.samples", p)?; let mut samples = p.array()?;
        for value in voices.as_array().ok_or("E_INTERNAL: native voice references")? {
            push!(p, &mut samples, card(view, value.as_str().ok_or("E_TYPE: voice sample identity")?, "character.voice.samples", "audio", p, depth + 1)?);
        }
        p.drop_value(voices)?; p.put(&mut out, "voiceSamples", samples)?;
        put!(p, &mut out, "voiceMechanisms", role_refs(view, "character.voice.mechanisms", p)?);
        if let Some(availability) = native["voice"].get("availability") { p.put_copy(&mut out, "voiceAvailability", availability)?; }
    }
    if medium == "independent-asset" {
        for (dimension, field, medium) in [("2d", "illustration", "illustration"), ("3d", "mesh", "mesh")] {
            let target = native["representations"][dimension].as_str().ok_or("E_INCOMPLETE: independent asset native representation")?;
            put!(p, &mut out, field, card(view, target, role, medium, p, depth + 1)?);
        }
    }
    p.finish(base, &out)?; Ok(out)
}

pub fn describe_bounded(snapshot: &Value, request: &Value, budget: &mut Budget<'_>) -> Result<Value> {
    guard(snapshot, request)?; let mut p = Projection::new(budget)?;
    let view = View::prepare(snapshot, request, &mut p)?; let id = profile_id(snapshot)?; let (name, definition) = schema(id)?;
    let header_only = request["headerOnly"] == true;
    let section_scope = request.get("section").filter(|v| !v.is_null()).map(|v| v.as_str().ok_or("E_TYPE: selected derivative section")).transpose()?;
    if section_scope.is_some_and(|id| !definition.iter().any(|section| section.id == id)) {
        return Err("E_REFERENT: selected fixed derivative section".into());
    }
    let mut out = p.object()?;
    put!(&mut p, &mut out, "profile", p.string(id)?); p.put_copy(&mut out, "revision", &snapshot["revision"])?;
    put!(&mut p, &mut out, "humanFacing", p.scalar(Value::Bool(id != "K07"))?);
    if id == "K07" {
        p.put_copy(&mut out, "nativeOperations", &snapshot["operations"])?;
        put!(&mut p, &mut out, "state", p.string("machine-only")?);
        if let Some(projection) = snapshot.get("projection") { p.put_copy(&mut out, "projection", projection)?; }
        p.budget.check()?; return Ok(out);
    }
    let mut sections = p.array()?; let mut missing = p.array()?;
    for section in definition {
        p.budget.charge(1, 0)?; let mut cards = p.array()?;
        let loaded = !header_only && section_scope.is_none_or(|id| section.id == id);
        for slot in if loaded { section.slots } else { &[] } {
            let ids = role_refs(&view, slot.id, &mut p)?;
            let references = ids.as_array().ok_or("E_INTERNAL: role reference projection")?;
            if slot.required && references.is_empty() {
                let mut failure = p.object()?;
                put!(&mut p, &mut failure, "role", p.string(slot.id)?); put!(&mut p, &mut failure, "reason", p.string("missing-native-content")?);
                p.push(&mut missing, failure)?;
            }
            if !slot.multiple && references.len() > 1 { return Err("E_PROFILE: duplicate native singleton".into()); }
            for id in references {
                let id = id.as_str().ok_or("E_TYPE: native role identity")?; let held = p.live;
                match card(&view, id, slot.id, slot.media, &mut p, 0) {
                    Ok(value) => p.push(&mut cards, value)?,
                    Err(error) => {
                        if fatal(error.as_ref()) { return Err(error); }
                        p.live = held; let mut failure = p.object()?;
                        put!(&mut p, &mut failure, "role", p.string(slot.id)?); put!(&mut p, &mut failure, "object", p.string(id)?);
                        // All semantic errors here are fixed messages. No raw
                        // source byte tree is formatted into an error string.
                        let reason = error.to_string(); put!(&mut p, &mut failure, "reason", p.string(&reason)?);
                        p.push(&mut missing, failure)?;
                    },
                }
            }
            p.drop_value(ids)?;
        }
        let mut section_out = p.object()?;
        put!(&mut p, &mut section_out, "id", p.string(section.id)?); put!(&mut p, &mut section_out, "title", p.string(section.title)?);
        put!(&mut p, &mut section_out, "loaded", p.scalar(Value::Bool(loaded))?);
        if loaded && id=="K01" && section.id=="atlas" {
            if let Some(panel)=snapshot["privateClinicalDraft"]["panel"].as_str() {
                let actual=view.object(panel,&mut p)?;
                if actual["type"]!="character:unaccepted-native-clinical-panel" || body(actual)["canonical"]!=false ||
                    body(actual)["source"]["revision"]!=snapshot["privateClinicalDraft"]["parent"] {
                    return Err("E_INTEGRITY: private clinical atlas locator and actual signed pair disagree".into());
                }
                // A presentation for the clinical slot, not a second singleton
                // or a substitute for missing accepted content.
                let private=card(&view,panel,"character.clinical","private-clinical-pair",&mut p,0)?;
                p.put(&mut section_out,"privateClinicalPanel",private)?;
            }
        }
        p.put(&mut section_out, "cards", cards)?; p.push(&mut sections, section_out)?;
    }
    let complete = missing.as_array().is_some_and(|a| a.is_empty());
    p.put(&mut out, "sections", sections)?; p.put(&mut out, "missing", missing)?;
    put!(&mut p, &mut out, "profileTitle", p.string(name)?);
    if let Some(title) = snapshot.get("title") { p.put_copy(&mut out, "title", title)?; } else { put!(&mut p, &mut out, "title", p.string(name)?); }
    p.put_copy(&mut out, "namespace", &snapshot["namespace"])?;
    put!(&mut p, &mut out, "selectedVersion", view.version_value(&mut p)?);
    put!(&mut p, &mut out, "state", p.string(if header_only || section_scope.is_some() { "scoped" } else if complete { "content-bound" } else { "incomplete" })?);
    if header_only || section_scope.is_some() {
        let mut scope = p.object()?; put!(&mut p, &mut scope, "kind", p.string(if header_only { "header" } else { "section" })?);
        if let Some(section) = section_scope { put!(&mut p, &mut scope, "section", p.string(section)?); }
        put!(&mut p, &mut scope, "wholeProfileComplete", p.scalar(Value::Bool(false))?);
        p.put(&mut out, "scope", scope)?;
        put!(&mut p, &mut out, "contentState", p.string(if header_only { "not-inspected" } else if complete { "content-bound" } else { "incomplete" })?);
    }
    if let Some(value) = snapshot.get("qualification") { p.put_copy(&mut out, "qualification", value)?; }
    else { let mut value = p.object()?; put!(&mut p, &mut value, "competence", p.string("unverified")?); p.put(&mut out, "qualification", value)?; }
    let mut conversation = p.object()?; let mut context = p.object()?;
    for key in ["questions", "modifications"] { put!(&mut p, &mut conversation, key, p.string("conversationResolve")?); }
    p.put_copy(&mut context, "revision", &snapshot["revision"])?; put!(&mut p, &mut context, "version", view.version_value(&mut p)?);
    p.put(&mut conversation, "context", context)?; p.put(&mut out, "conversation", conversation)?;
    for key in ["clips", "contextualOffers"] { p.put_copy(&mut out, key, &snapshot[key])?; }
    p.put_copy(&mut out, "resolvedTheme", view.resolved.as_ref().unwrap_or(&snapshot["resolvedTheme"]))?;
    if let Some(projection) = snapshot.get("projection") { p.put_copy(&mut out, "projection", projection)?; }
    p.budget.check()?; Ok(out)
}

fn domain<'a>(snapshot: &'a Value, name: &str) -> &'a Value {
    snapshot.get("knowledge").and_then(|v| v.get(name)).or_else(|| snapshot.get("data").and_then(|v| v.get(name)))
        .or_else(|| snapshot.get(name)).unwrap_or(&Value::Null)
}

fn keyed<'a>(value: &'a Value, p: &mut Projection<'_, '_>) -> Result<BTreeMap<&'a str, &'a Value>> {
    p.reserve(MAP_BASE)?; let mut out = BTreeMap::new();
    let mut add = |id: &'a str, value: &'a Value, p: &mut Projection<'_, '_>| -> Result<()> {
        if id.is_empty() || id.len() > 4096 { return Err("E_TYPE: bounded native identity".into()); }
        p.budget.charge(1 + (id.len() as u64).div_ceil(16), 0)?; p.reserve(MAP_ENTRY)?;
        if out.insert(id, value).is_some() { return Err("E_IDENTITY: duplicate native identity".into()); }
        Ok(())
    };
    match value {
        Value::Object(rows) => for (id, value) in rows { add(id, value, p)?; },
        Value::Array(rows) => for value in rows { add(text(value, "id")?, value, p)?; },
        Value::Null => {},
        _ => return Err("E_TYPE: keyed native records".into()),
    }
    drop(add); Ok(out)
}

fn order<'a>(records: &BTreeMap<&'a str, &'a Value>, p: &mut Projection<'_, '_>) -> Result<Vec<&'a str>> {
    let base = p.live; let count = records.len() as u64; let mut edge_count = 0u64;
    for record in records.values() {
        p.budget.charge(1, 0)?;
        if let Some(dependencies) = record["dependencies"].as_array() {
            edge_count = edge_count.checked_add(dependencies.len() as u64).ok_or("E_LIMIT: Theme dependencies")?;
        } else if !record["dependencies"].is_null() { return Err("E_TYPE: native dependency list".into()); }
    }
    // Bounds cover all actual keyed nodes/edges, simultaneous vector growth,
    // ready-set entries and the returned borrowed-ID vector. No Value is cloned.
    let bytes = count.checked_mul(4 * MAP_ENTRY + 128).and_then(|n| edge_count.checked_mul(2 * MAP_ENTRY + 64).and_then(|e| n.checked_add(e)))
        .and_then(|n| n.checked_add(6 * MAP_BASE)).ok_or("E_LIMIT: Theme dependency memory")?;
    p.reserve(bytes)?;
    let result = {
        let mut incoming = BTreeMap::<&str, usize>::new();
        let mut next = BTreeMap::<&str, Vec<&str>>::new(); let mut edges = BTreeSet::new();
        for (&id, record) in records {
            incoming.insert(id, 0);
            for value in record["dependencies"].as_array().into_iter().flatten() {
                p.budget.charge(1, 0)?;
                let dependency = value.as_str().ok_or("E_TYPE: native dependency identity")?;
                if !records.contains_key(dependency) { return Err("E_UNAVAILABLE: native dependency".into()); }
                if edges.insert((dependency, id)) {
                    *incoming.get_mut(id).ok_or("E_INTERNAL: Theme dependency counter")? += 1;
                    next.entry(dependency).or_default().push(id);
                }
            }
        }
        let mut ready = BTreeSet::new();
        for (&id, &incoming) in &incoming { p.budget.charge(1, 0)?; if incoming == 0 { ready.insert(id); } }
        let mut result = Vec::new(); result.try_reserve_exact(records.len())?;
        while let Some(id) = ready.pop_first() {
            p.budget.charge(1, 0)?; result.push(id);
            if let Some(children) = next.get(id) { for child in children {
                p.budget.charge(1, 0)?;
                let remaining = incoming.get_mut(child).ok_or("E_INTERNAL: Theme dependency counter")?;
                *remaining -= 1; if *remaining == 0 { ready.insert(child); }
            }}
        }
        if result.len() != records.len() { return Err("E_CONFLICT: cyclic native dependencies".into()); }
        result
    };
    let retained = (result.capacity() as u64).checked_mul(std::mem::size_of::<&str>() as u64).ok_or("E_LIMIT: Theme order extent")?;
    p.live = base.checked_add(retained).ok_or("E_LIMIT: retained Theme order")?; Ok(result)
}

fn number(value: &Value) -> Result<f64> { value.as_f64().filter(|v| v.is_finite()).ok_or_else(|| "E_TYPE: finite Theme quantity".into()) }

fn contains(array: &Value, value: &Value, p: &mut Projection<'_, '_>) -> Result<bool> {
    for candidate in array.as_array().ok_or("E_TYPE: native alternative list")? { if p.equal(candidate, value)? { return Ok(true); } }
    Ok(false)
}

fn applicable(rule: &Value, version: &Value, p: &mut Projection<'_, '_>) -> Result<Option<bool>> {
    let Some(conditions) = rule.get("conditions") else { return Ok(Some(true)); };
    let mut unknown = false;
    for condition in conditions.as_array().ok_or("E_TYPE: Theme applicability conditions")? {
        p.budget.charge(1, 0)?; let path = text(condition, "path")?;
        if !path.starts_with('/') || path.len() > 1024 { return Err("E_SCOPE: Theme applicability path".into()); }
        let Some(actual) = version.pointer(path) else { unknown = true; continue; };
        if actual.is_null() || actual["status"].as_str().is_some_and(|s| matches!(s, "unknown" | "conflicted" | "missing-evidence" | "unavailable")) {
            unknown = true; continue;
        }
        let pass = match condition["operator"].as_str() {
            Some("equals") => p.equal(actual, &condition["value"])?,
            Some("contains") => if actual.is_array() { contains(actual, &condition["value"], p)? } else { false },
            Some("range") => { let value = number(actual)?; value >= number(&condition["minimum"])? && value <= number(&condition["maximum"])? },
            _ => return Err("E_UNSUPPORTED: Theme applicability predicate".into()),
        };
        if !pass { return Ok(Some(false)); }
    }
    Ok(if unknown { None } else { Some(true) })
}

fn permits(shared: &Value, local: &Value, p: &mut Projection<'_, '_>) -> Result<bool> {
    if !local["obligation"].is_null() && !p.equal(&local["obligation"], &shared["obligation"])? { return Ok(false); }
    for field in ["scope", "dependencies", "verification", "authority"] {
        if let Some(value) = local.get(field) { if !p.equal(value, &shared[field])? { return Ok(false); } }
    }
    let policy = &shared["variation"];
    if policy["mode"] != "extend-role" { if let Some(value) = local.get("roles") { if !p.equal(value, &shared["roles"])? { return Ok(false); } } }
    for (name, value) in local["parameters"].as_object().into_iter().flatten() {
        if p.equal(value, &shared["parameters"][name])? { continue; }
        let variation = &policy["parameters"][name];
        let allowed = match variation["mode"].as_str() {
            Some("range") => { let value = number(value)?; value >= number(&variation["minimum"])? && value <= number(&variation["maximum"])? },
            Some("alternatives") => contains(&variation["values"], value, p)?,
            _ => false,
        };
        if !allowed { return Ok(false); }
    }
    // Match the portable resolver: a local parameter delta can inherit the main value.
    let inherited_value = local.get("value").unwrap_or(&shared["value"]);
    match policy["mode"].as_str() {
        Some("range") => { let value = number(inherited_value)?; Ok(value >= number(&policy["minimum"])? && value <= number(&policy["maximum"])?) },
        Some("alternatives") => contains(&policy["values"], inherited_value, p),
        Some("extend-role") => {
            for role in local["roles"].as_array().into_iter().flatten() { if !contains(&policy["roles"], role, p)? { return Ok(false); } }
            match local.get("value") { Some(value) => p.equal(value, &shared["value"]), None => Ok(true) }
        },
        Some("fixed") | None => match local.get("value") { Some(value) => p.equal(value, &shared["value"]), None => Ok(true) },
        _ => Err("E_UNSUPPORTED: Theme refinement policy".into()),
    }
}

/// Exact existing native inheritance predicate, independently executable
/// for a projected local delta. Used only to localise a failed whole-delta
/// resolution; it does not change Theme or introduce another rule system.
pub(crate) fn theme_refinement_probe(shared:&Value,local:&Value,budget:&mut Budget<'_>)->Result<bool>{
    let mut meter=Projection::new(budget)?;
    permits(shared,local,&mut meter)
}
fn theme_rule_values(applied: &mut Value, local: &Value, extend_roles: bool, p: &mut Projection<'_, '_>) -> Result<()> {
    if let Some(value) = local.get("value") { p.put_copy(applied, "value", value)?; }
    if let Some(value) = local.get("roles") {
        if extend_roles {
            if applied["roles"].is_null() { put!(p, applied, "roles", p.array()?); }
            let roles = applied.get_mut("roles").ok_or("E_INTERNAL: Theme role list")?;
            for role in value.as_array().ok_or("E_TYPE: Theme role refinement")? {
                if !contains(roles, role, p)? { push!(p, roles, p.copy(role)?); }
            }
        } else { p.put_copy(applied, "roles", value)?; }
    }
    if let Some(values) = local.get("parameters") {
        if applied["parameters"].is_null() { put!(p, applied, "parameters", p.object()?); }
        let parameters = applied.get_mut("parameters").ok_or("E_INTERNAL: Theme parameter map")?;
        for (name, value) in values.as_object().ok_or("E_TYPE: Theme parameter refinement map")? {
            p.put_copy(parameters, name, value)?;
        }
    }
    Ok(())
}

fn conflict(p: &mut Projection<'_, '_>, conflicts: &mut Value, field: &str, id: &str, code: &str) -> Result<()> {
    let mut value = p.object()?; put!(p, &mut value, field, p.string(id)?); put!(p, &mut value, "code", p.string(code)?);
    p.push(conflicts, value)
}

fn theme_components(shared: &Value, local: &Value, kind: &str, conflicts: &mut Value,
    p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live;
    let inherited = keyed(shared, p)?;
    let own = keyed(local, p)?;
    let entries = inherited.len().checked_add(own.len()).ok_or("E_LIMIT: Theme component roster")?;
    let indexes = p.live.checked_sub(base).ok_or("E_INTERNAL: Theme component indexes")?;
    let mut resolved = p.object()?;
    for (id, value) in &inherited { p.put_copy(&mut resolved, id, value)?; }
    for (id, value) in own {
        p.budget.charge(u64::from(usize::BITS-(entries+1).leading_zeros()).max(1),0)?;
        if let Some(previous) = inherited.get(id) {
            if !p.equal(previous, value)? {
                conflict(p, conflicts, kind, id, "E_SHARED_THEME_COMPONENT_SHADOW")?;
            }
        } else { p.put_copy(&mut resolved, id, value)?; }
    }
    drop(inherited); p.release(indexes)?;
    Ok(resolved)
}

fn resolve_theme(snapshot: &Value, id: &str, p: &mut Projection<'_, '_>) -> Result<Value> {
    resolve_theme_data(snapshot, domain(snapshot,"theme"), id, p)
}
fn resolve_theme_data(snapshot: &Value, theme: &Value, id: &str, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live;
    if let Some(projection) = snapshot.get("projection") {
        if projection["schema"] != "asterion.snapshot-projection/1" { return Err("E_TYPE: unsupported snapshot projection".into()); }
        let mut complete = false;
        for value in projection["theme"]["versions"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; complete |= value == id; }
        if projection["theme"]["sharedComplete"] != true || !complete {
            return Err("E_SCOPE_UNLOADED: shared Theme authority or the complete selected version was not read".into());
        }
    }
    let out = {
        if !theme.is_object() { return Err("E_UNAVAILABLE: Theme native authority".into()); }
        let legacy_versions;
        let version = if let Some(versions)=theme["versions"].as_object(){
            p.budget.charge(u64::from(usize::BITS-(versions.len()+1).leading_zeros()).max(1),0)?;
            versions.get(id).ok_or("E_UNAVAILABLE: internal Theme version")?
        }else{
            legacy_versions=keyed(&theme["versions"],p)?;
            *legacy_versions.get(id).ok_or("E_UNAVAILABLE: internal Theme version")?
        };
        // The atomic/molecular trace is part of the actual selected
        // version, not an inert arbitrary annotation. Existing observed
        // Themes without a trace remain valid.
        p.budget.check()?;
        crate::knowledge_native::theme_creation::validate(&version["composition"],p.budget)?;
        let shared = keyed(&theme["shared"]["rules"], p)?;
        let refinements = keyed(&version["delta"]["refinements"], p)?;
        let overrides = keyed(&version["delta"]["overrides"], p)?;
        let additions = keyed(&version["delta"]["additions"], p)?;
        let mut resolved = p.object()?; let mut origins = p.object()?; let mut conflicts = p.array()?;
        let sequence = order(&shared, p)?;
        let sequence_bytes = (sequence.capacity() as u64).checked_mul(std::mem::size_of::<&str>() as u64).ok_or("E_LIMIT: Theme order memory")?;
        for &rule_id in &sequence {
            p.budget.charge(1, 0)?; let rule = shared[rule_id];
            match applicable(rule, version, p)? {
                Some(false) => {
                    let mut origin = p.object()?; put!(p, &mut origin, "origin", p.string("shared")?);
                    put!(p, &mut origin, "state", p.string("inapplicable")?); p.put_copy(&mut origin, "conditions", &rule["conditions"])?;
                    p.put(&mut origins, rule_id, origin)?; continue;
                },
                None => { conflict(p, &mut conflicts, "rule", rule_id, "E_UNKNOWN_APPLICABILITY")?; continue; },
                Some(true) => {},
            }
            let mut applied = p.copy(rule)?; let mut origin = p.object()?;
            put!(p, &mut origin, "origin", p.string("shared")?); put!(p, &mut origin, "sharedRule", p.string(rule_id)?);
            if let Some(local) = refinements.get(rule_id) {
                if !permits(rule, local, p)? {
                    let mut failure = p.object()?; put!(p, &mut failure, "rule", p.string(rule_id)?);
                    put!(p, &mut failure, "code", p.string("E_ILLEGAL_REFINEMENT")?);
                    p.put_copy(&mut failure, "shared", rule)?; p.put_copy(&mut failure, "local", local)?; p.push(&mut conflicts, failure)?;
                    p.drop_value(applied)?; p.drop_value(origin)?; continue;
                }
                theme_rule_values(&mut applied, local, rule["variation"]["mode"] == "extend-role", p)?;
                put!(p, &mut origin, "origin", p.string("shared-specialization")?); put!(p, &mut origin, "version", p.string(id)?);
                p.put_copy(&mut origin, "local", local)?;
            }
            if let Some(local) = overrides.get(rule_id) {
                if !matches!(rule["obligation"].as_str(), Some("preferred" | "preference")) ||
                    (rule["variation"]["allowOverridePreference"] != true && rule["overrideAllowed"] != true) ||
                    local["authority"].as_str().is_none_or(str::is_empty) || local["rationale"].as_str().is_none_or(str::is_empty) ||
                    local.get("obligation").is_some_and(|class| class != &rule["obligation"]) {
                    conflict(p, &mut conflicts, "rule", rule_id, "E_UNAUTHORIZED_OVERRIDE")?;
                    p.drop_value(applied)?; p.drop_value(origin)?; continue;
                }
                theme_rule_values(&mut applied, local, false, p)?;
                p.drop_value(origin)?; origin = p.object()?;
                put!(p, &mut origin, "origin", p.string("authorized-preference-override")?);
                put!(p, &mut origin, "sharedRule", p.string(rule_id)?); put!(p, &mut origin, "version", p.string(id)?);
                for field in ["authority", "rationale"] { p.put_copy(&mut origin, field, &local[field])?; }
            }
            p.put(&mut origins, rule_id, origin)?; p.put(&mut resolved, rule_id, applied)?;
        }
        drop(sequence); p.release(sequence_bytes)?;
        for rule_id in refinements.keys().chain(overrides.keys()) {
            p.budget.charge(1, 0)?; if !shared.contains_key(rule_id) { conflict(p, &mut conflicts, "rule", rule_id, "E_UNKNOWN_SHARED_RULE")?; }
        }
        for (&rule_id, &rule) in &additions {
            p.budget.charge(1, 0)?;
            if shared.contains_key(rule_id) { conflict(p, &mut conflicts, "rule", rule_id, "E_SHADOWED_SHARED_AUTHORITY")?; continue; }
            let mut origin = p.object()?; put!(p, &mut origin, "origin", p.string("version-local")?); put!(p, &mut origin, "version", p.string(id)?);
            p.put(&mut origins, rule_id, origin)?; p.put_copy(&mut resolved, rule_id, rule)?;
        }
        let mut resolved_order = p.array()?;
        {
            let held = p.live; let records = keyed(&resolved, p)?;
            let table_bytes = MAP_BASE.checked_add((records.len() as u64).checked_mul(MAP_ENTRY).ok_or("E_LIMIT: Theme rule index")?).ok_or("E_LIMIT: Theme rule index")?;
            match order(&records, p) {
                Ok(order) => {
                    let bytes = (order.capacity() as u64).checked_mul(std::mem::size_of::<&str>() as u64).ok_or("E_LIMIT: Theme order memory")?;
                    for &id in &order { push!(p, &mut resolved_order, p.string(id)?); }
                    drop(order); p.release(bytes)?;
                },
                Err(error) => {
                    if fatal(error.as_ref()) { return Err(error); }
                    p.live = held.checked_add(table_bytes).ok_or("E_LIMIT: Theme dependency scope")?;
                    let mut failure = p.object()?; put!(p, &mut failure, "code", p.string("E_RESOLVED_DEPENDENCY")?);
                    put!(p, &mut failure, "reason", p.string(&error.to_string())?); p.push(&mut conflicts, failure)?;
                },
            }
            drop(records); p.release(table_bytes)?;
        }
        let mut content = if theme["shared"]["content"].is_object() { p.copy(&theme["shared"]["content"])? } else { p.object()? };
        for (role, value) in version["content"].as_object().into_iter().flatten() { p.put_copy(&mut content, role, value)?; }
        let mut objects = if theme["shared"]["objects"].is_object() { p.copy(&theme["shared"]["objects"])? } else { p.object()? };
        for (object_id, value) in version["objects"].as_object().into_iter().flatten() {
            if let Some(shared) = objects.get(object_id) { if !p.equal(shared, value)? { conflict(p, &mut conflicts, "object", object_id, "E_SHARED_OBJECT_SHADOW")?; continue; } }
            p.put_copy(&mut objects, object_id, value)?;
        }
        let shared_view = theme["versions"].as_object().map(|v| v.len())
            .or_else(|| theme["versions"].as_array().map(|v| v.len())).unwrap_or(0) > 1
            || snapshot["projection"]["theme"]["versionedContent"] == true;
        if shared_view && content.get("theme.variation").is_none() {
            put!(p, &mut content, "theme.variation", p.array()?);
        }
        for role in ["theme.identity", "theme.representations", "theme.systems", "theme.relations", "theme.versions"] {
            if content.get(role).is_none() && (!shared_view || role == "theme.versions") {
                if let Some(value) = snapshot["content"].get(role) { p.put_copy(&mut content, role, value)?; }
            }
            let complete=if let Some(ids)=content[role].as_array().filter(|ids|role=="theme.relations"||!ids.is_empty()){
                let workspace=MAP_BASE.checked_add(u64::try_from(ids.len())?.checked_mul(MAP_ENTRY)
                    .ok_or("E_LIMIT: resolved Theme content roster")?).ok_or("E_LIMIT: resolved Theme content roster")?;
                p.reserve(workspace)?;
                let mut unique=BTreeSet::new();
                let mut nonempty=true;
                for value in ids{
                    let Some(id)=value.as_str().filter(|id|!id.is_empty()&&id.len()<=4096)else{nonempty=false;break;};
                    p.budget.charge((id.len() as u64).saturating_add(1)
                        .saturating_mul(u64::from(usize::BITS-(unique.len()+1).leading_zeros()).max(1)),0)?;
                    if !unique.insert(id){nonempty=false;break;}
                }
                drop(unique);p.release(workspace)?;nonempty
            }else{false};
            if !complete{conflict(p,&mut conflicts,"role",role,"E_INCOMPLETE_RESOLVED_VERSION")?;}
        }
        let mut requirements = p.array()?;
        for (rule_id, rule) in resolved.as_object().ok_or("E_INTERNAL: resolved Theme rules")? {
            p.budget.charge(1, 0)?;
            if matches!(rule["obligation"].as_str(), Some("mandatory" | "prohibited")) {
                let mut value = p.object()?; put!(p, &mut value, "id", p.string(rule_id)?);
                for field in ["obligation", "verification", "scope"] { p.put_copy(&mut value, field, &rule[field])?; }
                p.push(&mut requirements, value)?;
            }
        }
        let systems = theme_components(&theme["systems"], &version["systems"], "system", &mut conflicts, p)?;
        let relations = theme_components(&theme["relations"], &version["relations"], "relation", &mut conflicts, p)?;
        let complete = conflicts.as_array().is_some_and(|a| a.is_empty());
        let mut out = p.object()?; let mut pin = p.object()?;
        for field in ["namespace", "revision"] { p.put_copy(&mut pin, field, &snapshot[field])?; }
        p.put(&mut out, "pin", pin)?; put!(p, &mut out, "version", p.string(id)?);
        put!(p, &mut out, "state", p.string(if complete { "resolved" } else { "conflict" })?);
        for (field, value) in [("rules", resolved), ("origins", origins), ("order", resolved_order), ("objects", objects),
            ("content", content), ("systems", systems), ("relations", relations),
            ("conflicts", conflicts), ("requiredVerification", requirements)] { p.put(&mut out, field, value)?; }
        put!(p, &mut out, "publication", p.string("not-committed")?);
        for key in ["identity", "source"] { p.put_copy(&mut out, key, &version[key])?; }
        p.put_copy(&mut out, "nativeRepresentations", &version["representations"])?;
        p.put_copy(&mut out, "composition", &version["composition"])?;
        p.put_copy(&mut out, "completeVersion", version)?;
        out
    };
    p.finish(base, &out)?; Ok(out)
}

pub fn resolve_theme_bounded(snapshot: &Value, version: &str, budget: &mut Budget<'_>) -> Result<Value> {
    if version.is_empty() || version.len() > 4096 { return Err("E_SCOPE: native Theme version identity".into()); }
    let mut projection = Projection::new(budget)?;
    resolve_theme(snapshot, version, &mut projection)
}

/// Resolve an exact staged canonical Theme payload without constructing
/// a second complete document or copying its object table.
pub(crate) fn resolve_theme_data_bounded(pin:&Value,theme:&Value,version:&str,budget:&mut Budget<'_>)->Result<Value>{
    if version.is_empty()||version.len()>4096{return Err("E_SCOPE: native Theme version identity".into());}
    let mut projection=Projection::new(budget)?;
    resolve_theme_data(pin,theme,version,&mut projection)
}

fn scoped_field(id: &str, path: Value, value: &Value, authority: &Value, p: &mut Projection<'_, '_>) -> Result<Value> {
    let mut out = p.object()?; p.put_copy(&mut out, "native", value)?; put!(p, &mut out, "object", p.string(id)?);
    p.put(&mut out, "nativePath", path)?; p.put_copy(&mut out, "authority", authority)?;
    put!(p, &mut out, "scope", p.string("selected-native-object")?); Ok(out)
}

fn character_correspondence(view: &View<'_>, feature: &str, p: &mut Projection<'_, '_>) -> Result<Value> {
    let base = p.live; let character = domain(view.snapshot, "character");
    if let Some(projection) = view.snapshot.get("projection") {
        let mut covered = false;
        for value in projection["character"]["correspondenceFor"].as_array().into_iter().flatten() { p.budget.charge(1, 0)?; covered |= value == feature; }
        if !covered { return Err("E_SCOPE_UNLOADED: Character feature correspondence set was not fully queried".into()); }
    }
    let feature_record = character["features"].get(feature).ok_or("E_UNAVAILABLE: Character feature")?;
    let mut matches = p.array()?;
    for edge in character["correspondences"].as_array().ok_or("E_TYPE: Character correspondence list")? {
        p.budget.charge(1, 0)?; if edge["feature"] != feature { continue; }
        let id = text(edge, "representation")?; let native = body(view.object(id, p)?);
        let mut value = p.object()?; put!(p, &mut value, "feature", p.string(feature)?); put!(p, &mut value, "representation", p.string(id)?);
        for key in ["locator", "frame", "tolerance", "scope", "visibility", "evidence"] { p.put_copy(&mut value, key, &edge[key])?; }
        p.put_copy(&mut value, "native", native)?; p.push(&mut matches, value)?;
    }
    let mut assertions = p.array()?;
    each_record(&view.snapshot["assertions"], p, |record, p| {
        if body(record)["subject"] == feature { push!(p, &mut assertions, p.copy(record)?); } Ok(())
    })?;
    let mut out = p.object()?; let mut pin = p.object()?;
    for key in ["namespace", "revision"] { p.put_copy(&mut pin, key, &view.snapshot[key])?; }
    p.put(&mut out, "pin", pin)?; p.put_copy(&mut out, "feature", feature_record)?;
    let empty = matches.as_array().is_some_and(|a| a.is_empty());
    p.put(&mut out, "assertions", assertions)?; p.put(&mut out, "correspondences", matches)?;
    put!(p, &mut out, "state", p.string(if empty { "unavailable-correspondence" } else { "resolved" })?);
    put!(p, &mut out, "receiverModified", p.scalar(Value::Bool(false))?);
    p.finish(base, &out)?; Ok(out)
}

pub fn select_bounded(snapshot: &Value, request: &Value, budget: &mut Budget<'_>) -> Result<Value> {
    guard(snapshot, request)?;
    if request.get("nativePath").is_some_and(|v| !v.is_null()) && request.get("feature").is_some_and(|v| !v.is_null()) {
        return Err("E_AMBIGUOUS: choose an exact native path or a semantic feature, not both".into());
    }
    let mut p = Projection::new(budget)?; let view = View::prepare(snapshot, request, &mut p)?;
    let id = text(request, "object")?; let object = view.object(id, &mut p)?;
    let mut selection_kind = None;
    for section in schema(profile_id(snapshot)?)?.1 {
        for slot in section.slots {
            let ids = role_refs(&view, slot.id, &mut p)?;
            if selection_kind.is_none() {
                for value in ids.as_array().ok_or("E_INTERNAL: selected native role")? {
                    p.budget.charge(1, 0)?; if value == id { selection_kind = Some((slot.id, slot.media)); break; }
                }
            }
            p.drop_value(ids)?;
        }
    }
    let (role, medium) = selection_kind.unwrap_or_else(||match object["type"].as_str(){
        Some("character:unaccepted-native-clinical-view")=>("private.clinical.view","illustration"),
        Some("character:unaccepted-native-clinical-panel")=>("private.clinical.panel","private-clinical-pair"),
        _=>("selected.native", "native"),
    });
    let content = card(&view, id, role, medium, &mut p, 0)?;
    let mut related = p.array()?;
    {
        let mut ids = BTreeSet::new(); p.reserve(MAP_BASE)?; let mut reserved = MAP_BASE;
        fn add<'a>(ids: &mut BTreeSet<&'a str>, value: &'a Value, reserved: &mut u64, id: &str, p: &mut Projection<'_, '_>, depth: u32) -> Result<()> {
            p.budget.charge(1, 0)?;
            if depth > p.budget.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: related native port depth".into()); }
            if let Some(values) = value.as_array() {
                for value in values { add(ids, value, reserved, id, p, depth + 1)?; }
                return Ok(());
            }
            if let Some(target) = value.as_str().or_else(|| value["object"].as_str()) {
                if target != id && !ids.contains(target) {
                    p.reserve(MAP_ENTRY)?; *reserved = reserved.checked_add(MAP_ENTRY).ok_or("E_LIMIT: related native identity memory")?;
                    ids.insert(target);
                }
            }
            Ok(())
        }
        for edge in content["relations"].as_array().ok_or("E_INTERNAL: selected relation projection")? {
            for key in ["subject", "target", "from", "to"] { add(&mut ids, &edge[key], &mut reserved, id, &mut p, 0)?; }
            for value in edge["ports"].as_object().into_iter().flat_map(|m| m.values()) { add(&mut ids, value, &mut reserved, id, &mut p, 0)?; }
        }
        for id in &ids {
            match view.object(id, &mut p) {
                Ok(object) => {
                let mut value = p.object()?; put!(&mut p, &mut value, "id", p.string(id)?);
                for key in ["type", "authority"] { p.put_copy(&mut value, key, &object[key])?; }
                p.put_copy(&mut value, "native", body(object))?; p.push(&mut related, value)?;
                },
                Err(error) if fatal(error.as_ref()) => return Err(error),
                Err(_) => {},
            }
        }
        drop(ids); p.release(reserved)?;
    }
    let mut feature_record = p.scalar(Value::Null)?; let mut correspondence = p.scalar(Value::Null)?; let mut feature_matches = p.array()?;
    if let Some(path) = request["nativePath"].as_str() {
        if !path.starts_with('/') || path.len() > 4096 { return Err("E_SCOPE: selected native path".into()); }
        let value = body(object).pointer(path).ok_or("E_REFERENT: selected native field")?;
        let pointer = p.string(path)?; let field = scoped_field(id, pointer, value, &object["authority"], &mut p)?;
        p.drop_value(feature_record)?; feature_record = field;
    }
    if let Some(feature) = request["feature"].as_str() {
        if feature.is_empty() || feature.len() > 4096 { return Err("E_SCOPE: selected native feature".into()); }
        if let Some(record) = snapshot["objects"].get(feature) {
            p.drop_value(feature_record)?; feature_record = p.object()?;
            put!(&mut p, &mut feature_record, "id", p.string(feature)?); p.put_copy(&mut feature_record, "native", body(record))?;
            for key in ["type", "authority"] { p.put_copy(&mut feature_record, key, &record[key])?; }
        } else if let Some(record) = snapshot["data"]["character"]["features"].get(feature).or_else(|| snapshot["knowledge"]["character"]["features"].get(feature)) {
            p.drop_value(feature_record)?; feature_record = p.copy(record)?;
        }
        if feature_record.is_null() {
            for path in ["/entries", "/leaves", "/nodes", "/rules", "/controls", "/form/states", "/eras", "/drivers", "/features",
                "/events", "/score/events", "/alignment/events", "/alignment/words", "/alignment/phones", "/regions", "/layers", "/paths"] {
                p.budget.charge(1, 0)?;
                if let Some(values) = body(object).pointer(path) {
                    if let Some(value) = values.get(feature) {
                        let pointer = p.pointer(path, feature)?;
                        let value = scoped_field(id, pointer, value, &object["authority"], &mut p)?; p.push(&mut feature_matches, value)?;
                    }
                    for (index, value) in values.as_array().into_iter().flatten().enumerate() {
                        p.budget.charge(1, 0)?;
                        if value["id"] == feature {
                            p.reserve(32)?; let ordinal = index.to_string(); let pointer = p.pointer(path, &ordinal)?; drop(ordinal); p.release(32)?;
                            let value = scoped_field(id, pointer, value, &object["authority"], &mut p)?; p.push(&mut feature_matches, value)?;
                        }
                    }
                }
            }
            if feature_matches.as_array().is_some_and(|a| a.len() == 1) {
                p.drop_value(feature_record)?; feature_record = p.copy(&feature_matches[0])?;
            }
        }
        if profile_id(snapshot)? == "K01" && (snapshot["data"]["character"]["features"].get(feature).is_some() || snapshot["knowledge"]["character"]["features"].get(feature).is_some()) {
            let value = character_correspondence(&view, feature, &mut p)?; p.drop_value(correspondence)?; correspondence = value;
        }
    }
    let feature_relations = if let Some(feature) = request["feature"].as_str() { relationships(&view, feature, &mut p)? } else { p.array()? };
    let mut selection = p.copy(&content["handle"])?;
    if let Some(feature) = request.get("feature").filter(|v| !v.is_null()) { p.put_copy(&mut selection, "feature", feature)?; }
    if let Some(path) = request.get("nativePath") { p.put_copy(&mut selection, "nativePath", path)?; }
    let mut context = p.object()?; p.put_copy(&mut context, "native", body(object))?;
    p.put_copy(&mut context, "relations", &content["relations"])?;
    for key in ["requirements", "dependencies", "variation", "interaction", "verification", "evidence"] { p.put_copy(&mut context, key, &body(object)[key])?; }
    if role == "theme.systems" {
        // Keep the selected object's independent authority intact. Expose
        // resolved rules and their attribution beside it, not in its payload.
        let resolved = view.resolved.as_ref().unwrap_or(&snapshot["resolvedTheme"]);
        if resolved["state"] == "resolved" {
            let mut scope = p.object()?;
            for key in ["pin", "version", "rules", "origins", "requiredVerification"] {
                p.put_copy(&mut scope, key, &resolved[key])?;
            }
            p.put(&mut context, "resolvedTheme", scope)?;
        }
    }
    let mut out = p.object()?;
    for (field, value) in [("selection", selection), ("content", content), ("related", related), ("featureRecord", feature_record),
        ("correspondence", correspondence), ("featureRelations", feature_relations), ("featureMatches", feature_matches), ("context", context)] { p.put(&mut out, field, value)?; }
    p.put_copy(&mut out, "feature", &request["feature"])?; put!(&mut p, &mut out, "version", view.version_value(&mut p)?);
    if let Some(projection) = snapshot.get("projection") { p.put_copy(&mut out, "projection", projection)?; }
    p.budget.check()?; Ok(out)
}

fn failure(p: &mut Projection<'_, '_>, failures: &mut Value, fields: &[(&str, &str)]) -> Result<()> {
    let mut value = p.object()?;
    for (name, content) in fields { put!(p, &mut value, name, p.string(content)?); }
    p.push(failures, value)
}

fn native_content(view: &View<'_>, value: &Value, medium: &str, p: &mut Projection<'_, '_>) -> Result<bool> {
    p.budget.charge(1, 0)?;
    if let Some(resource) = value["resource"].as_str().or_else(|| value["media"]["resource"].as_str()) {
        if view.snapshot.get("projection").is_some() && view.snapshot["resources"].get(resource).is_none() {
            // A resource metadata record is itself a native Object. Its checked
            // absence is different from an omitted sparse snapshot entry.
            match view.object(resource, p) {
                Ok(record) => if body(record)["size"].as_u64().is_some_and(|n| n > 0) && body(record)["sha256"].as_str().is_some() { return Ok(true); },
                Err(error) if fatal(error.as_ref()) => return Err(error),
                Err(_) => {},
            }
        }
    }
    if medium=="animation"{if let Some(frames)=value["frames"].as_array(){p.budget.charge(u64::try_from(frames.len())?,0)?;}}
    Ok(super::has_native_content(view.snapshot, value, medium))
}

fn character_voice_admission(view: &View<'_>, p: &mut Projection<'_, '_>, failures: &mut Value, incomplete: &mut Value,
    inspected: &mut BTreeSet<String>) -> Result<Value> {
    let identities = role_refs(view, "character.identity", p)?;
    let samples = role_refs(view, "character.voice.samples", p)?;
    let mechanisms = role_refs(view, "character.voice.mechanisms", p)?;
    let identity = match identities.as_array().and_then(|rows| rows.first()).and_then(Value::as_str) {
        Some(id) => match view.object(id, p) { Ok(value) => body(value), Err(error) if fatal(error.as_ref()) => return Err(error), Err(_) => &Value::Null },
        None => &Value::Null,
    };
    let recorded = &identity["voice"]["availability"];
    let declared = recorded["schema"] == "asterion.character-vocal-availability/1";
    let sample_count = samples.as_array().ok_or("E_TYPE: Character voice samples")?.len();
    for reference in samples.as_array().ok_or("E_TYPE: Character voice samples")? {
        let id = reference.as_str().ok_or("E_TYPE: Character voice sample identity")?;
        if !inspected.contains(id) { p.reserve(MAP_ENTRY.checked_add(id.len() as u64).ok_or("E_LIMIT: inspected vocal object")?)?; inspected.insert(id.to_owned()); }
        let sample = match view.object(id, p) {
            Ok(value) => body(value), Err(error) if fatal(error.as_ref()) => return Err(error),
            Err(_) => { failure(p, failures, &[("object", id), ("code", "E_VOICE_SAMPLE_UNAVAILABLE")])?; continue; },
        };
        if !sample["mime"].as_str().is_some_and(|mime| mime.starts_with("audio/")) || !native_content(view, sample, "audio", p)? {
            failure(p, failures, &[("object", id), ("code", "E_VOICE_SAMPLE_UNPLAYABLE")])?;
        }
        if declared && (sample["attribution"]["canonicalIdentity"].as_str().or_else(|| sample["attribution"]["character"].as_str()) != identity["canonicalForm"].as_str()
            || !sample["evidence"].as_array().is_some_and(|rows| !rows.is_empty()) || (sample["source"].is_null() && sample["provenance"].is_null())) {
            failure(p, failures, &[("object", id), ("code", "E_VOICE_ATTRIBUTION_UNAVAILABLE")])?;
        }
    }
    for reference in mechanisms.as_array().ok_or("E_TYPE: Character vocal mechanisms")? {
        p.budget.charge(1, 0)?;
        let id = reference.as_str().ok_or("E_TYPE: Character vocal mechanism identity")?;
        if !inspected.contains(id) { p.reserve(MAP_ENTRY.checked_add(id.len() as u64).ok_or("E_LIMIT: inspected vocal mechanism")?)?; inspected.insert(id.to_owned()); }
        if view.snapshot["mechanisms"].get(id).or_else(|| view.snapshot["objects"].get(id)).is_none() {
            if view.snapshot.get("projection").is_some() { return Err("E_SCOPE_UNLOADED: Character vocal mechanism needed for admission".into()); }
            failure(p, failures, &[("object", id), ("code", "E_VOCAL_MECHANISM_UNAVAILABLE")])?;
        }
    }
    let public = view.snapshot["operations"]["character.voice"].as_str();
    let public_present = public.is_some_and(|id| view.snapshot["mechanisms"].get(id).or_else(|| view.snapshot["objects"].get(id)).is_some());
    let realization = public_present && mechanisms.as_array().is_some_and(|rows| rows.iter().any(|id| id.as_str() == public));
    if public.is_some() && (!realization || identity["voice"]["publicOperation"].as_str() != public) {
        failure(p, failures, &[("role", "character.voice.mechanisms"), ("code", "E_UNBOUND_VOCAL_IDENTITY")])?;
    }
    let mut incomplete_regimes = 0usize;
    if let Some(regimes) = identity["voice"]["coverage"]["regimes"].as_array() {
        for regime in regimes {
            p.budget.charge(1, 0)?;
            if matches!(regime["state"].as_str(), Some("missing-independent-aligned-evidence" | "unsupported-acoustic-fit")) {
                let register = regime["register"].as_str().filter(|value| !value.is_empty()).ok_or("E_TYPE: actual incomplete vocal register")?;
                let state = regime["state"].as_str().ok_or("E_TYPE: actual vocal acquisition state")?;
                incomplete_regimes = incomplete_regimes.checked_add(1).ok_or("E_LIMIT: vocal register count")?;
                failure(p, incomplete, &[("role", "character.voice.regime"), ("register", register), ("state", state), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?;
                let mut retained = false;
                if let Some(rows) = recorded["missingObligations"].as_array() {
                    for row in rows {
                        p.budget.charge(1, 0)?;
                        if row["role"] == "character.voice.regime" && row["register"].as_str() == Some(register) && row["state"].as_str() == Some(state) { retained = true; }
                    }
                }
                if declared && !retained { failure(p, failures, &[("role", "character.voice"), ("code", "E_UNRECORDED_VOCAL_REGIME")])?; }
            }
        }
    }
    let complete = sample_count > 0 && realization && incomplete_regimes == 0;
    if declared {
        let scope = recorded["scope"] == "currently-retained-authorized-knowledge" && recorded["canonicalIdentity"].is_string()
            && recorded["canonicalIdentity"] == identity["canonicalForm"];
        let state = recorded["state"].as_str();
        let state_valid = if complete { state == Some("acquired") } else if sample_count > 0 || !mechanisms.as_array().is_some_and(|rows| rows.is_empty()) {
            state == Some("partial")
        } else { matches!(state, Some("missing-evidence" | "unsupported")) };
        let unsupported_scoped = state != Some("unsupported") || (recorded["unsupportedEvidence"].as_array().is_some_and(|rows| !rows.is_empty()) && recorded["reason"].is_string());
        let refs = p.equal(&recorded["sampleObjects"], &samples)? && p.equal(&recorded["mechanismObjects"], &mechanisms)?;
        if !scope || !state_valid || !unsupported_scoped || !refs || recorded["sampleCount"].as_u64() != Some(sample_count as u64)
            || recorded["playbackAvailable"].as_bool() != Some(sample_count > 0) || recorded["identityRealizationAvailable"].as_bool() != Some(realization)
            || recorded["constructionComplete"].as_bool() != Some(complete) || recorded["identityMechanism"].as_str() != public {
            failure(p, failures, &[("role", "character.voice"), ("code", "E_INCONSISTENT_VOCAL_AVAILABILITY")])?;
        }
        let expected_missing = incomplete_regimes.checked_add(if sample_count == 0 { 1 } else { 0 }).and_then(|value| value.checked_add(if realization { 0 } else { 1 }))
            .ok_or("E_LIMIT: actual vocal missing obligations")?;
        if recorded["missingObligations"].as_array().map(Vec::len) != Some(expected_missing) {
            failure(p, failures, &[("role", "character.voice"), ("code", "E_INCONSISTENT_VOCAL_OBLIGATIONS")])?;
        }
    } else if !complete {
        // Historical complete packs remain readable. A newly partial pack must
        // explicitly retain the missing state; empty roles alone prove nothing.
        failure(p, failures, &[("role", "character.voice"), ("code", "E_VOCAL_AVAILABILITY_UNRECORDED")])?;
    }
    if sample_count == 0 { failure(p, incomplete, &[("role", "character.voice.samples"), ("state", "missing-evidence"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    if !realization { failure(p, incomplete, &[("role", "character.voice.mechanisms"), ("state", "not-acquired"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    let mut result = p.object()?;
    put!(p, &mut result, "scope", p.string("actual-retained-content-and-bindings")?);
    put!(p, &mut result, "sampleCount", p.scalar(Value::from(sample_count as u64))?);
    put!(p, &mut result, "playbackAvailable", p.scalar(Value::Bool(sample_count > 0))?);
    put!(p, &mut result, "identityRealizationAvailable", p.scalar(Value::Bool(realization))?);
    put!(p, &mut result, "constructionComplete", p.scalar(Value::Bool(complete))?);
    put!(p, &mut result, "incompleteRegimes", p.scalar(Value::from(incomplete_regimes as u64))?);
    put!(p, &mut result, "independentVocalAcceptance", p.string(if complete { "required" } else { "incomplete" })?);
    p.put_copy(&mut result, "canonicalIdentity", &identity["canonicalForm"])?;
    p.drop_value(identities)?; p.drop_value(samples)?; p.drop_value(mechanisms)?;
    Ok(result)
}

/// K05 can retain a musically useful study before its vocal identity is
/// acquired. Report actual content and bound operation independently of the
/// structural admission of the rest of the Artist. The presence of a Voice
/// tab, spectral treatment, or a proposed alias is not a vocal package.
fn artist_voice_admission(view: &View<'_>, p: &mut Projection<'_, '_>, incomplete: &mut Value) -> Result<Value> {
    let samples = role_refs(view, "artist.voice.samples", p)?;
    let mechanisms = role_refs(view, "artist.voice.mechanisms", p)?;
    let statuses = role_refs(view, "artist.voice.status", p)?;
    let public = view.snapshot["operations"]["artist.voice"].as_str();
    let recorded = match statuses.as_array().and_then(|r| r.first()).and_then(Value::as_str) {
        Some(id) => match view.object(id, p) {
            Ok(value) => body(value), Err(error) if fatal(error.as_ref()) => return Err(error), Err(_) => &Value::Null,
        },
        None => &Value::Null,
    };
    let canonical = recorded["canonicalIdentity"].as_str().filter(|s|!s.is_empty());
    let mut playable = 0usize;
    let mut attributed = 0usize;
    for id in samples.as_array().ok_or("E_TYPE: Artist samples")?.iter().filter_map(Value::as_str) {
        p.budget.charge(1, 0)?;
        let value = match view.object(id, p) {
            Ok(value) => body(value), Err(error) if fatal(error.as_ref()) => return Err(error), Err(_) => continue,
        };
        // Full-provider representations link an audio resource. Native
        // acquired fit resources can themselves own the exact audio chunks.
        let directly_retained = value["chunks"].as_array().is_some_and(|r| !r.is_empty())
            && value["size"].as_u64().is_some_and(|n| n > 0) && value["sha256"].is_string();
        if value["mime"].as_str().is_some_and(|m| m.starts_with("audio/"))
            && (directly_retained || native_content(view, value, "audio", p)?) {
            playable += 1;
            if canonical.is_some() && value["attribution"]["canonicalIdentity"].as_str() == canonical
                && value["evidence"].as_array().is_some_and(|rows|!rows.is_empty())
                && (!value["source"].is_null() || !value["provenance"].is_null()) { attributed += 1; }
        }
    }
    let bound = public.is_some_and(|id| {
        mechanisms.as_array().is_some_and(|rows| rows.iter().any(|r| r.as_str() == Some(id)))
            && view.snapshot["mechanisms"].get(id).map(body).is_some_and(|native|
                native["contract"]["inputs"]["performance"]["semantic_id"] == "asterion:voice/performance"
                && native["contract"]["outputs"]["vocalState"]["semantic_id"] == "asterion:voice/realization"
                && native.get("body").is_some())
    });
    let declared = recorded["schema"] == "asterion.artist-vocal-availability/1";
    let coverage = &recorded["coverage"];
    let mut missing_regimes = 0usize;
    for regime in coverage["regimes"].as_array().into_iter().flatten() {
        p.budget.charge(1, 0)?;
        if matches!(regime["state"].as_str(), Some("missing-independent-aligned-evidence" | "unsupported-acoustic-fit")) {
            missing_regimes += 1;
        }
    }
    let coverage_incomplete = missing_regimes > 0 || coverage["state"].as_str().is_none_or(|s| matches!(s, "partial" | "unsupported" | "missing-evidence" | "unassessed"));
    let status_matches = declared && recorded["sampleCount"].as_u64() == Some(playable as u64)
        && recorded["playbackAvailable"].as_bool() == Some(playable > 0)
        && recorded["identityRealizationAvailable"].as_bool() == Some(bound)
        && recorded["identityMechanism"].as_str() == public
        && p.equal(&recorded["sampleObjects"], &samples)?;
    let acquired = playable > 0 && attributed == playable && bound && status_matches && !coverage_incomplete
        && matches!(recorded["state"].as_str(), Some("acquired" | "acquired-unaccepted"))
        && recorded["constructionComplete"] != false;
    let state = if acquired { "acquired-unaccepted" } else if playable > 0 || bound { "partial" }
        else { "missing-evidence" };
    if playable == 0 { failure(p, incomplete, &[("role", "artist.voice.samples"), ("state", "missing-evidence"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    if attributed < playable { failure(p, incomplete, &[("role", "artist.voice.attribution"), ("state", "unverified"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    if !bound { failure(p, incomplete, &[("role", "artist.voice.mechanisms"), ("state", "not-acquired"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    if coverage_incomplete { failure(p, incomplete, &[("role", "artist.voice.coverage"), ("state", "partial"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    if !status_matches { failure(p, incomplete, &[("role", "artist.voice.status"), ("state", "unverified"), ("code", "E_VOCAL_OBLIGATION_INCOMPLETE")])?; }
    let mut result = p.object()?;
    put!(p, &mut result, "state", p.string(state)?);
    put!(p, &mut result, "sampleCount", p.scalar(Value::from(playable as u64))?);
    put!(p, &mut result, "attributedSampleCount", p.scalar(Value::from(attributed as u64))?);
    put!(p, &mut result, "playbackAvailable", p.scalar(Value::Bool(playable > 0))?);
    put!(p, &mut result, "identityRealizationAvailable", p.scalar(Value::Bool(bound))?);
    put!(p, &mut result, "constructionComplete", p.scalar(Value::Bool(acquired))?);
    put!(p, &mut result, "incompleteRegimes", p.scalar(Value::from(missing_regimes as u64))?);
    put!(p, &mut result, "independentVocalAcceptance", p.string(if acquired { "required" } else { "incomplete" })?);
    p.drop_value(samples)?; p.drop_value(mechanisms)?; p.drop_value(statuses)?;
    Ok(result)
}

/// Structural source admission remains explicitly separate from the future
/// independent behavior, quality and owner UX evidence. This path shares the
/// caller's real work/memory/cancellation grant rather than starting a budget.
pub fn validate_bounded(snapshot: &Value, request: &Value, budget: &mut Budget<'_>) -> Result<Value> {
    guard(snapshot, request)?; let mut p = Projection::new(budget)?;
    let view = View::prepare(snapshot, request, &mut p)?; let id = profile_id(snapshot)?;
    let mut failures = p.array()?; let mut incomplete = p.array()?; let mut vocal_availability = None;
    let mut inspected = BTreeSet::<String>::new(); p.reserve(MAP_BASE)?;
    for section in schema(id)?.1 {
        for slot in section.slots {
            let references = role_refs(&view, slot.id, &mut p)?;
            let ids = references.as_array().ok_or("E_INTERNAL: admission content references")?;
            if (slot.required && ids.is_empty()) || (!slot.multiple && ids.len() > 1) {
                let mut value = p.object()?; put!(&mut p, &mut value, "role", p.string(slot.id)?);
                put!(&mut p, &mut value, "code", p.string("E_CARDINALITY")?);
                put!(&mut p, &mut value, "count", p.scalar(Value::from(ids.len() as u64))?); p.push(&mut failures, value)?;
            }
            for value in ids {
                p.budget.charge(1, 0)?; let object_id = value.as_str().ok_or("E_TYPE: native admission identity")?;
                if !inspected.contains(object_id) {
                    p.reserve(MAP_ENTRY.checked_add(object_id.len() as u64).ok_or("E_LIMIT: admission identity set")?)?;
                    inspected.insert(object_id.to_owned());
                }
                // Artist vocal mechanisms are actual signed mechanism
                // records, not presentation objects. Their fixed Voice slot
                // must not make an otherwise valid vocal Artist unopenable.
                let vocal_mechanism = id == "K05" && slot.id == "artist.voice.mechanisms";
                let object = match if vocal_mechanism {
                    view.snapshot["mechanisms"].get(object_id).map(Ok).unwrap_or_else(||view.object(object_id, &mut p))
                } else { view.object(object_id, &mut p) } {
                    Ok(value) => value,
                    Err(error) if fatal(error.as_ref()) => return Err(error),
                    Err(_) => { failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_MISSING_OBJECT")])?; continue; },
                };
                let native = body(object);
                // Repacking an unaccepted drawing into a fresh unmarked K01
                // is not independent clinical admission. Review records live
                // outside content; their visible pigment keys prove no role.
                if id == "K01" && matches!(object["type"].as_str(), Some(
                    "character:unaccepted-native-clinical-view" | "character:unaccepted-native-clinical-panel" |
                    "character:unaccepted-original-semantic-observation")) {
                    failure(&mut p, &mut failures, &[("object", object_id), ("role", slot.id),
                        ("code", "E_PRIVATE_CLINICAL_CONTENT")])?;
                    continue;
                }
                if !native_content(&view, native, slot.media, &mut p)? {
                    failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_MISSING_NATIVE_CONTENT")])?;
                }
                if slot.media == "illustration" {
                    for field in ["palette", "legend"] {
                        if native.get(field).is_none_or(Value::is_null) {
                            failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_ILLUSTRATION_ATTACHMENT"), ("missing", field)])?;
                        }
                    }
                    if native["construction"]["method"] == "crop" || native["independent"] == false {
                        failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_INDEPENDENT_ILLUSTRATION_REQUIRED")])?;
                    }
                }
                if slot.media == "independent-asset" {
                    for (dimension, medium) in [("2d", "illustration"), ("3d", "mesh")] {
                        let linked = if let Some(id) = native["representations"][dimension].as_str() {
                            match view.object(id, &mut p) {
                                Ok(value) => Some(value), Err(error) if fatal(error.as_ref()) => return Err(error), Err(_) => None,
                            }
                        } else { None };
                        let complete = match linked { Some(value) => native_content(&view, body(value), medium, &mut p)?, None => false };
                        if !complete { failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_INDEPENDENT_ASSET"), ("missing", dimension)])?; }
                    }
                    if native["isolation"]["includesCharacterBody"] == true {
                        failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_ASSET_BODY_NOT_ISOLATED")])?;
                    }
                }
                if slot.media == "theme-system" {
                    for field in ["requirements", "dependencies", "variation", "interaction", "verification"] {
                        if native.get(field).is_none() {
                            failure(&mut p, &mut failures, &[("object", object_id), ("code", "E_THEME_SYSTEM_DIMENSION"), ("missing", field)])?;
                        }
                    }
                }
                for (name, action) in native["actions"].as_object().into_iter().flatten() {
                    p.budget.charge(1, 0)?;
                    let operation = action.as_str().or_else(|| action["operation"].as_str()).ok_or("E_TYPE: native admission action")?;
                    let declaration = snapshot["operations"].get(operation).or_else(|| snapshot["mechanisms"].get(operation)).or_else(|| snapshot["objects"].get(operation));
                    let bound = match declaration {
                        Some(Value::String(id)) => {
                            let present = snapshot["mechanisms"].get(id).or_else(|| snapshot["objects"].get(id)).is_some();
                            if !present && snapshot.get("projection").is_some() { return Err("E_SCOPE_UNLOADED: action mechanism needed for admission".into()); }
                            present
                        },
                        Some(_) => true, None => false,
                    };
                    if !bound { failure(&mut p, &mut failures, &[("object", object_id), ("action", name), ("code", "E_UNBOUND_ACTION")])?; }
                }
            }
            p.drop_value(references)?;
        }
    }
    if id == "K01" {
        vocal_availability = Some(character_voice_admission(&view, &mut p, &mut failures, &mut incomplete, &mut inspected)?);
    }
    if id == "K05" {
        vocal_availability = Some(artist_voice_admission(&view, &mut p, &mut incomplete)?);
    }
    if id == "K07" {
        let taxonomy = domain(snapshot, "taxonomy");
        for field in ["families", "terms"] {
            if taxonomy.get(field).is_none() { failure(&mut p, &mut failures, &[("role", field), ("code", "E_TAXONOMY_CONTENT")])?; }
        }
        if !taxonomy["candidates"].is_object() && !(taxonomy["candidateObjects"]["table"] == "objects" &&
            taxonomy["candidateObjects"]["nativeType"] == "taxonomy:candidate" && taxonomy["candidateObjects"]["count"].as_u64().is_some() && snapshot["operations"].get("taxonomy.page").is_some()) {
            failure(&mut p, &mut failures, &[("role", "candidates"), ("code", "E_TAXONOMY_CANONICAL_PAGE_PATH")])?;
        }
    }
    let mut independent = BTreeMap::<&str, u64>::new(); p.reserve(MAP_BASE)?;
    for object_id in &inspected {
        p.budget.charge(1, 0)?;
        let object = match view.object(object_id, &mut p) {
            Ok(value) => value, Err(error) if fatal(error.as_ref()) => return Err(error), Err(_) => continue,
        };
        if let Some(resource) = body(object)["resource"].as_str() {
            if !independent.contains_key(resource) { p.reserve(MAP_ENTRY)?; }
            let count = independent.entry(resource).or_default(); *count = count.checked_add(1).ok_or("E_LIMIT: shared native resources")?;
        }
    }
    let complete = failures.as_array().is_some_and(|a| a.is_empty());
    let mut out = p.object()?; put!(&mut p, &mut out, "profile", p.string(id)?); p.put_copy(&mut out, "revision", &snapshot["revision"])?;
    put!(&mut p, &mut out, "scope", p.string("content-and-native-action-bindings")?);
    put!(&mut p, &mut out, "state", p.string(if complete { "structurally-admissible" } else { "incomplete" })?);
    p.put(&mut out, "failures", failures)?;
    p.put(&mut out, "incompleteCapabilities", incomplete)?;
    if let Some(availability) = vocal_availability { p.put(&mut out, "vocalAvailability", availability)?; }
    let mut inspected_out = p.array()?; for id in &inspected { push!(&mut p, &mut inspected_out, p.string(id)?); }
    p.put(&mut out, "inspectedObjects", inspected_out)?;
    let mut resources = p.object()?; for (id, count) in independent { put!(&mut p, &mut resources, id, p.scalar(Value::from(count))?); }
    p.put(&mut out, "sharedResourceReferences", resources)?;
    let mut remaining = p.array()?;
    for obligation in ["actual-behavior-witnesses", "native-operation-and-output-quality", "populated-device-ux-and-owner-acceptance"] {
        push!(&mut p, &mut remaining, p.string(obligation)?);
    }
    if id == "K01" { push!(&mut p, &mut remaining, p.string("independent-Character-vocal-evidence-coverage-and-quality")?); }
    if id == "K05" { push!(&mut p, &mut remaining, p.string("independent-Artist-vocal-evidence-coverage-and-quality")?); }
    p.put(&mut out, "remainingAdmission", remaining)?;
    for key in ["implementationComplete", "runtimeVerified"] { put!(&mut p, &mut out, key, p.scalar(Value::Bool(false))?); }
    if let Some(projection) = snapshot.get("projection") { p.put_copy(&mut out, "projection", projection)?; }
    p.budget.check()?; Ok(out)
}

