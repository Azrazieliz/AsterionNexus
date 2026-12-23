//! Transfer a measured portrait prediction, not a label, into the existing
//! independent recognition-calibration acquisition path. A research grant
//! alone does not permit calibration use. These are signed neutral evidence
//! packages, not Character files, calibration results or canonical writes.
use super::*;
use crate::neutral::identity::RevisionManifest;
use ed25519_dalek::Signer;

fn prediction<'a>(s:&'a Value,q:&Value,b:&mut Budget<'_>)->Result<(&'a Value,&'a Value)>{
    let key=label(q,"candidate",512)?;let source=pin(q,"originalSha256")?;let id=pin(q,"comparison")?;
    let portraits=s["portraits"].get(&key).and_then(Value::as_array).ok_or("E_EVIDENCE: actual retained portrait frontier")?;
    let mut matched=None;
    for portrait in portraits{
        b.branch()?;
        if portrait["source"]["sha256"]!=source{continue;}
        if let Some(record)=portrait["provisionalComparisons"].get(&id){
            if matched.is_some(){return Err("E_AMBIGUOUS: exact original portrait comparison is not unique".into());}
            matched=Some((portrait,record));
        }
    }
    matched.ok_or_else(||"E_UNAVAILABLE: actual retained portrait comparison receipt".into())
}
fn feature_payload(portrait:&Value,record:&Value)->Result<Option<Value>>{
    let measured=&record["comparison"];
    if measured["schema"]!="asterion.portrait-comparison/1"||measured["canonicalWrite"]!=false||
        measured["identityVerified"]!=false||record["comparisonReceipt"].is_null()||
        measured["leftSource"]!=portrait["source"]["sha256"]||measured["rightSource"]!=record["referenceSha256"]||
        measured["leftSource"]==measured["rightSource"]||measured["leftRegion"]!=record["targetRegion"]||
        measured["leftMaskDigest"]!=record["targetMaskDigest"]||
        measured["rightRegion"]!=record["referenceRegion"]||measured["rightMaskDigest"]!=record["referenceMaskDigest"]{
        return Err("E_EVIDENCE: exact actual cross-original measured comparison required".into());
    }
    pin(measured,"leftSource")?;pin(measured,"rightSource")?;
    pin(measured,"leftMaskDigest")?;pin(measured,"rightMaskDigest")?;pin(record,"comparisonDigest")?;
    let producer=&measured["producer"];
    NamespaceId::from_str(operative::field(producer,"namespace")?)?;
    Digest::from_str(operative::field(producer,"revision")?)?;
    if operative::field(producer,"mechanism")?.is_empty()||measured["taxonomyRevision"].as_str().is_none_or(str::is_empty){
        return Err("E_AUTHORITY: exact original perception mechanism and taxonomy pin required".into());
    }
    // The real comparison can legitimately abstain (for example no
    // mutually observed calibrated feature family). Do not let that
    // well-formed negative result poison enumeration of other real cases.
    if measured["state"]=="unresolved"&&measured["features"].is_null()&&
        measured["probability"].is_null()&&measured["calibration"].is_null(){
        return Ok(None);
    }
    if !matches!(measured["state"].as_str(),Some("measured-not-calibrated"|"same-under-calibrated-scope"|"distinct-under-calibrated-scope"|"ambiguous")){
        return Err("E_INTEGRITY: unsupported or contradictory retained portrait comparison state".into());
    }
    for (field,lo,hi) in [("featureCosine",-1.,1.),("meanFamilyJaccard",0.,1.),("sharedFamilyFraction",0.,1.)]{
        if measured["features"][field].as_f64().is_none_or(|v|!v.is_finite()||v<lo||v>hi){
            return Err("E_EVIDENCE: no admissible raw measured portrait feature vector".into());
        }
    }
    Ok(Some(json!({"schema":"asterion.portrait-comparison/1","kind":"unadjudicated-portrait-calibration-prediction",
        "producer":producer,"taxonomyRevision":measured["taxonomyRevision"],"features":measured["features"],
        "sourcePair":{"left":{"sha256":measured["leftSource"],"region":measured["leftRegion"],"maskDigest":measured["leftMaskDigest"]},
            "right":{"sha256":measured["rightSource"],"region":measured["rightRegion"],"maskDigest":measured["rightMaskDigest"]}},
        "sourceRoots":[measured["leftSource"],measured["rightSource"]],
        "comparisonReceipt":record["comparisonReceipt"],"comparisonDigest":record["comparisonDigest"],
        "state":"measured-not-adjudicated","identityVerified":false,"canonicalWrite":false,"independentlyAccepted":false})))
}
fn group_set(source:&Value)->Result<BTreeSet<String>>{
    let mut out=BTreeSet::new();
    for row in array(source,"groups",4096)?{
        out.insert(row.as_str().filter(|v|!v.is_empty()&&v.len()<=4096).ok_or("E_EVIDENCE: actual source grouping")?.to_owned());
    }
    if out.is_empty(){return Err("E_EVIDENCE: missing original work lineage".into());}
    Ok(out)
}
fn source_binding(s:&Value,root:&Value,receipt:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut found=None;
    for row in array(s,"acquired",4096)?{
        b.branch()?;
        if row["source"]["sha256"]!=*root||row["receipt"]!=*receipt||row["media"]!="image"{continue;}
        let source=&row["source"];let resource=&source["resource"];
        if found.is_some(){return Err("E_AMBIGUOUS: original capture receipt repeated".into());}
        found=Some(json!({"root":root,"receipt":receipt,"groups":group_set(source)?,"resource":{
            "namespace":resource["namespace"],"revision":resource["revision"],"object":resource["object"]},
            "provenance":source["provenance"],"metadataDigest":source["metadataDigest"]}));
    }
    found.ok_or_else(||"E_EVIDENCE: comparison lacks its exact retained original acquisition".into())
}
fn review_region(s:&Value,candidate:&str,binding:&Value,part:&Value,prediction_receipt:&Value,b:&mut Budget<'_>)->Result<Value>{
    let root=&part["sha256"];let region=&part["region"];let digest=&part["maskDigest"];
    if binding["root"]!=*root||binding["receipt"].is_null()||prediction_receipt.is_null(){
        return Err("E_EVIDENCE: exact captured original and E08 prediction receipts required".into());
    }
    let portraits=s["portraits"].get(candidate).and_then(Value::as_array).ok_or("E_EVIDENCE: exact retained portrait review frontier")?;
    let mut matched=None;
    for portrait in portraits{
        b.branch()?;
        if portrait["source"]["sha256"]!=*root||portrait["receipt"]!=binding["receipt"]{continue;}
        let handle=&portrait["source"]["resource"];
        if ["namespace","revision","object"].iter().any(|key|handle[*key].is_null()||handle[*key]!=binding["resource"][*key]){
            return Err("E_INTEGRITY: reviewed mask source differs from the authorized occurrence".into());
        }
        let observation=&portrait["nativeVisualObservation"];
        let locals=observation["regionObservations"].as_array().map(|v|v.iter().collect::<Vec<_>>()).unwrap_or_else(||vec![observation]);
        for local in locals{
            b.branch()?;
            if local["region"]!=*region||local["maskDigest"]!=*digest{continue;}
            if local["originalSha256"]!=*root||local["source"]!=*handle||local["receipt"]!=*prediction_receipt{
                return Err("E_INTEGRITY: actual E08 mask and prediction are from different observations".into());
            }
            let mask=&local["reviewMask"];
            if mask["digest"]!=*digest||mask["frame"]!="E08-perception-grid"||super::super::portrait_reference::review_mask_digest(mask)?!=*digest{
                return Err("E_PENDING: renew exact visual observation with retained review mask".into());
            }
            if matched.replace(mask.clone()).is_some(){return Err("E_AMBIGUOUS: exact grounded review region repeated".into());}
        }
    }
    matched.ok_or_else(||"E_EVIDENCE: actual grounded review region absent".into())
}
impl NativeSession{
    pub(super) fn research_portrait_calibration_cases(&self,c:&Value,s:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        if c["portraitCalibrationCapture"]["enabled"]!=true{return Err("E_PERMISSION: separately approved calibration-evidence transfer is required".into());}
        let candidate=label(q,"candidate",512)?;let original=pin(q,"originalSha256")?;
        let rows=s["portraits"].get(&candidate).and_then(Value::as_array).ok_or("E_EVIDENCE: actual retained portrait frontier")?;
        let mut cases=Vec::new();let mut seen=BTreeSet::new();
        for row in rows{
            b.branch()?;
            if row["source"]["sha256"]!=original{continue;}
            if let Some(comparisons)=row["provisionalComparisons"].as_object(){
                for (id,record) in comparisons{
                    b.branch()?;
                    if seen.len()>=4096{return Err("E_RESOURCE: bounded retained calibration case frontier".into());}
                    if !seen.insert(id.clone()){return Err("E_AMBIGUOUS: exact comparison identity repeated".into());}
                    if let Some(payload)=feature_payload(row,record)?{
                        cases.push(json!({"comparison":id,"sourcePair":payload["sourcePair"],"labelSupplied":false}));
                    }
                }
            }
        }
        let result=json!({"protocol":"asterion.research-portrait-calibration-cases/1","run":s["id"],"sequence":s["sequence"],
            "candidate":candidate,"originalSha256":original,"cases":cases,"predictionScoresSupplied":false,"canonicalWrite":false});
        b.output(&result)?;Ok(result)
    }
    // A score-free transfer request is not a calibration grant. The
    // separately authorized host must still sign actual source-use rights.
    pub(super) fn research_portrait_calibration_requirements(&self,c:&Value,s:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let grant=&c["portraitCalibrationCapture"];
        if grant["enabled"]!=true{return Err("E_PERMISSION: separately approved calibration-evidence transfer is required".into());}
        let consumer=operative::field(grant,"consumerNamespace")?;NamespaceId::from_str(consumer)?;
        let (portrait,record)=prediction(s,q,b)?;
        let payload=feature_payload(portrait,record)?.ok_or("E_EVIDENCE: exact portrait pair abstained and has no transferable calibration prediction")?;
        let left=source_binding(s,&payload["sourceRoots"][0],&portrait["receipt"],b)?;
        let right=source_binding(s,&payload["sourceRoots"][1],&record["referenceReceipt"],b)?;
        if !group_set(&left)?.is_disjoint(&group_set(&right)?){return Err("E_EVIDENCE: calibration pair reuses original work lineage".into());}
        let pair=&payload["sourcePair"];
        // Confirm exact independently reviewable masks already exist, without
        // returning predictions or candidate identity to the blind reviewer.
        review_region(s,operative::field(q,"candidate")?,&left,&pair["left"],&record["comparison"]["leftReceipt"],b)?;
        review_region(s,operative::field(record,"referenceCandidate")?,&right,&pair["right"],&record["comparison"]["rightReceipt"],b)?;
        let required=json!({"schema":"asterion.research-calibration-use-grant/1","run":s["id"],"scope":s["scope"],
            "consumer":consumer,"purpose":"recognition-calibration","comparison":q["comparison"],"sources":[left,right],"retention":["local","export"]});
        let result=json!({"protocol":"asterion.research-portrait-calibration-requirements/1","run":s["id"],"sequence":s["sequence"],
            "issuer":c["hostIssuer"],"required":required,"sourcePair":pair,"requiresSeparateSourceRights":true,
            "predictionScoresSupplied":false,"labelSupplied":false,"canonicalWrite":false});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn research_capture_portrait_prediction(&self,c:&Value,work:&Work,s:&mut Value,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let grant=&c["portraitCalibrationCapture"];
        if grant["enabled"]!=true{return Err("E_PERMISSION: separately approved calibration-evidence transfer is required".into());}
        let consumer=operative::field(grant,"consumerNamespace")?;NamespaceId::from_str(consumer)?;
        let maximum=positive(grant,"maximumFileBytes",64<<20)?;
        let count=positive(grant,"maximumRecords",4096)?;
        let read_work=positive(grant,"maximumReadWork",u64::MAX)?;
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let (portrait,record)=prediction(s,q,b)?;
        let mut payload=feature_payload(portrait,record)?.ok_or("E_EVIDENCE: exact portrait pair abstained and has no transferable calibration prediction")?;
        let producer=&payload["producer"];
        let reader=self.source_at(operative::field(producer,"namespace")?,operative::field(producer,"revision")?)?;
        let export=reader.manifest().manifest.exports.get(operative::field(producer,"mechanism")?).ok_or("E_EVIDENCE: exact E08 prediction export unavailable")?;
        if reader.authority()!=AuthorityState::Authorized||reader.manifest().manifest.profile!=Some(Profile::Executable(8))||
            export.object.namespace.to_string()!=producer["namespace"]{
            return Err("E_AUTHORITY: actual authorized E08 prediction closure required".into());
        }
        payload["producerClosure"]=json!({"object":export.object.to_string(),"closure":export.closure.to_string(),
            "contract":export.contract.to_string(),"manifest":reader.manifest().chunk_digest()?.to_string()});
        let left=source_binding(s,&payload["sourceRoots"][0],&portrait["receipt"],b)?;
        let right=source_binding(s,&payload["sourceRoots"][1],&record["referenceReceipt"],b)?;
        let groups=group_set(&left)?;let other=group_set(&right)?;
        if !groups.is_disjoint(&other){return Err("E_EVIDENCE: calibration pair reuses original work lineage".into());}
        let roots=payload["sourceRoots"].clone();
        let rights=&q["rights"];let body=&rights["body"];
        let expires=body["expires"].as_u64().filter(|t|*t>now).ok_or("E_REVOKED: calibration-use authorization expired")?;
        let not_before=body["notBefore"].as_u64().filter(|t|*t<=now).ok_or("E_PERMISSION: current calibration-use authorization required")?;
        if body["schema"]!="asterion.research-calibration-use-grant/1"||body["run"]!=s["id"]||body["scope"]!=s["scope"]||
            body["consumer"]!=consumer||body["purpose"]!="recognition-calibration"||body["comparison"]!=q["comparison"]||
            body["sources"]!=json!([left,right])||body["rightsReceipt"].as_str().is_none_or(str::is_empty)||
            body["retention"]!=json!(["local","export"]){
            return Err("E_PERMISSION: calibration grant must bind the exact two actual originals, consumer and retention".into());
        }
        b.charge(crate::native_program::value_bytes(rights,b.limits.memory_bytes,0)?.saturating_mul(4).saturating_add(6_400_000),0)?;
        verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"native-research-calibration-use-grant",body,&rights["proof"])?;
        payload["sourceGroups"]=json!(groups.union(&other).collect::<Vec<_>>());
        payload["sourceBindings"]=json!([left,right]);
        payload["research"] = json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"run":s["id"],
            "comparison":q["comparison"],"scope":s["scope"]});
        // This score-free presentation material is separate from the
        // numerical prediction package. The independent reviewer must obtain
        // its own authorized originals and adjudicate without predictions.
        let pair=&payload["sourcePair"];
        let review_masks=json!({
            "left":review_region(s,operative::field(q,"candidate")?,&left,&pair["left"],&record["comparison"]["leftReceipt"],b)?,
            "right":review_region(s,operative::field(record,"referenceCandidate")?,&right,&pair["right"],&record["comparison"]["rightReceipt"],b)?
        });
        let review_pair=pair.clone();
        let digest=operative::digest("native-research-portrait-prediction",&payload)?;
        let signing=self.signing.as_ref().ok_or("E_AUTHORITY: actual prediction evidence owner")?.clone();
        if s["portraitPredictionCaptures"].is_null(){s["portraitPredictionCaptures"]=json!({});}
        let captures=object(s,"portraitPredictionCaptures")?;
        if !captures.contains_key(&digest){
            if captures.len()as u64>=count{return Err("E_RESOURCE_EXHAUSTED: bounded portrait prediction evidence frontier".into());}
            let namespace=NamespaceId::mint()?;let id=SemanticId::mint(namespace)?;
            captures.insert(digest.clone(),json!({"namespace":namespace.to_string(),"object":id.to_string(),"payloadDigest":digest,
                "comparison":q["comparison"],"consumer":consumer}));
            // Reserve stable authority and identity before creating any file.
            work.save(s,&signing,c,b)?;
        }
        let reserved=&s["portraitPredictionCaptures"][&digest];
        if reserved["payloadDigest"]!=digest||reserved["comparison"]!=q["comparison"]||reserved["consumer"]!=consumer{
            return Err("E_INTEGRITY: reserved native prediction evidence scope changed".into());
        }
        let namespace=NamespaceId::from_str(operative::field(reserved,"namespace")?)?;
        let id=SemanticId::from_str(operative::field(reserved,"object")?)?;
        if id.namespace!=namespace{return Err("E_IDENTITY: prediction record belongs to a different authority".into());}
        let record=json!({"id":id.to_string(),"kind":"Object","type":"recognition:portrait-prediction","payload":payload});
        let record_digest=operative::digest("recognition-calibration-record",&record)?;
        let path=work.root.join(format!("portrait-prediction-{digest}.asterion"));
        let mut trust=self.trust.as_ref().clone();
        trust.keys.entry(namespace).or_default().insert(signing.verifying_key().to_bytes());
        let reader=if path.exists(){
            let metadata=std::fs::symlink_metadata(&path)?;
            if !metadata.file_type().is_file()||metadata.len()>maximum{return Err("E_INTEGRITY: retained prediction evidence path/extent".into());}
            Arc::new(memory::open_reader(&path,None,false,&trust,0,b)?)
        }else{
            work.admit_growth(maximum,b)?;
            let temp=tempfile::Builder::new().prefix("portrait-prediction-pending-").tempfile_in(&work.root)?.into_temp_path();
            std::fs::remove_file(&temp)?;
            let available=b.limits.memory_bytes.min(self.available_memory()?);
            let record_bytes=cbor::encode(&native_value(&record)?,Default::default())?;
            if record_bytes.len()as u64>available/8{return Err("E_RESOURCE_EXHAUSTED: actual prediction evidence encoding".into());}
            let mut writer=input_store::InputWriter::create(&temp,b,available)?.limit_physical_bytes(maximum)?;
            let genesis=crate::native_storage::genesis(namespace,"measured portrait calibration evidence",&signing,writer.budget())?;
            let genesis=writer.put(ChunkKind::AUTHORITY,&genesis)?;
            let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
            let chunk=writer.put(ChunkKind::OBJECT,&record_bytes)?;
            let index=MerkleMap{root:None}.insert(&mut writer,&id.key(),chunk)?;
            manifest.semantic_roots.insert("objects".into(),index.root.ok_or("E_INCOMPLETE: actual prediction record index")?);
            let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,0),&signing,writer.budget())?;
            let source=writer.finish(signed,&trust,cancel)?;
            b.check()?;
            std::fs::hard_link(&temp,&path)?;operative::durable::sync_directory(&work.root)?;
            source
        };
        let manifest=reader.manifest();
        if manifest.manifest.namespace!=namespace||manifest.manifest.profile.is_some()||reader.authority()!=AuthorityState::Authorized||
            PackageSnapshot::new(reader.clone()).record("objects",&id.to_string(),b)?.as_ref()!=Some(&record){
            return Err("E_INTEGRITY: retained native prediction package differs from the exact observation".into());
        }
        let revision=reader.revision().to_string();
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        if now>=expires{return Err("E_REVOKED: calibration-use authorization expired before evidence transfer".into());}
        let lease=operative::leases::Lease{id:format!("portrait-prediction:{}",operative::digest("portrait-prediction-lease",body)?),
            namespace:namespace.to_string(),revision:revision.clone(),caller:consumer.into(),purpose:"recognition-calibration".into(),
            operations:BTreeSet::from(["query".into()]),selectors:vec![operative::leases::Selector{object:id.to_string(),path:String::new()}].into_iter().collect(),
            effects:BTreeSet::new(),not_before,expires,cost:read_work,retention:BTreeSet::from(["local".into(),"export".into()]),
            delegate:false,epoch:0,parent:None,issuer:namespace.to_string()};
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let proof=json!({"publicKey":hex(&signing.verifying_key().to_bytes()),"signature":hex(&signing.sign(fingerprint.as_bytes()).to_bytes())});
        Ok(json!({"protocol":"asterion.research-portrait-calibration-prediction/1","run":s["id"],"sequence":s["sequence"],
            "capture":digest,"namespace":namespace.to_string(),"revision":revision,"object":id.to_string(),"path":path,
            "manifestChunk":manifest.chunk_digest()?.to_string(),"recordDigest":record_digest,"sourceRoots":roots,
            "consumer":consumer,"ownerPublicKey":hex(&signing.verifying_key().to_bytes()),
            "lease":{"lease":lease,"proof":proof},"independentReferenceRequired":true,
            "blindReviewMaterial":{"sourcePair":review_pair,"reviewMasks":review_masks,"predictionScoresSupplied":false},
            "labelSupplied":false,"calibrationAccepted":false,"canonicalWrite":false}))
    }
}

#[cfg(test)]
mod future_calibration_capture{
    use super::*;
    #[test]fn well_formed_abstention_is_skipped_without_hiding_a_real_case_or_forgery(){
        let left="1".repeat(64);let right="2".repeat(64);
        let left_mask="3".repeat(64);let right_mask="4".repeat(64);
        let portrait=json!({"source":{"sha256":left}});
        let mut record=json!({"referenceSha256":right,"targetRegion":0,"referenceRegion":1,
            "targetMaskDigest":left_mask,"referenceMaskDigest":right_mask,"comparisonReceipt":{"actual":true},
            "comparisonDigest":"5".repeat(64),"comparison":{"schema":"asterion.portrait-comparison/1",
            "canonicalWrite":false,"identityVerified":false,"leftSource":left,"rightSource":right,
            "leftRegion":0,"rightRegion":1,"leftMaskDigest":left_mask,"rightMaskDigest":right_mask,
            "producer":{"namespace":"92b24d28-f821-4a14-8df9-7aea5b2de1fc","revision":"6".repeat(64),"mechanism":"perception"},
            "taxonomyRevision":"7".repeat(64),"state":"unresolved","features":null,"probability":null,"calibration":null}});
        assert!(feature_payload(&portrait,&record).unwrap().is_none());
        record["comparison"]["state"]=json!("measured-not-calibrated");
        record["comparison"]["features"]=json!({"featureCosine":0.4,"meanFamilyJaccard":0.5,"sharedFamilyFraction":0.5});
        assert!(feature_payload(&portrait,&record).unwrap().is_some());
        record["comparison"]["state"]=json!("unresolved");
        assert!(feature_payload(&portrait,&record).is_err());
    }
    #[test]fn no_prediction_from_unresolved_or_same_original_comparison(){
        assert!(feature_payload(&json!({"source":{"sha256":"same"}}),&json!({"comparison":{"leftSource":"same","rightSource":"same"}})).is_err());
    }
}
