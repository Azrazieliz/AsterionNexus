//! Private evidence ledger for optimizer-consumed corpus occurrences.
//! A prospective prepared row is not a learning observation. The trainer
//! advances a stage cursor only after its numerical step succeeds; the exact
//! host-observed result is verified before reconstructing this committed span.
use super::*;
use sha2::{Digest as HashDigest,Sha256};
use std::io::Read;

const SCHEMA:&str="asterion.consumed-corpus-slice/1";

#[cfg(test)]
fn completed_occurrences<'a>(
    recipe:&Value,batch:&'a SampleBatch,before:&Value,result:&Value,b:&mut Budget<'_>,
    visit:impl FnMut(&str,u64,u64,u64,&'a Value,&mut Budget<'_>)->Result<()>,
)->Result<(u64,u64)>{
    completed_occurrences_admitted(recipe,batch,before,result,b,None,visit)
}
fn completed_occurrences_admitted<'a>(
    recipe:&Value,batch:&'a SampleBatch,before:&Value,result:&Value,b:&mut Budget<'_>,
    admission:Option<&crate::owned_training::AcquisitionSlice>,
    mut visit:impl FnMut(&str,u64,u64,u64,&'a Value,&mut Budget<'_>)->Result<()>,
)->Result<(u64,u64)>{
    let after=&result["checkpoint"];
    let start=if before.is_null(){0}else{before["step"].as_u64().ok_or("E_INTEGRITY: previous numerical step")?};
    let end=after["step"].as_u64().ok_or("E_INTEGRITY: committed numerical step")?;
    let limit=recipe["steps"].as_u64().ok_or("E_MODEL: exact corpus training duration")?;
    let slice=recipe["stepsPerCheckpoint"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: exact corpus training checkpoint span")?;
    let expected=if let Some(admission)=admission{
        admission.verify_result(result)?;admission.end(recipe,before)?
    }else{start.saturating_add(slice).min(limit)};
    if end<=start||end!=expected||result["acquisitionPerformed"]!=true||
        result["complete"]!=(end==limit)||after["schema"]!="asterion.native-acquisition-checkpoint/1"{
        return Err("E_INTEGRITY: optimizer did not commit the admitted numerical span".into());
    }
    for field in ["program","recipe","samples","sourceRevision"]{
        // Native identifiers are already verified by Storage::verify_result;
        // the cursor replay additionally requires an unbroken sampler pin.
        if after[field].as_str().is_none_or(str::is_empty)||!before.is_null()&&before[field]!=after[field]{
            return Err("E_INTEGRITY: committed corpus sampler identity changed".into());
        }
    }
    let stages=recipe["stages"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual corpus stage roster")?;
    let mut schedule=Vec::new();let mut total=0u64;let mut cursors=BTreeMap::new();
    for stage in stages{
        b.branch()?;
        let name=operative::field(stage,"name")?;
        let weight=stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: actual corpus weight")?;
        let cursor=if before.is_null(){0}else{before["cursors"][name].as_u64().ok_or("E_INTEGRITY: previous numerical cursor")?};
        if cursors.insert(name,cursor).is_some(){return Err("E_INTEGRITY: duplicate numerical cursor".into());}
        total=total.checked_add(weight).ok_or("E_LIMIT: exact corpus schedule weight")?;
        schedule.push((total,name,operative::field(stage,"corpus")?));
    }
    if after["cursors"].as_object().is_none_or(|m|m.len()!=cursors.len())||
        !before.is_null()&&before["cursors"].as_object().is_none_or(|m|m.len()!=cursors.len()){
        return Err("E_INTEGRITY: exact numerical cursor roster".into());
    }
    // Complete positive cursor validation comes before visiting any row.
    // The local reconstruction still isn't published until signed CURRENT.
    let mut committed=cursors.clone();
    for step in start..end{
        b.branch()?;
        let name=schedule.iter().find(|(upper,_,_)|step%total<*upper).ok_or("E_INVARIANT: actual corpus schedule")?.1;
        b.charge(u64::try_from(schedule.len())?,0)?;
        let cursor=committed.get_mut(name).ok_or("E_INVARIANT: exact committed cursor")?;
        *cursor=cursor.checked_add(1).ok_or("E_LIMIT: committed numerical cursor")?;
    }
    for (name,cursor) in committed{
        b.branch()?;
        if after["cursors"][name]!=cursor{return Err("E_INTEGRITY: numerical commit skipped or substituted a corpus occurrence".into());}
    }
    for step in start..end{
        b.branch()?;
        let (_,name,corpus)=*schedule.iter().find(|(upper,_,_)|step%total<*upper).ok_or("E_INVARIANT: actual corpus schedule")?;
        b.charge(u64::try_from(schedule.len())?,0)?;
        let cursor=cursors.get_mut(name).ok_or("E_INVARIANT: exact corpus cursor")?;
        let count=*batch.counts.get(name).filter(|n|**n>0).ok_or("E_INTEGRITY: exact committed corpus extent")?;
        let ordinal=*cursor%count;
        let sample=batch.rows.get(&(name.to_owned(),ordinal)).ok_or("E_INTEGRITY: actual consumed corpus sample missing")?;
        if sample["ordinal"]!=ordinal||sample["corpus"]!=corpus||sample["partition"]!="construction"||sample["sourceRevision"]!=after["sourceRevision"]{
            return Err("E_INTEGRITY: actual consumed original sample identity".into());
        }
        let one=step+1;
        if one==end{
            let last=&result["last"];
            if last["step"]!=one||last["stage"]!=name||last["sample"]!=ordinal||last["evidence"]!=sample["evidence"]{
                return Err("E_INTEGRITY: terminal optimizer observation disagrees with exact consumed originals".into());
            }
        }
        visit(name,*cursor,ordinal,one,sample,b)?;
        *cursor=cursor.checked_add(1).ok_or("E_LIMIT: committed numerical cursor")?;
    }
    Ok((start,end))
}

fn exact_hex(value:&Value,key:&str)->Result<()>{
    let hash=operative::field(value,key)?;
    if Digest::from_str(hash)?.to_string()!=hash{return Err("E_INTEGRITY: exact consumed corpus digest".into());}
    Ok(())
}

fn checkpoint_commitment(session:&NativeSession,checkpoint:&Value,b:&mut Budget<'_>)->Result<String>{
    let scratch=operative::canonical_scratch(checkpoint,&mut |work|b.charge(work,0))?;
    if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: numerical checkpoint commitment workspace".into());}
    let _scratch=session.reserve_external(scratch)?;
    operative::digest_metered("native-consumed-corpus-checkpoint",checkpoint,&mut |work|b.charge(work,0))
}

fn read_page(session:&NativeSession,work:&Work,state:&Value,reference:&Value,b:&mut Budget<'_>)->Result<(Value,memory::Reservation)>{
    exact_hex(reference,"sha256")?;
    let size=reference["bytes"].as_u64().filter(|n|*n>0&&*n<=b.limits.memory_bytes/8)
        .ok_or("E_RESOURCE_EXHAUSTED: exact consumed corpus page read extent")?;
    let sha=operative::field(reference,"sha256")?;
    let path=work.root.join(format!("consumed-corpus-{sha}.json"));
    let metadata=std::fs::symlink_metadata(&path)?;
    if !metadata.file_type().is_file()||metadata.len()!=size{return Err("E_INTEGRITY: exact consumed corpus page extent changed".into());}
    let _raw=session.reserve_external(size.checked_add(8192).ok_or("E_LIMIT: consumed corpus page read workspace")?)?;
    let mut file=std::fs::File::open(&path)?;
    let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(size)?)?;
    let mut scratch=[0u8;8192];let mut digest=Sha256::new();
    while (raw.len() as u64)<size{
        let n=usize::try_from((size-raw.len() as u64).min(scratch.len() as u64))?;
        b.charge((n as u64).checked_mul(2).ok_or("E_LIMIT: consumed corpus read verification work")?,n as u64)?;
        file.read_exact(&mut scratch[..n])?;digest.update(&scratch[..n]);raw.extend_from_slice(&scratch[..n]);
    }
    if file.metadata()?.len()!=size||format!("{:x}",digest.finalize())!=sha{
        return Err("E_INTEGRITY: committed consumed corpus page bytes changed".into());
    }
    let extent=operative::transactions::json_extent(&raw,b)?;
    let mut resident=session.reserve_external(extent)?;
    let page:Value=serde_json::from_slice(&raw)?;
    resident.shrink(crate::native_program::value_bytes(&page,b.limits.memory_bytes,0)?)?;
    if page["schema"]!=SCHEMA||page["job"]!=state["id"]||page["scope"]!=state["scope"]||page["requestDigest"]!=state["requestDigest"]||
        page["sourceRevision"]!=state["baseline"]||page["firstStep"]!=reference["firstStep"]||page["endStep"]!=reference["endStep"]||
        page["authoredSpatialMotion"]!=reference["authoredSpatialMotion"]||page["authoredMetricTravel"]!=reference["authoredMetricTravel"]||page["causalMotionTeacher"]!=reference["causalMotionTeacher"]||page["geometryHierarchyTeachers"]!=reference["geometryHierarchyTeachers"]||page["articulatedHierarchyTeachers"]!=reference["articulatedHierarchyTeachers"]||page["semanticDetailTeacher"]!=reference["semanticDetailTeacher"]||page["ordinaryCompositionTeachers"]!=reference["ordinaryCompositionTeachers"]||page["ordinaryCompositionDetailTeachers"]!=reference["ordinaryCompositionDetailTeachers"]||page["globalDetailPositionTeachers"]!=reference["globalDetailPositionTeachers"]{
        return Err("E_INTEGRITY: committed consumed corpus page is outside its exact signed acquisition scope".into());
    }
    Ok((page,resident))
}

pub(super) fn stage_admitted(session:&NativeSession,work:&Work,state:&Value,recipe:&Value,batch:&SampleBatch,
    admission:&crate::owned_training::AcquisitionSlice,result:&Value,b:&mut Budget<'_>)->Result<Value>{
    let before=&state["acquisitionCheckpoint"];let previous=&state["consumedCorpus"];
    let mut records=Vec::new();let mut reservations=Vec::new();let mut projected=0u64;
    let mut spatial_teacher=previous["authoredSpatialMotion"].clone();let mut travel_teacher=previous["authoredMetricTravel"].clone();
    let mut causal_motion_teacher=previous["causalMotionTeacher"].clone();
    let mut hierarchy=previous["geometryHierarchyTeachers"].clone();let mut articulated=previous["articulatedHierarchyTeachers"].clone();let mut semantic_detail=previous["semanticDetailTeacher"].clone();
    let mut composition_teachers=previous["ordinaryCompositionTeachers"].clone();
    let mut composition_detail_teachers=previous["ordinaryCompositionDetailTeachers"].clone();
    let mut position_teachers=previous["globalDetailPositionTeachers"].clone();
    let (start,end)=completed_occurrences_admitted(recipe,batch,before,result,b,Some(admission),|name,cursor,ordinal,step,sample,b|{
        exact_hex(sample,"sampleDigest")?;
        let groups=sample["groups"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: consumed source work groups")?;
        let roots=sample["evidence"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: consumed source roots")?;
        if !roots.iter().any(|root|root==&sample["sampleDigest"]){return Err("E_INTEGRITY: consumed immutable sample root omitted".into());}
        for root in roots{
            b.branch()?;
            let hash=root.as_str().ok_or("E_INTEGRITY: consumed source root")?;
            if Digest::from_str(hash)?.to_string()!=hash{return Err("E_INTEGRITY: consumed immutable source root".into());}
        }
        for group in groups{
            b.branch()?;
            if group.as_str().is_none_or(str::is_empty){return Err("E_INTEGRITY: consumed source work group".into());}
        }
        let lesson=&sample["animationDirection"]["authoredLocalRotationTeacher"];
        if lesson["schema"]==crate::owned_spatial_rotation::MARKER {
            let saved=&result["checkpoint"]["parameters"]["parameter/spatial_plan.logits.weight"];
            if saved["acquisition"]["evidence"].as_array().is_some_and(|e|e.contains(&sample["sampleDigest"])) {
                spatial_teacher=json!({"schema":crate::owned_spatial_rotation::MARKER,"sampleDigest":sample["sampleDigest"],
                    "originalSha256":sample["animationDirection"]["originalSha256"],
                    "teacherDigest":operative::digest("e04-consumed-authored-local-rotation/1",lesson)?,"step":step});
            }
        }
        let travel=&sample["animationDirection"]["authoredLocalTranslationTeacher"];
        if travel["schema"]==crate::owned_spatial_translation::MARKER&&travel["authoredLocalTranslationObserved"]==true&&travel["sourceUnmodified"]==true{
            let saved=&result["checkpoint"]["parameters"]["parameter/spatial_plan.logits.weight"];
            if saved["acquisition"]["evidence"].as_array().is_some_and(|roots|roots.contains(&sample["sampleDigest"])){
                travel_teacher=json!({"schema":crate::owned_spatial_translation::MARKER,"sampleDigest":sample["sampleDigest"],
                    "originalSha256":sample["animationDirection"]["originalSha256"],"teacherDigest":operative::digest("e04-consumed-authored-metric-travel/1",travel)?,"step":step});
            }
        }
        let graph=recipe["stages"].as_array().and_then(|rows|rows.iter().find(|r|r["name"]==name))
            .and_then(|r|r["graph"].as_str()).unwrap_or("");
        if let Some(teacher)=crate::owned_animation_corpus::appearance_memory::actual_teacher(sample,graph,step,result)?{causal_motion_teacher=teacher;}
        if let Some((role,teacher))=crate::owned_geometry_hierarchy_evidence::actual_teacher(sample,graph,step,&result["checkpoint"])?{
            if hierarchy.is_null(){hierarchy=json!({});}
            hierarchy[role]=teacher;
        }
        if let Some((role,teacher))=crate::owned_geometry_hierarchy_evidence::actual_articulated_teacher(sample,graph,step,&result["checkpoint"])?{
            if articulated.is_null(){articulated=json!({});}articulated[role]=teacher;
        }
        if let Some(teacher)=crate::owned_artwork_corpus::stochastic_detail::actual_teacher(sample,graph,step,&result["checkpoint"])?{
            semantic_detail=teacher;
        }
        crate::owned_artwork_corpus::composition::record_consumed(&mut composition_teachers,sample,graph,step,&result["checkpoint"],b)?;
        crate::owned_artwork_corpus::composition::record_detail_consumed(&mut composition_detail_teachers,sample,graph,step,&result["checkpoint"],b)?;
        crate::owned_artwork_corpus::stochastic_detail::record_position(&mut position_teachers,sample,graph,step,&result["checkpoint"])?;
        let corpus=operative::field(sample,"corpus")?;
        let size=crate::native_program::value_bytes(&sample["groups"],b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&sample["evidence"],b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_add(corpus.len() as u64+name.len() as u64+2048))
            .ok_or("E_LIMIT: exact consumed source projection")?;
        projected=projected.checked_add(size).filter(|n|*n<=b.limits.memory_bytes/16)
            .ok_or("E_RESOURCE_EXHAUSTED: the admitted prefix's consumed evidence exceeds its exact retained page grant")?;
        reservations.push(session.reserve_external(size)?);
        records.push(json!({"step":step,"stage":name,"cursor":cursor,"corpus":corpus,"ordinal":ordinal,
            "sampleDigest":sample["sampleDigest"],"roots":sample["evidence"],"groups":sample["groups"]}));
        Ok(())
    })?;
    let first=if previous.is_null(){start}else{
        if previous["endStep"]!=start{return Err("E_INTEGRITY: committed corpus receipt chain is discontinuous".into());}
        let (page,_resident)=read_page(session,work,state,previous,b)?;
        if page["checkpointDigest"]!=checkpoint_commitment(session,before,b)?{
            return Err("E_INTEGRITY: consumed corpus chain is not bound to the exact resumed numerical checkpoint".into());
        }
        previous["firstStep"].as_u64().filter(|first|*first<start).ok_or("E_INTEGRITY: consumed corpus history start")?
    };
    let cp=&result["checkpoint"];
    let checkpoint_digest=checkpoint_commitment(session,cp,b)?;
    // A resumed pre-ledger job may start at a nonzero step; its new suffix is
    // retained exactly, but the omitted history must never count as complete.
    let mut page=json!({"schema":SCHEMA,"job":state["id"],"scope":state["scope"],"requestDigest":state["requestDigest"],
        "sourceRevision":cp["sourceRevision"],"program":cp["program"],"recipe":cp["recipe"],"samples":cp["samples"],
        "checkpointDigest":checkpoint_digest,"startStep":start,"endStep":end,"firstStep":first,"admittedSlice":admission.receipt(),
        "previous":previous,"occurrences":records});
    if spatial_teacher.is_object(){page["authoredSpatialMotion"]=spatial_teacher.clone();}
    if travel_teacher.is_object(){page["authoredMetricTravel"]=travel_teacher.clone();}
    if causal_motion_teacher.is_object(){page["causalMotionTeacher"]=causal_motion_teacher.clone();}
    if hierarchy.is_object(){page["geometryHierarchyTeachers"]=hierarchy.clone();}
    if articulated.is_object(){page["articulatedHierarchyTeachers"]=articulated.clone();}
    if semantic_detail.is_object(){page["semanticDetailTeacher"]=semantic_detail.clone();}
    if composition_teachers.is_object(){page["ordinaryCompositionTeachers"]=composition_teachers.clone();}
    if composition_detail_teachers.is_object(){page["ordinaryCompositionDetailTeachers"]=composition_detail_teachers.clone();}
    if position_teachers.is_object(){page["globalDetailPositionTeachers"]=position_teachers.clone();}
    let (scratch,encoded)=crate::native_program::canonical_extent(&page,b.limits.memory_bytes,0)?;
    let _encoding=session.reserve_external(scratch.checked_mul(2).and_then(|n|n.checked_add(encoded)).ok_or("E_LIMIT: consumed corpus page encoding")?)?;
    b.charge(encoded.checked_mul(4).ok_or("E_LIMIT: consumed corpus page encoding and integrity work")?,0)?;
    let raw=operative::canonical(&page)?;
    let bytes=u64::try_from(raw.len())?;
    if bytes==0||bytes>encoded{return Err("E_INTEGRITY: consumed corpus page encoding exceeded its measured size".into());}
    let sha256=format!("{:x}",Sha256::digest(&raw));
    let path=work.root.join(format!("consumed-corpus-{sha256}.json"));
    match std::fs::symlink_metadata(&path){
        Ok(metadata)=>{
            // If a former slice staged this exact page and was interrupted
            // before signed CURRENT, reuse the immutable bytes on retry.
            // Avoid an unmetered whole-page duplicate for noclobber readback.
            if !metadata.file_type().is_file()||metadata.len()!=bytes{
                return Err("E_INTEGRITY: interrupted consumed page extent differs".into());
            }
            let mut file=std::fs::File::open(&path)?;
            let mut scratch=[0u8;8192];
            for block in raw.chunks(scratch.len()){
                let n=block.len();
                b.charge(n as u64,n as u64)?;
                file.read_exact(&mut scratch[..n])?;
                if &scratch[..n]!=block{return Err("E_INTEGRITY: interrupted consumed page bytes differ".into());}
            }
            b.check()?;
            operative::durable::sync_directory(&work.root)?;
        }
        Err(error) if error.kind()==std::io::ErrorKind::NotFound=>{
            work.admit_growth(bytes,b)?;
            input_store::retain_output(b,bytes)?;
            b.check()?;
            operative::durable::create_immutable(&path,&raw)?;
        },
        Err(error)=>return Err(error.into()),
    }
    let mut head=json!({"sha256":sha256,"bytes":bytes,"firstStep":first,"endStep":end});
    if spatial_teacher.is_object(){head["authoredSpatialMotion"]=spatial_teacher;}
    if travel_teacher.is_object(){head["authoredMetricTravel"]=travel_teacher;}
    if causal_motion_teacher.is_object(){head["causalMotionTeacher"]=causal_motion_teacher;}
    if hierarchy.is_object(){head["geometryHierarchyTeachers"]=hierarchy;}
    if articulated.is_object(){head["articulatedHierarchyTeachers"]=articulated;}
    if semantic_detail.is_object(){head["semanticDetailTeacher"]=semantic_detail;}
    if composition_teachers.is_object(){head["ordinaryCompositionTeachers"]=composition_teachers;}
    if composition_detail_teachers.is_object(){head["ordinaryCompositionDetailTeachers"]=composition_detail_teachers;}
    if position_teachers.is_object(){head["globalDetailPositionTeachers"]=position_teachers;}
    Ok(head)
}


/// For the private evaluator handoff only. The caller must first bind the
/// exact signed acquired job to the published Creator revision, and must
/// separately exclude topology-proposal and reconstruction-only inputs.
/// Distinct original samples that share an independently frozen work group
/// are not independent; check both the byte roots and the work groups.
pub(super) fn verify_disjoint(session:&NativeSession,work:&Work,state:&Value,roots:&BTreeSet<String>,
    groups:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let head=&state["consumedCorpus"];let checkpoint=&state["acquisitionCheckpoint"];
    let mut end=checkpoint["step"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: exact complete consumed cohort checkpoint is absent")?;
    if state["phase"]!="complete"||head["firstStep"]!=0||head["endStep"]!=end||roots.is_empty()||groups.is_empty(){
        return Err("E_EVIDENCE: full zero-based consumed cohort and independent original/work identity required".into());
    }
    let final_checkpoint=checkpoint_commitment(session,checkpoint,b)?;
    let mut next=head.clone(); let mut newest=true; let mut pages=0u64;
    while end>0{
        b.branch()?;
        let (page,_resident)=read_page(session,work,state,&next,b)?;
        let start=page["startStep"].as_u64().filter(|n|*n<end).ok_or("E_INTEGRITY: exact consumed cohort start")?;
        if page["firstStep"]!=0||page["endStep"]!=end||
            ["program","recipe","samples"].into_iter().any(|key|page[key]!=checkpoint[key])||
            newest&&page["checkpointDigest"]!=final_checkpoint{
            return Err("E_INTEGRITY: consumed cohort page changed sampler or checkpoint".into());
        }
        let rows=page["occurrences"].as_array().filter(|rows|u64::try_from(rows.len()).ok()==Some(end-start))
            .ok_or("E_INTEGRITY: consumed cohort occurrence count")?;
        for (i,row) in rows.iter().enumerate(){
            b.branch()?;
            if row["step"]!=start+1+u64::try_from(i)?{return Err("E_INTEGRITY: consumed cohort occurrence order".into());}
            for (name,excluded) in [("roots",roots),("groups",groups)]{
                let values=row[name].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: committed consumed cohort identities")?;
                for value in values{
                    b.branch()?;
                    let key=value.as_str().ok_or("E_INTEGRITY: exact committed consumed identity")?;
                    if excluded.contains(key){return Err("E_EVIDENCE: protected original or related work appears in the consumed corpus".into());}
                }
            }
        }
        pages=pages.checked_add(1).ok_or("E_LIMIT: consumed cohort page count")?;
        newest=false;end=start;
        next=page["previous"].clone();
        if (end==0)!=next.is_null(){return Err("E_INTEGRITY: consumed cohort chain does not terminate at zero".into());}
    }
    Ok(json!({"schema":"asterion.consumed-corpus-independence/1","root":head["sha256"],
        "checkpointDigest":final_checkpoint,"steps":head["endStep"],"verifiedPages":pages}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn fixture()->(Value, SampleBatch, Value, Value){
        let sha="ab".repeat(32);
        let sample=|corpus:&str,ordinal:u64|Arc::new(json!({"corpus":corpus,"ordinal":ordinal,"sourceRevision":"source",
            "partition":"construction","sampleDigest":sha,"evidence":[sha],"groups":["work"]}));
        let recipe=json!({"steps":5,"stepsPerCheckpoint":3,"stages":[{"name":"a","weight":2,"corpus":"a-bank"},{"name":"b","weight":1,"corpus":"b-bank"}]});
        let batch=SampleBatch{identity:json!({"native":"exact"}),counts:BTreeMap::from([("a".to_owned(),2),("b".to_owned(),2)]),rows:BTreeMap::from([
            (("a".to_owned(),0),sample("a-bank",0)),(("a".to_owned(),1),sample("a-bank",1)),
            (("b".to_owned(),0),sample("b-bank",0)),(("b".to_owned(),1),sample("prepared-unused",1)),
        ])};
        let common=json!({"schema":"asterion.native-acquisition-checkpoint/1","program":"p","recipe":"r","samples":"s","sourceRevision":"source"});
        let mut before=common.clone();before["step"]=json!(2);before["cursors"]=json!({"a":2,"b":0});
        let mut after=common;after["step"]=json!(5);after["cursors"]=json!({"a":4,"b":1});
        let result=json!({"checkpoint":after,"last":{"step":5,"stage":"a","sample":1,"evidence":[sha]},
            "acquisitionPerformed":true,"complete":true});
        (recipe,batch,before,result)
    }
    #[test]fn committed_cursor_replay_excludes_extra_prepared_rows_and_wraps_exactly(){
        let (recipe,batch,before,result)=fixture();
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let mut observed=Vec::new();
        assert_eq!(completed_occurrences(&recipe,&batch,&before,&result,&mut b,|name,cursor,ordinal,step,_sample,_b|{
            observed.push((name.to_owned(),cursor,ordinal,step));Ok(())
        }).unwrap(),(2,5));
        assert_eq!(observed,vec![(String::from("b"),0,0,3),(String::from("a"),2,0,4),(String::from("a"),3,1,5)]);
    }
    #[test]fn skipped_cursor_shifted_sampler_or_substitute_terminal_evidence_is_not_a_commit(){
        let (recipe,batch,before,result)=fixture();
        let c=AtomicBool::new(false);
        for invalid in ["/checkpoint/cursors/b","/checkpoint/samples","/last/evidence","/checkpoint/step","/acquisitionPerformed"]{
            let mut bad=result.clone();*bad.pointer_mut(invalid).unwrap()=Value::Null;
            let mut b=Budget::new(Limits::default(),&c);
            assert!(completed_occurrences(&recipe,&batch,&before,&bad,&mut b,|_,_,_,_,_,_|Ok(())).is_err());
        }
    }
}
