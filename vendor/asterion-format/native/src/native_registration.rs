//! Host registration of a real, independently owned constructed file.
//! Opening, closure inspection, authority checks and retained view admission
//! share the requesting invocation's meter. No source mechanism can enter
//! this owner boundary, and registration itself never publishes a revision.
use super::*;
use ed25519_dalek::Signer;

pub(super) fn trust_bytes(trust:&TrustedKeys)->Result<u64>{
    let entries=trust.keys.values().try_fold(0u64,|sum,keys|sum.checked_add(keys.len()as u64)
        .ok_or("E_LIMIT: registration trust keys"))?;
    (trust.keys.len()as u64).checked_mul(256)
        .and_then(|bytes|entries.checked_mul(128).and_then(|keys|bytes.checked_add(keys)))
        .and_then(|bytes|bytes.checked_add((trust.revoked.len()as u64).checked_mul(128)?))
        .and_then(|bytes|bytes.checked_add((trust.minimum_epoch.len()as u64).checked_mul(192)?))
        .and_then(|bytes|bytes.checked_add(4096)).ok_or_else(||"E_LIMIT: registration trust retention".into())
}

fn remaining_registration_memory(limit:u64,live:&[u64])->Result<u64>{
    let held=live.iter().try_fold(0u64,|sum,bytes|sum.checked_add(*bytes).ok_or("E_LIMIT: registration live memory"))?;
    limit.checked_sub(held).filter(|left|*left>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: simultaneous registration state".into())
}

/// Keep unregistered K01 terms in the association as unresolved references.
/// They cannot be indexed as observed canonical facts until admitted by K07.
pub(super) fn unregistered_character_terms(character:&Value,taxonomy:&Value,budget:&mut Budget<'_>)->Result<Value>{
    let identity=&character["identity"];let mut result=BTreeSet::new();
    if let Some(ids)=identity["taxonomyIds"].as_array(){for item in ids{
        budget.charge(1,0)?;let id=item.as_str().or_else(||item["id"].as_str()).ok_or("E_TYPE: signed K01 identity taxonomy ID")?;
        if id!=identity["canonicalForm"].as_str().unwrap_or("")&&!id.starts_with("SE")&&taxonomy["terms"].get(id).is_none(){result.insert(id);}
    }}
    Ok(json!(result))
}

/// Derive disposable recognition postings only from the actual K01 identity
/// and exact signed K07 vocabulary. An asserted artwork tag is not intrinsic
/// appearance, and absent K01 assertions are not negative evidence.
pub(super) fn derive_character_attributes(character:&Value,taxonomy:&Value,reference:&Value,budget:&mut Budget<'_>)->Result<Value>{
    let identity=&character["identity"];
    let Some(value)=identity.get("taxonomyIds") else{return Ok(json!({}));};
    if value.is_null(){return Ok(json!({}));}
    let ids=value.as_array().filter(|items|items.len()<=1024).ok_or("E_RESOURCE: bounded signed K01 identity taxonomy IDs")?;
    let mut by_family=BTreeMap::<String,BTreeSet<String>>::new();
    for item in ids{
        budget.charge(1,0)?;
        let id=item.as_str().or_else(||item["id"].as_str()).ok_or("E_TYPE: signed K01 identity taxonomy ID")?;
        if id.len()>1024||id.is_empty(){return Err("E_ID: signed K01 identity taxonomy ID extent".into());}
        // The identity card may list its own CH and SE references alongside
        // terms. A registry reference is not an appearance attribute.
        if id==identity["canonicalForm"].as_str().unwrap_or("")||id.starts_with("SE"){continue;}
        let Some(term)=taxonomy["terms"].get(id)else{
            if reference["localIdentity"].is_string()&&reference["unresolvedTaxonomyIds"].as_array().is_some_and(|ids|ids.iter().any(|stored|stored==id)){continue;}
            return Err("E_RELATION: K01 identity references an unknown K07 taxonomy ID".into());
        };
        let family=operative::field(term,"family")?;
        match taxonomy["families"][family]["scope"].as_str(){
            Some("image")=>continue,
            Some("subject")=>{},
            _=>return Err("E_SCOPE: signed K07 term has no admitted taxonomy family scope".into()),
        }
        if term["lifecycle"]=="retired"||item["lifecycle"]=="retired"||
            item.get("status").is_some_and(|s|!matches!(s.as_str(),Some("known"|"active"|"accepted")))||
            item.get("applicability").is_some_and(|a|a!="applicable"){continue;}
        let group=by_family.entry(family.to_owned()).or_default();
        group.insert(id.to_owned());
        if group.len()>128{return Err("E_RESOURCE: bounded K01 identity terms per family".into());}
    }
    let proof=operative::digest("k01-derived-recognition-postings/v1",&json!({
        "character":reference,"identity":identity["canonicalForm"]}))?;
    // A positive intrinsic ID in this signed K01 makes its subject family
    // applicable to this Character, not visible in any particular picture.
    // It supports calibrated cues; it does not prove a complete value set or
    // license exact exclusions. Both D14 and E08 read this same projection.
    Ok(Value::Object(by_family.into_iter().map(|(family,values)|
        (family,json!({"status":"known","values":values,"evidence":[proof],
            "applicability":"applicable","evidenceGrade":"signed-character-identity","complete":false}))).collect()))
}

impl NativeSession{
    /// A canonical association is a reference to a real, independently signed
    /// K01 revision, not a path, label or unverifiable candidate claim.
    pub(super) fn verify_autonomous_character_conflict(&self,request:&Value,prior:&Value,budget:&mut Budget<'_>)->Result<()>{
        let grant=self.task_runtime.as_ref().and_then(|v|v.get("k07ConflictDemotion"))
            .ok_or("E_PERMISSION: exact host owner-correction witness required")?;
        let source=&request["source"];let correction=&request["correction"];
        if grant["request"]!=*request||grant["verifiedSource"]!=*source||
            request["operation"]!="conflict-character-association"||prior["canonicalId"]!=request["canonicalId"]||
            prior["associationStatus"]!="associated"||!prior["character"].is_object()||
            !["namespace","revision","object","manifestChunk","localIdentity"].iter().all(|k|prior["character"][*k]==source[*k]){
            return Err("E_SCOPE: exact prior Character association and correction grant".into());
        }
        let sha=operative::field(correction,"originalSha256")?;let _:Digest=sha.parse()?;
        let _:Digest=operative::field(correction,"reviewProof")?.parse()?;
        let _:Digest=operative::field(correction,"sourceRevision")?.parse()?;
        let _:Digest=operative::field(source,"sha256")?.parse()?;
        if correction["schema"]!="nexus.owner-k01-source-correction/1"||correction["ownerConfirmed"]!=true||
            correction["previousIdentity"]!=request["canonicalId"]||correction["subjectIndex"]!=0||
            correction["imageId"].as_u64().unwrap_or(0)==0||correction["correctedAt"].as_u64().unwrap_or(0)==0||
            !match correction["outcome"].as_str(){
                Some("original-character")=>correction["correctedIdentity"].is_null(),
                Some("different-character")=>correction["correctedIdentity"]!=prior["canonicalId"]&&
                    correction["correctedIdentity"].as_str().is_some_and(|id|id.starts_with("CH")&&id.as_bytes().get(2).is_some_and(u8::is_ascii_digit)),
                _=>false,
            }{return Err("E_EVIDENCE: current owner correction does not contradict the exact Character".into());}
        let namespace=operative::field(source,"namespace")?;let revision=operative::field(source,"revision")?;
        let object=operative::field(source,"object")?;let reader=self.source_at(namespace,revision)?;
        let manifest=&reader.manifest().manifest;
        if manifest.profile!=Some(Profile::Knowledge(1))||manifest.exports.get("asterion.profile").map(|e|e.object.to_string()).as_deref()!=Some(object)||
            source["manifestChunk"]!=reader.manifest().chunk_digest()?.to_string(){return Err("E_IDENTITY: exact retained K01 revision required".into());}
        crate::native_storage::authorize(reader.manifest(),&self.trust,budget)?;
        let discovery=projection(&manifest.discovery)?;let auto=&discovery["autonomousLibraryCharacter"];
        let public=&discovery["autonomousPublicRosterCharacter"];
        let library_source=auto["schema"]=="nexus.autonomous-library-character/1"&&auto["canonicalIdentity"]==request["canonicalId"]&&
            auto["independentlyAccepted"]==false&&auto["sourceOriginals"].as_array().is_some_and(|rows|rows.iter().any(|row|row==sha));
        let public_source=public["schema"]=="nexus.autonomous-public-roster-character/1"&&public["character"]==request["canonicalId"]&&
            public["independentlyAccepted"]==false&&public["personalApproval"]==false&&
            public["sources"].as_array().is_some_and(|rows|rows.len()==2&&rows.iter().any(|row|row["sha256"]==sha));
        if !library_source&&!public_source{
            return Err("E_PERMISSION: only signed, unaccepted autonomous source Character is eligible".into());
        }
        let profile=PackageSnapshot::new(reader).record("objects",object,budget)?.ok_or("E_MISSING: actual K01 profile")?;
        let data=&profile["payload"]["data"];
        if data["character"]["identity"]["canonicalForm"]!=source["localIdentity"]||
            !data["referenceCustody"].as_array().is_some_and(|rows|rows.iter().any(|row|row["source"]==sha&&row["independentlyAccepted"]==false)){
            return Err("E_EVIDENCE: original is not an unaccepted retained source of this K01".into());
        }
        Ok(())
    }
    pub(super) fn verify_canonical_character_change(&self,prior:Option<&Value>,record:&Value,budget:&mut Budget<'_>)->Result<()>{
        if record["type"]!="taxonomy:candidate"||record["payload"]["canonicalNamespace"]!="CH"{return Ok(());}
        let payload=&record["payload"];
        let attributes_changed=prior.map(|old|&old["payload"]["attributes"])!=Some(&payload["attributes"])||
            prior.and_then(|old|old["payload"].get("attributeSources"))!=payload.get("attributeSources");
        if !attributes_changed&&!crate::canonical_catalog::changed_character_reference(prior,record){return Ok(());}
        let target=&payload["character"];
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
        let root=self.source.record("objects",&profile.to_string(),budget)?.ok_or("E_INCOMPLETE: actual K07 profile")?;
        crate::canonical_catalog::require_local_association_authority(&root["payload"]["data"]["taxonomy"])?;
        let prior_payload=prior.map(|old|&old["payload"]);
        if let Some(grant)=self.task_runtime.as_ref().and_then(|v|v.get("k07ConflictDemotion"))
            .filter(|v|v["request"]["canonicalId"]==payload["canonicalId"]){
            let prior=prior_payload.ok_or("E_EVIDENCE: prior signed Character missing")?;
            self.verify_autonomous_character_conflict(&grant["request"],prior,budget)?;
            let (attributes,sources)=crate::canonical_catalog::character_attributes::conflict_projection(prior)?;
            if !target.is_null()||payload["associationStatus"]!="conflicted"||
                payload["attributes"]!=attributes||payload["attributeSources"]!=sources||
                !["canonicalId","identity","canonicalName","aliases","relationships","lifecycle"].iter().all(|k|prior[*k]==payload[*k]){
                return Err("E_EVIDENCE: only contradicted Character association and its derived facts may be demoted".into());
            }
            return Ok(());
        }
        let attribute_sources=payload.get("attributeSources");
        if let Some(sources)=attribute_sources{
            use crate::canonical_catalog::character_attributes as facts;
            let (mut expected_independent,prior_derived)=facts::selected_prior(prior_payload)?;
            let (actual_independent,actual_derived)=facts::prior(payload)?;
            let correction=self.task_runtime.as_ref().and_then(|v|v.get("k07LivingIndex"))
                .filter(|v|v["write"]==true&&v["request"]["operation"]=="set-character-attribute"&&v["request"]["canonicalId"]==payload["canonicalId"]);
            if let Some(grant)=correction{
                if prior_payload.is_none_or(|old|old["character"]!=*target||old["associationStatus"]!=payload["associationStatus"]){
                    return Err("E_SCOPE: independent K07 correction cannot change Character association".into());
                }
                let (family,value)=super::k07_evolution::independent_attribute_request(&grant["request"],&root["payload"]["data"]["taxonomy"])?;
                let attrs=expected_independent.as_object_mut().ok_or("E_TYPE: independent Character facts")?;
                if value.is_null(){attrs.remove(&family);}else{attrs.insert(family,value);}
                if expected_independent!=actual_independent||prior_derived!=actual_derived{
                    return Err("E_EVIDENCE: exact owner K07 correction and previously signed K01 facts differ".into());
                }
                // Already admitted immutable K01 facts remain exact; no
                // needless K01 opening for an independent K07 operation.
                return Ok(());
            }
            if expected_independent!=actual_independent||sources["independent"]!=actual_independent{
                return Err("E_EVIDENCE: K01 association cannot overwrite independent K07 facts".into());
            }
        }else if prior_payload.is_some_and(|row|row.get("attributeSources").is_some()){
            return Err("E_EVIDENCE: retained independent and derived attribute sources cannot be discarded".into());
        }
        if target.is_null(){
            if payload["associationStatus"]=="associated"{return Err("E_EVIDENCE: missing native Character cannot be associated".into());}
            if !payload["attributes"].as_object().is_some_and(|fields|fields.is_empty()){
                return Err("E_EVIDENCE: an identity-only Character has no derived recognition postings".into());
            }
            return Ok(());
        }
        let namespace=operative::field(target,"namespace")?;
        let revision=operative::field(target,"revision")?;
        let object=operative::field(target,"object")?;
        if namespace==self.source.namespace(){return Err("E_AUTHORITY: native Character must have an independent owner".into());}
        let source=self.source_at(namespace,revision)?;
        crate::native_construct::deny_clinical_publication(&source.manifest().manifest)?;
        if source.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
            source.manifest().manifest.exports.get("asterion.profile").map(|export|export.object.to_string()).as_deref()!=Some(object)||
            target["manifestChunk"]!=source.manifest().chunk_digest()?.to_string(){
            return Err("E_IDENTITY: association does not identify an actual signed K01 profile revision".into());
        }
        crate::native_storage::authorize(source.manifest(),&self.trust,budget)?;
        let discovery=projection(&source.manifest().manifest.discovery)?;
        // An unknown-cohort working K01 owns conditional appearance, not
        // a canonical identity. A genuine named reconstruction must use
        // newly established evidence rather than registering this guess.
        if discovery["autonomousUnresolvedCharacter"]["schema"]=="nexus.observed-unresolved-character/1"{
            return Err("E_EVIDENCE: provisional unresolved Character cannot establish canonical association".into())
        }
        let character=PackageSnapshot::new(source).record("objects",object,budget)?.ok_or("E_INCOMPLETE: actual native Character profile")?;
        let character=&character["payload"]["data"]["character"];
        if character["identity"]["canonicalForm"]!=payload["identity"]{
            // Independently created K01 files retain their own local identity.
            // A new mapping requires an exact owner-selected native intake;
            // an already signed unchanged mapping remains valid for rechecks.
            let selected=self.task_runtime.as_ref().and_then(|v|v.get("independentK01Intake")).filter(|v|v["commit"]==true).map(|v|&v["source"]);
            let authorized=selected.is_some_and(|source|["namespace","revision","object","manifestChunk","localIdentity"].iter().all(|k|source[k]==target[k]));
            let unchanged=prior.is_some_and(|old|old["payload"]["character"]==*target);
            if target["localIdentity"]!=character["identity"]["canonicalForm"]||!(authorized||unchanged){
                return Err("E_IDENTITY: independent native Character and canonical CH identity disagree".into());
            }
        }
        if target["localIdentity"].is_string()&&target["unresolvedTaxonomyIds"]!=unregistered_character_terms(character,&root["payload"]["data"]["taxonomy"],budget)?{
            return Err("E_EVIDENCE: unresolved K01 references must match the signed Character and current canonical vocabulary".into());
        }
        let derived=derive_character_attributes(character,&root["payload"]["data"]["taxonomy"],target,budget)?;
        if attribute_sources.map_or(&payload["attributes"],|sources|&sources["character"])!=&derived{
            return Err("E_EVIDENCE: derived Character postings must match the signed K01 identity exactly".into());
        }
        Ok(())
    }
    pub(super) fn register_constructed(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q["registrationGrant"]!=true||q["construct"]!=true||q["edit"]!=true{
            return Err("E_PERMISSION: host construction registration grant".into());
        }
        let namespace=operative::field(q,"namespace")?.to_owned();let revision=operative::field(q,"revision")?.to_owned();
        let owner=NamespaceId::from_str(&namespace)?;Digest::from_str(&revision)?;
        if namespace==self.source.namespace(){return Err("E_AUTHORITY: a constructed registration must retain independent file ownership".into());}
        let path=PathBuf::from(operative::field(q,"path")?);
        let request_memory=crate::native_program::value_bytes(q,budget.limits.memory_bytes,0)?.checked_mul(3)
            .and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: registration request retention")?;
        let saved=budget.limits.memory_bytes;
        let request_allowance=remaining_registration_memory(saved,&[request_memory])?;
        // Reserve actual host overlap before cloning options. The borrowed
        // request survives this phase in the caller; the reservation covers
        // its additional JSON representation and publication metadata.
        let request_reservation=self.reserve_external(request_memory)?;
        let open_memory=request_allowance.min(self.available_memory()?);
        let target=budget.with_memory_cap(open_memory,|budget|{
            let mut options=q.clone();options["compute"]=json!(self.compute);options["revision"]=json!(revision);
            options["observedTime"]=json!(self.now);options["budget"]=serde_json::to_value(&budget.limits)?;
            Self::open_metered(&path,&options,budget)
        })?;
        let reader=target.source.reader.clone();
        crate::native_construct::deny_clinical_publication(&reader.manifest().manifest)?;
        if reader.manifest().manifest.namespace!=owner||q["manifestChunk"]!=reader.manifest().chunk_digest()?.to_string(){
            return Err("E_STALE: constructed file identity or manifest changed".into());
        }
        let object=reader.manifest().manifest.exports.get("asterion.profile")
            .ok_or("E_INCOMPLETE: target profile export")?.object.to_string();
        // The target's own signed Reader and the registered dependency share
        // one Arc. A second unmetered opening/locator inventory is unnecessary.
        let target_memory=target.resident_bytes()?;
        let target_reservation=self.reserve_external(target_memory)?;
        let closure_memory=remaining_registration_memory(saved,&[request_memory,target_memory])?.min(self.available_memory()?);
        let mut observed=budget.with_memory_cap(closure_memory,|budget|{
            if !q["expectedCharacterIdentity"].is_null(){
                let identity=operative::field(q,"expectedCharacterIdentity")?;
                if reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
                    return Err("E_IDENTITY: constructed Character registration has the wrong derivative".into());
                }
                let row=target.source.record("objects",&object,budget)?.ok_or("E_INCOMPLETE: actual registered K01 profile")?;
                super::creator::store::require_character_identity(&row["payload"],identity)?;
            }
            target.observe_neutral(&json!({"history":false,"includeOptional":false,"semanticTables":false}),budget,&cancel)
        })?;
        if observed["complete"]!=true||observed["closure"]["complete"]!=true{
            return Err("E_INCOMPLETE: constructed target's actual owned closure".into());
        }
        let closure=observed.as_object_mut().and_then(|map|map.remove("closure")).ok_or("E_INTEGRITY: registration closure observation")?;
        drop(observed);
        let closure_bytes=crate::native_program::value_bytes(&closure,closure_memory,0)?;
        let closure_reservation=self.reserve_external(closure_bytes)?;
        let key=target.signing.as_ref().ok_or("E_AUTHORITY: actual constructed owner key unavailable")?;
        // The target key set and current trust set are still resident while
        // building their independent union. Admit that additional union before
        // cloning either map; one later signature failure releases only memory.
        let trust_peak=trust_bytes(&self.trust)?.checked_add(trust_bytes(&target.trust)?).ok_or("E_LIMIT: registration trust union")?;
        remaining_registration_memory(saved,&[request_memory,target_memory,closure_bytes,trust_peak])?;
        let trust_reservation=self.reserve_external(trust_peak)?;
        budget.charge(trust_peak.div_ceil(64)+1,0)?;
        let mut trust=self.trust.as_ref().clone();
        for(namespace,keys)in &target.trust.keys{trust.keys.entry(*namespace).or_default().extend(keys.iter().copied());}
        trust.revoked.extend(target.trust.revoked.iter().copied());
        for(namespace,epoch)in &target.trust.minimum_epoch{let minimum=trust.minimum_epoch.entry(*namespace).or_default();*minimum=(*minimum).max(*epoch);}
        if trust.revoked.contains(&key.verifying_key().to_bytes())||!trust.keys.get(&owner).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes())){
            return Err("E_AUTHORITY: constructed file owner grant".into());
        }
        // Merged authority may raise the epoch or revoke a key accepted by the
        // target's local options. Recheck before adding any source to the host.
        budget.charge(6_400_000u64.checked_mul(reader.manifest().signatures.len()as u64+2).ok_or("E_LIMIT: registration signatures")?,0)?;
        trust.authorize(reader.manifest())?;
        let epoch=trust.minimum_epoch.get(&owner).copied().unwrap_or(0);
        let lease_id=format!("constructed-{}-{}-{}-{}",namespace,revision,epoch,self.now);
        let lease=operative::leases::Lease{id:lease_id.clone(),namespace:namespace.clone(),revision:revision.clone(),caller:self.source.namespace().into(),
            purpose:"inspect the independently constructed file".into(),operations:BTreeSet::from(["query".into()]),
            selectors:vec![operative::leases::Selector{object:"*".into(),path:String::new()}],effects:BTreeSet::new(),
            not_before:self.now,expires:q["registrationExpires"].as_u64().unwrap_or(u64::MAX),cost:q["registrationCost"].as_u64().unwrap_or(u64::MAX),
            retention:BTreeSet::from(["local".into()]),delegate:false,epoch,parent:None,issuer:namespace.clone()};
        lease.check(&namespace,&revision,"query",self.now)?;
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
        let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())});
        let policy=json!({"title":q["title"],"object":object,"purpose":lease.purpose,"activeLease":lease_id,"leases":[{"lease":lease,"proof":proof}],"bindings":{}});
        let policy_memory=crate::native_program::value_bytes(&policy,saved,0)?.checked_mul(8).and_then(|bytes|bytes.checked_add(65536))
            .ok_or("E_LIMIT: registration policy memory")?;
        let policy_free=remaining_registration_memory(saved,&[request_memory,target_memory,closure_bytes,trust_peak,policy_memory])?;
        let policy_reservation=self.reserve_external(policy_memory)?;
        let reply_memory=policy_free.min(self.available_memory()?);
        let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: registration lease book")?;
        let mut clips=self.clips.lock().map_err(|_|"E_INTERNAL: registration clip table")?;
        let generation=book.generation();
        let attached=json!({"attached":true,"namespace":namespace,"revision":revision,"lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,
            "recipient":{"namespace":self.source.namespace(),"revision":self.source.revision()},"receiverUnchanged":true});
        let mut result=json!({"namespace":namespace,"revision":revision,"object":object,"native_type":"asterion.profile","selector":"",
            "lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,"manifestChunk":reader.manifest().chunk_digest()?.to_string(),
            "receiverUnchanged":true,"registration":attached,"hostView":true,"verifiedCharacterIdentity":q["expectedCharacterIdentity"]});
        result["closureObservation"]=closure;
        budget.with_memory_cap(reply_memory,|budget|budget.output(&result))?;budget.check()?;
        // All fallible I/O and allocations are admitted before the capability
        // becomes visible. Existing revocation/usage history is never reset.
        book.admit(lease.clone(),&proof,|body,proof|verify_statement(&trust,&namespace,"lease-authority",body,proof))?;
        book.authorize(&lease.id,self.source.namespace(),"query",self.now)?;
        clips.insert((self.source.namespace().into(),self.source.revision().into(),namespace.clone(),revision.clone()),policy);
        drop(clips);drop(book);
        self.trust=Arc::new(trust);self.dependencies.insert(namespace.clone(),reader.clone());
        self.pinned_sources.insert((namespace.clone(),revision.clone()),reader);
        self.dependency_paths.insert(namespace.clone(),path);self.registered_views.insert(namespace,Box::new(target));
        // The independently owned target, new trust and policy are now
        // accounted by resident_bytes. Keep the transient reservations
        // through activation and release them only after the handoff.
        drop(policy_reservation);drop(trust_reservation);drop(target_reservation);
        drop(request_reservation);drop(closure_reservation);
        result["budget"]=budget.receipt();Ok(result)
    }
}

#[cfg(test)]
mod character_recognition_posting_fixtures{
    use super::*;
    #[test]fn individually_small_registration_states_must_fit_together(){
        assert_eq!(remaining_registration_memory(1<<20,&[400<<10,400<<10]).unwrap(),224<<10);
        assert!(remaining_registration_memory(1<<20,&[400<<10,400<<10,200<<10]).is_err());
        assert!(remaining_registration_memory(u64::MAX,&[u64::MAX,1]).is_err());
    }
    #[test]fn only_known_subject_ids_in_signed_character_identity_produce_postings(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let taxonomy=json!({"families":{"HC":{"scope":"subject"},"EX":{"scope":"image"}},
            "terms":{"HC001":{"family":"HC"},"HC002":{"family":"HC","lifecycle":"retired"},"EX001":{"family":"EX"}}});
        let reference=json!({"namespace":"owner","revision":"exact","object":"real","manifestChunk":"manifest"});
        let character=json!({"identity":{"canonicalForm":"CH000001","taxonomyIds":["HC001","HC001","HC002","EX001","SE0001","CH000001"]}});
        let postings=derive_character_attributes(&character,&taxonomy,&reference,&mut b).unwrap();
        assert_eq!(postings["HC"]["status"],"known");assert_eq!(postings["HC"]["values"],json!(["HC001"]));
        assert!(postings.get("EX").is_none());
        assert_eq!(postings["HC"]["applicability"],"applicable");
        assert_eq!(postings["HC"]["complete"],false);
        assert_ne!(postings["HC"]["evidenceGrade"],"exact");
        let disputed=json!({"identity":{"canonicalForm":"CH000001","taxonomyIds":[
            {"id":"HC001","status":"conflicted"},{"id":"HC001","applicability":"inapplicable"}]}});
        assert_eq!(derive_character_attributes(&disputed,&taxonomy,&reference,&mut b).unwrap(),json!({}));
        assert_eq!(derive_character_attributes(&json!({"identity":{"canonicalForm":"CH000001"}}),&taxonomy,&reference,&mut b).unwrap(),json!({}));
        let unknown=json!({"identity":{"taxonomyIds":["HC999"]}});
        assert!(derive_character_attributes(&unknown,&taxonomy,&reference,&mut b).is_err());
    }
}
