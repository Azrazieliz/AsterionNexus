//! One explicit runtime budget for physical opening, retained history,
//! metadata decoding and all origin/trust cryptography. No fresh budget or
//! after-the-fact success-only debit hides denied/cancelled opening work.
use crate::{neutral::{container::{Reader,Writer,ReadLimits,AuthorityState},identity::{Digest,TrustedKeys}},
    operative::Budget,Result};
use std::{cell::RefCell,path::Path,sync::Arc};

pub(crate) fn reader(path:&Path,limits:ReadLimits,revision:Option<Digest>,trust:Option<&TrustedKeys>,b:&mut Budget<'_>)->Result<Reader>{
    b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
    let budget=RefCell::new(b);let charge=|work,read|budget.borrow_mut().charge(work,read);let crypto=|work|charge(work,0);
    let state=if trust.is_some(){AuthorityState::Authorized}else{AuthorityState::VerifiedOriginOnly};
    Reader::open_metered(path,limits,revision,state,|manifest|match trust{
        Some(trust)=>trust.authorize_metered(manifest,&crypto),None=>manifest.verify_origin_metered(&crypto)},maximum,cancel,&charge)
}
// The stable lock fences replacements; the shared physical lock fences
// in-place appends to the currently opened owner file.
pub(crate) fn publication_lock_path(path:&Path)->Result<std::path::PathBuf>{
    let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let mut name=path.file_name().ok_or("E_PATH: final file name")?.to_os_string();
    name.push(".publication.lock");Ok(parent.join(name))
}
pub(super) fn reader_current_locked(path:&Path,limits:ReadLimits,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
    let budget=RefCell::new(b);let charge=|work,read|budget.borrow_mut().charge(work,read);
    Reader::open_metered_with_physical_lock(path,limits,None,AuthorityState::Authorized,
        |manifest|trust.authorize_metered(manifest,&|work|charge(work,0)),maximum,cancel,&charge,true)
}
/// Only the read-only K07 opening uses this path. The physical extent,
/// digest, authority and revision must all agree, even after later appends.
pub(super) fn reader_catalog_prefix(path:&Path,limits:ReadLimits,revision:Digest,end:u64,expected:Digest,
                                    trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    let reader={
        b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
        let budget=RefCell::new(&mut *b);let charge=|work,read|budget.borrow_mut().charge(work,read);
        Reader::open_locked_prefix(path,limits,revision,end,|manifest|trust.authorize_metered(manifest,&|work|charge(work,0)),
            maximum,cancel,&charge)?
    };
    if reader.manifest().manifest.profile!=Some(crate::neutral::identity::Profile::Knowledge(7))||
        reader.locked_commit_digest(b)?!=expected{
        return Err("E_STALE: exact retained canonical prefix does not match".into());
    }
    Ok(reader)
}
pub(crate) fn reader_preserved(path:&Path,limits:ReadLimits,revision:Digest,expected:Digest,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    let mut reader={
        b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
        let budget=RefCell::new(&mut *b);let charge=|work,read|budget.borrow_mut().charge(work,read);
        Reader::open_metered_with_physical_lock(path,limits,Some(revision),AuthorityState::Authorized,
            |manifest|trust.authorize_metered(manifest,&|work|charge(work,0)),maximum,cancel,&charge,true)?
    };
    reader.verify_preserved_file(expected,b)?;Ok(reader)
}
pub(crate) fn append(path:&Path,limits:ReadLimits,expected:Digest,parent:Option<Digest>,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Writer>{
    b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
    let budget=RefCell::new(b);let charge=|work,read|budget.borrow_mut().charge(work,read);let crypto=|work|charge(work,0);
    Writer::append_metered(path,limits,expected,parent,|manifest|trust.authorize_metered(manifest,&crypto),maximum,cancel,&charge)
}
pub(crate) fn private(source:Arc<Reader>,directory:&Path,limits:ReadLimits,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Writer>{
    b.check()?;let cancel=b.cancellation();let budget=RefCell::new(b);let charge=|work,read|budget.borrow_mut().charge(work,read);
    Writer::private_append_metered(source,directory,limits,|manifest|trust.authorize_metered(manifest,&|work|charge(work,0)),cancel,&charge)
}
pub(crate) fn read_private(writer:Writer,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Reader>{
    b.check()?;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
    let budget=RefCell::new(b);let charge=|work,read|budget.borrow_mut().charge(work,read);
    writer.into_private_reader_metered(|manifest|trust.authorize_metered(manifest,&|work|charge(work,0)),maximum,cancel,&charge)
}
