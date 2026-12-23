//! A private candidate may inspect an already admitted source under its
//! owner's existing namespace lease. Revision-scoped invocation witnesses are
//! never inherited. The original signed lease and live accounting remain the
//! authority; this scope is only an additional restriction imposed by the host.
use super::*;

struct ReadPin{policy_digest:String,lease:String,epoch:u64}
pub(super) struct StagedReadScope{
    owner:String,baseline:String,candidate:String,
    pins:BTreeMap<(String,String),ReadPin>,bytes:u64,
}
impl StagedReadScope{
    pub(super) fn resident_bytes(&self)->u64{self.bytes}
    pub(super) fn policy_extent(&self,router:&NativeRouter,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str,maximum:u64)->Result<Option<u64>>{
        if recipient!=self.owner||recipient_revision!=self.candidate||!self.pins.contains_key(&(namespace.into(),revision.into())){return Ok(None);}
        let clips=router.clips.lock().map_err(|_|"E_INTERNAL: private source policy extent")?;
        let original=clips.get(&(self.owner.clone(),self.baseline.clone(),namespace.into(),revision.into()))
            .ok_or("E_PERMISSION: baseline source clip was detached during private validation")?;
        Ok(Some(crate::native_program::value_bytes(original,maximum,0)?))
    }
    pub(super) fn witness(&self,budget:&mut Budget<'_>)->Result<Value>{
        let memory=self.bytes.checked_mul(4).and_then(|bytes|bytes.checked_add(8192)).ok_or("E_LIMIT: private read scope observation")?;
        if memory>budget.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: private read scope observation".into());}
        budget.charge(memory.div_ceil(16)+1,0)?;
        Ok(json!({"protocol":"asterion.private-staged-query-scope/1","owner":self.owner,
            "baseline":self.baseline,"candidate":self.candidate,"operation":"query",
            "sources":self.pins.iter().map(|((namespace,revision),pin)|json!({"namespace":namespace,"revision":revision,
                "lease":pin.lease,"epoch":pin.epoch,"baselinePolicyDigest":pin.policy_digest})).collect::<Vec<_>>(),
            "newSourceAuthority":false,"inheritedInvocationBindings":false}))
    }
    pub(super) fn policy(&self,router:&NativeRouter,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str)->Result<Option<Value>>{
        if recipient!=self.owner||recipient_revision!=self.candidate{return Ok(None);}
        let Some(pin)=self.pins.get(&(namespace.into(),revision.into()))else{return Ok(None);};
        let clips=router.clips.lock().map_err(|_|"E_INTERNAL: private staged clip lookup")?;
        let original=clips.get(&(self.owner.clone(),self.baseline.clone(),namespace.into(),revision.into()))
            .ok_or("E_PERMISSION: baseline source clip was detached during private validation")?;
        let extent=crate::native_program::value_bytes(original,router.resources.memory_bytes,0)?;
        if extent.checked_mul(8).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>router.resources.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact private source policy projection".into());
        }
        if original["activeLease"]!=pin.lease||operative::digest("staged-baseline-clip-policy",original)?!=pin.policy_digest{
            return Err("E_PERMISSION: baseline source policy changed during private validation".into());
        }
        // The signed body is preserved byte-for-byte in the JSON projection.
        // Removing the local binding table cannot broaden that body. Query
        // authorization below still verifies every signature, epoch and pin.
        let mut policy=original.clone();policy["bindings"]=json!({});
        Ok(Some(policy))
    }
}

impl NativeSession{
    pub(super) fn staged_read_scope(&self,candidate:&Reader,budget:&mut Budget<'_>,maximum:u64)->Result<Option<Arc<StagedReadScope>>>{
        let manifest=&candidate.manifest().manifest;
        if !self.edit||self.signing.is_none()||candidate.authority()!=AuthorityState::Authorized||
            manifest.namespace.to_string()!=self.source.namespace()||manifest.parents!=vec![Digest::from_str(self.source.revision())?]{
            return Err("E_AUTHORITY: private read scope requires the exact owner-authorized child revision".into());
        }
        self.trust.authorize(candidate.manifest())?;
        let mut scope=StagedReadScope{owner:self.source.namespace().into(),baseline:self.source.revision().into(),
            candidate:candidate.revision().to_string(),pins:BTreeMap::new(),bytes:4096};
        let now=if self.live_clock{std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()}else{self.now};
        let clips=self.clips.lock().map_err(|_|"E_INTERNAL: private staged clip admission")?;
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: private staged lease admission")?;
        for((recipient,recipient_revision,namespace,revision),policy)in clips.iter(){
            budget.charge(1,0)?;
            if recipient!=&scope.owner||recipient_revision!=&scope.baseline{continue;}
            // A candidate's real canonical policy has precedence and retains
            // its own independently pinned invocation binding obligations.
            if manifest.dependencies.iter().any(|pin|pin.namespace.to_string()==*namespace&&pin.revision.to_string()==*revision){continue;}
            let extent=crate::native_program::value_bytes(policy,maximum,0)?;
            if extent.checked_mul(8).and_then(|bytes|bytes.checked_add(scope.bytes)).and_then(|bytes|bytes.checked_add(65536))
                .is_none_or(|bytes|bytes>maximum){return Err("E_RESOURCE_EXHAUSTED: private staged source policy admission".into());}
            budget.charge(extent.checked_mul(4).and_then(|work|work.checked_add(4096)).ok_or("E_LIMIT: private source policy work")?,0)?;
            let active=operative::field(policy,"activeLease")?;
            // Unused expired, revoked or invoke-only clips do not block an
            // unrelated edit. A required read of such a source will still
            // fail closed; resource/cancellation/internal errors propagate.
            let lease=match book.authorize(active,&scope.owner,"query",now){
                Ok(lease)=>lease,
                Err(error)if error.to_string().starts_with("E_PERMISSION:")=>continue,
                Err(error)=>return Err(error),
            };
            let source=self.pinned_sources.get(&(namespace.clone(),revision.clone()))
                .ok_or("E_UNAVAILABLE: actual private read source is not registered")?;
            if source.revision().to_string()!=*revision||source.manifest().manifest.namespace.to_string()!=*namespace||
                lease.namespace!=*namespace||lease.revision!=*revision||
                lease.epoch<self.trust.minimum_epoch.get(&source.manifest().manifest.namespace).copied().unwrap_or(0){
                return Err("E_PERMISSION: private read source identity or authority epoch".into());
            }
            let digest=operative::digest("staged-baseline-clip-policy",policy)?;
            let bytes=1024u64.checked_add(namespace.len()as u64).and_then(|bytes|bytes.checked_add(revision.len()as u64))
                .and_then(|bytes|bytes.checked_add(active.len()as u64)).and_then(|bytes|bytes.checked_add(digest.len()as u64)).ok_or("E_LIMIT: private read pin extent")?;
            scope.bytes=scope.bytes.checked_add(bytes).filter(|bytes|*bytes<=maximum/4).ok_or("E_RESOURCE_EXHAUSTED: private staged read pin set")?;
            scope.pins.insert((namespace.clone(),revision.clone()),ReadPin{policy_digest:digest,lease:active.into(),epoch:lease.epoch});
        }
        if scope.pins.is_empty(){Ok(None)}else{Ok(Some(Arc::new(scope)))}
    }
}
