//! Indexed canonical owner actions through the existing native session.
//! The file's acquired resolver prepares exact semantics; the host retains
//! signing authority. No secret, raw path or write capability enters a callable
//! file mechanism. Allocation, records, aliases and counters share one head CAS.
use super::*;
use std::cell::RefCell;
#[path="native_k07_transfer.rs"]mod transfer;

/// Optional interoperability has its own opening grant for a distinct,
/// exact, read-only snapshot namespace. A populated native K07 is not a
/// disposable external mirror, even before a legacy migration marker exists.
pub(in crate::native_session) fn require_legacy_mirror_scope(taxonomy:&Value,host:&Value,namespace:&str)->Result<()>{
    if !taxonomy.is_object()||host["purpose"]!="legacy-canonical-interoperability"||host["namespace"]!=namespace||
        !taxonomy["nativeMigration"].is_null(){
        return Err("E_PERMISSION: exact dedicated read-only legacy K07 mirror grant required".into());
    }
    let external=&taxonomy["externalAuthority"];
    if external.is_null(){
        if taxonomy["canonicalIndex"]["namespaces"].as_object().is_some_and(|rows|!rows.is_empty())||
            taxonomy["seriesIndex"]["count"].as_u64().unwrap_or(0)>0||
            taxonomy["candidateObjects"]["count"].as_u64().unwrap_or(0)>0{
            return Err("E_PERMISSION: a populated native canonical authority cannot become a legacy mirror".into());
        }
    }else{
        if external["mode"]!="external-authority"||external["contract"]!="asterion.nexus-corpus/1"||external["completeSnapshot"]!=true{
            return Err("E_AUTHORITY: signed legacy mirror classification is incompatible".into());
        }
        for field in ["canonicalAuthority","authorityEpoch","providerPackage","providerSigner"]{
            if operative::field(host,field)?.is_empty()||host[field]!=external[field]{
                return Err("E_AUTHORITY: opening legacy mirror grant differs from its signed source".into());
            }
        }
    }
    Ok(())
}

impl NativeSession{
    pub(super) fn synchronize_external_canonical(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        if self.embedded_library.is_some(){return Err("E_PERMISSION: embedded Nexus is a read-only legacy source, not a canonical writer".into());}
        let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority"))
            .ok_or("E_PERMISSION: opening host has not configured the canonical snapshot provider")?;
        if !self.edit||self.output_only||self.signing.is_none()||host["snapshotGrant"]!=true||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_PERMISSION: owner-signed K07 mirror and authenticated host snapshot capability required".into());
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 profile record")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        require_legacy_mirror_scope(taxonomy,host,self.source.namespace())?;
        if q["operation"]=="status"{
            let pending=&taxonomy["externalPending"];
            if !pending.is_null()&&pending["source"]["contract"]!="asterion.nexus-corpus/1"{
                return Err("E_PERMISSION: legacy migration cannot be inspected as external mirror synchronization".into());
            }
            let result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"authority":taxonomy["externalAuthority"],
                "pending":if pending.is_null(){Value::Null}else{json!({"source":pending["source"],"nextOrdinal":pending["nextOrdinal"],"phase":pending["phase"],"verified":pending["verified"]})}});
            b.output(&result)?;return Ok(result);
        }
        if q["expected"]!=self.source.revision(){return Err("E_STALE: canonical mirror head changed".into());}
        let source=&q["source"];
        for field in ["canonicalAuthority","authorityEpoch","providerPackage","providerSigner"]{
            if source[field]!=host[field]||operative::field(host,field)?.is_empty(){return Err("E_AUTHORITY: external source differs from the opening host's authenticated provider".into());}
        }
        let operation=match operative::field(q,"operation")?{"begin"=>"externalBegin","page"=>"externalPage","verify"=>"externalVerify","abort"=>"externalAbort",
            _=>return Err("E_UNSUPPORTED: canonical snapshot synchronization".into())};
        if operation=="externalBegin"&&taxonomy["externalAuthority"].is_null()&&host["baseline"]!=self.source.revision(){
            return Err("E_STALE: initial legacy mirror synchronization requires its exact opening baseline".into());
        }
        if operation=="externalBegin"&&self.view_state["canonicalExternalHead"].as_str().is_some_and(|head|source["taxonomyRevision"]!=head){
            return Err("E_STALE: requested canonical snapshot predates the observed external publication".into());
        }
        let mut action=q.clone();action["operation"]=json!(operation);
        action["intent"]=json!("Synchronize the complete authenticated canonical authority snapshot");
        let expected=self.source.revision().to_owned();let previous=b.limits.memory_bytes;
        let result=self.maintain_canonical_inner(&expected,&action,b);b.limits.memory_bytes=previous;result
    }
    /// Downstream registration of an already retained, independently signed
    /// K01. Allocation is made by the existing canonical allocator only.
    /// A namesake in another series is not the same identity.
    pub(super) fn independent_k01_intake(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let grant=self.task_runtime.as_ref().and_then(|v|v.get("independentK01Intake")).ok_or("E_PERMISSION: owner-selected K01 intake")?;
        let expected=self.source.revision().to_owned();
        if q["expected"]!=expected||grant["source"]!=q["source"]||!self.edit||self.signing.is_none()||self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_SCOPE: exact owner K07 and independent K01 required".into());
        }
        let reference=&q["source"];
        let namespace=operative::field(reference,"namespace")?;
        let revision=operative::field(reference,"revision")?;
        let object=operative::field(reference,"object")?;
        let original=self.source_at(namespace,revision)?;
        crate::native_storage::authorize(original.manifest(),&self.trust,b)?;
        if original.manifest().manifest.profile!=Some(Profile::Knowledge(1))||original.manifest().manifest.exports.get("asterion.profile").map(|v|v.object.to_string()).as_deref()!=Some(object)||
            original.manifest().chunk_digest()?.to_string()!=reference["manifestChunk"]||original.locked_commit_digest(b)?.to_string()!=reference["sha256"]{
            return Err("E_EVIDENCE: exact retained K01 changed".into());
        }
        let row=PackageSnapshot::new(original.clone()).record("objects",object,b)?.ok_or("E_INCOMPLETE: signed K01 identity")?;
        let character=&row["payload"]["data"]["character"];
        let identity=&character["identity"];
        let local=operative::field(identity,"canonicalForm")?;
        if local!=reference["localIdentity"]{return Err("E_IDENTITY: retained K01 identity changed".into());}
        let name=identity["name"].as_str().filter(|s|!s.trim().is_empty()).unwrap_or(local);
        let recorded=crate::native_session::k07_evolution::declared_series(identity)?;
        let discovery=projection(&original.manifest().manifest.discovery)?;
        let authored=&discovery["autonomousOriginalCharacter"];
        let original_identity=if recorded.as_deref()==Some("Original")&&local.starts_with("original-project:"){
            let key=authored["identityKey"].as_str().ok_or("E_EVIDENCE: authored Original identity key")?;
            let _:Digest=key.parse()?;
            let _:Digest=operative::field(authored,"outputSha")?.parse()?;
            // The original proof retains the private creation locator.
            // A later owner-signed name changes only the live identity name,
            // not the authored identity key or provenance. Before naming,
            // even an exact provisional locator is not a character name.
            let name_matches=if authored["unnamedOriginal"]==true{
                identity["name"].as_str().is_some_and(|v|!v.trim().is_empty()&&v==name&&v!=local)&&authored["identity"]!=name
            }else{authored["identity"]==name};
            if authored["schema"]!="nexus.original-character-design/1"||local!=format!("original-project:{key}")||
                !name_matches||authored["project"].as_str().is_none_or(|v|v.is_empty())||
                authored["ownerAccepted"]!=false||authored["independentIdentityAccepted"]!=false{
                return Err("E_EVIDENCE: exact signed authored Original definition required".into());
            }
            true
        }else{false};
        let signed_query=|this:&Self,code:&str,mode:&str,key:&str,value:&str,b:&mut Budget<'_>|{
            crate::canonical_catalog::query(&this.source.reader,&json!({"revision":expected,"canonicalNamespace":code,"mode":mode,(key):value,"locale":"*","scope":"*"}),&this.lease(),this.now,b)
        };
        let bound=signed_query(self,"CH","character-source","characterNamespace",namespace,b)?;
        let reverse=bound["entries"].as_array().ok_or("E_TYPE: canonical Character reverse association")?;
        let bound_series=crate::native_session::k07_evolution::bound_series(reverse,namespace,local);
        let series=q["series"].as_str().filter(|v|!v.trim().is_empty()).map(str::trim).map(str::to_owned)
            .or_else(||recorded.clone()).or(bound_series)
            .ok_or("E_INCOMPLETE: actual Character series is unknown; select its canonical series")?;
        let series_query=|this:&Self,value:&str,b:&mut Budget<'_>|{
            if value.starts_with("SE")&&value.as_bytes().get(2).is_some_and(u8::is_ascii_digit){signed_query(this,"SE","get","canonicalId",value,b)}else{signed_query(this,"SE","resolve","name",value,b)}
        };
        let series_result=series_query(self,&series,b)?;
        if series_result["complete"]!=true||series_result["revision"]!=expected||
            series_result["namespace"]!=self.source.namespace()||series_result["canonicalAuthority"]!="pinned-signed-K07"{
            return Err("E_EVIDENCE: exact complete signed series resolution".into());
        }
        let series_rows=series_result["entries"].as_array().ok_or("E_TYPE: canonical series results")?;
        if series_rows.is_empty()&&crate::native_session::k07_evolution::source_declared_series(recorded.as_deref(),&series,series_rows,reverse){
            // Exact reviewed signed K01 identity is the authority for a
            // locally authored new series. It supplies no public work ID,
            // crawling permission, inferred alias or new external claim.
            crate::native_construct::deny_clinical_publication(&self.source_at(namespace,revision)?.manifest().manifest)?;
            let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
            let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 taxonomy")?;
            crate::canonical_catalog::require_local_association_authority(&root["payload"]["data"]["taxonomy"])?;
            let selection=json!({"operation":"register-source-declared-series","source":reference,"series":series,"name":name});
            let preview=operative::digest("independent-k01-series-intake/v1",&selection)?;
            if q["operation"]=="preview"{return Ok(json!({"state":"ready-series","preview":preview,"selection":selection,"published":false}));}
            if q["operation"]!="commit"||grant["commit"]!=true||q["preview"]!=preview{return Err("E_STALE: exact signed series intake preview required".into());}
            let evidence=format!("signed-k01-series:{}:{}",reference["manifestChunk"].as_str().ok_or("E_TYPE: K01 manifest")?,revision);
            let action=json!({"operation":"add","canonicalNamespace":"SE","intent":"Register the actual owner-selected signed K01 series",
                "evidence":[reference["sha256"],evidence],"entry":{"canonicalName":series,"aliases":[]}});
            let memory=b.limits.memory_bytes;
            let result=self.maintain_canonical_inner(&expected,&action,b);b.limits.memory_bytes=memory;let mut result=result?;
            result["intakeStage"]=json!("series-admitted");return Ok(result);
        }
        if series_rows.len()!=1||series_rows[0]["lifecycle"]=="retired"{return Ok(json!({"state":"series-review-required","seriesCandidates":series_rows,"published":false}));}
        let series_row=&series_rows[0];let code=operative::field(series_row,"canonicalId")?;
        if original_identity&&crate::native_session::k07_evolution::prior_work_binding(series_row)?.is_some(){
            return Err("E_IDENTITY: an externally identified work cannot stand for the authored Original bucket".into());
        }
        // A signed explicit series remains controlling. Only an absent
        // declaration can reuse a previously associated exact K01 link.
        if let Some(recorded)=recorded.as_deref(){
            let known=series_query(self,recorded,b)?;
            if !known["entries"].as_array().is_some_and(|rows|rows.iter().any(|r|r["canonicalId"]==code)){return Err("E_IDENTITY: selected series conflicts with signed K01 identity".into());}
        }
        let provider=crate::native_session::k07_evolution::intake_roster_key(series_row,local)?;
        let exact=if let Some((work,id))=&provider{
            let key=crate::native_session::k07_evolution::roster_source_key(work,id);
            let result=signed_query(self,"CH","roster-source","sourceKey",&key,b)?;
            result["entries"].as_array().ok_or("E_TYPE: signed provider roster results")?.clone()
        }else{Vec::new()};
        // Original author identities are independent even when another
        // project has intentionally chosen the same display name.
        if original_identity&&(!exact.is_empty()||reverse.iter().any(|e|e["character"]["localIdentity"]!=local)){
            return Err("E_IDENTITY: conflicting exact authored Original association".into());
        }
        let spelling=if !original_identity&&reverse.is_empty()&&exact.is_empty(){
            let result=if crate::canonical_catalog::existing_character_spelling(&json!({"canonicalId":local})){signed_query(self,"CH","get","canonicalId",local,b)?}else{signed_query(self,"CH","resolve","name",name,b)?};
            result["entries"].as_array().ok_or("E_TYPE: canonical Character results")?.clone()
        }else{Vec::new()};
        let candidates=match crate::native_session::k07_evolution::choose_intake_rows(reverse,&exact,&spelling,code,
            provider.as_ref().map(|(work,id)|(work.as_str(),id.as_str()))){
            Ok(rows)=>rows,Err(rows)=>return Ok(json!({"state":"character-review-required","series":code,"candidates":rows,"published":false})),
        };
        let existing=candidates.first();
        if existing.is_some_and(|e|!e["character"].is_null()&&e["character"]["namespace"]!=namespace){return Ok(json!({"state":"existing-independent-character-conflict","candidates":candidates,"published":false}));}
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 taxonomy")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        crate::canonical_catalog::require_local_association_authority(taxonomy)?;
        let unresolved=crate::native_session::registration::unregistered_character_terms(character,taxonomy,b)?;
        let target=json!({"namespace":namespace,"revision":revision,"object":object,"manifestChunk":reference["manifestChunk"],"localIdentity":local,"unresolvedTaxonomyIds":unresolved});
        let attributes=crate::native_session::registration::derive_character_attributes(character,taxonomy,&target,b)?;
        if let Some(e)=existing{
            let (independent,_)=crate::canonical_catalog::character_attributes::prior(e)?;
            let projection=crate::canonical_catalog::character_attributes::merge(&independent,&attributes)?;
            if e["character"]==target&&e["attributes"]==projection&&e["associationStatus"]=="associated"{
            return Ok(json!({"state":"already-associated","revision":expected,"canonicalId":e["canonicalId"],"object":e["object"],"entryDigest":e["entryDigest"],"character":target,"published":false}));
        }}
        let selection=json!({"source":reference,"series":code,"seriesDigest":series_row["entryDigest"],"candidate":existing.map(|e|&e["canonicalId"]),"candidateDigest":existing.map(|e|&e["entryDigest"]),"name":name});
        let preview=operative::digest("independent-k01-intake/v1",&selection)?;
        if q["operation"]=="preview"{return Ok(json!({"state":"ready","preview":preview,"selection":selection,"published":false}));}
        if q["operation"]!="commit"||grant["commit"]!=true||q["preview"]!=preview{return Err("E_STALE: exact owner-reviewed K01 intake preview required".into());}
        let mut action=json!({"canonicalNamespace":"CH","intent":"Associate independently created signed Character with canonical K07","evidence":[reference["sha256"]]});
        if let Some(e)=existing{
            action["operation"]=json!("associateIndependent");action["canonicalId"]=e["canonicalId"].clone();action["expectedEntryDigest"]=e["entryDigest"].clone();
            action["changes"]=json!({"character":target,"associationStatus":"associated","attributes":attributes});
        }else{
            // Do not allocate a duplicate under an old canonical ID or an
            // unresolved namesake. The established CH allocator mints the ID.
            if crate::canonical_catalog::existing_character_spelling(&json!({"canonicalId":local})){return Err("E_IDENTITY: unresolved pre-existing canonical Character ID".into());}
            let definitions=crate::canonical_catalog::query(&self.source.reader,&json!({"revision":expected,"mode":"namespaces","name":"CH"}),&self.lease(),self.now,b)?;
            let def=definitions["entries"].as_array().and_then(|v|v.first()).ok_or("E_INCOMPLETE: canonical CH namespace")?;
            let mut links=Vec::new();
            if let Some(roles)=def["definition"]["relationships"].as_object(){for(role,rule)in roles{
                if rule["targetKinds"].as_array().is_some_and(|v|v.iter().any(|k|k=="series"))&&rule["minimum"].as_u64().unwrap_or(0)>0&&rule["maximum"].as_u64().unwrap_or(0)>0{links.push(json!({"role":role,"target":{"canonicalNamespace":"SE","canonicalId":code}}));}
            }}
            action["operation"]=json!("add");action["entry"]=json!({"canonicalName":name,"locale":"und","scope":code,"series_code":code,"character":target,"associationStatus":"associated","attributes":attributes,"relationships":links,"status":if original_identity{"authored-original-working-character"}else{"owner-approved-independent-character"}});
            if original_identity{action["allowAmbiguousAliases"]=json!(true);}

        }
        let memory=b.limits.memory_bytes;let result=self.maintain_canonical_inner(&expected,&action,b);b.limits.memory_bytes=memory;let result=result?;
        Ok(result)
    }

    /// One-time owner migration from the original JSON and separately sourced
    /// corrections. No Nexus canonical mutation grant participates.
    pub(super) fn migrate_legacy_canonical(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalMigration"))
            .ok_or("E_PERMISSION: opening host has not configured the owner-approved Fusion JSON migration")?;
        if !self.edit||self.output_only||self.signing.is_none()||host["migrationGrant"]!=true||
            host["namespace"]!=self.source.namespace()||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_PERMISSION: exact owner-signed native K07 migration capability required".into());
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 profile record")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        let pending=&taxonomy["externalPending"];
        if q["operation"]=="status"{
            let result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"nativeMigration":taxonomy["nativeMigration"],
                "pending":if pending["source"]["contract"]!="asterion.fusion-legacy-json/1"{Value::Null}else{
                    json!({"source":pending["source"],"nextOrdinal":pending["nextOrdinal"],"legacySourceCount":pending["legacySourceCount"],
                        "legacyRawRowCount":pending["legacyRawRowCount"],"legacyConsumedRowCount":pending["legacyConsumedRowCount"],
                        "phase":pending["phase"],"verified":pending["verified"]})}});
            b.output(&result)?;return Ok(result);
        }
        if q["expected"]!=self.source.revision(){return Err("E_STALE: canonical migration head changed".into());}
        if q["source"]!=host["source"]||q["source"]["contract"]!="asterion.fusion-legacy-json/1"{
            return Err("E_AUTHORITY: migration source differs from the opening owner's immutable archive/projection pins".into());
        }
        let verified_review=if matches!(q["operation"].as_str(),Some("verify-installed-review"|"activate")){
            let editor=self.signing.as_ref().ok_or("E_AUTHORITY: K07 signing capability")?.verifying_key().to_bytes();
            let verified=transfer::review(host,pending,self.source.namespace(),self.source.revision(),editor,&self.trust,b)?;
            if q["operation"]=="verify-installed-review"{
                let result=json!({"schema":"asterion.k07-transfer-preflight/1","namespace":self.source.namespace(),
                    "revision":self.source.revision(),"issuer":verified["issuer"],"reviewDigest":verified["reviewDigest"],
                    "requiredFreezeReceipt":verified["freezeReceipt"],"activationAuthorized":false,"authorityTransferred":false});
                b.output(&result)?;return Ok(result);
            }
            if host["freezeReceipt"]!=verified["freezeReceipt"]{
                return Err("E_PERMISSION: frozen writer receipt belongs to a different signed review".into());
            }
            Some(verified)
        }else{None};
        let verified_recovery=if matches!(q["operation"].as_str(),Some("verify-recovery-review"|"reactivate"|"resume-native")){
            let state=&taxonomy["nativeMigration"];
            let activation=if state["mode"]=="rollback-read-only"{&state["activation"]}else{state};
            if !activation["installedReview"].is_null()||q["operation"]=="verify-recovery-review"{
                let editor=self.signing.as_ref().ok_or("E_AUTHORITY: K07 signing capability")?.verifying_key().to_bytes();
                let verified=transfer::recovery(host,state,self.source.namespace(),self.source.revision(),editor,&self.trust,b)?;
                if q["operation"]=="verify-recovery-review"{
                    let result=json!({"schema":"asterion.k07-recovery-preflight/1","namespace":self.source.namespace(),
                        "revision":self.source.revision(),"issuer":verified["issuer"],"operation":verified["operation"],
                        "retainedRevision":verified["retainedRevision"],"recoveryReceipt":verified["recoveryReceipt"],
                        "freezeReceipt":verified["freezeReceipt"],"reconciliationReceipt":verified["reconciliationReceipt"],
                        "recoveryAuthorized":false,"authorityTransferred":false});
                    b.output(&result)?;return Ok(result);
                }
                if q["operation"]!=verified["operation"]||q["reconciliationReceipt"]!=verified["reconciliationReceipt"]||
                    q["recoveryReceipt"]!=verified["recoveryReceipt"]{
                    return Err("E_PERMISSION: independent K07 recovery does not match this transition".into());
                }
                Some(verified)
            }else{None} // Retain the original recovery contract for older non-installed migrations.
        }else{None};
        let operation=match operative::field(q,"operation")?{
            "begin"=>"legacyBegin","retain-member"=>"legacyMember","page"=>"legacyPage","verify"=>"legacyVerify",
            "activate"=>"legacyActivate","abort"=>"legacyAbort","rollback"=>"legacyRollback",
            "reactivate"=>"legacyReactivate","pause-native"=>"legacyPauseNative","resume-native"=>"legacyResumeNative",_=>return Err("E_UNSUPPORTED: native legacy migration operation".into()),
        };
        if operation=="legacyBegin"&&host["baseline"]!=self.source.revision(){
            return Err("E_STALE: migration must begin at the exact owner-approved K07 baseline".into());
        }
        if operation=="legacyActivate"&&
            (host["activationGrant"]!=true||host["legacyWriterFrozen"]!=true||host["freezeReceipt"]!=q["freezeReceipt"]||
             operative::field(host,"freezeReceipt")?.is_empty()||host["baseline"]!=pending["preMigrationRevision"]){
            return Err("E_PERMISSION: activation requires separate owner approval and the actual legacy-writer freeze receipt".into());
        }
        let mut action=q.clone();action["operation"]=json!(operation);
        // Only this authenticated entry point can supply the historical root.
        // Never allow an RPC argument to stand in for the actual signed parent.
        if let Some(fields)=action.as_object_mut(){
            fields.remove("verifiedRollback");fields.remove("verifiedReactivation");fields.remove("verifiedInstalledReview");
            if let Some(actual)=verified_review{fields.insert("verifiedInstalledReview".into(),actual);}
            fields.remove("verifiedRecoveryReview");
            if let Some(actual)=verified_recovery{fields.insert("verifiedRecoveryReview".into(),actual);}
        }
        if matches!(operation,"legacyReactivate"|"legacyPauseNative"|"legacyResumeNative"){
            let state=&taxonomy["nativeMigration"];
            let activation=if state["mode"]=="rollback-read-only"{&state["activation"]}else{state};
            if host["recoveryGrant"]!=true||host["legacyWriterFrozen"]!=true||host["recoveryRevision"]!=self.source.revision()||
                activation["source"]!=q["source"]||activation["freezeReceipt"]!=host["freezeReceipt"]||
                operative::field(host,"recoveryReceipt")?.is_empty()||q["recoveryReceipt"]!=host["recoveryReceipt"]{
                return Err("E_PERMISSION: separately approved recovery of the exact signed native head and frozen legacy writer required".into());
            }
            if operation=="legacyPauseNative"&&!activation["installedReview"].is_null(){
                transfer::digest_field(host,"recoveryReceipt")?;
            }
            if matches!(operation,"legacyReactivate"|"legacyResumeNative")&&
                (host["resumeGrant"]!=true||operative::field(host,"reconciliationReceipt")?.is_empty()||q["reconciliationReceipt"]!=host["reconciliationReceipt"]){
                return Err("E_PERMISSION: owner-approved reconciliation and native resumption required".into());
            }
            if operation=="legacyReactivate"{
                let activated=operative::field(state,"activatedRevision")?;
                if state["mode"]!="rollback-read-only"||self.source.reader.manifest().manifest.parents.as_slice()!=[activated.parse::<Digest>()?]{
                    return Err("E_CONFLICT: only an unchanged immediate rollback can restore its exact activated view".into());
                }
                let reader=memory::open_reader(&self.path,Some(activated),false,&self.trust,0,b)?;
                let saved=PackageSnapshot::new(Arc::new(reader));
                if saved.namespace()!=self.source.namespace()||
                    saved.reader.manifest().manifest.exports.get("asterion.profile").map(|e|e.object)!=Some(profile){
                    return Err("E_AUTHORITY: actual signed activation owner or profile changed".into());
                }
                let saved_profile=saved.record("objects",&profile.to_string(),b)?.ok_or("E_INTEGRITY: retained signed activation")?;
                let saved_taxonomy=&saved_profile["payload"]["data"]["taxonomy"];
                if saved_taxonomy["nativeMigration"]!=*activation||!saved_taxonomy["externalAuthority"].is_null()||!saved_taxonomy["externalPending"].is_null(){
                    return Err("E_INTEGRITY: rollback does not identify its exact signed activation".into());
                }
                let ready_revision=operative::field(activation,"activationParent")?;
                let ready=PackageSnapshot::new(Arc::new(memory::open_reader(&self.path,Some(ready_revision),false,&self.trust,0,b)?));
                let ready_profile=ready.record("objects",&profile.to_string(),b)?.ok_or("E_INTEGRITY: retained signed ready stage")?;
                let stage=&ready_profile["payload"]["data"]["taxonomy"]["externalPending"];
                if ready.namespace()!=self.source.namespace()||stage["phase"]!="ready"||stage["source"]!=activation["source"]||
                    stage["sourceHeaderDigest"]!=activation["headerDigest"]{
                    return Err("E_INTEGRITY: signed activation lacks its independently verified ready stage".into());
                }
                let objects=saved.reader.manifest().manifest.semantic_roots.get("objects").ok_or("E_INTEGRITY: signed activated objects")?;
                action["verifiedReactivation"]=json!({"activatedRevision":activated,"objectsRoot":objects.to_string(),"taxonomy":saved_taxonomy,"replacements":stage["replacements"]});
            }
        }
        if operation=="legacyRollback"{
            let activated=&taxonomy["nativeMigration"];
            let parent=operative::field(activated,"activationParent")?;
            let parents=&self.source.reader.manifest().manifest.parents;
            if host["rollbackGrant"]!=true||host["legacyWriterFrozen"]!=true||host["activationRevision"]!=self.source.revision()||
                activated["mode"]!="local-k07"||activated["source"]!=q["source"]||
                activated["freezeReceipt"]!=host["freezeReceipt"]||operative::field(activated,"freezeReceipt")?.is_empty()||
                parents.as_slice()!=[parent.parse::<Digest>()?]{
                return Err("E_CONFLICT: exact immediate activation can be rolled back only with separate owner approval and legacy writes still frozen".into());
            }
            let previous=memory::open_reader(&self.path,Some(parent),false,&self.trust,0,b)?;
            let previous=PackageSnapshot::new(Arc::new(previous));
            if previous.namespace()!=self.source.namespace()||
                previous.reader.manifest().manifest.exports.get("asterion.profile").map(|e|e.object)!=Some(profile){
                return Err("E_AUTHORITY: signed migration parent differs from current K07 owner".into());
            }
            let prior=previous.record("objects",&profile.to_string(),b)?.ok_or("E_INTEGRITY: signed previous canonical profile")?;
            let prior_taxonomy=&prior["payload"]["data"]["taxonomy"];
            let stage=&prior_taxonomy["externalPending"];
            if stage["phase"]!="ready"||stage["source"]!=activated["source"]||stage["preMigrationRevision"]!=activated["preMigrationRevision"]
                ||stage["sourceHeaderDigest"]!=activated["headerDigest"]{
                return Err("E_INTEGRITY: signed activation parent does not contain its exact ready stage".into());
            }
            let object_root=previous.reader.manifest().manifest.semantic_roots.get("objects").ok_or("E_INTEGRITY: prior K07 objects")?;
            action["verifiedRollback"]=json!({"signedParent":parent,"objectsRoot":object_root.to_string(),"taxonomy":prior_taxonomy});
        }
        action["intent"]=json!("Maintain the exact owner-approved Fusion archive and signed native K07 authority");
        let expected=self.source.revision().to_owned();let previous=b.limits.memory_bytes;
        let result=self.maintain_canonical_inner(&expected,&action,b);b.limits.memory_bytes=previous;result
    }

    pub(super) fn maintain_canonical(&mut self,context:&operative::conversation::Context,
        namespace:&str,expected:&str,action:&Value,budget:&mut Budget<'_>)->Result<Value>{
        if !self.edit||self.output_only||namespace!=self.source.namespace()||
            expected!=self.source.revision()||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7))||
            action["contextId"]!=context.fingerprint()?||action["intent"]!=context.utterance||
            !matches!(action["operation"].as_str(),Some("add"|"update"|"retire")){
            return Err("E_PERMISSION: exact captured owner canonical maintenance authority".into());
        }
        let prior_memory=budget.limits.memory_bytes;
        let result=self.maintain_canonical_inner(expected,action,budget);
        budget.limits.memory_bytes=prior_memory;result
    }

    // Internal callers must establish the exact captured owner authorization before entering this transaction.
    pub(super) fn maintain_canonical_inner(&mut self,expected:&str,action:&Value,budget:&mut Budget<'_>)->Result<Value>{
        let cancel=budget.cancellation();let namespace=self.source.reader.manifest().manifest.namespace;
        if action.get("recognitionBroaderChange").is_some()&&self.task_runtime.as_ref().and_then(|v|v.get("k07LivingIndex"))
            .is_none_or(|v|v["write"]!=true||v["request"]["operation"]!="refine-tag-relationships"||v["request"]["canonicalId"]!=action["canonicalId"]||v["request"]["family"]!=action["canonicalNamespace"]){
            return Err("E_PERMISSION: exact owner-selected K07 broader relationship correction".into());
        }
        if action.get("independentAttributeChange").is_some()&&self.task_runtime.as_ref().and_then(|v|v.get("k07LivingIndex"))
            .is_none_or(|v|v["write"]!=true||v["request"]["operation"]!="set-character-attribute"||v["request"]["canonicalId"]!=action["canonicalId"]){
            return Err("E_PERMISSION: exact owner-selected independent K07 attribute correction".into());
        }
        if let Some(conflict)=action.get("independentCharacterConflict"){
            if self.task_runtime.as_ref().and_then(|v|v.get("k07ConflictDemotion"))
                .is_none_or(|v|v["request"]!=*conflict||conflict["canonicalId"]!=action["canonicalId"]||
                    conflict["expectedEntryDigest"]!=action["expectedEntryDigest"]||conflict["expectedCatalogRevision"]!=expected){
                return Err("E_PERMISSION: exact owner-source Character conflict correction".into());
            }
        }
        if action["operation"]=="associateIndependent"&&self.task_runtime.as_ref().and_then(|v|v.get("independentK01Intake")).is_none_or(|v|v["commit"]!=true){return Err("E_PERMISSION: owner-reviewed independent K01 intake required".into());}
        if let Some(publication)=&self.publication{
            if operative::transactions::Journal::open_readonly(&publication.journal)?.current_bounded(budget)?!=publication.vector{
                return Err("E_CONFLICT: canonical common publication vector moved".into());
            }
        }
        let object=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
        let root=self.source.record("objects",&object.to_string(),budget)?.ok_or("E_INCOMPLETE: actual K07 profile")?;
        if !crate::canonical_catalog::snapshot_operation(action){
            // Ordinary owner edits never become an external effect or an
            // executable legacy ticket, irrespective of optional host grants.
            crate::canonical_catalog::require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
        }
        if self.signing.is_none(){return Err("E_AUTHORITY: local canonical authority requires its actual signing capability".into());}
        let root_memory=crate::native_program::value_bytes(&root,budget.limits.memory_bytes,0)?;
        let _root=self.reserve_external(root_memory)?;
        let available=self.available_memory()?;
        budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(root_memory).map(|memory|memory.min(available))
            .filter(|memory|*memory>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: canonical owner state and writer")?;
        let limits=edit::read_limits(budget.limits.memory_bytes/2)?;
        let storage_revision=if self.publication.is_some(){Some(memory::open_reader(&self.path,None,false,&self.trust,0,budget)?.revision())}else{None};
        let writer_ceiling=(limits.directory_entries as u64).checked_mul(512).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: canonical writer directory")?;
        let writer_memory=self.reserve_external(writer_ceiling)?;
        let mut writer=crate::native_open::append(&self.path,limits,storage_revision.unwrap_or(expected.parse()?),
            storage_revision.map(|_|expected.parse()).transpose()?,&self.trust,budget)?;
        writer.inherit_semantic_admission(&self.source.reader)?;
        budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(writer_ceiling).filter(|bytes|*bytes>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: canonical writer and live index state")?;
        // A retained common-publication pin can be older than the physical
        // file tail. Allocation and snapshot preservation must use that pin;
        // Writer.head() intentionally identifies the physical storage tail.
        let maintenance=crate::canonical_catalog::maintain(&mut writer,&self.source.reader.manifest().manifest.semantic_roots,&root,action,namespace,budget)?;
        let (next_root,mut records,evidence,receipt,snapshot_publication)=match maintenance{
            crate::canonical_series::Maintenance::Unchanged(mut result)=>{
                result["revision"]=json!(expected);result["published"]=json!(false);result["budget"]=budget.receipt();return Ok(result);
            }
            crate::canonical_series::Maintenance::Changed{root,records,evidence,receipt,publication}=>(root,records,evidence,receipt,publication),
        };
        if records.contains_key(&object.to_string())||next_root["id"]!=object.to_string()||next_root["type"]!=root["type"]{
            return Err("E_IDENTITY: canonical entity cannot replace its owning profile".into());
        }
        // New or changed K01 pointers must resolve to the actual selected
        // signed independent Character. Snapshot migration preserves only the
        // prior native association and never obtains one from legacy JSON.
        if snapshot_publication.is_none(){
            for(id,record)in &records{
                if record["type"]=="taxonomy:candidate"{
                    let prior=self.source.record("objects",id,budget)?;
                    self.verify_canonical_character_change(prior.as_ref(),record,budget)?;
                }
            }
        }
        records.insert(object.to_string(),next_root);
        let retained=records.values().try_fold(4096u64,|sum,record|->Result<u64>{
            sum.checked_add(crate::native_program::value_bytes(record,budget.limits.memory_bytes,0)?+512)
                .filter(|bytes|*bytes<=budget.limits.memory_bytes/3).ok_or_else(||"E_RESOURCE_EXHAUSTED: canonical retained publication records".into())})?;
        let _records=self.reserve_external(retained)?;budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: canonical record encoding")?;
        let mut manifest=self.source.reader.manifest().manifest.clone();manifest.parents=vec![expected.parse()?];manifest.validation_receipts.clear();manifest.evidence_roots.extend(evidence);
        let mut writes=BTreeSet::new();let mut replacements=BTreeMap::new();
        let mut store=crate::canonical_series::Store{writer:&mut writer,budget:RefCell::new(budget)};
        let baseline_objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
        let previous_profile=baseline_objects.get(&store,&object.key())?.ok_or("E_INTEGRITY: canonical prior profile root")?;
        let mut objects=snapshot_publication.as_ref().map_or(baseline_objects,|publication|publication.objects);
        for(id,record)in &records{
            store.budget.borrow().check()?;let semantic:SemanticId=id.parse()?;
            if semantic.namespace!=namespace||record["id"]!=*id||record["kind"]!="Object"{
                return Err("E_IDENTITY: canonical native record ownership".into());
            }
            for(table,root)in &manifest.semantic_roots{
                if table!="objects"&&(MerkleMap{root:Some(*root)}).get(&store,&semantic.key())?.is_some(){
                    return Err("E_IDENTITY: canonical object collides with another semantic foundation".into());
                }
            }
            let old=objects.get(&store,&semantic.key())?;
            if let Some(hash)=old{
                let chunk=store.get(hash)?;
                let prior=decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/2)?;
                crate::canonical_catalog::preserve_semantic_identity(Some(&prior),record)?;
            }
            let size=crate::native_program::value_bytes(record,store.budget.borrow().limits.memory_bytes,0)?;
            if size.checked_mul(4).is_none_or(|bytes|bytes>store.budget.borrow().limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: canonical record encoding workspace".into());}
            store.budget.borrow_mut().charge(size.div_ceil(16)+1,0)?;
            let bytes=cbor::encode(&native_value(record)?,Default::default())?;let hash=store.put(ChunkKind::OBJECT,&bytes)?;
            if let Some(old)=old{replacements.insert(old,ChunkRef{digest:hash,kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64});}
            if *id==object.to_string(){replacements.insert(previous_profile,ChunkRef{digest:hash,kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64});}
            objects=objects.insert(&mut store,&semantic.key(),hash)?;writes.insert(id.clone());
        }
        manifest.semantic_roots.insert("objects".into(),objects.root.ok_or("E_INTEGRITY: canonical objects root")?);
        if snapshot_publication.is_some(){
            let mut cursor=None;
            loop{
                let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
                let page=objects.range(&store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
                for(key,hash)in page.entries{
                    if baseline_objects.get(&store,&key)?!=Some(hash){
                        if key.len()!=32{return Err("E_INTEGRITY: canonical snapshot object index key".into());}
                        let identity=SemanticId{namespace:NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};identity.validate()?;
                        writes.insert(identity.to_string());
                        if writes.len()as u64*256>store.budget.borrow().limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact canonical publication write set".into());}
                    }
                }
                cursor=page.next;if cursor.is_none(){break;}
            }
        }
        if matches!(action["operation"].as_str(),Some("legacyRollback"|"legacyReactivate")){
            let mut cursor=None;
            loop {
                let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
                let page=baseline_objects.range(&store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
                for(key,_)in page.entries{
                    if objects.get(&store,&key)?.is_none(){
                        if key.len()!=32{return Err("E_INTEGRITY: canonical rollback object key".into());}
                        let identity=SemanticId{namespace:NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};identity.validate()?;
                        writes.insert(identity.to_string());
                        if writes.len()as u64*256>store.budget.borrow().limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact canonical rollback write set".into());}
                    }
                }
                cursor=page.next;if cursor.is_none(){break;}
            }
        }
        if let Some(publication)=&snapshot_publication{
            let memory=store.budget.borrow().limits.memory_bytes;
            crate::canonical_catalog::refresh_snapshot_closures(&mut store,&mut manifest,publication.replacements,memory)?;
        }
        crate::canonical_catalog::refresh_changed_closures(&mut store,&mut manifest,&replacements,previous_profile)?;drop(store);
        let epoch=self.source.reader.manifest().signatures.iter().map(|signature|signature.scope.epoch).max().unwrap_or(0);
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: retained owner signing capability")?;
        let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,epoch),key,budget)?;
        crate::native_storage::authorize(&signed,&self.trust,budget)?;let revision=crate::native_storage::revision(&signed.manifest,budget)?;
        let admission=json!({"protocol":"asterion.canonical-maintenance/1","namespace":namespace.to_string(),"baseline":expected,"candidate":revision.to_string(),
            "actionDigest":operative::digest("canonical-owner-action",action)?,"writes":writes,"canonicalReceipt":receipt,
            "identityChecks":"external-and-internal","referentialIntegrityChecked":true,"publication":"guarded-native-head","empiricalReleaseVerified":false});
        let joint_candidate=self.publication.as_ref().filter(|state|state.coherence.is_some()).map(|publication|{
            let common=publication.coherence.as_ref().unwrap_or(&Value::Null);
            let roots=signed.manifest.required_roots(true).into_iter().map(|root|root.to_string()).collect::<BTreeSet<_>>();
            json!({"status":"awaiting-joint-publication","namespace":namespace.to_string(),"revision":expected,"candidateRevision":revision.to_string(),"published":false,
                "canonicalMaintenance":receipt,"canonicalAdmission":admission,
                "answer":{"text":"The canonical change is retained with its exact allocation and indexes; the common publication decision is required."},
                "proposalFragment":{"parent":publication.vector,"heads":{(namespace.to_string()):revision.to_string()},"writes":{(namespace.to_string()):writes},
                    "retention_roots":roots,"coordinator":common["coordinator"],"baselineCommonDecision":common["commonDecisionDigest"],
                    "baselineHeads":common["heads"],"participant":publication.participant,"canonicalMaintenanceAdmission":admission}})
        });
        budget.charge(writer.directory_resident_bytes()?.checked_mul(4).and_then(|work|work.checked_add(65536)).ok_or("E_LIMIT: canonical locator publication work")?,0)?;
        let checking_memory=budget.limits.memory_bytes;
        crate::native_storage::commit_in_workspace(&mut writer,signed,&self.trust,budget,checking_memory,u64::MAX)?;drop(writer);drop(writer_memory);
        if let Some(candidate)=joint_candidate{budget.output(&candidate)?;return Ok(candidate);}
        if let Some(publication)=&mut self.publication{
            let mut files=self.dependency_paths.clone();files.insert(namespace.to_string(),self.path.clone());
            publication.vector=crate::native_transactions::publish_local_bounded(&operative::transactions::Journal::open(&publication.journal)?,
                &publication.participant,publication.vector.clone(),&namespace.to_string(),&revision.to_string(),files,self.trust.as_ref().clone(),key,writes,budget)?;
        }
        self.pinned_sources.insert((namespace.to_string(),expected.to_owned()),self.source.reader.clone());
        let opened=match memory::open_reader(&self.path,Some(&revision.to_string()),false,&self.trust,0,budget){
            Ok(opened)=>opened,
            Err(error)=>return Ok(json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,
                "canonicalMaintenance":receipt,"canonicalAdmission":admission,"sessionState":"reopen-required","inspectionError":error.to_string(),
                "answer":{"text":"The canonical change is committed. A fresh session is required to inspect its new revision."}})),
        };
        opened.inherit_semantic_admission(&self.source.reader)?;
        if opened.resident_bytes()?.checked_add(self.resident_bytes()?).and_then(|bytes|bytes.checked_add(self.external_memory.load(Ordering::Acquire)))
            .is_none_or(|bytes|bytes>self.host_limits.memory_bytes){
            return Ok(json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,
                "canonicalMaintenance":receipt,"canonicalAdmission":admission,"sessionState":"reopen-required",
                "answer":{"text":"The canonical change is committed. Reopen this bounded session to inspect its new revision."}}));
        }
        self.source=PackageSnapshot::new(Arc::new(opened));
        self.scene_cache=Default::default();self.media_cache=Default::default();
        if !action["operation"].as_str().is_some_and(|operation|operation.starts_with("external")){self.view_state["selected"]=Value::Null;}
        if receipt["complete"]==true&&receipt["state"]=="external-snapshot-published"{self.view_state["canonicalExternalHead"]=receipt["source"]["taxonomyRevision"].clone();}
        self.resolved.clear();self.staged.clear();self.continuations.lock().map_err(|_|"E_INTERNAL: canonical continuation invalidation")?.clear();
        self.leases.lock().map_err(|_|"E_INTERNAL: canonical lease invalidation")?.invalidate_handles()?;
        let result=json!({"status":"committed","namespace":namespace.to_string(),"revision":revision.to_string(),"published":true,
            "canonicalMaintenance":receipt,"canonicalAdmission":admission,"budget":budget.receipt(),
            "answer":{"text":format!("{} {}: {}",receipt["state"].as_str().unwrap_or("Updated"),receipt["canonicalId"].as_str().unwrap_or(""),action["intent"].as_str().unwrap_or(""))}});
        budget.output(&result)?;Ok(result)
    }

    /// Separate legacy interoperability only. This is not a native owner
    /// edit route or a public RPC; explicit research/collection paths already
    /// validated the exact owner effect and durable host preflight.
    pub(in crate::native_session) fn prepare_legacy_external_action(&self,expected:&str,action:&Value,b:&mut Budget<'_>)->Result<Value>{
        if self.embedded_library.is_some()||self.output_only||!self.edit||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7))||self.source.revision()!=expected{
            return Err("E_PERMISSION: exact non-embedded legacy effect scope".into());
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 profile record")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        let external=&taxonomy["externalAuthority"];
        if external["contract"]!="asterion.nexus-corpus/1"||external["mode"]!="external-authority"||external["completeSnapshot"]!=true{
            return Err("E_INCOMPLETE: an external canonical mirror requires a complete admitted source snapshot".into());
        }
        let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority"))
            .ok_or("E_PERMISSION: the opening host has not granted canonical authority writeback")?;
        require_legacy_mirror_scope(taxonomy,host,self.source.namespace())?;
        if host["snapshotGrant"]!=true||!taxonomy["externalPending"].is_null(){
            return Err("E_PERMISSION: complete separately authorized legacy reconciliation is required".into());
        }
        if host["writebackGrant"]!=true||self.view_state["canonicalExternalHead"].as_str().is_some_and(|head|external["revision"]!=head){
            return Err("E_STALE: refresh the authoritative canonical snapshot before another canonical action".into());
        }
        for field in ["canonicalAuthority","authorityEpoch","providerPackage","providerSigner"]{
            if operative::field(external,field)?.is_empty()||host[field]!=external[field]{return Err("E_AUTHORITY: canonical mirror and actual opening host owner binding disagree".into());}
        }
        decode_hex::<32>(operative::field(external,"providerSigner")?)?;
        let mut arguments=action.clone();
        // Local semantic IDs and prospective counters have no authority over
        // the partner's canonical allocator. Preserve only resolved canonical
        // meanings, names, aliases, relationships and the owner's actual intent.
        for field in ["allocatedId","expectedHighWater","object","expectedEntryDigest"]{
            arguments.as_object_mut().ok_or("E_TYPE: actual resolved canonical operation")?.remove(field);
        }
        let operation=if action["associationOnly"]==true{
            if action["operation"]!="update"||action["canonicalNamespace"]!="CH"||
                action["changes"].as_object().is_none_or(|fields|fields.len()!=3||fields.keys().any(|k|!matches!(k.as_str(),"character"|"associationStatus"|"maintenance")))||
                action["changes"]["associationStatus"]!="associated"||!action["changes"]["character"].is_object(){
                return Err("E_PERMISSION: exact association-only authority cannot change canonical facts".into());
            }
            "associate-character-knowledge"
        }else{match operative::field(action,"operation")?{"add"=>"add-entity","update"=>"update-entity","retire"=>"retire-entity",_=>return Err("E_PERMISSION: external canonical effect".into())}};
        let bound=json!({"authority":external,"nativeNamespace":self.source.namespace(),"nativeRevision":expected,"action":arguments});
        let mutation=json!({"idempotencyKey":operative::digest("external-canonical-action/1",&bound)?,
            "canonicalAuthority":external["canonicalAuthority"],"authorityEpoch":external["authorityEpoch"],"expectedRevision":external["revision"],
            "ownerContext":action["contextId"],"operations":[{"operation":operation,"arguments":arguments,"allocateLocally":false}]});
        let result=json!({"status":"external-canonical-required","namespace":self.source.namespace(),"revision":expected,"published":false,
            "externalCanonical":{"contract":"asterion.nexus-corpus/1","providerPackage":external["providerPackage"],"providerSigner":external["providerSigner"],"mutation":mutation},
            "canonicalAuthority":"external-only","answer":{"text":"The resolved canonical operation is ready for its authoritative transaction."}});
        b.output(&result)?;Ok(result)
    }

    pub(super) fn external_canonical_observed(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority")).ok_or("E_PERMISSION: canonical writeback host")?;
        if self.embedded_library.is_some()||self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7))||
            !self.edit||host["writebackGrant"]!=true||q["canonicalAuthority"]!=host["canonicalAuthority"]||q["authorityEpoch"]!=host["authorityEpoch"]{
            return Err("E_PERMISSION: exact configured legacy mirror observer required".into());
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 profile record")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        require_legacy_mirror_scope(taxonomy,host,self.source.namespace())?;
        if taxonomy["externalAuthority"].is_null(){return Err("E_PERMISSION: no signed legacy mirror is admitted for this observation".into());}
        let revision=operative::field(q,"revision")?;if revision.is_empty(){return Err("E_TYPE: actual external canonical revision".into());}
        b.charge(1,0)?;self.view_state["canonicalExternalHead"]=json!(revision);self.resolved.clear();self.staged.clear();
        Ok(json!({"canonicalExternalHead":revision,"localCanonicalWrite":false,"snapshotRefreshRequired":true,
            "historicalSnapshotRetained":true,"currentConsistency":"reconciliation-pending"}))
    }
}

#[cfg(test)]mod future_legacy_scope{
    use super::*;
    #[test]fn ordinary_native_and_legacy_mirror_publication_authorities_never_overlap(){
        let host=json!({"purpose":"legacy-canonical-interoperability","namespace":"mirror","canonicalAuthority":"legacy-a",
            "authorityEpoch":"epoch","providerPackage":"partner","providerSigner":"signer"});
        let empty=json!({"candidateObjects":{"count":0}});
        assert!(require_legacy_mirror_scope(&empty,&host,"native").is_err());
        assert!(require_legacy_mirror_scope(&empty,&host,"mirror").is_ok());
        let populated=json!({"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},"candidateObjects":{"count":0}});
        assert!(require_legacy_mirror_scope(&populated,&host,"mirror").is_err());
        let native=json!({"nativeMigration":{"mode":"local-k07"}});
        assert!(require_legacy_mirror_scope(&native,&host,"mirror").is_err());
        assert!(crate::canonical_catalog::require_mutable_native_view(&native).is_ok());
        let mut mirror=json!({"externalAuthority":{"mode":"external-authority","contract":"asterion.nexus-corpus/1","completeSnapshot":true,
            "canonicalAuthority":"legacy-a","authorityEpoch":"epoch","providerPackage":"partner","providerSigner":"signer"}});
        assert!(require_legacy_mirror_scope(&mirror,&host,"mirror").is_ok());
        assert!(crate::canonical_catalog::require_mutable_native_view(&mirror).is_err());
        assert!(crate::canonical_catalog::require_local_association_authority(&mirror).is_err());
        mirror["externalAuthority"]["providerSigner"]=json!("substitution");
        assert!(require_legacy_mirror_scope(&mirror,&host,"mirror").is_err());
    }
}
