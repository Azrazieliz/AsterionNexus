//! Bound derivative actions over the existing durable scheduler. The open host
//! grant owns paths, trust, budgets and execution permission; native files and
//! UI requests carry only semantic selections and task identifiers.
use super::*;
use operative::tasks::{Artifact,Entry,Journal,Pin,Policy,Resources,SeedStream,SourceFile,TaskSpec};
use sha2::{Digest as HashDigest,Sha256};

fn planar_replay_request(request:&Value)->Result<Value>{
    let mut inputs=request.as_object().ok_or("E_INTEGRITY: actual planar task input record")?.clone();
    for field in ["namespace","revision","seed","selection","task","instruction","nativeAnimationCorrection"]{
        inputs.remove(field);
    }
    Ok(Value::Object(inputs))
}

/// Exact literal scope verification at result admission is independent of
/// the producer's semantic and structural guards. It prevents moving an
/// unchanged protected prefix/suffix to another location in the document.
fn verify_literal_correction(source:&str,candidate:&str,start:u64,end:u64,b:&mut Budget<'_>)->Result<()>{
    if start>=end{return Err("E_SCOPE: empty protected correction interval".into());}
    let(mut a,mut z)=(None,None);let mut scalar=0u64;
    for(index,_)in source.char_indices(){
        if scalar==start{a=Some(index);}if scalar==end{z=Some(index);}
        scalar=scalar.checked_add(1).ok_or("E_LIMIT: source scalar extent")?;
        if scalar%4096==0{b.charge(4096,0)?;}
    }
    b.charge(scalar%4096+1,0)?;
    if start==scalar{a=Some(source.len());}if end==scalar{z=Some(source.len());}
    let a=a.ok_or("E_SCOPE: original correction start outside retained text")?;
    let z=z.ok_or("E_SCOPE: original correction end outside retained text")?;
    let prefix=&source[..a];let suffix=&source[z..];
    b.charge((candidate.len()as u64).div_ceil(16)+1,0)?;
    if candidate.len()<prefix.len().checked_add(suffix.len()).ok_or("E_LIMIT: literal protection")?||
        !candidate.starts_with(prefix)||!candidate.ends_with(suffix){
        return Err("E_INTEGRITY: completed document changed literal content outside the selected correction".into());
    }
    Ok(())
}
fn verify_retained_document_correction(spec:&TaskSpec,result:&Value,b:&mut Budget<'_>)->Result<()>{
    if spec.request["documentAction"]!="revise-selected"||!spec.context["selection"]["textRange"].is_object(){return Ok(());}
    let handle=&spec.request["documentSource"];let id=operative::field(handle,"object")?;
    // The existing durable task input closure captures actual transient
    // records. Do not substitute current generated state, a rendered image,
    // a source caption or a later revision at restoration time.
    let captured=&spec.context["transientInputs"];
    let Some(source)=captured["records"].get(id)else{
        if spec.context["retainedDocumentCorrection"]==true{return Err("E_INCOMPLETE: protected correction lost its captured retained source".into());}
        return Ok(());
    };
    if captured["namespace"]!=handle["namespace"]||captured["revision"]!=handle["revision"]||source["id"]!=id{
        return Err("E_INTEGRITY: protected correction source differs from its authenticated durable input".into());
    }
    let range:operative::text::Selection=serde_json::from_value(spec.context["selection"]["textRange"].clone())?;
    operative::text::verify(source,&range,b)?;
    let(root,body)=operative::text::body(source);
    if spec.request["documentSourcePointer"]!=root||body["complete"]!=true||body["coordinateSystem"]!="unicode-scalar"{
        return Err("E_INTEGRITY: protected correction has no exact complete source document".into());
    }
    let text=body["text"].as_str().ok_or("E_TYPE: actual original document text")?;
    let(a,z)=if range.path==format!("{root}/text"){(range.start,range.end)}else{
        let mut matched=None;
        for(index,passage)in body["passages"].as_array().ok_or("E_TYPE: actual source passages")?.iter().enumerate(){
            b.charge(1,0)?;
            if range.path==format!("{root}/passages/{index}/text"){
                let start=passage["start"].as_u64().ok_or("E_TYPE: source passage start")?;
                let end=passage["end"].as_u64().ok_or("E_TYPE: source passage end")?;
                let a=start.checked_add(range.start).ok_or("E_LIMIT: global scalar start")?;
                let z=start.checked_add(range.end).ok_or("E_LIMIT: global scalar end")?;
                if z>end{return Err("E_SCOPE: protected range exceeds source passage".into());}
                matched=Some((a,z));break;
            }
        }
        matched.ok_or("E_SCOPE: selected protected text has no original document correspondence")?
    };
    let outputs=result["outputs"].as_array().filter(|values|values.len()==1).ok_or("E_INCOMPLETE: actual complete document output")?;
    let objects=result["objects"].as_array().ok_or("E_INCOMPLETE: actual native document construction")?;
    let mut output=None;let mut construction=None;
    for row in objects{
        b.charge(1,0)?;
        if row["id"]==outputs[0]{if output.replace(row).is_some(){return Err("E_INTEGRITY: duplicate document output".into());}}
        if row["id"]==result["construction"]{if construction.replace(row).is_some(){return Err("E_INTEGRITY: duplicate document construction".into());}}
    }
    let output=output.ok_or("E_INCOMPLETE: retained document object")?;let construction=construction.ok_or("E_INCOMPLETE: retained document construction object")?;
    let result_text=output["payload"]["text"].as_str().ok_or("E_TYPE: actual corrected document text")?;
    if output["type"]!="media:text"||construction["type"]!="owned:E07-construction"||output["payload"]["construction"]!=construction["id"]||
        output["payload"]["complete"]!=true||construction["payload"]["complete"]!=true||
        construction["payload"]["text"]!=result_text||construction["payload"]["structuralRevision"]["originalText"]!=text||
        construction["payload"]["structuralRevision"]["source"]!=*handle{
        return Err("E_INTEGRITY: actual correction output lacks its matching retained construction and exact source".into());
    }
    verify_literal_correction(text,result_text,a,z,b)
}
fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}
fn remaining(b:&Budget<'_>)->Result<Limits>{
    let mut limits=b.limits.clone();
    limits.work=limits.work.checked_sub(b.work).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: action task work")?;
    limits.read_bytes=limits.read_bytes.checked_sub(b.read_bytes).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: action task reads")?;
    Ok(limits)
}
pub(super) fn progress(journal:&Journal,id:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut state=journal.state(id,b)?;
    let checkpoint=state.as_object_mut().ok_or("E_TYPE: actual task state")?.remove("checkpoint").ok_or("E_INCOMPLETE: actual checkpoint")?;
    let result=json!({"protocol":"asterion.action-task/1","task":state["task"],"dependencies":state["dependencies"],
        "checkpoint":{"stage":checkpoint["stage"],"phase":checkpoint["phase"],"executionStatus":checkpoint["execution_status"],
            "artifacts":checkpoint["artifacts"].as_array().map(Vec::len).unwrap_or(0)},
        "canonicalPublication":false,"productAcceptance":"not established by scheduling"});
    b.output(&result)?;Ok(result)
}

// Present only the selectable portion of the signed Methodology; the
// operative concept fragments and rules remain in the owning file.
fn methodology_choices(value:&Value, branches:bool, excluded:&BTreeSet<&str>, b:&mut Budget<'_>)->Result<Value>{
    let entries:Vec<(&str,&Value)>=if let Some(map)=value.as_object(){map.iter().map(|(id,row)|(id.as_str(),row)).collect()}
        else if let Some(rows)=value.as_array(){rows.iter().map(|row|Ok((operative::field(row,"id")?,row))).collect::<Result<_>>()?}
        else{return Err("E_TYPE: actual Methodology selector registry".into());};
    let mut result=serde_json::Map::new();
    for(id,row)in entries{
        let name=operative::field(row,"name")?;
        let mut option=json!({"name":name});
        if branches{
            for key in ["children","leaves"]{
                let values=row.get(key).cloned().unwrap_or(json!([]));
                if values.as_array().is_none_or(|rows|rows.iter().any(|entry|entry.as_str().is_none())){
                    return Err("E_TYPE: actual Methodology branch relationship".into());
                }
                option[key]=values;
            }
        }else{
            let eligible=!excluded.contains(id)&&row["eligible"]!=false&&row["selectable"]!=false&&row["canonical"]!=false;
            option["eligible"]=json!(eligible);
            option["delegatedEligible"]=json!(eligible&&row["delegatedEligible"]!=false);
        }
        b.charge(crate::native_program::value_bytes(&option,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
        if result.insert(id.into(),option).is_some(){return Err("E_IDENTITY: duplicate Methodology presentation identity".into());}
    }
    Ok(Value::Object(result))
}
fn methodology_form(method:&Value,open:bool,b:&mut Budget<'_>)->Result<Value>{
    let taxonomy=&method["taxonomy"];
    let excluded: BTreeSet<&str>=taxonomy["excludedLeaves"].as_array().into_iter().flatten()
        .chain(method["selectionPolicy"]["excludedLeaves"].as_array().into_iter().flatten())
        .map(|row|row.as_str().ok_or_else(||"E_TYPE: excluded Methodology identity".into())).collect::<Result<_>>()?;
    let nodes=methodology_choices(&taxonomy["nodes"],true,&excluded,b)?;
    let entries=methodology_choices(&taxonomy["entries"],false,&excluded,b)?;
    let roots=taxonomy["roots"].as_array().ok_or("E_TYPE: Methodology roots")?;
    if roots.iter().any(|id|id.as_str().is_none_or(|id|nodes.get(id).is_none())){return Err("E_REFERENT: Methodology root".into());}
    let mut controls=serde_json::Map::new();
    let declared=&method["controls"];
    let rows:Vec<(&str,&Value)>=if let Some(map)=declared.as_object(){map.iter().map(|(id,row)|(id.as_str(),row)).collect()}
        else if let Some(rows)=declared.as_array(){rows.iter().map(|row|Ok((operative::field(row,"id")?,row))).collect::<Result<_>>()?}
        else{return Err("E_TYPE: actual Methodology control registry".into());};
    for(id,row)in rows{
        let title=row["title"].as_str().or_else(||row["name"].as_str()).unwrap_or(id);
        // Only a signed constructor that understands free controls can
        // receive X. Existing numeric-only operations retain their old UI.
        let minimum=row.get("minimum").map(|v|v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: signed control minimum")).transpose()?.unwrap_or(-100.0);
        let maximum=row.get("maximum").map(|v|v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: signed control maximum")).transpose()?.unwrap_or(100.0);
        if minimum>maximum||!(maximum-minimum).is_finite(){return Err("E_TYPE: signed control interval".into());}
        let autonomous=open&&row["autonomous"]!=false;
        let default_numeric=json!(0.0f64.clamp(minimum,maximum));
        let initial=if autonomous{row.get("default").cloned().unwrap_or(json!("X"))}
            else if row.get("minimum").is_some()||row.get("maximum").is_some()||row["autonomous"]==false{row.get("default").cloned().unwrap_or(default_numeric)}
            else{json!(0)};
        if initial=="X"&&!autonomous||initial!="X"&&!initial.as_f64().is_some_and(|n|n.is_finite()&&(minimum..=maximum).contains(&n)){
            return Err("E_TYPE: signed creative control default must be X or an exact score".into());
        }
        let control=json!({"label":title,"description":row["description"],"units":row["units"],"minimum":minimum,"maximum":maximum,
            "autonomous":autonomous,"default":initial});
        b.charge(crate::native_program::value_bytes(&control,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
        if controls.insert(id.into(),control).is_some(){return Err("E_IDENTITY: duplicate Methodology control".into());}
    }
    let policy=&method["selectionPolicy"];
    // Explicit signed slot/population policies apply to newly supplied files;
    // old phase-one studies retain their existing fifteen-member semantics.
    let historical_minimum=if open&&policy["grandConvergence"].is_object(){0u64}
        else if policy["phaseOnePopulation"]==15{2}else{1};
    let minimum=policy.get("minimumTerms").map(|limit|limit.as_u64().filter(|n|*n<=i32::MAX as u64)
        .ok_or("E_TYPE: actual Methodology minimum primary slots")).transpose()?.unwrap_or(historical_minimum);
    let maximum=policy.get("maximumTerms").map(|limit|
        limit.as_u64().filter(|n|*n>=minimum&&*n<=9_007_199_254_740_991)
            .ok_or("E_TYPE: actual Methodology maximum primary slots")).transpose()?;
    let fixed=policy.get("fixedCount").map(|value|value.as_u64().filter(|n|*n>0&&*n<=9_007_199_254_740_991)
        .ok_or("E_TYPE: signed fixed Methodology population")).transpose()?
        .or_else(||policy["phaseOnePopulation"].as_u64().filter(|n|*n==15));
    let kinds=crate::knowledge_native::methodology_selection_kinds(policy)?;
    if kinds.as_ref().is_some_and(|k|k.contains("literal"))&&!open{
        return Err("E_SCOPE: signed literal selection needs its actual native constructor".into())
    }
    let literal=open&&kinds.as_ref().is_none_or(|k|k.contains("literal"));
    let single=method["integration"]["mode"]=="authored-validation";
    let independent=method["integration"]["mode"]=="authored-validation-population";
    if single&&fixed!=Some(1){return Err("E_TYPE: authored direct construction must bind one result".into())}
    let mut result=json!({"nodes":nodes,"entries":entries,"roots":roots,"controls":controls,"openLiteral":literal,
        "minimumTerms":minimum,"maximumTerms":maximum,"distinctWithinCandidate":policy["distinctWithinCandidate"]==true,
        "fixedCount":fixed,"singleConstruction":single,"directConstruction":single||independent,
        "views":crate::knowledge_native::methodology_views(method,b)?});
    if let Some(kinds)=kinds{result["allowedKinds"]=json!(kinds)}
    Ok(result)
}

impl NativeSession{
    // A recoverable independent host may name one exact frozen submission.
    // The host grant, caller and receiver pin are mandatory. Interactive
    // creative actions without this explicit grant still mint a fresh ID.
    fn trial_submission(&self,q:&Value,host:&Value)->Result<Option<(String,Value)>>{
        let Some(submission)=q.get("submission")else{return Ok(None);};
        if host["recoverableSubmissions"]!=true{return Err("E_PERMISSION: recoverable submission belongs to its opening host".into());}
        let fields=submission.as_object().ok_or("E_TYPE: exact frozen submission binding")?;
        if fields.len()!=2{return Err("E_TYPE: recoverable submission key and recipe digest".into());}
        let key=operative::field(submission,"key")?;
        let recipe=operative::field(submission,"recipeDigest")?;
        decode_hex::<32>(key)?;decode_hex::<32>(recipe)?;
        let identity=operative::digest("native-bound-action-submission/v1",&json!({
            "caller":self.caller,"namespace":self.source.namespace(),"revision":self.source.revision(),"key":key}))?;
        Ok(Some((format!("action-trial-{identity}"),submission.clone())))
    }
    fn trial_submission_evidence(&self,journal:&Journal,id:&str,binding:&Value,b:&mut Budget<'_>)->Result<Value>{
        let Some(spec)=journal.lookup_specification(id,b)?else{
            let value=json!({"submission":binding,"found":false,"taskId":id,"newExecution":false});
            b.output(&value)?;return Ok(value);
        };
        self.action_task_owner_scope(&spec)?;
        if spec.context["submission"]!=*binding{return Err("E_CONFLICT: frozen submission identity reused for another recipe".into());}
        let initial=journal.receipt(id,Some(0),None,b)?;
        let mut value=progress(journal,id,b)?;
        value["submission"]=binding.clone();value["found"]=json!(true);
        value["submittedReceipt"]=initial;
        value["capturedRequestDigest"]=json!(operative::digest("native-bound-action-request/v1",&spec.request)?);
        value["prefixDigest"]=spec.context["submissionPrefixDigest"].clone();
        value["capturedSourceProfiles"]=spec.context["submissionSourceProfiles"].clone();
        value["capturedEntry"]=serde_json::to_value(&spec.entry)?;
        let mut native_roles=spec.request["nativeInputs"].as_object().map(|roles|roles.keys().cloned().collect::<Vec<_>>()).unwrap_or_default();
        native_roles.sort();
        let spatial_input=spec.request.get("nativeConstruction").is_some_and(|v|!v.is_null())
            ||spec.request.get("physicalScene").is_some_and(|v|!v.is_null())
            ||spec.request.get("camera").is_some_and(|v|!v.is_null())
            ||spec.request.get("mesh").is_some_and(|v|!v.is_null())
            ||native_roles.iter().any(|role|matches!(role.as_str(),"mesh"|"geometry"|"camera"|"scene"|"spatial"));
        value["capturedInputScope"]=json!({"nativeInputRoles":native_roles,"spatialInputPresent":spatial_input});
        value["newExecution"]=json!(false);b.output(&value)?;Ok(value)
    }
    pub(super) fn task_source_inputs(&self,b:&mut Budget<'_>)->Result<(Value,Vec<SourceFile>)>{
        let mut descriptors=Vec::new();let mut files=Vec::new();
        for((namespace,revision),reader)in &self.pinned_sources{
            let Some(path)=reader.restart_path()else{continue};
            if !self.incoming.iter().any(|directory|path.starts_with(directory.path())){continue;}
            let pin=reader.manifest().chunk_digest()?.to_string();let name=format!("original-input/{namespace}/{revision}");
            let authority=self.trust.keys.get(&NamespaceId::from_str(namespace)?).ok_or("E_AUTHORITY: selected original source trust")?;
            let metadata=json!({"name":name,"namespace":namespace,"revision":revision,"manifest":pin,"publicKeys":authority.iter().map(|key|hex(key)).collect::<Vec<_>>()});
            b.charge(1,0)?;let bytes=std::fs::metadata(path)?.len();
            files.push(SourceFile{name,role:"host-original-input".into(),media_type:"application/x-asterion".into(),path:path.to_owned(),bytes,
                receipt:json!({"kind":"actual-host-selected-input","source":metadata,"canonicalFactsEstablished":false})});
            descriptors.push(metadata);
        }
        Ok((json!(descriptors),files))
    }
    pub(super) fn restore_task_sources(&mut self,journal:&Journal,spec:&TaskSpec,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<()>{
        if !matches!(spec.context["schema"].as_str(),Some("asterion.action-task-context/1"|"asterion.direct-invocation-context/1"))||spec.context["caller"]!=self.caller||spec.context["receiver"]["namespace"]!=self.source.namespace()||
            spec.context["receiver"]["revision"]!=self.source.revision(){return Err("E_PERMISSION: original task input restoration scope".into());}
        let(_,initial)=journal.historical_checkpoint(&spec.id,Some(0),b)?;
        for descriptor in spec.context["inputFiles"].as_array().into_iter().flatten(){
            let namespace=operative::field(descriptor,"namespace")?;let revision=operative::field(descriptor,"revision")?;
            if self.source_at(namespace,revision).is_ok(){continue;}
            let pin=spec.pins.iter().find(|pin|pin.namespace==namespace&&pin.revision==revision&&descriptor["manifest"]==pin.manifest).ok_or("E_INTEGRITY: captured input differs from actual source pins")?;
            let mut selected=None;
            for record in &initial.artifacts{let artifact=journal.artifact_info(&spec.id,Some(0),record,b)?;
                if descriptor["name"]==artifact.name{if selected.is_some(){return Err("E_IDENTITY: duplicate captured original input".into());}selected=Some((record.clone(),artifact));}}
            let(record,artifact)=selected.ok_or("E_UNAVAILABLE: actual original input was not captured by task submission")?;
            if artifact.role!="host-original-input"||artifact.media_type!="application/x-asterion"{return Err("E_TYPE: captured native input file".into());}
            let receipt=journal.receipt(&spec.id,Some(0),Some(&record),b)?;
            if receipt["receipt"]["kind"]!="actual-host-selected-input"||receipt["receipt"]["source"]!=*descriptor{return Err("E_EVIDENCE: captured original source receipt".into());}
            let directory=tempfile::tempdir()?;let path=directory.path().join("input.asterion");
            let mut destination=std::fs::OpenOptions::new().create_new(true).write(true).open(&path)?;let mut digest=Sha256::new();let mut offset=0;
            while offset<artifact.bytes{use std::io::Write;let end=offset.saturating_add(65536).min(artifact.bytes);
                let bytes=journal.read_artifact_at(&spec.id,Some(0),&record,offset,end,b)?;b.charge(bytes.len()as u64+1,0)?;
                destination.write_all(&bytes)?;digest.update(&bytes);offset=end;}
            destination.sync_all()?;drop(destination);
            if format!("{:x}",digest.finalize())!=artifact.sha256{return Err("E_INTEGRITY: restored original source content hash".into());}
            let mut trust=self.trust.as_ref().clone();let owner=NamespaceId::from_str(namespace)?;
            for key in descriptor["publicKeys"].as_array().ok_or("E_AUTHORITY: exact captured input keys")?{
                let key=decode_hex::<32>(key.as_str().ok_or("E_TYPE: public source key")?)?;
                if trust.revoked.contains(&key){return Err("E_AUTHORITY: original input authority was revoked".into());}trust.keys.entry(owner).or_default().insert(key);
            }
            let reader=memory::open_reader(&path,Some(revision),false,&trust,self.resident_bytes()?,b)?;
            if reader.manifest().manifest.namespace.to_string()!=namespace||reader.manifest().chunk_digest()?.to_string()!=pin.manifest{return Err("E_INTEGRITY: restored original source manifest".into());}
            self.trust=Arc::new(trust);let reader=Arc::new(reader);self.dependencies.entry(namespace.into()).or_insert(reader.clone());
            self.pinned_sources.insert((namespace.into(),revision.into()),reader);self.dependency_paths.insert(namespace.into(),path);self.incoming.push(directory);
            self.resident_bytes()?;
        }
        for clip in spec.context["clips"].as_array().into_iter().flatten(){
            let (recipient,recipient_revision)=self.clip_recipient(clip)?;
            let key=(recipient,recipient_revision,operative::field(clip,"namespace")?.to_owned(),operative::field(clip,"revision")?.to_owned());
            if !self.clips.lock().map_err(|_|"E_INTERNAL: task input clip registry")?.contains_key(&key){self.attach_clip(clip,Arc::new(AtomicBool::new(cancel.load(Ordering::Acquire))))?;}
        }
        Ok(())
    }
    pub(super) fn capture_task_inputs(&self,request:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.capture_task_inputs_with_retained_reference(request,None,b)
    }
    fn capture_task_inputs_with_retained_reference(&self,request:&Value,retained:Option<&Value>,b:&mut Budget<'_>)->Result<Value>{
        fn references(value:&Value,ids:&mut BTreeSet<String>,b:&mut Budget<'_>,depth:u32)->Result<()>{
            b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: selected task input reference depth".into());}
            match value{Value::String(text)=>{b.charge((text.len()as u64).div_ceil(32)+1,0)?;if SemanticId::from_str(text).is_ok(){ids.insert(text.clone());}},
                Value::Object(values)=>for value in values.values(){references(value,ids,b,depth+1)?;},Value::Array(values)=>for value in values{references(value,ids,b,depth+1)?;},_=>{}}
            if ids.len()as u64*256>b.limits.memory_bytes/32{return Err("E_RESOURCE_EXHAUSTED: exact selected input closure".into());}Ok(())
        }
        let mut pending=BTreeSet::new();references(request,&mut pending,b,0)?;
        if let Some(retained)=retained{references(retained,&mut pending,b,0)?;}
        let mut seen=BTreeSet::new();let mut records=BTreeMap::new();let mut buffers=BTreeMap::new();let mut held=0u64;
        while let Some(id)=pending.pop_first(){if !seen.insert(id.clone()){continue;}
            if let Some(record)=self.generated.get(&id){
                self.retained_output_right(&id,&record["payload"],"local")?;
                self.check_output_retention(&record["payload"]["consumption"],"local",b.cancellation())?;
                let bytes=self.artifacts.get(&id);
                let extent=crate::native_program::value_bytes(record,b.limits.memory_bytes,0)?.checked_add(bytes.map(|data|data.captured_extent()).transpose()?.unwrap_or(0))
                    .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained input closure extent")?;
                held=held.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: durable original input closure requires its complete byte grant")?;
                b.charge(extent.div_ceil(16)+1,0)?;references(record,&mut pending,b,0)?;records.insert(id.clone(),record.clone());
                if let Some(bytes)=bytes{buffers.insert(id,bytes.descriptor());}
            }
        }
        Ok(json!({"schema":"asterion.task-inputs/1","namespace":self.source.namespace(),"revision":self.source.revision(),"records":records,"buffers":buffers,
            "authority":"retained noncanonical native input; original bytes captured by the opening host","canonicalPublication":false}))
    }
    pub(super) fn action_task_host(&self,b:&Budget<'_>)->Result<Value>{
        let configured=self.task_runtime.as_ref().ok_or("E_CAPABILITY: the opening host has not granted a durable task journal")?;
        let mut host=configured.clone();
        let mut sources=self.pinned_sources.clone();sources.insert((self.source.namespace().into(),self.source.revision().into()),self.source.reader.clone());
        let mut files=Vec::new();
        for((namespace,revision),reader)in sources{
            // Different immutable revisions of one owner can reside in
            // different physical packages. Namespace-level selection is
            // not a restart locator for every admitted revision.
            let Some(path)=reader.restart_path()else{
                if namespace==self.source.namespace()&&revision==self.source.revision(){
                    return Err("E_UNAVAILABLE: durable task receiver has no exact physical source".into());
                }
                // A private suffix cannot be reopened by a worker. If
                // the spec actually consumes it, exact admission fails.
                continue;
            };
            files.push(json!({"namespace":namespace,"revision":revision,"path":path}));
        }
        host["files"]=json!(files);host["budget"]=serde_json::to_value(remaining(b)?)?;
        host["trustedKeys"]=json!(self.trust.keys.iter().map(|(namespace,keys)|(namespace.to_string(),keys.iter().map(|key|hex(key)).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>());
        host["revokedKeys"]=json!(self.trust.revoked.iter().map(|key|hex(key)).collect::<Vec<_>>());
        host["minimumEpochs"]=json!(self.trust.minimum_epoch.iter().map(|(namespace,epoch)|(namespace.to_string(),*epoch)).collect::<BTreeMap<_,_>>());
        Ok(host)
    }
    pub(super) fn writing_conversation_actions(&self,utterance:&str,selection:Option<&operative::NativeHandle>,b:&mut Budget<'_>)->Result<BTreeMap<String,Value>>{
        let mut actions=BTreeMap::new();
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(7))||!self.compute||
            self.task_runtime.as_ref().is_none_or(|runtime|runtime["taskGrant"]!=true||runtime["executionAuthorized"]!=true||runtime["directRetention"]==true){return Ok(actions);}
        let Some(selection)=selection else{return Ok(actions)};
        if selection.namespace!=self.source.namespace()||selection.revision!=self.source.revision(){return Ok(actions);}
        let persisted=self.source.record("objects",&selection.object,b)?;
        let Some(selected)=persisted.as_ref().or_else(||self.generated.get(&selection.object))else{return Ok(actions)};
        let (_,body)=operative::text::body(selected);
        if body["complete"]!=true||!body["text"].is_string()||!body["passages"].is_array()||
            !body["documentPlan"].is_object()||!body["narrativeMemory"].is_object(){return Ok(actions);}
        let exports=&self.source.reader.manifest().manifest.exports;
        let profile_id=exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual Writing profile")?.object.to_string();
        let profile=self.source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: signed Writing action catalog")?;
        for id in profile["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            let id=id.as_str().ok_or("E_TYPE: actual Writing production card")?;
            let object=self.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: signed Writing production card")?;
            for(name,action) in object["payload"]["actions"].as_object().into_iter().flatten(){
                b.charge(1,0)?;
                if action["conversationRevision"]!=true{continue;}
                let operation=operative::field(action,"taskOperation")?;
                let export=exports.get(operation).ok_or("E_INCOMPLETE: signed Writing revision task export")?;
                let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual Writing revision mechanism")?;
                let request=&record["payload"]["requestContract"];
                if record["payload"]["continuationProtocol"]!="asterion.continuation/1"||
                    request["effects"].as_array().is_none_or(|effects|!effects.is_empty())||
                    ["instruction","documentAction","documentSource","revisionEditSpans"].iter().any(|key|request["inputs"].get(*key).is_none()){
                    return Err("E_CAPABILITY: the selected Writing action has no exact bounded revision contract".into());
                }
                let schema=json!({"type":"object","properties":{"instruction":{"const":utterance},"documentAction":{"const":"revise-selected"}},
                    "required":["instruction","documentAction"],"additionalProperties":false});
                let key=operative::digest("native-writing-conversation-action",&json!({"object":id,"action":name,"source":&selection.object}))?;
                if actions.len()>=1024{return Err("E_RESOURCE_EXHAUSTED: bounded Writing conversation scope".into());}
                actions.insert(key,json!({"kind":"writing-revision","object":id,"action":name,"title":object["payload"]["title"],
                    "operation":operation,"derivative":"E07","input_schema":schema,"referents":[id,&selection.object]}));
            }
        }
        let bytes=crate::native_program::value_bytes(&serde_json::to_value(&actions)?,b.limits.memory_bytes,0)?;
        if bytes>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: complete Writing conversation scope".into());}
        b.charge(bytes.div_ceil(16)+1,0)?;
        Ok(actions)
    }
    pub(super) fn action_task_binding(&self,q:&Value,b:&mut Budget<'_>)->Result<(PackageSnapshot,Value,Value,Value,String)>{
        let namespace=q["namespace"].as_str().unwrap_or(self.source.namespace());
        let revision=q["revision"].as_str().unwrap_or(self.source.revision());
        let source=PackageSnapshot::new(self.source_at(namespace,revision)?);
        let object=source.record("objects",operative::field(q,"object")?,b)?.ok_or("E_REFERENT: native task action object")?;
        let action=object["payload"]["actions"].get(operative::field(q,"action")?).ok_or("E_REFERENT: actual task action")?.clone();
        let operation=action["taskOperation"].as_str().or_else(||action["operation"].as_str()).or_else(||action.as_str()).ok_or("E_TYPE: actual task action operation")?.to_owned();
        let export=source.reader.manifest().manifest.exports.get(&operation).ok_or("E_CAPABILITY: action task requires an actual independently exported mechanism")?;
        let mechanism=source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_UNAVAILABLE: action task mechanism")?;
        if mechanism["payload"]["continuationProtocol"]!="asterion.continuation/1"||
            action.get("continuationProtocol").is_some_and(|protocol|protocol!="asterion.continuation/1"){
            return Err("E_CAPABILITY: action has no owned continuation implementation".into());
        }
        let extent=crate::native_program::value_bytes(&object,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&mechanism,b.limits.memory_bytes,0)?)
            .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: actual action declaration retention")?;
        b.charge(extent.div_ceil(32)+1,0)?;Ok((source,object,action,mechanism,operation))
    }
    /// Recover only the original signed input roles from the exact completed
    /// task. A displayed result handle does not itself authorize a new source.
    /// No conventional frame or raster is decoded or copied here.
    pub(super) fn retained_spatial_task_inputs(&self,witness:&Value,output:&str,construction:&str,operation:&str,b:&mut Budget<'_>)->Result<Value>{
        self.retained_animation_task_inputs(witness,output,construction,operation,false,b)
    }
    pub(super) fn retained_animation_task_inputs(&self,witness:&Value,output:&str,construction:&str,operation:&str,planar:bool,b:&mut Budget<'_>)->Result<Value>{
        let fields=witness.as_object().ok_or("E_TYPE: completed spatial task witness")?;
        if fields.keys().any(|key|!matches!(key.as_str(),"task"|"checkpoint"|"stage"|"recoveredActualBytes"|"newExecution")){
            return Err("E_TYPE: exact completed spatial task witness".into());
        }
        let task=operative::field(witness,"task")?;
        let stage=witness["stage"].as_u64().ok_or("E_TYPE: retained spatial checkpoint stage")?;
        let host=self.action_task_host(b)?;
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let journal=Journal::open(operative::field(&host,"journal")?,policy,false,b)?;
        let spec=journal.specification(task,b)?;
        self.action_task_scope(&spec)?;
        if spec.entry.operation!=operation||spec.entry.namespace!=self.source.namespace()||spec.entry.revision!=self.source.revision(){
            return Err("E_PERMISSION: spatial correction requires its actual producing task".into());
        }
        let (pin,checkpoint)=journal.historical_checkpoint(task,Some(stage),b)?;
        if witness["checkpoint"]!=pin||checkpoint.execution_status!="completed"||
            checkpoint.native_state["construction"]!=construction{
            return Err("E_STALE: selected spatial output is not the actual completed checkpoint".into());
        }
        let receipt=journal.receipt(task,Some(stage),None,b)?;
        let actual=&receipt["receipt"]["actual"];
        if actual["namespace"]!=spec.entry.namespace||actual["revision"]!=spec.entry.revision||
            actual["mechanism"]!=spec.entry.mechanism||actual["taskBinding"]["task"]!=task||
            actual["taskBinding"]["stage"]!=stage||receipt["receipt"]["spec"]!=checkpoint.task_spec{
            return Err("E_INTEGRITY: spatial task has another authenticated execution origin".into());
        }
        let outputs=checkpoint.native_state["outputs"].as_array().ok_or("E_INTEGRITY: actual task outputs")?;
        if !outputs.iter().any(|row|row.as_str()==Some(output)||row["object"]==output){
            return Err("E_SCOPE: selected animation is not an output of the retained task".into());
        }
        let rows=checkpoint.native_state["objects"].as_array().ok_or("E_INTEGRITY: actual task construction records")?;
        let saved=rows.iter().find(|row|row["id"]==construction&&row["type"]=="owned:E04-construction").ok_or("E_INTEGRITY: actual spatial construction")?;
        let visible=self.generated.get(construction).ok_or("E_UNAVAILABLE: reopen the original spatial result")?;
        let keys:&[&str]=if planar{&["animationSourceState","originalArtwork","motionConstruction","motionVerification","frameJournal","nativeWindows","playback"]}else{&["spatialRevision","mechanicalPlan","mechanicalResult","view","playback","nativeStyleBinding","nativeStyleObservations"]};
        for &key in keys{
            let original=&saved["payload"][key];let displayed=&visible["payload"][key];
            let work=crate::native_program::value_bytes(original,b.limits.memory_bytes,0)?;
            b.charge(work.div_ceil(16)+1,0)?;
            if original!=displayed{return Err("E_INTEGRITY: selected retained spatial construction differs from its actual checkpoint".into());}
        }
        let request=&spec.request;
        if planar{
            // The completed checkpoint authenticates the producing request.
            // Reuse every actual producer control, not a reconstruction that
            // silently drops owner motion placements, overlap, native actions
            // or an enrolled temporal witness. Only invocation-scoped fields
            // are replaced by the correction action and the new host task.
            let extent=crate::native_program::value_bytes(request,b.limits.memory_bytes,0)?;
            let _retained=self.reserve_external(extent)?;
            b.charge(extent.div_ceil(16)+1,0)?;
            let result=planar_replay_request(request)?;
            b.output(&result)?;return Ok(result);
        }
        let style=&request["nativeSpatialStyle"];
        let extent=crate::native_program::value_bytes(style,b.limits.memory_bytes,0)?;
        let _retained=self.reserve_external(extent)?;
        b.charge(extent.div_ceil(16)+1,0)?;
        let result=json!({"motionSources":request["motionSources"],"nativeConstruction":request["nativeConstruction"],
            "sourcePose":request["sourcePose"],"playback":request["playback"],"outputFormat":request["outputFormat"],
            "frameCount":request["frameCount"],"nativeSpatialStyle":style});
        b.output(&result)?;Ok(result)
    }
    fn action_task_owner_scope(&self,spec:&TaskSpec)->Result<()>{
        if (spec.context["schema"]!="asterion.action-task-context/1"&&!super::creative_tasks::is_creative(spec))||spec.context["caller"]!=self.caller||
            spec.context["receiver"]["namespace"]!=self.source.namespace()||spec.context["receiver"]["revision"]!=self.source.revision(){
            return Err("E_PERMISSION: task belongs to another receiver, revision or host caller".into());
        }
        Ok(())
    }
    fn action_task_scope(&self,spec:&TaskSpec)->Result<()>{
        self.action_task_owner_scope(spec)?;
        if super::creative_tasks::is_creative(spec){super::creative_tasks::binding(spec)?;}
        for pin in &spec.pins{let reader=self.source_at(&pin.namespace,&pin.revision)?;
            if reader.manifest().chunk_digest()?.to_string()!=pin.manifest{return Err("E_STALE: task source manifest changed".into());}}
        Ok(())
    }
    // One immutable ordinal per related generation. The deterministic
    // sibling key also serializes two races on an older visible result:
    // submit_with_inputs rejects a different spec with that same ID.
    // No user-supplied root, image selection or search cutoff is involved.
    fn next_broad_generation(&self,journal:&Journal,source:&TaskSpec,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<(String,Value)>{
        let schema="asterion.character-broad-history/1";
        let family=&source.context["populationFamily"];
        let root=operative::field(family,"root")?;
        let mut ordinal=family["ordinal"].as_u64().ok_or("E_INTEGRITY: population ordinal")?;
        if family["schema"]!=schema||source.entry.operation!="methodology.produce-task"||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))||
            ordinal==0&&source.id!=root{
            return Err("E_INTEGRITY: expected signed Character Laboratory population".into());
        }
        let limit=b.limits.memory_bytes.min(self.available_memory()?);
        let mut latest=None;
        let next=loop{
            ordinal=ordinal.checked_add(1).ok_or("E_LIMIT: population generation extent")?;
            let key=operative::digest("native-character-broad-generation/v1",&json!({"root":root,"ordinal":ordinal}))?;
            let id=format!("action-population-{key}");
            let Some(peer)=journal.lookup_specification(&id,b)?else{break id;};
            self.action_task_scope(&peer)?;
            let bytes=peer.resident_bytes()?;
            if bytes>limit/6{return Err("E_RESOURCE_EXHAUSTED: exact related generation".into());}
            b.charge(bytes.div_ceil(16)+1,0)?;
            let request=source.request.as_object().ok_or("E_TYPE: captured population request")?;
            let same=peer.request.as_object().is_some_and(|other|other.len()==request.len()&&
                request.iter().all(|(name,value)|name=="seed"||other.get(name)==Some(value)));
            if !same||peer.entry!=source.entry||peer.pins!=source.pins||peer.rebase.is_some()||
                peer.context["populationFamily"]["schema"]!=schema||peer.context["populationFamily"]["root"]!=root||
                peer.context["populationFamily"]["ordinal"]!=ordinal||
                ["clips","inputFiles","transientInputs","learning"].iter().any(|key|peer.context[*key]!=source.context[*key]){
                return Err("E_INTEGRITY: related generation differs from its pinned source".into());
            }
            latest=Some(peer);
        };
        let tip=latest.as_ref().unwrap_or(source);
        let mut family=tip.context["populationFamily"].clone();
        let state=journal.state(&tip.id,b)?;
        let task=&state["task"];let cp=&state["checkpoint"];
        let extent=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
        if extent>limit/3{return Err("E_RESOURCE_EXHAUSTED: retained population checkpoint".into());}
        b.charge(extent.div_ceil(16)+1,0)?;
        if task["spec"]!=cp["task_spec"]||task["stage"]!=cp["stage"]||task["id"]!=tip.id{
            return Err("E_INTEGRITY: generation checkpoint changed".into());
        }
        match task["status"].as_str(){
            Some("completed"|"failed"|"cancelled")=>{},
            Some("invalidated")=>return Err("E_REVOKED: related generation invalidated".into()),
            _=>return Err("E_PENDING: finish the related population before another variation".into()),
        }
        let stage=cp["stage"].as_u64().ok_or("E_TYPE: captured generation stage")?;
        let state=&cp["native_state"];
        // The checkpoint pin preserves the original rows, source resolutions,
        // retries and unselected results even for a failed or cancelled run.
        // Never feed failed state back as accepted identity or candidate.
        let origin=json!({"task":tip.id,"spec":task["spec"],"checkpoint":task["checkpoint"],
            "stage":stage,"status":task["status"],"result":state["state"]});
        let attempts=family["attempts"].as_array_mut().ok_or("E_INTEGRITY: population attempts")?;
        if attempts.len()as u64!=ordinal-1{return Err("E_INTEGRITY: missing generation evidence".into());}
        attempts.push(origin.clone());
        if task["status"]=="completed"&&state["state"]=="constructed-native-population"{
            let witnessed=journal.receipt(&tip.id,Some(stage),None,b)?;
            let actual=&witnessed["receipt"]["actual"];
            if cp["execution_status"]!="completed"||witnessed["receipt"]["spec"]!=task["spec"]||
                actual["namespace"]!=tip.entry.namespace||actual["revision"]!=tip.entry.revision||
                actual["mechanism"]!=tip.entry.mechanism||actual["taskBinding"]["task"]!=tip.id||
                actual["taskBinding"]["stage"]!=stage||state["validation"]["state"]!="native-predicates-satisfied"{
                return Err("E_INTEGRITY: previous design measurements lack matching execution".into());
            }
            self.check_output_retention(&actual["dependencies"],"local",cancel)?;
            let prior=family["points"].as_array_mut().ok_or("E_INTEGRITY: prior native points")?;
            let old=prior.len();
            let population=state["population"].as_array().filter(|rows|rows.len()==15).ok_or("E_INTEGRITY: previous native candidates")?;
            let outputs=state["outputs"].as_array().filter(|rows|rows.len()==15).ok_or("E_INTEGRITY: previous native productions")?;
            for row in outputs{self.check_output_retention(&row["production"]["dependencies"],"local",cancel)?;}
            let dimensions=state["validation"]["dimensions"].as_array().ok_or("E_INTEGRITY: previous measurements")?;
            let expected=u64::try_from(old)?.checked_mul(15).ok_or("E_LIMIT: prior comparison count")?;
            if !dimensions.iter().any(|row|row["descriptor"]=="phase-one-related-history"&&
                row["observations"]==expected&&row["count"]==expected&&row["currentPairs"]==105){
                return Err("E_INTEGRITY: incomplete related population comparison".into());
            }
            for matrix in dimensions.iter().filter(|row|row["descriptor"]=="phase-one-five-way-matrix"){
                for point in matrix["rows"].as_array().filter(|rows|rows.len()==5).ok_or("E_INTEGRITY: actual five-point matrix")?{
                    let i=prior.len()-old;
                    let original=population.get(i).ok_or("E_INTEGRITY: surplus population point")?;
                    let bindings=original["bindings"].as_array().ok_or("E_INTEGRITY: original slot resolutions")?;
                    if point["candidate"].as_u64()!=Some(i as u64)||original["index"]!=point["candidate"]||
                        point["slots"].as_u64()!=Some(bindings.len()as u64)||point["effects"]!=point["slots"]||
                        original["native"].is_null()||!point["values"].is_object()||point["nativeStateDigest"].is_null(){
                        return Err("E_INTEGRITY: native fingerprint / construction correspondence".into());
                    }
                    let mut retained=point.clone();
                    retained["origin"]=origin.clone();
                    retained["origin"]["candidate"]=json!(i);
                    prior.push(retained);
                }
            }
            if prior.len()-old!=15{return Err("E_INTEGRITY: incomplete generation fingerprint set".into());}
        }
        family["ordinal"]=json!(ordinal);
        let bytes=crate::native_program::value_bytes(&family,b.limits.memory_bytes,0)?;
        if bytes>limit/6{return Err("E_RESOURCE_EXHAUSTED: full related population history".into());}
        b.charge(bytes.div_ceil(16)+1,0)?;
        Ok((next,family))
    }
    // A variation is a new creative operation with its own immutable task
    // identity and seed stream. It is not a resume, mutation or promotion of
    // the previous result, and does not inherit withdrawn source authority.
    fn submit_action_variation(&self,journal:&mut Journal,mut spec:TaskSpec,host:&Value,reinspect:Option<&str>,recognition_scope:Option<Value>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        self.action_task_scope(&spec)?;
        if journal.state(&spec.id,b)?["task"]["status"]!="completed"{return Err("E_STATE: variation requires completed source work".into());}
        if spec.entry.namespace!=self.source.namespace()||spec.entry.revision!=self.source.revision()||spec.rebase.is_some(){
            return Err("E_PERMISSION: variation requires the same locally owned creative action revision".into());
        }
        let binding=json!({"namespace":spec.entry.namespace,"revision":spec.entry.revision,
            "object":spec.context["object"],"action":spec.context["action"]});
        let(source,object,action,mechanism,name)=self.action_task_binding(&binding,b)?;
        let payload=&mechanism["payload"];
        let contract:operative::contracts::Contract=serde_json::from_value(payload.get("requestContract").or_else(||action.get("requestContract"))
            .ok_or("E_INCOMPLETE: actual variation request contract")?.clone())?;
        let export=source.reader.manifest().manifest.exports.get(&name).ok_or("E_UNAVAILABLE: actual creative export")?;
        if name!=spec.entry.operation||export.object.to_string()!=spec.entry.mechanism||export.contract.to_string()!=spec.entry.contract||
            export.closure.to_string()!=spec.entry.closure||payload["body"]["chunk"]!=spec.entry.body||
            !(action["mode"]=="creative"||payload["mode"]=="creative")||!contract.effects.is_empty()||
            !contract.inputs.contains_key("seed")||action["inputs"].get("seed").is_some()||spec.request["seed"].is_null(){
            return Err("E_CAPABILITY: this exact action does not authorize a fresh creative seed".into());
        }
        if reinspect.is_some()&&(source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||!name.starts_with("identify/task/")||
            !contract.inputs.contains_key("instruction")||action["inputs"].get("instruction").is_some()){
            return Err("E_CAPABILITY: evidence reinspection requires an actual local Identification task with an editable instruction".into());
        }
        let actual=spec.request.as_object().ok_or("E_TYPE: captured creative inputs")?;
        if actual.keys().ne(contract.inputs.keys()){return Err("E_INTEGRITY: captured variation input roles changed".into());}
        for(name,value)in action["inputs"].as_object().into_iter().flatten(){
            if actual.get(name)!=Some(value){return Err("E_INTEGRITY: captured variation signed input differs".into());}
        }
        // Never restore withdrawn leases for a newly requested operation.
        // Every original clip must still have its exact current policy.
        {
            let clips=self.clips.lock().map_err(|_|"E_INTERNAL: current variation clip registry")?;
            for clip in spec.context["clips"].as_array().ok_or("E_INTEGRITY: captured creative clips")?{
                let (recipient,recipient_revision)=self.clip_recipient(clip)?;
                let key=(recipient,recipient_revision,operative::field(clip,"namespace")?.to_owned(),operative::field(clip,"revision")?.to_owned());
                if clips.get(&key)!=Some(&clip["policy"]){return Err("E_REVOKED: reselect authorized Knowledge before requesting another variation".into());}
            }
        }
        self.validate_action_cooperation(&object["payload"],actual,&contract,b,cancel)?;
        let router=self.router(cancel.clone());
        for clip in spec.context["clips"].as_array().into_iter().flatten(){
            let namespace=operative::field(clip,"namespace")?;let revision=operative::field(clip,"revision")?;
            let active=clip["policy"]["leases"].as_array().and_then(|chain|chain.iter().find(|signed|signed["lease"]["id"]==clip["policy"]["activeLease"]))
                .ok_or("E_PERMISSION: original clip has no active signed lease")?;
            let operation=active["lease"]["operations"].as_array().and_then(|rows|rows.first()).and_then(Value::as_str)
                .ok_or("E_PERMISSION: original clip has no granted operation")?;
            let (recipient,recipient_revision)=self.clip_recipient(clip)?;
            router.foreign_lease_for(&recipient,&recipient_revision,namespace,revision,operation,"")?;
        }
        for record in spec.context["transientInputs"]["records"].as_object().ok_or("E_INTEGRITY: captured creative evidence")?.values(){
            self.check_output_retention(&record["payload"]["consumption"],"local",cancel)?;
        }
        let(descriptors,available)=self.task_source_inputs(b)?;
        let mut files=Vec::new();
        for original in spec.context["inputFiles"].as_array().ok_or("E_INTEGRITY: captured original source list")?{
            if !descriptors.as_array().is_some_and(|rows|rows.contains(original)){
                return Err("E_STALE: original native evidence is not currently bound to this exact captured pin".into());
            }
            let name=operative::field(original,"name")?;
            let current=available.iter().find(|file|file.name==name).ok_or("E_UNAVAILABLE: original evidence bytes")?;
            // SourceFile is a descriptor for an already admitted local file;
            // the journal reads and hashes it under the current budget.
            files.push(SourceFile{name:current.name.clone(),role:current.role.clone(),media_type:current.media_type.clone(),
                path:current.path.clone(),bytes:current.bytes,receipt:current.receipt.clone()});
        }
        let family=if payload["populationHistory"]=="asterion.character-broad-history/1"{
            Some(self.next_broad_generation(journal,&spec,b,cancel)?)
        }else{None};
        let prior=journal.state(&spec.id,b)?;
        let old_id=spec.id.clone();
        let seed=if let Some(instruction)=reinspect{
            let instruction=instruction.trim();
            if instruction.is_empty()||instruction.len()as u64>b.limits.memory_bytes/32{return Err("E_TYPE: bounded nonempty reinspection instruction".into());}
            b.charge(instruction.len()as u64+1,0)?;
            spec.request["instruction"]=json!(instruction);
            spec.request["seed"].clone()
        }else{
            let mut fresh=[0u8;32];getrandom::fill(&mut fresh).map_err(|error|format!("E_ENTROPY: {error}"))?;
            let seed=json!(fresh);
            if seed==spec.request["seed"]{return Err("E_ENTROPY: fresh creative seed repeated".into());}
            seed
        };
        spec.request["seed"]=seed.clone();
        if name.starts_with("study/visual/"){
            for side in ["baselineInputs","candidateInputs"]{if spec.request[side].is_object()&&spec.request[side].get("seed").is_some(){spec.request[side]["seed"]=seed.clone();}}
        }
        operative::contracts::require_all(&contract.preconditions,&spec.request,b)?;
        // Keep the exact task request and original evidence; no previous
        // generated state or continuation is submitted as the new initial state.
        let mut unique=[0u8;16];getrandom::fill(&mut unique).map_err(|error|format!("E_ENTROPY: {error}"))?;
        spec.id=format!("action-{}",hex(&unique));
        if let Some((id,next))=family{
            spec.id=id;
            spec.context["populationFamily"]=next;
        }
        spec.context["variationOf"]=json!({"task":old_id,"spec":prior["task"]["spec"],"checkpoint":prior["task"]["checkpoint"],
            "scope":if reinspect.is_some(){"same-native-evidence-reinspection"}else{"same-native-request-fresh-seed"},
            "protectedInputsUnchanged":reinspect.is_none(),"originalEvidenceAndKnowledgePinsUnchanged":true,
            "instructionChanged":reinspect.is_some(),"protectedOutputCorrectionEstablished":false});
        // The selected scope is authenticated by the original completed
        // checkpoint and becomes part of the new durable task spec. It is
        // never inherited by an unrelated variation or unscoped reinspection.
        if let Some(fields)=spec.context.as_object_mut(){fields.remove("recognitionCorrectionScope");}
        if let Some(scope)=recognition_scope{spec.context["recognitionCorrectionScope"]=scope;}
        spec.context["variationAllowed"]=json!(true);
        // Keep outcome-related evidence in its prior preassigned partition.
        // A new task may not silently change the original learning assignment.
        if spec.context.get("learning").is_some(){
            let original=spec.context["learning"].clone();
            self.bind_experience_assignment(&mut spec.context,host,b)?;
            if spec.context["learning"]!=original{return Err("E_PERMISSION: variation learning assignment changed".into());}
        }
        spec.streams=BTreeMap::from([("entry".into(),SeedStream{seed:operative::digest("native-action-task-stream",&seed)?,counter:0})]);
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let mut requested=spec.resources.limits();requested.depth=requested.depth.min(self.host_limits.depth);requested.branches=requested.branches.min(self.host_limits.branches);
        self.limits_for(&json!({"budget":requested}))?;
        if !spec.resources.within(&policy.capacity){return Err("E_PERMISSION: variation exceeds current scheduler grant".into());}
        let id=spec.id.clone();
        journal.submit_with_inputs(spec,&files,&crate::native_tasks::NativeAdmission::new(host)?,b)?;
        progress(journal,&id,b)
    }
    // A selected retained document can enter the existing long-document
    // producer directly. Resolve real signed actions, not a new edit engine.
    pub(super) fn prepare_retained_text_correction(&mut self,selection:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(selection)||selection["hostView"]==true||selection["outputView"]==true||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(7))||
            selection["namespace"]!=self.source.namespace()||selection["revision"]!=self.source.revision()||!selection["textRange"].is_object(){
            return Err("E_PERMISSION: direct correction requires a selected local Writing result".into());
        }
        let id=operative::field(selection,"object")?;
        let retained=self.generated.get(id).ok_or("E_REFERENT: selected document is not a retained production result")?;
        self.retained_output_right(id,&retained["payload"],"local")?;
        self.check_output_retention(&retained["payload"]["consumption"],"local",&cancel)?;
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Writing profile")?;
        let profile=self.source.record("objects",&profile.object.to_string(),b)?.ok_or("E_INCOMPLETE: Writing profile record")?;
        let mut candidates=Vec::new();
        for object in profile["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            let id=object.as_str().ok_or("E_TYPE: production interface identity")?;
            let card=self.source.record("objects",id,b)?.ok_or("E_REFERENT: actual Writing production card")?;
            for(name,action)in card["payload"]["actions"].as_object().into_iter().flatten(){
                b.charge(1,0)?;
                if !action["taskOperation"].is_string(){continue;}
                let request=json!({"operation":"prepare","namespace":self.source.namespace(),"revision":self.source.revision(),
                    "object":id,"action":name,"selection":selection});
                let(_,_,signed,mechanism,_)=self.action_task_binding(&request,b)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["requestContract"].clone())?;
                if !contract.effects.is_empty()||!["documentAction","documentSource","documentSourcePointer","documentRevisionUnits","documentPlan","protectedSpans","instruction"]
                    .iter().all(|role|contract.inputs.contains_key(*role)){continue;}
                if signed["inputs"].as_object().is_some_and(|fields|["documentSource","documentSourcePointer","documentRevisionUnits","documentPlan","protectedSpans","instruction"]
                    .iter().any(|role|fields.contains_key(*role))||fields.get("documentAction").is_some_and(|value|value!="revise-selected")){continue;}
                candidates.push(request);
            }
        }
        let mut choices=Vec::new();
        for request in candidates{
            let mut prepared=self.action_task(&request,b,cancel.clone())?;
            let descriptor=prepared["taskPrompt"].as_object_mut().ok_or("E_INCOMPLETE: actual Writing task form")?;
            descriptor.insert("selection".into(),selection.clone());
            descriptor.insert("protectedTextCorrection".into(),json!(true));
            descriptor.insert("instructionPlaceholder".into(),json!("Describe the change to this selected passage."));
            let defaults=descriptor.get_mut("inputDefaults").and_then(Value::as_object_mut).ok_or("E_TYPE: actual Writing defaults")?;
            defaults.insert("documentAction".into(),json!("revise-selected"));
            defaults.insert("instruction".into(),json!(""));
            // Validate the actual selected source now as well as at submission.
            // Derived protection and plan are computed again at task admission,
            // not trusted as editable values from this presentation descriptor.
            let contract:operative::contracts::Contract=serde_json::from_value(descriptor.get("contract").ok_or("E_INCOMPLETE: actual Writing task contract")?.clone())?;
            let mut checked=serde_json::Map::new();checked.insert("documentAction".into(),json!("revise-selected"));
            self.bind_action_document(&request,&mut checked,&contract,b,&cancel)?;
            let fixed=descriptor.entry("fixedInputs").or_insert_with(||json!({}));
            if fixed.is_null(){*fixed=json!({});}
            fixed.as_object_mut().ok_or("E_TYPE: fixed Writing action inputs")?.insert("documentAction".into(),json!("revise-selected"));
            let value=Value::Object(descriptor.clone());b.output(&value)?;choices.push(value);
        }
        if choices.is_empty(){return Err("E_CAPABILITY: this Writing revision has no compatible protected document task".into());}
        Ok(json!(choices))
    }
    fn validate_vector_task_prior(&self,source:&PackageSnapshot,operation:&str,inputs:&serde_json::Map<String,Value>,
        b:&mut Budget<'_>,cancel:&AtomicBool)->Result<()>{
        let id=match inputs.get("previousVectorAnimation"){
            None|Some(Value::Null)=>return Ok(()),
            Some(Value::String(id)) if id.is_empty()=>return Ok(()),
            Some(Value::String(id))=>id,
            _=>return Err("E_TYPE: actual retained editable vector result".into()),
        };
        if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||self.output_only||
            !operation.starts_with("produce/planar-vector-task/"){
            return Err("E_SCOPE: reopen a saved vector result in its exact producing workspace".into());
        }
        let persisted=if self.generated.contains_key(id){None}else{self.source.record("objects",id,b)?};
        let original=self.generated.get(id).or(persisted.as_ref()).ok_or("E_REFERENT: actual saved editable vector construction")?;
        let native=&original["payload"];
        self.retained_output_right(id,native,"local")?;
        self.check_output_retention(&native["consumption"],"local",cancel)?;
        let drawing=inputs.get("drawingSource").ok_or("E_BINDING: exact original editable artwork is required")?;
        let chosen=inputs.get("drawingObject").and_then(Value::as_str).filter(|id|!id.is_empty());
        let frames=inputs.get("frameCount").and_then(Value::as_u64).ok_or("E_TYPE: editable vector frame count")?;
        if original["type"]!="owned:E04-construction"||native["schema"]!="asterion.native-vector-animation-state/2"||
            native["producer"]!=operation||!native["vectorTimeline"].is_array()||
            native["rendererObservation"]["frameCount"].as_u64()!=Some(frames)||
            native["sourcePin"]["namespace"]!=drawing["namespace"]||native["sourcePin"]["revision"]!=drawing["revision"]||
            chosen.is_some_and(|id|native["sourcePin"]["object"]!=id){
            return Err("E_BINDING: the chosen result has another producer, original artwork or frame clock".into());
        }
        Ok(())
    }
    fn attach_automatic_recognition_context(&mut self,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        // Reopen only policies already signed for this receiver and mounted
        // by the host. Library discovery grants no cross-package authority.
        for ((namespace,revision),grant) in self.context_grants(None,None,b)?{
            b.check()?;
            let Some(reader)=self.pinned_sources.get(&(namespace.clone(),revision.clone()))else{continue;};
            if !matches!(reader.manifest().manifest.profile,Some(Profile::Knowledge(1|7))){continue;}
            let key=(self.source.namespace().to_owned(),self.source.revision().to_owned(),namespace,revision);
            let attached=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.contains_key(&key);
            if !attached{self.attach_clip(&grant,cancel.clone())?;}
        }
        Ok(())
    }

    pub(super) fn action_task(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.action_task_with_raster_correction(q,None,b,cancel)
    }
    // Only the native retained-raster dispatcher supplies this separate host
    // argument. No request/context/selection JSON can name this authority.
    pub(super) fn action_task_with_raster_correction(&mut self,q:&Value,raster:Option<&Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.task_runtime.as_ref().is_some_and(|host|host["directRetention"]==true){
            return Err("E_PERMISSION: ordinary output retention does not authorize derivative task submission".into());
        }
        let operation=q["operation"].as_str().unwrap_or("start");
        if raster.is_some()&&operation!="start"{return Err("E_OPERATION: raster correction admission is a task start".into());}
        if operation=="prepare"{
            let(source,object,action,mechanism,name)=self.action_task_binding(q,b)?;
            if q["automaticRecognition"]==true{
                if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||
                    source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||!name.starts_with("identify/task/")||
                    q["action"]!="produce"||!self.compute||self.task_runtime.as_ref().is_none_or(|host|host["taskGrant"]!=true||host["executionAuthorized"]!=true||host["directRetention"]==true){
                    return Err("E_PERMISSION: automatic recognition requires authorized E08 task execution".into());
                }
                self.attach_automatic_recognition_context(b,&cancel)?;
                let inputs=self.automatic_recognition_inputs(&object["payload"],b,&cancel)?;
                let value=json!({"schema":"asterion.automatic-recognition-preparation/1",
                    "namespace":source.namespace(),"revision":source.revision(),
                    "taxonomy":inputs.get("taxonomy"),"characters":inputs.get("characters").and_then(Value::as_array).map(Vec::len),
                    "reviewedConceptInput":mechanism["payload"]["requestContract"]["inputs"].get("reviewConceptModel").is_some(),
                    "canonicalPublication":false});
                b.output(&value)?;
                return Ok(value);
            }
            let mut method_form=Value::Null;
            let mut laboratory=None;
            if source.reader.manifest().manifest.profile==Some(Profile::Knowledge(2))&&name=="methodology.produce-task"{
                // Read the same pinned local profile that the owned constructor
                // consumes. A contextual clip is not a grant to read its whole
                // profile; open that Methodology itself for Laboratory use.
                if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision(){
                    return Err("E_PERMISSION: open the pinned Methodology for its complete Laboratory selection".into());
                }
                let export=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Methodology profile")?;
                let profile=source.record("objects",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: Methodology profile record")?;
                let profile_bytes=crate::native_program::value_bytes(&profile,b.limits.memory_bytes,0)?;
                let _profile=self.reserve_external(profile_bytes)?;
                method_form=methodology_form(&profile["payload"]["data"]["methodology"],
                    mechanism["payload"]["creativeInputPolicy"]=="asterion.methodology-creative-input/1",b)?;
                if object["payload"]["producerRole"].is_null(){
                    let ids=profile["payload"]["content"]["methodology.laboratory"].as_array().filter(|ids|ids.len()==1)
                        .ok_or("E_INCOMPLETE: unique actual Methodology Laboratory")?;
                    let id=ids[0].as_str().ok_or("E_TYPE: Methodology Laboratory identity")?;
                    laboratory=Some(source.record("objects",id,b)?.ok_or("E_INCOMPLETE: Methodology Laboratory record")?);
                }
            }
            let payload=&laboratory.as_ref().unwrap_or(&object)["payload"];
            // Mirror the precedence of the actual start operation, including
            // signed inputs. A form must not silently replace those inputs.
            let mut defaults=serde_json::Map::new();
            for fields in [&object["payload"]["inputDefaults"],&mechanism["payload"]["requestDefaults"],&action["requestDefaults"],&action["inputs"]]{
                if let Some(fields)=fields.as_object(){for(name,value)in fields{defaults.insert(name.clone(),value.clone());}}
            }
            let(offers,mut cooperation)=self.action_cooperation(payload,b,&cancel)?;
            for slot in &mut cooperation{
                if slot["nativeRetainedSceneChoice"]==true{self.retained_scene_options(slot,b,cancel.clone())?;}
                if slot["nativeVectorResultChoice"]==true{self.vector_result_options(slot,b,cancel.clone())?;}
            }
            let request_contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"].get("requestContract").or_else(||action.get("requestContract")).ok_or("E_INCOMPLETE: owned task request contract")?.clone())?;
            let study=self.visual_study_form(&source,payload,&name,b)?;
            let mut parameter_controls=if study.is_null(){super::action_forms::contextual_parameter_controls(payload,&request_contract,&defaults,&action["inputs"],b)?}else{study["pairedControls"].clone()};
            if payload["nativeVectorPrevious"]==true{
                if !name.starts_with("produce/planar-vector-task/")||!request_contract.inputs.contains_key("previousVectorAnimation"){
                    return Err("E_BINDING: editable vector correction needs its owned task input".into());
                }
                if source.namespace()==self.source.namespace()&&source.revision()==self.source.revision()&&!self.output_only&&
                    action["inputs"].get("previousVectorAnimation").is_none(){
                    parameter_controls.as_array_mut().ok_or("E_TYPE: recoverable vector animation controls")?
                        .push(self.prior_vector_options(&name,b,cancel.clone())?);
                }
            }
            let input_slots=if study.is_null(){payload["inputSlots"].clone()}else{study["inputSlots"].clone()};
            let value=json!({"taskPrompt":{"namespace":source.namespace(),"revision":source.revision(),"object":q["object"],"action":q["action"],
                "title":payload["title"],"instructionPlaceholder":payload["instructionPlaceholder"],"hideInstruction":payload["hideInstruction"]==true,"inputDefaults":defaults,
                "parameterControls":parameter_controls,"inputSlots":input_slots,"studyForm":!study.is_null(),"producerRole":payload["producerRole"],"producers":offers,
                "cooperationSlots":cooperation,"methodologySelection":method_form,
                "themeComparisonVersions":if name=="theme.study-task" {payload["themeComparisonVersions"].clone()}else{Value::Null},
                "fixedInputs":action["inputs"],"contract":mechanism["payload"].get("requestContract").or_else(||action.get("requestContract")).ok_or("E_INCOMPLETE: owned task request contract")?,
                "selection":q.get("selection").unwrap_or(&self.view_state["selected"])}});
            b.output(&value)?;return Ok(value);
        }
        let mut host=self.action_task_host(b)?;
        let submission=self.trial_submission(q,&host)?;
        // A trusted writable evaluation host can initialize its otherwise
        // empty journal when looking up the first frozen submission.
        let writable=matches!(operation,"start"|"variation"|"reinspect"|"run"|"pause"|"resume"|"cancel"|"recover")||
            operation=="lookupSubmission"&&host["taskGrant"]==true;
        if writable&&host["taskGrant"]!=true{return Err("E_PERMISSION: host durable task write grant".into());}
        if operation=="run"&&(!self.compute||host["executionAuthorized"]!=true){return Err("E_PERMISSION: host has not authorized this execution phase".into());}
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let mut journal=Journal::open(operative::field(&host,"journal")?,policy.clone(),writable,b)?;
        if operation=="lookupSubmission"{
            let(id,binding)=submission.ok_or("E_TYPE: frozen submission binding required")?;
            return self.trial_submission_evidence(&journal,&id,&binding,b);
        }
        if submission.is_some()&&operation!="start"{return Err("E_TYPE: submission binding is only valid for start or lookup".into());}
        if operation=="list"{
            let page=journal.list(q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(16).min(u64::from(policy.queue_scan)))?,b)?;
            let mut rows=Vec::new();
            for row in page["tasks"].as_array().ok_or("E_TYPE: actual task page")?{
                let spec=journal.specification(operative::field(row,"id")?,b)?;
                if (spec.context["schema"]=="asterion.action-task-context/1"||super::creative_tasks::is_creative(&spec))&&spec.context["caller"]==self.caller&&
                    spec.context["receiver"]["namespace"]==self.source.namespace()&&spec.context["receiver"]["revision"]==self.source.revision()&&
                    q.get("object").is_none_or(|object|object==&spec.context["object"]){
                    rows.push(json!({"task":row,"object":spec.context["object"],"action":spec.context["action"],
                        "instruction":if super::creative_tasks::is_creative(&spec){&spec.context["task"]["instruction"]}else{&spec.request["instruction"]}}));
                }
            }
            let value=json!({"protocol":"asterion.action-task-list/1","tasks":rows,"after":page["after"],"complete":page["tasks"].as_array().is_some_and(Vec::is_empty)});
            b.output(&value)?;return Ok(value);
        }
        if operation=="start"{
            let(source,object,action,mechanism,name)=self.action_task_binding(q,b)?;
            let payload=&mechanism["payload"];
            let request_contract=payload.get("requestContract").or_else(||action.get("requestContract"));
            let contract:operative::contracts::Contract=serde_json::from_value(request_contract.ok_or("E_INCOMPLETE: owned task request contract")?.clone())?;
            if !contract.effects.is_empty(){return Err("E_PERMISSION: action task cannot claim canonical mutation effects".into());}
            let mut supplied=serde_json::Map::new();
            for defaults in [&object["payload"]["inputDefaults"],&payload["requestDefaults"],&action["requestDefaults"],&action["inputs"],&q["inputs"]]{
                if let Some(fields)=defaults.as_object(){for(name,value)in fields{supplied.insert(name.clone(),value.clone());}}
            }
            if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{
                if q["inputs"].get(name).is_some_and(|selected|selected!=value){return Err("E_PERMISSION: task input conflicts with its signed action binding".into());}
                supplied.insert(name.clone(),value.clone());
            }}
            if q["automaticRecognition"]==true{
                if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||
                    source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||
                    !name.starts_with("identify/task/")||q["action"]!="produce"||host["executionAuthorized"]!=true{
                    return Err("E_PERMISSION: automatic recognition requires the exact trusted authored E08 task".into());
                }
                if q["inputs"].as_object().is_none_or(|rows|rows.keys().any(|key|!matches!(key.as_str(),"nativeInputs"|"seed"|"reviewConceptModel"))){
                    return Err("E_SCOPE: automatic recognition accepts only imported original evidence and its seed".into());
                }
                if let Some(model)=q["inputs"].get("reviewConceptModel").filter(|v|!v.is_null()){
                    if !contract.inputs.contains_key("reviewConceptModel")||model["schema"]!="asterion.e08-concept-retrieval/1"||
                        model["producerNamespace"]!=source.namespace()||model["producerRevision"]!=source.revision()||
                        model["canonicalWrite"]!=false||model["calibrated"]!=false{
                        return Err("E_SCOPE: reviewed numerical concepts must belong to this exact E08 edition".into());
                    }
                }
                let originals=supplied.get("nativeInputs").and_then(|value|value["source"].as_array()).ok_or("E_INCOMPLETE: automatic recognition original")?;
                if originals.len()!=1||originals[0]["state"]!="observed_input"||originals[0]["object"]!=originals[0]["resource"]{
                    return Err("E_SCOPE: exactly one imported original for automatic recognition".into());
                }
                self.attach_automatic_recognition_context(b,&cancel)?;
                for (key,value) in self.automatic_recognition_inputs(&object["payload"],b,&cancel)?{
                    if action["inputs"].get(&key).is_some_and(|fixed|fixed!=&value){
                        return Err("E_PERMISSION: automatic recognition cannot replace signed task inputs".into());
                    }
                    supplied.insert(key,value);
                }
                // The taxonomy, not a user-written instruction, determines
                // which families must be observed. Actual inference and all
                // independent quality gates remain in the owned E08 task.
                if action["inputs"].get("instruction").is_some_and(|value|value!=""){
                    return Err("E_SCOPE: automatic recognition cannot replace a fixed instruction".into());
                }
                supplied.insert("instruction".into(),json!(""));
            }
            self.bind_action_document(q,&mut supplied,&contract,b,&cancel)?;
            // Context binding must not silently overwrite an owner-signed
            // action input, including a protected document's exact source.
            if let Some(fixed)=action["inputs"].as_object(){
                for(name,value)in fixed{
                    if supplied.get(name)!=Some(value){return Err("E_PERMISSION: contextual binding conflicts with its signed input".into());}
                }
            }
            // The complete K02 form may have been opened from a Purpose or
            // Taxonomy card. At execution resolve the same signed Laboratory
            // producer declaration as prepare(), rather than trusting a
            // request-selected foreign role or arbitrary operation name.
            let mut method_lab=None;
            if source.reader.manifest().manifest.profile==Some(Profile::Knowledge(2))&&name=="methodology.produce-task"{
                if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision(){
                    return Err("E_PERMISSION: open the exact Methodology before starting its Laboratory".into());
                }
                let root=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Methodology profile")?;
                let profile=source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: Methodology profile record")?;
                let profile_bytes=crate::native_program::value_bytes(&profile,b.limits.memory_bytes,0)?;
                let _profile=self.reserve_external(profile_bytes)?;
                let method=&profile["payload"]["data"]["methodology"];
                let policy=&method["selectionPolicy"];
                let mode=&method["integration"]["mode"];
                if mode=="authored-validation"||mode=="authored-validation-population"{
                    let count=supplied.get("count").and_then(Value::as_u64).filter(|n|*n>0);
                    if count.is_none()||policy["allowedCounts"].as_array().is_some_and(|allowed|!allowed.iter().any(|n|n.as_u64()==count))||policy["fixedCount"].as_u64().is_some_and(|fixed|count!=Some(fixed))||
                        mode=="authored-validation"&&count!=Some(1)||supplied.get("maximumRepairs").and_then(Value::as_u64)!=Some(0){
                        return Err("E_SCOPE: this Methodology authors independently validated construction without population repair".into());
                    }
                    if policy["selectionOnly"]==true&&(supplied.get("instruction").and_then(Value::as_str)!=Some("")||
                        supplied.get("controls").and_then(Value::as_object).is_none_or(|m|!m.is_empty())){
                        return Err("E_SCOPE: this signed selection-only Methodology has neither prompts nor scores".into())
                    }
                }
                if profile["payload"]["data"]["methodology"]["selectionPolicy"].get("allowedKinds").is_some(){
                    crate::knowledge_native::validate_methodology_selection(
                        &profile["payload"]["data"]["methodology"]["selectionPolicy"],
                        supplied.get("selections").ok_or("E_TYPE: signed Methodology concept selection")?)?;
                }
                if object["payload"]["producerRole"].is_null(){
                    let ids=profile["payload"]["content"]["methodology.laboratory"].as_array().filter(|ids|ids.len()==1)
                        .ok_or("E_INCOMPLETE: unique actual Methodology Laboratory")?;
                    let id=ids[0].as_str().ok_or("E_TYPE: Methodology Laboratory identity")?;
                    method_lab=Some(source.record("objects",id,b)?.ok_or("E_INCOMPLETE: Methodology Laboratory record")?);
                }
                let declared=&method_lab.as_ref().unwrap_or(&object)["payload"];
                if !declared["producerRole"].is_string(){return Err("E_INCOMPLETE: signed Methodology producer role".into());}
                let (offers,_)=self.action_cooperation(declared,b,&cancel)?;
                let selected=supplied.get("producer").ok_or("E_INCOMPLETE: a compatible native Executable must be selected")?;
                if selected.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                    "namespace"|"revision"|"operation"|"constructionRole"|"lease"|"lease_epoch"|"generation"|"binding"|"inputs"))){
                    return Err("E_PERMISSION: exact signed producer selection only".into());
                }
                let producer=offers.iter().find(|offer|{
                    let exact=["namespace","revision","operation","constructionRole","lease","lease_epoch","generation","binding"];
                    exact.iter().all(|key|selected.get(*key)==offer.get(*key))
                }).ok_or("E_REVOKED: selected producer is not an exact currently bound Methodology offer")?;
                let role=operative::field(producer,"constructionRole")?;
                let input_roles=producer["contract"]["inputs"].as_object().ok_or("E_INCOMPLETE: selected producer contract")?;
                let arguments=selected["inputs"].as_object().ok_or("E_TYPE: selected producer inputs")?;
                if !input_roles.contains_key(role)||arguments.keys().any(|key|!input_roles.contains_key(key)||key==role||matches!(key.as_str(),"instruction"|"seed"|"revision")){
                    return Err("E_SCOPE: Methodology producer inputs must bind its actual native contract".into());
                }
            }
            let effective_payload=&method_lab.as_ref().unwrap_or(&object)["payload"];
            super::action_forms::validate_contextual_parameter_choices(effective_payload,&supplied,b)?;
            self.validate_action_cooperation(effective_payload,&supplied,&contract,b,&cancel)?;
            if object["payload"]["nativeVectorPrevious"]==true{
                self.validate_vector_task_prior(&source,&name,&supplied,b,&cancel)?;
            }
            self.materialize_style_subject(&object["payload"],&mut supplied,b,&cancel)?;
            if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{if supplied.get(name)!=Some(value){return Err("E_PERMISSION: contextual Style selection changed signed input".into());}}}
            let mut context=json!({"schema":"asterion.action-task-context/1","caller":self.caller,"receiver":{"namespace":self.source.namespace(),"revision":self.source.revision()},
                "object":q["object"],"action":q["action"],"selection":q.get("selection").unwrap_or(&self.view_state["selected"]),"task":q["taskContext"]});
            if let Some((_,binding))=&submission{
                // The frozen recipe must supply its real creative seed. A
                // restarted submission cannot borrow a new random stream.
                if supplied.get("seed").is_none_or(Value::is_null){return Err("E_EVIDENCE: recoverable submission needs its explicit frozen seed".into());}
                let prefix=operative::field(q,"submissionPrefixDigest")?;decode_hex::<32>(prefix)?;
                context["submission"]=binding.clone();context["submissionPrefixDigest"]=json!(prefix);
            }else if q.get("submissionPrefixDigest").is_some(){
                return Err("E_PERMISSION: prefix evidence requires its exact host-bound submission".into());
            }
            let creative=action["mode"]=="creative"||payload["mode"]=="creative";
            context["variationAllowed"]=json!(creative&&source.namespace()==self.source.namespace()&&source.revision()==self.source.revision()&&
                contract.inputs.contains_key("seed")&&action["inputs"].get("seed").is_none());
            let seed=if let Some(seed)=supplied.get("seed").filter(|v|!v.is_null()){seed.clone()}else if creative{
                let mut seed=[0u8;32];getrandom::fill(&mut seed).map_err(|e|format!("E_ENTROPY: {e}"))?;json!(seed)
            }else{json!(operative::digest("native-action-task-seed",&json!({"request":supplied,"context":context}))?)};
            let study=self.visual_study_form(&source,&object["payload"],&name,b)?;
            self.bind_visual_study(&study,&mut supplied,source.namespace(),source.revision(),&seed,b)?;
            if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{if supplied.get(name)!=Some(value){return Err("E_PERMISSION: matched study changed signed action input".into());}}}
            supplied.insert("seed".into(),seed.clone());supplied.insert("namespace".into(),json!(source.namespace()));supplied.insert("revision".into(),json!(source.revision()));
            if contract.inputs.contains_key("selection"){supplied.insert("selection".into(),context["selection"].clone());}
            let request=Value::Object(contract.inputs.keys().map(|name|(name.clone(),supplied.remove(name).unwrap_or(Value::Null))).collect());
            operative::contracts::require_all(&contract.preconditions,&request,b)?;
            if context["selection"]["retainedSpatialCorrection"]["schema"]=="asterion.retained-spatial-animation-correction/1"{
                context["spatialPresentation"]=self.capture_spatial_presentation(&context["selection"]["retainedSpatialCorrection"],&request,b,&cancel)?;
            }
            if context["selection"]["retainedPlanarCorrection"]["schema"]=="asterion.retained-planar-animation-correction/1"{
                context["planarPresentation"]=self.capture_planar_presentation(&context["selection"]["retainedPlanarCorrection"],&request,b,&cancel)?;
            }
            context["transientInputs"]=self.capture_task_inputs_with_retained_reference(&request,raster.map(|scope|&scope["rawBaseline"]),b)?;
            if let Some(scope)=raster{
                let raw=&scope["rawBaseline"];
                let capture=&context["transientInputs"];
                // These are already retained results, not references a task
                // request can fabricate or later resolve against a new source.
                for field in ["object","construction","resource"]{
                    let id=operative::field(raw,field)?;
                    if capture["records"].get(id).is_none(){return Err("E_INCOMPLETE: exact retained raster correction baseline".into());}
                }
                if capture["buffers"].get(operative::field(raw,"resource")?).is_none(){
                    return Err("E_INCOMPLETE: exact retained raster correction baseline bytes".into());
                }
                context["retainedRasterCorrection"]=scope.clone();
            }
            if request["documentAction"]=="revise-selected"&&context["selection"]["textRange"].is_object(){
                let handle=&request["documentSource"];
                if handle["namespace"]==self.source.namespace()&&handle["revision"]==self.source.revision()&&
                    handle["object"].as_str().is_some_and(|id|self.generated.contains_key(id)){
                    let id=operative::field(handle,"object")?;
                    if context["transientInputs"]["records"].get(id).is_none(){return Err("E_INCOMPLETE: retained document correction requires captured original".into());}
                    context["retainedDocumentCorrection"]=json!(true);
                }
            }
            let(input_descriptors,input_files)=self.task_source_inputs(b)?;context["inputFiles"]=input_descriptors;
            context["clips"]=json!(self.clips.lock().map_err(|_|"E_INTERNAL: selected task clip registry")?.iter()
                .filter(|((receiver,revision,_,_),_)|
                    receiver==self.source.namespace()&&revision==self.source.revision()||
                    self.source.reader.manifest().manifest.profile==Some(Profile::Knowledge(5))&&
                    self.pinned_sources.contains_key(&(receiver.clone(),revision.clone())))
                .map(|((recipient,recipient_revision,namespace,revision),policy)|{
                    let mut clip=json!({"namespace":namespace,"revision":revision,"manifestChunk":self.source_at(namespace,revision)?.manifest().chunk_digest()?.to_string(),"policy":policy});
                    if recipient!=self.source.namespace()||recipient_revision!=self.source.revision(){
                        clip["recipient"]=json!({"namespace":recipient,"revision":recipient_revision});
                    }Ok(clip)})
                .collect::<Result<Vec<_>>>()?);
            self.bind_experience_assignment(&mut context,&host,b)?;
            let source_export=&source.reader.manifest().manifest.exports[&name];
            let entry=Entry{namespace:source.namespace().into(),revision:source.revision().into(),operation:name,mechanism:source_export.object.to_string(),
                body:operative::field(&payload["body"],"chunk")?.into(),contract:source_export.contract.to_string(),closure:source_export.closure.to_string()};
            let mut selected=self.pinned_sources.clone();selected.insert((self.source.namespace().into(),self.source.revision().into()),self.source.reader.clone());
            if submission.is_some(){
                let mut profiles=Vec::new();
                for ((namespace,revision),reader) in &selected{
                    b.charge(1,0)?;
                    profiles.push(json!({"namespace":namespace,"revision":revision,"profile":reader.manifest().manifest.profile.as_ref().map(|p|p.to_string())}));
                }
                context["submissionSourceProfiles"]=json!(profiles);
            }
            let pins=selected.iter().map(|((namespace,revision),reader)|Ok(Pin{namespace:namespace.clone(),revision:revision.clone(),manifest:reader.manifest().chunk_digest()?.to_string(),
                roots:if reader.manifest().manifest.exports.is_empty(){reader.manifest().manifest.required_roots(false).iter().map(ToString::to_string).collect()}
                    else{reader.manifest().manifest.exports.values().map(|export|export.closure.to_string()).collect()}})).collect::<Result<Vec<_>>>()?;
            let resources:Resources=serde_json::from_value(host["resources"].clone())?;
            let mut requested=resources.limits();requested.depth=requested.depth.min(self.host_limits.depth);requested.branches=requested.branches.min(self.host_limits.branches);
            self.limits_for(&json!({"budget":requested}))?;
            if !resources.within(&policy.capacity){return Err("E_PERMISSION: action resources exceed host scheduler capacity".into());}
            let id=if let Some((identity,_))=&submission{identity.clone()}else{
                let mut unique=[0u8;16];getrandom::fill(&mut unique).map_err(|e|format!("E_ENTROPY: {e}"))?;
                format!("action-{}",hex(&unique))
            };
            if payload["populationHistory"]=="asterion.character-broad-history/1"{
                if entry.operation!="methodology.produce-task"||source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))||
                    request["count"]!=15||request["selections"].as_array().is_none_or(|rows|rows.len()<2){
                    return Err("E_SCOPE: Character Creation needs fifteen candidates and at least two explicit primary slots".into());
                }
                context["populationFamily"]=json!({"schema":"asterion.character-broad-history/1","root":id,
                    "ordinal":0,"points":[],"attempts":[]});
            }
            let spec=TaskSpec{protocol:"asterion.task/1".into(),id:id.clone(),entry,request,context,pins,
                streams:BTreeMap::from([("entry".into(),SeedStream{seed:operative::digest("native-action-task-stream",&seed)?,counter:0})]),
                numeric_policy:payload["contract"]["numeric_policy"].clone(),dependencies:Vec::new(),priority:0,resources,
                continuation_protocol:Some("asterion.continuation/1".into()),rebase:None};
            self.action_task_scope(&spec)?;journal.submit_with_inputs(spec,&input_files,&crate::native_tasks::NativeAdmission::new(&host)?,b)?;
            if let Some((_,binding))=&submission{return self.trial_submission_evidence(&journal,&id,binding,b);}
            return progress(&journal,&id,b);
        }
        let id=operative::field(q,"task")?;
        let spec=journal.specification(id,b)?;self.action_task_owner_scope(&spec)?;
        if super::creative_tasks::is_creative(&spec){
            super::creative_tasks::binding(&spec)?;
            if matches!(operation,"variation"|"reinspect"){return Err("E_CONTEXT: a new conversational study set requires its own explicit creative authorization".into());}
        }
        if operation=="variation"{
            if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"task"|"namespace"|"revision"|"expected"|"budget"))){
                return Err("E_PERMISSION: variation accepts only the completed task identity, not replacement inputs".into());
            }
            return self.submit_action_variation(&mut journal,spec,&host,None,None,b,&cancel);
        }
        if operation=="reinspect"{
            if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"task"|"namespace"|"revision"|"expected"|"instruction"|"scope"|"budget"))){
                return Err("E_PERMISSION: reinspection accepts only the completed task identity, selected actual scope and a new instruction".into());
            }
            let selected=if q["scope"].is_null(){None}else{
                if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||!spec.entry.operation.starts_with("identify/task/"){
                    return Err("E_CAPABILITY: actual Identification producer required".into());
                }
                let selected=self.recognition_reinspection_scope(&q["scope"],b,&cancel)?;
                let witness=&selected["sourceTask"];let stage=witness["stage"].as_u64().ok_or("E_TYPE: source stage")?;
                let(pin,checkpoint)=journal.historical_checkpoint(id,Some(stage),b)?;
                if witness["task"]!=id||witness["checkpoint"]!=pin||checkpoint.execution_status!="completed"||
                    checkpoint.native_state["construction"]!=selected["construction"]||
                    checkpoint.native_state["outputs"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==&selected["object"]||row["object"]==selected["object"])){
                    return Err("E_SCOPE: selected recognition is not an output of the authenticated completed task".into());
                }
                let saved=checkpoint.native_state["objects"].as_array().and_then(|rows|rows.iter().find(|row|row["id"]==selected["construction"]&&row["type"]=="owned:E08-construction"))
                    .ok_or("E_INTEGRITY: actual completed recognition construction")?;
                let visible=self.generated.get(operative::field(&selected,"construction")?).ok_or("E_UNAVAILABLE: reopen the original recognition")?;
                for key in ["source","pixels","masks","measurements","interpretations","calibrations","taxonomy"]{
                    let original=&saved["payload"][key];b.charge(crate::native_program::value_bytes(original,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
                    if original!=&visible["payload"][key]{return Err("E_INTEGRITY: original recognition differs from the completed checkpoint".into());}
                }
                Some(selected)
            };
            return self.submit_action_variation(&mut journal,spec,&host,Some(operative::field(q,"instruction")?),selected,b,&cancel);
        }
        if operation=="state"{return progress(&journal,id,b);}
        if operation=="receipt"{return journal.receipt(id,q["stage"].as_u64(),None,b);}
        if operation=="events"{return journal.events(id,q["after"].as_u64(),u32::try_from(q["limit"].as_u64().unwrap_or(16).min(u64::from(policy.queue_scan)))?,b);}
        if matches!(operation,"pause"|"cancel"){
            journal.interrupt(id,operation,&json!({"source":"authorized derivative action","caller":self.caller}),operation=="cancel",b)?;
            return progress(&journal,id,b);
        }
        self.restore_task_sources(&journal,&spec,b,&cancel)?;self.action_task_scope(&spec)?;
        host=self.action_task_host(b)?;
        let admission=crate::native_tasks::NativeAdmission::new(&host)?;
        match operation{
            "resume"=>{journal.resume(id,&admission,b)?;progress(&journal,id,b)},
            "recover"=>{journal.recover_task(id,&admission,b)?;progress(&journal,id,b)},
            "run"=>{
                drop(journal);drop(spec);drop(admission);host["task"]=json!(id);host["operation"]=json!("run");host["budget"]=serde_json::to_value(remaining(b)?)?;
                let mut execute=|call:&operative::tasks::StageCall,live:Arc<AtomicBool>,available:&Limits,reads:Arc<operative::ReadMeter>|self.task_stage(&host,call,live,available,reads);
                crate::native_tasks::run_next_metered(&host,cancel,b,&mut execute)
            },
            "result"=>self.restore_action_task(&journal,&spec,q,b,&cancel),
            "candidate"=>self.inspect_methodology_candidate(&journal,&spec,q,b,&cancel),
            _=>Err("E_UNSUPPORTED: bound derivative task operation".into()),
        }
    }
    /// Reopen the exact completed Methodology population, not a UI-supplied
    /// design or its raster rendering. These descriptors name existing durable
    /// checkpoints; they grant neither construction nor publication rights.
    fn methodology_candidate_handles(&self,spec:&TaskSpec,restored:&RestoredProduction,b:&mut Budget<'_>)->Result<Vec<Value>>{
        if self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))||
            spec.entry.namespace!=self.source.namespace()||spec.entry.revision!=self.source.revision()||spec.entry.operation!="methodology.produce-task"{
            return Ok(Vec::new());
        }
        let result=&restored.invocation["result"];
        if result["state"]!="constructed-native-population"||result["receiverModified"]!=false||result["canonicalMutation"]!=false{return Ok(Vec::new());}
        let population=result["population"].as_array().ok_or("E_INTEGRITY: completed Methodology population")?;
        let outputs=result["outputs"].as_array().ok_or("E_INTEGRITY: completed Methodology realizations")?;
        if population.len()!=outputs.len(){return Err("E_INTEGRITY: population and realization extent differ".into());}
        let mut realized=BTreeMap::new();
        for row in outputs{
            b.charge(1,0)?;
            let index=row["index"].as_u64().ok_or("E_TYPE: realized candidate index")?;
            if realized.insert(index,row).is_some(){return Err("E_INTEGRITY: duplicate realized candidate".into());}
        }
        let mut seen=BTreeSet::new();let mut handles=Vec::new();
        for row in population{
            b.charge(1,0)?;
            let index=row["index"].as_u64().ok_or("E_TYPE: native candidate index")?;
            if !seen.insert(index){return Err("E_INTEGRITY: duplicate native candidate".into());}
            let actual=&realized.get(&index).ok_or("E_INTEGRITY: candidate has no matching realization")?["production"];
            if row["native"].is_null()||row["validation"]["valid"]!=true||actual["namespace"]!=spec.request["producer"]["namespace"]||
                actual["revision"]!=spec.request["producer"]["revision"]||actual["receipt"].is_null(){
                return Err("E_INTEGRITY: candidate or exact native realization is incomplete".into());
            }
            let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"task":spec.id,
                "checkpoint":restored.invocation["taskCheckpoint"]["checkpoint"],"stage":restored.invocation["taskCheckpoint"]["stage"],
                "index":index,"producer":{"namespace":actual["namespace"],"revision":actual["revision"],"mechanism":actual["mechanism"]},
                "construction":actual["result"]["construction"],"state":"retained-native-candidate","independentAcceptance":"pending"});
            b.output(&handle)?;handles.push(handle);
        }
        Ok(handles)
    }

    /// Build a lossless evidence envelope for a single selected candidate.
    /// The caller must already hold the receiver's exact task authority.
    /// Source transfer additionally checks live export/share permission. It is
    /// not a K01 file and must never be treated as an admitted Character.
    fn methodology_candidate_evidence(&self,spec:&TaskSpec,restored:&RestoredProduction,selection:&Value,b:&mut Budget<'_>,cancel:&AtomicBool,transfer:bool)->Result<Value>{
        let index=selection["index"].as_u64().ok_or("E_TYPE: actual selected candidate index")?;
        let handles=self.methodology_candidate_handles(spec,restored,b)?;
        let handle=handles.iter().find(|row|row["index"].as_u64()==Some(index)).ok_or("E_REFERENT: selected candidate is not in the actual completed population")?;
        for key in ["namespace","revision","task","checkpoint","stage","index"]{
            if selection.get(key)!=handle.get(key){return Err("E_STALE: selected candidate checkpoint or source pin changed".into());}
        }
        self.check_output_retention(&restored.invocation["dependencies"],if transfer{"share"}else{"local"},cancel)?;
        if transfer{self.check_output_retention(&restored.invocation["dependencies"],"export",cancel)?;}
        let result=&restored.invocation["result"];
        let candidate=result["population"].as_array().ok_or("E_TYPE: actual native population")?.iter().find(|row|row["index"].as_u64()==Some(index)).ok_or("E_REFERENT: actual candidate")?;
        let production=&result["outputs"].as_array().ok_or("E_TYPE: actual realizations")?.iter().find(|row|row["index"].as_u64()==Some(index)).ok_or("E_REFERENT: actual candidate realization")?["production"];
        let realization=&production["result"];
        // The entire owned construction and its independent output objects
        // are retained, including any geometry, feature relationships, native
        // morphology and materials. A preview image is never a substitute.
        let bytes=crate::native_program::value_bytes(candidate,b.limits.memory_bytes,0)?.checked_add(
            crate::native_program::value_bytes(realization,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(8192))
            .ok_or("E_LIMIT: retained candidate evidence")?;
        if bytes.checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes)||bytes>self.available_memory()? / 3{
            return Err("E_RESOURCE_EXHAUSTED: exact retained candidate construction requires its full bounded source grant".into());
        }
        let _copy=self.reserve_external(bytes.checked_mul(2).ok_or("E_LIMIT: candidate evidence copy")?)?;
        b.charge(bytes.div_ceil(16)+1,0)?;
        let source=json!({"schema":"asterion.retained-methodology-candidate/1","selection":handle,"candidate":candidate,
            "realization":{"namespace":production["namespace"],"revision":production["revision"],"mechanism":production["mechanism"],
                "receipt":production["receipt"],"result":realization},
            "provenance":{"methodologyManifest":self.source.reader.manifest().chunk_digest()?.to_string(),"taskEntry":spec.entry,
                "pins":spec.pins,"taskReceipt":restored.invocation["receipt"],"dependencies":restored.invocation["dependencies"]},
            "canonicalMutation":false,"claimsCanonicalTruth":false,"independentlyAccepted":false});
        let(native,encoded)=crate::native_program::canonical_extent(&source,b.limits.memory_bytes,0)?;
        if native.checked_add(encoded.checked_mul(2).ok_or("E_LIMIT: retained source encoding")?).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: retained candidate provenance digest".into());
        }
        b.charge(encoded.div_ceil(32)+1,0)?;
        let digest=operative::digest("native-retained-methodology-candidate",&source)?;
        Ok(json!({"root":digest,"native":source,"sha256":digest,"claimsCanonicalTruth":false}))
    }
    /// Called only with an opening-host-authorized source session by E09.
    /// Never accepts a copied candidate object or a path from a production UI.
    pub(super) fn retained_methodology_source(&mut self,selection:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<(Value,RestoredBuffers)>{
        if self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2)){
            return Err("E_AUTHORITY: retained original methodology requires the exact trusted K02 source".into());
        }
        let host=self.action_task_host(b)?;
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let journal=Journal::open(operative::field(&host,"journal")?,policy,false,b)?;
        let spec=journal.specification(operative::field(selection,"task")?,b)?;
        self.action_task_owner_scope(&spec)?;
        self.restore_task_sources(&journal,&spec,b,&cancel)?;self.action_task_scope(&spec)?;
        let restored=self.restore_task_invocation(&journal,&spec,selection,b,&cancel)?;
        let evidence=self.methodology_candidate_evidence(&spec,&restored,selection,b,&cancel,true)?;
        let realization=&evidence["native"]["realization"];
        let owner=operative::field(realization,"namespace")?;let revision=operative::field(realization,"revision")?;
        let mut selected=BTreeMap::new();
        // An artifact of a different population member must never be
        // admitted through this selected construction's source capability.
        for artifact in realization["result"]["artifacts"].as_array().into_iter().flatten(){
            b.branch()?;let id=operative::field(artifact,"id")?;
            let key=(owner.to_owned(),revision.to_owned(),id.to_owned());
            let buffer=restored.buffers.get(&key).ok_or("E_INTEGRITY: selected original artifact has no authenticated checkpoint bytes")?;
            if artifact["bytes"]!=buffer.descriptor()||buffer.len()==0||selected.insert(key,buffer.clone()).is_some(){
                return Err("E_INTEGRITY: selected original artifact descriptor or identity changed".into());
            }
        }
        Ok((evidence,selected))
    }
    fn inspect_methodology_candidate(&self,journal:&Journal,spec:&TaskSpec,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"namespace"|"revision"|"expected"|"task"|"checkpoint"|"stage"|"index"|"pointer"|"after"|"limit"|"budget"))){
            return Err("E_PERMISSION: inspection selects existing candidate content, never a new construction".into());
        }
        let restored=self.restore_task_invocation(journal,spec,q,b,cancel)?;
        let evidence=self.methodology_candidate_evidence(spec,&restored,q,b,cancel,false)?;
        let pointer=q["pointer"].as_str().unwrap_or("");
        if pointer.len()as u64>b.limits.memory_bytes/32{return Err("E_LIMIT: candidate inspection pointer".into());}
        let selected=evidence["native"].pointer(pointer).ok_or("E_REFERENT: actual native candidate content")?;
        let limit=q["limit"].as_u64().unwrap_or(16);
        if limit==0||limit>64{return Err("E_LIMIT: candidate inspection page".into());}
        let start=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
        let escape=|key:&str|key.replace('~',"~0").replace('/',"~1");
        let summarize=|key:String,value:&Value,path:String|->Value{
            match value{
                Value::Array(values)=>json!({"key":key,"pointer":path,"kind":"array","extent":values.len()}),
                Value::Object(values)=>json!({"key":key,"pointer":path,"kind":"object","extent":values.len()}),
                Value::String(value)=>{let preview=value.chars().take(256).collect::<String>();
                    json!({"key":key,"pointer":path,"kind":"text","value":preview,"truncated":preview.len()!=value.len()})},
                _=>json!({"key":key,"pointer":path,"kind":"literal","value":value})
            }
        };
        let mut rows=Vec::new();
        let extent=match selected{
            Value::Object(values)=>{
                for(key,value)in values.iter().skip(start).take(limit as usize){b.charge(1,0)?;rows.push(summarize(key.clone(),value,format!("{pointer}/{}",escape(key))));}
                values.len()
            },
            Value::Array(values)=>{
                for(index,value)in values.iter().enumerate().skip(start).take(limit as usize){b.charge(1,0)?;rows.push(summarize(index.to_string(),value,format!("{pointer}/{index}")));}
                values.len()
            },
            Value::String(value)=>{
                // Strings are paged by Unicode scalar, never split UTF-8.
                let mut count=0usize;let mut page=String::new();
                for ch in value.chars(){if count>=start&&count-start<(limit as usize).saturating_mul(64){page.push(ch);}
                    count=count.checked_add(1).ok_or("E_LIMIT: candidate text extent")?;if count%4096==0{b.charge(4096,0)?;}}
                b.charge((count%4096+1)as u64,0)?;
                let taken=page.chars().count();let end=start.checked_add(taken).ok_or("E_LIMIT: candidate text cursor")?;
                if start>count{return Err("E_RANGE: candidate text page".into());}
                let value=json!({"protocol":"asterion.methodology-candidate-inspection/1","selection":evidence["native"]["selection"],
                    "sourceDigest":evidence["root"],"pointer":pointer,"kind":"text","text":page,"extent":count,"after":if end<count{Some(end)}else{None::<usize>}});
                b.output(&value)?;return Ok(value);
            },
            _=>{if start>0{return Err("E_RANGE: candidate literal page".into());}rows.push(summarize("value".into(),selected,pointer.into()));1}
        };
        if start>extent{return Err("E_RANGE: candidate content page".into());}
        let end=start.checked_add(rows.len()).ok_or("E_LIMIT: candidate content cursor")?;
        let result=json!({"protocol":"asterion.methodology-candidate-inspection/1","selection":evidence["native"]["selection"],
            "sourceDigest":evidence["root"],"pointer":pointer,"kind":"children","entries":rows,"extent":extent,"after":if end<extent{Some(end)}else{None::<usize>}});
        b.output(&result)?;Ok(result)
    }
    // Read back the exact original retained by the correction's authorized
    // input closure. This is not a new inference, import or publication.
    fn restore_sparse_raster_baseline(&mut self,journal:&Journal,spec:&TaskSpec,scope:&Value,result:&Value,
        b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        use super::resource_buffer::NativeBuffer;

        let profile=match self.source.reader.manifest().manifest.profile{
            Some(Profile::Executable(1))=>"E01",Some(Profile::Executable(2))=>"E02",
            _=>return Err("E_PERMISSION: retained raster baseline belongs to its actual visual producer".into())
        };
        let namespace=self.source.namespace();
        let revision=self.source.revision();
        let raw=&scope["rawBaseline"];
        let id=operative::field(raw,"object")?;
        let construction=operative::field(raw,"construction")?;
        let resource=operative::field(raw,"resource")?;
        let digest=operative::field(raw,"sha256")?;
        decode_hex::<32>(digest)?;
        let edit=&spec.request["nativeEdit"];
        let inputs=spec.request["nativeInputs"]["source"].as_array().filter(|rows|rows.len()==1)
            .ok_or("E_BINDING: recovered raster correction has no exact source input")?;
        let source=&inputs[0];
        let edit_extent=crate::native_program::value_bytes(edit,b.limits.memory_bytes/4,0)?;
        let _edit=self.reserve_external(edit_extent.checked_mul(4).ok_or("E_LIMIT: restored raster selection verification")?)?;
        b.charge(edit_extent.div_ceil(16)+1,0)?;
        let enlargement=scope["scope"]=="native-proportional-raster-reconstruction";
        if self.output_only||spec.entry.namespace!=namespace||spec.entry.revision!=revision||
            raw["namespace"]!=namespace||raw["revision"]!=revision||raw["replacement"]!="not-authorized"||
            id==construction||id==resource||construction==resource||
            scope["canonicalPublication"]!=false||scope["source"]!=id||scope["resource"]!=resource||scope["construction"]!=construction||
            spec.context["selection"]["object"]!=id||spec.context["selection"]["namespace"]!=namespace||
            spec.context["selection"]["revision"]!=revision||source["object"]!=resource||source["namespace"]!=namespace||
            source["revision"]!=revision||spec.request["nativeReferenceMode"]!="reconstruction"||!spec.request["nativeProtection"].is_null(){
            return Err("E_BINDING: recovered raster differs from its authorized retained request".into());
        }
        if enlargement{
            if !edit.is_null()||scope.get("localGrade").is_some()||scope.get("selectionDigest").is_some()||
                scope["comparisonGrid"]!=spec.context["selection"]["comparisonGrid"]{
                return Err("E_BINDING: whole-image reconstruction cannot masquerade as a protected local repair".into());
            }
        }else if scope["scope"]!="native-sparse-image-region-correction"||scope["outsideRegion"]!="protected-exact-source-samples"||
            spec.context["selection"]["point"]!=scope["point"]||edit["schema"]!="asterion.image-region-correction/1"||
            scope["selectionDigest"]!=operative::digest("owned-native-image-selection/v1",edit)?||
            scope["localization"]!=edit["localization"]||scope["acquiredFeature"]!=edit["feature"]["label"]||
            scope.get("localGrade")!=edit.get("localGrade")||
            scope["preserveSourceAlphaRequested"].as_bool()!=Some(edit["preserveSourceAlpha"]==true){
            return Err("E_BINDING: recovered raster correction differs from its authorized retained request".into());
        }
        let captured=&spec.context["transientInputs"];
        if captured["schema"]!="asterion.task-inputs/1"||captured["namespace"]!=namespace||captured["revision"]!=revision{
            return Err("E_BINDING: recovered raster baseline is not in this authenticated input closure".into());
        }
        let records=&captured["records"];
        let image=&records[id];
        let image_body=&image["payload"];
        let origin=&records[construction];
        let raw_record=&records[resource];
        let raw_body=&raw_record["payload"];
        let size=raw_body["size"].as_u64().filter(|size|*size>0).ok_or("E_TYPE: captured original raster extent")?;
        if image["type"]!="media:image"||image_body["role"]!="executable.results"||image_body["mime"]!="image/png"||
            image_body["construction"]!=construction||image_body["resource"]!=resource||
            (!enlargement&&(image_body["width"]!=spec.request["width"]||image_body["height"]!=spec.request["height"]))||
            !super::action_forms::retained_raster_construction(origin,profile,revision)||
            raw_record["type"]!="native:resource"||raw_body["mime"]!="image/png"||raw_body["construction"]!=construction||
            raw_body["sha256"]!=digest||raw_body["originRevision"]!=revision{
            return Err("E_INTEGRITY: captured raw image, construction and original PNG are not one retained result".into());
        }
        let outputs=result["outputs"].as_array().filter(|rows|rows.len()==1).ok_or("E_INCOMPLETE: actual corrected raster output")?;
        let candidate_id=operative::field(&outputs[0],"object")?;
        let candidate=self.generated.get(candidate_id).ok_or("E_INCOMPLETE: retained corrected raster")?;
        let candidate_body=&candidate["payload"];
        let candidate_construction=operative::field(candidate_body,"construction")?;
        let candidate_resource=operative::field(candidate_body,"resource")?;
        let candidate_origin=self.generated.get(candidate_construction).ok_or("E_INCOMPLETE: retained corrected construction")?;
        let lineage=if enlargement{
            let dimension=|v:&Value|v.as_u64().ok_or("E_TYPE: exact reconstruction dimension");
            let grid=super::action_forms::proportional_enlargement_grid(
                [dimension(&image_body["width"])?,dimension(&image_body["height"])?],
                [dimension(&spec.request["width"])?,dimension(&spec.request["height"])?])?;
            grid==scope["comparisonGrid"]&&super::action_forms::retained_enlargement_uses_raw(
                raw,candidate_body,&candidate_origin["payload"],&grid)
        }else{super::action_forms::refinement_uses_raw_baseline(raw,candidate_body,&candidate_origin["payload"])};
        if candidate_id==id||candidate_construction==construction||candidate_resource==resource||
            outputs[0]["namespace"]!=namespace||outputs[0]["revision"]!=revision||outputs[0]["outputView"]!=false||
            candidate["type"]!="media:image"||candidate_body["role"]!="executable.results"||candidate_body["mime"]!="image/png"||
            candidate_body["width"]!=spec.request["width"]||candidate_body["height"]!=spec.request["height"]||
            !self.artifacts.contains_key(candidate_resource)||
            !super::action_forms::retained_raster_construction(candidate_origin,profile,revision)||
            candidate_origin["payload"]["schema"]!="asterion.retained-tiled-visual-construction/1"||
            &candidate_origin["payload"]["editSelection"]!=edit||
            !lineage{
            return Err("E_INTEGRITY: recovered candidate does not match the retained raw, requested canvas and operation".into());
        }

        let maximum=b.limits.memory_bytes.min(self.available_memory()?)/2;
        let mut copy=8192u64;
        let mut missing=Vec::new();
        for (identity,record) in [(id,image),(construction,origin),(resource,raw_record)]{
            let body=&record["payload"];
            if SemanticId::from_str(identity)?.namespace.to_string()!=namespace||record["id"]!=identity||record["kind"]!="Object"||
                !body["outputRights"]["modes"].as_array().is_some_and(|modes|modes.iter().any(|mode|mode=="local"))||
                body["outputRights"]["originRevision"]!=revision||self.source.record("objects",identity,b)?.is_some(){
                return Err("E_PERMISSION: recovery cannot replace canonical or nonlocal raster state".into());
            }
            self.check_output_retention(&body["consumption"],"local",cancel)?;
            let bytes=crate::native_program::value_bytes(record,maximum,0)?;
            b.charge(bytes.div_ceil(32)+1,0)?;
            if let Some(current)=self.generated.get(identity){
                self.retained_output_right(identity,&current["payload"],"local")?;
                self.check_output_retention(&current["payload"]["consumption"],"local",cancel)?;
                let saved=body.as_object().ok_or("E_TYPE: captured raster record")?;
                let live=current["payload"].as_object().ok_or("E_TYPE: live raster record")?;
                if current["id"]!=identity||current["type"]!=record["type"]||current["kind"]!=record["kind"]||
                    saved.iter().filter(|(k,_)|!matches!(k.as_str(),"consumption"|"outputRights")).any(|(k,v)|live.get(k)!=Some(v))||
                    live.keys().filter(|k|!matches!(k.as_str(),"consumption"|"outputRights")).any(|k|!saved.contains_key(k)){
                    return Err("E_CONFLICT: live raster state differs from the original captured result".into());
                }
            }else{
                copy=copy.checked_add(bytes).and_then(|bytes|bytes.checked_add(identity.len()as u64+512))
                    .ok_or("E_LIMIT: retained raster recovery objects")?;
                missing.push((identity,record));
            }
        }
        let descriptor=&captured["buffers"][resource];
        if !descriptor.is_object(){return Err("E_INCOMPLETE: no authenticated original PNG bytes".into());}
        let live_buffer=self.artifacts.get(resource);
        let restore_bytes=live_buffer.is_none();
        if live_buffer.is_some_and(|buffer|buffer.len()!=size)||
            live_buffer.is_some()&&!self.generated.contains_key(resource){
            return Err("E_CONFLICT: live original raster artifact differs from its captured resource".into());
        }
        if !missing.is_empty()&&Arc::strong_count(&self.generated)>1{
            for (identity,record) in self.generated.iter(){
                copy=copy.checked_add(crate::native_program::value_bytes(record,maximum,0)?)
                    .and_then(|bytes|bytes.checked_add(identity.len()as u64+512)).ok_or("E_LIMIT: retained raster recovery record map")?;
            }
        }
        if restore_bytes&&Arc::strong_count(&self.artifacts)>1{
            for (identity,buffer) in self.artifacts.iter(){
                copy=copy.checked_add(buffer.resident_bytes()?).and_then(|bytes|bytes.checked_add(identity.len()as u64+512))
                    .ok_or("E_LIMIT: retained raster recovery artifact map")?;
            }
        }
        let remaining=maximum.checked_sub(copy).ok_or("E_RESOURCE_EXHAUSTED: exact retained raster recovery memory")?;
        let _copy=self.reserve_external(copy)?;
        b.charge(copy.div_ceil(64)+1,0)?;
        let opened=if !restore_bytes{None}
            else if descriptor.get("taskCheckpointBuffer").is_some(){
                let checkpoint=operative::tasks::HistoricalBuffer::reopen(journal,descriptor,b)?;
                let held=checkpoint.resident_bytes()?.checked_add(4096).filter(|bytes|*bytes<=remaining)
                    .ok_or("E_RESOURCE_EXHAUSTED: original raster checkpoint capability")?;
                let reservation=self.reserve_external(held)?;
                if checkpoint.bytes()!=size||checkpoint.sha256()!=digest||descriptor["taskCheckpointBuffer"]["mediaType"]!="image/png"{
                    return Err("E_INTEGRITY: authorized checkpoint bytes differ from the raw raster".into());
                }
                checkpoint.verify(b)?;
                Some((NativeBuffer::Checkpoint(Arc::new(checkpoint)),reservation))
            }else{
                let values=descriptor["nativeBytes"].as_array().filter(|values|values.len()as u64==size)
                    .ok_or("E_INTEGRITY: original raster input octets")?;
                let held=size.checked_add(4096).filter(|bytes|*bytes<=remaining)
                    .ok_or("E_RESOURCE_EXHAUSTED: captured original raster bytes")?;
                let reservation=self.reserve_external(held)?;
                b.charge(size.checked_add(1).ok_or("E_LIMIT: captured raster byte work")?,0)?;
                let mut bytes=Vec::new();bytes.try_reserve_exact(values.len())?;
                for block in values.chunks(65536){
                    b.check()?;
                    for value in block{bytes.push(u8::try_from(value.as_u64().ok_or("E_TYPE: captured raster octet")?)?);}
                }
                if format!("{:x}",Sha256::digest(&bytes))!=digest{
                    return Err("E_INTEGRITY: captured original raster content hash".into());
                }
                Some((NativeBuffer::Inline(bytes),reservation))
            };
        let handle=json!({"object":id,"namespace":namespace,"revision":revision,"outputView":false});
        b.output(&handle)?;
        // Commit only this already authorized retained original, with its old
        // rights. Never replace a live identity, even with captured metadata.
        let authority=self.leases.clone();let book=authority.lock().map_err(|_|"E_INTERNAL: raster recovery retention authority")?;
        let now=if self.live_clock{std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()}else{self.now};
        for record in [image,origin,raw_record]{
            super::production::validate_retention(&record["payload"]["consumption"],"local",now,&book)?;
        }
        b.check()?;
        if !missing.is_empty(){
            let retain=Arc::make_mut(&mut self.generated);
            for (identity,record) in missing{retain.insert(identity.to_owned(),record.clone());}
        }
        if let Some((bytes,_reservation))=opened{Arc::make_mut(&mut self.artifacts).insert(resource.to_owned(),bytes);}
        Ok(handle)
    }

    fn restore_action_task(&mut self,journal:&Journal,spec:&TaskSpec,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let restored=self.restore_task_invocation(journal,spec,q,b,cancel)?;
        let candidates=self.methodology_candidate_handles(spec,&restored,b)?;
        let mut result=self.accept_restored_production_metered(&restored,b,cancel)?;
        drop(restored);
        if let Some(scope)=spec.context.get("retainedRasterCorrection"){
            let raw=self.restore_sparse_raster_baseline(journal,spec,scope,&result,b,cancel)?;
            result["previousResult"]=json!({"outputs":[raw]});
            result["correction"]=scope.clone();
            b.output(&result)?;
        }
        if super::creative_tasks::is_creative(spec){result["creativeTask"]=super::creative_tasks::binding(spec)?;}
        if spec.context["selection"]["retainedSpatialCorrection"]["schema"]=="asterion.retained-spatial-animation-correction/1"{
            let construction=operative::field(&result,"construction")?;
            let actual=self.generated.get(construction).ok_or("E_INTEGRITY: verified corrected spatial construction")?;
            result["spatialCorrectionEvidence"]=actual["payload"]["spatialRevision"]["correction"].clone();
            result["correction"]=spec.context["selection"]["retainedSpatialCorrection"].clone();
        }
        if spec.context["selection"]["retainedPlanarCorrection"]["schema"]=="asterion.retained-planar-animation-correction/1"{
            let construction=operative::field(&result,"construction")?;
            let actual=self.generated.get(construction).ok_or("E_INTEGRITY: verified corrected planar construction")?;
            result["animationCorrectionEvidence"]=actual["payload"]["animationSourceState"]["correction"].clone();
            result["correction"]=spec.context["selection"]["retainedPlanarCorrection"].clone();
        }
        if !candidates.is_empty(){result["methodologyCandidates"]=json!(candidates);}
        if let Some(scope)=spec.context.get("recognitionCorrectionScope"){
            // Reopen the exact completed original on recovery if needed.
            // Neither the selected scope nor the proof is UI-supplied.
            let witness=&scope["sourceTask"];let original_task=operative::field(witness,"task")?;
            let original=journal.specification(original_task,b)?;self.action_task_scope(&original)?;
            let stage=witness["stage"].as_u64().ok_or("E_TYPE: original recognition stage")?;
            let(pin,checkpoint)=journal.historical_checkpoint(original_task,Some(stage),b)?;
            if witness["checkpoint"]!=pin||checkpoint.execution_status!="completed"||checkpoint.native_state["construction"]!=scope["construction"]{
                return Err("E_INTEGRITY: protected recognition baseline checkpoint changed".into());
            }
            drop(checkpoint);
            let original_id=operative::field(scope,"object")?;
            if !self.generated.contains_key(original_id){
                let restored_original=self.restore_task_invocation(journal,&original,&json!({"stage":stage}),b,cancel)?;
                self.accept_restored_production_metered(&restored_original,b,cancel)?;
            }
            let mut proofs=Vec::new();let mut rejected=Vec::new();
            for output in result["outputs"].as_array().into_iter().flatten(){
                let Some(id)=output.as_str().or_else(||output["object"].as_str())else{continue;};
                let readings=self.generated.get(id).and_then(|row|row["payload"]["interpretations"].as_array()).map(Vec::len).unwrap_or(0);
                for index in 0..readings{
                    b.charge(1,0)?;b.check()?;
                    let comparison=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":scope["object"],
                        "reading":scope["reading"],"subject":scope["subject"],"kind":scope["kind"],"family":scope["family"],
                        "operation":"compare","alternativeObject":id,"alternativeReading":index});
                    match self.recognition_compare(&comparison,b,cancel){
                        Ok(mut proof)=>{
                            proof["verification"]["newInference"]=json!(true);
                            proof["verification"]["actualReinspectionCheckpoint"]=result["taskCheckpoint"].clone();
                            b.output(&proof)?;proofs.push(proof);
                        }
                        Err(error)=>{
                            let reason=error.to_string();
                            if !reason.starts_with("E_SCOPE:")&&!reason.starts_with("E_REFERENT:"){return Err(error);}
                            let rejected_reading=json!({"object":id,"reading":index,"reason":reason});
                            b.output(&rejected_reading)?;rejected.push(rejected_reading);
                        }
                    }
                }
            }
            result["recognitionCorrection"]=json!({"schema":"asterion.scoped-recognition-reinspection/1","scope":scope,
                "originalTask":witness,"candidateTask":result["taskCheckpoint"],
                "status":if proofs.is_empty(){"no-protected-candidate"}else{"verified-protected-candidates"},
                "verified":proofs,"rejected":rejected,"originalRetained":true,"canonicalPublication":false});
            b.output(&result["recognitionCorrection"])?;
        }
        if self.source.reader.manifest().manifest.profile==Some(Profile::Executable(8))&&spec.entry.operation.starts_with("identify/task/")&&spec.context["variationAllowed"]==true{
            result["reinspection"]=json!({"task":spec.id,"namespace":self.source.namespace(),"revision":self.source.revision(),
                "scope":"same-native-evidence-reinspection","preservesOriginalResult":true,"protectedOutputCorrectionEstablished":false});
        }
        if spec.context["variationAllowed"]==true{
            result["variation"]=json!({"task":spec.id,"namespace":self.source.namespace(),"revision":self.source.revision(),
                "scope":"same-native-request-fresh-seed","selectedFeatureCorrection":false});
        }
        Ok(result)
    }
    pub(super) fn restore_task_invocation(&self,journal:&Journal,spec:&TaskSpec,q:&Value,b:&mut Budget<'_>,_cancel:&AtomicBool)->Result<RestoredProduction>{
        let state=journal.state(&spec.id,b)?;
        if state["task"]["status"]!="completed"{return Err("E_STATE: only completed immutable task outputs can enter a native result view".into());}
        let stage=q["stage"].as_u64();let(checkpoint_pin,mut checkpoint)=journal.historical_checkpoint(&spec.id,stage,b)?;
        if checkpoint.execution_status!="completed"{return Err("E_STATE: selected checkpoint has no complete conventional output".into());}
        let witnessed=journal.receipt(&spec.id,Some(checkpoint.stage),None,b)?;
        let mut invocation=witnessed["receipt"]["actual"].clone();
        if invocation["namespace"]!=spec.entry.namespace||invocation["revision"]!=spec.entry.revision||invocation["mechanism"]!=spec.entry.mechanism||
            witnessed["receipt"]["spec"]!=checkpoint.task_spec||invocation["taskBinding"]["task"]!=spec.id||invocation["taskBinding"]["stage"]!=checkpoint.stage{
            return Err("E_INTEGRITY: retained output execution origin differs from the authenticated task checkpoint".into());
        }
        verify_retained_document_correction(spec,&checkpoint.native_state,b)?;
        super::structural_correction::verify_drawing_result(spec,&checkpoint.native_state,b)?;
        super::spatial_animation_interface::verify_spatial_task_result(spec,&checkpoint.native_state,b)?;
        super::planar_animation_interface::verify_planar_task_result(spec,&checkpoint.native_state,b)?;
        let mut artifacts=BTreeMap::new();
        for id in &checkpoint.artifacts{let actual=journal.artifact_info(&spec.id,Some(checkpoint.stage),id,b)?;
            if artifacts.insert(actual.name.clone(),(id.clone(),actual)).is_some(){return Err("E_IDENTITY: duplicate retained task artifact name".into());}}
        let mut restore=Restore{journal,task:&spec.id,stage:checkpoint.stage,artifacts:&artifacts,budget:b,held:0,productions:Vec::new(),dependencies:Vec::new(),buffers:BTreeMap::new()};
        restore.state(&mut checkpoint.native_state,&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,
            &operative::digest("native-production-receipt",&invocation["receipt"])?,0)?;
        for dependency in invocation["dependencies"].as_array().into_iter().flatten(){if !restore.dependencies.contains(dependency){restore.dependencies.push(dependency.clone());}}
        invocation["productions"]=json!(std::mem::take(&mut restore.productions));invocation["dependencies"]=json!(std::mem::take(&mut restore.dependencies));
        let buffers=std::mem::take(&mut restore.buffers);drop(restore);
        invocation["result"]=checkpoint.native_state;
        invocation["taskCheckpoint"]=json!({"task":spec.id,"checkpoint":checkpoint_pin,"stage":checkpoint.stage,"recoveredActualBytes":true,"newExecution":false});
        Ok(RestoredProduction{invocation,buffers})
    }
}

struct Restore<'a,'b,'c>{journal:&'a Journal,task:&'a str,stage:u64,artifacts:&'a BTreeMap<String,(String,Artifact)>,
    budget:&'b mut Budget<'c>,held:u64,productions:Vec<Value>,dependencies:Vec<Value>,buffers:RestoredBuffers}
impl Restore<'_,'_,'_>{
    fn state(&mut self,state:&mut Value,namespace:&str,revision:&str,mechanism:&str,receipt:&str,depth:u32)->Result<()>{
        self.budget.charge(1,0)?;if depth>self.budget.limits.depth{return Err("E_RESOURCE_EXHAUSTED: recovered output depth".into());}
        if state.get("result").is_some()&&state.get("receipt").is_some()&&state.get("mechanism").is_some()&&state.get("namespace").is_some()&&state.get("revision").is_some(){
            let namespace=operative::field(state,"namespace")?.to_owned();let revision=operative::field(state,"revision")?.to_owned();let mechanism=operative::field(state,"mechanism")?.to_owned();
            let receipt=operative::digest("native-production-receipt",&state["receipt"])?;
            for dependency in state["dependencies"].as_array().into_iter().flatten(){if !self.dependencies.contains(dependency){self.dependencies.push(dependency.clone());}}
            self.state(&mut state["result"],&namespace,&revision,&mechanism,&receipt,depth+1)?;
            self.productions.push(json!({"namespace":namespace,"revision":revision,"mechanism":mechanism,"receiptDigest":receipt,
                "resultDigest":operative::digest("native-produced-state",&state["result"])?}));return Ok(());
        }
        if let Some(values)=state.get_mut("artifacts").and_then(Value::as_array_mut){for artifact in values{
            if artifact.get("bytes").is_some(){return Err("E_INTEGRITY: checkpoint output bypasses durable byte retention".into());}
            let name=operative::field(artifact,"taskArtifactName")?;let (record,actual)=self.artifacts.get(name).ok_or("E_PERMISSION: output artifact is outside the actual checkpoint closure")?;
            if name!=format!("{namespace}@{revision}/{}",operative::field(artifact,"id")?)||artifact["namespace"]!=namespace||artifact["revision"]!=revision||
                artifact["mime"]!=actual.media_type||artifact["sha256"]!=actual.sha256||artifact["size"].as_u64()!=Some(actual.bytes){return Err("E_INTEGRITY: retained artifact metadata differs from actual bytes".into());}
            let authority=self.journal.receipt(self.task,Some(self.stage),Some(record),self.budget)?;
            let authority=&authority["receipt"];
            let original_mechanism=artifact["originMechanism"].as_str().unwrap_or(mechanism);let original_receipt=artifact["originReceipt"].as_str().unwrap_or(receipt);
            if authority["namespace"]!=namespace||authority["revision"]!=revision||authority["mechanism"]!=original_mechanism||authority["executionReceipt"]!=original_receipt||
                authority["artifact"]!=artifact["id"]||authority["sha256"]!=actual.sha256||authority["construction"]!=artifact["construction"]{return Err("E_EVIDENCE: durable artifact producer authority mismatch".into());}
            let buffer=operative::tasks::HistoricalBuffer::capture(self.journal,self.task,self.stage,record,self.budget)?;
            let projected=buffer.resident_bytes()?.checked_add(8192).ok_or("E_LIMIT: restored artifact projection")?;
            self.held=self.held.checked_add(projected).filter(|n|*n<=self.budget.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: recovered output bytes and descriptors")?;
            buffer.verify(self.budget)?;let descriptor=buffer.descriptor();
            self.buffers.insert((namespace.into(),revision.into(),operative::field(artifact,"id")?.into()),NativeBuffer::Checkpoint(Arc::new(buffer)));
            let fields=artifact.as_object_mut().ok_or("E_TYPE: retained artifact")?;
            for name in ["taskArtifactName","retainedBytes","namespace","revision","size","originMechanism","originReceipt"]{fields.remove(name);}
            fields.insert("bytes".into(),descriptor);
        }}
        match state{Value::Object(fields)=>for(name,value)in fields{if name!="artifacts"{self.state(value,namespace,revision,mechanism,receipt,depth+1)?;}},
            Value::Array(values)=>for value in values{self.state(value,namespace,revision,mechanism,receipt,depth+1)?;},_=>{}}
        Ok(())
    }
}


#[cfg(test)]
mod exact_restart_source_fixtures{
    use super::*;
    use crate::neutral::identity::{Genesis,RevisionManifest};

    #[test]
    fn signed_methodology_form_projects_its_own_controls_and_population()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Default::default(),&cancel);
        let mut method=json!({"taxonomy":{"roots":["new-root"],"nodes":{"new-root":{"name":"Unique branch","leaves":["new-leaf"]}},
            "entries":{"new-leaf":{"name":"Unique leaf"}}},
            "controls":{"extent":{"title":"Signed extent","minimum":-2.5,"maximum":370.0,"default":245.125,"autonomous":false},
                "scope":{"minimum":3.0,"maximum":4.0,"default":"X"}},
            "selectionPolicy":{"minimumTerms":0,"maximumTerms":6,"fixedCount":3}});
        let form=methodology_form(&method,true,&mut b)?;
        assert_eq!(form["controls"]["extent"]["default"],245.125);
        assert_eq!(form["controls"]["extent"]["minimum"],-2.5);
        assert_eq!(form["controls"]["extent"]["maximum"],370.0);
        assert_eq!(form["controls"]["extent"]["autonomous"],false);
        assert_eq!(form["controls"]["scope"]["default"],"X");
        assert_eq!(form["minimumTerms"],0);
        assert_eq!(form["maximumTerms"],6);
        assert_eq!(form["fixedCount"],3);
        method["controls"]["extent"]["default"]=json!(371);
        assert!(methodology_form(&method,true,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn signed_methodology_form_removes_undeclared_selection_modes()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let mut method=json!({"taxonomy":{"roots":["root"],"nodes":{"root":{"name":"Branch","leaves":["leaf"]}},
            "entries":{"leaf":{"name":"Leaf"}}},"controls":{},"selectionPolicy":{"allowedKinds":["fixed"],"fixedCount":1}});
        let form=methodology_form(&method,true,&mut b)?;
        assert_eq!(form["openLiteral"],false);assert_eq!(form["allowedKinds"],json!(["fixed"]));
        method["selectionPolicy"]["allowedKinds"]=json!(["literal"]);
        assert!(methodology_form(&method,false,&mut b).is_err());
        assert_eq!(methodology_form(&method,true,&mut b)?["openLiteral"],true);
        method["selectionPolicy"]["allowedKinds"]=json!(["fixed","fixed"]);
        assert!(methodology_form(&method,true,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn planar_correction_replay_keeps_actual_clip_scene_and_export_controls()->Result<()>{
        let request=json!({"namespace":"owner","revision":"exact","seed":"previous",
            "selection":{"object":"previous"},"task":{"id":"prior"},"instruction":"before",
            "nativeAnimationCorrection":{"source":"earlier"},"duration":2.5,"frameCount":50,
            "outputFormat":"ugoira","playback":"once","motionSources":[{"revision":"clipped"}],
            "nativeMotionPlacements":[{"source":0,"start":1}],"nativePlanarActions":[{"id":"owner-layer"}],
            "motionOverlapMode":"joint-blend","motionOverlapFirstWeight":0.25,
            "temporalFlowWitness":"separate-original","checkpointFrameProjection":true});
        let inherited=planar_replay_request(&request)?;
        for role in ["duration","frameCount","outputFormat","playback","motionSources","nativeMotionPlacements",
            "nativePlanarActions","motionOverlapMode","motionOverlapFirstWeight","temporalFlowWitness","checkpointFrameProjection"]{
            assert_eq!(inherited[role],request[role],"{role}");
        }
        for role in ["namespace","revision","seed","selection","task","instruction","nativeAnimationCorrection"]{
            assert!(inherited.get(role).is_none());
        }
        Ok(())
    }

    #[test]
    fn spatial_restart_preserves_both_physical_motion_revision_bindings()->Result<()>{
        let receiver=tempfile::tempdir()?;let fit=tempfile::tempdir()?;let revised=tempfile::tempdir()?;
        let scene=receiver.path().join("scene.asterion");
        let fit_path=fit.path().join("motion-original.asterion");
        let revised_path=revised.path().join("motion-corrected.asterion");
        let receiver_ns=NamespaceId::mint()?;let motion_ns=NamespaceId::mint()?;
        let key=ed25519_dalek::SigningKey::from_bytes(&[37;32]);
        let public=key.verifying_key().to_bytes();
        let mut trust=TrustedKeys::default();
        for ns in [receiver_ns,motion_ns]{trust.keys.insert(ns,BTreeSet::from([public]));}
        let cancelled=AtomicBool::new(false);
        let write=|path:&Path,ns,profile,name:&str|->Result<String>{
            let mut writer=Writer::create(path,ReadLimits::default())?;
            let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(ns,"recovery-fixture",&key)?.bytes()?)?;
            let mut manifest=RevisionManifest::new(ns,genesis,Some(profile))?;
            manifest.discovery=cbor::Value::text(name);
            let revision=manifest.digest()?.to_string();
            writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(ns,0),&key)?,
                |m|trust.authorize(m),&cancelled)?;
            Ok(revision)
        };
        write(&scene,receiver_ns,Profile::Executable(4),"receiver")?;
        let fit_pin=write(&fit_path,motion_ns,Profile::Knowledge(6),"original")?;
        let revised_pin=write(&revised_path,motion_ns,Profile::Knowledge(6),"corrected")?;
        assert_ne!(fit_pin,revised_pin);
        let trusted=BTreeMap::from([(receiver_ns.to_string(),vec![hex(&public)]),(motion_ns.to_string(),vec![hex(&public)])]);
        let limits=Limits{work:1_000_000_000,read_bytes:64<<20,memory_bytes:128<<20,..Limits::default()};
        let mut budget=Budget::new(limits.clone(),&cancelled);
        let options=json!({"trustedKeys":trusted,"budget":limits,"dependencies":[
            {"path":fit_path,"revision":fit_pin},{"path":revised_path,"revision":revised_pin}],
            "taskRuntime":{"journal":receiver.path().join("journal"),"worker":"spatial-restart-fixture",
                "resources":{"work":1_000_000,"memory_bytes":16<<20,"read_bytes":1<<20,"output_bytes":1<<20,
                    "wall_nanos":1_000_000_000,"cpu_nanos":1_000_000_000}}});
        let mut session=NativeSession::open_metered(&scene,&options,&mut budget)?;
        session.incoming.extend([fit,revised]);
        let admitted=session.action_task_host(&budget)?;
        let (descriptors,captures)=session.task_source_inputs(&mut budget)?;
        let admitted=admitted["files"].as_array().ok_or("actual task source roster")?;
        let descriptors=descriptors.as_array().ok_or("actual durable capture roster")?;
        assert_eq!(captures.len(),2);
        for (revision,path) in [(&fit_pin,&fit_path),(&revised_pin,&revised_path)]{
            let entry=admitted.iter().find(|row|row["namespace"]==motion_ns.to_string()&&row["revision"].as_str()==Some(revision.as_str()))
                .ok_or("actual exact motion revision transport")?;
            assert_eq!(entry["path"],json!(path));
            let descriptor=descriptors.iter().find(|row|row["revision"].as_str()==Some(revision.as_str())).ok_or("actual pinned capture")?;
            let source=captures.iter().find(|row|descriptor["name"].as_str()==Some(row.name.as_str())).ok_or("actual captured file")?;
            assert_eq!(&source.path,path);
            assert_eq!(source.bytes,std::fs::metadata(path)?.len());
        }
        Ok(())
    }
}
