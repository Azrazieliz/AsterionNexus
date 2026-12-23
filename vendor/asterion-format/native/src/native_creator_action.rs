//! Signed E09 human actions select semantic goals and already authorized
//! original sources. Host targets, keys and independent policy are never
//! editable form inputs or values passed into an owned file mechanism.
use super::*;

// The form exposes a scoped opaque alias and label only. Its exact durable
// acquisition job, source digest, objective and host paths stay private.
fn acquisition_choice_key(target:&str,key:&str)->Result<String>{
    operative::digest("native-creator-completed-acquisition-choice",&json!({"target":target,"key":key}))
}
fn validate_acquisition_choice(target:&Value,choice:&Value)->Result<()>{
    let identity=operative::field(choice,"identity")?;
    let objective=&choice["objective"];
    if identity.trim().is_empty()||target["canonicalIdentity"].as_str().is_some_and(|expected|expected!=identity)||
        objective["namespace"]!=target["namespace"]||objective["identity"]!=identity||
        !matches!(choice["mode"].as_str(),Some("original"|"reconstruction"))||
        operative::field(choice,"job")?.is_empty(){
        return Err("E_PERMISSION: completed acquisition does not bind this independent Creator target".into());
    }
    Digest::from_str(operative::field(choice,"requestDigest")?)?;
    Ok(())
}
fn require_completed_acquisition(choice:&Value,derivative:&str,target:&Value,actual:&Value)->Result<()>{
    if actual["candidateReady"]!=true||actual["phase"]!="complete"||actual["derivative"]!=derivative||
        actual["targetNamespace"]!=target["namespace"]||actual["job"]!=choice["job"]||
        actual["requestDigest"]!=choice["requestDigest"]||actual["identity"]!=choice["identity"]||actual["mode"]!=choice["mode"]||
        actual["constructionObjective"]!=choice["objective"]{
        return Err("E_STALE: selected acquisition is incomplete or differs from its frozen Creator handoff".into());
    }
    Ok(())
}

// Only host-enrolled routes are selectable. Route selection is not a
// capability to open any other Creator, source checkpoint or target file.
fn promotion_selection_equal(left:&Value,right:&Value)->bool{
    ["namespace","revision","task","checkpoint","stage","index"].iter().all(|key|left.get(*key).is_some_and(|value|right.get(*key)==Some(value)))
}
// A trusted opening host may grant a future selection within ONE signed
// Character Creation file. The UI supplies only the checkpoint selector;
// the digest and source envelope are rederived by that exact task owner.
fn promotion_template(template:&Value,selection:&Value)->bool{
    template.as_object().is_some_and(|fields|fields.len()==2)&&
        template["namespace"]==selection["namespace"]&&template["revision"]==selection["revision"]
}

impl NativeSession{
    pub(in crate::native_session) fn original_character(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))||
            self.source.reader.authority()!=AuthorityState::Authorized||q["namespace"]!=self.source.namespace()||
            q["revision"]!=self.source.revision()||q["expected"]!=self.source.revision(){
            return Err("E_PERMISSION: open the exact authorized original Methodology before promoting a retained candidate".into());
        }
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"namespace"|"revision"|"expected"|
            "selection"|"route"|"identity"|"clinicalStudy"|"consumerRevision"|"budget"))){
            return Err("E_PERMISSION: original promotion accepts only the selected construction and authorized destination".into());
        }
        let operation=operative::field(q,"operation")?;
        if !matches!(operation,"prepare"|"start"|"inspect"|"advance"|"cancel"|"preview"|"clinicalCandidateStudy"){
            return Err("E_OPERATION: original Character construction".into());
        }
        let clinical=operation=="clinicalCandidateStudy";
        if clinical {
            let study=q["clinicalStudy"].as_object().ok_or("E_PERMISSION: separately authorized private clinical study envelope")?;
            if study.len()!=2||!study.get("attachment").is_some_and(Value::is_object)||
                !study.get("seed").is_some_and(|seed|seed.as_i64().is_some()){
                return Err("E_PERMISSION: private clinical study accepts only the private owner clip and an exact seed".into());
            }
        }else if q.get("clinicalStudy").is_some(){
            return Err("E_PERMISSION: a private clinical cue cannot alter ordinary Character creation".into());
        }
        let selection=&q["selection"];
        if selection["namespace"]!=self.source.namespace()||selection["revision"]!=self.source.revision()||
            selection["task"].as_str().is_none_or(str::is_empty)||selection["checkpoint"].as_str().is_none_or(str::is_empty)||
            selection["stage"].as_u64().is_none()||selection["index"].as_u64().is_none(){
            return Err("E_SCOPE: exact selected retained Methodology candidate".into());
        }
        // The signed K02 purpose is inspected rather than inferring the
        // methodology from an output image or a host-supplied label alone.
        let export=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: original Methodology profile")?;
        let profile_id=export.object.to_string();
        let profile=self.source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: original Methodology profile record")?;
        if profile["payload"]["data"]["methodology"]["purpose"]["title"]!="Character Creation"{
            if operation=="prepare"{return Ok(json!({"available":false,"reason":"The selected Methodology is not Character Creation."}));}
            return Err("E_TYPE: Character promotion requires the actual Character Creation Methodology".into());
        }
        let Some(config)=self.task_runtime.as_ref().and_then(|host|host.get("originalCharacter")).filter(|v|v["grant"]==true)else{
            if operation=="prepare"{return Ok(json!({"available":false,"reason":"No independently authorized File Creator route for this result."}));}
            return Err("E_PERMISSION: original Character host handoff grant is absent".into());
        };
        let extent=crate::native_program::value_bytes(config,b.limits.memory_bytes,0)?;
        let _configuration=self.reserve_external(extent.checked_mul(2).ok_or("E_LIMIT: original Character routes")?)?;
        let config=config.clone();
        let routes=config["routes"].as_object().ok_or("E_TYPE: original Character route catalog")?;
        if routes.len()>256{return Err("E_RESOURCE: original Character route frontier".into());}
        let mut available=Vec::new();
        for(key,route)in routes{
            b.branch()?;
            let template=route["selectRetainedCandidate"]==true&&promotion_template(&route["selection"],selection)&&route["digest"].is_null();
            if !template&&!promotion_selection_equal(&route["selection"],selection){continue;}
            let creator=&route["creator"];
            let configuration=&creator["options"]["taskRuntime"]["creator"];
            let source_key=operative::field(route,"evidenceKey")?;
            let source=super::evidence::actual_source(configuration,source_key,self.now)?;
            let source_matches=if template{source["selectRetainedCandidate"]==true&&promotion_template(&source["selection"],selection)&&source["digest"].is_null()}else{promotion_selection_equal(&source["selection"],selection)&&source["digest"]==route["digest"]};
            let target_key=operative::field(route,"target")?;
            let target=configuration["targets"].get(target_key).ok_or("E_PERMISSION: exact original Character target grant")?;
            if configuration["retainedMethodologyGrant"]!=true||configuration["constructionGrant"]!=true||configuration["executionAuthorized"]!=true||
                source["kind"]!="retained-methodology-candidate"||source["methodologyKind"]!="Character Creation"||
                !source_matches||source["taskCaller"]!=self.caller||source["taskRuntime"]["journal"]!=self.task_runtime.as_ref().ok_or("E_AUTHORITY: retained source journal")?["journal"]||
                source["resource"]["object"]!=profile_id||source["resource"]["namespace"]!=self.source.namespace()||
                source["resource"]["revision"]!=self.source.revision()||source["sourceFile"]!=self.path.to_str().ok_or("E_PATH: exact source file")?||
                target["expectedRevision"].is_null()==false||target["reuseCandidate"].is_null()==false||
                target["derivatives"].as_array().is_none_or(|rows|!rows.iter().any(|row|row=="K01"))||
                (if clinical{configuration["privateClinicalStudyGrant"]!=true}else{target["publicationGrant"]!=true}){
                return Err("E_PERMISSION: original promotion route differs from its independent source or new target authority".into());
            }
            if !template{Digest::from_str(operative::field(route,"digest")?)?;}
            let identity=target["identity"].as_str().or_else(||target["canonicalIdentity"].as_str());
            available.push(json!({"route":key,"title":route["title"].as_str().unwrap_or(key),"identity":identity,
                "identityFixed":identity.is_some(),"creatorNamespace":creator["namespace"],"creatorRevision":creator["revision"],"template":template,
                "privateClinicalGrantEnrolled":configuration["privateClinicalStudyGrant"]==true}));
        }
        // Resolve the actual retained candidate before offering a route. A
        // template is not an evidence grant for arbitrary copied JSON, and
        // the same completed checkpoint is re-opened on every job action.
        let mut original_inventory=Value::Null;
        let retained_digest=if available.is_empty(){None}else{
            let (retained,_)=self.retained_methodology_source(selection,b,cancel.clone())?;
            let digest=operative::field(&retained,"root")?.to_owned();Digest::from_str(&digest)?;
            available.retain(|row|row["template"]==true||routes[operative::field(row,"route").unwrap_or("")]["digest"]==digest);
            if operation=="prepare"&&!available.is_empty(){original_inventory=super::verify::original_inventory(&retained["native"],b)?;}
            Some(digest)
        };
        if operation=="prepare"{
            let result=json!({"protocol":"asterion.original-character/1","available":!available.is_empty(),"selection":selection,"routes":available,
                "sourceRoot":retained_digest,"originalInventory":original_inventory,
                "canonicalAllocation":false,"requiresIndependentPreservation":true});
            b.output(&result)?;return Ok(result);
        }
        let route_key=operative::field(q,"route")?;
        let selected=available.iter().find(|row|row["route"]==route_key).ok_or("E_PERMISSION: selected original Character route is not authorized")?;
        let mut route=routes[route_key].clone();let selected=selected.clone();
        let retained_digest=retained_digest.ok_or("E_SCOPE: actual retained candidate was not authenticated")?;
        if selected["template"]==true{
            let evidence_key=operative::field(&route,"evidenceKey")?.to_owned();
            route["selection"]=selection.clone();route["digest"]=json!(retained_digest);
            let source=route["creator"]["options"]["taskRuntime"]["creator"]["evidence"].get_mut(&evidence_key).ok_or("E_PERMISSION: actual original source grant")?;
            source["selection"]=selection.clone();source["digest"]=json!(retained_digest);
        }
        let route_bytes=crate::native_program::value_bytes(&route,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: original Character host route")?;
        let _route_memory=self.reserve_external(route_bytes)?;
        let identity=operative::field(q,"identity")?.trim();
        if identity.is_empty()||identity.chars().count()>256||identity.chars().any(char::is_control)||
            selected["identity"].as_str().is_some_and(|fixed|fixed!=identity){
            return Err("E_IDENTITY: actual new Character name differs from the authorized target".into());
        }
        if route["digest"]!=retained_digest{return Err("E_STALE: selected original design digest differs from its grant".into());}
        let creator=&route["creator"];let mut options=creator["options"].clone();
        if options["compute"]!=true||options["edit"]!=true||options["inspectUntrusted"]==true||options["create"].is_object(){
            return Err("E_AUTHORITY: independent existing File Creator opening capability is required".into());
        }
        // Preserve the host trust roots of this workspace. The route cannot
        // replace revocations or trust roots from the current K02 session.
        for(key,value)in trust_options(&self.trust).as_object().ok_or("E_TYPE: actual host trust")?{options[key]=value.clone();}
        options["revision"]=creator["revision"].clone();options["observedTime"]=json!(self.now);
        options["accelerationQualifications"]=(*self.acceleration_qualifications).clone();
        let requested=Self::opening_limits(&options)?;
        let mut remaining=b.limits.clone();remaining.work=remaining.work.saturating_sub(b.work);remaining.read_bytes=remaining.read_bytes.saturating_sub(b.read_bytes);
        remaining.output_bytes=remaining.output_bytes.saturating_sub(b.output_bytes);remaining.branches=remaining.branches.saturating_sub(b.branches);
        remaining.memory_bytes=remaining.memory_bytes.min(self.available_memory()?);
        let limits=requested.intersection(&remaining);
        if limits.memory_bytes<8<<20{return Err("E_RESOURCE_EXHAUSTED: original Character Creator workspace".into());}
        options["budget"]=serde_json::to_value(&limits)?;
        let _child_memory=self.reserve_external(limits.memory_bytes)?;
        let mut local=Budget::new(limits,&cancel);
        let executed=(||->Result<(Value,Option<Box<NativeSession>>,bool)>{
            let mut child=NativeSession::open_metered(Path::new(operative::field(creator,"path")?),&options,&mut local)?;
            if child.source.namespace()!=operative::field(creator,"namespace")?||child.source.revision()!=operative::field(creator,"revision")?{
                return Err("E_STALE: exact independently authorized Creator identity changed".into());
            }
            let configuration=child.creator_configuration()?;let creator_profile=child.creator_profile(&mut local)?;
            let binding=&route["action"];
            let object_id=operative::field(binding,"object")?;let action_name=operative::field(binding,"action")?;
            if creator_profile["payload"]["content"]["executable.production"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==object_id)){
                return Err("E_PERMISSION: promotion requires an actual File Creator production action".into());
            }
            let object=child.source.record("objects",object_id,&mut local)?.ok_or("E_INCOMPLETE: actual File Creator action object")?;
            let action=object["payload"]["actions"].get(action_name).ok_or("E_REFERENT: exact authorized File Creator action")?;
            let owned=operative::field(action,"operation")?;
            if action["hostOperation"]!="nativeCreator"||action["derivative"]!="K01"||
                creator_profile["payload"]["data"]["portableProviderOperations"]["K01"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==owned))||
                !child.source.reader.manifest().manifest.exports.contains_key(owned){
                return Err("E_PERMISSION: exact signed K01 construction action is not owned by the selected Creator".into());
            }
            let target_key=operative::field(&route,"target")?;let evidence_key=operative::field(&route,"evidenceKey")?;
            if action["inputs"]["target"].as_str().is_some_and(|fixed|fixed!=target_key){return Err("E_PERMISSION: signed action fixes another destination".into());}
            let target=&configuration["targets"][target_key];
            if target["canonicalIdentity"].as_str().is_some_and(|fixed|fixed!=identity){return Err("E_IDENTITY: target identity changed".into());}
            let mut objective=target["objectiveDefaults"].clone();
            if !objective.is_object(){return Err("E_PERMISSION: exact independent Character profile contract and export policy are required".into());}
            objective["namespace"]=target["namespace"].clone();objective["identity"]=json!(identity);objective["original"]=json!(true);
            objective["goals"]=json!({"retainedOriginalConstruction":route["digest"],"preserveSelectedConstruction":true});
            let mut request=json!({"target":target_key,"derivative":"K01","identity":identity,"mode":"original","objective":objective,
                "evidence":[evidence_key],"obligations":target["obligations"],"operation":owned});
            if let Some(fitter)=action.get("reconstructionOperation").filter(|v|v.is_string()){request["reconstructionOperation"]=fitter.clone();}
            request["seed"]=json!(operative::digest("native-original-character-seed",&request)?);
            let digest=operative::digest("native-creator-work-request",&request)?;
            let job=format!("original-character-{}",&digest[..40]);
            if operation!="start"{
                let work=Work::open(&configuration,&job,false)?;
                let saved=work.load(child.source.namespace(),&child.trust,&mut local)?.ok_or("E_UNAVAILABLE: no started original Character job for this selection and name")?;
                if saved["request"]!=request||saved["requestDigest"]!=digest{return Err("E_STALE: selected original Character job differs from its frozen request".into());}
            }
            let mut envelope=json!({"operation":operation,"job":job});if operation=="start"{envelope["request"]=request;}
            if clinical{
                // Late read-only additions never alter the frozen Original
                // request, evidence root, candidate namespace or plan digest.
                envelope["attachment"]=q["clinicalStudy"]["attachment"].clone();
                envelope["seed"]=q["clinicalStudy"]["seed"].clone();
            }
            let mut result=child.creator(&envelope,&mut local,cancel.clone())?;
            if clinical{
                if result["schema"]!="asterion.native-creator-private-clinical-study/1"||result["job"]!=job||
                    result["canonicalPublication"]!=false||result["candidateMutated"]!=false||
                    result["sourceCandidate"]["namespace"]!=target["namespace"]{
                    return Err("E_INTEGRITY: private clinical result escaped the exact retained Original Character route".into());
                }
                result["retainedOriginalSourceRoot"]=json!(retained_digest);
                result["originalRequestDigest"]=json!(digest);
            }
            let preview=operation=="preview";
            let retained_view=if preview{child.candidate_preview.take()}else if result["published"]==true&&result["targetFile"].is_object(){
                let namespace=operative::field(&result["targetFile"],"namespace")?;
                child.registered_views.remove(namespace)
            }else{None};
            drop(child);
            // Reopen only through the attenuated target inspection path. Do
            // not retain the Creator's privileged session in the K02 viewer.
            let view=if let Some(view)=retained_view{
                let mut inspect=trust_options(&view.trust);inspect["compute"]=json!(false);inspect["edit"]=json!(false);
                inspect["revision"]=json!(view.source.revision());inspect["caller"]=json!("original-character-inspection");
                inspect["budget"]=serde_json::to_value(&view.host_limits.intersection(&local.limits))?;
                let path=view.path.clone();let namespace=view.source.namespace().to_owned();let revision=view.source.revision().to_owned();
                drop(view);
                let target=NativeSession::open_metered(&path,&inspect,&mut local)?;
                if target.source.namespace()!=namespace||target.source.revision()!=revision||target.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
                    return Err("E_STALE: original Character inspection escaped the admitted independent target".into());
                }
                Some(Box::new(target))
            }else{None};
            result["promotion"]=json!({"route":route_key,"selection":selection,"identity":identity});
            result["canonicalAllocation"]=json!(false);
            local.output(&result)?;Ok((result,view,preview))
        })();
        settle(&local,b)?;
        let(result,view,preview)=executed?;
        if let Some(view)=view{
            let extent=view.resident_bytes()?;
            drop(_child_memory);
            if extent>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: original Character inspection view".into());}
            if preview{self.candidate_preview=Some(view);}else{
                let namespace=view.source.namespace().to_owned();self.registered_views.insert(namespace,view);
            }
            self.resident_bytes()?;
        }
        Ok(result)
    }
    pub(in crate::native_session) fn creator_conversation_actions(&self,utterance:&str,b:&mut Budget<'_>)->Result<BTreeMap<String,Value>>{
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||!self.compute||!self.edit||self.signing.is_none()||
            self.task_runtime.as_ref().is_none_or(|runtime|runtime["creator"]["executionAuthorized"]!=true||runtime["creator"]["constructionGrant"]!=true){return Ok(BTreeMap::new());}
        let configuration=self.creator_configuration()?;let profile=self.creator_profile(b)?;let mut result=BTreeMap::new();
        let targets=configuration["targets"].as_object().ok_or("E_PERMISSION: actual construction destination choices")?;
        let evidence=configuration["evidence"].as_object().map(|rows|rows.keys().cloned().collect::<Vec<_>>()).unwrap_or_default();
        for id in profile["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            let id=id.as_str().ok_or("E_TYPE: actual Creator production object")?;
            let object=self.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: actual Creator action object")?;
            for(name,action)in object["payload"]["actions"].as_object().into_iter().flatten(){
                b.charge(1,0)?;if action["hostOperation"]!="nativeCreator"{continue;}
                let derivative=operative::field(action,"derivative")?;let operation=operative::field(action,"operation")?;
                if profile["payload"]["data"]["portableProviderOperations"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|entry|entry==operation))||
                    !self.source.reader.manifest().manifest.exports.contains_key(operation){return Err("E_INCOMPLETE: captured Creator action has no actual owned provider".into());}
                let selected=targets.iter().filter(|(key,target)|target["derivatives"].as_array().is_some_and(|rows|rows.iter().any(|value|value==derivative))&&
                    action["inputs"]["target"].as_str().is_none_or(|fixed|fixed==key.as_str())).map(|(key,_)|key.clone()).collect::<Vec<_>>();
                if selected.is_empty(){continue;}
                let schema=json!({"type":"object","properties":{"target":{"enum":selected},"identity":{"type":"string","minLength":1,"maxLength":1024},
                    "mode":{"enum":["original","reconstruction"]},"instruction":{"const":utterance},
                    "evidence":if evidence.is_empty(){json!({"const":[]})}else{json!({"type":"array","items":{"enum":evidence},"minItems":0,"maxItems":evidence.len().min(roster::capacity(b))})}},
                    "required":["target","identity","mode","instruction","evidence"],"additionalProperties":false});
                let key=operative::digest("native-creator-conversation-action",&json!({"object":id,"action":name}))?;
                let descriptor=json!({"object":id,"action":name,"title":object["payload"]["title"],"derivative":derivative,"operation":operation,
                    "input_schema":schema,"referents":[id],"targets":selected.iter().map(|key|json!({"key":key,"title":targets[key]["title"],
                        "identity":targets[key]["identity"],"canonicalIdentity":targets[key]["canonicalIdentity"]})).collect::<Vec<_>>(),
                    "evidence":evidence.iter().map(|key|json!({"key":key,"title":configuration["evidence"][key]["title"],"canonicalAssetId":configuration["evidence"][key]["canonicalAssetId"]})).collect::<Vec<_>>()});
                if result.len()>=1024{return Err("E_RESOURCE_EXHAUSTED: bounded captured construction action scope".into());}
                result.insert(key,descriptor);
            }
        }
        for(key,action)in self.collection_conversation_actions(utterance,b)?{
            if result.insert(key,action).is_some(){return Err("E_IDENTITY: captured construction action identity collision".into());}
        }
        let extent=crate::native_program::value_bytes(&serde_json::to_value(&result)?,b.limits.memory_bytes,0)?;
        if extent>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: complete captured construction scope".into());}b.charge(extent.div_ceil(16)+1,0)?;Ok(result)
    }

    pub(in crate::native_session) fn creator_action(&mut self,source:&PackageSnapshot,object:&Value,action:&Value,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||action["hostOperation"]!="nativeCreator"{
            return Err("E_PERMISSION: a contextual foreign action cannot obtain the host's native construction authority".into());
        }
        let configuration=self.creator_configuration()?;let profile=self.creator_profile(b)?;
        let operation=operative::field(action,"operation")?;let derivative=operative::field(action,"derivative")?;Profile::parse(derivative)?;
        if profile["payload"]["data"]["portableProviderOperations"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|entry|entry==operation)){
            return Err("E_PERMISSION: the signed action does not name this E09 revision's actual derivative constructor".into());
        }
        let targets=configuration["targets"].as_object().ok_or("E_PERMISSION: exact host construction targets absent")?.iter()
            .filter(|(key,target)|target["derivatives"].as_array().is_some_and(|rows|rows.iter().any(|entry|entry==derivative))&&
                action["inputs"]["target"].as_str().is_none_or(|fixed|fixed==key.as_str()))
            .map(|(key,target)|(key.clone(),target.clone())).collect::<BTreeMap<_,_>>();
        if targets.is_empty(){return Err("E_PERMISSION: no currently authorized destination for this actual derivative".into());}
        if q["operation"]=="prepare"{
            let mut controls=vec![json!({"id":"target","label":"Destination","type":"choice","options":targets.iter().map(|(key,target)|json!({"value":key,"label":target["title"].as_str().unwrap_or(key)})).collect::<Vec<_>>(),"default":targets.keys().next()}),
                json!({"id":"identity","label":"Name or existing canonical identity","type":"text","default":""}),
                json!({"id":"mode","label":"Construction","type":"choice","options":[{"value":"original","label":"Create original knowledge or intelligence"},{"value":"reconstruction","label":"Reconstruct from the selected evidence"}],"default":"original"})];

            let mut acquisitions=vec![json!({"value":"direct","label":"Build from selected evidence"})];
            if targets.values().any(|target|target["automaticEvidence"].get(operation).is_some()){
                acquisitions.push(json!({"value":"automatic","label":"Find suitable authorized evidence"}));
            }
            for(key,target)in &targets{
                if let Some(routes)=target["completedAcquisitions"].as_object(){for(name,route)in routes{
                    b.branch()?;
                    if route["derivative"]!=derivative{continue;}
                    validate_acquisition_choice(target,route)?;
                    if acquisitions.len()>=65{return Err("E_RESOURCE_EXHAUSTED: bounded completed acquisition choices".into());}
                    acquisitions.push(json!({"value":acquisition_choice_key(key,name)?,"label":format!("{} · {} ({})",
                        target["title"].as_str().unwrap_or(key),route["title"].as_str().unwrap_or(name),operative::field(route,"mode")?)}));
                }}
            }
            if acquisitions.len()>1{
                controls.push(json!({"id":"acquisition","label":"Construction source","type":"choice","options":acquisitions,"default":"direct"}));
            }
            if let Some(evidence)=configuration["evidence"].as_object(){for(key,source)in evidence{
                controls.push(json!({"id":format!("evidence:{key}"),"label":source["title"].as_str().unwrap_or(key),"type":"boolean","default":false,
                    "source":{"canonicalAssetId":source["canonicalAssetId"],"mime":source["mime"],"bytes":source["bytes"],"nativeResource":source["resource"]}}));
            }}
            let mut result=json!({"actionPrompt":{"execution":"single","hostOperation":"nativeCreator","namespace":source.namespace(),"revision":source.revision(),"object":q["object"],"action":q["action"],
                "title":object["payload"]["title"],"instructionPlaceholder":"Describe the new file or the change to reconstruct from the selected original evidence.",
                "inputDefaults":{},"parameterControls":controls,"inputSlots":[],"cooperationSlots":[],"selection":self.view_state["selected"],
                "derivative":derivative,"ownedOperation":operation,"authoritativeTargetSelection":true}});
            b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: native Creator human action".into());}
        let supplied=q["inputs"].as_object().ok_or("E_TYPE: actual native Creator form inputs")?;
        if supplied.keys().any(|key|!matches!(key.as_str(),"target"|"identity"|"mode"|"instruction"|"evidence"|"seed"|"acquisition")&&!key.starts_with("evidence:")){
            return Err("E_PERMISSION: a construction action accepts only semantic goals and actual evidence selections".into());
        }
        let selected=supplied.get("target").and_then(Value::as_str).or_else(||if targets.len()==1{targets.keys().next().map(String::as_str)}else{None})
            .ok_or("E_AMBIGUOUS: choose the actual authorized target for this file")?;
        let target=targets.get(selected).ok_or("E_PERMISSION: selected target is outside the actual derivative grant")?;
        if action["inputs"]["target"].as_str().is_some_and(|fixed|fixed!=selected){return Err("E_PERMISSION: construction target conflicts with the signed action".into());}
        if let Some(value)=supplied.get("acquisition").filter(|value|!value.is_null()){
            let key=value.as_str().ok_or("E_TYPE: actual Creator acquisition option")?;
            if !matches!(key,"direct"|"automatic"){
                let mut choice=None;
                for(name,route)in target["completedAcquisitions"].as_object().into_iter().flatten(){
                    b.branch()?;
                    if route["derivative"]==derivative&&acquisition_choice_key(selected,name)?==key{
                        if choice.replace(route).is_some(){return Err("E_INTEGRITY: duplicate completed acquisition option".into());}
                    }
                }
                let choice=choice.ok_or("E_PERMISSION: completed acquisition is outside the selected host target")?;
                validate_acquisition_choice(target,choice)?;
                if supplied.get("identity").and_then(Value::as_str).is_some_and(|text|!text.trim().is_empty()&&choice["identity"]!=text)||
                    supplied.get("instruction").and_then(Value::as_str).is_some_and(|text|!text.trim().is_empty())||
                    supplied.get("evidence").is_some_and(|value|value.as_array().is_none_or(|rows|!rows.is_empty()))||
                    supplied.iter().any(|(name,value)|name.starts_with("evidence:")&&value==true){
                    return Err("E_CONFLICT: acquired construction already binds its identity, objective and original evidence; choose direct construction to change them".into());
                }
                let actual=self.creator_acquisition_status(operative::field(choice,"job")?,b)?;
                require_completed_acquisition(choice,derivative,target,&actual)?;
                let request=json!({"target":selected,"derivative":derivative,"identity":choice["identity"],"mode":choice["mode"],
                    "objective":choice["objective"],"evidence":[],"obligations":target["obligations"],"acquisitionJob":choice["job"],
                    "expectedAcquisitionRequest":choice["requestDigest"],"seed":operative::digest("native-creator-acquisition-review-seed",&json!({
                        "source":source.namespace(),"revision":source.revision(),"target":selected,"acquisition":choice["requestDigest"]
                    }))?});
                let job=format!("creator-{}",&operative::digest("native-creator-action-job",&json!({"source":source.namespace(),"revision":source.revision(),"request":request}))?[..40]);
                return self.creator(&json!({"operation":"start","job":job,"request":request}),b,cancel);
            }
        }
        let identity=supplied.get("identity").and_then(Value::as_str).filter(|name|!name.trim().is_empty()).or_else(||target["identity"].as_str())
            .ok_or("E_TYPE: actual new or existing entity identity required")?;
        if target["canonicalIdentity"].as_str().is_some_and(|canonical|canonical!=identity){return Err("E_IDENTITY: construction cannot rename the granted canonical entity".into());}
        let mode=supplied.get("mode").and_then(Value::as_str).unwrap_or("original");

        let automatic=supplied.get("acquisition").is_some_and(|value|value=="automatic");
        let instruction=supplied.get("instruction").filter(|value|!value.is_null()).map(|value|
            value.as_str().ok_or("E_TYPE: actual construction goal")).transpose()?;
        let mut selected_evidence=BTreeSet::new();
        if let Some(values)=supplied.get("evidence").and_then(Value::as_array){for value in values{selected_evidence.insert(value.as_str().ok_or("E_TYPE: exact authorized evidence key")?.to_owned());}}
        for(key,value)in supplied{if let Some(source)=key.strip_prefix("evidence:"){if value==true{selected_evidence.insert(source.into());}}}
        for source in &selected_evidence{if configuration["evidence"].get(source).is_none(){return Err("E_PERMISSION: selected original is outside the opening host evidence grant".into());}}
        let mut objective=target["objectiveDefaults"].clone();if !objective.is_object(){return Err("E_PERMISSION: the host has not bound the actual target's native contract and export policy".into());}
        objective["namespace"]=target["namespace"].clone();objective["identity"]=json!(identity);objective["original"]=json!(mode=="original");
        if let Some(instruction)=instruction.filter(|text|!automatic||!text.trim().is_empty()){
            objective["goals"]=json!({"instruction":instruction});
        }else if !automatic||objective["goals"].as_object().is_none_or(|value|value.is_empty()){
            return Err("E_TYPE: actual construction goal or authorized target defaults required".into());
        }
        let mut request=json!({"target":selected,"derivative":derivative,"identity":identity,"mode":mode,"objective":objective,"evidence":selected_evidence,
            "obligations":target["obligations"],"operation":operation});
        if automatic{
            request["evidenceSelection"]=json!("automatic");
        }
        if let Some(fitter)=action.get("reconstructionOperation").filter(|value|value.is_string()){request["reconstructionOperation"]=fitter.clone();}
        request["seed"]=supplied.get("seed").filter(|value|!value.is_null()).cloned().unwrap_or(json!(operative::digest("native-creator-action-seed",&json!({
            "source":source.namespace(),"revision":source.revision(),"object":q["object"],"action":q["action"],"request":request}))?));
        let job=format!("creator-{}",&operative::digest("native-creator-action-job",&json!({"source":source.namespace(),"revision":source.revision(),"request":request}))?[..40]);
        self.creator(&json!({"operation":"start","job":job,"request":request}),b,cancel)
    }

    /// Host-only attenuation for an actual registered, published target. The
    /// Android embedding opens another ordinary NativePackage in its current
    /// app, with compute/inspection authority and public trust roots only.
    pub(in crate::native_session) fn constructed_view(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let namespace=operative::field(q,"namespace")?;let revision=operative::field(q,"revision")?;
        let preview=self.candidate_preview.as_ref().filter(|target|target.source.namespace()==namespace&&target.source.revision()==revision);
        let target=preview.map(Box::as_ref).or_else(||self.registered_views.get(namespace).map(Box::as_ref)).ok_or("E_PERMISSION: the host has not admitted this actual constructed file view")?;
        if target.source.revision()!=revision{return Err("E_STALE: constructed file view has a different actual revision".into());}
        let mut options=trust_options(&target.trust);options["compute"]=json!(target.compute);options["edit"]=json!(false);options["revision"]=json!(revision);
        options["caller"]=json!("constructed-file-inspection");options["budget"]=serde_json::to_value(target.host_limits.intersection(&self.host_limits))?;
        let mut result=json!({"namespace":namespace,"revision":revision,"path":target.path,"hostOptions":options,
            "object":target.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual created profile")?.object.to_string(),
            "profile":target.source.reader.manifest().manifest.profile.map(|profile|profile.to_string()),"readOnly":true,"independentFile":true,"privateCandidate":preview.is_some(),"published":preview.is_none()});
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
}

#[cfg(test)]mod future_acquisition_action_scope{
    use super::*;
    #[test]fn an_acquisition_selection_cannot_retarget_another_host_file_or_request(){
        let digest=Digest::domain(b"fixture",b"actual acquisition request").to_string();
        let target=json!({"namespace":"owner-file","canonicalIdentity":"CH000042"});
        let choice=json!({"job":"private-work","identity":"CH000042","mode":"reconstruction","requestDigest":digest,
            "objective":{"namespace":"owner-file","identity":"CH000042"}});
        assert_ne!(acquisition_choice_key("target-one","alias").unwrap(),acquisition_choice_key("target-two","alias").unwrap());
        assert!(validate_acquisition_choice(&target,&choice).is_ok());
        let mut actual=json!({"candidateReady":true,"phase":"complete","derivative":"K01","targetNamespace":"owner-file",
            "identity":"CH000042","mode":"reconstruction","job":"private-work","requestDigest":digest,
            "constructionObjective":{"namespace":"owner-file","identity":"CH000042"}});
        assert!(require_completed_acquisition(&choice,"K01",&target,&actual).is_ok());
        actual["requestDigest"]=json!("substituted");assert!(require_completed_acquisition(&choice,"K01",&target,&actual).is_err());
    }
}
