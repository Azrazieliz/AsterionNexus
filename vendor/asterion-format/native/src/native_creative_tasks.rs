//! Explicit conversational exploration uses the existing native task journal.
//! One captured objective, immutable interpretation and authorized seed
//! determine the distinct candidate obligations. Each candidate is separately
//! resumable and reopens its actual retained conventional output.
use super::*;
use operative::conversation::{Context,CreativeAuthorization};
use operative::tasks::{Entry,Journal,Pin,Policy,Resources,SeedStream,TaskSpec};

const PURPOSE:&str="asterion.conversational-creative/1";

fn identity(namespace:&str,revision:&str,caller:&str,task:&str,ordinal:u32)->Result<String>{
    Ok(format!("creative-{}",operative::digest("conversational-creative-task",&json!({
        "namespace":namespace,"revision":revision,"caller":caller,"authorizationTask":task,"ordinal":ordinal}))?))
}
fn variation_seed(context_id:&str,authorization:&CreativeAuthorization,ordinal:u32)->Result<String>{
    operative::digest("conversational-creative-seed",&json!({
        "context":context_id,"authorizationTask":authorization.task_id,"seed":authorization.seed,"ordinal":ordinal}))
}
pub(super) fn is_creative(spec:&TaskSpec)->bool{spec.context["creativeSet"]["schema"]==PURPOSE}
pub(super) fn binding(spec:&TaskSpec)->Result<Value>{
    let set=&spec.context["creativeSet"];
    let context:Context=serde_json::from_value(set["capturedContext"].clone())?;
    let authorization=context.creative_authorization.as_ref().ok_or("E_CONTEXT: explicit creative authorization")?;
    let ordinal=u32::try_from(set["ordinal"].as_u64().ok_or("E_TYPE: exact creative ordinal")?)?;
    let context_id=context.fingerprint()?;
    let caller=operative::field(&spec.context,"caller")?;
    if ordinal>=authorization.variations||authorization.objective_scope.is_empty()||
        set["contextId"]!=context_id||set["authorizationTask"]!=authorization.task_id||
        set["count"]!=authorization.variations||set["operation"]!=spec.entry.operation||
        set["objective"]!=authorization.objective_scope||
        context.revisions.get(&spec.entry.namespace)!=Some(&spec.entry.revision)||
        spec.id!=identity(&spec.entry.namespace,&spec.entry.revision,caller,&authorization.task_id,ordinal)?||
        set["seed"]!=variation_seed(&context_id,authorization,ordinal)?||
        set["requestDigest"]!=operative::digest("direct-native-input",&spec.request)?||
        set["interpretedInputsDigest"]!=operative::digest("creative-typed-inputs",&set["interpretedInputs"])?{
        return Err("E_INTEGRITY: durable creative task no longer matches its frozen objective, source, variation or request".into());
    }
    // The only interpretation fields replaced by the recorded authorization
    // are the execution identity/revision and explicit random seed. All
    // other interpreted inputs must survive into the actual task unchanged.
    let interpreted=set["interpretedInputs"].as_object().ok_or("E_INTEGRITY: captured creative inputs")?;
    for (name,value) in interpreted{
        if !matches!(name.as_str(),"seed"|"namespace"|"revision")&&spec.request.get(name)!=Some(value){
            return Err("E_INTEGRITY: actual task replaced an interpreted creative input".into());
        }
    }
    let stream=spec.streams.get("entry").ok_or("E_CONTEXT: exact creative seed stream")?;
    if stream.seed!=set["seed"].as_str().ok_or("E_TYPE: captured creative seed")?||stream.counter!=0{
        return Err("E_INTEGRITY: immutable creative seed stream changed".into());
    }
    if spec.continuation_protocol.is_none(){
        if spec.context["schema"]!="asterion.direct-invocation-context/1"||spec.context["operation"]!=spec.entry.operation||
            spec.context["inputsDigest"]!=set["requestDigest"]||
            super::direct_experience::decode_seed(spec.context.get("operationSeed"))?!=decode_hex::<32>(operative::field(set,"seed")?)?{
            return Err("E_INTEGRITY: exact direct creative invocation binding".into());
        }
    }else if spec.continuation_protocol.as_deref()!=Some("asterion.continuation/1")||spec.context["schema"]!="asterion.action-task-context/1"{
        return Err("E_INTEGRITY: exact continuation creative invocation binding".into());
    }
    Ok(json!({"schema":PURPOSE,"contextId":context_id,"authorizationTask":authorization.task_id,"objective":authorization.objective_scope,
        "ordinal":ordinal,"count":authorization.variations,"seed":set["seed"],"operation":spec.entry.operation,
        "requestDigest":set["requestDigest"],"task":spec.id,"source":{"namespace":spec.entry.namespace,"revision":spec.entry.revision}}))
}

impl NativeSession{
    pub(super) fn submit_creative_set(&mut self,context:&Context,operation:&str,inputs:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let auth=context.creative_authorization.as_ref().ok_or("E_CONTEXT: creative exploration not authorized")?;
        if auth.objective_scope.is_empty(){return Err("E_CONTEXT: complete authorized creative objective".into());}
        if self.output_only||!self.compute{return Err("E_PERMISSION: current host has not granted creative execution".into());}
        let host=self.action_task_host(b)?;
        if host["taskGrant"]!=true||host["executionAuthorized"]!=true{
            return Err("E_PERMISSION: creative work requires the opening host's durable task grant".into());
        }
        let source=self.source.reader.clone();
        let export=source.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: actual creative export")?.clone();
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual creative mechanism")?;
        let payload=&mechanism["payload"];
        let continuation=match payload.get("continuationProtocol").filter(|v|!v.is_null()){
            None=>None,
            Some(v)if v=="asterion.continuation/1"=>Some("asterion.continuation/1".to_owned()),
            _=>return Err("E_CAPABILITY: actual creative mechanism continuation protocol".into())
        };
        let request_contract=if continuation.is_some(){payload.get("requestContract").ok_or("E_INCOMPLETE: creative continuation request contract")?}
            else{&payload["contract"]};
        let contract:operative::contracts::Contract=serde_json::from_value(request_contract.clone())?;
        if !contract.effects.is_empty(){return Err("E_PERMISSION: creative candidate construction cannot claim canonical mutation effects".into());}
        let supplied=inputs.as_object().ok_or("E_TYPE: captured creative inputs must be named")?;
        if supplied.keys().any(|key|!contract.inputs.contains_key(key)){
            return Err("E_TYPE: captured creative input is not part of the actual native contract".into());
        }
        let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let resources:Resources=serde_json::from_value(host["resources"].clone())?;
        let mut requested=resources.limits();requested.depth=requested.depth.min(self.host_limits.depth);requested.branches=requested.branches.min(self.host_limits.branches);
        self.limits_for(&json!({"budget":requested}))?;
        if !resources.within(&policy.capacity){return Err("E_PERMISSION: creative task resources exceed host scheduler capacity".into());}
        let context_id=context.fingerprint()?;
        let context_value=serde_json::to_value(context)?;
        let context_bytes=crate::native_program::value_bytes(&context_value,b.limits.memory_bytes,0)?;
        let input_bytes=crate::native_program::value_bytes(inputs,b.limits.memory_bytes,0)?;
        let held=context_bytes.checked_add(input_bytes).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536))
            .filter(|n|*n<=b.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: frozen creative context and request")?;
        let _held=self.reserve_external(held)?;
        let mut selected=self.pinned_sources.clone();selected.insert((self.source.namespace().into(),self.source.revision().into()),source.clone());
        let pins=selected.iter().map(|((namespace,revision),reader)|Ok(Pin{namespace:namespace.clone(),revision:revision.clone(),
            manifest:reader.manifest().chunk_digest()?.to_string(),roots:if reader.manifest().manifest.exports.is_empty(){
                reader.manifest().manifest.required_roots(false).iter().map(ToString::to_string).collect()
            }else{reader.manifest().manifest.exports.values().map(|value|value.closure.to_string()).collect()}})).collect::<Result<Vec<_>>>()?;
        let entry=Entry{namespace:self.source.namespace().into(),revision:self.source.revision().into(),operation:operation.into(),
            mechanism:export.object.to_string(),body:operative::field(&payload["body"],"chunk")?.into(),
            contract:export.contract.to_string(),closure:export.closure.to_string()};
        let mut journal=Journal::open(operative::field(&host,"journal")?,policy,true,b)?;
        let mut tasks=Vec::new();
        // The authorized count itself is retained, not clamped to a toy
        // population. Normal scheduler/work/response ceilings can interrupt
        // submission; a retry uses the same identities and exact prior specs.
        for ordinal in 0..auth.variations{
            b.branch()?;b.check()?;
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: retained creative submission".into());}
            let seed=variation_seed(&context_id,auth,ordinal)?;
            let id=identity(self.source.namespace(),self.source.revision(),&self.caller,&auth.task_id,ordinal)?;
            let mut request=serde_json::Map::new();
            for name in contract.inputs.keys(){
                let value=match name.as_str(){
                    "seed"=>json!(seed),
                    "namespace"=>json!(self.source.namespace()),
                    "revision"=>json!(self.source.revision()),
                    _=>supplied.get(name).or_else(||payload["requestDefaults"].get(name)).cloned().unwrap_or(Value::Null)
                };request.insert(name.clone(),value);
            }
            // The resolver cannot silently use a selected seed or identity as
            // an alternative authorization. These are bound from the actual
            // captured scope and per-candidate seed, not from its prediction.
            let request=Value::Object(request);
            operative::contracts::require_all(&contract.preconditions,&request,b)?;
            let request_digest=operative::digest("direct-native-input",&request)?;
            let creative=json!({"schema":PURPOSE,"contextId":context_id,"authorizationTask":auth.task_id,
                "capturedContext":context_value,"operation":operation,"objective":auth.objective_scope,"ordinal":ordinal,"count":auth.variations,
                "seed":seed,"requestDigest":request_digest,"interpretedInputs":inputs,"interpretedInputsDigest":operative::digest("creative-typed-inputs",inputs)?});
            if let Some(old)=journal.lookup_specification(&id,b)?{
                if old.context["creativeSet"]!=creative||old.entry!=entry||old.request!=request{
                    return Err("E_CONFLICT: authorized creative task identity was reused with a different context, operation or candidate obligation".into());
                }
                binding(&old)?;
                let progress=super::action_tasks::progress(&journal,&id,b)?;
                tasks.push(progress);continue;
            }
            let mut task_context=json!({"schema":if continuation.is_some(){"asterion.action-task-context/1"}else{"asterion.direct-invocation-context/1"},
                "caller":self.caller,"receiver":{"namespace":self.source.namespace(),"revision":self.source.revision()},
                "selection":context.selection,"object":context.selection.as_ref().map(|value|&value.object),"action":operation,
                "operation":operation,"operationSeed":seed,"inputsDigest":request_digest,"creativeSet":creative,
                "variationAllowed":false,"task":{"instruction":context.utterance,"objective":auth.objective_scope}});
            self.bind_experience_assignment(&mut task_context,&host,b)?;
            task_context["transientInputs"]=self.capture_task_inputs(&request,b)?;
            let(descriptors,input_files)=self.task_source_inputs(b)?;task_context["inputFiles"]=descriptors;
            task_context["clips"]=json!(self.clips.lock().map_err(|_|"E_INTERNAL: captured creative clip registry")?.iter()
                .filter(|((receiver,pin,_,_),_)|receiver==self.source.namespace()&&pin==self.source.revision())
                .map(|((_,_,namespace,revision),policy)|Ok(json!({"namespace":namespace,"revision":revision,
                    "manifestChunk":self.source_at(namespace,revision)?.manifest().chunk_digest()?.to_string(),"policy":policy})))
                .collect::<Result<Vec<_>>>()?);
            let spec=TaskSpec{protocol:"asterion.task/1".into(),id:id.clone(),entry:entry.clone(),request,context:task_context,pins:pins.clone(),
                streams:BTreeMap::from([("entry".into(),SeedStream{seed:seed.clone(),counter:0})]),numeric_policy:json!(contract.numeric_policy),
                dependencies:Vec::new(),priority:0,resources:resources.clone(),continuation_protocol:continuation.clone(),rebase:None};
            binding(&spec)?;
            journal.submit_with_inputs(spec,&input_files,&crate::native_tasks::NativeAdmission::new(&host)?,b)?;
            let progress=super::action_tasks::progress(&journal,&id,b)?;
            tasks.push(progress);
        }
        let response=json!({"protocol":PURPOSE,"contextId":context_id,"authorizationTask":auth.task_id,"objective":auth.objective_scope,
            "count":auth.variations,"tasks":tasks,"canonicalPublication":false,
            "distinctCandidateObligations":true,"distinctProducedArtifacts":null,"independentAcceptance":"pending"});
        b.output(&response)?;Ok(response)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn authorized_variations_have_exact_replay_seed_and_distinct_task_identity()->Result<()>{
        let a=CreativeAuthorization{task_id:"set-one".into(),seed:[19;32],variations:4,objective_scope:"four distinct studies".into()};
        let context="a".repeat(64);let first=variation_seed(&context,&a,0)?;
        assert_eq!(first,variation_seed(&context,&a,0)?);
        assert_ne!(first,variation_seed(&context,&a,1)?);
        let ids=(0..4).map(|i|identity("owner","revision","caller",&a.task_id,i)).collect::<Result<BTreeSet<_>>>()?;
        assert_eq!(ids.len(),4);
        assert_ne!(identity("owner","revision","caller","set-two",0)?,identity("owner","revision","caller",&a.task_id,0)?);
        assert_ne!(first,variation_seed(&"b".repeat(64),&a,0)?);Ok(())
    }
}
