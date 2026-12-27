//! Checkpoint 19 append container: 32-byte header, 56-byte record prefix,
//! 112-byte commit trailer. Readers never invoke file code during inspection.
//! A durable footer publishes staged immutable records. A torn append leaves
//! the last complete authorized commit available through bounded recovery.
use super::{closure::{self, ChunkRef}, identity::{Digest, Genesis, SignedManifest}, Chunk, ChunkKind, ChunkRead, ChunkWrite};
use crate::Result;
use sha2::{Digest as HashDigest,Sha256};
use std::{cell::{Cell,RefCell},collections::{BTreeMap, BTreeSet}, fs::{File, OpenOptions}, io::{Cursor, Read, Seek, SeekFrom, Write}, path::{Path,PathBuf},
    sync::{Arc,Mutex, atomic::{AtomicBool, Ordering}}};
#[path="container_storage.rs"]mod storage;
use storage::Backing;
#[cfg(test)]
#[path="container_private_tests.rs"]mod private_append_tests;
#[cfg(test)]
#[path="container_opening_tests.rs"]mod opening_accounting_tests;

pub const HEADER_BYTES: u64 = 32;
pub const RECORD_BYTES: u64 = 56;
pub const TRAILER_BYTES: u64 = 112;
pub const MAGIC: &[u8; 8] = b"ASTERION";
pub const TRAILER_MAGIC: &[u8; 8] = b"ASTRCMT1";

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Codec { Raw, Zstd(i32), AdaptiveZstd(i32) }
impl Codec { fn code(self) -> u16 { match self { Self::Raw => 0, Self::Zstd(_)|Self::AdaptiveZstd(_) => 1 } } }

#[derive(Clone, Copy, Debug)]
pub struct ReadLimits {
    pub raw_record_bytes: u64,
    pub stored_record_bytes: u64,
    pub live_decode_bytes: u64,
    pub directory_bytes: u64,
    pub directory_entries: usize,
    pub recovery_scan_bytes: u64,
    pub recovery_candidates: usize,
    pub zstd_window_log: u32,
    pub closure_bytes: u64,
}
impl Default for ReadLimits {
    fn default() -> Self {
        Self { raw_record_bytes: 64 << 20, stored_record_bytes: 64 << 20, live_decode_bytes: 192 << 20,
            directory_bytes: 64 << 20, directory_entries: 1_000_000, recovery_scan_bytes: 8 << 20,
            recovery_candidates: 256, zstd_window_log: 25, closure_bytes: 64u64 << 30 }
    }
}
impl ReadLimits {
    fn validate(self) -> Result<()> {
        if self.raw_record_bytes == 0 || self.stored_record_bytes == 0 || self.directory_bytes == 0 ||
            self.directory_entries == 0 || self.recovery_candidates == 0 || !(10..=30).contains(&self.zstd_window_log) {
            return Err("E_LIMIT: invalid container read grant".into());
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Location { pub offset: u64, pub length: u64, pub kind: ChunkKind, pub raw_bytes: u64 }

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Commit {
    pub trailer_offset: u64,
    pub locator_offset: u64,
    pub locator_length: u64,
    pub locator_digest: Digest,
    pub manifest_digest: Digest,
    pub previous_trailer: Option<u64>,
    pub committed_end: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AuthorityState { VerifiedOriginOnly, Authorized }

#[derive(Clone, Debug)]
pub struct Recovery {
    pub physical_bytes: u64,
    pub ignored_tail_bytes: u64,
    pub rejected_footer_candidates: usize,
    pub scan_bytes: u64,
    /// Actual physical metadata reads, including rejected footer candidates and
    /// historical locator traversal; media/model payloads are not scanned.
    pub metadata_read_bytes:u64,
    /// Submitted physical metadata bytes reserved before I/O. Short and
    /// failed reads keep their debit; successful opens may report fewer
    /// returned bytes than they reserved.
    pub metadata_reserved_bytes:u64,
    /// True when a requested logical revision was recovered from a retained
    /// signed manifest rather than a physical footer for that revision.
    pub retained_logical_revision:bool,
}

pub struct Reader {
    file: Mutex<Backing>,
    restart_path: Option<PathBuf>,
    limits: ReadLimits,
    directory: BTreeMap<Digest, Location>,
    manifest: SignedManifest,
    revision: Digest,
    commit: Commit,
    authority: AuthorityState,
    recovery: Recovery,
    preserved_locked:bool,
    preserved_sha256: Option<Digest>,
    admitted_indexes:Mutex<BTreeMap<String,super::merkle::Verification>>,
}

fn semantic_key(namespace:super::identity::NamespaceId,key:&[u8])->Result<()>{
    if key.len()!=32{return Err("E_INTEGRITY: semantic index key extent".into());}
    let id=super::identity::SemanticId{namespace:super::identity::NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};
    id.validate()?;
    if id.namespace!=namespace{return Err("E_SCOPE: semantic index contains foreign-owned records".into());}
    Ok(())
}

/// A caller-owned read grant meters each hash-verified chunk before its bytes
/// are allocated. The returned number is the maximum live decode scratch for
/// that read; metadata never confers a larger ambient resource capability.
pub struct CheckedRead<'a,F>{reader:&'a Reader,charge:RefCell<F>,cancel:&'a AtomicBool}
impl<F:FnMut(ChunkRef)->Result<u64>> ChunkRead for CheckedRead<'_,F>{
    fn get(&self,digest:Digest)->Result<Chunk>{
        self.get_bounded(digest,u64::MAX,self.cancel)
    }
    fn get_bounded(&self,digest:Digest,maximum:u64,cancel:&AtomicBool)->Result<Chunk>{
        if self.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: scoped native read".into());}
        let reference=self.reader.reference(digest)?;
        if reference.kind==ChunkKind::MERKLE&&reference.raw_bytes>16<<10{return Err("E_MERKLE: encoded node exceeds native bounds".into());}
        let memory=(self.charge.borrow_mut())(reference)?;
        self.reader.get_bounded(digest,memory.min(maximum),cancel)
    }
}

/// Selected-record reads under the same explicit work/read grant used by
/// physical opening. The caller has already reserved the live Reader and
/// other retained state. Each consumer further shrinks decode scratch via
/// ChunkRead::get_bounded; physical I/O and codec/hash work share one debit.
pub struct MeteredRead<'a>{
    reader:&'a Reader,memory:u64,cancel:&'a AtomicBool,charge:&'a OpeningDebit<'a>,
}
impl ChunkRead for MeteredRead<'_>{
    fn get(&self,digest:Digest)->Result<Chunk>{self.get_bounded(digest,self.memory,self.cancel)}
    fn get_bounded(&self,digest:Digest,maximum:u64,cancel:&AtomicBool)->Result<Chunk>{
        if self.cancel.load(Ordering::Acquire)||cancel.load(Ordering::Acquire){return Err("E_CANCELLED: scoped native record read".into());}
        let charge=|work,bytes|{
            if self.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: scoped native record read".into());}
            (self.charge)(work,bytes)
        };
        let chunk=self.reader.get_metered(digest,self.memory.min(maximum),cancel,&charge)?;
        if self.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: scoped native record read".into());}
        Ok(chunk)
    }
}

struct CheckedWriterRead<'a,F>{
    writer:&'a Writer,charge:RefCell<F>,cancel:&'a AtomicBool,work:&'a dyn Fn(u64)->Result<()>,memory:u64,
}
impl<F:FnMut(ChunkRef,u64)->Result<u64>> ChunkRead for CheckedWriterRead<'_,F>{
    fn get(&self,digest:Digest)->Result<Chunk>{self.get_bounded(digest,u64::MAX,self.cancel)}
    fn get_bounded(&self,digest:Digest,maximum:u64,cancel:&AtomicBool)->Result<Chunk>{
        if self.cancel.load(Ordering::Acquire)||cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native publication read".into());}
        let reference=self.writer.reference(digest)?;
        let memory=(self.charge.borrow_mut())(reference,self.writer.read_reservation(digest)?)?;
        self.writer.get_bounded_metered(digest,memory.min(maximum).min(self.memory),cancel,self.work)
    }
}

fn crc32c(bytes: &[u8]) -> u32 {
    let mut crc = !0u32;
    for byte in bytes {
        crc ^= u32::from(*byte);
        for _ in 0..8 { crc = (crc >> 1) ^ (0x82f6_3b78u32 & (0u32.wrapping_sub(crc & 1))); }
    }
    !crc
}
pub type OpeningDebit<'a>=dyn Fn(u64,u64)->Result<()>+'a;
struct MeteredPhysicalRead<'a>{file:&'a mut Backing,read:u64,reserved:u64,maximum:u64,cancel:&'a AtomicBool,charge:&'a OpeningDebit<'a>}
impl Read for MeteredPhysicalRead<'_>{fn read(&mut self,bytes:&mut[u8])->std::io::Result<usize>{
    if self.cancel.load(Ordering::Acquire){return Err(std::io::Error::other("E_CANCELLED: native physical read"));}
    if bytes.is_empty(){return Ok(0);}
    let remaining=self.maximum.saturating_sub(self.reserved);if remaining==0{return Err(std::io::Error::other("E_RESOURCE_EXHAUSTED: native physical read grant"));}
    let n=bytes.len().min(64<<10).min(usize::try_from(remaining).unwrap_or(usize::MAX));
    // Reserve the submitted physical read before I/O, including shared task
    // read meters. A short/failed read conservatively retains its reservation;
    // Recovery separately reports the bytes actually returned by storage.
    (self.charge)((n as u64).div_ceil(32)+1,n as u64).map_err(|error|std::io::Error::other(error.to_string()))?;
    self.reserved+=n as u64;
    let n=self.file.read(&mut bytes[..n])?;self.read+=n as u64;Ok(n)
}}
impl Seek for MeteredPhysicalRead<'_>{fn seek(&mut self,position:SeekFrom)->std::io::Result<u64>{self.file.seek(position)}}
/// Exact physical staging positions. A footer debit is deliberately distinct
/// from its actual first write attempt: refusal leaves a known-unpublished
/// candidate, while an attempted footer followed by an error is ambiguous.
#[derive(Clone,Copy,Debug,Eq,PartialEq)]
pub(crate) enum StoragePart{FileHeader,RecordPrefix,RecordPayload,CommitFooter}
pub(crate) struct StorageGrant<'a>{
    maximum_end:u64,cancel:&'a AtomicBool,debit:&'a dyn Fn(StoragePart,u64)->Result<()>,
}
impl<'a> StorageGrant<'a>{
    pub(crate) fn new(maximum_end:u64,cancel:&'a AtomicBool,debit:&'a dyn Fn(StoragePart,u64)->Result<()>)->Self{
        Self{maximum_end,cancel,debit}
    }
    fn check(&self)->Result<()>{
        if self.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native physical write".into());}Ok(())
    }
    fn extent(&self,start:u64,bytes:u64)->Result<u64>{
        start.checked_add(bytes).filter(|end|*end<=self.maximum_end)
            .ok_or_else(||"E_RESOURCE_EXHAUSTED: native publication file extent".into())
    }
    fn reserve(&self,part:StoragePart,bytes:u64)->Result<()>{
        self.check()?;(self.debit)(part,bytes)?;self.check()
    }
}
/// Charge the exact submitted physical span before each bounded syscall.
/// A short or failed syscall never refunds the accepted reservation. A failed
/// later phase neither consumes a debit for unsubmitted bytes nor implies that
/// an already attempted footer did not reach physical storage.
fn write_physical(file:&mut impl Write,mut data:&[u8],part:StoragePart,grant:&StorageGrant<'_>,mut started:Option<&mut bool>)->Result<()>{
    while !data.is_empty(){
        let size=data.len().min(64<<10);
        grant.reserve(part,size as u64)?;
        if let Some(flag)=started.as_deref_mut(){*flag=true;}
        match file.write(&data[..size]){
            Ok(0)=>return Err(std::io::Error::new(std::io::ErrorKind::WriteZero,"E_IO: native staged write accepted no bytes").into()),
            Ok(n) if n<=size=>data=&data[n..],
            Ok(_)=>return Err("E_INVARIANT: native storage write exceeded submitted extent".into()),
            Err(error) if error.kind()==std::io::ErrorKind::Interrupted=>continue,
            Err(error)=>return Err(error.into()),
        }
    }
    Ok(())
}

fn read_at(file: &mut (impl Read+Seek), offset: u64, bytes: &mut [u8]) -> Result<()> {
    file.seek(SeekFrom::Start(offset))?; file.read_exact(bytes)?; Ok(())
}
fn header(file: &mut (impl Read+Seek)) -> Result<()> {
    let mut bytes = [0; HEADER_BYTES as usize]; read_at(file, 0, &mut bytes)?;
    if &bytes[..8] != MAGIC || u16::from_le_bytes(bytes[8..10].try_into()?) != 1 ||
        u16::from_le_bytes(bytes[10..12].try_into()?) != 0 || u32::from_le_bytes(bytes[12..16].try_into()?) != 0 ||
        u32::from_le_bytes(bytes[16..20].try_into()?) != HEADER_BYTES as u32 || bytes[20..].iter().any(|b| *b != 0) {
        return Err("E_UNSUPPORTED: neutral container header/profile".into());
    }
    Ok(())
}
pub fn is_neutral_header(bytes: &[u8]) -> bool {
    // The historical indexed-JSON file shares the eight-byte magic, but has
    // its accepted big-endian version prefix and JSON starting at byte 16.
    // The neutral header-width discriminator admits unknown neutral versions
    // to the explicit compatibility check without stealing legacy dispatch.
    bytes.len() >= 20 && &bytes[..8] == MAGIC && bytes[8..12] != [0,1,0,0] &&
        bytes[16..20] == [32,0,0,0]
}
fn header_bytes() -> [u8; HEADER_BYTES as usize] {
    let mut bytes = [0; HEADER_BYTES as usize]; bytes[..8].copy_from_slice(MAGIC);
    bytes[8..10].copy_from_slice(&1u16.to_le_bytes()); bytes[16..20].copy_from_slice(&(HEADER_BYTES as u32).to_le_bytes()); bytes
}
fn footer(file: &mut (impl Read+Seek), offset: u64, file_length: u64, limits: ReadLimits) -> Result<Commit> {
    if offset < HEADER_BYTES || offset.checked_add(TRAILER_BYTES).is_none_or(|end| end > file_length) { return Err("E_CONTAINER: trailer bounds".into()); }
    let mut bytes = [0; TRAILER_BYTES as usize]; read_at(file, offset, &mut bytes)?;
    if &bytes[..8] != TRAILER_MAGIC || bytes[108..].iter().any(|b| *b != 0) ||
        crc32c(&bytes[..104]) != u32::from_le_bytes(bytes[104..108].try_into()?) {
        return Err("E_CONTAINER: trailer magic, reserved bytes or CRC32C".into());
    }
    let locator_offset = u64::from_le_bytes(bytes[8..16].try_into()?);
    let locator_length = u64::from_le_bytes(bytes[16..24].try_into()?);
    let previous = u64::from_le_bytes(bytes[88..96].try_into()?);
    let committed_end = u64::from_le_bytes(bytes[96..104].try_into()?);
    if committed_end != offset.checked_add(TRAILER_BYTES).ok_or("E_CONTAINER: commit extent")? ||
        locator_offset < HEADER_BYTES || locator_length < RECORD_BYTES ||
        locator_offset.checked_add(locator_length).is_none_or(|end| end > offset) ||
        (previous != u64::MAX && (previous < HEADER_BYTES || previous.checked_add(TRAILER_BYTES).is_none_or(|end| end > offset))) {
        return Err("E_CONTAINER: trailer ranges or previous pointer".into());
    }
    // A valid framing envelope outside this caller's locator grant is not
    // proof of a torn/corrupt revision and must not trigger older-head fallback.
    if locator_length-RECORD_BYTES>limits.directory_bytes{return Err("E_RESOURCE_EXHAUSTED: committed locator byte grant".into());}
    Ok(Commit { trailer_offset: offset, locator_offset, locator_length,
        locator_digest: Digest(bytes[24..56].try_into()?), manifest_digest: Digest(bytes[56..88].try_into()?),
        previous_trailer: (previous != u64::MAX).then_some(previous), committed_end })
}
fn footer_bytes(commit: &Commit) -> [u8; TRAILER_BYTES as usize] {
    let mut bytes = [0; TRAILER_BYTES as usize]; bytes[..8].copy_from_slice(TRAILER_MAGIC);
    bytes[8..16].copy_from_slice(&commit.locator_offset.to_le_bytes()); bytes[16..24].copy_from_slice(&commit.locator_length.to_le_bytes());
    bytes[24..56].copy_from_slice(&commit.locator_digest.0); bytes[56..88].copy_from_slice(&commit.manifest_digest.0);
    bytes[88..96].copy_from_slice(&commit.previous_trailer.unwrap_or(u64::MAX).to_le_bytes()); bytes[96..104].copy_from_slice(&commit.committed_end.to_le_bytes());
    let checksum = crc32c(&bytes[..104]); bytes[104..108].copy_from_slice(&checksum.to_le_bytes()); bytes
}

fn record(file: &mut (impl Read+Seek), digest: Digest, location: Location, bound: u64, limits: ReadLimits, locator: bool) -> Result<Chunk> {
    record_metered(file,digest,location,bound,limits,locator,&|_|Ok(()))
}
fn record_metered(file:&mut(impl Read+Seek),digest:Digest,location:Location,bound:u64,limits:ReadLimits,locator:bool,
    work:&dyn Fn(u64)->Result<()>)->Result<Chunk>{
    if location.offset < HEADER_BYTES || location.length < RECORD_BYTES || location.offset.checked_add(location.length).is_none_or(|end| end > bound) {
        return Err("E_CONTAINER: record bounds".into());
    }
    let mut prefix = [0; RECORD_BYTES as usize]; read_at(file, location.offset, &mut prefix)?;
    let kind = ChunkKind(u16::from_le_bytes(prefix[..2].try_into()?));
    let codec = u16::from_le_bytes(prefix[2..4].try_into()?);
    let flags = u32::from_le_bytes(prefix[4..8].try_into()?);
    let raw = u64::from_le_bytes(prefix[8..16].try_into()?); let stored = u64::from_le_bytes(prefix[16..24].try_into()?);
    let prefix_digest = Digest(prefix[24..56].try_into()?);
    let raw_limit = if locator { limits.directory_bytes } else { limits.raw_record_bytes };
    let stored_limit = if locator { limits.directory_bytes } else { limits.stored_record_bytes };
    if flags!=0||kind!=location.kind||prefix_digest!=digest||raw!=location.raw_bytes||
        stored.checked_add(RECORD_BYTES)!=Some(location.length){
        return Err("E_CONTAINER: native record framing differs from its locator".into());
    }
    // A verified physical envelope using an unknown codec is unsupported,
    // not proof of damage or a torn append. Do not fetch its payload.
    if codec>1{return Err(format!("E_UNSUPPORTED: native record codec {codec}").into());}
    if (codec==0&&raw!=stored)||(locator&&(kind!=ChunkKind::LOCATOR||codec!=0)){
        return Err("E_CONTAINER: invalid raw or locator record framing".into());
    }
    if raw>raw_limit||stored>stored_limit{return Err("E_RESOURCE_EXHAUSTED: native raw or stored record grant".into());}
    // Reserve actual raw and stored buffers; select a bounded decoder
    // window from the remaining live memory, not the configured maximum
    // window for all files. A larger historical frame still fails safely
    // when its real window exceeds this grant; small adaptive frames do
    // not require a 32 MiB workspace just because the format permits one.
    let buffers=raw.checked_add(stored).filter(|n|*n<=limits.live_decode_bytes).ok_or("E_LIMIT: native decode working set")?;
    let decode_log=if codec==1{
        let remaining=limits.live_decode_bytes-buffers;
        if remaining<1<<10{return Err("E_LIMIT: native decode window grant".into());}
        (63-remaining.leading_zeros()).min(limits.zstd_window_log).min(30)
    }else{limits.zstd_window_log};
    work(raw.checked_mul(32).and_then(|n|n.checked_add(stored.checked_mul(8)?)).and_then(|n|n.checked_add(512))
        .ok_or("E_LIMIT: metadata codec and digest work")?)?;
    let mut compressed = Vec::new(); compressed.try_reserve_exact(usize::try_from(stored)?)?; compressed.resize(usize::try_from(stored)?, 0);
    file.read_exact(&mut compressed)?;
    work(0)?;
    let bytes = if codec == 0 { compressed } else {
        if !compressed.starts_with(&[0x28, 0xb5, 0x2f, 0xfd]) { return Err("E_CONTAINER: ordinary independent Zstandard frame required".into()); }
        let mut decoder = zstd::stream::read::Decoder::with_buffer(Cursor::new(compressed.as_slice()))?.single_frame();
        decoder.window_log_max(decode_log)?;
        let mut decoded = Vec::new(); decoded.try_reserve_exact(usize::try_from(raw)?)?;
        decoded.resize(usize::try_from(raw)?, 0);
        // The entire decoder/digest tariff has already been reserved.
        // Interruption checks do not refund it or publish a partial chunk.
        for block in decoded.chunks_mut(64<<10){work(0)?;decoder.read_exact(block)?;}
        let mut excess = [0; 1];
        if decoder.read(&mut excess)? != 0 || decoder.finish().position() != stored { return Err("E_INTEGRITY: Zstandard length, extra frames or trailing bytes".into()); }
        decoded
    };
    work(0)?;
    if bytes.len() as u64 != raw || Digest::chunk(kind, &bytes) != digest { return Err("E_INTEGRITY: native payload digest".into()); }
    work(0)?;
    Ok(Chunk { kind, bytes })
}

/// Stream the actual raw or independent Zstandard record through a bounded
/// private sink. The sink MUST discard its private result on any error:
/// integrity is established only after complete framing, EOF and digest
/// verification. The physical source and the codec retain no raw-size array.
fn visit_record_metered(file:&mut(impl Read+Seek),digest:Digest,location:Location,bound:u64,limits:ReadLimits,
    cancel:&AtomicBool,charge:&OpeningDebit<'_>,consume:&mut dyn FnMut(&[u8])->Result<()>)->Result<()>{
    if location.offset<HEADER_BYTES||location.length<RECORD_BYTES||location.offset.checked_add(location.length).is_none_or(|n|n>bound){
        return Err("E_CONTAINER: streamed native record bounds".into());
    }
    let mut prefix=[0u8;RECORD_BYTES as usize];read_at(file,location.offset,&mut prefix)?;
    let kind=ChunkKind(u16::from_le_bytes(prefix[..2].try_into()?));
    let codec=u16::from_le_bytes(prefix[2..4].try_into()?);let flags=u32::from_le_bytes(prefix[4..8].try_into()?);
    let raw=u64::from_le_bytes(prefix[8..16].try_into()?);let stored=u64::from_le_bytes(prefix[16..24].try_into()?);
    if flags!=0||kind!=ChunkKind::NATIVE||kind!=location.kind||raw!=location.raw_bytes||
        Digest(prefix[24..56].try_into()?)!=digest||stored.checked_add(RECORD_BYTES)!=Some(location.length){
        return Err("E_INTEGRITY: streamed native framing".into());
    }
    if codec>1{return Err("E_UNSUPPORTED: streamed native record codec".into());}
    if codec==0&&raw!=stored||raw>limits.raw_record_bytes||stored>limits.stored_record_bytes{
        return Err("E_RESOURCE_EXHAUSTED: streamed native record extent/grant".into());
    }
    let workspace=limits.live_decode_bytes;
    if workspace<256<<10{return Err("E_RESOURCE_EXHAUSTED: streamed native reader buffers".into());}
    // The full codec/hash tariff is admitted before any payload consumption.
    charge(raw.checked_mul(32).and_then(|n|n.checked_add(stored.checked_mul(8)?)).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: streamed native codec work")?,0)?;
    let mut domain=b"chunk/v1/".to_vec();domain.extend_from_slice(&kind.0.to_le_bytes());
    let mut hash=Sha256::new();hash.update(b"ASTERION\0SHA256\0");hash.update((domain.len()as u64).to_le_bytes());hash.update(&domain);hash.update(raw.to_le_bytes());
    let mut output=[0u8;64<<10];let mut received=0u64;
    let mut decode=|reader:&mut dyn Read|->Result<()>{
        while received<raw{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: private native chunk stream".into());}
            let n=usize::try_from((raw-received).min(output.len()as u64))?;reader.read_exact(&mut output[..n])?;
            hash.update(&output[..n]);consume(&output[..n])?;received+=n as u64;
        }
        let mut extra=[0u8;1];if reader.read(&mut extra)?!=0{return Err("E_INTEGRITY: native stream decoded excess bytes".into());}
        Ok(())
    };
    if codec==0{
        let mut source=file.take(stored);decode(&mut source)?;
        if source.limit()!=0{return Err("E_INTEGRITY: incomplete native raw stream".into());}
    }else{
        // A bounded decoder window plus independently bounded input/output
        // buffers; smaller grants may reject a larger source frame, never
        // reinterpret it or silently consume additional memory.
        let window_bytes=workspace.checked_sub(4<<20).ok_or("E_RESOURCE_EXHAUSTED: Zstandard stream context")?;
        if window_bytes<1<<10{return Err("E_RESOURCE_EXHAUSTED: Zstandard window grant".into());}
        let log=(63-window_bytes.leading_zeros()).min(limits.zstd_window_log).min(30);
        let mut compressed=file.take(stored);let mut magic=[0u8;4];compressed.read_exact(&mut magic)?;
        if magic!=[0x28,0xb5,0x2f,0xfd]{return Err("E_CONTAINER: ordinary independent Zstandard frame required".into());}
        // Replay the already-debited magic; Take prevents reading the next
        // physical record even if the decoder requests more input.
        let chain=Cursor::new(magic).chain(compressed);
        let buffer=std::io::BufReader::with_capacity(64<<10,chain);
        let mut decoder=zstd::stream::read::Decoder::with_buffer(buffer)?.single_frame();
        decoder.window_log_max(log)?;
        decode(&mut decoder)?;
        let buffer=decoder.finish();
        if !buffer.buffer().is_empty(){return Err("E_INTEGRITY: extra Zstandard frame or trailing data".into());}
        let (magic,remaining)=buffer.into_inner().into_inner();
        if magic.position()!=4||remaining.limit()!=0{return Err("E_INTEGRITY: incomplete Zstandard physical frame".into());}
    }
    drop(decode);
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native stream publication".into());}
    if received!=raw||Digest(hash.finalize().into())!=digest{return Err("E_INTEGRITY: complete streamed native chunk digest".into());}Ok(())
}

fn head_bytes(value:u64)->usize{if value<24{1}else if value<=255{2}else if value<=65535{3}else if value<=u32::MAX as u64{5}else{9}}
fn append_head(bytes:&mut Vec<u8>,major:u8,value:u64){
    let prefix=major<<5;
    if value<24{bytes.push(prefix|value as u8);}
    else if value<=255{bytes.extend_from_slice(&[prefix|24,value as u8]);}
    else if value<=65535{bytes.push(prefix|25);bytes.extend_from_slice(&(value as u16).to_be_bytes());}
    else if value<=u32::MAX as u64{bytes.push(prefix|26);bytes.extend_from_slice(&(value as u32).to_be_bytes());}
    else{bytes.push(prefix|27);bytes.extend_from_slice(&value.to_be_bytes());}
}
struct LocatorCursor<'a>{bytes:&'a[u8],at:usize}
impl LocatorCursor<'_>{
    fn take(&mut self,n:usize)->Result<&[u8]>{let end=self.at.checked_add(n).ok_or("E_LIMIT: locator parse extent")?;
        let value=self.bytes.get(self.at..end).ok_or("E_CONTAINER: truncated locator")?;self.at=end;Ok(value)}
    fn head(&mut self,major:u8)->Result<u64>{
        let initial=self.take(1)?[0];if initial>>5!=major{return Err("E_CONTAINER: locator CBOR type".into());}
        let extra=initial&31;
        let value=match extra{0..=23=>u64::from(extra),24=>u64::from(self.take(1)?[0]),25=>u64::from(u16::from_be_bytes(self.take(2)?.try_into()?)),
            26=>u64::from(u32::from_be_bytes(self.take(4)?.try_into()?)),27=>u64::from_be_bytes(self.take(8)?.try_into()?),_=>return Err("E_CONTAINER: indefinite/reserved locator CBOR".into())};
        if (extra==24&&value<24)||(extra==25&&value<=255)||(extra==26&&value<=65535)||(extra==27&&value<=u32::MAX as u64){return Err("E_CONTAINER: nonpreferred locator integer".into());}Ok(value)
    }
}
fn locator_bytes(directory:&BTreeMap<Digest,Location>,limits:ReadLimits)->Result<Vec<u8>>{
    if directory.len()>limits.directory_entries{return Err("E_LIMIT: locator entry count".into());}
    let mut length=head_bytes(directory.len()as u64);
    for location in directory.values(){
        length=length.checked_add(35+head_bytes(location.offset)+head_bytes(location.length)+head_bytes(u64::from(location.kind.0))+head_bytes(location.raw_bytes)).ok_or("E_LIMIT: locator encoded extent")?;
    }
    if length as u64>limits.directory_bytes||(directory.len()as u64).checked_mul(256).and_then(|n|n.checked_add(length as u64+1024)).is_none_or(|n|n>limits.live_decode_bytes){return Err("E_LIMIT: locator serialization working set".into());}
    let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;append_head(&mut bytes,5,directory.len()as u64);
    // Every key is a 32-byte digest, so BTree order is exactly deterministic
    // CBOR encoded-key order. No second generic tree or key-sort is necessary.
    for(digest,location)in directory{
        bytes.extend_from_slice(&[0x58,0x20]);bytes.extend_from_slice(&digest.0);bytes.push(0x84);
        for value in [location.offset,location.length,u64::from(location.kind.0),location.raw_bytes]{append_head(&mut bytes,0,value);}
    }
    if bytes.len()!=length{return Err("E_INTERNAL: locator size accounting".into());}Ok(bytes)
}
fn read_directory(file: &mut (impl Read+Seek), commit: &Commit, limits: ReadLimits,work:&dyn Fn(u64)->Result<()>) -> Result<BTreeMap<Digest, Location>> {
    let length = commit.locator_length.checked_sub(RECORD_BYTES).ok_or("E_CONTAINER: locator extent")?;
    let chunk = record_metered(file, commit.locator_digest, Location { offset: commit.locator_offset, length: commit.locator_length,
        kind: ChunkKind::LOCATOR, raw_bytes: length }, commit.trailer_offset, limits, true,work)?;
    let mut cursor=LocatorCursor{bytes:&chunk.bytes,at:0};let entries=usize::try_from(cursor.head(5)?)?;
    if entries>limits.directory_entries||(entries as u64).checked_mul(272).and_then(|n|n.checked_add(chunk.bytes.capacity()as u64+1024)).is_none_or(|n|n>limits.live_decode_bytes){return Err("E_LIMIT: locator entries/live memory".into());}
    let mut output = BTreeMap::new(); let mut ranges = Vec::new(); ranges.try_reserve_exact(entries)?;let mut previous=None;
    for _ in 0..entries {
        work(256)?;
        if cursor.head(2)?!=32{return Err("E_CONTAINER: locator digest extent".into());}
        let digest=Digest(cursor.take(32)?.try_into()?);
        if previous.is_some_and(|last|last>=digest){return Err("E_CONTAINER: locator key order or duplicate".into());}previous=Some(digest);
        if cursor.head(4)?!=4{return Err("E_CONTAINER: locator entry extent".into());}
        let entry = Location { offset: cursor.head(0)?, length: cursor.head(0)?, kind: ChunkKind(u16::try_from(cursor.head(0)?)?), raw_bytes: cursor.head(0)? };
        let end = entry.offset.checked_add(entry.length).ok_or("E_CONTAINER: locator arithmetic")?;
        // Inventory validates physical locations without spending a payload
        // read grant on every listed object. An oversized but unselected media
        // record is not a reason to reject the signed metadata or use an older
        // revision. Actual reads independently enforce raw/stored/decode limits.
        if entry.offset < HEADER_BYTES || entry.length < RECORD_BYTES || end > commit.locator_offset || entry.kind == ChunkKind::LOCATOR ||
            output.insert(digest, entry).is_some() {
            return Err("E_CONTAINER: invalid or duplicate locator entry".into());
        }
        ranges.push((entry.offset, end));
    }
    if cursor.at!=chunk.bytes.len(){return Err("E_CONTAINER: trailing locator bytes".into());}
    work((entries as u64).checked_mul(u64::from(usize::BITS-entries.max(1).leading_zeros())+1)
        .and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: metadata interval ordering work")?)?;
    ranges.sort_unstable();
    if ranges.windows(2).any(|p| p[0].1 > p[1].0) { return Err("E_CONTAINER: overlapping records".into()); }
    Ok(output)
}

fn candidate(file: &mut (impl Read+Seek), offset: u64, physical: u64, limits: ReadLimits,
    authorize: &dyn Fn(&SignedManifest) -> Result<()>, required: Option<Digest>,work:&dyn Fn(u64)->Result<()>) -> Result<(Commit, BTreeMap<Digest, Location>, SignedManifest, Digest)> {
    work(8192)?;
    let commit = footer(file, offset, physical, limits)?;
    let directory = read_directory(file, &commit, limits,work)?;
    let remaining=limits.live_decode_bytes.checked_sub((directory.len()as u64).checked_mul(256).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: reader directory memory")?).ok_or("E_LIMIT: reader retained directory memory")?;
    let mut scoped=limits;scoped.live_decode_bytes=remaining;
    let location = *directory.get(&commit.manifest_digest).ok_or("E_CONTAINER: committed manifest absent")?;
    if location.kind != ChunkKind::MANIFEST { return Err("E_CONTAINER: manifest record kind".into()); }
    let chunk = record_metered(file, commit.manifest_digest, location, commit.locator_offset, scoped, false,work)?;
    let manifest = SignedManifest::from_bytes_metered(&chunk.bytes,remaining.checked_sub(chunk.bytes.capacity()as u64).ok_or("E_LIMIT: manifest retained bytes")?,work)?;drop(chunk);
    let manifest_memory=manifest.workspace_bytes(remaining/2,work)?;
    let revision = manifest.manifest.digest_metered(work)?;
    if required.is_some_and(|required| required != revision) { return Err("E_CONFLICT: requested revision differs".into()); }
    scoped.live_decode_bytes=remaining.checked_sub(manifest_memory).ok_or("E_LIMIT: retained manifest and genesis workspace")?;
    let genesis_location = *directory.get(&manifest.manifest.genesis).ok_or("E_UNAVAILABLE: namespace genesis bytes")?;
    if genesis_location.kind != ChunkKind::AUTHORITY||genesis_location.raw_bytes>16<<10 { return Err("E_AUTHORITY: genesis chunk kind/extent".into()); }
    let genesis_chunk = record_metered(file, manifest.manifest.genesis, genesis_location, commit.locator_offset, scoped, false,work)?;
    let genesis = Genesis::from_bytes_metered(&genesis_chunk.bytes,work)?;
    if genesis.namespace != manifest.manifest.namespace { return Err("E_AUTHORITY: genesis namespace differs".into()); }
    drop(genesis);drop(genesis_chunk);
    authorize(&manifest)?;
    Ok((commit, directory, manifest, revision))
}

impl Reader {
    /// Runtime entry point: each physical read, metadata codec/hash/parse and
    /// cryptographic origin check debits the supplied shared meter first.
    /// The authorizer must use its matching metered authority implementation.
    pub fn open_metered(path:impl AsRef<Path>,limits:ReadLimits,required:Option<Digest>,authority:AuthorityState,
        authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Self>{
        Self::open_metered_with_physical_lock(path,limits,required,authority,authorize,maximum_read,cancel,charge,false)
    }
    pub(crate) fn open_metered_with_physical_lock(path:impl AsRef<Path>,mut limits:ReadLimits,required:Option<Digest>,authority:AuthorityState,
        authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>,preserved:bool)->Result<Self>{
        let path=path.as_ref();let extent=(path.as_os_str().len()as u64).checked_add(64)
            .ok_or("E_LIMIT: durable local source path extent")?;
        limits.live_decode_bytes=limits.live_decode_bytes.checked_sub(extent)
            .ok_or("E_RESOURCE_EXHAUSTED: exact durable source path residency")?;
        charge(extent.div_ceil(16)+1,0)?;
        let file=Backing::physical(File::open(path)?);
        if preserved{file.lock_preserved_file()?;}
        let mut reader=Self::from_backing_metered(file,limits,&authorize,authority,required,Some((maximum_read,cancel)),charge)?;
        reader.preserved_locked=preserved;reader.restart_path=Some(path.to_owned());Ok(reader)
    }
    /// A selected immutable trailer in an append-only file. The exact
    /// physical prefix and signed revision are obligatory: no footer scan,
    /// fallback to a retained logical manifest, or use of successor bytes.
    /// This historical handle is deliberately not a restart or whole-file pin.
    pub(crate) fn open_locked_prefix(path:&Path,limits:ReadLimits,revision:Digest,end:u64,
        authorize:impl Fn(&SignedManifest)->Result<()>,maximum:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Self>{
        limits.validate()?;
        let mut file=Backing::physical(File::open(path)?);
        file.lock_preserved_file()?;
        let physical=file.len()?;
        if end<HEADER_BYTES+TRAILER_BYTES||end>physical{
            return Err("E_STALE: missing committed prefix".into());
        }
        let mut source=MeteredPhysicalRead{file:&mut file,read:0,reserved:0,maximum,cancel,charge};
        let work=|amount|charge(amount,0);work(256)?;header(&mut source)?;
        let (commit,directory,manifest,actual)=candidate(&mut source,end-TRAILER_BYTES,end,limits,&authorize,Some(revision),&work)?;
        let recovery=Recovery{physical_bytes:physical,ignored_tail_bytes:physical-end,rejected_footer_candidates:0,
            scan_bytes:0,metadata_read_bytes:source.read,metadata_reserved_bytes:source.reserved,retained_logical_revision:false};
        drop(source);
        Ok(Self{file:Mutex::new(file),restart_path:None,limits,directory,manifest,revision:actual,commit,
            authority:AuthorityState::Authorized,recovery,preserved_locked:true,preserved_sha256:None,
            admitted_indexes:Mutex::new(BTreeMap::new())})
    }
    /// Hash the selected committed span on the same locked file. This is
    /// distinct from verify_preserved_file: it never sets preserved_sha256.
    pub(crate) fn locked_commit_digest(&self,b:&mut crate::operative::Budget<'_>)->Result<Digest>{
        b.check()?;
        let occupied=self.resident_bytes()?.checked_add(32<<10).ok_or("E_LIMIT: committed prefix digest workspace")?;
        let mut left=self.commit.committed_end;
        if occupied>b.limits.memory_bytes||left>b.limits.read_bytes.saturating_sub(b.read_bytes)||
            left>b.limits.work.saturating_sub(b.work){
            return Err("E_RESOURCE_EXHAUSTED: committed prefix read".into());
        }
        if !self.preserved_locked||self.recovery.retained_logical_revision{
            return Err("E_PERMISSION: exact locked physical commit required".into());
        }
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: locked physical source")?;
        let physical=self.recovery.physical_bytes;
        if physical.checked_sub(left)!=Some(self.recovery.ignored_tail_bytes)||file.len()?!=physical{
            return Err("E_STALE: committed span changed during opening".into());
        }
        let mut digest=Sha256::new();let mut block=[0u8;16<<10];
        file.seek(SeekFrom::Start(0))?;
        while left!=0{
            let n=left.min(block.len() as u64);
            b.charge(n,n)?;file.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
        }
        if file.len()?!=physical{return Err("E_STALE: committed span moved during read".into());}
        b.check()?;Ok(Digest(digest.finalize().into()))
    }
    pub fn open(path: impl AsRef<Path>, limits: ReadLimits, authorize: impl Fn(&SignedManifest) -> Result<()>) -> Result<Self> {
        Self::from_file(File::open(path)?, limits, &authorize, AuthorityState::Authorized, None,None)
    }
    pub fn open_revision(path: impl AsRef<Path>, limits: ReadLimits, revision: Digest, authorize: impl Fn(&SignedManifest) -> Result<()>) -> Result<Self> {
        Self::from_file(File::open(path)?, limits, &authorize, AuthorityState::Authorized, Some(revision),None)
    }
    pub fn open_bounded(path:impl AsRef<Path>,limits:ReadLimits,authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool)->Result<Self>{
        Self::from_file(File::open(path)?,limits,&authorize,AuthorityState::Authorized,None,Some((maximum_read,cancel)))
    }
    pub fn open_revision_bounded(path:impl AsRef<Path>,limits:ReadLimits,revision:Digest,authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool)->Result<Self>{
        Self::from_file(File::open(path)?,limits,&authorize,AuthorityState::Authorized,Some(revision),Some((maximum_read,cancel)))
    }
    /// Origin verification permits read-only inspection. It does not grant
    /// invocation, trusted publication, training, or access to another file.
    pub fn inspect(path: impl AsRef<Path>, limits: ReadLimits) -> Result<Self> {
        Self::from_file(File::open(path)?, limits, &SignedManifest::verify_origin, AuthorityState::VerifiedOriginOnly, None,None)
    }
    /// Origin verification under one caller-owned metadata read grant. This
    /// grants no authority trust; trusted open still requires an authorizer.
    pub fn inspect_bounded(path:impl AsRef<Path>,limits:ReadLimits,maximum_read:u64,cancel:&AtomicBool)->Result<Self>{
        Self::from_file(File::open(path)?,limits,&SignedManifest::verify_origin,AuthorityState::VerifiedOriginOnly,None,Some((maximum_read,cancel)))
    }
    pub fn inspect_revision_bounded(path:impl AsRef<Path>,limits:ReadLimits,revision:Digest,maximum_read:u64,cancel:&AtomicBool)->Result<Self>{
        Self::from_file(File::open(path)?,limits,&SignedManifest::verify_origin,AuthorityState::VerifiedOriginOnly,Some(revision),Some((maximum_read,cancel)))
    }
    fn from_file(file: File, limits: ReadLimits, authorize: &dyn Fn(&SignedManifest) -> Result<()>,
        authority: AuthorityState, required: Option<Digest>,grant:Option<(u64,&AtomicBool)>) -> Result<Self> {
        Self::from_backing(Backing::physical(file),limits,authorize,authority,required,grant)
    }
    fn from_backing(file:Backing,limits:ReadLimits,authorize:&dyn Fn(&SignedManifest)->Result<()>,
        authority:AuthorityState,required:Option<Digest>,grant:Option<(u64,&AtomicBool)>)->Result<Self>{
        Self::from_backing_metered(file,limits,authorize,authority,required,grant,&|_,_|Ok(()))
    }
    fn from_backing_metered(mut file:Backing,limits:ReadLimits,authorize:&dyn Fn(&SignedManifest)->Result<()>,
        authority:AuthorityState,required:Option<Digest>,grant:Option<(u64,&AtomicBool)>,charge:&OpeningDebit<'_>)->Result<Self>{
        limits.validate()?;
        let physical = file.len()?;
        let uncancelled=AtomicBool::new(false);let(maximum,cancel)=grant.unwrap_or((u64::MAX,&uncancelled));
        let stopped=Cell::new(false);
        let debit=|work,read|{if stopped.get(){return Err("E_RESOURCE_EXHAUSTED: opening grant already denied".into());}
            let result=charge(work,read);if result.is_err(){stopped.set(true);}result};
        let work=|amount|debit(amount,0);
        let terminal=|error:&(dyn std::error::Error+'static)|{
            let detail=error.to_string();
            stopped.get()||cancel.load(Ordering::Acquire)||error.is::<std::collections::TryReserveError>()||
                detail.starts_with("E_RESOURCE_EXHAUSTED")||detail.starts_with("E_LIMIT")||detail.starts_with("E_CANCELLED")||
                detail.starts_with("E_UNSUPPORTED: native record codec")
        };
        let mut source=MeteredPhysicalRead{file:&mut file,read:0,reserved:0,maximum,cancel,charge:&debit};work(256)?;header(&mut source)?;
        if physical < HEADER_BYTES + TRAILER_BYTES { return Err("E_CONTAINER: no complete commit".into()); }
        let tail = physical - TRAILER_BYTES;
        let mut rejected = 0usize; let mut scanned = 0u64; let mut selected = None;
        // A pinned historical revision may precede a large immutable candidate.
        // Locate a structurally valid storage head, then walk its bounded footer
        // chain. Do not scan candidate payloads merely to recover a prior pin.
        let origin = |manifest:&SignedManifest|manifest.verify_origin_metered(&work);
        let head_authority:&dyn Fn(&SignedManifest)->Result<()>=if required.is_some(){&origin}else{authorize};
        match candidate(&mut source,tail,physical,limits,head_authority,None,&work){
            Ok(result)=>selected=Some(result),Err(error)if terminal(error.as_ref())=>return Err(error),Err(_)=>rejected+=1}
        if selected.is_none() {
            let lower = physical.saturating_sub(limits.recovery_scan_bytes).max(HEADER_BYTES);
            let mut end = physical;
            'scan: while end > lower {
                let left=limits.recovery_scan_bytes.saturating_sub(scanned);
                // Keep the 7-byte magic overlap charged and inside both scan
                // and live memory grants while attempting a candidate.
                let width=left.min((64u64)<<10).min(limits.live_decode_bytes/4);
                if width<8{break;}
                let start=end.saturating_sub(width).max(lower);
                let extent=end-start;
                if extent<8{break;}
                work(extent.checked_mul(8).ok_or("E_LIMIT: footer scan work")?)?;
                let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(extent)?)?;bytes.resize(usize::try_from(extent)?,0);
                read_at(&mut source,start,&mut bytes)?;
                scanned=scanned.checked_add(extent).ok_or("E_LIMIT: recovery byte count")?;
                let mut scoped=limits;scoped.live_decode_bytes=limits.live_decode_bytes.checked_sub(bytes.capacity()as u64)
                    .ok_or("E_LIMIT: retained recovery scan window")?;
                for at in (0..=bytes.len()-8).rev(){
                    if &bytes[at..at+8]!=TRAILER_MAGIC{continue;}
                    let offset=start+at as u64;
                    if offset==tail||offset.checked_add(TRAILER_BYTES).is_none_or(|n|n>physical){continue;}
                    if rejected>=limits.recovery_candidates{return Err("E_LIMIT: recovery footer candidates; explicit larger repair grant required".into());}
                    match candidate(&mut source,offset,physical,scoped,head_authority,None,&work){
                        Ok(result)=>{selected=Some(result);break 'scan;},
                        Err(error)if terminal(error.as_ref())=>return Err(error),
                        Err(_)=>rejected+=1,
                    }
                }
                if start==lower{break;}
                end=start+7;
            }
        }
        let (mut commit,mut directory,selected_manifest,mut revision)=selected.ok_or("E_CONTAINER: no authorized complete commit within recovery grant")?;
        let storage_commit=commit.clone();let mut retained_logical_revision=false;
        let mut manifest=Some(selected_manifest);
        if let Some(required)=required{
            let original=manifest.as_ref().ok_or("E_INTEGRITY: selected storage manifest")?;
            let namespace=original.manifest.namespace;let genesis=original.manifest.genesis;let mut traversed=0usize;
            while revision!=required{
                // No subsequent directory scan or manifest decoder may borrow
                // the released pin's grant while typed state is still live.
                drop(manifest.take());
                if commit.previous_trailer.is_none()||traversed>=limits.recovery_candidates{
                    // Standalone materialization retains canonical Replay
                    // manifest chunks but need not copy source-file trailers.
                    // Search only typed manifest locators, never media bytes.
                    if commit!=storage_commit{
                        directory.clear();directory=read_directory(&mut source,&storage_commit,limits,&work)?;
                        commit=storage_commit.clone();
                    }
                    let resident=(directory.len()as u64).checked_mul(256).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: retained history metadata")?;
                    let mut scoped=limits;scoped.live_decode_bytes=limits.live_decode_bytes.checked_sub(resident)
                        .ok_or("E_LIMIT: retained history decode workspace")?;
                    let mut examined=0usize;
                    for(digest,location)in &directory{
                        work(1)?;
                        if location.kind!=ChunkKind::MANIFEST{continue;}
                        examined=examined.checked_add(1).filter(|n|*n<=limits.recovery_candidates).ok_or("E_LIMIT: retained logical manifest search; explicit larger history grant required")?;
                        let chunk=record_metered(&mut source,*digest,*location,storage_commit.locator_offset,scoped,false,&work)?;
                        let candidate_manifest=SignedManifest::from_bytes_metered(&chunk.bytes,scoped.live_decode_bytes.checked_sub(chunk.bytes.capacity()as u64)
                            .ok_or("E_LIMIT: retained history parse memory")?,&work)?;
                        drop(chunk);
                        if candidate_manifest.manifest.namespace!=namespace||candidate_manifest.manifest.genesis!=genesis{continue;}
                        candidate_manifest.workspace_bytes(scoped.live_decode_bytes/2,&work)?;
                        if candidate_manifest.manifest.digest_metered(&work)?==required{
                            manifest=Some(candidate_manifest);revision=required;retained_logical_revision=true;break;
                        }
                    }
                    if manifest.is_none(){return Err("E_UNAVAILABLE: exact revision absent from retained physical and logical history".into());}
                    break;
                }
                let offset=commit.previous_trailer.ok_or("E_UNAVAILABLE: pinned revision history")?;
                directory.clear();
                let (prior_commit,prior_directory,prior_manifest,prior_revision)=candidate(&mut source,offset,physical,limits,&origin,None,&work)?;
                if prior_manifest.manifest.namespace!=namespace||prior_manifest.manifest.genesis!=genesis{return Err("E_IDENTITY: retained history changes namespace genesis".into());}
                commit=prior_commit;directory=prior_directory;manifest=Some(prior_manifest);revision=prior_revision;traversed+=1;
            }
            authorize(manifest.as_ref().ok_or("E_INTEGRITY: exact historical manifest")?)?;
        }
        let manifest=manifest.ok_or("E_INTEGRITY: missing selected manifest")?;
        let metadata_read_bytes=source.read;let metadata_reserved_bytes=source.reserved;drop(source);
        let recovery=Recovery{physical_bytes:physical,ignored_tail_bytes:physical-commit.committed_end,
            rejected_footer_candidates:rejected,scan_bytes:scanned,metadata_read_bytes,metadata_reserved_bytes,retained_logical_revision};
        let reader=Self { file: Mutex::new(file), restart_path:None, limits, directory, manifest, revision, commit, authority, recovery,preserved_locked:false,preserved_sha256:None,admitted_indexes:Mutex::new(BTreeMap::new()) };
        if let Some(prefix)=reader.shared_prefix()?{reader.inherit_semantic_admission(&prefix)?;}
        Ok(reader)
    }
    pub fn manifest(&self) -> &SignedManifest { &self.manifest }
    pub fn revision(&self) -> Digest { self.revision }
    pub fn commit(&self) -> &Commit { &self.commit }
    pub fn authority(&self) -> AuthorityState { self.authority }
    pub fn recovery(&self) -> &Recovery { &self.recovery }
    pub(crate) fn preserved_sha256(&self)->Option<Digest>{self.preserved_sha256}
    /// Verify the actual held physical file, never a second pathname open.
    /// The signed selected revision must occupy the complete ordinary file.
    pub(crate) fn verify_preserved_file(&mut self,expected:Digest,b:&mut crate::operative::Budget<'_>)->Result<()> {
        b.check()?;
        let physical=self.recovery.physical_bytes;
        let occupied=self.resident_bytes()?.checked_add(32<<10).ok_or("E_LIMIT: preserved file digest workspace")?;
        if occupied>b.limits.memory_bytes||physical>b.limits.read_bytes.saturating_sub(b.read_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact preserved baseline read".into());
        }
        if !self.preserved_locked{return Err("E_PERMISSION: preserved baseline was not locked before opening".into());}
        let file=self.file.get_mut().map_err(|_|"E_INTERNAL: preserved physical source")?;
        if self.recovery.ignored_tail_bytes!=0||self.recovery.retained_logical_revision||
            file.len()?!=physical||self.commit.committed_end!=physical{
            return Err("E_STALE: preserved baseline has a different physical extent".into());
        }
        let mut digest=Sha256::new();let mut block=[0u8;16<<10];let mut left=physical;
        file.seek(SeekFrom::Start(0))?;
        while left!=0{
            let size=left.min(block.len() as u64);
            b.charge(size,size)?;file.read_exact(&mut block[..size as usize])?;digest.update(&block[..size as usize]);left-=size;
        }
        if file.len()?!=physical||Digest(digest.finalize().into())!=expected{
            return Err("E_STALE: physical bytes differ from the preserved baseline".into());
        }
        b.check()?;self.preserved_sha256=Some(expected);Ok(())
    }
    /// Host-only locator of this exact physically opened revision. Private
    /// suffixes and non-runtime reader constructors do not grant restart
    /// access. Every later opening still verifies the revision and manifest.
    pub(crate) fn restart_path(&self)->Option<&Path>{self.restart_path.as_deref()}
    /// Transfer only trusted structural proofs for the same typed authority.
    /// No source bytes, access grant, output, or empirical claim are cached.
    /// Four fixed-size roots suffice; older Readers are never kept alive by
    /// this handoff. Changed revisions still verify all changed index nodes.
    pub(crate) fn inherit_semantic_admission(&self,previous:&Reader)->Result<()>{
        if self.manifest.manifest.namespace!=previous.manifest.manifest.namespace||self.manifest.manifest.genesis!=previous.manifest.manifest.genesis{
            return Err("E_SCOPE: semantic admission cannot cross independent authority".into());
        }
        let proofs=previous.admitted_indexes.lock().map_err(|_|"E_INTERNAL: previous semantic admission")?.clone();
        let mut current=self.admitted_indexes.lock().map_err(|_|"E_INTERNAL: current semantic admission")?;
        for(table,proof)in proofs{current.entry(table).or_insert(proof);}
        Ok(())
    }
    /// An unpublished private reader shares a real committed source prefix.
    /// Its own resident allocation does not include that separately retained
    /// Arc. Aggregate owners count this source once using `shared_prefix`.
    pub fn is_private(&self)->Result<bool>{Ok(self.file.lock().map_err(|_|"E_INTERNAL: native storage kind")?.is_private())}
    pub fn shared_prefix(&self)->Result<Option<Arc<Reader>>>{Ok(self.file.lock().map_err(|_|"E_INTERNAL: native shared prefix")?.prefix())}
    pub fn inventory(&self) -> &BTreeMap<Digest, Location> { &self.directory }
    /// Conservative retained host allocation for one independently pinned
    /// reader. It excludes payloads that have not been consumed and includes
    /// sparse tree-root/node allowances, native discovery/policies and the
    /// bounded successful semantic-admission cache. No reencoding is needed.
    pub fn resident_bytes(&self)->Result<u64>{
        fn add(total:&mut u64,value:u64)->Result<()>{*total=total.checked_add(value).ok_or("E_LIMIT: retained reader memory extent")?;Ok(())}
        fn tree(total:&mut u64,len:usize,entry:u64)->Result<()>{if len!=0{add(total,1024)?;add(total,(len as u64).checked_mul(entry).ok_or("E_LIMIT: reader tree extent")?)?;}Ok(())}
        let mut total=std::mem::size_of::<Self>()as u64;tree(&mut total,self.directory.len(),256)?;
        if let Some(path)=&self.restart_path{add(&mut total,(path.capacity()as u64).checked_add(64)
            .ok_or("E_LIMIT: retained durable source path")?)?;}
        let manifest=&self.manifest.manifest;add(&mut total,(manifest.parents.capacity()as u64)*std::mem::size_of::<Digest>()as u64)?;
        tree(&mut total,manifest.semantic_roots.len(),256)?;for key in manifest.semantic_roots.keys(){add(&mut total,key.capacity()as u64)?;}
        for roots in [&manifest.owned_roots,&manifest.evidence_roots,&manifest.validation_receipts]{tree(&mut total,roots.len(),128)?;}
        add(&mut total,(manifest.dependencies.capacity()as u64).checked_mul(std::mem::size_of::<super::identity::DependencyPin>()as u64).ok_or("E_LIMIT: retained dependency pins")?)?;
        for dependency in &manifest.dependencies{add(&mut total,super::cbor::value_bytes(&dependency.policy,u64::MAX)?)?;}
        tree(&mut total,manifest.exports.len(),3*std::mem::size_of::<(String,super::identity::Export)>()as u64)?;
        for(name,export)in &manifest.exports{add(&mut total,name.capacity()as u64)?;add(&mut total,super::cbor::value_bytes(&export.policy,u64::MAX)?)?;}
        add(&mut total,super::cbor::value_bytes(&manifest.discovery,u64::MAX)?)?;
        add(&mut total,(self.manifest.signatures.capacity()as u64).checked_mul(std::mem::size_of::<super::identity::ScopedSignature>()as u64).ok_or("E_LIMIT: retained signatures")?)?;
        for signature in &self.manifest.signatures{tree(&mut total,signature.scope.propositions.len(),128)?;add(&mut total,signature.scope.purpose.capacity()as u64)?;add(&mut total,super::cbor::value_bytes(&signature.scope.applicability,u64::MAX)?)?;}
        // At most the four native semantic table roles can enter this cache.
        // Reserve its eventual size so later admission cannot exceed a reader
        // registry's already-granted aggregate memory reservation.
        add(&mut total,4096)?;Ok(total)
    }
    pub fn checked<'a,F:FnMut(ChunkRef)->Result<u64>>(&'a self,charge:F,cancel:&'a AtomicBool)->CheckedRead<'a,F>{CheckedRead{reader:self,charge:RefCell::new(charge),cancel}}
    pub fn checked_metered<'a>(&'a self,memory:u64,cancel:&'a AtomicBool,charge:&'a OpeningDebit<'a>)->MeteredRead<'a>{
        MeteredRead{reader:self,memory,cancel,charge}
    }
    /// Read one explicitly selected record. The debit receives work/physical
    /// bytes before each I/O attempt and the codec/digest tariff before any
    /// large buffer. It must not re-enter this Reader while the file is locked.
    /// No reservation is refunded for failed, short or cancelled operations.
    pub fn get_metered(&self,digest:Digest,memory:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native selected record".into());}
        let location=*self.directory.get(&digest).ok_or("E_UNAVAILABLE: native chunk")?;
        if location.kind==ChunkKind::MERKLE&&location.raw_bytes>16<<10{
            return Err("E_MERKLE: encoded node exceeds native bounds".into());
        }
        let mut limits=self.limits;limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: native reader mutex")?;
        let debit=|work,bytes|{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native selected record".into());}
            charge(work,bytes)
        };
        // Framing bounds constrain the requested extent. The shared debit
        // separately bounds attempts, including interrupted/short I/O retries.
        let mut source=MeteredPhysicalRead{file:&mut *file,read:0,reserved:0,maximum:u64::MAX,cancel,charge:&debit};
        record_metered(&mut source,digest,location,self.commit.locator_offset,limits,false,&|work|debit(work,0))
    }
    // A locator is a route hint, not decoded evidence. Never use the
    // streaming path for another chunk kind. Both reads below verify the
    // full envelope, payload, typed digest and physical debits themselves.
    pub(crate) fn requires_native_stream(&self,digest:Digest,memory:u64)->Result<bool>{
        let loc=self.directory.get(&digest).ok_or("E_UNAVAILABLE: native resource record")?;
        if loc.kind!=ChunkKind::NATIVE{return Ok(false)}
        let stored=loc.length.checked_sub(RECORD_BYTES).ok_or("E_CONTAINER: native resource locator")?;
        let minimum=loc.raw_bytes.checked_add(stored).and_then(|n|n.checked_add(
            if loc.raw_bytes!=stored{1u64<<self.limits.zstd_window_log}else{0}));
        Ok(minimum.is_none_or(|n|n>memory.min(self.limits.live_decode_bytes)))
    }
    /// Host-private native parameter consumer. It must not re-enter this
    /// Reader from the callback or publish a partially verified result.
    pub(crate) fn visit_native_metered(&self,digest:Digest,memory:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>,consume:&mut dyn FnMut(&[u8])->Result<()>)->Result<()>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native parameter stream".into());}
        let location=*self.directory.get(&digest).ok_or("E_UNAVAILABLE: native chunk")?;
        if location.kind!=ChunkKind::NATIVE{return Err("E_PERMISSION: private numerical stream requires native bytes".into());}
        let mut limits=self.limits;limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: native reader mutex")?;
        let debit=|work,bytes|{if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native parameter stream".into());}charge(work,bytes)};
        let mut source=MeteredPhysicalRead{file:&mut *file,read:0,reserved:0,maximum:u64::MAX,cancel,charge:&debit};
        visit_record_metered(&mut source,digest,location,self.commit.locator_offset,limits,cancel,&debit,consume)
    }
    pub fn get_bounded(&self,digest:Digest,memory:u64,cancel:&AtomicBool)->Result<Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native bounded read".into());}
        let location=*self.directory.get(&digest).ok_or("E_UNAVAILABLE: native chunk")?;
        let mut limits=self.limits;limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: native reader mutex")?;
        let chunk=record(&mut *file,digest,location,self.commit.locator_offset,limits,false)?;
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native bounded read".into());}Ok(chunk)
    }
    /// Origin signatures do not prove AVL ordering. Exact queries first admit
    /// the complete imported table once, then reuse hash-bound structural
    /// proofs within the identical key contract. A changed root is admitted
    /// incrementally; failure/cancellation never admits that new root.
    pub fn verify_semantic_index(&self,table:&str,store:&impl ChunkRead,max_nodes:usize,memory:usize,cancel:&AtomicBool)->Result<super::merkle::Verification>{
        if !matches!(table,"objects"|"assertions"|"relations"|"mechanisms"){return Err("E_TYPE: semantic index role".into());}
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: semantic index admission".into());}
        let map=super::merkle::MerkleMap{root:self.manifest.manifest.semantic_roots.get(table).copied()};
        let previous=self.admitted_indexes.lock().map_err(|_|"E_INTERNAL: semantic admission cache")?.get(table).cloned();
        let check=|key:&[u8]|semantic_key(self.manifest.manifest.namespace,key);
        let verification=if let Some(mut known)=previous{
            if known.root==map.root{known.nodes_read=0;return Ok(known);}
            map.verify_delta(store,&known,max_nodes.min(self.limits.directory_entries),memory,cancel,&check)?
        }else{map.verify_keys(store,max_nodes.min(self.limits.directory_entries),memory,cancel,&check)?};
        self.admitted_indexes.lock().map_err(|_|"E_INTERNAL: semantic admission cache")?.insert(table.into(),verification.clone());Ok(verification)
    }
    pub fn reference(&self, digest: Digest) -> Result<ChunkRef> {
        let entry = self.directory.get(&digest).ok_or_else(|| format!("E_UNAVAILABLE: native chunk {digest}"))?;
        Ok(ChunkRef { digest, kind: entry.kind, raw_bytes: entry.raw_bytes })
    }
    pub fn slice(&self, reference: ChunkRef, start: u64, end: u64) -> Result<Vec<u8>> {
        if start > end || end > reference.raw_bytes { return Err("E_RANGE: native byte slice".into()); }
        let chunk = self.get(reference.digest)?; reference.verify(&chunk)?;
        Ok(chunk.bytes[usize::try_from(start)?..usize::try_from(end)?].to_vec())
    }
    pub fn verify_closure(&self, include_replay: bool, cancel: &AtomicBool) -> Result<closure::Materialization> {
        closure::plan(self, &self.manifest.manifest.required_roots(include_replay), closure::Limits {
            chunks: self.limits.directory_entries, bytes: self.limits.closure_bytes, include_replay,
            memory_bytes:self.limits.live_decode_bytes.saturating_sub((self.directory.len()as u64).saturating_mul(256).saturating_add(4096)),..closure::Limits::default()
        }, cancel)
    }
    /// Opaque unknown kinds may be verified and copied without claiming that
    /// their contracts or executable closure are understood by this runtime.
    pub fn copy_opaque(&self, digest: Digest, sink: &mut impl ChunkWrite) -> Result<Digest> {
        let chunk = self.get(digest)?; sink.put(chunk.kind, &chunk.bytes)
    }
}
impl ChunkRead for Reader {
    fn get(&self, digest: Digest) -> Result<Chunk> {
        let location = *self.directory.get(&digest).ok_or_else(|| format!("E_UNAVAILABLE: native chunk {digest}"))?;
        let mut file = self.file.lock().map_err(|_| "E_INTERNAL: native reader mutex")?;
        record(&mut *file, digest, location, self.commit.locator_offset, self.limits, false)
    }
    fn get_bounded(&self,digest:Digest,memory:u64,cancel:&AtomicBool)->Result<Chunk>{Reader::get_bounded(self,digest,memory,cancel)}
}

struct BoundedBytes { bytes: Vec<u8>, limit: usize }
impl Write for BoundedBytes {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        if self.bytes.len().checked_add(bytes.len()).is_none_or(|n| n > self.limit) {
            return Err(std::io::Error::other("E_LIMIT: compressed record bytes"));
        }
        self.bytes.try_reserve(bytes.len()).map_err(std::io::Error::other)?;
        self.bytes.extend_from_slice(bytes); Ok(bytes.len())
    }
    fn flush(&mut self) -> std::io::Result<()> { Ok(()) }
}

pub struct Writer {
    file: Mutex<Backing>,
    limits: ReadLimits,
    directory: BTreeMap<Digest, Location>,
    previous: Option<Commit>,
    head: Option<SignedManifest>,
    logical_parent: Option<Digest>,
    end: u64,
    stage_start: u64,
    opening_reserved_bytes:u64,
    publication_uncertain: bool,
    admitted_indexes:BTreeMap<String,super::merkle::Verification>,
}
impl Writer {
    /// Appending/branch recovery shares the original opening grant, including
    /// every physical or retained logical parent examined under the lock.
    pub fn append_metered(path:impl AsRef<Path>,limits:ReadLimits,expected:Digest,logical_parent:Option<Digest>,
        authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Self>{
        let grant=Some((maximum_read,cancel));
        Ok(if let Some(parent)=logical_parent{Self::append_branch_granted_metered(path,limits,expected,parent,&authorize,grant,charge)?.0}
            else{Self::append_granted_metered(path,limits,expected,&authorize,grant,charge)?.0})
    }
    pub fn create(path:impl AsRef<Path>,limits:ReadLimits)->Result<Self>{
        let cancel=AtomicBool::new(false);
        Self::create_metered(path,limits,&StorageGrant::new(u64::MAX,&cancel,&|_,_|Ok(())))
    }
    /// Create only a fresh target. The staging owner remains responsible for
    /// failed private files; never unlink a pathname which may be retargeted.
    pub(crate) fn create_metered(path:impl AsRef<Path>,limits:ReadLimits,storage:&StorageGrant<'_>)->Result<Self>{
        limits.validate()?;storage.check()?;storage.extent(0,HEADER_BYTES)?;
        let mut file=OpenOptions::new().read(true).write(true).create_new(true).open(path)?;
        fs2::FileExt::try_lock_exclusive(&file)?;
        write_physical(&mut file,&header_bytes(),StoragePart::FileHeader,storage,None)?;
        file.sync_all()?;
        Ok(Self{file:Mutex::new(Backing::physical(file)),limits,directory:BTreeMap::new(),previous:None,head:None,
            logical_parent:None,end:HEADER_BYTES,stage_start:HEADER_BYTES,opening_reserved_bytes:0,publication_uncertain:false,admitted_indexes:BTreeMap::new()})
    }
    pub fn append(path: impl AsRef<Path>, limits: ReadLimits, expected: Digest, authorize: impl Fn(&SignedManifest) -> Result<()>) -> Result<Self> {
        Ok(Self::append_granted(path,limits,expected,&authorize,None)?.0)
    }
    pub fn append_bounded(path:impl AsRef<Path>,limits:ReadLimits,expected:Digest,authorize:impl Fn(&SignedManifest)->Result<()>,
        maximum_read:u64,cancel:&AtomicBool)->Result<(Self,u64)>{
        Self::append_granted(path,limits,expected,&authorize,Some((maximum_read,cancel)))
    }
    fn append_granted(path:impl AsRef<Path>,limits:ReadLimits,expected:Digest,authorize:&dyn Fn(&SignedManifest)->Result<()>,
        grant:Option<(u64,&AtomicBool)>)->Result<(Self,u64)>{
        Self::append_granted_metered(path,limits,expected,authorize,grant,&|_,_|Ok(()))
    }
    fn append_granted_metered(path:impl AsRef<Path>,limits:ReadLimits,expected:Digest,authorize:&dyn Fn(&SignedManifest)->Result<()>,
        grant:Option<(u64,&AtomicBool)>,charge:&OpeningDebit<'_>)->Result<(Self,u64)>{
        limits.validate()?;
        let file = OpenOptions::new().read(true).write(true).open(path)?;
        fs2::FileExt::try_lock_exclusive(&file)?;
        let file=Backing::physical(file);
        let reader = Reader::from_backing_metered(file.fork(), limits, authorize, AuthorityState::Authorized, None,grant,charge)?;
        if reader.revision != expected { return Err("E_CONFLICT: native append head differs".into()); }
        let end = file.len()?;
        let observed=reader.recovery.metadata_read_bytes;
        let admitted_indexes=reader.admitted_indexes.into_inner().map_err(|_|"E_INTERNAL: appended semantic admission")?;
        Ok((Self { file: Mutex::new(file), limits, directory: reader.directory, previous: Some(reader.commit), head: Some(reader.manifest), logical_parent:None, end, stage_start: end, opening_reserved_bytes:reader.recovery.metadata_reserved_bytes,
            publication_uncertain: false,admitted_indexes },observed))
    }
    /// Validate one private child without copying unchanged media, parameters
    /// or history. Every borrowed prefix read still uses the real pinned
    /// bytes and ordinary hash/framing checks. The suffix has no public path
    /// and can never overwrite its source, even on cleanup or failed writes.
    pub fn private_append(source:Arc<Reader>,temporary_directory:&Path,limits:ReadLimits,
        authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool)->Result<Self>{
        Self::private_append_metered(source,temporary_directory,limits,authorize,cancel,&|_,_|Ok(()))
    }
    pub fn private_append_metered(source:Arc<Reader>,temporary_directory:&Path,limits:ReadLimits,
        authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Self>{
        limits.validate()?;
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: private append admission".into());}
        if source.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: private append requires an authorized exact source".into());}
        authorize(source.manifest())?;
        if source.directory.len()>limits.directory_entries||source.resident_bytes()?>limits.live_decode_bytes/2{
            return Err("E_RESOURCE_EXHAUSTED: private append actual directory and manifest copy".into());
        }
        charge(source.resident_bytes()?.div_ceil(16)+1,0)?;
        let tail=tempfile::tempfile_in(temporary_directory)?;fs2::FileExt::try_lock_exclusive(&tail)?;
        let end=source.commit.committed_end;
        let directory=source.directory.clone();let previous=Some(source.commit.clone());let head=Some(source.manifest.clone());
        let admitted_indexes=source.admitted_indexes.lock().map_err(|_|"E_INTERNAL: private semantic admission")?.clone();
        let file=Backing::private(source,tail)?;
        Ok(Self{file:Mutex::new(file),limits,directory,previous,head,logical_parent:None,end,stage_start:end,opening_reserved_bytes:0,publication_uncertain:false,admitted_indexes})
    }
    /// Reopen the actual private footer/locator/manifest through exactly the
    /// same parser as a physical file. A private suffix is never delivered as
    /// an independent Asterion file; publication reconstructs the exact signed
    /// revision against the canonical source under its normal writer lock.
    pub fn into_private_reader(self,authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool)->Result<Reader>{
        self.into_private_reader_metered(authorize,maximum_read,cancel,&|_,_|Ok(()))
    }
    pub fn into_private_reader_metered(self,authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool,
        charge:&OpeningDebit<'_>)->Result<Reader>{
        if self.publication_uncertain||self.head.is_none(){return Err("E_RECOVERY: private footer is not complete".into());}
        let file=self.file.into_inner().map_err(|_|"E_INTERNAL: private append byte ownership")?;
        if !file.is_private(){return Err("E_SCOPE: private reader requires a private append".into());}
        // The serialized locator replaces the writer's mutable map. Release
        // that map before decoding the reader's verified one.
        drop(self.directory);drop(self.head);drop(self.previous);
        Reader::from_backing_metered(file,self.limits,&authorize,AuthorityState::Authorized,None,Some((maximum_read,cancel)),charge)
    }
    /// Conservative retained locator allocation. The signed manifest's actual
    /// owned fields are admitted by the caller when it constructs that root.
    pub fn directory_resident_bytes(&self)->Result<u64>{(self.directory.len()as u64).checked_mul(256).and_then(|bytes|bytes.checked_add(4096)).ok_or_else(||"E_LIMIT: writer locator memory".into())}
    pub(crate) fn inherit_semantic_admission(&mut self,source:&Reader)->Result<()>{
        let head=self.head.as_ref().ok_or("E_SCOPE: no committed parent for incremental index admission")?;
        if head.manifest.namespace!=source.manifest.manifest.namespace||head.manifest.genesis!=source.manifest.manifest.genesis{
            return Err("E_SCOPE: writer semantic admission authority".into());
        }
        self.admitted_indexes=source.admitted_indexes.lock().map_err(|_|"E_INTERNAL: writer semantic admission")?.clone();Ok(())
    }
    /// Host-only candidate staging for a coherently published head vector.
    /// `expected_storage_head` guards the physical append under its writer lock;
    /// `logical_parent` must be an authenticated retained revision of the same
    /// namespace/genesis. The footer still follows physical storage history.
    /// This does not publish an external head vector or authorize file code to
    /// choose a different parent. Ordinary `append` remains strictly linear.
    pub fn append_branch(path:impl AsRef<Path>,limits:ReadLimits,expected_storage_head:Digest,logical_parent:Digest,
        authorize:impl Fn(&SignedManifest)->Result<()>)->Result<Self>{
        Ok(Self::append_branch_granted(path,limits,expected_storage_head,logical_parent,&authorize,None)?.0)
    }
    pub fn append_branch_bounded(path:impl AsRef<Path>,limits:ReadLimits,expected_storage_head:Digest,logical_parent:Digest,
        authorize:impl Fn(&SignedManifest)->Result<()>,maximum_read:u64,cancel:&AtomicBool)->Result<(Self,u64)>{
        Self::append_branch_granted(path,limits,expected_storage_head,logical_parent,&authorize,Some((maximum_read,cancel)))
    }
    fn append_branch_granted(path:impl AsRef<Path>,limits:ReadLimits,expected_storage_head:Digest,logical_parent:Digest,
        authorize:&dyn Fn(&SignedManifest)->Result<()>,grant:Option<(u64,&AtomicBool)>)->Result<(Self,u64)>{
        Self::append_branch_granted_metered(path,limits,expected_storage_head,logical_parent,authorize,grant,&|_,_|Ok(()))
    }
    fn append_branch_granted_metered(path:impl AsRef<Path>,limits:ReadLimits,expected_storage_head:Digest,logical_parent:Digest,
        authorize:&dyn Fn(&SignedManifest)->Result<()>,grant:Option<(u64,&AtomicBool)>,charge:&OpeningDebit<'_>)->Result<(Self,u64)>{
        let(mut writer,mut observed)=Self::append_granted_metered(path,limits,expected_storage_head,authorize,grant,charge)?;
        let clone=writer.file.lock().map_err(|_|"E_INTERNAL: native writer mutex")?.fork();
        let remaining=grant.map(|(maximum,cancel)|
            (maximum.saturating_sub(writer.opening_reserved_bytes),cancel));
        let storage=writer.head.as_ref().ok_or("E_CONTAINER: branch storage head absent")?;
        let work=|units|charge(units,0);
        let retained=writer.directory_resident_bytes()?.checked_add(storage.workspace_bytes(limits.live_decode_bytes,&work)?)
            .ok_or("E_LIMIT: retained branch storage state")?;
        let mut scoped=limits;scoped.live_decode_bytes=limits.live_decode_bytes.checked_sub(retained)
            .ok_or("E_RESOURCE_EXHAUSTED: branch parent alongside retained writer state")?;
        let parent=Reader::from_backing_metered(clone,scoped,authorize,AuthorityState::Authorized,Some(logical_parent),remaining,charge)?;
        observed=observed.checked_add(parent.recovery.metadata_read_bytes).ok_or("E_LIMIT: actual branch opening reads")?;
        writer.opening_reserved_bytes=writer.opening_reserved_bytes.checked_add(parent.recovery.metadata_reserved_bytes)
            .ok_or("E_LIMIT: reserved branch opening reads")?;
        if parent.manifest.manifest.namespace!=storage.manifest.namespace||parent.manifest.manifest.genesis!=storage.manifest.genesis{
            return Err("E_IDENTITY: branch parent changes namespace genesis".into());
        }
        // An older retained locator can contain chunks omitted by a compacted
        // later locator. Preflight map growth while both indexes are live,
        // without collecting either into a duplicate vector.
        let mut missing=0usize;
        for(digest,location)in &parent.directory{
            charge(256,0)?;
            if let Some(existing)=writer.directory.get(digest){
                if existing.kind!=location.kind||existing.raw_bytes!=location.raw_bytes{return Err("E_INTEGRITY: retained branch chunk identity".into());}
            }else{
                missing=missing.checked_add(1).ok_or("E_LIMIT: branch locator entry count")?;
            }
        }
        if writer.directory.len().checked_add(missing).is_none_or(|n|n>limits.directory_entries){
            return Err("E_LIMIT: retained branch locator entries".into());
        }
        let growth=(missing as u64).checked_mul(256).ok_or("E_LIMIT: retained branch locator growth")?;
        if parent.resident_bytes()?.checked_add(growth).is_none_or(|n|n>scoped.live_decode_bytes){
            return Err("E_RESOURCE_EXHAUSTED: simultaneously retained branch locators".into());
        }
        for(digest,location)in parent.directory{
            charge(256,0)?;
            writer.directory.entry(digest).or_insert(location);
        }
        writer.logical_parent=Some(logical_parent);Ok((writer,observed))
    }
    pub fn staged_bytes(&self) -> u64 { self.end - self.stage_start }
    pub fn head(&self) -> Option<&SignedManifest> { self.head.as_ref() }
    #[cfg(test)]
    fn write_record(&mut self,kind:ChunkKind,bytes:&[u8],codec:Codec,is_locator:bool)->Result<(Digest,Location)>{
        let cancel=AtomicBool::new(false);
        self.write_record_with_storage(kind,bytes,codec,is_locator,&StorageGrant::new(u64::MAX,&cancel,&|_,_|Ok(())))
    }
    fn write_record_with_storage(&mut self,kind:ChunkKind,bytes:&[u8],codec:Codec,is_locator:bool,
        storage:&StorageGrant<'_>)->Result<(Digest,Location)>{
        if self.publication_uncertain { return Err("E_RECOVERY: reopen the writer after an interrupted publication".into()); }
        storage.check()?;
        storage.extent(self.end,RECORD_BYTES)?;
        let raw_limit = if is_locator { self.limits.directory_bytes } else { self.limits.raw_record_bytes };
        if bytes.len() as u64 > raw_limit { return Err("E_LIMIT: native raw record bytes".into()); }
        if is_locator && codec != Codec::Raw { return Err("E_CONTAINER: locator must use raw codec".into()); }
        let digest = Digest::chunk(kind, bytes);
        let stored_limit = if is_locator { self.limits.directory_bytes } else { self.limits.stored_record_bytes };
        let compressed = match codec {
            Codec::Raw => None,
            // An internal writer choice, not a new on-disk codec. Retain
            // raw when exact compression is unhelpful, unsupported or does
            // not fit actual workspace. The semantic digest is unchanged.
            Codec::AdaptiveZstd(level) => {
                let saving=4096usize.max(bytes.len()/32);
                let cap=bytes.len().saturating_sub(saving).min(usize::try_from(stored_limit)?);
                let log=(usize::BITS-(bytes.len().saturating_sub(1)).leading_zeros()).clamp(10,20)
                    .min(self.limits.zstd_window_log);
                let workspace=(bytes.len()as u64).checked_add(cap as u64)
                    .and_then(|n|n.checked_add((1u64<<log)*4)).and_then(|n|n.checked_add(1<<20));
                if cap==0||!(-7..=22).contains(&level)||workspace.is_none_or(|n|n>self.limits.live_decode_bytes){None}
                else{
                    let attempt=(||->Result<Vec<u8>>{
                        let mut payload=Vec::new();payload.try_reserve_exact(cap)?;
                        let output=BoundedBytes{bytes:payload,limit:cap};
                        let mut encoder=zstd::stream::write::Encoder::new(output,level)?;
                        encoder.window_log(log)?;encoder.include_checksum(true)?;
                        for part in bytes.chunks(65536){storage.check()?;encoder.write_all(part)?;}
                        Ok(encoder.finish()?.bytes)
                    })();
                    storage.check()?;
                    attempt.ok().filter(|v|!v.is_empty()&&v.len()<=cap)
                }
            },
            Codec::Zstd(level) => {
                if !(-7..=22).contains(&level) { return Err("E_CONTAINER: Zstandard level".into()); }
                if (bytes.len() as u64).checked_add(stored_limit).and_then(|n| n.checked_add(1u64 << self.limits.zstd_window_log))
                    .is_none_or(|n| n > self.limits.live_decode_bytes) { return Err("E_LIMIT: compression working set".into()); }
                let output = BoundedBytes { bytes: Vec::new(), limit: usize::try_from(stored_limit)? };
                let mut encoder = zstd::stream::write::Encoder::new(output, level)?;
                encoder.window_log(self.limits.zstd_window_log)?;
                encoder.include_checksum(true)?;
                encoder.write_all(bytes)?;
                Some(encoder.finish()?.bytes)
            },
        };
        let stored = compressed.as_deref().unwrap_or(bytes);
        let physical_codec=if matches!(codec,Codec::AdaptiveZstd(_))&&compressed.is_none(){Codec::Raw}else{codec};
        if stored.len() as u64 > stored_limit { return Err("E_LIMIT: native stored record bytes".into()); }
        let length = RECORD_BYTES.checked_add(stored.len() as u64).ok_or("E_LIMIT: native record extent")?;
        let end=storage.extent(self.end,length)?;
        let mut prefix = [0; RECORD_BYTES as usize];
        prefix[..2].copy_from_slice(&kind.0.to_le_bytes()); prefix[2..4].copy_from_slice(&physical_codec.code().to_le_bytes());
        prefix[8..16].copy_from_slice(&(bytes.len() as u64).to_le_bytes()); prefix[16..24].copy_from_slice(&(stored.len() as u64).to_le_bytes()); prefix[24..].copy_from_slice(&digest.0);
        let mut file = self.file.lock().map_err(|_| "E_INTERNAL: native writer mutex")?;
        if file.len()? != self.end { return Err("E_CONFLICT: native physical tail changed under writer".into()); }
        file.seek(SeekFrom::Start(self.end))?;
        write_physical(&mut *file,&prefix,StoragePart::RecordPrefix,storage,None)?;
        write_physical(&mut *file,stored,StoragePart::RecordPayload,storage,None)?;
        let location = Location { offset: self.end, length, kind, raw_bytes: bytes.len() as u64 }; self.end = end;
        Ok((digest, location))
    }
    pub fn put_chunk(&mut self,kind:ChunkKind,bytes:&[u8],codec:Codec)->Result<ChunkRef>{
        let cancel=AtomicBool::new(false);
        self.put_chunk_metered(kind,bytes,codec,&StorageGrant::new(u64::MAX,&cancel,&|_,_|Ok(())))
    }
    /// Preserve duplicate verification, but spend storage only on actual
    /// attempts. Existing chunks do not buy a second physical allocation.
    pub(crate) fn put_chunk_metered(&mut self,kind:ChunkKind,bytes:&[u8],codec:Codec,storage:&StorageGrant<'_>)->Result<ChunkRef>{
        if self.publication_uncertain { return Err("E_RECOVERY: reopen the writer after an interrupted publication".into()); }
        storage.check()?;
        if kind == ChunkKind::LOCATOR { return Err("E_SCOPE: locator is private physical metadata".into()); }
        let digest = Digest::chunk(kind, bytes);
        if let Some(location) = self.directory.get(&digest) {
            if location.kind != kind || location.raw_bytes != bytes.len() as u64 { return Err("E_INTEGRITY: chunk collision".into()); }
            // Existing bytes are verified before they are reused by a new commit.
            let existing = self.get(digest)?;
            if existing.bytes != bytes { return Err("E_INTEGRITY: digest collision".into()); }
            storage.check()?;
            return Ok(ChunkRef { digest, kind, raw_bytes: bytes.len() as u64 });
        }
        if self.directory.len() >= self.limits.directory_entries { return Err("E_LIMIT: native chunk directory".into()); }
        let (_, location) = self.write_record_with_storage(kind,bytes,codec,false,storage)?;
        self.directory.insert(digest, location);
        Ok(ChunkRef { digest, kind, raw_bytes: bytes.len() as u64 })
    }
    /// Cancel only this writer's uncommitted suffix. Already published trailers
    /// and any preexisting torn tail remain untouched. Reopening is safe after
    /// a failed or interrupted write even if this explicit cleanup is omitted.
    pub fn discard_staged(&mut self) -> Result<()> {
        if self.publication_uncertain { return Err("E_RECOVERY: reconcile the footer before discarding a possibly committed revision".into()); }
        let file = self.file.lock().map_err(|_| "E_INTERNAL: native writer mutex")?;
        if file.len()? < self.stage_start { return Err("E_CONFLICT: native tail truncated externally".into()); }
        file.set_len(self.stage_start)?; file.sync_all()?;
        self.directory.retain(|_, entry| entry.offset < self.stage_start);
        self.end = self.stage_start; Ok(())
    }
    /// The caller supplies authority and cancellation policy. Payload/locator
    /// flush precedes the final footer write; only that footer promotes a head.
    pub fn reference(&self,digest:Digest)->Result<ChunkRef>{
        let entry=self.directory.get(&digest).ok_or("E_UNAVAILABLE: native staged chunk")?;
        Ok(ChunkRef{digest,kind:entry.kind,raw_bytes:entry.raw_bytes})
    }
    /// Reserve physical record bytes as well as decoded bytes. This includes
    /// the record envelope and compressed payload even when it expands badly.
    pub fn read_reservation(&self,digest:Digest)->Result<u64>{
        let location=self.directory.get(&digest).ok_or("E_UNAVAILABLE: staged native chunk")?;
        Ok(location.raw_bytes.max(location.length))
    }
    /// End of fully staged records. A short failed write may have left
    /// a non-record suffix, which is deliberately not indexed or reused.
    pub fn physical_bytes(&self)->u64{self.end}
    pub(crate) fn actual_physical_bytes(&self)->Result<u64>{
        Ok(self.file.lock().map_err(|_|"E_INTERNAL: native writer mutex")?.len()?)
    }
    pub(crate) fn require_clean_stage(&self)->Result<()>{
        if self.publication_uncertain{return Err("E_RECOVERY: reconcile the footer before resuming native writes".into());}
        if self.actual_physical_bytes()?!=self.end{return Err("E_RECOVERY: reconcile the partial native storage suffix before resuming writes".into());}
        Ok(())
    }
    pub fn commit(&mut self, manifest: SignedManifest, authorize: impl Fn(&SignedManifest) -> Result<()>, cancel: &AtomicBool) -> Result<Commit> {
        let memory=self.limits.live_decode_bytes;
        self.commit_checked(manifest,authorize,cancel,|_|Ok(memory))
    }
    /// The caller meters every actual semantic/closure/genesis payload read
    /// before it is performed. This does not substitute metadata assertions
    /// for the ordinary complete publication checks.
    pub fn commit_checked(&mut self, manifest:SignedManifest,authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool,
        mut charge:impl FnMut(ChunkRef)->Result<u64>)->Result<Commit>{
        self.commit_metered(manifest,authorize,cancel,|reference,_|charge(reference),&|_|Ok(()))
    }
    pub fn commit_metered(&mut self,manifest:SignedManifest,authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool,
        charge:impl FnMut(ChunkRef,u64)->Result<u64>,work:&dyn Fn(u64)->Result<()>)->Result<Commit>{
        let scratch=self.limits.live_decode_bytes;
        self.commit_metered_with_scratch(manifest,scratch,authorize,cancel,charge,work)
    }
    /// `scratch` is the caller's free memory after reserving the existing
    /// locator. It still includes the old and candidate manifest objects,
    /// validation/codec workspace and any staged locator growth.
    pub(crate) fn commit_metered_with_scratch(&mut self,manifest:SignedManifest,scratch:u64,
        authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool,
        charge:impl FnMut(ChunkRef,u64)->Result<u64>,work:&dyn Fn(u64)->Result<()>)->Result<Commit>{
        self.commit_metered_with_storage(manifest,scratch,authorize,cancel,charge,work,
            &StorageGrant::new(u64::MAX,cancel,&|_,_|Ok(())))
    }
    /// Meter attempted payload/locator/footer writes independently of the
    /// read/work and scratch grants. Successful durable publication still
    /// means the exact footer was written and synced, never merely charged.
    pub(crate) fn commit_metered_with_storage(&mut self,manifest:SignedManifest,scratch:u64,
        authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool,
        charge:impl FnMut(ChunkRef,u64)->Result<u64>,work:&dyn Fn(u64)->Result<()>,storage:&StorageGrant<'_>)->Result<Commit>{
        if self.publication_uncertain { return Err("E_RECOVERY: reopen the writer after an interrupted publication".into()); }
        let debit=|part,bytes|storage.reserve(part,bytes);
        let promotion=StorageGrant::new(storage.maximum_end,cancel,&debit);
        promotion.check()?;storage.check()?;
        let directory_memory=self.directory_resident_bytes()?;
        let total_memory=self.limits.live_decode_bytes.min(directory_memory.saturating_add(scratch));
        let (old_memory,manifest_memory)={
            let available=total_memory.checked_sub(directory_memory)
                .ok_or("E_RESOURCE_EXHAUSTED: publication retained locator")?;
            let old=self.head.as_ref().map(|previous|previous.workspace_bytes(available,work)).transpose()?.unwrap_or(0);
            let remaining=available.checked_sub(old).ok_or("E_RESOURCE_EXHAUSTED: publication prior manifest and locator")?;
            let new=manifest.workspace_bytes(remaining/4,work)?;
            (old,new)
        };
        let typed_manifests=old_memory.checked_add(manifest_memory).ok_or("E_LIMIT: simultaneously live publication manifests")?;
        let validation_memory=total_memory.checked_sub(typed_manifests)
            .and_then(|n|n.checked_sub(directory_memory)).ok_or("E_RESOURCE_EXHAUSTED: publication validation memory")?;
        manifest.verify_origin_metered(work)?; authorize(&manifest)?;
        if let Some(previous)=&self.head{
            let parent=match self.logical_parent{Some(pinned)=>pinned,None=>previous.manifest.digest_metered(work)?};
            if manifest.manifest.namespace!=previous.manifest.namespace||manifest.manifest.genesis!=previous.manifest.genesis||
                !manifest.manifest.parents.contains(&parent){
                return Err("E_CONFLICT: revision does not extend expected namespace head".into());
            }
        }
        let checked=CheckedWriterRead{writer:self,charge:RefCell::new(charge),cancel,work,memory:validation_memory};
        let genesis_chunk=checked.get(manifest.manifest.genesis)?;
        if genesis_chunk.kind!=ChunkKind::AUTHORITY{return Err("E_AUTHORITY: genesis type".into());}
        if Genesis::from_bytes_metered(&genesis_chunk.bytes,work)?.namespace!=manifest.manifest.namespace{return Err("E_AUTHORITY: genesis namespace".into());}
        drop(genesis_chunk);
        // Only typed roles previously admitted by Reader::verify_semantic_index
        // can enter this cache. Hold their small cloned summaries alongside
        // subsequent walk state instead of replenishing the full writer grant.
        let index_memory=validation_memory.checked_sub(4096).ok_or("E_RESOURCE_EXHAUSTED: publication index proof workspace")?;
        let mut admitted=BTreeMap::new();
        for(table,root)in &manifest.manifest.semantic_roots{
            work(256)?;
            let map=super::merkle::MerkleMap{root:Some(*root)};
            if let Some(previous)=self.admitted_indexes.get(table){
                let proof=map.verify_delta(&checked,previous,self.limits.directory_entries,usize::try_from(index_memory)?,cancel,
                    &|key|semantic_key(manifest.manifest.namespace,key))?;
                admitted.insert(table.clone(),proof);
            }else{
                // Generic construction verifies structure, not the stronger
                // typed domain. Both forms use the live publication remainder.
                map.verify_bounded(&checked,self.limits.directory_entries,usize::try_from(index_memory)?,cancel)?;
            }
        }
        // The root set is itself retained alongside the closure traversal's
        // clone and frontier. Its fieldwise count is bounded before allocation.
        let roots_upper=[manifest.manifest.owned_roots.len(),manifest.manifest.semantic_roots.len(),
            manifest.manifest.evidence_roots.len(),manifest.manifest.validation_receipts.len(),
            manifest.manifest.exports.len(),manifest.manifest.exports.len(),manifest.manifest.dependencies.len(),3]
            .into_iter().try_fold(0u64,|sum,n|sum.checked_add(n as u64).ok_or("E_LIMIT: publication roots count"))?;
        let roots_memory=roots_upper.checked_mul(256).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: publication roots workspace")?;
        let closure_memory=index_memory.checked_sub(roots_memory).ok_or("E_RESOURCE_EXHAUSTED: publication closure and roots workspace")?;
        work(roots_memory)?;
        let roots=manifest.manifest.required_roots(false);
        closure::plan_metered(&checked,&roots,closure::Limits{
            chunks:self.limits.directory_entries,bytes:self.limits.closure_bytes,memory_bytes:closure_memory,..closure::Limits::default()
        },cancel,work)?;
        drop(roots);
        let signed_bytes=manifest.bytes_metered(work)?;
        work((signed_bytes.len()as u64).checked_mul(4).and_then(|n|n.checked_add((self.directory.len()as u64).checked_mul(1024)?))
            .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: native publication encoding work")?)?;
        let manifest_digest=Digest::chunk(ChunkKind::MANIFEST,&signed_bytes);
        let existing=self.directory.contains_key(&manifest_digest);
        if existing{
            let memory=index_memory.checked_sub(signed_bytes.capacity()as u64)
                .ok_or("E_RESOURCE_EXHAUSTED: retained signed encoding and manifest reuse")?;
            let retained=checked.get_bounded(manifest_digest,memory,cancel)?;
            if retained.kind!=ChunkKind::MANIFEST||retained.bytes!=signed_bytes{return Err("E_INTEGRITY: staged manifest identity".into());}
        }
        drop(checked);
        if !existing{
            // The grant still includes the existing map; explicitly reserve
            // the new manifest entry before changing storage.
            if self.directory.len()>=self.limits.directory_entries||
                (signed_bytes.capacity()as u64).checked_add(256).is_none_or(|n|n>index_memory){
                return Err("E_RESOURCE_EXHAUSTED: publication manifest locator growth".into());
            }
            let (_,location)=self.write_record_with_storage(ChunkKind::MANIFEST,&signed_bytes,Codec::Raw,false,&promotion)?;
            self.directory.insert(manifest_digest,location);
        }
        drop(signed_bytes);
        let mut locator_limits=self.limits;locator_limits.live_decode_bytes=total_memory.checked_sub(typed_manifests)
            .and_then(|n|n.checked_sub(4096)).ok_or("E_RESOURCE_EXHAUSTED: publication locator encoding workspace")?;
        let locator_bytes=locator_bytes(&self.directory,locator_limits)?;
        let (locator_digest,location)=self.write_record_with_storage(ChunkKind::LOCATOR,&locator_bytes,Codec::Raw,true,&promotion)?;
        drop(locator_bytes);
        let commit = Commit { trailer_offset: self.end, locator_offset: location.offset, locator_length: location.length, locator_digest,
            manifest_digest, previous_trailer: self.previous.as_ref().map(|c| c.trailer_offset),
            committed_end: promotion.extent(self.end,TRAILER_BYTES)? };
        let mut file = self.file.lock().map_err(|_| "E_INTERNAL: native writer mutex")?;
        if file.len()? != self.end { return Err("E_CONFLICT: native staged tail changed".into()); }
        file.sync_all()?;
        if cancel.load(Ordering::Acquire) { return Err("E_CANCELLED: native publication promotion revoked".into()); }
        // Recheck authorizer after expensive closure validation: a revoked
        // publication grant cannot be promoted just because it was once valid.
        authorize(&manifest)?;
        file.seek(SeekFrom::Start(commit.trailer_offset))?;
        write_physical(&mut *file,&footer_bytes(&commit),StoragePart::CommitFooter,&promotion,Some(&mut self.publication_uncertain))?;
        file.sync_all()?;
        self.end = commit.committed_end; self.stage_start = self.end; self.previous = Some(commit.clone()); self.head = Some(manifest);self.logical_parent=None;
        self.publication_uncertain = false;
        self.admitted_indexes=admitted;
        Ok(commit)
    }
    pub fn materialize(source: &Reader, destination: impl AsRef<Path>, limits: ReadLimits, include_replay: bool,
        authorize: impl Fn(&SignedManifest) -> Result<()>, cancel: &AtomicBool) -> Result<Commit> {
        Self::materialize_checked(source,source,destination,limits,closure::Limits{
            chunks:limits.directory_entries,bytes:limits.closure_bytes,include_replay,
            memory_bytes:limits.live_decode_bytes.saturating_sub(source.resident_bytes()?),..closure::Limits::default()
        },authorize,cancel)
    }
    /// Materialize an independently owned revision through the caller's exact
    /// read grant. Both closure discovery and payload copying use `checked`;
    /// a cached locator or a previous verification never bypasses that grant.
    /// The caller reserves the already-live source Reader separately. This
    /// operation creates a destination and never replaces an existing file.
    pub fn materialize_checked(source:&Reader,checked:&impl ChunkRead,destination:impl AsRef<Path>,
        mut limits:ReadLimits,mut closure_limits:closure::Limits,
        authorize:impl Fn(&SignedManifest)->Result<()>,cancel:&AtomicBool)->Result<Commit>{
        limits.validate()?;
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native materialization".into());}
        authorize(source.manifest())?;
        closure_limits.chunks=closure_limits.chunks.min(limits.directory_entries);
        closure_limits.bytes=closure_limits.bytes.min(limits.closure_bytes);
        closure_limits.memory_bytes=closure_limits.memory_bytes.min(limits.live_decode_bytes);
        limits.live_decode_bytes=closure_limits.memory_bytes;
        let plan=closure::plan(checked,&source.manifest.manifest.required_roots(closure_limits.include_replay),closure_limits,cancel)?;
        let retained=(plan.roots.len()as u64).checked_mul(160).and_then(|n|n.checked_add((plan.chunks.len()as u64).checked_mul(256)?))
            .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: retained materialization plan")?;
        let path = destination.as_ref();
        if path.exists() { return Err("E_COLLISION: native materialization destination exists".into()); }
        let parent = path.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let staging = tempfile::NamedTempFile::new_in(parent)?;
        // create_new is kept for ordinary writers. Export owns this already
        // created temporary file and initializes it under the same lock.
        let mut file = staging.reopen()?; fs2::FileExt::try_lock_exclusive(&file)?;
        file.write_all(&header_bytes())?; file.sync_all()?;
        let mut sink = Self { file: Mutex::new(Backing::physical(file)), limits, directory: BTreeMap::new(), previous: None, head: None, logical_parent:None, end: HEADER_BYTES, stage_start: HEADER_BYTES, opening_reserved_bytes:0,publication_uncertain: false,admitted_indexes:BTreeMap::new() };
        for(digest,reference)in &plan.chunks{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: materialization promotion revoked".into());}
            let metadata=retained.checked_add((sink.directory.len()as u64).checked_mul(256).ok_or("E_LIMIT: materialized locator extent")?).ok_or("E_LIMIT: materialization metadata")?;
            let memory=closure_limits.memory_bytes.checked_sub(metadata).ok_or("E_LIMIT: materialization live memory")?;
            let chunk=checked.get_bounded(*digest,memory,cancel)?;reference.verify(&chunk)?;
            // A raw write retains its source bytes and hashes them in place;
            // no encoded payload copy or unbounded compression scratch exists.
            if sink.put(chunk.kind,&chunk.bytes)?!=*digest{return Err("E_INTEGRITY: materialization sink changed identity".into());}
        }
        drop(plan);
        let commit = sink.commit(source.manifest().clone(), &authorize, cancel)?;
        drop(sink);
        if cancel.load(Ordering::Acquire) { return Err("E_CANCELLED: native export promotion revoked".into()); }
        staging.persist_noclobber(path)?;
        crate::operative::durable::sync_directory(parent)?;
        Ok(commit)
    }
}
impl Writer{
    /// Physical selected read from the immutable, fully staged ranges. A
    /// duplicate put can verify it without assigning another write debit.
    pub(crate) fn get_metered(&self,digest:Digest,memory:u64,cancel:&AtomicBool,charge:&OpeningDebit<'_>)->Result<Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native staged record".into());}
        let location=*self.directory.get(&digest).ok_or("E_UNAVAILABLE: staged native chunk")?;
        if location.kind==ChunkKind::MERKLE&&location.raw_bytes>16<<10{
            return Err("E_MERKLE: encoded node exceeds native bounds".into());
        }
        let mut limits=self.limits;limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: native writer mutex")?;
        let debit=|work,bytes|{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native staged record".into());}
            charge(work,bytes)
        };
        let mut source=MeteredPhysicalRead{file:&mut *file,read:0,reserved:0,maximum:u64::MAX,cancel,charge:&debit};
        record_metered(&mut source,digest,location,self.end,limits,false,&|work|debit(work,0))
    }
}
impl Writer{
    fn get_bounded_metered(&self,digest:Digest,memory:u64,cancel:&AtomicBool,work:&dyn Fn(u64)->Result<()>)->Result<Chunk>{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: staged bounded read".into());}
        let location=*self.directory.get(&digest).ok_or("E_UNAVAILABLE: staged native chunk")?;
        let mut limits=self.limits;limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        let mut file=self.file.lock().map_err(|_|"E_INTERNAL: native writer mutex")?;
        let chunk=record_metered(&mut *file,digest,location,self.end,limits,false,work)?;
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: staged bounded read".into());}Ok(chunk)
    }
}
impl ChunkRead for Writer {
    fn get(&self, digest: Digest) -> Result<Chunk> {
        let location = *self.directory.get(&digest).ok_or_else(|| format!("E_UNAVAILABLE: native staged chunk {digest}"))?;
        let mut file = self.file.lock().map_err(|_| "E_INTERNAL: native writer mutex")?;
        record(&mut *file, digest, location, self.end, self.limits, false)
    }
    fn get_bounded(&self,digest:Digest,memory:u64,cancel:&AtomicBool)->Result<Chunk>{
        self.get_bounded_metered(digest,memory,cancel,&|_|Ok(()))
    }
}
impl ChunkWrite for Writer {
    fn put(&mut self, kind: ChunkKind, bytes: &[u8]) -> Result<Digest> { Ok(self.put_chunk(kind, bytes, Codec::Raw)?.digest) }
}

/// Verify only explicitly requested native regions/chunks. Dead role selection
/// does not touch unselected media, parameter tensors or independent files.
/// The legacy byte allowance limits returned raw bytes, while the Reader's
/// own live limit also caps the actual retained result and decode workspace.
pub fn selective_read(reader:&Reader,references:&BTreeSet<Digest>,byte_budget:u64,cancel:&AtomicBool)->Result<BTreeMap<Digest,Chunk>>{
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: selective consumption".into());}
    if references.is_empty(){return Ok(BTreeMap::new());}
    let selectors=(references.len()as u64).checked_mul(192).and_then(|n|n.checked_add(1024))
        .ok_or("E_LIMIT: selective reference inventory workspace")?;
    let scratch=reader.limits.live_decode_bytes.checked_sub(reader.resident_bytes()?).and_then(|n|n.checked_sub(selectors))
        .ok_or("E_RESOURCE_EXHAUSTED: selective retained Reader and reference inventory")?;
    selective_read_metered(reader,references,byte_budget,scratch,cancel,&|_,_|Ok(()))
}

/// A whole-result selection grant. `scratch` excludes caller-owned Reader
/// and selector state; it includes the retained map, all previously returned
/// buffers, and the next simultaneously decoded record. The raw-output
/// allowance is independent of the shared work/physical-read debit.
pub fn selective_read_metered(reader:&Reader,references:&BTreeSet<Digest>,byte_budget:u64,scratch:u64,cancel:&AtomicBool,
    charge:&OpeningDebit<'_>)->Result<BTreeMap<Digest,Chunk>>{
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: selective consumption".into());}
    if references.is_empty(){return Ok(BTreeMap::new());}
    if references.len()>reader.limits.directory_entries{return Err("E_LIMIT: selective result entries".into());}
    let maximum=scratch.min(reader.limits.live_decode_bytes);
    let map_memory=(references.len()as u64).checked_mul(256).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: selective accumulated result locator")?;
    let buffer_budget=maximum.checked_sub(map_memory).ok_or("E_RESOURCE_EXHAUSTED: selective result metadata")?;
    let mut declared_raw=0u64;
    for digest in references{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: selective consumption".into());}
        charge(1,0)?;
        declared_raw=declared_raw.checked_add(reader.reference(*digest)?.raw_bytes)
            .filter(|n|*n<=byte_budget).ok_or("E_LIMIT: selective native byte budget")?;
    }
    if declared_raw>buffer_budget{return Err("E_RESOURCE_EXHAUSTED: simultaneous selective output buffers".into());}
    let mut retained=map_memory;
    let mut output=BTreeMap::new();
    for digest in references{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: selective consumption".into());}
        let available=maximum.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: selective decode workspace")?;
        let chunk=reader.get_metered(*digest,available,cancel,charge)?;
        retained=retained.checked_add(chunk.bytes.capacity()as u64).filter(|n|*n<=maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: actual selective output buffer retention")?;
        output.insert(*digest,chunk);
    }
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: selective consumption".into());}
    Ok(output)
}

#[cfg(test)]
mod imported_index_tests{
    use super::*;
    use crate::neutral::{cbor,identity::{AuthorityScope,NamespaceId,RevisionManifest,TrustedKeys},merkle::MerkleMap};
    #[test]
    fn adaptive_numeric_codec_preserves_exact_bytes_with_small_decode_workspace()->Result<()>{
        let root=tempfile::tempdir()?;let path=root.path().join("adaptive.asterion");let cancel=AtomicBool::new(false);
        let mut writer=Writer::create(&path,ReadLimits::default())?;
        let mut sparse=vec![0u8;1<<20];sparse[8191]=0x80;*sparse.last_mut().unwrap()=7;
        let start=writer.physical_bytes();
        let saved=writer.put_chunk(ChunkKind::NATIVE,&sparse,Codec::AdaptiveZstd(1))?;
        assert_eq!(saved.digest,Digest::chunk(ChunkKind::NATIVE,&sparse));
        assert!(writer.physical_bytes()-start<(sparse.len()as u64)/4);
        assert_eq!(writer.get_bounded(saved.digest,4<<20,&cancel)?.bytes,sparse);
        let mut state=0x8b728bf245bda6e1u64;
        let dense=(0..1<<20).map(|_|{state^=state<<13;state^=state>>7;state^=state<<17;state as u8}).collect::<Vec<_>>();
        let before=writer.physical_bytes();let raw=writer.put_chunk(ChunkKind::NATIVE,&dense,Codec::AdaptiveZstd(1))?;
        assert_eq!(writer.physical_bytes()-before,dense.len()as u64+RECORD_BYTES);
        assert_eq!(writer.get_bounded(raw.digest,4<<20,&cancel)?.bytes,dense);
        Ok(())
    }
    #[test]
    fn a_valid_origin_signature_cannot_certify_false_avl_absence()->Result<()>{
        // Emulate an external author that signs malformed index metadata. The
        // normal Writer::commit deliberately rejects this tree, so this future
        // adversarial fixture writes its valid physical envelope explicitly.
        let directory=tempfile::tempdir()?;let path=directory.path().join("malformed-index.asterion");let cancel=AtomicBool::new(false);
        let key=ed25519_dalek::SigningKey::from_bytes(&[83;32]);let mut id=[83;16];id[6]=0x43;id[8]=0x83;let namespace=NamespaceId(id);
        let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let limits=ReadLimits::default();let mut writer=Writer::create(&path,limits)?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"deferred-adversarial-index",&key)?.bytes()?)?;
        let payload=writer.put(ChunkKind::NATIVE,b"actual omitted value")?;
        let semantic=|fill:u8|{let mut local=[fill;16];local[6]=0x40|(fill&15);local[8]=0x80|(fill&63);crate::neutral::SemanticId{namespace,local}.key().to_vec()};
        let small=semantic(1);let middle=semantic(2);let large=semantic(3);
        let leaf=cbor::Value::Array(vec![cbor::Value::Unsigned(1),cbor::Value::Bytes(large.clone()),payload.value(),cbor::Value::Null,cbor::Value::Null,
            cbor::Value::Unsigned(1),cbor::Value::Unsigned(1),cbor::Value::Bytes(large.clone()),cbor::Value::Bytes(large.clone())]);
        let leaf=writer.put(ChunkKind::MERKLE,&cbor::encode(&leaf,Default::default())?)?;
        let root=cbor::Value::Array(vec![cbor::Value::Unsigned(1),cbor::Value::Bytes(middle),payload.value(),leaf.value(),cbor::Value::Null,
            cbor::Value::Unsigned(2),cbor::Value::Unsigned(2),cbor::Value::Bytes(small),cbor::Value::Bytes(large.clone())]);
        let root=writer.put(ChunkKind::MERKLE,&cbor::encode(&root,Default::default())?)?;
        let mut manifest=RevisionManifest::new(namespace,genesis,None)?;manifest.semantic_roots.insert("objects".into(),root);
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?;
        assert!(writer.commit(signed.clone(),|m|trust.authorize(m),&cancel).is_err());
        let manifest=writer.put(ChunkKind::MANIFEST,&signed.bytes()?)?;
        let locator=locator_bytes(&writer.directory,limits)?;let(locator_digest,location)=writer.write_record(ChunkKind::LOCATOR,&locator,Codec::Raw,true)?;
        let commit=Commit{trailer_offset:writer.end,locator_offset:location.offset,locator_length:location.length,locator_digest,manifest_digest:manifest,
            previous_trailer:None,committed_end:writer.end+TRAILER_BYTES};
        {let mut file=writer.file.lock().map_err(|_|"fixture mutex")?;file.seek(SeekFrom::Start(commit.trailer_offset))?;file.write_all(&footer_bytes(&commit))?;file.sync_all()?;}drop(writer);
        let reader=Reader::open(&path,limits,|m|trust.authorize(m))?;assert_eq!(reader.authority(),AuthorityState::Authorized);
        assert_eq!((MerkleMap{root:Some(root)}).get(&reader,&large)?,None);
        assert!(reader.verify_semantic_index("objects",&reader,100,8<<20,&cancel).is_err());
        // Failed validation is never cached as an admitted exact range root.
        assert!(reader.verify_semantic_index("objects",&reader,100,8<<20,&cancel).is_err());Ok(())
    }
}
