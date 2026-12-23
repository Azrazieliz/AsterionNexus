//! Structured, paged inspection stays available when executable dependencies are missing.
use crate::{
    component,
    session::{string, Session},
    Package, Result, CHUNK,
};
use serde_json::{json, Value};
use std::{
    collections::BTreeSet,
    sync::atomic::{AtomicBool, Ordering},
};
impl Package {
    pub fn verify(&self, revision: &str, cancel: &AtomicBool) -> Result<Value> {
        let mut work = vec![(revision.to_string(), None::<String>)];
        let mut visited = BTreeSet::new();
        let mut objects = 0u64;
        let mut resources = 0u64;
        while let Some((rev, expected_id)) = work.pop() {
            let m = self.manifest(&rev)?;
            if expected_id.is_some_and(|id| m["id"] != id) {
                return Err("E_INTEGRITY: nested or parent identity".into());
            }
            if !visited.insert(rev.clone()) {
                continue;
            }
            for id in m["objects"].as_object().ok_or("E_SCHEMA")?.keys() {
                if cancel.load(Ordering::Relaxed) {
                    return Err("E_CANCELLED".into());
                }
                self.object(&rev, id)?;
                objects += 1;
            }
            for (id, r) in m["resources"].as_object().ok_or("E_SCHEMA")? {
                let size = r["size"].as_u64().ok_or("E_INDEX")?;
                if m["version"] == 1 {
                    self.range(&rev, id, 0, size, std::io::sink())?;
                } else {
                    for (i, k) in r["chunks"].as_array().ok_or("E_INDEX")?.iter().enumerate() {
                        if cancel.load(Ordering::Relaxed) {
                            return Err("E_CANCELLED".into());
                        }
                        let bytes = self.block(k.as_str().ok_or("E_INDEX")?, CHUNK)?;
                        if bytes.len() as u64
                            != (size - (i as u64) * CHUNK as u64).min(CHUNK as u64)
                        {
                            return Err("E_INTEGRITY: chunk length".into());
                        }
                    }
                }
                resources += 1;
            }
            for (id, k) in m["embedded"].as_object().ok_or("E_SCHEMA")? {
                work.push((k.as_str().ok_or("E_INDEX")?.into(), Some(id.clone())))
            }
            if let Some(parent) = m["parent"].as_str() {
                work.push((parent.into(), Some(string(&m, "id")?.into())))
            }
        }
        Ok(
            json!({"verified":true,"snapshots":visited.len(),"objects":objects,"resources":resources}),
        )
    }
    pub fn heads(&self) -> Result<Value> {
        if let Some(l) = &self.1 {
            return Ok(json!({"main":l.id}));
        }
        let mut m = json!({});
        let mut stmt = self
            .0
            .prepare("SELECT name,hash FROM heads ORDER BY name")?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        for row in rows {
            let (k, v) = row?;
            m[k] = json!(v);
        }
        Ok(m)
    }
}
impl Session {
    pub fn inspect_request(&self, q: &Value, cancel: &AtomicBool) -> Result<Value> {
        let method = string(q, "method")?;
        let m = &self.manifest;
        if method == "verify" {
            return self.package.verify(&self.revision, cancel);
        }
        if method == "heads" {
            return self.package.heads();
        }
        if method == "history" {
            let limit = q.get("limit").map_or(Some(64), Value::as_u64)
                .filter(|n| (1..=256).contains(n)).ok_or("E_LIMIT: history page")? as usize;
            let mut pin = q.get("start").map(|v| v.as_str().ok_or("E_TYPE")).transpose()?
                .unwrap_or(&self.revision).to_owned();
            let mut revisions = vec![];
            for _ in 0..limit {
                if cancel.load(Ordering::Relaxed) {
                    return Err("E_CANCELLED".into());
                }
                let snapshot = self.package.manifest(&pin)?;
                if snapshot["id"] != m["id"] || snapshot["profile"] != m["profile"] {
                    return Err("E_SCOPE: unrelated revision".into());
                }
                revisions.push(json!({"revision":pin,"parent":snapshot["parent"],"reason":snapshot["reason"]}));
                match snapshot["parent"].as_str() {
                    Some(parent) => pin = parent.to_owned(),
                    None => return Ok(json!({"items":revisions,"next":null})),
                }
            }
            return Ok(json!({"items":revisions,"next":pin}));
        }
        if method == "compare" {
            let other = self.package.manifest(string(q, "revision")?)?;
            if other["id"] != m["id"] {
                return Err("E_SCOPE: unrelated package".into());
            }
            let mut changes = json!({});
            for k in [
                "objects",
                "resources",
                "embedded",
                "dependencies",
                "metadata",
            ] {
                let a = other[k].as_object().ok_or("E_SCHEMA")?;
                let b = m[k].as_object().ok_or("E_SCHEMA")?;
                let ids: BTreeSet<_> = a.keys().chain(b.keys()).collect();
                changes[k] = json!(ids
                    .into_iter()
                    .filter(|id| a.get(*id) != b.get(*id))
                    .collect::<Vec<_>>());
            }
            return Ok(changes);
        }
        if method == "requirements" {
            let o = self.package.object(&self.revision, string(q, "id")?)?;
            let v = &o["value"];
            let mut gaps = vec![];
            if o["type"] == "core:representation"
                && !matches!(
                    v["kind"].as_str(),
                    Some(
                        "page"
                            | "publication"
                            | "curve"
                            | "table"
                            | "layers"
                            | "rig"
                            | "mesh"
                            | "lattice"
                            | "clip"
                            | "media"
                            | "board"
                            | "workspace"
                    )
                )
            {
                gaps.push(json!({"code":"E_MATERIALIZATION","kind":v["kind"]}))
            }
            if o["type"]=="core:representation"&&v["kind"]=="workspace"{
                if let Err(e)=crate::scene::workspace::validate(v){
                    gaps.push(json!({"code":"E_MATERIALIZATION","kind":"workspace","diagnostic":e.to_string()}));
                }
            }
            if o["type"] == "core:gap" {
                gaps.push(json!({"code":"E_SEMANTIC","reason":v["reason"]}))
            }
            if o["type"] == "component:wasm" {
                if !matches!(v["abi"].as_str(), Some("wasm/i32-v1" | "wasm/packed-json-v1" | "wasm/buffers-v1")) {
                    gaps.push(json!({"code":"E_COMPONENT","abi":v["abi"]}));
                }
                if v["backend"] != component::BACKEND
                    && !v["compatibleBackends"]
                        .as_array()
                        .is_some_and(|a| a.iter().any(|e| e == component::BACKEND))
                {
                    gaps.push(json!({"code":"E_COMPONENT","backend":v["backend"]}))
                }
                if !self.wasm {
                    gaps.push(json!({"code":"E_PERMISSION","capability":"compute.wasm"}))
                }
            }
            if o["type"]=="asset:gltf"{
                if v["version"]!=1{gaps.push(json!({"code":"E_COMPATIBILITY","profile":"asset:gltf","version":v["version"]}));}
                if !v["binary"].as_str().is_some_and(|s|s.split_once('/').is_some_and(|(p,o)|crate::persistence::ident(p)&&crate::persistence::ident(o))){
                    gaps.push(json!({"code":"E_DEFINITION","profile":"asset:gltf","field":"binary"}));
                }
            }
            let statuses = self.dependencies_status();
            for r in o["refs"].as_array().ok_or("E_SCHEMA")? {
                let (owner, _) = string(r, "target")?.split_once('/').ok_or("E_SCOPE")?;
                if m["id"] != owner && statuses[owner]["available"] != true {
                    gaps.push(json!({"code":"E_DEP","address":r["target"]}))
                }
            }
            let mut result=json!({"scope":"direct declarations","inspectable":true,"type":o["type"],"requirements":gaps,
                "executionRoute":if o["type"]=="component:wasm"&&v["abi"]=="wasm/buffers-v1" {json!("componentMaterialize")} else {Value::Null}});
            if o["type"]=="asset:gltf"{
                result["materialization"]=json!({"profile":"native-gltf-static/1","declaredVersion":v["version"],
                    "inspectionRoute":if v["version"]==1{json!("sceneDescribe")}else{Value::Null},
                    "state":"not-evaluated","resourceIntegrityVerified":false,"featuresEvaluated":false,
                    "qualityQualified":false,"ownerAccepted":false});
            }
            return Ok(result);
        }
        let index = m["objects"].as_object().ok_or("E_SCHEMA")?;
        let limit = q
            .get("limit")
            .map_or(Some(100), Value::as_u64)
            .filter(|n| (1..=1000).contains(n))
            .ok_or("E_LIMIT: query page")? as usize;
        let start = q
            .get("after")
            .map(|v| v.as_str().ok_or("E_TYPE"))
            .transpose()?
            .unwrap_or("");
        let mut items = vec![];
        let mut scan = 0;
        let mut next = None;
        for (id, key) in index.iter().filter(|(id, _)| id.as_str() > start) {
            if cancel.load(Ordering::Relaxed) {
                return Err("E_CANCELLED".into());
            }
            let o = self.package.object(&self.revision, id)?;
            scan += 1;
            if method == "query" {
                if q.get("type").is_none_or(|t| *t == o["type"]) {
                    items.push(json!({"address":format!("{}/{}",string(m,"id")?,id),"hash":key,"type":o["type"]}));
                }
            } else {
                let matches = o["refs"]
                    .as_array()
                    .ok_or("E_SCHEMA")?
                    .iter()
                    .filter(|edge| {
                        q.get("target").is_none_or(|v| *v == edge["target"])
                            && q.get("relation").is_none_or(|v| *v == edge["relation"])
                    })
                    .collect::<Vec<_>>();
                if !matches.is_empty() {
                    items.push(
                        json!({"address":format!("{}/{}",string(m,"id")?,id),"refs":matches}),
                    );
                }
            }
            if scan >= 4096 || items.len() >= limit {
                next = Some(id);
                break;
            }
        }
        Ok(json!({"revision":self.revision,"items":items,"after":next}))
    }
}
