//! Selective original-source handoff and independent per-CH target ownership.
//! An indexed capability record references the original native source; it is
//! never an observation, downloaded corpus, replacement library or canonical
//! ID allocator. Missing/revoked sources remain durable incomplete work.
use super::*;
use std::io::Read;

fn evidence_roots(configuration:&Value,entry:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let memory=configuration["stageResources"]["memory_bytes"].as_u64().unwrap_or(b.limits.memory_bytes).min(b.limits.memory_bytes);
    let mut extent=0u64;
    let mut roots=BTreeSet::new();let mut insert=|value:&Value,b:&mut Budget<'_>|->Result<()>{
        let root=value.as_str().filter(|root|!root.is_empty()&&root.len()<=1024).ok_or("E_EVIDENCE: canonical evidence must preserve its actual root identity")?;
        b.charge(1+root.len()as u64,0)?;
        if !roots.contains(root){
            extent=extent.checked_add(1024+root.len()as u64).filter(|n|*n<=memory/32)
                .ok_or("E_RESOURCE_EXHAUSTED: complete original source index for one collection item")?;
            roots.insert(root.to_owned());
        }
        Ok(())};
    let queue=&configuration["approvedResearch"]["body"];
    let per_identity=&queue["evidenceByIdentity"];
    let identity_roots=if per_identity.is_null(){
        entry["evidence"].as_array()
    }else{
        let identity=operative::field(entry,"identity")?;
        let exact=per_identity.get(identity).and_then(Value::as_array)
            .ok_or("E_AUTHORITY: no exact owner-approved reconstruction evidence scope for this Character")?;
        if exact.is_empty(){return Err("E_UNAVAILABLE: no original in this identity's approved investigation; retain unresolved construction".into());}
        for root in exact{
            b.charge(1,0)?;
            let root=root.as_str().ok_or("E_EVIDENCE: exact approved source root")?;
            if !queue["sourceBindings"].get(root).is_some_and(Value::is_object){
                return Err("E_UNAVAILABLE: approved reconstruction original has no exact retained descriptor".into());
            }
        }
        Some(exact)
    };
    for root in configuration["sharedEvidence"].as_array().into_iter().flatten().chain(identity_roots.into_iter().flatten()){insert(root,b)?;}
    if roots.is_empty(){return Err("E_EVIDENCE: actual Character has no available canonical reconstruction evidence".into());}Ok(roots.into_iter().collect())
}
pub(super) fn stable_descriptor(value:&Value)->Value{
    let mut result=value.clone();if let Some(resource)=result["resource"].as_object_mut(){resource.retain(|key,_|!matches!(key.as_str(),"lease"|"lease_epoch"|"generation"));}
    if let Some(fields)=result.as_object_mut(){fields.retain(|key,_|!matches!(key.as_str(),"notBefore"|"expires"|"rightsReceipt"));}result
}
// An external association constrains target selection; the actual independent
// file must still pass native identity and signature checks.
fn target_association<'a>(configuration:&Value,entry:&'a Value)->&'a Value{
    if configuration["externalAssociationGrant"]==true&&entry["sourceRecord"]["canonicalNamespace"]=="CH"{
        super::external::associated_target(entry)
    }else{&entry["character"]}
}
fn approved_source_binding(configuration:&Value,root:&str,source:&Value)->Result<()>{
    let queue=&configuration["approvedResearch"];
    if queue.is_null(){return Ok(());}
    if let Some(binding)=queue["body"]["sourceBindings"].get(root){
        if binding.is_null()||source["kind"]!="original-media"||
            ["sha256","bytes","mime","modality","groups","researchReceipt"].iter().any(|k|binding[*k]!=source[*k])||
            ["namespace","revision","object"].iter().any(|k|binding[*k]!=source["resource"][*k]){
            return Err("E_AUTHORITY: handoff differs from the original frozen by the owner-approved research queue".into());
        }
    }
    Ok(())
}
fn live_time(observed:u64)->Result<u64>{Ok(observed.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()))}
fn linked_grant_candidate<'a>(configuration:&'a Value,root:&str)->Option<&'a Value>{
    if configuration["linkedResearchRenewal"]!=true||configuration["evidenceHandoffGrant"]!=true||
        configuration["evidenceHandoff"].get(root).is_some(){
        return None;
    }
    let queue=&configuration["approvedResearch"]["body"];
    if !queue["sourceBindings"].get(root).is_some_and(Value::is_object){return None;}
    // An omitted root in a newer renewal is not evidence that the old grant
    // remains live. Trigger lookup of a current, exactly bound renewal.
    let chosen=if configuration["researchConstructionRenewal"].is_null(){queue}
        else{&configuration["researchConstructionRenewal"]["body"]};
    Some(&chosen["originalSources"][root])
}
fn live_linked_handle(handle:&Value,generation:u64,revoked:bool)->bool{
    !revoked&&handle["generation"].as_u64()==Some(generation)&&
        handle["lease"].as_str().is_some_and(|id|!id.is_empty())&&handle["lease_epoch"].as_u64().is_some()
}
fn missing_approved_renewal(configuration:&Value,root:&str,approved:Option<&Value>)->bool{
    approved.is_none()&&!configuration["researchConstructionRenewal"].is_null()&&
        configuration["approvedResearch"]["body"]["sourceBindings"].get(root).is_some_and(Value::is_object)&&
        configuration["evidenceHandoff"].get(root).is_none()
}
fn safe_private_path(path:&Path)->Result<()>{
    if let Ok(metadata)=std::fs::symlink_metadata(path){if !metadata.file_type().is_file(){return Err("E_PATH: actual collection key must be an ordinary private file".into());}
        #[cfg(unix)]{use std::os::unix::fs::PermissionsExt;if metadata.permissions().mode()&0o077!=0{return Err("E_PERMISSION: private collection signing capability has public permissions".into());}}
    }Ok(())
}
fn allocation(configuration:&Value,taxonomy:&str,identity:&str,b:&mut Budget<'_>)->Result<Value>{
    let root=Path::new(operative::field(configuration,"keyRoot")?);let target_root=Path::new(operative::field(configuration,"targetRoot")?);
    std::fs::create_dir_all(root)?;std::fs::create_dir_all(target_root)?;
    let internal=operative::digest("native-collection-authority-location",&json!({"taxonomy":taxonomy,"identity":identity}))?;
    // The path hashes an internal authority locator, never a replacement CH
    // identity. One atomic private capsule preserves the fresh UUID and key
    // together before the SQLite target row exists, closing first-write crash.
    let capsule=root.join(format!("{internal}.allocation"));safe_private_path(&capsule)?;
    if !capsule.exists(){
        b.charge(6_400_000,0)?;let namespace=NamespaceId::mint()?;let mut secret=[0u8;32];getrandom::fill(&mut secret).map_err(|error|format!("E_ENTROPY: {error}"))?;
        let mut bytes=Vec::with_capacity(48);bytes.extend_from_slice(&namespace.0);bytes.extend_from_slice(&secret);secret.fill(0);
        input_store::retain_output(b,48)?;let result=operative::durable::create_immutable(&capsule,&bytes);bytes.fill(0);result?;
    }
    b.charge(6_400_000,49)?;let mut bytes=Vec::new();std::fs::File::open(&capsule)?.take(49).read_to_end(&mut bytes)?;
    if bytes.len()!=48{bytes.fill(0);return Err("E_INTEGRITY: private allocation capsule has an invalid extent".into());}
    let namespace=NamespaceId(bytes[..16].try_into()?);namespace.validate()?;
    let key=ed25519_dalek::SigningKey::from_bytes(bytes[16..].try_into()?);bytes.fill(0);
    let key_path=root.join(format!("{internal}.key"));safe_private_path(&key_path)?;
    if !key_path.exists(){let mut raw=key.to_bytes();input_store::retain_output(b,32)?;let result=operative::durable::create_immutable(&key_path,&raw);raw.fill(0);result?;}
    else{let mut raw=Vec::new();b.charge(1,33)?;std::fs::File::open(&key_path)?.take(33).read_to_end(&mut raw)?;let matches=raw.as_slice()==key.as_bytes();raw.fill(0);if !matches{return Err("E_INTEGRITY: allocated target key changed independently of its retained namespace".into());}}
    Ok(json!({"namespace":namespace.to_string(),"path":target_root.join(format!("{namespace}.asterion")),"signingKeyFile":key_path,"publicKey":hex(&key.verifying_key().to_bytes()),
        "allocationLocator":internal,"canonicalIdentity":identity,"taxonomy":taxonomy,"independentAuthority":true,"newCanonicalIdentityAllocated":false}))
}

// This borrowed scope lives only for one call against an immutable opening
// configuration. A renewal is a replacement roster, never a fallback list.
// Checking the queue once does not waive any source, clip or expiry check.
#[derive(Clone,Copy)]
struct ApprovedSources<'a>{bindings:&'a Value,sources:&'a Value}
impl<'a> ApprovedSources<'a>{
    fn selected(self,root:&str)->Result<Option<&'a Value>>{
        let Some(source)=self.sources.get(root)else{return Ok(None)};
        let binding=self.bindings.get(root).ok_or("E_AUTHORITY: original source has no frozen selection binding")?;
        if binding.is_null()||["sha256","bytes","mime","modality","groups","researchReceipt"].iter().any(|k|binding[*k]!=source[*k])||
            ["namespace","revision","object"].iter().any(|k|binding[*k]!=source["resource"][*k]){
            return Err("E_INTEGRITY: renewed source differs from exact reviewed original".into());
        }
        if source["kind"]!="original-media"||source["sha256"]!=root{
            return Err("E_INTEGRITY: research source root does not match the retained original".into())
        }
        Ok(Some(source))
    }
}

// A signed package pin may contain many independent source object chunks.
// Share the locator, never the chunk's evidence or permission. In particular
// a later object may not overwrite an earlier object's clip policy.
type PackageSources<'a>=BTreeMap<(&'a str,&'a str),(&'a Value,&'a Value)>;
fn package_source<'a>(packages:&mut PackageSources<'a>,dependency:&'a Value,policy:&'a Value)->Result<()>{
    let key=(operative::field(dependency,"namespace")?,operative::field(dependency,"revision")?);
    if let Some(&(old,clip))=packages.get(&key){
        if clip!=policy||old.as_object().is_none_or(|m|dependency.as_object().is_none_or(|d|
            m.len()!=d.len()||m.iter().any(|(k,v)|k!="root"&&d.get(k)!=Some(v)))){
            return Err("E_CONFLICT: original source locator, manifest or clip changed within one frozen package".into())
        }
    }else{
        packages.insert(key,(dependency,policy));
    }
    Ok(())
}

impl NativeSession{
    pub(in crate::native_session) fn live_linked_source_hint(&self,source:&Value,now:u64)->Result<bool>{
        if source["expires"].as_u64().is_none_or(|t|t<=now)||source["notBefore"].as_u64().is_none_or(|t|t>now){return Ok(false);}
        let handle=&source["resource"];
        let Some((owner,revision))=handle["namespace"].as_str().zip(handle["revision"].as_str())else{return Ok(false);};
        if self.source_at(owner,revision).is_err(){return Ok(false);}
        if owner==self.source.namespace(){return Ok(true);}
        {
            let book=self.leases.lock().map_err(|_|"E_INTERNAL: original source lease registry")?;
            let revoked=handle["lease"].as_str().is_some_and(|id|
                book.usage(id).is_ok_and(|report|report["revoked"]==true));
            // An unrelated clip removal fences existing handles through the
            // real native router even when the source and lease ID survive.
            // A lazily unqueried grant is not itself a revoked one.
            if !live_linked_handle(handle,book.generation(),revoked){return Ok(false);}
        }
        let clips=self.clips.lock().map_err(|_|"E_INTERNAL: original source clip scope")?;
        Ok(clips.get(&(self.source.namespace().into(),self.source.revision().into(),owner.into(),revision.into()))
            .is_some_and(|policy|handle["lease"].as_str().is_some()&&policy["activeLease"]==handle["lease"]))
    }
    fn linked_research_renewal(&self,configuration:&Value,roots:&[String],now:u64,b:&mut Budget<'_>)->Result<Option<(Value,memory::Reservation)>>{
        let Some(run)=configuration["approvedResearchRun"].as_str()else{return Ok(None);};
        let mut needs_renewal=false;
        for root in roots{
            b.branch()?;
            if let Some(source)=linked_grant_candidate(configuration,root){
                if !self.live_linked_source_hint(source,now)?{needs_renewal=true;break;}
            }
        }
        if !needs_renewal{return Ok(None);}
        // This only reads a signed retained research state. It cannot
        // authorize any new acquisition, root, queue or same-source renewal.
        let(queue,renewal)=self.retained_research_collection_envelopes(run,b)?;
        if queue!=configuration["approvedResearch"]{
            return Err("E_AUTHORITY: renewed research journal differs from the frozen collection roster".into());
        }
        if renewal.is_null(){return Ok(None);}
        let bytes=crate::native_program::value_bytes(configuration,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&renewal,b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_add(4096)).filter(|n|*n<=b.limits.memory_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: exact linked renewal configuration")?;
        let hold=self.reserve_external(bytes)?;b.charge(bytes.div_ceil(16)+1,0)?;
        let mut effective=configuration.clone();
        effective["researchConstructionRenewal"]=renewal;
        Ok(Some((effective,hold)))
    }
    fn approved_research_sources<'a>(&self,configuration:&'a Value,b:&mut Budget<'_>)->Result<Option<ApprovedSources<'a>>>{
        let Some(queue)=configuration.get("approvedResearch").filter(|v|!v.is_null())else{return Ok(None);};
        let body=verify_ref(queue,self.source.namespace(),"native-research-construction-queue",&self.trust,b)?;
        if body["protocol"]!="asterion.research-approved-construction/1"||body["producer"]!=self.source.namespace()||
            body["revision"]!=self.source.revision()||body["ownerAuthorized"]!=true||
            !research_taxonomy_bound(configuration,body){
            return Err("E_PERMISSION: original source grant must bind the exact approved roster queue".into());
        }
        let sources=if let Some(renewal)=configuration.get("researchConstructionRenewal").filter(|v|!v.is_null()){
            let renewed=verify_ref(renewal,self.source.namespace(),"native-research-construction-renewal",&self.trust,b)?;
            let digest=operative::digest_metered("native-research-construction-queue",body,&mut |n|b.charge(n.div_ceil(16),0))?;
            if renewed["protocol"]!="asterion.research-construction-renewal/1"||renewed["queueDigest"]!=digest||
                renewed["ownerAuthorized"]!=true||["submission","producer","revision","run","taxonomy","identities"].iter().any(|k|renewed[*k]!=body[*k]){
                return Err("E_PERMISSION: renewed source grants must bind exactly the immutable owner-approved queue".into());
            }
            &renewed["originalSources"]
        }else{&body["originalSources"]};
        Ok(Some(ApprovedSources{bindings:&body["sourceBindings"],sources}))
    }
    pub(super) fn collection_handoff(&self,configuration:&Value,journal:&mut Journal,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if configuration["evidenceHandoffGrant"]!=true{return Err("E_PERMISSION: actual original-source handoff is not granted by the opening host".into());}
        let approved=self.approved_research_sources(configuration,b)?;
        self.collection_handoff_from(configuration,journal,q,approved,b,cancel)
    }
    fn collection_handoff_from(&self,configuration:&Value,journal:&mut Journal,q:&Value,approved:Option<ApprovedSources<'_>>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if configuration["evidenceHandoffGrant"]!=true{return Err("E_PERMISSION: actual original-source handoff is not granted by the opening host".into());}
        let keys=q["keys"].as_array().filter(|keys|!keys.is_empty()&&keys.len()as u64<=integer(configuration,"pageSize").unwrap_or(0)).ok_or("E_RESOURCE: bounded source handoff page")?;
        let mut retained_roots=Vec::new();let mut seen=BTreeSet::new();
        for key in keys{
            let now=live_time(self.now)?;
            let root=key.as_str().ok_or("E_TYPE: actual evidence root")?;if !seen.insert(root){return Err("E_EVIDENCE: duplicate handoff root".into());}
            let retained=approved.map(|scope|scope.selected(root)).transpose()?.flatten();
            let source=if let Some(source)=configuration["evidenceHandoff"].get(root){
                if let Some(old)=retained{
                    let mut a=stable_descriptor(source);let mut z=stable_descriptor(old);
                    for value in [&mut a,&mut z]{value.as_object_mut().ok_or("E_TYPE: construction source descriptor")?.remove("researchReceipt");}
                    if a!=z{return Err("E_CONFLICT: renewed construction grant changed the reviewed original source".into());}
                }source
            }else{retained.ok_or("E_PERMISSION: this source root is not in an actual approved handoff")?};
            approved_source_binding(configuration,root,source)?;
            if source["purposes"].as_array().is_none_or(|purposes|!purposes.iter().any(|purpose|purpose=="construct_owned_file"))||source["rightsReceipt"].as_str().is_none_or(str::is_empty)||
                source["groups"].as_array().is_none_or(Vec::is_empty)||source["notBefore"].as_u64().is_none_or(|time|time>now)||source["expires"].as_u64().is_none_or(|time|time<=now){
                return Err("E_PERMISSION: collection handoff needs current original rights and independent source grouping".into());
            }
            let handle=&source["resource"];let owner=operative::field(handle,"namespace")?;let revision=operative::field(handle,"revision")?;
            let reader=self.source_at(owner,revision)?;let mut query=handle.clone();query["id"]=handle["object"].clone();
            if source["kind"]=="original-media"{
                query["operation"]=json!("resourceInfo");let info=self.query_metered(&query,b,cancel.clone())?["info"].clone();
                if info["sha256"]!=source["sha256"]||info["size"]!=source["bytes"]||info["mime"]!=source["mime"]{return Err("E_STALE: original media handoff does not bind actual native resource bytes".into());}
            }else if source["kind"]=="native-record"{
                query["operation"]=json!("get");let result=self.query_metered(&query,b,cancel.clone())?;
                let record=result["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_EVIDENCE: actual native evidence handoff record")?;
                if source["digest"]!=operative::digest("native-creator-evidence-record",&record[0])?{return Err("E_STALE: original native evidence digest changed".into());}
            }else{return Err("E_TYPE: collection accepts actual native original-media or native-record evidence".into());}
            let path=if owner==self.source.namespace(){&self.path}else{self.dependency_paths.get(owner).ok_or("E_UNAVAILABLE: actual original native source has no restartable host location")?};
            let policy=if owner==self.source.namespace(){Value::Null}else{self.clips.lock().map_err(|_|"E_INTERNAL: original source clip scope")?
                .get(&(self.source.namespace().into(),self.source.revision().into(),owner.into(),revision.into())).cloned().ok_or("E_PERMISSION: original source is not actually clipped to this Creator")?};
            let owner_id=NamespaceId::from_str(owner)?;let keys=self.trust.keys.get(&owner_id).ok_or("E_AUTHORITY: actual source owner trust")?;
            let semantic=SemanticId::from_str(operative::field(handle,"object")?)?;let memory=b.limits.memory_bytes/8;
            let root_chunk={let store=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(memory)},cancel);
                MerkleMap{root:reader.manifest().manifest.semantic_roots.get("objects").copied()}.get(&store,&semantic.key())?.ok_or("E_INCOMPLETE: actual original native object is absent from its signed semantic index")?};
            let body=json!({"owner":self.source.namespace(),"root":root,"source":source,"sourceDigest":operative::digest("native-collection-evidence-pin",&stable_descriptor(source))?,
                "dependency":{"path":path,"namespace":owner,"revision":revision,"manifest":reader.manifest().chunk_digest()?.to_string(),"root":root_chunk.to_string()},"clip":policy,
                "publicKeys":keys.iter().map(|key|hex(key)).collect::<Vec<_>>(),"minimumEpoch":self.trust.minimum_epoch.get(&owner_id).copied().unwrap_or(0),
                "claimsCanonicalTruth":false,"originalBytesCopied":false});
            let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: collection source handoff owner")?,"native-collection-evidence",&body,b)?;
            journal.collection_handoff(self.source.namespace(),root,&signed,b)?;retained_roots.push(root);
        }
        let mut result=json!({"protocol":"asterion.native-collection/1","handoff":"indexed-original-capabilities","roots":retained_roots,"originalBytesCopied":false,"observationsFabricated":false});
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    pub(super) fn collection_handoff_targets(&self,configuration:&Value,journal:&mut Journal,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        if configuration["targetHandoffGrant"]!=true{return Err("E_PERMISSION: independently owned target association handoff was not granted".into());}
        let keys=q["keys"].as_array().filter(|keys|!keys.is_empty()&&keys.len()as u64<=integer(configuration,"pageSize").unwrap_or(0)).ok_or("E_RESOURCE: actual bounded target handoff")?;
        let taxonomy=operative::field(&configuration["taxonomy"],"namespace")?;let mut results=Vec::new();
        for key in keys{
            let identity=key.as_str().ok_or("E_TYPE: established Character identity")?;let target=configuration["targetHandoff"].get(identity).ok_or("E_PERMISSION: current owner target capability absent")?;
            let namespace=NamespaceId::from_str(operative::field(target,"namespace")?)?;let path=Path::new(operative::field(target,"path")?);
            let reader=memory::open_reader(path,target["revision"].as_str(),false,&self.trust,0,b)?;
            if reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){return Err("E_AUTHORITY: target handoff does not identify an actual independent K01 file".into());}
            let snapshot=PackageSnapshot::new(Arc::new(reader));let object=snapshot.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual existing Character profile")?.object.to_string();
            let row=snapshot.record("objects",&object,b)?.ok_or("E_INCOMPLETE: actual existing Character identity")?;
            if row["payload"]["data"]["character"]["identity"]["canonicalForm"]!=identity{return Err("E_IDENTITY: owner-granted target has another canonical CH identity".into());}
            let owner_key=crate::native_session::creator::store::owner_key(target,&self.trust,b)?;
            let body=json!({"namespace":namespace.to_string(),"path":path,"signingKeyFile":target["signingKeyFile"],"publicKey":hex(&owner_key.verifying_key().to_bytes()),
                "canonicalIdentity":identity,"taxonomy":taxonomy,"independentAuthority":true,"newCanonicalIdentityAllocated":false,"ownerHandoff":true,
                "retainedBytes":snapshot.reader.commit().committed_end.checked_add(80).ok_or("E_LIMIT: actual retained owner target extent")?});
            let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: target handoff receiver owner")?,"native-collection-target",&body,b)?;
            let old=journal.collection_retain_target(taxonomy,identity,&signed,integer(configuration,"maximumPublishedBytes")?,b)?;
            let old_body=verify(&old,self.source.namespace(),"native-collection-target",&self.trust,b)?;
            if old_body!=body{return Err("E_CONFLICT: established independent Character target authority differs from the retained association".into());}results.push(identity);
        }
        let mut result=json!({"protocol":"asterion.native-collection/1","handoff":"existing-independent-target-authorities","identities":results,"canonicalIdsChanged":false});b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    fn collection_target(&self,configuration:&Value,journal:&mut Journal,entry:&Value,b:&mut Budget<'_>)->Result<Value>{
        let taxonomy=operative::field(&configuration["taxonomy"],"namespace")?;let identity=operative::field(entry,"identity")?;
        let association=target_association(configuration,entry);
        let _lock=journal.collection_lock(taxonomy,identity)?.ok_or("E_PENDING: independent Character authority is being allocated by another collection worker")?;
        if journal.collection_target(taxonomy,identity,b)?.is_none()&&configuration["targetHandoff"].get(identity).is_some(){
            self.collection_handoff_targets(configuration,journal,&json!({"keys":[identity]}),b)?;
        }
        let signed=if let Some(target)=journal.collection_target(taxonomy,identity,b)?{target}else{
            if !association.is_null(){return Err("E_UNAVAILABLE: existing independent Character association needs its actual owner-granted target handoff".into());}
            if configuration["allocateNamespaces"]!=true||configuration["createSigningKeys"]!=true{return Err("E_PERMISSION: actual independent file namespace/key creation is not granted".into());}
            let body=allocation(configuration,taxonomy,identity,b)?;
            let signed=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection allocator owner")?,"native-collection-target",&body,b)?;
            journal.collection_retain_target(taxonomy,identity,&signed,integer(configuration,"maximumPublishedBytes")?,b)?
        };
        let target=verify(&signed,self.source.namespace(),"native-collection-target",&self.trust,b)?;
        if target["canonicalIdentity"]!=identity||target["taxonomy"]!=taxonomy||target["independentAuthority"]!=true||
            (!association.is_null()&&association["namespace"]!=target["namespace"]){return Err("E_IDENTITY: retained target authority cannot replace a canonical Character association".into());}
        let key=decode_hex::<32>(operative::field(&target,"publicKey")?)?;if self.trust.revoked.contains(&key){return Err("E_REVOKED: independent Character signing capability was revoked".into());}Ok(target)
    }
    pub(super) fn collection_prepare(&self,configuration:&Value,journal:&mut Journal,run:&Value,item:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<TaskSpec>{
        let entry=&item["source"];let identity=operative::field(entry,"identity")?;let target=self.collection_target(configuration,journal,entry,b)?;
        let association=target_association(configuration,entry);let now=live_time(self.now)?;
        let roots=evidence_roots(configuration,entry,b)?;
        let renewed=self.linked_research_renewal(configuration,&roots,now,b)?;
        // Both normal first preparation and an explicit predecessor renewal
        // use the ordinary queue/signature/source binding checks below.
        let configuration=renewed.as_ref().map(|(effective,_)|effective).unwrap_or(configuration);
        let approved_scope=self.approved_research_sources(configuration,b)?;
        let stage_memory=integer(&configuration["stageResources"],"memory_bytes")?.min(b.limits.memory_bytes);
        let mut source_bytes=0u64;
        let mut evidence=serde_json::Map::new();let mut handoffs=Vec::new();let mut pins:Vec<tasks::Pin>=Vec::new();let mut evidence_scope=Vec::new();
        for root in &roots{
            let now=live_time(self.now)?;
            let mut retained=journal.collection_evidence(self.source.namespace(),root,b)?;
            let approved=approved_scope.map(|scope|scope.selected(root)).transpose()?.flatten();
            if missing_approved_renewal(configuration,root,approved){
                // The exact signed current renewal supersedes the older
                // queue. Journal retention is history, not fallback rights.
                return Err("E_UNAVAILABLE: exact reviewed original still needs authorized construction renewal".into());
            }
            if let Some(granted)=configuration["evidenceHandoff"].get(root).or(approved){
                if retained.as_ref().is_none_or(|old|old["body"]["source"]!=*granted){
                    self.collection_handoff_from(configuration,journal,&json!({"keys":[root]}),approved_scope,b,cancel)?;
                    retained=journal.collection_evidence(self.source.namespace(),root,b)?;
                }
            }
            let envelope=retained.ok_or("E_UNAVAILABLE: canonical evidence has no actual authorized original-source handoff; collection access remains pending")?;
            let held=crate::native_program::value_bytes(&envelope,stage_memory,0)?;
            source_bytes=source_bytes.checked_add(held).filter(|n|*n<=stage_memory/16)
                .ok_or("E_RESOURCE_EXHAUSTED: complete collection handoffs, source projections and signing scratch")?;
            let actual=verify(&envelope,self.source.namespace(),"native-collection-evidence",&self.trust,b)?;
            if actual["owner"]!=self.source.namespace()||actual["root"]!=*root||actual["claimsCanonicalTruth"]!=false{return Err("E_INTEGRITY: exact indexed original evidence source authority".into());}
            let source=&actual["source"];approved_source_binding(configuration,root,source)?;
            if source["expires"].as_u64().is_none_or(|time|time<=now)||source["notBefore"].as_u64().is_none_or(|time|time>now){return Err("E_REVOKED: original source handoff requires current permission renewal".into());}
            if linked_grant_candidate(configuration,root).is_some()&&!self.live_linked_source_hint(source,now)?{
                return Err("E_UNAVAILABLE: restore the exact reviewed original before resuming collection construction".into());
            }
            evidence.insert(root.clone(),source.clone());evidence_scope.push(json!({"root":root,"digest":actual["sourceDigest"],"source":stable_descriptor(source)}));handoffs.push(actual);
        }
        let mut trust=self.trust.as_ref().clone();let namespace=NamespaceId::from_str(operative::field(&target,"namespace")?)?;
        trust.keys.entry(namespace).or_default().insert(decode_hex::<32>(operative::field(&target,"publicKey")?)?);
        let existing=if Path::new(operative::field(&target,"path")?).exists(){
            let reader=Arc::new(memory::open_reader(Path::new(operative::field(&target,"path")?),None,false,&trust,0,b)?);
            if reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){return Err("E_IDENTITY: actual retained target changed independent owner or derivative".into());}
            let snapshot=PackageSnapshot::new(reader.clone());let object=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: retained Character profile")?.object.to_string();
            let row=snapshot.record("objects",&object,b)?.ok_or("E_INCOMPLETE: actual retained Character content")?;
            let binding=projection(&reader.manifest().manifest.discovery)?["nativeCreatorBinding"].clone();
            let associated=association["namespace"]==namespace.to_string()&&association["revision"]==reader.revision().to_string()&&association["object"]==object;
            let own_unassociated=association.is_null()&&(binding["producer"]==self.source.namespace()||target["ownerHandoff"]==true);
            let own_unassociated_successor=binding["producer"]==self.source.namespace()&&association["namespace"]==namespace.to_string()&&
                binding["expectedRevision"]==association["revision"]&&association["revision"].as_str().is_some_and(|revision|reader.manifest().manifest.parents.iter().any(|parent|parent.to_string()==revision));
            if row["payload"]["data"]["character"]["identity"]["canonicalForm"]!=identity||!(associated||own_unassociated||own_unassociated_successor){
                return Err("E_CONFLICT: actual retained Character and its established canonical association disagree; owner content remains preserved".into());
            }
            json!({"namespace":namespace.to_string(),"revision":reader.revision().to_string(),"object":object,"manifestChunk":reader.manifest().chunk_digest()?.to_string(),"profile":row,
                "identities":row["payload"]["data"]["constructionIdentityMap"],"collectionSource":row["payload"]["data"]["collectionSource"]})
        }else{if !association.is_null(){return Err("E_UNAVAILABLE: canonical association's actual independent file is missing".into());}Value::Null};
        let mut construction=configuration["creator"].clone();let mut target_cap=target.clone();
        target_cap["derivatives"]=json!(["K01"]);target_cap["obligations"]=configuration["obligations"].clone();target_cap["preserve"]=json!([]);
        target_cap["expectedRevision"]=existing["revision"].clone();target_cap["publicationGrant"]=json!(true);target_cap["authority"]=json!(namespace.to_string());
        let mut objective=configuration["objectiveDefaults"].clone();objective["namespace"]=json!(namespace.to_string());objective["identity"]=json!(identity);
        objective["identities"]=if existing.is_null(){json!({})}else{existing["identities"].clone()};
        if !existing.is_null(){
            if !objective["identities"].is_object()||objective["identities"].as_object().is_none_or(|fields|fields.is_empty()){return Err("E_UNAVAILABLE: retained Character needs its actual stable semantic identity map".into());}
            objective["identities"]["$profile"]=existing["object"].clone();objective["existingFile"]=existing.clone();
        }
        let policy=operative::digest("native-collection-construction-policy",&json!({"producer":self.source.namespace(),"revision":self.source.revision(),"operation":configuration["operation"],
            "reconstructionOperation":configuration["reconstructionOperation"],"objectiveDefaults":configuration["objectiveDefaults"],"obligations":configuration["obligations"],
            "reviewer":configuration["creator"]["evaluator"],"plan":configuration["creator"]["approvedPlanDigest"],"protectedGroups":configuration["creator"]["protectedGroups"]}))?;
        let collection_source=json!({"schema":"asterion.native-collection-source/1","taxonomy":{"namespace":configuration["taxonomy"]["namespace"],"revision":configuration["taxonomy"]["revision"],"object":configuration["taxonomy"]["object"]},
            "entryObject":entry["object"],"entryRevision":entry["revision"],"entryDigest":item["sourceDigest"],"identity":identity,"canonicalFacts":construction_facts(entry)?,"evidencePins":evidence_scope,"policyDigest":policy});
        let prior=&existing["collectionSource"];
        if !existing.is_null()&&prior["schema"]=="asterion.native-collection-source/1"&&prior["canonicalFacts"]==collection_source["canonicalFacts"]&&
            prior["evidencePins"]==collection_source["evidencePins"]&&prior["policyDigest"]==collection_source["policyDigest"]{
            target_cap["reuseCandidate"]=json!({"namespace":existing["namespace"],"revision":existing["revision"],"object":existing["object"],"manifestChunk":existing["manifestChunk"],"retainedSource":prior});
        }
        objective["collectionSource"]=collection_source.clone();
        if !objective["immutableEvidence"].is_object(){objective["immutableEvidence"]=json!({});}
        objective["immutableEvidence"]["canonicalEntry"]=entry.clone();objective["immutableEvidence"]["collectionSource"]=collection_source;
        let seed=operative::digest("native-collection-entry-seed",&json!({"seed":configuration["seed"],"identity":identity,"source":item["sourceDigest"],"policy":policy}))?;
        let mut request=json!({"target":"character","derivative":"K01","identity":identity,"mode":"reconstruction","objective":objective,"evidence":roots,"obligations":configuration["obligations"],"operation":configuration["operation"],"seed":seed});
        if let Some(operation)=configuration.get("reconstructionOperation").filter(|value|value.is_string()){request["reconstructionOperation"]=operation.clone();}
        construction["targets"]=json!({"character":target_cap});construction["evidence"]=Value::Object(evidence);
        let request_digest=operative::digest("native-creator-work-request",&request)?;
        let job=format!("collection-{}",&operative::digest("native-collection-job",&json!({"run":run["id"],"identity":identity,"request":request_digest}))?[..48]);
        let operation=operative::field(configuration,"operation")?;let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual E09 Character constructor")?;
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual Character constructor body")?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        pins.push(tasks::Pin{namespace:self.source.namespace().into(),revision:self.source.revision().into(),manifest:self.source.reader.manifest().chunk_digest()?.to_string(),roots:BTreeSet::from([export.closure.to_string()])});
        let mut pin_index=BTreeMap::from([((self.source.namespace(),self.source.revision()),0usize)]);
        for handoff in &handoffs{
            b.charge(1,0)?;
            let source=&handoff["dependency"];let namespace=operative::field(source,"namespace")?;let revision=operative::field(source,"revision")?;
            let manifest=operative::field(source,"manifest")?;let root=operative::field(source,"root")?;Digest::from_str(root)?;
            if let Some(&index)=pin_index.get(&(namespace,revision)){
                let pin=&mut pins[index];
                if pin.manifest!=manifest{return Err("E_INTEGRITY: original source manifest differs within one frozen item".into());}pin.roots.insert(root.into());
            }else{
                pin_index.insert((namespace,revision),pins.len());
                pins.push(tasks::Pin{namespace:namespace.into(),revision:revision.into(),manifest:manifest.into(),roots:BTreeSet::from([root.into()])});
            }
        }
        let context=json!({"collection":{"run":run["id"],"scope":run["scope"],"identity":identity,"sourceDigest":item["sourceDigest"],"entry":entry,"job":job,
            "construction":construction,"requestDigest":request_digest,"targetAuthority":target,"evidenceHandoffs":handoffs},"hostAuthority":Value::Null});
        let mut spec=TaskSpec{protocol:"asterion.task/1".into(),id:job,entry:tasks::Entry{namespace:self.source.namespace().into(),revision:self.source.revision().into(),operation:operation.into(),mechanism:export.object.to_string(),
            body:operative::field(&mechanism["payload"]["body"],"chunk")?.into(),contract:export.contract.to_string(),closure:export.closure.to_string()},
            request,context,pins,streams:BTreeMap::from([("collection".into(),tasks::SeedStream{seed,counter:0})]),numeric_policy:json!(contract.numeric_policy),dependencies:vec![],priority:0,
            resources:serde_json::from_value(configuration["stageResources"].clone())?,continuation_protocol:Some(tasks::HOST_COLLECTION_PROTOCOL.into()),rebase:None};
        if spec.resident_bytes()?.checked_mul(4).is_none_or(|n|n>stage_memory){
            return Err("E_RESOURCE_EXHAUSTED: original collection task projection and exact owner statement".into())
        }
        b.check()?;let body=serde_json::to_value(&spec)?;spec.context["hostAuthority"]=sign(self.signing.as_ref().ok_or("E_AUTHORITY: actual collection task owner")?,"native-collection-task",&body,b)?;
        // Every source capability is admitted again inside the actual child;
        // pins above authenticate the genuinely owned constructor closure.
        let _=cancel;Ok(spec)
    }
    pub(super) fn collection_worker(&self,configuration:&Value,spec:&TaskSpec,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation)>{
        let context=&spec.context["collection"];let mut trust=self.trust.as_ref().clone();let target=&context["targetAuthority"];
        let namespace=NamespaceId::from_str(operative::field(target,"namespace")?)?;let key=decode_hex::<32>(operative::field(target,"publicKey")?)?;
        if trust.revoked.contains(&key){return Err("E_REVOKED: actual collection target owner key".into());}trust.keys.entry(namespace).or_default().insert(key);
        let pins=spec.pins.iter().map(|p|((p.namespace.as_str(),p.revision.as_str()),p)).collect::<BTreeMap<_,_>>();
        if pins.len()!=spec.pins.len(){return Err("E_INTEGRITY: duplicated collection package revision pin".into())}
        let mut dependencies=PackageSources::new();
        for evidence in context["evidenceHandoffs"].as_array().ok_or("E_INTEGRITY: actual task original evidence grants")?{
            b.charge(1,0)?;
            let dependency=&evidence["dependency"];let ns=operative::field(dependency,"namespace")?;
            let owner=NamespaceId::from_str(ns)?;let revision=operative::field(dependency,"revision")?;
            let root=operative::field(dependency,"root")?;Digest::from_str(root)?;
            let pin=pins.get(&(ns,revision)).ok_or("E_INTEGRITY: missing original source revision pin")?;
            if pin.manifest!=operative::field(dependency,"manifest")?||!pin.roots.contains(root){
                return Err("E_INTEGRITY: missing exact original chunk in frozen collection package".into())
            }
            for key in evidence["publicKeys"].as_array().ok_or("E_AUTHORITY: actual original source authority")?{
                let key=decode_hex::<32>(key.as_str().ok_or("E_TYPE: original source public key")?)?;if trust.revoked.contains(&key){return Err("E_REVOKED: original source key was withdrawn".into());}
                trust.keys.entry(owner).or_default().insert(key);
            }
            let epoch=evidence["minimumEpoch"].as_u64().ok_or("E_AUTHORITY: actual source epoch")?;
            let current=trust.minimum_epoch.entry(owner).or_default();*current=(*current).max(epoch);
            if owner.to_string()!=self.source.namespace(){
                package_source(&mut dependencies,dependency,&evidence["clip"])?;
            }
        }
        let mut options=trust_value(&trust);options["edit"]=json!(true);options["compute"]=json!(true);options["revision"]=json!(self.source.revision());options["observedTime"]=json!(self.now);
        options["signingKeyFile"]=configuration["creatorSigningKeyFile"].clone();
        if options["signingKeyFile"].as_str().is_none(){return Err("E_PERMISSION: native collection worker needs its existing E09 owner signing capability from the opening host".into());}
        options["dependencies"]=json!(dependencies.values().map(|(d,_)|*d).collect::<Vec<_>>());options["taskRuntime"]=json!({"creator":context["construction"]});
        options["accelerationQualifications"]=(*self.acceleration_qualifications).clone();
        let memory=self.available_memory()?.min(b.limits.memory_bytes)/2;let reserve=self.reserve_external(memory)?;
        let mut limits=b.limits.clone();limits.memory_bytes=memory;options["budget"]=serde_json::to_value(&limits)?;
        let saved=b.limits.memory_bytes;b.limits.memory_bytes=memory;let opened=NativeSession::open_metered(&self.path,&options,b);b.limits.memory_bytes=saved;let mut child=opened?;
        // The current host's revocation generations remain live across fresh
        // bounded workers. Reopening must not reset a revoked source lease.
        child.leases=self.leases.clone();
        if child.signing.as_ref().map(|key|key.verifying_key())!=self.signing.as_ref().map(|key|key.verifying_key()){return Err("E_AUTHORITY: collection worker owner differs from its authenticated scheduler authority".into());}
        for &(dependency,policy)in dependencies.values(){
            let owner=operative::field(dependency,"namespace")?;let revision=operative::field(dependency,"revision")?;
            let reader=child.source_at(owner,revision)?;if reader.manifest().chunk_digest()?.to_string()!=operative::field(&dependency,"manifest")?{return Err("E_STALE: actual original signed source pin changed".into());}
            child.clips.lock().map_err(|_|"E_INTERNAL: child original source capability table")?.insert((child.source.namespace().into(),child.source.revision().into(),owner.into(),revision.into()),policy.clone());
        }
        let generation=child.leases.lock().map_err(|_|"E_INTERNAL: collection original lease generation")?.generation();
        if let Some(evidence)=child.task_runtime.as_mut().and_then(|runtime|runtime["creator"]["evidence"].as_object_mut()){
            for source in evidence.values_mut(){source["resource"]["generation"]=json!(generation);}
        }
        child.resident_bytes()?;Ok((child,reserve))
    }
}

#[cfg(test)]
mod approved_reconstruction_evidence_tests{
    use super::*;
    #[test]fn roster_continuity_never_authorizes_a_different_submission_selection_or_current_revision(){
        let mut queue=json!({"run":"a","submission":"owner","taxonomy":{"namespace":"taxonomy","revision":"r1"},"localRosterDigest":"selected-leaves"});
        let mut configuration=json!({"approvedResearchRun":"a","taxonomy":{"namespace":"taxonomy","revision":"r1"}});
        assert!(research_taxonomy_bound(&configuration,&queue));
        configuration["taxonomy"]["revision"]=json!("r2");
        assert!(!research_taxonomy_bound(&configuration,&queue));
        configuration["approvedResearchContinuity"]=json!({"run":"a","submission":"owner","from":"r1","to":"r2","localRosterDigest":"selected-leaves"});
        assert!(research_taxonomy_bound(&configuration,&queue));
        for key in ["run","submission","from","to","localRosterDigest"]{
            let mut changed=configuration.clone();changed["approvedResearchContinuity"][key]=json!("substitution");
            assert!(!research_taxonomy_bound(&changed,&queue));
        }
        queue["localRosterDigest"]=Value::Null;
        assert!(!research_taxonomy_bound(&configuration,&queue));
    }
    #[test]fn renewed_sources_need_current_handles_and_cannot_fall_back_to_omitted_old_roots(){
        let mut book=operative::leases::LeaseBook::default();
        let mut handle=json!({"lease":"unchanged-lease-id","lease_epoch":0,"generation":0});
        assert!(live_linked_handle(&handle,book.generation(),false));
        book.invalidate_handles().unwrap();
        assert!(!live_linked_handle(&handle,book.generation(),false));
        handle["generation"]=json!(book.generation());
        assert!(live_linked_handle(&handle,book.generation(),false));
        assert!(!live_linked_handle(&handle,book.generation(),true));
        let current=json!({"kind":"original-media"});
        let mut configuration=json!({"approvedResearch":{"body":{"sourceBindings":{"root":{"sha256":"exact"}}}},
            "researchConstructionRenewal":{"body":{"originalSources":{}}}});
        assert!(missing_approved_renewal(&configuration,"root",None));
        assert!(!missing_approved_renewal(&configuration,"unrelated",None));
        assert!(!missing_approved_renewal(&configuration,"root",Some(&current)));
        configuration["evidenceHandoff"]=json!({"root":current});
        assert!(!missing_approved_renewal(&configuration,"root",None));
    }
    #[test]fn linked_research_prefers_current_explicit_or_exact_bound_research_grants(){
        let mut configuration=json!({"linkedResearchRenewal":true,"evidenceHandoffGrant":true,
            "approvedResearch":{"body":{"sourceBindings":{"chosen":{"sha256":"contains-original"}},"originalSources":{"chosen":{"expires":50}}}}});
        assert_eq!(linked_grant_candidate(&configuration,"chosen").unwrap()["expires"],50);
        assert!(linked_grant_candidate(&configuration,"not-in-queue").is_none());
        configuration["researchConstructionRenewal"]=json!({"body":{"originalSources":{}}});
        assert!(linked_grant_candidate(&configuration,"chosen").unwrap().is_null());
        configuration["evidenceHandoff"]=json!({"chosen":{"explicit":true}});
        assert!(linked_grant_candidate(&configuration,"chosen").is_none());
        configuration["evidenceHandoff"]=Value::Null;configuration["linkedResearchRenewal"]=json!(false);
        assert!(linked_grant_candidate(&configuration,"chosen").is_none());
    }
    #[test]
    fn live_item_grant_controls_the_whole_evidence_index(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let entry=json!({"evidence":(0..513).map(|i|format!("pinned-{i}")).collect::<Vec<_>>()});
        let enough=json!({"stageResources":{"memory_bytes":128<<20}});
        assert_eq!(evidence_roots(&enough,&entry,&mut b).unwrap().len(),513);
        let small=json!({"stageResources":{"memory_bytes":8<<20}});
        assert!(evidence_roots(&small,&entry,&mut b).is_err());
    }
    #[test]
    fn one_locator_can_reopen_two_signed_objects_but_not_different_authority(){
        let a=json!({"namespace":"native","revision":"r","manifest":"m","path":"signed","root":"chunk-a"});
        let mut z=a.clone();z["root"]=json!("chunk-z");
        let mut changed=z.clone();changed["manifest"]=json!("other");
        let lease=json!({"activeLease":"clip-1"});let other=json!({"activeLease":"clip-2"});
        let mut deps=PackageSources::new();
        package_source(&mut deps,&a,&lease).unwrap();
        package_source(&mut deps,&z,&lease).unwrap();
        assert_eq!(deps.len(),1);
        assert!(package_source(&mut deps,&changed,&lease).is_err());
        assert!(package_source(&mut deps,&z,&other).is_err());
    }
    #[test]
    fn current_approved_evidence_for_existing_ch_is_distinct_from_legacy_citations(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source=json!({"identity":"CH000042","evidence":["historical-unavailable"]});
        let mut configuration=json!({"approvedResearch":{"body":{"evidenceByIdentity":{"CH000042":["approved-original"]},
            "sourceBindings":{"approved-original":{"sha256":"approved-original"}}}}});
        assert_eq!(evidence_roots(&configuration,&source,&mut b).unwrap(),vec!["approved-original".to_owned()]);
        assert!(evidence_roots(&configuration,&json!({"identity":"CH000043","evidence":[] }),&mut b).is_err());
        configuration["approvedResearch"]["body"]["sourceBindings"]=json!({});
        assert!(evidence_roots(&configuration,&source,&mut b).is_err());
        assert_eq!(evidence_roots(&json!({}),&source,&mut b).unwrap(),vec!["historical-unavailable".to_owned()]);
    }
}
