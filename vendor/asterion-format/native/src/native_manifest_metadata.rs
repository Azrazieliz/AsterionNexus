//! Actual signed manifest metadata for a fully scoped native query.
//! This exposes no path/key and performs no model/media reads. Construction
//! uses the retained policies and exact dependency pins, not guessed exports.
use super::*;

fn scope(lease:&operative::leases::Lease,namespace:&str,revision:&str,now:u64)->Result<()>{
    lease.check(namespace,revision,"query",now)?;
    if !lease.selectors.iter().any(|selector|selector.object=="*"&&selector.path.is_empty()){
        return Err("E_PERMISSION: signed manifest metadata requires a whole-file query selector".into());
    }Ok(())
}

pub(super) fn query(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<Value>{
    let signed=reader.manifest();let manifest=&signed.manifest;
    let namespace=manifest.namespace.to_string();let revision=reader.revision().to_string();
    scope(lease,&namespace,&revision,now)?;
    if q["revision"]!=revision{return Err("E_STALE: signed manifest metadata revision".into());}
    let hash=signed.chunk_digest()?;
    if q.get("manifestChunk").is_some_and(|pin|pin!=&hash.to_string()){
        return Err("E_STALE: signed manifest metadata chunk".into());
    }
    let reference=reader.reference(hash)?;
    let peak=reference.raw_bytes.checked_mul(160).and_then(|bytes|bytes.checked_add(65536))
        .ok_or("E_LIMIT: signed manifest projection extent")?;
    if peak>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: signed manifest metadata projection".into());}
    b.charge(reference.raw_bytes.checked_mul(16).and_then(|work|work.checked_add(1)).ok_or("E_LIMIT: manifest observation work")?,reference.raw_bytes)?;
    let actual=reader.get_bounded(hash,b.limits.memory_bytes/8,b.cancellation())?;
    if actual.kind!=ChunkKind::MANIFEST||actual.digest()!=hash{return Err("E_INTEGRITY: actual signed metadata chunk".into());}
    drop(actual);
    let mut exports=serde_json::Map::new();
    for(name,export)in &manifest.exports{
        b.branch()?;
        exports.insert(name.clone(),json!({"object":export.object.to_string(),"contractHash":export.contract.to_string(),
            "closureHash":export.closure.to_string(),"policy":projection(&export.policy)?}));
    }
    let mut dependencies=Vec::new();
    for pin in &manifest.dependencies{
        b.branch()?;
        dependencies.push(json!({"namespace":pin.namespace.to_string(),"revision":pin.revision.to_string(),
            "manifestChunk":pin.manifest_chunk.to_string(),"class":pin.class.code(),"policy":projection(&pin.policy)?}));
    }
    let output=json!({"schema":"asterion.native-manifest-metadata/1","namespace":namespace,"revision":revision,
        "manifestChunk":hash.to_string(),"profile":manifest.profile.map(|profile|profile.to_string()),
        "exports":exports,"dependencies":dependencies,
        "ownedRoots":manifest.owned_roots.iter().map(ToString::to_string).collect::<Vec<_>>(),
        "evidenceRoots":manifest.evidence_roots.iter().map(ToString::to_string).collect::<Vec<_>>(),
        "validationReceipts":manifest.validation_receipts.iter().map(ToString::to_string).collect::<Vec<_>>(),
        "complete":true,"canonicalMutation":false,"observation":"actual-signed-manifest"});
    b.check()?;Ok(output)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn lease()->operative::leases::Lease{
        operative::leases::Lease{id:"actual-owner-issued".into(),namespace:"owner".into(),revision:"exact".into(),caller:"creator".into(),
            purpose:"retained knowledge reconstruction".into(),operations:BTreeSet::from(["query".into()]),
            selectors:vec![operative::leases::Selector{object:"*".into(),path:String::new()}],effects:BTreeSet::new(),
            not_before:10,expires:20,cost:1000,retention:BTreeSet::from(["local".into()]),delegate:false,epoch:0,parent:None,issuer:"owner".into()}
    }
    #[test]
    fn selected_object_access_cannot_enumerate_other_export_policies(){
        let mut selected=lease();selected.selectors[0].object="one-profile".into();
        assert!(scope(&selected,"owner","exact",11).is_err());
        selected.selectors[0].object="*".into();selected.selectors[0].path="/payload/description".into();
        assert!(scope(&selected,"owner","exact",11).is_err());
        assert!(scope(&lease(),"owner","other-revision",11).is_err());
        assert!(scope(&lease(),"owner","exact",20).is_err());
        assert!(scope(&lease(),"owner","exact",11).is_ok());
    }
}
