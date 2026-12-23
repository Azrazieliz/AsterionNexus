//! Verify protected human judgments, exact artifact correspondence and the
//! preregistered rubric before turning an actual judgment into an observation.
use super::*;
use crate::{neutral::identity::{NamespaceId,TrustedKeys},native_session::{decode_hex,verify_statement}};
use std::str::FromStr;

const SIGNATURE_WORK:u64=6_400_000;
fn signed<'a>(envelope:&'a Value,domain:&str,spec:&Value,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<&'a Value>{
    let issuer=operative::field(spec,"reviewerNamespace")?;
    if envelope["issuer"]!=issuer||envelope["domain"]!=domain{return Err("E_AUTHORITY: frozen independent reviewer and statement scope".into());}
    let(native,encoded)=crate::native_program::canonical_extent(envelope,b.limits.memory_bytes,0)?;
    if native.checked_add(encoded).and_then(|n|n.checked_mul(2)).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: protected review signature workspace".into());
    }
    b.charge(encoded.checked_mul(4).and_then(|n|n.checked_add(SIGNATURE_WORK)).ok_or("E_LIMIT: review verification work")?,0)?;
    let digest=verify_statement(trust,issuer,domain,&envelope["body"],&envelope["proof"])?;
    if envelope["digest"]!=digest{return Err("E_INTEGRITY: actual human review envelope".into());}
    // All envelopes are already retained in the actual instrument input. A
    // verified borrow avoids cloning the trial, judgment and presentation on
    // top of that live state; canonical signature scratch ends at this call.
    Ok(&envelope["body"])
}
pub(super) fn measure(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let Some(review)=actual.get("protectedOwnerReview").filter(|v|!v.is_null())else{return Ok(None)};
    let key_count=spec["reviewerKeys"].as_array().map_or(0,Vec::len);
    let revoked_count=truth["revokedReviewerKeys"].as_array().map_or(0,Vec::len);
    let workspace=key_count.checked_add(revoked_count).and_then(|n|n.checked_mul(256)).and_then(|n|n.checked_add(16384))
        .and_then(|n|u64::try_from(n).ok()).ok_or("E_LIMIT: protected reviewer trust workspace")?;
    let memory=b.limits.memory_bytes;
    b.limits.memory_bytes=memory.checked_sub(workspace).ok_or("E_RESOURCE_EXHAUSTED: protected reviewer trust and retained measurement memory")?;
    let result=measure_inner(actual,truth,spec,review,b);b.limits.memory_bytes=memory;result
}
fn verify_d25_png_roster(product:&Value,spec:&Value,policy:&Value,artifacts:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    let Some(roster)=spec.get("d25BlindPngRoles").or_else(||policy.get("d25BlindPngRoles"))else{return Ok(None)};
    if spec.get("d25BlindPngRoles")!=Some(roster)||policy.get("d25BlindPngRoles")!=Some(roster)||
        spec["requireBlinded"]!=true||policy["blinded"]!=true{
        return Err("E_EVIDENCE: D25 blinded output scope differs from the frozen instrument".into());
    }
    let roles=roster.as_array().filter(|roles|roles.len()==3).ok_or("E_EVIDENCE: exact three D25 realized PNG roles")?;
    let required=policy["requiredArtifactIds"].as_array().ok_or("E_EVIDENCE: frozen output roles")?;
    let mut previous=[[0u8;32];3];
    let mut pixels=BTreeSet::new();let mut reader=None;let mut bindings=Vec::new();
    for(index,role)in roles.iter().enumerate(){
        let id=role.as_str().filter(|id|!id.is_empty()&&id.len()<=1024).ok_or("E_TYPE: D25 frozen PNG output role")?;
        b.charge(u64::try_from(required.len())?.saturating_add(1),0)?;
        if roles[..index].contains(role)||!required.contains(role){
            return Err("E_EVIDENCE: D25 roles must be distinct and independently required".into());
        }
        let artifact=artifacts.get(id).ok_or("E_EVIDENCE: missing D25 realized PNG")?;
        if artifact["mediaType"]!="image/png"||artifact["bytes"].as_u64().unwrap_or(0)==0{
            return Err("E_EVIDENCE: D25 requires actual conventional PNG realizations".into());
        }
        let actual=decode_hex::<32>(operative::field(artifact,"sha256")?)?;
        if previous[..index].contains(&actual){
            return Err("E_EVIDENCE: identical actual PNG bytes cannot count as different D25 candidates".into());
        }
        previous[index]=actual;
        // Exact bytes differ even when only encoder metadata changes. Require
        // independently reopened pixels, with one common sample convention.
        let record=&product["conventional"][id];let decoded=&record["decoded"];
        let decoder=operative::field(decoded,"decoder")?;
        let frames=decoded["frames"].as_array().filter(|v|v.len()==1).ok_or("E_EVIDENCE: one D25 decoded frame")?;
        let frame=&frames[0];b.charge(256,0)?;
        if record["identity"]!=id||record["mediaType"]!=artifact["mediaType"]||record["sha256"]!=artifact["sha256"]||
            record["size"]!=artifact["bytes"]||record["namespace"]!=artifact["namespace"]||record["revision"]!=artifact["revision"]||
            !matches!(decoder,"independent-pillow/1"|"independent-libav-png16/1"|"independent-still-expanded-rgba16/1")||
            reader.is_some_and(|earlier|earlier!=decoder)||frame["width"].as_u64().unwrap_or(0)==0||frame["height"].as_u64().unwrap_or(0)==0{
            return Err("E_EVIDENCE: actual D25 review and independent PNG observations differ".into());
        }
        reader=Some(decoder);
        if !pixels.insert(decode_hex::<32>(operative::field(frame,"rgbaSha256")?)?){
            return Err("E_EVIDENCE: identical independently decoded D25 pixels cannot count as different realizations".into());
        }
        bindings.push(json!({"role":id,"sha256":artifact["sha256"]}));
    }
    Ok(Some(bindings))
}
fn verify_d27_focal_roster(actual:&Value,spec:&Value,policy:&Value,artifacts:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<Option<usize>>{
    let Some(proof)=spec.get("d27FocalProof").or_else(||policy.get("d27FocalProof"))else{return Ok(None)};
    if spec.get("d27FocalProof")!=Some(proof)||policy.get("d27FocalProof")!=Some(proof)||
        spec["kind"]!="exact"||spec["requireNativeInspection"]!=false||policy["requireNativeInspection"]!=false{
        return Err("E_EVIDENCE: D27 actual focal review scope differs from the frozen instrument".into());
    }
    let namespace=operative::field(proof,"themeNamespace")?;
    let revision=operative::field(proof,"themeRevision")?;
    NamespaceId::from_str(namespace)?;
    decode_hex::<32>(revision)?;
    let rule=operative::field(proof,"rule")?;
    let step=operative::field(proof,"studyStep")?;
    let expected=proof["versions"].as_array().filter(|rows|rows.len()==2).ok_or("E_EVIDENCE: two frozen D27 Theme versions")?;
    if expected[0]["version"]==expected[1]["version"]||expected[0]["artifact"]==expected[1]["artifact"]{
        return Err("E_EVIDENCE: distinct D27 versions and actual output roles required".into());
    }
    let observed=actual["native_state"]["steps"][step]["result"]["realizations"].as_array()
        .filter(|rows|rows.len()==2).ok_or("E_EVIDENCE: D27 requires the actual executed and rendered Theme study, not a resolver plan")?;
    let required=policy["requiredArtifactIds"].as_array().ok_or("E_EVIDENCE: frozen output roles")?;
    for (frozen,render) in expected.iter().zip(observed){
        let roles=render["themeSource"]["mandatoryRules"].as_array().ok_or("E_EVIDENCE: actual pinned Theme mandatory rules")?;
        b.charge(u64::try_from(required.len().saturating_add(roles.len()))?.saturating_add(1),0)?;
        let version=operative::field(frozen,"version")?;
        let artifact_id=operative::field(frozen,"artifact")?;
        if !required.contains(&frozen["artifact"])||render["selection"]["version"]!=version||
            render["themeSource"]["namespace"]!=namespace||render["themeSource"]["revision"]!=revision||
            render["themeSource"]["version"]!=version||!roles.iter().any(|entry|entry==rule){
            return Err("E_EVIDENCE: D27 reviewed result is not the frozen mandatory-rule Theme realization".into());
        }
        // The review role is frozen before rendering; its exact generated
        // resource identity is not known until execution. Compare the actual
        // viewed and rendered digests, not the role to a derived UUID.
        operative::field(&render["renderedArtifact"],"id")?;
        let artifact=artifacts.get(artifact_id).ok_or("E_EVIDENCE: missing actual reviewed D27 realization")?;
        let hash=operative::field(artifact,"sha256")?;
        decode_hex::<32>(hash)?;
        if artifact["mediaType"]!="image/png"||artifact["bytes"].as_u64().unwrap_or(0)==0||
            render["renderedArtifact"]["sha256"]!=hash||render["provenance"]["sha256"]!=hash{
            return Err("E_EVIDENCE: D27 output PNG is not the exact rendered Theme artifact".into());
        }
    }
    Ok(Some(observed.len()))
}
fn measure_inner(actual:&Value,truth:&Value,spec:&Value,review:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let namespace=NamespaceId::from_str(operative::field(spec,"reviewerNamespace")?)?;
    let keys=spec["reviewerKeys"].as_array().filter(|v|!v.is_empty()&&v.len()<=16).ok_or("E_AUTHORITY: frozen independent review trust")?;
    let mut trust=TrustedKeys::default();for key in keys{
        b.charge(1,0)?;trust.keys.entry(namespace).or_default().insert(decode_hex::<32>(key.as_str().ok_or("E_TYPE: reviewer public key")?)?);
    }
    if let Some(revoked)=truth["revokedReviewerKeys"].as_array(){for key in revoked{
        b.charge(1,0)?;trust.revoked.insert(decode_hex::<32>(key.as_str().ok_or("E_TYPE: revoked review key")?)?);
    }}
    let trial=signed(&review["trial"],"quality-review-trial",spec,&trust,b)?;
    let judgment=signed(&review["judgment"],"quality-review-judgment",spec,&trust,b)?;
    let digest=operative::digest("quality-review-policy",&trial["policy"])?;
    if truth.get("reviewPolicy").is_some_and(|policy|policy!=&trial["policy"]){return Err("E_EVIDENCE: independently frozen review policy differs".into());}
    if trial["policyDigest"]!=digest||judgment["policyDigest"]!=digest||truth["policyDigest"]!=digest||
        judgment["trial"]!=operative::digest("quality-review-trial",&trial)?{
        return Err("E_EVIDENCE: owner judgment changed the independently frozen policy or actual trial".into());
    }
    for(key,policy_key)in [("task","task"),("evidence","evidence"),("independentGroup","independentGroup"),("metric","metric")]{
        if judgment[key]!=trial["policy"][policy_key]||truth[key]!=trial["policy"][policy_key]{return Err("E_EVIDENCE: human review task/source/group/metric changed".into());}
    }
    if judgment["metric"]!=spec["metric"]||judgment["sourceRole"]!="actual-human-judgment-of-presented-artifacts"||
        judgment["reviewerRole"]!=spec["reviewerRole"]||judgment["reviewerRole"]!=trial["policy"]["reviewerRole"]{
        return Err("E_EVIDENCE: owner-quality observation authority or role".into());
    }
    let slot=operative::field(&judgment,"slot")?;
    let artifacts=judgment["artifacts"].as_object().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: judgment has no actual artifacts")?;
    let actual_artifacts=actual["reviewArtifacts"].as_object().ok_or("E_EVIDENCE: independently observed actual output identities")?;
    if artifacts.len()>count(&spec["maximumElements"])?||judgment["artifacts"]!=trial["slots"][slot]{return Err("E_EVIDENCE: judgment changed its allocated actual outputs".into());}
    let required=trial["policy"]["requiredArtifactIds"].as_array().ok_or("E_EVIDENCE: frozen output roles")?;
    if required.len()!=artifacts.len(){return Err("E_EVIDENCE: incomplete actual artifact review".into());}
    for id in required{
        b.charge(1,0)?;let id=id.as_str().ok_or("E_TYPE: frozen artifact role")?;
        let expected=artifacts.get(id).ok_or("E_EVIDENCE: missing reviewed output")?;
        if actual_artifacts.get(id)!=Some(expected)||expected["namespace"]==spec["reviewerNamespace"]{
            return Err("E_EVIDENCE: owner judgment is for different actual bytes, revision, owner or output role".into());
        }
    }
    // Independent artifact collection and signature binding precede this
    // negative control. Different file bytes alone never establish artistry.
    let d25_bindings=verify_d25_png_roster(actual,spec,&trial["policy"],artifacts,b)?;
    let d25_count=d25_bindings.as_ref().map(Vec::len);
    let presented=signed(&judgment["presentation"],"quality-review-presentation",spec,&trust,b)?;
    if presented["trial"]!=judgment["trial"]||presented["slot"]!=slot{return Err("E_EVIDENCE: judgment lacks its actual preceding presentation".into());}
    let d27_count=verify_d27_focal_roster(actual,spec,&trial["policy"],artifacts,b)?;
    for presentation in [&presented["presentation"],&judgment["finalPresentation"]]{
        if presentation["schema"]!="asterion.actual-review-presentation/1"||presentation["slot"]!=slot||
            presentation["visibleNanoseconds"].as_u64().unwrap_or(0)==0||presentation["screen"]["bytes"].as_u64().unwrap_or(0)==0{
            return Err("E_EVIDENCE: actual device presentation observation missing".into());
        }
        decode_hex::<32>(operative::field(&presentation["screen"],"sha256")?)?;
        if presentation["observedArtifacts"]!=judgment["artifacts"]{
            return Err("E_EVIDENCE: viewed bytes lack their actual independent presentation-time artifact observation".into());
        }
        if let Some(scope)=trial["policy"]["deviceScope"].as_object(){
            if scope.is_empty()||scope.iter().any(|(key,value)|presentation["device"].get(key)!=Some(value)){
                return Err("E_EVIDENCE: signed actual presentation differs from its frozen device scope".into());
            }
        }
        crate::native_d29_preflight::verify_presentation(&trial["policy"],presentation)?;
        if presentation["mode"]=="native"{
            let target=&trial["nativeTargets"][slot];let pin=&presentation["nativePin"];
            if target.is_null()||pin["namespace"]!=target["namespace"]||pin["revision"]!=target["revision"]||pin["namespace"]==spec["reviewerNamespace"]{
                return Err("E_EVIDENCE: viewed native file differs from its frozen review subject".into());
            }
            NamespaceId::from_str(operative::field(target,"namespace")?)?;decode_hex::<32>(operative::field(target,"revision")?)?;
            for descriptor in artifacts.values(){
                if descriptor["namespace"]!=target["namespace"]||descriptor["revision"]!=target["revision"]{
                    return Err("E_EVIDENCE: native inspection belongs to another actual output producer".into());
                }
            }
            let files=actual["native_state"]["files"].as_object().ok_or("E_EVIDENCE: independently observed native product file pins missing")?;
            if !files.values().any(|file|file["namespace"]==target["namespace"]&&file["revision"]==target["revision"]){
                return Err("E_EVIDENCE: native inspection was not part of this independently observed product".into());
            }
        }else if presentation["mode"]!="conventional"{return Err("E_EVIDENCE: unsupported actual review presentation mode".into());}
        if spec["requireBlinded"]==true&&(trial["policy"]["blinded"]!=true||judgment["blinded"]!=true||presentation["producerIdentityShown"]!=false||presentation["mode"]!="conventional"){
            return Err("E_EVIDENCE: the protected quality comparison was not blinded".into());
        }
        if spec["requireNativeInspection"]==true&&(trial["policy"]["requireNativeInspection"]!=true||presentation["mode"]!="native"){
            return Err("E_EVIDENCE: owner UX judgment lacks actual native inspection".into());
        }
    }
    let id=operative::field(spec,"reviewCriterion")?;
    let criteria=trial["policy"]["criteria"].as_array().ok_or("E_TYPE: frozen human criteria")?;
    let mut selected=criteria.iter().filter(|criterion|criterion["id"]==id);
    let criterion=selected.next().ok_or("E_EVIDENCE: actual judgment has no unique frozen criterion")?;
    if selected.next().is_some(){return Err("E_EVIDENCE: actual judgment has no unique frozen criterion".into());}
    let answer=&judgment["answers"][id];
    if answer["state"]!="observed"{return Ok(None);}
    if judgment["finalPresentation"]["mode"]=="conventional"{
        for(artifact,descriptor)in artifacts{
            let observed=&judgment["finalPresentation"]["mediaObserved"][artifact];let mime=operative::field(descriptor,"mediaType")?;
            if observed["decoded"]!=true||((mime.starts_with("audio/")||mime.starts_with("video/"))&&observed["playedMilliseconds"].as_u64().unwrap_or(0)==0){
                return Err("E_EVIDENCE: human quality evidence lacks actual decoding/playback observations".into());
            }
        }
    }
    let loss=if spec["kind"]=="exact"{
        if criterion["kind"]!="approval"{return Err("E_TYPE: exact owner acceptance requires actual approval/rejection".into());}
        if answer["value"].as_bool().ok_or("E_TYPE: actual owner approval")?{0.}else{1.}
    }else{
        if criterion["kind"]!="rating"{return Err("E_TYPE: paired owner quality requires the frozen rating scale".into());}
        let min=number(&criterion["minimum"])?;let max=number(&criterion["maximum"])?;let score=number(&answer["value"])?;
        if min>=max||score<min||score>max{return Err("E_RANGE: protected owner judgment scale".into());}
        match criterion["direction"].as_str(){Some("higher")=>(max-score)/(max-min),Some("lower")=>(score-min)/(max-min),_=>return Err("E_TYPE: frozen rating direction".into())}
    };
    measured(loss,1,json!({"reviewer":spec["reviewerNamespace"],"role":spec["reviewerRole"],"policyDigest":digest,
        "judgmentDigest":review["judgment"]["digest"],"criterion":id,"blinded":judgment["blinded"],"d25DistinctExactPngRoles":d25_count,
        "d25DistinctDecodedPngRoles":d25_count,"d25PngBindings":d25_bindings,
        "observation":"authenticated human judgment of exact independently observed outputs","objectiveQualityProof":false,
        "d27FocalReviewedVersions":d27_count}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use ed25519_dalek::{Signer,SigningKey};
    use std::sync::atomic::AtomicBool;
    const OWNER:&str="20000000-0000-4000-8000-000000000001";
    const SUBJECT:&str="30000000-0000-4000-8000-000000000001";
    fn hex(bytes:&[u8])->String{bytes.iter().map(|b|format!("{b:02x}")).collect()}
    fn envelope(key:&SigningKey,domain:&str,body:&Value)->Result<Value>{
        let digest=operative::digest(domain,body)?;
        Ok(json!({"issuer":OWNER,"domain":domain,"body":body,"digest":digest,
            "proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}}))
    }
    // These are adversarial signature/association unit fixtures, not owner
    // reviews or evidence of any product's empirical quality.
    fn fixture()->Result<(Value,Value,Value)>{
        let key=SigningKey::from_bytes(&[31;32]);
        let spec=json!({"metric":"owner_ux_review","kind":"exact","reviewerNamespace":OWNER,"reviewerKeys":[hex(&key.verifying_key().to_bytes())],
            "reviewerRole":"owner","reviewCriterion":"usable","requireBlinded":false,"requireNativeInspection":true,"maximumElements":32});
        let artifacts=json!({"output":{"sha256":"11".repeat(32),"bytes":48,"mediaType":"image/png","namespace":SUBJECT,"revision":"22".repeat(32)}});
        let policy=json!({"task":"actual-assigned-trial","evidence":"heldout-source","independentGroup":"subject-family","metric":"owner_ux_review",
            "reviewerRole":"owner","requireNativeInspection":true,"requiredArtifactIds":["output"],"criteria":[{"id":"usable","kind":"approval"}]});
        let digest=operative::digest("quality-review-policy",&policy)?;
        let pin=json!({"namespace":SUBJECT,"revision":"22".repeat(32)});
        let trial=json!({"policy":policy,"policyDigest":digest,"slots":{"opaque-1":artifacts},"nativeTargets":{"opaque-1":pin}});
        let id=operative::digest("quality-review-trial",&trial)?;
        let view=json!({"schema":"asterion.actual-review-presentation/1","slot":"opaque-1","mode":"native","visibleNanoseconds":5,
            "screen":{"sha256":"33".repeat(32),"bytes":128},"producerIdentityShown":true,"nativePin":pin,"observedArtifacts":artifacts});
        let presentation=envelope(&key,"quality-review-presentation",&json!({"trial":id,"slot":"opaque-1","presentation":view}))?;
        let judgment=json!({"trial":id,"policyDigest":digest,"slot":"opaque-1","task":"actual-assigned-trial","evidence":"heldout-source",
            "independentGroup":"subject-family","metric":"owner_ux_review","reviewerRole":"owner","sourceRole":"actual-human-judgment-of-presented-artifacts",
            "artifacts":artifacts,"presentation":presentation,"finalPresentation":view,"blinded":false,"answers":{"usable":{"state":"observed","value":true}}});
        let actual=json!({"reviewArtifacts":artifacts,"native_state":{"files":{"subject":pin}},"protectedOwnerReview":{"trial":envelope(&key,"quality-review-trial",&trial)?,
            "judgment":envelope(&key,"quality-review-judgment",&judgment)?}});
        let truth=json!({"policyDigest":digest,"task":"actual-assigned-trial","evidence":"heldout-source","independentGroup":"subject-family","metric":"owner_ux_review"});
        Ok((actual,truth,spec))
    }
    fn observed(actual:&Value,truth:&Value,spec:&Value)->Result<Option<Measurement>>{
        let cancelled=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&cancelled);
        measure(actual,truth,spec,&mut b)
    }
    #[test]fn a_candidate_quality_flag_cannot_supply_a_human_judgment()->Result<()>{
        let(_,truth,spec)=fixture()?;assert!(observed(&json!({"complete":true,"quality":1.,"ownerApproved":true}),&truth,&spec)?.is_none());Ok(())
    }
    #[test]fn actual_judgment_requires_exact_independently_observed_artifact_bytes()->Result<()>{
        let(mut actual,truth,spec)=fixture()?;assert_eq!(observed(&actual,&truth,&spec)?.ok_or("missing actual judgment")?.loss,0.);
        actual["reviewArtifacts"]["output"]["sha256"]=json!("44".repeat(32));assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    #[test]fn d27_focal_proof_cannot_reuse_a_staged_resolver_or_another_versions_image()->Result<()>{
        let(mut actual,_,mut spec)=fixture()?;
        spec["requireNativeInspection"]=json!(false);
        let revision="22".repeat(32);
        let proof=json!({"studyStep":"render-theme","rule":"mandatory-focal","themeNamespace":SUBJECT,
            "themeRevision":revision,"versions":[{"version":"one","artifact":"first"},{"version":"two","artifact":"second"}]});
        spec["d27FocalProof"]=proof.clone();
        let policy=json!({"d27FocalProof":proof,"requireNativeInspection":false,"requiredArtifactIds":["first","second"]});
        let first=actual["reviewArtifacts"]["output"].clone();
        let mut second=first.clone();second["sha256"]=json!("44".repeat(32));
        let artifacts=json!({"first":first,"second":second});
        let roster=artifacts.as_object().ok_or("test D27 artifact roster")?;
        let source=|version|json!({"namespace":SUBJECT,"revision":revision,"version":version,"mandatoryRules":["mandatory-focal"]});
        actual["native_state"]["steps"]=json!({"render-theme":{"result":{"state":"staged-for-native-reconciliation"}}});
        let cancelled=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancelled);
        assert!(verify_d27_focal_roster(&actual,&spec,&policy,roster,&mut b).is_err());
        actual["native_state"]["steps"]["render-theme"]["result"]=json!({"realizations":[
            {"selection":{"version":"one"},"themeSource":source("one"),
             "renderedArtifact":{"id":"generated-resource-a","sha256":first["sha256"]},"provenance":{"sha256":first["sha256"]}},
            {"selection":{"version":"two"},"themeSource":source("two"),
             "renderedArtifact":{"id":"generated-resource-b","sha256":second["sha256"]},"provenance":{"sha256":second["sha256"]}}]});
        assert_eq!(verify_d27_focal_roster(&actual,&spec,&policy,roster,&mut b)?,Some(2));
        actual["native_state"]["steps"]["render-theme"]["result"]["realizations"][1]["renderedArtifact"]["sha256"]=first["sha256"].clone();
        assert!(verify_d27_focal_roster(&actual,&spec,&policy,roster,&mut b).is_err());
        Ok(())
    }
    #[test]fn changing_an_answer_or_reusing_it_for_another_task_is_rejected()->Result<()>{
        let(mut actual,mut truth,spec)=fixture()?;actual["protectedOwnerReview"]["judgment"]["body"]["answers"]["usable"]["value"]=json!(false);
        assert!(observed(&actual,&truth,&spec).is_err());let(actual,_,_)=fixture()?;truth["task"]=json!("another-case");assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    #[test]fn uncertainty_and_revocation_cannot_be_turned_into_approval()->Result<()>{
        let(mut actual,mut truth,spec)=fixture()?;let key=SigningKey::from_bytes(&[31;32]);
        let mut judgment=actual["protectedOwnerReview"]["judgment"]["body"].clone();judgment["answers"]["usable"]=json!({"state":"uncertain","value":null});
        actual["protectedOwnerReview"]["judgment"]=envelope(&key,"quality-review-judgment",&judgment)?;
        assert!(observed(&actual,&truth,&spec)?.is_none());truth["revokedReviewerKeys"]=spec["reviewerKeys"].clone();assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    #[test]fn native_inspection_does_not_claim_a_blinded_comparison()->Result<()>{
        let(actual,truth,mut spec)=fixture()?;spec["requireBlinded"]=json!(true);assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    #[test]fn a_validly_signed_judgment_cannot_inspect_another_native_revision()->Result<()>{
        let(mut actual,truth,spec)=fixture()?;let key=SigningKey::from_bytes(&[31;32]);
        let mut judgment=actual["protectedOwnerReview"]["judgment"]["body"].clone();
        judgment["finalPresentation"]["nativePin"]["revision"]=json!("55".repeat(32));
        actual["protectedOwnerReview"]["judgment"]=envelope(&key,"quality-review-judgment",&judgment)?;
        assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    #[test]fn native_review_requires_the_actual_observed_product_pin_and_viewed_bytes()->Result<()>{
        let(mut actual,truth,spec)=fixture()?;
        actual["native_state"]["files"]["subject"]["revision"]=json!("66".repeat(32));
        assert!(observed(&actual,&truth,&spec).is_err());
        let(mut actual,truth,spec)=fixture()?;let key=SigningKey::from_bytes(&[31;32]);
        let mut judgment=actual["protectedOwnerReview"]["judgment"]["body"].clone();
        judgment["finalPresentation"]["observedArtifacts"]["output"]["sha256"]=json!("77".repeat(32));
        actual["protectedOwnerReview"]["judgment"]=envelope(&key,"quality-review-judgment",&judgment)?;
        assert!(observed(&actual,&truth,&spec).is_err());Ok(())
    }
    fn blinded_d25_trial(duplicate:bool)->Result<(Value,Value,Value)>{
        let(mut actual,mut truth,mut spec)=fixture()?;
        let key=SigningKey::from_bytes(&[31;32]);
        let roster=json!(["realization-a","realization-b","realization-c"]);
        spec["d25BlindPngRoles"]=roster.clone();
        spec["requireBlinded"]=json!(true);
        spec["requireNativeInspection"]=json!(false);
        let mut trial=actual["protectedOwnerReview"]["trial"]["body"].clone();
        let mut artifacts=serde_json::Map::new();
        for(index,role)in roster.as_array().ok_or("D25 fixture roles")?.iter().enumerate(){
            let mut item=actual["reviewArtifacts"]["output"].clone();
            let seed=if duplicate&&index==2{11}else{11+index};
            item["sha256"]=json!(format!("{seed:02x}").repeat(32));
            artifacts.insert(role.as_str().ok_or("D25 fixture role")?.to_owned(),item);
        }
        let artifacts=Value::Object(artifacts);
        trial["policy"]["blinded"]=json!(true);
        trial["policy"]["requireNativeInspection"]=json!(false);
        trial["policy"]["d25BlindPngRoles"]=roster.clone();
        trial["policy"]["requiredArtifactIds"]=roster;
        trial["policyDigest"]=json!(operative::digest("quality-review-policy",&trial["policy"])?);
        trial["slots"]["opaque-1"]=artifacts.clone();
        let id=operative::digest("quality-review-trial",&trial)?;
        let mut judgment=actual["protectedOwnerReview"]["judgment"]["body"].clone();
        judgment["policyDigest"]=trial["policyDigest"].clone();
        judgment["trial"]=json!(id);
        judgment["blinded"]=json!(true);
        judgment["artifacts"]=artifacts.clone();
        let mut view=judgment["finalPresentation"].clone();
        view["mode"]=json!("conventional");
        view["producerIdentityShown"]=json!(false);
        view["observedArtifacts"]=artifacts.clone();
        view["mediaObserved"]=json!({"realization-a":{"decoded":true},"realization-b":{"decoded":true},"realization-c":{"decoded":true}});
        judgment["finalPresentation"]=view.clone();
        judgment["presentation"]=envelope(&key,"quality-review-presentation",&json!({"trial":id,"slot":"opaque-1","presentation":view}))?;
        truth["policyDigest"]=trial["policyDigest"].clone();
        for (i,(id,item)) in artifacts.as_object().ok_or("D25 fixture artifacts")?.iter().enumerate(){
            actual["conventional"][id.as_str()]=json!({"identity":id,"mediaType":item["mediaType"],"namespace":item["namespace"],
                "revision":item["revision"],"sha256":item["sha256"],"size":item["bytes"],
                "decoded":{"decoder":"independent-pillow/1","frames":[{"width":16,"height":16,"rgbaSha256":format!("{:02x}",i+1).repeat(32)}]}});
        }
        actual["reviewArtifacts"]=artifacts;
        actual["protectedOwnerReview"]["trial"]=envelope(&key,"quality-review-trial",&trial)?;
        actual["protectedOwnerReview"]["judgment"]=envelope(&key,"quality-review-judgment",&judgment)?;
        Ok((actual,truth,spec))
    }
    #[test]fn d25_rejects_duplicate_exact_outputs_even_with_a_signed_blind_approval()->Result<()>{
        let(actual,truth,spec)=blinded_d25_trial(true)?;
        assert!(observed(&actual,&truth,&spec).err().ok_or("D25 duplicate admitted")?.to_string().contains("identical actual PNG bytes"));
        let(actual,truth,mut spec)=blinded_d25_trial(false)?;
        assert_eq!(observed(&actual,&truth,&spec)?.ok_or("D25 fixture review missing")?.loss,0.);
        let mut same=actual.clone();
        let digest=same["conventional"]["realization-a"]["decoded"]["frames"][0]["rgbaSha256"].clone();
        same["conventional"]["realization-c"]["decoded"]["frames"][0]["rgbaSha256"]=digest;
        assert!(observed(&same,&truth,&spec).err().ok_or("D25 re-encoded duplicate admitted")?.to_string().contains("identical independently decoded D25 pixels"));
        spec["d25BlindPngRoles"]=json!(["realization-a","realization-b","different-role"]);
        assert!(observed(&actual,&truth,&spec).is_err());
        Ok(())
    }
    #[test]fn cryptographic_work_is_admitted_before_review_verification()->Result<()>{
        let(actual,truth,spec)=fixture()?;let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:SIGNATURE_WORK-1,memory_bytes:16<<20,..Default::default()},&cancel);
        let memory=b.limits.memory_bytes;assert!(measure(&actual,&truth,&spec,&mut b).is_err());
        assert_eq!(b.limits.memory_bytes,memory);assert!(b.work<SIGNATURE_WORK);Ok(())
    }
}
