#![recursion_limit = "512"]
//! Independent read-only v2 kernel. Addresses are snapshot hashes, never filenames.
pub mod compiler;
pub mod neutral;
pub mod operative;
pub mod derivatives;
pub mod knowledge_native;
mod canonical_series;
mod canonical_catalog;
pub mod native_session;
mod voice_ensemble_context;
mod native_owner_knowledge;
pub(crate) mod native_open;
pub(crate) mod native_storage;
pub mod native_construct;
pub mod native_transactions;
pub mod native_tasks;
pub mod native_evolution;
pub(crate) mod native_competence;
mod native_d29_preflight;
pub mod native_kernels;
pub mod native_acceleration;
#[cfg(target_os="android")]
pub mod native_acceleration_android;
pub(crate) mod native_acceleration_qualification;
pub mod native_program;
mod visual_transfer;
mod visual_structure;
mod visual_field;
mod visual_lift;
mod native_artwork_texture;
mod visual_landmarks;
mod knowledge_media;
mod knowledge_run;
mod knowledge_identify;
mod knowledge_learning;
mod knowledge_visual;
mod knowledge_proportions;
mod knowledge_audio;
mod knowledge_relations;
mod knowledge_grounding;
mod knowledge_appearance;
mod knowledge_methodology_alternatives;
mod knowledge_causal_retake_trials;
pub(crate) mod native_independent_metrics;
pub mod owned_inference;
pub(crate) mod owned_backward;
pub mod owned_training;
pub(crate) mod owned_contextual_growth;
pub(crate) mod owned_graph;
pub mod owned_decode;
pub(crate) mod writing_lexical_foundation;
pub mod owned_codec;
mod owned_gif;
mod owned_ugoira_clock;
pub mod owned_video;
mod owned_plate_observation;
mod owned_animation_stream;
mod owned_animation_phase_replay;
mod owned_animation_phase_acquisition;
mod owned_animation_phase_adjudication;
mod owned_animation_subframe;
mod owned_spatial_edit;
mod owned_animation_windows;
mod owned_artwork_raster;
mod owned_artwork_flow;
mod owned_artwork_corpus;
mod owned_animation_corpus;
mod owned_sound_corpus;
mod owned_geometry_corpus_flow;
mod owned_artwork_intervention;
mod owned_character_completion;
mod owned_character_hull;
mod owned_surface_edit;
pub(crate) mod owned_json;
pub mod owned_signal;
pub mod owned_mechanics;
pub mod owned_transport;
pub mod owned_inverse_transport;
pub mod owned_surface;
mod owned_spatial_corpus_patch;
mod owned_spatial_corpus_events;
mod owned_spatial_corpus_surface;
mod owned_spatial_rotation;
mod owned_spatial_curve_sampling;
mod owned_spatial_translation;
mod owned_spatial_enrollment;
mod owned_geometry_hierarchy;
mod owned_geometry_articulated_hierarchy;
mod owned_geometry_hierarchy_evidence;
mod owned_spatial_corpus_texture;
pub mod owned_poisson;
mod owned_skin;
mod owned_element;
mod owned_image_stream;
mod owned_animation_vector;
pub mod native_geometry;
pub mod neutral_view;
pub mod component;
pub mod component_binary;
pub mod execution_budget;
mod knowledge;
mod receipt_codec;
mod external_model;
pub mod scene_asset;
mod scene_camera_dolly;
mod compute;
mod search;
pub mod executor;
pub mod persistence;
pub mod profiles;
mod linear_proof;
mod simulation;
mod model_graph;
use rusqlite::{limits::Limit, Connection, OpenFlags};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    error::Error,
    io::{Read, Write},
    path::Path,
};
pub type Result<T> = std::result::Result<T, Box<dyn Error>>;
const CHUNK: usize = 1 << 20;
const META: usize = 32 * CHUNK;
const TABLES: [(&str, &str); 3] = [
    ("blocks", "CREATE TABLE blocks(hash TEXT PRIMARY KEY, codec TEXT NOT NULL, size INTEGER NOT NULL, payload BLOB NOT NULL) WITHOUT ROWID"),
    ("heads", "CREATE TABLE heads(name TEXT PRIMARY KEY, hash TEXT NOT NULL) WITHOUT ROWID"),
    ("snapshots", "CREATE TABLE snapshots(hash TEXT PRIMARY KEY, manifest BLOB NOT NULL) WITHOUT ROWID"),
];

pub fn canonical(v: &Value) -> Result<String> {
    Ok(match v {
        Value::Array(a) => format!(
            "[{}]",
            a.iter()
                .map(canonical)
                .collect::<Result<Vec<_>>>()?
                .join(",")
        ),
        Value::Object(o) => {
            let mut keys: Vec<_> = o.keys().collect();
            keys.sort_by(|a, b| a.encode_utf16().cmp(b.encode_utf16()));
            let parts = keys
                .into_iter()
                .map(|k| {
                    Ok(format!(
                        "{}:{}",
                        canonical(&Value::String(k.clone()))?,
                        canonical(&o[k])?
                    ))
                })
                .collect::<Result<Vec<_>>>()?;
            format!("{{{}}}", parts.join(","))
        }
        Value::String(_) => {
            let mut s = String::new();
            for c in serde_json::to_string(v)?.chars() {
                if c < '\u{7f}' {
                    s.push(c)
                } else {
                    for unit in c.encode_utf16(&mut [0; 2]) {
                        s.push_str(&format!("\\u{unit:04x}"));
                    }
                }
            }
            s
        }
        Value::Number(n) => {
            let i = n.as_i64().ok_or("E_TYPE")?;
            if i.unsigned_abs() > 9_007_199_254_740_991 {
                return Err("E_TYPE".into());
            }
            i.to_string()
        }
        _ => v.to_string(),
    })
}

mod legacy;
mod legacy_metadata;
mod schema;
/// Install an upper bound without relaxing an existing connection policy.
/// sqlite3_limit returns the *old* limit and can silently clamp the requested
/// value. A zero expression-depth hard limit means no enforcement at all.
pub(crate) fn restrict_sqlite(db: &Connection, kind: Limit, requested: i32) -> Result<()> {
    if requested <= 0 {
        return Err("E_RESOURCE: invalid SQLite ceiling".into());
    }
    let ceiling = requested.min(db.limit(kind)?);
    db.set_limit(kind, ceiling)?;
    let installed = db.limit(kind)?;
    if installed <= 0 || installed > ceiling {
        return Err(format!("E_RESOURCE: SQLite {kind:?} ceiling not enforced").into());
    }
    Ok(())
}

pub struct Package(Connection, Option<legacy::Legacy>);
impl Package {
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let mut file = std::fs::File::open(&path)?;
        let mut header = [0u8; 16];
        file.read_exact(&mut header)?;
        if &header[..8] == b"ASTERION" {
            return Ok(Self(
                Connection::open_in_memory()?,
                Some(legacy::Legacy::open(file, header)?),
            ));
        }
        drop(file);
        let c = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        restrict_sqlite(&c, Limit::SQLITE_LIMIT_LENGTH, (META + CHUNK) as i32)?;
        c.execute_batch(
            "PRAGMA trusted_schema=OFF; PRAGMA query_only=ON; PRAGMA mmap_size=0; PRAGMA cache_size=-2048;",
        )?;
        let pragma = |s| c.query_row(s, [], |r| r.get::<_, i64>(0));
        if pragma("PRAGMA application_id")? != 0x41535452 || pragma("PRAGMA user_version")? != 2 {
            return Err("E_HEADER".into());
        }
        let mut stmt=c.prepare("SELECT CASE WHEN length(name)<=128 THEN name END,CASE WHEN length(sql)<=8192 THEN sql END FROM sqlite_master ORDER BY name LIMIT 4")?;
        let rows = stmt
            .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        if !rows
            .iter()
            .map(|(n, s)| (n.as_str(), s.as_str()))
            .eq(TABLES)
        {
            return Err("E_SCHEMA".into());
        }
        drop(stmt);
        Ok(Self(c, None))
    }
    pub fn head(&self, branch: &str) -> Result<String> {
        if let Some(l) = &self.1 {
            if branch == "main" {
                return Ok(l.id.clone());
            }
            return Err("E_DEP: historical branch".into());
        }
        Ok(self
            .0
            .query_row("SELECT hash FROM heads WHERE name=?", [branch], |r| {
                r.get(0)
            })?)
    }
    pub fn manifest(&self,rev:&str)->Result<Value>{
        self.manifest_bounded(rev,crate::operative::Limits::default().memory_bytes)
    }
    pub(crate) fn manifest_bounded(&self,rev:&str,maximum:u64)->Result<Value>{
        if let Some(l)=&self.1{
            if rev!=l.id{return Err("E_INTEGRITY: historical pin".into());}
            let extent=crate::native_program::value_bytes(&l.manifest,maximum,0)?;
            if extent.checked_mul(2).is_none_or(|peak|peak>maximum){return Err("E_RESOURCE_EXHAUSTED: cloned historical manifest".into());}
            return Ok(l.manifest.clone());
        }
        let limit=(maximum/2).min(META as u64);
        let raw:Vec<u8>=self.0.query_row(
            "SELECT manifest FROM snapshots WHERE hash=?1 AND length(manifest)<=?2",
            rusqlite::params![rev,limit],|r|r.get(0))?;
        let m=legacy_metadata::parse(&raw,Some(rev),maximum)?;
        schema::manifest(&m)?;
        Ok(m)
    }
    fn block(&self,key:&str,max:usize)->Result<Vec<u8>>{self.block_with_extent(key,max,None)}
    pub(crate) fn block_with_extent(&self,key:&str,max:usize,extent:Option<(u64,u64)>)->Result<Vec<u8>>{
        let (codec,size,data):(String,usize,Vec<u8>)=self.0.query_row(
            "SELECT codec,size,payload FROM blocks WHERE hash=?1 AND size BETWEEN 0 AND ?2 AND length(payload)<=?2
             AND (?3 IS NULL OR (size=?3 AND length(payload)=?4))",
            rusqlite::params![key,max,extent.map(|pair|pair.0),extent.map(|pair|pair.1)],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?)))?;
        let raw = match codec.as_str() {
            "raw" => data,
            "zlib" => {
                let mut buf=Vec::new();buf.try_reserve_exact(size)?;
                if buf.capacity()>size{return Err("E_RESOURCE_EXHAUSTED: exact compatibility codec buffer".into());}
                buf.resize(size,0);
                let mut d=flate2::read::ZlibDecoder::new(data.as_slice());
                d.read_exact(&mut buf)?;
                let mut extra=[0u8;1];
                if d.read(&mut extra)?!=0||d.total_in()!=data.len()as u64 {
                    return Err("E_INTEGRITY".into());
                }
                buf
            }
            _ => return Err("E_COMPONENT".into()),
        };
        if raw.len() != size || format!("{:x}", Sha256::digest(&raw)) != key {
            return Err("E_INTEGRITY".into());
        }
        Ok(raw)
    }
    pub fn object(&self, rev: &str, id: &str) -> Result<Value> {
        if let Some(l) = &self.1 {
            if rev == l.id {
                return l.object(id);
            }
            return Err("E_INTEGRITY: historical pin".into());
        }
        let m = self.manifest(rev)?;
        let key = m["objects"][id].as_str().ok_or("E_DEFINITION")?;
        let free=legacy_metadata::free_after(&m)?;
        // Stored and inflated buffers may coexist. Keep them inside the
        // workspace left by the actual manifest before asking SQLite to read.
        let maximum=usize::try_from(free/4)?.min(META);
        let obj=legacy_metadata::parse(&self.block(key,maximum)?,Some(key),free)?;
        if obj["id"].as_str() != Some(id) {
            return Err("E_INTEGRITY".into());
        }
        schema::object(&obj)?;
        Ok(obj)
    }
    pub fn range(&self,rev:&str,id:&str,start:u64,end:u64,sink:impl Write)->Result<()>{
        let selected=end.checked_sub(start).ok_or("E_RANGE: reversed resource interval")?;
        let mut limits=operative::Limits::default();
        limits.work=1<<34;limits.read_bytes=1<<34;
        limits.output_bytes=selected.checked_mul(2).ok_or("E_LIMIT: legacy range output allowance")?;
        let cancel=std::sync::atomic::AtomicBool::new(false);
        self.range_bounded(rev,id,start,end,sink,&mut operative::Budget::new(limits,&cancel))
    }
    pub(crate) fn range_bounded(&self,rev:&str,id:&str,start:u64,end:u64,mut sink:impl Write,b:&mut operative::Budget<'_>)->Result<()>{
        if let Some(l)=&self.1{
            if rev!=l.id{return Err("E_INTEGRITY: historical pin".into());}
            return l.range_bounded(id,start,end,sink,b);
        }
        b.charge(1,0)?;
        let raw:u64=self.0.query_row("SELECT length(manifest) FROM snapshots WHERE hash=? AND length(manifest)<=33554432",[rev],|r|r.get(0))?;
        // Never materialize an entire compatibility manifest under a grant
        // meant only for a tiny caller-provided byte slice.
        b.charge(raw.div_ceil(8)+1,raw)?;
        let m=self.manifest_bounded(rev,b.limits.memory_bytes)?;
        let manifest_memory=crate::native_program::value_bytes(&m,b.limits.memory_bytes,0)?;
        let r=&m["resources"][id];let size=r["size"].as_u64().ok_or("E_DEP")?;
        if start>end||end>size{return Err("E_RANGE".into());}
        let mut at=start;
        while at<end{
            let i=at/CHUNK as u64;
            let key=r["chunks"][usize::try_from(i)?].as_str().ok_or("E_INDEX")?;
            b.charge(1,0)?;
            let (raw,stored):(u64,u64)=self.0.query_row(
                "SELECT size,length(payload) FROM blocks WHERE hash=?1 AND size BETWEEN 0 AND ?2 AND length(payload)<=?2",
                rusqlite::params![key,CHUNK],|r|Ok((r.get(0)?,r.get(1)?)))?;
            let peak=manifest_memory.checked_add(raw).and_then(|n|n.checked_add(stored)).and_then(|n|n.checked_add(128<<10))
                .ok_or("E_LIMIT: compatibility chunk and codec workspace")?;
            if peak>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: compatibility resource retained workspace".into());}
            b.charge((raw+stored).div_ceil(8)+1,stored)?;
            let block=self.block_with_extent(key,CHUNK,Some((raw,stored)))?;
            if block.len()as u64!=raw||raw!=(size-i*CHUNK as u64).min(CHUNK as u64){return Err("E_INTEGRITY: compatibility block extent".into());}
            let offset=(at%CHUNK as u64)as usize;let length=(end-at).min((block.len()-offset)as u64)as usize;
            crate::native_storage::retain(b,length as u64)?;
            sink.write_all(&block[offset..offset+length])?;at+=length as u64;
        }
        Ok(())
    }

}
#[cfg(target_os="android")]
mod android;
#[cfg(any(target_os="android",feature="phone-qualification-fixtures"))]
mod android_video_decode;
pub mod evolution;
pub mod host;
mod inspection;
pub mod media;
pub mod migrate;
#[cfg(feature = "desktop")]
pub mod playback;
pub mod scene;
mod semantic;
mod trust;
mod collaboration;
mod platform;
mod template;
pub mod session;
