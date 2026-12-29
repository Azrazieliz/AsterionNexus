//! Caller-admitted lifetime and work accounting around the actual owned Wasm
//! mechanism. Contracts, payload decoding and lineage belong to this same
//! invocation; none receives a fresh execution allowance after the VM returns.
use super::*;

fn add(left:u64,right:u64)->Result<u64>{left.checked_add(right).ok_or_else(||"E_LIMIT: native invocation live extent".into())}
fn subtract(maximum:u64,held:u64)->Result<u64>{maximum.checked_sub(held).filter(|bytes|*bytes>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: complete native invocation working memory".into())}

fn invocation_work(result:&Value)->Result<u64>{
    let receipt=&result["receipt"];
    receipt["fuel"].as_u64().ok_or("E_EVIDENCE: actual execution fuel")?
        .checked_add(receipt["hostWork"].as_u64().ok_or("E_EVIDENCE: actual host work")?)
        .ok_or_else(||"E_LIMIT: actual invocation work".into())
}

impl NativeRouter{
    fn context_copy_extent(&self,namespace:&str,revision:&str,id:&str)->Result<u64>{
        let mut bytes=16384u64;
        for key in self.sources.keys(){bytes=add(bytes,256+key.0.len()as u64+key.1.len()as u64)?;}
        for key in self.transients.keys(){bytes=add(bytes,256+key.0.len()as u64+key.1.len()as u64)?;}
        for step in &self.path{bytes=add(bytes,64+step.len()as u64)?;}
        for text in [namespace,revision,id,&self.caller]{bytes=add(bytes,128+text.len()as u64)?;}
        Ok(bytes)
    }
    /// Reconcile the nested router scope before returning either its value or
    /// its error. The router's retained read meter records actual source
    /// admissions even when a nested portable call cannot produce a receipt.
    pub(super) fn invoke_metered_work(&mut self,namespace:&str,revision:&str,operation:&str,inputs:&Value,seed:Option<&Value>,
        cancel:Arc<AtomicBool>,maximum_work:u64,maximum_memory:u64,parent:&mut Budget<'_>)->Result<Value>{
        let read_start=self.reads.used();
        let outcome=self.invoke(namespace,revision,operation,inputs,seed,cancel,maximum_work,maximum_memory);
        let work=match &outcome{
            Ok(result)=>match invocation_work(result){
                Ok(work)=>work,
                Err(error)=>{self.settle_observed_call(parent,read_start,maximum_work)?;return Err(error);}
            },
            Err(error)=>operative::sandbox::failed_work(error.as_ref()).map_or(maximum_work,|(work,_)|work),
        };
        self.settle_observed_call(parent,read_start,work)?;
        outcome
    }
    pub(super) fn settle_observed_call(&self,parent:&mut Budget<'_>,read_start:u64,work:u64)->Result<()>{
        let read=self.reads.used().checked_sub(read_start).ok_or("E_INVARIANT: native router read observation")?;
        let shared=parent.read_meter().as_ref().is_some_and(|meter|Arc::ptr_eq(meter,&self.reads));
        parent.record_observed(work,read,shared)
    }
    pub(super) fn invoke(&mut self,namespace:&str,revision:&str,operation:&str,inputs:&Value,seed:Option<&Value>,cancel:Arc<AtomicBool>,maximum_work:u64,maximum_memory:u64)->Result<Value>{
        let mut limits=self.resources.clone();limits.work=limits.work.min(maximum_work);
        limits.memory_bytes=limits.memory_bytes.min(maximum_memory);
        let read_start=self.reads.used();let mut budget=Budget::with_reads(limits,&cancel,self.reads.clone());
        let outcome=self.invoke_owned(namespace,revision,operation,inputs,seed,cancel.clone(),&mut budget,read_start);
        outcome.map_err(|error|operative::sandbox::with_failed_work(error,budget.work,self.reads.used().saturating_sub(read_start)))
    }
    fn invoke_owned(&mut self,namespace:&str,revision:&str,operation:&str,inputs:&Value,seed:Option<&Value>,
        cancel:Arc<AtomicBool>,budget:&mut Budget<'_>,read_start:u64)->Result<Value>{
        let maximum_memory=budget.limits.memory_bytes;let maximum_work=budget.limits.work;
        budget.charge(1,0)?;
        if operation.is_empty()||operation.len()>4096{return Err("E_TYPE: actual native operation selector extent".into());}
        let source=self.source(namespace,revision)?.clone();let snapshot=PackageSnapshot::new(source.clone());
        let export=source.manifest().manifest.exports.get(operation);
        let id=export.map(|value|value.object.to_string()).unwrap_or_else(||operation.to_owned());
        let call_id=format!("{namespace}@{}:{id}",source.revision());
        if self.path.contains(&call_id)||self.path.len()>=64{return Err("E_INCOMPATIBLE: native invocation cycle or depth".into());}
        let inputs_memory=crate::native_program::value_bytes(inputs,maximum_memory,0)?;
        let context_memory=self.context_copy_extent(namespace,revision,&id)?;
        let lineage_allowance=maximum_memory/8;
        if self.consumption.lock().map_err(|_|"E_INTERNAL: native consumption receipt")?.bytes>lineage_allowance{
            return Err("E_RESOURCE_EXHAUSTED: existing nested lineage and invocation working set".into());
        }
        let base_memory=add(add(inputs_memory,context_memory)?,add(lineage_allowance,32768)?)?;
        let initial=subtract(maximum_memory,base_memory)?;
        budget.limits.memory_bytes=initial;
        budget.limits.output_bytes=budget.limits.output_bytes.min(initial/4);
        budget.charge(inputs_memory.div_ceil(32)+1,0)?;
        let record=snapshot.record("mechanisms",&id,budget)?.ok_or("E_UNAVAILABLE: owned mechanism")?;
        let record_memory=crate::native_program::value_bytes(&record,initial,0)?;
        let mechanism=record.get("payload").or_else(||record.get("value")).ok_or("E_TYPE: mechanism body")?;
        if mechanism["abi"]!=operative::sandbox::ABI{return Err("E_UNSUPPORTED: portable mechanism ABI".into());}
        if mechanism["acquisitionState"].as_str().is_some_and(|state|matches!(state,"initialized"|"untrained"|"unacquired")){
            return Err("E_UNAVAILABLE: trained owned parameters not acquired".into());
        }
        let contract_memory=crate::native_program::value_bytes(&mechanism["contract"],initial,0)?.checked_mul(4)
            .and_then(|bytes|bytes.checked_add(8192)).ok_or("E_LIMIT: native contract decode ownership")?;
        let metadata=add(record_memory,contract_memory)?;let working=subtract(initial,metadata)?;
        budget.limits.memory_bytes=working;budget.charge(metadata.div_ceil(32)+1,0)?;
        let mut contract:operative::contracts::Contract=serde_json::from_value(mechanism["contract"].clone())?;
        if let Some(export)=export{
            let reference=source.reference(export.contract)?;budget.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;
            let actual=source.get_bounded(reference.digest,working/2,&cancel)?;
            let decode_memory=subtract(working,actual.bytes.capacity()as u64)?;
            if actual.kind!=ChunkKind::NATIVE||!contract.matches_signed_representation(&mechanism["contract"],&decode_projection(&actual.bytes,decode_memory)?)?{
                return Err("E_INTEGRITY: signed export contract differs from its owned mechanism".into());
            }
        }
        if contract.owner_revision=="self"{contract.owner_revision=source.revision().to_string();}
        operative::contracts::require_all(&contract.preconditions,inputs,budget)?;
        let acquisition=self.acquisition_scope.as_ref().is_some_and(|(owner,pin,mechanism)|owner==namespace&&pin==revision&&mechanism==&id);
        let acquisition_effects=BTreeSet::from(["candidate:parameters".to_owned()]);
        if acquisition&&(mechanism["acquisitionGrantRequired"]!=true||contract.effects!=acquisition_effects){
            return Err("E_PERMISSION: acquisition scope requires the exact owned parameter-candidate effect".into());
        }
        if !contract.effects.is_empty()&&!acquisition{return Err("E_PERMISSION: ordinary invocation is inference-only".into());}
        let reference=source.reference(Digest::from_str(operative::field(&mechanism["body"],"chunk")?)?)?;
        budget.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;
        let body=source.get_bounded(reference.digest,working/2,&cancel)?;
        if body.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: portable body native chunk".into());}
        let module_working=subtract(working,body.bytes.capacity()as u64)?;
        budget.limits.memory_bytes=module_working;
        if let Some(export)=export{
            let roots=BTreeSet::from([export.closure]);let maximum_read=budget.limits.read_bytes.saturating_sub(budget.read_bytes);
            crate::native_storage::plan(&source,&roots,neutral::closure::Limits{bytes:maximum_read,memory_bytes:module_working,..Default::default()},budget)?;
        }
        // The JSON input remains borrowed. Admit the native conversion tree,
        // CBOR encoder scratch and resulting byte buffer before conversion.
        if inputs_memory.checked_mul(4).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>module_working){
            return Err("E_RESOURCE_EXHAUSTED: actual native input encoding workspace".into());
        }
        budget.charge(inputs_memory.div_ceil(16)+1,0)?;
        let input=cbor::encode(&native_call_value(inputs)?,literal_call_codec(module_working)?)?;
        let imports=mechanism["imports"].as_array().ok_or("E_TYPE: mechanism import list")?;
        if imports.len()>operative::sandbox::IMPORTS.len(){return Err("E_PERMISSION: portable mechanism import set".into());}
        let imports=imports.iter().map(|value|{
            let name=value.as_str().ok_or("E_TYPE: import name")?;
            if !operative::sandbox::IMPORTS.contains(&name){return Err("E_PERMISSION: undeclared ABI import".into());}
            Ok(name.to_owned())
        }).collect::<Result<BTreeSet<String>>>()?;
        let seed=direct_experience::decode_seed(seed)?;
        // Body hash and portable module admission perform bounded host
        // work before Wasmi can expose a VM fuel counter.
        budget.charge((body.bytes.len()as u64).checked_mul(8).and_then(|work|work.checked_add(4096))
            .ok_or("E_LIMIT: portable validation and module admission work")?,0)?;
        let remaining_work=maximum_work.checked_sub(budget.work).filter(|work|*work>=2).ok_or("E_RESOURCE_EXHAUSTED: invocation execution grant after actual admission")?;
        let total_memory=usize::try_from(module_working)?;
        let runtime_reservation=body.bytes.len().checked_mul(8).and_then(|bytes|bytes.checked_add(128<<10)).ok_or("E_RESOURCE_EXHAUSTED: portable runtime reservation")?;
        if runtime_reservation>total_memory/4{return Err("E_RESOURCE_EXHAUSTED: portable program exceeds runtime memory reservation".into());}
        let policy=operative::sandbox::Policy{module_bytes:(64<<20).min(total_memory/8),wasm_memory:(128<<20).min(total_memory/4),handle_bytes:total_memory/2,handles:65536,
            output_bytes:usize::try_from(self.resources.output_bytes)?.min(total_memory/4),fuel:mechanism["fuel"].as_u64().unwrap_or(remaining_work/2).min(remaining_work/2),
            host_work:remaining_work/2,request_work:remaining_work/2,allowed_imports:imports,seed,total_memory,runtime_reservation};
        let mut path=self.path.clone();path.push(call_id);
        let calls=NativeRouter{video_spool:self.video_spool.clone(),media_scratch:self.media_scratch.clone(),media_scratch_limit:self.media_scratch_limit,sources:self.sources.clone(),root:namespace.into(),root_revision:revision.into(),path,now:self.now,caller:self.caller.clone(),
            trust:self.trust.clone(),leases:self.leases.clone(),acceleration_qualifications:self.acceleration_qualifications.clone(),inference_scratch:self.inference_scratch.clone(),projection_cache:self.projection_cache.clone(),clips:self.clips.clone(),mechanism:Some(id.clone()),cancel:cancel.clone(),continuations:self.continuations.clone(),live_clock:self.live_clock,
            consumption:self.consumption.clone(),transients:self.transients.clone(),resources:self.resources.clone(),reads:self.reads.clone(),
            active_projection_source:self.active_projection_source.clone(),
            projection_cache_enabled:self.projection_cache_enabled,projection_execution:self.projection_execution.clone(),
            task_read:self.task_read.as_ref().filter(|binding|binding.owned_by(namespace,revision)).cloned(),mechanism_continuations:self.mechanism_continuations.clone(),staged_reads:self.staged_reads.clone(),acquisition_scope:self.acquisition_scope.clone(),acquisition_storage:self.acquisition_storage.clone(),acquisition_context:self.acquisition_context.clone(),
            embedded_library:if namespace==self.root&&revision==self.root_revision{self.embedded_library.clone()}else{None}};
        use sha2::Digest as _;
        let hash=format!("{:x}",sha2::Sha256::digest(&body.bytes));
        let outcome=operative::sandbox::invoke(&body.bytes,&hash,mechanism["entry"].as_str().unwrap_or("invoke"),vec![input],policy,Box::new(calls),cancel.clone());
        let mut result=match outcome{
            Ok(result)=>result,
            Err(error)=>{
                // Admission failures before the VM starts have no VM fuel to
                // settle. Runtime traps retain the exact paid execution.
                if let Some((work,_))=operative::sandbox::failed_work(error.as_ref()){
                    budget.record_observed(work,0,false)?;
                }
                return Err(error);
            }
        };
        drop(body);drop(record);
        let fuel=result.receipt["fuel"].as_u64().ok_or("E_INTERNAL: actual portable fuel receipt")?;
        let vm_host=result.receipt["hostWork"].as_u64().ok_or("E_INTERNAL: actual portable host work receipt")?;
        budget.record_observed(fuel.checked_add(vm_host).ok_or("E_LIMIT: actual VM work")?,0,false)?;
        let post_maximum=subtract(maximum_memory,add(add(inputs_memory,contract_memory)?,add(lineage_allowance,32768)?)?)?;
        budget.limits.memory_bytes=post_maximum;
        let receipt_memory=crate::native_program::value_bytes(&result.receipt,post_maximum,0)?;
        let wire_slack=result.bytes.capacity().saturating_sub(result.bytes.len())as u64;
        let decoding=subtract(post_maximum,add(receipt_memory,wire_slack)?)?;
        budget.charge((result.bytes.len()as u64).checked_mul(8).ok_or("E_LIMIT: actual native return decode work")?,0)?;
        let raw=std::mem::take(&mut result.bytes);let value=decode_literal_call_projection(&raw,decoding)?;drop(raw);
        let value_memory=crate::native_program::value_bytes(&value,post_maximum,0)?;
        let scratch=subtract(post_maximum,add(value_memory,receipt_memory)?)?;
        budget.limits.memory_bytes=scratch;
        operative::contracts::require_all(&contract.postconditions,&value,budget)?;
        let mut log=self.consumption.lock().map_err(|_|"E_INTERNAL: native consumption receipt")?;
        let producing=value["artifacts"].is_array()||value["objects"].is_array();
        let (normalized,encoded)=crate::native_program::canonical_extent(&value,post_maximum,0)?;
        let fingerprint_scratch=normalized.checked_mul(2).and_then(|bytes|bytes.checked_add(16384)).ok_or("E_LIMIT: native result fingerprint")?;
        if producing&&fingerprint_scratch>scratch{return Err("E_RESOURCE_EXHAUSTED: native result fingerprint workspace".into());}
        let lineage_projection=log.bytes.checked_mul(2).and_then(|bytes|bytes.checked_add(16384)).ok_or("E_LIMIT: native lineage result projection")?;
        if lineage_projection>scratch{return Err("E_RESOURCE_EXHAUSTED: complete native lineage return".into());}
        // Reserve all remaining receipt/hash/copy work before finalizing the
        // actual execution receipt whose digest enters the observed lineage.
        let hash_work=if producing{encoded.checked_mul(2).ok_or("E_LIMIT: actual native fingerprint work")?}else{0};
        budget.charge(hash_work.checked_add(lineage_projection.div_ceil(16)).and_then(|work|work.checked_add(receipt_memory.checked_mul(4)?)).and_then(|work|work.checked_add(4096)).ok_or("E_LIMIT: native receipt work")?,0)?;
        result.receipt["hostWork"]=json!(budget.work.checked_sub(fuel).ok_or("E_INTERNAL: complete native host work")?);
        result.receipt["readBytes"]=json!(self.reads.used().checked_sub(read_start).ok_or("E_INTERNAL: native read observation")?);
        result.receipt["readByteScope"]=json!("verified raw native content including semantic/index/parameter reads");
        if producing{
            let fingerprint=operative::digest("native-produced-state",&value)?;
            let receipt=json!({"namespace":namespace,"revision":revision,"mechanism":id,"resultDigest":fingerprint,
                "receiptDigest":operative::digest("native-production-receipt",&result.receipt)?});
            let observation=operative::digest("native-production-observation",&receipt)?;
            if !log.productions.contains_key(&observation){
                let extra=crate::native_program::value_bytes(&receipt,post_maximum,0)?.checked_add(512).ok_or("E_LIMIT: actual production receipt retention")?;
                log.bytes=log.bytes.checked_add(extra).filter(|bytes|*bytes<=lineage_allowance).ok_or("E_RESOURCE_EXHAUSTED: native production lineage memory")?;
                log.productions.insert(observation,receipt);
            }
        }
        let dependencies=log.entries.values().cloned().collect::<Vec<_>>();let productions=log.productions.values().cloned().collect::<Vec<_>>();
        let mut output=json!({"namespace":snapshot.namespace(),"revision":snapshot.revision(),"mechanism":id,"validatedPure":!acquisition,"acquisitionGranted":acquisition});
        output["result"]=value;output["receipt"]=result.receipt;
        output["dependencies"]=Value::Array(dependencies);output["productions"]=Value::Array(productions);
        Ok(output)
    }
}
