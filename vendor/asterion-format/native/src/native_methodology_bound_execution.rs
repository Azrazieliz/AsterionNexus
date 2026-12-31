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

/// Extract only actual source-authorized result projections. An alternative
/// that satisfies the completion predicate but cannot transfer all declared
/// typed observations is not a completed procedure step.
fn consequences(raw:&str,binding:&Value,contract:&Contract,result:&Value,facts:&Value,roles:&Value,b:&mut Budget<'_>)->Result<Option<(Value,Value)>>{
    if !completion(raw,binding,contract,result,b)?{return Ok(None);}
    let mut next=serde_json::Map::new();let mut next_roles=serde_json::Map::new();
    for row in binding["observations"].as_array().into_iter().flatten(){
        let (Some(field),Some(pointer))=(procedure::witnessed(raw,row,"field"),procedure::witnessed(raw,row,"resultPointer"))else{return Ok(None)};
        let Some(output_role)=pointer_port(pointer,contract)else{return Ok(None)};
        let Some(value)=result.pointer(pointer)else{return Ok(None)};
        if !output_shape(pointer,contract,result,b)?||!observed(value,b)?||facts.get(field).is_some()&&roles.get(field).is_none(){return Ok(None);}
        let prior_role=next_roles.get(field).or_else(||roles.get(field));
        let whole=pointer.strip_prefix('/').is_some_and(|s|!s.contains('/'));
        if whole{
            if !shaped(value,output_role,b)?{return Ok(None);}
            if let Some(prior)=prior_role{if prior.is_null()||serde_json::from_value::<Role>(prior.clone())?!=*output_role{return Ok(None);}}
            next_roles.insert(field.to_owned(),serde_json::to_value(output_role)?);
        }else{
            if prior_role.is_some_and(|r|!r.is_null()){return Ok(None);}
            next_roles.insert(field.to_owned(),Value::Null);
        }
        next.insert(field.to_owned(),value.clone());
    }
    Ok(Some((Value::Object(next),Value::Object(next_roles))))
}
/// Keep only one successful projected fact state. Exact equivalent signed
/// operations can complete an authored semantic binding, but incompatible
/// successful consequences must never be merged or ranked aesthetically.
#[derive(Default)]struct Alternatives{chosen:Option<(usize,Value,Value)>,conflict:bool,successes:usize}
impl Alternatives{
    fn add(&mut self,ordinal:usize,actual:Option<(Value,Value)>){
        let Some((facts,roles))=actual else{return};self.successes+=1;
        if let Some((_,prior,prior_roles))=&self.chosen{
            if *prior!=facts||*prior_roles!=roles{self.conflict=true;}
        }else{self.chosen=Some((ordinal,facts,roles));}
    }
    fn take(self)->Option<(usize,Value,Value)>{if self.conflict{None}else{self.chosen}}
}

use crate::knowledge_methodology_alternatives as trial;
fn override_literal(raw:&str,binding:&Value,contract:&Contract,inputs:&Value,policy:&Value,value:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if binding["operation"]!=policy["operation"]||contract.fingerprint()?!=policy["contractFingerprint"].as_str().unwrap_or(""){return Ok(None)}
    let port=operative::field(policy,"inputPort")?;
    // Domain-specific scalar ports such as the actual E04 frameRate
    // are not named native:number. Require an exact scalar source literal,
    // a non-tensor non-handle port and native admission of every trial.
    let Some(role)=contract.inputs.get(port).filter(|r|r.shape.is_empty()&&!r.native_type.contains("handle"))else{return Ok(None)};
    let mut args=binding["arguments"].as_array().into_iter().flatten().filter(|r|r["port"]==port);
    let Some(arg)=args.next()else{return Ok(None)};
    if args.next().is_some()||procedure::witnessed(raw,arg,"from")!=Some("literal")||
        procedure::witnessed(raw,arg,"port")!=Some(port){return Ok(None)}
    let Some(original)=procedure::witnessed(raw,arg,"selector").and_then(literal)else{return Ok(None)};
    if !trial::value_equal(&original,&policy["baseline"])?||!trial::value_equal(&inputs[port],&original)?||
        !shaped(value,role,b)?{return Ok(None)}
    let mut next=inputs.clone();next[port]=value.clone();
    for pre in &contract.preconditions{if contracts::predicate(pre,&next,b)?!=Truth::True{return Ok(None)}}
    Ok(Some(next))
}
impl NativeSession{
    fn procedure_trial_receiver(&self,operation:&str,contract:&Contract,closure:String)->Result<Value>{
        let profile=self.source.reader.manifest().manifest.profile.ok_or("E_SCOPE: native procedure receiver")?;
        let sha=self.source.reader.preserved_sha256().ok_or("E_INTEGRITY: exact preserved production package")?;
        let number=match profile{Profile::Executable(n @ 3..=7)=>n,_=>return Err("E_SCOPE: nonvisual producer only".into())};
        Ok(json!({"profile":format!("E{number:02}"),"namespace":self.source.namespace(),"revision":self.source.revision(),
            "sha256":sha.to_string(),"operation":operation,"contractFingerprint":contract.fingerprint()?,"closure":closure,"implementation":trial::implementation_digest()}))
    }
    /// Typed information for authoring a signed trial against an existing
    /// exact native export. It grants no operation, setting or evidence.
    pub(super) fn methodology_alternative_contract(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let operation=operative::field(q,"operation")?;
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_SCOPE: exact signed export")?;
        let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_SCOPE: exact native mechanism")?;
        let contract:Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!matches!(contract.owner_revision.as_str(),"self")&&contract.owner_revision!=self.source.revision(){
            return Err("E_PERMISSION: current pure procedure contract only".into())
        }
        let receiver=self.procedure_trial_receiver(operation,&contract,export.closure.to_string())?;
        Ok(json!({"receiver":receiver,"inputRoles":contract.inputs,"outputRoles":contract.outputs,"qualityAccepted":false}))
    }
    /// One actual sandboxed pure invocation on an immutable held-out pair.
    /// No candidate, source or control is learned or selected by this entry.
    pub(super) fn methodology_alternative_trial(&self,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let policy=&q["policy"];let validated=trial::validate(policy)?;
        let raw=q["source"].as_str().ok_or("E_TYPE: exact written source")?;
        let plan_source=&q["intent"];let root=format!("{:x}",<sha2::Sha256 as sha2::Digest>::digest(raw.as_bytes()));
        if policy["sourceSha256"]!=root||plan_source["sourceRoot"]!=root{return Err("E_STALE: exact authored procedure source".into())}
        let a=trial::hash(&q["inputSha256"])?;
        let (z,work,lineage)=validated.cases.get(a).ok_or("E_SCOPE: signed independent case")?;
        let input=trial::case_doc(operative::field(q,"inputOriginal")?,a,trial::CASE,work,lineage)?;
        let target=trial::case_doc(operative::field(q,"controlOriginal")?,z,trial::CONTROL,work,lineage)?;
        let facts=&input["facts"];let roles=&input["factRoles"];let completed=&input["completed"];
        if !facts.is_object()||!roles.is_object()||!completed.is_array(){return Err("E_TYPE: observed held-case facts".into())}
        let plan=procedure::plan(raw,plan_source,facts,completed,b)?;
        let anchor=&policy["procedureSourceSpan"];let step=operative::field(policy,"step")?;
        let ready=plan["procedures"].as_array().into_iter().flatten().any(|r|r["procedureSourceSpan"]==*anchor&&
            r["readyUnderKnownFacts"].as_array().is_some_and(|a|a.iter().any(|v|v==step))&&
            r["reportedCompletionConflicts"].as_array().is_some_and(Vec::is_empty)&&r["cycleOrDependentSteps"].as_array().is_some_and(Vec::is_empty));
        if !ready{return Err("E_EVIDENCE: authored step not ready in independent case".into())}
        let mut rows=plan_source["procedures"].as_array().into_iter().flatten().filter(|r|r["procedureSourceSpan"]==*anchor);
        let authored=rows.next().ok_or("E_SCOPE: exact authored procedure")?;
        if rows.next().is_some(){return Err("E_SCOPE: ambiguous authored procedure".into())}
        let binding=matching_step(raw,authored,step).ok_or("E_SCOPE: exact source-bound step")?;
        let operation=operative::field(policy,"operation")?;
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_SCOPE: exact signed native operation export")?;
        let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_SCOPE: exact retained mechanism")?;
        let contract:Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!matches!(contract.owner_revision.as_str(),"self")&&contract.owner_revision!=self.source.revision(){
            return Err("E_PERMISSION: current pure procedure alternative".into())
        }
        let receiver=self.procedure_trial_receiver(operation,&contract,export.closure.to_string())?;
        if receiver["profile"]!=policy["consumer"]||receiver["contractFingerprint"]!=policy["contractFingerprint"]{
            return Err("E_STALE: exact typed trial receiver".into())
        }
        let base=make_inputs(raw,&binding,&contract,facts,roles,b)?.ok_or("E_TYPE: actual independent typed inputs")?;
        trial::candidate_index(validated.values,&q["parameter"])?;
        let inputs=override_literal(raw,&binding,&contract,&base,policy,&q["parameter"],b)?.ok_or("E_SCOPE: source-owned literal trial")?;
        let pointer=operative::field(policy,"outputPointer")?;
        let output_role=pointer_port(pointer,&contract).ok_or("E_SCOPE: exact signed output projection")?;
        if policy["metric"]=="absolute-native-unit-error"&&(!trial::scalar_role(output_role)||
            pointer.strip_prefix('/').is_none_or(|s|s.contains('/'))){
            return Err("E_SCOPE: physical-unit error requires a complete native scalar role".into())
        }
        // Nested observed values have no invented unit or role. Their
        // independently held control names the exact projection and the whole
        // signed parent output role. The native result is checked below.
        if target["role"]!=serde_json::to_value(output_role)?||target["resultPointer"]!=pointer{
            return Err("E_TYPE: control projection differs from signed native role".into())
        }
        trial::loss(policy,&target["desired"],&target["desired"])?;
        let output=self.invoke_metered(&json!({"operation":operation,"inputs":inputs,"revision":self.source.revision(),"seed":vec![0u8;32]}),b,cancel.clone())?;
        if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision()||output["mechanism"]!=export.object.to_string()||
            output["validatedPure"]!=true||output["acquisitionGranted"]!=false{return Err("E_INTEGRITY: exact native trial receipt".into())}
        self.check_output_retention(&output["dependencies"],"local",cancel)?;
        let result=&output["result"];
        let actual=consequences(raw,&binding,&contract,result,facts,roles,b)?;
        let comparable=result.pointer(pointer).filter(|v|!v.is_null());
        let observed_completion=actual.is_some()&&output_shape(pointer,&contract,result,b)?&&
            comparable.is_some_and(|v|trial::loss(policy,v,&target["desired"]).is_ok());
        let consequence_digest=actual.map(|(observed,observed_roles)|
            operative::digest("methodology-bound-consequences/1",&json!([observed,observed_roles]))).transpose()?;
        if observed_completion{trial::loss(policy,comparable.unwrap(),&target["desired"])?;}
        Ok(json!({"inputSha256":a,"controlSha256":z,"work":work,"independentWorkRoot":lineage,"parameter":q["parameter"],"receiver":receiver,
            "policyDigest":trial::policy_digest(policy)?,"actual":if observed_completion{comparable.unwrap().clone()}else{Value::Null},"desired":target["desired"],
            "baselineInputDigest":operative::digest("methodology-bound-input/1",&base)?,"inputDigest":operative::digest("methodology-bound-input/1",&inputs)?,"resultDigest":operative::digest("methodology-bound-result/1",result)?,
            "receiptDigest":operative::digest("methodology-bound-invocation/1",&output["receipt"])?,"consequenceDigest":consequence_digest,
            "observedCompletion":observed_completion,"validatedPure":true,"qualityAccepted":false}))
    }

    fn selected_procedure_inputs(&self,q:&Value,raw:&str,anchor:&Value,step:&str,binding:&Value,contract:&Contract,base:&Value,
                                 operation:&str,closure:String,b:&mut Budget<'_>)->Result<Option<(Value,Value)>>{
        let consumer=match self.source.reader.manifest().manifest.profile{Some(Profile::Executable(n @ 3..=7))=>format!("E{n:02}"),_=>return Ok(None)};
        let mut rows=q["procedureAlternatives"].as_array().into_iter().flatten().filter(|r|r["policy"]["procedureSourceSpan"]==*anchor&&
            r["policy"]["step"]==step&&r["policy"]["operation"]==operation&&r["policy"]["consumer"]==consumer);
        let Some(row)=rows.next()else{return Ok(None)};
        if rows.next().is_some(){return Ok(None)}
        let policy=&row["policy"];
        let Ok(receiver)=self.procedure_trial_receiver(operation,contract,closure)else{return Ok(None)};
        if policy["consumer"]!=receiver["profile"]||policy["sourceSha256"]!=format!("{:x}",<sha2::Sha256 as sha2::Digest>::digest(raw.as_bytes())){return Ok(None)}
        let Ok(Some(value))=trial::selected(policy,&row["estimate"],&receiver)else{return Ok(None)};
        if trial::value_equal(value,&policy["baseline"])?{return Ok(None)}
        let Some(inputs)=override_literal(raw,binding,contract,base,policy,value,b)?else{return Ok(None)};
        Ok(Some((inputs,json!({"field":row["field"],"parameter":value,"policyDigest":trial::policy_digest(policy)?,"receiver":receiver,"independentlyAccepted":false}))))
    }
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
        let mut attempted=BTreeSet::new();let mut exhausted_exact=BTreeSet::new();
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
            attempted.insert(key.clone());
            let authored_operation=binding["operation"].as_str().unwrap();
            // The authored semantic operation may be an exact export, a
            // signed contract identity, or a signed applicability identity.
            // Exact named export is never substituted. An explicitly named
            // semantic identity may have several *fully equivalent* pure
            // implementations. Different signed contracts or actual inputs
            // remain ambiguity; no fuzzy mapping or new authored alternative.
            let exact=manifest.exports.contains_key(authored_operation);
            let mut candidates=Vec::new();let mut distinct=BTreeSet::new();let mut shared:Option<(Contract,Value,String)>=None;let mut ambiguous=false;
            for (name,export) in &manifest.exports{
                b.branch()?;
                if exact&&name!=authored_operation{continue}
                let Some(record)=self.source.record("mechanisms",&export.object.to_string(),b)?else{continue};
                let contract:Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
                if !exact&&contract.id!=authored_operation&&contract.applicability!=authored_operation{continue}
                if !contract.effects.is_empty()||!matches!(contract.owner_revision.as_str(),"self")&&contract.owner_revision!=self.source.revision(){continue}
                if binding["completion"]["resultPointer"].as_str().and_then(|p|pointer_port(p,&contract)).is_none()||
                    binding["observations"].as_array().into_iter().flatten().any(|r|r["resultPointer"].as_str().and_then(|p|pointer_port(p,&contract)).is_none()){continue}
                let Some(inputs)=make_inputs(raw,&binding,&contract,&facts,&roles,b)?else{continue};
                let mut applicable=true;
                for pre in &contract.preconditions{if contracts::predicate(pre,&inputs,b)?!=Truth::True{applicable=false;break}}
                if !applicable{continue;}
                let fingerprint=contract.fingerprint()?;
                if let Some((_,prior,prior_fingerprint))=&shared{
                    if prior_fingerprint!=&fingerprint||prior!=&inputs{ambiguous=true;break;}
                }else{shared=Some((contract,inputs,fingerprint));}
                // Several names may export the exact same immutable
                // mechanism/contract/closure. They are aliases, not separate
                // trials or independent evidence.
                if distinct.insert((export.object,export.contract,export.closure)){candidates.push((name.as_str(),export));}
            }
            if ambiguous{
                steps.push(json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"state":"ambiguous-incompatible-signed-implementations","observedCompletion":false,"independentlyAccepted":false}));
                continue;
            }
            let Some((contract,inputs,fingerprint))=shared else{continue};
            let before=operative::digest("methodology-bound-plan/1",&plan)?;
            let input_digest=operative::digest("methodology-bound-input/1",&inputs)?;
            // Irrelevant new task facts should not cause the same pure
            // failed or contradictory binding to run endlessly. Include
            // every destination fact's current value and type, because
            // these can change whether a result is safe to propagate.
            let destinations=binding["observations"].as_array().into_iter().flatten().map(|row|{
                let field=row["field"].as_str().unwrap_or("");json!([field,facts.get(field).is_some(),facts.get(field),roles.get(field).is_some(),roles.get(field)])
            }).collect::<Vec<_>>();
            let roster=candidates.iter().map(|(name,export)|json!([name,export.object.to_string(),export.contract.to_string(),export.closure.to_string()])).collect::<Vec<_>>();
            let attempt_digest=operative::digest("methodology-bound-exact-attempt/1",&json!([key,input_digest,fingerprint,roster,destinations]))?;
            if exhausted_exact.contains(&attempt_digest){continue;}
            let current_work=b.limits.work;
            // Keep the existing half-work reservation for subsequent real
            // production and conditional reevaluation. Share the actual
            // granted trial budget across applicable equivalents; no fixed
            // alternative count ceiling or full task restart.
            let trial_end=b.work.saturating_add(current_work.saturating_sub(b.work)/2);
            let total=candidates.len();let mut records=Vec::new();let mut alternatives=Alternatives::default();let mut unavailable=0usize;
            let _retained_inputs=if total>1{let facts_bytes=crate::native_program::value_bytes(&facts,b.limits.memory_bytes,0)?;let roles_bytes=crate::native_program::value_bytes(&roles,b.limits.memory_bytes,0)?;
                let extent=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?.checked_add(facts_bytes).and_then(|v|v.checked_add(roles_bytes))
                .ok_or("E_LIMIT: retained equivalent-operation context")?;
                match self.reserve_external(extent){Ok(held)=>Some(held),Err(error) if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
                    steps.push(json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"state":"equivalent-implementation-admission-unavailable","observedCompletion":false,"independentlyAccepted":false}));continue;
                },Err(error)=>return Err(error)}
            }else{None};
            let mut retained_choice=None;let mut witnessed_consequence:Option<String>=None;
            for (ordinal,(operation,export)) in candidates.into_iter().enumerate(){
                let selected_input=if exact{self.selected_procedure_inputs(q,raw,&anchor,&step,&binding,&contract,&inputs,operation,export.closure.to_string(),b)?}else{None};
                let mut actual_inputs=selected_input.as_ref().map(|r|r.0.clone()).unwrap_or_else(||inputs.clone());
                let mut selected_evidence=selected_input.map(|r|r.1);
                let mut call=json!({"operation":operation,"inputs":actual_inputs,"revision":self.source.revision(),"seed":vec![0u8;32]});
                let remaining=trial_end.saturating_sub(b.work);let share=remaining/(total-ordinal)as u64;
                if share==0{
                    unavailable+=1;records.push((ordinal,json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,
                        "state":"actual-operation-unavailable","candidateCompletionObserved":false,"observedCompletion":false,"independentlyAccepted":false})));continue;
                }
                let full_end=b.work.saturating_add(share);
                b.limits.work=if selected_evidence.is_some(){b.work.saturating_add(share/2)}else{full_end};
                let mut outcome=self.invoke_metered(&call,b,cancel.clone());
                // A learned setting does not suppress the original authored
                // procedure when it cannot complete on this new input.
                if selected_evidence.is_some(){
                    b.limits.work=full_end;
                    let retry=match &outcome{
                        Ok(v) if v["validatedPure"]==true&&v["acquisitionGranted"]==false=>
                            consequences(raw,&binding,&contract,&v["result"],&facts,&roles,b)?.is_none(),
                        Err(error)=>["E_RESOURCE","E_BUDGET","E_UNAVAILABLE","E_TYPE","E_SHAPE","E_CONSTRAINT","E_INDETERMINATE","E_LIMIT","E_CAPACITY","E_INCOMPATIBLE"].iter().any(|p|error.to_string().starts_with(p)),
                        _=>false
                    };
                    if retry{b.limits.work=full_end;b.check()?;actual_inputs=inputs.clone();call["inputs"]=actual_inputs.clone();selected_evidence=None;
                        outcome=self.invoke_metered(&call,b,cancel.clone());}
                }
                b.limits.work=current_work;
                let output=match outcome{
                    Ok(output)=>output,
                    Err(error)if ["E_RESOURCE","E_BUDGET","E_UNAVAILABLE","E_TYPE","E_SHAPE","E_CONSTRAINT","E_INDETERMINATE","E_LIMIT","E_CAPACITY","E_INCOMPATIBLE"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
                        b.check()?;unavailable+=1;records.push((ordinal,json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,
                            "state":"actual-operation-unavailable","candidateCompletionObserved":false,"observedCompletion":false,"independentlyAccepted":false})));continue;
                    },Err(error)=>return Err(error)
                };
                if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision()||output["mechanism"]!=export.object.to_string()||
                    output["validatedPure"]!=true||output["acquisitionGranted"]!=false{return Err("E_INTEGRITY: owned procedure operation receipt".into())}
                self.check_output_retention(&output["dependencies"],"local",cancel)?;
                let result=&output["result"];
                let actual=consequences(raw,&binding,&contract,result,&facts,&roles,b)?;
                let success=actual.is_some();
                // Only exact typed facts needed by the source survive the
                // choice; do not retain all alternative results or outputs.
                let projection_digest=actual.as_ref().map(|(f,r)|operative::digest("methodology-bound-consequences/1",&json!([f,r]))).transpose()?;
                let result_digest=operative::digest("methodology-bound-result/1",result)?;
                let actual_receipt_digest=operative::digest("methodology-bound-invocation/1",&output["receipt"])?;
                if let Some(digest)=&projection_digest{
                    if let Some(prior)=&witnessed_consequence{if prior!=digest{alternatives.conflict=true;}}
                    else{witnessed_consequence=Some(digest.clone());}
                }
                if total>1&&alternatives.chosen.is_none(){if let Some((f,r))=&actual{
                    let extent=crate::native_program::value_bytes(f,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(r,b.limits.memory_bytes,0)?)
                        .ok_or("E_LIMIT: retained source-bound operation consequences")?;
                    match self.reserve_external(extent){Ok(held)=>retained_choice=Some(held),Err(error) if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
                        unavailable+=1;records.push((ordinal,json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,
                            "state":"actual-consequence-retention-unavailable","candidateCompletionObserved":true,"observedCompletion":false,"independentlyAccepted":false,
                            "contractFingerprint":fingerprint,"inputDigest":input_digest,"consequenceDigest":projection_digest,"resultDigest":result_digest,"actualReceiptDigest":actual_receipt_digest})));if alternatives.conflict{break;}continue;
                    },Err(error)=>return Err(error)};
                }}
                alternatives.add(ordinal,actual);
                let receipt=json!({"procedureSourceSpan":anchor,"step":step,"authoredOperation":authored_operation,"operation":operation,"mechanism":output["mechanism"],
                    "namespace":output["namespace"],"revision":output["revision"],"contractChunk":export.contract.to_string(),"contractFingerprint":fingerprint,
                    "planBefore":before,"inputDigest":operative::digest("methodology-bound-input/1",&actual_inputs)?,"resultDigest":result_digest,
                    "selectedProcedureAlternative":selected_evidence,
                    "actualReceiptDigest":actual_receipt_digest,"consequenceDigest":projection_digest,
                    "candidateCompletionObserved":success,"observedCompletion":false,"independentlyAccepted":false});
                records.push((ordinal,receipt));
                if alternatives.conflict{break;}
            }
            let all_tried=records.len()==total;
            let conflict=alternatives.conflict;let successes=alternatives.successes;
            let picked=alternatives.take();let selected=picked.as_ref().map(|(n,_,_)|*n);
            if selected.is_none()&&(conflict||all_tried&&unavailable==0){exhausted_exact.insert(attempt_digest);}

            let reason=if conflict{"conflicting-observed-consequences"}else if selected.is_none(){"no-observed-completion"}else if total==1{"exact-single-implementation"}
                else if unavailable>0{"available-completion-not-comparative-superiority"}else if successes==1{"unique-observed-completion"}else{"identical-authored-consequences"};
            if let Some((_,next,next_roles))=picked{
                // Only the chosen delta is installed. No alternative can
                // rewrite a host observation or retain a conflicting fact.
                let Value::Object(next)=next else{unreachable!()};let Value::Object(next_roles)=next_roles else{unreachable!()};
                facts.as_object_mut().unwrap().extend(next);
                roles.as_object_mut().unwrap().extend(next_roles);
                completed.push(json!({"procedureSourceSpan":anchor,"step":step}));
                // A new observed fact can make an earlier unavailable
                // binding applicable. The completed graph node is never rerun.
                attempted.clear();
            }
            drop(retained_choice);
            for (index,mut receipt) in records{
                receipt["observedCompletion"]=json!(selected==Some(index));
                receipt["selection"]=json!(reason);receipt["equivalentImplementationCount"]=json!(total);
                receipt["completeComparison"]=json!(unavailable==0&&all_tried);receipt["comparativeQualityEstablished"]=json!(false);
                steps.push(receipt);
            }
        };
        Ok(json!({"schema":"asterion.methodology-bound-execution/1","sourceSha256":final_plan["sourceSha256"],"facts":facts,"completed":completed,
            "factRoles":roles,"steps":steps,"plan":final_plan,"canonicalTruth":false,"independentlyAccepted":false}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn signed_methodology_bound_operations_resume_after_exact_source_reopening()->Result<()>{
        use neutral::{closure::Edge,identity::{DependencyClass,Export,Genesis,RevisionManifest}};
        use ed25519_dalek::SigningKey;
        use sha2::{Digest as HashDigest,Sha256};
        use std::fs;
        // Anonymous disposable fixture. The native operation returns its
        // actual immutable argument buffer through Wasm; the authored
        // procedure is not a musical/vocal production model or initial K02.
        // The ABI passes a CBOR array of input handles, not the input
        // itself. Read its one-element vector into Wasm memory and return
        // the input handle decoded from the vector's second byte.
        const ECHO:&[u8]=b"\0asm\x01\0\0\0\x01\x0e\x02\x60\x04\x7f\x7e\x7f\x7f\x01\x7f\x60\x01\x7f\x01\x7f\x02\x1a\x01\x11asterion.native/1\x04read\0\0\x03\x02\x01\x01\x05\x03\x01\0\x01\x07\x13\x02\x06invoke\0\x01\x06memory\x02\0\x0a\x14\x01\x12\0\x20\0\x42\0\x41\0\x41\x02\x10\0\x1a\x41\x01\x2d\0\0\x0b";
        let directory=tempfile::tempdir()?;
        let source_path=directory.path().join("anonymous-methodology.asterion");
        let receiver_path=directory.path().join("anonymous-receiver.asterion");
        let source_ns=NamespaceId::mint()?;
        let receiver_ns=NamespaceId::mint()?;
        let source_key=SigningKey::from_bytes(&[101;32]);
        let receiver_key=SigningKey::from_bytes(&[102;32]);
        let public=|k:&SigningKey|k.verifying_key().to_bytes().iter().map(|b|format!("{b:02x}")).collect::<String>();
        let mut trust=TrustedKeys::default();
        trust.keys.insert(source_ns,BTreeSet::from([source_key.verifying_key().to_bytes()]));
        trust.keys.insert(receiver_ns,BTreeSet::from([receiver_key.verifying_key().to_bytes()]));
        let signal=Arc::new(AtomicBool::new(false));
        let raw="Method capture echo amplitude literal 42 observed /amplitude eq checkpoint proceed equals true consume fact transferred present";
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        // Token witnesses must match the exact literal, not a keyword match
        // in a longer source token. Offsets are actual UTF-8 byte positions.
        let token=|word:&str| {
            let start=raw.match_indices(word).find(|(i,_)|{
                let z=*i+word.len();
                (*i==0||raw.as_bytes()[*i-1]==b' ')&&(z==raw.len()||raw.as_bytes()[z]==b' ')
            }).expect("fixture source token").0;
            json!([start,start+word.len()])
        };
        let guard="proceed equals true";
        let guard_start=raw.find(guard).unwrap();
        let guard_span=json!([guard_start,guard_start+guard.len()]);
        let guard_binding=json!({"field":"proceed","fieldSpan":token("proceed"),"operator":"equals","operatorSpan":token("equals"),
            "value":"true","valueSpan":token("true")});
        let edge=|before:&str,after:&str,conditional:bool|{
            let mut witness=json!({"sourceRoot":root,"procedureSpan":token("Method"),"beforeSpan":token(before),"afterSpan":token(after)});
            if conditional{witness["conditionSpan"]=guard_span.clone();witness["conditionBinding"]=guard_binding.clone();}
            json!({"before":before,"after":after,"sourceWitness":witness})
        };
        let binding=|step:&str,from:&str,selector:&str,destination:&str,operator:&str,value:&str|{
            json!({"step":step,"stepSpan":token(step),"operation":"echo","operationSpan":token("echo"),
                "arguments":[{"port":"amplitude","portSpan":token("amplitude"),"from":from,"fromSpan":token(from),
                    "selector":selector,"selectorSpan":token(selector)}],
                "observations":[{"field":destination,"fieldSpan":token(destination),"resultPointer":"/amplitude","resultPointerSpan":token("/amplitude")}],
                "completion":{"resultPointer":"/amplitude","resultPointerSpan":token("/amplitude"),"operator":operator,
                    "operatorSpan":token(operator),"value":value,"valueSpan":token(value)}})
        };
        let intent=json!({"schema":"asterion.creator-authored-procedure-synthesis/3","sourceRoot":root,
            "canonicalTruth":false,"independentlyAccepted":false,"procedures":[{"procedure":"Method","procedureSourceSpan":token("Method"),
                "ordering":{"strictEdges":[edge("capture","checkpoint",false)]},
                "conditionalOrdering":[{"condition":guard,"conditionSourceSpan":guard_span,"conditionBinding":guard_binding,
                    "orderingIfApplicable":{"strictEdges":[edge("checkpoint","consume",true)]}}],
                "operationBindings":[binding("capture","literal","42","observed","eq","42"),binding("consume","fact","observed","transferred","present","true")]}]});
        // Independently sign and reopen the source. Its literal, exact
        // source witnesses and dynamic procedure are supplied by the file.
        let record_id=SemanticId::mint(source_ns)?;
        let mut writer=Writer::create(&source_path,ReadLimits::default())?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(source_ns,"disposable authored procedure test",&source_key)?.bytes()?)?;
        let mut manifest=RevisionManifest::new(source_ns,genesis,Some(Profile::Knowledge(2)))?;
        let record=json!({"id":record_id.to_string(),"kind":"Object","type":"fixture:authored-methodology",
            "payload":{"source":raw,"intent":intent}});
        let data=neutral::cbor::encode(&native_value(&record)?,Default::default())?;
        let object=writer.put(ChunkKind::OBJECT,&data)?;
        let table=MerkleMap{root:None}.insert(&mut writer,&record_id.key(),object)?;
        manifest.semantic_roots.insert("objects".into(),table.root.ok_or("fixture source index")?);
        let source_revision=manifest.digest()?.to_string();
        writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(source_ns,1),&source_key)?,|m|trust.authorize(m),&signal)?;
        drop(writer);
        // Independently signed receiver with one actual executable WASM
        // export and transparent typed scalar contract. No fixture result
        // value is written into the guest; it returns its exact input.
        let mut writer=Writer::create(&receiver_path,ReadLimits::default())?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(receiver_ns,"disposable procedural receiver test",&receiver_key)?.bytes()?)?;
        let mut manifest=RevisionManifest::new(receiver_ns,genesis,Some(Profile::Executable(6)))?;
        let code=writer.put(ChunkKind::NATIVE,ECHO)?;
        let role=json!({"semantic_id":"fixture:echo/amplitude","native_type":"native:number","schema_revision":"1",
            "shape":[],"unit":null,"frame":null,"orientation":null,"range":{"lower":null,"upper":null},"statuses":["known"]});
        let contract=json!({"id":"fixture.echo/1","version":1,"owner_revision":"self","inputs":{"amplitude":role},
            "outputs":{"amplitude":role},"effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
            "fidelity":{},"reference_checks":[],"applicability":"fixture-echo"});
        let mechanism_id=SemanticId::mint(receiver_ns)?;
        let mechanism=json!({"id":mechanism_id.to_string(),"kind":"Mechanism","type":"fixture:echo",
            "payload":{"abi":operative::sandbox::ABI,"body":{"chunk":code.to_string()},"entry":"invoke","imports":["read"],"contract":contract}});
        let data=neutral::cbor::encode(&native_value(&mechanism)?,Default::default())?;
        let mechanism_chunk=writer.put(ChunkKind::MECHANISM,&data)?;
        let table=MerkleMap{root:None}.insert(&mut writer,&mechanism_id.key(),mechanism_chunk)?;
        manifest.semantic_roots.insert("mechanisms".into(),table.root.ok_or("fixture mechanism index")?);
        let encoded_contract=neutral::cbor::encode(&native_value(&contract)?,Default::default())?;
        let contract_chunk=writer.put(ChunkKind::NATIVE,&encoded_contract)?;
        let closure=writer.put(ChunkKind::CLOSURE,&neutral::closure::Closure{operation:"echo".into(),roots:vec![
            Edge{target:ChunkRef{digest:mechanism_chunk,kind:ChunkKind::MECHANISM,raw_bytes:data.len()as u64},class:DependencyClass::Operative,scope:"echo".into()},
            Edge{target:ChunkRef{digest:code,kind:ChunkKind::NATIVE,raw_bytes:ECHO.len()as u64},class:DependencyClass::Operative,scope:"echo".into()}
        ]}.bytes()?)?;
        manifest.exports.insert("echo".into(),Export{object:mechanism_id,contract:contract_chunk,closure,policy:native_value(&json!({}))?});
        let receiver_revision=manifest.digest()?.to_string();
        writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(receiver_ns,1),&receiver_key)?,|m|trust.authorize(m),&signal)?;
        drop(writer);
        let source_bytes=fs::read(&source_path)?;let receiver_bytes=fs::read(&receiver_path)?;
        let source_options=json!({"trustedKeys":{source_ns.to_string():[public(&source_key)]},"compute":true,"edit":false,
            "revision":source_revision,"preservedBaselineSha256":format!("{:x}",Sha256::digest(&source_bytes))});
        let receiver_options=json!({"trustedKeys":{receiver_ns.to_string():[public(&receiver_key)]},"compute":true,"edit":false,
            "revision":receiver_revision,"preservedBaselineSha256":format!("{:x}",Sha256::digest(&receiver_bytes))});
        let open_source=||->Result<Value>{
            let source=NativeSession::open(&source_path,&source_options)?;
            let mut budget=Budget::new(Limits::default(),&signal);
            Ok(source.source.record("objects",&record_id.to_string(),&mut budget)?.ok_or("reopened authored source")?["payload"].clone())
        };
        let payload=open_source()?;
        let mut request=json!({"method":"nativeMethodologyTask","mode":"execute-bound-step","expected":receiver_revision,
            "source":payload["source"],"intent":payload["intent"],"facts":{},"completed":[]});
        let first={
            let mut receiver=NativeSession::open(&receiver_path,&receiver_options)?;
            receiver.request(&request,signal.clone())?
        };
        assert_eq!(first["facts"]["observed"],42);
        assert!(first["facts"].get("transferred").is_none());
        assert_eq!(first["steps"].as_array().unwrap().len(),1);
        assert_eq!(first["steps"][0]["observedCompletion"],true);
        assert!(first["steps"][0]["actualReceiptDigest"].as_str().is_some());
        assert_eq!(first["completed"].as_array().unwrap().len(),1);
        assert_eq!(first["plan"]["procedures"][0]["conditionStates"][0]["state"],"unknown-condition");
        // Host interruption: actually write the operation checkpoint, drop
        // the earlier session, reopen the exact source and its receiver.
        let journal=directory.path().join("checkpoint.json");
        fs::write(&journal,serde_json::to_vec(&first)?)?;
        let reopened:Value=serde_json::from_slice(&fs::read(&journal)?)?;
        assert_eq!(reopened,first);
        let payload_again=open_source()?;
        assert_eq!(payload,payload_again);
        request["source"]=payload_again["source"].clone();request["intent"]=payload_again["intent"].clone();
        request["facts"]=reopened["facts"].clone();
        request["facts"]["proceed"]=json!(true);
        request["factRoles"]=reopened["factRoles"].clone();
        request["completed"]=reopened["completed"].clone();
        request["completed"].as_array_mut().unwrap().push(json!({"procedureSourceSpan":token("Method"),"step":"checkpoint"}));
        let mut receiver=NativeSession::open(&receiver_path,&receiver_options)?;
        let next=receiver.request(&request,signal.clone())?;
        assert_eq!(next["facts"]["transferred"],42);
        assert_eq!(next["factRoles"]["transferred"],first["factRoles"]["observed"]);
        assert_eq!(next["steps"].as_array().unwrap().len(),1);
        assert_eq!(next["steps"][0]["step"],"consume");
        assert_eq!(next["steps"][0]["observedCompletion"],true);
        assert!(next["steps"][0]["actualReceiptDigest"].as_str().is_some());
        assert_eq!(next["completed"].as_array().unwrap().len(),3);
        assert_eq!(next["plan"]["procedures"][0]["readyUnderKnownFacts"],json!([]));
        assert_eq!(next["plan"]["procedures"][0]["conditionStates"][0]["state"],"applicable-under-observed-facts");
        assert_eq!(next["independentlyAccepted"],false);
        assert_eq!(fs::read(&source_path)?,source_bytes);
        assert_eq!(fs::read(&receiver_path)?,receiver_bytes);
        Ok(())
    }
    #[test]fn equivalent_implementations_select_real_unique_or_exact_same_consequences_not_conflicts(){
        let mut alternatives=Alternatives::default();alternatives.add(0,None);alternatives.add(1,Some((json!({"observed":8}),json!({"observed":null}))));
        assert_eq!(alternatives.take().unwrap().0,1);
        let mut equivalent=Alternatives::default();for n in 0..3{equivalent.add(n,Some((json!({"observed":8}),json!({"observed":null}))));}
        assert_eq!(equivalent.successes,3);assert_eq!(equivalent.take().unwrap().0,0);
        let mut conflict=Alternatives::default();conflict.add(0,Some((json!({"observed":8}),json!({"observed":null}))));
        conflict.add(1,Some((json!({"observed":9}),json!({"observed":null}))));assert!(conflict.conflict);assert!(conflict.take().is_none());
        let mut role_conflict=Alternatives::default();role_conflict.add(0,Some((json!({"observed":8}),json!({"observed":null}))));
        role_conflict.add(1,Some((json!({"observed":8}),json!({"observed":{"unit":"turn"}}))));assert!(role_conflict.take().is_none());
    }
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
