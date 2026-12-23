use crate::{persistence::ident, Result, CHUNK};
use serde_json::Value;
pub fn digest(v: &Value) -> bool {
    v.as_str().is_some_and(|s| {
        s.len() == 64
            && s.bytes()
                .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
    })
}
fn typename(s: &str) -> bool {
    s.split_once(':').is_some_and(|(a, b)| {
        [a, b].iter().all(|s| {
            s.as_bytes().first().is_some_and(u8::is_ascii_lowercase)
                && s.bytes()
                    .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b"._-".contains(&b))
        })
    })
}
pub fn object(o: &Value) -> Result<()> {
    if !o["id"].as_str().is_some_and(ident)
        || !o["type"].as_str().is_some_and(typename)
        || o.get("value").is_none()
    {
        return Err("E_TYPE: object identity or type".into());
    }
    // Content-specific capability validation belongs to the consuming
    // profile, not to the neutral container's object decoder.
    for r in o["refs"].as_array().ok_or("E_TYPE: object relations")? {
        if !r["target"]
            .as_str()
            .and_then(|v| v.split_once('/'))
            .is_some_and(|(p, k)| ident(p) && ident(k))
            || !r["relation"].as_str().is_some_and(ident)
            || !r["type"].as_str().is_some_and(typename)
        {
            return Err("E_TYPE: relation".into());
        }
    }
    Ok(())
}
pub fn manifest(m: &Value) -> Result<()> {
    if m["version"] != 2
        || !m["id"].as_str().is_some_and(ident)
        || !matches!(
            m["profile"].as_str(),
            Some("knowledge" | "asset" | "model" | "intelligence")
        )
        || !m["metadata"].is_object()
    {
        return Err("E_SCHEMA: manifest".into());
    }
    for k in ["objects", "dependencies", "embedded"] {
        for (id, hash) in m[k].as_object().ok_or("E_SCHEMA: index")? {
            if !ident(id) || !digest(hash) {
                return Err("E_INDEX: object or snapshot digest".into());
            }
        }
    }
    for (id, r) in m["resources"]
        .as_object()
        .ok_or("E_SCHEMA: resource index")?
    {
        let size = r["size"].as_u64().ok_or("E_INDEX: resource size")?;
        let chunks = r["chunks"].as_array().ok_or("E_INDEX: chunks")?;
        if !ident(id)
            || chunks.len() as u64 != size.div_ceil(CHUNK as u64)
            || !chunks.iter().all(digest)
        {
            return Err("E_INDEX: resource extent".into());
        }
    }
    if !m["parent"].is_null() && !digest(&m["parent"]) {
        return Err("E_INDEX: parent".into());
    }
    let mut last = "";
    for e in m["entrypoints"].as_array().ok_or("E_SCHEMA: entrypoints")? {
        let e = e.as_str().ok_or("E_TYPE")?;
        if e <= last || m["objects"].get(e).is_none() {
            return Err("E_INDEX: entrypoint".into());
        }
        last = e;
    }
    Ok(())
}
