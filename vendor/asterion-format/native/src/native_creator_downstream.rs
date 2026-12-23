//! Independently frozen, restartable use of actual discovered output by an
//! actual consuming Executable. Candidate computation never receives the
//! review case, a consumer capability, or authority to accept itself.
use super::*;
#[path="native_creator_utility.rs"]mod utility;

pub(super) const PROTOCOL:&str="asterion.creator-downstream-qualification/1";
const OBLIGATION:&str="downstream_mechanism_utility";

fn pointer(value:&Value)->Result<&str>{
    let path=value.as_str().ok_or("E_TYPE: exact downstream output pointer")?;
    if (!path.is_empty()&&!path.starts_with('/'))||path.len()>4096||path.chars().any(char::is_control){
        return Err("E_TYPE: bounded downstream JSON pointer".into());
    }
    Ok(path)
}
fn selected<'a>(value:&'a Value,path:&Value)->Result<&'a Value>{
    value.pointer(pointer(path)?).ok_or_else(||"E_EVIDENCE: actual invocation did not produce the frozen downstream value".into())
}
fn grant<'a>(configuration:&'a Value,scope:&Value,kind:&str)->Result<&'a Value>{
    let key=operative::field(scope,kind)?;
    let registry=if kind=="consumer"{"downstreamConsumers"}else{"downstreamMechanisms"};
    configuration[registry].get(key).filter(|v|v.is_object())
        .ok_or_else(||"E_PERMISSION: downstream source must select an exact opening-host grant".into())
}
fn source_pin(grant:&Value)->Result<Value>{
    let namespace=operative::field(grant,"namespace")?;NamespaceId::from_str(namespace)?;
    let revision=operative::field(grant,"revision")?;Digest::from_str(revision)?;
    if grant["executionAuthorized"]!=true||operative::field(grant,"file")?.is_empty()||operative::field(grant,"operation")?.is_empty(){
        return Err("E_PERMISSION: exact downstream file and owned operation".into());
    }
    let mut dependencies=Vec::new();let mut unique=BTreeSet::new();
    if let Some(rows)=grant.get("dependencies"){
        for row in rows.as_array().ok_or("E_TYPE: exact downstream dependency pins")?{
            let ns=operative::field(row,"namespace")?;NamespaceId::from_str(ns)?;
            let rev=operative::field(row,"revision")?;Digest::from_str(rev)?;
            if operative::field(row,"path")?.is_empty()||!unique.insert(ns)||ns==namespace{
                return Err("E_SCOPE: downstream source registry must have one explicit revision per independent namespace".into());
            }
            dependencies.push(json!({"namespace":ns,"revision":rev}));
        }
    }
    Ok(json!({"namespace":namespace,"revision":revision,"operation":grant["operation"],"dependencies":dependencies}))
}
fn frozen_scope(task:&Value,configuration:&Value)->Result<Value>{
    let s=&task["downstream"];
    let predecessor=if s["predecessor"].is_null(){Value::Null}else{source_pin(grant(configuration,s,"predecessor")?)?};
    Ok(json!({"task":task["id"],"derivative":task["derivative"],"operation":task["operation"],"seed":task["seed"],
        "consumer":source_pin(grant(configuration,s,"consumer")?)?,"predecessor":predecessor,
        "inputRole":s["inputRole"],"outputRole":s["outputRole"],"outputPointer":s["outputPointer"],
        "candidateOutputPointer":s["candidateOutputPointer"],"predecessorOutputPointer":s["predecessorOutputPointer"]}))
}
pub(super) fn validate_task(task:&Value,configuration:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(s)=task.get("downstream")else{return Ok(());};
    b.charge(crate::native_program::value_bytes(s,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
    if s["schema"]!="asterion.downstream-mechanism-scope/1"||s.as_object().is_none_or(|fields|fields.keys().any(|key|
        !matches!(key.as_str(),"schema"|"consumer"|"predecessor"|"inputRole"|"outputRole"|"outputPointer"|"candidateOutputPointer"|"predecessorOutputPointer"|"case"|"outcomeMeasure")))||
        s.get("predecessor").is_none()||task["seed"].is_null()||
        (!task["inputBindings"].is_null()&&task["inputBindings"].as_object().is_none_or(|rows|!rows.is_empty())){
        return Err("E_EVALUATION: downstream tasks require a frozen operator scope and candidate-independent probe inputs".into());
    }
    for role in ["inputRole","outputRole"]{if operative::field(s,role)?.is_empty(){return Err("E_TYPE: exact downstream contract role".into());}}
    if s["inputRole"]=="revision"{return Err("E_SCOPE: a mechanism cannot replace the consumer revision port".into());}
    pointer(&s["candidateOutputPointer"])?;pointer(&s["outputPointer"])?;
    if s["predecessor"].is_null(){
        if configuration["downstreamFirstMechanismGrant"]!=true||!s["predecessorOutputPointer"].is_null(){
            return Err("E_PERMISSION: absence of a predecessor needs the separately granted first-mechanism scope".into());
        }
    }else{pointer(&s["predecessorOutputPointer"])?;}
    if let Some(policy)=s.get("outcomeMeasure"){utility::validate(policy)?;}
    let reference=&s["case"];
    if reference.as_object().is_none_or(|fields|fields.len()!=2||!fields.contains_key("object")||!fields.contains_key("digest")){
        return Err("E_EVIDENCE: frozen downstream case needs one exact independent record".into());
    }
    let id=SemanticId::from_str(operative::field(reference,"object")?)?;Digest::from_str(operative::field(reference,"digest")?)?;
    if id.namespace.to_string()!=configuration["evaluator"]["namespace"]||reference["object"]==configuration["evaluator"]["planObject"]{
        return Err("E_EVIDENCE: downstream case is owned by the independent reviewer and distinct from its plan".into());
    }
    for kind in ["consumer","predecessor"]{
        if kind=="predecessor"&&s[kind].is_null(){continue;}
        let extent=crate::native_program::value_bytes(grant(configuration,s,kind)?,b.limits.memory_bytes,0)?;
        if extent>b.limits.memory_bytes/32{return Err("E_RESOURCE_EXHAUSTED: exact downstream granted source universe".into());}
        b.charge(extent.div_ceil(16)+1,0)?;
    }
    frozen_scope(task,configuration)?;Ok(())
}
pub(super) fn validate_plan(plan:&Value,request:&Value)->Result<()>{
    let count=plan["tasks"].as_array().into_iter().flatten().filter(|task|task.get("downstream").is_some()).count();
    let knowledge=matches!(Profile::parse(operative::field(request,"derivative")?)?,Profile::Knowledge(_));
    if knowledge&&count==0{return Err("E_PENDING: new operational Knowledge needs independently frozen actual consumer comparisons".into());}
    if count>0&&plan["obligations"].as_array().is_none_or(|rows|!rows.iter().any(|v|v==OBLIGATION)){
        return Err("E_PENDING: actual downstream utility remains an independent frozen review obligation".into());
    }
    Ok(())
}
pub(super) fn call_configuration(configuration:&Value,task:&Value)->Result<Value>{
    let mut configured=configuration.clone();let mut limits:Limits=serde_json::from_value(configuration["perCallBudget"].clone())?;
    limits.work=limits.work.min(task["maximumWork"].as_u64().ok_or("E_RESOURCE: downstream task work")?);
    limits.memory_bytes=limits.memory_bytes.min(task["memoryBytes"].as_u64().ok_or("E_RESOURCE: downstream task memory")?);
    limits.depth=limits.depth.min(u32::try_from(task["maximumDepth"].as_u64().ok_or("E_RESOURCE: downstream task depth")?)?);
    limits.branches=limits.branches.min(task["maximumBranches"].as_u64().ok_or("E_RESOURCE: downstream task branches")?);
    configured["perCallBudget"]=serde_json::to_value(limits)?;Ok(configured)
}

/// Bind the signed export contract, its owned pure body, and its actual
/// available source universe. A selector alone is not an operator identity.
pub(super) fn operator_scope(child:&NativeSession,operation:&str,b:&mut Budget<'_>)->Result<Value>{
    let reader=&child.source.reader;
    let export=reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual downstream owned export")?;
    if reader.authority()!=AuthorityState::Authorized||export.object.namespace.to_string()!=child.source.namespace(){
        return Err("E_AUTHORITY: downstream execution must use an actually owned signed source".into());
    }
    let mechanism=child.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: downstream owned mechanism")?;
    let reference=reader.reference(export.contract)?;b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;
    let raw=reader.get_bounded(reference.digest,b.limits.memory_bytes/8,b.cancellation())?;
    if raw.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: downstream signed contract kind".into());}
    let signed:operative::contracts::Contract=serde_json::from_value(decode_projection(&raw.bytes,b.limits.memory_bytes/4)?)?;
    let actual:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
    let fingerprint=actual.fingerprint()?;
    if signed.fingerprint()?!=fingerprint||!actual.effects.is_empty()||
        (actual.owner_revision!="self"&&actual.owner_revision!=child.source.revision()){
        return Err("E_AUTHORITY: downstream export and actual pure owned contract differ".into());
    }
    let pins=child.pinned_sources.iter().map(|((namespace,revision),reader)|{
        if reader.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: downstream dependency is not authorized".into());}
        Ok(json!({"namespace":namespace,"revision":revision,"manifestChunk":reader.manifest().chunk_digest()?.to_string()}))
    }).collect::<Result<Vec<_>>>()?;
    Ok(json!({"namespace":child.source.namespace(),"revision":child.source.revision(),"profile":reader.manifest().manifest.profile.map(|p|p.to_string()),
        "manifestChunk":reader.manifest().chunk_digest()?.to_string(),"operation":operation,"object":export.object.to_string(),
        "exportClosure":export.closure.to_string(),"contractChunk":export.contract.to_string(),"contractFingerprint":fingerprint,
        "inputs":actual.inputs,"outputs":actual.outputs,"registeredSources":pins}))
}
fn candidate_pin(state:&Value)->Value{
    json!({"namespace":state["candidate"]["namespace"],"revision":state["candidate"]["revision"],"sha256":state["candidate"]["candidateSha256"]})
}
fn value_digest(value:&Value)->Result<String>{operative::digest("native-downstream-value/1",value)}
fn inputs_digest(inputs:&Value)->Result<String>{operative::digest("native-downstream-matched-inputs/1",inputs)}
fn allocation(state:&Value)->Value{
    // Frozen before candidate production. A successor trial can allocate its
    // known target/request without knowing the future candidate revision.
    json!({"creatorNamespace":state["owner"],"requestDigest":state["requestDigest"],"targetNamespace":state["candidate"]["namespace"]})
}
fn lineage(case:&Value,state:&Value,b:&mut Budget<'_>)->Result<()>{
    let(roots,groups)=super::successor::construction_lineage(state,b)?;
    for(key,forbidden)in [("sourceRoots",&roots),("groups",&groups)]{
        let rows=case[key].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: actual independent downstream original lineage")?;
        let mut unique=BTreeSet::new();
        for row in rows{
            let value=row.as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: exact downstream source family")?;
            b.charge(u64::try_from(value.len())?.div_ceil(16)+1,0)?;
            if key=="sourceRoots"{Digest::from_str(value)?;}
            if !unique.insert(value)||forbidden.contains(value)||groups.contains(&format!("native-measurement-root:{value}"))||
                (key=="groups"&&state["plan"]["protectedGroups"].as_array().is_none_or(|rows|!rows.iter().any(|r|r==value))){
                return Err("E_EVIDENCE: downstream qualification reuses construction lineage or leaves its protected partition".into());
            }
        }
    }
    Ok(())
}

impl NativeSession{
    fn downstream_reserve_case(&self,configuration:&Value,state:&Value,task:&Value,b:&mut Budget<'_>)->Result<String>{
        // Reuse the existing signed, locked, crash-safe work journal. This is
        // an exposure reservation, not a second release policy or verdict.
        // Reserve before any consumer execution; a different job or changed
        // Creator cannot replay the same protected case against another file.
        let binding=json!({"case":task["downstream"]["case"],"allocation":allocation(state),
            "creatorRevision":state["baseline"],"candidate":candidate_pin(state)});
        let key=operative::digest("native-downstream-case-reservation/1",&json!({"case":task["downstream"]["case"]["digest"],"owner":state["owner"]}))?;
        let id=format!("downstream-case-{key}");let work=Work::open(configuration,&id,true)?;
        if let Some(prior)=work.load(self.source.namespace(),&self.trust,b)?{
            if prior["schema"]!="asterion.downstream-case-reservation/1"||prior["binding"]!=binding||prior["id"]!=id{
                return Err("E_EVALUATION: independent downstream case is already reserved to another actual candidate or construction scope".into());
            }
        }else{
            let mut reserved=json!({"schema":"asterion.downstream-case-reservation/1","id":id,"owner":self.source.namespace(),"binding":binding,"sequence":0});
            work.save(&mut reserved,self.signing.as_ref().ok_or("E_AUTHORITY: downstream exposure reservation owner")?,configuration,b)?;
        }
        operative::digest("native-downstream-case-binding/1",&binding)
    }
    fn downstream_source(&self,grant:&Value,state:&Value,configuration:&Value,b:&mut Budget<'_>,consumer:bool)->Result<(NativeSession,memory::Reservation)>{
        let expected=source_pin(grant)?;
        let candidate_namespace=operative::field(&state["candidate"],"namespace")?;
        let protected=[self.source.namespace(),configuration["evaluator"]["namespace"].as_str().unwrap_or("")];
        // A consumer receives only a native result value. It cannot silently
        // call the candidate, its producer, or its qualification authority.
        if protected.contains(&operative::field(grant,"namespace")?)||
            (grant["namespace"]==candidate_namespace&&(consumer||grant["revision"]==state["candidate"]["revision"]))||
            expected["dependencies"].as_array().unwrap().iter().any(|row|
                row["namespace"].as_str().is_some_and(|ns|protected.contains(&ns)||ns==candidate_namespace)){
            return Err("E_AUTHORITY: actual downstream source must be independent of candidate, Creator and reviewer".into());
        }
        let extra=json!({"dependencies":grant["dependencies"].as_array().cloned().unwrap_or_default()});
        let(child,reservation)=self.creator_child(Path::new(operative::field(grant,"file")?),operative::field(grant,"revision")?,configuration,b,Some(&extra))?;
        if child.source.namespace()!=grant["namespace"]||child.source.reader.authority()!=AuthorityState::Authorized||
            (consumer&&!matches!(child.source.reader.manifest().manifest.profile,Some(Profile::Executable(1..=9)))){
            return Err("E_AUTHORITY: independently signed downstream source or actual consuming Executable differs from its grant".into());
        }
        if child.pinned_sources.len()!=expected["dependencies"].as_array().unwrap().len()||expected["dependencies"].as_array().unwrap().iter().any(|pin|
            !child.pinned_sources.contains_key(&(pin["namespace"].as_str().unwrap().to_owned(),pin["revision"].as_str().unwrap().to_owned()))){
            return Err("E_STALE: downstream source registry differs from its frozen exact pins".into());
        }
        Ok((child,reservation))
    }
    fn downstream_case(&self,configuration:&Value,state:&Value,task:&Value,b:&mut Budget<'_>)->Result<Value>{
        let evaluator=&configuration["evaluator"];
        let(reviewer,_memory)=self.creator_child(Path::new(operative::field(evaluator,"file")?),operative::field(evaluator,"revision")?,configuration,b,None)?;
        if reviewer.source.namespace()!=evaluator["namespace"]||reviewer.source.namespace()==self.source.namespace()||
            reviewer.source.namespace()==state["candidate"]["namespace"]||reviewer.source.reader.authority()!=AuthorityState::Authorized{
            return Err("E_AUTHORITY: actual downstream case reviewer is not independent".into());
        }
        let reference=&task["downstream"]["case"];
        let record=reviewer.source.record("objects",operative::field(reference,"object")?,b)?.ok_or("E_EVIDENCE: actual downstream case is unavailable")?;
        let case=&record["payload"];
        let extent=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
        if extent>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0)||extent>b.limits.memory_bytes/8{
            return Err("E_RESOURCE_EXHAUSTED: exact downstream case workspace".into());
        }
        if operative::digest("native-creator-evidence-record",&record)?!=reference["digest"]||case["schema"]!="asterion.downstream-mechanism-case/1"||
            case["scope"]!=frozen_scope(task,configuration)?||case["allocation"]!=allocation(state)||
            !case["inputs"].is_object()||case.get("withoutMechanism").is_none()||
            case["rightsReceipt"].as_str().is_none_or(str::is_empty)||!case["observationReceipt"].is_object()||
            case["condition"].as_object().is_none_or(|m|m.is_empty())||
            (task["downstream"]["predecessor"].is_null()&&case["firstMechanism"]!=true){
            return Err("E_EVIDENCE: frozen independently observed downstream case and explicit absence are required".into());
        }
        let controls=case["controls"].as_array().filter(|rows|!rows.is_empty()&&rows.len()as u64<=configuration["maximumTasks"].as_u64().unwrap_or(0))
            .ok_or("E_RESOURCE: actual bounded downstream controlled alternatives")?;
        let mut ids=BTreeSet::from(["without","predecessor","candidate"]);
        for control in controls{
            let id=operative::field(control,"id")?;
            if id.is_empty()||id.len()>256||!ids.insert(id)||control.get("value").is_none(){return Err("E_EVIDENCE: distinct explicit downstream controls".into());}
        }
        utility::reference(&task["downstream"],case,b)?;
        lineage(case,state,b)?;b.charge(extent.div_ceil(8)+1,0)?;Ok(case.clone())
    }
    /// One pure source or consumer invocation per durable advance. A finished
    /// stage is retained before another stage starts, with no mutable sessions
    /// or hidden learned state carried between the matched variants.
    pub(super) fn creator_downstream_step(&self,configuration:&Value,state:&mut Value,task:&Value,index:usize,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        validate_task(task,configuration,b)?;
        let case=self.downstream_case(configuration,state,task,b)?;
        let case_bytes=crate::native_program::value_bytes(&case,b.limits.memory_bytes,0)?;
        let _case=self.reserve_external(case_bytes.checked_mul(4).ok_or("E_LIMIT: downstream case and invocation workspace")?)?;
        let candidate=candidate_pin(state);let s=&task["downstream"];
        let attempt_key=operative::field(&s["case"],"digest")?;
        if state["downstreamCaseExposure"].is_null(){state["downstreamCaseExposure"]=json!({});}
        if let Some(prior)=state["downstreamCaseExposure"].get(attempt_key){
            if prior["candidate"]!=candidate{return Err("E_EVALUATION: exposed downstream case cannot qualify a repaired candidate; a fresh independent plan is required".into());}
        }else{
            let reservation=self.downstream_reserve_case(configuration,state,task,b)?;
            state["downstreamCaseExposure"][attempt_key]=json!({"candidate":candidate,"reservation":reservation});
        }
        let observation=&state["observations"][index];
        if observation["completed"]!=true||observation["actualCandidateRevision"]!=candidate["revision"]||!observation["result"]["receipt"].is_object(){
            return Err("E_EVIDENCE: downstream use requires the actual completed candidate invocation".into());
        }
        let configured=call_configuration(configuration,task)?;
        let candidate_value=selected(&observation["result"]["result"],&s["candidateOutputPointer"]);
        let candidate_value_digest=match &candidate_value{Ok(value)=>Some(value_digest(value)?),Err(_)=>None};
        let immutable=json!({"candidate":candidate,"taskScopeDigest":operative::digest("native-downstream-task/1",&task["downstream"])? ,
            "case":s["case"],"caseScope":case["scope"],"allocation":case["allocation"],"condition":case["condition"],"groups":case["groups"],"sourceRoots":case["sourceRoots"],
            "callBudget":configured["perCallBudget"],"exposureReservation":state["downstreamCaseExposure"][attempt_key]["reservation"],
            "candidateOperator":observation["downstreamCandidateOperator"],
            "candidateInputDigest":observation["downstreamCandidateInputDigest"],"candidateValueDigest":candidate_value_digest,
            "candidateValueError":candidate_value.as_ref().err().map(|error|error.to_string())});
        let mut progress=observation["downstream"].clone();
        if progress.is_null(){progress=json!({"schema":PROTOCOL,"binding":immutable,"predecessor":null,"variants":[],"complete":false,"independentAcceptance":false,"canonicalMutation":false});}
        if progress["schema"]!=PROTOCOL||progress["binding"]!=immutable||progress["complete"]!=false{
            return Err("E_INTEGRITY: downstream continuation changed candidate, case, operator scope or resource contract".into());
        }
        if candidate_value.is_err(){
            progress["failure"]=json!("candidate omitted the frozen actual consumable value");progress["complete"]=json!(true);
            state["observations"][index]["downstream"]=progress;return Ok(());
        }
        let extent=crate::native_program::value_bytes(&progress,b.limits.memory_bytes,0)?;
        let _progress=self.reserve_external(extent.checked_mul(3).ok_or("E_LIMIT: retained downstream frontier")?)?;
        if progress["predecessor"].is_null()&&!s["predecessor"].is_null(){
            let measured=self.creator_independent_measurement(configuration,state,task,b)?;
            let mut inputs=measured.as_ref().map(|v|v["input"].clone()).unwrap_or_else(||task["inputs"].clone());
            let actual=&observation["downstreamCandidateOperator"];
            if actual["inputs"].get("revision").is_some()&&measured.is_none(){inputs["revision"]=candidate["revision"].clone();}
            if inputs_digest(&inputs)?!=observation["downstreamCandidateInputDigest"]{
                return Err("E_INTEGRITY: predecessor comparison lost the exact candidate input".into());
            }
            let prior_grant=grant(configuration,s,"predecessor")?;
            let(child,_memory)=self.downstream_source(prior_grant,state,&configured,b,false)?;
            let scope=operator_scope(&child,operative::field(prior_grant,"operation")?,b)?;
            if scope["inputs"]!=actual["inputs"]{return Err("E_INCOMPATIBLE: predecessor and candidate must accept the same matched native input roles".into());}
            if scope["inputs"].get("revision").is_some(){inputs["revision"]=scope["revision"].clone();}
            let _inputs=self.reserve_external(crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: matched predecessor input extent")?)?;
            let invoked=self.creator_call(&child,&json!({"operation":prior_grant["operation"],"revision":prior_grant["revision"],"inputs":inputs,"seed":task["seed"]}),&configured,b,cancel);
            match invoked{
                Ok(result)=>{
                    child.check_output_retention(&result["dependencies"],"local",cancel)?;
                    if !result["receipt"].is_object()||child.source.revision()!=prior_grant["revision"]{return Err("E_INTEGRITY: actual predecessor invocation or immutable source receipt is absent".into());}
                    match selected(&result["result"],&s["predecessorOutputPointer"]){
                        Ok(value)=>{progress["predecessor"]=json!({"state":"actual-pinned-invocation","operator":scope,"inputDigest":inputs_digest(&inputs)?,
                            "value":value,"valueDigest":value_digest(value)?,"receipt":result["receipt"],"dependencies":result["dependencies"]});},
                        Err(error)=>{
                            progress["predecessor"]=json!({"state":"actual-result-outside-frozen-scope","operator":scope,"actual":result,"error":error.to_string()});
                            progress["failure"]=json!("predecessor omitted the frozen consumable value");progress["complete"]=json!(true);
                        },
                    }
                },
                Err(error)if super::verify::nonfatal(error.as_ref())=>{
                    progress["predecessor"]=json!({"state":"actual-invocation-failed","operator":scope,"error":error.to_string()});
                    progress["failure"]=json!("predecessor did not produce an actual consumable value");progress["complete"]=json!(true);
                },
                Err(error)=>return Err(error),
            }
        }else{
            if progress["predecessor"].is_null(){progress["predecessor"]=json!({"state":"explicit-first-mechanism","independentCase":s["case"]});}
            let rows=progress["variants"].as_array().ok_or("E_INTEGRITY: downstream variant frontier")?;let cursor=rows.len();
            let controls=case["controls"].as_array().unwrap();
            let base=if s["predecessor"].is_null(){2}else{3};
            let(id,value)=if cursor==0{("without",&case["withoutMechanism"])}
                else if cursor==1&&!s["predecessor"].is_null(){("predecessor",&progress["predecessor"]["value"])}
                else if cursor==base-1{("candidate",selected(&observation["result"]["result"],&s["candidateOutputPointer"])?) }
                else{let control=controls.get(cursor.checked_sub(base).ok_or("E_INTEGRITY: downstream variant cursor")?).ok_or("E_INTEGRITY: downstream variant cursor")?;(operative::field(control,"id")?,&control["value"])};
            let consumer=grant(configuration,s,"consumer")?;
            let(child,_memory)=self.downstream_source(consumer,state,&configured,b,true)?;
            let scope=operator_scope(&child,operative::field(consumer,"operation")?,b)?;
            let input_role=operative::field(s,"inputRole")?;let output_role=operative::field(s,"outputRole")?;
            if scope["inputs"].get(input_role).is_none()||scope["outputs"].get(output_role).is_none()||case["inputs"].get(input_role).is_some(){
                return Err("E_INCOMPATIBLE: frozen downstream intervention and completed output must be actual consumer contract roles".into());
            }
            let mut inputs=case["inputs"].clone();
            if scope["inputs"].get("revision").is_some(){
                if inputs.get("revision").is_some_and(|v|v!=&scope["revision"]){return Err("E_STALE: downstream case changed the consumer revision port".into());}
                inputs["revision"]=scope["revision"].clone();
            }
            let outside=inputs_digest(&inputs)?;inputs[input_role]=value.clone();
            let _inputs=self.reserve_external(crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: matched consumer input extent")?)?;
            if inputs.as_object().unwrap().keys().collect::<BTreeSet<_>>()!=scope["inputs"].as_object().unwrap().keys().collect::<BTreeSet<_>>(){
                return Err("E_INCOMPATIBLE: downstream case must specify every consumer input outside its one mechanism slot".into());
            }
            if rows.first().is_some_and(|row|row["operator"]!=scope||row["outsideInputDigest"]!=outside){
                return Err("E_INTEGRITY: matched downstream variants changed the actual consumer, dependencies or nonmechanism inputs".into());
            }
            let clock=operative::tasks::StageClock::start()?;
            let invoked=self.creator_call(&child,&json!({"operation":consumer["operation"],"revision":consumer["revision"],"inputs":inputs,"seed":task["seed"]}),&configured,b,cancel);
            let mut row=json!({"variant":id,"operator":scope,"outsideInputDigest":outside,"mechanismValueDigest":value_digest(value)?,
                "inputDigest":inputs_digest(&inputs)?,"timing":clock.elapsed()?,"completed":false});
            match invoked{
                Ok(result)=>{
                    child.check_output_retention(&result["dependencies"],"local",cancel)?;
                    if !result["receipt"].is_object()||child.source.revision()!=consumer["revision"]{
                        return Err("E_INTEGRITY: actual consuming Executable invocation lost its source or receipt".into());
                    }
                    match selected(&result["result"][output_role],&s["outputPointer"]){
                        Ok(completed)if !completed.is_null()=>{
                            row["completedOutputDigest"]=json!(value_digest(completed)?);row["completed"]=json!(true);
                            if let Some(plan)=s.get("outcomeMeasure"){
                                match utility::observe(plan,&case,completed,b){
                                    Ok(measure)=>row["measuredOutcome"]=measure,
                                    Err(error)if super::verify::nonfatal(error.as_ref())=>{
                                        row["completed"]=json!(false);row["error"]=json!(error.to_string());
                                    }
                                    Err(error)=>return Err(error),
                                }
                            }
                        },
                        _=>{row["error"]=json!("actual consuming Executable omitted the frozen completed-output observable");},
                    }
                    row["actual"]=result;
                },
                Err(error)if super::verify::nonfatal(error.as_ref())=>{row["error"]=json!(error.to_string());},
                Err(error)=>return Err(error),
            }
            progress["variants"].as_array_mut().unwrap().push(row);
            progress["complete"]=json!(cursor+1==base+controls.len());
        }
        if crate::native_program::value_bytes(&progress,b.limits.memory_bytes,0)?>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0){
            return Err("E_RESOURCE_EXHAUSTED: actual downstream comparison retention".into());
        }
        state["observations"][index]["downstream"]=progress;Ok(())
    }
}

/// Rechecked before publication and readback. This is coverage/identity
/// validation; improvement is decided only by the independently invoked
/// reviewer from the actual completed outputs and its own frozen criteria.
pub(super) fn require_admission(state:&Value,witnesses:&serde_json::Map<String,Value>)->Result<()>{
    let tasks=super::verify::effective_plan(state)["tasks"].as_array().ok_or("E_EVALUATION: actual frozen task frontier")?;
    let enrolled=state["qualificationProtocol"]==PROTOCOL;
    let downstream_tasks=tasks.iter().filter(|task|task.get("downstream").is_some()).collect::<Vec<_>>();
    if !enrolled&&downstream_tasks.is_empty(){return Ok(());}
    let knowledge=matches!(Profile::parse(operative::field(&state["request"],"derivative")?)?,Profile::Knowledge(_));
    if knowledge&&downstream_tasks.is_empty(){return Err("E_INCOMPLETE: operational Knowledge has no actual consumer comparison".into());}
    for requirement in state["inductionRequirements"].as_array().into_iter().flatten(){
        if !downstream_tasks.iter().any(|task|task["operation"]==requirement["operation"]){
            return Err("E_INCOMPLETE: an induced operation lacks actual downstream consumer qualification".into());
        }
    }
    if !downstream_tasks.is_empty()&&witnesses.get(OBLIGATION).is_none_or(|w|w["verdict"]!="true"){
        return Err("E_INCOMPLETE: downstream utility has no independent affirmative witness".into());
    }
    for task in downstream_tasks{
        let observation=state["observations"].as_array().into_iter().flatten().find(|row|row["task"]==task["id"])
            .ok_or("E_INCOMPLETE: actual downstream task was not executed")?;
        let report=&observation["downstream"];let binding=&report["binding"];let s=&task["downstream"];
        if report["schema"]!=PROTOCOL||report["complete"]!=true||report["independentAcceptance"]!=false||report["canonicalMutation"]!=false||
            observation["completed"]!=true||observation["actualCandidateRevision"]!=state["candidate"]["revision"]||
            binding["candidate"]!=candidate_pin(state)||binding["case"]!=s["case"]||binding["allocation"]!=allocation(state)||
            binding["taskScopeDigest"]!=operative::digest("native-downstream-task/1",s)?||
            binding["candidateOperator"]!=observation["downstreamCandidateOperator"]||
            binding["candidateInputDigest"]!=observation["downstreamCandidateInputDigest"]||
            binding["candidateValueDigest"]!=value_digest(selected(&observation["result"]["result"],&s["candidateOutputPointer"])?)?||
            state["downstreamCaseExposure"][operative::field(&s["case"],"digest")?]["candidate"]!=candidate_pin(state)||
            binding["exposureReservation"]!=state["downstreamCaseExposure"][operative::field(&s["case"],"digest")?]["reservation"]{
            return Err("E_INTEGRITY: downstream qualification is not bound to this actual candidate and frozen scope".into());
        }
        let rows=report["variants"].as_array().filter(|rows|rows.len()>=if s["predecessor"].is_null(){3}else{4})
            .ok_or("E_INCOMPLETE: absent, predecessor, candidate and controlled actual consumer outputs are required")?;
        if s.get("outcomeMeasure").is_some()&&utility::compare(s,rows)?["meetsFloor"]!=true{
            return Err("E_EVALUATION: downstream regression or gain below independent reference floor".into())
        }
        let first=&rows[0];let mut names=BTreeSet::new();
        for row in rows{
            let name=operative::field(row,"variant")?;
            if !names.insert(name)||row["completed"]!=true||!row["actual"]["receipt"].is_object()||
                row["operator"]!=first["operator"]||row["outsideInputDigest"]!=first["outsideInputDigest"]||
                row["completedOutputDigest"]!=value_digest(selected(&row["actual"]["result"][operative::field(s,"outputRole")?],&s["outputPointer"])?)?{
                return Err("E_INTEGRITY: downstream comparison did not retain matched actual completed work".into());
            }
            if name=="candidate"&&row["mechanismValueDigest"]!=binding["candidateValueDigest"]{
                return Err("E_INTEGRITY: consumer candidate slot was not the actual candidate output".into());
            }
            if name=="predecessor"&&(report["predecessor"]["state"]!="actual-pinned-invocation"||
                row["mechanismValueDigest"]!=report["predecessor"]["valueDigest"]){
                return Err("E_INTEGRITY: predecessor control is not an actual pinned invocation".into());
            }
        }
        if !names.contains("without")||!names.contains("candidate")||(!s["predecessor"].is_null()&&!names.contains("predecessor")){
            return Err("E_INCOMPLETE: downstream comparison omitted a required actual intervention".into());
        }
    }
    Ok(())
}

pub(super) fn review_summary(state:&Value,b:&mut Budget<'_>)->Result<Value>{
    if state["qualificationProtocol"]!=PROTOCOL{return Ok(Value::Null);}
    let tasks=super::verify::effective_plan(state)["tasks"].as_array().ok_or("E_EVALUATION: downstream review tasks")?;
    let mut cases=Vec::new();let mut complete=true;
    let mut comparisons=0u64;let mut changed=0u64;let mut missing=0u64;
    let mut summary_bytes=0u64;
    let mut measured=0usize;let mut supported=0usize;let mut pending=0usize;
    for task in tasks.iter().filter(|task|task.get("downstream").is_some()){
        let observation=state["observations"].as_array().into_iter().flatten().find(|row|row["task"]==task["id"]);
        let report=observation.map(|row|&row["downstream"]).unwrap_or(&Value::Null);
        complete&=report["complete"]==true&&report["failure"].is_null()&&
            report["variants"].as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(|row|row["completed"]==true));
        b.charge(crate::native_program::value_bytes(report,b.limits.memory_bytes,0)?.div_ceil(8)+1,0)?;
        let variants=report["variants"].as_array().map(Vec::as_slice).unwrap_or_default();
        let candidate=variants.iter().find(|row|row["variant"]=="candidate"&&row["completed"]==true);
        let mut contrasts=Vec::new();
        for control in variants.iter().filter(|row|row["variant"]!="candidate"){
            b.branch()?;
            let Some(actual)=candidate.filter(|row|control["completed"]==true&&
                row["operator"]==control["operator"]&&row["outsideInputDigest"]==control["outsideInputDigest"]&&
                row["completedOutputDigest"].is_string()&&control["completedOutputDigest"].is_string())
                else{missing+=1;continue};
            let effect=actual["completedOutputDigest"]!=control["completedOutputDigest"];
            comparisons+=1;if effect{changed+=1;}
            let delta=json!({"control":control["variant"],"mechanismValueChanged":actual["mechanismValueDigest"]!=control["mechanismValueDigest"],
                "completedOutputChanged":effect,"candidateObservation":actual["completedOutputDigest"],
                "controlObservation":control["completedOutputDigest"]});
            summary_bytes=summary_bytes.checked_add(crate::native_program::value_bytes(&delta,b.limits.memory_bytes,0)?)
                .filter(|n|*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: downstream contrasts")?;
            contrasts.push(delta);
        }
        let outcome=if task["downstream"].get("outcomeMeasure").is_some(){
            measured+=1;
            if report["complete"]==true&&report["failure"].is_null()&&!variants.is_empty()&&variants.iter().all(|r|r["completed"]==true){
                let comparison=utility::compare(&task["downstream"],variants)?;
                supported+=usize::from(comparison["meetsFloor"]==true);
                Some(comparison)
            }else{pending+=1;None}
        }else{None};
        let mut summary=json!({"task":task["id"],"case":task["downstream"]["case"],"complete":report["complete"],
            "observedContrasts":contrasts,
            "comparisonDigest":operative::digest("native-downstream-comparison/1",report)?,
            "consumer":report["binding"]["caseScope"]["consumer"],"condition":report["binding"]["condition"],
            "sourceRoots":report["binding"]["sourceRoots"],"groups":report["binding"]["groups"]});
        if let Some(value)=outcome{summary["referenceComparison"]=value;}
        cases.push(summary);
    }
    let mut summary=json!({"protocol":PROTOCOL,"candidate":candidate_pin(state),"complete":complete&&!cases.is_empty(),
        "cases":cases,"matchedComparisons":comparisons,"changedOutputs":changed,"unmatchedAttempts":missing,
        "outputChangeImpliesGain":false,"independentWitness":OBLIGATION,"qualificationScope":"only the frozen actual consumer cases"});
    if measured>0{summary["referenceCases"]=json!({"required":measured,"metFloor":supported,"incomplete":pending});}
    Ok(summary)
}
