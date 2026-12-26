//! Compact process-local summary of exact authenticated immutable numerical
//! history envelopes. No model values or authority decisions are retained.
//! Only private read-only files with unchanged physical identity can reuse a
//! summary; every access still checks the current owner's trusted signer.
use super::*;
use std::sync::OnceLock;

#[derive(Clone)]
pub(super) struct Summary{
    pub(super) cohort:Value,pub(super) signer:[u8;32],pub(super) sequence:u64,
    pub(super) generation:Option<String>,pub(super) general:Arc<BTreeSet<String>>,
}
#[derive(Clone,Copy,PartialEq,Eq)]
pub(super) struct Stamp([u64;8]);
#[cfg(unix)]
pub(super) fn stamp(path:&Path)->Result<Option<Stamp>>{
    use std::os::unix::fs::MetadataExt;
    let m=std::fs::symlink_metadata(path)?;
    if !m.file_type().is_file(){return Err("E_PERMISSION: signed historical envelope must be a regular file".into());}
    if m.nlink()!=1||m.mode()&0o222!=0{return Ok(None);}
    Ok(Some(Stamp([m.dev(),m.ino(),m.size(),m.mode()as u64,m.mtime()as u64,m.mtime_nsec()as u64,m.ctime()as u64,m.ctime_nsec()as u64])))
}
#[cfg(not(unix))]
pub(super) fn stamp(_: &Path)->Result<Option<Stamp>>{Ok(None)}
struct Entry{stamp:Stamp,summary:Summary,bytes:u64,touched:u64}
#[derive(Default)]
struct Memo{entries:BTreeMap<PathBuf,Entry>,used:u64,clock:u64}
static MEMO:OnceLock<Mutex<Memo>>=OnceLock::new();
impl Memo{
    fn trim(&mut self,maximum:u64){
        while self.used>maximum{
            let Some(path)=self.entries.iter().min_by_key(|(_,entry)|entry.touched).map(|(path,_)|path.clone())else{self.used=0;break;};
            if let Some(old)=self.entries.remove(&path){self.used=self.used.saturating_sub(old.bytes);}
        }
    }
}
pub(super) fn get(path:&Path,stamp:Option<Stamp>,cohort:&Value,owner:&str,trust:&TrustedKeys,maximum:u64)->Result<Option<Summary>>{
    let Some(stamp)=stamp else{return Ok(None)};
    let Ok(mut memo)=MEMO.get_or_init(||Mutex::new(Memo::default())).lock()else{return Ok(None)};
    memo.trim(maximum);memo.clock=memo.clock.saturating_add(1);let tick=memo.clock;
    let Some(entry)=memo.entries.get_mut(path)else{return Ok(None)};
    if entry.stamp!=stamp{return Ok(None);}
    if entry.summary.cohort!=*cohort{return Err("E_INTEGRITY: cached history belongs to another authenticated acquisition".into());}
    let namespace=NamespaceId::from_str(owner)?;let signer=&entry.summary.signer;
    if trust.revoked.contains(signer)||!trust.keys.get(&namespace).is_some_and(|v|v.contains(signer)){
        return Err("E_AUTHORITY: retained history's authenticated signer is no longer trusted".into());
    }
    entry.touched=tick;Ok(Some(entry.summary.clone()))
}
pub(super) fn put(path:&Path,stamp:Option<Stamp>,summary:Summary,maximum:u64,b:&mut Budget<'_>)->Result<()>{
    let Some(before)=stamp else{return Ok(())};
    if self::stamp(path)?!=Some(before){return Err("E_INTEGRITY: historical envelope changed during verification".into());}
    let bytes=(summary.general.len()as u64).checked_mul(192).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: compact history metadata")?;
    if bytes>maximum{return Ok(())}
    b.charge(bytes.div_ceil(32)+1,0)?;
    let Ok(mut memo)=MEMO.get_or_init(||Mutex::new(Memo::default())).lock()else{return Ok(())};
    if let Some(old)=memo.entries.remove(path){memo.used=memo.used.saturating_sub(old.bytes);}
    memo.trim(maximum.saturating_sub(bytes));memo.clock=memo.clock.saturating_add(1);let touched=memo.clock;
    memo.used=memo.used.checked_add(bytes).ok_or("E_LIMIT: history summary residency")?;
    memo.entries.insert(path.to_owned(),Entry{stamp:before,summary,bytes,touched});
    Ok(())
}
