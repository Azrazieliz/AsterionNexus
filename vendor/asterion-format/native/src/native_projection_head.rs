//! Opt-in authoritative current-head fence for actual leased E04 -> E09
//! projector calls. This only distinguishes current service from historical
//! replay; it neither grants execution nor claims cache admission/eviction.
use super::*;
use std::io::ErrorKind;

pub(super) const PROJECTOR:&str="creator.contact.project-affine-rows";
pub(super) const CONTRACT:&str="asterion.creator.contact-project-affine-rows/1";

pub(super) fn exclusive_transition(path:&Path)->Result<std::fs::File>{
    let sidecar=crate::native_open::publication_lock_path(path)?;
    if !std::fs::symlink_metadata(&sidecar)?.file_type().is_file(){
        return Err("E_PERMISSION: active projection transition needs the regular native publication lock".into());
    }
    let file=std::fs::OpenOptions::new().read(true).write(true).open(sidecar)?;
    fs2::FileExt::try_lock_exclusive(&file)?;Ok(file)
}

pub(super) fn owner_file_key(path:&Path,namespace:NamespaceId,genesis:Digest,b:&mut Budget<'_>)->Result<String>{
    let name=path.to_str().ok_or("E_PATH: native projection current owner path")?;
    b.charge((name.len()as u64).checked_mul(2).and_then(|n|n.checked_add(512))
        .ok_or("E_LIMIT: exact standalone native projection owner binding")?,0)?;
    operative::digest("native-live-projection-owner-file/v1",
        &json!({"physicalPath":name,"namespace":namespace.to_string(),"genesis":genesis.to_string()}))
}

pub(super) struct ActiveProjectionSource{namespace:NamespaceId,path:PathBuf}
pub(super) struct HeadGuard{
    // Path lock excludes native standalone candidate replacement. Reader
    // retains the physical shared lock and excludes in-place rollback/append.
    _publication:std::fs::File,
    head:Reader,
    owner_file:String,
}
impl HeadGuard{
    pub(super) fn resident_bytes(&self)->Result<u64>{Ok(self.head.resident_bytes()?.checked_add(4096)
        .ok_or("E_LIMIT: live active projection source guard")?)}
    pub(super) fn owner_file(&self)->&str{&self.owner_file}
    pub(super) fn observation(&self)->Value{
        json!({"protocol":"asterion.native-active-projection-head/1",
            "revision":self.head.revision().to_string(),"manifestChunk":self.head.commit().manifest_digest.to_string(),
            "ownerFileKey":self.owner_file,"observedDuringOrdinaryLease":true,"cacheAdmission":false})
    }
}
impl ActiveProjectionSource{
    pub(super) fn for_task(session:&NativeSession,host:&Value)->Result<Option<Arc<Self>>>{
        let Some(gate)=host.get("activeProjectionSource").filter(|v|!v.is_null())else{return Ok(None);};
        if !session.compute||session.output_only||session.publication.is_some()||
            gate.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_PERMISSION: active projection uses a trusted standalone native task host".into());
        }
        let namespace=operative::field(gate,"namespace")?;
        let owner=NamespaceId::from_str(namespace)?;
        let name=operative::field(gate,"file")?;
        let path=Path::new(name);
        if name.len()>4096||!path.is_absolute()||session.dependency_paths.get(namespace).is_none_or(|p|p.as_path()!=path){
            return Err("E_PERMISSION: active projection head must be the exact host-mounted canonical standalone E09 file".into());
        }
        Ok(Some(Arc::new(Self{namespace:owner,path:path.to_owned()})))
    }

    pub(super) fn owns(&self,pin:&PackageSnapshot)->bool{
        let manifest=&pin.reader.manifest().manifest;
        manifest.namespace==self.namespace&&manifest.profile==Some(Profile::Executable(9))
    }

    pub(super) fn try_current(&self,pin:&PackageSnapshot,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Option<HeadGuard>>{
        if !self.owns(pin){return Ok(None);}
        let manifest=&pin.reader.manifest().manifest;
        b.charge((self.path.as_os_str().len()as u64).checked_mul(4).and_then(|n|n.checked_add(1024))
            .ok_or("E_LIMIT: active head path scope")?,0)?;
        if self.path.canonicalize()?.as_path()!=self.path.as_path()||!std::fs::symlink_metadata(&self.path)?.file_type().is_file(){
            return Err("E_PERMISSION: active projection source is not the regular exact canonical mounted file".into());
        }
        let sidecar=crate::native_open::publication_lock_path(&self.path)?;
        match std::fs::symlink_metadata(&sidecar){
            Ok(m)if m.file_type().is_file()=>{},
            Err(e)if e.kind()==ErrorKind::NotFound=>return Ok(None),
            Ok(_)=>return Err("E_PERMISSION: active projection needs the regular native publication lock".into()),
            Err(e)=>return Err(e.into()),
        }
        let publication=std::fs::File::open(&sidecar)?;
        match fs2::FileExt::try_lock_shared(&publication){
            Ok(())=>{},
            Err(e)if e.kind()==ErrorKind::WouldBlock=>return Ok(None),
            Err(e)=>return Err(e.into()),
        }
        let resident=b.limits.memory_bytes/4;
        if resident<1<<20{return Ok(None);}
        let cap=edit::read_limits(resident)?;
        let head=match b.with_memory_cap(resident,|b|crate::native_open::reader_current_locked(&self.path,cap,trust,b)){
            Ok(reader)=>reader,
            Err(e)if e.downcast_ref::<std::io::Error>().is_some_and(|e|e.kind()==ErrorKind::WouldBlock)=>return Ok(None),
            Err(e)=>return Err(e),
        };
        if head.manifest().manifest.namespace!=self.namespace||
            head.manifest().manifest.genesis!=manifest.genesis||
            head.manifest().manifest.profile!=manifest.profile{
            return Err("E_INTEGRITY: active projection file is not the signed pinned owner".into());
        }
        // A valid historical pin still executes via the ordinary lease. It
        // does not acquire current-head status, even on a content match.
        if head.revision()!=pin.reader.revision(){return Ok(None);}
        if head.commit().manifest_digest!=pin.reader.commit().manifest_digest{
            return Err("E_INTEGRITY: active projection revision manifest disagreement".into());
        }
        let owner_file=owner_file_key(&self.path,self.namespace,manifest.genesis,b)?;
        let held=HeadGuard{_publication:publication,head,owner_file};
        if held.resident_bytes()?>resident{return Err("E_RESOURCE_EXHAUSTED: exact active projection head residency".into());}
        Ok(Some(held))
    }
}


#[cfg(test)]
mod tests{
    use super::*;
    use crate::neutral::identity::{Genesis,RevisionManifest};

    #[test]
    fn current_projector_fence_conflicts_with_both_native_writer_fences_and_excludes_history()->Result<()>{
        let dir=tempfile::tempdir()?;
        let path=dir.path().canonicalize()?.join("owner.asterion");
        let sender=ed25519_dalek::SigningKey::from_bytes(&[76;32]);
        let mut raw=[76;16];raw[6]=0x4c;raw[8]=0x8c;
        let namespace=NamespaceId(raw);
        let mut trust=TrustedKeys::default();
        trust.keys.insert(namespace,BTreeSet::from([sender.verifying_key().to_bytes()]));
        let physical=ReadLimits::default();let cancel=AtomicBool::new(false);
        let mut writer=Writer::create(&path,physical)?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"active projection", &sender)?.bytes()?)?;
        let mut manifest=RevisionManifest::new(namespace,genesis,Some(Profile::Executable(9)))?;
        writer.commit(SignedManifest::sign(manifest.clone(),AuthorityScope::publication(namespace,0),&sender)?,
            |m|trust.authorize(m),&cancel)?;
        drop(writer);
        let historical=PackageSnapshot::new(Arc::new(Reader::open(&path,physical,|m|trust.authorize(m))?));
        let old=historical.reader.revision();
        let authority=ActiveProjectionSource{namespace,path:path.clone()};
        let stable_lock=crate::native_open::publication_lock_path(&path)?;
        let sidecar=std::fs::OpenOptions::new().read(true).write(true).create_new(true).open(stable_lock)?;
        // Both independent openings must pay their actual signature and
        // history verification costs. A denied smaller budget must neither
        // admit a head nor leave either writer fence locked.
        let mut insufficient=Budget::new(Limits{work:1_000_000,..Default::default()},&cancel);
        let failure=match authority.try_current(&historical,&trust,&mut insufficient){Err(error)=>error,Ok(_)=>return Err("fixture admitted an underfunded signed head".into())};
        assert!(failure.to_string().starts_with("E_RESOURCE_EXHAUSTED"));
        fs2::FileExt::try_lock_exclusive(&sidecar)?;fs2::FileExt::unlock(&sidecar)?;
        let mut b=Budget::new(Limits{work:64_000_000,..Default::default()},&cancel);
        let hold=authority.try_current(&historical,&trust,&mut b)?.ok_or("current signed fixture head")?;
        assert!(fs2::FileExt::try_lock_exclusive(&sidecar).is_err());
        assert!(Writer::append(&path,physical,old,|m|trust.authorize(m)).is_err());
        assert_eq!(hold.observation()["revision"],old.to_string());
        assert_eq!(hold.observation()["cacheAdmission"],false);
        drop(hold);
        fs2::FileExt::try_lock_exclusive(&sidecar)?;
        fs2::FileExt::unlock(&sidecar)?;
        let mut writer=Writer::append(&path,physical,old,|m|trust.authorize(m))?;
        manifest.parents=vec![old];
        writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(namespace,1),&sender)?,
            |m|trust.authorize(m),&cancel)?;
        drop(writer);
        assert!(authority.try_current(&historical,&trust,&mut b)?.is_none());
        Ok(())
    }
}
