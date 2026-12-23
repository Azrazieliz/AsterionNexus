//! Mine reusable closed fragments from the actual emitted computation.
//! Bindings and lazy bodies remain in their original scopes. Only eager,
//! declared input leaves or compatible literal leaves become parameters.
//! Exact expansion and the caller's actual construction replays still gate
//! every function. Compression establishes no downstream improvement.
use super::*;

fn scope_copy(bound:&BTreeSet<String>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let bytes=bound.iter().try_fold(0u64,|sum,name|sum.checked_add(name.len()as u64+128).ok_or("E_LIMIT: abstraction lexical scope"))?;
    if bytes>b.limits.memory_bytes/256{return Err("E_RESOURCE_EXHAUSTED: bounded abstraction lexical scope stack".into());}
    b.charge(bytes.div_ceil(16)+1,0)?;Ok(bound.clone())
}
fn local_scope(value:&Value,bound:&BTreeSet<String>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let mut local=scope_copy(bound,b)?;
    match value["op"].as_str(){
        Some("map"|"filter"|"fold"|"group")=>{
            local.insert(value["itemName"].as_str().unwrap_or("item").to_owned());
            local.insert(value["indexName"].as_str().unwrap_or("index").to_owned());
            if value["op"]=="fold"{local.insert(value["accumulatorName"].as_str().unwrap_or("acc").to_owned());}
        },
        Some("sort"|"unique")=>{local.insert("item".into());},
        _=>{},
    }
    Ok(local)
}
fn closed(value:&Value,bound:&BTreeSet<String>,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(64){return Ok(false);}
    match value["op"].as_str(){
        Some("const"|"input")=>return Ok(true),
        Some("var")=>return Ok(value["name"].as_str().is_some_and(|name|bound.contains(name))),
        Some("call")=>return Ok(false),
        Some("let")=>{
            let mut local=scope_copy(bound,b)?;
            for binding in value["bindings"].as_array().ok_or("E_TYPE: discovered lexical bindings")?{
                if !closed(&binding["value"],&local,b,depth+1)?{return Ok(false);}
                local.insert(operative::field(binding,"name")?.to_owned());
            }
            return closed(&value["body"],&local,b,depth+1);
        },
        Some("map"|"filter"|"fold"|"group"|"sort"|"unique")=>{
            if !closed(&value["value"],bound,b,depth+1)?{return Ok(false);}
            if value["op"]=="fold"&&!closed(&value["initial"],bound,b,depth+1)?{return Ok(false);}
            let local=local_scope(value,bound,b)?;
            let child=if matches!(value["op"].as_str(),Some("group"|"sort"|"unique")){"key"}else{"body"};
            return match value.get(child){Some(child)=>closed(child,&local,b,depth+1),None=>Ok(child=="key"&&value["op"]!="group")};
        },
        _=>{},
    }
    match value{
        Value::Object(rows)=>{for child in rows.values(){if !closed(child,bound,b,depth+1)?{return Ok(false);}}},
        Value::Array(rows)=>{for child in rows{if !closed(child,bound,b,depth+1)?{return Ok(false);}}},
        _=>{},
    }
    Ok(true)
}

/// Substitution follows the evaluator's actual lexical binding order.
/// A local item/accumulator or let binding may shadow a parameter name;
/// replacing that local variable would silently change a graph traversal.
pub(super) fn substitute(value:&Value,arguments:&BTreeMap<String,&Value>,bound:&BTreeSet<String>,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(96){return Err("E_RESOURCE_EXHAUSTED: exact scoped abstraction expansion depth".into());}
    match value["op"].as_str(){
        Some("const"|"input")=>return Ok(value.clone()),
        Some("var")=>{
            let name=operative::field(value,"name")?;
            if bound.contains(name){return Ok(value.clone());}
            return arguments.get(name).map(|v|(**v).clone()).ok_or_else(||"E_INTEGRITY: abstraction captures an undeclared caller variable".into());
        },
        Some("call")=>return Err("E_INTEGRITY: abstraction function contains an unexpanded or recursive call".into()),
        Some("let")=>{
            let mut out=value.clone();let mut local=scope_copy(bound,b)?;
            for(index,binding)in value["bindings"].as_array().ok_or("E_TYPE: actual discovered lexical bindings")?.iter().enumerate(){
                out["bindings"][index]["value"]=substitute(&binding["value"],arguments,&local,b,depth+1)?;
                local.insert(operative::field(binding,"name")?.to_owned());
            }
            out["body"]=substitute(&value["body"],arguments,&local,b,depth+1)?;return Ok(out);
        },
        Some("map"|"filter"|"fold"|"group"|"sort"|"unique")=>{
            let mut out=value.clone();out["value"]=substitute(&value["value"],arguments,bound,b,depth+1)?;
            if value["op"]=="fold"{out["initial"]=substitute(&value["initial"],arguments,bound,b,depth+1)?;}
            let local=local_scope(value,bound,b)?;
            let child=if matches!(value["op"].as_str(),Some("group"|"sort"|"unique")){"key"}else{"body"};
            if let Some(expression)=value.get(child){out[child]=substitute(expression,arguments,&local,b,depth+1)?;}
            else if child!="key"||value["op"]=="group"{return Err("E_INTEGRITY: abstraction iteration expression missing".into());}
            return Ok(out);
        },
        _=>{},
    }
    match value{
        Value::Object(rows)=>{let mut result=Map::new();for(key,child)in rows{result.insert(key.clone(),substitute(child,arguments,bound,b,depth+1)?);}Ok(Value::Object(result))},
        Value::Array(rows)=>Ok(Value::Array(rows.iter().map(|child|substitute(child,arguments,bound,b,depth+1)).collect::<Result<Vec<_>>>()?)),
        _=>Ok(value.clone()),
    }
}

struct Site<'a>{output:&'a str,path:String,term:&'a Value,bytes:usize}
fn sites<'a>(output:&'a str,value:&'a Value,path:&str,result:&mut Vec<Site<'a>>,held:&mut u64,b:&mut Budget<'_>,depth:u32)->Result<()>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(64){return Ok(());}
    if matches!(value["op"].as_str(),Some("const"|"input"|"var"|"call")){return Ok(());}
    if form(value,b)?.is_some()&&closed(value,&BTreeSet::new(),b,0)?{
        *held=held.checked_add(path.len()as u64+256).filter(|n|*n<=b.limits.memory_bytes/32)
            .ok_or("E_RESOURCE_EXHAUSTED: discovered closed-fragment index")?;
        result.push(Site{output,path:path.to_owned(),term:value,bytes:weight(value,b)?});
    }
    match value{
        Value::Object(rows)=>for(key,child)in rows{sites(output,child,&format!("{path}/{}",escape(key)),result,held,b,depth+1)?;},
        Value::Array(rows)=>for(index,child)in rows.iter().enumerate(){sites(output,child,&format!("{path}/{index}"),result,held,b,depth+1)?;},
        _=>{},
    }
    Ok(())
}
fn overlaps(output:&str,path:&str,other_output:&str,other_path:&str)->bool{
    output==other_output&&(path==other_path||path.strip_prefix(other_path).is_some_and(|s|s.starts_with('/'))||
        other_path.strip_prefix(path).is_some_and(|s|s.starts_with('/')))
}
struct Member{output:String,path:String,invocation:Value,original:Value}
struct Fragment{body:Value,holes:Vec<Hole>,members:Vec<Member>,saving:usize}

pub(super) fn mine(laws:&mut BTreeMap<String,Value>,functions:&mut Map<String,Value>,witnesses:&mut Vec<Value>,inputs:&[Field<'_>],b:&mut Budget<'_>)->Result<Value>{
    // This frontier scales with the current invocation grant. It is not a
    // fixed catalogue of semantic mechanisms or a declaration of exhaustive
    // discovery. Every actual branch also consumes the common work meter.
    let maximum=(b.limits.work.saturating_sub(b.work)/256)
        .min(b.limits.branches.saturating_sub(b.branches)/16).min(b.limits.memory_bytes/4096);
    let maximum_functions=b.limits.memory_bytes/4096;
    let mut attempts=0u64;let mut installed=0u64;let mut indexed=0usize;
    while attempts<maximum&&(functions.len()as u64)<maximum_functions{
        let mut terms=Vec::new();let mut held=0u64;
        for(output,value)in laws.iter(){sites(output,value,"",&mut terms,&mut held,b,0)?;}
        indexed=indexed.max(terms.len());
        // Prefer a whole repeated computation over overlapping pieces of
        // that same call site. Disjoint pieces within one output remain
        // eligible and can expose shared work absent at output boundaries.
        b.charge(held.checked_mul(u64::from(usize::BITS-terms.len().max(1).leading_zeros())+1)
            .ok_or("E_LIMIT: closed-fragment ordering work")?,0)?;
        terms.sort_by(|a,z|z.bytes.cmp(&a.bytes).then(a.output.cmp(z.output)).then(a.path.cmp(&z.path)));
        if terms.len()<2{break;}
        let name=format!("{PREFIX}{}",functions.len());let mut best:Option<Fragment>=None;
        'pairs:for(i,left)in terms.iter().enumerate(){for right in &terms[i+1..]{
            if attempts>=maximum{break 'pairs;}
            if overlaps(left.output,&left.path,right.output,&right.path){continue;}
            attempts+=1;b.branch()?;
            let mut holes=Vec::new();
            let Some(body)=generalize(left.term,right.term,inputs,&mut holes,b,0)?else{continue;};
            let function=function_body(&body,holes.len());let mut after=weight(&json!({(name.clone()):function}),b)?;
            let mut extent=value_bytes(&body,b.limits.memory_bytes/16,0)?;
            for hole in &holes{for value in [&hole.left,&hole.right,&hole.kind]{
                extent=extent.checked_add(value_bytes(value,b.limits.memory_bytes/16,0)?).ok_or("E_LIMIT: typed abstraction holes")?;
            }}
            let mut before=0usize;let mut members=Vec::<Member>::new();
            for candidate in &terms{
                if members.iter().any(|m|overlaps(candidate.output,&candidate.path,&m.output,&m.path)){continue;}
                let mut args=vec![None;holes.len()];
                if !match_term(&body,candidate.term,inputs,&holes,&mut args,b,0)?{continue;}
                let Some(args)=args.into_iter().collect::<Option<Vec<_>>>()else{continue;};
                let invocation=call(&name,args);
                extent=extent.checked_add(value_bytes(candidate.term,b.limits.memory_bytes/16,0)?)
                    .and_then(|n|n.checked_add(candidate.path.len()as u64+candidate.output.len()as u64+512))
                    .ok_or("E_LIMIT: actual fragment call-site storage")?;
                extent=extent.checked_add(value_bytes(&invocation,b.limits.memory_bytes/16,0)?)
                    .filter(|n|*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: concurrent abstraction candidate residency")?;
                before=before.checked_add(candidate.bytes).ok_or("E_LIMIT: exact fragment representation size")?;
                after=after.checked_add(weight(&invocation,b)?).ok_or("E_LIMIT: exact shared representation size")?;
                members.push(Member{output:candidate.output.to_owned(),path:candidate.path.clone(),invocation,original:candidate.term.clone()});
            }
            if members.len()<2||before<=after{continue;}
            let saving=before-after;
            if best.as_ref().is_none_or(|old|saving>old.saving){best=Some(Fragment{body,holes,members,saving});}
        }}
        let Some(best)=best else{break;};drop(terms);
        let function=function_body(&best.body,best.holes.len());let mut rows=Vec::new();
        for member in best.members{
            let parameters=function["parameters"].as_array().ok_or("E_INTEGRITY: mined abstraction parameters")?;
            let arguments=member.invocation["args"].as_array().ok_or("E_INTEGRITY: mined abstraction operands")?;
            let mut bound=BTreeMap::new();
            for(parameter,argument)in parameters.iter().zip(arguments){bound.insert(parameter.as_str().ok_or("E_INTEGRITY: mined parameter name")?.to_owned(),argument);}
            if expand_function(&function["body"],&bound,b,0)?!=member.original{
                return Err("E_INTEGRITY: structural abstraction does not exactly reproduce its actual call site".into());
            }
            drop(bound);
            let actual=laws.get_mut(&member.output).and_then(|law|law.pointer_mut(&member.path))
                .ok_or("E_STALE: selected abstraction call site changed")?;
            if *actual!=member.original{return Err("E_STALE: an overlapping abstraction already changed this call site".into());}
            rows.push(json!({"output":member.output,"astPath":member.path,
                "expandedDigest":operative::digest("induced-abstraction-expanded-term",actual)?,
                "callDigest":operative::digest("induced-abstraction-call",&member.invocation)?}));
            *actual=member.invocation;
        }
        let witness=json!({"function":name,"bodyDigest":operative::digest("induced-abstraction-function",&function)?,
            "typedParameters":best.holes.iter().map(|h|&h.kind).collect::<Vec<_>>(),"callSites":rows,
            "serializedBytesSaved":best.saving,"parameterEvaluation":"strict-operands-only","lexicalScopesPreserved":true,
            "exactExpansion":true,"independentAcceptance":false});
        value_bytes(&witness,b.limits.memory_bytes/8,0)?;witnesses.push(witness);functions.insert(name,function);installed+=1;
        let mut resident=0u64;
        for value in laws.values().chain(functions.values()).chain(witnesses.iter()){
            resident=resident.checked_add(value_bytes(value,b.limits.memory_bytes/4,0)?)
                .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: retained abstraction program and witnesses")?;
        }
        b.charge(resident.div_ceil(16)+1,0)?;
    }
    Ok(json!({"schema":"asterion.native-structural-abstraction-search/1","attempts":attempts,"attemptGrant":maximum,
        "indexedClosedFragments":indexed,"installedFunctions":installed,"frontierCapped":attempts>=maximum,
        "searchComplete":false,"exactNativeExpansionRequired":true,"independentAcceptance":false}))
}
