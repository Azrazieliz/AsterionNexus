//! Independent owner-adjudicated portrait reference production. The review
//! session never receives a prediction score or a proposed classification.
//! Its exact source pair and partition are frozen by the opening authority;
//! only the separately signed human adjudication provides the label.
use super::*;
use super::learning_cycle::Work;
use crate::neutral::identity::RevisionManifest;
use ed25519_dalek::Signer;
use sha2::{Digest as HashDigest,Sha256};

fn hex(bytes:&[u8])->String{bytes.iter().map(|x|format!("{x:02x}")).collect()}
fn group_set(v:&Value)->Result<BTreeSet<String>>{
    let rows=v.as_array().filter(|a|!a.is_empty()&&a.len()<=4096).ok_or("E_EVIDENCE: exact original work grouping")?;
    let mut groups=BTreeSet::new();
    for row in rows{
        let group=row.as_str().filter(|s|!s.is_empty()&&s.len()<=4096).ok_or("E_EVIDENCE: actual original work group")?;
        if !groups.insert(group.to_owned()){return Err("E_EVIDENCE: duplicate original group".into());}
    }
    Ok(groups)
}
fn keys(reader:&Reader)->BTreeSet<[u8;32]>{reader.manifest().signatures.iter().map(|s|s.key).collect()}
fn validate_pair(pair:&Value)->Result<()>{
    if pair.as_object().is_none_or(|m|m.len()!=2)||pair["left"]["sha256"]==pair["right"]["sha256"]{
        return Err("E_EVIDENCE: separate actual portrait originals required".into());
    }
    for side in ["left","right"]{
        let row=&pair[side];
        if row.as_object().is_none_or(|m|m.len()!=3)||row["region"].as_u64().is_none(){return Err("E_TYPE: exact portrait region binding".into());}
        Digest::from_str(operative::field(row,"sha256")?)?;Digest::from_str(operative::field(row,"maskDigest")?)?;
    }
    Ok(())
}
/// Exact grid identity includes the frame and geometry, not only the flattened
/// bits. Equal bit sequences laid out in different shapes are different regions.
pub(super) fn review_mask_digest(mask:&Value)->Result<String>{
    if mask["schema"]!="asterion.grounded-review-mask/2"||mask["frame"]!="E08-perception-grid"||
        !mask["shape"].is_array()||!mask["values"].is_array(){return Err("E_EVIDENCE: versioned grounded review grid".into());}
    operative::digest("research-original-subject-mask-v2",&json!({"schema":mask["schema"],"frame":mask["frame"],"shape":mask["shape"],"values":mask["values"]}))
}
fn validate_review_mask(mask:&Value,region:&Value,b:&mut Budget<'_>)->Result<()>{
    let shape=mask["shape"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: exact original review mask grid")?;
    let height=shape[0].as_u64().filter(|v|*v>0).ok_or("E_TYPE: review mask height")?;
    let width=shape[1].as_u64().filter(|v|*v>0).ok_or("E_TYPE: review mask width")?;
    let size=height.checked_mul(width).filter(|v|*v<=b.limits.memory_bytes/128).ok_or("E_RESOURCE_EXHAUSTED: bounded original review mask")?;
    let values=mask["values"].as_array().filter(|v|v.len()as u64==size).ok_or("E_EVIDENCE: complete original review mask")?;
    b.charge(size,0)?;
    if mask.as_object().is_none_or(|m|m.len()!=5)||mask["frame"]!="E08-perception-grid"||mask["digest"]!=region["maskDigest"]||
        values.iter().any(|v|!v.is_boolean())||!values.iter().any(|v|v==true)||
        review_mask_digest(mask)?!=region["maskDigest"]{
        return Err("E_INTEGRITY: exact assigned original region mask differs".into());
    }
    Ok(())
}
impl NativeSession{
    fn reference_original(&self,source:&Value,region:&Value,maximum:u64,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let handle=&source["resource"];let namespace=operative::field(handle,"namespace")?;
        let revision=operative::field(handle,"revision")?;let id=operative::field(handle,"object")?;
        let reader=self.source_at(namespace,revision)?;
        if reader.authority()!=AuthorityState::Authorized||SemanticId::from_str(id)?.namespace.to_string()!=namespace{
            return Err("E_AUTHORITY: exact authorized independent original source".into());
        }
        let now=self.observed_reference_time()?;
        if source["expires"].as_u64().is_none_or(|n|n<=now)||source["notBefore"].as_u64().is_none_or(|n|n>now)||
            source["rightsReceipt"].as_str().is_none_or(str::is_empty)||source["sha256"]!=region["sha256"]||
            source["purposes"].as_array().is_none_or(|a|!a.iter().any(|v|v=="recognition-calibration")){
            return Err("E_PERMISSION: current independent original calibration rights required".into());
        }
        let groups=group_set(&source["groups"])?;
        let mut query=handle.clone();query["id"]=json!(id);query["operation"]=json!("resourceInfo");query["retention"]=json!("export");
        let answer=self.query_metered(&query,b,cancel.clone())?;let info=&answer["info"];
        let size=info["size"].as_u64().filter(|n|*n>0&&*n<=maximum).ok_or("E_RESOURCE: independent reference original extent")?;
        if answer["namespace"]!=namespace||answer["revision"]!=revision||info["sha256"]!=region["sha256"]||
            info["size"]!=source["bytes"]||info["mime"]!=source["mime"]||info["mime"].as_str().is_none_or(|s|!s.starts_with("image/")){
            return Err("E_STALE: independent review original differs from exact assigned bytes".into());
        }
        // Verify the actual original bytes, not a thumbnail or an annotation
        // hash substituted for media. Use bounded ranges and live rights.
        let mut at=0u64;let mut digest=Sha256::new();
        let span=(b.limits.memory_bytes/512).clamp(1,1<<20);
        while at<size{
            b.check()?;if self.observed_reference_time()? >= source["expires"].as_u64().unwrap(){return Err("E_REVOKED: original review rights expired".into());}
            let end=size.min(at.checked_add(span).ok_or("E_LIMIT: review source extent")?);
            query["operation"]=json!("readResource");query["start"]=json!(at);query["end"]=json!(end);
            let result=self.query_metered(&query,b,cancel.clone())?;
            if result["namespace"]!=namespace||result["revision"]!=revision||result["resource"]!=id||
                result["sha256"]!=region["sha256"]||result["start"]!=at||result["end"]!=end{return Err("E_INTEGRITY: exact independent original range".into());}
            let bytes:Vec<u8>=serde_json::from_value(result["bytes"].get("nativeBytes").unwrap_or(&result["bytes"]).clone())?;
            if bytes.len()as u64!=end-at{return Err("E_INTEGRITY: incomplete independent original bytes".into());}
            b.charge(bytes.len()as u64,0)?;digest.update(bytes);at=end;
        }
        if region["sha256"]!=format!("{:x}",digest.finalize()){return Err("E_INTEGRITY: actual independently reviewed original SHA-256".into());}
        // Region attribution is independently supplied through the frozen
        // reviewer plan, not inferred from a score or canonical K01.
        Ok(json!({"sha256":region["sha256"],"region":region["region"],"maskDigest":region["maskDigest"],
            "resource":{"namespace":namespace,"revision":revision,"object":id},"groups":groups,
            "rightsReceipt":source["rightsReceipt"],"provenance":source["provenance"],"bytes":size}))
    }
    fn observed_reference_time(&self)->Result<u64>{Ok(self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()))}
    pub(super) fn calibration_reference(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let c=self.task_runtime.as_ref().and_then(|v|v.get("portraitReference")).ok_or("E_PERMISSION: independent portrait reference authority not granted")?;
        if c["reviewGrant"]!=true||c["evaluationGrant"]!=true||!self.edit||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized{
            return Err("E_PERMISSION: independently authorized native reviewer required".into());
        }
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: actual independent reference signing key")?;
        let reviewer=self.source.namespace();let plan_id=operative::field(q,"plan")?;
        let plan=c["plans"].get(plan_id).ok_or("E_PERMISSION: independent original pair not assigned")?;
        let pair=&plan["sourcePair"];validate_pair(pair)?;
        let producer=&plan["excludedPredictionProducer"];
        let producer_reader=self.source_at(operative::field(producer,"namespace")?,operative::field(producer,"revision")?)?;
        if producer_reader.authority()!=AuthorityState::Authorized||producer_reader.manifest().manifest.profile!=Some(Profile::Executable(8))||
            keys(&producer_reader).contains(&key.verifying_key().to_bytes())||producer["namespace"]==reviewer{
            return Err("E_AUTHORITY: prediction producer and human reference adjudicator must be independently owned".into());
        }
        let consumer=operative::field(c,"consumerNamespace")?;NamespaceId::from_str(consumer)?;
        if consumer==reviewer||plan["consumer"]!=consumer||!matches!(plan["partition"].as_str(),Some("fit"|"selection"|"evaluation")){
            return Err("E_PERMISSION: frozen independent reference consumer and partition".into());
        }
        let now=self.observed_reference_time()?;
        let mut expires=plan["expires"].as_u64().filter(|v|*v>now).ok_or("E_REVOKED: reference authorization")?;
        let mut not_before=plan["notBefore"].as_u64().filter(|v|*v<=now).ok_or("E_PERMISSION: current reference authorization")?;
        for side in ["left","right"]{
            let original=&plan["originals"][side];
            expires=expires.min(original["expires"].as_u64().filter(|v|*v>now).ok_or("E_REVOKED: original calibration authorization")?);
            not_before=not_before.max(original["notBefore"].as_u64().filter(|v|*v<=now).ok_or("E_PERMISSION: original calibration authorization is not current")?);
        }
        let maximum=c["maximumOriginalBytes"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: actual original review grant")?;
        let maximum_file=c["maximumFileBytes"].as_u64().filter(|v|*v>0&&*v<=64<<20).ok_or("E_RESOURCE: reference package grant")?;
        let read_work=c["maximumReadWork"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: reference clip read grant")?;
        let source_work=operative::field(plan,"sourceWork")?;
        let left=self.reference_original(&plan["originals"]["left"],&pair["left"],maximum,b,&cancel)?;
        let remaining=maximum.checked_sub(left["bytes"].as_u64().unwrap()).ok_or("E_RESOURCE: reference pair grant")?;
        let right=self.reference_original(&plan["originals"]["right"],&pair["right"],remaining,b,&cancel)?;
        let a=group_set(&left["groups"])?;let z=group_set(&right["groups"])?;
        if !a.is_disjoint(&z){return Err("E_EVIDENCE: reference pair reuses one original work".into());}
        let groups=a.union(&z).cloned().chain(std::iter::once(source_work.to_owned())).collect::<BTreeSet<_>>();
        let masks=&plan["reviewMasks"];
        validate_review_mask(&masks["left"],&pair["left"],b)?;validate_review_mask(&masks["right"],&pair["right"],b)?;
        let presentation=json!({"schema":"asterion.blind-portrait-presentation/1","plan":plan_id,
            "planDigest":operative::digest("native-portrait-reference-plan",plan)?,
            "reviewer":reviewer,"reviewerRevision":self.source.revision(),"sourcePair":pair,
            "originalBindings":[left,right],"reviewMasks":masks,"predictionScoresSupplied":false});
        let presentation_digest=operative::digest("native-blind-portrait-presentation",&presentation)?;
        b.check()?;if self.observed_reference_time()?>=expires{return Err("E_REVOKED: original or reference authorization expired during preparation".into());}
        if q["operation"]=="prepare"{
            let result=json!({"protocol":"asterion.native-portrait-reference/1","state":"awaiting-independent-original-inspection",
                "presentation":presentation,"presentationDigest":presentation_digest,
                "originals":{"left":plan["originals"]["left"]["resource"],"right":plan["originals"]["right"]["resource"]},
                "ownerAdjudicationRequired":true,"labelSupplied":false,"canonicalWrite":false,
                "notBefore":not_before,"expires":expires,"maximumOriginalBytes":maximum});
            b.output(&result)?;return Ok(result);
        }
        let decision=operative::field(q,"decision")?;
        if !matches!(decision,"same"|"distinct"|"unresolved"){return Err("E_TYPE: explicit independent portrait adjudication".into());}
        let native_inspected=q["previewInspection"]["nativeResolutionInspected"].as_bool().ok_or("E_PERMISSION: explicit native-resolution inspection attestation required")?;
        if decision!="unresolved"&&!native_inspected{return Err("E_EVIDENCE: resolved reference requires independent native-resolution inspection".into());}
        let inspection=json!({"presentationDigest":presentation_digest,"originalsInspected":true,"regionsInspected":true,"nativeResolutionInspected":native_inspected});
        if q["previewInspection"]!=inspection{return Err("E_PERMISSION: explicit independent inspection of exact originals and grounded masks required".into());}
        let rationale=operative::field(q,"rationale")?;
        if rationale.trim().is_empty()||rationale.len()>16384{return Err("E_EVIDENCE: explicit independent identity attribution and uncertainty rationale".into());}
        let body=json!({"schema":"asterion.portrait-reference-adjudication/1","reviewer":reviewer,"reviewerRevision":self.source.revision(),
            "plan":plan_id,"planDigest":operative::digest("native-portrait-reference-plan",plan)?,
            "sourcePair":pair,"sourceRoots":[pair["left"]["sha256"],pair["right"]["sha256"]],"sourceGroups":groups,
            "sourceWork":source_work,"originalBindings":[left,right],"previewInspection":inspection,"decision":decision,"rationale":rationale,
            "partition":plan["partition"],"consumer":consumer,"excludedPredictionProducer":producer,"predictionScoresSupplied":false,
            "canonicalWrite":false,"notBefore":not_before,"expires":expires});
        let digest=operative::digest("native-independent-portrait-adjudication",&body)?;
        if q["operation"]=="preflight"{let result=json!({"protocol":"asterion.native-portrait-reference/1","body":body,"digest":digest,"requiresOwnerSignature":true});b.output(&result)?;return Ok(result);}
        if q["operation"]!="capture"||q["expectedDigest"]!=digest{return Err("E_CONFLICT: explicit signed adjudication of exact source pair required".into());}
        b.charge(6_400_000,0)?;
        verify_statement(&self.trust,reviewer,"native-independent-portrait-adjudication",&body,&q["proof"])?;
        if q["proof"]["publicKey"]!=hex(&key.verifying_key().to_bytes()){return Err("E_AUTHORITY: actual independent owner must authorize reference publication".into());}
        if decision=="unresolved"{let result=json!({"protocol":"asterion.native-portrait-reference/1","adjudication":body,"proof":q["proof"],"labelSupplied":false,"state":"unresolved","canonicalWrite":false});b.output(&result)?;return Ok(result);}
        let id_work=format!("portrait-reference-{}",&digest[..40]);let work=Work::open(c,&id_work,true)?;
        let mut reserved=work.load(reviewer,&self.trust,b)?.unwrap_or(Value::Null);
        if reserved.is_null(){
            let namespace=NamespaceId::mint()?;let object=SemanticId::mint(namespace)?;
            reserved=json!({"owner":reviewer,"sequence":0,"adjudicationDigest":digest,"namespace":namespace.to_string(),"object":object.to_string()});
            work.save(&mut reserved,key,c,b)?;
        }
        if reserved["adjudicationDigest"]!=digest{return Err("E_CONFLICT: reference checkpoint scope".into());}
        let namespace=NamespaceId::from_str(operative::field(&reserved,"namespace")?)?;let id=SemanticId::from_str(operative::field(&reserved,"object")?)?;
        if id.namespace!=namespace{return Err("E_IDENTITY: exact independent reference authority".into());}
        let mut payload=body.clone();payload["label"]=json!(decision=="same");payload["adjudication"]=json!({"body":body,"proof":q["proof"],"digest":digest});
        let record=json!({"id":id.to_string(),"kind":"Object","type":"recognition:portrait-reference","payload":payload});
        let path=work.root.join("reference.asterion");
        let mut trust=self.trust.as_ref().clone();trust.keys.entry(namespace).or_default().insert(key.verifying_key().to_bytes());
        let reader=if path.exists(){
            let meta=std::fs::symlink_metadata(&path)?;
            if !meta.file_type().is_file()||meta.len()>maximum_file{return Err("E_INTEGRITY: retained reference extent".into());}
            Arc::new(memory::open_reader(&path,None,false,&trust,0,b)?)
        }else{
            work.admit_growth(maximum_file,b)?;
            let temp=tempfile::Builder::new().prefix("portrait-reference-pending-").tempfile_in(&work.root)?.into_temp_path();std::fs::remove_file(&temp)?;
            let available=b.limits.memory_bytes.min(self.available_memory()?);
            let encoded=cbor::encode(&native_value(&record)?,Default::default())?;
            if encoded.len()as u64>available/8{return Err("E_RESOURCE_EXHAUSTED: exact independent reference encoding".into());}
            let mut writer=input_store::InputWriter::create(&temp,b,available)?.limit_physical_bytes(maximum_file)?;
            let genesis=crate::native_storage::genesis(namespace,"independent original portrait reference",key,writer.budget())?;
            let genesis=writer.put(ChunkKind::AUTHORITY,&genesis)?;let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
            let chunk=writer.put(ChunkKind::OBJECT,&encoded)?;let index=MerkleMap{root:None}.insert(&mut writer,&id.key(),chunk)?;
            manifest.semantic_roots.insert("objects".into(),index.root.ok_or("E_INTEGRITY: independent reference index")?);
            let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,0),key,writer.budget())?;
            let result=writer.finish(signed,&trust,&cancel)?;b.check()?;
            if self.observed_reference_time()?>=expires{return Err("E_REVOKED: original or reference authorization expired before publication".into());}
            std::fs::hard_link(&temp,&path)?;operative::durable::sync_directory(&work.root)?;result
        };
        if reader.authority()!=AuthorityState::Authorized||reader.manifest().manifest.namespace!=namespace||
            PackageSnapshot::new(reader.clone()).record("objects",&id.to_string(),b)?.as_ref()!=Some(&record){
            return Err("E_INTEGRITY: independently authored reference differs from signed adjudication".into());
        }
        if self.observed_reference_time()?>=expires{return Err("E_REVOKED: reference transfer grant expired".into());}
        let revision=reader.revision().to_string();
        let lease=operative::leases::Lease{id:format!("portrait-reference:{digest}"),namespace:namespace.to_string(),revision:revision.clone(),
            caller:consumer.into(),purpose:"recognition-calibration".into(),operations:BTreeSet::from(["query".into()]),
            selectors:vec![operative::leases::Selector{object:id.to_string(),path:String::new()}].into_iter().collect(),effects:BTreeSet::new(),
            not_before,expires,cost:read_work,retention:BTreeSet::from(["local".into(),"export".into()]),delegate:false,epoch:0,parent:None,issuer:namespace.to_string()};
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())});
        let result=json!({"protocol":"asterion.native-portrait-reference/1","state":"independently-adjudicated","namespace":namespace.to_string(),
            "revision":revision,"object":id.to_string(),"path":path,"manifestChunk":reader.manifest().chunk_digest()?.to_string(),
            "recordDigest":operative::digest("recognition-calibration-record",&record)?,"sourceRoots":record["payload"]["sourceRoots"],
            "sourceGroups":record["payload"]["sourceGroups"],"partition":plan["partition"],"consumer":consumer,
            "ownerPublicKey":hex(&key.verifying_key().to_bytes()),"lease":{"lease":lease,"proof":proof},
            "canonicalWrite":false,"calibrationAccepted":false});
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]mod future_reference_mask{
    use super::*;
    #[test]fn mask_digest_and_exact_binary_extent_cannot_be_substituted(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:1_000_000,memory_bytes:8<<20,..Default::default()},&cancel);
        let values=json!([true,false,false,true]);
        let mut mask=json!({"schema":"asterion.grounded-review-mask/2","frame":"E08-perception-grid","shape":[2,2],"values":values});
        let digest=review_mask_digest(&mask).unwrap();mask["digest"]=json!(digest);
        let region=json!({"maskDigest":digest});
        assert!(validate_review_mask(&mask,&region,&mut b).is_ok());
        let mut reshaped=mask.clone();reshaped["shape"]=json!([1,4]);
        assert!(validate_review_mask(&reshaped,&region,&mut b).is_err());
        mask["values"][0]=json!(false);assert!(validate_review_mask(&mask,&region,&mut b).is_err());
    }
}
