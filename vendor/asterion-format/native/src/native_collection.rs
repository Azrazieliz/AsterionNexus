//! Phone-native population construction over actual K07 entries. The bounded
//! task journal indexes work and original-source capabilities, not a second
//! library or taxonomy. Each entry uses the same independent E09 constructor,
//! frozen reviewer, canonical publication and owned K07 reconciliation path.
use super::*;
use operative::tasks::{self,Admission,TaskSpec,Checkpoint,StageCall,StageOutcome,StageStatus,Journal,Policy,Resources};
use ed25519_dalek::Signer;
use fs2::FileExt;

#[path="native_collection_source.rs"]mod source;
#[path="native_collection_runner.rs"]mod runner;
#[path="native_collection_external.rs"]mod external;
#[path="native_collection_action.rs"]mod action;

fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}
fn sign(key:&ed25519_dalek::SigningKey,domain:&str,body:&Value,b:&mut Budget<'_>)->Result<Value>{
    let size=crate::native_program::value_bytes(body,b.limits.memory_bytes,0)?;b.charge(size.checked_mul(4).and_then(|n|n.checked_add(6_400_000)).ok_or("E_LIMIT: collection authority work")?,0)?;
    let digest=operative::digest(domain,body)?;Ok(json!({"body":body,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}}))
}
fn verify(envelope:&Value,owner:&str,domain:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Value>{
    Ok(verify_ref(envelope,owner,domain,trust,b)?.clone())
}
fn verify_ref<'a>(envelope:&'a Value,owner:&str,domain:&str,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<&'a Value>{
    let size=crate::native_program::value_bytes(envelope,b.limits.memory_bytes,0)?;b.charge(size.checked_mul(4).and_then(|n|n.checked_add(6_400_000)).ok_or("E_LIMIT: collection authority admission")?,0)?;
    verify_statement(trust,owner,domain,&envelope["body"],&envelope["proof"])?;Ok(&envelope["body"])
}
fn integer(configuration:&Value,key:&str)->Result<u64>{configuration[key].as_u64().filter(|value|*value>0&&*value<=i64::MAX as u64).ok_or_else(||format!("E_RESOURCE: positive bounded collection {key}").into())}
// Only a native recheck at dynamic collection start or its signed journal
// replay supplies this binding. An opening grant cannot supply it itself.
fn research_taxonomy_bound(configuration:&Value,body:&Value)->bool{
    let source=&body["taxonomy"];let target=&configuration["taxonomy"];
    if source["namespace"]!=target["namespace"]{return false;}
    if source["revision"]==target["revision"]{return true;}
    let receipt=&configuration["approvedResearchContinuity"];
    body["localRosterDigest"].as_str().is_some()&&body["run"].as_str().is_some()&&
        configuration["approvedResearchRun"]==body["run"]&&receipt["run"]==body["run"]&&
        receipt["submission"]==body["submission"]&&receipt["from"]==source["revision"]&&
        receipt["to"]==target["revision"]&&receipt["localRosterDigest"]==body["localRosterDigest"]
}
fn source_entry(row:&Value)->Result<Value>{
    let mut entry=row.clone();let fields=entry.as_object_mut().ok_or("E_TYPE: actual canonical Character entry")?;fields.remove("object");fields.remove("entryDigest");Ok(entry)
}
fn construction_facts(row:&Value)->Result<Value>{
    let mut entry=source_entry(row)?;
    // Maintenance and association bookkeeping do not change canonical facts.
    // Every actual identity, correction, approved selection, transformation,
    // alias, relationship and original evidence remains bound. K01-derived
    // recognition postings cannot feed the next construction of their source.
    for key in ["revision","character","associationStatus","maintenance","attributes"]{entry.as_object_mut().ok_or("E_TYPE: canonical fact projection")?.remove(key);}
    // Preserve all actual external canonical facts but do not rebuild an
    // unchanged Character after its own independently admitted association.
    // The full signed source revision is still frozen separately in the job.
    if entry["sourceRecord"]["canonicalNamespace"]=="CH"&&entry["sourceProvenance"]["source"]["contract"]=="asterion.nexus-corpus/1"{
        entry["sourceRecord"]=external::external_facts(&entry)?;
        let source=&entry["sourceProvenance"]["source"];
        entry["sourceProvenance"]=json!({"source":{"contract":source["contract"],"providerPackage":source["providerPackage"],
            "providerSigner":source["providerSigner"],"canonicalAuthority":source["canonicalAuthority"],"authorityEpoch":source["authorityEpoch"]}});
    }
    Ok(entry)
}
fn trust_value(trust:&TrustedKeys)->Value{json!({"trustedKeys":trust.keys.iter().map(|(owner,keys)|(owner.to_string(),keys.iter().map(|key|hex(key)).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>(),
    "revokedKeys":trust.revoked.iter().map(|key|hex(key)).collect::<Vec<_>>(),"minimumEpochs":trust.minimum_epoch.iter().map(|(owner,epoch)|(owner.to_string(),*epoch)).collect::<BTreeMap<_,_>>()})}
fn settle(local:&Budget<'_>,outer:&mut Budget<'_>,shared_reads:bool)->Result<()>{
    let output=outer.output_bytes.checked_add(local.output_bytes).filter(|used|*used<=outer.limits.output_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: accumulated collection retained output")?;
    let branches=outer.branches.checked_add(local.branches).filter(|used|*used<=outer.limits.branches)
        .ok_or("E_RESOURCE_EXHAUSTED: accumulated collection branches")?;
    outer.record_observed(local.work,local.read_bytes,shared_reads)?;
    outer.output_bytes=output;outer.branches=branches;Ok(())
}

/// An embedded research permission belongs to an exact migrated writer,
/// not every file sharing that namespace. Recheck each effective K07 open:
/// an already open E09 pane must not outlive a stop-and-restore cycle.
/// The research intent, owner signature, reviewed aliases and per-operation
/// head CAS are independent checks; this receipt grants none of them.
fn require_research_writer(runtime:&Value,taxonomy:&Value,owned:&Value)->Result<()>{
    let writer=&owned["nativeMigration"];
    let review=&writer["installedReview"];
    let grant=&runtime["canonicalWriteScope"];
    if grant.is_null()&&review.is_null(){return Ok(());}
    let research=&runtime["research"];
    let selected=&research["taxonomy"];
    if writer["mode"]!="local-k07"||writer["legacyWritesEnabled"]!=false||
        review["schema"]!="asterion.k07-verified-transfer/1"||review["freezeReceipt"]!=writer["freezeReceipt"]||
        grant["schema"]!="nexus-k07-research-writer/1"||grant["namespace"]!=taxonomy["namespace"]||
        grant["baseline"]!=writer["preMigrationRevision"]||grant["reviewDigest"]!=review["reviewDigest"]||
        grant["reviewer"]!=review["issuer"]||grant["freezeReceipt"]!=writer["freezeReceipt"]||
        grant["reconciliation"]!=writer["lastRecovery"]["reconciliationReceipt"]||
        grant["researchRevision"]!=selected["revision"]||research["ownerSubmissionGrant"]!=true||
        research["canonicalAdmissionGrant"]!=true||
        ["namespace","path","signingKeyFile"].iter().any(|key|selected[*key]!=taxonomy[*key]){
        return Err("E_AUTHORITY: research admission needs this live reviewed K07 writer and exact opening grant".into());
    }
    Ok(())
}

impl NativeSession{
    fn collection_configuration(&self)->Result<Value>{
        let configuration=self.task_runtime.as_ref().and_then(|runtime|runtime.get("collection")).ok_or("E_PERMISSION: no opening host native collection grant")?;
        if !self.compute||!self.edit||self.signing.is_none()||self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||
            ["executionAuthorized","collectionGrant","constructionGrant","publicationGrant","associationGrant"].iter().any(|key|configuration[*key]!=true){
            return Err("E_PERMISSION: actual E09 execution and separately granted collection construction/publication/association required".into());
        }
        let _:Policy=serde_json::from_value(configuration["schedulerPolicy"].clone())?;let resources:Resources=serde_json::from_value(configuration["stageResources"].clone())?;
        let policy:Policy=serde_json::from_value(configuration["schedulerPolicy"].clone())?;
        if !resources.within(&policy.capacity)||integer(configuration,"pageSize")?>u64::from(policy.queue_scan)||integer(configuration,"maximumActiveItems")?>policy.max_tasks{
            return Err("E_RESOURCE: collection stages/pages must fit the actual scheduler capacity".into());
        }
        for key in ["maximumWorkingBytes","maximumPublishedBytes","maximumRetries"]{integer(configuration,key)?;}
        for key in ["journal","workRoot","targetRoot","keyRoot","operation","creatorSigningKeyFile","completeObligation"]{operative::field(configuration,key)?;}
        let taxonomy=&configuration["taxonomy"];NamespaceId::from_str(operative::field(taxonomy,"namespace")?)?;Digest::from_str(operative::field(taxonomy,"revision")?)?;
        SemanticId::from_str(operative::field(taxonomy,"object")?)?;operative::field(taxonomy,"path")?;operative::field(taxonomy,"signingKeyFile")?;
        if configuration["obligations"].as_array().is_none_or(Vec::is_empty)||!configuration["objectiveDefaults"].is_object()||configuration.get("seed").is_none(){
            return Err("E_PERMISSION: native population needs frozen construction goals, obligation set and random seed".into());
        }
        if configuration["obligations"].as_array().is_none_or(|rows|!rows.contains(&configuration["completeObligation"]))||configuration.get("associationRetention").is_none(){
            return Err("E_PERMISSION: the actual independent population completeness obligation and association retention must be frozen before work begins".into());
        }
        let creator=self.task_runtime.as_ref().and_then(|runtime|runtime.get("creator")).ok_or("E_PERMISSION: actual native Creator provider and frozen reviewer grant")?;
        if creator["executionAuthorized"]!=true||creator["constructionGrant"]!=true{return Err("E_PERMISSION: collection cannot grant its own Creator execution".into());}
        let mut configuration=configuration.clone();
        configuration.as_object_mut().ok_or("E_TYPE: host collection scope")?.remove("linkedResearchRenewal");
        configuration.as_object_mut().ok_or("E_TYPE: host collection scope")?.remove("approvedResearchContinuity");
        configuration["creator"]=creator.clone();
        configuration["creator"]["targets"]=json!({});configuration["creator"]["evidence"]=json!({});configuration["creator"]["journal"]=configuration["workRoot"].clone();
        Ok(configuration)
    }
    fn collection_scope(&self,configuration:&Value)->Result<String>{
        let mut stable=configuration.clone();for key in ["evidenceHandoff","targetHandoff","researchConstructionRenewal","linkedResearchRenewal"]{stable.as_object_mut().ok_or("E_TYPE: host collection scope")?.remove(key);}
        operative::digest("native-collection-scope",&json!({"producer":self.source.namespace(),"revision":self.source.revision(),"configuration":stable}))
    }
    pub(super) fn collection_taxonomy(&self,configuration:&Value,revision:Option<&str>,write:bool,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation)>{
        let taxonomy=&configuration["taxonomy"];let mut options=trust_value(&self.trust);
        options["compute"]=json!(true);options["edit"]=json!(write);options["observedTime"]=json!(self.now);options["caller"]=json!("asterion-native-collection");
        if let Some(revision)=revision{options["revision"]=json!(revision);}
        if write{options["signingKeyFile"]=taxonomy["signingKeyFile"].clone();}
        // A collection or research job must not create an external grant.
        // Forward only the already trusted opening host's canonical capability
        // to the exact K07 mirror opened for this authorized write.
        if write&&self.embedded_library.is_none(){
            if let Some(runtime)=self.task_runtime.as_ref(){
                if let Some(authority)=runtime.get("canonicalAuthority").filter(|v|!v.is_null()){
                    options["taskRuntime"]=json!({"journal":runtime["journal"],"worker":runtime["worker"],
                        "resources":runtime["resources"],"canonicalAuthority":authority});
                }
            }
        }
        let memory=self.available_memory()?.min(b.limits.memory_bytes)/3;let _reserved=self.reserve_external(memory)?;
        let mut limits=b.limits.clone();limits.memory_bytes=memory;options["budget"]=serde_json::to_value(limits)?;
        let saved=b.limits.memory_bytes;b.limits.memory_bytes=memory;let opened=NativeSession::open_metered(Path::new(operative::field(taxonomy,"path")?),&options,b);b.limits.memory_bytes=saved;
        let session=opened?;
        if session.source.namespace()!=operative::field(taxonomy,"namespace")?||session.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7))||
            revision.is_some_and(|revision|session.source.revision()!=revision){return Err("E_AUTHORITY: actual canonical collection source is not the exact granted K07 revision".into());}
        let profile=session.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
        if taxonomy.get("object").is_some_and(|id|!id.is_null()&&*id!=profile.to_string()){
            return Err("E_AUTHORITY: signed K07 profile differs from the opening taxonomy object".into());
        }
        let root=session.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual K07 source scope")?;
        let owned=&root["payload"]["data"]["taxonomy"];
        if write{
            if let Some(runtime)=self.task_runtime.as_ref().filter(|v|v["research"].is_object()||!v["canonicalWriteScope"].is_null()){
                require_research_writer(runtime,taxonomy,owned)?;
            }
        }
        if !owned["externalAuthority"].is_null(){
            if configuration["externalAssociationGrant"]!=true&&configuration["legacyCanonicalInteropGrant"]!=true{
                return Err("E_PERMISSION: a standard native K07 workflow cannot target a legacy mirror".into());
            }
            let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority"))
                .ok_or("E_PERMISSION: exact legacy collection scope")?;
            super::canonical_session::require_legacy_mirror_scope(owned,host,session.source.namespace())?;
        }else{
            crate::canonical_catalog::require_local_association_authority(owned)?;
        }
        Ok((session,_reserved))
    }
    fn collection_profile_operation(session:&NativeSession,profile:&str,name:&str,b:&mut Budget<'_>)->Result<String>{
        let row=session.source.record("objects",profile,b)?.ok_or("E_INCOMPLETE: actual canonical taxonomy profile")?;
        let id=operative::field(&row["payload"]["operations"],name)?;
        let export=session.source.reader.manifest().manifest.exports.iter().find(|(_,export)|export.object.to_string()==id).map(|(name,_)|name.clone())
            .ok_or("E_INCOMPLETE: actual taxonomy does not export its owned collection mechanism")?;
        Ok(export)
    }
    fn collection_authorize(&self,configuration:&Value,run:&Value,b:&mut Budget<'_>)->Result<Value>{
        let body=verify(&run["authorization"],self.source.namespace(),"native-collection-authority",&self.trust,b)?;
        if body["run"]!=run["id"]||body["scope"]!=self.collection_scope(configuration)?||body["scope"]!=run["scope"]||
            body["producer"]!=self.source.namespace()||body["producerRevision"]!=self.source.revision(){
            return Err("E_REBASE_REQUIRED: durable collection source/host authority differs from the opening scope".into());
        }Ok(body)
    }
    fn restore_research_collection_scope(&self,configuration:&mut Value,run:&Value,id:&str,b:&mut Budget<'_>)->Result<()> {
        // Only the signed existing collection run can select a retained
        // dynamic roster; current UI state and the latest research run cannot.
        if run["authorization"]["body"]["approvedResearchRun"].is_null(){return Ok(());}
        let body=verify(&run["authorization"],self.source.namespace(),"native-collection-authority",&self.trust,b)?;
        let research=operative::field(&body,"approvedResearchRun")?;
        if body["schema"]!="asterion.native-collection/1"||body["run"]!=id||body["scope"]!=run["scope"]||
            body["producer"]!=self.source.namespace()||body["producerRevision"]!=self.source.revision()||
            !configuration["approvedResearch"].is_null()||body["approvedResearch"]["run"]!=research||
            !body["approvedResearchProof"].is_object(){
            return Err("E_AUTHORITY: signed collection does not reopen the exact admitted research roster".into());
        }
        configuration["approvedResearchRun"]=json!(research);
        configuration["approvedResearch"]=json!({"body":body["approvedResearch"],"proof":body["approvedResearchProof"]});
        if !body["approvedResearchContinuity"].is_null(){
            configuration["approvedResearchContinuity"]=body["approvedResearchContinuity"].clone();
        }
        if !research_taxonomy_bound(configuration,&body["approvedResearch"]){
            return Err("E_REBASE_REQUIRED: signed research continuation does not bind this K07 selection".into());
        }
        // Existing explicitly refreshed opening rights may supersede this
        // snapshot only through the ordinary exact-queue renewal verifier.
        if configuration["researchConstructionRenewal"].is_null(){
            configuration["researchConstructionRenewal"]=body["initialResearchRenewal"].clone();
            configuration["linkedResearchRenewal"]=json!(true);
        }
        Ok(())
    }
    pub(super) fn collection(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"run"|"identity"|"after"|"limit"|"worker"|"keys"|"budget"|"expected"|"consumerRevision"|"task"|"proof"|"receipt"|"researchRun"|"expectedResearchSubmission"))){
            return Err("E_PERMISSION: native collection selects granted work, never host paths, keys, corpus endpoints or canonical facts".into());
        }
        let mut configuration=self.collection_configuration()?;let policy:Policy=serde_json::from_value(configuration["schedulerPolicy"].clone())?;
        let _journal_memory=self.reserve_external(8<<20)?;
        let mut journal=Journal::open(operative::field(&configuration,"journal")?,policy.clone(),true,b)?;journal.collection_schema(b)?;
        let operation=operative::field(q,"operation")?;
        if q.get("researchRun").is_some()&&operation!="start"{
            return Err("E_PERMISSION: a research run selects the frozen roster at collection start only".into());
        }
        if operation=="handoffEvidence"{return self.collection_handoff(&configuration,&mut journal,q,b,&cancel);}
        if operation=="handoffTargets"{return self.collection_handoff_targets(&configuration,&mut journal,q,b);}
        let id=operative::field(q,"run")?;
        let selected_research=if q.get("researchRun").is_some(){Some(operative::field(q,"researchRun")?)}else{None};
        let expected_submission=if q.get("expectedResearchSubmission").is_some(){
            if selected_research.is_none()||operation!="start"{return Err("E_PERMISSION: a submission pin selects one retained research roster at collection start only".into());}
            let digest=operative::field(q,"expectedResearchSubmission")?;Digest::from_str(digest)?;Some(digest)
        }else{None};
        let existing=if selected_research.is_some(){journal.collection_existing_run(id,b)?}else{None};
        let mut run=if let Some(existing)=existing{
            self.restore_research_collection_scope(&mut configuration,&existing,id,b)?;
            if configuration["approvedResearchRun"].as_str()!=selected_research{
                return Err("E_CONFLICT: collection identity already names another authorized research roster".into());
            }
            if expected_submission.is_some_and(|pin|configuration["approvedResearch"]["body"]["submission"]!=pin){
                return Err("E_CONFLICT: retained collection belongs to another approved submission".into());
            }
            existing
        }else if operation=="start"{
            if let Some(selected)=selected_research{
                if !configuration["approvedResearch"].is_null(){
                    return Err("E_PERMISSION: an opening-pinned roster cannot be replaced by a selected research run".into());
                }
                let(queue,renewal)=self.retained_research_collection_envelopes(selected,b)?;
                configuration["approvedResearchRun"]=json!(selected);configuration["approvedResearch"]=queue;
                if configuration["researchConstructionRenewal"].is_null(){configuration["researchConstructionRenewal"]=renewal;}
            }
            let pin=if selected_research.is_some(){None}else{configuration["taxonomy"]["revision"].as_str()};
            let(taxonomy,_memory)=self.collection_taxonomy(&configuration,pin,false,b)?;
            if selected_research.is_some()&&configuration["taxonomy"]["revision"]!=taxonomy.source.revision(){
                return Err("E_REBASE_REQUIRED: authorize the actual current K07 revision separately before preparing this roster".into());
            }
            let operation=Self::collection_profile_operation(&taxonomy,operative::field(&configuration["taxonomy"],"object")?,"taxonomy.collection-page",b)?;
            let approved=if let Some(queue)=configuration.get("approvedResearch").filter(|v|!v.is_null()){
                let body=verify(queue,self.source.namespace(),"native-research-construction-queue",&self.trust,b)?;
                if body["protocol"]!="asterion.research-approved-construction/1"||body["producer"]!=self.source.namespace()||
                    body["revision"]!=self.source.revision()||body["ownerAuthorized"]!=true||
                    body["taxonomy"]["namespace"]!=configuration["taxonomy"]["namespace"]{
                    return Err("E_PERMISSION: approved collection subset must bind exact E09 and current K07 authority".into());
                }
                let ids=body["identities"].as_array().filter(|v|v.len()as u64<=policy.max_tasks&&v.len()<=4096).ok_or("E_RESOURCE: approved roster extent")?;
                if expected_submission.is_some_and(|pin|body["submission"]!=pin){
                    return Err("E_CONFLICT: admitted roster differs from the selected approved submission".into());
                }
                if selected_research.is_some()&&ids.is_empty(){return Err("E_UNAVAILABLE: no approved Character in this research run".into());}
                let mut unique=BTreeSet::new();for id in ids{let id=id.as_str().ok_or("E_IDENTITY: approved CH")?;if !unique.insert(id.to_owned()){return Err("E_IDENTITY: duplicate approved CH".into());}}
                if body["taxonomy"]["revision"]!=configuration["taxonomy"]["revision"]{
                    // The host must already authorize the actual current K07
                    // above. Never transplant an old grant, a mirror effect,
                    // a statically supplied queue or a pre-witness queue.
                    let selected=selected_research.ok_or("E_PERMISSION: opening-pinned roster requires its exact K07 revision")?;
                    let expected=body["localRosterDigest"].as_str().ok_or("E_REBASE_REQUIRED: no signed local roster continuity proof")?;
                    Digest::from_str(expected)?;
                    let actual=taxonomy.local_research_roster_digest(operative::field(&body,"series")?,&unique,None,b)?;
                    if body["run"]!=selected||actual!=expected{
                        return Err("E_REBASE_REQUIRED: selected Series, Character, or K07 authority changed after approval".into());
                    }
                    configuration["approvedResearchContinuity"]=json!({"run":selected,"submission":body["submission"],
                        "from":body["taxonomy"]["revision"],"to":taxonomy.source.revision(),"localRosterDigest":actual});
                }
                if !research_taxonomy_bound(&configuration,&body){
                    return Err("E_PERMISSION: actual approved roster is not bound to the granted K07".into());
                }
                body
            }else{Value::Null};
            let scope=self.collection_scope(&configuration)?;
            let mut body=json!({"schema":"asterion.native-collection/1","run":id,"scope":scope,"producer":self.source.namespace(),"producerRevision":self.source.revision(),
                "taxonomy":configuration["taxonomy"],"pageOperation":operation,"approvedResearch":approved,
                "canonicalIdentityAuthority":"actual-K07","claimsCanonicalCompleteness":false});
            if let Some(selected)=selected_research{
                body["approvedResearchRun"]=json!(selected);
                body["approvedResearchProof"]=configuration["approvedResearch"]["proof"].clone();
                if !configuration["approvedResearchContinuity"].is_null(){
                    body["approvedResearchContinuity"]=configuration["approvedResearchContinuity"].clone();
                }
                body["initialResearchRenewal"]=configuration["researchConstructionRenewal"].clone();
            }
            let authorization=sign(self.signing.as_ref().ok_or("E_AUTHORITY: native collection journal owner")?,"native-collection-authority",&body,b)?;
            journal.collection_start(id,&scope,&authorization,b)?
        }else{
            let run=journal.collection_run(id,b)?;
            self.restore_research_collection_scope(&mut configuration,&run,id,b)?;
            run
        };
        let authority=self.collection_authorize(&configuration,&run,b)?;
        match operation{
            "start"|"inspect"=>{},
            "externalAssociationPreflight"|"externalAssociationReceiptDigest"|"externalAssociationHandoff"=>return self.collection_external_handoff(&configuration,&mut journal,&run,q,b),
            "externalAssociationRebaseRequirements"|"externalAssociationRebase"=>return self.collection_external_rebase(&configuration,&mut journal,&run,q,b),
            "enumerate"=>{self.collection_enumerate(&configuration,&authority,&mut journal,&run,b,&cancel)?;run=journal.collection_run(id,b)?;},
            "advance"=>{if run["status"]!="active"{return Err("E_STATE: paused/cancelled native collection cannot advance".into());}
                return self.collection_advance(&configuration,&authority,&mut journal,&run,q,b,&cancel);},
            "list"=>{let page=journal.collection_items(id,q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(16))?,b)?;
                let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"entries":page["entries"].as_array().into_iter().flatten().map(|entry|json!({"identity":entry["identity"],"ordinal":entry["ordinal"],"status":entry["status"],
                    "phase":entry["result"]["body"]["phase"],"task":entry["task"],"taskStatus":entry["taskStatus"],"uncertainty":entry["result"]["body"]["uncertainty"],"reason":entry["result"]["body"]["reason"],
                    "associationRebaseRequired":entry["result"]["body"]["associationRebaseRequired"]==true,
                    "inspection":entry["audit"]["body"]})).collect::<Vec<_>>(),"after":page["after"],"complete":page["complete"]});
                b.output(&result)?;result["budget"]=b.receipt();return Ok(result);},
            "pause"|"resume"|"cancel"=>{run=journal.collection_control(id,match operation{"pause"=>"paused","resume"=>"active",_=>"cancelled"},b)?;},
            "renewalRequirements"=>return self.collection_renewal_requirements(&configuration,&mut journal,&run,q,b),
            "renewEntry"=>return self.collection_renew_entry(&configuration,&mut journal,&run,q,b,&cancel),
            "recover"|"retry"=>return self.collection_recover(&configuration,&authority,&mut journal,&run,q,b),
            "inspectEntry"=>return self.collection_inspect_entry(&configuration,&mut journal,&run,q,b,&cancel),
            "sweep"=>return self.collection_sweep(&configuration,&authority,&mut journal,&run,b,&cancel),
            _=>return Err("E_OPERATION: bounded native collection operation".into()),
        }
        let entries=run["entries"].as_u64().ok_or("E_INTEGRITY: actual collection frontier extent")?;
        let inspected=run["enumerated"]==true&&run["sweepVerified"]==entries&&(entries==0||run["sweepAfter"].as_u64().is_some_and(|last|last.checked_add(1)==Some(entries)))&&run["sweepRevision"].is_string();
        let census=journal.collection_census(id,b)?.map(|signed|verify(&signed,self.source.namespace(),"native-collection-census",&self.trust,b)).transpose()?;
        let population_complete=if inspected{
            let(current,_memory)=self.collection_taxonomy(&configuration,None,false,b)?;
            census.as_ref().is_some_and(|body|body["run"]==id&&body["scope"]==run["scope"]&&body["revision"]==run["sweepRevision"]&&
                body["frozenEntries"]==run["entries"]&&body["countMatches"]==true&&body["revision"]==current.source.revision())
        }else{false};
        let mut result=json!({"protocol":"asterion.native-collection/1","run":id,"producer":self.source.namespace(),"producerRevision":self.source.revision(),"status":run["status"],"enumerated":run["enumerated"],"entries":run["entries"],"expected":run["expected"],
            "counts":journal.collection_counts(id,b)?,"taxonomy":{"namespace":configuration["taxonomy"]["namespace"],"revision":configuration["taxonomy"]["revision"]},
            "approvedResearchRun":authority["approvedResearchRun"],
            "approvedResearchSubmission":authority["approvedResearch"]["submission"],
            "approvedResearchIdentities":if population_complete&&authority["approvedResearchRun"].is_string(){
                Some(operative::digest("native-research-construction-identities",&authority["approvedResearch"]["identities"])?)
            }else{None},
            "populationComplete":population_complete&&authority["approvedResearch"].is_null(),"approvedSubsetComplete":population_complete&&!authority["approvedResearch"].is_null(),"sweepRevision":run["sweepRevision"],"census":census,"completionRequires":"independent native admission, current canonical census, and an exact final indexed canonical-fact/association sweep","corpusAccess":"only actual owner-granted original/native evidence; missing Nexus collection interfaces remain pending"});
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    fn collection_enumerate(&self,configuration:&Value,authority:&Value,journal:&mut Journal,run:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if run["enumerated"]==true{return Ok(());}
        let(session,_memory)=self.collection_taxonomy(configuration,configuration["taxonomy"]["revision"].as_str(),false,b)?;
        if !authority["approvedResearch"].is_null(){
            let ids=authority["approvedResearch"]["identities"].as_array().ok_or("E_INTEGRITY: frozen approved CH frontier")?;
            let start=run["entries"].as_u64().ok_or("E_INTEGRITY: approved frontier offset")? as usize;
            if start>ids.len(){return Err("E_INTEGRITY: approved frontier exceeds owner selection".into());}
            let end=start.saturating_add(integer(configuration,"pageSize")? as usize).min(ids.len());
            let mut rows=Vec::new();
            for id in &ids[start..end]{
                b.check()?;
                let result=crate::canonical_catalog::query(&session.source.reader,&json!({"revision":session.source.revision(),
                    "canonicalNamespace":"CH","mode":"get","canonicalId":id}),&session.lease(),session.now,b)?;
                let row=result["entries"].as_array().filter(|a|a.len()==1).and_then(|a|a.first()).ok_or("E_UNAVAILABLE: approved CH no longer in signed K07")?;
                let actual=session.source.record("objects",operative::field(row,"object")?,b)?.ok_or("E_INCOMPLETE: actual approved CH object")?;
                if actual["type"]!="taxonomy:candidate"||actual["payload"]!=source_entry(row)?||row["identity"]!=*id{
                    return Err("E_INTEGRITY: approved CH index and exact canonical object disagree".into());
                }
                rows.push(row.clone());
            }
            let page=json!({"revision":session.source.revision(),"entries":rows,"count":ids.len(),"canonical_order":true,"complete":end==ids.len(),
                "next_cursor":if end==ids.len(){Value::Null}else{json!({"offset":end,"submission":authority["approvedResearch"]["submission"]})}});
            let receipt=sign(self.signing.as_ref().ok_or("E_AUTHORITY: approved population page")?,"native-collection-approved-page",&json!({
                "submission":authority["approvedResearch"]["submission"],"scope":run["scope"],"page":operative::digest("approved-canonical-page",&page)?}),b)?;
            journal.collection_page(operative::field(run,"id")?,operative::field(run,"scope")?,&run["cursor"],&page,&receipt,b)?;return Ok(());
        }
        let result=session.invoke_metered(&json!({"operation":authority["pageOperation"],"revision":session.source.revision(),"inputs":{
            "revision":session.source.revision(),"limit":configuration["pageSize"],"cursor":run["cursor"]},"seed":configuration["seed"]}),b,cancel.clone())?;
        let page=&result["result"];
        if page["revision"]!=configuration["taxonomy"]["revision"]{return Err("E_STALE: actual canonical enumeration revision changed".into());}
        for row in page["entries"].as_array().ok_or("E_TYPE: actual canonical collection page")?{
            let id=operative::field(row,"object")?;let actual=session.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: canonical page target disappeared")?;
            if actual["type"]!="taxonomy:candidate"||actual["payload"]!=source_entry(row)?||SemanticId::from_str(id)?.namespace.to_string()!=session.source.namespace(){
                return Err("E_INTEGRITY: owned collection page must preserve each actual native canonical candidate exactly".into());
            }
        }
        journal.collection_page(operative::field(run,"id")?,operative::field(run,"scope")?,&run["cursor"],page,&result["receipt"],b)?;Ok(())
    }
}

#[cfg(test)]
mod migrated_research_writer_tests{
    use super::*;
    #[test]
    fn writer_approval_is_not_portable_across_recovery_or_standalone_namesakes()->Result<()>{
        let selected=json!({"namespace":"taxonomy","path":"private-working-file","signingKeyFile":"owner","revision":"reviewed"});
        let mut host=json!({"research":{"ownerSubmissionGrant":true,"canonicalAdmissionGrant":true,"taxonomy":selected},
            "canonicalWriteScope":{"schema":"nexus-k07-research-writer/1","namespace":"taxonomy","baseline":"base",
                "reviewDigest":"review","reviewer":"other","freezeReceipt":"freeze","researchRevision":"reviewed"}});
        let mut owned=json!({"nativeMigration":{"mode":"local-k07","legacyWritesEnabled":false,"freezeReceipt":"freeze",
            "preMigrationRevision":"base","installedReview":{"schema":"asterion.k07-verified-transfer/1",
                "freezeReceipt":"freeze","reviewDigest":"review","issuer":"other"}}});
        require_research_writer(&host,&selected,&owned)?;
        assert!(require_research_writer(&host,&selected,&json!({})).is_err());
        let mut wrong=selected.clone();wrong["path"]=json!("unrelated");
        assert!(require_research_writer(&host,&wrong,&owned).is_err());
        owned["nativeMigration"]["lastRecovery"]=json!({"reconciliationReceipt":"new"});
        assert!(require_research_writer(&host,&selected,&owned).is_err());
        host["canonicalWriteScope"]["reconciliation"]=json!("new");
        require_research_writer(&host,&selected,&owned)?;
        host["research"]["canonicalAdmissionGrant"]=json!(false);
        assert!(require_research_writer(&host,&selected,&owned).is_err());
        Ok(())
    }
}
