//! Task-local execution of explicit source-bound native operation roles.
//! The selected exact K02 supplies bindings, not executable scripts. Actual
//! receiver-owned signed exports and contracts supply the only dispatches.
use super::*;
use crate::{native_program::methodology_procedure as procedure,operative::contracts::{self,Contract,Role,Truth}};

fn literal(source:&str)->Option<Value>{serde_json::from_str(source).ok()}
fn port_name(pointer:&str)->Option<String>{
    Some(pointer.strip_prefix('/')?.split('/').next()?.replace("~1","/").replace("~0","~"))
}
fn pointer_port<'a>(pointer:&str,contract:&'a Contract)->Option<&'a Role>{
    contract.outputs.get(&port_name(pointer)?)
}
fn output_shape(pointer:&str,contract:&Contract,result:&Value,b:&mut Budget<'_>)->Result<bool>{
    let Some(name)=port_name(pointer)else{return Ok(false)};
    let (Some(role),Some(value))=(contract.outputs.get(&name),result.get(&name))else{return Ok(false)};
    shaped(value,role,b)
}
fn observed(value:&Value,b:&mut Budget<'_>)->Result<bool>{
    Ok(contracts::predicate(&json!({"op":"present","value":{"path":""}}),value,b)?==Truth::True)
}
fn shaped(value:&Value,role:&Role,b:&mut Budget<'_>)->Result<bool>{
    // Exact shape from the current signed port. Scalar or structured
    // scalar-roles rely additionally on the owned program's own admission.
    if role.shape.is_empty(){
        if !observed(value,b)?{return Ok(false)}
        // Standard scalar roles have a direct native JSON representation.
        // Domain-specific record types remain governed by their exact
        // owned contract and mechanism-specific input/output validators.
        let kind=match role.native_type.as_str(){
            "native:number"|"native:real"=>value.is_number(),
            "native:integer"=>value.as_i64().is_some()||value.as_u64().is_some(),
            "native:string"|"native:text"=>value.is_string(),
            "native:boolean"|"native:bool"=>value.is_boolean(),
            "native:record"|"native:object"=>value.is_object(),
            "native:array"=>value.is_array(),
            _=>true
        };
        if !kind{return Ok(false)}
        for (limit,lower) in [(role.range.lower,true),(role.range.upper,false)]{
            if let Some(limit)=limit{
                let Some(order)=contracts::exact_real_compare(value,&serde_json::to_value(limit)?)?else{return Ok(false)};
                if lower&&order.is_lt()||!lower&&order.is_gt(){return Ok(false)}
            }
        }
        return Ok(true)
    }
    if let Some(shape)=value["shape"].as_array(){
        if shape.len()!=role.shape.len(){return Ok(false)}
        let mut size=1u64;
        for (axis,dimension) in role.shape.iter().zip(shape){
            b.branch()?;
            let Some(n)=dimension.as_u64().filter(|n|*n>=axis.minimum&&*n<=axis.maximum)else{return Ok(false)};
            size=size.checked_mul(n).ok_or("E_LIMIT: bound operation tensor shape")?;
        }
        return Ok(value["values"].as_array().is_some_and(|v|v.len()as u64==size))
    }
    fn check(value:&Value,shape:&[contracts::Axis],b:&mut Budget<'_>)->Result<bool>{
        b.branch()?;
        if shape.is_empty(){return observed(value,b)}
        let Some(rows)=value.as_array().filter(|rows|(rows.len()as u64)>=shape[0].minimum&&(rows.len()as u64)<=shape[0].maximum)else{return Ok(false)};
        for row in rows{if !check(row,&shape[1..],b)?{return Ok(false)}}Ok(true)
    }
    check(value,&role.shape,b)
}
fn matching_step(raw:&str,procedure:&Value,step:&str)->Option<Value>{
    let mut matching=procedure["operationBindings"].as_array()?.iter().filter(|binding|procedure::bound_step(raw,binding)==Some(step));
    let first=matching.next()?;
    if matching.next().is_some(){return None}
    // An occurrence mentioned by exact source edges must match the
    // operation binding's step span; disjoint repeated step names are
    // not silently merged into a callable operation.
    let mut occurrence=BTreeSet::new();
    for order in std::iter::once(&procedure["ordering"]).chain(procedure["conditionalOrdering"].as_array().into_iter().flatten().map(|c|&c["orderingIfApplicable"])){
        for edge in order["strictEdges"].as_array().into_iter().flatten(){
            for field in ["before","after"]{
                if edge[field]==step {let span=&edge["sourceWitness"][format!("{field}Span")];
                    if let (Some(a),Some(z))=(span[0].as_u64(),span[1].as_u64()){occurrence.insert((a,z));}
                }
            }
        }
    }
    let span=&first["stepSpan"];let key=(span[0].as_u64()?,span[1].as_u64()?);
    if !occurrence.is_empty()&&(occurrence.len()!=1||!occurrence.contains(&key)){return None}
    Some(first.clone())
}
fn make_inputs(raw:&str,binding:&Value,contract:&Contract,facts:&Value,roles:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut inputs=serde_json::Map::new();
    let Some(arguments)=binding["arguments"].as_array()else{return Ok(None)};
    for argument in arguments{
        b.branch()?;
        let (Some(port),Some(from),Some(selector))=(procedure::witnessed(raw,argument,"port"),procedure::witnessed(raw,argument,"from"),procedure::witnessed(raw,argument,"selector"))else{return Ok(None)};
        let Some(role)=contract.inputs.get(port)else{return Ok(None)};
        let value=match from{
            "literal"=>match literal(selector){Some(value)=>value,None=>return Ok(None)},
            "fact"=>{
                let Some(value)=facts.get(selector)else{return Ok(None)};
                // An operation-derived typed fact can transfer only the
                // exact same signed semantic role, including physical unit.
                if let Some(previous)=roles.get(selector).filter(|v|!v.is_null()){
                    if serde_json::from_value::<Role>(previous.clone())?!=*role{return Ok(None)}
                }else if !role.shape.is_empty()||role.unit.is_some()||role.frame.is_some()||role.orientation.is_some(){
                    // A plain observed host fact did not establish tensor,
                    // spatial, orientation or dimensional semantics.
                    return Ok(None)
                }
                value.clone()
            },
            _=>return Ok(None)
        };
        if !shaped(&value,role,b)?||inputs.insert(port.into(),value).is_some(){return Ok(None)}
    }
    if inputs.keys().ne(contract.inputs.keys()){return Ok(None)}
    Ok(Some(Value::Object(inputs)))
}
fn completion(raw:&str,binding:&Value,contract:&Contract,result:&Value,b:&mut Budget<'_>)->Result<bool>{
    let c=&binding["completion"];
    let(Some(pointer),Some(operator),Some(value))=(procedure::witnessed(raw,c,"resultPointer"),procedure::witnessed(raw,c,"operator"),procedure::witnessed(raw,c,"value"))else{return Ok(false)};
    if !output_shape(pointer,contract,result,b)?{return Ok(false)}
    let verdict=if operator=="present"{
        if literal(value)!=Some(json!(true)){return Ok(false)}
        contracts::predicate(&json!({"op":"present","value":{"path":pointer}}),result,b)?
    }else if matches!(operator,"eq"|"ne"|"lt"|"le"|"gt"|"ge"){
        let Some(value)=literal(value)else{return Ok(false)};
        contracts::predicate(&json!({"op":operator,"left":{"path":pointer},"right":{"literal":value}}),result,b)?
    }else{return Ok(false)};
    Ok(verdict==Truth::True)
}

impl NativeSession{
    pub(super) fn methodology_bound_execution(&self,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let raw=q["source"].as_str().ok_or("E_TYPE: exact Methodology source")?;
        let intent=&q["intent"];
        let mut facts=q["facts"].clone();
        let mut roles=q.get("factRoles").cloned().unwrap_or_else(||json!({}));
        let mut completed=q["completed"].as_array().cloned().ok_or("E_TYPE: completed Methodology roster")?;
        if !facts.is_object()||!roles.is_object(){return Err("E_TYPE: observed task facts and roles".into())}
        // Receipts are local evidence only. Do not retain native artifacts
        // or request canonical writes from this procedural evaluator.
        let manifest=&self.source.reader.manifest().manifest;
        let mut steps=Vec::new();
        let mut attempted=BTreeSet::new();
        let final_plan=loop{
            b.check()?;
            let plan=procedure::plan(raw,intent,&facts,&json!(completed),b)?;
            let roster=plan["procedures"].as_array().ok_or("E_INTEGRITY: planned procedure roster")?;
            let mut selected=None;
            'search:for p in roster{
                if p["reportedCompletionConflicts"].as_array().is_some_and(|v|!v.is_empty())||
                    p["cycleOrDependentSteps"].as_array().is_some_and(|v|!v.is_empty()){continue}
                let Some(authored)=intent["procedures"].as_array().into_iter().flatten().find(|r|r["procedureSourceSpan"]==p["procedureSourceSpan"])else{continue};
                for ready in p["readyUnderKnownFacts"].as_array().into_iter().flatten(){
                    b.branch()?;
                    let Some(step)=ready.as_str()else{continue};
                    let key=operative::canonical(&json!([p["procedureSourceSpan"],step]))?;
                    if attempted.contains(&key){continue}
                    let Some(binding)=matching_step(raw,authored,step)else{continue};
                    selected=Some((key,p["procedureSourceSpan"].clone(),step.to_owned(),binding));break 'search
                }
            }
            let Some((key,anchor,step,binding))=selected else{break plan};
            attempted.insert(key);
            let authored_operation=binding["operation"].as_str().unwrap();
            // The authored semantic operation may be an exact export, a
            // signed contract identity, or a signed applicability identity.
            // No fuzzy name inference: compatible actual input and output
            // roles must select exactly one current owned implementation.
            let exact=manifest.exports.contains_key(authored_operation);
            let mut candidates=Vec::new();
            for (name,export) in &manifest.exports{
                b.branch()?;
                if exact&&name!=authored_operation{continue}
                let Some(record)=self.source.record("mechanisms",&export.object.to_string(),b)?else{continue};
                let contract:Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
                if !exact&&contract.id!=authored_operation&&contract.applicability!=authored_operation{continue}
                if !contract.effects.is_empty()||!matches!(contract.owner_revision.as_str(),"self")&&contract.owner_revision!=self.source.revision(){continue}
                // invoke_metered constructs no retained derivative authority;
                // it may return native objects, but only authored output
                // projections enter this task. Ordinary publication remains
                // the consumer's independently verified delivery path.
                if binding["completion"]["resultPointer"].as_str().and_then(|p|pointer_port(p,&contract)).is_none()||
                    binding["observations"].as_array().into_iter().flatten().any(|r|r["resultPointer"].as_str().and_then(|p|pointer_port(p,&contract)).is_none()){continue}
                let Some(inputs)=make_inputs(raw,&binding,&contract,&facts,&roles,b)?else{continue};
                // Missing/contradicted preconditions defer the step rather
                // than invoking an irrelevant operation or inventing inputs.
                let mut applicable=true;
                for pre in &contract.preconditions{if contracts::predicate(pre,&inputs,b)?!=Truth::True{applicable=false;break}}
                if applicable{candidates.push((name.as_str(),export,contract,inputs));}
                if candidates.len()>1{break}
            }
            if candidates.len()!=1{continue}
            let (operation,export,contract,inputs)=candidates.pop().unwrap();
            let before=operative::digest("methodology-bound-plan/1",&plan)?;
            let call=json!({"operation":operation,"inputs":inputs,"revision":self.source.revision(),"seed":vec![0u8;32]});
            let current_work=b.limits.work;
            let reserved=b.work.saturating_add(current_work.saturating_sub(b.work)/2);
            b.limits.work=reserved;
            let outcome=self.invoke_metered(&call,b,cancel.clone());
            b.limits.work=current_work;
            let output=match outcome{
                Ok(output)=>output,
                Err(error)if ["E_RESOURCE","E_BUDGET","E_UNAVAILABLE","E_TYPE","E_SHAPE","E_CONSTRAINT","E_INDETERMINATE","E_LIMIT","E_CAPACITY","E_INCOMPATIBLE"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
                    b.check()?;
                    steps.push(json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,"state":"actual-operation-unavailable","observedCompletion":false,"independentlyAccepted":false}));
                    continue
                },Err(error)=>return Err(error)
            };
            if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision()||output["mechanism"]!=export.object.to_string()||
                output["validatedPure"]!=true||output["acquisitionGranted"]!=false{return Err("E_INTEGRITY: owned procedure operation receipt".into())}
            self.check_output_retention(&output["dependencies"],"local",cancel)?;
            let result=&output["result"];
            let mut next=facts.clone();
            let mut next_roles=roles.clone();
            let mut success=completion(raw,&binding,&contract,result,b)?;
            for row in binding["observations"].as_array().into_iter().flatten(){
                let (Some(field),Some(pointer))=(procedure::witnessed(raw,row,"field"),procedure::witnessed(raw,row,"resultPointer"))else{success=false;break};
                // Only an exact output role can be propagated as the typed
                // whole port. Nested members remain plain observed facts.
                let Some(output_role)=pointer_port(pointer,&contract)else{success=false;break};
                let Some(value)=result.pointer(pointer)else{success=false;break};
                if !output_shape(pointer,&contract,result,b)?||!observed(value,b)?||next.get(field).is_some()&&!next_roles.get(field).is_some(){success=false;break}
                let whole=pointer.strip_prefix('/').is_some_and(|s|!s.contains('/'));
                if whole{
                    if !shaped(value,output_role,b)?{success=false;break}
                    if let Some(prior)=next_roles.get(field){if prior.is_null()||serde_json::from_value::<Role>(prior.clone())?!=*output_role{success=false;break}}
                    next_roles[field]=serde_json::to_value(output_role)?;
                }else{
                    if next_roles.get(field).is_some_and(|r|!r.is_null()){success=false;break}
                    next_roles[field]=Value::Null;
                }
                next[field]=value.clone();
            }
            let receipt=json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,"mechanism":output["mechanism"],
                "namespace":output["namespace"],"revision":output["revision"],"contractChunk":export.contract.to_string(),"contractFingerprint":contract.fingerprint()?,
                "planBefore":before,"inputDigest":operative::digest("methodology-bound-input/1",&inputs)?,
                "resultDigest":operative::digest("methodology-bound-result/1",result)?,"actualReceiptDigest":operative::digest("methodology-bound-invocation/1",&output["receipt"])?,
                "observedCompletion":success,"independentlyAccepted":false});
            if success{
                facts=next;roles=next_roles;
                completed.push(json!({"procedureSourceSpan":anchor,"step":step}));
                // A new observed fact can make an earlier unavailable
                // binding applicable. The completed graph node is never rerun.
                attempted.clear();
            }
            steps.push(receipt);
        };
        Ok(json!({"schema":"asterion.methodology-bound-execution/1","sourceSha256":final_plan["sourceSha256"],"facts":facts,"completed":completed,
            "factRoles":roles,"steps":steps,"plan":final_plan,"canonicalTruth":false,"independentlyAccepted":false}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn exact_source_argument_and_actual_typed_result_required()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let raw="Method transform native.normalize amplitude literal 2 verified /result/ok eq true";
        let span=|s:&str|{let a=raw.find(s).unwrap();json!([a,a+s.len()])};
        let binding=json!({"step":"transform","stepSpan":span("transform"),"operation":"native.normalize","operationSpan":span("native.normalize"),
            "arguments":[{"port":"amplitude","portSpan":span("amplitude"),"from":"literal","fromSpan":span("literal"),
                "selector":"2","selectorSpan":span("2")}],
            "observations":[{"field":"verified","fieldSpan":span("verified"),"resultPointer":"/result/ok","resultPointerSpan":span("/result/ok")}],
            "completion":{"resultPointer":"/result/ok","resultPointerSpan":span("/result/ok"),"operator":"eq","operatorSpan":span("eq"),"value":"true","valueSpan":span("true")}});
        let role=json!({"semantic_id":"asterion:normalize/amplitude","native_type":"native:number","schema_revision":"1","shape":[],
            "unit":null,"frame":null,"orientation":null,"range":{"lower":null,"upper":null},"statuses":["known"]});
        let contract:Contract=serde_json::from_value(json!({"id":"normalize","version":1,"owner_revision":"self","inputs":{"amplitude":role},"outputs":{"result":{"semantic_id":"asterion:normalize/result","native_type":"native:record","schema_revision":"1","shape":[],
            "unit":null,"frame":null,"orientation":null,"range":{"lower":null,"upper":null},"statuses":["known"]}},
            "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},"reference_checks":[],"applicability":"normalize"}))?;
        assert_eq!(make_inputs(raw,&binding,&contract,&json!({}),&json!({}),&mut b)?,Some(json!({"amplitude":2})));
        assert!(completion(raw,&binding,&contract,&json!({"result":{"ok":true}}),&mut b)?);
        assert!(!completion(raw,&binding,&contract,&json!({"result":{"ok":false}}),&mut b)?);
        assert!(!completion(raw,&binding,&contract,&json!({"result":{"unrelated":true}}),&mut b)?);
        let mut invalid=binding.clone();invalid["arguments"][0]["selector"]=json!("9");
        assert!(make_inputs(raw,&invalid,&contract,&json!({}),&json!({}),&mut b)?.is_none());
        let hash=format!("{:x}",<sha2::Sha256 as sha2::Digest>::digest(raw.as_bytes()));
        let intent=json!({"schema":"asterion.creator-authored-procedure-synthesis/3","sourceRoot":hash,"canonicalTruth":false,"independentlyAccepted":false,
            "procedures":[{"procedure":"Method","procedureSourceSpan":span("Method"),"ordering":{"strictEdges":[]},"operationBindings":[binding]}]});
        let plan=procedure::plan(raw,&intent,&json!({}),&json!([]),&mut b)?;
        assert_eq!(plan["procedures"][0]["readyUnderKnownFacts"],json!(["transform"]));
        Ok(())
    }
}
