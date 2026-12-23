//! File-extent admission for the existing SQLite task journal. This is a
//! connection-local shim over the bundled SQLite OS VFS, not another database
//! or a process-global replacement. Every extending database, WAL, rollback,
//! temporary and shared-memory write must fit one cross-process store grant.
//!
//! The bound is the sum of managed regular-file byte extents. Filesystem inode,
//! allocation-unit, snapshot and journal overhead is outside that byte measure;
//! callers must reserve such host overhead separately. In-place rollback and
//! shrinking remain possible after exhaustion. Unchecked SQLite size hints and
//! mmap writes are disabled. OS crash recovery remains SQLite's responsibility.
use super::{contended,Budget,Result};
use fs2::FileExt;
use rusqlite::{ffi,Connection,OpenFlags};
use sha2::{Digest,Sha256};
use std::{ffi::{CStr,CString,c_char,c_int,c_void},fs::{File,OpenOptions},io::{Read,Write,Seek,SeekFrom},path::{Path,PathBuf},ptr,
    sync::{Arc,atomic::{AtomicU64,Ordering}}};

const POLICY:&str="storage.quota";
const POLICY_LOCK:&str="storage.registration.lock";
const GROWTH_LOCK:&str="storage.growth.lock";
const TEMP_PREFIX:&str="asterion-task-tmp-";
const POLICY_MAGIC:&[u8;8]=b"ASTQTA01";
static NEXT:AtomicU64=AtomicU64::new(1);

fn sequence()->Result<u64>{NEXT.fetch_update(Ordering::AcqRel,Ordering::Acquire,|n|n.checked_add(1)).map_err(|_|"E_RESOURCE_EXHAUSTED: task VFS identity space".into())}
fn io_code(error:&std::io::Error)->c_int{if contended(error){ffi::SQLITE_BUSY}else{ffi::SQLITE_IOERR}}
fn guard(action:impl FnOnce()->c_int)->c_int{std::panic::catch_unwind(std::panic::AssertUnwindSafe(action)).unwrap_or(ffi::SQLITE_IOERR)}
fn regular_size(path:&Path)->std::io::Result<u64>{match std::fs::symlink_metadata(path){
    Ok(metadata)if metadata.file_type().is_file()=>Ok(metadata.len()),
    Ok(_)=>Err(std::io::Error::other("task store requires regular, non-symlink files")),
    Err(error)if error.kind()==std::io::ErrorKind::NotFound=>Ok(0),Err(error)=>Err(error),
}}
fn usage(root:&Path)->std::io::Result<(u64,u64)>{let mut total=0u64;let mut main=0u64;let mut entries=0usize;
    for item in std::fs::read_dir(root)?{let item=item?;entries+=1;if entries>4096{return Err(std::io::Error::other("task store file inventory limit"));}
        let kind=item.file_type()?;if kind.is_dir()&&item.file_name()=="leases"{continue;}
        if !kind.is_file(){return Err(std::io::Error::other("unexpected non-regular task store entry"));}
        let size=item.metadata()?.len();total=total.checked_add(size).ok_or_else(||std::io::Error::other("task store extent overflow"))?;
        if item.file_name()=="tasks.sqlite3"{main=size;}
    }Ok((total,main))
}
fn policy_bytes(maximum:u64)->[u8;48]{let mut bytes=[0u8;48];bytes[..8].copy_from_slice(POLICY_MAGIC);bytes[8..16].copy_from_slice(&maximum.to_le_bytes());
    let checksum=Sha256::digest(&bytes[..16]);bytes[16..].copy_from_slice(&checksum);bytes}
fn read_policy(root:&Path)->Result<u64>{let path=root.join(POLICY);if regular_size(&path)?!=48{return Err("E_INTEGRITY: task-store quota extent".into());}
    let mut bytes=[0u8;48];File::open(path)?.read_exact(&mut bytes)?;if &bytes[..8]!=POLICY_MAGIC||Sha256::digest(&bytes[..16]).as_slice()!=&bytes[16..]{return Err("E_INTEGRITY: task-store quota checksum".into());}
    let maximum=u64::from_le_bytes(bytes[8..16].try_into()?);if maximum<1<<20||maximum>i64::MAX as u64{return Err("E_RESOURCE: task-store physical grant".into());}Ok(maximum)
}
/// SQLite filenames carry metadata beyond a NUL-terminated path. A shim must
/// use sqlite3_create_filename for its own temporary name, and retain the
/// allocation until the underlying xClose; hand-built sentinel buffers are
/// not valid input to sqlite3_filename_* helpers used by an OS VFS.
struct OwnedFilename(*const c_char);
impl OwnedFilename{
    fn new(path:&Path)->Result<Self>{let database=CString::new(path.to_str().ok_or("E_PATH: UTF-8 SQLite task-store path")?)?;let empty=CString::new("")?;
        let name=unsafe{ffi::sqlite3_create_filename(database.as_ptr(),empty.as_ptr(),empty.as_ptr(),0,ptr::null_mut())};
        if name.is_null(){return Err("E_RESOURCE_EXHAUSTED: SQLite temporary filename".into());}Ok(Self(name))}
}
impl Drop for OwnedFilename{fn drop(&mut self){unsafe{ffi::sqlite3_free_filename(self.0);}}}

struct Quota{root:PathBuf,maximum:u64,main_limit:u64}
impl Quota{
    fn lock(&self)->std::io::Result<File>{let path=self.root.join(GROWTH_LOCK);regular_size(&path)?;
        let file=OpenOptions::new().read(true).write(true).open(path)?;FileExt::try_lock_exclusive(&file)?;Ok(file)}
    fn filename(&self,name:*const c_char)->Result<PathBuf>{if name.is_null(){return Err("E_PATH: missing named task file".into());}
        let text=unsafe{CStr::from_ptr(name)}.to_str()?;let path=PathBuf::from(text);
        if path.parent()!=Some(self.root.as_path()){return Err("E_SCOPE: task SQLite file outside its store".into());}
        let leaf=path.file_name().and_then(|v|v.to_str()).ok_or("E_PATH: task SQLite filename")?;
        if !matches!(leaf,"tasks.sqlite3"|"tasks.sqlite3-wal"|"tasks.sqlite3-journal"|"tasks.sqlite3-shm")&&!leaf.starts_with(TEMP_PREFIX){return Err("E_SCOPE: unsupported task SQLite filename".into());}
        regular_size(&path)?;Ok(path)
    }
    fn admitted(&self,path:&Path,next:u64)->std::io::Result<bool>{let old=regular_size(path)?;
        if next<=old{return Ok(true);}let(total,main)=usage(&self.root)?;
        let is_main=path==self.root.join("tasks.sqlite3");if is_main&&next>self.main_limit{return Ok(false);}
        // A WAL cannot spend the disk space needed to checkpoint its admitted
        // main database. The reserve falls as that actual database grows.
        let reserve=self.main_limit.saturating_sub(if is_main{next}else{main});
        Ok(total.checked_sub(old).and_then(|n|n.checked_add(next)).and_then(|n|n.checked_add(reserve)).is_some_and(|n|n<=self.maximum))
    }
    fn grow(&self,path:&Path,next:u64,action:impl FnOnce()->c_int)->c_int{
        let _lock=match self.lock(){Ok(lock)=>lock,Err(error)=>return io_code(&error)};
        match self.admitted(path,next){Ok(true)=>action(),Ok(false)=>ffi::SQLITE_FULL,Err(error)=>io_code(&error)}
    }
}
struct VfsState{base:*mut ffi::sqlite3_vfs,quota:Arc<Quota>}
/// Field order is intentional: Connection is held by Journal before this
/// registration, so every sqlite3_file is closed before VFS unregistration.
pub(super) struct Registration{vfs:Box<ffi::sqlite3_vfs>,state:Box<VfsState>,name:Vec<u8>,_lease:File}
impl Registration{
    pub fn new(root:&Path,requested:Option<u64>,writable:bool)->Result<Self>{let root=std::fs::canonicalize(root)?;
        let growth_path=root.join(GROWTH_LOCK);let registration_path=root.join(POLICY_LOCK);
        for path in [&growth_path,&registration_path]{regular_size(path)?;}
        let growth=OpenOptions::new().read(true).write(true).create(writable).truncate(false).open(growth_path)?;FileExt::try_lock_exclusive(&growth)?;
        let lease=OpenOptions::new().read(true).write(true).create(writable).truncate(false).open(registration_path)?;
        let current=if root.join(POLICY).exists(){Some(read_policy(&root)?)}else{None};
        let maximum=requested.or(current).ok_or("E_UNAVAILABLE: persisted task-store resource grant")?;
        if maximum<1<<20||maximum>i64::MAX as u64{return Err("E_RESOURCE: task-store requires at least one MiB and a representable byte grant".into());}
        if current!=Some(maximum){if !writable{return Err("E_RESOURCE: read-only task-store grant differs from its durable grant".into());}
            // Resizing is possible with a new explicit host policy only when
            // every old connection has released its registered grant.
            FileExt::try_lock_exclusive(&lease)?;let(total,_)=usage(&root)?;
            if total.checked_add(48).is_none_or(|n|n>maximum){return Err("E_RESOURCE_EXHAUSTED: existing task-store bytes exceed the new grant".into());}
            let temporary=root.join(format!("{TEMP_PREFIX}quota-{}-{}",std::process::id(),sequence()?));
            let mut file=OpenOptions::new().write(true).create_new(true).open(&temporary)?;
            let saved=(||->Result<()>{file.write_all(&policy_bytes(maximum))?;file.sync_all()?;crate::operative::durable::replace(&temporary,&root.join(POLICY))?;Ok(())})();
            if saved.is_err(){let _=std::fs::remove_file(&temporary);}saved?;FileExt::unlock(&lease)?;
        }
        FileExt::try_lock_shared(&lease)?;if read_policy(&root)?!=maximum{return Err("E_CONFLICT: task-store grant changed during registration".into());}
        let quota=Arc::new(Quota{root,maximum,main_limit:maximum/3});let(total,main)=usage(&quota.root)?;
        if total>maximum||main>quota.main_limit{return Err("E_RESOURCE_EXHAUSTED: existing task-store files exceed the admitted recovery reserve".into());}
        unsafe{
            let initialized=ffi::sqlite3_initialize();if initialized!=ffi::SQLITE_OK{return Err(format!("E_CAPABILITY: SQLite initialization {initialized}").into());}
            let base=ffi::sqlite3_vfs_find(ptr::null());if base.is_null()||(*base).iVersion<2||(*base).szOsFile<=0{return Err("E_CAPABILITY: bounded task store needs the SQLite OS VFS with shared memory".into());}
            let name=format!("asterion-task-quota-{}-{}",std::process::id(),sequence()?);let mut name=name.into_bytes();name.push(0);
            let mut state=Box::new(VfsState{base,quota});let mut vfs=Box::new(ffi::sqlite3_vfs{
                iVersion:2,szOsFile:c_int::try_from(std::mem::size_of::<FileHeader>())?,mxPathname:(*base).mxPathname,pNext:ptr::null_mut(),zName:name.as_ptr().cast(),pAppData:(&mut *state as *mut VfsState).cast(),
                xOpen:Some(vfs_open),xDelete:Some(vfs_delete),xAccess:Some(vfs_access),xFullPathname:Some(vfs_full_path),
                xDlOpen:None,xDlError:None,xDlSym:None,xDlClose:None,xRandomness:Some(vfs_random),xSleep:Some(vfs_sleep),xCurrentTime:Some(vfs_time),xGetLastError:Some(vfs_error),
                xCurrentTimeInt64:Some(vfs_time64),xSetSystemCall:None,xGetSystemCall:None,xNextSystemCall:None});
            let result=ffi::sqlite3_vfs_register(&mut *vfs,0);if result!=ffi::SQLITE_OK{return Err(format!("E_CAPABILITY: bounded task VFS registration {result}").into());}
            drop(growth);Ok(Self{vfs,state,name,_lease:lease})
        }
    }
    pub fn connect(&self,flags:OpenFlags)->Result<Connection>{let name=CStr::from_bytes_with_nul(&self.name)?.to_str()?;
        Ok(Connection::open_with_flags_and_vfs(self.state.quota.root.join("tasks.sqlite3"),flags,name)?)}
    pub fn main_limit(&self)->u64{self.state.quota.main_limit}
    pub fn root(&self)->&Path{&self.state.quota.root}
    /// Host-created candidate bytes share the journal's exact physical quota
    /// and temporary-file recovery namespace. No path reaches owned code.
    pub(super) fn stage_output(&self)->Result<StageFile>{
        let quota=self.state.quota.clone();let _growth=quota.lock()?;
        let path=quota.root.join(format!("{TEMP_PREFIX}output-{}-{}",std::process::id(),sequence()?));
        if !quota.admitted(&path,0)?{return Err("E_RESOURCE_EXHAUSTED: task output staging store".into());}
        let file=OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
        if let Err(error)=FileExt::try_lock_exclusive(&file){let _=std::fs::remove_file(&path);return Err(error.into());}
        Ok(StageFile{file,path,quota,_registration:self._lease.try_clone()?})
    }
    pub fn describe(&self)->Result<serde_json::Value>{let _lock=self.state.quota.lock()?;let(extent,main)=usage(self.root())?;
        Ok(serde_json::json!({"managedFileBytes":extent,"maximumManagedFileBytes":self.state.quota.maximum,"mainFileBytes":main,
            "maximumMainFileBytes":self.main_limit(),"checkpointReserveBytes":self.main_limit().saturating_sub(main),"measure":"sum of regular-file byte extents; host filesystem overhead is separate"}))}
    pub fn recover_temporary(&self,b:&mut Budget<'_>)->Result<u64>{let _lock=self.state.quota.lock()?;let mut removed=0u64;
        for item in std::fs::read_dir(self.root())?{b.charge(1,0)?;let item=item?;let leaf=item.file_name();let Some(leaf)=leaf.to_str()else{continue};
            if !leaf.starts_with(TEMP_PREFIX)||!item.file_type()?.is_file(){continue;}
            let file=OpenOptions::new().read(true).write(true).open(item.path())?;match FileExt::try_lock_exclusive(&file){Ok(())=>{},Err(error)if contended(&error)=>continue,Err(error)=>return Err(error.into())}
            // Only our deterministic private temporary namespace is eligible.
            // A live temporary file holds this lock until its wrapped xClose.
            std::fs::remove_file(item.path())?;removed=removed.checked_add(1).ok_or("E_LIMIT: recovered temporary count")?;
        }if removed!=0{crate::operative::durable::sync_directory(self.root())?;}Ok(removed)
    }
}
impl Drop for Registration{fn drop(&mut self){unsafe{ffi::sqlite3_vfs_unregister(&mut *self.vfs);}}}

/// A private, leased file whose extending writes use the same cross-process
/// quota lock as SQLite. Closing it deletes uncheckpointed bytes. After a
/// crash the existing recover_temporary path proves its lease absent first.
pub(super) struct StageFile{file:File,path:PathBuf,quota:Arc<Quota>,_registration:File}
impl StageFile{
    pub(super) fn len(&self)->Result<u64>{Ok(self.file.metadata()?.len())}
    pub(super) fn write_at(&mut self,start:u64,bytes:&[u8])->Result<()>{
        let next=start.checked_add(bytes.len()as u64).ok_or("E_LIMIT: streamed candidate extent")?;
        let _growth=self.quota.lock()?;
        if !self.quota.admitted(&self.path,next)?{return Err("E_RESOURCE_EXHAUSTED: actual task spool and database recovery reserve".into());}
        self.file.seek(SeekFrom::Start(start))?;self.file.write_all(bytes)?;Ok(())
    }
    pub(super) fn read_at(&mut self,start:u64,bytes:&mut[u8])->Result<()>{
        if start.checked_add(bytes.len()as u64).is_none_or(|end|end>self.file.metadata().map(|m|m.len()).unwrap_or(0)){
            return Err("E_RANGE: actual staged output slice".into());}
        self.file.seek(SeekFrom::Start(start))?;self.file.read_exact(bytes)?;Ok(())
    }
    pub(super) fn sync(&self)->Result<()>{self.file.sync_all()?;Ok(())}
    pub(super) fn resident_bytes(&self)->u64{4096+self.path.as_os_str().as_encoded_bytes().len()as u64}
}
impl Drop for StageFile{fn drop(&mut self){let _=std::fs::remove_file(&self.path);}}

#[repr(C)]
struct FileHeader{base:ffi::sqlite3_file,context:*mut FileContext}
struct FileContext{real:*mut ffi::sqlite3_file,quota:Arc<Quota>,path:PathBuf,_name:Option<OwnedFilename>,temporary:Option<File>,methods:Box<ffi::sqlite3_io_methods>}
unsafe fn state<'a>(vfs:*mut ffi::sqlite3_vfs)->&'a VfsState{unsafe{&*((*vfs).pAppData.cast::<VfsState>())}}
unsafe fn context<'a>(file:*mut ffi::sqlite3_file)->&'a FileContext{unsafe{&*((*file.cast::<FileHeader>()).context)}}
unsafe fn methods<'a>(file:*mut ffi::sqlite3_file)->&'a ffi::sqlite3_io_methods{unsafe{&*((*context(file).real).pMethods)}}

unsafe extern "C" fn vfs_open(vfs:*mut ffi::sqlite3_vfs,name:*const c_char,file:*mut ffi::sqlite3_file,flags:c_int,out:*mut c_int)->c_int{guard(||unsafe{
    if file.is_null(){return ffi::SQLITE_IOERR;}(*file).pMethods=ptr::null();let state=state(vfs);let quota=Arc::clone(&state.quota);
    let _lock=match quota.lock(){Ok(lock)=>lock,Err(error)=>return io_code(&error)};
    let temporary=name.is_null()||flags&ffi::SQLITE_OPEN_DELETEONCLOSE!=0;
    let path=if temporary{let next=match sequence(){Ok(next)=>next,Err(_)=>return ffi::SQLITE_FULL};quota.root.join(format!("{TEMP_PREFIX}{}-{next}",std::process::id()))}
        else{match quota.filename(name){Ok(path)=>path,Err(_)=>return ffi::SQLITE_CANTOPEN}};
    let filename=if temporary{match OwnedFilename::new(&path){Ok(name)=>Some(name),Err(_)=>return ffi::SQLITE_NOMEM}}else{None};
    let lease=if temporary{match OpenOptions::new().read(true).write(true).create_new(true).open(&path){Ok(file)=>{if let Err(error)=FileExt::try_lock_exclusive(&file){let _=std::fs::remove_file(&path);return io_code(&error);}Some(file)},Err(error)=>return io_code(&error)}}else{None};
    let real=ffi::sqlite3_malloc64((*state.base).szOsFile as u64).cast::<ffi::sqlite3_file>();if real.is_null(){if temporary{let _=std::fs::remove_file(&path);}return ffi::SQLITE_NOMEM;}
    ptr::write_bytes(real.cast::<u8>(),0,(*state.base).szOsFile as usize);
    let Some(open)=(*state.base).xOpen else{ffi::sqlite3_free(real.cast());return ffi::SQLITE_CANTOPEN};
    let open_flags=if temporary{(flags|ffi::SQLITE_OPEN_CREATE)&!ffi::SQLITE_OPEN_DELETEONCLOSE&!ffi::SQLITE_OPEN_EXCLUSIVE}else{flags};
    // SQLite owns the original non-temporary filename until xClose. Preserve
    // its database/journal/WAL metadata instead of manufacturing a copy.
    let underlying_name=filename.as_ref().map_or(name,|name|name.0);
    let result=open(state.base,underlying_name,real,open_flags,out);
    if result!=ffi::SQLITE_OK||(*real).pMethods.is_null(){if !(*real).pMethods.is_null(){if let Some(close)=(*(*real).pMethods).xClose{close(real);}}ffi::sqlite3_free(real.cast());if temporary{let _=std::fs::remove_file(&path);}return if result==ffi::SQLITE_OK{ffi::SQLITE_IOERR}else{result};}
    let mut io=Box::new(*(*real).pMethods);io.iVersion=2;io.xClose=Some(io_close);io.xRead=Some(io_read);io.xWrite=Some(io_write);io.xTruncate=Some(io_truncate);
    io.xSync=Some(io_sync);io.xFileSize=Some(io_size);io.xLock=Some(io_lock);io.xUnlock=Some(io_unlock);io.xCheckReservedLock=Some(io_reserved);
    io.xFileControl=Some(io_control);io.xSectorSize=Some(io_sector);io.xDeviceCharacteristics=Some(io_characteristics);
    io.xShmMap=Some(io_shm_map);io.xShmLock=Some(io_shm_lock);io.xShmBarrier=Some(io_shm_barrier);io.xShmUnmap=Some(io_shm_unmap);io.xFetch=None;io.xUnfetch=None;
    let mut context=Box::new(FileContext{real,quota,path,_name:filename,temporary:lease,methods:io});let header=file.cast::<FileHeader>();
    (*header).base.pMethods=&*context.methods;(*header).context=(&mut *context)as *mut FileContext;let _=Box::into_raw(context);
    if temporary&&!out.is_null(){*out|=flags&ffi::SQLITE_OPEN_DELETEONCLOSE;}ffi::SQLITE_OK
})}
unsafe extern "C" fn vfs_delete(vfs:*mut ffi::sqlite3_vfs,name:*const c_char,sync:c_int)->c_int{guard(||unsafe{let state=state(vfs);
    if state.quota.filename(name).is_err(){return ffi::SQLITE_IOERR_DELETE;}let _lock=match state.quota.lock(){Ok(lock)=>lock,Err(error)=>return io_code(&error)};
    (*state.base).xDelete.map_or(ffi::SQLITE_IOERR_DELETE,|call|call(state.base,name,sync))})}
unsafe extern "C" fn vfs_access(vfs:*mut ffi::sqlite3_vfs,name:*const c_char,flags:c_int,out:*mut c_int)->c_int{guard(||unsafe{let state=state(vfs);
    if state.quota.filename(name).is_err(){if !out.is_null(){*out=0;}return ffi::SQLITE_OK;}(*state.base).xAccess.map_or(ffi::SQLITE_IOERR,|call|call(state.base,name,flags,out))})}
unsafe extern "C" fn vfs_full_path(vfs:*mut ffi::sqlite3_vfs,name:*const c_char,size:c_int,out:*mut c_char)->c_int{guard(||unsafe{let state=state(vfs);
    let result=(*state.base).xFullPathname.map_or(ffi::SQLITE_CANTOPEN,|call|call(state.base,name,size,out));if result==ffi::SQLITE_OK&&state.quota.filename(out).is_err(){ffi::SQLITE_CANTOPEN}else{result}})}
unsafe extern "C" fn vfs_random(vfs:*mut ffi::sqlite3_vfs,size:c_int,out:*mut c_char)->c_int{unsafe{let state=state(vfs);(*state.base).xRandomness.map_or(0,|call|call(state.base,size,out))}}
unsafe extern "C" fn vfs_sleep(vfs:*mut ffi::sqlite3_vfs,micros:c_int)->c_int{unsafe{let state=state(vfs);(*state.base).xSleep.map_or(0,|call|call(state.base,micros))}}
unsafe extern "C" fn vfs_time(vfs:*mut ffi::sqlite3_vfs,out:*mut f64)->c_int{unsafe{let state=state(vfs);(*state.base).xCurrentTime.map_or(ffi::SQLITE_IOERR,|call|call(state.base,out))}}
unsafe extern "C" fn vfs_time64(vfs:*mut ffi::sqlite3_vfs,out:*mut ffi::sqlite3_int64)->c_int{unsafe{let state=state(vfs);(*state.base).xCurrentTimeInt64.map_or(ffi::SQLITE_IOERR,|call|call(state.base,out))}}
unsafe extern "C" fn vfs_error(vfs:*mut ffi::sqlite3_vfs,size:c_int,out:*mut c_char)->c_int{unsafe{let state=state(vfs);(*state.base).xGetLastError.map_or(0,|call|call(state.base,size,out))}}

unsafe extern "C" fn io_close(file:*mut ffi::sqlite3_file)->c_int{guard(||unsafe{let header=&mut *file.cast::<FileHeader>();
    if header.context.is_null(){return ffi::SQLITE_OK;}let context=Box::from_raw(header.context);header.context=ptr::null_mut();header.base.pMethods=ptr::null();
    let result=(*(*context.real).pMethods).xClose.map_or(ffi::SQLITE_IOERR,|call|call(context.real));ffi::sqlite3_free(context.real.cast());
    if context.temporary.is_some(){let _=std::fs::remove_file(&context.path);}result
})}
unsafe extern "C" fn io_read(file:*mut ffi::sqlite3_file,out:*mut c_void,count:c_int,offset:ffi::sqlite3_int64)->c_int{unsafe{methods(file).xRead.map_or(ffi::SQLITE_IOERR_READ,|call|call(context(file).real,out,count,offset))}}
unsafe extern "C" fn io_write(file:*mut ffi::sqlite3_file,data:*const c_void,count:c_int,offset:ffi::sqlite3_int64)->c_int{guard(||unsafe{
    if count<0||offset<0{return ffi::SQLITE_IOERR_WRITE;}let Some(next)=(offset as u64).checked_add(count as u64).filter(|n|*n<=i64::MAX as u64)else{return ffi::SQLITE_FULL};
    let context=context(file);let Some(call)=methods(file).xWrite else{return ffi::SQLITE_IOERR_WRITE};context.quota.grow(&context.path,next,||call(context.real,data,count,offset))
})}
unsafe extern "C" fn io_truncate(file:*mut ffi::sqlite3_file,size:ffi::sqlite3_int64)->c_int{guard(||unsafe{if size<0{return ffi::SQLITE_IOERR_TRUNCATE;}
    let context=context(file);let Some(call)=methods(file).xTruncate else{return ffi::SQLITE_IOERR_TRUNCATE};context.quota.grow(&context.path,size as u64,||call(context.real,size))})}
unsafe extern "C" fn io_sync(file:*mut ffi::sqlite3_file,flags:c_int)->c_int{unsafe{methods(file).xSync.map_or(ffi::SQLITE_IOERR_FSYNC,|call|call(context(file).real,flags))}}
unsafe extern "C" fn io_size(file:*mut ffi::sqlite3_file,out:*mut ffi::sqlite3_int64)->c_int{unsafe{methods(file).xFileSize.map_or(ffi::SQLITE_IOERR_FSTAT,|call|call(context(file).real,out))}}
unsafe extern "C" fn io_lock(file:*mut ffi::sqlite3_file,flags:c_int)->c_int{unsafe{methods(file).xLock.map_or(ffi::SQLITE_IOERR_LOCK,|call|call(context(file).real,flags))}}
unsafe extern "C" fn io_unlock(file:*mut ffi::sqlite3_file,flags:c_int)->c_int{unsafe{methods(file).xUnlock.map_or(ffi::SQLITE_IOERR_UNLOCK,|call|call(context(file).real,flags))}}
unsafe extern "C" fn io_reserved(file:*mut ffi::sqlite3_file,out:*mut c_int)->c_int{unsafe{methods(file).xCheckReservedLock.map_or(ffi::SQLITE_IOERR_CHECKRESERVEDLOCK,|call|call(context(file).real,out))}}
unsafe extern "C" fn io_control(file:*mut ffi::sqlite3_file,operation:c_int,arg:*mut c_void)->c_int{unsafe{
    match operation{
        ffi::SQLITE_FCNTL_SIZE_HINT|ffi::SQLITE_FCNTL_CHUNK_SIZE=>ffi::SQLITE_OK,
        ffi::SQLITE_FCNTL_MMAP_SIZE=>{if !arg.is_null(){*arg.cast::<ffi::sqlite3_int64>()=0;}ffi::SQLITE_OK},
        ffi::SQLITE_FCNTL_FILE_POINTER=>{if !arg.is_null(){*arg.cast::<*mut ffi::sqlite3_file>()=file;}ffi::SQLITE_OK},
        ffi::SQLITE_FCNTL_VFS_POINTER|ffi::SQLITE_FCNTL_JOURNAL_POINTER|ffi::SQLITE_FCNTL_TEMPFILENAME=>ffi::SQLITE_NOTFOUND,
        _=>methods(file).xFileControl.map_or(ffi::SQLITE_NOTFOUND,|call|call(context(file).real,operation,arg)),
    }
}}
unsafe extern "C" fn io_sector(file:*mut ffi::sqlite3_file)->c_int{unsafe{methods(file).xSectorSize.map_or(4096,|call|call(context(file).real))}}
unsafe extern "C" fn io_characteristics(_file:*mut ffi::sqlite3_file)->c_int{0}
unsafe extern "C" fn io_shm_map(file:*mut ffi::sqlite3_file,page:c_int,size:c_int,extend:c_int,out:*mut *mut c_void)->c_int{guard(||unsafe{
    if page<0||size<=0{return ffi::SQLITE_IOERR_SHMMAP;}let context=context(file);let Some(call)=methods(file).xShmMap else{return ffi::SQLITE_IOERR_SHMMAP};
    if extend==0{return call(context.real,page,size,extend,out);}let Some(next)=(page as u64+1).checked_mul(size as u64).filter(|n|*n<=i64::MAX as u64)else{return ffi::SQLITE_FULL};
    if context.path!=context.quota.root.join("tasks.sqlite3"){return ffi::SQLITE_IOERR_SHMMAP;}
    context.quota.grow(&context.quota.root.join("tasks.sqlite3-shm"),next,||call(context.real,page,size,extend,out))
})}
unsafe extern "C" fn io_shm_lock(file:*mut ffi::sqlite3_file,offset:c_int,count:c_int,flags:c_int)->c_int{unsafe{methods(file).xShmLock.map_or(ffi::SQLITE_IOERR_SHMLOCK,|call|call(context(file).real,offset,count,flags))}}
unsafe extern "C" fn io_shm_barrier(file:*mut ffi::sqlite3_file){unsafe{if let Some(call)=methods(file).xShmBarrier{call(context(file).real);}}}
unsafe extern "C" fn io_shm_unmap(file:*mut ffi::sqlite3_file,delete:c_int)->c_int{unsafe{methods(file).xShmUnmap.map_or(ffi::SQLITE_OK,|call|call(context(file).real,delete))}}
