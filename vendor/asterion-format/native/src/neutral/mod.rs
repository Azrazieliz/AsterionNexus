//! Checkpoint 19 neutral physical and semantic foundations.
//!
//! This route is distinct from the historical SQLite v2 reader. The physical
//! container is an append-only realization; no byte offset enters semantic
//! identity. The runtime must supply its trusted publication policy when it
//! opens a file: cryptographic validity alone never establishes authority.
pub mod cbor;
pub mod closure;
pub mod container;
pub mod identity;
pub mod merkle;

pub use identity::{Digest, NamespaceId, SemanticId};

use crate::Result;

/// Physical chunk tags. Unknown tags remain verifiable/copyable opaque bytes.
/// The four domain-bearing kinds remain Object, Assertion, Relation, Mechanism;
/// the other tags describe envelope, indexing, or native storage machinery.
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct ChunkKind(pub u16);
impl ChunkKind {
    pub const MANIFEST: Self = Self(1);
    pub const OBJECT: Self = Self(2);
    pub const ASSERTION: Self = Self(3);
    pub const RELATION: Self = Self(4);
    pub const MECHANISM: Self = Self(5);
    pub const NATIVE: Self = Self(6);
    pub const MERKLE: Self = Self(7);
    pub const CLOSURE: Self = Self(8);
    pub const LOCATOR: Self = Self(9);
    pub const AUTHORITY: Self = Self(10);
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Chunk {
    pub kind: ChunkKind,
    pub bytes: Vec<u8>,
}
impl Chunk {
    pub fn digest(&self) -> Digest { Digest::chunk(self.kind, &self.bytes) }
}

/// Reads return hash-verified immutable bytes. Storage/discovery owns no model.
pub trait ChunkRead {
    fn get(&self, digest: Digest) -> Result<Chunk>;
    /// Decode/copy within the supplied remaining live-memory grant. Every
    /// native store implements this before allocation, including in-memory
    /// stores; a caller must not merely inspect the returned size afterward.
    fn get_bounded(&self,digest:Digest,memory:u64,cancel:&std::sync::atomic::AtomicBool)->Result<Chunk>;
}

/// A staged write does not publish an authoritative revision.
pub trait ChunkWrite: ChunkRead {
    fn put(&mut self, kind: ChunkKind, bytes: &[u8]) -> Result<Digest>;
}

/// Bounded staging store used by native construction and transactional callers.
/// It contains actual bytes, including bytes for all accepted dependencies.
pub struct MemoryStore {
    chunks: std::collections::BTreeMap<Digest, Chunk>,
    used: usize,
    limit: usize,
}
impl MemoryStore {
    pub fn new(limit: usize) -> Self {
        Self { chunks: Default::default(), used: 0, limit }
    }
    pub fn bytes(&self) -> usize { self.used }
    pub fn chunks(&self) -> impl Iterator<Item = (Digest, &Chunk)> {
        self.chunks.iter().map(|(key, value)| (*key, value))
    }
}
impl ChunkRead for MemoryStore {
    fn get(&self, digest: Digest) -> Result<Chunk> {
        self.chunks.get(&digest).cloned().ok_or_else(||
            format!("E_UNAVAILABLE: native chunk {digest}").into())
    }
    fn get_bounded(&self,digest:Digest,memory:u64,cancel:&std::sync::atomic::AtomicBool)->Result<Chunk>{
        if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: native staged read".into());}
        let chunk=self.chunks.get(&digest).ok_or("E_UNAVAILABLE: staged native chunk")?;
        if chunk.bytes.len()as u64>memory{return Err("E_LIMIT: staged native copy memory".into());}Ok(chunk.clone())
    }
}
impl ChunkWrite for MemoryStore {
    fn put(&mut self, kind: ChunkKind, bytes: &[u8]) -> Result<Digest> {
        let digest = Digest::chunk(kind, bytes);
        if self.chunks.contains_key(&digest) { return Ok(digest); }
        // Charge key/tree/Vec bookkeeping as well as payload bytes; zero-sized
        // chunks must not bypass the staging memory reservation.
        let charge = bytes.len().checked_add(96).ok_or("E_LIMIT: staged native extent")?;
        let used = self.used.checked_add(charge).filter(|n| *n <= self.limit)
            .ok_or("E_LIMIT: staged native bytes")?;
        let mut owned = Vec::new();
        owned.try_reserve_exact(bytes.len())?;
        owned.extend_from_slice(bytes);
        self.chunks.insert(digest, Chunk { kind, bytes: owned });
        self.used = used;
        Ok(digest)
    }
}
