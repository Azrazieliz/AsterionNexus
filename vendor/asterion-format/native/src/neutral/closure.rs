//! Hash-bound dependency closure, selective materialization and retention.
//! Ordinary hashes in provenance are not byte dependencies. Actual native byte
//! references use CHUNK_REF_TAG; manifests, Merkle nodes and explicit closure
//! descriptors additionally carry their specified dependency semantics.
use super::{cbor::{self, Limits as CborLimits, Value}, identity::{DependencyClass, Digest, SignedManifest}, Chunk, ChunkKind, ChunkRead, ChunkWrite};
use crate::Result;
use std::{collections::{BTreeMap, BTreeSet}, sync::atomic::{AtomicBool, Ordering}};

pub const CHUNK_REF_TAG: u64 = 60_003;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ChunkRef { pub digest: Digest, pub kind: ChunkKind, pub raw_bytes: u64 }
impl ChunkRef {
    pub fn from_chunk(chunk: &Chunk) -> Self { Self { digest: chunk.digest(), kind: chunk.kind, raw_bytes: chunk.bytes.len() as u64 } }
    pub fn value(self) -> Value {
        Value::Tag(CHUNK_REF_TAG, Box::new(Value::Array(vec![self.digest.value(), Value::Unsigned(u64::from(self.kind.0)), Value::Unsigned(self.raw_bytes)])))
    }
    pub fn from_value(value: &Value) -> Result<Self> {
        let Value::Tag(CHUNK_REF_TAG, inner) = value else { return Err("E_CLOSURE: typed chunk reference required".into()); };
        let a = inner.array()?;
        if a.len() != 3 { return Err("E_CLOSURE: chunk reference extent".into()); }
        Ok(Self { digest: Digest::from_value(&a[0])?, kind: ChunkKind(u16::try_from(a[1].unsigned()?)?), raw_bytes: a[2].unsigned()? })
    }
    pub fn verify(&self, chunk: &Chunk) -> Result<()> {
        if chunk.kind != self.kind || chunk.bytes.len() as u64 != self.raw_bytes || chunk.digest() != self.digest {
            return Err("E_INTEGRITY: native reference kind, extent or digest".into());
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Edge { pub target: ChunkRef, pub class: DependencyClass, pub scope: String }
impl Edge {
    fn value(&self) -> Result<Value> {
        if self.scope.is_empty() || self.scope.len() > 4096 { return Err("E_CLOSURE: edge scope".into()); }
        Ok(Value::Array(vec![self.target.value(), Value::Unsigned(self.class.code()), Value::Text(self.scope.clone())]))
    }
    fn from_value(value: &Value) -> Result<Self> {
        let a = value.array()?;
        if a.len() != 3 { return Err("E_CLOSURE: dependency edge".into()); }
        let scope=a[2].string()?;
        if scope.is_empty()||scope.len()>4096{return Err("E_CLOSURE: edge scope".into());}
        Ok(Self{target:ChunkRef::from_value(&a[0])?,class:DependencyClass::from_code(a[1].unsigned()?)?,scope:scope.into()})
    }
}

/// A closure descriptor binds precise byte dependencies to one operation's
/// scope. Its body and required members are materialized inside the file.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Closure {
    pub operation: String,
    pub roots: Vec<Edge>,
}
impl Closure {
    pub fn bytes(&self) -> Result<Vec<u8>> {
        if self.operation.is_empty() || self.operation.len() > 4096 { return Err("E_CLOSURE: operation role".into()); }
        let mut roots = self.roots.iter().collect::<Vec<_>>();
        roots.sort_by(|a, b| (a.target.digest, a.class.code(), &a.scope).cmp(&(b.target.digest, b.class.code(), &b.scope)));
        if roots.windows(2).any(|p| p[0].target.digest == p[1].target.digest && p[0].class == p[1].class && p[0].scope == p[1].scope) {
            return Err("E_CLOSURE: duplicate dependency edge".into());
        }
        cbor::encode(&Value::map([(0, Value::text("asterion.closure/1")), (1, Value::Text(self.operation.clone())),
            (2, Value::Array(roots.into_iter().map(Edge::value).collect::<Result<_>>()?))]), CborLimits::default())
    }
    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        Self::from_bytes_bounded(bytes,256<<20)
    }
    pub fn from_bytes_bounded(bytes:&[u8],memory:u64)->Result<Self>{
        if bytes.len()as u64>memory/4{return Err("E_LIMIT: closure descriptor working set".into());}
        let value=cbor::decode_bounded(bytes,CborLimits::default(),usize::try_from(memory/2)?)?;
        value.exact_fields(&[0,1,2])?;
        if value.field(0)?.string()?!="asterion.closure/1"{return Err("E_CLOSURE: schema".into());}
        let operation=value.field(1)?.string()?;
        if operation.is_empty()||operation.len()>4096{return Err("E_CLOSURE: operation role".into());}
        let encoded=value.field(2)?.array()?;
        let decoded=cbor::value_bytes(&value,memory)?;
        let projection=encoded.iter().try_fold((operation.len()as u64).checked_add(4096).ok_or("E_LIMIT: closure descriptor")?,|total,edge|->Result<u64>{
            let fields=edge.array()?;
            if fields.len()!=3{return Err("E_CLOSURE: dependency edge".into());}
            total.checked_add(std::mem::size_of::<Edge>()as u64).and_then(|n|n.checked_add(fields[2].string().ok()?.len()as u64))
                .ok_or_else(||"E_LIMIT: closure edge projection".into())
        })?;
        if projection.checked_add(decoded).is_none_or(|peak|peak>memory){return Err("E_LIMIT: decoded closure and edge projection memory".into());}
        let mut roots=Vec::new();roots.try_reserve_exact(encoded.len())?;
        if roots.capacity()>encoded.len(){return Err("E_LIMIT: closure edge vector capacity".into());}
        for entry in encoded{
            let edge=Edge::from_value(entry)?;
            if roots.last().is_some_and(|prior:&Edge|{
                (prior.target.digest,prior.class.code(),&prior.scope)>=(edge.target.digest,edge.class.code(),&edge.scope)
            }){return Err("E_CLOSURE: noncanonical dependency order".into());}
            roots.push(edge);
        }
        // The decoder already insists on canonical CBOR. Order is the only
        // typed normalization that differs; verify it without re-encoding a
        // third complete closure beside the input and decoded state.
        Ok(Self{operation:operation.into(),roots})
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Limits { pub chunks: usize, pub bytes: u64, pub depth: usize, pub include_replay: bool, pub include_optional: bool,pub memory_bytes:u64 }
impl Default for Limits {
    fn default() -> Self { Self { chunks: 1_000_000, bytes: 64u64 << 30, depth: 1024, include_replay: false, include_optional: false,memory_bytes:256<<20 } }
}
impl Limits {
    fn includes(&self, class: DependencyClass) -> bool {
        match class { DependencyClass::Operative | DependencyClass::Evidence => true,
            DependencyClass::Replay => self.include_replay, DependencyClass::Optional => self.include_optional }
    }
}

type Dependency=(Digest,Option<ChunkRef>);
const DEPENDENCY_BYTES:u64=std::mem::size_of::<Dependency>()as u64;
struct FrontierEdges{values:Vec<Dependency>,workspace:u64}
impl FrontierEdges{
    fn new(workspace:u64)->Self{Self{values:Vec::new(),workspace}}
    fn push(&mut self,entry:Dependency)->Result<()>{
        if self.values.len()==self.values.capacity(){
            let old=self.values.capacity();
            let maximum=usize::try_from(self.workspace/DEPENDENCY_BYTES)?;
            let target=old.saturating_mul(2).max(1).min(maximum.saturating_sub(old));
            if target<=old{return Err("E_LIMIT: discovered closure edge workspace".into());}
            self.values.try_reserve_exact(target-old)?;
            if self.values.capacity()>target{return Err("E_LIMIT: retained closure edge allocation".into());}
        }
        self.values.push(entry);Ok(())
    }
}
fn references(value:&Value,out:&mut FrontierEdges,remaining:&mut usize)->Result<()>{
    *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: native dependency terms")?;
    match value{
        Value::Tag(CHUNK_REF_TAG,_)=>{let reference=ChunkRef::from_value(value)?;out.push((reference.digest,Some(reference)))?;},
        Value::Tag(_,inner)=>references(inner,out,remaining)?,
        Value::Array(values)=>for value in values{references(value,out,remaining)?;},
        Value::Map(fields)=>for(key,value)in fields{references(key,out,remaining)?;references(value,out,remaining)?;},
        _=>{},
    }
    Ok(())
}

pub(crate) fn dependencies(chunk:&Chunk,policy:Limits)->Result<Vec<Dependency>>{
    dependencies_metered(chunk,policy,&|_|Ok(()))
}
fn dependencies_metered(chunk:&Chunk,policy:Limits,charge:&dyn Fn(u64)->Result<()>)->Result<Vec<Dependency>>{
    if chunk.kind==ChunkKind::NATIVE{return Ok(Vec::new());}
    charge((chunk.bytes.len()as u64).checked_mul(32).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: closure dependency work")?)?;
    if chunk.kind==ChunkKind::MANIFEST{
        let signed=SignedManifest::from_bytes_metered(&chunk.bytes,policy.memory_bytes,charge)?;
        let held=signed.workspace_bytes(policy.memory_bytes,charge)?;
        let m=&signed.manifest;
        let upper=[3,m.semantic_roots.len(),m.owned_roots.len(),m.evidence_roots.len(),m.validation_receipts.len(),
            m.exports.len().checked_mul(2).ok_or("E_LIMIT: closure export roots")?,m.dependencies.len()].into_iter()
            .try_fold(0u64,|sum,n|sum.checked_add(n as u64).ok_or("E_LIMIT: closure manifest root count"))?;
        let frontier_bytes=upper.checked_mul(256+DEPENDENCY_BYTES).ok_or("E_LIMIT: manifest root projection extent")?;
        if held.checked_add(frontier_bytes).is_none_or(|peak|peak>policy.memory_bytes){
            return Err("E_LIMIT: live manifest and root projection".into());
        }
        charge(upper.checked_mul(256).ok_or("E_LIMIT: manifest dependency work")?)?;
        let mut roots=m.required_roots(policy.include_replay);
        if policy.include_optional{roots.extend(m.dependencies.iter().map(|d|d.manifest_chunk));}
        drop(signed);
        return Ok(roots.into_iter().map(|digest|(digest,None)).collect());
    }
    if chunk.kind==ChunkKind::MERKLE{return super::merkle::dependencies(&chunk.bytes,policy.memory_bytes);}
    if chunk.kind==ChunkKind::CLOSURE{
        let closure=Closure::from_bytes_bounded(&chunk.bytes,policy.memory_bytes)?;
        let held=closure.roots.iter().try_fold((closure.roots.capacity()as u64).checked_mul(std::mem::size_of::<Edge>()as u64)
            .and_then(|n|n.checked_add(closure.operation.capacity()as u64)).ok_or("E_LIMIT: retained closure edges")?,|sum,edge|
            sum.checked_add(edge.scope.capacity()as u64).ok_or("E_LIMIT: retained closure scopes"))?;
        let mut edges=FrontierEdges::new(policy.memory_bytes.checked_sub(held).ok_or("E_LIMIT: live closure descriptor")?);
        for edge in closure.roots.into_iter().filter(|edge|policy.includes(edge.class)){edges.push((edge.target.digest,Some(edge.target)))?;}
        return Ok(edges.values);
    }
    if [ChunkKind::OBJECT,ChunkKind::ASSERTION,ChunkKind::RELATION,ChunkKind::MECHANISM,ChunkKind::AUTHORITY].contains(&chunk.kind){
        let value=cbor::decode_bounded(&chunk.bytes,CborLimits::default(),usize::try_from(policy.memory_bytes/2)?)?;
        let held=cbor::value_bytes(&value,policy.memory_bytes)?;
        let mut edges=FrontierEdges::new(policy.memory_bytes.checked_sub(held).ok_or("E_LIMIT: retained dependency tree")?);
        references(&value,&mut edges,&mut 1_000_000)?;
        return Ok(edges.values);
    }
    Err(format!("E_UNSUPPORTED: closure semantics for chunk kind {}",chunk.kind.0).into())
}

#[derive(Clone, Debug)]
pub struct Materialization {
    pub roots: BTreeSet<Digest>,
    pub chunks: BTreeMap<Digest, ChunkRef>,
    pub total_bytes: u64,
}

/// Verify all and only reachable declared dependencies. Chunks are released
/// between visits; the plan retains hashes/extents, never entire model weights.
pub fn plan(store: &impl ChunkRead, roots: &BTreeSet<Digest>, limits: Limits, cancel: &AtomicBool) -> Result<Materialization> {
    plan_metered(store,roots,limits,cancel,&|_|Ok(()))
}
/// Dependency traversal includes canonical decoding and every historical
/// manifest signature. Byte reads and this work callback share the caller's
/// budget; a rejected signature reservation cannot be hidden by a cached root.
pub fn plan_metered(store:&impl ChunkRead,roots:&BTreeSet<Digest>,limits:Limits,cancel:&AtomicBool,
    charge:&dyn Fn(u64)->Result<()>)->Result<Materialization>{
    charge((roots.len()as u64).checked_mul(256).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: closure root work")?)?;
    let pending_item=std::mem::size_of::<(Digest,Option<ChunkRef>,usize)>()as u64;
    if (roots.len()as u64).checked_mul(256+pending_item).and_then(|n|n.checked_add(4096)).is_none_or(|n|n>limits.memory_bytes){return Err("E_LIMIT: closure roots memory".into());}
    let mut result = Materialization { roots: roots.clone(), chunks: BTreeMap::new(), total_bytes: 0 };
    let mut pending = roots.iter().rev().map(|d| (*d, None, 0usize)).collect::<Vec<_>>();
    while let Some((digest, expected, depth)) = pending.pop() {
        charge(256)?;
        if cancel.load(Ordering::Acquire) { return Err("E_CANCELLED: native materialization".into()); }
        if depth > limits.depth { return Err("E_LIMIT: native closure depth".into()); }
        if let Some(known) = result.chunks.get(&digest) {
            if expected.is_some_and(|r| r != *known) { return Err("E_INTEGRITY: conflicting chunk reference".into()); }
            continue;
        }
        if result.chunks.len() >= limits.chunks { return Err("E_LIMIT: native closure chunk count".into()); }
        let metadata=(result.chunks.len()as u64).checked_add(roots.len()as u64).and_then(|n|n.checked_mul(256)).and_then(|n|n.checked_add((pending.capacity()as u64).checked_mul(pending_item)?)).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: closure metadata extent")?;
        let remaining=limits.memory_bytes.checked_sub(metadata).ok_or("E_LIMIT: closure retained metadata memory")?;
        let chunk = store.get_bounded(digest,remaining,cancel)?;
        charge((chunk.bytes.len()as u64).checked_mul(2).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: closure hash work")?)?;
        let reference = ChunkRef::from_chunk(&chunk);
        if reference.digest != digest || expected.is_some_and(|r| r != reference) { return Err("E_INTEGRITY: closure member".into()); }
        result.total_bytes = result.total_bytes.checked_add(reference.raw_bytes).filter(|n| *n <= limits.bytes).ok_or("E_LIMIT: materialized closure bytes")?;
        let scratch=remaining.checked_sub(chunk.bytes.capacity()as u64).ok_or("E_LIMIT: closure decoded member memory")?;
        let children = dependencies_metered(&chunk, Limits{memory_bytes:scratch,..limits},charge)?;
        if pending.len().checked_add(children.len()).is_none_or(|n| n > limits.chunks.saturating_mul(8)) {
            return Err("E_LIMIT: closure frontier".into());
        }
        let needed=pending.len().checked_add(children.len()).ok_or("E_LIMIT: closure pending edge count")?;
        let old=pending.capacity();
        let pending_peak=if needed>old{old.checked_add(needed).ok_or("E_LIMIT: simultaneous closure frontier growth")?}else{old};
        let peak=(pending_peak as u64).checked_mul(pending_item)
            .and_then(|n|n.checked_add((children.capacity()as u64).checked_mul(DEPENDENCY_BYTES)?))
            .and_then(|n|n.checked_add(((result.chunks.len()+roots.len()+1)as u64).checked_mul(256)?))
            .and_then(|n|n.checked_add(chunk.bytes.capacity()as u64+4096));
        if peak.is_none_or(|n|n>limits.memory_bytes){return Err("E_LIMIT: closure dependency frontier memory".into());}
        if needed>old{
            pending.try_reserve_exact(children.len())?;
            if pending.capacity()>needed{return Err("E_LIMIT: closure frontier allocation capacity".into());}
        }
        result.chunks.insert(digest, reference);
        for (child, reference) in children.into_iter().rev() { pending.push((child, reference, depth + 1)); }
    }
    Ok(result)
}

/// Copy a checked closure through generic storage. The sink still stages its
/// bytes; only a separate authorized revision commit can promote them.
pub fn materialize(source: &impl ChunkRead, sink: &mut impl ChunkWrite, plan: &Materialization, cancel: &AtomicBool) -> Result<()> {
    for (digest, reference) in &plan.chunks {
        if cancel.load(Ordering::Acquire) { return Err("E_CANCELLED: materialization promotion revoked".into()); }
        let chunk = source.get(*digest)?; reference.verify(&chunk)?;
        if sink.put(chunk.kind, &chunk.bytes)? != *digest { return Err("E_INTEGRITY: materialization sink changed identity".into()); }
    }
    Ok(())
}

/// Epoch-pinned retention roots. Sweep eligibility also accounts for live
/// readers, active tasks, staged commits and explicit historical promises.
#[derive(Clone, Debug, Default)]
pub struct Retention {
    pub published: BTreeSet<Digest>,
    pub protected: BTreeSet<Digest>,
    pub readers: BTreeMap<u64, BTreeSet<Digest>>,
    pub tasks: BTreeMap<String, BTreeSet<Digest>>,
    pub staged: BTreeMap<String, BTreeSet<Digest>>,
    pub promises: BTreeMap<String, BTreeSet<Digest>>,
    pub epoch: u64,
}
impl Retention {
    pub fn roots(&self) -> BTreeSet<Digest> {
        self.published.iter().chain(self.protected.iter()).chain(self.readers.values().flatten())
            .chain(self.tasks.values().flatten()).chain(self.staged.values().flatten()).chain(self.promises.values().flatten()).copied().collect()
    }
    pub fn reclaimable(&self, store: &impl ChunkRead, inventory: &BTreeSet<Digest>, expected_epoch: u64, limits: Limits, cancel: &AtomicBool) -> Result<BTreeSet<Digest>> {
        if self.epoch != expected_epoch { return Err("E_CONFLICT: retention roots changed".into()); }
        let external=(inventory.len()as u64).checked_mul(256).ok_or("E_LIMIT: retained reclamation inventory")?;
        let workspace=limits.memory_bytes.checked_sub(external).ok_or("E_LIMIT: reclamation inventory and closure workspace")?;
        let mut roots=BTreeSet::new();
        let sources=self.published.iter().chain(self.protected.iter()).chain(self.readers.values().flatten())
            .chain(self.tasks.values().flatten()).chain(self.staged.values().flatten()).chain(self.promises.values().flatten());
        for root in sources{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: retention roots".into());}
            if roots.contains(root){continue;}
            if (roots.len()as u64+1).checked_mul(256).is_none_or(|n|n>workspace){return Err("E_LIMIT: retained root set".into());}
            roots.insert(*root);
        }
        let live=plan(store,&roots,Limits{include_replay:true,include_optional:true,memory_bytes:workspace,..limits},cancel)?;
        // The candidate output can coexist with both root sets and the live
        // verified closure. Admit it before growing another B-tree.
        let retained=[roots.len(),live.roots.len(),live.chunks.len()].into_iter()
            .try_fold(0u64,|sum,n|sum.checked_add((n as u64).checked_mul(256)?)).ok_or("E_LIMIT: retained reclamation plan")?;
        let free=workspace.checked_sub(retained).ok_or("E_LIMIT: reclamation plan workspace")?;
        let mut reclaimed=BTreeSet::new();
        for digest in inventory{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: retention result".into());}
            if live.chunks.contains_key(digest){continue;}
            if (reclaimed.len()as u64+1).checked_mul(256).is_none_or(|n|n>free){return Err("E_LIMIT: retained reclamation candidates".into());}
            reclaimed.insert(*digest);
        }
        Ok(reclaimed)
    }
}


#[cfg(test)]
mod future_closure_admission{
    use super::*;
    #[test]fn a_discovered_edge_cannot_allocate_overlapping_frontier_growth(){
        let mut edges=FrontierEdges::new(DEPENDENCY_BYTES*2);
        let digest=Digest([1;32]);
        assert!(edges.push((digest,None)).is_ok());
        assert!(edges.push((digest,None)).is_err());
        assert_eq!(edges.values.len(),1);
    }
    #[test]fn canonical_cbor_does_not_authorize_an_unsorted_typed_closure()->Result<()>{
        let edge=|byte|Edge{target:ChunkRef{digest:Digest([byte;32]),kind:ChunkKind::NATIVE,raw_bytes:1},
            class:DependencyClass::Operative,scope:"actual".into()};
        let raw=cbor::encode(&Value::map([(0,Value::text("asterion.closure/1")),(1,Value::text("operation")),
            (2,Value::Array(vec![edge(2).value()?,edge(1).value()?]))]),CborLimits::default())?;
        assert!(Closure::from_bytes_bounded(&raw,1<<20).is_err());
        let exact=Closure{operation:"operation".into(),roots:vec![edge(1),edge(2)]};
        assert_eq!(Closure::from_bytes_bounded(&exact.bytes()?,1<<20)?,exact);
        Ok(())
    }
}
