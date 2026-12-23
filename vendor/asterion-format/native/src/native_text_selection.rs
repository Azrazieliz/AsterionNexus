//! Revision-pinned text inspection uses the existing indexed source, scoped
//! foreign query and conversational interpreter. It grants no edit authority.
use super::*;

impl NativeSession{
    pub(super) fn text_record(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(q,"object")?;
        if self.foreign_request(q){
            let mut query=json!({"namespace":operative::field(q,"namespace")?,"revision":operative::field(q,"revision")?,
                "operation":"get","kind":"objects","id":id,"pointer":"","limit":1});
            for name in ["lease","lease_epoch","generation"]{if let Some(value)=q.get(name){query[name]=value.clone();}}
            let mut result=self.query_metered(&query,b,cancel)?;
            let records=result["records"].as_array_mut().ok_or("E_TYPE: actual native text query")?;
            if records.len()!=1{return Err("E_REFERENT: selected authored object unavailable under its read grant".into());}
            return Ok(records.remove(0));
        }
        if q.get("revision").is_some_and(|revision|revision!=self.source.revision()){
            return Err("E_STALE: authored text revision changed".into());
        }
        if let Some(value)=self.generated.get(id){
            self.retained_output_right(id,&value["payload"],"local")?;
            let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
            if bytes.checked_mul(2).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: selected output record copy".into());}
            b.charge(bytes.div_ceil(16)+1,0)?;return Ok(value.clone());
        }
        if self.output_only{return Err("E_PERMISSION: output inspection does not grant source reads".into());}
        self.source.record("objects",id,b)?.ok_or_else(||"E_REFERENT: selected native authored object".into())
    }
    pub(super) fn native_text(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let operation=q["operation"].as_str().unwrap_or("read");
        if !matches!(operation,"read"|"select"|"compare"){return Err("E_UNSUPPORTED: native text interaction".into());}
        let record=self.text_record(q,b,cancel.clone())?;
        let bytes=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
        let _record=self.reserve_external(bytes)?;let original=b.limits.memory_bytes;
        b.limits.memory_bytes=original.checked_sub(bytes).filter(|n|*n>=16384).ok_or("E_RESOURCE_EXHAUSTED: source and text interaction memory")?;
        let outcome=(||->Result<Value>{
            let namespace=q["namespace"].as_str().unwrap_or(self.source.namespace());
            let revision=q["revision"].as_str().unwrap_or(self.source.revision());
            let id=operative::field(q,"object")?;
            let conversation=!self.output_only&&!self.foreign_request(q);
            let mut result=if operation=="compare"{
                json!({"schema":"asterion.native-text/1","comparison":crate::neutral_view::editorial::page_record(&record,q,b)?})
            }else if operation=="read"{operative::text::read(&record,q,b)?}else{
                let selected=operative::text::select(&record,operative::field(q,"textPath")?,
                    q["start"].as_u64().ok_or("E_TYPE: text range start")?,q["end"].as_u64().ok_or("E_TYPE: text range end")?,
                    operative::field(q,"sha256")?,operative::field(q,"text")?,b)?;
                let mut handle=json!({"namespace":namespace,"revision":revision,"object":id,"native_type":record["type"],
                    "textRange":selected});
                for key in ["lease","lease_epoch","generation","hostView","outputView"]{if let Some(value)=q.get(key){handle[key]=value.clone();}}
                if q["ask"]==true&&!conversation{return Err("E_PERMISSION: this retained or clipped view grants inspection, not owner conversation".into());}
                let mut result=json!({"schema":"asterion.native-text/1","selection":handle});
                if q["ask"]==true{result["commandPrompt"]=json!({"native":true,"namespace":namespace,"revision":revision,
                    "selection":result["selection"],"version":self.view_state["version"],
                    "hint":"Ask about this exact passage or describe the change you want."});}
                result
            };
            result["protocol"]=json!("asterion.native-text/1");result["operation"]=json!(operation);
            result["namespace"]=json!(namespace);result["revision"]=json!(revision);result["object"]=json!(id);
            result["conversationAvailable"]=json!(conversation);result["open"]=json!(q["open"]==true);
            let (_,body)=operative::text::body(&record);
            result["retainedCorrectionAvailable"]=json!(conversation&&q["hostView"]!=true&&q["outputView"]!=true&&
                self.source.reader.manifest().manifest.profile==Some(Profile::Executable(7))&&self.generated.contains_key(id)&&
                body["complete"]==true&&body["passages"].is_array()&&body["documentPlan"].is_object()&&body["narrativeMemory"].is_object());
            result["editorialComparisonAvailable"]=json!(crate::neutral_view::editorial::available(operative::text::body(&record).1));
            for key in ["lease","lease_epoch","generation","hostView","outputView"]{if let Some(value)=q.get(key){result[key]=value.clone();}}
            let retained=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?;
            let view_copy=crate::native_program::value_bytes(&result["selection"],b.limits.memory_bytes,0)?;
            if retained.checked_mul(2).and_then(|n|n.checked_add(view_copy)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: text response and selection retention".into());}
            b.output(&result)?;b.check()?;
            if operation=="select"&&!self.foreign_request(q){self.view_state["selected"]=result["selection"].clone();}
            result["budget"]=b.receipt();Ok(result)
        })();b.limits.memory_bytes=original;
        drop(record);drop(_record);
        let mut result=outcome?;
        if q["prepareRevision"]==true{
            if operation!="select"||q["ask"]==true||result["retainedCorrectionAvailable"]!=true{
                return Err("E_PERMISSION: select actual local retained text for correction".into());
            }
            result["revisionChoices"]=self.prepare_retained_text_correction(&result["selection"],b,cancel)?;
            b.output(&result)?;
        }
        Ok(result)
    }
    pub(super) fn verify_text_context(&self,context:&operative::conversation::Context,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<()>{
        let Some(range)=&context.text_selection else{return Ok(());};
        let selected=context.selection.as_ref().ok_or("E_CONTEXT: selected text lacks its source handle")?;
        // A retained output can be inspected through its existing read grant.
        // It cannot silently acquire another file's resolver/edit authority.
        if selected.namespace!=self.source.namespace()||selected.revision!=self.source.revision(){return Err("E_CONTEXT: selected text is outside this owner's exact conversational revision".into());}
        self.lease().select(&selected.object,&range.path)?;
        let record=self.text_record(&json!({"object":selected.object,"namespace":selected.namespace,"revision":selected.revision}),b,cancel)?;
        let size=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;let _record=self.reserve_external(size)?;
        let old=b.limits.memory_bytes;b.limits.memory_bytes=old.checked_sub(size).ok_or("E_RESOURCE_EXHAUSTED: text context revalidation")?;
        let result=operative::text::verify(&record,range,b);b.limits.memory_bytes=old;result
    }
}
