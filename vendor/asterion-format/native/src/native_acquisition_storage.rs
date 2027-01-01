//! Immutable native tensor spans in the existing private learning work journal.
//! This is an attenuated acquisition capability, not a second model repository.
//! A file sees content references; only the host knows the authorized directory.
use super::*;
use crate::owned_inference::{Budget as NumericBudget,Tensor,ParameterSource,extent,integers};
use crate::owned_training::{CheckpointStorage,AdjointWorkspace,OrderedInput};
use std::io::{Seek,SeekFrom,Write};
use sha2::{Digest as HashDigest,Sha256};
use std::{collections::VecDeque,fs::File,sync::{atomic::AtomicU64,OnceLock}};

/// Process-local memory of a fully hash/numeric-verified immutable record.
/// No tensor bytes, owner authority or optimizer history are cached here.
/// Capacity follows the live numerical grant; a process restart or changed
/// file identity forces actual verification again.
#[derive(Default)]
struct VerifiedRecordMemo{seen:BTreeSet<[u8;32]>,fifo:VecDeque<[u8;32]>}
impl VerifiedRecordMemo{
    fn trim(&mut self,capacity:usize){
        while self.seen.len()>capacity{if let Some(old)=self.fifo.pop_front(){self.seen.remove(&old);}else{self.seen.clear();break;}}
    }
    fn contains(&mut self,key:&[u8;32],capacity:usize)->bool{
        self.trim(capacity);self.seen.contains(key)
    }
    fn remember(&mut self,key:[u8;32],capacity:usize){
        if capacity==0{self.trim(0);return;}
        if self.seen.insert(key){self.fifo.push_back(key);}
        self.trim(capacity);
    }
}
static VERIFIED_RECORDS:OnceLock<Mutex<VerifiedRecordMemo>>=OnceLock::new();

// A deterministic dense positive-zero digest depends only on the exact byte
// extent, never a caller checkpoint, shape, owner, or physical storage path.
// This memo retains no tensor values and conveys no span authority. Repeated
// large, same-size specialist layers avoid hashing gigabytes of known zeros
// while all actual zero pages still pass normal content-addressed storage.
#[derive(Default)]
struct ZeroDigestMemo{values:BTreeMap<u64,[u8;32]>,fifo:VecDeque<u64>}
impl ZeroDigestMemo{
    fn trim(&mut self,capacity:usize){while self.values.len()>capacity{if let Some(old)=self.fifo.pop_front(){self.values.remove(&old);}else{self.values.clear();break;}}}
    fn get(&mut self,bytes:u64,capacity:usize)->Option<[u8;32]>{self.trim(capacity);self.values.get(&bytes).copied()}
    fn remember(&mut self,bytes:u64,digest:[u8;32],capacity:usize){
        if capacity==0{self.trim(0);return;}
        if !self.values.contains_key(&bytes){self.values.insert(bytes,digest);self.fifo.push_back(bytes);}
        self.trim(capacity);
    }
}
static ZERO_DIGESTS:OnceLock<Mutex<ZeroDigestMemo>>=OnceLock::new();


// A bounded process-local index of canonical immutable spans that were
// actually published in this application's independent learning journals.
// It owns no extra hardlink or numerical bytes; retirement of all real
// journal references releases the inode. An index entry is only a hint:
// a newly produced exact byte stream must independently authenticate any
// candidate link before its own current journal may consume it.
#[derive(Default)]
struct SharedPublishedSpans{
    paths:BTreeMap<(PathBuf,String),PathBuf>,
    fifo:VecDeque<(PathBuf,String)>,
}
impl SharedPublishedSpans{
    fn trim(&mut self,capacity:usize){
        while self.paths.len()>capacity{
            if let Some(old)=self.fifo.pop_front(){self.paths.remove(&old);}else{self.paths.clear();break;}
        }
    }
    fn remember(&mut self,scope:&Path,key:&str,path:PathBuf,capacity:usize){
        if capacity==0{self.trim(0);return;}
        let index=(scope.to_owned(),key.to_owned());
        if !self.paths.contains_key(&index){self.fifo.push_back(index.clone());}
        self.paths.insert(index,path);self.trim(capacity);
    }
    fn get(&mut self,scope:&Path,key:&str,capacity:usize)->Option<PathBuf>{
        self.trim(capacity);self.paths.get(&(scope.to_owned(),key.to_owned())).cloned()
    }
}
static SHARED_PUBLISHED:OnceLock<Mutex<SharedPublishedSpans>>=OnceLock::new();
fn shared_scope(root:&Path)->Option<PathBuf>{
    if std::fs::canonicalize(root).ok()?!=root{return None;}
    let uuid=|id:&str|id.len()==36&&id.bytes().enumerate().all(|(i,v)|if [8,13,18,23].contains(&i){v==b'-'}else{v.is_ascii_hexdigit()});
    let name=root.file_name()?.to_str()?;
    let parent=root.parent()?;
    let group=parent.parent()?;
    // The ordinary loaded native corpus work is journal/<source revision>/
    // <signed job>; Creator component spans have their own exact layout.
    // Both are owned by the same private app base. Do not enroll arbitrary
    // standalone mechanism invocation scratch or caller-selected folders.
    if name=="spans"&&uuid(parent.file_name()?.to_str()?)&&group.file_name()?.to_str()?=="nexus-creator-components"{
        return Some(group.parent()?.to_owned());
    }
    let revision=parent.file_name()?.to_str()?;
    if group.file_name()?.to_str()?=="asterion-native-acquisition-work"&&
        revision.len()==64&&revision.bytes().all(|v|v.is_ascii_hexdigit())&&
        !name.is_empty()&&name.len()<=128&&name.bytes().all(|v|v.is_ascii_alphanumeric()||v==b'-'||v==b'_'){
        return Some(group.parent()?.to_owned());
    }
    None
}
fn shared_capacity(b:&NumericBudget)->usize{
    // Bound locator metadata from the live numerical memory grant, not
    // parameter count, model size or number of eligible journals.
    (b.max_bytes/65536).min(32768)as usize
}
fn remember_shared(scope:Option<&Path>,key:&str,path:PathBuf,b:&NumericBudget){
    if let Some(scope)=scope{
        if let Ok(mut memo)=SHARED_PUBLISHED.get_or_init(||Mutex::new(SharedPublishedSpans::default())).lock(){
            memo.remember(scope,key,path,shared_capacity(b));
        }
    }
}
fn valid_shared_hint(scope:&Path,key:&str,path:&Path)->bool{
    path.file_name().and_then(|v|v.to_str()).is_some_and(|v|v==format!("acquisition-span-{key}"))&&
        path.parent().and_then(shared_scope).as_deref()==Some(scope)&&
        std::fs::symlink_metadata(path).is_ok_and(|v|v.file_type().is_file())
}
fn find_shared(scope:Option<&Path>,key:&str,b:&NumericBudget)->Option<PathBuf>{
    let scope=scope?;
    let path=SHARED_PUBLISHED.get_or_init(||Mutex::new(SharedPublishedSpans::default())).lock().ok()?.get(scope,key,shared_capacity(b))?;
    // Revalidate scope at use as journal directories can be retired.
    valid_shared_hint(scope,key,&path).then_some(path)
}

/// Advisory persistent locator of exact, already published immutable spans.
/// Unlike a shared numerical pool it never owns a hardlink: normal journal
/// retirement still releases an inode when its final real reference ends.
/// It survives Android process restarts without walking millions of span
/// files. A row is neither permission to read weight data nor a digest
/// assertion. The existing independent read/hash/link path is mandatory.
struct DurableSharedLocator{
    scope:PathBuf, db:rusqlite::Connection,
}
impl DurableSharedLocator{
    fn open(scope:&Path)->Option<Self>{
        if std::fs::canonicalize(scope).ok()?.as_path()!=scope{return None;}
        let path=scope.join("native-shared-span-locator-v1.sqlite");
        for candidate in [path.clone(),scope.join("native-shared-span-locator-v1.sqlite-wal"),scope.join("native-shared-span-locator-v1.sqlite-shm"),scope.join("native-shared-span-locator-v1.sqlite-journal")]{
            match std::fs::symlink_metadata(&candidate){
                Ok(meta) if !meta.file_type().is_file()=>return None,
                Ok(_)=>{},
                Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{},
                Err(_)=>return None,
            }
        }
        #[cfg(target_os="android")]
        {
            let free=fs2::available_space(scope).ok()?;
            if free<=((64u64<<20).max(free/20)){return None;}
        }
        let db=rusqlite::Connection::open(&path).ok()?;
        // Advisory data may be lost without affecting a signed checkpoint.
        // Never hold a database write lock while authenticating span bytes.
        db.busy_timeout(std::time::Duration::from_millis(20)).ok()?;
        db.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA cache_size=-128; PRAGMA mmap_size=0; CREATE TABLE IF NOT EXISTS published_span (sha TEXT PRIMARY KEY, relative_path TEXT NOT NULL) WITHOUT ROWID; CREATE TABLE IF NOT EXISTS backfilled_journal (relative_root TEXT PRIMARY KEY) WITHOUT ROWID;").ok()?;
        Some(Self{scope:scope.to_owned(),db})
    }
    fn lookup(&self,key:&str)->Option<PathBuf>{
        let relative=self.db.query_row("SELECT relative_path FROM published_span WHERE sha=?1",[key],|row|row.get::<_,String>(0)).ok()?;
        let relative=Path::new(&relative);
        if !relative.components().all(|v|matches!(v,std::path::Component::Normal(_))){return None;}
        let path=self.scope.join(relative);
        if valid_shared_hint(&self.scope,key,&path){return Some(path);}
        // Stale locators hold no bytes. Drop a changed/retired row only if
        // it is still the exact observed row; another publisher may update
        // this advisory key concurrently.
        let _=self.db.execute("DELETE FROM published_span WHERE sha=?1 AND relative_path=?2",rusqlite::params![key,relative.to_str()?]);
        None
    }
    fn needs_backfill(&self,root:&Path)->bool{
        let Some(relative)=root.strip_prefix(&self.scope).ok().and_then(Path::to_str) else{return false};
        // An unavailable advisory database is not a request to rescan.
        self.db.query_row("SELECT COUNT(*) FROM backfilled_journal WHERE relative_root=?1",[relative],|row|row.get::<_,u64>(0)).is_ok_and(|n|n==0)
    }
    fn finish_backfill(&self,root:&Path){
        if let Some(relative)=root.strip_prefix(&self.scope).ok().and_then(Path::to_str){
            let _=self.db.execute("INSERT OR IGNORE INTO backfilled_journal(relative_root) VALUES(?1)",[relative]);
        }
    }
    fn remember_batch(&mut self,rows:&[(String,PathBuf)])->bool{
        if rows.is_empty(){return true;}
        let Ok(tx)=self.db.transaction() else{return false};
        let result=(||->rusqlite::Result<()>{
            let mut statement=tx.prepare_cached("INSERT INTO published_span(sha,relative_path) VALUES(?1,?2) ON CONFLICT(sha) DO UPDATE SET relative_path=excluded.relative_path")?;
            for (key,path) in rows{
                let Some(relative)=path.strip_prefix(&self.scope).ok().and_then(Path::to_str) else{continue};
                // Called solely after complete verified canonical publication.
                statement.execute(rusqlite::params![key,relative])?;
            }
            Ok(())
        })();
        result.is_ok()&&tx.commit().is_ok()
    }
}

struct FingerprintWriter<'a>{hash:&'a mut Sha256,bytes:u64}
impl Write for FingerprintWriter<'_>{
    fn write(&mut self,buf:&[u8])->std::io::Result<usize>{self.hash.update(buf);self.bytes=self.bytes.saturating_add(buf.len()as u64);Ok(buf.len())}
    fn flush(&mut self)->std::io::Result<()>{Ok(())}
}

/// Content-addressed names alone do not make writable historical files
/// safe to share across two independent learning journals.
pub(crate) fn shareable_span(path:&Path,expected:u64)->Result<bool>{
    let meta=std::fs::symlink_metadata(path)?;
    if !meta.file_type().is_file()||meta.len()!=expected{return Err("E_INTEGRITY: inherited immutable span type or extent".into());}
    #[cfg(unix)]{use std::os::unix::fs::PermissionsExt;Ok(meta.permissions().mode()&0o222==0)}
    #[cfg(not(unix))]{Ok(meta.permissions().readonly())}
}
/// Preserve exact logical bytes and sparse positive-zero pages on a new
/// copied inode. Seal before publication; no original permission changes.
pub(crate) fn finish_private_span_copy(output:&File,expected:u64,written:usize)->Result<()>{
    if written as u64!=expected{return Err("E_INTEGRITY: copied immutable span extent".into());}
    output.set_len(expected)?;
    let mut permission=output.metadata()?.permissions();
    #[cfg(unix)]{use std::os::unix::fs::PermissionsExt;permission.set_mode(permission.mode()&!0o222);}
    #[cfg(not(unix))]{permission.set_readonly(true);}
    output.set_permissions(permission)?;
    output.sync_all()?;Ok(())
}

/// Only for a newly created, sequentially populated regular file. Skipping
/// an all-zero page preserves the precise byte stream, including nonzero
/// encodings of signed zero. The caller sets the final length before sync.
/// Grants, logical occupancy, readback and content hashes remain dense.
pub(crate) fn append_fresh_pages(file:&mut File,raw:&[u8],written:&mut usize)->Result<()>{
    let mut start=0usize;
    for (i,page) in raw.chunks_exact(4096).enumerate(){
        if page.iter().any(|&v|v!=0){continue}
        let at=i*4096;
        if start<at{write_fresh(file,&raw[start..at],written)?;}
        file.seek(SeekFrom::Current(4096))?;
        *written+=4096;
        start=at+4096;
    }
    write_fresh(file,&raw[start..],written)
}
fn write_fresh(file:&mut File,mut raw:&[u8],written:&mut usize)->Result<()>{
    while !raw.is_empty(){
        match file.write(raw){
            Ok(0)=>return Err(std::io::Error::from(std::io::ErrorKind::WriteZero).into()),
            Ok(n)=>{*written+=n;raw=&raw[n..];},
            Err(err) if err.kind()==std::io::ErrorKind::Interrupted=>continue,
            Err(err)=>return Err(err.into()),
        }
    }
    Ok(())
}

fn size(value:&Value)->Result<u64>{value["bytes"].as_u64().filter(|n|*n>0).ok_or_else(||"E_TYPE: actual acquisition span extent".into())}
pub(super) fn span_path(root:&Path,reference:&Value)->Result<PathBuf>{
    let sha=operative::field(reference,"sha256")?;let parsed=Digest::from_str(sha)?;
    if parsed.to_string()!=sha{return Err("E_ENCODING: canonical acquisition span content identity required".into());}
    Digest::from_str(operative::field(reference,"nativeDigest")?)?;size(reference)?;
    Ok(root.join(format!("acquisition-span-{sha}")))
}
fn scratch_path(root:&Path,reference:&Value)->Result<PathBuf>{
    span_path(root,reference)?;
    Ok(root.join(format!("acquisition-scratch-{}",operative::field(reference,"sha256")?)))
}
fn chunk_hash(bytes:u64)->Sha256{
    let mut domain=b"chunk/v1/".to_vec();domain.extend_from_slice(&ChunkKind::NATIVE.0.to_le_bytes());
    let mut hash=Sha256::new();hash.update(b"ASTERION\0SHA256\0");hash.update((domain.len()as u64).to_le_bytes());hash.update(&domain);hash.update(bytes.to_le_bytes());hash
}
/// Independent host-side verification before a signed CURRENT rollback.
/// No parameter, activation, or optimizer array is loaded as a whole.
pub(super) fn verify_retained_checkpoint(root:&Path,checkpoint:&Value,b:&mut Budget<'_>)->Result<()>{
    verify_retained_slots(root,checkpoint,false,b)
}
// A weights-only read cannot be used for rollback, lowering or continuation.
// Its only caller initializes a distinct job with fresh optimizer slots.
pub(super) fn verify_retained_slots(root:&Path,checkpoint:&Value,weights_only:bool,b:&mut Budget<'_>)->Result<()>{
    verify_component_slots(root,checkpoint,weights_only,&BTreeSet::new(),false,b)
}

/// An exact fully verified read-only slot may avoid rereading unchanged
/// bytes in the same process, under the exclusive Work journal lease.
/// This is not a portable proof: after process restart or any inode,
/// timestamp, permission, size or span-roster change, hash the full slot
/// again. Writable spans always take the full path. Read-only inherited
/// hardlinks are eligible after the first complete hash; changing the link
/// count, inode, permissions or either timestamp invalidates that witness.
#[cfg(unix)]
fn immutable_slot_identity(root:&Path,record:&Value,slot:&str,width:usize,expected:u64,b:&mut Budget<'_>)->Result<Option<[u8;32]>>{
    use std::os::unix::{ffi::OsStrExt,fs::MetadataExt};
    let mut hash=Sha256::new();
    let path=root.as_os_str().as_bytes();
    hash.update((path.len()as u64).to_le_bytes());hash.update(path);
    hash.update(slot.as_bytes());hash.update((width as u64).to_le_bytes());
    hash.update(expected.to_le_bytes());hash.update(operative::field(record,"sha256")?.as_bytes());
    let mut total=0u64;
    let refs=record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: missing retained rollback spans")?;
    for reference in refs{
        b.branch()?;b.charge(128,0)?;
        let file=span_path(root,reference)?;let count=size(reference)?;
        if count%width as u64!=0{return Err("E_INTEGRITY: rollback span alignment".into())}
        total=total.checked_add(count).filter(|n|*n<=expected).ok_or("E_INTEGRITY: rollback span coverage")?;
        let meta=match std::fs::symlink_metadata(&file){Ok(meta)=>meta,Err(_)=>return Ok(None)};
        if !meta.file_type().is_file()||meta.len()!=count||meta.nlink()==0||meta.mode()&0o222!=0{return Ok(None)}
        hash.update(operative::field(reference,"sha256")?.as_bytes());
        hash.update(operative::field(reference,"nativeDigest")?.as_bytes());hash.update(count.to_le_bytes());
        for v in [meta.dev(),meta.ino(),meta.nlink(),meta.size(),meta.mode()as u64,
            meta.mtime()as u64,meta.mtime_nsec()as u64,meta.ctime()as u64,meta.ctime_nsec()as u64]{hash.update(v.to_le_bytes());}
    }
    if total!=expected{return Err("E_INTEGRITY: exact full rollback parameter extent".into())}
    Ok(Some(hash.finalize().into()))
}
#[cfg(not(unix))]
fn immutable_slot_identity(_: &Path,_:&Value,_:&str,_:usize,_:u64,_:&mut Budget<'_>)->Result<Option<[u8;32]>>{Ok(None)}
fn verified_slot_memo(key:[u8;32],remember:bool,memory:u64)->bool{
    struct Memo{clock:u64,rows:BTreeMap<[u8;32],u64>}
    static CACHE:std::sync::OnceLock<std::sync::Mutex<Memo>>=std::sync::OnceLock::new();
    let capacity=usize::try_from(memory/64/128).unwrap_or(usize::MAX);
    if capacity==0{return false}
    let Ok(mut memo)=CACHE.get_or_init(||std::sync::Mutex::new(Memo{clock:0,rows:BTreeMap::new()})).lock()else{return false};
    memo.clock=memo.clock.saturating_add(1);let tick=memo.clock;
    if let Some(last)=memo.rows.get_mut(&key){*last=tick;return true}
    if remember{
        while memo.rows.len()>=capacity{
            let Some(old)=memo.rows.iter().min_by_key(|(_,last)|*last).map(|(key,_)|*key)else{break};
            memo.rows.remove(&old);
        }
        memo.rows.insert(key,tick);
    }
    false
}
// Physical positive-zero pages are often the vast majority of inactive Adam
// slots in a growing specialist bank. Verify actual distinct immutable spans
// once, then reconstruct their exact logical dense SHA without rereading
// every repeated reference. This is not a virtual tensor or numerical change.
fn deterministic_zero_hash(bytes:u64,b:&mut Budget<'_>)->Result<[u8;32]>{
    let capacity=usize::try_from(b.limits.memory_bytes/256/128).unwrap_or(usize::MAX);
    let memo=ZERO_DIGESTS.get_or_init(||Mutex::new(ZeroDigestMemo::default()));
    if let Some(value)=memo.lock().ok().and_then(|mut m|m.get(bytes,capacity)){return Ok(value);}
    let zero=[0u8;65536];let mut remaining=bytes;let mut hash=Sha256::new();
    while remaining>0{let n=remaining.min(zero.len()as u64);b.charge(n,0)?;hash.update(&zero[..n as usize]);remaining-=n;}
    let result:[u8;32]=hash.finalize().into();if let Ok(mut m)=memo.lock(){m.remember(bytes,result,capacity);}Ok(result)
}
fn digest_text(bytes:[u8;32])->String{bytes.iter().map(|b|format!("{b:02x}")).collect()}
#[cfg(unix)]
fn zero_file_stamp(meta:&std::fs::Metadata,count:u64)->Option<[u64;9]>{
    use std::os::unix::fs::MetadataExt;
    if !meta.file_type().is_file()||meta.len()!=count||meta.mode()&0o222!=0{return None;}
    Some([meta.dev(),meta.ino(),meta.nlink(),meta.size(),meta.mode()as u64,meta.mtime()as u64,meta.mtime_nsec()as u64,meta.ctime()as u64,meta.ctime_nsec()as u64])
}
#[cfg(unix)]
fn verify_repeated_zero_slot(root:&Path,record:&Value,expected:u64,buffer:&mut [u8],b:&mut Budget<'_>)->Result<bool>{
    let refs=record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: missing retained zero spans")?;
    // Ordinary learned weights/moments should not pay for a second
    // hash pass to discover that their pages were not repeated zeros.
    if refs.len()<2||refs[0]!=refs[1]{return Ok(false);}
    let mut total=0u64;let mut known=BTreeMap::<u64,String>::new();let mut unique=BTreeMap::<String,Value>::new();
    for reference in refs{
        b.branch()?;let count=size(reference)?;if count%8!=0{return Err("E_INTEGRITY: zero slot alignment".into());}
        total=total.checked_add(count).filter(|n|*n<=expected).ok_or("E_INTEGRITY: zero slot extent")?;
        let sha=operative::field(reference,"sha256")?;
        if !known.contains_key(&count){known.insert(count,digest_text(deterministic_zero_hash(count,b)?));}
        if known.get(&count).map(String::as_str)!=Some(sha){return Ok(false);}
        if let Some(prior)=unique.get(sha){if prior!=reference{return Err("E_INTEGRITY: inconsistent repeated zero span".into());}}
        else{unique.insert(sha.to_owned(),reference.clone());}
    }
    if total!=expected{return Err("E_INTEGRITY: complete zero slot extent".into());}
    if unique.len()==refs.len(){return Ok(false);}
    if digest_text(deterministic_zero_hash(expected,b)?)!=operative::field(record,"sha256")?{return Err("E_INTEGRITY: complete zero slot digest".into());}
    let mut verified=Vec::new();
    for reference in unique.values(){
        let count=size(reference)?;let path=span_path(root,reference)?;
        let Some(stamp)=zero_file_stamp(&std::fs::symlink_metadata(&path)?,count)else{return Ok(false);};
        let mut file=File::open(&path)?;if zero_file_stamp(&file.metadata()?,count)!=Some(stamp){return Err("E_CONFLICT: zero span changed before verification".into());}
        let mut raw=Sha256::new();let mut native=chunk_hash(count);let mut remaining=count;
        while remaining>0{let n=remaining.min(buffer.len()as u64)as usize;b.charge((n as u64).checked_mul(4).ok_or("E_LIMIT: zero span hash work")?,n as u64)?;
            file.read_exact(&mut buffer[..n])?;let bytes=&buffer[..n];if bytes.iter().any(|v|*v!=0){return Err("E_INTEGRITY: nonzero bytes in zero optimizer span".into());}
            raw.update(bytes);native.update(bytes);remaining-=n as u64;
        }
        b.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0||format!("{:x}",raw.finalize())!=operative::field(reference,"sha256")?||format!("{:x}",native.finalize())!=operative::field(reference,"nativeDigest")?||zero_file_stamp(&file.metadata()?,count)!=Some(stamp){return Err("E_INTEGRITY: changed repeated zero optimizer span".into());}
        verified.push((path,count,stamp));
    }
    for (path,count,stamp) in verified{b.branch()?;if zero_file_stamp(&std::fs::symlink_metadata(path)?,count)!=Some(stamp){return Err("E_CONFLICT: zero span changed after verification".into());}}
    Ok(true)
}
#[cfg(not(unix))]
fn verify_repeated_zero_slot(_: &Path,_:&Value,_:u64,_:&mut[u8],_:&mut Budget<'_>)->Result<bool>{Ok(false)}
/// Only refinement into a different job may discard incomplete slot pairs.
/// Every surviving source span is still authenticated, even for discarded
/// pairs. A missing tensor, wrong digest or malformed extent always fails.
pub(super) fn verify_component_slots(root:&Path,checkpoint:&Value,weights_only:bool,restart:&BTreeSet<String>,
    destination:bool,b:&mut Budget<'_>)->Result<()>{
    let rows=checkpoint["parameters"].as_object().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: rollback parameter set")?;
    let mut buffer=[0u8;65536];
    if b.limits.memory_bytes<buffer.len()as u64*4{return Err("E_RESOURCE_EXHAUSTED: rollback verification buffer".into());}
    for (parameter,row) in rows{
        b.branch()?;row["step"].as_u64().ok_or("E_INTEGRITY: rollback optimizer step")?;
        let shape=integers(&row["tensor"]["shape"])?;
        for (slot,width,dtype) in [("tensor",4,"f32le"),("first",8,"f64le"),("second",8,"f64le")]{
            let discard=slot!="tensor"&&restart.contains(parameter);
            if weights_only&&slot!="tensor"||discard&&destination{continue}
            // Identical immutable optimizer records undergo the stricter
            // second-moment finiteness/nonnegativity check exactly once.
            if slot=="first"&&row["first"]==row["second"]{continue;}
            let mut missing=false;
            let record=&row[slot];let expected=(extent(&shape)?as u64).checked_mul(width as u64).ok_or("E_LIMIT: restored optimizer extent")?;
            if record["dtype"]!=dtype||integers(&record["shape"])?!=shape||record["bytes"].as_u64()!=Some(expected){return Err("E_INTEGRITY: restored optimizer representation".into());}
            if !discard&&width==8&&verify_repeated_zero_slot(root,record,expected,&mut buffer,b)?{continue;}
            let immutable=if discard{None}else{immutable_slot_identity(root,record,slot,width,expected,b)?};
            if immutable.is_some_and(|key|verified_slot_memo(key,false,b.limits.memory_bytes)){continue}
            let mut full=Sha256::new();let mut total=0u64;
            for reference in record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: missing retained rollback spans")?{
                let path=span_path(root,reference)?;let count=size(reference)?;
                if count%width as u64!=0{return Err("E_INTEGRITY: rollback span alignment".into());}
                total=total.checked_add(count).filter(|n|*n<=expected).ok_or("E_INTEGRITY: rollback span coverage")?;
                let metadata=match std::fs::symlink_metadata(&path){
                    Ok(meta)=>meta,
                    Err(e) if discard&&e.kind()==std::io::ErrorKind::NotFound=>{missing=true;continue},
                    Err(_)=>return Err("E_UNAVAILABLE: requested rollback payload was retired or is absent".into())
                };
                if !metadata.file_type().is_file()||metadata.len()!=count{return Err("E_INTEGRITY: retained rollback span extent".into());}
                let mut file=File::open(path)?;let mut raw=Sha256::new();let mut native=chunk_hash(count);let mut remaining=count;
                while remaining>0{let n=usize::try_from(remaining.min(buffer.len()as u64))?;b.charge((n as u64).checked_mul(4).ok_or("E_LIMIT: rollback hash work")?,n as u64)?;
                    file.read_exact(&mut buffer[..n])?;let bytes=&buffer[..n];raw.update(bytes);native.update(bytes);full.update(bytes);
                    for word in bytes.chunks_exact(width){
                        let finite=if width==4{f32::from_le_bytes(word.try_into()?).is_finite()}else{
                            let v=f64::from_le_bytes(word.try_into()?);v.is_finite()&&(slot!="second"||v>=0.0)};
                        if !finite{return Err("E_NUMERIC: retained rollback optimizer value".into());}
                    }
                    remaining-=n as u64;
                }
                b.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0||format!("{:x}",raw.finalize())!=operative::field(reference,"sha256")?||
                    format!("{:x}",native.finalize())!=operative::field(reference,"nativeDigest")?{return Err("E_INTEGRITY: retained rollback native span digest".into());}
            }
            if total!=expected||!missing&&format!("{:x}",full.finalize())!=operative::field(record,"sha256")?{return Err("E_INTEGRITY: exact full rollback parameter digest".into());}
            if let Some(key)=immutable{
                if immutable_slot_identity(root,record,slot,width,expected,b)?==Some(key){
                    verified_slot_memo(key,true,b.limits.memory_bytes);
                }
            }
        }
    }
    Ok(())
}
/// Session-local immutable weights, never an additional source authority.
/// A separate held lock protects custody while native invocation locks are
/// released between global lattice windows. Abandoned cache directories can
/// be reclaimed after the process dies; no cache record survives a session.
struct InferenceWeightCache {
    directory:tempfile::TempDir,_lock:File,scope:String,records:BTreeMap<String,Value>,spans:BTreeMap<String,Value>,
    bytes:u64,metadata:u64,
}
type SharedWeightCache=Arc<Mutex<Option<InferenceWeightCache>>>;
#[derive(Clone)]
struct WeightCacheBinding{shared:SharedWeightCache,directory:PathBuf,scope:String,maximum:u64,metadata:u64,entries:u64}
impl WeightCacheBinding{
    fn key(&self,name:&str,descriptor:&Value)->Result<String>{
        operative::digest("session-owned-inference-weight/1",&json!({"source":self.scope,"name":name,"descriptor":descriptor}))
    }
}
/// A distinct trusted host grant for private inference scratch. Nothing
/// created here is promoted into the learning journal, canonical files,
/// task artifacts or a returned filesystem path. A cross-process exclusive
/// lock serializes the aggregate disk grant and abandoned scratch recovery.
pub(crate) struct InferenceScratchGrant{root:PathBuf,maximum:u64,writes:u64,cache:SharedWeightCache}
impl InferenceScratchGrant{
    pub(crate) fn new(configuration:&Value)->Result<Self>{
        if configuration.as_object().is_none_or(|v|v.len()!=3||v.keys().any(|k|!matches!(k.as_str(),"directory"|"maximumStorageBytes"|"maximumWriteBytes"))){
            return Err("E_TYPE: exact trusted inference scratch grant".into());
        }
        let root=PathBuf::from(operative::field(configuration,"directory")?);
        if !root.is_absolute()||root.file_name().and_then(|v|v.to_str())!=Some("asterion-inference-scratch"){
            return Err("E_PERMISSION: dedicated absolute host inference scratch directory required".into());
        }
        let maximum=configuration["maximumStorageBytes"].as_u64().filter(|n|*n>=2<<20).ok_or("E_RESOURCE: inference scratch storage grant")?;
        let writes=configuration["maximumWriteBytes"].as_u64().filter(|n|*n>=1<<20).ok_or("E_RESOURCE: inference scratch cumulative write grant")?;
        Ok(Self{root,maximum,writes,cache:Arc::new(Mutex::new(None))})
    }
    pub(crate) fn resident_bytes(&self)->u64{
        (std::mem::size_of::<Self>()as u64+self.root.as_os_str().len()as u64+256).saturating_add(self.cache.lock().ok().and_then(|v|v.as_ref().map(|c|c.metadata)).unwrap_or(0))
    }
    /// Actual trusted host capacity only, never a filesystem path or a
    /// reservation. Every inference invocation still acquires its own lock
    /// and independently meters physical storage and writes.
    pub(crate) fn declared_limits(&self)->(u64,u64){(self.maximum,self.writes)}
    pub(crate) fn start(&self,b:&mut Budget<'_>,numeric:&mut NumericBudget,reads:Arc<operative::ReadMeter>,source_scope:Option<String>)->Result<InferenceScratch>{
        b.check()?;
        // Directory creation belongs to the opening host (e.g. Android
        // getNoBackupFilesDir), never an executable's arbitrary path.
        let metadata=std::fs::symlink_metadata(&self.root)?;
        if !metadata.file_type().is_dir()||self.root.canonicalize()?!=self.root{return Err("E_PERMISSION: canonical private inference scratch directory".into());}
        let lock_path=self.root.join("LOCK");
        if lock_path.exists()&&!std::fs::symlink_metadata(&lock_path)?.file_type().is_file(){return Err("E_PERMISSION: inference scratch lock type".into());}
        let lock=std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(false).open(lock_path)?;
        fs2::FileExt::try_lock_exclusive(&lock).map_err(|_|"E_PENDING: private inference scratch already has a live invocation")?;
        // A different authenticated package revision must not inherit old
        // weight locators. Drop only the current session's private cache.
        if let Some(scope)=&source_scope{
            let mut held=self.cache.lock().map_err(|_|"E_INTERNAL: native weight cache scope")?;
            if held.as_ref().is_some_and(|v|&v.scope!=scope){*held=None;}
        }
        // Bound cleanup/aggregate retained physical grant, including other
        // sessions' genuinely live cache directories. Active custody locks
        // permit no reclaim; only exact abandoned private names are removed.
        let ceiling=super::learning_cycle::Work::entry_limit(self.maximum);
        let mut entries=0u64;let mut cached_bytes=0u64;
        for entry in std::fs::read_dir(&self.root)?{
            b.charge(1,0)?;entries=entries.checked_add(1).ok_or("E_LIMIT: inference scratch recovery")?;
            if entries>ceiling{return Err("E_RESOURCE_EXHAUSTED: inference scratch recovery index".into());}
            let entry=entry?;let file=entry.file_name();let name=file.to_str().ok_or("E_ENCODING: inference scratch entry")?;
            if name=="LOCK"&&entry.file_type()?.is_file(){continue;}
            let cache_dir=name.strip_prefix("session-cache-").is_some_and(|id|id.len()==24&&id.bytes().all(|v|v.is_ascii_alphanumeric()));
            let invocation=name.strip_prefix("invocation-").is_some_and(|id|id.len()==24&&id.bytes().all(|v|v.is_ascii_alphanumeric()));
            if !entry.file_type()?.is_dir()||(!cache_dir&&!invocation){return Err("E_PERMISSION: unknown object in dedicated inference scratch directory".into());}
            let mut cache_lock=None;let mut live=false;
            if cache_dir{
                let path=entry.path().join("LOCK");
                if let Ok(meta)=std::fs::symlink_metadata(&path){
                    if !meta.file_type().is_file(){return Err("E_PERMISSION: native weight cache lock type".into());}
                    let file=std::fs::OpenOptions::new().read(true).write(true).open(&path)?;live=fs2::FileExt::try_lock_exclusive(&file).is_err();cache_lock=Some(file);
                }
            }
            let children=match std::fs::read_dir(entry.path()){Ok(v)=>v,Err(e) if e.kind()==std::io::ErrorKind::NotFound=>continue,Err(e)=>return Err(e.into())};
            for child in children{
                b.charge(1,0)?;entries=entries.checked_add(1).ok_or("E_LIMIT: abandoned inference spans")?;
                if entries>ceiling{return Err("E_RESOURCE_EXHAUSTED: abandoned inference span count".into());}
                let child=child?;let filename=child.file_name();let name=filename.to_str().ok_or("E_ENCODING: inference scratch span name")?;
                let valid=if cache_dir&&name=="LOCK"{true}else{
                    name.strip_prefix("acquisition-scratch-").or_else(||if invocation{name.strip_prefix("acquisition-stage-")}else{None})
                        .is_some_and(|sha|sha.len()==64&&sha.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))
                };
                if !child.file_type()?.is_file()||!valid{return Err("E_PERMISSION: unknown abandoned inference span".into());}
                if live{
                    let meta=match child.metadata(){Ok(v)=>v,Err(e) if e.kind()==std::io::ErrorKind::NotFound=>continue,Err(e)=>return Err(e.into())};
                    cached_bytes=cached_bytes.checked_add(meta.len()).ok_or("E_LIMIT: actual retained native cache storage")?;
                }else{std::fs::remove_file(child.path())?;}
            }
            drop(cache_lock);if !live{std::fs::remove_dir(entry.path())?;}
        }
        let available=self.maximum.checked_sub(cached_bytes).filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: actual private inference storage including retained weights")?;
        // Cache metadata is separately included in the session's live
        // resident accounting and this invocation's possible growth grant.
        let cache_metadata=(numeric.max_bytes.saturating_sub(numeric.live_bytes)/16).min(8<<20);
        let binding=if let Some(scope)=source_scope.filter(|_|cache_metadata>=64<<10&&available>=4<<20){
            let mut held=self.cache.lock().map_err(|_|"E_INTERNAL: native weight cache custody")?;
            if held.is_none(){
                let directory=tempfile::Builder::new().prefix("session-cache-").rand_bytes(24).tempdir_in(&self.root)?;
                let cache_lock=std::fs::OpenOptions::new().read(true).write(true).create_new(true).open(directory.path().join("LOCK"))?;
                fs2::FileExt::try_lock_exclusive(&cache_lock)?;
                *held=Some(InferenceWeightCache{directory,_lock:cache_lock,scope:scope.clone(),records:BTreeMap::new(),spans:BTreeMap::new(),bytes:0,metadata:0});
            }
            let cache=held.as_ref().unwrap();
            let growth=cache_metadata.saturating_sub(cache.metadata);
            numeric.reserve(growth)?;
            Some(WeightCacheBinding{shared:self.cache.clone(),directory:cache.directory.path().to_owned(),scope,maximum:self.maximum/4,
                metadata:cache_metadata,entries:ceiling.saturating_sub(entries)/4})
        }else{None};
        let directory=tempfile::Builder::new().prefix("invocation-").rand_bytes(24).tempdir_in(&self.root)?;
        let metadata=(numeric.max_bytes/8).min(32<<20);
        if metadata<64<<10{return Err("E_RESOURCE_EXHAUSTED: inference spill index grant".into());}
        numeric.reserve(metadata)?;
        let mut store=Storage::open(directory.path(),available,None,b)?;
        store.weight_cache=binding;
        store.entry_limit=store.entry_limit.min(ceiling.saturating_sub(entries).saturating_sub(1));
        store.admit_metadata(metadata)?;
        // Disk transfers and output publication have separate observable
        // counters but share the caller's total output grant.
        let writes=self.writes.min(b.limits.output_bytes.saturating_sub(b.output_bytes));
        store.grant(reads.clone(),writes)?;
        Ok(InferenceScratch{store,_directory:directory,_lock:lock,reads})
    }
}
pub(crate) struct InferenceScratch{
    pub(crate) store:Storage,_directory:tempfile::TempDir,_lock:File,reads:Arc<operative::ReadMeter>,
}
impl InferenceScratch{
    pub(crate) fn written(&self)->u64{self.store.written()}
    pub(crate) fn reads(&self)->Arc<operative::ReadMeter>{self.reads.clone()}
    pub(crate) fn retained_weight_hits(&self)->(u64,u64){(self.store.weight_hits.load(Ordering::Acquire),self.store.weight_reused.load(Ordering::Acquire))}
}

struct Grants{reads:Arc<operative::ReadMeter>,output:u64}
/// Admit live or cumulative bytes before touching the filesystem. On error
/// unspent capacity is returned, while actual accepted writes remain charged.
struct SpanReservation<'a>{counter:&'a AtomicU64,bytes:u64}
impl<'a> SpanReservation<'a>{
    fn take(counter:&'a AtomicU64,bytes:u64,limit:u64,error:&'static str)->Result<Self>{
        counter.fetch_update(Ordering::AcqRel,Ordering::Acquire,|n|n.checked_add(bytes).filter(|sum|*sum<=limit))
            .map_err(|_|error)?;
        Ok(Self{counter,bytes})
    }
    fn keep(mut self,bytes:u64){
        // Callers supply either actual bytes bounded by the reservation, or
        // the full conservative grant if cleanup cannot confirm retirement.
        self.counter.fetch_sub(self.bytes-bytes,Ordering::AcqRel);
        self.bytes=0;
    }
}
impl Drop for SpanReservation<'_>{
    fn drop(&mut self){self.counter.fetch_sub(self.bytes,Ordering::AcqRel);}
}
pub(crate) struct Storage{
    root:PathBuf,shared_scope:Option<PathBuf>,shared_locator:OnceLock<Option<Mutex<DurableSharedLocator>>>,maximum:u64,used:AtomicU64,written:AtomicU64,
    metadata:AtomicU64,metadata_limit:AtomicU64,entries:AtomicU64,entry_limit:u64,
    references:Mutex<BTreeMap<String,Value>>,pinned:BTreeSet<String>,created:Mutex<BTreeMap<String,Option<[u64;9]>>>,grants:Mutex<Option<Grants>>,result:Mutex<Option<String>>,
    zero_page:Mutex<Option<(Value,[u64;9])>>,
    weight_cache:Option<WeightCacheBinding>,external_weights:Mutex<BTreeSet<String>>,checked_weights:Mutex<BTreeSet<String>>,weight_hits:AtomicU64,weight_reused:AtomicU64,
}
impl Storage{
    /// The caller holds the existing learning-work exclusive lock throughout
    /// this capability's lifetime. Only signed previous checkpoint spans enter
    /// the initial read set; all other readable spans are created by this call.
    pub(super) fn open(root:&Path,maximum:u64,checkpoint:Option<&Value>,b:&mut Budget<'_>)->Result<Self>{
        Self::open_with_retention(root,maximum,checkpoint,None,b)
    }
    pub(super) fn open_with_retention(root:&Path,maximum:u64,checkpoint:Option<&Value>,
        history:Option<super::learning_cycle::VerifiedHistory<'_>>,b:&mut Budget<'_>)->Result<Self>{
        if history.as_ref().is_some_and(|verified|verified.root()!=root){
            return Err("E_PERMISSION: verified numerical retention belongs to another journal".into());
        }
        let invocation=root.file_name().and_then(|v|v.to_str()).is_some_and(|s|s.starts_with("invocation-"));
        // Scratch recovery also visits the root lock and invocation directory.
        let ceiling=super::learning_cycle::Work::entry_limit(maximum);
        let entry_limit=if invocation{ceiling.saturating_sub(2)}else{ceiling};
        let scanned=(||->Result<(u64,u64)>{
            let mut used=0u64;let mut files=0u64;
            for entry in std::fs::read_dir(root)?{
                if history.is_some(){b.branch()?;}else{b.charge(1,0)?;}files+=1;if files>entry_limit{return Err("E_RESOURCE_EXHAUSTED: bounded learning-work file index".into());}
                let entry=entry?;if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected acquisition work entry".into());}
                // The caller holds Work's exclusive lock. This namespace is
                // never published in a signed state. A killed process may leave
                // scratch behind; canonical spans and old signed states stay intact.
                let name=entry.file_name();let name=name.to_str().ok_or("E_ENCODING: learning-work file name")?;
                if let Some(history)=history.as_ref(){
                    if let Some(sha)=name.strip_prefix("acquisition-span-"){
                        if Digest::from_str(sha)?.to_string()!=sha{return Err("E_INTEGRITY: historical span name".into());}
                        if !history.protects(sha){std::fs::remove_file(entry.path())?;files-=1;continue;}
                    }
                }
                if let Some(sha)=name.strip_prefix("acquisition-scratch-").or_else(||name.strip_prefix("acquisition-stage-")){
                    if Digest::from_str(sha)?.to_string()!=sha{return Err("E_INTEGRITY: scratch content identity".into());}
                    std::fs::remove_file(entry.path())?;files-=1;continue;
                }
                // The exclusive learning-work lock also protects disposable
                // mutable adjoints. They never enter a signed checkpoint.
                if let Some(id)=name.strip_prefix("acquisition-adjoint-"){
                    if id.len()!=24||!id.bytes().all(|v|v.is_ascii_alphanumeric()){return Err("E_INTEGRITY: private adjoint scratch name".into());}
                    std::fs::remove_file(entry.path())?;files-=1;continue;
                }
                used=used.checked_add(entry.metadata()?.len()).ok_or("E_LIMIT: retained acquisition storage")?;
            }
            Ok((used,files))
        })();
        // Keep the durability barrier of explicit numerical retirement,
        // even on a partial cleanup error. Unprotected spans have no
        // authority; all verified live roots remain untouched.
        let synced=if history.is_some(){File::open(root).and_then(|directory|directory.sync_all())}else{Ok(())};
        let (used,files)=scanned?;synced?;
        drop(history);
        if used>maximum{return Err("E_RESOURCE_EXHAUSTED: actual learning work exceeds retained storage grant".into());}
        let mut references=BTreeMap::new();
        // Preflight each distinct immutable reference before cloning into the
        // map; the caller will also apply its narrower persistent index grant.
        let mut metadata=8192u64;
        if let Some(checkpoint)=checkpoint{
            for row in checkpoint["parameters"].as_object().ok_or("E_INTEGRITY: exact continued parameter set")?.values(){
                for name in ["tensor","first","second"]{for reference in row[name]["nativeSpans"].as_array().into_iter().flatten(){
                    b.branch()?;span_path(root,reference)?;let sha=operative::field(reference,"sha256")?.to_owned();
                    if let Some(prior)=references.get(&sha){
                        if prior!=reference{return Err("E_INTEGRITY: inconsistent continued native span identity".into());}
                        continue;
                    }
                    metadata=metadata.checked_add(crate::native_program::value_bytes(reference,b.limits.memory_bytes,0)?)
                        .and_then(|n|n.checked_add(sha.len()as u64+896)).filter(|n|*n<=b.limits.memory_bytes)
                        .ok_or("E_RESOURCE_EXHAUSTED: actual acquisition span index")?;
                    references.insert(sha,reference.clone());
                }}
            }
        }
        let pinned=references.keys().cloned().collect();
        Ok(Self{root:root.into(),shared_scope:shared_scope(root),shared_locator:OnceLock::new(),maximum,entries:AtomicU64::new(files),entry_limit,used:AtomicU64::new(used),written:AtomicU64::new(0),metadata:AtomicU64::new(metadata),metadata_limit:AtomicU64::new(0),references:Mutex::new(references),pinned,created:Mutex::new(BTreeMap::new()),grants:Mutex::new(None),result:Mutex::new(None),zero_page:Mutex::new(None),weight_cache:None,external_weights:Mutex::new(BTreeSet::new()),checked_weights:Mutex::new(BTreeSet::new()),weight_hits:AtomicU64::new(0),weight_reused:AtomicU64::new(0)})
    }
    pub(super) fn admit_metadata(&self,maximum:u64)->Result<()> {
        if self.metadata.load(Ordering::Acquire)>maximum||self.metadata_limit.compare_exchange(0,maximum,Ordering::AcqRel,Ordering::Acquire).is_err(){
            return Err("E_RESOURCE_EXHAUSTED: exact retained acquisition span index allowance".into());
        }Ok(())
    }
    pub(super) fn grant(&self,reads:Arc<operative::ReadMeter>,output:u64)->Result<()>{
        let mut grant=self.grants.lock().map_err(|_|"E_INTERNAL: acquisition storage grant")?;
        if grant.is_some(){return Err("E_PERMISSION: acquisition storage grant cannot be rebound".into());}
        *grant=Some(Grants{reads,output});Ok(())
    }
    pub(super) fn written(&self)->u64{self.written.load(Ordering::Acquire)}
    fn charge_read(&self,count:u64,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        b.charge(count.checked_mul(3).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: acquisition read work")?,c)?;
        self.grants.lock().map_err(|_|"E_INTERNAL: acquisition read grant")?.as_ref().ok_or("E_PERMISSION: actual acquisition I/O capability")?.reads.reserve(count)
    }
    fn authorize(&self,reference:&Value)->Result<()> {
        let key=operative::field(reference,"sha256")?;
        if self.references.lock().map_err(|_|"E_INTERNAL: acquisition span scope")?.get(key)!=Some(reference){
            return Err("E_PERMISSION: native acquisition span is outside this exact checkpoint capability".into());
        }Ok(())
    }
    // Only canonical read-only files, already authorized by this exact
    // checkpoint, are eligible. Linux/Android inode, ctime, mtime and
    // permissions detect replacement or mutation; on other platforms the
    // default path rehashes the bytes. Active tensor/slot reads still verify
    // every span's content, regardless of this validation memo.
    #[cfg(unix)]
    fn verification_fingerprint(&self,record:&Value,variance:bool,b:&mut NumericBudget,c:&AtomicBool)->Result<Option<[u8;32]>>{
        use std::os::unix::fs::MetadataExt;
        let mut digest=Sha256::new();digest.update(b"asterion.private-immutable-record-verification/1");
        digest.update(self.root.as_os_str().as_encoded_bytes());digest.update([variance as u8]);
        let mut writer=FingerprintWriter{hash:&mut digest,bytes:0};
        serde_json::to_writer(&mut writer,record)?;b.charge(writer.bytes.div_ceil(16)+1,c)?;
        for reference in record["nativeSpans"].as_array().ok_or("E_INTEGRITY: retained native record spans")?{
            b.charge(32,c)?;self.authorize(reference)?;
            let key=operative::field(reference,"sha256")?;
            if self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.contains_key(key)||self.external_weights.lock().map_err(|_|"E_INTERNAL: native retained weight scope")?.contains(key){return Ok(None);}
            let path=span_path(&self.root,reference)?;
            let meta=std::fs::symlink_metadata(path)?;
            if !meta.file_type().is_file()||meta.len()!=size(reference)?{return Err("E_INTEGRITY: immutable acquisition span type/extent changed".into());}
            if meta.mode()&0o222!=0{return Ok(None);}
            for item in [meta.dev(),meta.ino(),meta.len(),meta.nlink(),meta.mode()as u64,
                meta.mtime()as u64,meta.mtime_nsec()as u64,meta.ctime()as u64,meta.ctime_nsec()as u64]{
                digest.update(item.to_le_bytes());
            }
        }
        Ok(Some(digest.finalize().into()))
    }
    #[cfg(not(unix))]
    fn verification_fingerprint(&self,_record:&Value,_variance:bool,_b:&mut NumericBudget,_c:&AtomicBool)->Result<Option<[u8;32]>>{Ok(None)}
    fn read_span(&self,reference:&Value,b:&mut NumericBudget,c:&AtomicBool,consume:impl FnMut(&[u8])->Result<()>)->Result<()> {
        self.authorize(reference)?;let canonical=span_path(&self.root,reference)?;
        let key=operative::field(reference,"sha256")?;
        let path=if self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.contains_key(key){scratch_path(&self.root,reference)?}
            else if self.external_weights.lock().map_err(|_|"E_INTERNAL: native retained weight scope")?.contains(key){
                scratch_path(&self.weight_cache.as_ref().ok_or("E_PERMISSION: absent exact retained weight binding")?.directory,reference)?
            }else{canonical};
        self.read_span_at(reference,&path,b,c,consume)
    }
    fn read_span_at(&self,reference:&Value,path:&Path,b:&mut NumericBudget,c:&AtomicBool,mut consume:impl FnMut(&[u8])->Result<()>)->Result<()> {
        let expected=size(reference)?;
        let metadata=std::fs::symlink_metadata(path)?;
        if !metadata.file_type().is_file()||metadata.len()!=expected{return Err("E_INTEGRITY: immutable acquisition span type/extent changed".into());}
        let mut file=File::open(path)?;let mut raw=Sha256::new();let mut native=chunk_hash(expected);let mut remaining=expected;let mut buffer=[0u8;65536];
        b.reserve(buffer.len()as u64)?;
        let result=(||->Result<()>{
            while remaining>0{
                let count=usize::try_from(remaining.min(buffer.len()as u64))?;self.charge_read(count as u64,b,c)?;
                file.read_exact(&mut buffer[..count])?;raw.update(&buffer[..count]);native.update(&buffer[..count]);consume(&buffer[..count])?;remaining-=count as u64;
            }
            self.charge_read(1,b,c)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0{return Err("E_CONFLICT: acquired native span grew while being read".into());}
            if format!("{:x}",raw.finalize())!=operative::field(reference,"sha256")?||format!("{:x}",native.finalize())!=operative::field(reference,"nativeDigest")?{
                return Err("E_INTEGRITY: acquired native bytes differ from the actual signed checkpoint".into());
            }Ok(())
        })();b.release(buffer.len()as u64);result
    }
    // A competing application can consume free space after Android
    // preflight. Recheck for every new payload and dirty gradient page.
    fn admit_device_write(&self,_bytes:u64)->Result<()>{
        #[cfg(target_os="android")]
        {
            let free=fs2::available_space(&self.root)?;
            if _bytes>free.saturating_sub((64u64<<20).max(free/20)){
                return Err("E_RESOURCE_EXHAUSTED: phone recovery reserve reached during native spill".into());
            }
        }
        Ok(())
    }
    // Newly produced scratch bytes are sealed before admission. Their
    // physical stamp is invocation-local evidence only; a changed inode,
    // permission or timestamp forces full digest verification, and result
    // publication and actual tensor consumption still verify their bytes.
    #[cfg(unix)]
    fn produced_stamp(path:&Path,bytes:u64)->Option<[u64;9]>{
        std::fs::symlink_metadata(path).ok().and_then(|meta|zero_file_stamp(&meta,bytes))
    }
    #[cfg(not(unix))]
    fn produced_stamp(_:&Path,_:u64)->Option<[u64;9]>{None}
    // The caller has scanned every byte of this exact full positive-zero
    // page. Across unrelated output builders in the same exclusive job,
    // reuse its authenticated immutable descriptor without rehashing or
    // reopening a megabyte of identical Adam slots. A changed inode or
    // retired scratch capability invalidates the memo; nothing in the
    // signed representation, optimizer precision or subsequent readback changes.
    fn save_proven_zero_page(&self,raw:&[u8],b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        if raw.len()!=1<<20{return Err("E_INVARIANT: full positive-zero page".into());}
        let mut memo=self.zero_page.lock().map_err(|_|"E_INTERNAL: positive-zero page memo")?;
        if let Some((reference,stamp))=memo.as_ref(){
            if self.authorize(reference).is_ok(){
                let key=operative::field(reference,"sha256")?;
                let owned=self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.contains_key(key);
                let path=if owned{scratch_path(&self.root,reference)?}else{span_path(&self.root,reference)?};
                if Self::produced_stamp(&path,raw.len()as u64)==Some(*stamp){
                    b.charge(64,c)?;return Ok(reference.clone());
                }
            }
        }
        *memo=None;
        let reference=self.save_span(raw,b,c)?;
        let key=operative::field(&reference,"sha256")?;
        let created=self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.get(key).copied();
        if let Some(stamp)=created.flatten(){
            let path=scratch_path(&self.root,&reference)?;
            if Self::produced_stamp(&path,raw.len()as u64)==Some(stamp){
                *memo=Some((reference.clone(),stamp));
            }
        }else if created.is_none(){
            let path=span_path(&self.root,&reference)?;
            if let Some(stamp)=Self::produced_stamp(&path,raw.len()as u64){
                // The inherited canonical page must be bound on both sides
                // of an actual authenticated read before its stamp is trusted.
                self.read_span_at(&reference,&path,b,c,|_|Ok(()))?;
                if Self::produced_stamp(&path,raw.len()as u64)==Some(stamp){
                    *memo=Some((reference.clone(),stamp));
                }
            }
        }
        Ok(reference)
    }
    /// Authenticate a repeated positive-zero record by checking each
    /// distinct actual immutable page once. The independent deterministic
    /// full zero digest is already known from exact zero construction. No
    /// cached digest supplies authority for missing bytes or a nonzero page.
    fn known_positive_zero_record(&self,record:&Value,shape:&[usize],b:&mut NumericBudget,c:&AtomicBool)->Result<bool>{
        if record["dtype"]!="f64le"||integers(&record["shape"])?!=shape{return Ok(false);}
        let expected=(extent(shape)? as u64).checked_mul(8).ok_or("E_LIMIT: zero record extent")?;
        if expected==0||record["bytes"].as_u64()!=Some(expected){return Ok(false);}
        let capacity=usize::try_from(b.max_bytes/256/128).unwrap_or(usize::MAX);
        let known=ZERO_DIGESTS.get_or_init(||Mutex::new(ZeroDigestMemo::default())).lock().ok()
            .and_then(|mut memo|memo.get(expected,capacity));
        let Some(known)=known else{return Ok(false);};
        if operative::field(record,"sha256")?!=digest_text(known){return Ok(false);}
        let spans=record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: positive-zero record spans")?;
        let first=&spans[0];let page=size(first)?;
        if page%8!=0||page>1<<20||spans.len()as u64!=expected.div_ceil(page){return Ok(false);}
        let mut remaining=expected;
        for reference in spans{
            b.charge(16,c)?;self.authorize(reference)?;
            let n=remaining.min(page);
            if size(reference)?!=n||(n==page&&reference!=first){return Ok(false);}
            remaining-=n;
        }
        if remaining!=0{return Ok(false);}
        let prove=|reference:&Value,b:&mut NumericBudget|self.read_span(reference,b,c,|raw|{
            if raw.iter().any(|byte|*byte!=0){return Err("E_INTEGRITY: nonzero actual byte in positive-zero record".into());}Ok(())
        });
        prove(first,b)?;
        let last=spans.last().ok_or("E_INTEGRITY: positive-zero record tail")?;
        if last!=first{prove(last,b)?;}
        Ok(true)
    }
    fn durable_locator(&self)->Option<&Mutex<DurableSharedLocator>>{
        let scope=self.shared_scope.as_deref()?;
        self.shared_locator.get_or_init(||DurableSharedLocator::open(scope).map(Mutex::new)).as_ref()
    }
    fn shared_hint(&self,key:&str,b:&NumericBudget)->Option<PathBuf>{
        if let Some(path)=find_shared(self.shared_scope.as_deref(),key,b){return Some(path);}
        // A cheap indexed read on a restart, never a scan across journals.
        // Leave the actual numerical memory grant available for mandatory
        // reads when the advisory database cannot fit.
        if b.max_bytes.saturating_sub(b.live_bytes)<512*1024{return None;}
        let path=self.durable_locator()?.lock().ok()?.lookup(key)?;
        remember_shared(self.shared_scope.as_deref(),key,path.clone(),b);
        Some(path)
    }
    fn flush_shared_hints(&self,rows:&mut Vec<(String,PathBuf)>)->bool{
        if rows.is_empty(){return true;}
        let saved=self.durable_locator().and_then(|v|v.lock().ok()).is_some_and(|mut locator|locator.remember_batch(rows));
        rows.clear();saved
    }
    fn save_span(&self,raw:&[u8],b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        b.charge((raw.len()as u64).checked_mul(4).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: actual acquisition output work")?,c)?;
        let sha=format!("{:x}",Sha256::digest(raw));let native=Digest::chunk(ChunkKind::NATIVE,raw).to_string();
        let reference=json!({"sha256":sha,"nativeDigest":native,"bytes":raw.len()});let path=span_path(&self.root,&reference)?;
        // Reclamation takes these in the same order. No caller receives a
        // readable span capability until an exact existing file was checked
        // or the complete new scratch record was durably installed.
        let mut allowed=self.references.lock().map_err(|_|"E_INTERNAL: actual produced acquisition span")?;
        let mut created=self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?;
        if allowed.get(&sha).is_some_and(|previous|previous!=&reference){return Err("E_INTEGRITY: native acquisition span hash collision".into());}
        let extra=if allowed.contains_key(&sha){0}else{
            crate::native_program::value_bytes(&reference,b.max_bytes,0)?.checked_add(sha.len()as u64+896)
                .ok_or("E_LIMIT: actual native span index growth")?
        };
        let index=SpanReservation::take(&self.metadata,extra,self.metadata_limit.load(Ordering::Acquire),
            "E_RESOURCE_EXHAUSTED: retained acquisition span metadata")?;
        let scratch=scratch_path(&self.root,&reference)?;
        if path.exists()||scratch.exists(){
            let owned=created.contains_key(&sha);
            let reused=owned&&created.get(&sha).copied().flatten().is_some_and(|stamp|
                Self::produced_stamp(&scratch,raw.len()as u64)==Some(stamp));
            if reused{b.charge(1,c)?;}
            else{self.read_span_at(&reference,if owned{&scratch}else{&path},b,c,|_|Ok(()))?;
                if owned{created.insert(sha.clone(),Self::produced_stamp(&scratch,raw.len()as u64));}}

        }else{
            let bytes=raw.len()as u64;
            let entry=SpanReservation::take(&self.entries,1,self.entry_limit,"E_RESOURCE_EXHAUSTED: learning span directory grant")?;
            // create_new and same-directory durable::replace transfer the
            // name of one inode. No payload copy is made between stage,
            // scratch and publication. Existing canonical spans and live
            // adjoints remain independently charged throughout the transfer.
            let space=SpanReservation::take(&self.used,bytes,self.maximum,
                "E_RESOURCE_EXHAUSTED: immutable acquisition span storage")?;
            let optional_read=self.grants.lock().map_err(|_|"E_INTERNAL: acquisition read grant")?.as_ref().is_some_and(|grant|
                // Keep at least two additional actual span reads available
                // for the required publication and consumption path.
                grant.reads.remaining()>=bytes.saturating_add(1).saturating_mul(3)&&
                b.max_work.saturating_sub(b.work)>=bytes.saturating_mul(16)&&
                b.max_bytes.saturating_sub(b.live_bytes)>=65536);
            if let Some(candidate)=optional_read.then(||self.shared_hint(&sha,b)).flatten(){
                // Share only exact newly produced bytes. This is not an
                // authority to import a different journal's values or grant;
                // both the current raw SHA and native chunk hash are known.
                if shareable_span(&candidate,bytes).unwrap_or(false)&&self.admit_device_write(4096).is_ok()&&
                    std::fs::hard_link(&candidate,&scratch).is_ok(){
                    let verified=(||->Result<()>{
                        if !shareable_span(&scratch,bytes)?{return Err("E_INTEGRITY: shared acquisition span is writable".into());}
                        self.read_span_at(&reference,&scratch,b,c,|_|Ok(()))?;
                        operative::durable::sync_directory(&self.root)?;Ok(())
                    })();
                    match verified{
                        Ok(())=>{
                            entry.keep(1);space.keep(bytes);
                            created.insert(sha.clone(),Self::produced_stamp(&scratch,bytes));
                            allowed.insert(sha,reference.clone());index.keep(extra);return Ok(reference);
                        }
                        Err(error)=>{
                            if std::fs::remove_file(&scratch).is_err(){entry.keep(1);space.keep(bytes);return Err(error);}
                            if c.load(Ordering::Relaxed){return Err(error);}
                            // The original computation remains authoritative;
                            // an unavailable shared locator cannot replace it.
                        }
                    }
                }
            }
            self.admit_device_write(bytes)?;
            let maximum=self.grants.lock().map_err(|_|"E_INTERNAL: retained output capability")?.as_ref()
                .ok_or("E_PERMISSION: retained acquisition output capability")?.output;
            let writes=SpanReservation::take(&self.written,bytes,maximum,
                "E_RESOURCE_EXHAUSTED: actual retained acquisition output grant")?;
            let staging=self.root.join(format!("acquisition-stage-{sha}"));
            // If create_new fails, do not delete the conflicting object.
            let mut output=std::fs::OpenOptions::new().write(true).create_new(true).open(&staging)?;
            let mut written=0usize;
            let result=(||->Result<()>{
                while written<raw.len(){
                    b.charge(1,c)?;
                    let end=written.saturating_add(64<<10).min(raw.len());
                    let chunk=&raw[written..end];
                    b.charge(chunk.len()as u64,c)?;
                    append_fresh_pages(&mut output,chunk,&mut written)?;
                }
                output.set_len(bytes)?;
                #[cfg(unix)]{
                    use std::os::unix::fs::PermissionsExt;
                    let mut permissions=output.metadata()?.permissions();
                    permissions.set_mode(permissions.mode()&!0o222);output.set_permissions(permissions)?;
                }
                output.sync_all()?;drop(output);
                b.charge(1,c)?;
                operative::durable::replace(&staging,&scratch)
            })();
            writes.keep(written as u64);
            if let Err(error)=result{
                // replace() can report a directory sync failure after its
                // rename. Both names are private; no record escaped. Return
                // live capacity only once their absence is established.
                let retired=|path:&Path|match std::fs::remove_file(path){
                    Ok(())=>true,Err(e)=>e.kind()==std::io::ErrorKind::NotFound,
                };
                let stage_retired=retired(&staging);
                let scratch_retired=retired(&scratch);
                if !stage_retired||!scratch_retired{entry.keep(1);space.keep(bytes);}
                return Err(error);
            }
            entry.keep(1);space.keep(bytes);created.insert(sha.clone(),Self::produced_stamp(&scratch,bytes));
        }
        allowed.insert(sha,reference.clone());index.keep(extra);Ok(reference)
    }
    // Read only overlapping immutable spans. Each overlapping span is
    // authenticated in full; the enclosing record is verified before a paged
    // reader starts. No mmap or untrusted offset enters the vendor runtime.
    fn read_range(&self,record:&Value,width:usize,dtype:&str,start:usize,count:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<u8>>{
        let shape=integers(&record["shape"])?;
        let total=extent(&shape)?;
        if record["dtype"]!=dtype||count==0||start.checked_add(count).is_none_or(|z|z>total)||
            record["bytes"].as_u64()!=Some((total as u64).checked_mul(width as u64).ok_or("E_LIMIT: ranged extent")?){
            return Err("E_INTEGRITY: ranged tensor representation".into());
        }
        let begin=(start as u64).checked_mul(width as u64).ok_or("E_LIMIT: ranged offset")?;
        let length=count.checked_mul(width).ok_or("E_LIMIT: ranged buffer")?;
        let end=begin.checked_add(length as u64).ok_or("E_LIMIT: ranged end")?;
        let mut result=Vec::new();result.try_reserve_exact(length)?;
        let mut offset=0u64;
        for span in record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: ranged native spans")?{
            b.charge(1,c)?;let n=size(span)?;
            if n>1<<20||n%width as u64!=0{return Err("E_INTEGRITY: aligned bounded span".into());}
            let next=offset.checked_add(n).ok_or("E_LIMIT: ranged span offset")?;
            if offset<end&&next>begin{
                let mut pos=offset;
                self.read_span(span,b,c,|raw|{
                    let finish=pos.checked_add(raw.len()as u64).ok_or("E_LIMIT: ranged chunk")?;
                    let lo=begin.max(pos);let hi=end.min(finish);
                    if lo<hi{result.extend_from_slice(&raw[(lo-pos)as usize..(hi-pos)as usize]);}
                    pos=finish;Ok(())
                })?;
                if pos!=next{return Err("E_INTEGRITY: ranged native span coverage".into());}
            }
            offset=next;
        }
        if offset!=record["bytes"].as_u64().unwrap_or(0)||result.len()!=length{return Err("E_INTEGRITY: ranged tensor coverage".into());}
        Ok(result)
    }
    fn charge_scratch_write(&self,n:u64,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        b.charge(n.checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: private adjoint write work")?,c)?;
        self.admit_device_write(n)?;
        let maximum=self.grants.lock().map_err(|_|"E_INTERNAL: acquisition scratch grant")?.as_ref().ok_or("E_PERMISSION: private adjoint I/O capability")?.output;
        self.written.fetch_update(Ordering::AcqRel,Ordering::Acquire,|v|v.checked_add(n).filter(|z|*z<=maximum)).map_err(|_|"E_RESOURCE_EXHAUSTED: bounded acquisition scratch writes")?;
        Ok(())
    }
    fn write_blocks<T>(&self,shape:&[usize],width:usize,dtype:&str,fill:&mut dyn FnMut(usize,usize,&mut NumericBudget,&AtomicBool)->Result<Vec<T>>,encode:impl Fn(T,&mut Vec<u8>)->Result<()>,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        let count=extent(shape)?;if count==0||shape.len()>16{return Err("E_TYPE: blocked numerical extent".into());}
        // Room for the returned values, their bytes, and the Builder's fixed
        // native span buffer. The caller separately admits its own caches.
        let block=((b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(2<<20)/4)/(width as u64)).min(65536)as usize;
        if block==0{return Err("E_RESOURCE_EXHAUSTED: blocked numerical output buffer".into());}
        b.reserve((1<<20)+(block as u64)*(width as u64)*3+65536)?;
        let mut builder=Builder::new();
        for start in (0..count).step_by(block){
            let n=(count-start).min(block);
            let values=b.with_live_scope(|b|fill(start,n,b,c))?;
            if values.len()!=n{return Err("E_INVARIANT: incomplete blocked numerical output".into());}
            let mut raw=Vec::new();raw.try_reserve_exact(n.checked_mul(width).ok_or("E_LIMIT: blocked encoded span")?)?;
            for value in values{encode(value,&mut raw)?;}
            builder.push(self,&raw,b,c)?;
        }
        builder.finish(self,shape,dtype,b,c)
    }
    fn save(&self,count:usize,width:usize,shape:&[usize],dtype:&str,work_per_element:u64,b:&mut NumericBudget,c:&AtomicBool,mut element:impl FnMut(usize,&mut Vec<u8>)->Result<()>)->Result<Value>{
        if extent(shape)?!=count||shape.contains(&0)||shape.len()>16{return Err("E_TYPE: exact native acquisition tensor extent".into());}
        let size=u64::try_from(count)?.checked_mul(width as u64).ok_or("E_LIMIT: acquisition tensor bytes")?;
        let capacity=usize::try_from((b.max_bytes.saturating_sub(b.live_bytes)/4).min(1<<20).min(size))?/width*width;
        if capacity<width{return Err("E_RESOURCE_EXHAUSTED: actual acquisition span buffer".into());}
        b.reserve((capacity as u64).checked_mul(3).ok_or("E_LIMIT: acquisition span workspace")?)?;
        let result=(||->Result<Value>{
            let mut raw=Vec::new();raw.try_reserve_exact(capacity)?;let mut full=Sha256::new();let mut spans=Vec::new();
            for index in 0..count{
                if index%1024==0{b.charge(((count-index).min(1024)as u64).checked_mul(work_per_element).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: streamed initializer work")?,c)?;}element(index,&mut raw)?;
                if raw.len()==capacity||index+1==count{
                    b.reserve(2048)?;full.update(&raw);let reference=self.save_span(&raw,b,c)?;
                    spans.push(reference);raw.clear();
                }
            }
            let mut record=json!({"dtype":dtype,"shape":shape,"bytes":size,"sha256":format!("{:x}",full.finalize())});
            record["nativeSpans"]=Value::Array(spans);Ok(record)
        })();b.release(capacity as u64*3);result
    }
    fn read(&self,record:&Value,width:usize,shape:&[usize],dtype:&str,b:&mut NumericBudget,c:&AtomicBool,mut element:impl FnMut(&[u8])->Result<()>)->Result<()> {
        if record["dtype"]!=dtype||integers(&record["shape"])?!=shape{return Err("E_INTEGRITY: actual acquired native representation differs".into());}
        let expected=u64::try_from(extent(shape)?)?.checked_mul(width as u64).ok_or("E_LIMIT: actual acquired tensor extent")?;
        if record["bytes"].as_u64()!=Some(expected){return Err("E_INTEGRITY: acquired tensor byte coverage".into());}
        let mut total=0u64;let mut full=Sha256::new();
        for reference in record["nativeSpans"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: actual acquisition spans")?{
            let size=size(reference)?;if size%(width as u64)!=0{return Err("E_INTEGRITY: acquired span scalar alignment".into());}
            total=total.checked_add(size).filter(|n|*n<=expected).ok_or("E_INTEGRITY: acquired parameter span overrun")?;
            self.read_span(reference,b,c,|block|{full.update(block);for word in block.chunks_exact(width){element(word)?;}Ok(())})?;
        }
        if total!=expected||format!("{:x}",full.finalize())!=operative::field(record,"sha256")?{return Err("E_INTEGRITY: complete acquired native tensor hash/extent".into());}Ok(())
    }
    pub(super) fn verify_result(&self,result:&Value,b:&mut Budget<'_>)->Result<()> {
        let resident=crate::native_program::value_bytes(result,b.limits.memory_bytes,0)?;
        let scratch=operative::canonical_scratch(result,&mut |n|b.charge(n,0))?;
        if resident.checked_add(scratch).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: acquisition result verification workspace".into());
        }
        let actual=operative::digest_metered("native-acquisition-result",result,&mut |n|b.charge(n,0))?;
        if self.result.lock().map_err(|_|"E_INTERNAL: observed native acquisition result")?.as_ref()!=Some(&actual){
            return Err("E_INTEGRITY: portable acquisition return differs from the actually executed numerical acquisition".into());
        }Ok(())
    }
    /// Persist an authenticated inherited/initialized seed without producing
    /// an acquisition-result attestation or inventing a completed optimizer run.
    pub(super) fn persist_seed(&self,checkpoint:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let rows=checkpoint["parameters"].as_object().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: seed parameter bank")?;
        for row in rows.values(){
            b.charge(1,c)?;
            if row["step"].as_u64().is_none()||row["acquisition"]["updates"]!=row["step"]{
                return Err("E_INTEGRITY: explicit seed learning clock".into())
            }
            for (key,dtype) in [("tensor","f32le"),("first","f64le"),("second","f64le")]{
                if row[key]["dtype"]!=dtype||row[key]["shape"]!=row["tensor"]["shape"]{
                    return Err("E_INTEGRITY: seed master and optimizer representations differ".into())
                }
            }
            self.validate_record(&row["tensor"],false,b,c)?;
            // Identical immutable optimizer records have exactly the same
            // shape, full digest and ordered authorized spans. The stronger
            // variance validation authenticates both records in one scan.
            self.validate_record(&row["second"],true,b,c)?;
            if row["first"]!=row["second"]{self.validate_record(&row["first"],false,b,c)?;}
        }
        self.publish_parameters(checkpoint,b,c)
    }
    fn publish_parameters(&self,checkpoint:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        b.with_live_scope(|b|{
            // Only the exact returned checkpoint can make numerical spans
            // durable. Scratch-only activations and intermediate gradients
            // cannot be referenced by a published state or by another call.
            let mut records=Vec::new();
            if let Some(rows)=checkpoint["parameters"].as_object(){
                let pointers=(rows.len()as u64).checked_mul((3*std::mem::size_of::<&Value>())as u64).and_then(|n|n.checked_add(512))
                    .ok_or("E_LIMIT: checkpoint publication record index")?;
                b.reserve(pointers)?;
                records.try_reserve_exact(rows.len().checked_mul(3).ok_or("E_LIMIT: checkpoint publication record count")?)?;
                for row in rows.values(){b.charge(1,c)?;for name in ["tensor","first","second"]{records.push(&row[name]);}}
            }
            self.retain_live(&records,b,c)?;
            // Index only canonical published paths, in short transactions.
            // No numerical bytes or retained logical grant change. A bounded
            // batch is a scratch optimization, not a model/capacity ceiling.
            let mut shared_hints=Vec::<(String,PathBuf)>::new();
            let mut hint_capacity=if self.shared_scope.is_some(){(b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(2<<20)/16384).min(128)as usize}else{0};
            if hint_capacity>0{
                // Leave the mandatory span verification and publication
                // workspace untouched if the optional locator cannot fit.
                if shared_hints.try_reserve_exact(hint_capacity).is_err(){hint_capacity=0;}
                else{b.reserve(hint_capacity as u64*1024)?;}
            }
            // Older accepted editions may predate the durable locator.
            // Backfill their signed canonical readonly paths once while
            // already traversing the actual checkpoint; no payload reads
            // or directory-wide search. The future reuse still verifies
            // complete raw bytes. Publication of new pages adds its hints
            // directly, even when the backfill marker already exists.
            let backfill=hint_capacity>0&&self.durable_locator().and_then(|v|v.lock().ok()).is_some_and(|v|v.needs_backfill(&self.root));
            let mut hints_saved=true;
            for record in records{
                for span in record["nativeSpans"].as_array().ok_or("E_INTEGRITY: result checkpoint spans")?{
                    b.charge(1,c)?;self.authorize(span)?;
                    let key=operative::field(span,"sha256")?;
                    let present=self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.contains_key(key);
                    if !present{
                        if backfill{
                            let canonical=span_path(&self.root,span)?;
                            // Old writable or missing files cannot be linked.
                            // The hint never replaces actual validation on use.
                            if shareable_span(&canonical,size(span)?).unwrap_or(false){
                                shared_hints.push((key.to_owned(),canonical));
                                if shared_hints.len()==hint_capacity{hints_saved &= self.flush_shared_hints(&mut shared_hints);}
                            }
                        }
                        continue;
                    }
                    self.read_span(span,b,c,|_|Ok(()))?;
                    let canonical=span_path(&self.root,span)?;let scratch=scratch_path(&self.root,span)?;
                    if canonical.exists(){return Err("E_CONFLICT: canonical span appeared inside exclusive work transaction".into());}
                    // Only newly produced canonical assets are sealed. They
                    // are never edited in place; future updates name a new
                    // digest. Unix unlink still permits normal retirement.
                    #[cfg(unix)]{
                        use std::os::unix::fs::PermissionsExt;
                        let mut permissions=std::fs::metadata(&scratch)?.permissions();
                        if permissions.mode()&0o222!=0{
                            permissions.set_mode(permissions.mode()&!0o222);
                            std::fs::set_permissions(&scratch,permissions)?;
                        }
                        // Shared immutable links must never modify another
                        // journal's already sealed inode permissions.
                        File::open(&scratch)?.sync_all()?;
                    }
                    operative::durable::replace(&scratch,&canonical)?;
                    remember_shared(self.shared_scope.as_deref(),key,canonical.clone(),b);
                    if hint_capacity>0{
                        shared_hints.push((key.to_owned(),canonical));
                        if shared_hints.len()==hint_capacity{hints_saved &= self.flush_shared_hints(&mut shared_hints);}
                    }
                    self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.remove(key);
                }
            }
            hints_saved &= self.flush_shared_hints(&mut shared_hints);
            if backfill&&hints_saved{
                if let Some(locator)=self.durable_locator().and_then(|v|v.lock().ok()){locator.finish_backfill(&self.root);}
            }
            if !self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?.is_empty(){
                return Err("E_INVARIANT: unpublished scratch retained by acquisition".into());
            }
            Ok(())
        })
    }
    pub(super) fn descriptor(&self,record:&Value,shape:&Value,dtype:&str,width:u64,b:&mut Budget<'_>)->Result<(Value,Vec<Value>)>{
        if record["dtype"]!=dtype||&record["shape"]!=shape{return Err("E_INTEGRITY: acquired parameter/optimizer representation differs from its owned graph".into());}
        let expected=u64::try_from(extent(&integers(shape)?)?)?.checked_mul(width).ok_or("E_LIMIT: actual acquired parameter extent")?;
        if record["bytes"].as_u64()!=Some(expected){return Err("E_INTEGRITY: acquired native descriptor extent".into());}
        let sha=operative::field(record,"sha256")?;Digest::from_str(sha)?;let mut chunks=Vec::new();let mut emitted=Vec::new();let mut total=0u64;
        for reference in record["nativeSpans"].as_array().ok_or("E_INCOMPLETE: actual native acquisition span list")?{
            b.branch()?;self.authorize(reference)?;let bytes=size(reference)?;
            total=total.checked_add(bytes).filter(|n|*n<=expected).ok_or("E_INTEGRITY: acquired native span descriptor overrun")?;
            chunks.push(json!({"chunk":reference["nativeDigest"],"kind":ChunkKind::NATIVE.0,"bytes":bytes}));
            emitted.push(json!({"kind":ChunkKind::NATIVE.0,"acquisitionSpan":reference}));
        }
        if total!=expected{return Err("E_INTEGRITY: acquired native spans incompletely cover the actual tensor".into());}
        Ok((json!({"dtype":if dtype=="f32le"{"<f4"}else{dtype},"shape":shape,"bytes":expected,"sha256":sha,"chunks":chunks}),emitted))
    }
}

/// Sequential cursor: verify each span and the complete record digest, even
/// when the consumer takes sub-span batches. Never expose a mutable file view.
struct Cursor<'a>{storage:&'a Storage,record:&'a Value,spans:&'a [Value],index:usize,offset:usize,buffer:Vec<u8>,full:Sha256,read:u64,expected:u64,width:usize}
impl<'a> Cursor<'a>{
    fn new(storage:&'a Storage,record:&'a Value,shape:&[usize],width:usize,dtype:&str)->Result<Self>{
        if record["dtype"]!=dtype||integers(&record["shape"])?!=shape{return Err("E_INTEGRITY: streamed optimizer representation".into());}
        let expected=(extent(shape)? as u64).checked_mul(width as u64).ok_or("E_LIMIT: streamed optimizer extent")?;
        let spans=record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: streamed optimizer spans")?;
        if expected==0||record["bytes"].as_u64()!=Some(expected){return Err("E_INTEGRITY: streamed optimizer coverage".into());}
        let mut total=0u64;for span in spans{let n=size(span)?;if n>1<<20||n%width as u64!=0{return Err("E_INTEGRITY: bounded aligned checkpoint span".into());}total=total.checked_add(n).ok_or("E_LIMIT: optimizer spans")?;}
        if total!=expected{return Err("E_INTEGRITY: streamed optimizer total extent".into());}
        Ok(Self{storage,record,spans,index:0,offset:0,buffer:Vec::new(),full:Sha256::new(),read:0,expected,width})
    }
    fn window(&self,b:&mut NumericBudget,c:&AtomicBool)->Result<u64>{
        let mut largest=0u64;
        for (index,span) in self.spans.iter().enumerate(){
            if index%1024==0{b.charge((self.spans.len()-index).min(1024)as u64,c)?;}
            largest=largest.max(size(span)?);
        }
        Ok(largest)
    }
    fn take(&mut self,n:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<u8>>{
        let bytes=n.checked_mul(self.width).ok_or("E_LIMIT: optimizer slice")?;let mut out=Vec::new();out.try_reserve_exact(bytes)?;
        while out.len()<bytes{
            if self.offset==self.buffer.len(){
                self.offset=0;
                let span=self.spans.get(self.index).ok_or("E_INTEGRITY: streamed optimizer truncation")?;
                // The previous authenticated bytes are still resident.
                // Repeat only an identical complete content descriptor under
                // this same locked capability. The full SHA still sees every
                // logical byte, including repeated positive-zero moments.
                if self.index>0 && self.spans.get(self.index-1)==Some(span) &&
                    self.buffer.len() as u64==size(span)? {
                    self.storage.authorize(span)?;
                    b.charge(size(span)?.saturating_add(1),c)?;
                }else{
                    self.buffer.clear();
                    let buffer=&mut self.buffer;
                    self.storage.read_span(span,b,c,|v|{buffer.extend_from_slice(v);Ok(())})?;
                }
                self.index+=1;
            }
            let n=(bytes-out.len()).min(self.buffer.len()-self.offset);let part=&self.buffer[self.offset..self.offset+n];
            self.full.update(part);out.extend_from_slice(part);self.offset+=n;self.read=self.read.checked_add(n as u64).ok_or("E_LIMIT: optimizer cursor")?;
        }Ok(out)
    }
    fn finish(self)->Result<()>{
        if self.read!=self.expected||self.index!=self.spans.len()||self.offset!=self.buffer.len()||format!("{:x}",self.full.finalize())!=operative::field(self.record,"sha256")?{return Err("E_INTEGRITY: streamed optimizer full digest".into());}Ok(())
    }
}
impl OrderedInput for Cursor<'_>{
    fn read(&mut self,start:usize,count:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<u8>>{
        let width=self.width as u64;
        let bytes=(count as u64).checked_mul(width).ok_or("E_LIMIT: ordered scan window")?;
        if bytes==0||(start as u64).checked_mul(width)!=Some(self.read)
            ||bytes>self.expected.saturating_sub(self.read)||bytes>b.max_bytes{
            return Err("E_INTEGRITY: ordered checkpoint scan bounds".into());
        }
        // In addition to charged file reads and both span digests, account
        // for the cumulative whole-record digest and block delivery.
        b.charge(bytes.checked_add(1).ok_or("E_LIMIT: ordered scan work")?,c)?;
        self.take(count,b,c)
    }
    fn finish(self:Box<Self>)->Result<()>{Cursor::finish(*self)}
}
struct Builder{spans:Vec<Value>,full:Sha256,bytes:u64,pending:Vec<u8>,last_zero:bool}
impl Builder{
    fn new()->Self{Self{spans:Vec::new(),full:Sha256::new(),bytes:0,pending:Vec::with_capacity(1<<20),last_zero:false}}
    fn bounded(bytes:u64)->Result<Self>{
        let mut pending=Vec::new();pending.try_reserve_exact(usize::try_from(bytes.min(1<<20))?)?;
        Ok(Self{spans:Vec::new(),full:Sha256::new(),bytes:0,pending,last_zero:false})
    }
    fn push(&mut self,store:&Storage,raw:&[u8],b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        if raw.is_empty()||raw.len()>1<<20{return Err("E_LIMIT: optimizer output span".into());}
        self.full.update(raw);self.bytes=self.bytes.checked_add(raw.len()as u64).ok_or("E_LIMIT: optimizer output extent")?;
        for part in raw.chunks(1<<20){
            let mut offset=0;while offset<part.len(){let n=((1<<20)-self.pending.len()).min(part.len()-offset);
                self.pending.extend_from_slice(&part[offset..offset+n]);offset+=n;
                if self.pending.len()==1<<20{self.flush(store,b,c)?;}
            }
        }Ok(())
    }
    fn flush(&mut self,store:&Storage,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        if self.pending.is_empty(){return Ok(())}
        b.reserve(2048)?;
        // Never equate -0.0 with an empty page. The test covers the exact
        // bytes, and cannot substitute the hash of a short final page.
        let mut zero=self.pending.len()==1<<20;
        if zero{
            for page in self.pending.chunks(4096){
                b.charge(page.len()as u64,c)?;
                if page.iter().any(|v|*v!=0){zero=false;break;}
            }
        }
        let reference=if zero && self.last_zero{
            let prior=self.spans.last().ok_or("E_INVARIANT: missing positive-zero span")?;
            store.authorize(prior)?;
            b.charge(self.pending.len()as u64,c)?;
            prior.clone()
        }else if zero{
            store.save_proven_zero_page(&self.pending,b,c)?
        }else{
            store.save_span(&self.pending,b,c)?
        };
        self.last_zero=zero;
        self.spans.push(reference);self.pending.clear();Ok(())
    }
    fn finish(mut self,store:&Storage,shape:&[usize],dtype:&str,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        self.flush(store,b,c)?;
        let expected=(extent(shape)? as u64).checked_mul(match dtype{
            "f32le"=>4,"f64le"=>8,_=>return Err("E_TYPE: native numeric output".into())
        }).ok_or("E_LIMIT: numeric output extent")?;
        if self.bytes!=expected{return Err("E_INTEGRITY: incomplete blocked numerical output".into())}
        let mut row=json!({"dtype":dtype,"shape":shape,"bytes":self.bytes,"sha256":format!("{:x}",self.full.finalize())});
        row["nativeSpans"]=Value::Array(self.spans);Ok(row)
    }
}
impl Drop for Storage{
    fn drop(&mut self){
        // A failed private invocation never authorized a new generation.
        // Old signed input spans and pre-existing files are never removed.
        if let Ok(created)=self.created.get_mut(){for sha in created.keys(){let _=std::fs::remove_file(self.root.join(format!("acquisition-scratch-{sha}")));}}
    }
}

// A paged mutable workspace is scoped to the already exclusive learning
// journal. Its logical disk extent and actual transfers are charged before
// access. Page eviction is write-through to a private file, never publication.
const ADJOINT_PAGE:usize=8192;
const GRADIENT_PAGE_COST:u64=(ADJOINT_PAGE*8)as u64+256;
const GRADIENT_SCRATCH:u64=(ADJOINT_PAGE*8)as u64+65536+GRADIENT_PAGE_COST;
const NO_PAGE:usize=usize::MAX;
struct GradientPage{index:usize,data:Vec<f64>,dirty:bool,older:usize,newer:usize}
struct PrivateGradient<'a>{
    storage:&'a Storage,file:tempfile::NamedTempFile,shape:Vec<usize>,count:usize,bytes:u64,
    pages:Vec<GradientPage>,slots:usize,locations:std::collections::HashMap<usize,usize>,newest:usize,oldest:usize,
    // Only a freshly allocated scratch file starts with known zero pages.
    // An evicted dirty page must be read back; inherited prior pages always
    // use the existing exact verification and seeding route.
    written_pages:Option<Vec<u64>>,reserved:u64,
}
impl Drop for PrivateGradient<'_>{
    fn drop(&mut self){self.storage.entries.fetch_sub(1,Ordering::AcqRel);self.storage.used.fetch_sub(self.bytes,Ordering::AcqRel);}
}
impl<'a> PrivateGradient<'a>{
    fn new(storage:&'a Storage,shape:&[usize],prior:Option<&Value>,slots:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Self>{
        let count=extent(shape)?;let bytes=(count as u64).checked_mul(8).ok_or("E_LIMIT: private adjoint extent")?;
        if bytes==0||slots==0{return Err("E_MODEL: empty adjoint workspace".into());}
        let pages=count.div_ceil(ADJOINT_PAGE);let slots=slots.min(pages);
        let written_words=if prior.is_none(){pages.div_ceil(64)}else{0};
        let reserved=(slots as u64).checked_mul(GRADIENT_PAGE_COST).and_then(|n|n.checked_add(GRADIENT_SCRATCH))
            .and_then(|n|n.checked_add((written_words as u64).checked_mul(8)?)).ok_or("E_LIMIT: adaptive adjoint cache memory")?;
        b.reserve(reserved)?;
        let mut page_cache=Vec::new();page_cache.try_reserve_exact(slots)?;
        let mut locations=std::collections::HashMap::new();locations.try_reserve(slots)?;
        let written_pages=if prior.is_none(){Some(vec![0u64;written_words])}else{None};
        storage.admit_device_write(bytes)?;
        let entry=SpanReservation::take(&storage.entries,1,storage.entry_limit,"E_RESOURCE_EXHAUSTED: adjoint directory grant")?;
        storage.used.fetch_update(Ordering::AcqRel,Ordering::Acquire,|used|used.checked_add(bytes).filter(|n|*n<=storage.maximum))
            .map_err(|_|"E_RESOURCE_EXHAUSTED: private adjoint disk residency")?;
        let file=match tempfile::Builder::new().prefix("acquisition-adjoint-").rand_bytes(24).tempfile_in(&storage.root){
            Ok(f)=>f,Err(e)=>{storage.used.fetch_sub(bytes,Ordering::AcqRel);return Err(e.into());}
        };
        entry.keep(1);
        let mut state=Self{storage,file,shape:shape.to_vec(),count,bytes,pages:page_cache,slots,locations,newest:NO_PAGE,oldest:NO_PAGE,written_pages,reserved};
        state.file.as_file().set_len(bytes)?;
        if let Some(record)=prior{
            storage.validate_record(record,false,b,c)?;
            if integers(&record["shape"])?!=shape||record["dtype"]!="f64le"{return Err("E_INTEGRITY: prior exact adjoint topology".into());}
            let mut written=0u64;
            for span in record["nativeSpans"].as_array().ok_or("E_INTEGRITY: prior adjoint spans")?{
                let n=size(span)?;storage.charge_scratch_write(n,b,c)?;
                let file=state.file.as_file_mut();
                // This fresh zero-filled file has never been modified.
                // Skip zero pages only during its sequential seeding, never
                // on dirty-page flush where an old nonzero may be replaced.
                let mut copied=0usize;
                storage.read_span(span,b,c,|raw|append_fresh_pages(file,raw,&mut copied))?;
                if copied as u64!=n{return Err("E_INTEGRITY: incomplete prior adjoint span".into());}
                written=written.checked_add(n).ok_or("E_LIMIT: prior adjoint coverage")?;
            }
            if written!=bytes{return Err("E_INTEGRITY: prior adjoint extent".into());}
        }
        Ok(state)
    }
    fn page_count(&self,index:usize)->Result<usize>{
        let start=index.checked_mul(ADJOINT_PAGE).filter(|n|*n<self.count).ok_or("E_MODEL: adjoint page index")?;
        Ok((self.count-start).min(ADJOINT_PAGE))
    }
    fn flush(&mut self,slot:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let p=&mut self.pages[slot];if !p.dirty{return Ok(());}
        let start=(p.index as u64).checked_mul((ADJOINT_PAGE*8)as u64).ok_or("E_LIMIT: adjoint scratch seek")?;
        let mut raw=Vec::new();raw.try_reserve_exact(p.data.len()*8)?;
        for v in &p.data{if !v.is_finite(){return Err("E_NUMERIC: paged adjoint overflow".into());}raw.extend_from_slice(&v.to_le_bytes());}
        self.storage.charge_scratch_write(raw.len()as u64,b,c)?;
        self.file.as_file_mut().seek(SeekFrom::Start(start))?;self.file.as_file_mut().write_all(&raw)?;
        if let Some(written)=self.written_pages.as_mut(){written[p.index/64]|=1u64<<(p.index%64);}
        p.dirty=false;Ok(())
    }
    fn detach(&mut self,slot:usize){
        let (older,newer)=(self.pages[slot].older,self.pages[slot].newer);
        if older==NO_PAGE{self.oldest=newer;}else{self.pages[older].newer=newer;}
        if newer==NO_PAGE{self.newest=older;}else{self.pages[newer].older=older;}
    }
    fn promote(&mut self,slot:usize){
        self.pages[slot].older=self.newest;self.pages[slot].newer=NO_PAGE;
        if self.newest==NO_PAGE{self.oldest=slot;}else{self.pages[self.newest].newer=slot;}
        self.newest=slot;
    }
    fn get_page(&mut self,index:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<usize>{
        if self.newest!=NO_PAGE&&self.pages[self.newest].index==index{return Ok(self.newest);}
        if let Some(&slot)=self.locations.get(&index){self.detach(slot);self.promote(slot);return Ok(slot);}
        let count=self.page_count(index)?;
        let slot=if self.pages.len()<self.slots{self.pages.len()}else{
            let slot=self.oldest;if slot==NO_PAGE{return Err("E_INVARIANT: adaptive adjoint cache".into());}
            self.flush(slot,b,c)?;self.locations.remove(&self.pages[slot].index);self.detach(slot);slot
        };
        let mut data=Vec::new();data.try_reserve_exact(count)?;
        let known_zero=self.written_pages.as_ref().is_some_and(|written|written[index/64]&(1u64<<(index%64))==0);
        if known_zero{
            // set_len defines this untouched private extent as zero. Never
            // reread a freshly allocated hole simply to recover those zeros.
            b.charge(count as u64,c)?;data.resize(count,0.0);
        }else{
            let mut raw=vec![0u8;count*8];self.storage.charge_read(raw.len()as u64,b,c)?;
            self.file.as_file_mut().seek(SeekFrom::Start((index as u64)*(ADJOINT_PAGE*8)as u64))?;
            self.file.as_file_mut().read_exact(&mut raw)?;
            for word in raw.chunks_exact(8){let v=f64::from_le_bytes(word.try_into()?);if !v.is_finite(){return Err("E_INTEGRITY: finite private adjoint page".into());}data.push(v);}
        }
        let page=GradientPage{index,data,dirty:false,older:NO_PAGE,newer:NO_PAGE};
        if slot==self.pages.len(){self.pages.push(page);}else{self.pages[slot]=page;}
        self.locations.insert(index,slot);self.promote(slot);Ok(slot)
    }
    fn add(&mut self,index:usize,value:f64,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        if index>=self.count||!value.is_finite(){return Err("E_NUMERIC: exact paged adjoint contribution".into());}
        let slot=self.get_page(index/ADJOINT_PAGE,b,c)?;
        let p=&mut self.pages[slot];let v=&mut p.data[index%ADJOINT_PAGE];*v+=value;
        if !v.is_finite(){return Err("E_NUMERIC: paged adjoint accumulation overflow".into());}p.dirty=true;Ok(())
    }
    /// A tight journal must not require two whole copies of a mutable
    /// adjoint. Freeze the exact forward hash and per-span checksums, then
    /// consume only this invocation's disposable private file from the tail.
    /// No original, canonical parameter, or signed checkpoint is truncated.
    /// Failure drops the remaining scratch; no partial record escapes.
    fn finish_releasing_tail(mut self,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        const CHUNK:u64=1<<20;
        let extent=self.bytes;
        let pages=extent.div_ceil(CHUNK);
        let window=extent.min(CHUNK);
        let index=pages.checked_mul(2048+32).and_then(|n|n.checked_add(window))
            .ok_or("E_LIMIT: shrinking private gradient index")?;
        b.reserve(index)?;
        let mut digests=Vec::<[u8;32]>::new();digests.try_reserve_exact(usize::try_from(pages)?)?;
        let mut spans=Vec::<Value>::new();spans.try_reserve_exact(usize::try_from(pages)?)?;
        let mut raw=Vec::<u8>::new();raw.try_reserve_exact(usize::try_from(window)?)?;
        raw.resize(usize::try_from(window)?,0);
        let file=self.file.as_file_mut();
        if file.metadata()?.len()!=extent{return Err("E_INTEGRITY: private gradient extent changed".into());}
        file.seek(SeekFrom::Start(0))?;
        let mut hash=Sha256::new();
        for page in 0..pages{
            let count=(extent-page*CHUNK).min(CHUNK);
            let buffer=&mut raw[..usize::try_from(count)?];
            self.storage.charge_read(count,b,c)?;
            file.read_exact(buffer)?;
            for word in buffer.chunks_exact(8){
                if !f64::from_le_bytes(word.try_into()?).is_finite(){
                    return Err("E_NUMERIC: finite frozen adjoint required".into());
                }
            }
            hash.update(&*buffer);digests.push(Sha256::digest(&*buffer).into());
        }
        for page in (0..pages).rev(){
            let start=page*CHUNK;
            let count=self.bytes.checked_sub(start).filter(|n|*n>0&&*n<=CHUNK)
                .ok_or("E_INVARIANT: shrinking gradient order")?;
            let buffer=&mut raw[..usize::try_from(count)?];
            self.storage.charge_read(count,b,c)?;
            file.seek(SeekFrom::Start(start))?;
            file.read_exact(buffer)?;
            let observed:[u8;32]=Sha256::digest(&*buffer).into();
            if digests.pop()!=Some(observed)||file.metadata()?.len()!=self.bytes{
                return Err("E_INTEGRITY: frozen adjoint changed during span transfer".into());
            }
            b.charge(1,c)?;
            file.set_len(start)?;
            self.bytes=start;
            self.storage.used.fetch_sub(count,Ordering::AcqRel);
            spans.push(self.storage.save_span(buffer,b,c)?);
        }
        spans.reverse();
        // Move, rather than clone, the admitted descriptor list into the
        // ordinary forward record consumed by the existing checkpoint path.
        let mut result=json!({"dtype":"f64le","shape":self.shape,"bytes":extent,"sha256":format!("{:x}",hash.finalize())});
        result["nativeSpans"]=Value::Array(spans);
        Ok(result)
    }
    fn release_cache(&mut self,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        for slot in 0..self.pages.len(){self.flush(slot,b,c)?;}
        self.pages=Vec::new();self.locations=std::collections::HashMap::new();self.written_pages=None;
        b.release(self.reserved);self.reserved=0;Ok(())
    }
    fn finish(mut self,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        self.release_cache(b,c)?;
        // Preserve the normal one-read path if both generations fit. Tight
        // jobs explicitly pay for a second read, not a bigger storage grant.
        let spare=self.storage.maximum.saturating_sub(self.storage.used.load(Ordering::Acquire));
        if spare<self.bytes||self.storage.admit_device_write(self.bytes).is_err(){
            return self.finish_releasing_tail(b,c);
        }
        let shape=self.shape.clone();let storage=self.storage;
        let file=self.file.as_file_mut();file.seek(SeekFrom::Start(0))?;
        storage.write_f64_blocks(&shape,&mut |_,count,b,c|{
            let mut raw=vec![0u8;count*8];storage.charge_read(raw.len()as u64,b,c)?;file.read_exact(&mut raw)?;
            raw.chunks_exact(8).map(|w|Ok(f64::from_le_bytes(w.try_into()?))).collect::<Result<Vec<_>>>()
        },b,c)
    }
}
struct PrivateAdjoints<'a>{groups:Vec<PrivateGradient<'a>>}
impl AdjointWorkspace for PrivateAdjoints<'_>{
    fn add(&mut self,group:usize,index:usize,value:f64,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        self.groups.get_mut(group).ok_or("E_INVARIANT: paged gradient group")?.add(index,value,b,c)
    }
    fn finish(self:Box<Self>,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<Value>>{
        let Self{groups}=*self;let mut result=Vec::new();
        for mut g in groups{
            // Return the group's cache reservation outside the temporary
            // finalization scope so later groups can use released memory.
            g.release_cache(b,c)?;
            let record=b.with_live_scope(|b|g.finish(b,c))?;
            b.reserve(crate::native_program::value_bytes(&record,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: paged adjoint result metadata")?)?;
            result.push(record);
        }Ok(result)
    }
}
impl Storage{
    fn cached_parameter(&self,name:&str,descriptor:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<Option<Value>>{
        let Some(binding)=&self.weight_cache else{return Ok(None)};
        let key=binding.key(name,descriptor)?;
        let cache=binding.shared.lock().map_err(|_|"E_INTERNAL: retained weight custody")?;
        let Some(cache)=cache.as_ref().filter(|v|v.scope==binding.scope&&v.directory.path()==binding.directory)else{return Ok(None)};
        let Some(record)=cache.records.get(&key)else{return Ok(None)};
        if record["sha256"]!=descriptor["sha256"]||record["bytes"]!=descriptor["bytes"]||record["shape"]!=descriptor["shape"]||record["dtype"]!="f32le"{
            return Err("E_INTEGRITY: exact retained weight descriptor changed".into());
        }
        let expected=record["bytes"].as_u64().ok_or("E_INTEGRITY: retained weight extent")?;
        let spans=record["nativeSpans"].as_array().ok_or("E_INTEGRITY: retained weight set")?;
        let mut distinct=BTreeMap::new();let mut extra=0u64;
        {
            let allowed=self.references.lock().map_err(|_|"E_INTERNAL: exact retained weight scope")?;
            for reference in spans{
                b.charge(1,c)?;let hash=operative::field(reference,"sha256")?;
                if cache.spans.get(hash)!=Some(reference){return Err("E_INTEGRITY: retained weight span record".into());}
                if allowed.get(hash).is_some_and(|v|v!=reference){return Err("E_INTEGRITY: retained weight reference collision".into());}
                if !allowed.contains_key(hash)&&!distinct.contains_key(hash){
                    extra=extra.checked_add(crate::native_program::value_bytes(reference,b.max_bytes,0)?).and_then(|n|n.checked_add(hash.len()as u64+896)).ok_or("E_LIMIT: retained weight reference index")?;
                    distinct.insert(hash.to_owned(),reference.clone());
                }
            }
        }
        let index=match SpanReservation::take(&self.metadata,extra,self.metadata_limit.load(Ordering::Acquire),"E_RESOURCE_EXHAUSTED: retained weight reference index"){Ok(v)=>v,Err(_)=>return Ok(None)};
        // Fresh signed graph descriptor and exact session scope authorize
        // the retained bytes, not a path, remembered filename or old lease.
        // Reauthenticate complete actual bytes once on admission, in order.
        let verified=self.checked_weights.lock().map_err(|_|"E_INTERNAL: exact invocation weight custody")?.contains(&key);
        let mut full=Sha256::new();let mut total=0u64;
        for reference in spans{
            let path=scratch_path(&binding.directory,reference)?;
            if !shareable_span(&path,size(reference)?)?{return Err("E_INTEGRITY: native retained weight is no longer immutable".into());}
            if verified{continue;}
            self.read_span_at(reference,&path,b,c,|raw|{
                total=total.checked_add(raw.len()as u64).filter(|n|*n<=expected).ok_or("E_INTEGRITY: retained weight full extent")?;
                full.update(raw);
                if raw.chunks_exact(4).any(|word|!f32::from_le_bytes(word.try_into().unwrap()).is_finite())||raw.len()%4!=0{return Err("E_NUMERIC: retained finite native weight".into());}
                Ok(())
            })?;
        }
        if !verified{
            if total!=expected||format!("{:x}",full.finalize())!=operative::field(descriptor,"sha256")?{return Err("E_INTEGRITY: actual retained parameter bytes differ from signed source".into());}
            self.checked_weights.lock().map_err(|_|"E_INTERNAL: exact invocation weight custody")?.insert(key);
        }
        let mut allowed=self.references.lock().map_err(|_|"E_INTERNAL: exact retained weight scope")?;
        let mut external=self.external_weights.lock().map_err(|_|"E_INTERNAL: retained weight scope")?;
        for reference in spans{external.insert(operative::field(reference,"sha256")?.to_owned());}
        allowed.extend(distinct);index.keep(extra);
        self.weight_hits.fetch_add(1,Ordering::Relaxed);self.weight_reused.fetch_add(expected,Ordering::Relaxed);
        Ok(Some(record.clone()))
    }
    fn retain_parameter(&self,name:&str,descriptor:&Value,record:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let Some(binding)=&self.weight_cache else{return Ok(())};
        let key=binding.key(name,descriptor)?;
        let mut held=binding.shared.lock().map_err(|_|"E_INTERNAL: retained weight custody")?;
        let Some(cache)=held.as_mut().filter(|v|v.scope==binding.scope&&v.directory.path()==binding.directory)else{return Ok(())};
        if cache.records.contains_key(&key){return Ok(());}
        let mut new=BTreeMap::new();
        let mut cost=0u64;let mut metadata=crate::native_program::value_bytes(record,b.max_bytes,0)?.checked_add(key.len()as u64+1024).ok_or("E_LIMIT: retained weight record index")?;
        for reference in record["nativeSpans"].as_array().ok_or("E_INTEGRITY: actual produced weight spans")?{
            b.charge(1,c)?;self.authorize(reference)?;
            let hash=operative::field(reference,"sha256")?;
            if cache.spans.get(hash).is_some_and(|r|r!=reference){return Err("E_INTEGRITY: retained weight span collision".into());}
            if !cache.spans.contains_key(hash)&&!new.contains_key(hash){
                let bytes=size(reference)?;
                cost=cost.checked_add(bytes).ok_or("E_LIMIT: retained weight cache span bytes")?;
                metadata=metadata.checked_add(crate::native_program::value_bytes(reference,b.max_bytes,0)?).and_then(|n|n.checked_add(hash.len()as u64+896)).ok_or("E_LIMIT: retained weight cache index")?;
                new.insert(hash.to_owned(),reference.clone());
            }
        }
        if cache.bytes.checked_add(cost).is_none_or(|v|v>binding.maximum)||cache.metadata.checked_add(metadata).is_none_or(|v|v>binding.metadata)||
            (cache.spans.len()as u64).checked_add(new.len()as u64).is_none_or(|v|v>binding.entries){return Ok(());}
        // Reserve newly retained bytes against the active invocation's
        // actual total storage so later scratch reclamation cannot make the
        // still-linked parameter disappear from its physical accounting.
        if self.used.load(Ordering::Acquire).checked_add(cost).is_none_or(|v|v>self.maximum/2){return Ok(());}
        let retained=match SpanReservation::take(&self.used,cost,self.maximum,"E_RESOURCE_EXHAUSTED: native retained weight storage"){Ok(v)=>v,Err(_)=>return Ok(())};
        let mut linked=Vec::new();let result=(||->Result<bool>{
            for reference in new.values(){
                b.charge(1,c)?;
                let source=scratch_path(&self.root,reference)?;
                // import_parameter always hashes the actual source first.
                // Only its already sealed immutable inode is eligible.
                if !shareable_span(&source,size(reference)?)?{return Ok(false);}
                let dest=scratch_path(&binding.directory,reference)?;
                if std::fs::hard_link(&source,&dest).is_err(){return Ok(false);}
                linked.push(dest);
            }
            operative::durable::sync_directory(&binding.directory)?;Ok(true)
        })();
        if !matches!(result,Ok(true)){
            // On a permission/filesystem limitation retain no new cache.
            // If cleanup cannot confirm retirement, keep the grant charged.
            let mut clean=true;for path in linked{if std::fs::remove_file(path).is_err(){clean=false;}}
            if !clean{retained.keep(cost);return Err("E_INTEGRITY: unable to retire incomplete retained weight cache".into());}
            if c.load(Ordering::Acquire){return Err("E_CANCELLED: retained weight cache".into());}
            return match result{Err(e) if e.to_string().contains("E_INTEGRITY")=>Err(e),_=>Ok(())};
        }
        cache.bytes+=cost;cache.metadata+=metadata;cache.spans.extend(new);cache.records.insert(key,record.clone());retained.keep(cost);Ok(())
    }
}
impl CheckpointStorage for Storage{
    fn inference_cache_budget(&self)->(u64,u64,u64){
        // Cache admission is an optimization, not a larger resource grant.
        // Leave most remaining scratch space, write budget and metadata for
        // live activation/adjoint windows and retain_live traversal.
        let disk=self.maximum.saturating_sub(self.used.load(Ordering::Acquire))/4;
        let writes=self.grants.lock().ok().and_then(|v|v.as_ref().map(|g|g.output)).unwrap_or(0)
            .saturating_sub(self.written.load(Ordering::Acquire))/4;
        let index=self.metadata_limit.load(Ordering::Acquire).saturating_sub(self.metadata.load(Ordering::Acquire))/4;
        let entries=self.entry_limit.saturating_sub(self.entries.load(Ordering::Acquire))/4;
        (disk.min(writes),index,entries)
    }
    fn ordered_input<'a>(&'a self,record:&'a Value,shape:&[usize],dtype:&str,b:&mut NumericBudget,c:&AtomicBool)
        ->Result<Option<Box<dyn OrderedInput+'a>>>{
        let width=match dtype{"f32le"=>4,"f64le"=>8,_=>return Err("E_TYPE: ordered acquisition input".into())};
        let entries=record["nativeSpans"].as_array().ok_or("E_INTEGRITY: ordered scan spans")?.len();
        b.charge((entries as u64).saturating_add(1),c)?;
        let mut cursor=Cursor::new(self,record,shape,width,dtype)?;
        let largest=cursor.window(b,c)?;
        // A full f64 destination index, the 1 MiB builder, typed input/output
        // arrays, digest scratch and up to 40 bytes per lane of response
        // workspace must still fit after every simultaneously open cursor.
        let index=(extent(shape)? as u64).checked_mul(8).and_then(|n|n.div_ceil(1<<20).checked_mul(2048))
            .ok_or("E_LIMIT: ordered scan output metadata")?;
        let memory=largest.checked_add(1024).ok_or("E_LIMIT: ordered scan window")?;
        let leave=index.checked_add(6<<20).ok_or("E_LIMIT: ordered scan companion buffers")?;
        if memory>b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(leave){return Ok(None);}
        b.reserve(memory)?;
        cursor.buffer.try_reserve_exact(usize::try_from(largest)?)?;
        Ok(Some(Box::new(cursor)))
    }
    fn import_parameter(&self,source:&dyn ParameterSource,name:&str,descriptor:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        if let Some(record)=self.cached_parameter(name,descriptor,b,c)?{return Ok(record);}
        let shape=integers(&descriptor["shape"])?;
        let expected=(extent(&shape)?as u64).checked_mul(4).ok_or("E_LIMIT: imported tensor extent")?;
        b.reserve((1<<20)+(256<<10))?;
        let mut builder=Builder::new();
        source.visit_f32(name,descriptor,&mut |part,b,c|{
            if part.len()>16384{return Err("E_INVARIANT: parameter visitor block exceeds contract".into());}
            let mut raw=Vec::with_capacity(part.len()*4);
            for v in part{if !v.is_finite(){return Err("E_NUMERIC: imported finite tensor".into());}raw.extend_from_slice(&v.to_le_bytes());}
            builder.push(self,&raw,b,c)
        },b,c)?;
        let record=builder.finish(self,&shape,"f32le",b,c)?;
        if record["bytes"].as_u64()!=Some(expected)||record["sha256"]!=descriptor["sha256"]{
            return Err("E_INTEGRITY: imported parameter differs from owned native bytes".into());
        }
        self.retain_parameter(name,descriptor,&record,b,c)?;
        Ok(record)
    }
    fn read_numeric_span(&self,record:&Value,index:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<f64>>{
        let width=match record["dtype"].as_str(){Some("f32le")=>4,Some("f64le")=>8,_=>return Err("E_TYPE: paged numeric dtype".into())};
        let span=record["nativeSpans"].as_array().and_then(|v|v.get(index)).ok_or("E_INTEGRITY: paged numeric span index")?;
        let size=size(span)?;
        if size>1<<20||size%width as u64!=0{return Err("E_INTEGRITY: bounded paged numeric span".into());}
        let mut result=Vec::new();result.try_reserve_exact((size/width as u64)as usize)?;
        self.read_span(span,b,c,|raw|{
            for w in raw.chunks_exact(width){
                let value=if width==4{f32::from_le_bytes(w.try_into()?)as f64}else{f64::from_le_bytes(w.try_into()?)};
                if !value.is_finite(){return Err("E_NUMERIC: finite paged scalar".into());}result.push(value);
            }Ok(())
        })?;
        if result.len()as u64!=size/width as u64{return Err("E_INTEGRITY: paged numeric span length".into());}Ok(result)
    }
    fn read_f32_range(&self,record:&Value,start:usize,count:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<f32>>{
        let raw=self.read_range(record,4,"f32le",start,count,b,c)?;
        raw.chunks_exact(4).map(|w|{let v=f32::from_le_bytes(w.try_into()?);if !v.is_finite(){return Err("E_NUMERIC: finite ranged parameter".into());}Ok(v)}).collect()
    }
    fn read_f64_range(&self,record:&Value,start:usize,count:usize,b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<f64>>{
        let raw=self.read_range(record,8,"f64le",start,count,b,c)?;
        raw.chunks_exact(8).map(|w|{let v=f64::from_le_bytes(w.try_into()?);if !v.is_finite(){return Err("E_NUMERIC: finite ranged adjoint".into());}Ok(v)}).collect()
    }
    fn write_f32_blocks(&self,shape:&[usize],fill:&mut dyn FnMut(usize,usize,&mut NumericBudget,&AtomicBool)->Result<Vec<f32>>,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        self.write_blocks(shape,4,"f32le",fill,|v,raw|{if !v.is_finite(){return Err("E_NUMERIC: blocked f32 output".into());}raw.extend_from_slice(&v.to_le_bytes());Ok(())},b,c)
    }
    fn write_f64_blocks(&self,shape:&[usize],fill:&mut dyn FnMut(usize,usize,&mut NumericBudget,&AtomicBool)->Result<Vec<f64>>,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        self.write_blocks(shape,8,"f64le",fill,|v,raw|{if !v.is_finite(){return Err("E_NUMERIC: blocked f64 output".into());}raw.extend_from_slice(&v.to_le_bytes());Ok(())},b,c)
    }
    fn adjoint_workspace<'a>(&'a self,groups:&[(Vec<usize>,Option<&Value>)],b:&mut NumericBudget,c:&AtomicBool)->Result<Box<dyn AdjointWorkspace+'a>>{
        let mut output=Vec::new();
        let mut demands=Vec::new();let mut scratch=0u64;let mut total=0u64;
        for(shape,prior)in groups{
            let pages=extent(shape)?.div_ceil(ADJOINT_PAGE) as u64;
            total=total.checked_add(pages).ok_or("E_LIMIT: adjoint cache roster")?;
            scratch=scratch.checked_add(GRADIENT_SCRATCH).and_then(|n|n.checked_add(if prior.is_none(){pages.div_ceil(64)*8}else{0})).ok_or("E_LIMIT: adjoint cache scratch roster")?;
            demands.push(pages);
        }
        let available=b.max_bytes.saturating_sub(b.live_bytes);
        // Share actual live memory with immutable operand windows, the
        // current kernel and eventual span finalization. A group can keep
        // its complete gradient when it fits; a large group is no longer
        // forced through four pages with repeated dirty evictions.
        let minimum=groups.len() as u64;
        let slots=total.min((available/3).saturating_sub(scratch)/GRADIENT_PAGE_COST).max(minimum.min(total));
        let spare=slots.saturating_sub(minimum);let demand=total.saturating_sub(minimum);
        let mut capacities=demands.iter().map(|n|if *n==0{0}else{1+if demand==0{0}else{((spare as u128*(*n-1)as u128)/(demand as u128))as u64}}).collect::<Vec<_>>();
        let mut remaining=slots.saturating_sub(capacities.iter().sum::<u64>());
        for (capacity,demand) in capacities.iter_mut().zip(demands){if remaining>0&&*capacity<demand{*capacity+=1;remaining-=1;}}
        for((shape,prior),slots)in groups.iter().zip(capacities){output.push(PrivateGradient::new(self,shape,*prior,usize::try_from(slots)?,b,c)?);}
        Ok(Box::new(PrivateAdjoints{groups:output}))
    }
    fn save_f32(&self,tensor:&Tensor,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{self.save(tensor.values.len(),4,&tensor.shape,"f32le",0,b,c,|i,raw|{
        if !tensor.values[i].is_finite(){return Err("E_NUMERIC: finite actual acquired parameter required".into());}raw.extend_from_slice(&tensor.values[i].to_le_bytes());Ok(())})}
    fn save_f64(&self,values:&[f64],shape:&[usize],b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{self.save(values.len(),8,shape,"f64le",0,b,c,|i,raw|{
        if !values[i].is_finite(){return Err("E_NUMERIC: finite actual native optimizer required".into());}raw.extend_from_slice(&values[i].to_le_bytes());Ok(())})}
    fn load_f32(&self,record:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<Tensor>{
        let shape=integers(&record["shape"])?;let mut values=Vec::new();values.try_reserve_exact(extent(&shape)?)?;
        self.read(record,4,&shape,"f32le",b,c,|word|{let value=f32::from_le_bytes(word.try_into()?);if !value.is_finite(){return Err("E_NUMERIC: retained acquired parameter".into());}values.push(value);Ok(())})?;
        Tensor::new(shape,values)
    }
    fn load_f64(&self,record:&Value,shape:&[usize],b:&mut NumericBudget,c:&AtomicBool)->Result<Vec<f64>>{
        let mut values=Vec::new();values.try_reserve_exact(extent(shape)?)?;
        self.read(record,8,shape,"f64le",b,c,|word|{let value=f64::from_le_bytes(word.try_into()?);if !value.is_finite(){return Err("E_NUMERIC: retained native optimizer".into());}values.push(value);Ok(())})?;Ok(values)
    }
    fn generate_f32(&self,shape:&[usize],work_per_element:u64,generate:&mut dyn FnMut(usize)->Result<f32>,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        self.save(extent(shape)?,4,shape,"f32le",work_per_element,b,c,|i,raw|{
            let v=generate(i)?;if !v.is_finite(){return Err("E_NUMERIC: streamed initializer".into());}raw.extend_from_slice(&v.to_le_bytes());Ok(())
        })
    }
    fn validate_record(&self,record:&Value,variance:bool,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let shape=integers(&record["shape"])?;
        let capacity=usize::try_from(b.max_bytes/256/128).unwrap_or(usize::MAX);
        let fingerprint=if capacity>0{self.verification_fingerprint(record,variance,b,c)?}else{None};
        let memo=VERIFIED_RECORDS.get_or_init(||Mutex::new(VerifiedRecordMemo::default()));
        if let Some(key)=fingerprint{
            if memo.lock().map_err(|_|"E_INTERNAL: immutable record verification memo")?.contains(&key,capacity){return Ok(());}
        }
        match record["dtype"].as_str(){
            Some("f32le") if !variance=>self.read(record,4,&shape,"f32le",b,c,|word|{let v=f32::from_le_bytes(word.try_into()?);if !v.is_finite(){return Err("E_NUMERIC: restored master parameter".into());}Ok(())}),
            Some("f64le")=>self.read(record,8,&shape,"f64le",b,c,|word|{let v=f64::from_le_bytes(word.try_into()?);if !v.is_finite()||variance&&v<0.0{return Err("E_NUMERIC: restored exact optimizer slot".into());}Ok(())}),
            _=>Err("E_INTEGRITY: restored numerical representation".into())
        }?;
        if let Some(key)=fingerprint{
            // Recheck identity after hashing. Neither a changed file nor a
            // mutable scratch page can acquire a memoized validation.
            if self.verification_fingerprint(record,variance,b,c)?==Some(key){
                memo.lock().map_err(|_|"E_INTERNAL: immutable record verification memo")?.remember(key,capacity);
            }
        }
        Ok(())
    }
    fn retain_inactive_optimizer_record(&self,record:&Value,variance:bool,b:&mut NumericBudget,c:&AtomicBool)->Result<bool>{
        let shape=integers(&record["shape"])?;
        // Validate the exact descriptor length, shape, dtype and ordered
        // coverage and require every span in the original pinned capability.
        // This is not a claim that dormant numerical bytes have been reread.
        let cursor=Cursor::new(self,record,&shape,8,"f64le")?;
        Digest::from_str(operative::field(record,"sha256")?)?;
        for span in cursor.spans{
            b.charge(1,c)?;self.authorize(span)?;
            if !self.pinned.contains(operative::field(span,"sha256")?){
                self.validate_record(record,variance,b,c)?;return Ok(false);
            }
        }
        let capacity=usize::try_from(b.max_bytes/256/128).unwrap_or(usize::MAX);
        if let Some(key)=self.verification_fingerprint(record,variance,b,c)?{
            let memo=VERIFIED_RECORDS.get_or_init(||Mutex::new(VerifiedRecordMemo::default()));
            let verified=memo.lock().map_err(|_|"E_INTERNAL: immutable record verification memo")?.contains(&key,capacity);
            // On reopening a focused course, old sealed, inactive optimizer
            // values do not need to be loaded yet. Their actual consumption
            // still uses the normal exact hash/finiteness/variance reader.
            return Ok(!verified);
        }
        self.validate_record(record,variance,b,c)?;Ok(false)
    }
    fn zero_f64(&self,shape:&[usize],b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
        // Construct one exact sparse positive-zero reference per distinct
        // page length. Logical bytes and the complete SHA remain dense;
        // no per-scalar initializer or full-page read for each repetition.
        let total=(extent(shape)? as u64).checked_mul(8).ok_or("E_LIMIT: zero moment extent")?;
        if total==0||shape.len()>16{return Err("E_TYPE: zero moment topology".into());}
        let window=(b.max_bytes.saturating_sub(b.live_bytes)/4).min(1<<20).min(total)/8*8;
        if window==0{return Err("E_RESOURCE_EXHAUSTED: zero moment window".into());}
        b.reserve(window)?;
        let result=(||->Result<Value>{
            let mut page=Vec::new();page.try_reserve_exact(window as usize)?;page.resize(window as usize,0u8);
            let capacity=usize::try_from(b.max_bytes/256/128).unwrap_or(usize::MAX);
            let memo=ZERO_DIGESTS.get_or_init(||Mutex::new(ZeroDigestMemo::default()));
            // A poisoned optional cache cannot change the numerical output.
            let known=memo.lock().ok().and_then(|mut cache|cache.get(total,capacity));
            let mut remaining=total;let mut spans=Vec::<Value>::new();
            let mut hash=known.is_none().then(Sha256::new);
            while remaining>0{
                let n=remaining.min(window);
                b.reserve(2048)?;b.charge(if hash.is_some(){n.saturating_add(1)}else{1},c)?;
                let raw=&page[..n as usize];if let Some(hash)=hash.as_mut(){hash.update(raw);}
                let reference=if n==window && !spans.is_empty(){
                    self.authorize(&spans[0])?;spans[0].clone()
                }else{self.save_span(raw,b,c)?};
                spans.try_reserve(1)?;spans.push(reference);remaining-=n;
            }
            let digest=if let Some(hash)=hash{let digest:[u8;32]=hash.finalize().into();
                if let Ok(mut cache)=memo.lock(){cache.remember(total,digest,capacity);}digest
            }else{known.ok_or("E_INTERNAL: exact zero extent digest")?};
            let mut row=json!({"dtype":"f64le","shape":shape,"bytes":total,"sha256":digest.iter().map(|b|format!("{b:02x}")).collect::<String>()});
            row["nativeSpans"]=Value::Array(spans);Ok(row)
        })();
        b.release(window);result
    }
    fn accumulate_squares(&self,record:&Value,sum:&mut f64,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let shape=integers(&record["shape"])?;
        if b.acceleration.consume_complete_paged_adjoint()&&self.known_positive_zero_record(record,&shape,b,c)?{
            *sum+=0.0;
            if !sum.is_finite(){return Err("E_NUMERIC: exact streamed gradient norm overflow".into());}
            return Ok(());
        }
        self.read(record,8,&shape,"f64le",b,c,|word|{
            let x=f64::from_le_bytes(word.try_into()?);*sum+=x*x;
            if !sum.is_finite(){return Err("E_NUMERIC: exact streamed gradient norm overflow".into());}Ok(())
        })
    }
    fn update_adamw(&self,row:&Value,gradient:&Value,coefficients:[f64;9],b:&mut NumericBudget,c:&AtomicBool)->Result<[Value;3]>{
        let shape=integers(&row["tensor"]["shape"])?;let n=extent(&shape)?;
        // A completely inactive parameter with identical actual positive-
        // zero moments and gradient has no numerical update when decay is
        // zero. Keep the existing immutable master and optimizer record
        // verbatim, with the outer AdamW clock/lineage still advancing. The
        // descriptor agreement only nominates this exact path; authenticate
        // the real bytes and finiteness before returning any retained record.
        if b.acceleration.consume_complete_paged_adjoint()&&
            !b.acceleration.optimizer_device_proposal_needed()&&
            crate::native_acceleration::exact_zero_controls(coefficients)&&coefficients[1].to_bits()==0&&
            row["first"]["sha256"]==gradient["sha256"]&&row["second"]["sha256"]==gradient["sha256"]{
            let started=std::time::Instant::now();
            let fixed_layout=|record:&Value,expected:u64,b:&mut NumericBudget|->Result<bool>{
                let spans=record["nativeSpans"].as_array().ok_or("E_INTEGRITY: inactive optimizer spans")?;
                b.charge((spans.len()as u64).checked_mul(128).ok_or("E_LIMIT: identical optimizer descriptor checks")?,c)?;
                if record.as_object().is_none_or(|object|object.len()!=5)||
                    record["bytes"].as_u64()!=Some(expected)||spans.len()as u64!=expected.div_ceil(1<<20){return Ok(false);}
                let mut remaining=expected;
                for span in spans{
                    let len=remaining.min(1<<20);
                    if size(span)?!=len{return Ok(false);}
                    remaining-=len;
                }
                Ok(remaining==0)
            };
            let weights=(n as u64).checked_mul(4).ok_or("E_LIMIT: inactive master extent")?;
            let moments=(n as u64).checked_mul(8).ok_or("E_LIMIT: inactive moment extent")?;
            if fixed_layout(&row["tensor"],weights,b)?&&fixed_layout(gradient,moments,b)?&&
                row["first"]==*gradient&&row["second"]==*gradient{
                // This ordered cursor authenticates the content and complete
                // logical digest while reusing consecutive identical pages.
                let zero=if self.known_positive_zero_record(gradient,&shape,b,c)?{true}else{
                    let mut cursor=Cursor::new(self,gradient,&shape,8,"f64le")?;
                    let window=cursor.window(b,c)?;
                    b.reserve(window.checked_add(65536).ok_or("E_LIMIT: inactive optimizer window")?)?;
                    let zero=(||->Result<bool>{
                        cursor.buffer.try_reserve_exact(usize::try_from(window)?)?;
                        let mut all=true;
                        for start in (0..n).step_by(4096){
                            let raw=cursor.take((n-start).min(4096),b,c)?;
                            b.charge(raw.len()as u64,c)?;
                            if raw.iter().any(|byte|*byte!=0){all=false;}
                        }
                        cursor.finish()?;Ok(all)
                    })();
                    b.release(window+65536);zero?
                };
                if zero{
                    self.validate_record(&row["tensor"],false,b,c)?;
                    // Preserve fixed historical output geometry and charge
                    // retained descriptor copies as real live metadata.
                    let mut metadata=0u64;
                    for key in ["tensor","first","second"]{
                        metadata=metadata.checked_add(crate::native_program::value_bytes(&row[key],b.max_bytes,0)?)
                            .ok_or("E_LIMIT: inactive retained optimizer metadata")?;
                    }
                    b.reserve(metadata)?;
                    b.acceleration.record_zero_optimizer_scalars(n as u64);
                    b.acceleration.record_reference("adamw","update",started.elapsed().as_nanos().min(u64::MAX as u128)as u64,
                        (n as u64).checked_mul(32).ok_or("E_LIMIT: inactive optimizer work")?);
                    return Ok([row["tensor"].clone(),row["first"].clone(),row["second"].clone()]);
                }
            }
        }
        // Publication geometry stays fixed across interruptions. A scalar
        // block is only scratch; its extent cannot change AdamW operation
        // order, clocks, or the immutable 1 MiB output boundaries.
        let mut w=Cursor::new(self,&row["tensor"],&shape,4,"f32le")?;
        let mut m=Cursor::new(self,&row["first"],&shape,8,"f64le")?;
        let mut v=Cursor::new(self,&row["second"],&shape,8,"f64le")?;
        let mut g=Cursor::new(self,gradient,&shape,8,"f64le")?;
        let inputs=[w.window(b,c)?,m.window(b,c)?,v.window(b,c)?,g.window(b,c)?];
        let outputs=[w.expected,m.expected,v.expected];
        let metadata=outputs.iter().try_fold(0u64,|n,total|
            n.checked_add(total.div_ceil(1<<20).checked_mul(2048).ok_or("E_LIMIT: optimizer output index")?)
                .ok_or("E_LIMIT: optimizer metadata"))?;
        let fixed=inputs.iter().sum::<u64>()+outputs.iter().map(|n|(*n).min(1<<20)).sum::<u64>()+8192;
        let spare=b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(fixed)
            .saturating_sub(metadata).saturating_sub(65536);
        let device=b.acceleration.optimizer_device_proposal_needed();
        // Preserve the signed optimizer's actual hardware specialization
        // whenever selected. Its separate comparison allowance still applies.
        let block=if device{n.min(65536)}else{n.min(65536).min(usize::try_from((spare/64).min(65536))?)};
        if block==0{return Err("E_RESOURCE_EXHAUSTED: exact optimizer input and output windows".into());}
        b.reserve(fixed+(block as u64)*64)?;
        for (reader,window) in [&mut w,&mut m,&mut v,&mut g].into_iter().zip(inputs){
            reader.buffer.try_reserve_exact(usize::try_from(window)?)?;
        }
        let mut out=[Builder::bounded(w.expected)?,Builder::bounded(m.expected)?,Builder::bounded(v.expected)?];
        let [rate,decay,beta1,beta2,epsilon,_,scale,c1,c2]=coefficients;
        let sparse=!device&&crate::native_acceleration::exact_zero_controls(coefficients);
        let mixed_sparse=sparse&&b.acceleration.consume_complete_paged_adjoint();
        let decay_multiplier=1.0-rate*decay;
        for start in (0..n).step_by(block){
            let count=(n-start).min(block);b.charge(count as u64,c)?;
            let mut weights=w.take(count,b,c)?;
            let m_raw=m.take(count,b,c)?;let v_raw=v.take(count,b,c)?;let g_raw=g.take(count,b,c)?;
            // Positive-zero moments and positive-zero clipped gradients stay
            // bitwise positive zero. A zero gradient alone is insufficient:
            // old momentum, signed zero and nonzero weight decay all matter.
            // The outer caller still advances lineage and the AdamW clock.
            let started=std::time::Instant::now();
            let mut unchanged=sparse;
            if sparse{
                for page in m_raw.chunks(4096).chain(v_raw.chunks(4096)).chain(g_raw.chunks(4096)){
                    b.charge(page.len()as u64,c)?;
                    if page.iter().any(|x|*x!=0){unchanged=false;break;}
                }
            }
            if unchanged{
                b.charge((count as u64)*32,c)?;
                for (i,word) in weights.chunks_exact_mut(4).enumerate(){
                    if i%16384==0{b.charge(1,c)?;}
                    let old=f32::from_le_bytes((&*word).try_into()?);
                    if !old.is_finite(){return Err("E_NUMERIC: nonfinite sparse optimizer weight".into());}
                    let next=(old as f64*(1.0-rate*decay)-0.0)as f32;
                    if !next.is_finite(){return Err("E_NUMERIC: sparse optimizer weight overflow".into());}
                    word.copy_from_slice(&next.to_le_bytes());
                }
                if mixed_sparse{b.acceleration.record_zero_optimizer_scalars(count as u64);}
                b.acceleration.record_reference("adamw","update",started.elapsed().as_nanos().min(u64::MAX as u128)as u64,count as u64*32);
                out[0].push(self,&weights,b,c)?;out[1].push(self,&m_raw,b,c)?;out[2].push(self,&v_raw,b,c)?;
                continue;
            }
            let mut weight=weights.chunks_exact(4).map(|x|f32::from_le_bytes(x.try_into().expect("f32 span word"))).collect::<Vec<_>>();
            drop(weights);
            let decode=|raw:Vec<u8>|raw.chunks_exact(8).map(|x|f64::from_le_bytes(x.try_into().expect("f64 span word"))).collect::<Vec<_>>();
            let mut first=decode(m_raw);let mut second=decode(v_raw);let grad=decode(g_raw);
            if weight.iter().any(|x|!x.is_finite())||first.iter().chain(&second).chain(&grad).any(|x|!x.is_finite())||second.iter().any(|x|*x<0.0){return Err("E_INTEGRITY: actual optimizer slot values".into());}
            // Only an explicitly admitted numerical policy may use the GPU.
            // This block is independently checked under the existing route
            // qualification machinery; exact f64 reference is the fallback.
            let accelerated=crate::native_acceleration::adamw(&mut weight,&mut first,&mut second,&grad,coefficients,b,c)?;
            if !accelerated{
                let started=std::time::Instant::now();
                let mut simplified=0u64;
                for i in 0..count{if i%16384==0{b.charge(1,c)?;}
                    if mixed_sparse{if let Some(next)=crate::native_acceleration::exact_zero_update(weight[i],first[i],second[i],grad[i],decay_multiplier){
                        weight[i]=next;simplified+=1;continue;
                    }}
                    let g=grad[i]*scale;
                    first[i]=beta1*first[i]+(1.0-beta1)*g;
                    second[i]=beta2*second[i]+(1.0-beta2)*g*g;
                    weight[i]=(weight[i]as f64*(1.0-rate*decay)-rate*(first[i]/c1)/(libm::sqrt(second[i]/c2)+epsilon))as f32;
                }
                b.acceleration.record_zero_optimizer_scalars(simplified);
                // Keep the conservative existing work tariff, but the
                // receipt now counts actually eliminated full scalar steps.
                b.acceleration.record_reference("adamw","update",started.elapsed().as_nanos().min(u64::MAX as u128)as u64,count as u64*32);
            }
            b.charge(count as u64*32,c)?;
            if weight.iter().any(|x|!x.is_finite())||first.iter().chain(&second).any(|x|!x.is_finite())||second.iter().any(|x|*x<0.0){return Err("E_NUMERIC: actual streamed parameter update".into());}
            let raw=weight.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();out[0].push(self,&raw,b,c)?;drop(raw);
            let raw=first.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();out[1].push(self,&raw,b,c)?;drop(raw);
            let raw=second.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();out[2].push(self,&raw,b,c)?;
        }
        w.finish()?;m.finish()?;v.finish()?;g.finish()?;
        let [w,m,v]=out;Ok([w.finish(self,&shape,"f32le",b,c)?,m.finish(self,&shape,"f64le",b,c)?,v.finish(self,&shape,"f64le",b,c)?])
    }
    fn retain_live(&self,records:&[&Value],b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        b.with_live_scope(|b|{
            let mut keep=BTreeSet::<String>::new();
            for record in records{
                for span in record["nativeSpans"].as_array().ok_or("E_INTEGRITY: actual live record spans")?{
                    b.charge(1,c)?;self.authorize(span)?;let key=operative::field(span,"sha256")?;
                    if !keep.contains(key){b.reserve(256)?;keep.insert(key.to_owned());}
                }
            }
            let mut refs=self.references.lock().map_err(|_|"E_INTERNAL: private scratch references")?;
            let mut created=self.created.lock().map_err(|_|"E_INTERNAL: private scratch ownership")?;
            let mut dead=Vec::new();
            for key in refs.keys(){
                b.charge(1,c)?;
                if !self.pinned.contains(key)&&!keep.contains(key){
                    b.reserve(128)?;dead.try_reserve(1)?;dead.push(key.clone());
                }
            }
            for key in dead{
                b.charge(1,c)?;let reference=refs.get(&key).ok_or("E_INVARIANT: scratch span")?;
                if created.contains_key(&key){
                    let path=scratch_path(&self.root,reference)?;
                    std::fs::remove_file(path)?;self.entries.fetch_sub(1,Ordering::AcqRel);self.used.fetch_sub(size(reference)?,Ordering::AcqRel);created.remove(&key);
                }
                let extra=crate::native_program::value_bytes(reference,b.max_bytes,0)?.checked_add(key.len()as u64+896).ok_or("E_LIMIT: span index reclamation")?;
                refs.remove(&key);self.external_weights.lock().map_err(|_|"E_INTERNAL: native retained weight scope")?.remove(&key);self.metadata.fetch_sub(extra,Ordering::AcqRel);
            }Ok(())
        })
    }
    fn observed_result(&self,result:&Value,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
        let digest=b.with_live_scope(|b|{
            let scratch=operative::canonical_scratch(result,&mut |n|b.charge(n,c))?;
            b.reserve(scratch)?;
            operative::digest_metered("native-acquisition-result",result,&mut |n|b.charge(n,c))
        })?;
        self.publish_parameters(&result["checkpoint"],b,c)?;
        *self.result.lock().map_err(|_|"E_INTERNAL: observed acquisition result")?=Some(digest);
        Ok(())
    }
}

/// Test-only deliberate corruption of a sealed, disposable fixture. Real
/// publication must remain immutable. Restore its exact protection before
/// running any verifier, so rejection tests authenticate changed bytes
/// rather than merely noticing a temporary writable mode.
#[cfg(test)]
pub(crate) fn fixture_replace_immutable(path:&Path,bytes:&[u8])->Result<()>{
    let meta=std::fs::symlink_metadata(path)?;
    assert!(meta.file_type().is_file());
    let original=meta.permissions();
    let mut writable=original.clone();
    #[cfg(unix)]{
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(original.mode()&0o222,0);
        writable.set_mode(original.mode()|0o200);
    }
    #[cfg(not(unix))]{writable.set_readonly(false);}
    std::fs::set_permissions(path,writable)?;
    let result=(||->Result<()>{
        let mut file=std::fs::OpenOptions::new().write(true).truncate(true).open(path)?;
        file.write_all(bytes)?;file.sync_all()?;Ok(())
    })();
    std::fs::set_permissions(path,original)?;
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::io::Write;
    #[test]
    fn streaming_native_digest_matches_the_existing_neutral_chunk_contract(){
        let bytes=b"actual retained native parameter bytes";let mut stream=chunk_hash(bytes.len()as u64);
        stream.update(&bytes[..7]);stream.update(&bytes[7..]);
        assert_eq!(format!("{:x}",stream.finalize()),Digest::chunk(ChunkKind::NATIVE,bytes).to_string());
    }
    #[cfg(unix)]
    #[test]
    fn independent_owned_journals_share_only_newly_produced_exact_immutable_bytes()->Result<()>{
        use std::os::unix::fs::MetadataExt;
        let root=tempfile::tempdir()?;let base=root.path().join("asterion-native-acquisition-work");
        let a=base.join("ab".repeat(32)).join("00000000-0000-0000-0000-000000000001");
        let z=base.join("cd".repeat(32)).join("00000000-0000-0000-0000-000000000002");
        std::fs::create_dir_all(&a)?;std::fs::create_dir_all(&z)?;
        let a=std::fs::canonicalize(a)?;let z=std::fs::canonicalize(z)?;
        let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let first=Storage::open(&a,16<<20,None,&mut host)?;
        first.admit_metadata(1<<20)?;first.grant(Arc::new(operative::ReadMeter::new(16<<20)),8<<20)?;
        let mut b=NumericBudget::new(16<<20,1<<28);
        let tensor=Tensor::new(vec![16384],vec![0.125;16384])?;
        let record=first.save_f32(&tensor,&mut b,&c)?;
        let promote=|record:&Value|json!({"parameters":{"owned":{"tensor":record,"first":record,"second":record}}});
        first.publish_parameters(&promote(&record),&mut b,&c)?;
        let reference=&record["nativeSpans"][0];let origin=span_path(&a,reference)?;
        let scope=shared_scope(&a).ok_or("E_FIXTURE: private owner scope")?;
        assert_eq!(std::fs::metadata(&origin)?.nlink(),1);
        drop(first);
        // Model the cold process: dispose its connection and all volatile
        // hints for this owner scope. Reuse now depends on the durable index.
        if let Some(lock)=SHARED_PUBLISHED.get(){
            let mut memo=lock.lock().map_err(|_|"E_FIXTURE: shared memo")?;
            memo.paths.retain(|(owner,_),_|owner!=&scope);
            memo.fifo.retain(|(owner,_)|owner!=&scope);
        }
        let locator=DurableSharedLocator::open(&scope).ok_or("E_FIXTURE: durable shared locator")?;
        assert_eq!(locator.lookup(operative::field(reference,"sha256")?),Some(origin.clone()));
        drop(locator);
        let second=Storage::open(&z,16<<20,None,&mut host)?;
        second.admit_metadata(1<<20)?;second.grant(Arc::new(operative::ReadMeter::new(16<<20)),8<<20)?;
        let same=second.save_f32(&tensor,&mut b,&c)?;
        assert_eq!(same,record);assert_eq!(second.written(),0);
        second.publish_parameters(&promote(&same),&mut b,&c)?;
        let target=span_path(&z,&same["nativeSpans"][0])?;
        assert_eq!(std::fs::metadata(&origin)?.ino(),std::fs::metadata(&target)?.ino());
        assert_eq!(std::fs::metadata(&target)?.nlink(),2);
        let changed=Tensor::new(vec![16384],vec![0.25;16384])?;
        let different=second.save_f32(&changed,&mut b,&c)?;
        assert_ne!(different,record);assert!(second.written()>0);
        std::fs::remove_file(&origin)?;
        assert!(target.is_file());assert_eq!(std::fs::metadata(&target)?.nlink(),1);
        std::fs::remove_file(&target)?;
        // Neither the process-local nor the durable locator owns a link
        // or preserves retired bytes; a stale hint is removed on lookup.
        assert!(!target.exists());
        let locator=DurableSharedLocator::open(&scope).ok_or("E_FIXTURE: durable shared locator")?;
        assert!(locator.lookup(operative::field(reference,"sha256")?).is_none());Ok(())
    }
    #[test]
    fn large_lineage_fingerprint_keeps_canonical_bytes_and_bounds_workspace(){
        let root=tempfile::tempdir().unwrap();
        let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits{work:10_000_000,..Limits::default()},&c);
        let storage=Storage::open(root.path(),1<<20,None,&mut host).unwrap();
        storage.admit_metadata(1<<16).unwrap();
        let roots=(0..4096u64).map(|id|format!("{id:064x}")).collect::<Vec<_>>();
        let mut actual=json!({"lineage":roots,"note":"e\u{301}","metadata":{"origin":"owned","signed":false}});
        let resident=crate::native_program::value_bytes(&actual,8<<20,0).unwrap();
        let scratch=operative::canonical_scratch(&actual,&mut |_|Ok(())).unwrap();
        assert!(scratch<32<<10);
        let canonical=operative::canonical(&actual).unwrap();
        let domain=b"native-acquisition-result";
        let mut hash=Sha256::new();
        hash.update(b"ASTERION/request/v1\0");hash.update((domain.len()as u64).to_le_bytes());hash.update(domain);
        hash.update((canonical.len()as u64).to_le_bytes());hash.update(&canonical);
        let expected=format!("{:x}",hash.finalize());
        let mut numeric=NumericBudget::new(resident+(32<<10),10_000_000);
        numeric.reserve(resident).unwrap();
        storage.observed_result(&actual,&mut numeric,&c).unwrap();
        assert_eq!(storage.result.lock().unwrap().as_ref(),Some(&expected));
        assert_eq!(numeric.live_bytes,resident);
        storage.verify_result(&actual,&mut host).unwrap();
        actual["lineage"][4095]=json!("substituted");
        assert!(storage.verify_result(&actual,&mut host).is_err());
        let err=operative::digest_metered("native-acquisition-result",&actual,&mut |_|Err("E_CANCELLED: fixture revoked".into())).unwrap_err();
        assert!(err.to_string().contains("E_CANCELLED"));
    }
    #[test]
    fn acquired_values_remain_streamed_immutable_spans_across_checkpoint_recovery(){
        let root=tempfile::tempdir().unwrap();let cancelled=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&cancelled);
        let storage=Storage::open(root.path(),32<<20,None,&mut host).unwrap();storage.admit_metadata(1<<20).unwrap();
        storage.grant(Arc::new(operative::ReadMeter::new(16<<20)),8<<20).unwrap();
        let tensor=Tensor::new(vec![1<<18],vec![0.25;1<<18]).unwrap();let mut numeric=NumericBudget::new(16<<20,1<<28);numeric.reserve(tensor.bytes().unwrap()*2).unwrap();
        let record=storage.save_f32(&tensor,&mut numeric,&cancelled).unwrap();
        assert!(record.get("values").is_none());assert!(record["bytes"].is_u64());assert!(serde_json::to_vec(&record).unwrap().len()<4096);
        assert_eq!(storage.written(),1<<20);
        let checkpoint=json!({"parameters":{"owned-parameter":{"tensor":record}}});
        // This fixture intentionally publishes its single raw tensor as a
        // standalone storage record; fill the three slot references to drive
        // the same promotion path without creating a real acquisition result.
        let promotion=json!({"checkpoint":{"parameters":{"owned-parameter":{"tensor":checkpoint["parameters"]["owned-parameter"]["tensor"],"first":checkpoint["parameters"]["owned-parameter"]["tensor"],"second":checkpoint["parameters"]["owned-parameter"]["tensor"]}}}});
        storage.observed_result(&promotion,&mut numeric,&cancelled).unwrap();drop(storage);
        let recovered=Storage::open(root.path(),32<<20,Some(&checkpoint),&mut host).unwrap();recovered.admit_metadata(1<<20).unwrap();
        recovered.grant(Arc::new(operative::ReadMeter::new(16<<20)),8<<20).unwrap();
        let actual=recovered.load_f32(&checkpoint["parameters"]["owned-parameter"]["tensor"],&mut numeric,&cancelled).unwrap();
        assert_eq!(actual.values,tensor.values);assert_eq!(actual.shape,tensor.shape);
        let reference=&checkpoint["parameters"]["owned-parameter"]["tensor"]["nativeSpans"][0];
        let path=span_path(root.path(),reference).unwrap();let mut changed=std::fs::read(&path).unwrap();changed[..4].copy_from_slice(&[1,2,3,4]);fixture_replace_immutable(&path,&changed).unwrap();
        assert!(recovered.load_f32(&checkpoint["parameters"]["owned-parameter"]["tensor"],&mut numeric,&cancelled).is_err());
    }
    #[test]
    fn paged_embedding_uses_granted_windows_and_reauthenticates_only_evicted_spans(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let storage=Storage::open(root.path(),32<<20,None,&mut host).unwrap();
        let reads=Arc::new(operative::ReadMeter::new(64<<20));
        storage.admit_metadata(1<<20).unwrap();storage.grant(reads.clone(),16<<20).unwrap();
        for (pages,stride,access,misses) in [
            // Complete fit: repeated scans must not thrash at sixteen pages.
            (41usize,1usize,(0..41).cycle().take(123).collect::<Vec<usize>>(),41usize),
            // Three slots including the token operand. Touching zero first
            // retires one, not zero, when two is admitted.
            (4,65536,vec![0,1,0,2,0,1,3],5),
        ]{
            let mut b=NumericBudget::new(6<<20,2_000_000_000);
            let mut full=Sha256::new();let mut spans=vec![];
            for i in 0..pages{
                let raw=(i as f32+0.25).to_le_bytes().repeat(stride);
                full.update(&raw);spans.push(storage.save_span(&raw,&mut b,&c).unwrap());
            }
            let table=json!({"shape":[pages*stride,1],"dtype":"f32le","bytes":pages*stride*4,
                "sha256":format!("{:x}",full.finalize()),"nativeSpans":spans});
            let tokens=Tensor::new(vec![access.len()],access.iter().map(|i|(*i*stride) as f32).collect()).unwrap();
            let ids=b.with_live_scope(|b|storage.save_f32(&tokens,b,&c)).unwrap();
            let before=reads.used();
            let output=b.with_live_scope(|b|crate::owned_training::paged::run_forward(&storage,"embedding",
                &[ids,table],&[access.len(),1],&json!({}),b,&c)).unwrap();
            // Initial full digest validation, then one authenticated load per
            // miss. Every independent read includes a trailing EOF probe.
            assert_eq!(reads.used()-before,((pages+misses)*(stride*4+1)+2*(access.len()*4+1))as u64);
            let result=storage.load_f32(&output,&mut b,&c).unwrap();
            assert_eq!(result.values,access.iter().map(|i|*i as f32+0.25).collect::<Vec<_>>());
            assert!(b.peak_bytes<=b.max_bytes);
        }
    }
    #[test]
    fn batched_matrix_reads_each_fragmented_weight_row_once_per_output_window(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let storage=Storage::open(root.path(),32<<20,None,&mut host).unwrap();
        let reads=Arc::new(operative::ReadMeter::new(16<<20));
        storage.admit_metadata(1<<20).unwrap();storage.grant(reads.clone(),16<<20).unwrap();
        let mut b=NumericBudget::new(6<<20,2_000_000_000);
        // Four weight pages but only three cache slots. A scalar walk
        // exhausts the exact read grant long before finishing the first row.
        let n=65536usize;
        let mut spans=vec![];let mut hash=Sha256::new();
        let weights=[0.125f32,0.25,0.125,0.5];
        for weight in weights{
            let raw=weight.to_le_bytes().repeat(n);
            hash.update(&raw);spans.push(storage.save_span(&raw,&mut b,&c).unwrap());
        }
        let matrix=json!({"shape":[1,4,n],"dtype":"f32le","bytes":n*16,
            "sha256":format!("{:x}",hash.finalize()),"nativeSpans":spans});
        // Reordering the two large opposite products would change the
        // first row. The second checks that the output block moves forward.
        let lhs=Tensor::new(vec![1,2,4],vec![1e30,1.0,-1e30,2.0,-2.0,-8.0,4.0,1.0]).unwrap();
        let input=b.with_live_scope(|b|storage.save_f32(&lhs,b,&c)).unwrap();
        let before=reads.used();
        let output=b.with_live_scope(|b|crate::owned_training::paged::run_forward(&storage,"batch_matmul",
            &[input,matrix],&[1,2,n],&json!({}),b,&c)).unwrap();
        assert_eq!(reads.used()-before,3*(33+4*(n as u64*4+1)));
        let actual=storage.load_f32(&output,&mut b,&c).unwrap();
        for (row,source) in lhs.values.chunks_exact(4).enumerate(){
            let mut sum=0.0f64;
            for (&x,w) in source.iter().zip(weights){sum+=x as f64*w as f64;}
            assert!(actual.values[row*n..(row+1)*n].iter().all(|v|v.to_bits()==(sum as f32).to_bits()));
        }
        assert!(b.peak_bytes<=b.max_bytes);
    }
    #[cfg(unix)]
    #[test]
    fn dormant_optimizer_slot_is_retained_exactly_and_verified_when_used()->Result<()>{
        let root=tempfile::tempdir()?;let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let first=Storage::open(root.path(),32<<20,None,&mut host)?;
        first.admit_metadata(1<<20)?;first.grant(Arc::new(operative::ReadMeter::new(64<<20)),16<<20)?;
        let mut b=NumericBudget::new(24<<20,2_000_000_000);
        let shape=[128usize];let master=first.generate_f32(&shape,1,&mut |i|Ok(i as f32),&mut b,&c)?;
        let moment=first.save_f64(&vec![0.3125;shape[0]],&shape,&mut b,&c)?;
        let checkpoint=json!({"parameters":{"owned":{"tensor":master,"first":moment,"second":moment,"step":1,
            "acquisition":{"updates":1,"evidence":["original"],"objectives":["objective"]}}}});
        first.persist_seed(&checkpoint,&mut b,&c)?;drop(first);
        let storage=Storage::open(root.path(),32<<20,Some(&checkpoint),&mut host)?;
        storage.admit_metadata(1<<20)?;let reads=Arc::new(operative::ReadMeter::new(64<<20));
        storage.grant(reads.clone(),16<<20)?;
        let record=&checkpoint["parameters"]["owned"]["second"];
        let before=reads.used();
        assert!(storage.retain_inactive_optimizer_record(record,true,&mut b,&c)?);
        assert_eq!(reads.used(),before);
        storage.validate_record(record,true,&mut b,&c)?;
        assert!(reads.used()>before);
        let after=reads.used();
        assert!(!storage.retain_inactive_optimizer_record(record,true,&mut b,&c)?);
        assert_eq!(reads.used(),after);
        Ok(())
    }
    #[test]
    fn inherited_copy_preserves_sparse_exact_bytes_without_sharing_writable_source()->Result<()>{
        let root=tempfile::tempdir()?;
        let source=root.path().join("source");let dest=root.path().join("dest");
        let mut raw=vec![0u8;1<<20];raw[8191]=0x80;*raw.last_mut().unwrap()=7;
        std::fs::write(&source,&raw)?;
        assert!(!shareable_span(&source,raw.len()as u64)?);
        let mut output=std::fs::OpenOptions::new().write(true).create_new(true).open(&dest)?;
        let mut written=0;
        for block in raw.chunks(65536){append_fresh_pages(&mut output,block,&mut written)?;}
        finish_private_span_copy(&output,raw.len()as u64,written)?;drop(output);
        assert!(shareable_span(&dest,raw.len()as u64)?);
        assert_eq!(std::fs::read(&source)?,raw);assert_eq!(std::fs::read(&dest)?,raw);
        assert!(!shareable_span(&source,raw.len()as u64)?);
        Ok(())
    }
    #[cfg(unix)]
    #[test]
    fn independently_emitted_positive_zero_pages_reuse_one_verified_span_without_rehashing()->Result<()>{
        use std::os::unix::fs::PermissionsExt;
        let root=tempfile::tempdir()?;let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);let storage=Storage::open(root.path(),16<<20,None,&mut host)?;
        storage.admit_metadata(1<<20)?;
        let reads=Arc::new(operative::ReadMeter::new(32<<20));
        storage.grant(reads.clone(),16<<20)?;
        let mut b=NumericBudget::new(16<<20,1<<29);
        let page=vec![0u8;1<<20];let shape=[page.len()/8];
        let run=|b:&mut NumericBudget|->Result<Value>{
            let mut builder=Builder::bounded(page.len()as u64)?;
            builder.push(&storage,&page,b,&c)?;
            builder.finish(&storage,&shape,"f64le",b,&c)
        };
        let before=b.work;let first=run(&mut b)?;let cold=b.work-before;
        let before=b.work;let read=reads.used();let second=run(&mut b)?;let warm=b.work-before;
        assert_eq!(first,second);assert!(warm<cold);assert_eq!(reads.used(),read);
        let reference=&first["nativeSpans"][0];
        let path=scratch_path(root.path(),reference)?;
        let permission=std::fs::metadata(&path)?.permissions();
        std::fs::set_permissions(&path,std::fs::Permissions::from_mode(permission.mode()|0o200))?;
        let mut file=std::fs::OpenOptions::new().write(true).open(&path)?;
        file.write_all(&[7])?;file.sync_all()?;drop(file);
        std::fs::set_permissions(&path,permission)?;
        assert!(run(&mut b).is_err());
        Ok(())
    }
    #[cfg(unix)]
    #[test]
    fn readonly_shared_rollback_page_reuses_exact_slot_witness_and_invalidates_on_alias_change()->Result<()>{
        use std::os::unix::fs::PermissionsExt;
        let root=tempfile::tempdir()?;let sibling=tempfile::tempdir()?;let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);let storage=Storage::open(root.path(),32<<20,None,&mut host)?;
        storage.admit_metadata(1<<20)?;storage.grant(Arc::new(operative::ReadMeter::new(32<<20)),16<<20)?;
        let mut b=NumericBudget::new(16<<20,1<<28);let shape=[4096usize];
        let weight=storage.generate_f32(&shape,1,&mut |i|Ok(i as f32*0.125),&mut b,&c)?;
        let moment=storage.save_f64(&vec![0.25;shape[0]],&shape,&mut b,&c)?;
        let cp=json!({"parameters":{"owned":{"tensor":weight,"first":moment,"second":moment,"step":1,"acquisition":{"updates":1,"evidence":["s"],"objectives":["o"]}}}});
        storage.persist_seed(&cp,&mut b,&c)?;drop(storage);
        let span=&cp["parameters"]["owned"]["tensor"]["nativeSpans"][0];let file=span_path(root.path(),span)?;
        let alias=sibling.path().join("shared");std::fs::hard_link(&file,&alias)?;
        let mut first=Budget::new(Limits::default(),&c);verify_retained_checkpoint(root.path(),&cp,&mut first)?;
        let mut repeat=Budget::new(Limits::default(),&c);verify_retained_checkpoint(root.path(),&cp,&mut repeat)?;
        assert!(first.read_bytes>0&&repeat.read_bytes<first.read_bytes);
        let permissions=std::fs::metadata(&alias)?.permissions();std::fs::set_permissions(&alias,std::fs::Permissions::from_mode(permissions.mode()|0o200))?;
        let mut writer=std::fs::OpenOptions::new().write(true).open(&alias)?;writer.write_all(&[7])?;writer.sync_all()?;drop(writer);std::fs::set_permissions(&alias,permissions)?;
        let mut changed=Budget::new(Limits::default(),&c);assert!(verify_retained_checkpoint(root.path(),&cp,&mut changed).is_err());
        Ok(())
    }
    #[cfg(unix)]
    #[test]
    fn complete_repeated_zero_slots_verify_actual_pages_once_and_detect_changed_bytes()->Result<()>{
        use std::os::unix::fs::PermissionsExt;
        let root=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&cancel);let storage=Storage::open(root.path(),64<<20,None,&mut host)?;
        storage.admit_metadata(4<<20)?;storage.grant(Arc::new(operative::ReadMeter::new(128<<20)),64<<20)?;
        let mut n=NumericBudget::new(64<<20,2_000_000_000);let shape=[1_048_579usize];
        let weight=n.with_live_scope(|b|storage.generate_f32(&shape,1,&mut |_|Ok(0.0),b,&cancel))?;
        let zero=n.with_live_scope(|b|storage.zero_f64(&shape,b,&cancel))?;
        let checkpoint=json!({"parameters":{"weight":{"tensor":weight,"first":zero,"second":zero,"step":0,"acquisition":{"updates":0,"evidence":[],"objectives":[]}}}});
        storage.persist_seed(&checkpoint,&mut n,&cancel)?;drop(storage);
        let zero=&checkpoint["parameters"]["weight"]["second"];
        // The logical optimizer slot is over 8 MiB; grant enough work for
        // deterministic full-slot hashing as well as the actual unique pages.
        let limits=||Limits{work:100_000_000,..Limits::default()};
        let mut b=Budget::new(limits(),&cancel);let mut buffer=[0u8;65536];
        assert!(verify_repeated_zero_slot(root.path(),zero,shape[0]as u64*8,&mut buffer,&mut b)?);
        assert!(b.read_bytes<shape[0]as u64*8/2,"actual zero page read instead of logical extent");
        let path=span_path(root.path(),&zero["nativeSpans"][0])?;
        let permissions=std::fs::metadata(&path)?.permissions();std::fs::set_permissions(&path,std::fs::Permissions::from_mode(permissions.mode()|0o200))?;
        let mut file=std::fs::OpenOptions::new().write(true).open(&path)?;file.write_all(&[1])?;file.sync_all()?;drop(file);std::fs::set_permissions(&path,permissions)?;
        let mut changed_budget=Budget::new(limits(),&cancel);
        let err=verify_repeated_zero_slot(root.path(),zero,shape[0]as u64*8,&mut buffer,&mut changed_budget).unwrap_err();
        assert!(err.to_string().contains("nonzero bytes in zero optimizer span"),"{err}");Ok(())
    }
    #[test]
    fn repeated_zero_moment_extents_reuse_digest_without_changing_dense_bytes()->Result<()>{
        let root=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&cancel);
        let storage=Storage::open(root.path(),64<<20,None,&mut host)?;
        storage.admit_metadata(4<<20)?;storage.grant(Arc::new(operative::ReadMeter::new(128<<20)),64<<20)?;
        let n=1_704_321usize;let total=n as u64*8;
        // Unusual extent avoids overlapping the standard fixture shapes.
        let mut b=NumericBudget::new(64<<20,2_000_000_000);
        let before=b.work;let first=b.with_live_scope(|b|storage.zero_f64(&[n],b,&cancel))?;
        let cold=b.work-before;let before=b.work;
        let second=b.with_live_scope(|b|storage.zero_f64(&[1,n],b,&cancel))?;
        let warm=b.work-before;
        assert_eq!(first["bytes"],total);assert_eq!(first["sha256"],second["sha256"]);
        assert_eq!(first["nativeSpans"],second["nativeSpans"]);assert_ne!(first["shape"],second["shape"]);
        assert_eq!(first["sha256"],format!("{:x}",Sha256::digest(vec![0u8;total as usize])));
        assert!(cold.saturating_sub(warm)>=total-1,"cold {cold}, warm {warm}");
        // A digest cache never substitutes for the actual authorized pages.
        storage.validate_record(&first,true,&mut b,&cancel)?;
        storage.validate_record(&second,true,&mut b,&cancel)?;
        Ok(())
    }
    #[cfg(unix)]
    #[test]
    fn immutable_record_validation_reuses_only_unchanged_authorized_physical_bytes(){
        use std::os::unix::fs::PermissionsExt;
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let first=Storage::open(root.path(),32<<20,None,&mut host).unwrap();
        first.admit_metadata(1<<20).unwrap();first.grant(Arc::new(operative::ReadMeter::new(64<<20)),16<<20).unwrap();
        let mut b=NumericBudget::new(24<<20,2_000_000_000);
        let shape=[32768usize];let record=first.generate_f32(&shape,1,&mut |i|Ok(i as f32*0.25),&mut b,&c).unwrap();
        let zero=first.zero_f64(&shape,&mut b,&c).unwrap();
        let checkpoint=json!({"parameters":{"weight":{"tensor":record,"first":zero,"second":zero,"step":0,
            "acquisition":{"updates":0,"evidence":[],"objectives":[]}}}});
        first.persist_seed(&checkpoint,&mut b,&c).unwrap();drop(first);
        let mut host=Budget::new(Limits::default(),&c);
        let storage=Storage::open(root.path(),32<<20,Some(&checkpoint),&mut host).unwrap();
        let reads=Arc::new(operative::ReadMeter::new(64<<20));
        storage.admit_metadata(1<<20).unwrap();storage.grant(reads.clone(),16<<20).unwrap();
        let record=&checkpoint["parameters"]["weight"]["tensor"];
        let before=reads.used();storage.validate_record(record,false,&mut b,&c).unwrap();
        let checked=reads.used();assert!(checked-before>=shape[0]as u64*4);
        storage.validate_record(record,false,&mut b,&c).unwrap();
        assert_eq!(reads.used(),checked,"unchanged immutable validation must not reread any numeric bytes");
        let path=span_path(root.path(),&record["nativeSpans"][0]).unwrap();
        let mode=std::fs::metadata(&path).unwrap().permissions().mode();
        std::fs::set_permissions(&path,std::fs::Permissions::from_mode(mode|0o200)).unwrap();
        let mut file=std::fs::OpenOptions::new().write(true).open(&path).unwrap();
        file.write_all(&42f32.to_le_bytes()).unwrap();file.sync_all().unwrap();drop(file);
        std::fs::set_permissions(&path,std::fs::Permissions::from_mode(mode)).unwrap();
        assert!(storage.validate_record(record,false,&mut b,&c).is_err(),"changed physical bytes must fail exact revalidation");
    }
    #[test]
    fn actual_detached_encoder_reuses_only_exact_retained_weights_and_input()->Result<()>{
        use crate::owned_artwork_flow::{cached_encoder,Acquired};
        let root=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&cancel);
        let mut numeric=NumericBudget::new(32<<20,2_000_000_000);
        let key="parameter/codec.encoder.actual_fixture.weight";
        let initial=Storage::open(root.path(),32<<20,None,&mut host)?;
        initial.admit_metadata(2<<20)?;initial.grant(Arc::new(operative::ReadMeter::new(32<<20)),16<<20)?;
        let tensor=initial.save_f32(&Tensor::new(vec![1,2],vec![2.0,-3.0])?,&mut numeric,&cancel)?;
        let zero=initial.zero_f64(&[1,2],&mut numeric,&cancel)?;
        let checkpoint=json!({"sourceRevision":"exact-encoder-fixture","step":1,"parameters":{(key):{"tensor":tensor,"first":zero,"second":zero,
            "step":100,"acquisition":{"updates":100,"evidence":["actual-source"],"objectives":["actual-codec"]}}}});
        initial.persist_seed(&checkpoint,&mut numeric,&cancel)?;drop(initial);
        let storage=Storage::open(root.path(),32<<20,Some(&checkpoint),&mut host)?;
        storage.admit_metadata(2<<20)?;storage.grant(Arc::new(operative::ReadMeter::new(32<<20)),16<<20)?;
        let source=Acquired{saved:&checkpoint,store:&storage};
        let program=json!({"version":1,"origin":"asterion-developed",
            "inputs":{"media":{"shape":[1,2],"dtype":"f32le"}},
            "parameters":{(key):{"shape":[1,2],"dtype":"f32le","acquisitionKey":key}},
            "nodes":[{"id":"latent-value","op":"linear","inputs":["media",key],"shape":[1,1],"attrs":{}}],
            "outputs":{"latent":"latent-value"}});
        let input=Tensor::new(vec![1,2],vec![0.5,0.25])?;
        let first=cached_encoder(&program,&input,&source,&checkpoint,&storage,&mut numeric,&cancel)?;
        let repeated=cached_encoder(&program,&input,&source,&checkpoint,&storage,&mut numeric,&cancel)?;
        assert_eq!(first.values,vec![0.25]);assert_eq!(repeated.values,first.values);
        assert_eq!(numeric.acceleration.receipt()["pagedPrimitiveCalls"]["immutable-acquired-encoder/projection-cache-hit"],1);
        let different=Tensor::new(vec![1,2],vec![0.5,0.5])?;
        assert_eq!(cached_encoder(&program,&different,&source,&checkpoint,&storage,&mut numeric,&cancel)?.values,vec![-0.5]);
        assert_eq!(numeric.acceleration.receipt()["pagedPrimitiveCalls"]["immutable-acquired-encoder/projection-cache-hit"],1);
        Ok(())
    }
    #[test]
    fn ordered_scan_authenticates_each_span_once_and_checks_the_final_digest(){
        use crate::owned_training::ordered::Stream;
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let storage=Storage::open(root.path(),32<<20,None,&mut host).unwrap();
        let reads=Arc::new(operative::ReadMeter::new(64<<20));
        storage.admit_metadata(1<<20).unwrap();storage.grant(reads.clone(),16<<20).unwrap();
        let mut b=NumericBudget::new(24<<20,2_000_000_000);
        let shape=[(1usize<<18)+23];
        let record=b.with_live_scope(|b|storage.generate_f32(&shape,1,&mut |i|
            Ok(if i%2==0{-0.0f32}else{(i as f32)*0.25}),b,&c)).unwrap();
        let before=reads.used();
        let mut scan=Stream::open(&storage,&record,&shape,"f32le",&mut b,&c).unwrap();
        for start in (0..shape[0]).step_by(8191){
            let n=(shape[0]-start).min(8191);
            let raw=scan.take32(start,n,&mut b,&c).unwrap();
            for (i,v) in raw.iter().enumerate(){
                let j=start+i;let expected=if j%2==0{-0.0f32}else{(j as f32)*0.25};
                assert_eq!(v.to_bits(),expected.to_bits());
            }
        }
        scan.finish().unwrap();
        assert_eq!(reads.used()-before,(shape[0]*4+2) as u64);
        let mut altered=record.clone();altered["sha256"]=json!("0".repeat(64));
        let mut scan=Stream::open(&storage,&altered,&shape,"f32le",&mut b,&c).unwrap();
        for start in (0..shape[0]).step_by(8192){
            scan.take32(start,(shape[0]-start).min(8192),&mut b,&c).unwrap();
        }
        assert!(scan.finish().is_err());
        let mut scan=Stream::open(&storage,&record,&shape,"f32le",&mut b,&c).unwrap();
        scan.take32(0,1,&mut b,&c).unwrap();
        assert!(scan.take32(0,1,&mut b,&c).is_err());
        c.store(true,Ordering::Release);
        assert!(scan.take32(1,1,&mut b,&c).is_err());
        assert!(scan.finish().is_err());
        c.store(false,Ordering::Release);
        let mut tight=NumericBudget::new(2<<20,2_000_000_000);
        assert!(storage.ordered_input(&record,&shape,"f32le",&mut tight,&c).unwrap().is_none());
        let mut fallback=Stream::open(&storage,&record,&shape,"f32le",&mut tight,&c).unwrap();
        assert_eq!(fallback.take32(0,1,&mut tight,&c).unwrap()[0].to_bits(),(-0.0f32).to_bits());
        assert!(fallback.finish().is_err());
    }
    #[test]
    fn exact_zero_spans_and_decay_survive_adaptive_optimizer_blocks(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let storage=Storage::open(root.path(),64<<20,None,&mut host).unwrap();
        storage.admit_metadata(4<<20).unwrap();
        let reads=Arc::new(operative::ReadMeter::new(192<<20));
        storage.grant(reads.clone(),64<<20).unwrap();
        let mut wide=NumericBudget::new(24<<20,2_000_000_000);
        let mut tight=NumericBudget::new(8<<20,2_000_000_000);
        let shape=[(1usize<<18)+15];
        let zero=wide.with_live_scope(|b|storage.zero_f64(&shape,b,&c)).unwrap();
        assert_eq!(zero["nativeSpans"][0],zero["nativeSpans"][1]);
        assert_ne!(zero["nativeSpans"][1],zero["nativeSpans"][2]);
        assert_eq!(reads.used(),0);
        assert_eq!(storage.written(),(1<<20)+15*8);
        let seed=|i:usize|if i%3==0{-0.0f32}else if i%3==1{0.125f32}else{-0.25f32};
        let weight=wide.with_live_scope(|b|storage.generate_f32(&shape,1,&mut |i|Ok(seed(i)),b,&c)).unwrap();
        let row=json!({"tensor":weight,"first":zero,"second":zero});
        let controls=[0.001,0.01,0.9,0.999,1e-8,0.0,0.5,0.1,0.001];
        let narrow=tight.with_live_scope(|b|storage.update_adamw(&row,&zero,controls,b,&c)).unwrap();
        let broad=wide.with_live_scope(|b|storage.update_adamw(&row,&zero,controls,b,&c)).unwrap();
        assert_eq!(narrow,broad);
        assert_eq!(narrow[1],zero);assert_eq!(narrow[2],zero);
        let mut index=0usize;
        storage.read(&narrow[0],4,&shape,"f32le",&mut tight,&c,|word|{
            let target=(seed(index)as f64*(1.0-controls[0]*controls[1])-0.0)as f32;
            assert_eq!(f32::from_le_bytes(word.try_into()?).to_bits(),target.to_bits());index+=1;Ok(())
        }).unwrap();
        assert_eq!(index,shape[0]);assert!(tight.peak_bytes<=8<<20);
        // A zero observation cannot suppress a surviving signed history.
        let past=wide.with_live_scope(|b|storage.save(shape[0],8,&shape,"f64le",1,b,&c,|i,raw|{
            let x=if i==shape[0]-1{-0.0f64}else if i==1{0.5f64}else{0.0f64};
            raw.extend_from_slice(&x.to_le_bytes());Ok(())
        })).unwrap();
        let signed=wide.with_live_scope(|b|storage.save(shape[0],8,&shape,"f64le",1,b,&c,|i,raw|{
            let x=if i==shape[0]-1{-0.0f64}else{0.0f64};
            raw.extend_from_slice(&x.to_le_bytes());Ok(())
        })).unwrap();
        let row=json!({"tensor":weight,"first":past,"second":zero});
        let narrow=tight.with_live_scope(|b|storage.update_adamw(&row,&signed,controls,b,&c)).unwrap();
        let broad=wide.with_live_scope(|b|storage.update_adamw(&row,&signed,controls,b,&c)).unwrap();
        assert_eq!(narrow,broad);
        let mut index=0usize;
        storage.read(&narrow[1],8,&shape,"f64le",&mut tight,&c,|word|{
            let target=if index==shape[0]-1{-0.0f64}else if index==1{0.5*controls[2]}else{0.0f64};
            assert_eq!(f64::from_le_bytes(word.try_into()?).to_bits(),target.to_bits());index+=1;Ok(())
        }).unwrap();
    }
    #[test]
    fn inactive_zero_decay_update_retains_bit_exact_master_and_moments_with_less_readback()->Result<()>{
        let root=tempfile::tempdir()?;let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);let storage=Storage::open(root.path(),48<<20,None,&mut host)?;
        storage.admit_metadata(2<<20)?;let reads=Arc::new(operative::ReadMeter::new(128<<20));
        storage.grant(reads.clone(),24<<20)?;
        let mut exact=NumericBudget::new(32<<20,2_000_000_000);
        let mut fast=NumericBudget::new(32<<20,2_000_000_000);
        let mode=crate::native_acceleration::TRAINING_MODE;
        let policy=crate::native_acceleration::training_policy(&json!(mode))?;
        fast.acceleration.configure(&json!({"policy":{"trainingAcceleration":mode,"acceleration":policy}}))?;
        let shape=[(1usize<<18)+23];
        let weights=exact.with_live_scope(|b|storage.generate_f32(&shape,1,&mut |i|
            Ok(if i%3==0{-0.0f32}else if i%3==1{0.125}else{-0.25}),b,&c))?;
        let zero=exact.with_live_scope(|b|storage.zero_f64(&shape,b,&c))?;
        let row=json!({"tensor":weights,"first":zero,"second":zero});
        let mut baseline_norm=-0.0f64;
        let before=reads.used();storage.accumulate_squares(&zero,&mut baseline_norm,&mut exact,&c)?;
        let reference_norm_reads=reads.used()-before;
        let mut accelerated_norm=-0.0f64;
        let before=reads.used();storage.accumulate_squares(&zero,&mut accelerated_norm,&mut fast,&c)?;
        assert_eq!(baseline_norm.to_bits(),accelerated_norm.to_bits());
        assert!(reads.used()-before<reference_norm_reads);
        let controls=[0.001,0.0,0.9,0.999,1e-8,0.0,0.5,0.1,0.001];
        let before=reads.used();let original=exact.with_live_scope(|b|storage.update_adamw(&row,&zero,controls,b,&c))?;
        let reference_reads=reads.used()-before;
        let before=reads.used();let retained=fast.with_live_scope(|b|storage.update_adamw(&row,&zero,controls,b,&c))?;
        assert_eq!(original,retained);assert_eq!(retained[0],weights);assert_eq!(retained[1],zero);
        assert!(reads.used()-before<reference_reads);
        let mut decay=controls;decay[1]=0.01;
        let moved=fast.with_live_scope(|b|storage.update_adamw(&row,&zero,decay,b,&c))?;
        assert_ne!(moved[0],weights);
        Ok(())
    }
    #[test]
    fn staged_adamw_retains_exact_slots_under_smaller_than_all_active_grant(){
        let root=tempfile::tempdir().unwrap();let cancelled=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&cancelled);
        let shape=[(1<<20)+17];let n=shape[0];
        let storage=Storage::open(root.path(),192<<20,None,&mut host).unwrap();
        storage.admit_metadata(8<<20).unwrap();storage.grant(Arc::new(operative::ReadMeter::new(192<<20)),128<<20).unwrap();
        let mut numeric=NumericBudget::new(16<<20,4_000_000_000);
        let weight=numeric.with_live_scope(|b|storage.generate_f32(&shape,1,&mut |_|Ok(0.25),b,&cancelled)).unwrap();
        let zero=numeric.with_live_scope(|b|storage.zero_f64(&shape,b,&cancelled)).unwrap();
        let gradient=numeric.with_live_scope(|b|storage.save(n,8,&shape,"f64le",1,b,&cancelled,|_,raw|{raw.extend_from_slice(&0.125f64.to_le_bytes());Ok(())})).unwrap();
        let row=json!({"tensor":weight,"first":zero,"second":zero});
        let controls=[0.001,0.01,0.9,0.999,1e-8,0.0,0.5,0.1,0.001];
        let next=numeric.with_live_scope(|b|storage.update_adamw(&row,&gradient,controls,b,&cancelled)).unwrap();
        let g=0.125f64*controls[6];let m=(1.0-controls[2])*g;let v=(1.0-controls[3])*g*g;
        let w=(0.25f64*(1.0-controls[0]*controls[1])-controls[0]*(m/controls[7])/(libm::sqrt(v/controls[8])+controls[4]))as f32;
        for (i,(record,width,dtype)) in next.iter().zip([(4,"f32le"),(8,"f64le"),(8,"f64le")]).map(|(r,(w,d))|(r,w,d)).enumerate(){
            storage.read(record,width,&shape,dtype,&mut numeric,&cancelled,|word|{
                if i==0{assert_eq!(f32::from_le_bytes(word.try_into()?).to_bits(),w.to_bits());}
                else{assert_eq!(f64::from_le_bytes(word.try_into()?).to_bits(),if i==1{m.to_bits()}else{v.to_bits()});}Ok(())
            }).unwrap();
        }
        assert!(numeric.peak_bytes<20*n as u64);
        let checkpoint=json!({"parameters":{"owned":{"step":1,"tensor":next[0],"first":next[1],"second":next[2]}}});
        storage.observed_result(&json!({"checkpoint":checkpoint}),&mut numeric,&cancelled).unwrap();drop(storage);
        let mut verification=Budget::new(Limits{read_bytes:128<<20,work:1<<30,..Limits::default()},&cancelled);
        verify_retained_checkpoint(root.path(),&checkpoint,&mut verification).unwrap();
        let recovered=Storage::open(root.path(),192<<20,Some(&checkpoint),&mut host).unwrap();
        recovered.admit_metadata(8<<20).unwrap();recovered.grant(Arc::new(operative::ReadMeter::new(192<<20)),128<<20).unwrap();
        for key in ["tensor","first","second"]{recovered.validate_record(&checkpoint["parameters"]["owned"][key],key=="second",&mut numeric,&cancelled).unwrap();}
        cancelled.store(true,Ordering::Release);
        assert!(recovered.update_adamw(&checkpoint["parameters"]["owned"],&gradient,controls,&mut numeric,&cancelled).is_err());
        cancelled.store(false,Ordering::Release);
        for key in ["tensor","first","second"]{recovered.validate_record(&checkpoint["parameters"]["owned"][key],key=="second",&mut numeric,&cancelled).unwrap();}
    }
    #[test]
    fn larger_granted_gradient_cache_avoids_dirty_page_replay_without_changing_bits(){
        fn observe(slots:usize)->(String,u64,u64){
            let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
            let mut host=Budget::new(Limits::default(),&c);let mut b=NumericBudget::new(32<<20,2_000_000_000);
            let words=24*ADJOINT_PAGE;let storage=Storage::open(root.path(),32<<20,None,&mut host).unwrap();
            let reads=Arc::new(operative::ReadMeter::new(64<<20));storage.admit_metadata(4<<20).unwrap();storage.grant(reads.clone(),64<<20).unwrap();
            let mut gradient=PrivateGradient::new(&storage,&[words],None,slots,&mut b,&c).unwrap();
            // Repeated distant channels reproduce a convolution's scatter
            // locality. The same ordered f64 contributions reach every page.
            for round in 0..6{for page in 0..24{gradient.add(page*ADJOINT_PAGE+round%2,(round as f64-2.0)/13.0,&mut b,&c).unwrap();}}
            let record=gradient.finish(&mut b,&c).unwrap();
            (record["sha256"].as_str().unwrap().into(),reads.used(),storage.written())
        }
        let small=observe(4);let wide=observe(24);
        assert_eq!(small.0,wide.0);assert!(small.1>wide.1*2);assert!(small.2>wide.2*2);
    }
    #[test]
    fn tight_adjoint_tail_transfer_preserves_forward_bytes_and_partial_last_span(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let words=(1usize<<18)+3;let n=words as u64*8;
        let store=Storage::open(root.path(),n,None,&mut host).unwrap();
        store.admit_metadata(1<<20).unwrap();
        store.grant(Arc::new(operative::ReadMeter::new(32<<20)),8<<20).unwrap();
        let mut b=NumericBudget::new(8<<20,1<<29);
        let mut g=PrivateGradient::new(&store,&[words],None,4,&mut b,&c).unwrap();
        g.add(3,0.125,&mut b,&c).unwrap();
        g.add(words-1,-0.375,&mut b,&c).unwrap();
        let record=g.finish(&mut b,&c).unwrap();
        assert_eq!(store.used.load(Ordering::Acquire),n);
        assert_eq!(record["nativeSpans"].as_array().unwrap().len(),3);
        assert_eq!(record["nativeSpans"][2]["bytes"],24);
        let actual=store.load_f64(&record,&[words],&mut b,&c).unwrap();
        assert_eq!(actual[3],0.125);assert_eq!(actual[words-1],-0.375);
        assert_eq!(actual.iter().filter(|v|**v!=0.0).count(),2);
        store.retain_live(&[],&mut b,&c).unwrap();
        assert_eq!(store.used.load(Ordering::Acquire),0);
        assert_eq!(store.entries.load(Ordering::Acquire),0);
    }
    #[test]
    fn refused_transfer_drops_only_private_bytes_and_returns_no_partial_record(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);
        let mut host=Budget::new(Limits::default(),&c);
        let private=1u64<<20;
        let store=Storage::open(root.path(),private,None,&mut host).unwrap();
        store.admit_metadata(1<<20).unwrap();
        store.grant(Arc::new(operative::ReadMeter::new(2*private)),private-1).unwrap();
        let mut b=NumericBudget::new(8<<20,1<<28);
        let g=PrivateGradient::new(&store,&[1<<17],None,4,&mut b,&c).unwrap();
        assert!(g.finish(&mut b,&c).unwrap_err().to_string().contains("acquisition output grant"));
        assert!(store.references.lock().unwrap().is_empty());
        assert_eq!(store.used.load(Ordering::Acquire),0);
        assert_eq!(store.entries.load(Ordering::Acquire),0);
    }
    #[cfg(unix)]
    #[test]
    fn exact_repeated_produced_page_reuses_sealed_inode_but_detects_changed_bytes()->Result<()>{
        use std::os::unix::fs::PermissionsExt;
        let root=tempfile::tempdir()?;let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let store=Storage::open(root.path(),4<<20,None,&mut host)?;
        store.admit_metadata(1<<20)?;let reads=Arc::new(operative::ReadMeter::new(8<<20));store.grant(reads.clone(),4<<20)?;
        let mut b=NumericBudget::new(8<<20,1<<29);let raw=vec![0x6au8;1<<20];
        let page=store.save_span(&raw,&mut b,&c)?;let initial=reads.used();
        for _ in 0..4{assert_eq!(store.save_span(&raw,&mut b,&c)?,page);}
        assert_eq!(reads.used(),initial);assert_eq!(store.written(),raw.len() as u64);
        let path=scratch_path(root.path(),&page)?;let permissions=std::fs::metadata(&path)?.permissions();
        std::fs::set_permissions(&path,std::fs::Permissions::from_mode(permissions.mode()|0o200))?;
        let mut file=std::fs::OpenOptions::new().write(true).open(&path)?;file.write_all(&[0x7b])?;file.sync_all()?;drop(file);
        std::fs::set_permissions(&path,permissions)?;
        assert!(store.save_span(&raw,&mut b,&c).is_err());assert!(reads.used()>initial);
        Ok(())
    }
    #[test]
    fn scratch_span_denial_and_interrupted_writes_preserve_distinct_grants(){
        let root=tempfile::tempdir().unwrap();
        let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let chunk=64usize<<10;let raw=vec![7u8;chunk+16];let n=raw.len()as u64;
        // One complete payload fits exactly. A second byte, even under a
        // distinct digest, must fail until the first is retired.
        let storage=Storage::open(root.path(),n,None,&mut host).unwrap();
        storage.admit_metadata(1<<20).unwrap();
        storage.grant(Arc::new(operative::ReadMeter::new(1<<20)),n+chunk as u64).unwrap();
        let initial_index=storage.metadata.load(Ordering::Acquire);
        let mut b=NumericBudget::new(1<<20,1<<25);
        let assert_empty=|writes|{
            assert_eq!(storage.used.load(Ordering::Acquire),0);
            assert_eq!(storage.written(),writes);
            assert_eq!(storage.metadata.load(Ordering::Acquire),initial_index);
            assert!(storage.references.lock().unwrap().is_empty());
            assert!(storage.created.lock().unwrap().is_empty());
        };

        // Refusing a staging peak must not charge any output or expose an
        // otherwise readable content hash.
        assert!(storage.save_span(&vec![7u8;raw.len()+1],&mut b,&c).is_err());
        assert_empty(0);

        let sha=format!("{:x}",Sha256::digest(&raw));
        let staging=root.path().join(format!("acquisition-stage-{sha}"));
        let scratch=root.path().join(format!("acquisition-scratch-{sha}"));
        std::fs::create_dir(&staging).unwrap();
        assert!(storage.save_span(&raw,&mut b,&c).is_err());
        assert!(staging.is_dir());assert_empty(0);
        std::fs::remove_dir(&staging).unwrap();

        // Admit hashing and exactly one 64 KiB write; the second write is
        // refused deterministically. The first is charged even though no
        // live bytes or source permission escape from the failed call.
        let mut cut=NumericBudget::new(1<<20,n*4+2+chunk as u64);
        assert!(storage.save_span(&raw,&mut cut,&c).unwrap_err().to_string().contains("owned inference work"));
        assert!(!staging.exists()&&!scratch.exists());assert_empty(chunk as u64);

        let reference=storage.save_span(&raw,&mut b,&c).unwrap();
        assert_eq!(storage.used.load(Ordering::Acquire),n);
        assert_eq!(storage.written(),n+chunk as u64);
        assert_eq!(std::fs::read(&scratch).unwrap(),raw);
        assert_eq!(storage.save_span(&raw,&mut b,&c).unwrap(),reference);
        assert!(storage.save_span(&[42],&mut b,&c).unwrap_err().to_string().contains("immutable acquisition span storage"));
        assert_eq!(storage.used.load(Ordering::Acquire),n);
        let record=json!({"nativeSpans":[reference]});
        storage.retain_live(&[&record],&mut b,&c).unwrap();
        assert_eq!(storage.used.load(Ordering::Acquire),n);
        storage.retain_live(&[],&mut b,&c).unwrap();
        assert!(!scratch.exists());assert_empty(n+chunk as u64);

        // A retired scratch releases live capacity, not its write tariff.
        assert!(storage.save_span(&raw,&mut b,&c).unwrap_err().to_string().contains("acquisition output grant"));
        assert_empty(n+chunk as u64);
    }
    #[test]
    fn stale_scratch_is_reclaimed_without_touching_canonical_history(){
        let root=tempfile::tempdir().unwrap();let cancelled=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&cancelled);
        let raw=b"private interrupted activation";let sha=format!("{:x}",Sha256::digest(raw));
        let reference=json!({"sha256":sha,"nativeDigest":Digest::chunk(ChunkKind::NATIVE,raw).to_string(),"bytes":raw.len()});
        let scratch=scratch_path(root.path(),&reference).unwrap();let canonical=span_path(root.path(),&reference).unwrap();
        std::fs::write(&scratch,raw).unwrap();std::fs::write(&canonical,raw).unwrap();
        let storage=Storage::open(root.path(),1<<20,None,&mut host).unwrap();
        assert!(!scratch.exists());assert_eq!(std::fs::read(canonical).unwrap(),raw);
        assert!(storage.authorize(&reference).is_err());
    }
    #[test]
    fn unbound_spans_and_fabricated_acquisition_results_do_not_gain_authority(){
        let root=tempfile::tempdir().unwrap();let cancelled=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&cancelled);
        let storage=Storage::open(root.path(),1<<20,None,&mut host).unwrap();storage.admit_metadata(1<<16).unwrap();storage.grant(Arc::new(operative::ReadMeter::new(1<<20)),1<<20).unwrap();
        let forged=json!({"sha256":"00".repeat(32),"nativeDigest":"11".repeat(32),"bytes":4});
        assert!(storage.authorize(&forged).unwrap_err().to_string().starts_with("E_PERMISSION"));
        assert!(storage.verify_result(&json!({"acquisitionPerformed":true}),&mut host).is_err());
        let mut numeric=NumericBudget::new(1<<20,1<<20);let actual=json!({"acquisitionPerformed":true,"complete":false,"step":1});
        storage.observed_result(&actual,&mut numeric,&cancelled).unwrap();storage.verify_result(&actual,&mut host).unwrap();
        assert!(storage.verify_result(&json!({"acquisitionPerformed":true,"complete":true,"step":9}),&mut host).is_err());
    }
    #[test]
    fn paged_primitives_match_independent_resident_forward_adjoint_and_objective(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let store=Storage::open(root.path(),256<<20,None,&mut host).unwrap();
        store.admit_metadata(8<<20).unwrap();store.grant(Arc::new(operative::ReadMeter::new(1<<30)),256<<20).unwrap();
        let mut b=NumericBudget::new(32<<20,2_000_000_000);
        crate::owned_training::paged_reference_fixture(&store,&mut b,&c).unwrap();
    }
    #[test]
    fn actual_streamed_acquisition_resume_matches_uninterrupted_checkpoint_and_rejects_revocation(){
        use crate::owned_training::{acquire,tests::{Parents,parse,acquisition_fixture}};
        let uninterrupted_root=tempfile::tempdir().unwrap();let resumed_root=tempfile::tempdir().unwrap();
        let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let (program,graphs,input)=acquisition_fixture(4);
        let full_store=Storage::open(uninterrupted_root.path(),64<<20,None,&mut host).unwrap();
        full_store.admit_metadata(2<<20).unwrap();full_store.grant(Arc::new(operative::ReadMeter::new(1<<28)),64<<20).unwrap();
        let mut b=NumericBudget::new(32<<20,1<<29);
        let full=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,Some(&full_store),None).unwrap();
        let (program,graphs,mut input)=acquisition_fixture(2);
        let first_store=Storage::open(resumed_root.path(),64<<20,None,&mut host).unwrap();
        first_store.admit_metadata(2<<20).unwrap();first_store.grant(Arc::new(operative::ReadMeter::new(1<<28)),64<<20).unwrap();
        let mut b=NumericBudget::new(32<<20,1<<29);
        let first=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,Some(&first_store),None).unwrap();
        assert_eq!(first["complete"],false);assert_eq!(first["checkpoint"]["step"],2);drop(first_store);
        input["checkpoint"]=first["checkpoint"].clone();
        let second_store=Storage::open(resumed_root.path(),64<<20,Some(&input["checkpoint"]),&mut host).unwrap();
        second_store.admit_metadata(2<<20).unwrap();second_store.grant(Arc::new(operative::ReadMeter::new(1<<28)),64<<20).unwrap();
        let mut b=NumericBudget::new(32<<20,1<<29);c.store(true,Ordering::Release);
        assert!(acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,Some(&second_store),None).is_err());
        c.store(false,Ordering::Release);
        let mut verification=Budget::new(Limits{read_bytes:128<<20,work:1<<30,..Limits::default()},&c);
        verify_retained_checkpoint(resumed_root.path(),&input["checkpoint"],&mut verification).unwrap();
        let mut b=NumericBudget::new(32<<20,1<<29);
        let resumed=acquire(&program,&graphs,&input,&Parents,&mut b,&c,&parse,Some(&second_store),None).unwrap();
        assert_eq!(resumed["complete"],true);assert_eq!(resumed["checkpoint"]["cursors"],full["checkpoint"]["cursors"]);
        for name in ["weight","bias"]{
            let a=&resumed["checkpoint"]["parameters"][name];let z=&full["checkpoint"]["parameters"][name];
            for key in ["tensor","first","second"]{assert_eq!(a[key]["sha256"],z[key]["sha256"]);}
            assert_eq!(a["step"],z["step"]);assert_eq!(a["acquisition"],z["acquisition"]);
        }
    }

    #[test]
    fn oversized_embedding_is_read_without_resident_parameter_allocation(){
        let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);let mut host=Budget::new(Limits::default(),&c);
        let store=Storage::open(root.path(),128<<20,None,&mut host).unwrap();
        store.admit_metadata(4<<20).unwrap();store.grant(Arc::new(operative::ReadMeter::new(512<<20)),128<<20).unwrap();
        let mut b=NumericBudget::new(16<<20,2_000_000_000);
        crate::owned_training::oversized_parameter_fixture(&store,&mut b,&c).unwrap();
    }

}

#[cfg(any(test,all(target_os="android",feature="phone-qualification-fixtures")))]
pub(crate) fn inference_spill_fixture(root:&Path,b:&mut NumericBudget,c:&AtomicBool)->Result<Value>{
    use crate::owned_inference as inference;
    // Force actual graph-level spill under a smaller grant, not merely an
    // isolated call to a paged primitive. The descriptor's full hash is
    // generated independently and the source never materializes the table.
    let outer=tempfile::Builder::new().prefix("asterion-inference-fixture-").tempdir_in(root)?;
    let mut host=Budget::new(Limits{memory_bytes:128<<20,read_bytes:1<<30,work:4_000_000_000,output_bytes:1<<30,..Limits::default()},c);
    let store=Storage::open(outer.path(),128<<20,None,&mut host)?;
    store.admit_metadata(4<<20)?;store.grant(Arc::new(operative::ReadMeter::new(1<<30)),512<<20)?;
    struct Source<'a>{store:&'a Storage,visits:std::cell::Cell<u64>}
    impl ParameterSource for Source<'_>{
        fn inference_storage(&self)->Option<&dyn CheckpointStorage>{Some(self.store)}
        fn load(&self,_:&str,_:&Value,_:&mut NumericBudget,_:&AtomicBool)->Result<Tensor>{Err("E_FIXTURE: resident materialization of oversized parameter".into())}
        fn visit_f32(&self,_:&str,d:&Value,consume:&mut dyn FnMut(&[f32],&mut NumericBudget,&AtomicBool)->Result<()>,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
            self.visits.set(self.visits.get()+1);
            let n=extent(&integers(&d["shape"])?)?;b.with_live_scope(|b|{
                b.reserve(64<<10)?;
                for start in (0..n).step_by(16384){let count=(n-start).min(16384);b.charge(count as u64,c)?;
                    let block=(start..start+count).map(|i|(i%131)as f32/128.0).collect::<Vec<_>>();consume(&block,b,c)?;}
                Ok(())
            })
        }
    }
    let source=Source{store:&store,visits:std::cell::Cell::new(0)};let rows=2_097_153usize;let n=rows*4;
    let original_limit=b.max_bytes;b.max_bytes=original_limit.min(16<<20);
    let result=b.with_live_scope(|b|{
        b.reserve(4<<20)?;
        let mut hash=Sha256::new();for i in 0..n{if i%16384==0{b.charge((n-i).min(16384)as u64,c)?;}hash.update(((i%131)as f32/128.0).to_le_bytes());}
        let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"ids":{"shape":[2]}},"parameters":{"table":{"shape":[rows,4],"dtype":"f32le","sha256":format!("{:x}",hash.finalize()),"bytes":n*4}},
            "nodes":[{"id":"out","op":"embedding","inputs":["ids","table"],"shape":[2,4],"attrs":{}}],"outputs":{"value":"out"}});
        let ids=Tensor::new(vec![2],vec![0.0,(rows-1)as f32])?;
        let inputs=BTreeMap::from([("ids".to_owned(),ids)]);
        let output=inference::execute(&graph,&inputs,&source,b,c)?;
        let expected=(0..4).chain((rows-1)*4..rows*4).map(|i|(i%131)as f32/128.0).collect::<Vec<_>>();
        if output["value"].values!=expected{return Err("E_FIXTURE: graph-level paged parameter output".into());}
        let peak=b.peak_bytes;
        let field=json!({"version":1,"origin":"asterion-developed","inputs":{"state":{"shape":[1,4]},"time":{"shape":[1]}},"parameters":{},"nodes":[
            {"id":"v","op":"add","inputs":["state","time"],"shape":[1,4],"attrs":{}}],"outputs":{"velocity":"v"}});
        let state=Tensor::new(vec![1,4],vec![0.0,0.25,-0.5,1.0])?;
        let inputs=BTreeMap::from([("state".to_owned(),state.clone())]);
        let observed=inference::integrate_paged(&store,&field,&inputs,&source,"state","time","velocity",&[1],5,b,c)?;
        let reference=inference::integrate(state,5,b,c,|s,t,_|Tensor::new(s.shape.clone(),s.values.iter().map(|x|*x+t).collect()))?;
        if observed.values.iter().map(|x|x.to_bits()).ne(reference.values.iter().map(|x|x.to_bits())){return Err("E_FIXTURE: paged Heun differs from resident reference".into());}
        if peak>16<<20||store.written()==0{return Err("E_FIXTURE: actual bounded private spill not observed".into());}
        // Same-state/time aggregation must match the resident path even when
        // additional typed scene pages have to be spilled. This numerical
        // fixture checks the operative integrator, not aesthetic competence.
        let bias=[0f32,1./128.,2./128.,3./128.];let mut bias_hash=Sha256::new();
        for value in bias{bias_hash.update(value.to_le_bytes());}
        let field=json!({"version":1,"origin":"asterion-developed","inputs":{"state":{"shape":[1,4]},"time":{"shape":[1]},"native":{"shape":[1,4]},"native_mask":{"shape":[1,4]},"source":{"shape":[1,4]}},"parameters":{"bias":{"shape":[1,4],"dtype":"f32le","sha256":format!("{:x}",bias_hash.finalize()),"bytes":16}},"nodes":[
            {"id":"masked","op":"mul","inputs":["native","native_mask"],"shape":[1,4],"attrs":{}},
            {"id":"state_time","op":"add","inputs":["state","time"],"shape":[1,4],"attrs":{}},
            {"id":"conditioned","op":"add","inputs":["state_time","masked"],"shape":[1,4],"attrs":{}},
            {"id":"local","op":"add","inputs":["conditioned","source"],"shape":[1,4],"attrs":{}},
            {"id":"v","op":"add","inputs":["local","bias"],"shape":[1,4],"attrs":{}}],"outputs":{"velocity":"v"}});
        let state=Tensor::new(vec![1,4],vec![0.0,0.25,-0.5,1.0])?;
        let native=Tensor::new(vec![1,4],vec![0.25,-0.125,0.75,0.25])?;
        let mask=Tensor::new(vec![1,4],vec![1.,0.,1.,1.])?;
        let pages=vec![
            (Tensor::new(vec![1,4],vec![-0.5,0.25,1.0,-0.75])?,Tensor::new(vec![1,4],vec![1.,1.,0.,1.])?),
            (Tensor::new(vec![1,4],vec![0.75,-1.0,0.5,0.125])?,Tensor::new(vec![1,4],vec![1.,0.,1.,0.])?)];
        let local=Tensor::new(vec![1,4],vec![0.4,-0.5,0.2,0.9])?;
        let wider=Tensor::new(vec![1,4],vec![-0.2,0.6,0.5,0.0])?;let weight=0.3f32;
        let inputs=BTreeMap::from([("state".to_owned(),state.clone()),("native".to_owned(),native.clone()),("native_mask".to_owned(),mask.clone()),("source".to_owned(),local.clone())]);
        let before=source.visits.get();
        let observed=inference::integrate_paged_artwork(&store,&field,&inputs,&source,"state","time","velocity",&[1],5,&pages,Some((&wider,weight)),b,c)?;
        if source.visits.get()!=before+1{return Err("E_FIXTURE: immutable Artwork field parameter was not reused".into());}
        let reference=inference::integrate(state,5,b,c,|s,t,_|{
            let mut merged=(0..4).map(|i|(((s.values[i]+t)+native.values[i]*mask.values[i])+local.values[i])+bias[i]).collect::<Vec<_>>();
            for (p,(values,mask)) in pages.iter().enumerate(){for i in 0..4{
                let next=(((s.values[i]+t)+values.values[i]*mask.values[i])+local.values[i])+bias[i];merged[i]+=(next-merged[i])/(p+2) as f32;
            }}
            for i in 0..4{let global=(((s.values[i]+t)+native.values[i]*mask.values[i])+wider.values[i])+bias[i];merged[i]+=(global-merged[i])*weight;}
            Tensor::new(s.shape.clone(),merged)
        })?;
        if observed.values.iter().map(|x|x.to_bits()).ne(reference.values.iter().map(|x|x.to_bits())){return Err("E_FIXTURE: paged multi-context Heun differs from resident reference".into());}
        Ok(json!({"parameterBytes":n*4,"peakNumericalBytes":peak,"scratchWrittenBytes":store.written(),"exactEmbeddingCompared":true,"exactHeunCompared":true,"exactArtworkContextHeunCompared":true,"exactArtworkGlobalLocalHeunCompared":true,"artworkParameterSourceVisits":source.visits.get()-before,"canonicalWrite":false,"actual":b.acceleration.receipt()}))
    });b.max_bytes=original_limit;result
}
#[cfg(test)]
#[test]
fn graph_level_spill_and_heun_have_an_independent_reference(){
    let root=tempfile::tempdir().unwrap();let c=AtomicBool::new(false);let mut b=NumericBudget::new(32<<20,4_000_000_000);
    inference_spill_fixture(root.path(),&mut b,&c).unwrap();
}

#[cfg(test)]
#[test]
fn actual_source_free_paged_probe_preserves_state_time_and_scoped_context_without_reimporting_weights(){
    use crate::owned_inference as inf;
    let root=tempfile::tempdir().unwrap();let stop=AtomicBool::new(false);
    let result=(||->Result<()>{
        let mut host=Budget::new(Limits{memory_bytes:64<<20,read_bytes:128<<20,output_bytes:128<<20,work:10_000_000,..Default::default()},&stop);
        let store=Storage::open(root.path(),32<<20,None,&mut host)?;
        store.admit_metadata(1<<20)?;store.grant(Arc::new(operative::ReadMeter::new(128<<20)),64<<20)?;
        struct ProbeSource{visits:std::cell::Cell<usize>}
        impl ParameterSource for ProbeSource{
            fn load(&self,_:&str,_:&Value,_:&mut NumericBudget,_:&AtomicBool)->Result<Tensor>{Err("E_FIXTURE: direct resident parameter load".into())}
            fn visit_f32(&self,_:&str,_:&Value,consume:&mut dyn FnMut(&[f32],&mut NumericBudget,&AtomicBool)->Result<()>,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
                self.visits.set(self.visits.get()+1);consume(&[0.125,-0.25,0.5,1.],b,c)
            }
        }
        let source=ProbeSource{visits:std::cell::Cell::new(0)};let mut b=NumericBudget::new(16<<20,10_000_000);
        let d=[0.125f32,-0.25,0.5,1.];let mut digest=Sha256::new();for v in d{digest.update(v.to_le_bytes());}
        let s=json!([1,1,1,4]);let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"state":{"shape":s},"time":{"shape":[1]},"native":{"shape":s},"native_mask":{"shape":s}},
            "parameters":{"bias":{"shape":s,"dtype":"f32le","sha256":format!("{:x}",digest.finalize()),"bytes":16}},
            "nodes":[{"id":"masked","op":"mul","inputs":["native","native_mask"],"shape":s,"attrs":{}},
                {"id":"timed","op":"add","inputs":["state","time"],"shape":s,"attrs":{}},
                {"id":"conditioned","op":"add","inputs":["timed","masked"],"shape":s,"attrs":{}},
                {"id":"v","op":"add","inputs":["conditioned","bias"],"shape":s,"attrs":{}}],"outputs":{"velocity":"v"}});
        let tensor=|v:Vec<f32>|Tensor::new(vec![1,1,1,4],v);
        let state=tensor(vec![0.25,0.5,-0.75,1.])?;let native=tensor(vec![0.2,0.4,0.6,0.8])?;let mask=tensor(vec![1.,0.,1.,1.])?;
        let pages=vec![(tensor(vec![1.,-1.,0.25,0.5])?,tensor(vec![1.,1.,0.,1.])?),
            (tensor(vec![-0.5,0.75,1.25,-1.])?,tensor(vec![1.,1.,1.,1.])?)];
        let weights=vec![None,Some(vec![0.,0.25,0.5,0.])];let time=0.375;
        let inputs=BTreeMap::from([("state".into(),state.clone()),("native".into(),native.clone()),("native_mask".into(),mask.clone()),("time".into(),Tensor::new(vec![1],vec![time])?)]);
        let observed=inf::probe_paged_artwork_scoped(&store,&graph,&inputs,&source,"state","time","velocity",&[1],time,&pages,Some(&weights),&mut b,&stop)?;
        assert_eq!(source.visits.get(),1);
        let mut expected=(0..4).map(|i|((state.values[i]+time)+native.values[i]*mask.values[i])+d[i]).collect::<Vec<_>>();
        for (p,(values,mask)) in pages.iter().enumerate(){for i in 0..4{
            let z=((state.values[i]+time)+values.values[i]*mask.values[i])+d[i];
            if let Some(weights)=&weights[p]{if weights[i]!=0.{expected[i]+=(z-expected[i])*weights[i];}}else{expected[i]+=(z-expected[i])/(p+2)as f32;}
        }}
        assert_eq!(observed.values.iter().map(|v|v.to_bits()).collect::<Vec<_>>(),expected.iter().map(|v|v.to_bits()).collect::<Vec<_>>());
        assert_eq!(inputs["state"].values,state.values);
        assert!(store.written()>0);
        Ok(())
    })();result.unwrap();
}

#[cfg(test)]
#[test]
fn actual_session_cache_reuses_same_weight_without_reimport_and_drops_revision(){
    let root=tempfile::tempdir().unwrap();let directory=root.path().join("asterion-inference-scratch");
    std::fs::create_dir(&directory).unwrap();let stop=AtomicBool::new(false);
    struct Native{visits:std::cell::Cell<u64>}
    impl ParameterSource for Native{
        fn load(&self,_:&str,_:&Value,_:&mut NumericBudget,_:&AtomicBool)->Result<Tensor>{Err("E_FIXTURE: actual weight visit expected".into())}
        fn visit_f32(&self,_:&str,_:&Value,write:&mut dyn FnMut(&[f32],&mut NumericBudget,&AtomicBool)->Result<()>,b:&mut NumericBudget,c:&AtomicBool)->Result<()>{
            self.visits.set(self.visits.get()+1);write(&[0.125,-0.0,0.75,-0.25],b,c)
        }
    }
    let actual=[0.125f32,-0.0,0.75,-0.25];let bytes=actual.iter().flat_map(|v|v.to_le_bytes()).collect::<Vec<_>>();
    let descriptor=json!({"shape":[4],"dtype":"f32le","bytes":16,"sha256":format!("{:x}",Sha256::digest(bytes)),"chunks":[]});
    let source=Native{visits:std::cell::Cell::new(0)};
    let run=(||->Result<()>{
        let grant=InferenceScratchGrant::new(&json!({"directory":directory,"maximumStorageBytes":64<<20,"maximumWriteBytes":32<<20}))?;
        let invoke=|scope:&str,expected_visits:u64,expected_hits:u64|->Result<()>{
            let mut host=Budget::new(Limits{memory_bytes:64<<20,read_bytes:64<<20,output_bytes:64<<20,work:10_000_000,..Default::default()},&stop);
            let mut numeric=NumericBudget::new(32<<20,10_000_000);
            let scratch=grant.start(&mut host,&mut numeric,Arc::new(operative::ReadMeter::new(64<<20)),Some(scope.into()))?;
            let record=numeric.with_live_scope(|b|scratch.store.import_parameter(&source,"owned-weight",&descriptor,b,&stop))?;
            assert_eq!(source.visits.get(),expected_visits);
            assert_eq!(scratch.retained_weight_hits(),(expected_hits,16*expected_hits));
            let reopened=numeric.with_live_scope(|b|scratch.store.load_f32(&record,b,&stop))?;
            assert_eq!(reopened.values.iter().map(|v|v.to_bits()).collect::<Vec<_>>(),actual.iter().map(|v|v.to_bits()).collect::<Vec<_>>());
            assert_eq!(scratch.written(),if expected_hits==0{16}else{0});
            scratch.store.retain_live(&[],&mut numeric,&stop)?;
            // The next invocation cannot see the previous scratch directory.
            Ok(())
        };
        invoke("signed-package-A/revision-1",1,0)?;
        invoke("signed-package-A/revision-1",1,1)?;
        invoke("signed-package-A/revision-2",2,0)?;
        drop(grant);
        assert_eq!(std::fs::read_dir(&directory)?.count(),1);Ok(())
    })();run.unwrap();
}
