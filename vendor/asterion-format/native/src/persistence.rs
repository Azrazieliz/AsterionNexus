//! Append-only object snapshots, branch CAS and atomic initial compilation.
use super::{canonical, Package, Result, META, TABLES};
use rusqlite::{params, Connection, OpenFlags, OptionalExtension, TransactionBehavior};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::path::Path;
pub fn hash(raw: &[u8]) -> String {
    format!("{:x}", Sha256::digest(raw))
}
pub fn ident(s: &str) -> bool {
    s.len() <= 128
        && s.as_bytes().first().is_some_and(u8::is_ascii_alphabetic)
        && s.bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"._-".contains(&c))
}
/// A host-authorized atomic change. Resources are consumed one verified chunk at a time.
#[derive(Default)]
pub struct Delta<'a> {
    pub objects: &'a [Value],
    pub resources: Vec<(&'a str, &'a mut dyn std::io::Read)>,
    pub embedded: Vec<(&'a Package, &'a str)>,
    pub dependencies: Option<Value>,
    pub metadata: Option<Value>,
    pub entrypoints: Option<Value>,
}
impl Package {
    /// Create a neutral empty document using the ordinary v2 container.
    pub fn create_blank(path: &Path, id: &str, profile: &str) -> Result<String> {
        Self::create(path, id, profile, "new-document", Delta::default())
    }

    /// Copy the complete committed v2 database (including all branch heads and history).
    /// The caller chooses a new destination; existing destinations are never overwritten.
    pub fn duplicate(&self,destination:&Path,expected:&str)->Result<String>{
        let limits=Self::compatibility_copy_limits();
        let cancel=std::sync::atomic::AtomicBool::new(false);
        self.duplicate_bounded(destination,expected,u64::MAX,&mut crate::operative::Budget::new(limits,&cancel))
    }
    pub(crate) fn compatibility_copy_limits()->crate::operative::Limits{
        let mut limits=crate::operative::Limits::default();
        limits.work=1<<34;limits.read_bytes=1<<34;limits.output_bytes=1<<34;limits.branches=4_000_000;
        limits
    }
    pub(crate) fn duplicate_bounded(&self,destination:&Path,expected:&str,maximum:u64,b:&mut crate::operative::Budget<'_>)->Result<String>{
        use rusqlite::ffi;
        if self.1.is_some(){return Err("E_COMPATIBILITY: migrate historical package before Save As".into());}
        if b.limits.memory_bytes<16<<20{return Err("E_RESOURCE_EXHAUSTED: two live SQLite pagers and copy workspace".into());}
        let source=self.0.path().ok_or("E_IO")?;
        let directory=destination.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new("."));
        if std::fs::symlink_metadata(destination).is_ok(){return Err("E_CONFLICT: existing Save As target".into());}
        let allowed=maximum.min(fs2::available_space(directory)?/2);
        b.charge(64,0)?;
        let connection=Connection::open_with_flags(source,OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        connection.busy_timeout(std::time::Duration::from_secs(0))?;
        connection.execute_batch("PRAGMA trusted_schema=OFF; PRAGMA mmap_size=0; PRAGMA cache_size=-2048; BEGIN DEFERRED;")?;
        // The first read establishes the source snapshot. Keep that read
        // transaction open throughout the sliced copy and its page checks.
        let head:String=connection.query_row("SELECT hash FROM heads WHERE name='main'",[],|row|row.get(0))?;
        if head!=expected{return Err("E_CONFLICT: main head changed before Save As".into());}
        let page:u64=connection.pragma_query_value(None,"page_size",|row|row.get(0))?;
        let pages:u64=connection.pragma_query_value(None,"page_count",|row|row.get(0))?;
        let extent=page.checked_mul(pages).ok_or("E_LIMIT: physical Save As database extent")?;
        if !(512..=65536).contains(&page)||!page.is_power_of_two()||pages==0||pages>i32::MAX as u64||
            extent>allowed||b.read_bytes.checked_add(extent).is_none_or(|n|n>b.limits.read_bytes)||
            b.output_bytes.checked_add(extent).is_none_or(|n|n>b.limits.output_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact Save As snapshot extent".into());
        }
        let tmp=tempfile::NamedTempFile::new_in(directory)?;
        {
            let target=Connection::open(tmp.path())?;
            target.busy_timeout(std::time::Duration::from_secs(0))?;
            // Disposable stage only: no rollback sidecar overlaps the
            // admitted complete snapshot. The authoritative source stays read-only.
            target.execute_batch("PRAGMA trusted_schema=OFF; PRAGMA mmap_size=0; PRAGMA cache_size=-2048; PRAGMA journal_mode=OFF;")?;
            struct Backup(*mut ffi::sqlite3_backup);
            impl Drop for Backup{fn drop(&mut self){if !self.0.is_null(){unsafe{ffi::sqlite3_backup_finish(self.0);}}}}
            let database=b"main\0".as_ptr().cast();
            let raw=unsafe{ffi::sqlite3_backup_init(target.handle(),database,connection.handle(),database)};
            if raw.is_null(){return Err("E_UNAVAILABLE: SQLite staged backup initialization".into());}
            let mut handle=Backup(raw);
            let mut remaining=pages;
            loop{
                let next=remaining.min(32);
                if next==0{return Err("E_INTEGRITY: SQLite backup did not finish its pinned pages".into());}
                let bytes=next.checked_mul(page).ok_or("E_LIMIT: SQLite backup slice")?;
                b.charge(bytes.div_ceil(16)+next,bytes)?;
                crate::native_storage::retain(b,bytes)?;
                let status=unsafe{ffi::sqlite3_backup_step(handle.0,i32::try_from(next)?)};
                match status&0xff{
                    ffi::SQLITE_DONE|ffi::SQLITE_OK=>{},
                    ffi::SQLITE_BUSY|ffi::SQLITE_LOCKED=>return Err("E_PENDING: SQLite Save As snapshot busy".into()),
                    ffi::SQLITE_FULL|ffi::SQLITE_NOMEM=>return Err("E_RESOURCE_EXHAUSTED: SQLite Save As storage or heap grant".into()),
                    _=>return Err(format!("E_IO: SQLite Save As backup status {status}").into()),
                }
                let actual=u64::try_from(unsafe{ffi::sqlite3_backup_pagecount(handle.0)})?;
                let rest=u64::try_from(unsafe{ffi::sqlite3_backup_remaining(handle.0)})?;
                if actual!=pages||rest!=remaining-next{return Err("E_INTEGRITY: SQLite Save As source page vector changed".into());}
                remaining=rest;
                if status==ffi::SQLITE_DONE{if remaining!=0{return Err("E_INTEGRITY: incomplete SQLite staged backup".into());}break;}
            }
            let raw=std::mem::replace(&mut handle.0,std::ptr::null_mut());
            if unsafe{ffi::sqlite3_backup_finish(raw)}!=ffi::SQLITE_OK{return Err("E_IO: SQLite staged backup finish".into());}
        }
        drop(connection);
        b.check()?;
        if tmp.as_file().metadata()?.len()!=extent{return Err("E_INTEGRITY: SQLite Save As physical extent".into());}
        {
            let copy=Self::open(tmp.path())?;
            if copy.head("main")?!=expected{return Err("E_INTEGRITY: staged copy has another main head".into());}
            let raw:u64=copy.0.query_row("SELECT length(manifest) FROM snapshots WHERE hash=?",[expected],|r|r.get(0))?;
            b.charge(raw.div_ceil(8)+1,raw)?;
            copy.manifest(expected)?;
        }
        b.check()?;tmp.as_file().sync_all()?;b.check()?;
        tmp.persist_noclobber(destination)?;
        Ok(expected.to_owned())
    }

    /// Publish an independently edited copy to a host-authorized native file.
    /// This is a SQLite transaction, never a truncating file copy. Only a
    /// descendant of the exact destination head may be published.
    pub fn publish_from(&self,source:&Package,base:&str,revision:&str,cancel:&std::sync::atomic::AtomicBool)->Result<String>{
        self.publish_from_bounded(source,base,revision,&mut crate::operative::Budget::new(Self::compatibility_copy_limits(),cancel))
    }
    fn publication_manifest(&self,pin:&str,b:&mut crate::operative::Budget<'_>)->Result<Value>{
        b.charge(1,0)?;
        let bytes:u64=self.0.query_row("SELECT length(manifest) FROM snapshots WHERE hash=?",[pin],|r|r.get(0))?;
        let limit=b.limits.memory_bytes/5;
        if bytes>limit/4{return Err("E_RESOURCE_EXHAUSTED: publication manifest and retained history".into());}
        b.charge(bytes.checked_mul(4).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: historical manifest admission work")?,bytes)?;
        self.manifest_bounded(pin,limit)
    }
    fn publication_block(&self,key:&str,b:&mut crate::operative::Budget<'_>)->Result<Vec<u8>>{
        let maximum=(b.limits.memory_bytes/16).min(META as u64);
        b.charge(1,0)?;
        let (raw,stored):(u64,u64)=self.0.query_row(
            "SELECT size,length(payload) FROM blocks WHERE hash=?1 AND size BETWEEN 0 AND ?2 AND length(payload)<=?2",
            params![key,maximum],|r|Ok((r.get(0)?,r.get(1)?)))?;
        b.charge(raw.checked_add(stored).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: historical codec/hash admission work")?,stored)?;
        self.block_with_extent(key,usize::try_from(maximum)?,Some((raw,stored)))
    }
    pub(crate) fn publish_from_bounded(&self,source:&Package,base:&str,revision:&str,b:&mut crate::operative::Budget<'_>)->Result<String>{
        use std::collections::BTreeSet;
        b.check()?;
        if self.1.is_some()||source.1.is_some(){return Err("E_COMPATIBILITY: migrate before publication".into());}
        if source.head("main")?!=revision{return Err("E_CONFLICT: source revision changed".into());}
        let before=self.publication_manifest(base,b)?;
        let incoming=source.publication_manifest(revision,b)?;
        let same_identity=|m:&Value|m["id"]==before["id"]&&m["profile"]==before["profile"];
        if !same_identity(&incoming)||source.publication_manifest(base,b)?!=before{return Err("E_CONFLICT: publication identity or base".into());}
        drop(incoming);
        // Keep exact revision pins and the source's native byte/address
        // identities, not re-encoded copies of every historical object.
        let mut at=revision.to_owned();let mut lineage=BTreeSet::new();
        while at!=base{
            b.charge(1,0)?;
            if lineage.len()as u64>=b.limits.memory_bytes/2048||!lineage.insert(at.clone()){
                return Err("E_LIMIT: publication ancestry frontier".into());
            }
            let m=source.publication_manifest(&at,b)?;
            if !same_identity(&m){return Err("E_CONFLICT: publication lineage identity".into());}
            let parent=m["parent"].as_str().ok_or("E_CONFLICT: not a descendant")?.to_owned();
            let previous=source.publication_manifest(&parent,b)?;
            if !same_identity(&previous){return Err("E_CONFLICT: publication lineage identity".into());}
            for (id,hash) in previous["objects"].as_object().ok_or("E_SCHEMA")?{
                b.branch()?;
                if m["objects"].get(id)==Some(hash){continue;}
                let old_key=hash.as_str().ok_or("E_INDEX: historical object hash")?;
                let new_key=m["objects"][id].as_str().ok_or("E_AUTHORITY: a previously published object cannot be deleted here")?;
                let raw=source.publication_block(old_key,b)?;
                let old=crate::legacy_metadata::parse(&raw,Some(old_key),b.limits.memory_bytes/8)?;
                drop(raw);
                if old["authority"]!="editable"{return Err(format!("E_AUTHORITY: protected publication object {id}").into());}
                let raw=source.publication_block(new_key,b)?;
                let next=crate::legacy_metadata::parse(&raw,Some(new_key),b.limits.memory_bytes/8)?;
                for field in ["id","type","authority","schema"]{
                    if old.get(field)!=next.get(field){return Err(format!("E_AUTHORITY: changed {field} for {id}").into());}
                }
            }
            at=parent;
        }
        drop(lineage);drop(before);
        let mut db=self.writer()?;
        let kind:String=db.pragma_query_value(None,"journal_mode",|r|r.get(0))?;
        if !kind.eq_ignore_ascii_case("delete"){return Err("E_INCOMPATIBLE: legacy checked publication needs the existing DELETE rollback profile".into());}
        db.execute_batch("PRAGMA cache_spill=OFF; PRAGMA synchronous=EXTRA; PRAGMA mmap_size=0; PRAGMA cache_size=-2048;")?;
        let page:u64=db.pragma_query_value(None,"page_size",|r|r.get(0))?;
        let existing:u64=db.pragma_query_value(None,"page_count",|r|r.get(0))?;
        if !(512..=65536).contains(&page)||!page.is_power_of_two(){return Err("E_INTEGRITY: publication target page size".into());}
        let directory=Path::new(self.0.path().ok_or("E_IO")?).parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let available=fs2::available_space(directory)?/2;
        let rollback=existing.checked_mul(page+8).and_then(|n|n.checked_add(2<<16)).ok_or("E_LIMIT: legacy rollback extent")?;
        let growth=available.checked_sub(rollback).ok_or("E_RESOURCE_EXHAUSTED: simultaneous legacy pages and rollback storage")?
            .min(b.limits.output_bytes.saturating_sub(b.output_bytes));
        let maximum_pages=existing.checked_add(growth/page).ok_or("E_LIMIT: legacy publication pager growth")?;
        db.pragma_update(None,"max_page_count",maximum_pages)?;
        if db.pragma_query_value(None,"max_page_count",|r|r.get::<_,u64>(0))?>maximum_pages{
            return Err("E_RESOURCE_EXHAUSTED: legacy publication physical pager bound".into());
        }
        let tx=db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        Self::guard(&tx,"main",Some(base))?;
        Self::copy_compatibility_closure(&tx,source,revision,Some(base),b)?;
        b.check()?;
        if source.head("main")?!=revision{return Err("E_CONFLICT: source revision changed during publication".into());}
        b.charge(128,0)?;
        tx.execute("UPDATE heads SET hash=? WHERE name='main'",[revision])?;
        b.check()?;tx.commit()?;
        Ok(revision.to_owned())
    }
    fn copy_compatibility_closure(tx:&rusqlite::Transaction,source:&Package,root:&str,skip:Option<&str>,b:&mut crate::operative::Budget<'_>)->Result<()>{
        use std::collections::BTreeSet;
        let mut pending=vec![root.to_owned()];let mut visited=BTreeSet::new();
        let write_raw=|raw:&[u8],expected:&str,b:&mut crate::operative::Budget<'_>|->Result<()>{
            b.charge((raw.len()as u64).div_ceil(8)+1,0)?;
            if hash(raw)!=expected{return Err("E_INTEGRITY: copied native block digest".into());}
            let retained=tx.query_row("SELECT 1 FROM blocks WHERE hash=?",[expected],|r|r.get::<_,i64>(0)).optional()?;
            if retained.is_none(){
                crate::native_storage::retain(b,raw.len()as u64)?;
                tx.execute("INSERT INTO blocks VALUES(?, 'raw', ?, ?)",params![expected,raw.len(),raw])?;
            }
            Ok(())
        };
        while let Some(pin)=pending.pop(){
            b.branch()?;
            if skip==Some(pin.as_str())||visited.contains(&pin){continue;}
            if visited.len().saturating_add(pending.len())as u64>=b.limits.memory_bytes/2048{
                return Err("E_LIMIT: legacy publication graph retention".into());
            }
            visited.insert(pin.clone());
            let m=source.publication_manifest(&pin,b)?;
            for (id,key) in m["objects"].as_object().ok_or("E_SCHEMA")?{
                let key=key.as_str().ok_or("E_INDEX: staged object extent")?;
                let raw=source.publication_block(key,b)?;
                let object=crate::legacy_metadata::parse(&raw,Some(key),b.limits.memory_bytes/8)?;
                if object["id"]!=*id{return Err("E_INTEGRITY: staged object identity".into());}
                crate::schema::object(&object)?;drop(object);
                write_raw(&raw,key,b)?;
            }
            for resource in m["resources"].as_object().ok_or("E_SCHEMA")?.values(){
                let size=resource["size"].as_u64().ok_or("E_INDEX")?;
                for (i,key) in resource["chunks"].as_array().ok_or("E_INDEX")?.iter().enumerate(){
                    let digest=key.as_str().ok_or("E_INDEX")?;
                    let raw=source.publication_block(digest,b)?;
                    let offset=(i as u64).checked_mul(crate::CHUNK as u64).ok_or("E_LIMIT: legacy resource page offset")?;
                    if raw.len()as u64!=size.checked_sub(offset).ok_or("E_INTEGRITY: legacy resource position")?.min(crate::CHUNK as u64){
                        return Err("E_INTEGRITY: legacy resource extent".into());
                    }
                    write_raw(&raw,digest,b)?;
                }
            }
            if let Some(parent)=m["parent"].as_str(){
                let previous=source.publication_manifest(parent,b)?;
                if previous["id"]!=m["id"]||previous["profile"]!=m["profile"]{return Err("E_INTEGRITY: parent identity".into());}
                if pending.len().saturating_add(visited.len())as u64>=b.limits.memory_bytes/2048{return Err("E_LIMIT: publication parent queue".into());}
                pending.push(parent.to_owned());
            }
            for (id,key) in m["embedded"].as_object().ok_or("E_SCHEMA")?{
                let child=key.as_str().ok_or("E_INDEX")?;
                if source.publication_manifest(child,b)?["id"]!=*id{return Err("E_INTEGRITY: embedded identity".into());}
                if pending.len().saturating_add(visited.len())as u64>=b.limits.memory_bytes/2048{return Err("E_LIMIT: publication embedded queue".into());}
                pending.push(child.to_owned());
            }
            let length:u64=source.0.query_row("SELECT length(manifest) FROM snapshots WHERE hash=?",[&pin],|r|r.get(0))?;
            if length>b.limits.memory_bytes/20{return Err("E_LIMIT: staged legacy manifest wire size".into());}
            b.charge(length.div_ceil(8)+1,length)?;
            let raw:Vec<u8>=source.0.query_row("SELECT manifest FROM snapshots WHERE hash=?1 AND length(manifest)=?2",params![&pin,length],|r|r.get(0))?;
            if hash(&raw)!=pin{return Err("E_INTEGRITY: exact historical manifest wire".into());}
            crate::native_storage::retain(b,length)?;
            tx.execute("INSERT OR IGNORE INTO snapshots VALUES(?,?)",params![pin,raw])?;
        }
        Ok(())
    }
    pub fn create_compiled(
        path: &Path,
        id: &str,
        profile: &str,
        objects: &[Value],
        entries: &[String],
        deps: Value,
    ) -> Result<String> {
        Self::create(
            path,
            id,
            profile,
            "edit",
            Delta {
                objects,
                dependencies: Some(deps),
                entrypoints: Some(json!(entries)),
                ..Default::default()
            },
        )
    }
    pub fn create(
        path: &Path,
        id: &str,
        profile: &str,
        reason: &str,
        delta: Delta<'_>,
    ) -> Result<String> {
        Self::create_checked(path,id,profile,reason,delta,|_,_|Ok(()))
    }

    /// Validate the complete candidate before making its file visible.
    pub(crate) fn create_checked(
        path: &Path,
        id: &str,
        profile: &str,
        reason: &str,
        delta: Delta<'_>,
        validate: impl FnOnce(&Package, &str) -> Result<()>,
    ) -> Result<String> {
        if !ident(id) || !["intelligence", "knowledge", "asset", "model"].contains(&profile) {
            return Err("E_SCHEMA: profile or identity".into());
        }
        // Build next to the destination and atomically publish without replacing an existing file.
        let tmp = tempfile::NamedTempFile::new_in(
            path.parent()
                .filter(|p| !p.as_os_str().is_empty())
                .unwrap_or(Path::new(".")),
        )?;
        let mut db = Connection::open(tmp.path())?;
        let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        tx.execute_batch("PRAGMA application_id=1095980114; PRAGMA user_version=2;")?;
        for (_, sql) in TABLES {
            tx.execute(sql, [])?;
        }
        let mut m = json!({"version":2,"id":id,"profile":profile,"objects":{},"resources":{},"dependencies":{},"embedded":{},"entrypoints":[],"metadata":{},"parent":null,"reason":reason});
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut budget=crate::operative::Budget::new(Self::compatibility_copy_limits(),&cancel);
        Self::apply_delta(&tx,&mut m,delta,&mut budget)?;
        let rev=Self::record(&tx,"main",&m,&mut budget)?;
        tx.commit()?;
        drop(db);
        {
            let verified = Self::open(tmp.path())?;
            verified.manifest(&rev)?;
            validate(&verified,&rev)?;
        }
        tmp.persist_noclobber(path)?;
        Ok(rev)
    }
    fn put_object(tx:&rusqlite::Transaction,m:&mut Value,o:&Value,b:&mut crate::operative::Budget<'_>)->Result<()>{
        let retained=crate::native_program::value_bytes(m,b.limits.memory_bytes,0)?;
        let free=b.limits.memory_bytes.checked_sub(retained).ok_or("E_LIMIT: staged compatibility objects")?;
        let data=b.with_memory_cap(free,|b|{
            crate::schema::object(o)?;
            crate::legacy_metadata::encode(o,b)
        })?;
        let key=Self::block_into(tx,&data,b)?;
        m["objects"][o["id"].as_str().ok_or("E_SCHEMA")?]=json!(key);
        Ok(())
    }
    fn block_into(tx:&rusqlite::Transaction,data:&[u8],b:&mut crate::operative::Budget<'_>)->Result<String>{
        use std::io::Write;
        if data.len()>META||(data.len()as u64).checked_mul(4).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: compatibility codec and staged block workspace".into());
        }
        b.charge((data.len()as u64).div_ceil(8)+1,0)?;
        let key=hash(data);
        if tx.query_row("SELECT 1 FROM blocks WHERE hash=?",[&key],|r|r.get::<_,i64>(0)).optional()?.is_some(){
            return Ok(key);
        }
        b.charge((data.len()as u64).checked_mul(2).ok_or("E_LIMIT: compatibility compression work")?,0)?;
        // A compressed result is useful only if it is smaller than the raw
        // bytes. Stop compression at that exact cap rather than grow a
        // second incompressible copy without bound.
        struct Encoded{bytes:Vec<u8>,maximum:usize,overflow:bool}
        impl Write for Encoded{
            fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
                if self.bytes.len().checked_add(bytes.len()).is_none_or(|n|n>self.maximum){
                    self.overflow=true;return Err(std::io::Error::other("not smaller"));
                }
                self.bytes.extend_from_slice(bytes);Ok(bytes.len())
            }
            fn flush(&mut self)->std::io::Result<()>{Ok(())}
        }
        // The raw source is already borrowed; reserve the complete admitted
        // smaller-buffer capacity before entering the codec.
        let maximum=data.len().saturating_sub(1);
        let mut candidate=Vec::new();candidate.try_reserve_exact(maximum)?;
        let mut encoder=flate2::write::ZlibEncoder::new(Encoded{bytes:candidate,maximum,overflow:false},flate2::Compression::new(6));
        let compressed=match encoder.write_all(data){
            Ok(())=>encoder.finish().ok().map(|value|value.bytes),
            Err(_)if encoder.get_ref().overflow=>None,
            Err(error)=>return Err(error.into()),
        };
        let (codec,encoded)=compressed.as_ref().map_or(("raw",data),|value|("zlib",value.as_slice()));
        crate::native_storage::retain(b,encoded.len()as u64)?;
        tx.execute("INSERT OR IGNORE INTO blocks VALUES(?,?,?,?)",params![key,codec,data.len(),encoded])?;
        Ok(key)
    }
    fn apply_delta(tx:&rusqlite::Transaction,m:&mut Value,delta:Delta<'_>,b:&mut crate::operative::Budget<'_>) -> Result<()> {
        use std::collections::BTreeSet;
        use std::io::Read;
        let mut seen = BTreeSet::new();
        for o in delta.objects {
            if !seen.insert(o["id"].as_str().ok_or("E_SCHEMA")?) {
                return Err("E_COLLISION: duplicate object".into());
            }
            b.branch()?;Self::put_object(tx,m,o,b)?;
        }
        let mut names = BTreeSet::new();
        for (name, stream) in delta.resources {
            if !ident(name) || !names.insert(name) {
                return Err("E_COLLISION: resource name".into());
            }
            let mut chunks = vec![];
            let mut size = 0u64;
            if b.limits.memory_bytes<8*crate::CHUNK as u64{return Err("E_RESOURCE_EXHAUSTED: staged compatibility stream workspace".into());}
            let mut raw=vec![0;crate::CHUNK];
            loop{
                let mut filled=0;let mut eof=false;
                while filled<raw.len(){
                    b.check()?;
                    let available=usize::try_from(b.limits.read_bytes.saturating_sub(b.read_bytes).min(65536))?;
                    let request=available.min(raw.len()-filled);
                    if request==0{return Err("E_RESOURCE_EXHAUSTED: compatibility stream missing verified end".into());}
                    // Preserve the submitted window on error; otherwise
                    // retain only the observed input bytes before staging.
                    b.charge(1,0)?;
                    match stream.read(&mut raw[filled..filled+request]){
                        Ok(0)=>{eof=true;break;},
                        Ok(count)if count<=request=>{b.record_observed(count as u64,count as u64,false)?;filled+=count;},
                        Ok(_)=>return Err("E_INTEGRITY: oversized compatibility read receipt".into()),
                        Err(error)=>{b.record_observed(1,request as u64,false)?;return Err(error.into());},
                    }
                }
                if filled>0{
                    size=size.checked_add(filled as u64).filter(|n|*n<=9_007_199_254_740_991).ok_or("E_LIMIT")?;
                    b.branch()?;
                    if (chunks.len()as u64+1).checked_mul(256).is_none_or(|n|n>b.limits.memory_bytes/8){
                        return Err("E_RESOURCE_EXHAUSTED: retained compatibility chunk index".into());
                    }
                    chunks.push(Self::block_into(tx,&raw[..filled],b)?);
                }
                if eof{break;}
            }
            m["resources"][name] = json!({"chunks":chunks,"size":size});
        }
        for (source, pin) in delta.embedded {
            if source.1.is_some() {
                return Err("E_COMPATIBILITY: migrate historical snapshot before embedding".into());
            }
            let child=source.publication_manifest(pin,b)?;
            let id=child["id"].as_str().ok_or("E_TYPE")?;
            if m["id"]==id{return Err("E_DEP: self-embedding".into());}
            Self::copy_compatibility_closure(tx,source,pin,None,b)?;
            m["embedded"][id] = json!(pin);
        }
        for (key, value) in [
            ("dependencies", delta.dependencies),
            ("metadata", delta.metadata),
            ("entrypoints", delta.entrypoints),
        ] {
            if let Some(v) = value {
                m[key] = v;
            }
        }
        crate::schema::manifest(m)
    }
    fn record(tx:&rusqlite::Transaction,branch:&str,m:&Value,b:&mut crate::operative::Budget<'_>)->Result<String>{
        let raw=crate::legacy_metadata::encode(m,b)?;
        if raw.len() > META {
            return Err("E_LIMIT".into());
        }
        b.charge((raw.len()as u64).div_ceil(8)+1,0)?;
        let key=hash(&raw);
        crate::native_storage::retain(b,raw.len()as u64)?;
        tx.execute(
            "INSERT OR IGNORE INTO snapshots VALUES(?,?)",
            params![key, raw],
        )?;
        tx.execute(
            "INSERT OR REPLACE INTO heads VALUES(?,?)",
            params![branch, key],
        )?;
        Ok(key)
    }
    fn writer(&self) -> Result<Connection> {
        if self.1.is_some() {
            return Err("E_COMPATIBILITY: migrate legacy package before editing".into());
        }
        let path = self.0.path().ok_or("E_IO")?;
        let c = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_WRITE)?;
        c.execute_batch("PRAGMA trusted_schema=OFF;")?;
        // Verify the exact schema of the same handle used for the write inside each transaction.
        Ok(c)
    }
    fn guard(tx: &rusqlite::Transaction, branch: &str, expected: Option<&str>) -> Result<()> {
        if !ident(branch) {
            return Err("E_SCHEMA: branch".into());
        }
        let schema = tx
            .prepare("SELECT name,sql FROM sqlite_master ORDER BY name")?
            .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        if !schema
            .iter()
            .map(|(n, s)| (n.as_str(), s.as_str()))
            .eq(TABLES)
        {
            return Err("E_SCHEMA".into());
        }
        let actual: Option<String> = tx
            .query_row("SELECT hash FROM heads WHERE name=?", [branch], |r| {
                r.get(0)
            })
            .optional()?;
        if actual.as_deref() != expected {
            return Err("E_CONFLICT: branch head changed".into());
        }
        Ok(())
    }
    pub fn revise(
        &self,
        branch: &str,
        expected: &str,
        objects: &[Value],
        reason: &str,
    ) -> Result<String> {
        self.commit(
            branch,
            expected,
            reason,
            Delta {
                objects,
                ..Default::default()
            },
        )
    }
    pub fn commit(
        &self,
        branch: &str,
        expected: &str,
        reason: &str,
        delta: Delta<'_>,
    ) -> Result<String> {
        let mut db = self.writer()?;
        let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        Self::guard(&tx, branch, Some(expected))?;
        let mut m = self.manifest(expected)?;
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut budget=crate::operative::Budget::new(Self::compatibility_copy_limits(),&cancel);
        Self::apply_delta(&tx,&mut m,delta,&mut budget)?;
        m["parent"] = json!(expected);
        m["reason"] = json!(reason);
        let rev=Self::record(&tx,branch,&m,&mut budget)?;
        tx.commit()?;
        Ok(rev)
    }
    pub fn branch(&self, branch: &str, rev: &str) -> Result<()> {
        let mut db = self.writer()?;
        let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        Self::guard(&tx, branch, None)?;
        self.manifest(rev)?;
        tx.execute("INSERT INTO heads VALUES(?,?)", [branch, rev])?;
        tx.commit()?;
        Ok(())
    }
    /// Restore a known direct child without losing immutable revision history.
    pub fn redo(&self, branch: &str, expected: &str, target: &str) -> Result<()> {
        let mut db = self.writer()?;
        let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        Self::guard(&tx, branch, Some(expected))?;
        let parent = self.manifest(expected)?;
        let child = self.manifest(target)?;
        if child["parent"] != expected || child["id"] != parent["id"]
            || child["profile"] != parent["profile"]
        {
            return Err("E_AUTHORITY: redo target is not a direct child".into());
        }
        tx.execute("UPDATE heads SET hash=? WHERE name=?", [target, branch])?;
        tx.commit()?;
        Ok(())
    }

    pub fn rollback(&self, branch: &str, expected: &str, target: &str) -> Result<()> {
        let mut db = self.writer()?;
        let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
        Self::guard(&tx, branch, Some(expected))?;
        let mut at = expected.to_owned();
        let mut depth = 0;
        while at != target {
            if depth > 100000 {
                return Err("E_LIMIT".into());
            }
            depth += 1;
            at = self.manifest(&at)?["parent"]
                .as_str()
                .ok_or("E_AUTHORITY: not an ancestor")?
                .to_owned();
        }
        tx.execute("UPDATE heads SET hash=? WHERE name=?", [target, branch])?;
        tx.commit()?;
        Ok(())
    }
}

#[cfg(test)]
mod future_compatibility_copy_budget{
    use super::*;
    #[test]fn an_unadmitted_legacy_copy_cannot_publish_a_destination()->Result<()>{
        let directory=tempfile::tempdir()?;let source=directory.path().join("source.asterion");
        let target=directory.path().join("target.asterion");
        let revision=Package::create_blank(&source,"legacycopy","intelligence")?;
        let original=Package::open(&source)?;
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=crate::operative::Budget::new(Package::compatibility_copy_limits(),&cancel);
        assert!(original.duplicate_bounded(&target,&revision,1,&mut b).is_err());
        assert!(!target.exists());assert_eq!(b.output_bytes,0);
        let copied=original.duplicate_bounded(&target,&revision,16<<20,&mut b)?;
        let reopened=Package::open(&target)?;
        assert_eq!(copied,revision);
        assert_eq!(reopened.head("main")?,revision);
        assert_eq!(b.output_bytes,std::fs::metadata(target)?.len());
        Ok(())
    }
}
