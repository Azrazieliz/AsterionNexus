//! Host-only acquisition authority and transfer of actual acquired parameter
//! bytes into the owner's existing private-candidate path. The file selects
//! graphs, objectives, sample correspondences and numerical policy; this edge
//! supplies authenticated operational observations and protects canonical state.
use super::*;

fn observation(value:&Value,row:&Value,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: acquisition evidence binding depth".into());}
    if let Some(fields)=value.as_object(){
        if fields.len()==1&&fields.contains_key("$observed"){
            let pointer=operative::field(value,"$observed")?;
            let actual=row.pointer(pointer).ok_or("E_EVIDENCE: acquisition requires an actual retained observation")?;
            let bytes=crate::native_program::value_bytes(actual,b.limits.memory_bytes,0)?;
            if bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: selected acquisition observation extent".into());}
            b.charge(bytes.div_ceil(16)+1,0)?;return Ok(actual.clone());
        }
        if fields.is_empty(){return Err("E_EVIDENCE: empty descriptive data is not an acquisition observation".into());}
        return Ok(Value::Object(fields.iter().map(|(key,value)|Ok((key.clone(),observation(value,row,b,depth+1)?))).collect::<Result<_>>()?));
    }
    if let Some(values)=value.as_array(){return Ok(Value::Array(values.iter().map(|value|observation(value,row,b,depth+1)).collect::<Result<_>>()?));}
    Err("E_EVIDENCE: numerical acquisition fields must select actual retained observations".into())
}

impl NativeSession{
    pub(super) fn invoke_owned_acquisition(&self,q:&Value,episodes:&Value,checkpoint:Option<&Value>,storage:Arc<acquisition_storage::Storage>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q["revision"]!=self.source.revision(){return Err("E_STALE: exact owner acquisition revision required".into());}
        let metadata=(b.limits.memory_bytes/16).min(self.available_memory()?/4);storage.admit_metadata(metadata)?;
        let _span_index=self.reserve_external(metadata)?;
        let operation=operative::field(q,"operation")?;
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: actual owned acquisition export")?;
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: owned acquisition mechanism")?;
        if mechanism["payload"]["acquisitionGrantRequired"]!=true{return Err("E_PERMISSION: separately declared acquisition effect required".into());}
        let program_id=operative::field(&mechanism["payload"],"program")?;
        let program_record=self.source.record("objects",program_id,b)?.ok_or("E_INCOMPLETE: actual owned acquisition program")?;
        let program=&program_record["payload"];
        if program["schema"]!="asterion.native-acquisition/1"||program["source"]!="authenticated-operational-episodes"{
            return Err("E_CAPABILITY: this acquisition boundary requires the actual enrolled operational-evidence program".into());
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: acquisition owner profile")?.object.to_string();
        let root=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: actual acquisition owner profile")?;
        if root["payload"]["data"]["nativeAcquisitionOperations"].as_object().is_none_or(|rows|rows.get(operation).is_none_or(|row|row["mechanism"]!=export.object.to_string()||row["program"]!=program_id)){
            return Err("E_PERMISSION: acquisition export is not enrolled by its actual independent owner".into());
        }
        let recipe=&q["inputs"]["recipe"];
        let requested=recipe["observations"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: actual episode-to-sample correspondences required")?;
        let allowed=episodes.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=64).ok_or("E_RESOURCE: actual bounded acquisition episode set")?;
        let mut rows=BTreeMap::new();let mut held=crate::native_program::value_bytes(&mechanism,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&program_record,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: acquisition source metadata")?;
        for id in allowed{
            let id=id.as_str().ok_or("E_TYPE: actual episode identity")?;
            if rows.contains_key(id){return Err("E_CONFLICT: repeated acquisition episode".into());}
            let response=experience::query(&self.source.reader,&json!({"operation":"experience","mode":"get","episode":id,"revision":self.source.revision()}),&self.lease(),self.now,b)?;
            let row=response["episodes"].as_array().filter(|rows|rows.len()==1).ok_or("E_EVIDENCE: actual retained acquisition episode missing")?[0].clone();
            let statistics=&row["payload"]["statistics"];
            if statistics["learningAllowed"]!=true||statistics["sealedTruth"]!=false||!matches!(statistics["partition"].as_str(),Some("construction"|"development")){
                return Err("E_PERMISSION: actual acquisition cannot consume sealed or nonconsenting operational evidence".into());
            }
            held=held.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?+1024).ok_or("E_LIMIT: retained acquisition evidence")?;
            rows.insert(id.to_owned(),row);
        }
        if held>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: complete admitted acquisition evidence context".into());}
        let _source=self.reserve_external(held)?;let mut samples=Vec::new();let mut sample_bytes=0u64;
        for requested in requested{
            b.branch()?;let id=operative::field(requested,"episode")?;let row=rows.get(id).ok_or("E_PERMISSION: requested numerical sample is outside the actual frozen episode set")?;
            let fields=observation(&requested["fields"],row,b,0)?;
            let fingerprint=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?.checked_mul(4).ok_or("E_LIMIT: actual acquisition evidence fingerprint")?;
            let _fingerprint=self.reserve_external(fingerprint)?;b.charge(fingerprint,0)?;
            let evidence=operative::digest("experience-learning-observation",row)?;drop(_fingerprint);
            let sample=json!({"stage":operative::field(requested,"stage")?,"fields":fields,"evidence":[id,evidence],"sourceRevision":self.source.revision()});
            sample_bytes=sample_bytes.checked_add(crate::native_program::value_bytes(&sample,b.limits.memory_bytes,0)?+512).ok_or("E_LIMIT: acquired actual samples")?;
            if sample_bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: actual numerical sample batch".into());}
            samples.push(sample);
        }
        let input_bytes=crate::native_program::value_bytes(recipe,b.limits.memory_bytes,0)?
            .checked_add(checkpoint.map(|value|crate::native_program::value_bytes(value,b.limits.memory_bytes,0)).transpose()?.unwrap_or(0))
            .and_then(|n|n.checked_add(sample_bytes)).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: native acquisition input extent")?;
        if input_bytes.checked_mul(2).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact acquisition input and continuation working set".into());}
        let _input=self.reserve_external(input_bytes.checked_mul(2).ok_or("E_LIMIT: native acquisition invocation input")?)?;
        let mut input=json!({"recipe":recipe,"revision":self.source.revision(),"checkpoint":checkpoint});input["samples"]=Value::Array(samples);
        let mut request=json!({"operation":operation,"revision":self.source.revision(),"seed":q["seed"]});request["inputs"]=input;
        let mut outcome=self.invoke_acquisition_wire(&request,&export.object.to_string(),storage.clone(),b,cancel)?;
        drop(request);drop(_input);drop(rows);
        storage.verify_result(&outcome["result"],b)?;
        if outcome["result"]["sourceRevision"]!=self.source.revision()||outcome["result"]["canonicalWrite"]!=false||
            outcome["result"]["acquisitionPerformed"]!=true||outcome["result"]["sealedTruthConsumed"]!=false{
            return Err("E_INTEGRITY: actual acquisition result changed authority or evidence boundaries".into());
        }
        if outcome["result"]["complete"]==true{
            let response_bytes=crate::native_program::value_bytes(&outcome,b.limits.memory_bytes,0)?;let _response=self.reserve_external(response_bytes)?;
            let working=self.available_memory()?.min(b.limits.memory_bytes);let _candidate=self.reserve_external(working/2)?;
            let previous=b.limits.memory_bytes;b.limits.memory_bytes=working/2;
            let result=self.acquisition_candidate(program_id,program,&outcome["result"],&root,&storage,b);b.limits.memory_bytes=previous;let result=result?;
            outcome["result"]=result;
        }
        b.output(&outcome)?;outcome["budget"]=b.receipt();Ok(outcome)
    }

    fn acquisition_candidate(&self,program_id:&str,program:&Value,acquired:&Value,root:&Value,storage:&acquisition_storage::Storage,b:&mut Budget<'_>)->Result<Value>{
        let checkpoint=&acquired["checkpoint"];
        if checkpoint["sourceRevision"]!=self.source.revision()||acquired["complete"]!=true{return Err("E_STALE: incomplete actual acquisition cannot form an operative candidate".into());}
        let actual=checkpoint["parameters"].as_object().ok_or("E_INCOMPLETE: acquired parameter checkpoint")?;
        let keys=acquired["changedParameters"].as_array().filter(|items|!items.is_empty()).ok_or("E_INCOMPLETE: acquired parameter changes")?;
        let key_set=keys.iter().map(|key|key.as_str().map(str::to_owned).ok_or("E_TYPE: actual acquired parameter identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if keys.len()!=key_set.len(){return Err("E_INTEGRITY: repeated acquired parameter identity".into());}
        let declarations=program["parameters"].as_object().ok_or("E_MODEL: source acquisition catalog")?;
        let mut records=json!({"objects":{},"mechanisms":{},"assertions":{},"relations":{}});let mut chunks=Vec::new();let mut roots=BTreeSet::new();
        let mut updates=BTreeMap::new();let mut retained=serde_json::Map::new();let mut projected=0u64;
        for key in &key_set{
            b.branch()?;let source=declarations.get(key).ok_or("E_PERMISSION: acquired key is outside actual owner catalog")?;
            let row=actual.get(key).ok_or("E_INTEGRITY: actual acquired parameter bytes absent")?;
            if row["step"].as_u64().is_none_or(|count|count==0)||row["acquisition"]["updates"].as_u64().is_none_or(|count|count==0)||
                row["acquisition"]["evidence"].as_array().is_none_or(|rows|rows.is_empty())||row["acquisition"]["objectives"].as_array().is_none_or(|rows|rows.is_empty()){
                return Err("E_EVIDENCE: no actual acquisition may be inferred from initialized parameter bytes".into());
            }
            let(value,emitted)=storage.descriptor(&row["tensor"],&source["shape"],"f32le",4,b)?;
            let mut parameter=source.clone();
            for name in ["dtype","shape","bytes","sha256","chunks"]{parameter[name]=value[name].clone();}
            if let Some(object)=parameter.as_object_mut(){object.remove("initializer");}
            parameter["acquisition"]=row["acquisition"].clone();
            for chunk in emitted{
                projected=projected.checked_add(crate::native_program::value_bytes(&chunk,b.limits.memory_bytes,0)?.checked_mul(4).ok_or("E_LIMIT: acquired span projection")?).ok_or("E_LIMIT: acquired output residency")?;
                if projected>b.limits.memory_bytes/3{return Err("E_RESOURCE_EXHAUSTED: actual acquired candidate span metadata".into());}
                if roots.insert(operative::field(&chunk["acquisitionSpan"],"nativeDigest")?.to_owned()){chunks.push(chunk);}
            }
            let mut state=json!({"parameter":value,"step":row["step"],"acquisition":row["acquisition"]});
            for name in ["first","second"]{
                let(slot,emitted)=storage.descriptor(&row[name],&source["shape"],"f64le",8,b)?;
                for chunk in emitted{
                    projected=projected.checked_add(crate::native_program::value_bytes(&chunk,b.limits.memory_bytes,0)?.checked_mul(4).ok_or("E_LIMIT: optimizer span projection")?).ok_or("E_LIMIT: acquired optimizer residency")?;
                    if projected>b.limits.memory_bytes/3{return Err("E_RESOURCE_EXHAUSTED: actual acquired optimizer span metadata".into());}
                    if roots.insert(operative::field(&chunk["acquisitionSpan"],"nativeDigest")?.to_owned()){chunks.push(chunk);}
                }state[name]=slot;
            }
            retained.insert(key.clone(),state);updates.insert(key.clone(),parameter);
        }
        let mut matched=BTreeSet::new();let mut record_bytes=0u64;
        for binding in program["bindings"].as_array().ok_or("E_MODEL: exact native parameter correspondences")?{
            b.branch()?;let key=operative::field(binding,"parameter")?;let Some(updated)=updates.get(key)else{continue};
            let table=operative::field(binding,"table")?;let id=operative::field(binding,"id")?;let pointer=operative::field(binding,"pointer")?;
            if !matches!(table,"objects"|"mechanisms")||!pointer.starts_with("/payload/"){return Err("E_PERMISSION: acquisition may alter only declared operative parameter state".into());}
            if records[table].get(id).is_none(){let record=self.source.record(table,id,b)?.ok_or("E_INCOMPLETE: actual parameter owner record")?;
                record_bytes=record_bytes.checked_add(crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: acquired record retention")?;
                if record_bytes.checked_mul(4).and_then(|n|n.checked_add(projected)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: acquired operative record working set".into());}
                records[table][id]=record;}
            let descriptor=records[table][id].pointer_mut(pointer).ok_or("E_INTEGRITY: source parameter correspondence missing")?;
            let resource=binding["kind"]=="resource";
            for name in ["shape","dtype","sha256","chunks","initializer"]{
                if descriptor.get(name)!=declarations[key].get(name){return Err("E_STALE: source parameter correspondence does not match the acquired baseline".into());}
            }
            if descriptor.get(if resource{"size"}else{"bytes"})!=declarations[key].get("bytes"){
                return Err("E_STALE: source parameter byte extent differs from acquired baseline".into());
            }
            for name in ["dtype","shape","sha256","chunks"]{descriptor[name]=updated[name].clone();}
            descriptor[if resource{"size"}else{"bytes"}]=updated["bytes"].clone();
            if let Some(fields)=descriptor.as_object_mut(){fields.remove("initializer");}
            descriptor["acquisition"]=updated["acquisition"].clone();matched.insert(key.to_owned());
        }
        if matched!=key_set{return Err("E_INCOMPLETE: actual acquisition did not reconcile every changed parameter".into());}
        for binding in program["lineageBindings"].as_array().ok_or("E_MODEL: actual parameter acquisition lineage correspondences")?{
            let key=operative::field(binding,"parameter")?;let Some(updated)=updates.get(key)else{continue};
            let table=operative::field(binding,"table")?;let id=operative::field(binding,"id")?;let pointer=operative::field(binding,"pointer")?;
            if !matches!(table,"objects"|"mechanisms")||!pointer.starts_with("/payload/"){return Err("E_PERMISSION: actual acquisition lineage scope".into());}
            if records[table].get(id).is_none(){let record=self.source.record(table,id,b)?.ok_or("E_INCOMPLETE: lineage owner record")?;
                record_bytes=record_bytes.checked_add(crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: lineage owner retention")?;
                if record_bytes.checked_mul(4).and_then(|n|n.checked_add(projected)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual lineage owner working set".into());}
                records[table][id]=record;
            }
            let old=records[table][id].pointer_mut(pointer).ok_or("E_INTEGRITY: actual old acquisition lineage absent")?;
            if old!=&declarations[key]["acquisition"]{return Err("E_STALE: actual parameter acquisition lineage changed".into());}
            *old=updated["acquisition"].clone();
        }
        for binding in program["stateBindings"].as_array().ok_or("E_MODEL: actual parameter acquisition state correspondences")?{
            if !updates.contains_key(operative::field(binding,"parameter")?){continue;}
            let table=operative::field(binding,"table")?;let id=operative::field(binding,"id")?;let pointer=operative::field(binding,"pointer")?;
            if !matches!(table,"objects"|"mechanisms")||!pointer.starts_with("/payload/"){return Err("E_PERMISSION: exact acquired asset state scope".into());}
            let value=records[table].get_mut(id).and_then(|row|row.pointer_mut(pointer)).ok_or("E_INCOMPLETE: actual acquired asset state record")?;
            if value!=&binding["expected"]{return Err("E_STALE: acquired asset state differs from its owned source".into());}*value=json!("trained_candidate");
        }
        for record in records["mechanisms"].as_object_mut().ok_or("E_INVARIANT: acquired mechanism table")?.values_mut(){
            if record["payload"]["acquisitionState"].is_string(){record["payload"]["acquisitionState"]=json!("trained_candidate");}
        }
        let source=self.source.record("objects",program_id,b)?.ok_or("E_INCOMPLETE: acquisition program owner")?;
        if records["objects"].get(program_id).is_none(){records["objects"][program_id]=source;}
        for(key,value)in &updates{records["objects"][program_id]["payload"]["parameters"][key]=value.clone();}
        for binding in records["objects"][program_id]["payload"]["stateBindings"].as_array_mut().ok_or("E_MODEL: retained acquisition state bindings")?{
            if binding["parameter"].as_str().is_some_and(|key|updates.contains_key(key)){binding["expected"]=json!("trained_candidate");}
        }
        records["objects"][program_id]["payload"]["lastCheckpoint"]=json!({"schema":"asterion.native-acquisition-retained/1","sourceRevision":checkpoint["sourceRevision"],
            "program":checkpoint["program"],"recipe":checkpoint["recipe"],"samples":checkpoint["samples"],"step":checkpoint["step"],"cursors":checkpoint["cursors"],
            "parameters":retained,"numericalPolicy":checkpoint["numericalPolicy"],"independentAcceptance":false});
        let root_id=operative::field(root,"id")?;records["objects"][root_id]=root.clone();
        if records["objects"][root_id]["payload"]["data"]["ownedModelState"].is_string(){records["objects"][root_id]["payload"]["data"]["ownedModelState"]=json!("trained_candidate");}
        records["objects"][root_id]["payload"]["data"]["lastNativeAcquisition"]=json!({"program":program_id,"sourceRevision":self.source.revision(),
            "steps":checkpoint["step"],"parameters":keys,"evidenceDigest":checkpoint["samples"],"accepted":false});
        let profile=&records["objects"][root_id]["payload"];let manifest=&self.source.reader.manifest().manifest;let mut exports=serde_json::Map::new();
        for(name,export)in &manifest.exports{
            b.branch()?;let id=export.object.to_string();let mut table=None;
            for candidate in ["objects","mechanisms","assertions","relations"]{if self.source.record(candidate,&id,b)?.is_some(){table=Some(candidate);break;}}
            exports.insert(name.clone(),json!({"object":id,"contract":export.contract.to_string(),"policy":projection(&export.policy)?,
                "closureRoots":[{"table":table.ok_or("E_INCOMPLETE: actual signed export root")?,"id":id}]}));
        }
        let mut native=json!({"portableClosure":true,"namespace":self.source.namespace(),"derivative":manifest.profile.ok_or("E_TYPE: acquisition owner derivative")?.to_string(),
            "profile_id":root_id,"content":profile["content"],"data":profile["data"],"operations":profile["operations"],"ownedRoots":roots,"assetTransfers":[]});
        native["records"]=records;native["chunks"]=Value::Array(chunks);native["exports"]=Value::Object(exports);
        let mut result=json!({"sourceRevision":self.source.revision(),"canonicalWrite":false,"acquisitionPerformed":true,"complete":true,
            "last":acquired["last"],"steps":checkpoint["step"],"changedParameters":keys,
            "checkpointProgram":program_id,"accepted":false,"qualityVerified":false,"sealedTruthConsumed":false});
        result["nativeCandidate"]=native;Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn acquisition_sample_binding_cannot_invent_missing_observations(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);let row=json!({"actual":{"shape":[1],"dtype":"f32","values":[3.0]}});
        assert!(observation(&json!({"target":{"$observed":"/missing"}}),&row,&mut b,0).is_err());
        assert!(observation(&json!({"target":{"shape":[1],"values":[9.0]}}),&row,&mut b,0).is_err());
        assert_eq!(observation(&json!({"target":{"$observed":"/actual"}}),&row,&mut b,0).unwrap()["target"],row["actual"]);
    }
}
