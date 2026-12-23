//! E09 composition study and actual K03 operation. Independent references,
//! ratings, signing material and disk paths never enter these operations.
use super::*;

// Inspect the completed, user-facing proposal, not just the producer's
// description of the construction. Follow every typed edge once; a missing
// member, replacement scalar, hidden branch or repeated node invalidates the
// observation even if all the queried paths would have passed.
fn delivered(tree:&Value,value:&Value,b:&mut Budget<'_>)->Result<()>{
    let rows=array(&tree["nodes"],observation_capacity(b,768)?)?;
    let mut pending=vec![(0usize,value)];let mut visited=BTreeSet::new();
    if tree["root"]!=0||!value.is_object(){return Err("E_TYPE: Creator delivery root".into())}
    while let Some((id,v))=pending.pop(){
        b.branch()?;b.charge(128,0)?;
        let node=rows.get(id).ok_or("E_TREE: Creator delivery missing node")?;
        if node["id"]!=id||!visited.insert(id){return Err("E_TREE: Creator delivery node identity".into())}
        let index=|child:&Value|->Result<usize>{
            let at=usize::try_from(child.as_u64().ok_or("E_TREE: Creator delivery reference")?)?;
            if at<=id||at>=rows.len(){return Err("E_TREE: Creator delivery reference order".into())}
            Ok(at)
        };
        let remaining=rows.len().saturating_sub(visited.len()+pending.len());
        match (operative::field(node,"kind")?,v){
            ("object",Value::Object(map))=>{
                let entries=node["entries"].as_array().filter(|x|x.len()==map.len()&&x.len()<=remaining)
                    .ok_or("E_TREE: Creator delivered record extent")?;
                let mut keys=BTreeSet::new();
                for entry in entries{
                    let name=operative::field(entry,"key")?;
                    b.charge(name.len()as u64+64,0)?;
                    if !keys.insert(name){return Err("E_TREE: repeated delivered Creator key".into())}
                    pending.push((index(&entry["value"])?,map.get(name).ok_or("E_TREE: missing delivered Creator key")?));
                }
            },
            ("array",Value::Array(items))=>{
                let refs=node["items"].as_array().filter(|x|x.len()==items.len()&&x.len()<=remaining)
                    .ok_or("E_TREE: Creator delivered sequence extent")?;
                for (child,item) in refs.iter().zip(items){pending.push((index(child)?,item));}
            },
            ("null",Value::Null) if node.get("value").is_none()=>{},
            ("boolean",Value::Bool(_))|("string",Value::String(_))|("integer"|"number",Value::Number(_))
                if node.get("value")==Some(v)&&!(node["kind"]=="integer"&&!v.is_u64()&&!v.is_i64())=>{},
            _=>return Err("E_INTEGRITY: Creator typed construction and delivered proposal disagree".into())
        }
    }
    if visited.len()!=rows.len(){return Err("E_TREE: orphaned delivered Creator nodes".into())}
    Ok(())
}

#[cfg(test)]
mod proposal_tests{
    use super::*;
    #[test]
    fn every_delivered_leaf_must_be_accounted_for(){
        let flag=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&flag);
        let tree=json!({"root":0,"nodes":[
            {"id":0,"kind":"object","entries":[{"key":"a","value":1},{"key":"b","value":2}]},
            {"id":1,"kind":"string","value":"east"},
            {"id":2,"kind":"array","items":[3,4]},
            {"id":3,"kind":"boolean","value":true},{"id":4,"kind":"integer","value":7}
        ]});
        let actual=json!({"a":"east","b":[true,7]});
        delivered(&tree,&actual,&mut b).unwrap();
        assert!(delivered(&tree,&json!({"a":"east","b":[true,8]}),&mut b).is_err());
        assert!(delivered(&tree,&json!({"a":"east","b":[true,7],"extra":1}),&mut b).is_err());
        let mut duplicate=tree.clone();duplicate["nodes"][2]["items"]=json!([3,3]);
        assert!(delivered(&duplicate,&json!({"a":"east","b":[true,true]}),&mut b).is_err());
        let mut unused=tree.clone();unused["nodes"].as_array_mut().unwrap().push(json!({"id":5,"kind":"null"}));
        assert!(delivered(&unused,&actual,&mut b).is_err());
    }
}

impl NativeSession {
    /// Only the resolved instruction, kind, seed and producer revision cross
    /// the invocation boundary. The independent targets stay with the host.
    pub(crate) fn phone_creator_proposal(&self,owner:&Value,case:&Value,target:&Value,b:&mut Budget<'_>,
                                         cancel:Arc<AtomicBool>)->Result<Value>{
        let (_,digest,errors)=self.creator_proposal_invocation(owner,case,Some(target),b,cancel)?;
        let receipt=json!({"kind":case["argument"],"output":digest,"errors":errors.ok_or("E_INCOMPLETE: missing proposal checks")?});
        b.output(&receipt)?;Ok(receipt)
    }

    // Both the evaluator and the live producer use this exact operation.
    // Only the evaluator can supply targets. Only the live session can
    // install temporary result handles for local, unaccepted retention.
    fn creator_proposal_invocation(&self,owner:&Value,case:&Value,target:Option<&Value>,b:&mut Budget<'_>,
                                   cancel:Arc<AtomicBool>)->Result<(Value,String,Option<Value>)>{
        let manifest=self.source.reader.manifest();
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            !manifest.manifest.dependencies.is_empty()||manifest.manifest.profile!=Some(Profile::Executable(9))||
            owner["namespace"]!=self.source.namespace()||owner["revision"]!=self.source.revision()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|owner["sha256"]==sha.to_string()){
            return Err("E_STALE: exact proposal producer required".into())
        }
        let seed=json!(vec![0u8;32]);
        let (operation,inputs)=self.production_inputs(9,case,&seed)?;
        let response=self.invoke_metered(&json!({"operation":format!("produce/{operation}"),"inputs":inputs,"seed":seed}),b,cancel.clone())?;
        if response["namespace"]!=owner["namespace"]||response["revision"]!=owner["revision"]||!response["receipt"].is_object(){
            return Err("E_STALE: completed Creator proposal identity".into())
        }
        self.check_output_retention(&response["dependencies"],"local",&cancel)?;
        let result=&response["result"];
        let held=crate::native_program::value_bytes(&response,b.limits.memory_bytes,0)?;
        let free=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: Creator proposal observation")?;
        let (digest,errors)=b.with_memory_cap(free,|b|{
            let output=&result["objects"][0];let record=&result["objects"][1];
            let answer=&output["payload"];let data=&record["payload"];
            let tree=&data["typedTree"];let proposed=&answer["proposedKnowledge"];
            if result["state"]!="unaccepted-candidate"||result["artifacts"]!=json!([])||
                result["objects"].as_array().is_none_or(|rows|rows.len()!=2)||result["outputs"]!=json!([output["id"]])||
                output["type"]!="owned:E09-result"||record["type"]!="owned:E09-construction"||
                !output["id"].is_string()||!record["id"].is_string()||output["id"]==record["id"]||
                result["construction"]!=record["id"]||answer["construction"]!=record["id"]||
                data["source_revision"]!=owner["revision"]||data["instruction"]!=case["brief"]||data["seed"]!=seed||
                data["independentVerification"]!="pending"||data["admittedAsKnowledge"]!=false||data["canonicalWrite"]!=false||
                answer["admittedAsKnowledge"]!=false||answer["canonicalWrite"]!=false||answer["title"]!=case["brief"]||
                [tree,proposed,data,answer].iter().any(|v|v["derivative"]!=case["argument"]){
                return Err("E_INTEGRITY: signed Creator task and unaccepted delivery disagree".into())
            }
            delivered(tree,proposed,b)?;
            let errors=target.map(|labels|tree_errors(tree,labels,b)).transpose()?;
            let digest=operative::digest_metered("production-probe",result,&mut |n|b.charge(n,0))?;
            Ok((digest,errors))
        })?;
        Ok((response,digest,errors))
    }

    /// Host production only. Re-resolve the exact request on confirmation:
    /// a changed interpretation must be shown again, never silently issued.
    /// Neither call can access sealed examples, sign a file or write a fact.
    pub(crate) fn measured_creator(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.as_object().is_none_or(|o|o.keys().any(|k|!matches!(k.as_str(),
            "method"|"expected"|"namespace"|"producerSha256"|"resolver"|"utterance"|"kind"|"confirmation"|"budget")))||
            !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||
            !self.source.reader.manifest().manifest.dependencies.is_empty()||
            q["namespace"]!=self.source.namespace()||q["expected"]!=self.source.revision()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|q["producerSha256"]==sha.to_string()){
            return Err("E_PERMISSION: exact measured Creator and plain request required".into())
        }
        let utterance=operative::field(q,"utterance")?;
        let kind=operative::field(q,"kind")?;
        let resolver=operative::field(q,"resolver")?;
        let case=self.phone_interpret_proposal(utterance,resolver,kind,b,cancel.clone())?;
        let owner=json!({"namespace":q["namespace"],"revision":q["expected"],"sha256":q["producerSha256"]});
        let exact=operative::digest_metered("creator-reviewed-instruction/1",&json!([owner,resolver,utterance,case]),&mut |n|b.charge(n,0))?;
        let mut result=json!({"sourceRevision":q["expected"],"resolver":resolver,"proposalKind":kind,"confirmation":exact});
        if let Some(confirmation)=q.get("confirmation"){
            if confirmation!=&result["confirmation"]{return Err("E_STALE: review the changed Creator instruction".into())}
            let available=b.limits.memory_bytes.checked_sub(crate::native_program::value_bytes(&case,b.limits.memory_bytes,0)?)
                .ok_or("E_RESOURCE_EXHAUSTED: Creator proposed instruction")?;
            let (response,digest,_)=b.with_memory_cap(available,|b|self.creator_proposal_invocation(&owner,&case,None,b,cancel.clone()))?;
            b.check()?;
            let mut retained=self.accept_production_metered(&response,b,&cancel)?;
            retained["operationDigest"]=json!(digest);
            retained["sourceRevision"]=q["expected"].clone();
            retained["creatorRequest"]=result;
            Ok(retained)
        }else{
            result["instruction"]=case["brief"].clone();
            b.output(&result)?;Ok(result)
        }
    }

    pub(crate) fn phone_compose(&self,side:&Value,instruction:&str,namespace:&str,study:Value,
                               b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||
            side["namespace"]!=self.source.namespace()||side["revision"]!=self.source.revision()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|side["sha256"]==sha.to_string()){
            return Err("E_STALE: exact self-contained File Creator required".into())
        }
        let mut request=study;
        if request.as_object().is_none_or(|fields|fields.len()!=2)||!request["surveys"].is_array()||!request["originals"].is_array(){
            return Err("E_SCOPE: observed compositions only, without prior, written material or parent".into())
        }
        request["method"]=json!("nativeVisualStudy");
        request["derivative"]=json!("K03");
        request["instruction"]=json!(instruction);
        request["target"]=json!(namespace);
        request["expected"]=side["revision"].clone();
        request["parents"]=json!([]);
        request["fps"]=json!(0);
        let candidate=self.visual_study(&request,b,cancel)?;
        let root=operative::field(&candidate["exports"]["asterion.profile"],"object")?;
        let data=&candidate["records"]["objects"][root]["payload"]["data"]["visualStudy"];
        if candidate["namespace"]!=namespace||candidate["derivative"]!="K03"||candidate["dependencies"]!=json!([])||
            data["creator"]!=self.source.namespace()||data["revision"]!=self.source.revision()||
            data["instruction"]!=instruction||data["accepted"]!=false||data["originals"]!=request["originals"]||
            data["surveys"]!=request["surveys"]||data["parents"]!=json!([])||
            !candidate["exports"]["visual.condition"].is_object()||!candidate["exports"]["visual.apply"].is_object(){
            return Err("E_INTEGRITY: incomplete or substituted composition study".into())
        }
        Ok(candidate)
    }

    // Reopen the issued bytes under their own signing authority, check
    // structural admissibility again and obtain the actual executable rule.
    // No caller-supplied projection can stand in for visual.condition.
    pub(crate) fn phone_composition_rule(&self,pin:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let manifest=self.source.reader.manifest();
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            !manifest.manifest.dependencies.is_empty()||manifest.manifest.profile!=Some(Profile::Knowledge(3))||
            pin["profile"]!="K03"||pin["revision"]!=self.source.revision()||pin["namespace"]!=self.source.namespace()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|pin["sha256"]==sha.to_string())||
            pin["manifestChunk"]!=manifest.chunk_digest()?.to_string(){
            return Err("E_STALE: exact self-contained composition file required".into())
        }
        {
            let request=json!({"method":"derivativeValidate"});
            let snapshot=self.snapshot_derivative_bounded(&request,b,cancel.clone())?;
            let memory=crate::native_program::value_bytes(&snapshot,b.limits.memory_bytes,0)?;
            let _hold=self.reserve_external(memory)?;
            let cap=b.limits.memory_bytes.checked_sub(memory).ok_or("E_RESOURCE_EXHAUSTED: reopened composition snapshot")?;
            let result=b.with_memory_cap(cap,|b|crate::derivatives::validate_bounded(&snapshot,&request,b))?;
            if result["state"]!="structurally-admissible"{return Err("E_INCOMPLETE: composition failed native admission".into())}
        }
        let mut response=self.invoke_metered(&json!({"operation":"visual.condition","inputs":{"strength":1}}),b,cancel.clone())?;
        self.check_output_retention(&response["dependencies"],"local",&cancel)?;
        let mut rule=response["result"]["condition"].take();
        if response["revision"]!=self.source.revision()||response["namespace"]!=self.source.namespace()||
            !response["receipt"].is_object()||rule["strength"].as_f64()!=Some(1.)||rule["model"]["kind"]!="Layout"||
            !rule["structure"].is_object(){
            return Err("E_INTEGRITY: actual composition invocation missing".into())
        }
        for name in ["profile","namespace","revision","sha256","manifestChunk"]{rule[name]=pin[name].clone();}
        Ok(rule)
    }
}
