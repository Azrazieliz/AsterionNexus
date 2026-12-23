//! Reciprocal native cooperation uses the actual source's signed policy and
//! independently checked semantic binding. Discovery neither issues a lease
//! nor turns an incoming clip into authority over a different file.
use super::*;

impl NativeSession {
    /// Host requests may attach an already signed policy for another selected
    /// recipient. The recipient must be an exact source the host has opened;
    /// file-owned query/invoke operations cannot enter this host-only path.
    pub(super) fn clip_recipient(&self,q:&Value)->Result<(String,String)>{
        let Some(recipient)=q.get("recipient").filter(|value|!value.is_null()) else{
            return Ok((self.source.namespace().into(),self.source.revision().into()));
        };
        let namespace=operative::field(recipient,"namespace")?;
        let revision=operative::field(recipient,"revision")?;
        let source=self.source_at(namespace,revision)?;
        if source.revision().to_string()!=revision{return Err("E_STALE: callback recipient revision".into());}
        Ok((namespace.to_owned(),revision.to_owned()))
    }
}

impl NativeRouter {
    /// Return only explicitly requested, currently authorized reciprocal
    /// offers. A caller can pass this record as typed task state to a producer;
    /// the producer's eventual invocation repeats all lease/binding checks.
    pub(super) fn callback_offers(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let recipient=operative::field(&q["recipient"],"namespace")?;
        let recipient_revision=operative::field(&q["recipient"],"revision")?;
        let consumer=self.source(recipient,recipient_revision)?;
        if recipient==self.root&&recipient_revision==self.root_revision{
            return Err("E_TYPE: a reciprocal callback must name another pinned consumer".into());
        }
        let source=self.source(&self.root,&self.root_revision)?;
        let operations=q["exports"].as_array().ok_or("E_TYPE: explicit callback export names")?;
        if operations.is_empty(){return Err("E_TYPE: callback discovery needs an actual export".into());}
        let request_bytes=crate::native_program::value_bytes(&q["exports"],b.limits.memory_bytes,0)?;
        if request_bytes.checked_mul(4).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>b.limits.memory_bytes/2){
            return Err("E_RESOURCE_EXHAUSTED: callback selection memory".into());
        }
        let mut names=BTreeSet::new();
        for operation in operations{
            b.charge(1,0)?;
            if !names.insert(operation.as_str().ok_or("E_TYPE: callback export name")?){
                return Err("E_TYPE: repeated callback export".into());
            }
        }
        let lease=self.foreign_lease_for(recipient,recipient_revision,&self.root,&self.root_revision,"invoke","")?;
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: callback lease book")?.generation();
        let snapshot=PackageSnapshot::new(source.clone());
        let mut retained=request_bytes.checked_mul(4).ok_or("E_LIMIT: callback selection extent")?;
        let mut offers=Vec::new();
        for operation in names{
            b.charge(1,0)?;
            let export=source.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: requested owned callback export")?;
            lease.select(&export.object.to_string(),"")?;
            let record=snapshot.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual callback mechanism")?;
            let payload=record.get("payload").ok_or("E_TYPE: callback mechanism payload")?;
            if matches!(payload["acquisitionState"].as_str(),Some("initialized"|"untrained"|"unacquired")){
                return Err("E_UNAVAILABLE: required callback intelligence remains unacquired".into());
            }
            let mut contract:operative::contracts::Contract=serde_json::from_value(payload["contract"].clone())?;
            if contract.owner_revision=="self"{contract.owner_revision=self.root_revision.clone();}
            let binding=self.bind_foreign_for(recipient,recipient_revision,&self.root,&self.root_revision,operation,&lease,b)?;
            let offer=json!({"namespace":self.root,"revision":self.root_revision,"operation":operation,
                "mechanism":export.object.to_string(),"contract":contract,"contractFingerprint":contract.fingerprint()?,
                "lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,
                "consumerNamespace":recipient,"consumerRevision":recipient_revision,
                "consumerManifest":consumer.manifest().chunk_digest()?.to_string(),
                "bindingStatus":"bound","binding":binding,"inputs":payload["inputDefaults"]});
            let bytes=crate::native_program::value_bytes(&offer,b.limits.memory_bytes,0)?;
            retained=retained.checked_add(bytes.checked_mul(3).ok_or("E_LIMIT: callback offer projection")?)
                .filter(|bytes|*bytes<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained callback offers")?;
            offers.push(offer);
        }
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: callback lease book")?;
        book.authorize(&lease.id,recipient,"invoke",self.observed_authority_time()?)?;
        if book.generation()!=generation{return Err("E_PERMISSION: callback grant changed during discovery".into());}
        drop(book);
        let result=json!({"namespace":self.root,"revision":self.root_revision,"consumerNamespace":recipient,
            "consumerRevision":recipient_revision,"offers":offers,"complete":true,"authorityIssued":false,"receiverModified":false});
        b.output(&result)?;Ok(result)
    }
}
