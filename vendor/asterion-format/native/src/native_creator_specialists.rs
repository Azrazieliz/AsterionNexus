//! Source-scoped original Character specialist orchestration. The owner
//! grants actual operations and semantic input bindings; the native E09
//! constructor consumes their executed output through its existing operative
//! fit bindings. Optional clipped specialists are not replacement E09 engines.
//! No specialist is allowed to create canonical identity or approve a file.
use super::*;

fn actual_original(state:&Value)->Result<Option<&Value>>{
    let mut rows=state["sourceEvidence"].as_array().into_iter().flatten()
        .filter(|row|row["epistemic"]=="retained-original-native-construction");
    let first=rows.next();
    if rows.next().is_some(){return Err("E_EVIDENCE: original specialist work requires one exact retained source".into());}
    Ok(first)
}
fn local_id(v:&Value,key:&str)->Result<String>{
    let id=operative::field(v,key)?;
    if id.is_empty()||id.len()>128||id.chars().any(|c|c.is_control())||id.contains('/'){
        return Err("E_TYPE: bounded specialist route identity".into());
    }
    Ok(id.into())
}
fn pointer<'a>(value:&'a Value,path:&str)->Result<&'a Value>{
    if path.len()>4096||!path.starts_with('/'){return Err("E_SCOPE: exact specialist native pointer".into());}
    value.pointer(path).filter(|v|!v.is_null()).ok_or_else(||"E_EVIDENCE: applicable specialist input or result is unavailable".into())
}
fn native_fragment(path:&str)->bool{
    path=="/candidate/native"||path.starts_with("/candidate/native/")||path.starts_with("/realization/result/objects/")
}
fn safe_native(value:&Value,b:&mut Budget<'_>,depth:u32)->Result<()>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(64){return Err("E_RESOURCE_EXHAUSTED: specialist native output structure".into());}
    match value{
        Value::Object(m)=>{
            if ["claimsCanonicalTruth","canonicalWrite","canonical_write","independentlyAccepted","receiverModified","receiverAdaptation"]
                .iter().any(|key|m.get(*key)==Some(&Value::Bool(true))){
                return Err("E_AUTHORITY: specialist construction cannot claim canonical truth, mutate receiver or approve itself".into());
            }
            if m.contains_key("lease")&&m.contains_key("namespace")&&m.contains_key("revision")&&m.contains_key("object"){
                return Err("E_PENDING: foreign resource requires an actual portable resource transfer, not an inline specialist handle".into());
            }
            for child in m.values(){safe_native(child,b,depth+1)?;}
        },
        Value::Array(rows)=>for row in rows{safe_native(row,b,depth+1)?;},
        _=>{}
    }
    Ok(())
}
fn resource_paths(route:&Value)->Result<Vec<(String,String,u64)>>{
    let Some(bindings)=route.get("resourceBindings")else{return Ok(Vec::new());};
    let bindings=bindings.as_array().filter(|v|v.len()<=32).ok_or("E_RESOURCE: specialist resource bindings")?;
    let mut result:Vec<(String,String,u64)>=Vec::new();
    for row in bindings{
        let path=operative::field(row,"pointer")?;
        let mime=operative::field(row,"mime")?;
        let maximum=row["maximumBytes"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: specialist resource extent grant")?;
        if row.as_object().is_none_or(|m|m.len()!=3)||path.len()>4096||(!path.is_empty()&&!path.starts_with('/'))||
            mime.is_empty()||mime.len()>256||result.iter().any(|(p,_,_)|p==path||p.is_empty()||path.is_empty()||
                path.strip_prefix(p.as_str()).is_some_and(|s|s.starts_with('/'))||
                p.strip_prefix(path).is_some_and(|s|s.starts_with('/'))){
            return Err("E_SCOPE: specialist resource pointers must be exact and disjoint".into());
        }
        result.push((path.to_owned(),mime.to_owned(),maximum));
    }
    Ok(result)
}
fn contains_exact(value:&Value,wanted:&Value,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(64){return Err("E_RESOURCE_EXHAUSTED: specialist operative resource reachability".into());}
    if value==wanted{return Ok(true);}
    match value{
        Value::Array(rows)=>for row in rows{if contains_exact(row,wanted,b,depth+1)?{return Ok(true);}},
        Value::Object(rows)=>for row in rows.values(){if contains_exact(row,wanted,b,depth+1)?{return Ok(true);}},
        _=>{},
    }
    Ok(false)
}
fn applicable(route:&Value,inventory:&Value,b:&mut Budget<'_>)->Result<bool>{
    let roles=route["sourceRoles"].as_array().filter(|v|!v.is_empty()&&v.len()<=16)
        .ok_or("E_SCOPE: actual original specialist applicability roles")?;
    let rows=inventory["rows"].as_array().ok_or("E_EVIDENCE: actual retained native source inventory")?;
    for role in roles{
        let role=role.as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: original specialist source role")?;
        b.charge(rows.len()as u64,0)?;
        if !rows.iter().any(|r|r["role"]==role&&r["contextEligible"]==false){return Ok(false);}
    }
    Ok(true)
}
// Validate the whole original-source route graph before a provider runs.
// Literal operating controls are allowed, but every route must actually
// consume original evidence or the output of an earlier source-bound route.
fn route_input_roles(route:&Value,prior:&BTreeSet<String>)->Result<BTreeSet<String>>{
    let literal=route["inputs"].as_object().ok_or("E_TYPE: specialist literal inputs")?;
    let bindings=route["bindings"].as_object().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: original specialist must consume actual original or prior source-bound result")?;
    let mut ports=literal.keys().cloned().collect::<BTreeSet<_>>();
    for (name,binding) in bindings{
        if !ports.insert(name.clone())||binding.as_object().is_none_or(|m|m.len()!=2){
            return Err("E_SCOPE: exact disjoint specialist input ports".into());
        }
        let source=operative::field(binding,"source")?;
        match source{
            "original-resource"=>{operative::field(binding,"artifact")?;},
            "original"=>{let path=operative::field(binding,"pointer")?;if !native_fragment(path){return Err("E_SCOPE: specialist must receive actual original native fragments".into());}},
            _=>{
                if !prior.contains(source){return Err("E_SCOPE: specialist dependency must be an earlier applicable source-bound route".into());}
                let path=operative::field(binding,"pointer")?;
                if !path.starts_with('/')||path.len()>4096{return Err("E_SCOPE: exact prior specialist output pointer".into());}
            }
        }
    }
    Ok(ports)
}
fn select_input(binding:&Value,original:&Value,steps:&Value,media:&Value)->Result<Value>{
    if binding.as_object().is_none_or(|m|m.len()!=2){return Err("E_SCOPE: exact source or prior specialist result binding".into());}
    if binding["source"]=="original-resource"{
        let artifact=operative::field(binding,"artifact")?;
        return media.get(artifact).cloned().ok_or_else(||"E_EVIDENCE: specialist original artifact outside exact provider grant".into());
    }
    let path=operative::field(binding,"pointer")?;
    if binding["source"]=="original"{
        if !native_fragment(path){return Err("E_SCOPE: specialist must receive actual native original fragments".into());}
        return Ok(pointer(&original["native"],path)?.clone());
    }
    let prior=operative::field(binding,"source")?;
    let step=steps.get(prior).filter(|v|v["state"]=="constructed").ok_or("E_PENDING: specialist dependency has no actual completed construction")?;
    Ok(pointer(&step["value"],path)?.clone())
}

impl NativeSession{
    /// The private transport package is signed by the opening owner, but
    /// that does not make all of its contents visible to any specialist.
    /// Create a separate root query lease for each exact authorized provider
    /// revision, selecting only the named immutable source artifacts.
    pub(super) fn creator_specialist_media(&self,configuration:&Value,state:&Value,media:&Value,b:&mut Budget<'_>)->Result<Value>{
        use ed25519_dalek::Signer;
        let Some(original)=actual_original(state)?else{return Ok(json!({}));};
        if configuration["originalSpecialistGrant"]!=true||state["request"]["derivative"]!="K01"||state["request"]["mode"]!="original"{
            return Err("E_PERMISSION: specialist original media requires exact owner-granted Character construction".into());
        }
        let root=operative::field(original,"root")?;
        let grant=configuration["evidence"].as_object().ok_or("E_SCOPE: original source grant")?.values()
            .find(|v|v["kind"]=="retained-methodology-candidate"&&v["digest"]==root)
            .ok_or("E_PERMISSION: exact original media grant absent")?;
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let not_before=grant["notBefore"].as_u64().filter(|n|*n<=now).ok_or("E_PERMISSION: original media grant not current")?;
        let expires=grant["expires"].as_u64().filter(|n|*n>now).ok_or("E_PERMISSION: original media grant expired")?;
        if grant["purposes"].as_array().is_none_or(|a|!a.iter().any(|v|v=="construct_owned_file")){
            return Err("E_PERMISSION: original media cannot be used for construction".into());
        }
        let routes=configuration["originalSpecialists"].as_array().filter(|a|!a.is_empty()&&a.len()<=256).ok_or("E_RESOURCE: original specialist routes")?;
        let inventory=super::verify::original_inventory(&original["native"],b)?;
        let mut grants:BTreeMap<(String,String,String,String),BTreeMap<String,Value>>=BTreeMap::new();
        let mut route_keys:BTreeMap<String,((String,String,String,String),BTreeSet<String>)>=BTreeMap::new();
        for route in routes{
            b.branch()?;
            if !applicable(route,&inventory,b)?{continue;}
            let provider=&route["provider"];let recipient=operative::field(provider,"namespace")?.to_owned();
            let revision=operative::field(provider,"revision")?.to_owned();
            let reader=self.source_at(&recipient,&revision)?;
            if reader.authority()!=AuthorityState::Authorized||!reader.manifest().manifest.exports.contains_key(operative::field(provider,"operation")?){
                return Err("E_AUTHORITY: specialist original media provider must be a pinned authorized export".into());
            }
            let mut selected=BTreeSet::new();let mut scope=None;
            for binding in route["bindings"].as_object().ok_or("E_TYPE: specialist input bindings")?.values(){
                if binding["source"]!="original-resource"{continue;}
                let artifact=operative::field(binding,"artifact")?;
                let asset=media.get(format!("retained-methodology:{root}/{artifact}")).ok_or("E_EVIDENCE: actual selected original artifact absent")?;
                if asset["evidence"]!=json!([root])||asset["lineage"]["sourceArtifact"]!=artifact||asset["claimsCanonicalTruth"]!=false{
                    return Err("E_SCOPE: specialist media cannot substitute another source".into());
                }
                let handle=&asset["resource"];
                let owner=operative::field(handle,"namespace")?.to_owned();
                let input_revision=operative::field(handle,"revision")?.to_owned();
                let index=(recipient.clone(),revision.clone(),owner,input_revision);
                if scope.as_ref().is_some_and(|p|p!=&index){return Err("E_SCOPE: route crosses retained source packages".into());}
                scope=Some(index.clone());
                selected.insert(artifact.to_owned());grants.entry(index).or_default().insert(artifact.to_owned(),handle.clone());
            }
            if let Some(scope)=scope{
                if route_keys.insert(local_id(route,"id")?,(scope,selected)).is_some(){return Err("E_SCOPE: duplicate original specialist route".into());}
            }
        }
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: selected original private media signer")?;
        let mut handles=BTreeMap::new();let mut policies=Vec::new();
        for(index,artifacts)in grants{
            b.branch()?;
            let(recipient,revision,owner,input_revision)=&index;
            if recipient==self.source.namespace()&&revision==self.source.revision(){
                handles.insert(index,artifacts);continue;
            }
            let private=self.source_at(owner,input_revision)?;
            let metadata=projection(&private.manifest().manifest.discovery)?;
            if private.authority()!=AuthorityState::Authorized||metadata["retainedMethodologyInput"]["sourceRoot"]!=root||
                metadata["retainedMethodologyInput"]["creator"]!=self.source.namespace(){
                return Err("E_AUTHORITY: specialist original media must be the authenticated private retained package".into());
            }
            let selectors=artifacts.values().map(|handle|Ok(operative::leases::Selector{
                object:operative::field(handle,"object")?.to_owned(),path:String::new()})).collect::<Result<Vec<_>>>()?;
            let lease_id=operative::digest("native-original-specialist-resource-lease",&json!({"source":root,"request":state["requestDigest"],
                "recipient":recipient,"revision":revision,"owner":owner,"inputRevision":input_revision,"artifacts":artifacts.keys().collect::<Vec<_>>(),
                "notBefore":not_before,"expires":expires}))?;
            let lease=operative::leases::Lease{id:format!("original-specialist-{lease_id}"),namespace:owner.clone(),revision:input_revision.clone(),
                caller:recipient.clone(),purpose:"exact selected original artifact for owner-granted Character specialist construction".into(),
                operations:BTreeSet::from(["query".into()]),selectors,effects:BTreeSet::new(),not_before,expires,cost:u64::MAX,
                retention:BTreeSet::from(["local".into(),"export".into()]),delegate:false,epoch:0,parent:None,issuer:owner.clone()};
            let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
            let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())});
            let generation={let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: original specialist lease book")?;
                b.charge(6_400_000,0)?;
                book.admit(lease.clone(),&proof,|body,proof|verify_statement(&self.trust,owner,"lease-authority",body,proof))?;
                book.authorize(&lease.id,recipient,"query",now)?;book.generation()};
            let scoped=artifacts.into_iter().map(|(artifact,mut handle)|{
                handle["lease"]=json!(lease.id);handle["lease_epoch"]=json!(lease.epoch);handle["generation"]=json!(generation);(artifact,handle)
            }).collect::<BTreeMap<_,_>>();
            let policy=json!({"title":"Exact selected original specialist media","purpose":lease.purpose,"activeLease":lease.id,
                "leases":[{"lease":lease,"proof":proof}],"bindings":{}});
            policies.push((index.clone(),policy));handles.insert(index,scoped);
        }
        let mut catalog=serde_json::Map::new();
        for(id,(scope,selected))in route_keys{
            let scoped=handles.get(&scope).ok_or("E_INVARIANT: specialist media scope missing")?;
            let mut assets=serde_json::Map::new();
            for artifact in selected{assets.insert(artifact.clone(),scoped.get(&artifact).ok_or("E_INVARIANT: specialist artifact missing")?.clone());}
            catalog.insert(id,Value::Object(assets));
        }
        // Meter the entire installed policy and capability set; a large
        // route catalog must not create unbounded resident session state.
        let result=Value::Object(catalog);
        let mut extent=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?;
        for(_,policy)in &policies{extent=extent.checked_add(crate::native_program::value_bytes(policy,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: specialist media capability extent")?;}
        if extent>b.limits.memory_bytes/8||extent>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: exact specialist media authority table".into());}
        let mut clips=self.clips.lock().map_err(|_|"E_INTERNAL: original specialist clips")?;
        for(index,policy)in policies{clips.insert(index,policy);}
        Ok(result)
    }

    /// One applicable provider activation per durable step. Reopening checks
    /// the identical owner catalog, source root, ordered frontier and actual
    /// retention grants. Explicit typed input/output maps belong to the
    /// opening owner; no heuristic conversions are invented by the host.
    pub(super) fn creator_original_specialists(&self,work:&Work,configuration:&Value,state:&mut Value,media:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<bool>{
        let Some(original)=actual_original(state)?else{return Ok(true);};
        let Some(catalog)=configuration.get("originalSpecialists")else{return Ok(true);};
        if configuration["originalSpecialistGrant"]!=true||state["request"]["derivative"]!="K01"||state["request"]["mode"]!="original"{
            return Err("E_PERMISSION: separately owner-granted original Character specialist work required".into());
        }
        let routes=catalog.as_array().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_RESOURCE: original specialist frontier")?;
        let source_root=operative::field(original,"root")?.to_owned();
        if operative::digest("native-retained-methodology-candidate",&original["native"])?!=source_root{
            return Err("E_INTEGRITY: original native source changed".into());
        }
        let scope=operative::digest("native-original-specialist-catalog",&json!({"source":source_root,"routes":catalog,
            "request":state["requestDigest"],"reviewPlan":state["planDigest"]}))?;
        let inventory=super::verify::original_inventory(&original["native"],b)?;
        let mut ids=BTreeSet::new();
        let mut applicable_ids=BTreeSet::new();
        for route in routes{
            b.branch()?;
            let id=local_id(route,"id")?;
            if matches!(id.as_str(),"original"|"original-resource")||!ids.insert(id.clone())||route.as_object().is_none_or(|m|m.keys().any(|k|
                !matches!(k.as_str(),"id"|"sourceRoles"|"provider"|"inputs"|"bindings"|"resultPointer"|"seed"|"resourceBindings"|"expectedContract"))){
                return Err("E_SCOPE: unique exact original specialist route".into());
            }
            let provider=&route["provider"];
            if provider.as_object().is_none_or(|m|m.len()!=3)||route.get("seed").is_none()||
                !route["inputs"].is_object()||!route["bindings"].is_object(){
                return Err("E_SCOPE: pinned specialist operation, input bindings and seed required".into());
            }
            NamespaceId::from_str(operative::field(provider,"namespace")?)?;
            Digest::from_str(operative::field(provider,"revision")?)?;
            operative::field(provider,"operation")?;
            operative::field(route,"resultPointer")?;
            resource_paths(route)?;
            if let Some(expected)=route.get("expectedContract"){Digest::from_str(expected.as_str().ok_or("E_TYPE: specialist contract fingerprint")?)?;}
            if applicable(route,&inventory,b)?{
                let ports=route_input_roles(route,&applicable_ids)?;
                let snapshot=PackageSnapshot::new(self.source_at(operative::field(provider,"namespace")?,operative::field(provider,"revision")?)?);
                if snapshot.reader.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: specialist provider must have actual authorized signed source".into());}
                let export=snapshot.reader.manifest().manifest.exports.get(operative::field(provider,"operation")?).ok_or("E_UNAVAILABLE: pinned specialist operation is not exported")?;
                let mechanism=snapshot.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: pinned specialist mechanism")?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
                let result_port=operative::field(route,"resultPointer")?.strip_prefix('/').and_then(|s|s.split('/').next()).ok_or("E_SCOPE: specialist result port")?.replace("~1","/").replace("~0","~");
                if export.object.namespace.to_string()!=snapshot.namespace()||!contract.effects.is_empty()||
                    !contract.outputs.contains_key(&result_port)||ports!=contract.inputs.keys().cloned().collect::<BTreeSet<_>>(){
                    return Err("E_INCOMPATIBLE: source-bound specialist requires exact owned input/output contract before activation".into());
                }
                let actual=contract.fingerprint()?;
                if route.get("expectedContract").is_some_and(|pin|pin.as_str()!=Some(actual.as_str())){
                    return Err("E_STALE: original specialist contract changed since route approval".into());
                }
                applicable_ids.insert(id);
            }
        }
        if state["originalSpecialistWork"].is_null(){
            state["originalSpecialistWork"]=json!({"schema":"asterion.native-original-specialist-work/1",
                "sourceRoot":source_root,"scope":scope,"next":0,"steps":{},"complete":false});
            return Ok(false);
        }
        let progress=&state["originalSpecialistWork"];
        if progress["schema"]!="asterion.native-original-specialist-work/1"||progress["scope"]!=scope||progress["sourceRoot"]!=source_root{
            return Err("E_REBASE_REQUIRED: original specialist source or opening provider catalog changed".into());
        }
        let cursor=usize::try_from(progress["next"].as_u64().ok_or("E_INTEGRITY: specialist cursor")?)?;
        let steps=progress["steps"].as_object().ok_or("E_INTEGRITY: specialist result frontier")?;
        if cursor>routes.len()||steps.len()!=cursor||progress["complete"]!=(cursor==routes.len()){
            return Err("E_INTEGRITY: original specialist ordered continuation".into());
        }
        for route in &routes[..cursor]{
            let id=local_id(route,"id")?;
            let step=steps.get(&id).ok_or("E_INTEGRITY: specialist step absent")?;
            if step["routeDigest"]!=operative::digest("native-original-specialist-route",route)?{
                return Err("E_INTEGRITY: retained specialist operation or input scope changed".into());
            }
            if step["state"]=="constructed"{
                if step["receipt"].is_null()||step["valueDigest"]!=operative::digest("native-original-specialist-value",&step["value"])?{
                    return Err("E_INTEGRITY: retained actual specialist result changed".into());
                }
                self.check_output_retention(&step["dependencies"],"export",cancel)?;
                self.check_specialist_resources(work,step,b,cancel)?;
            }else if step["state"]!="not-applicable"{return Err("E_INTEGRITY: specialist continuation state".into());}
        }
        if cursor==routes.len(){return Ok(true);}
        let route=&routes[cursor];let id=local_id(route,"id")?;
        let route_digest=operative::digest("native-original-specialist-route",route)?;
        let next=if !applicable(route,&inventory,b)?{
            json!({"state":"not-applicable","routeDigest":route_digest})
        }else{
            let mut inputs=route["inputs"].clone();
            for(role,binding)in route["bindings"].as_object().unwrap(){
                b.branch()?;
                if inputs.get(role).is_some(){return Err("E_SCOPE: specialist input cannot have both literal and native source binding".into());}
                inputs[role]=select_input(binding,original,&progress["steps"],&media[&id])?;
            }
            let provider=&route["provider"];
            // Read the actual pinned provider's exported contract; a catalog
            // string cannot substitute a real specialist or grant mutation.
            let snapshot=PackageSnapshot::new(self.source_at(operative::field(provider,"namespace")?,operative::field(provider,"revision")?)?);
            if snapshot.reader.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: specialist provider must have actual authorized signed source".into());}
            let export=snapshot.reader.manifest().manifest.exports.get(operative::field(provider,"operation")?)
                .ok_or("E_UNAVAILABLE: pinned specialist operation is not exported")?;
            let mechanism=snapshot.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: pinned specialist mechanism")?;
            let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
            let result_path=operative::field(route,"resultPointer")?;
            let result_port=result_path.strip_prefix('/').and_then(|s|s.split('/').next()).ok_or("E_SCOPE: specialist result port")?
                .replace("~1","/").replace("~0","~");
            if export.object.namespace.to_string()!=snapshot.namespace()||!contract.effects.is_empty()||
                !contract.outputs.contains_key(&result_port)||
                inputs.as_object().is_none_or(|m|m.keys().any(|name|!contract.inputs.contains_key(name))){
                return Err("E_PERMISSION: specialist requires an actual pure owned export and declared input/output ports".into());
            }
            let contract_digest=contract.fingerprint()?;
            if route.get("expectedContract").is_some_and(|pin|pin.as_str()!=Some(contract_digest.as_str())){
                return Err("E_STALE: original specialist contract changed since route approval".into());
            }
            let extent=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?;
            if extent>configuration["maximumEvidenceBytes"].as_u64().unwrap_or(0){
                return Err("E_RESOURCE_EXHAUSTED: exact specialist input extent".into());
            }
            let _reservation=self.reserve_external(extent.checked_mul(2).ok_or("E_LIMIT: specialist inputs")?)?;
            let mut invocation=provider.clone();invocation["inputs"]=inputs.clone();invocation["seed"]=route["seed"].clone();
            let limits=call_limits(configuration,b,self.available_memory()?)?;
            let mut local=Budget::new(limits,cancel);
            let actual=self.invoke_metered(&invocation,&mut local,cancel.clone());
            if actual.is_err(){
                local.work=local.limits.work;local.read_bytes=local.limits.read_bytes;
                local.output_bytes=local.limits.output_bytes;local.branches=local.limits.branches;
            }
            settle(&local,b)?;
            let actual=actual?;
            self.check_output_retention(&actual["dependencies"],"export",cancel)?;
            let raw=pointer(&actual["result"],operative::field(route,"resultPointer")?)?;
            let mut value=raw.clone();
            let (resources,spans)=self.capture_specialist_resources(work,configuration,route,&actual,&mut value,b,cancel)?;
            safe_native(&value,b,0)?;
            if actual["receipt"].is_null(){return Err("E_INTEGRITY: original specialist actual execution receipt absent".into());}
            let extent=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
            if extent>configuration["maximumEvidenceBytes"].as_u64().unwrap_or(0)||extent>b.limits.memory_bytes/8{
                return Err("E_RESOURCE_EXHAUSTED: actual specialist native result extent".into());
            }
            json!({"state":"constructed","routeDigest":route_digest,"provider":provider,"receipt":actual["receipt"],
                "dependencies":actual["dependencies"],"sourceRoot":source_root,
                "inputsDigest":operative::digest("native-original-specialist-input",&inputs)?,
                "resultPointer":route["resultPointer"],"contractDigest":contract_digest,"rawResultDigest":operative::digest("native-specialist-raw-result",raw)?,
                "value":value,"resources":resources,"spans":spans,
                "valueDigest":operative::digest("native-original-specialist-value",&value)?,
                "epistemic":"native-specialist-construction-from-retained-original","independentlyAccepted":false})
        };
        let accumulated=crate::native_program::value_bytes(&state["originalSpecialistWork"],b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&next,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: retained original specialist frontier")?;
        if accumulated>configuration["maximumEvidenceBytes"].as_u64().unwrap_or(0)||accumulated>b.limits.memory_bytes/8{
            return Err("E_RESOURCE_EXHAUSTED: aggregate original specialist result frontier".into());
        }
        let progress=&mut state["originalSpecialistWork"];
        progress["steps"].as_object_mut().ok_or("E_INTEGRITY: actual specialist results")?.insert(id,next);
        progress["next"]=json!(cursor+1);progress["complete"]=json!(cursor+1==routes.len());
        Ok(false)
    }

    fn specialist_resource_info(&self,handle:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if handle.as_object().is_none_or(|m|m.keys().any(|k|!matches!(k.as_str(),"namespace"|"revision"|"object"|"lease"|"lease_epoch"|"generation"|"selector"|"native_type"))){
            return Err("E_TYPE: exact specialist resource handle required".into());
        }
        if handle.get("selector").is_some_and(|s|s.as_str()!=Some("")){return Err("E_SCOPE: portable resource transfer requires the entire actual resource".into());}
        let namespace=operative::field(handle,"namespace")?;
        NamespaceId::from_str(namespace)?;
        Digest::from_str(operative::field(handle,"revision")?)?;
        let object=SemanticId::from_str(operative::field(handle,"object")?)?;
        if object.namespace.to_string()!=namespace{return Err("E_SCOPE: resource object owner".into());}
        let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("resourceInfo");query["retention"]=json!("export");
        let answer=self.query_metered(&query,b,cancel.clone())?;
        if answer["namespace"]!=handle["namespace"]||answer["revision"]!=handle["revision"]{return Err("E_STALE: specialist resource pin".into());}
        let info=&answer["info"];let bytes=info["size"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: specialist resource bytes")?;
        Digest::from_str(operative::field(info,"sha256")?)?;
        let refs=info["chunks"].as_array().filter(|r|!r.is_empty()&&r.len()<=65536)
            .ok_or("E_PENDING: specialist output must expose persistent native byte chunks")?;
        let mut total=0u64;
        for r in refs{
            b.charge(1,0)?;
            Digest::from_str(operative::field(r,"chunk")?)?;
            if r["kind"]!=ChunkKind::NATIVE.0{return Err("E_TYPE: specialist resource chunk kind".into());}
            total=total.checked_add(r["bytes"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: specialist chunk extent")?).ok_or("E_LIMIT: specialist bytes")?;
        }
        if total!=bytes{return Err("E_INTEGRITY: specialist resource descriptor does not cover its actual bytes".into());}
        Ok(json!({"mime":operative::field(info,"mime")?,"size":bytes,"bytes":bytes,"sha256":info["sha256"],"chunks":refs}))
    }

    fn capture_specialist_resources(&self,work:&Work,configuration:&Value,route:&Value,actual:&Value,value:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,Value)>{
        let bindings=resource_paths(route)?;let mut resources=Vec::new();let mut transfers=Vec::new();let mut admitted=serde_json::Map::new();let mut spans=BTreeMap::<String,Value>::new();let mut total=0u64;
        let maximum=configuration["maximumEvidenceBytes"].as_u64().ok_or("E_RESOURCE: specialist byte grant")?;
        for(path,mime,cap)in bindings{
            b.branch()?;
            let selected=value.pointer(&path).ok_or("E_EVIDENCE: specialist declared resource is absent")?;
            // Actual production providers return raw artifacts in their
            // invocation envelope, not in the persistent resource index.
            let observed=actual["result"]["artifacts"].as_array().into_iter().flatten().filter(|artifact|
                *artifact==selected||selected.as_object().is_some_and(|m|m.len()==3)&&
                selected["namespace"]==route["provider"]["namespace"]&&selected["revision"]==route["provider"]["revision"]&&
                selected["object"].is_string()&&selected["object"]==artifact["id"]).collect::<Vec<_>>();
            if observed.len()>1{return Err("E_INTEGRITY: ambiguous actual specialist artifact identity".into());}
            let (handle,descriptor,origin,receipt)=if let Some(artifact)=observed.first(){
                if actual["namespace"]!=route["provider"]["namespace"]||actual["revision"]!=route["provider"]["revision"]||
                    actual["receipt"].is_null()||artifact["mime"]!=mime{
                    return Err("E_INTEGRITY: specialist artifact production authority or MIME differs".into());
                }
                let object=SemanticId::from_str(operative::field(artifact,"id")?)?;
                if object.namespace.to_string()!=operative::field(&route["provider"],"namespace")?{
                    return Err("E_AUTHORITY: specialist artifact does not belong to actual producer".into());
                }
                let (descriptor,produced_spans)=self.stage_specialist_artifact(work,artifact,cap.min(maximum.saturating_sub(total)),b,cancel)?;
                for span in produced_spans.as_array().ok_or("E_INVARIANT: actual specialist artifact spans")?{
                    let pin=operative::field(&span["acquisitionCandidateSpan"],"nativeDigest")?.to_owned();
                    if let Some(old)=spans.insert(pin,span.clone()){if old!=*span{return Err("E_INTEGRITY: conflicting specialist artifact span".into());}}
                }
                (json!({"namespace":route["provider"]["namespace"],"revision":route["provider"]["revision"],"object":object.to_string()}),
                    descriptor,"observed-production",json!(operative::digest("native-specialist-production-receipt",&actual["receipt"])?))
            }else{
                let handle=selected.clone();
                let descriptor=self.specialist_resource_info(&handle,b,cancel)?;
                let name=format!("original-specialist/{}/{}",local_id(route,"id")?,resources.len());
                let transfer=json!({"name":name,"resource":handle,"descriptor":descriptor,"origin":"original-specialist","state":"observed-resource",
                    "lineage":{"provider":route["provider"],"resultPointer":route["resultPointer"],"resourcePointer":path}});
                admitted.insert(name,transfer.clone());transfers.push(transfer);
                (handle,descriptor,"persistent-resource",Value::Null)
            };
            let size=descriptor["bytes"].as_u64().ok_or("E_RESOURCE: specialist resource size")?;
            total=total.checked_add(size).filter(|v|*v<=maximum).ok_or("E_RESOURCE_EXHAUSTED: specialist portable resource extent")?;
            if descriptor["mime"]!=mime||size>cap{return Err("E_SCOPE: specialist resource MIME or extent outside grant".into());}
            *value.pointer_mut(&path).ok_or("E_INVARIANT: specialist resource pointer")?=descriptor.clone();
            resources.push(json!({"pointer":path,"handle":handle,"descriptor":descriptor,"origin":origin,"receiptDigest":receipt}));
        }
        let mut staging=json!({"assetTransfers":transfers,"chunks":[]});
        self.copy_corpus_assets(work,&mut staging,&Value::Object(admitted),b,cancel)?;
        for span in staging["chunks"].as_array().ok_or("E_INVARIANT: specialist persistent resource spans")?{
            let pin=operative::field(&span["acquisitionCandidateSpan"],"nativeDigest")?.to_owned();
            if let Some(old)=spans.insert(pin,span.clone()){if old!=*span{return Err("E_INTEGRITY: conflicting specialist resource span".into());}}
        }
        Ok((json!(resources),json!(spans.into_values().collect::<Vec<_>>())))
    }

    fn check_specialist_resources(&self,work:&Work,step:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        for resource in step["resources"].as_array().into_iter().flatten(){
            b.branch()?;
            if step["value"].pointer(operative::field(resource,"pointer")?)!=Some(&resource["descriptor"]){
                return Err("E_INTEGRITY: specialist retained resource descriptor changed".into());
            }
            if resource["origin"]=="observed-production"{
                if resource["handle"]["namespace"]!=step["provider"]["namespace"]||resource["handle"]["revision"]!=step["provider"]["revision"]||
                    resource["receiptDigest"]!=operative::digest("native-specialist-production-receipt",&step["receipt"])?||
                    self.source_at(operative::field(&step["provider"],"namespace")?,operative::field(&step["provider"],"revision")?)?.authority()!=AuthorityState::Authorized{
                    return Err("E_AUTHORITY: actual specialist production receipt or owner changed".into());
                }
            }else if self.specialist_resource_info(&resource["handle"],b,cancel)?!=resource["descriptor"]{
                return Err("E_STALE: specialist retained resource or export authority changed".into());
            }
            self.verify_specialist_artifact(work,&resource["descriptor"],&step["spans"],b)?;
        }
        Ok(())
    }

    /// Install only byte spans captured by the host from the actual specialist
    /// output, and only if the generated operative program references the
    /// same native resource. A provenance statement alone is insufficient.
    pub(super) fn creator_install_specialist_resources(&self,work:&Work,state:&Value,native:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let Some(steps)=state["originalSpecialistWork"]["steps"].as_object()else{return Ok(Value::Null);};
        let limit=b.limits.memory_bytes/16;let _retention=self.reserve_external(limit)?;
        let mut retained=0u64;let mut spans=BTreeMap::<String,Value>::new();let mut refs=BTreeMap::<String,Value>::new();
        let mut by_mechanism=BTreeMap::<String,BTreeMap<String,Value>>::new();
        for(id,step)in steps{
            if step["state"]!="constructed"{continue;}
            self.check_specialist_resources(work,step,b,cancel)?;
            let key=format!("original-specialist/{id}");
            for resource in step["resources"].as_array().into_iter().flatten(){
                let descriptor=&resource["descriptor"];
                let mut consumers=BTreeSet::<&str>::new();
                for usage in native["construction"]["reconstruction"]["uses"].as_array().into_iter().flatten(){
                    b.branch()?;
                    if !usage["fits"].as_array().is_some_and(|a|a.iter().any(|v|v==&key)){continue;}
                    let consumer=operative::field(usage,"mechanism")?;
                    let mechanism=&native["records"]["mechanisms"][consumer];
                    let program=operative::field(&mechanism["payload"],"program")?;
                    let record=native["records"]["objects"].get(program).ok_or("E_INCOMPLETE: actual specialist-bound program")?;
                    if contains_exact(&record["payload"],descriptor,b,0)?{consumers.insert(consumer);continue;}
                    // Native geometry/audio programs can instead access a
                    // local semantic resource record by its stable object ID.
                    for(object,row)in native["records"]["objects"].as_object().into_iter().flatten(){
                        b.charge(1,0)?;
                        let payload=&row["payload"];
                        if payload["size"]==descriptor["size"]&&payload["sha256"]==descriptor["sha256"]&&payload["chunks"]==descriptor["chunks"]&&
                            contains_exact(&record["payload"],&json!(object),b,0)?{consumers.insert(consumer);break;}
                    }
                }
                if consumers.is_empty(){return Err("E_INCOMPLETE: actual specialist resource is not consumed by an operative candidate program".into());}
                for r in descriptor["chunks"].as_array().ok_or("E_TYPE: specialist chunks")?{
                    let hash=operative::field(r,"chunk")?.to_owned();
                    let reference=ChunkRef{digest:Digest::from_str(&hash)?,kind:ChunkKind::NATIVE,raw_bytes:r["bytes"].as_u64().ok_or("E_TYPE: specialist span")?};
                    let value=projection(&reference.value())?;
                    if let Some(previous)=refs.get(&hash){
                        if previous!=&value{return Err("E_INTEGRITY: one specialist digest has incompatible resource extents".into());}
                    }else{refs.insert(hash.clone(),value.clone());}
                    for mechanism in &consumers{
                        b.charge(1,0)?;
                        let rows=by_mechanism.entry((*mechanism).to_owned()).or_default();
                        if !rows.contains_key(&hash){
                            // Include retained keys, map overhead and the
                            // eventual serializable projection together.
                            retained=retained.checked_add(crate::native_program::value_bytes(&value,limit,0)?+1024)
                                .filter(|bytes|*bytes<=limit).ok_or("E_RESOURCE_EXHAUSTED: exact specialist closure binding fanout")?;
                            rows.insert(hash.clone(),value.clone());
                        }
                    }
                }
            }
            for span in step["spans"].as_array().into_iter().flatten(){
                let pin=operative::field(&span["acquisitionCandidateSpan"],"nativeDigest")?.to_owned();
                if let Some(old)=spans.insert(pin,span.clone()){if old!=*span{return Err("E_INTEGRITY: conflicting specialist span".into());}}
            }
        }
        if refs.is_empty(){return Ok(Value::Null);}
        if refs.keys().ne(spans.keys()){return Err("E_INTEGRITY: specialist staged spans must cover the exact transferred closure".into());}
        let chunks=native["chunks"].as_array_mut().ok_or("E_TYPE: candidate native chunks")?;
        for(pin,span)in spans{
            if !chunks.iter().any(|v|v["acquisitionCandidateSpan"]["nativeDigest"]==pin){chunks.push(span);}
        }
        let roots=native["ownedRoots"].as_array_mut().ok_or("E_TYPE: candidate owned roots")?;
        for pin in refs.keys(){if !roots.contains(&json!(pin)){roots.push(json!(pin));}}
        // Keep physical ownership at file level. The trusted job records
        // which mechanisms actually consume each measured chunk, and the
        // writer joins this bounded map with each export's exact reachability.
        Ok(serde_json::to_value(by_mechanism)?)
    }

    /// The existing portable constructor's fit catalog is an explicit
    /// operative binding mechanism. Preserve specialty results as separate
    /// construction (not empirical recovery), and demand actual use through
    /// the existing reachable-mechanism consumption check.
    pub(super) fn creator_attach_specialists(&self,work:&Work,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let progress=&state["originalSpecialistWork"];
        if progress.is_null(){return Ok(());}
        if progress["complete"]!=true{return Err("E_PENDING: original specialist work is not complete".into());}
        let mut additions=BTreeMap::new();
        for(id,step)in progress["steps"].as_object().ok_or("E_INTEGRITY: specialist result catalog")?{
            if step["state"]!="constructed"{continue;}
            b.branch()?;
            self.check_output_retention(&step["dependencies"],"export",cancel)?;
            self.check_specialist_resources(work,step,b,cancel)?;
            let key=format!("original-specialist/{id}");
            additions.insert(key,json!({"schema":"asterion.native-fitted-knowledge/1","derivative":"K01",
                "kind":"original-specialist-construction","value":step["value"],"independentlyAccepted":false,
                "sourceScope":{"sourceRoots":[progress["sourceRoot"]],"epistemic":"constructed-not-observed",
                    "provider":step["provider"],"receipt":step["receipt"],"routeDigest":step["routeDigest"],
                    "inputsDigest":step["inputsDigest"],"valueDigest":step["valueDigest"],"contractDigest":step["contractDigest"],
                    "resourceEvidence":step["resources"].as_array().into_iter().flatten().map(|r|json!({"pointer":r["pointer"],"namespace":r["handle"]["namespace"],"revision":r["handle"]["revision"],"object":r["handle"]["object"],"descriptor":r["descriptor"]})).collect::<Vec<_>>()}}));
        }
        if additions.is_empty(){return Ok(());}
        let mut fit=state["fitting"].clone();
        if !fit.is_object()||fit.as_object().is_some_and(|m|m.is_empty()){
            fit=json!({"sourceRevision":self.source.revision(),"derivative":"K01","state":"native-original-specialist-construction",
                "evidence":state["sourceEvidence"].as_array().ok_or("E_EVIDENCE: actual original construction evidence")?
                    .iter().map(|r|r["root"].clone()).collect::<Vec<_>>(),
                "fittedKnowledge":{},"uncertainty":[],"canonicalWrite":false,"acquisitionPerformed":false});
        }
        let catalog=fit["fittedKnowledge"].as_object_mut().ok_or("E_TYPE: actual native fit catalog")?;
        for(key,value)in additions{
            if let Some(prior)=catalog.get(&key){
                if prior!=&value{return Err("E_INTEGRITY: specialist attempted to replace other actual fitted Knowledge".into());}
            }else{catalog.insert(key,value);}
        }
        state["fitting"]=fit;Ok(())
    }
}

#[cfg(test)]
mod future_original_specialist_scope{
    use super::*;
    #[test]fn original_route_preflight_rejects_literal_only_and_unbound_dependency(){
        let mut route=json!({"inputs":{"seed":1},"bindings":{}});
        assert!(route_input_roles(&route,&BTreeSet::new()).is_err());
        route["bindings"]=json!({"geometry":{"source":"geometry-route","pointer":"/asset"}});
        assert!(route_input_roles(&route,&BTreeSet::new()).is_err());
        assert_eq!(route_input_roles(&route,&BTreeSet::from(["geometry-route".to_owned()])).unwrap(),BTreeSet::from(["geometry".to_owned(),"seed".to_owned()]));
        route["inputs"]["geometry"]=json!("override");
        assert!(route_input_roles(&route,&BTreeSet::from(["geometry-route".to_owned()])).is_err());
    }
    #[test]fn specialist_input_cannot_select_non_native_source_or_unfinished_dependency(){
        let original=json!({"native":{"candidate":{"native":{"geometry":{"v":[1,2,3]}}},"metadata":{"forbidden":true}}});
        assert!(select_input(&json!({"source":"original","pointer":"/metadata"}) ,&original,&json!({}),&json!({})).is_err());
        assert_eq!(select_input(&json!({"source":"original","pointer":"/candidate/native/geometry"}) ,&original,&json!({}),&json!({})).unwrap(),json!({"v":[1,2,3]}));
        assert!(select_input(&json!({"source":"shape","pointer":"/vertices"}) ,&original,&json!({"shape":{"state":"not-applicable"}}),&json!({})).is_err());
    }
}
