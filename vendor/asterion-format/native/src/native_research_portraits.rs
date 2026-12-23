//! Independent original-to-original provisional Character portrait evidence.
//! Actual E08 image-native perception supplies observations. Actual E07
//! assertions bind independent reference originals to a provisional roster
//! identity. The E09 owned comparison mechanism supplies measured support.
//! No provisional Character file is constructed or consulted here.
use super::*;

fn current_source(source:&Value,now:u64)->bool{
    source["notBefore"].as_u64().is_some_and(|n|n<=now)&&source["expires"].as_u64().is_some_and(|n|n>now)&&
        source["purposes"].as_array().is_some_and(|v|v.iter().any(|p|p=="research"))
}
fn work_groups(source:&Value)->Option<BTreeSet<String>>{
    let rows=source["groups"].as_array()?;
    if rows.is_empty()||rows.len()>4096{return None;}
    let mut groups=BTreeSet::new();
    for row in rows{groups.insert(row.as_str().filter(|s|!s.is_empty()&&s.len()<=4096)?.to_owned());}
    Some(groups)
}
fn independent_sources(left:&Value,right:&Value)->bool{
    left["sha256"]!=right["sha256"]&&left["sourceGroup"].as_str().is_some_and(|v|!v.is_empty())&&
        right["sourceGroup"].as_str().is_some_and(|v|!v.is_empty())&&left["sourceGroup"]!=right["sourceGroup"]&&
        matches!((work_groups(left),work_groups(right)),(Some(a),Some(b)) if a.is_disjoint(&b))
}
fn original<'a>(acquired:&'a [Value],portrait:&Value)->Option<&'a Value>{
    acquired.iter().find(|v|v["media"]=="image"&&v["receipt"]==portrait["receipt"]&&v["source"]==portrait["source"])
}
// A work may occur in multiple differently authorized Libraries. An E07
// assertion must use the exact occurrence it read for independence tests,
// rather than whichever same-byte text happens to appear first.
fn attribution_text<'a>(acquired:&'a [Value],claim:&Value,b:&mut Budget<'_>)->Result<Option<&'a Value>>{
    let mut found=None;
    for row in acquired{
        b.branch()?;
        if row["media"]!="text"||row["source"]["sha256"]!=claim["sourceSha256"]{continue;}
        if let Some(actual)=claim.get("textSource"){
            if !actual.is_object()||actual!=capture::reader_resource(&row["source"])?{continue;}
        }
        // Older unqualified claims are usable only for unique source bytes.
        if found.replace(row).is_some(){return Ok(None);}
    }
    Ok(found)
}
fn attribution<'a>(candidate:&'a Value,reference:&'a Value,target:&Value,acquired:&[Value],now:u64,b:&mut Budget<'_>)->Result<Option<(&'a Value,&'a Value)>>{
    let Some(actual)=original(acquired,reference)else{return Ok(None);};
    let source=&actual["source"];
    if !current_source(source,now)||!independent_sources(source,target){return Ok(None);}
    if candidate["portraitAttributionConflicts"].as_array().is_some_and(|v|!v.is_empty()){return Ok(None);}
    let Some(rows)=candidate["portraitAttributions"].as_array()else{return Ok(None);};
    let mut matched:Option<(&Value,&Value)>=None;
    for row in rows{
        b.branch()?;
        if row["role"]!="portraitAttribution"||row["contested"]!=false||
            !matches!(row["identityBinding"].as_str(),Some("pinned-correspondence"|"exact-original-mention"))||
            (row["exactReference"]!=source["sha256"]&&row["exactReference"]!=actual["locator"])||
            row["lineage"]["status"]!="pinned"||row["lineage"]["evidence"]["lineage"].as_str().is_none_or(str::is_empty)||
            row["lineage"]["evidence"]["work"].as_str().is_none_or(str::is_empty){continue;}
        // This is an assertion extracted from an actual pinned original text,
        // not an image-search label supplied by the acquisition transport.
        let Some(text)=attribution_text(acquired,row,b)?else{continue;};
        if !current_source(&text["source"],now)||!independent_sources(&text["source"],target){continue;}
        if row["anchor"]["sha256"]!=text["source"]["sha256"]||row["anchor"]["literal"].as_str().is_none_or(str::is_empty){continue;}
        let observation=&reference["nativeVisualObservation"];
        let mask=row["exactMaskDigest"].as_str();
        let regional=if observation["state"]=="single-grounded-subject"{
            if mask.is_some_and(|mask|observation["maskDigest"]!=mask){continue;}
            observation
        }else if observation["state"]=="multiple-grounded-subjects"{
            let Some(mask)=mask else{continue;};
            let mut matching=array(observation,"regionObservations",4096)?.iter().filter(|region|
                region["state"]=="single-grounded-subject"&&region["maskDigest"]==mask);
            let Some(region)=matching.next()else{continue;};
            if matching.next().is_some(){continue;}region
        }else{continue;};
        if let Some((_,prior))=matched{
            // Different exact region attributions for one identity in this
            // original are ambiguous, not two independent portraits.
            if prior["maskDigest"]!=regional["maskDigest"]||prior["region"]!=regional["region"]{return Ok(None);}
        }else{matched=Some((row,regional));}
    }
    Ok(matched)
}
fn merge_support(components:&mut Vec<(BTreeSet<String>,BTreeSet<String>)>,mut groups:BTreeSet<String>,id:String,b:&mut Budget<'_>)->Result<()>{
    let mut witnesses=BTreeSet::from([id]);let mut i=0;
    while i<components.len(){
        b.charge(groups.len()as u64+components[i].0.len()as u64+1,0)?;
        if !groups.is_disjoint(&components[i].0){
            let (old,refs)=components.remove(i);groups.extend(old);witnesses.extend(refs);i=0;
        }else{i+=1;}
    }
    components.push((groups,witnesses));Ok(())
}
fn actual_observation(data:&Value,source:&Value,producer:&Value,receipt:&Value,result_digest:&str,b:&mut Budget<'_>)->Result<Value>{
    let hash=pin(source,"sha256")?;
    let mut out=json!({"schema":"asterion.research-portrait-observation/1","originalSha256":hash,"source":source["resource"],
        "readerSource":capture::reader_resource(source)?,
        "producer":producer,"receipt":receipt,"resultDigest":result_digest,"taxonomyRevision":data["ownedDefault"]["revision"],
        "state":"unresolved","feature":[],"visibleFamilies":{},"canonicalWrite":false});
    if data["interpretationState"]!="grounded-interpretation"||data["ownedDefault"]["revision"].as_str().is_none_or(str::is_empty){return Ok(out);}
    let subjects=array(data,"subjects",4096)?;let regions=array(data,"regionSubjects",4096)?;
    if subjects.len()==1&&regions.len()==1{
        return observe_region(data,source,&subjects[0],&regions[0],out,b);
    }
    // Preserve actual local grounded regions from a multi-subject original.
    // These are comparison candidates, not an attribution of a name to the
    // whole image. Ambiguous grouping or missing local masks remains explicit.
    let mut local=Vec::new();let mut seen=BTreeSet::new();let mut bytes=0u64;
    for subject in regions{
        b.branch()?;
        let region=subject["region"].as_u64().ok_or("E_EVIDENCE: actual E08 region index")?;
        if !seen.insert(region){return Err("E_INTEGRITY: duplicate E08 local region identity".into());}
        let mut matching=subjects.iter().filter(|group|group["regions"]==json!([region])&&group["members"]==json!([subject]));
        let Some(group)=matching.next()else{continue;};
        if matching.next().is_some(){continue;}
        let observed=observe_region(data,source,group,subject,out.clone(),b)?;
        if observed["state"]!="single-grounded-subject"{continue;}
        bytes=bytes.checked_add(crate::native_program::value_bytes(&observed,b.limits.memory_bytes,0)?)
            .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: exact grounded portrait region frontier")?;
        local.push(observed);
    }
    if !local.is_empty(){
        out["state"]=json!("multiple-grounded-subjects");
        out["regionObservations"]=json!(local);
        out["groundedRegionCount"]=json!(local.len());
        out["actualRegionCount"]=json!(regions.len());
        out["regionCoverageComplete"]=json!(local.len()==regions.len());
    }
    Ok(out)
}
fn observe_region(data:&Value,source:&Value,group:&Value,subject:&Value,mut out:Value,b:&mut Budget<'_>)->Result<Value>{
    let region=subject["region"].as_u64().ok_or("E_EVIDENCE: actual E08 region index")?;
    if group["regions"]!=json!([region])||group["members"]!=json!([subject])||subject["source"]!=*capture::reader_resource(source)?||
        subject["canonical_write"]!=false{return Ok(out);}
    let features=&data["observations"]["features"];let shape=array(features,"shape",4)?;
    if shape.len()!=3||shape[0]!=1{return Ok(out);}
    let instances=shape[1].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: actual E08 feature instances")?;
    let channels=shape[2].as_u64().filter(|n|*n>0&&*n<=65536).ok_or("E_RESOURCE: native portrait feature channels")?;
    if region>=instances{return Ok(out);}
    let extent=instances.checked_mul(channels).ok_or("E_RESOURCE: native E08 feature extent")?;
    let values=array(features,"values",extent)?;
    if values.len()as u64!=extent{return Ok(out);}
    let offset=usize::try_from(region.checked_mul(channels).ok_or("E_RESOURCE: native feature offset")?)?;
    let count=usize::try_from(channels)?;
    let vector=&values[offset..offset+count];
    if vector.iter().any(|v|v.as_f64().is_none_or(|n|!n.is_finite())){return Ok(out);}
    b.charge(channels,0)?;
    let observations=subject["observations"].as_object().ok_or("E_EVIDENCE: E08 subject-local observations")?;
    if observations.len()>4096{return Err("E_LIMIT: actual E08 visible families".into());}
    let mut visible=serde_json::Map::new();
    for (family,row) in observations{
        b.branch()?;
        if row["status"]!="accepted"||row["visibility"]!="visible"||row["applicability"]!="applicable"||
            row["source"]!=*capture::reader_resource(source)?||row["subject"]!=subject["identity"]||row["family"].as_str()!=Some(family.as_str())||
            row["calibration"].as_str().is_none_or(str::is_empty)||row["values"].as_array().is_none_or(Vec::is_empty){continue;}
        visible.insert(family.clone(),json!({"values":row["values"],"calibration":row["calibration"],"supportProbability":row["support"]["probability"],
            "evidenceGroup":row["evidenceGroup"]}));
    }
    if visible.is_empty(){return Ok(out);}
    out["state"]=json!("single-grounded-subject");out["feature"]=json!(vector);out["visibleFamilies"]=Value::Object(visible);
    out["region"]=json!(region);out["subject"]=subject["identity"].clone();
    if group["mask"].is_null(){out["state"]=json!("unresolved");return Ok(out);}
    let mask_shape=array(&data["observations"]["mask_logits"],"shape",4)?;
    if mask_shape.len()!=4||mask_shape[0]!=1||mask_shape[1]!=instances{return Err("E_EVIDENCE: exact E08 mask geometry".into());}
    let height=mask_shape[2].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: exact mask height")?;
    let width=mask_shape[3].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: exact mask width")?;
    let extent=height.checked_mul(width).filter(|n|*n<=b.limits.memory_bytes/128).ok_or("E_RESOURCE_EXHAUSTED: bounded review mask")?;
    let mask=group["mask"].as_array().filter(|m|m.len()as u64==extent).ok_or("E_EVIDENCE: exact flattened E08 region mask")?;
    b.charge(extent,0)?;
    if mask.iter().any(|v|!v.is_boolean())||!mask.iter().any(|v|v==true){return Err("E_EVIDENCE: exact nonempty binary region mask".into());}
    let mut review_mask=json!({"schema":"asterion.grounded-review-mask/2","frame":"E08-perception-grid","shape":[height,width],"values":mask});
    let mask_digest=super::super::portrait_reference::review_mask_digest(&review_mask)?;
    out["maskDigest"]=json!(mask_digest);review_mask["digest"]=json!(mask_digest);
    out["reviewMask"]=review_mask;
    Ok(out)
}

impl NativeSession{
    fn research_observe_provisional(&self,c:&Value,source:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        if !current_source(source,now){return Err("E_PERMISSION: current original portrait research rights".into());}
        let provider=&c["portraitProvider"];
        let hash=pin(source,"sha256")?;let handle=&source["resource"];
        let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("resourceInfo");
        let info=self.query_metered(&query,b,cancel.clone())?["info"].clone();
        if info["sha256"]!=hash||info["size"]!=source["bytes"]||info["mime"]!=source["mime"]{return Err("E_STALE: original portrait resource changed".into());}
        let seed=operative::digest("research-provisional-perception-seed",&json!({"source":hash,"provider":provider}))?;
        let reader=capture::reader_resource(source)?;
        let mut q=provider.clone();q["seed"]=json!(seed);q["inputs"]=json!({
            "instruction":"Inspect the depicted character and its observable features.","seed":seed,"revision":provider["revision"],
            "namespace":provider["namespace"],"task":{},"selection":null,"deterministic":true,
            "nativeInputs":{"source":[reader]},"taxonomy":null,"characters":[]});
        let actual=self.invoke_metered(&q,b,cancel.clone())?;
        self.check_output_retention(&actual["dependencies"],"local",cancel)?;
        let result=&actual["result"];
        let objects=array(result,"objects",64)?;
        let retained=objects.iter().find(|row|row["id"]==result["construction"]&&row["type"]=="owned:E08-construction").ok_or("E_INTEGRITY: actual identification construction object")?;
        let data=&retained["payload"];
        if data["source"]!=*reader||!data["taxonomy"].is_null()||data["canonical_write"]!=false{return Err("E_INTEGRITY: provisional perception escaped actual original scope".into());}
        let producer=json!({"namespace":provider["namespace"],"revision":provider["revision"],"mechanism":provider["operation"]});
        let digest=operative::digest("native-research-portrait-result",result)?;
        actual_observation(data,source,&producer,&actual["receipt"],&digest,b)
    }
    pub(super) fn research_provisional_portrait(&self,c:&Value,s:&mut Value,plan:&Value,candidate:&Value,anchor:Option<&Value>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<bool>{
        let key=label(candidate,"key",64)?;let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let acquired=array(s,"acquired",4096)?;
        let portraits=array(candidate,"portraits",4096)?;
        // One independent perception per durable step. Expired and
        // unsupported originals remain visible, not promoted or replaced.
        for portrait in portraits{
            b.branch()?;
            let source=&portrait["source"];
            let prior=&portrait["nativeVisualObservation"];
            let needs_review_mask=match prior["state"].as_str(){
                Some("single-grounded-subject")=>prior["reviewMask"]["schema"]!="asterion.grounded-review-mask/2",
                Some("multiple-grounded-subjects")=>prior["regionObservations"].as_array().is_none_or(|rows|rows.iter().any(|r|r["reviewMask"]["schema"]!="asterion.grounded-review-mask/2")),
                _=>false,
            };
            if !current_source(source,now)||original(acquired,portrait).is_none()||(prior.is_object()&&!needs_review_mask){continue;}
            let observation=self.research_observe_provisional(c,source,b,cancel)?;
            let row=object(s,"portraits")?.get_mut(&key).and_then(Value::as_array_mut).and_then(|v|v.iter_mut().find(|r|r["receipt"]==portrait["receipt"]&&r["source"]==*source)).ok_or("E_STALE: provisional portrait changed")?;
            if row["nativeVisualObservation"]!=observation{
                row["provisionalComparisons"]=json!({});
                if row["nativeIdentityWitness"]["verificationKind"]=="provisional-independent-reference"{
                    row["nativeIdentityWitness"]=Value::Null;row["identityVerified"]=json!(false);
                }
            }
            row["nativeVisualObservation"]=observation;return Ok(true);
        }
        // References need actual E07 attribution, original work lineage,
        // separate original bytes and actual E08 perception. The target's
        // provisional identity never supplies its own comparison file.
        for portrait in portraits{
            b.branch()?;
            let target=&portrait["source"];let observation=&portrait["nativeVisualObservation"];
            let mut reference_rows=Vec::new();
            let target_regions=if observation["state"]=="single-grounded-subject"{vec![observation]}
                else if observation["state"]=="multiple-grounded-subjects"{array(observation,"regionObservations",4096)?.iter().collect::<Vec<_>>()}
                else{Vec::new()};
            if current_source(target,now)&&!target_regions.is_empty(){
                for other in array(plan,"candidates",4096)?{
                    for reference in array(other,"portraits",4096)?{
                        b.branch()?;
                        let Some((assertion,reference_region))=attribution(other,reference,target,acquired,now,b)?else{continue;};
                        // Retain references into the bounded existing plan,
                        // not a second copy of every high-dimensional observation.
                        for local in &target_regions{
                        b.branch()?;let digest=operative::digest("research-provisional-reference",&json!({
                            "candidate":other["key"],"targetResult":observation["resultDigest"],"targetRegion":local["region"],"targetMask":local["maskDigest"],"source":reference["source"],
                            "receipt":reference["receipt"],"referenceResult":reference["nativeVisualObservation"]["resultDigest"],
                            "referenceRegion":reference_region["region"],"referenceMask":reference_region["maskDigest"],
                            "producer":c["portraitProvider"],"attribution":assertion}))?;
                        if reference_rows.iter().any(|(id,_,_,_,_,_)|id==&digest){continue;}
                        if reference_rows.len()>=4096{return Err("E_RESOURCE_EXHAUSTED: portrait comparison reference frontier".into());}
                        reference_rows.push((digest,other,reference,assertion,*local,reference_region));
                        }
                    }
                }
            }
            reference_rows.sort_by(|a,b|a.0.cmp(&b.0));
            let mut scope_body=json!({"candidate":key,"target":target,
                "observationResult":observation["resultDigest"],"references":reference_rows.iter().map(|(id,_,_,_,_,_)|id).collect::<Vec<_>>(),
                "attributionConflicts":candidate["portraitAttributionConflicts"],"identityConflicts":candidate["unresolved"]});
            if let Some(anchor)=anchor{scope_body["canonicalBootstrap"]=anchor.clone();}
            let scope=operative::digest("research-provisional-portrait-scope",&scope_body)?;
            if portrait["nativeIdentityWitness"]["scope"]==scope&&portrait["nativeIdentityWitness"]["verificationKind"]=="provisional-independent-reference"{continue;}
            let mut comparisons=portrait["provisionalComparisons"].as_object().cloned().unwrap_or_default();
            // The currently applicable frontier is exact. Old comparison
            // receipts are not used after sources or attribution change.
            comparisons.retain(|id,row|!row["comparisonReceipt"].is_null()&&reference_rows.iter().any(|(reference,_,_,_,local,regional)|reference==id&&row["targetRegion"]==local["region"]&&row["targetMaskDigest"]==local["maskDigest"]&&row["referenceMaskDigest"]==regional["maskDigest"]));
            for (id,other,reference,assertion,local,reference_region) in &reference_rows{
                b.branch()?;
                if comparisons.contains_key(id){continue;}
                let actual=self.research_invoke_full("reason",json!({"request":{"operation":"comparePortrait","left":local,
                    "right":reference_region}}),b,cancel)?;
                let comparison=&actual["result"]["plan"];
                if comparison["schema"]!="asterion.portrait-comparison/1"||comparison["leftSource"]!=target["sha256"]||
                    comparison["rightSource"]!=reference["source"]["sha256"]||comparison["leftRegion"]!=local["region"]||comparison["leftMaskDigest"]!=local["maskDigest"]||
                    comparison["rightRegion"]!=reference_region["region"]||comparison["rightMaskDigest"]!=reference_region["maskDigest"]||
                    comparison["canonicalWrite"]!=false||comparison["identityVerified"]!=false{
                    return Err("E_INTEGRITY: actual independent original comparison scope".into());
                }
                if actual["receipt"].is_null(){return Err("E_INTEGRITY: operative portrait comparison receipt missing".into());}
                let comparison_record=json!({"comparison":comparison,"comparisonReceipt":actual["receipt"],
                    "comparisonDigest":operative::digest("research-portrait-comparison",&actual["result"])?,
                    "referenceCandidate":other["key"],"referenceSha256":reference["source"]["sha256"],
                    "referenceReceipt":reference["receipt"],"referenceRegion":reference_region["region"],"referenceMaskDigest":reference_region["maskDigest"],"targetRegion":local["region"],"targetMaskDigest":local["maskDigest"],"attribution":assertion});
                b.charge(crate::native_program::value_bytes(&comparison_record,b.limits.memory_bytes,0)?,0)?;
                comparisons.insert(id.clone(),comparison_record);
                let row=object(s,"portraits")?.get_mut(&key).and_then(Value::as_array_mut).and_then(|v|v.iter_mut().find(|r|r["receipt"]==portrait["receipt"]&&r["source"]==*target)).ok_or("E_STALE: provisional portrait changed")?;
                row["provisionalComparisons"]=Value::Object(comparisons);row["identityVerified"]=json!(false);
                row["nativeIdentityWitness"]=Value::Null;
                return Ok(true);
            }
            // Compare each actual local subject against the full independent
            // reference frontier, retaining distinct support and contrary
            // evidence. A group image can contribute region-scoped evidence
            // without becoming an independently verified individual portrait.
            let mut region_witnesses=Vec::new();
            for local in &target_regions{
            b.branch()?;
            let mut components=Vec::new();
            let mut conflicts=Vec::new();let mut unsupported=Vec::new();let mut minimum=None;let mut calibration_revision=None;
            for (id,other,reference,assertion,compared_region,_) in &reference_rows{
                b.branch()?;
                if compared_region["region"]!=local["region"]||compared_region["maskDigest"]!=local["maskDigest"]{continue;}
                let row=comparisons.get(id).ok_or("E_INTEGRITY: required portrait comparison missing")?;let compared=&row["comparison"];
                let same_candidate=other["key"]==key;
                let state=compared["state"].as_str().unwrap_or("unresolved");
                let calibrated=matches!(state,"same-under-calibrated-scope"|"distinct-under-calibrated-scope"|"ambiguous");
                if calibrated{
                    let revision=label(&compared["calibration"],"revision",128)?;
                    let required=positive(&compared["calibration"],"minimumReferenceWorks",4096)?;
                    if calibration_revision.as_ref().is_some_and(|v|v!=&revision)||minimum.is_some_and(|v|v!=required){return Err("E_INTEGRITY: mixed independent portrait calibration scopes".into());}
                    calibration_revision=Some(revision);minimum=Some(required);
                }
                if (same_candidate&&state=="distinct-under-calibrated-scope")||(!same_candidate&&state=="same-under-calibrated-scope"){
                    conflicts.push(json!({"reference":id,"candidate":other["key"],"state":state}));
                }else if same_candidate&&state=="same-under-calibrated-scope"{
                    let lineage=label(&assertion["lineage"]["evidence"],"lineage",4096)?;
                    let work=label(&assertion["lineage"]["evidence"],"work",4096)?;
                    let Some(mut reference_groups)=work_groups(&reference["source"])else{continue;};
                    let text=attribution_text(acquired,assertion,b)?
                        .ok_or("E_INTEGRITY: exact attributed reference text disappeared or became ambiguous")?;
                    let Some(text_groups)=work_groups(&text["source"])else{continue;};
                    reference_groups.extend(text_groups);reference_groups.insert(work);
                    reference_groups.insert(format!("source-lineage:{lineage}"));
                    reference_groups.insert(format!("source-root:{}",operative::field(&reference["source"],"sha256")?));
                    reference_groups.insert(format!("source-root:{}",operative::field(&text["source"],"sha256")?));
                    merge_support(&mut components,reference_groups,id.clone(),b)?;
                }else if state!="distinct-under-calibrated-scope"{unsupported.push(json!({"reference":id,"candidate":other["key"],"state":state}));}
            }
            let same_count=components.len()as u64;
            let supporting=components.iter().flat_map(|(_,ids)|ids.iter().cloned()).collect::<Vec<_>>();
            let supported=minimum.is_some_and(|n|same_count>=n)&&conflicts.is_empty()&&unsupported.is_empty();
            region_witnesses.push(json!({"region":local["region"],"subject":local["subject"],"maskDigest":local["maskDigest"],
                "calibrationRevision":calibration_revision,"requiredIndependentWorks":minimum,"supportingReferences":supporting,
                "independentWorks":same_count,"independentWorkComponents":components,"conflicts":conflicts,"unresolvedComparisons":unsupported,"supported":supported}));
            }
            let identity_conflict=candidate["unresolved"].as_array().is_some_and(|rows|rows.iter().any(|r|matches!(r["role"].as_str(),Some("identity"|"alias"))));
            let attribution_conflict=candidate["portraitAttributionConflicts"].as_array().is_some_and(|r|!r.is_empty());
            let supported=region_witnesses.iter().filter(|w|w["supported"]==true).collect::<Vec<_>>();
            let coverage=observation["state"]=="single-grounded-subject"||observation["regionCoverageComplete"]==true;
            let unique_region=coverage&&supported.len()==1&&!identity_conflict&&!attribution_conflict&&
                region_witnesses.iter().all(|w|w["supported"]==true||
                    (w["conflicts"].as_array().is_some_and(|v|!v.is_empty())&&w["unresolvedComparisons"].as_array().is_some_and(Vec::is_empty)));
            let verified=observation["state"]=="single-grounded-subject"&&unique_region;
            let single=if region_witnesses.len()==1{region_witnesses[0].clone()}else{json!({"calibrationRevision":null,"requiredIndependentWorks":null,"supportingReferences":[],"independentWorks":0,"conflicts":[],"unresolvedComparisons":[]})};
            let region_conflicts=region_witnesses.iter().any(|w|w["conflicts"].as_array().is_some_and(|v|!v.is_empty()));
            let selected_region=if unique_region{(*supported[0]).clone()}else{Value::Null};
            let mut witness=json!({"schema":"asterion.research-portrait-witness/1","verificationKind":"provisional-independent-reference",
                "scope":scope,"provisionalCandidate":key,"originalSha256":target["sha256"],"source":target["resource"],"provider":c["portraitProvider"],
                "perception":observation,"calibrationRevision":single["calibrationRevision"],"requiredIndependentWorks":single["requiredIndependentWorks"],"supportingReferences":single["supportingReferences"],
                "independentWorks":single["independentWorks"].as_u64().unwrap_or(0),"conflicts":single["conflicts"],"unresolvedComparisons":single["unresolvedComparisons"],"identityConflict":identity_conflict,
                "regionWitnesses":region_witnesses,"selectedRegionEvidence":selected_region,"wholeOriginalIsIndividualPortrait":observation["state"]=="single-grounded-subject",
                "attributionConflict":attribution_conflict,"identityVerified":verified,"identity":null,"canonicalWrite":false,
                "state":if verified{"verified-under-independent-reference-scope"}else if unique_region{"supported-region-not-individual-portrait"}else if region_conflicts||identity_conflict||attribution_conflict{"conflicting-evidence"}else{"unresolved-independent-reference-evidence"},
                "generalIdentityAcceptance":false,"canonicalCharacterUsed":false});
            if let Some(anchor)=anchor{witness["canonicalBootstrap"]=anchor.clone();}
            let row=object(s,"portraits")?.get_mut(&key).and_then(Value::as_array_mut).and_then(|v|v.iter_mut().find(|r|r["receipt"]==portrait["receipt"]&&r["source"]==*target)).ok_or("E_STALE: provisional portrait changed")?;
            row["provisionalComparisons"]=Value::Object(comparisons);row["nativeIdentityWitness"]=witness;row["identityVerified"]=json!(verified);
            return Ok(true);
        }
        Ok(false)
    }
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn original_image_and_attribution_work_components_merge_transitively(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:1_000_000,memory_bytes:8<<20,..Default::default()},&cancel);
        let group=|values:&[&str]|values.iter().map(|value|value.to_string()).collect::<BTreeSet<_>>();
        let mut components=Vec::new();
        merge_support(&mut components,group(&["image-a","text-a"]),"a".into(),&mut b).unwrap();
        merge_support(&mut components,group(&["image-b","text-b"]),"b".into(),&mut b).unwrap();
        assert_eq!(components.len(),2);
        merge_support(&mut components,group(&["image-a","text-b"]),"bridge".into(),&mut b).unwrap();
        assert_eq!(components.len(),1);assert_eq!(components[0].1.len(),3);
    }
    #[test]
    fn exact_text_occurrence_cannot_borrow_a_reposts_work_lineage(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let text=|id:&str|json!({"media":"text","source":{"sha256":"same","resource":{"object":id},"sourceGroup":id}});
        let originals=[text("repost"),text("actual")];
        let mut claim=json!({"sourceSha256":"same"});
        assert!(attribution_text(&originals,&claim,&mut b).unwrap().is_none());
        claim["textSource"]=json!({"object":"actual"});
        assert_eq!(attribution_text(&originals,&claim,&mut b).unwrap().unwrap()["source"]["sourceGroup"],"actual");
        claim["textSource"]=json!({"object":"other"});
        assert!(attribution_text(&originals,&claim,&mut b).unwrap().is_none());
    }
    #[test]
    fn original_lineage_aliases_never_count_as_independent(){
        let a=json!({"sha256":"a","sourceGroup":"provider-a","groups":["original-work-1"]});
        let alias=json!({"sha256":"b","sourceGroup":"provider-b","groups":["original-work-1","repost"]});
        let independent=json!({"sha256":"c","sourceGroup":"provider-b","groups":["original-work-2"]});
        assert!(!independent_sources(&a,&alias));
        assert!(independent_sources(&a,&independent));
        assert!(!independent_sources(&a,&a));
    }
}
