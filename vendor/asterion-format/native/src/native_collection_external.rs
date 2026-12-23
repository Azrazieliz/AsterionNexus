//! Exact external association after independently admitted native K01 publication.
//! The existing collection work directory is the durable outbox. The partner
//! retains sole canonical authority; its mirrored claim never replaces native
//! verification. No association is complete until the actual signed snapshot
//! binds the terminal receipt and the published Character file.
use super::*;
use super::runner::task_body;
use crate::native_session::learning_cycle::Work;

const INTENT:&str="native-collection-external-association-intent";
const RECEIPT:&str="nexus-collection-association-receipt";
const PREFLIGHT:&str="nexus-collection-association-preflight";
const REBASE:&str="native-collection-association-rebase/1";

fn attempt_file(index:u64,receipt:bool)->String{
    let kind=if receipt{"receipt"}else{"intent"};
    if index==0{format!("association-{kind}.json")}else{format!("association-{kind}-{index}.json")}
}
struct AssociationAttempt{index:u64,envelope:Value,body:Value,receipt:Option<Value>}

fn receipt_is_conflict(receipt:&Value)->bool{receipt["body"]["receipt"]["state"]=="conflict"}
fn same_authority(a:&Value,z:&Value)->bool{
    ["contract","providerPackage","providerSigner"].iter().all(|k|a[*k]==z[*k])&&
    ["canonicalAuthority","authorityEpoch","ownerContext"].iter().all(|k|a["mutation"][*k]==z["mutation"][*k])
}
fn validate_successor(old:&AssociationAttempt,next:&Value,index:u64)->Result<()>{
    let receipt=old.receipt.as_ref().filter(|r|receipt_is_conflict(r)).ok_or("E_STATE: only an authenticated conflict permits a successor association")?;
    if next["attempt"]!=index||next["previousIntent"]!=operative::digest("collection-association-intent-envelope/1",&old.envelope)?||
        next["previousReceipt"]!=operative::digest("collection-association-receipt-envelope/1",receipt)?||
        ["identity","target","maintenance","sourceFacts","issuer","nativeNamespace","entryObject","requestDigest"].iter().any(|k|next[*k]!=old.body[*k])||
        !same_authority(&old.body["externalRequest"],&next["externalRequest"])||
        next["externalRequest"]["mutation"]["expectedRevision"]==old.body["externalRequest"]["mutation"]["expectedRevision"]||
        next["externalRequest"]["mutation"]["idempotencyKey"]==old.body["externalRequest"]["mutation"]["idempotencyKey"]{
        return Err("E_REBASE_REQUIRED: successor must bind exact refused transaction and unchanged facts to a fresh authoritative revision".into());
    }
    Digest::from_str(operative::field(next,"rebaseCheckpoint")?)?;Ok(())
}

fn current_value<'a>(row:&'a Value,external:bool)->&'a Value{
    if external{&row["sourceRecord"]["payload"]}else{row}
}
pub(super) fn associated_target(row:&Value)->&Value{
    if row["sourceRecord"]["payload"]["character"].is_object(){&row["sourceRecord"]["payload"]["character"]}else{&row["character"]}
}
fn read(work:&Work,name:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
    let path=work.root.join(name);
    if !path.exists(){return Ok(None);}
    if !std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PERMISSION: private association journal must be an ordinary file".into());}
    Ok(Some(operative::transactions::read_json_bounded(&path,4<<20,b)?))
}
fn retain(work:&Work,name:&str,value:&Value,b:&mut Budget<'_>)->Result<()>{
    let bytes=operative::canonical(value)?;
    if bytes.len()>4<<20{return Err("E_RESOURCE: association checkpoint extent".into());}
    work.admit_growth(bytes.len()as u64,b)?;
    input_store::retain_output(b,bytes.len()as u64)?;
    operative::durable::create_immutable(&work.root.join(name),&bytes)?;
    operative::durable::sync_directory(&work.root)?;Ok(())
}
fn bind_intent(body:&Value,spec:&TaskSpec,configuration:&Value,owner:&str,revision:&str)->Result<()>{
    let context=task_body(spec);
    if body["protocol"]!="asterion.native-collection-external-association/1"||body["owner"]!=owner||body["baseline"]!=revision||
        body["run"]!=context["run"]||body["scope"]!=context["scope"]||body["task"]!=spec.id||body["identity"]!=context["identity"]||
        body["requestDigest"]!=context["requestDigest"]||body["nativeNamespace"]!=configuration["taxonomy"]["namespace"]||
        body["entryObject"]!=context["entry"]["object"]||body["externalRequest"]["mutation"]["ownerContext"]!=context["requestDigest"]{
        return Err("E_AUTHORITY: retained external association is not the exact independently admitted collection task".into());
    }Ok(())
}
fn receipt_body(intent:&Value,receipt:&Value)->Result<Value>{
    let request=&intent["externalRequest"];let mutation=&request["mutation"];
    let state=operative::field(receipt,"state")?;
    if !matches!(state,"pending"|"committed"|"unchanged"|"conflict"|"rejected")||receipt["idempotencyKey"]!=mutation["idempotencyKey"]{
        return Err("E_INTEGRITY: external association receipt changed exact transaction".into());
    }
    Digest::from_str(operative::field(receipt,"mutationDigest")?)?;
    if matches!(state,"committed"|"unchanged"){
        if receipt["previousRevision"]!=mutation["expectedRevision"]||receipt["atomic"]!=true||
            receipt["duplicateDetectionPerformed"]!=true||receipt["relationshipsResolved"]!=true{
            return Err("E_INTEGRITY: incomplete authoritative association transaction".into());
        }
        let effects=receipt["effects"].as_array().filter(|v|v.len()==1).ok_or("E_INTEGRITY: exact single association effect required")?;
        if effects[0]["canonicalNamespace"]!="CH"||effects[0]["canonicalId"]!=intent["identity"]{
            return Err("E_IDENTITY: external association attempted to allocate or replace another Character identity".into());
        }
        for field in ["revision","receiptId"]{operative::field(receipt,field)?;}
        operative::field(&effects[0],"entryRevision")?;
    }
    Ok(json!({"intentDigest":operative::digest(INTENT,intent)?,"run":intent["run"],"task":intent["task"],
        "identity":intent["identity"],"nativeNamespace":intent["nativeNamespace"],"providerPackage":request["providerPackage"],
        "providerSigner":request["providerSigner"],"canonicalAuthority":mutation["canonicalAuthority"],
        "authorityEpoch":mutation["authorityEpoch"],"receipt":receipt}))
}
pub(super) fn external_facts(row:&Value)->Result<Value>{
    let source=&row["sourceRecord"];
    if source["canonicalNamespace"]!="CH"||!source["payload"].is_object(){return Err("E_INTEGRITY: exact external CH source record missing".into());}
    let mut value=source.clone();
    value.as_object_mut().ok_or("E_TYPE: source record")?.remove("revision");
    let payload=value["payload"].as_object_mut().ok_or("E_TYPE: source payload")?;
    for field in ["character","associationStatus","maintenance","revision"]{payload.remove(field);}
    Ok(value)
}
// A revision-only advance may be reconciled before the first transaction.
// An actual fact or association change is never silently rebased, including
// an update to maintenance evidence by another independently authorized task.
fn association_source_rebase(frozen:&Value,current:&Value)->Result<Value>{
    let facts=external_facts(frozen)?;
    if facts!=external_facts(current)?{
        return Err("E_CONFLICT: actual canonical facts changed since approved construction; native Character retained".into());
    }
    let old=&frozen["sourceRecord"];let now=&current["sourceRecord"];
    for field in ["character","associationStatus","maintenance"]{
        if old["payload"].get(field)!=now["payload"].get(field){
            return Err("E_CONFLICT: actual canonical association changed since approved construction; native Character retained".into());
        }
    }
    let prior=operative::field(old,"revision")?;let current=operative::field(now,"revision")?;
    Ok(json!({"frozenEntryRevision":prior,"currentEntryRevision":current,
        "revisionOnly":prior!=current,"sourceFactsDigest":operative::digest("collection-external-source-facts/1",&facts)?,
        "priorAssociationDigest":operative::digest("collection-external-source-association/1",&json!({
            "character":old["payload"]["character"],"associationStatus":old["payload"]["associationStatus"],"maintenance":old["payload"]["maintenance"]}))?}))
}
impl NativeSession{
    // Every attempt is immutable and owner-signed. A successor links to the
    // exact predecessor envelope and signed conflict receipt; never replace
    // the original outbox or interpret a rejection as a retryable conflict.
    fn collection_association_attempt(&self,work:&Work,spec:&TaskSpec,configuration:&Value,issuer:&str,b:&mut Budget<'_>)->Result<Option<AssociationAttempt>>{
        let mut previous:Option<AssociationAttempt>=None;
        let maximum=integer(configuration,"maximumRetries")?;
        for index in 0..=maximum{
            b.branch()?;
            let Some(envelope)=read(work,&attempt_file(index,false),b)?else{return Ok(previous);};
            let body=verify(&envelope,self.source.namespace(),INTENT,&self.trust,b)?;
            bind_intent(&body,spec,configuration,self.source.namespace(),self.source.revision())?;
            if body["issuer"]!=issuer{return Err("E_AUTHORITY: retained association host changed".into());}
            if let Some(old)=previous.as_ref(){validate_successor(old,&body,index)?;}
            else if body.get("attempt").is_some_and(|v|v!=0)||body.get("previousIntent").is_some()||body.get("previousReceipt").is_some(){
                return Err("E_INTEGRITY: invalid initial association attempt".into());
            }
            let receipt=read(work,&attempt_file(index,true),b)?;
            if let Some(signed)=receipt.as_ref(){
                let observed=verify(signed,issuer,RECEIPT,&self.trust,b)?;
                if observed!=receipt_body(&body,&observed["receipt"])?||observed["receipt"]["state"]=="pending"{
                    return Err("E_INTEGRITY: retained terminal association receipt differs from exact attempt".into());
                }
            }
            previous=Some(AssociationAttempt{index,envelope,body,receipt});
        }
        // The configured retry bound is an existing owner resource policy.
        b.check()?;Ok(previous)
    }
    fn association_intent_body(&self,spec:&TaskSpec,configuration:&Value,taxonomy:&mut NativeSession,
        current:&Value,target:&Value,maintenance:&Value,issuer:&str,b:&mut Budget<'_>)->Result<Value>{
        let context=task_body(spec);
        let source_rebase=association_source_rebase(&context["entry"],&current["payload"])?;
        let prior=current_value(&current["payload"],true);
        if current["type"]!="taxonomy:candidate"||current["payload"]["identity"]!=context["identity"]||
            (!prior["character"].is_null()&&prior["character"]["namespace"]!=target["namespace"]){
            return Err("E_CONFLICT: actual authority entry or independent Character owner changed".into());
        }
        let expected=taxonomy.source.revision().to_owned();
        let action=json!({"operation":"update","canonicalNamespace":"CH","canonicalId":context["identity"],
            "object":context["entry"]["object"],"expectedEntryRevision":current["payload"]["sourceRecord"]["revision"],
            "associationOnly":true,"changes":{"character":target,"associationStatus":"associated","maintenance":maintenance},
            "intent":"Associate this independently admitted native Character without changing canonical facts.",
            "contextId":context["requestDigest"],"evidence":spec.request["evidence"],"retention":configuration["associationRetention"]});
        let effect=taxonomy.prepare_legacy_external_action(&expected,&action,b)?;
        if effect["status"]!="external-canonical-required"||effect["published"]!=false||effect["namespace"]!=configuration["taxonomy"]["namespace"]{
            return Err("E_AUTHORITY: association did not resolve to the actual external authority".into());
        }
        Ok(json!({"protocol":"asterion.native-collection-external-association/1","owner":self.source.namespace(),
            "baseline":self.source.revision(),"run":context["run"],"scope":context["scope"],"task":spec.id,"identity":context["identity"],
            "requestDigest":context["requestDigest"],"nativeNamespace":taxonomy.source.namespace(),"entryObject":context["entry"]["object"],
            "target":target,"maintenance":maintenance,"sourceFacts":external_facts(&current["payload"])?,
            "sourceRebase":source_rebase,"issuer":issuer,"externalRequest":effect["externalCanonical"]}))
    }
    pub(super) fn collection_external_issuer(&self,configuration:&Value)->Result<String>{
        if self.embedded_library.is_some()||configuration["externalAssociationGrant"]!=true{return Err("E_PERMISSION: separately owner-granted external association required".into());}
        let issuer=operative::field(configuration,"associationHostIssuer")?.to_owned();
        NamespaceId::from_str(&issuer)?;
        let host=self.task_runtime.as_ref().and_then(|r|r.get("canonicalAuthority")).ok_or("E_PERMISSION: actual canonical authority host required")?;
        if host["purpose"]!="legacy-canonical-interoperability"||host["namespace"]!=configuration["taxonomy"]["namespace"]||
            host["writebackGrant"]!=true||host["snapshotGrant"]!=true{
            return Err("E_PERMISSION: separately scoped legacy association and snapshot grants required".into());
        }
        Ok(issuer)
    }
    // Called only after actual E09 independent review, K01 publication and
    // verification of the signed native file. Return a pending effect or the
    // authenticated external source projection from a reconciled snapshot.
    pub(super) fn collection_external_association(&self,configuration:&Value,call:&StageCall,taxonomy:&mut NativeSession,
        authority:&Value,snapshot_pending:bool,current:&Value,target:&Value,maintenance:&Value,b:&mut Budget<'_>)->Result<Value>{
        let issuer=self.collection_external_issuer(configuration)?;
        if authority["mode"]!="external-authority"||authority["completeSnapshot"]!=true{return Err("E_INCOMPLETE: complete authoritative snapshot required".into());}
        let context=task_body(&call.spec);let construction=&context["construction"];
        let work=Work::open(construction,operative::field(context,"job")?,true)?;
        let attempt=match self.collection_association_attempt(&work,&call.spec,configuration,&issuer,b)?{
            Some(attempt)=>attempt,
            None=>{
                if snapshot_pending{return Err("E_PENDING: reconcile existing authority snapshot before a new association".into());}
                let body=self.association_intent_body(&call.spec,configuration,taxonomy,current,target,maintenance,&issuer,b)?;
                let envelope=sign(self.signing.as_ref().ok_or("E_AUTHORITY: collection association owner")?,INTENT,&body,b)?;
                retain(&work,&attempt_file(0,false),&envelope,b)?;
                AssociationAttempt{index:0,envelope,body,receipt:None}
            }
        };
        let AssociationAttempt{index,envelope,body:intent,receipt}=attempt;
        if intent["target"]!=*target||intent["maintenance"]!=*maintenance{
            return Err("E_INTEGRITY: retained external association changed independently verified construction".into());
        }
        if let Some(signed)=receipt.as_ref(){
            let body=verify(signed,&issuer,RECEIPT,&self.trust,b)?;
            if body!=receipt_body(&intent,&body["receipt"])?{return Err("E_INTEGRITY: retained authority receipt changed intent".into());}
            let actual=&body["receipt"];
            if actual["state"]=="conflict"{
                return Ok(json!({"state":"rebase-required","externalAssociation":envelope,"externalReceipt":signed,"associationAttempt":index,
                    "reason":"The authority refused this exact revision. Retain the publication and approve a fresh successor transaction against a complete current mirror."}));
            }
            if actual["state"]=="rejected"{
                return Ok(json!({"state":"conflict","externalAssociation":envelope,"externalReceipt":signed,"reason":"Authority rejected the exact association; automatic retry is forbidden and published native file remains retained."}));
            }
            if !snapshot_pending&&matches!(actual["state"].as_str(),Some("committed"|"unchanged"))&&authority["revision"]==actual["revision"]{
                let effect=&actual["effects"][0];let record=&current["payload"]["sourceRecord"];
                if record["revision"]!=effect["entryRevision"]||record["canonicalId"]!=context["identity"]||
                    external_facts(&current["payload"])?!=intent["sourceFacts"]||
                    record["payload"]["character"]!=*target||record["payload"]["maintenance"]!=*maintenance||
                    record["payload"]["associationStatus"]!="associated"{
                    return Err("E_INTEGRITY: signed external snapshot does not contain the exact independently reviewed association and unchanged canonical facts".into());
                }
                return Ok(json!({"state":"associated","externalReceipt":signed,"authorityRevision":authority["revision"],
                    "entryRevision":record["revision"],"nativeRevision":taxonomy.source.revision(),"associationAttempt":index}));
            }
        }
        Ok(json!({"state":"pending","externalAssociation":envelope,"externalReceipt":receipt,"associationAttempt":index}))
    }

    /// The owner previews the exact new CAS request before signing it.
    /// No new K01 is constructed and no canonical write occurs here. The
    /// scheduler resumes only the immutable association phase.
    pub(super) fn collection_external_rebase(&self,configuration:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let issuer=self.collection_external_issuer(configuration)?;
        let id=operative::field(run,"id")?;let identity=operative::field(q,"identity")?;
        if run["status"]!="active"{return Err("E_PERMISSION: active owner-granted collection required".into());}
        let _lock=journal.collection_lock(id,identity)?.ok_or("E_PENDING: collection association entry lock")?;
        let item=journal.collection_entry(id,identity,b)?;
        let task=operative::field(&item,"task")?;
        if q.get("task").is_some_and(|v|v!=task){return Err("E_STALE: collection association task changed".into());}
        let spec=journal.specification(task,b)?;let context=task_body(&spec);
        if context["run"]!=id||context["scope"]!=run["scope"]||context["identity"]!=identity{return Err("E_SCOPE: exact collection entry and task required".into());}
        let (checkpoint_digest,checkpoint)=journal.historical_checkpoint(task,None,b)?;
        if checkpoint.phase!="association"||checkpoint.native_state["associationRebaseRequired"]!=true||
            !matches!(item["taskStatus"].as_str(),Some("paused"|"queued")){
            return Err("E_STATE: no stopped association conflict with a retained independent publication".into());
        }
        let work=Work::open(&context["construction"],operative::field(context,"job")?,true)?;
        let latest=self.collection_association_attempt(&work,&spec,configuration,&issuer,b)?.ok_or("E_INTEGRITY: missing association outbox")?;
        let old_envelope=&checkpoint.native_state["externalAssociation"];
        let operation=operative::field(q,"operation")?;
        let restore=operation=="restoreApprovedAssociation";
        let (body,index,already_retained)=if latest.envelope!=*old_envelope{
            // Crash after retaining the signed successor but before activating
            // the scheduler: recover exactly the same owner decision.
            if latest.body["rebaseCheckpoint"]!=checkpoint_digest||
                latest.body["previousIntent"]!=operative::digest("collection-association-intent-envelope/1",old_envelope)?||
                latest.body["previousReceipt"]!=operative::digest("collection-association-receipt-envelope/1",&checkpoint.native_state["externalReceipt"])?||
                latest.receipt.is_some(){
                return Err("E_STALE: a different successor or checkpoint is already retained".into());
            }
            (latest.body,latest.index,true)
        }else{
            if restore{return Ok(json!({"restored":false,"ownerApprovalRequired":true}));}
            if item["taskStatus"]!="paused"||item["attempt"].as_u64().unwrap_or(u64::MAX)>=integer(configuration,"maximumRetries")?{
                return Err("E_RESOURCE: stopped association has no remaining authorized retries".into());
            }
            let receipt=latest.receipt.as_ref().filter(|r|receipt_is_conflict(r)).ok_or("E_STATE: exact terminal conflict receipt required")?;
            if receipt!=&checkpoint.native_state["externalReceipt"]{return Err("E_INTEGRITY: checkpoint and durable conflict receipt differ".into());}
            let (mut taxonomy,_memory)=self.collection_taxonomy(configuration,None,true,b)?;
            let profile=taxonomy.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 export")?.object;
            let root=taxonomy.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual K07 profile")?;
            let taxonomy_state=&root["payload"]["data"]["taxonomy"];
            let authority=&taxonomy_state["externalAuthority"];
            if authority["mode"]!="external-authority"||authority["completeSnapshot"]!=true||!taxonomy_state["externalPending"].is_null()||
                authority["revision"]==latest.body["externalRequest"]["mutation"]["expectedRevision"]{
                return Err("E_PENDING: supply a complete fresh authoritative snapshot before approving a successor".into());
            }
            let row=taxonomy.source.record("objects",operative::field(&context["entry"],"object")?,b)?
                .ok_or("E_UNAVAILABLE: actual canonical association entry")?;
            let maximum=integer(configuration,"maximumRetries")?;
            let index=latest.index.checked_add(1).filter(|n|*n<=maximum).ok_or("E_RESOURCE: association retry frontier")?;
            let mut body=self.association_intent_body(&spec,configuration,&mut taxonomy,&row,&latest.body["target"],&latest.body["maintenance"],&issuer,b)?;
            body["attempt"]=json!(index);body["rebaseCheckpoint"]=json!(checkpoint_digest);
            body["previousIntent"]=json!(operative::digest("collection-association-intent-envelope/1",&latest.envelope)?);
            body["previousReceipt"]=json!(operative::digest("collection-association-receipt-envelope/1",receipt)?);
            validate_successor(&latest,&body,index)?;
            (body,index,false)
        };
        let expected=operative::digest(REBASE,&body)?;
        if operation=="externalAssociationRebaseRequirements"{
            let result=json!({"protocol":"asterion.native-collection/1","run":id,"identity":identity,"task":task,"eligible":true,
                "expected":expected,"checkpoint":checkpoint_digest,"attempt":index,"priorReceipt":body["previousReceipt"],
                "sourceRebase":body["sourceRebase"],"authorityRevision":body["externalRequest"]["mutation"]["expectedRevision"],
                "target":body["target"],"requiresOwnerApproval":true,"canonicalWrite":false,"populationComplete":false});
            b.output(&result)?;return Ok(result);
        }
        if !(restore&&already_retained)&&(operation!="externalAssociationRebase"||q["expected"]!=expected||q["task"]!=task){
            return Err("E_PERMISSION: explicit approval of exact current association successor digest required".into());
        }
        b.check()?;
        let envelope=if already_retained{
            read(&work,&attempt_file(index,false),b)?.ok_or("E_INTEGRITY: signed successor disappeared")?
        }else{
            let envelope=sign(self.signing.as_ref().ok_or("E_AUTHORITY: exact association owner")?,INTENT,&body,b)?;
            retain(&work,&attempt_file(index,false),&envelope,b)?;envelope
        };
        let resumed=journal.collection_resume_association(id,identity,task,&checkpoint_digest,&envelope,integer(configuration,"maximumRetries")?,b)?;
        let result=json!({"protocol":"asterion.native-collection/1","run":id,"identity":identity,"task":task,
            "status":resumed["status"],"associationAttempt":index,"ownerAuthorized":true,"restored":restore,"canonicalWrite":false,
            "publishedCharacterRetained":true,"populationComplete":false});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn collection_external_handoff(&self,configuration:&Value,journal:&mut Journal,run:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let issuer=self.collection_external_issuer(configuration)?;
        let task=operative::field(q,"task")?;let spec=journal.specification(task,b)?;
        let context=task_body(&spec);
        if context["run"]!=run["id"]||context["scope"]!=run["scope"]||spec.entry.namespace!=self.source.namespace()||
            spec.entry.revision!=self.source.revision(){return Err("E_AUTHORITY: external association not in this authenticated collection run".into());}
        let identity=operative::field(context,"identity")?;
        let _lock=journal.collection_lock(operative::field(run,"id")?,identity)?.ok_or("E_PENDING: exact association entry lock")?;
        let item=journal.collection_entry(operative::field(run,"id")?,identity,b)?;
        if item["task"]!=task{return Err("E_STALE: collection association task superseded".into());}
        let (_,checkpoint)=journal.historical_checkpoint(task,None,b)?;
        if checkpoint.phase!="association"||checkpoint.native_state["externalAssociation"].is_null(){
            return Err("E_STATE: no durable pending independently admitted association".into());
        }
        let work=Work::open(&context["construction"],operative::field(context,"job")?,true)?;
        let AssociationAttempt{index,envelope:signed,body:intent,receipt:previous}=
            self.collection_association_attempt(&work,&spec,configuration,&issuer,b)?.ok_or("E_INTEGRITY: actual external association intent missing")?;
        if signed!=checkpoint.native_state["externalAssociation"]{return Err("E_STALE: association attempt has not yet been checkpointed".into());}
        let operation=operative::field(q,"operation")?;
        if operation=="externalAssociationPreflight"{
            if previous.is_some()||run["status"]!="active"||item["status"]!="active"{
                return Err("E_STATE: only a current active association with no terminal receipt may execute".into());
            }
            let body=json!({"run":run["id"],"scope":run["scope"],"task":task,"nativeNamespace":intent["nativeNamespace"],
                "intentDigest":operative::digest(INTENT,&intent)?,"requestDigest":operative::digest("collection-external-request",&intent["externalRequest"])?});
            let verified=if q["proof"].is_null(){false}else{b.charge(6_400_000,0)?;verify_statement(&self.trust,&issuer,PREFLIGHT,&body,&q["proof"])?;true};
            let result=json!({"body":body,"digest":operative::digest(PREFLIGHT,&body)?,"issuer":issuer,"verifiedHostKey":verified});
            b.output(&result)?;return Ok(result);
        }
        let actual=if operation=="externalAssociationReceiptDigest"{&q["receipt"]}else{&q["receipt"]["body"]["receipt"]};
        let body=receipt_body(&intent,actual)?;
        if operation=="externalAssociationReceiptDigest"{
            let result=json!({"body":body,"digest":operative::digest(RECEIPT,&body)?,"issuer":issuer,"signatureRequired":true});
            b.output(&result)?;return Ok(result);
        }
        if operation!="externalAssociationHandoff"||q["receipt"]["body"]!=body{return Err("E_INTEGRITY: association receipt body mismatch".into());}
        b.charge(6_400_000,0)?;
        verify_statement(&self.trust,&issuer,RECEIPT,&body,&q["receipt"]["proof"])?;
        if let Some(previous)=previous{
            if previous!=q["receipt"]{return Err("E_CONFLICT: terminal authoritative association receipt already retained".into());}
        }else if actual["state"]!="pending"{retain(&work,&attempt_file(index,true),&q["receipt"],b)?;}
        let result=json!({"protocol":"asterion.native-collection/1","run":run["id"],"task":task,"phase":"association",
            "externalAssociation":signed,"externalReceipt":q["receipt"],"associationAttempt":index,"populationComplete":false,"localCanonicalWrite":false});
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn source_revision_rebase_requires_identical_facts_and_prior_association(){
        let frozen=json!({"sourceRecord":{"canonicalNamespace":"CH","canonicalId":"CH000001","revision":"r1",
            "payload":{"name":"original","series":"SE000001","character":{"namespace":"owner","revision":"v1"},"maintenance":{"verification":"proof"},"associationStatus":"associated"}}});
        let mut current=frozen.clone();current["sourceRecord"]["revision"]=json!("r2");
        assert_eq!(association_source_rebase(&frozen,&current).unwrap()["revisionOnly"],true);
        for (field,value) in [("name",json!("different")),("series",json!("SE000002")),("maintenance",json!({"verification":"other"})),("character",json!({"namespace":"owner","revision":"v2"}))]{
            let mut changed=current.clone();changed["sourceRecord"]["payload"][field]=value;
            assert!(association_source_rebase(&frozen,&changed).is_err());
        }
    }
    #[test]fn successor_requires_exact_refused_transaction_and_unchanged_target(){
        let body=json!({"identity":"CH000001","target":{"revision":"one"},"sourceFacts":{"name":"original"},
            "externalRequest":{"contract":"K07","mutation":{"expectedRevision":"old","idempotencyKey":"first","canonicalAuthority":"owner","authorityEpoch":1,"ownerContext":"run"}}});
        let envelope=json!({"body":body});let receipt=json!({"body":{"receipt":{"state":"conflict"}}});
        let old=AssociationAttempt{index:0,envelope:envelope.clone(),body:body.clone(),receipt:Some(receipt.clone())};
        let mut next=body.clone();
        next["attempt"]=json!(1);next["previousIntent"]=json!(operative::digest("collection-association-intent-envelope/1",&envelope).unwrap());
        next["previousReceipt"]=json!(operative::digest("collection-association-receipt-envelope/1",&receipt).unwrap());
        next["rebaseCheckpoint"]=json!("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        next["externalRequest"]["mutation"]["expectedRevision"]=json!("new");next["externalRequest"]["mutation"]["idempotencyKey"]=json!("second");
        assert!(validate_successor(&old,&next,1).is_ok());
        let mut changed=next.clone();changed["target"]["revision"]=json!("different");assert!(validate_successor(&old,&changed,1).is_err());
        let mut changed=next.clone();changed["externalRequest"]["mutation"]["expectedRevision"]=json!("old");assert!(validate_successor(&old,&changed,1).is_err());
        let mut changed=next.clone();changed["previousReceipt"]=json!("different");assert!(validate_successor(&old,&changed,1).is_err());
        let rejected=AssociationAttempt{index:0,envelope,body,receipt:Some(json!({"body":{"receipt":{"state":"rejected"}}}))};
        assert!(validate_successor(&rejected,&next,1).is_err());
    }
    #[test]fn association_receipt_cannot_allocate_another_identity(){
        let intent=json!({"identity":"CH000001","externalRequest":{"mutation":{"idempotencyKey":"same","expectedRevision":"old"}}});
        let receipt=json!({"state":"committed","idempotencyKey":"same","mutationDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "previousRevision":"old","revision":"new","receiptId":"receipt","atomic":true,"duplicateDetectionPerformed":true,"relationshipsResolved":true,
            "effects":[{"canonicalNamespace":"CH","canonicalId":"CH000002","entryRevision":"new-entry"}]});
        assert!(receipt_body(&intent,&receipt).is_err());
    }
}
