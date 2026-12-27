//! Actual pinned Character graph queries share the caller's native grant.
//! Canonical roles always come from the selected K01 file. Resumption is a
//! host-retained exact-scope capability, never an asserted caller frontier.
use super::*;

impl NativeRouter{
    /// Read the actual constant regional atlas from the signed K01 appearance
    /// operation. No caller-supplied atlas or graph changes source authority.
    /// The caller can obtain a positive geometric witness, never calibration
    /// or an identity assignment, from its original-region projection.
    pub(super) fn affine_view_query(&self,snapshot:&PackageSnapshot,q:&Value,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<Value>{
        lease.check(snapshot.namespace(),snapshot.revision(),"query",self.observed_authority_time()?)?;
        let pin=json!({"namespace":snapshot.namespace(),"revision":snapshot.revision()});
        let unavailable=|reason:&str|json!({"state":reason,"pin":pin,"identityClaim":false,"calibrated":false,"canonicalWrite":false});
        if snapshot.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
            return Err("E_TYPE: Character alternate-view query requires K01".into());
        }
        let profile=snapshot.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual Character profile")?;
        if q["id"]!=profile.object.to_string(){return Err("E_SCOPE: exact Character profile selector".into());}
        lease.select(&profile.object.to_string(),"")?;
        let observed=&q["observation"];
        if observed["schema"]!="asterion.e08-original-region-landmarks/1"||observed["state"]!="complete-exclusive-source-visit"||
            observed["descriptor"]!="asterion.original-luma-brief64/1"||observed["completeOriginalCoverage"]!=true||
            observed["competingSupportExcluded"]!=true||observed["identityClaim"]!=false||
            observed["sourceSha256"]!=q["source"]["sha256"]||observed["sha256"]!=observed["sourceSha256"]||observed["region"]!=q["region"]{
            return Ok(unavailable("no-exact-original-region-witness"));
        }
        let Some(export)=snapshot.reader.manifest().manifest.exports.get("character.appearance")else{return Ok(unavailable("unavailable-appearance-operation"));};
        let mechanism_id=export.object.to_string();
        lease.select(&mechanism_id,"")?;
        let mechanism=snapshot.record("mechanisms",&mechanism_id,b)?.ok_or("E_INTEGRITY: signed Character appearance mechanism")?;
        if mechanism["payload"]["effects"]!=json!([]){return Ok(unavailable("appearance-operation-not-read-only"));}
        let program_id=operative::field(&mechanism["payload"],"program")?;
        lease.select(program_id,"")?;
        let program=snapshot.record("objects",program_id,b)?.ok_or("E_INTEGRITY: signed Character appearance program")?;
        if program["type"]!="owned:native-program"{return Ok(unavailable("no-owned-affine-atlas"));}
        let exact=&program["payload"]["body"]["fields"]["condition"]["fields"]["regional"];
        if exact["op"]!="const"{return Ok(unavailable("no-owned-affine-atlas"));}
        let model=&exact["value"];
        if model["schema"]!="asterion.character-survey/1"||
            (model["chart"].get("affineAtlas").is_none()&&model["chart"].get("articulatedAtlas").is_none()&&model["chart"].get("polarAtlas").is_none()&&model["chart"].get("registeredAtlas").is_none()&&model["chart"].get("registeredAngularAtlas").is_none()&&model["chart"].get("chromaticAtlas").is_none()&&model["chart"].get("curvedAngularAtlas").is_none()){
            return Ok(unavailable("no-owned-affine-atlas"));
        }
        let sources=model["sources"].as_array().ok_or("E_INTEGRITY: actual affine source roster")?;
        if sources.iter().any(|source|source==&observed["sha256"]){return Ok(unavailable("reused-Character-source"));}
        let held=crate::native_program::value_bytes(&mechanism,b.limits.memory_bytes,0)?
            .saturating_add(crate::native_program::value_bytes(&program,b.limits.memory_bytes,0)?)
            .saturating_add(crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?);
        let Some(free)=b.limits.memory_bytes.checked_sub(held)else{return Ok(unavailable("resource-pending"));};
        // This alternate-view witness does not contain or change any
        // calibrated identity probability. Revalidate the actual selected
        // K01 atlas and current E08 source authorization before replay.
        let cache=self.projection_cache.as_deref().filter(|_|lease.retention.contains("local")&&
            self.task_read.as_ref().is_some_and(|task|task.owned_by(&self.root,&self.root_revision))&&
            self.source(&self.root,&self.root_revision).is_ok_and(|receiver|receiver.authority()==AuthorityState::Authorized&&
                receiver.manifest().manifest.profile==Some(Profile::Executable(8))));
        let key=if cache.is_some(){b.with_memory_cap(free,|b|projection_execution::with_allowance(b,|b|
            Ok(Some(e08_perception_cache::affine_key(&self.root,&self.root_revision,snapshot,export,observed,b)?))))?}else{None};
        if let (Some(cache),Some(key))=(cache,key.as_deref()){
            if let Some(value)=b.with_memory_cap(free,|b|projection_execution::with_allowance(b,|b|cache.recognition_lookup(key,b)))?
                .filter(|value|e08_perception_cache::valid_affine(value,snapshot,observed)){
                return Ok(value);
            }
        }
        let affine=b.with_memory_cap(free,|b|crate::visual_landmarks::affine_evidence(&model["chart"],observed,b))?;
        let positive=|value:&Option<Value>|value.as_ref().is_some_and(|v|v["state"]=="positive-geometric-witness");
        // Preserve the established positive global route exactly. The new
        // alternative is needed only if global evidence did not support
        // this source; it cannot change the graph probability.
        let mut witness=affine;
        let alternatives:[(&str,fn(&Value,&Value,&mut Budget<'_>)->Result<Option<Value>>);8]=[
            ("articulatedAtlas",crate::visual_landmarks::articulated_evidence),
            ("polarAtlas",crate::visual_landmarks::angular_evidence),
            ("registeredAtlas",crate::visual_landmarks::registered_evidence),
            ("registeredAngularAtlas",crate::visual_landmarks::registered_angular_evidence),
            ("polarAtlas",crate::visual_landmarks::partial_angular_evidence),
            ("polarAtlas",crate::visual_landmarks::scaled_angular_evidence),
            ("chromaticAtlas",crate::visual_landmarks::chromatic_evidence),
            ("curvedAngularAtlas",crate::visual_landmarks::curved_evidence)];
        for (atlas,query) in alternatives{
            if positive(&witness){break;}
            if model["chart"].get(atlas).is_none(){continue;}
            let used=if let Some(value)=&witness{crate::native_program::value_bytes(value,free,0)?}else{0};
            let reserve=if let Some(value)=&witness{crate::native_program::canonical_extent(value,free,0)?.1.div_ceil(64)+128}else{128};
            let limit=b.limits.work;
            if reserve<limit.saturating_sub(b.work){
                if let Some(remaining)=free.checked_sub(used){
                    b.limits.work=limit-reserve;
                    let alternative=b.with_memory_cap(remaining,|b|query(&model["chart"],observed,b));
                    b.limits.work=limit;
                    let alternative=alternative?;
                    let fits=alternative.as_ref().is_some_and(|v|crate::native_program::canonical_extent(v,remaining,0)
                        .is_ok_and(|(_,size)|size.saturating_add(2048)<=b.limits.output_bytes.saturating_sub(b.output_bytes)
                            &&size.div_ceil(64).saturating_add(128)<=limit.saturating_sub(b.work)));
                    if fits&&(positive(&alternative)||witness.is_none()){witness=alternative;}
                }
            }
        }
        let Some(witness)=witness else{return Ok(unavailable("no-owned-affine-atlas"));};
        let result=json!({"state":witness["state"],"pin":pin,"original":observed["sha256"],"region":observed["region"],
            "witness":witness,"calibrated":false,"identityClaim":false,"canonicalWrite":false});
        if let (Some(cache),Some(key))=(cache,key.as_deref()){
            if e08_perception_cache::valid_affine(&result,snapshot,observed){
                b.with_memory_cap(free,|b|projection_execution::with_allowance(b,|b|{cache.recognition_retain(key,&result,b)?;Ok(Some(()))}))?;
            }
        }
        Ok(result)
    }
    pub(super) fn graph_query(&self,snapshot:&PackageSnapshot,q:&Value,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<Value>{
        lease.check(snapshot.namespace(),snapshot.revision(),"query",self.observed_authority_time()?)?;
        if snapshot.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){return Err("E_TYPE: Character graph query requires actual K01 knowledge".into());}
        let export=snapshot.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Character native profile")?;
        lease.select(&export.object.to_string(),"")?;
        let profile=snapshot.record("objects",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: Character graph profile")?;
        let graph=&profile["payload"]["data"]["character"]["graph"];
        if !graph.is_object(){return Err("E_INCOMPLETE: actual Character graph missing".into());}
        let maximum=b.limits.memory_bytes;
        let profile_bytes=crate::native_program::value_bytes(&profile,maximum,0)?;
        let query_bytes=crate::native_program::value_bytes(q,maximum,0)?;
        let base=profile_bytes.checked_mul(2).and_then(|v|v.checked_add(query_bytes.checked_mul(3)?)).and_then(|v|v.checked_add(16384)).ok_or("E_LIMIT: actual graph boundary memory")?;
        let mut remaining=maximum.checked_sub(base).filter(|v|*v>=65536).ok_or("E_RESOURCE_EXHAUSTED: graph source, actual request and matcher workspace")?;
        b.charge(base.div_ceil(16)+1,0)?;
        for field in ["nodes","relations"]{
            if let Some(records)=graph[field].as_object(){for id in records.keys(){b.charge(1,0)?;
                if SemanticId::from_str(id).is_ok(){lease.select(id,"")?;}
            }}else if let Some(records)=graph[field].as_array(){for record in records{b.charge(1,0)?;
                let id=operative::field(record,"id")?;if SemanticId::from_str(id).is_ok(){lease.select(id,"")?;}
            }}else{return Err("E_TYPE: actual Character graph table".into());}
        }
        let state=json!({"namespace":snapshot.namespace(),"revision":snapshot.revision()});
        let scope=json!({"caller":self.root,"consumerRevision":self.root_revision,"namespace":snapshot.namespace(),"revision":snapshot.revision(),
            "lease":lease.id,"epoch":lease.epoch,"generation":self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.generation()});
        let mut request=q.clone();let mut authenticated=false;
        // The source is reauthorized above on every invocation. Renewing a
        // grant does not alter the mathematical search context. Only an exact
        // task checkpoint may restore this work under that new live grant.
        let mut logical=q.clone();
        for field in ["continuation","resume","canonical","maximumSearchWork","lease","lease_epoch","generation"]{
            logical.as_object_mut().ok_or("E_TYPE: Character comparison request")?.remove(field);
        }
        let durable_context=operative::digest("task-character-graph-context",&json!({"owner":self.root,"ownerRevision":self.root_revision,
            "source":state,"request":logical}))?;
        let durable=self.mechanism_continuation(&json!({"action":"read","context":durable_context}),b)?;
        if durable["authenticated"]==true&&!durable["state"].is_null(){
            let stored=&durable["state"];
            let held=crate::native_program::value_bytes(stored,remaining,0)?;
            remaining=remaining.checked_sub(held.checked_mul(3).ok_or("E_LIMIT: restored graph work state")?).filter(|v|*v>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: graph recovery and matcher workspace")?;
            b.charge(held.div_ceil(16)+1,0)?;
            request=stored["request"].clone();request["resume"]=stored["resume"].clone();
            if let Some(work)=q.get("maximumSearchWork"){request["maximumSearchWork"]=work.clone();}
            authenticated=true;
        }else if let Some(token)=q["continuation"].as_str(){
            let continuations=self.continuations.lock().map_err(|_|"E_INTERNAL: graph continuation storage")?;
            let stored=continuations.get(token).ok_or("E_CONTEXT: graph continuation unavailable")?;
            if stored["scope"]!=scope{return Err("E_PERMISSION: graph continuation scope changed".into());}
            let held=crate::native_program::value_bytes(&stored["request"],remaining,0)?.checked_add(crate::native_program::value_bytes(&stored["resume"],remaining,0)?).ok_or("E_LIMIT: actual graph resume input")?;
            remaining=remaining.checked_sub(held.checked_mul(2).ok_or("E_LIMIT: graph resume projection")?).filter(|v|*v>=65536).ok_or("E_RESOURCE_EXHAUSTED: actual resumed input and matcher workspace")?;
            b.charge(held.div_ceil(16)+1,0)?;
            request=stored["request"].clone();request["resume"]=stored["resume"].clone();
            if let Some(work)=q.get("maximumSearchWork"){request["maximumSearchWork"]=work.clone();}
            authenticated=true;
        }else if q.get("canonical").is_some(){return Err("E_PERMISSION: canonical Character graph must come from the pinned file".into());}
        request["canonical"]=graph.clone();
        b.limits.memory_bytes=remaining;
        let result=crate::knowledge_native::character_graph_match_bounded(&state,&request,authenticated,b);
        b.limits.memory_bytes=maximum;let mut result=result?;
        if let Some(resume)=result.get("resume").filter(|value|!value.is_null()){
            if authenticated||request.get("resume").is_none_or(|value|value.is_null()){
                let result_bytes=crate::native_program::value_bytes(&result,maximum,0)?;
                let resume_bytes=crate::native_program::value_bytes(resume,maximum,0)?;
                let request_bytes=crate::native_program::value_bytes(&request,maximum,0)?;
                let peak=base.checked_add(result_bytes).and_then(|v|v.checked_add(resume_bytes.checked_mul(2)?)).and_then(|v|v.checked_add(request_bytes.checked_mul(2)?)).and_then(|v|v.checked_add(16384)).ok_or("E_LIMIT: graph continuation retention")?;
                if peak>maximum{return Err("E_RESOURCE_EXHAUSTED: complete graph result and continuation must coexist".into());}
                b.charge(peak.div_ceil(16)+1,0)?;
                request.as_object_mut().ok_or("E_TYPE: graph request")?.remove("resume");
                request.as_object_mut().ok_or("E_TYPE: graph request")?.remove("continuation");
                // Canonical data is re-read from the exact selected owner at
                // every resume. It is not duplicated as receiver knowledge.
                request.as_object_mut().ok_or("E_TYPE: graph request")?.remove("canonical");
                if durable["authenticated"]==true{
                    self.mechanism_continuation(&json!({"action":"retain","context":durable_context,"state":{"request":request,"resume":resume}}),b)?;
                    result["continuation"]=json!(durable_context);
                    result["continuationRetention"]=json!("authenticated task checkpoint under renewed live source authorization");
                    b.output(&result)?;return Ok(result);
                }
                let retained=json!({"scope":scope,"namespace":snapshot.namespace(),"revision":snapshot.revision(),"request":request,"resume":resume});
                let extent=crate::native_program::value_bytes(&retained,maximum,0)?;
                let token=operative::digest("host-retained-graph-frontier",&retained)?;
                let mut continuations=self.continuations.lock().map_err(|_|"E_INTERNAL: graph continuation storage")?;
                let mut held=extent.checked_add(2048).ok_or("E_LIMIT: graph continuation map")?;
                for(key,value)in continuations.iter(){if key!=&token&&(!authenticated||q["continuation"].as_str()!=Some(key.as_str())){
                    held=held.checked_add(crate::native_program::value_bytes(value,maximum,0)?).and_then(|v|v.checked_add(key.capacity()as u64+256)).ok_or("E_LIMIT: actual retained graph frontier")?;
                }}
                // Existing retained state was already subtracted at the host
                // boundary. This additional cap also protects recursive file
                // calls that share the same continuation registry.
                if held.checked_add(peak).is_none_or(|v|v>maximum){return Err("E_RESOURCE_EXHAUSTED: shared graph continuation registry and live return".into());}
                if authenticated{if let Some(previous)=q["continuation"].as_str(){continuations.remove(previous);}}
                continuations.insert(token.clone(),retained);result["continuation"]=json!(token);
                result["continuationRetention"]=json!("this session under the exact source lease and revision");
            }
        }else if durable["authenticated"]==true{
            self.mechanism_continuation(&json!({"action":"retain","context":durable_context,"state":Value::Null}),b)?;
        }else if authenticated{
            if let Some(previous)=q["continuation"].as_str(){self.continuations.lock().map_err(|_|"E_INTERNAL: graph continuation release")?.remove(previous);}
        }
        b.output(&result)?;Ok(result)
    }
}
