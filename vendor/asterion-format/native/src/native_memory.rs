//! Aggregate retained native-session state and bounded source opening.
//! Arc-owned source/authority allocations are counted once across child views;
//! decoded cache owners conservatively include their actual retained buffers.
use super::*;

/// A live host-owned buffer has a separate lifetime from retained file state.
/// The guard owns its counter reference, so it remains valid while the host
/// mutably dispatches the session and releases on every return/error path.
pub(crate) struct Reservation{counter:Arc<std::sync::atomic::AtomicU64>,bytes:u64}
impl Reservation{
    pub(crate) fn shrink(&mut self,bytes:u64)->Result<()>{
        if bytes>self.bytes{return Err("E_RESOURCE_EXHAUSTED: live request exceeded its admitted peak".into());}
        self.counter.fetch_sub(self.bytes-bytes,Ordering::AcqRel);self.bytes=bytes;Ok(())
    }
}
impl Drop for Reservation{fn drop(&mut self){self.counter.fetch_sub(self.bytes,Ordering::AcqRel);}}

struct Tally{used:u64,maximum:u64,seen:BTreeSet<(u8,usize)>}
impl Tally{
    fn add(&mut self,bytes:u64)->Result<()>{self.used=self.used.checked_add(bytes).filter(|bytes|*bytes<=self.maximum)
        .ok_or("E_RESOURCE_EXHAUSTED: aggregate retained native session memory")?;Ok(())}
    fn tree(&mut self,length:usize,entry:u64)->Result<()>{if length!=0{self.add(1024)?;self.add((length as u64).checked_mul(entry).ok_or("E_LIMIT: native retained tree")?)?;}Ok(())}
    fn unique<T>(&mut self,kind:u8,value:&Arc<T>)->Result<bool>{let key=(kind,Arc::as_ptr(value)as usize);
        if self.seen.contains(&key){return Ok(false);}self.add(128)?;self.seen.insert(key);Ok(true)}
    fn value(&mut self,value:&Value)->Result<()>{let bytes=crate::native_program::value_bytes(value,self.maximum.saturating_sub(self.used),0)?;self.add(bytes)}
    fn values(&mut self,values:&BTreeMap<String,Value>)->Result<()>{self.tree(values.len(),128)?;for(key,value)in values{self.add(key.capacity()as u64)?;self.value(value)?;}Ok(())}
    fn reader(&mut self,reader:&Arc<Reader>)->Result<()>{if self.unique(0,reader)?{self.add(reader.resident_bytes()?)?;
        if let Some(prefix)=reader.shared_prefix()?{self.reader(&prefix)?;}
    }Ok(())}
    fn session(&mut self,session:&NativeSession,depth:u32)->Result<()>{
        if depth>64{return Err("E_LIMIT: retained native view depth".into());}
        self.add(std::mem::size_of::<NativeSession>()as u64)?;self.reader(&session.source.reader)?;
        self.add(session.source.namespace.capacity()as u64)?;self.add(session.source.revision.capacity()as u64)?;
        self.add(session.path.capacity()as u64)?;self.add(session.caller.capacity()as u64)?;self.value(&session.view_state)?;
        self.tree(session.dependencies.len(),256)?;
        for(key,source)in &session.dependencies{self.add(key.capacity()as u64)?;self.reader(source)?;}
        self.tree(session.pinned_sources.len(),320)?;
        for((namespace,revision),source)in &session.pinned_sources{self.add(namespace.capacity()as u64)?;self.add(revision.capacity()as u64)?;self.reader(source)?;}
        self.tree(session.lazy_dependencies.len(),384)?;
        for((namespace,revision),pin)in &session.lazy_dependencies{self.add(namespace.capacity()as u64)?;self.add(revision.capacity()as u64)?;self.add(pin.path.capacity()as u64)?;}
        if let Some(grants)=&session.lazy_context_grants{self.value(grants)?;}

        self.values(&session.staged)?;self.values(&session.resolved)?;
        if let Some(configuration)=&session.task_runtime{self.value(configuration)?;}
        if let Some(sources)=&session.artist_originals{self.value(sources)?;}
        if self.unique(7,&session.acceleration_qualifications)?{self.value(&session.acceleration_qualifications)?;}
        if let Some(grant)=&session.inference_scratch{if self.unique(8,grant)?{self.add(grant.resident_bytes())?;}}
        if let Some(cache)=&session.projection_cache{self.add(cache.resident_bytes()?)?;}
        if let Some(frame)=&session.cut_frame{self.add(frame.resident()?)?;}
        if self.unique(1,&session.generated)?{self.values(&session.generated)?;}
        if self.unique(2,&session.artifacts)?{self.tree(session.artifacts.len(),128)?;
            for(key,bytes)in session.artifacts.iter(){self.add(key.capacity()as u64)?;self.add(bytes.resident_bytes()?)?;}}
        if self.unique(3,&session.leases)?{self.add(session.leases.lock().map_err(|_|"E_INTERNAL: retained lease accounting")?.resident_bytes()?)?;}
        if self.unique(4,&session.clips)?{let clips=session.clips.lock().map_err(|_|"E_INTERNAL: retained clip accounting")?;self.tree(clips.len(),384)?;
            for((caller,caller_revision,namespace,revision),value)in clips.iter(){for key in [caller,caller_revision,namespace,revision]{self.add(key.capacity()as u64)?;}self.value(value)?;}}
        if self.unique(5,&session.continuations)?{let values=session.continuations.lock().map_err(|_|"E_INTERNAL: retained continuation accounting")?;self.values(&values)?;}
        if self.unique(6,&session.trust)?{
            self.tree(session.trust.keys.len(),256)?;for keys in session.trust.keys.values(){self.tree(keys.len(),128)?;}
            self.tree(session.trust.revoked.len(),128)?;self.tree(session.trust.minimum_epoch.len(),192)?;
        }
        self.add(session.scene_cache.try_borrow().map_err(|_|"E_INTERNAL: scene cache accounting while mutating")?.resident_bytes()?)?;
        self.add(session.media_cache.try_borrow().map_err(|_|"E_INTERNAL: media cache accounting while mutating")?.resident_bytes()?)?;
        if let Some(cache)=session.e04_verified_regional_motion.try_borrow().map_err(|_|"E_INTERNAL: regional Motion phase accounting")?.as_ref(){
            self.add(cache.bytes()?)?;
        }
        if let Some(key)=session.e04_verified_cyclic_motion.try_borrow().map_err(|_|"E_INTERNAL: cyclic Motion custody accounting")?.as_ref(){
            self.add(key.capacity()as u64)?;
        }
        self.tree(session.dependency_paths.len(),256)?;
        for(key,path)in &session.dependency_paths{self.add(key.capacity()as u64)?;self.add(path.capacity()as u64)?;}
        self.add((session.incoming.capacity()as u64).checked_mul(std::mem::size_of::<tempfile::TempDir>()as u64).ok_or("E_LIMIT: incoming directory metadata")?)?;
        for directory in &session.incoming{self.add(directory.path().as_os_str().len()as u64+256)?;}
        if let Some(publication)=&session.publication{
            self.add(publication.journal.capacity()as u64)?;self.add(publication.participant.capacity()as u64)?;
            self.tree(publication.vector.heads.len(),256)?;for(namespace,revision)in &publication.vector.heads{self.add(namespace.capacity()as u64)?;self.add(revision.capacity()as u64)?;}
            if let Some(transaction)=&publication.vector.transaction{self.add(transaction.capacity()as u64)?;}
            if let Some(coherence)=&publication.coherence{self.value(coherence)?;}
        }
        if let Some(child)=&session.candidate_preview{self.session(child,depth+1)?;}
        self.tree(session.registered_views.len(),256)?;for(key,child)in &session.registered_views{self.add(key.capacity()as u64)?;self.session(child,depth+1)?;}
        self.tree(session.output_views.len(),320)?;for((namespace,revision),child)in &session.output_views{self.add(namespace.capacity()as u64)?;self.add(revision.capacity()as u64)?;self.session(child,depth+1)?;}
        Ok(())
    }
}

pub(super) fn open_reader(path:&Path,revision:Option<&str>,inspect:bool,trust:&TrustedKeys,
    retained:u64,budget:&mut Budget<'_>)->Result<Reader>{
    let available=budget.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: source registry retention")?;
    let limits=super::edit::read_limits(available)?;
    let revision=revision.map(str::parse).transpose()?;
    let reader=crate::native_open::reader(path,limits,revision,if inspect{None}else{Some(trust)},budget)?;
    if reader.resident_bytes()?>available{return Err("E_RESOURCE_EXHAUSTED: opened source actual retention".into());}
    Ok(reader)
}

impl NativeSession{
    pub fn resident_bytes(&self)->Result<u64>{let mut tally=Tally{used:0,maximum:self.host_limits.memory_bytes,seen:BTreeSet::new()};tally.session(self,0)?;Ok(tally.used)}
    pub fn available_memory(&self)->Result<u64>{self.host_limits.memory_bytes.checked_sub(self.resident_bytes()?)
        .and_then(|bytes|bytes.checked_sub(self.external_memory.load(Ordering::Acquire)))
        .ok_or_else(||"E_RESOURCE_EXHAUSTED: native session retained and live host memory".into())}
    pub(crate) fn reserve_external(&self,bytes:u64)->Result<Reservation>{
        let maximum=self.host_limits.memory_bytes.checked_sub(self.resident_bytes()?).ok_or("E_RESOURCE_EXHAUSTED: native retained memory")?;
        self.external_memory.fetch_update(Ordering::AcqRel,Ordering::Acquire,|current|current.checked_add(bytes).filter(|sum|*sum<=maximum))
            .map_err(|_|"E_RESOURCE_EXHAUSTED: live host request memory")?;
        Ok(Reservation{counter:self.external_memory.clone(),bytes})
    }
    pub(crate) fn restrict_external_to(&self,maximum:u64)->Result<Reservation>{
        self.reserve_external(self.available_memory()?.saturating_sub(maximum))
    }
}
