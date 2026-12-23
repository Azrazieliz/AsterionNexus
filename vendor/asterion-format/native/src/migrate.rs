//! Migrate a whole pinned graph into a newly and atomically published directory.
use crate::{persistence::Delta, session::string, Package, Result};
use serde_json::{json, Value};
use std::{
    collections::BTreeMap,
    io::{Read, Seek},
    path::{Path, PathBuf},
};
fn suffix(profile: &str) -> Result<&str> {
    Ok(match profile {
        "model" => ".astmodel",
        "asset" => ".asta",
        "knowledge" => ".astk",
        "intelligence" => ".asterion",
        _ => return Err("E_SCHEMA".into()),
    })
}
pub fn graph(paths: &[PathBuf], dest: &Path) -> Result<Value> {
    if dest.exists() || paths.is_empty() {
        return Err("E_CONFLICT: expected a new destination and input files".into());
    }
    let mut inputs = BTreeMap::new();
    for path in paths {
        let p = Package::open(path)?;
        let pin = p.head("main")?;
        let m = p.manifest(&pin)?;
        if m["version"] != 1 {
            return Err("E_COMPATIBILITY: expected v0.1 input".into());
        }
        if inputs
            .insert(string(&m, "id")?.to_owned(), (p, pin, m))
            .is_some()
        {
            return Err("E_COLLISION: package identity".into());
        }
    }
    // Reserve the destination with create_dir (including concurrent callers). All contents are
    // prepared privately and each publication is a non-overwriting hard link.
    let parent = dest
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or(Path::new("."));
    let stage = tempfile::tempdir_in(parent)?;
    let mut done: BTreeMap<String, (Package, String, PathBuf)> = BTreeMap::new();
    let mut result = json!({});
    while done.len() < inputs.len() {
        let mut changed = false;
        for (id, (p, pin, m)) in &inputs {
            if done.contains_key(id) {
                continue;
            }
            let mut deps = json!({});
            let mut embeds = vec![];
            let mut ready = true;
            for (k, old) in m["dependencies"].as_object().ok_or("E_SCHEMA")? {
                if inputs.get(k).is_none_or(|(_, rev, _)| old != rev) {
                    return Err("E_DEP: missing or mismatched historical pin".into());
                }
                if let Some((child, rev, _)) = done.get(k) {
                    deps[k] = json!(rev);
                    if child.manifest(rev)?["profile"] == "asset" {
                        embeds.push((child, rev.as_str()))
                    }
                } else {
                    ready = false
                }
            }
            if !ready {
                continue;
            }
            let mut objects = vec![];
            for k in m["objects"].as_object().ok_or("E_SCHEMA")?.keys() {
                objects.push(p.object(pin, k)?);
            }
            let mut files = vec![];
            for (name, desc) in m["resources"].as_object().ok_or("E_SCHEMA")? {
                let mut f = tempfile::tempfile_in(stage.path())?;
                p.range(
                    pin,
                    name,
                    0,
                    desc["size"].as_u64().ok_or("E_INDEX")?,
                    &mut f,
                )?;
                f.rewind()?;
                files.push((name, f));
            }
            let mut metadata = m["metadata"].clone();
            if metadata.get("org.asterion.migration").is_some() {
                return Err("E_COLLISION: migration namespace".into());
            }
            metadata["org.asterion.migration"] = json!({"format":"0.1","hash":pin,"profile":m["legacyProfile"],"revision":m["legacyRevision"]});
            let profile = string(m, "profile")?;
            let path = stage.path().join(format!("{id}{}", suffix(profile)?));
            let rev = Package::create(
                &path,
                id,
                profile,
                "migrate-v0.1",
                Delta {
                    objects: &objects,
                    embedded: embeds,
                    resources: files
                        .iter_mut()
                        .map(|(k, f)| (k.as_str(), f as &mut dyn Read))
                        .collect(),
                    dependencies: Some(deps),
                    metadata: Some(metadata),
                    entrypoints: Some(m["entrypoints"].clone()),
                },
            )?;
            result[id] = json!(rev);
            done.insert(id.clone(), (Package::open(&path)?, rev, path));
            changed = true;
        }
        if !changed {
            return Err("E_DEP: historical dependency cycle".into());
        }
    }
    let mut assets = vec![];
    for (p, pin, _) in done.values() {
        if p.manifest(pin)?["profile"] == "asset" {
            assets.push((p, pin.as_str()))
        }
    }
    if !assets.is_empty() {
        let mut id = "MigratedAssets".to_string();
        while done.contains_key(&id) {
            id.push('X')
        }
        let path = stage.path().join(format!("{id}.astk"));
        let rev = Package::create(
            &path,
            &id,
            "knowledge",
            "edit",
            Delta {
                embedded: assets,
                ..Default::default()
            },
        )?;
        result[&id] = json!(rev);
        done.insert(id, (Package::open(&path)?, rev, path));
    }
    let files = done.into_values().map(|(_, _, p)| p).collect::<Vec<_>>();
    std::fs::create_dir(dest)?;
    let mut published = vec![];
    for path in files {
        let target = dest.join(path.file_name().ok_or("E_IO")?);
        if let Err(e) = std::fs::hard_link(path, &target) {
            for p in published {
                let _ = std::fs::remove_file(p);
            }
            let _ = std::fs::remove_dir(dest);
            return Err(e.into());
        }
        published.push(target);
    }
    Ok(result)
}
