//! Bind independently signed reference and prediction records to the
//! existing E09 numerical reconstruction fitter. Never invent labels.
use super::*;

fn pin<'a>(v:&'a Value,key:&str)->Result<&'a str>{
    let hash=operative::field(v,key)?;Digest::from_str(hash)?;Ok(hash)
}
fn groups(v:&Value)->Result<BTreeSet<String>>{
    let rows=v.as_array().filter(|a|a.len()<=4096).ok_or("E_EVIDENCE: exact source group set")?;
    let mut result=BTreeSet::new();
    for row in rows{
        let name=row.as_str().filter(|s|!s.is_empty()&&s.len()<=4096).ok_or("E_EVIDENCE: source group identity")?;
        if !result.insert(name.to_owned()){return Err("E_EVIDENCE: repeated source group".into());}
    }
    Ok(result)
}
fn keys(reader:&Reader)->BTreeSet<[u8;32]>{reader.manifest().signatures.iter().map(|s|s.key).collect()}
fn pair_key(payload:&Value)->Result<String>{
    let pair=&payload["sourcePair"];
    if pair.as_object().is_none_or(|m|m.len()!=2)||pair["left"]["sha256"]==pair["right"]["sha256"]{
        return Err("E_EVIDENCE: distinct source region pair required".into());
    }
    for side in ["left","right"]{
        let v=&pair[side];
        if v.as_object().is_none_or(|m|m.len()!=3)||v["region"].as_u64().is_none(){return Err("E_TYPE: exact original region pair".into());}
        pin(v,"sha256")?;pin(v,"maskDigest")?;
    }
    if payload["sourceRoots"]!=json!([pair["left"]["sha256"],pair["right"]["sha256"]]){
        return Err("E_EVIDENCE: region pair and source roots disagree".into());
    }
    operative::digest("native-calibration-pair",pair)
}
impl NativeSession{
    fn calibration_reader(&self,row:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Arc<Reader>>{
        let handle=&row["source"];let namespace=operative::field(handle,"namespace")?;let revision=operative::field(handle,"revision")?;
        let reader=self.source_at(namespace,revision)?;
        if reader.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: actual signed calibration source".into());}
        let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("get");
        query["kind"]=json!("objects");query["pointer"]=json!("");query["retention"]=json!("export");
        let actual=self.query_metered(&query,b,cancel.clone())?;
        let record=actual["records"].as_array().filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_EVIDENCE: exact source calibration record")?;
        if actual["revision"]!=revision||record!=&row["native"]||
            operative::digest("native-creator-evidence-record",record)?!=row["root"]{
            return Err("E_STALE: actual calibration record and original scope changed".into());
        }
        Ok(reader)
    }
    pub(super) fn creator_calibration_enrollment(&self,configuration:&Value,request:&Value,observed:&mut [Value],b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        self.creator_joint_identity_enrollment(configuration,request,observed,b,cancel)?;
        if !observed.iter().any(|row|matches!(row["native"]["type"].as_str(),Some("recognition:portrait-prediction"|"recognition:portrait-reference"))){return Ok(());}
        if !matches!(request["derivative"].as_str(),Some("E08"|"E09")){return Err("E_SCOPE: portrait calibration belongs to recognition/research capability".into());}
        let grant=&configuration["portraitCalibrationEnrollment"];
        if grant["enabled"]!=true{return Err("E_PERMISSION: separately authorized portrait calibration enrollment required".into());}
        let bank=operative::field(grant,"bank")?;let provider=&grant["predictionProducer"];
        let producer_ns=operative::field(provider,"namespace")?;let producer_rev=operative::field(provider,"revision")?;
        let producer=self.source_at(producer_ns,producer_rev)?;
        let export=producer.manifest().manifest.exports.get(operative::field(provider,"mechanism")?).ok_or("E_EVIDENCE: exact E08 prediction export")?;
        if producer.authority()!=AuthorityState::Authorized||producer.manifest().manifest.profile!=Some(Profile::Executable(8)){
            return Err("E_AUTHORITY: actual authorized E08 prediction source required".into());
        }
        let closure=json!({"object":export.object.to_string(),"closure":export.closure.to_string(),"contract":export.contract.to_string(),"manifest":producer.manifest().chunk_digest()?.to_string()});
        let allowed=groups(&grant["referenceReviewers"])?;let protected=groups(&configuration["protectedGroups"])?;
        let max=grant["maximumPairs"].as_u64().filter(|n|*n>0&&*n<=4096).ok_or("E_RESOURCE: calibration pair frontier")? as usize;
        let mut predictions=BTreeMap::<String,usize>::new();let mut references=BTreeMap::<String,usize>::new();
        let mut authorities=BTreeMap::<usize,BTreeSet<[u8;32]>>::new();
        for (index,row) in observed.iter().enumerate(){
            b.branch()?;
            let kind=row["native"]["type"].as_str().unwrap_or("");
            if !matches!(kind,"recognition:portrait-prediction"|"recognition:portrait-reference"){continue;}
            if row["epistemic"]!="retained-signed-native-source"{return Err("E_EVIDENCE: retained signed calibration record required".into());}
            let reader=self.calibration_reader(row,b,cancel)?;let publication_keys=keys(&reader);
            let payload=&row["native"]["payload"];let pair=pair_key(payload)?;
            let source_groups=groups(&payload["sourceGroups"])?;
            if source_groups.is_empty()||!source_groups.is_subset(&groups(&row["groups"])?)||!source_groups.is_disjoint(&protected){
                return Err("E_EVIDENCE: calibration source lineage escapes granted groups or overlaps protected truth".into());
            }
            if kind=="recognition:portrait-prediction"{
                if payload["schema"]!="asterion.portrait-comparison/1"||payload["kind"]!="unadjudicated-portrait-calibration-prediction"||
                    payload["producer"]!=*provider||payload["producerClosure"]!=closure||payload["taxonomyRevision"]!=grant["taxonomyRevision"]||
                    payload["state"]!="measured-not-adjudicated"||payload["identityVerified"]!=false||payload["canonicalWrite"]!=false||
                    payload.get("label").is_some()||payload["comparisonReceipt"].is_null(){
                    return Err("E_EVIDENCE: exact unadjudicated measured E08 prediction required".into());
                }
                let research=&payload["research"];
                if research["namespace"]!=grant["researchOwner"]{return Err("E_AUTHORITY: research prediction owner differs from enrollment grant".into());}
                let origin=self.source_at(operative::field(research,"namespace")?,operative::field(research,"revision")?)?;
                if origin.authority()!=AuthorityState::Authorized||origin.manifest().manifest.profile!=Some(Profile::Executable(9))||
                    publication_keys.is_disjoint(&keys(&origin)){
                    return Err("E_AUTHORITY: prediction capture must be signed by actual research owner".into());
                }
                if predictions.insert(pair,index).is_some(){return Err("E_AMBIGUOUS: repeated prediction for same original region pair".into());}
            }else{
                let adjudication=&payload["adjudication"];let body=&adjudication["body"];let reviewer=operative::field(body,"reviewer")?;
                if !allowed.contains(reviewer)||reviewer==self.source.namespace()||reviewer==producer_ns||
                    body["schema"]!="asterion.portrait-reference-adjudication/1"||body["consumer"]!=self.source.namespace()||
                    body["predictionScoresSupplied"]!=false||body["canonicalWrite"]!=false||
                    body["previewInspection"]["originalsInspected"]!=true||body["previewInspection"]["regionsInspected"]!=true||
                    body["previewInspection"]["nativeResolutionInspected"]!=true||
                    body["excludedPredictionProducer"]["namespace"]!=producer_ns||body["excludedPredictionProducer"]["revision"]!=producer_rev||
                    !matches!(body["partition"].as_str(),Some("fit"|"selection"|"evaluation"))||
                    !matches!(body["decision"].as_str(),Some("same"|"distinct"))||payload["label"]!=json!(body["decision"]=="same"){
                    return Err("E_AUTHORITY: independently authorized original-pair adjudication required".into());
                }
                pin(&body["previewInspection"],"presentationDigest")?;
                let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
                if body["notBefore"].as_u64().is_none_or(|n|n>now)||body["expires"].as_u64().is_none_or(|n|n<=now){
                    return Err("E_REVOKED: independent reference use grant".into());
                }
                let mut expected=body.clone();expected["label"]=payload["label"].clone();expected["adjudication"]=adjudication.clone();
                if expected!=*payload{return Err("E_INTEGRITY: independent reference projection differs from signed adjudication".into());}
                b.charge(6_400_000,0)?;
                let verified=verify_statement(&self.trust,reviewer,"native-independent-portrait-adjudication",body,&adjudication["proof"])?;
                let signer=decode_hex::<32>(operative::field(&adjudication["proof"],"publicKey")?)?;
                if adjudication["digest"]!=verified||!publication_keys.contains(&signer)||keys(&producer).contains(&signer){
                    return Err("E_AUTHORITY: independent reference authority cannot be the prediction mechanism".into());
                }
                if references.insert(pair,index).is_some(){return Err("E_AMBIGUOUS: conflicting/repeated independent reference pair".into());}
            }
            authorities.insert(index,publication_keys);
        }
        if references.is_empty()||predictions.len()!=references.len()||references.len()>max||predictions.keys().ne(references.keys()){
            return Err("E_PENDING: one independently adjudicated reference is required for every measured original pair".into());
        }
        for (pair,reference_index) in references{
            b.branch()?;
            let prediction_index=predictions[&pair];let prediction=&observed[prediction_index];let reference=&observed[reference_index];
            let p=&prediction["native"]["payload"];let z=&reference["native"]["payload"];
            if !authorities[&prediction_index].is_disjoint(&authorities[&reference_index])||prediction["source"]["namespace"]==reference["source"]["namespace"]||
                !groups(&p["sourceGroups"])?.is_subset(&groups(&z["sourceGroups"])?)||p["sourcePair"]!=z["sourcePair"]{
                return Err("E_EVIDENCE: source authorities, original pair or independent reference lineage disagree".into());
            }
            let prediction_digest=operative::digest("recognition-calibration-record",&prediction["native"])?;
            let reference_digest=operative::digest("recognition-calibration-record",&reference["native"])?;
            let binding=json!({"id":pair,"bank":bank,"prediction":prediction["source"],"reference":reference["source"],
                "predictionDigest":prediction_digest,"referenceDigest":reference_digest,"partition":z["partition"],
                "predictionRoot":prediction["root"],"referenceRoot":reference["root"],"sourceRoots":z["sourceRoots"],
                "sourceGroups":z["sourceGroups"],"independentReferenceVerified":true});
            let roots=z["sourceRoots"].clone();
            let row=&mut observed[reference_index];
            row["calibrationBindings"]=json!([binding]);row["evidenceRoots"]=roots;
            // Keep the actual signed record unchanged; retain authenticated
            // original roots in the separate construction provenance.
            if !row["provenance"].is_object(){return Err("E_TYPE: source provenance envelope".into());}
            let mut sources=row["provenance"]["sources"].as_array().cloned().unwrap_or_default();
            for root in row["evidenceRoots"].as_array().unwrap(){if !sources.contains(root){sources.push(root.clone());}}
            row["provenance"]["sources"]=json!(sources);
        }
        Ok(())
    }
}

impl NativeSession {
    /// Pair an actual retained E08 slate with a separately owned blind
    /// adjudication. This enrollment does not generate truth or authorize
    /// canonical filing; it only permits the existing independent fit.
    fn creator_joint_identity_enrollment(&self,configuration:&Value,request:&Value,observed:&mut [Value],b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()> {
        if !observed.iter().any(|row| matches!(row["native"]["type"].as_str(),Some("recognition:identity-band-prediction"|"recognition:identity-band-reference"))){return Ok(());}
        if !matches!(request["derivative"].as_str(),Some("E08"|"E09")){return Err("E_SCOPE: joint calibration belongs to recognition/research capability".into());}
        let grant=&configuration["jointIdentityCalibrationEnrollment"];
        if grant["enabled"]!=true{return Err("E_PERMISSION: separately authorized joint identity enrollment required".into());}
        let bank=operative::field(grant,"bank")?;
        let provider=&grant["predictionProducer"];let taxonomy=&grant["taxonomy"];
        let producer_ns=operative::field(provider,"namespace")?;let producer_rev=pin(provider,"revision")?;
        let extractor=operative::field(grant,"extractionOperation")?;
        let taxonomy_ns=operative::field(taxonomy,"namespace")?;let taxonomy_rev=pin(taxonomy,"revision")?;
        let producer=self.source_at(producer_ns,producer_rev)?;
        let catalog=self.source_at(taxonomy_ns,taxonomy_rev)?;
        if producer.authority()!=AuthorityState::Authorized||producer.manifest().manifest.profile!=Some(Profile::Executable(8))||
            !producer.manifest().manifest.exports.contains_key(operative::field(provider,"mechanism")?)||
            !producer.manifest().manifest.exports.contains_key(extractor)||
            catalog.authority()!=AuthorityState::Authorized||catalog.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_AUTHORITY: exact signed recognition producer and K07 required".into());
        }
        let producer_keys=keys(&producer);let catalog_keys=keys(&catalog);
        let reviewers=groups(&grant["referenceReviewers"])?;let protected=groups(&configuration["protectedGroups"])?;
        let maximum=grant["maximumPairs"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: actual joint calibration pairing grant")?;
        let mut predictions=BTreeMap::<String,usize>::new();let mut references=BTreeMap::<String,usize>::new();
        let mut authorities=BTreeMap::<usize,BTreeSet<[u8;32]>>::new();
        for (index,row) in observed.iter().enumerate(){
            b.branch()?;
            let kind=row["native"]["type"].as_str().unwrap_or("");
            if !matches!(kind,"recognition:identity-band-prediction"|"recognition:identity-band-reference"){continue;}
            if row["epistemic"]!="retained-signed-native-source"{return Err("E_EVIDENCE: actual retained signed joint calibration record".into());}
            let reader=self.calibration_reader(row,b,cancel)?;let publication_keys=keys(&reader);
            let payload=&row["native"]["payload"];
            if kind=="recognition:identity-band-prediction"{
                let slate=&payload["slate"];let retained=&payload["retainedConstruction"];let aperture=&payload["sourceAperture"];
                let binding=pin(slate,"sourceBinding")?;
                if slate["schema"]!="asterion.identity-candidate-band/1"||slate["producer"]!=*provider||slate["taxonomy"]!=*taxonomy||
                    retained["namespace"]!=producer_ns||retained["revision"]!=producer_rev||
                    payload["referenceAdjudicated"]!=false||payload["canonicalWrite"]!=false||
                    row["source"]["namespace"]!=producer_ns||publication_keys.is_disjoint(&producer_keys)||
                    aperture["region"].as_u64().is_none()||aperture["mask"].is_null()||
                    operative::digest_metered("owned-identity-calibration-source-aperture/1",aperture,&mut |work|b.charge(work,0))?!=binding {
                    return Err("E_EVIDENCE: exact unadjudicated retained E08 slate required".into());
                }
                pin(aperture,"originalSha256")?;
                let shape=aperture["maskShape"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: exact original aperture grid")?;
                let extent=shape[0].as_u64().and_then(|h|shape[1].as_u64().and_then(|w|h.checked_mul(w))).filter(|n|*n>0)
                    .ok_or("E_EVIDENCE: actual original aperture extent")?;
                b.charge(extent,0)?;
                if aperture["maskFrame"]!="E08-perception-grid"||aperture["mask"].as_array().is_none_or(|v|v.len()as u64!=extent||
                    v.iter().any(|x|!x.is_boolean())||!v.iter().any(|x|x==true)){
                    return Err("E_EVIDENCE: actual nonempty shaped original aperture mask".into());
                }
                let pages=payload["retainedPageDigests"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual retained candidate pages")?;
                for page in pages{b.branch()?;Digest::from_str(page.as_str().ok_or("E_EVIDENCE: retained candidate digest")?)?;}
                // Re-execute the exact owner-authorized extraction against the
                // actual retained construction. Matching signatures alone do
                // not establish that author-supplied probabilities were measured.
                let subject=operative::field(payload,"subject")?;
                let extracted=self.invoke_metered(&json!({"namespace":producer_ns,"revision":producer_rev,"operation":extractor,
                    "inputs":{"constructionSource":retained,"subject":subject}}),b,cancel.clone())?;
                let actual=&extracted["result"]["record"];
                if actual["type"]!="recognition:identity-band-prediction"||actual["payload"]!=*payload||
                    extracted["result"]["state"]!="measured-ready-for-authorized-retention"||extracted["result"]["canonicalWrite"]!=false{
                    return Err("E_EVIDENCE: retained slate differs from genuine native extraction".into());
                }
                if predictions.insert(binding.to_owned(),index).is_some(){return Err("E_AMBIGUOUS: repeated prediction for same original aperture".into());}
            }else{
                let reference=&payload["reference"];let adjudication=&payload["adjudication"];let body=&adjudication["body"];
                let reviewer=operative::field(body,"reviewer")?;let binding=pin(reference,"sourceBinding")?;
                let groups_actual=groups(&payload["sourceGroups"])?;
                let source_work=operative::field(payload,"sourceWork")?;
                let roots=payload["sourceRoots"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independent original lineage")?;
                for root in roots{Digest::from_str(root.as_str().ok_or("E_EVIDENCE: original root digest")?)?;}
                if !reviewers.contains(reviewer)||reviewer==producer_ns||reviewer==taxonomy_ns||reviewer==self.source.namespace()||
                    body["schema"]!="asterion.identity-band-reference-adjudication/1"||body["consumer"]!=self.source.namespace()||
                    body["excludedPredictionProducer"]!=*provider||reference["taxonomy"]!=*taxonomy||reference["predictorScoresSupplied"]!=false||
                    body["predictionScoresSupplied"]!=false||body["canonicalWrite"]!=false||
                    body["previewInspection"]["originalsInspected"]!=true||body["previewInspection"]["regionsInspected"]!=true||
                    body["previewInspection"]["nativeResolutionInspected"]!=true||reference["evidence"].as_array().is_none_or(|v|v.is_empty())||
                    !matches!(payload["partition"].as_str(),Some("fit"|"selection"|"evaluation"))||
                    groups_actual.is_empty()||!groups_actual.contains(source_work)||!groups_actual.is_subset(&groups(&row["groups"])?)||!groups_actual.is_disjoint(&protected){
                    return Err("E_AUTHORITY: independently authorized original-aperture adjudication required".into());
                }
                pin(&body["previewInspection"],"presentationDigest")?;
                let mut expected=body.clone();expected["adjudication"]=adjudication.clone();
                if expected!=*payload{return Err("E_INTEGRITY: independent identity reference differs from signed adjudication".into());}
                match reference["catalogStatus"].as_str(){
                    Some("outside-catalog") if reference["identity"].is_null()=>{},
                    Some("known-catalog")=>{
                        let id=operative::field(reference,"identity")?;
                        let result=self.query_metered(&json!({"operation":"canonicalCatalog","mode":"get","namespace":taxonomy_ns,
                            "revision":taxonomy_rev,"canonicalNamespace":"CH","canonicalId":id}),b,cancel.clone())?;
                        let entries=result["entries"].as_array().filter(|v|v.len()==1).ok_or("E_EVIDENCE: independent known identity must exist in exact K07")?;
                        if result["canonicalAuthority"]!="pinned-signed-K07"||result["revision"]!=taxonomy_rev||result["complete"]!=true||
                            entries[0]["canonicalId"]!=id||entries[0]["lifecycle"]!="active"{return Err("E_EVIDENCE: independent known identity lacks exact active K07 membership".into());}
                    },
                    _=>return Err("E_EVIDENCE: unresolved or ambiguous reference cannot fit identity masses".into())
                }
                let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
                if body["notBefore"].as_u64().is_none_or(|v|v>now)||body["expires"].as_u64().is_none_or(|v|v<=now){return Err("E_REVOKED: independent joint reference use grant".into());}
                b.charge(6_400_000,0)?;
                let verified=verify_statement(&self.trust,reviewer,"native-independent-identity-band-adjudication",body,&adjudication["proof"])?;
                let signer=decode_hex::<32>(operative::field(&adjudication["proof"],"publicKey")?)?;
                if adjudication["digest"]!=verified||!publication_keys.contains(&signer)||producer_keys.contains(&signer)||catalog_keys.contains(&signer){
                    return Err("E_AUTHORITY: independent joint reference key cannot be predictor or taxonomy authority".into());
                }
                if references.insert(binding.to_owned(),index).is_some(){return Err("E_AMBIGUOUS: repeated/conflicting joint adjudication".into());}
            }
            authorities.insert(index,publication_keys);
        }
        if references.is_empty()||references.len()!=predictions.len()||references.len()as u64>maximum||references.keys().ne(predictions.keys()){
            return Err("E_PENDING: one independently adjudicated reference required for each measured aperture".into());
        }
        for (aperture,reference_index) in references{
            b.branch()?;
            let prediction_index=predictions[&aperture];let prediction=&observed[prediction_index];let reference=&observed[reference_index];
            let p=&prediction["native"]["payload"];let z=&reference["native"]["payload"];
            if !authorities[&prediction_index].is_disjoint(&authorities[&reference_index])||prediction["source"]["namespace"]==reference["source"]["namespace"]||
                !z["sourceRoots"].as_array().is_some_and(|roots|roots.contains(&p["sourceAperture"]["originalSha256"]))||
                z["sourceAperture"]!=p["sourceAperture"]{
                return Err("E_EVIDENCE: exact blinded aperture, original lineage and separate source authorities required".into());
            }
            let prediction_digest=operative::digest("recognition-calibration-record",&prediction["native"])?;
            let reference_digest=operative::digest("recognition-calibration-record",&reference["native"])?;
            let binding=json!({"id":aperture,"bank":bank,"prediction":prediction["source"],"reference":reference["source"],
                "predictionDigest":prediction_digest,"referenceDigest":reference_digest,"partition":z["partition"],
                "predictionRoot":prediction["root"],"referenceRoot":reference["root"],"sourceRoots":z["sourceRoots"],
                "sourceGroups":z["sourceGroups"],"independentReferenceVerified":true});
            let roots=z["sourceRoots"].clone();let row=&mut observed[reference_index];
            row["calibrationBindings"]=json!([binding]);row["evidenceRoots"]=roots;
            if !row["provenance"].is_object(){return Err("E_TYPE: source provenance envelope".into());}
            let mut sources=row["provenance"]["sources"].as_array().cloned().unwrap_or_default();
            for root in row["evidenceRoots"].as_array().unwrap(){if !sources.contains(root){sources.push(root.clone());}}
            row["provenance"]["sources"]=json!(sources);
        }
        Ok(())
    }
}
