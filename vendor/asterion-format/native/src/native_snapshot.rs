//! Revision-pinned, allocation-admitted projections for the existing viewer.
//!
//! Role enumeration and object hydration are separate operations. A selected
//! object does not seed every object in the profile. Relation completeness is
//! asserted only after an exhaustive verified scan; this module does not claim
//! that a disposable adjacency index exists when the package has none.
use super::*;

const MAP: u64 = 1024;
const ENTRY: u64 = 384;
const CARD: u8 = 1;
const EXPAND: u8 = 2;

fn native(value: &Value) -> &Value {
    value.get("payload").or_else(|| value.get("value")).or_else(|| value.get("native")).unwrap_or(value)
}
fn amount(value: &Value, maximum: u64) -> Result<u64> {
    crate::native_program::value_bytes(value, maximum, 0)
}
fn at_memory<T>(budget: &mut Budget<'_>, memory: u64, call: impl FnOnce(&mut Budget<'_>) -> Result<T>) -> Result<T> {
    let previous = budget.limits.memory_bytes;
    budget.limits.memory_bytes = previous.min(memory);
    let result = call(budget);
    budget.limits.memory_bytes = previous;
    result
}

struct Projection<'a, 'b, 'c> {
    session: &'a NativeSession,
    source: &'a PackageSnapshot,
    lease: Option<&'a operative::leases::Lease>,
    budget: &'b mut Budget<'c>,
    maximum: u64,
    retained: u64,
    snapshot: Value,
    pending: BTreeMap<String, u8>,
    loaded: BTreeMap<String, u8>,
    incident: BTreeSet<String>,
    absent: BTreeSet<String>,
}
impl Projection<'_, '_, '_> {
    fn output_only(&self) -> bool {
        self.session.output_only && self.source.namespace() == self.session.source.namespace() && self.source.revision() == self.session.source.revision()
    }
    fn remaining(&self) -> Result<u64> {
        self.maximum.checked_sub(self.retained).filter(|bytes| *bytes >= 4096)
            .ok_or_else(|| "E_RESOURCE_EXHAUSTED: scoped snapshot retained state".into())
    }
    fn reserve(&mut self, bytes: u64) -> Result<()> {
        self.budget.charge(bytes.div_ceil(64).max(1), 0)?;
        self.retained = self.retained.checked_add(bytes).filter(|bytes| *bytes <= self.maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: aggregate scoped snapshot memory")?;
        Ok(())
    }
    fn copy(&mut self, value: &Value) -> Result<Value> {
        self.reserve(amount(value, self.remaining()?)?)?;
        Ok(value.clone())
    }
    fn put(&mut self, field: &str, value: Value) -> Result<()> {
        self.reserve(ENTRY.checked_add(field.len() as u64).ok_or("E_LIMIT: snapshot field")?)?;
        self.snapshot.as_object_mut().ok_or("E_INTERNAL: snapshot root")?.insert(field.into(), value);
        Ok(())
    }
    fn queue(&mut self, id: &str, flags: u8) -> Result<()> {
        self.budget.charge(1, 0)?;
        let Ok(semantic) = SemanticId::from_str(id) else { return Ok(()); };
        if semantic.namespace.to_string() != self.source.namespace() { return Ok(()); }
        let previous = self.loaded.get(id).copied().unwrap_or(0);
        let missing = flags & !previous;
        if self.loaded.contains_key(id) && missing == 0 { return Ok(()); }
        if let Some(value) = self.pending.get_mut(id) { *value |= flags; return Ok(()); }
        self.reserve(ENTRY.checked_add(id.len() as u64).ok_or("E_LIMIT: snapshot reference index")?)?;
        self.pending.insert(id.into(), flags);
        Ok(())
    }
    fn refs(&mut self, value: &Value, flags: u8, depth: u32) -> Result<()> {
        self.budget.charge(1, 0)?;
        if depth > self.budget.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: scoped native reference depth".into()); }
        match value {
            Value::String(id) => self.queue(id, flags)?,
            Value::Array(values) => for value in values { self.refs(value, flags, depth + 1)?; },
            Value::Object(values) => for (key, value) in values {
                // These retained statements describe another authority or an
                // evidence source. Following them is a separate user query,
                // never implicit permission to open another file or history.
                if matches!(key.as_str(), "authority" | "provenance" | "evidence" | "sourcePins" | "pins" | "dependencies" | "source" | "chunks") { continue; }
                self.refs(value, flags, depth + 1)?;
            },
            _ => {},
        }
        Ok(())
    }
    fn role(&mut self, role: &str) -> Result<()> {
        // Clone only the role's identifiers, with their allocation admitted.
        // The large records named by other roles remain outside this scope.
        let bytes = self.snapshot["content"].get(role).map(|value| amount(value, self.maximum)).transpose()?.unwrap_or(0);
        self.reserve(bytes)?;
        let references = self.snapshot["content"].get(role).cloned().unwrap_or(Value::Null);
        self.refs(&references, CARD | EXPAND, 0)
    }
    fn read_record(&mut self, table: &str, id: &str) -> Result<Option<Value>> {
        if let Some(lease) = self.lease { lease.select(id, "")?; }
        if table == "objects" && self.source.namespace() == self.session.source.namespace() && self.source.revision() == self.session.source.revision() {
            if let Some(value) = self.session.generated.get(id) {
                let bytes = amount(value, self.remaining()?)?;
                self.reserve(bytes)?;
                return Ok(self.session.generated.get(id).cloned());
            }
        }
        if self.output_only() {
            return Ok(None);
        }
        let available = self.remaining()?;
        let record = at_memory(self.budget, available / 2, |b| self.source.record(table, id, b))?;
        if let Some(value) = &record { self.reserve(amount(value, available)?)?; }
        Ok(record)
    }
    fn actions(&mut self, record: &Value, operations: &Value) -> Result<()> {
        for action in native(record)["actions"].as_object().into_iter().flat_map(|map| map.values()) {
            self.budget.charge(1, 0)?;
            let id = action.as_str().or_else(|| action["operation"].as_str()).ok_or("E_TYPE: scoped native action")?;
            if let Some(declaration) = operations.get(id) {
                if self.snapshot["operations"].get(id).is_none() {
                    let value = self.copy(declaration)?;
                    self.reserve(ENTRY + id.len() as u64)?;
                    self.snapshot["operations"].as_object_mut().ok_or("E_INTERNAL: snapshot operations")?.insert(id.into(), value);
                }
                self.refs(declaration, 0, 0)?;
            } else { self.queue(id, 0)?; }
        }
        Ok(())
    }
    fn hydrate(&mut self, operations: &Value) -> Result<()> {
        while let Some((id, flags)) = self.pending.pop_first() {
            self.budget.check()?;
            let before = self.loaded.get(&id).copied();
            if before.is_some_and(|previous| flags & !previous == 0) { continue; }
            self.reserve(ENTRY + id.len() as u64)?;
            self.loaded.insert(id.clone(), before.unwrap_or(0) | flags);
            if flags & CARD != 0 && !self.incident.contains(&id) {
                self.reserve(ENTRY + id.len() as u64)?; self.incident.insert(id.clone());
            }
            // Inline selected-version objects retain their exact authored
            // identity. They are already admitted into this projection.
            let existing_table = if self.snapshot["objects"].get(&id).is_some() { Some("objects") }
                else if self.snapshot["mechanisms"].get(&id).is_some() { Some("mechanisms") } else { None };
            let record = if let Some(table) = existing_table {
                let bytes = amount(&self.snapshot[table][&id], self.remaining()?)?; self.reserve(bytes)?;
                Some((table, self.snapshot[table][&id].clone()))
            } else {
                let mut found = None;
                for table in ["objects", "assertions", "relations", "mechanisms"] {
                    if let Some(record) = self.read_record(table, &id)? {
                        if found.is_some() { return Err("E_IDENTITY: selected semantic identity occurs in multiple foundation tables".into()); }
                        found = Some((table, record));
                    }
                }
                found
            };
            let Some((table, record)) = record else {
                if !self.absent.contains(&id) { self.reserve(ENTRY + id.len() as u64)?; self.absent.insert(id); }
                continue;
            };
            if table != "objects" && !self.absent.contains(&id) { self.reserve(ENTRY + id.len() as u64)?; self.absent.insert(id.clone()); }
            self.actions(&record, operations)?;
            if flags & EXPAND != 0 && table == "objects" { self.refs(native(&record), CARD | EXPAND, 0)?; }
            let payload = native(&record);
            if table == "objects" && payload["chunks"].is_array() && payload["size"].is_u64() && self.snapshot["resources"].get(&id).is_none() {
                let resource = self.copy(payload)?; self.reserve(ENTRY + id.len() as u64)?;
                self.snapshot["resources"].as_object_mut().ok_or("E_INTERNAL: snapshot resources")?.insert(id.clone(), resource);
            }
            if self.snapshot[table].get(&id).is_none() {
                self.reserve(ENTRY + id.len() as u64)?;
                self.snapshot[table].as_object_mut().ok_or("E_INTERNAL: scoped semantic table")?.insert(id, record);
            }
        }
        Ok(())
    }
    fn incident_records(&mut self, operations: &Value, feature: Option<&str>) -> Result<()> {
        if let Some(feature) = feature {
            if !self.incident.contains(feature) { self.reserve(ENTRY + feature.len() as u64)?; self.incident.insert(feature.into()); }
        }
        if self.incident.is_empty() || self.output_only() { return Ok(()); }
        let mut after = None::<String>;
        loop {
            self.budget.check()?;
            let available = self.remaining()?;
            let page = at_memory(self.budget, available / 3, |b| self.source.scan("relations", after.as_deref(), 64, b))?;
            let count = page.len();
            let page_bytes = page.iter().try_fold((page.capacity() as u64) * 64, |sum, (id, value)| {
                sum.checked_add(id.capacity() as u64).and_then(|n| n.checked_add(amount(value, available).ok()?))
                    .ok_or("E_RESOURCE_EXHAUSTED: scoped relation page")
            })?;
            self.reserve(page_bytes)?;
            for (id, record) in page {
                self.budget.charge(1, 0)?; after = Some(id.clone());
                let body = native(&record);
                if !incident(body, &self.incident, self.budget, 0)? { continue; }
                if let Some(lease) = self.lease { lease.select(&id, "")?; }
                // Related objects are inspectable native records; they do not
                // recursively seed the entire connected component of a graph.
                for key in ["subject", "target", "from", "to", "ports"] { self.refs(&body[key], 0, 0)?; }
                self.reserve(ENTRY + id.len() as u64 + amount(&record, self.remaining()?)?)?;
                self.snapshot["relations"].as_object_mut().ok_or("E_INTERNAL: scoped relations")?.insert(id, record);
            }
            // The complete page has been moved or dropped. Retained matching
            // records were reserved independently above.
            self.retained = self.retained.checked_sub(page_bytes).ok_or("E_INTERNAL: relation page liveness")?;
            if count < 64 { break; }
        }
        self.hydrate(operations)
    }
    fn assertions_for(&mut self, feature: &str) -> Result<()> {
        if self.output_only() { return Ok(()); }
        let mut after = None::<String>;
        loop {
            let available = self.remaining()?;
            let page = at_memory(self.budget, available / 3, |b| self.source.scan("assertions", after.as_deref(), 64, b))?;
            let count = page.len();
            let page_bytes = page.iter().try_fold((page.capacity() as u64) * 64, |sum, (id, value)| {
                sum.checked_add(id.capacity() as u64).and_then(|n| n.checked_add(amount(value, available).ok()?)).ok_or("E_LIMIT: scoped assertion page")
            })?;
            self.reserve(page_bytes)?;
            for (id, record) in page {
                self.budget.charge(1, 0)?; after = Some(id.clone());
                if native(&record)["subject"] != feature { continue; }
                if let Some(lease) = self.lease { lease.select(&id, "")?; }
                self.reserve(ENTRY + id.len() as u64 + amount(&record, self.remaining()?)?)?;
                self.snapshot["assertions"].as_object_mut().ok_or("E_INTERNAL: scoped assertions")?.insert(id, record);
            }
            self.retained = self.retained.checked_sub(page_bytes).ok_or("E_INTERNAL: assertion page liveness")?;
            if count < 64 { break; }
        }
        Ok(())
    }
}

fn incident(value: &Value, ids: &BTreeSet<String>, budget: &mut Budget<'_>, depth: u32) -> Result<bool> {
    budget.charge(1, 0)?;
    if depth > budget.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: native relation port depth".into()); }
    fn endpoint(value: &Value, ids: &BTreeSet<String>, b: &mut Budget<'_>, depth: u32) -> Result<bool> {
        b.charge(1, 0)?;
        if depth > b.limits.depth.min(128) { return Err("E_RESOURCE_EXHAUSTED: native relation endpoint depth".into()); }
        match value {
            Value::String(id) => Ok(ids.contains(id)),
            Value::Array(values) => { for value in values { if endpoint(value, ids, b, depth + 1)? { return Ok(true); } } Ok(false) },
            Value::Object(_) => endpoint(&value["object"], ids, b, depth + 1),
            _ => Ok(false),
        }
    }
    for key in ["subject", "target", "from", "to"] { if endpoint(&value[key], ids, budget, depth + 1)? { return Ok(true); } }
    for port in value["ports"].as_object().into_iter().flat_map(|ports| ports.values()) {
        if endpoint(port, ids, budget, depth + 1)? { return Ok(true); }
    }
    Ok(false)
}

impl NativeSession {
    /// Enumerate actual native cooperation offers against the caller's single
    /// read/work grant. A missing grant is an honest unavailable clip; resource
    /// exhaustion and cancellation are never disguised as an empty offer list.
    fn contextual_clips_bounded(&self, budget: &mut Budget<'_>, cancel: Arc<AtomicBool>) -> Result<Value> {
        let maximum = budget.limits.memory_bytes;
        let mut retained = 8192u64;
        let selected = {
            let clips = self.clips.lock().map_err(|_| "E_INTERNAL: clip table")?;
            let mut selected = Vec::new();
            for ((consumer, consumer_revision, namespace, revision), policy) in clips.iter() {
                budget.charge(1, 0)?;
                if consumer != self.source.namespace() || consumer_revision != self.source.revision() { continue; }
                let size = amount(policy, maximum)?.checked_add((namespace.len() + revision.len()) as u64)
                    .and_then(|n| n.checked_add(1024)).ok_or("E_LIMIT: contextual clip retention")?;
                retained = retained.checked_add(size).filter(|n| *n <= maximum / 2).ok_or("E_RESOURCE_EXHAUSTED: contextual clip selection")?;
                selected.try_reserve(1)?;
                selected.push((namespace.clone(), revision.clone(), policy.clone()));
            }
            selected
        };
        let router = self.router(cancel);
        let mut clips = Vec::new();
        for (namespace, revision, policy) in selected {
            budget.check()?;
            let allocate = amount(&policy, maximum)?.checked_mul(2).and_then(|n| n.checked_add(16384))
                .ok_or("E_LIMIT: contextual clip projection")?;
            retained = retained.checked_add(allocate).filter(|n| *n <= maximum).ok_or("E_RESOURCE_EXHAUSTED: contextual clip output")?;
            budget.charge(allocate.div_ceil(64), 0)?;
            let mut clip = json!({"namespace":namespace,"revision":revision,"title":policy["title"],"object":policy["object"],
                "purpose":policy["purpose"],"lease":policy["activeLease"],"offers":[]});
            let source = match self.source_at(&namespace, &revision) {
                Ok(source) => source,
                Err(_) => { clip["state"] = json!("source_unavailable"); clips.push(clip); continue; },
            };
            clip["profile"] = json!(source.manifest().manifest.profile.map(|profile| profile.to_string()));
            let lease = match router.foreign_lease(&namespace, &revision, "invoke", "", 0) {
                Ok(lease) => lease,
                Err(error) => {
                    if projection_fatal(error.as_ref()) { return Err(error); }
                    let reason = error.to_string();
                    retained = retained.checked_add(reason.len() as u64 + 1024).filter(|n| *n <= maximum).ok_or("E_RESOURCE_EXHAUSTED: contextual grant error")?;
                    clip["state"] = json!("no_active_invocation_grant"); clip["reason"] = Value::String(reason); clips.push(clip); continue;
                },
            };
            let generation = self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.generation();
            clip["lease_epoch"] = json!(lease.epoch); clip["generation"] = json!(generation);
            let before = budget.work;
            let reservation = self.leases.lock().map_err(|_| "E_INTERNAL: lease accounting")?.reserve_cost(
                &lease.id, &router.root, "invoke", router.observed_authority_time()?, budget.limits.work.saturating_sub(budget.work))?;
            let mut charge = LeaseCharge { book:self.leases.clone(), reservation:Some(reservation) };
            let pinned = PackageSnapshot::new(source.clone());
            let mut offers = Vec::new();
            for (operation, export) in &source.manifest().manifest.exports {
                budget.charge(1,0)?;
                if lease.select(&export.object.to_string(), "").is_err() { continue; }
                let remaining = maximum.checked_sub(retained).filter(|n| *n >= 65536).ok_or("E_RESOURCE_EXHAUSTED: contextual offer workspace")?;
                let record = at_memory(budget, remaining / 4, |b| pinned.record("mechanisms", &export.object.to_string(), b))?;
                let Some(record) = record else { continue; };
                let record_bytes = amount(&record, remaining)?;
                let scratch = record_bytes.checked_mul(8).and_then(|n| n.checked_add(amount(&policy, remaining).ok()?.checked_mul(4)?))
                    .and_then(|n| n.checked_add(65536)).filter(|n| *n < remaining).ok_or("E_RESOURCE_EXHAUSTED: contextual contract and binding scratch")?;
                budget.charge(scratch.div_ceil(64),0)?;
                let mut contract: operative::contracts::Contract = serde_json::from_value(record["payload"]["contract"].clone())?;
                if contract.owner_revision == "self" { contract.owner_revision = revision.clone(); }
                let applicable = contract.inputs.values().any(|role| matches!(role.semantic_id.as_str(), "asterion:native/construction" | "asterion:sound/score" | "asterion:sound/source-performance" | "asterion:motion/sample-times" | "asterion:motion/observation"|"asterion:motion/start" | "asterion:style/native" | "asterion:artwork/planar-drawing-source" | "asterion:spatial/retained-scene" | "asterion:character/spatialSceneSource" | "asterion:character/portableDiffuseView" | "asterion:recognition/approved-grouped-fit-scope"));
                if !applicable { continue; }
                let binding = at_memory(budget, remaining - scratch, |b| router.bind_foreign(&namespace, &revision, operation, &lease, b));
                if let Err(error) = &binding { if projection_fatal(error.as_ref()) { return Err(format!("{error}").into()); } }
                let binding_bytes = match &binding { Ok(value) => amount(value, remaining)?, Err(error) => error.to_string().len() as u64 + 1024 };
                for (construction_role, semantic_role) in &contract.inputs {
                    budget.charge(1,0)?;
                    if !matches!(semantic_role.semantic_id.as_str(), "asterion:native/construction" | "asterion:sound/score" | "asterion:sound/source-performance" | "asterion:motion/sample-times" | "asterion:motion/observation"|"asterion:motion/start" | "asterion:style/native" | "asterion:artwork/planar-drawing-source" | "asterion:spatial/retained-scene" | "asterion:character/spatialSceneSource" | "asterion:character/portableDiffuseView" | "asterion:recognition/approved-grouped-fit-scope") { continue; }
                    let size = record_bytes.checked_mul(3).and_then(|n| n.checked_add(binding_bytes))
                        .and_then(|n| n.checked_add((operation.len() + construction_role.len() + lease.id.len()) as u64 * 2))
                        .and_then(|n| n.checked_add(16384)).ok_or("E_LIMIT: contextual offer projection")?;
                    if retained.checked_add(scratch).and_then(|n| n.checked_add(size)).is_none_or(|n| n > maximum) {
                        return Err("E_RESOURCE_EXHAUSTED: contextual offer live output".into());
                    }
                    retained = retained.checked_add(size).ok_or("E_LIMIT: contextual retained offers")?;
                    budget.charge(size.div_ceil(64),0)?;
                    let mut offer = json!({"namespace":namespace,"revision":revision,"operation":operation,"mechanism":export.object.to_string(),
                        "constructionRole":construction_role,"semanticRole":semantic_role.semantic_id,"contract":contract,"contractFingerprint":contract.fingerprint()?,
                        "lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,"profile":clip["profile"],"title":policy["title"],"grantedOperations":lease.operations,"inputs":record["payload"]["inputDefaults"]});
                    match &binding {
                        Ok(binding) => { offer["bindingStatus"] = json!("bound"); offer["binding"] = binding.clone(); },
                        Err(error) => { offer["bindingStatus"] = json!("unavailable"); offer["reason"] = Value::String(error.to_string()); },
                    }
                    budget.output(&offer)?; offers.try_reserve(1)?; offers.push(offer);
                }
            }
            self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.authorize(&lease.id, &router.root, "invoke", router.observed_authority_time()?)?;
            if self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.generation() != generation {
                return Err("E_PERMISSION: contextual offer lease generation changed".into());
            }
            charge.finish(budget.work.checked_sub(before).ok_or("E_INTERNAL: contextual offer cost")?)?;
            clip["state"] = json!("pinned"); clip["offers"] = Value::Array(offers); clips.try_reserve(1)?; clips.push(clip);
        }
        budget.check()?;
        Ok(Value::Array(clips))
    }

    /// Local presentation entry point. Query work, bytes and cancellation are
    /// supplied by the existing caller; no fresh per-component grant is made.
    pub(crate) fn snapshot_view_bounded(&self, q: &Value, budget: &mut Budget<'_>) -> Result<Value> {
        if self.foreign_request(q) { return Err("E_SCOPE: local presentation requires an exact local source pin".into()); }
        // This local path performs no executable invocation. All source reads,
        // binding predicates and offer enumeration check the caller's live
        // Budget cancellation token, including while the router checks leases.
        self.snapshot_derivative_bounded(q, budget, Arc::new(AtomicBool::new(false)))
    }

    /// Human and machine derivative projections use this same admitted source
    /// path. A foreign result is returned only under its current exact lease.
    pub fn snapshot_derivative_bounded(&self, q: &Value, budget: &mut Budget<'_>, cancel: Arc<AtomicBool>) -> Result<Value> {
        budget.check()?;
        if !self.foreign_request(q) {
            let mut snapshot = self.scoped_source(&self.source, None, q, budget)?;
            if q["headerOnly"] != true && q["method"] == "derivativeDescribe" && q["object"].is_null() && (q["section"].is_null() || q["section"] == "laboratory") {
                let held = amount(&snapshot, budget.limits.memory_bytes)?;
                let remaining = budget.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: scoped snapshot and contextual offers")?;
                let clips = at_memory(budget, remaining, |b| self.contextual_clips_bounded(b, cancel))?;
                let extra = amount(&clips, remaining)?.checked_mul(2).and_then(|n| n.checked_add(4096)).ok_or("E_LIMIT: scoped contextual projection")?;
                if extra > remaining { return Err("E_RESOURCE_EXHAUSTED: contextual offers retention".into()); }
                budget.charge(extra.div_ceil(64), 0)?;
                let offers = clips.as_array().ok_or("E_INTERNAL: contextual clips")?.iter()
                    .flat_map(|clip| clip["offers"].as_array().into_iter().flatten().cloned()).collect::<Vec<_>>();
                snapshot["clips"] = clips; snapshot["contextualOffers"] = Value::Array(offers);
            }
            snapshot["accessReceipt"] = budget.receipt();
            return Ok(snapshot);
        }
        let namespace = q["namespace"].as_str().unwrap_or(self.source.namespace());
        let revision = operative::field(q, "revision")?;
        let source = PackageSnapshot::new(self.source_at(namespace, revision)?);
        let router = self.router(cancel);
        let root = source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: target profile")?.object.to_string();
        let lease = router.foreign_lease(namespace, revision, "query", &root, 0)?;
        let generation = self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.generation();
        if q.get("lease").is_some_and(|value| value != &lease.id) ||
            q.get("lease_epoch").is_some_and(|value| value.as_u64() != Some(lease.epoch)) ||
            q.get("generation").is_some_and(|value| value.as_u64() != Some(generation)) {
            return Err("E_PERMISSION: stale target native handle".into());
        }
        let before = budget.work;
        let reservation = self.leases.lock().map_err(|_| "E_INTERNAL: lease accounting")?.reserve_cost(
            &lease.id, &router.root, "query", router.observed_authority_time()?, budget.limits.work.saturating_sub(budget.work))?;
        let mut charge = LeaseCharge { book: self.leases.clone(), reservation: Some(reservation) };
        let mut snapshot = self.scoped_source(&source, Some(&lease), q, budget)?;
        self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.authorize(&lease.id, &router.root, "query", router.observed_authority_time()?)?;
        if self.leases.lock().map_err(|_| "E_INTERNAL: lease book")?.generation() != generation {
            return Err("E_PERMISSION: target native handle generation changed during projection".into());
        }
        charge.finish(budget.work.checked_sub(before).ok_or("E_INTERNAL: scoped lease cost")?)?;
        let extra = (lease.id.len() as u64).checked_add(4096).ok_or("E_LIMIT: scoped lease projection")?;
        if amount(&snapshot, budget.limits.memory_bytes)?.checked_add(extra).is_none_or(|n| n > budget.limits.memory_bytes) {
            return Err("E_RESOURCE_EXHAUSTED: scoped lease result memory".into());
        }
        snapshot["readLease"] = json!({"lease":lease.id,"lease_epoch":lease.epoch,"generation":generation});
        snapshot["accessReceipt"] = budget.receipt();
        Ok(snapshot)
    }

    fn scoped_source(&self, source: &PackageSnapshot, lease: Option<&operative::leases::Lease>, q: &Value, budget: &mut Budget<'_>) -> Result<Value> {
        budget.check()?;
        let maximum = budget.limits.memory_bytes.min(self.available_memory()?);
        let manifest = &source.reader.manifest().manifest;
        let profile = manifest.profile.ok_or("E_UNSUPPORTED: neutral file has no derivative profile")?.to_string();
        let output_only = self.output_only && source.namespace() == self.source.namespace() && source.revision() == self.source.revision();
        let root = if output_only {
            // A retained output view has an explicit local set of generated
            // objects. Its empty ordinary roles are true for that output view,
            // never a declaration about the producer file's canonical content.
            let content = self.generated.iter().filter(|(_, value)| native(value)["role"] == "executable.results")
                .map(|(id, _)| id.as_str());
            let mut size = 8192u64;
            for id in content.clone() { size = size.checked_add(id.len() as u64 + 64).ok_or("E_LIMIT: output role references")?; }
            if size > maximum / 4 { return Err("E_RESOURCE_EXHAUSTED: output role references".into()); }
            budget.charge(size.div_ceil(64), 0)?;
            json!({"payload":{"content":{"executable.results":content.collect::<Vec<_>>()},"data":{},"operations":{}}})
        } else {
            let root_id = manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: derivative profile content missing")?.object.to_string();
            if let Some(lease) = lease { lease.select(&root_id, "")?; }
            at_memory(budget, maximum / 2, |b| source.record("objects", &root_id, b))?.ok_or("E_INCOMPLETE: profile root missing")?
        };
        let root_bytes = amount(&root, maximum)?;
        let body = native(&root);
        if !body["content"].is_object() { return Err("E_TYPE: native profile content map".into()); }
        let mut p = Projection { session:self, source, lease, budget, maximum, retained:root_bytes, snapshot:Value::Object(serde_json::Map::new()),
            pending:BTreeMap::new(), loaded:BTreeMap::new(), incident:BTreeSet::new(), absent:BTreeSet::new() };
        p.reserve(MAP * 12 + ENTRY * 32)?;
        p.put("profile", Value::String(profile.clone()))?;
        p.put("namespace", Value::String(source.namespace().into()))?;
        p.put("revision", Value::String(source.revision().into()))?;
        let header_only = q["headerOnly"] == true;
        let content = if header_only { Value::Object(serde_json::Map::new()) } else { p.copy(&body["content"])? };
        p.put("content", content)?;
        for table in ["objects", "assertions", "relations", "mechanisms", "resources", "operations", "data"] { p.put(table, Value::Object(serde_json::Map::new()))?; }
        for field in ["title", "qualification", "applicability"] {
            if let Some(value) = body.get(field).or_else(|| body["data"].get(field)) { let value = p.copy(value)?; p.put(field, value)?; }
        }
        let view = if lease.is_some() { q.get("viewState").unwrap_or(&Value::Null) } else { &self.view_state };
        let view = p.copy(view)?; p.put("viewState", view)?;
        let version = q["version"].as_str().or_else(|| if lease.is_none() { self.view_state["version"].as_str() } else { None });
        let feature = q["feature"].as_str();
        if let Some(version) = version { p.reserve(version.len() as u64 + 64)?; p.put("selectedVersion", Value::String(version.into()))?; }
        let mut theme_scope = Value::Null;
        if profile == "K03" && !header_only {
            if let Some(version) = version {
                let theme = body["data"].get("theme").or_else(|| body.get("theme")).ok_or("E_UNAVAILABLE: Theme native authority")?;
                let complete_roster = theme["versions"].as_object().map(|v| v.len())
                    .or_else(|| theme["versions"].as_array().map(|v| v.len())).unwrap_or(0);
                let mut selected = None;
                if let Some(versions) = theme["versions"].as_object() { selected = versions.get(version); }
                if let Some(versions) = theme["versions"].as_array() {
                    for candidate in versions { p.budget.charge(1,0)?; if candidate["id"] == version {
                        if selected.is_some() { return Err("E_IDENTITY: duplicate Theme version".into()); } selected = Some(candidate);
                    } }
                }
                let selected = selected.ok_or("E_UNAVAILABLE: internal Theme version")?;
                let shared = p.copy(&theme["shared"])?; let selected = p.copy(selected)?;
                p.reserve(8192 + version.len() as u64 * 3)?;
                let mut versions = serde_json::Map::new(); versions.insert(version.into(), selected);
                let mut authority = serde_json::Map::new(); authority.insert("shared".into(), shared); authority.insert("versions".into(), Value::Object(versions));
                for key in ["systems", "relations"] {
                    if let Some(value) = theme.get(key) { authority.insert(key.into(), p.copy(value)?); }
                }
                // Keep scope and the original roster cardinality before
                // resolving: a selective read must not look like a legacy
                // single-example file and borrow the default version's cards.
                p.snapshot["data"]["theme"] = Value::Object(authority);
                theme_scope = json!({"sharedComplete":true,"versions":[version],"versionedContent":complete_roster>1});
                p.reserve(8192)?;
                p.put("projection", json!({"schema":"asterion.snapshot-projection/1","theme":&theme_scope}))?;
                // Resolve with the same grant, then move the complete authored
                // overlay into this projection. No complete source clone occurs.
                let remaining = p.remaining()?;
                let resolved = at_memory(p.budget, remaining, |b| crate::derivatives::resolve_theme_bounded(&p.snapshot, version, b))?;
                p.reserve(amount(&resolved, remaining)?)?;
                if resolved["state"] != "resolved" { return Err("E_CONFLICT: selected Theme version is unresolved".into()); }
                // The public resolved record retains its actual content and
                // object overlay. Admit the second, directly addressable view
                // projection rather than returning a truncated resolved Theme.
                let content = p.copy(&resolved["content"])?;
                let objects = p.copy(&resolved["objects"])?;
                p.snapshot["content"] = content;
                p.snapshot["objects"] = objects;
                p.put("selectedVersion", Value::String(version.into()))?;
                p.put("resolvedTheme", resolved)?;
            }
        }
        // Fixed role metadata is small, but its allocation is still admitted.
        p.reserve(131072)?;
        let definition = crate::derivatives::profile(&profile)?;
        let selection = q["object"].as_str();
        // An ordinary local K01 owner view may show this revision's signed
        // review pair alongside the atlas. Never add either study to the
        // character.clinical content role, read lease or validator.
        if !header_only && !output_only && profile=="K01" && lease.is_none() &&
            source.reader.authority()==AuthorityState::Authorized && q["method"]!="derivativeValidate" &&
            (selection.is_some() || q["method"]=="derivativeDescribe") {
            if let Some(marker)=crate::native_construct::clinical_draft(manifest) {
                p.reserve(16384)?;
                let marker=projection_bounded(marker,16384)?;
                if marker["phase"]=="retained-pair" {
                    let panel=operative::field(&marker,"panel")?;
                    if marker["schema"]!="asterion.private-clinical-draft/1" || marker["canonical"]!=false ||
                        marker["slot"]!="character.clinical" || SemanticId::from_str(panel)?.namespace!=manifest.namespace ||
                        manifest.parents.len()!=1 || marker["parent"]!=manifest.parents[0].to_string() {
                        return Err("E_INTEGRITY: signed clinical locator must bind this exact K01 owner and parent".into());
                    }
                    if selection.is_none() || selection==Some(panel) {
                        p.queue(panel,CARD | EXPAND)?;
                        p.put("privateClinicalDraft",marker)?;
                    }
                }
            }
        }
        if !header_only { if let Some(id) = selection { p.queue(id, CARD | EXPAND)?; }
        else {
            let section = q["section"].as_str();
            if section.is_some_and(|id| !definition["sections"].as_array().is_some_and(|sections| sections.iter().any(|value| value["id"] == id))) {
                return Err("E_SCOPE: derivative section".into());
            }
            for section_value in definition["sections"].as_array().into_iter().flatten() {
                if section.is_some_and(|id| section_value["id"] != id) { continue; }
                for slot in section_value["slots"].as_array().into_iter().flatten() {
                    p.role(slot["role"].as_str().ok_or("E_INTERNAL: fixed native role")?)?;
                }
            }
        } }
        if !header_only { if let Some(feature) = feature { p.queue(feature, CARD | EXPAND)?; } }
        // Identity cards expose actual recordings and voice intelligence.
        if !header_only && profile == "K01" && (selection.is_none() || contains_ref(&p.snapshot["content"]["character.identity"], selection.unwrap_or(""))) {
            p.role("character.voice.samples")?; p.role("character.voice.mechanisms")?;
        }
        if profile == "K07" && !header_only {
            let operations = p.copy(&body["operations"])?; p.put("operations", operations)?;
            let taxonomy = body["data"].get("taxonomy").or_else(|| body.get("taxonomy")).unwrap_or(&Value::Null);
            let taxonomy = p.copy(taxonomy)?; p.reserve(ENTRY)?; p.snapshot["data"]["taxonomy"] = taxonomy;
        }
        // Voice capability is not necessarily a card action; validating an
        // Artist must load the actual signed operation even when its status
        // card contains only data. Never infer absence from a sparse view.
        if profile == "K05" && q["method"] == "derivativeValidate" && !header_only {
            if let Some(declaration) = body["operations"].get("artist.voice") {
                let value = p.copy(declaration)?;
                p.reserve(ENTRY)?;
                p.snapshot["operations"]["artist.voice"] = value;
                p.refs(declaration, 0, 0)?;
            }
        }
        p.hydrate(&body["operations"])?;
        if profile == "K01" && !header_only {
            let character = body["data"].get("character").or_else(|| body.get("character")).unwrap_or(&Value::Null);
            // Canonical identity metadata was retained in the exact signed
            // collection source. Project it for the identity card without
            // replacing any independently authored/native identity value.
            let source=&body["data"]["collectionSource"];
            let facts=&source["canonicalFacts"];
            // The atlas renders frequently while inspecting meshes. Copying an
            // entire research corpus into each scoped visual card spends the
            // frame's budget on unused biography/source records. The detailed
            // identity selection (and unscoped describe) still exposes every
            // original locator and attributed assertion.
            let identity_selected=selection.is_some_and(|id|contains_ref(&body["content"]["character.identity"],id));
            let identity_atlas=selection.is_none()&&q["method"]!="derivativeValidate";
            let detailed_identity=identity_selected||(identity_atlas&&q["section"].is_null());
            if (identity_selected||identity_atlas)&&source["schema"]=="asterion.native-collection-source/1"&&source["identity"].is_string()&&
                source["identity"]==character["identity"]["canonicalForm"]&&facts["identity"]==source["identity"]&&
                facts["canonicalNamespace"]=="CH"&&facts["canonicalName"].is_string(){
                let mut identity=serde_json::Map::new();
                for (field,value) in [("canonicalId",&source["identity"]),("name",&facts["canonicalName"]),
                    ("aliases",&facts["aliases"]),("seriesCode",&facts["series_code"]),("taxonomy",&source["taxonomy"]),
                    ("entryObject",&source["entryObject"]),("entryRevision",&source["entryRevision"]),("entryDigest",&source["entryDigest"])]{
                    if !value.is_null(){let copied=p.copy(value)?;p.reserve(ENTRY+field.len()as u64)?;identity.insert(field.into(),copied);}
                }
                // Project the exact original evidence identities retained inside
                // this signed K01 revision. These are provenance locators, not
                // live resource leases, generated substitutes or source grants.
                // Keep the content digest and record identity even if the
                // original is not currently connected to this session.
                let original_count=source["evidencePins"].as_array().map(Vec::len).unwrap_or(0);
                let fact_count=facts["researchProvenance"]["identityFacts"].as_array().map(Vec::len).unwrap_or(0);
                p.reserve(ENTRY*3+256)?;
                identity.insert("retainedOriginalEvidenceCount".into(),json!(original_count));
                identity.insert("attributedIdentityFactCount".into(),json!(fact_count));
                identity.insert("evidenceProjection".into(),json!(if detailed_identity{"full"}else{"scoped-atlas-summary"}));
                if detailed_identity{
                    let mut originals=Vec::new();
                    for evidence in source["evidencePins"].as_array().into_iter().flatten(){
                        p.budget.charge(1,0)?;
                        let mut row=serde_json::Map::new();let original=&evidence["source"];
                        for (field,value) in [("root",&evidence["root"]),("sourceDigest",&evidence["digest"]),
                            ("kind",&original["kind"]),("sha256",&original["sha256"]),("bytes",&original["bytes"]),
                            ("mime",&original["mime"]),("modality",&original["modality"]),
                            ("namespace",&original["resource"]["namespace"]),("revision",&original["resource"]["revision"]),
                            ("object",&original["resource"]["object"])]{
                            if !value.is_null(){let copied=p.copy(value)?;p.reserve(ENTRY+field.len()as u64)?;row.insert(field.into(),copied);}
                        }
                        p.reserve(ENTRY)?;originals.push(Value::Object(row));
                    }
                    if !originals.is_empty(){p.reserve(ENTRY)?;identity.insert("retainedOriginalEvidence".into(),Value::Array(originals));}
                    if facts["researchProvenance"]["identityFacts"].is_array(){
                        let copied=p.copy(&facts["researchProvenance"]["identityFacts"])?;
                        p.reserve(ENTRY)?;identity.insert("attributedIdentityFacts".into(),copied);
                    }
                }
                let series=&facts["researchProvenance"]["seriesReference"];
                if series["code"].is_string()&&series["code"]==facts["series_code"]&&series["name"].is_string(){
                    let copied=p.copy(series)?;p.reserve(ENTRY)?;identity.insert("seriesReference".into(),copied);
                }
                p.reserve(ENTRY)?;p.snapshot["data"]["collectionIdentity"]=Value::Object(identity);
            }
            let mut features = serde_json::Map::new();
            if let Some(feature) = feature {
                if let Some(record) = character["features"].get(feature) { let record = p.copy(record)?; p.reserve(ENTRY + feature.len() as u64)?; features.insert(feature.into(), record); }
            }
            let mut edges = Vec::new();
            for edge in character["correspondences"].as_array().into_iter().flatten() {
                p.budget.charge(1,0)?;
                if feature.is_some_and(|id| edge["feature"] == id) || edge["representation"].as_str().is_some_and(|id| p.loaded.contains_key(id)) {
                    let value = p.copy(edge)?; p.reserve(ENTRY)?;
                    p.refs(&edge["representation"], CARD | EXPAND, 0)?; edges.push(value);
                }
            }
            p.reserve(8192)?;
            let mut character = serde_json::Map::new();
            character.insert("features".into(), Value::Object(features));
            character.insert("correspondences".into(), Value::Array(edges));
            p.snapshot["data"]["character"] = Value::Object(character);
            p.hydrate(&body["operations"])?;
            if let Some(feature) = feature { p.assertions_for(feature)?; }
        }
        p.incident_records(&body["operations"], if header_only { None } else { feature })?;
        let scope_bytes = ((p.incident.len() + p.absent.len()) as u64).checked_mul(512).and_then(|n|n.checked_add(16384))
            .ok_or("E_LIMIT: snapshot projection proof")?;
        p.reserve(scope_bytes)?;
        let mut projection = json!({"schema":"asterion.snapshot-projection/1",
            "content":{"complete":!header_only,"roles":[]},"objects":{"complete":false,"absent":p.absent},
            "relations":{"complete":false,"incidentTo":p.incident}});
        if !theme_scope.is_null() {
            // Report the actual hydration walk, including references pulled
            // transitively by native cards, not just the requested version.
            let proof_bytes = p.loaded.keys().try_fold(1024u64, |sum, id|
                sum.checked_add(128).and_then(|n| n.checked_add(id.len() as u64))
                    .ok_or("E_LIMIT: Theme projection identity proof"))?;
            p.reserve(proof_bytes)?;
            let mut hydrated = Vec::new();
            hydrated.try_reserve_exact(p.loaded.len())?;
            for id in p.loaded.keys() {
                p.budget.charge(1, 0)?;
                hydrated.push(Value::String(id.clone()));
            }
            theme_scope["hydrated"] = Value::Array(hydrated);
            projection["theme"] = theme_scope;
        }
        if profile == "K01" && !header_only { projection["character"] = json!({"correspondenceFor":feature.into_iter().collect::<Vec<_>>()}); }
        p.put("projection", projection)?;
        p.put("authorityStatus", json!(if source.reader.authority() == AuthorityState::Authorized { "authorized" } else { "verified_origin_only" }))?;
        if output_only { p.put("outputView", Value::Bool(true))?; p.put("canonicalPublication", Value::Bool(false))?; }
        if lease.is_none() {
            if let Some(publication) = &self.publication {
                p.reserve(8192 + (publication.vector.heads.len() as u64) * 512)?;
                p.put("publicationEpoch", json!(publication.vector.epoch))?; p.put("publicationHeads", serde_json::to_value(&publication.vector.heads)?)?;
                if let Some(value) = &publication.coherence { let value = p.copy(value)?; p.put("jointPublication", value)?; }
            }
        }
        p.reserve(8192)?;
        let receipt = p.budget.receipt(); p.put("accessReceipt", receipt)?;
        p.budget.check()?;
        Ok(p.snapshot)
    }
}

fn contains_ref(value: &Value, id: &str) -> bool {
    value == id || value["id"] == id || value.as_array().is_some_and(|values| values.iter().any(|value| value == id || value["id"] == id))
}

fn projection_fatal(error: &dyn std::error::Error) -> bool {
    let message = error.to_string();
    message.starts_with("E_RESOURCE") || message.starts_with("E_LIMIT") || message.starts_with("E_CANCELLED") || message.starts_with("E_INTERNAL")
}

#[cfg(test)]
mod deferred_scoped_projection {
    // Future source contracts only. These package constructions and queries
    // have not been executed during the owner's implementation-only phase.
    use super::*;
    use crate::neutral::identity::{Export, Genesis, RevisionManifest};
    use crate::neutral::closure::{Closure, Edge};
    use std::io::{Seek, SeekFrom, Write};

    struct Fixture {
        _directory: tempfile::TempDir,
        path: PathBuf,
        session: NativeSession,
        chosen: String,
        related: String,
        untouched: String,
        mechanism: String,
        root_hash: Digest,
        untouched_hash: Digest,
    }
    fn identity(namespace: NamespaceId, tag: u8) -> SemanticId {
        let mut local = [tag;16]; local[6] = 0x40; local[8] = 0x80;
        SemanticId { namespace, local }
    }
    fn fixture() -> Result<Fixture> {
        let directory = tempfile::tempdir()?;
        let path = directory.path().join("actual-scoped-projection.asterion");
        let key = ed25519_dalek::SigningKey::from_bytes(&[83;32]);
        let mut namespace = [74;16]; namespace[6] = 0x40; namespace[8] = 0x80;
        let namespace = NamespaceId(namespace);
        let root = identity(namespace, 1); let chosen = identity(namespace, 2);
        let related = identity(namespace, 3); let untouched = identity(namespace, 4);
        let relation = identity(namespace, 5); let mechanism = identity(namespace, 6);
        let mut writer = Writer::create(&path, ReadLimits::default())?;
        let genesis = Genesis::bind(namespace, "deferred projection contract author", &key)?;
        let genesis_hash = writer.put(ChunkKind::AUTHORITY, &genesis.bytes()?)?;
        let root_record = json!({"id":root.to_string(),"kind":"Object","type":"native:profile","payload":{
            "title":"Actual projection contract","content":{"style.identity":[chosen.to_string()],"style.grammar":[untouched.to_string()]},
            "data":{},"operations":{"inspect.actual":mechanism.to_string()}}});
        let chosen_record = json!({"id":chosen.to_string(),"kind":"Object","type":"style:identity","authority":{"owner":namespace.to_string()},
            "payload":{"title":"Selected native identity","role":"style.identity","description":"Actual source content","actions":{"inspect":{"operation":"inspect.actual"}}}});
        let related_record = json!({"id":related.to_string(),"kind":"Object","type":"style:related","payload":{"title":"Exact related authority","quantity":{"value":7,"unit":"m"}}});
        let untouched_record = json!({"id":untouched.to_string(),"kind":"Object","type":"style:grammar","payload":{"title":"Unselected native grammar","description":"retained independently".repeat(4096)}});
        let relation_record = json!({"id":relation.to_string(),"kind":"Relation","type":"native:contextual-relation","authority":{"owner":namespace.to_string()},
            "payload":{"ports":{"source":[{"object":chosen.to_string()}],"target":[[related.to_string()]]},"role":"context"}});
        let mechanism_record = json!({"id":mechanism.to_string(),"kind":"Mechanism","type":"native:declaration",
            "payload":{"title":"Actual inspection declaration","effects":[],"qualification":{"runtime":"unverified"}}});
        let mut object_map = MerkleMap::default(); let mut root_hash = None; let mut untouched_hash = None;
        for (id, value) in [(root,&root_record),(chosen,&chosen_record),(related,&related_record),(untouched,&untouched_record)] {
            let hash = writer.put(ChunkKind::OBJECT, &cbor::encode(&native_value(value)?, Default::default())?)?;
            object_map = object_map.insert(&mut writer, &id.key(), hash)?;
            if id == root { root_hash = Some(hash); } if id == untouched { untouched_hash = Some(hash); }
        }
        let relation_hash = writer.put(ChunkKind::RELATION, &cbor::encode(&native_value(&relation_record)?, Default::default())?)?;
        let relation_map = MerkleMap::default().insert(&mut writer, &relation.key(), relation_hash)?;
        let mechanism_hash = writer.put(ChunkKind::MECHANISM, &cbor::encode(&native_value(&mechanism_record)?, Default::default())?)?;
        let mechanism_map = MerkleMap::default().insert(&mut writer, &mechanism.key(), mechanism_hash)?;
        let root_hash = root_hash.ok_or("fixture root")?;
        let contract = writer.put(ChunkKind::NATIVE, &cbor::encode(&cbor::Value::Null, Default::default())?)?;
        let root_ref = writer.reference(root_hash)?;
        let closure = writer.put(ChunkKind::CLOSURE, &Closure { operation:"asterion.profile".into(), roots:vec![Edge {
            target:root_ref, class:neutral::identity::DependencyClass::Operative, scope:"asterion.profile".into(),
        }] }.bytes()?)?;
        let mut manifest = RevisionManifest::new(namespace, genesis_hash, Some(Profile::parse("K04")?))?;
        for (table, root) in [("objects",object_map.root),("relations",relation_map.root),("mechanisms",mechanism_map.root)] {
            manifest.semantic_roots.insert(table.into(),root.ok_or("fixture semantic root")?);
        }
        manifest.exports.insert("asterion.profile".into(), Export { object:root,contract,closure,policy:cbor::Value::Null });
        let mut trust = TrustedKeys::default(); trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let signed = SignedManifest::sign(manifest, AuthorityScope::publication(namespace,0), &key)?;
        writer.commit(signed, |value|trust.authorize(value), &AtomicBool::new(false))?; drop(writer);
        let keys = BTreeMap::from([(namespace.to_string(),vec![key.verifying_key().to_bytes().iter().map(|value|format!("{value:02x}")).collect::<String>()])]);
        let session = NativeSession::open(&path,&json!({"trustedKeys":keys}))?;
        Ok(Fixture { _directory:directory,path,session,chosen:chosen.to_string(),related:related.to_string(),untouched:untouched.to_string(),
            mechanism:mechanism.to_string(),root_hash,untouched_hash:untouched_hash.ok_or("fixture unselected hash")? })
    }
    fn corrupt(fixture:&Fixture,hash:Digest) -> Result<()> {
        let position = fixture.session.source.reader.inventory().get(&hash).ok_or("fixture locator")?.offset;
        let mut file = std::fs::OpenOptions::new().write(true).open(&fixture.path)?;
        file.seek(SeekFrom::Start(position + 56))?; file.write_all(&[0xff])?; file.sync_all()?; Ok(())
    }
    #[test]
    fn selection_uses_exact_objects_relations_and_actions_without_reading_unselected_payloads() -> Result<()> {
        let fixture = fixture()?; corrupt(&fixture,fixture.untouched_hash)?;
        let cancel = Arc::new(AtomicBool::new(false)); let mut budget = Budget::new(fixture.session.host_limits.clone(),&cancel);
        let q = json!({"method":"derivativeSelect","object":fixture.chosen});
        let snapshot = fixture.session.snapshot_derivative_bounded(&q,&mut budget,cancel.clone())?;
        assert!(snapshot["objects"].get(&fixture.chosen).is_some());
        assert!(snapshot["objects"].get(&fixture.related).is_some());
        assert!(snapshot["objects"].get(&fixture.untouched).is_none());
        assert!(snapshot["mechanisms"].get(&fixture.mechanism).is_some());
        assert_eq!(snapshot["projection"]["content"]["complete"],true);
        assert_eq!(snapshot["projection"]["objects"]["complete"],false);
        assert_eq!(snapshot["projection"]["relations"]["incidentTo"],json!([fixture.chosen]));
        let memory = amount(&snapshot,budget.limits.memory_bytes)?; budget.limits.memory_bytes-=memory;
        let selected = crate::derivatives::select_bounded(&snapshot,&q,&mut budget)?;
        assert_eq!(selected["related"][0]["id"],fixture.related);
        assert_eq!(selected["content"]["actions"]["inspect"]["state"],"bound");
        let mut full = Budget::new(fixture.session.host_limits.clone(),&cancel);
        assert!(fixture.session.snapshot_derivative_bounded(&json!({"method":"derivativeDescribe","section":"grammar"}),&mut full,cancel.clone()).is_err());
        Ok(())
    }
    #[test]
    fn header_only_admission_never_claims_unloaded_roles_or_read_unrelated_records() -> Result<()> {
        let fixture = fixture()?; corrupt(&fixture,fixture.untouched_hash)?;
        let cancel=Arc::new(AtomicBool::new(false));let mut budget=Budget::new(fixture.session.host_limits.clone(),&cancel);
        let q=json!({"method":"derivativeDescribe","headerOnly":true});
        let snapshot=fixture.session.snapshot_derivative_bounded(&q,&mut budget,cancel.clone())?;
        assert!(snapshot["objects"].as_object().is_some_and(|objects|objects.is_empty()));
        assert_eq!(snapshot["projection"]["content"]["complete"],false);
        let described=crate::derivatives::describe_bounded(&snapshot,&q,&mut budget)?;
        assert_eq!(described["state"],"scoped");assert_eq!(described["contentState"],"not-inspected");
        assert!(described["sections"].as_array().is_some_and(|sections|sections.iter().all(|section|section["loaded"]==false)));
        assert!(crate::derivatives::describe_bounded(&snapshot,&json!({"section":"overview"}),&mut budget).is_err());
        Ok(())
    }
    #[test]
    fn missing_object_proof_and_budget_failure_are_distinct() -> Result<()> {
        let fixture=fixture()?;let cancel=Arc::new(AtomicBool::new(false));let mut budget=Budget::new(fixture.session.host_limits.clone(),&cancel);
        let id=identity(fixture.session.source.reader.manifest().manifest.namespace,99).to_string();
        let snapshot=fixture.session.snapshot_derivative_bounded(&json!({"method":"derivativeSelect","object":id}),&mut budget,cancel.clone())?;
        assert_eq!(snapshot["projection"]["objects"]["absent"],json!([id]));
        let error=crate::derivatives::select_bounded(&snapshot,&json!({"object":id}),&mut budget).err().ok_or("expected genuine absence")?;
        assert!(error.to_string().starts_with("E_UNAVAILABLE"));
        let mut denied=fixture.session.host_limits.clone();denied.read_bytes=0;
        assert!(fixture.session.snapshot_derivative_bounded(&json!({"method":"derivativeSelect","object":fixture.chosen}),&mut Budget::new(denied,&cancel),cancel.clone()).is_err());
        let stopped=Arc::new(AtomicBool::new(true));let mut budget=Budget::new(fixture.session.host_limits.clone(),&stopped);
        assert!(fixture.session.snapshot_derivative_bounded(&json!({"headerOnly":true}),&mut budget,stopped.clone()).is_err());Ok(())
    }
    #[test]
    fn retained_output_views_and_pure_presentation_controls_do_not_read_canonical_content() -> Result<()> {
        let mut fixture=fixture()?;corrupt(&fixture,fixture.root_hash)?;
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(fixture.session.host_limits.clone(),&cancel);
        crate::neutral_view::request_bounded(&mut fixture.session,&json!({"method":"viewOrbit","yaw":0.25}),&mut budget)?;
        assert_eq!(budget.read_bytes,0);assert_eq!(fixture.session.view_state["yaw"],0.25);
        let before=fixture.session.view_state.clone();
        assert!(crate::neutral_view::request_bounded(&mut fixture.session,&json!({"method":"viewImage","imagePanX":2,"imageZoom":0}),&mut budget).is_err());
        assert_eq!(fixture.session.view_state,before);
        fixture.session.output_only=true;
        fixture.session.generated=Arc::new(BTreeMap::from([(fixture.chosen.clone(),json!({"id":fixture.chosen,"kind":"Object","type":"native:retained-result",
            "payload":{"role":"executable.results","title":"Actual retained result","text":"retained authored text"}}))]));
        let cancel=Arc::new(AtomicBool::new(false));let mut budget=Budget::new(fixture.session.host_limits.clone(),&cancel);
        let output=fixture.session.snapshot_derivative_bounded(&json!({"method":"derivativeSelect","object":fixture.chosen}),&mut budget,cancel.clone())?;
        assert_eq!(budget.read_bytes,0);assert_eq!(output["outputView"],true);assert_eq!(output["canonicalPublication"],false);
        assert_eq!(output["objects"][&fixture.chosen]["payload"]["text"],"retained authored text");Ok(())
    }
}
