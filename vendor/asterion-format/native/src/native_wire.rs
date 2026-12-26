//! One bounded native-value transport at host and recursive file-call edges.
//! This borrows the existing pinned router, typed projection and sandbox ABI;
//! it neither creates a runtime service nor supplies file-domain intelligence.
use super::*;

impl NativeRouter{
    pub(super) fn call_value_bounded(&mut self,kind:u32,input:&Value,maximum_work:u64,maximum_memory:u64,cancel:&AtomicBool)->Result<(Value,u64)>{
        use operative::sandbox::NativeCalls;
        let maximum_memory=maximum_memory.min(self.resources.memory_bytes);
        let maximum_work=maximum_work.min(self.resources.work);
        let read_start=self.reads.used();let mut used=0;
        let result=(||->Result<Value>{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native argument encoding".into());}
            let input_memory=crate::native_program::value_bytes(input,maximum_memory,0)?;
            let encode_memory=input_memory.checked_mul(4).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: native wire encoder workspace")?;
            if encode_memory>maximum_memory{return Err("E_RESOURCE_EXHAUSTED: complete native wire encoder workspace".into());}
            let encode_work=input_memory.checked_mul(4).and_then(|work|work.checked_add(1)).ok_or("E_LIMIT: native wire encode work")?;
            let call_work=maximum_work.checked_sub(encode_work).filter(|work|*work>0).ok_or("E_RESOURCE_EXHAUSTED: native wire encode work")?;
            let codec=literal_call_codec(maximum_memory)?;
            used=encode_work;
            let encoded=cbor::encode(&native_call_value(input)?,codec)?;
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native argument encoding".into());}
            // Inner decoding accounts for the live byte length; reserve spare capacity
            // here so the same full-resolution wire buffer is charged once.
            let call_memory=maximum_memory.checked_sub(encoded.capacity().saturating_sub(encoded.len())as u64).filter(|bytes|*bytes>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: native wire argument and callee workspace")?;
            let response=self.call_bounded(kind,&encoded,call_work,call_memory,cancel);
            drop(encoded);
            let called=match &response{
                Ok((_,work))=>*work,
                Err(error)=>operative::sandbox::failed_work(error.as_ref()).map_or(call_work,|(work,_)|work),
            };
            used=used.checked_add(called).filter(|work|*work<=maximum_work)
                .ok_or("E_RESOURCE_EXHAUSTED: complete native wire callback work")?;
            let(bytes,_)=response?;
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native return projection".into());}
            let decode_work=(bytes.len()as u64).checked_mul(8).and_then(|work|work.checked_add(1)).ok_or("E_LIMIT: native wire decode work")?;
            let projection_memory=maximum_memory.checked_sub(bytes.capacity().saturating_sub(bytes.len())as u64).filter(|n|*n>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: live native wire return bytes and decode")?;
            used=used.checked_add(decode_work).filter(|work|*work<=maximum_work)
                .ok_or("E_RESOURCE_EXHAUSTED: complete native wire return work")?;
            let result=decode_literal_call_projection(&bytes,projection_memory)?;
            drop(bytes);
            let result_memory=crate::native_program::value_bytes(&result,maximum_memory,0)?;
            used=used.checked_add(result_memory.div_ceil(32)+1).filter(|work|*work<=maximum_work)
                .ok_or("E_RESOURCE_EXHAUSTED: actual native return projection work")?;
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native return projection".into());}
            Ok(result)
        })();
        result.map(|value|(value,used)).map_err(|error|
            operative::sandbox::with_failed_work(error,used,self.reads.used().saturating_sub(read_start)))
    }
}

fn settle_wire_work(router:&NativeRouter,budget:&mut Budget<'_>,read_start:u64,cap:u64,outcome:&Result<(Value,u64)>)->Result<()>{
    let work=match outcome{
        Ok((_,work))=>*work,
        Err(error)=>operative::sandbox::failed_work(error.as_ref()).map_or(cap,|(work,_)|work),
    };
    router.settle_observed_call(budget,read_start,work)
}

/// Split explicitly granted durable numerical writes from the response
/// envelope. Historical callers without a distinct write grant retain the
/// original split; neither role can exceed the total opening allowance.
fn acquisition_output_split(available:u64,requested:Option<u64>)->Result<(u64,u64)>{
    let retained=requested.unwrap_or(available/2);
    if retained==0||retained>=available{return Err("E_RESOURCE_EXHAUSTED: acquisition disk and response grants".into());}
    Ok((retained,available-retained))
}

impl NativeSession{
    fn router_copy_extent(&self)->Result<u64>{
        let mut bytes=16384u64;
        for(namespace,revision)in self.pinned_sources.keys(){bytes=bytes.checked_add(512+namespace.capacity()as u64+revision.capacity()as u64).ok_or("E_LIMIT: pinned router context")?;}
        for(namespace,revision)in self.output_views.keys(){bytes=bytes.checked_add(512+namespace.capacity()as u64+revision.capacity()as u64).ok_or("E_LIMIT: retained router context")?;}
        for text in [self.source.namespace(),self.source.revision(),self.caller.as_str()]{bytes=bytes.checked_add(4*(text.len()as u64)+512).ok_or("E_LIMIT: native router context")?;}
        Ok(bytes)
    }
    pub(super) fn host_router(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<(NativeRouter,memory::Reservation)>{
        let mut limits=budget.limits.intersection(&self.limits_for(q)?);
        let context=self.router_copy_extent()?;
        let retention=self.reserve_external(context)?;
        budget.charge(context.div_ceil(32)+1,0)?;
        let available=self.available_memory()?;
        limits.memory_bytes=limits.memory_bytes.checked_sub(context).map(|memory|memory.min(available))
            .filter(|memory|*memory>=65536).ok_or("E_RESOURCE_EXHAUSTED: native router and actual child workspace")?;
        limits.work=limits.work.min(budget.limits.work.checked_sub(budget.work).ok_or("E_RESOURCE_EXHAUSTED: host native work")?);
        limits.read_bytes=limits.read_bytes.min(budget.limits.read_bytes.checked_sub(budget.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: host native reads")?);
        limits.output_bytes=limits.output_bytes.min(budget.limits.output_bytes.saturating_sub(budget.output_bytes));
        limits.branches=limits.branches.min(budget.limits.branches.saturating_sub(budget.branches));
        let mut router=self.router(cancel);router.restrict(limits);
        // An existing caller meter has already observed all preceding reads.
        // The exact same atomic meter precharges each actual child I/O.
        if let Some(reads)=budget.read_meter(){router.reads=reads;}
        Ok((router,retention))
    }
    pub(super) fn query_metered(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.query_host_metered(q,budget,cancel,None)
    }
    pub(super) fn query_metered_retained(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>,retention:&str)->Result<Value>{
        self.query_host_metered(q,budget,cancel,Some(retention))
    }
    fn query_host_metered(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>,retention:Option<&str>)->Result<Value>{
        let(mut router,_context)=self.host_router(q,budget,cancel.clone())?;
        let read_start=router.reads.used();let work=router.resources.work;let memory=router.resources.memory_bytes;
        let outcome=router.call_value_bounded(0,q,work,memory,&cancel);
        settle_wire_work(&router,budget,read_start,work,&outcome)?;
        let(mut result,_)=outcome?;
        if let Some(retention)=retention{
            let log=router.consumption.lock().map_err(|_|"E_INTERNAL: native query dependency retention")?;
            budget.charge(log.bytes.div_ceil(16).saturating_add(1),0)?;
            self.check_output_retention(&json!(log.entries.values().collect::<Vec<_>>()),retention,&cancel)?;
        }
        budget.output(&result)?;
        // Host accounting includes wire, authority and recursive query work.
        // The inner router strips these counters before a file-owned query can
        // observe them, preserving cache-independent computational semantics.
        result.as_object_mut().ok_or("E_TYPE: native host query result")?.insert("budget".into(),budget.receipt());
        Ok(result)
    }
    pub(super) fn invoke_metered(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.invoke_scoped_metered(q,budget,cancel,None,None)
    }
    pub(super) fn invoke_acquisition_wire(&self,q:&Value,mechanism:&str,storage:Arc<acquisition_storage::Storage>,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let granted=self.task_runtime.as_ref().and_then(|runtime|runtime.get("evolution")).is_some_and(|runtime|
            runtime["executionAuthorized"]==true&&runtime["evolutionGrant"]==true&&runtime["acquisitionAuthorized"]==true);
        if !granted||!self.edit||self.signing.is_none()||self.output_only||self.foreign_request(q){
            return Err("E_PERMISSION: actual host-granted acquisition of this independently owned file required".into());
        }
        self.invoke_scoped_metered(q,budget,cancel,Some((mechanism,storage)),None)
    }
    pub(super) fn invoke_architecture_wire(&self,q:&Value,mechanism:&str,storage:Arc<acquisition_storage::Storage>,context:Arc<crate::owned_training::AcquisitionContext>,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let granted=self.task_runtime.as_ref().and_then(|runtime|runtime.get("acquisition")).is_some_and(|runtime|
            runtime["executionAuthorized"]==true&&runtime["acquisitionAuthorized"]==true&&runtime["constructionGrant"]==true);
        if !granted||!self.compute||!self.edit||self.signing.is_none()||self.output_only||self.foreign_request(q){
            return Err("E_PERMISSION: actual host-granted native corpus acquisition and construction required".into());
        }
        self.invoke_scoped_metered(q,budget,cancel,Some((mechanism,storage)),Some(context))
    }
    fn invoke_scoped_metered(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>,acquisition:Option<(&str,Arc<acquisition_storage::Storage>)>,context:Option<Arc<crate::owned_training::AcquisitionContext>>)->Result<Value>{
        if !self.compute||self.source.reader.authority()!=AuthorityState::Authorized{return Err("E_PERMISSION: trusted native execution grant required".into());}
        let(mut router,_context)=self.host_router(q,budget,cancel.clone())?;
        if let Some((mechanism,storage))=&acquisition{
            router.acquisition_scope=Some((self.source.namespace().into(),self.source.revision().into(),(*mechanism).into()));
            let requested=if context.is_some(){
                self.task_runtime.as_ref().and_then(|runtime|runtime.get("retainedAcquisitionWriteBytes")).map(|value|{
                    let requested=value.as_u64().filter(|n|*n>0).ok_or("E_TYPE: explicit retained acquisition write grant")?;
                    let maximum=self.task_runtime.as_ref().and_then(|v|v["acquisition"]["maximumJournalBytes"].as_u64()).ok_or("E_PERMISSION: private acquisition journal grant")?;
                    if requested>maximum{return Err("E_PERMISSION: acquisition write grant exceeds private journal authority".into());}
                    Ok::<u64,Box<dyn std::error::Error>>(requested)
                }).transpose()?
            }else{None};
            let (retained,response)=acquisition_output_split(router.resources.output_bytes,requested)?;
            router.resources.output_bytes=response;
            storage.grant(router.reads.clone(),retained)?;router.acquisition_storage=Some(storage.clone());
            router.acquisition_context=context;
        }
        let read_start=router.reads.used();let work=router.resources.work.min(q["maximumWork"].as_u64().unwrap_or(u64::MAX));let memory=router.resources.memory_bytes;
        let outcome=if self.foreign_request(q){
            let response=router.call_value_bounded(1,q,work,memory,&cancel);
            settle_wire_work(&router,budget,read_start,work,&response)?;
            response.map(|(result,_)|result)
        }else{
            if q.get("revision").is_some_and(|revision|revision!=self.source.revision()&&revision!="self"){return Err("E_STALE: invocation source pin".into());}
            router.invoke_metered_work(self.source.namespace(),self.source.revision(),operative::field(q,"operation")?,&q["inputs"],
                q.get("seed"),cancel.clone(),work,memory,budget)
        };
        // A failed output promotion cannot erase already written native
        // bytes. This storage grant is single-use for the invocation.
        let retained=acquisition.as_ref().map_or(0,|(_,storage)|storage.written());
        budget.output_bytes=budget.output_bytes.checked_add(retained).filter(|bytes|*bytes<=budget.limits.output_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: actual acquired native output bytes")?;
        let mut result=outcome?;
        if acquisition.is_some(){result["receipt"]["retainedBytes"]=json!(retained);}
        budget.output(&result)?;
        result.as_object_mut().ok_or("E_TYPE: native host invocation result")?.insert("budget".into(),budget.receipt());
        Ok(result)
    }
}


#[cfg(test)]
mod acquisition_output_tests{
    use super::*;
    #[test]
    fn separate_disk_capacity_does_not_consume_original_control_response(){
        assert_eq!(acquisition_output_split(3<<30,Some(2<<30)).unwrap(),(2<<30,1<<30));
        assert_eq!(acquisition_output_split(256<<20,None).unwrap(),(128<<20,128<<20));
        assert!(acquisition_output_split(256<<20,Some(256<<20)).is_err());
    }
}
