//! Actual owner judgments bound to independently re-read artifacts and device
//! observations. A signed opinion records who judged what; it is not a claim
//! that a codec, candidate flag or objective proxy proves perceptual quality.
use super::*;

const POLICY:&str="asterion.quality-review-policy/1";
// Match the native input writer's admitted Ed25519 work unit. A successful
// proof check, signing operation and signing-key derivation each cost one.
const SIGNATURE_WORK:u64=6_400_000;
fn reserve(bytes:u64,b:&mut Budget<'_>)->Result<()>{
    b.charge(bytes.div_ceil(64)+1,0)?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate retained owner-review records")?;Ok(())
}
fn retain(value:&Value,b:&mut Budget<'_>)->Result<()>{
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    reserve(bytes,b)
}
fn copies(values:&[&Value],extra:u64,b:&mut Budget<'_>)->Result<()>{
    let mut bytes=extra;for value in values{bytes=bytes.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: review retained copies")?;}
    reserve(bytes,b)
}
fn scratch(value:&Value,copies:u64,b:&mut Budget<'_>)->Result<()>{
    let(native,encoded)=crate::native_program::canonical_extent(value,b.limits.memory_bytes,0)?;
    if native.checked_add(encoded).and_then(|n|n.checked_mul(copies)).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: review canonical/signature workspace".into());
    }
    b.charge(encoded.checked_mul(copies).ok_or("E_LIMIT: review canonical work")?,0)
}
fn sign(authority:&Authority,domain:&str,body:&Value,b:&mut Budget<'_>)->Result<Value>{
    scratch(body,3,b)?;b.charge(SIGNATURE_WORK,0)?;
    let envelope=authority.envelope(domain,body)?;retain(&envelope,b)?;Ok(envelope)
}
fn bounded_text<'a>(value:&'a Value,key:&str,maximum:usize)->Result<&'a str>{
    let text=operative::field(value,key)?;if text.is_empty()||text.len()>maximum{return Err("E_TYPE: bounded review text".into());}Ok(text)
}
fn object<'a>(value:&'a Value)->Result<&'a serde_json::Map<String,Value>>{
    value.as_object().ok_or_else(||"E_TYPE: review mapping".into())
}
fn positive(value:&Value)->Result<u64>{value.as_u64().filter(|n|*n>0).ok_or_else(||"E_TYPE: positive review bound".into())}
fn policy(value:&Value,b:&mut Budget<'_>)->Result<String>{
    if value["schema"]!=POLICY{return Err("E_TYPE: independently frozen review policy".into());}
    for key in ["id","task","evidence","independentGroup","metric","reviewerRole"]{bounded_text(value,key,1024)?;}
    bounded_text(value,"instructions",32768)?;
    if !value["blinded"].is_boolean()||!value["requireNativeInspection"].is_boolean(){return Err("E_TYPE: explicit review presentation scope".into());}
    if value["blinded"]==true&&value["requireNativeInspection"]==true{return Err("E_CONFLICT: one review cannot require both anonymous conventional media and identified native inspection".into());}
    let rows=value["criteria"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=256).ok_or("E_TYPE: bounded actual review criteria")?;
    let mut ids=BTreeSet::new();for row in rows{
        b.charge(1,0)?;if !ids.insert(bounded_text(row,"id",256)?){return Err("E_CONFLICT: repeated review criterion".into());}
        bounded_text(row,"label",4096)?;
        match operative::field(row,"kind")?{
            "approval"=>{},"rating"=>{
                let min=row["minimum"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: review scale minimum")?;
                let max=row["maximum"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: review scale maximum")?;
                if min>=max||!matches!(row["direction"].as_str(),Some("higher"|"lower")){return Err("E_RANGE: frozen owner rating scale".into());}
            },_=>return Err("E_TYPE: owner approval or bounded rating criterion".into()),
        }
    }
    let outputs=value["requiredArtifactIds"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=1024).ok_or("E_TYPE: actual artifacts required for review")?;
    let mut unique=BTreeSet::new();for output in outputs{if !unique.insert(output.as_str().filter(|v|!v.is_empty()&&v.len()<=1024).ok_or("E_TYPE: review artifact role")?){return Err("E_CONFLICT: repeated review artifact".into());}}
    if let Some(roster)=value.get("d25BlindPngRoles"){
        let roles=roster.as_array().filter(|roles|roles.len()==3&&value["blinded"]==true)
            .ok_or("E_EVIDENCE: D25 requires three frozen blinded PNG output roles")?;
        for (index,role) in roles.iter().enumerate(){
            b.charge(1,0)?;
            if role.as_str().is_none_or(|id|!unique.contains(id))||roles[..index].contains(role){
                return Err("E_EVIDENCE: D25 blinded PNG roles must be distinct actual required outputs".into());
            }
        }
    }
    if positive(&value["maximumSlots"])? >256{return Err("E_RESOURCE_EXHAUSTED: bounded review allocation".into());}
    crate::native_d29_preflight::validate_policy(value)?;
    scratch(value,2,b)?;
    operative::digest("quality-review-policy",value)
}

/// Exact bytes are re-read by the independent authority, using its host grant.
/// Hashes in a candidate report cannot stand in for these source observations.
fn actual_file(path:&Path,expected:&Value,maximum:u64,b:&mut Budget<'_>)->Result<()>{
    let size=positive(&expected["bytes"])?;let sha=operative::field(expected,"sha256")?;decode_hex::<32>(sha)?;
    if size>maximum||size>b.limits.read_bytes.saturating_sub(b.read_bytes)||b.limits.memory_bytes<131072{
        return Err("E_RESOURCE_EXHAUSTED: actual review artifact read".into());
    }
    if !path.is_absolute()||path.canonicalize()?!=path{return Err("E_PATH: exact host-granted review file".into());}
    let metadata=std::fs::symlink_metadata(path)?;if !metadata.is_file()||metadata.file_type().is_symlink()||metadata.len()!=size{return Err("E_EVIDENCE: actual review source extent".into());}
    let mut file=File::open(path)?;let before=file.metadata()?;let mut digest=Sha256::new();let mut block=[0;65536];let mut total=0u64;
    loop{
        b.check()?;let take=usize::try_from((size.saturating_sub(total)+1).min(block.len()as u64))?;
        b.charge(take as u64,take as u64)?;let n=file.read(&mut block[..take])?;
        if n==0{break;}total=total.checked_add(n as u64).ok_or("E_LIMIT: review input extent")?;
        if total>size{return Err("E_EVIDENCE: review artifact changed while reading".into());}digest.update(&block[..n]);
    }
    let after=file.metadata()?;
    if total!=size||before.len()!=after.len()||before.modified()?!=after.modified()?||format!("{:x}",digest.finalize())!=sha{
        return Err("E_INTEGRITY: independently observed review artifact differs".into());
    }
    Ok(())
}
fn read(authority:&Authority,name:&str,domain:&str,b:&mut Budget<'_>)->Result<Value>{
    let value=operative::transactions::read_json_bounded(&authority.root.join(name),b.limits.memory_bytes.min(64<<20)/4,b)?;
    retain(&value,b)?;scratch(&value,2,b)?;b.charge(SIGNATURE_WORK,0)?;
    if value["issuer"]!=authority.namespace||value["domain"]!=domain{return Err("E_AUTHORITY: review record scope".into());}
    let digest=verify_statement(&authority.trust,&authority.namespace,domain,&value["body"],&value["proof"])?;
    if value["digest"]!=digest{return Err("E_INTEGRITY: retained owner-review envelope".into());}Ok(value)
}
fn artifact(descriptor:&Value,reviewer:&str)->Result<Value>{
    let namespace=bounded_text(descriptor,"namespace",256)?;NamespaceId::from_str(namespace)?;
    if namespace==reviewer{return Err("E_AUTHORITY: candidate cannot be its own quality reviewer".into());}
    let revision=bounded_text(descriptor,"revision",64)?;decode_hex::<32>(revision)?;
    let sha=bounded_text(descriptor,"sha256",64)?;decode_hex::<32>(sha)?;
    Ok(json!({"namespace":namespace,"revision":revision,"sha256":sha,
        "bytes":positive(&descriptor["bytes"])?,"mediaType":bounded_text(descriptor,"mediaType",256)?}))
}
fn target_pin(target:&Value,artifacts:&serde_json::Map<String,Value>,reviewer:&str)->Result<Value>{
    let namespace=bounded_text(target,"namespace",256)?;NamespaceId::from_str(namespace)?;
    let revision=bounded_text(target,"revision",64)?;decode_hex::<32>(revision)?;
    if namespace==reviewer{return Err("E_AUTHORITY: reviewer cannot inspect itself as the candidate".into());}
    for descriptor in artifacts.values(){
        if descriptor["namespace"]!=namespace||descriptor["revision"]!=revision{return Err("E_EVIDENCE: native review target differs from the actual artifact producer".into());}
    }
    // The independently signed trial contains identity only, never host paths.
    Ok(json!({"namespace":namespace,"revision":revision}))
}
fn retained_assignment(authority:&Authority,assigned:&Value,trial:&Value,b:&mut Budget<'_>)->Result<()>{
    let expected=object(&trial["slots"])?;let current=object(&assigned["artifactSets"])?;
    if current.len()!=expected.len(){return Err("E_CONFLICT: actual review allocation changed on recovery".into());}
    for(slot,artifacts)in current{
        b.charge(1,0)?;let original=object(expected.get(slot).ok_or("E_CONFLICT: review slot changed")?)?;
        let current=object(artifacts)?;if current.len()!=original.len(){return Err("E_CONFLICT: review artifact set changed".into());}
        for(id,descriptor)in current{if original.get(id)!=Some(&artifact(descriptor,&authority.namespace)?){return Err("E_CONFLICT: actual review output pin changed on recovery".into());}}
        let target=assigned["nativeTargets"].get(slot);let frozen=trial["nativeTargets"].get(slot);
        match(target,frozen){
            (Some(target),Some(frozen))=>if target_pin(target,current,&authority.namespace)?!=*frozen{return Err("E_CONFLICT: native review target changed on recovery".into());},
            (None,None)=>{},_=>return Err("E_CONFLICT: native review target scope changed on recovery".into()),
        }
    }
    if assigned["nativeTargets"].as_object().is_some_and(|targets|targets.keys().any(|slot|!current.contains_key(slot))){return Err("E_SCOPE: native target has no allocated review slot".into());}
    Ok(())
}
fn name(prefix:&str,trial:&str,slot:&str)->Result<String>{Ok(format!("quality-{prefix}-{}.json",operative::digest("quality-review-slot",&json!({"trial":trial,"slot":slot}))?))}
fn trial(authority:&Authority,assigned:&Value,b:&mut Budget<'_>)->Result<(String,Value)>{
    let digest=policy(&assigned["policy"],b)?;
    let envelope=read(authority,&format!("quality-allocation-{digest}.json"),"quality-review-trial",b)?;
    if envelope["body"]["policy"]!=assigned["policy"]{return Err("E_CONFLICT: review rubric changed after allocation".into());}
    retained_assignment(authority,assigned,&envelope["body"],b)?;
    let id=operative::digest("quality-review-trial",&envelope["body"])?;Ok((id,envelope))
}
fn screen(authority:&Authority,q:&Value,assigned:&Value,trial:&Value,slot:&str,b:&mut Budget<'_>)->Result<Value>{
    let p=&q["presentation"];
    if p["schema"]!="asterion.actual-review-presentation/1"||p["slot"]!=slot{return Err("E_EVIDENCE: actual displayed review slot required".into());}
    if !matches!(p["mode"].as_str(),Some("conventional"|"native"))||p["device"].as_object().is_none_or(|v|v.is_empty()){
        return Err("E_EVIDENCE: actual presentation mode and device observations required".into());
    }
    let blind=trial["policy"]["blinded"]==true;
    if blind&&(p["mode"]!="conventional"||p["producerIdentityShown"]!=false){return Err("E_EVIDENCE: blinded review requires the neutral conventional presentation".into());}
    if trial["policy"]["requireNativeInspection"]==true&&p["mode"]!="native"{return Err("E_EVIDENCE: actual native inspection required".into());}
    if let Some(scope)=trial["policy"]["deviceScope"].as_object(){
        if scope.is_empty()||scope.iter().any(|(key,value)|p["device"].get(key)!=Some(value)){
            return Err("E_EVIDENCE: actual presentation differs from its frozen device scope".into());
        }
    }
    let hash=operative::field(&p["screen"],"sha256")?;decode_hex::<32>(hash)?;
    let directory=PathBuf::from(operative::field(assigned,"evidenceDirectory")?);
    let expected=json!({"sha256":hash,"bytes":positive(&p["screen"]["bytes"])?});
    actual_file(&directory.join(format!("screen-{hash}.png")),&expected,positive(&assigned["maximumScreenBytes"])?,b)?;
    // Opening-granted files are independently re-read for every actual viewing
    // and judgment, including resumed presentations. A screenshot or a prior
    // allocation cannot certify that mutable source files still match.
    let artifacts=object(&trial["slots"][slot])?;
    for(id,descriptor)in artifacts{
        let path=Path::new(assigned["artifactFiles"][slot][id].as_str().ok_or("E_PERMISSION: current actual review source path was not granted")?);
        actual_file(path,descriptor,positive(&assigned["maximumArtifactBytes"])?,b)?;
    }
    if p["mode"]=="native"{
        let target=&assigned["nativeTargets"][slot];let pin=&p["nativePin"];
        let frozen=&trial["nativeTargets"][slot];
        if frozen.is_null()||target_pin(target,artifacts,&authority.namespace)?!=*frozen||
            pin["namespace"]!=frozen["namespace"]||pin["revision"]!=frozen["revision"]||pin["namespace"]==authority.namespace{
            return Err("E_EVIDENCE: the visible native file is not the independent assigned subject".into());
        }
        let actual=pinned_source(operative::field(target,"path")?,operative::field(target,"revision")?,&authority.trust,b)?;
        if actual.manifest().manifest.namespace.to_string()!=operative::field(target,"namespace")?{return Err("E_EVIDENCE: actual native inspection owner".into());}
    }else{
        let displayed=p["artifacts"].as_array().ok_or("E_EVIDENCE: actual displayed artifact selection")?;
        let expected=object(&trial["slots"][slot])?;
        let actual:BTreeSet<_>=displayed.iter().map(|v|v.as_str().ok_or("E_TYPE: displayed artifact id")).collect::<std::result::Result<_,_>>()?;
        if actual.len()!=displayed.len()||actual!=expected.keys().map(String::as_str).collect(){return Err("E_EVIDENCE: not every assigned artifact was presented".into());}
    }
    if positive(&p["visibleNanoseconds"])?==0{return Err("E_EVIDENCE: no actual viewing interval".into());}
    let preflight=crate::native_d29_preflight::read(assigned,&trial["policy"],b)?;
    copies(&[p,&trial["slots"][slot]],4096,b)?;
    let mut observed=p.clone();observed["observedArtifacts"]=trial["slots"][slot].clone();
    observed.as_object_mut().ok_or("E_TYPE: actual review presentation")?.remove("observedD29PhysicalPreflight");
    if let Some(preflight)=preflight{observed["observedD29PhysicalPreflight"]=preflight;}
    Ok(observed)
}

pub(super) fn request(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let memory=b.limits.memory_bytes;
    let result=request_inner(q,b);b.limits.memory_bytes=memory;
    let result=result?;b.output(&result)?;Ok(result)
}
fn request_inner(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    if q["reviewGrant"]!=true||q["evaluationGrant"]!=true||q["executionAuthorized"]!=true{return Err("E_PERMISSION: protected human review phase".into());}
    let request=&q["request"];let operation=operative::field(request,"operation")?;
    // Fixed collection/criterion/key bookkeeping lives for this request. The
    // larger decoded envelopes are admitted separately as each is read.
    reserve(65536,b)?;
    let assigned=&q["assignedPlan"];let policy_digest=policy(&assigned["policy"],b)?;
    if operation!="result"{b.charge(SIGNATURE_WORK,0)?;}
    let authority=Authority::open(q,operation!="result",b)?;
    let result=authority.exclusive(||->Result<Value>{
        if operation=="start"{
            let slots=object(&assigned["artifactSets"])?;
            if slots.is_empty()||slots.len()as u64>positive(&assigned["policy"]["maximumSlots"])?{return Err("E_RESOURCE_EXHAUSTED: frozen actual review slots".into());}
            let required:BTreeSet<_>=assigned["policy"]["requiredArtifactIds"].as_array().ok_or("E_TYPE: required review artifacts")?.iter()
                .map(|v|v.as_str().ok_or("E_TYPE: artifact id")).collect::<std::result::Result<_,_>>()?;
            let mut observed=serde_json::Map::new();let mut native_targets=serde_json::Map::new();
            for(slot,artifacts)in slots{
                reserve(2048+slot.len()as u64,b)?;
                if slot.is_empty()||slot.len()>128{return Err("E_TYPE: opaque bounded presentation slot".into());}
                let artifacts=object(artifacts)?;
                if artifacts.keys().map(String::as_str).collect::<BTreeSet<_>>()!=required{return Err("E_EVIDENCE: every required artifact must be independently read".into());}
                let mut actual=serde_json::Map::new();
                for(id,descriptor)in artifacts{
                    reserve(4096+id.len()as u64,b)?;
                    let descriptor=artifact(descriptor,&authority.namespace)?;
                    let path=Path::new(assigned["artifactFiles"][slot][id].as_str().ok_or("E_PERMISSION: actual source path was not granted")?);
                    actual_file(path,&descriptor,positive(&assigned["maximumArtifactBytes"])?,b)?;
                    actual.insert(id.clone(),descriptor);
                }
                if let Some(target)=assigned["nativeTargets"].get(slot){
                    let pin=target_pin(target,artifacts,&authority.namespace)?;native_targets.insert(slot.clone(),pin);
                }else if assigned["policy"]["requireNativeInspection"]==true{return Err("E_EVIDENCE: native review requires its exact opening-assigned file pin".into());}
                observed.insert(slot.clone(),Value::Object(actual));
            }
            let observed=Value::Object(observed);let native_targets=Value::Object(native_targets);
            copies(&[&assigned["policy"],&observed,&native_targets],4096,b)?;
            let body=json!({"schema":"asterion.quality-review-trial/1","policyDigest":policy_digest,"policy":assigned["policy"],"slots":observed,"nativeTargets":native_targets});
            retained_assignment(&authority,assigned,&body,b)?;
            let envelope=sign(&authority,"quality-review-trial",&body,b)?;
            authority.new_file(&format!("quality-allocation-{policy_digest}.json"),&envelope,b)?;
            // The public review surface exposes opaque slots and the rubric.
            // Producer ownership, filenames and paired side assignment remain
            // in the independent ledger until all judgments are retained.
            scratch(&body,2,b)?;copies(&[&body["policy"]],65536,b)?;
            return Ok(json!({"review":operative::digest("quality-review-trial",&body)?,"policyDigest":policy_digest,
                "instructions":body["policy"]["instructions"],"criteria":body["policy"]["criteria"],"blinded":body["policy"]["blinded"],
                "observeD29InstalledBuild":crate::native_d29_preflight::applies(&body["policy"]),
                "slots":slots.keys().collect::<Vec<_>>(),"releaseAccepted":false}));
        }
        let(id,envelope)=trial(&authority,assigned,b)?;let body=&envelope["body"];
        if operation=="result"{
            let mut judgments=serde_json::Map::new();let mut pending=Vec::new();
            for slot in object(&body["slots"])?.keys(){
                reserve(1024+slot.len()as u64,b)?;
                let filename=name("judgment",&id,slot)?;
                if authority.root.join(&filename).try_exists()?{judgments.insert(slot.clone(),read(&authority,&filename,"quality-review-judgment",b)?);}
                else{pending.push(slot.clone());}
            }
            // Move retained envelopes into the result. Cloning the aggregate
            // here would double an allocation that can contain many slots.
            let mut result=serde_json::Map::new();result.insert("trial".into(),envelope);
            result.insert("judgments".into(),Value::Object(judgments));result.insert("pending".into(),serde_json::to_value(pending)?);
            result.insert("releaseAccepted".into(),json!(false));return Ok(Value::Object(result));
        }
        let slot=bounded_text(request,"slot",128)?;
        if body["slots"].get(slot).is_none(){return Err("E_SCOPE: presentation is not an allocated review slot".into());}
        if operation=="present"{
            let filename=name("presentation",&id,slot)?;
            let actual=screen(&authority,request,assigned,body,slot,b)?;
            if authority.root.join(&filename).try_exists()?{
                // A cancelled/restarted UI resumes the same allocated sample.
                // Retain the first actual presentation; final viewing evidence
                // is captured anew with the eventual immutable judgment.
                read(&authority,&filename,"quality-review-presentation",b)?;
                return Ok(json!({"review":id,"slot":slot,"presented":true,"resumed":true,"releaseAccepted":false}));
            }
            copies(&[&actual],2048,b)?;
            let observed=json!({"trial":id,"slot":slot,"presentation":actual});
            authority.new_file(&filename,&sign(&authority,"quality-review-presentation",&observed,b)?,b)?;
            return Ok(json!({"review":id,"slot":slot,"presented":true,"releaseAccepted":false}));
        }
        if operation!="judge"{return Err("E_UNSUPPORTED: actual owner review operation".into());}
        let presented=read(&authority,&name("presentation",&id,slot)?,"quality-review-presentation",b)?;
        let final_view=screen(&authority,request,assigned,body,slot,b)?;
        let answers=object(&request["answers"])?;let criteria=body["policy"]["criteria"].as_array().ok_or("E_TYPE: retained criteria")?;
        if answers.len()!=criteria.len(){return Err("E_EVIDENCE: answer every criterion or explicitly retain uncertainty".into());}
        for criterion in criteria{
            let cid=operative::field(criterion,"id")?;let answer=&request["answers"][cid];bounded_text(answer,"state",64)?;
            match operative::field(answer,"state")?{
                "observed"=>if criterion["kind"]=="approval"{
                    if !answer["value"].is_boolean(){return Err("E_TYPE: actual approval or rejection".into());}
                }else{
                    let rating=answer["value"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: actual owner rating")?;
                    if rating<criterion["minimum"].as_f64().ok_or("E_TYPE: frozen rating minimum")?||rating>criterion["maximum"].as_f64().ok_or("E_TYPE: frozen rating maximum")?{
                        return Err("E_RANGE: owner rating exceeds the frozen scale".into());
                    }
                },
                "uncertain"|"not-observed"|"inapplicable"=>{if !answer["value"].is_null(){return Err("E_EVIDENCE: missing/uncertain observations cannot carry an invented score".into());}},
                _=>return Err("E_TYPE: actual owner observation state".into()),
            }
            if answer.get("comment").is_some_and(|v|v.as_str().is_none_or(|s|s.len()>32768)){return Err("E_RESOURCE_EXHAUSTED: owner review comment".into());}
        }
        if final_view["mode"]=="conventional"&&answers.values().any(|answer|answer["state"]=="observed"){
            for(artifact,descriptor)in object(&body["slots"][slot])?{
                let observed=&final_view["mediaObserved"][artifact];let mime=operative::field(descriptor,"mediaType")?;
                if observed["decoded"]!=true||((mime.starts_with("audio/")||mime.starts_with("video/"))&&observed["playedMilliseconds"].as_u64().unwrap_or(0)==0){
                    return Err("E_EVIDENCE: an actual quality judgment requires decoded content and observed playback where applicable".into());
                }
            }
        }
        copies(&[&presented,&final_view,&request["answers"],&body["slots"][slot],&body["policy"]],8192,b)?;
        let judgment=json!({"schema":"asterion.quality-review-judgment/1","trial":id,"policyDigest":policy_digest,"slot":slot,
            "task":body["policy"]["task"],"evidence":body["policy"]["evidence"],"independentGroup":body["policy"]["independentGroup"],
            "metric":body["policy"]["metric"],"reviewerRole":body["policy"]["reviewerRole"],"artifacts":body["slots"][slot],
            "presentation":presented,"finalPresentation":final_view,"answers":request["answers"],"blinded":body["policy"]["blinded"],
            "sourceRole":"actual-human-judgment-of-presented-artifacts","releaseAccepted":false});
        let signed=sign(&authority,"quality-review-judgment",&judgment,b)?;
        authority.new_file(&name("judgment",&id,slot)?,&signed,b)?;
        scratch(&judgment,2,b)?;
        Ok(json!({"review":id,"slot":slot,"recorded":true,"judgmentDigest":operative::digest("quality-review-judgment",&judgment)?,"releaseAccepted":false}))
    })?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    const REVIEWER:&str="20000000-0000-4000-8000-000000000001";
    const SUBJECT:&str="30000000-0000-4000-8000-000000000001";
    #[test]fn a_native_target_is_a_path_free_exact_artifact_origin()->Result<()>{
        let target=json!({"namespace":SUBJECT,"revision":"22".repeat(32),"path":"/host/private/subject.asterion"});
        let mut artifacts=json!({"output":{"namespace":SUBJECT,"revision":"22".repeat(32)}});
        let pin=target_pin(&target,object(&artifacts)?,REVIEWER)?;
        assert_eq!(pin,json!({"namespace":SUBJECT,"revision":"22".repeat(32)}));
        artifacts["output"]["revision"]=json!("33".repeat(32));
        assert!(target_pin(&target,object(&artifacts)?,REVIEWER).is_err());Ok(())
    }
    #[test]fn retained_review_records_share_one_memory_allowance()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{memory_bytes:65536,work:1_000_000,..Default::default()},&cancel);
        let value=json!({"actual":"x".repeat(40000)});retain(&value,&mut b)?;
        let before=b.limits.memory_bytes;assert!(retain(&value,&mut b).is_err());assert_eq!(b.limits.memory_bytes,before);Ok(())
    }
    #[test]fn denied_review_restores_its_scoped_memory_allowance()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{memory_bytes:1<<20,..Default::default()},&cancel);
        let memory=b.limits.memory_bytes;
        assert!(request(&json!({"reviewGrant":true,"evaluationGrant":true,"executionAuthorized":true,
            "request":{"operation":"start"},"assignedPlan":{"policy":{}}}),&mut b).is_err());
        assert_eq!(b.limits.memory_bytes,memory);Ok(())
    }
}
