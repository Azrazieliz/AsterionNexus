//! Authority-scoped native operations shared by human and machine callers.
//! Domain content stays in the owning file. This module has no learned model,
//! ambient network access, or permission to silently advance a revision pin.
pub mod contracts;
pub mod conversation;
pub mod text;
pub mod leases;
pub mod transactions;
pub mod durable;
pub mod sandbox;
pub mod evolution;
pub mod tasks;

use crate::Result;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::{Arc,atomic::{AtomicBool,AtomicU64,Ordering}};
use unicode_normalization::UnicodeNormalization;

/// A deterministic JSON projection, used for request and receipt hashes only.
/// Native chunk identities use the neutral container's canonical CBOR codec.
pub fn canonical(value: &Value) -> Result<Vec<u8>> {
    let mut output=Vec::new();write_canonical(value,&mut output)?;Ok(output)
}
/// Same canonical bytes as the normalized JSON projection, streamed without a
/// second complete tree. Only normalized object keys and one string are live.
pub fn write_canonical(value:&Value,writer:&mut impl std::io::Write)->Result<()>{
    fn write(value:&Value,writer:&mut impl std::io::Write,depth:usize)->Result<()>{
        if depth>128{return Err("E_LIMIT: canonical request depth".into());}
        match value{
            Value::Array(values)=>{writer.write_all(b"[")?;for(index,value)in values.iter().enumerate(){if index!=0{writer.write_all(b",")?;}write(value,writer,depth+1)?;}writer.write_all(b"]")?;},
            Value::Object(values)=>{
                let mut keys=BTreeMap::new();for(key,value)in values{
                    let key=if key.is_ascii(){std::borrow::Cow::Borrowed(key.as_str())}else{std::borrow::Cow::Owned(key.nfc().collect::<String>())};
                    if keys.insert(key,value).is_some(){return Err("E_ENCODING: duplicate normalized key".into());}
                }
                writer.write_all(b"{")?;for(index,(key,value))in keys.into_iter().enumerate(){if index!=0{writer.write_all(b",")?;}
                    serde_json::to_writer(&mut *writer,key.as_ref())?;writer.write_all(b":")?;write(value,writer,depth+1)?;
                }writer.write_all(b"}")?;
            },
            Value::String(value)=>{if value.is_ascii(){serde_json::to_writer(&mut *writer,value)?;}else{serde_json::to_writer(&mut *writer,&value.nfc().collect::<String>())?;}},
            Value::Number(number)if number.is_f64()=>{let value=number.as_f64().filter(|value|value.is_finite()).ok_or("E_ENCODING: nonfinite number")?;
                serde_json::to_writer(&mut *writer,&if value==0.0{0.0}else{value})?;},
            value=>serde_json::to_writer(&mut *writer,value)?,
        }Ok(())
    }write(value,writer,0)
}
/// Bound only the peak temporary canonical writer state. The caller separately
/// accounts for the resident input document. Arrays are streamed: their
/// total extent is work, not an additional resident JSON projection.
pub(crate) fn canonical_scratch(value:&Value,charge:&mut impl FnMut(u64)->Result<()>)->Result<u64>{
    canonical_scratch_at_depth(value,0,charge)
}
pub(crate) fn canonical_scratch_at_depth(value:&Value,depth:u32,charge:&mut impl FnMut(u64)->Result<()>)->Result<u64>{
    fn walk(value:&Value,depth:u32,charge:&mut impl FnMut(u64)->Result<()>)->Result<u64>{
        if depth>128{return Err("E_LIMIT: canonical request depth".into());}
        const FRAME:u64=1024;
        let text_scratch=|s:&str|->Result<u64>{
            if s.is_ascii(){Ok(0)}else{(s.len()as u64).checked_mul(16).and_then(|n|n.checked_add(1024)).ok_or_else(||"E_LIMIT: canonical Unicode scratch".into())}
        };
        charge(1)?;
        match value{
            Value::Array(values)=>{
                let mut peak=0;for child in values{peak=peak.max(walk(child,depth+1,charge)?);}
                FRAME.checked_add(peak).ok_or_else(||"E_LIMIT: canonical array scratch".into())
            }
            Value::Object(values)=>{
                let mut own=FRAME;
                for key in values.keys(){
                    charge(key.len()as u64+1)?;
                    let text=text_scratch(key)?;
                    own=own.checked_add(256).and_then(|n|n.checked_add(text)).ok_or("E_LIMIT: canonical object key scratch")?;
                }
                let mut peak=0;for child in values.values(){peak=peak.max(walk(child,depth+1,charge)?);}
                own.checked_add(peak).ok_or_else(||"E_LIMIT: canonical object scratch".into())
            }
            Value::String(s)=>{charge(s.len()as u64+1)?;FRAME.checked_add(text_scratch(s)?).ok_or_else(||"E_LIMIT: canonical string scratch".into())}
            _=>Ok(FRAME),
        }
    }
    walk(value,depth,charge)
}
pub fn digest(domain: &str, value: &Value) -> Result<String> {
    digest_metered(domain,value,&mut |_|Ok(()))
}
pub(crate) fn digest_metered(domain:&str,value:&Value,charge:&mut impl FnMut(u64)->Result<()>)->Result<String>{
    let bytes=canonical_count_metered(value,charge)?;
    digest_write_metered(domain,value,bytes,std::io::sink(),charge)
}
pub(crate) fn canonical_write_metered<W:std::io::Write,F:FnMut(u64)->Result<()>>(value:&Value,writer:W,charge:&mut F)->Result<()>{
    struct Meter<'a,W,F>{inner:W,charge:&'a mut F,pending:u64}
    impl<W:std::io::Write,F:FnMut(u64)->Result<()>> std::io::Write for Meter<'_,W,F>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            // Check before handing another bounded block to the hash. An
            // unusually long string must not delay cancellation for its length.
            let mut left=bytes;
            while !left.is_empty(){
                let n=left.len().min(8192-self.pending as usize);
                self.pending+=n as u64;
                if self.pending==8192{(self.charge)(self.pending).map_err(|error|std::io::Error::other(error.to_string()))?;self.pending=0;}
                self.inner.write_all(&left[..n])?;
                left=&left[n..];
            }
            Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{self.inner.flush()}
    }
    let mut writer=Meter{inner:writer,charge,pending:0};
    write_canonical(value,&mut writer)?;
    (writer.charge)(writer.pending)?;Ok(())
}
pub(crate) fn canonical_count_metered(value:&Value,charge:&mut impl FnMut(u64)->Result<()>)->Result<u64>{
    #[derive(Default)]
    struct Count(u64);
    impl std::io::Write for Count{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            self.0=self.0.checked_add(bytes.len()as u64).ok_or_else(||std::io::Error::other("E_LIMIT: canonical byte extent"))?;Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut count=Count::default();
    canonical_write_metered(value,&mut count,charge)?;Ok(count.0)
}
pub(crate) fn request_digest_prefix(domain:&str,extent:u64)->Sha256{
    let mut hash=Sha256::new();
    hash.update(b"ASTERION/request/v1\0");
    hash.update((domain.len() as u64).to_le_bytes());
    hash.update(domain.as_bytes());
    hash.update(extent.to_le_bytes());
    hash
}
/// Hash and transfer the same exact canonical bytes in one pass. Callers
/// writing persistent output must stage it privately until this returns.
pub(crate) fn digest_write_metered<W:std::io::Write>(domain:&str,value:&Value,extent:u64,output:W,
    charge:&mut impl FnMut(u64)->Result<()>)->Result<String>{
    struct HashWrite<W>{hash:Sha256,output:W,left:u64}
    impl<W:std::io::Write> std::io::Write for HashWrite<W>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            let left=self.left.checked_sub(bytes.len()as u64).ok_or_else(||std::io::Error::other("E_LIMIT: admitted canonical extent"))?;
            self.output.write_all(bytes)?;self.hash.update(bytes);self.left=left;Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{self.output.flush()}
    }
    let mut writer=HashWrite{hash:request_digest_prefix(domain,extent),output,left:extent};
    canonical_write_metered(value,&mut writer,charge)?;
    if writer.left!=0{return Err("E_INTEGRITY: canonical output did not match its admitted extent".into());}
    Ok(format!("{:x}", writer.hash.finalize()))
}
pub fn field<'a>(v: &'a Value, key: &str) -> Result<&'a str> {
    v[key].as_str().ok_or_else(|| format!("E_TYPE: expected {key}").into())
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Epistemic {
    Accepted, Observed, Inferred, Alternatives, Conflict, MissingEvidence,
    UnavailableSource, Unsupported, Inapplicable, NotVisible, Occluded,
    DeferredReview, Unknown,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Limits {
    pub work: u64, pub read_bytes: u64, pub output_bytes: u64,
    pub memory_bytes: u64, pub depth: u32, pub branches: u64,
}
impl Default for Limits {
    fn default() -> Self {
        Self { work: 1_000_000, read_bytes: 64 << 20, output_bytes: 16 << 20,
               memory_bytes: 256 << 20, depth: 128, branches: 100_000 }
    }
}
impl Limits {
    /// Signed host construction must admit metered signature operations.
    /// Keep a bounded, operation-specific default; explicit and parent grants
    /// remain authoritative, and all other resource limits are unchanged.
    pub(crate) fn signed_construction()->Self{
        Self{work:100_000_000,..Self::default()}
    }
    /// Child operations can only narrow every independent resource dimension.
    pub fn intersection(&self,other:&Self)->Self{
        Self{work:self.work.min(other.work),read_bytes:self.read_bytes.min(other.read_bytes),
            output_bytes:self.output_bytes.min(other.output_bytes),memory_bytes:self.memory_bytes.min(other.memory_bytes),
            depth:self.depth.min(other.depth),branches:self.branches.min(other.branches)}
    }
}
pub struct Budget<'a> {
    pub limits: Limits, pub work: u64, pub read_bytes: u64,
    pub output_bytes: u64, pub branches: u64, cancel: &'a AtomicBool,
    parent_cancel:Option<&'a AtomicBool>,reads:Option<Arc<ReadMeter>>,
}
/// One verified-byte grant shared by every nested call of a task. Metadata,
/// parameter chunks and native ranges charge it before their actual read.
pub struct ReadMeter{maximum:u64,used:AtomicU64,parent:Option<Arc<ReadMeter>>}
impl ReadMeter{
    pub fn new(maximum:u64)->Self{Self{maximum,used:AtomicU64::new(0),parent:None}}
    fn nested(maximum:u64,parent:Option<Arc<Self>>)->Self{Self{maximum,used:AtomicU64::new(0),parent}}
    pub fn used(&self)->u64{self.used.load(Ordering::Acquire)}
    /// Advisory admission for optional exact computational reuse. Actual
    /// I/O still reserves through the complete nested read grant.
    pub(crate) fn remaining(&self)->u64{
        let own=self.maximum.saturating_sub(self.used());
        self.parent.as_ref().map_or(own,|p|own.min(p.remaining()))
    }
    pub fn reserve(&self,bytes:u64)->Result<()>{
        self.used.fetch_update(Ordering::AcqRel,Ordering::Acquire,|used|used.checked_add(bytes).filter(|next|*next<=self.maximum))
            .map_err(|_|"E_RESOURCE_EXHAUSTED: aggregate nested native read grant")?;
        if let Some(parent)=&self.parent{
            if let Err(denied)=parent.reserve(bytes){
                // No I/O was authorized on this rejection. Only unwind this
                // child's just-attempted authorization, not prior charges.
                self.used.fetch_sub(bytes,Ordering::AcqRel);return Err(denied);
            }
        }
        Ok(())
    }
}
impl<'a> Budget<'a> {
    pub fn cancellation(&self) -> &'a AtomicBool { self.cancel }
    pub fn new(limits: Limits, cancel: &'a AtomicBool) -> Self {
        Self { limits, work: 0, read_bytes: 0, output_bytes: 0, branches: 0, cancel,parent_cancel:None,reads:None }
    }
    pub fn with_reads(limits:Limits,cancel:&'a AtomicBool,reads:Arc<ReadMeter>)->Self{let mut budget=Self::new(limits,cancel);budget.reads=Some(reads);budget}
    /// Lend only the free portion of the ambient memory ceiling to one
    /// phase. Restore the ceiling on success or error without refunding work,
    /// reads, output or shared-meter reservations already consumed.
    pub(crate) fn with_memory_cap<T>(&mut self,maximum:u64,work:impl FnOnce(&mut Self)->Result<T>)->Result<T>{
        self.check()?;
        let previous=self.limits.memory_bytes;
        self.limits.memory_bytes=previous.min(maximum);
        let result=work(self);
        self.limits.memory_bytes=previous;
        result
    }
    /// Stage promotion uses its watchdog signal directly while retaining the
    /// host cancellation check and the original work/read/output ledger.
    pub(crate) fn with_task_cancellation<'stage,T>(&mut self,watchdog:&'stage AtomicBool,work:impl FnOnce(&mut Budget<'stage>)->Result<T>)->Result<T>
        where 'a:'stage
    {
        self.check()?;
        if self.parent_cancel.is_some(){return Err("E_INTEGRITY: task promotion cancellation scope is already bound".into());}
        let mut stage=Budget{limits:self.limits.clone(),work:self.work,read_bytes:self.read_bytes,output_bytes:self.output_bytes,
            branches:self.branches,cancel:watchdog,parent_cancel:Some(self.cancel),reads:self.reads.clone()};
        stage.check()?;
        let result=work(&mut stage);
        self.work=stage.work;self.read_bytes=stage.read_bytes;self.output_bytes=stage.output_bytes;self.branches=stage.branches;
        result
    }
    pub fn read_meter(&self)->Option<Arc<ReadMeter>>{self.reads.clone()}
    pub(crate) fn nested_read_meter(&self,maximum:u64)->Arc<ReadMeter>{
        Arc::new(ReadMeter::nested(maximum,self.reads.clone()))
    }
    /// Actual parameter loaders precharge the shared meter before I/O while
    /// borrowing the numerical engine. This records their local receipt once.
    pub fn observed_precharged_reads(&mut self,bytes:u64)->Result<()>{
        self.check()?;self.read_bytes=self.read_bytes.checked_add(bytes).filter(|read|*read<=self.limits.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: observed native read bytes")?;Ok(())
    }
    pub fn check(&self) -> Result<()> {
        if self.cancel.load(Ordering::Acquire)||self.parent_cancel.is_some_and(|cancel|cancel.load(Ordering::Acquire)){
            Err("E_CANCELLED: output promotion revoked".into())
        }else{Ok(())}
    }
    pub fn charge(&mut self, work: u64, read: u64) -> Result<()> {
        self.check()?;
        self.record_observed(work,read,false)
    }
    /// Reconcile completed or interrupted child work rather than admitting
    /// new work. Revocation can stop the next admission but cannot refund
    /// work or bytes the child already consumed. A child sharing this read
    /// meter must not reserve its observed bytes a second time.
    pub(crate) fn record_observed(&mut self,work:u64,read:u64,shared_read_meter:bool)->Result<()> {
        let next_work=self.work.checked_add(work).ok_or("E_LIMIT: work overflow")?;
        let next_read=self.read_bytes.checked_add(read).ok_or("E_LIMIT: read overflow")?;
        if next_work>self.limits.work||next_read>self.limits.read_bytes {
            return Err(format!("E_RESOURCE_EXHAUSTED: native query budget (work: used {}, requested {}, limit {}; read bytes: used {}, requested {}, limit {})",
                self.work,work,self.limits.work,self.read_bytes,read,self.limits.read_bytes).into());
        }
        if !shared_read_meter{
            if let Some(reads)=&self.reads{reads.reserve(read)?;}
        }
        self.work=next_work;self.read_bytes=next_read;
        Ok(())
    }
    pub fn output(&mut self, value: &Value) -> Result<()> {
        self.check()?;
        let (_,extent)=crate::native_program::canonical_extent(value,self.limits.memory_bytes,0)?;
        let next=self.output_bytes.checked_add(extent).ok_or("E_LIMIT: output overflow")?;
        if next>self.limits.output_bytes{return Err("E_RESOURCE_EXHAUSTED: output bytes".into());}
        self.charge(extent.div_ceil(64),0)?;
        self.output_bytes=next;
        Ok(())
    }
    pub fn branch(&mut self) -> Result<()> {
        let next=self.branches.checked_add(1).ok_or("E_LIMIT: branch overflow")?;
        if next>self.limits.branches{return Err("E_RESOURCE_EXHAUSTED: branches".into());}
        self.charge(1, 0)?;
        self.branches=next;
        Ok(())
    }
    pub fn receipt(&self) -> Value {
        json!({"work":self.work,"readBytes":self.read_bytes,"outputBytes":self.output_bytes,"branches":self.branches})
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct NativeHandle {
    pub namespace: String, pub revision: String, pub object: String,
    pub native_type: String, pub lease: String, pub lease_epoch: u64,
    pub generation: u64, pub selector: String,
}

/// Immutable record source. The package implementation performs indexed and
/// range-bounded reads; query semantics never require loading media or weights.
pub trait Snapshot {
    fn namespace(&self) -> &str;
    fn revision(&self) -> &str;
    fn record(&self, kind: &str, id: &str, budget: &mut Budget<'_>) -> Result<Option<Value>>;
    fn scan(&self, kind: &str, after: Option<&str>, limit: usize, budget: &mut Budget<'_>) -> Result<Vec<(String, Value)>>;
    fn related(&self, id: &str, role: Option<&str>, budget: &mut Budget<'_>) -> Result<Vec<Value>>;
}

/// A bounded materialized projection used by domain operations after selectors
/// have been applied. It is not the package storage model or a corpus index.
pub struct Projection {
    namespace: String, revision: String,
    records: BTreeMap<String, BTreeMap<String, Value>>,
    incident: BTreeMap<String, Vec<Value>>,
}
impl Projection {
    pub fn new(value: &Value) -> Result<Self> {
        let mut records = BTreeMap::new();
        let mut incident: BTreeMap<String, Vec<Value>> = BTreeMap::new();
        for kind in ["objects", "assertions", "relations", "mechanisms"] {
            let mut table = BTreeMap::new();
            match value.get(kind) {
                Some(Value::Object(m)) => table.extend(m.iter().map(|(k,v)|(k.clone(),v.clone()))),
                Some(Value::Array(a)) => for record in a {
                    let id = field(record, "id")?.to_owned();
                    if table.insert(id, record.clone()).is_some() { return Err("E_ID: duplicate record".into()); }
                },
                None | Some(Value::Null) => {},
                _ => return Err("E_TYPE: semantic table".into()),
            }
            if kind == "relations" {
                for r in table.values() {
                    let mut ids = BTreeSet::new();
                    if let Some(ports) = r["ports"].as_object() {
                        for id in ports.values().filter_map(Value::as_str) { ids.insert(id.to_owned()); }
                    }
                    for k in ["source", "target", "subject", "object"] {
                        if let Some(id) = r[k].as_str() { ids.insert(id.to_owned()); }
                    }
                    for id in ids { incident.entry(id).or_default().push(r.clone()); }
                }
            }
            records.insert(kind.to_owned(), table);
        }
        Ok(Self { namespace: field(value,"namespace")?.into(), revision: field(value,"revision")?.into(), records, incident })
    }
}
impl Snapshot for Projection {
    fn namespace(&self) -> &str { &self.namespace }
    fn revision(&self) -> &str { &self.revision }
    fn record(&self, kind: &str, id: &str, b: &mut Budget<'_>) -> Result<Option<Value>> {
        b.charge(1,0)?;
        let v = self.records.get(kind).ok_or("E_TYPE: semantic kind")?.get(id).cloned();
        if let Some(v) = &v { b.charge(0,canonical(v)?.len() as u64)?; }
        Ok(v)
    }
    fn scan(&self, kind:&str, after:Option<&str>, limit:usize, b:&mut Budget<'_>) -> Result<Vec<(String,Value)>> {
        let table = self.records.get(kind).ok_or("E_TYPE: semantic kind")?;
        let mut result = Vec::new();
        for (k,v) in table.range(after.unwrap_or("").to_owned()..) {
            if after == Some(k.as_str()) { continue; }
            if result.len() >= limit { break; }
            b.charge(1,canonical(v)?.len() as u64)?;
            result.push((k.clone(),v.clone()));
        }
        Ok(result)
    }
    fn related(&self,id:&str,role:Option<&str>,b:&mut Budget<'_>) -> Result<Vec<Value>> {
        let mut out=Vec::new();
        for r in self.incident.get(id).into_iter().flatten() {
            b.charge(1,canonical(r)?.len() as u64)?;
            if role.is_none_or(|x|r["role"]==x || r["type"]==x) { out.push(r.clone()); }
        }
        Ok(out)
    }
}

pub fn query(source:&dyn Snapshot, request:&Value, lease:&leases::Lease,
             now:u64, budget:&mut Budget<'_>) -> Result<Value> {
    lease.check(source.namespace(),source.revision(),"query",now)?;
    if request.get("revision").is_some_and(|x|x!=source.revision()) { return Err("E_STALE: query revision".into()); }
    let kind=request["kind"].as_str().unwrap_or("objects");
    if !matches!(kind,"objects"|"assertions"|"relations"|"mechanisms") { return Err("E_TYPE: four-kind query".into()); }
    let limit=request["limit"].as_u64().unwrap_or(128);
    // Reserve one indexed look-ahead entry to distinguish a complete page
    // from a page that merely filled its limit.
    if limit==0 || limit>=100_000 { return Err("E_LIMIT: query page".into()); }
    let mut records=Vec::new(); let mut next=Value::Null;
    match request["operation"].as_str().unwrap_or("get") {
        "get" => {
            let id=field(request,"id")?;
            let pointer=request["pointer"].as_str().unwrap_or("");
            lease.select(id,pointer)?;
            if let Some(value)=source.record(kind,id,budget)? {
                if pointer.is_empty(){records.push(value);}
                else{records.push(json!({"id":id,"pointer":pointer,"value":value.pointer(pointer),"present":value.pointer(pointer).is_some()}));}
            }
        }
        "scan" => {
            let after=if let Some(cursor)=request.get("cursor").filter(|x|!x.is_null()) {
                if cursor["revision"]!=source.revision() || cursor["kind"]!=kind ||
                   cursor["query"]!=digest("query-plan", &json!({"filter":request["filter"],"lease":lease.id,"kind":kind}))? {
                    return Err("E_STALE: query cursor".into());
                }
                Some(field(cursor,"after")?)
            } else { None };
            let page=source.scan(kind,after,limit as usize+1,budget)?;
            let truncated=page.len()>limit as usize;
            let mut last=None;
            for (id,value) in page.into_iter().take(limit as usize) {
                last=Some(id.clone());
                if lease.select(&id,"").is_err() { continue; }
                if let Some(filter)=request.get("filter").filter(|v|!v.is_null()) {
                    if contracts::predicate(filter,&value,budget)? != contracts::Truth::True { continue; }
                }
                records.push(value);
            }
            if truncated { next=json!({"revision":source.revision(),"kind":kind,"after":last,
                "query":digest("query-plan",&json!({"filter":request["filter"],"lease":lease.id,"kind":kind}))?}); }
        }
        "traverse" => {
            let root=field(request,"id")?;lease.select(root,"")?;
            let max_depth=request["depth"].as_u64().unwrap_or(1).min(u64::from(budget.limits.depth));
            let mut frontier=VecDeque::from([(root.to_owned(),0u64)]);
            let mut seen=BTreeSet::from([root.to_owned()]);
            let mut relations=BTreeSet::new();
            while let Some((id,depth))=frontier.pop_front() {
                if depth>=max_depth { continue; }
                for relation in source.related(&id,request["role"].as_str(),budget)? {
                    let rid=field(&relation,"id")?.to_owned();
                    if relations.contains(&rid)||lease.select(&rid,"").is_err() { continue; }
                    let ports=relation["ports"].as_object().ok_or("E_TYPE: relation named ports")?;
                    // Both the complete relation record and each endpoint
                    // must be within the same active selector footprint.
                    if ports.values().any(|p|p.as_str().is_none_or(|id|id.is_empty()||lease.select(id,"").is_err())) { continue; }
                    for p in ports.values().filter_map(Value::as_str) {
                        if seen.insert(p.to_owned()) { frontier.push_back((p.to_owned(),depth+1)); }
                    }
                    relations.insert(rid); records.push(relation);
                    if records.len()>=limit as usize {
                        let out=json!({"records":records,"complete":false,"reason":"traversal_limit",
                            "revision":source.revision(),"frontier":frontier,"visited":seen,"budget":budget.receipt()});
                        budget.output(&out)?;return Ok(out);
                    }
                }
            }
        }
        _=>return Err("E_UNSUPPORTED: native query operation".into()),
    }
    let out=json!({"records":records,"complete":next.is_null(),"next":next,
        "revision":source.revision(),"namespace":source.namespace(),"budget":budget.receipt()});
    budget.output(&out)?;Ok(out)
}

/// The original semantic dependency graph remains authoritative when caches
/// disappear. A reverse slice also drives cross-representation reconciliation.
pub fn reverse_impact(changed:&BTreeSet<String>, dependencies:&BTreeMap<String,BTreeSet<String>>,
                      budget:&mut Budget<'_>) -> Result<BTreeSet<String>> {
    let mut reverse:BTreeMap<&str,Vec<&str>>=BTreeMap::new();
    for (consumer,inputs) in dependencies {
        for input in inputs { budget.charge(1,0)?;reverse.entry(input).or_default().push(consumer); }
    }
    let mut result=changed.clone();let mut queue:VecDeque<_>=changed.iter().cloned().collect();
    while let Some(input)=queue.pop_front() {
        for consumer in reverse.get(input.as_str()).into_iter().flatten() {
            budget.charge(1,0)?;
            if result.insert((*consumer).to_owned()) { queue.push_back((*consumer).to_owned()); }
        }
    }
    Ok(result)
}

#[cfg(test)]
mod scoped_memory_fixtures{
    use super::*;
    #[test]fn failed_nested_scope_restores_memory_but_never_refunds_work_or_reads(){
        let cancel=AtomicBool::new(false);
        let limits=Limits::default();let maximum=limits.memory_bytes;
        let meter=Arc::new(ReadMeter::new(limits.read_bytes));
        let mut budget=Budget::with_reads(limits,&cancel,meter.clone());
        let response:Result<()>=budget.with_memory_cap(maximum/2,|outer|{
            assert_eq!(outer.limits.memory_bytes,maximum/2);
            let failure:Result<()>=outer.with_memory_cap(maximum/4,|inner|{
                assert_eq!(inner.limits.memory_bytes,maximum/4);
                inner.charge(7,11)?;
                Err("injected first phase failure".into())
            });
            assert!(failure.is_err());
            assert_eq!(outer.limits.memory_bytes,maximum/2);
            assert_eq!(outer.work,7);assert_eq!(outer.read_bytes,11);
            Err("injected outer abort".into())
        });
        assert!(response.is_err());assert_eq!(budget.limits.memory_bytes,maximum);
        assert_eq!(budget.work,7);assert_eq!(budget.read_bytes,11);assert_eq!(meter.used(),11);
    }
    #[test]
    fn cancelled_nested_settlement_retains_exact_precharged_reads_once(){
        let cancel=AtomicBool::new(false);let limits=Limits::default();
        let meter=Arc::new(ReadMeter::new(limits.read_bytes));
        let mut budget=Budget::with_reads(limits,&cancel,meter.clone());
        budget.charge(7,11).unwrap();
        meter.reserve(19).unwrap();
        cancel.store(true,Ordering::Release);
        budget.record_observed(13,19,true).unwrap();
        assert_eq!(budget.work,20);assert_eq!(budget.read_bytes,30);assert_eq!(meter.used(),30);
        assert!(budget.charge(1,1).is_err());
    }

}
